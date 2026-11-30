package com.example.easyclipboard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        // Solo al encender (no al actualizar la app): conectar Tailscale, sin la VPN siempre activa de Android, para
        // poder apagarla después y usar otra VPN (WireGuard). Sin Tailscale no hay sincronización ni ADB.
        if (Intent.ACTION_BOOT_COMPLETED.equals(i.getAction()) && State.prefs(c).getBoolean("tailscaleOnBoot", true)) {
            try {
                c.sendBroadcast(new Intent("com.tailscale.ipn.CONNECT_VPN").setClassName("com.tailscale.ipn", "com.tailscale.ipn.IPNReceiver"));
            } catch (Exception ignored) {}
        }
        SyncService.start(c);
        KeepAliveJob.schedule(c);
    }
}
