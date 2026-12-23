package com.rex.iptv;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** The menu that slides up from the bottom: the thing it is about on top, then a line per action with its icon. */
public final class IconSheet {
    private static final int RED=0xFFF87171;
    private final Activity a; private final int gold, surf, tile, line, txt, mut;
    private String title="", sub="", pic="", referer="";
    private static final class Row { int icon; String label, sub; Runnable run; boolean danger; }
    private final List<Row> rows=new ArrayList<>();
    private Runnable closed;

    /** dark = always the dark look (website screens); otherwise the colours of the chosen theme. */
    public IconSheet(Activity a,boolean dark){
        this.a=a; boolean l=MainActivity.LIGHT&&!dark;
        gold=l?MainActivity.GOLD:0xFFF5B800; surf=l?MainActivity.SURF:0xFF1A1C21; tile=l?MainActivity.SURF2:0xFF23262D;
        line=l?MainActivity.LINE:0xFF3A3D45; txt=l?MainActivity.TXT:0xFFF4F4F5; mut=l?MainActivity.MUT:0xFFA1A5AE;
    }
    public IconSheet head(String title,String sub,String pic,String referer){
        this.title=nz(title); this.sub=nz(sub); this.pic=nz(pic); this.referer=nz(referer); return this; }
    public IconSheet add(int icon,String label,String sub,Runnable run){ Row r=new Row(); r.icon=icon; r.label=label; r.sub=nz(sub); r.run=run; rows.add(r); return this; }
    /** Something that removes: shown in red. */
    public IconSheet danger(int icon,String label,String sub,Runnable run){ add(icon,label,sub,run); rows.get(rows.size()-1).danger=true; return this; }
    public IconSheet onClose(Runnable r){ closed=r; return this; }

    private static String nz(String s){ return s==null?"":s; }
    private int dp(int v){ return Math.round(v*a.getResources().getDisplayMetrics().density); }
    private static Typeface REG, BOLD;
    private TextView text(String s,float sp,int color,boolean bold){
        if(REG==null){
            try{ REG=Typeface.createFromAsset(a.getAssets(),"fonts/regular.ttf"); BOLD=Typeface.createFromAsset(a.getAssets(),"fonts/bold.ttf"); }
            catch(Throwable t){ REG=Typeface.DEFAULT; BOLD=Typeface.DEFAULT_BOLD; } }
        TextView t=new TextView(a); t.setText(s); t.setTextSize(sp); t.setTextColor(color); t.setTypeface(bold?BOLD:REG); t.setIncludeFontPadding(false); return t;
    }
    private GradientDrawable round(int color,int r){ GradientDrawable g=new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(r)); return g; }

    public void show(){
        if(a.isFinishing()||a.isDestroyed()) return;
        final Dialog d=new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout col=new LinearLayout(a); col.setOrientation(LinearLayout.VERTICAL); col.setPadding(dp(8),dp(10),dp(8),dp(14));
        GradientDrawable bg=new GradientDrawable(); bg.setColor(surf); float r=dp(24); bg.setCornerRadii(new float[]{r,r,r,r,0,0,0,0}); col.setBackground(bg);
        View handle=new View(a); handle.setBackground(round(line,3));
        LinearLayout.LayoutParams hl=new LinearLayout.LayoutParams(dp(40),dp(5)); hl.gravity=Gravity.CENTER_HORIZONTAL; hl.bottomMargin=dp(12); col.addView(handle,hl);
        if(!title.isEmpty()){
            LinearLayout h=new LinearLayout(a); h.setGravity(Gravity.CENTER_VERTICAL); h.setPadding(dp(12),0,dp(12),dp(12));
            if(pic.startsWith("http")){
                boolean icon=pic.endsWith("/favicon.ico");
                FrameLayout th=new FrameLayout(a); th.setBackground(round(tile,10)); th.setClipToOutline(true);
                ImageView im=new ImageView(a); im.setScaleType(icon?ImageView.ScaleType.FIT_CENTER:ImageView.ScaleType.CENTER_CROP); if(icon) im.setPadding(dp(7),dp(7),dp(7),dp(7));
                th.addView(im,new FrameLayout.LayoutParams(-1,-1));
                if(icon) com.rex.iptv.web.SiteIcon.load(im,referer,title); else picture(a,pic,referer,im,0);
                LinearLayout.LayoutParams tl=new LinearLayout.LayoutParams(icon?dp(48):dp(96),icon?dp(48):dp(54)); tl.rightMargin=dp(12); h.addView(th,tl);
            }
            LinearLayout tx=new LinearLayout(a); tx.setOrientation(LinearLayout.VERTICAL);
            TextView t=text(title,15,txt,true); t.setMaxLines(2); t.setEllipsize(TextUtils.TruncateAt.END); t.setLineSpacing(dp(2),1f); tx.addView(t);
            if(!sub.isEmpty()){ TextView s=text(sub,12,mut,false); s.setSingleLine(); s.setEllipsize(TextUtils.TruncateAt.END); s.setPadding(0,dp(5),0,0); tx.addView(s); }
            h.addView(tx,new LinearLayout.LayoutParams(0,-2,1)); col.addView(h);
            View dv=new View(a); dv.setBackgroundColor((line&0x00FFFFFF)|0x80000000); LinearLayout.LayoutParams dl=new LinearLayout.LayoutParams(-1,Math.max(1,dp(1)/2)); dl.setMargins(dp(12),0,dp(12),dp(6)); col.addView(dv,dl);
        }
        LinearLayout list=new LinearLayout(a); list.setOrientation(LinearLayout.VERTICAL);
        for(final Row x:rows){
            LinearLayout l=new LinearLayout(a); l.setGravity(Gravity.CENTER_VERTICAL); l.setPadding(dp(12),dp(8),dp(12),dp(8)); l.setMinimumHeight(dp(54));
            l.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf((txt&0x00FFFFFF)|0x22000000),null,round(Color.WHITE,14)));
            int c=x.danger?RED:gold;
            ImageView iv=new ImageView(a); iv.setImageResource(x.icon); iv.setColorFilter(c); iv.setPadding(dp(9),dp(9),dp(9),dp(9)); iv.setBackground(round((c&0x00FFFFFF)|0x22000000,12));
            l.addView(iv,new LinearLayout.LayoutParams(dp(38),dp(38)));
            LinearLayout tx=new LinearLayout(a); tx.setOrientation(LinearLayout.VERTICAL); tx.setPadding(dp(14),0,0,0);
            tx.addView(text(x.label,15,x.danger?RED:txt,true));
            if(!x.sub.isEmpty()){ TextView s=text(x.sub,12,mut,false); s.setPadding(0,dp(4),0,0); tx.addView(s); }
            l.addView(tx,new LinearLayout.LayoutParams(0,-2,1));
            l.setOnClickListener(v->{ try{ if(x.run!=null) x.run.run(); } finally { try{ d.dismiss(); }catch(Throwable ignored){} } });
            list.addView(l);
        }
        ScrollView sv=new ScrollView(a){
            @Override protected void onMeasure(int w,int h){ super.onMeasure(w,View.MeasureSpec.makeMeasureSpec((int)(getResources().getDisplayMetrics().heightPixels*0.62f),View.MeasureSpec.AT_MOST)); }
        };
        sv.setVerticalScrollBarEnabled(false); sv.addView(list); col.addView(sv,new LinearLayout.LayoutParams(-1,-2));
        // Android 15 draws under the navigation bar: keep the last line above it
        col.setOnApplyWindowInsetsListener((v,ins)->{ v.setPadding(dp(8),dp(10),dp(8),dp(14)+ins.getSystemWindowInsetBottom()); return ins; });
        d.setContentView(col);
        if(closed!=null) d.setOnDismissListener(x->closed.run());
        Window w=d.getWindow();
        if(w!=null){
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT)); w.getDecorView().setPadding(0,0,0,0);
            w.setGravity(Gravity.BOTTOM); w.setLayout(Math.min(a.getResources().getDisplayMetrics().widthPixels,dp(560)),-2);
            w.setDimAmount(0.6f); w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND); w.setWindowAnimations(android.R.style.Animation_InputMethod);
        }
        try{ d.show(); }catch(Throwable t){ if(closed!=null) closed.run(); }
    }

    /** A website's picture (with the page as referer, as sites ask for it); fallback = an icon when it does not load. */
    static void picture(Context c,String url,String referer,ImageView im,int fallback){
        try{
            coil.request.ImageRequest.Builder b=new coil.request.ImageRequest.Builder(c).data(url).target(im);
            if(referer!=null&&!referer.isEmpty()) b.addHeader("Referer",referer);
            if(fallback!=0) b.error(fallback).placeholder(fallback);
            coil.Coil.imageLoader(c).enqueue(b.build());
        }catch(Throwable t){ if(fallback!=0) im.setImageResource(fallback); }
    }
    public static void copy(Context c,String s){
        android.content.ClipboardManager cm=(android.content.ClipboardManager)c.getSystemService(Context.CLIPBOARD_SERVICE);
        if(cm!=null) cm.setPrimaryClip(android.content.ClipData.newPlainText("link",s));
        Toast.makeText(c,"Link copied",Toast.LENGTH_SHORT).show();
    }
}
