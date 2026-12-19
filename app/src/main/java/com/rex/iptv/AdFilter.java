package com.rex.iptv;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Ad block filter lists (EasyList / uBlock / AdGuard / hosts style), our own small reader:
 *  ||host^ rules block a host (and its sub-hosts), @@ rules allow it again, hosts files too,
 *  and element-hiding rules (##selector) hide ads on the page with CSS. Lists are downloaded,
 *  never shipped in the app; each keeps its own licence. */
final class AdFilter {
    static final String[][] PRESETS={
        {"EasyList","https://easylist.to/easylist/easylist.txt","1"},
        {"EasyPrivacy","https://easylist.to/easylist/easyprivacy.txt","1"},
        {"uBlock filters","https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt","1"},
        {"uBlock quick fixes","https://ublockorigin.github.io/uAssets/filters/quick-fixes.txt","1"},
        {"uBlock unbreak","https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/unbreak.txt","1"},
        {"uBlock resource abuse","https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/resource-abuse.txt","1"},
        {"AdGuard base","https://filters.adtidy.org/extension/ublock/filters/2_without_easylist.txt","1"},
        {"AdGuard mobile","https://filters.adtidy.org/extension/ublock/filters/11.txt","1"},
        {"Peter Lowe's list","https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=1&mimetype=plaintext","1"},
        {"Anti-adblock (ABP)","https://easylist-downloads.adblockplus.org/antiadblockfilters.txt","1"},
        {"IDM filters","https://www.apps2sd.info/idm/filters.txt","0"},
        {"Anti-adblock killer","https://raw.githubusercontent.com/reek/anti-adblock-killer/master/anti-adblock-killer-filters.txt","0"},
        {"AdGuard annoyances","https://filters.adtidy.org/extension/ublock/filters/14.txt","0"},
        {"Fanboy annoyance","https://secure.fanboy.co.nz/fanboy-annoyance.txt","0"},
        {"uBlock annoyances","https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/annoyances-others.txt","0"},
        {"Fanboy Indian","https://secure.fanboy.co.nz/fanboy-indian.txt","0"},
        {"AdGuard Japanese","https://filters.adtidy.org/windows/filters/13.txt?id=13","0"},
        {"ABPindo","https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt","0"},
        {"AdGuard Russian","https://filters.adtidy.org/windows/filters/1.txt?id=1","0"},
        {"AdGuard Spanish/Portuguese","https://filters.adtidy.org/extension/ublock/filters/9.txt","0"},
        {"EasyList Germany","https://easylist-downloads.adblockplus.org/easylistgermany.txt","0"},
        {"OISD","https://abp.oisd.nl","0"},
        {"Bogachenko anti-adblock","https://raw.githubusercontent.com/bogachenko/fuckfuckadblock/master/fuckfuckadblock.txt","0"},
        {"AdGuard tracking","https://filters.adtidy.org/extension/ublock/filters/3.txt","0"},
        {"AdGuard URL tracking","https://filters.adtidy.org/extension/ublock/filters/17.txt","0"},
        {"Legitimate URL shortener","https://raw.githubusercontent.com/DandelionSprout/adfilt/master/LegitimateURLShortener.txt","0"},
        {"HaGeZi Pro","https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/pro.txt","0"},
        {"AdGuard popups","https://filters.adtidy.org/extension/ublock/filters/19.txt","0"},
    };
    static class List1 { String name="", url=""; boolean on; long at; int rules; String err=""; }

    static final Set<String> block=Collections.newSetFromMap(new ConcurrentHashMap<>());
    static final Set<String> allow=Collections.newSetFromMap(new ConcurrentHashMap<>());
    static final List<String> paths=Collections.synchronizedList(new ArrayList<>()); // "/ads/…" style parts of addresses
    static volatile String genericCss="";
    static final Map<String,StringBuilder> siteCss=new ConcurrentHashMap<>();
    static volatile boolean loaded=false, busy=false;

    static List<List1> lists(Core.Store st){
        List<List1> o=new ArrayList<>();
        try{ String v=st.pref("adlists",null);
            if(v==null){ for(String[] p:PRESETS){ List1 l=new List1(); l.name=p[0]; l.url=p[1]; l.on="1".equals(p[2]); o.add(l); } save(st,o); return o; }
            JSONArray a=new JSONArray(v);
            for(int i=0;i<a.length();i++){ JSONObject j=a.getJSONObject(i); List1 l=new List1(); l.name=j.optString("n"); l.url=j.optString("u"); l.on=j.optBoolean("on");
                l.at=j.optLong("at"); l.rules=j.optInt("r"); l.err=j.optString("e"); o.add(l); }
        }catch(Throwable ignored){}
        return o;
    }
    static void save(Core.Store st,List<List1> l){
        try{ JSONArray a=new JSONArray(); for(List1 x:l) a.put(new JSONObject().put("n",x.name).put("u",x.url).put("on",x.on).put("at",x.at).put("r",x.rules).put("e",x.err));
            st.setPref("adlists",a.toString()); }catch(Throwable ignored){}
    }
    static File dir(Context c){ File d=new File(c.getFilesDir(),"adlists"); d.mkdirs(); return d; }
    static File file(Context c,String url){ return new File(dir(c),Integer.toHexString(url.hashCode())+".txt"); }

    /** Download lists that are on and older than a week (or all when forced), then read every list that is on. */
    static String update(Context c,Core.Store st,boolean force){
        if(busy) return "Already updating"; busy=true;
        try{
            List<List1> ls=lists(st); int ok=0,fail=0;
            for(List1 l:ls){ if(!l.on) continue;
                File f=file(c,l.url);
                if(!force&&f.exists()&&System.currentTimeMillis()-f.lastModified()<7L*86400_000L) continue;
                try{
                    java.net.HttpURLConnection con=Core.openFollowingRedirects(l.url,"Mozilla/5.0 (Linux; Android 14) ReX",x->x.setReadTimeout(60000));
                    File tmp=new File(f.getPath()+".part");
                    try(java.io.InputStream in=Core.bodyStream(con); java.io.FileOutputStream o=new java.io.FileOutputStream(tmp)){ byte[] b=new byte[1<<16]; int n; while((n=in.read(b))>0) o.write(b,0,n); }
                    if(tmp.length()>0&&tmp.renameTo(f)){ l.at=System.currentTimeMillis(); l.err=""; ok++; } else { tmp.delete(); }
                }catch(Throwable t){ l.err=t.getMessage()==null?t.getClass().getSimpleName():t.getMessage(); fail++; }
            }
            save(st,ls);
            load(c,st);
            return "Ad block: "+block.size()+" blocked hosts"+(fail>0?" · "+fail+" list(s) failed":"");
        }finally{ busy=false; }
    }
    /** Read the downloaded lists that are on. */
    static void load(Context c,Core.Store st){
        Set<String> b=new java.util.HashSet<>(), al=new java.util.HashSet<>(); List<String> p=new ArrayList<>();
        StringBuilder gen=new StringBuilder(); Map<String,StringBuilder> site=new HashMap<>(); int genN=0;
        List<List1> ls=lists(st);
        for(List1 l:ls){ if(!l.on) continue; File f=file(c,l.url); if(!f.exists()) continue; int n=0;
            try(BufferedReader r=new BufferedReader(new FileReader(f),1<<16)){
                String ln;
                while((ln=r.readLine())!=null){
                    ln=ln.trim(); if(ln.isEmpty()||ln.startsWith("!")||ln.startsWith("[")) continue;
                    if(ln.startsWith("#")&&!ln.startsWith("##")) continue;
                    if(ln.startsWith("0.0.0.0 ")||ln.startsWith("127.0.0.1 ")){ // hosts file
                        String h=ln.substring(ln.indexOf(' ')+1).trim(); int sp=h.indexOf(' '); if(sp>0) h=h.substring(0,sp); int hs=h.indexOf('#'); if(hs>0) h=h.substring(0,hs).trim();
                        if(!h.isEmpty()&&!h.equals("0.0.0.0")&&!h.equals("localhost")){ b.add(h.toLowerCase(Locale.US)); n++; } continue; }
                    int cs=ln.indexOf("##");
                    if(cs>=0&&!ln.contains("#@#")&&!ln.contains("#?#")&&!ln.contains(":style(")&&!ln.contains("+js(")&&!ln.contains(":has-text(")&&!ln.contains(":upward(")&&!ln.contains(":remove(")&&!ln.contains(":matches-")){
                        String sel=ln.substring(cs+2).trim(); if(sel.isEmpty()||sel.contains("{")) continue;
                        // one rule per selector: a single selector the page can't read must not cancel the others
                        if(cs==0){ if(genN<4000){ gen.append(sel).append("{display:none!important}\n"); genN++; } }
                        else for(String d:ln.substring(0,cs).split(",")){ d=d.trim().toLowerCase(Locale.US); if(d.isEmpty()||d.startsWith("~")) continue;
                            StringBuilder sb=site.get(d); if(sb==null){ sb=new StringBuilder(); site.put(d,sb); } sb.append(sel).append("{display:none!important}\n"); }
                        n++; continue; }
                    if(ln.contains("#")) continue; // other cosmetic / scriptlet rules we don't run
                    boolean ex=ln.startsWith("@@"); String rule=ex?ln.substring(2):ln;
                    int dollar=rule.indexOf('$'); String opts=dollar>=0?rule.substring(dollar+1):""; if(dollar>=0) rule=rule.substring(0,dollar);
                    if(opts.contains("domain=")&&!ex) continue; // only on some sites: skip (keeps pages working)
                    if(rule.startsWith("||")){
                        String h=rule.substring(2); int end=0; while(end<h.length()&&"^/*|:".indexOf(h.charAt(end))<0) end++;
                        String host=h.substring(0,end).toLowerCase(Locale.US); String rest=h.substring(end);
                        if(host.isEmpty()||!host.contains(".")) continue;
                        if(rest.isEmpty()||rest.equals("^")||rest.equals("^|")||rest.equals("/")){ (ex?al:b).add(host); n++; }
                        continue; }
                    if(!ex&&rule.length()>=8&&rule.startsWith("/")&&!rule.endsWith("/")&&!rule.contains("*")&&!rule.contains("^")&&p.size()<1500){ p.add(rule.toLowerCase(Locale.US)); n++; }
                }
            }catch(Throwable ignored){}
            l.rules=n;
        }
        save(st,ls);
        block.clear(); block.addAll(b); allow.clear(); allow.addAll(al);
        synchronized(paths){ paths.clear(); paths.addAll(p); }
        genericCss=gen.toString(); siteCss.clear(); siteCss.putAll(site);
        loaded=true;
    }
    static boolean blocked(String host,String url){
        if(host==null) return false;
        String h=host.toLowerCase(Locale.US);
        if(hit(allow,h)) return false;
        if(hit(block,h)) return true;
        if(url!=null){ String u=url.toLowerCase(Locale.US); synchronized(paths){ for(String p:paths) if(u.contains(p)) return true; } }
        return false;
    }
    static boolean hit(Set<String> s,String h){
        while(true){ if(s.contains(h)) return true; int i=h.indexOf('.'); if(i<0||h.indexOf('.',i+1)<0) return false; h=h.substring(i+1); }
    }
    /** CSS that hides ad boxes on this site (generic + its own rules). */
    static String css(String host){
        StringBuilder all=new StringBuilder();
        if(host!=null){ String h=host.toLowerCase(Locale.US);
            while(true){ StringBuilder s=siteCss.get(h); if(s!=null) all.append(s); int i=h.indexOf('.'); if(i<0) break; h=h.substring(i+1); } }
        all.append(genericCss);
        return all.toString();
    }
}
