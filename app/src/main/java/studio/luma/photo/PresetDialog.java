package studio.luma.photo;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.view.*;
import android.widget.*;
import java.util.*;
import static studio.luma.photo.Ui.*;

/** Store a selection of the current color edits, or preview a saved recipe on this canvas. */
final class PresetDialog {
    private final Main host;
    private final int version;
    private final Editor.Frame frame;
    private LinkedHashMap<String,Recipe> catalog;
    private boolean alive(){return !host.isDestroyed()&&!host.isFinishing();}
    PresetDialog(Main host){this.host=host;version=host.ed.version;frame=host.ed.current;}
    void show(){
        host.worker.execute(()->{
            try{
                var all=host.ed.presets().list();host.runOnUiThread(()->{
                    if(!alive())return;
                    if(host.ed.version!=version){host.toast("画布已变化，请重新打开预设");return;}
                    catalog=all;library();
                });
            }catch(Exception e){host.runOnUiThread(()->{if(alive())host.toast(e.getMessage());});}
        });
    }
    private void library(){
        LinearLayout body=host.line(true);host.pad(body,18,6,18,10);
        Recipe current=frame.recipe();
        AlertDialog dialog=host.dialog().setTitle("调色预设").setView(host.verticalScroll(body)).setNegativeButton("关闭",null).create();
        if(!current.empty()){
            body.addView(host.action("保存当前调色 · "+current.steps.size()+" 步",true,()->{dialog.dismiss();save(current);}));
            host.gap(body,8);
        }else body.addView(host.label("先在调色或滤镜里应用效果，再回来保存预设。",14,DIM));
        host.gap(body,8);body.addView(host.heading("我的预设 · "+catalog.size()+" / "+Presets.LIMIT,15));
        if(catalog.isEmpty()){host.gap(body,6);body.addView(host.label("预设只在本机保存，不含照片。",13,DIM));}
        List<String> names=new ArrayList<>(catalog.keySet());Collections.reverse(names);
        for(String name:names){
            Recipe recipe=catalog.get(name);host.gap(body,6);
            body.addView(host.action(name+" · "+recipe.steps.size()+" 步",false,()->{dialog.dismiss();preview(name,recipe);}));
        }
        host.show(dialog);
    }
    private void save(Recipe current){
        LinearLayout body=host.line(true);host.pad(body,20,6,20,8);
        EditText input=new EditText(host);input.setSingleLine();input.setTextColor(TEXT);input.setTextSize(16);
        input.setMinHeight(host.dp(TOUCH));input.setBackground(Ui.shape(host,INFRA,12,INPUT_EDGE));host.pad(input,10,6,10,6);
        input.setId(View.generateViewId());TextView label=host.label("预设名称 · 最多 24 个字",14,DIM);label.setLabelFor(input.getId());body.addView(label);host.gap(body,6);
        int n=1;while(catalog.containsKey("我的调色 "+n))n++;
        input.setText("我的调色 "+n);input.setSelectAllOnFocus(true);body.addView(input);host.gap(body,10);
        body.addView(host.label((current.truncated?"只列出最近 32 步。":"")+"按本次打开后的操作顺序保存勾选项，不含局部编辑、图层、投影和变形。",13,DIM));
        List<CheckBox> boxes=new ArrayList<>();
        for(Recipe.Step step:current.steps){
            CheckBox box=new CheckBox(host);box.setText(step.label());box.setTextSize(14);box.setTextColor(TEXT);box.setChecked(true);
            box.setMinHeight(host.dp(TOUCH));boxes.add(box);body.addView(box);
        }
        AlertDialog d=host.show(host.dialog().setTitle("保存调色预设").setView(host.verticalScroll(body))
            .setNegativeButton("取消",null).setPositiveButton("保存",null).create());
        d.getButton(-1).setOnClickListener(v->{
            String name;
            try{
                name=Presets.name(input.getText().toString());
                if(catalog.containsKey(name))throw new IllegalArgumentException("名称已存在，请换一个名称");
            }catch(IllegalArgumentException e){input.setError(e.getMessage());input.requestFocus();return;}
            Recipe result=Recipe.EMPTY;
            for(int i=0;i<boxes.size();i++)if(boxes.get(i).isChecked())result=result.add(current.steps.get(i));
            if(result.empty()){host.toast("请至少勾选一步");return;}
            if(host.ed.version!=version){host.toast("画布已变化，请重新选择调色步骤");d.dismiss();return;}
            Recipe snapshot=result;host.enabled(v,false);
            host.worker.execute(()->{
                try{
                    host.ed.presets().save(name,snapshot);
                    host.runOnUiThread(()->{if(alive()){d.dismiss();host.toast("已保存预设「"+name+"」");}});
                }catch(Exception e){host.runOnUiThread(()->{if(alive()){host.enabled(v,true);host.toast(e.getMessage());}});}
            });
        });
    }
    private void preview(String name,Recipe recipe){
        if(host.ed.version!=version){host.toast("画布已变化，请重新打开预设");return;}
        LinearLayout body=host.line(true);host.pad(body,18,6,18,8);
        Bitmap full=frame.image();float k=Math.min(1f,320f/Math.max(full.getWidth(),full.getHeight()));
        Bitmap thumb=Bitmap.createScaledBitmap(full,Math.max(1,Math.round(k*full.getWidth())),Math.max(1,Math.round(k*full.getHeight())),true);
        ImageView view=new ImageView(host);view.setScaleType(ImageView.ScaleType.FIT_CENTER);view.setBackground(Ui.shape(host,CANVAS,10,LINE));
        view.setContentDescription("预设效果预览");view.setImageBitmap(thumb);body.addView(view,new LinearLayout.LayoutParams(-1,host.dp(184)));
        host.gap(body,8);TextView value=host.label("",15,MINT);body.addView(value);
        SeekBar bar=new SeekBar(host);bar.setMax(100);bar.setProgress(100);bar.setKeyProgressIncrement(1);bar.setContentDescription("预设参数强度");
        bar.setProgressTintList(ColorStateList.valueOf(MINT));bar.setThumbTintList(ColorStateList.valueOf(MINT));body.addView(bar,new LinearLayout.LayoutParams(-1,host.dp(TOUCH)));
        TextView hint=host.label("",13,DIM);body.addView(hint);host.gap(body,8);body.addView(host.label(recipe.summary(),14,TEXT));
        String info="按比例调整各步参数，整套可一次撤销。"+(frame.stack()!=null?"应用将合并图片图层。":"");
        AlertDialog d=host.dialog().setTitle(name).setView(host.verticalScroll(body)).setNegativeButton("返回",(dlg,i)->library())
            .setNeutralButton("删除",(dlg,i)->confirmDelete(name,recipe)).setPositiveButton("应用",(dlg,i)->{
                int strength=bar.getProgress();if(strength==0)return;
                host.work("套用调色预设…",()->{
                    if(host.ed.version!=version)throw new IllegalStateException("画布已变化，请重新预览");
                    host.ed.applyRecipe(recipe.scaled(strength));
                });
            }).create();
        class Render implements Runnable {
            volatile int ticket;
            void update(){
                int p=bar.getProgress();value.setText("参数强度 · "+p+"%");host.state(bar,p+"%");host.enabled(d.getButton(-1),!recipe.scaled(p).empty());
                ticket++;body.removeCallbacks(this);hint.setText("正在预览…");body.postDelayed(this,100);
            }
            public void run(){
                int id=ticket,p=bar.getProgress();host.worker.execute(()->{
                    if(id!=ticket)return;
                    try{
                        Bitmap image=recipe.scaled(p).render(thumb,()->id!=ticket);
                        host.runOnUiThread(()->{
                            if(id==ticket&&d.isShowing()&&alive()){view.setImageBitmap(image);hint.setText(info);}
                            else if(image!=thumb)image.recycle();
                        });
                    }catch(Exception|OutOfMemoryError e){host.runOnUiThread(()->{if(id==ticket&&alive()){view.setImageBitmap(thumb);hint.setText("预览暂不可用，当前显示原图。");}});}
                });
            }
        }
        Render render=new Render();d.setOnDismissListener(v->{render.ticket++;body.removeCallbacks(render);});host.show(d);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int n,boolean user){render.update();}
            public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}
        });render.update();
    }
    private void confirmDelete(String name,Recipe recipe){
        host.show(host.dialog().setTitle("删除预设「"+name+"」？").setMessage("不会改变已经处理的照片。")
            .setNegativeButton("取消",(d,i)->library()).setPositiveButton("删除",(d,i)->host.worker.execute(()->{
                try{host.ed.presets().remove(name,recipe);host.runOnUiThread(()->{if(alive())show();});}
                catch(Exception e){host.runOnUiThread(()->{if(alive())host.toast(e.getMessage());});}
            })).create());
    }
}
