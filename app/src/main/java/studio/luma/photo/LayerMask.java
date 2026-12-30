package studio.luma.photo;

import android.graphics.*;
import java.nio.ByteBuffer;
import org.json.*;
import static studio.luma.photo.Editor.*;

/** Source-space hidden coverage, independent of transforms and original source transparency. */
final class LayerMask {
    static Bitmap edit(PhotoLayer layer,JSONObject a)throws JSONException {
        String mode=a.getString("mode");Bitmap previous=layer.mask();
        if(mode.equals("clear")){Studio.check(!a.has("points"),"清除蒙版不需要笔迹");return null;}
        Studio.check(mode.equals("hide")||mode.equals("restore"),"未知蒙版操作");
        JSONArray points=a.getJSONArray("points");int n=points.length();
        Studio.check(n>=1&&n<=2048,"需要 1–2048 个坐标点");
        double[] xy=new double[n*2];
        for(int i=0;i<n;i++){
            JSONArray p=points.getJSONArray(i);
            Studio.check(p.length()==2&&p.get(0) instanceof Number&&p.get(1) instanceof Number,"蒙版点必须是 [x,y]");
            xy[i*2]=p.getDouble(0);xy[i*2+1]=p.getDouble(1);
        }
        int w=layer.source().getWidth(),h=layer.source().getHeight();
        BrushPixels brush=new BrushPixels(w,h,xy,num(a,"size",.12,.002,.35),num(a,"softness",.4,0,1));
        if(previous==null&&mode.equals("restore"))return null;
        Bitmap next=Bitmap.createBitmap(w,h,Bitmap.Config.ALPHA_8);
        try {
            int stride=next.getRowBytes();ByteBuffer bytes=ByteBuffer.allocate(stride*h);
            if(previous!=null){
                Studio.check(previous.getRowBytes()==stride,"蒙版尺寸不匹配");
                previous.copyPixelsToBuffer(bytes);
            }
            int change=brush.alpha(bytes.array(),stride,mode.equals("restore"));
            if(change==0){next.recycle();return previous;}
            if(change==2){next.recycle();return null;}
            bytes.rewind();next.copyPixelsFromBuffer(bytes);return next;
        } catch(RuntimeException|Error e){next.recycle();throw e;}
    }
}
