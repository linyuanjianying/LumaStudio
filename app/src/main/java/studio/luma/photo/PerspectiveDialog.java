package studio.luma.photo;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import static studio.luma.photo.Ui.*;

/** Four draggable handles, with direct tap placement and keyboard-accessible fine controls. */
final class PerspectiveDialog {
    private static final String[] NAMES={"左上","右上","右下","左下"};
    private final Main host;
    private final int version;
    private final Bitmap src;
    private final boolean layered;
    private final float[] points=QuadFrame.FULL.clone();
    private int corner;
    private final TextView[] tabs=new TextView[4];
    private final SeekBar[] coordinates=new SeekBar[2];
    private final TextView message,position;
    private final CheckBox preview;
    private final Spinner ratio;
    private final Pad pad;
    private AlertDialog dialog;
    private Perspective result;
    private boolean updating;

    PerspectiveDialog(Main host){
        this.host=host;version=host.ed.version;
        Editor.Frame f=host.ed.current;src=f.image();layered=f.stack()!=null;
        message=host.label("",13,TEXT);message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        position=host.label("",13,DIM);pad=new Pad();
        preview=new CheckBox(host);preview.setText("矫正预览");preview.setTextColor(TEXT);preview.setTextSize(14);
        ratio=new Spinner(host);ratio.setContentDescription("输出比例");
        ArrayAdapter<String> choices=new ArrayAdapter<>(host,android.R.layout.simple_spinner_item,
            new String[]{"自动比例","A4 竖版","A4 横版","正方形"});
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);ratio.setAdapter(choices);
    }
    String mode(){return QuadFrame.RATIOS[Math.max(0,ratio.getSelectedItemPosition())];}
    void show(){
        if(src.getWidth()<2||src.getHeight()<2){host.toast("图片太小，无法矫正透视");return;}
        LinearLayout body=host.line(true);host.pad(body,14,4,14,8);
        body.addView(host.label("拖动四角对齐边缘，或先选一个角再点照片。",13,DIM));
        host.gap(body,6);body.addView(pad,new LinearLayout.LayoutParams(-1,host.dp(244)));
        host.gap(body,6);body.addView(message);
        LinearLayout row=host.line(false);body.addView(row);
        row.addView(ratio,new LinearLayout.LayoutParams(0,host.dp(TOUCH),1));
        row.addView(preview,new LinearLayout.LayoutParams(-2,host.dp(TOUCH)));
        LinearLayout corners=host.line(false);body.addView(corners);
        for(int i=0;i<4;i++){
            int k=i;TextView b=tabs[i]=host.action(NAMES[i],false,()->{corner=k;update();});
            host.pad(b,2,4,2,4);host.append(corners,b,i==0?0:5,1);
        }
        host.gap(body,6);body.addView(position);
        for(int i=0;i<2;i++){
            int axis=i;LinearLayout line=host.line(false);body.addView(line);
            line.addView(host.label(i==0?"横向":"纵向",13,DIM));
            SeekBar bar=coordinates[i]=new SeekBar(host);bar.setMax(1000);bar.setKeyProgressIncrement(1);
            bar.setProgressTintList(ColorStateList.valueOf(MINT));bar.setThumbTintList(ColorStateList.valueOf(MINT));
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar b,int p,boolean user){
                    if(!updating&&user){points[2*corner+axis]=p/1000f;update();}
                }
                public void onStartTrackingTouch(SeekBar b){} public void onStopTrackingTouch(SeekBar b){}
            });
            line.addView(bar,new LinearLayout.LayoutParams(0,host.dp(TOUCH),1));
        }
        body.addView(host.label("只保留框内画面。"+(layered?"应用会合并图片图层，可撤销。":"自动比例按对边长度估算。"),13,DIM));
        dialog=host.dialog().setTitle("四角透视矫正").setView(host.verticalScroll(body))
            .setNegativeButton("取消",null).setNeutralButton("重置",null)
            .setPositiveButton("应用",(d,i)->{
                if(result!=null&&!result.frame.unchanged)host.applyGeometry(version,"perspective",Perspective.args(points,mode()));
            }).create();
        host.show(dialog).getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
            System.arraycopy(QuadFrame.FULL,0,points,0,8);corner=0;preview.setChecked(false);ratio.setSelection(0);update();
        });
        preview.setOnCheckedChangeListener((v,on)->{
            pad.setLayerType(on?View.LAYER_TYPE_SOFTWARE:View.LAYER_TYPE_NONE,null);
            for(TextView tab:tabs)host.enabled(tab,!on);
            for(SeekBar bar:coordinates)host.enabled(bar,!on);
            pad.setContentDescription(on?"矫正效果，关闭矫正预览可继续调整":"透视选区，拖动四角对齐边缘");
            pad.invalidate();
        });
        ratio.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> parent,View v,int i,long id){update();}
            public void onNothingSelected(AdapterView<?> parent){}
        });
        update();
    }
    private void update(){
        updating=true;
        for(int i=0;i<4;i++)if(tabs[i].isSelected()!=(i==corner))host.setSelectedStyle(tabs[i],i==corner);
        String[] value=new String[2];
        for(int i=0;i<2;i++){
            SeekBar bar=coordinates[i];float p=points[corner*2+i];bar.setProgress(Math.round(p*1000));
            value[i]=String.format(Locale.ROOT,"%.1f%%",p*100);
            bar.setContentDescription(NAMES[corner]+(i==0?"角横向位置":"角纵向位置"));host.state(bar,value[i]);
        }
        position.setText(NAMES[corner]+"角   横向 "+value[0]+"   纵向 "+value[1]);
        try{
            result=new Perspective(src.getWidth(),src.getHeight(),points,mode());
            message.setText("输出  "+result.frame.width+" × "+result.frame.height);message.setTextColor(TEXT);
        }catch(IllegalArgumentException e){
            result=null;preview.setChecked(false);message.setText(e.getMessage());message.setTextColor(0xffffada4);
        }
        host.enabled(preview,result!=null);host.enabled(dialog.getButton(AlertDialog.BUTTON_POSITIVE),result!=null&&!result.frame.unchanged);
        updating=false;pad.invalidate();
    }
    private final class Pad extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF rect=new RectF();final Path path=new Path();
        private boolean active,drag,moved;
        private float downX,downY,offsetX,offsetY,oldX,oldY;
        Pad(){super(host);setBackground(Ui.shape(host,CANVAS,10,LINE));setContentDescription("透视选区，拖动四角对齐边缘");}
        float x(int i){return rect.left+points[i*2]*rect.width();}
        float y(int i){return rect.top+points[i*2+1]*rect.height();}
        @Override protected void onDraw(Canvas c){
            boolean show=preview.isChecked()&&result!=null;
            int w=show?result.frame.width:src.getWidth(),h=show?result.frame.height:src.getHeight();
            int margin=host.dp(show?5:17);float k=Math.min((getWidth()-margin*2f)/w,(getHeight()-margin*2f)/h);
            if(k<=0)return;
            rect.set((getWidth()-w*k)/2,(getHeight()-h*k)/2,(getWidth()+w*k)/2,(getHeight()+h*k)/2);
            if(show){
                c.save();c.clipRect(rect);c.translate(rect.left,rect.top);c.scale(k,k);Editor.drawWarp(c,src,result.transform);c.restore();return;
            }
            c.drawBitmap(src,null,rect,Editor.QUALITY);
            path.rewind();path.moveTo(x(0),y(0));for(int i=1;i<4;i++)path.lineTo(x(i),y(i));path.close();
            c.save();c.clipRect(rect);c.clipOutPath(path);c.drawColor(0x88000000);c.restore();
            int accent=result==null?0xffffada4:MINT;
            paint.setStyle(Paint.Style.STROKE);paint.setColor(0xaa000000);paint.setStrokeWidth(host.dp(3));c.drawPath(path,paint);
            paint.setColor(accent);paint.setStrokeWidth(host.dp(1.5f));c.drawPath(path,paint);
            paint.setStyle(Paint.Style.FILL);
            for(int i=0;i<4;i++){
                int j=(i+corner+1)%4;float r=host.dp(j==corner?10:7);
                paint.setColor(CANVAS);c.drawCircle(x(j),y(j),r+host.dp(1),paint);
                paint.setColor(j==corner?accent:Color.WHITE);c.drawCircle(x(j),y(j),r,paint);
                paint.setColor(CANVAS);c.drawCircle(x(j),y(j),host.dp(2),paint);
            }
        }
        void move(float x,float y){
            points[2*corner]=Math.min(1,Math.max(0,(x-rect.left)/rect.width()));
            points[2*corner+1]=Math.min(1,Math.max(0,(y-rect.top)/rect.height()));update();
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            if(preview.isChecked()||rect.isEmpty())return false;
            int action=e.getActionMasked();float x=e.getX(),y=e.getY();
            if(action==MotionEvent.ACTION_DOWN){
                int handle=-1;double distance=host.dp(24);
                for(int i=0;i<4;i++){
                    int j=(corner+i)%4;double d=Math.hypot(x-x(j),y-y(j));if(d<distance){distance=d;handle=j;}
                }
                drag=handle>=0;if(!drag&&!rect.contains(x,y))return false;
                active=true;moved=false;downX=x;downY=y;
                if(drag){
                    getParent().requestDisallowInterceptTouchEvent(true);corner=handle;
                    oldX=points[2*corner];oldY=points[2*corner+1];offsetX=x(corner)-x;offsetY=y(corner)-y;update();
                }
            }else if(active){
                if(action==MotionEvent.ACTION_CANCEL||e.getPointerCount()!=1){
                    if(drag){points[2*corner]=oldX;points[2*corner+1]=oldY;update();}active=false;
                }else{
                    moved|=Math.hypot(x-downX,y-downY)>host.dp(3);
                    if(drag&&moved)move(x+offsetX,y+offsetY);
                    if(action==MotionEvent.ACTION_UP){if(!drag&&!moved)move(x,y);active=false;performClick();}
                }
                if(!active)getParent().requestDisallowInterceptTouchEvent(false);
            }
            return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
    }
}
