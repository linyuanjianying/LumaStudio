package studio.luma.photo;

/** Clockwise corners in normalized image coordinates: TL, TR, BR, BL. */
final class QuadFrame {
    static final String[] RATIOS={"auto","a4_portrait","a4_landscape","square"};
    static final float[] FULL={0,0,1,0,1,1,0,1};
    final int width,height;
    final boolean unchanged;
    final float[] source;

    QuadFrame(int w,int h,float[] points,String ratio){
        if(w<2||h<2||w>4096||h>4096||(long)w*h>12_000_000)throw new IllegalArgumentException("图片尺寸不适合透视矫正");
        if(points==null||points.length!=8)throw new IllegalArgumentException("请指定四个角");
        source=points.clone();
        for(int i=0;i<8;i++){
            if(!(source[i]>=0&&source[i]<=1))throw new IllegalArgumentException("角点必须在照片内");
            source[i]*=i%2==0?w:h;
        }
        double[] edge=new double[4];
        for(int i=0;i<8;i+=2){
            int j=(i+2)%8,k=(i+4)%8;
            double ax=source[j]-source[i],ay=source[j+1]-source[i+1],bx=source[k]-source[j],by=source[k+1]-source[j+1];
            double len=edge[i/2]=Math.hypot(ax,ay);
            if(len<1)throw new IllegalArgumentException("角点太近，请拉开距离");
            if(ax*by-ay*bx<Math.max(1,len*Math.hypot(bx,by)*.01))
                throw new IllegalArgumentException("四边不能交叉或内凹，请移回角点");
        }
        double ew=Math.max(edge[0],edge[2]),eh=Math.max(edge[1],edge[3]);
        double r=switch(ratio){
            case "auto" -> ew/eh;
            case "a4_portrait" -> 210d/297;
            case "a4_landscape" -> 297d/210;
            case "square" -> 1;
            default -> throw new IllegalArgumentException("未知的矫正比例");
        };
        // Use opposite-edge lengths as an estimate, not a claim about real-world dimensions.
        double x=Math.sqrt(ew*eh*r),y=Math.sqrt(ew*eh/r);
        double fit=Math.min(1,Math.min(4096/Math.max(x,y),Math.sqrt(12_000_000d/(x*y))));
        int u=(int)Math.round(x*fit),v=(int)Math.round(y*fit);
        if((long)u*v>12_000_000){u=(int)Math.floor(x*fit);v=(int)Math.floor(y*fit);}
        if(u<2||v<2)throw new IllegalArgumentException("选区太窄，请拉开角点");
        width=u;height=v;
        unchanged=w==u&&h==v&&java.util.Arrays.equals(points,FULL);
    }
}
