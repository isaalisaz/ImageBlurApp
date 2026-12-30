package com.imageblur.app;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import java.io.*;
import java.nio.FloatBuffer;
import java.util.*;

/** يلقى الوجوه (YuNet) ثم يقدّر لكل وجه احتمال أنه امرأة. كله داخل الجهاز. */
final class Detector implements Closeable {
    static final class Face {
        final RectF box; final float score; float female;
        Face(RectF b, float s) { box = b; score = s; }
    }
    private static final int LONG = 832, G = 224, MAX_FACES = 12;
    private static final float[] MEAN = {.485f, .456f, .406f}, STD = {.229f, .224f, .225f};
    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession face, gender;
    private final int femaleIndex;
    private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);

    Detector(Context c) throws Exception {
        OrtSession.SessionOptions o = new OrtSession.SessionOptions();
        o.setIntraOpNumThreads(2);
        face = env.createSession(read(c, "face.onnx"), o);
        gender = env.createSession(read(c, "gender.onnx"), o);
        femaleIndex = Arrays.asList(new String(read(c, "labels.txt")).trim().split("\\s+")).indexOf("female");
        if (femaleIndex < 0) throw new IOException("labels");
    }

    private static byte[] read(Context c, String n) throws IOException {
        try (InputStream in = c.getAssets().open(n)) { return in.readAllBytes(); }
    }

    List<Face> find(Bitmap src) throws OrtException {
        float k = Math.min(1f, LONG / (float) Math.max(src.getWidth(), src.getHeight()));
        int w = Math.max(1, Math.round(src.getWidth() * k)), h = Math.max(1, Math.round(src.getHeight() * k));
        int pw = (w + 31) / 32 * 32, ph = (h + 31) / 32 * 32;
        Bitmap in = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
        new Canvas(in).drawBitmap(src, null, new Rect(0, 0, w, h), smooth);
        int[] px = new int[pw * ph];
        in.getPixels(px, 0, pw, 0, 0, pw, ph);
        in.recycle();
        int n = px.length;
        float[] x = new float[3 * n];               // BGR من 0 إلى 255
        for (int i = 0; i < n; i++) { x[i] = px[i] & 255; x[n + i] = px[i] >> 8 & 255; x[2 * n + i] = px[i] >> 16 & 255; }

        List<Face> all = new ArrayList<>();
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), new long[]{1, 3, ph, pw});
             OrtSession.Result r = face.run(Collections.singletonMap("input", t))) {
            for (int s : new int[]{8, 16, 32}) {
                FloatBuffer cls = out(r, "cls_" + s), obj = out(r, "obj_" + s), bb = out(r, "bbox_" + s);
                int cols = pw / s, rows = ph / s;
                for (int i = 0; i < cols * rows; i++) {
                    float sc = (float) Math.sqrt(clamp(cls.get(i)) * clamp(obj.get(i)));
                    if (sc < .6f) continue;
                    float cx = (i % cols + bb.get(4 * i)) * s, cy = (i / cols + bb.get(4 * i + 1)) * s;
                    float bw = (float) Math.exp(bb.get(4 * i + 2)) * s, bh = (float) Math.exp(bb.get(4 * i + 3)) * s;
                    all.add(new Face(new RectF((cx - bw / 2) / k, (cy - bh / 2) / k, (cx + bw / 2) / k, (cy + bh / 2) / k), sc));
                }
            }
        }
        all.sort((a, b) -> Float.compare(b.score, a.score));
        List<Face> keep = new ArrayList<>();
        for (Face f : all) {
            boolean dup = false;
            for (Face g : keep) if (iou(f.box, g.box) > .3f) { dup = true; break; }
            if (!dup) keep.add(f);
        }
        keep.sort((a, b) -> Float.compare(b.box.width(), a.box.width()));
        if (keep.size() > MAX_FACES) keep = new ArrayList<>(keep.subList(0, MAX_FACES));
        for (Face f : keep) f.female = female(src, f.box);
        return keep;
    }

    private float female(Bitmap src, RectF b) throws OrtException {
        float half = Math.max(b.width(), b.height()) * .8f;       // مربع بحجم 1.6 من الوجه
        Bitmap c = Bitmap.createBitmap(G, G, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(c);
        cv.drawColor(Color.BLACK);
        Matrix m = new Matrix();
        m.setRectToRect(new RectF(b.centerX() - half, b.centerY() - half, b.centerX() + half, b.centerY() + half),
                new RectF(0, 0, G, G), Matrix.ScaleToFit.FILL);
        // تصغير على مراحل للوجوه الكبيرة حتى لا تتكسر الصورة
        cv.drawBitmap(src, m, smooth);
        int[] px = new int[G * G];
        c.getPixels(px, 0, G, 0, 0, G, G);
        c.recycle();
        float[] x = new float[3 * px.length];
        for (int i = 0; i < px.length; i++) for (int ch = 0; ch < 3; ch++)
            x[ch * px.length + i] = ((px[i] >> (16 - 8 * ch) & 255) / 255f - MEAN[ch]) / STD[ch];
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), new long[]{1, 3, G, G});
             OrtSession.Result r = gender.run(Collections.singletonMap(gender.getInputNames().iterator().next(), t))) {
            FloatBuffer o = ((OnnxTensor) r.get(0)).getFloatBuffer();
            return (float) (1 / (1 + Math.exp(o.get(1 - femaleIndex) - o.get(femaleIndex))));
        }
    }

    private static FloatBuffer out(OrtSession.Result r, String n) { return ((OnnxTensor) r.get(n).get()).getFloatBuffer(); }
    private static float clamp(float v) { return Math.max(0, Math.min(1, v)); }

    static float iou(RectF a, RectF b) {
        float w = Math.min(a.right, b.right) - Math.max(a.left, b.left), h = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
        if (w <= 0 || h <= 0) return 0;
        return w * h / (a.width() * a.height() + b.width() * b.height() - w * h);
    }

    @Override public void close() {
        try { face.close(); gender.close(); } catch (OrtException ignored) {}
    }
}
