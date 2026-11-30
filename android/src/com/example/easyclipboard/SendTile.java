package com.example.easyclipboard;

import android.app.PendingIntent;
import android.content.Intent;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Botón de Ajustes rápidos: «Enviar al PC». */
public final class SendTile extends TileService {
    @Override public void onStartListening() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(Config.load(this) == null ? Tile.STATE_UNAVAILABLE : Tile.STATE_ACTIVE);
        t.updateTile();
    }

    @Override public void onClick() {
        Intent i = new Intent(this, SendActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivityAndCollapse(PendingIntent.getActivity(this, 2, i, PendingIntent.FLAG_IMMUTABLE));
    }
}
