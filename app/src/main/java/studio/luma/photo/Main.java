package studio.luma.photo;

import android.app.*;
import android.os.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.util.concurrent.*;
import org.json.*;
import static studio.luma.photo.Editor.args;
import static studio.luma.photo.Ui.*;

public final class Main extends Activity {
    ExecutorService worker;
    java.util.concurrent.atomic.AtomicBoolean busy;
    RuntimeSession session;
    boolean showMcpWhenStarted;
    AlertDialog mcpPanel;
    FloatingPreview demo;
    boolean askingOverlay;
    @Override protected void onResume(){
        super.onResume();
        if(askingOverlay){
            askingOverlay=false;
            boolean granted=android.provider.Settings.canDrawOverlays(this);
            session.preview.configure(granted,session.preview.pinned());
            if(!granted)toast("未授权悬浮窗，仍可使用通知查看进度");
        }
        if(mcpPanel!=null&&mcpPanel.isShowing())refreshPanel();
    }
    void refreshPanel(){
        if(mcpPanel!=null)mcpPanel.dismiss();
        mcpPanel=null;if(session.server!=null)mcp();
    }
    void togglePreview(){
        PreviewController p=session.preview;
        if(!p.enabled()&&!android.provider.Settings.canDrawOverlays(this)){
            askingOverlay=true;
            try{startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.fromParts("package",getPackageName(),null)));}
            catch(RuntimeException e){askingOverlay=false;toast("请在系统设置中允许映简显示悬浮窗");}
            return;
        }
        p.configure(!p.enabled(),p.pinned());refreshPanel();
    }
    void demoPreview(){
        if(ed.current==null||session.busy.get()){toast("请先载入图片并等待处理完成");return;}
        if(mcpPanel!=null)mcpPanel.dismiss();
        if(demo!=null)demo.hide();
        FloatingPreview panel=demo=new FloatingPreview(this);
        Bitmap image=ed.image();
        if(!panel.show(image,ed.original,false,()->session.preview.save(panel,image)))toast("无法打开预览");
    }
    final RuntimeSession.Observer monitor=new RuntimeSession.Observer(){
        public void changed(){sync();}
        public void error(String m){showMcpWhenStarted=false;toast(m);}
    };
    Editor ed;
    Stage stage;
    LinearLayout root, toolbar, controls, history, editorMeta, brand;
    FrameLayout work;
    ScrollView empty;
    TextView status, meta, mcpButton, save, back, next, compare, fit, importButton, gallery, example, batch;
    String tab="调色", tool="", brush="draw", tint="#FF927B";
    double size=.04,softness=.45;
    int brushVersion,stampOpacity=100,stampWidth=8,stampSoftness=45;
    boolean stamping(){return tool.equals("brush")&&brush.equals("stamp");}
    Bitmap canvasSource;
    private static final String[] TABS={"调色","滤镜","变换","抠图","画笔","添加"};
    private static final String[] TAB_ICONS={"adjust","filter","crop","cutout","brush","add"};

    @Override public void onCreate(Bundle state){
        super.onCreate(state);session=RuntimeSession.get(this);ed=session.ed;worker=session.worker;busy=session.busy;
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        if(Build.VERSION.SDK_INT>=30)getWindow().setDecorFitsSystemWindows(false);
        else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        layout();
        if(state==null)receiveImage(getIntent());
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);setIntent(intent);receiveImage(intent);
    }
    private void receiveImage(Intent intent){
        if(intent==null||!Intent.ACTION_SEND.equals(intent.getAction()))return;
        // Accept only the specific content URI explicitly granted by the Android share sender.
        Uri candidate;
        try {
            if(intent.getType()==null||!intent.getType().startsWith("image/"))return;
            if(Build.VERSION.SDK_INT>=33)candidate=intent.getParcelableExtra(Intent.EXTRA_STREAM,Uri.class);
            else candidate=intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if(candidate==null&&intent.getClipData()!=null&&intent.getClipData().getItemCount()==1)
                candidate=intent.getClipData().getItemAt(0).getUri();
        }catch(RuntimeException e){toast("无法读取分享图片，请从相册重新分享");return;}
        final Uri uri=candidate;
        if(uri==null||!"content".equals(uri.getScheme())||uri.getAuthority()==null
                ||(intent.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION)==0
                ||checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            toast("未获得图片读取权限，请从相册重新分享");return;
        }
        if(session.busy.get()){toast("正在处理图片，请稍后重新分享");return;}
        if(mcpPanel!=null){mcpPanel.dismiss();mcpPanel=null;}
        int expected=ed.version;
        Runnable load=()->work("正在导入分享的图片…",()->{
            if(ed.version!=expected)throw new IllegalStateException("画布已变化，请重新分享图片");
            Bitmap b;
            try { b=Editor.decode(ImageDecoder.createSource(getContentResolver(),uri)); }
            catch(Exception e){throw new IllegalStateException("无法读取分享图片，请从相册重新分享");}
            ed.open(b);runOnUiThread(this::newCanvas);
        });
        if(ed.hasEdits())show(dialog().setTitle("替换当前画布？").setMessage("导入分享的图片后，当前画布及其撤销记录将被清除。原图和已导出的文件不受影响。")
                .setNegativeButton("取消",null).setPositiveButton("替换画布",(d,w)->load.run()).create());
        else load.run();
    }
    @Override protected void onStart(){super.onStart();session.observers.add(monitor);session.preview.editorVisible(true);sync();}
    @Override protected void onStop(){session.observers.remove(monitor);if(demo!=null)demo.hide();session.preview.editorVisible(false);super.onStop();}
    void sync(){
        if(tool.equals("selection")&&stage.selectionVersion!=ed.version){tool="";stage.crop=null;pages();}
        // A new original may arrive from the shared session while this Activity is already visible.
        if(ed.current!=null&&ed.original!=null&&canvasSource!=ed.original)newCanvas();
        else refresh();
        if(demo!=null&&(session.busy.get()||session.server==null))demo.hide();
        if(session.server==null&&mcpPanel!=null){mcpPanel.dismiss();mcpPanel=null;}
        if(session.server!=null&&showMcpWhenStarted&&hasWindowFocus()){showMcpWhenStarted=false;mcp();}
    }
    @Override public void onWindowFocusChanged(boolean focus){super.onWindowFocusChanged(focus);if(focus&&session!=null&&mcpButton!=null)sync();}
    int dp(float n){return Ui.dp(this,n);}
    LinearLayout line(boolean v){LinearLayout l=new LinearLayout(this);l.setOrientation(v?1:0);l.setGravity(v?Gravity.TOP:Gravity.CENTER_VERTICAL);return l;}
    TextView label(String t,int sp,int color){
        TextView v=new TextView(this);v.setText(t);v.setTextSize(sp);v.setTextColor(color);v.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);return v;
    }
    TextView heading(String t,int sp){TextView v=label(t,sp,TEXT);v.setTypeface(Typeface.create("sans-serif-medium",0));v.setAccessibilityHeading(true);return v;}
    TextView eyebrow(String t){TextView v=label(t,12,DIM);v.setTypeface(Typeface.create("sans-serif-medium",0));v.setLetterSpacing(.13f);return v;}
    void pad(View v,int start,int top,int end,int bottom){v.setPaddingRelative(dp(start),dp(top),dp(end),dp(bottom));}
    void gap(LinearLayout l,int vertical){l.addView(new View(this),new LinearLayout.LayoutParams(1,dp(vertical)));}
    void rule(LinearLayout l){View v=new View(this);v.setBackgroundColor(LINE);l.addView(v,new LinearLayout.LayoutParams(-1,dp(1)));}
    void setSelectedStyle(TextView b,boolean selected){b.setSelected(selected);b.setTextColor(selected?MINT:TEXT);b.setBackground(Ui.button(this,selected?SELECTED:TILE,selected?MINT:0,false));}
    TextView action(String text,boolean accent,Runnable r){return action(text,null,null,accent,r);}
    TextView action(String text,String glyph,String description,boolean accent,Runnable r){
        Button b=new Button(this);b.setAllCaps(false);b.setText(text);b.setTextSize(14);b.setTextColor(accent?BG:TEXT);b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.create("sans-serif-medium",0));b.setMinHeight(dp(TOUCH));b.setMinimumHeight(dp(TOUCH));b.setMinWidth(dp(TOUCH));b.setMinimumWidth(dp(TOUCH));
        pad(b,text.isEmpty()?14:glyph==null?12:8,5,text.isEmpty()?14:glyph==null?12:8,5);b.setStateListAnimator(null);b.setBackgroundTintList(null);
        b.setBackground(Ui.button(this,accent?MINT:TILE,0,accent));
        if(glyph!=null){
            Drawable icon=Ui.glyph(this,glyph,accent?BG:TEXT,20);
            if(text.isEmpty())b.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,null,null,null);
            else{b.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,null,null,null);b.setCompoundDrawablePadding(dp(6));}
        }
        if(description!=null){b.setContentDescription(description);b.setTooltipText(description);}
        b.setOnClickListener(v->r.run());return b;
    }
    void append(LinearLayout l,View b,int gap,int weight){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(weight==0?-2:0,-2,weight);p.setMarginStart(dp(gap));l.addView(b,p);
    }
    void chip(LinearLayout l,String s,boolean a,Runnable r){TextView t=action(s,false,()->{if(hasIdleCanvas())r.run();});if(a)setSelectedStyle(t,true);append(l,t,l.getChildCount()==0?0:6,0);}
    LinearLayout scroll(LinearLayout parent){
        LinearLayout l=line(false);strip(parent,l);return l;
    }
    HorizontalScrollView strip(LinearLayout parent,LinearLayout l){
        HorizontalScrollView sv=new HorizontalScrollView(this);sv.setHorizontalScrollBarEnabled(true);sv.setScrollbarFadingEnabled(false);sv.setClipToPadding(false);
        pad(sv,14,0,14,4);sv.addView(l,new FrameLayout.LayoutParams(-2,-2));parent.addView(sv,new LinearLayout.LayoutParams(-1,-2));return sv;
    }
    ScrollView dock;
    final class Workspace extends LinearLayout {
        Workspace(){super(Main.this);}
        @Override protected void onMeasure(int ws,int hs){
            int w=MeasureSpec.getSize(ws),h=MeasureSpec.getSize(hs);
            boolean wide=w>=dp(590)&&w>h;
            int orientation=wide?HORIZONTAL:VERTICAL;
            if(getOrientation()!=orientation)setOrientation(orientation);
            LinearLayout.LayoutParams a=(LinearLayout.LayoutParams)work.getLayoutParams(),b=(LinearLayout.LayoutParams)dock.getLayoutParams();
            a.width=wide?0:-1;a.height=wide?-1:0;
            b.width=wide?Math.min(dp(410),Math.max(dp(316),w/2)):-1;b.height=wide?-1:-2;
            super.onMeasure(ws,hs);
            if(!wide&&dock.getVisibility()==VISIBLE&&dock.getMeasuredHeight()>h*0.67f){b.height=Math.max(1,(int)(h*.67f));super.onMeasure(ws,hs);}
        }
    }
    void layout(){
        root=line(true);root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,in)->{var p=Build.VERSION.SDK_INT>=30?in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()):in.getSystemWindowInsets();v.setPadding(p.left,p.top,p.right,p.bottom);return in;});
        setContentView(root);root.requestApplyInsets();
        LinearLayout top=line(false);pad(top,14,6,14,6);
        ImageView icon=new ImageView(this);icon.setImageResource(R.drawable.ic_launcher);icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);top.addView(icon,new LinearLayout.LayoutParams(dp(36),dp(36)));
        brand=line(true);pad(brand,9,0,2,0);brand.addView(heading("映简",19));brand.addView(eyebrow("LUMA STUDIO"));top.addView(brand,new LinearLayout.LayoutParams(0,-2,1));
        importButton=action("","import","打开图片或工程",false,()->show(dialog().setTitle("打开").setItems(new String[]{"选择图片","打开工程","批量处理"},(d,i)->{if(i==0)pick(1);else if(i==1)projectPicker(false);else BatchDialog.pick(this);}).setNegativeButton("取消",null).create()));append(top,importButton,4,0);
        mcpButton=action("MCP",false,this::mcp);append(top,mcpButton,6,0);
        save=action("导出",true,this::export);append(top,save,6,0);root.addView(top,new LinearLayout.LayoutParams(-1,-2));
        Workspace workspace=new Workspace();root.addView(workspace,new LinearLayout.LayoutParams(-1,0,1));
        work=new FrameLayout(this);work.setBackgroundColor(CANVAS);workspace.addView(work,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout tools=line(true);dock=verticalScroll(tools);workspace.addView(dock,new LinearLayout.LayoutParams(-1,-2));
        stage=new Stage();work.addView(stage,new FrameLayout.LayoutParams(-1,-1));
        landing();
        editorMeta=line(true);pad(editorMeta,14,7,14,6);editorMeta.setBackgroundColor(INFRA);
        history=line(false);meta=action("分屏对比",false,()->{if(hasIdleCanvas())CompareDialog.show(this);});meta.setTextSize(12);pad(meta,2,2,2,2);meta.setLetterSpacing(.06f);meta.setFontFeatureSettings("tnum");
        history.addView(meta,new LinearLayout.LayoutParams(0,-2,1));
        fit=action("","fit","适应画布",false,()->{stage.fit();refresh();});append(history,fit,4,0);
        back=action("","undo","撤销",false,()->op("undo",args()));append(history,back,4,0);
        next=action("","redo","重做",false,()->op("redo",args()));append(history,next,4,0);
        compare=action("","compare","对比原图",false,()->{stage.comparing=!stage.comparing;refresh();});append(history,compare,4,0);
        // Tapping toggles for accessibility; a deliberate press still gives momentary comparison.
        compare.setOnTouchListener(new View.OnTouchListener(){
            long started; boolean before;
            @Override public boolean onTouch(View v,MotionEvent e){
                switch(e.getActionMasked()){
                    case MotionEvent.ACTION_DOWN -> {started=e.getEventTime();before=stage.comparing;stage.comparing=true;refresh();v.setPressed(true);return true;}
                    case MotionEvent.ACTION_UP -> {v.setPressed(false);stage.comparing=before;if(e.getEventTime()-started<350)v.performClick();else refresh();return true;}
                    case MotionEvent.ACTION_CANCEL -> {v.setPressed(false);stage.comparing=before;refresh();return true;}
                }return true;
            }
        });
        editorMeta.addView(history,new LinearLayout.LayoutParams(-1,-2));
        status=label("",13,DIM);pad(status,0,4,0,0);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        editorMeta.addView(status,new LinearLayout.LayoutParams(-1,-2));tools.addView(editorMeta,new LinearLayout.LayoutParams(-1,-2));
        controls=line(true);controls.setBackgroundColor(PANEL);tools.addView(controls,new LinearLayout.LayoutParams(-1,-2));rule(controls);
        toolbar=line(true);toolbar.setBackgroundColor(BG);pad(toolbar,10,4,10,5);tools.addView(toolbar,new LinearLayout.LayoutParams(-1,-2));
        pages();refresh();
    }
    void landing(){
        empty=new ScrollView(this);empty.setFillViewport(true);empty.setClipToPadding(false);empty.setBackgroundColor(BG);
        work.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        FrameLayout center=new FrameLayout(this);empty.addView(center,new ScrollView.LayoutParams(-1,-2));
        LinearLayout content=line(true);pad(content,0,20,0,24);
        FrameLayout.LayoutParams centered=new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER);centered.setMarginStart(dp(20));centered.setMarginEnd(dp(20));center.addView(content,centered);
        center.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{int width=Math.min(dp(530),Math.max(1,r-l-dp(40)));if(centered.width!=width){centered.width=width;content.setLayoutParams(centered);}});
        content.addView(eyebrow("照片工作室  /  PHOTO STUDIO"));gap(content,8);
        TextView headline=heading("从一张照片开始",32);headline.setLetterSpacing(-.025f);content.addView(headline);gap(content,8);
        TextView desc=label("调色、裁剪、素材合成。改动只作用于画布，不覆盖原图。",15,DIM);desc.setLineSpacing(0,1.25f);content.addView(desc);gap(content,18);
        gallery=action("选择图片",true,()->pick(1));gallery.setTextSize(16);gallery.setMinHeight(dp(54));content.addView(gallery,new LinearLayout.LayoutParams(-1,-2));gap(content,18);
        LinearLayout more=line(false);content.addView(more);
        append(more,action("打开工程",false,()->projectPicker(false)),0,1);
        batch=action("批量处理",false,()->BatchDialog.pick(this));append(more,batch,8,1);gap(content,12);
        FrameLayout card=new FrameLayout(this);card.setBackground(Ui.shape(this,TILE,20,0));card.setClipToOutline(true);
        ImageView photo=new ImageView(this);photo.setScaleType(ImageView.ScaleType.CENTER_CROP);photo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        try(var input=getAssets().open("sample.jpg")){BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=2;photo.setImageBitmap(BitmapFactory.decodeStream(input,null,o));}catch(java.io.IOException ignored){}
        card.addView(photo,new FrameLayout.LayoutParams(-1,-1));
        View scrim=new View(this);scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x000a0d0e,0x110a0d0e,0xb30a0d0e}));card.addView(scrim,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout stamp=line(true);pad(stamp,14,0,8,12);
        TextView caption=label("STILL LIFE  /  01",12,TEXT);caption.setLetterSpacing(.1f);stamp.addView(caption);stamp.addView(label("柑橘静物",21,TEXT));
        FrameLayout.LayoutParams photoLabel=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM|Gravity.START);photoLabel.setMarginEnd(dp(120));card.addView(stamp,photoLabel);
        example=action("试用示例",false,this::sample);FrameLayout.LayoutParams ep=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END);ep.setMarginEnd(dp(12));ep.bottomMargin=dp(10);card.addView(example,ep);
        int height=getResources().getConfiguration().screenHeightDp;content.addView(card,new LinearLayout.LayoutParams(-1,dp(height<520?140:height<720?180:226)));
        gap(content,10);content.addView(label("也可以在相册里选择「分享 → 映简」。",13,DIM));
    }
    void refresh(){
        Editor.Frame f=ed.current;boolean has=f!=null, running=busy.get();
        empty.setVisibility(has?View.GONE:View.VISIBLE);stage.setVisibility(has?View.VISIBLE:View.GONE);
        brand.getChildAt(1).setVisibility(has?View.GONE:View.VISIBLE);
        brand.getChildAt(0).setVisibility(has&&getResources().getConfiguration().screenWidthDp<375?View.GONE:View.VISIBLE);
        dock.setVisibility(has?View.VISIBLE:View.GONE);
        editorMeta.setVisibility(has?View.VISIBLE:View.GONE);controls.setVisibility(has?View.VISIBLE:View.GONE);toolbar.setVisibility(has&&!compactTools?View.VISIBLE:View.GONE);
        importButton.setVisibility(has?View.VISIBLE:View.GONE);save.setVisibility(has?View.VISIBLE:View.GONE);
        enabled(back,!running&&!stage.comparing&&ed.backward>0);enabled(next,!running&&!stage.comparing&&ed.forward>0);
        state(back,"可撤销 "+ed.backward+" 步");state(next,"可重做 "+ed.forward+" 步");
        enabled(save,!running);enabled(importButton,!running);enabled(gallery,!running);enabled(example,!running);enabled(batch,!running);
        enabled(compare,has&&!running);enabled(fit,has&&!stage.comparing);
        if(compare.isSelected()!=stage.comparing){
            setSelectedStyle(compare,stage.comparing);state(compare,stage.comparing?"正在查看原图":"正在查看编辑图");
            compare.setCompoundDrawablesRelativeWithIntrinsicBounds(Ui.glyph(this,"compare",stage.comparing?MINT:TEXT,20),null,null,null);
        }
        boolean online=session.server!=null;
        mcpButton.setText(online?"MCP · 开":session.starting?"MCP…":"MCP");mcpButton.setContentDescription("MCP 协作设置");state(mcpButton,online?"运行中":session.starting?"启动中":"已关闭");
        if(mcpButton.isSelected()!=online)setSelectedStyle(mcpButton,online);
        if(has){
            if(!running)thumbnails();
            Bitmap b=stage.comparing&&ed.original!=null?ed.original:f.image();
            meta.setText(String.format(java.util.Locale.ROOT,"%d × %d\n分屏对比",b.getWidth(),b.getHeight()));
            String hint=running?switch(session.phase){case "segmenting" -> "正在离线识别主体…";case "saving" -> "正在保存…";
                case "previewing" -> "正在生成预览…";case "editing" -> PreviewController.label(session.operation)+"…";default -> session.phase;}
                :stage.comparing?"原图 · 再点对比键可返回编辑图":switch(tool){case "crop" -> "拖出裁剪框，或选择一个比例";case "selection" -> stage.wandMode?"点选照片中的颜色，预览魔棒选区":stage.lassoMode?"沿轮廓画一圈，松手自动闭合":"拖出选区，或使用快捷范围，再点预览调节";case "text" -> "点按画布，放置文字";case "brush" -> switch(brush){case "stamp" -> stage.stampHint();case "line" -> "从细线一端拖到另一端，松手修补";case "heal" -> "涂满杂物并略超边缘，松手修补";case "erase","restore" -> (brush.equals("erase")?"擦除":"恢复")+" · 柔边 "+Math.round(softness*100)+"%";default -> "在需要修饰的位置涂画";};default -> "双指缩放 · 放大后拖动查看";};
            if(!android.text.TextUtils.equals(status.getText(),hint))status.setText(hint);
            status.setTextColor(running||stage.comparing?MINT:DIM);
        }
        if(stage.comparing){controls.setAlpha(.48f);toolbar.setAlpha(.48f);}else{controls.setAlpha(1);toolbar.setAlpha(1);}
        stage.invalidate();
    }
    void state(View b,String state){if(Build.VERSION.SDK_INT>=30)b.setStateDescription(state);}
    void enabled(View v,boolean enabled){v.setEnabled(enabled);v.setAlpha(enabled?1:.45f);}
    interface Job { void run() throws Exception; }
    void work(String desc,Job job){if(!session.begin("local",desc)){toast("正在处理图片，请稍候");return;}status.setText(desc);refresh();worker.execute(()->{try{job.run();}catch(Exception|OutOfMemoryError e){runOnUiThread(()->toast(e.getMessage()==null?"操作失败或图片太大":e.getMessage()));}finally{session.main.post(session.preview::localChange);session.done();}});}
    void op(String name,JSONObject a){work(PreviewController.label(name)+"…",()->ed.apply(name,a));}
    void toast(String t){Toast.makeText(this,t,Toast.LENGTH_SHORT).show();}
    void sample(){work("载入示例…",()->{ed.open(Editor.decode(ImageDecoder.createSource(getAssets(),"sample.jpg")));runOnUiThread(this::newCanvas);});}
    void newCanvas(){canvasSource=ed.original;tab=TABS[0];tool="";stage.reset();pages();refresh();}
    void pick(int type){if(busy.get()){toast("请等待处理完成");return;}Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");startActivityForResult(i,type);}
    private int savingVersion=-1;
    void projectPicker(boolean saving){
        if(busy.get()){toast("请等待处理完成");return;}
        // ColorOS derives the file extension from the last segment of an unknown MIME type.
        Intent intent=new Intent(saving?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(saving?"application/vnd.studio.luma":"*/*");
        if(saving){
            savingVersion=ed.version;
            intent.putExtra(Intent.EXTRA_TITLE,"映简-"+System.currentTimeMillis()+".luma");
        }
        try{startActivityForResult(intent,saving?4:5);}catch(ActivityNotFoundException e){toast("未找到系统文件选择器");}
    }
    void projectResult(Uri uri,boolean saving){
        if(saving){
            int v=savingVersion;savingVersion=-1;
            work("正在保存工程…",()->{
                if(v!=ed.version||ed.current==null)throw new IllegalStateException("画布已变化，请重新保存");
                try(var out=getContentResolver().openOutputStream(uri,"wt")){Project.write(ed,out);}
                catch(java.io.IOException e){throw new IllegalStateException("工程保存失败，请检查剩余空间或更换位置");}
                runOnUiThread(()->toast("工程已保存"));
            });return;
        }
        int v=ed.version;
        Runnable load=()->work("正在打开工程…",()->{
            if(v!=ed.version)throw new IllegalStateException("画布已变化，请重新打开");
            try(var in=getContentResolver().openInputStream(uri)){ed.openProject(in);}
            catch(java.io.IOException e){throw new IllegalStateException("无法打开工程，请选择完整且版本兼容的 .luma 文件");}
            runOnUiThread(()->{newCanvas();toast("工程已打开");});
        });
        if(ed.current==null)load.run();
        else show(dialog().setTitle("打开工程？").setMessage("这会替换当前画布并清空撤销记录，未保存的修改将丢失。")
            .setNegativeButton("取消",null).setPositiveButton("替换画布",(d,k)->load.run()).create());
    }
    @Override protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(req==BatchDialog.REQUEST){if(res==RESULT_OK&&data!=null)BatchDialog.open(this,data);return;}
        if(req<1||req>5||res!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();if(req==4||req==5){projectResult(uri,req==4);return;}
        work("正在读取图片…",()->{Bitmap b=Editor.decode(ImageDecoder.createSource(getContentResolver(),uri));if(req==1){ed.open(b);runOnUiThread(this::newCanvas);}else if(req==3)ed.addLayer(b,args());else{ed.composite(b,false);b.recycle();}});}
    private boolean compactTools;
    private LinearLayout looks;
    private int thumbVersion=-1;
    private void thumbnails(){
        LinearLayout row=looks;int version=ed.version;
        if(row==null||ed.current==null||thumbVersion==version)return;
        thumbVersion=version;Bitmap original=ed.image();
        worker.execute(()->{
            try{
                if(version!=ed.version)return;
                Bitmap small=Batch.shrink(original,160);
                for(int i=0;i<Editor.FILTER.length&&ed.version==version;i++){
                    int index=i;Bitmap result=Effects.filter(small,Editor.FILTER[i],100);
                    runOnUiThread(()->{
                        if(row!=looks||ed.version!=version||isDestroyed()){result.recycle();return;}
                        TextView button=(TextView)row.getChildAt(index);
                        Drawable thumb=new android.graphics.drawable.BitmapDrawable(getResources(),result);
                        float k=dp(50)/(float)Math.max(result.getWidth(),result.getHeight());
                        int w=Math.max(1,Math.round(k*result.getWidth())),h=Math.max(1,Math.round(k*result.getHeight()));
                        int x=(dp(50)-w)/2,y=(dp(50)-h)/2;
                        Drawable tile=new android.graphics.drawable.InsetDrawable(thumb,x,y,dp(50)-w-x,dp(50)-h-y);
                        tile.setBounds(0,0,dp(50),dp(50));button.setCompoundDrawablesRelative(null,tile,null,null);
                    });
                }
            }catch(RuntimeException|OutOfMemoryError ignored){ /* Text buttons stay usable. */ }
        });
    }
    void pages(){
        looks=null;thumbVersion=-1;
        toolbar.removeAllViews();
        LinearLayout nav=line(false);toolbar.addView(nav,new LinearLayout.LayoutParams(-1,-2));
        for(int i=0;i<TABS.length;i++){
            String t=TABS[i];boolean active=t.equals(tab);
            TextView b=action(t,false,()->{if(!hasIdleCanvas())return;tab=t;tool="";stage.crop=null;stage.pending=null;stage.trail=null;stage.caption=null;pages();refresh();});
            b.setTextSize(12);pad(b,0,6,0,5);b.setCompoundDrawablePadding(dp(3));
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(null,Ui.glyph(this,TAB_ICONS[i],active?MINT:DIM,21),null,null);
            b.setMinHeight(dp(55));setSelectedStyle(b,active);state(b,active?"已选中":"");append(nav,b,i==0?0:2,1);
        }
        controls.removeAllViews();rule(controls);controls.setPadding(0,0,0,dp(4));
        LinearLayout barTitle=line(false);pad(barTitle,15,0,14,0);
        LinearLayout c=line(false);
        barTitle.addView(heading(tab,14),new LinearLayout.LayoutParams(0,-2,1));
        TextView fold=action(compactTools?"展开工具":"收起工具",false,()->{
            compactTools=!compactTools;pages();refresh();dock.scrollTo(0,0);
        });
        fold.setTextSize(13);pad(fold,8,4,8,4);append(barTitle,fold,4,0);
        if(compactTools){controls.addView(barTitle);return;}
        TextView all=action("全部工具","expand","查看"+tab+"全部工具",false,()->toolGrid(c));
        all.setTextSize(13);pad(all,6,4,6,4);append(barTitle,all,6,0);controls.addView(barTitle);gap(controls,4);
        strip(controls,c);
        switch(tab){
            case "调色" -> {String[] titles=Recipe.ADJUST_NAMES;
                chip(c,"调色预设",false,()->new PresetDialog(this).show());
                chip(c,"RGB 曲线",false,this::curve);
                chip(c,"HSL 分色",false,this::hsl);
                chip(c,"局部调色",tool.equals("selection"),()->{
                    tool="selection";stage.wandMode=stage.lassoMode=false;stage.polygon=stage.drawing=null;stage.selectionVersion=ed.version;stage.crop=new RectF(.25f,.25f,.75f,.75f);
                    pages();refresh();
                });
                if(tool.equals("selection")){
                    LinearLayout row=scroll(controls);
                    if(stage.wandMode){
                        chip(row,"魔棒",true,()->toast("请点选照片中的颜色"));
                        chip(row,"矩形",false,()->{stage.wandMode=false;pages();refresh();});
                    }else{
                    chip(row,"预览调节",false,this::localAdjust);
                    chip(row,"魔棒",false,()->{stage.wandMode=true;stage.lassoMode=false;stage.drawing=stage.polygon=null;pages();refresh();});
                    chip(row,stage.lassoMode?"矩形":"自由套索",false,()->{
                        stage.lassoMode=!stage.lassoMode;stage.drawing=stage.polygon=null;
                        pages();refresh();
                    });
                    if(!stage.lassoMode)chip(row,"快捷范围",false,this::selectionPresets);
                    }
                    chip(row,"退出选区",false,()->{tool="";stage.crop=null;pages();refresh();});
                }
                for(int i=0;i<titles.length;i++) {
                    String title=titles[i], key=Editor.ADJ[i];
                    int low=Effects.minimum(key);
                    chip(c,title,false,()->slider(title,low,100,low==0?35:0,false,key));
                }
            }
            case "滤镜" -> {
                looks=c;String[] titles=Recipe.FILTER_NAMES;
                for(int i=0;i<titles.length;i++){
                    int j=i;chip(c,titles[j],false,()->slider(titles[j]+" · 强度",0,100,100,true,Editor.FILTER[j]));
                    TextView button=(TextView)c.getChildAt(i);pad(button,7,5,7,5);button.setTextSize(13);button.setCompoundDrawablePadding(dp(4));
                    Drawable emptyTile=Ui.shape(this,CANVAS,8,LINE);emptyTile.setBounds(0,0,dp(50),dp(50));button.setCompoundDrawablesRelative(null,emptyTile,null,null);
                }
                chip(c,"调色预设",false,()->new PresetDialog(this).show());chip(c,"批量处理",false,()->BatchDialog.pick(this));
                thumbnails();
            }
            case "变换" -> {chip(c,"裁剪",tool.equals("crop"),()->{tool="crop";stage.crop=new RectF(.12f,.12f,.88f,.88f);pages();refresh();});chip(c,"自由旋转",false,()->new LevelDialog(this).show());chip(c,"透视矫正",false,()->new PerspectiveDialog(this).show());chip(c,"左转",false,()->op("rotate",args("degrees",-90)));chip(c,"右转",false,()->op("rotate",args("degrees",90)));chip(c,"水平翻转",false,()->op("flip",args()));chip(c,"垂直翻转",false,()->op("flip",args("vertical",true)));chip(c,"尺寸",false,this::resize);chip(c,"还原",false,()->op("reset",args()));if(tool.equals("crop")){LinearLayout row=scroll(controls);chip(row,"应用裁剪",false,()->{RectF q=stage.crop;if(q==null)return;op("crop",args("x",q.left,"y",q.top,"width",q.width(),"height",q.height()));tool="";stage.crop=null;stage.reset();pages();refresh();});for(String ratio:new String[]{"1:1","4:5","16:9"})chip(row,ratio,false,()->stage.aspect(ratio));}}
            case "抠图" -> {chip(c,"一键抠图",false,()->op("cutout",args()));chip(c,"证件照·换底",false,this::portrait);chip(c,"精细抠图",false,this::cutOptions);chip(c,"AI 背景虚化",false,()->op("subject_effect",args("effect","blur")));chip(c,"AI 主体彩色",false,()->op("subject_effect",args("effect","mono")));chip(c,"AI 聚光",false,()->op("subject_effect",args("effect","dim")));chip(c,"擦除边缘",tool.equals("brush")&&brush.equals("erase"),()->brush("erase"));chip(c,"恢复边缘",tool.equals("brush")&&brush.equals("restore"),()->brush("restore"));chip(c,"纯色背景",false,()->color("背景颜色",s->op("background",args("color",s))));chip(c,"图片背景",false,()->pick(2));}
            case "画笔" -> {chip(c,"消除杂物",tool.equals("brush")&&brush.equals("heal"),()->brush("heal"));chip(c,"仿制图章",stamping(),()->brush("stamp"));chip(c,"细线消除",tool.equals("brush")&&brush.equals("line"),()->brush("line"));chip(c,"涂鸦",tool.equals("brush")&&brush.equals("draw"),()->brush("draw"));chip(c,"局部马赛克",tool.equals("brush")&&brush.equals("mosaic"),()->brush("mosaic"));chip(c,"局部擦除",tool.equals("brush")&&brush.equals("erase"),()->brush("erase"));chip(c,"笔色",false,()->color("画笔颜色",s->tint=s));}
            case "添加" -> {chip(c,"搜素材",false,this::searchAssets);chip(c,"图层",false,this::layerSettings);chip(c,"添加文字",tool.equals("text"),this::text);chip(c,"叠加图片",false,()->pick(3));chip(c,"图片背景",false,()->pick(2));chip(c,"纯色背景",false,()->color("背景颜色",s->op("background",args("color",s))));}
        }
        if(stamping()){
            LinearLayout row=scroll(controls);
            chip(row,"重新取样",false,()->{stage.clearSample();refresh();});
            chip(row,"笔刷设置",false,this::stampOptions);
            chip(row,"定点仿制",false,this::stampPoint);
        }else if(tool.equals("brush")){LinearLayout row=scroll(controls);if(brush.equals("erase")||brush.equals("restore"))chip(row,"柔边 "+Math.round(softness*100)+"%",false,()->show(dialog().setTitle("边缘过渡").setItems(new String[]{"硬边","轻柔 25%","柔和 45%","柔和 75%","全柔 100%"},(d,k)->{softness=new double[]{0,.25,.45,.75,1}[k];pages();refresh();}).create()));
            for(double i:new double[]{.2,.5,1,1.2,2,4,8,14,24})chip(row,"笔宽 "+(i==(int)i?String.valueOf((int)i):String.valueOf(i))+"%",Math.abs(size-i/100d)<.0001,()->{size=i/100d;pages();refresh();});}
    }
    // Use the existing buttons as the single source of action, selection and naming.
    void toolGrid(LinearLayout tools){
        if(!hasIdleCanvas())return;
        int version=ed.version;
        LinearLayout body=line(true);pad(body,16,4,16,12);
        AlertDialog d=dialog().setTitle(tab+" · 全部工具").setView(verticalScroll(body)).setNegativeButton("关闭",null).create();
        var groups=new java.util.LinkedHashMap<String,java.util.List<TextView>>();
        for(int i=0;i<tools.getChildCount();i++){
            TextView source=(TextView)tools.getChildAt(i);
            String group=tab.equals("调色")?switch(source.getText().toString()){
                case "调色预设","局部调色","RGB 曲线","HSL 分色" -> "预设与精调";
                case "饱和","色温","色调","自然饱和","色相" -> "色彩";
                case "锐化","模糊","柔化","清晰度","去雾" -> "细节";
                case "暗角","颗粒","鼓包与收缩","旋涡","透明前景投影" -> "风格与特效";
                default -> "光影";
            }:"";
            groups.computeIfAbsent(group,k->new java.util.ArrayList<>()).add(source);
        }
        var config=getResources().getConfiguration();
        int cols=config.fontScale>1.45f?1:config.screenWidthDp>=360&&config.fontScale<=1.1f?3:2;
        groups.forEach((name,list)->{
            if(!name.isEmpty()){gap(body,12);body.addView(heading(name,14));}
            for(int i=0;i<list.size();i+=cols){
                gap(body,6);LinearLayout row=line(false);body.addView(row);
                for(int j=0;j<cols;j++){
                    if(i+j>=list.size()){append(row,new Space(this),6,1);continue;}
                    TextView source=list.get(i+j);
                    TextView button=action(source.getText().toString(),false,()->{
                        d.dismiss();
                        if(!tools.isAttachedToWindow()||version!=ed.version){toast("画布已更新，请重新选工具");return;}
                        source.performClick();
                    });
                    pad(button,4,5,4,5);if(source.isSelected())setSelectedStyle(button,true);
                    append(row,button,j==0?0:6,1);
                }
            }
        });
        show(d);
    }
    boolean hasIdleCanvas(){if(stage.comparing){stage.comparing=false;refresh();}if(busy.get()){toast("正在处理图片，请稍候");return false;}return ed.current!=null;}
    void brush(String mode){
        if(!mode.equals(brush))size=mode.equals("line")?.012:mode.equals("erase")||mode.equals("restore")?.02:.04;
        stage.clearSample();tool="brush";brush=mode;pages();refresh();
    }
    void stampOptions(){
        LinearLayout body=line(true);pad(body,20,10,20,10);
        SeekBar width=option(body,"笔宽",1,35,stampWidth),soft=option(body,"柔边",0,100,stampSoftness),alpha=option(body,"不透明度",1,100,stampOpacity);
        body.addView(label("笔宽按照片短边计算。每笔从取样点出发，取样范围随笔迹移动。",13,DIM));
        show(dialog().setTitle("仿制图章").setView(verticalScroll(body)).setNegativeButton("取消",null).setPositiveButton("应用",(d,k)->{
            stampWidth=width.getProgress();stampSoftness=soft.getProgress();stampOpacity=alpha.getProgress();refresh();
        }).create());
    }
    void stampPoint(){
        int version=ed.version;LinearLayout body=line(true);pad(body,20,10,20,10);
        body.addView(label("从照片左上角计算位置，仿制一个笔刷大小的区域。操作会合并图片图层，可撤销。",13,DIM));
        SeekBar fromX=option(body,"取样点 · 横向",0,100,stage.sampled()?Math.round(stage.sampleU*100):25);
        SeekBar fromY=option(body,"取样点 · 纵向",0,100,stage.sampled()?Math.round(stage.sampleV*100):50);
        SeekBar toX=option(body,"目标点 · 横向",0,100,75),toY=option(body,"目标点 · 纵向",0,100,50);
        show(dialog().setTitle("定点仿制").setView(verticalScroll(body)).setNegativeButton("取消",null).setPositiveButton("仿制",(d,k)->{
            if(!hasIdleCanvas()||ed.version!=version||!stamping()){toast("画布已更新，请重新取样");return;}
            stage.sample(fromX.getProgress()/100f,fromY.getProgress()/100f,version);
            stage.stamp(new JSONArray().put(new JSONArray(java.util.Arrays.asList(toX.getProgress()/100d,toY.getProgress()/100d))),version);
        }).create());
    }
    SeekBar option(LinearLayout parent,String title,int min,int max,int value){
        TextView text=label(title+" · "+value+(title.equals("旋转")?"°":"%"),14,TEXT);parent.addView(text);
        SeekBar s=new SeekBar(this);s.setMin(min);s.setMax(max);s.setProgress(value);s.setContentDescription(title);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int n,boolean user){text.setText(title+" · "+n+(title.equals("旋转")?"°":"%"));}
            public void onStartTrackingTouch(SeekBar b){} public void onStopTrackingTouch(SeekBar b){}
        });parent.addView(s,new LinearLayout.LayoutParams(-1,dp(TOUCH)));return s;
    }
    void searchAssets(){
        int v=ed.version;
        input("Wikimedia Commons","","仅将关键词发往 Commons，不上传画布。试试 sunset。",q->{
            if(q.isEmpty()||q.length()>100)throw new IllegalArgumentException("请输入 1–100 字");
            work("搜索素材…",()->{
                JSONArray results=ed.commons.search(q,8);
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    if(results.length()==0){toast("未找到照片，请换个关键词");return;}
                    String[] items=new String[results.length()];
                    for(int i=0;i<items.length;i++){
                        JSONObject r=results.optJSONObject(i);items[i]=r.optString("title")+"\n"+r.optString("artist")+" · "+r.optString("license");
                    }
                    show(dialog().setTitle("选素材 · 请核对署名和许可").setItems(items,(d,k)->{
                        JSONObject r=results.optJSONObject(k);
                        show(dialog().setTitle("添加图片图层？").setMessage(items[k]+"\n"+r.optString("source"))
                            .setNeutralButton("查看来源",(p,j)->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(r.optString("source"))));}catch(ActivityNotFoundException ex){toast("没有浏览器");}})
                            .setNegativeButton("取消",null).setPositiveButton("添加",(p,j)->work("下载素材…",()->{
                                if(ed.version!=v)throw new IllegalStateException("画布已改变，请重新选择");
                                ed.addLayer(ed.commons.load(r.optString("asset_id")),args());
                            })).create());
                    }).setNegativeButton("取消",null).create());
                });
            });
        });
    }
    void layerSettings(){
        if(!hasIdleCanvas())return;
        Editor.Frame frame=ed.current;int version=ed.version;
        LinearLayout body=line(true);pad(body,16,6,16,8);
        AlertDialog d=dialog().setTitle("图片图层").setView(verticalScroll(body)).setNegativeButton("关闭",null).create();
        var layers=frame.stack()==null?java.util.List.<PhotoLayer>of():frame.stack().layers();
        if(layers.size()<8){
            body.addView(action("叠加图片",true,()->{d.dismiss();if(hasIdleCanvas()&&ed.version==version)pick(3);else toast("请重新打开图层");}));gap(body,10);
        }
        body.addView(label(layers.isEmpty()?"目前只有底图。叠加图片后，可单独调整位置、透明度和蒙版。":"从顶到底 · 点图层调整属性或编辑蒙版",13,DIM));
        for(int i=layers.size()-1;i>=0;i--){
            int position=i+1;PhotoLayer l=layers.get(i);
            gap(body,8);LinearLayout row=line(false);body.addView(row);
            ImageView thumb=new ImageView(this);thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
            thumb.setBackground(Ui.shape(this,CANVAS,8,LINE));thumb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            Bitmap source=l.source();float k=Math.min(1f,dp(48)/(float)Math.max(source.getWidth(),source.getHeight()));
            thumb.setImageBitmap(Bitmap.createScaledBitmap(source,Math.max(1,Math.round(source.getWidth()*k)),Math.max(1,Math.round(source.getHeight()*k)),true));
            thumb.setAlpha(l.visible()?1f:.45f);row.addView(thumb,new LinearLayout.LayoutParams(dp(48),dp(48)));
            String name="图层 "+l.id();
            String details=(l.visible()?Math.round(l.opacity()*100)+"%":"已隐藏")+(l.mask()!=null?" · 蒙版":"");
            TextView edit=action(name+"\n"+details,false,()->{d.dismiss();editLayer(l,position,layers.size(),version);});
            pad(edit,4,6,4,6);edit.setTextSize(13);append(row,edit,6,1);
            TextView toggle=action(l.visible()?"隐藏":"显示",false,()->{
                if(!hasIdleCanvas())return;
                d.dismiss();work("正在更新图层…",()->{
                    if(ed.version!=version)throw new IllegalStateException("画布已改变，请重新打开图层");
                    ed.apply("layer_configure",args("layer_id",l.id(),"visible",!l.visible()));
                });
            });
            toggle.setContentDescription(toggle.getText()+name);append(row,toggle,6,0);
            LayerActions.add(this,body,d,l,position,layers.size(),version);
        }
        show(d);
    }
    void editLayer(PhotoLayer l,int position,int count,int version){
        if(!hasIdleCanvas()||ed.version!=version){toast("画布已改变，请重新打开图层");return;}
        LinearLayout body=line(true);pad(body,20,10,20,10);
        body.addView(label("图层变更可撤销。调色、画笔和裁剪等画布编辑会合并图片图层。",13,DIM));
        CheckBox visible=new CheckBox(this);visible.setText("显示此图层");visible.setTextColor(TEXT);
        visible.setChecked(l.visible());visible.setMinHeight(dp(TOUCH));body.addView(visible);
        Spinner order=new Spinner(this);
        if(count>1){
            String[] orders=new String[count];
            for(int i=0;i<count;i++)orders[i]=i==0?"最底层（在底图上方）":i==count-1?"最顶层":"从底数第 "+(i+1)+" 层";
            body.addView(label("排列顺序",14,TEXT));
            order.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,orders));
            order.setContentDescription("排列顺序");order.setSelection(position-1);body.addView(order,new LinearLayout.LayoutParams(-1,dp(TOUCH)));
        }
        SeekBar x=option(body,"水平中心",0,100,(int)Math.round(l.x()*100)),y=option(body,"垂直中心",0,100,(int)Math.round(l.y()*100)),scale=option(body,"适应画布比例",1,400,(int)Math.round(l.scale()*100)),rotation=option(body,"旋转",-360,360,(int)Math.round(l.rotation())),opacity=option(body,"不透明度",0,100,(int)Math.round(l.opacity()*100));
        int x0=x.getProgress(),y0=y.getProgress(),s0=scale.getProgress(),r0=rotation.getProgress(),o0=opacity.getProgress();
        body.addView(label("混合模式",14,TEXT));Spinner blend=new Spinner(this);blend.setContentDescription("混合模式");
        blend.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,PhotoLayer.LABELS));blend.setSelection(java.util.Arrays.asList(PhotoLayer.MODES).indexOf(l.blend()));body.addView(blend,new LinearLayout.LayoutParams(-1,dp(TOUCH)));
        show(dialog().setTitle("调整图层 "+l.id()).setView(verticalScroll(body)).setNegativeButton("取消",null).setNeutralButton("蒙版",(d,k)->maskEditor(l,version)).setPositiveButton("应用",(d,k)->{
            JSONObject a=args("layer_id",l.id(),"visible",visible.isChecked(),"index",count==1?1:order.getSelectedItemPosition()+1,
                "x",x.getProgress()==x0?l.x():x.getProgress()/100d,"y",y.getProgress()==y0?l.y():y.getProgress()/100d,
                "scale",scale.getProgress()==s0?l.scale():scale.getProgress()/100d,"rotation",rotation.getProgress()==r0?l.rotation():rotation.getProgress(),
                "opacity",opacity.getProgress()==o0?l.opacity():opacity.getProgress()/100d,"blend",PhotoLayer.MODES[blend.getSelectedItemPosition()]);
            work("正在调整图层…",()->{if(ed.version!=version)throw new IllegalStateException("画布已改变，请重试");ed.apply("layer_configure",a);});
        }).create());
    }
    void maskEditor(PhotoLayer layer,int version){
        if(!hasIdleCanvas()||ed.version!=version){toast("画布已改变，请重新打开图层");return;}
        LinearLayout body=line(true);pad(body,20,10,20,10);
        body.addView(label("仅显示当前素材。涂画后立即应用到图层，每笔可在主画布撤销。",13,DIM));
        CheckBox restore=new CheckBox(this);restore.setText("恢复被隐藏的内容");restore.setTextColor(TEXT);restore.setMinHeight(dp(TOUCH));body.addView(restore);
        SeekBar size=option(body,"笔宽（%）",1,35,12),soft=option(body,"柔边（%）",0,100,40);
        final class MaskPad extends View {
            final RectF rect=new RectF();final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            PhotoLayer shown=layer;int expected=version;JSONArray points;Path stroke;
            MaskPad(){super(Main.this);setContentDescription("图层蒙版涂画区");}
            void apply(String mode,JSONArray path){
                if(busy.get())return;
                int v=expected;if(ed.version!=v){toast("画布已更新，请重新打开图层");return;}
                JSONObject a=path==null?args("layer_id",layer.id(),"mode",mode):args("layer_id",layer.id(),"mode",mode,"points",path,"size",size.getProgress()/100d,"softness",soft.getProgress()/100d);
                work("正在调整蒙版…",()->{
                    if(ed.version!=v)throw new IllegalStateException("画布已更新，请重新打开图层");
                    ed.apply("layer_mask",a);
                    int nextVersion=ed.version;
                    for(PhotoLayer next:ed.current.stack().layers())if(next.id()==layer.id())runOnUiThread(()->{shown=next;expected=nextVersion;invalidate();});
                });
            }
            @Override protected void onDraw(Canvas c){
                Bitmap src=shown.source();float k=Math.min(getWidth()/(float)src.getWidth(),getHeight()/(float)src.getHeight());
                float w=src.getWidth()*k,h=src.getHeight()*k;
                rect.set((getWidth()-w)/2,(getHeight()-h)/2,(getWidth()+w)/2,(getHeight()+h)/2);
                c.save();c.clipRect(rect);int tile=dp(9);
                for(int y=0;y*tile<h;y++)for(int x=0;x*tile<w;x++){
                    p.setColor((x+y)%2==0?0xff48504f:0xff323938);
                    c.drawRect(rect.left+x*tile,rect.top+y*tile,rect.left+(x+1)*tile,rect.top+(y+1)*tile,p);
                }
                shown.drawSource(c,rect,Editor.QUALITY);
                if(stroke!=null){p.setStrokeWidth(size.getProgress()*Math.min(w,h)/100);p.setColor(0xaa9bf5ce);p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);c.drawPath(stroke,p);p.setStyle(Paint.Style.FILL);}
                c.restore();
            }
            void point(float x,float y){
                if(points.length()>=2048)return;
                float u=Math.max(0,Math.min(1,(x-rect.left)/rect.width())),v=Math.max(0,Math.min(1,(y-rect.top)/rect.height()));
                points.put(new JSONArray(java.util.Arrays.asList(u,v)));
                float px=rect.left+u*rect.width(),py=rect.top+v*rect.height();
                if(points.length()==1){stroke.moveTo(px,py);stroke.lineTo(px+.01f,py);}else stroke.lineTo(px,py);
            }
            @Override public boolean onTouchEvent(MotionEvent e){
                int action=e.getActionMasked();float x=e.getX(),y=e.getY();
                if(action==MotionEvent.ACTION_DOWN){
                    if(busy.get()||!rect.contains(x,y))return false;
                    getParent().requestDisallowInterceptTouchEvent(true);points=new JSONArray();stroke=new Path();point(x,y);
                }else if(points!=null){
                    if(action==MotionEvent.ACTION_CANCEL||e.getPointerCount()!=1){points=null;stroke=null;}
                    else if(action==MotionEvent.ACTION_MOVE){for(int i=0;i<e.getHistorySize();i++)point(e.getHistoricalX(i),e.getHistoricalY(i));point(x,y);}
                    else if(action==MotionEvent.ACTION_UP){point(x,y);apply(restore.isChecked()?"restore":"hide",points);points=null;stroke=null;performClick();}
                }
                invalidate();return true;
            }
            @Override public boolean performClick(){super.performClick();return true;}
        }
        MaskPad pad=new MaskPad();body.addView(pad,new LinearLayout.LayoutParams(-1,dp(230)));
        body.addView(action("清除蒙版",false,()->pad.apply("clear",null)));
        show(dialog().setTitle("图层 "+layer.id()+" · 蒙版").setView(verticalScroll(body)).setPositiveButton("完成",null).create());
    }
    void cutOptions(){
        int version=ed.version;LinearLayout body=line(true);pad(body,20,10,20,10);
        SeekBar t=option(body,"识别阈值",5,95,50),f=option(body,"边缘羽化",0,100,25);
        body.addView(label("提高阈值可去除残留背景，降低可保留更多主体。重新抠图前请先撤销上次结果。",13,DIM));
        show(dialog().setTitle("精细抠图").setView(verticalScroll(body)).setNegativeButton("取消",null).setPositiveButton("抠图",(d,k)->{
            if(ed.version!=version||!hasIdleCanvas()){toast("画布状态已变更，请重试");return;}
            tool="";pages();op("cutout",args("threshold",t.getProgress()/100d,"feather",f.getProgress()/100d));
        }).create());
    }
    void portrait(){
        int version=ed.version;
        LinearLayout body=line(true);pad(body,18,6,18,6);
        body.addView(label("透明前景直接合成，普通照片自动离线抠图。证件照等比居中靠底，不校验人脸规格。换色前请先撤销。",13,DIM));
        CheckBox force=new CheckBox(this);force.setText("忽略已有透明区域，重新抠图");force.setTextColor(TEXT);body.addView(force);
        AlertDialog d=dialog().setTitle("证件照 · 点底色生成").setView(verticalScroll(body)).setNegativeButton("取消",null).create();
        String[] sizes={"one_inch","two_inch","original"},names={"一寸  295 × 413","二寸  413 × 579","原尺寸换底"};
        for(int i=0;i<sizes.length;i++){
            gap(body,10);body.addView(heading(names[i],14));gap(body,5);String spec=sizes[i];LinearLayout row=line(false);body.addView(row);
            for(int j=0;j<3;j++){
                String color=new String[]{"white","blue","red"}[j];
                TextView btn=action(new String[]{"白","蓝","红"}[j],false,()->{
                    d.dismiss();if(ed.version!=version||!hasIdleCanvas()){toast("画布状态已变更，请重试");return;}
                    tool="";pages();op("id_photo",args("size",spec,"color",color,"source",force.isChecked()?"segment":"auto"));
                });
                GradientDrawable swatch=Ui.shape(this,new int[]{Color.WHITE,0xff438edb,0xffd62832}[j],10,INPUT_EDGE);swatch.setSize(dp(17),dp(17));
                btn.setCompoundDrawablesRelativeWithIntrinsicBounds(swatch,null,null,null);btn.setCompoundDrawablePadding(dp(5));append(row,btn,j==0?0:6,1);
            }
        }
        show(d);
    }
    interface Choose<T>{void get(T v);}
    AlertDialog.Builder dialog(){return new AlertDialog.Builder(this,R.style.LumaDialog);}
    AlertDialog show(AlertDialog d){d.show();for(int which:new int[]{-1,-2,-3}){Button b=d.getButton(which);if(b!=null)b.setMinHeight(dp(TOUCH));}return d;}
    LinearLayout section(String title,String description){
        LinearLayout l=line(true);pad(l,16,13,16,13);l.setBackground(Ui.shape(this,INFRA,14,LINE));
        l.addView(heading(title,15));if(description!=null){gap(l,4);TextView desc=label(description,13,DIM);desc.setLineSpacing(0,1.22f);l.addView(desc);}return l;
    }
    ScrollView verticalScroll(View content){ScrollView s=new ScrollView(this);s.setFillViewport(false);s.addView(content);return s;}
    void selectionPresets(){
        show(dialog().setTitle("快捷范围").setItems(new String[]{"中央","上半部","下半部","左半部","右半部"},(d,pos)->{
            if(!tool.equals("selection")||stage.selectionVersion!=ed.version)return;
            stage.crop=switch(pos){
                case 1 -> new RectF(0,0,1,.5f);case 2 -> new RectF(0,.5f,1,1);
                case 3 -> new RectF(0,0,.5f,1);case 4 -> new RectF(.5f,0,1,1);
                default -> new RectF(.25f,.25f,.75f,.75f);
            };stage.invalidate();
        }).create());
    }
    void wandAdjust(float u,float v){
        if(stage.selectionVersion!=ed.version||!hasIdleCanvas())return;
        Bitmap original=ed.image();
        int x=Math.min(original.getWidth()-1,(int)(u*original.getWidth()));
        int y=Math.min(original.getHeight()-1,(int)(v*original.getHeight()));
        if(Color.alpha(original.getPixel(x,y))==0){toast("请点选非透明区域");return;}
        class Preview implements ColorPreview {
            Wand mask;int last=-1;boolean connected;
            public Bitmap render(Bitmap source,String key,int[] values,JSONObject a)throws JSONException{
                boolean mode=a.getBoolean("contiguous");
                if(mask==null||last!=values[1]||connected!=mode){
                    mask=null;mask=new Wand(original,a);last=values[1];connected=mode;
                }
                return mask.render(source,a,true);
            }
        }
        colorControls("魔棒调色","wand_adjust",new String[]{"亮度","曝光","对比","饱和","色温"},
            new String[]{"brightness","exposure","contrast","saturation","temperature"},
            new String[]{"强度","颜色容差","羽化（%）"},new int[]{-100,0,0},new int[]{100,255,50},new int[]{0,32,0},
            "调节项目","强度为 0 时，绿色标出选区。调节强度查看效果，取消可重新取色。",
            (key,a)->args("x",(x+.5)/original.getWidth(),"y",(y+.5)/original.getHeight(),"key",key,"value",a[0],"tolerance",a[1],"feather",a[2]/100d),new Preview());
    }
    void localAdjust(){
        if(stage.selectionVersion!=ed.version)return;
        boolean lasso=stage.lassoMode;
        JSONArray points=stage.polygon;
        if(lasso&&points==null){toast("请先沿轮廓圈出选区");return;}
        if(!lasso&&stage.crop==null)return;
        RectF q=lasso?null:new RectF(stage.crop);
        String operation=lasso?"lasso_adjust":"local_adjust";
        colorControls(lasso?"套索调色":"局部调色",operation,new String[]{"亮度","曝光","对比","饱和","色温"},
            new String[]{"brightness","exposure","contrast","saturation","temperature"},
            new String[]{"强度","羽化（%）"},new int[]{-100,0},new int[]{100,50},new int[]{0,8},
            "调节项目","只修改选区内像素。羽化让效果向选区边缘逐渐减弱。",
            (key,v)->lasso?args("key",key,"value",v[0],"feather",v[1]/100d,"points",points):
                args("key",key,"value",v[0],"feather",v[1]/100d,"x",q.left,"y",q.top,
                "width",(double)q.right-q.left,"height",(double)q.bottom-q.top),
            (b,c,v,a)->Studio.patch(b,operation,a));
    }
    interface ColorPreview { Bitmap render(Bitmap source,String channel,int[] values,JSONObject a)throws JSONException; }
    void curve(){
        colorControls("RGB 曲线","curve",new String[]{"RGB 全通道","红色通道","绿色通道","蓝色通道"},
            new String[]{"rgb","red","green","blue"},new String[]{"暗部","中间调","亮部"},
            new String[]{"shadows","midtones","highlights"},new int[]{0,0,0},new int[]{255,255,255},new int[]{64,128,192},
            (b,c,v,a)->Effects.curve(b,c,v[0],v[1],v[2]));
    }
    void hsl(){
        colorControls("HSL 分色","hsl",new String[]{"红色","黄色","绿色","青色","蓝色","洋红"},
            Hsl.BANDS,new String[]{"色相","饱和","明度"},new String[]{"hue","saturation","lightness"},
            new int[]{-180,-100,-100},new int[]{180,100,100},new int[]{0,0,0},(b,c,v,a)->Effects.hsl(b,c,v[0],v[1],v[2]));
    }
    void colorControls(String title,String operation,String[] names,String[] channels,String[] labels,
            String[] keys,int[] min,int[] max,int[] initial,ColorPreview effect){
        colorControls(title,operation,names,channels,labels,min,max,initial,"调节通道",
            "同一组数值会预览到所选通道，点应用后才会修改画布。",(channel,v)->{
                JSONObject a=args("channel",channel);
                try{for(int i=0;i<v.length;i++)a.put(keys[i],v[i]);}catch(JSONException e){throw new IllegalStateException(e);}
                return a;
            },effect);
    }
    void colorControls(String title,String operation,String[] names,String[] channels,String[] labels,
            int[] min,int[] max,int[] initial,String pickerLabel,String help,
            java.util.function.BiFunction<String,int[],JSONObject> params,ColorPreview effect){
        if(!hasIdleCanvas())return;
        Bitmap full=ed.image();int version=ed.version;
        float k=Math.min(1f,360f/Math.max(full.getWidth(),full.getHeight()));
        Bitmap source=Bitmap.createScaledBitmap(full,Math.max(1,Math.round(k*full.getWidth())),Math.max(1,Math.round(k*full.getHeight())),true);
        LinearLayout body=line(true);pad(body,20,4,20,8);
        ImageView preview=new ImageView(this);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setContentDescription("效果预览");preview.setBackground(Ui.shape(this,CANVAS,10,LINE));
        preview.setImageBitmap(source);body.addView(preview,new LinearLayout.LayoutParams(-1,dp(136)));
        Spinner picker=new Spinner(this);picker.setContentDescription(pickerLabel);
        ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);picker.setAdapter(adapter);
        body.addView(picker,new LinearLayout.LayoutParams(-1,dp(TOUCH)));
        boolean wand=operation.equals("wand_adjust");
        CheckBox connected=new CheckBox(this);
        if(wand){
            connected.setText("仅相连区域");connected.setChecked(true);connected.setTextColor(TEXT);
            connected.setMinHeight(dp(TOUCH));body.addView(connected);
        }
        java.util.function.BiFunction<String,int[],JSONObject> arguments=(key,v)->{
            JSONObject a=params.apply(key,v);
            if(wand)try{a.put("contiguous",connected.isChecked());}catch(JSONException e){throw new IllegalStateException(e);}
            return a;
        };
        final SeekBar[] sliders=new SeekBar[labels.length];
        final TextView[] readings=new TextView[labels.length];
        for(int i=0;i<labels.length;i++){
            SeekBar bar=sliders[i]=new SeekBar(this);bar.setId(View.generateViewId());bar.setMax(max[i]-min[i]);
            bar.setProgress(initial[i]-min[i]);bar.setKeyProgressIncrement(1);
            bar.setProgressTintList(ColorStateList.valueOf(MINT));bar.setThumbTintList(ColorStateList.valueOf(MINT));
            bar.setContentDescription(labels[i]);state(bar,""+initial[i]);
            TextView caption=readings[i]=label(labels[i]+" · "+initial[i],13,DIM);caption.setLabelFor(bar.getId());
            body.addView(caption);body.addView(bar,new LinearLayout.LayoutParams(-1,dp(TOUCH)));
        }
        TextView hint=label(help,13,DIM);body.addView(hint);
        final java.util.function.Supplier<int[]> read=()->{
            int[] v=new int[labels.length];for(int i=0;i<v.length;i++)v[i]=sliders[i].getProgress()+min[i];return v;
        };
        AlertDialog d=dialog().setTitle(title).setView(verticalScroll(body)).setNegativeButton("取消",null)
            .setNeutralButton("重置",null).setPositiveButton("应用",(dialog,which)->{
                if(ed.version!=version){toast("画布已更新，请重新调节");return;}
                int[] v=read.get();if(java.util.Arrays.equals(v,initial)||(wand&&v[0]==0))return;
                int chosen=picker.getSelectedItemPosition();if(chosen<0)return;
                JSONObject a=arguments.apply(channels[chosen],v);
                work(PreviewController.label(operation)+"…",()->{
                    if(ed.version!=version)throw new IllegalStateException("画布已更新，请重新调节");
                    ed.apply(operation,a);
                });
            }).create();
        final class Render implements Runnable {
            volatile int revision;
            public void run(){
                if(!d.isShowing()||picker.getSelectedItemPosition()<0)return;
                int ticket=revision;String channel=channels[picker.getSelectedItemPosition()];int[] v=read.get();
                JSONObject request=arguments.apply(channel,v);
                worker.execute(()->{
                    if(ticket!=revision)return;
                    try{
                        Bitmap b=effect.render(source,channel,v,request);
                        runOnUiThread(()->{if(d.isShowing()&&ticket==revision){preview.setImageBitmap(b);hint.setText(help);}else if(b!=source)b.recycle();});
                    }catch(Exception|OutOfMemoryError ignored){runOnUiThread(()->{if(d.isShowing()&&ticket==revision)hint.setText("暂时无法预览。仍可应用到画布。");});}
                });
            }
            void queue(){revision++;body.removeCallbacks(this);body.postDelayed(this,100);}
        }
        Render render=new Render();
        for(int i=0;i<labels.length;i++){
            int j=i;
            sliders[i].setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar b,int p,boolean user){int v=p+min[j];readings[j].setText(labels[j]+" · "+v);state(b,""+v);render.queue();}
                public void onStartTrackingTouch(SeekBar b){}
                public void onStopTrackingTouch(SeekBar b){}
            });
        }
        if(wand)connected.setOnCheckedChangeListener((box,on)->render.queue());
        Runnable reset=()->{if(wand)connected.setChecked(true);for(int i=0;i<labels.length;i++)sliders[i].setProgress(initial[i]-min[i]);};
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> p,View v,int pos,long id){render.queue();}
            public void onNothingSelected(AdapterView<?> p){}
        });
        d.setOnDismissListener(v->{render.revision++;body.removeCallbacks(render);});
        show(d).getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->reset.run());
    }
    void precise(SeekBar slider,String name,int low,int high){
        LinearLayout body=line(true);pad(body,20,8,20,8);
        EditText input=new EditText(this);input.setSingleLine();input.setTextColor(TEXT);input.setMinHeight(dp(TOUCH));
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|(low<0?android.text.InputType.TYPE_NUMBER_FLAG_SIGNED:0));
        input.setText(String.valueOf(slider.getProgress()+low));input.setSelectAllOnFocus(true);
        input.setBackground(Ui.shape(this,INFRA,12,INPUT_EDGE));pad(input,12,6,12,6);body.addView(input);
        String range="请输入 "+low+" 至 "+high+" 的整数";input.setContentDescription(name+"，"+range);body.addView(label(range,13,DIM));
        AlertDialog d=show(dialog().setTitle(name).setView(body).setNegativeButton("取消",null).setPositiveButton("确定",null).create());
        d.getButton(-1).setOnClickListener(v->{
            try{int n=Integer.parseInt(input.getText().toString());if(n<low||n>high)throw new NumberFormatException();slider.setProgress(n-low);d.dismiss();}
            catch(NumberFormatException e){input.setError(range);}
        });
        input.requestFocus();input.selectAll();
    }
    void slider(String name,int low,int high,int initial,boolean filter,String key){
        if(!hasIdleCanvas())return;
        Bitmap original=ed.image();int version=ed.version;
        LinearLayout l=line(true);pad(l,20,4,20,8);
        ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.FIT_CENTER);image.setContentDescription("效果预览");
        image.setBackground(Ui.shape(this,CANVAS,10,LINE));image.setClipToOutline(true);image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        float k=Math.min(1f,360f/Math.max(original.getWidth(),original.getHeight()));
        Bitmap source=Bitmap.createScaledBitmap(original,Math.max(1,Math.round(k*original.getWidth())),Math.max(1,Math.round(k*original.getHeight())),true);
        image.setImageBitmap(source);l.addView(image,new LinearLayout.LayoutParams(-1,dp(getResources().getConfiguration().screenHeightDp<530?104:168)));gap(l,10);

        SeekBar slider=new SeekBar(this);slider.setMax(high-low);slider.setProgress(initial-low);slider.setKeyProgressIncrement(1);
        slider.setProgressTintList(ColorStateList.valueOf(MINT));slider.setProgressBackgroundTintList(ColorStateList.valueOf(INPUT_EDGE));slider.setThumbTintList(ColorStateList.valueOf(MINT));
        LinearLayout values=line(false);
        TextView val=action(""+initial,false,()->precise(slider,name,low,high));
        val.setTextSize(18);val.setTextColor(MINT);val.setFontFeatureSettings("tnum");val.setTooltipText("输入数值");
        append(values,action("−",null,"减一",false,()->slider.incrementProgressBy(-1)),0,0);
        append(values,val,6,1);append(values,action("+",null,"加一",false,()->slider.incrementProgressBy(1)),6,0);
        append(values,action("归零",false,()->slider.setProgress(-low)),6,0);l.addView(values);
        l.addView(label("点数字输入，双击滑杆归零",12,DIM));
        boolean[] doubleTapFlag={false};
        android.view.GestureDetector taps=new android.view.GestureDetector(this,new android.view.GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){return true;}
            public boolean onDoubleTap(MotionEvent e){doubleTapFlag[0]=true;slider.setProgress(-low);return true;}
        });
        slider.setOnTouchListener(new View.OnTouchListener(){
            boolean reset;
            public boolean onTouch(View v,MotionEvent e){
                if(e.getActionMasked()==MotionEvent.ACTION_DOWN)reset=false;
                if(taps.onTouchEvent(e)&&e.getActionMasked()==MotionEvent.ACTION_DOWN&&doubleTapFlag[0])reset=true;
                doubleTapFlag[0]=false;return reset;
            }
        });
        slider.setContentDescription(name+"，数值范围 "+low+" 至 "+high);l.addView(slider,new LinearLayout.LayoutParams(-1,dp(TOUCH)));
        TextView hint=label("预览为缩略图，应用后才会修改画布。",13,DIM);l.addView(hint);
        AlertDialog d=dialog().setTitle(name).setView(verticalScroll(l)).setNegativeButton("取消",null).setPositiveButton("应用",(v,w)->{
            if(ed.version!=version){toast("画布已更新，请重新调节");return;}int value=slider.getProgress()+low;
            if(value!=0)op(filter?"filter":"adjust",args("key",key,filter?"strength":"value",value));
        }).create();
        final class Render implements Runnable{
            volatile int revision;
            public void run(){int ticket=revision;int v=slider.getProgress()+low;
                if(!d.isShowing())return;
                worker.execute(()->{if(ticket!=revision)return;try{
                    Bitmap out=v==0?source:filter?Effects.filter(source,key,v):Effects.adjust(source,key,v);
                    runOnUiThread(()->{if(d.isShowing()&&revision==ticket){image.setImageBitmap(out);hint.setText("预览为缩略图，应用后才会修改画布。");}else if(out!=source)out.recycle();});
                }catch(Exception|OutOfMemoryError ignored){runOnUiThread(()->{if(d.isShowing()&&revision==ticket)hint.setText("暂时无法预览。仍可应用到画布。");});}});
            }
        }
        Render render=new Render();
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onProgressChanged(SeekBar b,int v,boolean user){val.setText(""+(v+low));if(Build.VERSION.SDK_INT>=30)b.setStateDescription(""+(v+low));render.revision++;slider.removeCallbacks(render);slider.postDelayed(render,100);}
            @Override public void onStartTrackingTouch(SeekBar b){}
            @Override public void onStopTrackingTouch(SeekBar b){}
        });
        d.setOnDismissListener(v->{render.revision++;slider.removeCallbacks(render);});show(d);render.run();
    }
    void color(String name,Choose<String> use){
        String[] names={"白","黑","浅蓝","薄荷绿","暖杏","粉"};
        String[] values={"#FFFFFF","#141414","#A9D9F6","#9BF5CE","#F8D3A5","#F6BCCC"};
        LinearLayout l=line(true);pad(l,20,6,20,6);
        AlertDialog dialog=dialog().setTitle(name).setView(verticalScroll(l)).setNegativeButton("取消",null).create();
        for(int i=0;i<values.length;i+=2){LinearLayout row=line(false);
            for(int j=i;j<i+2;j++){
                String value=values[j];TextView b=action(names[j],false,()->{dialog.dismiss();use.get(value);});
                GradientDrawable swatch=Ui.shape(this,Color.parseColor(value),11,INPUT_EDGE);swatch.setSize(dp(21),dp(21));
                b.setCompoundDrawablesRelativeWithIntrinsicBounds(swatch,null,null,null);b.setCompoundDrawablePadding(dp(4));append(row,b,j==i?0:8,1);
            }
            l.addView(row);gap(l,8);
        }
        l.addView(action("自定义色值",false,()->{dialog.dismiss();input(name,"#FFFFFF","输入 #RRGGBB 或 #AARRGGBB",v->{Editor.color(args("x",v),"x",0);use.get(v);});}));show(dialog);
    }
    void input(String title,String init,String instruction,Choose<String> use){
        EditText t=new EditText(this);t.setId(View.generateViewId());t.setText(init);t.setHintTextColor(DIM);t.setTextColor(TEXT);t.setTextSize(16);t.setSelectAllOnFocus(true);
        t.setMinHeight(dp(TOUCH));t.setBackground(Ui.shape(this,INFRA,12,INPUT_EDGE));pad(t,12,10,12,10);
        LinearLayout l=line(true);pad(l,20,4,20,4);TextView caption=label(instruction,14,DIM);caption.setLabelFor(t.getId());l.addView(caption);gap(l,10);l.addView(t);
        AlertDialog d=dialog().setTitle(title).setView(verticalScroll(l)).setNegativeButton("取消",null).setPositiveButton("应用",null).create();
        t.requestFocus();d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);show(d);
        d.getButton(-1).setOnClickListener(v->{try{use.get(t.getText().toString().trim());d.dismiss();}catch(IllegalArgumentException e){t.setError(e.getMessage());t.requestFocus();}});
    }
    void text(){input("添加文字","","输入 1–200 字，应用后在画布上点按定位。",s->{
        if(s.isEmpty()||s.length()>200)throw new IllegalArgumentException("请输入 1–200 字");tool="text";stage.caption=s;pages();refresh();});}
    void applyGeometry(int version,String operation,JSONObject parameters){
        if(!hasIdleCanvas())return;
        if(ed.version!=version){toast("画布已更新，请重新调整");return;}
        work(PreviewController.label(operation)+"…",()->{
            if(ed.version!=version)throw new IllegalStateException("画布已更新，请重新调整");
            ed.apply(operation,parameters);
            runOnUiThread(()->{tool="";stage.reset();pages();refresh();});
        });
    }
    void resize(){Bitmap b=ed.image();input("调整尺寸",b.getWidth()+" × "+b.getHeight(),"宽度 × 高度（像素）。单边最多 4096，总计不超过 1200 万像素。",s->{
        String[] parts=s.split("\\s*[xX×*,， ]\\s*");int w,h;
        try{if(parts.length!=2)throw new NumberFormatException();w=Integer.parseInt(parts[0]);h=Integer.parseInt(parts[1]);}
        catch(NumberFormatException e){throw new IllegalArgumentException("请输入宽度 × 高度，如 1080 × 1440");}
        if(w<1||h<1||w>4096||h>4096||(long)w*h>12_000_000)throw new IllegalArgumentException("请使用 1–4096 的宽高，总计不超过 1200 万像素");
        op("resize",args("width",w,"height",h));
    });}
    void export(){
        if(!hasIdleCanvas())return;
        show(dialog().setTitle("导出与保存").setItems(new String[]{"PNG · 保留透明背景","JPG · 高画质，透明处填白","保存工程 · .luma"},(d,i)->{
            if(i==2){
                show(dialog().setTitle("保存可编辑工程").setMessage("包含原图、隐藏图层、蒙版和抠图恢复数据，不包含撤销历史。仅分享成品请导出 PNG 或 JPG。")
                    .setNegativeButton("取消",null).setPositiveButton("选择保存位置",(dlg,k)->projectPicker(true)).create());return;
            }
            work("正在导出…",()->{
            Uri u=ed.export(i==0?"png":"jpg",95);
            runOnUiThread(()->{if(isDestroyed()||isFinishing())return;
                show(dialog().setTitle("已保存到相册").setMessage("Pictures / LumaStudio").setNegativeButton("完成",null).setPositiveButton("分享",(dd,w)->{
                    Intent share=new Intent(Intent.ACTION_SEND).setType(i==0?"image/png":"image/jpeg").putExtra(Intent.EXTRA_STREAM,u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(share,"分享图片"));
                }).create());
            });
        });}).setNegativeButton("取消",null).create());
    }
    void mcp(){
        if(session.starting){toast("正在启动 MCP…");return;}
        String key=session.token;
        if(session.server==null||key==null){
            show(dialog().setTitle("开启 MCP 协作？").setMessage("服务仅在本机运行。持有密钥的 Agent 可导入图片、查看和修改画布、保存成品。使用外部模型时，Agent 可能把图片发给模型提供商。\n\n开启后，可在通知栏查看进度或停止服务。悬浮预览需要另行授权。")
                .setNegativeButton("取消",null).setPositiveButton("开启",(d,i)->{
                    if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                        requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},44);
                    else startMcp();
                }).create());return;
        }
        if(mcpPanel!=null&&mcpPanel.isShowing())return;
        LinearLayout content=line(true);pad(content,18,6,18,8);
        TextView note=label("可以在悬浮窗或服务通知里点「选图」，导入后回到 Agent 下指令。已有编辑时，需确认后才会替换画布。",14,DIM);note.setLineSpacing(0,1.22f);content.addView(note);gap(content,16);
        LinearLayout connection=section("连接本机 Agent","在 Agent 的 MCP 设置里填写以下信息。只向可信的 Agent 提供密钥。");
        copyEntry(connection,"服务器地址",Bridge.URL,"复制地址",false);gap(connection,12);rule(connection);
        copyEntry(connection,"Bearer 密钥","••••••••  "+key.substring(Math.max(0,key.length()-4)),"复制密钥",true);content.addView(connection);gap(content,14);
        PreviewController p=session.preview;
        LinearLayout preview=section("悬浮预览",p.enabled()?"在其他应用上方选图、看进度和成品。轻点标题收起，拖动标题或小按钮可移动。":"开启后可在其他应用上方选图、看进度和成品。请按系统提示授权映简。");
        gap(preview,12);preview.addView(action(p.enabled()?"关闭悬浮预览":"开启悬浮预览",!p.enabled(),this::togglePreview));gap(preview,8);
        preview.addView(action("应用内试看",false,this::demoPreview));
        if(p.enabled()){
            CheckBox pin=new CheckBox(this);pin.setText("待机显示映简按钮 · 点击展开，拖动移位");pin.setTextSize(14);pin.setTextColor(TEXT);pin.setChecked(p.pinned());pin.setMinHeight(dp(TOUCH));
            pin.setOnCheckedChangeListener((v,on)->p.configure(true,on));preview.addView(pin);
        }
        content.addView(preview);gap(content,14);
        LinearLayout system=section("后台运行","切回 Agent 后若连接超时，请在系统设置中允许映简后台活动。");
        if(!getSystemService(NotificationManager.class).areNotificationsEnabled()){gap(system,8);system.addView(label("通知已关闭，服务仍会在后台运行。",13,DIM));}
        gap(system,12);system.addView(action("打开系统应用设置",false,()->{
            try{startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.fromParts("package",getPackageName(),null)));}
            catch(ActivityNotFoundException e){toast("请在系统设置中找到映简的耗电管理");}
        }));content.addView(system);
        mcpPanel=show(dialog().setTitle("MCP 协作 · 运行中").setView(verticalScroll(content))
            .setNegativeButton("停止服务",(d,i)->McpForeground.stop(this)).setPositiveButton("完成",null).create());
    }
    void copyEntry(LinearLayout body,String title,String value,String button,boolean secret){
        gap(body,12);body.addView(label(title,13,DIM));TextView line=label(value,14,TEXT);line.setTextDirection(View.TEXT_DIRECTION_LTR);line.setTypeface(Typeface.MONOSPACE);line.setTextIsSelectable(!secret);body.addView(line);gap(body,8);
        body.addView(action(button,false,()->{
            String current=secret?session.token:Bridge.URL;if(current==null){toast("MCP 已关闭");return;}
            ClipData clip=ClipData.newPlainText(title,current);
            if(secret){PersistableBundle meta=new PersistableBundle();meta.putBoolean("android.content.extra.IS_SENSITIVE",true);clip.getDescription().setExtras(meta);}
            getSystemService(ClipboardManager.class).setPrimaryClip(clip);
            if(Build.VERSION.SDK_INT<33)toast(secret?"已复制密钥":"已复制地址");
        }));
    }
    @Override public void onRequestPermissionsResult(int req,String[] perms,int[] grants){super.onRequestPermissionsResult(req,perms,grants);if(req==44){if(grants.length==0||grants[0]!=android.content.pm.PackageManager.PERMISSION_GRANTED)toast("通知未授权：服务会运行，通知可能不显示");startMcp();}}
    void startMcp(){session.starting=true;showMcpWhenStarted=true;refresh();McpForeground.start(this);}
    final class Stage extends View {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG); final RectF imageRect=new RectF();
        boolean comparing, pinching, lassoMode, wandMode; RectF crop; JSONArray pending,polygon,drawing; String caption; Path trail; float sx,sy,ox,oy,z=1,dx,dy; int lastW,lastH,selectionVersion; final ScaleGestureDetector pinch;
        int sampleVersion=-1;
        float sampleU,sampleV;
        boolean sampled(){return sampleVersion==ed.version;}
        void clearSample(){sampleVersion=-1;pending=null;trail=null;invalidate();}
        void sample(float u,float v,int version){sampleU=u;sampleV=v;sampleVersion=version;refresh();}
        String stampHint(){
            if(!sampled())return "点按照片，选择要复制的纹理";
            return ed.current.stack()!=null?"涂画会合并图层，可撤销":"在目标处涂画 · 每笔从十字处取样";
        }
        void stamp(JSONArray path,int expected){
            if(!sampled()||expected!=ed.version){toast("请重新取样");return;}
            JSONObject a=args("sx",sampleU,"sy",sampleV,"points",path,"size",stampWidth/100d,"softness",stampSoftness/100d,"opacity",stampOpacity/100d);
            work("正在仿制…",()->{
                if(expected!=ed.version)throw new IllegalStateException("画布已更新，请重新取样");
                ed.apply("clone_stamp",a);int version=ed.version;
                runOnUiThread(()->{
                    if(stamping()&&sampleVersion==expected&&ed.version==version){
                        sampleVersion=version;
                        if(version==expected)toast("没有可见变化，请换个取样点或目标位置");
                        refresh();
                    }
                });
            });
        }
        Stage(){super(Main.this);setContentDescription("照片画布");pinch=new ScaleGestureDetector(Main.this,new ScaleGestureDetector.SimpleOnScaleGestureListener(){@Override public boolean onScale(ScaleGestureDetector d){z=Math.max(1,Math.min(5,z*d.getScaleFactor()));if(z==1){dx=0;dy=0;}invalidate();return true;}});}
        void fit(){z=1;dx=dy=0;invalidate();}
        void reset(){clearSample();comparing=false;pinching=false;crop=null;polygon=drawing=null;pending=null;trail=null;caption=null;imageRect.setEmpty();lastW=lastH=0;fit();}
        @Override protected void onDraw(Canvas c){super.onDraw(c);Editor.Frame f=ed.current;if(f==null)return;Bitmap b=comparing?ed.original:f.image();if(b==null)return;
            int w=b.getWidth(),h=b.getHeight();if(!comparing&&(lastW!=w||lastH!=h)){lastW=w;lastH=h;z=1;dx=dy=0;}
            float k=Math.min(Math.max(1,getWidth()-dp(26))/(float)w,Math.max(1,getHeight()-dp(20))/(float)h)*z;
            float px=(getWidth()-w*k)/2+dx,py=(getHeight()-h*k)/2+dy;imageRect.set(px,py,px+w*k,py+h*k);
            c.save();c.clipRect(imageRect);int tile=dp(11);int startX=Math.max(0,(int)Math.floor(-imageRect.left/tile)),startY=Math.max(0,(int)Math.floor(-imageRect.top/tile));int nx=Math.min((int)Math.ceil(imageRect.width()/tile),(int)Math.ceil((getWidth()-imageRect.left)/tile)),ny=Math.min((int)Math.ceil(imageRect.height()/tile),(int)Math.ceil((getHeight()-imageRect.top)/tile));p.setStyle(Paint.Style.FILL);
            for(int j=startY;j<ny;j++)for(int i=startX;i<nx;i++){p.setColor((i+j)%2==0?0xff48504f:0xff323938);float x=px+i*tile,y=py+j*tile;c.drawRect(x,y,x+tile,y+tile,p);}
            p.setColor(Color.WHITE);c.drawBitmap(b,null,imageRect,p);
            if(!comparing&&stamping())drawStamp(c,b);
            else if(!comparing&&trail!=null&&tool.equals("brush")){p.setStrokeWidth((float)size*Math.min(imageRect.width(),imageRect.height()));p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);p.setColor(brush.equals("draw")?Color.parseColor(tint):0xaa9bf5ce);c.drawPath(trail,p);p.setStyle(Paint.Style.FILL);}
            if(!comparing&&crop!=null&&(tool.equals("crop")||(tool.equals("selection")&&!lassoMode&&!wandMode))){float l=px+crop.left*imageRect.width(),r=px+crop.right*imageRect.width(),t=py+crop.top*imageRect.height(),bt=py+crop.bottom*imageRect.height();p.setColor(0x99101314);c.drawRect(px,py,imageRect.right,t,p);c.drawRect(px,bt,imageRect.right,imageRect.bottom,p);c.drawRect(px,t,l,bt,p);c.drawRect(r,t,imageRect.right,bt,p);p.setColor(MINT);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(1));c.drawRect(l,t,r,bt,p);p.setColor(0x99ffffff);if(tool.equals("crop"))for(int i=1;i<3;i++){float x=l+(r-l)*i/3,y=t+(bt-t)*i/3;c.drawLine(x,t,x,bt,p);c.drawLine(l,y,r,y,p);}p.setStyle(Paint.Style.FILL);}
            if(!comparing&&tool.equals("selection")&&lassoMode)drawLasso(c);
            p.setColor(0x26ffffff);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(1));
            c.drawRect(imageRect.left+.5f,imageRect.top+.5f,imageRect.right-.5f,imageRect.bottom-.5f,p);p.setStyle(Paint.Style.FILL);
            c.restore();
        }
        void aspect(String ratio){Bitmap b=ed.image();String[] parts=ratio.split(":");float k=Float.parseFloat(parts[0])/Float.parseFloat(parts[1])*b.getHeight()/b.getWidth();float w=Math.min(.98f,.98f*k),h=w/k;crop=new RectF((1-w)/2,(1-h)/2,(1+w)/2,(1+h)/2);invalidate();}
        // Draw the sampled texture in screen space. Soft edges are computed at full resolution on release.
        void drawStamp(Canvas c,Bitmap bitmap){
            if(!sampled()&&pending==null)return;
            float w=imageRect.width(),h=imageRect.height(),r=stampWidth*.005f*Math.min(w,h);
            float u=sampleU,v=sampleV;
            if(pending!=null){
                JSONArray last=pending.optJSONArray(pending.length()-1);
                float x=(float)last.optDouble(0),y=(float)last.optDouble(1);
                if(!sampled()){u=x;v=y;}
                else {
                    u+=x-sx;v+=y-sy;
                    RectF source=new RectF(imageRect);source.offset((sx-sampleU)*w,(sy-sampleV)*h);
                    Matrix m=new Matrix();m.setRectToRect(new RectF(0,0,bitmap.getWidth(),bitmap.getHeight()),source,Matrix.ScaleToFit.FILL);
                    BitmapShader texture=new BitmapShader(bitmap,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);texture.setLocalMatrix(m);
                    Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);pen.setShader(texture);
                    pen.setStyle(Paint.Style.STROKE);pen.setStrokeWidth(2*r);pen.setStrokeCap(Paint.Cap.ROUND);pen.setStrokeJoin(Paint.Join.ROUND);
                    pen.setAlpha(Math.round(stampOpacity*2.55f));c.save();c.clipRect(source);c.drawPath(trail,pen);c.restore();
                    pen.setShader(null);pen.setColor(TEXT);pen.setStrokeWidth(dp(1));
                    c.drawCircle(imageRect.left+x*w,imageRect.top+y*h,r,pen);
                }
            }
            float cx=imageRect.left+u*w,cy=imageRect.top+v*h,d=dp(7);
            p.setStyle(Paint.Style.STROKE);
            for(int pass=0;pass<2;pass++){
                p.setColor(pass==0?CANVAS:MINT);p.setStrokeWidth(dp(pass==0?3:1));
                c.drawCircle(cx,cy,r,p);c.drawLine(cx-d,cy,cx+d,cy,p);c.drawLine(cx,cy-d,cx,cy+d,p);
            }
            p.setStyle(Paint.Style.FILL);
        }
        void drawLasso(Canvas c){
            JSONArray points=drawing!=null?drawing:polygon;
            if(points==null||points.length()<2)return;
            Path outline=new Path();outline.setFillType(Path.FillType.EVEN_ODD);
            for(int i=0;i<points.length();i++){
                JSONArray pt=points.optJSONArray(i);
                float x=imageRect.left+(float)pt.optDouble(0)*imageRect.width();
                float y=imageRect.top+(float)pt.optDouble(1)*imageRect.height();
                if(i==0)outline.moveTo(x,y);else outline.lineTo(x,y);
            }
            if(drawing==null){outline.close();p.setColor(0x339bf5ce);c.drawPath(outline,p);}
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(2));p.setColor(MINT);c.drawPath(outline,p);p.setStyle(Paint.Style.FILL);
        }
        void lassoPoint(float u,float v){
            int n=drawing.length();
            if(n>0){JSONArray prev=drawing.optJSONArray(n-1);
                if(Math.hypot((u-prev.optDouble(0))*imageRect.width(),(v-prev.optDouble(1))*imageRect.height())<dp(2))return;
            }
            if(n==SelectionMask.LIMIT){
                JSONArray reduced=new JSONArray();for(int i=0;i<n;i+=2)reduced.put(drawing.optJSONArray(i));
                drawing=reduced;
            }
            drawing.put(new JSONArray(java.util.Arrays.asList(u,v)));
        }
        void dragBox(float u,float v){
            if(Math.abs(u-sx)>.02&&Math.abs(v-sy)>.02)
                crop=new RectF(Math.min(u,sx),Math.min(v,sy),Math.max(u,sx),Math.max(v,sy));
        }
        void addPoint(float u,float v){
            if(brush.equals("line")){
                pending=new JSONArray().put(new JSONArray(java.util.Arrays.asList(sx,sy)));
                trail.rewind();trail.moveTo(imageRect.left+sx*imageRect.width(),imageRect.top+sy*imageRect.height());
            }
            if(pending.length()>=2048){
                if(!stamping())return;
                JSONArray shorter=new JSONArray();for(int i=0;i<2048;i+=2)shorter.put(pending.optJSONArray(i));pending=shorter;
            }
            pending.put(new JSONArray(java.util.Arrays.asList(u,v)));
            trail.lineTo(imageRect.left+u*imageRect.width(),imageRect.top+v*imageRect.height());
        }
        void commitPen(float u,float v){
            if(u!=sx||v!=sy||pending.length()>1||brush.equals("line"))addPoint(u,v);
            if(stamping()){
                if(!sampled())sample(u,v,brushVersion);else stamp(pending,brushVersion);
                return;
            }
            int expected=brushVersion;
            String operation=switch(brush){case "line","heal" -> "retouch";case "erase","restore" -> "refine_mask";default -> "stroke";};
            JSONObject parameters=args("mode",brush.equals("heal")?"brush":brush,"points",pending,"size",size,operation.equals("refine_mask")?"softness":"color",operation.equals("refine_mask")?softness:tint);
            work(PreviewController.label(operation)+"…",()->{if(expected!=ed.version)throw new IllegalStateException("画布已更新，请重画");ed.apply(operation,parameters);});
        }
        @Override public boolean onTouchEvent(android.view.MotionEvent e){
            if(ed.current==null||busy.get()||comparing)return false;int a=e.getActionMasked();float x=e.getX(),y=e.getY();
            pinch.onTouchEvent(e);if(e.getPointerCount()>1){pinching=true;drawing=null;pending=null;trail=null;invalidate();return true;}if(pinching){if(a==1||a==3)pinching=false;return true;}
            if(imageRect.isEmpty())return false;float u=Math.max(0,Math.min(1,(x-imageRect.left)/imageRect.width())),v=Math.max(0,Math.min(1,(y-imageRect.top)/imageRect.height()));
            if(a==0){if(!imageRect.contains(x,y))return false;sx=u;sy=v;ox=x;oy=y;brushVersion=ed.version;if(tool.equals("selection")&&lassoMode){drawing=new JSONArray();lassoPoint(u,v);}if(tool.equals("brush")){pending=new JSONArray().put(new JSONArray(java.util.Arrays.asList(u,v)));trail=new Path();trail.moveTo(x,y);trail.lineTo(x+.01f,y);}}
            else if(a==2){if(brushVersion!=ed.version){pending=null;trail=null;return true;}if(tool.equals("brush")&&pending!=null&&(stamping()||pending.length()<2048)){addPoint(u,v);}else if(tool.equals("selection")&&lassoMode){if(drawing!=null)lassoPoint(u,v);}else if(tool.equals("crop")||(tool.equals("selection")&&!wandMode)){dragBox(u,v);}else if(tool.isEmpty()&&z>1){dx+=x-ox;dy+=y-oy;dx=Math.max(-imageRect.width()/2,Math.min(imageRect.width()/2,dx));dy=Math.max(-imageRect.height()/2,Math.min(imageRect.height()/2,dy));}ox=x;oy=y;}
            else if(a==1){if(brushVersion==ed.version&&tool.equals("selection")){
                if(wandMode)wandAdjust(u,v);
                else if(lassoMode&&drawing!=null){lassoPoint(u,v);if(drawing.length()>=3)polygon=drawing;}
                else if(!lassoMode)dragBox(u,v);
            }drawing=null;if(brushVersion==ed.version&&tool.equals("brush")&&pending!=null)commitPen(u,v);else if(brushVersion==ed.version&&tool.equals("text")&&caption!=null){String s=caption;caption=null;tool="";pages();op("text",args("text",s,"x",u,"y",v));}pending=null;trail=null;performClick();}else if(a==3){drawing=null;pending=null;trail=null;}
            invalidate();return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
    }
}
