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
    LinearLayout root; FrameLayout pageBox; EditText url; ProgressBar bar; TextView tabCount, dlBadge, fabInfo; View dlFab;
    String groupFilter=null; boolean tabsOpen=false;
    HorizontalScrollView strip; LinearLayout stripRow;
    final List<Tab> tabs=new ArrayList<>(); Tab cur;
    View fullView; WebChromeClient.CustomViewCallback fullCb;

    static class Found { String url, type, page, ua, cookie; long at; }
    class Tab {
        WebView web; String title="New tab", url="", group=""; Bitmap shot; boolean home=true;
        String playSrc=""; int playH=0; String sizeLabel=""; String sizeFor=""; String pending;
        float tx,ty;
        final LinkedHashMap<String,Found> videos=new LinkedHashMap<>();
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
        strip=new HorizontalScrollView(a); strip.setHorizontalScrollBarEnabled(false); strip.setBackgroundColor(MainActivity.SURF); strip.setVisibility(View.GONE);
        stripRow=a.hbox(); stripRow.setGravity(Gravity.CENTER_VERTICAL); stripRow.setPadding(a.dp(6),a.dp(6),a.dp(6),a.dp(6)); strip.addView(stripRow);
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
        Tab t=make();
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
        w.setDownloadListener((u,ua,cd,mime,len)->{
            String name=URLUtil.guessFileName(u,cd,mime);
            String kind=mime!=null&&mime.startsWith("video")?"movie":"file";
            Downloads.get(a).enqueue(name,kind,u,ua,"","Browser","br:"+u,"",len>0?len:0,t.url);
            a.toast("Downloading "+name);
        });
        return t;
    }
    /** Tabs survive closing the app: address, title, group, and which one was open. */
    void saveTabs(){
        try{ JSONArray j=new JSONArray(); for(Tab t:tabs){ String u=t.pending!=null?t.pending:(t.home?"":t.url); j.put(new JSONObject().put("u",u).put("t",t.title).put("g",t.group)); }
            JSONObject o=new JSONObject().put("tabs",j).put("cur",Math.max(0,tabs.indexOf(cur))); store.putSecret("br_tabs",o.toString()); }catch(Throwable ignored){}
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
        if(cur!=null&&cur!=t) shot(cur);
        cur=t;
        if(t.pending!=null){ String p=t.pending; t.pending=null; t.home=false; t.web.loadUrl(p); }
        if(t.home) showHome(); else showPage();
        tabCount.setText(String.valueOf(tabs.size()));
        url.setText(t.home?"":t.url); updateFab(); updateStrip();
    }
    /** Chrome-like bar along the bottom with the tabs of this group: tap to switch, × to close, + adds a tab to the group. */
    void updateStrip(){
        if(strip==null) return;
        if(cur==null||cur.group.isEmpty()||tabsOpen){ strip.setVisibility(View.GONE); return; }
        strip.setVisibility(View.VISIBLE); stripRow.removeAllViews();
        TextView gn=a.text(cur.group,12,MainActivity.GOLD,true); gn.setPadding(a.dp(6),0,a.dp(8),0); stripRow.addView(gn);
        for(Tab t:tabs){ if(!cur.group.equals(t.group)) continue;
            LinearLayout p=a.hbox(); p.setGravity(Gravity.CENTER_VERTICAL); p.setPadding(a.dp(10),0,a.dp(2),0);
            p.setBackground(a.round(t==cur?MainActivity.SURF2:MainActivity.BG,a.dp(16),t==cur?MainActivity.GOLD:MainActivity.LINE,1));
            TextView tt=a.text(t.home?"Home":(t.title==null||t.title.isEmpty()?t.url:t.title),12,MainActivity.TXT,t==cur); tt.setSingleLine(); tt.setEllipsize(TextUtils.TruncateAt.END); tt.setMaxWidth(a.dp(130));
            p.addView(tt);
            ImageView x=new ImageView(a); x.setImageResource(R.drawable.ic_close); x.setColorFilter(MainActivity.MUT); x.setPadding(a.dp(7),a.dp(7),a.dp(7),a.dp(7));
            x.setOnClickListener(v->{ close(t); updateStrip(); }); p.addView(x,new LinearLayout.LayoutParams(a.dp(28),a.dp(28)));
            p.setOnClickListener(v->select(t));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,a.dp(32)); lp.rightMargin=a.dp(6); stripRow.addView(p,lp);
        }
        ImageView add=new ImageView(a); add.setImageResource(R.drawable.ic_add); add.setColorFilter(MainActivity.TXT); add.setPadding(a.dp(8),a.dp(8),a.dp(8),a.dp(8));
        add.setOnClickListener(v->{ String g=cur.group; Tab n=newTab(null); n.group=g; updateStrip(); saveTabs(); });
        stripRow.addView(add,new LinearLayout.LayoutParams(a.dp(32),a.dp(32)));
    }
    void close(Tab t){
        int i=tabs.indexOf(t); tabs.remove(t); a.ui.post(this::saveTabs);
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

    /** Chrome-style tab grid inside the browser (no full-screen window): a picture of each page, its title, × to close;
     *  groups along the bottom (All, your groups, + Group); hold a tab to move it to a group. */
    void showTabs(){
        if(cur!=null) shot(cur);
        tabsOpen=true; dlFab.setVisibility(View.GONE); if(strip!=null) strip.setVisibility(View.GONE);
        clearPage();
        LinearLayout col=a.vbox(); col.setBackgroundColor(MainActivity.BG);
        LinearLayout head=a.hbox(); head.setGravity(Gravity.CENTER_VERTICAL); head.setPadding(a.dp(8),0,a.dp(4),0);
        List<Tab> shown=new ArrayList<>(); for(Tab t:tabs) if(groupFilter==null||groupFilter.equals(t.group)) shown.add(t);
        TextView ht=a.text(shown.size()+(shown.size()==1?" tab":" tabs")+(groupFilter==null?"":" · "+groupFilter),17,MainActivity.TXT,true); ht.setPadding(a.dp(8),0,0,0);
        head.addView(ht,new LinearLayout.LayoutParams(0,-2,1));
        head.addView(a.iconBtn(R.drawable.ic_delete,"Close all shown",v->{ for(Tab t:shown) closeQuiet(t); if(tabs.isEmpty()) newTab(null); showTabs(); }));
        head.addView(a.iconBtn(R.drawable.ic_add,"New tab",v->{ closeTabs(); Tab n=newTab(null); if(groupFilter!=null) n.group=groupFilter; }));
        head.addView(a.iconBtn(R.drawable.ic_close,"Done",v->closeTabs()));
        col.addView(head,new LinearLayout.LayoutParams(-1,a.dp(52)));
        ScrollView sv=new ScrollView(a); GridLayout g=new GridLayout(a); g.setColumnCount(2); g.setPadding(a.dp(8),0,a.dp(8),a.dp(12)); sv.addView(g);
        int cw=(a.getResources().getDisplayMetrics().widthPixels-a.dp(16))/2;
        for(Tab t:shown){
            LinearLayout card=a.vbox(); card.setPadding(a.dp(2),a.dp(2),a.dp(2),a.dp(2));
            card.setBackground(a.round(MainActivity.SURF,a.dp(14),t==cur?MainActivity.GOLD:MainActivity.LINE,t==cur?2:1));
            LinearLayout tl=a.hbox(); tl.setGravity(Gravity.CENTER_VERTICAL); tl.setPadding(a.dp(10),0,0,0);
            TextView tt=a.text(t.home?"Home":t.title,13,MainActivity.TXT,true); tt.setSingleLine(); tt.setEllipsize(TextUtils.TruncateAt.END);
            tl.addView(tt,new LinearLayout.LayoutParams(0,-2,1));
            ImageView x=a.iconBtn(R.drawable.ic_close,"Close tab",v->{ closeQuiet(t); if(tabs.isEmpty()) newTab(null); showTabs(); }); x.setPadding(a.dp(11),a.dp(11),a.dp(11),a.dp(11));
            tl.addView(x,new LinearLayout.LayoutParams(a.dp(38),a.dp(38)));
            card.addView(tl);
            FrameLayout pic=new FrameLayout(a); pic.setBackground(a.round(MainActivity.SURF2,a.dp(12),0,0)); pic.setClipToOutline(true); pic.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
            ImageView sh=new ImageView(a); sh.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if(t.shot!=null&&!t.home) sh.setImageBitmap(t.shot); else { sh.setImageResource(R.drawable.ic_home); sh.setScaleType(ImageView.ScaleType.CENTER); sh.setColorFilter(MainActivity.MUT); }
            pic.addView(sh,new FrameLayout.LayoutParams(-1,-1));
            if(!t.group.isEmpty()){ TextView gb=a.text(t.group,10,0xFF111111,true); gb.setPadding(a.dp(6),a.dp(2),a.dp(6),a.dp(2)); gb.setBackground(a.round(MainActivity.GOLD,a.dp(6),0,0));
                FrameLayout.LayoutParams gl=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.START); gl.setMargins(a.dp(6),0,0,a.dp(6)); pic.addView(gb,gl); }
            card.addView(pic,new LinearLayout.LayoutParams(-1,(int)(cw*1.2f)));
            card.setOnClickListener(v->{ closeTabs(); select(t); });
            card.setOnLongClickListener(v->{ moveToGroup(t); return true; });
            GridLayout.LayoutParams lp=new GridLayout.LayoutParams(); lp.width=cw-a.dp(12); lp.setMargins(a.dp(6),a.dp(6),a.dp(6),a.dp(6));
            g.addView(card,lp);
        }
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        // groups along the bottom
        HorizontalScrollView gs=new HorizontalScrollView(a); gs.setHorizontalScrollBarEnabled(false); gs.setBackgroundColor(MainActivity.SURF);
        LinearLayout chips=a.hbox(); chips.setPadding(a.dp(10),a.dp(8),a.dp(10),a.dp(8)); gs.addView(chips);
        List<String> groups=groups();
        addChip(chips,"All · "+tabs.size(),groupFilter==null,v->{ groupFilter=null; showTabs(); });
        for(String gname:groups){ int n=0; for(Tab t:tabs) if(gname.equals(t.group)) n++;
            final String gn=gname; addChip(chips,gname+" · "+n,gname.equals(groupFilter),v->{ groupFilter=gn; showTabs(); }); }
        addChip(chips,"+ Group",false,v->newGroup(null));
        col.addView(gs,new LinearLayout.LayoutParams(-1,-2));
        pageBox.addView(col,0,new FrameLayout.LayoutParams(-1,-1));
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
            groupFilter=n; showTabs(); }).setNegativeButton("Cancel",null).show();
    }
    void moveToGroup(Tab t){
        List<String> g=groups(); List<String> opts=new ArrayList<>(); opts.add("+ New group"); if(!t.group.isEmpty()) opts.add("Remove from group \""+t.group+"\""); opts.addAll(g);
        a.dialog().setTitle("Move tab to group").setItems(opts.toArray(new String[0]),(d,w)->{
            String o=opts.get(w);
            if(w==0) newGroup(t); else if(o.startsWith("Remove from group")){ t.group=""; showTabs(); } else { t.group=o; showTabs(); } saveTabs(); }).show();
    }
    Tab newTabQuiet(){ Tab keep=cur; Tab n=newTab(null); if(keep!=null) cur=keep; return n; }
    void closeQuiet(Tab t){
        tabs.remove(t); a.ui.post(this::saveTabs); try{ t.web.stopLoading(); t.web.destroy(); }catch(Throwable ignored){}
        if(cur==t) cur=tabs.isEmpty()?null:tabs.get(0);
        tabCount.setText(String.valueOf(tabs.size()));
    }
    void closeTabs(){ tabsOpen=false; if(cur!=null) select(cur); updateStrip(); }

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
    /** Hold on a link, a picture or a video (like Soul): one sheet with the address on top and Link / Image / Video tabs. */
    boolean longPress(Tab t){
        WebView.HitTestResult h=t.web.getHitTestResult(); String extra=h==null?null:h.getExtra(); int type=h==null?0:h.getType();
        if(type==WebView.HitTestResult.SRC_ANCHOR_TYPE||type==WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE||type==WebView.HitTestResult.IMAGE_TYPE){
            android.os.Handler hd=new android.os.Handler(android.os.Looper.getMainLooper()){ @Override public void handleMessage(android.os.Message m){
                String link=m.getData().getString("url"), title=m.getData().getString("title"), src=m.getData().getString("src");
                if(type==WebView.HitTestResult.SRC_ANCHOR_TYPE){ link=link==null?extra:link; src=null; }
                else { if(src==null||src.isEmpty()) src=extra; if(type==WebView.HitTestResult.IMAGE_TYPE) link=null; }
                holdSheet(t,link,title,src,null); } };
            t.web.requestFocusNodeHref(hd.obtainMessage());
            return true;
        }
        t.web.evaluateJavascript("(function(){var r=window.devicePixelRatio||1;var e=document.elementFromPoint("+t.tx+"/r,"+t.ty+"/r);while(e&&e.tagName!=='VIDEO'){var v=e.querySelector&&e.querySelector('video');if(v){e=v;break;}e=e.parentElement;}if(!e)return '';return e.currentSrc||e.src||'blob';})()",r->{
            if(r==null||r.length()<3) return; String src=r.substring(1,r.length()-1);
            Found f=null; if(src.startsWith("http")){ synchronized(t.videos){ f=t.videos.get(src); } if(f==null){ found(t,src,t.url,t.web.getSettings().getUserAgentString()); synchronized(t.videos){ f=t.videos.get(src); } } }
            if(f==null) f=pick(t);
            if(f==null){ a.toast("This video's link isn't known yet: let it play for a moment"); return; }
            holdSheet(t,null,null,null,f); });
        return false;
    }
    void copy(String s){ android.content.ClipboardManager cm=(android.content.ClipboardManager)a.getSystemService(android.content.Context.CLIPBOARD_SERVICE); if(cm!=null) cm.setPrimaryClip(android.content.ClipData.newPlainText("link",s)); a.toast("Copied"); }
    void share(String s){ a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,s),"Share")); }
    void openWith(String s){ try{ a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_VIEW,Uri.parse(s)),"Open with")); }catch(Throwable e){ a.toast("No app opens this"); } }
    void dlLink(Tab t,String link,String mimeHint){ String name=URLUtil.guessFileName(link,null,mimeHint);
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
                items.add(new Object[]{R.drawable.ic_l_link,"Copy video link",(Runnable)()->copy(video.url)});
                items.add(new Object[]{R.drawable.ic_add,"Open video in new tab",(Runnable)()->newTab(video.url)});
                items.add(new Object[]{R.drawable.ic_l_share,"Share video link",(Runnable)()->share(video.url)});
                items.add(new Object[]{R.drawable.ic_external,"Open with",(Runnable)()->openWith(video.url)});
            } else if(mode[0].equals("Link")){
                items.add(new Object[]{R.drawable.ic_external,"Open",(Runnable)()->go(link)});
                items.add(new Object[]{R.drawable.ic_add,"New tab",(Runnable)()->newTab(link)});
                items.add(new Object[]{R.drawable.ic_l_tabs,"Group tab",(Runnable)()->{ if(t.group.isEmpty()){ String hh=Uri.parse(t.url).getHost(); t.group=hh==null?"Group":hh.replaceFirst("^(www|m)\\.",""); } Tab keep=cur; Tab n=newTab(link); n.group=t.group; select(keep); updateStrip(); saveTabs(); a.toast("Opened in group "+t.group); }});
                items.add(new Object[]{R.drawable.ic_l_bookmark,"Background tab",(Runnable)()->{ Tab keep=cur; newTab(link); select(keep); a.toast("Opened in a new tab"); }});
                items.add(new Object[]{R.drawable.ic_l_link,"Copy URL",(Runnable)()->copy(link)});
                items.add(new Object[]{R.drawable.ic_l_share,"Share URL",(Runnable)()->share(link)});
                if(text!=null&&!text.trim().isEmpty()) items.add(new Object[]{R.drawable.ic_list,"Copy text",(Runnable)()->copy(text.trim())});
                items.add(new Object[]{R.drawable.ic_download,"Download link",(Runnable)()->dlLink(t,link,null)});
                items.add(new Object[]{R.drawable.ic_external,"Open with",(Runnable)()->openWith(link)});
                items.add(new Object[]{R.drawable.ic_close,"Block link",(Runnable)()->blockHost(link)});
            } else {
                items.add(new Object[]{R.drawable.ic_add,"Open image in new tab",(Runnable)()->newTab(img)});
                items.add(new Object[]{R.drawable.ic_download,"Download image",(Runnable)()->dlLink(t,img,"image/*")});
                items.add(new Object[]{R.drawable.ic_l_link,"Copy image URL",(Runnable)()->copy(img)});
                items.add(new Object[]{R.drawable.ic_l_share,"Share image URL",(Runnable)()->share(img)});
                items.add(new Object[]{R.drawable.ic_close,"Block image",(Runnable)()->blockHost(img)});
            }
            for(Object[] it:items){
                LinearLayout r=a.hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(a.dp(6),0,a.dp(6),0); r.setMinimumHeight(a.dp(50)); r.setBackground(a.ripple());
                ImageView iv=new ImageView(a); iv.setImageResource((Integer)it[0]); iv.setColorFilter(MainActivity.TXT); r.addView(iv,new LinearLayout.LayoutParams(a.dp(22),a.dp(22)));
                TextView tv=a.text((String)it[1],15,MainActivity.TXT,false); tv.setPadding(a.dp(18),0,0,0); r.addView(tv,new LinearLayout.LayoutParams(0,-2,1));
                final Runnable run=(Runnable)it[2]; r.setOnClickListener(v->{ d.dismiss(); run.run(); });
                body.addView(r);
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
        cur.home=false; showPage(); cur.videos.clear(); updateFab();
        cur.web.loadUrl(u); url.setText(u);
    }
    boolean back(){
        if(fullView!=null){ exitFull(); return true; }
        if(tabsOpen){ closeTabs(); return true; }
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
            addHistory(t.title,u); saveTabs();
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
            Tab n=make(); n.group=t.group; n.home=false;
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
        dlFab.setVisibility(n>0&&!cur.home&&!tabsOpen?View.VISIBLE:View.GONE);
        dlBadge.setText(String.valueOf(n)); dlBadge.setVisibility(n>1?View.VISIBLE:View.GONE);
        if(fabInfo!=null&&cur!=null){ String r=cur.playH>0?cur.playH+"p":""; String l=r+(cur.sizeLabel.isEmpty()?"":(r.isEmpty()?"":" · ")+cur.sizeLabel);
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
                    Found f=pick(t); if(f!=null&&!f.url.equals(t.sizeFor)){ t.sizeFor=f.url; final String fu=f.url;
                        Downloads.get(a).probeSize(f.url,f.ua,(bytes,est)->a.ui.post(()->{ if(fu.equals(t.sizeFor)){ t.sizeLabel=bytes>0?(est?"~":"")+Core.formatFileSize(bytes):""; if(t==cur) updateFab(); } })); }
                    if(t==cur) updateFab(); });
            }
        }catch(Throwable ignored){}
        a.ui.postDelayed(this,2500);
    }};
    /** The video to play / size: the one playing now if we know its address, else the newest one found. */
    Found pick(Tab t){
        List<Found> l; synchronized(t.videos){ l=new ArrayList<>(t.videos.values()); } if(l.isEmpty()) return null;
        if(t.playSrc!=null&&t.playSrc.startsWith("http")) for(Found f:l) if(f.url.equals(t.playSrc)) return f;
        Found best=null; for(Found f:l) if(best==null||"HLS".equals(f.type)&&!"HLS".equals(best.type)||f.at>best.at&&best.type.equals(f.type)) best=f;
        return best;
    }
    void playNow(){ if(cur==null) return; Found f=pick(cur); if(f==null){ a.toast("No video found on this page yet"); return; } play(f.url,f); }
    /** Like Video Downloader: the page's title as the name, then every quality with its size (HLS qualities read from the list),
     *  best first; ▶ plays it in the ReX player, ⬇ downloads it under that name. */
    static class Row { String url, label; int h; long size=-1; boolean est; Found f; }
    String videoName(){
        String n=cur==null||cur.title==null?"Video":cur.title;
        n=n.replaceAll("(?i)\\s*[-|–]\\s*(YouTube|Facebook|Instagram|Dailymotion|Vimeo|X|Twitter)\\s*$","").replaceAll("[\\\\/:*?\"<>|]"," ").replaceAll("\\s{2,}"," ").trim();
        return n.isEmpty()?"Video":n;
    }
    void showVideos(){
        if(cur==null) return;
        final Tab t=cur; List<Found> l; synchronized(t.videos){ l=new ArrayList<>(t.videos.values()); }
        android.app.Dialog d=a.sheet(); LinearLayout col=(LinearLayout)d.findViewById(android.R.id.content).getTag();
        EditText name=new EditText(a); name.setText(videoName()); name.setTextColor(MainActivity.TXT); name.setTextSize(15); name.setSingleLine(); name.setBackground(a.round(MainActivity.SURF2,a.dp(12),0,0)); name.setPadding(a.dp(12),0,a.dp(12),0);
        TextView nl=a.text("Name",12,MainActivity.MUT,true); nl.setPadding(a.dp(2),0,0,a.dp(6)); col.addView(nl);
        col.addView(name,new LinearLayout.LayoutParams(-1,a.dp(46)));
        TextView info=a.text("Reading the qualities…",12,MainActivity.MUT,false); info.setPadding(a.dp(2),a.dp(12),0,a.dp(6)); col.addView(info);
        ScrollView sv=new ScrollView(a); LinearLayout list=a.vbox(); sv.addView(list);
        int maxH=(int)(a.getResources().getDisplayMetrics().heightPixels*0.5f);
        col.addView(sv,new LinearLayout.LayoutParams(-1,maxH));
        d.show();
        final List<Row> rows=Collections.synchronizedList(new ArrayList<>());
        Runnable redraw=()->{
            if(!d.isShowing()) return;
            List<Row> rs; synchronized(rows){ rs=new ArrayList<>(rows); }
            rs.removeIf(r->r.size>=0&&r.size<300_000&&!r.est); // tiny files: ads or previews
            rs.sort((x,y)->x.h!=y.h?Integer.compare(y.h,x.h):Long.compare(y.size,x.size));
            info.setText(rs.isEmpty()?"Reading the qualities…":rs.size()+(rs.size()==1?" quality":" qualities")+" · tap ⬇ to download");
            list.removeAllViews();
            for(Row r:rs){
                LinearLayout row=a.hbox(); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(a.dp(12),a.dp(8),a.dp(4),a.dp(8)); row.setBackground(a.round(MainActivity.SURF2,a.dp(14),0,0));
                TextView q=a.text(r.h>0?r.h+"p":r.label,15,0xFF111111,true); q.setGravity(Gravity.CENTER); q.setPadding(a.dp(8),a.dp(3),a.dp(8),a.dp(3)); q.setBackground(a.round(MainActivity.GOLD,a.dp(8),0,0));
                row.addView(q,new LinearLayout.LayoutParams(-2,-2));
                LinearLayout tc=a.vbox(); tc.setPadding(a.dp(12),0,a.dp(6),0);
                tc.addView(a.text(r.size>0?(r.est?"≈ ":"")+Core.formatFileSize(r.size):r.size==-1?"Size…":"Size unknown",14,MainActivity.TXT,true));
                TextView sub=a.text(r.f.type+(r.url.equals(t.playSrc)?" · playing now":"")+" · "+Uri.parse(r.url).getHost(),11,MainActivity.MUT,false); sub.setSingleLine(); sub.setEllipsize(TextUtils.TruncateAt.END); tc.addView(sub);
                row.addView(tc,new LinearLayout.LayoutParams(0,-2,1));
                row.addView(a.iconBtn(R.drawable.ic_play,"Play",v->{ d.dismiss(); play(r.url,r.f); }));
                ImageView dl=a.iconBtn(R.drawable.ic_download,"Download",v->{ d.dismiss();
                    String nm=name.getText().toString().trim(); if(nm.isEmpty()) nm="Video"; String full=nm+(r.h>0?" "+r.h+"p":"");
                    Downloads.get(a).enqueue(full,"movie",r.url,r.f.ua,"","Browser","br:"+r.url,"",r.size>0&&!r.est?r.size:0,r.f.page);
                    a.toast("Downloading "+full+". Watch it in Downloads while it saves."); });
                dl.setColorFilter(MainActivity.GOLD); row.addView(dl);
                LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,-2); rl.bottomMargin=a.dp(8); list.addView(row,rl);
            }
        };
        new Thread(()->{
            for(Found f:l){
                if("HLS".equals(f.type)){
                    List<String[]> v=Downloads.hlsVariants(f.url,f.page,f.ua);
                    if(v.isEmpty()){ Row r=new Row(); r.url=f.url; r.f=f; r.label="Auto"; r.h=f.url.equals(t.playSrc)?t.playH:0; rows.add(r); probe(r,redraw); }
                    else for(String[] x:v){ Row r=new Row(); r.url=x[0]; r.f=f; try{ r.h=Integer.parseInt(x[1].split("p")[0]); }catch(Exception e){ r.label=x[1]; } rows.add(r); probe(r,redraw); }
                } else { Row r=new Row(); r.url=f.url; r.f=f; r.label=f.type; r.h=f.url.equals(t.playSrc)?t.playH:guessH(f.url); rows.add(r); probe(r,redraw); }
                a.ui.post(redraw);
            }
            a.ui.post(redraw);
        },"qualities").start();
    }
    static int guessH(String u){ java.util.regex.Matcher m=java.util.regex.Pattern.compile("(?i)(?:[_/\\-.]|^)(2160|1440|1080|720|540|480|360|240)p?(?:[_/\\-.]|$)").matcher(u); return m.find()?Integer.parseInt(m.group(1)):0; }
    void probe(Row r,Runnable redraw){
        Downloads.get(a).probeSize(r.url,r.f.ua,(bytes,est)->{ r.size=bytes>0?bytes:-2; r.est=est; a.ui.post(redraw); });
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
    void resume(){ for(Tab t:tabs) try{ t.web.onResume(); }catch(Throwable ignored){} }
}
