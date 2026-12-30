package studio.luma.photo;

import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.json.*;
import static studio.luma.photo.Editor.args;

/** Private per-installation catalog. All operations run on the serial editor worker. */
final class Presets {
    static final int LIMIT=40;
    private final File file;
    Presets(File dir){file=new File(dir,"color-presets-v1.json");}
    static String name(String raw){
        String s=raw.trim();
        if(s.isEmpty()||s.codePointCount(0,s.length())>24||s.matches("(?s).*[\\p{Cntrl}\\p{Cf}\\p{Cs}].*"))
            throw new IllegalArgumentException("请输入 1–24 个字，不要换行或使用控制字符");
        return s;
    }
    LinkedHashMap<String,Recipe> list()throws IOException{
        LinkedHashMap<String,Recipe> all=new LinkedHashMap<>();
        if(!file.exists())return all;
        if(file.length()>512*1024)throw new IOException("预设文件过大，未修改");
        try{
            JSONArray array=new JSONArray(new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8));
            if(array.length()>LIMIT)throw new JSONException("limit");
            for(int i=0;i<array.length();i++){
                JSONObject o=array.getJSONObject(i);
                if(!(o.get("name") instanceof String n)||all.put(name(n),Recipe.read(o.getJSONArray("steps")))!=null)throw new JSONException("name");
            }
        }catch(JSONException|IllegalArgumentException e){throw new IOException("预设文件损坏，未覆盖原文件",e);}
        return all;
    }
    Recipe get(String n)throws IOException{
        Recipe r=list().get(name(n));if(r==null)throw new IllegalArgumentException("找不到此预设，请刷新列表");return r;
    }
    private void write(Map<String,Recipe> all)throws IOException{
        JSONArray out=new JSONArray();all.forEach((n,r)->out.put(args("name",n,"steps",r.json())));
        Path target=file.toPath(),temp=target.resolveSibling(file.getName()+".tmp");
        try{
            try(FileOutputStream s=new FileOutputStream(temp.toFile())){
                s.write(out.toString().getBytes(StandardCharsets.UTF_8));s.getFD().sync();
            }
            Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(temp);}
    }
    void save(String raw,Recipe recipe)throws IOException{
        String n=name(raw);if(recipe.empty())throw new IllegalArgumentException("请先进行全图调色或应用滤镜");
        var all=list();if(all.containsKey(n))throw new IllegalArgumentException("名称已存在，请换一个名称");
        if(all.size()>=LIMIT)throw new IllegalArgumentException("最多保存 40 个预设，请先删除不再使用的预设");
        all.put(n,recipe);write(all);
    }
    void remove(String n,Recipe expected)throws IOException{
        var all=list();Recipe old=all.get(n);
        if(old==null||!old.steps.equals(expected.steps))throw new IllegalStateException("预设已变化，请重新打开");
        all.remove(n);write(all);
    }
    JSONObject tool(Editor ed,String op,JSONObject a)throws Exception{
        Recipe active=ed.current==null?Recipe.EMPTY:ed.current.recipe();
        if(op.equals("preset_save")){
            if(active.truncated)throw new IllegalStateException("本次调色超过 32 步，请在映简中勾选保存的步骤");
            String n=name(a.getString("name"));save(n,active);return args("saved",true,"name",n,"steps",active.json());
        }
        JSONArray catalog=new JSONArray();list().forEach((n,r)->catalog.put(args("name",n,"steps",r.json())));
        return args("presets",catalog,"current_steps",active.json(),"truncated",active.truncated);
    }
}
