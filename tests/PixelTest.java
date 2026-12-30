package studio.luma.photo;
import java.util.Arrays;
public final class PixelTest implements BrushPixels.Pixels {
    final int w=240,h=160;int[] pixels=new int[w*h];
    public int pixel(int x,int y){return pixels[y*w+x];}
    public void row(int y,int[] dst){System.arraycopy(pixels,y*w,dst,0,w);}
    public void put(int y,int[] src){System.arraycopy(src,0,pixels,y*w,w);}
    static void check(boolean value){if(!value)throw new AssertionError();}
    static void reject(Runnable r){try{r.run();throw new AssertionError();}catch(IllegalArgumentException expected){}}
    public static void main(String[] args){new PixelTest().run();}
    static void leveling(){
        check(LevelFrame.leveled(0,10,10)==-450&&LevelFrame.leveled(0,-10,-10)==-450);
        check(LevelFrame.leveled(150,10,-10)==600&&LevelFrame.leveled(0,10,0)==0);
        check(LevelFrame.leveled(1700,10,-10)==-1450&&LevelFrame.leveled(-1700,10,10)==1450);
        check(LevelFrame.leveled(0,0,-10)==-900&&LevelFrame.leveled(0,0,10)==-900);
        reject(()->new LevelFrame(4,4,Double.NaN,false));reject(()->new LevelFrame(1,99,45,true));
        reject(()->new LevelFrame(1,99,181,false));reject(()->new LevelFrame(4000,4000,15,true));
        for(int[] size:new int[][]{{1200,1500},{4096,2901},{3464,3464},{1200,31},{32,1400},{77,55},{2,2}}){
            int w=size[0],h=size[1];
            for(double degrees:new double[]{0,.1,-.1,2.5,17,-31,44.99,45,45.01,56,-89.9,90,-90,125,157,179.9,-180,180}){
                double a=Math.toRadians(degrees),c=Math.abs(Math.cos(a)),s=Math.abs(Math.sin(a));
                for(boolean crop:new boolean[]{false,true}){
                    LevelFrame f=new LevelFrame(w,h,degrees,crop);int x=f.width,y=f.height;
                    check(x>0&&y>0&&x<=4096&&y<=4096&&x*y<=12_000_000);
                    if(crop){check(f.scale==1&&c*x+s*y<=w+1e-7&&s*x+c*y<=h+1e-7);}
                    else{check(f.scale<=1&&f.scale>0&&(c*w+s*h)*f.scale<=x+1e-7&&(s*w+c*h)*f.scale<=y+1e-7);}
                    float[] m=f.matrix;
                    check(Math.abs(m[0]*w+m[1]*h+2*m[2]-x)<.002&&Math.abs(m[3]*w+m[4]*h+2*m[5]-y)<.002);
                    if(degrees%90==0)check((degrees%180==0?x==w&&y==h:x==h&&y==w)&&f.scale==1);
                }
            }
        }
        for(int n=1;n<180;n++){
            double a=Math.toRadians(n/2d),c=Math.cos(a),s=Math.sin(a);
            LevelFrame f=new LevelFrame(27,19,n/2d,true);
            for(int x=1;x<=34;x++)for(int y=1;y<=34;y++)
                if(c*x+s*y<=27&&s*x+c*y<=19)check(x*y<=f.width*f.height);
        }
        System.out.println("PASS leveling: line direction, wrap, largest centered crop, full bounds, pixel caps and quarter turns");
    }
    static void perspective(){
        check(new QuadFrame(901,723,QuadFrame.FULL,"auto").unchanged);
        float[] rect={.25f,.125f,.75f,.125f,.75f,.875f,.25f,.875f};
        QuadFrame part=new QuadFrame(480,640,rect,"auto");
        check(!part.unchanged&&part.width==240&&part.height==480&&rect[0]==.25f);
        float[] trap={.2f,.1f,.8f,.1f,1,.9f,0,.9f};
        QuadFrame full=new QuadFrame(1600,1000,trap,"auto");check(full.width==1600&&full.height==862);
        for(String r:QuadFrame.RATIOS){
            for(float[] p:new float[][]{trap,QuadFrame.FULL,{0,0,1,.4f,.52f,1,0,.9f}}){
                QuadFrame f=new QuadFrame(4096,2929,p,r);
                check(f.width>0&&f.height>0&&f.width<=4096&&f.height<=4096&&f.width*f.height<=12_000_000);
                if(r.equals("square"))check(f.width==f.height);
                if(r.startsWith("a4"))check(Math.abs(f.width/(double)f.height-(r.endsWith("portrait")?210d/297:297d/210))<.001);
            }
        }
        for(float[] bad:new float[][]{{0,0},{0,0,1,1,1,0,0,1},{0,0,0,1,1,1,1,0},{0,0,1,0,.3f,.3f,0,1},{0,0,0,0,1,1,0,1},{0,0,Float.NaN,0,1,1,0,1},{0,0,1.1f,0,1,1,0,1}})
            reject(()->new QuadFrame(320,480,bad,"auto"));
        reject(()->new QuadFrame(180,320,rect,"bad"));
        System.out.println("PASS perspective: convex order, invalid points, ratios, bounded dimensions, rectangle and trapezoid");
    }
    void run(){
        perspective();leveling();
        float red=Hsl.center("red");
        check(Hsl.apply(0x80ff0000,red,120,0,0)==0x8000ff00);
        check(Hsl.apply(0xff808080,red,0,100,100)==0xff808080);
        check(Hsl.apply(0xffffff00,red,0,0,-100)==0xffffff00);
        check(Hsl.apply(0xffff0100,red,0,0,-40)>>>16==Hsl.apply(0xffff0001,red,0,0,-40)>>>16);
        reject(()->Hsl.center("orange"));
        int[] lut=ToneCurve.table(64,128,192);
        for(int x=0;x<256;x++)check(lut[x]==x);
        lut=ToneCurve.table(48,128,208);
        check(lut[0]==0&&lut[32]==24&&lut[64]==48&&lut[192]==208&&lut[255]==255);
        check(ToneCurve.apply(0x7f4040c0,ToneCurve.mask("green"),lut)==0x7f4030c0);
        reject(()->ToneCurve.table(-1,128,192));
        for(int i=0;i<w*h;i++)pixels[i]=0xff000066|((i%w)<<16)|((i/w)<<8);
        int[] before=pixels.clone();
        for(int x=5;x<235;x++)pixels[w*80+x]=0xffff0000;
        new BrushPixels(w,h,new double[]{0,.5,1,.5},.025,0).heal(this);
        for(int i=0;i<pixels.length;i++)check(Math.abs(((pixels[i]>>16)&255)-i%w)<=1&&((pixels[i]>>8)&255)==i/w);
        Arrays.fill(pixels,0xff6784ab);for(int y=0;y<h;y++)pixels[y*w+y]=0xff010101;
        new BrushPixels(w,h,new double[]{0,0,.25,.375,2./3,1},.045,0).heal(this);
        for(int c:pixels)check(c==0xff6784ab);
        PixelTest base=new PixelTest();base.pixels=before.clone();pixels=before.clone();
        BrushPixels pen=new BrushPixels(w,h,new double[]{.5,.5},.2,.5);pen.matte(this,null);
        check(pixel(120,80)==0&&pixel(134,80)>>>24>0&&pixel(134,80)>>>24<255&&pixel(140,80)==base.pixel(140,80));
        pen.matte(this,base);check(pixel(120,80)==base.pixel(120,80));
        // A diagonal donor overlaps its destination: later rows must still use the snapshot.
        pixels=before.clone();BrushPixels path=new BrushPixels(w,h,new double[]{.25,.25,.75,.75},.15,0);
        check(path.stamp(this,base,-3,-2,1));
        for(int i=0;i<=40;i++)check(pixel(60+3*i,40+2*i)==base.pixel(57+3*i,38+2*i));
        check(pixel(120,20)==base.pixel(120,20)&&Arrays.equals(before,base.pixels));
        pixels=before.clone();check(!pen.stamp(this,base,0,0,1)&&!pen.stamp(this,base,-60,0,0));
        check(pen.stamp(this,base,-120,-80,1));
        check(pixel(119,80)==base.pixel(119,80)&&pixel(120,79)==base.pixel(120,79));
        check(pixel(120,80)==base.pixel(0,0)&&pixel(134,80)!=base.pixel(14,0)&&pixel(134,80)!=base.pixel(134,80));
        Arrays.fill(base.pixels,0xff0000ff);Arrays.fill(base.pixels,0,40*w,0xffff0000);
        pixels=base.pixels.clone();BrushPixels backtrack=new BrushPixels(w,h,new double[]{.4,.5,.6,.5,.4,.5},.1,0);
        check(backtrack.stamp(this,base,0,-60,.5));check(pixel(120,80)==0xff800080);
        Arrays.fill(base.pixels,0,40*w,0);pixels=base.pixels.clone();check(!pen.stamp(this,base,0,-60,1));
        base.pixels[20*w+120]=0x80ff0000;check(pen.stamp(this,base,0,-60,1));check(pixel(120,80)==0xff80007f);
        base.pixels[80*w+120]=0;pixels=base.pixels.clone();check(pen.stamp(this,base,0,-60,.5));check(pixel(120,80)==0x40ff0000);
        reject(()->pen.stamp(this,base,1,0,Double.NaN));
        System.out.println("PASS clone stamp snapshot, overlap, clipping, feather, opacity, transparency and no-op");
        reject(()->new BrushPixels(w,h,new double[]{Double.NaN,1},.02,0));
        reject(()->new BrushPixels(w,h,new double[]{0,1.1},.02,0));
        reject(()->new BrushPixels(4096,4096,new double[]{0,0},.02,0));
        reject(()->new BrushPixels(w,h,new double[4098],.02,0));
        Arrays.fill(pixels,0);PortraitLayout p=new PortraitLayout("two_inch",w,h);reject(()->p.scan(this));
        for(int y=10;y<150;y++)Arrays.fill(pixels,y*w+20,y*w+90,0xff123456);
        p.scan(this);float[] rect=p.placement();float k=(rect[2]-rect[0])/w;
        check(p.hasTransparency()&&p.width==413&&p.height==579&&Math.abs((rect[3]-rect[1])/h-k)<.0001&&Math.abs(rect[0]+55*k-206.5)<.0001&&Math.abs(rect[1]+150*k-579)<.0001);
        System.out.println("PASS gradient wire, diagonal, edges, soft erase/restore, invalid input, portrait bounds");
    }
}
