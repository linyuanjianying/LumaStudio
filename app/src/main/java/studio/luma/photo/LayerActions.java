package studio.luma.photo;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;
import static studio.luma.photo.Editor.args;

final class LayerActions {
    private LayerActions(){}

    static void add(Main host,LinearLayout body,AlertDialog dialog,PhotoLayer layer,int position,int count,int version){
        int id=layer.id();
        LinearLayout row=host.line(false);
        host.gap(body,4);body.addView(row);
        button(host,row,"复制",id,count<LayerStack.LIMIT,()->
            apply(host,dialog,version,"正在复制图层…","layer_duplicate",args("layer_id",id)));
        button(host,row,"上移",id,position<count,()->
            apply(host,dialog,version,"正在移动图层…","layer_configure",args("layer_id",id,"index",position+1)));
        button(host,row,"下移",id,position>1,()->
            apply(host,dialog,version,"正在移动图层…","layer_configure",args("layer_id",id,"index",position-1)));
        button(host,row,"删除",id,true,()->{
            if(!ready(host,version))return;
            host.show(host.dialog().setTitle("删除图层 "+id+"？").setMessage("删除后可撤销，底图不受影响。")
                .setNegativeButton("取消",null).setPositiveButton("删除",(d,k)->
                    apply(host,dialog,version,"正在删除图层…","layer_delete",args("layer_id",id))).create());
        });
    }

    private static void button(Main host,LinearLayout row,String title,int id,boolean enabled,Runnable click){
        TextView button=host.action(title,null,title+"图层 "+id,false,click);
        button.setTextSize(13);host.pad(button,4,5,4,5);
        button.setEnabled(enabled);if(!enabled)button.setAlpha(.5f);
        host.append(row,button,row.getChildCount()==0?0:4,1);
    }

    private static boolean ready(Main host,int version){
        if(host.ed.version!=version){host.toast("画布已改变，请重新打开图层");return false;}
        return host.hasIdleCanvas();
    }

    private static void apply(Main host,AlertDialog dialog,int version,String status,String op,JSONObject a){
        if(!ready(host,version))return;
        dialog.dismiss();
        host.work(status,()->{
            if(host.ed.version!=version)throw new IllegalStateException("画布已改变，请重新打开图层");
            host.ed.apply(op,a);
        });
    }
}
