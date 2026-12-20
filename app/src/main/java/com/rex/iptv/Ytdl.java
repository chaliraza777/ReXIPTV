package com.rex.iptv;

import android.content.Context;
import android.net.Uri;
import android.os.Build;

import java.io.File;

/** ffmpeg (shipped by youtubedl-android) makes downloaded IPTV videos into clean MP4;
 *  also small pictures (a frame) for downloads without a poster. */
final class Ytdl {
    static final String PKG="com.yausername.youtubedl_android.";
    static final Object initLock=new Object(); static volatile boolean ready=false;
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
    /** A frame from the video (1 s in) saved as a small JPEG; returns its file:// address or "". */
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
}
