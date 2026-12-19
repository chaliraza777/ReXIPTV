package com.rex.iptv;

import android.content.Context;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Program guide sources (XMLTV), like Televizo: one per Xtream playlist automatically, plus your own links.
 *  Only the programmes from 2 hours ago to 36 hours ahead are kept, so a big guide stays small. */
final class Epg {
    static final int LIMIT=20; // active guides: they take space and time
    static final Map<String,List<MainActivity.Prog>> data=new ConcurrentHashMap<>();
    static volatile long updatedAt=0; static volatile String lastError="";

    static class Source { String url="", name=""; boolean on=false, auto=false; }

    static List<Source> sources(Core.Store st){
        List<Source> o=new ArrayList<>();
        try{ JSONArray a=new JSONArray(st.getSecret("epg_sources","[]"));
            for(int i=0;i<a.length();i++){ JSONObject j=a.getJSONObject(i); Source s=new Source();
                s.url=j.optString("url"); s.name=j.optString("name"); s.on=j.optBoolean("on"); s.auto=j.optBoolean("auto"); o.add(s); } }catch(Throwable ignored){}
        return o;
    }
    static void save(Core.Store st,List<Source> l){
        try{ JSONArray a=new JSONArray(); for(Source s:l) a.put(new JSONObject().put("url",s.url).put("name",s.name).put("on",s.on).put("auto",s.auto));
            st.putSecret("epg_sources",a.toString()); }catch(Throwable ignored){}
    }
    /** Each Xtream playlist brings its own guide link (xmltv.php). */
    static List<Source> withAuto(Core.Store st,List<Core.Playlist> pls){
        List<Source> l=sources(st); boolean changed=false;
        for(Core.Playlist p:pls){ if(!"xtream".equals(p.type)) continue;
            String u; try{ u=Core.normServer(p.server)+"/xmltv.php?username="+Core.enc(p.user)+"&password="+Core.enc(p.pass); }catch(Exception e){ continue; }
            boolean have=false; for(Source s:l) if(s.url.equals(u)) have=true;
            if(!have){ Source s=new Source(); s.url=u; s.auto=true; try{ s.name=new java.net.URL(u).getHost(); }catch(Exception e){ s.name=p.name; } l.add(s); changed=true; } }
        if(changed) save(st,l);
        return l;
    }
    static int activeCount(List<Source> l){ int n=0; for(Source s:l) if(s.on) n++; return n; }

    static File file(Context c){ return new File(c.getFilesDir(),"epg.json.gz"); }

    /** Download and read every source that is on. Returns a short result line. */
    static String update(Context c,Core.Store st,String ua){
        List<Source> l=sources(st); Map<String,List<MainActivity.Prog>> out=new HashMap<>();
        int ok=0; String err="";
        long now=System.currentTimeMillis(), from=now-2*3600_000L, to=now+36*3600_000L;
        for(Source s:l){ if(!s.on) continue;
            HttpURLConnection con=null;
            try{
                con=Core.openFollowingRedirects(s.url,ua,x->{ x.setReadTimeout(120000); x.setRequestProperty("Accept-Encoding","gzip"); });
                InputStream in=new BufferedInputStream(Core.bodyStream(con),1<<16);
                in.mark(4); int b1=in.read(), b2=in.read(); in.reset();
                if(b1==0x1f&&b2==0x8b) in=new java.util.zip.GZIPInputStream(in,1<<16); // .xml.gz guides
                read(in,out,from,to); ok++;
            }catch(Throwable t){ err=s.name+": "+(t.getMessage()==null?t.getClass().getSimpleName():t.getMessage()); }
            finally{ if(con!=null) try{ con.disconnect(); }catch(Throwable ignored){} }
        }
        for(List<MainActivity.Prog> p:out.values()) p.sort((a,b)->Long.compare(a.start,b.start));
        data.clear(); data.putAll(out); updatedAt=now; lastError=err;
        saveFile(c);
        return ok==0?(err.isEmpty()?"No program guide is on":"Program guide failed: "+err):"Program guide updated ("+out.size()+" channels)"+(err.isEmpty()?"":" · "+err);
    }
    static void read(InputStream in,Map<String,List<MainActivity.Prog>> out,long from,long to) throws Exception {
        XmlPullParser p=Xml.newPullParser(); p.setInput(in,null);
        String ch=null; long st=0,en=0; String title=null; boolean inTitle=false;
        for(int ev=p.getEventType();ev!=XmlPullParser.END_DOCUMENT;ev=p.next()){
            if(ev==XmlPullParser.START_TAG){
                if("programme".equals(p.getName())){ ch=p.getAttributeValue(null,"channel"); st=time(p.getAttributeValue(null,"start")); en=time(p.getAttributeValue(null,"stop")); title=null; }
                else if("title".equals(p.getName())&&ch!=null&&title==null) inTitle=true;
            } else if(ev==XmlPullParser.TEXT&&inTitle){ title=p.getText(); }
            else if(ev==XmlPullParser.END_TAG){
                if("title".equals(p.getName())) inTitle=false;
                else if("programme".equals(p.getName())){
                    if(ch!=null&&st>0&&en>st&&en>from&&st<to){
                        MainActivity.Prog g=new MainActivity.Prog(); g.start=st; g.end=en; g.title=title==null?"":title.trim();
                        List<MainActivity.Prog> l=out.get(ch); if(l==null){ l=new ArrayList<>(); out.put(ch,l); } l.add(g); }
                    ch=null;
                }
            }
        }
    }
    /** "20261219120000 +0300" → ms */
    static long time(String v){
        if(v==null||v.length()<14) return 0;
        try{ java.text.SimpleDateFormat f=new java.text.SimpleDateFormat(v.length()>15?"yyyyMMddHHmmss Z":"yyyyMMddHHmmss",Locale.US);
            if(v.length()<=15) f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return f.parse(v.trim()).getTime(); }catch(Exception e){ return 0; }
    }
    static void saveFile(Context c){
        try(java.io.Writer w=new java.io.OutputStreamWriter(new java.util.zip.GZIPOutputStream(new java.io.FileOutputStream(file(c))),"UTF-8")){
            JSONObject o=new JSONObject(); o.put("at",updatedAt);
            JSONObject d=new JSONObject();
            for(Map.Entry<String,List<MainActivity.Prog>> e:data.entrySet()){ JSONArray a=new JSONArray();
                for(MainActivity.Prog g:e.getValue()) a.put(new JSONArray().put(g.start).put(g.end).put(g.title)); d.put(e.getKey(),a); }
            o.put("d",d); w.write(o.toString());
        }catch(Throwable ignored){}
    }
    static void load(Context c){
        File f=file(c); if(!f.exists()) return;
        try(java.io.Reader r=new java.io.InputStreamReader(new java.util.zip.GZIPInputStream(new java.io.FileInputStream(f)),"UTF-8")){
            StringBuilder sb=new StringBuilder(); char[] b=new char[1<<15]; int n; while((n=r.read(b))>0) sb.append(b,0,n);
            JSONObject o=new JSONObject(sb.toString()); updatedAt=o.optLong("at");
            JSONObject d=o.optJSONObject("d"); if(d==null) return;
            long now=System.currentTimeMillis();
            java.util.Iterator<String> ks=d.keys();
            while(ks.hasNext()){ String k=ks.next(); JSONArray a=d.getJSONArray(k); List<MainActivity.Prog> l=new ArrayList<>();
                for(int i=0;i<a.length();i++){ JSONArray x=a.getJSONArray(i); MainActivity.Prog g=new MainActivity.Prog(); g.start=x.getLong(0); g.end=x.getLong(1); g.title=x.optString(2);
                    if(g.end>now-3600_000L) l.add(g); }
                if(!l.isEmpty()) data.put(k,l); }
        }catch(Throwable ignored){}
    }
}
