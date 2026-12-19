package com.rex.iptv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.lang.ref.WeakReference;

/** Background sound: keeps the video's sound going after leaving the app, with a notification
 *  (play / pause, close). Close stops the sound and the player. */
public class BgSound extends Service {
    static WeakReference<PlayerActivity> owner=new WeakReference<>(null);
    static final String CH="rex_bg_sound", PLAY="com.rex.iptv.BG_PLAY", CLOSE="com.rex.iptv.BG_CLOSE";
    MediaSession session;
    final Handler ui=new Handler(Looper.getMainLooper());

    static void start(PlayerActivity a){
        owner=new WeakReference<>(a);
        Intent i=new Intent(a,BgSound.class);
        try{ if(Build.VERSION.SDK_INT>=26) a.startForegroundService(i); else a.startService(i); }catch(Throwable ignored){}
    }
    static void stop(Context c){ try{ c.stopService(new Intent(c,BgSound.class)); }catch(Throwable ignored){} }

    @Override public IBinder onBind(Intent i){ return null; }

    @Override public int onStartCommand(Intent in,int flags,int id){
        String act=in==null?null:in.getAction();
        PlayerActivity p=owner.get();
        if(CLOSE.equals(act)){
            if(p!=null) ui.post(()->{ try{ if(p.player!=null) p.player.pause(); p.bgSound=false; p.finish(); }catch(Throwable ignored){} });
            stopForeground(true); stopSelf(); return START_NOT_STICKY;
        }
        if(PLAY.equals(act)&&p!=null&&p.player!=null){
            ui.post(()->{ try{ if(p.player.isPlaying()) p.player.pause(); else p.player.play(); }catch(Throwable ignored){} ui.postDelayed(this::show,250); });
        }
        show();
        return START_NOT_STICKY;
    }

    void show(){
        PlayerActivity p=owner.get();
        if(p==null){ stopSelf(); return; }
        boolean playing=false; try{ playing=p.player!=null&&p.player.isPlaying(); }catch(Throwable ignored){}
        NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        if(Build.VERSION.SDK_INT>=26&&nm.getNotificationChannel(CH)==null){
            NotificationChannel c=new NotificationChannel(CH,"Background sound",NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false); nm.createNotificationChannel(c);
        }
        if(session==null){ session=new MediaSession(this,"ReXBgSound");
            session.setCallback(new MediaSession.Callback(){
                @Override public void onPlay(){ ui.post(()->{ PlayerActivity q=owner.get(); if(q!=null&&q.player!=null) q.player.play(); show(); }); }
                @Override public void onPause(){ ui.post(()->{ PlayerActivity q=owner.get(); if(q!=null&&q.player!=null) q.player.pause(); show(); }); }
                @Override public void onStop(){ startService(new Intent(BgSound.this,BgSound.class).setAction(CLOSE)); }
            });
            session.setActive(true); }
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_PLAY_PAUSE|PlaybackState.ACTION_STOP)
            .setState(playing?PlaybackState.STATE_PLAYING:PlaybackState.STATE_PAUSED,PlaybackState.PLAYBACK_POSITION_UNKNOWN,1f).build());
        int fl=PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE;
        PendingIntent playPi=PendingIntent.getService(this,1,new Intent(this,BgSound.class).setAction(PLAY),fl);
        PendingIntent closePi=PendingIntent.getService(this,2,new Intent(this,BgSound.class).setAction(CLOSE),fl);
        PendingIntent open=PendingIntent.getActivity(this,3,new Intent(this,PlayerActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_SINGLE_TOP),fl);
        Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,CH):new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_play).setContentTitle(p.title==null||p.title.isEmpty()?"ReX IPTV":p.title)
         .setContentText(playing?"Playing in the background":"Paused").setContentIntent(open).setOngoing(playing).setShowWhen(false)
         .setDeleteIntent(closePi)
         .addAction(new Notification.Action.Builder(Icon.createWithResource(this,playing?R.drawable.ic_pause:R.drawable.ic_play),playing?"Pause":"Play",playPi).build())
         .addAction(new Notification.Action.Builder(Icon.createWithResource(this,R.drawable.ic_close),"Close",closePi).build())
         .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0,1))
         .setVisibility(Notification.VISIBILITY_PUBLIC);
        try{
            if(Build.VERSION.SDK_INT>=29) startForeground(77,b.build(),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(77,b.build());
        }catch(Throwable e){ try{ nm.notify(77,b.build()); }catch(Throwable ignored){} }
    }

    @Override public void onDestroy(){
        try{ if(session!=null){ session.setActive(false); session.release(); } }catch(Throwable ignored){}
        try{ ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).cancel(77); }catch(Throwable ignored){}
        super.onDestroy();
    }
}
