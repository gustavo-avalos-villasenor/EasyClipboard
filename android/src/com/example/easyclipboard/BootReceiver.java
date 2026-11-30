package com.example.easyclipboard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        SyncService.start(c);
        KeepAliveJob.schedule(c);
    }
}
