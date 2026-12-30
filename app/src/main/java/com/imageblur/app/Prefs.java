package com.imageblur.app;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    static SharedPreferences of(Context c) { return c.getSharedPreferences("blur", Context.MODE_PRIVATE); }
    static boolean on(Context c) { return of(c).getBoolean("on", true); }
    static boolean body(Context c) { return of(c).getBoolean("body", true); }
    static boolean strict(Context c) { return of(c).getBoolean("strict", true); }
    private Prefs() {}
}
