package studio.luma.photo;

import android.graphics.Bitmap;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.CancellationException;
import org.json.*;
import static studio.luma.photo.Editor.*;

/** Immutable color instructions. Never retains a photo, mask, URI or arbitrary tool arguments. */
final class Recipe {
    static final int LIMIT=32;
    static final Recipe EMPTY=new Recipe(Collections.emptyList(),false);
    static final String[] ADJUST_NAMES={"亮度","对比","饱和","色温","色调","高光","阴影","曝光","锐化","模糊","柔化","暗角","颗粒","色相","色阶","中间调","鼓包与收缩","旋涡","透明前景投影","白色色阶","黑色色阶","清晰度","去雾","自然饱和"};
    static final String[] FILTER_NAMES={"自动增强","黑白","高反差","胶片","暖阳","冷调","柔彩","复古"};
    private static final String[] BANDS={"红","黄","绿","青","蓝","品红"};
    final List<Step> steps;
    final boolean truncated;
    private Recipe(List<Step> list,boolean truncated){
        this.steps=Collections.unmodifiableList(new ArrayList<>(list));this.truncated=truncated;
    }
    static boolean supported(String key){
        return Arrays.asList(ADJ).contains(key)&&!key.equals("twirl")&&!key.equals("bulge")&&!key.equals("drop_shadow");
    }
    // Store the numeric values themselves, not a caller-owned, mutable JSONObject.
    record Step(String op,String key,double x,int y,int z){
        static Step read(String op,JSONObject a)throws JSONException{
            return switch(op){
                case "adjust" -> {
                    String key=a.getString("key");if(!supported(key)||!a.has("value"))throw new IllegalArgumentException("不是可复用的全图调色");
                    yield new Step(op,key,num(a,"value",0,Effects.minimum(key),100),0,0);
                }
                case "filter" -> {
                    String key=a.getString("key");if(!Arrays.asList(FILTER).contains(key))throw new IllegalArgumentException("未知滤镜");
                    yield new Step(op,key,num(a,"strength",100,0,100),0,0);
                }
                case "curve" -> {
                    String channel=a.optString("channel","rgb");ToneCurve.mask(channel);
                    yield new Step(op,channel,integer(a,"shadows",64,0,255),integer(a,"midtones",128,0,255),integer(a,"highlights",192,0,255));
                }
                case "hsl" -> {
                    String channel=a.getString("channel");Hsl.center(channel);
                    yield new Step(op,channel,integer(a,"hue",0,-180,180),integer(a,"saturation",0,-100,100),integer(a,"lightness",0,-100,100));
                }
                default -> throw new IllegalArgumentException("不支持的预设步骤");
            };
        }
        boolean neutral(){return op.equals("curve")?x==64&&y==128&&z==192:x==0&&y==0&&z==0;}
        JSONObject json(){return switch(op){
            case "curve" -> args("op",op,"channel",key,"shadows",(int)x,"midtones",y,"highlights",z);
            case "hsl" -> args("op",op,"channel",key,"hue",(int)x,"saturation",y,"lightness",z);
            default -> args("op",op,"key",key,op.equals("filter")?"strength":"value",x);
        };}
        Step scaled(double k){return switch(op){
            case "curve" -> new Step(op,key,Math.round(64+(x-64)*k),(int)Math.round(128+(y-128)*k),(int)Math.round(192+(z-192)*k));
            case "hsl" -> new Step(op,key,Math.round(x*k),(int)Math.round(y*k),(int)Math.round(z*k));
            default -> new Step(op,key,x*k,0,0);
        };}
        Bitmap apply(Bitmap src){return switch(op){
            case "adjust" -> Effects.adjust(src,key,(float)x);
            case "filter" -> Effects.filter(src,key,(float)x);
            case "curve" -> Effects.curve(src,key,(int)x,y,z);
            case "hsl" -> Effects.hsl(src,key,(int)x,y,z);
            default -> throw new IllegalStateException("不支持的预设步骤");
        };}
        String label(){
            String value=x==(int)x?Integer.toString((int)x):String.format(Locale.ROOT,"%.2f",x);
            return switch(op){
                case "filter" -> FILTER_NAMES[Arrays.asList(FILTER).indexOf(key)]+" · "+value+"%";
                case "adjust" -> ADJUST_NAMES[Arrays.asList(ADJ).indexOf(key)]+" · "+value;
                case "hsl" -> "HSL "+BANDS[Arrays.asList(Hsl.BANDS).indexOf(key)]+" · "+value+"° / "+y+" / "+z;
                default -> "曲线 "+key.toUpperCase(Locale.ROOT)+" · "+value+" / "+y+" / "+z;
            };
        }
    }
    static Recipe filter(String key){
        if(!Arrays.asList(FILTER).contains(key))throw new IllegalArgumentException("未知滤镜");
        return EMPTY.add(new Step("filter",key,100,0,0));
    }
    boolean empty(){return steps.isEmpty();}
    Recipe add(Step step){
        if(step.neutral())return this;
        ArrayList<Step> copy=new ArrayList<>(steps);boolean full=copy.size()==LIMIT;
        if(full)copy.remove(0);copy.add(step);return new Recipe(copy,truncated||full);
    }
    Recipe append(Recipe more){Recipe all=this;for(Step step:more.steps)all=all.add(step);return all;}
    Recipe scaled(int percent){
        if(percent<0||percent>100)throw new IllegalArgumentException("强度应在 0–100 之间");
        if(percent==100)return this;
        Recipe result=EMPTY;for(Step step:steps)result=result.add(step.scaled(percent/100d));return result;
    }
    Bitmap render(Bitmap source,BooleanSupplier cancelled){
        Bitmap b=source;
        try{
            for(Step step:steps){
                if(cancelled.getAsBoolean())throw new CancellationException();
                Bitmap next=step.apply(b);if(b!=source&&b!=next)b.recycle();b=next;
            }
            return b;
        }catch(RuntimeException|OutOfMemoryError e){if(b!=source)b.recycle();throw e;}
    }
    String summary(){StringJoiner s=new StringJoiner("  →  ");for(Step step:steps)s.add(step.label());return s.toString();}
    JSONArray json(){JSONArray a=new JSONArray();for(Step step:steps)a.put(step.json());return a;}
    static Recipe read(JSONArray a)throws JSONException{
        if(a.length()==0||a.length()>LIMIT)throw new IllegalArgumentException("预设应有 1–32 步");
        Recipe result=EMPTY;
        for(int i=0;i<a.length();i++){
            JSONObject o=a.getJSONObject(i);Step step=Step.read(o.getString("op"),o);
            if(step.neutral())throw new IllegalArgumentException("预设含无效步骤");result=result.add(step);
        }
        return result;
    }
}
