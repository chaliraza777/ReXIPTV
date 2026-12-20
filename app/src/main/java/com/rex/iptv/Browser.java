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
import java.util.HashMap;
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
    LinearLayout root; FrameLayout pageBox; EditText url; ProgressBar bar; TextView tabCount, dlBadge, fabInfo; View dlFab;
    String groupFilter=null; boolean tabsOpen=false;
    androidx.swiperefreshlayout.widget.SwipeRefreshLayout swipe;
    HorizontalScrollView strip; LinearLayout stripRow; View topRow; boolean histOpen=false;
    final List<Tab> tabs=new ArrayList<>(); Tab cur;
    View fullView; WebChromeClient.CustomViewCallback fullCb;

    static class Found { String url, type, page, ua, cookie, label=""; long at; int h; }
    class Tab {
        WebView web; String title="New tab", url="", group=""; Bitmap shot; boolean home=true;
        String playSrc=""; int playH=0; String sizeLabel=""; String sizeFor=""; String pending;
        float tx,ty; boolean fromHome, startJs; String pic=""; long freshAt;
        Tab parent; // the tab this one was opened from: Back on its first page closes it and returns there (like Chrome/Brave)
        final LinkedHashMap<String,Found> videos=new LinkedHashMap<>();
        final Set<String> ads=Collections.synchronizedSet(new HashSet<>());
    }

    Browser(MainActivity a){ this.a=a; store=a.store; }

    // ---------- settings ----------
    boolean adblock(){ return !"Off".equals(store.pref("br_adblock","On")); }
    boolean noImages(){ return "On".equals(store.pref("br_noimg","Off")); }
    boolean desktop(){ return "On".equals(store.pref("br_desktop","Off")); }
    boolean dark(){ return "On".equals(store.pref("br_dark","Off")); }

    View view(){
        if(root!=null){ if(root.getParent() instanceof ViewGroup) ((ViewGroup)root.getParent()).removeView(root); return root; }
        root=a.vbox(); root.setBackgroundColor(MainActivity.BG);
        // one compact top row (the app's own bottom bar stays as it is): back, address, tabs, menu
        LinearLayout top=a.hbox(); top.setGravity(Gravity.CENTER_VERTICAL); top.setPadding(a.dp(2),a.dp(6),a.dp(2),a.dp(6)); topRow=top;
        top.addView(a.iconBtn(R.drawable.ic_back,"Back",v->back()));
        top.addView(a.iconBtn(R.drawable.ic_home,"Home",v->{ if(tabsOpen) closeTabs(); if(cur!=null&&!cur.home){ shot(cur); showHome(); } }));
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
        // pull down at the top of a page to reload it
        swipe=new androidx.swiperefreshlayout.widget.SwipeRefreshLayout(a);
        swipe.setColorSchemeColors(MainActivity.GOLD); swipe.setProgressBackgroundColorSchemeColor(MainActivity.SURF);
        swipe.addView(pageBox,new ViewGroup.LayoutParams(-1,-1));
        swipe.setOnChildScrollUpCallback((p,c)->cur==null||cur.home||tabsOpen||histOpen||fullView!=null||cur.web.getScrollY()>0);
        swipe.setOnRefreshListener(()->{ if(cur!=null&&!cur.home) cur.web.reload(); a.ui.postDelayed(()->swipe.setRefreshing(false),1200); });
        root.addView(swipe,new LinearLayout.LayoutParams(-1,0,1));
        strip=new HorizontalScrollView(a); strip.setHorizontalScrollBarEnabled(false); strip.setBackgroundColor(MainActivity.SURF); strip.setVisibility(View.GONE);
        stripRow=a.hbox(); stripRow.setGravity(Gravity.CENTER_VERTICAL); stripRow.setPadding(a.dp(4),a.dp(4),a.dp(4),a.dp(4)); strip.addView(stripRow);
        root.addView(strip,new LinearLayout.LayoutParams(-1,-2));
        // video found: round ▶ (plays the video that is playing, in the ReX player) above a download pill with resolution and size
        LinearLayout fab=a.vbox(); fab.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView pl=new ImageView(a); pl.setImageResource(R.drawable.ic_play); pl.setColorFilter(0xFF111111); pl.setPadding(a.dp(12),a.dp(12),a.dp(12),a.dp(12));
        pl.setBackground(a.round(Color.WHITE,a.dp(24),0,0)); pl.setElevation(a.dp(8)); pl.setContentDescription("Play in ReX player");
        pl.setOnClickListener(v->playNow());
        LinearLayout.LayoutParams pll=new LinearLayout.LayoutParams(a.dp(48),a.dp(48)); pll.bottomMargin=a.dp(10); fab.addView(pl,pll);
        LinearLayout dl=a.vbox(); dl.setGravity(Gravity.CENTER); dl.setBackground(a.round(MainActivity.GOLD,a.dp(28),0,0)); dl.setElevation(a.dp(8)); dl.setPadding(a.dp(10),a.dp(6),a.dp(10),a.dp(6));
        FrameLayout di=new FrameLayout(a);
        ImageView fi=new ImageView(a); fi.setImageResource(R.drawable.ic_download); fi.setColorFilter(0xFF111111);
        di.addView(fi,new FrameLayout.LayoutParams(a.dp(26),a.dp(26),Gravity.CENTER));
        dlBadge=a.text("",10,Color.WHITE,true); dlBadge.setGravity(Gravity.CENTER); dlBadge.setBackground(a.round(0xFFE53935,a.dp(9),0,0)); dlBadge.setPadding(a.dp(4),0,a.dp(4),0);
        di.addView(dlBadge,new FrameLayout.LayoutParams(-2,a.dp(18),Gravity.TOP|Gravity.END));
        dl.addView(di,new LinearLayout.LayoutParams(a.dp(40),a.dp(30)));
        fabInfo=a.text("",10,0xFF111111,true); fabInfo.setGravity(Gravity.CENTER); fabInfo.setSingleLine();
        dl.addView(fabInfo,new LinearLayout.LayoutParams(-2,-2));
        dl.setOnClickListener(v->showVideos()); dl.setMinimumWidth(a.dp(56));
        fab.addView(dl,new LinearLayout.LayoutParams(-2,-2));
        fab.setVisibility(View.GONE); dlFab=fab;
        FrameLayout.LayoutParams fl=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END); fl.setMargins(0,0,a.dp(14),a.dp(16));
        pageBox.addView(fab,fl);
        a.ui.postDelayed(poll,2500);
        loadAdList();
        if(!restoreTabs()) newTab(null);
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
        Tab prev=cur; Tab t=make(); if(open!=null) t.parent=prev;
        tabs.add(t); tabsOpen=false; select(t);
        if(open!=null) go(open); else showHome();
        saveTabs();
        return t;
    }
    /** A tab with its WebView, not shown yet. */
    @SuppressLint("SetJavaScriptEnabled")
    Tab make(){
        Tab t=new Tab();
        WebView w=new WebView(a); t.web=w;
        WebSettings s=w.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true); s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false); s.setLoadWithOverviewMode(true); s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true); s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(true); // links that open a new window become a tab in the same group (only when tapped)
        s.setJavaScriptCanOpenWindowsAutomatically(false); s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setBlockNetworkImage(noImages());
        applyUa(w); applyDark(w);
        CookieManager.getInstance().setAcceptCookie(true); CookieManager.getInstance().setAcceptThirdPartyCookies(w,true);
        w.setWebViewClient(new Client(t));
        w.setWebChromeClient(new Chrome(t));
        w.setOnTouchListener((v,e)->{ t.tx=e.getX(); t.ty=e.getY(); return false; });
        w.setOnLongClickListener(v->longPress(t));
        w.addJavascriptInterface(new MediaBridge(t),"RexMedia");
        try{ if(androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)){
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(w,mediaJs(),Collections.singleton("*")); t.startJs=true; } }catch(Throwable ignored){}
        w.setDownloadListener((u,ua,cd,mime,len)->{
            if(u.startsWith("blob:")){ blobDownload(t,u,cd,mime); return; }
            if(u.startsWith("data:")){ dataDownload(t,u,mime); return; }
            String name=fileName(u,cd,mime);
            String kind=mime!=null&&mime.startsWith("video")?"movie":"file";
            Downloads.get(a).enqueue(name,kind,u,ua,"","Browser","br:"+u,"",len>0?len:0,t.url);
            a.toast("Downloading "+name);
        });
        return t;
    }
    /** Tabs survive closing the app: address, title, group, and which one was open. */
    final java.util.concurrent.ExecutorService saver=java.util.concurrent.Executors.newSingleThreadExecutor();
    void saveTabs(){
        try{ JSONArray j=new JSONArray(); for(Tab t:tabs){ String u=t.pending!=null?t.pending:(t.home?"":t.url); j.put(new JSONObject().put("u",u).put("t",t.title).put("g",t.group)); }
            final String v=new JSONObject().put("tabs",j).put("cur",Math.max(0,tabs.indexOf(cur))).toString();
            saver.execute(()->{ try{ store.putSecret("br_tabs",v); }catch(Throwable ignored){} }); }catch(Throwable ignored){}
    }
    boolean restoreTabs(){
        try{ String v=store.getSecret("br_tabs",null); if(v==null) return false;
            JSONObject o=new JSONObject(v); JSONArray j=o.getJSONArray("tabs"); if(j.length()==0) return false;
            for(int i=0;i<j.length();i++){ JSONObject x=j.getJSONObject(i); Tab t=make(); String u=x.optString("u");
                t.title=x.optString("t","New tab"); t.group=x.optString("g");
                if(!u.isEmpty()){ t.pending=u; t.url=u; t.home=false; } tabs.add(t); }
            select(tabs.get(Math.min(o.optInt("cur",0),tabs.size()-1)));
            return true; }catch(Throwable t){ return false; }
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
        if(cur!=null&&cur!=t){ shot(cur); try{ cur.web.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){try{m.pause()}catch(e){}})",null); final WebView ow=cur.web; a.ui.postDelayed(()->{ if(cur==null||cur.web!=ow) try{ ow.onPause(); }catch(Throwable ignored){} },400); }catch(Throwable ignored){} }
        cur=t;
        if(t.pending!=null){ String p=t.pending; t.pending=null; t.home=false; t.web.loadUrl(p); }
        if(t.home) showHome(); else showPage();
        tabCount.setText(String.valueOf(tabs.size()));
        url.setText(t.home?"":t.url); updateFab(); updateStrip(); saveTabs();
    }
    void close(Tab t){
        int i=tabs.indexOf(t); tabs.remove(t); a.ui.post(this::saveTabs);
        try{ if(t.web.getParent() instanceof ViewGroup) ((ViewGroup)t.web.getParent()).removeView(t.web); t.web.stopLoading(); t.web.destroy(); }catch(Throwable ignored){}
        if(tabs.isEmpty()){ cur=null; newTab(null); return; }
        if(cur==t){ cur=null; select(tabs.get(Math.max(0,Math.min(tabs.size()-1,i-1)))); } else { tabCount.setText(String.valueOf(tabs.size())); updateStrip(); }
    }
    long lastBarClose=0;
    void closeFromBar(Tab t){ closeFromBar(t,null); }
    void closeFromBar(Tab t,View tile){
        long now=System.currentTimeMillis(); if(now-lastBarClose<600||!tabs.contains(t)) return; lastBarClose=now;
        Runnable go=()->closeWithUndo(t);
        if(tile!=null) tile.animate().scaleX(0f).scaleY(0f).alpha(0f).setDuration(160).withEndAction(go).start(); else go.run();
    }
    /** Close a tab and offer Undo for a few seconds (it comes back at the same place, same group and page). */
    void closeWithUndo(Tab t){
        final int idx=tabs.indexOf(t); final String u=t.home?null:(t.pending!=null?t.pending:t.url), title=t.title==null||t.title.isEmpty()?"tab":t.title, g=t.group;
        close(t);
        showUndo("Closed "+title,()->{
            Tab n=make(); n.group=g; n.title=title; n.home=u==null;
            tabs.add(Math.max(0,Math.min(tabs.size(),idx)),n); select(n);
            if(u!=null) go(u); else showHome(); saveTabs(); updateStrip();
        });
    }
    View undoBar;
    void showUndo(String text,Runnable undo){
        if(undoBar!=null) pageBox.removeView(undoBar);
        LinearLayout bar=a.hbox(); bar.setGravity(Gravity.CENTER_VERTICAL); bar.setPadding(a.dp(18),0,a.dp(8),0);
        bar.setBackground(a.round(0xFF2A2C33,a.dp(16),0,0)); bar.setElevation(a.dp(6));
        TextView tv=a.text(text,14,Color.WHITE,false); tv.setSingleLine(); tv.setEllipsize(TextUtils.TruncateAt.END); bar.addView(tv,new LinearLayout.LayoutParams(0,-2,1));
        TextView u=a.text("Undo",14,0xFFA8C7FA,true); u.setPadding(a.dp(16),a.dp(14),a.dp(16),a.dp(14)); bar.addView(u);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,a.dp(52),Gravity.BOTTOM); lp.setMargins(a.dp(12),0,a.dp(12),a.dp(12));
        pageBox.addView(bar,lp); undoBar=bar;
        bar.setAlpha(0f); bar.setTranslationY(a.dp(30)); bar.animate().alpha(1f).translationY(0).setDuration(180).start();
        Runnable hide=()->{ if(undoBar==bar){ bar.animate().alpha(0f).translationY(a.dp(30)).setDuration(180).withEndAction(()->{ pageBox.removeView(bar); if(undoBar==bar) undoBar=null; }).start(); } };
        u.setOnClickListener(v->{ hide.run(); undo.run(); });
        a.ui.postDelayed(hide,4000);
    }
    void shot(Tab t){
        try{ if(t.home||t.web.getWidth()==0) return; Bitmap b=Bitmap.createBitmap(t.web.getWidth()/3,t.web.getHeight()/3,Bitmap.Config.RGB_565);
            android.graphics.Canvas c=new android.graphics.Canvas(b); c.scale(1/3f,1/3f); t.web.draw(c); t.shot=b; }catch(Throwable ignored){}
    }
    void showPage(){
        if(cur==null) return;
        clearPage();
        if(cur.web.getParent()!=pageBox){ if(cur.web.getParent() instanceof ViewGroup) ((ViewGroup)cur.web.getParent()).removeView(cur.web); pageBox.addView(cur.web,0,new FrameLayout.LayoutParams(-1,-1)); }
        cur.web.setAlpha(0f); cur.web.setVisibility(View.VISIBLE); cur.web.onResume(); cur.web.animate().alpha(1f).setDuration(140).start();
    }
    void clearPage(){
        for(int i=pageBox.getChildCount()-1;i>=0;i--){ View v=pageBox.getChildAt(i); if(v==dlFab) continue;
            if(v instanceof WebView){ v.setVisibility(View.GONE); } else if(v!=undoBar) pageBox.removeViewAt(i); }
    }

    /** Chrome / Brave group bar along the bottom: ^ opens the group, a round icon per tab (ring = this tab, × closes it), + adds to the group. */
    void updateStrip(){
        if(strip==null) return;
        if(cur==null||tabsOpen||histOpen){ strip.setVisibility(View.GONE); return; }
        // Brave-style bar above the app's tabs: big round icons, × on the open one, ⊕ at the end
        strip.setVisibility(View.VISIBLE); stripRow.removeAllViews();
        int gc=cur.group.isEmpty()?MainActivity.GOLD:groupColor(cur.group);
        ImageView up=new ImageView(a); up.setImageResource(R.drawable.ic_chevron_down); up.setRotation(180); up.setColorFilter(MainActivity.TXT); up.setPadding(a.dp(10),a.dp(10),a.dp(10),a.dp(10));
        up.setBackground(a.ripple()); up.setOnClickListener(v->{ openGroup=cur.group.isEmpty()?null:cur.group; showTabs(); });
        stripRow.addView(up,new LinearLayout.LayoutParams(a.dp(40),a.dp(40)));
        View curTile=null;
        for(Tab t:tabs){ if(!cur.group.equals(t.group)) continue;
            FrameLayout f=new FrameLayout(a); f.setClipChildren(false); f.setClipToPadding(false);
            FrameLayout ring=new FrameLayout(a);
            ring.setBackground(a.round(MainActivity.SURF2,a.dp(20),t==cur?gc:0,t==cur?3:0));
            ImageView ic=new ImageView(a); ic.setPadding(a.dp(9),a.dp(9),a.dp(9),a.dp(9)); ring.addView(ic,new FrameLayout.LayoutParams(-1,-1));
            favicon(t,ic);
            f.addView(ring,new FrameLayout.LayoutParams(a.dp(40),a.dp(40),Gravity.CENTER));
            if(t==cur){
                FrameLayout hit=new FrameLayout(a);
                ImageView x=new ImageView(a); x.setImageResource(R.drawable.ic_close); x.setColorFilter(MainActivity.BG); x.setPadding(a.dp(3),a.dp(3),a.dp(3),a.dp(3));
                x.setBackground(a.round(MainActivity.TXT,a.dp(11),MainActivity.SURF,2));
                hit.addView(x,new FrameLayout.LayoutParams(a.dp(20),a.dp(20),Gravity.TOP|Gravity.END));
                final View tile=f; hit.setOnClickListener(v->closeFromBar(t,tile));
                f.addView(hit,new FrameLayout.LayoutParams(a.dp(32),a.dp(32),Gravity.TOP|Gravity.END));
                curTile=f;
            } else { ring.setAlpha(0.8f); }
            f.setOnClickListener(v->{ if(t!=cur){ v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(70).withEndAction(()->{ v.setScaleX(1); v.setScaleY(1); select(t); }).start(); } });
            final View tile2=f;
            f.setOnLongClickListener(v->{ a.dialog().setTitle(t.title==null||t.title.isEmpty()?"Tab":t.title).setItems(new String[]{"Close tab","Remove from group"},(d,w)->{
                if(w==0) closeFromBar(t,tile2); else { t.group=""; saveTabs(); updateStrip(); } }).show(); return true; });
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(a.dp(52),a.dp(52)); lp.rightMargin=a.dp(2); stripRow.addView(f,lp);
        }
        ImageView add=new ImageView(a); add.setImageResource(R.drawable.ic_add); add.setColorFilter(MainActivity.TXT); add.setPadding(a.dp(10),a.dp(10),a.dp(10),a.dp(10));
        add.setBackground(a.round(Color.TRANSPARENT,a.dp(20),MainActivity.TXT,2));
        add.setOnClickListener(v->{ String g=cur.group; Tab n=newTab(null); n.group=g; updateStrip(); saveTabs(); });
        LinearLayout.LayoutParams al=new LinearLayout.LayoutParams(a.dp(40),a.dp(40)); al.leftMargin=a.dp(6); al.rightMargin=a.dp(6); stripRow.addView(add,al);
        // keep the open tab in view
        final View ct=curTile; if(ct!=null) strip.post(()->{ int x=ct.getLeft()-(strip.getWidth()-ct.getWidth())/2; strip.smoothScrollTo(Math.max(0,x),0); });
    }
    void favicon(Tab t,ImageView iv){
        String h=Uri.parse(t.url==null?"":t.url).getHost();
        if(t.home||h==null){ iv.setImageResource(R.drawable.ic_home); iv.setColorFilter(MainActivity.MUT); return; }
        a.loadImage("https://www.google.com/s2/favicons?sz=64&domain="+h,iv,40,R.drawable.ic_l_globe);
    }
    static final int[] GROUP_COLORS={0xFF4C8DFF,0xFFE8710A,0xFF1E8E3E,0xFFD93025,0xFF9334E6,0xFF12B5CB,0xFFE52592,0xFFF9AB00};
    int groupColor(String g){
        try{ JSONObject o=new JSONObject(store.pref("br_gcolors","{}")); if(o.has(g)) return o.getInt(g);
            int c=GROUP_COLORS[o.length()%GROUP_COLORS.length]; o.put(g,c); store.setPref("br_gcolors",o.toString()); return c; }catch(Throwable e){ return GROUP_COLORS[0]; }
    }
    /** Chrome tab switcher: + new tab, search your tabs, groups as coloured cards ("6 tabs", four small pictures, +N),
     *  loose tabs as their own cards. Tap a group to open it; hold a tab to move it into a group. */
    String openGroup=null, tabSearch="";
    void showTabs(){
        if(cur!=null) shot(cur);
        tabsOpen=true; dlFab.setVisibility(View.GONE); if(strip!=null) strip.setVisibility(View.GONE); topRow.setVisibility(View.GONE); histOpen=false;
        clearPage();
        LinearLayout col=a.vbox(); col.setBackgroundColor(MainActivity.BG);
        LinearLayout head=a.hbox(); head.setGravity(Gravity.CENTER_VERTICAL); head.setPadding(a.dp(10),a.dp(6),a.dp(4),a.dp(6));
        if(openGroup!=null){
            head.addView(a.iconBtn(R.drawable.ic_back,"Back",v->{ openGroup=null; showTabs(); }));
            int n=0; for(Tab t:tabs) if(openGroup.equals(t.group)) n++;
            View dot=new View(a); dot.setBackground(a.round(groupColor(openGroup),a.dp(7),0,0)); LinearLayout.LayoutParams dl=new LinearLayout.LayoutParams(a.dp(14),a.dp(14)); dl.leftMargin=a.dp(4); head.addView(dot,dl);
            TextView ht=a.text(openGroup+" · "+n+(n==1?" tab":" tabs"),17,MainActivity.TXT,true); ht.setPadding(a.dp(10),0,0,0); head.addView(ht,new LinearLayout.LayoutParams(0,-2,1));
            final String g=openGroup;
            head.addView(a.iconBtn(R.drawable.ic_more,"Group",v->groupMenu(g)));
            head.addView(a.iconBtn(R.drawable.ic_add,"New tab in this group",v->{ Tab nt=newTab(null); nt.group=g; openGroup=null; updateStrip(); saveTabs(); }));
        } else {
            TextView plus=a.text("+",22,0xFF111111,true); plus.setGravity(Gravity.CENTER); plus.setBackground(a.round(MainActivity.GOLD,a.dp(12),0,0));
            plus.setOnClickListener(v->{ closeTabs(); newTab(null); });
            head.addView(plus,new LinearLayout.LayoutParams(a.dp(38),a.dp(38)));
            TextView ht=a.text(tabs.size()+(tabs.size()==1?" tab":" tabs"),15,MainActivity.TXT,true); ht.setGravity(Gravity.CENTER); head.addView(ht,new LinearLayout.LayoutParams(0,-2,1));
            head.addView(a.iconBtn(R.drawable.ic_more,"More",v->a.dialog().setItems(new String[]{"New group","Close all tabs"},(d,w)->{
                if(w==0) newGroup(null); else { for(Tab t:new ArrayList<>(tabs)) closeQuiet(t); newTab(null); } }).show()));
        }
        head.addView(a.iconBtn(R.drawable.ic_close,"Done",v->closeTabs()));
        col.addView(head);
        EditText search=a.searchBox("Search your tabs"); search.setText(tabSearch);
        LinearLayout.LayoutParams sl=new LinearLayout.LayoutParams(-1,a.dp(40)); sl.setMargins(a.dp(12),0,a.dp(12),a.dp(6));
        if(openGroup==null) col.addView(search,sl);
        ScrollView sv=new ScrollView(a); GridLayout g=new GridLayout(a); g.setColumnCount(3); g.setPadding(a.dp(6),0,a.dp(6),a.dp(16)); sv.addView(g);
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        Runnable fill=()->{
            g.removeAllViews();
            int cw=(a.getResources().getDisplayMetrics().widthPixels-a.dp(12))/3;
            String q=tabSearch.trim().toLowerCase(Locale.US);
            List<String> doneGroups=new ArrayList<>();
            for(Tab t:new ArrayList<>(tabs)){
                if(openGroup!=null){ if(openGroup.equals(t.group)) g.addView(tabCard(t,cw)); continue; }
                if(!q.isEmpty()){ String hay=((t.title==null?"":t.title)+" "+(t.url==null?"":t.url)).toLowerCase(Locale.US); if(hay.contains(q)) g.addView(tabCard(t,cw)); continue; }
                if(t.group.isEmpty()) g.addView(tabCard(t,cw));
                else if(!doneGroups.contains(t.group)){ doneGroups.add(t.group); g.addView(groupCard(t.group,cw)); }
            }
        };
        search.addTextChangedListener(new android.text.TextWatcher(){ public void beforeTextChanged(CharSequence x,int b1,int c,int d){} public void onTextChanged(CharSequence x,int b1,int c,int d){}
            public void afterTextChanged(android.text.Editable e){ tabSearch=e.toString(); fill.run(); } });
        fill.run();
        pageBox.addView(col,0,new FrameLayout.LayoutParams(-1,-1));
        col.setAlpha(0f); col.setScaleX(0.97f); col.setScaleY(0.97f); col.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).start();
    }
    View tabCard(Tab t,int cw){
        LinearLayout card=a.vbox(); card.setPadding(a.dp(3),a.dp(3),a.dp(3),a.dp(3));
        card.setBackground(a.round(MainActivity.SURF,a.dp(18),t==cur?MainActivity.GOLD:0,t==cur?2:0));
        LinearLayout tl=a.hbox(); tl.setGravity(Gravity.CENTER_VERTICAL); tl.setPadding(a.dp(8),0,0,0);
        ImageView fi=new ImageView(a); favicon(t,fi); tl.addView(fi,new LinearLayout.LayoutParams(a.dp(18),a.dp(18)));
        TextView tt=a.text(t.home?"Home":(t.title==null||t.title.isEmpty()?t.url:t.title),11,MainActivity.TXT,true); tt.setSingleLine(); tt.setEllipsize(TextUtils.TruncateAt.END); tt.setPadding(a.dp(6),0,0,0);
        tl.addView(tt,new LinearLayout.LayoutParams(0,-2,1));
        ImageView x=a.iconBtn(R.drawable.ic_close,"Close tab",v->{
            final int idx=tabs.indexOf(t); final String u=t.home?null:(t.pending!=null?t.pending:t.url), title=t.title==null||t.title.isEmpty()?"tab":t.title, g=t.group;
            card.animate().scaleX(0.85f).scaleY(0.85f).alpha(0f).setDuration(150).withEndAction(()->{
                closeQuiet(t); if(tabs.isEmpty()) newTab(null); else showTabs();
                showUndo("Closed "+title,()->{ Tab n=make(); n.group=g; n.title=title; n.home=u==null; n.pending=u; tabs.add(Math.max(0,Math.min(tabs.size(),idx)),n); saveTabs(); if(tabsOpen) showTabs(); else updateStrip(); });
            }).start(); }); x.setPadding(a.dp(9),a.dp(9),a.dp(9),a.dp(9));
        tl.addView(x,new LinearLayout.LayoutParams(a.dp(30),a.dp(30)));
        card.addView(tl);
        FrameLayout pic=new FrameLayout(a); pic.setBackground(a.round(MainActivity.SURF2,a.dp(14),0,0)); pic.setClipToOutline(true); pic.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        ImageView sh=new ImageView(a); sh.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if(t.shot!=null&&!t.home) sh.setImageBitmap(t.shot); else { sh.setImageResource(R.drawable.ic_home); sh.setScaleType(ImageView.ScaleType.CENTER); sh.setColorFilter(MainActivity.MUT); }
        pic.addView(sh,new FrameLayout.LayoutParams(-1,-1));
        card.addView(pic,new LinearLayout.LayoutParams(-1,(int)(cw*1.25f)));
        card.setOnClickListener(v->{ openGroup=null; closeTabs(); select(t); });
        card.setOnLongClickListener(v->{ moveToGroup(t); return true; });
        GridLayout.LayoutParams lp=new GridLayout.LayoutParams(); lp.width=cw-a.dp(8); lp.setMargins(a.dp(4),a.dp(4),a.dp(4),a.dp(4)); card.setLayoutParams(lp);
        return card;
    }
    View groupCard(String gname,int cw){
        List<Tab> in=new ArrayList<>(); for(Tab t:tabs) if(gname.equals(t.group)) in.add(t);
        int c=groupColor(gname);
        LinearLayout card=a.vbox(); card.setPadding(a.dp(4),a.dp(0),a.dp(4),a.dp(4)); card.setBackground(a.round((c&0x00FFFFFF)|0x55000000,a.dp(16),c,1));
        LinearLayout tl=a.hbox(); tl.setGravity(Gravity.CENTER_VERTICAL); tl.setPadding(a.dp(4),0,0,0);
        View dot=new View(a); dot.setBackground(a.round(c,a.dp(6),Color.WHITE,1)); tl.addView(dot,new LinearLayout.LayoutParams(a.dp(12),a.dp(12)));
        TextView tt=a.text(in.size()+" · "+gname,11,MainActivity.TXT,true); tt.setSingleLine(); tt.setEllipsize(TextUtils.TruncateAt.END); tt.setPadding(a.dp(8),0,0,0);
        tl.addView(tt,new LinearLayout.LayoutParams(0,-2,1));
        ImageView mo=a.iconBtn(R.drawable.ic_more,"Group",v->groupMenu(gname)); mo.setPadding(a.dp(8),a.dp(8),a.dp(8),a.dp(8));
        tl.addView(mo,new LinearLayout.LayoutParams(a.dp(30),a.dp(32)));
        card.addView(tl);
        GridLayout mini=new GridLayout(a); mini.setColumnCount(2);
        int mw=(cw-a.dp(8)-a.dp(8)-a.dp(8))/2, mh=(int)(mw*1.2f);
        for(int i=0;i<4;i++){
            FrameLayout cell=new FrameLayout(a); cell.setBackground(a.round((c&0x00FFFFFF)|0x33000000,a.dp(10),0,0)); cell.setClipToOutline(true); cell.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
            if(i<in.size()&&!(i==3&&in.size()>4)){ Tab t=in.get(i);
                ImageView sh=new ImageView(a); sh.setScaleType(ImageView.ScaleType.CENTER_CROP);
                if(t.shot!=null&&!t.home) sh.setImageBitmap(t.shot); else sh.setBackgroundColor(MainActivity.SURF2);
                cell.addView(sh,new FrameLayout.LayoutParams(-1,-1));
                FrameLayout fb=new FrameLayout(a); fb.setBackground(a.round(MainActivity.SURF,a.dp(8),0,0)); ImageView fi=new ImageView(a); fi.setPadding(a.dp(4),a.dp(4),a.dp(4),a.dp(4)); favicon(t,fi); fb.addView(fi);
                FrameLayout.LayoutParams fl=new FrameLayout.LayoutParams(a.dp(16),a.dp(16),Gravity.TOP|Gravity.START); fl.setMargins(a.dp(2),a.dp(2),0,0); fi.setPadding(a.dp(2),a.dp(2),a.dp(2),a.dp(2)); cell.addView(fb,fl);
            } else if(i==3&&in.size()>4){ TextView more=a.text("+"+(in.size()-3),16,MainActivity.TXT,true); more.setGravity(Gravity.CENTER); cell.addView(more,new FrameLayout.LayoutParams(-1,-1)); }
            GridLayout.LayoutParams ml=new GridLayout.LayoutParams(); ml.width=mw; ml.height=mh; ml.setMargins(a.dp(3),a.dp(3),a.dp(3),a.dp(3)); mini.addView(cell,ml);
        }
        card.addView(mini);
        card.setOnClickListener(v->{ openGroup=gname; showTabs(); });
        GridLayout.LayoutParams lp=new GridLayout.LayoutParams(); lp.width=cw-a.dp(8); lp.setMargins(a.dp(4),a.dp(4),a.dp(4),a.dp(4)); card.setLayoutParams(lp);
        return card;
    }
    void groupMenu(String g){
        a.dialog().setTitle(g).setItems(new String[]{"Rename group","Ungroup","Close group"},(d,w)->{
            if(w==0){ EditText e=new EditText(a); e.setText(g); e.setTextColor(MainActivity.TXT); e.setSingleLine();
                a.dialog().setTitle("Rename group").setView(a.wrap(e)).setPositiveButton("Save",(d2,w2)->{ String n=e.getText().toString().trim(); if(n.isEmpty()) return;
                    for(Tab t:tabs) if(g.equals(t.group)) t.group=n; if(g.equals(openGroup)) openGroup=n; saveTabs(); showTabs(); }).setNegativeButton("Cancel",null).show(); }
            else if(w==1){ for(Tab t:tabs) if(g.equals(t.group)) t.group=""; openGroup=null; saveTabs(); showTabs(); }
            else { for(Tab t:new ArrayList<>(tabs)) if(g.equals(t.group)) closeQuiet(t); openGroup=null; if(tabs.isEmpty()) newTab(null); else showTabs(); }
        }).show();
    }
    void addChip(LinearLayout row,String label,boolean on,View.OnClickListener l){
        TextView c=a.chip(label,on); c.setOnClickListener(l);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,a.dp(34)); lp.rightMargin=a.dp(8); row.addView(c,lp);
    }
    List<String> groups(){ List<String> o=new ArrayList<>(); for(Tab t:tabs) if(!t.group.isEmpty()&&!o.contains(t.group)) o.add(t.group); return o; }
    void newGroup(Tab move){
        EditText e=new EditText(a); e.setHint("Group name"); e.setTextColor(MainActivity.TXT); e.setHintTextColor(MainActivity.MUT); e.setSingleLine();
        a.dialog().setTitle("New group").setView(a.wrap(e)).setPositiveButton("Create",(d,w)->{
            String n=e.getText().toString().trim(); if(n.isEmpty()) return;
            if(move!=null) move.group=n; else { Tab t=newTabQuiet(); t.group=n; } saveTabs();
            openGroup=n; showTabs(); }).setNegativeButton("Cancel",null).show();
    }
    void moveToGroup(Tab t){
        List<String> g=groups(); List<String> opts=new ArrayList<>(); opts.add("+ New group"); if(!t.group.isEmpty()) opts.add("Remove from group \""+t.group+"\""); opts.addAll(g);
        a.dialog().setTitle("Move tab to group").setItems(opts.toArray(new String[0]),(d,w)->{
            String o=opts.get(w);
            if(w==0) newGroup(t); else if(o.startsWith("Remove from group")){ t.group=""; showTabs(); } else { t.group=o; showTabs(); } saveTabs(); }).show();
    }
    Tab newTabQuiet(){ Tab keep=cur; Tab n=newTab(null); if(keep!=null) cur=keep; return n; }
    void closeQuiet(Tab t){
        tabs.remove(t); a.ui.post(this::saveTabs); try{ if(t.web.getParent() instanceof ViewGroup) ((ViewGroup)t.web.getParent()).removeView(t.web); t.web.stopLoading(); t.web.destroy(); }catch(Throwable ignored){}
        if(cur==t) cur=tabs.isEmpty()?null:tabs.get(0);
        tabCount.setText(String.valueOf(tabs.size()));
    }
    void closeTabs(){ tabsOpen=false; openGroup=null; tabSearch=""; topRow.setVisibility(View.VISIBLE); if(cur!=null) select(cur); updateStrip(); }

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
        try{ cur.web.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){try{m.pause()}catch(e){}})",null); }catch(Throwable ignored){}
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
    /** Hold on a link, a picture or a video (like Soul): one sheet with the address on top and Link / Image / Video tabs. */
    boolean longPress(Tab t){
        WebView.HitTestResult h=t.web.getHitTestResult(); final String extra=h==null?null:h.getExtra(); final int type=h==null?0:h.getType();
        boolean known=type==WebView.HitTestResult.SRC_ANCHOR_TYPE||type==WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE||type==WebView.HitTestResult.IMAGE_TYPE;
        String js="(function(){var r=window.devicePixelRatio||1;var e=document.elementFromPoint("+t.tx+"/r,"+t.ty+"/r);var o={};var x=e;"
            +"while(x){if(!o.a&&x.tagName==='A'&&x.href){o.a=x.href;o.t=(x.innerText||x.title||'').trim().slice(0,300);}"
            +"if(!o.i&&x.tagName==='IMG'){o.i=x.currentSrc||x.src;}if(!o.v&&x.tagName==='VIDEO'){o.v=x.currentSrc||x.src||'blob';}x=x.parentElement;}"
            +"if(!o.v&&e){var p=e;for(var k=0;k<4&&p;k++){var v=p.querySelector&&p.querySelector('video');if(v){o.v=v.currentSrc||v.src||'blob';break;}p=p.parentElement;}}"
            +"return JSON.stringify(o);})()";
        t.web.evaluateJavascript(js,r->{
            String link=null,text=null,img=null,vid=null;
            try{ JSONObject o=new JSONObject(new org.json.JSONTokener(r).nextValue().toString()); link=o.optString("a",null); text=o.optString("t",null); img=o.optString("i",null); vid=o.optString("v",null); }catch(Throwable ignored){}
            if(link==null&&(type==WebView.HitTestResult.SRC_ANCHOR_TYPE)) link=extra;
            if(img==null&&(type==WebView.HitTestResult.IMAGE_TYPE||type==WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)) img=extra;
            if(link!=null&&(link.startsWith("javascript")||link.isEmpty())) link=null;
            Found f=null;
            if(vid!=null&&link==null){
                if(vid.startsWith("http")){ synchronized(t.videos){ f=t.videos.get(vid); } if(f==null){ found(t,vid,t.url,t.web.getSettings().getUserAgentString()); synchronized(t.videos){ f=t.videos.get(vid); } } }
                if(f==null) f=pick(t);
            }
            if(link==null&&img==null&&f==null){ if(vid!=null) a.toast("This video's link isn't known yet: let it play for a moment"); return; }
            holdSheet(t,link,text,img,f);
        });
        return known;
    }
    void openInGroup(Tab t,String link,boolean background){
        if(t.group.isEmpty()){ String hh=Uri.parse(t.url).getHost(); t.group=hh==null?"Group":hh.replaceFirst("^(www|m)\\.",""); }
        Tab n=make(); n.group=t.group; n.home=false; n.parent=t; tabs.add(tabs.indexOf(t)+1,n); n.url=link; n.web.loadUrl(link);
        if(background){ updateStrip(); a.toast("Opened in group "+t.group); } else select(n);
        tabCount.setText(String.valueOf(tabs.size())); saveTabs();
    }
    void copy(String s){ android.content.ClipboardManager cm=(android.content.ClipboardManager)a.getSystemService(android.content.Context.CLIPBOARD_SERVICE); if(cm!=null) cm.setPrimaryClip(android.content.ClipData.newPlainText("link",s)); a.toast("Copied"); }
    void share(String s){ a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,s),"Share")); }
    void openWith(String s){ try{ a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_VIEW,Uri.parse(s)),"Open with")); }catch(Throwable e){ a.toast("No app opens this"); } }
    /** The file's real name and ending: server name, then the link, then its type (never "downloadfile.bin"). */
    static String fileName(String u,String cd,String mime){
        String n=FileNames.fromDisposition(cd); if(n!=null&&FileNames.good(n)) return FileNames.safe(n);
        n=FileNames.fromUrl(u); if(n!=null) return n;
        String g=URLUtil.guessFileName(u,cd,mime); String gx=FileNames.ext(g), x=FileNames.fromMime(mime);
        String base=gx.isEmpty()?g:g.substring(0,g.length()-gx.length()-1);
        if(base.equalsIgnoreCase("downloadfile")){ String h=Uri.parse(u).getHost(); base=h==null?"download":h.replaceFirst("^www\\.","").split("\\.")[0]+"_"+(System.currentTimeMillis()/1000%100000); }
        return base+"."+(x!=null?x:gx.isEmpty()?"bin":gx);
    }
    void dlLink(Tab t,String link,String mimeHint){ String name=fileName(link,null,mimeHint);
        Downloads.get(a).enqueue(name,"file",link,t.web.getSettings().getUserAgentString(),"","Browser","br:"+link,"",0,t.url); a.toast("Downloading "+name); }
    void blockHost(String link){ String h=Uri.parse(link).getHost(); if(h==null) return; ads.add(h.toLowerCase(Locale.US));
        Set<String> mine=new HashSet<>(java.util.Arrays.asList(store.pref("br_myblock","").split(","))); mine.add(h); store.setPref("br_myblock",TextUtils.join(",",mine)); a.toast("Blocked "+h); }
    void holdSheet(Tab t,String link,String text,String img,Found video){
        android.app.Dialog d=a.sheet(); LinearLayout col=(LinearLayout)d.findViewById(android.R.id.content).getTag();
        String headUrl=video!=null?video.url:link!=null?link:img;
        LinearLayout head=a.hbox(); head.setGravity(Gravity.CENTER_VERTICAL); head.setPadding(0,0,0,a.dp(10));
        ImageView fav=new ImageView(a); fav.setPadding(a.dp(4),a.dp(4),a.dp(4),a.dp(4)); head.addView(fav,new LinearLayout.LayoutParams(a.dp(32),a.dp(32)));
        String host=Uri.parse(headUrl==null?"":headUrl).getHost(); if(host!=null) a.loadImage("https://www.google.com/s2/favicons?sz=64&domain="+host,fav,32,R.drawable.ic_l_globe);
        TextView hu=a.text(headUrl==null?"":headUrl,13,MainActivity.TXT,false); hu.setMaxLines(2); hu.setEllipsize(TextUtils.TruncateAt.END); hu.setPadding(a.dp(10),0,0,0);
        head.addView(hu,new LinearLayout.LayoutParams(0,-2,1)); col.addView(head);
        List<String> modes=new ArrayList<>(); if(video!=null) modes.add("Video"); if(link!=null) modes.add("Link"); if(img!=null) modes.add("Image");
        LinearLayout seg=a.hbox(); LinearLayout body=a.vbox();
        Runnable[] draw=new Runnable[1]; String[] mode={modes.get(0)};
        draw[0]=()->{
            seg.removeAllViews();
            if(modes.size()>1) for(String m:modes){ TextView c=a.chip(m,m.equals(mode[0])); c.setOnClickListener(v->{ mode[0]=m; draw[0].run(); });
                LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(0,a.dp(36),1); l.rightMargin=a.dp(6); seg.addView(c,l); }
            body.removeAllViews();
            List<Object[]> items=new ArrayList<>();
            if(mode[0].equals("Video")){
                items.add(new Object[]{R.drawable.ic_play,"Play in ReX player",(Runnable)()->play(video.url,video)});
                items.add(new Object[]{R.drawable.ic_download,"Download",(Runnable)()->download(video)});
                items.add(new Object[]{isFavVideo(store,video.url)?R.drawable.ic_heart:R.drawable.ic_heart_border,isFavVideo(store,video.url)?"Remove from Favorites":"Add to Favorites",(Runnable)()->toggleFav(cleanTitle(t.title),video.url,video,t.pic)});
                items.add(new Object[]{R.drawable.ic_l_link,"Copy video link",(Runnable)()->copy(video.url)});
                items.add(new Object[]{R.drawable.ic_add,"Video in new tab",(Runnable)()->newTab(video.url)});
                items.add(new Object[]{R.drawable.ic_l_share,"Share link",(Runnable)()->share(video.url)});
                items.add(new Object[]{R.drawable.ic_external,"Open with",(Runnable)()->openWith(video.url)});
            } else if(mode[0].equals("Link")){
                items.add(new Object[]{R.drawable.ic_add,"Open in new tab",(Runnable)()->newTab(link)});
                items.add(new Object[]{R.drawable.ic_l_tabs,"New tab in group",(Runnable)()->openInGroup(t,link,false)});
                items.add(new Object[]{R.drawable.ic_l_bookmark,"Background in group",(Runnable)()->openInGroup(t,link,true)});
                items.add(new Object[]{R.drawable.ic_l_link,"Copy link",(Runnable)()->copy(link)});
                if(text!=null&&!text.trim().isEmpty()) items.add(new Object[]{R.drawable.ic_list,"Copy text",(Runnable)()->copy(text.trim())});
                items.add(new Object[]{R.drawable.ic_download,"Download link",(Runnable)()->dlLink(t,link,null)});
                items.add(new Object[]{R.drawable.ic_l_share,"Share link",(Runnable)()->share(link)});
                items.add(new Object[]{R.drawable.ic_external,"Open with",(Runnable)()->openWith(link)});
                items.add(new Object[]{R.drawable.ic_close,"Block link",(Runnable)()->blockHost(link)});
            } else {
                items.add(new Object[]{R.drawable.ic_add,"Image in new tab",(Runnable)()->newTab(img)});
                items.add(new Object[]{R.drawable.ic_download,"Save image",(Runnable)()->dlLink(t,img,"image/*")});
                items.add(new Object[]{R.drawable.ic_l_link,"Copy image link",(Runnable)()->copy(img)});
                items.add(new Object[]{R.drawable.ic_l_share,"Share image",(Runnable)()->share(img)});
                items.add(new Object[]{R.drawable.ic_close,"Block image",(Runnable)()->blockHost(img)});
            }
            GridLayout gl=new GridLayout(a); gl.setColumnCount(2); body.addView(gl,new LinearLayout.LayoutParams(-1,-2));
            int half=(a.getResources().getDisplayMetrics().widthPixels-a.dp(32))/2;
            for(Object[] it:items){
                LinearLayout r=a.hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(a.dp(10),0,a.dp(6),0); r.setMinimumHeight(a.dp(44));
                r.setBackground(a.round(MainActivity.SURF2,a.dp(12),0,0)); r.setForeground(a.ripple());
                ImageView iv=new ImageView(a); iv.setImageResource((Integer)it[0]); iv.setColorFilter(MainActivity.GOLD); r.addView(iv,new LinearLayout.LayoutParams(a.dp(18),a.dp(18)));
                TextView tv=a.text((String)it[1],12,MainActivity.TXT,false); tv.setMaxLines(2); tv.setPadding(a.dp(10),0,0,0); r.addView(tv,new LinearLayout.LayoutParams(0,-2,1));
                final Runnable run=(Runnable)it[2]; r.setOnClickListener(v->{ d.dismiss(); run.run(); });
                GridLayout.LayoutParams gp=new GridLayout.LayoutParams(); gp.width=half-a.dp(6); gp.setMargins(a.dp(3),a.dp(3),a.dp(3),a.dp(3)); gl.addView(r,gp);
            }
        };
        col.addView(seg,new LinearLayout.LayoutParams(-1,-2));
        ScrollView sv=new ScrollView(a); sv.addView(body);
        col.addView(sv,new LinearLayout.LayoutParams(-1,-2));
        draw[0].run();
        d.show();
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
        cur.home=false; cur.fromHome=false; showPage(); cur.videos.clear(); updateFab();
        cur.web.loadUrl(u); url.setText(u);
    }
    boolean back(){
        if(fullView!=null){ exitFull(); return true; }
        if(tabsOpen){ closeTabs(); return true; }
        if(histOpen){ closeHistory(); return true; }
        if(cur==null) return false;
        if(!cur.home&&cur.web.canGoBack()){ cur.web.goBack(); return true; }
        if(!cur.home){
            // first page of the tab: like Chrome/Brave — a tab opened from another closes and that one comes back; otherwise leave the browser
            Tab p=cur.parent;
            if(p!=null&&tabs.contains(p)){ Tab c=cur; select(p); close(c); return true; }
            return false;
        }
        // on Home after leaving a site: Back returns to that same site (still loaded in this tab)
        String wu=cur.web.getUrl();
        if(wu!=null&&wu.startsWith("http")){ cur.home=false; cur.fromHome=true; cur.url=wu; String ti=cur.web.getTitle(); cur.title=ti==null||ti.isEmpty()?wu:ti;
            showPage(); url.setText(wu); updateFab(); updateStrip(); saveTabs(); return true; }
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
        @Override public void doUpdateVisitedHistory(WebView v,String u,boolean reload){
            if(u!=null&&!u.equals(t.url)&&!reload){ t.url=u; t.freshAt=System.currentTimeMillis(); t.pic=""; if(t==cur){ if(!url.hasFocus()) url.setText(u); } }
        }
        @Override public void onPageStarted(WebView v,String u,Bitmap f){
            t.url=u; t.videos.clear(); t.ads.clear();
            if(!t.startJs) v.evaluateJavascript(mediaJs(),null);
            if(t==cur){ url.setText(u); bar.setVisibility(View.VISIBLE); updateFab(); }
        }
        @Override public void onPageFinished(WebView v,String u){
            t.url=u; t.title=v.getTitle()==null?u:v.getTitle();
            if(t==cur){ bar.setVisibility(View.GONE); if(!url.hasFocus()) url.setText(u); if(swipe!=null) swipe.setRefreshing(false); }
            addHistory(t.title,u); saveTabs();
            v.evaluateJavascript((t.startJs?"":mediaJs())+";window.__rexScan&&window.__rexScan();",null);
            if(adblock()){ String css=AdFilter.css(Uri.parse(u).getHost());
                if(!css.isEmpty()) v.evaluateJavascript("(function(){try{var s=document.getElementById('rex-ab');if(!s){s=document.createElement('style');s.id='rex-ab';(document.head||document.documentElement).appendChild(s);}s.textContent="+JSONObject.quote(css)+";}catch(e){}})()",null); }
            // page videos that never go through the network list (blob players): ask the page for <video> sources
            v.evaluateJavascript("(function(){var o=[];document.querySelectorAll('video,video source').forEach(function(e){var s=e.currentSrc||e.src;if(s&&s.indexOf('blob:')!==0)o.push(s);});return o.join('\\n');})()",r->{
                if(r==null) return; String s=r.replace("\"","").replace("\\n","\n");
                for(String x:s.split("\n")) if(x.startsWith("http")) found(t,x,u,v.getSettings().getUserAgentString());
            });
        }
        @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
            String u=r.getUrl().toString(); String host=r.getUrl().getHost();
            if(adblock()&&host!=null&&!r.isForMainFrame()&&(blocked(host)||AdFilter.blocked(host,u))) return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));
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
        @Override public boolean onCreateWindow(WebView v,boolean dialog,boolean userGesture,android.os.Message msg){
            if(!userGesture){ return false; } // pop-ups nobody tapped: blocked
            if(t.group.isEmpty()){ String h=Uri.parse(t.url).getHost(); t.group=h==null?"Group":h.replaceFirst("^(www|m)\\.",""); }
            Tab n=make(); n.group=t.group; n.home=false; n.parent=t;
            tabs.add(tabs.indexOf(t)+1,n);
            WebView.WebViewTransport tr=(WebView.WebViewTransport)msg.obj; tr.setWebView(n.web); msg.sendToTarget();
            select(n); saveTabs(); updateStrip();
            return true;
        }
        @Override public void onCloseWindow(WebView v){ close(t); }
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
    void found(Tab t,String u,String page,String ua){ found(t,u,page,ua,0,""); }
    void found(Tab t,String u,String page,String ua,int h,String label){
        if(u!=null&&t.ads.contains(u)) return;
        if(u==null||u.contains(".ts?")||u.endsWith(".ts")) return;
        String lw=u.toLowerCase(Locale.US);
        if(lw.contains(".m4s")||lw.contains("init.mp4")||lw.matches(".*[/_-](seg|segment|frag|chunk)[-_]?\\d+.*")||lw.contains("range=")||lw.contains("bytes=")) return;
        synchronized(t.videos){ if(t.videos.containsKey(u)){ Found o=t.videos.get(u); if(o!=null){ if(o.h==0&&h>0) o.h=h; o.at=System.currentTimeMillis(); } return; }
            Found f=new Found(); f.url=u; f.page=page; f.ua=ua; f.at=System.currentTimeMillis(); f.h=h; f.label=label==null?"":label;
            try{ f.cookie=CookieManager.getInstance().getCookie(u); }catch(Throwable ignored){}
            String low=u.toLowerCase(Locale.US);
            f.type=low.contains(".m3u8")?"HLS":low.contains(".mpd")?"DASH":low.contains(".webm")?"WEBM":"MP4";
            t.videos.put(u,f); }
        a.ui.post(()->{ if(t==cur) updateFab(); });
    }
    /** "720P · 331.8 MB" for the video the page plays (best quality for an HLS list). */
    String fabLabel(Tab t,Found f){
        try{
            if("HLS".equals(f.type)){
                List<Probe.Q> v=Probe.hls(f.url,f.page,f.ua,0); if(v.isEmpty()) return "";
                Probe.Q q=v.get(0); for(Probe.Q x:v) if(t.playH>0&&x.h==t.playH){ q=x; break; }
                int h=q.h>0?q.h:v.size()==1?(guessH(f.url)>0?guessH(f.url):t.playH):0;
                return (h>0?Probe.label(h):"")+(q.size>0?(h>0?" · ":"")+Core.formatFileSize(q.size):"");
            }
            long sz=Probe.size(f.url,f.page,f.ua); int h=f.h>0?f.h:guessH(f.url); if(h==0) h=t.playH;
            return (h>0?Probe.label(h):"")+(sz>0?(h>0?" · ":"")+Core.formatFileSize(sz):"");
        }catch(Throwable e){ return ""; }
    }
    void updateFab(){
        if(dlFab==null) return;
        int n=cur==null?0:cur.videos.size();
        dlFab.setVisibility(n>0&&!cur.home&&!tabsOpen?View.VISIBLE:View.GONE);
        dlBadge.setText(String.valueOf(n)); dlBadge.setVisibility(n>1?View.VISIBLE:View.GONE);
        if(fabInfo!=null&&cur!=null){ String l=!cur.sizeLabel.isEmpty()?cur.sizeLabel:cur.playH>0?Probe.label(cur.playH):"";
            fabInfo.setText(l); fabInfo.setVisibility(l.isEmpty()?View.GONE:View.VISIBLE); }
    }
    /** Every few seconds: which video is playing on the page (its address and height) and how big it is. */
    final Runnable poll=new Runnable(){ public void run(){
        try{
            if(root!=null&&root.isAttachedToWindow()&&cur!=null&&!cur.home&&!cur.videos.isEmpty()&&!tabsOpen){
                final Tab t=cur;
                t.web.evaluateJavascript("(function(){var b=null,vs=document.querySelectorAll('video');for(var i=0;i<vs.length;i++){var v=vs[i];if(!b||(!v.paused&&b.paused)||v.videoHeight>b.videoHeight)b=v;}if(!b)return '';return (b.currentSrc||b.src||'')+'|'+(b.videoHeight||0);})()",r->{
                    if(r==null||r.length()<3) return; String v=r.substring(1,r.length()-1); int bar2=v.lastIndexOf('|'); if(bar2<0) return;
                    t.playSrc=v.substring(0,bar2); try{ t.playH=Integer.parseInt(v.substring(bar2+1)); }catch(Exception ignored){}
                    Found f=pick(t); if(f!=null&&!f.url.equals(t.sizeFor)){ t.sizeFor=f.url; final String fu=f.url; final Found ff=f;
                        new Thread(()->{ String lab=fabLabel(t,ff); a.ui.post(()->{ if(fu.equals(t.sizeFor)){ t.sizeLabel=lab; if(t==cur) updateFab(); } }); },"fabsize").start(); }
                    if(t==cur) updateFab(); });
            }
        }catch(Throwable ignored){}
        a.ui.postDelayed(this,2500);
    }};
    /** The video to play / size: the one playing now if we know its address, else the newest one found. */
    // ---- files a page makes itself (blob: / data:) — read in pieces by the page and saved here ----
    final Map<String,java.io.File> blobFiles=new HashMap<>(); final Map<String,String> blobNames=new HashMap<>();
    void blobDownload(Tab t,String u,String cd,String mime){
        String x=FileNames.fromMime(mime); String n=FileNames.fromDisposition(cd);
        String name=n!=null&&FileNames.good(n)?FileNames.safe(n):cleanTitle(t.title)+"."+(x==null?"bin":x);
        String id="b"+System.currentTimeMillis();
        synchronized(blobFiles){ blobFiles.put(id,new java.io.File(a.getCacheDir(),id)); blobNames.put(id,name); }
        a.toast("Saving "+name+"…");
        t.web.evaluateJavascript("(function(){var id='"+id+"';fetch('"+u.replace("'","\\'")+"').then(function(r){return r.blob();}).then(function(b){var step=524288,off=0;"
            +"function next(){if(off>=b.size){RexMedia.blob(id,'',1,b.type||'');return;}var fr=new FileReader();fr.onload=function(){var s=fr.result;RexMedia.blob(id,s.substring(s.indexOf(',')+1),0,'');off+=step;next();};"
            +"fr.onerror=function(){RexMedia.blob(id,'',-1,'');};fr.readAsDataURL(b.slice(off,off+step));}next();}).catch(function(){RexMedia.blob(id,'',-1,'');});})()",null);
    }
    void blobPiece(String id,String b64,int state,String type){
        java.io.File f; String name; synchronized(blobFiles){ f=blobFiles.get(id); name=blobNames.get(id); } if(f==null) return;
        try{
            if(state==0){ try(java.io.FileOutputStream o=new java.io.FileOutputStream(f,true)){ o.write(android.util.Base64.decode(b64,android.util.Base64.DEFAULT)); } return; }
            synchronized(blobFiles){ blobFiles.remove(id); blobNames.remove(id); }
            if(state<0||!f.exists()){ f.delete(); a.ui.post(()->a.toast("This file could not be saved")); return; }
            if(FileNames.ext(name).equals("bin")){ String x=FileNames.fromMime(type); if(x!=null) name=name.substring(0,name.length()-3)+x; }
            final String fn=name;
            new Thread(()->{ Downloads.get(a).addLocal(f,fn,"file",cur==null?"":cur.url); f.delete(); a.ui.post(()->a.toast("Saved "+fn+" in Download/ReXIPTV")); },"blob").start();
        }catch(Throwable e){ f.delete(); }
    }
    void dataDownload(Tab t,String u,String mime){
        new Thread(()->{ try{
            int c=u.indexOf(','); String head=u.substring(5,c); String m=head.split(";")[0]; byte[] data=head.contains("base64")?android.util.Base64.decode(u.substring(c+1),android.util.Base64.DEFAULT):java.net.URLDecoder.decode(u.substring(c+1),"UTF-8").getBytes("UTF-8");
            String x=FileNames.fromMime(m.isEmpty()?mime:m); java.io.File f=new java.io.File(a.getCacheDir(),"d"+System.currentTimeMillis());
            try(java.io.FileOutputStream o=new java.io.FileOutputStream(f)){ o.write(data); }
            String fn=cleanTitle(t.title)+"."+(x==null?"bin":x); Downloads.get(a).addLocal(f,fn,"file",t.url); f.delete(); a.ui.post(()->a.toast("Saved "+fn));
        }catch(Throwable e){ a.ui.post(()->a.toast("This file could not be saved")); } },"data").start();
    }
    static String MEDIA_JS;
    String mediaJs(){
        if(MEDIA_JS==null){ try(java.io.InputStream in=a.getAssets().open("rexmedia.js")){ java.io.ByteArrayOutputStream o=new java.io.ByteArrayOutputStream(); byte[] b=new byte[8192]; int n; while((n=in.read(b))>0) o.write(b,0,n); MEDIA_JS=o.toString("UTF-8"); }catch(Throwable e){ MEDIA_JS=""; } }
        return MEDIA_JS;
    }
    /** What the page script finds: quality lists, plain files, ad files, the playing video. */
    class MediaBridge {
        final Tab t; MediaBridge(Tab t){ this.t=t; }
        @android.webkit.JavascriptInterface public void blob(String id,String b64,int state,String type){ blobPiece(id,b64,state,type); }
        @android.webkit.JavascriptInterface public void media(String kind,String page,String u,String extra){
            try{
                String ua=uaOf(t);
                switch(kind){
                    case "ad": t.ads.add(u); synchronized(t.videos){ t.videos.remove(u); } break;
                    case "hls": case "file": if(u.startsWith("http")) found(t,u,page,ua); break;
                    case "set": { JSONArray j=new JSONArray(u); for(int i=0;i<j.length();i++){ JSONObject o=j.getJSONObject(i); String x=o.optString("u");
                        if(x.startsWith("//")) x="https:"+x; if(x.startsWith("http")) found(t,x,page,ua,o.optInt("h"),o.optString("l")); } break; }
                    case "play": { if(!u.equals(t.playSrc)) t.freshAt=System.currentTimeMillis(); t.playSrc=u; try{ int h=Integer.parseInt(extra); if(h>0) t.playH=h; }catch(Exception ignored){}
                        if(u.startsWith("http")) found(t,u,page,ua); break; }
                }
            }catch(Throwable ignored){}
        }
    }
    volatile String uaCache;
    String uaOf(Tab t){ if(desktop()) return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"; if(uaCache==null) uaCache=WebSettings.getDefaultUserAgent(a); return uaCache; }
    Found pick(Tab t){
        List<Found> l=current(t); if(l.isEmpty()) return null;
        if(t.playSrc!=null&&t.playSrc.startsWith("http")) for(Found f:l) if(f.url.equals(t.playSrc)) return f;
        Found best=null; for(Found f:l) if(best==null||"HLS".equals(f.type)&&!"HLS".equals(best.type)||f.at>best.at&&best.type.equals(f.type)) best=f;
        return best;
    }
    void playNow(){
        if(cur==null) return; final Tab t=cur; Found f0=pick(t); if(f0==null){ a.toast("No video found on this page yet"); return; }
        if(!"HLS".equals(f0.type)){ play(f0.url,f0); return; }
        new Thread(()->{ Found best=f0; List<Found> l=current(t);
            for(int i=l.size()-1;i>=0;i--){ Found f=l.get(i); if(!"HLS".equals(f.type)) continue;
                String tx=Probe.text(f.url,f.page,f.ua,null); if(tx!=null&&tx.contains("#EXT-X-STREAM-INF")){ best=f; break; } }
            final Found pb=best; a.ui.post(()->play(pb.url,pb)); },"master").start();
    }
    /** Like Video Downloader: the page's title as the name, then every quality with its size (HLS qualities read from the list),
     *  best first; ▶ plays it in the ReX player, ⬇ downloads it under that name. */
    static class Row { String url, label; int h; long size=-1; boolean est; Found f; }
    String videoName(){
        String n=cur==null||cur.title==null?"Video":cur.title;
        n=n.replaceAll("(?i)\\s*[-|–]\\s*(YouTube|Facebook|Instagram|Dailymotion|Vimeo|X|Twitter)\\s*$","").replaceAll("[\\\\/:*?\"<>|]"," ").replaceAll("\\s{2,}"," ").trim();
        return n.isEmpty()?"Video":n;
    }
    /** Compact, like Video Downloader: picture + length + title, quality cards (720P · 68.85 MB) with a tick on the chosen one,
     *  then Close / Rename / Play / Download. */
    void showVideos(){
        if(cur==null) return;
        final Tab t=cur; final boolean[] opened={false};
        Runnable fallback=()->{ if(opened[0]) return; opened[0]=true; videoSheet(t,t.title==null?"":t.title,t.pic==null?"":t.pic,0); };
        a.ui.postDelayed(fallback,700); // the page is busy: open anyway, one tap is enough
        t.web.evaluateJavascript("(function(){var v=null,vs=document.querySelectorAll('video');for(var i=0;i<vs.length;i++){if(!v||(!vs[i].paused&&v.paused))v=vs[i];}var m=function(p){var e=document.querySelector('meta[property=\"'+p+'\"],meta[name=\"'+p+'\"]');return e?e.content:'';};"
            +"var p=(v&&v.poster)||m('og:image')||m('twitter:image')||'';try{p=p?new URL(p,location.href).href:'';}catch(e){}"
            +"return JSON.stringify({t:m('og:title')||document.title||'',p:p,d:(v&&isFinite(v.duration))?v.duration:0});})()",r->{
            if(opened[0]) return; opened[0]=true; a.ui.removeCallbacks(fallback);
            String title="", pic=""; double dur=0;
            try{ JSONObject o=new JSONObject(new org.json.JSONTokener(r).nextValue().toString()); title=o.optString("t"); pic=o.optString("p"); dur=o.optDouble("d",0); }catch(Throwable ignored){}
            if(pic.isEmpty()&&t.pic!=null) pic=t.pic;
            videoSheet(t,title,pic,dur);
        });
    }
    /** The videos of what is on screen now: on one-page sites (feeds, numbered video pages) older posts' links are left out. */
    List<Found> current(Tab t){
        List<Found> l; synchronized(t.videos){ l=new ArrayList<>(t.videos.values()); }
        if(t.freshAt>0){ List<Found> f=new ArrayList<>(); for(Found x:l) if(x.at>=t.freshAt-4000) f.add(x); if(!f.isEmpty()) l=f; }
        if(t.playSrc!=null&&t.playSrc.startsWith("http")) for(Found x:l) if(x.url.equals(t.playSrc)){ List<Found> one=new ArrayList<>(); one.add(x);
            for(Found y:l) if(y!=x&&("HLS".equals(y.type)||"DASH".equals(y.type))&&y.at>=x.at-4000) one.add(y); return one; }
        return l;
    }
    void videoSheet(Tab t,String pageTitle,String pic,double dur){
        if(pic!=null&&pic.startsWith("http")) t.pic=pic;
        List<Found> l=current(t);
        android.app.Dialog d=a.sheet(); LinearLayout col=(LinearLayout)d.findViewById(android.R.id.content).getTag();
        String[] name={cleanTitle(pageTitle.isEmpty()?(t.title==null?"Video":t.title):pageTitle)};
        LinearLayout top=a.hbox(); top.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout th=new FrameLayout(a); th.setBackground(a.round(MainActivity.SURF2,a.dp(10),0,0)); th.setClipToOutline(true); th.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        ImageView img=new ImageView(a); img.setScaleType(ImageView.ScaleType.CENTER_CROP); th.addView(img,new FrameLayout.LayoutParams(-1,-1));
        if(pic.startsWith("http")) a.loadImage(pic,img,200,R.drawable.ic_movie); else a.placeholder(img,R.drawable.ic_movie);
        if(dur>0){ int sec=(int)dur; TextView dt=a.text(sec>=3600?String.format(Locale.US,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60):String.format(Locale.US,"%d:%02d",sec/60,sec%60),11,Color.WHITE,true);
            dt.setPadding(a.dp(5),a.dp(1),a.dp(5),a.dp(1)); dt.setBackgroundColor(0xAA000000); th.addView(dt,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END)); }
        top.addView(th,new LinearLayout.LayoutParams(a.dp(120),a.dp(72)));
        TextView nt=a.text(name[0],17,MainActivity.TXT,true); nt.setMaxLines(3); nt.setEllipsize(TextUtils.TruncateAt.END); nt.setPadding(a.dp(14),0,0,0);
        top.addView(nt,new LinearLayout.LayoutParams(0,-2,1));
        col.addView(top);
        TextView info=a.text("Reading the qualities…",12,MainActivity.MUT,false); info.setPadding(a.dp(2),a.dp(12),0,a.dp(4)); col.addView(info);
        HorizontalScrollView hs=new HorizontalScrollView(a); hs.setHorizontalScrollBarEnabled(false); LinearLayout cards=a.hbox(); cards.setPadding(0,a.dp(8),0,a.dp(4)); hs.addView(cards);
        col.addView(hs,new LinearLayout.LayoutParams(-1,-2));
        final List<Row> rows=Collections.synchronizedList(new ArrayList<>());
        final Row[] chosen={null};
        Runnable[] redraw=new Runnable[1];
        redraw[0]=()->{
            if(!d.isShowing()) return;
            List<Row> rs; synchronized(rows){ rs=new ArrayList<>(rows); }
            rs.removeIf(r->r.size>=0&&r.size<300_000&&!r.est);
            boolean good=false; for(Row r:rs) if(r.size>0||r.h>0) good=true;
            if(good) rs.removeIf(r->r.size==-2&&r.h==0);
            java.util.Set<String> known=new java.util.HashSet<>(); for(Row r:rs) if(r.h>0) known.add(r.url.split("\\?")[0]);
            rs.removeIf(r->r.h==0&&known.contains(r.url.split("\\?")[0]));
            // one card per resolution: keep the biggest file of each
            LinkedHashMap<String,Row> by=new LinkedHashMap<>();
            rs.sort((x,y)->x.h!=y.h?Integer.compare(y.h,x.h):Long.compare(y.size,x.size));
            for(Row r:rs){ String k=r.h>0?String.valueOf(r.h):r.label+r.url; if(!by.containsKey(k)) by.put(k,r); }
            List<Row> show=new ArrayList<>(by.values());
            if(chosen[0]==null||!show.contains(chosen[0])) chosen[0]=show.isEmpty()?null:show.get(0);
            info.setText(show.isEmpty()?"Reading the qualities…":show.size()==1?"The source has only this quality":"Choose a quality");
            cards.removeAllViews();
            int cw=(a.getResources().getDisplayMetrics().widthPixels-a.dp(32)-a.dp(20))/3;
            for(Row r:show){
                boolean on=r==chosen[0];
                FrameLayout cardF=new FrameLayout(a);
                LinearLayout c=a.vbox(); c.setGravity(Gravity.CENTER); c.setBackground(a.round(MainActivity.SURF,a.dp(12),on?MainActivity.GOLD:MainActivity.LINE,on?2:1)); c.setPadding(a.dp(6),a.dp(12),a.dp(6),a.dp(12));
                TextView q=a.text(r.h>0?Probe.label(r.h):(r.label==null?"Original":r.label),17,MainActivity.TXT,true); q.setGravity(Gravity.CENTER); c.addView(q,new LinearLayout.LayoutParams(-1,-2));
                TextView sz=a.text(r.size>0?(r.est?"≈ ":"")+Core.formatFileSize(r.size):r.size==-1?"Reading…":"Size unknown",12,MainActivity.MUT,false); sz.setGravity(Gravity.CENTER); sz.setPadding(0,a.dp(4),0,0); c.addView(sz,new LinearLayout.LayoutParams(-1,-2));
                FrameLayout.LayoutParams clp=new FrameLayout.LayoutParams(-1,-2); clp.setMargins(0,a.dp(8),a.dp(8),0); cardF.addView(c,clp);
                if(on){ ImageView ck=new ImageView(a); ck.setImageResource(R.drawable.ic_check); ck.setColorFilter(0xFF111111); ck.setPadding(a.dp(4),a.dp(4),a.dp(4),a.dp(4)); ck.setBackground(a.round(MainActivity.GOLD,a.dp(11),0,0));
                    cardF.addView(ck,new FrameLayout.LayoutParams(a.dp(22),a.dp(22),Gravity.TOP|Gravity.END)); }
                cardF.setOnClickListener(v->{ chosen[0]=r; redraw[0].run(); });
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(cw,-2); lp.rightMargin=a.dp(6); cards.addView(cardF,lp);
            }
        };
        // actions: Close / Rename / Play / Download
        LinearLayout acts=a.hbox(); acts.setPadding(0,a.dp(14),0,a.dp(4));
        Object[][] ac={{R.drawable.ic_close,"Close"},{R.drawable.ic_list,"Rename"},{R.drawable.ic_heart_border,"Favorite"},{R.drawable.ic_play,"Play"},{R.drawable.ic_download,"Download"}};
        for(Object[] x:ac){
            LinearLayout b=a.vbox(); b.setGravity(Gravity.CENTER); b.setBackground(a.ripple()); b.setPadding(0,a.dp(6),0,a.dp(6));
            ImageView iv=new ImageView(a); iv.setImageResource((Integer)x[0]); iv.setColorFilter("Download".equals(x[1])?MainActivity.GOLD:MainActivity.TXT); b.addView(iv,new LinearLayout.LayoutParams(a.dp(26),a.dp(26)));
            TextView tv=a.text((String)x[1],12,MainActivity.TXT,false); tv.setGravity(Gravity.CENTER); tv.setPadding(0,a.dp(5),0,0); b.addView(tv,new LinearLayout.LayoutParams(-2,-2));
            String key=(String)x[1];
            b.setOnClickListener(v->{
                if(key.equals("Close")) d.dismiss();
                else if(key.equals("Favorite")){ Row r=chosen[0]; if(r==null){ a.toast("Wait a moment: reading the qualities"); return; } toggleFav(name[0],r.url,r.f,pic); iv.setImageResource(isFavVideo(store,r.url)?R.drawable.ic_heart:R.drawable.ic_heart_border); }
                else if(key.equals("Rename")){ EditText e=new EditText(a); e.setText(name[0]); e.setTextColor(MainActivity.TXT); e.setSingleLine();
                    a.dialog().setTitle("Rename").setView(a.wrap(e)).setPositiveButton("OK",(d2,w2)->{ String n=e.getText().toString().trim(); if(!n.isEmpty()){ name[0]=n; nt.setText(n); } }).setNegativeButton("Cancel",null).show(); }
                else { Row r=chosen[0]; if(r==null){ a.toast("Wait a moment: reading the qualities"); return; } d.dismiss();
                    if(key.equals("Play")) play(r.url,r.f);
                    else { String full=name[0]+(r.h>0?" "+r.h+"p":"");
                        if("HLS".equals(r.f.type)||"DASH".equals(r.f.type)){ if(pic.startsWith("http")) t.pic=pic; pageVideo(full,r.f,r.h); }
                        else { Downloads.get(a).enqueue(full,"movie",r.url,r.f.ua,"","Browser","br:"+r.url,pic.startsWith("http")?pic:"",r.size>0&&!r.est?r.size:0,r.f.page);
                            a.toast("Downloading "+full+". Watch it in Downloads while it saves."); } } }
            });
            acts.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        }
        col.addView(acts);
        TextView other=a.text("Not the right video? Save it with yt-dlp from the page link",12,MainActivity.GOLD,true); other.setPadding(a.dp(4),a.dp(10),a.dp(4),a.dp(2));
        other.setOnClickListener(v->{ d.dismiss(); pageLink(name[0]); }); col.addView(other);
        d.show();
        new Thread(()->{
            for(Found f:l){
                if("HLS".equals(f.type)){
                    List<Probe.Q> v=Probe.hls(f.url,f.page,f.ua,dur);
                    boolean master=v.size()>1||(v.size()==1&&v.get(0).h>0);
                    for(Probe.Q q:v){ Row r=new Row(); r.url=q.url; r.f=f; r.h=q.h; r.size=q.size>0?q.size:-2; r.est=q.est;
                        if(r.h==0&&!master){ r.h=guessH(f.url); if(r.h==0&&(t.playSrc.startsWith("blob")||f.url.equals(t.playSrc))&&l.size()<=2) r.h=t.playH; }
                        if(!master){ String p=f.url.split("\\?")[0]; boolean dup=false; synchronized(rows){ for(Row o:rows) if(o.url.split("\\?")[0].equals(p)) dup=true; } if(dup) continue; }
                        if(r.h==0) r.label="Original"; rows.add(r); }
                    if(v.isEmpty()){ Row r=new Row(); r.url=f.url; r.f=f; r.h=f.url.equals(t.playSrc)?t.playH:0; r.label="Original"; r.size=-2; rows.add(r); }
                } else {
                    Row r=new Row(); r.url=f.url; r.f=f; r.label=f.label.isEmpty()?f.type:f.label; r.h=f.h>0?f.h:guessH(f.url); rows.add(r);
                    a.ui.post(redraw[0]);
                    long sz=Probe.size(f.url,f.page,f.ua); r.size=sz>0?sz:-2;
                    if(r.h==0) r.h=f.url.equals(t.playSrc)&&t.playH>0?t.playH:Probe.height(f.url,f.page,f.ua);
                }
                a.ui.post(redraw[0]);
            }
            a.ui.post(()->{ if(rows.isEmpty()) info.setText("No video found on this page yet: let it play for a moment"); });
        },"qualities").start();
    }
    static String cleanTitle(String n){
        if(n==null) n="";
        n=n.replaceAll("(?i)\\s*[-|–•]\\s*(YouTube|Facebook|Instagram|Dailymotion|Vimeo|X|Twitter|TikTok|Reddit)\\s*$","").replaceAll("^\\(\\d+\\)\\s*","")
           .replaceAll("[\\\\/:*?\"<>|]"," ").replaceAll("\\s{2,}"," ").trim();
        return n.isEmpty()?"Video":n;
    }
    static int guessH(String u){ java.util.regex.Matcher m=java.util.regex.Pattern.compile("(?i)(?:[_/\\-.]|^)(2160|1440|1080|720|540|480|360|240)p?(?:[_/\\-.]|$)").matcher(u); return m.find()?Integer.parseInt(m.group(1)):0; }
    void probe(Row r,Runnable redraw){
        Downloads.get(a).probeSize(r.url,r.f.ua,(bytes,est)->{ r.size=bytes>0?bytes:-2; r.est=est; a.ui.post(redraw); });
    }
    void play(String u,Found f){
        addVideo("br_vrecent",cur==null?"Video":cleanTitle(cur.title),u,f,cur==null?"":cur.pic,60);
        Intent in=new Intent(a,PlayerActivity.class);
        in.putExtra("url",u); in.putExtra("title",cur==null?"Video":cur.title); in.putExtra("kind","movie"); in.putExtra("key","br:"+u);
        in.putExtra("streamId",""); in.putExtra("logo",""); in.putExtra("noMini",true);
        if(f.ua!=null) in.putExtra("userAgent",f.ua);
        if(f.page!=null) in.putExtra("referer",f.page);
        if(f.cookie!=null) in.putExtra("cookie",f.cookie);
        if("HLS".equals(f.type)) in.putExtra("mime","hls");
        try{ a.startActivity(in); }catch(Throwable t){ a.toast("Video could not start"); }
    }
    /** Browser videos for Downloads → Recent / Favorites: name, link, page, user agent, picture, time. */
    void addVideo(String key,String title,String u,Found f,String pic,int max){
        try{ JSONArray j=new JSONArray(store.getSecret(key,"[]")), o=new JSONArray();
            o.put(new JSONObject().put("t",title).put("u",u).put("p",f.page==null?"":f.page).put("ua",f.ua==null?"":f.ua).put("type",f.type).put("pic",pic==null?"":pic).put("at",System.currentTimeMillis()));
            for(int i=0;i<j.length()&&o.length()<max;i++){ JSONObject x=j.getJSONObject(i); if(!x.optString("u").equals(u)) o.put(x); }
            store.putSecret(key,o.toString()); }catch(Throwable ignored){}
    }
    static boolean isFavVideo(Core.Store st,String u){ try{ JSONArray j=new JSONArray(st.getSecret("br_vfav","[]")); for(int i=0;i<j.length();i++) if(j.getJSONObject(i).optString("u").equals(u)) return true; }catch(Throwable ignored){} return false; }
    static void removeVideo(Core.Store st,String key,String u){ try{ JSONArray j=new JSONArray(st.getSecret(key,"[]")),o=new JSONArray(); for(int i=0;i<j.length();i++){ JSONObject x=j.getJSONObject(i); if(!x.optString("u").equals(u)) o.put(x); } st.putSecret(key,o.toString()); }catch(Throwable ignored){} }
    void toggleFav(String title,String u,Found f,String pic){
        if(isFavVideo(store,u)){ removeVideo(store,"br_vfav",u); a.toast("Removed from Favorites"); }
        else { addVideo("br_vfav",title,u,f,pic,500); a.toast("Added to Favorites (Downloads → Favorites)"); }
    }
    /** HLS / DASH page videos: yt-dlp with the page's headers, picture and sound joined into one MP4 (no broken .ts files). */
    void pageVideo(String name,Found f,int h){
        Ytdl.Job j=new Ytdl.Job(); j.id="B"+System.currentTimeMillis(); j.url=f.url; j.mode="HLS".equals(f.type)?"hls":"page"; j.title=name; j.name=name; j.height=h;
        j.pic=cur!=null&&cur.pic!=null?cur.pic:"";
        j.referer=f.page==null?"":f.page; j.ua=f.ua==null?uaOf(cur):f.ua;
        try{ String ck=CookieManager.getInstance().getCookie(f.url); j.cookie=ck==null?"":ck; }catch(Throwable ignored){}
        Ytdl.load(a); synchronized(Ytdl.jobs){ Ytdl.jobs.add(0,j); } Ytdl.changed(a);
        new Thread(()->Ytdl.start(a.getApplicationContext(),j),"page-video").start();
        a.toast("Downloading "+name+" as MP4. See Downloads.");
    }
    /** yt-dlp straight from the page address, with the page's cookies: works on the many sites it knows. */
    void pageLink(String name){
        if(cur==null||cur.home||cur.url==null||!cur.url.startsWith("http")){ a.toast("Open a page first"); return; }
        String[] labels={"Video · best","Video · 720p","Video · 480p","Sound only (MP3)"}; String[] modes={"best","720","480","audio"};
        final String page=cur.url, nm=name==null||name.isEmpty()?cleanTitle(cur.title):name, pic=cur.pic==null?"":cur.pic;
        a.dialog().setTitle("Save from the page link").setItems(labels,(dd,w)->{
            Ytdl.Job j=new Ytdl.Job(); j.id="P"+System.currentTimeMillis(); j.url=page; j.mode=modes[w]; j.title=nm; j.name=nm; j.pic=pic; j.referer=page; j.ua=uaOf(cur);
            try{ String ck=CookieManager.getInstance().getCookie(page); j.cookie=ck==null?"":ck; }catch(Throwable ignored){}
            Ytdl.load(a); synchronized(Ytdl.jobs){ Ytdl.jobs.add(0,j); } Ytdl.changed(a);
            new Thread(()->Ytdl.start(a.getApplicationContext(),j),"page-link").start();
            a.toast("Saving "+nm+". See Downloads.");
        }).show();
    }
    void download(Found f){
        if("HLS".equals(f.type)||"DASH".equals(f.type)){ pageVideo(cleanTitle(cur==null?"Video":cur.title),f,0); return; }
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
        for(String h:store.pref("br_myblock","").split(",")) if(!h.trim().isEmpty()) ads.add(h.trim().toLowerCase(Locale.US));
        new Thread(()->{ try{ if(!AdFilter.loaded) AdFilter.load(a,store); AdFilter.update(a,store,false); }catch(Throwable ignored){} },"adfilters").start();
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
    static final long DAY=86_400_000L;
    static final String[] KEEP_N={"Don't keep","1 day","1 week","1 month","6 months","1 year","Forever"};
    static final long[] KEEP_MS={0,DAY,7*DAY,30*DAY,182*DAY,365*DAY,Long.MAX_VALUE};
    JSONArray hist(){ try{ return new JSONArray(store.getSecret("br_hist2","[]")); }catch(Throwable e){ return new JSONArray(); } }
    void saveHist(JSONArray j){ store.putSecret("br_hist2",j.toString()); }
    void addHistory(String title,String u){ saver.execute(()->addHistoryNow(title,u)); }
    void addHistoryNow(String title,String u){
        if(u==null||!u.startsWith("http")) return;
        int keep=Integer.parseInt(store.pref("br_hkeep","6")); if(keep==0) return;
        try{ long now=System.currentTimeMillis(); JSONArray j=hist(), o=new JSONArray();
            o.put(new JSONObject().put("t",title==null?"":title).put("u",u).put("at",now));
            for(int i=0;i<j.length()&&o.length()<2000;i++){ JSONObject x=j.getJSONObject(i); if(x.optString("u").equals(u)) continue; if(now-x.optLong("at")>KEEP_MS[keep]) continue; o.put(x); }
            saveHist(o); }catch(Throwable ignored){}
    }
    String histSearch="";
    /** Soul-style history page: search, days as headers (Today, Yesterday, date), favicon + title + site · time, × to delete,
     *  hold for more; menu: how long to keep, clear all. */
    void showHistory(){
        histOpen=true; tabsOpen=false; dlFab.setVisibility(View.GONE); if(strip!=null) strip.setVisibility(View.GONE); topRow.setVisibility(View.GONE);
        clearPage();
        LinearLayout col=a.vbox(); col.setBackgroundColor(MainActivity.BG);
        LinearLayout head=a.hbox(); head.setGravity(Gravity.CENTER_VERTICAL); head.setPadding(a.dp(4),a.dp(6),a.dp(4),a.dp(4));
        head.addView(a.iconBtn(R.drawable.ic_back,"Back",v->closeHistory()));
        TextView ht=a.text("History",17,MainActivity.TXT,true); ht.setPadding(a.dp(6),0,0,0); head.addView(ht,new LinearLayout.LayoutParams(0,-2,1));
        head.addView(a.iconBtn(R.drawable.ic_more,"More",v->{
            int keep=Integer.parseInt(store.pref("br_hkeep","6"));
            a.dialog().setItems(new String[]{"Keep history: "+KEEP_N[keep],"Clear all history"},(d,w)->{
                if(w==0) a.dialog().setTitle("Keep history for").setSingleChoiceItems(KEEP_N,keep,(d2,k)->{ store.setPref("br_hkeep",String.valueOf(k)); d2.dismiss();
                    if(k==0) saveHist(new JSONArray()); else { try{ long now=System.currentTimeMillis(); JSONArray j=hist(),o=new JSONArray(); for(int i=0;i<j.length();i++){ JSONObject x=j.getJSONObject(i); if(now-x.optLong("at")<=KEEP_MS[k]) o.put(x); } saveHist(o); }catch(Throwable ignored){} }
                    showHistory(); }).show();
                else a.confirm("Clear all history?",()->{ saveHist(new JSONArray()); store.putSecret("br_hist","[]"); showHistory(); });
            }).show(); }));
        col.addView(head);
        EditText search=a.searchBox("Search history"); search.setText(histSearch);
        LinearLayout.LayoutParams sl=new LinearLayout.LayoutParams(-1,a.dp(40)); sl.setMargins(a.dp(12),0,a.dp(12),a.dp(6)); col.addView(search,sl);
        ScrollView sv=new ScrollView(a); LinearLayout list=a.vbox(); list.setPadding(a.dp(8),0,a.dp(8),a.dp(16)); sv.addView(list);
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        Runnable fill=()->{
            list.removeAllViews();
            JSONArray j=hist(); String q=histSearch.trim().toLowerCase(Locale.US); String lastDay=""; int shown=0;
            java.util.Calendar today=java.util.Calendar.getInstance(); today.set(java.util.Calendar.HOUR_OF_DAY,0); today.set(java.util.Calendar.MINUTE,0); today.set(java.util.Calendar.SECOND,0);
            long t0=today.getTimeInMillis();
            for(int i=0;i<j.length()&&shown<500;i++){
                JSONObject x=j.optJSONObject(i); if(x==null) continue;
                String ti=x.optString("t"), u=x.optString("u"); long at=x.optLong("at");
                if(!q.isEmpty()&&!(ti+" "+u).toLowerCase(Locale.US).contains(q)) continue;
                String day=at>=t0?"Today":at>=t0-DAY?"Yesterday":new java.text.SimpleDateFormat("EEEE, d MMM yyyy",Locale.US).format(new java.util.Date(at));
                if(!day.equals(lastDay)){ lastDay=day; TextView dh=a.text(day,13,MainActivity.GOLD,true); dh.setPadding(a.dp(8),a.dp(shown==0?4:14),0,a.dp(6)); list.addView(dh); }
                shown++;
                LinearLayout r=a.hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(a.dp(8),a.dp(6),0,a.dp(6)); r.setBackground(a.ripple());
                ImageView fi=new ImageView(a); String host=Uri.parse(u).getHost();
                FrameLayout fb=new FrameLayout(a); fb.setBackground(a.round(MainActivity.SURF,a.dp(10),0,0)); fi.setPadding(a.dp(8),a.dp(8),a.dp(8),a.dp(8)); fb.addView(fi);
                if(host!=null) a.loadImage("https://www.google.com/s2/favicons?sz=64&domain="+host,fi,32,R.drawable.ic_l_globe);
                r.addView(fb,new LinearLayout.LayoutParams(a.dp(38),a.dp(38)));
                LinearLayout tx=a.vbox(); tx.setPadding(a.dp(12),0,a.dp(4),0);
                TextView t1=a.text(ti.isEmpty()?u:ti,14,MainActivity.TXT,false); t1.setSingleLine(); t1.setEllipsize(TextUtils.TruncateAt.END); tx.addView(t1);
                TextView t2=a.text((host==null?u:host.replaceFirst("^www\\.",""))+" · "+new java.text.SimpleDateFormat("HH:mm",Locale.US).format(new java.util.Date(at)),12,MainActivity.MUT,false); t2.setSingleLine(); t2.setEllipsize(TextUtils.TruncateAt.END); tx.addView(t2);
                r.addView(tx,new LinearLayout.LayoutParams(0,-2,1));
                ImageView del=a.iconBtn(R.drawable.ic_close,"Delete",v->{ deleteHist(u); histFill.run(); }); del.setPadding(a.dp(12),a.dp(12),a.dp(12),a.dp(12));
                r.addView(del,new LinearLayout.LayoutParams(a.dp(44),a.dp(44)));
                r.setOnClickListener(v->{ closeHistory(); go(u); });
                r.setOnLongClickListener(v->{ a.dialog().setTitle(ti.isEmpty()?host:ti).setItems(new String[]{"Open in new tab","Open in background tab","Copy link","Share link","Delete"},(d,w)->{
                    if(w==0){ closeHistory(); newTab(u); } else if(w==1){ Tab keep2=cur; newTab(u); select(keep2); showHistory(); a.toast("Opened in a new tab"); }
                    else if(w==2) copy(u); else if(w==3) share(u); else { deleteHist(u); histFill.run(); } }).show(); return true; });
                list.addView(r);
            }
            if(shown==0){ TextView e=a.text(q.isEmpty()?"No history yet":"Nothing found",14,MUTC(),false); e.setGravity(Gravity.CENTER); e.setPadding(0,a.dp(60),0,0); list.addView(e,new LinearLayout.LayoutParams(-1,-2)); }
        };
        histFill=fill; col.setAlpha(0f); col.animate().alpha(1f).setDuration(160).start();
        search.addTextChangedListener(new android.text.TextWatcher(){ public void beforeTextChanged(CharSequence x,int b1,int c,int d){} public void onTextChanged(CharSequence x,int b1,int c,int d){}
            public void afterTextChanged(android.text.Editable e){ histSearch=e.toString(); fill.run(); } });
        fill.run();
        pageBox.addView(col,0,new FrameLayout.LayoutParams(-1,-1));
    }
    Runnable histFill=()->{};
    static int MUTC(){ return MainActivity.MUT; }
    void deleteHist(String u){ try{ JSONArray j=hist(),o=new JSONArray(); for(int i=0;i<j.length();i++){ JSONObject x=j.getJSONObject(i); if(!x.optString("u").equals(u)) o.put(x); } saveHist(o); }catch(Throwable ignored){} }
    void closeHistory(){ histOpen=false; histSearch=""; topRow.setVisibility(View.VISIBLE); if(cur!=null) select(cur); updateStrip(); }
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
            {R.drawable.ic_history,"History",(Runnable)()->showHistory()},
            {R.drawable.ic_download,"Save video",(Runnable)()->pageLink(cur==null?"":cleanTitle(cur.title))},
            {R.drawable.ic_bookmark,"Bookmarks",(Runnable)()->showList("Bookmarks","br_bm")},
            {R.drawable.ic_download,"Downloads",(Runnable)()->a.go("downloads")},
            {R.drawable.ic_l_shield,"Ad blocker · "+(adblock()?"On":"Off"),(Runnable)()->{ store.setPref("br_adblock",adblock()?"Off":"On"); a.toast("Ad blocker "+(adblock()?"on":"off")); if(cur!=null&&!cur.home) cur.web.reload(); }},
            {R.drawable.ic_l_shield,"Ad filters",(Runnable)this::showFilters},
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
    /** Filter lists (EasyList, uBlock, AdGuard…): on / off, add your own, update now. */
    void showFilters(){
        List<AdFilter.List1> ls=AdFilter.lists(store);
        String[] names=new String[ls.size()]; boolean[] on=new boolean[ls.size()];
        for(int i=0;i<names.length;i++){ AdFilter.List1 l=ls.get(i); names[i]=l.name+(l.rules>0?"  ·  "+l.rules:"")+(l.err.isEmpty()?"":"  ·  failed"); on[i]=l.on; }
        a.dialog().setTitle("Ad filters · "+AdFilter.block.size()+" hosts").setMultiChoiceItems(names,on,(d,w,c)->on[w]=c)
            .setPositiveButton("Save & update",(d,w)->{ for(int i=0;i<on.length;i++) ls.get(i).on=on[i]; AdFilter.save(store,ls); updateFilters(true); })
            .setNeutralButton("Add list",(d,w)->{
                EditText e=new EditText(a); e.setHint("https://…/filters.txt"); e.setTextColor(MainActivity.TXT); e.setHintTextColor(MainActivity.MUT); e.setSingleLine();
                a.dialog().setTitle("Add a filter list").setView(a.wrap(e)).setPositiveButton("Add",(d2,w2)->{
                    String u=e.getText().toString().trim(); if(!u.startsWith("http")){ a.toast("Enter a link"); return; }
                    List<AdFilter.List1> l2=AdFilter.lists(store); AdFilter.List1 n=new AdFilter.List1(); n.url=u; n.on=true; n.name=Uri.parse(u).getHost(); l2.add(n); AdFilter.save(store,l2); updateFilters(true);
                }).setNegativeButton("Cancel",null).show(); })
            .setNegativeButton("Close",null).show();
    }
    void updateFilters(boolean force){
        a.toast("Updating ad filters in the background…");
        new Thread(()->{ String m=AdFilter.update(a,store,force); a.ui.post(()->{ a.toast(m); if(cur!=null&&!cur.home) cur.web.reload(); }); },"adfilters").start();
    }
    void findInPage(){
        if(cur==null||cur.home) return;
        EditText e=new EditText(a); e.setHint("Find in page"); e.setTextColor(MainActivity.TXT); e.setHintTextColor(MainActivity.MUT); e.setSingleLine();
        a.dialog().setTitle("Find in page").setView(a.wrap(e)).setPositiveButton("Find",(d,w)->cur.web.findAllAsync(e.getText().toString()))
            .setNeutralButton("Next",(d,w)->{ cur.web.findAllAsync(e.getText().toString()); cur.web.findNext(true); })
            .setNegativeButton("Close",(d,w)->cur.web.clearMatches()).show();
    }
    void pause(){ for(Tab t:tabs) try{ t.web.onPause(); }catch(Throwable ignored){} }
    void resume(){ if(cur!=null&&!cur.home) try{ cur.web.onResume(); }catch(Throwable ignored){} } // only the open tab runs; the others stay asleep
}
