package studio.luma.photo;

import android.graphics.*;
import android.content.res.ColorStateList;
import android.view.*;
import android.widget.*;

final class CompareDialog {
    static void show(Main host){
        Bitmap before=host.ed.original,after=host.ed.image();if(before==null)return;
        LinearLayout body=host.line(true);host.pad(body,16,4,16,8);
        body.addView(host.label("左侧：原图    右侧：编辑后",14,Ui.TEXT));
        if(before.getWidth()!=after.getWidth()||before.getHeight()!=after.getHeight())
            body.addView(host.label("两张图尺寸不同，分别等比居中显示。",12,Ui.DIM));
        host.gap(body,8);
        SeekBar slider=new SeekBar(host);slider.setMax(100);slider.setProgress(50);
        slider.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);slider.setContentDescription("分割线位置，向右显示更多原图");
        slider.setProgressTintList(ColorStateList.valueOf(Ui.MINT));slider.setThumbTintList(ColorStateList.valueOf(Ui.MINT));
        View split=new View(host){
            final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            final RectF dst=new RectF();
            void photo(Canvas c,Bitmap b,int l,int r){
                float k=Math.min(getWidth()/(float)b.getWidth(),getHeight()/(float)b.getHeight());
                float x=(getWidth()-b.getWidth()*k)/2,y=(getHeight()-b.getHeight()*k)/2;
                dst.set(x,y,getWidth()-x,getHeight()-y);c.save();c.clipRect(l,0,r,getHeight());c.drawBitmap(b,null,dst,Editor.QUALITY);c.restore();
            }
            @Override protected void onDraw(Canvas c){
                int w=getWidth(),h=getHeight(),x=Math.round(w*slider.getProgress()/100f),tile=host.dp(10);
                for(int j=0;j<h;j+=tile)for(int i=0;i<w;i+=tile){p.setColor(((j/tile+i/tile)&1)==0?0xff30383a:0xff242c2d);c.drawRect(i,j,i+tile,j+tile,p);}
                photo(c,before,0,x);photo(c,after,x,w);
                p.setColor(Ui.MINT);if(x>0&&x<w){float a=host.dp(1);c.drawRect(x-a,0,x+a,h,p);c.drawCircle(x,h/2f,host.dp(6),p);}
            }
            @Override public boolean onTouchEvent(MotionEvent e){
                switch(e.getActionMasked()){
                    case MotionEvent.ACTION_DOWN -> getParent().requestDisallowInterceptTouchEvent(true);
                    case MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> getParent().requestDisallowInterceptTouchEvent(false);
                    case MotionEvent.ACTION_MOVE -> { }
                    default -> {return true;}
                }
                if(e.getActionMasked()!=MotionEvent.ACTION_CANCEL)slider.setProgress(Math.round(100f*e.getX()/Math.max(1,getWidth())));
                if(e.getActionMasked()==MotionEvent.ACTION_UP)performClick();return true;
            }
            @Override public boolean performClick(){super.performClick();return true;}
        };
        split.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int height=host.getResources().getConfiguration().screenHeightDp;
        body.addView(split,new LinearLayout.LayoutParams(-1,host.dp(Math.max(110,Math.min(420,height/2)))));
        body.addView(slider,new LinearLayout.LayoutParams(-1,host.dp(Ui.TOUCH)));
        host.state(slider,"原图 50%");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int v,boolean user){host.state(b,"原图 "+v+"%");split.invalidate();}
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        host.show(host.dialog().setTitle("修图前后对比").setView(host.verticalScroll(body)).setNegativeButton("关闭",null).create());
    }
}
