package studio.luma.photo;
import android.graphics.*;

final class ExtraEffects {
    static boolean supports(String k) {
        return "hue".equals(k)||"levels".equals(k)||"gamma".equals(k)||"bulge".equals(k)||"twirl".equals(k)||"drop_shadow".equals(k);
    }
    static Bitmap render(Bitmap src,String key,float t) {
        int w=src.getWidth(), h=src.getHeight();
        if(t==0) return src.copy(Bitmap.Config.ARGB_8888,true);
        Bitmap out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        out.setDensity(src.getDensity());
        if(key.equals("drop_shadow")) {
            float d=Math.max(1,Math.min(w,h)*.023f);
            Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            p.setMaskFilter(new BlurMaskFilter(d*.75f,BlurMaskFilter.Blur.NORMAL));
            int[] offset=new int[2];
            Bitmap mask=src.extractAlpha(p,offset);
            mask.setDensity(src.getDensity());
            p.setMaskFilter(null); p.setAlpha(Math.round(210*t));
            Canvas canvas=new Canvas(out);
            canvas.drawBitmap(mask,offset[0]+d*.65f,offset[1]+d,p);
            canvas.drawBitmap(src,0,0,null);
            mask.recycle(); return out;
        }
        if(key.equals("twirl")||key.equals("bulge")) {
            // A bounded mesh avoids allocating another full-frame pixel buffer.
            float cx=w*.5f,cy=h*.5f,r=Math.min(cx,cy);
            int nx=Math.min(175,Math.max(48,Math.round(w*48f/r)));
            int ny=Math.min(175,Math.max(48,Math.round(h*48f/r)));
            float[] xy=new float[2*(nx+1)*(ny+1)]; int i=0;
            for(int y=0;y<=ny;y++) for(int x=0;x<=nx;x++) {
                float u=w*(float)x/nx-cx,v=h*(float)y/ny-cy;
                double f=Math.max(0,1-Math.hypot(u,v)/r);
                if(key.equals("twirl")) {
                    double a=3.14*t*f*f,s=Math.sin(a),c=Math.cos(a);
                    xy[i++]=(float)(cx+u*c-v*s); xy[i++]=(float)(cy+v*c+u*s);
                } else {
                    float scale=(float)(1+.92*t*f*f);
                    xy[i++]=cx+u*scale; xy[i++]=cy+v*scale;
                }
            }
            new Canvas(out).drawBitmapMesh(src,nx,ny,xy,0,null,0,new Paint(Paint.FILTER_BITMAP_FLAG));
            return out;
        }
        int[] lut=new int[256],row=new int[w]; float[] hsv=new float[3];
        for(int i=0;i<256;i++) {
            double x=i/255.0;
            double z=key.equals("gamma")?Math.pow(x,Math.pow(2,-t)):
                t>0?(x-.22*t)/(1-.44*t):.5+(x-.5)*(1+.55*t);
            lut[i]=(int)Math.round(Math.max(0,Math.min(1,z))*255);
        }
        boolean hue=key.equals("hue");
        for(int y=0;y<h;y++) {
            src.getPixels(row,0,w,0,y,w,1);
            for(int x=0;x<w;x++) {
                int c=row[x];
                if(hue) {
                    Color.colorToHSV(c,hsv); hsv[0]=(hsv[0]+360+180*t)%360;
                    row[x]=Color.HSVToColor(c>>>24,hsv);
                } else row[x]=(c&0xff000000)|(lut[(c>>16)&255]<<16)|(lut[(c>>8)&255]<<8)|lut[c&255];
            }
            out.setPixels(row,0,w,0,y,w,1);
        }
        return out;
    }
}
