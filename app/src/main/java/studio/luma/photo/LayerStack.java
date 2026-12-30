package studio.luma.photo;

import android.graphics.*;
import java.util.*;
import org.json.*;
import static studio.luma.photo.Editor.*;

/** Immutable stack, bottom to top. Frames share original source bitmaps. */
record LayerStack(Bitmap base,List<PhotoLayer> layers) {
    static final int LIMIT=8;
    LayerStack {layers=List.copyOf(layers);}
    PhotoLayer top(){return layers.get(layers.size()-1);}
    JSONArray info(){JSONArray result=new JSONArray();for(int i=0;i<layers.size();i++){PhotoLayer l=layers.get(i);result.put(args("layer_id",l.id(),"index",i+1,"visible",l.visible(),"has_mask",l.mask()!=null,"x",l.x(),"y",l.y(),"scale",l.scale(),"rotation",l.rotation(),"opacity",l.opacity(),"blend",l.blend()));}return result;}
    LayerStack add(PhotoLayer layer){
        if(layers.size()>=LIMIT)throw new IllegalStateException("最多添加 8 个图片图层");
        var result=new ArrayList<>(layers);result.add(layer);
        return checked(result);
    }
    LayerStack duplicate(int id,int nextId){
        int i=find(id);
        if(layers.size()>=LIMIT)throw new IllegalStateException("最多添加 8 个图片图层");
        var result=new ArrayList<>(layers);result.add(i+1,layers.get(i).copyWithId(nextId));
        return checked(result);
    }
    LayerStack remove(int id){
        int i=find(id);
        var result=new ArrayList<>(layers);result.remove(i);
        return new LayerStack(base,result);
    }
    private LayerStack checked(List<PhotoLayer> result){
        long bytes=base.getAllocationByteCount(),projectBytes=4L*base.getWidth()*base.getHeight();
        var seen=new IdentityHashMap<Bitmap,Boolean>();seen.put(base,true);
        for(PhotoLayer l:result){
            if(seen.put(l.source(),true)==null)bytes+=l.source().getAllocationByteCount();
            if(l.mask()!=null&&seen.put(l.mask(),true)==null)bytes+=l.mask().getAllocationByteCount();
            // Project v1 stores separate source and mask pixels for every layer.
            projectBytes+=4L*l.source().getWidth()*l.source().getHeight();
            if(l.mask()!=null)projectBytes+=(long)((l.mask().getWidth()+3)&~3)*l.mask().getHeight();
        }
        if(Math.max(bytes,projectBytes)>144_000_000L)throw new IllegalStateException("素材和蒙版总量过大，请缩小图片后重试");
        return new LayerStack(base,result);
    }
    private int find(int id){
        for(int i=0;i<layers.size();i++)if(layers.get(i).id()==id)return i;
        throw new IllegalArgumentException("图层已不存在，请刷新图层列表");
    }
    LayerStack mask(JSONObject a)throws JSONException{
        int i=find(integer(a,"layer_id",0,1,Integer.MAX_VALUE));PhotoLayer layer=layers.get(i);
        Bitmap mask=LayerMask.edit(layer,a);if(mask==layer.mask())return this;
        var result=new ArrayList<>(layers);result.set(i,layer.withMask(mask));
        try{return checked(result);}catch(RuntimeException|Error e){if(mask!=null)mask.recycle();throw e;}
    }
    LayerStack edit(JSONObject a,boolean manage)throws JSONException{
        int id=integer(a,"layer_id",top().id(),1,Integer.MAX_VALUE);
        int old=find(id);
        var result=new ArrayList<>(layers);
        PhotoLayer layer=result.remove(old);
        int index=manage?integer(a,"index",old+1,1,layers.size())-1:old;
        result.add(index,layer.edit(a));return new LayerStack(base,result);
    }
    Bitmap render(){
        Bitmap out=blank(base);Canvas c=new Canvas(out);
        c.drawBitmap(base,null,new Rect(0,0,base.getWidth(),base.getHeight()),QUALITY);
        for(PhotoLayer layer:layers)layer.draw(c,base.getWidth(),base.getHeight());
        return out;
    }
}
