package studio.luma.photo;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import java.security.SecureRandom;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONObject;
import org.json.JSONArray;
import static studio.luma.photo.Editor.args;

/** Owns the canvas and MCP transport independently of any Activity window. */
final class RuntimeSession {
    interface Observer { void changed(); default void error(String message) {} }
    private static RuntimeSession instance;
    static synchronized RuntimeSession get(Context c) {
        if (instance==null) instance=new RuntimeSession(c.getApplicationContext());
        return instance;
    }
    final Context context;
    final Editor ed;
    final PreviewController preview;
    final ExecutorService worker=Executors.newSingleThreadExecutor(r->new Thread(r,"Luma-editor"));
    final AtomicBoolean busy=new AtomicBoolean();
    final Handler main=new Handler(Looper.getMainLooper());
    final CopyOnWriteArrayList<Observer> observers=new CopyOnWriteArrayList<>();
    volatile McpServer server;
    private AttachmentStore inbox;
    volatile String token, phase="idle", operation="";
    volatile boolean starting;
    private RuntimeSession(Context application){context=application;ed=new Editor(application);preview=new PreviewController(this);}
    void publish(){main.post(()->{for(Observer o:observers)o.changed();});}
    void error(String msg){starting=false;main.post(()->{for(Observer o:observers){o.changed();o.error(msg);}});}
    private String connectionKey() {
        var prefs=context.getSharedPreferences("mcp_config",Context.MODE_PRIVATE);
        String saved=prefs.getString("token","");
        if(saved.matches("[A-Za-z0-9_-]{43}"))return saved;
        byte[] random=new byte[32];new SecureRandom().nextBytes(random);
        String key=Base64.encodeToString(random,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);
        if(!prefs.edit().putString("token",key).commit())throw new IllegalStateException("无法保存连接密钥");
        return key;
    }
    synchronized void startMcp() throws Exception {
        if(server!=null)return;
        String key=connectionKey();
        AttachmentStore files=new AttachmentStore(context);
        McpServer[] owner=new McpServer[1];
        McpServer s=owner[0]=new McpServer(key,new Bridge((name,args)->remote(owner[0],files,name,args)));
        try{s.start();token=key;server=s;inbox=files;starting=false;publish();}catch(Exception e){files.close();s.close();throw e;}
    }
    synchronized void stopMcp(){McpServer s=server;server=null;token=null;starting=false;if(s!=null)s.close();if(inbox!=null){inbox.close();inbox=null;}publish();}
    synchronized boolean begin(String name,String at){
        if(busy.get())return false;
        operation=name;phase=at;busy.set(true);publish();return true;
    }
    void stage(String next){phase=next;publish();}
    synchronized void done(){operation="";phase="idle";busy.set(false);publish();}
    JSONObject status(){Editor.Frame f=ed.current;return args("layer",f!=null&&f.layer()!=null?f.layer().info():JSONObject.NULL,"layers",f==null||f.stack()==null?new JSONArray():f.stack().info(),"loaded",f!=null,"busy",busy.get(),"operation",operation,"phase",phase,"width",f==null?0:f.image().getWidth(),"height",f==null?0:f.image().getHeight(),"version",ed.version,"has_edits",ed.hasEdits(),"undo",ed.backward,"redo",ed.forward);}
    private JSONObject remote(McpServer owner,AttachmentStore files,String name,JSONObject a) throws Exception {
        boolean upload=name.equals("upload_image");
        boolean catalog=name.equals("preset_list")||name.equals("preset_save");
        boolean visible=!catalog&&!name.equals("batch_export")&&!name.equals("search_assets")&&!upload&&!name.equals("preview")&&!name.equals("get_result");
        synchronized(this){
            requireSession(owner);
            if(name.equals("status"))return Bridge.text(status());
            if(!upload&&!begin(name,(name.equals("cutout")||name.equals("subject_effect"))?"segmenting":"editing"))throw new IllegalStateException("画布正在处理，请稍后重试");
        }
        // Uploading affects only the private inbox, never the canvas. Do not interrupt showing the current preview.
        if(upload){
            try{return Bridge.text(files.upload(a));}
            catch(OutOfMemoryError e){throw new IllegalStateException("内存不足，请缩小图片后重新上传");}
        }
        if(visible)preview.step(owner,PreviewController.label(name),true);
        Future<JSONObject> result;
        try {result=worker.submit(()->{
            try {
                requireSession(owner);
                if(catalog)return Bridge.text(ed.presets().tool(ed,name,a));
                if(name.equals("batch_export"))return Bridge.text(Batch.remote(ed,files,a,Batch.album(ed),
                    ()->owner!=server,(i,n)->stage("正在批量导出 "+i+" / "+n)));
                if(name.equals("preview"))return Bridge.preview(ed.image());
                if(name.equals("get_result")){
                    var image=ed.image();
                    return Bridge.finish(image,args("preview_available",true,"width",image.getWidth(),"height",image.getHeight(),"version",ed.version));
                }
                if(name.equals("search_assets"))return Bridge.text(args("results",ed.commons.search(a.getString("query"),Editor.integer(a,"limit",6,1,10))));
                if(name.equals("import_asset")){
                    String target=a.optString("target","layer");
                    if(target.equals("canvas")){
                        if(ed.current!=null&&!a.optBoolean("replace"))throw new IllegalStateException("请确认允许清除当前画布和历史后传 replace=true");
                    }else ed.image();
                    var src=ed.commons.load(a.getString("asset_id"));requireSession(owner);
                    switch(target){case "canvas"->ed.open(src);case "layer"->ed.addLayer(src,a);case "background"->ed.composite(src,false);default->throw new IllegalArgumentException("未知素材用途");}
                    preview.result(owner,false,false);return edited();
                }
                if(name.equals("layer_add")||name.equals("import_image")||name.equals("add_image")||name.equals("replace_background")) {
                    boolean importing=name.equals("import_image");
                    if(importing&&ed.hasEdits()&&!a.optBoolean("replace",false))
                        throw new IllegalStateException("当前画布有编辑记录；先询问用户是否放弃当前编辑和撤销历史，再传 replace=true，或先保存原画布");
                    if(!importing)ed.image();
                    String id=a.getString("image_id");
                    var image=files.decode(id);
                    boolean retained=false;
                    try {
                        requireSession(owner);
                        if(importing){ed.open(image);retained=true;}
                        else if(name.equals("replace_background"))ed.composite(image,false);
                        else {ed.addLayer(image,a);retained=true;}
                    } finally {if(!retained)image.recycle();}
                    files.remove(id);
                    preview.result(owner,false,false);
                    return edited();
                }
                if(name.equals("export")||name.equals("finish")) {
                    boolean save=name.equals("export")||a.optBoolean("save",false);
                    Uri u=null;
                    if(save){stage("saving");preview.step(owner,"正在保存",false);u=ed.export(a.optString("format","png"),Editor.integer(a,"quality",95,1,100));}
                    stage("previewing");preview.step(owner,"正在生成预览",false);
                    JSONObject meta=args("preview_available",true,"saved",save,"width",ed.image().getWidth(),"height",ed.image().getHeight(),"version",ed.version,
                        "message",save?"已导出原尺寸成品，返回的图片是预览。":"已返回本次成品预览，可继续修改这张画布。");
                    if(u!=null){meta.put("uri",u.toString());meta.put("album","Pictures/LumaStudio");}
                    JSONObject reply;
                    try{reply=Bridge.finish(ed.image(),meta);}catch(Exception|OutOfMemoryError e){if(u==null)throw new IllegalStateException("无法生成成品预览");meta.put("preview_available",false);meta.put("message","原尺寸成品已保存，但未能生成返回图片。");reply=Bridge.text(meta);}
                    preview.result(owner,true,save);return reply;
                }
                ed.apply(name,a);preview.result(owner,false,false);return edited();
            }catch(OutOfMemoryError e){if(visible)preview.failed(owner);throw new IllegalStateException("内存不足，请缩小图片后再试");}
            catch(Exception e){if(visible)preview.failed(owner);throw e;}finally{done();}
        });}catch(RejectedExecutionException e){done();throw e;}
        try{return result.get();}catch(ExecutionException e){if(e.getCause() instanceof Exception x)throw x;throw new IllegalStateException("处理失败");}
    }
    private void requireSession(McpServer owner){
        if(owner==null||owner!=server)throw new IllegalStateException("MCP 已停止，请重新连接后重试");
    }
    private JSONObject edited(){
        return Bridge.text(args("ok",true,"width",ed.image().getWidth(),"height",ed.image().getHeight(),"version",ed.version,
                "next","整项修图完成后调用 finish 一次，返回成品并更新悬浮预览。"));
    }
}
