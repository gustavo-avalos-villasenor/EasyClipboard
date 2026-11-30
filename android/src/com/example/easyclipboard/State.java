package com.example.easyclipboard;

import android.content.Context;
import android.content.SharedPreferences;

/** Estado no secreto: nunca guarda el contenido, solo ids y huellas. */
final class State {
    private State() {}

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("state", Context.MODE_PRIVATE); }

    static void status(Context c, String text) { prefs(c).edit().putString("status", text).apply(); }
    static String status(Context c) { return prefs(c).getString("status", "Sin configurar"); }

    /** Al cambiar de servidor o clave: lo que haya ahora en el servidor se considera ya visto (no pisa el portapapeles). */
    static void reset(Context c, String identity) {
        prefs(c).edit().clear().putString("identity", identity).putBoolean("fresh", true).commit();
    }
}
