package studio.luma.photo;

import java.util.Arrays;

/** Straight ARGB, pixel centers at (x+.5,y+.5). Never use synthesized pixels as donors. */
final class BrushPixels {
    interface Pixels {
        void row(int y,int[] dst);
        int pixel(int x,int y);
        void put(int y,int[] src);
    }
    private final int w,h;
    private final byte[] coverage;
    private final int[] left,right;
    private long checks;
    private int count;

    BrushPixels(int w,int h,double[] xy,double size,double softness) {
        if(w<1||h<1||w>4096||h>4096||(long)w*h>12_000_000)throw new IllegalArgumentException("画布太大，请先缩小");
        if(xy==null||xy.length<2||xy.length>4096||xy.length%2!=0)throw new IllegalArgumentException("需要 1–2048 个坐标点");
        for(double v:xy)if(!(v>=0&&v<=1))throw new IllegalArgumentException("坐标必须在 0–1 之间");
        if(!(size>=.002&&size<=.35&&softness>=0&&softness<=1))throw new IllegalArgumentException("笔宽或柔边无效");
        this.w=w;this.h=h;
        coverage=new byte[w*h];left=new int[h];right=new int[h];Arrays.fill(left,w);
        double radius=Math.max(.8,size*Math.min(w,h)/2);
        double ax=xy[0]*w,ay=xy[1]*h;
        for(int i=xy.length==2?0:2;i<xy.length;i+=2){
            double bx=xy[i]*w,by=xy[i+1]*h;
            // Bound the work for diagonals by testing short, overlapping capsules.
            int steps=Math.max(1,(int)Math.ceil(Math.hypot(bx-ax,by-ay)/Math.max(12,radius)));
            double x=ax,y=ay;
            for(int j=1;j<=steps;j++){
                double u=ax+(bx-ax)*j/steps,v=ay+(by-ay)*j/steps;
                capsule(x,y,u,v,radius,softness);x=u;y=v;
            }
            ax=bx;ay=by;
        }
        if(count==w*h)throw new IllegalArgumentException("笔迹覆盖整个画布，请缩小笔宽");
    }
    private void capsule(double ax,double ay,double bx,double by,double radius,double softness){
        int x0=Math.max(0,(int)(Math.min(ax,bx)-radius)),x1=Math.min(w-1,(int)(Math.max(ax,bx)+radius));
        int y0=Math.max(0,(int)(Math.min(ay,by)-radius)),y1=Math.min(h-1,(int)(Math.max(ay,by)+radius));
        checks+=(long)(x1-x0+1)*(y1-y0+1);
        if(checks>64_000_000L)throw tooLarge();
        double dx=bx-ax,dy=by-ay,length2=dx*dx+dy*dy;
        for(int y=y0;y<=y1;y++)for(int x=x0;x<=x1;x++){
            int k=y*w+x;
            if(coverage[k]==-1)continue;
            double px=x+.5-ax,py=y+.5-ay;
            double t=length2==0?0:Math.max(0,Math.min(1,(px*dx+py*dy)/length2));
            px-=t*dx;py-=t*dy;
            double d2=px*px+py*py;
            if(d2>radius*radius)continue;
            int a=255;
            if(softness>0){double f=Math.min(1,(radius-Math.sqrt(d2))/(softness*radius));a=(int)Math.round(255*f*f*(3-2*f));}
            if(a<=(coverage[k]&255))continue;
            if(coverage[k]==0&&++count>2_400_000)throw tooLarge();
            coverage[k]=(byte)a;left[y]=Math.min(x,left[y]);right[y]=Math.max(x+1,right[y]);
        }
    }
    private static IllegalArgumentException tooLarge(){return new IllegalArgumentException("单笔区域过大或路径过长，请分几笔操作");}

    // Returns unchanged, edited, or fully visible (no mask needed).
    int alpha(byte[] alpha,int stride,boolean restore){
        boolean changed=false;
        for(int y=0;y<h;y++)for(int x=left[y];x<right[y];x++){
            int k=y*stride+x,old=alpha[k]&255,a=coverage[y*w+x]&255;
            int next=restore?(old*(255-a)+127)/255:old+((255-old)*a+127)/255;
            changed|=next!=old;alpha[k]=(byte)next;
        }
        if(!changed)return 0;
        if(restore){for(int y=0;y<h;y++)for(int x=0;x<w;x++)if(alpha[y*stride+x]!=0)return 1;return 2;}
        return 1;
    }
    void matte(Pixels target,Pixels source){
        int[] row=new int[w],base=new int[w];
        for(int y=0;y<h;y++)if(right[y]>left[y]){
            target.row(y,row);if(source!=null)source.row(y,base);
            for(int x=left[y];x<right[y];x++){
                int a=coverage[y*w+x]&255;
                if(a!=0)row[x]=mix(row[x],base[x],a/255.0);
            }
            target.put(y,row);
        }
    }
    // Sample the pre-stroke image. Overlapping dabs use the maximum coverage, not repeated paint.
    boolean stamp(Pixels target,Pixels original,int dx,int dy,double opacity){
        if(target==original||!(opacity>=0&&opacity<=1))throw new IllegalArgumentException("仿制参数无效");
        if(opacity==0||(dx==0&&dy==0))return false;
        int[] row=new int[w],source=new int[w];boolean changed=false;
        for(int y=Math.max(0,-dy);y<Math.min(h,h-dy);y++){
            int l=Math.max(left[y],-dx),r=Math.min(right[y],w-dx);
            if(l>=r)continue;
            original.row(y,row);original.row(y+dy,source);boolean dirty=false;
            for(int x=l;x<r;x++){
                int a=coverage[y*w+x]&255,src=source[x+dx];
                if(a==0||(src>>>24)==0)continue;
                int dst=row[x];
                double fg=(src>>>24)*opacity*(a/255.0),bg=(dst>>>24)*(1-fg/255),alpha=fg+bg;
                if(alpha<.5)continue;
                int result=((int)(alpha+.5)<<24)
                    |((int)((((src>>16)&255)*fg+((dst>>16)&255)*bg)/alpha+.5)<<16)
                    |((int)((((src>>8)&255)*fg+((dst>>8)&255)*bg)/alpha+.5)<<8)
                    |(int)(((src&255)*fg+(dst&255)*bg)/alpha+.5);
                if(result!=dst){row[x]=result;dirty=true;}
            }
            if(dirty){target.put(y,row);changed=true;}
        }
        return changed;
    }
    void heal(Pixels target){
        int[] row=new int[w],top=new int[w],bottom=new int[w],above=new int[w],below=new int[w];
        boolean sampled=false;
        for(int y=0;y<h;y++)if(right[y]>left[y]){
            target.row(y,row);
            for(int l=left[y];l<right[y];){
                if(coverage[y*w+l]==0){l++;continue;}
                int r=l+1;while(r<w&&coverage[y*w+r]!=0)r++;
                int a=l==0?0:row[l-1],b=r==w?0:row[r];
                double horizontal=weight(a,b,r-l+1);
                for(int x=l;x<r;x++){
                    if(bottom[x]<=y){
                        int end=y+1;while(end<h&&coverage[end*w+x]!=0)end++;
                        top[x]=y-1;bottom[x]=end;
                        above[x]=y==0?0:target.pixel(x,y-1);
                        below[x]=end==h?0:target.pixel(x,end);
                    }
                    int c=above[x],d=below[x];
                    double vertical=weight(c,d,bottom[x]-top[x]);
                    if(horizontal+vertical==0||(row[x]>>>24)==0)continue;
                    int lr=pair(a,b,(x-l+1.0)/(r-l+1));
                    int tb=pair(c,d,(y-top[x])/(double)(bottom[x]-top[x]));
                    int value=mix(lr,tb,vertical/(horizontal+vertical));
                    row[x]=(row[x]&0xff000000)|(value&0xffffff);sampled=true;
                }
                l=r;
            }
            target.put(y,row);
        }
        if(!sampled)throw new IllegalArgumentException("周边没有可采样的可见像素，请缩小范围");
    }
    // Prefer short crossings and similar endpoints (interpolate across a wire, not along it).
    private static double weight(int a,int b,int span){
        if((a>>>24)==0||(b>>>24)==0)return ((a|b)>>>24)==0?0:.12/(span*span);
        int error=Math.abs((a&255)-(b&255))+Math.abs(((a>>8)&255)-((b>>8)&255))+Math.abs(((a>>16)&255)-((b>>16)&255));
        return 1.0/((double)span*span*(1+error/60.0));
    }
    private static int pair(int a,int b,double t){return (a>>>24)==0?b:(b>>>24)==0?a:mix(a,b,t);}
    private static int mix(int a,int b,double t){
        if(t<=0)return a;if(t>=1)return b;
        double p=(a>>>24)*(1-t),q=(b>>>24)*t,alpha=p+q;
        if(alpha<.5)return 0;
        return ((int)(alpha+.5)<<24)|((int)((((a>>16)&255)*p+((b>>16)&255)*q)/alpha+.5)<<16)
                |((int)((((a>>8)&255)*p+((b>>8)&255)*q)/alpha+.5)<<8)|(int)(((a&255)*p+(b&255)*q)/alpha+.5);
    }
}
