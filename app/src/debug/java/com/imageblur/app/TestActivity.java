package com.imageblur.app;

import android.app.Activity;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.widget.ImageView;

/** للفحص الآلي على المحاكي فقط، وليست في نسخة الجوال. */
public final class TestActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs.of(this).edit().putBoolean("body", getIntent().getBooleanExtra("body", false)).putBoolean("strict", false)
                .putBoolean("on", getIntent().getBooleanExtra("on", true)).commit();
        Prefs.of(this).edit().putStringSet("apps", java.util.Collections.singleton(
                getIntent().getBooleanExtra("allow", true) ? getPackageName() : "com.example.other")).commit();
        ImageView v = new ImageView(this);
        v.setScaleType(ImageView.ScaleType.FIT_XY);
        try (java.io.InputStream in = getAssets().open("montage.png")) { v.setImageBitmap(BitmapFactory.decodeStream(in)); }
        catch (java.io.IOException e) { throw new RuntimeException(e); }
        setContentView(v);
    }
}
