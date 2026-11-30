package com.example.easyclipboard;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.widget.Toast;

/**
 * Ventana invisible que lee el portapapeles y lo envía al PC. Android solo deja leer el portapapeles
 * a la app con el foco, por eso el envío se hace desde aquí (tile, notificación, menú Compartir).
 */
public final class SendActivity extends Activity {
    private boolean started;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent i = getIntent();
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            started = true;
            android.net.Uri stream = i.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri.class);
            String type = i.getType();
            if (stream != null && type != null && type.startsWith("image/")) { sendImage(stream); return; }
            CharSequence text = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
            send(text == null ? null : text.toString());
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || started) return;
        started = true;
        String text = readClipboard();
        if (text != null) send(text);
    }

    private String readClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) { done("El portapapeles está vacío."); return null; }
        PersistableBundle extras = clip.getDescription().getExtras();
        if (extras != null && extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)) {
            done("Es contenido sensible (contraseña): no se envía.");
            return null;
        }
        android.net.Uri uri = clip.getItemAt(0).getUri();
        if (uri != null && clip.getDescription().hasMimeType("image/*")) { sendImage(uri); return null; }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (text == null || text.toString().trim().isEmpty()) { done("El portapapeles no contiene texto."); return null; }
        return text.toString();
    }

    private void send(String text) {
        new Thread(() -> {
            String msg;
            try { msg = Live.push(getApplicationContext(), text); }
            catch (SyncException e) { msg = e.getMessage(); }
            String m = msg;
            runOnUiThread(() -> done(m));
        }, "send").start();
    }

    private void sendImage(android.net.Uri uri) {
        new Thread(() -> {
            String msg;
            try { msg = Live.pushImage(getApplicationContext(), Images.readAsPng(getContentResolver(), uri)); }
            catch (SyncException e) { msg = e.getMessage(); }
            String m = msg;
            runOnUiThread(() -> done(m));
        }, "send-image").start();
    }

    private void done(String message) {
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT).show();
        finish();
    }
}
