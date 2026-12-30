package com.imageblur.app;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.view.accessibility.*;
import java.util.*;

/** يلتقط الشاشة بشكل دوري ويضع تشويشاً فوق صور النساء. النظام يبقيه شغالاً ويعيده بعد إعادة التشغيل. */
public final class BlurService extends AccessibilityService {
    static volatile boolean running, broken;
    private static final String TAG = "BlurSvc";
    // أندرويد 14 فأعلى يسمح بتصوير نافذة التطبيق بدون طبقة التشويش التي فوقها
    private static final boolean PER_WINDOW = Build.VERSION.SDK_INT >= 34;
    private static final int INTERVAL = Build.VERSION.SDK_INT == 30 ? 1050 : PER_WINDOW ? 345 : 400;

    static final class Box {
        Rect area; RectF face; Bitmap patch; int[] ring; long born = SystemClock.uptimeMillis();
        Spot spot;                       // عنصر الشاشة الذي تتبعه البقعة أثناء التمرير
        volatile int dx, dy;
        volatile boolean gone;
    }
    /** عنصر من شاشة التطبيق ومكانه لحظة اللقطة. */
    private static final class Spot { AccessibilityNodeInfo node; Rect at; Rect scroller; int depth; boolean image; }
    private static final class State { int[] sig; long at; List<Spot> spots = Collections.emptyList(); long spotsAt; List<Box> boxes = new ArrayList<>(); }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<Integer, State> states = new HashMap<>();   // يُستعمل من خيط العمل فقط
    private final Map<Integer, String> owner = new HashMap<>();
    private final Runnable tick = this::tick;
    private HandlerThread thread;
    private Handler work;
    private Detector detector;
    private Overlay overlay;
    private HandlerThread trackThread;
    private Handler track;
    private final Runnable follow = this::follow;
    private volatile List<Box> shown = Collections.emptyList();
    private volatile long lastMove;
    private long lastShot, busySince;
    private int pending;

    @Override protected void onServiceConnected() {
        overlay = new Overlay(this);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.setFitInsetsTypes(0);
        ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(overlay, p);
        thread = new HandlerThread("blur");
        thread.start();
        trackThread = new HandlerThread("follow", android.os.Process.THREAD_PRIORITY_DISPLAY);
        trackThread.start();
        track = new Handler(trackThread.getLooper());
        work = new Handler(thread.getLooper());
        work.post(() -> {
            try { detector = new Detector(this); broken = false; tick(); }
            catch (Throwable e) { broken = true; Log.e(TAG, "init", e); }
        });
        running = true;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (work == null || detector == null) return;
        if (e.getEventType() == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            lastMove = SystemClock.uptimeMillis();
            // بقع بلا عنصر نتبعه: نحركها بالمسافة التي يعلنها التطبيق
            int sx = e.getScrollDeltaX(), sy = e.getScrollDeltaY();
            if (sx != -1 || sy != -1) for (Box b : shown) if (b.spot == null) { b.dx -= sx; b.dy -= sy; }
            wakeFollow();
        }
        schedule(0);
    }

    @Override public void onInterrupt() {}

    @Override public boolean onUnbind(android.content.Intent i) { stop(); return super.onUnbind(i); }
    @Override public void onDestroy() { stop(); super.onDestroy(); }

    private void stop() {
        running = false;
        if (overlay != null) { try { ((WindowManager) getSystemService(WINDOW_SERVICE)).removeViewImmediate(overlay); } catch (Exception ignored) {} overlay = null; }
        if (thread != null) {
            work.removeCallbacksAndMessages(null);
            work.post(() -> { if (detector != null) detector.close(); detector = null; });
            thread.quitSafely(); thread = null;
            track.removeCallbacksAndMessages(null);
            trackThread.quitSafely();
        }
    }

    private void schedule(long delay) {
        long wait = Math.max(delay, lastShot + INTERVAL - SystemClock.uptimeMillis());
        work.removeCallbacks(tick);
        work.postDelayed(tick, Math.max(0, wait));
    }

    private void tick() {
        if (detector == null) return;
        long now = SystemClock.uptimeMillis();
        if (pending > 0 && now - busySince < 3000) { schedule(INTERVAL); return; }
        if (!Prefs.on(this) || !((PowerManager) getSystemService(Context.POWER_SERVICE)).isInteractive()) {
            if (!states.isEmpty()) { states.clear(); publish(); }
            schedule(1500);
            return;
        }
        lastShot = busySince = now;
        pending = 0;
        boolean relevant = false;
        try {
            List<AccessibilityWindowInfo> list = chosen();
            relevant = !list.isEmpty();
            if (PER_WINDOW) shootWindows(list);
            else if (relevant) shootScreen();
            else if (!states.isEmpty()) { states.clear(); publish(); }
        } catch (RuntimeException e) { Log.w(TAG, "shot", e); }
        // خارج التطبيقات المختارة ننتظر فقط، وفتح نافذة جديدة يوقظنا فوراً
        schedule(relevant ? INTERVAL : 1500);
    }

    /** النوافذ الظاهرة التابعة للتطبيقات المختارة. */
    private List<AccessibilityWindowInfo> chosen() {
        List<AccessibilityWindowInfo> list = new ArrayList<>();
        Set<String> apps = Prefs.apps(this);
        Set<Integer> seen = new HashSet<>();
        DisplayMarker screen = new DisplayMarker(this);
        for (AccessibilityWindowInfo w : getWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            Rect b = new Rect();
            w.getBoundsInScreen(b);
            if ((long) b.width() * b.height() * 12 < screen.area) continue;
            seen.add(w.getId());
            String pkg = owner.get(w.getId());
            if (pkg == null) {
                AccessibilityNodeInfo root = w.getRoot();
                if (root == null || root.getPackageName() == null) continue;
                owner.put(w.getId(), pkg = root.getPackageName().toString());
            }
            if (apps.contains(pkg)) list.add(w);
            if (list.size() == 3) break;
        }
        owner.keySet().retainAll(seen);
        return list;
    }

    private void wakeFollow() { track.removeCallbacks(follow); track.post(follow); }

    /** يلحق البقع بعناصرها بين لقطة وأخرى: كل إطار تقريباً أثناء الحركة، وأبطأ عند السكون. */
    private void follow() {
        List<Box> list = shown;
        if (list.isEmpty()) return;
        boolean moved = false;
        for (Box b : list) moved |= place(b);
        if (moved) {
            lastMove = SystemClock.uptimeMillis();
            Overlay o = overlay;
            if (o != null) o.postInvalidateOnAnimation();
        }
        track.removeCallbacks(follow);
        track.postDelayed(follow, SystemClock.uptimeMillis() - lastMove < 400 ? 8 : 50);
    }

    private static boolean place(Box b) {
        if (b.spot == null) return false;
        boolean gone = true;
        int dx = b.dx, dy = b.dy;
        try {
            if (b.spot.node.refresh() && b.spot.node.isVisibleToUser()) {
                Rect r = new Rect();
                b.spot.node.getBoundsInScreen(r);
                // العنصر المقصوص عند حافة الشاشة تتحرك منه حافة واحدة، فنأخذ الأكبر حركة
                dx = shift(r.left - b.spot.at.left, r.right - b.spot.at.right);
                dy = shift(r.top - b.spot.at.top, r.bottom - b.spot.at.bottom);
                gone = r.isEmpty();
            }
        } catch (RuntimeException ignored) {}
        if (dx == b.dx && dy == b.dy && gone == b.gone) return false;
        b.dx = dx; b.dy = dy; b.gone = gone;
        return true;
    }

    private static int shift(int a, int b) { return Math.abs(a) >= Math.abs(b) ? a : b; }

    private static void collect(AccessibilityNodeInfo n, int depth, Rect scroller, List<Spot> out) {
        if (n == null || out.size() >= 350 || depth > 45 || !n.isVisibleToUser()) return;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.isEmpty()) return;
        if (n.isScrollable()) scroller = r;
        else {
            Spot s = new Spot();
            s.node = n; s.at = r; s.scroller = scroller; s.depth = depth;
            CharSequence c = n.getClassName();
            s.image = c != null && c.toString().contains("Image");
            out.add(s);
        }
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), depth + 1, scroller, out);
    }

    /** أنسب عنصر يحتوي الوجه: داخل منطقة تمرير أولاً، ثم الأعمق. */
    private static Spot spotFor(List<Spot> all, RectF face, boolean imageOnly) {
        Spot best = null; int top = -1;
        for (Spot s : all) {
            if (imageOnly && !(s.image && s.at.height() > face.height() * 1.2f && s.at.width() > face.width())) continue;
            if (!s.at.contains((int) face.centerX(), (int) face.centerY())) continue;
            int score = (s.scroller != null ? 1000 : 0) + s.depth;
            if (score >= top) { top = score; best = s; }
        }
        return best;
    }

    private void shootWindows(List<AccessibilityWindowInfo> list) {
        Set<Integer> ids = new HashSet<>();
        for (AccessibilityWindowInfo w : list) ids.add(w.getId());
        if (states.keySet().retainAll(ids)) publish();
        pending = list.size();
        for (AccessibilityWindowInfo w : list) {
            Rect b = new Rect();
            w.getBoundsInScreen(b);
            // أماكن العناصر قبل اللقطة مباشرة، حتى تطابق الصورة
            State s = states.computeIfAbsent(w.getId(), k -> new State());
            long now = SystemClock.uptimeMillis();
            if (now - s.spotsAt > 2000 || lastMove >= s.spotsAt - 500) {
                List<Spot> spots = new ArrayList<>();
                try { collect(w.getRoot(), 0, null, spots); } catch (RuntimeException e) { Log.w(TAG, "nodes", e); }
                s.spots = spots; s.spotsAt = now;
            }
            takeScreenshotOfWindow(w.getId(), work::post, new Shot(w.getId(), b));
        }
    }

    private void shootScreen() {
        pending = 1;
        takeScreenshot(Display.DEFAULT_DISPLAY, work::post, new Shot(0, null));
    }

    private static final class DisplayMarker {
        final long area;
        DisplayMarker(Context c) { android.util.DisplayMetrics m = c.getResources().getDisplayMetrics(); area = (long) m.widthPixels * m.heightPixels; }
    }

    private final class Shot implements TakeScreenshotCallback {
        final int id; final Rect where;
        Shot(int id, Rect where) { this.id = id; this.where = where; }

        @Override public void onSuccess(ScreenshotResult r) {
            Bitmap soft = null;
            try (HardwareBuffer2 hb = new HardwareBuffer2(r)) {
                Bitmap hard = Bitmap.wrapHardwareBuffer(hb.buffer, r.getColorSpace());
                if (hard != null) { soft = hard.copy(Bitmap.Config.ARGB_8888, false); hard.recycle(); }
            }
            try { if (soft != null && detector != null) analyse(id, where, soft); }
            catch (Throwable e) { Log.e(TAG, "analyse", e); }
            finally { if (soft != null) soft.recycle(); done(); }
        }

        @Override public void onFailure(int code) {
            // 3 = طلب مبكر. غير ذلك (مثل نافذة محمية) نرفع التشويش القديم
            if (code != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && states.remove(id) != null) publish();
            done();
        }

        private void done() { if (pending > 0) pending--; }
    }

    private static final class HardwareBuffer2 implements AutoCloseable {
        final android.hardware.HardwareBuffer buffer;
        HardwareBuffer2(ScreenshotResult r) { buffer = r.getHardwareBuffer(); }
        @Override public void close() { buffer.close(); }
    }

    private void analyse(int id, Rect where, Bitmap bmp) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        State s = states.computeIfAbsent(id, k -> new State());
        int[] sig = signature(bmp);
        if (s.sig != null && t0 - s.at < 2000 && same(s.sig, sig)) return;   // الشاشة ثابتة، نوفر البطارية
        s.sig = sig; s.at = t0;

        float k = where == null ? 1f : where.width() / (float) bmp.getWidth();
        int ox = where == null ? 0 : where.left, oy = where == null ? 0 : where.top;
        List<Box> next = new ArrayList<>();
        // قبل أندرويد 14 اللقطة تحتوي تشويشنا نفسه، فنبقيه ما دام محيطه لم يتغير
        if (!PER_WINDOW) for (Box b : s.boxes)
            if (t0 - b.born < 8000 && close(b.ring, ring(bmp, b.area))) next.add(b);
        int kept = next.size();

        float limit = Prefs.strict(this) ? .2f : .5f;
        boolean body = Prefs.body(this);
        List<Detector.Face> faces = detector.find(bmp);
        build(s, bmp, faces, next, kept, k, ox, oy, limit, body);
        long quick = SystemClock.uptimeMillis() - t0;
        // التشويش السريع أولاً، ثم التصحيح بالنموذج الأدق
        if (detector.refine(faces)) {
            next = new ArrayList<>(next.subList(0, kept));
            build(s, bmp, faces, next, kept, k, ox, oy, limit, body);
        }
        StringBuilder log = new StringBuilder();
        for (Detector.Face f : faces) log.append(String.format(Locale.US, " %.2f%s@%d,%d", f.female, f.sure ? "" : "?", (int) (f.box.centerX() * k) + ox, (int) (f.box.centerY() * k) + oy));
        Log.i(TAG, "faces=" + faces.size() + " blurred=" + next.size() + " quick=" + quick + " ms=" + (SystemClock.uptimeMillis() - t0) + log);
    }

    private void build(State s, Bitmap bmp, List<Detector.Face> faces, List<Box> next, int kept, float k, int ox, int oy, float base, boolean body) {
        for (Detector.Face f : faces) {
            RectF scr = new RectF(f.box.left * k + ox, f.box.top * k + oy, f.box.right * k + ox, f.box.bottom * k + oy);
            float limit = f.sure ? base : Math.min(base, .35f), need = limit;
            for (Box b : s.boxes) if (Detector.iou(b.face, scr) > .3f) need = limit * .8f;   // يمنع الرمش
            if (f.female < need) continue;
            boolean covered = false;
            for (int i = 0; i < kept; i++) covered |= next.get(i).area.contains((int) scr.centerX(), (int) scr.centerY());
            if (covered) continue;
            Rect a = area(f.box, bmp, body);
            Spot image = spotFor(s.spots, scr, true);
            if (image != null) {      // لا نتجاوز حدود الصورة نفسها
                Rect lim = new Rect((int) ((image.at.left - ox) / k), (int) ((image.at.top - oy) / k), (int) ((image.at.right - ox) / k), (int) ((image.at.bottom - oy) / k));
                if (!a.intersect(lim)) continue;
            }
            for (Detector.Face m : faces) if (m != f && m.female < base * .8f) spare(a, f.box, m.box);
            if (a.width() < 4 || a.height() < 4) continue;
            Box b = new Box();
            b.face = scr;
            b.spot = image != null ? image : spotFor(s.spots, scr, false);
            b.patch = patch(bmp, a);
            b.ring = PER_WINDOW ? null : ring(bmp, a);
            b.area = new Rect((int) (a.left * k) + ox, (int) (a.top * k) + oy, (int) Math.ceil(a.right * k) + ox, (int) Math.ceil(a.bottom * k) + oy);
            next.add(b);
        }
        s.boxes = next;
        publish();
    }

    /** منطقة التشويش: الوجه والشعر، أو تقدير لمكان الجسم تحت الوجه. */
    private static Rect area(RectF f, Bitmap bmp, boolean body) {
        float w = f.width(), h = f.height(), cx = f.centerX();
        // الصور الشخصية الصغيرة: لا نغطي النص الذي تحتها
        boolean whole = body && w > bmp.getWidth() * .06f;
        float side = whole ? 1.5f * w : .95f * w;
        Rect r = new Rect((int) (cx - side), (int) (f.top - .75f * h), (int) (cx + side), (int) (f.bottom + (whole ? 6f : .6f) * h));
        if (!r.intersect(0, 0, bmp.getWidth(), bmp.getHeight())) r.setEmpty();
        return r;
    }

    /** يقص المنطقة حتى لا تغطي وجه رجل بجانب المرأة أو تحتها. */
    private static void spare(Rect a, RectF f, RectF m) {
        if (!RectF.intersects(new RectF(a), m)) return;
        float dx = m.centerX() - f.centerX(), dy = m.centerY() - f.centerY();
        if (Math.abs(dx) * 1.3f >= Math.abs(dy)) {
            if (dx > 0) a.right = (int) Math.max(f.right, Math.min(a.right, m.left - .15f * m.width()));
            else a.left = (int) Math.min(f.left, Math.max(a.left, m.right + .15f * m.width()));
        } else if (dy > 0) a.bottom = (int) Math.max(f.bottom, Math.min(a.bottom, m.top - .4f * m.height()));
        else a.top = (int) Math.min(f.top, Math.max(a.top, m.bottom));
    }

    private static Bitmap patch(Bitmap bmp, Rect a) {
        Bitmap cut = Bitmap.createBitmap(bmp, a.left, a.top, a.width(), a.height());
        int c = 5, r = Math.max(2, Math.min(16, Math.round(5f * a.height() / a.width())));
        Bitmap mid = Bitmap.createScaledBitmap(cut, c * 6, r * 6, true);
        Bitmap out = Bitmap.createScaledBitmap(mid, c, r, true);
        if (cut != bmp) cut.recycle();
        mid.recycle();
        return out;
    }

    private static int[] signature(Bitmap b) {
        int[] s = new int[32 * 64];
        for (int i = 0; i < s.length; i++) s[i] = b.getPixel((i % 32 * 2 + 1) * b.getWidth() / 64, (i / 32 * 2 + 1) * b.getHeight() / 128);
        return s;
    }

    private static int diff(int a, int b) {
        return Math.abs((a >> 16 & 255) - (b >> 16 & 255)) + Math.abs((a >> 8 & 255) - (b >> 8 & 255)) + Math.abs((a & 255) - (b & 255));
    }

    private static boolean same(int[] a, int[] b) {
        int changed = 0;
        for (int i = 0; i < a.length; i++) if (diff(a[i], b[i]) > 24 && ++changed > 6) return false;
        return true;
    }

    private static int[] ring(Bitmap b, Rect a) {
        int[] s = new int[64];
        for (int i = 0; i < 16; i++) {
            int x = a.left + a.width() * i / 15, y = a.top + a.height() * i / 15;
            s[i] = at(b, x, a.top - 8); s[16 + i] = at(b, x, a.bottom + 8);
            s[32 + i] = at(b, a.left - 8, y); s[48 + i] = at(b, a.right + 8, y);
        }
        return s;
    }

    private static int at(Bitmap b, int x, int y) {
        return b.getPixel(Math.max(0, Math.min(b.getWidth() - 1, x)), Math.max(0, Math.min(b.getHeight() - 1, y)));
    }

    private static boolean close(int[] a, int[] b) {
        int changed = 0;
        for (int i = 0; i < a.length; i++) if (diff(a[i], b[i]) > 60) changed++;
        return changed < 20;
    }

    private void publish() {
        List<Box> all = new ArrayList<>();
        for (State s : states.values()) all.addAll(s.boxes);
        Handler t = track;
        if (t == null) return;
        t.post(() -> {
            for (Box b : all) place(b);
            shown = all;
            ui.post(() -> { if (overlay != null) overlay.show(all); });
            wakeFollow();
        });
    }

    private static final class Overlay extends View {
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final int[] at = new int[2];
        private List<Box> boxes = Collections.emptyList();
        Overlay(Context c) { super(c); }
        void show(List<Box> b) { boxes = b; invalidate(); }
        @Override protected void onDraw(Canvas c) {
            getLocationOnScreen(at);
            c.translate(-at[0], -at[1]);
            for (Box b : boxes) {
                if (b.gone) continue;
                c.save();
                if (b.spot != null && b.spot.scroller != null) c.clipRect(b.spot.scroller);
                c.translate(b.dx, b.dy);
                c.drawBitmap(b.patch, null, b.area, p);
                c.restore();
            }
        }
    }
}
