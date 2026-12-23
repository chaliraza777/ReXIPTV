/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything the app keeps, in one file: playlists (attached M3U files too), favourites and their folders, history,
 * where videos stopped, program guides, websites with their favourites, history and own categories, the download list
 * and all settings. The videos themselves stay in Download/ReXIPTV.
 */
final class Backup {
    private Backup(){}
    /** The websites' own stores; what only belongs to this phone stays out. */
    static final String[] STORES={"rex_web","site_cats"};
    static final Set<String> LOCAL=new HashSet<>(java.util.Arrays.asList("ytdlp_update","finder"));
    static final int FILES_MAX=12*1024*1024;

    static String make(Context c,Core.Store st,List<Core.Playlist> playlists) throws Exception {
        JSONObject root=new JSONObject(); root.put("app","ReX IPTV"); root.put("backupVersion",4);
        JSONArray a=new JSONArray(); JSONObject files=new JSONObject(); int room=FILES_MAX;
        for(Core.Playlist p:playlists){ a.put(p.toJson());
            if(p.m3uFile!=null&&!p.m3uFile.isEmpty()){ String z=pack(new File(p.m3uFile),room); if(!z.isEmpty()){ files.put(p.id,z); room-=z.length(); } } }
        root.put("playlists",a); root.put("m3uFiles",files);
        JSONObject prefs=new JSONObject();
        for(Map.Entry<String,Object> e:st.allPrefs().entrySet()){ Object v=e.getValue();
            prefs.put(e.getKey(),v instanceof Set?new JSONArray((Set<?>)v):v); }
        root.put("prefs",prefs);
        root.put("favourites",new JSONArray(new ArrayList<>(st.favs()))); root.put("recent",new JSONArray(st.recent()));
        root.put("guides",new JSONArray(st.getSecret("epg_sources","[]")));
        root.put("downloads",Downloads.get(c).exportList());
        JSONObject stores=new JSONObject();
        for(String s:STORES) stores.put(s,typed(c.getSharedPreferences(s,Context.MODE_PRIVATE).getAll()));
        root.put("stores",stores);
        return root.toString();
    }

    /** True for a file this app wrote (a bare list of playlists from old versions counts too). */
    static boolean looksRight(String text){
        try{ if(text.startsWith("[")){ new JSONArray(text); return true; }
            JSONObject o=new JSONObject(text); return o.has("playlists")||o.has("prefs"); }catch(Throwable t){ return false; }
    }

    /** Puts everything back. [now] = the playlists on this phone: the ones in the backup win, others stay. Returns the new list. */
    static List<Core.Playlist> restore(Context c,Core.Store st,String text,List<Core.Playlist> now) throws Exception {
        JSONObject root=text.startsWith("[")?new JSONObject().put("playlists",new JSONArray(text)):new JSONObject(text);
        List<Core.Playlist> in=new ArrayList<>();
        JSONArray a=root.optJSONArray("playlists"); JSONObject files=root.optJSONObject("m3uFiles");
        if(a!=null) for(int i=0;i<a.length();i++){
            Core.Playlist p=Core.Playlist.fromJson(a.getJSONObject(i));
            String z=files==null?"":files.optString(p.id);
            if(!z.isEmpty()){ File f=new File(c.getFilesDir(),"m3u_"+Integer.toHexString(p.id.hashCode())+"_"+System.currentTimeMillis()+".m3u"); if(unpack(z,f)) p.m3uFile=f.getPath(); }
            if(!p.m3uFile.isEmpty()&&!new File(p.m3uFile).isFile()&&!p.m3u.isEmpty()){ p.m3uFile=""; p.m3uFileName=""; } // the file is not here: its link loads
            p.updatedAt=0; p.lastError=""; // its list loads fresh
            in.add(p); }
        List<Core.Playlist> out=merge(now,in);

        JSONObject pj=root.optJSONObject("prefs"); Map<String,Object> prefs=new HashMap<>();
        if(pj!=null) for(Iterator<String> ks=pj.keys();ks.hasNext();){ String k=ks.next(); Object v=pj.get(k); prefs.put(k,v instanceof JSONArray?set((JSONArray)v):v); }
        JSONArray rc=root.optJSONArray("recent"); if(rc!=null) prefs.put("recent",rc.toString());
        st.restorePrefs(prefs);
        JSONArray fv=root.optJSONArray("favourites"); if(fv!=null) st.setFavs(set(fv));
        JSONArray g=root.optJSONArray("guides"); if(g!=null) st.putSecret("epg_sources",g.toString());
        st.savePlaylists(out);
        String act=st.activeId(); boolean known=false; for(Core.Playlist p:out) if(p.id.equals(act)) known=true;
        if(!known&&!out.isEmpty()) st.setActiveId(out.get(0).id);

        JSONObject stores=root.optJSONObject("stores");
        if(stores!=null) for(String s:STORES){ JSONObject o=stores.optJSONObject(s); if(o==null) continue;
            SharedPreferences.Editor ed=c.getSharedPreferences(s,Context.MODE_PRIVATE).edit();
            for(Map.Entry<String,Object> e:untyped(o).entrySet()){ Object v=e.getValue(); String k=e.getKey();
                if(v instanceof String) ed.putString(k,(String)v); else if(v instanceof Boolean) ed.putBoolean(k,(Boolean)v);
                else if(v instanceof Integer) ed.putInt(k,(Integer)v); else if(v instanceof Long) ed.putLong(k,(Long)v); else if(v instanceof Float) ed.putFloat(k,(Float)v);
                else if(v instanceof Set){ Set<String> x=new HashSet<>(); for(Object q:(Set<?>)v) x.add(String.valueOf(q)); ed.putStringSet(k,x); } }
            ed.apply(); }
        JSONArray dl=root.optJSONArray("downloads"); if(dl!=null) Downloads.get(c).importList(dl);
        Downloads.get(c).settingsChanged(); AdFilter.readSwitch(c);
        return out;
    }

    static List<Core.Playlist> merge(List<Core.Playlist> now,List<Core.Playlist> in){
        List<Core.Playlist> out=new ArrayList<>(in); Set<String> have=new HashSet<>(); for(Core.Playlist p:in) have.add(p.id);
        for(Core.Playlist p:now) if(have.add(p.id)) out.add(p);
        return out;
    }
    /** Values with their type, so a yes/no comes back as a yes/no and not as text. */
    static JSONObject typed(Map<String,?> m) throws JSONException {
        JSONObject o=new JSONObject();
        for(Map.Entry<String,?> e:m.entrySet()){ Object v=e.getValue(); if(v==null||LOCAL.contains(e.getKey())) continue;
            String t=v instanceof String?"s":v instanceof Boolean?"b":v instanceof Integer?"i":v instanceof Long?"l":v instanceof Float?"f":v instanceof Set?"x":""; if(t.isEmpty()) continue;
            o.put(e.getKey(),new JSONObject().put("t",t).put("v",v instanceof Set?new JSONArray((Set<?>)v):v instanceof Float?(Object)((Float)v).doubleValue():v)); }
        return o;
    }
    static Map<String,Object> untyped(JSONObject o){
        Map<String,Object> m=new HashMap<>();
        for(Iterator<String> ks=o.keys();ks.hasNext();){ String k=ks.next(); JSONObject x=o.optJSONObject(k); if(x==null||LOCAL.contains(k)) continue;
            switch(x.optString("t")){
                case "s": m.put(k,x.optString("v")); break; case "b": m.put(k,x.optBoolean("v")); break; case "i": m.put(k,x.optInt("v")); break;
                case "l": m.put(k,x.optLong("v")); break; case "f": m.put(k,(float)x.optDouble("v")); break;
                case "x": JSONArray a=x.optJSONArray("v"); if(a!=null) m.put(k,set(a)); break; default: } }
        return m;
    }
    static Set<String> set(JSONArray a){ Set<String> s=new HashSet<>(); for(int i=0;i<a.length();i++) s.add(a.optString(i)); return s; }

    private static String pack(File f,int room){
        if(!f.isFile()) return "";
        try(InputStream in=new FileInputStream(f)){
            ByteArrayOutputStream bo=new ByteArrayOutputStream();
            try(java.util.zip.GZIPOutputStream z=new java.util.zip.GZIPOutputStream(bo)){ byte[] b=new byte[65536]; int n; while((n=in.read(b))>0){ z.write(b,0,n); if(bo.size()>room) return ""; } }
            String s=Base64.encodeToString(bo.toByteArray(),Base64.NO_WRAP); return s.length()>room?"":s;
        }catch(Throwable t){ return ""; }
    }
    private static boolean unpack(String z,File to){
        try(InputStream in=new java.util.zip.GZIPInputStream(new ByteArrayInputStream(Base64.decode(z,Base64.NO_WRAP))); FileOutputStream o=new FileOutputStream(to)){
            byte[] b=new byte[65536]; int n; while((n=in.read(b))>0) o.write(b,0,n); return true;
        }catch(Throwable t){ to.delete(); return false; }
    }
}
