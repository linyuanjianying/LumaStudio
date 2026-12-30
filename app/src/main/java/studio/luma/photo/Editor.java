package studio.luma.photo;

import android.content.Context;
import android.content.ContentValues;
import android.graphics.*;
import android.net.Uri;
import android.provider.MediaStore;
import java.io.*;
import java.util.ArrayDeque;
import org.json.*;

/** Editor state; all mutations run on the same serial worker. */
final class Editor {
    static final String[] ADJ={"brightness","contrast","saturation","temperature","tint","highlights","shadows","exposure","sharpen","blur","smooth","vignette","grain","hue","levels","gamma","bulge","twirl","drop_shadow","whites","blacks","clarity","dehaze","vibrance"};
    static final String[] FILTER={"auto","mono","noir","film","warm","cool","pastel","vintage"};
    static final Paint QUALITY=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    final Context ctx;
    volatile Frame current;
    volatile Bitmap original;
    volatile int version, backward, forward;
    final ArrayDeque<Frame> undo=new ArrayDeque<>(),redo=new ArrayDeque<>();
    final Commons commons=new Commons();
    record Frame(Bitmap image, Bitmap restore,LayerStack stack,Recipe recipe) {
        Frame(Bitmap image,Bitmap restore,LayerStack stack){this(image,restore,stack,Recipe.EMPTY);}
        Frame(Bitmap image,Bitmap restore){this(image,restore,null);}
        PhotoLayer layer(){return stack==null?null:stack.top();}
        long account(java.util.IdentityHashMap<Bitmap,Boolean> seen){
            long bytes=addBytes(seen,image)+addBytes(seen,restore);
            if(stack!=null){bytes+=addBytes(seen,stack.base());for(PhotoLayer l:stack.layers())bytes+=addBytes(seen,l.source())+addBytes(seen,l.mask());}
            return bytes;
        }
        private static long addBytes(java.util.IdentityHashMap<Bitmap,Boolean> seen,Bitmap b){
            return b!=null&&seen.put(b,true)==null?b.getAllocationByteCount():0;
        }
    }
    private int nextLayerId=1;
    void addLayer(Bitmap src,JSONObject a)throws JSONException {
        Bitmap b=image();LayerStack stack=current.stack;
        if(stack==null)stack=new LayerStack(b,java.util.List.of());
        commitLayer(stack.add(PhotoLayer.add(nextLayerId,src).edit(a)));nextLayerId++;
    }
    void commitLayer(LayerStack stack){
        if(stack.equals(current.stack))return;
        boolean empty=stack.layers().isEmpty();
        push(new Frame(empty?stack.base():stack.render(),current.restore,empty?null:stack,current.recipe));
    }
    Presets presets(){return new Presets(ctx.getFilesDir());}
    void applyRecipe(Recipe extra){
        Bitmap b=image();if(extra.empty())return;
        Recipe combined=current.recipe.append(extra);
        Bitmap result=extra.render(b,()->false);
        if(result!=b)push(new Frame(result,current.restore,null,combined));
    }
    Editor(Context ctx){this.ctx=ctx.getApplicationContext();}
    static Bitmap decode(ImageDecoder.Source source) throws IOException {return decode(source,0);}
    static Bitmap decode(ImageDecoder.Source source,int edge) throws IOException {
        return ImageDecoder.decodeBitmap(source,(d,i,s)->{
            SizeProxy z=new SizeProxy(i.getSize().getWidth(),i.getSize().getHeight());
            double k=Math.min(1,Math.min((edge>0?Math.min(4096,edge):4096d)/Math.max(z.w,z.h),Math.sqrt(12_000_000d/((double)z.w*z.h))));
            if(k<1){
                int w=Math.max(1,(int)Math.round(k*z.w)),h=Math.max(1,(int)Math.round(k*z.h));
                if(edge==0||(long)w*h>12_000_000){w=Math.max(1,(int)(k*z.w));h=Math.max(1,(int)(k*z.h));}
                d.setTargetSize(w,h);
            }
            d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
        });
    }
    private record SizeProxy(int w,int h){}
    void open(Bitmap b){original=b;current=new Frame(b,null);undo.clear();redo.clear();changed();}
    void openProject(InputStream input)throws IOException{
        Project.Loaded project=Project.read(input);
        original=project.original();current=project.frame();nextLayerId=Math.max(nextLayerId,project.nextId());
        undo.clear();redo.clear();changed();
    }
    void changed(){backward=undo.size();forward=redo.size();version++;}
    boolean hasEdits(){Frame f=current;return f!=null&&(f.image()!=original||backward>0||forward>0);}
    Bitmap image(){Frame f=current;if(f==null)throw new IllegalStateException("请先导入图片");return f.image;}
    // Reserve headroom for rendering; count only history-exclusive bitmaps against this budget.
    static long historyBudget(long heap){return Math.min(110_000_000L,Math.max(48_000_000L,heap/4));}
    void push(Frame f){
        undo.addLast(current);redo.clear();current=f;
        long used=0;
        var seen=new java.util.IdentityHashMap<Bitmap,Boolean>();
        seen.put(original,true);f.account(seen);
        long budget=historyBudget(Runtime.getRuntime().maxMemory());
        var iter=undo.descendingIterator();int n=0;
        while(iter.hasNext()){
            used+=iter.next().account(seen);
            // Allow the most recent edit up to the old hard limit. Never skip a step.
            if(++n>12||used>110_000_000L||(n>1&&used>budget)){
                iter.remove();while(iter.hasNext()){iter.next();iter.remove();}break;
            }
        }
        changed();
    }
    void move(boolean back){image();var from=back?undo:redo;var to=back?redo:undo;if(from.isEmpty())throw new IllegalStateException(back?"没有可撤销的修改":"没有可重做的修改");to.addLast(current);current=from.removeLast();changed();}
    void apply(String op,JSONObject a) throws Exception {
        if(op.equals("new_canvas")){
            if(current!=null&&!a.optBoolean("replace"))throw new IllegalStateException("当前已有画布，请确认允许替换并清除历史后传 replace=true");
            int w=integer(a,"width",1080,1,4096),h=integer(a,"height",1080,1,4096);
            if((long)w*h>12000000)throw new IllegalArgumentException("超过 1200 万像素");
            int bg=color(a,"color",Color.WHITE);
            Bitmap sheet=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);sheet.eraseColor(bg);open(sheet);return;
        }
        Bitmap b=image(), out;
        Bitmap restore=current.restore;
        switch(op){
            case "preset_apply" -> {
                applyRecipe(presets().get(a.getString("name")).scaled(integer(a,"strength",100,0,100)));return;
            }
            case "layer_duplicate","layer_delete" -> {
                if(current.stack==null)throw new IllegalStateException("请先添加图片图层");
                if(!a.has("layer_id"))throw new IllegalArgumentException("请指定图层");
                int id=integer(a,"layer_id",0,1,Integer.MAX_VALUE);
                if(op.equals("layer_duplicate")){
                    commitLayer(current.stack.duplicate(id,nextLayerId));nextLayerId++;
                }else commitLayer(current.stack.remove(id));
                return;
            }
            case "layer_mask" -> {
                if(current.stack==null)throw new IllegalStateException("请先添加图片图层");
                commitLayer(current.stack.mask(a));return;
            }
            case "layer_transform","layer_opacity","layer_blend","layer_configure" -> {
                if(current.stack==null)throw new IllegalStateException("请先添加图片图层");
                if(a.length()==0)throw new IllegalArgumentException("请至少指定一个参数");
                commitLayer(current.stack.edit(a,op.equals("layer_configure")));return;
            }
            case "clone_stamp" -> out=TouchUp.stamp(b,a);
            case "retouch" -> out=TouchUp.brush(b,null,a,true);
            case "refine_mask" -> {out=TouchUp.brush(b,restore,a,false);if(restore==null)restore=b;}
            case "id_photo" -> {out=TouchUp.photo(ctx,b,a);restore=null;}
            case "draw_layers" -> out=Studio.draw(b,a.getJSONArray("layers"));
            case "subject_effect" -> out=Studio.subject(ctx,b,a);
            case "wand_adjust" -> out=new Wand(b,a).render(b,a,false);
            case "repair","replace_text","local_adjust","lasso_adjust" -> out=Studio.patch(b,op,a);
            case "adjust" -> out=Effects.adjust(b,a.getString("key"),(float)num(a,"value",0,-100,100));
            case "hsl" -> out=Effects.hsl(b,a.getString("channel"),integer(a,"hue",0,-180,180),
                integer(a,"saturation",0,-100,100),integer(a,"lightness",0,-100,100));
            case "curve" -> out=Effects.curve(b,a.optString("channel","rgb"),integer(a,"shadows",64,0,255),
                integer(a,"midtones",128,0,255),integer(a,"highlights",192,0,255));
            case "filter" -> out=Effects.filter(b,a.getString("key"),(float)num(a,"strength",100,0,100));
            case "cutout" -> {out=Cutout.run(ctx,b,(float)num(a,"threshold",.5,.05,.95),(float)num(a,"feather",.25,0,1));restore=b;}
            case "straighten" -> {
                if(!a.has("degrees")||(a.has("auto_crop")&&!(a.get("auto_crop") instanceof Boolean)))
                    throw new IllegalArgumentException("请指定旋转角度，自动裁边需为布尔值");
                double degrees=num(a,"degrees",0,-180,180);
                if(degrees==0)return;
                LevelFrame frame=new LevelFrame(b.getWidth(),b.getHeight(),degrees,a.optBoolean("auto_crop",true));
                Matrix matrix=new Matrix();matrix.setValues(frame.matrix);
                transform(frame.width,frame.height,matrix,frame.crop);return;
            }
            case "perspective" -> {
                Perspective p=Perspective.parse(b.getWidth(),b.getHeight(),a);
                if(!p.frame.unchanged)transform(p.frame.width,p.frame.height,p.transform,true);
                return;
            }
            case "rotate" -> {Matrix m=new Matrix();m.setRotate(integer(a,"degrees",90,-270,270));if(integer(a,"degrees",90,-270,270)%90!=0)throw new IllegalArgumentException("支持 90° 的整数倍");out=Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),m,true);if(restore!=null)restore=Bitmap.createBitmap(restore,0,0,restore.getWidth(),restore.getHeight(),m,true);}
            case "flip" -> {Matrix m=new Matrix();boolean v=a.optBoolean("vertical");m.setScale(v?1:-1,v?-1:1);out=Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),m,true);if(restore!=null)restore=Bitmap.createBitmap(restore,0,0,restore.getWidth(),restore.getHeight(),m,true);}
            case "crop" -> {double x=num(a,"x",0,0,1), y=num(a,"y",0,0,1), w=num(a,"width",1,0,1),h=num(a,"height",1,0,1);if(x+w>1.00001||y+h>1.00001)throw new IllegalArgumentException("裁剪框超出画布");int l=(int)Math.round(x*b.getWidth()), t=(int)Math.round(y*b.getHeight()),r=Math.min(b.getWidth(),(int)Math.round((x+w)*b.getWidth())),bot=Math.min(b.getHeight(),(int)Math.round((y+h)*b.getHeight()));if(r<=l||bot<=t)throw new IllegalArgumentException("裁剪区域太小");out=Bitmap.createBitmap(b,l,t,r-l,bot-t);if(restore!=null)restore=Bitmap.createBitmap(restore,l,t,r-l,bot-t);}
            case "resize" -> {int w=integer(a,"width",b.getWidth(),1,4096),h=integer(a,"height",b.getHeight(),1,4096);if((long)w*h>12_000_000)throw new IllegalArgumentException("不能超过 1200 万像素");out=Bitmap.createScaledBitmap(b,w,h,true);if(restore!=null)restore=Bitmap.createScaledBitmap(restore,w,h,true);}
            case "background" -> {out=blank(b);Canvas c=new Canvas(out);c.drawColor(color(a,"color",Color.WHITE));c.drawBitmap(b,0,0,QUALITY);}
            case "text" -> {out=copy(b);drawText(new Canvas(out),out,a);}
            case "stroke" -> {String mode=a.optString("mode","draw");out=stroke(b,restore,a);if(mode.equals("erase")&&restore==null)restore=b;}
            case "mosaic" -> out=Effects.mosaic(b,integer(a,"block",18,2,512));
            case "undo" -> {move(true);return;}
            case "redo" -> {move(false);return;}
            case "reset" -> {out=original;restore=null;}
            default -> throw new IllegalArgumentException("未知编辑操作："+op);
        }
        Recipe recipe=current.recipe;
        if(op.equals("reset"))recipe=Recipe.EMPTY;
        else if(op.equals("curve")||op.equals("hsl")||op.equals("filter")||
                (op.equals("adjust")&&Recipe.supported(a.getString("key"))))recipe=recipe.add(Recipe.Step.read(op,a));
        if(out!=b||restore!=current.restore||recipe!=current.recipe)push(new Frame(out,restore,null,recipe));
    }
    void composite(Bitmap replacement, boolean foreground) {
        Bitmap b=image(), out=blank(b); Canvas c=new Canvas(out);
        if(foreground) {
            c.drawBitmap(b,0,0,QUALITY);
            float k=.54f*Math.min((float)b.getWidth()/replacement.getWidth(),(float)b.getHeight()/replacement.getHeight());
            float w=replacement.getWidth()*k,h=replacement.getHeight()*k;
            c.drawBitmap(replacement,null,new RectF((b.getWidth()-w)/2,(b.getHeight()-h)/2,(b.getWidth()+w)/2,(b.getHeight()+h)/2),QUALITY);
        } else {
            float k=Math.max((float)b.getWidth()/replacement.getWidth(),(float)b.getHeight()/replacement.getHeight());
            float w=replacement.getWidth()*k,h=replacement.getHeight()*k;
            c.drawBitmap(replacement,null,new RectF((b.getWidth()-w)/2,(b.getHeight()-h)/2,(b.getWidth()+w)/2,(b.getHeight()+h)/2),QUALITY);
            c.drawBitmap(b,0,0,QUALITY);
        }
        push(new Frame(out,current.restore,null,current.recipe));
    }
    private void transform(int width,int height,Matrix matrix,boolean crop){
        Bitmap result=render(image(),width,height,matrix,crop),restore=current.restore;
        try{if(restore!=null)restore=render(restore,width,height,matrix,crop);}
        catch(RuntimeException|OutOfMemoryError failure){result.recycle();throw failure;}
        push(new Frame(result,restore,null,current.recipe));
    }
    static void drawWarp(Canvas canvas,Bitmap source,Matrix matrix){
        // Only evaluate the selected output rectangle, even if the homography has a pole outside it.
        BitmapShader shader=new BitmapShader(source,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
        shader.setLocalMatrix(matrix);Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);paint.setShader(shader);
        canvas.drawPaint(paint);
    }
    private static Bitmap render(Bitmap source,int width,int height,Matrix matrix,boolean crop){
        Bitmap out=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        try{
            out.setDensity(source.getDensity());
            Canvas canvas=new Canvas(out);
            if(crop)drawWarp(canvas,source,matrix);
            else canvas.drawBitmap(source,matrix,QUALITY);
            return out;
        }catch(RuntimeException|OutOfMemoryError failure){out.recycle();throw failure;}
    }
    static Bitmap copy(Bitmap b){return b.copy(Bitmap.Config.ARGB_8888,true);}
    static Bitmap blank(Bitmap b){Bitmap n=Bitmap.createBitmap(b.getWidth(),b.getHeight(),Bitmap.Config.ARGB_8888);n.setDensity(b.getDensity());return n;}
    static void drawText(Canvas c,Bitmap b,JSONObject a) throws JSONException {
        String text=a.getString("text").trim();if(text.isEmpty()||text.length()>200)throw new IllegalArgumentException("文字需为 1–200 字");
        float x=(float)num(a,"x",.5,0,1)*b.getWidth(), y=(float)num(a,"y",.5,0,1)*b.getHeight();
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);p.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));p.setTextSize((float)num(a,"size",.07,.01,.6)*Math.min(b.getWidth(),b.getHeight()));p.setTextAlign(Paint.Align.CENTER);p.setColor(color(a,"color",Color.WHITE));p.setShadowLayer(p.getTextSize()*.08f,0,p.getTextSize()*.045f,0xaa000000);
        String[] lines=text.split("\n",-1);float height=p.getFontSpacing();y-=height*(lines.length-1)/2f+(p.ascent()+p.descent())/2;
        for(String line:lines){c.drawText(line,x,y,p);y+=height;}
    }
    static Path path(JSONArray points,int w,int h) throws JSONException {
        if(points==null||points.length()<1||points.length()>2048)throw new IllegalArgumentException("需要 1–2048 个画笔坐标");
        Path p=new Path(); for(int i=0;i<points.length();i++){JSONArray q=points.getJSONArray(i);double x=q.getDouble(0),y=q.getDouble(1);if(!Double.isFinite(x)||!Double.isFinite(y)||x<0||x>1||y<0||y>1)throw new IllegalArgumentException("坐标应在 0–1 范围");if(i==0)p.moveTo((float)x*w,(float)y*h);if(i==1||i>0)p.lineTo((float)x*w,(float)y*h);if(points.length()==1)p.lineTo((float)x*w+.01f,(float)y*h);}
        return p;
    }
    static Bitmap stroke(Bitmap b,Bitmap restore,JSONObject a) throws JSONException {
        String mode=a.optString("mode","draw");
        Path p=path(a.getJSONArray("points"),b.getWidth(),b.getHeight());
        Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);pen.setStrokeCap(Paint.Cap.ROUND);pen.setStrokeJoin(Paint.Join.ROUND);pen.setStyle(Paint.Style.STROKE);pen.setStrokeWidth((float)num(a,"size",.035,.002,.35)*Math.min(b.getWidth(),b.getHeight()));
        Bitmap out=copy(b);Canvas c=new Canvas(out);
        if(mode.equals("erase")){pen.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));c.drawPath(p,pen);}
        else if(mode.equals("draw")){pen.setColor(color(a,"color",0xffff8b78));c.drawPath(p,pen);}
        else if(mode.equals("restore")||mode.equals("mosaic")){
            if(mode.equals("restore")&&restore==null)throw new IllegalStateException("请先抠图或擦除，再用恢复画笔");
            Bitmap src=mode.equals("restore")?restore:Effects.mosaic(b,integer(a,"block",22,2,512));
            pen.setShader(new BitmapShader(src,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP));pen.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));c.drawPath(p,pen);
            if(mode.equals("mosaic"))src.recycle();
        }else throw new IllegalArgumentException("未知画笔类型");
        return out;
    }
    Uri export(String format,int quality) throws IOException {return exportBitmap(image(),format,quality);}
    static Bitmap flattenWhite(Bitmap b){
        Bitmap out=blank(b);Canvas c=new Canvas(out);c.drawColor(Color.WHITE);c.drawBitmap(b,0,0,QUALITY);return out;
    }
    Uri exportBitmap(Bitmap b,String format,int quality) throws IOException {
        return exportBitmap(b,format,quality,"Luma-"+System.currentTimeMillis());
    }
    Uri exportBitmap(Bitmap b,String format,int quality,String name) throws IOException {
        if(!"png".equals(format)&&!"jpg".equals(format))throw new IllegalArgumentException("只支持 png 或 jpg");
        if(quality<1||quality>100)throw new IllegalArgumentException("导出质量应为 1–100");
        Bitmap out=b;boolean png=format.equals("png");
        if(!png)out=flattenWhite(b);
        Uri u=null;var resolver=ctx.getContentResolver();
        try {
            ContentValues v=new ContentValues();v.put(MediaStore.Images.Media.DISPLAY_NAME,name+"."+format);v.put(MediaStore.Images.Media.MIME_TYPE,png?"image/png":"image/jpeg");v.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/LumaStudio");v.put(MediaStore.Images.Media.IS_PENDING,1);
            u=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,v);if(u==null)throw new IOException("无法创建相册文件");
            try(OutputStream s=resolver.openOutputStream(u)){if(s==null||!out.compress(png?Bitmap.CompressFormat.PNG:Bitmap.CompressFormat.JPEG,quality,s))throw new IOException("写入图片失败");}
            v.clear();v.put(MediaStore.Images.Media.IS_PENDING,0);if(resolver.update(u,v,null,null)<=0)throw new IOException("无法发布到相册");return u;
        }catch(IOException|RuntimeException|OutOfMemoryError e){
            if(u!=null)try{resolver.delete(u,null,null);}catch(RuntimeException cleanup){e.addSuppressed(cleanup);}
            throw e;}finally{if(out!=b)out.recycle();}
    }
    static JSONObject args(Object... kv){JSONObject j=new JSONObject();try{for(int i=0;i<kv.length;i+=2)j.put((String)kv[i],kv[i+1]);}catch(JSONException e){throw new IllegalArgumentException(e);}return j;}
    static double num(JSONObject a,String key,double fallback,double min,double max) throws JSONException {Object v=a.opt(key);if(v==null)return fallback;if(!(v instanceof Number n)||!Double.isFinite(n.doubleValue())||n.doubleValue()<min||n.doubleValue()>max)throw new IllegalArgumentException(key+" 必须在 "+min+"–"+max+" 之间");return n.doubleValue();}
    static int integer(JSONObject a,String key,int fallback,int min,int max) throws JSONException {double n=num(a,key,fallback,min,max);if(n!=(int)n)throw new IllegalArgumentException(key+" 必须是整数");return (int)n;}
    static int color(JSONObject a,String key,int def){Object c=a.opt(key);if(c==null)return def;if(c instanceof String s&&s.matches("#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?"))return Color.parseColor(s);throw new IllegalArgumentException("颜色应为 #RRGGBB 或 #AARRGGBB");}
}
