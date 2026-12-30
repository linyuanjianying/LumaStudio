package studio.luma.photo;

import android.content.*;
import android.graphics.Bitmap;
import android.provider.Settings;
import android.os.Handler;
import android.widget.Toast;

/** One preview per MCP service, independent of the foreground app. UI state lives on main. */
final class PreviewController {
    final RuntimeSession session;
    final Handler main;
    final Context app;
    final SharedPreferences prefs;
    final FloatingPreview window;
    private boolean running, foreground, dismissed, watching, picking;
    private long lastPickerTap=-1000;
    private int serial, displayed=-1;
    private Runnable delayed;
    private final BroadcastReceiver unlock=new BroadcastReceiver(){
        public void onReceive(Context c,Intent i){if(!dismissed)standby();}
    };
    PreviewController(RuntimeSession s){
        session=s;app=s.context;main=s.main;prefs=app.getSharedPreferences("preview",0);
        window=new FloatingPreview(app);
        window.onPick=this::chooseImage;
        window.onDismiss=()->{cancel();dismissed=true;displayed=-1;};
    }
    boolean enabled(){return prefs.getBoolean("active",false)&&Settings.canDrawOverlays(app);}
    boolean pinned(){return prefs.getBoolean("pin",true);}
    void configure(boolean active,boolean pin){
        prefs.edit().putBoolean("active",active).putBoolean("pin",pin).apply();
        reset();standby();
    }
    void start(){
        running=true;dismissed=false;
        if(!watching)try{
            IntentFilter filter=new IntentFilter(Intent.ACTION_USER_PRESENT);
            if(android.os.Build.VERSION.SDK_INT>=33)app.registerReceiver(unlock,filter,Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(unlock,filter);
            watching=true;
        }catch(RuntimeException ignored){}
        standby();
    }
    void stop(){
        running=false;picking=false;reset();
        if(watching){try{app.unregisterReceiver(unlock);}catch(RuntimeException ignored){}watching=false;}
    }
    void editorVisible(boolean visible){
        foreground=visible;
        if(visible)reset();else standby();
    }
    private void standby(){
        if(running&&!foreground&&!picking&&!dismissed&&enabled()&&pinned()&&!window.visible()&&!session.busy.get())
            window.waiting(session.ed.current==null?"选图后开始修图":"等待 Agent 指令");
    }
    static Intent pickerIntent(Context c){
        return new Intent(c,OverlayPicker.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
    private void chooseImage(){
        if(!running||!enabled()||picking||!window.visible())return;
        if(session.busy.get()){
            Toast.makeText(app,"正在处理，请稍候再选图",Toast.LENGTH_SHORT).show();return;
        }
        long now=android.os.SystemClock.elapsedRealtime();
        if(now-lastPickerTap<700)return;
        lastPickerTap=now;
        // Keep the overlay visible until Android actually starts our picker Activity.
        try{app.startActivity(pickerIntent(app));}
        catch(RuntimeException denied){Toast.makeText(app,"请下拉通知栏，点映简通知中的「选图」",Toast.LENGTH_SHORT).show();}
    }
    void pickerOpened(){picking=true;reset();}
    void pickerCancelled(McpServer owner){
        picking=false;
        if(active(owner))standby();
    }
    void pickerLoading(McpServer owner){if(active(owner))McpForeground.notice("正在导入所选图片",true);}
    void pickerFinished(McpServer owner,boolean loaded){
        picking=false;
        if(!active(owner))return;
        McpForeground.notice(loaded?"图片已就绪 · 可让 Agent 修图":"未能导入图片 · 请重新选图",false);
        if(!loaded){standby();return;}
        if(!enabled()||foreground)return;
        cancel();dismissed=false;
        displayed=session.ed.version;
        window.waiting("图片已就绪 · 等待指令");
    }
    private void cancel(){if(delayed!=null)main.removeCallbacks(delayed);delayed=null;serial++;}
    private void reset(){cancel();dismissed=false;displayed=-1;window.hide();}
    private void later(Runnable r,long delay){delayed=r;main.postDelayed(r,delay);}
    private boolean active(McpServer owner){return running&&owner!=null&&owner==session.server;}
    void step(McpServer owner,String label,boolean first){
        main.post(()->{
            if(!active(owner))return;
            if(first)cancel();
            McpForeground.notice(label,true);
            if(!foreground&&!picking&&!dismissed&&enabled())window.progress("映简  ·  "+label);
        });
    }
    void result(McpServer owner,boolean finalStep,boolean saved){
        int rev=session.ed.version;
        Bitmap image=session.ed.image(),original=session.ed.original;
        main.post(()->{
            if(!active(owner))return;
            McpForeground.notice(saved?"已保存到相册":finalStep?"成品已就绪":"画布已更新",false);
            if(foreground||picking||dismissed||!enabled())return;
            Runnable render=()->{
                delayed=null;
                if(!active(owner)||picking||dismissed||!enabled()||rev!=session.ed.version){window.hide();return;}
                displayed=rev;
                if(!window.show(image,original,saved,()->save(window,image)))displayed=-1;
            };
            // Wait briefly for the next tool to avoid flashing intermediate images in a batch.
            if(finalStep)render.run();else{
                window.waiting("映简  ·  已更新");later(render,700);
            }
        });
    }
    void failed(McpServer owner){
        main.post(()->{
            if(!active(owner))return;
            McpForeground.notice("处理失败，请查看 Agent 提示",false);
            if(foreground||picking||dismissed||!enabled())return;
            window.waiting("映简  ·  处理失败");
            later(()->{window.idle();standby();},2200);
        });
    }
    void localChange(){if(displayed!=session.ed.version)reset();}
    void save(FloatingPreview target,Bitmap image){
        int ticket=serial;
        session.worker.execute(()->{
            boolean success=false;
            try{session.ed.exportBitmap(image,"png",95);success=true;}catch(Exception|OutOfMemoryError ignored){}
            boolean ok=success;
            main.post(()->{
                if(target!=window||ticket==serial)target.saved(ok);
                Toast.makeText(app,ok?"已保存到 Pictures/LumaStudio":"保存失败，请检查存储空间",Toast.LENGTH_SHORT).show();
            });
        });
    }
    static String label(String name){return switch(name){
        case "layer_add","import_asset" -> "正在添加素材";case "layer_mask" -> "正在调整蒙版";case "layer_configure","layer_transform","layer_opacity","layer_blend" -> "正在调整图层";case "import_image" -> "正在导入图片";case "add_image" -> "正在叠加图片";case "replace_background" -> "正在更换背景";
        case "draw_layers" -> "正在绘制图形";case "new_canvas" -> "正在创建画布";case "repair","replace_text","local_adjust","lasso_adjust","wand_adjust" -> "正在局部修图";
        case "clone_stamp" -> "正在仿制";
        case "retouch" -> "正在采样修补";case "refine_mask" -> "正在精修边缘";case "id_photo" -> "正在合成证件照";
        case "cutout","subject_effect" -> "正在识别主体";case "background" -> "正在换背景";
        case "perspective" -> "正在矫正透视";
        case "straighten" -> "正在旋转校平";
        case "rotate","flip","resize","crop" -> "正在调整画幅";
        case "text" -> "正在添加文字";case "stroke","mosaic" -> "正在局部修饰";
        case "batch_export" -> "正在批量导出";
        case "preset_save","preset_list" -> "正在读取调色预设";
        case "preset_apply" -> "正在套用预设";
        case "filter" -> "正在应用滤镜";case "curve" -> "正在应用曲线";case "adjust","hsl" -> "正在调色";
        case "finish" -> "正在生成预览";case "export" -> "正在保存";
        default -> "正在更新画布";
    };}
}
