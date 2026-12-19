package com.rex.iptv;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/** Link downloads with yt-dlp (youtubedl-android). Called through reflection so the app
 *  builds even if the library's Kotlin surface changes; a missing piece shows as an error. */
final class Ytdl {
    static final String PKG="com.yausername.youtubedl_android.";
    static volatile boolean ready=false;
    static final Object initLock=new Object();

    static class Job {
        String id="", url="", title="", mode="", status="queued", file="", uri="", error="";
        String referer="", ua="", cookie="", name="", pic=""; int height=0; long size=0; // browser videos: the page's headers, our name, the chosen quality
        volatile float progress=0; volatile long eta=-1; volatile String line="";
        JSONObject toJson() throws Exception { JSONObject o=new JSONObject();
            o.put("id",id).put("url",url).put("title",title).put("mode",mode).put("status",status).put("file",file).put("uri",uri).put("error",error)
             .put("ref",referer).put("ua",ua).put("name",name).put("h",height).put("size",size).put("pic",pic); return o; }
        static Job from(JSONObject o){ Job j=new Job(); j.id=o.optString("id"); j.url=o.optString("url"); j.title=o.optString("title");
            j.mode=o.optString("mode"); j.status=o.optString("status"); j.file=o.optString("file"); j.uri=o.optString("uri"); j.error=o.optString("error");
            j.referer=o.optString("ref"); j.ua=o.optString("ua"); j.name=o.optString("name"); j.height=o.optInt("h"); j.size=o.optLong("size"); j.pic=o.optString("pic");
            if("running".equals(j.status)||"queued".equals(j.status)){ j.status="failed"; j.error="Stopped when the app closed"; } return j; }
    }
    static final List<Job> jobs=new ArrayList<>();
    static Runnable listener;

    static Object yt() throws Exception { return Class.forName(PKG+"YoutubeDL").getField("INSTANCE").get(null); }

    static void init(Context c) throws Exception {
        synchronized(initLock){
            if(ready) return;
            Object y=yt();
            y.getClass().getMethod("init",Context.class).invoke(y,c.getApplicationContext());
            try{ Class<?> f=Class.forName("com.yausername.ffmpeg.FFmpeg"); Object fi=f.getField("INSTANCE").get(null);
                f.getMethod("init",Context.class).invoke(fi,c.getApplicationContext()); }catch(Throwable ignored){}
            ready=true;
        }
    }
    static Object request(String url,String[]... opts) throws Exception {
        Class<?> rc=Class.forName(PKG+"YoutubeDLRequest");
        Object r=rc.getConstructor(String.class).newInstance(url);
        Method two=rc.getMethod("addOption",String.class,String.class), one=rc.getMethod("addOption",String.class);
        for(String[] o:opts){ if(o.length==1) one.invoke(r,o[0]); else two.invoke(r,o[0],o[1]); }
        return r;
    }
    static String cause(Throwable t){
        while(t instanceof java.lang.reflect.InvocationTargetException&&t.getCause()!=null) t=t.getCause();
        String m=t.getMessage(); if(m==null) m=t.getClass().getSimpleName();
        String[] lines=m.trim().split("\n"); String last=lines[lines.length-1];
        return last.replace("ERROR: ","").trim();
    }
    /** {streamUrl, title} to watch now. */
    static String[] watchUrl(Context c,String url) throws Exception {
        init(c);
        Object y=yt();
        Object req=request(url,new String[]{"-f","b[height<=1080]/b/bv*+ba"},new String[]{"--no-playlist"});
        Object info=y.getClass().getMethod("getInfo",Class.forName(PKG+"YoutubeDLRequest")).invoke(y,req);
        String u=(String)info.getClass().getMethod("getUrl").invoke(info);
        String t=(String)info.getClass().getMethod("getTitle").invoke(info);
        if(u==null||u.isEmpty()) throw new Exception("No playable stream found");
        return new String[]{u,t==null?url:t};
    }
    static File outDir(Context c){ File d=new File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),"ReXIPTV"); d.mkdirs(); return d; }

    static void run(Context c,Job j){
        j.status="running"; changed(c);
        try{
            init(c);
            Object y=yt();
            List<String[]> o=new ArrayList<>();
            o.add(new String[]{"--no-playlist"}); o.add(new String[]{"--no-mtime"});
            String nm=j.name==null?"":j.name.replaceAll("[\\\\/:*?\"<>|%]"," ").trim();
            o.add(new String[]{"-o",outDir(c).getAbsolutePath()+(nm.isEmpty()?"/%(title).100B [%(id)s].%(ext)s":"/"+nm+".%(ext)s")});
            if(!j.referer.isEmpty()) o.add(new String[]{"--referer",j.referer});
            if(!j.ua.isEmpty()) o.add(new String[]{"--user-agent",j.ua});
            if(!j.cookie.isEmpty()) o.add(new String[]{"--add-header","Cookie:"+j.cookie});
            if(!j.referer.isEmpty()){ try{ android.net.Uri ru=android.net.Uri.parse(j.referer); o.add(new String[]{"--add-header","Origin:"+ru.getScheme()+"://"+ru.getHost()}); }catch(Throwable ignored){} }
            o.add(new String[]{"--concurrent-fragments","8"}); o.add(new String[]{"--buffer-size","1M"}); o.add(new String[]{"--retries","10"}); o.add(new String[]{"--fragment-retries","10"});
            o.add(new String[]{"--print","after_move:filepath"}); o.add(new String[]{"--no-simulate"});
            o.add(new String[]{"--progress"}); o.add(new String[]{"--newline"});
            switch(j.mode){
                case "audio": o.add(new String[]{"-f","ba/b"}); o.add(new String[]{"-x"}); o.add(new String[]{"--audio-format","mp3"}); break;
                case "720": o.add(new String[]{"-f","bv*[height<=720]+ba/b[height<=720]/b"}); o.add(new String[]{"--merge-output-format","mp4"}); break;
                case "480": o.add(new String[]{"-f","bv*[height<=480]+ba/b[height<=480]/b"}); o.add(new String[]{"--merge-output-format","mp4"}); break;
                case "pick": { String cap=j.height>0?"[height<="+j.height+"]":"";
                    o.add(new String[]{"-f","bv*"+cap+"+ba/b"+cap+"/b"}); o.add(new String[]{"--merge-output-format","mp4"}); o.add(new String[]{"--remux-video","mp4"}); break; }
                case "page": { String cap=j.height>0?"[height<="+j.height+"]":""; // a page video (HLS/DASH): picture + sound joined into one MP4
                    o.add(new String[]{"-f","bv*"+cap+"+ba/b"+cap+"/bv*+ba/b"}); o.add(new String[]{"--hls-use-mpegts"});
                    o.add(new String[]{"--merge-output-format","mp4"}); o.add(new String[]{"--remux-video","mp4"});
                    o.add(new String[]{"--postprocessor-args","ffmpeg:-fflags +genpts -avoid_negative_ts make_zero -movflags +faststart"}); break; }
                default: o.add(new String[]{"-f","bv*[height<=1080]+ba/b[height<=1080]/b"}); o.add(new String[]{"--merge-output-format","mp4"});
            }
            Object req=request(j.url,o.toArray(new String[0][]));
            Class<?> f3=Class.forName("kotlin.jvm.functions.Function3");
            Object unit=Class.forName("kotlin.Unit").getField("INSTANCE").get(null);
            final long[] last={0};
            Object cb=Proxy.newProxyInstance(f3.getClassLoader(),new Class<?>[]{f3},(p,m,a)->{
                if("invoke".equals(m.getName())&&a!=null&&a.length==3){
                    try{ j.progress=((Number)a[0]).floatValue(); j.eta=((Number)a[1]).longValue(); j.line=String.valueOf(a[2]); }catch(Throwable ignored){}
                    long now=System.currentTimeMillis(); if(now-last[0]>700){ last[0]=now; changed(c); }
                    return unit;
                }
                if("hashCode".equals(m.getName())) return System.identityHashCode(p);
                if("equals".equals(m.getName())) return p==(a==null?null:a[0]);
                if("toString".equals(m.getName())) return "ReXProgress";
                return unit;
            });
            Method ex=null;
            for(Method m:y.getClass().getMethods()) if(m.getName().equals("execute")&&m.getParameterTypes().length==4&&m.getParameterTypes()[2]==boolean.class) ex=m;
            Object resp=ex!=null?ex.invoke(y,req,j.id,false,cb):y.getClass().getMethod("execute",Class.forName(PKG+"YoutubeDLRequest"),String.class,f3).invoke(y,req,j.id,cb);
            String out=String.valueOf(resp.getClass().getMethod("getOut").invoke(resp)).trim();
            String path=""; for(String ln:out.split("\n")){ ln=ln.trim(); if(ln.startsWith("/")) path=ln; }
            File file=new File(path);
            if(path.isEmpty()||!file.exists()) throw new Exception("Finished, but the file was not found");
            j.title=j.name!=null&&!j.name.isEmpty()?file.getName():file.getName().replaceAll(" \\[[^\\]]+\\]\\.[A-Za-z0-9]+$","");
            j.size=file.length();
            if(j.pic==null||!j.pic.startsWith("http")) j.pic=thumb(c,file,j.id);
            String pub=toPublic(c,file);
            if(pub!=null){ j.uri=pub; file.delete(); j.file=""; } else { j.file=file.getAbsolutePath(); j.uri=Uri.fromFile(file).toString(); }
            j.status="done"; j.progress=100;
        }catch(Throwable t){
            String m=cause(t);
            j.status="cancelled".equals(j.status)?"cancelled":"failed"; j.error=m;
        }
        changed(c);
    }
    /** Copy into the public Download/ReXIPTV folder (Android 10+). Returns its content uri, or null. */
    static String toPublic(Context c,File f){
        if(Build.VERSION.SDK_INT<29) return null;
        try{
            ContentValues v=new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME,f.getName());
            v.put(MediaStore.MediaColumns.MIME_TYPE,Downloads.mimeOf(f.getName()));
            v.put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/ReXIPTV");
            Uri u=c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,v);
            if(u==null) return null;
            try(InputStream in=new FileInputStream(f); OutputStream os=c.getContentResolver().openOutputStream(u)){
                byte[] buf=new byte[1<<16]; int n; while((n=in.read(buf))>0) os.write(buf,0,n); }
            return u.toString();
        }catch(Throwable t){ return null; }
    }
    /** A frame from the video (1 s in) saved as a small JPEG; returns its file:// address or "". */
    static String thumb(Context c,File video,String id){ return thumb(c,Uri.fromFile(video),id); }
    static String thumb(Context c,Uri video,String id){
        android.media.MediaMetadataRetriever r=new android.media.MediaMetadataRetriever();
        try{ if("file".equals(video.getScheme())) r.setDataSource(video.getPath()); else r.setDataSource(c,video);
            android.graphics.Bitmap b=Build.VERSION.SDK_INT>=27?r.getScaledFrameAtTime(1_000_000,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,320,180):r.getFrameAtTime(1_000_000);
            if(b==null) b=r.getFrameAtTime(); if(b==null) return "";
            File d=new File(c.getFilesDir(),"thumbs"); d.mkdirs(); File f=new File(d,id+".jpg");
            try(java.io.FileOutputStream o=new java.io.FileOutputStream(f)){ b.compress(android.graphics.Bitmap.CompressFormat.JPEG,80,o); }
            return Uri.fromFile(f).toString();
        }catch(Throwable t){ return ""; } finally{ try{ r.release(); }catch(Throwable ignored){} }
    }
    /** What a link offers, read by yt-dlp without downloading: title, picture, length and every quality with its size. */
    static final class Info { String title="", pic="", page=""; double dur; List<int[]> qs=new ArrayList<>(); List<Long> sizes=new ArrayList<>(); long audioSize; boolean audio; String error; }
    static Info info(Context c,String url){
        Info in=new Info(); in.page=url;
        try{
            init(c); Object y=yt();
            Object req=request(url,new String[]{"--dump-single-json"},new String[]{"--no-playlist"},new String[]{"--no-warnings"});
            Method four=null, one=null;
            for(Method m:y.getClass().getMethods()){ if(!m.getName().equals("execute")) continue; Class<?>[] p=m.getParameterTypes();
                if(p.length==4&&p[2]==boolean.class) four=m; else if(p.length==1) one=m; }
            String pid="info"+System.currentTimeMillis();
            Object resp=four!=null?four.invoke(y,req,pid,false,null):one!=null?one.invoke(y,req)
                :y.getClass().getMethod("execute",Class.forName(PKG+"YoutubeDLRequest"),String.class,Class.forName("kotlin.jvm.functions.Function3")).invoke(y,req,pid,null);
            String out=String.valueOf(resp.getClass().getMethod("getOut").invoke(resp)).trim();
            JSONObject o=new JSONObject(out.substring(out.indexOf('{')));
            in.title=o.optString("title",""); in.pic=o.optString("thumbnail",""); in.dur=o.optDouble("duration",0);
            JSONArray f=o.optJSONArray("formats");
            java.util.TreeMap<Integer,Long> best=new java.util.TreeMap<>(java.util.Collections.reverseOrder());
            java.util.Map<Integer,Integer> realH=new java.util.HashMap<>(); // quality name (short side, so upright videos read right) → height for the download
            long aBest=0; boolean anyAudio=false;
            if(f!=null) for(int i=0;i<f.length();i++){ JSONObject x=f.getJSONObject(i);
                String vc=x.optString("vcodec","none"), ac=x.optString("acodec","none"); int h=x.optInt("height",0);
                long sz=x.optLong("filesize",0); if(sz<=0) sz=x.optLong("filesize_approx",0);
                if(sz<=0&&in.dur>0){ double tbr=x.optDouble("tbr",0); if(tbr>0) sz=(long)(tbr*1000/8*in.dur); }
                int w=x.optInt("width",0); int q=w>0&&w<h?w:h;
                if(!"none".equals(vc)&&h>0){ Long old=best.get(q); if(old==null||sz>old){ best.put(q,sz); realH.put(q,h); } }
                else if("none".equals(vc)&&!"none".equals(ac)){ anyAudio=true; if(sz>aBest) aBest=sz; } }
            if(best.isEmpty()&&o.optInt("height",0)>0) best.put(o.optInt("height"),o.optLong("filesize_approx",0));
            for(java.util.Map.Entry<Integer,Long> e:best.entrySet()){ Integer rh=realH.get(e.getKey()); in.qs.add(new int[]{e.getKey(),rh==null?e.getKey():rh}); in.sizes.add(e.getValue()); }
            in.audio=anyAudio||!best.isEmpty(); in.audioSize=aBest;
            if(best.isEmpty()&&!anyAudio) in.error="No video found on this link";
        }catch(Throwable t){ in.error=cause(t); }
        return in;
    }
    /** Delete the saved file of a finished job. */
    static void deleteFile(Context c,Job j){
        try{ if(j.uri!=null&&j.uri.startsWith("content://")) c.getContentResolver().delete(Uri.parse(j.uri),null,null); }catch(Throwable ignored){}
        try{ if(j.file!=null&&!j.file.isEmpty()) new File(j.file).delete(); }catch(Throwable ignored){}
    }
    /** Start a job with the right engine: page HLS videos → our piece saver, everything else → yt-dlp. */
    static void start(Context c,Job j){ LinkJobService.ensure(c); if("hls".equals(j.mode)) HlsSave.run(c,j); else run(c,j); LinkJobService.update(c); }
    /** Saved files deleted outside the app (gallery, file manager) → "missing"; true when something changed. */
    static boolean recheck(Context c){
        load(c); boolean ch=false; List<Job> l; synchronized(jobs){ l=new ArrayList<>(jobs); }
        for(Job j:l){
            if(!"done".equals(j.status)&&!"missing".equals(j.status)) continue;
            boolean there=false;
            try{ if(j.uri!=null&&j.uri.startsWith("content://")){ try(android.database.Cursor q=c.getContentResolver().query(Uri.parse(j.uri),new String[]{MediaStore.MediaColumns.SIZE},null,null,null)){ there=q!=null&&q.moveToFirst(); } }
                 else if(j.file!=null&&!j.file.isEmpty()) there=new File(j.file).exists();
                 else if(j.uri!=null&&j.uri.startsWith("file://")) there=new File(Uri.parse(j.uri).getPath()).exists(); }catch(Throwable t){ there=true; }
            String want=there?"done":"missing"; if(!want.equals(j.status)){ j.status=want; ch=true; }
        }
        if(ch) save(c);
        return ch;
    }
    static boolean anyRunning(){ synchronized(jobs){ for(Job j:jobs) if("running".equals(j.status)||"queued".equals(j.status)) return true; } return false; }
    static void cancel(Job j){
        j.status="cancelled";
        try{ Object y=yt(); y.getClass().getMethod("destroyProcessById",String.class).invoke(y,j.id); }catch(Throwable ignored){}
    }
    /** Update yt-dlp itself (sites change often). Returns a short message. */
    static String update(Context c){
        try{
            init(c);
            Object y=yt(); Method up=null;
            for(Method m:y.getClass().getMethods()) if(m.getName().equals("updateYoutubeDL")&&m.getParameterTypes().length==2) up=m;
            if(up==null) return "Update is not available in this build";
            Class<?> ch=up.getParameterTypes()[1]; Object stable=null;
            try{ stable=Class.forName(ch.getName()+"$STABLE").getField("INSTANCE").get(null); }catch(Throwable ignored){}
            if(stable==null) try{ stable=ch.getField("_STABLE").get(null); }catch(Throwable ignored){}
            if(stable==null&&ch.isEnum()) for(Object e:ch.getEnumConstants()) if(e.toString().equalsIgnoreCase("STABLE")) stable=e;
            if(stable==null) return "Update channel not found";
            Object st=up.invoke(y,c.getApplicationContext(),stable);
            return st==null?"Checked":String.valueOf(st).contains("ALREADY")?"Already the newest yt-dlp":"yt-dlp updated";
        }catch(Throwable t){ return "Update failed: "+cause(t); }
    }
    static long lastSave=0;
    static void changed(Context c){
        long now=System.currentTimeMillis(); boolean busy=anyRunning();
        if(!busy||now-lastSave>3000){ lastSave=now; save(c); } // progress ticks don't rewrite the list every time
        Runnable l=listener; if(l!=null) l.run(); LinkJobService.update(c); }
    static boolean loaded=false;
    static void save(Context c){
        load(c); // never write before the saved list is read (it was being replaced by the new jobs only)
        try{ JSONArray a=new JSONArray(); synchronized(jobs){ for(Job j:jobs) a.put(j.toJson()); }
            c.getSharedPreferences("linkdl",0).edit().putString("jobs",a.toString()).apply(); }catch(Throwable ignored){}
    }
    static void load(Context c){
        synchronized(jobs){
            if(loaded) return; loaded=true;
            try{ JSONArray a=new JSONArray(c.getSharedPreferences("linkdl",0).getString("jobs","[]"));
                java.util.Set<String> have=new java.util.HashSet<>(); for(Job j:jobs) have.add(j.id);
                for(int i=0;i<a.length();i++){ Job j=Job.from(a.getJSONObject(i)); if(have.contains(j.id)) continue;
                    if("running".equals(j.status)||"queued".equals(j.status)){ j.status="failed"; j.error="Stopped when the app closed: tap ↻ to try again"; }
                    jobs.add(j); } }catch(Throwable ignored){}
        }
    }
}
