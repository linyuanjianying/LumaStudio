package studio.luma.photo;

import android.graphics.Bitmap;
import android.net.Uri;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.io.IOException;
import org.json.*;
import static studio.luma.photo.Editor.args;

/** Inputs and their decoded bitmaps belong to this run, never to the active Editor.Frame. */
final class Batch {
    static final int MAX=30;
    record Options(Recipe recipe,int maxEdge,String format,int quality){
        Options {
            if(recipe==null||maxEdge<0||maxEdge>4096||quality<1||quality>100||!("png".equals(format)||"jpg".equals(format)))
                throw new IllegalArgumentException("请检查批量导出参数");
        }
    }
    interface Source {Bitmap load(int i)throws Exception;}
    interface Destination {Uri save(int i,Bitmap image,String format,int quality)throws Exception;}
    interface Progress {void show(int i,int total);}
    record Item(int index,Uri uri,String error){}
    record Result(int total,List<Item> items){
        int saved(){int n=0;for(Item item:items)if(item.uri!=null)n++;return n;}
        int failed(){return items.size()-saved();}
        int skipped(){return total-items.size();}
        JSONObject json(){
            JSONArray output=new JSONArray();
            for(Item item:items)output.put(item.uri==null?args("index",item.index,"error",item.error):args("index",item.index,"uri",item.uri.toString()));
            return args("total",total,"saved",saved(),"failed",failed(),"not_processed",skipped(),"items",output,"album","Pictures/LumaStudio");
        }
    }
    static Bitmap shrink(Bitmap image,int edge){
        int w=image.getWidth(),h=image.getHeight(),longest=Math.max(w,h);
        if(edge==0||longest<=edge)return image;
        double k=edge/(double)longest;
        return Bitmap.createScaledBitmap(image,Math.max(1,(int)Math.round(w*k)),Math.max(1,(int)Math.round(h*k)),true);
    }
    static Result run(int total,Options settings,Source input,Destination output,BooleanSupplier stop,Progress progress){
        if(total<1||total>MAX)throw new IllegalArgumentException("每批请选择 1–30 张图片");
        List<Item> items=new ArrayList<>(total);
        for(int i=0;i<total&&!stop.getAsBoolean();i++){
            progress.show(i+1,total);
            Bitmap decoded=null,scaled=null,result=null;String error="读取失败，请检查图片和权限";
            try{
                decoded=input.load(i);if(decoded==null)throw new IOException();
                if(stop.getAsBoolean())break;
                error="处理失败，请尝试较小尺寸";
                scaled=shrink(decoded,settings.maxEdge);
                if(scaled!=decoded){decoded.recycle();decoded=null;}
                result=settings.recipe.render(scaled,stop);
                if(stop.getAsBoolean())break;
                if(result!=scaled){scaled.recycle();scaled=null;decoded=null;}
                error="保存失败，请检查存储空间";
                Uri uri=output.save(i,result,settings.format,settings.quality);
                if(uri==null)throw new IOException();
                items.add(new Item(i+1,uri,null));
            }catch(CancellationException e){break;}
            catch(OutOfMemoryError e){items.add(new Item(i+1,null,"内存不足，已停止"));break;}
            catch(Exception e){items.add(new Item(i+1,null,error));}
            finally{
                if(result!=null&&result!=scaled)result.recycle();
                if(scaled!=null&&scaled!=decoded)scaled.recycle();
                if(decoded!=null)decoded.recycle();
            }
        }
        return new Result(total,items);
    }
    static String id(){return UUID.randomUUID().toString().substring(0,12);}
    static Destination album(Editor ed){
        String prefix="Luma-Batch-"+id()+"-";
        return (i,b,format,quality)->ed.exportBitmap(b,format,quality,prefix+String.format(Locale.ROOT,"%02d",i+1));
    }
    static JSONObject remote(Editor ed,AttachmentStore files,JSONObject a,Destination output,BooleanSupplier stop,Progress progress)throws Exception{
        if(!Boolean.TRUE.equals(a.opt("save")))throw new IllegalArgumentException("批量另存须明确指定 save=true");
        JSONArray array=a.getJSONArray("image_ids");
        if(array.length()<1||array.length()>6)throw new IllegalArgumentException("每批需 1–6 个上传 ID");
        List<String> ids=new ArrayList<>();
        for(int i=0;i<array.length();i++){
            String id=array.getString(i);if(ids.contains(id))throw new IllegalArgumentException("不能重复使用同一个 image_id");ids.add(id);
        }
        if(a.has("preset")&&a.has("filter"))throw new IllegalArgumentException("请只选预设或滤镜中的一项");
        Recipe r=a.has("preset")?ed.presets().get(a.getString("preset")):a.has("filter")?Recipe.filter(a.getString("filter")):Recipe.EMPTY;
        Options options=new Options(r.scaled(Editor.integer(a,"strength",100,0,100)),Editor.integer(a,"max_edge",0,0,4096),a.optString("format","png"),Editor.integer(a,"quality",95,1,100));
        Result result=run(ids.size(),options,i->files.decode(ids.get(i)),(i,b,format,quality)->{
            Uri saved=output.save(i,b,format,quality);
            if(saved!=null)files.remove(ids.get(i));return saved;
        },stop,progress);
        return result.json();
    }
}
