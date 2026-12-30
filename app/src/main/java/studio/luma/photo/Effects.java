package studio.luma.photo;

import android.graphics.Bitmap;
import android.graphics.Bitmap.Config;

/** CPU photo effects. Call from a worker thread; the source is never changed or recycled. */
public final class Effects {
    private static final long MAX_PIXELS = 12_000_000L;
    private Effects() {}

    static int minimum(String key) {
        return switch(key) {
            case "sharpen", "blur", "smooth", "vignette", "grain", "drop_shadow" -> 0;
            default -> -100;
        };
    }

    public static Bitmap adjust(Bitmap src, String key, float value) {
        requireBitmap(src); if (ExtraEffects.supports(key)) {checkPixels(src); range(value,minimum(key),100f,"调节值"); return ExtraEffects.render(src,key,value/100f);} requireAdjustKey(key); range(value, minimum(key), 100f, "调节值"); checkPixels(src);
        final int w = src.getWidth(), h = src.getHeight();
        if (isSimple(key)) {
            final int[] lut = new int[256];
            if ("brightness".equals(key)) {
                final float d = value * 2.55f;
                for (int i = 0; i < 256; i++) lut[i] = clamp(Math.round(i + d));
            } else if ("contrast".equals(key)) {
                final float f = (float) Math.pow((100f + value) / 100f, 2.0);
                for (int i = 0; i < 256; i++) lut[i] = clamp(Math.round((i - 128f) * f + 128f));
            } else {
                final float f = (float) Math.pow(2.0, value / 100f);
                for (int i = 0; i < 256; i++) lut[i] = clamp(Math.round(i * f));
            }
            return strips(src,(p,offset)->lutRgb(p,p,lut));
        }
        // Neighbourhood effects still need the whole frame for the two box passes.
        switch(key){
            case "blur","sharpen","smooth","clarity","dehaze" -> {
                int[] in=pixels(src,w,h),out=new int[in.length];
                transformAdjust(in,out,key,value/100f,w,h,0);
                return make(out,w,h,src);
            }
            default -> {return strips(src,(p,offset)->transformAdjust(p,p,key,value/100f,w,h,offset));}
        }
    }

    static Bitmap curve(Bitmap src,String channel,int shadows,int midtones,int highlights) {
        requireBitmap(src);checkPixels(src);
        int mask=ToneCurve.mask(channel),lut[]=ToneCurve.table(shadows,midtones,highlights);
        if(shadows==64&&midtones==128&&highlights==192)return src;
        return map(src,c->ToneCurve.apply(c,mask,lut));
    }

    static Bitmap hsl(Bitmap src,String band,int hue,int saturation,int lightness) {
        requireBitmap(src);checkPixels(src);
        float center=Hsl.center(band);
        range(hue,-180,180,"色相");range(saturation,-100,100,"饱和");range(lightness,-100,100,"明度");
        return hue==0&&saturation==0&&lightness==0?src:map(src,c->Hsl.apply(c,center,hue,saturation,lightness));
    }

    private static Bitmap map(Bitmap src,java.util.function.IntUnaryOperator fn) {
        int w=src.getWidth(),h=src.getHeight();
        Bitmap result=Bitmap.createBitmap(w,h,Config.ARGB_8888);result.setDensity(src.getDensity());
        int[] row=new int[w];
        for(int y=0;y<h;y++) {
            src.getPixels(row,0,w,0,y,w,1);
            for(int x=0;x<w;x++)row[x]=fn.applyAsInt(row[x]);
            result.setPixels(row,0,w,0,y,w,1);
        }
        return result;
    }

    public static Bitmap filter(Bitmap src, String key, float strength) {
        requireBitmap(src); requireFilterKey(key); range(strength, 0f, 100f, "滤镜强度"); checkPixels(src);
        final int w = src.getWidth(), h = src.getHeight();
        final float s = strength / 100f;
        if(!"auto".equals(key))return strips(src,(p,offset)->transformFilter(p,p,key,s));
        int[] in=pixels(src,w,h);auto(in,in,s);
        return make(in,w,h,src);
    }

    private interface Strip {void apply(int[] pixels,int offset);}
    private static Bitmap strips(Bitmap src,Strip fn){
        int w=src.getWidth(),h=src.getHeight(),rows=Math.min(h,Math.max(1,65536/w));
        int[] data=new int[w*rows];Bitmap out=Editor.blank(src);
        try{
            for(int y=0;y<h;y+=rows){
                int count=Math.min(h-y,rows);
                // Point operations never consult neighbours. Ignore padding on the last strip.
                src.getPixels(data,0,w,0,y,w,count);fn.apply(data,y*w);
                out.setPixels(data,0,w,0,y,w,count);
            }
            return out;
        }catch(RuntimeException|OutOfMemoryError e){out.recycle();throw e;}
    }

    public static Bitmap mosaic(Bitmap src, int block) {
        requireBitmap(src);
        if (block < 2 || block > 512) throw new IllegalArgumentException("马赛克块大小必须在2到512像素之间");
        checkPixels(src);
        final int w = src.getWidth(), h = src.getHeight();
        final int[] in = pixels(src, w, h), out = new int[in.length];
        for (int top = 0; top < h; top += block) for (int left = 0; left < w; left += block) {
            final int bottom = Math.min(h, top + block), right = Math.min(w, left + block);
            long a = 0, r = 0, g = 0, b = 0; int n = 0;
            for (int y = top; y < bottom; y++) for (int x = left; x < right; x++) {
                final int c = in[y * w + x]; a += c >>> 24; r += c >> 16 & 255; g += c >> 8 & 255; b += c & 255; n++;
            }
            final int color = (avg(a, n) << 24) | (avg(r, n) << 16) | (avg(g, n) << 8) | avg(b, n);
            for (int y = top; y < bottom; y++) for (int x = left; x < right; x++) out[y * w + x] = color;
        }
        return make(out, w, h, src);
    }

    private static void transformAdjust(int[] in, int[] out, String key, float v,int currentWidth,int currentHeight,int offset) {
        boolean spatial=key.equals("blur")||key.equals("smooth")||key.equals("sharpen");
        boolean clarity = key.equals("clarity");
        boolean dehaze = key.equals("dehaze");
        if (clarity || dehaze) {
            int radius = Math.max(1, Math.round(Math.min(currentWidth,currentHeight) / (clarity ? 60f : 30f)));
            box(in,out,currentWidth,currentHeight,radius);
        } else if(spatial){
            int rad=key.equals("sharpen")?1:Math.max(1,Math.round(Math.min(currentWidth,currentHeight)*v/55));
            box(in,out,currentWidth,currentHeight,rad);
        }
        for (int i = 0; i < in.length; i++) {
            final int c = in[i], a = c >>> 24;
            final float r0 = c >> 16 & 255, g0 = c >> 8 & 255, b0 = c & 255;
            float r = r0, g = g0, b = b0;
            if ("saturation".equals(key)) {
                final float y = .299f * r0 + .587f * g0 + .114f * b0, f = 1f + v;
                r = y + (r0 - y) * f; g = y + (g0 - y) * f; b = y + (b0 - y) * f;
            } else if ("temperature".equals(key)) {
                r += v * 75f; g += v * 2f; b -= v * 75f;
            } else if ("tint".equals(key)) {
                r -= v * 10f; g += v * 75f; b -= v * 10f;
            } else if ("highlights".equals(key) || "shadows".equals(key)
                    || "whites".equals(key) || "blacks".equals(key)) {
                final float l = (.299f * r0 + .587f * g0 + .114f * b0) / 255f;
                final float m;
                if ("highlights".equals(key) || "whites".equals(key)) {
                    m = smooth("whites".equals(key) ? .62f : .45f, 1f, l);
                } else {
                    m = 1f - smooth(0f, "blacks".equals(key) ? .38f : .55f, l);
                }
                final float amount = ("whites".equals(key) || "blacks".equals(key)) ? 135f : 105f;
                r += v * amount * m; g += v * amount * m; b += v * amount * m;
            } else if ("vibrance".equals(key)) {
                // Protect already-saturated pixels, as opposed to linear saturation.
                final float y = .299f * r0 + .587f * g0 + .114f * b0;
                final float sat = (Math.max(r0, Math.max(g0, b0)) - Math.min(r0, Math.min(g0, b0))) / 255f;
                final float f = 1f + v * (1f - sat) * .9f;
                r = y + (r0 - y) * f; g = y + (g0 - y) * f; b = y + (b0 - y) * f;
            } else if ((clarity || dehaze) && (out[i] >>> 24) != 0) {
                int q = out[i];
                float qr = q >> 16 & 255, qg = q >> 8 & 255, qb = q & 255;
                if (clarity) {
                    // Boost luminance detail without amplifying chroma noise.
                    float detail = .299f*(r0-qr) + .587f*(g0-qg) + .114f*(b0-qb);
                    float delta = v * detail * .9f / (1f + Math.abs(detail)/40f);
                    r += delta; g += delta; b += delta;
                } else {
                    // Approximate white veiling light; cap the gain in bright skies.
                    float veil = Math.min(qr,Math.min(qg,qb)) / 255f;
                    float gain = v > 0 ? 1f/(1f-.48f*v*veil) : 1f+.35f*v;
                    r = 255-(255-r)*gain; g = 255-(255-g)*gain; b = 255-(255-b)*gain;
                }
            } else if(spatial){
                int q=out[i];float dr=(q>>16&255)-r,dg=(q>>8&255)-g,db=(q&255)-b;
                float f=key.equals("sharpen")?-v*2:key.equals("smooth")?v*1.3f/(1+(dr*dr+dg*dg+db*db)/1800):Math.min(1,v*6);
                if((q>>>24)>0){r+=dr*f;g+=dg*f;b+=db*f;}
            } else if ("vignette".equals(key)) {
                final int w = currentWidth, y = (offset+i) / w, x = i % w;
                final float dx = (x + .5f) / w * 2f - 1f, dy = (y + .5f) / currentHeight * 2f - 1f;
                final float factor = 1f - v * .72f * Math.min(1f, (float) Math.sqrt(dx * dx + dy * dy));
                r *= factor; g *= factor; b *= factor;
            } else if ("grain".equals(key)) {
                final int noise = (((offset+i) * 1103515245 + 12345) >>> 16 & 255) - 128;
                final float n = noise * v * .35f; r += n; g += n; b += n;
            }
            out[i] = pack(a, r, g, b);
        }
    }

    static void box(int[] src,int[] dst,int w,int h,int radius){
        int[] line=new int[Math.max(w,h)];
        for(int pass=0;pass<2;pass++){
            int length=pass==0?w:h,step=pass==0?1:w;
            for(int j=0;j<(pass==0?h:w);j++){
                int start=pass==0?j*w:j;
                for(int i=0;i<length;i++)line[i]=(pass==0?src:dst)[start+i*step];
                int r=0,g=0,b=0,a=0;
                for(int i=-radius;i<length;i++){
                    if(i+radius<length){int c=line[i+radius],t=c>>>24;a+=t;r+=(c>>16&255)*t;g+=(c>>8&255)*t;b+=(c&255)*t;}
                    if(i>radius){int c=line[i-radius-1],t=c>>>24;a-=t;r-=(c>>16&255)*t;g-=(c>>8&255)*t;b-=(c&255)*t;}
                    if(i>=0)dst[start+i*step]=a==0?0:(a/(Math.min(length-1,i+radius)-Math.max(0,i-radius)+1)<<24)|(r/a<<16)|(g/a<<8)|b/a;
                }
            }
        }
    }
    private static void transformFilter(int[] in, int[] out, String key, float s) {
        for (int i = 0; i < in.length; i++) {
            final int c = in[i]; float r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
            final float r0 = r, g0 = g, b0 = b;
            if ("mono".equals(key) || "noir".equals(key)) { float y = .299f * r + .587f * g + .114f * b; if ("noir".equals(key)) y = clampf((y - 128f) * 1.65f + 128f); r = g = b = y; }
            else if ("film".equals(key)) { r = curve(r, 1.08f) + 7; g = curve(g, .98f) + 2; b = curve(b, .9f) - 3; }
            else if ("warm".equals(key)) { r += 20; g += 5; b -= 16; }
            else if ("cool".equals(key)) { r -= 13; g += 2; b += 20; }
            else if ("pastel".equals(key)) { r = r * .82f + 46; g = g * .82f + 46; b = b * .82f + 46; }
            else { float y = .299f * r + .587f * g + .114f * b; r = y + 22; g = y + 8; b = y - 14; }
            out[i] = pack(c >>> 24, r0 + (r - r0) * s, g0 + (g - g0) * s, b0 + (b - b0) * s);
        }
    }

    private static void auto(int[] in, int[] out, float s) {
        final int[] hist = new int[256]; long total = 0;
        for (int c : in) if((c>>>24)>0){total++;hist[Math.min(255, Math.max(0, Math.round(.299f * (c >> 16 & 255) + .587f * (c >> 8 & 255) + .114f * (c & 255))))]++;}
        final long cut = Math.max(1, total / 200); long sum = 0; int lo = 0, hi = 255;
        while (lo < 255 && sum + hist[lo] < cut) sum += hist[lo++]; sum = 0;
        while (hi > 0 && sum + hist[hi] < cut) sum += hist[hi--];
        if (hi-lo < 24) { System.arraycopy(in, 0, out, 0, in.length); return; }
        final float range = hi - lo;
        for (int i = 0; i < in.length; i++) { int c = in[i]; float r = clampf(((c >> 16 & 255) - lo) * 255 / range), g = clampf(((c >> 8 & 255) - lo) * 255 / range), b = clampf(((c & 255) - lo) * 255 / range); out[i] = pack(c >>> 24, (c >> 16 & 255) + (r - (c >> 16 & 255)) * s, (c >> 8 & 255) + (g - (c >> 8 & 255)) * s, (c & 255) + (b - (c & 255)) * s); }
    }

    private static boolean isSimple(String k) { return "brightness".equals(k) || "contrast".equals(k) || "exposure".equals(k); }
    private static void lutRgb(int[] in, int[] out, int[] lut) { for (int i = 0; i < in.length; i++) { int c = in[i]; out[i] = c & 0xff000000 | lut[c >> 16 & 255] << 16 | lut[c >> 8 & 255] << 8 | lut[c & 255]; } }
    private static int avg(long x, int n) { return (int) ((x + n / 2L) / n); }
    private static float smooth(float a, float b, float x) { float t = Math.max(0,Math.min(1,(x-a)/(b-a))); return t * t * (3 - 2 * t); }
    private static float curve(float x, float a) { return clampf((x - 128) * a + 128); }
    private static int pack(int a, float r, float g, float b) { return a << 24 | clamp(Math.round(r)) << 16 | clamp(Math.round(g)) << 8 | clamp(Math.round(b)); }
    private static int clamp(int x) { return x < 0 ? 0 : x > 255 ? 255 : x; }
    private static float clampf(float x) { return x < 0 ? 0 : x > 255 ? 255 : x; }
    private static int[] pixels(Bitmap b, int w, int h) { int[] p = new int[w * h]; b.getPixels(p, 0, w, 0, 0, w, h); return p; }
    private static Bitmap make(int[] p, int w, int h, Bitmap src) { Bitmap b = Bitmap.createBitmap(p, w, h, Config.ARGB_8888); b.setDensity(src.getDensity()); b.setHasAlpha(true); return b; }
    private static void requireBitmap(Bitmap b) { if (b == null) throw new IllegalArgumentException("源图片不能为空"); if (b.isRecycled()) throw new IllegalArgumentException("源图片已被回收"); if (b.getWidth() <= 0 || b.getHeight() <= 0) throw new IllegalArgumentException("源图片尺寸无效"); }
    private static void checkPixels(Bitmap b) { if ((long) b.getWidth() * b.getHeight() > MAX_PIXELS) throw new IllegalArgumentException("图片像素数不能超过1200万"); }
    private static void range(float x, float a, float b, String n) { if (!Float.isFinite(x) || x < a || x > b) throw new IllegalArgumentException(n + "必须在" + a + "到" + b + "之间"); }
    private static void requireAdjustKey(String k) { if (k == null || !("brightness".equals(k)||"contrast".equals(k)||"saturation".equals(k)||"temperature".equals(k)||"tint".equals(k)||"highlights".equals(k)||"shadows".equals(k)||"exposure".equals(k)||"whites".equals(k)||"blacks".equals(k)||"clarity".equals(k)||"dehaze".equals(k)||"vibrance".equals(k)||"sharpen".equals(k)||"blur".equals(k)||"smooth".equals(k)||"vignette".equals(k)||"grain".equals(k))) throw new IllegalArgumentException("未知调节参数: " + k); }
    private static void requireFilterKey(String k) { if (k == null || !("auto".equals(k)||"mono".equals(k)||"noir".equals(k)||"film".equals(k)||"warm".equals(k)||"cool".equals(k)||"pastel".equals(k)||"vintage".equals(k))) throw new IllegalArgumentException("未知滤镜: " + k); }
}
