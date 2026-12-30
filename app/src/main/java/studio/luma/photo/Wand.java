package studio.luma.photo;

import android.graphics.Bitmap;
import org.json.*;
import static studio.luma.photo.Editor.*;

/** Four-connected traversal stores parent links in the mask, not a second pixel queue. */
final class Wand {
    private static final short MATCH=-1, IN=30000;
    private final int w,h;
    private final short[] cells;
    private final int shortSide;

    Wand(Bitmap src,JSONObject a)throws JSONException {
        w=src.getWidth();h=src.getHeight();
        Studio.check((long)w*h<=12_000_000,"魔棒支持最多 1200 万像素");
        Studio.check(a.has("x")&&a.has("y"),"请点选颜色");
        int sx=Math.min(w-1,(int)(num(a,"x",0,0,1)*w));
        int sy=Math.min(h-1,(int)(num(a,"y",0,0,1)*h));
        int seed=src.getPixel(sx,sy),tol=integer(a,"tolerance",32,0,255);
        Studio.check((seed>>>24)!=0,"请点选非透明区域");
        boolean connected=!a.has("contiguous")||a.getBoolean("contiguous");
        cells=new short[w*h];int[] row=new int[w];
        for(int y=0;y<h;y++){
            src.getPixels(row,0,w,0,y,w,1);
            for(int x=0;x<w;x++){
                int c=row[x];
                if((c>>>24)!=0&&Math.abs((c&255)-(seed&255))<=tol
                        &&Math.abs((c>>8&255)-(seed>>8&255))<=tol
                        &&Math.abs((c>>16&255)-(seed>>16&255))<=tol)
                    cells[y*w+x]=connected?MATCH:IN;
            }
        }
        if(connected)fill(sy*w+sx);
        int l=w,t=h,r=0,b=0;
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int i=y*w+x;
            if(cells[i]!=IN){cells[i]=0;continue;}
            l=Math.min(l,x);r=Math.max(r,x);t=Math.min(t,y);b=Math.max(b,y);
        }
        shortSide=Math.min(r-l+1,b-t+1);
    }
    private void fill(int i){
        cells[i]=5;
        while(true){
            if(i%w>0&&cells[i-1]==MATCH){cells[--i]=1;continue;}
            if(i%w<w-1&&cells[i+1]==MATCH){cells[++i]=2;continue;}
            if(i>=w&&cells[i-w]==MATCH){i-=w;cells[i]=3;continue;}
            if(i<cells.length-w&&cells[i+w]==MATCH){i+=w;cells[i]=4;continue;}
            int parent=cells[i];cells[i]=IN;
            if(parent==5)return;
            i+=switch(parent){case 1->1;case 2->-1;case 3->w;default->-w;};
        }
    }
    private boolean distancesReady;
    // Preview samples the original mask so downsampling never joins separate islands.
    Bitmap render(Bitmap src,JSONObject a,boolean preview)throws JSONException {
        float f=(float)(num(a,"feather",0,0,.5)*shortSide);
        float v=(float)num(a,"value",0,-100,100);
        String key=a.getString("key");
        Studio.check(java.util.Arrays.asList("brightness","contrast","exposure","saturation","temperature").contains(key),"不支持此魔棒调节项目");
        if(v==0&&!preview)return src;
        if(f>0&&!distancesReady){SelectionMask.distances(cells,w,h);distancesReady=true;}
        int width=src.getWidth(),height=src.getHeight();
        Bitmap out=v==0?copy(src):Effects.adjust(src,key,v);
        if(out==src)out=copy(src);
        if(!out.isMutable())out=copy(out);
        int[] old=new int[width],row=new int[width];
        for(int y=0;y<height;y++){
            src.getPixels(old,0,width,0,y,width,1);out.getPixels(row,0,width,0,y,width,1);
            int base=(int)((y+.5)*h/height)*w;
            for(int x=0;x<width;x++){
                int d=cells[base+(int)((x+.5)*w/width)];
                if(d==0){row[x]=old[x];continue;}
                float k=f==0?1:Math.min(1,(d/3f-.5f)/f);
                int rgb=v==0?0x31edba:row[x];
                row[x]=(old[x]&0xff000000)|(Studio.blend(old[x],rgb,v==0?.65f*k:k)&0xffffff);
            }
            out.setPixels(row,0,width,0,y,width,1);
        }
        return out;
    }
}
