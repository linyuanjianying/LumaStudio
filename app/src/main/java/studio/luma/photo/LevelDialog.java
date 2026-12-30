package studio.luma.photo;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import static studio.luma.photo.Ui.*;

/** Interactive rotation preview; only the final Apply renders a new bitmap. */
final class LevelDialog {
    private final Main host;
    private final int version;
    private final Bitmap source;
    private final boolean layered;
    private final SeekBar angle;
    private final CheckBox crop,grid;
    private final TextView reading,hint;
    private final Preview preview;
    private AlertDialog dialog;

    LevelDialog(Main host){
        this.host=host;version=host.ed.version;
        Editor.Frame snapshot=host.ed.current;source=snapshot.image();layered=snapshot.stack()!=null;
        angle=new SeekBar(host);angle.setMin(-1800);angle.setMax(1800);angle.setProgress(0);
        angle.setKeyProgressIncrement(1);angle.setContentDescription("旋转角度");
        angle.setProgressTintList(ColorStateList.valueOf(MINT));angle.setThumbTintList(ColorStateList.valueOf(MINT));
        crop=check("自动裁边");grid=check("辅助网格");
        reading=host.heading("",15);hint=host.label("",13,DIM);preview=new Preview();
    }
    private CheckBox check(String label){
        CheckBox box=new CheckBox(host);box.setText(label);box.setTextColor(TEXT);box.setTextSize(14);
        box.setMinHeight(host.dp(TOUCH));box.setChecked(true);return box;
    }
    void show(){
        LinearLayout body=host.line(true);host.pad(body,16,6,16,6);
        body.addView(preview,new LinearLayout.LayoutParams(-1,host.dp(224)));
        host.gap(body,6);body.addView(host.label("沿照片中的地平线划一道，松手校平",13,DIM));
        host.gap(body,10);body.addView(reading);body.addView(angle,new LinearLayout.LayoutParams(-1,host.dp(TOUCH)));
        LinearLayout buttons=host.line(false);body.addView(buttons);
        for(int step:new int[]{-10,-1,1,10}){
            String value=Math.abs(step)==10?"1":"0.1";
            TextView b=host.action((step<0?"−":"+")+value+"°",false,()->angle.setProgress(angle.getProgress()+step));
            b.setContentDescription((step<0?"逆时针":"顺时针")+value+"度");host.pad(b,1,4,1,4);b.setTextSize(13);
            host.append(buttons,b,buttons.getChildCount()==0?0:5,1);
        }
        LinearLayout options=host.line(false);body.addView(options);host.append(options,crop,0,1);host.append(options,grid,4,1);
        body.addView(hint);
        dialog=host.dialog().setTitle("自由旋转与校平").setView(host.verticalScroll(body))
            .setNegativeButton("取消",null).setNeutralButton("重置",null)
            .setPositiveButton("应用",(d,i)->host.applyGeometry(version,"straighten",Editor.args("degrees",angle.getProgress()/10d,"auto_crop",crop.isChecked()))).create();
        host.show(dialog).getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(b->{
            angle.setProgress(0);crop.setChecked(true);grid.setChecked(true);
        });
        angle.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int n,boolean user){update();}
            public void onStartTrackingTouch(SeekBar b){} public void onStopTrackingTouch(SeekBar b){}
        });
        crop.setOnCheckedChangeListener((b,on)->update());grid.setOnCheckedChangeListener((b,on)->preview.invalidate());
        update();
    }
    private void update(){
        int n=angle.getProgress();String text=n==0?"0.0°":String.format(Locale.ROOT,"%+.1f°",n/10d);
        host.state(angle,text);
        boolean valid=true;String message;LevelFrame frame;
        try{
            frame=new LevelFrame(source.getWidth(),source.getHeight(),n/10d,crop.isChecked());
            message=crop.isChecked()?"裁去旋转产生的空边":"保留整张照片，空白处透明";
            if(frame.scale<1)message+=" · 已等比缩小";
            if(layered)message+=" · 应用会合并图层，可撤销";
        }catch(IllegalArgumentException e){
            valid=false;message=e.getMessage();frame=new LevelFrame(source.getWidth(),source.getHeight(),n/10d,false);
        }
        reading.setText("角度 "+text+(valid?"    ·    "+frame.width+" × "+frame.height:""));hint.setText(message);
        host.enabled(dialog.getButton(AlertDialog.BUTTON_POSITIVE),valid&&n!=0);
        preview.frame=frame;preview.matrix.setValues(frame.matrix);preview.invalidate();
    }
    private final class Preview extends View {
        LevelFrame frame;
        final Matrix matrix=new Matrix();
        final RectF rect=new RectF();
        final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean drawing;
        float x0,y0,x1,y1;
        Preview(){
            super(host);setContentDescription("校平预览，沿地平线划线或使用下方角度按钮");
            setBackground(Ui.shape(host,CANVAS,10,LINE));
        }
        @Override protected void onDraw(Canvas c){
            if(frame==null)return;
            float k=Math.min((getWidth()-host.dp(8))/(float)frame.width,(getHeight()-host.dp(8))/(float)frame.height);
            if(k<=0)return;
            float w=k*frame.width,h=k*frame.height,l=(getWidth()-w)/2,t=(getHeight()-h)/2;
            rect.set(l,t,l+w,t+h);c.save();c.clipRect(rect);
            if(!frame.crop||source.hasAlpha()){
                int tile=host.dp(9);
                for(int j=0;j*tile<h;j++)for(int i=0;i*tile<w;i++){
                    pen.setColor((i+j)%2==0?0xff48504f:0xff323938);
                    c.drawRect(l+i*tile,t+j*tile,l+(i+1)*tile,t+(j+1)*tile,pen);
                }
            }
            c.save();c.translate(l,t);c.scale(k,k);c.drawBitmap(source,matrix,Editor.QUALITY);c.restore();
            if(grid.isChecked()){
                for(int pass=0;pass<2;pass++){
                    pen.setStrokeWidth(Math.max(1,host.dp(pass==0?1.2f:.5f)));
                    for(int i=1;i<6;i++){
                        pen.setColor(pass==0?0x77000000:i==3?MINT:0xaaffffff);
                        c.drawLine(l+i*w/6,t,l+i*w/6,t+h,pen);c.drawLine(l,t+i*h/6,l+w,t+i*h/6,pen);
                    }
                }
            }
            if(drawing){
                for(int pass=0;pass<2;pass++){
                    pen.setColor(pass==0?CANVAS:MINT);pen.setStrokeWidth(host.dp(pass==0?4:2));
                    c.drawLine(x0,y0,x1,y1,pen);int r=host.dp(pass==0?5:4);
                    c.drawCircle(x0,y0,r,pen);c.drawCircle(x1,y1,r,pen);
                }
            }
            c.restore();
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            int action=e.getActionMasked();float x=e.getX(),y=e.getY();
            if(action==MotionEvent.ACTION_DOWN){
                if(!rect.contains(x,y))return false;
                getParent().requestDisallowInterceptTouchEvent(true);drawing=true;x0=x1=x;y0=y1=y;
            }else if(drawing){
                if(action==MotionEvent.ACTION_CANCEL||e.getPointerCount()!=1)drawing=false;
                else{
                    x1=Math.max(rect.left,Math.min(rect.right,x));y1=Math.max(rect.top,Math.min(rect.bottom,y));
                    if(action==MotionEvent.ACTION_UP){
                        drawing=false;
                        if(Math.hypot(x1-x0,y1-y0)>=host.dp(18))angle.setProgress(LevelFrame.leveled(angle.getProgress(),x1-x0,y1-y0));
                        else host.toast("请沿地平线画长一点");
                        performClick();
                    }
                }
                if(!drawing)getParent().requestDisallowInterceptTouchEvent(false);
            }
            invalidate();return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
    }
}
