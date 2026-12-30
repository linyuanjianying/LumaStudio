package studio.luma.photo;

import android.content.Context;
import android.graphics.*;
import org.json.*;

final class TouchUp {
    private static final class Rows implements BrushPixels.Pixels {
        private final Bitmap image;
        Rows(Bitmap b){image=b;}
        public void row(int y,int[] dst){image.getPixels(dst,0,dst.length,0,y,dst.length,1);}
        public void put(int y,int[] src){image.setPixels(src,0,src.length,0,y,src.length,1);}
        public int pixel(int x,int y){return image.getPixel(x,y);}
    }
    private static double[] coordinates(JSONObject args,boolean line)throws JSONException {
        JSONArray pts=args.getJSONArray("points");int n=pts.length();
        if(n<1||n>2048||line&&n!=2)throw new IllegalArgumentException("直线需要两个端点，其他笔刷需要 1–2048 个坐标点");
        double[] coords=new double[2*n];
        for(int i=0;i<n;i++){
            JSONArray p=pts.getJSONArray(i);
            if(p.length()!=2||!(p.get(0) instanceof Number)||!(p.get(1) instanceof Number))throw new IllegalArgumentException("坐标点需要两个数字 [x,y]");
            coords[2*i]=p.getDouble(0);coords[2*i+1]=p.getDouble(1);
        }
        return coords;
    }
    private static int pixel(double fraction,int length){return Math.min(length-1,(int)(fraction*length));}
    static Bitmap stamp(Bitmap b,JSONObject a)throws JSONException {
        if(!a.has("sx")||!a.has("sy"))throw new IllegalArgumentException("请先选取仿制源点");
        double sx=Editor.num(a,"sx",0,0,1),sy=Editor.num(a,"sy",0,0,1);
        double[] xy=coordinates(a,false);int w=b.getWidth(),h=b.getHeight();
        double size=Editor.num(a,"size",.08,.002,.35),soft=Editor.num(a,"softness",.45,0,1);
        double opacity=Editor.num(a,"opacity",1,0,1);
        BrushPixels pen=new BrushPixels(w,h,xy,size,soft);
        int dx=pixel(sx,w)-pixel(xy[0],w),dy=pixel(sy,h)-pixel(xy[1],h);
        if(opacity==0||(dx==0&&dy==0))return b;
        Bitmap out=Editor.copy(b);boolean changed=false;
        try{
            changed=pen.stamp(new Rows(out),new Rows(b),dx,dy,opacity);
            return changed?out:b;
        }finally{if(!changed)out.recycle();}
    }
    static Bitmap brush(Bitmap b,Bitmap restore,JSONObject args,boolean repair)throws JSONException {
        String mode=args.optString("mode",repair?"brush":"erase");
        boolean line=repair&&mode.equals("line"),undo=!repair&&mode.equals("restore");
        if(!line&&!undo&&!mode.equals(repair?"brush":"erase"))throw new IllegalArgumentException("未知笔刷模式");
        if(undo&&(restore==null||restore.getWidth()!=b.getWidth()||restore.getHeight()!=b.getHeight()))
            throw new IllegalStateException("请先抠图或擦除后再恢复");
        double[] coords=coordinates(args,line);
        double size=Editor.num(args,"size",line?.012:.04,.002,.35);
        double soft=repair?0:Editor.num(args,"softness",.45,0,1);
        BrushPixels pen=new BrushPixels(b.getWidth(),b.getHeight(),coords,size,soft);
        Bitmap out=Editor.copy(b);boolean ok=false;
        try{
            if(repair)pen.heal(new Rows(out));
            else{out.setHasAlpha(true);pen.matte(new Rows(out),undo?new Rows(restore):null);}
            ok=true;return out;
        }finally{if(!ok)out.recycle();}
    }
    static Bitmap photo(Context ctx,Bitmap b,JSONObject a)throws Exception {
        String source=a.optString("source","auto");
        int color=switch(a.optString("color","white")){
            case "red" -> 0xffd62832;
            case "white" -> Color.WHITE;
            case "blue" -> 0xff438edb;
            default -> throw new IllegalArgumentException("底色请选择 red、white 或 blue");
        };
        float threshold=(float)Editor.num(a,"threshold",.5,.05,.95),feather=(float)Editor.num(a,"feather",.25,0,1);
        PortraitLayout frame=new PortraitLayout(a.optString("size","one_inch"),b.getWidth(),b.getHeight());
        if(!source.equals("segment"))frame.scan(new Rows(b));
        boolean segment=switch(source){
            case "auto" -> !frame.hasTransparency();case "segment" -> true;case "alpha" -> false;
            default -> throw new IllegalArgumentException("前景方式请选择 auto、segment 或 alpha");
        };
        Bitmap fg=segment?Cutout.run(ctx,b,threshold,feather):b;
        try{
            if(segment)frame.scan(new Rows(fg));
            float[] box=frame.placement();
            Bitmap out=Bitmap.createBitmap(frame.width,frame.height,Bitmap.Config.ARGB_8888);
            out.setDensity(b.getDensity());
            Canvas c=new Canvas(out);c.drawColor(color);
            c.drawBitmap(fg,null,new RectF(box[0],box[1],box[2],box[3]),Editor.QUALITY);
            return out;
        }finally{if(fg!=b)fg.recycle();}
    }
}
