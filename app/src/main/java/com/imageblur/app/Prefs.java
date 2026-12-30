package com.imageblur.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;

final class Prefs {
    static SharedPreferences of(Context c) { return c.getSharedPreferences("blur", Context.MODE_PRIVATE); }
    static boolean on(Context c) { return of(c).getBoolean("on", true); }
    static boolean body(Context c) { return of(c).getBoolean("body", true); }
    static boolean strict(Context c) { return of(c).getBoolean("strict2", false); }
    /** التطبيقات التي نعمل فيها فقط. أي تطبيق آخر لا تُلتقط شاشته أصلاً. */
    static final Set<String> DEFAULT = new HashSet<>(Arrays.asList(
            "com.google.android.googlequicksearchbox", "com.android.chrome", "com.sec.android.app.sbrowser",
            "org.mozilla.firefox", "com.microsoft.emmx", "com.opera.browser", "com.opera.mini.native", "com.brave.browser",
            "com.duckduckgo.mobile.android", "com.google.android.youtube", "com.instagram.android", "com.instagram.barcelona",
            "com.facebook.katana", "com.facebook.lite", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
            "com.zhiliaoapp.musically.go", "com.snapchat.android", "com.twitter.android", "com.pinterest", "com.reddit.frontpage"));
    static Set<String> apps(Context c) { return of(c).getStringSet("apps", DEFAULT); }
    private Prefs() {}
}
