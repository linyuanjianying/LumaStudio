package studio.luma.photo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Collections;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/** Offline U²-NetP segmentation. Call on the editor's worker thread. */
public final class Cutout {
    private static final int SIDE = 320;
    private static final int AREA = SIDE * SIDE;
    private static final int MAX_PIXELS = 12_000_000;
    // The supported export has six auxiliary outputs; 1959 is the fused sigmoid, not logits.
    private static final String OUTPUT = "1959";

    private Cutout() {}

    public static Bitmap run(Context ctx, Bitmap source, float threshold, float feather)
            throws Exception {
        if (source == null || source.isRecycled()) {
            throw new IllegalArgumentException("原图不可用，请重新选择图片");
        }
        int w = source.getWidth(), h = source.getHeight();
        if ((long) w * h > MAX_PIXELS) {
            throw new IllegalArgumentException("图片超过 1200 万像素，请缩小后再抠图");
        }
        threshold = Float.isFinite(threshold) ? Math.max(.05f, Math.min(.95f, threshold)) : .5f;
        feather = Float.isFinite(feather) ? clamp(feather) : .25f;
        checkCancelled();
        Bitmap input = source;
        Bitmap output = null;
        boolean success = false;
        try {
            if (source.getConfig() == Bitmap.Config.HARDWARE) {
                input = source.copy(Bitmap.Config.ARGB_8888, true);
                if (input == null) throw new IllegalStateException("无法读取图片像素");
            }
            int[] guide = preview(input);
            float[] mask = predict(ctx, guide);
            checkCancelled();
            normalize(mask);
            Matte matte = new Matte(guide, mask, threshold, feather);
            // A hardware readback is already our own mutable copy; reuse it as the destination.
            output = input == source ? Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) : input;
            output.setHasAlpha(true);
            output.setDensity(source.getDensity());
            matte.render(input, output);
            success = true;
            return output;
        } catch (OrtException | IOException | LinkageError e) {
            throw new IllegalStateException("离线抠图模型加载或运行失败", e);
        } catch (OutOfMemoryError e) {
            throw new IllegalStateException("内存不足，请缩小图片后重试", e);
        } finally {
            if (!success && output != null) output.recycle();
            if (input != null && input != source && input != output) input.recycle();
        }
    }

    private static void checkCancelled() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("抠图已取消");
    }

    // Like rembg, resize the entire frame to a square, without padding or cropping. Filter
    // premultiplied pixels before compositing alpha so hidden RGB can't bleed into the input.
    private static int[] preview(Bitmap src) {
        int[] pixels = new int[AREA];
        Bitmap sample = Bitmap.createBitmap(SIDE * 2, SIDE * 2, Bitmap.Config.ARGB_8888);
        try {
            if (src.hasAlpha() && !src.isPremultiplied()) {
                // Canvas cannot draw unpremultiplied bitmaps. Read straight colors instead.
                for (int y = 0; y < SIDE; y++) {
                    int sy = (int) ((y + .5) * src.getHeight() / SIDE);
                    for (int x = 0; x < SIDE; x++) {
                        int sx = (int) ((x + .5) * src.getWidth() / SIDE);
                        pixels[y * SIDE + x] = src.getPixel(sx, sy);
                    }
                }
            } else {
                new Canvas(sample).drawBitmap(src, null, new Rect(0, 0, SIDE * 2, SIDE * 2),
                        new Paint(Paint.FILTER_BITMAP_FLAG));
                Bitmap small = Bitmap.createScaledBitmap(sample, SIDE, SIDE, true);
                try {
                    small.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE);
                } finally {
                    small.recycle();
                }
            }
        } finally {
            sample.recycle();
        }
        // Pick a neutral backdrop contrasting with the visible subject, including white/black art.
        long sum = 0, opacity = 0;
        for (int c : pixels) {
            int a = c >>> 24;
            opacity += a;
            sum += a * (red(c) + green(c) + blue(c));
        }
        if (opacity == 0) throw noSubject();
        int bg = sum > 3 * 128 * opacity ? 64 : 192;
        for (int i = 0; i < AREA; i++) {
            int c = pixels[i], a = c >>> 24;
            if (a == 255) continue;
            int b = bg * (255 - a) + 127;
            pixels[i] = rgb((red(c) * a + b) / 255, (green(c) * a + b) / 255,
                    (blue(c) * a + b) / 255);
        }
        return pixels;
    }

    private static FloatBuffer preprocess(int[] pixels) {
        // rembg's U2NetP session divides all channels by one image-wide RGB maximum
        // before ImageNet normalization. Guard black frames against division by zero.
        int peak = 1;
        for (int c : pixels) peak = Math.max(peak, Math.max(red(c), Math.max(green(c), blue(c))));
        float scale = 1f / peak;
        FloatBuffer values = ByteBuffer.allocateDirect(3 * AREA * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int i = 0; i < AREA; i++) {
            int c = pixels[i];
            values.put(i, (red(c) * scale - .485f) / .229f);
            values.put(AREA + i, (green(c) * scale - .456f) / .224f);
            values.put(2 * AREA + i, (blue(c) * scale - .406f) / .225f);
        }
        return values;
    }

    static void install(Context ctx,android.net.Uri uri)throws Exception {
        try(InputStream in=ctx.getContentResolver().openInputStream(uri)){
            if(in==null)throw new IOException("无法读取文件");
            java.io.BufferedInputStream input=new java.io.BufferedInputStream(in);input.mark(4);
            boolean apk=input.read()==80&&input.read()==75;input.reset();
            byte[] model;
            if(apk){
                try(var z=new java.util.zip.ZipInputStream(input)){
                    java.util.zip.ZipEntry entry;
                    do{entry=z.getNextEntry();if(entry==null)throw new IOException("请选择旧版映简 APK 或 u2netp.onnx");}while(!entry.getName().equals("assets/u2netp.onnx"));
                    model=verified(z);
                }
            }else model=verified(input);
            try(var out=ctx.openFileOutput("u2netp.onnx",Context.MODE_PRIVATE)){out.write(model);}
        }
    }
    static byte[] verified(InputStream stream)throws Exception{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] block=new byte[32768];int n;
        while((n=stream.read(block))!=-1){if(bytes.size()+n>5000000)throw new IOException("文件太大");bytes.write(block,0,n);}
        byte[] data=bytes.toByteArray();String hash=new java.math.BigInteger(1,java.security.MessageDigest.getInstance("SHA-256").digest(data)).toString(16);
        if(!hash.equals("309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8"))throw new IOException("请使用映简 1.6.0 的抠图模型");
        return data;
    }
    private static byte[] readModel(Context ctx) {
        try(InputStream in=ctx.openFileInput("u2netp.onnx")){return verified(in);}
        catch(Exception e){throw new IllegalStateException("请到抠图 → 导入模型，选择映简 1.6.0 APK 或原 u2netp.onnx");}
    }

    private static float[] predict(Context ctx, int[] guide) throws OrtException, IOException {
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions opts = new OrtSession.SessionOptions()) {
            opts.setIntraOpNumThreads(1);
            opts.setInterOpNumThreads(1);
            opts.setCPUArenaAllocator(false);
            try (OrtSession session = env.createSession(readModel(ctx), opts);
                 OnnxTensor input = OnnxTensor.createTensor(env, preprocess(guide),
                         new long[]{1, 3, SIDE, SIDE});
                 OrtSession.Result result = session.run(Collections.singletonMap("input.1", input),
                         Collections.singleton(OUTPUT))) {
                if (!(result.get(0) instanceof OnnxTensor tensor)
                        || !Arrays.equals(tensor.getInfo().getShape(), new long[]{1, 1, SIDE, SIDE})) {
                    throw new IllegalStateException("抠图模型输出尺寸异常");
                }
                FloatBuffer data = tensor.getFloatBuffer();
                if (data == null || data.remaining() != AREA) {
                    throw new IllegalStateException("抠图模型输出格式异常");
                }
                float[] mask = new float[AREA];
                data.get(mask);
                return mask;
            }
        }
    }

    private static void normalize(float[] mask) {
        float min = 1, max = 0;
        for (float p : mask) {
            if (!Float.isFinite(p)) throw new IllegalStateException("抠图模型输出无效");
            min = Math.min(min, p);
            max = Math.max(max, p);
        }
        // Don't stretch near-constant noise (e.g. a blank wall) into a confident foreground.
        if (max < .2f || max - min < .1f) throw noSubject();
        int count = 0;
        for (int i = 0; i < AREA; i++) {
            mask[i] = (mask[i] - min) / (max - min);
            if (mask[i] >= .5f) count++;
        }
        if (count < 6 || AREA - count < 6) throw noSubject();
    }

    private static IllegalArgumentException noSubject() {
        return new IllegalArgumentException("未识别到清晰主体，请换一张主体与背景对比更明显的图片");
    }

    /** Local color-line matting. Only the model-resolution maps are kept, not full-size masks. */
    private static final class Matte {
        private final float[] mask;
        private final float[] soft = new float[AREA];
        private final float[] fr = new float[AREA], fg = new float[AREA], fb = new float[AREA];
        private final float[] br = new float[AREA], bg = new float[AREA], bb = new float[AREA];
        private final float threshold, feather, below, above;

        Matte(int[] colors, float[] mask, float threshold, float feather) {
            this.mask = mask;
            this.threshold = threshold;
            this.feather = feather;
            float width = .10f + .40f * feather;
            below = .5f / Math.min(threshold, width);
            above = .5f / Math.min(1 - threshold, width);
            // Estimate foreground and background endpoints with a tent kernel. The soft
            // coverage also defines where the high-resolution guide may correct the silhouette.
            final int radius = 4;
            for (int i = 0; i < AREA; i++) {
                int x = i % SIDE, y = i / SIDE;
                float f = 0, b = 0;
                for (int v = Math.max(0, y - radius); v <= Math.min(SIDE - 1, y + radius); v++) {
                    int wy = radius + 1 - Math.abs(y - v);
                    for (int u = Math.max(0, x - radius); u <= Math.min(SIDE - 1, x + radius); u++) {
                        int j = v * SIDE + u, c = colors[j];
                        int weight = wy * (radius + 1 - Math.abs(x - u));
                        float wf = mask[j] * weight, wb = weight - wf;
                        f += wf;
                        b += wb;
                        fr[i] += wf * red(c);
                        fg[i] += wf * green(c);
                        fb[i] += wf * blue(c);
                        br[i] += wb * red(c);
                        bg[i] += wb * green(c);
                        bb[i] += wb * blue(c);
                    }
                }
                soft[i] = f / (f + b);
                f = Math.max(.0001f, f);
                b = Math.max(.0001f, b);
                fr[i] /= f;
                fg[i] /= f;
                fb[i] /= f;
                br[i] /= b;
                bg[i] /= b;
                bb[i] /= b;
            }
        }

        void render(Bitmap src, Bitmap dst) throws InterruptedException {
            int w = src.getWidth(), h = src.getHeight();
            int tw = Math.min(w, 4096), th = Math.min(h, 65536 / tw);
            int[] tile = new int[tw * th];
            float sx = (float) SIDE / w, sy = (float) SIDE / h;
            boolean visible = false;
            for (int left = 0; left < w; left += tw) {
                int cols = Math.min(tw, w - left);
                for (int top = 0; top < h; top += th) {
                    checkCancelled();
                    int rows = Math.min(th, h - top);
                    src.getPixels(tile, 0, cols, left, top, cols, rows);
                    for (int y = 0; y < rows; y++) {
                        float gy = Math.max(0, Math.min(SIDE - 1, (top + y + .5f) * sy - .5f));
                        int iy = Math.min(SIDE - 2, (int) gy);
                        for (int x = 0; x < cols; x++) {
                            int k = y * cols + x;
                            float gx = Math.max(0, Math.min(SIDE - 1, (left + x + .5f) * sx - .5f));
                            int ix = Math.min(SIDE - 2, (int) gx);
                            tile[k] = cut(tile[k], iy * SIDE + ix, gx - ix, gy - iy);
                            visible |= tile[k] != 0;
                        }
                    }
                    dst.setPixels(tile, 0, cols, left, top, cols, rows);
                }
            }
            if (!visible) throw noSubject();
        }

        private int cut(int c, int i, float x, float y) {
            int alpha = c >>> 24;
            if (alpha == 0) return 0;
            float p = sample(mask, i, x, y), m = sample(soft, i, x, y);
            p += (m - p) * feather * feather;
            float band = clamp((Math.min(m, 1 - m) - .025f) * 7);
            if (band > 0) {
                float r = sample(br, i, x, y), g = sample(bg, i, x, y), b = sample(bb, i, x, y);
                float dr = sample(fr, i, x, y) - r, dg = sample(fg, i, x, y) - g;
                float db = sample(fb, i, x, y) - b;
                float cr = red(c) - r, cg = green(c) - g, cb = blue(c) - b;
                float contrast = dr * dr + dg * dg + db * db;
                float q = clamp((cr * dr + cg * dg + cb * db) / (contrast + 1));
                // Ignore weak or unrelated colors. Trust a strong local match over an
                // interpolated model boundary, but allow deliberate softening by the user.
                float error = sq(cr - q * dr) + sq(cg - q * dg) + sq(cb - q * db);
                float confidence = band * contrast / (contrast + 1600 + 2 * error);
                float weight = confidence * (alpha / 255f);
                p += (q - p) * weight * (1 - .8f * feather);
                float clean = weight * (1 - q);
                c = rgb(Math.round(red(c) + (dr - cr) * clean),
                        Math.round(green(c) + (dg - cg) * clean),
                        Math.round(blue(c) + (db - cb) * clean));
            }
            float t = clamp(.5f + (p - threshold) * (p < threshold ? below : above));
            int a = Math.round(alpha * t * t * (3 - 2 * t));
            return a == 0 ? 0 : (a << 24) | (c & 0xffffff);
        }
    }

    private static float sample(float[] map, int i, float x, float y) {
        float top = map[i] + x * (map[i + 1] - map[i]);
        i += SIDE;
        float bottom = map[i] + x * (map[i + 1] - map[i]);
        return top + y * (bottom - top);
    }

    private static float sq(float x) { return x * x; }
    private static float clamp(float x) { return Math.max(0, Math.min(1, x)); }
    private static int red(int c) { return (c >>> 16) & 255; }
    private static int green(int c) { return (c >>> 8) & 255; }
    private static int blue(int c) { return c & 255; }
    private static int rgb(int r, int g, int b) { return 0xff000000 | (r << 16) | (g << 8) | b; }
}
