package com.rex.iptv;

import android.net.Uri;
import android.webkit.CookieManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Reads qualities and sizes the way the page itself asks: same User-Agent, Referer, Origin and cookies (like Video Downloader). */
final class Probe {
    static final class Q { String url; int h; long bw; long size=-1; boolean est; double dur; }

    static Map<String,String> headers(String url,String page,String ua){
        Map<String,String> m=new HashMap<>();
        if(ua!=null&&!ua.isEmpty()) m.put("User-Agent",ua);
        if(page!=null&&page.startsWith("http")){
            m.put("Referer",page);
            Uri p=Uri.parse(page); if(p.getHost()!=null) m.put("Origin",p.getScheme()+"://"+p.getHost());
        }
        try{ String c=CookieManager.getInstance().getCookie(url); if(c!=null&&!c.isEmpty()) m.put("Cookie",c); }catch(Throwable ignored){}
        return m;
    }
    static Request.Builder req(String url,String page,String ua){
        Request.Builder b=new Request.Builder().url(url);
        for(Map.Entry<String,String> e:headers(url,page,ua).entrySet()) b.header(e.getKey(),e.getValue());
        return b;
    }
    static OkHttpClient cl(){ return Net.client().newBuilder().callTimeout(15,java.util.concurrent.TimeUnit.SECONDS).build(); }

    static String text(String url,String page,String ua,String[] finalUrl){
        try(Response r=cl().newCall(req(url,page,ua).build()).execute()){
            if(!r.isSuccessful()||r.body()==null) return null;
            if(finalUrl!=null) finalUrl[0]=r.request().url().toString();
            byte[] b=r.body().bytes(); if(b.length>3_000_000) return null;
            return new String(b,"UTF-8");
        }catch(Throwable e){ return null; }
    }
    /** Size of a file: 1-byte range request, Content-Range total, else Content-Length. */
    static long size(String url,String page,String ua){
        try(Response r=cl().newCall(req(url,page,ua).header("Range","bytes=0-0").header("Accept-Encoding","identity").build()).execute()){
            String cr=r.header("Content-Range");
            if(cr!=null){ int s=cr.lastIndexOf('/'); if(s>0){ try{ long t=Long.parseLong(cr.substring(s+1).trim()); if(t>0) return t; }catch(Exception ignored){} } }
            String cl=r.header("Content-Length"); if(r.code()==200&&cl!=null) return Long.parseLong(cl);
        }catch(Throwable ignored){}
        try(Response r=cl().newCall(req(url,page,ua).head().build()).execute()){
            String cl=r.header("Content-Length"); if(r.isSuccessful()&&cl!=null) return Long.parseLong(cl);
        }catch(Throwable ignored){}
        return -1;
    }
    static final Pattern RES=Pattern.compile("RESOLUTION=(\\d+)x(\\d+)"), BW=Pattern.compile("(?<!AVERAGE-)BANDWIDTH=(\\d+)"), AVG=Pattern.compile("AVERAGE-BANDWIDTH=(\\d+)"), INF=Pattern.compile("#EXTINF:([\\d.]+)");

    /** Every quality of an HLS link with an estimated size. A plain media list gives one entry. */
    static List<Q> hls(String url,String page,String ua,double pageDur){
        List<Q> out=new ArrayList<>();
        String[] fu={url}; String t=text(url,page,ua,fu);
        if(t==null) return out;
        String[] lines=t.split("\r?\n");
        if(t.contains("#EXT-X-STREAM-INF")){
            for(int i=0;i<lines.length;i++){
                if(!lines[i].startsWith("#EXT-X-STREAM-INF")) continue;
                String next=i+1<lines.length?lines[i+1].trim():""; if(next.isEmpty()||next.startsWith("#")) continue;
                Q q=new Q();
                try{ q.url=new java.net.URL(new java.net.URL(fu[0]),next).toString(); }catch(Exception e){ continue; }
                Matcher m=RES.matcher(lines[i]); if(m.find()) q.h=Integer.parseInt(m.group(2));
                Matcher a=AVG.matcher(lines[i]); Matcher b=BW.matcher(lines[i]);
                q.bw=a.find()?Long.parseLong(a.group(1)):b.find()?Long.parseLong(b.group(1)):0;
                boolean dup=false; for(Q o:out) if(o.h==q.h&&q.h>0){ dup=true; if(q.bw>o.bw){ o.url=q.url; o.bw=q.bw; } }
                if(!dup) out.add(q);
            }
            double dur=pageDur;
            if(dur<=0&&!out.isEmpty()){ List<Q> one=hls(out.get(0).url,page,ua,0); if(!one.isEmpty()) dur=one.get(0).dur; }
            for(Q q:out){ q.dur=dur; if(q.bw>0&&dur>0){ q.size=(long)(q.bw/8.0*dur); q.est=true; } }
        } else {
            Q q=new Q(); q.url=fu[0]; double dur=0; List<String> segs=new ArrayList<>();
            for(int i=0;i<lines.length;i++){ Matcher m=INF.matcher(lines[i]); if(m.find()){ dur+=Double.parseDouble(m.group(1));
                for(int j=i+1;j<lines.length;j++){ String s=lines[j].trim(); if(s.isEmpty()) continue; if(!s.startsWith("#")) segs.add(s); break; } } }
            q.dur=dur;
            if(!segs.isEmpty()){
                long sum=0; int n=0;
                for(int k=0;k<segs.size()&&n<2;k+=Math.max(1,segs.size()/2)){
                    try{ long s=size(new java.net.URL(new java.net.URL(fu[0]),segs.get(k)).toString(),page,ua); if(s>0){ sum+=s; n++; } }catch(Exception ignored){}
                }
                if(n>0){ q.size=sum/n*segs.size(); q.est=true; }
            }
            out.add(q);
        }
        out.sort((x,y)->x.h!=y.h?Integer.compare(y.h,x.h):Long.compare(y.bw,x.bw));
        return out;
    }
    /** Height of a plain video file, read from its header (no full download). 0 if unknown. */
    static int height(String url,String page,String ua){
        android.media.MediaMetadataRetriever r=new android.media.MediaMetadataRetriever();
        java.util.concurrent.ExecutorService ex=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            java.util.concurrent.Future<Integer> f=ex.submit(()->{
                r.setDataSource(url,headers(url,page,ua));
                String h=r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                String w=r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                int hh=h==null?0:Integer.parseInt(h), ww=w==null?0:Integer.parseInt(w);
                return Math.min(hh>0?hh:ww,ww>0?ww:hh); // portrait videos: the short side is the quality
            });
            return f.get(12,java.util.concurrent.TimeUnit.SECONDS);
        }catch(Throwable e){ return 0; }
        finally{ ex.shutdownNow(); try{ r.release(); }catch(Throwable ignored){} }
    }
    static String label(int h){
        if(h>=2000) return "4K"; if(h>=1400) return "2K"; return h+"P";
    }
    static String low(String s){ return s==null?"":s.toLowerCase(Locale.US); }
}
