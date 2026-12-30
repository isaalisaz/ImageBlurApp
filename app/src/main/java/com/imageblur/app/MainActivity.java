package com.imageblur.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class MainActivity extends Activity {
    private static final int INK = 0xFF12332B, GREEN = 0xFF1F6F5C, SOFT = 0xFFEEF4F1, GREY = 0xFF4E625C;
    private TextView state, hint;
    private Button open;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable refresh = new Runnable() { public void run() { status(); h.postDelayed(this, 1000); } };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().getDecorView().setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        LinearLayout root = col(Color.WHITE, 20);
        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        LinearLayout top = card(root, INK);
        text(top, "حاجب الصور", 16, 0xFFB9D3CA, false);
        state = text(top, "", 26, Color.WHITE, true);
        hint = text(top, "", 16, 0xFFDCE9E4, false);
        open = button(top, "افتح إعدادات إمكانية الوصول", v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        LinearLayout set = card(root, SOFT);
        text(set, "الإعدادات", 18, INK, true);
        toggle(set, "التشويش شغال", "on", true);
        toggle(set, "تغطية الجسم مع الوجه", "body", true);
        toggle(set, "وضع صارم: يلتقط نساء أكثر، لكنه يغطي رجالاً أكثر", "strict2", false);

        text(set, "يعمل فقط في التطبيقات التي تختارها: البحث والمتصفحات ومواقع التواصل. غيرها لا يراه أبداً.", 16, GREY, false);
        button(set, "اختر التطبيقات", v -> pickApps());

        LinearLayout keep = card(root, SOFT);
        text(keep, "إذا كان التفعيل مقفلاً", 18, INK, true);
        text(keep, "افتح معلومات التطبيق، ثم النقاط الثلاث في الأعلى، ثم «السماح بالإعدادات المقيّدة». بعدها ارجع وفعّل الخدمة.\n\nوحتى يبقى شغالاً، اختر من صفحة البطارية «غير مقيّد».", 16, GREY, false);
        button(keep, "افتح معلومات التطبيق", v -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))));

        text(root, "نسخة تجريبية. قد تفوّت صورة، أو تظهر الصورة لحظة قبل التشويش. لا تُحفظ أي صورة، والتطبيق لا يملك إذن الإنترنت.", 14, GREY, false);
        button(root, "رخص البرمجيات المستخدمة", v -> {
            try (java.io.InputStream in = getAssets().open("licenses.txt")) {
                new android.app.AlertDialog.Builder(this).setMessage(new String(in.readAllBytes())).show();
            } catch (java.io.IOException ignored) {}
        });
    }

    @Override protected void onResume() { super.onResume(); refresh.run(); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(refresh); }

    private void status() {
        boolean run = BlurService.running, on = Prefs.on(this);
        state.setText(BlurService.broken ? "حدث خطأ في التشغيل" : !run ? "غير مفعّل" : on ? "شغال" : "متوقف مؤقتاً");
        hint.setText(BlurService.broken ? "أوقف الخدمة وفعّلها من جديد." : !run ? "اختر «حاجب الصور» من القائمة وفعّله."
                : on ? "يعمل فقط داخل التطبيقات التي اخترتها." : "شغّله من الإعدادات بالأسفل.");
        open.setVisibility(run && !BlurService.broken ? View.GONE : View.VISIBLE);
    }

    private void pickApps() {
        android.content.pm.PackageManager pm = getPackageManager();
        Set<String> on = new HashSet<>(Prefs.apps(this));
        Map<String, String> found = new HashMap<>();
        for (android.content.pm.ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0))
            if (!r.activityInfo.packageName.equals(getPackageName())) found.put(r.activityInfo.packageName, r.loadLabel(pm).toString());
        List<String> ids = new ArrayList<>(found.keySet());
        ids.sort(Comparator.comparing((String p) -> !on.contains(p)).thenComparing(found::get));
        String[] names = new String[ids.size()];
        boolean[] checked = new boolean[ids.size()];
        for (int i = 0; i < names.length; i++) { names[i] = found.get(ids.get(i)); checked[i] = on.contains(ids.get(i)); }
        new android.app.AlertDialog.Builder(this).setTitle("أين يعمل التشويش؟")
                .setMultiChoiceItems(names, checked, (d, i, c) -> { if (c) on.add(ids.get(i)); else on.remove(ids.get(i)); })
                .setPositiveButton("حفظ", (d, w) -> Prefs.of(this).edit().putStringSet("apps", on).apply())
                .setNegativeButton("إلغاء", null).show();
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout col(int color, int pad) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(pad), dp(pad), dp(pad), dp(pad));
        l.setBackgroundColor(color);
        return l;
    }

    private LinearLayout card(LinearLayout to, int color) {
        LinearLayout l = col(color, 18);
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(16));
        l.setBackground(g);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = dp(16);
        to.addView(l, p);
        return l;
    }

    private TextView text(LinearLayout to, String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color); t.setLineSpacing(0, 1.2f);
        if (bold) t.setTypeface(null, 1);
        t.setPadding(0, 0, 0, dp(8));
        to.addView(t);
        return t;
    }

    private Button button(LinearLayout to, String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s); b.setTextSize(16); b.setTextColor(Color.WHITE); b.setAllCaps(false); b.setStateListAnimator(null);
        GradientDrawable g = new GradientDrawable();
        g.setColor(GREEN); g.setCornerRadius(dp(12));
        b.setBackground(g);
        b.setPadding(dp(14), dp(12), dp(14), dp(12));
        b.setOnClickListener(l);
        to.addView(b, new LinearLayout.LayoutParams(-1, -2));
        return b;
    }

    @SuppressWarnings("UseSwitchCompatOrMaterialCode")
    private void toggle(LinearLayout to, String s, String key, boolean def) {
        Switch w = new Switch(this);
        w.setText(s); w.setTextSize(16); w.setTextColor(INK); w.setMinHeight(dp(52));
        w.setChecked(Prefs.of(this).getBoolean(key, def));
        w.setOnCheckedChangeListener((v, c) -> Prefs.of(this).edit().putBoolean(key, c).apply());
        to.addView(w, new LinearLayout.LayoutParams(-1, -2));
    }
}
