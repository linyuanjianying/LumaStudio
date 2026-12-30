package studio.luma.photo;
import android.graphics.*;
import android.content.*;
import android.content.res.AssetManager;
import org.json.*;
import static studio.luma.photo.Editor.args;
public final class AndroidSmoke {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    // app_process: pass --cutout /absolute/path/to/release.apk with its native libs on LD_LIBRARY_PATH.
    static void cutout(String apk)throws Exception {
        try (AssetManager assets=AssetManager.class.getConstructor().newInstance()) {
            check((Integer)AssetManager.class.getMethod("addAssetPath",String.class).invoke(assets,apk)>0);
            Context ctx=new ContextWrapper(null){
                @Override public Context getApplicationContext(){return this;}
                @Override public AssetManager getAssets(){return assets;}
            };
            Editor editor=new Editor(ctx);
            Bridge bridge=new Bridge((name,a)->{editor.apply(name,a);return args();});
            Bitmap src;
            try(var in=assets.open("sample.jpg")){src=BitmapFactory.decodeStream(in);}
            editor.open(src);
            bridge.call("cutout",args());
            Bitmap out=editor.image();
            int w=src.getWidth(),h=src.getHeight();
            check(w==out.getWidth() && h==out.getHeight() && out.hasAlpha());
            int clear=0,opaque=0;
            int[] row=new int[w];
            for(int y=0;y<h;y++){
                out.getPixels(row,0,w,0,y,w,1);
                for(int c:row){if((c>>>24)==0)clear++;else if((c>>>24)==255)opaque++;}
            }
            check(clear>w*h/100 && opaque>w*h/100);
            bridge.call("undo",args());check(editor.image()==src);
            System.out.println("PASS offline cutout "+w+"x"+h+" clear="+clear+" opaque="+opaque+" partial="+(w*h-clear-opaque));
        }
    }
    static JSONObject rpc(String token,String method,JSONObject params)throws Exception {
        var conn=(java.net.HttpURLConnection)new java.net.URL(Bridge.URL).openConnection(java.net.Proxy.NO_PROXY);
        try {
            conn.setConnectTimeout(2000);conn.setReadTimeout(5000);conn.setRequestMethod("POST");conn.setDoOutput(true);
            conn.setRequestProperty("Authorization","Bearer "+token);
            conn.setRequestProperty("Content-Type","application/json");
            try(var stream=conn.getOutputStream()){
                stream.write(args("jsonrpc","2.0","id",1,"method",method,"params",params).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            check(conn.getResponseCode()==200);
            try(var in=conn.getInputStream()){return new JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).getJSONObject("result");}
        } finally {conn.disconnect();}
    }
    static void http()throws Exception {
        Editor editor=new Editor(new ContextWrapper(null){@Override public Context getApplicationContext(){return this;}});
        Bitmap src=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);src.eraseColor(0xff303030);editor.open(src);
        Bridge bridge=new Bridge((name,a)->{editor.apply(name,a);return Bridge.text(args("applied",name));});
        String token=java.util.UUID.randomUUID().toString();
        var server=new McpServer(token,bridge);
        try {
            server.start();
            check(rpc(token,"initialize",args("protocolVersion","2025-03-26")).has("serverInfo"));
            check(rpc(token,"tools/list",args()).getJSONArray("tools").length()==51);
            JSONObject perspective=Perspective.args(new float[]{.25f,.125f,.75f,.125f,.75f,.875f,.25f,.875f},"auto");
            check(rpc(token,"tools/call",args("name","perspective","arguments",perspective)).getJSONObject("structuredContent").getString("applied").equals("perspective"));
            check(editor.image().getWidth()==32&&editor.image().getHeight()==48);
            rpc(token,"tools/call",args("name","undo","arguments",args()));check(editor.image()==src);
            System.out.println("PASS loopback HTTP perspective, expected bounds and undo");
            check(rpc(token,"tools/call",args("name","straighten","arguments",args("degrees",-12.5,"auto_crop",false))).getJSONObject("structuredContent").getString("applied").equals("straighten"));
            check(editor.image().getWidth()==77&&editor.image().getHeight()==77&&editor.image().getPixel(0,0)==0);
            rpc(token,"tools/call",args("name","undo","arguments",args()));check(editor.image()==src);
            System.out.println("PASS loopback HTTP straighten -12.5°, transparent full frame, undo");
            for(String name:new String[]{"curve","hsl","local_adjust","lasso_adjust","wand_adjust"}){
                JSONObject a=switch(name){
                    case "curve" -> args("midtones",180);
                    case "hsl" -> args("channel","red","hue",10);
                    case "wand_adjust" -> args("x",.5,"y",.5,"key","brightness","value",10,"tolerance",0);
                    case "lasso_adjust" -> args("points",new JSONArray("[[0.25,0.25],[0.75,0.25],[0.25,0.75]]"),"key","brightness","value",20);
                    default -> args("x",.25,"y",.25,"width",.5,"height",.5,"key","brightness","value",40,"feather",.25);
                };
                check(rpc(token,"tools/call",args("name",name,"arguments",a)).getJSONObject("structuredContent").getString("applied").equals(name));
            }
            check(Color.red(editor.image().getPixel(32,32))>Color.red(editor.image().getPixel(16,32)));
            int sampled=editor.image().getPixel(32,32);
            JSONObject stamp=args("sx",.5,"sy",.5,"points",new JSONArray("[[0.25,0.5]]"),"size",.15);
            check(rpc(token,"tools/call",args("name","clone_stamp","arguments",stamp)).getJSONObject("structuredContent").getString("applied").equals("clone_stamp"));
            check(editor.image().getPixel(16,32)==sampled);
            Bitmap overlay=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888);overlay.eraseColor(Color.YELLOW);
            editor.addLayer(overlay,args());int id=editor.current.layer().id();
            rpc(token,"tools/call",args("name","layer_configure","arguments",args("layer_id",id,"visible",false)));
            check(!editor.current.layer().visible()&&editor.image().getPixel(32,32)!=Color.YELLOW);
            rpc(token,"tools/call",args("name","layer_mask","arguments",args("layer_id",id,"mode","hide","points",new JSONArray("[[0.5,0.5]]"))));
            check(editor.current.layer().mask()!=null);
        }finally{server.close();}
        System.out.println("PASS loopback MCP HTTP initialize, tools/list, curve, hsl, local_adjust, lasso_adjust, wand_adjust, clone_stamp, layer_configure, layer_mask");
    }
    public static void main(String[] argv)throws Exception {
        try{run(argv);}catch(Throwable e){e.printStackTrace(System.err);System.exit(1);}
    }
    static void stamp(Editor editor,Bridge bridge)throws Exception {
        Bitmap texture=Bitmap.createBitmap(96,64,Bitmap.Config.ARGB_8888);
        for(int y=0;y<64;y++)for(int x=0;x<96;x++)texture.setPixel(x,y,Color.rgb(x*2,y*3,77));
        Bitmap overlay=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888);overlay.eraseColor(Color.RED);
        editor.open(texture);editor.addLayer(overlay,args("x",.25,"y",.25,"scale",.15));
        Editor.Frame frame=editor.current;int v=editor.version;
        JSONObject stamp=args("sx",.25,"sy",.25,"points",new JSONArray("[[0.5,0.5],[0.75,0.5]]"),"size",.25,"softness",0);
        bridge.call("clone_stamp",stamp.put("opacity",0));check(editor.current==frame&&editor.version==v);
        bridge.call("clone_stamp",stamp.put("opacity",1));Bitmap stamped=editor.image();
        check(stamped.getPixel(48,32)==Color.RED&&stamped.getPixel(72,32)==frame.image().getPixel(48,16));
        check(stamped.getPixel(48,40)==texture.getPixel(48,40)&&editor.current.stack()==null&&editor.backward==2);
        bridge.call("undo",args());check(editor.current==frame&&editor.current.stack()!=null);
        bridge.call("redo",args());check(editor.image()==stamped);
        editor.open(texture);v=editor.version;
        JSONArray dot=new JSONArray("[[0.5,0.5]]");
        for(JSONObject bad:new JSONObject[]{args("sy",.5,"points",dot),args("sx",1.1,"sy",.5,"points",dot),args("sx",.5,"sy",.5,"points",new JSONArray("[[0]]")),args("sx",.5,"sy",.5,"points",dot,"opacity",-1)}){
            try{bridge.call("clone_stamp",bad);throw new AssertionError();}catch(IllegalArgumentException expected){}
        }
        bridge.call("clone_stamp",args("sx",.5,"sy",.5,"points",dot));check(editor.version==v&&editor.image()==texture);
        bridge.call("clone_stamp",args("sx",1,"sy",1,"points",dot,"size",.25,"softness",0));
        check(editor.image().getPixel(48,32)==texture.getPixel(95,63));
        check(editor.image().getPixel(49,32)==texture.getPixel(49,32)&&editor.image().getPixel(48,33)==texture.getPixel(48,33));
        System.out.println("PASS clone_stamp coordinates, layer composite, single undo, redo, no-op and bounds");
    }
    static void level(Editor editor,Bridge bridge)throws Exception {
        Bitmap src=Bitmap.createBitmap(101,73,Bitmap.Config.ARGB_8888);
        for(int y=0;y<73;y++)for(int x=0;x<101;x++)src.setPixel(x,y,Color.rgb(x*2,y*3,79));
        src.setDensity(320);editor.open(src);
        int version=editor.version;
        for(JSONObject bad:new JSONObject[]{args(),args("degrees",-180.1),args("degrees","1"),args("degrees",1,"auto_crop",1)}){
            try{bridge.call("straighten",bad);throw new AssertionError();}catch(IllegalArgumentException expected){}
        }
        check(editor.version==version&&editor.image()==src);
        for(int d:new int[]{-180,-90,90,180}){
            bridge.call("rotate",args("degrees",d));Bitmap reference=editor.image();bridge.call("undo",args());
            for(boolean crop:new boolean[]{true,false}){
                bridge.call("straighten",args("degrees",d,"auto_crop",crop));
                check(editor.image().sameAs(reference));bridge.call("undo",args());
            }
        }
        for(double d:new double[]{.1,-1.5,12.3,-30,45,-45,67.2,89.9,-139.7,179.9}){
            bridge.call("straighten",args("degrees",d));Bitmap out=editor.image();
            LevelFrame f=new LevelFrame(101,73,d,true);
            check(out.getWidth()==f.width&&out.getHeight()==f.height&&out.getDensity()==320);
            double c=Math.cos(Math.toRadians(d)),s=Math.sin(Math.toRadians(d));
            for(int y=0;y<f.height;y++)for(int x=0;x<f.width;x++){
                int color=out.getPixel(x,y);double dx=x+.5-f.width/2d,dy=y+.5-f.height/2d;
                check(Color.alpha(color)==255&&Color.blue(color)==79);
                check(Math.abs(Color.red(color)-2*(50+c*dx+s*dy))<2&&Math.abs(Color.green(color)-3*(36-s*dx+c*dy))<2);
            }
            bridge.call("undo",args());check(editor.image()==src&&editor.backward==0);
            bridge.call("redo",args());check(editor.image()==out);bridge.call("undo",args());
        }
        Bitmap transparent=Bitmap.createBitmap(101,73,Bitmap.Config.ARGB_8888);transparent.eraseColor(0x80665533);
        editor.open(transparent);bridge.call("straighten",args("degrees",17.5));
        check(Color.alpha(editor.image().getPixel(0,0))==128&&Color.alpha(editor.image().getPixel(25,25))==128);
        editor.open(src);JSONArray dot=new JSONArray("[[0.5,0.5]]");
        bridge.call("refine_mask",args("mode","erase","points",dot,"size",.3,"softness",0));
        Editor.Frame erased=editor.current;
        for(boolean crop:new boolean[]{true,false}){
            JSONObject a=args("degrees",-22.5,"auto_crop",crop);bridge.call("straighten",a);
            Bitmap rotated=editor.image(),restore=editor.current.restore();int x=rotated.getWidth()/2,y=rotated.getHeight()/2;
            check(restore.getWidth()==rotated.getWidth()&&restore.getHeight()==rotated.getHeight());
            check(rotated.getPixel(x,y)==0&&Color.alpha(restore.getPixel(x,y))==255);
            if(!crop)check(restore.getPixel(0,0)==0&&rotated.getPixel(0,0)==0);
            bridge.call("refine_mask",args("mode","restore","points",dot,"size",.20,"softness",0));
            check(editor.image().getPixel(x,y)==restore.getPixel(x,y));
            bridge.call("undo",args());bridge.call("undo",args());check(editor.current==erased);
        }
        Bitmap layer=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888);layer.eraseColor(Color.RED);
        editor.open(src);editor.addLayer(layer,args());Editor.Frame layers=editor.current;version=editor.version;
        bridge.call("straighten",args("degrees",0));check(editor.current==layers&&editor.version==version);
        bridge.call("straighten",args("degrees",8.5));check(editor.current.stack()==null&&editor.backward==2);
        bridge.call("undo",args());check(editor.current==layers&&editor.current.stack()!=null);
        Bitmap tiny=Bitmap.createBitmap(1,17,Bitmap.Config.ARGB_8888);editor.open(tiny);version=editor.version;
        try{bridge.call("straighten",args("degrees",45));throw new AssertionError();}catch(IllegalArgumentException expected){}
        check(editor.version==version&&editor.image()==tiny);
        System.out.println("PASS straighten: inverse pixel map, opaque corners, alpha, exact quarter turns, matte alignment, layers, undo/redo and invalid input");
    }
    static void perspective(Editor editor,Bridge bridge)throws Exception {
        Bitmap src=Bitmap.createBitmap(128,96,Bitmap.Config.ARGB_8888);
        for(int y=0;y<96;y++)for(int x=0;x<128;x++)src.setPixel(x,y,Color.rgb(x*2,y*2,75));
        editor.open(src);Editor.Frame before=editor.current;int v=editor.version;
        bridge.call("perspective",Perspective.args(QuadFrame.FULL,"auto"));
        JSONObject invalid=Perspective.args(QuadFrame.FULL,"auto");
        for(JSONObject bad:new JSONObject[]{args(),args("corners",new JSONArray("[[0,0],[1,0],[1,1]]")),
            args("corners",new JSONArray("[[0,0],[1,0],[1,1],[0,0,1]]")),
            args("corners",new JSONArray("[[0,0],[1,0],[1,1],[-0.01,1]]")),
            args("corners",new JSONArray("[[0,0],[1,1],[1,0],[0,1]]")),invalid.put("ratio","bad")}){
            try{bridge.call("perspective",bad);throw new AssertionError();}catch(IllegalArgumentException expected){}
        }
        check(editor.current==before&&editor.version==v&&editor.backward==0);
        JSONObject rect=Perspective.args(new float[]{.25f,.125f,.75f,.125f,.75f,.875f,.25f,.875f},"auto");
        bridge.call("perspective",rect);Bitmap part=editor.image();check(part.getWidth()==64&&part.getHeight()==72);
        for(int y=0;y<72;y++)for(int x=0;x<64;x++)check(part.getPixel(x,y)==src.getPixel(32+x,12+y));
        bridge.call("undo",args());check(editor.current==before);
        float[] trap={.25f,0,.75f,0,1,1,0,1};
        for(String ratio:QuadFrame.RATIOS){
            bridge.call("perspective",Perspective.args(trap,ratio));Bitmap image=editor.image();
            int w=image.getWidth(),h=image.getHeight();check(editor.backward==1);
            if(ratio.equals("auto"))check(w==128&&h==101);
            // Analytic inverse for a trapezoid with a top edge half the bottom width.
            for(int y=0;y<h;y++)for(int x=0;x<w;x++){
                double u=(x+.5)/w,t=(y+.5)/h;
                double sx=(.5+(u-.5)/(2-t))*128-.5,sy=t/(2-t)*96-.5;
                int pixel=image.getPixel(x,y);check(Color.alpha(pixel)==255&&Color.blue(pixel)==75);
                check(Math.abs(Color.red(pixel)-2*sx)<2&&Math.abs(Color.green(pixel)-2*sy)<2);
            }
            bridge.call("undo",args());check(editor.current==before);bridge.call("redo",args());check(editor.image()==image);
            bridge.call("undo",args());
        }
        JSONArray dot=new JSONArray("[[0.5,0.5]]");
        bridge.call("refine_mask",args("mode","erase","points",dot,"size",.20,"softness",0));
        Bitmap overlay=Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888);overlay.eraseColor(Color.RED);
        editor.addLayer(overlay,args("x",.5,"y",.25,"scale",.15));Editor.Frame layers=editor.current;
        bridge.call("perspective",Perspective.args(trap,"auto"));Bitmap out=editor.image();
        check(editor.current.stack()==null&&out.getPixel(64,40)==Color.RED);
        check(out.getPixel(64,67)==0&&Color.alpha(editor.current.restore().getPixel(64,67))==255);
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();Project.write(editor,bytes);
        Editor.Frame saved=Project.read(new java.io.ByteArrayInputStream(bytes.toByteArray())).frame();
        check(saved.image().sameAs(out)&&saved.restore().sameAs(editor.current.restore()));
        bridge.call("undo",args());check(editor.current==layers&&editor.current.stack()!=null);
        System.out.println("PASS perspective: exact crop, analytic trapezoid × 4 ratios, alpha, layers, restore, project, errors and undo/redo");
    }
    static void presets(java.io.File dir)throws Exception {
        Editor ed=new Editor(new ContextWrapper(null){
            @Override public Context getApplicationContext(){return this;}
            @Override public java.io.File getFilesDir(){return dir;}
            @Override public java.io.File getCacheDir(){return dir;}
        });
        Bridge bridge=new Bridge((op,a)->{
            if(op.equals("preset_save")||op.equals("preset_list"))return Bridge.text(ed.presets().tool(ed,op,a));
            ed.apply(op,a);return Bridge.text(args("ok",true));
        });
        Bitmap src=Bitmap.createBitmap(80,60,Bitmap.Config.ARGB_8888);
        for(int y=0;y<60;y++)for(int x=0;x<80;x++)src.setPixel(x,y,Color.argb(x<40?255:110,3*x,y*4,67));
        ed.open(src);JSONObject param=args("key","brightness","value",8.5);
        bridge.call("adjust",param);param.put("value",-54);
        bridge.call("filter",args("key","warm","strength",65));
        bridge.call("curve",args("channel","red","midtones",160));
        bridge.call("hsl",args("channel","yellow","hue",12,"lightness",9));
        bridge.call("adjust",args("key","brightness","value",-10));
        Bitmap corrected=ed.image();Recipe recipe=ed.current.recipe();check(recipe.steps.size()==5&&recipe.steps.get(0).x()==8.5);
        bridge.call("undo",args());check(ed.current.recipe().steps.size()==4);bridge.call("redo",args());check(ed.current.recipe()==recipe);
        bridge.call("resize",args("width",65,"height",45));check(ed.current.recipe()==recipe);
        bridge.call("local_adjust",args("key","contrast","x",.1,"y",.3,"width",.3,"height",.2,"value",35));check(ed.current.recipe()==recipe);
        bridge.call("adjust",args("key","bulge","value",40));check(ed.current.recipe()==recipe);
        String token=java.util.UUID.randomUUID().toString();McpServer server=new McpServer(token,bridge);
        JSONObject n=args("name","试用调色");
        try{
            server.start();
            JSONObject saved=rpc(token,"tools/call",args("name","preset_save","arguments",n)).getJSONObject("structuredContent");
            check(saved.getBoolean("saved")&&saved.getJSONArray("steps").length()==5);
            try{bridge.call("preset_save",n);throw new AssertionError();}catch(IllegalArgumentException expected){}
            ed.open(src);JSONObject list=rpc(token,"tools/call",args("name","preset_list","arguments",args())).getJSONObject("structuredContent");
            check(list.getJSONArray("presets").length()==1&&list.getJSONArray("current_steps").length()==0);
            check(new Presets(dir).get("试用调色").steps.equals(recipe.steps));
            bridge.call("preset_apply",args("name","试用调色","strength",0));check(ed.backward==0&&ed.image()==src);
            check(rpc(token,"tools/call",args("name","preset_apply","arguments",n)).getJSONObject("structuredContent").getBoolean("ok"));
            check(ed.image().sameAs(corrected)&&ed.current.recipe().steps.equals(recipe.steps)&&ed.backward==1);
            bridge.call("undo",args());check(ed.current.recipe().empty()&&ed.image()==src&&!src.isRecycled());
            bridge.call("redo",args());bridge.call("reset",args());check(ed.current.recipe().empty());
            bridge.call("undo",args());check(ed.current.recipe().steps.size()==5);
            ed.open(src);bridge.call("preset_apply",args("name","试用调色","strength",50));
            check(!ed.image().sameAs(corrected)&&ed.current.recipe().steps.get(0).x()==4.25);
            ed.addLayer(src,args());Editor.Frame layers=ed.current;bridge.call("preset_apply",n);check(ed.current.stack()==null);
            bridge.call("undo",args());check(ed.current==layers);
            for(int i=0;i<34;i++)bridge.call("adjust",args("key","contrast","value",1));
            check(ed.current.recipe().truncated&&ed.current.recipe().steps.size()==Recipe.LIMIT);
            try{bridge.call("preset_save",args("name","超长"));throw new AssertionError();}catch(IllegalStateException expected){}
            try{Recipe.read(new JSONArray("[{\"op\":\"export\"}]"));throw new AssertionError();}catch(IllegalArgumentException expected){}
            ed.presets().remove("试用调色",recipe);check(ed.presets().list().isEmpty());
            System.out.println("PASS presets: HTTP save/list/apply, persistence, ordered repeated edits, strength, local exclusions, undo/redo, layers, truncation and validation");
        }finally{server.close();}
    }
    static void batch(java.io.File dir)throws Exception {
        Editor ed=new Editor(new ContextWrapper(null){
            @Override public Context getApplicationContext(){return this;}
            @Override public java.io.File getFilesDir(){return dir;}
            @Override public java.io.File getCacheDir(){return dir;}
        });
        Bitmap src=Bitmap.createBitmap(80,60,Bitmap.Config.ARGB_8888);src.eraseColor(0xff224466);src.setPixel(0,0,0);
        check(Editor.historyBudget(128_000_000L)==48_000_000L&&Editor.historyBudget(256_000_000L)==64_000_000L&&Editor.historyBudget(512_000_000L)==110_000_000L);
        ed.open(src);
        for(int i=0;i<40;i++)ed.apply("adjust",args("key","brightness","value",1));
        check(ed.backward==12);Editor.Frame newest=ed.current;
        for(int i=0;i<12;i++)ed.move(true);
        check(ed.backward==0&&ed.forward==12);
        for(int i=0;i<12;i++)ed.move(false);
        check(ed.current==newest&&ed.forward==0);
        ed.move(true);ed.apply("filter",args("key","mono"));check(ed.forward==0&&!src.isRecycled());
        System.out.println("PASS history: budget bounds, 40 edits, 12 undo/redo and branch");
        ed.open(src);ed.apply("adjust",args("key","brightness","value",10));Editor.Frame canvas=ed.current;int version=ed.version;
        Recipe r=canvas.recipe();ed.presets().save("批量测试",r);
        var decoded=new java.util.ArrayList<Bitmap>();var saved=new java.util.ArrayList<Bitmap>();
        Batch.Options settings=new Batch.Options(r,40,"png",95);
        Batch.Result run=Batch.run(4,settings,i->{
            if(i==1)throw new java.io.IOException();
            Bitmap b=i==3?Bitmap.createBitmap(20,12,Bitmap.Config.ARGB_8888):src.copy(Bitmap.Config.ARGB_8888,false);
            decoded.add(b);return b;
        },(i,b,fmt,q)->{
            check(fmt.equals("png")&&q==95&&Math.max(b.getWidth(),b.getHeight())==(i==3?20:40));saved.add(b);
            if(i==2)throw new java.io.IOException();
            if(i==0){check(Color.red(b.getPixel(20,15))==60);check(b.getWidth()==40&&b.getHeight()==30);}
            return android.net.Uri.parse("content://test/"+i);
        },()->false,(i,n)->check(n==4&&i>=1&&i<=4));
        check(run.saved()==2&&run.failed()==2&&run.skipped()==0&&run.items().get(1).index()==2);
        for(Bitmap b:decoded)check(b.isRecycled());for(Bitmap b:saved)check(b.isRecycled());
        var stop=new java.util.concurrent.atomic.AtomicBoolean();
        run=Batch.run(3,settings,i->src.copy(Bitmap.Config.ARGB_8888,false),(i,b,fmt,q)->{
            stop.set(true);return android.net.Uri.parse("content://test/finished");
        },stop::get,(i,n)->{});check(run.saved()==1&&run.skipped()==2);
        Bitmap white=Editor.flattenWhite(src);check(white.getPixel(0,0)==Color.WHITE);white.recycle();
        android.net.Uri u=android.net.Uri.parse("content://test/a"),v=android.net.Uri.parse("content://test/b");
        android.content.ClipData clip=android.content.ClipData.newRawUri("photos",u);clip.addItem(new android.content.ClipData.Item(v));clip.addItem(new android.content.ClipData.Item(u));
        android.content.Intent picked=new android.content.Intent();picked.setClipData(clip);
        check(BatchDialog.collect(picked).equals(java.util.Arrays.asList(u,v)));
        java.io.ByteArrayOutputStream png=new java.io.ByteArrayOutputStream();check(src.compress(Bitmap.CompressFormat.PNG,100,png));
        String data=java.util.Base64.getEncoder().encodeToString(png.toByteArray());
        AttachmentStore inbox=new AttachmentStore(ed.ctx);
        String token=java.util.UUID.randomUUID().toString();
        Batch.Destination dest=(i,b,fmt,q)->{check(b.getWidth()==40&&b.getHeight()==30&&fmt.equals("jpg")&&q==85);return u;};
        Bridge bridge=new Bridge((op,a)->Bridge.text(Batch.remote(ed,inbox,a,dest,()->false,(i,n)->{})));
        McpServer server=new McpServer(token,bridge);
        try{
            server.start();String id=inbox.upload(args("data",data)).getString("image_id"),missing=java.util.UUID.randomUUID().toString();
            JSONObject a=args("image_ids",new JSONArray().put(id).put(missing),"preset","批量测试","max_edge",40,"format","jpg","quality",85,"save",false);
            try{bridge.call("batch_export",a);throw new AssertionError();}catch(IllegalArgumentException expected){}
            JSONObject result=rpc(token,"tools/call",args("name","batch_export","arguments",a.put("save",true))).getJSONObject("structuredContent");
            check(result.getInt("saved")==1&&result.getInt("failed")==1&&result.getJSONArray("items").getJSONObject(0).getString("uri").equals(u.toString()));
            try{inbox.decode(id);throw new AssertionError();}catch(IllegalArgumentException expected){}
            check(ed.current==canvas&&ed.version==version&&ed.backward==1&&!src.isRecycled());
        }finally{server.close();inbox.close();}
        System.out.println("PASS batch: picker dedupe, pixel effect, shrink only, white matte, failure isolation, cancellation, HTTP receipt and canvas isolation");
    }
    static void stripCheck()throws Exception {
        int w=713,h=517;int[] p=new int[w*h];java.util.Random rng=new java.util.Random(47);
        for(int i=0;i<p.length;i++)p[i]=rng.nextInt();
        Bitmap src=Bitmap.createBitmap(p,w,h,Bitmap.Config.ARGB_8888);
        java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
        java.nio.ByteBuffer bytes=java.nio.ByteBuffer.allocate(p.length*4);
        for(boolean filter:new boolean[]{true,false})for(String key:filter?Editor.FILTER:Editor.ADJ){
            Bitmap out=filter?Effects.filter(src,key,83):Effects.adjust(src,key,47);
            out.getPixels(p,0,w,0,0,w,h);bytes.asIntBuffer().put(p);digest.update(bytes.array());if(out!=src)out.recycle();
        }
        System.out.println(java.util.Base64.getEncoder().encodeToString(digest.digest()));
    }
    static void layerActions(Editor ed)throws Exception {
        Bitmap base=Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888);base.eraseColor(Color.WHITE);
        Bitmap red=Editor.copy(base);red.eraseColor(Color.RED);
        Bitmap blue=Editor.copy(base);blue.eraseColor(Color.BLUE);
        ed.open(base);
        ed.addLayer(red,args());int bottom=ed.current.layer().id();
        ed.addLayer(blue,args("scale",.8,"x",.52,"y",.53,"rotation",17,"opacity",.63,"blend","multiply","visible",false));
        int top=ed.current.layer().id();
        ed.apply("layer_mask",args("layer_id",top,"mode","hide","points",new JSONArray("[[0.5,0.5]]")));
        ed.apply("layer_configure",args("layer_id",top,"index",1));
        Editor.Frame before=ed.current;PhotoLayer src=before.stack().layers().get(0);int history=ed.backward;
        check(src.mask()!=null);
        ed.apply("layer_duplicate",args("layer_id",top));
        Editor.Frame duplicated=ed.current;PhotoLayer copy=duplicated.stack().layers().get(1);int id=copy.id();
        check(id>top&&ed.backward==history+1&&copy.source()==src.source()&&copy.mask()==src.mask());
        check(copy.x()==.52&&copy.y()==.53&&copy.scale()==.8&&copy.rotation()==17&&copy.opacity()==.63);
        check(!copy.visible()&&copy.blend().equals("multiply"));
        check(duplicated.stack().layers().equals(java.util.List.of(src,copy,before.layer())));
        ed.move(true);check(ed.current==before);ed.move(false);check(ed.current==duplicated);
        var file=new java.io.ByteArrayOutputStream();Project.write(ed,file);
        var reopened=Project.read(new java.io.ByteArrayInputStream(file.toByteArray()));
        check(reopened.frame().stack().layers().get(1).id()==id&&reopened.frame().image().sameAs(duplicated.image()));
        ed.apply("layer_mask",args("layer_id",id,"mode","clear"));
        check(ed.current.stack().layers().get(1).mask()==null&&ed.current.stack().layers().get(0).mask()==src.mask());
        ed.move(true);check(ed.current==duplicated);
        ed.apply("layer_delete",args("layer_id",id));check(ed.current.stack().equals(before.stack()));
        ed.apply("layer_delete",args("layer_id",top));
        ed.addLayer(blue,args());int blueId=ed.current.layer().id();check(blueId>id);
        Editor.Frame redBelow=ed.current;check(ed.image().getPixel(16,16)==Color.BLUE);
        ed.apply("layer_configure",args("layer_id",bottom,"index",2));
        Editor.Frame redAbove=ed.current;check(ed.image().getPixel(16,16)==Color.RED);
        ed.move(true);check(ed.current==redBelow);ed.move(false);check(ed.current==redAbove);
        ed.apply("layer_configure",args("layer_id",bottom,"index",1));
        check(ed.current.stack().equals(redBelow.stack())&&ed.image().getPixel(16,16)==Color.BLUE);
        ed.move(true);check(ed.current==redAbove);
        ed.apply("layer_delete",args("layer_id",bottom));
        Editor.Frame onlyBlue=ed.current;
        check(onlyBlue.stack().layers().size()==1&&onlyBlue.layer().id()==blueId&&ed.image().getPixel(16,16)==Color.BLUE);
        ed.move(true);check(ed.current==redAbove);ed.move(false);check(ed.current==onlyBlue);
        ed.apply("layer_delete",args("layer_id",blueId));
        Editor.Frame empty=ed.current;check(empty.stack()==null&&ed.image()==base);
        ed.move(true);check(ed.current==onlyBlue);ed.move(false);check(ed.current==empty);
        ed.move(true);int v=ed.version;
        for(String op:new String[]{"layer_duplicate","layer_delete"}){
            for(JSONObject bad:new JSONObject[]{args(),args("layer_id",bottom),args("layer_id",1.5)}){
                try{ed.apply(op,bad);throw new AssertionError();}catch(IllegalArgumentException expected){}
            }
        }
        check(ed.current==onlyBlue&&ed.version==v&&ed.forward==1);
        for(int i=1;i<LayerStack.LIMIT;i++)ed.apply("layer_duplicate",args("layer_id",blueId));
        var full=ed.current;v=ed.version;
        try{ed.apply("layer_duplicate",args("layer_id",blueId));throw new AssertionError();}catch(IllegalStateException expected){}
        check(ed.current==full&&ed.version==v);
        System.out.println("PASS layer actions: copy, independent mask edits, move, delete, undo/redo and limits");
    }
    static void run(String[] argv)throws Exception {
        if(argv.length==1&&argv[0].equals("--layer-actions")){
            layerActions(new Editor(new ContextWrapper(null){@Override public Context getApplicationContext(){return this;}}));return;
        }
        if(argv.length==1&&argv[0].equals("--strips")){stripCheck();return;}
        if(argv.length==2&&argv[0].equals("--batch")){batch(new java.io.File(argv[1]));return;}
        if(argv.length==2&&argv[0].equals("--presets")){presets(new java.io.File(argv[1]));return;}
        if(argv.length==2&&argv[0].equals("--project")){
            try(var input=new java.io.FileInputStream(argv[1])){
                var image=Project.read(input).frame().image();
                System.out.println("PASS saved document "+image.getWidth()+"x"+image.getHeight());return;
            }
        }
        if(argv.length==1&&argv[0].equals("--http")){http();return;}
        if(argv.length==2 && argv[0].equals("--cutout")){cutout(argv[1]);argv=new String[0];}
        Editor editor=new Editor(new ContextWrapper(null){@Override public Context getApplicationContext(){return this;}});
        Bridge bridge=new Bridge((name,a)->{editor.apply(name,a);return args();});
        check(bridge.tools().length()==51);
        perspective(editor,bridge);
        level(editor,bridge);
        stamp(editor,bridge);
        layerActions(editor);
        Bitmap b=Bitmap.createBitmap(200,150,Bitmap.Config.ARGB_8888);b.eraseColor(0xff558877);b.setHasAlpha(false);
        for(int y=0;y<150;y++)b.setPixel(100,y,Color.RED);editor.open(b);
        Bitmap tones=Bitmap.createBitmap(2,1,Bitmap.Config.ARGB_8888);
        tones.setPixel(0,0,0xff8040c0);tones.setPixel(1,0,0x80808080);editor.open(tones);
        bridge.call("curve",args());check(editor.image()==tones&&editor.backward==0);
        bridge.call("curve",args("channel","red","midtones",200));
        check(editor.image().getPixel(0,0)==0xffc840c0&&Color.alpha(editor.image().getPixel(1,0))==128);
        bridge.call("undo",args());check(editor.image()==tones);
        bridge.call("redo",args());check(editor.image().getPixel(0,0)==0xffc840c0);
        System.out.println("PASS curve identity, red channel, alpha, undo and redo");
        Bitmap stripes=Bitmap.createBitmap(3,1,Bitmap.Config.ARGB_8888);
        stripes.setPixel(0,0,0x80ff0000);stripes.setPixel(1,0,0xff0000ff);stripes.setPixel(2,0,0xff777777);
        editor.open(stripes);bridge.call("hsl",args("channel","red"));check(editor.image()==stripes);
        bridge.call("hsl",args("channel","red","hue",120));
        check(editor.image().getPixel(0,0)==0x8000ff00&&editor.image().getPixel(1,0)==0xff0000ff&&editor.image().getPixel(2,0)==0xff777777);
        bridge.call("undo",args());check(editor.image()==stripes);
        System.out.println("PASS HSL channel isolation, alpha and undo");
        Bridge guard=new Bridge((name,a)->{throw new AssertionError("invalid input reached editor");});
        for(JSONObject bad:new JSONObject[]{args("key","unknown","value",1),args("key","clarity","value",101)}) {
            try{guard.call("adjust",bad);throw new AssertionError();}catch(IllegalArgumentException expected){}
        }
        try{guard.call("stroke",args("points",new JSONArray("[[0,1,2]]")));throw new AssertionError();}
        catch(IllegalArgumentException expected){check(expected.getMessage().contains("points[0]"));}
        try{guard.call("export",args("quality",75.5));throw new AssertionError();}catch(IllegalArgumentException expected){}
        System.out.println("PASS preflight enum, range, coordinates, integer");
        Bitmap chart=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888);
        chart.eraseColor(0xff888888);
        chart.setPixel(0,0,0x80555555);
        chart.setPixel(40,50,0xffdddddd);
        chart.setPixel(41,50,0xff333333);
        chart.setPixel(42,50,0xff996655);
        editor.open(chart);
        for(String key:new String[]{"whites","blacks","clarity","dehaze","vibrance"}) {
            int x=key.equals("blacks")?41:key.equals("vibrance")?42:40;
            int original=Color.red(chart.getPixel(x,50));
            for(int v:new int[]{-60,0,60}) {
                bridge.call("adjust",args("key",key,"value",v));
                int delta=Color.red(editor.image().getPixel(x,50))-original;
                check(Integer.signum(delta)==Integer.signum(key.equals("dehaze")?-v:v));
                check(Color.alpha(editor.image().getPixel(0,0))==128);
                if(key.equals("clarity"))check(editor.image().getPixel(80,80)==0xff888888);
                bridge.call("undo",args());check(editor.image()==chart);
            }
            bridge.call("local_adjust",args("key",key,"value",60,"x",.25,"y",.25,"width",.5,"height",.5));
            check(editor.image().getPixel(x,50)!=chart.getPixel(x,50));
            check(editor.image().getPixel(0,0)==chart.getPixel(0,0));
            bridge.call("undo",args());
        }
        Bitmap islands=Bitmap.createBitmap(17,11,Bitmap.Config.ARGB_8888);
        islands.eraseColor(0xff404040);
        for(int y=0;y<11;y++)islands.setPixel(8,y,0);
        islands.setPixel(5,5,0xff504040);islands.setPixel(16,10,0x80404040);
        editor.open(islands);
        JSONObject wand=args("x",0,"y",0,"key","brightness","value",40,"tolerance",15);
        bridge.call("wand_adjust",wand);
        for(int y=0;y<11;y++)for(int x=0;x<17;x++)
            check((editor.image().getPixel(x,y)!=islands.getPixel(x,y))==(x<8&&!(x==5&&y==5)));
        bridge.call("undo",args());check(editor.image()==islands);
        wand.put("tolerance",16).put("contiguous",false).put("feather",.3);
        bridge.call("wand_adjust",wand);Bitmap global=editor.image();
        check(global.getPixel(5,5)!=islands.getPixel(5,5)&&global.getPixel(8,5)==0);
        check(Color.red(global.getPixel(12,5))>Color.red(global.getPixel(9,5))&&Color.red(global.getPixel(9,5))>64);
        check(Color.alpha(global.getPixel(16,10))==128);
        bridge.call("undo",args());wand.put("x",1).put("y",1).put("value",0);
        bridge.call("wand_adjust",wand);check(editor.image()==islands&&editor.backward==0);
        Bitmap overlay=new Wand(islands,wand).render(islands,wand,true);
        check(overlay.getPixel(1,1)!=islands.getPixel(1,1)&&overlay.getPixel(8,5)==0);
        wand.put("x",.5);try{bridge.call("wand_adjust",wand);throw new AssertionError();}catch(IllegalArgumentException expected){}
        System.out.println("PASS wand connectivity, global, tolerance, transparent barrier, overlay, feather, undo and no-op");
        Bitmap flat=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);
        flat.eraseColor(0x80646464);editor.open(flat);
        JSONObject patch=args("x",.25,"y",.25,"width",.5,"height",.5,"key","brightness","value",0,"feather",.25);
        bridge.call("local_adjust",patch);check(editor.image()==flat&&editor.backward==0);
        patch.put("value",40);bridge.call("local_adjust",patch);
        Bitmap feathered=editor.image();
        for(int y=0;y<64;y++)for(int x=0;x<64;x++){
            if(x<16||x>=48||y<16||y>=48)check(feathered.getPixel(x,y)==flat.getPixel(x,y));
            check(Color.alpha(feathered.getPixel(x,y))==128);
        }
        int edge=Color.red(feathered.getPixel(16,32)),middle=Color.red(feathered.getPixel(32,32));
        check(edge>Color.red(flat.getPixel(16,32))&&edge<middle);
        bridge.call("undo",args());check(editor.image()==flat&&editor.backward==0);
        bridge.call("redo",args());check(editor.image()==feathered);
        editor.open(flat);
        JSONArray triangle=new JSONArray("[[0.125,0.125],[0.875,0.125],[0.125,0.875]]");
        JSONObject polygon=args("points",triangle,"key","brightness","value",40,"feather",.25);
        bridge.call("lasso_adjust",polygon);Bitmap selected=editor.image();
        check(Color.red(selected.getPixel(27,20))>Color.red(selected.getPixel(18,8)));
        check(Color.red(selected.getPixel(18,8))>Color.red(flat.getPixel(18,8)));
        for(int py=0;py<64;py++)for(int px=0;px<64;px++){
            if(px<8||py<8||px+py>=64)check(flat.getPixel(px,py)==selected.getPixel(px,py));
            check(Color.alpha(selected.getPixel(px,py))==128);
        }
        bridge.call("undo",args());check(editor.image()==flat);
        polygon.put("points",new JSONArray("[[0.125,0.125],[0.25,0.25],[0.5,0.5]]"));
        try{bridge.call("lasso_adjust",polygon);throw new AssertionError();}catch(IllegalArgumentException expected){}
        check(editor.image()==flat);
        System.out.println("PASS lasso outside pixels, inward feather, alpha, invalid area and undo");
        System.out.println("PASS rectangle feather, exact outside pixels, alpha, no-op and undo/redo");
        System.out.println("PASS five adjustments: signed/zero, alpha, selection, undo");
        editor.open(b);
        bridge.call("retouch",args("mode","line","points",new JSONArray("[[0.5,0],[0.5,1]]"),"size",.03));
        check(editor.image().getPixel(100,70)==0xff558877);bridge.call("undo",args());check(editor.image()==b);bridge.call("redo",args());
        JSONArray dot=new JSONArray("[[0.5,0.5]]");
        bridge.call("refine_mask",args("mode","erase","points",dot,"size",.2));check(editor.image().getPixel(100,75)==0);
        bridge.call("refine_mask",args("mode","restore","points",dot,"size",.2));check(editor.image().getPixel(100,75)==0xff558877);
        bridge.call("undo",args());
        for(String size:new String[]{"original","one_inch","two_inch"})for(String color:new String[]{"blue","red","white"}){
            bridge.call("id_photo",args("color",color,"size",size));Bitmap out=editor.image();
            check(out.getWidth()==(size.equals("original")?200:size.equals("one_inch")?295:413));
            check(out.getHeight()==(size.equals("original")?150:size.equals("one_inch")?413:579));
            check(out.getPixel(size.equals("original")?100:0,size.equals("original")?75:0)==(color.equals("blue")?0xff438edb:color.equals("white")?Color.WHITE:0xffd62832));
            check(editor.current.restore()==null);bridge.call("undo",args());
        }
        try{bridge.call("retouch",args("mode","line","points",dot));throw new AssertionError();}catch(IllegalArgumentException expected){}
        Bitmap layer=Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888);layer.eraseColor(Color.YELLOW);
        editor.open(b);editor.addLayer(layer,args());check(editor.image().getPixel(100,75)==Color.YELLOW);
        bridge.call("layer_transform",args("x",.25,"y",.5,"scale",.2,"rotation",45));check(editor.image().getPixel(50,75)==Color.YELLOW);
        for(String mode:PhotoLayer.MODES)bridge.call("layer_blend",args("blend",mode));
        bridge.call("layer_opacity",args("opacity",0));check(editor.image().getPixel(50,75)==b.getPixel(50,75));
        bridge.call("undo",args());check(editor.current.layer().opacity()==1);
        editor.open(b);editor.addLayer(layer,args());int bottom=editor.current.layer().id();
        Bitmap blue=Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888);blue.eraseColor(Color.BLUE);
        editor.addLayer(blue,args());int top=editor.current.layer().id();
        check(top!=bottom&&editor.current.stack().info().length()==2&&editor.image().getPixel(100,75)==Color.BLUE);
        int history=editor.backward;
        bridge.call("layer_configure",args("layer_id",top,"index",2));check(editor.backward==history);
        bridge.call("layer_configure",args("layer_id",top,"index",1));check(editor.image().getPixel(100,75)==Color.YELLOW);
        bridge.call("layer_configure",args("layer_id",bottom,"visible",false));check(editor.image().getPixel(100,75)==Color.BLUE);
        bridge.call("layer_opacity",args("layer_id",top,"opacity",0));check(editor.image().getPixel(100,75)==b.getPixel(100,75));
        bridge.call("undo",args());check(editor.image().getPixel(100,75)==Color.BLUE);
        bridge.call("redo",args());check(editor.image().getPixel(100,75)==b.getPixel(100,75));
        bridge.call("layer_transform",args("layer_id",top,"x",.2));
        check(editor.current.stack().layers().get(0).x()==.2&&editor.current.layer().id()==bottom);
        try{bridge.call("layer_configure",args("layer_id",top,"index",3));throw new AssertionError();}catch(IllegalArgumentException expected){}
        bridge.call("adjust",args("key","brightness","value",20));check(editor.current.stack()==null);
        bridge.call("undo",args());check(editor.current.stack().layers().size()==2);
        for(int i=2;i<8;i++)editor.addLayer(blue,args());
        try{editor.addLayer(blue,args());throw new AssertionError();}catch(IllegalStateException expected){}
        check(editor.current.stack().layers().size()==8);
        Bitmap clear=Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888);
        editor.open(clear);editor.addLayer(blue,args("opacity",.5));check(Color.alpha(editor.image().getPixel(10,10))==128);
        System.out.println("PASS layer targeting, order, visibility, opacity, alpha, no-op, undo/redo, flatten and limits");
        Bitmap transparent=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);
        Bitmap semi=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);semi.eraseColor(0x80ff0000);
        editor.open(transparent);editor.addLayer(semi,args("scale",1));int id=editor.current.layer().id();
        JSONObject mask=args("layer_id",id,"mode","hide","points",new JSONArray("[[0.5,0.5]]"),"size",.25,"softness",.5);
        bridge.call("layer_mask",mask);Bitmap hidden=editor.image();
        check(hidden.getPixel(32,32)==0&&hidden.getPixel(8,8)==semi.getPixel(8,8));
        check(Color.alpha(hidden.getPixel(38,32))>0&&Color.alpha(hidden.getPixel(38,32))<128);
        check(editor.current.stack().info().getJSONObject(0).getBoolean("has_mask")&&editor.current.layer().source()==semi&&semi.getPixel(32,32)==0x80ff0000);
        bridge.call("undo",args());check(editor.current.layer().mask()==null&&editor.image().getPixel(32,32)==0x80ff0000);
        bridge.call("redo",args());check(editor.image()==hidden);
        bridge.call("layer_transform",args("layer_id",id,"x",.25,"rotation",90));
        check(editor.image().getPixel(16,32)==0&&editor.image().getPixel(32,32)==0x80ff0000);
        bridge.call("layer_mask",mask.put("mode","restore").put("softness",0));
        check(editor.current.layer().mask()==null&&editor.image().getPixel(16,32)==0x80ff0000);
        bridge.call("layer_mask",mask.put("mode","hide"));
        bridge.call("layer_mask",args("layer_id",id,"mode","clear"));
        check(editor.current.layer().mask()==null&&editor.image().getPixel(16,32)==0x80ff0000);
        int v=editor.version;bridge.call("layer_mask",args("layer_id",id,"mode","clear"));check(v==editor.version);
        Bitmap green=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);green.eraseColor(Color.GREEN);
        editor.open(green);editor.addLayer(semi,args("scale",1,"blend","multiply"));
        PhotoLayer masked=editor.current.layer();int multiplied=editor.image().getPixel(8,8);
        bridge.call("layer_mask",mask.put("layer_id",masked.id()));
        check(editor.image().getPixel(32,32)==Color.GREEN&&editor.image().getPixel(8,8)==multiplied);
        System.out.println("PASS non-destructive layer mask: alpha, feather, restore, clear, transform, multiply, undo and redo");
        System.out.println("PASS layer editing");
        Bitmap odd=Bitmap.createBitmap(37,43,Bitmap.Config.ARGB_8888);odd.eraseColor(0x957433a2);
        editor.addLayer(odd,args("x",.31,"rotation",37,"scale",.83,"opacity",.61,"blend","screen"));
        int oddId=editor.current.layer().id();bridge.call("layer_mask",mask.put("layer_id",oddId));
        editor.addLayer(blue,args("visible",false));int last=editor.current.layer().id();
        String info=editor.current.stack().info().toString();Bitmap before=editor.image();
        var saved=new java.io.ByteArrayOutputStream();Project.write(editor,saved);
        Editor reopened=new Editor(editor.ctx);byte[] file=saved.toByteArray();
        reopened.openProject(new java.io.ByteArrayInputStream(file));
        check(reopened.image().sameAs(before)&&reopened.current.stack().info().toString().equals(info));
        check(reopened.original.sameAs(green)&&reopened.backward==0&&reopened.forward==0);
        reopened.apply("layer_mask",args("layer_id",oddId,"mode","clear"));check(!reopened.image().sameAs(before));
        reopened.apply("undo",args());check(reopened.image().sameAs(before));
        reopened.addLayer(blue,args());check(reopened.current.layer().id()>last);
        Editor.Frame keep=reopened.current;int stamp=reopened.version;
        for(int length:new int[]{0,8,file.length-5,file.length}){
            byte[] broken=java.util.Arrays.copyOf(file,length);if(length==file.length)broken[length-8]^=1;
            try{reopened.openProject(new java.io.ByteArrayInputStream(broken));throw new AssertionError();}catch(java.io.IOException expected){}
            check(reopened.current==keep&&reopened.version==stamp);
        }
        editor.open(odd);editor.apply("adjust",args("key","brightness","value",15));
        editor.apply("stroke",args("mode","erase","points",new JSONArray("[[0.5,0.5]]"),"size",.2));
        saved.reset();Project.write(editor,saved);reopened.openProject(new java.io.ByteArrayInputStream(saved.toByteArray()));
        check(reopened.current.stack()==null&&reopened.current.restore().sameAs(editor.current.restore())&&reopened.original.sameAs(odd)&&reopened.image().sameAs(editor.image()));
        System.out.println("PASS .luma: pixel roundtrip, odd mask stride, hidden layers, transforms, re-edit, history reset, corruption rollback, restore");
        if(argv.length>0){var hit=editor.commons.search("sunset",3).getJSONObject(0);Bitmap asset=editor.commons.load(hit.getString("asset_id"));editor.addLayer(asset,args());System.out.println("PASS Commons "+asset.getWidth()+" x "+asset.getHeight());}
        System.out.println("PASS Android Bridge 51 tools, retouch, matte, undo/redo, 9 photo combinations, line validation");
    }
}
