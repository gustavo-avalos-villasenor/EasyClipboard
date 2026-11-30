package com.example.easyclipboard;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "Lo último copiado" (/v1/clipboard/live) y lectura de los fijados (/v1/clipboard/blob) en ClipboardSecretServer.
 * El contenido viaja cifrado de extremo a extremo con la misma clave que EasyClipboard para Windows.
 */
final class Live {
    static final String BLOB = "/v1/clipboard/blob", LIVE = "/v1/clipboard/live", EVENTS = "/v1/clipboard/events";
    static final int MAX_TEXT = 4 * 1024 * 1024;
    static final String DEVICE = "android-" + Build.MODEL;

    static final class Resp { int status; String etag; byte[] body; }

    static HttpURLConnection open(Config cfg, String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(cfg.url + path).openConnection();
        c.setRequestProperty("Authorization", "Bearer " + cfg.token);
        c.setRequestProperty("User-Agent", "EasyClipboard-Android");
        c.setUseCaches(false);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        return c;
    }

    static Resp send(Config cfg, String method, String path, byte[] body, String ifNoneMatch) throws SyncException {
        HttpURLConnection c = null;
        try {
            c = open(cfg, path);
            c.setRequestMethod(method);
            if (ifNoneMatch != null) c.setRequestProperty("If-None-Match", ifNoneMatch);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/octet-stream");
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream o = c.getOutputStream()) { o.write(body); }
            }
            Resp r = new Resp();
            r.status = c.getResponseCode();
            r.etag = c.getHeaderField("ETag");
            if (r.status == 200) r.body = readAll(c.getInputStream());
            return r;
        } catch (java.io.IOException e) {
            throw new SyncException("Sin conexión con el servidor (¿Tailscale activo?).");
        } catch (Exception e) {
            throw new SyncException("Error de red: " + e.getMessage());
        } finally { if (c != null) c.disconnect(); }
    }

    static byte[] readAll(InputStream in) throws java.io.IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = s.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    static SyncException unexpected(Resp r, String what) {
        if (r.status == 401 || r.status == 403) return new SyncException("El servidor rechazó el token del dispositivo.");
        if (r.status == 413) return new SyncException("Demasiado grande para el servidor (5 MiB cifrados).");
        if (r.status == 429) return new SyncException("El servidor pidió esperar (demasiadas peticiones).");
        return new SyncException(what + ": respuesta HTTP " + r.status + ".");
    }

    // ---------- Móvil → PC ----------

    /** Sube el texto como "lo último copiado". Devuelve un mensaje para el usuario. */
    static String push(Context ctx, String text) throws SyncException {
        if (text == null || text.trim().isEmpty()) throw new SyncException("El portapapeles está vacío o no contiene texto.");
        if (text.length() > MAX_TEXT) throw new SyncException("El texto supera 4 MB.");
        if (!pushDoc(ctx, "text", text, null, Crypto.hash(text))) return "Ya está en el PC.";
        int n = text.length();
        return "Enviado al PC (" + n + (n == 1 ? " carácter)." : " caracteres).");
    }

    /** Sube una imagen PNG (hasta 2 MB) como "lo último copiado". */
    static String pushImage(Context ctx, byte[] png) throws SyncException {
        if (!Images.isPng(png)) throw new SyncException("La imagen no es PNG.");
        if (png.length > Images.MAX_PNG) throw new SyncException("La imagen supera 2 MB.");
        if (!pushDoc(ctx, "image", null, png, imageHash(png))) return "Ya está en el PC.";
        return "Imagen enviada al PC (" + (png.length / 1024) + " KB).";
    }

    static String imageHash(byte[] png) { return "img:" + java.util.Base64.getEncoder().encodeToString(Crypto.sha256(png)); }

    private static boolean pushDoc(Context ctx, String kind, String text, byte[] png, String hash) throws SyncException {
        Config cfg = Config.load(ctx);
        if (cfg == null) throw new SyncException("Configura primero la sincronización.");
        SharedPreferences st = State.prefs(ctx);
        if (hash.equals(st.getString("liveHash", null))) return false;
        String id = UUID.randomUUID().toString().replace("-", "");
        try {
            JSONObject doc = new JSONObject().put("v", 1).put("id", id).put("kind", kind)
                .put("time", System.currentTimeMillis()).put("from", DEVICE);
            if (png != null) doc.put("png", java.util.Base64.getEncoder().encodeToString(png)); else doc.put("text", text);
            byte[] blob = Crypto.encrypt(cfg.keyBytes, doc.toString().getBytes(StandardCharsets.UTF_8));
            Resp r = send(cfg, "PUT", LIVE, blob, null);
            if (r.status != 200 && r.status != 201) throw unexpected(r, "Al enviar");
            st.edit().putString("liveId", id).putString("liveHash", hash).putString("liveEtag", r.etag).apply();
        } catch (org.json.JSONException e) { throw new SyncException(e.getMessage()); }
        return true;
    }

    // ---------- PC → móvil ----------

    /** Descarga lo último copiado y, si es nuevo y viene de otro equipo, lo pone en el portapapeles (texto o imagen). Devuelve el aviso para el usuario o null. */
    static String pull(Context ctx, Config cfg) throws SyncException {
        SharedPreferences st = State.prefs(ctx);
        Resp r = send(cfg, "GET", LIVE, null, st.getString("liveEtag", null));
        if (r.status == 304 || r.status == 404) { st.edit().putBoolean("fresh", false).apply(); return null; }
        if (r.status != 200) throw unexpected(r, "Al descargar");
        JSONObject doc;
        try { doc = new JSONObject(new String(Crypto.decrypt(cfg.keyBytes, r.body), StandardCharsets.UTF_8)); }
        catch (org.json.JSONException e) { throw new SyncException("Contenido remoto ilegible."); }
        String id = doc.optString("id", ""), from = doc.optString("from", "otro equipo"), kind = doc.optString("kind");
        String text = doc.isNull("text") ? null : doc.optString("text", null);
        byte[] png = null;
        if ("image".equals(kind)) try { png = java.util.Base64.getDecoder().decode(doc.optString("png", "")); } catch (IllegalArgumentException ignored) {}
        boolean usable = "text".equals(kind) ? text != null && !text.isEmpty() : Images.isPng(png);
        boolean fresh = st.getBoolean("fresh", false);
        SharedPreferences.Editor ed = st.edit().putString("liveEtag", r.etag).putBoolean("fresh", false);
        if (id.equals(st.getString("liveId", null)) || DEVICE.equals(from) || fresh || !usable) {
            ed.putString("liveId", id).apply();
            return null;
        }
        if (png != null) {
            Uri uri = Images.store(ctx, id, png);
            setClip(ctx, ClipData.newUri(ctx.getContentResolver(), "EasyClipboard", uri));
            ed.putString("liveId", id).putString("liveHash", imageHash(png)).apply();
            return "Imagen copiada desde " + from;
        }
        setClipboard(ctx, text);
        ed.putString("liveId", id).putString("liveHash", Crypto.hash(text)).apply();
        return "Copiado desde " + from;
    }

    /**
     * Vuelve a poner en el portapapeles lo último copiado del servidor (venga de donde venga) cuando se vació.
     * «expect» (del vigilante): huella del texto perdido o «image»; si lo del servidor no coincide, no se toca nada.
     * No toca el estado de sincronización (liveId/etag): solo el portapapeles.
     */
    static void restore(Context ctx, Config cfg, String expect) throws SyncException {
        Resp r = send(cfg, "GET", LIVE, null, null);
        if (r.status == 404) return;
        if (r.status != 200) throw unexpected(r, "Al restaurar");
        JSONObject doc;
        try { doc = new JSONObject(new String(Crypto.decrypt(cfg.keyBytes, r.body), StandardCharsets.UTF_8)); }
        catch (org.json.JSONException e) { throw new SyncException("Contenido remoto ilegible."); }
        String id = doc.optString("id", ""), kind = doc.optString("kind");
        if ("image".equals(kind)) {
            if (expect != null && !"image".equals(expect)) return;
            byte[] png;
            try { png = java.util.Base64.getDecoder().decode(doc.optString("png", "")); } catch (IllegalArgumentException e) { return; }
            if (!Images.isPng(png)) return;
            setClip(ctx, ClipData.newUri(ctx.getContentResolver(), "EasyClipboard", Images.store(ctx, id, png)));
            return;
        }
        String text = doc.isNull("text") ? null : doc.optString("text", null);
        if (text == null || text.isEmpty()) return;
        if (expect != null && !expect.equals(Crypto.hash(text))) return;
        setClipboard(ctx, text);
    }

    static void setClipboard(Context ctx, String text) { setClip(ctx, ClipData.newPlainText("EasyClipboard", text)); }

    static void setClip(Context ctx, ClipData clip) {
        CountDownLatch done = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(clip);
            } finally { done.countDown(); }
        });
        try { done.await(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    // ---------- Fijados (solo lectura) ----------

    static final class Pin { String title, text; boolean image; }

    static List<Pin> pins(Config cfg) throws SyncException {
        Resp r = send(cfg, "GET", BLOB, null, null);
        List<Pin> list = new ArrayList<>();
        if (r.status == 404) return list;
        if (r.status != 200) throw unexpected(r, "Al descargar los fijados");
        try {
            JSONObject doc = new JSONObject(new String(Crypto.decrypt(cfg.keyBytes, r.body), StandardCharsets.UTF_8));
            JSONArray items = doc.optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                Pin p = new Pin();
                p.image = "image".equals(it.optString("kind"));
                p.text = it.isNull("text") ? null : it.optString("text", null);
                String name = it.isNull("name") ? "" : it.optString("name", "");
                p.title = !name.trim().isEmpty() ? name : p.image ? "Imagen" : p.text == null ? "" : p.text;
                if (p.image || p.text != null) list.add(p);
            }
        } catch (org.json.JSONException e) { throw new SyncException("Fijados ilegibles."); }
        return list;
    }
}
