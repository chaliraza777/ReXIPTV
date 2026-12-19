package com.rex.iptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import java.util.ArrayList;

/** 2–4 live channels on one screen. Tap = sound from that box,
 *  double tap = open it full, long press = change its channel. */
public class MultiViewActivity extends Activity {
    static final int GOLD=0xFFF5B800;
    final Handler ui=new Handler(Looper.getMainLooper());
    final ArrayList<ExoPlayer> players=new ArrayList<>();
    final ArrayList<FrameLayout> cells=new ArrayList<>();
    final ArrayList<TextView> labels=new ArrayList<>();
    final ArrayList<String> urls=new ArrayList<>(), titles=new ArrayList<>();
    int active=0; long lastTap=0; int lastTapCell=-1;
    String ua;

    int dp(int v){ return Math.round(v*getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        if(Core.MultiHolder.urls==null||Core.MultiHolder.urls.size()<2){ finish(); return; }
        urls.addAll(Core.MultiHolder.urls); titles.addAll(Core.MultiHolder.titles);
        ua=Core.MultiHolder.ua;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON|WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
            |View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        LinearLayout grid=new LinearLayout(this); grid.setOrientation(LinearLayout.VERTICAL);
        grid.setBackgroundColor(Color.BLACK);
        int n=urls.size();
        int rows=n<=2?1:2;
        int idx=0;
        for(int r=0;r<rows;r++){
            LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
            for(int c=0;c<2;c++){
                FrameLayout cell=new FrameLayout(this);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,1);
                lp.setMargins(dp(1),dp(1),dp(1),dp(1));
                if(idx<n) addCell(cell,idx);
                else cell.setBackgroundColor(0xFF0B0B10);
                row.addView(cell,lp);
                idx++;
            }
            grid.addView(row,new LinearLayout.LayoutParams(-1,0,1));
        }
        setContentView(grid);
        setActive(0);
        Toast.makeText(this,"Tap = sound  •  double tap = full screen  •  hold = change channel",Toast.LENGTH_LONG).show();
    }

    void addCell(FrameLayout cell,int i){
        PlayerView pv=new PlayerView(this);
        pv.setUseController(false);
        pv.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        cell.addView(pv,new FrameLayout.LayoutParams(-1,-1));
        TextView t=new TextView(this); t.setTextColor(Color.WHITE); t.setTextSize(12);
        t.setShadowLayer(dp(4),0,dp(1),0xE6000000); t.setPadding(dp(8),dp(4),dp(8),dp(6));
        t.setText(titles.get(i)); t.setMaxLines(1);
        cell.addView(t,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.START));
        View tap=new View(this);
        tap.setOnClickListener(v->onTap(i));
        tap.setOnLongClickListener(v->{ changeChannel(i); return true; });
        cell.addView(tap,new FrameLayout.LayoutParams(-1,-1));
        ExoPlayer p=newPlayer();
        pv.setPlayer(p);
        cells.add(cell); labels.add(t); players.add(p);
        play(i);
    }

    ExoPlayer newPlayer(){
        androidx.media3.datasource.okhttp.OkHttpDataSource.Factory http=new androidx.media3.datasource.okhttp.OkHttpDataSource.Factory((okhttp3.Call.Factory)Net.client())
            .setUserAgent(ua==null||ua.trim().isEmpty()?"ReX IPTV/0.2":ua.trim()); // app DNS too
        DefaultRenderersFactory rf=new DefaultRenderersFactory(this);
        rf.setEnableDecoderFallback(true);
        rf.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
        ExoPlayer p=new ExoPlayer.Builder(this).setRenderersFactory(rf)
            .setMediaSourceFactory(new DefaultMediaSourceFactory(this)
                .setDataSourceFactory(new androidx.media3.datasource.DefaultDataSource.Factory(this,http)))
            .setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMs(6000,15000,1500,3000).build())
            .build();
        p.setVolume(0f);
        p.addListener(new Player.Listener(){
            int tries=0;
            @Override public void onPlayerError(PlaybackException e){
                if(tries++<5) ui.postDelayed(()->{ try{ p.prepare(); p.play(); }catch(Throwable ignored){} },2000);
            }
            @Override public void onPlaybackStateChanged(int st){ if(st==Player.STATE_READY) tries=0; }
        });
        return p;
    }

    void play(int i){
        ExoPlayer p=players.get(i);
        String u=urls.get(i);
        MediaItem.Builder b=new MediaItem.Builder().setUri(Uri.parse(u));
        String low=u.toLowerCase(java.util.Locale.ROOT);
        if(low.contains(".m3u8")) b.setMimeType(MimeTypes.APPLICATION_M3U8);
        else if(low.contains(".ts")) b.setMimeType(MimeTypes.VIDEO_MP2T);
        p.setMediaItem(b.build()); p.prepare(); p.setPlayWhenReady(true);
        labels.get(i).setText(titles.get(i));
    }

    void setActive(int i){
        active=i;
        for(int k=0;k<players.size();k++){
            players.get(k).setVolume(k==i?1f:0f);
            GradientDrawable d=new GradientDrawable();
            d.setColor(Color.BLACK);
            if(k==i) d.setStroke(dp(2),GOLD);
            cells.get(k).setBackground(d);
            cells.get(k).setPadding(k==i?dp(2):0,k==i?dp(2):0,k==i?dp(2):0,k==i?dp(2):0);
            labels.get(k).setTextColor(k==i?GOLD:Color.WHITE);
        }
    }

    void onTap(int i){
        long now=System.currentTimeMillis();
        if(i==lastTapCell&&now-lastTap<350){ // double tap: open this one full screen
            setResult(RESULT_OK,new Intent().putExtra("url",urls.get(i)));
            finish(); return;
        }
        lastTap=now; lastTapCell=i;
        setActive(i);
    }

    void changeChannel(int i){
        ArrayList<String> cu=Core.MultiHolder.choiceUrls, ct=Core.MultiHolder.choiceTitles;
        if(cu==null||ct==null||cu.isEmpty()) return;
        new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Change channel")
            .setItems(ct.toArray(new String[0]),(d,w)->{
                urls.set(i,cu.get(w)); titles.set(i,ct.get(w)); play(i); setActive(i);
            }).setNegativeButton("Cancel",null).show();
    }

    @Override protected void onStop(){
        super.onStop();
        for(ExoPlayer p:players) try{ p.pause(); }catch(Throwable ignored){}
    }
    @Override protected void onStart(){
        super.onStart();
        for(ExoPlayer p:players) try{ p.play(); }catch(Throwable ignored){}
    }
    @Override protected void onDestroy(){
        ui.removeCallbacksAndMessages(null);
        for(ExoPlayer p:players) try{ p.release(); }catch(Throwable ignored){}
        players.clear();
        super.onDestroy();
    }
}
