package com.example.easyclipboard;

import android.content.ClipData;
import android.content.ClipDescription;
import android.net.LocalServerSocket;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.PersistableBundle;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Vigilante del portapapeles. NO corre dentro de la app: se lanza por ADB con app_process como usuario shell,
 * que en Android tiene READ_CLIPBOARD_IN_BACKGROUND (las apps normales no). Cada vez que cambia el portapapeles
 * pasa el texto a la app (ClipReceiver), que lo sube cifrado al servidor.
 *
 *   CLASSPATH=$(pm path com.example.easyclipboard | cut -d: -f2) app_process /system/bin \
 *     --nice-name=easyclipboard-watcher com.example.easyclipboard.Watcher
 */
public final class Watcher {
    static final String LOCK = "easyclipboard.watcher";
    static final int MAX_AUTO = 100 * 1024; // caracteres
    private static final String PKG = "com.android.shell";
    private static final long HEARTBEAT = 10 * 60 * 1000L;

    private static Object clipboard;
    private static Handler handler;
    private static byte[] lastHash;
    private static long lastChange;      // último cambio visto (ms de reloj); 0 = desconocido
    private static long autoClearMs = 3600000L; // solo informativo (log)
    private static long lastRestore;

    public static void main(String[] args) throws Exception {
        final LocalServerSocket lock;
        try { lock = new LocalServerSocket(LOCK); } // una sola instancia
        catch (IOException e) { System.err.println("easyclipboard-watcher ya está en marcha"); return; }
        Looper.prepareMainLooper();
        handler = new Handler(Looper.myLooper());

        IBinder service = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "clipboard");
        clipboard = Class.forName("android.content.IClipboard$Stub").getMethod("asInterface", IBinder.class).invoke(null, service);
        Binder listener = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
                if (code == FIRST_CALL_TRANSACTION) { handler.post(Watcher::changed); return true; } // dispatchPrimaryClipChanged
                return super.onTransact(code, data, reply, flags);
            }
        };
        Object proxy = Class.forName("android.content.IOnPrimaryClipChangedListener$Stub").getMethod("asInterface", IBinder.class).invoke(null, listener);
        call("addPrimaryClipChangedListener", proxy);
        autoClearMs = readAutoClear();
        log("escuchando (plazo de borrado " + autoClearMs / 1000 + " s)");
        heartbeat();
        Looper.loop();
        lock.close();
    }

    /** Llama a un método de IClipboard adaptando los argumentos a la versión de Android: (…, pkg[, attributionTag], userId[, deviceId]). */
    private static Object call(String name, Object first) throws Exception {
        for (Method m : clipboard.getClass().getMethods()) {
            if (!m.getName().equals(name)) continue;
            int n = m.getParameterTypes().length - (first == null ? 0 : 1);
            Object[] rest;
            if (n == 4) rest = new Object[] {PKG, null, 0, 0};
            else if (n == 3) rest = new Object[] {PKG, null, 0};
            else if (n == 2) rest = new Object[] {PKG, 0};
            else continue;
            Object[] all = first == null ? rest : prepend(first, rest);
            return m.invoke(clipboard, all);
        }
        throw new NoSuchMethodException(name);
    }

    private static Object[] prepend(Object first, Object[] rest) {
        Object[] all = new Object[rest.length + 1];
        all[0] = first;
        System.arraycopy(rest, 0, all, 1, rest.length);
        return all;
    }

    private static void heartbeat() {
        deliver(null);
        checkEmpty();
        handler.postDelayed(Watcher::heartbeat, HEARTBEAT);
    }

    private static void changed() {
        long now = System.currentTimeMillis(), previous = lastChange;
        lastChange = now;
        try {
            ClipData clip = (ClipData) call("getPrimaryClip", null);
            if (clip == null || clip.getItemCount() == 0) { cleared(now, previous); return; }
            ClipDescription d = clip.getDescription();
            PersistableBundle extras = d == null ? null : d.getExtras();
            boolean sensitive = extras != null && extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE);
            android.net.Uri uri = clip.getItemAt(0).getUri();
            boolean image = uri != null && d != null && d.hasMimeType("image/*");
            CharSequence t = clip.getItemAt(0).getText();
            String text = t == null ? null : t.toString();
            log("cambio: " + (image ? "imagen" : text == null ? "sin texto" : text.length() + " caracteres") + ", origen " + source()
                + (sensitive ? ", sensible" : ""));
            if (sensitive) return; // contraseñas
            if (d != null && "EasyClipboard".contentEquals(d.getLabel() == null ? "" : d.getLabel())) return; // llegó del PC o es una restauración
            if (image) {
                byte[] hash = Crypto.sha256(("img:" + uri).getBytes(StandardCharsets.UTF_8));
                if (Arrays.equals(hash, lastHash)) return;
                if (deliverImage(uri)) lastHash = hash;
                return;
            }
            if (text == null || text.trim().isEmpty()) return;
            byte[] hash = Crypto.sha256(text.getBytes(StandardCharsets.UTF_8));
            if (Arrays.equals(hash, lastHash)) return;
            if (deliver(text)) lastHash = hash;
        } catch (Throwable e) {
            System.err.println("easyclipboard-watcher: " + e);
        }
    }

    /**
     * El portapapeles está vacío (borrado automático de Android, otra app, el usuario o un reinicio): la app pone
     * lo último copiado del servidor. Las contraseñas copiadas en el móvil nunca se suben, así que no vuelven.
     */
    private static void cleared(long now, long previous) {
        String why = previous < 0 ? "comprobación periódica" : previous == 0 ? "sin cambio previo visto" : (now - previous) / 1000 + " s después del último cambio";
        if (now - lastRestore < 60000) { log("vacío (" + why + "); ya se restauró hace menos de 1 min, no se insiste"); return; }
        lastRestore = now;
        log("vacío (" + why + "); pidiendo restaurar");
        lastHash = null;
        run(Arrays.asList("/system/bin/am", "broadcast", "-f", "0x10000000",
            "-n", "com.example.easyclipboard/.ClipReceiver", "--ez", "restore", "true"));
    }

    /** Al arrancar y en cada latido: si está vacío, restaurar (cubre reinicios y vaciados sin aviso). */
    private static void checkEmpty() {
        try {
            ClipData clip = (ClipData) call("getPrimaryClip", null);
            if (clip == null || clip.getItemCount() == 0) cleared(System.currentTimeMillis(), -1);
        } catch (Throwable e) { System.err.println("easyclipboard-watcher: " + e); }
    }

    private static String source() {
        try { Object s = call("getPrimaryClipSource", null); return s == null ? "desconocido" : s.toString(); }
        catch (Throwable e) { return "desconocido"; }
    }

    private static void log(String msg) {
        System.out.println(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date()) + " easyclipboard-watcher: " + msg);
    }

    /** Plazo del borrado automático del portapapeles (por defecto 1 h). */
    private static long readAutoClear() {
        try {
            Process p = new ProcessBuilder("/system/bin/device_config", "get", "clipboard", "auto_clear_timeout").redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            long v = Long.parseLong(out);
            if (v > 0) return v;
        } catch (Throwable ignored) {}
        return 3600000L;
    }

    /**
     * Pasa una imagen a la app: el URI va en el intent con --grant-read-uri-permission. El portapapeles le concedió
     * al usuario shell permiso de lectura al pedir el clip, y «am» (que corre como shell) se lo traspasa a la app.
     */
    private static boolean deliverImage(android.net.Uri uri) {
        return run(Arrays.asList("/system/bin/am", "broadcast", "-f", "0x10000000", "-n", "com.example.easyclipboard/.ClipReceiver",
            "-d", uri.toString(), "--grant-read-uri-permission", "--ez", "image", "true"));
    }

    /**
     * Pasa el texto a la app con un broadcast explícito (o un saludo si es null). SELinux no deja al usuario shell
     * conectar con sockets de apps; el receptor exige READ_CLIPBOARD_IN_BACKGROUND, que solo tienen shell y el sistema.
     * Se ejecuta «am» con los argumentos en un array (sin shell), así que el texto no necesita escaparse.
     */
    private static boolean deliver(String text) {
        if (text != null && text.length() > MAX_AUTO) return false; // límite de un argumento; para más, los botones
        java.util.List<String> cmd = new java.util.ArrayList<>(Arrays.asList("/system/bin/am", "broadcast", "-f", "0x10000000",
            "-n", "com.example.easyclipboard/.ClipReceiver"));
        if (text == null) cmd.addAll(Arrays.asList("--ez", "hello", "true"));
        else cmd.addAll(Arrays.asList("--es", "text", text));
        return run(cmd);
    }

    private static boolean run(java.util.List<String> cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(new java.io.File("/dev/null")).start();
            if (!p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) { p.destroyForcibly(); return false; }
            return p.exitValue() == 0;
        } catch (Throwable e) {
            System.err.println("easyclipboard-watcher: no se pudo avisar a la app (" + e + ")");
            return false;
        }
    }
}
