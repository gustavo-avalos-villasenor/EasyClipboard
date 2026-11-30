package com.example.easyclipboard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.IBinder;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Servicio en primer plano: mantiene abierto el canal SSE del servidor y, cuando otro equipo copia algo,
 * lo pone en el portapapeles del teléfono. Se reconecta al cambiar de red y con espera creciente.
 */
public final class SyncService extends Service {
    private static final String CHANNEL = "sync";
    private static final int NOTIFICATION = 1;
    private static volatile boolean alive;
    private static volatile SyncService instance;

    private final Object wake = new Object();
    private volatile boolean running;
    private volatile HttpURLConnection events;
    private volatile String status = "";
    private Thread loop;
    private ConnectivityManager.NetworkCallback netCallback;
    private Screenshots screenshots;

    static void start(Context c) {
        if (Config.load(c) == null) return;
        try { c.startForegroundService(new Intent(c, SyncService.class)); }
        catch (Exception e) { State.status(c, "No se pudo iniciar el servicio: " + e.getMessage()); }
    }

    static void restart(Context c) {
        c.stopService(new Intent(c, SyncService.class));
        start(c);
    }

    static boolean isAlive() { return alive; }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Sincronización", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        startForeground(NOTIFICATION, notification("Conectando…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        alive = true;
        instance = this;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (loop == null) {
            running = true;
            loop = new Thread(this::run, "sync-events");
            loop.start();
            registerNetwork();
        }
        // También en cada arranque posterior: el permiso de fotos puede llegar después de crear el servicio.
        if (screenshots == null) try { screenshots = Screenshots.register(this); } catch (Exception ignored) {}
        return START_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        alive = false;
        instance = null;
        if (screenshots != null) try { screenshots.unregister(); } catch (Exception ignored) {}
        if (netCallback != null) try { getSystemService(ConnectivityManager.class).unregisterNetworkCallback(netCallback); } catch (Exception ignored) {}
        kick();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    private void registerNetwork() {
        netCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { kick(); }
            @Override public void onLost(Network n) { kick(); }
        };
        NetworkRequest req = new NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
        try { getSystemService(ConnectivityManager.class).registerNetworkCallback(req, netCallback); } catch (Exception ignored) {}
    }

    /** Corta la conexión actual y despierta la espera para reconectar ya. */
    private void kick() {
        HttpURLConnection c = events;
        if (c != null) new Thread(c::disconnect).start();
        synchronized (wake) { wake.notifyAll(); }
    }

    private void run() {
        long delay = 2000;
        while (running) {
            Config cfg = Config.load(this);
            if (cfg == null) { stopSelf(); return; }
            if (!cfg.identity().equals(State.prefs(this).getString("identity", null))) State.reset(this, cfg.identity());
            HttpURLConnection c = null;
            try {
                c = Live.open(cfg, Live.EVENTS);
                c.setRequestProperty("Accept", "text/event-stream");
                c.setReadTimeout(90000); // latido del servidor cada 25 s
                events = c;
                int code = c.getResponseCode();
                if (code == 401 || code == 403) throw new SyncException("El servidor rechazó el token del dispositivo.");
                if (code != 200) throw new SyncException("Canal de avisos: HTTP " + code);
                setStatus("Conectado");
                delay = 2000;
                check(cfg); // reconciliar tras (re)conectar
                BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                String line, evt = null;
                while (running && (line = in.readLine()) != null) {
                    if (line.startsWith("event:")) evt = line.substring(6).trim();
                    else if (line.startsWith("data:") && "live".equals(evt)) check(cfg);
                    else if (line.isEmpty()) evt = null;
                }
            } catch (SyncException e) {
                setStatus("Error: " + e.getMessage());
                delay = Math.max(delay, 60000);
            } catch (Exception e) {
                if (running) setStatus("Sin conexión; reintentando…");
            } finally {
                events = null;
                if (c != null) c.disconnect();
            }
            if (!running) return;
            synchronized (wake) { try { wake.wait(delay); } catch (InterruptedException e) { return; } }
            delay = Math.min(delay * 2, 120000);
        }
    }

    private void check(Config cfg) {
        try {
            String msg = Live.pull(this, cfg);
            if (msg != null) setStatus(msg + " a las " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
        } catch (SyncException e) { setStatus("Error: " + e.getMessage()); }
    }

    static void notifyStatus(Context c, String s) {
        State.status(c, s);
        SyncService svc = instance;
        if (svc != null) svc.setStatus(s);
    }

    private void setStatus(String s) {
        if (s.equals(status)) return;
        status = s;
        State.status(this, s);
        try { getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(s)); } catch (Exception ignored) {}
    }

    private Notification notification(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent send = PendingIntent.getActivity(this, 1,
            new Intent(this, SendActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("Portapapeles sincronizado")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(new Notification.Action.Builder(null, "Enviar al PC", send).build())
            .build();
    }
}
