package com.rex.iptv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Keeps link and page-video downloads (yt-dlp and the HLS piece saver) going when the app is minimized or closed,
 *  with a notification showing progress and a Cancel button. */
public class LinkJobService extends Service {
    static final String CH="rex_link_jobs", CANCEL="com.rex.iptv.LINK_CANCEL"; static final int ID=4712;
    static volatile boolean running=false; static long lastNotify=0;

    static void ensure(Context c){
        try{ Intent i=new Intent(c,LinkJobService.class); if(Build.VERSION.SDK_INT>=26) c.startForegroundService(i); else c.startService(i); }catch(Throwable ignored){}
    }
    /** Called on every job change: refreshes the notification (at most once a second) or stops when nothing runs. */
    static void update(Context c){
        if(!running) return;
        long now=System.currentTimeMillis(); boolean any=Ytdl.anyRunning();
        if(any&&now-lastNotify<1000) return; lastNotify=now;
        try{ Intent i=new Intent(c,LinkJobService.class); c.startService(i); }catch(Throwable ignored){}
    }
    @Override public IBinder onBind(Intent i){ return null; }
    @Override public int onStartCommand(Intent in,int flags,int id){
        running=true;
        if(in!=null&&CANCEL.equals(in.getAction())){ synchronized(Ytdl.jobs){ for(Ytdl.Job j:Ytdl.jobs) if("running".equals(j.status)) Ytdl.cancel(j); } }
        NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        if(Build.VERSION.SDK_INT>=26&&nm.getNotificationChannel(CH)==null){ NotificationChannel ch=new NotificationChannel(CH,"Video downloads",NotificationManager.IMPORTANCE_LOW); ch.setShowBadge(false); nm.createNotificationChannel(ch); }
        int n=0; Ytdl.Job first=null; synchronized(Ytdl.jobs){ for(Ytdl.Job j:Ytdl.jobs) if("running".equals(j.status)||"queued".equals(j.status)){ n++; if(first==null) first=j; } }
        int fl=PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open=PendingIntent.getActivity(this,0,getPackageManager().getLaunchIntentForPackage(getPackageName()),fl);
        PendingIntent cancel=PendingIntent.getService(this,1,new Intent(this,LinkJobService.class).setAction(CANCEL),fl);
        Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,CH):new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_download).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).setShowWhen(false)
         .setContentTitle(n<=1?(first==null?"Video download":first.title):n+" videos downloading")
         .setContentText(first==null?"Finishing…":MainActivity.ytLine(first))
         .setProgress(100,first==null?0:(int)first.progress,first==null||first.progress<=0)
         .addAction(new Notification.Action.Builder(null,"Cancel",cancel).build());
        try{
            if(Build.VERSION.SDK_INT>=29) startForeground(ID,b.build(),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC); else startForeground(ID,b.build());
        }catch(Throwable ignored){}
        if(n==0){ running=false; try{ stopForeground(STOP_FOREGROUND_REMOVE); }catch(Throwable ignored){} stopSelf(); }
        return START_NOT_STICKY;
    }
    @Override public void onDestroy(){ running=false; super.onDestroy(); }
}
