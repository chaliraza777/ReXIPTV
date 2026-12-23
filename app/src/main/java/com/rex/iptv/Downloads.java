package com.rex.iptv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Download manager: movies/episodes from the user's own playlist, saved
 *  in the public Download/ReXIPTV folder (MediaStore on Android 10+,
 *  auto-created; older app-storage downloads migrate there). Pause /
 *  resume (HTTP Range), cancel, delete, play offline. Speed: parallel
 *  range parts for large files, parallel HLS segment batches, 1 MB
 *  buffers, identity encoding (no gzip CPU on video). Runs in a foreground
 *  service with a progress notification. Entries (with stream links) are
 *  stored encrypted via Core.Store, never in plain prefs. */
public class Downloads {
    public static final String QUEUED="queued", DOWNLOADING="downloading",
        PAUSED="paused", CANCELLED="cancelled", FAILED="failed", DONE="done",
        WAITING="waiting", // Wi-Fi only and the phone is on mobile data
        MISSING="missing"; // downloaded, then deleted outside the app (gallery, file manager)

    public static class Entry {
        public String id="", title="", kind="movie", url="", userAgent="",
            playlistId="", playlistName="", fileName="", path="", key="",
            logo="", status=QUEUED, error="", uri="", partProgress="", referer="",
            page=""; // website videos: the page the video is on
        /** Bytes saved from the start with no gap (video downloading in order), -1 = not known. */
        public volatile long contig=-1;
        public long total=0, createdAt=0; public volatile long downloaded=0;
        /** Videos in parts: the size worked out from the parts saved so far (0 = not known yet). */
        public volatile long estTotal=0;
        public int segmentsDone=0, segmentsTotal=0; // HLS only
        public transient volatile double speedBps=0;
        public transient volatile long etaSec=-1; // seconds left, -1 = not known
        /** After the download: "Joining the parts", "Making MP4"… with its percent (-1 = not known). */
        public transient volatile String stage=""; public transient volatile int stagePct=-1;
        transient volatile boolean running=false, again=false, wipe=false, finished=false, noRetry=false;
        /** Bytes saved so far and bytes received, read twice a second for the screen. */
        transient volatile java.util.function.LongSupplier live, raw;
        transient final MultiPart.Meter meter=new MultiPart.Meter();
        public transient int autoTries=0; // auto-resume after a network drop
        transient long best=0; transient int missing=0; transient boolean lenient=false; transient String oldUrl=null; // most bytes so far; parts the site does not have
        public transient boolean allowData=false; // user said "use mobile data" for this one
        public transient volatile boolean pauseFlag=false, cancelFlag=false;
        public transient volatile HttpURLConnection conn;
        public transient final java.util.Set<HttpURLConnection> conns=
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
        public transient final java.util.concurrent.atomic.AtomicLong batchBytes=
            new java.util.concurrent.atomic.AtomicLong(0);
        /** From the Websites part (not from a playlist). */
        public boolean web(){ return key!=null&&key.startsWith("web:"); }
        public boolean active(){ return QUEUED.equals(status)||DOWNLOADING.equals(status); }
        public int percent(){
            if(DONE.equals(status)) return 100;
            if(segmentsTotal>0) return (int)Math.min(100,segmentsDone*100L/segmentsTotal);
            if(total>0) return (int)Math.min(100,downloaded*100/total);
            return 0;
        }
        JSONObject toJson() throws Exception {
            JSONObject o=new JSONObject();
            o.put("id",id);o.put("title",title);o.put("kind",kind);o.put("url",url);
            o.put("ua",userAgent);o.put("ref",referer);o.put("pid",playlistId);o.put("pname",playlistName);
            o.put("file",fileName);o.put("path",path);o.put("key",key);o.put("logo",logo);
            o.put("status",status);o.put("error",error);o.put("total",total);
            o.put("downloaded",downloaded);o.put("created",createdAt);
            o.put("segDone",segmentsDone);o.put("segTotal",segmentsTotal);
            o.put("uri",uri);o.put("parts",partProgress);if(!page.isEmpty()) o.put("page",page);if(estTotal>0) o.put("est",estTotal);
            return o;
        }
        static Entry fromJson(JSONObject o){
            Entry e=new Entry();
            if(o==null) return e;
            e.id=o.optString("id");e.title=o.optString("title");e.kind=o.optString("kind","movie");
            e.url=o.optString("url");e.userAgent=o.optString("ua");e.referer=o.optString("ref");
            e.playlistId=o.optString("pid");e.playlistName=o.optString("pname");
            e.fileName=o.optString("file");e.path=o.optString("path");e.key=o.optString("key");
            e.logo=o.optString("logo");e.status=o.optString("status",PAUSED);
            e.error=o.optString("error");e.total=o.optLong("total");e.downloaded=o.optLong("downloaded");
            e.createdAt=o.optLong("created");e.segmentsDone=o.optInt("segDone");
            e.segmentsTotal=o.optInt("segTotal");
            e.uri=o.optString("uri");e.partProgress=o.optString("parts");e.page=o.optString("page");e.estTotal=o.optLong("est");
            // A download that was running when the app died resumes as paused.
            if(e.active()) e.status=PAUSED;
            return e;
        }
    }

    public interface Listener { void onDownloadsChanged(); }

    private static Downloads instance;
    public static synchronized Downloads get(Context c){
        if(instance==null) instance=new Downloads(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final Core.Store store;
    private final List<Entry> entries=new ArrayList<>();
    private final List<Listener> listeners=new CopyOnWriteArrayList<>();
    /** Downloads at once: Settings → "Downloads at the same time". Converting has its own line, so it never holds one up. */
    private final java.util.concurrent.ThreadPoolExecutor pool;
    private final ExecutorService convert=Executors.newSingleThreadExecutor();
    final MultiPart.Bucket limit=new MultiPart.Bucket();
    private long lastPersist=0, lastNotify=0;

    private Downloads(Context c){
        ctx=c; store=new Core.Store(c);
        if(System.getProperty("http.maxConnections")==null) System.setProperty("http.maxConnections","16"); // connections kept open for the next piece
        int n=slots(); pool=new java.util.concurrent.ThreadPoolExecutor(n,n,30,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.LinkedBlockingQueue<>());
        settingsChanged();
        main.postDelayed(()->{ // downloads that were waiting for Wi-Fi
            for(Entry x:list()) if(WAITING.equals(x.status)){ watchNetwork(); startWaiting(); break; }
        },4000);
        try{
            JSONArray a=new JSONArray(store.getSecret("downloads","[]"));
            for(int i=0;i<a.length();i++){
                Entry e=Entry.fromJson(a.optJSONObject(i));
                String was=a.optJSONObject(i).optString("status");
                if(e.id.isEmpty()||(e.url.isEmpty()&&!e.key.startsWith("local:"))) continue;
                long len=fileLength(e);
                if((DONE.equals(e.status)||FAILED.equals(e.status)&&e.downloaded>0&&e.downloaded>=e.total&&e.total>0)&&len<0) e.status=MISSING;
                if(DONE.equals(e.status)&&e.error.startsWith("Making")) e.error=""; // the app was closed while converting: the file stays as it was
                if(!DONE.equals(e.status)&&e.partProgress.isEmpty()&&e.segmentsTotal<=0)
                    e.downloaded=Math.max(0,len);
                entries.add(e);
                // the phone closed the app in the middle of it: it goes on by itself
                if((DOWNLOADING.equals(was)||QUEUED.equals(was))&&PAUSED.equals(e.status)){ final String id=e.id;
                    main.postDelayed(()->{ Entry x=byId(id); if(x!=null&&PAUSED.equals(x.status)&&!x.running) autoResume(id); },2500); }
            }
        }catch(Throwable ignored){}
        // Migrate older app-storage downloads into Download/ReXIPTV.
        new Thread(()->{
            for(Entry e:list()){
                try{
                    if(!isPublicLocation(e)&&new File(e.path).exists()){
                        synchronized(e){ ensurePublicLocation(e); }
                        persist(true); changed();
                    }
                }catch(Throwable ignored){}
            }
        },"rex-dl-migrate").start();
    }

    public static final String PUBLIC_FOLDER="ReXIPTV";
    /** Kind of file by its name, like 1DM / IDM: Videos, Music, Apps, Documents, Compressed, Images, Other. */
    public static String category(String name){
        String n=name==null?"":name.toLowerCase(java.util.Locale.ROOT);
        String x=n.contains(".")?n.substring(n.lastIndexOf('.')+1):"";
        if(x.matches("mp4|mkv|ts|webm|avi|mov|m4v|3gp|3g2|flv|f4v|wmv|asf|mpg|mpeg|m2ts|mts|vob|ogv|rm|rmvb|divx|hevc|m3u8|mpd")) return "Videos";
        if(x.matches("mp3|m4a|aac|wav|ogg|oga|flac|opus|wma|amr")) return "Music";
        if(x.matches("apk|xapk|apks|apkm|obb|exe|msi|dmg|deb")) return "Apps";
        if(x.matches("pdf|doc|docx|xls|xlsx|ppt|pptx|txt|epub|odt|rtf|csv|json|xml|srt|vtt|ass|torrent")) return "Documents";
        if(x.matches("zip|rar|7z|tar|gz|tgz|bz2|xz|zst|iso")) return "Compressed";
        if(x.matches("jpg|jpeg|png|gif|webp|bmp|heic|avif|svg")) return "Images";
        return "Other";
    }
    /** Public Download/ReXIPTV. Android 10+ via MediaStore (no permission);
        Android 9 and below via the public Downloads directory. */
    public File downloadDir(){
        if(Build.VERSION.SDK_INT>=29){
            // MediaStore owns the folder; this File is only a display path.
            return new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS),PUBLIC_FOLDER);
        }
        try{
            File dir=new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS),PUBLIC_FOLDER);
            if(!dir.exists()) dir.mkdirs();
            if(dir.exists()) return dir;
        }catch(Throwable ignored){}
        return legacyDir();
    }
    File legacyDir(){
        File base=ctx.getExternalFilesDir(null);
        if(base==null) base=ctx.getFilesDir();
        File dir=new File(base,"ReX IPTV");
        try{ if(!dir.exists()) dir.mkdirs(); }catch(Throwable ignored){}
        return dir;
    }
    public String downloadDirPath(){
        return Build.VERSION.SDK_INT>=29
            ? "Download/"+PUBLIC_FOLDER : downloadDir().getAbsolutePath();
    }
    boolean isPublicLocation(Entry e){
        if(e.uri!=null&&e.uri.startsWith("content://")) return true;
        return e.path!=null&&e.path.replace('\\','/')
            .contains("/Download/"+PUBLIC_FOLDER+"/");
    }
    /** Create (or migrate into) the public Download/ReXIPTV location. */
    void ensurePublicLocation(Entry e) throws Exception {
        if(isPublicLocation(e)){
            if(e.uri!=null&&e.uri.startsWith("content://")&&fileLength(e)>=0) return;
            if((e.uri==null||e.uri.isEmpty())&&new File(e.path).exists()) return;
            e.uri=""; // stale MediaStore row: recreate below
        }
        File legacy=new File(e.path==null?"":e.path);
        boolean hasLegacy=legacy.exists()&&legacy.length()>0;
        if(e.fileName==null||e.fileName.isEmpty())
            e.fileName=uniqueFileName(e.title,extensionOf(e.url));
        if(Build.VERSION.SDK_INT>=29){
            ContentValues v=new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME,e.fileName);
            v.put(MediaStore.Downloads.MIME_TYPE,mimeOf(e.fileName));
            v.put(MediaStore.Downloads.RELATIVE_PATH,   // Download/ReXIPTV/Videos, /Apps, /Music…
                Environment.DIRECTORY_DOWNLOADS+"/"+PUBLIC_FOLDER);
            v.put(MediaStore.Downloads.IS_PENDING,1);
            Uri uri=null;
            try{ uri=ctx.getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,v); }
            catch(Throwable ignored){ uri=null; }
            if(uri==null){
                // MediaStore mana kar de to download rukna nahi chahiye:
                // app folder mein save karo, manager mein path dikh jayega.
                File dest=new File(legacyDir(),e.fileName);
                if(hasLegacy&&!dest.getAbsolutePath().equals(legacy.getAbsolutePath())){
                    try(InputStream in=new FileInputStream(legacy);
                        FileOutputStream out=new FileOutputStream(dest)){
                        byte[] buf=new byte[1024*1024]; int n;
                        while((n=in.read(buf))!=-1) out.write(buf,0,n);
                    }
                    try{ legacy.delete(); }catch(Throwable ignored){}
                }
                e.uri=""; e.path=dest.getAbsolutePath();
                return;
            }
            e.uri=uri.toString();
            e.path="Download/"+PUBLIC_FOLDER+"/"+e.fileName;
            if(hasLegacy){
                try(Output out=openOutput(e);
                    InputStream in=new FileInputStream(legacy)){
                    copyStream(in,out.channel,0);
                }
                if(fileLength(e)!=legacy.length())
                    throw new Exception("Migration copy was incomplete");
                try{ legacy.delete(); }catch(Throwable ignored){}
            }
            if(hasLegacy) publish(e);
        } else {
            File dest=new File(needsStoragePermission(ctx)?legacyDir():downloadDir(),
                e.fileName);
            if(hasLegacy&&!dest.getAbsolutePath().equals(legacy.getAbsolutePath())){
                try(InputStream in=new FileInputStream(legacy);
                    FileOutputStream out=new FileOutputStream(dest)){
                    byte[] buf=new byte[1024*1024]; int n;
                    while((n=in.read(buf))!=-1) out.write(buf,0,n);
                }
                if(dest.length()!=legacy.length())
                    throw new Exception("Migration copy was incomplete");
                try{ legacy.delete(); }catch(Throwable ignored){}
            }
            e.uri=""; e.path=dest.getAbsolutePath();
        }
    }
    /** Done: if the name has no real ending (.bin, none, .php…), the file's first bytes tell what it is
        (APK, XAPK, APKS, ZIP, PDF, MP4…), and it is renamed and moved to its folder, like IDM. */
    /** The server says what the file is: its own name (Content-Disposition), the link it ended on, or its type. */
    /** Google Drive answers big files with a warning page; its form names the real file link. */
    boolean driveWarning(Entry e,HttpURLConnection c){
        try{
            String host=c.getURL().getHost(); String ct=c.getContentType();
            if(host==null||!host.contains("google")||ct==null||!ct.startsWith("text/html")) return false;
            String html; try(InputStream in=Core.bodyStream(c)){ java.io.ByteArrayOutputStream bo=new java.io.ByteArrayOutputStream(); byte[] b=new byte[8192]; int n; while((n=in.read(b))>0&&bo.size()<400_000) bo.write(b,0,n); html=bo.toString("UTF-8"); }
            java.util.regex.Matcher f=java.util.regex.Pattern.compile("<form[^>]*id=\"download-form\"[^>]*action=\"([^\"]+)\"",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(html);
            if(!f.find()) return false;
            StringBuilder u=new StringBuilder(f.group(1).replace("&amp;","&")); u.append(u.indexOf("?")<0?"?":"&");
            java.util.regex.Matcher in=java.util.regex.Pattern.compile("<input[^>]*type=\"hidden\"[^>]*name=\"([^\"]+)\"[^>]*value=\"([^\"]*)\"").matcher(html);
            boolean first=true; while(in.find()){ if(!first) u.append('&'); first=false; u.append(java.net.URLEncoder.encode(in.group(1),"UTF-8")).append('=').append(java.net.URLEncoder.encode(in.group(2).replace("&amp;","&"),"UTF-8")); }
            e.url=u.toString(); return true;
        }catch(Throwable t){ return false; }
    }
    void nameFromServer(Entry e,HttpURLConnection c){
        try{
            String cur=e.fileName==null?"":e.fileName, cx=FileNames.ext(cur);
            String got=FileNames.fromDisposition(c.getHeaderField("Content-Disposition"));
            if(got!=null&&FileNames.good(got)){ renameEntry(e,FileNames.safe(got)); return; }
            if(FileNames.good(cur)&&!cx.matches("bin|zip")) return;
            String fu=FileNames.fromUrl(c.getURL().toString());
            if(fu!=null){ renameEntry(e,fu); return; }
            String x=FileNames.fromMime(c.getContentType());
            if(x!=null&&!x.equals(cx)){ String base=cx.isEmpty()?cur:cur.substring(0,cur.length()-cx.length()-1); renameEntry(e,(base.isEmpty()?"download":base)+"."+x); }
        }catch(Throwable ignored){}
    }
    void renameEntry(Entry e,String nn){
        if(nn==null||nn.isEmpty()||nn.equals(e.fileName)) return;
        String cur=e.fileName;
        if(e.uri!=null&&e.uri.startsWith("content://")&&Build.VERSION.SDK_INT>=29){
            ContentValues v=new ContentValues(); v.put(MediaStore.Downloads.DISPLAY_NAME,nn); v.put(MediaStore.Downloads.MIME_TYPE,mimeOf(nn));
            ctx.getContentResolver().update(Uri.parse(e.uri),v,null,null);
            // the store may add (1) for a taken name: read back what it kept
            try(android.database.Cursor q=ctx.getContentResolver().query(Uri.parse(e.uri),new String[]{MediaStore.Downloads.DISPLAY_NAME},null,null,null)){ if(q!=null&&q.moveToFirst()) nn=q.getString(0); }catch(Throwable ignored){}
            e.path="Download/"+PUBLIC_FOLDER+"/"+nn;
        } else if(e.path!=null){
            File f=new File(e.path), t=new File(f.getParentFile(),nn);
            if(!f.exists()||f.renameTo(t)) e.path=t.getAbsolutePath(); else return;
        }
        if(e.title==null||e.title.equals(cur)||e.title.isEmpty()) e.title=nn;
        e.fileName=nn;
    }
    void fixName(Entry e){
        try{
            String ce=FileNames.ext(e.fileName);
            // checked again: no/odd ending, .zip (could be an app), .ts (could be MP4 pieces)
            if(FileNames.good(e.fileName)&&!ce.matches("bin|zip|ts")) return;
            byte[] b=new byte[65536]; int n=0;
            try(InputStream in=(e.uri!=null&&e.uri.startsWith("content://"))?ctx.getContentResolver().openInputStream(Uri.parse(e.uri)):new FileInputStream(e.path)){
                int r; while(n<b.length&&(r=in.read(b,n,b.length-n))>0) n+=r; }
            if(n>=4&&b[0]=='P'&&b[1]=='K'){
                long len=fileLength(e); int tail=(int)Math.min(Math.max(0,len-n),2_000_000);
                if(tail>0){ byte[] t=new byte[tail]; int m=0;
                    try{ java.io.FileInputStream fis; android.os.ParcelFileDescriptor pfd=null;
                        if(e.uri!=null&&e.uri.startsWith("content://")){ pfd=ctx.getContentResolver().openFileDescriptor(Uri.parse(e.uri),"r"); fis=new java.io.FileInputStream(pfd.getFileDescriptor()); }
                        else fis=new java.io.FileInputStream(e.path);
                        try{ fis.getChannel().position(len-tail); int r; while(m<t.length&&(r=fis.read(t,m,t.length-m))>0) m+=r; }
                        finally{ try{ fis.close(); }catch(Throwable ignored){} if(pfd!=null) try{ pfd.close(); }catch(Throwable ignored){} }
                    }catch(Throwable ignored){}
                    byte[] all=new byte[n+m]; System.arraycopy(b,0,all,0,n); System.arraycopy(t,0,all,n,m); b=all; n=all.length; }
            }
            String x=FileNames.sniff(b,n); if(x==null) return;
            if(ce.equals("ts")&&!x.equals("mp4")) return;
            String cur=e.fileName==null?"download":e.fileName, cx=FileNames.ext(cur);
            if(x.equals(cx)) return;
            String base=cx.isEmpty()?cur:cur.substring(0,cur.length()-cx.length()-1);
            String nn=base+"."+x;
            if(true){ renameEntry(e,nn); return; }
            if(e.uri!=null&&e.uri.startsWith("content://")&&Build.VERSION.SDK_INT>=29){
                ContentValues v=new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME,nn);
                v.put(MediaStore.Downloads.MIME_TYPE,mimeOf(nn));
                ctx.getContentResolver().update(Uri.parse(e.uri),v,null,null);
                e.path="Download/"+PUBLIC_FOLDER+"/"+nn;
            } else {
                File f=new File(e.path), dir=f.getParentFile();
                File t=new File(dir,nn); if(f.renameTo(t)) e.path=t.getAbsolutePath(); else return;
            }
            if(e.title!=null&&e.title.equals(cur)) e.title=nn;
            e.fileName=nn;
        }catch(Throwable ignored){}
    }
    /** Download finished: the file shows in Download/ReXIPTV for other apps. */
    void publish(Entry e){
        if(Build.VERSION.SDK_INT<29||e.uri==null||!e.uri.startsWith("content://")) return;
        try{ ContentValues done=new ContentValues(); done.put(MediaStore.Downloads.IS_PENDING,0);
            ctx.getContentResolver().update(Uri.parse(e.uri),done,null,null); }catch(Throwable ignored){}
    }
    static String mimeOf(String name){
        String low=name==null?"":name.toLowerCase(java.util.Locale.ROOT);
        if(low.endsWith(".mp4")||low.endsWith(".m4v")) return "video/mp4";
        if(low.endsWith(".mkv")) return "video/x-matroska";
        if(low.endsWith(".ts")) return "video/mp2t";
        if(low.endsWith(".webm")) return "video/webm";
        if(low.endsWith(".avi")) return "video/x-msvideo";
        if(low.endsWith(".mov")) return "video/quicktime";
        if(low.endsWith(".apk")) return "application/vnd.android.package-archive";
        if(low.endsWith(".xapk")||low.endsWith(".apks")||low.endsWith(".apkm")) return "application/octet-stream";
        int d=low.lastIndexOf('.');
        if(d>=0){ String m=android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(low.substring(d+1)); if(m!=null) return m; }
        return "application/octet-stream";
    }
    /** Length of the downloaded file, or -1 when it does not exist. */
    public long fileLength(Entry e){
        try{
            if(e.uri!=null&&e.uri.startsWith("content://")){
                try(Cursor c=ctx.getContentResolver().query(Uri.parse(e.uri),
                        new String[]{MediaStore.Downloads.SIZE},null,null,null)){
                    if(c!=null&&c.moveToFirst()&&!c.isNull(0)) return c.getLong(0);
                }
                try(ParcelFileDescriptor pfd=ctx.getContentResolver()
                        .openFileDescriptor(Uri.parse(e.uri),"r")){
                    return pfd==null?-1:pfd.getStatSize();
                }
            }
            File f=new File(e.path==null?"":e.path);
            return f.exists()?f.length():-1;
        }catch(Throwable t){ return -1; }
    }
    public boolean exists(Entry e){ return fileLength(e)>=0; }
    /** Uri string the player can open offline, or null when missing. */
    public String playUri(Entry e){
        if(e.uri!=null&&e.uri.startsWith("content://"))
            return fileLength(e)>=0?e.uri:null;
        File f=new File(e.path==null?"":e.path);
        return f.exists()?Uri.fromFile(f).toString():null;
    }
    void deleteFile(Entry e){
        try{
            if(e.uri!=null&&e.uri.startsWith("content://"))
                ctx.getContentResolver().delete(Uri.parse(e.uri),null,null);
        }catch(Throwable ignored){}
        try{ if(e.path!=null&&e.path.startsWith("/")) new File(e.path).delete(); }
        catch(Throwable ignored){}
    }
    static class Output implements java.io.Closeable {
        FileChannel channel; ParcelFileDescriptor pfd; RandomAccessFile raf;
        public void close(){
            try{ if(channel!=null) channel.close(); }catch(Throwable ignored){}
            try{ if(raf!=null) raf.close(); }catch(Throwable ignored){}
            try{ if(pfd!=null) pfd.close(); }catch(Throwable ignored){}
        }
    }
    Output openOutput(Entry e) throws Exception {
        Output o=new Output();
        if(e.uri!=null&&e.uri.startsWith("content://")){
            try{ o.pfd=ctx.getContentResolver().openFileDescriptor(Uri.parse(e.uri),"rw"); }
            catch(java.io.FileNotFoundException gone){
                // the phone removed the file from Downloads: make a new one
                e.uri=""; e.path="";
                ensurePublicLocation(e);
                if(e.downloaded>0){ e.downloaded=0; e.partProgress=""; e.contig=-1; e.segmentsDone=0; throw new Exception("The phone removed the unfinished file. Tap Resume to start again"); }
                if(e.uri.startsWith("content://")){
                    try{ o.pfd=ctx.getContentResolver().openFileDescriptor(Uri.parse(e.uri),"rw"); }catch(java.io.FileNotFoundException again){ o.pfd=null; }
                }
                if(o.pfd==null){ // still not possible: the app's own folder
                    e.uri=""; e.path=new File(legacyDir(),e.fileName).getAbsolutePath();
                    File f=new File(e.path); if(f.getParentFile()!=null) f.getParentFile().mkdirs();
                    o.raf=new RandomAccessFile(f,"rw"); o.channel=o.raf.getChannel(); return o;
                }
            }
            if(o.pfd==null) throw new Exception("Could not open the download file");
            o.channel=new FileOutputStream(o.pfd.getFileDescriptor()).getChannel();
        } else {
            File f=new File(e.path);
            File parent=f.getParentFile();
            if(parent!=null&&!parent.exists()) parent.mkdirs();
            o.raf=new RandomAccessFile(f,"rw");
            o.channel=o.raf.getChannel();
        }
        return o;
    }
    static void writeFully(FileChannel ch,byte[] buf,int n,long pos) throws Exception {
        ByteBuffer bb=ByteBuffer.wrap(buf,0,n);
        long p=pos;
        while(bb.hasRemaining()) p+=ch.write(bb,p);
    }
    static long copyStream(InputStream in,FileChannel ch,long pos) throws Exception {
        byte[] buf=new byte[1024*1024]; int n; long p=pos;
        while((n=in.read(buf))!=-1){ writeFully(ch,buf,n,p); p+=n; }
        return p-pos;
    }

    public synchronized List<Entry> list(){ return new ArrayList<>(entries); }
    public synchronized Entry byId(String id){
        for(Entry e:entries) if(e.id.equals(id)) return e;
        return null;
    }
    public synchronized Entry byKey(String key){
        if(key==null||key.isEmpty()) return null;
        for(Entry e:entries) if(key.equals(e.key)) return e;
        return null;
    }
    public void addListener(Listener l){ if(l!=null&&!listeners.contains(l)) listeners.add(l); }
    public void removeListener(Listener l){ listeners.remove(l); }

    // ---- Download size probe: button/confirm par pehle hi MB bata do ----
    public interface SizeCallback { void onSize(long bytes,boolean estimated); }
    private static final java.util.Map<String,long[]> sizeCache=
        new java.util.concurrent.ConcurrentHashMap<>();
    /** "850 MB" / "~850 MB" (HLS estimate) / "1.40 GB". -1 = unknown. */
    public static String formatSizeLabel(long bytes,boolean estimated){
        if(bytes<=0) return "";
        double mb=bytes/(1024.0*1024.0);
        String core;
        if(mb>=1024) core=String.format(java.util.Locale.US,"%.2f GB",mb/1024.0);
        else if(mb>=100) core=String.format(java.util.Locale.US,"%.0f MB",mb);
        else if(mb>=10) core=String.format(java.util.Locale.US,"%.1f MB",mb);
        else core=String.format(java.util.Locale.US,"%.2f MB",mb);
        return (estimated?"~":"")+core;
    }
    static long estimateFromSegments(long[] samples,int segmentCount){
        if(samples==null||segmentCount<=0) return -1;
        long sum=0; int n=0;
        for(long v:samples) if(v>0){ sum+=v; n++; }
        if(n==0) return -1;
        return (sum/n)*(long)segmentCount;
    }
    /** Async size check (Range 1-byte probe; HLS = sampled segment estimate).
        Callback hamesha aata hai, unknown par bytes=-1. Result cached. */
    public void probeSize(String url,String ua,SizeCallback cb){
        if(cb==null) return;
        if(url==null||url.trim().isEmpty()){ cb.onSize(-1,false); return; }
        String key=url.trim();
        long[] hit=sizeCache.get(key);
        if(hit!=null){ cb.onSize(hit[0],hit[1]==1); return; }
        Thread t=new Thread(()->{
            long bytes=-1; boolean est=false;
            try{
                if(isHls(key)){ bytes=probeHlsSize(key,ua); est=bytes>0; }
                else bytes=probeFileSize(key,ua);
            }catch(Throwable ignored){ bytes=-1; }
            if(bytes>0) sizeCache.put(key,new long[]{bytes,est?1:0});
            try{ cb.onSize(bytes,est); }catch(Throwable ignored){}
        },"rex-dl-size");
        t.setDaemon(true); t.start();
    }
    private long probeFileSize(String url,String ua) throws Exception {
        HttpURLConnection c=Core.openFollowingRedirects(url,ua,conn->{
            conn.setConnectTimeout(12000); conn.setReadTimeout(20000);
            conn.setRequestProperty("Accept-Encoding","identity");
            conn.setRequestProperty("Range","bytes=0-0");
        });
        try{
            int code=c.getResponseCode();
            if(code==206){
                long total=parseContentRangeTotal(c.getHeaderField("Content-Range"));
                if(total>0) return total;
            }
            if(code>=200&&code<300){
                long len=c.getContentLengthLong();
                if(len>0) return len;
            }
        } finally { try{ c.disconnect(); }catch(Throwable ignored){} }
        // Range/GET se na mile to HEAD try karo (kuch servers sirf wahi dete hain)
        HttpURLConnection h=Core.openFollowingRedirects(url,ua,conn->{
            conn.setConnectTimeout(12000); conn.setReadTimeout(20000);
            try{ conn.setRequestMethod("HEAD"); }catch(Exception ignored){}
        });
        try{
            int code=h.getResponseCode();
            if(code>=200&&code<300){
                long len=h.getContentLengthLong();
                if(len>0) return len;
            }
        } finally { try{ h.disconnect(); }catch(Throwable ignored){} }
        return -1;
    }
    private long probeHlsSize(String url,String ua) throws Exception {
        Entry tmp=new Entry(); tmp.url=url; tmp.userAgent=ua==null?"":ua;
        String playlist=fetchText(tmp,url);
        String mediaUrl=url;
        if(playlist.contains("#EXT-X-STREAM-INF")){
            String variant=bestVariant(playlist);
            if(variant!=null){
                mediaUrl=resolve(url,variant);
                playlist=fetchText(tmp,mediaUrl);
            }
        }
        java.util.List<String> segs=new ArrayList<>();
        for(String raw:playlist.split("\n")){
            String line=raw.trim();
            if(!line.isEmpty()&&!line.startsWith("#")) segs.add(line);
        }
        if(segs.isEmpty()) return -1;
        int[] idx={0,segs.size()/2,segs.size()-1};
        long[] samples=new long[3];
        java.util.Set<Integer> done=new java.util.HashSet<>();
        for(int i=0;i<idx.length;i++){
            if(!done.add(idx[i])) continue;
            try{ samples[i]=probeFileSize(resolve(mediaUrl,segs.get(idx[i])),ua); }
            catch(Throwable ignored){ samples[i]=-1; }
        }
        return estimateFromSegments(samples,segs.size());
    }

    // ---- Storage permission (Android ke hisaab se) ----
    /** Android 10+ par Download/ReXIPTV MediaStore se banta hai, storage
        permission ki zaroorat hi nahi aur Android deta bhi nahi. Android 9
        aur neeche public Download folder ke liye WRITE_EXTERNAL_STORAGE
        chahiye. Notification permission Android 13+ par alag hai. */
    public static boolean needsStoragePermission(Context c){
        return Build.VERSION.SDK_INT<29
            &&c.checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE")
                !=android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
    public static boolean needsNotificationPermission(Context c){
        return Build.VERSION.SDK_INT>=33
            &&c.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                !=android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
    public static String storageExplanation(){
        if(Build.VERSION.SDK_INT>=29)
            return "Downloads are saved in Download/ReXIPTV. On this Android "
                +"version the system saves them through MediaStore, so no "
                +"storage permission is needed.";
        return "Downloads are saved in Download/ReXIPTV. Android 9 and below "
            +"need storage permission for that folder; without it downloads "
            +"are saved in the app folder instead.";
    }

    /** Start (or resume) a download. Returns the entry, or the existing one
        if this movie/episode is already in the manager. */
    public Entry enqueue(String title,String kind,String url,String ua,
                         String playlistId,String playlistName,String key,String logo){
        return enqueue(title,kind,url,ua,playlistId,playlistName,key,logo,0);
    }
    public Entry enqueue(String title,String kind,String url,String ua,
                         String playlistId,String playlistName,String key,String logo,
                         long knownTotal){
        return enqueue(title,kind,url,ua,playlistId,playlistName,key,logo,knownTotal,null);
    }
    /** A video from a website: page = the page it is on, for a fresh link when the old one expires. */
    public Entry enqueueWeb(String title,String url,String ua,String key,String logo,long knownTotal,String referer,String page){
        Entry old=byKey(key);
        if(old!=null&&!old.active()&&!DONE.equals(old.status)&&url!=null&&!url.equals(old.url)){ // failed before: go on with the new link
            if(!isHls(url)&&!plainUrl(url).split("\\?")[0].equals(String.valueOf(plainUrl(old.url)).split("\\?")[0])){
                deleteFile(old); old.uri=""; old.downloaded=0; old.total=0; old.partProgress=""; old.contig=-1; }
            old.url=url; old.referer=referer==null?"":referer; old.page=page==null?"":page; }
        pendingPage=page==null?"":page;
        try{ return enqueue(title,"movie",url,ua,null,null,key,logo,knownTotal,referer); } finally { pendingPage=""; }
    }
    private volatile String pendingPage="";
    /** referer: sent with the download request when the server wants one. */
    public Entry enqueue(String title,String kind,String url,String ua,
                         String playlistId,String playlistName,String key,String logo,
                         long knownTotal,String referer){
        Entry e;
        synchronized(this){
            e=byKey(key);
            if(e!=null&&e.active()) return e; // already queued/downloading
            if(e!=null&&!e.stage.isEmpty()) return e; // its file is being converted
            if(e==null){
                e=new Entry();
                e.id=String.valueOf(System.currentTimeMillis())+"_"+Math.abs((key+url).hashCode());
                e.title=cleanTitle(title);
                e.kind=kind==null?"movie":kind;
                e.url=url==null?"":url.trim();
                e.userAgent=ua==null?"":ua;
                e.playlistId=playlistId==null?"":playlistId;
                e.playlistName=playlistName==null?"":playlistName;
                e.key=key==null?"":key;
                e.logo=logo==null?"":logo;
                e.createdAt=System.currentTimeMillis();
                String tx=FileNames.ext(e.title);
                if(FileNames.good(e.title)) e.fileName=uniqueFileName(e.title.substring(0,e.title.length()-tx.length()-1),tx);
                else if("file".equals(e.kind)){ String ux=extensionOf(e.url); e.fileName=uniqueFileName(e.title,ux.isEmpty()?"bin":ux); }
                else e.fileName=uniqueFileName(e.title,videoExt(e.url));
                e.path="Download/"+PUBLIC_FOLDER+"/"+e.fileName;
                e.uri="";
                entries.add(0,e);
            }
            if(knownTotal>0&&e.total<=0) e.total=knownTotal;
            if(referer!=null) e.referer=referer;
            if(!pendingPage.isEmpty()&&e.web()) e.page=pendingPage;
            if(DONE.equals(e.status)&&exists(e)){ persist(true); changed(); return e; }
            e.error=""; e.status=QUEUED;
            if(e.running) e.again=true; // its connections are still closing after a pause: goes on right after
            else { e.pauseFlag=false; e.cancelFlag=false; }
        }
        persist(true); changed();
        startService();
        if(!e.again){ final Entry fe=e; pool.execute(()->runDownload(fe)); }
        return e;
    }
    /** How many downloads run at the same time (1 to 5). */
    int slots(){ try{ return Math.max(1,Math.min(5,Integer.parseInt(store.pref("dl_slots","3").trim()))); }catch(Throwable t){ return 3; } }
    static long limitOf(String v){
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("(\\d+) (KB|MB)/s").matcher(v==null?"":v);
        return m.find()?Long.parseLong(m.group(1))*(m.group(2).equals("KB")?1024L:1024L*1024):0;
    }
    /** After a change in the settings: works for running downloads too. */
    public void settingsChanged(){
        limit.perSec=limitOf(store.pref("dl_limit","Off"));
        int n=slots();
        if(n>pool.getMaximumPoolSize()){ pool.setMaximumPoolSize(n); pool.setCorePoolSize(n); }
        else { pool.setCorePoolSize(n); pool.setMaximumPoolSize(n); }
    }
    public void pauseAll(){ for(Entry e:list()) if(e.active()||WAITING.equals(e.status)) pause(e.id); }
    public void resumeAll(){ List<Entry> l=list(); java.util.Collections.reverse(l);
        for(Entry e:l) if(PAUSED.equals(e.status)||FAILED.equals(e.status)) resume(e.id); }

    public void pause(String id){
        Entry e=byId(id); if(e==null) return;
        e.pauseFlag=true; e.again=false;
        disconnect(e);
        synchronized(this){ if(e.active()||WAITING.equals(e.status)) e.status=PAUSED; }
        persist(true); changed(); updateNotification();
    }
    /** Resume by the user: allowed on mobile data even with Wi-Fi only on. */
    /** Look again for downloaded files (they may have been deleted in the gallery). */
    public void recheck(){
        boolean ch=false;
        for(Entry e:list()){ if(DONE.equals(e.status)&&e.stage.isEmpty()&&fileLength(e)<0){ e.status=MISSING; ch=true; } else if(MISSING.equals(e.status)&&fileLength(e)>=0){ e.status=DONE; ch=true; } }
        if(ch){ persist(true); changed(); }
    }
    /** Start a finished / missing / failed download again from zero. */
    public void redownload(String id){
        Entry e=byId(id); if(e==null||e.url.isEmpty()||!e.stage.isEmpty()) return;
        synchronized(this){
            if(e.running){ e.pauseFlag=true; e.wipe=true; e.again=true; e.status=QUEUED; } // starts over once it has stopped
        }
        if(e.again){ disconnect(e); changed(); return; }
        wipe(e);
        e.error=""; e.status=QUEUED; e.pauseFlag=false; e.cancelFlag=false;
        persist(true); changed(); startService();
        pool.execute(()->runDownload(e));
    }
    private void wipe(Entry e){
        try{ deleteFile(e); deleteTree(workDir(e)); }catch(Throwable ignored){}
        e.uri=""; e.downloaded=0; e.total=0; e.estTotal=0; e.segmentsDone=0; e.segmentsTotal=0; e.partProgress=""; e.contig=-1;
    }
    public void resume(String id){
        Entry e=byId(id); if(e==null||DONE.equals(e.status)) return;
        e.allowData=true; e.autoTries=0;
        autoResume(id);
    }
    /** Resume by the app (net back, Wi-Fi back): follows the Wi-Fi only setting. */
    void autoResume(String id){
        Entry e=byId(id); if(e==null||DONE.equals(e.status)) return;
        enqueue(e.title,e.kind,e.url,e.userAgent,e.playlistId,e.playlistName,e.key,e.logo);
    }
    public void cancel(String id){
        Entry e=byId(id); if(e==null) return;
        e.cancelFlag=true; e.pauseFlag=false; e.again=false;
        disconnect(e);
        synchronized(this){ if(!DONE.equals(e.status)) e.status=CANCELLED; }
        persist(true); changed(); updateNotification();
    }
    /** A finished file made outside the downloader (page blob, torrent): saved to Download/ReXIPTV and listed as done. */
    public Entry addLocal(java.io.File src,String name,String kind,String referer){
        Entry e=new Entry();
        try{
            String nx=FileNames.ext(name);
            e.id=System.currentTimeMillis()+"_"+Math.abs(name.hashCode());
            e.title=name; e.kind=kind==null?"file":kind; e.url=""; e.userAgent=""; e.playlistId=""; e.playlistName="";
            e.key="local:"+e.id; e.logo=""; e.createdAt=System.currentTimeMillis(); e.referer=referer==null?"":referer;
            e.fileName=uniqueFileName(nx.isEmpty()?name:name.substring(0,name.length()-nx.length()-1),nx.isEmpty()?"bin":nx);
            e.path="Download/"+PUBLIC_FOLDER+"/"+e.fileName; e.uri="";
            synchronized(e){ ensurePublicLocation(e); }
            try(InputStream in=new FileInputStream(src);
                java.io.OutputStream out=(e.uri!=null&&e.uri.startsWith("content://"))?ctx.getContentResolver().openOutputStream(Uri.parse(e.uri),"w"):new FileOutputStream(e.path)){
                byte[] b=new byte[1<<20]; int n; while((n=in.read(b))>0) out.write(b,0,n); }
            e.total=src.length(); e.downloaded=e.total;
            fixName(e); publish(e); e.status=DONE;
            synchronized(this){ entries.add(0,e); }
            persist(true); changed();
            maybeConvert(e);
        }catch(Throwable t){ e.status=FAILED; e.error=String.valueOf(t.getMessage()); }
        return e;
    }
    // ---- videos that many players cannot open (TS, FLV, AVI, MPEG…) become MP4, without re-encoding when possible ----
    static final String CONVERT_EXT="ts|m2ts|mts|flv|f4v|avi|mpg|mpeg|vob|3g2|wmv|asf|m4v|mov";
    public static boolean convertOn(Core.Store st){ return !"Off".equals(st.pref("dl_to_mp4","On")); }
    void maybeConvert(Entry e){
        try{ if(!convertOn(store)||!FileNames.ext(e.fileName).matches(CONVERT_EXT)) return; }catch(Throwable t){ return; }
        convertToMp4(e);
    }
    /** ffmpeg (bundled with the link downloader) rewrites the file as MP4 without re-encoding. It also mends the
     *  timestamp jumps of joined HLS pieces, which made TS files run too fast and then stop. */
    void convertToMp4(Entry e){
        if(!e.stage.isEmpty()) return;
        e.stage="Making MP4"; e.stagePct=-1; e.error=""; changed();
        convert.execute(()->{
            File out=new File(ctx.getCacheDir(),"conv_"+e.id+".mp4"); out.delete();
            boolean ok=false;
            try{
                String in=playUri(e); long len=in==null?0:fileLength(e);
                if(in!=null&&roomFor(len*2)){
                    ok=ffmpegFile(e,in,len,out,"-map","0:v?","-map","0:a?","-c:v","copy","-c:a","copy","-avoid_negative_ts","make_zero","-movflags","+faststart","-f","mp4");
                    if(!ok) ok=ffmpegFile(e,in,len,out,"-map","0:v?","-map","0:a?","-c:v","copy","-c:a","aac","-b:a","160k","-avoid_negative_ts","make_zero","-movflags","+faststart","-f","mp4");
                }
                if(byId(e.id)==null) return; // deleted meanwhile
                if(ok){
                    String nx=FileNames.ext(e.fileName); String base=nx.isEmpty()?e.fileName:e.fileName.substring(0,e.fileName.length()-nx.length()-1);
                    e.stage="Saving the MP4"; e.stagePct=-1; changed();
                    try(InputStream i2=new FileInputStream(out);
                        java.io.OutputStream o2=(e.uri!=null&&e.uri.startsWith("content://"))?ctx.getContentResolver().openOutputStream(Uri.parse(e.uri),"wt"):new FileOutputStream(e.path)){
                        byte[] b=new byte[1<<20]; int n; while((n=i2.read(b))>0) o2.write(b,0,n); }
                    e.total=out.length(); e.downloaded=e.total;
                    renameEntry(e,base+".mp4"); e.error="";
                } else e.error="Kept as it was (could not make MP4)";
            }catch(Throwable x){ e.error="Kept as it was (could not make MP4)"; }
            finally{ out.delete(); e.stage=""; e.stagePct=-1; persist(true); changed(); updateNotification(); }
        });
        startService();
    }
    /** The sound of a finished video as a file of its own (MP3, or M4A when this ffmpeg has no MP3). The video stays. */
    public void saveSound(String id){
        Entry e=byId(id); if(e==null||!DONE.equals(e.status)||!e.stage.isEmpty()) return;
        e.stage="Making MP3"; e.stagePct=-1; changed();
        convert.execute(()->{
            File mp3=new File(ctx.getCacheDir(),"snd_"+e.id+".mp3"), m4a=new File(ctx.getCacheDir(),"snd_"+e.id+".m4a");
            String err="";
            try{
                String in=playUri(e); long len=in==null?0:fileLength(e);
                File got=null;
                if(in!=null&&ffmpegFile(e,in,len,mp3,"-vn","-map","0:a:0","-c:a","libmp3lame","-q:a","2","-f","mp3")) got=mp3;
                else if(in!=null&&ffmpegFile(e,in,len,m4a,"-vn","-map","0:a:0","-c:a","aac","-b:a","192k","-f","ipod")) got=m4a;
                if(got==null) err="No sound could be saved from this video";
                else {
                    String nx=FileNames.ext(e.fileName); String base=nx.isEmpty()?e.fileName:e.fileName.substring(0,e.fileName.length()-nx.length()-1);
                    addLocal(got,base+"."+FileNames.ext(got.getName()),"file","");
                }
            }catch(Throwable x){ err="No sound could be saved from this video"; }
            finally{ mp3.delete(); m4a.delete(); e.error=err; e.stage=""; e.stagePct=-1; persist(true); changed(); updateNotification(); }
        });
        startService();
    }
    boolean roomFor(long bytes){
        try{ return bytes<=0||new android.os.StatFs(ctx.getFilesDir().getPath()).getAvailableBytes()>bytes+50L*1024*1024; }catch(Throwable t){ return true; }
    }
    /** ffmpeg on a saved file: by its path when this phone allows it (needed for MP4), else through a pipe. Percent goes to the entry's stage. */
    private boolean ffmpegFile(Entry e,String uri,long len,File out,String... how){
        out.delete(); e.stagePct=-1;
        String path=null;
        try{
            Uri u=Uri.parse(uri);
            if("file".equals(u.getScheme())) path=u.getPath();
            else try(Cursor c=ctx.getContentResolver().query(u,new String[]{"_data"},null,null,null)){ if(c!=null&&c.moveToFirst()) path=c.getString(0); }
            if(path!=null) try(FileInputStream t=new FileInputStream(path)){ if(t.read()<0) path=null; }
        }catch(Throwable t){ path=null; }
        List<String> tail=new ArrayList<>(java.util.Arrays.asList(how)); tail.add(out.getAbsolutePath());
        if(path!=null){
            List<String> a=new ArrayList<>(java.util.Arrays.asList("-fflags","+genpts+discardcorrupt","-i",path)); a.addAll(tail);
            if(ffmpeg(ctx,a,null,0,0,p->stage(e,p))&&out.length()>1000) return true;
            out.delete();
        }
        List<String> a=new ArrayList<>(java.util.Arrays.asList("-fflags","+genpts+discardcorrupt","-i","pipe:0")); a.addAll(tail);
        return ffmpeg(ctx,a,Uri.parse(uri),len,0,p->stage(e,p))&&out.length()>1000;
    }
    private void stage(Entry e,int pct){ if(pct!=e.stagePct){ e.stagePct=pct; changed(); updateNotification(); } }
    static void deleteTree(File f){ File[] k=f.listFiles(); if(k!=null) for(File x:k) deleteTree(x); f.delete(); }
    /** Off the list only: the file stays in Download/ReXIPTV. */
    public void forget(String id){
        Entry e=byId(id); if(e==null) return;
        if(e.active()){ e.cancelFlag=true; e.again=false; disconnect(e); }
        synchronized(this){ entries.remove(e); }
        deleteTree(workDir(e));
        persist(true); changed(); updateNotification();
    }
    public void delete(String id){
        Entry e=byId(id); if(e==null) return;
        e.cancelFlag=true; e.again=false; disconnect(e);
        synchronized(this){ entries.remove(e); }
        deleteFile(e); deleteTree(workDir(e));
        persist(true); changed(); updateNotification();
    }
    private void disconnect(Entry e){
        try{ if(e.conn!=null) e.conn.disconnect(); }catch(Throwable ignored){}
        for(HttpURLConnection c:e.conns) try{ c.disconnect(); }catch(Throwable ignored){}
    }

    // ---- engine ----
    private void runDownload(Entry e){
        synchronized(this){
            if(e.running||!entries.contains(e)) return;
            // paused and resumed while waiting: it stood in line twice, a finished one must not start again
            if(!QUEUED.equals(e.status)) return;
            if(e.pauseFlag){ e.status=PAUSED; persist(true); changed(); return; }
            if(e.cancelFlag){ e.status=CANCELLED; persist(true); changed(); return; }
            if(wifiOnly()&&!e.allowData&&!onWifi()){
                e.status=WAITING; e.error=""; persist(true); changed(); updateNotification();
                main.post(this::watchNetwork);
                return;
            }
            e.status=DOWNLOADING; e.running=true; e.finished=false; e.noRetry=false;
        }
        e.meter.reset(); e.etaSec=-1; e.live=null; e.raw=null; e.batchBytes.set(0); e.missing=0; e.lenient=false; e.oldUrl=null; if(e.best<e.downloaded) e.best=e.downloaded;
        startTicker(); changed(); updateNotification();
        try{
            if(isDash(e.url)) downloadStream(e); else if(isHls(e.url)) downloadHls(e); else if(e.web()) downloadWebFile(e); else downloadFile(e);
            settle(e);
            synchronized(this){
                if(e.cancelFlag) e.status=CANCELLED;
                else if(e.pauseFlag&&!e.finished) e.status=PAUSED;
                else { fixName(e); publish(e); e.again=false; e.pauseFlag=false; e.status=DONE; e.error=e.missing>0?e.missing+(e.missing==1?" short part was":" short parts were")+" not on the site":""; e.autoTries=0; long len=fileLength(e);
                    if(len>=0) e.downloaded=len;
                    if(e.total<=0||e.segmentsTotal>0) e.total=e.downloaded; }
            }
            if(DONE.equals(e.status)){
                maybeConvert(e); notifyDone(e);
                if((e.logo==null||e.logo.isEmpty())&&"Videos".equals(category(e.fileName))){ String pu=playUri(e);
                    if(pu!=null){ String th=Ytdl.thumb(ctx,Uri.parse(pu),e.id); if(!th.isEmpty()){ e.logo=th; persist(true); changed(); } } }
            }
        }catch(Throwable t){
            settle(e);
            String m=t.getMessage()==null?"Download failed":t.getMessage();
            if(e.downloaded>e.best+1024*1024){ e.best=e.downloaded; e.autoTries=0; } // it did move on: keep trying
            boolean full=m.contains("ENOSPC")||m.contains("No space left");
            synchronized(this){
                if(e.cancelFlag) e.status=CANCELLED;
                else if(e.pauseFlag) e.status=PAUSED;
                else { e.status=FAILED; e.error=full?"The phone's storage is full. Free some space, then tap Resume":m; }
            }
            if(FAILED.equals(e.status)&&!full&&!e.noRetry&&!(t instanceof com.rex.iptv.web.core.Hls.ProtectedException)) scheduleAutoResume(e);
        } finally {
            e.conn=null; e.stage=e.stage.startsWith("Joining")?"":e.stage;
            boolean again;
            synchronized(this){
                e.running=false; again=e.again&&entries.contains(e); e.again=false;
                if(again){ e.pauseFlag=false; e.cancelFlag=false; e.status=QUEUED; e.error=""; }
            }
            if(again){ if(e.wipe) wipe(e); pool.execute(()->runDownload(e)); }
            e.wipe=false;
            persist(true); changed(); updateNotification();
        }
    }
    /** The engine has stopped: the last numbers are kept, speed and time left go away. */
    private void settle(Entry e){
        java.util.function.LongSupplier l=e.live; if(l!=null) e.downloaded=l.getAsLong();
        e.live=null; e.raw=null; e.speedBps=0; e.etaSec=-1;
    }
    private Thread ticker;
    /** Twice a second while something downloads: bytes, a steady speed and the time left, for the list and the notification. */
    private synchronized void startTicker(){
        if(ticker!=null) return;
        ticker=new Thread(()->{
            while(true){
                try{ Thread.sleep(500); }catch(InterruptedException x){ break; }
                boolean any=false; long now=System.currentTimeMillis();
                for(Entry e:list()){
                    if(!e.running||!DOWNLOADING.equals(e.status)) continue;
                    any=true;
                    java.util.function.LongSupplier l=e.live, r=e.raw;
                    if(l!=null) e.downloaded=l.getAsLong();
                    if(!e.stage.isEmpty()||isDash(e.url)) continue; // yt-dlp tells its own numbers
                    e.meter.add(now,r!=null?r.getAsLong():e.downloaded);
                    e.speedBps=e.meter.speed();
                    double st=e.meter.steady(); long all=e.total>0?e.total:e.estTotal;
                    e.etaSec=st>1&&all>e.downloaded?(long)((all-e.downloaded)/st):-1;
                }
                synchronized(Downloads.this){ if(!any){ boolean run=false; for(Entry e:entries) if(e.running) run=true; if(!run){ ticker=null; return; } } }
                persist(false); changed(); updateNotification();
            }
        },"rex-dl-ticker");
        ticker.setDaemon(true); ticker.start();
    }

    // ---- auto-resume: a download that failed (net dropped) continues by itself ----
    private static final int AUTO_TRIES=6;
    private final android.os.Handler main=new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile boolean netWatch=false;
    private boolean netUp(){
        try{
            android.net.ConnectivityManager cm=(android.net.ConnectivityManager)ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.NetworkCapabilities nc=cm.getNetworkCapabilities(cm.getActiveNetwork());
            return nc!=null&&nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
        }catch(Throwable t){ return true; }
    }
    public boolean wifiOnly(){ return "On".equals(store.pref("dl_wifi_only","Off")); }
    boolean onWifi(){
        try{
            android.net.ConnectivityManager cm=(android.net.ConnectivityManager)ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.NetworkCapabilities nc=cm.getNetworkCapabilities(cm.getActiveNetwork());
            return nc!=null&&nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        }catch(Throwable t){ return true; }
    }
    /** Wi-Fi is here: downloads waiting for it start, in their order. */
    void startWaiting(){
        if(wifiOnly()&&!onWifi()) return;
        List<Entry> l=list(); java.util.Collections.reverse(l); // oldest first
        for(Entry x:l) if(WAITING.equals(x.status)) autoResume(x.id);
    }
    private void scheduleAutoResume(Entry e){
        if(e.autoTries>=AUTO_TRIES) return;
        e.autoTries++;
        watchNetwork();
        final String id=e.id;
        main.postDelayed(()->{
            Entry x=byId(id);
            if(x!=null&&FAILED.equals(x.status)&&netUp()) autoResume(id);
        },Math.min(60000L,5000L*e.autoTries));
    }
    /** When the internet comes back, failed downloads continue at once. */
    private void watchNetwork(){
        if(netWatch) return;
        try{
            android.net.ConnectivityManager cm=(android.net.ConnectivityManager)ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            cm.registerDefaultNetworkCallback(new android.net.ConnectivityManager.NetworkCallback(){
                @Override public void onAvailable(android.net.Network n){
                    main.postDelayed(()->{
                        for(Entry x:list())
                            if(FAILED.equals(x.status)&&x.autoTries>0&&x.autoTries<=AUTO_TRIES) autoResume(x.id);
                    },3000);
                    main.postDelayed(()->startWaiting(),3500);
                }
                @Override public void onCapabilitiesChanged(android.net.Network n,android.net.NetworkCapabilities c){
                    if(c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                        main.postDelayed(()->startWaiting(),2000);
                }
            });
            netWatch=true;
        }catch(Throwable ignored){}
    }

    private HttpURLConnection open(Entry e,String url) throws Exception {
        return open(e,url,null,true);
    }
    /** Done with a connection that was read to its end: it stays open for the next piece. */
    private void freeConn(Entry e,HttpURLConnection c){ e.conns.remove(c); }
    /** Binary download connection: manual cross-protocol redirects,
        identity encoding (video is already compressed; gzip only burns
        CPU and would corrupt the file), optional Range header. */
    private HttpURLConnection open(Entry e,String url,String range,boolean identity)
            throws Exception {
        HttpURLConnection c=Core.openFollowingRedirects(url,e.userAgent,conn->{
            conn.setReadTimeout(range!=null?30000:60000);
            if(identity) conn.setRequestProperty("Accept-Encoding","identity");
            if(e.referer!=null&&!e.referer.isEmpty()){ conn.setRequestProperty("Referer",e.referer); // browser videos: same headers as the page
                try{ android.net.Uri ru=android.net.Uri.parse(e.referer); if(ru.getHost()!=null) conn.setRequestProperty("Origin",ru.getScheme()+"://"+ru.getHost());
                    String ck=android.webkit.CookieManager.getInstance().getCookie(url); if(ck!=null&&!ck.isEmpty()) conn.setRequestProperty("Cookie",ck); }catch(Throwable ignored){} }
            if(range!=null) conn.setRequestProperty("Range",range);
        });
        if(e.web()) keepCookies(c);
        e.conn=c; e.conns.add(c);
        return c;
    }
    /** Sites that hand out a new session cookie with every answer: the next request carries the new one. */
    static void keepCookies(HttpURLConnection c){
        try{
            java.util.Map<String,List<String>> h=c.getHeaderFields(); if(h==null) return;
            for(java.util.Map.Entry<String,List<String>> x:h.entrySet()) if("Set-Cookie".equalsIgnoreCase(x.getKey()))
                for(String v:x.getValue()) android.webkit.CookieManager.getInstance().setCookie(c.getURL().toString(),v);
        }catch(Throwable ignored){}
    }
    private void closeConn(Entry e,HttpURLConnection c){
        if(c==null) return;
        e.conns.remove(c);
        try{ c.disconnect(); }catch(Throwable ignored){}
    }
    static final int HLS_PARALLEL=16;   // stream pieces are small: 16 at once
    static final int PARALLEL_PARTS=8;   // default connections at once; Settings → "Connections per download"
    int threads(){ try{ return Math.max(1,Math.min(16,Integer.parseInt(store.pref("dl_threads","8").trim()))); }catch(Throwable t){ return PARALLEL_PARTS; } }
    static final long PARALLEL_MIN=2L*1024*1024;
    static long[] parseParts(String v){
        if(v==null||v.trim().isEmpty()) return null;
        try{
            String[] a=v.split(",");
            long[] out=new long[a.length];
            for(int i=0;i<a.length;i++) out[i]=Math.max(0,Long.parseLong(a[i].trim()));
            return out.length>0?out:null;
        }catch(Exception e){ return null; }
    }
    static String formatParts(long[] parts){
        StringBuilder sb=new StringBuilder();
        for(int i=0;i<parts.length;i++){ if(i>0) sb.append(','); sb.append(parts[i]); }
        return sb.toString();
    }
    /** Part ranges for a parallel download: [start,end) per part. */
    static long[][] partRanges(long total,int parts){
        long[][] r=new long[parts][2];
        long chunk=(total+parts-1)/parts;
        for(int i=0;i<parts;i++){
            r[i][0]=Math.min(total,i*chunk);
            r[i][1]=Math.min(total,(i+1)*chunk);
        }
        return r;
    }
    static long parseContentRangeTotal(String v){
        if(v==null) return -1;
        int slash=v.lastIndexOf('/');
        if(slash<0) return -1;
        try{ return Long.parseLong(v.substring(slash+1).trim()); }
        catch(Exception e){ return -1; }
    }

    /** What an unfinished file already holds, also from older versions' notes ("w:123", "10,20,30"); null = nothing noted. */
    static MultiPart.Plan savedPlan(long total,String p){
        if(total<=0||p==null||p.isEmpty()) return null;
        if(p.startsWith("r:")) return MultiPart.Plan.parse(total,p);
        MultiPart.Plan plan=new MultiPart.Plan(total);
        if(p.startsWith("w:")){ plan.add(0,MultiPart.contigOf(p)); return plan; }
        long[] parts=parseParts(p); if(parts==null) return null;
        long[][] r=partRanges(total,parts.length);
        for(int i=0;i<parts.length;i++) plan.add(r[i][0],Math.min(r[i][1],r[i][0]+parts[i]));
        return plan;
    }
    private void downloadFile(Entry e) throws Exception {
        synchronized(e){ ensurePublicLocation(e); }
        MultiPart.Plan plan=savedPlan(e.total,e.partProgress);
        if(plan!=null&&fileLength(e)>=0){ downloadPieces(e,plan); return; }
        long have=Math.max(0,fileLength(e));
        if(have>0){
            // Single-stream partial from before: append-resume it safely.
            downloadSingle(e,have,null);
            return;
        }
        // Fresh: probe Range support with 1 byte. A server that gives ranges is read
        // over several connections; anything else streams single-connection.
        HttpURLConnection probe=open(e,e.url,"bytes=0-0",true);
        int code=probe.getResponseCode();
        if(code<400&&driveWarning(e,probe)){ closeConn(e,probe); probe=open(e,e.url,"bytes=0-0",true); code=probe.getResponseCode(); }
        if(code<400) nameFromServer(e,probe);
        if(code==206){
            long total=parseContentRangeTotal(probe.getHeaderField("Content-Range"));
            closeConn(e,probe);
            if(total>=PARALLEL_MIN){ downloadPieces(e,new MultiPart.Plan(total)); return; }
            downloadSingle(e,0,null);
            return;
        }
        if(code>=400){ closeConn(e,probe);
            throw new Exception("HTTP "+code+" — the server did not respond"); }
        // Range ignored (200): use this very response, no second connection.
        downloadSingle(e,0,probe);
    }

    /** One connection, 1 MB buffer, append-resume when the server allows. */
    private void downloadSingle(Entry e,long have,HttpURLConnection existing)
            throws Exception {
        HttpURLConnection c=existing;
        if(c==null){
            c=open(e,e.url,have>0?"bytes="+have+"-":null,true);
            int code=c.getResponseCode();
            if(code==416){
                if(e.total>0&&have>=e.total){ e.downloaded=have; closeConn(e,c); return; }
                closeConn(e,c); have=0;
                c=open(e,e.url,null,true); code=c.getResponseCode();
            }
            if(code>=400){ closeConn(e,c);
                throw new Exception("HTTP "+code+" — the server did not respond"); }
            boolean append=have>0&&code==206;
            if(!append) have=0;
            long len=c.getContentLengthLong();
            if(len>0) e.total=append?have+len:len;
        } else {
            long len=c.getContentLengthLong();
            if(len>0) e.total=len;
            have=0;
        }
        e.downloaded=have;
        if(e.total>have) needRoom(e.total-have,e);
        try(Output out=openOutput(e)){
            if(have==0) out.channel.truncate(0);
            try(InputStream in=new java.io.BufferedInputStream(c.getInputStream(),256*1024)){
                byte[] buf=new byte[256*1024];
                int n;
                while((n=in.read(buf))!=-1){
                    if(e.pauseFlag||e.cancelFlag) break;
                    writeFully(out.channel,buf,n,e.downloaded);
                    e.downloaded+=n; limit.take(n);
                }
            }
        } finally { closeConn(e,c); }
        if(e.total>0?e.downloaded>=e.total:!e.pauseFlag&&!e.cancelFlag){ e.finished=true; return; }
        if(!e.pauseFlag&&!e.cancelFlag)
            throw new Exception("Connection closed early — resume to continue");
    }

    private void needRoom(long bytes,Entry e) throws Exception {
        if(roomFor(bytes)) return;
        e.noRetry=true;
        throw new Exception("Not enough free space: "+Core.formatFileSize(bytes)+" more is needed");
    }
    /** Several connections, pieces from the start of the file: Watch plays it while it saves, and a resume keeps every piece. */
    private void downloadPieces(Entry e,MultiPart.Plan plan) throws Exception {
        e.total=plan.total; needRoom(plan.total-plan.saved(),e);
        e.live=()->{ e.contig=plan.contig(); e.partProgress=plan.format(); return plan.saved(); };
        e.downloaded=e.live.getAsLong(); e.noRetry=false; persist(true);
        final String[] direct={null}; // where the link leads after its redirects: asked once, not for every piece
        MultiPart.Opener op=new MultiPart.Opener(){
            public HttpURLConnection open(long from,long to) throws Exception {
                String range="bytes="+from+"-"+(to-1), d=direct[0];
                if(d!=null){
                    HttpURLConnection c=Downloads.this.open(e,d,range,true);
                    if(c.getResponseCode()==206) return c;
                    closeConn(e,c); direct[0]=null;
                }
                HttpURLConnection c=Downloads.this.open(e,e.url,range,true);
                if(c.getResponseCode()==206){
                    long t=parseContentRangeTotal(c.getHeaderField("Content-Range"));
                    if(t>0&&t!=plan.total){ closeConn(e,c); throw new MultiPart.RefusedException("The file on the server has changed"); }
                    String at=c.getURL().toString(); if(!at.equals(e.url)) direct[0]=at;
                }
                return c;
            }
            public void close(HttpURLConnection c,boolean reuse){ if(reuse) freeConn(e,c); else closeConn(e,c); }
        };
        Exception bad=null;
        try(Output out=openOutput(e)){
            if(plan.saved()==0){ out.channel.truncate(0); writeFully(out.channel,new byte[1],1,plan.total-1); }
            MultiPart.run(plan,out.channel,op,threads(),()->e.pauseFlag||e.cancelFlag,limit,700);
        }catch(Exception x){ bad=x; }
        if(e.live!=null) e.downloaded=e.live.getAsLong();
        e.live=null; persist(true);
        if(plan.done()){ e.downloaded=plan.total; e.partProgress=""; e.contig=-1; e.finished=true; return; }
        if(e.pauseFlag||e.cancelFlag) return;
        boolean expired=bad!=null&&String.valueOf(bad.getMessage()).matches("(?s).*HTTP (401|403|404|410)\\b.*");
        if(bad instanceof MultiPart.RefusedException||(plan.saved()==0&&!expired)){ // the server gives this file over one connection only
            e.partProgress=""; e.contig=-1; e.downloaded=0;
            try(Output out=openOutput(e)){ out.channel.truncate(0); }catch(Throwable ignored){}
            downloadSingle(e,0,null); return;
        }
        throw bad==null?new Exception("Connection closed early — resume to continue"):bad;
    }

    /** HLS: segments download 4-at-a-time into temp files, then append in
        order into one .ts file that plays offline. Pause/resume continues
        from the next segment batch. */
    private void downloadHls(Entry e) throws Exception {
        if(e.web()||e.url.contains("#rexhls=")){ downloadParts(e); return; }
        synchronized(e){ ensurePublicLocation(e); }
        String playlist=fetchText(e,e.url);
        String mediaUrl=e.url;
        if(playlist.contains("#EXT-X-STREAM-INF")){
            // separate audio (EXT-X-MEDIA TYPE=AUDIO with its own list): picture and sound are saved and joined
            if(java.util.regex.Pattern.compile("#EXT-X-MEDIA:[^\n]*TYPE=AUDIO[^\n]*URI=").matcher(playlist).find()){ downloadParts(e); return; }
            String variant=bestVariant(playlist);
            if(variant!=null){
                mediaUrl=resolve(e.url,variant);
                playlist=fetchText(e,mediaUrl);
            }
        }
        if(playlist.contains("METHOD=SAMPLE-AES")||playlist.contains("KEYFORMAT=\"com.")){ downloadStream(e); return; }
        // pieces with their key (AES-128) and byte range
        List<String> all=new ArrayList<>();
        final java.util.Map<Integer,String> hlsKey=new java.util.concurrent.ConcurrentHashMap<>(), hlsIv=new java.util.concurrent.ConcurrentHashMap<>(), hlsRange=new java.util.concurrent.ConcurrentHashMap<>();
        String keyUri=null, keyIv=null; long seq=0, nextOff=0; String pendingRange=null;
        java.util.regex.Matcher ms=java.util.regex.Pattern.compile("#EXT-X-MEDIA-SEQUENCE:(\\d+)").matcher(playlist);
        if(ms.find()) seq=Long.parseLong(ms.group(1));
        for(String raw:playlist.split("\n")){
            String line=raw.trim();
            if(line.startsWith("#EXT-X-KEY:")){
                java.util.regex.Matcher m=java.util.regex.Pattern.compile("METHOD=([A-Z0-9-]+)").matcher(line);
                String method=m.find()?m.group(1):"NONE";
                if(method.equals("AES-128")){
                    java.util.regex.Matcher u=java.util.regex.Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                    keyUri=u.find()?resolve(mediaUrl,u.group(1)):null;
                    java.util.regex.Matcher iv=java.util.regex.Pattern.compile("IV=0[xX]([0-9a-fA-F]+)").matcher(line);
                    keyIv=iv.find()?iv.group(1):null;
                } else { keyUri=null; keyIv=null; }
            } else if(line.startsWith("#EXT-X-MAP:")){
                java.util.regex.Matcher m=java.util.regex.Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                if(m.find()){
                    int idx=all.size(); all.add(m.group(1));
                    java.util.regex.Matcher br=java.util.regex.Pattern.compile("BYTERANGE=\"(\\d+)(?:@(\\d+))?\"").matcher(line);
                    if(br.find()){ long len=Long.parseLong(br.group(1)), off=br.group(2)!=null?Long.parseLong(br.group(2)):0; hlsRange.put(idx,"bytes="+off+"-"+(off+len-1)); }
                }
            } else if(line.startsWith("#EXT-X-BYTERANGE:")){
                pendingRange=line.substring(17).trim();
            } else if(!line.isEmpty()&&!line.startsWith("#")){
                int idx=all.size(); all.add(line);
                if(pendingRange!=null){
                    String[] pr=pendingRange.split("@"); long len=Long.parseLong(pr[0].trim()), off=pr.length>1?Long.parseLong(pr[1].trim()):nextOff;
                    hlsRange.put(idx,"bytes="+off+"-"+(off+len-1)); nextOff=off+len; pendingRange=null;
                }
                if(keyUri!=null){ hlsKey.put(idx,keyUri); hlsIv.put(idx,keyIv!=null?keyIv:String.format(java.util.Locale.US,"%032x",seq)); }
                seq++;
            }
        }
        if(all.isEmpty()) throw new Exception("No segments found in this stream");
        e.segmentsTotal=all.size();
        if(e.segmentsDone<=0||fileLength(e)<0){ e.segmentsDone=0; }
        File partDir=new File(ctx.getCacheDir(),"rex-dl-parts/"+e.id);
        if(!partDir.exists()) partDir.mkdirs();
        e.raw=()->e.downloaded+e.batchBytes.get();
        try(Output out=openOutput(e)){
            if(e.segmentsDone==0){ out.channel.truncate(0); e.downloaded=0; }
            else e.downloaded=Math.max(0,out.channel.size());
            int i=e.segmentsDone;
            while(i<all.size()){
                if(e.pauseFlag||e.cancelFlag) break;
                int batchEnd=Math.min(all.size(),i+HLS_PARALLEL);
                e.batchBytes.set(0);
                final java.util.concurrent.atomic.AtomicReference<Throwable> failure=
                    new java.util.concurrent.atomic.AtomicReference<>();
                ExecutorService workers=Executors.newFixedThreadPool(HLS_PARALLEL);
                List<java.util.concurrent.Future<?>> futures=new ArrayList<>();
                for(int j=i;j<batchEnd;j++){
                    final int idx=j;
                    final String segUrl=resolve(mediaUrl,all.get(idx));
                    final File tmp=new File(partDir,"seg"+idx+".part");
                    futures.add(workers.submit(()->{
                        // a piece that breaks is tried again before the download stops
                        for(int attempt=0;attempt<5&&!e.pauseFlag&&!e.cancelFlag&&failure.get()==null;attempt++){
                            HttpURLConnection c=null; long got=0; boolean clean=false;
                            try{
                                if(attempt>0) Thread.sleep(700L*attempt);
                                c=open(e,segUrl,hlsRange.get(idx),true);
                                int code=c.getResponseCode();
                                if(code>=400) throw new Exception("HTTP "+code+" on a stream segment");
                                try(InputStream in=c.getInputStream(); FileOutputStream fos=new FileOutputStream(tmp)){
                                    byte[] buf=new byte[128*1024]; int n;
                                    while((n=in.read(buf))!=-1){
                                        if(e.pauseFlag||e.cancelFlag||failure.get()!=null) return null;
                                        fos.write(buf,0,n); got+=n;
                                        e.batchBytes.addAndGet(n); limit.take(n);
                                    }
                                    clean=true;
                                }
                                if(tmp.length()==0) throw new Exception("Empty stream segment");
                                if(hlsKey.containsKey(idx)) decryptPiece(e,tmp,hlsKey.get(idx),hlsIv.get(idx));
                                return null;
                            }catch(Throwable t){
                                e.batchBytes.addAndGet(-got);
                                if(attempt==4&&!e.pauseFlag&&!e.cancelFlag){ failure.compareAndSet(null,t); disconnect(e); }
                            } finally { if(clean) freeConn(e,c); else closeConn(e,c); }
                        }
                        return null;
                    }));
                }
                workers.shutdown();
                for(java.util.concurrent.Future<?> f:futures){
                    try{ f.get(); }catch(Throwable ignored){}
                }
                if(e.pauseFlag||e.cancelFlag||failure.get()!=null){
                    for(int j=i;j<batchEnd;j++)
                        try{ new File(partDir,"seg"+j+".part").delete(); }
                        catch(Throwable ignored){}
                    e.batchBytes.set(0);
                    if(failure.get()!=null&&!e.pauseFlag&&!e.cancelFlag){
                        Throwable t=failure.get();
                        throw t instanceof Exception?(Exception)t
                            :new Exception(String.valueOf(t));
                    }
                    break;
                }
                for(int j=i;j<batchEnd;j++){
                    File tmp=new File(partDir,"seg"+j+".part");
                    try(InputStream in=new FileInputStream(tmp)){
                        e.downloaded+=copyStream(in,out.channel,e.downloaded);
                    }
                    try{ tmp.delete(); }catch(Throwable ignored){}
                }
                i=batchEnd; e.segmentsDone=i; e.batchBytes.set(0);
                e.estTotal=e.downloaded*all.size()/i;
            }
            if(i>=all.size()) e.finished=true;
        } finally {
            try{ partDir.delete(); }catch(Throwable ignored){}
        }
    }
    /** Where a stream's parts wait until they are joined (kept for resume, removed when done or deleted). */
    // ---- watching a download that is not finished: what is saved comes from the phone, the rest from the net ----
    private static void keepList(File work,String n,String base,String text){
        try(FileOutputStream o=new FileOutputStream(new File(work,n+".list"))){ o.write((base+"\n"+text).getBytes(java.nio.charset.StandardCharsets.UTF_8)); }catch(Exception ignored){}
    }
    /** {address, text} of the saved list of parts ("v" picture, "a" separate sound), or null. */
    String[] savedList(Entry e,String n){
        File f=new File(workDir(e),n+".list"); if(!f.exists()) return null;
        try{ String s=new String(java.nio.file.Files.readAllBytes(f.toPath()),java.nio.charset.StandardCharsets.UTF_8); int i=s.indexOf('\n'); return new String[]{s.substring(0,i),s.substring(i+1)}; }catch(Exception x){ return null; }
    }
    boolean hasParts(Entry e){ return isHls(e.url)&&e.segmentsDone>0&&new File(workDir(e),"v.list").exists(); }
    private long savedFront(Entry e){ return e.contig>=0?e.contig:e.partProgress!=null&&!e.partProgress.isEmpty()?MultiPart.contigOf(e.partProgress):fileLength(e); }
    /** An unfinished video of which something can be watched from the phone. */
    boolean partly(Entry e){
        if(DONE.equals(e.status)||MISSING.equals(e.status)||CANCELLED.equals(e.status)||!e.stage.isEmpty()) return false;
        if(hasParts(e)) return true;
        return !isHls(e.url)&&!isDash(e.url)&&e.total>0&&e.segmentsTotal<=0&&savedFront(e)>1024*1024;
    }
    /** How much of it is saved from its start, 0 to 1. */
    double savedShare(Entry e){
        if(!partly(e)) return 0;
        return Math.min(1,hasParts(e)?e.segmentsDone/(double)Math.max(1,e.segmentsTotal):savedFront(e)/(double)e.total);
    }
    private final java.util.concurrent.ConcurrentHashMap<String,com.rex.iptv.web.core.Hls.Saver> playSavers=new java.util.concurrent.ConcurrentHashMap<>();
    /** One part for the player: the saved one, or read now (and kept for the download). */
    File partFor(Entry e,String n,boolean init,int i) throws Exception {
        File d=new File(workDir(e),n); d.mkdirs();
        com.rex.iptv.web.core.Hls H=com.rex.iptv.web.core.Hls.INSTANCE;
        String fn=init?H.initName(i):String.format(java.util.Locale.US,"%06d",i); File f=new File(d,fn);
        for(int k=0;k<20&&!(f.exists()&&f.length()>0)&&e.active()&&new File(d,fn+".part").exists();k++) Thread.sleep(200); // on its way already
        if(f.exists()&&f.length()>0) return f;
        String[] l=savedList(e,n); if(l==null) return null;
        com.rex.iptv.web.core.Hls.Media m=H.media(l[1],l[0]);
        String u,r,ku; byte[] iv;
        if(init){ com.rex.iptv.web.core.Hls.Init x=m.getInits().get(i); u=x.getUrl(); r=x.getRange(); ku=x.getKeyUrl(); iv=x.getIv(); }
        else { com.rex.iptv.web.core.Hls.Seg x=m.getSegs().get(i); u=x.getUrl(); r=x.getRange(); ku=x.getKeyUrl(); iv=x.getIv(); }
        com.rex.iptv.web.core.Hls.Saver s=playSavers.computeIfAbsent(e.id,z->new com.rex.iptv.web.core.Hls.Saver((url,range,to)->{
            HttpURLConnection c=open(e,url,range,true); boolean clean=false;
            try{ int code=c.getResponseCode(); if(code<200||code>=300) return code;
                try(InputStream in=c.getInputStream(); FileOutputStream o=new FileOutputStream(to)){ byte[] b=new byte[65536]; int q; while((q=in.read(b))!=-1) o.write(b,0,q); }
                clean=true; return code;
            } finally { if(clean) freeConn(e,c); else closeConn(e,c); }
        },1,2,()->false,b->kotlin.Unit.INSTANCE,500L));
        File t=new File(d,"play-"+fn+"-"+Thread.currentThread().getId());
        try{
            s.piece(u,r,t,ku,iv,init,2);
            if(!f.exists()) t.renameTo(f);
            return f.exists()?f:null;
        } finally { t.delete(); }
    }
    /** The rest of a one-file video from the net, from a place that is not saved. */
    HttpURLConnection openFrom(Entry e,long from,long to) throws Exception {
        HttpURLConnection c=open(e,e.url,"bytes="+from+"-"+(to>=0?String.valueOf(to):""),true);
        int code=c.getResponseCode(); if(code==206||(code==200&&from==0)) return c;
        closeConn(e,c); return null;
    }
    void doneWith(Entry e,HttpURLConnection c){ closeConn(e,c); }

    File workDir(Entry e){ return new File(ctx.getFilesDir(),"hls/"+e.id); }

    /** One HTTP read for the parts saver: same headers, cookies and referer as the page; stops at once on pause. */
    com.rex.iptv.web.core.Hls.Fetcher fetcher(Entry e){
        return (url,range,to)->{
            HttpURLConnection c=open(e,url,range,true); boolean clean=false;
            try{
                int code=c.getResponseCode();
                if(code<200||code>=300) return code;
                try(InputStream in=c.getInputStream(); FileOutputStream o=new FileOutputStream(to)){
                    byte[] buf=new byte[128*1024]; int n;
                    while((n=in.read(buf))!=-1){
                        if(e.pauseFlag||e.cancelFlag) throw new java.io.InterruptedIOException("stopped");
                        o.write(buf,0,n); e.batchBytes.addAndGet(n); limit.take(n);
                    }
                    clean=true;
                }
                return code;
            } finally { if(clean) freeConn(e,c); else closeConn(e,c); }
        };
    }

    /** The address without the app's own marks (#rexhls, #rexhls=720,2500000, #rexdash). */
    static String plainUrl(String u){ int i=u==null?-1:u.indexOf("#rex"); return i<0?u:u.substring(0,i); }
    /** The chosen quality in the address: {height, bandwidth}, zeros = the best. */
    static long[] wanted(String u){
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("#rexhls=(\\d+),(\\d+)").matcher(u==null?"":u);
        return m.find()?new long[]{Long.parseLong(m.group(1)),Long.parseLong(m.group(2))}:new long[]{0,0};
    }
    static String mark(String u){ int i=u==null?-1:u.indexOf("#rexhls"); return i<0?"#rexhls":u.substring(i); }

    /**
     * HLS ("videos in parts"): the chosen quality and its separate sound, ordinary AES-128 keys (also when
     * they change midway), byte ranges and fMP4. Several parts at a time, each tried again up to 5 times, parts
     * kept for resume, then joined into one MP4 by ffmpeg. An expired link is read again from the video's
     * page and the saved parts are kept. Protected (DRM) videos are refused.
     */
    private void downloadParts(Entry e) throws Exception {
        synchronized(e){ ensurePublicLocation(e); }
        int last=-1, stale=0; // a link may run out many times in a long video: only tries that bring nothing count
        for(;;){
            try{ saveHls(e); return; }
            catch(com.rex.iptv.web.core.Hls.ExpiredException x){
                if(e.pauseFlag||e.cancelFlag) return;
                int have=e.segmentsDone;
                stale=have>last?0:stale+1; last=Math.max(last,have);
                boolean near=e.segmentsTotal>0&&have*10>=e.segmentsTotal*9;
                // nearly all of it is here and a new link brought nothing more: the site does not have the rest
                if(near&&stale>0&&!e.lenient){ e.lenient=true; continue; }
                if(stale>0) Thread.sleep(1500L*stale);
                if(e.pauseFlag||e.cancelFlag) return;
                String old=e.url; e.oldUrl=near?old:null;
                if(stale>=3||!refreshLink(e,true)){
                    if(near&&!e.lenient){ e.url=old; e.lenient=true; continue; }
                    throw new Exception("The video link expired. Open the video again and download it from the player");
                }
                if(isDash(e.url)){ downloadStream(e); return; }
                if(!isHls(e.url)){ e.segmentsTotal=0; e.segmentsDone=0; downloadFile(e); return; }
            }
        }
    }
    /** One file from a website; when its link has expired, on with a fresh one from the page, as long as it moves. */
    private void downloadWebFile(Entry e) throws Exception {
        long last=-1; int stale=0;
        for(;;) try{ downloadFile(e); return; }
        catch(Exception x){
            String m=String.valueOf(x.getMessage());
            if(e.pauseFlag||e.cancelFlag||!m.matches("(?s).*HTTP (401|403|404|410)\\b.*")) throw x;
            stale=e.downloaded>last?0:stale+1; last=e.downloaded;
            if(stale>=2||!refreshLink(e,false)) throw x;
            if(isDash(e.url)){ downloadStream(e); return; }
            if(isHls(e.url)){ downloadParts(e); return; }
            long now=-1; try{ now=probeFileSize(e.url,e.userAgent); }catch(Exception ignored){}
            if(e.total<=0||now!=e.total){ deleteFile(e); e.uri=""; e.downloaded=0; e.total=0; e.partProgress=""; e.contig=-1; } // not the same file: from the start
        }
    }

    /** The site stopped serving the link (tokens): find a fresh one from the video's page. */
    boolean refreshLink(Entry e,boolean hls){
        String page=e.page.isEmpty()?e.referer:e.page;
        if(!e.web()||!com.rex.iptv.web.FreshLink.isPage(page)) return false;
        e.error="The link expired: getting a fresh one…"; changed();
        String fresh=null;
        try{ fresh=com.rex.iptv.web.FreshLink.find(ctx,page,hls); }catch(Throwable ignored){}
        e.error="";
        if(fresh==null||fresh.isEmpty()) return false;
        boolean list=isHls(fresh)||fresh.toLowerCase(java.util.Locale.ROOT).contains("m3u8");
        if(!hls||!list){ deleteTree(workDir(e)); e.segmentsDone=0; } // another kind of stream: its parts don't fit
        e.url=isDash(fresh)?fresh:list?fresh+mark(e.url):fresh;
        persist(true); changed();
        return true;
    }

    private void saveHls(Entry e) throws Exception {
        com.rex.iptv.web.core.Hls H=com.rex.iptv.web.core.Hls.INSTANCE;
        File work=workDir(e); work.mkdirs();
        String[] fin={plainUrl(e.url)}; long[] want=wanted(e.url); int height=0;
        String top=fetchText(e,fin);
        String vUrl=fin[0], aUrl=null, vText=top;
        if(H.isMaster(top)){
            com.rex.iptv.web.core.Hls.Master m=H.master(top,fin[0]);
            if(m.getDrm()) throw new com.rex.iptv.web.core.Hls.ProtectedException();
            kotlin.Pair<com.rex.iptv.web.core.Hls.Variant,String> pick=H.pick(m,(int)want[0],want[1]);
            if(pick==null) throw new Exception("No video found in this stream");
            height=pick.getFirst().getHeight(); vUrl=pick.getFirst().getUrl(); aUrl=pick.getSecond();
            String[] vf={vUrl}; vText=fetchText(e,vf); vUrl=vf[0];
        }
        com.rex.iptv.web.core.Hls.Media v=H.media(vText,vUrl), a=null;
        String aText=null;
        if(aUrl!=null){ String[] af={aUrl}; aText=fetchText(e,af); aUrl=af[0]; a=H.media(aText,aUrl); }
        if(v.getDrm()||(a!=null&&a.getDrm())) throw new com.rex.iptv.web.core.Hls.ProtectedException();
        if(v.getSegs().isEmpty()) throw new Exception("No parts found in this stream");
        // saved parts are kept only when this is still the same video in the same quality
        String sig=H.signature(v,a,height); File sf=new File(work,"sig");
        String had=null; try{ if(sf.exists()) had=new String(java.nio.file.Files.readAllBytes(sf.toPath()),java.nio.charset.StandardCharsets.UTF_8); }catch(Exception ignored){}
        if(!sig.equals(had)&&had!=null&&e.oldUrl!=null){ // the new link is another cut of the video: the nearly finished one is not thrown away
            e.url=e.oldUrl; e.oldUrl=null; e.lenient=true; saveHls(e); return; }
        if(!sig.equals(had)){ deleteTree(work); work.mkdirs(); try(FileOutputStream o=new FileOutputStream(sf)){ o.write(sig.getBytes(java.nio.charset.StandardCharsets.UTF_8)); } }
        keepList(work,"v",vUrl,vText); if(a!=null) keepList(work,"a",aUrl,aText);
        final int[] cnt={v.getSegs().size(),a==null?0:a.getSegs().size()};
        e.segmentsTotal=cnt[0]+cnt[1];
        final File vd=new File(work,"v"), ad=new File(work,"a");
        final java.util.concurrent.atomic.AtomicInteger vDone=new java.util.concurrent.atomic.AtomicInteger(), aDone=new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicLong vGot=new java.util.concurrent.atomic.AtomicLong(partsSize(vd)), aGot=new java.util.concurrent.atomic.AtomicLong(partsSize(ad));
        final long soundGuess=(long)(v.getDurationSec()*16000); // 128 kbit/s until its first parts are here
        e.batchBytes.set(0); e.raw=e.batchBytes::get;
        // bytes, parts and the size worked out from the parts saved so far
        e.live=()->{
            int vn=cnt[0], an=cnt[1], vk=vDone.get(), ak=aDone.get(); long vb=vGot.get(), ab=aGot.get();
            e.segmentsDone=Math.min(vn+an,vk+ak);
            if(vk>0) e.estTotal=vb*vn/vk+(an==0?0:ak>0?ab*an/ak:soundGuess);
            return vb+ab;
        };
        e.total=0;
        try{
            final int par=Math.max(1,threads());
            com.rex.iptv.web.core.Hls.Saver vs=new com.rex.iptv.web.core.Hls.Saver(fetcher(e),par,5,()->e.pauseFlag||e.cancelFlag,b->{ vGot.addAndGet(b); return kotlin.Unit.INSTANCE; },700L);
            com.rex.iptv.web.core.Hls.Saver as=a==null?null:new com.rex.iptv.web.core.Hls.Saver(fetcher(e),par,5,()->e.pauseFlag||e.cancelFlag,b->{ aGot.addAndGet(b); return kotlin.Unit.INSTANCE; },700L);
            vs.lenient=e.lenient; if(as!=null) as.lenient=e.lenient;
            vs.save(v,vd,vDone);
            if(as!=null&&!e.pauseFlag&&!e.cancelFlag) as.save(a,ad,aDone);
            // no end mark: the site may still be adding parts while the video is watched
            for(int idle=0;!v.getEnded()&&idle<3&&!e.pauseFlag&&!e.cancelFlag;){
                double sd=v.getSegs().get(v.getSegs().size()-1).getDur();
                for(long w=(long)(Math.max(2,Math.min(6,sd))*1000);w>0&&!e.pauseFlag&&!e.cancelFlag;w-=250) Thread.sleep(250);
                if(e.pauseFlag||e.cancelFlag) break;
                String[] vf={vUrl}; String nt=fetchText(e,vf); com.rex.iptv.web.core.Hls.Media nv=H.media(nt,vf[0]);
                if(!H.sameStart(v,nv)) break; // a real live channel: what was there is saved
                boolean more=H.grown(v,nv);
                if(!more&&!nv.getEnded()){ idle++; continue; }
                keepList(work,"v",vf[0],nt); v=nv; idle=0; cnt[0]=v.getSegs().size();
                if(a!=null){ String[] af={aUrl}; com.rex.iptv.web.core.Hls.Media na=H.media(fetchText(e,af),af[0]); if(H.grown(a,na)){ a=na; cnt[1]=a.getSegs().size(); } }
                e.segmentsTotal=cnt[0]+cnt[1];
                if(more){ vDone.set(0); vs.save(v,vd,vDone); if(as!=null&&!e.pauseFlag&&!e.cancelFlag){ aDone.set(0); as.save(a,ad,aDone); } }
            }
            e.missing=vs.getMissing().get()+(as==null?0:as.getMissing().get());
        } finally { java.util.function.LongSupplier l=e.live; if(l!=null) e.downloaded=l.getAsLong(); e.live=null; e.raw=null; }
        if((e.pauseFlag||e.cancelFlag)&&vDone.get()+aDone.get()+e.missing<cnt[0]+cnt[1]) return;
        if(e.cancelFlag) return;
        e.segmentsDone=e.segmentsTotal;
        // join the parts into one MP4 (picture + sound), without re-encoding
        needRoom(e.downloaded*2,e);
        e.stage="Joining the parts"; e.stagePct=-1; e.speedBps=0; e.etaSec=-1; changed();
        final double secs=v.getDurationSec();
        File out=new File(work,"out.mp4"); out.delete();
        File vIn=H.joinInput(vd,v,work,"v"), aIn=a==null?null:H.joinInput(ad,a,work,"a");
        boolean ok=ffmpeg(ctx,H.joinArgs(vIn,aIn,out,false),null,0,secs,p->stage(e,p))&&out.length()>1000;
        if(!ok){ out.delete(); ok=ffmpeg(ctx,H.joinArgs(vIn,aIn,out,true),null,0,secs,p->stage(e,p))&&out.length()>1000; } // sound MP4 can't hold: only the sound becomes AAC
        String ext="mp4";
        if(!ok){
            if(a!=null) throw new Exception("The parts could not be joined");
            out.delete(); H.concat(vd,v,out); ext=v.getMapUrl()!=null?"mp4":"ts"; // no ffmpeg: parts back to back
        }
        // the parts are in the joined file now: their space is free for the copy into Download
        deleteTree(vd); deleteTree(ad); for(File x:java.util.Objects.requireNonNull(work.listFiles())) if(!x.equals(out)&&!x.equals(sf)) x.delete();
        try(Output o=openOutput(e); InputStream in=new FileInputStream(out)){
            o.channel.truncate(0);
            e.downloaded=copyStream(in,o.channel,0);
        }
        e.total=e.downloaded; e.error=""; e.stage=""; e.finished=true;
        String fx=FileNames.ext(e.fileName);
        if(!ext.equalsIgnoreCase(fx)) renameEntry(e,(fx.isEmpty()?e.fileName:e.fileName.substring(0,e.fileName.length()-fx.length()-1))+"."+ext);
        deleteTree(work);
    }

    /** Bytes of the finished parts in a folder. */
    static long partsSize(File d){ long t=0; File[] k=d.listFiles(); if(k!=null) for(File x:k) if(!x.getName().endsWith(".part")&&!x.getName().endsWith(".part2")) t+=x.length(); return t; }
    static long treeSize(File f){ if(f.isFile()) return f.length(); long t=0; File[] k=f.listFiles(); if(k!=null) for(File x:k) t+=treeSize(x); return t; }

    /** ffmpeg (shipped with the downloader) with the given arguments; true when it finished well. */
    static boolean ffmpeg(Context c,List<String> args){ return ffmpeg(c,args,null,0,0,null); }
    /** pipe: fed to its input (len = its size). Percent comes from the pipe, or from ffmpeg's clock against secs (0 = its own "Duration"). */
    static boolean ffmpeg(Context c,List<String> args,Uri pipe,long len,double secs,java.util.function.IntConsumer pct){
        try{
            Ytdl.init(c);
            File bin=new File(c.getApplicationInfo().nativeLibraryDir,"libffmpeg.so"); if(!bin.exists()) return false;
            File pk=new File(c.getNoBackupFilesDir(),"youtubedl-android/packages");
            List<String> cmd=new ArrayList<>(java.util.Arrays.asList(bin.getAbsolutePath(),"-hide_banner","-y")); if(pipe==null) cmd.add("-nostdin"); cmd.addAll(args);
            ProcessBuilder pb=new ProcessBuilder(cmd); pb.redirectErrorStream(true);
            pb.environment().put("LD_LIBRARY_PATH",new File(pk,"python/usr/lib").getAbsolutePath()+":"+new File(pk,"ffmpeg/usr/lib").getAbsolutePath());
            Process p=pb.start();
            Thread read=new Thread(()->{
                double all=secs; StringBuilder line=new StringBuilder();
                try(InputStream es=p.getInputStream()){ byte[] b=new byte[8192]; int n;
                    while((n=es.read(b))>0) for(int i=0;i<n;i++){ char ch=(char)b[i];
                        if(ch!='\r'&&ch!='\n'){ if(line.length()<400) line.append(ch); continue; }
                        String s=line.toString(); line.setLength(0);
                        if(all<=0&&s.contains("Duration:")) all=clockIn(s,"Duration:");
                        double at=s.contains("time=")?clockIn(s,"time="):-1;
                        if(pct!=null&&pipe==null&&all>0&&at>=0) pct.accept((int)Math.min(99,at*100/all));
                    } }catch(Throwable ignored){}
            },"rex-ffmpeg-out"); read.start();
            if(pipe!=null) try(InputStream i=c.getContentResolver().openInputStream(pipe); java.io.OutputStream o=p.getOutputStream()){
                byte[] b=new byte[256*1024]; int n; long fed=0;
                while((n=i.read(b))>0){ o.write(b,0,n); fed+=n; if(pct!=null&&len>0) pct.accept((int)Math.min(99,fed*100/len)); }
            }catch(Throwable ignored){}
            if(!p.waitFor(60,java.util.concurrent.TimeUnit.MINUTES)){ p.destroy(); return false; }
            read.join(2000);
            return p.exitValue()==0;
        }catch(Throwable t){ return false; }
    }
    /** "…time=00:01:02.50…" → 62.5; -1 when it is not there. */
    static double clockIn(String s,String after){
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("(\\d+):(\\d\\d):(\\d\\d(?:\\.\\d+)?)").matcher(s);
        int at=s.indexOf(after); if(at<0||!m.find(at)||m.start()>at+after.length()+2) return -1;
        return Integer.parseInt(m.group(1))*3600+Integer.parseInt(m.group(2))*60+Double.parseDouble(m.group(3));
    }

    /** Playlist text; [url] gets the address it ended at (redirects), so relative parts resolve right. */
    private String fetchText(Entry e,String[] url) throws Exception {
        HttpURLConnection c=open(e,url[0],null,false);
        try{
            int code=c.getResponseCode();
            if(code==401||code==403||code==410) throw new com.rex.iptv.web.core.Hls.ExpiredException(code);
            if(code>=400) throw new Exception("HTTP "+code+" for the video list");
            url[0]=c.getURL().toString();
            try(InputStream in=Core.bodyStream(c)){
                java.io.ByteArrayOutputStream bos=new java.io.ByteArrayOutputStream();
                byte[] buf=new byte[32768]; int n;
                while((n=in.read(buf))!=-1){ bos.write(buf,0,n); if(bos.size()>16*1024*1024) throw new Exception("Playlist is too large"); }
                String t=new String(bos.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);
                if(!com.rex.iptv.web.core.Hls.INSTANCE.isList(t)) throw new com.rex.iptv.web.core.Hls.ExpiredException(0); // an error page in its place
                return t;
            }
        } finally { closeConn(e,c); }
    }
    private String fetchText(Entry e,String url) throws Exception {
        HttpURLConnection c=open(e,url,null,false);
        try(InputStream in=Core.bodyStream(c)){
            java.io.ByteArrayOutputStream bos=new java.io.ByteArrayOutputStream();
            byte[] buf=new byte[32768]; int n;
            while((n=in.read(buf))!=-1){
                bos.write(buf,0,n);
                if(bos.size()>16*1024*1024) throw new Exception("Playlist is too large");
            }
            return new String(bos.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);
        } finally { closeConn(e,c); }
    }
    static String bestVariant(String playlist){
        String best=null; long bestBw=-1; long pendingBw=0;
        for(String raw:playlist.split("\n")){
            String line=raw.trim();
            if(line.startsWith("#EXT-X-STREAM-INF")){
                java.util.regex.Matcher m=java.util.regex.Pattern
                    .compile("BANDWIDTH=(\\d+)").matcher(line);
                pendingBw=m.find()?Long.parseLong(m.group(1)):0;
            } else if(!line.isEmpty()&&!line.startsWith("#")){
                if(pendingBw>=bestBw){ bestBw=pendingBw; best=line; }
                pendingBw=0;
            }
        }
        return best;
    }
    static String resolve(String base,String ref){
        try{ return new URL(new URL(base),ref).toString(); }
        catch(Exception e){ return ref; }
    }
    final java.util.Map<String,byte[]> keyCache=new java.util.concurrent.ConcurrentHashMap<>();
    /** AES-128 HLS: each piece is decrypted with its key and IV after it is downloaded. */
    void decryptPiece(Entry e,File f,String keyUrl,String ivHex) throws Exception {
        byte[] key=keyCache.get(keyUrl);
        if(key==null){
            HttpURLConnection c=open(e,keyUrl,null,true);
            try(InputStream in=c.getInputStream()){ java.io.ByteArrayOutputStream bo=new java.io.ByteArrayOutputStream(); byte[] b=new byte[64]; int n; while((n=in.read(b))>0) bo.write(b,0,n); key=bo.toByteArray(); }
            finally{ closeConn(e,c); }
            if(key.length!=16) throw new Exception("This stream's key could not be read");
            keyCache.put(keyUrl,key);
        }
        String h=ivHex.length()>32?ivHex.substring(ivHex.length()-32):String.format("%32s",ivHex).replace(' ','0');
        byte[] iv=new byte[16]; for(int i=0;i<16;i++) iv[i]=(byte)Integer.parseInt(h.substring(i*2,i*2+2),16);
        javax.crypto.Cipher ci=javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
        ci.init(javax.crypto.Cipher.DECRYPT_MODE,new javax.crypto.spec.SecretKeySpec(key,"AES"),new javax.crypto.spec.IvParameterSpec(iv));
        byte[] data=java.nio.file.Files.readAllBytes(f.toPath());
        byte[] plain=ci.doFinal(data);
        try(FileOutputStream o=new FileOutputStream(f)){ o.write(plain); }
    }
    /**
     * DASH (separate picture and sound) and other kinds: yt-dlp saves the parts and ffmpeg joins them into
     * one MP4. Protected (DRM) streams are refused.
     */
    private void downloadStream(Entry e) throws Exception {
        synchronized(e){ ensurePublicLocation(e); }
        File work=workDir(e); work.mkdirs();
        String src=plainUrl(e.url);
        e.segmentsTotal=100; e.total=0;
        com.rex.iptv.web.YtDlp.Progress tell=ytProgress(e);
        File got;
        try{
            got=com.rex.iptv.web.YtDlp.save(ctx,src,e.referer,e.userAgent,work,threads(),limit.perSec,()->e.pauseFlag||e.cancelFlag,tell);
        }catch(com.rex.iptv.web.core.Hls.ExpiredException x){
            if(e.pauseFlag||e.cancelFlag) return;
            if(!refreshLink(e,false)) throw new Exception("The video link expired. Open the video again and download it from the player");
            got=com.rex.iptv.web.YtDlp.save(ctx,plainUrl(e.url),e.referer,e.userAgent,work,threads(),limit.perSec,()->e.pauseFlag||e.cancelFlag,tell);
        }catch(Exception x){ if(e.pauseFlag||e.cancelFlag) return; throw x; }
        if(e.pauseFlag||e.cancelFlag) return;
        try(Output o=openOutput(e); InputStream in=new FileInputStream(got)){
            o.channel.truncate(0);
            e.downloaded=copyStream(in,o.channel,0);
        }
        e.total=e.downloaded; e.segmentsDone=100; e.finished=true;
        String ext=FileNames.ext(got.getName()), fx=FileNames.ext(e.fileName);
        if(!ext.isEmpty()&&!ext.equalsIgnoreCase(fx)) renameEntry(e,(fx.isEmpty()?e.fileName:e.fileName.substring(0,e.fileName.length()-fx.length()-1))+"."+ext);
        deleteTree(work);
    }
    /** yt-dlp's own numbers. It saves the picture, then the sound: both make one bar. */
    private com.rex.iptv.web.YtDlp.Progress ytProgress(Entry e){
        final long[] st={0,0,0}; final float[] last={0}; // bytes of the files before, size of this one, files done
        return (p,eta,line)->{
            if(p<0) return;
            if(p+30<last[0]){ st[0]+=st[1]; st[1]=0; st[2]++; }
            last[0]=p;
            long size=sizeIn(line,"of"); if(size>0) st[1]=size;
            double sp=sizeIn(line,"at");
            e.downloaded=st[0]+(long)(st[1]*p/100); e.estTotal=st[0]+st[1];
            e.speedBps=sp>0?sp:0; e.etaSec=eta>0?eta:-1;
            e.segmentsDone=(int)Math.max(0,Math.min(100,st[2]==0?p*0.92:92+p*0.08));
        };
    }
    /** "[download] 12% of ~ 45.60MiB at 2.10MiB/s": the size after "of" or "at", in bytes. */
    static long sizeIn(String line,String word){
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("\\b"+word+"\\s+~?\\s*([\\d.]+)\\s*([KMGT]?)i?B").matcher(line==null?"":line);
        if(!m.find()) return 0;
        try{ return (long)(Double.parseDouble(m.group(1))*(1L<<(10*" KMGT".indexOf(m.group(2).isEmpty()?" ":m.group(2))))); }catch(Exception x){ return 0; }
    }
    /** HLS master list: each quality (address, "1080p  •  4.5 Mbps", sort key, address for the downloader,
     *  "1" when its sound is a list of its own), best first. Empty if not a master. */
    public static java.util.List<String[]> hlsVariants(String u,String ref,String ua){
        java.util.List<String[]> out=new java.util.ArrayList<>();
        try{
            java.net.HttpURLConnection c=Core.openFollowingRedirects(u,ua,x->{ if(ref!=null&&!ref.isEmpty()) x.setRequestProperty("Referer",ref); });
            String text;
            try(java.io.InputStream in=Core.bodyStream(c)){
                java.io.ByteArrayOutputStream bo=new java.io.ByteArrayOutputStream(); byte[] b=new byte[8192]; int n;
                while((n=in.read(b))!=-1&&bo.size()<2_000_000) bo.write(b,0,n);
                text=bo.toString("UTF-8");
            }
            String base=c.getURL().toString();
            String[] lines=text.split("\r?\n");
            java.util.regex.Pattern res=java.util.regex.Pattern.compile("RESOLUTION=(\\d+)x(\\d+)"), bw=java.util.regex.Pattern.compile("(?:^|[:,])BANDWIDTH=(\\d+)"),
                au=java.util.regex.Pattern.compile("[:,]AUDIO=\"([^\"]*)\"");
            java.util.Set<String> ownSound=new java.util.HashSet<>(); // sound groups with a list of their own
            for(String x:lines) if(x.startsWith("#EXT-X-MEDIA")&&x.contains("TYPE=AUDIO")&&x.contains("URI=")){
                java.util.regex.Matcher g=java.util.regex.Pattern.compile("GROUP-ID=\"([^\"]*)\"").matcher(x); ownSound.add(g.find()?g.group(1):""); }
            for(int i=0;i<lines.length;i++){
                if(!lines[i].startsWith("#EXT-X-STREAM-INF")) continue;
                String next=i+1<lines.length?lines[i+1].trim():"";
                if(next.isEmpty()||next.startsWith("#")) continue;
                java.util.regex.Matcher m=res.matcher(lines[i]); java.util.regex.Matcher b=bw.matcher(lines[i]);
                int h=m.find()?Integer.parseInt(m.group(2)):0;
                long bps=b.find()?Long.parseLong(b.group(1)):0;
                String full=new java.net.URL(new java.net.URL(base),next).toString();
                String label=(h>0?h+"p":"Stream")+(bps>0?String.format(java.util.Locale.US,"  •  %.1f Mbps",bps/1e6):"");
                java.util.regex.Matcher am=au.matcher(lines[i]);
                out.add(new String[]{full,label,String.valueOf(h*100000L+bps/1000),plainUrl(u)+"#rexhls="+h+","+bps,am.find()&&ownSound.contains(am.group(1))?"1":"0"});
            }
            out.sort((a,bb)->Long.compare(Long.parseLong(bb[2]),Long.parseLong(a[2])));
        }catch(Exception ignored){}
        return out;
    }
    static boolean isDash(String url){ return url!=null&&(url.contains("#rexdash")||url.toLowerCase(java.util.Locale.ROOT).split("[?#]")[0].endsWith(".mpd")); }
    static boolean isHls(String url){
        if(url==null) return false;
        if(url.contains("#rexhls")||url.endsWith("#m3u8")) return true;
        String low=url.toLowerCase(java.util.Locale.ROOT);
        int q=low.indexOf('?'); if(q>=0) low=low.substring(0,q);
        return low.endsWith(".m3u8");
    }
    /** "TikTok+-+Videos%2C+Shop" → "TikTok - Videos, Shop" */
    static String cleanTitle(String t){
        String s=t==null?"":t.trim();
        if(s.matches(".*%[0-9A-Fa-f]{2}.*")||(s.contains("+")&&!s.contains(" "))){
            try{ s=java.net.URLDecoder.decode(s.replace("+","%2B").replaceAll("%2B(?=[^%]|$)","+"),"UTF-8"); }catch(Exception ignored){}
            if(!s.contains(" ")) s=s.replace('+',' ');
        }
        return s.isEmpty()?"Video":s;
    }
    /** File ending for a video download: its own if it is a video type, else mp4 (ts for HLS). */
    static String videoExt(String url){
        String x=extensionOf(url);
        return x.matches("mp4|mkv|ts|webm|avi|mov|m4v|3gp|3g2|flv|f4v|wmv|asf|mpg|mpeg|m2ts|mts|vob|ogv|rm|rmvb|divx")?x:"mp4";
    }
    static String extensionOf(String url){
        if(isDash(url)) return "mp4";
        if(isHls(url)) return "ts";
        if(url!=null){
            String low=url.toLowerCase(java.util.Locale.ROOT);
            int q=low.indexOf('?'); if(q>=0) low=low.substring(0,q);
            int dot=low.lastIndexOf('.'), slash=low.lastIndexOf('/');
            if(dot>slash&&dot>0){
                String ext=low.substring(dot+1);
                if(ext.matches("[a-z0-9]{2,5}")) return ext;
            }
        }
        return "mp4";
    }
    static String sanitizeFileName(String title){
        String s=title==null?"Video":title.trim()
            .replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]"," ")
            .replaceAll("\\s+"," ").trim();
        if(s.isEmpty()) s="Video";
        if(s.length()>90) s=s.substring(0,90).trim();
        return s;
    }
    private String uniqueFileName(String title,String ext){
        String base=sanitizeFileName(title);
        String name=base+"."+ext;
        int i=2;
        synchronized(this){
            java.util.Set<String> used=new java.util.HashSet<>();
            for(Entry e:entries) used.add(e.fileName.toLowerCase(java.util.Locale.ROOT));
            while(used.contains(name.toLowerCase(java.util.Locale.ROOT))||publicNameExists(name))
                name=base+" ("+(i++)+")."+ext;
        }
        return name;
    }
    boolean publicNameExists(String name){
        try{
            if(Build.VERSION.SDK_INT>=29){
                try(Cursor c=ctx.getContentResolver().query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        new String[]{MediaStore.Downloads._ID},
                        MediaStore.Downloads.DISPLAY_NAME+"=? AND "
                            +MediaStore.Downloads.RELATIVE_PATH+" LIKE ?",
                        new String[]{name,"%"+PUBLIC_FOLDER+"%"},null)){
                    return c!=null&&c.moveToFirst();
                }
            }
            return new File(downloadDir(),name).exists();
        }catch(Throwable t){ return false; }
    }
    public static String formatSpeed(double bps){
        if(bps<=0) return "";
        if(bps<1024) return String.format(java.util.Locale.US,"%.0f B/s",bps);
        if(bps<1024*1024) return String.format(java.util.Locale.US,"%.1f kB/s",bps/1024);
        return String.format(java.util.Locale.US,"%.1f MB/s",bps/(1024*1024));
    }
    /** 75 → "1:15", 3700 → "1:01:40". */
    static String clock(long sec){ return sec>=3600?String.format(java.util.Locale.US,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60):String.format(java.util.Locale.US,"%d:%02d",sec/60,sec%60); }
    /** "12.3 MB of 45.6 MB"; "~" when the full size is worked out from the parts so far. */
    public static String sizeText(Entry e){
        String have=Core.formatFileSize(e.downloaded);
        if(DONE.equals(e.status)) return e.total>0?Core.formatFileSize(e.total):"";
        if(e.total>0) return have+" of "+Core.formatFileSize(e.total);
        if(e.estTotal>0) return have+" of ~"+Core.formatFileSize(Math.max(e.estTotal,e.downloaded));
        return e.downloaded>0?have:"";
    }
    /** What a download is doing, in a few words: time left, the step after it, or why it stopped. */
    public static String stateText(Entry e){
        if(!e.stage.isEmpty()) return e.stage+(e.stagePct>=0?" · "+e.stagePct+"%":"…");
        switch(e.status){
            case DOWNLOADING: return e.error!=null&&e.error.startsWith("The link expired")?e.error:e.etaSec>=0?clock(e.etaSec)+" left":e.speedBps>1?"Working out the time…":"Connecting…";
            case QUEUED: return "Waiting for its turn";
            case WAITING: return "Waiting for Wi-Fi";
            case PAUSED: return "Paused";
            case CANCELLED: return "Stopped";
            case FAILED: return (e.error==null||e.error.isEmpty()?"Failed":e.error)+(e.autoTries>0&&e.autoTries<AUTO_TRIES&&!e.noRetry?" · trying again soon":"");
            case MISSING: return "The file is not on this phone. Tap to download it again";
            case DONE: return e.error==null?"":e.error;
            default: return e.status;
        }
    }
    public static String partsText(Entry e){ return e.segmentsTotal>0&&!isDash(e.url)&&!DONE.equals(e.status)?"Part "+e.segmentsDone+" of "+e.segmentsTotal:""; }
    public static String statusLabel(Entry e){
        if(DOWNLOADING.equals(e.status)&&e.stage.isEmpty()&&e.total<=0&&e.downloaded<=0) return "Downloading";
        StringBuilder b=new StringBuilder();
        String x=FileNames.ext(e.fileName);
        String[] p=DONE.equals(e.status)?new String[]{e.stage.isEmpty()?"Downloaded":"",sizeText(e),x.toUpperCase(java.util.Locale.US),stateText(e)}
            :MISSING.equals(e.status)?new String[]{stateText(e)}
            :new String[]{e.percent()>0?e.percent()+"%":"",sizeText(e),DOWNLOADING.equals(e.status)?formatSpeed(e.speedBps):"",stateText(e)};
        for(String t:p) if(t!=null&&!t.isEmpty()) b.append(b.length()>0?" · ":"").append(t);
        return b.toString();
    }

    /** The list for a backup (the files stay in Download/ReXIPTV). */
    JSONArray exportList(){ JSONArray a=new JSONArray(); synchronized(this){ for(Entry e:entries) try{ a.put(e.toJson()); }catch(Throwable ignored){} } return a; }
    /** From a backup: what is not in the list yet. Nothing starts by itself. */
    void importList(JSONArray a){
        for(int i=0;i<a.length();i++) try{
            Entry e=Entry.fromJson(a.getJSONObject(i));
            if(e.id.isEmpty()||(e.url.isEmpty()&&!e.key.startsWith("local:"))||byId(e.id)!=null||(!e.key.isEmpty()&&byKey(e.key)!=null)) continue;
            if(!sameFile(e)) e.uri=""; // on another phone this number can be somebody else's file
            boolean here=fileLength(e)>=0;
            if(DONE.equals(e.status)||MISSING.equals(e.status)) e.status=here?DONE:MISSING;
            else { e.status=PAUSED; if(!here){ e.downloaded=0; e.partProgress=""; e.contig=-1; e.segmentsDone=0; } }
            e.error="";
            synchronized(this){ int at=0; while(at<entries.size()&&entries.get(at).createdAt>e.createdAt) at++; entries.add(at,e); }
        }catch(Throwable ignored){}
        persist(true); changed();
    }
    private boolean sameFile(Entry e){
        if(e.uri==null||!e.uri.startsWith("content://")) return true;
        try(Cursor c=ctx.getContentResolver().query(Uri.parse(e.uri),new String[]{"_display_name"},null,null,null)){ return c!=null&&c.moveToFirst()&&e.fileName.equals(c.getString(0)); }catch(Throwable t){ return false; }
    }
    private void persist(boolean force){
        long now=System.currentTimeMillis();
        if(!force&&now-lastPersist<4000) return;
        lastPersist=now;
        try{
            JSONArray a=new JSONArray();
            synchronized(this){ for(Entry e:entries) a.put(e.toJson()); }
            store.putSecret("downloads",a.toString());
        }catch(Throwable ignored){}
    }
    private void changed(){
        for(Listener l:listeners){ try{ l.onDownloadsChanged(); }catch(Throwable ignored){} }
    }
    public synchronized boolean hasActive(){
        for(Entry e:entries) if(e.active()||!e.stage.isEmpty()) return true;
        return false;
    }
    private void startService(){
        try{
            Intent i=new Intent(ctx,DownloadService.class);
            if(Build.VERSION.SDK_INT>=26) ctx.startForegroundService(i);
            else ctx.startService(i);
        }catch(Throwable ignored){ /* downloads still run in-process */ }
    }
    void updateNotification(){
        long now=System.currentTimeMillis();
        if(now-lastNotify<700&&hasActive()) return;
        lastNotify=now;
        try{
            NotificationManager nm=(NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if(nm==null) return;
            if(!hasActive()){
                // a service that is still starting ends itself in onStartCommand: stopping it now would close the app
                if(DownloadService.up){ nm.cancel(DownloadService.NOTIF_ID);
                    try{ ctx.stopService(new Intent(ctx,DownloadService.class)); }catch(Throwable ignored){} }
                return;
            }
            nm.notify(DownloadService.NOTIF_ID,buildNotification(ctx));
        }catch(Throwable ignored){}
    }
    Notification buildNotification(Context c){
        ensureChannel(c);
        Entry cur=null; int active=0;
        synchronized(this){
            for(Entry e:entries) if(e.active()||!e.stage.isEmpty()){ active++; if(cur==null||(DOWNLOADING.equals(e.status)&&!DOWNLOADING.equals(cur.status))) cur=e; }
        }
        String title=cur==null?"ReX IPTV downloads":cur.title;
        String text=cur==null?"":(cur.stage.isEmpty()?cur.percent()+"%  •  "+sizeText(cur):"")
            +(cur.speedBps>0&&cur.stage.isEmpty()?"  •  "+formatSpeed(cur.speedBps):"")
            +(cur.stage.isEmpty()?"  •  ":"")+stateText(cur)
            +(active>1?"  •  +"+(active-1)+" more":"");
        Intent open=new Intent(c,MainActivity.class);
        open.putExtra("openDownloads",true);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi=PendingIntent.getActivity(c,7,open,
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b=Build.VERSION.SDK_INT>=26
            ?new Notification.Builder(c,DownloadService.CHANNEL)
            :new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(pi).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100,cur==null?0:cur.stage.isEmpty()?cur.percent():Math.max(0,cur.stagePct),cur!=null&&(cur.stage.isEmpty()?cur.total<=0&&cur.segmentsTotal<=0:cur.stagePct<0));
        if(cur!=null&&cur.stage.isEmpty()){
            b.addAction(action(c,"Pause","pause",cur.id,11));
            b.addAction(action(c,"Cancel","cancel",cur.id,12));
        }
        return b.build();
    }
    /** "Downloaded" notification: tap it (or Play) and the video plays. */
    void notifyDone(Entry e){
        try{
            NotificationManager nm=(NotificationManager)ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if(nm==null) return;
            ensureChannel(ctx);
            int nid=4000+(e.id.hashCode()&0xFFF);
            Intent play=new Intent(ctx,MainActivity.class);
            play.putExtra("playDownload",e.id);
            play.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi=PendingIntent.getActivity(ctx,nid,play,
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b=Build.VERSION.SDK_INT>=26
                ?new Notification.Builder(ctx,DownloadService.CHANNEL)
                :new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_download).setContentTitle("Downloaded")
                .setContentText(e.title).setContentIntent(pi).setAutoCancel(true)
                .addAction(new Notification.Action.Builder(R.drawable.ic_play,"Play",pi).build());
            nm.notify(nid,b.build());
        }catch(Throwable ignored){}
    }
    private Notification.Action action(Context c,String label,String act,String id,int req){
        Intent i=new Intent(c,DownloadService.class);
        i.setAction("com.rex.iptv.DOWNLOAD_"+act.toUpperCase(java.util.Locale.ROOT));
        i.putExtra("id",id);
        PendingIntent pi=PendingIntent.getService(c,req,i,
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(R.drawable.ic_download,label,pi).build();
    }
    static void ensureChannel(Context c){
        if(Build.VERSION.SDK_INT<26) return;
        try{
            NotificationManager nm=(NotificationManager)
                c.getSystemService(Context.NOTIFICATION_SERVICE);
            if(nm!=null&&nm.getNotificationChannel(DownloadService.CHANNEL)==null)
                nm.createNotificationChannel(new NotificationChannel(
                    DownloadService.CHANNEL,"Downloads",NotificationManager.IMPORTANCE_LOW));
        }catch(Throwable ignored){}
    }

    /** Foreground service so downloads keep running with progress while
        the app is in the background. */
    public static class DownloadService extends Service {
        static final String CHANNEL="rex_downloads";
        static final int NOTIF_ID=4711;
        @Override public IBinder onBind(Intent i){ return null; }
        static volatile boolean up=false;
        @Override public void onDestroy(){
            up=false;
            try{ stopForeground(STOP_FOREGROUND_REMOVE); }catch(Throwable ignored){}
            super.onDestroy();
        }
        @Override public int onStartCommand(Intent intent,int flags,int startId){
            Downloads d=Downloads.get(this);
            String act=intent==null?null:intent.getAction();
            String id=intent==null?null:intent.getStringExtra("id");
            if(act!=null&&id!=null){
                if(act.endsWith("_PAUSE")) d.pause(id);
                else if(act.endsWith("_CANCEL")) d.cancel(id);
                else if(act.endsWith("_RESUME")) d.resume(id);
            }
            try{
                ensureChannel(this);
                if(Build.VERSION.SDK_INT>=29)
                    startForeground(NOTIF_ID,d.buildNotification(this),
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                else startForeground(NOTIF_ID,d.buildNotification(this));
                up=true;
            }catch(Throwable ignored){}
            if(!d.hasActive()){
                try{ stopForeground(STOP_FOREGROUND_REMOVE); }catch(Throwable ignored){}
                stopSelf();
            }
            return START_NOT_STICKY;
        }
    }
}
