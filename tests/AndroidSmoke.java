package studio.luma.photo;
import android.graphics.*;
import android.content.*;
import org.json.*;
import static studio.luma.photo.Editor.args;
public final class AndroidSmoke {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] argv)throws Exception {
        Editor editor=new Editor(new ContextWrapper(null){@Override public Context getApplicationContext(){return this;}});
        Bridge bridge=new Bridge((name,a)->{editor.apply(name,a);return args();});
        check(bridge.tools().length()==38);
        Bitmap b=Bitmap.createBitmap(200,150,Bitmap.Config.ARGB_8888);b.eraseColor(0xff558877);b.setHasAlpha(false);
        for(int y=0;y<150;y++)b.setPixel(100,y,Color.RED);editor.open(b);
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
        System.out.println("PASS layer editing");
        if(argv.length>0){var hit=editor.commons.search("sunset",3).getJSONObject(0);Bitmap asset=editor.commons.load(hit.getString("asset_id"));editor.addLayer(asset,args());System.out.println("PASS Commons "+asset.getWidth()+" x "+asset.getHeight());}
        System.out.println("PASS Android Bridge 38 tools, retouch, matte, undo/redo, 9 photo combinations, line validation");
    }
}
