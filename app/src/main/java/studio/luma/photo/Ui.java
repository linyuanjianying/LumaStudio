package studio.luma.photo;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.View;

/** Studio palette and small, density-independent toolbar glyphs. */
final class Ui {
    static final int BG=0xff121617, PANEL=0xff1b2122, TILE=0xff283131,
        MINT=0xff9bf5ce, TEXT=0xfff1f7f4, DIM=0xffaebdb9, CANVAS=0xff0a0d0e,
        LINE=0xff35423f, SELECTED=0xff253f37, INPUT_EDGE=0xff687b76,
        INFRA=0xff13191a, OVERLAY=0xcf111716;
    static final int TOUCH=48;
    static GradientDrawable shape(Context c,int color,int radius,int stroke){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(c,radius));
        if(stroke!=0)d.setStroke(dp(c,1),stroke);return d;
    }
    static int dp(Context c,float value){return Math.round(value*c.getResources().getDisplayMetrics().density);}
    static Drawable button(Context c,int color,int stroke,boolean light){
        StateListDrawable states=new StateListDrawable();
        GradientDrawable focused=shape(c,color,12,0);focused.setStroke(dp(c,2),light?BG:MINT);
        states.addState(new int[]{android.R.attr.state_focused},focused);
        states.addState(new int[0],shape(c,color,12,stroke));
        return new RippleDrawable(ColorStateList.valueOf(light?0x290a0d0e:0x33eafff6),states,shape(c,-1,12,0));
    }
    static Drawable glyph(Context c,String key,int color,int size){return new Glyph(key,color,dp(c,size));}
    private static final class Glyph extends Drawable {
        final String key;final int size;final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Glyph(String k,int color,int s){key=k;size=s;p.setColor(color);p.setStrokeWidth(1.7f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);p.setStyle(Paint.Style.STROKE);}
        @Override public int getIntrinsicWidth(){return size;}
        @Override public int getIntrinsicHeight(){return size;}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        @Override public void setColorFilter(ColorFilter cf){p.setColorFilter(cf);}
        @Override public void setAlpha(int a){p.setAlpha(a);}
        void path(Canvas c,float...v){Path a=new Path();a.moveTo(v[0],v[1]);for(int i=2;i<v.length;i+=2)a.lineTo(v[i],v[i+1]);c.drawPath(a,p);}
        @Override public void draw(Canvas c){Rect r=getBounds();c.save();c.translate(r.left,r.top);c.scale(r.width()/24f,r.height()/24f);
            switch(key){
                case "adjust" -> {path(c,3,6,10,6);path(c,14,6,21,6);path(c,3,12,6,12);path(c,10,12,21,12);path(c,3,18,14,18);path(c,18,18,21,18);c.drawCircle(12,6,2,p);c.drawCircle(8,12,2,p);c.drawCircle(16,18,2,p);}
                case "filter" -> {c.drawCircle(12,8.2f,5,p);c.drawCircle(8,15,5,p);c.drawCircle(16,15,5,p);}
                case "crop" -> {path(c,7,3,7,17,21,17);path(c,3,7,17,7,17,21);}
                case "cutout" -> {path(c,10,3,12.4f,9.4f,19,12,12.4f,14.6f,10,21,7.6f,14.6f,1,12,7.6f,9.4f,10,3);path(c,19,3,19,9);path(c,16,6,22,6);}
                case "brush" -> {path(c,11,14,18,4,21,3,21,6,14,16,11,14);Path a=new Path();a.moveTo(11,14);a.cubicTo(5,12,7,19,3,21);a.cubicTo(8,22,14,21,14,16);c.drawPath(a,p);}
                case "add" -> {c.drawRoundRect(4,4,20,20,3,3,p);path(c,7.5f,12,16.5f,12);path(c,12,7.5f,12,16.5f);}
                case "import" -> {c.drawRoundRect(3,4,21,20,3,3,p);c.drawCircle(8,9,1,p);path(c,3,17,8,13,11,16,15,11.5f,21,17);}
                case "export" -> {path(c,5,15,5,20,19,20,19,15);path(c,12,15,12,4);path(c,8,8,12,4,16,8);}
                case "compare" -> {c.drawRoundRect(3,5,21,19,2,2,p);path(c,12,3,12,21);path(c,15,15,18,12);path(c,15,11,16,10);}
                case "redo", "undo" -> {if(key.equals("redo")){c.translate(24,0);c.scale(-1,1);}path(c,8,4,3,9,8,14);Path a=new Path();a.moveTo(3,9);a.lineTo(14,9);a.cubicTo(22,9,22,20,14,20);a.lineTo(11,20);c.drawPath(a,p);}
                case "settings" -> {path(c,9,10,12,7,15,10);path(c,9,14,12,17,15,14);c.drawRoundRect(3,3,21,21,4,4,p);}
                case "fit" -> {path(c,3,9,3,3,9,3);path(c,15,3,21,3,21,9);path(c,21,15,21,21,15,21);path(c,9,21,3,21,3,15);}
                case "expand" -> path(c,9,5,16,12,9,19);
            }
            c.restore();
        }
    }
    private Ui(){}
}
