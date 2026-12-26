package com.rex.iptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Rational;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.*;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Tracks;
import androidx.media3.common.TrackSelectionOverride;
import java.util.ArrayList;
import java.util.concurrent.Executors;

/** Direct play portrait: upar video, neeche EPG + controls (suggestions jaisa).
 *  Fullscreen button se landscape. Gestures: beech mein upar/neeche swipe =
 *  channel change, right side swipe = volume, left side = brightness,
 *  left/right swipe = channel (live) / seek (movie), tap = controls. */
public class PlayerActivity extends Activity {
    static final int BG=0xFF16181D, SURFACE=0xFF1E2026, ROW=0xFF26282F,
        MUTED=0xFFB8BCC4, GOLD=0xFFF5B800;
    ExoPlayer player;
    PlayerView view;
    FrameLayout root, videoFrame;
    LinearLayout headerBar, belowCol, infoBar, controlsRow;
    TextView titleView, infoTitle, infoTime, epgView, errView, overlay, fsTimeView;
    ImageView playBtn, favBtn, muteBtn, lockBtn, castBtn;
    ProgressBar spinner, epgProgress;
    LinearLayout errorBox;
    ScrollView epgScroll;
    String url,title,kind,key,streamId,server,user,pass,userAgent,logo;
    CastSupport cast;
    String seriesTitle,seriesKey;
    ArrayList<String> qUrls,qTitles,qIds,qKeys,qKinds,qLogos;
    ArrayList<Integer> qSeasons,qEpisodes;
    LinearLayout episodePanel,seasonChips,seekRow;
    ListView episodeList; EpisodeAdapter episodeAdapter;
    SeekBar seekBar; TextView posView,durView;
    int selectedSeason=0; boolean seekDragging=false;
    Runnable progressTick; int tickCount=0;
    int qIndex=0;
    boolean triedAlternate=false, ready=false, fullscreen=false, muted=false, controlsShown=true;
    boolean locked=false, initialized=false, wasPlaying=false; String aspectLabel="Fit"; float speed=1f;
    int playGen=0; long lastStepAt=0;
    final java.util.concurrent.ExecutorService epgIo=Executors.newSingleThreadExecutor();
    Core.Store store;
    AudioManager audio;
    final Handler ui=new Handler(Looper.getMainLooper());
    Runnable hideOverlay, hideControls, clockTick, sleepCheck;
    TextView clockView;
    float uiTextScale=1f, uiScreenScale=1f;
    long lastActivityAt=System.currentTimeMillis();
    // live/VOD auto-reconnect, volume boost, auto PiP
    int reconnectTries=0; static final int MAX_RECONNECT=5;
    int boost=0; android.media.audiofx.LoudnessEnhancer loud; int loudSid=0;
    boolean leaveByApp=false;
    /** The page of a website video ("" for playlist videos: they get none of the website parts). */
    String webPage(){ String p=getIntent().getStringExtra("page"); return p!=null&&p.startsWith("http")?p:""; }
    boolean isWeb(){ return !webPage().isEmpty(); }
    LinearLayout relatedBox;
    // "More from this site": a feed from the playing video's own site, more as you scroll, each video once
    LinearLayout relatedRow; int relatedCount; TextView relatedFoot; boolean relatedLoading, relatedEnd;
    void buildRelated(){
        if(relatedBox==null||!isWeb()) return;
        relatedBox.removeAllViews(); relatedRow=null; relatedCount=0; relatedEnd=false; relatedFoot=null;
        if(epgView!=null) epgView.setVisibility(View.GONE); // no program guide for a website's video
        if(url==null||url.startsWith("file:")||url.startsWith("content:")) return;
        java.util.List<com.rex.iptv.web.core.Card> first=com.rex.iptv.web.Related.next(20);
        if(first.isEmpty()&&com.rex.iptv.web.Related.waiting()==0){ moreRelated(); return; }
        addRelated(first);
        if(epgScroll!=null) epgScroll.setOnScrollChangeListener((v,x,y,ox,oy)->{
            View c=epgScroll.getChildAt(0);
            if(c!=null&&y+epgScroll.getHeight()>=c.getHeight()-dp(700)) moreRelated();
        });
    }
    void relatedHead(){
        if(epgView!=null&&!hasEpisodes()) epgView.setVisibility(View.GONE);
        TextView head=tv("More from this site",15,Color.WHITE,true);
        head.setPadding(dp(14),dp(14),dp(14),dp(6));
        relatedBox.addView(head,0);
    }
    void addRelated(java.util.List<com.rex.iptv.web.core.Card> cards){
        if(relatedBox==null||cards.isEmpty()) return;
        if(relatedCount==0) relatedHead();
        if(relatedFoot!=null){ relatedBox.removeView(relatedFoot); }
        int screenW=getResources().getDisplayMetrics().widthPixels;
        int cardW=(screenW-dp(12)*2-dp(10))/2;
        for(final com.rex.iptv.web.core.Card c:cards){
            if(relatedCount%2==0){ relatedRow=new LinearLayout(this); relatedRow.setOrientation(LinearLayout.HORIZONTAL); relatedRow.setPadding(dp(12),dp(6),dp(12),dp(2)); relatedBox.addView(relatedRow); }
            LinearLayout cell=new LinearLayout(this); cell.setOrientation(LinearLayout.VERTICAL);
            FrameLayout thumbBox=new FrameLayout(this); thumbBox.setBackground(bg(ROW,12)); thumbBox.setClipToOutline(true);
            ImageView im=new ImageView(this); im.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbBox.addView(im,new FrameLayout.LayoutParams(-1,-1));
            if(c.getDurationSec()>0){
                TextView d=tv(com.rex.iptv.web.core.Stream.Companion.clock(c.getDurationSec()),11,Color.WHITE,true);
                d.setBackground(bg(0xD9000000,5)); d.setPadding(dp(5),dp(1),dp(5),dp(1));
                FrameLayout.LayoutParams dl=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END); dl.setMargins(0,0,dp(6),dp(6));
                thumbBox.addView(d,dl);
            }
            cell.addView(thumbBox,new LinearLayout.LayoutParams(cardW,cardW*9/16));
            TextView t=tv(c.getTitle(),12,0xFFE8E9EC,false); t.setMaxLines(2); t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(dp(2),dp(5),dp(2),dp(6));
            cell.addView(t,new LinearLayout.LayoutParams(cardW,-2));
            if(!c.getThumb().isEmpty()){
                try{ coil.Coil.imageLoader(this).enqueue(new coil.request.ImageRequest.Builder(this).data(c.getThumb())
                    .addHeader("Referer",com.rex.iptv.web.Related.referer).target(im).build()); }catch(Throwable ignored){}
            }
            cell.setOnClickListener(v->{ try{ saveResumeNow(); }catch(Throwable ignored){} leaveByApp=true;
                com.rex.iptv.web.Related.open(this,c); finish(); });
            cell.setOnLongClickListener(v->{ boolean on=!com.rex.iptv.web.Library.isFav(this,c.getPage());
                com.rex.iptv.web.Library.setFav(this,c.getPage(),c.getTitle(),c.getThumb(),on);
                Toast.makeText(this,on?"Favorite added":"Favorite removed",Toast.LENGTH_SHORT).show(); return true; });
            LinearLayout.LayoutParams cl=new LinearLayout.LayoutParams(cardW,-2);
            if(relatedCount%2==1) cl.setMargins(dp(10),0,0,0);
            relatedRow.addView(cell,cl);
            relatedCount++;
        }
        relatedFoot=tv("",12,0xFFA1A5AE,false); relatedFoot.setGravity(Gravity.CENTER); relatedFoot.setPadding(0,dp(10),0,dp(18));
        relatedBox.addView(relatedFoot,new LinearLayout.LayoutParams(-1,-2));
    }
    void moreRelated(){
        if(relatedLoading||relatedEnd||relatedBox==null||isFinishing()) return;
        java.util.List<com.rex.iptv.web.core.Card> ready=com.rex.iptv.web.Related.next(10);
        if(!ready.isEmpty()){ addRelated(ready); return; }
        relatedLoading=true;
        if(relatedFoot!=null) relatedFoot.setText("Finding more videos…");
        final android.content.Context app=getApplicationContext();
        new Thread(()->{
            int got=0;
            try{ for(int i=0;i<3&&got==0;i++) got=com.rex.iptv.web.Related.loadMore(com.rex.iptv.web.App.net(app)); }catch(Throwable ignored){}
            final boolean none=got==0;
            ui.post(()->{
                relatedLoading=false;
                if(isFinishing()||isDestroyed()) return;
                java.util.List<com.rex.iptv.web.core.Card> more=com.rex.iptv.web.Related.next(10);
                if(more.isEmpty()){ if(none){ relatedEnd=true; if(relatedFoot!=null) relatedFoot.setText(relatedCount>0?"That's all for now":""); } return; }
                addRelated(more);
            });
        },"rex-related").start();
    }
    LinearLayout badgeRow; TextView liveBadge, qualityBadge;
    // rocket: keep loading far ahead so the video does not stop to buffer
    long rocketLabelUntil=0; boolean rocket=false, rocketBuilt=false; LinearLayout rocketBtn; ImageView rocketIcon; TextView rocketTime; String referer;
    /** No box: a clean line icon with a soft shadow, like the clock. Gold when on. */
    void styleRocket(){
        if(rocketBtn==null) return;
        rocketIcon.setColorFilter(rocket?GOLD:Color.WHITE);
        rocketBtn.setAlpha(rocket?1f:0.7f);
        rocketTime.setVisibility(rocket?View.VISIBLE:View.GONE);
        rocketTime.setTextColor(GOLD);
    }
    /** Under the rocket for one second: "Fast buffer" (like before), then back to the loaded time. */
    void flashRocketLabel(String t){
        if(rocketTime==null) return;
        rocketLabelUntil=android.os.SystemClock.uptimeMillis()+1000; rocketTime.setText(t); rocketTime.setVisibility(View.VISIBLE);
        ui.postDelayed(()->{ if(isDestroyed()) return; styleRocket(); if(rocket) rocketTime.setText(""); },1000);
    }
    /** Rocket on/off: the player is rebuilt with the big buffer and goes on from the same spot. */
    void toggleRocket(){
        rocket=!rocket; store.setPref("rocket",rocket?"On":"Off"); styleRocket();
        flashRocketLabel(rocket?"Fast buffer":"Fast buffer off");
        rebuildPlayer();
    }
    /** New player with the new settings (rocket buffer, decoder), going on from the same spot. */
    void rebuildPlayer(){
        if(player==null||url==null) return;
        long pos=isVod()?player.getCurrentPosition():0;
        boolean wasCatchup=catchup;
        saveResumeNow();
        try{ view.setPlayer(null); player.release(); }catch(Throwable ignored){}
        try{ if(loud!=null) loud.release(); }catch(Throwable ignored){}
        releaseFx();
        player=null; loud=null; loudSid=0;
        String u=url;
        start(u,title,streamId);
        catchup=wasCatchup;
        if(pos>0&&player!=null) player.seekTo(pos);
        if(player!=null) player.setPlayWhenReady(true); // goes on by itself, no second press
    }
    /** Decoder, like the reference player: hardware or software (also in Settings → Additional settings). */
    void pickDecoder(){
        String cur=Core.normalizeProcessing(store.pref("processing_default","Auto"));
        String[] o=Core.PROCESSING_OPTIONS; int ci=java.util.Arrays.asList(o).indexOf(cur);
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Video & audio processing")
            .setSingleChoiceItems(o,Math.max(0,ci),(d,w)->{ d.dismiss();
                if(o[w].equals(cur)) return; autoSoft=false;
                store.setPref("processing_default",o[w]); showOverlay(o[w]); rebuildPlayer(); })
            .setNegativeButton("Cancel",null));
    }
    void updateBadges(){
        if(badgeRow==null) return;
        boolean pip=Build.VERSION.SDK_INT>=24&&isInPictureInPictureMode();
        liveBadge.setVisibility(isLiveNow()?View.VISIBLE:View.GONE);
        if(catchup){ liveBadge.setText("⏪ CATCH-UP"); liveBadge.setVisibility(View.VISIBLE); }
        else { android.text.SpannableString ls=new android.text.SpannableString("● LIVE");
            ls.setSpan(new android.text.style.ForegroundColorSpan(0xFFFF3B3B),0,1,0); liveBadge.setText(ls); }
        String q="";
        try{ androidx.media3.common.Format f=player==null?null:player.getVideoFormat();
            if(f!=null&&f.height>0) q=f.height+"p"; }catch(Throwable ignored){}
        qualityBadge.setText(q); qualityBadge.setVisibility(View.GONE); // no quality on the video (Video & audio processing → Quality)
        badgeRow.setVisibility(View.GONE); // no LIVE label on the video
        if(rocketBtn!=null) rocketBtn.setVisibility(pip||locked?View.GONE:View.VISIBLE);
        if(speakerBtn!=null) speakerBtn.setVisibility(View.GONE); // no speaker on the video
        if(hud!=null) hud.setVisibility(pip||locked?View.GONE:View.VISIBLE);
        if(speedView!=null) speedView.setVisibility(View.GONE); // no 1x label on the video
    }
    // next-episode countdown and skip intro
    LinearLayout nextCard; TextView nextText, skipBtn; int nextCancelledAt=-1, introSkippedAt=-1;
    String iServer,iUser,iPass;
    // catch-up: a past programme of a live channel, played like a video
    boolean catchup=false; int archiveDays=0; java.util.ArrayList<Integer> qArchives;
    String liveUrl,liveTitle,liveId;
    String playlistId="", playlistName="";
    ImageView downloadBtn;
    LinearLayout downloadWrap; TextView downloadSizeView;
    long downloadSizeBytes=-1; boolean downloadSizeEstimated=false;
    String downloadSizeUrl="";
    // Televizo-style panel: logo + title (landscape), programme, start/end time, buttons
    static final int PANEL=0xFF24262D;
    LinearLayout panel, menuRow; ImageView landLogo, subBtn, audioBtn, fsBtn; TextView landTitle, errAltBtn;
    long liveStartMs=0, liveEndMs=0, stoppedAt=0, livePausedAt=0;
    boolean subsOn=false; // subtitles start off; turning them on keeps them on in this player
    boolean autoSoft=false; // Auto decoder: this phone's hardware decoder failed once, software goes first now
    LinearLayout hud, speakerBtn; ImageView speakerIcon; TextView speakerText, speedView;
    void styleSpeaker(){
        if(speakerBtn==null) return;
        speakerIcon.setColorFilter(boost>0?GOLD:Color.WHITE);
        speakerBtn.setAlpha(boost>0?1f:0.7f);
        speakerText.setVisibility(View.GONE); // no 200% label: the gold speaker means the boost is on
    }
    void cycleSpeed(){
        float[] c={1f,1.25f,1.5f,2f,0.25f,0.5f,0.75f}; int k=0; for(int q=0;q<c.length;q++) if(c[q]==speed) k=q;
        setSpeed(c[(k+1)%c.length]);
        if(fullscreen) scheduleHideControls();
    }
    void setSpeed(float v){
        speed=v; saveBound("speed",String.valueOf(speed)); applySpeed();
        if(speedView!=null) speedView.setText(speedText()); showOverlay("Speed "+speedText());
    }
    /** Videos play at the chosen speed; a live channel always at 1x (it cannot run ahead of itself). */
    void applySpeed(){ if(player!=null) player.setPlaybackSpeed(isVod()?speed:1f); styleHoldBtn(); }
    /** 5% in from the edges, so a phone case or screen glass does not cover the time, LIVE, speed, speaker and rocket. */
    void placeEdgeItems(int frameW,int frameH){
        if(hud==null) return;
        int mx=Math.max(dp(8),(int)(frameW*0.05f)), my=Math.max(dp(6),(int)(frameH*0.05f));
        FrameLayout.LayoutParams h=(FrameLayout.LayoutParams)hud.getLayoutParams(); h.leftMargin=mx; h.topMargin=my; hud.setLayoutParams(h);
        int rx=Math.max(dp(4),(int)(frameW*0.02f)); // close to the right edge, only about 2% in
        FrameLayout.LayoutParams r=(FrameLayout.LayoutParams)rocketBtn.getLayoutParams(); r.rightMargin=Math.max(0,rx-dp(6)); rocketBtn.setLayoutParams(r);
        FrameLayout.LayoutParams sp=(FrameLayout.LayoutParams)speakerBtn.getLayoutParams(); sp.leftMargin=mx-dp(6); speakerBtn.setLayoutParams(sp);
    }

    int dp(int v){ return Math.max(1,(int)(v*getResources().getDisplayMetrics().density*uiScreenScale)); }
    GradientDrawable bg(int color,int radius){ GradientDrawable d=new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }
    TextView tv(String s,int size,int color,boolean bold){
        TextView t=new TextView(this); t.setText(s); t.setTextSize(size*uiTextScale); t.setTextColor(color);
        if(bold) t.setTypeface(Typeface.DEFAULT_BOLD); return t;
    }
    /** Professional vector icon button, koi emoji/glyph nahi. */
    ImageView iconBtn(int res,View.OnClickListener l){
        ImageView iv=new ImageView(this);
        iv.setImageResource(res); iv.setColorFilter(Color.WHITE);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setPadding(dp(8),dp(8),dp(8),dp(8));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(37),dp(37)));
        iv.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40F5B800),null,bg(Color.WHITE,19)));
        iv.setFocusable(true);
        if(l!=null) iv.setOnClickListener(l);
        return iv;
    }
    ImageView smallIcon(int res,int color,int sizeDp){
        ImageView iv=new ImageView(this);
        iv.setImageResource(res); iv.setColorFilter(color);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp),dp(sizeDp)));
        return iv;
    }
    static class MenuEntry{
        final int icon; final String label,sub; final boolean chevron,checked; final Runnable action;
        MenuEntry(int i,String l,String sub,boolean ch,Runnable a){
            this(i,l,sub,ch,false,a);
        }
        MenuEntry(int i,String l,String sub,boolean ch,boolean checked,Runnable a){
            icon=i;label=l;this.sub=sub;chevron=ch;this.checked=checked;action=a;
        }
    }
    void showMenu(View anchor,java.util.List<MenuEntry> entries){
        LinearLayout col=new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
        col.setBackground(bgStroke(0xFF23242B,0xFF34363F,12));
        col.setPadding(0,dp(4),0,dp(4));
        final PopupWindow[] pwRef=new PopupWindow[1];
        for(int i=0;i<entries.size();i++){
            MenuEntry e=entries.get(i);
            LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12),dp(9),dp(10),dp(9)); row.setFocusable(true);
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33F5B800),null,bg(Color.WHITE,8)));
            row.addView(smallIcon(e.icon,GOLD,19));
            LinearLayout texts=new LinearLayout(this); texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(11),0,dp(6),0);
            texts.addView(tv(e.label,14,Color.WHITE,false));
            if(e.sub!=null&&!e.sub.isEmpty()) texts.addView(tv(e.sub,11,MUTED,false));
            row.addView(texts,new LinearLayout.LayoutParams(0,-2,1));
            if(e.checked) row.addView(smallIcon(R.drawable.ic_check,GOLD,17));
            else if(e.chevron) row.addView(smallIcon(R.drawable.ic_chevron,MUTED,15));
            row.setOnClickListener(v->{ if(pwRef[0]!=null) pwRef[0].dismiss(); e.action.run(); });
            col.addView(row);
            if(i<entries.size()-1){
                View div=new View(this); div.setBackgroundColor(0xFF2C2E36);
                LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(-1,dp(1));
                dlp.leftMargin=dp(42); col.addView(div,dlp);
            }
        }
        if(anchor==null||isFinishing()||isDestroyed()) return;
        int screenW=getResources().getDisplayMetrics().widthPixels;
        int screenH=getResources().getDisplayMetrics().heightPixels;
        int w=Math.min(dp(252),(int)(screenW*0.74f));
        // Scrollable content, capped to the space actually available, so a
        // menu opened from the bottom controls (sound button, landscape or
        // portrait) opens UPWARD fully visible instead of running off the
        // bottom of the screen. Top anchors (3-dot) still open downward.
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackground(bgStroke(0xFF23242B,0xFF34363F,12));
        col.setBackground(null);
        scroll.addView(col,new ViewGroup.LayoutParams(-1,-2));
        col.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        int menuH=col.getMeasuredHeight();
        int[] loc=new int[2]; anchor.getLocationOnScreen(loc);
        int spaceAbove=loc[1]-dp(8);
        int spaceBelow=screenH-(loc[1]+anchor.getHeight())-dp(8);
        boolean above=menuH>spaceBelow&&spaceAbove>spaceBelow;
        int avail=Math.max(dp(120),above?spaceAbove:spaceBelow);
        int h=Math.min(menuH,avail);
        int x=Math.max(dp(8),Math.min(loc[0]+anchor.getWidth()-w,screenW-w-dp(8)));
        int y=above?loc[1]-h-dp(6):loc[1]+anchor.getHeight()+dp(6);
        PopupWindow pw=new PopupWindow(scroll,w,h,true);
        pwRef[0]=pw; pw.setElevation(dp(12)); pw.setOutsideTouchable(true);
        pw.setBackgroundDrawable(bg(Color.TRANSPARENT,14));
        try{ pw.showAtLocation(anchor,Gravity.NO_GRAVITY,x,Math.max(dp(4),y)); }
        catch(Throwable ignored){}
    }
    GradientDrawable bgStroke(int color,int stroke,int radius){
        GradientDrawable d=bg(color,radius); d.setStroke(dp(1),stroke); return d;
    }

    @Override protected void onCreate(Bundle s){
        super.onCreate(s);
        try{ initPlayer(); }
        catch(Throwable e){
            // Never crash silently on video start: save the reason (committed
            // to disk) and show an English error screen with a way back.
            try{
                if(store==null) store=new Core.Store(this);
                StringBuilder sb=new StringBuilder();
                sb.append("Player start: ").append(e.getClass().getSimpleName())
                  .append(": ").append(String.valueOf(e.getMessage()));
                StackTraceElement[] stt=e.getStackTrace();
                for(int i=0;i<Math.min(8,stt.length);i++)
                    sb.append("\n  at ").append(stt[i].getClassName()).append(".")
                      .append(stt[i].getMethodName()).append(":").append(stt[i].getLineNumber());
                store.saveCrash(sb.toString());
            }catch(Throwable ignored){}
            LinearLayout col=new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER); col.setBackgroundColor(BG);
            col.setPadding(dp(28),dp(28),dp(28),dp(28));
            TextView t=tv("Video could not start",18,GOLD,true); t.setGravity(Gravity.CENTER);
            col.addView(t);
            TextView m=tv("The player could not be opened. The reason was saved and "
                +"will be shown when the app opens again.",14,Color.WHITE,false);
            m.setGravity(Gravity.CENTER); m.setPadding(0,dp(12),0,dp(18));
            col.addView(m);
            Button back=new Button(this); back.setText("Back"); back.setAllCaps(false);
            back.setTextColor(Color.BLACK); back.setBackground(bg(GOLD,10));
            back.setOnClickListener(v->finish());
            col.addView(back);
            setContentView(col);
        }
    }
    void showDialogSafe(AlertDialog.Builder b){
        if(!initialized||isFinishing()||isDestroyed()) return;
        try{ android.app.Dialog d=b.show(); glassify(d); sideIfLandscape(d); }catch(Throwable ignored){}
    }
    /** In landscape, pickers come in from the right as a slim glass panel, 5% in from the edge and inside the screen. */
    void sideIfLandscape(android.app.Dialog d){
        if(!fullscreen||d==null||d.getWindow()==null) return;
        android.view.Window w=d.getWindow();
        d.setCanceledOnTouchOutside(true); d.setOnDismissListener(x->scheduleHideControls());
        int sw=getResources().getDisplayMetrics().widthPixels, sh=getResources().getDisplayMetrics().heightPixels;
        w.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        w.setLayout(sideWidth(),-2);
        WindowManager.LayoutParams a=w.getAttributes(); a.x=Math.max(dp(10),(int)(Math.max(sw,sh)*0.05f)); w.setAttributes(a);
        w.setDimAmount(0.2f); w.setWindowAnimations(0);
        View dv=w.getDecorView(); dv.setTranslationX(dp(340)); dv.setAlpha(0f);
        dv.animate().translationX(0).alpha(1f).setDuration(220).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }
    int sideWidth(){
        int sw=getResources().getDisplayMetrics().widthPixels, sh=getResources().getDisplayMetrics().heightPixels;
        return Math.min(dp(300),(int)(Math.max(sw,sh)*0.40f));
    }
    /** Glass card: dark, see-through, thin light edge (the phone blurs what is behind on Android 12+). */
    GradientDrawable glass(int radius){
        GradientDrawable d=bg(0xCC17181D,radius); d.setStroke(dp(1),0x33FFFFFF); return d;
    }
    /** Pickers over the video: the same see-through glass card. */
    void glassify(android.app.Dialog d){
        android.view.Window w=d==null?null:d.getWindow(); if(w==null) return;
        w.setBackgroundDrawable(glass(16)); w.setDimAmount(0.35f);
        if(Build.VERSION.SDK_INT>=31){ try{ w.setBackgroundBlurRadius(dp(22)); }catch(Throwable ignored){} }
    }
    void glassWindow(android.app.Dialog d,int width){
        android.view.Window w=d.getWindow(); if(w==null) return;
        w.setBackgroundDrawable(glass(16));
        w.setLayout(width,-2); w.setDimAmount(0.35f);
        if(Build.VERSION.SDK_INT>=31){ try{ w.setBackgroundBlurRadius(dp(22)); }catch(Throwable ignored){} }
        w.setWindowAnimations(android.R.style.Animation_Dialog);
    }
    /** A scroll box that never grows past the screen (minus a small edge), so a menu always fits. */
    ScrollView boundedScroll(){
        final int maxH=getResources().getDisplayMetrics().heightPixels-dp(fullscreen?40:120);
        ScrollView sc=new ScrollView(this){
            @Override protected void onMeasure(int wSpec,int hSpec){
                super.onMeasure(wSpec,View.MeasureSpec.makeMeasureSpec(Math.max(dp(160),maxH),View.MeasureSpec.AT_MOST));
            }
        };
        sc.setVerticalScrollBarEnabled(false); sc.setOverScrollMode(View.OVER_SCROLL_NEVER);
        return sc;
    }
    void initPlayer(){
        Core.Store.installCrashHandler(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT); // direct play portrait
        store=new Core.Store(this);
        uiTextScale=Core.textScale(store.pref("text_size","Default"));
        uiScreenScale=Core.screenScale(store.pref("screen_scale","100%"));
        playlistId=getIntent().getStringExtra("playlistId");
        if(playlistId==null) playlistId="";
        playlistName=getIntent().getStringExtra("playlistName");
        if(playlistName==null) playlistName="";
        aspectLabel=boundPref("aspect",store.pref("scaling_window","Fit"));
        try{ speed=Float.parseFloat(boundPref("speed","1")); }catch(Exception ignored){}
        if(!(speed>=0.25f&&speed<=3f)) speed=1f; // NaN/Infinity from a restored pref
        audio=(AudioManager)getSystemService(Context.AUDIO_SERVICE);
        url=getIntent().getStringExtra("url"); title=getIntent().getStringExtra("title");
        kind=getIntent().getStringExtra("kind"); key=getIntent().getStringExtra("key");
        streamId=getIntent().getStringExtra("streamId");
        server=getIntent().getStringExtra("server"); user=getIntent().getStringExtra("user"); pass=getIntent().getStringExtra("pass");
        userAgent=getIntent().getStringExtra("userAgent");
        referer=getIntent().getStringExtra("referer");
        rocket="On".equals(store.pref("rocket","Off"));
        // sound boost from the start (Settings → Sound boost at start, 200% by default)
        String sb=store.pref("sound_boost","200%");
        boost="Off".equals(sb)?0:"150%".equals(sb)?50:100;
        logo=getIntent().getStringExtra("logo");
        archiveDays=getIntent().getIntExtra("archive",0);
        iServer=getIntent().getStringExtra("iServer"); iUser=getIntent().getStringExtra("iUser"); iPass=getIntent().getStringExtra("iPass");
        long qToken=getIntent().getLongExtra("qToken",0);
        if(qToken!=0&&qToken==Core.QueueHolder.token&&Core.QueueHolder.urls!=null){
            qUrls=Core.QueueHolder.urls; qTitles=Core.QueueHolder.titles;
            qIds=Core.QueueHolder.ids; qKeys=Core.QueueHolder.keys; qKinds=Core.QueueHolder.kinds;
            qLogos=Core.QueueHolder.logos;
            qSeasons=Core.QueueHolder.seasons; qEpisodes=Core.QueueHolder.episodes;
            qArchives=Core.QueueHolder.archives;
        } else {
            qUrls=getIntent().getStringArrayListExtra("qUrls");
            qTitles=getIntent().getStringArrayListExtra("qTitles");
            qIds=getIntent().getStringArrayListExtra("qIds");
            qKeys=getIntent().getStringArrayListExtra("qKeys");
            qKinds=getIntent().getStringArrayListExtra("qKinds");
            qLogos=getIntent().getStringArrayListExtra("qLogos");
            qSeasons=getIntent().getIntegerArrayListExtra("qSeasons");
            qEpisodes=getIntent().getIntegerArrayListExtra("qEpisodes");
        }
        qIndex=getIntent().getIntExtra("qIndex",0);
        normalizeQueue();
        seriesTitle=getIntent().getStringExtra("seriesTitle");
        seriesKey=getIntent().getStringExtra("seriesKey");
        if(hasEpisodes()&&qSeasons!=null&&qIndex<qSeasons.size())
            selectedSeason=qSeasons.get(qIndex);

        root=new FrameLayout(this); root.setBackgroundColor(BG);

        // Video frame (portrait mein 16:9 upar, landscape mein full)
        videoFrame=new FrameLayout(this); videoFrame.setBackgroundColor(Color.BLACK);
        view=new PlayerView(this); view.setUseController(false);
        view.setKeepContentOnPlayerReset(true);
        videoFrame.addView(view,new FrameLayout.LayoutParams(-1,-1));
        videoFrame.addOnLayoutChangeListener((v,l,t,rr,b,ol,ot,or,ob)->{ if(rr-l!=or-ol||b-t!=ob-ot) v.post(this::zoomPicture); });
        // Gesture layer video ke upar
        View gesture=new View(this);
        gesture.setOnTouchListener(this::onGesture);
        videoFrame.addView(gesture,new FrameLayout.LayoutParams(-1,-1));
        // Chhota spinner sirf — koi bari loading screen nahi
        spinner=new ProgressBar(this);
        FrameLayout.LayoutParams slp=new FrameLayout.LayoutParams(dp(46),dp(46),Gravity.CENTER);
        videoFrame.addView(spinner,slp);
        // Error card: small and in the middle, so swipes on the video still change the channel
        errorBox=new LinearLayout(this); errorBox.setOrientation(LinearLayout.VERTICAL);
        errorBox.setGravity(Gravity.CENTER_HORIZONTAL); errorBox.setPadding(dp(16),dp(12),dp(16),dp(12));
        errorBox.setBackground(bg(0xF01C1D23,14)); errorBox.setVisibility(View.GONE);
        TextView errTitle=tv(isVod()?"Video is not playing":"Channel is not playing",14,GOLD,true); errTitle.setGravity(Gravity.CENTER);
        errorBox.addView(errTitle);
        errView=tv("",12,MUTED,false); errView.setGravity(Gravity.CENTER); errView.setMaxLines(2);
        errView.setMaxWidth(dp(300)); errView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        errView.setPadding(0,dp(4),0,dp(8)); errorBox.addView(errView);
        LinearLayout errRow=new LinearLayout(this); errRow.setOrientation(LinearLayout.HORIZONTAL);
        errRow.setGravity(Gravity.CENTER);
        errRow.addView(errPill(R.drawable.ic_refresh,"Retry",v->{ triedAlternate=false; start(url,title,streamId); }));
        errAltBtn=errPill(R.drawable.ic_tune,"TS / HLS",v->tryAlternate(true)); errRow.addView(errAltBtn);
        errRow.addView(errPill(R.drawable.ic_back,"Back",v->{ exitToMini(); finish(); }));
        errRow.addView(errPill(R.drawable.ic_next,"Next",v->{ lastStepAt=0; step(1); }));
        errorBox.addView(errRow);
        videoFrame.addView(errorBox,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        // Gesture overlay indicator (volume/brightness/channel)
        overlay=tv("",18,Color.WHITE,true); overlay.setGravity(Gravity.CENTER);
        // No background box: transparent text with a soft shadow only.
        overlay.setBackground(null); overlay.setPadding(dp(6),dp(4),dp(6),dp(4));
        overlay.setShadowLayer(dp(5),0,dp(1),0xE6000000);
        overlay.setVisibility(View.GONE);
        videoFrame.addView(overlay,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        // hold-for-speed pill near the top (not over the middle of the picture)
        fastPill=tv("",13,Color.WHITE,true); fastPill.setGravity(Gravity.CENTER); fastPill.setPadding(dp(12),dp(5),dp(12),dp(5));
        fastPill.setBackground(null); fastPill.setShadowLayer(dp(4),0,dp(1),0xE6000000); fastPill.setTextSize(15); fastPill.setVisibility(View.GONE);
        FrameLayout.LayoutParams fpl=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.CENTER_HORIZONTAL); fpl.topMargin=dp(14); // hold speed: top centre, 3 seconds
        videoFrame.addView(fastPill,fpl);
        // Top-left: time, LIVE and speed, small and see-through like the rocket, 5% in from the edges
        hud=new LinearLayout(this); hud.setOrientation(LinearLayout.VERTICAL);
        clockView=tv("",13,Color.WHITE,true);
        clockView.setBackground(null); clockView.setPadding(dp(2),0,dp(2),0);
        clockView.setShadowLayer(dp(4),0,dp(1),0xE6000000);
        clockView.setVisibility(View.GONE);
        hud.addView(clockView);
        fsTimeView=tv("",13,GOLD,true); fsTimeView.setVisibility(View.GONE); // no time left on the video
        badgeRow=new LinearLayout(this); badgeRow.setOrientation(LinearLayout.HORIZONTAL);
        android.text.SpannableString ls=new android.text.SpannableString("● LIVE");
        ls.setSpan(new android.text.style.ForegroundColorSpan(0xFFFF3B3B),0,1,0);
        liveBadge=tv("",10,Color.WHITE,true); liveBadge.setText(ls); liveBadge.setBackground(null);
        liveBadge.setShadowLayer(dp(4),0,dp(1),0xE6000000); liveBadge.setPadding(dp(2),dp(1),dp(2),0);
        badgeRow.addView(liveBadge);
        qualityBadge=tv("",10,Color.BLACK,true); qualityBadge.setVisibility(View.GONE); // no quality on the video
        badgeRow.addView(qualityBadge);
        hud.addView(badgeRow);
        speedView=tv(speedText(),11,GOLD,true); speedView.setBackground(null);
        speedView.setShadowLayer(dp(4),0,dp(1),0xE6000000); speedView.setPadding(dp(2),dp(1),dp(8),dp(4));
        speedView.setContentDescription("Playback speed");
        speedView.setOnClickListener(v->cycleSpeed()); // tap: 1x → 1.25x → 1.5x → 2x
        speedView.setVisibility(View.GONE);
        hud.addView(speedView);
        videoFrame.addView(hud,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT));
        // speaker on the left edge (like the rocket on the right): sound boost up to 200%
        speakerBtn=new LinearLayout(this); speakerBtn.setOrientation(LinearLayout.VERTICAL);
        speakerBtn.setGravity(Gravity.CENTER_HORIZONTAL); speakerBtn.setPadding(dp(6),dp(6),dp(6),dp(6));
        speakerIcon=new ImageView(this); speakerIcon.setImageResource(R.drawable.ic_speaker);
        GradientDrawable sglow=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x55000000,0x00000000});
        sglow.setGradientType(GradientDrawable.RADIAL_GRADIENT); sglow.setGradientRadius(dp(18));
        speakerIcon.setBackground(sglow);
        speakerBtn.addView(speakerIcon,new LinearLayout.LayoutParams(dp(28),dp(28)));
        speakerText=tv("",11,GOLD,true); speakerText.setShadowLayer(dp(4),0,dp(1),0xE6000000);
        speakerText.setGravity(Gravity.CENTER); speakerBtn.addView(speakerText,new LinearLayout.LayoutParams(-2,-2));
        speakerBtn.setContentDescription("Sound boost");
        speakerBtn.setOnClickListener(v->{ boost=boost>0?0:100; applyBoost(); showOverlay(boost>0?"🔊 Sound 200%":"Sound 100%"); });
        speakerBtn.setOnLongClickListener(v->{ pickVolume(); return true; });
        speakerBtn.setVisibility(View.GONE); // not on the video: sound boost lives in Tools, Video & audio processing and Settings
        videoFrame.addView(speakerBtn,new FrameLayout.LayoutParams(-2,-2,Gravity.LEFT|Gravity.CENTER_VERTICAL));
        styleSpeaker();
        // rocket button: right edge of the video, see-through
        rocketBtn=new LinearLayout(this); rocketBtn.setOrientation(LinearLayout.VERTICAL);
        rocketBtn.setGravity(Gravity.CENTER_HORIZONTAL); rocketBtn.setPadding(dp(6),dp(6),dp(6),dp(6));
        rocketIcon=new ImageView(this); rocketIcon.setImageResource(R.drawable.ic_rocket);
        // soft dark glow behind the line icon so it reads on bright video, without a box
        rocketIcon.setElevation(0); rocketIcon.setLayerType(View.LAYER_TYPE_SOFTWARE,null);
        GradientDrawable glow=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x55000000,0x00000000});
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT); glow.setGradientRadius(dp(18));
        rocketIcon.setBackground(glow);
        rocketBtn.addView(rocketIcon,new LinearLayout.LayoutParams(dp(28),dp(28)));
        rocketTime=tv("",11,GOLD,true); rocketTime.setShadowLayer(dp(4),0,dp(1),0xE6000000);
        rocketTime.setBackground(null); rocketTime.setGravity(Gravity.CENTER);
        rocketBtn.addView(rocketTime,new LinearLayout.LayoutParams(-2,-2));
        rocketBtn.setOnClickListener(v->toggleRocket());
        rocketBtn.setContentDescription("Rocket buffering");
        videoFrame.addView(rocketBtn,new FrameLayout.LayoutParams(-2,-2,Gravity.RIGHT|Gravity.CENTER_VERTICAL));
        styleRocket();
        // Lock screen: sirf ye button kaam karega, baqi gestures/controls band
        lockBtn=iconBtn(R.drawable.ic_lock,v->unlockScreen());
        lockBtn.setColorFilter(GOLD);
        lockBtn.setBackground(bg(0xCC121316,23));
        lockBtn.setVisibility(View.GONE);
        FrameLayout.LayoutParams llp=new FrameLayout.LayoutParams(dp(52),dp(52),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        llp.bottomMargin=dp(18);
        videoFrame.addView(lockBtn,llp);
        centerPlay=new ImageView(this); centerPlay.setImageResource(R.drawable.ic_pause); centerPlay.setColorFilter(Color.WHITE);
        centerPlay.setPadding(dp(14),dp(14),dp(14),dp(14)); centerPlay.setBackground(null);
        centerPlay.setElevation(dp(6)); centerPlay.setOutlineProvider(null);
        centerPlay.setVisibility(View.GONE); centerPlay.setOnClickListener(v->togglePlay());
        videoFrame.addView(centerPlay,new FrameLayout.LayoutParams(dp(76),dp(76),Gravity.CENTER));
        root.addView(videoFrame);

        // Header: back + channel name + Chromecast + PiP + ≡ menu (like the reference player)
        headerBar=new LinearLayout(this); headerBar.setOrientation(LinearLayout.HORIZONTAL);
        headerBar.setGravity(Gravity.CENTER_VERTICAL); headerBar.setBackgroundColor(SURFACE);
        headerBar.setPadding(dp(2),0,dp(4),0);
        headerBar.addView(iconBtn(R.drawable.ic_back,v->{ exitToMini(); finish(); }));
        titleView=tv("",15,Color.WHITE,true); titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setPadding(dp(6),0,0,0);
        headerBar.addView(titleView,new LinearLayout.LayoutParams(0,-2,1));
        castBtn=iconBtn(R.drawable.ic_cast,v->showCastPicker());
        castBtn.setContentDescription("Chromecast");
        headerBar.addView(castBtn);
        View pipBtn=iconBtn(R.drawable.ic_pip,v->enterPip());
        pipBtn.setOnLongClickListener(v->{ // hold: Settings, with the Auto picture-in-picture switch blinking
            try{ saveResumeNow(); Intent in=new Intent(this,MainActivity.class);
                in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
                in.putExtra("highlightSetting","auto_pip"); leaveByApp=true; startActivity(in); finish(); }
            catch(Throwable t){ Toast.makeText(this,"Settings could not open",Toast.LENGTH_SHORT).show(); }
            return true; });
        headerBar.addView(pipBtn);
        View menuBtn=iconBtn(R.drawable.ic_compact,v->showPlayerMenu(v));
        menuBtn.setContentDescription("Menu");
        headerBar.addView(menuBtn);
        root.addView(headerBar,new FrameLayout.LayoutParams(-1,dp(46),Gravity.TOP));

        // Below the video: one compact panel (programme, start/end time, buttons), then the guide
        belowCol=new LinearLayout(this); belowCol.setOrientation(LinearLayout.VERTICAL);
        belowCol.setBackgroundColor(BG);
        // landscape only: the ≡ button floats above the panel on the right
        menuRow=new LinearLayout(this); menuRow.setOrientation(LinearLayout.HORIZONTAL);
        menuRow.setGravity(Gravity.END); menuRow.setPadding(0,0,dp(4),dp(6));
        ImageView landMenu=iconBtn(R.drawable.ic_compact,v->showPlayerMenu(v));
        landMenu.setContentDescription("Menu");
        landMenu.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40F5B800),bg(0x99121316,8),null));
        landMenu.setLayoutParams(new LinearLayout.LayoutParams(dp(44),dp(40)));
        menuRow.addView(landMenu);
        menuRow.setVisibility(View.GONE);
        belowCol.addView(menuRow);

        panel=new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(PANEL);
        infoBar=new LinearLayout(this); infoBar.setOrientation(LinearLayout.HORIZONTAL);
        infoBar.setGravity(Gravity.CENTER_VERTICAL);
        infoBar.setPadding(dp(14),dp(8),dp(14),0);
        landLogo=new ImageView(this); landLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        landLogo.setBackground(bg(Color.WHITE,4)); landLogo.setPadding(dp(3),dp(3),dp(3),dp(3));
        LinearLayout.LayoutParams llgp=new LinearLayout.LayoutParams(dp(46),dp(46)); llgp.rightMargin=dp(12);
        infoBar.addView(landLogo,llgp); landLogo.setVisibility(View.GONE);
        LinearLayout infoTexts=new LinearLayout(this); infoTexts.setOrientation(LinearLayout.VERTICAL);
        landTitle=tv("",14,Color.WHITE,false); landTitle.setMaxLines(1);
        landTitle.setEllipsize(android.text.TextUtils.TruncateAt.END); landTitle.setVisibility(View.GONE);
        infoTexts.addView(landTitle);
        infoTitle=tv("No data",14,Color.WHITE,false); infoTitle.setMaxLines(1);
        infoTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        infoTexts.addView(infoTitle);
        infoBar.addView(infoTexts,new LinearLayout.LayoutParams(0,-2,1));
        infoTime=tv("",12,GOLD,false); // kept for old callers, not shown (no remaining time)
        panel.addView(infoBar);

        // Time row: live = programme start, bar, end; movies = position, seek bar, length
        seekRow=new LinearLayout(this); seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seekRow.setPadding(dp(14),dp(6),dp(14),0);
        posView=tv("",12,GOLD,false); seekRow.addView(posView);
        seekBar=new SeekBar(this); seekBar.setMax(1000);
        seekBar.setProgressDrawable(seekLine()); // gold = watched, light = loaded, dark = still to load
        if(seekBar.getThumb()!=null)
            seekBar.getThumb().setColorFilter(GOLD,android.graphics.PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams sblp=new LinearLayout.LayoutParams(0,-2,1);
        sblp.leftMargin=dp(6); sblp.rightMargin=dp(6);
        seekRow.addView(seekBar,sblp);
        epgProgress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        epgProgress.setMax(1000); epgProgress.setProgress(0);
        if(epgProgress.getProgressDrawable()!=null)
            epgProgress.getProgressDrawable().setColorFilter(GOLD,android.graphics.PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams eplp=new LinearLayout.LayoutParams(0,dp(3),1);
        eplp.leftMargin=dp(14); eplp.rightMargin=dp(14);
        seekRow.addView(epgProgress,eplp);
        durView=tv("",12,GOLD,false); seekRow.addView(durView);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int prog,boolean fromUser){
                if(fromUser&&player!=null&&player.getDuration()>0)
                    posView.setText(Core.formatClock(player.getDuration()*prog/1000));
            }
            public void onStartTrackingTouch(SeekBar b){ seekDragging=true; if(fullscreen&&hideControls!=null) ui.removeCallbacks(hideControls); }
            public void onStopTrackingTouch(SeekBar b){
                seekDragging=false;
                if(player!=null&&player.getDuration()>0){
                    player.seekTo(player.getDuration()*b.getProgress()/1000);
                    saveResumeNow();
                }
                if(fullscreen) scheduleHideControls();
            }
        });
        panel.addView(seekRow);

        // Buttons: play / pause on the left, the rest on the right
        controlsRow=new LinearLayout(this); controlsRow.setOrientation(LinearLayout.HORIZONTAL);
        controlsRow.setGravity(Gravity.CENTER_VERTICAL);
        controlsRow.setPadding(dp(8),dp(2),dp(8),dp(6));
        playBtn=iconBtn(R.drawable.ic_pause,v->togglePlay());
        playBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(44),dp(44)));
        controlsRow.addView(playBtn);
        View sp=new View(this); controlsRow.addView(sp,new LinearLayout.LayoutParams(0,1,1));
        infoBtn=iconBtn(R.drawable.ic_info,v->showInfo()); infoBtn.setContentDescription("Info"); controlsRow.addView(infoBtn);
        // website videos only: open this video's page in the browser
        if(isWeb()){
            ImageView webBtn=iconBtn(R.drawable.ic_l_globe,v->openPage());
            webBtn.setContentDescription("Open in browser");
            controlsRow.addView(webBtn);
        }
        // speed button: each press changes the speed of the video, a long press opens the list
        holdBtn=tv("1x",13,Color.WHITE,true); holdBtn.setGravity(Gravity.CENTER); holdBtn.setMinWidth(dp(40));
        holdBtn.setPadding(dp(6),0,dp(6),0); holdBtn.setContentDescription("Playback speed");
        holdBtn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40F5B800),null,bg(Color.WHITE,19)));
        holdBtn.setOnClickListener(v->cycleSpeed()); holdBtn.setOnLongClickListener(v->{ pickSpeed(); return true; });
        controlsRow.addView(holdBtn,new LinearLayout.LayoutParams(-2,dp(37)));
        styleHoldBtn();
        // Download button (movies / episodes) with the size under it
        downloadWrap=new LinearLayout(this);
        downloadWrap.setOrientation(LinearLayout.VERTICAL);
        downloadWrap.setGravity(Gravity.CENTER);
        downloadBtn=iconBtn(R.drawable.ic_download,v->confirmDownload());
        downloadBtn.setContentDescription("Download");
        downloadWrap.addView(downloadBtn);
        downloadSizeView=tv("",10,GOLD,true);
        downloadSizeView.setGravity(Gravity.CENTER);
        downloadSizeView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams dslp=new LinearLayout.LayoutParams(dp(52),-2);
        dslp.topMargin=-dp(6);
        downloadWrap.addView(downloadSizeView,dslp);
        controlsRow.addView(downloadWrap);
        favBtn=iconBtn(R.drawable.ic_heart_border,v->toggleFav()); controlsRow.addView(favBtn);
        subBtn=iconBtn(R.drawable.ic_subtitle,v->pickTrack(C.TRACK_TYPE_TEXT,"Subtitles"));
        subBtn.setContentDescription("Subtitles"); controlsRow.addView(subBtn);
        audioBtn=iconBtn(R.drawable.ic_audio,v->pickTrack(C.TRACK_TYPE_AUDIO,"Audio track"));
        audioBtn.setContentDescription("Audio track"); controlsRow.addView(audioBtn);
        aspectBtn=iconBtn(R.drawable.ic_aspect,v->{ cycleAspect(); if(fullscreen) scheduleHideControls(); });
        aspectBtn.setContentDescription("Aspect ratio"); controlsRow.addView(aspectBtn);
        fsBtn=iconBtn(R.drawable.ic_fullscreen,v->toggleFullscreen());
        fsBtn.setContentDescription("Full screen"); controlsRow.addView(fsBtn);
        panel.addView(controlsRow);
        belowCol.addView(panel);

        // Episodes below the portrait player: season chips + episode list
        episodePanel=new LinearLayout(this); episodePanel.setOrientation(LinearLayout.VERTICAL);
        episodePanel.setVisibility(View.GONE);
        TextView epHead=tv("Episodes",14,GOLD,true);
        epHead.setPadding(dp(16),dp(8),dp(16),dp(2));
        episodePanel.addView(epHead);
        HorizontalScrollView chipScroll=new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        seasonChips=new LinearLayout(this); seasonChips.setOrientation(LinearLayout.HORIZONTAL);
        seasonChips.setPadding(dp(12),dp(4),dp(12),dp(6));
        chipScroll.addView(seasonChips);
        episodePanel.addView(chipScroll);
        episodeList=new ListView(this); episodeList.setDividerHeight(dp(1));
        episodeList.setBackgroundColor(BG); episodeList.setOverScrollMode(View.OVER_SCROLL_NEVER);
        episodeAdapter=new EpisodeAdapter();
        episodeList.setAdapter(episodeAdapter);
        episodePanel.addView(episodeList,new LinearLayout.LayoutParams(-1,0,1));
        belowCol.addView(episodePanel,new LinearLayout.LayoutParams(-1,0,1));

        epgScroll=new ScrollView(this);
        epgView=tv("EPG not available",13,MUTED,false);
        epgView.setPadding(dp(14),dp(10),dp(14),dp(16)); epgView.setLineSpacing(dp(2),1f);
        // website videos: under the info, more videos from the same website
        LinearLayout belowList=new LinearLayout(this); belowList.setOrientation(LinearLayout.VERTICAL);
        belowList.addView(epgView);
        relatedBox=new LinearLayout(this); relatedBox.setOrientation(LinearLayout.VERTICAL);
        belowList.addView(relatedBox);
        epgScroll.addView(belowList);
        belowCol.addView(epgScroll,new LinearLayout.LayoutParams(-1,0,1));
        buildRelated();
        root.addView(belowCol);

        setContentView(root);
        root.setOnApplyWindowInsetsListener((v,in)->{
            root.setPadding(0,fullscreen?0:in.getSystemWindowInsetTop(),0,0);
            return in;
        });
        applyOrientation(false);
        applyAspect(aspectLabel,false);
        cast=new CastSupport(this,new CastSupport.Listener(){
            public void onCastConnected(String device){
                if(isFinishing()||isDestroyed()) return;
                updateCastIcon();
                if(player!=null){ saveResumeNow(); player.pause(); }
                showOverlay("Playing on "+device);
            }
            public void onCastDisconnected(){
                if(isFinishing()||isDestroyed()) return;
                updateCastIcon(); showOverlay("Chromecast disconnected");
            }
            public void onCastMessage(String message){
                if(isFinishing()||isDestroyed()) return;
                updateCastIcon(); showOverlay(message);
            }
        });
        startClock(); startSleepTimer();
        bgSound="On".equals(store.pref("bg_sound","Off"));
        updateFavIcon();
        initialized=true;
        if(url==null||url.trim().isEmpty()){
            showError("This channel stream link is empty. Reload the playlist and try again.");
            titleView.setText(title==null?"":title);
        } else start(url,title,streamId);
    }
    /** Queue lists must all match qUrls, with no nulls and a valid index,
        whatever the Intent/process state handed us. */
    void normalizeQueue(){
        if(qUrls==null){ qIndex=0; return; }
        int n=qUrls.size();
        qTitles=padStrings(qTitles,n,title);
        qIds=padStrings(qIds,n,streamId);
        qKeys=padStrings(qKeys,n,key);
        qKinds=padStrings(qKinds,n,kind);
        qLogos=padStrings(qLogos,n,logo);
        qSeasons=padInts(qSeasons,n);
        qEpisodes=padInts(qEpisodes,n);
        for(int i=0;i<n;i++) if(qUrls.get(i)==null) qUrls.set(i,"");
        qIndex=n==0?0:Math.max(0,Math.min(qIndex,n-1));
    }
    ArrayList<String> padStrings(ArrayList<String> in,int n,String fill){
        ArrayList<String> out=in==null?new ArrayList<>():new ArrayList<>(in);
        while(out.size()<n) out.add(fill==null?"":fill);
        for(int i=0;i<out.size();i++) if(out.get(i)==null) out.set(i,"");
        return out;
    }
    ArrayList<Integer> padInts(ArrayList<Integer> in,int n){
        ArrayList<Integer> out=in==null?new ArrayList<>():new ArrayList<>(in);
        while(out.size()<n) out.add(0);
        for(int i=0;i<out.size();i++) if(out.get(i)==null) out.set(i,0);
        return out;
    }
    Button mkBtn(String s,View.OnClickListener l){
        Button b=new Button(this); b.setText(s); b.setAllCaps(false); b.setTextColor(Color.BLACK);
        b.setTextSize(13); b.setOnClickListener(l); b.setFocusable(true);
        b.setBackground(bg(GOLD,10)); b.setStateListAnimator(null);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
        lp.leftMargin=dp(4); lp.rightMargin=dp(4); lp.topMargin=dp(8); b.setLayoutParams(lp);
        return b;
    }
    /** Small pill for the error card: icon + short word, all four fit on one line. */
    TextView errPill(int icon,String label,View.OnClickListener l){
        TextView t=tv(label,12,Color.WHITE,true); t.setGravity(Gravity.CENTER);
        t.setPadding(dp(10),dp(7),dp(11),dp(7)); t.setSingleLine(); t.setFocusable(true);
        android.graphics.drawable.Drawable d=getDrawable(icon);
        if(d!=null){ d=d.mutate(); d.setTint(GOLD); d.setBounds(0,0,dp(15),dp(15)); t.setCompoundDrawables(d,null,null,null); t.setCompoundDrawablePadding(dp(5)); }
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40F5B800),bgStroke(0xFF2A2C34,0xFF3A3C45,16),null));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2); lp.leftMargin=dp(3); lp.rightMargin=dp(3);
        t.setLayoutParams(lp); t.setOnClickListener(l);
        return t;
    }
    String boundKey(String k){
        return "Current playlist".equals(store.pref("video_binding","Current playlist"))
            &&!playlistId.isEmpty() ? k+"_"+playlistId : k+"_all";
    }
    String boundPref(String k,String def){ return store.pref(boundKey(k),def); }
    void saveBound(String k,String v){ store.setPref(boundKey(k),v); }
    void applyAspect(String label,boolean announce){
        aspectLabel=label;
        view.setResizeMode("Fill".equals(label)?AspectRatioFrameLayout.RESIZE_MODE_FILL
            :"Zoom".equals(label)?AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            :AspectRatioFrameLayout.RESIZE_MODE_FIT);
        zoomPicture();
        if(announce){ showOverlay("Aspect: "+label); saveBound(tallFull?"aspect_tall":fullscreen?"aspect_full":"aspect",label); }
    }
    /** Zoom on a video that has the shape of its frame already would change nothing: it is enlarged a little then. */
    void zoomPicture(){
        View box=view==null?null:view.findViewById(androidx.media3.ui.R.id.exo_content_frame); if(box==null) return;
        float z=1f;
        if("Zoom".equals(aspectLabel)&&!tallFull&&player!=null&&videoFrame.getHeight()>0){
            androidx.media3.common.VideoSize vs=player.getVideoSize();
            if(vs.width>0&&vs.height>0){
                float a=vs.width*vs.pixelWidthHeightRatio/vs.height, b=videoFrame.getWidth()/(float)videoFrame.getHeight(), gain=Math.max(a/b,b/a);
                if(gain<1.2f) z=1.25f/gain;
            }
        }
        box.setScaleX(z); box.setScaleY(z);
    }
    /** Rotate/fullscreen par bhi aspect yahin se set ho jata hai. */
    void cycleAspect(){
        String[] opts={"Fit","Fill","Zoom"};
        int i=java.util.Arrays.asList(opts).indexOf(aspectLabel);
        applyAspect(opts[(i+1)%opts.length],true);
    }
    void startClock(){
        // Full-screen shows the time (and remaining time); portrait shows
        // no time over the video.
        updateFsTime();
        clockTick=new Runnable(){ public void run(){
            updateFsTime();
            ui.postDelayed(this,1000);
        }};
        clockTick.run();
    }
    void startSleepTimer(){
        int mins=Core.sleepMinutes(store.pref("sleep_timer","Off"));
        if(mins<=0) return;
        sleepCheck=new Runnable(){ public void run(){
            if(System.currentTimeMillis()-lastActivityAt>=mins*60_000L){
                fadeOutAndPause();
                return;
            }
            ui.postDelayed(this,15000);
        }};
        ui.postDelayed(sleepCheck,15000);
    }
    /** Sleep timer: sound goes down slowly over 10 s, then the video stops. A touch cancels it. */
    void fadeOutAndPause(){
        if(player==null) return;
        final long armed=lastActivityAt;
        showOverlay("Sleep timer: stopping…");
        for(int i=1;i<=20;i++){
            final int k=i;
            ui.postDelayed(()->{
                if(player==null||isFinishing()||isDestroyed()) return;
                if(lastActivityAt!=armed){ player.setVolume(muted?0f:1f); startSleepTimer(); return; } // user is awake
                player.setVolume(muted?0f:Math.max(0f,1f-k/20f));
                if(k==20){
                    player.pause(); player.setVolume(muted?0f:1f);
                    showOverlay("Sleep timer: video stopped");
                    Toast.makeText(PlayerActivity.this,"Sleep timer — video stopped",Toast.LENGTH_LONG).show();
                }
            },i*500L);
        }
    }
    static boolean isNetError(PlaybackException e){
        int c=e.errorCode;
        return c==PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            ||c==PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            ||c==PlaybackException.ERROR_CODE_IO_UNSPECIFIED
            ||c==PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
            ||c==PlaybackException.ERROR_CODE_TIMEOUT
            ||c==PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
            ||c==PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS;
    }
    /** Volume 0–200%: up to 100% is the phone volume, above it the sound is boosted. */
    int volumeLevel(){
        if(audio==null) return 100;
        int max=Math.max(1,audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        int v=Math.round(audio.getStreamVolume(AudioManager.STREAM_MUSIC)*100f/max);
        return v>=100?100+boost:v;
    }
    void setVolumeLevel(int level){
        if(audio==null) return;
        level=Math.max(0,Math.min(200,level));
        int max=Math.max(1,audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        if(level<=100){ audio.setStreamVolume(AudioManager.STREAM_MUSIC,Math.round(level*max/100f),0); boost=0; }
        else { audio.setStreamVolume(AudioManager.STREAM_MUSIC,max,0); boost=level-100; }
        applyBoost();
        if(level>0&&muted){ muted=false; if(player!=null) player.setVolume(1f);
            if(muteBtn!=null) muteBtn.setImageResource(R.drawable.ic_volume); }
        showOverlay("Volume  "+level+"%"+(level>100?"  🔊":""));
    }
    void applyBoost(){
        styleSpeaker();
        try{
            if(player==null) return;
            int sid=player.getAudioSessionId();
            if(sid==C.AUDIO_SESSION_ID_UNSET||sid==0){ return; }
            if(loud==null||loudSid!=sid){
                if(loud!=null) try{ loud.release(); }catch(Throwable ignored){}
                loud=null; if(boost<=0) return;
                loud=new android.media.audiofx.LoudnessEnhancer(sid); loudSid=sid;
            }
            loud.setTargetGain(boost*12); // +12 dB at 200%
            loud.setEnabled(boost>0);
        }catch(Throwable ignored){}
    }
    @Override protected void onUserLeaveHint(){
        super.onUserLeaveHint();
        // Home while a video plays: keep watching in a small window
        if(leaveByApp||Build.VERSION.SDK_INT<26||player==null||!player.isPlaying()) return;
        if(cast!=null&&cast.isConnected()) return;
        if(!"On".equals(store.pref("auto_pip","Off"))) return; // off by default (Settings → Auto picture-in-picture)
        if(isInPictureInPictureMode()) return;
        enterPip();
    }
    @Override protected void onStop(){
        super.onStop();
        if(player!=null&&!isChangingConfigurations()) stoppedAt=System.currentTimeMillis();
        // PiP window closed (or app left without PiP): no sound in the background
        if(player!=null&&!isChangingConfigurations()){
            // the call screen covered the player: keep the video going (muted), it is not leaving the app
            if(callMuted&&inCall()){ try{ saveResumeNow(); }catch(Throwable ignored){} return; }
            if(bgSound){ try{ saveResumeNow(); }catch(Throwable ignored){} BgSound.start(this); return; } // Tools → Background sound: notification with Pause / Close
            try{ saveResumeNow(); player.pause(); }catch(Throwable ignored){}
        }
    }
    /** Portrait: header + 16:9 video + EPG neeche. Landscape: video full, controls overlay. */
    void applyOrientation(boolean land){
        if(root==null||headerBar==null||belowCol==null||videoFrame==null) return;
        // In the small window (PiP) only the video shows: its size change must not bring the controls back
        if(Build.VERSION.SDK_INT>=24&&isInPictureInPictureMode()){
            headerBar.setVisibility(View.GONE); belowCol.setVisibility(View.GONE);
            if(centerPlay!=null) centerPlay.setVisibility(View.GONE);
            videoFrame.setLayoutParams(new FrameLayout.LayoutParams(-1,-1));
            if(hideControls!=null) ui.removeCallbacks(hideControls);
            return;
        }
        fullscreen=land;
        updateFsTime();
        // Rotate par additional settings wala default scaling lagega,
        // phir aspect button se kabhi bhi badal sakte ho
        if(view!=null) applyAspect(tallFull?boundPref("aspect_tall","Zoom"):boundPref(land?"aspect_full":"aspect",
            store.pref(land?"scaling_fullscreen":"scaling_window","Fit")),false); // upright full screen: no black edges
        if(land) root.setPadding(0,0,0,0);
        int w=getResources().getDisplayMetrics().widthPixels;
        int h=getResources().getDisplayMetrics().heightPixels;
        if(fsBtn!=null) fsBtn.setImageResource(land?R.drawable.ic_fullscreen_exit:R.drawable.ic_fullscreen);
        styleInfoTitle();
        // the video uses the whole screen in landscape, also beside a camera notch
        try{ if(Build.VERSION.SDK_INT>=28){ WindowManager.LayoutParams wl=getWindow().getAttributes();
            wl.layoutInDisplayCutoutMode=land?WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                :WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            getWindow().setAttributes(wl); } }catch(Throwable ignored){}
        if(land){
            headerBar.setVisibility(View.GONE);
            epgScroll.setVisibility(View.GONE);
            episodePanel.setVisibility(View.GONE);
            videoFrame.setLayoutParams(new FrameLayout.LayoutParams(-1,-1));
            // a floating rounded panel at the bottom middle (logo, name, programme, time, buttons)
            int lw=tallFull?Math.min(w,h):Math.max(w,h);
            placeEdgeItems(lw,tallFull?Math.max(w,h):Math.min(w,h));
            int pw=tallFull?lw-dp(16):Math.min(dp(760),(int)(lw*0.80f));
            FrameLayout.LayoutParams blp=new FrameLayout.LayoutParams(pw,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
            blp.bottomMargin=dp(tallFull?28:12);
            belowCol.setLayoutParams(blp);
            belowCol.setBackgroundColor(Color.TRANSPARENT);
            panel.setBackground(bg(0xE6262830,14));
            menuRow.setVisibility(View.VISIBLE);
            landTitle.setVisibility(View.VISIBLE);
            landLogo.setVisibility(logo!=null&&!logo.isEmpty()?View.VISIBLE:View.GONE);
            infoBar.setVisibility(View.VISIBLE);
            belowCol.setVisibility(controlsShown&&!locked?View.VISIBLE:View.GONE);
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                |View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                |View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            if(controlsShown) scheduleHideControls();
        } else {
            menuRow.setVisibility(View.GONE);
            landTitle.setVisibility(View.GONE);
            landLogo.setVisibility(View.GONE);
            panel.setBackgroundColor(PANEL);
            headerBar.setVisibility(locked?View.GONE:View.VISIBLE);
            infoBar.setVisibility(View.VISIBLE);
            refreshBelow();
            int pw=Math.min(w,h), ph=Math.max(w,h);
            int videoH=tall?(int)(ph*0.56f):Math.min(pw*9/16,ph/2); // an upright video gets more room
            placeEdgeItems(pw,videoH);
            FrameLayout.LayoutParams vlp=new FrameLayout.LayoutParams(-1,videoH);
            vlp.topMargin=dp(46);
            videoFrame.setLayoutParams(vlp);
            FrameLayout.LayoutParams blp=new FrameLayout.LayoutParams(-1,-1);
            blp.topMargin=dp(46)+videoH;
            belowCol.setLayoutParams(blp);
            belowCol.setBackgroundColor(BG);
            belowCol.setVisibility(locked?View.GONE:View.VISIBLE);
            controlsShown=true;
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            if(hideControls!=null) ui.removeCallbacks(hideControls);
            root.requestApplyInsets();
        }
    }
    /** Portrait: the programme (movies: their name). Landscape: name on top in white, programme under it in gold. */
    void styleInfoTitle(){
        if(infoTitle==null) return;
        infoTitle.setTextColor(fullscreen?GOLD:Color.WHITE);
        infoTitle.setTextSize((fullscreen?13:14)*uiTextScale);
        if(isVod()){
            String t=title==null?"":title;
            String label=catchup?"Catch-up":hasEpisodes()?Core.episodeLabel(seasonAt(qIndex),episodeAt(qIndex)):"Movie";
            infoTitle.setText(fullscreen?label:(t.isEmpty()?label:t));
        }
    }
    void scheduleHideControls(){
        if(hideControls!=null) ui.removeCallbacks(hideControls);
        hideControls=()->{ if(fullscreen&&!seekDragging){ controlsShown=false; belowCol.setVisibility(View.GONE); } };
        int secs=Core.infoPanelSeconds(store.pref("info_panel_duration","4 seconds"));
        if(secs>0) ui.postDelayed(hideControls,Math.min(3,secs)*1000L); // controls stay 3 seconds at most
    }
    void showControlsBriefly(){
        if(!fullscreen||locked) return;
        controlsShown=true; belowCol.setVisibility(View.VISIBLE); scheduleHideControls();
    }
    // tall = the video is higher than wide; tallFull = full screen without turning the phone
    boolean tall=false, tallFull=false;
    void videoShape(androidx.media3.common.VideoSize vs){
        if(vs.width<=0||vs.height<=0) return;
        boolean t=vs.height>vs.width*vs.pixelWidthHeightRatio*1.1f; if(t==tall) return;
        tall=t;
        if(fullscreen){ // the next video has the other shape: full screen follows it
            tallFull=t;
            setRequestedOrientation(t?ActivityInfo.SCREEN_ORIENTATION_PORTRAIT:ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        applyOrientation(fullscreen);
    }
    void toggleFullscreen(){
        if(fullscreen){
            tallFull=false;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            applyOrientation(false);
        } else if(tall){ // an upright video fills the upright phone
            tallFull=true;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            controlsShown=true; applyOrientation(true);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            controlsShown=true; applyOrientation(true);
        }
    }
    @Override public void onConfigurationChanged(Configuration c){
        super.onConfigurationChanged(c);
        applyOrientation(tallFull||c.orientation==Configuration.ORIENTATION_LANDSCAPE);
    }
    @Override public void onBackPressed(){
        if(fullscreen){ toggleFullscreen(); return; }
        exitToMini();
        super.onBackPressed();
    }

    boolean isVod(){ return catchup||(kind!=null&&(kind.equals("movie")||kind.equals("episode")||kind.equals("series"))); }
    boolean isLiveNow(){ return !catchup&&kind!=null&&kind.equals("live"); }
    boolean hasEpisodes(){
        return qUrls!=null&&qUrls.size()>1&&kind!=null
            &&(kind.equals("episode")||kind.equals("series"));
    }
    int seasonAt(int i){ return qSeasons!=null&&i<qSeasons.size()&&qSeasons.get(i)!=null?qSeasons.get(i):0; }
    int episodeAt(int i){ return qEpisodes!=null&&i<qEpisodes.size()&&qEpisodes.get(i)!=null?qEpisodes.get(i):0; }
    String keyAt(int i){
        if(qKeys!=null&&i<qKeys.size()) return qKeys.get(i);
        return "live:"+(qIds!=null&&i<qIds.size()?qIds.get(i):"")+":"+(qUrls!=null&&i<qUrls.size()?qUrls.get(i):"");
    }
    void saveResumeNow(){
        if(player==null||store==null||!isVod()||key==null||catchup) return;
        try{
            long pos=player.getCurrentPosition(), dur=player.getDuration();
            if(dur<0) dur=0;
            store.setResume(key,pos,dur);
            if(seriesKey!=null&&!seriesKey.isEmpty())
                store.setSeriesLast(seriesKey,streamId,seasonAt(qIndex),episodeAt(qIndex),pos,dur);
        }catch(Throwable ignored){}
    }
    void refreshBelow(){
        boolean eps=hasEpisodes();
        episodePanel.setVisibility(eps&&!fullscreen?View.VISIBLE:View.GONE);
        // landscape: only the floating panel (a guide list here stretched the panel over the video after a channel change)
        epgScroll.setVisibility(eps||fullscreen?View.GONE:View.VISIBLE);
        // one time row for both: movies get the seek bar, live gets the programme bar
        seekRow.setVisibility(View.VISIBLE);
        seekBar.setVisibility(isVod()?View.VISIBLE:View.GONE);
        epgProgress.setVisibility(isVod()?View.GONE:View.VISIBLE);
        if(eps){ buildSeasonChips(); episodeAdapter.refilter(); }
    }
    void buildSeasonChips(){
        seasonChips.removeAllViews();
        java.util.TreeSet<Integer> seasons=new java.util.TreeSet<>();
        if(qSeasons!=null) for(Integer s2:qSeasons) if(s2!=null&&s2>0) seasons.add(s2);
        if(seasons.size()<=1){ seasonChips.setVisibility(View.GONE); selectedSeason=0; return; }
        seasonChips.setVisibility(View.VISIBLE);
        java.util.List<Integer> opts=new java.util.ArrayList<>();
        opts.add(0); opts.addAll(seasons);
        for(int s2:opts){
            boolean sel=selectedSeason==s2;
            TextView chip=tv(s2==0?"All":"Season "+s2,13,sel?Color.BLACK:Color.WHITE,sel);
            chip.setPadding(dp(14),dp(7),dp(14),dp(7)); chip.setFocusable(true);
            chip.setBackground(bg(sel?GOLD:ROW,16));
            LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(-2,-2);
            clp.rightMargin=dp(8); chip.setLayoutParams(clp);
            chip.setOnClickListener(v->{ selectedSeason=s2; buildSeasonChips(); episodeAdapter.refilter(); });
            seasonChips.addView(chip);
        }
    }
    class EpisodeAdapter extends BaseAdapter{
        java.util.List<Integer> idx=new java.util.ArrayList<>();
        void refilter(){
            idx.clear();
            if(qTitles!=null) for(int i=0;i<qTitles.size();i++)
                if(selectedSeason==0||seasonAt(i)==selectedSeason) idx.add(i);
            notifyDataSetChanged();
            int cur=idx.indexOf(qIndex);
            if(cur>=0) episodeList.post(()->episodeList.setSelection(Math.max(0,cur-1)));
        }
        public int getCount(){ return idx.size(); }
        public Object getItem(int i){ return idx.get(i); }
        public long getItemId(int i){ return idx.get(i); }
        class EHolder{ TextView name,sub; ProgressBar prog; ImageView play; int qi=-1; }
        public View getView(int pos,View convert,ViewGroup parent){
            if(pos<0||pos>=idx.size()) return new View(PlayerActivity.this);
            int qi=idx.get(pos);
            if(qTitles==null||qi<0||qi>=qTitles.size()) return new View(PlayerActivity.this);
            EHolder h; LinearLayout row;
            if(convert instanceof LinearLayout&&convert.getTag() instanceof EHolder){
                row=(LinearLayout)convert; h=(EHolder)convert.getTag();
            } else {
                h=new EHolder();
                row=new LinearLayout(PlayerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16),dp(9),dp(12),dp(9)); row.setFocusable(true);
                h.play=smallIcon(R.drawable.ic_play,MUTED,20);
                LinearLayout.LayoutParams plp=new LinearLayout.LayoutParams(dp(20),dp(20));
                plp.rightMargin=dp(12); h.play.setLayoutParams(plp);
                row.addView(h.play);
                LinearLayout col=new LinearLayout(PlayerActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                h.name=tv("",15,Color.WHITE,false); h.name.setMaxLines(1);
                h.name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                h.sub=tv("",12,MUTED,false);
                h.prog=new ProgressBar(PlayerActivity.this,null,android.R.attr.progressBarStyleHorizontal);
                h.prog.setMax(1000); h.prog.setVisibility(View.GONE);
                if(h.prog.getProgressDrawable()!=null)
                    h.prog.getProgressDrawable().setColorFilter(GOLD,android.graphics.PorterDuff.Mode.SRC_IN);
                col.addView(h.name); col.addView(h.sub);
                LinearLayout.LayoutParams pplp=new LinearLayout.LayoutParams(-1,dp(3));
                pplp.topMargin=dp(4); col.addView(h.prog,pplp);
                row.addView(col,new LinearLayout.LayoutParams(0,-2,1));
                row.setTag(h);
                row.setOnClickListener(v->{ if(h.qi>=0) playQueueIndex(h.qi); });
            }
            h.qi=qi;
            boolean playing=qi==qIndex;
            row.setBackgroundColor(playing?0xFF2E2A1A:ROW);
            h.play.setImageResource(playing?R.drawable.ic_pause:R.drawable.ic_play);
            h.play.setColorFilter(playing?GOLD:MUTED);
            String label=Core.episodeLabel(seasonAt(qi),episodeAt(qi));
            String t=qTitles.get(qi);
            h.name.setText(t==null||t.isEmpty()?label:t);
            h.name.setTextColor(playing?GOLD:Color.WHITE);
            long rpos=store.resume(keyAt(qi)), rdur=store.resumeDuration(keyAt(qi));
            double frac=playing&&player!=null&&player.getDuration()>0
                ?Core.resumeFraction(player.getCurrentPosition(),player.getDuration())
                :Core.resumeFraction(rpos,rdur);
            if(playing) h.sub.setText("Now playing"+(frac>0.01?"  •  "+Math.round(frac*100)+"%":""));
            else if(store.isWatched(keyAt(qi))) h.sub.setText(label+"  •  ✓ Watched");
            else if(Core.resumeWorthwhile(rpos,rdur))
                h.sub.setText(label+"  •  Resume "+Core.formatClock(rpos)
                    +(frac>0.01?"  •  "+Math.round(frac*100)+"%":""));
            else h.sub.setText(label);
            h.sub.setTextColor(playing?GOLD:MUTED);
            if(frac>0.01){ h.prog.setVisibility(View.VISIBLE); h.prog.setProgress((int)(frac*1000)); }
            else h.prog.setVisibility(View.GONE);
            return row;
        }
    }
    int introSeconds(){
        String v=store.pref("skip_intro","85 seconds");
        if(v.equals("Off")) return 0;
        try{ return Integer.parseInt(v.replaceAll("[^0-9]","")); }catch(Exception e){ return 0; }
    }
    /** Episodes: "Skip intro" in the first minutes, "Next episode in 10…" near the end. */
    void updateNextAndSkip(long pos,long dur){
        boolean pip=Build.VERSION.SDK_INT>=24&&isInPictureInPictureMode();
        if(!hasEpisodes()||pip||locked){
            if(nextCard!=null) nextCard.setVisibility(View.GONE);
            if(skipBtn!=null) skipBtn.setVisibility(View.GONE);
            return;
        }
        ensureNextSkipViews();
        int intro=introSeconds();
        boolean showSkip=intro>0&&introSkippedAt!=qIndex&&pos>2000&&pos<Math.min(240_000L,dur/3)&&pos<intro*1000L;
        skipBtn.setVisibility(showSkip?View.VISIBLE:View.GONE);
        long left=dur-pos;
        boolean hasNext=qIndex+1<(qUrls==null?0:qUrls.size());
        boolean sleepStop="End of episode".equals(store.pref("sleep_timer","Off"));
        if(hasNext&&!sleepStop&&nextCancelledAt!=qIndex&&dur>60_000&&left<=10_000&&left>0){
            int secs=(int)Math.max(1,(left+999)/1000);
            String lab=Core.episodeLabel(seasonAt(qIndex+1),episodeAt(qIndex+1));
            nextText.setText("Next: "+lab+" in "+secs);
            nextCard.setVisibility(View.VISIBLE);
        } else nextCard.setVisibility(View.GONE);
    }
    void ensureNextSkipViews(){
        if(nextCard!=null) return;
        nextCard=new LinearLayout(this); nextCard.setOrientation(LinearLayout.HORIZONTAL);
        nextCard.setGravity(Gravity.CENTER_VERTICAL);
        nextCard.setBackground(bg(0xE61B1C26,12)); nextCard.setPadding(dp(12),dp(6),dp(6),dp(6));
        nextText=tv("",13,Color.WHITE,true); nextCard.addView(nextText);
        TextView now=tv("▶ Play",13,Color.BLACK,true);
        now.setBackground(bg(GOLD,10)); now.setPadding(dp(10),dp(5),dp(10),dp(5));
        LinearLayout.LayoutParams nlp=new LinearLayout.LayoutParams(-2,-2); nlp.leftMargin=dp(10);
        now.setOnClickListener(v->{ nextCard.setVisibility(View.GONE); saveResumeNow(); lastStepAt=0; step(1); });
        nextCard.addView(now,nlp);
        TextView x=tv("✕",15,MUTED,true); x.setPadding(dp(10),dp(4),dp(6),dp(4));
        x.setOnClickListener(v->{ nextCancelledAt=qIndex; nextCard.setVisibility(View.GONE); });
        nextCard.addView(x);
        nextCard.setVisibility(View.GONE);
        FrameLayout.LayoutParams clp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.RIGHT);
        clp.rightMargin=dp(12); clp.bottomMargin=dp(44);
        videoFrame.addView(nextCard,clp);
        skipBtn=tv("Skip intro  ⏭",13,Color.WHITE,true);
        skipBtn.setBackground(bgStroke(0xCC1B1C26,GOLD,10)); skipBtn.setPadding(dp(12),dp(7),dp(12),dp(7));
        skipBtn.setOnClickListener(v->{
            if(player==null) return;
            introSkippedAt=qIndex;
            long to=Math.max(player.getCurrentPosition(),introSeconds()*1000L);
            player.seekTo(to); skipBtn.setVisibility(View.GONE);
            showOverlay("Intro skipped");
        });
        skipBtn.setVisibility(View.GONE);
        FrameLayout.LayoutParams slp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.RIGHT);
        slp.rightMargin=dp(12); slp.bottomMargin=dp(44);
        videoFrame.addView(skipBtn,slp);
    }
    final java.util.concurrent.ExecutorService thumbIo=java.util.concurrent.Executors.newFixedThreadPool(3);
    void loadThumb(String url,ImageView img){
        if(url==null||url.isEmpty()) return;
        thumbIo.execute(()->{ try{
            java.net.HttpURLConnection c=Core.openFollowingRedirects(url,"Mozilla/5.0",null);
            android.graphics.Bitmap b;
            try(java.io.InputStream in=Core.bodyStream(c)){
                android.graphics.BitmapFactory.Options op=new android.graphics.BitmapFactory.Options(); op.inSampleSize=2;
                b=android.graphics.BitmapFactory.decodeStream(in,null,op); }
            if(b!=null) ui.post(()->{ if(!isDestroyed()) img.setImageBitmap(b); });
        }catch(Throwable ignored){} });
    }
    /** Movies: rating, year, genre, plot and cast under the player. */
    void loadMovieInfo(){
        if(iServer==null||streamId==null||streamId.isEmpty()) return;
        final String sid=streamId; final int gen=playGen;
        epgView.setText("Loading movie info…");
        try{ epgIo.execute(()->{ try{
            Core.Playlist p=new Core.Playlist(); p.server=iServer; p.user=iUser; p.pass=iPass; p.type="xtream";
            if(userAgent!=null&&!userAgent.trim().isEmpty()){ p.defaultUa=false; p.userAgent=userAgent; }
            String[] info=new Core.Xtream(p).vodInfo(sid);
            ui.post(()->{
                if(gen!=playGen||!sid.equals(streamId)||isFinishing()||isDestroyed()) return;
                if(info[0].isEmpty()){ epgView.setText("No movie details from the server"); return; }
                epgView.setText(info[0]); // only the movie info: no trailer, a tap does nothing
                epgView.setTextColor(Color.WHITE);
                epgView.setOnClickListener(null); epgView.setClickable(false);
            });
          }catch(Throwable ignored){} }); }catch(Throwable ignored){}
    }
    void showStreamInfo(){
        StringBuilder sb=new StringBuilder();
        try{
            androidx.media3.common.Format v=player==null?null:player.getVideoFormat();
            androidx.media3.common.Format a=player==null?null:player.getAudioFormat();
            if(v!=null){
                sb.append("Video: ").append(v.width).append("×").append(v.height);
                sb.append("  (").append(v.height).append("p)");
                if(v.frameRate>0) sb.append("\nFrame rate: ").append(Math.round(v.frameRate)).append(" fps");
                sb.append("\nVideo codec: ").append(codecName(v.sampleMimeType,v.codecs));
                if(v.bitrate>0) sb.append("\nVideo bitrate: ").append(String.format(java.util.Locale.US,"%.1f Mbps",v.bitrate/1e6));
            } else sb.append("Video: not known yet");
            if(a!=null){
                sb.append("\n\nAudio codec: ").append(codecName(a.sampleMimeType,a.codecs));
                if(a.channelCount>0) sb.append("\nChannels: ").append(a.channelCount==2?"Stereo":a.channelCount==1?"Mono":a.channelCount==6?"5.1":String.valueOf(a.channelCount));
                if(a.sampleRate>0) sb.append("\nSample rate: ").append(a.sampleRate/1000f).append(" kHz");
                if(a.bitrate>0) sb.append("\nAudio bitrate: ").append(a.bitrate/1000).append(" kbps");
                if(a.language!=null&&!a.language.isEmpty()&&!"und".equals(a.language)) sb.append("\nLanguage: ").append(a.language);
            }
            if(player!=null) sb.append("\n\nBuffered: ").append(player.getTotalBufferedDuration()/1000).append(" s");
            String low=url==null?"":url.toLowerCase(java.util.Locale.ROOT);
            sb.append("\nStream: ").append(low.contains(".m3u8")?"HLS":low.contains(".ts")?"MPEG-TS":low.contains(".mkv")?"MKV":low.contains(".mp4")?"MP4":"other")
              .append(catchup?"  (catch-up)":"");
            sb.append("\nVolume: ").append(volumeLevel()).append("%");
        }catch(Throwable t){ sb.append("Not available"); }
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Stream info")
            .setMessage(sb.toString()).setPositiveButton("OK",null));
    }
    static String codecName(String mime,String codecs){
        String m=mime==null?"":mime;
        String n=m.contains("avc")?"H.264":m.contains("hevc")?"H.265 (HEVC)":m.contains("av01")?"AV1":m.contains("vp9")?"VP9"
            :m.contains("mp4a")||m.contains("aac")?"AAC":m.contains("ac3")&&!m.contains("eac3")?"Dolby AC-3":m.contains("eac3")?"Dolby E-AC-3"
            :m.contains("mpeg")&&m.startsWith("audio")?"MP3/MPEG audio":m.contains("opus")?"Opus":m.isEmpty()?"unknown":m;
        return n+(codecs!=null&&!codecs.isEmpty()?"  ["+codecs+"]":"");
    }
    /** Every episode of the season on screen goes into the download queue. */
    void downloadSeason(){
        int season=selectedSeason!=0?selectedSeason:seasonAt(qIndex);
        java.util.List<Integer> idx=new java.util.ArrayList<>();
        for(int i=0;i<qUrls.size();i++) if(season==0||seasonAt(i)==season) idx.add(i);
        if(idx.isEmpty()) return;
        Downloads dm=Downloads.get(this);
        String msg=idx.size()+" episodes"+(season>0?" of season "+season:"")+" will be added to the download queue."
            +(dm.wifiOnly()?"\n\nWi-Fi only is on: on mobile data they wait for Wi-Fi.":"");
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Download season")
            .setMessage(msg).setPositiveButton("Download",(d,w)->{
                requestDownloadPermissions();
                for(int i:idx){
                    String t=(seriesTitle==null?"":seriesTitle+" — ")+(qTitles!=null&&i<qTitles.size()?qTitles.get(i):"Episode");
                    dm.enqueue(t,"episode",qUrls.get(i),userAgent,playlistId,playlistName,keyAt(i),
                        qLogos!=null&&i<qLogos.size()?qLogos.get(i):logo);
                }
                Toast.makeText(this,idx.size()+" episodes queued — see the download manager",Toast.LENGTH_LONG).show();
                updateDownloadBtn();
            }).setNegativeButton("Cancel",null));
    }
    // ---- catch-up ----
    void showCatchup(){
        if(iServer==null||streamId==null||streamId.isEmpty()) return;
        final String sid=streamId; final int days=archiveDays;
        Toast.makeText(this,"Loading past programmes…",Toast.LENGTH_SHORT).show();
        try{ epgIo.execute(()->{
            Core.Playlist p=new Core.Playlist(); p.server=iServer; p.user=iUser; p.pass=iPass; p.type="xtream";
            if(userAgent!=null&&!userAgent.trim().isEmpty()){ p.defaultUa=false; p.userAgent=userAgent; }
            java.util.List<String[]> list=new Core.Xtream(p).archiveList(sid,days);
            ui.post(()->{
                if(isFinishing()||isDestroyed()||!sid.equals(streamId)) return;
                if(list.isEmpty()){ Toast.makeText(this,"No past programmes from the server for this channel",Toast.LENGTH_LONG).show(); return; }
                String[] labels=new String[list.size()];
                for(int i=0;i<labels.length;i++) labels[i]=list.get(i)[0];
                showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Catch-up — "+(title==null?"":title))
                    .setItems(labels,(d,w)->playCatchup(list.get(w)))
                    .setNegativeButton("Close",null));
            });
        }); }catch(Throwable ignored){}
    }
    void playCatchup(String[] prog){
        String u=Core.timeshiftUrl(iServer,iUser,iPass,streamId,prog[1],Integer.parseInt(prog[2]));
        if(u.isEmpty()) return;
        if(!catchup){ liveUrl=url; liveTitle=title; liveId=streamId; }
        String sid=streamId;
        start(u,(prog[3].isEmpty()?"Catch-up":prog[3]),sid);
        catchup=true; // after start(): start() resets per-stream state
        refreshBelow(); styleInfoTitle();
        showOverlay("Catch-up: "+prog[0]);
    }
    void backToLive(){
        catchup=false;
        if(liveUrl!=null) start(liveUrl,liveTitle,liveId);
        refreshBelow();
    }
    // ---- mini player: Back keeps the video playing small on the list screen ----
    void exitToMini(){
        try{
            if(!"On".equals(store.pref("mini_player","On"))||player==null||!ready||catchup) return;
            if(getIntent().getBooleanExtra("noMini",false)) return; // PiP only for this stream
            if(cast!=null&&cast.isConnected()) return;
            if(Build.VERSION.SDK_INT>=24&&isInPictureInPictureMode()) return;
            if(url==null||url.startsWith("file:")) return;
            saveResumeNow();
            Intent in=new Intent(getIntent());
            in.putExtra("url",url); in.putExtra("title",title); in.putExtra("streamId",streamId);
            in.putExtra("key",key); in.putExtra("kind",kind); in.putExtra("qIndex",qIndex);
            in.putExtra("logo",logo==null?"":logo); in.putExtra("archive",archiveDays);
            Core.MiniHolder.intent=in; Core.MiniHolder.url=url;
            Core.MiniHolder.title=hasEpisodes()&&seriesTitle!=null?seriesTitle+" — "+title:title;
            Core.MiniHolder.ua=userAgent; Core.MiniHolder.key=key; Core.MiniHolder.logo=logo;
            Core.MiniHolder.live=!isVod();
            Core.MiniHolder.pos=isVod()?player.getCurrentPosition():0;
            player.pause(); wasPlaying=false;
        }catch(Throwable ignored){}
    }
    // ---- multi-view ----
    static final int REQ_MULTI=88;
    void startMultiView(){
        if(qUrls==null||qTitles==null) return;
        java.util.ArrayList<Integer> others=new java.util.ArrayList<>();
        for(int i=0;i<qUrls.size();i++) if(i!=qIndex) others.add(i);
        String[] names=new String[others.size()]; boolean[] sel=new boolean[others.size()];
        for(int i=0;i<names.length;i++){ int qi=others.get(i); names[i]=qi<qTitles.size()?qTitles.get(qi):"Channel"; }
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Pick 1–3 more channels")
            .setMultiChoiceItems(names,sel,(d,w,c)->{
                int n=0; for(boolean b:sel) if(b) n++;
                if(c&&n>3){ sel[w]=false; ((AlertDialog)d).getListView().setItemChecked(w,false);
                    Toast.makeText(this,"Up to 4 channels",Toast.LENGTH_SHORT).show(); }
            })
            .setPositiveButton("Start",(d,w)->{
                java.util.ArrayList<String> u=new java.util.ArrayList<>(), t=new java.util.ArrayList<>();
                u.add(url); t.add(title==null?"":title);
                for(int i=0;i<sel.length;i++) if(sel[i]){ int qi=others.get(i); u.add(qUrls.get(qi)); t.add(names[i]); }
                if(u.size()<2){ Toast.makeText(this,"Pick at least one more channel",Toast.LENGTH_SHORT).show(); return; }
                Core.MultiHolder.urls=u; Core.MultiHolder.titles=t; Core.MultiHolder.ua=userAgent;
                Core.MultiHolder.choiceUrls=new java.util.ArrayList<>(qUrls); Core.MultiHolder.choiceTitles=new java.util.ArrayList<>(qTitles);
                leaveByApp=true;
                try{ startActivityForResult(new Intent(this,MultiViewActivity.class),REQ_MULTI); }
                catch(Throwable e){ Toast.makeText(this,"Multi-view could not start",Toast.LENGTH_SHORT).show(); }
            }).setNegativeButton("Cancel",null));
    }
    @Override protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(req==REQ_MULTI&&res==RESULT_OK&&data!=null){
            String u=data.getStringExtra("url");
            if(u!=null&&qUrls!=null){ int i=qUrls.indexOf(u); if(i>=0&&i!=qIndex) playQueueIndex(i); }
        }
    }
    static final java.text.SimpleDateFormat HM=new java.text.SimpleDateFormat("hh:mm a",java.util.Locale.US);
    /** Live: programme start and end around the bar. With no guide, the current hour (like the reference player). */
    void setLiveSlot(long startMs,long endMs){
        liveStartMs=startMs; liveEndMs=endMs; updateLiveBar();
    }
    void setDefaultLiveSlot(){
        java.util.Calendar c=java.util.Calendar.getInstance();
        c.set(java.util.Calendar.MINUTE,0); c.set(java.util.Calendar.SECOND,0); c.set(java.util.Calendar.MILLISECOND,0);
        long s0=c.getTimeInMillis(); setLiveSlot(s0,s0+3600_000L);
    }
    void updateLiveBar(){
        if(posView==null||!isLiveNow()) return;
        long now=System.currentTimeMillis();
        if(liveEndMs<=liveStartMs||now>=liveEndMs){ // programme over: next hour block
            java.util.Calendar c=java.util.Calendar.getInstance();
            c.set(java.util.Calendar.MINUTE,0); c.set(java.util.Calendar.SECOND,0); c.set(java.util.Calendar.MILLISECOND,0);
            liveStartMs=c.getTimeInMillis(); liveEndMs=liveStartMs+3600_000L;
        }
        posView.setText(HM.format(new java.util.Date(liveStartMs)));
        durView.setText(HM.format(new java.util.Date(liveEndMs)));
        long span=Math.max(1,liveEndMs-liveStartMs);
        epgProgress.setProgress((int)Math.max(0,Math.min(1000,(now-liveStartMs)*1000/span)));
    }
    android.graphics.drawable.Drawable seekLine(){
        android.graphics.drawable.LayerDrawable l=new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
            bg(0x40FFFFFF,2),new android.graphics.drawable.ClipDrawable(bg(0xB3FFFFFF,2),Gravity.LEFT,android.graphics.drawable.ClipDrawable.HORIZONTAL),
            new android.graphics.drawable.ClipDrawable(bg(GOLD,2),Gravity.LEFT,android.graphics.drawable.ClipDrawable.HORIZONTAL)});
        l.setId(0,android.R.id.background); l.setId(1,android.R.id.secondaryProgress); l.setId(2,android.R.id.progress);
        for(int i=0;i<3;i++){ l.setLayerHeight(i,dp(3)); l.setLayerGravity(i,Gravity.CENTER_VERTICAL|Gravity.FILL_HORIZONTAL); }
        return l;
    }
    // a video that waits and gets no data at all: the connection is opened again
    long stuckBuf=-1; int stuckTicks=0;
    void watchStall(){
        if(player.getPlaybackState()!=Player.STATE_BUFFERING||!player.getPlayWhenReady()||!ready||src==FILE||isLocalFile()){ stuckTicks=0; stuckBuf=-1; return; }
        long b=player.getBufferedPosition();
        if(b>stuckBuf+200||b<stuckBuf){ stuckBuf=b; stuckTicks=0; return; }
        if(++stuckTicks<25) return;
        stuckTicks=0;
        if(goOn(0,true)) return;
        showError("The server stopped sending this video");
    }
    // where the last break was, and how often at that same place
    long failAt=-1; int failCount=0, skips=0;
    /**
     * A video that broke while playing goes on by itself: again at the same place, then with a new link from
     * its page, then past the broken part. A phone without internet only waits. false = nothing helped.
     */
    boolean goOn(int http,boolean net){
        if(player==null||!isVod()) return false;
        long at=Math.max(0,player.getCurrentPosition()), dur=player.getDuration();
        failCount=failAt>=0&&Math.abs(at-failAt)<3000?failCount+1:1; failAt=at;
        boolean gone=isWeb()&&http>=400&&http<500&&http!=408&&http!=429;
        if((gone||(isWeb()&&!net&&failCount==2)||(isWeb()&&failCount==4))&&freshLink()) return true;
        if(net&&http==0?failCount>12:skips>=12) return false;
        final long to;
        if(!(net&&http==0)&&failCount>3){ // this part does not exist or is broken: the video goes on after it
            if(dur>0&&at+12_000>=dur) return false;
            skips++; to=at+10_000; failAt=to; failCount=2;
            showOverlay("A broken part was skipped");
        } else { to=at; if(failCount>1) showOverlay("Reconnecting…"); }
        spinner.setVisibility(View.VISIBLE);
        final int gen=playGen;
        ui.postDelayed(()->{
            if(gen!=playGen||player==null||isFinishing()||isDestroyed()) return;
            try{ player.stop(); player.seekTo(to); player.prepare(); }catch(Throwable t){ showError("Stream error: could not reconnect"); }
        },failCount<=1?300:Math.min(5000,1200L*failCount));
        return true;
    }
    // Where the video comes from: the net, a download that is not finished yet (saved parts from the phone,
    // the rest from the net), or the finished file.
    static final int NET=0, PART=1, FILE=2; int src=NET, savedPart=0; boolean partBad=false, fileBad=false;
    boolean fromGrow(){ return url!=null&&url.startsWith("http://127."); }
    Downloads.Entry download(){ return catchup||!isVod()||key==null||url==null||!url.startsWith("http")?null:Downloads.get(this).byKey(key); }
    /** The best place on the phone for this video at this point (at: 0 to 1), or null; sets src. */
    String onPhone(double at){
        Downloads.Entry e=download(); if(e==null) return null; Downloads dm=Downloads.get(this);
        if(Downloads.DONE.equals(e.status)){ String f=fileBad?null:dm.playUri(e); if(f!=null) src=FILE; return f; }
        if(partBad||fromGrow()||dm.savedShare(e)<at+0.05) return null;
        String u=dm.hasParts(e)?GrowServer.get(this).partsUrl(e):GrowServer.get(this).urlFor(e);
        if(u!=null) src=PART;
        return u;
    }
    /** How much of this video is saved (of 1000). As soon as enough is saved, a playing video goes on from the phone. */
    int savedPart(long pos,long dur){
        if(src==FILE) return 1000;
        Downloads.Entry e=download(); if(e==null) return 0;
        if(Downloads.DONE.equals(e.status)||src==NET){
            String f=onPhone(pos/(double)Math.max(1,dur));
            if(f!=null){
                playGen++;
                try{ player.setMediaItem(mediaItem(f),Math.max(0,pos)); player.prepare(); }catch(Throwable t){ if(src==FILE) fileBad=true; else partBad=true; src=NET; return 0; }
                if(src==FILE) return 1000;
            }
        }
        return src==PART||fromGrow()?(int)(1000*Downloads.get(this).savedShare(e)):0;
    }
    void startProgressTick(){
        if(progressTick!=null) ui.removeCallbacks(progressTick);
        progressTick=new Runnable(){ public void run(){
            if(isFinishing()||isDestroyed()) return;
            if(player!=null&&isVod()){
                long pos=player.getCurrentPosition(), dur=player.getDuration();
                watchStall();
                if(dur>0){
                    int white=(int)Math.min(1000,player.getBufferedPosition()*1000/dur);
                    if(tickCount%2==0) savedPart=savedPart(pos,dur);
                    seekBar.setSecondaryProgress(Math.max(white,savedPart)); // loaded, or already in Downloads
                    if(abB>0&&pos>=abB&&abA>=0){ player.seekTo(abA); pos=abA; }
                    if(stopAt>0&&System.currentTimeMillis()>=stopAt){ stopAt=0; player.pause(); showOverlay("Stop timer: paused"); }
                    if(!seekDragging) seekBar.setProgress((int)(pos*1000/dur));
                    if(!seekDragging) posView.setText(Core.formatClock(pos));
                    durView.setText(Core.formatClock(dur));
                    // movies / episodes have the seek bar: no second progress line
                    if(epgProgress.getVisibility()!=View.GONE) epgProgress.setVisibility(View.GONE);
                    updateNextAndSkip(pos,dur);
                }
                tickCount++;
                if(rocket&&rocketBtn!=null&&player!=null&&dur>0
                        &&player.getBufferedPosition()>=dur-1500){
                    // the whole video is loaded: rocket turns itself off (the loaded part stays)
                    rocket=false; styleRocket(); // for this video: the next one uses it again
                    showOverlay("🚀 Fully loaded — rocket off");
                }
                if(rocket&&rocketBtn!=null&&player!=null){
                    long b=player.getTotalBufferedDuration()/1000;
                    if(android.os.SystemClock.uptimeMillis()>=rocketLabelUntil) rocketTime.setText(b>=60?(b/60)+"m "+(b%60)+"s":b+"s");
                }
                if(tickCount%5==0){ // save resume every 5 seconds
                    saveResumeNow();
                    if(episodePanel.getVisibility()==View.VISIBLE) episodeAdapter.notifyDataSetChanged();
                }
            }
            else if(isLiveNow()){ updateLiveBar(); if(++tickCount%10==0) catchUpLive(); }
            ui.postDelayed(this,1000);
        }};
        ui.postDelayed(progressTick,1000);
    }

    // ---------- Gestures ----------
    float gDownX,gDownY,gAnchorY,gAnchorX; long gDownT,lastTapT; float lastTapX; Runnable pendingTap;
    int gMode=0; // 0 undecided, 1 volume, 2 brightness, 3 channel, 4 horizontal
    int startVol; float startBright;
    // hold on the video = fast playback (Settings → Hold speed), release = normal
    boolean holdFast=false; Runnable holdStart; TextView fastPill, holdBtn; LinearLayout quickRow; TextView speedPill; View infoBtn, aspectBtn;
    String speedText(){ return (speed==Math.round(speed)?String.valueOf((int)speed):String.valueOf(speed))+"x"; }
    TextView quickPill(int icon,String label,View.OnClickListener on){
        TextView t=tv(label,14,Color.WHITE,true); t.setGravity(Gravity.CENTER); t.setPadding(dp(11),dp(10),dp(11),dp(10)); t.setMinWidth(dp(44));
        android.graphics.drawable.Drawable d=icon==0?null:getDrawable(icon); if(d!=null){ d=d.mutate(); d.setTint(Color.WHITE); d.setBounds(0,0,dp(22),dp(22)); t.setCompoundDrawables(d,null,null,null); t.setCompoundDrawablePadding(label.isEmpty()?0:dp(4)); }
        t.setShadowLayer(dp(3),0,dp(1),0xCC000000); t.setOnClickListener(on);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),null,bg(Color.WHITE,20)));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2); lp.leftMargin=dp(2); t.setLayoutParams(lp); return t;
    }
    /** Settings → Hold speed. */
    float holdValue(){
        try{ float v=Float.parseFloat(store.pref("hold_value","1x").replace("x","")); return v>0&&v<=3?v:1f; }catch(Exception e){ return 1f; }
    }
    /** Hold on the video plays at the set value; at 1x the hold plays 2x. */
    float holdSpeed(){ float v=holdValue(); return v==1f?2f:v; }
    static String speedLabel(float v){ return (v==Math.round(v)?String.valueOf((int)v):String.valueOf(v)).replace("0.",".")+"x"; }
    void styleHoldBtn(){
        if(holdBtn==null) return;
        holdBtn.setText(speedLabel(speed)); holdBtn.setTextColor(speed==1f?Color.WHITE:GOLD);
        holdBtn.setVisibility(isVod()?View.VISIBLE:View.GONE);
    }
    void endHold(){
        if(holdStart!=null){ ui.removeCallbacks(holdStart); holdStart=null; }
        if(holdFast){ holdFast=false; if(player!=null) player.setPlaybackSpeed(isVod()?speed:1f); fastPill.setVisibility(View.GONE); }
    }
    boolean onGesture(View v,MotionEvent ev){
        lastActivityAt=System.currentTimeMillis();
        if(locked) return true; // lock screen: sirf lock button khulega
        float x=ev.getX(), y=ev.getY();
        int vw=Math.max(1,v.getWidth()), vh=Math.max(1,v.getHeight());
        switch(ev.getAction()){
            case MotionEvent.ACTION_DOWN:
                gDownX=gAnchorX=x; gDownY=gAnchorY=y; gDownT=System.currentTimeMillis(); gMode=0;
                endHold();
                if(isVod()&&player!=null){
                    holdStart=()->{
                        holdStart=null;
                        if(gMode!=0||player==null||!player.isPlaying()) return;
                        holdFast=true; float hs=holdSpeed();
                        player.setPlaybackSpeed(hs);
                        fastPill.setText((hs==Math.round(hs)?String.valueOf((int)hs):String.valueOf(hs))+"x  ▶▶");
                        fastPill.setText(speedLabel(hs)+"  "+(hs>=1f?"▶▶":"▶"));
                        fastPill.setAlpha(0f); fastPill.setVisibility(View.VISIBLE); fastPill.animate().alpha(1f).setDuration(120).start();
                        ui.postDelayed(()->{ if(fastPill.getVisibility()==View.VISIBLE) fastPill.animate().alpha(0f).setDuration(250).withEndAction(()->fastPill.setVisibility(View.GONE)).start(); },3000);
                    };
                    ui.postDelayed(holdStart,450);
                }
                startVol=volumeLevel();
                float b=getWindow().getAttributes().screenBrightness;
                startBright=b<0?0.5f:b;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx=x-gDownX, dy=y-gDownY;
                if(gMode==0&&Math.max(Math.abs(dx),Math.abs(dy))>dp(24)){
                    if(Math.abs(dy)>Math.abs(dx)){
                        float fx=gDownX/vw;
                        gMode=fx>0.72f?1:fx<0.28f?2:3;
                    } else gMode=4;
                    if(gMode!=0&&holdStart!=null){ ui.removeCallbacks(holdStart); holdStart=null; }
                }
                if(holdFast) return true; // while holding fast, no volume/seek swipes
                if(gMode==1&&audio!=null){ // right side: volume up/down, up to 200%
                    setVolumeLevel(Math.round(startVol+(-dy/vh)*200f*1.2f));
                } else if(gMode==2){ // left side: brightness
                    float br=Math.max(0.02f,Math.min(1f,startBright+(-dy/vh)*1.2f));
                    WindowManager.LayoutParams lp=getWindow().getAttributes();
                    lp.screenBrightness=br; getWindow().setAttributes(lp);
                    showOverlay("Brightness  "+Math.round(br*100)+"%");
                } else if(gMode==3){ // beech mein upar/neeche: channel/episode change
                    if(kind!=null&&(isLiveNow()||hasEpisodes())&&Math.abs(y-gAnchorY)>dp(55)){
                        step(y<gAnchorY?1:-1); // upar swipe = next, neeche = prev
                        gAnchorY=y;
                    }
                } else if(gMode==4&&kind!=null&&isLiveNow()){
                    if(Math.abs(x-gAnchorX)>dp(65)){
                        step(x<gAnchorX?1:-1); // left swipe = next, right = prev
                        gAnchorX=x;
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                endHold(); gMode=0; return true;
            case MotionEvent.ACTION_UP: {
                if(holdFast){ endHold(); gMode=0; return true; }
                endHold();
                long now=System.currentTimeMillis();
                float dx=x-gDownX, dy=y-gDownY;
                if(gMode==4&&kind!=null&&!isLiveNow()&&player!=null
                        &&Math.abs(dx)>dp(60)){
                    long seek=(long)(dx/vw*120000); // full swipe ~2 minute
                    player.seekTo(Math.max(0,player.getCurrentPosition()+seek));
                    showOverlay((seek>=0?"+":"")+(seek/1000)+"s");
                } else if(gMode==0&&now-gDownT<350){
                    // exactly the centre: pause / play at once (like Televizo)
                    float cx=vw/2f, cy=vh/2f, r=Math.max(dp(60),Math.min(vw,vh)*0.2f);
                    boolean centre=(x-cx)*(x-cx)+(y-cy)*(y-cy)<=r*r;
                    if(centre&&player!=null&&errorBox.getVisibility()!=View.VISIBLE){
                        if(pendingTap!=null){ ui.removeCallbacks(pendingTap); pendingTap=null; }
                        lastTapT=0;
                        togglePlay(); showCenter();
                        if(fullscreen) showControlsBriefly();
                    } else if(now-lastTapT<300&&pendingTap!=null){
                        // double tap on the empty screen: landscape ⇄ portrait
                        ui.removeCallbacks(pendingTap); pendingTap=null; lastTapT=0;
                        toggleFullscreen();
                    } else {
                        lastTapT=now;
                        pendingTap=()->{ pendingTap=null;
                            if(fullscreen){
                                controlsShown=!controlsShown;
                                belowCol.setVisibility(controlsShown?View.VISIBLE:View.GONE);
                                if(controlsShown) scheduleHideControls();
                            } else showCenter();
                        };
                        ui.postDelayed(pendingTap,300);
                    }
                }
                gMode=0;
                return true;
            }
        }
        return true;
    }
    void showOverlay(String s){
        overlay.setText(s); overlay.setVisibility(View.VISIBLE);
        if(hideOverlay!=null) ui.removeCallbacks(hideOverlay);
        hideOverlay=()->overlay.setVisibility(View.GONE);
        int secs=Core.infoPanelSeconds(store.pref("info_panel_duration","4 seconds"));
        ui.postDelayed(hideOverlay,secs==0?2500:Math.min(2500,Math.max(900,secs*500L)));
    }

    // ---------- Playback ----------
    MediaItem mediaItem(String u){
        MediaItem.Builder b=new MediaItem.Builder().setUri(Uri.parse(u));
        String low=u.toLowerCase(java.util.Locale.ROOT);
        String hint=u.equals(url)?getIntent().getStringExtra("mime"):null; // list known by its content
        if("ts".equals(hint)) b.setMimeType(MimeTypes.VIDEO_MP2T);
        else if("hls".equals(hint)) b.setMimeType(MimeTypes.APPLICATION_M3U8);
        else if("dash".equals(hint)) b.setMimeType(MimeTypes.APPLICATION_MPD);
        else if(low.contains(".mpd")) b.setMimeType(MimeTypes.APPLICATION_MPD);
        else if(low.contains(".m3u8")) b.setMimeType(MimeTypes.APPLICATION_M3U8);
        else if(low.contains(".ts")) b.setMimeType(MimeTypes.VIDEO_MP2T);
        else if(low.contains(".mp4")) b.setMimeType(MimeTypes.VIDEO_MP4);
        else if(low.contains(".mkv")) b.setMimeType(MimeTypes.VIDEO_MATROSKA);
        return b.build();
    }
    void ensurePlayer(){
        if(player!=null) return;
        // Ek hi player poori zindagi: har channel par naya ExoPlayer banana
        // decoder/memory kha kar TV chalte hue app gira deta tha.
        // OkHttp with the app DNS (Settings → DNS): streams work where the ISP's DNS blocks the server
        Net.setMode("System"); // no app DNS any more: the phone's own DNS
        androidx.media3.datasource.okhttp.OkHttpDataSource.Factory http=new androidx.media3.datasource.okhttp.OkHttpDataSource.Factory((okhttp3.Call.Factory)(isWeb()?Net.client().newBuilder().addInterceptor(PlayerActivity::pageCookies).build():Net.client()))
            .setUserAgent(userAgent==null||userAgent.trim().isEmpty()?"ReX IPTV/0.2":userAgent.trim());
        java.util.Map<String,String> hd=new java.util.HashMap<>();
        if(referer!=null&&!referer.isEmpty()){ // the server wants a referer with the stream
            hd.put("Referer",referer);
            String og=getIntent().getStringExtra("origin"); // the page's own Origin when we saw it
            if(og!=null&&!og.isEmpty()) hd.put("Origin",og);
            else try{ android.net.Uri ru=android.net.Uri.parse(referer); hd.put("Origin",ru.getScheme()+"://"+ru.getHost()); }catch(Throwable ignored){}
        }
        String ck=getIntent().getStringExtra("cookie"); // the page's sign-in / session for its video
        if(ck!=null&&!ck.isEmpty()) hd.put("Cookie",ck);
        if(!hd.isEmpty()) http.setDefaultRequestProperties(hd);
        String proc=Core.normalizeProcessing(store.pref("processing_default","Auto"));
        DefaultRenderersFactory renderers=new DefaultRenderersFactory(this);
        renderers.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
        renderers.setEnableDecoderFallback(!proc.startsWith("Only")); // a decoder that fails hands over to the next one
        // which decoders go first: hardware (smooth, light on the battery) or software (plays more formats)
        final String mode=proc; final boolean soft=autoSoft;
        renderers.setMediaCodecSelector((mime,secure,tunnel)->{
            java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> all=
                androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(mime,secure,tunnel);
            if(all.size()<2) return all;
            java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> l=new java.util.ArrayList<>(all);
            boolean wantSoft="Only software".equals(mode)||"Prefer software".equals(mode)||("Auto".equals(mode)&&soft);
            if(mode.startsWith("Only")){ // only that kind, if the phone has it
                java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> f=new java.util.ArrayList<>();
                for(androidx.media3.exoplayer.mediacodec.MediaCodecInfo i:l) if(wantSoft?i.softwareOnly:i.hardwareAccelerated) f.add(i);
                return f.isEmpty()?all:f;
            }
            java.util.Collections.sort(l,(x,y)->Boolean.compare(wantSoft?!x.softwareOnly:!x.hardwareAccelerated,wantSoft?!y.softwareOnly:!y.hardwareAccelerated));
            return l;
        });
        player=new ExoPlayer.Builder(this)
            .setRenderersFactory(renderers)
            .setBandwidthMeter(new androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(this).setInitialBitrateEstimate(onMobileData(this)?6_000_000L:12_000_000L).build())
            .setMediaSourceFactory(new DefaultMediaSourceFactory(this)
                .setLoadErrorHandlingPolicy(new androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(){
                    @Override public long getRetryDelayMsFor(LoadErrorInfo i){
                        int code=i.exception instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException?((androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)i.exception).responseCode:0;
                        if((code==401||code==403||code==404||code==410)&&i.errorCount>=2) return C.TIME_UNSET; // no use asking again
                        if(code==429||code>=500) return Math.min(8000,2000L*i.errorCount); // the server is busy: give it a moment
                        return super.getRetryDelayMsFor(i);
                    }
                    @Override public int getMinimumLoadableRetryCount(int type){ return isVod()?6:super.getMinimumLoadableRetryCount(type); } // while the loaded part still plays
                })
                .setDataSourceFactory(new androidx.media3.datasource.DefaultDataSource.Factory(this,http)))
            .setLoadControl(rocket
                ? new DefaultLoadControl.Builder() // load up to 20 min ahead (capped at 150 MB of memory)
                    .setBufferDurationsMs(20*60_000,20*60_000,1000,2500)
                    .setTargetBufferBytes(150*1024*1024).setPrioritizeTimeOverSizeThresholds(false).build()
                : isVod()&&!"Small".equals(store.pref("network_buffer","Default")) ? new DefaultLoadControl.Builder()
                    // videos: what is loaded piles up (minutes ahead, within the memory of the phone), so a slow moment does not stop them
                    .setBufferDurationsMs(onMobileData(this)?120_000:600_000,onMobileData(this)?120_000:600_000,1000,5000)
                    .setTargetBufferBytes((int)Math.min(120L*1024*1024,Runtime.getRuntime().maxMemory()/3)).setPrioritizeTimeOverSizeThresholds(false).build()
                : new DefaultLoadControl.Builder()
                .setBufferDurationsMs(Core.bufferMillis(store.pref("network_buffer","Default")),
                    // on mobile data do not load far ahead: a closed video wastes less data
                    onMobileData(this)&&autoCap()>0&&autoCap()<=480
                        ?Core.bufferMillis(store.pref("network_buffer","Default"))+10000
                        :Core.bufferMillis(store.pref("network_buffer","Default"))*2,
                    // start fast: videos begin after about 1 s of data (live channels 1.5 s)
                    "live".equals(kind)?1500:1000,"live".equals(kind)?3000:2500).build())
            .build();
        rocketBuilt=rocket;
        view.setPlayer(player);
        // pause for calls / other apps, and when headphones are unplugged
        // audio focus is ours: a phone call only mutes the video (it keeps playing), other apps pause it
        if(isVod()) player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC); // quick jumps
        try{ player.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),false);
            requestFocus();
            player.setHandleAudioBecomingNoisy(true); }catch(Throwable ignored){}
        applySpeed();
        try{ player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,!subsOn).build()); }catch(Throwable ignored){} // subtitles off until you pick one
        player.addListener(new Player.Listener(){
            public void onPlaybackStateChanged(int state){
                if(isFinishing()||isDestroyed()) return;
                if(state==Player.STATE_READY){ ready=true; spinner.setVisibility(View.GONE); updateBadges();
                    errorBox.setVisibility(View.GONE); saveResumeNow();
                    if(reconnectTries>0){ reconnectTries=0; showOverlay("Connected"); } }
                else if(state==Player.STATE_BUFFERING&&!ready) spinner.setVisibility(View.VISIBLE);
                else if(state==Player.STATE_BUFFERING&&isVod()){ // waiting for data in the middle (slow net, after a seek): say so
                    final int gen=playGen;
                    ui.postDelayed(()->{ if(gen==playGen&&player!=null&&!isFinishing()&&!isDestroyed()&&player.getPlaybackState()==Player.STATE_BUFFERING) spinner.setVisibility(View.VISIBLE); },500);
                }
                else if(state==Player.STATE_BUFFERING&&isLiveNow()&&player.getPlayWhenReady()){
                    final int gen=playGen;
                    ui.postDelayed(()->{ // still stuck after 6 s: reconnect at the live point instead of playing late
                        if(gen!=playGen||player==null||isFinishing()||isDestroyed()) return;
                        if(player.getPlaybackState()==Player.STATE_BUFFERING&&player.getPlayWhenReady()&&isLiveNow()) start(url,title,streamId);
                    },6000);
                }
                else if(state==Player.STATE_ENDED&&hasEpisodes()&&"End of episode".equals(store.pref("sleep_timer","Off"))){
                    saveResumeNow(); showOverlay("Sleep timer: stopped after this episode");
                }
                else if(state==Player.STATE_ENDED&&hasEpisodes()&&qIndex+1<qUrls.size()&&nextCancelledAt!=qIndex){
                    saveResumeNow(); lastStepAt=0; step(1); // next episode automatically
                }
            }
            public void onIsPlayingChanged(boolean playing){
                if(!isFinishing()&&!isDestroyed()){ playBtn.setImageResource(playing?R.drawable.ic_pause:R.drawable.ic_play);
                    if(centerPlay!=null){ centerPlay.setImageResource(playing?R.drawable.ic_pause:R.drawable.ic_play);
                        if(!playing&&ready&&!locked&&(player==null||!player.getPlayWhenReady()||player.getPlaybackState()==Player.STATE_ENDED)&&errorBox.getVisibility()!=View.VISIBLE){ centerPlay.setAlpha(1f); centerPlay.setVisibility(View.VISIBLE); } else if(playing&&centerPlay.getVisibility()==View.VISIBLE) showCenter(); } }
            }
            public void onAudioSessionIdChanged(int sid){ applyBoost(); }
            public void onVideoSizeChanged(androidx.media3.common.VideoSize vs){ videoShape(vs); updateBadges(); zoomPicture(); }
            public void onTracksChanged(Tracks t){ if(pickedHeight>0&&!qualityForced) applyQuality(); }
            public void onPlayerError(PlaybackException e){
                if(isFinishing()||isDestroyed()) return;
                if(src!=NET){ // it does not go on from the phone: from the net then
                    if(src==FILE) fileBad=true; else partBad=true;
                    src=NET; savedPart=0; String other=onPhone(2);
                    try{ player.setMediaItem(mediaItem(other!=null?other:url),Math.max(0,player.getCurrentPosition())); applyQuality(); player.prepare(); return; }catch(Throwable ignored){}
                }
                // live fell behind its window: jump back to the live edge
                if(e.errorCode==PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW){
                    try{ player.seekToDefaultPosition(); player.prepare(); player.setPlayWhenReady(true); return; }catch(Throwable ignored){}
                }
                // it was playing and the net blinked: reconnect by itself
                int http0=httpCode(e);
                boolean expired=isWeb()&&(http0==401||http0==403||http0==410);
                if(isVod()&&ready&&!isLocalFile()&&(expired||isNetError(e)||e.errorCode==PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED)){
                    if(ended(e)){ player.pause(); spinner.setVisibility(View.GONE); return; }
                    boolean parse=e.errorCode==PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED||e.errorCode==PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED;
                    if(goOn(http0,!parse)) return;
                }
                else if(expired&&freshLink()) return; // a website's link ran out: a new one, at the same place
                if(!isVod()&&!expired&&ready&&reconnectTries<MAX_RECONNECT&&isNetError(e)){
                    reconnectTries++;
                    final int gen=playGen; final int n=reconnectTries;
                    spinner.setVisibility(View.VISIBLE);
                    showOverlay("Reconnecting… "+n+"/"+MAX_RECONNECT);
                    ui.postDelayed(()->{
                        if(gen!=playGen||player==null||isFinishing()||isDestroyed()) return;
                        try{
                            if("live".equals(kind)) player.seekToDefaultPosition();
                            player.prepare(); player.setPlayWhenReady(true);
                        }catch(Throwable t){ showError("Stream error: could not reconnect"); }
                    },Math.min(8000,1500L*n));
                    return;
                }
                int ec=e.errorCode;
                // protected (DRM) video: not opened here, the site's own page plays it
                if(ec>=6000&&ec<7000&&isWeb()){
                    showError("This video is protected (DRM): watch it on the site.");
                    return;
                }
                // the site stopped serving this link (tokens expire): find a fresh one from the video's page, once
                int http=httpCode(e);
                if(!ready&&(http==401||http==403||http==410)&&!getIntent().getBooleanExtra("fresh",false)){
                    String page=getIntent().getStringExtra("page");
                    if(page!=null&&page.startsWith("http")){
                        try{
                            startActivity(new Intent(PlayerActivity.this,com.rex.iptv.web.FindActivity.class)
                                .putExtra("page",page).putExtra("title",title).putExtra("thumb",getIntent().getStringExtra("logo"))
                                .putExtra("referer",getIntent().getStringExtra("referer")).putExtra("fresh",true));
                            finish(); return;
                        }catch(Throwable ignored){}
                    }
                }
                boolean decoderErr=ec==PlaybackException.ERROR_CODE_DECODER_INIT_FAILED||ec==PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED
                    ||ec==PlaybackException.ERROR_CODE_DECODING_FAILED||ec==PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
                    ||ec==PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED||ec==PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED;
                if(decoderErr&&!autoSoft&&"Auto".equals(Core.normalizeProcessing(store.pref("processing_default","Auto")))){
                    autoSoft=true; showOverlay("Switching to the software decoder…");
                    ui.post(()->{ if(!isFinishing()&&!isDestroyed()) rebuildPlayer(); });
                    return;
                }
                if(!isWeb()&&!(isVod()&&ready)&&!triedAlternate&&Core.alternateUrl(url)!=null){ tryAlternate(false); return; }
                showError("Stream error: "+e.getErrorCodeName()
                    +"\nThe channel may be offline or the server may be slow. Retry, switch TS/HLS, or play the next channel.");
            }
        });
    }
    /** A list without an end mark that gets no new parts any more: the video is over. */
    boolean ended(PlaybackException e){
        for(Throwable t=e.getCause();t!=null;t=t.getCause()) if(t instanceof androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker.PlaylistStuckException)
            return player.getDuration()>0&&player.getCurrentPosition()>=player.getDuration()-3000;
        return false;
    }
    long freshAt=-60_000, freshPos=-1;
    /** Reads a new link from the video's own page and goes on where it stopped. false = tried just now, it did not help. */
    boolean freshLink(){
        final String page=webPage(); long now=android.os.SystemClock.elapsedRealtime();
        if(page.isEmpty()||player==null||(now-freshAt<45_000&&Math.abs(player.getCurrentPosition()-freshPos)<5000)||url==null||url.startsWith("content:")||isLocalFile()) return false;
        freshAt=now; freshPos=player.getCurrentPosition();
        final long at=Math.max(0,player.getCurrentPosition()); final int gen=playGen; final boolean hls=url.contains("m3u8")||"hls".equals(getIntent().getStringExtra("mime"));
        spinner.setVisibility(View.VISIBLE); showOverlay("The link ran out: getting a new one…");
        final android.content.Context app=getApplicationContext();
        new Thread(()->{
            String u=null; try{ u=com.rex.iptv.web.FreshLink.find(app,page,hls); }catch(Throwable ignored){}
            final String nu=u;
            ui.post(()->{
                if(gen!=playGen||player==null||isFinishing()||isDestroyed()) return;
                if(nu==null||nu.isEmpty()){ showError("The video's link ran out. Go back and open it again"); return; }
                String kd=com.rex.iptv.web.core.Stream.Companion.kindOf(nu);
                getIntent().putExtra("mime",kd.equals("hls")||kd.equals("dash")?kd:null); getIntent().putExtra("url",nu); url=nu; if(src!=NET){ src=NET; partBad=true; savedPart=0; }
                try{ player.setMediaItem(mediaItem(nu),at); applyQuality(); player.prepare(); } // paused or in the background meanwhile: it stays paused
                catch(Throwable t){ showError("The video's link ran out. Go back and open it again"); }
            });
        },"rex-fresh").start();
        return true;
    }
    /**
     * Each request (playlist, parts, AES-128 key) also carries the cookies the site set in the app's browser
     * for that host, so keys on another host of the site open too, and keeps the new ones the answers bring.
     */
    static okhttp3.Response pageCookies(okhttp3.Interceptor.Chain chain) throws java.io.IOException {
        okhttp3.Request r=chain.request();
        try{
            String jar=android.webkit.CookieManager.getInstance().getCookie(r.url().toString());
            if(jar!=null&&!jar.isEmpty()){
                // the site's newest cookies win: many change with every answer
                java.util.Set<String> names=new java.util.HashSet<>();
                for(String p:jar.split(";")){ int q=p.indexOf('='); names.add((q<0?p:p.substring(0,q)).trim()); }
                StringBuilder b=new StringBuilder(jar.trim()); String have=r.header("Cookie");
                if(have!=null) for(String p:have.split(";")){ int q=p.indexOf('='); String n=(q<0?p:p.substring(0,q)).trim(); if(!n.isEmpty()&&names.add(n)) b.append("; ").append(p.trim()); }
                r=r.newBuilder().header("Cookie",b.toString()).build();
            }
        }catch(Throwable ignored){}
        okhttp3.Response got=chain.proceed(r);
        try{ for(okhttp3.Response x=got;x!=null;x=x.priorResponse()) for(String v:x.headers("Set-Cookie"))
            android.webkit.CookieManager.getInstance().setCookie(x.request().url().toString(),v); }catch(Throwable ignored){}
        return got;
    }
    /** The HTTP status behind a playback error (0 when it isn't one). */
    static int httpCode(Throwable t){
        for(int i=0;t!=null&&i<6;i++,t=t.getCause())
            if(t instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
                return ((androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)t).responseCode;
        return 0;
    }
    void start(String u,String t,String sid){
      try{
        if(u==null||u.trim().isEmpty()){
            showError("This stream link is empty. Reload the playlist and try again.");
            return;
        }
        playGen++; reconnectTries=0; failAt=-1; failCount=0; skips=0; stuckTicks=0; stuckBuf=-1;
        if(badgeRow!=null) badgeRow.setVisibility(View.GONE);
        url=u; title=t; streamId=sid; ready=false;
        titleView.setText(seriesTitle!=null&&hasEpisodes()
            ?seriesTitle+" — "+(t==null?"":t):(t==null?"":t));
        infoTitle.setText("No data");
        if(landTitle!=null) landTitle.setText(titleView.getText());
        styleInfoTitle();
        if(landLogo!=null){ landLogo.setImageDrawable(null); if(logo!=null&&!logo.isEmpty()) loadThumb(logo,landLogo); }
        infoTime.setText(""); epgProgress.setProgress(0);
        if(!isVod()) setDefaultLiveSlot(); else { posView.setText(""); durView.setText(""); seekBar.setProgress(0); seekBar.setSecondaryProgress(0); }
        if(!hasEpisodes()){ epgView.setText("EPG not available"); epgView.setTextColor(MUTED); epgView.setOnClickListener(null); }
        refreshBelow();
        updateDownloadBtn();
        errorBox.setVisibility(View.GONE);
        spinner.setVisibility(View.VISIBLE);
        updateFavIcon();
        ensurePlayer();
        if(player!=null&&rocketBuilt&&!rocket){ rocket=true; styleRocket(); }
        if(muted) player.setVolume(0f);
        player.stop(); player.clearMediaItems();
        long resume=isVod()&&key!=null?store.resume(key):0;
        long resumeDur=isVod()&&key!=null?store.resumeDuration(key):0;
        if(resume>0&&!Core.resumeWorthwhile(resume,resumeDur)){
            store.setResume(key,0,resumeDur); resume=0; // finished: start over
        }
        try{
            partBad=fileBad=false; savedPart=0; src=NET; String saved=onPhone(resume>5000&&resumeDur>0?resume/(double)resumeDur:0);
            if(saved!=null) player.setMediaItem(mediaItem(saved),resume>5000?resume:0L);
            else if(resume>5000) player.setMediaItem(mediaItem(u),resume);
            else if(isVod()) player.setMediaItem(mediaItem(u),0L); // from its start, also when the list has no end mark
            else player.setMediaItem(mediaItem(u));
            applyQuality(); applySpeed();
            player.prepare();
        }catch(Throwable badType){ // a video type the player cannot open: say so instead of closing the app
            android.widget.Toast.makeText(this,"This video type cannot be played here",android.widget.Toast.LENGTH_LONG).show();
            finish(); return;
        }
        player.setPlayWhenReady(true);
        if(resume>5000) showOverlay("Resume "+Core.formatClock(resume));
        startProgressTick();
        playBtn.setImageResource(R.drawable.ic_pause);
        if(kind!=null&&kind.equals("live")) loadEpg();
        if(kind!=null&&kind.equals("movie")) loadMovieInfo();
        if(nextCard!=null) nextCard.setVisibility(View.GONE);
        if(skipBtn!=null) skipBtn.setVisibility(View.GONE);
      }catch(Throwable e){
        // Crash ki jagah error screen: Retry/TS-HLS/Next/Back hamesha milega
        try{ store.saveCrash("Player: "+e.getClass().getSimpleName()+": "+e.getMessage()); }catch(Throwable ignored){}
        showError("Player error: "+e.getClass().getSimpleName()
            +"\nRetry, switch TS/HLS, or play the next channel.");
      }
    }
    boolean isLocalFile(){ return url!=null&&url.startsWith("file:"); }
    void updateDownloadBtn(){
        if(downloadBtn==null) return;
        boolean show=isVod()&&!isLocalFile()&&url!=null&&!url.trim().isEmpty();
        if(downloadWrap!=null)
            downloadWrap.setVisibility(show?View.VISIBLE:View.GONE);
        else downloadBtn.setVisibility(show?View.VISIBLE:View.GONE);
        if(show){
            Downloads.Entry e=Downloads.get(this).byKey(key);
            downloadBtn.setColorFilter(e!=null&&(Downloads.DONE.equals(e.status)||e.active())
                ?GOLD:Color.WHITE);
            if(e!=null&&e.total>0){
                downloadSizeBytes=e.total; downloadSizeEstimated=false;
                downloadSizeUrl=url;
            }
            if(!url.equals(downloadSizeUrl)){
                downloadSizeUrl=url; downloadSizeBytes=-1;
                downloadSizeEstimated=false;
                if(downloadSizeView!=null) downloadSizeView.setText("…");
                final String probeUrl=url;
                Downloads.get(this).probeSize(url,userAgent,(bytes,est)->ui.post(()->{
                    if(isFinishing()||isDestroyed()||!probeUrl.equals(url)) return;
                    downloadSizeBytes=bytes; downloadSizeEstimated=est;
                    if(downloadSizeView!=null)
                        downloadSizeView.setText(
                            Downloads.formatSizeLabel(bytes,est));
                    downloadBtn.setContentDescription(bytes>0
                        ?"Download, "+Downloads.formatSizeLabel(bytes,est)
                        :"Download");
                }));
            } else if(downloadSizeView!=null){
                downloadSizeView.setText(
                    Downloads.formatSizeLabel(downloadSizeBytes,downloadSizeEstimated));
            }
        }
        if(castBtn!=null) castBtn.setVisibility(isLocalFile()?View.GONE:View.VISIBLE);
    }
    void requestDownloadPermissions(){
        try{
            java.util.List<String> want=new java.util.ArrayList<>();
            if(Downloads.needsNotificationPermission(this))
                want.add("android.permission.POST_NOTIFICATIONS");
            if(Downloads.needsStoragePermission(this))
                want.add("android.permission.WRITE_EXTERNAL_STORAGE");
            if(!want.isEmpty())
                { leaveByApp=true; requestPermissions(want.toArray(new String[0]),77); }
        }catch(Throwable ignored){}
    }
    @Override public void onRequestPermissionsResult(int code,String[] perms,int[] results){
        super.onRequestPermissionsResult(code,perms,results);
        if(code!=77) return;
        boolean storageDenied=false;
        for(int i=0;i<perms.length;i++)
            if(perms[i].contains("WRITE_EXTERNAL_STORAGE")
                &&(i>=results.length
                    ||results[i]!=android.content.pm.PackageManager.PERMISSION_GRANTED))
                storageDenied=true;
        Toast.makeText(this,storageDenied
            ?"Storage permission denied — downloads will be saved in the app folder"
            :"Downloads are saved in Download/ReXIPTV",Toast.LENGTH_LONG).show();
    }
    /** Download button next to the info (i) button — movies and episodes. */
    void confirmDownload(){ confirmDownload(null,null); }
    /** HLS with several qualities: pick the download quality first. */
    void confirmDownload(String chosenUrl,String chosenLabel){
        if(url==null||url.trim().isEmpty()||isLocalFile()) return;
        boolean hls=url.toLowerCase(java.util.Locale.ROOT).contains(".m3u8")||"hls".equals(getIntent().getStringExtra("mime"));
        if(chosenUrl==null&&hls&&!"live".equals(kind)){
            Toast.makeText(this,"Reading qualities…",Toast.LENGTH_SHORT).show();
            new Thread(()->{
                java.util.List<String[]> q=Downloads.hlsVariants(url,referer,userAgent);
                runOnUiThread(()->{
                    if(isFinishing()) return;
                    if(q.size()<=1){ confirmDownload(url,""); return; }   // qualities did not load: the default one
                    String[] names=new String[q.size()]; for(int i=0;i<q.size();i++) names[i]=q.get(i)[1];
                    showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Download quality")
                        .setItems(names,(d,w)->confirmDownload(isWeb()||"1".equals(q.get(w)[4])?q.get(w)[3]:q.get(w)[0],q.get(w)[1])).setNegativeButton("Cancel",null));
                });
            }).start();
            return;
        }
        final String dlUrl=chosenUrl==null?url:chosenUrl;
        String dlTitle0=seriesTitle!=null&&hasEpisodes()
            ?seriesTitle+" — "+(title==null?"":title):(title==null?"Video":title);
        String ql=chosenLabel==null||chosenLabel.isEmpty()?"":chosenLabel.split("  ")[0].trim();
        String dlTitle=ql.isEmpty()?dlTitle0:dlTitle0+" ("+ql+")";
        Downloads.Entry existing=Downloads.get(this).byKey(key);
        if(existing!=null&&Downloads.DONE.equals(existing.status)){
            showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog)
                .setTitle("Already downloaded")
                .setMessage(dlTitle+"\n\nThis video is already in your downloads.")
                .setPositiveButton("OK",null));
            return;
        }
        if(existing!=null&&existing.active()){
            Toast.makeText(this,"Already downloading — see the download manager",
                Toast.LENGTH_SHORT).show();
            return;
        }
        String sizeLine=downloadSizeBytes>0
            ?"\n\nSize: "+Downloads.formatSizeLabel(downloadSizeBytes,downloadSizeEstimated)
                +(downloadSizeEstimated?" (estimated)":"")
            :"\n\nSize: the server did not report it";
        String btnLabel=downloadSizeBytes>0
            ?"Download "+Downloads.formatSizeLabel(downloadSizeBytes,downloadSizeEstimated)
            :"Download";
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog)
            .setTitle("Download")
            .setMessage("Are you sure you want to download?\n\n"+dlTitle
                +sizeLine+"\n\n"+Downloads.storageExplanation())
            .setPositiveButton(btnLabel,(d,w)->{
                requestDownloadPermissions();
                // a list known by its content (no .m3u8 in the address) is marked so it downloads as a stream
                String du=hls&&!Downloads.isHls(dlUrl)?dlUrl+"#rexhls":dlUrl;
                if(isWeb()) Downloads.get(this).enqueueWeb(dlTitle,du,userAgent,key,logo,downloadSizeEstimated?0:downloadSizeBytes,referer,webPage());
                else Downloads.get(this).enqueue(dlTitle,kind,du,userAgent,
                    playlistId,playlistName,key,logo,
                    downloadSizeEstimated?0:downloadSizeBytes,referer);
                updateDownloadBtn();
                Toast.makeText(this,isWeb()?"Download started — see it in Downloads":"Download started — open the download manager next to search",
                    Toast.LENGTH_LONG).show();
            })
            .setNegativeButton("Cancel",null));
    }
    void tryAlternate(boolean manual){
        String alt=Core.alternateUrl(url);
        if(alt==null){ if(manual) Toast.makeText(this,"This link has no alternate format",Toast.LENGTH_SHORT).show(); return; }
        triedAlternate=true;
        showOverlay(alt.toLowerCase(java.util.Locale.ROOT).endsWith(".m3u8")?"Trying HLS…":"Trying MPEG-TS…");
        start(alt,title,streamId);
    }
    void showError(String msg){
        if(isFinishing()||isDestroyed()) return;
        ready=false; spinner.setVisibility(View.GONE);
        // the pause/play circle sat over the Next button and took its taps: hide it with the card
        if(hideCenter!=null) ui.removeCallbacks(hideCenter);
        if(centerPlay!=null){ centerPlay.animate().cancel(); centerPlay.setVisibility(View.GONE); }
        String m=msg==null?"":msg.trim();
        int nl=m.indexOf('\n'); if(nl>0) m=m.substring(0,nl);   // one short line, the buttons say the rest
        String up=m.toUpperCase(java.util.Locale.ROOT);
        if(up.contains("BAD_HTTP_STATUS")) m="The server refused this channel (offline or busy)";
        else if(up.contains("TIMEOUT")||up.contains("CONNECTION_FAILED")) m="The server did not answer in time";
        else if(up.contains("PARSING")||up.contains("DECODER")||up.contains("DECODING")) m="This stream format did not open, try "+(Core.alternateUrl(url)==null?"Retry":"TS / HLS");
        if(m.startsWith("Stream error: ")){ m=m.substring(14).replace("ERROR_CODE_","").replace('_',' ').toLowerCase(java.util.Locale.ROOT);
            if(!m.isEmpty()) m=Character.toUpperCase(m.charAt(0))+m.substring(1); }
        errView.setText(m);
        if(errAltBtn!=null){
            String alt=Core.alternateUrl(url);
            errAltBtn.setVisibility(alt==null?View.GONE:View.VISIBLE);
            if(alt!=null) errAltBtn.setText(alt.toLowerCase(java.util.Locale.ROOT).contains(".m3u8")?"HLS":"TS");
        }
        errorBox.setVisibility(View.VISIBLE);
        if(fullscreen) showControlsBriefly();
    }
    void step(int dir){
        if(qUrls==null||qUrls.isEmpty()){ showOverlay("No channel list"); return; }
        long now=System.currentTimeMillis();
        if(now-lastStepAt<450) return; // tez swipe par player ko saans lene do
        int next=qIndex+dir;
        if(hasEpisodes()&&(next<0||next>=qUrls.size())){
            showOverlay(dir>0?"Last episode":"First episode"); return;
        }
        lastStepAt=now;
        playQueueIndex((next+qUrls.size())%qUrls.size());
    }
    ImageView centerPlay; Runnable hideCenter;
    /** The middle button: shows on a tap (and while paused); tap it to pause or play. */
    void showCenter(){
        if(centerPlay==null||locked) return;
        boolean playing=player!=null&&player.isPlaying();
        centerPlay.setImageResource(playing?R.drawable.ic_pause:R.drawable.ic_play);
        if(centerPlay.getVisibility()!=View.VISIBLE){ centerPlay.setAlpha(0f); centerPlay.setVisibility(View.VISIBLE); centerPlay.animate().alpha(1f).setDuration(150).start(); }
        if(hideCenter!=null) ui.removeCallbacks(hideCenter);
        hideCenter=()->{ if(player!=null&&player.isPlaying()) centerPlay.animate().alpha(0f).setDuration(200).withEndAction(()->centerPlay.setVisibility(View.GONE)).start(); };
        ui.postDelayed(hideCenter,2500);
    }
    void togglePlay(){
        if(player==null) return;
        if(isLiveNow()&&!player.isPlaying()&&(staleLive||(livePausedAt>0&&System.currentTimeMillis()-livePausedAt>3000))){
            staleLive=false; livePausedAt=0; start(url,title,streamId); return; } // paused live: play from now, never behind
        staleLive=false;
        if(player.isPlaying()){ player.pause(); if(isLiveNow()) livePausedAt=System.currentTimeMillis(); }
        else { livePausedAt=0; player.play(); }
        updatePipActions();
        if(fullscreen) scheduleHideControls();
    }
    /** Full-screen only: clock + remaining time, transparent, no box.
        Portrait: no time over the video. */
    void updateFsTime(){
        if(clockView==null||fsTimeView==null) return;
        boolean pip=Build.VERSION.SDK_INT>=24&&isInPictureInPictureMode();
        if(!fullscreen||locked||pip){ // the small PiP window shows only the video
            clockView.setVisibility(View.GONE);
            fsTimeView.setVisibility(View.GONE);
            return;
        }
        clockView.setText(new java.text.SimpleDateFormat("hh:mm",java.util.Locale.US)
            .format(new java.util.Date()));
        clockView.setVisibility(View.VISIBLE);
        fsTimeView.setVisibility(View.GONE); // no remaining time (start / end are on the panel)
    }
    void updateCastIcon(){
        if(castBtn!=null)
            castBtn.setColorFilter(cast!=null&&cast.isConnected()?GOLD:Color.WHITE);
    }
    CastSupport.Request castRequest(){
        CastSupport.Request r=new CastSupport.Request();
        r.url=url; r.kind=kind==null?"live":kind;
        r.title=seriesTitle!=null&&hasEpisodes()?seriesTitle:title;
        r.subtitle=seriesTitle!=null&&hasEpisodes()?title
            :(infoTitle==null?"":infoTitle.getText().toString());
        if("No data".equals(r.subtitle)) r.subtitle="";
        r.poster=logo;
        if(player!=null){ r.positionMs=player.getCurrentPosition();
            r.durationMs=Math.max(0,player.getDuration()); }
        return r;
    }
    void showCastPicker(){
        if(isLocalFile()){
            Toast.makeText(this,"Downloaded videos cannot be cast",Toast.LENGTH_SHORT).show();
            return;
        }
        if(url==null||url.trim().isEmpty()){
            Toast.makeText(this,"The stream link is empty",Toast.LENGTH_SHORT).show();
            return;
        }
        if(cast==null){ Toast.makeText(this,"Chromecast is not available on this device",
            Toast.LENGTH_SHORT).show(); return; }
        saveResumeNow();
        cast.showPicker(this,castRequest());
        updateCastIcon();
    }
    /** Sound button menu: mute, audio track, volume, subtitles, speed. */
    void showAudioMenu(View anchor){
        java.util.List<MenuEntry> e=new java.util.ArrayList<>();
        int volPct=0;
        if(audio!=null){
            volPct=volumeLevel();
        }
        e.add(new MenuEntry(muted?R.drawable.ic_volume_off:R.drawable.ic_volume,
            muted?"Unmute":"Mute",muted?"Sound is off":"Sound is on",false,muted,
            ()->toggleMute()));
        e.add(new MenuEntry(R.drawable.ic_audio,"Audio track",
            trackSummary(C.TRACK_TYPE_AUDIO),true,
            ()->pickTrack(C.TRACK_TYPE_AUDIO,"Audio track")));
        e.add(new MenuEntry(R.drawable.ic_volume,"Volume",volPct+"%",true,
            ()->pickVolume()));
        e.add(new MenuEntry(R.drawable.ic_subtitle,"Subtitles",
            trackSummary(C.TRACK_TYPE_TEXT),true,
            ()->pickTrack(C.TRACK_TYPE_TEXT,"Subtitles")));
        e.add(new MenuEntry(R.drawable.ic_speed,"Playback speed",speed+"x",true,
            ()->pickSpeed()));
        showMenu(anchor,e);
    }
    void pickVolume(){
        if(audio==null){ Toast.makeText(this,"Volume is not available",Toast.LENGTH_SHORT).show(); return; }
        SeekBar bar=new SeekBar(this); bar.setMax(200);
        bar.setProgress(volumeLevel());
        if(bar.getProgressDrawable()!=null)
            bar.getProgressDrawable().setColorFilter(GOLD,android.graphics.PorterDuff.Mode.SRC_IN);
        if(bar.getThumb()!=null)
            bar.getThumb().setColorFilter(GOLD,android.graphics.PorterDuff.Mode.SRC_IN);
        bar.setPadding(dp(22),dp(18),dp(22),dp(10));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int prog,boolean fromUser){
                if(!fromUser) return;
                setVolumeLevel(prog);
            }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog)
            .setTitle("Volume").setView(bar).setPositiveButton("Done",null));
    }
    // ---------- calls: video keeps playing without sound, sound comes back after the call ----------
    android.media.AudioFocusRequest focusReq; boolean callMuted=false, focusPaused=false; int callVolSaved=-1;
    /** A phone or app call is ringing or going on (only while it took our sound away). */
    boolean inCall(){
        try{ int m=audio.getMode(); return m==AudioManager.MODE_IN_CALL||m==AudioManager.MODE_RINGTONE||(callMuted&&m==AudioManager.MODE_IN_COMMUNICATION); }catch(Throwable t){ return false; }
    }
    /** Call: media volume to zero (you can turn it up yourself during the call), the video keeps playing. */
    void callStart(){
        callMuted=true;
        try{ if(callVolSaved<0) callVolSaved=audio.getStreamVolume(AudioManager.STREAM_MUSIC); audio.setStreamVolume(AudioManager.STREAM_MUSIC,0,0); }catch(Throwable ignored){}
    }
    /** Call over: the volume comes back (unless you changed it during the call). */
    void callEnd(){
        if(!callMuted) return;
        callMuted=false;
        try{ if(callVolSaved>=0&&audio.getStreamVolume(AudioManager.STREAM_MUSIC)==0) audio.setStreamVolume(AudioManager.STREAM_MUSIC,callVolSaved,0); }catch(Throwable ignored){}
        callVolSaved=-1;
    }
    boolean audioModeCall(){ try{ int m=audio.getMode(); return m==AudioManager.MODE_IN_CALL||m==AudioManager.MODE_RINGTONE||m==AudioManager.MODE_IN_COMMUNICATION; }catch(Throwable t){ return false; } }
    /** Screen locked: the video stops (not during a call). */
    final android.content.BroadcastReceiver screenOff=new android.content.BroadcastReceiver(){
        @Override public void onReceive(Context c,android.content.Intent i){
            if(player==null) return;
            // locked (also during a call): pause, and stay paused after unlock — you press play yourself
            pausedByLock=true;
            try{ saveResumeNow(); player.pause(); focusPaused=false; }catch(Throwable ignored){}
        }
    };
    boolean screenOffOn=false, pausedByLock=false;
    void requestFocus(){
        if(!screenOffOn){ try{ registerReceiver(screenOff,new android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF)); screenOffOn=true; }catch(Throwable ignored){} }
        try{ if(focusReq!=null) audio.abandonAudioFocusRequest(focusReq); }catch(Throwable ignored){} // else its "focus lost" paused the new player
        try{
            focusReq=new android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setWillPauseWhenDucked(false).setOnAudioFocusChangeListener(this::onFocus,ui).build();
            audio.requestAudioFocus(focusReq);
        }catch(Throwable ignored){}
    }
    void onFocus(int f){
        if(player==null) return;
        switch(f){
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                if(inCall()||audioModeCall()) callStart();          // call: volume zero, keeps playing
                else if(player.getPlayWhenReady()){ focusPaused=true; player.pause(); }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                if(audioModeCall()) callStart(); else if(!muted) player.setVolume(0.25f);   // a message sound: quieter for a moment
                break;
            case AudioManager.AUDIOFOCUS_LOSS:
                if(audioModeCall()) callStart();
                else { focusPaused=false; player.pause(); }
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                callEnd(); player.setVolume(muted?0f:1f);                // sound back (unless you muted it)
                if(focusPaused&&!pausedByLock){ focusPaused=false; if(isLiveNow()) start(url,title,streamId); else player.play(); }
                break;
        }
    }
    void toggleMute(){
        muted=!muted;
        if(player!=null) player.setVolume(muted?0f:1f);
        if(muteBtn!=null) muteBtn.setImageResource(muted?R.drawable.ic_volume_off:R.drawable.ic_volume);
        showOverlay(muted?"Mute":"Sound on");
    }
    void updateFavIcon(){
        boolean fav=isWeb()?com.rex.iptv.web.Library.isFav(this,webPage()):key!=null&&store.favs().contains(key);
        favBtn.setImageResource(fav?R.drawable.ic_heart:R.drawable.ic_heart_border);
        favBtn.setColorFilter(fav?GOLD:Color.WHITE);
    }
    void toggleFav(){
        if(key==null) return;
        if(isWeb()){ // website favorites have their own list (Downloads → Favorites)
            boolean on=!com.rex.iptv.web.Library.isFav(this,webPage());
            com.rex.iptv.web.Library.setFav(this,webPage(),title,logo,on);
            Toast.makeText(this,on?"Favorite added":"Favorite removed",Toast.LENGTH_SHORT).show(); updateFavIcon(); return;
        }
        java.util.Set<String> f=store.favs();
        if(f.contains(key)){ f.remove(key); Toast.makeText(this,"Favorite removed",Toast.LENGTH_SHORT).show(); }
        else { f.add(key); Toast.makeText(this,"Favorite added",Toast.LENGTH_SHORT).show(); }
        store.setFavs(f); updateFavIcon();
    }
    void playQueueIndex(int w){
        if(qUrls==null||w<0||w>=qUrls.size()) return;
        if(w==qIndex){ // tapping the current episode restarts it
            if(player!=null){ player.seekTo(0); player.play(); }
            return;
        }
        saveResumeNow(); // remember how much of the current video was watched
        qIndex=w; catchup=false;
        if(qArchives!=null&&w<qArchives.size()&&qArchives.get(w)!=null) archiveDays=qArchives.get(w);
        key=keyAt(w);
        if(qLogos!=null&&w<qLogos.size()) logo=qLogos.get(w);
        if(qKinds!=null&&w<qKinds.size()) kind=qKinds.get(w);
        store.addRecent(key); store.addView(key); triedAlternate=false;
        if(hasEpisodes()){
            selectedSeason=seasonAt(w);
            showOverlay(Core.episodeLabel(seasonAt(w),episodeAt(w)));
        } else showOverlay(qTitles!=null&&w<qTitles.size()?qTitles.get(w):"");
        start(qUrls.get(w),qTitles!=null&&w<qTitles.size()?qTitles.get(w):"",
            qIds!=null&&w<qIds.size()?qIds.get(w):"");
        if(cast!=null&&cast.isConnected()) cast.load(castRequest());
        if(hasEpisodes()){ buildSeasonChips(); episodeAdapter.refilter(); }
    }
    void showQueue(){
        if(qTitles==null||qTitles.isEmpty()){ Toast.makeText(this,"No channel list available",Toast.LENGTH_SHORT).show(); return; }
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog)
            .setTitle(hasEpisodes()?"Episodes":"Channel list")
            .setSingleChoiceItems(qTitles.toArray(new String[0]),
                Math.max(0,Math.min(qIndex,qTitles.size()-1)),(d,w)->{
                d.dismiss(); playQueueIndex(w);
            }).setNegativeButton("Close",null));
    }
    /** Player menu (screenshot jaisa): Full search, Channel list, Program guide,
     *  Video & audio processing, PiP, Lock screen, External player. */
    // ---------- Tools (ideas from PLAYit, our own code) ----------
    long abA=-1, abB=-1, stopAt=0; boolean bgSound=false; int eqPreset=-1;
    android.media.audiofx.Equalizer eq;
    int menuWidth(){
        return fullscreen?sideWidth():Math.min(getResources().getDisplayMetrics().widthPixels-dp(28),dp(400));
    }
    void showTools(){
        if(isFinishing()||isDestroyed()) return;
        android.app.Dialog d=new android.app.Dialog(this); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        int panelW=menuWidth();
        ScrollView sc=boundedScroll(); sc.addView(toolsGrid(d,panelW));
        d.setContentView(sc);
        glassWindow(d,panelW);
        try{ d.show(); sideIfLandscape(d); }catch(Throwable ignored){}
    }
    /** The Tools tiles (4 in a row, sized from the panel width); a tap closes the dialog it sits in. */
    LinearLayout toolsGrid(android.app.Dialog d,int panelW){
        LinearLayout col=new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL); col.setPadding(dp(8),dp(10),dp(8),dp(10));
        TextView ti=tv("Tools",15,Color.WHITE,true); ti.setPadding(dp(8),0,0,dp(6)); col.addView(ti);
        android.widget.GridLayout g=new android.widget.GridLayout(this); g.setColumnCount(4); col.addView(g);
        String ab=abA<0?"Off":abB<0?"A set":Core.formatClock(abA)+"–"+Core.formatClock(abB);
        String stop=stopAt>0?((stopAt-System.currentTimeMillis())/60000+1)+" min":"Off";
        Object[][] it={
            {R.drawable.ic_speed,"Speed",speed+"x",(Runnable)this::pickSpeed},
            {R.drawable.ic_tune,"Quality",qualityLabel().split("  ")[0],(Runnable)this::pickQuality},
            {R.drawable.ic_refresh,"A-B repeat",ab,(Runnable)this::abRepeat},
            {R.drawable.ic_audio,"Equalizer",eqPreset<0?"Off":eqName(eqPreset),(Runnable)this::pickEq},
            {R.drawable.ic_speaker,"Sound boost",boost<=0?"Off":(100+boost)+"%",(Runnable)this::pickBoost},
            {R.drawable.ic_history,"Stop timer",stop,(Runnable)this::pickStop},
            {R.drawable.ic_playlist,"Background sound",bgSound?"On":"Off",(Runnable)()->{ bgSound=!bgSound;
                store.setPref("bg_sound",bgSound?"On":"Off");
                if(bgSound&&Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},91);
                showOverlay(bgSound?"Sound keeps playing when you leave: pause or close it from the notification":"Background sound off"); }},
            {R.drawable.ic_aspect,"Aspect",aspectLabel,(Runnable)this::pickAspect},
            {R.drawable.ic_subtitle,"Subtitles",trackSummary(C.TRACK_TYPE_TEXT),(Runnable)()->pickTrack(C.TRACK_TYPE_TEXT,"Subtitles")},
            {R.drawable.ic_pip,"Mini window","",(Runnable)this::enterPip},
            {R.drawable.ic_lock,"Lock","",(Runnable)this::lockScreen},
            {R.drawable.ic_info,"Info","",(Runnable)this::showStreamInfo},
        };
        // the cells are sized from the panel's own width, so the grid always fits (landscape: the slim side panel)
        int cw=(panelW-dp(16))/4;
        java.util.List<Object[]> items=new java.util.ArrayList<>(java.util.Arrays.asList(it));
        if(isLiveNow()&&qUrls!=null&&qUrls.size()>1) items.add(new Object[]{R.drawable.ic_grid,"Multi-view","",(Runnable)this::startMultiView});
        if(hasEpisodes()&&!isLocalFile()) items.add(new Object[]{R.drawable.ic_download,"Download season","",(Runnable)this::downloadSeason});
        for(Object[] x:items){
            LinearLayout c=new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL); c.setGravity(Gravity.CENTER_HORIZONTAL); c.setPadding(dp(2),dp(6),dp(2),dp(6));
            c.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33F5B800),null,bg(Color.WHITE,12)));
            FrameLayout ic=new FrameLayout(this); ic.setBackground(bgStroke(0x1FFFFFFF,0x26FFFFFF,12)); ic.addView(smallIcon((Integer)x[0],GOLD,18),new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
            c.addView(ic,new LinearLayout.LayoutParams(dp(fullscreen?34:40),dp(fullscreen?34:40)));
            TextView l=tv((String)x[1],10,Color.WHITE,false); l.setGravity(Gravity.CENTER); l.setPadding(0,dp(4),0,0); l.setMaxLines(2); c.addView(l,new LinearLayout.LayoutParams(-1,-2));
            String v=(String)x[2]; if(v!=null&&!v.isEmpty()){ TextView vv=tv(v,10,MUTED,false); vv.setGravity(Gravity.CENTER); vv.setSingleLine(); c.addView(vv,new LinearLayout.LayoutParams(-1,-2)); }
            final Runnable run=(Runnable)x[3]; c.setOnClickListener(vw->{ d.dismiss(); run.run(); });
            android.widget.GridLayout.LayoutParams lp=new android.widget.GridLayout.LayoutParams(); lp.width=cw; g.addView(c,lp);
        }
        return col;
    }
    void abRepeat(){
        if(player==null||!isVod()){ showOverlay("A-B repeat works on movies and episodes"); return; }
        long p=player.getCurrentPosition();
        if(abA<0){ abA=p; showOverlay("A set at "+Core.formatClock(p)+": open Tools again at the end point"); }
        else if(abB<0){ if(p<=abA+1000){ showOverlay("B must be after A"); return; } abB=p; player.seekTo(abA); showOverlay("Repeating "+Core.formatClock(abA)+" – "+Core.formatClock(abB)); }
        else { abA=-1; abB=-1; showOverlay("A-B repeat off"); }
    }
    String eqName(int i){ try{ return eq!=null?eq.getPresetName((short)i):"On"; }catch(Throwable e){ return "On"; } }
    void pickEq(){
        if(player==null) return;
        try{ if(eq==null){ eq=new android.media.audiofx.Equalizer(0,player.getAudioSessionId()); } }catch(Throwable e){ showOverlay("Equalizer is not available on this phone"); return; }
        int n=eq.getNumberOfPresets(); String[] names=new String[n+1]; names[0]="Off";
        for(int i=0;i<n;i++) names[i+1]=eq.getPresetName((short)i);
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Equalizer").setSingleChoiceItems(names,eqPreset+1,(dd,w)->{ dd.dismiss();
            try{ if(w==0){ eq.setEnabled(false); eqPreset=-1; } else { eq.usePreset((short)(w-1)); eq.setEnabled(true); eqPreset=w-1; } showOverlay("Equalizer: "+names[w]); }catch(Throwable e){ showOverlay("Equalizer could not change"); } }));
    }
    void pickBoost(){
        String[] o={"Off (100%)","125%","150%","175%","200%"}; int[] v={0,25,50,75,100};
        int cur=0; for(int i=0;i<v.length;i++) if(v[i]==boost) cur=i;
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Sound boost").setSingleChoiceItems(o,cur,(dd,w)->{ dd.dismiss();
            boost=v[w]; applyBoost(); showOverlay(boost>0?"🔊 Sound "+(100+boost)+"%":"Sound boost off"); }));
    }
    void pickStop(){
        String[] o={"Off","15 minutes","30 minutes","45 minutes","1 hour","2 hours"}; int[] m={0,15,30,45,60,120};
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Stop playing after").setItems(o,(dd,w)->{
            stopAt=m[w]==0?0:System.currentTimeMillis()+m[w]*60_000L; showOverlay(m[w]==0?"Stop timer off":"Stops in "+o[w]); }));
    }
    /** ≡ menu like the reference player: a simple card in the middle (landscape: from the right). */
    void showPlayerMenu(View anchor){
        java.util.List<MenuEntry> e=new java.util.ArrayList<>();
        e.add(new MenuEntry(R.drawable.ic_search,"Full search","",false,()->showFullSearch()));
        e.add(new MenuEntry(R.drawable.ic_list,hasEpisodes()?"Episode list":isLiveNow()||catchup?"Channel list":"Movie list","",false,()->showQueue()));
        if(isLiveNow()||catchup) e.add(new MenuEntry(R.drawable.ic_guide,"Program guide","",false,()->showProgramGuide()));
        if(catchup) e.add(new MenuEntry(R.drawable.ic_tv,"Back to live","",false,()->backToLive()));
        else if(isLiveNow()&&archiveDays>0&&iServer!=null)
            e.add(new MenuEntry(R.drawable.ic_history,"Catch-up","",false,()->showCatchup()));
        e.add(new MenuEntry(R.drawable.ic_movie,"Video & audio processing","",false,()->showProcessingMenu(anchor)));
        e.add(new MenuEntry(R.drawable.ic_pip,"Picture-in-picture","",false,()->enterPip()));
        e.add(new MenuEntry(R.drawable.ic_lock,"Lock screen","",false,()->lockScreen()));
        e.add(new MenuEntry(R.drawable.ic_external,"External player","",false,()->openExternal()));
        centerMenu(e,true); // the Tools box comes with the ≡ menu (portrait and landscape)
    }
    void centerMenu(java.util.List<MenuEntry> entries){ centerMenu(entries,false); }
    void centerMenu(java.util.List<MenuEntry> entries,boolean withTools){
        if(isFinishing()||isDestroyed()||!initialized) return;
        if(fullscreen&&hideControls!=null) ui.removeCallbacks(hideControls);
        android.app.Dialog d=new android.app.Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout col=new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12),dp(4),dp(12),dp(4));
        int rowH=dp(fullscreen?42:46);
        for(int i=0;i<entries.size();i++){
            MenuEntry e=entries.get(i);
            LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL); row.setFocusable(true);
            row.setPadding(dp(6),0,dp(4),0);
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33F5B800),null,bg(Color.WHITE,8)));
            row.addView(smallIcon(e.icon,GOLD,20));
            TextView l=tv(e.label,14,Color.WHITE,false); l.setPadding(dp(16),0,dp(8),0); l.setSingleLine();
            l.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(l,new LinearLayout.LayoutParams(0,-2,1));
            if(e.sub!=null&&!e.sub.isEmpty()){ TextView sv=tv(e.sub,12,MUTED,false); sv.setSingleLine(); sv.setMaxWidth(dp(110));
                sv.setEllipsize(android.text.TextUtils.TruncateAt.END); row.addView(sv); }
            if(e.checked) row.addView(smallIcon(R.drawable.ic_check,GOLD,16));
            row.setOnClickListener(v->{ d.dismiss(); e.action.run(); });
            col.addView(row,new LinearLayout.LayoutParams(-1,rowH));
            if(i<entries.size()-1){ View div=new View(this); div.setBackgroundColor(0x1FFFFFFF);
                LinearLayout.LayoutParams dl=new LinearLayout.LayoutParams(-1,1); dl.leftMargin=dp(42); col.addView(div,dl); }
        }
        int sw=getResources().getDisplayMetrics().widthPixels;
        int panelW=withTools?menuWidth():fullscreen?sideWidth():Math.min((int)(sw*0.78f),dp(340));
        if(withTools){
            View div=new View(this); div.setBackgroundColor(0x33F5B800);
            LinearLayout.LayoutParams dl=new LinearLayout.LayoutParams(-1,1); dl.topMargin=dp(4); col.addView(div,dl);
            LinearLayout tg=toolsGrid(d,panelW-dp(24)); tg.setPadding(0,dp(8),0,dp(6)); col.addView(tg);
        }
        ScrollView sc=boundedScroll(); sc.addView(col);
        d.setContentView(sc);
        d.setCanceledOnTouchOutside(true);
        d.setOnDismissListener(x->{ if(fullscreen) scheduleHideControls(); });
        glassWindow(d,panelW);
        try{ d.show(); sideIfLandscape(d); }catch(Throwable ignored){}
    }
    void showFullSearch(){
        if(qTitles==null||qTitles.isEmpty()){
            Toast.makeText(this,"No channel list available for search",Toast.LENGTH_SHORT).show(); return;
        }
        LinearLayout col=new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18),dp(8),dp(18),dp(8));
        EditText box=new EditText(this);
        box.setHint(hasEpisodes()?"Search episodes…":"Search channels…"); box.setHintTextColor(MUTED);
        box.setTextColor(Color.WHITE); box.setTextSize(16); box.setSingleLine(true);
        box.setBackground(bgStroke(ROW,0xFF34363F,12));
        box.setPadding(dp(14),dp(11),dp(14),dp(11));
        col.addView(box);
        ListView list=new ListView(this); list.setDividerHeight(dp(1));
        col.addView(list,new LinearLayout.LayoutParams(-1,dp(340)));
        final java.util.List<Integer> idx=new java.util.ArrayList<>();
        Runnable refresh=()->{
            String q=box.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            idx.clear(); java.util.List<String> names=new java.util.ArrayList<>();
            for(int i=0;i<qTitles.size()&&names.size()<300;i++)
                if(q.isEmpty()||(qTitles.get(i)!=null&&qTitles.get(i).toLowerCase(java.util.Locale.ROOT).contains(q))){
                    idx.add(i); names.add(qTitles.get(i)==null?"":qTitles.get(i)); }
            list.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_list_item_1,names));
        };
        box.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence a,int b,int c,int d){}
            public void onTextChanged(CharSequence a,int b,int c,int d){ refresh.run(); }
            public void afterTextChanged(android.text.Editable e){}
        });
        AlertDialog dlg=new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog)
            .setTitle("Full search").setView(col)
            .setNegativeButton("Close",null).create();
        list.setOnItemClickListener((parent,v,pos,id)->{ dlg.dismiss(); playQueueIndex(idx.get(pos)); });
        refresh.run();
        if(!isFinishing()&&!isDestroyed()){ try{ dlg.show(); }catch(Throwable ignored){} }
        box.requestFocus();
    }
    void showProgramGuide(){
        String epg=epgView.getText().toString();
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog)
            .setTitle(title==null||title.isEmpty()?"Program guide":title)
            .setMessage(epg.isEmpty()?"EPG not available":epg)
            .setPositiveButton("Close",null));
    }
    void showProcessingMenu(View anchor){
        java.util.List<MenuEntry> e=new java.util.ArrayList<>();
        e.add(new MenuEntry(R.drawable.ic_movie,"Decoder",Core.normalizeProcessing(store.pref("processing_default","Auto")),true,()->pickDecoder()));
        e.add(new MenuEntry(R.drawable.ic_tune,"Quality",qualityLabel().split("  ")[0],true,()->pickQuality()));
        e.add(new MenuEntry(R.drawable.ic_aspect,"Aspect ratio",aspectLabel,true,()->pickAspect()));
        e.add(new MenuEntry(R.drawable.ic_audio,"Audio track",trackSummary(C.TRACK_TYPE_AUDIO),true,
            ()->pickTrack(C.TRACK_TYPE_AUDIO,"Audio track")));
        e.add(new MenuEntry(R.drawable.ic_subtitle,"Subtitles",trackSummary(C.TRACK_TYPE_TEXT),true,
            ()->pickTrack(C.TRACK_TYPE_TEXT,"Subtitles")));
        e.add(new MenuEntry(R.drawable.ic_speed,"Playback speed",speed+"x",true,()->pickSpeed()));
        e.add(new MenuEntry(R.drawable.ic_volume,"Volume",(audio==null?100:volumeLevel())+"%",true,()->pickVolume()));
        e.add(new MenuEntry(R.drawable.ic_speaker,"Sound boost",boost<=0?"Off":(100+boost)+"%",true,()->pickBoost()));
        e.add(new MenuEntry(muted?R.drawable.ic_volume_off:R.drawable.ic_volume,muted?"Sound on":"Mute","",false,muted,()->toggleMute()));
        e.add(new MenuEntry(R.drawable.ic_info,"Stream info","",false,()->showStreamInfo()));
        centerMenu(e);
    }
    void pickAspect(){
        String[] opts={"Fit","Fill","Zoom"};
        int cur=java.util.Arrays.asList(opts).indexOf(aspectLabel);
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Aspect ratio")
            .setSingleChoiceItems(opts,Math.max(0,cur),(d,w)->{
                d.dismiss(); applyAspect(opts[w],true);
            }).setNegativeButton("Cancel",null));
    }
    void pickSpeed(){
        float[] vals={0.25f,0.5f,0.75f,1f,1.25f,1.5f,2f};
        String[] opts=new String[vals.length]; int cur=3;
        for(int i=0;i<vals.length;i++){ opts[i]=vals[i]+"x"; if(vals[i]==speed) cur=i; }
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Playback speed")
            .setSingleChoiceItems(opts,cur,(d,w)->{
                d.dismiss(); setSpeed(vals[w]);
            }).setNegativeButton("Cancel",null));
    }
    String trackSummary(int type){
        if(player==null) return "No data";
        int n=0; String sel="";
        for(Tracks.Group g:player.getCurrentTracks().getGroups()){
            if(g.getType()!=type) continue;
            for(int i=0;i<g.length;i++){ n++;
                if(g.isTrackSelected(i)) sel=trackLabel(g.getTrackFormat(i),i);
            }
        }
        if(n==0) return type==C.TRACK_TYPE_TEXT?"Off / none":"No data";
        return sel.isEmpty()?n+" available":sel;
    }
    String trackLabel(Format f,int i){
        StringBuilder sb=new StringBuilder();
        if(f.label!=null&&!f.label.isEmpty()) sb.append(f.label);
        else if(f.language!=null&&!f.language.isEmpty()&&!f.language.equals("und"))
            sb.append(new java.util.Locale(f.language).getDisplayLanguage());
        else sb.append("Track ").append(i+1);
        if(f.channelCount>0) sb.append("  •  ").append(f.channelCount==1?"Mono":f.channelCount==2?"Stereo":f.channelCount+" ch");
        if(f.bitrate>0) sb.append("  •  ").append(Math.round(f.bitrate/1000f)).append(" kbps");
        if(f.codecs!=null&&!f.codecs.isEmpty()) sb.append("  •  ").append(f.codecs);
        return sb.toString();
    }
    void pickTrack(int type,String titleText){
        if(player==null){ Toast.makeText(this,"The player is not ready yet",Toast.LENGTH_SHORT).show(); return; }
        java.util.List<Tracks.Group> groups=new java.util.ArrayList<>();
        java.util.List<Integer> indexes=new java.util.ArrayList<>();
        java.util.List<String> labels=new java.util.ArrayList<>();
        if(type==C.TRACK_TYPE_TEXT){ groups.add(null); indexes.add(-1); labels.add("Off"); }
        int checked=type==C.TRACK_TYPE_TEXT?0:-1;
        for(Tracks.Group g:player.getCurrentTracks().getGroups()){
            if(g.getType()!=type) continue;
            for(int i=0;i<g.length;i++){
                if(g.isTrackSelected(i)) checked=labels.size();
                groups.add(g); indexes.add(i); labels.add(trackLabel(g.getTrackFormat(i),i));
            }
        }
        if(labels.isEmpty()||(type==C.TRACK_TYPE_TEXT&&labels.size()==1)){
            Toast.makeText(this,titleText+" is not available in this stream",Toast.LENGTH_SHORT).show(); return;
        }
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle(titleText)
            .setSingleChoiceItems(labels.toArray(new String[0]),checked,(d,w)->{
                d.dismiss();
                try{
                    if(indexes.get(w)<0){
                        player.setTrackSelectionParameters(player.getTrackSelectionParameters()
                            .buildUpon().setTrackTypeDisabled(type,true).build());
                        if(type==C.TRACK_TYPE_TEXT) subsOn=false;
                        showOverlay("Subtitles off");
                    } else {
                        player.setTrackSelectionParameters(player.getTrackSelectionParameters()
                            .buildUpon().setTrackTypeDisabled(type,false)
                            .setOverrideForType(new TrackSelectionOverride(
                                groups.get(w).getMediaTrackGroup(),indexes.get(w))).build());
                        if(type==C.TRACK_TYPE_TEXT) subsOn=true;
                        showOverlay(labels.get(w));
                    }
                }catch(Exception ex){ Toast.makeText(this,"The track could not be changed",Toast.LENGTH_SHORT).show(); }
            }).setNegativeButton("Cancel",null));
    }
    // ---------- quality: automatic by network, or one picked by hand ----------
    int pickedHeight=0; // 0 = highest (default), -1 = automatic (follows the net), >0 = that quality
    static boolean onMobileData(android.content.Context c){
        try{ android.net.ConnectivityManager cm=(android.net.ConnectivityManager)c.getSystemService(CONNECTIVITY_SERVICE);
            android.net.NetworkCapabilities nc=cm.getNetworkCapabilities(cm.getActiveNetwork());
            return nc!=null&&!nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED); }catch(Throwable t){ return false; }
    }
    /** Height from Settings for this network (0 = best). "1080p", or older names like "Full HD (1080p)". */
    int autoCap(){
        String v=onMobileData(this)?store.pref("q_mobile","Best"):store.pref("q_wifi","Best");
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("(\\d{3,4})p").matcher(v);
        return m.find()?Integer.parseInt(m.group(1)):0;
    }
    boolean qualityForced=false;
    /** Put the quality rule on the player (call when a stream starts). */
    void applyQuality(){
        if(player==null) return;
        try{
            androidx.media3.common.TrackSelectionParameters.Builder b=player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO);
            b.clearVideoSizeConstraints(); b.setForceLowestBitrate(false); b.setForceHighestSupportedBitrate(false);
            qualityForced=false;
            b.setViewportSize(Integer.MAX_VALUE,Integer.MAX_VALUE,true);   // never held down to the screen size
            if(pickedHeight>0){
                // you picked a quality: that exact track, no automatic switching
                androidx.media3.common.TrackGroup best=null; int bi=-1, bh=0;
                for(Tracks.Group g:player.getCurrentTracks().getGroups()){
                    if(g.getType()!=C.TRACK_TYPE_VIDEO) continue;
                    for(int i=0;i<g.length;i++){ int h=g.getTrackFormat(i).height;
                        if(g.isTrackSupported(i)&&h>0&&h<=pickedHeight&&h>bh){ bh=h; best=g.getMediaTrackGroup(); bi=i; } }
                }
                if(best!=null){ b.setOverrideForType(new androidx.media3.common.TrackSelectionOverride(best,bi)); qualityForced=true; }
                else { b.setMaxVideoSize(Integer.MAX_VALUE,pickedHeight).setForceHighestSupportedBitrate(true); qualityForced=!player.getCurrentTracks().isEmpty(); }
            } else if(pickedHeight==0){
                int cap=autoCap();
                // default: the highest quality (or the highest up to the Settings quality), even if the site starts at 360p
                if(cap>0) b.setMaxVideoSize(Integer.MAX_VALUE,cap);
                b.setForceHighestSupportedBitrate(true);
            }   // -1: automatic, the player follows the net
            player.setTrackSelectionParameters(b.build());
        }catch(Throwable ignored){}
    }
    String qualityLabel(){
        String cur="";
        try{ androidx.media3.common.Format f=player==null?null:player.getVideoFormat(); if(f!=null&&f.height>0) cur=f.height+"p"; }catch(Throwable ignored){}
        String mode=pickedHeight>0?pickedHeight+"p":pickedHeight<0?"Auto":"Highest"+(autoCap()>0?" ≤"+autoCap()+"p":"");
        return mode+(cur.isEmpty()?"":"  •  now "+cur)+(onMobileData(this)?"  •  data":"");
    }
    /** Quality card: Best (the highest the source has) on top, then every other quality the source offers,
     *  Auto (follows your net) only when there is a choice; one quality = a short note. */
    void pickQuality(){
        if(player==null||isFinishing()||isDestroyed()) return;
        java.util.TreeSet<Integer> hs=new java.util.TreeSet<>(java.util.Collections.reverseOrder());
        for(Tracks.Group g:player.getCurrentTracks().getGroups()){
            if(g.getType()!=C.TRACK_TYPE_VIDEO) continue;
            for(int i=0;i<g.length;i++){ int h=g.getTrackFormat(i).height; if(h>0&&g.isTrackSupported(i)) hs.add(h); }
        }
        int now=0; try{ Format f=player.getVideoFormat(); if(f!=null) now=f.height; }catch(Throwable ignored){}
        if(hs.isEmpty()&&now>0) hs.add(now);
        int cap=autoCap();
        int best=hs.isEmpty()?0:hs.first(); if(cap>0) for(int h:hs) if(h<=cap){ best=h; break; }
        android.app.Dialog d=new android.app.Dialog(this); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE); if(d.getWindow()!=null) d.getWindow().setWindowAnimations(android.R.style.Animation_Dialog);
        LinearLayout col=new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL); col.setPadding(dp(8),dp(12),dp(8),dp(10));
        TextView title=tv("Quality",17,Color.WHITE,true); title.setPadding(dp(12),0,0,dp(2)); col.addView(title);
        TextView sub=tv(now>0?"Playing "+qName(now):"Choose how the video plays",12,MUTED,false); sub.setPadding(dp(12),0,0,dp(10)); col.addView(sub);
        java.util.List<Object[]> rows=new java.util.ArrayList<>();
        rows.add(new Object[]{0,"Best"+(best>0?"  ·  "+best+"p":""),cap>0?"Highest up to "+cap+"p (Settings)":"Always the highest the source has"});
        if(hs.size()>1) for(int h:hs) rows.add(new Object[]{h,qName(h),h==now?"Playing now":""});
        if(hs.size()>1) rows.add(new Object[]{-1,"Auto","Follows your internet speed"});
        LinearLayout sv=new LinearLayout(this); sv.setOrientation(LinearLayout.VERTICAL); LinearLayout list=new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL); sv.addView(list);
        for(Object[] r:rows){
            int val=(Integer)r[0]; boolean on=val==pickedHeight;
            LinearLayout row=new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(14),dp(11),dp(12),dp(11));
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33F5B800),on?bg(0x26F5B800,12):null,bg(Color.WHITE,12)));
            LinearLayout tx=new LinearLayout(this); tx.setOrientation(LinearLayout.VERTICAL);
            tx.addView(tv((String)r[1],15,on?GOLD:Color.WHITE,true));
            String s2=(String)r[2]; if(!s2.isEmpty()) tx.addView(tv(s2,11,MUTED,false));
            row.addView(tx,new LinearLayout.LayoutParams(0,-2,1));
            if(on) row.addView(smallIcon(R.drawable.ic_check,GOLD,20));
            row.setOnClickListener(v->{ d.dismiss(); pickedHeight=val; applyQuality();
                showOverlay(val==0?"Quality: Best":val<0?"Quality: Auto":"Quality: "+val+"p"); });
            list.addView(row);
        }
        col.addView(sv,new LinearLayout.LayoutParams(-1,-2));
        if(hs.size()<=1){ TextView note=tv(hs.isEmpty()?"The source has not said its quality yet.":"The source sends only this quality ("+hs.first()+"p).",12,MUTED,false);
            note.setPadding(dp(14),dp(8),dp(12),dp(4)); col.addView(note); }
        ScrollView outer=boundedScroll(); outer.addView(col);
        d.setContentView(outer);
        glassWindow(d,fullscreen?sideWidth():Math.min(getResources().getDisplayMetrics().widthPixels-dp(48),dp(340)));
        try{ d.show(); sideIfLandscape(d); }catch(Throwable ignored){}
    }
    static String qName(int h){
        String tag=h>=2000?"4K":h>=1400?"2K":h>=1000?"Full HD":h>=700?"HD":h>=470?"SD":"";
        return h+"p"+(tag.isEmpty()?"":"  "+tag);
    }
    void lockScreen(){
        if(centerPlay!=null) centerPlay.setVisibility(View.GONE);
        locked=true; lockBtn.setVisibility(View.VISIBLE); updateFsTime(); updateBadges();
        headerBar.setVisibility(View.GONE);
        belowCol.setVisibility(View.GONE);
        showOverlay("Screen locked");
    }
    void unlockScreen(){
        locked=false; lockBtn.setVisibility(View.GONE); updateFsTime(); updateBadges();
        applyOrientation(fullscreen);
        showOverlay("Unlocked");
    }
    void openExternal(){
        if(url==null||url.trim().isEmpty()){ Toast.makeText(this,"The stream link is empty",Toast.LENGTH_SHORT).show(); return; }
        try{
            Intent i=new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse(url),"video/*");
            if(player!=null) player.pause();
            leaveByApp=true;
            startActivity(Intent.createChooser(i,"External player"));
        }catch(Throwable e){
            Toast.makeText(this,"No external player found",Toast.LENGTH_SHORT).show();
        }
    }
    /** i wala info: Quality (resolution/fps/codec/audio/subtitles) + Description. */
    void showInfo(){
        String program=infoTitle.getText().toString().trim();
        if(program.isEmpty()) program="No data";
        StringBuilder q=new StringBuilder();
        if(player!=null){
            Format vf=player.getVideoFormat(), af=player.getAudioFormat();
            if(vf!=null){
                q.append("Video: ");
                if(vf.width>0&&vf.height>0) q.append(vf.width).append(" × ").append(vf.height);
                else q.append("—");
                if(vf.frameRate>0) q.append(", ").append(String.format(java.util.Locale.US,"%.1f",vf.frameRate)).append(" fps");
                String codec=vf.codecs!=null&&!vf.codecs.isEmpty()?vf.codecs:vf.sampleMimeType;
                if(codec!=null&&!codec.isEmpty()) q.append(", ").append(codec);
                if(vf.bitrate>0) q.append(", ").append(String.format(java.util.Locale.US,"%.1f",vf.bitrate/1_000_000f)).append(" Mbps");
                q.append("\n");
            }
            if(af!=null){
                q.append("Audio: ");
                String lang=af.language!=null&&!af.language.isEmpty()&&!af.language.equals("und")
                    ?new java.util.Locale(af.language).getDisplayLanguage():"—";
                q.append(lang);
                if(af.channelCount>0) q.append(", ").append(af.channelCount==1?"Mono":af.channelCount==2?"Stereo":af.channelCount+" channels");
                if(af.sampleRate>0) q.append(", ").append(af.sampleRate/1000).append(" kHz");
                String codec=af.codecs!=null&&!af.codecs.isEmpty()?af.codecs:af.sampleMimeType;
                if(codec!=null&&!codec.isEmpty()) q.append(", ").append(codec);
                if(af.bitrate>0) q.append(", ").append(Math.round(af.bitrate/1000f)).append(" kbps");
                q.append("\n");
            }
            int v=0,a=0,t=0;
            for(Tracks.Group g:player.getCurrentTracks().getGroups()){
                if(g.getType()==C.TRACK_TYPE_VIDEO) v+=g.length;
                else if(g.getType()==C.TRACK_TYPE_AUDIO) a+=g.length;
                else if(g.getType()==C.TRACK_TYPE_TEXT) t+=g.length;
            }
            q.append("Tracks: video ").append(v).append(", audio ").append(a)
             .append(", subtitles ").append(t).append("\n");
        }
        if(url!=null){
            String low=url.toLowerCase(java.util.Locale.ROOT);
            q.append("Stream: ").append(low.contains(".m3u8")?"HLS (.m3u8)":low.contains(".ts")?"MPEG-TS (.ts)":"Direct")
             .append("  •  Aspect: ").append(aspectLabel).append("  •  Speed: ").append(speed).append("x");
        }
        if(q.length()==0) q.append("No data");
        // Description EPG se: pehli NOW line ke baad wali tafseel
        String desc="";
        String epg=epgView.getText().toString();
        if(!epg.equals("EPG not available")){
            for(String line:epg.split("\n")){
                String l=line.trim();
                if(l.isEmpty()||l.startsWith("▶")||l.startsWith("•")) continue;
                desc=l; break;
            }
        }
        LinearLayout col=new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(22),dp(18),dp(22),dp(8));
        TextView head=tv(program,15,GOLD,true); head.setMaxLines(2);
        col.addView(head);
        TextView qh=tv("Quality",15,Color.WHITE,true); qh.setPadding(0,dp(14),0,dp(4));
        col.addView(qh);
        col.addView(tv(q.toString().trim(),14,0xFFE4E6EB,false));
        TextView dh=tv("Description",15,Color.WHITE,true); dh.setPadding(0,dp(14),0,dp(4));
        col.addView(dh);
        col.addView(tv(desc.isEmpty()?"No description.":desc,14,0xFFE4E6EB,false));
        if(isWeb()){ // website videos: the page's link, a tap opens it
            TextView lh=tv("Link",15,Color.WHITE,true); lh.setPadding(0,dp(14),0,dp(4)); col.addView(lh);
            TextView link=tv(webPage(),14,GOLD,false); link.setMaxLines(3); link.setEllipsize(android.text.TextUtils.TruncateAt.END);
            link.setPadding(0,dp(4),0,dp(4)); link.setOnClickListener(v->openPage()); col.addView(link);
        }
        View div=new View(this); div.setBackgroundColor(GOLD);
        LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(-1,dp(1));
        dlp.topMargin=dp(18); col.addView(div,dlp);
        AlertDialog.Builder ib=new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setView(col).setPositiveButton("Close",null);
        if(isWeb()) ib.setNeutralButton("Copy link",(d,w)->copyLinks());
        showDialogSafe(ib);
    }
    /** Website videos: the video's page in the browser (its own player, the videos caught there). */
    void openPage(){
        try{ if(player!=null) player.pause(); saveResumeNow(); }catch(Throwable ignored){}
        leaveByApp=true;
        startActivity(new Intent(this,com.rex.iptv.web.BrowserActivity.class).putExtra("url",webPage()).putExtra("watch",true));
    }
    /** Website videos: copy the video's stream link or its page link. */
    void copyLinks(){
        final String page=getIntent().getStringExtra("page");
        java.util.List<String> labels=new java.util.ArrayList<>(); final java.util.List<String> values=new java.util.ArrayList<>();
        if(url!=null&&url.startsWith("http")){ labels.add("Copy video link"); values.add(url); }
        if(page!=null&&page.startsWith("http")){ labels.add("Copy page link"); values.add(page); }
        if(values.isEmpty()) return;
        showDialogSafe(new AlertDialog.Builder(this,R.style.Theme_ReX_Dialog).setTitle("Copy link")
            .setItems(labels.toArray(new String[0]),(d,w)->{
                android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE);
                if(cm!=null) cm.setPrimaryClip(android.content.ClipData.newPlainText("link",values.get(w)));
                Toast.makeText(this,"Link copied",Toast.LENGTH_SHORT).show(); }));
    }
    void loadEpg(){
        if(server==null||streamId==null||streamId.isEmpty()) return;
        final String sid=streamId; final int gen=playGen;
        try{ epgIo.execute(()->{ try{
            Core.Playlist p=new Core.Playlist(); p.server=server; p.user=user; p.pass=pass; p.type="xtream";
            if(userAgent!=null&&!userAgent.trim().isEmpty()){ p.defaultUa=false; p.userAgent=userAgent; }
            String epg=new Core.Xtream(p).shortEpg(sid);
            ui.post(()->{
                if(gen!=playGen||!sid.equals(streamId)||isFinishing()||isDestroyed()) return; // channel badal gaya
                if(epg.isEmpty()){ epgView.setText("EPG not available"); return; }
                epgView.setText(epg);
                String first=epg.split("\n")[0].replace("▶ NOW: ","").trim();
                String prog=first.replaceFirst("^\\d{1,2}:\\d{2}\\s(AM|PM)\\s–\\s\\d{1,2}:\\d{2}\\s(AM|PM)\\s*","").trim();
                infoTitle.setText(prog.isEmpty()?(first.isEmpty()?"No data":first):prog);
                // "01:00 PM – 02:00 PM  Title" se progress
                try{
                    java.util.regex.Matcher m=java.util.regex.Pattern
                        .compile("(\\d{1,2}):(\\d{2})\\s(AM|PM)\\s–\\s(\\d{1,2}):(\\d{2})\\s(AM|PM)")
                        .matcher(first);
                    if(m.find()){
                        java.util.Calendar now=java.util.Calendar.getInstance();
                        int cur=now.get(java.util.Calendar.HOUR_OF_DAY)*60+now.get(java.util.Calendar.MINUTE);
                        int st=toMin(m.group(1),m.group(2),m.group(3));
                        int en=toMin(m.group(4),m.group(5),m.group(6));
                        if(en<=st) en+=24*60;
                        int c2=cur<st?cur+24*60:cur;
                        long startMs=System.currentTimeMillis()-(c2-st)*60_000L;
                        startMs-=startMs%60_000L;
                        setLiveSlot(startMs,startMs+(en-st)*60_000L);   // live: how far the TV programme is
                    }
                }catch(Exception ignored){}
            });
          }catch(Throwable ignored){}
        }); }catch(Throwable ignored){}
    }
    int toMin(String h,String m,String ap){
        int hh=Integer.parseInt(h)%12; if("PM".equals(ap)) hh+=12;
        return hh*60+Integer.parseInt(m);
    }
    void enterPip(){
        if(Build.VERSION.SDK_INT>=26){
            try{ enterPictureInPictureMode(pipParams()); }
            catch(Throwable e){ Toast.makeText(this,"PiP not supported",Toast.LENGTH_SHORT).show(); }
        }
    }
    /** Small window: just Play/Pause from us; Android adds full screen and close. */
    @android.annotation.TargetApi(26) PictureInPictureParams pipParams(){
        PictureInPictureParams.Builder b=new PictureInPictureParams.Builder().setAspectRatio(tall?new Rational(9,16):new Rational(16,9));
        try{
            boolean playing=player!=null&&(player.isPlaying()||player.getPlayWhenReady());
            android.app.PendingIntent pi=android.app.PendingIntent.getBroadcast(this,77,new android.content.Intent(PIP_ACTION).setPackage(getPackageName()),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT|android.app.PendingIntent.FLAG_IMMUTABLE);
            android.app.RemoteAction a=new android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this,playing?R.drawable.ic_pause:R.drawable.ic_play),
                playing?"Pause":"Play",playing?"Pause":"Play",pi);
            java.util.ArrayList<android.app.RemoteAction> l=new java.util.ArrayList<>(); l.add(a);
            android.app.PendingIntent fi=android.app.PendingIntent.getBroadcast(this,78,new android.content.Intent(PIP_FULL).setPackage(getPackageName()),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT|android.app.PendingIntent.FLAG_IMMUTABLE);
            l.add(new android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this,R.drawable.ic_fullscreen),"Full screen","Full screen",fi));
            b.setActions(l);
        }catch(Throwable ignored){}
        return b.build();
    }
    static final String PIP_ACTION="com.rex.iptv.PIP_TOGGLE", PIP_FULL="com.rex.iptv.PIP_FULL";
    boolean pipRxOn=false;
    final android.content.BroadcastReceiver pipRx=new android.content.BroadcastReceiver(){
        @Override public void onReceive(android.content.Context c,android.content.Intent i){
            if(PIP_FULL.equals(i.getAction())){ // back to the full player
                try{ ((android.app.ActivityManager)getSystemService(ACTIVITY_SERVICE)).moveTaskToFront(getTaskId(),0); }catch(Throwable ignored){}
                return; }
            if(player==null) return;
            if(player.isPlaying()) player.pause(); else player.play();
            updatePipActions();
        }
    };
    void updatePipActions(){
        if(Build.VERSION.SDK_INT<26||!isInPictureInPictureMode()) return;
        ui.postDelayed(()->{ try{ setPictureInPictureParams(pipParams()); }catch(Throwable ignored){} },150);
    }
    @Override public void onPictureInPictureModeChanged(boolean inPip,Configuration c){
        super.onPictureInPictureModeChanged(inPip,c);
        if(inPip&&centerPlay!=null) centerPlay.setVisibility(View.GONE);
        try{
            if(inPip&&!pipRxOn){ android.content.IntentFilter pf=new android.content.IntentFilter(PIP_ACTION); pf.addAction(PIP_FULL);
                if(Build.VERSION.SDK_INT>=33) registerReceiver(pipRx,pf,android.content.Context.RECEIVER_NOT_EXPORTED);
                else registerReceiver(pipRx,pf); pipRxOn=true; updatePipActions(); }
            else if(!inPip&&pipRxOn){ unregisterReceiver(pipRx); pipRxOn=false; }
        }catch(Throwable ignored){}
        if(!initialized||headerBar==null||belowCol==null||videoFrame==null) return;
        headerBar.setVisibility(inPip?View.GONE:View.VISIBLE);
        belowCol.setVisibility(inPip?View.GONE:View.VISIBLE);
        if(inPip){
            clockView.setVisibility(View.GONE); fsTimeView.setVisibility(View.GONE);
            spinner.setVisibility(View.GONE);
            if(nextCard!=null) nextCard.setVisibility(View.GONE);
            if(skipBtn!=null) skipBtn.setVisibility(View.GONE);
            if(badgeRow!=null) badgeRow.setVisibility(View.GONE);
            if(rocketBtn!=null) rocketBtn.setVisibility(View.GONE);
            if(speakerBtn!=null) speakerBtn.setVisibility(View.GONE);
            if(hud!=null) hud.setVisibility(View.GONE);
            videoFrame.setLayoutParams(new FrameLayout.LayoutParams(-1,-1));
        } else { applyOrientation(fullscreen); updateBadges(); catchUpLive(); }
    }
    void releaseFx(){ try{ if(eq!=null) eq.release(); }catch(Throwable ignored){} eq=null; }
    @Override protected void onPause(){
        super.onPause();
        if(player!=null&&!isDestroyed()){ try{
            saveResumeNow();
            wasPlaying=player.isPlaying()||player.getPlayWhenReady();
            if(!isInPictureInPictureMode()&&!bgSound) player.pause();
          }catch(Throwable ignored){}
        }
    }
    @Override protected void onResume(){
        super.onResume();
        BgSound.stop(this);
        leaveByApp=false;
        if(callMuted&&!inCall()){ callEnd(); if(player!=null) player.setVolume(muted?0f:1f); } // call over: sound back
        // Only resume if it was playing before: a manual pause, an error
        // screen or the sleep timer must stay paused.
        updateCastIcon(); updateFsTime();
        long away=stoppedAt>0?System.currentTimeMillis()-stoppedAt:-1; stoppedAt=0;
        if(pausedByLock){ pausedByLock=false; if(isLiveNow()) staleLive=true; return; }   // unlocked: the video stays paused (play gives a fresh live stream)
        if(away>=0&&refreshOnReturn(away)) return;
        if(player!=null&&wasPlaying&&ready&&errorBox!=null
                &&!(cast!=null&&cast.isConnected())
                &&errorBox.getVisibility()!=View.VISIBLE
                &&!isFinishing()&&!isDestroyed()){
            try{ player.play(); }catch(Throwable ignored){}
        }
    }
    boolean staleLive=false;
    /** Live that has fallen behind (HLS live window) jumps back to the newest point. */
    void catchUpLive(){
        try{
            if(player==null||!isLiveNow()||!player.isPlaying()||!player.isCurrentMediaItemLive()) return;
            long off=player.getCurrentLiveOffset();
            if(off!=C.TIME_UNSET&&off>40_000L){ player.seekToDefaultPosition(); showOverlay("Live: back to now"); }
        }catch(Throwable ignored){}
    }
    /** Back from the home screen or another app: live gets a fresh stream from the live edge,
        a video that was away a minute or more reloads at the same spot, an error screen retries. */
    boolean refreshOnReturn(long away){
        if(player==null||url==null||url.trim().isEmpty()||!initialized||isFinishing()) return false;
        if(cast!=null&&cast.isConnected()) return false;
        if(Build.VERSION.SDK_INT>=24&&isInPictureInPictureMode()) return false;
        if(errorBox!=null&&errorBox.getVisibility()==View.VISIBLE){ triedAlternate=false; start(url,title,streamId); return true; }
        if(player.isPlaying()) return false;          // background sound / call kept it going
        if(!wasPlaying){ if(isLiveNow()) staleLive=true; return false; }   // you paused it: stays paused
        if(isLiveNow()){ start(url,title,streamId); return true; }
        if(away>=60_000L){
            try{ long pos=player.getCurrentPosition(); ready=false; spinner.setVisibility(View.VISIBLE);
                player.stop(); player.seekTo(pos); player.prepare(); player.setPlayWhenReady(true); return true; }
            catch(Throwable t){ return false; }
        }
        return false;
    }
    @Override protected void onDestroy(){
        releaseFx(); BgSound.stop(this);
        try{ if(focusReq!=null) audio.abandonAudioFocusRequest(focusReq); }catch(Throwable ignored){}
        try{ if(screenOffOn) unregisterReceiver(screenOff); }catch(Throwable ignored){}
        try{ if(pipRxOn){ unregisterReceiver(pipRx); pipRxOn=false; } }catch(Throwable ignored){}
        callEnd();
        if(hideOverlay!=null) ui.removeCallbacks(hideOverlay);
        if(hideControls!=null) ui.removeCallbacks(hideControls);
        if(clockTick!=null) ui.removeCallbacks(clockTick);
        if(sleepCheck!=null) ui.removeCallbacks(sleepCheck);
        if(progressTick!=null) ui.removeCallbacks(progressTick);
        saveResumeNow();
        if(cast!=null) cast.release();
        if(loud!=null) try{ loud.release(); }catch(Throwable ignored){}
        ui.removeCallbacksAndMessages(null);
        try{ epgIo.shutdownNow(); }catch(Throwable ignored){}
        if(player!=null){ try{ if(view!=null) view.setPlayer(null); player.release(); }catch(Throwable ignored){} player=null; }
        super.onDestroy();
    }
}
