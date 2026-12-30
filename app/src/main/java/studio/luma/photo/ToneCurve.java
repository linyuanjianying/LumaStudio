package studio.luma.photo;

/** Five evenly spaced input anchors; endpoints stay black and white. */
final class ToneCurve {
    private ToneCurve() {}

    static int[] table(int shadows,int midtones,int highlights) {
        int[] xs={0,64,128,192,255}, ys={0,shadows,midtones,highlights,255};
        int[] lut=new int[256];
        for(int i=1;i<xs.length;i++) {
            if(ys[i]<0||ys[i]>255)throw new IllegalArgumentException("曲线输出应在 0–255 之间");
            for(int x=xs[i-1];x<=xs[i];x++) {
                float t=(float)(x-xs[i-1])/(xs[i]-xs[i-1]);
                lut[x]=Math.round(ys[i-1]+t*(ys[i]-ys[i-1]));
            }
        }
        return lut;
    }

    static int mask(String channel) {
        return switch(channel) {
            case "rgb" -> 7;
            case "red" -> 4;
            case "green" -> 2;
            case "blue" -> 1;
            default -> throw new IllegalArgumentException("曲线通道应为 rgb、red、green 或 blue");
        };
    }

    static int apply(int c,int mask,int[] lut) {
        int r=(c>>>16)&255,g=(c>>>8)&255,b=c&255;
        return (c&0xff000000)|((mask&4)==0?r:lut[r])<<16
            |((mask&2)==0?g:lut[g])<<8|((mask&1)==0?b:lut[b]);
    }
}
