package studio.luma.photo;

import android.graphics.*;
import org.json.*;
import static studio.luma.photo.Editor.*;

/** Immutable picture layer: each edit resamples the original, not the last preview. */
record PhotoLayer(int id,Bitmap source,double x,double y,double scale,double rotation,double opacity,String blend,boolean visible,Bitmap mask){
    static final String[] MODES={"normal","multiply","screen","overlay","darken","lighten","difference"};
    static final String[] LABELS={"正常","正片叠底","滤色","叠加","变暗","变亮","差值"};
    static PhotoLayer add(int id,Bitmap src){return new PhotoLayer(id,src,.5,.5,.54,0,1,"normal",true,null);}
    JSONObject info(){return args("x",x,"y",y,"scale",scale,"rotation",rotation,"opacity",opacity,"blend",blend);}
    PhotoLayer edit(JSONObject a)throws JSONException{
        String mode=a.optString("blend",blend);
        Studio.check(java.util.Arrays.asList(MODES).contains(mode),"未知混合模式");
        return new PhotoLayer(id,source,num(a,"x",x,0,1),num(a,"y",y,0,1),num(a,"scale",scale,.01,4),num(a,"rotation",rotation,-360,360),num(a,"opacity",opacity,0,1),mode,a.has("visible")?a.getBoolean("visible"):visible,mask);
    }
    PhotoLayer copyWithId(int nextId){return new PhotoLayer(nextId,source,x,y,scale,rotation,opacity,blend,visible,mask);}
    PhotoLayer withMask(Bitmap next){return new PhotoLayer(id,source,x,y,scale,rotation,opacity,blend,visible,next);}
    void drawSource(Canvas c,RectF rect,Paint composite){
        if(mask==null){c.drawBitmap(source,null,rect,composite);return;}
        int isolated=c.saveLayer(rect,composite);
        c.drawBitmap(source,null,rect,QUALITY);
        Paint alpha=new Paint(QUALITY);alpha.setColor(Color.WHITE);alpha.setBlendMode(BlendMode.DST_OUT);
        c.drawBitmap(mask,null,rect,alpha);c.restoreToCount(isolated);
    }
    void draw(Canvas c,int width,int height){
        if(!visible||opacity==0)return;
        Paint p=new Paint(QUALITY);p.setAlpha((int)Math.round(opacity*255));
        p.setBlendMode(switch(blend){case "normal"->BlendMode.SRC_OVER;case "multiply"->BlendMode.MULTIPLY;case "screen"->BlendMode.SCREEN;case "overlay"->BlendMode.OVERLAY;case "darken"->BlendMode.DARKEN;case "lighten"->BlendMode.LIGHTEN;case "difference"->BlendMode.DIFFERENCE;default->throw new IllegalArgumentException("未知混合模式");});
        c.save();
        c.translate((float)x*width,(float)y*height);c.rotate((float)rotation);
        float k=(float)scale*Math.min((float)width/source.getWidth(),(float)height/source.getHeight());
        float w=source.getWidth()*k/2,h=source.getHeight()*k/2;
        drawSource(c,new RectF(-w,-h,w,h),p);c.restore();
    }
}
