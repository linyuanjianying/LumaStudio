package studio.luma.photo;

import android.graphics.Bitmap;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.*;

/** LUMA v1: gzip, big-endian fields, straight ARGB rows and tightly packed hidden coverage. */
final class Project {
    private static final int MAGIC=0x4c554d41,VERSION=1;
    record Loaded(Bitmap original,Editor.Frame frame,int nextId){}
    static void write(Editor editor,OutputStream stream)throws IOException{
        Editor.Frame f=editor.current;
        if(f==null||stream==null)throw new IOException("无法保存工程");
        LayerStack stack=f.stack();Bitmap base=stack==null?f.image():stack.base();
        try(var out=new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(stream,65536),65536))){
            out.writeInt(MAGIC);out.writeInt(VERSION);picture(out,base);
            out.writeBoolean(editor.original!=base);if(editor.original!=base)picture(out,editor.original);
            Bitmap restore=f.restore();int ref=restore==null?0:restore==base?1:restore==editor.original?2:3;
            out.writeByte(ref);if(ref==3)picture(out,restore);
            out.writeInt(stack==null?0:stack.layers().size());
            if(stack!=null)for(PhotoLayer l:stack.layers()){
                out.writeInt(l.id());out.writeDouble(l.x());out.writeDouble(l.y());out.writeDouble(l.scale());
                out.writeDouble(l.rotation());out.writeDouble(l.opacity());out.writeUTF(l.blend());out.writeBoolean(l.visible());
                picture(out,l.source());Bitmap m=l.mask();out.writeBoolean(m!=null);
                if(m!=null){
                    ByteBuffer bytes=ByteBuffer.allocate(m.getByteCount());m.copyPixelsToBuffer(bytes);
                    for(int y=0;y<m.getHeight();y++)out.write(bytes.array(),y*m.getRowBytes(),m.getWidth());
                }
            }
        }
    }
    private static void picture(DataOutputStream out,Bitmap b)throws IOException{
        int w=b.getWidth(),h=b.getHeight();out.writeInt(w);out.writeInt(h);out.writeBoolean(b.hasAlpha());
        int[] row=new int[w];ByteBuffer bytes=ByteBuffer.allocate(w*4);
        for(int y=0;y<h;y++){
            b.getPixels(row,0,w,0,y,w,1);bytes.asIntBuffer().put(row);out.write(bytes.array());
        }
    }
    private long remaining=144_000_000L;
    private static void require(boolean ok)throws IOException{if(!ok)throw new IOException("工程数据无效或超出支持范围");}
    private Bitmap picture(DataInputStream in,boolean inStack)throws IOException{
        int w=in.readInt(),h=in.readInt();require(w>0&&h>0&&w<=4096&&h<=4096&&(long)w*h<=12_000_000);
        if(inStack)require((remaining-=4L*w*h)>=0);
        boolean alpha=in.readBoolean();Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        int[] row=new int[w];ByteBuffer bytes=ByteBuffer.allocate(w*4);
        for(int y=0;y<h;y++){
            in.readFully(bytes.array());bytes.asIntBuffer().get(row);b.setPixels(row,0,w,0,y,w,1);
        }
        b.setHasAlpha(alpha);return b;
    }
    static Loaded read(InputStream stream)throws IOException{
        if(stream==null)throw new IOException("无法读取工程");
        try(var in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream,65536),65536))){
            require(in.readInt()==MAGIC);
            if(in.readInt()!=VERSION)throw new IOException("不支持此工程版本");
            Project p=new Project();Bitmap base=p.picture(in,true),original=in.readBoolean()?p.picture(in,false):base;
            Bitmap restore=switch(in.readUnsignedByte()){case 0->null;case 1->base;case 2->original;case 3->p.picture(in,false);default->throw new IOException("恢复图无效");};
            require(restore==null||(restore.getWidth()==base.getWidth()&&restore.getHeight()==base.getHeight()));
            int n=in.readInt(),next=1;require(n>=0&&n<=LayerStack.LIMIT);
            ArrayList<PhotoLayer> layers=new ArrayList<>();HashSet<Integer> ids=new HashSet<>();
            for(int i=0;i<n;i++){
                int id=in.readInt();require(id>0&&id<=1_000_000_000&&ids.add(id));next=Math.max(next,id+1);
                double x=in.readDouble(),y=in.readDouble(),scale=in.readDouble(),rotation=in.readDouble(),opacity=in.readDouble();
                String blend=in.readUTF();boolean visible=in.readBoolean();
                require(x>=0&&x<=1&&y>=0&&y<=1&&scale>=.01&&scale<=4&&rotation>=-360&&rotation<=360&&opacity>=0&&opacity<=1&&Arrays.asList(PhotoLayer.MODES).contains(blend));
                Bitmap src=p.picture(in,true),mask=null;
                if(in.readBoolean()){
                    int w=src.getWidth(),h=src.getHeight();require((p.remaining-=(long)((w+3)&~3)*h)>=0);
                    mask=Bitmap.createBitmap(w,h,Bitmap.Config.ALPHA_8);ByteBuffer bytes=ByteBuffer.allocate(mask.getByteCount());
                    for(int y0=0;y0<h;y0++)in.readFully(bytes.array(),y0*mask.getRowBytes(),w);
                    mask.copyPixelsFromBuffer(bytes);
                }
                layers.add(new PhotoLayer(id,src,x,y,scale,rotation,opacity,blend,visible,mask));
            }
            require(in.read()==-1); // Consume the gzip trailer before replacing any editor state.
            LayerStack stack=n==0?null:new LayerStack(base,layers);
            return new Loaded(original,new Editor.Frame(stack==null?base:stack.render(),restore,stack),next);
        }
    }
}
