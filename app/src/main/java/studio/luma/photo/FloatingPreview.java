package studio.luma.photo;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.*;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.*;
import android.view.WindowManager.LayoutParams;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Main-thread only. The editor owns the bitmaps; this window only borrows them. */
final class FloatingPreview {
    private static final int BG=0xff111516, PANEL=0xff1b2223, TILE=0xff283333,
            MINT=0xffa2f0cf, TEXT=0xfff5faf7, MUTED=0xffaebeb9, EDGE=0xff455753;
    private static final int TARGET=48, MARGIN=8;
    private static final float DETAIL=2.5f;
    // Start on the upper right, then cycle away from whichever corner is closest.
    private static final int[][] CORNERS={{1,0},{1,1},{0,1},{0,0}};
    private static final String[] CORNER_NAMES={"右上角","右下角","左下角","左上角"};
    private final Context app;
    private final Activity host;
    private Context ui;
    private WindowManager wm;
    private LayoutParams params;
    private LinearLayout card, actions, header;
    private Button bubble;
    private boolean folded, working;
    private void toggle(){
        if(!attached)return;
        folded=!folded;
        if(host==null)app.getSharedPreferences("preview",0).edit().putBoolean("folded",folded).apply();
        display(compact,working);
    }
    private TextView title, eyebrow;
    private Button compare, export, zoomButton, pick;
    Runnable onPick;
    private IconButton move;
    private ProgressBar spinner;
    private View dot;
    private Photo photo;
    private Runnable saveAction;
    private boolean attached, screenListening, displayListening, compact, hasExport;
    private int rangeX, rangeY;
    private float positionX=.88f, positionY=.18f;
    Runnable onDismiss;

    private final BroadcastReceiver screenOff=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){hide();}
    };
    private final DisplayManager.DisplayListener displays=new DisplayManager.DisplayListener(){
        @Override public void onDisplayAdded(int id){}
        @Override public void onDisplayRemoved(int id){}
        @Override public void onDisplayChanged(int id){
            if(card!=null && card.getDisplay()!=null && card.getDisplay().getDisplayId()==id)
                refitLater(card);
        }
    };

    FloatingPreview(Activity activity){this(activity,activity);}
    FloatingPreview(Context context){this(context,null);}
    private FloatingPreview(Context context,Activity activity){
        app=context.getApplicationContext();
        host=activity;
        folded=activity==null && app.getSharedPreferences("preview",0).getBoolean("folded",true);
        if(folded)positionX=1;
    }

    boolean visible(){return attached;}
    void waiting(String message){showStatus(message,"等待指令",false);}
    void progress(String message){showStatus(message,"正在处理…",true);}

    private void showStatus(String message,String fallback,boolean busy){
        if(!prepare())return;
        // Existing callers may include the brand; it already has a dedicated line.
        String status=message==null?"":message.replaceFirst("^映简\\s*[·・]\\s*","").trim();
        setText(title,TextUtils.isEmpty(status)?fallback:status);
        display(true,busy);
    }

    void idle(){
        if(card==null || !compact)return;
        if(!valid(photo.image))hide();
        else display(false,false);
    }

    boolean show(Bitmap image,Bitmap original,boolean saved,Runnable save){
        if(!valid(image)||!prepare())return false;
        photo.image=image;
        photo.original=valid(original)?original:null;
        photo.before=false;
        saveAction=save;
        hasExport=saved||save!=null;
        saveState(saved?"已保存":"保存到相册",!saved && save!=null);
        photo.reset();
        return display(false,false);
    }

    void saved(boolean success){
        if(export==null || !valid(photo.image))return;
        saveState(success?"已保存":"重试保存",!success && saveAction!=null);
    }

    private static boolean valid(Bitmap bitmap){return bitmap!=null && !bitmap.isRecycled();}

    private void saveState(String label,boolean enabled){
        setText(export,label);
        export.setEnabled(enabled);
        export.setTextColor(enabled?BG:MUTED);
        export.setBackground(controlBackground(enabled?MINT:TILE,12,enabled));
    }

    void hide(){
        if(screenListening){
            try{app.unregisterReceiver(screenOff);}catch(RuntimeException ignored){}
            screenListening=false;
        }
        if(displayListening){
            try{app.getSystemService(DisplayManager.class).unregisterDisplayListener(displays);}
            catch(RuntimeException ignored){}
            displayListening=false;
        }
        if(card!=null){
            card.setVisibility(View.GONE);
            if(photo!=null)photo.image=photo.original=null;
            if(attached)try{wm.removeViewImmediate(card);}catch(RuntimeException ignored){}
        }
        attached=false;
        card=actions=header=null;bubble=null;
        photo=null;
        title=eyebrow=null;
        compare=export=zoomButton=pick=null;
        move=null;
        spinner=null;
        dot=null;
        saveAction=null;
        params=null;
    }

    private boolean allowed(){
        return (host!=null ? !host.isFinishing()&&!host.isDestroyed() : Settings.canDrawOverlays(app))
                && app.getSystemService(PowerManager.class).isInteractive()
                && !app.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private boolean prepare(){
        try{
            if(!allowed()){hide();return false;}
            if(card!=null)return true;
            DisplayManager manager=app.getSystemService(DisplayManager.class);
            if(host!=null){ui=host;wm=host.getWindowManager();}
            else if(ui==null){
                Display physical=manager.getDisplay(Display.DEFAULT_DISPLAY);
                Context display=app.createDisplayContext(physical);
                ui=Build.VERSION.SDK_INT>=30?display.createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY,null):display;
                wm=ui.getSystemService(WindowManager.class);
            }
            IntentFilter filter=new IntentFilter(Intent.ACTION_SCREEN_OFF);
            if(Build.VERSION.SDK_INT>=33)app.registerReceiver(screenOff,filter,Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(screenOff,filter);
            screenListening=true;
            manager.registerDisplayListener(displays,null);
            displayListening=true;
            params=new LayoutParams(1,1,LayoutParams.TYPE_APPLICATION_OVERLAY,
                    LayoutParams.FLAG_NOT_FOCUSABLE | LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | LayoutParams.FLAG_HARDWARE_ACCELERATED,PixelFormat.TRANSLUCENT);
            // Neither the cross-app window nor the in-app demo takes keyboard focus.
            if(host!=null){
                params.type=LayoutParams.TYPE_APPLICATION_PANEL;
                params.token=host.getWindow().getDecorView().getWindowToken();
            }
            params.gravity=Gravity.TOP|Gravity.LEFT;
            params.setTitle("映简 · 悬浮预览");
            if(Build.VERSION.SDK_INT>=30){
                params.setFitInsetsTypes(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                params.setFitInsetsIgnoringVisibility(true);
            }
            makeCard();
            return true;
        }catch(RuntimeException e){hide();return false;}
    }

    private boolean display(boolean small,boolean busy){
        compact=small;working=busy;
        int pad=folded?0:dp(8);
        card.setPadding(pad,pad,pad,pad);
        header.setVisibility(folded?View.GONE:View.VISIBLE);
        bubble.setVisibility(folded?View.VISIBLE:View.GONE);
        setText(bubble,busy?"···":small?"映":"查看");
        if(folded)bubble.setContentDescription("展开映简 · "+(small?title.getText():"查看效果"));
        pick.setVisibility(onPick==null||busy?View.GONE:View.VISIBLE);
        boolean spin=busy && ValueAnimator.areAnimatorsEnabled();
        spinner.setVisibility(spin?View.VISIBLE:View.GONE);
        dot.setVisibility(spin?View.GONE:View.VISIBLE);
        dot.setBackground(rounded(small&&!busy?MUTED:MINT,8));
        setText(eyebrow,small?"映简":"映简 · 照片预览");
        photo.setVisibility(folded||small?View.GONE:View.VISIBLE);
        actions.setVisibility(folded||small?View.GONE:View.VISIBLE);
        if(!small)updatePhotoState();
        return fit();
    }

    private void updatePhotoState(){
        if(photo.before && !valid(photo.original))photo.before=false;
        setText(title,photo.before?"原图":"效果预览");
        compare.setVisibility(valid(photo.original)?View.VISIBLE:View.GONE);
        setText(compare,photo.before?"看效果":"看原图");
        export.setVisibility(hasExport?(photo.before?View.INVISIBLE:View.VISIBLE):View.GONE);
        photo.setContentDescription(photo.before?"原图预览":"处理后的图片预览");
        photo.clampPan();
        photo.invalidate();
    }

    private void refitLater(View view){view.post(()->{if(view==card && attached)fit();});}

    private boolean fit(){
        try{
            if(!allowed()){hide();return false;}
            int width,height;
            if(Build.VERSION.SDK_INT>=30){
                WindowMetrics m=wm.getCurrentWindowMetrics();
                Insets i=m.getWindowInsets().getInsetsIgnoringVisibility(
                        WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                width=m.getBounds().width()-i.left-i.right;
                height=m.getBounds().height()-i.top-i.bottom;
            }else{
                Point p=new Point();
                wm.getDefaultDisplay().getSize(p);
                width=p.x;height=p.y;
            }
            int margin=dp(MARGIN);
            width-=2*margin;height-=2*margin;
            int minHeight=dp(folded?TARGET:compact?64:136);
            if(width<dp(folded?TARGET:compact?180:172) || height<minHeight){hide();return false;}
            float fontScale=ui.getResources().getConfiguration().fontScale;
            eyebrow.setVisibility(fontScale>1.35f?View.GONE:View.VISIBLE);
            int w=folded?dp(TARGET):Math.min(width,dp(compact?(fontScale>1.15f?328:296):352));
            move.setVisibility(w<dp(onPick!=null?336:276)?View.GONE:View.VISIBLE);
            int h=folded?dp(TARGET):compact?dp(64):Math.min(height,Math.min(dp(474),Math.max(dp(244),Math.round(height*.67f))));
            rangeX=width-w;rangeY=height-h;
            int x=margin+Math.round(rangeX*positionX),y=margin+Math.round(rangeY*positionY);
            boolean changed=params.width!=w || params.height!=h || params.x!=x || params.y!=y;
            params.width=w;params.height=h;params.x=x;params.y=y;
            updateMoveLabel();
            if(!attached){wm.addView(card,params);attached=true;}
            else if(changed)wm.updateViewLayout(card,params);
            return true;
        }catch(RuntimeException e){hide();return false;}
    }

    private int nextCorner(){
        int closest=positionX>=.5f?(positionY>=.5f?1:0):(positionY>=.5f?2:3);
        for(int n=1;n<CORNERS.length;n++){
            int i=(closest+n)%CORNERS.length;
            int x=Math.round(rangeX*(CORNERS[i][0]-positionX));
            int y=Math.round(rangeY*(CORNERS[i][1]-positionY));
            if(x!=0 || y!=0)return i;
        }
        return -1;
    }

    private void updateMoveLabel(){
        int i=nextCorner();
        String label=i<0?"移动悬浮窗":"将悬浮窗移至"+CORNER_NAMES[i];
        if(!TextUtils.equals(move.getContentDescription(),label)){
            move.setContentDescription(label);
            move.setTooltipText(label);
        }
        move.setEnabled(i>=0);
    }

    private void moveToNextCorner(){
        int i=nextCorner();
        if(i<0)return;
        if(rangeX>0)positionX=CORNERS[i][0];
        if(rangeY>0)positionY=CORNERS[i][1];
        fit();
    }

    private final View.OnTouchListener drag=new View.OnTouchListener(){
        private float downX,downY;
        private int startX,startY,pointer;
        private boolean dragging;
        @Override public boolean onTouch(View v,MotionEvent e){
            if(!attached)return false;
            switch(e.getActionMasked()){
                case MotionEvent.ACTION_DOWN:
                    pointer=e.getPointerId(0);
                    downX=e.getRawX();downY=e.getRawY();
                    startX=params.x;startY=params.y;dragging=false;
                    break;
                case MotionEvent.ACTION_POINTER_UP:
                    if(e.getPointerId(e.getActionIndex())==pointer)pointer=-1;
                    break;
                case MotionEvent.ACTION_MOVE:
                    int i=e.findPointerIndex(pointer);
                    if(i<0)break;
                    float dx=e.getRawX(i)-downX,dy=e.getRawY(i)-downY;
                    if(!dragging && Math.hypot(dx,dy)<ViewConfiguration.get(ui).getScaledTouchSlop())break;
                    dragging=true;
                    int margin=dp(MARGIN);
                    int x=Math.max(0,Math.min(rangeX,startX+Math.round(dx)-margin));
                    int y=Math.max(0,Math.min(rangeY,startY+Math.round(dy)-margin));
                    if(x+margin==params.x && y+margin==params.y)break;
                    if(rangeX>0)positionX=x/(float)rangeX;
                    if(rangeY>0)positionY=y/(float)rangeY;
                    params.x=margin+x;params.y=margin+y;
                    try{wm.updateViewLayout(card,params);}catch(RuntimeException ignored){hide();}
                    break;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_UP:
                    if(dragging)updateMoveLabel();
                    else if(pointer>=0 && e.getActionMasked()==MotionEvent.ACTION_UP && Math.hypot(e.getRawX()-downX,e.getRawY()-downY)<ViewConfiguration.get(ui).getScaledTouchSlop())v.performClick();
                    break;
                default: break;
            }
            return true;
        }
    };

    private int dp(int n){return Math.round(n*ui.getResources().getDisplayMetrics().density);}

    private GradientDrawable rounded(int color,int radius){
        GradientDrawable d=new GradientDrawable();
        d.setColor(color);d.setCornerRadius(dp(radius));
        return d;
    }

    private RippleDrawable controlBackground(int color,int radius,boolean accent){
        return new RippleDrawable(ColorStateList.valueOf(accent?0x30000000:0x28ffffff),rounded(color,radius),null);
    }

    private static void setText(TextView view,String text){
        if(!TextUtils.equals(view.getText(),text))view.setText(text);
    }

    private TextView label(int sp,int color,int weight){
        TextView t=new TextView(ui);
        t.setTextSize(sp);t.setTextColor(color);
        t.setTypeface(Typeface.create(Typeface.DEFAULT,weight,false));
        t.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        t.setMaxLines(1);t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        return t;
    }

    private Button action(String text,View.OnClickListener listener){
        Button button=new Button(ui);
        button.setAllCaps(false);
        button.setLetterSpacing(0);
        button.setText(text);
        button.setTextColor(TEXT);
        button.setTextSize(14);
        button.setTypeface(Typeface.create(Typeface.DEFAULT,600,false));
        button.setMaxLines(2);
        button.setGravity(Gravity.CENTER);
        button.setAutoSizeTextTypeUniformWithConfiguration(12,14,1,TypedValue.COMPLEX_UNIT_SP);
        button.setPadding(dp(3),0,dp(3),0);
        button.setMinimumWidth(dp(TARGET));button.setMinimumHeight(dp(TARGET));
        button.setStateListAnimator(null);
        button.setBackground(controlBackground(TILE,12,false));
        button.setOnClickListener(listener);
        return button;
    }

    private void makeCard(){
        card=new LinearLayout(ui){
            @Override protected void onConfigurationChanged(Configuration config){
                super.onConfigurationChanged(config);refitLater(this);
            }
        };
        card.setOnApplyWindowInsetsListener((v,insets)->{refitLater(v);return insets;});
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg=rounded(PANEL,22);bg.setStroke(dp(1),EDGE);
        card.setBackground(bg);
        card.setPadding(dp(8),dp(8),dp(8),dp(8));
        bubble=action("映",v->toggle());
        bubble.setTextColor(BG);bubble.setBackground(controlBackground(MINT,24,true));
        bubble.setOnTouchListener(drag);
        card.addView(bubble,-1,dp(TARGET));
        header=new LinearLayout(ui);
        header.setOnClickListener(v->toggle());
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOnTouchListener(drag);
        card.addView(header,-1,dp(TARGET));

        FrameLayout indicator=new FrameLayout(ui);
        indicator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        spinner=new ProgressBar(ui,null,android.R.attr.progressBarStyleSmall);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(MINT));
        indicator.addView(spinner,new FrameLayout.LayoutParams(dp(16),dp(16),Gravity.CENTER));
        dot=new View(ui);
        indicator.addView(dot,new FrameLayout.LayoutParams(dp(8),dp(8),Gravity.CENTER));
        header.addView(indicator,dp(22),dp(TARGET));

        LinearLayout headerText=new LinearLayout(ui);
        headerText.setOrientation(LinearLayout.VERTICAL);
        headerText.setGravity(Gravity.CENTER_VERTICAL);
        headerText.setPaddingRelative(dp(4),0,dp(4),0);
        header.addView(headerText,new LinearLayout.LayoutParams(0,-1,1));
        eyebrow=label(11,MUTED,500);
        headerText.addView(eyebrow,-1,-2);
        title=label(15,TEXT,650);
        title.setAccessibilityHeading(true);
        title.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        headerText.addView(title,-1,-2);

        pick=action("选图",v->{if(onPick!=null)onPick.run();});
        pick.setContentDescription("选图：从系统相册选择一张图片");
        pick.setTextColor(BG);pick.setBackground(controlBackground(MINT,12,true));
        LinearLayout.LayoutParams pickSpace=new LinearLayout.LayoutParams(dp(56),dp(TARGET));
        pickSpace.setMarginEnd(dp(4));header.addView(pick,pickSpace);
        move=new IconButton(false);
        move.setOnClickListener(v->moveToNextCorner());
        header.addView(move,dp(TARGET),dp(TARGET));
        Button fold=action("收起",v->toggle());
        fold.setContentDescription("收起为映简小按钮");
        header.addView(fold,dp(TARGET),dp(TARGET));
        IconButton close=new IconButton(true);
        close.setContentDescription("关闭悬浮预览");
        close.setTooltipText("关闭悬浮预览");
        close.setOnClickListener(v->{hide();if(onDismiss!=null)onDismiss.run();});
        LinearLayout.LayoutParams closeSpace=new LinearLayout.LayoutParams(dp(TARGET),dp(TARGET));
        closeSpace.setMarginStart(dp(4));
        header.addView(close,closeSpace);

        photo=new Photo(ui);
        GradientDrawable mat=rounded(BG,13);mat.setStroke(dp(1),TILE);
        photo.setBackground(mat);photo.setClipToOutline(true);
        photo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        LinearLayout.LayoutParams photoSpace=new LinearLayout.LayoutParams(-1,0,1);
        photoSpace.topMargin=dp(8);
        card.addView(photo,photoSpace);

        actions=new LinearLayout(ui);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        zoomButton=action("放大",v->photo.toggleZoom(photo.getWidth()/2f,photo.getHeight()/2f));
        updateZoomLabel(false);
        actions.addView(zoomButton,new LinearLayout.LayoutParams(dp(TARGET),dp(TARGET),1));
        compare=action("看原图",v->{
            if(!valid(photo.original))return;
            photo.before=!photo.before;
            updatePhotoState();
        });
        LinearLayout.LayoutParams compareSpace=new LinearLayout.LayoutParams(dp(TARGET),dp(TARGET),1);
        compareSpace.setMarginStart(dp(6));actions.addView(compare,compareSpace);
        export=action("保存到相册",v->{
            if(saveAction==null||photo.before)return;
            saveState("保存中…",false);
            try{saveAction.run();}catch(RuntimeException e){saved(false);}
        });
        export.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams saveSpace=new LinearLayout.LayoutParams(dp(TARGET),dp(TARGET),1.35f);
        saveSpace.setMarginStart(dp(6));actions.addView(export,saveSpace);
        LinearLayout.LayoutParams actionSpace=new LinearLayout.LayoutParams(-1,dp(TARGET));
        actionSpace.topMargin=dp(8);
        card.addView(actions,actionSpace);
    }

    private void updateZoomLabel(boolean enlarged){
        setText(zoomButton,enlarged?"适合窗口":"放大");
        String label=enlarged?"将预览缩小至适合窗口":"放大预览至 2.5 倍";
        if(!TextUtils.equals(zoomButton.getContentDescription(),label))zoomButton.setContentDescription(label);
    }

    private final class IconButton extends Button {
        private final boolean close;
        private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        IconButton(boolean close){
            super(ui);
            this.close=close;
            setPadding(0,0,0,0);
            setMinimumHeight(dp(TARGET));setMinimumWidth(dp(TARGET));
            setStateListAnimator(null);
            setBackground(controlBackground(TILE,12,false));
            ink.setStrokeCap(Paint.Cap.ROUND);
            ink.setStrokeWidth(dp(2));
        }
        @Override protected void onDraw(Canvas c){
            super.onDraw(c);
            ink.setColor(isEnabled()?(close?TEXT:MINT):MUTED);
            float x=getWidth()/2f,y=getHeight()/2f;
            if(close){
                float r=dp(5);
                c.drawLine(x-r,y-r,x+r,y+r,ink);c.drawLine(x-r,y+r,x+r,y-r,ink);
            }else{
                float r=dp(7),a=dp(3);
                c.drawLine(x-r,y,x+r,y,ink);c.drawLine(x,y-r,x,y+r,ink);
                for(int s=-1;s<=1;s+=2){
                    c.drawLine(x+s*r,y,x+s*(r-a),y-a,ink);
                    c.drawLine(x+s*r,y,x+s*(r-a),y+a,ink);
                    c.drawLine(x,y+s*r,x-a,y+s*(r-a),ink);
                    c.drawLine(x,y+s*r,x+a,y+s*(r-a),ink);
                }
            }
        }
    }

    private final class Photo extends View {
        Bitmap image,original;
        boolean before;
        private final RectF area=new RectF();
        private final Paint bitmap=new Paint(Paint.FILTER_BITMAP_FLAG),checker=new Paint();
        private final GestureDetector taps;
        private final ScaleGestureDetector scales;
        private final int slop;
        private float zoom=1,panX,panY,lastX,lastY,focusX,focusY;
        private int pointer=-1;
        private boolean panning,multiple;

        Photo(Context context){
            super(context);
            slop=ViewConfiguration.get(context).getScaledTouchSlop();
            int tile=dp(8);
            Bitmap pattern=Bitmap.createBitmap(tile*2,tile*2,Bitmap.Config.ARGB_8888);
            Canvas c=new Canvas(pattern);c.drawColor(0xff252e30);
            checker.setColor(0xff384446);
            c.drawRect(0,0,tile,tile,checker);c.drawRect(tile,tile,tile*2,tile*2,checker);
            checker.setShader(new BitmapShader(pattern,Shader.TileMode.REPEAT,Shader.TileMode.REPEAT));
            taps=new GestureDetector(context,new GestureDetector.SimpleOnGestureListener(){
                @Override public boolean onDown(MotionEvent e){return true;}
                @Override public boolean onDoubleTapEvent(MotionEvent e){
                    if(e.getActionMasked()==MotionEvent.ACTION_UP && !panning && !multiple)
                        toggleZoom(e.getX(),e.getY());
                    return true;
                }
            });
            taps.setIsLongpressEnabled(false);
            scales=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                @Override public boolean onScaleBegin(ScaleGestureDetector d){
                    focusX=d.getFocusX();focusY=d.getFocusY();return true;
                }
                @Override public boolean onScale(ScaleGestureDetector d){
                    float x=d.getFocusX(),y=d.getFocusY();
                    scale(d.getScaleFactor(),focusX,focusY,x,y);
                    focusX=x;focusY=y;
                    return true;
                }
            });
            scales.setQuickScaleEnabled(false);
        }

        void reset(){
            zoom=1;panX=panY=0;
            updateZoomLabel(false);invalidate();
        }

        void toggleZoom(float x,float y){
            if(zoom>1f)reset();else scale(DETAIL,x,y,x,y);
        }

        private void scale(float factor,float fromX,float fromY,float toX,float toY){
            float next=Math.max(1f,Math.min(8f,zoom*factor)),ratio=next/zoom;
            panX=(panX+getWidth()/2f-fromX)*ratio+toX-getWidth()/2f;
            panY=(panY+getHeight()/2f-fromY)*ratio+toY-getHeight()/2f;
            zoom=next;
            clampPan();updateZoomLabel(zoom>1f);invalidate();
        }

        private Bitmap current(){return before?original:image;}
        private float fitScale(Bitmap b,int w,int h){
            return Math.min(w/(float)b.getWidth(),h/(float)b.getHeight());
        }

        private void clampPan(){
            Bitmap b=current();
            if(!valid(b) || getWidth()==0 || getHeight()==0)return;
            float scale=zoom*fitScale(b,getWidth(),getHeight());
            float x=Math.max(0,(b.getWidth()*scale-getWidth())/2f);
            float y=Math.max(0,(b.getHeight()*scale-getHeight())/2f);
            panX=Math.max(-x,Math.min(x,panX));
            panY=Math.max(-y,Math.min(y,panY));
        }

        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
            super.onSizeChanged(w,h,oldW,oldH);
            Bitmap b=current();
            if(valid(b) && oldW>0 && oldH>0 && w>0 && h>0){
                float ratio=fitScale(b,w,h)/fitScale(b,oldW,oldH);
                panX*=ratio;panY*=ratio;
            }
            pointer=-1;
            clampPan();
        }

        @Override public boolean onTouchEvent(MotionEvent e){
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                multiple=panning=false;
                pointer=e.getPointerId(0);lastX=e.getX();lastY=e.getY();
            }else if(action==MotionEvent.ACTION_POINTER_DOWN && !multiple){
                multiple=true;
                MotionEvent cancel=MotionEvent.obtain(e);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                taps.onTouchEvent(cancel);cancel.recycle();
            }
            scales.onTouchEvent(e);
            if(action==MotionEvent.ACTION_MOVE && e.getPointerCount()==1 && !scales.isInProgress()){
                int i=e.findPointerIndex(pointer);
                if(i>=0){
                    float dx=e.getX(i)-lastX,dy=e.getY(i)-lastY;
                    if(panning || Math.hypot(dx,dy)>slop){
                        panning=true;
                        if(zoom>1f){panX+=dx;panY+=dy;clampPan();invalidate();}
                        lastX=e.getX(i);lastY=e.getY(i);
                    }
                }
            }else if(action==MotionEvent.ACTION_POINTER_UP){
                int i=e.getActionIndex()==0?1:0;
                pointer=e.getPointerId(i);lastX=e.getX(i);lastY=e.getY(i);
            }
            if(!multiple)taps.onTouchEvent(e);
            if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL)pointer=-1;
            return true;
        }

        @Override protected void onDraw(Canvas c){
            super.onDraw(c);
            Bitmap b=current();
            if(!valid(b))return;
            float w=getWidth(),h=getHeight();
            float scale=zoom*fitScale(b,getWidth(),getHeight());
            float bw=b.getWidth()*scale,bh=b.getHeight()*scale;
            area.set((w-bw)/2+panX,(h-bh)/2+panY,(w+bw)/2+panX,(h+bh)/2+panY);
            if(b.hasAlpha())c.drawRect(area,checker);
            c.drawBitmap(b,null,area,bitmap);
        }
    }
}
