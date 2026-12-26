package com.rex.iptv;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** ReX IPTV 2: home with a poster slider, category lists for Live / Movies / Series,
 *  details, downloads you can watch while they download, settings. All views in code. */
public class MainActivity extends Activity {
    // ---- look ----
    static int GOLD=0xFFF5B800, BG=0xFF0F1013, SURF=0xFF1A1C21, SURF2=0xFF23262D,
        LINE=0xFF2E3139, TXT=0xFFF4F4F5, MUT=0xFFA1A5AE;
    static boolean LIGHT=false; static volatile boolean HIDE_ADULT=false;
    /** Low-end phone (little memory or few cores): smaller picture cache, fewer image threads, lighter pictures, no blur or screen animations. */
    static final boolean LOW=Runtime.getRuntime().maxMemory()<=(256L<<20)||Runtime.getRuntime().availableProcessors()<=4;
    static void applyTheme(String t){
        LIGHT="White".equals(t);
        if(LIGHT){ GOLD=0xFFD39B00; BG=0xFFF4F5F7; SURF=0xFFFFFFFF; SURF2=0xFFECEEF1; LINE=0xFFDADCE0; TXT=0xFF1A1B1E; MUT=0xFF5F6368; }
        else if("Black".equals(t)){ GOLD=0xFFF5B800; BG=0xFF000000; SURF=0xFF111214; SURF2=0xFF1B1C1F; LINE=0xFF26282C; TXT=0xFFF4F4F5; MUT=0xFF9EA2AA; }
        else { GOLD=0xFFF5B800; BG=0xFF0F1013; SURF=0xFF1A1C21; SURF2=0xFF23262D; LINE=0xFF2E3139; TXT=0xFFF4F4F5; MUT=0xFFA1A5AE; }
    }

    final Handler ui=new Handler(Looper.getMainLooper());
    final ExecutorService io=Executors.newFixedThreadPool(3);
    Core.Store store;
    List<Core.Playlist> playlists=new ArrayList<>();
    Core.Playlist active;
    final Map<String,List<Core.Item>> data=new ConcurrentHashMap<>();
    final Map<String,List<Core.Category>> cats=new ConcurrentHashMap<>();
    volatile boolean loading=false, cacheLoading=false, refreshing=false;
    volatile int loadGen=0;
    /** data and cats change only together with a check that the playlist is still the same one (loadGen). */
    final Object listLock=new Object();

    FrameLayout content; LinearLayout navBar;
    static Typeface REG, BOLD;
    float uiTextScale=1f;
    FrameLayout overlay; boolean overlayOn=false;
    final Map<String,String> loadState=new ConcurrentHashMap<>();
    String tab="home";
    /** A screen on the back stack: kept as built, so Back returns to the same scroll place. */
    static class Screen { Runnable build; View view; Runnable onData; int ver; boolean keep=true; }
    final ArrayList<Screen> stack=new ArrayList<>();
    int dataVer=0;
    Screen scr(Runnable r){ Screen s=new Screen(); s.build=r; return s; }
    Runnable onDataChanged; // the open screen redraws itself when the list changes
    Downloads.Listener dlListener;

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        // start-up logo (Android 12+): it grows in on the splash, then zooms out softly as the app opens, like Netflix
        if(Build.VERSION.SDK_INT>=31){ try{ getSplashScreen().setOnExitAnimationListener(sv->{
            try{
                View icon=sv.getIconView();
                if(icon!=null) icon.animate().scaleX(1.6f).scaleY(1.6f).alpha(0f).setDuration(380)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator()).start();
                sv.animate().alpha(0f).setStartDelay(120).setDuration(360).withEndAction(sv::remove).start();
            }catch(Throwable t){ sv.remove(); }
        }); }catch(Throwable ignored){} }
        Core.Store.installCrashHandler(this);
        store=new Core.Store(this);
        uiTextScale=Core.textScale(store.pref("text_size","Default"));
        Net.setMode("System"); // the DNS option is gone: the phone's own DNS (VPN or not)
        HIDE_ADULT=hideAdult();
        applyTheme(store.pref("color_theme","ReX Gold"));
        if(LIGHT&&Build.VERSION.SDK_INT>=26) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        try{ REG=Typeface.createFromAsset(getAssets(),"fonts/regular.ttf"); BOLD=Typeface.createFromAsset(getAssets(),"fonts/bold.ttf"); }
        catch(Throwable t){ REG=Typeface.create("sans-serif",Typeface.NORMAL); BOLD=Typeface.create("sans-serif",Typeface.BOLD); }
        getWindow().setStatusBarColor(BG); getWindow().setNavigationBarColor(SURF);
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(BG);
        content=new FrameLayout(this);
        root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        navBar=new LinearLayout(this); navBar.setBackgroundColor(SURF);
        root.addView(navBar,new LinearLayout.LayoutParams(-1,dp(64)));
        // Android 15 draws apps under the status and navigation bars: keep the app inside them
        root.setOnApplyWindowInsetsListener((v,ins)->{
            int top,bottom;
            if(Build.VERSION.SDK_INT>=30){ android.graphics.Insets i=ins.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.ime());
                top=i.top; bottom=i.bottom; }
            else { top=ins.getSystemWindowInsetTop(); bottom=ins.getSystemWindowInsetBottom(); }
            v.setPadding(0,top,0,bottom);
            return ins;
        });
        FrameLayout frame=new FrameLayout(this);
        frame.addView(root,new FrameLayout.LayoutParams(-1,-1));
        overlay=new FrameLayout(this); overlay.setVisibility(View.GONE); overlay.setClickable(true);
        frame.addView(overlay,new FrameLayout.LayoutParams(-1,-1));
        frame.setOnApplyWindowInsetsListener((v,ins)->{ root.dispatchApplyWindowInsets(ins); overlay.setPadding(0,root.getPaddingTop(),0,root.getPaddingBottom()); return ins; });
        setContentView(frame);
        playlists=store.playlists();
        String aid=store.activeId();
        for(Core.Playlist p:playlists) if(p.id.equals(aid)) active=p;
        if(active==null&&!playlists.isEmpty()){ active=playlists.get(0); store.setActiveId(active.id); }
        if(active!=null){ final Core.Playlist p0=active; loading=!loadHomeSnap(p0); // with a saved Home there is nothing to wait for on screen
            cacheLoading=true; // set before onResume runs: an empty list while the saved one is still being read is not a reason to update
            cacheLoading=true; io.execute(()->{ cacheLoading=true; loadCache(p0); computeHome(); cacheLoading=false; ui.post(()->{ loading=false; changed(); if(needsRefresh()) loadActive(false); }); }); }
        go("home");
        handleIntent(getIntent());
        ui.postDelayed(()->{ if(!isFinishing()&&!isDestroyed()) Updater.check(this,false); },4000);
        io.execute(()->{ File[] old=getFilesDir().listFiles((d,n)->n.startsWith("list2_")); if(old!=null) for(File f:old) f.delete();
            Epg.load(getApplicationContext()); });
        String crash=store.takeCrash();
        if(crash!=null&&!crash.isEmpty()) ui.postDelayed(()->toast("Last time the app closed by mistake. It is fixed itself now."),800);
    }
    @Override protected void onNewIntent(Intent i){ super.onNewIntent(i); setIntent(i); handleIntent(i); }
    void handleIntent(Intent i){
        if(i==null) return;
        String to=i.getStringExtra("go"); // a tab tapped on the Websites tab
        if(to!=null){ i.removeExtra("go"); if(!to.equals(tab)||stack.size()!=1||("downloads".equals(to)&&dlTab>0)){ go(to); View v=screenView(); if(v!=null){ v.animate().cancel(); still(v); } } }
        if(i.getBooleanExtra("openDownloads",false)){ dlTab=0; go("downloads"); }
        String pid=i.getStringExtra("playDownload");
        if(pid!=null){ Downloads.Entry e=Downloads.get(this).byId(pid); if(e!=null) playDownloaded(e); else go("downloads"); }
        String hl=i.getStringExtra("highlightSetting"); // player: hold PiP → this switch, blinking
        if(hl!=null){ i.removeExtra("highlightSetting"); push(this::showSettings); pendingHighlight=hl; push(this::showAdditional); }
    }
    String pendingHighlight;
    @Override protected void onResume(){
        super.onResume();
        if(webTab!=null) webTab.refresh(); // back from a website: new favorites and recent videos
        if(active!=null&&!loading&&!cacheLoading&&needsRefresh()) loadActive(false);
        ui.removeCallbacks(refreshCheck); ui.postDelayed(refreshCheck,10*60_000L);
        if(!loading&&!data.isEmpty()&&"home".equals(tab)) io.execute(()->{ List<Core.Item> r=recentItems(30);
            if(!keysOf(r).equals(keysOf(homeRecent))){ homeRecent=r; changed(); } }); // Recently watched: redraw only when it changed (keeps the scroll place)
    }
    @Override protected void onPause(){ super.onPause(); ui.removeCallbacks(refreshCheck); }
    /** While the app is open, the playlist updates when its set time has passed (checked every 10 minutes). */
    final Runnable refreshCheck=new Runnable(){ public void run(){
        if(isFinishing()||isDestroyed()) return;
        if(active!=null&&!loading&&!cacheLoading&&!refreshing&&needsRefresh()) loadActive(false);
        ui.postDelayed(this,10*60_000L);
    }};
    @Override public void onBackPressed(){
        if(stack.size()>1){ stack.remove(stack.size()-1); restore(stack.get(stack.size()-1)); return; }
        if("downloads".equals(tab)&&dlTab>0){ dlTab=0; showDownloads(); return; } // Websites, Favorites, Recent → Downloads
        if(!"home".equals(tab)){ go("home"); return; }
        if(!isTaskRoot()){ moveTaskToBack(true); return; } // the Websites tab waits behind: leave the app, do not open it
        super.onBackPressed();
    }

    // ================= NAV =================
    void go(String t){
        if("web".equals(t)){ // it stays open behind the other tabs, so it comes back at the same place
            startActivity(new Intent(this,com.rex.iptv.web.SiteTabActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_NO_ANIMATION));
            overridePendingTransition(0,0); return; }
        int was=TABS.indexOf(tab), now=TABS.indexOf(t); tabDir=was<0||now<0||was==now?0:now>was?1:-1;
        tab=t; stack.clear(); drawNav();
        switch(t){
            case "live": push(()->showCats("live")); break;
            case "movie": push(()->showCats("movie")); break;
            case "series": push(()->showCats("series")); break;
            case "downloads": push(this::showDownloads); break;
            default: push(this::showHome);
        }
    }
    void push(Runnable screen){
        if(!stack.isEmpty()) stack.get(stack.size()-1).onData=onDataChanged;
        stack.add(scr(screen)); screen.run();
    }
    void restore(Screen sc){
        if(sc.view==null||!sc.keep){ sc.build.run(); return; }
        if(dlListener!=null){ Downloads.get(this).removeListener(dlListener); dlListener=null; }
        if(sc.view.getParent() instanceof ViewGroup) ((ViewGroup)sc.view.getParent()).removeView(sc.view);
        webTab=null; swapIn(sc.view,-1); lastShown=sc; shownDepth=stack.size();
        onDataChanged=sc.onData;
        if(sc.ver!=dataVer&&onDataChanged!=null) onDataChanged.run();
    }
    /** The bottom bar; "web" is a screen of its own (web/SiteTabActivity) that shows the same bar. */
    public static final String[][] NAV={{"home","Home"},{"live","Live TV"},{"movie","Movies"},{"series","Series"},{"web","Websites"},{"downloads","Downloads"}};
    public static final int[] NAV_ICONS={R.drawable.ic_home,R.drawable.ic_tv,R.drawable.ic_movie,R.drawable.ic_playlist,R.drawable.ic_l_globe,R.drawable.ic_l_download};
    String navLook="";
    void drawNav(){
        String look=GOLD+"|"+MUT+"|"+uiTextScale;
        if(look.equals(navLook)&&navBar.getChildCount()>0){ // only the colours change: the bar itself stays (no blink)
            for(int i=0;i<navBar.getChildCount();i++){ LinearLayout b=(LinearLayout)navBar.getChildAt(i); boolean on=tab.equals(b.getTag());
                ((ImageView)b.getChildAt(0)).setColorFilter(on?GOLD:MUT); TextView t=(TextView)b.getChildAt(1); t.setTextColor(on?GOLD:MUT); t.setTypeface(on?BOLD:REG);
                View ic=b.getChildAt(0); ic.animate().cancel(); ic.setScaleX(1f); ic.setScaleY(1f);
                if(on&&tabDir!=0&&!LOW){ ic.setScaleX(0.7f); ic.setScaleY(0.7f); ic.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(new android.view.animation.OvershootInterpolator(2.2f)).start(); } }
            return; }
        navLook=look; navBar.removeAllViews();
        String[][] items=NAV; int[] icons=NAV_ICONS;
        for(int i=0;i<items.length;i++){
            final String k=items[i][0]; boolean on=k.equals(tab);
            LinearLayout b=new LinearLayout(this); b.setOrientation(LinearLayout.VERTICAL); b.setGravity(Gravity.CENTER);
            ImageView iv=new ImageView(this); iv.setImageResource(icons[i]); iv.setColorFilter(on?GOLD:MUT);
            b.addView(iv,new LinearLayout.LayoutParams(dp(22),dp(22)));
            TextView l=text(items[i][1],10,on?GOLD:MUT,on); l.setPadding(0,dp(5),0,0); l.setGravity(Gravity.CENTER); l.setSingleLine(); b.addView(l,new LinearLayout.LayoutParams(-2,-2));
            b.setTag(k); b.setOnClickListener(v->{ if(k.equals(tab)&&stack.size()==1&&!("downloads".equals(k)&&dlTab>0)) return; go(k); }); b.setBackground(ripple());
            navBar.addView(b,new LinearLayout.LayoutParams(0,-1,1));
        }
    }
    Screen lastShown; int shownDepth=0;
    static final List<String> TABS=java.util.Arrays.asList("home","live","movie","series","downloads"); int tabDir=0;
    /** The open screen (an old one may still be fading away under it). */
    View screenView(){ return content.getChildCount()==0?null:content.getChildAt(content.getChildCount()-1); }
    /** Puts a screen in place. 1 = it glides in from the right, -1 = from the left, 0 = at once. The old one fades under it, so nothing blinks. */
    void swapIn(View v,int dir){
        View old=screenView(); if(old==v) old=null;
        for(int i=content.getChildCount()-1;i>=0;i--){ View c=content.getChildAt(i); c.animate().cancel(); if(c!=old){ content.removeViewAt(i); still(c); } }
        if(v.getParent() instanceof ViewGroup) ((ViewGroup)v.getParent()).removeView(v);
        v.animate().cancel(); still(v); content.addView(v,new FrameLayout.LayoutParams(-1,-1));
        if(old==null) return;
        final View o=old; still(o);
        if(LOW||dir==0){ content.removeView(o); return; }
        // the old screen stays as it is until the new one covers it: what is the same on both does not go dark in between
        if(v.getBackground()==null) v.setBackgroundColor(BG);
        boolean slide=stack.size()>1||shownDepth>1; int ms=slide?220:170; final int n=++swapNo;
        v.setAlpha(0f); if(slide) v.setTranslationX(dir*dp(36));
        v.animate().alpha(1f).translationX(0).setDuration(ms).setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).withLayer().start();
        ui.postDelayed(()->{ if(n==swapNo&&o!=screenView()&&o.getParent()==content) content.removeView(o); },ms+80);
    }
    int swapNo=0;
    static void still(View v){ v.setAlpha(1f); v.setTranslationX(0); }
    void setScreen(View v){
        if(dlListener!=null){ Downloads.get(this).removeListener(dlListener); dlListener=null; }
        onDataChanged=null; webTab=null;
        // the new screen goes over the old one first, so the background never shows between them
        Screen top0=stack.isEmpty()?null:stack.get(stack.size()-1);
        boolean other=top0!=lastShown; int dir=!other?0:stack.size()>1&&stack.size()>shownDepth?1:tabDir; tabDir=0;
        swapIn(v,dir); if(other){ lastShown=top0; shownDepth=stack.size(); }
        if(!stack.isEmpty()){ Screen top=stack.get(stack.size()-1); top.view=v; top.ver=dataVer; }
    }

    // ================= HOME =================
    void showHome(){
        ScrollView sv=new ScrollView(this); sv.setFillViewport(true); sv.setVerticalScrollBarEnabled(false);
        LinearLayout col=vbox(); sv.addView(col);
        FrameLayout heroBox=new FrameLayout(this);
        col.addView(heroBox,new LinearLayout.LayoutParams(-1,dp(570)));
        if(active==null){
            heroBox.addView(welcome(),new FrameLayout.LayoutParams(-1,-1));
        } else {
            List<Core.Item> slides=homeSlides;
            if(slides.isEmpty()){
                LinearLayout w=vbox(); w.setGravity(Gravity.CENTER);
                if(loading){ w.addView(new ProgressBar(this),new LinearLayout.LayoutParams(-2,-2)); TextView lt=text("Loading your playlist…\n"+statusLine(),14,MUT,false); lt.setGravity(Gravity.CENTER); lt.setLineSpacing(dp(4),1f); lt.setPadding(0,dp(10),0,0); w.addView(lt,new LinearLayout.LayoutParams(-2,-2)); }
                else w.addView(text("No movies or series in this playlist",14,MUT,false),new LinearLayout.LayoutParams(-2,-2));
                heroBox.addView(w,new FrameLayout.LayoutParams(-1,-1));
            } else heroBox.addView(hero(slides),new FrameLayout.LayoutParams(-1,-1));
        }
        LinearLayout topCol=vbox(); topCol.addView(homeTop(),new LinearLayout.LayoutParams(-1,dp(60)));
        heroBox.addView(topCol,new FrameLayout.LayoutParams(-1,-2));
        if(active!=null){
            addRow(col,"New movies",homeMovies,"movie");
            addRow(col,"New series",homeSeries,"series");
            List<Core.Item> recent=homeRecent;
            addRow(col,"Recently watched",recent,null);
            if(!loading&&expiryLine()!=null){ TextView ex=text(expiryLine(),12,MUT,false); ex.setPadding(dp(16),dp(4),dp(16),dp(20)); col.addView(ex); }
        }
        setScreen(sv); homeSig=homeSignature();
        onDataChanged=()->{ if("home".equals(tab)&&stack.size()==1) refreshHomeKeepPlace(); };
    }
    String expiryLine(){
        if(active==null) return null;
        String s=active.name+(active.expiry.isEmpty()?"":"  ·  Expires "+active.expiry);
        return s;
    }
    /** "Exp 12 Jan 27" (+ days left); [1]="1" when it is close (7 days) or over. */
    String[] expiryShort(String raw){
        try{ java.util.Date d=null;
            for(String f:new String[]{"yyyy-MM-dd HH:mm:ss","yyyy-MM-dd","dd-MM-yyyy","dd/MM/yyyy"}){ try{ d=new java.text.SimpleDateFormat(f,Locale.US).parse(raw.trim()); break; }catch(Exception ignored){} }
            if(d==null&&raw.trim().matches("\\d{9,11}")) d=new java.util.Date(Long.parseLong(raw.trim())*1000);
            if(d==null) return new String[]{"Exp "+raw,"0"};
            long days=(d.getTime()-System.currentTimeMillis())/86_400_000L;
            String when=new java.text.SimpleDateFormat("d MMM yy",Locale.US).format(d);
            return new String[]{days<0?"Expired\n"+when:"Exp "+when+"\n"+days+(days==1?" day":" days")+" left",days<=7?"1":"0"};
        }catch(Throwable t){ return new String[]{"Exp "+raw,"0"}; }
    }
    /** The update button on Home: it turns while a list loads. */
    ImageView homeSpin;
    void spinHome(){
        ImageView i=homeSpin; if(i==null) return;
        i.setColorFilter(refreshing?GOLD:TXT);
        if(!refreshing){ i.clearAnimation(); return; }
        if(i.getAnimation()!=null) return;
        android.view.animation.RotateAnimation r=new android.view.animation.RotateAnimation(0,360,android.view.animation.Animation.RELATIVE_TO_SELF,0.5f,android.view.animation.Animation.RELATIVE_TO_SELF,0.5f);
        r.setDuration(1000); r.setRepeatCount(android.view.animation.Animation.INFINITE); r.setInterpolator(new android.view.animation.LinearInterpolator()); i.startAnimation(r);
    }
    /** Update by a tap: a second tap while it runs does not load the whole list twice. */
    void updateNow(){ if(active==null) return; if(refreshing){ toast(updPct>0?"Already updating · "+updPct+"%":"Already updating"); return; } loadActive(true); }
    View homeTop(){
        LinearLayout top=hbox(); top.setPadding(dp(16),0,dp(6),0); top.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x99000000,0x00000000});
        top.setBackground(g);
        ImageView logo=new ImageView(this); logo.setImageResource(R.drawable.ic_logo_golden);
        top.addView(logo,new LinearLayout.LayoutParams(dp(34),dp(34)));
        LinearLayout nm=vbox(); nm.setPadding(dp(8),0,0,0);
        TextView a=text("ReX",18,TXT,true); a.setText(android.text.Html.fromHtml("Re<font color='#F5B800'>X</font>",0)); nm.addView(a);
        TextView b=text("IPTV",9,GOLD,true); b.setLetterSpacing(0.3f); nm.addView(b);
        if(active!=null&&getResources().getConfiguration().screenWidthDp<400) nm.setVisibility(View.GONE); // small phones: the logo alone
        top.addView(nm,new LinearLayout.LayoutParams(-2,-2));
        LinearLayout.LayoutParams cl=new LinearLayout.LayoutParams(-2,dp(32)); cl.leftMargin=dp(10); if(active!=null) top.addView(capsule(),cl);
        if(active!=null){ // right after the playlist capsule: expiry, and under it Updating 45% / Update failed
            LinearLayout ec=vbox(); ec.setPadding(dp(8),0,0,0);
            if(active.expiry!=null&&!active.expiry.isEmpty()){
                String[] ex=expiryShort(active.expiry); TextView et=text(ex[0].replace("\n"," · "),11,"1".equals(ex[1])?0xFFF87171:MUT,true);
                et.setSingleLine(); et.setEllipsize(TextUtils.TruncateAt.END); ec.addView(et); }
            capStatus=text("",11,MUT,true); capStatus.setSingleLine(); capStatus.setEllipsize(TextUtils.TruncateAt.END);
            ec.addView(capStatus); updateCapStatus();
            top.addView(ec,new LinearLayout.LayoutParams(0,-2,1)); }
        else top.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        homeSpin=null;
        ImageView up=active==null?null:iconBtn(R.drawable.ic_refresh,"Update playlist",v->updateNow());
        for(ImageView i:new ImageView[]{up,iconBtn(R.drawable.ic_search,"Search",v->push(this::showSearch)),iconBtn(R.drawable.ic_settings,"Settings",v->push(this::showSettings))})
            if(i!=null){ i.setPadding(dp(9),dp(9),dp(9),dp(9)); top.addView(i,new LinearLayout.LayoutParams(dp(40),dp(44))); }
        if(up!=null){ homeSpin=up; spinHome(); }
        return top;
    }
    View welcome(){
        LinearLayout w=vbox(); w.setGravity(Gravity.CENTER); w.setPadding(dp(32),dp(60),dp(32),0);
        ImageView logo=new ImageView(this); logo.setImageResource(R.drawable.ic_logo_golden);
        w.addView(logo,new LinearLayout.LayoutParams(dp(72),dp(72)));
        TextView t=text("Welcome to ReX IPTV",22,TXT,true); t.setPadding(0,dp(16),0,dp(6)); t.setGravity(Gravity.CENTER); w.addView(t);
        TextView s=text("Add your playlist to start watching live TV, movies and series.",14,MUT,false); s.setGravity(Gravity.CENTER); w.addView(s);
        TextView add=goldButton("Add playlist"); add.setOnClickListener(v->addPlaylistSheet());
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(50)); lp.topMargin=dp(24); w.addView(add,lp);
        return w;
    }
    ViewPager2 heroPager;
    final Runnable homeLater=()->{ if("home".equals(tab)&&stack.size()==1) refreshHomeKeepPlace(); };
    /** New movies arrived in the background: redraw Home but stay where you were (scroll and poster slide). */
    String homeSig=""; long lastTouch=0;
    String homeSignature(){
        StringBuilder b=new StringBuilder().append(active==null?"":active.id).append(loading).append('|');
        for(List<Core.Item> l:java.util.Arrays.asList(homeSlides,homeMovies,homeSeries,homeRecent)){ if(l==null) continue; int n=0; for(Core.Item i:l){ b.append(i.id).append(','); if(++n>=20) break; } b.append('|'); }
        return b.toString();
    }
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent ev){ lastTouch=System.currentTimeMillis(); return super.dispatchTouchEvent(ev); }
    void refreshHomeKeepPlace(){
        String sig=homeSignature();
        if(sig.equals(homeSig)) return; // nothing on Home changed: leave it alone (no jumping while you scroll or slide)
        long idle=System.currentTimeMillis()-lastTouch;
        if(idle<2500){ ui.removeCallbacks(homeLater); ui.postDelayed(homeLater,2600-idle); return; } // you are touching it: wait
        homeSig=sig;
        int y=0, page=0;
        try{ if(screenView() instanceof ScrollView) y=screenView().getScrollY(); if(heroPager!=null) page=heroPager.getCurrentItem(); }catch(Throwable ignored){}
        showHome();
        final int fy=y, fp=page;
        try{ if(heroPager!=null&&fp>0&&heroPager.getAdapter()!=null&&fp<heroPager.getAdapter().getItemCount()) heroPager.setCurrentItem(fp,false); }catch(Throwable ignored){}
        if(screenView()!=null){ View v=screenView(); v.animate().cancel(); v.setAlpha(1f); v.setTranslationX(0); v.post(()->v.scrollTo(0,fy)); }
    }
    View hero(List<Core.Item> slides){
        FrameLayout box=new FrameLayout(this);
        ViewPager2 vp=new ViewPager2(this); heroPager=vp;
        vp.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>(){
            @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p,int t){
                FrameLayout f=new FrameLayout(MainActivity.this); f.setLayoutParams(new ViewGroup.LayoutParams(-1,-1));
                return new RecyclerView.ViewHolder(f){};
            }
            @Override public void onBindViewHolder(RecyclerView.ViewHolder h,int pos){
                FrameLayout f=(FrameLayout)h.itemView; f.removeAllViews();
                Core.Item it=slides.get(pos);
                // the poster is tall: show it whole on a soft, blurred copy of itself (no cut-off faces)
                ImageView bg=new ImageView(MainActivity.this); bg.setScaleType(ImageView.ScaleType.CENTER_CROP); bg.setBackgroundColor(SURF); bg.setAlpha(0.55f);
                if(Build.VERSION.SDK_INT>=31&&!LOW) bg.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(dp(24),dp(24),android.graphics.Shader.TileMode.CLAMP));
                f.addView(bg,new FrameLayout.LayoutParams(-1,-1));
                poster(it,bg,360);
                FrameLayout card=new FrameLayout(MainActivity.this); card.setBackground(round(SURF2,dp(16),0,0)); card.setClipToOutline(true);
                card.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND); card.setElevation(dp(10));
                ImageView img=new ImageView(MainActivity.this); img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                card.addView(img,new FrameLayout.LayoutParams(-1,-1));
                FrameLayout.LayoutParams cl=new FrameLayout.LayoutParams(dp(172),dp(252),Gravity.TOP|Gravity.CENTER_HORIZONTAL); cl.topMargin=dp(66);
                f.addView(card,cl);
                poster(it,img,360);
                View shade=new View(MainActivity.this);
                shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x00000000,0x33000000,(BG&0x00FFFFFF)|0xEE000000,BG}));
                f.addView(shade,new FrameLayout.LayoutParams(-1,-1));
                LinearLayout info=vbox(); info.setGravity(Gravity.CENTER_HORIZONTAL); info.setPadding(dp(20),0,dp(20),dp(40));
                TextView tag=text("series".equals(it.kind)?"NEW SERIES":"NEW MOVIE",11,GOLD,true); tag.setLetterSpacing(0.15f); tag.setGravity(Gravity.CENTER); info.addView(tag);
                TextView nm=text(cleanName(it.name),30,TXT,true); nm.setGravity(Gravity.CENTER); nm.setMaxLines(2); nm.setEllipsize(TextUtils.TruncateAt.END);
                nm.setShadowLayer(12,0,2,0x99000000); nm.setPadding(0,dp(6),0,dp(4)); info.addView(nm);
                String sub=subLine(it); if(!sub.isEmpty()){ TextView st=text(sub,13,0xFFE5E5E5,false); st.setGravity(Gravity.CENTER); info.addView(st); }
                LinearLayout btns=hbox(); btns.setGravity(Gravity.CENTER); btns.setPadding(0,dp(14),0,0);
                boolean fav=store.favs().contains(it.key());
                btns.addView(smallAction(R.drawable.ic_add,"My list",v->{ toggleFav(it); toast("Saved in Favorites"); }));
                TextView play=goldButton("Play"); playIcon(play);
                play.setCompoundDrawablePadding(dp(6)); play.setPadding(dp(26),0,dp(26),0);
                play.setOnClickListener(v->open(it,null));
                LinearLayout.LayoutParams pl=new LinearLayout.LayoutParams(-2,dp(46)); pl.leftMargin=dp(18); pl.rightMargin=dp(18);
                btns.addView(play,pl);
                btns.addView(smallAction(fav?R.drawable.ic_heart:R.drawable.ic_heart_border,"Favorite",v->{ toggleFav(it); vpRefresh(h); }));
                info.addView(btns);
                FrameLayout.LayoutParams ip=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM); f.addView(info,ip);
                f.setOnClickListener(v->open(it,null));
            }
            void vpRefresh(RecyclerView.ViewHolder h){ notifyItemChanged(h.getBindingAdapterPosition()); }
            @Override public int getItemCount(){ return slides.size(); }
        });
        box.addView(vp,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout dots=hbox(); dots.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams dp_=new FrameLayout.LayoutParams(-1,dp(14),Gravity.BOTTOM); dp_.bottomMargin=dp(14);
        box.addView(dots,dp_);
        Runnable drawDots=()->{ dots.removeAllViews(); for(int i=0;i<slides.size();i++){ View d=new View(this); boolean on=i==vp.getCurrentItem();
            d.setBackground(round(on?GOLD:0x59FFFFFF,dp(3),0,0)); LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(dp(on?18:6),dp(6)); l.setMargins(dp(3),0,dp(3),0); dots.addView(d,l);} };
        drawDots.run();
        vp.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback(){ @Override public void onPageSelected(int p){ drawDots.run(); } });
        Runnable[] auto=new Runnable[1];
        auto[0]=()->{ ui.removeCallbacks(auto[0]); if(!vp.isAttachedToWindow()) return; if(vp.getScrollState()==ViewPager2.SCROLL_STATE_IDLE) vp.setCurrentItem((vp.getCurrentItem()+1)%slides.size(),true); ui.postDelayed(auto[0],6000); };
        vp.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){ // back on Home: the slider moves again
            public void onViewAttachedToWindow(View v){ ui.removeCallbacks(auto[0]); ui.postDelayed(auto[0],6000); }
            public void onViewDetachedFromWindow(View v){ ui.removeCallbacks(auto[0]); } });
        ui.postDelayed(auto[0],6000);
        return box;
    }
    View smallAction(int icon,String label,View.OnClickListener l){
        LinearLayout b=vbox(); b.setGravity(Gravity.CENTER); b.setMinimumWidth(dp(60));
        ImageView iv=new ImageView(this); iv.setImageResource(icon); iv.setColorFilter(TXT);
        b.addView(iv,new LinearLayout.LayoutParams(dp(24),dp(24)));
        TextView lt=text(label,11,TXT,false); lt.setPadding(0,dp(4),0,0); b.addView(lt,new LinearLayout.LayoutParams(-2,-2)); b.setOnClickListener(l); b.setBackground(ripple());
        return b;
    }
    void addRow(LinearLayout col,String title,List<Core.Item> items,String seeAllKind){
        if(items==null||items.isEmpty()) return;
        LinearLayout head=hbox(); head.setPadding(dp(16),dp(14),dp(16),dp(8)); head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(text(title,17,TXT,true),new LinearLayout.LayoutParams(0,-2,1));
        if(seeAllKind!=null){ TextView all=text("See all",13,GOLD,true); all.setPadding(dp(8),dp(6),0,dp(6));
            all.setOnClickListener(v->{ tab=seeAllKind; drawNav(); stack.clear(); Screen cs=scr(()->showCats(seeAllKind)); stack.add(cs); push(()->showList(seeAllKind,"__new","New "+(seeAllKind.equals("movie")?"movies":"series"))); });
            head.addView(all); }
        col.addView(head);
        RecyclerView rv=new RecyclerView(this); Smooth.on(rv);
        rv.setLayoutManager(new LinearLayoutManager(this,LinearLayoutManager.HORIZONTAL,false));
        rv.setPadding(dp(12),0,dp(12),0); rv.setClipToPadding(false);
        rv.setAdapter(new PosterAdapter(items,112,false));
        col.addView(rv,new LinearLayout.LayoutParams(-1,dp(206)));
    }

    // ================= CATEGORIES =================
    void showCats(String kind){
        LinearLayout col=vbox();
        col.addView(topBar(kindTitle(kind),false,iconBtn(R.drawable.ic_sort,"Sort",v->pickSort("Sort categories","sort_cats",new String[]{"original","name_asc","name_desc","count_desc","count_asc"},new String[]{"As the provider sends","Name A–Z","Name Z–A","Most items first","Fewest items first"}))));
        EditText search=searchBox("Search "+kindTitle(kind).toLowerCase(Locale.US));
        LinearLayout.LayoutParams sl=new LinearLayout.LayoutParams(-1,dp(46)); sl.setMargins(dp(16),0,dp(16),dp(10));
        col.addView(search,sl);
        FrameLayout body=new FrameLayout(this);
        col.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        Runnable[] draw=new Runnable[1];
        draw[0]=()->{
            body.removeAllViews();
            String q=search.getText().toString().trim();
            if(q.length()>=2){
                final int tok=++searchTok; List<Core.Item> src=data.get(kind);
                io.execute(()->{ List<Core.Item> res=filter(src,q); ui.post(()->{ if(tok!=searchTok||!body.isAttachedToWindow()) return;
                    body.removeAllViews(); body.addView(res.isEmpty()?emptyMsg("Nothing found for \""+q+"\"",null,null):itemsView(kind,res),new FrameLayout.LayoutParams(-1,-1)); }); });
                return; }
            body.addView(catsView(kind),new FrameLayout.LayoutParams(-1,-1));
        };
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){} public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable e){ ui.removeCallbacksAndMessages("search"); ui.postAtTime(draw[0],"search",android.os.SystemClock.uptimeMillis()+250); }
        });
        draw[0].run();
        setScreen(col);
        onDataChanged=draw[0];
    }
    volatile int searchTok=0;
    /** Search the whole playlist: Live TV, Movies and Series together. */
    void showSearch(){
        LinearLayout col=vbox(); col.addView(topBar("Search",true,null));
        EditText q=searchBox("Channels, movies, series…");
        LinearLayout.LayoutParams sl=new LinearLayout.LayoutParams(-1,dp(46)); sl.setMargins(dp(16),0,dp(16),dp(8)); col.addView(q,sl);
        ScrollView sv=new ScrollView(this); LinearLayout res=vbox(); res.setPadding(0,0,0,dp(20)); sv.addView(res);
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        help(res,"   Type at least 2 letters.");
        Runnable run=()->{
            String t=q.getText().toString().trim();
            if(t.length()<2){ res.removeAllViews(); return; }
            final int tok=++searchTok;
            io.execute(()->{
                List<Core.Item> lv=filter(data.get("live"),t), mv=filter(data.get("movie"),t), se=filter(data.get("series"),t);
                ui.post(()->{ if(tok!=searchTok||!res.isAttachedToWindow()) return;
                    res.removeAllViews();
                    if(lv.isEmpty()&&mv.isEmpty()&&se.isEmpty()){ help(res,"   Nothing found for \""+t+"\""); return; }
                    addRow(res,"Movies · "+mv.size()+(mv.size()>=500?"+":""),mv.size()>60?mv.subList(0,60):mv,null);
                    addRow(res,"Series · "+se.size()+(se.size()>=500?"+":""),se.size()>60?se.subList(0,60):se,null);
                    if(!lv.isEmpty()){
                        TextView h=text("Live TV · "+lv.size()+(lv.size()>=500?"+":""),17,TXT,true); h.setPadding(dp(16),dp(14),dp(16),dp(4)); res.addView(h);
                        ChannelAdapter ca=new ChannelAdapter(lv);
                        int n=Math.min(lv.size(),40);
                        for(int i=0;i<n;i++){ RecyclerView.ViewHolder vh=ca.onCreateViewHolder(res,0); ca.onBindViewHolder(vh,i); res.addView(vh.itemView); }
                    }
                });
            });
        };
        q.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence a,int b,int c,int d){} public void onTextChanged(CharSequence a,int b,int c,int d){}
            public void afterTextChanged(Editable e){ ui.removeCallbacksAndMessages("gsearch"); ui.postAtTime(run,"gsearch",android.os.SystemClock.uptimeMillis()+300); } });
        setScreen(col);
        q.requestFocus();
        q.postDelayed(()->{ android.view.inputmethod.InputMethodManager im=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE); if(im!=null) im.showSoftInput(q,0); },200);
    }
    static List<String> keysOf(List<Core.Item> l){ List<String> o=new ArrayList<>(); if(l!=null) for(Core.Item it:l) o.add(it.key()); return o; }
    final Map<String,Object[]> countsOf=new HashMap<>();
    View catsView(String kind){
        if(active==null) return emptyMsg("Add a playlist first","Add playlist",()->addPlaylistSheet());
        List<Core.Item> all=data.get(kind);
        List<Core.Category> cl=cats.get(kind);
        if((all==null||all.isEmpty())&&(loading||cacheLoading)) return loadingView();
        if(all==null||all.isEmpty()) return emptyMsg("Nothing here in this playlist",null,null);
        Object[] had=countsOf.get(kind); Map<String,Integer> counts; // counted once per list: big playlists open without a pause
        if(had!=null&&had[0]==all&&(Integer)had[1]==all.size()){ @SuppressWarnings("unchecked") Map<String,Integer> k=(Map<String,Integer>)had[2]; counts=k; }
        else { counts=new HashMap<>(); for(Core.Item it:all) counts.merge(it.categoryId,1,Integer::sum); countsOf.put(kind,new Object[]{all,all.size(),counts}); }
        List<String[]> rows=new ArrayList<>(); // id, name, count, icon
        rows.add(new String[]{"__all",kind.equals("live")?"All channels":kind.equals("movie")?"All movies":"All series",fmtN(all.size()),"all"});
        rows.add(new String[]{"__fav","Favorites",fmtN(favItems(kind).size()),"fav"});
        rows.add(new String[]{"__recent",kind.equals("live")?"Recently watched":"Continue watching",fmtN(recentOf(kind).size()),"recent"});
        if(!kind.equals("live")) rows.add(new String[]{"__new",kind.equals("movie")?"New releases":"New series","","new"});
        Set<String> hid=active==null?new HashSet<>():store.hiddenCats(active.id,kind);
        int pinned=rows.size();
        boolean noAdult=hideAdult();
        if(cl!=null) for(Core.Category c:cl){ Integer n=counts.get(c.id); if(n!=null&&n>0&&!hid.contains(c.id)&&!(noAdult&&adult(c.name))) rows.add(new String[]{c.id,c.name,String.valueOf(n),""}); }
        Core.sortCategoryRows(rows,store.pref("sort_cats","original"),pinned);
        for(int i=pinned;i<rows.size();i++) rows.get(i)[2]=fmtN(Integer.parseInt(rows.get(i)[2]));
        Set<String> locked=active==null?new HashSet<>():store.lockedCats(active.id,kind);
        RecyclerView rv=new RecyclerView(this); Smooth.on(rv); rv.setLayoutManager(new LinearLayoutManager(this));
        rv.setPadding(dp(16),0,dp(16),dp(16)); rv.setClipToPadding(false);
        rv.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>(){
            @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p,int t){
                LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(14),0,dp(10),0);
                RecyclerView.LayoutParams lp=new RecyclerView.LayoutParams(-1,dp(54)); lp.bottomMargin=dp(8); r.setLayoutParams(lp);
                TextView badge=text("",12,MUT,true); badge.setGravity(Gravity.CENTER); badge.setId(1);
                r.addView(badge,new LinearLayout.LayoutParams(dp(34),dp(34)));
                TextView name=text("",15,TXT,true); name.setId(2); name.setPadding(dp(12),0,dp(8),0); name.setSingleLine(); name.setEllipsize(TextUtils.TruncateAt.END);
                r.addView(name,new LinearLayout.LayoutParams(0,-2,1));
                TextView cnt=text("",12,MUT,false); cnt.setId(3); cnt.setPadding(dp(9),dp(3),dp(9),dp(3)); cnt.setBackground(round(SURF2,dp(10),0,0));
                r.addView(cnt);
                ImageView ch=new ImageView(MainActivity.this); ch.setImageResource(R.drawable.ic_chevron); ch.setColorFilter(MUT);
                r.addView(ch,new LinearLayout.LayoutParams(dp(26),dp(18)));
                return new RecyclerView.ViewHolder(r){};
            }
            @Override public void onBindViewHolder(RecyclerView.ViewHolder h,int pos){
                String[] r=rows.get(pos); View v=h.itemView;
                v.setBackground(round(SURF,dp(14),pos==0?GOLD:LINE,1));
                TextView badge=v.findViewById(1); boolean sp=!r[3].isEmpty();
                badge.setBackground(round(sp?0x24F5B800:SURF2,dp(10),0,0));
                if(sp){ int ic=r[3].equals("fav")?R.drawable.ic_star:r[3].equals("recent")?R.drawable.ic_history:r[3].equals("new")?R.drawable.ic_rocket:(kind.equals("live")?R.drawable.ic_tv:R.drawable.ic_movie);
                    badge.setText(""); badge.setCompoundDrawablesWithIntrinsicBounds(null,null,null,null); badge.setBackground(layered(sp,ic)); }
                else if(adult(r[1])){ badge.setText("18+"); badge.setTextColor(Color.WHITE); badge.setBackground(round(0xFFE53935,dp(10),0,0)); }
                else { badge.setText(initials(r[1])); badge.setTextColor(MUT); }
                ((TextView)v.findViewById(2)).setText(r[1]);
                TextView c=v.findViewById(3); c.setText(r[2]); c.setVisibility(r[2].isEmpty()?View.GONE:View.VISIBLE);
                boolean lk=locked.contains(r[0]);
                ((TextView)v.findViewById(2)).setText(lk?"🔒 "+r[1]:r[1]);
                v.setOnClickListener(x->{ if(lk) askPin(()->push(()->showList(kind,r[0],r[1]))); else push(()->showList(kind,r[0],r[1])); });
                v.setOnLongClickListener(x->{ if(r[0].startsWith("__")) return false; catMenu(kind,r[0],r[1]); return true; });
            }
            @Override public int getItemCount(){ return rows.size(); }
        });
        return rv;
    }
    android.graphics.drawable.Drawable layered(boolean sp,int icon){
        android.graphics.drawable.Drawable bg=round(0x24F5B800,dp(10),0,0);
        android.graphics.drawable.Drawable ic=tint(icon,GOLD);
        android.graphics.drawable.LayerDrawable ld=new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{bg,ic});
        ld.setLayerInset(1,dp(8),dp(8),dp(8),dp(8));
        return ld;
    }

    // ================= LIST =================
    void showList(String kind,String catId,String title){
        LinearLayout col=vbox();
        List<Core.Item> items=sorted(itemsFor(kind,catId),catId);
        LinearLayout right=hbox();
        if(kind.equals("live")&&!items.isEmpty()&&isXtream()) right.addView(iconBtn(R.drawable.ic_guide,"TV guide",v->push(()->showGuide(title,items))));
        right.addView(iconBtn(R.drawable.ic_sort,"Sort",v->pickSort("Sort list","sort_items",new String[]{"original","name_asc","name_desc","newest","rating"},new String[]{"As the provider sends","Name A–Z","Name Z–A","Newest first","Best rated first"})));
        col.addView(topBar(title+(items.isEmpty()?"":" · "+fmtN(items.size())),true,right));
        FrameLayout body=new FrameLayout(this); col.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        body.addView(items.isEmpty()?emptyMsg(catId.equals("__fav")?"No favorites yet. Tap the heart on anything to add it.":catId.equals("__recent")?"Nothing watched yet":"Nothing in this category",null,null):itemsView(kind,items),new FrameLayout.LayoutParams(-1,-1));
        setScreen(col);
    }
    View itemsView(String kind,List<Core.Item> items){
        RecyclerView rv=new RecyclerView(this); Smooth.on(rv); rv.setClipToPadding(false);
        if(kind.equals("live")){
            rv.setLayoutManager(new LinearLayoutManager(this));
            rv.setPadding(0,0,0,dp(16));
            rv.setAdapter(new ChannelAdapter(items));
        } else {
            int w=getResources().getDisplayMetrics().widthPixels;
            int span=Math.max(3,(int)(w/getResources().getDisplayMetrics().density/130));
            rv.setLayoutManager(new GridLayoutManager(this,span));
            rv.setPadding(dp(10),dp(4),dp(10),dp(16));
            rv.setAdapter(new PosterAdapter(items,0,true));
        }
        return rv;
    }
    List<Core.Item> itemsFor(String kind,String catId){
        List<Core.Item> all=data.get(kind); if(all==null) all=new ArrayList<>();
        if(hideAdult()){ List<Core.Item> f=new ArrayList<>(all.size()); for(Core.Item it:all) if(!adult(it)) f.add(it); all=f; }
        switch(catId){
            case "__all": return all;
            case "__fav": return favItems(kind);
            case "__recent": return recentOf(kind);
            case "__new": return newest(all,200,false);
        }
        List<Core.Item> out=new ArrayList<>();
        for(Core.Item it:all) if(catId.equals(it.categoryId)) out.add(it);
        return out;
    }

    class ChannelAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder>{
        final List<Core.Item> items; ChannelAdapter(List<Core.Item> i){ items=i; }
        @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p,int t){
            LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(12),dp(8),dp(6),dp(8));
            r.setLayoutParams(new RecyclerView.LayoutParams(-1,dp(70))); r.setBackground(ripple());
            TextView num=text("",12,MUT,false); num.setId(1); num.setGravity(Gravity.END);
            r.addView(num,new LinearLayout.LayoutParams(dp(30),-2));
            FrameLayout lb=new FrameLayout(MainActivity.this); lb.setBackground(round(SURF2,dp(10),0,0));
            LinearLayout.LayoutParams ll=new LinearLayout.LayoutParams(dp(62),dp(46)); ll.leftMargin=dp(10); r.addView(lb,ll);
            ImageView logo=new ImageView(MainActivity.this); logo.setId(2); logo.setScaleType(ImageView.ScaleType.FIT_CENTER); logo.setPadding(dp(5),dp(5),dp(5),dp(5));
            lb.addView(logo,new FrameLayout.LayoutParams(-1,-1));
            LinearLayout tc=vbox(); tc.setPadding(dp(12),0,dp(6),0);
            TextView name=text("",15,TXT,true); name.setId(3); name.setSingleLine(); name.setEllipsize(TextUtils.TruncateAt.END);
            tc.addView(name);
            TextView now=text("",12,MUT,false); now.setId(5); now.setSingleLine(); now.setEllipsize(TextUtils.TruncateAt.END); now.setPadding(0,dp(4),0,dp(5));
            tc.addView(now);
            FrameLayout pb=new FrameLayout(MainActivity.this); pb.setId(6); pb.setBackground(round(LINE,dp(2),0,0));
            View fill=new View(MainActivity.this); fill.setId(7); fill.setBackground(round(GOLD,dp(2),0,0)); pb.addView(fill,new FrameLayout.LayoutParams(0,-1));
            tc.addView(pb,new LinearLayout.LayoutParams(-1,dp(3)));
            r.addView(tc,new LinearLayout.LayoutParams(0,-2,1));
            ImageView star=new ImageView(MainActivity.this); star.setId(4); star.setPadding(dp(12),dp(12),dp(12),dp(12));
            r.addView(star,new LinearLayout.LayoutParams(dp(46),dp(46)));
            return new RecyclerView.ViewHolder(r){};
        }
        @Override public void onBindViewHolder(RecyclerView.ViewHolder h,int pos){
            Core.Item it=items.get(pos); View v=h.itemView;
            ((TextView)v.findViewById(1)).setText(String.valueOf(pos+1));
            String rs=resOf(it.name);
            ((TextView)v.findViewById(3)).setText(rs.isEmpty()?it.name:resText(it.name,rs));
            bindNow(it,v.findViewById(5),v.findViewById(6),v.findViewById(7));
            ImageView logo=v.findViewById(2);
            if((it.logo==null||it.logo.trim().isEmpty())&&adult(it)){ logo.setTag(null); adultPlaceholder(logo); } else loadImage(it.logo,logo,240,R.drawable.ic_tv);
            ImageView star=v.findViewById(4); boolean fav=favSet().contains(it.key());
            star.setImageResource(fav?R.drawable.ic_star:R.drawable.ic_star_border); star.setColorFilter(fav?GOLD:MUT);
            star.setOnClickListener(x->{ toggleFav(it); notifyItemChanged(h.getBindingAdapterPosition()); });
            v.setOnClickListener(x->play(it,items,null));
            v.setOnLongClickListener(x->{ itemMenu(it); return true; });
        }
        @Override public int getItemCount(){ return items.size(); }
    }

    class PosterAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder>{
        final List<Core.Item> items; final int fixedW; final boolean grid;
        PosterAdapter(List<Core.Item> i,int w,boolean g){ items=i; fixedW=w; grid=g; }
        @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p,int t){
            LinearLayout c=vbox(); c.setPadding(dp(4),dp(4),dp(4),dp(8));
            c.setLayoutParams(new RecyclerView.LayoutParams(grid?-1:dp(fixedW+8),-2));
            FrameLayout card=new FrameLayout(MainActivity.this); card.setBackground(round(SURF,dp(14),0,0)); card.setClipToOutline(true);
            card.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
            ImageView img=new ImageView(MainActivity.this); img.setId(1); img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            card.addView(img,new FrameLayout.LayoutParams(-1,-1));
            View shade=new View(MainActivity.this); shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x00000000,0x00000000,0xCC000000}));
            card.addView(shade,new FrameLayout.LayoutParams(-1,-1));
            TextView badge=text("",10,0xFF111111,true); badge.setId(2); badge.setPadding(dp(6),dp(2),dp(6),dp(2)); badge.setBackground(round(GOLD,dp(6),0,0));
            FrameLayout.LayoutParams bl=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.START); bl.setMargins(dp(7),dp(7),0,0); card.addView(badge,bl);
            TextView nm=text("",12,TXT,true); nm.setId(3); nm.setMaxLines(2); nm.setEllipsize(TextUtils.TruncateAt.END); nm.setPadding(dp(8),0,dp(8),dp(8)); nm.setShadowLayer(6,0,1,0x99000000);
            card.addView(nm,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
            View prog=new View(MainActivity.this); prog.setId(5); prog.setBackgroundColor(GOLD);
            card.addView(prog,new FrameLayout.LayoutParams(0,dp(3),Gravity.BOTTOM));
            int w=grid?-1:dp(fixedW);
            c.addView(card,new LinearLayout.LayoutParams(w,grid?dp(10):dp((int)(fixedW*1.46f))));
            TextView sub=text("",11,MUT,false); sub.setId(4); sub.setSingleLine(); sub.setEllipsize(TextUtils.TruncateAt.END); sub.setPadding(dp(2),dp(5),0,0);
            c.addView(sub);
            return new RecyclerView.ViewHolder(c){};
        }
        @Override public void onBindViewHolder(RecyclerView.ViewHolder h,int pos){
            Core.Item it=items.get(pos); View v=h.itemView;
            View card=((ViewGroup)v).getChildAt(0);
            if(grid){ int cw=v.getWidth()>0?v.getWidth()-dp(8):0;
                if(cw<=0){ RecyclerView rv=(RecyclerView)v.getParent(); int span=rv!=null&&rv.getLayoutManager() instanceof GridLayoutManager?((GridLayoutManager)rv.getLayoutManager()).getSpanCount():3;
                    int rw=rv!=null&&rv.getWidth()>0?rv.getWidth()-rv.getPaddingLeft()-rv.getPaddingRight():getResources().getDisplayMetrics().widthPixels-dp(20);
                    cw=rw/span-dp(8); }
                ViewGroup.LayoutParams lp=card.getLayoutParams(); lp.height=(int)(cw*1.46f); card.setLayoutParams(lp); }
            ImageView img=v.findViewById(1);
            poster(it,img,360);
            ((TextView)v.findViewById(3)).setText(cleanName(it.name));
            TextView badge=v.findViewById(2);
            String b=badgeOf(it); badge.setText(b); badge.setVisibility(b.isEmpty()?View.GONE:View.VISIBLE);
            ((TextView)v.findViewById(4)).setText(subLine(it));
            View prog=v.findViewById(5);
            long rp=store.resume(it.key()), rd=store.resumeDuration(it.key());
            double fr=Core.resumeFraction(rp,rd);
            FrameLayout.LayoutParams pl=(FrameLayout.LayoutParams)prog.getLayoutParams();
            int cardW=grid?Math.max(card.getLayoutParams().height*100/146,1):dp(fixedW);
            pl.width=fr>0.01?(int)(cardW*fr):0; prog.setLayoutParams(pl);
            v.setOnClickListener(x->open(it,items));
            v.setOnLongClickListener(x->{ itemMenu(it); return true; });
        }
        @Override public int getItemCount(){ return items.size(); }
    }
    void itemMenu(Core.Item it){
        boolean fav=favSet().contains(it.key());
        if("live".equals(it.kind)){
            dialog().setTitle(it.name).setItems(new String[]{"Play","Group play (up to 4)",fav?"Remove from Favorites":"Add to Favorites"},(d,w)->{
                if(w==0) play(it,null,null); else if(w==1) groupPlay(it); else { toggleFav(it); changed(); } }).show();
            return;
        }
        if("series".equals(it.kind)){
            dialog().setTitle(cleanName(it.name)).setItems(new String[]{"Open",fav?"Remove from Favorites":"Add to Favorites"},(d,w)->{
                if(w==0) push(()->showSeries(it)); else toggleFav(it); }).show();
            return;
        }
        dialog().setTitle(cleanName(it.name)).setItems(new String[]{"Play","Details","Download",fav?"Remove from Favorites":"Add to Favorites"},(d,w)->{
            if(w==0) play(it,null,null); else if(w==1) push(()->showMovie(it)); else if(w==2) download(it,it.name,"movie"); else toggleFav(it); }).show();
    }
    /** Resolution from the name only (no data spent): 4K / 2K / 1080 / 720 / 480. */
    static String resOf(String name){
        if(name==null) return "";
        String n=name.toUpperCase(Locale.US);
        if(n.matches(".*(\\b4K\\b|\\bUHD\\b|2160P?|\\b8K\\b).*")) return n.contains("8K")?"8K":"4K";
        if(n.matches(".*(\\b2K\\b|1440P?|\\bQHD\\b).*")) return "2K";
        if(n.matches(".*(\\bFHD\\b|1080[PI]?|FULL ?HD).*")) return "1080";
        if(n.matches(".*(720P?|\\bHD\\b|\\bHQ\\b).*")) return "720";
        if(n.matches(".*(480P?|576P?|\\bSD\\b|\\bLQ\\b).*")) return "480";
        return "";
    }
    /** 2–4 channels on one screen (landscape); tap a box to hear it, double tap opens it full. */
    List<Core.Item> groupList;
    void groupPlay(Core.Item first){
        List<Core.Item> pool=new ArrayList<>();
        List<Core.Item> same=itemsFor("live",first.categoryId==null?"__all":first.categoryId);
        for(Core.Item x:same) if(!x.key().equals(first.key())&&pool.size()<300) pool.add(x);
        if(pool.isEmpty()){ toast("No other channels in this category"); return; }
        String[] names=new String[pool.size()]; boolean[] sel=new boolean[pool.size()];
        for(int i=0;i<names.length;i++) names[i]=pool.get(i).name;
        dialog().setTitle("Pick 1–3 more channels").setMultiChoiceItems(names,sel,(d,w,c)->{
                int n=0; for(boolean b:sel) if(b) n++;
                if(c&&n>3){ sel[w]=false; ((AlertDialog)d).getListView().setItemChecked(w,false); toast("Up to 4 channels"); } })
            .setPositiveButton("Start",(d,w)->{
                ArrayList<String> u=new ArrayList<>(), t=new ArrayList<>(); groupList=new ArrayList<>();
                u.add(first.url); t.add(first.name); groupList.add(first);
                for(int i=0;i<sel.length;i++) if(sel[i]){ u.add(pool.get(i).url); t.add(pool.get(i).name); groupList.add(pool.get(i)); }
                if(u.size()<2){ toast("Pick at least one more channel"); return; }
                Core.MultiHolder.urls=u; Core.MultiHolder.titles=t; Core.MultiHolder.ua=active==null?null:active.ua();
                ArrayList<String> cu=new ArrayList<>(), ct=new ArrayList<>(); for(Core.Item x:same){ cu.add(x.url); ct.add(x.name); }
                Core.MultiHolder.choiceUrls=cu; Core.MultiHolder.choiceTitles=ct;
                try{ startActivityForResult(new Intent(this,MultiViewActivity.class),44); }catch(Throwable e){ toast("Group play could not start"); }
            }).setNegativeButton("Cancel",null).show();
    }
    String badgeOf(Core.Item it){
        String n=it.name==null?"":it.name.toUpperCase(Locale.US);
        String r=resOf(it.name); if(!r.isEmpty()&&!r.equals("720")&&!r.equals("480")) return r.equals("1080")?"FHD":r;
        if(it.added>0&&System.currentTimeMillis()/1000-it.added<14L*86400) return "NEW";
        return r.isEmpty()?"":r.equals("720")?"HD":"SD";
    }
    /** Name + a small gold resolution chip. */
    CharSequence resText(String name,String res){
        String lbl=res.equals("1080")?"FHD":res.equals("720")?"HD":res.equals("480")?"SD":res;
        android.text.SpannableStringBuilder b=new android.text.SpannableStringBuilder(name+"  "+lbl);
        int st=name.length()+2;
        b.setSpan(new android.text.style.ForegroundColorSpan(GOLD),st,b.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new android.text.style.RelativeSizeSpan(0.75f),st,b.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new android.text.style.StyleSpan(Typeface.BOLD),st,b.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return b;
    }
    String subLine(Core.Item it){
        StringBuilder sb=new StringBuilder();
        String y=yearOf(it.name); if(!y.isEmpty()) sb.append(y);
        try{ double r=Double.parseDouble(it.rating); if(r>0){ if(sb.length()>0) sb.append(" · "); sb.append("★ ").append(String.format(Locale.US,"%.1f",r)); } }catch(Exception ignored){}
        if(sb.length()==0&&it.category!=null) sb.append(it.category);
        return sb.toString();
    }

    // ================= OPEN / DETAILS =================
    void open(Core.Item it,List<Core.Item> list){
        if("series".equals(it.kind)) push(()->showSeries(it));
        else play(it,list,null); // movies play straight away; hold for details
    }
    void showMovie(Core.Item it){
        ScrollView sv=new ScrollView(this); sv.setVerticalScrollBarEnabled(false);
        LinearLayout col=vbox(); col.setPadding(0,0,0,dp(24)); sv.addView(col);
        FrameLayout head=new FrameLayout(this); col.addView(head,new LinearLayout.LayoutParams(-1,dp(320)));
        ImageView back=new ImageView(this); back.setScaleType(ImageView.ScaleType.CENTER_CROP); back.setAlpha(0.45f);
        head.addView(back,new FrameLayout.LayoutParams(-1,-1)); poster(it,back,720);
        View shade=new View(this); shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x66000000,0x00000000,BG}));
        head.addView(shade,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout bar=hbox(); bar.setPadding(dp(4),dp(4),dp(4),0);
        bar.addView(iconBtn(R.drawable.ic_back,"Back",v->onBackPressed()));
        bar.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        ImageView favB=iconBtn(favSet().contains(it.key())?R.drawable.ic_heart:R.drawable.ic_heart_border,"Favorite",null);
        favB.setOnClickListener(v->{ toggleFav(it); favB.setImageResource(favSet().contains(it.key())?R.drawable.ic_heart:R.drawable.ic_heart_border); });
        bar.addView(favB); head.addView(bar,new FrameLayout.LayoutParams(-1,-2));
        LinearLayout row=hbox(); row.setGravity(Gravity.BOTTOM); row.setPadding(dp(16),0,dp(16),dp(8));
        FrameLayout pc=new FrameLayout(this); pc.setBackground(round(SURF,dp(12),0,0)); pc.setClipToOutline(true); pc.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        ImageView pimg=new ImageView(this); pimg.setScaleType(ImageView.ScaleType.CENTER_CROP); pc.addView(pimg,new FrameLayout.LayoutParams(-1,-1)); poster(it,pimg,360);
        row.addView(pc,new LinearLayout.LayoutParams(dp(110),dp(160)));
        LinearLayout tcol=vbox(); tcol.setPadding(dp(14),0,0,dp(4));
        TextView t=text(cleanName(it.name),22,TXT,true); t.setMaxLines(3); tcol.addView(t);
        TextView meta=text(subLine(it),13,0xFFE5E5E5,false); meta.setPadding(0,dp(4),0,0); tcol.addView(meta);
        row.addView(tcol,new LinearLayout.LayoutParams(0,-2,1));
        head.addView(row,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        // actions
        LinearLayout acts=hbox(); acts.setPadding(dp(16),dp(10),dp(16),0);
        long rp=store.resume(it.key()), rd=store.resumeDuration(it.key());
        boolean canResume=Core.resumeWorthwhile(rp,rd);
        TextView play=goldButton(canResume?"Resume "+Core.formatClock(rp):"Play");
        playIcon(play); play.setCompoundDrawablePadding(dp(6));
        play.setOnClickListener(v->play(it,null,null));
        acts.addView(play,new LinearLayout.LayoutParams(0,dp(50),1));
        ImageView dl=squareBtn(R.drawable.ic_download,"Download"); dl.setOnClickListener(v->download(it,it.name,"movie"));
        LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(dp(50),dp(50)); dlp.leftMargin=dp(10); acts.addView(dl,dlp);
        col.addView(acts);
        if(canResume){ View pb=progressLine(Core.resumeFraction(rp,rd)); LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-1,dp(4)); l.setMargins(dp(16),dp(12),dp(16),0); col.addView(pb,l);
            TextView left=text(Core.formatRemaining(rp,rd),12,MUT,false); left.setPadding(dp(16),dp(6),dp(16),0); col.addView(left); }
        TextView info=text("",14,0xFFD5D7DC,false); info.setLineSpacing(dp(3),1f); info.setPadding(dp(16),dp(16),dp(16),0); col.addView(info);
        if(active!=null&&"xtream".equals(active.type)){
            info.setText("Loading details…");
            final Core.Playlist p=active;
            io.execute(()->{ String[] r=new Core.Xtream(p).vodInfo(it.id); ui.post(()->info.setText(r[0].isEmpty()?"":r[0])); });
        }
        // more like this
        List<Core.Item> same=new ArrayList<>();
        for(Core.Item x:itemsFor("movie",it.categoryId)) if(!x.key().equals(it.key())&&same.size()<20) same.add(x);
        addRow(col,"More like this",same,null);
        setScreen(sv);
    }
    void showSeries(Core.Item it){
        LinearLayout outer=vbox();
        ScrollView sv=new ScrollView(this); sv.setVerticalScrollBarEnabled(false);
        outer.addView(sv,new LinearLayout.LayoutParams(-1,-1));
        LinearLayout col=vbox(); col.setPadding(0,0,0,dp(24)); sv.addView(col);
        FrameLayout head=new FrameLayout(this); col.addView(head,new LinearLayout.LayoutParams(-1,dp(260)));
        ImageView back=new ImageView(this); back.setScaleType(ImageView.ScaleType.CENTER_CROP); back.setAlpha(0.5f);
        head.addView(back,new FrameLayout.LayoutParams(-1,-1)); poster(it,back,720);
        View shade=new View(this); shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x66000000,0x00000000,BG}));
        head.addView(shade,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout bar=hbox(); bar.setPadding(dp(4),dp(4),dp(4),0);
        bar.addView(iconBtn(R.drawable.ic_back,"Back",v->onBackPressed()));
        bar.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        ImageView favB=iconBtn(favSet().contains(it.key())?R.drawable.ic_heart:R.drawable.ic_heart_border,"Favorite",null);
        favB.setOnClickListener(v->{ toggleFav(it); favB.setImageResource(favSet().contains(it.key())?R.drawable.ic_heart:R.drawable.ic_heart_border); });
        bar.addView(favB); head.addView(bar,new FrameLayout.LayoutParams(-1,-2));
        LinearLayout tl=vbox(); tl.setPadding(dp(16),0,dp(16),dp(12));
        TextView t=text(cleanName(it.name),26,TXT,true); t.setMaxLines(2); tl.addView(t);
        tl.addView(text(subLine(it),13,0xFFE5E5E5,false));
        head.addView(tl,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        TextView cont=goldButton("Loading episodes…");
        LinearLayout.LayoutParams cl=new LinearLayout.LayoutParams(-1,dp(50)); cl.setMargins(dp(16),dp(6),dp(16),dp(8)); col.addView(cont,cl);
        HorizontalScrollView seasonsSv=new HorizontalScrollView(this); seasonsSv.setHorizontalScrollBarEnabled(false);
        LinearLayout seasons=hbox(); seasons.setPadding(dp(16),dp(4),dp(16),dp(8)); seasonsSv.addView(seasons); col.addView(seasonsSv);
        LinearLayout eps=vbox(); eps.setPadding(dp(16),0,dp(16),0); col.addView(eps);
        setScreen(outer);
        if(active==null||!"xtream".equals(active.type)){ cont.setText("Episodes need an Xtream playlist"); return; }
        final Core.Playlist p=active;
        io.execute(()->{
            List<Core.Item> list; String err=null;
            try{ list=new Core.Xtream(p).episodes(it.id,it.name); }catch(Exception e){ list=new ArrayList<>(); err=e.getMessage(); }
            final List<Core.Item> all=list; final String fe=err;
            ui.post(()->{
                if(!cont.isAttachedToWindow()) return;
                if(all.isEmpty()){ cont.setText(fe==null?"No episodes yet":"Episodes could not load"); return; }
                List<Integer> sn=new ArrayList<>(); for(Core.Item e:all) if(!sn.contains(e.season)) sn.add(e.season);
                String last=store.seriesLast(it.key());
                int idx=Core.chooseEpisodeIndex(all,Core.seriesLastEpisodeId(last),x->store.resume(x.key()),x->store.resumeDuration(x.key()));
                if(idx<0||idx>=all.size()) idx=0;
                Core.Item next=all.get(idx);
                long rp=store.resume(next.key()), rd=store.resumeDuration(next.key());
                String lbl=Core.episodeLabel(next.season,next.episodeNum);
                cont.setText((last!=null&&!last.isEmpty()?"Continue ":"Play ")+lbl+(Core.resumeWorthwhile(rp,rd)?" · "+Core.formatRemaining(rp,rd):""));
                playIcon(cont);
                cont.setOnClickListener(v->play(next,all,it));
                int[] cur={next.season};
                Runnable[] draw=new Runnable[1];
                draw[0]=()->{
                    seasons.removeAllViews();
                    for(int s:sn){ TextView chip=chip("Season "+s,s==cur[0]); chip.setOnClickListener(v->{ cur[0]=s; draw[0].run(); });
                        LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-2,dp(36)); l.rightMargin=dp(8); seasons.addView(chip,l); }
                    eps.removeAllViews();
                    for(Core.Item e:all) if(e.season==cur[0]) eps.addView(episodeRow(e,all,it));
                };
                draw[0].run();
            });
        });
    }
    View episodeRow(Core.Item e,List<Core.Item> all,Core.Item series){
        LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(0,dp(8),0,dp(8)); r.setBackground(ripple());
        FrameLayout th=new FrameLayout(this); th.setBackground(round(SURF,dp(12),0,0)); th.setClipToOutline(true); th.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        ImageView img=new ImageView(this); img.setScaleType(ImageView.ScaleType.CENTER_CROP); th.addView(img,new FrameLayout.LayoutParams(-1,-1));
        poster(e,img,320);
        TextView en=text("E"+e.episodeNum,11,TXT,true); en.setShadowLayer(6,0,1,0xCC000000); FrameLayout.LayoutParams el=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.START); el.setMargins(dp(8),0,0,dp(6)); th.addView(en,el);
        long rp=store.resume(e.key()), rd=store.resumeDuration(e.key()); double fr=Core.resumeFraction(rp,rd);
        boolean watched=store.isWatched(e.key());
        if(fr>0.01||watched){ View pb=new View(this); pb.setBackgroundColor(GOLD); th.addView(pb,new FrameLayout.LayoutParams((int)(dp(128)*(watched?1:fr)),dp(3),Gravity.BOTTOM)); }
        r.addView(th,new LinearLayout.LayoutParams(dp(128),dp(74)));
        LinearLayout tc=vbox(); tc.setPadding(dp(12),0,dp(6),0);
        String title=episodeTitle(e,series);
        TextView t=text(title,14,TXT,true); t.setMaxLines(2); t.setEllipsize(TextUtils.TruncateAt.END); tc.addView(t);
        tc.addView(text(Core.episodeLabel(e.season,e.episodeNum)+(watched?" · Watched":fr>0.01?" · "+Core.formatRemaining(rp,rd):""),12,MUT,false));
        r.addView(tc,new LinearLayout.LayoutParams(0,-2,1));
        ImageView dl=iconBtn(R.drawable.ic_download,"Download",v->download(e,cleanName(series.name)+" "+Core.episodeLabel(e.season,e.episodeNum),"episode"));
        dl.setColorFilter(MUT); r.addView(dl);
        r.setOnClickListener(v->play(e,all,series));
        return r;
    }

    // ================= PLAY / DOWNLOAD =================
    void play(Core.Item it,List<Core.Item> queue,Core.Item seriesItem){
        if(it.url==null||it.url.trim().isEmpty()){ toast("This link is empty. Refresh the playlist."); return; }
        store.addRecent(it.key()); store.addView(it.key());
        if(seriesItem!=null) store.addRecent(seriesItem.key());
        Intent in=new Intent(this,PlayerActivity.class);
        in.putExtra("url",it.url); in.putExtra("title",seriesItem!=null?cleanName(seriesItem.name)+" · "+Core.episodeLabel(it.season,it.episodeNum):it.name);
        in.putExtra("kind",it.kind); in.putExtra("key",it.key()); in.putExtra("streamId",it.id);
        in.putExtra("logo",it.logo==null?"":it.logo); in.putExtra("archive",it.archive);
        in.putExtra("noMini",true);
        if(active!=null){
            in.putExtra("playlistId",active.id); in.putExtra("playlistName",active.name); in.putExtra("userAgent",active.ua());
            if("xtream".equals(active.type)){
                in.putExtra("server",active.server); in.putExtra("user",active.user); in.putExtra("pass",active.pass);
                if("movie".equals(it.kind)||"live".equals(it.kind)){ in.putExtra("iServer",active.server); in.putExtra("iUser",active.user); in.putExtra("iPass",active.pass); }
            }
        }
        if(queue!=null&&queue.size()>1&&("live".equals(it.kind)||"episode".equals(it.kind))){
            ArrayList<String> urls=new ArrayList<>(),titles=new ArrayList<>(),ids=new ArrayList<>(),keys=new ArrayList<>(),kinds=new ArrayList<>(),logos=new ArrayList<>();
            ArrayList<Integer> seasons=new ArrayList<>(),epNums=new ArrayList<>(),archives=new ArrayList<>();
            int pos=0; for(int i=0;i<queue.size();i++) if(queue.get(i).key().equals(it.key())){ pos=i; break; }
            int cap="live".equals(it.kind)?500:2000;
            int from=Math.max(0,Math.min(pos-100,Math.max(0,queue.size()-cap)));
            for(int i=from;i<queue.size()&&urls.size()<cap;i++){
                Core.Item q=queue.get(i);
                urls.add(q.url); titles.add(q.name); ids.add(q.id); keys.add(q.key()); kinds.add(q.kind); logos.add(q.logo==null?"":q.logo);
                int[] se=q.season>0||q.episodeNum>0?new int[]{q.season,q.episodeNum}:Core.parseSeasonEpisode(q.name);
                seasons.add(se[0]); epNums.add(se[1]); archives.add(q.archive);
            }
            Core.QueueHolder.urls=urls; Core.QueueHolder.titles=titles; Core.QueueHolder.ids=ids; Core.QueueHolder.keys=keys;
            Core.QueueHolder.kinds=kinds; Core.QueueHolder.logos=logos; Core.QueueHolder.seasons=seasons; Core.QueueHolder.episodes=epNums;
            Core.QueueHolder.index=pos-from; Core.QueueHolder.archives=archives; Core.QueueHolder.token=System.nanoTime();
            in.putExtra("qToken",Core.QueueHolder.token); in.putExtra("qIndex",pos-from);
            if(seriesItem!=null){ in.putExtra("seriesTitle",seriesItem.name); in.putExtra("seriesKey",seriesItem.key()); }
        }
        try{ startActivity(in); }catch(Throwable e){ toast("Video could not start"); }
    }
    void download(Core.Item it,String title,String kind){
        if(it.url==null||it.url.isEmpty()){ toast("No link to download"); return; }
        if(Build.VERSION.SDK_INT>=33&&Downloads.needsNotificationPermission(this))
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},5);
        if(Downloads.needsStoragePermission(this)){
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},6);
            toast("Allow storage, then tap download again"); return;
        }
        Core.Playlist p=active;
        Downloads.get(this).enqueue(title,kind,it.url,p==null?null:p.ua(),p==null?"":p.id,p==null?"":p.name,it.key(),it.logo);
        toast("Downloading. You can watch it in Downloads while it saves.");
    }

    // ================= DOWNLOADS =================
    final java.util.LinkedHashSet<String> dlSel=new java.util.LinkedHashSet<>(); Runnable dlRedraw=()->{};
    /** Selecting downloads: "d:<id>" for files, "y:<id>" for link/page videos. */
    void toggleSel(String k){ if(!dlSel.remove(k)) dlSel.add(k); dlSig=""; dlRedraw.run(); }
    View selectBar(List<Downloads.Entry> list){
        LinearLayout bar=vbox(); bar.setPadding(dp(14),dp(12),dp(10),dp(12)); bar.setBackground(round(SURF,dp(16),GOLD,1));
        LinearLayout top=hbox(); top.setGravity(Gravity.CENTER_VERTICAL);
        TextView n=text(dlSel.size()+" selected",15,TXT,true); top.addView(n,new LinearLayout.LayoutParams(0,-2,1));
        top.addView(iconBtn(R.drawable.ic_close,"Done",v->{ dlSel.clear(); dlRedraw.run(); })); bar.addView(top);
        LinearLayout acts=hbox(); acts.setPadding(0,dp(8),0,0);
        String[][] a={{"Select all","all"},{"Clear history","clear"},{"Delete files","del"}};
        for(String[] x:a){ TextView b=text(x[0],13,x[1].equals("del")?0xFFF87171:GOLD,true); b.setGravity(Gravity.CENTER); b.setPadding(dp(6),dp(8),dp(6),dp(8)); b.setBackground(round(SURF2,dp(12),0,0));
            b.setOnClickListener(v->{
                if(x[1].equals("all")){ for(Downloads.Entry e:list) dlSel.add("d:"+e.id); dlSig=""; dlRedraw.run(); }
                else if(x[1].equals("clear")) confirm("Remove "+dlSel.size()+" from the list? The files stay in Download/ReXIPTV.","Clear",()->removeSelected(false));
                else confirm("Delete "+dlSel.size()+" downloads and their files from your phone?","Delete",()->removeSelected(true)); });
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1); lp.rightMargin=dp(6); acts.addView(b,lp); }
        bar.addView(acts);
        LinearLayout.LayoutParams bl=new LinearLayout.LayoutParams(-1,-2); bl.bottomMargin=dp(12); bar.setLayoutParams(bl);
        return bar;
    }
    void removeSelected(boolean files){
        Downloads dm=Downloads.get(this); List<String> ks=new ArrayList<>(dlSel); dlSel.clear();
        for(String k:ks){ if(!k.startsWith("d:")) continue; String id=k.substring(2); if(files) dm.delete(id); else dm.forget(id); }
        dlSig=""; dlRedraw.run(); toast(files?"Deleted":"Removed from the list");
    }
    /** 0 = downloads, then the websites part: 1 websites, 2 favorites, 3 recent. */
    int dlTab=0; WebTabs webTab;
    View downloadTabs(){
        LinearLayout bar=hbox(); bar.setPadding(dp(4),dp(4),dp(4),dp(4)); bar.setBackground(round(SURF,dp(16),0,0));
        String[] names={"Downloads","Websites","Favorites","Recent"};
        int[] icons={R.drawable.ic_l_download,R.drawable.ic_l_globe,R.drawable.ic_heart_border,R.drawable.ic_history};
        for(int i=0;i<names.length;i++){ final int k=i; boolean on=i==dlTab;
            LinearLayout b=vbox(); b.setGravity(Gravity.CENTER); b.setContentDescription(names[i]);
            if(on) b.setBackground(round(GOLD,dp(13),0,0)); else b.setBackground(ripple());
            ImageView iv=new ImageView(this); iv.setImageResource(icons[i]); iv.setColorFilter(on?0xFF111111:MUT); b.addView(iv,new LinearLayout.LayoutParams(dp(18),dp(18)));
            TextView t=text(names[i],11,on?0xFF111111:MUT,true); t.setSingleLine(); t.setPadding(0,dp(4),0,0); b.addView(t,new LinearLayout.LayoutParams(-2,-2));
            b.setOnClickListener(v->{ if(dlTab==k) return; int d=k>dlTab?1:-1; dlTab=k; showDownloads();
                if(!LOW&&screenView() instanceof ViewGroup){ ViewGroup g=(ViewGroup)screenView(); // the title and the tabs stay still, what is under them glides in
                    for(int x=2;x<g.getChildCount();x++){ View c=g.getChildAt(x); c.setAlpha(0f); c.setTranslationX(d*dp(30)); c.animate().alpha(1f).translationX(0).setDuration(200).setInterpolator(new android.view.animation.DecelerateInterpolator()).start(); } } });
            bar.addView(b,new LinearLayout.LayoutParams(0,dp(50),1)); }
        LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-1,-2); l.setMargins(dp(16),0,dp(16),dp(12)); bar.setLayoutParams(l);
        return bar;
    }
    /** Which downloads show: 0 all, 1 going on, 2 finished, 3 stopped. */
    int dlFilter=0;
    static boolean dlShows(Downloads.Entry e,int f){
        boolean going=e.active()||Downloads.WAITING.equals(e.status)||!e.stage.isEmpty(), done=Downloads.DONE.equals(e.status);
        return f==0||(f==1?going:f==2?done&&!going:!going&&!done);
    }
    void showDownloads(){
        LinearLayout col=vbox();
        if(dlTab>0){
            WebTabs w=new WebTabs(this,dlTab);
            col.addView(topBar(dlTab==1?"Websites":dlTab==2?"Favorites":"Recently watched",false,w.topButtons())); col.addView(downloadTabs());
            col.addView(w.view(),new LinearLayout.LayoutParams(-1,0,1));
            setScreen(col); webTab=w;
            if(!stack.isEmpty()) stack.get(stack.size()-1).keep=false;
            return;
        }
        Downloads dm=Downloads.get(this);
        col.addView(topBar("Downloads",false,iconBtn(R.drawable.ic_more,"Download options",v->downloadsMenu()))); col.addView(downloadTabs());
        // one card for everything that runs: speed, how much is left and when it is done
        LinearLayout sum=hbox(); sum.setGravity(Gravity.CENTER_VERTICAL); sum.setPadding(dp(16),dp(12),dp(8),dp(12));
        GradientDrawable sg=round(SURF,dp(18),0,0); sum.setBackground(sg);
        LinearLayout sc=vbox(); TextView big=text("",20,TXT,true), small=text("",12,MUT,false); small.setPadding(0,dp(4),0,0); small.setSingleLine(); small.setEllipsize(TextUtils.TruncateAt.END);
        sc.addView(big); sc.addView(small); sum.addView(sc,new LinearLayout.LayoutParams(0,-2,1));
        ImageView all=iconBtn(R.drawable.ic_pause,"Pause all",v->{}); all.setColorFilter(0xFF111111); all.setBackground(round(GOLD,dp(21),0,0)); all.setPadding(dp(11),dp(11),dp(11),dp(11));
        LinearLayout.LayoutParams al=new LinearLayout.LayoutParams(dp(42),dp(42)); al.rightMargin=dp(6); sum.addView(all,al);
        LinearLayout.LayoutParams sl=new LinearLayout.LayoutParams(-1,-2); sl.setMargins(dp(16),0,dp(16),dp(10)); col.addView(sum,sl);
        android.widget.HorizontalScrollView chipBar=new android.widget.HorizontalScrollView(this); chipBar.setHorizontalScrollBarEnabled(false);
        LinearLayout chips=hbox(); chips.setPadding(dp(16),0,dp(8),dp(12)); chipBar.addView(chips); col.addView(chipBar);
        final TextView[] chip=new TextView[4];
        FrameLayout body=new FrameLayout(this); col.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        long[] lastDraw={0};
        Runnable[] drawRef=new Runnable[1];
        Runnable draw=()->{
            lastDraw[0]=System.currentTimeMillis();
            dlRedraw=drawRef[0];
            List<Downloads.Entry> list=dm.list();
            int act=0,wait=0,halt=0; long left=0; double bps=0; boolean known=true; int[] n=new int[4];
            for(Downloads.Entry e:list){
                for(int f=0;f<4;f++) if(dlShows(e,f)) n[f]++;
                if(Downloads.DOWNLOADING.equals(e.status)){ act++; long t=e.total>0?e.total:e.estTotal; if(t>0) left+=Math.max(0,t-e.downloaded); else known=false; bps+=e.speedBps; }
                else if(Downloads.QUEUED.equals(e.status)||Downloads.WAITING.equals(e.status)) wait++;
                else if(Downloads.PAUSED.equals(e.status)||Downloads.FAILED.equals(e.status)) halt++; }
            long free=0; try{ free=new android.os.StatFs(android.os.Environment.getExternalStorageDirectory().getPath()).getAvailableBytes(); }catch(Throwable ignored){}
            String sp=Downloads.formatSpeed(bps);
            big.setText(act>0?(sp.isEmpty()?"Connecting…":sp):wait>0?"Waiting":Downloads.formatSizeLabel(free,false)+" free"); big.setTextColor(act>0?GOLD:TXT);
            small.setText(act>0?act+" downloading"+(wait>0?" · "+wait+" waiting":"")+(left>0&&known&&bps>1?" · "+Core.formatFileSize(left)+" left · "+Downloads.clock((long)(left/bps)):"")
                :wait>0?wait+" waiting to start":halt>0?halt+" stopped. Tap to go on":n[2]>0?n[2]+" saved in Download/ReXIPTV":"Nothing is downloading");
            final boolean run=act+wait>0; all.setVisibility(run||halt>0?View.VISIBLE:View.GONE);
            all.setImageResource(run?R.drawable.ic_pause:R.drawable.ic_play); all.setContentDescription(run?"Pause all":"Resume all"); all.setOnClickListener(v->{ if(run) dm.pauseAll(); else dm.resumeAll(); });
            String[] names={"All","Downloading","Finished","Stopped"};
            for(int f=0;f<4;f++){ final int k=f; boolean on=f==dlFilter;
                if(chip[f]==null){ TextView t=text("",13,MUT,true); t.setPadding(dp(14),dp(8),dp(14),dp(8)); t.setSingleLine(); LinearLayout.LayoutParams cl=new LinearLayout.LayoutParams(-2,-2); cl.rightMargin=dp(8); chips.addView(t,cl); chip[f]=t;
                    t.setOnClickListener(v->{ if(dlFilter==k) return; dlFilter=k; dlSig=""; dlRedraw.run(); }); }
                chip[f].setText(names[f]+(n[f]>0?"  "+n[f]:"")); chip[f].setTextColor(on?0xFF111111:MUT); chip[f].setBackground(round(on?GOLD:SURF,dp(16),0,0)); }
            chipBar.setVisibility(list.isEmpty()?View.GONE:View.VISIBLE);
            List<Downloads.Entry> show=new ArrayList<>(); for(Downloads.Entry e:list) if(dlShows(e,dlFilter)) show.add(e);
            StringBuilder sig=new StringBuilder().append(dlSel.size()).append('|').append(dlFilter);
            for(Downloads.Entry e:show) sig.append(e.id).append(e.status).append(e.stage.isEmpty()).append(dlSel.contains("d:"+e.id)).append(e.fileName).append(e.logo).append(';');
            if(sig.toString().equals(dlSig)&&body.getChildCount()>0){ // same rows: only texts and bars move (no flicker while scrolling)
                for(Downloads.Entry e:show){ View[] u=dlUi.get("d:"+e.id); if(u!=null) dlTexts(e,u); }
                return;
            }
            dlSig=sig.toString(); dlUi.clear();
            int keepY=0; if(body.getChildCount()>0&&body.getChildAt(0) instanceof ScrollView) keepY=body.getChildAt(0).getScrollY();
            ScrollView sv=new ScrollView(this); LinearLayout l=vbox(); l.setPadding(dp(16),0,dp(16),dp(16)); sv.addView(l);
            final int ky=keepY; sv.post(()->sv.scrollTo(0,ky));
            if(!dlSel.isEmpty()) l.addView(selectBar(show));
            try{ android.os.PowerManager pm=(android.os.PowerManager)getSystemService(POWER_SERVICE);
                if(pm!=null&&!pm.isIgnoringBatteryOptimizations(getPackageName())&&!"1".equals(store.pref("dl_batt_hide","0"))&&!list.isEmpty()){
                    LinearLayout bt=hbox(); bt.setGravity(Gravity.CENTER_VERTICAL); bt.setPadding(dp(14),dp(10),dp(6),dp(10)); bt.setBackground(round(SURF,dp(14),0,0));
                    TextView bx=text("Battery saving can stop downloads when the app is in the background.",12,MUT,false); bt.addView(bx,new LinearLayout.LayoutParams(0,-2,1));
                    TextView allow=text("Allow",13,GOLD,true); allow.setPadding(dp(10),dp(6),dp(10),dp(6));
                    allow.setOnClickListener(v->{ try{ startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,android.net.Uri.parse("package:"+getPackageName()))); }catch(Throwable t){ try{ startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }catch(Throwable ignored){} } });
                    bt.addView(allow); bt.addView(iconBtn(R.drawable.ic_close,"Hide",v->{ store.setPref("dl_batt_hide","1"); bt.setVisibility(View.GONE); }));
                    LinearLayout.LayoutParams bl=new LinearLayout.LayoutParams(-1,-2); bl.bottomMargin=dp(10); l.addView(bt,bl); } }catch(Throwable ignored){}
            if(show.isEmpty()){
                LinearLayout em=vbox(); em.setGravity(Gravity.CENTER_HORIZONTAL); em.setPadding(dp(24),dp(48),dp(24),0);
                ImageView iv=new ImageView(this); iv.setImageResource(R.drawable.ic_l_download); iv.setColorFilter(GOLD); iv.setPadding(dp(20),dp(20),dp(20),dp(20)); iv.setBackground(round((GOLD&0x00FFFFFF)|0x22000000,dp(40),0,0)); em.addView(iv,new LinearLayout.LayoutParams(dp(80),dp(80)));
                TextView t=text(list.isEmpty()?"No downloads yet":"Nothing here",18,TXT,true); t.setPadding(0,dp(16),0,dp(8)); t.setGravity(Gravity.CENTER); em.addView(t);
                if(list.isEmpty()){ TextView t2=text("Open a movie, an episode or a website video and tap download.",13,MUT,false); t2.setGravity(Gravity.CENTER); em.addView(t2); }
                l.addView(em,new LinearLayout.LayoutParams(-1,-2)); }
            for(Downloads.Entry e:show) l.addView(downloadRow(e));
            int old=body.getChildCount(); body.addView(sv); if(old>0) body.removeViews(0,old);
        };
        drawRef[0]=draw;
        dlSig=""; draw.run();
        setScreen(col);
        dlListener=()->ui.post(()->{ if(System.currentTimeMillis()-lastDraw[0]>450) draw.run(); else { ui.removeCallbacks(draw); ui.postDelayed(draw,450); } });
        dm.addListener(dlListener);
        io.execute(()->dm.recheck());
        if(!stack.isEmpty()) stack.get(stack.size()-1).keep=false;
    }
    /** The three dots: the settings that matter while downloading, right here. */
    void downloadsMenu(){
        Downloads dm=Downloads.get(this);
        new IconSheet(this,false).head("Downloads","Saved in "+dm.downloadDirPath(),"","")
            .add(R.drawable.ic_play,"Resume all","",dm::resumeAll)
            .add(R.drawable.ic_pause,"Pause all","",dm::pauseAll)
            .add(R.drawable.ic_speed,"Speed limit",store.pref("dl_limit","Off"),()->pickDl("Speed limit","dl_limit","Off","Off","256 KB/s","512 KB/s","1 MB/s","2 MB/s","5 MB/s"))
            .add(R.drawable.ic_grid,"Downloads at the same time",store.pref("dl_slots","3"),()->pickDl("Downloads at the same time","dl_slots","3","1","2","3","4","5"))
            .add(R.drawable.ic_rocket,"Connections per download",store.pref("dl_threads","8")+" · more can be faster",()->pickDl("Connections per download","dl_threads","8","1","2","4","8","16"))
            .add(R.drawable.ic_shield,"Wi-Fi only",store.pref("dl_wifi_only","Off"),()->pickDl("Downloads on Wi-Fi only","dl_wifi_only","Off","Off","On"))
            .add(R.drawable.ic_movie,"Turn TS, FLV, AVI, MPEG into MP4",store.pref("dl_to_mp4","On"),()->pickDl("Turn TS, FLV, AVI, MPEG into MP4","dl_to_mp4","On","On","Off"))
            .danger(R.drawable.ic_delete,"Clear finished from the list","The files stay on your phone",()->confirm("Take finished downloads off the list? The files stay in Download/ReXIPTV.","Clear",()->{
                for(Downloads.Entry e:dm.list()) if((Downloads.DONE.equals(e.status)&&e.stage.isEmpty())||Downloads.MISSING.equals(e.status)) dm.forget(e.id); }))
            .show();
    }
    void pickDl(String title,String key,String def,String... opts){ pick(title,opts,store.pref(key,def),x->{ store.setPref(key,x); Downloads.get(this).settingsChanged(); }); }
    /** The moving texts of one download: 0 size and percent, 1 speed, 2 time left or state, 3 parts, 4 bar. */
    void dlTexts(Downloads.Entry e,View[] u){
        boolean done=Downloads.DONE.equals(e.status), missing=Downloads.MISSING.equals(e.status), bad=missing||Downloads.FAILED.equals(e.status), step=!e.stage.isEmpty();
        String size=Downloads.sizeText(e), ext=FileNames.ext(e.fileName).toUpperCase(Locale.US);
        ((TextView)u[0]).setText(done?size+(ext.isEmpty()?"":(size.isEmpty()?"":"  ·  ")+ext):size+(e.percent()>0?(size.isEmpty()?"":"  ·  ")+e.percent()+"%":""));
        TextView sp=(TextView)u[1]; sp.setText(Downloads.DOWNLOADING.equals(e.status)&&!step?Downloads.formatSpeed(e.speedBps):"");
        TextView st=(TextView)u[2]; String s=Downloads.stateText(e); st.setText(s); st.setTextColor(bad?0xFFF87171:step?GOLD:MUT); st.setVisibility(s.isEmpty()?View.GONE:View.VISIBLE);
        TextView pt=(TextView)u[3]; pt.setText(step?"":Downloads.partsText(e));
        boolean bar=!done&&!missing||step; u[4].setVisibility(bar?View.VISIBLE:View.GONE);
        if(bar) moveLine(u[4],"d"+e.id,step?Math.max(0,e.stagePct)/100.0:e.percent()/100.0);
    }
    View downloadRow(Downloads.Entry e){
        Downloads dm=Downloads.get(this);
        LinearLayout r=vbox(); r.setPadding(dp(10),dp(10),dp(10),dp(10)); r.setBackground(round(SURF,dp(18),0,0));
        LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,-2); rl.bottomMargin=dp(10); r.setLayoutParams(rl);
        LinearLayout top=hbox(); top.setGravity(Gravity.CENTER_VERTICAL); r.addView(top);
        FrameLayout th=new FrameLayout(this); th.setBackground(round(SURF2,dp(12),0,0)); th.setClipToOutline(true); th.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        ImageView img=new ImageView(this); img.setScaleType(ImageView.ScaleType.CENTER_CROP); th.addView(img,new FrameLayout.LayoutParams(-1,-1));
        if(e.web()&&e.logo.startsWith("http")) IconSheet.picture(this,e.logo,e.page.isEmpty()?e.referer:e.page,img,0); // a website's picture wants its page as referer
        else loadImage(e.logo,img,200,R.drawable.ic_movie);
        top.addView(th,e.web()?new LinearLayout.LayoutParams(dp(100),dp(58)):new LinearLayout.LayoutParams(dp(52),dp(72)));
        final boolean done=Downloads.DONE.equals(e.status), missing=Downloads.MISSING.equals(e.status), step=!e.stage.isEmpty();
        LinearLayout tc=vbox(); tc.setPadding(dp(12),0,dp(8),0);
        TextView t=text(e.title,14,TXT,true); t.setMaxLines(2); t.setEllipsize(TextUtils.TruncateAt.END); t.setLineSpacing(dp(2),1f); tc.addView(t);
        LinearLayout l1=hbox(); l1.setPadding(0,dp(6),0,0);
        TextView size=text("",12,TXT,false); size.setSingleLine(); size.setEllipsize(TextUtils.TruncateAt.END); l1.addView(size,new LinearLayout.LayoutParams(0,-2,1)); tc.addView(l1);
        top.addView(tc,new LinearLayout.LayoutParams(0,-2,1));
        String cat=Downloads.category(e.fileName); boolean media=cat.equals("Videos")||cat.equals("Music"), video=cat.equals("Videos");
        boolean app=FileNames.ext(e.fileName).matches("apk|xapk|apks|apkm");
        if(!media||(cat.equals("Music")&&e.logo.isEmpty())){ img.setImageResource(app?R.drawable.ic_download:cat.equals("Music")?R.drawable.ic_audio:R.drawable.ic_folder); img.setScaleType(ImageView.ScaleType.CENTER); img.setColorFilter(GOLD); }
        boolean run=Downloads.DOWNLOADING.equals(e.status)||Downloads.QUEUED.equals(e.status)||Downloads.WAITING.equals(e.status);
        if(missing){ TextView p=goldButton("Again"); p.setTextSize(13); p.setPadding(dp(14),0,dp(14),0); p.setOnClickListener(v->dm.redownload(e.id)); top.addView(p,new LinearLayout.LayoutParams(-2,dp(36))); }
        else if(done){ TextView p=goldButton(media?"Play":app?"Install":"Open"); p.setTextSize(13); p.setPadding(dp(16),0,dp(16),0); p.setOnClickListener(v->{ if(media) playDownloaded(e); else openDownloaded(e); });
            top.addView(p,new LinearLayout.LayoutParams(-2,dp(36))); }
        else if(!step){
            ImageView b=iconBtn(run?R.drawable.ic_pause:R.drawable.ic_play,run?"Pause":"Resume",v->{ if(run) dm.pause(e.id); else dm.resume(e.id); });
            b.setColorFilter(run?GOLD:0xFF111111); b.setPadding(dp(11),dp(11),dp(11),dp(11)); b.setBackground(round(run?(GOLD&0x00FFFFFF)|0x22000000:GOLD,dp(21),0,0));
            top.addView(b,new LinearLayout.LayoutParams(dp(42),dp(42))); }
        View line=smoothLine("d"+e.id,step?Math.max(0,e.stagePct)/100.0:e.percent()/100.0); LinearLayout.LayoutParams ll=new LinearLayout.LayoutParams(-1,dp(5)); ll.setMargins(dp(2),dp(10),dp(2),0); r.addView(line,ll);
        LinearLayout l2=hbox(); l2.setGravity(Gravity.CENTER_VERTICAL); l2.setPadding(dp(2),dp(7),dp(2),0);
        TextView state=text("",12,MUT,false); state.setMaxLines(2); state.setEllipsize(TextUtils.TruncateAt.END); l2.addView(state,new LinearLayout.LayoutParams(0,-2,1));
        TextView parts=text("",12,MUT,false); parts.setSingleLine(); parts.setPadding(dp(8),0,0,0); l2.addView(parts);
        TextView speed=text("",12,GOLD,true); speed.setSingleLine(); speed.setPadding(dp(10),0,0,0); l2.addView(speed);
        if((run||dm.partly(e))&&!done&&media&&!step){ TextView w=text("Watch",12,GOLD,true); w.setPadding(dp(12),dp(5),dp(12),dp(5)); w.setBackground(round((GOLD&0x00FFFFFF)|0x22000000,dp(12),0,0)); w.setOnClickListener(v->watchWhileDownloading(e));
            LinearLayout.LayoutParams wl=new LinearLayout.LayoutParams(-2,-2); wl.leftMargin=dp(10); l2.addView(w,wl); }
        r.addView(l2);
        View[] u={size,speed,state,parts,line}; dlUi.put("d:"+e.id,u); dlTexts(e,u);
        if(done&&!step&&Downloads.stateText(e).isEmpty()) l2.setVisibility(View.GONE);
        r.setOnLongClickListener(v->{
            if(!dlSel.isEmpty()){ toggleSel("d:"+e.id); return true; }
            IconSheet sh=new IconSheet(this,false).head(e.title,Downloads.statusLabel(e),e.web()?e.logo:"",e.page.isEmpty()?e.referer:e.page);
            if(done){ sh.add(media?R.drawable.ic_play:R.drawable.ic_folder,media?"Play":app?"Install":"Open","",()->{ if(media) playDownloaded(e); else openDownloaded(e); });
                sh.add(R.drawable.ic_external,"Open with another app","",()->openDownloaded(e));
                if(video&&!step){ if(!FileNames.ext(e.fileName).equalsIgnoreCase("mp4")) sh.add(R.drawable.ic_movie,"Turn into MP4","Plays on every phone and TV",()->dm.convertToMp4(e));
                    sh.add(R.drawable.ic_audio,"Save the sound (MP3)","A new file, the video stays",()->{ toast("Saving the sound. It will show in this list."); dm.saveSound(e.id); }); } }
            else if(!missing&&media) sh.add(R.drawable.ic_play,"Watch now","It keeps downloading",()->watchWhileDownloading(e));
            if(e.active()) sh.add(R.drawable.ic_pause,"Pause","",()->dm.pause(e.id));
            else if(!done&&!missing) sh.add(R.drawable.ic_l_download,"Resume","",()->dm.resume(e.id));
            sh.add(R.drawable.ic_info,"Details","",()->downloadDetails(e));
            sh.add(R.drawable.ic_check,"Select","Choose several downloads",()->toggleSel("d:"+e.id));
            if(e.web()&&e.page.startsWith("http")) sh.add(R.drawable.ic_l_globe,"Open page in browser","",()->startActivity(new Intent(this,com.rex.iptv.web.BrowserActivity.class).putExtra("url",e.page).putExtra("watch",true)));
            if(!e.url.isEmpty()&&!step){ sh.add(R.drawable.ic_refresh,"Download again","",()->confirm(done?"Download "+e.title+" again? The saved file is replaced.":"Download "+e.title+" again from the start?","Download again",()->dm.redownload(e.id)));
                sh.add(R.drawable.ic_l_link,"Copy link","",()->IconSheet.copy(this,Downloads.plainUrl(e.url))); }
            sh.danger(R.drawable.ic_delete,"Delete",done?"The file is removed from your phone too":"",()->confirm("Delete "+e.title+"?"+(done?" The file is removed from your phone too.":""),()->dm.delete(e.id)));
            sh.show(); return true; });
        r.setOnClickListener(v->{ if(!dlSel.isEmpty()){ toggleSel("d:"+e.id); return; } if(missing) dm.redownload(e.id); else if(done){ if(media) playDownloaded(e); else openDownloaded(e); } else if(media&&!step) watchWhileDownloading(e); });
        if(dlSel.contains("d:"+e.id)) r.setBackground(round(0x26F5B800,dp(18),GOLD,2));
        return r;
    }
    void downloadDetails(Downloads.Entry e){
        StringBuilder b=new StringBuilder();
        b.append("File\n").append(e.fileName).append("\n\nFolder\n").append(Downloads.get(this).downloadDirPath());
        String sz=Downloads.sizeText(e); if(!sz.isEmpty()) b.append("\n\nSize\n").append(sz);
        b.append("\n\nState\n").append(Downloads.statusLabel(e));
        String pt=Downloads.partsText(e); if(!pt.isEmpty()) b.append("\n").append(pt);
        if(e.createdAt>0) b.append("\n\nStarted\n").append(new java.text.SimpleDateFormat("d MMM yyyy, HH:mm",Locale.US).format(new java.util.Date(e.createdAt)));
        String from=e.web()?(e.page.isEmpty()?e.referer:e.page):e.playlistName; if(from!=null&&!from.isEmpty()) b.append("\n\nFrom\n").append(from);
        dialog().setTitle(e.title).setMessage(b.toString()).setPositiveButton("OK",null).show();
    }
    // ---- downloads from any link (yt-dlp) ----
    void watchWhileDownloading(Downloads.Entry e){
        Downloads dm=Downloads.get(this);
        boolean pieces=e.partProgress!=null&&!e.partProgress.isEmpty();
        long saved=pieces?(e.contig>=0?e.contig:MultiPart.contigOf(e.partProgress)):dm.fileLength(e);
        boolean parts=dm.partly(e)&&dm.hasParts(e), fromFile=parts||saved>256*1024;
        String u=parts?GrowServer.get(this).partsUrl(e):fromFile?GrowServer.get(this).urlFor(e):null;
        if(u==null&&e.web()&&e.page.startsWith("http")){ // a website's link may have expired: found again from its page
            startActivity(new Intent(this,com.rex.iptv.web.FindActivity.class).putExtra("page",e.page).putExtra("title",e.title).putExtra("thumb",e.logo).putExtra("referer",e.referer)); return; }
        if(u==null){ u=Downloads.plainUrl(e.url); fromFile=false; }
        Intent in=new Intent(this,PlayerActivity.class);
        if(e.web()&&!e.page.isEmpty()) in.putExtra("page",e.page);
        in.putExtra("url",u); in.putExtra("title",e.title); in.putExtra("kind",e.kind);
        if(fromFile&&Downloads.isHls(e.url)) in.putExtra("mime",parts?"hls":"ts");
        in.putExtra("key",e.key); in.putExtra("streamId",""); in.putExtra("logo",e.logo==null?"":e.logo);
        in.putExtra("playlistId",e.playlistId); in.putExtra("playlistName",e.playlistName);
        if(!fromFile&&e.userAgent!=null&&!e.userAgent.isEmpty()) in.putExtra("userAgent",e.userAgent);
        if(!fromFile&&e.referer!=null&&!e.referer.isEmpty()) in.putExtra("referer",e.referer);
        in.putExtra("noMini",true);
        try{ startActivity(in); }catch(Throwable t){ toast("Video could not start"); }
    }
    /** Any downloaded file: APKs open the installer, others the app that handles them. */
    void openDownloaded(Downloads.Entry e){
        String u=Downloads.get(this).playUri(e);
        if(u==null){ toast("The downloaded file is missing"); return; }
        try{
            android.net.Uri uri=android.net.Uri.parse(u);
            if("file".equals(uri.getScheme())) uri=androidx.core.content.FileProvider.getUriForFile(this,"com.rex.iptv.files",new java.io.File(uri.getPath()));
            String mime=Downloads.mimeOf(e.fileName);
            Intent in=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime==null?"*/*":mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_ACTIVITY_NEW_TASK);
            if("application/vnd.android.package-archive".equals(mime)&&Build.VERSION.SDK_INT>=26&&!getPackageManager().canRequestPackageInstalls()){
                toast("Allow ReX IPTV to install apps, then tap Install again");
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,android.net.Uri.parse("package:"+getPackageName()))); return; }
            startActivity(Intent.createChooser(in,"Open with"));
        }catch(Throwable t){ toast("No app on this phone opens this file"); }
    }
    void playDownloaded(Downloads.Entry e){
        String u=Downloads.get(this).playUri(e);
        if(u==null){ toast("The downloaded file is missing"); return; }
        Intent in=new Intent(this,PlayerActivity.class);
        if(e.web()&&!e.page.isEmpty()) in.putExtra("page",e.page);
        in.putExtra("url",u); in.putExtra("title",e.title); in.putExtra("kind",e.kind); in.putExtra("key",e.key);
        in.putExtra("streamId",""); in.putExtra("logo",e.logo==null?"":e.logo);
        in.putExtra("playlistId",e.playlistId); in.putExtra("playlistName",e.playlistName); in.putExtra("noMini",true);
        try{ startActivity(in); }catch(Throwable t){ toast("Video could not start"); }
    }

    // ================= SETTINGS =================
    void showSettings(){
        LinearLayout col=vbox(); col.addView(topBar("Settings",true,null));
        ScrollView sv=new ScrollView(this); LinearLayout l=vbox(); l.setPadding(dp(16),dp(4),dp(16),dp(24)); sv.addView(l);
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        l.addView(section("PLAYLISTS")); LinearLayout g=group();
        g.addView(setRow(R.drawable.ic_playlist,"Playlists",active==null?"":active.name,v->push(this::showPlaylists)));
        g.addView(setRow(R.drawable.ic_guide,"Program guide","",v->push(this::showEpgSources)));
        g.addView(setRow(R.drawable.ic_refresh,"Update playlist",refreshing?"Updating…":"",v->updateNow()));
        String curFreq=active!=null?active.updateFreq:"Everyday";
        g.addView(setRow(R.drawable.ic_history,"Update playlists every",curFreq,v->pick("Update playlists every",Core.UPDATE_FREQS,curFreq,x->{
            for(Core.Playlist pl:playlists) pl.updateFreq=x; store.savePlaylists(playlists); // all playlists; each can still be changed in Edit
            toast(x.equals("Never")?"Playlists update only when you tap Update":"Playlists update "+x.toLowerCase(Locale.ROOT)); showSettings(); })));
        g.addView(setRow(R.drawable.ic_history,"Update EPG data",Epg.updatedAt>0?new java.text.SimpleDateFormat("d MMM, HH:mm",Locale.getDefault()).format(new java.util.Date(Epg.updatedAt)):"",v->updateEpg()));
        l.addView(g);
        l.addView(section("PLAYER & APP")); g=group();
        g.addView(setRow(R.drawable.ic_tune,"Additional settings","Player, downloads, display",v->push(this::showAdditional)));
        g.addView(setRow(R.drawable.ic_theme,"Color theme",store.pref("color_theme","ReX Gold"),v->pick("Color theme",new String[]{"ReX Gold","Black","White"},store.pref("color_theme","ReX Gold"),x->{ store.setPref("color_theme",x); recreate(); })));
        g.addView(setRow(R.drawable.ic_language,"Language","English",v->pick("Language",new String[]{"English"},"English",x->{})));
        l.addView(g);
        l.addView(section("DATA")); g=group();
        g.addView(setRow(R.drawable.ic_backup,"Backup & restore","",v->push(this::showBackup)));
        g.addView(setRow(R.drawable.ic_delete,"Data deletion","",v->push(this::showDataDeletion)));
        l.addView(g);
        l.addView(section("HELP & UPDATES")); g=group();
        g.addView(setRow(R.drawable.ic_help,"Help","",v->dialog().setTitle("Help").setMessage(
            "• Tap a movie to play it, hold it for Details, Download, Favorites.\n• Hold a category to hide it or lock it with a PIN.\n• Websites: pick or add a website in the capsule at the top, its videos show in a grid; hold one for Favorites and Download.\n• The sort button orders categories and lists.\n• Downloads: Watch plays while it saves.\n• The playlist capsule on Home switches playlists.").setPositiveButton("OK",null).show()));
        g.addView(setRow(R.drawable.ic_download,"Check for updates","ReX IPTV "+Updater.myName(this)+" · build "+Updater.myCode(this),v->Updater.check(this,true)));
        g.addView(setRow(R.drawable.ic_rocket,"Test updates",store.pref("test_updates","Off"),v->pick("Test updates (beta)",new String[]{"Off","On"},store.pref("test_updates","Off"),x->{ store.setPref("test_updates",x); showSettings(); })));
        l.addView(g);
        setScreen(col);
    }
    void showPlaylists(){
        LinearLayout col=vbox(); col.addView(topBar("Playlists",true,iconBtn(R.drawable.ic_add,"Add playlist",v->addPlaylistSheet())));
        ScrollView sv=new ScrollView(this); LinearLayout l=vbox(); l.setPadding(dp(16),dp(4),dp(16),dp(24)); sv.addView(l);
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        if(playlists.isEmpty()) help(l,"No playlists yet. Tap + to add Xtream or M3U.");
        java.text.SimpleDateFormat df=new java.text.SimpleDateFormat("d MMMM yyyy — hh:mm a",Locale.US);
        for(Core.Playlist p:playlists){
            boolean on=active!=null&&p.id.equals(active.id), failed=!p.lastError.isEmpty();
            LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(14),dp(12),dp(6),dp(12));
            r.setBackground(round(failed?0x33E53935:(on?SURF2:SURF),dp(14),on?GOLD:0,1));
            LinearLayout tc=vbox();
            tc.addView(text(p.name,16,on?GOLD:TXT,true));
            for(String line:playlistLines(p)){
                TextView st=text(line,13,MUT,false); st.setSingleLine(); st.setEllipsize(TextUtils.TruncateAt.END); st.setPadding(0,dp(3),0,0); tc.addView(st); }
            String upd=p.updatedAt>0?df.format(new java.util.Date(p.updatedAt)):"never";
            String info=failed?"Update failed, latest version: "+upd:"Updated: "+upd+(p.expiry.isEmpty()?"":", expires: "+p.expiry)+(p.enabled?"":"  ·  Off");
            TextView it=text(info,12,failed?0xFFF87171:MUT,false); it.setPadding(0,dp(4),0,0); tc.addView(it);
            r.addView(tc,new LinearLayout.LayoutParams(0,-2,1));
            ImageView ch=new ImageView(this); ch.setImageResource(R.drawable.ic_chevron); ch.setColorFilter(MUT); r.addView(ch,new LinearLayout.LayoutParams(dp(26),dp(20)));
            r.setOnClickListener(v->push(()->showAddPlaylist(p,p.type)));   // tap: edit (like Televizo)
            r.setOnLongClickListener(v->{ playlistMenu(p); return true; });
            LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,-2); rl.bottomMargin=dp(10); l.addView(r,rl);
        }
        help(l,"Tap a playlist to edit it. Hold it to use, update or delete it.");
        setScreen(col);
    }
    interface Picked{ void on(String v); }
    void pick(String title,String[] opts,String cur,Picked cb){
        int sel=Math.max(0,java.util.Arrays.asList(opts).indexOf(cur));
        dialog().setTitle(title).setSingleChoiceItems(opts,sel,(d,w)->{ d.dismiss(); cb.on(opts[w]); }).setNegativeButton("Cancel",null).show();
    }
    void prefRow(LinearLayout g,String title,String key,String def,String[] opts){
        View r=setRow(0,title,store.pref(key,def),v->pick(title,opts,store.pref(key,def),x->{ store.setPref(key,x);
            if(key.startsWith("dl_")) Downloads.get(this).settingsChanged();
            if(key.equals("text_size")) uiTextScale=Core.textScale(x); showAdditional(); }));
        r.setTag("pref:"+key); g.addView(r);
    }
    /** Scrolls to a settings row and makes it blink gold a few times. */
    void highlightRow(ScrollView sv,LinearLayout l,String key){
        View row=l.findViewWithTag("pref:"+key); if(row==null) return;
        int y=row.getTop(); for(View p=(View)row.getParent(); p!=null&&p!=l; p=(View)p.getParent()) y+=p.getTop();
        sv.smoothScrollTo(0,Math.max(0,y-sv.getHeight()/3));
        android.graphics.drawable.Drawable old=row.getBackground();
        GradientDrawable hl=round(0x00000000,dp(12),GOLD,2); row.setBackground(hl);
        android.animation.ValueAnimator a=android.animation.ValueAnimator.ofInt(0,0x55);
        a.setDuration(450); a.setRepeatMode(android.animation.ValueAnimator.REVERSE); a.setRepeatCount(5);
        a.addUpdateListener(an->hl.setColor(((int)an.getAnimatedValue()<<24)|(GOLD&0x00FFFFFF)));
        a.addListener(new android.animation.AnimatorListenerAdapter(){ @Override public void onAnimationEnd(android.animation.Animator an){ row.setBackground(old); } });
        a.setStartDelay(250); a.start();
        toast("Turn this on to get picture-in-picture when you leave the player");
    }
    void showAdditional(){
        LinearLayout col=vbox(); col.addView(topBar("Additional settings",true,null));
        ScrollView sv=new ScrollView(this); LinearLayout l=vbox(); l.setPadding(dp(16),0,dp(16),dp(24)); sv.addView(l);
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        l.addView(section("PLAYBACK")); LinearLayout g=group();
        prefRow(g,"Video binding","video_binding","Current playlist",new String[]{"Current playlist","All playlists"});
        prefRow(g,"Network buffer size","network_buffer","Default",new String[]{"Small","Default","Large","Very large"});
        prefRow(g,"Sleep timer","sleep_timer","Off",new String[]{"Off","15 minutes","30 minutes","45 minutes","60 minutes","90 minutes","120 minutes","End of episode"});
        prefRow(g,"Quality on mobile data","q_mobile","Best",new String[]{"240p","360p","480p","720p","1080p","Best"});
        prefRow(g,"Quality on Wi-Fi","q_wifi","Best",new String[]{"360p","480p","720p","1080p","Best"});
        prefRow(g,"Hold speed (1x = hold plays 2x)","hold_value","1x",new String[]{"0.25x","0.5x","0.75x","1x","1.25x","1.5x","2x"});
        prefRow(g,"Skip intro button","skip_intro","85 seconds",new String[]{"Off","30 seconds","60 seconds","85 seconds","90 seconds","120 seconds"});
        l.addView(g);
        l.addView(section("PLAYER")); g=group();
        prefRow(g,"Mini player","mini_player","On",new String[]{"On","Off"});
        prefRow(g,"Auto picture-in-picture","auto_pip","Off",new String[]{"On","Off"});
        prefRow(g,"Background sound (with notification)","bg_sound","Off",new String[]{"Off","On"});
        prefRow(g,"Video rewind step","rewind_step","10 seconds",new String[]{"5 seconds","10 seconds","15 seconds","30 seconds","60 seconds"});
        prefRow(g,"Video scaling (full screen)","scaling_fullscreen","Fit",new String[]{"Fit","Fill","Zoom"});
        prefRow(g,"Video scaling (window)","scaling_window","Fit",new String[]{"Fit","Fill","Zoom"});
        prefRow(g,"Video & audio processing","processing_default","Auto",Core.PROCESSING_OPTIONS);
        prefRow(g,"Sound boost at start","sound_boost","200%",new String[]{"Off","150%","200%"});
        prefRow(g,"Information panel duration","info_panel_duration","4 seconds",new String[]{"2 seconds","3 seconds","4 seconds","5 seconds","10 seconds","Always"});
        prefRow(g,"Clock","clock","Off",new String[]{"Off","Show in player","Show everywhere"});
        l.addView(g);
        l.addView(section("DISPLAY")); g=group();
        prefRow(g,"Text size","text_size","Default",new String[]{"Small","Default","Large","Extra large"});
        l.addView(g);
        l.addView(section("SAFETY & DOWNLOADS")); g=group();
        g.addView(setRow(0,"Parental lock",hasPin()?"PIN is set":"Off",v->push(this::showParental)));
        g.addView(setRow(0,"Hidden categories","",v->push(this::showHidden)));
        prefRow(g,"Downloads on Wi-Fi only","dl_wifi_only","Off",new String[]{"Off","On"});
        prefRow(g,"Turn TS, FLV, AVI, MPEG into MP4","dl_to_mp4","On",new String[]{"On","Off"});
        prefRow(g,"Connections per download","dl_threads","8",new String[]{"1","2","4","8","16"});
        prefRow(g,"Downloads at the same time","dl_slots","3",new String[]{"1","2","3","4","5"});
        prefRow(g,"Download speed limit","dl_limit","Off",new String[]{"Off","256 KB/s","512 KB/s","1 MB/s","2 MB/s","5 MB/s"});
        l.addView(g);
        l.addView(section("PICTURES")); g=group();
        prefRow(g,"Pictures from the video","frames","Off",new String[]{"On","Off"});
        g.addView(setRow(0,"Clear picture cache","",v->{ mem.evictAll(); failedAt.clear(); imgErr.clear(); frameFailed.clear();
            io.execute(()->{ for(File d:new File[]{imgDir(),frameDir()}){ File[] fs=d.listFiles(); if(fs!=null) for(File f:fs) f.delete(); } });
            toast("Pictures will load again"); }));
        l.addView(g);
        setScreen(col);
        String hk=pendingHighlight; pendingHighlight=null;
        if(hk!=null) sv.postDelayed(()->highlightRow(sv,l,hk),300);
    }
    // ---- parental lock ----
    boolean hasPin(){ return !store.pref("pin_hash","").isEmpty(); }
    void askPin(Runnable ok){
        if(!hasPin()){ ok.run(); return; }
        EditText e=pinField();
        dialog().setTitle("Enter PIN").setView(wrap(e)).setPositiveButton("OK",(d,w)->{
            if(Core.pinHash(e.getText().toString(),store.pref("pin_salt","")).equals(store.pref("pin_hash",""))) ok.run(); else toast("Wrong PIN"); })
            .setNegativeButton("Cancel",null).show();
    }
    EditText pinField(){ EditText e=new EditText(this); e.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD); e.setTextColor(TXT); e.setHint("PIN"); e.setHintTextColor(MUT); return e; }
    View wrap(View v){ FrameLayout f=new FrameLayout(this); f.setPadding(dp(22),dp(8),dp(22),0); f.addView(v); return f; }
    void setPin(Runnable after){
        EditText e=pinField();
        dialog().setTitle("New PIN (4 or more digits)").setView(wrap(e)).setPositiveButton("Save",(d,w)->{
            String p=e.getText().toString(); if(p.length()<4){ toast("Use at least 4 digits"); return; }
            String salt=Long.toHexString(new java.security.SecureRandom().nextLong());
            store.setPref("pin_salt",salt); store.setPref("pin_hash",Core.pinHash(p,salt)); toast("PIN saved"); if(after!=null) after.run(); })
            .setNegativeButton("Cancel",null).show();
    }
    void showParental(){
        LinearLayout col=vbox(); col.addView(topBar("Parental lock",true,null));
        LinearLayout l=vbox(); l.setPadding(dp(16),0,dp(16),0); col.addView(l);
        LinearLayout g=group();
        if(!hasPin()) g.addView(setRow(R.drawable.ic_lock,"Set a PIN","",v->setPin(this::showParental)));
        else {
            g.addView(setRow(R.drawable.ic_lock,"Change PIN","",v->askPin(()->setPin(this::showParental))));
            g.addView(setRow(R.drawable.ic_close,"Remove PIN","",v->askPin(()->{ store.setPref("pin_hash",""); toast("PIN removed"); showParental(); })));
        }
        g.addView(setRow(R.drawable.ic_close,"Hide 18+ content",store.pref("hide_adult","Off"),v->{
            Runnable flip=()->{ String nv="On".equals(store.pref("hide_adult","Off"))?"Off":"On"; store.setPref("hide_adult",nv); HIDE_ADULT="On".equals(nv); computeHomeAsync(); showParental(); };
            if("On".equals(store.pref("hide_adult","Off"))&&hasPin()) askPin(flip); else flip.run(); }));
        l.addView(g);
        help(l,"Hide 18+ content removes channels, movies and series whose name or category says 18+, XXX or Adult. Hold a category in Live TV, Movies or Series and choose Lock. A locked category asks for the PIN before it opens.");
        setScreen(col);
    }
    void catMenu(String kind,String id,String name){
        if(active==null) return;
        Set<String> lk=store.lockedCats(active.id,kind); boolean isLocked=lk.contains(id);
        dialog().setTitle(name).setItems(new String[]{"Hide this category",isLocked?"Unlock":"Lock with PIN"},(d,w)->{
            if(w==0){ Set<String> h=store.hiddenCats(active.id,kind); h.add(id); store.setHiddenCats(active.id,kind,h); toast("Hidden. Settings → Hidden categories brings it back."); changed(); }
            else { Runnable doIt=()->{ Set<String> x=store.lockedCats(active.id,kind); if(isLocked) x.remove(id); else x.add(id); store.setLockedCats(active.id,kind,x); changed(); };
                if(!hasPin()) setPin(doIt); else askPin(doIt); }
        }).show();
    }
    void showHidden(){
        LinearLayout col=vbox(); col.addView(topBar("Hidden categories",true,null));
        ScrollView sv=new ScrollView(this); LinearLayout l=vbox(); l.setPadding(dp(16),0,dp(16),dp(24)); sv.addView(l);
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        boolean any=false;
        if(active!=null) for(String kind:new String[]{"live","movie","series"}){
            Set<String> h=store.hiddenCats(active.id,kind); if(h.isEmpty()) continue; any=true;
            l.addView(section(kindTitle(kind).toUpperCase(Locale.US))); LinearLayout g=group();
            Map<String,String> names=new HashMap<>(); List<Core.Category> cl=cats.get(kind); if(cl!=null) for(Core.Category c:cl) names.put(c.id,c.name);
            for(String id:h){ String n=names.containsKey(id)?names.get(id):id;
                g.addView(setRow(R.drawable.ic_close,n,"Show",v->{ Set<String> x=store.hiddenCats(active.id,kind); x.remove(id); store.setHiddenCats(active.id,kind,x); changed(); showHidden(); })); }
            l.addView(g);
        }
        if(!any) help(l,"No hidden categories. Hold a category to hide it.");
        setScreen(col);
    }
    // ---- backup / data ----
    String backupPw="";
    void showBackup(){
        LinearLayout col=vbox(); col.addView(topBar("Backup & restore",true,null));
        LinearLayout l=vbox(); l.setPadding(dp(16),0,dp(16),0); col.addView(l);
        LinearLayout g=group();
        g.addView(setRow(R.drawable.ic_backup,"Save application data","",v->{
            EditText e=new EditText(this); e.setHint("Password (empty = none)"); e.setTextColor(TXT); e.setHintTextColor(MUT); e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
            dialog().setTitle("Backup password").setMessage("The file has your playlist logins. A password protects it.").setView(wrap(e)).setPositiveButton("Next",(d,w)->{
                backupPw=e.getText().toString();
                Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT); i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("application/json"); i.putExtra(Intent.EXTRA_TITLE,"rex-iptv-backup.json");
                try{ startActivityForResult(i,42); }catch(Throwable t){ toast("No file manager found"); } }).setNegativeButton("Cancel",null).show(); }));
        g.addView(setRow(R.drawable.ic_folder,"Load application data","",v->{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT); i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("*/*");
            try{ startActivityForResult(i,43); }catch(Throwable t){ toast("No file manager found"); } }));
        l.addView(g);
        help(l,"The backup has everything: playlists, favorites, history, where videos stopped, program guides, websites with your categories, the download list and all settings. Downloaded videos stay in Download/ReXIPTV.");
        setScreen(col);
    }
    void writeBackup(Uri uri){
        io.execute(()->{
            try{
                String pw=backupPw, plain=Backup.make(this,store,new ArrayList<>(playlists)); backupPw="";
                String out=pw.isEmpty()?plain:Core.encryptBackup(plain,pw);
                try(java.io.OutputStream os=getContentResolver().openOutputStream(uri,"wt")){ os.write(out.getBytes("UTF-8")); }
                ui.post(()->toast("Application data saved"));
            }catch(Throwable t){ ui.post(()->toast("Save failed")); }
        });
    }
    void readBackup(Uri uri){
        io.execute(()->{
            try{
                StringBuilder sb=new StringBuilder();
                try(java.io.BufferedReader r=new java.io.BufferedReader(new java.io.InputStreamReader(getContentResolver().openInputStream(uri),"UTF-8"))){
                    char[] buf=new char[32768]; int n; while((n=r.read(buf))!=-1){ sb.append(buf,0,n); if(sb.length()>48*1024*1024) throw new Exception("too big"); } }
                String text=sb.toString().trim();
                if(Core.isEncryptedBackup(text)){
                    ui.post(()->{ EditText e=new EditText(this); e.setTextColor(TXT); e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
                        dialog().setTitle("Backup password").setView(wrap(e)).setPositiveButton("OK",(d,w)->io.execute(()->{
                            String plain=Core.decryptBackup(text,e.getText().toString());
                            if(plain==null) ui.post(()->toast("Wrong password")); else applyBackup(plain); })).setNegativeButton("Cancel",null).show(); });
                } else applyBackup(text);
            }catch(Throwable t){ ui.post(()->toast("That is not a ReX IPTV backup")); }
        });
    }
    void applyBackup(String text){
        if(!Backup.looksRight(text)){ ui.post(()->toast("That is not a ReX IPTV backup")); return; }
        ui.post(()->dialog().setTitle("Load this backup?").setMessage("Settings, favorites, history and websites on this phone change to the ones in the file. Playlists that are only here stay.").setNegativeButton("Cancel",null).setPositiveButton("Load",(dl,wh)->{
            toast("Loading the backup…"); loadGen++; // a list still loading does not write over it
            final List<Core.Playlist> now=new ArrayList<>(playlists);
            io.execute(()->{
                try{
                    List<Core.Playlist> all=Backup.restore(getApplicationContext(),store,text,now);
                    ui.post(()->{
                        playlists.clear(); playlists.addAll(all); favCache=null;
                        Toast.makeText(getApplicationContext(),"Everything is back: "+all.size()+" playlist(s), settings, websites and history",Toast.LENGTH_LONG).show();
                        // starts fresh, so colors, text size and every list come from the backup
                        startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TASK));
                    });
                }catch(Throwable t){ ui.post(()->toast("The backup could not be loaded")); }
            });
        }).show());
    }
    void showDataDeletion(){
        LinearLayout col=vbox(); col.addView(topBar("Data deletion",true,null));
        LinearLayout l=vbox(); l.setPadding(dp(16),0,dp(16),0); col.addView(l);
        LinearLayout g=group();
        g.addView(setRow(R.drawable.ic_delete,"Most viewed history",Core.formatFileSize(store.mostViewedSize()),v->confirm("Remove most viewed history?",()->{ store.clearMostViewed(); showDataDeletion(); })));
        g.addView(setRow(R.drawable.ic_delete,"Recently watched history",Core.formatFileSize(store.recentSize()),v->confirm("Remove recently watched history?",()->{ store.clearRecent(); homeRecent=new ArrayList<>(); showDataDeletion(); })));
        g.addView(setRow(R.drawable.ic_delete,"Last video stops",Core.formatFileSize(store.lastStopsSize()),v->confirm("Remove where videos stopped?",()->{ store.clearLastStops(); showDataDeletion(); })));
        g.addView(setRow(R.drawable.ic_delete,"Favorites",String.valueOf(favSet().size()),v->confirm("Remove all favorites?",()->{ store.setFavs(new HashSet<>()); favCache=null; showDataDeletion(); })));
        l.addView(g);
        setScreen(col);
    }
    void confirm(String title,String ok,Runnable r){ dialog().setTitle(title).setPositiveButton(ok,(d,w)->r.run()).setNegativeButton("Cancel",null).show(); }
    void confirm(String title,Runnable r){ dialog().setTitle(title).setPositiveButton("Delete",(d,w)->r.run()).setNegativeButton("Cancel",null).show(); }
    // ---- sort ----
    void pickSort(String title,String key,String[] modes,String[] labels){
        String cur=store.pref(key,"original"); int sel=Math.max(0,java.util.Arrays.asList(modes).indexOf(cur));
        dialog().setTitle(title).setSingleChoiceItems(labels,sel,(d,w)->{ d.dismiss(); store.setPref(key,modes[w]); refreshTop(); }).show();
    }
    List<Core.Item> sorted(List<Core.Item> src,String catId){
        String m=store.pref("sort_items","original");
        if("__recent".equals(catId)||"__new".equals(catId)||"original".equals(m)) return src;
        List<Core.Item> o=new ArrayList<>(src);
        if(m.startsWith("name")) Core.sortItems(o,m);
        else if(m.equals("newest")) Collections.sort(o,(x,y)->Long.compare(y.added,x.added));
        else if(m.equals("rating")) Collections.sort(o,(x,y)->Double.compare(num(y.rating),num(x.rating)));
        return o;
    }
    static double num(String v){ try{ return Double.parseDouble(v); }catch(Exception e){ return 0; } }
    String statusLine(){
        StringBuilder b=new StringBuilder();
        String[][] ks={{"movie","Movies"},{"series","Series"},{"live","Live TV"}};
        for(String[] k:ks){ String st=loadState.get(k[0]); if(st==null||st.equals("Off")) continue; if(b.length()>0) b.append("  ·  "); b.append(k[1]).append(": ").append(st); }
        return b.toString();
    }

    void playlistMenu(Core.Playlist p){
        String[] opts={"Use this playlist","Refresh","Edit","Delete"};
        dialog().setTitle(p.name).setItems(opts,(d,w)->{
            if(w==0){ switchTo(p); refreshTop(); }
            else if(w==1){ switchTo(p); loadActive(true); }
            else if(w==2) push(()->showAddPlaylist(p,p.type));
            else dialog().setTitle("Delete "+p.name+"?").setMessage("Its list is removed from this phone. Downloads stay.")
                .setPositiveButton("Delete",(d2,w2)->{ playlists.remove(p); store.savePlaylists(playlists); store.deleteCache(p.id); listFile(p).delete();
                    if(active!=null&&active.id.equals(p.id)){ synchronized(listLock){ active=null; data.clear(); cats.clear(); loadGen++; } if(!playlists.isEmpty()) switchTo(playlists.get(0)); else store.setActiveId(""); }
                    refreshTop(); }).setNegativeButton("Cancel",null).show();
        }).show();
    }
    void refreshTop(){ if(!stack.isEmpty()) stack.get(stack.size()-1).build.run(); }
    void switchTo(Core.Playlist p){
        if(active!=null&&active.id.equals(p.id)) return;
        store.setActiveId(p.id); synchronized(listLock){ active=p; data.clear(); cats.clear(); loadGen++; } loading=false; refreshing=false;
        homeSlides=new ArrayList<>(); homeMovies=new ArrayList<>(); homeSeries=new ArrayList<>(); homeRecent=new ArrayList<>();
        loading=!loadHomeSnap(p); final int g=loadGen;
        cacheLoading=true;
        io.execute(()->{ cacheLoading=true; loadCache(p); if(g==loadGen) computeHome(); cacheLoading=false; ui.post(()->{ if(g!=loadGen) return; loading=false; changed(); if(data.isEmpty()||needsRefresh()) loadActive(false); }); });
    }

    // ================= ADD PLAYLIST =================
    /** Like Televizo: a small card in the middle, two choices with a line between, round corners. */
    void addPlaylistSheet(){
        android.app.Dialog d=new android.app.Dialog(this); if(d.getWindow()!=null) d.getWindow().setWindowAnimations(android.R.style.Animation_Dialog);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout col=vbox(); col.setBackground(round(SURF,dp(20),LINE,1)); col.setPadding(0,dp(6),0,dp(6));
        TextView a=text("New M3U playlist",17,TXT,false), b=text("New Xtream Codes playlist",17,TXT,false);
        for(TextView t:new TextView[]{a,b}){ t.setGravity(Gravity.CENTER); t.setBackground(ripple()); }
        col.addView(a,new LinearLayout.LayoutParams(-1,dp(60)));
        View line=new View(this); line.setBackgroundColor((GOLD&0x00FFFFFF)|0x99000000);
        LinearLayout.LayoutParams ll=new LinearLayout.LayoutParams(-1,1); ll.setMargins(dp(28),0,dp(28),0); col.addView(line,ll);
        col.addView(b,new LinearLayout.LayoutParams(-1,dp(60)));
        a.setOnClickListener(v->{ d.dismiss(); push(()->showAddPlaylist(null,"m3u")); });
        b.setOnClickListener(v->{ d.dismiss(); push(()->showAddPlaylist(null,"xtream")); });
        d.setContentView(col);
        android.view.Window w=d.getWindow();
        if(w!=null){ w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setLayout(Math.min(getResources().getDisplayMetrics().widthPixels-dp(64),dp(360)),-2); w.setDimAmount(0.6f); w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND); }
        d.show();
    }
    /** Bottom sheet: rounded top, slides up. Its column is the content view's tag. */
    android.app.Dialog sheet(){
        android.app.Dialog d=new android.app.Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout col=vbox(); col.setPadding(dp(16),dp(10),dp(16),dp(24));
        GradientDrawable bg=new GradientDrawable(); bg.setColor(SURF); bg.setCornerRadii(new float[]{dp(22),dp(22),dp(22),dp(22),0,0,0,0}); col.setBackground(bg);
        View handle=new View(this); handle.setBackground(round(LINE,dp(3),0,0));
        LinearLayout.LayoutParams hl=new LinearLayout.LayoutParams(dp(40),dp(5)); hl.gravity=Gravity.CENTER_HORIZONTAL; hl.bottomMargin=dp(14); col.addView(handle,hl);
        d.setContentView(col);
        d.findViewById(android.R.id.content).setTag(col);
        android.view.Window w=d.getWindow();
        if(w!=null){ w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setLayout(-1,-2); w.setGravity(Gravity.BOTTOM); w.setWindowAnimations(android.R.style.Animation_InputMethod);
            w.setDimAmount(0.6f); w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND); }
        return d;
    }
    String pickedFile=null, pickedName=null; Runnable onPicked;
    @Override protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(req==44&&res==RESULT_OK&&data!=null&&data.getStringExtra("url")!=null){ // double tap in group play: that channel full screen
            String u=data.getStringExtra("url"); List<Core.Item> all=data("live");
            for(Core.Item x:all) if(u.equals(x.url)){ play(x,all,null); return; }
            return; }
        if(res==RESULT_OK&&data!=null&&data.getData()!=null){ if(req==42){ writeBackup(data.getData()); return; } if(req==43){ readBackup(data.getData()); return; } }
        if(req!=41||res!=RESULT_OK||data==null||data.getData()==null) return;
        Uri u=data.getData();
        io.execute(()->{
            try{
                File out=new File(getFilesDir(),"m3u_"+System.currentTimeMillis()+".m3u");
                try(InputStream in=getContentResolver().openInputStream(u); FileOutputStream fo=new FileOutputStream(out)){
                    byte[] buf=new byte[65536]; int n; while((n=in.read(buf))>0) fo.write(buf,0,n); }
                String name=u.getLastPathSegment(); if(name!=null&&name.contains("/")) name=name.substring(name.lastIndexOf('/')+1);
                pickedFile=out.getPath(); pickedName=name==null?"playlist.m3u":name;
                ui.post(()->{ if(onPicked!=null) onPicked.run(); });
            }catch(Throwable t){ ui.post(()->toast("That file could not be read")); }
        });
    }
    void showAddPlaylist(Core.Playlist edit,String type){
        final boolean m3u="m3u".equals(type);
        final Core.Playlist p=new Core.Playlist();
        if(edit!=null){ try{ Core.Playlist c=Core.Playlist.fromJson(edit.toJson()); p.enabled=c.enabled; p.defaultUa=c.defaultUa; p.userAgent=c.userAgent; p.updateFreq=c.updateFreq;
            p.enableChannels=c.enableChannels; p.enableMovies=c.enableMovies; p.enableSeries=c.enableSeries; p.streamType=c.streamType; p.archiveType=c.archiveType;
            p.archiveDuration=c.archiveDuration; p.loadEpg=c.loadEpg; p.useAllGuides=c.useAllGuides; p.m3uFile=c.m3uFile; p.m3uFileName=c.m3uFileName; }catch(Exception ignored){} }
        else { p.loadEpg=true; }
        pickedFile=null; pickedName=null;
        LinearLayout col=vbox();
        ImageView ok=iconBtn(R.drawable.ic_check,"Save",null); ok.setColorFilter(GOLD);
        col.addView(topBar(edit!=null?"Edit playlist":m3u?"New M3U playlist":"New Xtream Codes playlist",true,ok));
        ScrollView sv=new ScrollView(this); LinearLayout l=vbox(); l.setPadding(0,0,0,dp(24)); sv.addView(l);
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout form=vbox(); form.setPadding(dp(16),0,dp(16),0); l.addView(form);
        EditText name=line(form,"Playlist name",edit==null?"":edit.name,InputType.TYPE_CLASS_TEXT);
        EditText url=null,user=null,pass=null,server=null;
        TextView fileLbl=null;
        if(m3u){
            url=line(form,"Link to the playlist",edit==null?"":edit.m3u,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
            TextView attach=text(p.m3uFileName.isEmpty()?"Or attach a file":"File: "+p.m3uFileName,15,GOLD,true); attach.setGravity(Gravity.CENTER);
            attach.setBackground(round(Color.TRANSPARENT,dp(26),GOLD,2));
            LinearLayout.LayoutParams al=new LinearLayout.LayoutParams(-1,dp(52)); al.topMargin=dp(22); form.addView(attach,al);
            fileLbl=attach;
            attach.setOnClickListener(v->{ Intent in=new Intent(Intent.ACTION_OPEN_DOCUMENT); in.addCategory(Intent.CATEGORY_OPENABLE); in.setType("*/*");
                try{ startActivityForResult(in,41); }catch(Throwable t){ toast("No file manager found"); } });
            final TextView fl=fileLbl; onPicked=()->fl.setText("File: "+pickedName);
            help(form,"Provide a link to your playlist (it starts with http:// or https://), or select it from the file manager.");
        } else {
            if(edit!=null&&!edit.m3u.isEmpty()){ // came from an M3U link: the link stays on top, Xtream under it (like v1)
                url=line(form,"Link to the playlist",edit.m3u,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
                help(form,"This M3U link loads as Xtream, so expiry, movie info and series work. Change the link or the fields below.");
            }
            user=line(form,"Username",edit==null?"":edit.user,InputType.TYPE_CLASS_TEXT);
            pass=line(form,"Password",edit==null?"":edit.pass,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
            server=line(form,"Server address",edit==null?"":edit.server,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
            help(form,"Provide a server address (it starts with http:// or https://).");
        }
        android.widget.CheckBox ua=new android.widget.CheckBox(this); ua.setText("Use default User-Agent"); ua.setTextColor(TXT); ua.setTextSize(16);
        ua.setTypeface(REG); ua.setButtonTintList(android.content.res.ColorStateList.valueOf(GOLD)); ua.setChecked(p.defaultUa);
        LinearLayout.LayoutParams cl=new LinearLayout.LayoutParams(-2,dp(52)); cl.topMargin=dp(6); form.addView(ua,cl);
        EditText uaField=line(form,"User-Agent",p.userAgent,InputType.TYPE_CLASS_TEXT);
        View uaBox=(View)uaField.getParent();
        uaBox.setVisibility(p.defaultUa?View.GONE:View.VISIBLE);
        ua.setOnCheckedChangeListener((b,on)->uaBox.setVisibility(on?View.GONE:View.VISIBLE));
        LinearLayout opts=vbox(); LinearLayout.LayoutParams ol=new LinearLayout.LayoutParams(-1,-2); ol.topMargin=dp(14); l.addView(opts,ol);
        Runnable[] draw=new Runnable[1];
        draw[0]=()->{
            opts.removeAllViews();
            opts.addView(toggleRow("Turn on playlist",p.enabled,on->p.enabled=on));
            opts.addView(choiceRow("How often to update?",p.updateFreq,Core.UPDATE_FREQS,v->{ p.updateFreq=v; draw[0].run(); }));
            if(m3u) opts.addView(choiceRow("Archive type",p.archiveType,new String[]{"Auto","Default","Flussonic","Xtream Codes","Shift","Append"},v->{ p.archiveType=v; draw[0].run(); }));
            else {
                opts.addView(toggleRow("Enable channels",p.enableChannels,on->p.enableChannels=on));
                opts.addView(toggleRow("Enable movies",p.enableMovies,on->p.enableMovies=on));
                opts.addView(toggleRow("Enable series",p.enableSeries,on->p.enableSeries=on));
                opts.addView(choiceRow("Stream type","m3u8".equals(p.streamType)?"HLS (.m3u8)":"MPEG-TS (.ts)",new String[]{"MPEG-TS (.ts)","HLS (.m3u8)"},v->{ p.streamType=v.startsWith("HLS")?"m3u8":"ts"; draw[0].run(); }));
            }
            opts.addView(choiceRow("Archive duration",p.archiveDuration,new String[]{"Auto","1 day","2 days","3 days","5 days","7 days","14 days"},v->{ p.archiveDuration=v; draw[0].run(); }));
            opts.addView(toggleRow("Load EPG from playlist (if available)",p.loadEpg,on->p.loadEpg=on));
            opts.addView(toggleRow("Use all program guides",p.useAllGuides,on->p.useAllGuides=on));
        };
        draw[0].run();
        if(edit!=null){ TextView rm=text("Remove this playlist",16,0xFFE53935,false); rm.setGravity(Gravity.CENTER); rm.setBackground(ripple());
            LinearLayout.LayoutParams rml=new LinearLayout.LayoutParams(-1,dp(56)); rml.topMargin=dp(28); l.addView(rm,rml);
            rm.setOnClickListener(v->dialog().setTitle("Remove "+edit.name+"?").setMessage("Its list is removed from this phone. Downloads stay.")
                .setPositiveButton("Remove",(d2,w2)->{ playlists.remove(edit); store.savePlaylists(playlists); store.deleteCache(edit.id); listFile(edit).delete(); homeSnapFile(edit).delete();
                    if(active!=null&&active.id.equals(edit.id)){ synchronized(listLock){ active=null; data.clear(); cats.clear(); loadGen++; } if(!playlists.isEmpty()) switchTo(playlists.get(0)); else store.setActiveId(""); }
                    onBackPressed(); }).setNegativeButton("Cancel",null).show()); }
        final EditText fUrl=url,fUser=user,fPass=pass,fServer=server;
        ok.setOnClickListener(v->{
            Core.Playlist t=edit!=null?edit:new Core.Playlist();
            if(edit==null) t.id=String.valueOf(System.currentTimeMillis());
            t.type=m3u?"m3u":"xtream";
            if(m3u){ String u=fUrl.getText().toString().trim();
                if(pickedFile!=null){ t.m3uFile=pickedFile; t.m3uFileName=pickedName; }
                else if(!u.isEmpty()){ t.m3uFile=""; t.m3uFileName=""; }
                else { t.m3uFile=p.m3uFile; t.m3uFileName=p.m3uFileName; }
                if(!u.matches("(?i)(https?|ftp)://.+")&&t.m3uFile.isEmpty()){ toast("Enter the playlist link or attach a file"); return; }
                t.m3u=u; }
            else {
                String lk=fUrl==null?"":fUrl.getText().toString().trim();
                String old0=edit==null?"":edit.m3u;
                Core.Playlist fromLink=!lk.isEmpty()&&!lk.equals(old0)?Core.playlistFromM3uUrl(lk):null;
                if(!lk.isEmpty()&&!lk.equals(old0)&&fromLink==null){ // a plain M3U link now: load it as M3U
                    if(!lk.matches("(?i)(https?|ftp)://.+")){ toast("Enter a link that starts with http:// or https://"); return; }
                    t.type="m3u"; t.m3u=lk; t.m3uFile=""; t.m3uFileName="";
                } else if(fromLink!=null){ t.m3u=lk; t.server=fromLink.server; t.user=fromLink.user; t.pass=fromLink.pass; }
                else {
                    String sv2=Core.normServer(fServer.getText().toString().trim());
                    if(sv2.isEmpty()||fUser.getText().toString().trim().isEmpty()){ toast("Enter the server address and username"); return; }
                    t.server=sv2; t.user=fUser.getText().toString().trim(); t.pass=fPass.getText().toString(); t.m3u=lk;
                }
            }
            String n=name.getText().toString().trim(); t.name=n.isEmpty()?(m3u?"M3U playlist":"My playlist"):n;
            t.enabled=p.enabled; t.defaultUa=ua.isChecked(); t.userAgent=uaField.getText().toString().trim(); t.updateFreq=p.updateFreq;
            t.enableChannels=p.enableChannels; t.enableMovies=p.enableMovies; t.enableSeries=p.enableSeries; t.streamType=p.streamType;
            t.archiveType=p.archiveType; t.archiveDuration=p.archiveDuration; t.loadEpg=p.loadEpg; t.useAllGuides=p.useAllGuides;
            if(m3u) Core.adoptXtreamLink(t); // an Xtream get.php link becomes Xtream, the link stays on top (like v1)
            t.normalize();
            if(edit==null) playlists.add(t);
            store.savePlaylists(playlists);
            go("home");
            if(edit!=null&&active!=null&&active.id.equals(t.id)) loadActive(true);
            else if(t.enabled){ active=null; switchTo(t); if(!loading) loadActive(true); }
        });
        setScreen(col);
    }
    EditText line(LinearLayout parent,String hint,String value,int input){
        LinearLayout box=vbox(); box.setPadding(0,dp(18),0,0);
        EditText e=new EditText(this); e.setHint(hint); e.setText(value); e.setTextColor(TXT); e.setHintTextColor(0xFFE4E5E8);
        e.setTextSize(17); e.setTypeface(REG); e.setSingleLine(); e.setInputType(input); e.setBackground(null); e.setPadding(0,dp(8),0,dp(8));
        box.addView(e,new LinearLayout.LayoutParams(-1,-2));
        View u=new View(this); u.setBackgroundColor(0xB3F5D90A);
        box.addView(u,new LinearLayout.LayoutParams(-1,dp(2)));
        e.setOnFocusChangeListener((v,f)->{ u.setBackgroundColor(f?GOLD:0xB3F5D90A); u.getLayoutParams().height=dp(f?3:2); u.requestLayout(); });
        parent.addView(box);
        return e;
    }
    void help(LinearLayout parent,String t){ TextView h=text(t,13,MUT,false); h.setLineSpacing(dp(2),1f); h.setPadding(0,dp(18),0,dp(4)); parent.addView(h); }
    interface OnToggle{ void set(boolean on); }
    interface OnChoice{ void set(String v); }
    View toggleRow(String title,boolean on,OnToggle cb){
        LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(16),0,dp(12),0); r.setMinimumHeight(dp(58)); r.setBackgroundColor(SURF2);
        r.addView(text(title,15,TXT,false),new LinearLayout.LayoutParams(0,-2,1));
        android.widget.Switch sw=new android.widget.Switch(this); sw.setChecked(on);
        int[][] st={{android.R.attr.state_checked},{}};
        sw.setThumbTintList(new android.content.res.ColorStateList(st,new int[]{GOLD,0xFF9CA0A8}));
        sw.setTrackTintList(new android.content.res.ColorStateList(st,new int[]{0x80F5B800,0xFF4A4E57}));
        sw.setOnCheckedChangeListener((b,c)->cb.set(c));
        r.addView(sw); r.setOnClickListener(v->sw.toggle());
        return withDivider(r);
    }
    View choiceRow(String title,String value,String[] options,OnChoice cb){
        LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(16),0,dp(10),0); r.setMinimumHeight(dp(58)); r.setBackgroundColor(SURF2);
        r.addView(text(title,15,TXT,false),new LinearLayout.LayoutParams(0,-2,1));
        r.addView(text(value,13,0xFFD5D7DC,false));
        ImageView ch=new ImageView(this); ch.setImageResource(R.drawable.ic_chevron); ch.setColorFilter(MUT); r.addView(ch,new LinearLayout.LayoutParams(dp(26),dp(20)));
        r.setOnClickListener(v->{ int sel=java.util.Arrays.asList(options).indexOf(value);
            dialog().setTitle(title).setSingleChoiceItems(options,sel,(d,w)->{ d.dismiss(); cb.set(options[w]); }).show(); });
        return withDivider(r);
    }
    View withDivider(View row){
        LinearLayout w=vbox(); w.addView(row,new LinearLayout.LayoutParams(-1,-2));
        View d=new View(this); d.setBackgroundColor(LINE); w.addView(d,new LinearLayout.LayoutParams(-1,1));
        return w;
    }

    // ================= DATA =================
    boolean needsRefresh(){
        if(active==null) return false;
        if(data.isEmpty()) return true;
        if("Never".equals(active.updateFreq)) return false;
        return Core.refreshDue(active.updatedAt,active.updateFreq,System.currentTimeMillis());
    }
    /** Saved list on the phone (encrypted, gzip, written as a stream: no big string in memory).
        Opening the app shows it at once; the server is asked again only when the update time comes. */
    File listFile(Core.Playlist p){ return new File(getFilesDir(),"list3_"+Integer.toHexString(p.id.hashCode())+".bin"); }
    /** AES-GCM in 512 KB pieces: a huge list never has to sit in memory whole (one GCM block of 80 MB ran out of memory). */
    static final class ChunkOut extends java.io.OutputStream {
        final java.io.OutputStream out; final javax.crypto.SecretKey key; final byte[] buf=new byte[512*1024]; int n=0;
        ChunkOut(java.io.OutputStream o,javax.crypto.SecretKey k){ out=o; key=k; }
        @Override public void write(int b) throws java.io.IOException { if(n==buf.length) flushChunk(); buf[n++]=(byte)b; }
        @Override public void write(byte[] b,int off,int len) throws java.io.IOException {
            while(len>0){ if(n==buf.length) flushChunk(); int k=Math.min(len,buf.length-n); System.arraycopy(b,off,buf,n,k); n+=k; off+=k; len-=k; } }
        void flushChunk() throws java.io.IOException {
            if(n==0) return;
            try{ javax.crypto.Cipher c=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding"); c.init(javax.crypto.Cipher.ENCRYPT_MODE,key);
                byte[] ct=c.doFinal(buf,0,n); byte[] iv=c.getIV();
                java.io.DataOutputStream d=new java.io.DataOutputStream(out); d.writeInt(ct.length); d.write(iv); d.write(ct); n=0;
            }catch(java.io.IOException e){ throw e; }catch(Exception e){ throw new java.io.IOException(e); }
        }
        @Override public void close() throws java.io.IOException { flushChunk(); out.close(); }
    }
    static final class ChunkIn extends java.io.InputStream {
        final java.io.DataInputStream in; final javax.crypto.SecretKey key; byte[] cur=new byte[0]; int pos=0; boolean eof=false;
        ChunkIn(java.io.InputStream i,javax.crypto.SecretKey k){ in=new java.io.DataInputStream(i); key=k; }
        boolean next() throws java.io.IOException {
            if(eof) return false;
            int len; try{ len=in.readInt(); }catch(java.io.EOFException e){ eof=true; return false; }
            if(len<=0||len>2*1024*1024) throw new java.io.IOException("bad chunk");
            byte[] iv=new byte[12]; in.readFully(iv); byte[] ct=new byte[len]; in.readFully(ct);
            try{ javax.crypto.Cipher c=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding"); c.init(javax.crypto.Cipher.DECRYPT_MODE,key,new javax.crypto.spec.GCMParameterSpec(128,iv));
                cur=c.doFinal(ct); pos=0; return true; }catch(Exception e){ throw new java.io.IOException(e); }
        }
        @Override public int read() throws java.io.IOException { while(pos>=cur.length) if(!next()) return -1; return cur[pos++]&0xff; }
        @Override public int read(byte[] b,int off,int len) throws java.io.IOException {
            while(pos>=cur.length) if(!next()) return -1;
            int k=Math.min(len,cur.length-pos); System.arraycopy(cur,pos,b,off,k); pos+=k; return k; }
        @Override public void close() throws java.io.IOException { in.close(); }
    }
    final Object saveLock=new Object();
    void saveList(Core.Playlist p,int gen){
        Map<String,List<Core.Category>> cats; Map<String,List<Core.Item>> data;
        // what is written is this playlist's own lists, whatever is opened meanwhile
        synchronized(listLock){ if(gen!=loadGen) return; cats=new HashMap<>(this.cats); data=new HashMap<>(this.data); }
        synchronized(saveLock){ writeList(p,cats,data); }
    }
    void writeList(Core.Playlist p,Map<String,List<Core.Category>> cats,Map<String,List<Core.Item>> data){
        File f=listFile(p), tmp=new File(f.getPath()+".tmp");
        try{
            try(FileOutputStream fo=new FileOutputStream(tmp)){
                fo.write(new byte[]{'R','X','L','3'});
                try(android.util.JsonWriter w=new android.util.JsonWriter(new java.io.BufferedWriter(new java.io.OutputStreamWriter(new java.util.zip.GZIPOutputStream(new ChunkOut(fo,store.key()),65536),"UTF-8"),65536))){
                    w.beginObject();
                    w.name("cats").beginObject();
                    for(Map.Entry<String,List<Core.Category>> e:cats.entrySet()){ w.name(e.getKey()).beginArray(); for(Core.Category x:e.getValue()){ w.beginArray().value(nz(x.id)).value(nz(x.name)).endArray(); } w.endArray(); }
                    w.endObject();
                    w.name("items").beginObject();
                    for(Map.Entry<String,List<Core.Item>> e:data.entrySet()){ w.name(e.getKey()).beginArray();
                        for(Core.Item it:e.getValue()){ w.beginArray().value(nz(it.id)).value(nz(it.name)).value(nz(it.logo)).value(nz(it.category)).value(nz(it.categoryId)).value(nz(it.url)).value(nz(it.kind)).value(nz(it.ext)).value(nz(it.epgId)).value(it.archive).value(it.added).value(nz(it.rating)).endArray(); }
                        w.endArray(); }
                    w.endObject();
                    w.endObject();
                }
            }
            if(!tmp.renameTo(f)){ f.delete(); tmp.renameTo(f); }
        }catch(Throwable t){ tmp.delete(); }
    }
    static String nz(String v){ return v==null?"":v; }
    List<Core.Item> data(String kind){ List<Core.Item> l=data.get(kind); return l==null?new ArrayList<>():l; }
    void loadCache(Core.Playlist p){
        File f=listFile(p);
        if(!f.exists()||f.length()<20) return;
        try(java.io.InputStream fi=new java.io.BufferedInputStream(new java.io.FileInputStream(f),65536)){
            byte[] mg=new byte[4]; if(fi.read(mg)!=4||mg[0]!='R'||mg[3]!='3') return;
            Map<String,List<Core.Category>> cc=new HashMap<>(); Map<String,List<Core.Item>> dd=new HashMap<>();
            try(android.util.JsonReader r=new android.util.JsonReader(new java.io.BufferedReader(new java.io.InputStreamReader(new java.util.zip.GZIPInputStream(new ChunkIn(fi,store.key()),65536),"UTF-8"),65536))){
                r.beginObject();
                while(r.hasNext()){ String n=r.nextName();
                    if(n.equals("cats")){ r.beginObject(); while(r.hasNext()){ String k=r.nextName(); List<Core.Category> l=new ArrayList<>(); r.beginArray();
                        while(r.hasNext()){ r.beginArray(); l.add(new Core.Category(r.nextString(),r.nextString())); r.endArray(); } r.endArray(); cc.put(k,l); } r.endObject(); }
                    else if(n.equals("items")){ r.beginObject(); while(r.hasNext()){ String k=r.nextName(); List<Core.Item> l=new ArrayList<>(); r.beginArray();
                        while(r.hasNext()){ r.beginArray(); Core.Item it=new Core.Item(r.nextString(),r.nextString(),r.nextString(),r.nextString(),r.nextString(),r.nextString(),r.nextString());
                            it.ext=r.nextString(); it.epgId=r.nextString(); it.archive=r.nextInt(); it.added=r.nextLong(); it.rating=r.nextString(); r.endArray(); l.add(it); }
                        r.endArray(); dd.put(k,l); } r.endObject(); }
                    else r.skipValue(); }
                r.endObject();
            }
            synchronized(listLock){ if(active!=p) return; for(String k:dd.keySet()) if(!data.containsKey(k)){ data.put(k,dd.get(k)); if(cc.containsKey(k)) cats.put(k,cc.get(k)); } }
        }catch(Throwable t){ /* an unreadable saved list: a fresh one loads */ }
    }
    /** "Updating 45%" next to the playlist capsule while a list loads (−1 = not updating). */
    volatile int updPct=-1; TextView capStatus;
    void setPct(double v){ int n=(int)Math.max(0,Math.min(99,Math.round(v))); if(n==updPct) return; updPct=n; ui.post(this::updateCapStatus); }
    static double frac(long read,long total){ return total>0?Math.min(1.0,(double)read/total):1-Math.exp(-read/(6.0*1024*1024)); }
    void updateCapStatus(){
        spinHome();
        TextView t=capStatus; if(t==null) return;
        Core.Playlist a=active; String txt=""; int col=MUT;
        if(a!=null){
            if(refreshing&&updPct>=0){ txt="Updating "+updPct+"%"; col=GOLD; }
            else if(!a.lastError.isEmpty()){ txt="Update failed"; col=0xFFF87171; }
            else if(a.updatedAt>0){
                java.util.Calendar c=java.util.Calendar.getInstance(), u=java.util.Calendar.getInstance(); u.setTimeInMillis(a.updatedAt);
                boolean today=c.get(java.util.Calendar.YEAR)==u.get(java.util.Calendar.YEAR)&&c.get(java.util.Calendar.DAY_OF_YEAR)==u.get(java.util.Calendar.DAY_OF_YEAR);
                txt=(today?"":"Upd. ")+new java.text.SimpleDateFormat(today?"h:mm a":"d MMM",Locale.US).format(new java.util.Date(a.updatedAt));
            }
        }
        t.setText(txt); t.setTextColor(col); t.setVisibility(txt.isEmpty()?View.GONE:View.VISIBLE);
    }
    void loadActive(boolean manual){
        if(active==null) return;
        if(refreshing&&!manual) return;
        final Core.Playlist p=active; final int gen=++loadGen;
        halfList=false; loading=data.isEmpty(); refreshing=true; // with a list on screen the update is silent
        updPct=0;
        for(String k:new String[]{"movie","series","live"}) loadState.put(k,p.kindEnabled(k)?"Waiting…":"Off");
        if(manual) ui.post(()->toast("Updating in the background…")); // never in front: lists fill in as they arrive
        changed();
        io.execute(()->{
            try{
                boolean ok;
                // an M3U link that is an Xtream link loads as Xtream (expiry, movie info, series), like v1
                if(Core.adoptXtreamLink(p)) store.savePlaylists(playlists);
                if("xtream".equals(p.type)){
                    try{ ok=loadXtream(p,gen); }
                    catch(Throwable xe){
                        if(gen!=loadGen) return;
                        if(p.m3u.isEmpty()) throw xe;
                        ok=loadM3u(p,gen,p.m3u); // the Xtream login did not answer: the saved M3U link still works
                    }
                } else ok=loadM3u(p,gen,null);
                if(!ok) return;
                p.updatedAt=System.currentTimeMillis(); p.lastError="";
                store.savePlaylists(playlists);
                if(gen==loadGen){
                    computeHome(); loading=false; refreshing=false; updPct=-1; changed(); ui.post(this::hideUpdating);
                    if(manual) ui.post(()->toast("Playlist updated"));
                    if(!halfList) saveList(p,gen); // after the screen is free: a big list takes a while to write
                }
            }catch(Throwable e){
                if(gen!=loadGen) return;
                p.lastError=String.valueOf(e.getMessage()); if(p.lastError.isEmpty()) p.lastError="error"; store.savePlaylists(playlists);
                if(manual||data.isEmpty()) ui.post(()->toast(data.isEmpty()?"Playlist could not load: "+e.getMessage():"Update failed, the saved list is still here"));
            }finally{
                if(gen==loadGen){ refreshing=false; updPct=-1; if(loading){ loading=false; ui.post(this::hideUpdating); } changed(); }
            }
        });
    }
    volatile boolean halfList=false;
    boolean loadXtream(Core.Playlist p,int gen) throws Exception {
        halfList=false;
        Core.Xtream x=new Core.Xtream(p);
        JSONObject auth=x.auth();
        JSONObject u=auth.optJSONObject("user_info");
        if(u!=null&&u.has("auth")&&u.optInt("auth",1)==0) throw new Exception("The server refused the login");
        if(u==null&&!p.m3u.isEmpty()) throw new Exception("No Xtream answer"); // converted M3U link: use the M3U list
        String exp="";
        if(u!=null){ long e=u.optLong("exp_date",0); if(e>0) exp=new java.text.SimpleDateFormat("dd MMM yyyy",Locale.US).format(new java.util.Date(e*1000));
            String st=u.optString("status",""); if(!st.isEmpty()&&!st.equalsIgnoreCase("Active")) exp=st+(exp.isEmpty()?"":" · "+exp); }
        p.expiry=exp;
        setPct(5);
        List<String> kinds=new ArrayList<>();
        for(String kind:new String[]{"movie","series","live"}) if(p.kindEnabled(kind)) kinds.add(kind);
        int n=Math.max(1,kinds.size()); boolean answered=false;
        for(int i=0;i<kinds.size();i++){
            String kind=kinds.get(i);
            final double base=5+90.0*i/n, share=90.0/n;
            loadState.put(kind,"Updating…"); changed();
            List<Core.Category> c; boolean noCats=false;
            try{ c=x.categories(kind); }catch(Core.NotListException e){ c=new ArrayList<>(); noCats=true; }
            setPct(base+share*0.1);
            Map<String,String> names=new HashMap<>(); for(Core.Category cc:c) names.put(cc.id,cc.name);
            x.progress=(r,t)->setPct(base+share*(0.1+0.85*frac(r,t)));
            List<Core.Item> items;
            try{ items=x.streams(kind,names); answered=true; }catch(Core.NotListException e){ items=null; }
            x.progress=null;
            int shown;
            synchronized(listLock){
                if(gen!=loadGen) return false;
                List<Core.Item> had=data.get(kind);
                // an error or an empty answer never takes away a list that is already here
                if(items==null&&cacheLoading) halfList=true; // its saved list is still being read: don't write over it
                boolean keep=had!=null&&!had.isEmpty()&&(items==null||items.isEmpty());
                if(!keep){ if(items==null) items=new ArrayList<>(); data.put(kind,items); if(!noCats||!cats.containsKey(kind)) cats.put(kind,c); }
                shown=data(kind).size();
            }
            loadState.put(kind,fmtN(shown)); setPct(base+share); changed();
        }
        if(!answered&&!kinds.isEmpty()) throw new Exception("The server sent no list");
        return true;
    }
    boolean loadM3u(Core.Playlist p,int gen,String link) throws Exception {
        for(String k:new String[]{"movie","series","live"}) loadState.put(k,"Updating…"); changed();
        setPct(3);
        List<Core.Item> all=link==null&&!p.m3uFile.isEmpty()?Core.fetchM3uFile(p.m3uFile)
            :Core.fetchM3u(link!=null?link:p.m3u,p.ua(),(r,t)->setPct(3+92*frac(r,t)));
        if(all.isEmpty()) throw new Exception("No channels or videos in this list");
        Map<String,List<Core.Item>> nd=new HashMap<>(); Map<String,List<Core.Category>> nc=new HashMap<>();
        for(String kind:new String[]{"live","movie","series"}){
            List<Core.Item> items=new ArrayList<>(); Map<String,Core.Category> cm=new LinkedHashMap<>();
            for(Core.Item it:all) if(kind.equals(it.kind)){ items.add(it); if(!cm.containsKey(it.categoryId)) cm.put(it.categoryId,new Core.Category(it.categoryId,it.category)); }
            nd.put(kind,items); nc.put(kind,new ArrayList<>(cm.values()));
        }
        synchronized(listLock){ if(gen!=loadGen) return false; data.putAll(nd); cats.putAll(nc); }
        for(Map.Entry<String,List<Core.Item>> e:nd.entrySet()) loadState.put(e.getKey(),fmtN(e.getValue().size()));
        return true;
    }
    void changed(){ ui.post(()->{ updateCapStatus(); dataVer++; if(!stack.isEmpty()) stack.get(stack.size()-1).ver=dataVer; if(overlayOn) drawUpdating(); if(onDataChanged!=null&&!overlayOn) onDataChanged.run(); }); }

    // ================= UPDATING SCREEN =================
    void showUpdating(){ ui.post(()->{ overlayOn=true; overlay.setAlpha(1f); overlay.setVisibility(View.VISIBLE); drawUpdating(); }); }
    void hideUpdating(){
        if(!overlayOn) return; overlayOn=false;
        drawUpdating();
        ui.postDelayed(()->overlay.animate().alpha(0f).setDuration(250).withEndAction(()->{ overlay.setVisibility(View.GONE); if(onDataChanged!=null) onDataChanged.run(); }).start(),500);
    }
    void drawUpdating(){
        overlay.removeAllViews(); overlay.setBackgroundColor(BG);
        LinearLayout col=vbox(); col.setGravity(Gravity.CENTER_HORIZONTAL); col.setPadding(dp(16),0,dp(16),0);
        TextView head=text(loading?"Updating media":"All done",18,0xFF111111,true); head.setGravity(Gravity.CENTER); head.setBackground(round(GOLD,dp(14),0,0));
        col.addView(head,new LinearLayout.LayoutParams(-1,dp(58)));
        LinearLayout cards=hbox(); cards.setPadding(0,dp(10),0,0);
        String[][] ks={{"movie","Movies"},{"series","Series"},{"live","Live TV"}};
        String cur=null;
        for(int i=0;i<3;i++){
            String st=loadState.getOrDefault(ks[i][0],"Waiting…"); boolean busy=st.startsWith("Updating"); if(busy) cur=ks[i][1];
            boolean done=!busy&&!st.startsWith("Waiting")&&!st.equals("Off");
            LinearLayout c=vbox(); c.setGravity(Gravity.CENTER); c.setBackground(round(SURF,dp(16),busy?GOLD:LINE,1));
            TextView a=text(ks[i][1],18,TXT,true); a.setGravity(Gravity.CENTER); c.addView(a,new LinearLayout.LayoutParams(-2,-2));
            TextView b=text(done?st+" ✓":st,13,busy?GOLD:done?0xFF4ADE80:MUT,busy); b.setGravity(Gravity.CENTER); b.setPadding(0,dp(8),0,0); c.addView(b,new LinearLayout.LayoutParams(-2,-2));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(104),1); if(i>0) lp.leftMargin=dp(10); cards.addView(c,lp);
        }
        col.addView(cards,new LinearLayout.LayoutParams(-1,-2));
        ImageView logo=new ImageView(this); logo.setImageResource(R.drawable.ic_logo_golden);
        LinearLayout.LayoutParams ll=new LinearLayout.LayoutParams(dp(110),dp(110)); ll.topMargin=dp(48); col.addView(logo,ll);
        TextView brand=text("",22,TXT,true); brand.setText(android.text.Html.fromHtml("Re<font color='#F5B800'>X</font> IPTV",0)); brand.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bl=new LinearLayout.LayoutParams(-2,-2); bl.topMargin=dp(10); col.addView(brand,bl);
        if(loading){ ProgressBar pb=new ProgressBar(this); pb.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(GOLD));
            LinearLayout.LayoutParams pl=new LinearLayout.LayoutParams(dp(44),dp(44)); pl.topMargin=dp(30); col.addView(pb,pl); }
        TextView msg=text(loading?(cur==null?"Connecting to your server…":"Now updating "+cur+".\nPlease wait…"):"Your playlist is ready",17,TXT,true);
        msg.setGravity(Gravity.CENTER); msg.setLineSpacing(dp(4),1f);
        LinearLayout.LayoutParams ml=new LinearLayout.LayoutParams(-2,-2); ml.topMargin=dp(22); col.addView(msg,ml);
        if(active!=null){ TextView pn=text(active.name,13,MUT,false); pn.setGravity(Gravity.CENTER); LinearLayout.LayoutParams nl=new LinearLayout.LayoutParams(-2,-2); nl.topMargin=dp(8); col.addView(pn,nl); }
        overlay.addView(col,new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER));
    }

    // ================= PLAYLIST SHEET =================
    /** v1 bar: the playlist in use (name + server) with ⌄; tap it for the playlists card. */
    View playlistBar(){
        LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(16),dp(8),dp(12),dp(8));
        r.setBackgroundColor((BG&0x00FFFFFF)|0xB3000000);
        LinearLayout tc=vbox();
        TextView n=text(active.name,15,TXT,true); n.setSingleLine(); n.setEllipsize(TextUtils.TruncateAt.END); tc.addView(n);
        String sub="m3u".equals(active.type)?(active.m3uFileName.isEmpty()?active.m3u:active.m3uFileName):active.server;
        if(loading) sub="Updating in the background…  "+statusLine();
        TextView st=text(sub,12,MUT,false); st.setSingleLine(); st.setEllipsize(TextUtils.TruncateAt.END); st.setPadding(0,dp(2),0,0); tc.addView(st);
        r.addView(tc,new LinearLayout.LayoutParams(0,-2,1));
        ImageView ch=new ImageView(this); ch.setImageResource(R.drawable.ic_chevron_down); ch.setColorFilter(TXT);
        r.addView(ch,new LinearLayout.LayoutParams(dp(24),dp(24)));
        r.setOnClickListener(v->playlistPopup());
        return r;
    }
    View capsule(){
        LinearLayout c=hbox(); c.setGravity(Gravity.CENTER_VERTICAL); c.setPadding(dp(12),0,dp(8),0);
        c.setBackground(round(0x33000000,dp(16),0x66F5B800,1));
        View dot=new View(this); dot.setBackground(round(active!=null&&active.lastError.isEmpty()?0xFF4ADE80:0xFFF87171,dp(4),0,0));
        c.addView(dot,new LinearLayout.LayoutParams(dp(8),dp(8)));
        TextView t=text(active==null?"No playlist":active.name,13,TXT,true); t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); int wd=getResources().getConfiguration().screenWidthDp; t.setMaxWidth(dp(Math.max(60,Math.min(120,wd-354+(wd<400?43:0))))); // room for the update text and the buttons
        t.setPadding(dp(7),0,dp(2),0);
        c.addView(t,new LinearLayout.LayoutParams(-2,-2));
        ImageView ch=new ImageView(this); ch.setImageResource(R.drawable.ic_chevron_down); ch.setColorFilter(GOLD);
        c.addView(ch,new LinearLayout.LayoutParams(dp(18),dp(18)));
        c.setOnClickListener(v->playlistPopup());
        return c;
    }
    /** Same as v1: a card in the middle with the playlists (name + server), a tick on the one in use, and Add playlist. */
    void playlistPopup(){
        android.app.Dialog d=new android.app.Dialog(this); if(d.getWindow()!=null) d.getWindow().setWindowAnimations(android.R.style.Animation_Dialog);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout col=vbox(); col.setBackground(round(SURF,dp(20),LINE,1)); col.setPadding(0,dp(16),0,dp(14));
        TextView h=text("Playlists",17,GOLD,true); h.setPadding(dp(20),0,dp(20),dp(10)); col.addView(h);
        ScrollView sv=new ScrollView(this); LinearLayout list=vbox(); sv.addView(list);
        for(Core.Playlist p:playlists){
            boolean on=active!=null&&p.id.equals(active.id);
            LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(20),dp(10),dp(6),dp(10));
            if(on) r.setBackgroundColor(SURF2); else r.setBackground(ripple());
            LinearLayout tc=vbox();
            LinearLayout nameRow=hbox(); nameRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView nm=text(p.name,16,on?GOLD:TXT,on); nm.setSingleLine(); nm.setEllipsize(TextUtils.TruncateAt.END);
            nameRow.addView(nm,new LinearLayout.LayoutParams(0,-2,1));
            if(on){ ImageView ck=new ImageView(this); ck.setImageResource(R.drawable.ic_check); ck.setColorFilter(GOLD); nameRow.addView(ck,new LinearLayout.LayoutParams(dp(20),dp(20))); }
            tc.addView(nameRow);
            for(String line:playlistLines(p)){
                TextView st=text(line,13,MUT,false); st.setSingleLine(); st.setEllipsize(TextUtils.TruncateAt.END); st.setPadding(0,dp(3),0,0); tc.addView(st); }
            String state=playlistState(p);
            if(!state.isEmpty()){ TextView ss=text(state,12,!p.lastError.isEmpty()?0xFFF87171:MUT,false); ss.setSingleLine(); ss.setEllipsize(TextUtils.TruncateAt.END); ss.setPadding(0,dp(3),0,0); tc.addView(ss); }
            r.addView(tc,new LinearLayout.LayoutParams(0,-2,1));
            // edit and update right on the row: no need to hold it
            ImageView ed=iconBtn(R.drawable.ic_edit,"Edit "+p.name,v->{ d.dismiss(); push(()->showAddPlaylist(p,p.type)); });
            ed.setColorFilter(TXT); r.addView(ed);
            ImageView up=iconBtn(R.drawable.ic_refresh,"Update "+p.name,v->{ d.dismiss(); if(!on){ switchTo(p); go("home"); loadActive(true); } else updateNow(); });
            up.setColorFilter(GOLD); r.addView(up);
            r.setOnClickListener(v->{ d.dismiss(); if(!on){ switchTo(p); go("home"); } });
            r.setOnLongClickListener(v->{ d.dismiss(); playlistMenu(p); return true; });
            list.addView(r);
            View dv=new View(this); dv.setBackgroundColor(LINE); LinearLayout.LayoutParams dl=new LinearLayout.LayoutParams(-1,1); dl.leftMargin=dp(20); list.addView(dv,dl);
        }
        int maxH=(int)(getResources().getDisplayMetrics().heightPixels*0.5f);
        col.addView(sv,new LinearLayout.LayoutParams(-1,Math.min(maxH,Math.max(dp(74)*Math.max(1,playlists.size()),dp(300)))));
        TextView add=goldButton("+  Add playlist"); add.setOnClickListener(v->{ d.dismiss(); addPlaylistSheet(); });
        LinearLayout.LayoutParams al=new LinearLayout.LayoutParams(-1,dp(48)); al.setMargins(dp(16),dp(14),dp(16),0); col.addView(add,al);
        d.setContentView(col);
        android.view.Window w=d.getWindow();
        if(w!=null){ w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setLayout(getResources().getDisplayMetrics().widthPixels-dp(28),-2); w.setDimAmount(0.6f); w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setGravity(Gravity.TOP|Gravity.CENTER_HORIZONTAL); // drops down under the capsule, like v1
            android.view.WindowManager.LayoutParams a=w.getAttributes(); a.y=dp(58); w.setAttributes(a);
            w.setWindowAnimations(android.R.style.Animation_Dialog); }
        d.show();
    }
    /** The link on top; an M3U link that loads as Xtream also shows its Xtream server under it (like v1). */
    List<String> playlistLines(Core.Playlist p){
        List<String> l=new ArrayList<>();
        if("m3u".equals(p.type)) l.add(p.m3uFileName.isEmpty()?p.m3u:p.m3uFileName);
        else if(!p.m3u.isEmpty()){ l.add(p.m3u); l.add("Xtream  ·  "+p.server+"  ·  "+p.user); }
        else l.add(p.server);
        return l;
    }
    /** Expiry and, if the last update did not work, Update failed under it. */
    String playlistState(Core.Playlist p){
        String e=p.expiry.isEmpty()?"":"Expires "+p.expiry;
        if(!p.lastError.isEmpty()) return e.isEmpty()?"Update failed":e+"  ·  Update failed";
        return e;
    }
    void playlistSheet(){
        android.app.Dialog d=new android.app.Dialog(this); if(d.getWindow()!=null) d.getWindow().setWindowAnimations(android.R.style.Animation_Dialog);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout col=vbox(); col.setPadding(dp(16),dp(10),dp(16),dp(20));
        GradientDrawable bg=new GradientDrawable(); bg.setColor(SURF); bg.setCornerRadii(new float[]{dp(22),dp(22),dp(22),dp(22),0,0,0,0}); col.setBackground(bg);
        View handle=new View(this); handle.setBackground(round(LINE,dp(3),0,0));
        LinearLayout.LayoutParams hl=new LinearLayout.LayoutParams(dp(40),dp(5)); hl.gravity=Gravity.CENTER_HORIZONTAL; hl.bottomMargin=dp(14); col.addView(handle,hl);
        col.addView(text("Playlists",18,TXT,true));
        ScrollView sv=new ScrollView(this); LinearLayout list=vbox(); list.setPadding(0,dp(10),0,0); sv.addView(list);
        for(Core.Playlist p:playlists){
            boolean on=active!=null&&p.id.equals(active.id);
            LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(12),dp(10),dp(4),dp(10));
            r.setBackground(round(on?0x1FF5B800:SURF2,dp(14),on?GOLD:0,1));
            ImageView ic=new ImageView(this); ic.setImageResource(on?R.drawable.ic_check:R.drawable.ic_playlist); ic.setColorFilter(on?GOLD:MUT);
            r.addView(ic,new LinearLayout.LayoutParams(dp(22),dp(22)));
            LinearLayout tc=vbox(); tc.setPadding(dp(12),0,dp(6),0);
            tc.addView(text(p.name,15,TXT,true));
            String sub=("m3u".equals(p.type)?"M3U":"Xtream")+(p.expiry.isEmpty()?"":"  ·  Expires "+p.expiry)+(p.lastError.isEmpty()?"":"  ·  Last update failed");
            TextView st=text(sub,12,MUT,false); st.setPadding(0,dp(3),0,0); tc.addView(st);
            r.addView(tc,new LinearLayout.LayoutParams(0,-2,1));
            r.addView(iconBtn(R.drawable.ic_more,"More",v->{ d.dismiss(); playlistMenu(p); }));
            r.setOnClickListener(v->{ d.dismiss(); if(!on){ switchTo(p); go("home"); } });
            LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,-2); rl.bottomMargin=dp(8); list.addView(r,rl);
        }
        col.addView(sv,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout acts=group(); acts.setBackground(round(SURF2,dp(14),0,0));
        LinearLayout.LayoutParams al=new LinearLayout.LayoutParams(-1,-2); al.topMargin=dp(6);
        acts.addView(setRow(R.drawable.ic_add,"Add playlist","",v->{ d.dismiss(); addPlaylistSheet(); }));
        if(active!=null) acts.addView(setRow(R.drawable.ic_refresh,"Update media","",v->{ d.dismiss(); updateNow(); }));
        acts.addView(setRow(R.drawable.ic_settings,"Settings","",v->{ d.dismiss(); push(this::showSettings); }));
        col.addView(acts,al);
        d.setContentView(col);
        android.view.Window w=d.getWindow();
        if(w!=null){ w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setLayout(-1,-2); w.setGravity(Gravity.BOTTOM); w.setWindowAnimations(android.R.style.Animation_InputMethod);
            w.setDimAmount(0.6f); w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND); }
        d.show();
    }

    /** Home rows worked out off the screen thread: big lists (200k+ movies) take a moment to sort. */
    volatile List<Core.Item> homeSlides=new ArrayList<>(), homeMovies=new ArrayList<>(), homeSeries=new ArrayList<>(), homeRecent=new ArrayList<>();
    void computeHome(){
        try{
            List<Core.Item> m=newest(data.get("movie"),30,false), s=newest(data.get("series"),30,false);
            List<Core.Item> sl=new ArrayList<>();
            for(Core.Item it:merge(m,s)) if(it.logo!=null&&!it.logo.trim().isEmpty()) sl.add(it);
            Collections.sort(sl,(x,y)->Long.compare(y.added,x.added));
            homeSlides=sl.size()>8?new ArrayList<>(sl.subList(0,8)):sl; homeMovies=m; homeSeries=s; homeRecent=recentItems(30);
            saveHomeSnap();
        }catch(Throwable ignored){}
    }
    /** Small copy of Home (slider + rows) so it shows the moment the app opens; the big list loads behind it. */
    File homeSnapFile(Core.Playlist p){ return new File(getFilesDir(),"home_"+Integer.toHexString(p.id.hashCode())+".json"); }
    static JSONArray itemsJson(List<Core.Item> l) throws Exception { JSONArray a=new JSONArray(); if(l!=null) for(Core.Item it:l)
        a.put(new JSONArray().put(nz(it.id)).put(nz(it.name)).put(nz(it.logo)).put(nz(it.category)).put(nz(it.categoryId)).put(nz(it.url)).put(nz(it.kind)).put(nz(it.ext)).put(it.added).put(nz(it.rating))); return a; }
    static List<Core.Item> itemsFrom(JSONArray a){ List<Core.Item> o=new ArrayList<>(); if(a!=null) for(int i=0;i<a.length();i++){ JSONArray r=a.optJSONArray(i); if(r==null) continue;
        Core.Item it=new Core.Item(r.optString(0),r.optString(1),r.optString(2),r.optString(3),r.optString(4),r.optString(5),r.optString(6)); it.ext=r.optString(7); it.added=r.optLong(8); it.rating=r.optString(9); o.add(it); } return o; }
    void saveHomeSnap(){
        Core.Playlist p=active; if(p==null||(homeSlides.isEmpty()&&homeMovies.isEmpty()&&homeSeries.isEmpty())) return; // never write over a good Home with an empty one
        try{ JSONObject o=new JSONObject(); o.put("slides",itemsJson(homeSlides)); o.put("movies",itemsJson(homeMovies)); o.put("series",itemsJson(homeSeries)); o.put("recent",itemsJson(homeRecent));
            File f=homeSnapFile(p), t=new File(f.getPath()+".tmp"); try(FileOutputStream fo=new FileOutputStream(t)){ fo.write(o.toString().getBytes("UTF-8")); } t.renameTo(f); }catch(Throwable ignored){}
    }
    boolean loadHomeSnap(Core.Playlist p){
        try{ File f=homeSnapFile(p); if(!f.exists()) return false;
            JSONObject o=new JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()),"UTF-8"));
            homeSlides=itemsFrom(o.optJSONArray("slides")); homeMovies=itemsFrom(o.optJSONArray("movies")); homeSeries=itemsFrom(o.optJSONArray("series")); homeRecent=itemsFrom(o.optJSONArray("recent"));
            return !homeSlides.isEmpty()||!homeMovies.isEmpty(); }catch(Throwable t){ return false; }
    }
    void computeHomeAsync(){ io.execute(()->{ computeHome(); changed(); }); }
    static List<Core.Item> merge(List<Core.Item> a,List<Core.Item> b){
        List<Core.Item> o=new ArrayList<>(); if(a!=null) o.addAll(a); if(b!=null) o.addAll(b); return o;
    }
    /** Newest first by the server's "added" time; lists without it: the end of the list is newest. */
    List<Core.Item> newest(List<Core.Item> src,int n,boolean needPicture){
        List<Core.Item> o=new ArrayList<>();
        if(src==null||src.isEmpty()) return o;
        boolean hasAdded=false; for(Core.Item it:src) if(it.added>0){ hasAdded=true; break; }
        List<Core.Item> s=new ArrayList<>(src);
        if(hasAdded) Collections.sort(s,(x,y)->Long.compare(y.added,x.added)); else Collections.reverse(s);
        Set<String> seen=new HashSet<>();
        boolean noAdult=hideAdult();
        for(Core.Item it:s){
            if(needPicture&&(it.logo==null||it.logo.trim().isEmpty())) continue;
            if(noAdult&&adult(it)) continue;
            String nm=cleanName(it.name).toLowerCase(Locale.US); if(!seen.add(it.kind+nm)) continue;
            o.add(it); if(o.size()>=n) break;
        }
        return o;
    }
    Set<String> favCache;
    Set<String> favSet(){ if(favCache==null) favCache=store.favs(); return favCache; }
    void toggleFav(Core.Item it){ Set<String> f=new HashSet<>(favSet()); if(!f.remove(it.key())) f.add(it.key()); store.setFavs(f); favCache=f; }
    List<Core.Item> favItems(String kind){
        List<Core.Item> o=new ArrayList<>(); Set<String> f=favSet(); List<Core.Item> all=data.get(kind);
        if(all!=null&&!f.isEmpty()) for(Core.Item it:all) if(f.contains(it.key())) o.add(it); return o;
    }
    List<Core.Item> recentOf(String kind){
        Map<String,Core.Item> byKey=new HashMap<>(); List<Core.Item> all=data.get(kind); Set<String> want=new HashSet<>(store.recent());
        if(all!=null&&!want.isEmpty()) for(Core.Item it:all){ String k=it.key(); if(want.contains(k)) byKey.put(k,it); }
        List<Core.Item> o=new ArrayList<>(); for(String k:store.recent()){ Core.Item it=byKey.get(k); if(it!=null) o.add(it); }
        return o;
    }
    List<Core.Item> recentItems(int n){
        Set<String> want=new HashSet<>(store.recent()); Map<String,Core.Item> byKey=new HashMap<>();
        if(!want.isEmpty()) for(String k:new String[]{"movie","series","live"}){ List<Core.Item> all=data.get(k); if(all!=null) for(Core.Item it:all){ String kk=it.key(); if(want.contains(kk)) byKey.put(kk,it); } }
        List<Core.Item> o=new ArrayList<>(); for(String k:store.recent()){ Core.Item it=byKey.get(k); if(it!=null){ o.add(it); if(o.size()>=n) break; } }
        return o;
    }
    static List<Core.Item> filter(List<Core.Item> src,String q){
        List<Core.Item> o=new ArrayList<>(); if(src==null) return o; String ql=q.toLowerCase(Locale.US);
        boolean noAdult=HIDE_ADULT;
        for(Core.Item it:src) if(it.name!=null&&it.name.toLowerCase(Locale.US).contains(ql)&&!(noAdult&&adult(it))){ o.add(it); if(o.size()>=500) break; }
        return o;
    }

    // ================= PROGRAM GUIDE SOURCES (like Televizo) =================
    void showEpgSources(){
        List<Epg.Source> src=Epg.withAuto(store,playlists);
        LinearLayout col=vbox(); col.addView(topBar("Program guide",true,iconBtn(R.drawable.ic_add,"Add a guide link",v->addEpgSource())));
        ScrollView sv=new ScrollView(this); LinearLayout l=vbox(); l.setPadding(dp(16),dp(4),dp(16),dp(24)); sv.addView(l);
        col.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout lim=hbox(); lim.setGravity(Gravity.CENTER_VERTICAL); lim.setPadding(dp(14),dp(12),dp(14),dp(12)); lim.setBackground(round(SURF,dp(14),0,0));
        LinearLayout lt=vbox(); lt.addView(text("Active EPG limit",16,TXT,true));
        TextView ld=text("Guides take space and time to load. On weak phones keep only a few on.",12,MUT,false); ld.setPadding(0,dp(4),0,0); lt.addView(ld);
        lim.addView(lt,new LinearLayout.LayoutParams(0,-2,1)); lim.addView(text(Epg.activeCount(src)+" / "+Epg.LIMIT,15,GOLD,true));
        l.addView(lim);
        for(Epg.Source s:src){
            LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(14),dp(10),dp(8),dp(10)); r.setBackground(round(SURF,dp(14),s.on?GOLD:0,1));
            LinearLayout tc=vbox();
            tc.addView(text(s.name,15,s.on?TXT:MUT,true));
            TextView u=text(s.url.replaceAll("password=[^&]*","password=••••"),12,MUT,false); u.setMaxLines(2); u.setEllipsize(TextUtils.TruncateAt.END); u.setPadding(0,dp(3),0,0); tc.addView(u);
            r.addView(tc,new LinearLayout.LayoutParams(0,-2,1));
            android.widget.Switch sw=new android.widget.Switch(this); sw.setChecked(s.on);
            int[][] st={{android.R.attr.state_checked},{}};
            sw.setThumbTintList(new android.content.res.ColorStateList(st,new int[]{GOLD,0xFF9CA0A8})); sw.setTrackTintList(new android.content.res.ColorStateList(st,new int[]{0x80F5B800,0xFF4A4E57}));
            sw.setOnCheckedChangeListener((b,on)->{ List<Epg.Source> all=Epg.sources(store);
                if(on&&Epg.activeCount(all)>=Epg.LIMIT){ b.setChecked(false); toast("Up to "+Epg.LIMIT+" guides at a time"); return; }
                for(Epg.Source x:all) if(x.url.equals(s.url)) x.on=on; Epg.save(store,all);
                if(on) updateEpg(); showEpgSources(); });
            r.addView(sw);
            r.setOnLongClickListener(v->{ dialog().setTitle(s.name).setItems(new String[]{"Remove"},(d,w)->{ List<Epg.Source> all=Epg.sources(store); all.removeIf(x->x.url.equals(s.url)); Epg.save(store,all); showEpgSources(); }).show(); return true; });
            LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,-2); rl.topMargin=dp(10); l.addView(r,rl);
        }
        help(l,"Turn a guide on and it downloads; Update EPG data in Settings loads them again. Without a guide on, channels still show what is on now from the server.");
        setScreen(col);
    }
    void addEpgSource(){
        EditText e=new EditText(this); e.setHint("http://…/xmltv.php or .xml / .xml.gz"); e.setTextColor(TXT); e.setHintTextColor(MUT); e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        dialog().setTitle("Add a guide link").setView(wrap(e)).setPositiveButton("Add",(d,w)->{
            String u=e.getText().toString().trim(); if(!u.startsWith("http")){ toast("Enter a link that starts with http"); return; }
            List<Epg.Source> all=Epg.sources(store); Epg.Source s=new Epg.Source(); s.url=u; try{ s.name=new java.net.URL(u).getHost(); }catch(Exception x){ s.name=u; }
            s.on=Epg.activeCount(all)<Epg.LIMIT; all.add(s); Epg.save(store,all); if(s.on) updateEpg(); showEpgSources(); }).setNegativeButton("Cancel",null).show();
    }
    volatile boolean epgBusy=false;
    void updateEpg(){
        if(epgBusy){ toast("The program guide is already updating"); return; }
        epgBusy=true; toast("Updating the program guide in the background…");
        final String ua=active==null?"ReX IPTV/0.2":active.ua();
        new Thread(()->{ String m; try{ m=Epg.update(getApplicationContext(),store,ua); }catch(Throwable t){ m="Program guide failed"; } epgBusy=false;
            final String fm=m; ui.post(()->{ toast(fm); changed(); }); },"epg").start();
    }

    // ================= TV GUIDE =================
    boolean isXtream(){ return active!=null&&"xtream".equals(active.type); }
    static class Prog { long start,end; String title; }
    final Map<String,List<Prog>> epg=new ConcurrentHashMap<>();
    final Map<String,Long> epgAt=new ConcurrentHashMap<>();
    final ExecutorService epgIo=Executors.newFixedThreadPool(4);
    /** Short guide of one channel (server's get_short_epg), cached 20 minutes. */
    void epgFor(Core.Item it,Runnable done){
        if(!isXtream()||it.id==null||it.id.isEmpty()) return;
        String id=it.id; Long at=epgAt.get(id);
        if(at!=null&&System.currentTimeMillis()-at<20*60*1000) return;
        epgAt.put(id,System.currentTimeMillis());
        final Core.Playlist p=active;
        epgIo.execute(()->{
            List<Prog> out=new ArrayList<>();
            try{
                JSONObject o=new JSONObject(new Core.Xtream(p).api("get_short_epg&stream_id="+Core.enc(id)+"&limit=10"));
                JSONArray a=o.optJSONArray("epg_listings");
                if(a!=null) for(int i=0;i<a.length();i++){ JSONObject e=a.getJSONObject(i); Prog g=new Prog();
                    g.title=Core.Xtream.decodeB64(e.optString("title")).trim();
                    g.start=e.optLong("start_timestamp",0)*1000;
                    g.end=e.optLong("stop_timestamp",e.optLong("end_timestamp",0))*1000;
                    if(g.start>0&&g.end>g.start) out.add(g); }
            }catch(Throwable ignored){}
            epg.put(id,out);
            ui.post(done);
        });
    }
    /** Programmes of a channel: from an XMLTV guide (by its EPG id) when one is on, else the server's short guide. */
    List<Prog> progs(Core.Item it){
        if(it.epgId!=null&&!it.epgId.isEmpty()){ List<Prog> x=Epg.data.get(it.epgId); if(x!=null&&!x.isEmpty()) return x; }
        return epg.get(it.id);
    }
    Prog nowOf(Core.Item it){
        List<Prog> l=progs(it); if(l==null) return null; long t=System.currentTimeMillis();
        for(Prog g:l) if(g.start<=t&&t<g.end) return g; return null;
    }
    void bindNow(Core.Item it,TextView now,View bar,View fill){
        now.setTag(it.id);
        Prog g=nowOf(it);
        if(g!=null){
            SimpleFmt f=new SimpleFmt();
            now.setText(g.title+"  ·  "+f.t(g.start)+"–"+f.t(g.end)); bar.setVisibility(View.VISIBLE);
            double fr=(System.currentTimeMillis()-g.start)/(double)(g.end-g.start);
            bar.post(()->{ ViewGroup.LayoutParams lp=fill.getLayoutParams(); lp.width=(int)(bar.getWidth()*Math.max(0,Math.min(1,fr))); fill.setLayoutParams(lp); });
        } else {
            now.setText(it.category==null?"":it.category); bar.setVisibility(View.INVISIBLE);
            if(progs(it)==null) epgFor(it,()->{ if(it.id.equals(now.getTag())) bindNow(it,now,bar,fill); });
        }
    }
    static class SimpleFmt { final java.text.SimpleDateFormat f=new java.text.SimpleDateFormat("HH:mm",Locale.getDefault()); String t(long ms){ return f.format(new java.util.Date(ms)); } }

    /** Guide grid: 3 hours from 30 minutes ago, programmes sized by length, gold line at now. */
    void showGuide(String title,List<Core.Item> items){
        LinearLayout col=vbox(); col.addView(topBar("TV guide · "+title,true,null));
        final long now=System.currentTimeMillis(), from=now-30*60*1000L, to=from+3*3600*1000L;
        final int chW=dp(92);
        LinearLayout times=hbox(); times.setPadding(chW+dp(8),0,dp(8),dp(6));
        SimpleFmt sf=new SimpleFmt();
        for(int i=0;i<6;i++){ long t=from+i*30*60*1000L; TextView tt=text(sf.t(t),11,MUT,false); times.addView(tt,new LinearLayout.LayoutParams(0,-2,1)); }
        col.addView(times);
        FrameLayout box=new FrameLayout(this); col.addView(box,new LinearLayout.LayoutParams(-1,0,1));
        RecyclerView rv=new RecyclerView(this); Smooth.on(rv); rv.setLayoutManager(new LinearLayoutManager(this)); rv.setPadding(0,0,0,dp(16)); rv.setClipToPadding(false);
        rv.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>(){
            @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p,int t){
                LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(8),dp(3),dp(8),dp(3));
                r.setLayoutParams(new RecyclerView.LayoutParams(-1,dp(62)));
                LinearLayout ch=hbox(); ch.setGravity(Gravity.CENTER_VERTICAL); ch.setId(1);
                ImageView lg=new ImageView(MainActivity.this); lg.setId(2); lg.setPadding(dp(3),dp(3),dp(3),dp(3)); lg.setScaleType(ImageView.ScaleType.FIT_CENTER);
                ch.addView(lg,new LinearLayout.LayoutParams(dp(30),dp(30)));
                TextView nm=text("",12,TXT,true); nm.setId(3); nm.setMaxLines(2); nm.setEllipsize(TextUtils.TruncateAt.END); nm.setPadding(dp(6),0,dp(4),0);
                ch.addView(nm,new LinearLayout.LayoutParams(0,-2,1));
                r.addView(ch,new LinearLayout.LayoutParams(chW,-1));
                LinearLayout cells=hbox(); cells.setId(4); r.addView(cells,new LinearLayout.LayoutParams(0,-1,1));
                return new RecyclerView.ViewHolder(r){};
            }
            @Override public void onBindViewHolder(RecyclerView.ViewHolder h,int pos){
                Core.Item it=items.get(pos); View v=h.itemView;
                loadImage(it.logo,v.findViewById(2),120,R.drawable.ic_tv);
                ((TextView)v.findViewById(3)).setText(it.name);
                LinearLayout cells=v.findViewById(4); cells.removeAllViews(); cells.setTag(it.id);
                List<Prog> l=progs(it);
                if(l==null){ epgFor(it,()->{ int ap=h.getBindingAdapterPosition(); if(ap>=0&&it.id.equals(cells.getTag())) notifyItemChanged(ap); });
                    cells.addView(cell("Loading…",false,1)); }
                else {
                    long cur=from;
                    for(Prog g:l){ if(g.end<=from||g.start>=to) continue;
                        long s=Math.max(g.start,from), e=Math.min(g.end,to);
                        if(s>cur) cells.addView(cell("",false,(s-cur)/60000f)); 
                        cells.addView(cell(g.title,g.start<=now&&now<g.end,(e-s)/60000f)); cur=e; }
                    if(cur==from) cells.addView(cell("No guide for this channel",false,1));
                    else if(cur<to) cells.addView(cell("",false,(to-cur)/60000f));
                }
                v.setOnClickListener(x->play(it,items,null));
            }
            @Override public int getItemCount(){ return items.size(); }
        });
        box.addView(rv,new FrameLayout.LayoutParams(-1,-1));
        View line=new View(this); line.setBackgroundColor(GOLD);
        box.addView(line,new FrameLayout.LayoutParams(dp(2),-1));
        box.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{ int w=r-l-chW-dp(16); int x=chW+dp(8)+(int)(w*((now-from)/(double)(to-from)));
            FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)line.getLayoutParams(); if(lp.leftMargin!=x){ lp.leftMargin=x; line.post(()->line.setLayoutParams(lp)); } });
        setScreen(col);
    }
    View cell(String t,boolean on,float minutes){
        TextView c=text(t,11,on?TXT:(t.isEmpty()?MUT:0xFFD5D7DC),on); c.setMaxLines(2); c.setEllipsize(TextUtils.TruncateAt.END);
        c.setGravity(Gravity.CENTER_VERTICAL); c.setPadding(dp(7),0,dp(4),0);
        c.setBackground(t.isEmpty()?null:round(on?0xFF2B2510:SURF,dp(9),on?GOLD:LINE,1));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,Math.max(0.01f,minutes)); lp.setMargins(dp(2),0,dp(2),0); c.setLayoutParams(lp);
        return c;
    }

    // ================= PICTURES =================
    final LruCache<String,Bitmap> mem=new LruCache<String,Bitmap>((int)(LOW?Math.max(24L<<20,Runtime.getRuntime().maxMemory()/8):Math.max(48L<<20,Runtime.getRuntime().maxMemory()/4))){
        @Override protected int sizeOf(String k,Bitmap b){ return b.getByteCount(); } };
    final java.util.concurrent.ThreadPoolExecutor imgIo=new java.util.concurrent.ThreadPoolExecutor(LOW?4:8,LOW?4:8,30,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.LinkedBlockingDeque<Runnable>(){
        @Override public boolean offer(Runnable r){ return offerFirst(r); } }); // what is on screen now loads first
    final Map<String,Integer> hostSlow=new ConcurrentHashMap<>(); final Map<String,Long> hostSlowAt=new ConcurrentHashMap<>();
    static String hostOf(String u){ try{ return new java.net.URL(u).getHost(); }catch(Exception e){ return ""; } }
    boolean hostDown(String u){ String h=hostOf(u); Integer n=hostSlow.get(h); Long at=hostSlowAt.get(h);
        if(n==null||n<3||at==null) return false; if(System.currentTimeMillis()-at>3*60*1000){ hostSlow.remove(h); return false; } return true; }
    boolean stillWanted(String url){
        synchronized(waiters){ List<java.lang.ref.WeakReference<ImageView>> ws=waiters.get(url); if(ws==null) return false;
            for(java.lang.ref.WeakReference<ImageView> r:ws){ ImageView v=r.get(); if(v!=null&&url.equals(v.getTag())) return true; } }
        return false;
    }
    final Set<String> inFlight=Collections.newSetFromMap(new ConcurrentHashMap<>());
    final Map<String,List<java.lang.ref.WeakReference<ImageView>>> waiters=new HashMap<>();
    final Map<String,Long> failedAt=new ConcurrentHashMap<>();
    File imgDir(){ File d=new File(getCacheDir(),"img"); d.mkdirs(); return d; }

    /** Poster: the provider's picture; if there is none (or it fails), a frame from the video itself. */
    void poster(Core.Item it,ImageView iv,int w){
        int ph="live".equals(it.kind)?R.drawable.ic_tv:R.drawable.ic_movie;
        if((it.logo==null||it.logo.trim().isEmpty())&&adult(it)){ iv.setTag(null); adultPlaceholder(iv); return; }
        boolean frameOk=!"live".equals(it.kind)&&!"series".equals(it.kind)&&it.url!=null&&!it.url.isEmpty()&&"On".equals(store.pref("frames","Off"));
        String url=Core.normalizeLogoUrl(it.logo,active==null?null:Core.logoBase(active));
        if(url.isEmpty()||(failedAt.containsKey(url)&&System.currentTimeMillis()-failedAt.get(url)<3*60*1000)){
            if(frameOk) frame(it,iv,ph); else { iv.setTag(null); placeholder(iv,ph); }
            return;
        }
        loadImage(it.logo,iv,w,ph,frameOk?()->{ if(url.equals(iv.getTag())) frame(it,iv,ph); }:null);
    }
    void loadImage(String raw,ImageView iv,int w,int ph){ loadImage(raw,iv,w,ph,null); }
    final Map<String,String> imgErr=new ConcurrentHashMap<>();
    String pictureInfo(Core.Item it){
        String u=Core.normalizeLogoUrl(it.logo,active==null?null:Core.logoBase(active));
        if(u.isEmpty()) return "No picture link from the provider"+(frameFile(it).exists()?" · using a frame from the video":"");
        String st=mem.get(u)!=null?"Loaded":imgErr.containsKey(u)?imgErr.get(u):inFlight.contains(u)?"Loading…":"Not loaded yet";
        String host=""; try{ host=Uri.parse(u).getHost(); }catch(Throwable ignored){}
        return st+(host==null||host.isEmpty()?"":"\nfrom "+host);
    }
    void placeholder(ImageView iv,int res){
        iv.setScaleType(ImageView.ScaleType.CENTER); iv.setImageResource(res); iv.setColorFilter(0xFF4A4E57);
    }
    static final java.util.regex.Pattern ADULT=java.util.regex.Pattern.compile("(?i)(18\\s*\\+|\\+\\s*18|\\bxxx\\b|\\badults?\\b|\\bporn|\\berotic|\\bplayboy|\\bhustler|\\bbrazzers|\\bredlight|\\bpenthouse)");
    static boolean adult(String... names){ for(String n:names) if(n!=null&&ADULT.matcher(n).find()) return true; return false; }
    static boolean adult(Core.Item it){ return adult(it.name,it.category); }
    /** A clear 18+ mark where the provider gave no picture for adult content. */
    android.graphics.drawable.Drawable adultMark(){
        android.graphics.drawable.ShapeDrawable sd=new android.graphics.drawable.ShapeDrawable(new android.graphics.drawable.shapes.OvalShape()){
            @Override public void draw(android.graphics.Canvas c){
                android.graphics.Rect b=getBounds(); android.graphics.Paint p=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                float r=Math.min(b.width(),b.height())/2f-dp(2); p.setColor(0xFFE53935); c.drawCircle(b.exactCenterX(),b.exactCenterY(),r,p);
                p.setColor(Color.WHITE); p.setTextAlign(android.graphics.Paint.Align.CENTER); p.setTypeface(BOLD!=null?BOLD:Typeface.DEFAULT_BOLD); p.setTextSize(r*0.85f);
                c.drawText("18+",b.exactCenterX(),b.exactCenterY()-(p.descent()+p.ascent())/2f,p); } };
        sd.setIntrinsicWidth(dp(34)); sd.setIntrinsicHeight(dp(34)); return sd;
    }
    void adultPlaceholder(ImageView iv){ iv.setScaleType(ImageView.ScaleType.CENTER); iv.setColorFilter(null); iv.setImageDrawable(adultMark()); }
    boolean hideAdult(){ return "On".equals(store.pref("hide_adult","Off")); }
    void loadImage(String raw,ImageView iv,int w,int ph,Runnable onFail){
        if(raw!=null&&raw.startsWith("file://")){ String fp=android.net.Uri.parse(raw).getPath(); iv.setTag(raw); Bitmap hit=mem.get(raw);
            if(hit!=null){ show(iv,hit); return; } placeholder(iv,ph);
            diskIo.execute(()->{ Bitmap b=android.graphics.BitmapFactory.decodeFile(fp); if(b!=null){ mem.put(raw,b); ui.post(()->{ if(raw.equals(iv.getTag())) show(iv,b); }); } });
            return; }
        String url=Core.normalizeLogoUrl(raw,active==null?null:Core.logoBase(active));
        if(url==null||url.isEmpty()){ iv.setTag(null); placeholder(iv,ph); if(onFail!=null) onFail.run(); return; }
        iv.setTag(url);
        Bitmap b=mem.get(url);
        if(b!=null){ show(iv,b); return; }
        placeholder(iv,ph);
        Long f=failedAt.get(url); if(f!=null&&System.currentTimeMillis()-f<3*60*1000){ if(onFail!=null) onFail.run(); return; }
        synchronized(waiters){ List<java.lang.ref.WeakReference<ImageView>> ws=waiters.get(url); if(ws==null){ ws=new ArrayList<>(); waiters.put(url,ws); } ws.add(new java.lang.ref.WeakReference<>(iv)); }
        if(onFail!=null) synchronized(failCbs){ List<Runnable> l=failCbs.get(url); if(l==null){ l=new ArrayList<>(); failCbs.put(url,l); } l.add(onFail); }
        if(!inFlight.add(url)) return;
        final String ua=active==null?"ReX IPTV/0.2":active.ua();
        final String referer=active==null?null:Core.logoBase(active);
        // saved pictures come from their own quick lane, never behind slow downloads
        diskIo.execute(()->{
            Bitmap d=fromDisk(url,w);
            if(d!=null){ deliver(url,d); return; }
            imgIo.execute(()->{
                if(!stillWanted(url)){ inFlight.remove(url); synchronized(waiters){ waiters.remove(url); } synchronized(failCbs){ failCbs.remove(url); } return; }
                Bitmap bmp=null;
                if(hostDown(url)) imgErr.put(url,"server too slow ("+hostOf(url)+"), trying again in a few minutes");
                else if(download(url,ua,referer)) bmp=fromDisk(url,w);
                deliver(url,bmp);
            });
        });
    }
    void deliver(String url,Bitmap bmp){
        inFlight.remove(url);
        List<java.lang.ref.WeakReference<ImageView>> ws; synchronized(waiters){ ws=waiters.remove(url); }
        List<Runnable> fc; synchronized(failCbs){ fc=failCbs.remove(url); }
        if(bmp==null){ failedAt.put(url,System.currentTimeMillis()); if(fc!=null) ui.post(()->{ for(Runnable r:fc) r.run(); }); return; }
        imgErr.remove(url); mem.put(url,bmp); final Bitmap fb=bmp;
        ui.post(()->{ if(ws!=null) for(java.lang.ref.WeakReference<ImageView> r:ws){ ImageView v=r.get(); if(v!=null&&url.equals(v.getTag())) show(v,fb); } });
    }
    final java.util.concurrent.ExecutorService diskIo=Executors.newFixedThreadPool(3);
    final Map<String,String> hostScheme=new ConcurrentHashMap<>(); // host → the scheme that answered (many IPTV picture hosts are http only)
    final Map<String,List<Runnable>> failCbs=new HashMap<>();
    void show(ImageView iv,Bitmap b){
        iv.setColorFilter(null);
        boolean logo=iv.getPaddingLeft()>0;
        iv.setScaleType(logo?ImageView.ScaleType.FIT_CENTER:ImageView.ScaleType.CENTER_CROP);
        iv.setImageBitmap(b);
    }
    File cacheFile(String url){ return new File(imgDir(),Integer.toHexString(url.hashCode())+"_"+url.length()); }
    Bitmap fromDisk(String url,int w){
        try{
            if(url.startsWith("data:image/")){ int c=url.indexOf(','); if(c<0) return null;
                return decode(android.util.Base64.decode(url.substring(c+1),android.util.Base64.DEFAULT),w); }
            File f=cacheFile(url);
            if(!f.exists()||f.length()==0) return null;
            Bitmap b=decode(java.nio.file.Files.readAllBytes(f.toPath()),w); if(b==null) f.delete(); return b;
        }catch(Throwable t){ return null; }
    }
    /** Download a picture into the disk cache (saved under the address the playlist gives).
        Tries the scheme that worked before for this host, then the other one (http / https),
        then a browser User-Agent when the server refuses. */
    boolean download(String url,String ua,String referer){
        if(url.startsWith("data:image/")) return true;
        String host=hostOf(url), pref=hostScheme.get(host);
        String other=url.startsWith("https://")?"http://"+url.substring(8):url.startsWith("http://")?"https://"+url.substring(7):null;
        List<String> tries=new ArrayList<>();
        if(pref!=null&&other!=null&&other.startsWith(pref+"://")){ tries.add(other); tries.add(url); } else { tries.add(url); if(other!=null) tries.add(other); }
        boolean allNet=true; String err=null;
        for(int i=0;i<tries.size();i++){
            String u=tries.get(i);
            for(int att=0;att<2;att++){
                try{
                    int code=fetchTo(u,att==0?ua:"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36",referer,cacheFile(url),i==0?7000:4000);
                    if(code==200){ hostScheme.put(host,u.startsWith("https")?"https":"http"); hostSlow.remove(host); return true; }
                    allNet=false; err="HTTP "+code;
                    if(code==404||code==410){ imgErr.put(url,err); return false; }
                    if(code!=403&&code!=401&&code!=429&&code<500) break; // only refusals get the second User-Agent
                }catch(java.net.SocketTimeoutException|java.net.UnknownHostException|java.net.ConnectException|javax.net.ssl.SSLException t){
                    err=t.getClass().getSimpleName()+": "+t.getMessage(); break; // network trouble: try the other scheme, not another User-Agent
                }catch(Throwable t){ allNet=false; err=t.getClass().getSimpleName()+": "+t.getMessage(); break; }
            }
        }
        if(err!=null) imgErr.put(url,err);
        if(allNet){ hostSlow.merge(host,1,Integer::sum); hostSlowAt.put(host,System.currentTimeMillis()); }
        return false;
    }
    /** One request → file. Returns the HTTP code (200 when the picture was saved). */
    int fetchTo(String u,String ua,String referer,File target,int connectMs) throws Exception {
        HttpURLConnection c=null;
        try{
            c=Core.openFollowingRedirects(u,ua,x->{
                x.setConnectTimeout(connectMs); x.setReadTimeout(10000);
                x.setRequestProperty("Accept","image/avif,image/webp,image/png,image/jpeg,image/*,*/*;q=0.8");
                x.setRequestProperty("Accept-Encoding","identity");
                if(referer!=null&&!referer.isEmpty()){ x.setRequestProperty("Referer",referer);
                    try{ java.net.URL ru=new java.net.URL(referer); x.setRequestProperty("Origin",ru.getProtocol()+"://"+ru.getHost()+(ru.getPort()>0?":"+ru.getPort():"")); }catch(Exception ignored){} }
            });
            int code=c.getResponseCode();
            if(code>=400) return code;
            String type=c.getContentType();
            if(type!=null&&type.toLowerCase(Locale.US).contains("text/html")) return 415;
            File tmp=new File(target.getPath()+".part");
            try(InputStream in=new java.io.BufferedInputStream(c.getInputStream(),32768); FileOutputStream fo=new FileOutputStream(tmp)){
                byte[] buf=new byte[32768]; int n; long tot=0; while((n=in.read(buf))!=-1){ fo.write(buf,0,n); tot+=n; if(tot>8L<<20) break; } }
            if(tmp.length()==0||!tmp.renameTo(target)){ tmp.delete(); return 204; }
            return 200;
        }finally{ if(c!=null) try{ c.disconnect(); }catch(Throwable ignored){} }
    }
    // ---- pictures saved ahead in the background (like v1): channel logos and the newest movies / series ----
    final java.util.concurrent.ExecutorService prefetchIo=Executors.newFixedThreadPool(3), prefetchLoop=Executors.newSingleThreadExecutor();
    volatile int prefetchGen=0;
    void prefetchPictures(){
        final Core.Playlist p=active; if(p==null) return;
        final int gen=++prefetchGen;
        prefetchLoop.execute(()->{
            try{
                android.net.ConnectivityManager cm=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
                if(cm!=null&&cm.isActiveNetworkMetered()) return; // only on Wi-Fi: no mobile data spent on pictures nobody opened
                List<String> urls=new ArrayList<>(); Set<String> seen=new HashSet<>();
                java.util.function.Consumer<List<Core.Item>> add=l->{ if(l!=null) for(Core.Item it:l){ String u=Core.normalizeLogoUrl(it.logo,Core.logoBase(p)); if(!u.isEmpty()&&seen.add(u)) urls.add(u); } };
                add.accept(homeMovies); add.accept(homeSeries); add.accept(favItems("movie")); add.accept(favItems("series")); add.accept(favItems("live"));
                add.accept(data.get("live"));
                add.accept(newest(data.get("series"),3000,false));
                add.accept(newest(data.get("movie"),3000,false));
                final String ua=p.ua(), ref=Core.logoBase(p);
                for(String u:urls){
                    if(gen!=prefetchGen||active!=p) return;
                    if(cacheFile(u).exists()||hostDown(u)) continue;
                    java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);
                    prefetchIo.execute(()->{ try{ if(!cacheFile(u).exists()&&!inFlight.contains(u)) download(u,ua,ref); }finally{ done.countDown(); } });
                    if(((java.util.concurrent.ThreadPoolExecutor)prefetchIo).getQueue().size()>6) done.await();
                }
            }catch(Throwable ignored){}
        });
    }
    Bitmap decode(byte[] bytes,int w){
        if(bytes==null||bytes.length==0) return null;
        if(bytes.length>6&&bytes[0]==0&&bytes[1]==0&&(bytes[2]==1||bytes[2]==2)&&bytes[3]==0){ // ICO: largest entry
            try{ int count=(bytes[4]&0xff)|((bytes[5]&0xff)<<8); int bo=-1,bs=0,bw=-1;
                for(int i=0;i<count;i++){ int e=6+i*16; if(e+16>bytes.length) break; int ww=bytes[e]==0?256:(bytes[e]&0xff);
                    int size=(bytes[e+8]&0xff)|((bytes[e+9]&0xff)<<8)|((bytes[e+10]&0xff)<<16)|((bytes[e+11]&0xff)<<24);
                    int off=(bytes[e+12]&0xff)|((bytes[e+13]&0xff)<<8)|((bytes[e+14]&0xff)<<16)|((bytes[e+15]&0xff)<<24);
                    if(off>=0&&size>0&&off+size<=bytes.length&&ww>bw){ bw=ww; bo=off; bs=size; } }
                if(bo>=0) return BitmapFactory.decodeByteArray(bytes,bo,bs); }catch(Throwable ignored){}
            return null;
        }
        try{
            BitmapFactory.Options o=new BitmapFactory.Options(); o.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
            if(o.outWidth<=0||o.outHeight<=0) return null;
            int want=Math.max(96,LOW?dp(w)/3:dp(w)/2); o.inSampleSize=1;
            while(o.outWidth/(o.inSampleSize*2)>=want) o.inSampleSize*=2;
            o.inJustDecodeBounds=false;
            boolean jpeg=bytes.length>2&&(bytes[0]&0xff)==0xFF&&(bytes[1]&0xff)==0xD8;
            o.inPreferredConfig=jpeg||LOW?Bitmap.Config.RGB_565:Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
        }catch(Throwable e){ return null; }
    }
    // ---- frames from the video (movies / episodes with no picture) ----
    final java.util.concurrent.ThreadPoolExecutor frameIo=new java.util.concurrent.ThreadPoolExecutor(4,4,30,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.LinkedBlockingDeque<Runnable>(){
        @Override public boolean offer(Runnable r){ return offerFirst(r); } }); // newest first: what is on screen now
    final Set<String> frameFailed=Collections.newSetFromMap(new ConcurrentHashMap<>());
    final java.util.concurrent.ExecutorService grabPool=Executors.newCachedThreadPool();
    File frameDir(){ File d=new File(getCacheDir(),"frames"); d.mkdirs(); return d; }
    File frameFile(Core.Item it){ return new File(frameDir(),Integer.toHexString(it.key().hashCode())+".jpg"); }
    void frame(Core.Item it,ImageView iv,int ph){
        String tag="frame:"+it.key(); iv.setTag(tag);
        Bitmap b=mem.get(tag); if(b!=null){ show(iv,b); return; }
        placeholder(iv,ph);
        if(frameFailed.contains(tag)||!inFlight.add(tag)) { if(inFlight.contains(tag)) synchronized(waiters){ List<java.lang.ref.WeakReference<ImageView>> ws=waiters.get(tag); if(ws==null){ ws=new ArrayList<>(); waiters.put(tag,ws);} ws.add(new java.lang.ref.WeakReference<>(iv)); } return; }
        synchronized(waiters){ List<java.lang.ref.WeakReference<ImageView>> ws=waiters.get(tag); if(ws==null){ ws=new ArrayList<>(); waiters.put(tag,ws);} ws.add(new java.lang.ref.WeakReference<>(iv)); }
        final String ua=active==null?"ReX IPTV/0.2":active.ua();
        frameIo.execute(()->{
            Bitmap bmp=null; File f=frameFile(it);
            boolean wanted=true;
            synchronized(waiters){ List<java.lang.ref.WeakReference<ImageView>> ws=waiters.get(tag); wanted=false;
                if(ws!=null) for(java.lang.ref.WeakReference<ImageView> r:ws){ ImageView v=r.get(); if(v!=null&&tag.equals(v.getTag())&&v.isAttachedToWindow()) wanted=true; } }
            if(f.exists()) bmp=BitmapFactory.decodeFile(f.getPath());
            else if(wanted){
                final android.media.MediaMetadataRetriever mr=new android.media.MediaMetadataRetriever();
                java.util.concurrent.Future<Bitmap> fut=grabPool.submit(()->{
                    try{
                    Map<String,String> h=new HashMap<>(); h.put("User-Agent",ua); // runs on its own thread with a time limit
                    mr.setDataSource(it.url,h);
                    long dur=0; try{ dur=Long.parseLong(mr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)); }catch(Exception ignored){}
                    long at=dur>0?Math.min(dur/5,10*60*1000L):5*60*1000L;
                    Bitmap raw=mr.getFrameAtTime(at*1000,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if(raw==null) return null;
                    int tw=360, th=Math.max(1,raw.getHeight()*tw/Math.max(1,raw.getWidth()));
                    Bitmap sc=Bitmap.createScaledBitmap(raw,tw,th,true); if(sc!=raw) raw.recycle();
                    try(FileOutputStream fo=new FileOutputStream(f)){ sc.compress(Bitmap.CompressFormat.JPEG,82,fo); }
                    return sc;
                    }finally{ try{ mr.release(); }catch(Throwable ignored){} } }); // released by the same thread, even when it was slow
                try{ bmp=fut.get(20,java.util.concurrent.TimeUnit.SECONDS); }
                catch(Throwable t){ fut.cancel(false); } // a stuck stream no longer holds up the next pictures
            }
            inFlight.remove(tag);
            List<java.lang.ref.WeakReference<ImageView>> ws; synchronized(waiters){ ws=waiters.remove(tag); }
            if(bmp==null){ if(wanted) frameFailed.add(tag); return; }
            mem.put(tag,bmp); final Bitmap fb=bmp;
            ui.post(()->{ if(ws!=null) for(java.lang.ref.WeakReference<ImageView> r:ws){ ImageView v=r.get(); if(v!=null&&tag.equals(v.getTag())) show(v,fb); } });
        });
    }

    // ================= SMALL UI HELPERS =================
    int dp(int v){ return Math.round(v*getResources().getDisplayMetrics().density); }
    TextView text(String s,float sp,int color,boolean bold){
        TextView t=new TextView(this); t.setText(s); t.setTextSize(sp*uiTextScale); t.setTextColor(color);
        t.setTypeface(bold?(BOLD!=null?BOLD:Typeface.DEFAULT_BOLD):(REG!=null?REG:Typeface.DEFAULT)); t.setIncludeFontPadding(false); return t;
    }
    LinearLayout vbox(){ LinearLayout l=new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout hbox(){ LinearLayout l=new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); return l; }
    GradientDrawable round(int color,int radius,int stroke,int strokeDp){
        GradientDrawable g=new GradientDrawable(); g.setColor(color); g.setCornerRadius(radius);
        if(stroke!=0) g.setStroke(dp(strokeDp),stroke); return g;
    }
    android.graphics.drawable.Drawable ripple(){
        return new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF),null,new android.graphics.drawable.ColorDrawable(Color.WHITE));
    }
    android.graphics.drawable.Drawable tint(int res,int color){
        android.graphics.drawable.Drawable d=getDrawable(res).mutate(); d.setTint(color); d.setBounds(0,0,dp(20),dp(20)); return d;
    }
    /** Play icon right before the words, both centred (a left drawable sat at the far edge). */
    void playIcon(TextView t){
        android.graphics.drawable.Drawable d=tint(R.drawable.ic_play,0xFF111111); d.setBounds(0,0,dp(18),dp(18));
        android.text.SpannableStringBuilder b=new android.text.SpannableStringBuilder("  "+t.getText().toString().trim());
        b.setSpan(new android.text.style.ImageSpan(d,android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM),0,1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        t.setText(b); t.setCompoundDrawables(null,null,null,null);
    }
    /** "A Very Secret Service – The Tsét – S01.E01" → "The Tsét" */
    static String episodeTitle(Core.Item e,Core.Item series){
        String n=e.name==null?"":e.name; int dash=n.indexOf(" — "); if(dash>0) n=n.substring(dash+3);
        String sn=series==null?"":cleanName(series.name);
        if(!sn.isEmpty()&&n.toLowerCase(Locale.US).startsWith(sn.toLowerCase(Locale.US))) n=n.substring(sn.length());
        n=n.replaceAll("(?i)\\bS\\d{1,2}\\s*[.\\-_ ]?\\s*E\\d{1,3}\\b","").replaceAll("^[\\s\\-–—:|.]+|[\\s\\-–—:|.]+$","").trim();
        return n.isEmpty()?"Episode "+e.episodeNum:n;
    }
    TextView goldButton(String s){
        TextView t=text(s,15,0xFF111111,true); t.setGravity(Gravity.CENTER); t.setBackground(round(GOLD,dp(14),0,0)); return t;
    }
    TextView chip(String s,boolean on){
        TextView t=text(s,13,on?GOLD:TXT,on); t.setGravity(Gravity.CENTER); t.setPadding(dp(14),0,dp(14),0);
        t.setBackground(round(on?0x24F5B800:SURF,dp(18),on?GOLD:LINE,1)); return t;
    }
    ImageView iconBtn(int res,String desc,View.OnClickListener l){
        ImageView b=new ImageView(this); b.setImageResource(res); b.setColorFilter(TXT); b.setContentDescription(desc);
        b.setPadding(dp(11),dp(11),dp(11),dp(11)); b.setBackground(ripple()); if(l!=null) b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(46),dp(46))); return b;
    }
    ImageView squareBtn(int res,String desc){
        ImageView b=iconBtn(res,desc,null); b.setBackground(round(SURF,dp(14),LINE,1)); b.setPadding(dp(13),dp(13),dp(13),dp(13)); return b;
    }
    View topBar(String title,boolean back,View right){
        LinearLayout t=hbox(); t.setGravity(Gravity.CENTER_VERTICAL); t.setPadding(back?dp(4):dp(16),0,dp(8),0);
        t.setLayoutParams(new LinearLayout.LayoutParams(-1,dp(58)));
        if(back) t.addView(iconBtn(R.drawable.ic_back,"Back",v->onBackPressed()));
        TextView h=text(title,20,TXT,true); h.setSingleLine(); h.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(h,new LinearLayout.LayoutParams(0,-2,1));
        if(right!=null) t.addView(right);
        return t;
    }
    EditText searchBox(String hint){
        EditText e=new EditText(this); e.setHint(hint); e.setTextColor(TXT); e.setHintTextColor(MUT); e.setTextSize(14); e.setSingleLine();
        e.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        e.setCompoundDrawablesWithIntrinsicBounds(tint(R.drawable.ic_search,MUT),null,null,null); e.setCompoundDrawablePadding(dp(10));
        e.setPadding(dp(14),0,dp(14),0); e.setBackground(round(SURF,dp(23),LINE,1)); return e;
    }
    /** Progress line that glides from its last value to the new one (no jumping between updates). */
    final Map<String,Float> lastLine=new HashMap<>();
    String dlSig=""; final Map<String,View[]> dlUi=new HashMap<>();
    void moveLine(View line,String key,double f){
        float to=(float)Math.max(0,Math.min(1,f)); Float from=lastLine.get(key); if(from!=null&&from==to) return; lastLine.put(key,to);
        View fill=((ViewGroup)line).getChildAt(0); fill.animate().cancel();
        fill.animate().scaleX(to).setDuration(from!=null&&Math.abs(to-from)>0.3f?300:1000).setInterpolator(new android.view.animation.LinearInterpolator()).start();
    }
    View smoothLine(String key,double f){
        float to=(float)Math.max(0,Math.min(1,f)); Float from=lastLine.get(key); lastLine.put(key,to);
        FrameLayout b=new FrameLayout(this); b.setBackground(round(LINE,dp(2),0,0));
        View fill=new View(this); fill.setBackground(round(GOLD,dp(2),0,0)); fill.setPivotX(0);
        b.addView(fill,new FrameLayout.LayoutParams(-1,-1));
        fill.setScaleX(from==null?to:from);
        if(from!=null&&from!=to) fill.animate().scaleX(to).setDuration(Math.abs(to-from)>0.3f?300:1000).setInterpolator(new android.view.animation.LinearInterpolator()).start();
        return b;
    }
    View progressLine(double f){
        FrameLayout b=new FrameLayout(this); b.setBackground(round(LINE,dp(2),0,0));
        View fill=new View(this); fill.setBackground(round(GOLD,dp(2),0,0));
        b.addView(fill,new FrameLayout.LayoutParams(0,-1));
        b.addOnLayoutChangeListener((v,l,t,r,bo,ol,ot,or,ob)->{ int w=(int)((r-l)*Math.max(0,Math.min(1,f))); if(fill.getLayoutParams().width!=w){ fill.getLayoutParams().width=w; fill.post(fill::requestLayout);} });
        return b;
    }
    TextView section(String s){ TextView t=text(s,12,GOLD,true); t.setLetterSpacing(0.08f); t.setPadding(dp(4),dp(18),0,dp(8)); return t; }
    LinearLayout group(){ LinearLayout g=vbox(); g.setBackground(round(SURF,dp(16),0,0)); g.setClipToOutline(true);
        GradientDrawable line=new GradientDrawable(); line.setColor((MUT&0x00FFFFFF)|0x26000000); line.setSize(1,Math.max(1,dp(1)/2));
        g.setDividerDrawable(new android.graphics.drawable.InsetDrawable(line,dp(14),0,dp(14),0)); g.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        return g; }
    View setRow(int icon,String title,String value,View.OnClickListener l){
        LinearLayout r=hbox(); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(14),0,dp(10),0); r.setMinimumHeight(dp(54));
        if(icon!=0){ ImageView iv=new ImageView(this); iv.setImageResource(icon); iv.setColorFilter(GOLD); iv.setPadding(dp(8),dp(8),dp(8),dp(8));
            iv.setBackground(round((GOLD&0x00FFFFFF)|0x22000000,dp(10),0,0)); r.addView(iv,new LinearLayout.LayoutParams(dp(34),dp(34))); }
        TextView t=text(title,15,TXT,false); t.setPadding(icon!=0?dp(14):0,dp(12),dp(8),dp(12)); r.addView(t,new LinearLayout.LayoutParams(0,-2,1));
        if(value!=null&&!value.isEmpty()){ TextView vt=text(value,13,MUT,false); vt.setSingleLine(); vt.setEllipsize(TextUtils.TruncateAt.END);
            vt.setMaxWidth((int)(getResources().getDisplayMetrics().widthPixels*0.42f)); r.addView(vt); }
        if(l!=null){ ImageView ch=new ImageView(this); ch.setImageResource(R.drawable.ic_chevron); ch.setColorFilter(MUT); r.addView(ch,new LinearLayout.LayoutParams(dp(24),dp(18))); r.setOnClickListener(l); r.setBackground(ripple()); }
        return r;
    }
    View emptyMsg(String msg,String action,Runnable r){
        LinearLayout w=vbox(); w.setGravity(Gravity.CENTER); w.setPadding(dp(32),0,dp(32),dp(60));
        TextView t=text(msg,14,MUT,false); t.setGravity(Gravity.CENTER); w.addView(t);
        if(action!=null){ TextView b=goldButton(action); b.setOnClickListener(v->r.run()); LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-1,dp(48)); l.topMargin=dp(16); w.addView(b,l); }
        return w;
    }
    View loadingView(){ LinearLayout w=vbox(); w.setGravity(Gravity.CENTER); w.addView(new ProgressBar(this),new LinearLayout.LayoutParams(-2,-2)); TextView t=text("Loading…",13,MUT,false); t.setPadding(0,dp(10),0,0); w.addView(t,new LinearLayout.LayoutParams(-2,-2)); return w; }
    AlertDialog.Builder dialog(){ return new AlertDialog.Builder(this,LIGHT?R.style.Theme_ReX_Dialog_Light:R.style.Theme_ReX_Dialog); }
    void toast(String s){ Toast.makeText(this,s,Toast.LENGTH_SHORT).show(); }
    static String kindTitle(String k){ return "live".equals(k)?"Live TV":"movie".equals(k)?"Movies":"Series"; }
    static String fmtN(int n){ return String.format(Locale.US,"%,d",n); }
    static String initials(String s){
        String t=s==null?"":s.replaceAll("[^\\p{L}\\p{N} ]","").trim();
        if(t.isEmpty()) return "#";
        return t.substring(0,Math.min(2,t.length())).toUpperCase(Locale.US);
    }
    /** "RU: Con Air (1997) [4K]" → "Con Air" */
    static String cleanName(String n){
        if(n==null) return "";
        String s=n.trim();
        s=s.replaceAll("^\\s*[A-Za-z]{2,4}\\s*[:|\\-]\\s+","");
        s=s.replaceAll("[\\[(][^\\])]*[\\])]","");
        s=s.replaceAll("(?i)\\b(4k|uhd|fhd|hd|sd|1080p|720p|hevc|multi|vostfr|sub|dub)\\b","");
        s=s.replaceAll("\\b(19|20)\\d{2}\\b\\s*$","");
        s=s.replaceAll("\\s{2,}"," ").replaceAll("[\\s\\-|:]+$","").trim();
        return s.isEmpty()?n.trim():s;
    }
    static String yearOf(String n){
        if(n==null) return "";
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("\\b(19[3-9]\\d|20[0-4]\\d)\\b").matcher(n);
        String y=""; while(m.find()) y=m.group(1); return y;
    }
}
