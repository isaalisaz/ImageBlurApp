package com.imageblur.app;

import android.app.Activity;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.widget.ImageView;

/** للفحص الآلي على المحاكي فقط، وليست في نسخة الجوال. */
public final class TestActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs.of(this).edit().putBoolean("body", getIntent().getBooleanExtra("body", false)).putBoolean("strict2", false)
                .putBoolean("on", getIntent().getBooleanExtra("on", true)).commit();
        Prefs.of(this).edit().putStringSet("apps", java.util.Collections.singleton(
                getIntent().getBooleanExtra("allow", true) ? getPackageName() : "com.example.other")).commit();
        if (getIntent().getBooleanExtra("feed", false)) {        // صفحة منشورات للتمرير
            android.widget.LinearLayout l = new android.widget.LinearLayout(this);
            l.setOrientation(1);
            for (int i = 0; i < 24; i++) {
                android.widget.TextView t = new android.widget.TextView(this);
                t.setText("منشور " + i); t.setTextSize(24); l.addView(t);
                ImageView p = new ImageView(this);
                try (java.io.InputStream in = getAssets().open("p" + i % 6 + ".png")) { p.setImageBitmap(BitmapFactory.decodeStream(in)); }
                catch (java.io.IOException e) { throw new RuntimeException(e); }
                l.addView(p, 900, 900);
            }
            android.widget.ScrollView s = new android.widget.ScrollView(this);
            s.addView(l); setContentView(s);
            return;
        }
        ImageView v = new ImageView(this);
        v.setScaleType(ImageView.ScaleType.FIT_XY);
        try (java.io.InputStream in = getAssets().open("montage.png")) { v.setImageBitmap(BitmapFactory.decodeStream(in)); }
        catch (java.io.IOException e) { throw new RuntimeException(e); }
        setContentView(v);
    }
}
