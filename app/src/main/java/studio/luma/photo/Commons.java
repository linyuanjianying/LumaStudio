package studio.luma.photo;

import android.graphics.*;
import android.net.Uri;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import org.json.*;
import static studio.luma.photo.Editor.args;

/** Worker-confined catalog. Never accept a client URL. */
final class Commons {
    private final LinkedHashMap<String,String> links=new LinkedHashMap<>();
    private static byte[] get(String url,int cap) throws Exception {
        if(!url.startsWith("https://commons.wikimedia.org/w/api.php?")&&!url.startsWith("https://upload.wikimedia.org/wikipedia/commons/")&&!url.startsWith("https://thumb.wikimedia.org/wikipedia/commons/"))throw new IOException("非 Commons 地址");
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(6500);c.setReadTimeout(12000);
        c.setRequestProperty("User-Agent","LumaStudio/1.7 (Android; studio.luma.photo)");
        try {
            if(c.getResponseCode()!=200)throw new IOException("Commons HTTP "+c.getResponseCode());
            try(InputStream in=c.getInputStream();ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
                byte[] block=new byte[16384];int n;
                while((n=in.read(block))!=-1){if(bytes.size()+n>cap)throw new IOException("素材过大，请换一张");bytes.write(block,0,n);}
                return bytes.toByteArray();
            }
        }finally{c.disconnect();}
    }
    static String metadata(JSONObject info,String key){
        JSONObject meta=info.optJSONObject("extmetadata");JSONObject field=meta==null?null:meta.optJSONObject(key);
        if(field==null)return "请核对来源页";
        String text=field.optString("value").replaceAll("<[^>]*>"," ").replaceAll("\\s+"," ").trim();
        return text.substring(0,Math.min(text.length(),180));
    }
    JSONArray search(String q,int limit)throws Exception{
        q=q.trim();if(q.isEmpty()||q.length()>100)throw new IllegalArgumentException("关键词需 1–100 字");
        String api="https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&generator=search&gsrnamespace=6&gsrlimit=12&prop=imageinfo&iiprop=url%7Cmime%7Cextmetadata&iiextmetadatafilter=Artist%7CLicenseShortName&iiurlwidth=1280&iiurlheight=1280&gsrsearch="+Uri.encode(q+" filetype:bitmap");
        JSONObject data=new JSONObject(new String(get(api,1048576),"UTF-8"));
        if(data.has("error"))throw new IOException("Commons 查询失败，请稍后重试");
        JSONArray out=new JSONArray();if(!data.has("query"))return out;
        JSONArray pages=data.getJSONObject("query").getJSONArray("pages");
        ArrayList<JSONObject> sorted=new ArrayList<>();for(int i=0;i<pages.length();i++)sorted.add(pages.getJSONObject(i));
        sorted.sort(Comparator.comparingInt(p->p.optInt("index")));
        for(JSONObject p:sorted){
            JSONArray info=p.optJSONArray("imageinfo");if(info==null||info.length()==0)continue;
            JSONObject f=info.getJSONObject(0);if(!f.optString("mime").matches("image/(jpeg|png|webp)"))continue;
            String url=f.optString("thumburl",f.optString("url"));if(!url.startsWith("https://upload.wikimedia.org/wikipedia/commons/")&&!url.startsWith("https://thumb.wikimedia.org/wikipedia/commons/"))continue;
            String id=UUID.randomUUID().toString();links.put(id,url);if(links.size()>48)links.remove(links.keySet().iterator().next());
            out.put(args("asset_id",id,"title",p.optString("title"),"source","https://commons.wikimedia.org/?curid="+p.getLong("pageid"),"artist",metadata(f,"Artist"),"license",metadata(f,"LicenseShortName")));
            if(out.length()>=limit)break;
        }return out;
    }
    Bitmap load(String id)throws Exception{
        String url=links.get(id);if(url==null)throw new IllegalArgumentException("素材已失效，请重新搜索");
        return Editor.decode(ImageDecoder.createSource(ByteBuffer.wrap(get(url,8388608))));
    }
}
