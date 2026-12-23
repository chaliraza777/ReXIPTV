package com.rex.iptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** In-app updates from the GitHub releases of this app. Stable by default;
 *  Settings → Test updates also offers pre-releases. The APK is streamed straight
 *  into Android's installer (no file is left on the phone). */
public class Updater {
    // the app's own (public) repo first; the old updates repo stays as a fallback
    static final String[] REPOS={"https://api.github.com/repos/chaliraza777/ReXIPTV/releases",
        "https://api.github.com/repos/chaliraza777/ReXIPTV-Updates/releases"};

    public static class Release {
        public String tag="", name="", notes="", date="", apkUrl="";
        public long size=0; public int code=0; public boolean pre=false;
    }

    /** Build number written in the release notes as "vc:123". */
    static int codeOf(String body){
        if(body==null) return 0;
        Matcher m=Pattern.compile("vc:(\\d+)").matcher(body);
        return m.find()?Integer.parseInt(m.group(1)):0;
    }
    static String cleanNotes(String body){
        if(body==null) return "";
        return body.replaceAll("<!--.*?-->","").replaceAll("(?m)^\\s*vc:\\d+\\s*$","").trim();
    }
    public static int myCode(Context c){
        try{
            android.content.pm.PackageInfo pi=c.getPackageManager().getPackageInfo(c.getPackageName(),0);
            return (int)(Build.VERSION.SDK_INT>=28?pi.getLongVersionCode():pi.versionCode);
        }catch(Exception e){ return 0; }
    }
    public static String myName(Context c){
        try{ return c.getPackageManager().getPackageInfo(c.getPackageName(),0).versionName; }
        catch(Exception e){ return ""; }
    }

    /** Newest release this phone may take (null = none or no answer). Network: call off the UI thread. */
    public static Release newest(boolean includeTest) throws Exception {
        Exception last=null;
        for(String repo:REPOS){
            try{
                // the public version by itself: however many test builds came after it, it is always found
                Release pub=null;
                try{ pub=newestFrom(repo+"/latest",false); }catch(Exception e){ if(!includeTest) throw e; }
                if(!includeTest){ if(pub!=null) return pub; continue; }
                Release r=newestFrom(repo+"?per_page=30",true);
                if(r==null||(pub!=null&&pub.code>r.code)) r=pub;
                if(r!=null) return r;
            }catch(Exception e){ last=e; }
        }
        if(last!=null) throw last;
        return null;
    }
    static Release newestFrom(String api,boolean includeTest) throws Exception {
        HttpURLConnection c=Core.openFollowingRedirects(api,"ReX-IPTV-Updater",
            x->x.setRequestProperty("Accept","application/vnd.github+json"));
        String body;
        try(InputStream in=Core.bodyStream(c)){
            java.io.ByteArrayOutputStream bo=new java.io.ByteArrayOutputStream();
            byte[] b=new byte[16384]; int n; while((n=in.read(b))!=-1) bo.write(b,0,n);
            body=bo.toString("UTF-8");
        }
        return pick(body,includeTest);
    }
    /** The newest usable release in GitHub's answer: a list, or one release. */
    static Release pick(String body,boolean includeTest) throws Exception {
        JSONArray a=body.trim().startsWith("[")?new JSONArray(body):new JSONArray().put(new JSONObject(body));
        Release best=null;
        for(int i=0;i<a.length();i++){
            JSONObject r=a.getJSONObject(i);
            if(r.optBoolean("draft")) continue;
            boolean pre=r.optBoolean("prerelease");
            if(pre&&!includeTest) continue;
            int code=codeOf(r.optString("body"));
            if(code<=0) continue;
            JSONArray as=r.optJSONArray("assets"); if(as==null) continue;
            String url=""; long size=0;
            for(int k=0;k<as.length();k++){
                JSONObject x=as.getJSONObject(k);
                String nm=x.optString("name").toLowerCase(java.util.Locale.ROOT);
                if(nm.endsWith(".apk")&&(url.isEmpty()||nm.contains("arm64"))){ url=x.optString("browser_download_url"); size=x.optLong("size"); }
            }
            if(url.isEmpty()) continue;
            if(best==null||code>best.code){
                best=new Release(); best.tag=r.optString("tag_name"); best.name=r.optString("name");
                best.notes=cleanNotes(r.optString("body")); best.date=r.optString("published_at");
                best.apkUrl=url; best.size=size; best.code=code; best.pre=pre;
            }
        }
        return best;
    }

    // ---------- UI ----------
    private static Handler h;
    static Handler ui(){ if(h==null) h=new Handler(Looper.getMainLooper()); return h; }

    /** manual=true: always answer (also "you have the latest"). */
    public static void check(Activity a,boolean manual){
        Core.Store st=new Core.Store(a);
        if(!manual){
            long last=0; try{ last=Long.parseLong(st.pref("upd_last","0")); }catch(Exception ignored){}
            if(System.currentTimeMillis()-last<6*3600_000L) return;
        }
        st.setPref("upd_last",String.valueOf(System.currentTimeMillis()));
        boolean test="On".equals(st.pref("test_updates","Off"));
        if(manual) Toast.makeText(a,"Checking for updates…",Toast.LENGTH_SHORT).show();
        new Thread(()->{
            Release r=null; String err=null;
            if(!manual) cleanOldSessions(a.getPackageManager().getPackageInstaller()); // leftovers from an earlier update try
            try{ r=newest(test); }catch(Exception e){ err="Could not reach GitHub. Try again later."; }
            final Release fr=r; final String fe=err;
            ui().post(()->{
                if(a.isFinishing()||a.isDestroyed()) return;
                if(fe!=null){ st.setPref("upd_last","0"); if(manual) Toast.makeText(a,fe,Toast.LENGTH_LONG).show(); return; }
                int mine=myCode(a);
                if(fr==null||fr.code<=mine){
                    if(manual) new AlertDialog.Builder(a,R.style.Theme_ReX_Dialog).setTitle("You have the latest")
                        .setMessage("ReX IPTV "+myName(a)+" (build "+mine+")"+(test?"\nTest updates: on":""))
                        .setPositiveButton("OK",null).show();
                    return;
                }
                offer(a,fr);
            });
        }).start();
    }

    static void offer(Activity a,Release r){
        String date=r.date.length()>=10?r.date.substring(0,10):r.date;
        StringBuilder m=new StringBuilder();
        m.append(r.pre?"🧪 Test version (pre-release)":"✅ Stable version").append("\n");
        m.append("Version: ").append(r.tag).append("  •  build ").append(r.code).append("\n");
        m.append("Released: ").append(date);
        if(r.size>0) m.append("  •  ").append(Core.formatFileSize(r.size));
        m.append("\nYou have: ").append(myName(a)).append(" (build ").append(myCode(a)).append(")");
        if(!r.notes.isEmpty()) m.append("\n\nWhat's new:\n").append(r.notes);
        new AlertDialog.Builder(a,R.style.Theme_ReX_Dialog).setTitle("Update available")
            .setMessage(m.toString())
            .setPositiveButton("Update",(d,w)->install(a,r))
            .setNegativeButton("Later",null).show();
    }

    static void install(Activity a,Release r){
        if(Build.VERSION.SDK_INT>=26&&!a.getPackageManager().canRequestPackageInstalls()){
            new AlertDialog.Builder(a,R.style.Theme_ReX_Dialog).setTitle("Allow updates")
                .setMessage("Allow ReX IPTV to install updates, then tap Update again.")
                .setPositiveButton("Open settings",(d,w)->{
                    try{ a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:"+a.getPackageName()))); }catch(Exception ignored){}
                }).setNegativeButton("Cancel",null).show();
            return;
        }
        LinearLayout col=new LinearLayout(a); col.setOrientation(LinearLayout.VERTICAL);
        int p=Math.round(20*a.getResources().getDisplayMetrics().density);
        col.setPadding(p,p/2,p,0);
        TextView t=new TextView(a); t.setTextColor(0xFFFFFFFF); t.setText("Downloading "+r.tag+"…");
        col.addView(t);
        ProgressBar bar=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100); col.addView(bar);
        AlertDialog dlg=new AlertDialog.Builder(a,R.style.Theme_ReX_Dialog).setTitle("Updating")
            .setView(col).setCancelable(false).setNegativeButton("Cancel",null).create();
        final boolean[] cancel={false}, finished={false};
        dlg.setOnDismissListener(d->{ if(!finished[0]) cancel[0]=true; });
        dlg.show();
        new Thread(()->{
            PackageInstaller pi=a.getPackageManager().getPackageInstaller();
            cleanOldSessions(pi);
            PackageInstaller.Session s=null; int sid=-1; String err=null;
            try{
                PackageInstaller.SessionParams sp=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(a.getPackageName());
                if(Build.VERSION.SDK_INT>=31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                sid=pi.createSession(sp); s=pi.openSession(sid);
                HttpURLConnection c=Core.openFollowingRedirects(r.apkUrl,"ReX-IPTV-Updater",null);
                long total=c.getContentLengthLong()>0?c.getContentLengthLong():r.size;
                // straight into the installer: nothing is saved on the phone
                try(InputStream in=Core.bodyStream(c);
                    OutputStream out=s.openWrite("base.apk",0,total>0?total:-1)){
                    byte[] b=new byte[65536]; long done=0; int n; int lastPct=-1;
                    while((n=in.read(b))!=-1){
                        if(cancel[0]) throw new Exception("cancelled");
                        out.write(b,0,n); done+=n;
                        int pct=total>0?(int)(done*100/total):0;
                        if(pct!=lastPct){ lastPct=pct; final int fp=pct; final long fd=done;
                            ui().post(()->{ bar.setProgress(fp); t.setText("Downloading "+r.tag+"…  "+fp+"%  ("+Core.formatFileSize(fd)+")"); }); }
                    }
                    s.fsync(out);
                }
                Intent cb=new Intent(a,UpdateReceiver.class);
                int fl=PendingIntent.FLAG_UPDATE_CURRENT|(Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0);
                PendingIntent pend=PendingIntent.getBroadcast(a,sid,cb,fl);
                s.commit(pend.getIntentSender());
                s.close(); s=null;
            }catch(Exception e){
                err="cancelled".equals(e.getMessage())?null:"Update failed: "+(e.getMessage()==null?"download error":e.getMessage());
                if(s!=null) try{ s.abandon(); }catch(Exception ignored){}
            }
            final String fe=err;
            ui().post(()->{
                finished[0]=true;
                try{ dlg.dismiss(); }catch(Exception ignored){}
                if(fe!=null) Toast.makeText(a,fe,Toast.LENGTH_LONG).show();
                else if(!cancel[0]) Toast.makeText(a,"Installing…",Toast.LENGTH_SHORT).show();
            });
        }).start();
    }

    /** Drops this app's leftover install sessions (an update that was cancelled, failed or
     *  never confirmed), so no downloaded APK stays on the phone. */
    static void cleanOldSessions(PackageInstaller pi){
        try{ for(PackageInstaller.SessionInfo si:pi.getMySessions()){ try{ pi.abandonSession(si.getSessionId()); }catch(Exception ignored){} } }
        catch(Exception ignored){}
    }
    /** Installer answers here: ask the user to confirm, or show what went wrong. */
    public static class UpdateReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context c,Intent i){
            int status=i.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
            if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
                Intent confirm=i.getParcelableExtra(Intent.EXTRA_INTENT);
                if(confirm!=null){ confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try{ c.startActivity(confirm); }catch(Exception ignored){} }
            } else if(status==PackageInstaller.STATUS_SUCCESS){
                cleanOldSessions(c.getPackageManager().getPackageInstaller()); // nothing of the update is kept
            } else {
                cleanOldSessions(c.getPackageManager().getPackageInstaller());
                String msg=i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                Toast.makeText(c,"Update not installed"+(msg==null?"":": "+msg),Toast.LENGTH_LONG).show();
            }
        }
    }
}
