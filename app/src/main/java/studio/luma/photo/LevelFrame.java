package studio.luma.photo;

/** Centered rotation in pixel-edge coordinates. Preview and export use this same frame. */
final class LevelFrame {
    private static final int SIDE=4096,PIXELS=12_000_000;
    final int width,height;
    final boolean crop;
    final double scale;
    final float[] matrix;

    LevelFrame(int w,int h,double degrees,boolean crop){
        if(!fits(w,h))throw new IllegalArgumentException("原图尺寸超出限制");
        if(!(degrees>=-180&&degrees<=180))throw new IllegalArgumentException("旋转角度应在 -180° 到 180° 之间");
        this.crop=crop;
        double radians=Math.toRadians(degrees),cos=Math.cos(radians),sin=Math.sin(radians);
        // Avoid a phantom row/column at exact quarter turns.
        if(degrees%90==0){cos=Math.rint(cos);sin=Math.rint(sin);}
        double c=Math.abs(cos),s=Math.abs(sin);
        if(c==0||s==0){
            width=c==0?h:w;height=c==0?w:h;scale=1;
        }else if(crop){
            // Inverse-rotate the four corners. For each whole-pixel width x, both
            // c*x+s*y <= w and s*x+c*y <= h must hold. No special case at 45°.
            int bestW=0,bestH=0;
            int maxW=Math.min(SIDE,(int)Math.min(w/c,h/s));
            for(int x=1;x<=maxW;x++){
                int y=Math.min(SIDE,(int)Math.min((w-c*x)/s,(h-s*x)/c));
                if(x*y>bestW*bestH){bestW=x;bestH=y;}
            }
            if(bestW==0)throw new IllegalArgumentException("图片太窄，请关闭自动裁边");
            width=bestW;height=bestH;scale=1;
        }else{
            double bw=c*w+s*h,bh=s*w+c*h;
            double k=1;
            if(!fits(Math.ceil(bw),Math.ceil(bh))){
                // The rounded canvas, not just its continuous area, must fit the editor.
                double lo=0,hi=1;
                for(int i=0;i<40;i++){
                    double mid=(lo+hi)/2;
                    if(fits(Math.ceil(bw*mid),Math.ceil(bh*mid)))lo=mid;else hi=mid;
                }
                k=lo;
            }
            width=(int)Math.ceil(bw*k);height=(int)Math.ceil(bh*k);scale=k;
        }
        double a=cos*scale,b=sin*scale;
        matrix=new float[]{(float)a,(float)-b,(float)((width-a*w+b*h)/2),
            (float)b,(float)a,(float)((height-b*w-a*h)/2),0,0,1};
    }
    private static boolean fits(double w,double h){return w>=1&&h>=1&&w<=SIDE&&h<=SIDE&&w*h<=PIXELS;}

    // Angle of a user-drawn horizon on the already rotated preview. Direction is irrelevant.
    static int leveled(int tenths,double dx,double dy){
        if(dx==0&&dy==0)return tenths;
        if(dx<0||(dx==0&&dy<0)){dx=-dx;dy=-dy;}
        int angle=tenths-(int)Math.round(Math.toDegrees(Math.atan2(dy,dx))*10);
        return angle>1800?angle-3600:angle< -1800?angle+3600:angle;
    }
}
