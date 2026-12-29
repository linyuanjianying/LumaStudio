package studio.luma.photo;

final class PortraitLayout {
    final int width,height,w,h;
    final boolean same;
    private int left,top,right,bottom;
    private boolean transparent;
    PortraitLayout(String preset,int w,int h){
        this.w=w;this.h=h;same=preset.equals("original");
        switch(preset){
            case "original" -> {width=w;height=h;}
            case "one_inch" -> {width=295;height=413;}
            case "two_inch" -> {width=413;height=579;}
            default -> throw new IllegalArgumentException("未知证件照规格");
        }
    }
    void scan(BrushPixels.Pixels src){
        int[] row=new int[w];left=w;top=h;right=bottom=0;transparent=false;
        for(int y=0;y<h;y++){
            src.row(y,row);
            for(int x=0;x<w;x++){
                int a=row[x]>>>24;if(a<255)transparent=true;
                if(a==0)continue;
                left=Math.min(left,x);right=Math.max(right,x+1);
                top=Math.min(top,y);bottom=Math.max(bottom,y+1);
            }
        }
        if(right<=left)throw new IllegalArgumentException("画布完全透明，无法生成证件照");
    }
    boolean hasTransparency(){return transparent;}
    float[] placement(){
        if(same)return new float[]{0,0,w,h};
        float scale=Math.min(width/(float)(right-left),height*.95f/(bottom-top));
        float x=(width-scale*(left+right))/2,y=height-scale*bottom;
        return new float[]{x,y,x+w*scale,y+h*scale};
    }
}
