package studio.luma.photo;

import android.graphics.*;
import org.json.*;
import static studio.luma.photo.Editor.*;

/** Immutable active top layer: each edit resamples the original, not the last preview. */
record PhotoLayer(Bitmap base,Bitmap source,double x,double y,double scale,double rotation,double opacity,String blend){
    static final String[] MODES={"normal","multiply","screen","overlay","darken","lighten","difference"};
    static final String[] LABELS={"正常","正片叠底","滤色","叠加","变暗","变亮","差值"};
    static PhotoLayer add(Bitmap base,Bitmap src){return new PhotoLayer(base,src,.5,.5,.54,0,1,"normal");}
    JSONObject info(){return args("x",x,"y",y,"scale",scale,"rotation",rotation,"opacity",opacity,"blend",blend);}
    PhotoLayer edit(JSONObject a)throws JSONException{
        return new PhotoLayer(base,source,num(a,"x",x,0,1),num(a,"y",y,0,1),num(a,"scale",scale,.01,4),num(a,"rotation",rotation,-360,360),num(a,"opacity",opacity,0,1),a.optString("blend",blend));
    }
    Bitmap render(){
        Paint p=new Paint(QUALITY);p.setAlpha((int)Math.round(opacity*255));
        p.setBlendMode(switch(blend){case "normal"->BlendMode.SRC_OVER;case "multiply"->BlendMode.MULTIPLY;case "screen"->BlendMode.SCREEN;case "overlay"->BlendMode.OVERLAY;case "darken"->BlendMode.DARKEN;case "lighten"->BlendMode.LIGHTEN;case "difference"->BlendMode.DIFFERENCE;default->throw new IllegalArgumentException("未知混合模式");});
        Bitmap out=blank(base);Canvas c=new Canvas(out);c.drawBitmap(base,0,0,QUALITY);
        c.translate((float)x*base.getWidth(),(float)y*base.getHeight());c.rotate((float)rotation);
        float k=(float)scale*Math.min((float)base.getWidth()/source.getWidth(),(float)base.getHeight()/source.getHeight());
        float w=source.getWidth()*k/2,h=source.getHeight()*k/2;
        c.drawBitmap(source,null,new RectF(-w,-h,w,h),p);return out;
    }
}
