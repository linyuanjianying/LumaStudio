package studio.luma.photo;

import android.app.AlertDialog;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static studio.luma.photo.Ui.*;

/** System picker only. No library-wide permissions, no reuse of the single-photo import path. */
final class BatchDialog {
    static final int REQUEST=6;
    static void pick(Main host){
        if(host.busy.get()){host.toast("请等待当前操作完成");return;}
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{host.startActivityForResult(i,REQUEST);}catch(ActivityNotFoundException e){host.toast("找不到系统文件选择器");}
    }
    static List<Uri> collect(Intent data){
        LinkedHashSet<Uri> unique=new LinkedHashSet<>();ClipData clip=data.getClipData();
        if(clip!=null&&clip.getItemCount()>0){
            for(int i=0;i<clip.getItemCount();i++){
                unique.add(clip.getItemAt(i).getUri());
                if(unique.size()>Batch.MAX)throw new IllegalArgumentException("一次最多 30 张，请减少选择");
            }
        }else unique.add(data.getData());
        for(Uri uri:unique)if(uri==null||!"content".equals(uri.getScheme())||uri.getAuthority()==null)throw new IllegalArgumentException("请从系统文件选择器选择照片");
        return new ArrayList<>(unique);
    }
    static void open(Main host,Intent data){
        List<Uri> selected;
        try{selected=collect(data);}catch(IllegalArgumentException e){host.toast(e.getMessage());return;}
        catch(RuntimeException e){host.toast("未能读取所选图片，请重新选择");return;}
        host.worker.execute(()->{
            var catalog=new LinkedHashMap<String,Recipe>();String warning="";
            try{catalog.putAll(host.ed.presets().list());}catch(Exception e){warning="预设暂不可用，仍可选择内置滤镜。";}
            String message=warning;
            host.runOnUiThread(()->{
                if(host.isDestroyed()||host.isFinishing())return;
                if(host.busy.get()){host.toast("正在处理其他任务，请稍后再试");return;}
                new BatchDialog(host,selected).show(catalog,message);
            });
        });
    }
    private final Main host;
    private final List<Uri> images;
    private final List<Recipe> recipes=new ArrayList<>();
    private final int[] edges={0,2560,2048,1600,1080,720};
    private Spinner looks,size,format;
    private SeekBar strength,quality;
    private AlertDialog settings;
    private BatchDialog(Main host,List<Uri> images){this.host=host;this.images=images;}
    private boolean alive(){return !host.isFinishing()&&!host.isDestroyed();}
    private Spinner spinner(LinearLayout body,String name,String... options){
        Spinner box=new Spinner(host);box.setContentDescription(name);
        ArrayAdapter<String> adapter=new ArrayAdapter<>(host,android.R.layout.simple_spinner_item,options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);box.setAdapter(adapter);
        body.addView(box,new LinearLayout.LayoutParams(-1,host.dp(TOUCH)));return box;
    }
    private void show(Map<String,Recipe> saved,String warning){
        LinearLayout body=host.line(true);host.pad(body,18,4,18,10);
        body.addView(host.label("将另存到相册 Pictures / LumaStudio，不改原图和当前画布。",14,TEXT));
        if(!warning.isEmpty())body.addView(host.label(warning,13,DIM));
        host.gap(body,10);body.addView(host.heading("调色方案",15));
        List<String> names=new ArrayList<>();Editor.Frame frame=host.ed.current;
        if(frame!=null&&!frame.recipe().empty()&&!frame.recipe().truncated){
            names.add("当前调色 · "+frame.recipe().steps.size()+" 步");recipes.add(frame.recipe());
        }
        List<String> keys=new ArrayList<>(saved.keySet());Collections.reverse(keys);
        for(String key:keys){names.add("预设 · "+key);recipes.add(saved.get(key));}
        names.add("不调色 · 仅改尺寸或格式");recipes.add(Recipe.EMPTY);
        for(int i=0;i<Editor.FILTER.length;i++){names.add("滤镜 · "+Recipe.FILTER_NAMES[i]);recipes.add(Recipe.filter(Editor.FILTER[i]));}
        looks=spinner(body,"调色方案",names.toArray(new String[0]));
        LinearLayout intensity=host.line(true);body.addView(intensity);strength=host.option(intensity,"参数强度",0,100,100);
        TextView sample=host.action("预览第一张",false,this::preview);body.addView(sample);
        host.gap(body,10);body.addView(host.heading("输出设置",15));
        size=spinner(body,"长边上限","不额外缩小","长边 2560 px","长边 2048 px","长边 1600 px","长边 1080 px","长边 720 px");
        format=spinner(body,"图片格式","PNG · 保留透明度","JPG · 透明处填白");
        LinearLayout jpeg=host.line(true);body.addView(jpeg);quality=host.option(jpeg,"JPG 质量",1,100,95);
        body.addView(host.label("先缩图再调色，不放大小图。单边最多 4096 像素，总计不超过 1200 万像素。仅导出静态画面，不保留原文件元数据。",13,DIM));
        AdapterView.OnItemSelectedListener options=new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> parent,View view,int i,long id){
                intensity.setVisibility(recipes.get(Math.max(0,looks.getSelectedItemPosition())).empty()?View.GONE:View.VISIBLE);
                jpeg.setVisibility(format.getSelectedItemPosition()==1?View.VISIBLE:View.GONE);
            }
            public void onNothingSelected(AdapterView<?> parent){}
        };
        jpeg.setVisibility(View.GONE);intensity.setVisibility(recipes.get(0).empty()?View.GONE:View.VISIBLE);
        looks.setOnItemSelectedListener(options);format.setOnItemSelectedListener(options);
        settings=host.show(host.dialog().setTitle("批量处理 · "+images.size()+" 张").setView(host.verticalScroll(body))
            .setNeutralButton("重选",(d,i)->pick(host)).setNegativeButton("取消",null).setPositiveButton("开始导出",null).create());
        settings.getButton(-1).setOnClickListener(v->start(options()));
    }
    private Batch.Options options(){
        return new Batch.Options(recipes.get(Math.max(0,looks.getSelectedItemPosition())).scaled(strength.getProgress()),
            edges[Math.max(0,size.getSelectedItemPosition())],format.getSelectedItemPosition()==1?"jpg":"png",quality.getProgress());
    }
    private void preview(){
        if(host.busy.get()){host.toast("请等待当前操作完成");return;}
        Batch.Options choice=options();LinearLayout body=host.line(true);host.pad(body,18,4,18,10);
        ImageView image=new ImageView(host);image.setContentDescription("首张照片调色预览");image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        body.addView(image,new LinearLayout.LayoutParams(-1,host.dp(236)));
        TextView hint=host.label("正在生成预览…",13,DIM);body.addView(hint);
        AlertDialog dialog=host.show(host.dialog().setTitle("第一张 · 缩略图").setView(host.verticalScroll(body)).setPositiveButton("返回",null).create());
        AtomicBoolean cancel=new AtomicBoolean();dialog.setOnDismissListener(d->cancel.set(true));
        host.worker.execute(()->{
            if(cancel.get())return;
            Bitmap decoded=null,out=null;
            try{
                decoded=Editor.decode(ImageDecoder.createSource(host.getContentResolver(),images.get(0)),480);
                out=choice.recipe().render(decoded,cancel::get);
                if(choice.format().equals("jpg")){
                    Bitmap white=Editor.flattenWhite(out);if(out!=decoded)out.recycle();out=white;
                }
                Bitmap rendered=out;
                host.runOnUiThread(()->{
                    if(!alive()||!dialog.isShowing()){rendered.recycle();return;}
                    image.setImageBitmap(rendered);hint.setText("仅预览调色和透明背景，未导出文件。");
                });
            }catch(Exception|OutOfMemoryError e){
                if(out!=null&&out!=decoded)out.recycle();out=null;
                host.runOnUiThread(()->{if(alive()&&dialog.isShowing())hint.setText("无法预览第一张，可重选照片。导出时会跳过失败项。");});
            }finally{if(decoded!=null&&decoded!=out)decoded.recycle();}
        });
    }
    private void start(Batch.Options choice){
        if(!host.session.begin("batch_export","准备批量导出…")){host.toast("请等待当前操作完成");return;}
        settings.dismiss();AtomicBoolean stop=new AtomicBoolean();
        LinearLayout body=host.line(true);host.pad(body,20,12,20,10);
        TextView progress=host.label("正在准备…",15,TEXT);progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(progress);
        ProgressBar bar=new ProgressBar(host,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(images.size());bar.setContentDescription("批量导出进度");
        body.addView(bar,new LinearLayout.LayoutParams(-1,host.dp(24)));body.addView(host.label("请保持映简打开。停止后，已保存的照片会保留。",13,DIM));
        AlertDialog d=host.show(host.dialog().setTitle("批量导出").setView(body).setCancelable(false).setNegativeButton("停止",null).create());
        d.getButton(-2).setOnClickListener(v->{stop.set(true);host.enabled(v,false);progress.setText("正在停止，等待当前操作结束…");});
        d.setOnDismissListener(v->stop.set(true));
        host.worker.execute(()->{
            try{
                Batch.Result result=Batch.run(images.size(),choice,
                    i->Editor.decode(ImageDecoder.createSource(host.getContentResolver(),images.get(i)),choice.maxEdge()),
                    Batch.album(host.ed),()->stop.get()||host.isDestroyed(),(i,n)->{
                        String text="正在处理第 "+i+" 张，共 "+n+" 张";host.session.stage(text);
                        host.runOnUiThread(()->{if(alive()&&!stop.get()){bar.setProgress(i-1);progress.setText(text);}});
                    });
                host.runOnUiThread(()->{if(alive()){d.dismiss();report(result);}});
            }catch(Exception|OutOfMemoryError e){host.runOnUiThread(()->{if(alive()){d.dismiss();host.toast("导出已中断，请到相册核对已保存的照片");}});}
            finally{host.session.done();}
        });
    }
    private void report(Batch.Result result){
        StringBuilder s=new StringBuilder("已保存 "+result.saved()+" 张，失败 "+result.failed()+" 张，未处理 "+result.skipped()+" 张。");
        if(result.saved()>0)s.append("\n相册：Pictures / LumaStudio");
        for(Batch.Item item:result.items())if(item.error()!=null)s.append("\n第 ").append(item.index()).append(" 张：").append(item.error());
        host.show(host.dialog().setTitle(result.skipped()>0?"批量处理已停止":result.failed()>0?"部分图片未导出":"批量导出完成")
            .setMessage(s).setPositiveButton("完成",null).setNeutralButton("再选一批",(d,i)->pick(host)).create());
    }
}
