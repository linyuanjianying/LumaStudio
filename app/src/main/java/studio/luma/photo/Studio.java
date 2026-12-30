package studio.luma.photo;

import android.content.Context;
import android.graphics.*;
import org.json.*;
import static studio.luma.photo.Editor.*;

/** CPU rendering into private copies. Editor commits only after all layers succeed. */
final class Studio {
    static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
    static Rect box(Bitmap b,JSONObject a)throws JSONException{
        double x=num(a,"x",0,0,1),y=num(a,"y",0,0,1),w=num(a,"width",1-x,0,1),h=num(a,"height",1-y,0,1);
        check(x+w<=1.000001&&y+h<=1.000001,"图框超出画布");
        int W=b.getWidth(),H=b.getHeight();
        Rect r=new Rect((int)Math.round(x*W),(int)Math.round(y*H),(int)Math.round((x+w)*W),(int)Math.round((y+h)*H));
        check(!r.isEmpty(),"图框太小");return r;
    }
    static void type(Canvas c,RectF r,JSONObject a,Paint p)throws JSONException{
        check(a.opt("text") instanceof String,"需要文字");
        String t=a.getString("text").trim();check(!t.isEmpty()&&t.length()<=200&&!t.contains("\n"),"请输入1–200字单行文字");
        p.setTypeface(a.optBoolean("bold")?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);p.setTextSize(100);
        p.setTextSize(Math.min(1024,95*Math.min(r.width()/Math.max(1,p.measureText(t)),r.height()/(p.descent()-p.ascent()))));
        p.setTextAlign(Paint.Align.CENTER);
        c.save();c.clipRect(r);c.drawText(t,r.centerX(),r.centerY()-(p.ascent()+p.descent())/2,p);c.restore();
    }
    static Bitmap draw(Bitmap b,JSONArray layers)throws JSONException{
        check(layers.length()>0&&layers.length()<=64,"需要1–64层");
        Bitmap out=copy(b);Canvas c=new Canvas(out);int side=Math.min(b.getWidth(),b.getHeight()),budget=2048;
        for(int n=0;n<layers.length();n++){
            JSONObject a=layers.getJSONObject(n);String kind=a.getString("kind");
            Path path=new Path();RectF r=new RectF();boolean text=kind.equals("text");
            if(kind.equals("path")){
                JSONArray points=a.getJSONArray("points");budget-=points.length();
                check(budget>=0&&points.length()>=2&&points.length()<=512,"每条路径2–512段，总计最多2048段");
                float[] v=new float[6];
                for(int i=0;i<points.length();i++){
                    JSONArray row=points.getJSONArray(i);int k=row.length();
                    check(k==2||i>0&&(k==4||k==6),"路径首项需2个数，后续2/4/6个数");
                    for(int j=0;j<k;j++){
                        check(row.get(j) instanceof Number,"路径参数应为数字");double d=row.getDouble(j);check(d>=0&&d<=1,"路径坐标应在0–1");
                        v[j]=(float)d*(j%2==0?b.getWidth():b.getHeight());
                    }
                    if(i==0)path.moveTo(v[0],v[1]);else if(k==2)path.lineTo(v[0],v[1]);
                    else if(k==4)path.quadTo(v[0],v[1],v[2],v[3]);else path.cubicTo(v[0],v[1],v[2],v[3],v[4],v[5]);
                }
                if(a.optBoolean("closed"))path.close();path.computeBounds(r,true);
            }else{
                r.set(box(b,a));float rad=(float)num(a,"radius",0,0,1)*side;
                if(kind.equals("oval"))path.addOval(r,Path.Direction.CW);
                else if(kind.equals("rect"))path.addRoundRect(r,rad,rad,Path.Direction.CW);
                else check(text,"不支持的图层类型");
            }
            c.save();c.rotate((float)num(a,"rotation",0,-360,360),r.centerX(),r.centerY());
            Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);p.setStrokeJoin(Paint.Join.ROUND);p.setStrokeCap(Paint.Cap.ROUND);
            boolean pen=a.has("stroke")||kind.equals("path")&&!a.has("fill");
            if(!pen||a.has("fill")){
                int fill=color(a,"fill",Color.BLACK);
                if(a.has("gradient"))p.setShader(new LinearGradient(r.left,r.top,r.right,r.bottom,fill,color(a,"gradient",fill),Shader.TileMode.CLAMP));
                else p.setColor(fill);
                if(text)type(c,r,a,p);else c.drawPath(path,p);
            }
            if(pen){
                p.setShader(null);p.setColor(color(a,"stroke",Color.BLACK));p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(.5f,(float)num(a,"weight",.006,.0001,.3)*side));
                if(text)type(c,r,a,p);else c.drawPath(path,p);
            }
            c.restore();
        }
        return out;
    }
    static int blend(int a,int b,float k){
        int result=0;
        for(int shift=0;shift<=24;shift+=8){int x=(a>>>shift)&255,y=(b>>>shift)&255;result|=Math.round(x+(y-x)*k)<<shift;}
        return result;
    }
    static Bitmap localAdjust(Bitmap b,JSONObject a)throws JSONException {
        String key=a.getString("key");float value=(float)num(a,"value",0,-100,100);
        double feather=num(a,"feather",.08,0,.5);
        SelectionMask mask=a.has("points")?new SelectionMask(b,a.getJSONArray("points"),feather):null;
        Rect r=mask==null?box(b,a):mask.bounds;
        int w=r.width(),h=r.height(),x=r.left,y=r.top;
        if(value==0&&java.util.Arrays.asList(Editor.ADJ).contains(key))return b;
        float f=(float)(feather*Math.min(w,h));
        Bitmap part=Bitmap.createBitmap(b,x,y,w,h);
        try{
            Bitmap adjusted=Effects.adjust(part,key,value);
            try{
                Bitmap out=copy(b);out.setHasAlpha(true);
                int[] row=new int[w],old=new int[w];
                for(int j=0;j<h;j++){
                    adjusted.getPixels(row,0,w,0,j,w,1);
                    if(mask!=null||f>0){
                        b.getPixels(old,0,w,x,y+j,w,1);
                        for(int i=0;i<w;i++){
                            float k=mask!=null?mask.weight(i,j):Math.min(1,(Math.min(Math.min(i,w-1-i),Math.min(j,h-1-j))+.5f)/f);
                            if(k<1)row[i]=k==0?old[i]:blend(old[i],row[i],k);
                        }
                    }
                    out.setPixels(row,0,w,x,y+j,w,1);
                }
                return out;
            }finally{if(adjusted!=part)adjusted.recycle();}
        }finally{if(part!=b)part.recycle();}
    }
    static Bitmap patch(Bitmap b,String op,JSONObject a)throws JSONException{
        if(op.equals("local_adjust")||op.equals("lasso_adjust"))return localAdjust(b,a);
        Rect r=box(b,a);int w=r.width(),h=r.height(),x=r.left,y=r.top;
        Bitmap out=copy(b);out.setHasAlpha(true);Canvas c=new Canvas(out);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);p.setBlendMode(BlendMode.SRC);
        boolean text=op.equals("replace_text");String bg=text?"background":"color";
        if(a.has("sx")||a.has("sy")){
            check(a.has("sx")&&a.has("sy")&&!a.has(bg),"仿制需同时指定sx,sy且不能带颜色");
            int l=(int)Math.round(num(a,"sx",0,0,1)*b.getWidth()),t=(int)Math.round(num(a,"sy",0,0,1)*b.getHeight());
            check(l+w<=b.getWidth()&&t+h<=b.getHeight(),"仿制源超出画布");
            c.drawBitmap(b,new Rect(l,t,l+w,t+h),r,p);
        }else if(a.has(bg)){p.setColor(color(a,bg,Color.WHITE));c.drawRect(r,p);}
        else{
            boolean lr=x>0&&r.right<b.getWidth(),tb=y>0&&r.bottom<b.getHeight();
            check(lr||tb,"需要左右或上下两侧留出取样像素，或指定填充颜色");
            int[] top=new int[w],bottom=new int[w],row=new int[w];
            if(tb){b.getPixels(top,0,w,x,y-1,w,1);b.getPixels(bottom,0,w,x,r.bottom,w,1);}
            for(int j=0;j<h;j++){
                int left=lr?b.getPixel(x-1,y+j):0,right=lr?b.getPixel(r.right,y+j):0;
                float dy=(j+1f)/(h+1),vy=(j+1f)*(h-j);
                for(int i=0;i<w;i++){
                    int v=blend(top[i],bottom[i],dy),u=blend(left,right,(i+1f)/(w+1));
                    row[i]=!lr?v:!tb?u:blend(v,u,vy/(vy+(i+1f)*(w-i)));
                }
                out.setPixels(row,0,w,x,y+j,w,1);
            }
        }
        if(text){p.setBlendMode(BlendMode.SRC_OVER);p.setColor(color(a,"color",Color.BLACK));type(c,new RectF(r),a,p);}
        return out;
    }
    static Bitmap subject(Context ctx,Bitmap b,JSONObject a)throws Exception{
        String effect=a.getString("effect");float strength=(float)num(a,"strength",effect.equals("mono")?100:70,1,100);
        check(effect.equals("mono")||effect.equals("blur")||effect.equals("dim"),"未知主体特效");
        Bitmap mask=Cutout.run(ctx,b,(float)num(a,"threshold",.5,.05,.95),(float)num(a,"feather",.35,0,1));
        try{
            Bitmap fx=switch(effect){case "mono" -> Effects.filter(b,"mono",strength);case "blur" -> Effects.adjust(b,"blur",strength);default -> Effects.adjust(b,"exposure",-strength);};
            try{
                int w=b.getWidth();int[] src=new int[w],m=new int[w],row=new int[w];
                for(int y=0;y<b.getHeight();y++){
                    b.getPixels(src,0,w,0,y,w,1);mask.getPixels(m,0,w,0,y,w,1);fx.getPixels(row,0,w,0,y,w,1);
                    for(int i=0;i<w;i++){int alpha=src[i]>>>24;row[i]=alpha==0?0:blend(row[i],src[i],Math.min(1,(m[i]>>>24)/(float)alpha));}
                    mask.setPixels(row,0,w,0,y,w,1);
                }
                return mask;
            }finally{fx.recycle();}
        }catch(Exception|Error e){mask.recycle();throw e;}
    }
}
