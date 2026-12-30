package studio.luma.photo;

import android.graphics.*;
import org.json.*;

/** Bounded even-odd polygon with inward feathering. */
final class SelectionMask {
    static final int LIMIT=512;
    final Rect bounds;
    private final short[] distance;
    private final float feather;

    SelectionMask(Bitmap b,JSONArray points,double amount)throws JSONException {
        int n=points.length();
        Studio.check(n>=3&&n<=LIMIT,"套索需要 3–512 个点");
        Path path=new Path();path.setFillType(Path.FillType.EVEN_ODD);
        int w=b.getWidth(),h=b.getHeight();
        for(int i=0;i<n;i++){
            JSONArray p=points.getJSONArray(i);
            Studio.check(p.length()==2&&p.get(0) instanceof Number&&p.get(1) instanceof Number,"套索点必须是 [x,y]");
            double x=p.getDouble(0),y=p.getDouble(1);
            Studio.check(x>=0&&x<=1&&y>=0&&y<=1,"套索坐标应在 0–1 范围");
            if(i==0)path.moveTo((float)(x*w),(float)(y*h));else path.lineTo((float)(x*w),(float)(y*h));
        }
        path.close();RectF box=new RectF();path.computeBounds(box,true);
        bounds=new Rect();box.roundOut(bounds);Studio.check(bounds.intersect(0,0,w,h)&&!bounds.isEmpty(),"套索区域太小");
        int rw=bounds.width(),rh=bounds.height();
        Studio.check((long)rw*rh<=12_000_000,"套索区域超过 1200 万像素");
        distance=new short[rw*rh];feather=(float)(amount*Math.min(rw,rh));
        Bitmap raster=Bitmap.createBitmap(rw,rh,Bitmap.Config.ALPHA_8);
        try {
            Canvas c=new Canvas(raster);c.translate(-bounds.left,-bounds.top);c.drawPath(path,new Paint());
            int stride=raster.getRowBytes();
            java.nio.ByteBuffer pixels=java.nio.ByteBuffer.allocate(stride*rh);raster.copyPixelsToBuffer(pixels);
            boolean any=false;
            for(int y=0;y<rh;y++)for(int x=0;x<rw;x++)if((pixels.get(y*stride+x)&255)>=128){distance[y*rw+x]=30000;any=true;}
            Studio.check(any,"请圈出有面积的区域");
        }finally{raster.recycle();}
        if(feather>0)distances(distance,rw,rh);
    }
    static void distances(short[] distance,int w,int h){
        sweep(distance,w,h,1);sweep(distance,w,h,-1);
    }

    // 3/4 chamfer distance. Treat the exterior of the bounding box as outside.
    private static void sweep(short[] distance,int w,int h,int dir){
        for(int row=0;row<h;row++){
            int y=dir==1?row:h-1-row;
            for(int col=0;col<w;col++){
                int x=dir==1?col:w-1-col,i=y*w+x;
                if(distance[i]==0)continue;
                int d=Math.min(distance[i],neighbor(distance,x-dir,y,w,h)+3);
                d=Math.min(d,neighbor(distance,x,y-dir,w,h)+3);
                d=Math.min(d,neighbor(distance,x-1,y-dir,w,h)+4);
                distance[i]=(short)Math.min(d,neighbor(distance,x+1,y-dir,w,h)+4);
            }
        }
    }
    private static int neighbor(short[] distance,int x,int y,int w,int h){return x<0||x>=w||y<0||y>=h?0:distance[y*w+x];}
    float weight(int x,int y){
        int d=distance[y*bounds.width()+x];
        return d==0?0:feather==0?1:Math.min(1,(d/3f-.5f)/feather);
    }
}
