package com.rex.iptv;

import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.rex.iptv.web.App;
import com.rex.iptv.web.Library;
import com.rex.iptv.web.Prefs;
import com.rex.iptv.web.Related;
import com.rex.iptv.web.Site;
import com.rex.iptv.web.SiteActivity;
import com.rex.iptv.web.Sites;
import com.rex.iptv.web.core.Card;
import com.rex.iptv.web.core.Probe;
import com.rex.iptv.web.core.Scraper;
import com.rex.iptv.web.core.Stream;

import java.util.ArrayList;
import java.util.List;

/** Next to Downloads: your websites, and the favorites and recently watched videos from them (never mixed with the playlist's). */
final class WebTabs {
    static final int SITES=1, FAVS=2, RECENT=3;
    private final MainActivity a; private final int which;
    private RecyclerView grid; private FrameLayout body; private View empty;
    private List<Site> sites=new ArrayList<>(); private List<Card> cards=new ArrayList<>();

    WebTabs(MainActivity a,int which){ this.a=a; this.which=which; App.start(a); }

    View view(){
        LinearLayout col=a.vbox();
        body=new FrameLayout(a); col.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        grid=new RecyclerView(a); grid.setClipToPadding(false); grid.setPadding(a.dp(10),0,a.dp(10),a.dp(12));
        int w=a.getResources().getConfiguration().screenWidthDp;
        grid.setLayoutManager(new GridLayoutManager(a,which==SITES?(w>=900?6:w>=600?4:3):(w>=900?4:w>=600?3:2)));
        Smooth.on(grid); grid.setHasFixedSize(true); grid.setAdapter(new Grid()); body.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        if(which==SITES){
            TextView add=a.goldButton("+  Add website"); add.setOnClickListener(v->edit(-1,null));
            LinearLayout.LayoutParams al=new LinearLayout.LayoutParams(-1,a.dp(48)); al.setMargins(a.dp(16),a.dp(8),a.dp(16),a.dp(12)); col.addView(add,al);
        }
        refresh();
        return col;
    }
    void refresh(){
        if(grid==null) return;
        if(which==SITES) sites=Sites.all(a); else cards=which==FAVS?Library.favourites(a):Library.recent(a);
        if(grid.getAdapter()!=null) grid.getAdapter().notifyDataSetChanged();
        if(empty!=null){ body.removeView(empty); empty=null; }
        if((which==SITES?sites.size():cards.size())==0){
            LinearLayout e=a.vbox(); e.setGravity(Gravity.CENTER); e.setPadding(a.dp(36),0,a.dp(36),a.dp(40));
            ImageView iv=new ImageView(a); iv.setImageResource(which==SITES?R.drawable.ic_l_globe:which==FAVS?R.drawable.ic_heart_border:R.drawable.ic_history);
            iv.setColorFilter(MainActivity.GOLD); iv.setPadding(a.dp(20),a.dp(20),a.dp(20),a.dp(20)); iv.setBackground(a.round((MainActivity.GOLD&0x00FFFFFF)|0x22000000,a.dp(40),0,0));
            e.addView(iv,new LinearLayout.LayoutParams(a.dp(80),a.dp(80)));
            TextView t=a.text(which==SITES?"Add your first website":which==FAVS?"No favorites yet":"Nothing watched yet",18,MainActivity.TXT,true); t.setPadding(0,a.dp(18),0,a.dp(8)); t.setGravity(Gravity.CENTER); e.addView(t);
            TextView s=a.text(which==SITES?"Its videos show here in a grid. Hold a video to keep it in Favorites or download it."
                :which==FAVS?"Hold a website video, or tap the heart in the player, to keep it here.":"Website videos you watch show here.",13,MainActivity.MUT,false);
            s.setGravity(Gravity.CENTER); s.setLineSpacing(a.dp(3),1f); e.addView(s);
            empty=e; body.addView(e,new FrameLayout.LayoutParams(-1,-1));
        }
    }
    /** The buttons at the right of the title. */
    View topButtons(){
        if(which==SITES) return a.iconBtn(R.drawable.ic_settings,"Website settings",v->settings());
        return a.iconBtn(R.drawable.ic_delete,"Clear",v->{ if(cards.isEmpty()) return;
            a.confirm(which==FAVS?"Remove all website favorites?":"Clear the website videos you watched?","Clear",()->{ Library.clear(a,which==FAVS?"favs":"recent"); refresh(); }); });
    }

    // ---- websites ----
    private void open(Site s){ a.startActivity(new Intent(a,SiteActivity.class).putExtra("name",s.getName()).putExtra("url",s.getUrl())); }
    private void siteMenu(int i){
        if(i<0||i>=sites.size()) return; final Site s=sites.get(i);
        new IconSheet(a,false).head(s.getName(),Scraper.INSTANCE.host(s.getUrl()),Probe.INSTANCE.origin(s.getUrl())+"/favicon.ico",s.getUrl())
            .add(R.drawable.ic_grid,"Open videos","",()->open(s))
            .add(R.drawable.ic_l_globe,"Open in browser","",()->a.startActivity(new Intent(a,com.rex.iptv.web.BrowserActivity.class).putExtra("url",s.getUrl()).putExtra("watch",true)))
            .add(R.drawable.ic_edit,"Edit","",()->edit(i,null))
            .add(R.drawable.ic_sort,"Move to top","",()->{ sites.remove(i); sites.add(0,s); Sites.save(a,sites); refresh(); })
            .add(R.drawable.ic_l_link,"Copy link","",()->IconSheet.copy(a,s.getUrl()))
            .danger(R.drawable.ic_delete,"Remove","",()->a.confirm("Remove "+s.getName()+"? Its favorites and downloads stay.","Remove",()->{ sites.remove(s); Sites.save(a,sites); refresh(); }))
            .show();
    }
    void edit(int index,String prefill){
        View v=a.getLayoutInflater().inflate(R.layout.dialog_add,null);
        com.rex.iptv.web.Ui.INSTANCE.font(v); v.setBackgroundResource(R.drawable.dialog_bg);
        EditText url=v.findViewById(R.id.url), name=v.findViewById(R.id.name);
        if(index>=0){ ((TextView)v.findViewById(R.id.dtitle)).setText("Edit website"); url.setText(sites.get(index).getUrl()); name.setText(sites.get(index).getName()); }
        if(prefill!=null) url.setText(prefill);
        Dialog d=new Dialog(a); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE); d.setContentView(v);
        if(d.getWindow()!=null){ d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            d.getWindow().setLayout((int)(a.getResources().getDisplayMetrics().widthPixels*0.92),ViewGroup.LayoutParams.WRAP_CONTENT);
            d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE); }
        v.findViewById(R.id.paste).setOnClickListener(x->{
            android.content.ClipboardManager cm=(android.content.ClipboardManager)a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            android.content.ClipData cd=cm==null?null:cm.getPrimaryClip(); if(cd==null||cd.getItemCount()==0) return;
            String t=String.valueOf(cd.getItemAt(0).coerceToText(a)).trim();
            java.util.regex.Matcher m=java.util.regex.Pattern.compile("https?://\\S+").matcher(t); if(m.find()) t=m.group();
            if(!t.isEmpty()){ url.setText(t); url.setSelection(url.getText().length()); } });
        Runnable save=()->{
            String u=Sites.normalize(url.getText().toString()), host=Scraper.INSTANCE.host(u);
            if(u.isEmpty()||!host.contains(".")){ url.setError("Type a website address"); return; }
            // a video's stream link, not a website: play it (with its page, for a fresh link when this one is old)
            if(index<0&&u.toLowerCase(java.util.Locale.ROOT).matches("(?s).*\\.(m3u8|mpd|mp4|webm)([?#].*)?")){
                String page=com.rex.iptv.web.core.NumberTool.INSTANCE.pageForStream(u,com.rex.iptv.web.SiteMemory.numPrefix(a,u));
                d.dismiss(); String t=name.getText().toString().trim();
                a.startActivity(new Intent(a,com.rex.iptv.web.FindActivity.class).putExtra("page",page.isEmpty()?u:page).putExtra("stream",u).putExtra("pasted",true)
                    .putExtra("title",t.isEmpty()?host:t).putExtra("thumb","").putExtra("referer",page.isEmpty()?Probe.INSTANCE.origin(u)+"/":page));
                return; }
            String n=name.getText().toString().trim();
            if(n.isEmpty()){ n=host.substring(0,host.lastIndexOf('.')); if(!n.isEmpty()) n=Character.toUpperCase(n.charAt(0))+n.substring(1); }
            Site s=new Site(n,u); if(index<0) sites.add(s); else sites.set(index,s);
            Sites.save(a,sites); d.dismiss(); refresh(); if(index<0) open(s); };
        v.findViewById(R.id.save).setOnClickListener(x->save.run());
        v.findViewById(R.id.cancel).setOnClickListener(x->d.dismiss());
        name.setOnEditorActionListener((x,id,ev)->{ if(id==EditorInfo.IME_ACTION_DONE){ save.run(); return true; } return false; });
        d.show(); url.requestFocus();
    }
    private void settings(){
        new IconSheet(a,false).head("Websites","Settings for this section","","")
            .add(R.drawable.ic_shield,"Ad block",(AdFilter.enabled?"On":"Off")+" · AdGuard, EasyList and more lists",()->AdFilter.showSettings(a,null))
            .add(R.drawable.ic_movie,"Hide clips under 1 minute",Prefs.hideShort(a)?"On":"Off",()->{ Prefs.setHideShort(a,!Prefs.hideShort(a)); a.toast(Prefs.hideShort(a)?"Short clips are hidden":"Short clips are shown"); })
            .add(R.drawable.ic_list,"Ask which source",Prefs.askSource(a)?"On":"Off",()->{ Prefs.setAskSource(a,!Prefs.askSource(a)); a.toast(Prefs.askSource(a)?"Asks when a video has several sources":"Plays the best source by itself"); })
            .add(R.drawable.ic_refresh,"Update the video finder","Support for new sites",()->{ a.toast("Updating…"); final android.content.Context app=a.getApplicationContext();
                new Thread(()->{ boolean ok=com.rex.iptv.web.YtDlp.updateNow(app); a.ui.post(()->android.widget.Toast.makeText(app,ok?"The video finder is up to date":"Couldn't update now. Check your connection.",android.widget.Toast.LENGTH_SHORT).show()); }).start(); })
            .add(R.drawable.ic_history,"Clear saved lists and pictures","Sites load fresh the next time. Logins stay.",()->{
                java.io.File[] f=a.getCacheDir().listFiles((d,n)->n.startsWith("site_")); if(f!=null) for(java.io.File x:f) x.delete();
                com.rex.iptv.web.SiteMemory.clear(a); com.rex.iptv.web.SiteIcon.INSTANCE.clear(a);
                try{ coil.ImageLoader il=coil.Coil.imageLoader(a); if(il.getMemoryCache()!=null) il.getMemoryCache().clear(); if(il.getDiskCache()!=null) il.getDiskCache().clear(); }catch(Throwable ignored){}
                a.toast("Cleared"); })
            .danger(R.drawable.ic_exit,"Sign out of all websites","Removes the cookies and logins of the browser",()->a.confirm("Sign out of all websites?","Sign out",()->{
                try{ android.webkit.CookieManager.getInstance().removeAllCookies(null); android.webkit.CookieManager.getInstance().flush(); android.webkit.WebStorage.getInstance().deleteAllData(); }catch(Throwable ignored){}
                a.toast("Signed out of all websites"); }))
            .show();
    }

    // ---- favorites and recent ----
    private void play(Card c,boolean download){
        Related.siteCards=new ArrayList<>(cards);
        a.startActivity(new Intent(a,com.rex.iptv.web.FindActivity.class).putExtra("page",c.getPage()).putExtra("title",c.getTitle()).putExtra("thumb",c.getThumb())
            .putExtra("stream",c.getStream()).putExtra("referer",Probe.INSTANCE.origin(c.getPage())+"/").putExtra("download",download));
    }
    private void cardMenu(Card c){
        boolean fav=Library.isFav(a,c.getPage());
        IconSheet s=new IconSheet(a,false).head(name(c),Scraper.INSTANCE.host(c.getPage()),c.getThumb(),Probe.INSTANCE.origin(c.getPage())+"/")
            .add(R.drawable.ic_play,"Play","",()->play(c,false))
            .add(R.drawable.ic_download,"Download","Choose the quality",()->play(c,true));
        if(which==RECENT) s.add(fav?R.drawable.ic_heart:R.drawable.ic_heart_border,fav?"Remove from Favorites":"Add to Favorites","",()->{
            Library.setFav(a,c.getPage(),c.getTitle(),c.getThumb(),!fav,c.getDurationSec(),c.getStream()); a.toast(fav?"Favorite removed":"Favorite added"); });
        s.add(R.drawable.ic_l_globe,"Open page in browser","",()->a.startActivity(new Intent(a,com.rex.iptv.web.BrowserActivity.class).putExtra("url",c.getPage()).putExtra("watch",true)))
            .add(R.drawable.ic_l_link,"Copy link","",()->IconSheet.copy(a,c.getPage()))
            .danger(R.drawable.ic_delete,which==FAVS?"Remove from Favorites":"Remove from this list","",()->{ Library.remove(a,which==FAVS?"favs":"recent",c.getPage()); refresh(); })
            .show();
    }
    private static String name(Card c){ return c.getTitle().isEmpty()?Scraper.INSTANCE.host(c.getPage()):c.getTitle(); }

    private static final class H extends RecyclerView.ViewHolder {
        ImageView img; TextView title, sub;
        H(View v){ super(v); }
    }
    private final class Grid extends RecyclerView.Adapter<H> {
        @Override public int getItemCount(){ return which==SITES?sites.size():cards.size(); }
        @NonNull @Override public H onCreateViewHolder(@NonNull ViewGroup p,int t){
            LinearLayout box=a.vbox(); H h=new H(box);
            RecyclerView.LayoutParams lp=new RecyclerView.LayoutParams(-1,-2); lp.setMargins(a.dp(5),a.dp(5),a.dp(5),a.dp(5)); box.setLayoutParams(lp);
            if(which==SITES){
                box.setGravity(Gravity.CENTER_HORIZONTAL); box.setPadding(a.dp(8),a.dp(14),a.dp(8),a.dp(14)); box.setBackground(a.round(MainActivity.SURF,a.dp(16),0,0));
                h.img=new ImageView(a); h.img.setPadding(a.dp(8),a.dp(8),a.dp(8),a.dp(8)); h.img.setBackground(a.round(MainActivity.SURF2,a.dp(14),0,0)); box.addView(h.img,new LinearLayout.LayoutParams(a.dp(50),a.dp(50)));
                h.title=a.text("",13,MainActivity.TXT,true); h.title.setGravity(Gravity.CENTER); h.title.setSingleLine(); h.title.setEllipsize(TextUtils.TruncateAt.END); h.title.setPadding(0,a.dp(10),0,0); box.addView(h.title,new LinearLayout.LayoutParams(-1,-2));
                h.sub=a.text("",10,MainActivity.MUT,false); h.sub.setGravity(Gravity.CENTER); h.sub.setSingleLine(); h.sub.setEllipsize(TextUtils.TruncateAt.END); h.sub.setPadding(0,a.dp(4),0,0); box.addView(h.sub,new LinearLayout.LayoutParams(-1,-2));
            } else {
                int cols=((GridLayoutManager)grid.getLayoutManager()).getSpanCount();
                int cw=(a.getResources().getDisplayMetrics().widthPixels-a.dp(20))/cols-a.dp(10);
                FrameLayout th=new FrameLayout(a); th.setBackground(a.round(MainActivity.SURF2,a.dp(12),0,0)); th.setClipToOutline(true);
                h.img=new ImageView(a); h.img.setScaleType(ImageView.ScaleType.CENTER_CROP); th.addView(h.img,new FrameLayout.LayoutParams(-1,-1));
                h.sub=a.text("",11,Color.WHITE,true); h.sub.setPadding(a.dp(6),a.dp(3),a.dp(6),a.dp(3)); h.sub.setBackground(a.round(0xD9000000,a.dp(6),0,0));
                FrameLayout.LayoutParams dl=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END); dl.setMargins(0,0,a.dp(6),a.dp(6)); th.addView(h.sub,dl);
                box.addView(th,new LinearLayout.LayoutParams(-1,cw*9/16));
                h.title=a.text("",13,MainActivity.TXT,false); h.title.setMaxLines(2); h.title.setEllipsize(TextUtils.TruncateAt.END); h.title.setLineSpacing(a.dp(2),1f); h.title.setPadding(a.dp(2),a.dp(7),a.dp(2),a.dp(4)); box.addView(h.title);
            }
            return h;
        }
        @Override public void onBindViewHolder(@NonNull H h,int i){
            h.img.setImageDrawable(null);
            if(which==SITES){ Site s=sites.get(i);
                h.title.setText(s.getName()); h.sub.setText(Scraper.INSTANCE.host(s.getUrl()));
                com.rex.iptv.web.SiteIcon.load(h.img,s.getUrl(),s.getName());
                h.itemView.setOnClickListener(v->open(s)); h.itemView.setOnLongClickListener(v->{ siteMenu(h.getBindingAdapterPosition()); return true; });
            } else { Card c=cards.get(i);
                h.title.setText(name(c)); h.sub.setVisibility(c.getDurationSec()>0?View.VISIBLE:View.GONE); h.sub.setText(Stream.Companion.clock(c.getDurationSec()));
                if(!c.getThumb().isEmpty()) IconSheet.picture(a,c.getThumb(),Probe.INSTANCE.origin(c.getPage())+"/",h.img,0);
                h.itemView.setOnClickListener(v->play(c,false)); h.itemView.setOnLongClickListener(v->{ cardMenu(c); return true; });
            }
        }
    }
}
