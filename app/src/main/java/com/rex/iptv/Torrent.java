package com.rex.iptv;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.libtorrent4j.SessionManager;
import org.libtorrent4j.TorrentHandle;
import org.libtorrent4j.TorrentInfo;
import org.libtorrent4j.TorrentStatus;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Torrents (magnet links and .torrent files) with libtorrent4j (MIT). The files go straight to
 *  Download/ReXIPTV when done; nothing is shared back after that (no seeding). */
final class Torrent {
    static final class Job {
        String id, magnet="", torrentFile="", name="Torrent", status="Starting", error="";
        long total, done; int rate; float progress; boolean paused, finished;
        transient TorrentHandle h; transient TorrentInfo info;
    }
    static final List<Job> jobs=new ArrayList<>();
    static SessionManager s;
    static Runnable listener;
    static final ExecutorService io=Executors.newSingleThreadExecutor();
    static Context app; static Core.Store store;
    static Thread poller;

    static synchronized void init(Context c){
        if(app!=null) return;
        app=c.getApplicationContext(); store=new Core.Store(app);
        try{ JSONArray j=new JSONArray(store.getSecret("torrents","[]"));
            for(int i=0;i<j.length();i++){ JSONObject o=j.getJSONObject(i); Job b=new Job(); b.id=o.optString("id"); b.magnet=o.optString("m"); b.torrentFile=o.optString("f");
                b.name=o.optString("n","Torrent"); b.total=o.optLong("t"); b.done=o.optLong("d"); b.finished=o.optBoolean("ok");
                b.paused=!b.finished; b.status=b.finished?"Downloaded":"Paused"; jobs.add(b); } }catch(Throwable ignored){}
    }
    static void save(){
        try{ JSONArray j=new JSONArray(); synchronized(jobs){ for(Job b:jobs) j.put(new JSONObject().put("id",b.id).put("m",b.magnet).put("f",b.torrentFile).put("n",b.name).put("t",b.total).put("d",b.done).put("ok",b.finished)); }
            store.putSecret("torrents",j.toString()); }catch(Throwable ignored){}
    }
    static void changed(){ Runnable l=listener; if(l!=null) try{ l.run(); }catch(Throwable ignored){} }
    static File dir(Job b){ File d=new File(app.getExternalFilesDir(null),"torrents/"+b.id); d.mkdirs(); return d; }

    static synchronized SessionManager session(){
        if(s==null){ s=new SessionManager(false); s.start(); }
        if(poller==null){ poller=new Thread(Torrent::poll,"torrent-poll"); poller.setDaemon(true); poller.start(); }
        return s;
    }
    static Job addMagnet(Context c,String magnet){
        init(c); Job b=new Job(); b.id=String.valueOf(System.currentTimeMillis()); b.magnet=magnet;
        try{ String dn=android.net.Uri.parse(magnet.replaceFirst("^magnet:\\?","magnet:///?")).getQueryParameter("dn"); if(dn!=null&&!dn.isEmpty()) b.name=dn; }catch(Throwable ignored){}
        synchronized(jobs){ jobs.add(0,b); } save(); changed(); start(b); return b;
    }
    static Job addFile(Context c,File torrent){
        init(c); Job b=new Job(); b.id=String.valueOf(System.currentTimeMillis());
        File keep=new File(c.getFilesDir(),"torrent_"+b.id+".torrent");
        try{ java.nio.file.Files.copy(torrent.toPath(),keep.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING); }catch(Throwable e){ keep=torrent; }
        b.torrentFile=keep.getAbsolutePath();
        synchronized(jobs){ jobs.add(0,b); } save(); changed(); start(b); return b;
    }
    static void start(Job b){
        b.paused=false; b.error=""; b.status="Finding the files…"; changed();
        io.execute(()->{
            try{
                SessionManager sm=session();
                TorrentInfo ti;
                if(!b.torrentFile.isEmpty()) ti=new TorrentInfo(new File(b.torrentFile));
                else { byte[] data=sm.fetchMagnet(b.magnet,60,dir(b)); if(data==null){ b.status="Failed"; b.error="No one is sharing this torrent right now"; b.paused=true; changed(); return; } ti=TorrentInfo.bdecode(data); }
                b.info=ti; b.name=ti.name(); b.total=ti.totalSize();
                sm.download(ti,dir(b));
                b.h=sm.find(ti.infoHash());
                if(b.h!=null) b.h.resume();
                b.status="Downloading"; save(); changed();
            }catch(Throwable e){ b.status="Failed"; b.error=String.valueOf(e.getMessage()); b.paused=true; changed(); }
        });
    }
    static void pause(Job b){ b.paused=true; b.status="Paused"; try{ if(b.h!=null) b.h.pause(); }catch(Throwable ignored){} save(); changed(); }
    static void resume(Job b){ if(b.h!=null){ b.paused=false; b.status="Downloading"; try{ b.h.resume(); }catch(Throwable ignored){} changed(); } else start(b); }
    static void delete(Job b){
        try{ if(b.h!=null&&s!=null) s.remove(b.h); }catch(Throwable ignored){}
        synchronized(jobs){ jobs.remove(b); }
        io.execute(()->deleteTree(new File(app.getExternalFilesDir(null),"torrents/"+b.id)));
        save(); changed();
    }
    static void deleteTree(File f){ File[] k=f.listFiles(); if(k!=null) for(File x:k) deleteTree(x); f.delete(); }
    static void poll(){
        while(true){
            try{ Thread.sleep(1000); }catch(InterruptedException e){ return; }
            boolean any=false;
            List<Job> l; synchronized(jobs){ l=new ArrayList<>(jobs); }
            for(Job b:l){
                if(b.h==null||b.finished||b.paused) continue;
                try{ TorrentStatus st=b.h.status(); any=true;
                    b.progress=st.progress(); b.rate=st.downloadPayloadRate(); b.done=st.totalWantedDone(); if(st.totalWanted()>0) b.total=st.totalWanted();
                    if(st.state()==TorrentStatus.State.DOWNLOADING_METADATA) b.status="Finding the files…";
                    if(st.isFinished()||st.isSeeding()||st.state()==TorrentStatus.State.FINISHED||st.state()==TorrentStatus.State.SEEDING){ b.finished=true; b.status="Saving to Download/ReXIPTV…"; finish(b); }
                }catch(Throwable ignored){}
            }
            if(any) changed();
        }
    }
    /** Done: no sharing back; every file goes flat into Download/ReXIPTV through the downloader list. */
    static void finish(Job b){
        try{ if(b.h!=null&&s!=null) s.remove(b.h); }catch(Throwable ignored){}
        b.h=null;
        io.execute(()->{
            try{
                List<File> files=new ArrayList<>(); collect(dir(b),files);
                for(File f:files){ if(f.length()==0||f.getName().endsWith(".parts")) continue; Downloads.get(app).addLocal(f,f.getName(),"file",""); f.delete(); }
                deleteTree(dir(b));
                b.status="Downloaded"; b.done=b.total;
            }catch(Throwable e){ b.status="Failed"; b.error=String.valueOf(e.getMessage()); }
            save(); changed();
        });
    }
    static void collect(File d,List<File> out){ File[] k=d.listFiles(); if(k==null) return; for(File x:k){ if(x.isDirectory()) collect(x,out); else out.add(x); } }
    static String label(Job b){
        if(b.finished&&"Downloaded".equals(b.status)) return "Downloaded"+(b.total>0?" · "+Core.formatFileSize(b.total):"")+" · in Download/ReXIPTV";
        if("Downloading".equals(b.status)){
            StringBuilder sb=new StringBuilder(); sb.append((int)(b.progress*100)).append("% · ").append(Core.formatFileSize(b.done));
            if(b.total>0) sb.append(" of ").append(Core.formatFileSize(b.total));
            if(b.rate>0){ sb.append(" · ").append(Downloads.formatSpeed(b.rate)); if(b.total>b.done){ long sec=(b.total-b.done)/Math.max(1,b.rate); sb.append(" · ").append(sec>=3600?String.format(java.util.Locale.US,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60):String.format(java.util.Locale.US,"%d:%02d",sec/60,sec%60)).append(" left"); } }
            else sb.append(" · looking for people sharing it…");
            return sb.toString();
        }
        return b.status+(b.error.isEmpty()?"":" · "+b.error);
    }
}
