package com.rex.iptv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** "Share → ReX IPTV" from another app: a sheet slides up over that app (ReX itself does not open),
 *  reads the link, shows each quality with its size and sound-only MP3, and starts the download. */
public class ShareActivity extends Activity {
    static final int GOLD=0xFFF5B800, SURF=0xFF1A1C21, SURF2=0xFF23262D, TXT=0xFFFFFFFF, MUT=0xFF9AA0AA;
    Typeface reg=Typeface.DEFAULT, bold=Typeface.DEFAULT_BOLD;
    final Handler ui=new Handler(Looper.getMainLooper());
    LinearLayout card; FrameLayout root;

    int dp(int v){ return Math.round(v*getResources().getDisplayMetrics().density); }
    GradientDrawable round(int c,int r,int sc,int sw){ GradientDrawable g=new GradientDrawable(); g.setColor(c); g.setCornerRadius(dp(r)); if(sw>0) g.setStroke(dp(sw),sc); return g; }
    TextView text(String s,int sp,int c,boolean b){ TextView t=new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(c); t.setTypeface(b?bold:reg); return t; }

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        try{ reg=Typeface.createFromAsset(getAssets(),"fonts/regular.ttf"); bold=Typeface.createFromAsset(getAssets(),"fonts/bold.ttf"); }catch(Throwable ignored){}
        String t=getIntent().getStringExtra(Intent.EXTRA_TEXT);
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("https?://\\S+").matcher(t==null?"":t);
        if(!m.find()){ Toast.makeText(this,"No link in what was shared",Toast.LENGTH_SHORT).show(); finish(); return; }
        final String url=m.group();
        root=new FrameLayout(this); root.setBackgroundColor(0x99000000);
        root.setOnClickListener(v->close());
        card=new LinearLayout(this); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(dp(16),dp(10),dp(16),dp(24)); card.setClickable(true);
        GradientDrawable bg=new GradientDrawable(); bg.setColor(SURF); float r=dp(22); bg.setCornerRadii(new float[]{r,r,r,r,0,0,0,0}); card.setBackground(bg);
        View handle=new View(this); handle.setBackground(round(0xFF3A3D45,3,0,0));
        LinearLayout.LayoutParams hl=new LinearLayout.LayoutParams(dp(40),dp(5)); hl.gravity=Gravity.CENTER_HORIZONTAL; hl.bottomMargin=dp(14); card.addView(handle,hl);
        root.addView(card,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        root.setOnApplyWindowInsetsListener((v,ins)->{ int nb=ins.getSystemWindowInsetBottom(); card.setPadding(dp(16),dp(10),dp(16),dp(24)+nb); return ins; });
        setContentView(root);
        root.setAlpha(0f); root.animate().alpha(1f).setDuration(150).start();
        card.setTranslationY(dp(400)); card.animate().translationY(0).setDuration(240).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        build(url);
    }
    void close(){ card.animate().translationY(card.getHeight()).setDuration(180).start(); root.animate().alpha(0f).setDuration(180).withEndAction(()->{ finish(); overridePendingTransition(0,0); }).start(); }
    @Override public void onBackPressed(){ close(); }

    void build(String url){
        LinearLayout top=new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout th=new FrameLayout(this); th.setBackground(round(SURF2,10,0,0)); th.setClipToOutline(true); th.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        ImageView img=new ImageView(this); img.setScaleType(ImageView.ScaleType.CENTER_CROP); th.addView(img,new FrameLayout.LayoutParams(-1,-1));
        top.addView(th,new LinearLayout.LayoutParams(dp(112),dp(64)));
        LinearLayout tx=new LinearLayout(this); tx.setOrientation(LinearLayout.VERTICAL); tx.setPadding(dp(14),0,0,0);
        TextView title=text("Reading the link…",16,TXT,true); title.setMaxLines(3); title.setEllipsize(TextUtils.TruncateAt.END); tx.addView(title);
        String h=android.net.Uri.parse(url).getHost();
        TextView host=text(h==null?url:h,12,MUT,false); host.setPadding(0,dp(3),0,0); tx.addView(host);
        top.addView(tx,new LinearLayout.LayoutParams(0,-2,1)); card.addView(top);
        ProgressBar pb=new ProgressBar(this); pb.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(GOLD));
        LinearLayout.LayoutParams pl=new LinearLayout.LayoutParams(dp(32),dp(32)); pl.gravity=Gravity.CENTER_HORIZONTAL; pl.topMargin=dp(18); pl.bottomMargin=dp(8); card.addView(pb,pl);
        LinearLayout body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); card.addView(body);
        new Thread(()->{
            Ytdl.Info in=Ytdl.info(getApplicationContext(),url);
            Bitmap pic=null; try{ if(in.pic.startsWith("http")){ okhttp3.Response r=Net.client().newCall(new okhttp3.Request.Builder().url(in.pic).build()).execute(); byte[] bt=r.body().bytes(); r.close(); pic=BitmapFactory.decodeByteArray(bt,0,bt.length); } }catch(Throwable ignored){}
            final Bitmap fp=pic;
            ui.post(()->{
                if(isFinishing()) return;
                pb.setVisibility(View.GONE); if(fp!=null) img.setImageBitmap(fp);
                if(in.error!=null&&in.qs.isEmpty()){
                    title.setText("Could not read this link");
                    TextView e=text(in.error,12,0xFFF87171,false); e.setPadding(dp(4),dp(12),dp(4),dp(10)); body.addView(e); return; }
                String name=in.title.isEmpty()?"Video":in.title; title.setText(name);
                if(in.dur>0){ int sec=(int)in.dur; host.setText(host.getText()+"  ·  "+(sec>=3600?String.format(Locale.US,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60):String.format(Locale.US,"%d:%02d",sec/60,sec%60))); }
                TextView vh=text("VIDEO",11,MUT,true); vh.setPadding(dp(2),dp(14),0,dp(6)); body.addView(vh);
                final int[] pick={in.qs.isEmpty()?-1:0}; final boolean[] audio={in.qs.isEmpty()};
                GridLayout g=new GridLayout(this); g.setColumnCount(3); body.addView(g);
                int cw=(getResources().getDisplayMetrics().widthPixels-dp(32))/3;
                List<View> cards=new ArrayList<>(); Runnable[] paint=new Runnable[1];
                for(int i=0;i<in.qs.size();i++){
                    int q=in.qs.get(i)[0]; long sz=in.sizes.get(i)+(in.audioSize>0?in.audioSize:0);
                    LinearLayout c=new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL); c.setGravity(Gravity.CENTER); c.setPadding(dp(4),dp(10),dp(4),dp(10));
                    c.addView(text(q>=2000?"4K":q>=1400?"2K":q+"p",16,TXT,true));
                    c.addView(text(sz>0?"≈ "+Core.formatFileSize(sz):"Size ?",11,MUT,false));
                    final int idx=i; c.setOnClickListener(v->{ pick[0]=idx; audio[0]=false; paint[0].run(); });
                    GridLayout.LayoutParams lp=new GridLayout.LayoutParams(); lp.width=cw-dp(8); lp.setMargins(dp(4),dp(4),dp(4),dp(4)); g.addView(c,lp); cards.add(c);
                }
                TextView ah=text("SOUND",11,MUT,true); ah.setPadding(dp(2),dp(12),0,dp(6)); body.addView(ah);
                LinearLayout ac=new LinearLayout(this); ac.setGravity(Gravity.CENTER_VERTICAL); ac.setPadding(dp(14),dp(12),dp(14),dp(12));
                ImageView ai=new ImageView(this); ai.setImageResource(R.drawable.ic_audio); ai.setColorFilter(GOLD); ac.addView(ai,new LinearLayout.LayoutParams(dp(22),dp(22)));
                TextView at=text("Sound only · MP3"+(in.audioSize>0?"  ·  ≈ "+Core.formatFileSize(in.audioSize):""),14,TXT,true); at.setPadding(dp(12),0,0,0); ac.addView(at);
                ac.setOnClickListener(v->{ audio[0]=true; paint[0].run(); }); body.addView(ac,new LinearLayout.LayoutParams(-1,-2));
                paint[0]=()->{ for(int i=0;i<cards.size();i++){ boolean on=!audio[0]&&pick[0]==i; cards.get(i).setBackground(round(on?0x26F5B800:SURF2,12,on?GOLD:0,on?2:0)); }
                    ac.setBackground(round(audio[0]?0x26F5B800:SURF2,12,audio[0]?GOLD:0,audio[0]?2:0)); };
                paint[0].run();
                TextView go=text("Download",16,0xFF111111,true); go.setGravity(Gravity.CENTER); go.setBackground(round(GOLD,16,0,0));
                LinearLayout.LayoutParams gl=new LinearLayout.LayoutParams(-1,dp(50)); gl.topMargin=dp(16); body.addView(go,gl);
                go.setOnClickListener(v->{
                    Ytdl.Job j=new Ytdl.Job(); j.id="S"+System.currentTimeMillis(); j.url=url; j.title=name; j.name=name; j.pic=in.pic;
                    if(audio[0]) j.mode="audio"; else { j.mode="pick"; j.height=pick[0]>=0?in.qs.get(pick[0])[1]:0; }
                    try{ String ck=android.webkit.CookieManager.getInstance().getCookie(url); j.cookie=ck==null?"":ck; }catch(Throwable ignored){}
                    Ytdl.load(getApplicationContext()); synchronized(Ytdl.jobs){ Ytdl.jobs.add(0,j); } Ytdl.changed(getApplicationContext());
                    final android.content.Context app=getApplicationContext(); LinkJobService.ensure(app); // started while this sheet is on screen (Android allows it then)
                    new Thread(()->Ytdl.start(app,j),"share-download").start();
                    Toast.makeText(this,"Downloading "+(audio[0]?"MP3":in.qs.get(Math.max(0,pick[0]))[0]+"p")+": see the notification",Toast.LENGTH_SHORT).show();
                    close(); });
                card.setAlpha(0.6f); card.animate().alpha(1f).setDuration(150).start();
            });
        },"share-info").start();
    }
}
