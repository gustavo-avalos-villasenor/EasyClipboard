package com.example.easyclipboard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Recibe lo que copia el vigilante (Watcher, lanzado por ADB como usuario shell) y lo envía al PC.
 * También restaura el portapapeles cuando queda vacío (extra «restore»).
 * Las imágenes llegan como URI con permiso de lectura concedido por el vigilante (am --grant-read-uri-permission).
 * El manifiesto exige al emisor READ_CLIPBOARD_IN_BACKGROUND: ninguna app normal puede inyectar texto.
 */
public final class ClipReceiver extends BroadcastReceiver {
    private static final Object LOCK = new Object();

    @Override public void onReceive(Context c, Intent i) {
        Context app = c.getApplicationContext();
        State.prefs(app).edit().putLong("watcherSeen", System.currentTimeMillis()).apply();
        if (!SyncService.isAlive()) SyncService.start(app);
        if (i.getBooleanExtra("restore", false)) { restore(app, i.getStringExtra("expect")); return; }
        String text = i.getStringExtra("text");
        android.net.Uri image = i.getBooleanExtra("image", false) ? i.getData() : null;
        if (text == null && image == null) return;
        if (!State.prefs(app).getBoolean("autoSend", true) || Config.load(app) == null) return;
        // El aviso llega como broadcast en primer plano: Android solo da 10 s antes de declarar ANR. Se libera en
        // cuanto la imagen está leída (el permiso del URI va ligado al aviso); la subida sigue en segundo plano,
        // con el proceso vivo gracias al servicio en primer plano.
        PendingResult pending = goAsync();
        new Thread(() -> {
            boolean finished = false;
            try {
                byte[] png = image != null ? Images.readAsPng(app.getContentResolver(), image) : null;
                pending.finish();
                finished = true;
                synchronized (LOCK) {
                    String msg = png != null ? Live.pushImage(app, png) : Live.push(app, text);
                    if (msg.startsWith("Enviado") || msg.startsWith("Imagen enviada"))
                        SyncService.notifyStatus(app, (image != null ? "Imagen enviada" : "Enviado") + " al PC a las " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
                }
            } catch (SyncException e) {
                SyncService.notifyStatus(app, "Error al enviar: " + e.getMessage());
            } catch (Throwable e) {
                SyncService.notifyStatus(app, "Error al enviar: " + e);
            } finally { if (!finished) pending.finish(); }
        }, "auto-send").start();
    }

    /** El portapapeles quedó vacío: se vuelve a poner lo último copiado guardado en el servidor (si coincide con «expect»). */
    private void restore(Context app, String expect) {
        if (!State.prefs(app).getBoolean("autoRestore", true)) return;
        Config cfg = Config.load(app);
        if (cfg == null) return;
        // Sin goAsync: descargar y descifrar (hasta 2 MB) puede pasar de los 10 s del broadcast. El servicio en
        // primer plano mantiene vivo el proceso.
        new Thread(() -> {
            try {
                synchronized (LOCK) { Live.restore(app, cfg, expect); }
            } catch (SyncException e) {
                SyncService.notifyStatus(app, "No se pudo restaurar el portapapeles: " + e.getMessage());
            } catch (Throwable e) {
                SyncService.notifyStatus(app, "No se pudo restaurar el portapapeles: " + e);
            }
        }, "restore").start();
    }
}
