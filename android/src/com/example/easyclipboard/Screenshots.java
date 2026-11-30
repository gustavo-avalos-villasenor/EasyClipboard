package com.example.easyclipboard;

import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Envía cada captura de pantalla nueva al PC como «lo último copiado». En el Pixel las capturas no pasan por el
 * portapapeles del sistema (Gboard solo las sugiere), así que se vigila MediaStore. Requiere READ_MEDIA_IMAGES.
 * Se desactiva con la preferencia "autoShots" (estado) o retirando el permiso.
 */
final class Screenshots extends ContentObserver {
    private static final long WINDOW_S = 60; // solo capturas de hace menos de un minuto
    private final Context ctx;
    private final HandlerThread thread;

    private Screenshots(Context ctx, HandlerThread thread) {
        super(new Handler(thread.getLooper()));
        this.ctx = ctx;
        this.thread = thread;
    }

    static Screenshots register(Context ctx) {
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) != android.content.pm.PackageManager.PERMISSION_GRANTED) return null;
        HandlerThread t = new HandlerThread("screenshots");
        t.start();
        Screenshots s = new Screenshots(ctx.getApplicationContext(), t);
        ctx.getContentResolver().registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, s);
        return s;
    }

    void unregister() {
        ctx.getContentResolver().unregisterContentObserver(this);
        thread.quitSafely();
    }

    @Override public void onChange(boolean selfChange, Uri uri) {
        SharedPreferences st = State.prefs(ctx);
        if (!st.getBoolean("autoShots", true) || !st.getBoolean("autoSend", true)) return;
        long id;
        String[] proj = {MediaStore.Images.Media._ID};
        String sel = MediaStore.Images.Media.RELATIVE_PATH + " LIKE ? AND " + MediaStore.Images.Media.IS_PENDING + "=0 AND "
            + MediaStore.Images.Media.DATE_ADDED + ">=?";
        String[] args = {"%Screenshots%", String.valueOf(System.currentTimeMillis() / 1000 - WINDOW_S)};
        try (Cursor c = ctx.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, sel, args,
                MediaStore.Images.Media.DATE_ADDED + " DESC, " + MediaStore.Images.Media._ID + " DESC")) {
            if (c == null || !c.moveToFirst()) return;
            id = c.getLong(0);
        } catch (Exception e) { return; }
        if (id <= st.getLong("lastShot", -1)) return;
        st.edit().putLong("lastShot", id).apply();
        Uri image = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
        try {
            String msg = Live.pushImage(ctx, Images.readAsPng(ctx.getContentResolver(), image));
            if (msg.startsWith("Imagen enviada"))
                SyncService.notifyStatus(ctx, "Captura enviada al PC a las " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
        } catch (SyncException e) {
            SyncService.notifyStatus(ctx, "Error al enviar la captura: " + e.getMessage());
        }
    }
}
