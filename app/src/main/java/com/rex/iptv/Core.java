package com.rex.iptv;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import android.util.JsonReader;
import android.util.JsonToken;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.util.zip.GZIPInputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public class Core {
    public static class Playlist {
        public String id="", name="", type="xtream", server="", user="", pass="", m3u="";
        // Televizo-style options (ReX apne defaults ke saath)
        public boolean enabled=true, defaultUa=true, loadEpg=false, useAllGuides=true; // Program guide default OFF
        public boolean enableChannels=true, enableMovies=true, enableSeries=true;
        public String userAgent="", updateFreq="Everyday", archiveType="Auto", archiveDuration="Auto";
        public String streamType="ts"; // ts | m3u8 (live)
        public String m3uFile="", m3uFileName="";
        public long updatedAt=0; public String expiry="", lastError="";
        public String ua(){ return defaultUa||userAgent==null||userAgent.trim().isEmpty() ? "ReX IPTV/0.2" : userAgent.trim(); }
        public boolean kindEnabled(String kind){
            return "movie".equals(kind)?enableMovies:"series".equals(kind)?enableSeries:enableChannels;
        }
        static String nz(String v){ return v==null?"":v; }
        public void normalize(){
            id=nz(id);name=nz(name);type=nz(type).isEmpty()?"xtream":nz(type);server=nz(server);
            user=nz(user);pass=nz(pass);m3u=nz(m3u);userAgent=nz(userAgent);
            updateFreq=nz(updateFreq).isEmpty()?"Everyday":nz(updateFreq);
            archiveType=nz(archiveType).isEmpty()?"Auto":nz(archiveType);
            archiveDuration=nz(archiveDuration).isEmpty()?"Auto":nz(archiveDuration);
            streamType="m3u8".equals(streamType)?"m3u8":"ts";
            m3uFile=nz(m3uFile);m3uFileName=nz(m3uFileName);expiry=nz(expiry);lastError=nz(lastError);
            if(updatedAt<0) updatedAt=0;
        }
        public JSONObject toJson() throws Exception {
            normalize();
            JSONObject o=new JSONObject();
            o.put("id",id);o.put("name",name);o.put("type",type);o.put("server",server);
            o.put("user",user);o.put("pass",pass);o.put("m3u",m3u);
            o.put("enabled",enabled);o.put("defaultUa",defaultUa);o.put("loadEpg",loadEpg);
            o.put("useAllGuides",useAllGuides);o.put("enableChannels",enableChannels);
            o.put("enableMovies",enableMovies);o.put("enableSeries",enableSeries);
            o.put("userAgent",userAgent);o.put("updateFreq",updateFreq);
            o.put("archiveType",archiveType);o.put("archiveDuration",archiveDuration);
            o.put("streamType",streamType);o.put("m3uFile",m3uFile);o.put("m3uFileName",m3uFileName);
            o.put("updatedAt",updatedAt);o.put("expiry",expiry);o.put("lastError",lastError);
            return o;
        }
        public static Playlist fromJson(JSONObject o){
            Playlist p=new Playlist();
            if(o==null) return p;
            p.id=o.optString("id");p.name=o.optString("name");p.type=o.optString("type","xtream");
            p.server=o.optString("server");p.user=o.optString("user");p.pass=o.optString("pass");p.m3u=o.optString("m3u");
            p.enabled=o.optBoolean("enabled",true);p.defaultUa=o.optBoolean("defaultUa",true);
            p.loadEpg=o.optBoolean("loadEpg",false);p.useAllGuides=o.optBoolean("useAllGuides",true);
            p.enableChannels=o.optBoolean("enableChannels",true);p.enableMovies=o.optBoolean("enableMovies",true);
            p.enableSeries=o.optBoolean("enableSeries",true);
            p.userAgent=o.optString("userAgent");p.updateFreq=o.optString("updateFreq","Everyday");
            p.archiveType=o.optString("archiveType","Auto");p.archiveDuration=o.optString("archiveDuration","Auto");
            p.streamType=o.optString("streamType","ts");p.m3uFile=o.optString("m3uFile");
            p.m3uFileName=o.optString("m3uFileName");p.updatedAt=o.optLong("updatedAt",0);
            p.expiry=o.optString("expiry");p.lastError=o.optString("lastError");
            p.normalize();
            return p;
        }
    }
    /** Xtream stream URL — live default MPEG-TS (.ts), HLS (.m3u8) option. */
    public static String streamUrl(String server,String user,String pass,String kind,String id,String ext,String streamType){
        try{
            String base=normServer(server), u=enc(user), pw=enc(pass);
            if("live".equals(kind)){
                String e="m3u8".equals(streamType)?"m3u8":"ts";
                return base+"/live/"+u+"/"+pw+"/"+id+"."+e;
            }
            if("movie".equals(kind)) return base+"/movie/"+u+"/"+pw+"/"+id+"."+(ext==null||ext.isEmpty()?"mp4":ext);
            if("episode".equals(kind)||"series".equals(kind))
                return base+"/series/"+u+"/"+pw+"/"+id+"."+(ext==null||ext.isEmpty()?"mp4":ext);
            return "";
        }catch(Exception e){ return ""; }
    }
    // ---- password-protected backup file (AES-256-GCM, key from PBKDF2-SHA256) ----
    public static String encryptBackup(String plain,String password) throws Exception {
        byte[] salt=new byte[16]; new java.security.SecureRandom().nextBytes(salt);
        byte[] k=backupKey(password,salt,150000);
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,new javax.crypto.spec.SecretKeySpec(k,"AES"));
        byte[] ct=c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        java.util.Base64.Encoder b=java.util.Base64.getEncoder();
        JSONObject o=new JSONObject();
        o.put("app","ReX IPTV"); o.put("backupVersion",3); o.put("enc","aes-256-gcm");
        o.put("iter",150000); o.put("salt",b.encodeToString(salt));
        o.put("iv",b.encodeToString(c.getIV())); o.put("data",b.encodeToString(ct));
        return o.toString(2);
    }
    public static boolean isEncryptedBackup(String text){
        try{ return text!=null&&text.trim().startsWith("{")&&new JSONObject(text).has("enc"); }catch(Exception e){ return false; }
    }
    /** Plain backup text, or null when the password is wrong. */
    public static String decryptBackup(String text,String password){
        try{
            JSONObject o=new JSONObject(text);
            java.util.Base64.Decoder d=java.util.Base64.getDecoder();
            byte[] k=backupKey(password,d.decode(o.getString("salt")),o.optInt("iter",150000));
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE,new javax.crypto.spec.SecretKeySpec(k,"AES"),
                new GCMParameterSpec(128,d.decode(o.getString("iv"))));
            return new String(c.doFinal(d.decode(o.getString("data"))),StandardCharsets.UTF_8);
        }catch(Exception e){ return null; }
    }
    static byte[] backupKey(String password,byte[] salt,int iter) throws Exception {
        javax.crypto.SecretKeyFactory f=javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        return f.generateSecret(new javax.crypto.spec.PBEKeySpec((password==null?"":password).toCharArray(),salt,iter,256)).getEncoded();
    }
    /** Parental PIN: only a salted hash is kept. */
    public static String pinHash(String pin,String salt){
        try{
            java.security.MessageDigest md=java.security.MessageDigest.getInstance("SHA-256");
            byte[] h=md.digest((salt+":"+pin).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb=new StringBuilder(); for(byte x:h) sb.append(String.format("%02x",x));
            return sb.toString();
        }catch(Exception e){ return ""; }
    }
    /** Xtream catch-up link: start is the panel's own time "YYYY-MM-DD:HH-MM". */
    public static String timeshiftUrl(String server,String user,String pass,String streamId,String start,int minutes){
        try{ return normServer(server)+"/timeshift/"+enc(user)+"/"+enc(pass)+"/"+Math.max(1,minutes)+"/"+start+"/"+streamId+".ts"; }
        catch(Exception e){ return ""; }
    }
    /** "2026-12-17 10:05:00" -> "2026-12-17:10-05" (null if the text is not a time). */
    public static String timeshiftStart(String serverTime){
        if(serverTime==null) return null;
        Matcher m=Pattern.compile("(\\d{4}-\\d{2}-\\d{2})[ T](\\d{2}):(\\d{2})").matcher(serverTime);
        return m.find()?m.group(1)+":"+m.group(2)+"-"+m.group(3):null;
    }
    /** Player error par doosra format try karne ke liye (.ts <-> .m3u8). */
    public static String alternateUrl(String url){
        if(url==null) return null;
        String low=url.toLowerCase(java.util.Locale.ROOT);
        int q=low.indexOf('?'); int h=low.indexOf('#');
        int cut=q<0?h:(h<0?q:Math.min(q,h));
        String path=cut<0?low:low.substring(0,cut);
        String suffix=cut<0?"":url.substring(cut);
        if(path.endsWith(".ts")) return url.substring(0,path.length()-3)+".m3u8"+suffix;
        if(path.endsWith(".m3u8")) return url.substring(0,path.length()-5)+".ts"+suffix;
        return null;
    }
    public static class Item {
        public String id="", name="", logo="", category="", categoryId="", url="", kind="live", ext="", plot="", epgId="";
        public int season=0, episodeNum=0; public String seriesName="";
        public long added=0; public String rating=""; // Xtream "added" (unix s) for New rows
        public int archive=0; // catch-up days (Xtream tv_archive), 0 = none
        public Item(){}
        public Item(String id,String name,String logo,String cat,String catId,String url,String kind){
            this.id=id;this.name=name;this.logo=logo;this.category=cat;this.categoryId=catId;this.url=url;this.kind=kind;
        }
        public String key(){ return (kind==null?"live":kind)+":"+(id==null?"":id)+":"+(url==null?"":url); }
    }
    public static class Category { public String id="",name=""; public Category(String i,String n){id=i;name=n;} }

    // ---- Encrypted storage (AndroidKeyStore AES-GCM) ----
    public static class Store {
        private final SharedPreferences sp;
        private final Context ctx;
        public Store(Context c){ ctx=c.getApplicationContext(); sp=c.getSharedPreferences("rex_iptv",Context.MODE_PRIVATE); }
        /** Playlist cache (categories+items) encrypted file mein — app khulte hi
         *  purani list foran dikhti hai, loading wali jaga nahi aati. */
        private java.io.File cacheFile(String playlistId){
            String id=playlistId==null?"":playlistId;
            return new java.io.File(ctx.getFilesDir(),"cache_"+id.hashCode()+"_"+id.length()+".bin");
        }
        public void saveCache(String playlistId,String json){
            if(json==null) return;
            java.io.File tmp=null;
            try{
                Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE,key());
                java.io.File f=cacheFile(playlistId);
                tmp=new java.io.File(f.getParentFile(),f.getName()+".tmp");
                try(java.io.FileOutputStream os=new java.io.FileOutputStream(tmp)){
                    os.write(c.getIV()); os.write(c.doFinal(json.getBytes(StandardCharsets.UTF_8)));
                    os.getFD().sync();
                }
                if(!tmp.renameTo(f)){ // replace atomically where possible
                    try(java.io.FileInputStream in=new java.io.FileInputStream(tmp);
                        java.io.FileOutputStream os=new java.io.FileOutputStream(f)){
                        byte[] buf=new byte[65536]; int n;
                        while((n=in.read(buf))!=-1) os.write(buf,0,n);
                    }
                    tmp.delete();
                }
            }catch(Throwable ignored){ if(tmp!=null) tmp.delete(); }
        }
        public String loadCache(String playlistId){
            try{
                java.io.File f=cacheFile(playlistId);
                if(!f.exists()||f.length()<13||f.length()>256L*1024*1024) return null;
                byte[] all=java.nio.file.Files.readAllBytes(f.toPath());
                if(all.length<13) return null;
                Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,all,0,12));
                return new String(c.doFinal(all,12,all.length-12),StandardCharsets.UTF_8);
            }catch(Throwable e){ return null; }
        }
        public void deleteCache(String playlistId){
            try{ cacheFile(playlistId).delete(); }
            catch(Throwable ignored){}
        }
        SecretKey key() throws Exception {
            KeyStore ks=KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
            if(ks.containsAlias("rex_iptv_key")) return (SecretKey)ks.getKey("rex_iptv_key",null);
            KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder("rex_iptv_key",KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            return g.generateKey();
        }
        /** Decrypted values kept in memory: the list screen reads recent/favourites often. */
        private static final java.util.concurrent.ConcurrentHashMap<String,String> SECRETS=new java.util.concurrent.ConcurrentHashMap<>();
        public void putSecret(String k,String v){
            if(v!=null) SECRETS.put(k,v);
            try{
                Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE,key());
                String out=Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+"."+
                    Base64.encodeToString(c.doFinal(v.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
                sp.edit().putString(k,out).apply();
            }catch(Throwable ignored){ /* keystore failure must never crash the UI */ }
        }
        public String getSecret(String k,String def){
            String hit=SECRETS.get(k); if(hit!=null) return hit;
            String s; try{ s=sp.getString(k,null); }catch(Throwable e){ return def; }
            if(s==null) return def;
            try{
                String[] p=s.split("\\.",2);
                Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(p[0],Base64.NO_WRAP)));
                String v=new String(c.doFinal(Base64.decode(p[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
                SECRETS.put(k,v); return v;
            }catch(Throwable e){ return def; }
        }
        public List<Playlist> playlists(){
            List<Playlist> out=new ArrayList<>();
            try{ JSONArray a=new JSONArray(getSecret("playlists","[]"));
                for(int i=0;i<a.length();i++) out.add(Playlist.fromJson(a.getJSONObject(i)));
            }catch(Throwable ignored){}
            return out;
        }
        public void savePlaylists(List<Playlist> ps){
            try{ JSONArray a=new JSONArray();
                if(ps!=null) for(Playlist p:ps) if(p!=null) a.put(p.toJson());
                putSecret("playlists",a.toString());
            }catch(Throwable ignored){}
        }
        public String activeId(){ return pref("active",""); }
        public void setActiveId(String id){ sp.edit().putString("active",id).apply(); }
        // Favourites, recent and most viewed hold stream links (with the
        // Xtream login inside), so they are kept encrypted like playlists.
        // Old plain values are moved over once.
        private String secretOrPlain(String secret,String plain,String def){
            String v=getSecret(secret,null);
            if(v!=null) return v;
            String old=pref(plain,null);
            if(old!=null){ putSecret(secret,old); sp.edit().remove(plain).apply(); return old; }
            return def;
        }
        public java.util.Set<String> favs(){
            java.util.Set<String> out=new java.util.HashSet<>();
            try{
                String v=getSecret("sfavs",null);
                if(v==null){
                    java.util.Set<String> old=null;
                    try{ old=sp.getStringSet("favs",null); }catch(Throwable ignored){}
                    if(old!=null){ out.addAll(old); setFavs(out); }
                    return out;
                }
                JSONArray a=new JSONArray(v);
                for(int i=0;i<a.length();i++) out.add(a.optString(i));
            }catch(Throwable ignored){}
            return out;
        }
        public void setFavs(java.util.Set<String> s){
            putSecret("sfavs",new JSONArray(new ArrayList<>(s==null?new java.util.HashSet<String>():s)).toString());
            sp.edit().remove("favs").apply();
        }
        public List<String> recent(){
            List<String> o=new ArrayList<>();
            try{ JSONArray a=new JSONArray(secretOrPlain("srecent","recent","[]"));
                for(int i=0;i<a.length();i++) o.add(a.optString(i)); }catch(Throwable ignored){}
            return o;
        }
        public void addRecent(String key){
            List<String> r=recent(); r.remove(key); r.add(0,key);
            while(r.size()>100) r.remove(r.size()-1);
            putSecret("srecent",new JSONArray(r).toString());
        }
        public String mostViewedJson(){ return secretOrPlain("smv","most_viewed","{}"); }
        public void addView(String key){
            try{
                JSONObject o=new JSONObject(mostViewedJson());
                o.put(key,o.optInt(key,0)+1);
                putSecret("smv",o.toString());
            }catch(Throwable ignored){}
        }
        private static long bytes(String v){ return v==null?0:v.getBytes(StandardCharsets.UTF_8).length; }
        public long mostViewedSize(){ String v=mostViewedJson(); return "{}".equals(v)?0:bytes(v); }
        public long recentSize(){ String v=secretOrPlain("srecent","recent","[]"); return "[]".equals(v)?0:bytes(v); }
        public long lastStopsSize(){
            long n=0;
            for(java.util.Map.Entry<String,?> e:sp.getAll().entrySet())
                if(e.getKey().startsWith("res_")||e.getKey().startsWith("dur_")
                        ||e.getKey().startsWith("series_")||e.getKey().startsWith("w_"))
                    n+=e.getKey().length()+String.valueOf(e.getValue()).length();
            return n;
        }
        public void clearMostViewed(){ SECRETS.remove("smv"); sp.edit().remove("most_viewed").remove("smv").apply(); }
        public void clearRecent(){ SECRETS.remove("srecent"); sp.edit().remove("recent").remove("srecent").apply(); }
        public void clearLastStops(){
            SharedPreferences.Editor ed=sp.edit();
            for(String k:new java.util.ArrayList<>(sp.getAll().keySet()))
                if(k.startsWith("res_")||k.startsWith("dur_")||k.startsWith("series_")||k.startsWith("w_")) ed.remove(k);
            ed.apply();
        }
        public String pref(String k,String def){
            try{ String v=sp.getString(k,def); return v==null?def:v; }
            catch(Throwable e){ return def; } // wrong-typed restored value
        }
        /** Full backup: saari settings prefs (playlists secret alag se jata hai). */
        public java.util.Map<String,Object> allPrefs(){
            java.util.Map<String,Object> out=new java.util.HashMap<>();
            for(java.util.Map.Entry<String,?> e:sp.getAll().entrySet()){
                String k=e.getKey();
                if(k.equals("playlists")||k.equals("last_crash")||k.equals("sfavs")||k.equals("srecent")
                        ||k.equals("smv")||k.equals("favs")||k.equals("recent")||k.equals("most_viewed")
                        ||k.equals("sfolders")||k.equals("downloads")||k.equals("epg_sources")||k.equals("upd_last")) continue; // locked with this phone's key: they go in as readable lists
                out.put(k,e.getValue());
            }
            // encrypted ones go into the backup as plain values (favourites/recent are added by the caller)
            String mv=mostViewedJson(); if(!"{}".equals(mv)) out.put("most_viewed",mv);
            String fo=getSecret("sfolders","{}"); if(!"{}".equals(fo)) out.put("fav_folders",fo);
            return out;
        }
        public void restorePrefs(java.util.Map<String,Object> prefs){
            SharedPreferences.Editor ed=sp.edit();
            for(java.util.Map.Entry<String,Object> e:prefs.entrySet()){
                Object v=e.getValue();
                String k=e.getKey();
                // links with logins: stored encrypted
                if(k.equals("favs")&&v instanceof java.util.Set){
                    java.util.Set<String> set=new java.util.HashSet<>();
                    for(Object o:(java.util.Set<?>)v) set.add(String.valueOf(o));
                    ed.remove("favs"); putSecret("sfavs",new JSONArray(new ArrayList<>(set)).toString()); continue;
                }
                if(k.equals("recent")&&v instanceof String){ ed.remove("recent"); putSecret("srecent",(String)v); continue; }
                if(k.equals("most_viewed")&&v instanceof String){ ed.remove("most_viewed"); putSecret("smv",(String)v); continue; }
                if(k.equals("fav_folders")&&v instanceof String){ putSecret("sfolders",(String)v); continue; }
                if(k.equals("sfavs")||k.equals("srecent")||k.equals("smv")||k.equals("sfolders")
                    ||k.equals("downloads")||k.equals("epg_sources")||k.equals("playlists")||k.equals("last_crash")||k.equals("upd_last")) continue; // older backups hold them unreadable
                if(v instanceof String) ed.putString(e.getKey(),(String)v);
                else if(v instanceof Boolean) ed.putBoolean(e.getKey(),(Boolean)v);
                else if(v instanceof Number){
                    // resume positions long hain, baqi number bhi long rakhna mehfooz hai
                    if(e.getKey().startsWith("res_")) ed.putLong(e.getKey(),((Number)v).longValue());
                    else ed.putLong(e.getKey(),((Number)v).longValue());
                }
                else if(v instanceof java.util.Set){
                    java.util.Set<String> set=new java.util.HashSet<>();
                    for(Object o:(java.util.Set<?>)v) set.add(String.valueOf(o));
                    ed.putStringSet(e.getKey(),set);
                }
            }
            ed.apply();
        }
        /** Reset everything: playlists, settings, favourites, recent, resume sab saaf. */
        public void resetEverything(){
            SECRETS.clear(); sp.edit().clear().apply();
        }
        public void setPref(String k,String v){ sp.edit().putString(k,v).apply(); }
        public void clearUserData(){
            java.util.Set<String> keep=new java.util.HashSet<>();
            SECRETS.remove("sfavs"); SECRETS.remove("srecent"); SECRETS.remove("smv");
            sp.edit().remove("favs").remove("recent").remove("most_viewed")
                .remove("sfavs").remove("srecent").remove("smv").apply(); clearLastStops();
        }
        public long resume(String key){ return longPref(key==null?null:"res_"+key.hashCode()); }
        public long resumeDuration(String key){ return longPref(key==null?null:"dur_"+key.hashCode()); }
        private long longPref(String k){
            if(k==null) return 0;
            try{ return Math.max(0,sp.getLong(k,0)); }catch(Throwable e){ return 0; }
        }
        /** Last episode watched in a series: "episodeId|season|episode|pos|duration".
            No stream link or credentials are stored, only the episode id. */
        public String seriesLast(String seriesKey){
            return seriesKey==null?"":pref("series_"+seriesKey.hashCode(),"");
        }
        public void setSeriesLast(String seriesKey,String episodeId,int season,int episode,long pos,long dur){
            if(seriesKey==null||episodeId==null) return;
            sp.edit().putString("series_"+seriesKey.hashCode(),
                episodeId+"|"+season+"|"+episode+"|"+Math.max(0,pos)+"|"+Math.max(0,dur)).apply();
        }
        // Crash chup chaap na ho: wajah save karo, agli dafa app khule to dikhao.
        // URL/password jaisi cheez kabhi save nahi hoti.
        public void saveCrash(String msg){
            try{ sp.edit().putString("last_crash",sanitizeCrash(msg)).commit(); }catch(Exception ignored){}
        }
        public String takeCrash(){
            String s=pref("last_crash",""); if(!s.isEmpty()) sp.edit().remove("last_crash").apply();
            return s;
        }
        public static String sanitizeCrash(String msg){
            if(msg==null) return "Unknown error";
            String s=msg.replaceAll("https?://\\S+","[link]")
                        .replaceAll("(?i)/(live|movie|series)/[^/\\s]+/[^/\\s]+/","/$1/***/***/")
                        .replaceAll("(?i)(password|pass|username|user)=[^&\\s]+","$1=***");
            return s.length()>900?s.substring(0,900):s;
        }
        private static volatile boolean crashHandlerInstalled=false;
        public static void installCrashHandler(Context c){
            synchronized(Store.class){
                if(crashHandlerInstalled) return; // chaining handlers per activity can recurse
                crashHandlerInstalled=true;
            }
            final Thread.UncaughtExceptionHandler prev=Thread.getDefaultUncaughtExceptionHandler();
            final Store st=new Store(c);
            Thread.setDefaultUncaughtExceptionHandler((t,e)->{
                try{
                    StringBuilder sb=new StringBuilder();
                    sb.append(e.getClass().getSimpleName()).append(": ").append(String.valueOf(e.getMessage()));
                    StackTraceElement[] stt=e.getStackTrace();
                    for(int i=0;i<Math.min(8,stt.length);i++)
                        sb.append("\n  at ").append(stt[i].getClassName()).append(".")
                          .append(stt[i].getMethodName()).append(":").append(stt[i].getLineNumber());
                    if(e.getCause()!=null) sb.append("\nCause: ")
                        .append(e.getCause().getClass().getSimpleName()).append(": ")
                        .append(String.valueOf(e.getCause().getMessage()));
                    st.saveCrash(sb.toString());
                }
                catch(Throwable ignored){}
                if(prev!=null) prev.uncaughtException(t,e);
            });
        }
        public boolean isWatched(String key){
            if(key==null) return false;
            try{ return sp.getBoolean("w_"+key.hashCode(),false); }catch(Throwable e){ return false; }
        }
        public void setWatched(String key,boolean on){
            if(key==null) return;
            SharedPreferences.Editor ed=sp.edit();
            if(on) ed.putBoolean("w_"+key.hashCode(),true); else ed.remove("w_"+key.hashCode());
            ed.remove("res_"+key.hashCode()).apply();
        }
        // ---- hidden categories (per playlist and tab) ----
        public java.util.Set<String> hiddenCats(String playlistId,String kind){
            try{ java.util.Set<String> s=sp.getStringSet("hid_"+playlistId+"_"+kind,null);
                return s==null?new java.util.HashSet<>():new java.util.HashSet<>(s); }
            catch(Throwable e){ return new java.util.HashSet<>(); }
        }
        public void setHiddenCats(String playlistId,String kind,java.util.Set<String> ids){
            sp.edit().putStringSet("hid_"+playlistId+"_"+kind,new java.util.HashSet<>(ids)).apply();
        }
        // ---- parental lock: locked categories per playlist and tab ----
        public java.util.Set<String> lockedCats(String playlistId,String kind){
            try{ java.util.Set<String> s=sp.getStringSet("plock_"+playlistId+"_"+kind,null);
                return s==null?new java.util.HashSet<>():new java.util.HashSet<>(s); }
            catch(Throwable e){ return new java.util.HashSet<>(); }
        }
        public void setLockedCats(String playlistId,String kind,java.util.Set<String> ids){
            sp.edit().putStringSet("plock_"+playlistId+"_"+kind,new java.util.HashSet<>(ids)).apply();
        }
        // ---- favourite folders: {"Sports":[key,...]} (keys hold links, so encrypted) ----
        public LinkedHashMap<String,List<String>> folders(){
            LinkedHashMap<String,List<String>> out=new LinkedHashMap<>();
            try{ JSONObject o=new JSONObject(getSecret("sfolders","{}"));
                java.util.Iterator<String> ks=o.keys();
                while(ks.hasNext()){ String k=ks.next(); JSONArray a=o.optJSONArray(k);
                    List<String> l=new ArrayList<>();
                    if(a!=null) for(int i=0;i<a.length();i++) l.add(a.optString(i));
                    out.put(k,l); }
            }catch(Throwable ignored){}
            return out;
        }
        public void saveFolders(Map<String,List<String>> f){
            try{ JSONObject o=new JSONObject();
                for(Map.Entry<String,List<String>> e:f.entrySet()) o.put(e.getKey(),new JSONArray(e.getValue()));
                putSecret("sfolders",o.toString()); }catch(Throwable ignored){}
        }
        public void setResume(String key,long pos){ setResume(key,pos,0); }
        public void setResume(String key,long pos,long dur){
            if(key==null) return;
            SharedPreferences.Editor ed=sp.edit();
            // Finished (or barely started) videos restart from the beginning.
            if(dur>0&&pos>=dur*0.95) ed.putBoolean("w_"+key.hashCode(),true); // watched to the end
            if(pos<5000||(dur>0&&pos>=dur*0.95)) ed.remove("res_"+key.hashCode());
            else ed.putLong("res_"+key.hashCode(),pos);
            if(dur>0) ed.putLong("dur_"+key.hashCode(),dur);
            ed.apply();
        }
    }

    // ---- HTTP (streaming, no size cap: bari playlists bhi load hon) ----
    public static HttpURLConnection open(String url) throws Exception { return open(url,null); }
    public static HttpURLConnection open(String url,String ua) throws Exception {
        if(url==null) throw new Exception("Empty link");
        URL u=new URL(url.trim());
        if(!"http".equalsIgnoreCase(u.getProtocol())&&!"https".equalsIgnoreCase(u.getProtocol()))
            throw new Exception("Only http/https links are supported");
        // App DNS (Settings → DNS): http goes to the IP the chosen DNS gives, with the real Host header
        String hostHeader=null;
        if("http".equalsIgnoreCase(u.getProtocol())){
            String ip=Net.resolve(u.getHost());
            if(ip!=null){ hostHeader=u.getHost()+(u.getPort()>0&&u.getPort()!=80?":"+u.getPort():""); u=new URL("http",ip,u.getPort(),u.getFile()); }
        }
        HttpURLConnection c=(HttpURLConnection)u.openConnection();
        c.setConnectTimeout(20000); c.setReadTimeout(90000);
        c.setRequestProperty("User-Agent",ua==null||ua.trim().isEmpty()?"ReX IPTV/0.2":ua.trim());
        c.setRequestProperty("Accept-Encoding","gzip");
        if(hostHeader!=null){ c.setRequestProperty("Host",hostHeader); c.setInstanceFollowRedirects(false); } // redirects: followed by hand (they need the DNS too)
        else c.setInstanceFollowRedirects(true);
        return c;
    }
    /** Open and follow redirects manually, including http<->https hops
        that HttpURLConnection refuses on its own (many logo/stream CDNs
        redirect that way, which left thumbnails as placeholders).
        The customizer re-applies per-request headers (Range, Accept)
        on every hop. Returns a connection whose response code is final. */
    public static HttpURLConnection openFollowingRedirects(String url,String ua,
            java.util.function.Consumer<HttpURLConnection> customizer) throws Exception {
        String current=url==null?"":url.trim();
        for(int hop=0;hop<=6;hop++){
            HttpURLConnection c=open(current,ua);
            if(customizer!=null) customizer.accept(c);
            int code=c.getResponseCode();
            if(code==301||code==302||code==303||code==307||code==308){
                String loc=c.getHeaderField("Location");
                try{ c.disconnect(); }catch(Throwable ignored){}
                if(loc==null||loc.trim().isEmpty()) throw new Exception("HTTP "+code);
                current=new URL(new URL(current),loc.trim()).toString();
                continue;
            }
            return c;
        }
        throw new Exception("Too many redirects");
    }
    public static InputStream bodyStream(HttpURLConnection c) throws Exception {
        int code=c.getResponseCode();
        InputStream in=code>=400?c.getErrorStream():c.getInputStream();
        if(in==null) throw new Exception("HTTP "+code);
        if("gzip".equalsIgnoreCase(c.getContentEncoding())) in=new GZIPInputStream(in);
        if(code>=400){
            try{ in.close(); }catch(Exception ignored){}
            try{ c.disconnect(); }catch(Exception ignored){}
            throw new Exception("HTTP "+code+" — the server did not respond");
        }
        return new BufferedInputStream(in,64*1024);
    }
    /** The server answered, but not with a list. */
    public static class NotListException extends Exception { NotListException(){ super("The server sent no list"); } }
    /** Download progress: bytes read so far and the size the server gave (-1 when it gave none). */
    public interface Progress { void on(long read,long total); }
    static final class CountIn extends java.io.FilterInputStream {
        long n, last; final long total; final Progress pr;
        CountIn(InputStream in,long total,Progress pr){ super(in); this.total=total; this.pr=pr; }
        @Override public int read() throws java.io.IOException { int b=super.read(); if(b>=0) add(1); return b; }
        @Override public int read(byte[] b,int o,int l) throws java.io.IOException { int r=super.read(b,o,l); if(r>0) add(r); return r; }
        void add(long k){ n+=k; if(n-last>=64*1024){ last=n; try{ pr.on(n,total); }catch(Throwable ignored){} } }
    }
    /** Like httpReader, and tells how much of the answer has arrived (for "Updating 45%"). */
    public static BufferedReader httpReader(String url,String ua,Progress pr) throws Exception {
        if(pr==null) return httpReader(url,ua);
        HttpURLConnection c=openFollowingRedirects(url,ua,null);
        if(c.getResponseCode()>=400) bodyStream(c); // throws with the HTTP code
        InputStream in=new CountIn(c.getInputStream(),c.getContentLengthLong(),pr);
        if("gzip".equalsIgnoreCase(c.getContentEncoding())) in=new GZIPInputStream(in);
        return new BufferedReader(new InputStreamReader(new BufferedInputStream(in,64*1024),StandardCharsets.UTF_8),64*1024);
    }
    public static BufferedReader httpReader(String url) throws Exception { return httpReader(url,null); }
    public static BufferedReader httpReader(String url,String ua) throws Exception {
        return new BufferedReader(new InputStreamReader(bodyStream(openFollowingRedirects(url,ua,null)),StandardCharsets.UTF_8),64*1024);
    }
    /** Sirf chhote jawabon ke liye (auth, EPG, episodes). Bari list ke liye streaming use karo. */
    public static String httpGet(String url) throws Exception { return httpGet(url,null); }
    public static String httpGet(String url,String ua) throws Exception {
        StringBuilder sb=new StringBuilder();
        try(BufferedReader r=httpReader(url,ua)){
            char[] buf=new char[32768]; int n;
            while((n=r.read(buf))!=-1){
                sb.append(buf,0,n);
                if(sb.length()>48*1024*1024) throw new Exception("Server response is too large");
            }
        }
        return sb.toString();
    }
    public static String enc(String s) throws Exception { return URLEncoder.encode(s==null?"":s,"UTF-8"); }
    public static String normServer(String s){
        s=s==null?"":s.trim(); while(s.endsWith("/")) s=s.substring(0,s.length()-1);
        if(!s.startsWith("http://")&&!s.startsWith("https://")) s="http://"+s;
        return s;
    }

    // ---- Resume / episodes (pure helpers, unit tested) ----
    public static double resumeFraction(long pos,long dur){
        if(pos<=0||dur<=0) return 0;
        return Math.max(0,Math.min(1,(double)pos/dur));
    }
    public static boolean resumeWorthwhile(long pos,long dur){
        return pos>5000&&(dur<=0||pos<dur*0.95);
    }
    /** Chromecast: the default receiver plays HLS, not raw MPEG-TS, so a
        live .ts link is cast as its .m3u8 twin when one exists. */
    public static String castUrl(String url){
        if(url==null) return "";
        String low=url.toLowerCase(java.util.Locale.ROOT);
        int q=low.indexOf('?'); int h=low.indexOf('#');
        int cut=q<0?h:(h<0?q:Math.min(q,h));
        String path=cut<0?low:low.substring(0,cut);
        if(path.endsWith(".ts")){
            String alt=alternateUrl(url);
            if(alt!=null) return alt;
        }
        return url;
    }
    public static String castContentType(String url){
        String low=url==null?"":url.toLowerCase(java.util.Locale.ROOT);
        int q=low.indexOf('?'); int h=low.indexOf('#');
        int cut=q<0?h:(h<0?q:Math.min(q,h));
        String path=cut<0?low:low.substring(0,cut);
        if(path.endsWith(".m3u8")) return "application/x-mpegURL";
        if(path.endsWith(".mp4")||path.endsWith(".m4v")) return "video/mp4";
        if(path.endsWith(".mkv")) return "video/x-matroska";
        if(path.endsWith(".webm")) return "video/webm";
        if(path.endsWith(".ts")) return "video/mp2t";
        if(path.endsWith(".mpd")) return "application/dash+xml";
        return "video/mp4";
    }
    /** "-12:34" remaining label for the full-screen player. */
    public static String formatRemaining(long pos,long dur){
        if(dur<=0) return "";
        return "-"+formatClock(Math.max(0,dur-Math.max(0,pos)));
    }
    public static String formatClock(long ms){
        if(ms<=0) return "0:00";
        long sec=ms/1000, h=sec/3600, m=(sec%3600)/60, s2=sec%60;
        return h>0?String.format(java.util.Locale.US,"%d:%02d:%02d",h,m,s2)
                  :String.format(java.util.Locale.US,"%d:%02d",m,s2);
    }
    /** "S1 E3" label; parses S01E03 from a title when numbers are unknown. */
    public static int[] parseSeasonEpisode(String name){
        int[] out={0,0};
        if(name==null) return out;
        Matcher m=Pattern.compile("(?i)\\bS(\\d{1,2})\\s*E(\\d{1,3})\\b").matcher(name);
        if(m.find()){ out[0]=Integer.parseInt(m.group(1)); out[1]=Integer.parseInt(m.group(2)); }
        return out;
    }
    public static String episodeLabel(int season,int episode){
        if(season>0&&episode>0) return "S"+season+" E"+episode;
        if(episode>0) return "Episode "+episode;
        if(season>0) return "Season "+season;
        return "Episode";
    }
    /** Which episode to play when a series is tapped: the last one watched
        (resume), else the first partly-watched, else S1E1 (index 0). */
    public static int chooseEpisodeIndex(List<Item> eps,String lastEpisodeId,
            java.util.function.ToLongFunction<Item> resumePos,
            java.util.function.ToLongFunction<Item> resumeDur){
        if(eps==null||eps.isEmpty()) return 0;
        if(lastEpisodeId!=null&&!lastEpisodeId.isEmpty())
            for(int i=0;i<eps.size();i++) if(lastEpisodeId.equals(eps.get(i).id)) return i;
        for(int i=0;i<eps.size();i++)
            if(resumeWorthwhile(resumePos.applyAsLong(eps.get(i)),resumeDur.applyAsLong(eps.get(i)))) return i;
        return 0;
    }
    public static String seriesLastEpisodeId(String stored){
        if(stored==null||stored.isEmpty()) return "";
        int bar=stored.indexOf('|');
        return bar>0?stored.substring(0,bar):stored;
    }

    // ---- Sorting (3-dot menu: Sorting) ----
    /** mode: original | name_asc | name_desc. Recent order caller sambhalta hai. */
    public static void sortItems(List<Item> items,String mode){
        if(items==null||mode==null||mode.equals("original")) return;
        java.util.Comparator<Item> byName=java.util.Comparator.comparing(
            (Item i)->i.name==null?"":i.name,String.CASE_INSENSITIVE_ORDER);
        if(mode.equals("name_desc")) byName=byName.reversed();
        else if(!mode.equals("name_asc")&&!mode.startsWith("count")) return;
        if(mode.startsWith("count")) return; // items par count nahi hota, original rehta hai
        items.sort(byName);
    }
    /** Category rows {id,name,count}: pinned (All/Recent/Favorites) pehle waisay hi,
     *  baqi sorting mode se. mode: original|name_asc|name_desc|count_desc|count_asc */
    public static void sortCategoryRows(List<String[]> rows,String mode,int pinned){
        if(rows==null||mode==null||mode.equals("original")||rows.size()<=pinned) return;
        List<String[]> tail=new ArrayList<>(rows.subList(pinned,rows.size()));
        java.util.Comparator<String[]> cmp;
        switch(mode){
            case "name_asc": cmp=java.util.Comparator.comparing((String[] r)->rowName(r),String.CASE_INSENSITIVE_ORDER); break;
            case "name_desc": cmp=java.util.Comparator.comparing((String[] r)->rowName(r),String.CASE_INSENSITIVE_ORDER).reversed(); break;
            case "count_desc": cmp=java.util.Comparator.comparingInt((String[] r)->parseCount(r)).reversed()
                    .thenComparing((String[] r)->rowName(r),String.CASE_INSENSITIVE_ORDER); break;
            case "count_asc": cmp=java.util.Comparator.comparingInt((String[] r)->parseCount(r))
                    .thenComparing((String[] r)->rowName(r),String.CASE_INSENSITIVE_ORDER); break;
            default: return;
        }
        tail.sort(cmp);
        for(int i=0;i<tail.size();i++) rows.set(pinned+i,tail.get(i));
    }
    static String rowName(String[] r){ return r!=null&&r.length>1&&r[1]!=null?r[1]:""; }
    static int parseCount(String[] r){
        try{ return r!=null&&r.length>2&&r[2]!=null&&!r[2].isEmpty()?Integer.parseInt(r[2].trim()):0; }
        catch(Exception e){ return 0; }
    }
    // ---- Additional settings helpers (sab functional, persisted prefs) ----
    public static int bufferMillis(String v){
        if("Small".equals(v)) return 8000;
        if("Large".equals(v)) return 45000;
        if("Very large".equals(v)) return 90000;
        return 20000; // Default
    }
    public static int sleepMinutes(String v){
        if(v==null||v.equals("Off")) return 0;
        try{ return Integer.parseInt(v.replaceAll("[^0-9]","")); }catch(Exception e){ return 0; }
    }
    public static int rewindSeconds(String v){
        try{ int n=Integer.parseInt(String.valueOf(v).replaceAll("[^0-9]","")); return n>0?n:10; }
        catch(Exception e){ return 10; }
    }
    public static int infoPanelSeconds(String v){
        if("Always".equals(v)) return 0;
        try{ int n=Integer.parseInt(String.valueOf(v).replaceAll("[^0-9]","")); return n>0?n:4; }
        catch(Exception e){ return 4; }
    }
    public static float textScale(String v){
        if("Small".equals(v)) return 0.9f;
        if("Large".equals(v)) return 1.12f;
        if("Extra large".equals(v)) return 1.25f;
        return 1f;
    }
    public static float screenScale(String v){
        try{ float n=Float.parseFloat(String.valueOf(v).replaceAll("[^0-9.]","")); return n>=70&&n<=130?n/100f:1f; }
        catch(Exception e){ return 1f; }
    }
    public static String formatFileSize(long bytes){
        if(bytes<0) bytes=0;
        if(bytes<1024) return bytes+" B";
        if(bytes<1024*1024) return String.format(java.util.Locale.US,"%.1f kB",bytes/1024f);
        return String.format(java.util.Locale.US,"%.1f MB",bytes/(1024f*1024f));
    }
    /** Auto: the phone's hardware decoder first; a video it cannot play goes to the software decoder by itself. */
    public static final String[] PROCESSING_OPTIONS=
        {"Auto","Only hardware","Prefer hardware","Only software","Prefer software"};
    public static String normalizeProcessing(String v){
        for(String o:PROCESSING_OPTIONS) if(o.equals(v)) return v;
        return "Auto"; // default, also replaces old unknown values
    }
    public static String normalizeLogoUrl(String url){ return normalizeLogoUrl(url,null); }
    /** Logo URLs from real panels are messy: relative paths, no scheme,
        HTML entities, surrounding quotes, spaces, "null". Resolve them
        against the playlist base so thumbnails actually load; only a
        truly empty logo stays empty (placeholder). */
    public static String normalizeLogoUrl(String url,String base){
        if(url==null) return "";
        String u=url.trim();
        while(u.length()>=2&&((u.startsWith("\"")&&u.endsWith("\""))
                ||(u.startsWith("'")&&u.endsWith("'"))))
            u=u.substring(1,u.length()-1).trim();
        u=u.replace("&amp;","&").replace("&#38;","&").replace("&quot;","\"")
                .replace("\\u0026","&").replace("\\/","/");
        if(u.startsWith("<")&&u.endsWith(">")) u=u.substring(1,u.length()-1).trim();
        if(u.isEmpty()||u.equalsIgnoreCase("null")||u.equalsIgnoreCase("n/a")
                ||u.equals("-")||u.equalsIgnoreCase("none")) return "";
        if(u.startsWith("data:image/")) return u;
        u=u.replace("\\","/").replace(" ","%20");
        try{
            if(u.startsWith("//")){
                String scheme="https";
                if(base!=null&&base.trim().toLowerCase(java.util.Locale.ROOT).startsWith("http://")) scheme="http";
                return scheme+":"+u;
            }
            String low=u.toLowerCase(java.util.Locale.ROOT);
            if(low.startsWith("http://")||low.startsWith("https://")) return u;
            if(base!=null&&!base.trim().isEmpty()){
                String b=base.trim();
                if(!b.toLowerCase(java.util.Locale.ROOT).startsWith("http")) b=normServer(b);
                String last=b.substring(b.lastIndexOf('/')+1);
                String ctx=b.endsWith("/")||last.contains(".")?b:b+"/";
                return new URL(new URL(ctx),u).toString();
            }
            // Bare host/path like "cdn.example.com/logo.png" or "www.x/y.png"
            if(u.matches("(?i)[a-z0-9.-]+\\.[a-z]{2,}([/:].*)?")) return "http://"+u;
            return "";
        }catch(Exception e){ return ""; }
    }
    /** Playlist base for resolving relative logo URLs. */
    public static String logoBase(Playlist p){
        if(p==null) return null;
        if("xtream".equals(p.type)) return normServer(p.server);
        if(p.m3u!=null&&p.m3u.trim().toLowerCase(java.util.Locale.ROOT).startsWith("http")) return p.m3u.trim();
        return null;
    }
    // ---- Daily auto-refresh schedule ----
    /** "Everyday" = last refresh ke theek 24 ghante baad due (aaj 5 baje
     *  refresh hua to kal 5 baje). App chal rahi ho to refresh nahi hota;
     *  due ke baad app restart/relaunch ho tab silent refresh hota hai. */
    public static final String[] UPDATE_FREQS={"Every 6 hours","Every 12 hours","Everyday","Every 3 days","Every week","Never"};
    public static long refreshIntervalMillis(String freq){
        if(freq==null) return 24L*3600*1000;
        switch(freq){
            case "Every 6 hours": return 6L*3600*1000;
            case "Every 12 hours": return 12L*3600*1000;
            case "Every 3 days": return 3L*24*3600*1000;
            case "Every week": return 7L*24*3600*1000;
            case "Never": return -1;
            default: return 24L*3600*1000; // Everyday
        }
    }
    public static boolean refreshDue(long updatedAt,String freq,long now){
        long iv=refreshIntervalMillis(freq);
        if(iv<0) return false;
        if(updatedAt<=0) return true;
        return now>=updatedAt+iv;
    }
    // ---- Playlist cache JSON (categories + items + loaded tabs) ----
    public static String cacheToJson(Map<String,List<Category>> cats,
                                     Map<String,List<Item>> data,
                                     java.util.Set<String> loaded) throws Exception {
        JSONObject root=new JSONObject();
        JSONObject cj=new JSONObject();
        for(Map.Entry<String,List<Category>> e:cats.entrySet()){
            JSONArray a=new JSONArray();
            for(Category c:e.getValue()) a.put(new JSONArray().put(c.id).put(c.name));
            cj.put(e.getKey(),a);
        }
        root.put("cats",cj);
        JSONObject dj=new JSONObject();
        for(Map.Entry<String,List<Item>> e:data.entrySet()){
            JSONArray a=new JSONArray();
            for(Item it:e.getValue())
                a.put(new JSONArray().put(it.id).put(it.name).put(it.logo).put(it.category)
                    .put(it.categoryId).put(it.url).put(it.kind).put(it.ext).put(it.epgId).put(it.archive).put(it.added).put(it.rating));
            dj.put(e.getKey(),a);
        }
        root.put("items",dj);
        root.put("loaded",new JSONArray(new ArrayList<>(loaded)));
        return root.toString();
    }
    public static boolean cacheFromJson(String json,Map<String,List<Category>> cats,
                                        Map<String,List<Item>> data,java.util.Set<String> loaded){
        if(json==null||cats==null||data==null||loaded==null) return false;
        try{
            JSONObject root=new JSONObject(json);
            JSONObject cj=root.optJSONObject("cats");
            if(cj!=null){ java.util.Iterator<String> ks=cj.keys();
                while(ks.hasNext()){ String k=ks.next(); JSONArray a=cj.optJSONArray(k);
                    List<Category> out=new ArrayList<>();
                    if(a!=null) for(int i=0;i<a.length();i++){ JSONArray r=a.getJSONArray(i);
                        out.add(new Category(r.optString(0),r.optString(1))); }
                    cats.put(k,out);
                } }
            JSONObject dj=root.optJSONObject("items");
            if(dj!=null){ java.util.Iterator<String> ks=dj.keys();
                while(ks.hasNext()){ String k=ks.next(); JSONArray a=dj.optJSONArray(k);
                    List<Item> out=new ArrayList<>();
                    if(a!=null) for(int i=0;i<a.length();i++){ JSONArray r=a.getJSONArray(i);
                        Item it=new Item(r.optString(0),r.optString(1),r.optString(2),r.optString(3),
                            r.optString(4),r.optString(5),r.optString(6));
                        it.ext=r.optString(7); it.epgId=r.optString(8); it.archive=r.optInt(9,0); it.added=r.optLong(10,0); it.rating=r.optString(11,""); out.add(it); }
                    data.put(k,out);
                } }
            JSONArray ld=root.optJSONArray("loaded");
            if(ld!=null) for(int i=0;i<ld.length();i++) loaded.add(ld.optString(i));
            return true;
        }catch(Throwable e){ return false; }
    }

    // ---- Xtream ----
    public static class Xtream {
        public final Playlist p;
        public volatile Progress progress; // stream lists report how much has arrived
        public Xtream(Playlist p){this.p=p;}
        public String apiUrl(String action) throws Exception {
            String u=normServer(p.server)+"/player_api.php?username="+enc(p.user)+"&password="+enc(p.pass);
            if(action!=null) u+="&action="+action;
            return u;
        }
        public String api(String action) throws Exception { return httpGet(apiUrl(action),p.ua()); }
        public JSONObject auth() throws Exception { return new JSONObject(api(null)); }

        private static String nextString(JsonReader r) throws Exception {
            JsonToken t=r.peek();
            if(t==JsonToken.NULL){ r.nextNull(); return ""; }
            if(t==JsonToken.BOOLEAN) return String.valueOf(r.nextBoolean());
            if(t==JsonToken.BEGIN_OBJECT||t==JsonToken.BEGIN_ARRAY){ r.skipValue(); return ""; }
            return r.nextString();
        }
        /** Logo value: plain string, or first string of an array
            (backdrop_path is an array on many panels). */
        private static String nextLogoValue(JsonReader r) throws Exception {
            JsonToken t=r.peek();
            if(t==JsonToken.BEGIN_ARRAY){
                String found="";
                r.beginArray();
                while(r.hasNext()){
                    if(found.isEmpty()&&r.peek()==JsonToken.STRING) found=r.nextString();
                    else r.skipValue();
                }
                r.endArray();
                return found;
            }
            return nextString(r);
        }
        /** Categories pehle, streaming parse — poora jawab memory mein nahi aata. */
        public List<Category> categories(String kind) throws Exception {
            String a="movie".equals(kind)?"get_vod_categories":"series".equals(kind)?"get_series_categories":"get_live_categories";
            List<Category> out=new ArrayList<>();
            try(JsonReader r=new JsonReader(httpReader(apiUrl(a),p.ua()))){
                needList(r);
                r.beginArray();
                while(r.hasNext()){
                    if(r.peek()!=JsonToken.BEGIN_OBJECT){ r.skipValue(); continue; }
                    String id="",name="";
                    r.beginObject();
                    while(r.hasNext()){
                        String k=r.nextName();
                        if(k.equals("category_id")) id=nextString(r);
                        else if(k.equals("category_name")) name=nextString(r);
                        else r.skipValue();
                    }
                    r.endObject();
                    if(!id.isEmpty()) out.add(new Category(id,name));
                }
                r.endArray();
            }
            return out;
        }
        /** An error page, a message or nothing at all in place of a list must never count as an empty list. */
        private static void needList(JsonReader r) throws Exception {
            boolean ok; try{ ok=r.peek()==JsonToken.BEGIN_ARRAY; }catch(java.io.EOFException|android.util.MalformedJsonException x){ ok=false; }
            if(!ok) throw new NotListException();
        }
        public List<Item> streams(String kind, Map<String,String> catNames) throws Exception {
            return streams(kind,catNames,null);
        }
        /** Ek tab ki list streaming parse; categoryId do to sirf wohi category aati hai. */
        public List<Item> streams(String kind, Map<String,String> catNames, String categoryId) throws Exception {
            String a="movie".equals(kind)?"get_vod_streams":"series".equals(kind)?"get_series":"get_live_streams";
            if(categoryId!=null&&!categoryId.isEmpty()) a+="&category_id="+enc(categoryId);
            List<Item> out=new ArrayList<>();
            String base=normServer(p.server);
            String userEnc=enc(p.user), passEnc=enc(p.pass);
            try(JsonReader r=new JsonReader(httpReader(apiUrl(a),p.ua(),progress))){
                needList(r);
                r.beginArray();
                while(r.hasNext()){
                    if(r.peek()!=JsonToken.BEGIN_OBJECT){ r.skipValue(); continue; }
                    String id="",name="",catId="",logo="",ext="mp4",epgId="";
                    Map<String,String> logoCands=new LinkedHashMap<>();
                    boolean arch=false; int archDays=0; long added=0; String rating="";
                    r.beginObject();
                    while(r.hasNext()){
                        String k=r.nextName();
                        switch(k){
                            case "stream_id": case "series_id": id=nextString(r); break;
                            case "name": name=nextString(r); break;
                            case "category_id": catId=nextString(r); break;
                            case "stream_icon": case "cover": case "cover_big":
                            case "movie_image": case "logo": case "icon":
                            case "thumbnail": case "poster": case "backdrop_path":
                            case "image": case "img": case "picture": case "thumb":
                            case "poster_path": case "cover_path": case "channel_logo":
                            case "logo_url": case "stream_icon_big": case "backdrop":
                                { String v=nextLogoValue(r);
                                  if(v!=null&&!v.trim().isEmpty()&&!logoCands.containsKey(k))
                                      logoCands.put(k,v.trim()); }
                                break;
                            case "container_extension": ext=nextString(r); if(ext.isEmpty()) ext="mp4"; break;
                            case "epg_channel_id": epgId=nextString(r); break;
                            case "added": case "last_modified": { String v=nextString(r).trim(); try{ long t=Long.parseLong(v); if(t>added) added=t; }catch(Exception ex){} } break;
                            case "rating": case "rating_5based": { String v=nextString(r).trim(); if(rating.isEmpty()&&!v.isEmpty()&&!v.equals("0")) rating=v; } break;
                            case "tv_archive": { String v=nextString(r); arch="1".equals(v.trim())||"true".equalsIgnoreCase(v.trim()); } break;
                            case "tv_archive_duration": try{ archDays=Integer.parseInt(nextString(r).trim()); }catch(Exception ex){ archDays=0; } break;
                            default: r.skipValue(); // plot waghera bari fields store nahi karte
                        }
                    }
                    r.endObject();
                    for(String lk:new String[]{"cover_big","movie_image","cover","poster",
                            "poster_path","stream_icon_big","stream_icon","thumbnail",
                            "thumb","channel_logo","logo_url","logo","image","img",
                            "picture","icon","backdrop_path","backdrop","cover_path"})
                        if(logoCands.containsKey(lk)){ logo=logoCands.get(lk); break; }
                    if(id.isEmpty()) continue;
                    String url="series".equals(kind)?"":streamUrl(p.server,p.user,p.pass,kind,id,ext,p.streamType);
                    Item it=new Item(id,name,logo,catNames==null?"":catNames.getOrDefault(catId,""),catId,url,kind);
                    it.ext=ext; it.epgId=epgId; it.added=added; it.rating=rating;
                    if(arch&&"live".equals(kind)) it.archive=Math.max(1,Math.min(30,archDays>0?archDays:1));
                    out.add(it);
                }
                r.endArray();
            }
            return out;
        }
        public List<Item> episodes(String seriesId,String seriesName) throws Exception {
            JSONObject o=new JSONObject(api("get_series_info&series_id="+enc(seriesId)));
            List<Item> out=new ArrayList<>(); String base=normServer(p.server);
            JSONObject eps=o.optJSONObject("episodes"); if(eps==null) return out;
            String seriesCover="";
            JSONObject info=o.optJSONObject("info");
            if(info!=null){
                for(String lk:new String[]{"cover_big","movie_image","cover","poster",
                        "thumbnail","stream_icon","backdrop_path","backdrop"})
                    if(seriesCover.isEmpty()) seriesCover=info.optString(lk);
            }
            java.util.Iterator<String> seasons=eps.keys();
            List<String> sKeys=new ArrayList<>(); while(seasons.hasNext()) sKeys.add(seasons.next());
            java.util.Collections.sort(sKeys,(a,b)->{try{return Integer.compare(Integer.parseInt(a),Integer.parseInt(b));}catch(Exception e){return a.compareTo(b);}});
            for(String s:sKeys){ JSONArray arr=eps.optJSONArray(s); if(arr==null) continue;
                List<Item> seasonItems=new ArrayList<>();
                for(int i=0;i<arr.length();i++){ JSONObject e=arr.getJSONObject(i);
                    String id=e.optString("id"); String ext=e.optString("container_extension","mp4");
                    int seasonNum=0, epNum=0;
                    try{ seasonNum=Integer.parseInt(s); }catch(Exception ignored){}
                    try{ epNum=Integer.parseInt(e.optString("episode_num","0")); }catch(Exception ignored){}
                    String title=e.optString("title","").trim();
                    int[] parsed=parseSeasonEpisode(title);
                    if(seasonNum==0) seasonNum=parsed[0];
                    if(epNum==0) epNum=parsed[1]>0?parsed[1]:i+1;
                    // Clean name: drop the repeated series title servers embed,
                    // e.g. "EN: Show (2026) S01E01" -> "S1 E1" (+ real title if any).
                    String clean=title;
                    if(seriesName!=null&&!seriesName.trim().isEmpty())
                        clean=clean.replace(seriesName.trim(),"").trim();
                    clean=clean.replaceAll("(?i)\\bS\\d{1,2}\\s*E\\d{1,3}\\b","")
                               .replaceAll("^[\\s\\-–—:]+","").trim();
                    String label=episodeLabel(seasonNum,epNum);
                    String name=clean.isEmpty()||clean.equalsIgnoreCase("episode "+epNum)
                        ? label : label+" — "+clean;
                    String epLogo=seriesCover;
                    JSONObject ei=e.optJSONObject("info");
                    if(ei!=null){
                        String v="";
                        for(String lk:new String[]{"movie_image","still_path","cover",
                                "thumbnail","poster","image"})
                            if(v.isEmpty()) v=ei.optString(lk);
                        if(!v.isEmpty()) epLogo=v;
                    }
                    if(epLogo.isEmpty()) epLogo=e.optString("still_path");
                    Item it=new Item(id,name,epLogo,"Season "+seasonNum,s,
                        streamUrl(p.server,p.user,p.pass,"episode",id,ext,p.streamType),"episode");
                    it.ext=ext; it.season=seasonNum; it.episodeNum=epNum;
                    it.seriesName=seriesName==null?"":seriesName;
                    seasonItems.add(it);
                }
                seasonItems.sort(java.util.Comparator.comparingInt(a->a.episodeNum));
                out.addAll(seasonItems);
            }
            return out;
        }
        public String shortEpg(String streamId) {
            try{
                JSONObject o=new JSONObject(api("get_short_epg&stream_id="+enc(streamId)+"&limit=4"));
                JSONArray arr=o.optJSONArray("epg_listings"); if(arr==null||arr.length()==0) return "";
                StringBuilder sb=new StringBuilder();
                for(int i=0;i<arr.length();i++){ JSONObject e=arr.getJSONObject(i);
                    String t=decodeB64(e.optString("title")); String d=decodeB64(e.optString("description"));
                    long st=e.optLong("start_timestamp",0), en=e.optLong("end_timestamp",0);
                    String when="";
                    if(st>0){ java.text.SimpleDateFormat f=new java.text.SimpleDateFormat("hh:mm a",java.util.Locale.US);
                        when=f.format(new java.util.Date(st*1000))+(en>0?" – "+f.format(new java.util.Date(en*1000)):"")+"  "; }
                    sb.append(i==0?"▶ NOW: ":"• ").append(when).append(t);
                    if(!d.isEmpty()) sb.append("\n").append(d);
                    sb.append("\n\n");
                }
                return sb.toString().trim();
            }catch(Exception e){ return ""; }
        }
        /** A poster for a movie / series that has none in the list: from its details (movie_image, cover_big, cover, backdrop). */
        public String posterFor(String kind,String id){
            try{
                JSONObject o=new JSONObject(api(("series".equals(kind)?"get_series_info&series_id=":"get_vod_info&vod_id=")+enc(id)));
                JSONObject i=o.optJSONObject("info"); if(i==null) return "";
                for(String k:new String[]{"movie_image","cover_big","cover","stream_icon"}){ String v=clean(i.optString(k)); if(v.startsWith("http")) return v; }
                org.json.JSONArray b=i.optJSONArray("backdrop_path");
                if(b!=null&&b.length()>0&&b.optString(0).startsWith("http")) return b.optString(0);
                return "";
            }catch(Exception e){ return ""; }
        }
        /** Movie details (get_vod_info): {text, trailer url or ""}. */
        public String[] vodInfo(String vodId){
            try{
                JSONObject o=new JSONObject(api("get_vod_info&vod_id="+enc(vodId)));
                JSONObject i=o.optJSONObject("info"); if(i==null) return new String[]{"",""};
                return new String[]{formatInfo(i),trailerUrl(i.optString("youtube_trailer"))};
            }catch(Exception e){ return new String[]{"",""}; }
        }
        static String trailerUrl(String t){
            if(t==null) return "";
            t=t.trim(); if(t.isEmpty()||t.equalsIgnoreCase("null")) return "";
            if(t.startsWith("http")) return t;
            return "https://www.youtube.com/watch?v="+t;
        }
        static String clean(String v){ return v==null||v.equalsIgnoreCase("null")?"":v.trim(); }
        /** "★ 7.4  •  2023  •  1h 52m  •  Action, Drama" + plot + cast/director. */
        public static String formatInfo(JSONObject i){
            StringBuilder head=new StringBuilder();
            String rating=clean(i.optString("rating"));
            if(rating.isEmpty()) rating=clean(i.optString("rating_5based"));
            try{ double rv=Double.parseDouble(rating); if(rv>0) head.append("★ ").append(String.format(java.util.Locale.US,"%.1f",rv)); }catch(Exception ignored){}
            String year=clean(i.optString("releasedate")); if(year.isEmpty()) year=clean(i.optString("release_date"));
            if(year.length()>=4){ if(head.length()>0) head.append("  •  "); head.append(year,0,4); }
            String dur=clean(i.optString("duration"));
            if(dur.isEmpty()){ int secs=i.optInt("duration_secs",0); if(secs>0) dur=(secs/3600>0?secs/3600+"h ":"")+(secs%3600)/60+"m"; }
            if(!dur.isEmpty()){ if(head.length()>0) head.append("  •  "); head.append(dur); }
            String genre=clean(i.optString("genre"));
            if(!genre.isEmpty()){ if(head.length()>0) head.append("  •  "); head.append(genre); }
            StringBuilder sb=new StringBuilder(head);
            String plot=clean(i.optString("plot")); if(plot.isEmpty()) plot=clean(i.optString("description"));
            if(!plot.isEmpty()) sb.append(sb.length()>0?"\n\n":"").append(plot);
            String cast=clean(i.optString("cast")); if(cast.isEmpty()) cast=clean(i.optString("actors"));
            if(!cast.isEmpty()) sb.append("\n\nCast: ").append(cast);
            String dir=clean(i.optString("director"));
            if(!dir.isEmpty()) sb.append("\nDirector: ").append(dir);
            return sb.toString().trim();
        }
        /** Past programmes that can be replayed: {label, start, minutes, title}, newest first. */
        public List<String[]> archiveList(String streamId,int days){
            List<String[]> out=new ArrayList<>();
            try{
                JSONObject o=new JSONObject(api("get_simple_data_table&stream_id="+enc(streamId)));
                JSONArray arr=o.optJSONArray("epg_listings"); if(arr==null) return out;
                long now=System.currentTimeMillis()/1000, oldest=now-Math.max(1,days)*86400L;
                java.text.SimpleDateFormat f=new java.text.SimpleDateFormat("EEE d MMM  HH:mm",java.util.Locale.US);
                java.text.SimpleDateFormat f2=new java.text.SimpleDateFormat("HH:mm",java.util.Locale.US);
                for(int i=0;i<arr.length();i++){
                    JSONObject e=arr.optJSONObject(i); if(e==null) continue;
                    long st=e.optLong("start_timestamp",0), en=e.optLong("stop_timestamp",e.optLong("end_timestamp",0));
                    if(st<=0||en<=st||en>now||st<oldest) continue;
                    String start=timeshiftStart(e.optString("start"));
                    if(start==null) continue;
                    String t=decodeB64(e.optString("title")).trim();
                    int mins=(int)Math.max(1,(en-st+59)/60);
                    out.add(new String[]{f.format(new java.util.Date(st*1000))+" – "+f2.format(new java.util.Date(en*1000))
                        +"   "+(t.isEmpty()?"Programme":t),start,String.valueOf(mins),t});
                }
            }catch(Exception ignored){}
            java.util.Collections.reverse(out);
            return out;
        }
        static String decodeB64(String s){
            if(s==null) return "";
            try{ return new String(Base64.decode(s,Base64.DEFAULT),StandardCharsets.UTF_8); }
            catch(Exception e){ return s; }
        }
    }

    /** Play queue handed over in-process: 500 channels / 2000 episodes in
        Intent extras can exceed the Binder limit and crash startActivity. */
    public static class QueueHolder {
        public static volatile long token=0;
        public static volatile java.util.ArrayList<String> urls,titles,ids,keys,kinds,logos;
        public static volatile java.util.ArrayList<Integer> seasons,episodes;
        public static volatile int index=0;
        public static volatile java.util.ArrayList<Integer> archives;
    }
    /** What the mini player continues after Back in the full player. */
    public static class MiniHolder {
        public static volatile android.content.Intent intent;
        public static volatile String url,title,ua,key,logo;
        public static volatile boolean live;
        public static volatile long pos;
        public static void clear(){ intent=null; url=null; }
    }
    /** Channels for the multi-view screen. */
    public static class MultiHolder {
        public static volatile java.util.ArrayList<String> urls,titles,choiceUrls,choiceTitles;
        public static volatile String ua;
    }

    // ---- M3U ----
    private static final Pattern ATTR=Pattern.compile(
        "([\\w-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s,]+))");
    public static List<Item> parseM3u(String text){
        try{ return parseM3u(new BufferedReader(new StringReader(text))); }
        catch(Exception e){ return new ArrayList<>(); }
    }
    /** M3U download + parse ek saath stream mein — poori file memory mein nahi aati. */
    public static List<Item> fetchM3u(String url) throws Exception { return fetchM3u(url,null); }
    public static List<Item> fetchM3u(String url,String ua) throws Exception {
        try(BufferedReader r=httpReader(url,ua)){ return parseM3u(r); }
    }
    public static List<Item> fetchM3u(String url,String ua,Progress pr) throws Exception {
        try(BufferedReader r=httpReader(url,ua,pr)){ return parseM3u(r); }
    }
    public static List<Item> fetchM3uFile(String path) throws Exception {
        try(BufferedReader r=new BufferedReader(new InputStreamReader(
            new java.io.FileInputStream(path),StandardCharsets.UTF_8),64*1024)){ return parseM3u(r); }
    }
    public static List<Item> parseM3u(BufferedReader reader) throws Exception {
        List<Item> out=new ArrayList<>();
        if(reader==null) return out;
        String name="",logo="",group="",epgId="";
        int idx=0;
        String raw;
        while((raw=reader.readLine())!=null){
            String line=raw.trim();
            if(line.startsWith("#EXTINF")){
                Map<String,String> attrs=new LinkedHashMap<>();
                Matcher m=ATTR.matcher(line);
                while(m.find()){
                    String v=m.group(2)!=null?m.group(2):m.group(3)!=null?m.group(3):m.group(4);
                    attrs.put(m.group(1).toLowerCase(java.util.Locale.ROOT),v==null?"":v);
                }
                int comma=-1; boolean inQ=false;
                for(int i=0;i<line.length();i++){
                    char ch=line.charAt(i);
                    if(ch=='"') inQ=!inQ;
                    else if(ch==','&&!inQ) comma=i;
                }
                name=comma>=0?line.substring(comma+1).trim():"Channel";
                logo="";
                for(String k:new String[]{"tvg-logo","logo","tvg_logo","cover",
                        "poster","thumbnail","thumb","icon","group-logo","logo-url",
                        "image","poster-url","tvg-cover","channel-logo","picture"})
                    if(!attrs.getOrDefault(k,"").trim().isEmpty()){ logo=attrs.get(k); break; }
                group=attrs.getOrDefault("group-title","Live"); epgId=attrs.getOrDefault("tvg-id","");
            } else if(!line.isEmpty()&&!line.startsWith("#")){
                String kind="live"; String low=line.toLowerCase(java.util.Locale.ROOT); String g=group.toLowerCase(java.util.Locale.ROOT);
                if(low.contains("/movie/")||g.contains("movie")||g.contains("vod")||low.endsWith(".mp4")||low.endsWith(".mkv")) kind="movie";
                if(low.contains("/series/")||g.contains("series")) kind="series";
                Item it=new Item(String.valueOf(idx++),name.isEmpty()?"Channel "+idx:name,logo,group,group,line,kind);
                it.epgId=epgId; out.add(it);
                name="";logo="";group="";epgId="";
            }
        }
        return out;
    }
    /** Like v1: an M3U link that is really an Xtream get.php link becomes an Xtream playlist
        (expiry, movie info, series, guide). The link stays saved, shown on top and used if the
        Xtream login does not answer. Returns true when the playlist changed. */
    public static boolean adoptXtreamLink(Playlist p){
        if(p==null||!"m3u".equals(p.type)||(p.m3uFile!=null&&!p.m3uFile.isEmpty())) return false;
        Playlist x=playlistFromM3uUrl(p.m3u);
        if(x==null||x.user.isEmpty()) return false;
        p.type="xtream"; p.server=x.server; p.user=x.user; p.pass=x.pass;
        String low=p.m3u.toLowerCase(java.util.Locale.ROOT);
        p.streamType=low.contains("output=m3u8")||low.contains("output=hls")?"m3u8":"ts";
        return true;
    }
    /** Parse get.php M3U URL into Xtream fields; returns null if not matching. */
    public static Playlist playlistFromM3uUrl(String url){
        try{
            if(url==null) return null;
            URL u=new URL(url.trim());
            if(!u.getPath().endsWith("get.php")) return null;
            Map<String,String> q=new LinkedHashMap<>();
            if(u.getQuery()!=null) for(String pair:u.getQuery().split("&")){
                String[] kv=pair.split("=",2);
                if(kv.length==2) q.put(kv[0],java.net.URLDecoder.decode(kv[1],"UTF-8"));
            }
            if(!q.containsKey("username")||!q.containsKey("password")) return null;
            Playlist p=new Playlist(); p.type="xtream";
            p.server=u.getProtocol()+"://"+u.getHost()+(u.getPort()>0?":"+u.getPort():"");
            p.user=q.get("username"); p.pass=q.get("password");
            return p;
        }catch(Exception e){ return null; }
    }
}
