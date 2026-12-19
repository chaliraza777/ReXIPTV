package com.rex.iptv;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Works out a file's real name and ending, the way IDM / 1DM do:
    the server's name, then the link, then the type, then the file's first bytes. */
final class FileNames {
    private FileNames(){}
    static final String KNOWN="apk|xapk|apks|apkm|obb|zip|rar|7z|tar|gz|tgz|bz2|xz|zst|iso|img|exe|msi|dmg|deb|bin|"
        +"mp4|mkv|ts|webm|avi|mov|m4v|3gp|flv|wmv|mpg|mpeg|m2ts|mp3|m4a|aac|wav|ogg|oga|flac|opus|wma|amr|"
        +"pdf|doc|docx|xls|xlsx|ppt|pptx|txt|epub|odt|rtf|csv|json|xml|srt|vtt|ass|torrent|"
        +"jpg|jpeg|png|gif|webp|bmp|heic|avif|svg|ttf|otf|m3u|m3u8";
    static final String JUNK="php|aspx|asp|jsp|cgi|html|htm|do|action|bin|dl|download|file";

    static String ext(String n){ if(n==null) return ""; int d=n.lastIndexOf('.'); return d<0||d==n.length()-1?"":n.substring(d+1).toLowerCase(Locale.US); }
    static boolean good(String n){ String x=ext(n); return !x.isEmpty()&&x.matches(KNOWN)&&!x.equals("bin"); }

    /** filename*=UTF-8''… , filename="…" , filename=… */
    static String fromDisposition(String cd){
        if(cd==null) return null;
        Matcher m=Pattern.compile("(?i)filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)").matcher(cd);
        if(m.find()) return dec(m.group(2).trim().replace("\"",""));
        m=Pattern.compile("(?i)filename\\s*=\\s*\"([^\"]+)\"").matcher(cd);
        if(m.find()) return dec(m.group(1).trim());
        m=Pattern.compile("(?i)filename\\s*=\\s*([^;]+)").matcher(cd);
        if(m.find()) return dec(m.group(1).trim());
        return null;
    }
    /** the link's last part, or a name kept in its query (filename=, file=, name=, response-content-disposition=) */
    static String fromUrl(String u){
        if(u==null) return null;
        try{
            android.net.Uri uri=android.net.Uri.parse(u);
            for(String k:new String[]{"response-content-disposition","filename","fileName","file","name","fn","title"}){
                String v=uri.getQueryParameter(k); if(v==null) continue;
                String f=k.startsWith("response")?fromDisposition(v):v;
                if(f!=null&&good(f)) return safe(f);
            }
            String seg=uri.getLastPathSegment();
            if(seg!=null&&good(seg)) return safe(seg);
            for(String s:uri.getPathSegments()) if(good(s)) return safe(s);
        }catch(Exception ignored){}
        return null;
    }
    static String fromMime(String mime){
        if(mime==null) return null;
        String m=mime.split(";")[0].trim().toLowerCase(Locale.US);
        switch(m){
            case "application/vnd.android.package-archive": return "apk";
            case "application/xapk-package-archive": case "application/vnd.xapk": return "xapk";
            case "application/vnd.apkm": return "apkm";
            case "application/x-zip-compressed": case "application/zip": return "zip";
            case "application/x-rar-compressed": case "application/vnd.rar": return "rar";
            case "application/x-7z-compressed": return "7z";
            case "video/mp2t": return "ts";
            case "video/x-matroska": return "mkv";
            case "application/x-mpegurl": case "application/vnd.apple.mpegurl": return "m3u8";
            case "application/octet-stream": case "binary/octet-stream": case "application/force-download": case "application/download": case "": return null;
        }
        String x=android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(m);
        return x==null||x.equals("bin")?null:x;
    }
    /** what the first bytes say the file is */
    static String sniff(byte[] b,int n){
        if(n<4) return null;
        String head=new String(b,0,Math.min(n,8),java.nio.charset.StandardCharsets.ISO_8859_1);
        if(b[0]=='P'&&b[1]=='K'&&b[2]==3&&b[3]==4){
            String all=new String(b,0,n,java.nio.charset.StandardCharsets.ISO_8859_1);
            boolean innerApk=Pattern.compile("[\\w./-]+\\.apk").matcher(all).find();
            if(all.contains("manifest.json")&&innerApk) return "xapk";
            if(all.contains("info.json")&&innerApk) return "apkm";
            if(innerApk&&(all.contains("toc.pb")||all.contains("base.apk")||all.contains("split_"))) return "apks";
            if(all.contains("AndroidManifest.xml")||all.contains("classes.dex")||all.contains("resources.arsc")) return "apk";
            if(innerApk) return "apks";
            if(all.contains("[Content_Types].xml")) return all.contains("word/")?"docx":all.contains("xl/")?"xlsx":all.contains("ppt/")?"pptx":"zip";
            if(all.contains("mimetypeapplication/epub")) return "epub";
            return "zip";
        }
        if(head.startsWith("%PDF")) return "pdf";
        if(head.startsWith("Rar!")) return "rar";
        if((b[0]&0xff)==0x37&&(b[1]&0xff)==0x7A&&(b[2]&0xff)==0xBC) return "7z";
        if((b[0]&0xff)==0x1F&&(b[1]&0xff)==0x8B) return "gz";
        if((b[0]&0xff)==0x89&&head.startsWith("PNG",1)) return "png";
        if((b[0]&0xff)==0xFF&&(b[1]&0xff)==0xD8) return "jpg";
        if(head.startsWith("GIF8")) return "gif";
        if(head.startsWith("RIFF")&&n>11&&new String(b,8,4,java.nio.charset.StandardCharsets.ISO_8859_1).equals("WEBP")) return "webp";
        if(head.startsWith("RIFF")) return "wav";
        if(n>11&&new String(b,4,4,java.nio.charset.StandardCharsets.ISO_8859_1).equals("ftyp")){
            String br=new String(b,8,4,java.nio.charset.StandardCharsets.ISO_8859_1);
            return br.startsWith("M4A")?"m4a":br.startsWith("3gp")?"3gp":br.startsWith("qt")?"mov":"mp4";
        }
        if((b[0]&0xff)==0x1A&&(b[1]&0xff)==0x45&&(b[2]&0xff)==0xDF&&(b[3]&0xff)==0xA3) return new String(b,0,n,java.nio.charset.StandardCharsets.ISO_8859_1).contains("webm")?"webm":"mkv";
        if(head.startsWith("ID3")||((b[0]&0xff)==0xFF&&((b[1]&0xff)&0xE0)==0xE0)) return "mp3";
        if(head.startsWith("OggS")) return "ogg";
        if(head.startsWith("fLaC")) return "flac";
        if((b[0]&0xff)==0x47&&n>188&&(b[188]&0xff)==0x47) return "ts";
        if(head.startsWith("#EXTM3U")) return "m3u8";
        if(head.startsWith("MZ")) return "exe";
        return null;
    }
    static String dec(String s){ try{ return URLDecoder.decode(s.replace("+","%2B"),"UTF-8"); }catch(Exception e){ return s; } }
    static String safe(String s){
        s=dec(s).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_").trim();
        if(s.length()>120){ String x=ext(s); s=s.substring(0,110-x.length())+"."+x; }
        return s;
    }

    /** The full answer, on a background thread. Returns {name, mime, length, finalUrl}. */
    static String[] resolve(String url,String cd,String mime,long len,String ua,String ref,String pageTitle){
        String name=fromDisposition(cd);
        if(name!=null&&good(name)) return new String[]{safe(name),mime,String.valueOf(len),url};
        String fin=url;
        byte[] buf=new byte[16384]; int n=0;
        // only a HEAD: many download links (Uptodown and others) work one time, so the file itself is never opened here;
        // the real type is read from the file's first bytes when the download is done (Downloads.fixName)
        try{
            HttpURLConnection c=Core.openFollowingRedirects(url,ua,x->{
                try{ x.setRequestMethod("HEAD"); }catch(java.net.ProtocolException ignored){}
                if(ref!=null&&!ref.isEmpty()) x.setRequestProperty("Referer",ref);
                x.setConnectTimeout(12000); x.setReadTimeout(12000); });
            fin=c.getURL().toString();
            String d=c.getHeaderField("Content-Disposition"); if(d!=null) cd=d;
            String t=c.getContentType(); if(t!=null&&!t.startsWith("application/octet")) mime=t.split(";")[0].trim();
            String cr=c.getHeaderField("Content-Range");
            if(cr!=null&&cr.contains("/")){ try{ len=Long.parseLong(cr.substring(cr.lastIndexOf('/')+1).trim()); }catch(Exception ignored){} }
            else if(c.getResponseCode()==200&&c.getContentLengthLong()>0) len=c.getContentLengthLong();
            c.disconnect();
        }catch(Throwable ignored){}
        String byDisp=fromDisposition(cd), byUrl=fromUrl(fin), byUrl0=fromUrl(url);
        String sn=sniff(buf,n);
        String mx=fromMime(mime);
        // the base name: server name, link name, else the page title, else "download"
        String base=byDisp!=null?byDisp:byUrl!=null?byUrl:byUrl0;
        if(base==null){
            try{ String seg=android.net.Uri.parse(fin).getLastPathSegment(); if(seg!=null&&seg.length()>2&&!ext(seg).matches(JUNK)) base=seg; }catch(Exception ignored){}
        }
        if(base==null&&pageTitle!=null&&!pageTitle.trim().isEmpty()) base=pageTitle.trim();
        if(base==null) base="download";
        String bx=ext(base);
        boolean baseOk=good(base);
        String want=sn!=null?sn:mx;
        // the bytes win over a wrong ending (an apk served as .bin / .zip / .php)
        if(want!=null&&(!baseOk||(sn!=null&&!bx.equals(sn)&&!(bx.matches("apk|xapk|apks|apkm")&&sn.matches("zip|apk|apks|xapk|apkm"))))){
            if(!bx.isEmpty()&&(bx.matches(JUNK)||bx.matches(KNOWN))) base=base.substring(0,base.length()-bx.length()-1);
            base=base+"."+want;
        } else if(!baseOk&&want==null&&!base.contains(".")) base=base+".bin";
        String m=Downloads.mimeOf(base);
        return new String[]{safe(base),m,String.valueOf(len),fin};
    }
}
