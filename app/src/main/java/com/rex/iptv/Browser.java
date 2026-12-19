package com.rex.iptv;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.URLUtil;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** ReX browser tab: our own code on Android's WebView. Chrome-style tabs, a speed dial,
 *  a compact bottom bar and menu sheet, ad block, and videos found on the page go to the
 *  ReX player or to Downloads (with the page's Referer and cookie). */
final class Browser {
    final MainActivity a;
    final Core.Store store;
    LinearLayout root; FrameLayout pageBox; EditText url; ProgressBar bar; TextView tabCount, dlBadge; View dlFab;
    final List<Tab> tabs=new ArrayList<>(); Tab cur;
    View fullView; WebChromeClient.CustomViewCallback fullCb;

    static class Found { String url, type, page, ua, cookie; long at; }
    class Tab {
        WebView web; String title="New tab", url=""; Bitmap shot; boolean home=true;
        final LinkedHashMap<String,Found> videos=new LinkedHashMap<>();
    }

    Browser(MainActivity a){ this.a=a; store=a.store; }

    // ---------- settings ----------
    boolean adblock(){ return !"Off".equals(store.pref("br_adblock","On")); }
    boolean noImages(){ return "On".equals(store.pref("br_noimg","Off")); }
    boolean desktop(){ return "On".equals(store.pref("br_desktop","Off")); }
    boolean dark(){ return !"Off".equals(store.pref("br_dark",MainActivity.LIGHT?"Off":"On")); }

    View view(){
        if(root!=null){ if(root.getParent() instanceof ViewGroup) ((ViewGroup)root.getParent()).removeView(root); return root; }
        root=a.vbox(); root.setBackgroundColor(MainActivity.BG);
        // one compact top row (the app's own bottom bar stays as it is): back, address, tabs, menu
        LinearLayout top=a.hbox(); top.setGravity(Gravity.CENTER_VERTICAL); top.setPadding(a.dp(2),a.dp(6),a.dp(2),a.dp(6));
        top.addView(a.iconBtn(R.drawable.ic_back,"Back",v->back()));
        url=new EditText(a); url.setHint("Search or type URL"); url.setSingleLine(); url.setTextSize(14); url.setTextColor(MainActivity.TXT); url.setHintTextColor(MainActivity.MUT);
        url.setImeOptions(EditorInfo.IME_ACTION_GO); url.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        url.setSelectAllOnFocus(true); url.setPadding(a.dp(14),0,a.dp(14),0); url.setBackground(a.round(MainActivity.SURF,a.dp(20),0,0));
        url.setOnEditorActionListener((v,id,e)->{ if(id==EditorInfo.IME_ACTION_GO||(e!=null&&e.getKeyCode()==KeyEvent.KEYCODE_ENTER)){ go(url.getText().toString()); hideKb(); return true; } return false; });
        top.addView(url,new LinearLayout.LayoutParams(0,a.dp(40),1));
        FrameLayout tb=new FrameLayout(a); tb.setBackground(a.ripple());
        tabCount=a.text("1",12,MainActivity.TXT,true); tabCount.setGravity(Gravity.CENTER); tabCount.setBackground(a.round(Color.TRANSPARENT,a.dp(5),MainActivity.TXT,2));
        tb.addView(tabCount,new FrameLayout.LayoutParams(a.dp(22),a.dp(22),Gravity.CENTER));
        tb.setOnClickListener(v->showTabs());
        top.addView(tb,new LinearLayout.LayoutParams(a.dp(44),a.dp(44)));
        top.addView(a.iconBtn(R.drawable.ic_more,"Menu",v->showMenu()));
        root.addView(top);
        bar=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal); bar.setMax(100);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(MainActivity.GOLD)); bar.setVisibility(View.GONE);
        root.addView(bar,new LinearLayout.LayoutParams(-1,a.dp(3)));
        pageBox=new FrameLayout(a);
        root.addView(pageBox,new LinearLayout.LayoutParams(-1,0,1));
        // video found: floating download button
        FrameLayout fab=new FrameLayout(a); fab.setBackground(a.round(MainActivity.GOLD,a.dp(28),0,0)); fab.setElevation(a.dp(8));
        ImageView fi=new ImageView(a); fi.setImageResource(R.drawable.ic_download); fi.setColorFilter(0xFF111111); fi.setPadding(a.dp(15),a.dp(15),a.dp(15),a.dp(15));
        fab.addView(fi,new FrameLayout.LayoutParams(-1,-1));
        dlBadge=a.text("",11,Color.WHITE,true); dlBadge.setGravity(Gravity.CENTER); dlBadge.setBackground(a.round(0xFFE53935,a.dp(10),0,0)); dlBadge.setPadding(a.dp(5),0,a.dp(5),0);
        FrameLayout.LayoutParams bl=new FrameLayout.LayoutParams(-2,a.dp(20),Gravity.TOP|Gravity.END); fab.addView(dlBadge,bl);
        fab.setOnClickListener(v->showVideos()); fab.setVisibility(View.GONE); dlFab=fab;
        FrameLayout.LayoutParams fl=new FrameLayout.LayoutParams(a.dp(56),a.dp(56),Gravity.BOTTOM|Gravity.END); fl.setMargins(0,0,a.dp(16),a.dp(16));
        pageBox.addView(fab,fl);
        loadAdList();
        newTab(null);
        return root;
    }
    View barBtn(int icon,String desc,View.OnClickListener l){
        ImageView b=new ImageView(a); b.setImageResource(icon); b.setColorFilter(MainActivity.TXT); b.setContentDescription(desc);
        b.setPadding(a.dp(14),a.dp(14),a.dp(14),a.dp(14)); b.setBackground(a.ripple()); b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(0,a.dp(52),1)); return b;
    }
    void hideKb(){ InputMethodManager im=(InputMethodManager)a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE); if(im!=null) im.hideSoftInputFromWindow(url.getWindowToken(),0); url.clearFocus(); }

    // ---------- tabs ----------
    @SuppressLint("SetJavaScriptEnabled")
    Tab newTab(String open){
        Tab t=new Tab();
        WebView w=new WebView(a); t.web=w;
        WebSettings s=w.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true); s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false); s.setLoadWithOverviewMode(true); s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true); s.setDisplayZoomControls(false); s.setSupportMultipleWindows(false); // pop-ups stay in this tab
        s.setJavaScriptCanOpenWindowsAutomatically(false); s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setBlockNetworkImage(noImages());
        applyUa(w); applyDark(w);
        CookieManager.getInstance().setAcceptCookie(true); CookieManager.getInstance().setAcceptThirdPartyCookies(w,true);
        w.setWebViewClient(new Client(t));
        w.setWebChromeClient(new Chrome(t));
        w.setDownloadListener((u,ua,cd,mime,len)->{
            String name=URLUtil.guessFileName(u,cd,mime);
            String kind=mime!=null&&mime.startsWith("video")?"movie":"file";
            Downloads.get(a).enqueue(name,kind,u,ua,"","Browser","br:"+u,"",len>0?len:0,t.url);
            a.toast("Downloading "+name);
        });
        tabs.add(t); select(t);
        if(open!=null) go(open); else showHome();
        return t;
    }
    void applyUa(WebView w){
        WebSettings s=w.getSettings();
        if(desktop()) s.setUserAgentString("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36");
        else s.setUserAgentString(null);
    }
    void applyDark(WebView w){
        try{ if(androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.ALGORITHMIC_DARKENING))
                androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(w.getSettings(),dark()); }catch(Throwable ignored){}
    }
    void select(Tab t){
        if(cur!=null&&cur!=t) shot(cur);
        cur=t;
        if(t.home) showHome(); else showPage();
        tabCount.setText(String.valueOf(tabs.size()));
        url.setText(t.home?"":t.url); updateFab();
    }
    void close(Tab t){
        int i=tabs.indexOf(t); tabs.remove(t);
        try{ t.web.stopLoading(); t.web.destroy(); }catch(Throwable ignored){}
        if(tabs.isEmpty()){ cur=null; newTab(null); return; }
        if(cur==t) select(tabs.get(Math.max(0,i-1))); else tabCount.setText(String.valueOf(tabs.size()));
    }
    void shot(Tab t){
        try{ if(t.home||t.web.getWidth()==0) return; Bitmap b=Bitmap.createBitmap(t.web.getWidth()/3,t.web.getHeight()/3,Bitmap.Config.RGB_565);
            android.graphics.Canvas c=new android.graphics.Canvas(b); c.scale(1/3f,1/3f); t.web.draw(c); t.shot=b; }catch(Throwable ignored){}
    }
    void showPage(){
        if(cur==null) return;
        clearPage();
        if(cur.web.getParent() instanceof ViewGroup) ((ViewGroup)cur.web.getParent()).removeView(cur.web);
        pageBox.addView(cur.web,0,new FrameLayout.LayoutParams(-1,-1));
    }
    void clearPage(){ for(int i=pageBox.getChildCount()-1;i>=0;i--){ View v=pageBox.getChildAt(i); if(v!=dlFab) pageBox.removeViewAt(i); } }

    /** Chrome-style tab grid: a picture of each page, its title, × to close, + for a new one. */
    void showTabs(){
        if(cur!=null) shot(cur);
        android.app.Dialog d=new android.app.Dialog(a,android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        LinearLayout col=a.vbox(); col.setBackgroundColor(MainActivity.BG);
        LinearLayout head=a.hbox(); head.setGravity(Gravity.CENTER_VERTICAL); head.setPadding(a.dp(8),a.dp(8),a.dp(8),a.dp(8));
        head.addView(a.iconBtn(R.drawable.ic_close,"Close",v->d.dismiss()));
        TextView ht=a.text(tabs.size()+" tabs",18,MainActivity.TXT,true); ht.setPadding(a.dp(8),0,0,0); head.addView(ht,new LinearLayout.LayoutParams(0,-2,1));
        head.addView(a.iconBtn(R.drawable.ic_delete,"Close all",v->{ d.dismiss(); for(Tab t:new ArrayList<>(tabs)) close(t); }));
        head.addView(a.iconBtn(R.drawable.ic_add,"New tab",v->{ d.dismiss(); newTab(null); }));
        col.addView(head);
        ScrollView sv=new ScrollView(a); GridLayout g=new GridLayout(a); g.setColumnCount(2); g.setPadding(a.dp(8),0,a.dp(8),a.dp(16)); sv.addView(g);
        int cw=(a.getResources().getDisplayMetrics().widthPixels-a.dp(16))/2;
        for(Tab t:tabs){
            LinearLayout card=a.vbox(); card.setBackground(a.round(MainActivity.SURF,a.dp(14),t==cur?MainActivity.GOLD:MainActivity.LINE,t==cur?2:1)); card.setClipToOutline(true);
            card.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
            LinearLayout tl=a.hbox(); tl.setGravity(Gravity.CENTER_VERTICAL); tl.setPadding(a.dp(10),0,0,0);
            TextView tt=a.text(t.home?"Home":t.title,13,MainActivity.TXT,true); tt.setSingleLine(); tt.setEllipsize(TextUtils.TruncateAt.END);
            tl.addView(tt,new LinearLayout.LayoutParams(0,-2,1));
            ImageView x=a.iconBtn(R.drawable.ic_close,"Close tab",v->{ d.dismiss(); close(t); showTabs(); }); x.setPadding(a.dp(12),a.dp(12),a.dp(12),a.dp(12));
            tl.addView(x,new LinearLayout.LayoutParams(a.dp(40),a.dp(40)));
            card.addView(tl);
            ImageView sh=new ImageView(a); sh.setScaleType(ImageView.ScaleType.CENTER_CROP); sh.setBackgroundColor(MainActivity.SURF2);
            if(t.shot!=null&&!t.home) sh.setImageBitmap(t.shot); else { sh.setImageResource(R.drawable.ic_home); sh.setScaleType(ImageView.ScaleType.CENTER); sh.setColorFilter(MainActivity.MUT); }
            card.addView(sh,new LinearLayout.LayoutParams(-1,(int)(cw*1.25f)));
            card.setOnClickListener(v->{ d.dismiss(); select(t); });
            GridLayout.LayoutParams lp=new GridLayout.LayoutParams(); lp.width=cw-a.dp(12); lp.setMargins(a.dp(6),a.dp(6),a.dp(6),a.dp(6));
            g.addView(card,lp);
        }
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        d.setContentView(col); d.show();
    }

    // ---------- home: speed dial ----------
    static final String[][] DEFAULT_DIAL={{"Google","https://www.google.com"},{"YouTube","https://m.youtube.com"},{"Facebook","https://m.facebook.com"},{"Instagram","https://www.instagram.com"},{"X","https://x.com"}};
    List<String[]> dial(){
        List<String[]> o=new ArrayList<>();
        try{ String v=store.getSecret("br_dial",null);
            if(v==null){ for(String[] d:DEFAULT_DIAL) o.add(d); return o; }
            JSONArray j=new JSONArray(v); for(int i=0;i<j.length();i++){ JSONArray x=j.getJSONArray(i); o.add(new String[]{x.optString(0),x.optString(1)}); } }catch(Throwable ignored){}
        return o;
    }
    void saveDial(List<String[]> l){ try{ JSONArray j=new JSONArray(); for(String[] d:l) j.put(new JSONArray().put(d[0]).put(d[1])); store.putSecret("br_dial",j.toString()); }catch(Throwable ignored){} }
    void showHome(){
        if(cur==null) return;
        cur.home=true; cur.title="Home"; url.setText(""); bar.setVisibility(View.GONE); updateFab();
        clearPage();
        ScrollView sv=new ScrollView(a); LinearLayout col=a.vbox(); col.setPadding(a.dp(12),a.dp(28),a.dp(12),a.dp(20)); sv.addView(col);
        GridLayout g=new GridLayout(a); g.setColumnCount(5); col.addView(g,new LinearLayout.LayoutParams(-1,-2));
        int cw=(a.getResources().getDisplayMetrics().widthPixels-a.dp(24))/5;
        List<String[]> l=dial();
        for(String[] d:l) g.addView(dialItem(d[0],d[1],cw,v->go(d[1]),v->{ a.dialog().setTitle(d[0]).setItems(new String[]{"Open in new tab","Remove"},(x,w)->{
                if(w==0) newTab(d[1]); else { List<String[]> n=dial(); n.removeIf(y->y[1].equals(d[1])); saveDial(n); showHome(); } }).show(); return true; }));
        g.addView(dialItem("","",cw,v->addDial(),null));
        pageBox.addView(sv,0,new FrameLayout.LayoutParams(-1,-1));
    }
    View dialItem(String name,String link,int w,View.OnClickListener click,View.OnLongClickListener hold){
        LinearLayout c=a.vbox(); c.setGravity(Gravity.CENTER_HORIZONTAL); c.setPadding(0,a.dp(8),0,a.dp(12));
        FrameLayout ic=new FrameLayout(a); ic.setBackground(a.round(MainActivity.SURF,a.dp(26),0,0));
        if(link.isEmpty()){ ImageView p=new ImageView(a); p.setImageResource(R.drawable.ic_add); p.setColorFilter(MainActivity.TXT); p.setPadding(a.dp(14),a.dp(14),a.dp(14),a.dp(14)); ic.addView(p); }
        else {
            TextView l=a.text(name.isEmpty()?"?":name.substring(0,1).toUpperCase(Locale.US),20,MainActivity.GOLD,true); l.setGravity(Gravity.CENTER); ic.addView(l,new FrameLayout.LayoutParams(-1,-1));
            ImageView fav=new ImageView(a); fav.setPadding(a.dp(12),a.dp(12),a.dp(12),a.dp(12));
            ic.addView(fav,new FrameLayout.LayoutParams(-1,-1));
            String host=Uri.parse(link).getHost();
            if(host!=null) a.loadImage("https://www.google.com/s2/favicons?sz=64&domain="+host,fav,48,0);
            fav.setBackground(null);
        }
        c.addView(ic,new LinearLayout.LayoutParams(a.dp(52),a.dp(52)));
        if(!name.isEmpty()){ TextView t=a.text(name,12,MainActivity.TXT,false); t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); t.setGravity(Gravity.CENTER); t.setPadding(a.dp(2),a.dp(6),a.dp(2),0);
            c.addView(t,new LinearLayout.LayoutParams(-1,-2)); }
        c.setOnClickListener(click); if(hold!=null) c.setOnLongClickListener(hold); c.setBackground(a.ripple());
        GridLayout.LayoutParams lp=new GridLayout.LayoutParams(); lp.width=w; c.setLayoutParams(lp);
        return c;
    }
    void addDial(){
        LinearLayout f=a.vbox(); f.setPadding(a.dp(20),a.dp(8),a.dp(20),0);
        EditText n=new EditText(a); n.setHint("Name"); n.setTextColor(MainActivity.TXT); n.setHintTextColor(MainActivity.MUT); f.addView(n);
        EditText u=new EditText(a); u.setHint("https://…"); u.setTextColor(MainActivity.TXT); u.setHintTextColor(MainActivity.MUT); f.addView(u);
        if(cur!=null&&!cur.home){ n.setText(cur.title); u.setText(cur.url); }
        a.dialog().setTitle("Add a shortcut").setView(f).setPositiveButton("Add",(d,w)->{
            String link=fix(u.getText().toString()); if(link==null){ a.toast("Enter a link"); return; }
            String nm=n.getText().toString().trim(); if(nm.isEmpty()) nm=Uri.parse(link).getHost();
            List<String[]> l=dial(); l.add(new String[]{nm,link}); saveDial(l); if(cur!=null&&cur.home) showHome(); else a.toast("Added to Home"); })
            .setNegativeButton("Cancel",null).show();
    }

    // ---------- open ----------
    static String fix(String in){
        String s=in==null?"":in.trim(); if(s.isEmpty()) return null;
        if(s.matches("(?i)^(https?|file|about|data):.*")) return s;
        if(!s.contains(" ")&&s.matches("(?i)^[a-z0-9.-]+\\.[a-z]{2,}(:\\d+)?(/.*)?$")) return "https://"+s;
        return null;
    }
    void go(String in){
        if(cur==null) return;
        String u=fix(in);
        if(u==null){ if(in==null||in.trim().isEmpty()) return; try{ u="https://www.google.com/search?q="+java.net.URLEncoder.encode(in.trim(),"UTF-8"); }catch(Exception e){ return; } }
        cur.home=false; showPage(); cur.videos.clear(); updateFab();
        cur.web.loadUrl(u); url.setText(u);
    }
    boolean back(){
        if(fullView!=null){ exitFull(); return true; }
        if(cur==null) return false;
        if(!cur.home&&cur.web.canGoBack()){ cur.web.goBack(); return true; }
        if(!cur.home){ showHome(); return true; }
        return false;
    }

    // ---------- page clients ----------
    class Client extends WebViewClient {
        final Tab t; Client(Tab t){ this.t=t; }
        @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){
            String u=r.getUrl().toString();
            if(u.startsWith("http")||u.startsWith("about")||u.startsWith("data")) return false;
            if(u.startsWith("intent:")||u.startsWith("market:")) return true; // no jumping out to other apps by itself
            try{ a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(u))); }catch(Throwable ignored){}
            return true;
        }
        @Override public void onPageStarted(WebView v,String u,Bitmap f){
            t.url=u; t.videos.clear();
            if(t==cur){ url.setText(u); bar.setVisibility(View.VISIBLE); updateFab(); }
        }
        @Override public void onPageFinished(WebView v,String u){
            t.url=u; t.title=v.getTitle()==null?u:v.getTitle();
            if(t==cur){ bar.setVisibility(View.GONE); if(!url.hasFocus()) url.setText(u); }
            addHistory(t.title,u);
            // page videos that never go through the network list (blob players): ask the page for <video> sources
            v.evaluateJavascript("(function(){var o=[];document.querySelectorAll('video,video source').forEach(function(e){var s=e.currentSrc||e.src;if(s&&s.indexOf('blob:')!==0)o.push(s);});return o.join('\\n');})()",r->{
                if(r==null) return; String s=r.replace("\"","").replace("\\n","\n");
                for(String x:s.split("\n")) if(x.startsWith("http")) found(t,x,u,v.getSettings().getUserAgentString());
            });
        }
        @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
            String u=r.getUrl().toString(); String host=r.getUrl().getHost();
            if(adblock()&&host!=null&&blocked(host)&&!r.isForMainFrame()) return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));
            String low=u.toLowerCase(Locale.US).split("[?#]")[0];
            if(low.endsWith(".m3u8")||low.endsWith(".mpd")||low.endsWith(".mp4")||low.endsWith(".webm")||low.endsWith(".mkv")||low.endsWith(".m4v")||low.endsWith(".mov")){
                Map<String,String> h=r.getRequestHeaders();
                String ua=h==null?null:h.get("User-Agent");
                found(t,u,t.url,ua);
            }
            return null;
        }
    }
    class Chrome extends WebChromeClient {
        final Tab t; Chrome(Tab t){ this.t=t; }
        @Override public void onProgressChanged(WebView v,int p){ if(t==cur){ bar.setProgress(p); bar.setVisibility(p<100?View.VISIBLE:View.GONE); } }
        @Override public void onReceivedTitle(WebView v,String title){ t.title=title; }
        @Override public void onShowCustomView(View view,CustomViewCallback cb){ enterFull(view,cb); }
        @Override public void onHideCustomView(){ exitFull(); }
    }
    void enterFull(View view,WebChromeClient.CustomViewCallback cb){
        if(fullView!=null){ cb.onCustomViewHidden(); return; }
        fullView=view; fullCb=cb;
        FrameLayout ov=a.overlay; ov.removeAllViews(); ov.setBackgroundColor(Color.BLACK); ov.setPadding(0,0,0,0); ov.setAlpha(1f);
        ov.addView(view,new FrameLayout.LayoutParams(-1,-1)); ov.setVisibility(View.VISIBLE);
        a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        a.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }
    void exitFull(){
        if(fullView==null) return;
        a.overlay.removeAllViews(); a.overlay.setVisibility(View.GONE);
        a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        a.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        try{ fullCb.onCustomViewHidden(); }catch(Throwable ignored){}
        fullView=null; fullCb=null;
    }

    // ---------- videos on the page ----------
    void found(Tab t,String u,String page,String ua){
        if(u==null||u.contains(".ts?")||u.endsWith(".ts")) return;
        synchronized(t.videos){ if(t.videos.containsKey(u)) return;
            Found f=new Found(); f.url=u; f.page=page; f.ua=ua; f.at=System.currentTimeMillis();
            try{ f.cookie=CookieManager.getInstance().getCookie(u); }catch(Throwable ignored){}
            String low=u.toLowerCase(Locale.US);
            f.type=low.contains(".m3u8")?"HLS":low.contains(".mpd")?"DASH":low.contains(".webm")?"WEBM":"MP4";
            t.videos.put(u,f); }
        a.ui.post(()->{ if(t==cur) updateFab(); });
    }
    void updateFab(){
        if(dlFab==null) return;
        int n=cur==null?0:cur.videos.size();
        dlFab.setVisibility(n>0&&!cur.home?View.VISIBLE:View.GONE);
        dlBadge.setText(String.valueOf(n)); dlBadge.setVisibility(n>1?View.VISIBLE:View.GONE);
    }
    /** The videos this page played or offered: play in ReX player, or download (HLS: pick the quality). */
    void showVideos(){
        if(cur==null) return;
        List<Found> l; synchronized(cur.videos){ l=new ArrayList<>(cur.videos.values()); }
        Collections.reverse(l);
        android.app.Dialog d=a.sheet(); LinearLayout col=(LinearLayout)d.findViewById(android.R.id.content).getTag();
        col.addView(a.text("Videos on this page · "+l.size(),17,MainActivity.TXT,true));
        ScrollView sv=new ScrollView(a); LinearLayout list=a.vbox(); list.setPadding(0,a.dp(8),0,0); sv.addView(list);
        for(Found f:l){
            LinearLayout r=a.hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(a.dp(12),a.dp(10),a.dp(6),a.dp(10)); r.setBackground(a.round(MainActivity.SURF2,a.dp(14),0,0));
            TextView ty=a.text(f.type,10,0xFF111111,true); ty.setPadding(a.dp(6),a.dp(2),a.dp(6),a.dp(2)); ty.setBackground(a.round(MainActivity.GOLD,a.dp(6),0,0)); r.addView(ty);
            TextView u=a.text(Uri.parse(f.url).getLastPathSegment()==null?f.url:Uri.parse(f.url).getHost()+" · "+Uri.parse(f.url).getLastPathSegment(),13,MainActivity.TXT,false);
            u.setMaxLines(2); u.setEllipsize(TextUtils.TruncateAt.MIDDLE); u.setPadding(a.dp(10),0,a.dp(6),0); r.addView(u,new LinearLayout.LayoutParams(0,-2,1));
            r.addView(a.iconBtn(R.drawable.ic_play,"Play",v->{ d.dismiss(); play(f.url,f); }));
            r.addView(a.iconBtn(R.drawable.ic_download,"Download",v->{ d.dismiss(); download(f); }));
            LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,-2); rl.bottomMargin=a.dp(8); list.addView(r,rl);
        }
        int maxH=(int)(a.getResources().getDisplayMetrics().heightPixels*0.55f);
        col.addView(sv,new LinearLayout.LayoutParams(-1,Math.min(maxH,a.dp(76)*Math.max(1,l.size()))));
        d.show();
    }
    void play(String u,Found f){
        Intent in=new Intent(a,PlayerActivity.class);
        in.putExtra("url",u); in.putExtra("title",cur==null?"Video":cur.title); in.putExtra("kind","movie"); in.putExtra("key","br:"+u);
        in.putExtra("streamId",""); in.putExtra("logo",""); in.putExtra("noMini",true);
        if(f.ua!=null) in.putExtra("userAgent",f.ua);
        if(f.page!=null) in.putExtra("referer",f.page);
        if(f.cookie!=null) in.putExtra("cookie",f.cookie);
        if("HLS".equals(f.type)) in.putExtra("mime","hls");
        try{ a.startActivity(in); }catch(Throwable t){ a.toast("Video could not start"); }
    }
    void download(Found f){
        String title=(cur==null||cur.title==null?"Video":cur.title).replaceAll("[\\\\/:*?\"<>|]"," ").trim();
        if(!"HLS".equals(f.type)){ Downloads.get(a).enqueue(title,"movie",f.url,f.ua,"","Browser","br:"+f.url,"",0,f.page); a.toast("Downloading. Watch it in Downloads while it saves."); return; }
        a.toast("Reading the qualities…");
        new Thread(()->{
            List<String[]> v=Downloads.hlsVariants(f.url,f.page,f.ua);
            a.ui.post(()->{
                if(v.isEmpty()){ Downloads.get(a).enqueue(title,"movie",f.url,f.ua,"","Browser","br:"+f.url,"",0,f.page); a.toast("Downloading in the quality the page plays"); return; }
                String[] labels=new String[v.size()]; for(int i=0;i<labels.length;i++) labels[i]=v.get(i)[1];
                a.dialog().setTitle("Download quality").setItems(labels,(d,w)->{ String[] q=v.get(w);
                    Downloads.get(a).enqueue(title+" "+q[1].split(" ")[0],"movie",q[0],f.ua,"","Browser","br:"+q[0],"",0,f.page);
                    a.toast("Downloading "+q[1].split(" ")[0]+". Watch it in Downloads while it saves."); }).show();
            });
        },"variants").start();
    }

    // ---------- ad block (StevenBlack hosts, MIT; downloaded once, kept on the phone) ----------
    static final Set<String> ads=Collections.newSetFromMap(new ConcurrentHashMap<>());
    static volatile boolean adsLoaded=false;
    static final String[] BUILT_IN={"doubleclick.net","googlesyndication.com","googleadservices.com","adservice.google.com","pagead2.googlesyndication.com",
        "adnxs.com","popads.net","popcash.net","propellerads.com","exoclick.com","juicyads.com","trafficjunky.net","adsterra.com","onclickads.net",
        "taboola.com","outbrain.com","mgid.com","revcontent.com","criteo.com","pubmatic.com","rubiconproject.com","openx.net","smartadserver.com",
        "hilltopads.net","a-ads.com","adcash.com","clickadu.com","admaven.com","richpush.co","pushground.com","galaksion.com","bidvertiser.com"};
    File adFile(){ return new File(a.getFilesDir(),"adhosts.txt"); }
    void loadAdList(){
        if(adsLoaded) return; adsLoaded=true;
        Collections.addAll(ads,BUILT_IN);
        new Thread(()->{
            try{
                File f=adFile();
                if(!f.exists()||System.currentTimeMillis()-f.lastModified()>7L*86400_000L){
                    java.net.HttpURLConnection c=Core.openFollowingRedirects("https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",null,null);
                    try(java.io.InputStream in=Core.bodyStream(c); java.io.FileOutputStream o=new java.io.FileOutputStream(f)){ byte[] b=new byte[1<<16]; int n; while((n=in.read(b))>0) o.write(b,0,n); }
                }
                try(java.io.BufferedReader r=new java.io.BufferedReader(new java.io.FileReader(f),1<<16)){
                    String ln; while((ln=r.readLine())!=null){ if(!ln.startsWith("0.0.0.0 ")) continue; String h=ln.substring(8).trim(); int sp=h.indexOf(' '); if(sp>0) h=h.substring(0,sp); if(!h.isEmpty()&&!h.equals("0.0.0.0")) ads.add(h); }
                }
            }catch(Throwable ignored){}
        },"adlist").start();
    }
    static boolean blocked(String host){
        String h=host.toLowerCase(Locale.US);
        while(true){ if(ads.contains(h)) return true; int i=h.indexOf('.'); if(i<0||h.indexOf('.',i+1)<0) return false; h=h.substring(i+1); }
    }

    // ---------- bookmarks / history ----------
    List<String[]> list(String key){
        List<String[]> o=new ArrayList<>();
        try{ JSONArray j=new JSONArray(store.getSecret(key,"[]")); for(int i=0;i<j.length();i++){ JSONArray x=j.getJSONArray(i); o.add(new String[]{x.optString(0),x.optString(1)}); } }catch(Throwable ignored){}
        return o;
    }
    void saveList(String key,List<String[]> l){ try{ JSONArray j=new JSONArray(); for(String[] d:l) j.put(new JSONArray().put(d[0]).put(d[1])); store.putSecret(key,j.toString()); }catch(Throwable ignored){} }
    void addBookmark(){
        if(cur==null||cur.home){ a.toast("Open a page first"); return; }
        List<String[]> l=list("br_bm"); for(String[] b:l) if(b[1].equals(cur.url)){ a.toast("Already in bookmarks"); return; }
        l.add(0,new String[]{cur.title,cur.url}); saveList("br_bm",l); a.toast("Bookmarked");
    }
    void addHistory(String title,String u){
        if(u==null||!u.startsWith("http")) return;
        List<String[]> l=list("br_hist"); l.removeIf(x->x[1].equals(u)); l.add(0,new String[]{title,u});
        while(l.size()>300) l.remove(l.size()-1); saveList("br_hist",l);
    }
    void showList(String title,String key){
        List<String[]> l=list(key);
        if(l.isEmpty()){ a.toast(title.equals("History")?"No history yet":"No bookmarks yet. Tap the star on a page."); return; }
        String[] names=new String[l.size()]; for(int i=0;i<names.length;i++) names[i]=(l.get(i)[0].isEmpty()?l.get(i)[1]:l.get(i)[0]);
        android.app.AlertDialog.Builder b=a.dialog().setTitle(title).setItems(names,(d,w)->go(l.get(w)[1]));
        b.setNeutralButton("Clear",(d,w)->{ saveList(key,new ArrayList<>()); a.toast(title+" cleared"); });
        b.setNegativeButton("Close",null).show();
    }

    // ---------- menu sheet (compact grid, like Soul) ----------
    void showMenu(){
        android.app.Dialog d=a.sheet(); LinearLayout col=(LinearLayout)d.findViewById(android.R.id.content).getTag();
        GridLayout g=new GridLayout(a); g.setColumnCount(4); col.addView(g,new LinearLayout.LayoutParams(-1,-2));
        int cw=(a.getResources().getDisplayMetrics().widthPixels-a.dp(32))/4;
        Object[][] items={
            {R.drawable.ic_home,"Home",(Runnable)this::showHome},
            {R.drawable.ic_l_forward,"Forward",(Runnable)()->{ if(cur!=null&&cur.web.canGoForward()){ cur.home=false; showPage(); cur.web.goForward(); } }},
            {R.drawable.ic_refresh,"Reload",(Runnable)()->{ if(cur!=null&&!cur.home) cur.web.reload(); }},
            {R.drawable.ic_star_border,"Bookmark page",(Runnable)this::addBookmark},
            {R.drawable.ic_add,"New tab",(Runnable)()->newTab(null)},
            {R.drawable.ic_history,"History",(Runnable)()->showList("History","br_hist")},
            {R.drawable.ic_bookmark,"Bookmarks",(Runnable)()->showList("Bookmarks","br_bm")},
            {R.drawable.ic_download,"Downloads",(Runnable)()->a.go("downloads")},
            {R.drawable.ic_l_shield,"Ad blocker · "+(adblock()?"On":"Off"),(Runnable)()->{ store.setPref("br_adblock",adblock()?"Off":"On"); a.toast("Ad blocker "+(adblock()?"on":"off")); if(cur!=null&&!cur.home) cur.web.reload(); }},
            {R.drawable.ic_l_desktop,"Desktop · "+(desktop()?"On":"Off"),(Runnable)()->{ store.setPref("br_desktop",desktop()?"Off":"On"); for(Tab t:tabs) applyUa(t.web); if(cur!=null&&!cur.home) cur.web.reload(); }},
            {R.drawable.ic_theme,"Dark pages · "+(dark()?"On":"Off"),(Runnable)()->{ store.setPref("br_dark",dark()?"Off":"On"); for(Tab t:tabs) applyDark(t.web); }},
            {R.drawable.ic_close,"Images · "+(noImages()?"Off":"On"),(Runnable)()->{ store.setPref("br_noimg",noImages()?"Off":"On"); for(Tab t:tabs) t.web.getSettings().setBlockNetworkImage(noImages()); if(cur!=null&&!cur.home) cur.web.reload(); }},
            {R.drawable.ic_l_search,"Find in page",(Runnable)this::findInPage},
            {R.drawable.ic_l_share,"Share link",(Runnable)()->{ if(cur==null||cur.home) return; a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,cur.url),"Share")); }},
            {R.drawable.ic_star,"Add to Home",(Runnable)this::addDial},
            {R.drawable.ic_delete,"Clear data",(Runnable)()->a.dialog().setTitle("Clear browsing data?").setMessage("History, cookies and site data are removed.")
                .setPositiveButton("Clear",(x,w)->{ saveList("br_hist",new ArrayList<>()); CookieManager.getInstance().removeAllCookies(null); android.webkit.WebStorage.getInstance().deleteAllData();
                    for(Tab t:tabs){ t.web.clearCache(true); t.web.clearHistory(); } a.toast("Cleared"); }).setNegativeButton("Cancel",null).show()},
        };
        for(Object[] it:items){
            LinearLayout c=a.vbox(); c.setGravity(Gravity.CENTER_HORIZONTAL); c.setPadding(a.dp(2),a.dp(12),a.dp(2),a.dp(12)); c.setBackground(a.ripple());
            ImageView iv=new ImageView(a); iv.setImageResource((Integer)it[0]); iv.setColorFilter(MainActivity.TXT); c.addView(iv,new LinearLayout.LayoutParams(a.dp(24),a.dp(24)));
            TextView t=a.text((String)it[1],12,MainActivity.TXT,false); t.setGravity(Gravity.CENTER); t.setPadding(0,a.dp(6),0,0); t.setMaxLines(2); c.addView(t,new LinearLayout.LayoutParams(-1,-2));
            final Runnable r=(Runnable)it[2]; c.setOnClickListener(v->{ d.dismiss(); r.run(); });
            GridLayout.LayoutParams lp=new GridLayout.LayoutParams(); lp.width=cw; g.addView(c,lp);
        }
        d.show();
    }
    void findInPage(){
        if(cur==null||cur.home) return;
        EditText e=new EditText(a); e.setHint("Find in page"); e.setTextColor(MainActivity.TXT); e.setHintTextColor(MainActivity.MUT); e.setSingleLine();
        a.dialog().setTitle("Find in page").setView(a.wrap(e)).setPositiveButton("Find",(d,w)->cur.web.findAllAsync(e.getText().toString()))
            .setNeutralButton("Next",(d,w)->{ cur.web.findAllAsync(e.getText().toString()); cur.web.findNext(true); })
            .setNegativeButton("Close",(d,w)->cur.web.clearMatches()).show();
    }
    void pause(){ for(Tab t:tabs) try{ t.web.onPause(); }catch(Throwable ignored){} }
    void resume(){ for(Tab t:tabs) try{ t.web.onResume(); }catch(Throwable ignored){} }
}
