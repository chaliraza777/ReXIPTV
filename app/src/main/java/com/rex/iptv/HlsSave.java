package com.rex.iptv;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Saves a page's HLS video (many small pieces) as one clean MP4:
 *  - the chosen quality, and its separate sound track when the site keeps sound apart;
 *  - pieces fetched 8 at a time with retries, AES-128 pieces opened with their key;
 *  - pieces joined by ffmpeg's concat reader, which starts each piece's clock where the last one ended,
 *    so jumps in time (ads, joins, restarts) no longer make the video race, freeze or glitch. */
final class HlsSave {
    static final class Seg { String url, range, keyUrl, iv; }
    static final class Media { List<Seg> segs=new ArrayList<>(); String mapUrl, mapRange; boolean drm; double dur; }

    static OkHttpClient client(){ return Net.client().newBuilder().connectTimeout(15,java.util.concurrent.TimeUnit.SECONDS).readTimeout(30,java.util.concurrent.TimeUnit.SECONDS).build(); }
    static Request.Builder req(Ytdl.Job j,String url){
        Request.Builder b=new Request.Builder().url(url);
        if(j.ua!=null&&!j.ua.isEmpty()) b.header("User-Agent",j.ua);
        if(j.referer!=null&&!j.referer.isEmpty()){ b.header("Referer",j.referer); try{ Uri r=Uri.parse(j.referer); b.header("Origin",r.getScheme()+"://"+r.getHost()); }catch(Throwable ignored){} }
        try{ String ck=android.webkit.CookieManager.getInstance().getCookie(url); if(ck==null||ck.isEmpty()) ck=j.cookie; if(ck!=null&&!ck.isEmpty()) b.header("Cookie",ck); }catch(Throwable ignored){}
        return b;
    }
    static String text(OkHttpClient c,Ytdl.Job j,String url,String[] finalUrl) throws Exception {
        try(Response r=c.newCall(req(j,url).build()).execute()){
            if(!r.isSuccessful()||r.body()==null) throw new Exception("HTTP "+r.code()+" for the video list");
            if(finalUrl!=null) finalUrl[0]=r.request().url().toString();
            return r.body().string();
        }
    }
    static String abs(String base,String ref){ try{ return new java.net.URL(new java.net.URL(base),ref.trim()).toString(); }catch(Exception e){ return ref; } }
    static String attr(String line,String key){
        Matcher m=Pattern.compile("(?:^|[,:])"+key+"=(\"([^\"]*)\"|[^,]*)").matcher(line);
        if(!m.find()) return null; return m.group(2)!=null?m.group(2):m.group(1);
    }

    static Media media(String base,String text){
        Media m=new Media(); String key=null, iv=null, pendingRange=null; long nextOff=0, seq=0;
        for(String raw:text.split("\r?\n")){
            String l=raw.trim();
            if(l.startsWith("#EXT-X-MEDIA-SEQUENCE:")){ try{ seq=Long.parseLong(l.substring(22).trim()); }catch(Exception ignored){} }
            else if(l.startsWith("#EXT-X-KEY:")){
                String method=attr(l,"METHOD"); String kf=attr(l,"KEYFORMAT");
                if(method==null||method.equals("NONE")){ key=null; iv=null; }
                else if(method.equals("AES-128")&&(kf==null||kf.equals("identity"))){ key=abs(base,attr(l,"URI")); iv=attr(l,"IV"); }
                else m.drm=true;
            } else if(l.startsWith("#EXT-X-MAP:")){
                m.mapUrl=abs(base,attr(l,"URI")); String br=attr(l,"BYTERANGE");
                if(br!=null){ String[] p=br.split("@"); long len=Long.parseLong(p[0]), off=p.length>1?Long.parseLong(p[1]):0; m.mapRange="bytes="+off+"-"+(off+len-1); }
            } else if(l.startsWith("#EXTINF:")){
                try{ m.dur+=Double.parseDouble(l.substring(8).split(",")[0].trim()); }catch(Exception ignored){}
            } else if(l.startsWith("#EXT-X-BYTERANGE:")) pendingRange=l.substring(17).trim();
            else if(!l.isEmpty()&&!l.startsWith("#")){
                Seg s=new Seg(); s.url=abs(base,l);
                if(pendingRange!=null){ String[] p=pendingRange.split("@"); long len=Long.parseLong(p[0].trim()), off=p.length>1?Long.parseLong(p[1].trim()):nextOff; s.range="bytes="+off+"-"+(off+len-1); nextOff=off+len; pendingRange=null; }
                if(key!=null){ s.keyUrl=key; s.iv=iv!=null?iv:String.format(Locale.US,"0x%032x",seq); }
                m.segs.add(s); seq++;
            }
        }
        return m;
    }

    static void run(Context c,Ytdl.Job j){
        j.status="running"; j.line="Reading the video…"; Ytdl.changed(c);
        File work=new File(c.getExternalFilesDir(null),"hls_"+j.id);
        try{
            Ytdl.init(c); // ffmpeg comes with the link downloader
            OkHttpClient http=client();
            String[] fu={j.url}; String top=text(http,j,j.url,fu);
            String videoList=fu[0], audioList=null; String vText=top;
            if(top.contains("#EXT-X-STREAM-INF")){
                String[] lines=top.split("\r?\n");
                String bestUri=null, bestAudio=null; int bestH=-1; long bestBw=-1; int wantH=j.height;
                for(int i=0;i<lines.length;i++){
                    String l=lines[i].trim(); if(!l.startsWith("#EXT-X-STREAM-INF")) continue;
                    String next=""; for(int k=i+1;k<lines.length;k++){ String n=lines[k].trim(); if(n.isEmpty()) continue; if(!n.startsWith("#")) next=n; break; }
                    if(next.isEmpty()) continue;
                    int h=0; String res=attr(l,"RESOLUTION"); if(res!=null&&res.contains("x")) try{ h=Integer.parseInt(res.split("x")[1]); }catch(Exception ignored){}
                    long bw=0; String b=attr(l,"BANDWIDTH"); if(b!=null) try{ bw=Long.parseLong(b); }catch(Exception ignored){}
                    boolean better;
                    if(wantH>0){ // the chosen quality, else the closest below it, else the lowest above
                        int dNew=h<=wantH?wantH-h:10000+h-wantH, dOld=bestH<0?Integer.MAX_VALUE:(bestH<=wantH?wantH-bestH:10000+bestH-wantH);
                        better=dNew<dOld||(dNew==dOld&&bw>bestBw);
                    } else better=h>bestH||(h==bestH&&bw>bestBw);
                    if(better){ bestH=h; bestBw=bw; bestUri=abs(fu[0],next); bestAudio=attr(l,"AUDIO"); }
                }
                if(bestUri==null) throw new Exception("No video found in the list");
                videoList=bestUri;
                if(bestAudio!=null){ String any=null, def=null;
                    for(String l:lines){ l=l.trim(); if(!l.startsWith("#EXT-X-MEDIA")||!"AUDIO".equals(attr(l,"TYPE"))||!bestAudio.equals(attr(l,"GROUP-ID"))) continue;
                        String u=attr(l,"URI"); if(u==null) continue; u=abs(fu[0],u); if(any==null) any=u; if("YES".equals(attr(l,"DEFAULT"))&&def==null) def=u; }
                    audioList=def!=null?def:any; }
                String[] vf={videoList}; vText=text(http,j,videoList,vf); videoList=vf[0];
            }
            Media v=media(videoList,vText);
            Media a=null; if(audioList!=null){ String[] af={audioList}; String at=text(http,j,audioList,af); a=media(af[0],at); }
            if(v.drm||(a!=null&&a.drm)) throw new Exception("This video is locked (DRM): it cannot be saved");
            if(v.segs.isEmpty()) throw new Exception("No pieces in this video");
            if(vText.contains("#EXT-X-PLAYLIST-TYPE:EVENT")||!vText.contains("#EXT-X-ENDLIST")) j.line="[download] live list: saving what is there now";
            work.mkdirs();
            int total=v.segs.size()+(a==null?0:a.segs.size());
            AtomicInteger done=new AtomicInteger(); AtomicLong bytes=new AtomicLong();
            long t0=System.currentTimeMillis();
            Runnable tick=()->{
                int d=done.get(); long b=bytes.get(); double sec=Math.max(0.5,(System.currentTimeMillis()-t0)/1000.0);
                double bps=b/sec; long estTotal=d>0?b*total/d:0;
                j.progress=d*100f/total; j.eta=d>0?(long)((total-d)*sec/d):-1;
                j.line=String.format(Locale.US,"[download] %.1f%% of ~%.2fMiB at %.2fMiB/s (piece %d/%d)",j.progress,estTotal/1048576.0,bps/1048576.0,d,total);
            };
            ExecutorService pool=Executors.newFixedThreadPool(8);
            try{
                List<Future<?>> fs=new ArrayList<>();
                fetchAll(pool,fs,http,j,v,new File(work,"v"),done,bytes,tick,c);
                if(a!=null) fetchAll(pool,fs,http,j,a,new File(work,"a"),done,bytes,tick,c);
                for(Future<?> f:fs){ if("cancelled".equals(j.status)) break; f.get(); }
            } finally { pool.shutdownNow(); }
            if("cancelled".equals(j.status)) throw new Exception("Cancelled");
            j.line="Merger: joining the pieces into MP4…"; Ytdl.changed(c);
            File vIn=joinInput(work,"v",v), aIn=a==null?null:joinInput(work,"a",a);
            String nm=(j.name==null||j.name.isEmpty()?"Video":j.name).replaceAll("[\\\\/:*?\"<>|%]"," ").trim();
            File out=new File(Ytdl.outDir(c),nm+".mp4"); out.delete();
            List<String> cmd=new ArrayList<>();
            addInput(cmd,vIn); if(aIn!=null) addInput(cmd,aIn);
            cmd.add("-map"); cmd.add("0:v?"); cmd.add("-map"); cmd.add(aIn!=null?"1:a?":"0:a?");
            cmd.add("-c"); cmd.add("copy"); cmd.add("-avoid_negative_ts"); cmd.add("make_zero"); cmd.add("-movflags"); cmd.add("+faststart"); cmd.add("-f"); cmd.add("mp4"); cmd.add(out.getAbsolutePath());
            if(!ffmpeg(c,cmd)||out.length()<1000){
                // sound in a format MP4 cannot hold: turn only the sound into AAC
                out.delete(); int i=cmd.indexOf("copy"); cmd.set(i-1,"-c:v"); cmd.add(i+1,"-c:a"); cmd.add(i+2,"aac"); cmd.add(i+3,"-b:a"); cmd.add(i+4,"160k");
                if(!ffmpeg(c,cmd)||out.length()<1000) throw new Exception("The pieces could not be joined");
            }
            j.size=out.length();
            if(j.pic==null||!j.pic.startsWith("http")) j.pic=Ytdl.thumb(c,out,j.id);
            j.title=out.getName();
            String pub=Ytdl.toPublic(c,out);
            if(pub!=null){ j.uri=pub; out.delete(); j.file=""; } else { j.file=out.getAbsolutePath(); j.uri=Uri.fromFile(out).toString(); }
            j.status="done"; j.progress=100; j.line="";
        }catch(Throwable t){
            if(!"cancelled".equals(j.status)){ j.status="failed"; j.error=t.getMessage()==null?"Download failed":t.getMessage(); }
        } finally { Downloads.deleteTree(work); }
        Ytdl.changed(c);
    }
    static void addInput(List<String> cmd,File in){
        if(in.getName().endsWith(".txt")){ cmd.add("-f"); cmd.add("concat"); cmd.add("-safe"); cmd.add("0"); }
        cmd.add("-i"); cmd.add(in.getAbsolutePath());
    }
    /** fMP4 pieces carry their own clock: init + pieces in one file. TS pieces: a concat list, one clock per piece. */
    static File joinInput(File work,String tag,Media m) throws Exception {
        File dir=new File(work,tag);
        if(m.mapUrl!=null){
            File all=new File(work,tag+".mp4");
            try(OutputStream o=new FileOutputStream(all)){ copy(new File(dir,"init"),o); for(int i=0;i<m.segs.size();i++) copy(new File(dir,String.format(Locale.US,"%06d",i)),o); }
            return all;
        }
        File list=new File(work,tag+".txt");
        try(java.io.PrintWriter w=new java.io.PrintWriter(list,"UTF-8")){
            w.println("ffconcat version 1.0");
            for(int i=0;i<m.segs.size();i++){ File f=new File(dir,String.format(Locale.US,"%06d",i)); if(f.length()>0) w.println("file '"+f.getAbsolutePath().replace("'","'\\''")+"'"); }
        }
        return list;
    }
    static void copy(File f,OutputStream o) throws Exception { try(InputStream in=new FileInputStream(f)){ byte[] b=new byte[1<<20]; int n; while((n=in.read(b))>0) o.write(b,0,n); } }

    static void fetchAll(ExecutorService pool,List<Future<?>> fs,OkHttpClient http,Ytdl.Job j,Media m,File dir,AtomicInteger done,AtomicLong bytes,Runnable tick,Context c) throws Exception {
        dir.mkdirs();
        if(m.mapUrl!=null) get(http,j,m.mapUrl,m.mapRange,new File(dir,"init"),null,null,bytes);
        final long[] last={0};
        for(int i=0;i<m.segs.size();i++){
            final int idx=i; final Seg s=m.segs.get(i);
            fs.add(pool.submit(()->{
                if("cancelled".equals(j.status)) return null;
                get(http,j,s.url,s.range,new File(dir,String.format(Locale.US,"%06d",idx)),s.keyUrl,s.iv,bytes);
                done.incrementAndGet(); tick.run();
                long now=System.currentTimeMillis(); if(now-last[0]>700){ last[0]=now; Ytdl.changed(c); }
                return null;
            }));
        }
    }
    static final java.util.Map<String,byte[]> keys=new java.util.concurrent.ConcurrentHashMap<>();
    static void get(OkHttpClient http,Ytdl.Job j,String url,String range,File to,String keyUrl,String iv,AtomicLong bytes) throws Exception {
        Exception last=null;
        for(int attempt=0;attempt<6;attempt++){
            if("cancelled".equals(j.status)) return;
            try{
                Request.Builder b=req(j,url); if(range!=null) b.header("Range",range);
                try(Response r=http.newCall(b.build()).execute()){
                    if(!r.isSuccessful()||r.body()==null) throw new Exception("HTTP "+r.code()+" on a piece");
                    File tmp=new File(to.getPath()+".part");
                    try(InputStream in=r.body().byteStream(); OutputStream o=new FileOutputStream(tmp)){ byte[] buf=new byte[1<<16]; int n; while((n=in.read(buf))>0){ o.write(buf,0,n); bytes.addAndGet(n); } }
                    if(keyUrl!=null) decrypt(http,j,tmp,keyUrl,iv);
                    if(!tmp.renameTo(to)) throw new Exception("Could not save a piece");
                    return;
                }
            }catch(Exception e){ last=e; try{ Thread.sleep(800L*(attempt+1)); }catch(InterruptedException ie){ throw e; } }
        }
        throw last!=null?last:new Exception("A piece failed");
    }
    static void decrypt(OkHttpClient http,Ytdl.Job j,File f,String keyUrl,String iv) throws Exception {
        byte[] key=keys.get(keyUrl);
        if(key==null){ try(Response r=http.newCall(req(j,keyUrl).build()).execute()){ if(!r.isSuccessful()||r.body()==null) throw new Exception("The video key could not be read"); key=r.body().bytes(); } keys.put(keyUrl,key); }
        String h=iv.startsWith("0x")||iv.startsWith("0X")?iv.substring(2):iv; while(h.length()<32) h="0"+h;
        byte[] ivb=new byte[16]; for(int i=0;i<16;i++) ivb[i]=(byte)Integer.parseInt(h.substring(i*2,i*2+2),16);
        byte[] data; try(InputStream in=new FileInputStream(f)){ data=readAll(in); }
        javax.crypto.Cipher ci=javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
        ci.init(javax.crypto.Cipher.DECRYPT_MODE,new javax.crypto.spec.SecretKeySpec(key,"AES"),new javax.crypto.spec.IvParameterSpec(ivb));
        byte[] plain; try{ plain=ci.doFinal(data); }catch(javax.crypto.BadPaddingException e){ ci.init(javax.crypto.Cipher.DECRYPT_MODE,new javax.crypto.spec.SecretKeySpec(key,"AES"),new javax.crypto.spec.IvParameterSpec(ivb)); plain=javax.crypto.Cipher.getInstance("AES/CBC/NoPadding").doFinal(data); }
        try(OutputStream o=new FileOutputStream(f)){ o.write(plain); }
    }
    static byte[] readAll(InputStream in) throws Exception { java.io.ByteArrayOutputStream bo=new java.io.ByteArrayOutputStream(); byte[] b=new byte[1<<16]; int n; while((n=in.read(b))>0) bo.write(b,0,n); return bo.toByteArray(); }

    /** ffmpeg from the link downloader, given file inputs and outputs. */
    static boolean ffmpeg(Context c,List<String> args){
        try{
            File bin=new File(c.getApplicationInfo().nativeLibraryDir,"libffmpeg.so"); if(!bin.exists()) return false;
            File pk=new File(c.getNoBackupFilesDir(),"youtubedl-android/packages");
            List<String> cmd=new ArrayList<>(); cmd.add(bin.getAbsolutePath()); cmd.add("-hide_banner"); cmd.add("-nostdin"); cmd.add("-y"); cmd.addAll(args);
            ProcessBuilder pb=new ProcessBuilder(cmd); pb.redirectErrorStream(true);
            pb.environment().put("LD_LIBRARY_PATH",new File(pk,"python/usr/lib").getAbsolutePath()+":"+new File(pk,"ffmpeg/usr/lib").getAbsolutePath());
            Process p=pb.start();
            try(InputStream es=p.getInputStream()){ byte[] b=new byte[8192]; while(es.read(b)>0){} }
            if(!p.waitFor(60,java.util.concurrent.TimeUnit.MINUTES)){ p.destroy(); return false; }
            return p.exitValue()==0;
        }catch(Throwable t){ return false; }
    }
}
