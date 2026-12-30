package studio.luma.photo;

final class Hsl {
    static final String[] BANDS={"red","yellow","green","cyan","blue","magenta"};

    static float center(String band) {
        for(int i=0;i<BANDS.length;i++)if(BANDS[i].equals(band))return i*60f;
        throw new IllegalArgumentException("未知 HSL 颜色："+band);
    }

    static int apply(int c,float center,int hue,int saturation,int lightness) {
        if((c>>>24)==0)return c;
        float r=(c>>16&255)/255f,g=(c>>8&255)/255f,b=(c&255)/255f;
        float max=Math.max(r,Math.max(g,b)),min=Math.min(r,Math.min(g,b)),chroma=max-min;
        if(chroma==0)return c;
        float h=60*(max==r?(g-b)/chroma:max==g?2+(b-r)/chroma:4+(r-g)/chroma);
        if(h<0)h+=360;
        float distance=Math.abs(h-center);distance=Math.min(distance,360-distance);
        if(distance>=60)return c;
        float w=1-distance/60;w=w*w*(3-2*w)*Math.min(1,chroma*12);
        float l=(max+min)*.5f,s=chroma/(1-Math.abs(2*l-1));
        h=(h+hue*w+360)%360/60;
        float sat=saturation*w/100,light=lightness*w/100;
        s+=sat*(sat>0?1-s:s);l+=light*(light>0?1-l:l);
        float a=(1-Math.abs(2*l-1))*s,m=l-a*.5f,x=a*(1-Math.abs(h%2-1));
        switch((int)h){
            case 0 -> {r=a;g=x;b=0;}
            case 1 -> {r=x;g=a;b=0;}
            case 2 -> {r=0;g=a;b=x;}
            case 3 -> {r=0;g=x;b=a;}
            case 4 -> {r=x;g=0;b=a;}
            default -> {r=a;g=0;b=x;}
        }
        return (c&0xff000000)|rgb(r+m)<<16|rgb(g+m)<<8|rgb(b+m);
    }

    private static int rgb(float v){return Math.max(0,Math.min(255,Math.round(v*255)));}
}
