package studio.luma.photo;

import android.graphics.Matrix;
import org.json.*;

/** Shared projective transform, validated before preview or full-size allocation. */
final class Perspective {
    final QuadFrame frame;
    final Matrix transform=new Matrix();
    Perspective(int w,int h,float[] points,String ratio){
        frame=new QuadFrame(w,h,points,ratio);
        float[] dst={0,0,frame.width,0,frame.width,frame.height,0,frame.height};
        Matrix inverse=new Matrix();
        if(!transform.setPolyToPoly(frame.source,0,dst,0,4)||!transform.invert(inverse))throw unstable();
        // Guard against horizon crossings and numerically unstable, nearly flat quadrilaterals.
        float[] m=new float[9];inverse.getValues(m);
        for(int i=0;i<8;i+=2){
            double d=m[6]*dst[i]+m[7]*dst[i+1]+m[8];
            if(!(d*m[8]>0))throw unstable();
        }
        inverse.mapPoints(dst);
        for(int i=0;i<8;i++)if(!(Math.abs(dst[i]-frame.source[i])<.25f))throw unstable();
    }
    private static IllegalArgumentException unstable(){return new IllegalArgumentException("角度过小，请重新调整四角");}
    static JSONObject args(float[] points,String ratio){
        JSONArray corners=new JSONArray();
        for(int i=0;i<8;i+=2)corners.put(new JSONArray(java.util.Arrays.asList(points[i],points[i+1])));
        return Editor.args("corners",corners,"ratio",ratio);
    }
    static Perspective parse(int w,int h,JSONObject a)throws JSONException{
        JSONArray corners=a.optJSONArray("corners");
        if(corners==null||corners.length()!=4)throw new IllegalArgumentException("请按左上、右上、右下、左下指定四角");
        float[] points=new float[8];
        for(int i=0;i<4;i++){
            JSONArray pair=corners.optJSONArray(i);
            if(pair==null||pair.length()!=2)throw new IllegalArgumentException("每个角需要横纵坐标");
            for(int j=0;j<2;j++){
                Object value=pair.get(j);
                if(!(value instanceof Number n)||!(n.doubleValue()>=0&&n.doubleValue()<=1))throw new IllegalArgumentException("坐标必须在 0–1 之间");
                points[2*i+j]=n.floatValue();
            }
        }
        return new Perspective(w,h,points,a.optString("ratio","auto"));
    }
}
