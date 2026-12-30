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
    JSONArray info(){JSONArray result=new JSONArray();for(int i=0;i<layers.size();i++){PhotoLayer l=layers.get(i);result.put(args("layer_id",l.id(),"index",i+1,"visible",l.visible(),"x",l.x(),"y",l.y(),"scale",l.scale(),"rotation",l.rotation(),"opacity",l.opacity(),"blend",l.blend()));}return result;}
    LayerStack add(PhotoLayer layer){
        if(layers.size()>=LIMIT)throw new IllegalStateException("最多添加 8 个图片图层");
        var result=new ArrayList<>(layers);result.add(layer);
        long bytes=base.getAllocationByteCount();var seen=new IdentityHashMap<Bitmap,Boolean>();seen.put(base,true);
        for(PhotoLayer l:result)if(seen.put(l.source(),true)==null)bytes+=l.source().getAllocationByteCount();
        if(bytes>144_000_000L)throw new IllegalStateException("素材总量过大，请缩小图片后重试");
        return new LayerStack(base,result);
    }
    LayerStack edit(JSONObject a,boolean manage)throws JSONException{
        int id=integer(a,"layer_id",top().id(),1,Integer.MAX_VALUE);
        int old=-1;for(int i=0;i<layers.size();i++)if(layers.get(i).id()==id){old=i;break;}
        if(old<0)throw new IllegalArgumentException("图层已不存在，请刷新图层列表");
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
