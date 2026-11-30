package com.example.easyclipboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/** URL, token y clave E2EE. Se guardan cifrados con una clave del Android Keystore que nunca sale del teléfono. */
final class Config {
    private static final String ALIAS = "easyclipboard-config", PREFS = "config";
    final String url, token, key;
    final byte[] keyBytes;

    Config(String url, String token, String key) throws SyncException {
        String u = url == null ? "" : url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        URI parsed;
        try { parsed = new URI(u); } catch (Exception e) { throw new SyncException("La URL no es válida."); }
        if (!"https".equals(parsed.getScheme()) || parsed.getHost() == null) throw new SyncException("La URL debe empezar por https://");
        if (token == null || token.trim().isEmpty()) throw new SyncException("Falta el token del dispositivo.");
        this.url = u; this.token = token.trim(); this.key = key == null ? "" : key.trim();
        this.keyBytes = Crypto.parseKey(this.key);
    }

    /** Identifica servidor + clave: si cambia, el estado de sincronización empieza de cero. */
    String identity() { return url + "#" + Crypto.fingerprint(keyBytes); }

    static Config load(Context c) {
        String stored = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("sealed", null);
        if (stored == null) return null;
        try {
            byte[] all = Base64.getDecoder().decode(stored);
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, all, 0, 12));
            JSONObject o = new JSONObject(new String(ci.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8));
            return new Config(o.getString("url"), o.getString("token"), o.getString("key"));
        } catch (Exception e) {
            State.status(c, "Error: configuración ilegible; vuelve a guardarla");
            return null;
        }
    }

    void save(Context c) throws Exception {
        JSONObject o = new JSONObject().put("url", url).put("token", token).put("key", key);
        Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
        ci.init(Cipher.ENCRYPT_MODE, secret());
        byte[] iv = ci.getIV(), ct = ci.doFinal(o.toString().getBytes(StandardCharsets.UTF_8));
        byte[] all = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, all, 0, iv.length);
        System.arraycopy(ct, 0, all, iv.length, ct.length);
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!p.edit().putString("sealed", Base64.getEncoder().encodeToString(all)).commit()) throw new IllegalStateException("no se pudo escribir");
    }

    static void clear(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit();
    }

    private static SecretKey secret() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return g.generateKey();
    }

    /** Archivo .ecsync exportado desde EasyClipboard para Windows. */
    static String[] parseEcsync(String text) throws SyncException {
        String url = null, token = null, key = null;
        for (String raw : (text == null ? "" : text).split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.charAt(0) == '#' || line.charAt(0) == ';' || line.charAt(0) == '[') continue;
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String name = line.substring(0, eq).trim().toLowerCase(), value = line.substring(eq + 1).trim();
            if (name.equals("server") || name.equals("url")) url = value;
            else if (name.equals("token")) token = value;
            else if (name.equals("key")) key = value;
        }
        if (url == null || token == null || key == null) throw new SyncException("Al archivo le falta Server, Token o Key.");
        Crypto.parseKey(key);
        return new String[] {url, token, key};
    }
}
