package com.example.easyclipboard;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.nio.charset.StandardCharsets;
import java.util.List;

public final class MainActivity extends Activity {
    private static final int IMPORT = 1;
    private LinearLayout root, pinList;
    private TextView status, autoInfo;
    private Button autoToggle;
    private EditText url, token, key;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 0);
        build();
        Config cfg = Config.load(this);
        if (cfg != null) { url.setText(cfg.url); token.setText(cfg.token); key.setText(cfg.key); }
        else url.setText("https://");
        // Relleno desde ADB (no se guarda hasta pulsar Guardar).
        Intent i = getIntent();
        if (i.getStringExtra("url") != null) url.setText(i.getStringExtra("url"));
        if (i.getStringExtra("token") != null) token.setText(i.getStringExtra("token"));
        if (i.getStringExtra("key") != null) key.setText(i.getStringExtra("key"));
        SyncService.start(this);
        KeepAliveJob.schedule(this);
    }

    @Override protected void onResume() {
        super.onResume();
        status.setText("Estado: " + State.status(this));
        long seen = State.prefs(this).getLong("watcherSeen", 0);
        boolean on = State.prefs(this).getBoolean("autoSend", true);
        autoInfo.setText(!on ? "Envío automático al PC: desactivado."
            : System.currentTimeMillis() - seen < 11 * 60 * 1000L ? "Envío automático al PC: activo (lo que copies aquí llega solo al PC)."
            : "Envío automático al PC: el vigilante no está en marcha. Lo arranca el servidor por ADB (necesita Wi-Fi); mientras, usa los botones.");
        autoToggle.setText(on ? "Desactivar envío automático" : "Activar envío automático");
        if (Config.load(this) != null) loadPins();
    }

    // ---------- Interfaz ----------
    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private TextView label(String text, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(12), 0, dp(4));
        root.addView(t);
        return t;
    }

    private Button button(ViewGroup parent, String text, View.OnClickListener l) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setOnClickListener(l);
        parent.addView(btn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return btn;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(r);
        return r;
    }

    private EditText field(String hint, boolean secret) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(secret ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        root.addView(e);
        return e;
    }

    private void build() {
        ScrollView sv = new ScrollView(this);
        sv.setFitsSystemWindows(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(32));
        sv.addView(root);
        setContentView(sv);

        label("EasyClipboard", 24, true);
        status = label("", 14, false);
        TextView help = label("Lo que copies en el PC llega solo a este portapapeles, y lo que copies aquí llega solo al PC. "
            + "Si el envío automático no está activo, usa el botón de abajo, la notificación, «Enviar al PC» en Ajustes rápidos o Compartir.", 13, false);
        help.setAlpha(0.7f);
        autoInfo = label("", 13, false);
        LinearLayout ra = row();
        button(ra, "Enviar ahora", v -> sendNow());
        autoToggle = button(ra, "", v -> {
            boolean on = !State.prefs(this).getBoolean("autoSend", true);
            State.prefs(this).edit().putBoolean("autoSend", on).apply();
            onResume();
        });

        label("Fijados", 18, true);
        TextView pinHelp = label("Toca uno para copiarlo.", 13, false);
        pinHelp.setAlpha(0.7f);
        pinList = new LinearLayout(this);
        pinList.setOrientation(LinearLayout.VERTICAL);
        root.addView(pinList);
        button(row(), "Actualizar fijados", v -> loadPins());

        label("Configuración", 18, true);
        url = field("URL del servidor (https://…:1445)", false);
        token = field("Token de este dispositivo", true);
        key = field("Clave de cifrado (la misma que en el PC)", true);
        LinearLayout r1 = row();
        button(r1, "Importar .ecsync", v -> startActivityForResult(
            new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), IMPORT));
        button(r1, "Mostrar", v -> {
            boolean hidden = (key.getInputType() & InputType.TYPE_TEXT_VARIATION_PASSWORD) == InputType.TYPE_TEXT_VARIATION_PASSWORD;
            int type = InputType.TYPE_CLASS_TEXT | (hidden ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD);
            key.setInputType(type); token.setInputType(type);
            ((Button) v).setText(hidden ? "Ocultar" : "Mostrar");
        });
        LinearLayout r2 = row();
        button(r2, "Guardar", v -> save());
        button(r2, "Desactivar", v -> {
            Config.clear(this);
            stopService(new Intent(this, SyncService.class));
            State.status(this, "Desactivada");
            status.setText("Estado: Desactivada");
            pinList.removeAllViews();
        });

        PowerManager pm = getSystemService(PowerManager.class);
        if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
            label("Ahorro de batería", 18, true);
            label("Android puede cortar la conexión en segundo plano. Quita la optimización de batería para esta app.", 13, false);
            button(row(), "Quitar optimización de batería", v -> startActivity(
                new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))));
        }
    }

    // ---------- Acciones ----------
    private void sendNow() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) { toast("El portapapeles está vacío."); return; }
        PersistableBundle extras = clip.getDescription().getExtras();
        if (extras != null && extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)) { toast("Es contenido sensible (contraseña): no se envía."); return; }
        CharSequence cs = clip.getItemAt(0).coerceToText(this);
        String text = cs == null ? null : cs.toString();
        new Thread(() -> {
            String msg;
            try { msg = Live.push(getApplicationContext(), text); } catch (SyncException e) { msg = e.getMessage(); }
            String m = msg;
            runOnUiThread(() -> toast(m));
        }).start();
    }

    private void save() {
        Config cfg;
        try { cfg = new Config(url.getText().toString(), token.getText().toString(), key.getText().toString()); }
        catch (SyncException e) { toast(e.getMessage()); return; }
        status.setText("Estado: comprobando…");
        new Thread(() -> {
            String err = null;
            try {
                Live.Resp r = Live.send(cfg, "GET", Live.BLOB, null, null);
                if (r.status == 200) Crypto.decrypt(cfg.keyBytes, r.body); // comprueba que la clave es la de los demás equipos
                else if (r.status != 404) throw Live.unexpected(r, "Al comprobar");
                cfg.save(getApplicationContext());
                State.reset(getApplicationContext(), cfg.identity());
                State.status(getApplicationContext(), "Configurada");
            } catch (SyncException e) { err = e.getMessage(); }
            catch (Exception e) { err = "No se pudo guardar: " + e.getMessage(); }
            String m = err;
            runOnUiThread(() -> {
                if (m != null) { status.setText("Estado: " + m); toast(m); return; }
                toast("Guardado. Sincronización activa.");
                status.setText("Estado: Configurada");
                SyncService.restart(this);
                loadPins();
            });
        }).start();
    }

    private void loadPins() {
        Config cfg = Config.load(this);
        if (cfg == null) return;
        new Thread(() -> {
            List<Live.Pin> pins = null; String err = null;
            try { pins = Live.pins(cfg); } catch (SyncException e) { err = e.getMessage(); }
            List<Live.Pin> p = pins; String m = err;
            runOnUiThread(() -> showPins(p, m));
        }).start();
    }

    private void showPins(List<Live.Pin> pins, String err) {
        pinList.removeAllViews();
        if (err != null) { addPinLine("No se pudieron cargar: " + err, null); return; }
        if (pins.isEmpty()) { addPinLine("No hay fijados.", null); return; }
        int images = 0;
        for (Live.Pin p : pins) {
            if (p.image) { images++; continue; }
            addPinLine(p.title.replaceAll("\\s+", " ").trim(), p.text);
        }
        if (images > 0) addPinLine(images + " imagen(es) fijada(s): de momento solo se copian en el PC.", null);
    }

    private void addPinLine(String title, String text) {
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(15);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(8), dp(10), dp(8), dp(10));
        if (text != null) {
            TypedValue tv = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
            t.setBackgroundResource(tv.resourceId);
            t.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("EasyClipboard", text));
                toast("Copiado.");
            });
        } else t.setAlpha(0.7f);
        pinList.addView(t);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != IMPORT || res != RESULT_OK || data == null || data.getData() == null) return;
        try {
            byte[] raw = Live.readAll(getContentResolver().openInputStream(data.getData()));
            String[] c = Config.parseEcsync(new String(raw, StandardCharsets.UTF_8));
            url.setText(c[0]); token.setText(c[1]); key.setText(c[2]);
            toast("Cargado. Revisa los datos y pulsa Guardar. Luego borra el archivo .ecsync.");
        } catch (SyncException e) { toast(e.getMessage()); }
        catch (Exception e) { toast("No se pudo importar: " + e.getMessage()); }
    }

    private void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_LONG).show(); }
}
