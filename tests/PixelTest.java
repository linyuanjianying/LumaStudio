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
    void run(){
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
        PixelTest base=new PixelTest();base.pixels=before;pixels=before.clone();
        BrushPixels pen=new BrushPixels(w,h,new double[]{.5,.5},.2,.5);pen.matte(this,null);
        check(pixel(120,80)==0&&pixel(134,80)>>>24>0&&pixel(134,80)>>>24<255&&pixel(140,80)==base.pixel(140,80));
        pen.matte(this,base);check(pixel(120,80)==base.pixel(120,80));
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
