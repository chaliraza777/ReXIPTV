/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import com.rex.iptv.R
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import com.rex.iptv.IconSheet
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import coil.load
import com.rex.iptv.web.core.Card
import com.rex.iptv.web.core.Page
import com.rex.iptv.web.core.NumberTool
import com.rex.iptv.web.core.Scraper
import com.rex.iptv.web.core.Stream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** The Websites tab: the same screen with the app's bottom bar and a capsule to pick the website. */
class SiteTabActivity : SiteActivity() { override val tab get() = true }

open class SiteActivity : AppCompatActivity() {
    protected open val tab: Boolean get() = false
    private lateinit var grid: RecyclerView
    private lateinit var refresh: SwipeRefreshLayout
    private lateinit var statusBox: View
    private lateinit var status: TextView
    private lateinit var action: TextView
    private lateinit var spin: View
    private lateinit var finding: View
    private lateinit var findingText: TextView
    private lateinit var webHost: FrameLayout
    private lateinit var titleView: TextView
    private lateinit var query: EditText

    private var siteUrl = ""
    private var listUrl = ""
    private var nextUrl = ""
    private var pageNo = 1
    private var loading = false
    private var ended = false
    private var job: Job? = null
    private val all = ArrayList<Card>()
    private val shown = ArrayList<Card>()
    /** Every video once: its key and its place in [all]. */
    private val seen = HashMap<String, Int>()
    private val keys = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** On numbered sites the number is the video, whatever else its address carries. */
    private fun keyOf(u: String) = keys.getOrPut(u) { NumberTool.videoKey(u).ifEmpty { Related.key(u) } }
    private val favs = HashSet<String>()
    private var cats: List<Scraper.Category> = emptyList()
    private var finder: Job? = null
    private var finderDone = false
    private var stopScroll: (() -> Unit)? = null
    private val visited = HashSet<String>()
    private var collections: List<Card> = emptyList()
    private var catsJob: Job? = null
    private var paused = false
    private var visible = true
    private var provider: com.rex.iptv.web.core.Provider? = null
    private var cursor = ""
    private var searchQuery: String? = null
    /** Numbered sites: how the numbers in the site's list answers become pages. */
    @Volatile private var numSpec: NumberTool.Spec? = null

    private val browse = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringExtra("url")?.let { start(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.start(this)
        setContentView(R.layout.activity_site)
        Ui.setup(this, findViewById(R.id.root))
        val first = if (tab) tabSite() else null
        siteUrl = if (tab) first?.url.orEmpty() else intent.getStringExtra("url").orEmpty()
        val siteName = if (tab) first?.name else intent.getStringExtra("name")
        if (siteUrl.isNotEmpty()) SiteIcon.load(findViewById(R.id.favicon), siteUrl, siteName.orEmpty())
        grid = findViewById(R.id.grid)
        refresh = findViewById(R.id.refresh)
        statusBox = findViewById(R.id.statusBox)
        status = findViewById(R.id.status)
        action = findViewById(R.id.action)
        spin = findViewById(R.id.spin)
        finding = findViewById(R.id.finding)
        findingText = findViewById(R.id.findingText)
        webHost = findViewById(R.id.webHost)
        titleView = findViewById(R.id.title)
        query = findViewById(R.id.query)
        titleView.text = siteName ?: Scraper.host(siteUrl)
        provider = com.rex.iptv.web.core.Provider.of(siteUrl)

        val w = resources.configuration.screenWidthDp
        val cols = when { w >= 900 -> 4; w >= 600 -> 3; else -> 2 }
        val lm = GridLayoutManager(this, cols)
        grid.layoutManager = lm
        grid.adapter = Adapter()
        grid.setHasFixedSize(true)
        (grid.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false
        com.rex.iptv.Smooth.on(grid)
        val swipe = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                val dx = e2.x - (e1?.x ?: e2.x); val dy = e2.y - (e1?.y ?: e2.y)
                if (Math.abs(dx) > Ui.dp(this@SiteActivity, 90) && Math.abs(dx) > Math.abs(dy) * 1.6f && Math.abs(vx) > 900) {
                    swipeCategory(if (dx < 0) 1 else -1); return true
                }
                return false
            }
        })
        grid.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean { swipe.onTouchEvent(e); return false }
        })
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (!loading && !finderDone && finder?.isActive != true && lm.findLastVisibleItemPosition() >= shown.size - cols * 3) runFinder()
            }
        })
        refresh.setColorSchemeColors(getColor(R.color.web_gold))
        refresh.setProgressBackgroundColorSchemeColor(getColor(R.color.web_card))
        refresh.setOnRefreshListener { if (siteUrl.isEmpty()) refresh.isRefreshing = false else start(if (chosen.startsWith(SiteCats.WORD)) chosen else listUrl.ifEmpty { siteUrl }) }

        findViewById<View>(R.id.back).setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        findViewById<View>(R.id.search).setOnClickListener { toggleSearch() }
        findViewById<View>(R.id.browser).setOnClickListener { openBrowser(listUrl.ifEmpty { siteUrl }) }
        findViewById<View>(R.id.more).setOnClickListener { menu() }
        query.setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { search(query.text.toString()); true } else false
        }
        if (tab) tabMode()
        if (siteUrl.isEmpty()) { noSite(); return }
        mine = SiteCats.all(this, siteUrl)
        showCached()
        start(siteUrl)
    }

    // ---- the Websites tab ----
    private val webPrefs get() = getSharedPreferences("rex_web", MODE_PRIVATE)
    /** The website picked last, or the first one. */
    private fun tabSite(): Site? { val l = Sites.all(this); val u = webPrefs.getString("tab_site", ""); return l.firstOrNull { it.url == u } ?: l.firstOrNull() }

    private fun tabMode() {
        window.navigationBarColor = 0xFF1A1C21.toInt()
        findViewById<View>(R.id.back).visibility = View.GONE
        val cap = findViewById<View>(R.id.capsule)
        cap.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Ui.dp(this@SiteActivity, 20).toFloat(); setColor(0x33000000); setStroke(Ui.dp(this@SiteActivity, 1), 0x66F5B800) }
        cap.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 4), 0)
        (cap.layoutParams as android.widget.LinearLayout.LayoutParams).marginStart = Ui.dp(this, 10)
        titleView.textSize = 15f
        findViewById<View>(R.id.pick).visibility = View.VISIBLE
        cap.contentDescription = "Choose website"
        cap.setOnClickListener { pickSite() }
        val bar = findViewById<android.widget.LinearLayout>(R.id.tabs)
        bar.visibility = View.VISIBLE
        val scale = try { com.rex.iptv.Core.textScale(com.rex.iptv.Core.Store(this).pref("text_size", "Default")) } catch (_: Throwable) { 1f }
        com.rex.iptv.MainActivity.NAV.forEachIndexed { i, n ->
            val on = n[0] == "web"; val color = getColor(if (on) R.color.web_gold else R.color.web_dim)
            val b = android.widget.LinearLayout(this); b.orientation = android.widget.LinearLayout.VERTICAL; b.gravity = android.view.Gravity.CENTER
            val iv = ImageView(this); iv.setImageResource(com.rex.iptv.MainActivity.NAV_ICONS[i]); iv.setColorFilter(color)
            b.addView(iv, android.widget.LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)))
            val t = TextView(this); t.text = n[1]; t.textSize = 10f * scale; t.setTextColor(color); t.isSingleLine = true; t.setPadding(0, Ui.dp(this, 5), 0, 0)
            t.typeface = if (on) Ui.boldFace(this) else Ui.regularFace(this)
            b.addView(t, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            b.setOnClickListener { if (on) grid.smoothScrollToPosition(0) else openTab(n[0]) }
            bar.addView(b, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (query.visibility == View.VISIBLE) toggleSearch()
                else if (siteUrl.isNotEmpty() && chosen.isNotEmpty() && chosen.trimEnd('/') != siteUrl.trimEnd('/')) start(siteUrl)
                else openTab("home")
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun openTab(t: String) {
        startActivity(Intent(this, com.rex.iptv.MainActivity::class.java).putExtra("go", t).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        overridePendingTransition(0, 0)
    }

    private fun siteButtons(on: Boolean) {
        val v = if (on) View.VISIBLE else View.GONE
        for (i in intArrayOf(R.id.search, R.id.browser, R.id.more, R.id.favicon)) findViewById<View>(i).visibility = v
        if (!on) findViewById<View>(R.id.chipScroll).visibility = View.GONE
    }

    private fun noSite() {
        titleView.text = "Websites"; siteButtons(false)
        showStatus("Add a website and its videos show here.", false, "Add website") { addSite() }
    }

    /** The capsule: your websites, the open one ticked. */
    private fun pickSite() {
        val l = Sites.all(this)
        if (l.isEmpty()) { addSite(); return }
        val s = IconSheet(this, true).head("Websites", "Pick one, its videos open here", "", "")
        for (x in l) s.add(if (x.url == siteUrl) R.drawable.ic_check else R.drawable.ic_l_globe, x.name, Scraper.host(x.url)) { if (x.url != siteUrl) openSite(x) }
        s.add(R.drawable.ic_add, "Add website", "") { addSite() }.show()
    }

    /** Another website on the same screen: everything of the one before is let go. */
    private fun openSite(s: Site?) {
        job?.cancel(); catsJob?.cancel(); stopFinder()
        webPrefs.edit().putString("tab_site", s?.url.orEmpty()).apply()
        if (query.visibility == View.VISIBLE) toggleSearch()
        query.setText(""); refresh.isRefreshing = false; loading = false; paused = false
        all.clear(); shown.clear(); seen.clear(); visited.clear(); keys.clear()
        cats = emptyList(); collections = emptyList(); numSpec = null; searchQuery = null
        cursor = ""; listUrl = ""; nextUrl = ""; chosen = ""; finderDone = false; ended = false
        grid.adapter?.notifyDataSetChanged(); grid.scrollToPosition(0)
        siteUrl = s?.url.orEmpty()
        if (s == null) { noSite(); return }
        siteButtons(true); titleView.text = s.name
        SiteIcon.load(findViewById(R.id.favicon), siteUrl, s.name)
        provider = com.rex.iptv.web.core.Provider.of(siteUrl)
        mine = SiteCats.all(this, siteUrl)
        showStatus("Loading videos…", true)
        showCached(); start(siteUrl)
    }

    /** Back on the tab: a website that was added, renamed or removed in Downloads → Websites. */
    private fun syncTab() {
        val l = Sites.all(this); val now = l.firstOrNull { it.url == siteUrl }
        if (now == null) { if (siteUrl.isNotEmpty() || l.isNotEmpty()) openSite(l.firstOrNull()) }
        else if (titleView.text.toString() != now.name) titleView.text = now.name
    }

    private fun addSite() {
        val v = layoutInflater.inflate(R.layout.dialog_add, null)
        Ui.font(v); v.setBackgroundResource(R.drawable.dialog_bg)
        val url = v.findViewById<EditText>(R.id.url); val name = v.findViewById<EditText>(R.id.name)
        val d = showForm(v, url)
        val save = {
            val u = Sites.normalize(url.text.toString()); val host = Scraper.host(u)
            if (u.isEmpty() || !host.contains(".")) url.error = "Type a website address"
            else {
                val n = name.text.toString().trim().ifEmpty { host.substringBeforeLast('.').replaceFirstChar { it.uppercase() } }
                val l = Sites.all(this); val old = l.firstOrNull { it.url == u }
                val s = old ?: Site(n, u); if (old == null) { l.add(s); Sites.save(this, l) }
                d.dismiss(); openSite(s)
            }
        }
        v.findViewById<View>(R.id.save).setOnClickListener { save() }
        v.findViewById<View>(R.id.cancel).setOnClickListener { d.dismiss() }
        name.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { save(); true } else false }
        d.show(); url.requestFocus()
    }

    /** The add form as a dialog, with its Paste button. */
    private fun showForm(v: View, url: EditText): android.app.Dialog {
        val d = android.app.Dialog(this); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE); d.setContentView(v)
        d.window?.let { w ->
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0)); w.setLayout((resources.displayMetrics.widthPixels * 0.92).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE) }
        v.findViewById<View>(R.id.paste).setOnClickListener {
            val t = getSystemService(android.content.ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            val u = Regex("https?://\\S+").find(t)?.value ?: t
            if (u.isNotEmpty()) { url.setText(u); url.setSelection(url.text.length) }
        }
        return d
    }

    // ---- last list of this site, shown at once while the fresh one loads ----
    // every list (home and each category) keeps its last videos on the phone, so it opens at once
    private fun cacheFile(u: String = siteUrl) = java.io.File(cacheDir, "site_" + Integer.toHexString(u.trimEnd('/').hashCode()) + ".json")

    private fun showCached(u: String = siteUrl) {
        try {
            val f = cacheFile(u); if (!f.exists()) return
            val o = org.json.JSONObject(f.readText())
            val a = o.optJSONArray("cards") ?: return
            val list = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Card(it.optString("p"), it.optString("t"), it.optString("i"), it.optInt("d"), it.optString("s")) }
            val c = o.optJSONArray("cats")
            if (c != null && u == siteUrl && cats.isEmpty()) cats = (0 until c.length()).mapNotNull { c.optJSONObject(it) }.map { Scraper.Category(it.optString("n"), it.optString("u")) }
            if (list.isNotEmpty()) { add(list); showStatus(null, false) }
            showChips(u)
        } catch (_: Throwable) { }
    }

    private fun saveCache(u: String = listUrl.ifEmpty { siteUrl }) {
        if (searchQuery != null) return
        val now = all.take(300); val catsNow = cats; val open = listUrl
        try { cacheIo.execute { writeCache(u, now, catsNow, open) } } catch (_: Throwable) { }
    }
    private val cacheIo = java.util.concurrent.Executors.newSingleThreadExecutor()
    private fun writeCache(u: String, now: List<Card>, cats: List<Scraper.Category>, listUrl: String) {
        try {
            val a = org.json.JSONArray()
            val keep = if (u.trimEnd('/') == listUrl.trimEnd('/') || listUrl.isEmpty()) now else try {
                val o = org.json.JSONObject(cacheFile(u).readText()); val x = o.optJSONArray("cards") ?: org.json.JSONArray()
                (0 until x.length()).mapNotNull { x.optJSONObject(it) }.map { Card(it.optString("p"), it.optString("t"), it.optString("i"), it.optInt("d"), it.optString("s")) }
            } catch (_: Throwable) { emptyList() }
            keep.forEach { a.put(org.json.JSONObject().put("p", it.page).put("t", it.title).put("i", it.thumb).put("d", it.durationSec).put("s", it.stream)) }
            val c = org.json.JSONArray()
            if (u.trimEnd('/') == siteUrl.trimEnd('/')) cats.forEach { c.put(org.json.JSONObject().put("n", it.name).put("u", it.url)) }
            cacheFile(u).writeText(org.json.JSONObject().put("cards", a).put("cats", c).toString())
        } catch (_: Throwable) { }
    }

    // ---- the site's categories as chips above the grid ----
    private fun showChips(current: String) {
        val box = findViewById<android.widget.LinearLayout>(R.id.chips)
        chosen = current
        box.removeAllViews()
        findViewById<View>(R.id.chipScroll).visibility = View.VISIBLE
        val items = chipItems()
        var selected: View? = null
        for (c in items) {
            val on = c.url.trimEnd('/') == current.trimEnd('/')
            val t = TextView(this)
            t.text = c.name
            t.textSize = 13f
            t.setTextColor(if (on) 0xFF0F1013.toInt() else getColor(R.color.web_text))
            t.setBackgroundResource(if (on) R.drawable.web_chip_on else R.drawable.web_chip_bg)
            t.setPadding(Ui.dp(this, 14), Ui.dp(this, 7), Ui.dp(this, 14), Ui.dp(this, 7))
            if (on) t.setTypeface(t.typeface, android.graphics.Typeface.BOLD)
            val lp = android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = Ui.dp(this, 8)
            t.setOnClickListener { start(c.url) }
            if (c.url.trimEnd('/') != siteUrl.trimEnd('/')) t.setOnLongClickListener { categoryMenu(c); true }
            Ui.font(t)
            box.addView(t, lp)
            if (on) selected = t
        }
        val plus = ImageView(this)
        plus.setImageResource(R.drawable.ic_add); plus.setColorFilter(getColor(R.color.web_gold)); plus.contentDescription = "Add category"
        plus.setBackgroundResource(R.drawable.web_chip_bg); val pp = Ui.dp(this, 7); plus.setPadding(pp, pp, pp, pp)
        plus.setOnClickListener { editCategory(null, if (listUrl.isNotEmpty() && searchQuery == null && chipItems().none { it.url.trimEnd('/') == listUrl.trimEnd('/') }) listUrl else "") }
        // right after your own, so it is found without sliding to the end
        box.addView(plus, 1 + mine.size, android.widget.LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34)).apply { marginEnd = Ui.dp(this@SiteActivity, 8) })
        // keep the chosen chip in view
        val sv = findViewById<android.widget.HorizontalScrollView>(R.id.chipScroll)
        selected?.let { v -> sv.post { sv.smoothScrollTo(maxOf(0, v.left - Ui.dp(this, 40)), 0) } }
    }

    /** Home, then the categories you added, then the site's own. */
    private fun chipItems(): List<Scraper.Category> {
        val home = cats.firstOrNull { it.url.trimEnd('/') == siteUrl.trimEnd('/') } ?: Scraper.Category("Home", siteUrl)
        val have = (mine.map { it.url.trimEnd('/') } + home.url.trimEnd('/')).toSet()
        return listOf(home) + mine + cats.filter { it.url.trimEnd('/') !in have }
    }

    // ---- your own categories: a page of the site, or a word to look for ----
    private var mine: List<Scraper.Category> = emptyList()
    private fun isMine(c: Scraper.Category) = mine.any { it.url == c.url }
    private fun saveMine(l: List<Scraper.Category>) { mine = l; SiteCats.save(this, siteUrl, l); showChips(chosen) }
    /** The address or word of the list that is open. */
    private var chosen = ""

    private fun editCategory(old: Scraper.Category?, address: String = "") {
        val v = layoutInflater.inflate(R.layout.dialog_add, null)
        Ui.font(v); v.setBackgroundResource(R.drawable.dialog_bg)
        val url = v.findViewById<EditText>(R.id.url); val name = v.findViewById<EditText>(R.id.name)
        v.findViewById<TextView>(R.id.dtitle).text = if (old == null) "Add category" else "Edit category"
        v.findViewById<TextView>(R.id.dhint).text = "Paste a list page of this site, or type a word (like cricket). Its videos open here."
        url.hint = "Page address or a word"
        url.setText(old?.url?.removePrefix(SiteCats.WORD) ?: address); name.setText(old?.name.orEmpty())
        val d = showForm(v, url)
        val save = {
            val c = SiteCats.make(url.text.toString(), name.text.toString(), siteUrl)
            if (c == null) url.error = "Type an address or a word"
            else {
                saveMine(if (old != null) mine.map { if (it.url == old.url) c else it }.distinctBy { it.url } else mine.filter { it.url != c.url } + c)
                d.dismiss(); start(c.url)
            }
        }
        v.findViewById<View>(R.id.save).setOnClickListener { save() }
        v.findViewById<View>(R.id.cancel).setOnClickListener { d.dismiss() }
        name.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { save(); true } else false }
        d.show(); url.requestFocus()
    }

    /** Hold a category: yours can be changed, the site's can be kept at the front. */
    private fun categoryMenu(c: Scraper.Category) {
        val word = c.url.startsWith(SiteCats.WORD)
        val s = IconSheet(this, true).head(c.name, if (word) "Search on this site" else c.url, "", "")
        if (isMine(c)) {
            s.add(R.drawable.ic_edit, "Edit", "") { editCategory(c) }
            if (mine.firstOrNull()?.url != c.url) s.add(R.drawable.ic_sort, "Move to the front", "") { saveMine(listOf(c) + mine.filter { it.url != c.url }) }
            s.danger(R.drawable.ic_delete, "Remove", "") { saveMine(mine.filter { it.url != c.url }) }
        } else s.add(R.drawable.ic_sort, "Keep at the front", "Right after Home") { saveMine(mine + c) }
        s.show()
    }

    /** Swipe the grid sideways: the next or previous category opens, like tabs. */
    private fun swipeCategory(dir: Int) {
        val items = chipItems()
        if (items.size < 2 || searchQuery != null && !chosen.startsWith(SiteCats.WORD)) return
        val cur = items.indexOfFirst { it.url.trimEnd('/') == chosen.trimEnd('/') }.coerceAtLeast(0)
        val next = cur + dir
        if (next !in items.indices) return
        val w = grid.width.toFloat().coerceAtLeast(1f)
        grid.animate().translationX(-dir * w * 0.35f).alpha(0f).setDuration(140).withEndAction {
            start(items[next].url)
            grid.translationX = dir * w * 0.35f
            grid.animate().translationX(0f).alpha(1f).setDuration(180).start()
        }.start()
    }

    private fun toggleSearch() {
        val on = query.visibility != View.VISIBLE
        query.visibility = if (on) View.VISIBLE else View.GONE
        findViewById<View>(R.id.titleRow).visibility = if (on) View.GONE else View.VISIBLE
        val imm = getSystemService(InputMethodManager::class.java)
        if (on) { query.requestFocus(); imm.showSoftInput(query, 0) } else imm.hideSoftInputFromWindow(query.windowToken, 0)
    }

    private fun menu() {
        IconSheet(this, true).head(titleView.text.toString(), Scraper.host(siteUrl), com.rex.iptv.web.core.Probe.origin(siteUrl) + "/favicon.ico", siteUrl)
            .add(R.drawable.ic_home, "Home page", "") { start(siteUrl) }
            .add(R.drawable.ic_l_globe, "Open in browser", "") { openBrowser(listUrl.ifEmpty { siteUrl }) }
            .add(R.drawable.ic_add, "Add category", "A page of this site, or a word to look for") { editCategory(null) }
            .add(R.drawable.ic_movie, "Hide clips under 1 min", if (Prefs.hideShort(this)) "On" else "Off") { Prefs.setHideShort(this, !Prefs.hideShort(this)); refilter() }
            .add(R.drawable.ic_list, "Ask which source", if (Prefs.askSource(this)) "On" else "Off") { Prefs.setAskSource(this, !Prefs.askSource(this)) }
            .add(R.drawable.ic_shield, "Ad block", if (com.rex.iptv.AdFilter.enabled) "On" else "Off") { com.rex.iptv.AdFilter.showSettings(this) { } }
            .add(R.drawable.ic_search, "Find videos by number", "For sites with numbered addresses") { stopFinder(); finderDone = false; runFinder(forceNumber = true) }
            .show()
    }

    /** Hold a video: play, download, favorite, its page, its link. */
    private fun cardMenu(c: Card, at: () -> Int) {
        val fav = Library.isFav(this, c.page)
        IconSheet(this, true).head(c.title.ifEmpty { Scraper.host(c.page) }, listOf(if (c.durationSec > 0) Stream.clock(c.durationSec) else "", Scraper.host(c.page)).filter { it.isNotEmpty() }.joinToString(" · "), c.thumb, listUrl.ifEmpty { siteUrl })
            .add(if (fav) R.drawable.ic_heart else R.drawable.ic_heart_border, if (fav) "Remove from Favorites" else "Add to Favorites", "") {
                Library.setFav(this, c.page, c.title, c.thumb, !fav, c.durationSec, c.stream)
                if (fav) favs.remove(c.page) else favs.add(c.page)
                val i = at(); if (i in shown.indices) grid.adapter?.notifyItemChanged(i)
                android.widget.Toast.makeText(this, if (fav) "Favorite removed" else "Favorite added", android.widget.Toast.LENGTH_SHORT).show()
            }
            .add(R.drawable.ic_play, "Play", "") { play(c) }
            .add(R.drawable.ic_download, "Download", "Choose the quality") { play(c, true) }
            .add(R.drawable.ic_l_globe, "Open page in browser", "") { startActivity(Intent(this, BrowserActivity::class.java).putExtra("url", c.page).putExtra("watch", true)) }
            .add(R.drawable.ic_l_link, "Copy link", "") { IconSheet.copy(this, c.page) }
            .show()
    }

    private fun openBrowser(u: String) {
        browse.launch(Intent(this, BrowserActivity::class.java).putExtra("url", u))
    }

    private fun showStatus(text: String?, busy: Boolean, actionText: String? = null, onAction: (() -> Unit)? = null) {
        statusBox.visibility = if (text == null) View.GONE else View.VISIBLE
        status.text = text.orEmpty()
        spin.visibility = if (busy) View.VISIBLE else View.GONE
        action.visibility = if (actionText != null) View.VISIBLE else View.GONE
        action.text = actionText.orEmpty()
        action.setOnClickListener { onAction?.invoke() }
    }

    /** Gets a list page: straight request first, the hidden browser when the site needs JavaScript or a check. */
    private fun mergeCards(a: List<Card>, b: List<Card>): List<Card> {
        val out = LinkedHashMap<String, Card>()
        for (c in a + b) {
            val k = Related.key(c.page); val old = out[k]
            out[k] = if (old == null) c else old.copy(
                title = if (!NumberTool.isBare(old.title) && (NumberTool.isBare(c.title) || old.title.length >= c.title.length)) old.title else c.title,
                thumb = old.thumb.ifEmpty { c.thumb }, durationSec = maxOf(old.durationSec, c.durationSec),
                stream = old.stream.ifEmpty { c.stream })
        }
        return out.values.toList()
    }

    /**
     * One list page. The first page of a list ([thorough]) opens the hidden browser when fewer than 24
     * videos came; the finder's extra pages only when fewer than 4, so it stays light.
     */
    private suspend fun fetch(url: String, forceRender: Boolean = false, thorough: Boolean = false, early: ((List<Card>) -> Unit)? = null): Pair<Page?, List<Card>> {
        val enough = if (thorough) 24 else 4
        val net = App.net(this)
        var page: Page? = null
        // sites that only open in the browser are remembered: next time they go there straight away
        val renderFirst = forceRender || SiteMemory.needsRender(this, url)
        var rendered: Pair<Page, List<Card>>? = null
        if (renderFirst) {
            val r = Web.render(webHost, url)
            if (r != null) {
                val rc = withContext(Dispatchers.Default) { Scraper.parseListing(r.body, r.url) }
                if (rc.size >= enough || forceRender) return r to rc
                rendered = r to rc
            }
        }
        page = withContext(Dispatchers.IO) { try { net.get(url) } catch (_: Throwable) { null } }
        var cards = page?.let { p -> withContext(Dispatchers.Default) { Scraper.parseListing(p.body, p.url) } } ?: emptyList()
        // what the plain page already gave is shown at once; the hidden browser adds the rest
        if (cards.size < enough && cards.isNotEmpty() && page != null && !Web.isChallenge(page)) early?.invoke(cards)
        if (page == null || Web.isChallenge(page) || cards.size < enough) {
            val r = rendered?.first ?: if (renderFirst) null else Web.render(webHost, url)
            if (r != null) {
                val rc = rendered?.second ?: withContext(Dispatchers.Default) { Scraper.parseListing(r.body, r.url) }
                if (rc.isNotEmpty()) { if (rc.size >= 4 && rc.size > cards.size) SiteMemory.setRender(this, url, true); cards = mergeCards(cards, rc); if (rc.size >= cards.size) page = r }
            }
        } else if (renderFirst) SiteMemory.setRender(this, url, false)
        return page to cards
    }

    private fun start(url: String) {
        if (url.startsWith(SiteCats.WORD)) { showChips(url); search(url.removePrefix(SiteCats.WORD)); return }
        job?.cancel()
        stopFinder()
        finderDone = false
        collections = emptyList()
        var keepShown = url == siteUrl && all.isNotEmpty() && listUrl.isEmpty()
        listUrl = url
        pageNo = 1
        ended = false
        nextUrl = ""
        if (!keepShown) {
            all.clear(); shown.clear(); seen.clear()
            grid.adapter?.notifyDataSetChanged()
            // a category opened before shows its last videos at once while the fresh list loads
            if (searchQuery == null) showCached(url)
            keepShown = all.isNotEmpty()
            if (!keepShown) showStatus("Loading videos…", true)
        }
        showChips(url)
        loading = true
        searchQuery = null
        val prov = provider
        if (prov != null) {
            if (cats.isEmpty()) { cats = prov.categories(siteUrl); showChips(url) }
            job = lifecycleScope.launch(App.safe) {
                val net = App.net(this@SiteActivity)
                val p = withContext(Dispatchers.IO) { try { prov.page(net, url, "") } catch (_: Throwable) { null } }
                loading = false
                refresh.isRefreshing = false
                if (p == null) {
                    if (!(keepShown && all.isNotEmpty())) showStatus("The site didn't answer. Check your connection.", false, "Open site") { openBrowser(url) }
                    return@launch
                }
                if (keepShown) { val cached = ArrayList(all); all.clear(); seen.clear(); add(p.cards); add(cached) } else add(p.cards)
                cursor = p.next
                saveCache(url)
                if (shown.isEmpty()) showStatus("No videos here.", false) else showStatus(null, false)
                runFinder()
            }
            return
        }
        job = lifecycleScope.launch(App.safe) {
            val (page, cards) = fetch(url, thorough = true, early = { if (!keepShown) add(it) })
            loading = false
            refresh.isRefreshing = false
            if (page == null && keepShown && all.isNotEmpty()) {
                android.widget.Toast.makeText(this@SiteActivity, "Showing the last list: the site didn't open now", android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (page == null) {
                showStatus("The site didn't open. Check the address or your connection.", false, "Open site") { openBrowser(url) }
                return@launch
            }
            if (url == siteUrl) loadCategories(page)
            showChips(url)
            val cachedCards = if (keepShown) ArrayList(all) else emptyList()
            collections = withContext(Dispatchers.Default) { try { Scraper.analyze(page.body, page.url).second } catch (_: Throwable) { emptyList() } }
            // Four-letter number sites: the same website, only the number after '-' changes.
            // Pull every number off this first page and show those videos at the front at once.
            val numberCards = withContext(Dispatchers.Default) {
                try { if (NumberTool.looksNumbered(page.body, page.url)) NumberTool.cards(page.body, page.url) else emptyList() } catch (_: Throwable) { emptyList() } }
            // the old list goes and the new one comes in one step: the grid is never empty in between
            if (keepShown && cards.isNotEmpty()) { all.clear(); seen.clear() }
            add(mergeCards(cards, numberCards)); if (cachedCards.isNotEmpty()) add(cachedCards)
            saveCache(url)
            nextUrl = withContext(Dispatchers.Default) { Scraper.nextPage(page.body, page.url, 1) }
            if (shown.isEmpty()) showStatus("Looking for videos on this page…", true) else showStatus(null, false)
            runFinder()
        }
    }

    private fun search(q: String) {
        if (q.isBlank()) return
        refresh.isRefreshing = false; searchQuery = null
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(query.windowToken, 0)
        job?.cancel()
        stopFinder(); finderDone = false; collections = emptyList()
        all.clear(); shown.clear(); seen.clear(); grid.adapter?.notifyDataSetChanged()
        showStatus("Searching…", true)
        loading = true
        val prov = provider
        if (prov != null) {
            job = lifecycleScope.launch(App.safe) {
                val net = App.net(this@SiteActivity)
                val p = withContext(Dispatchers.IO) { try { prov.search(net, siteUrl, q, "") } catch (_: Throwable) { null } }
                loading = false
                if (p == null || p.cards.isEmpty()) { showStatus("No results.", false); return@launch }
                searchQuery = q
                add(p.cards); cursor = p.next
                showStatus(null, false)
                runFinder()
            }
            return
        }
        job = lifecycleScope.launch(App.safe) {
            val net = App.net(this@SiteActivity)
            val home = withContext(Dispatchers.IO) { try { net.get(siteUrl).body } catch (_: Throwable) { null } }
            val tries = Scraper.searchUrls(siteUrl, q, home)
            for (u in tries.take(6)) {
                val p = withContext(Dispatchers.IO) { try { net.get(u) } catch (_: Throwable) { null } } ?: continue
                if (p.code >= 400 && !Web.isChallenge(p)) continue
                var cards = withContext(Dispatchers.Default) { Scraper.parseListing(p.body, p.url) }
                var page: Page = p
                if (cards.size < 3) {
                    val (rp, rc) = fetch(u, forceRender = true)
                    if (rp != null && rc.size >= 3) { page = rp; cards = rc }
                }
                if (cards.size >= 3) {
                    listUrl = page.url; pageNo = 1; ended = false
                    add(cards)
                    nextUrl = withContext(Dispatchers.Default) { Scraper.nextPage(page.body, page.url, 1) }
                    loading = false
                    showStatus(if (shown.isEmpty()) "No results." else null, false)
                    runFinder()
                    return@launch
                }
            }
            loading = false
            showStatus("No results here. Try searching on the site itself.", false, "Open site") { openBrowser(siteUrl) }
        }
    }

    // ---------- the finder: keeps looking for more videos and adds them to the grid ----------

    private fun stopFinder() {
        finder?.cancel(); finder = null
        stopScroll?.invoke(); stopScroll = null
        finding.visibility = View.GONE
    }

    private fun showFinding(on: Boolean) {
        finding.visibility = if (on) View.VISIBLE else View.GONE
        findingText.text = "Finding more videos · ${shown.size}"
    }

    /** Adds cards from any thread and returns how many were new. */
    private fun addFromAnyThread(cards: List<Card>): Int {
        if (cards.isEmpty()) return 0
        val n = AtomicInteger(0)
        val done = CountDownLatch(1)
        runOnUiThread { try { n.set(add(cards)); if (finding.visibility == View.VISIBLE) showFinding(true) } finally { done.countDown() } }
        done.await()
        return n.get()
    }

    /**
     * Like a person browsing the site: (0) the "load more" address remembered from last time,
     * (1) the next pages, (2) the page scrolled in a hidden browser with "load more" pressed, while its
     * own load-more requests are caught and then paged directly, (2c) the site's maps (sitemaps, video
     * sitemaps, RSS), (3) albums inside the list, (4) for thin categories the site's search, (5) the related
     * videos on the videos' own pages, several at a time (how the first version filled numbered sites).
     * Runs while this screen is open, and every video it finds goes into the grid once.
     */
    private fun runFinder(forceNumber: Boolean = false) {
        if (finder?.isActive == true) return
        if (!visible) { paused = true; return } // a video is playing over it: goes on when you come back
        val target = listUrl
        val net = App.net(this)
        finder = lifecycleScope.launch(App.safe) {
            showFinding(true)
            val prov = provider
            if (prov != null) {
                // API sites: page after page from the site's own API
                var n = 0
                while (isActive && cursor.isNotEmpty() && n < 80 && all.size < 4000) {
                    val c = cursor
                    val q = searchQuery
                    val p = withContext(Dispatchers.IO) { try { if (q != null) prov.search(net, siteUrl, q, c) else prov.page(net, target, c) } catch (_: Throwable) { null } }
                    if (p == null) break
                    val added = add(p.cards); showFinding(true)
                    cursor = if (p.next == c) "" else p.next
                    if (added == 0 && p.cards.isEmpty()) break
                    n++
                    if (n % 3 == 0) break // a few pages at a time; scrolling down asks for more
                }
                finderDone = cursor.isEmpty()
                showFinding(false)
                return@launch
            }
            // yt-dlp's list of a channel / user / playlist (VK numbered ids, OK, social sites…)
            if (isActive && all.size < 12 && (YtDlp.first(target) || all.isEmpty())) {
                val list = withContext(Dispatchers.IO) { try { YtDlp.list(this@SiteActivity, target, 120) } catch (_: Throwable) { emptyList() } }
                if (list.isNotEmpty()) { add(list); showStatus(null, false); showFinding(true) }
            }
            // Number tool first on four-letter sites: same website, changing '-' numbers.
            val numbered = NumberTool.prefixOf(all)
            if (numbered.isNotEmpty()) SiteMemory.setNumPrefix(this@SiteActivity, siteUrl, numbered)
            if (isActive && (forceNumber || NumberTool.isNumberSite(target) || all.count { NumberTool.seedId(it.page).isNotEmpty() } >= 3)) {
                numberHarvest(target)
            }
            // 0. the site's "load more" address from the last visit: page it straight away
            val knownApi = SiteMemory.api(this@SiteActivity, target)
            if (isActive && knownApi.isNotEmpty()) pageApi(knownApi, target)
            var pages = 0
            var misses = 0
            // 1. next pages (a page with nothing new is forgiven once: some sites repeat their featured row)
            while (isActive && nextUrl.isNotEmpty() && pages < 150 && all.size < 6000) {
                val url = nextUrl
                val (page, cards) = fetch(url)
                if (page == null) { nextUrl = ""; break }
                val added = add(cards)
                showFinding(true)
                if (added == 0) misses++ else misses = 0
                if (misses >= 2 || cards.isEmpty()) { nextUrl = ""; break }
                pageNo++; pages++
                val n = withContext(Dispatchers.Default) { Scraper.nextPage(page.body, page.url, pageNo) }
                nextUrl = if (n == url || n.isEmpty()) "" else n
            }
            // 2. scroll the page itself (infinite scroll / load more)
            val apis = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
            if (isActive && (pages < 3 || all.size < 60)) {
                suspendCancellableCoroutine<Unit> { cont ->
                    stopScroll = Web.scroller(webHost, target, 70, { html, u ->
                        val (v, cols) = Scraper.analyze(html, u)
                        if (cols.isNotEmpty() && collections.isEmpty()) collections = cols
                        addFromAnyThread(v)
                    }, { stopScroll = null; if (cont.isActive) cont.resume(Unit) }, { req -> if (apis.size < 30) apis.add(req) })
                    cont.invokeOnCancellation { stopScroll?.invoke() }
                }
            }
            // 2b. the "load more" requests the page made while scrolling: ask for their next pages ourselves
            if (isActive && apis.isNotEmpty()) {
                val list = synchronized(apis) { apis.toList() }.reversed()
                for (a in list.take(12)) {
                    if (!isActive) break
                    if (pageApi(a, target) > 0) { SiteMemory.setApi(this@SiteActivity, target, a); break }
                }
            }
            // 2c. the site's own maps (sitemaps, video sitemaps, RSS) for the home list
            if (isActive && target == siteUrl && SiteMemory.maps(this@SiteActivity, siteUrl) != 0) siteMaps()
            // 3. albums / sub-categories in this list (a category page that only holds albums), three at a time
            if (isActive && all.size < 200) {
                for (batch in collections.filter { visited.add(it.page) }.take(24).chunked(3)) {
                    if (!isActive || all.size >= 1200) break
                    val got = batch.map { c -> async { fetch(c.page).second } }.awaitAll()
                    got.forEach { add(it) }; showFinding(true)
                }
            }
            // 4. a category with few videos: the site's own search for the category's name, page after page,
            //    then the same category sorted other ways (newest, most viewed…)
            val cat = if (target != siteUrl) cats.firstOrNull { Related.key(it.url) == Related.key(target) } else null
            if (isActive && cat != null && all.size < 150) {
                val tries = withContext(Dispatchers.Default) { try { Scraper.searchUrls(siteUrl, cat.name, null) } catch (_: Throwable) { emptyList() } }
                for (u in tries.take(4)) {
                    if (!isActive || all.size >= 2000) break
                    if (!visited.add(u)) continue
                    val (page0, cards) = fetch(u)
                    if (page0 == null || cards.size < 3) continue
                    val page: Page = page0
                    var added = add(cards); showFinding(true)
                    if (added == 0) continue
                    var n = 1; var miss = 0; var cur: Page = page
                    while (isActive && n < 30 && all.size < 2000) {
                        val body = cur.body; val curUrl = cur.url; val no = n
                        val nx = withContext(Dispatchers.Default) { Scraper.nextPage(body, curUrl, no) }
                        if (nx.isEmpty() || !visited.add(nx)) break
                        val (p2, c2) = fetch(nx)
                        if (p2 == null || c2.isEmpty()) break
                        added = add(c2); showFinding(true)
                        if (added == 0) { if (++miss >= 2) break } else miss = 0
                        cur = p2; n++
                    }
                    break
                }
                val sorts = listOf("sort=latest", "sort=newest", "o=mr", "sort=popular", "o=mv", "order=date", "sort=top-rated")
                var dry = 0
                for (q in sorts) {
                    if (!isActive || all.size >= 400 || dry >= 3) break
                    val u = target + (if (target.contains('?')) "&" else "?") + q
                    if (!visited.add(u)) continue
                    val (p, c) = fetch(u)
                    val added = if (p != null && p.code < 400) add(c) else 0
                    showFinding(true)
                    if (added == 0) dry++ else dry = 0
                }
            }
            // 5. related videos on the videos' own pages
            // 5. related videos on the videos' own pages, four pages at a time
            var opened = 0
            var dryRounds = 0
            while (isActive && opened < 250 && all.size < 6000 && dryRounds < 6) {
                val seeds = all.filter { it.page !in visited }.take(4)
                if (seeds.isEmpty()) break
                seeds.forEach { visited.add(it.page) }; opened += seeds.size
                val results = seeds.map { seed ->
                    async(Dispatchers.IO) {
                        val p = try { net.get(seed.page, target) } catch (_: Throwable) { null }
                        if (p == null || p.code >= 400 || Web.isChallenge(p)) null
                        else {
                            val rel = try { Scraper.related(p.body, p.url) } catch (_: Throwable) { emptyList() }
                            val cs = if (opened <= 40) try { Scraper.categories(p.body, p.url) } catch (_: Throwable) { emptyList() } else emptyList()
                            rel to cs
                        }
                    }
                }.awaitAll()
                var added = 0
                for (r in results) { if (r == null) continue; added += add(r.first); mergeCats(r.second) }
                showFinding(true)
                if (added == 0) dryRounds++ else dryRounds = 0
                delay(150)
            }
            finderDone = true
            if (shown.isEmpty()) showStatus("No videos found on this page. Open the site, go to a video list, then tap Videos here.", false, "Open site") { openBrowser(target) }
            else showStatus(null, false)
            saveCache(target)
            showFinding(false)
        }
    }


    /**
     * The number tool: put the same four-letter website in, take out every changing
     * '-' number, show those videos at the front, then open them (four at a time) to
     * find the next numbers. The homepage of the same site is read first too.
     */
    private suspend fun numberHarvest(target: String) {
        val net = App.net(this)
        val queue = ArrayDeque<String>()
        val queued = HashSet<String>()
        fun enqueue(u: String) { if (u.isNotEmpty() && queued.add(Related.key(u))) queue.addLast(u) }
        enqueue(NumberTool.origin(target) + "/")
        enqueue(target)
        all.filter { NumberTool.seedId(it.page).isNotEmpty() }.forEach { enqueue(it.page) }
        var opened = 0
        var dry = 0
        while (kotlin.coroutines.coroutineContext.isActive && queue.isNotEmpty() && opened < 160 && all.size < 1200 && dry < 10) {
            val batch = ArrayList<String>()
            while (batch.size < 4 && queue.isNotEmpty()) {
                val u = queue.removeFirst()
                if (visited.add("num:" + Related.key(u))) { visited.add(u); batch.add(u) }
            }
            if (batch.isEmpty()) break
            opened += batch.size
            val results = coroutineScope { batch.map { seed ->
                async(Dispatchers.IO) {
                    val p = try { net.get(seed, target) } catch (_: Throwable) { null }
                    if (p == null || p.code >= 400 || Web.isChallenge(p)) emptyList()
                    else {
                        val nums = try { NumberTool.cards(p.body, p.url) } catch (_: Throwable) { emptyList() }
                        val rel = try { Scraper.related(p.body, p.url) } catch (_: Throwable) { emptyList() }
                            .filter { NumberTool.seedId(it.page).isNotEmpty() }
                        // Normal cards keep their real title/picture; bare numbers fill the rest.
                        val byPage = LinkedHashMap<String, Card>()
                        for (c in rel + nums) {
                            val old = byPage[Related.key(c.page)]
                            byPage[Related.key(c.page)] = if (old == null) c else old.copy(
                                title = if (old.title.startsWith("Video …")) c.title else old.title,
                                thumb = old.thumb.ifEmpty { c.thumb },
                                durationSec = maxOf(old.durationSec, c.durationSec))
                        }
                        byPage.values.toList()
                    }
                }
            }.awaitAll() }
            var added = 0
            for (list in results) {
                added += add(list)
                list.forEach { enqueue(it.page) }
            }
            finding.visibility = View.VISIBLE
            findingText.text = "Finding by number · ${shown.size} videos"
            if (added == 0) dry++ else dry = 0
            delay(120)
        }
        if (shown.isNotEmpty()) showStatus(null, false)
        saveCache(target)
    }

    /**
     * Pages a "load more" address: page=2 → 3 → 4… (or offset by the count it gives), reading JSON
     * or HTML answers. Returns how many new videos it added.
     */
    private suspend fun pageApi(start: String, list: String): Int {
        val net = App.net(this)
        val hdr = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json, text/html, */*")
        var url: String? = start
        var total = 0; var miss = 0; var n = 0
        while (url != null && n < 120 && all.size < 6000 && kotlin.coroutines.coroutineContext.isActive) {
            val u: String = url
            if (!visited.add("api:$u")) break
            val p = withContext(Dispatchers.IO) { try { net.get(u, list, hdr) } catch (_: Throwable) { null } } ?: break
            if (p.code >= 400) break
            val known = ArrayList(all)
            val cards = withContext(Dispatchers.Default) {
                var l = try { com.rex.iptv.web.core.Deep.cardsFromAnswer(p.body, list) } catch (_: Throwable) { emptyList() }
                // answers that only carry each video's number: its page is made the way the site's own links are
                if (l.isEmpty() && !p.body.trimStart().startsWith("<")) try {
                    val j = org.json.JSONTokener(p.body).nextValue()
                    val s = numSpec ?: NumberTool.learn(j, known)
                    if (s != null) { l = NumberTool.cardsFromJson(j, s); if (l.isNotEmpty()) numSpec = s }
                } catch (_: Throwable) { }
                l
            }
            if (cards.isEmpty()) break
            val a = add(cards); total += a; n++
            showFinding(true)
            if (a == 0) { if (++miss >= 2) break } else miss = 0
            url = com.rex.iptv.web.core.Deep.nextApi(u, cards.size)
        }
        return total
    }

    /** The site's own maps: robots.txt → sitemaps (video sitemaps first), plain sitemap pages with a video, RSS feeds. */
    private suspend fun siteMaps() {
        val net = App.net(this)
        val D = com.rex.iptv.web.core.Deep
        var added = 0
        val robots = withContext(Dispatchers.IO) { try { net.get(D.root(siteUrl) + "/robots.txt").takeIf { it.code < 400 }?.body } catch (_: Throwable) { null } }
        val queue = ArrayDeque((robots?.let { D.sitemapsFromRobots(it, siteUrl) }.orEmpty()).ifEmpty { D.sitemapGuesses(siteUrl) })
        val pages = ArrayList<String>()
        var files = 0
        while (queue.isNotEmpty() && files < 8 && all.size < 6000 && kotlin.coroutines.coroutineContext.isActive) {
            val u = queue.removeFirst()
            if (!visited.add("map:$u")) continue
            files++
            val p = withContext(Dispatchers.IO) { try { net.get(u, siteUrl, maxBytes = 12_000_000) } catch (_: Throwable) { null } } ?: continue
            if (p.code >= 400 || !p.body.trimStart().startsWith("<")) continue
            val r = withContext(Dispatchers.Default) { D.sitemap(p.body, siteUrl) }
            r.children.take(6).forEach { queue.addLast(it) }
            added += add(r.cards); showFinding(true)
            pages.addAll(r.pages)
        }
        // plain sitemap pages that look like the site's video pages: read their picture and title, four at a time
        if (pages.isNotEmpty() && all.isNotEmpty()) {
            val shapes = all.groupingBy { Scraper.shapeOf(it.page) }.eachCount().entries.sortedByDescending { it.value }.take(2).map { it.key }.toSet()
            val want = pages.filter { (Scraper.shapeOf(it) in shapes || Scraper.numericIdOf(it).isNotEmpty()) && keyOf(it) !in seen }.take(80)
            for (batch in want.chunked(4)) {
                if (!kotlin.coroutines.coroutineContext.isActive) break
                val cs = coroutineScope { batch.map { u -> async(Dispatchers.IO) {
                    try { net.get(u, siteUrl).takeIf { it.code < 400 }?.let { D.pageCard(it.body, it.url) } } catch (_: Throwable) { null }
                } }.awaitAll() }.filterNotNull()
                added += add(cs); showFinding(true)
            }
        }
        // RSS / Atom feeds
        val home = withContext(Dispatchers.IO) { try { net.get(siteUrl).body } catch (_: Throwable) { null } }
        for (f in D.feeds(home, siteUrl)) {
            if (!kotlin.coroutines.coroutineContext.isActive) break
            if (!visited.add("feed:$f")) continue
            val p = withContext(Dispatchers.IO) { try { net.get(f, siteUrl) } catch (_: Throwable) { null } } ?: continue
            if (p.code >= 400 || !p.body.trimStart().startsWith("<")) continue
            added += add(withContext(Dispatchers.Default) { D.feed(p.body, siteUrl) }); showFinding(true)
        }
        SiteMemory.setMaps(this, siteUrl, added > 0)
    }

    /** Adds categories found later (on video pages) to the chips, each once, keeping the order. */
    private fun mergeCats(more: List<Scraper.Category>) {
        if (more.isEmpty() || searchQuery != null) return
        val names = cats.map { it.name.lowercase() }.toHashSet()
        val urls = cats.map { Related.key(it.url) }.toHashSet()
        val add = more.filter { it.name.length >= 2 && names.add(it.name.lowercase()) && urls.add(Related.key(it.url)) && Related.key(it.url) != Related.key(siteUrl) }
        if (add.isEmpty() || cats.size >= 300) return
        cats = (cats + add).take(300)
        showChips(if (chosen.startsWith(SiteCats.WORD)) chosen else listUrl)
    }

    /** Categories: from the home page, the site's own Categories page and the albums the list shows. */
    private fun loadCategories(home: Page) {
        catsJob?.cancel()
        catsJob = lifecycleScope.launch(App.safe) {
            val found = LinkedHashMap<String, Scraper.Category>()
            fun put(list: List<Scraper.Category>) { for (c in list) if (found.values.none { it.url == c.url }) found.putIfAbsent(c.name.lowercase(), c) }
            put(withContext(Dispatchers.Default) { try { Scraper.categories(home.body, home.url) } catch (_: Throwable) { emptyList() } })
            cats = found.values.toList(); showChips(if (chosen.startsWith(SiteCats.WORD)) chosen else listUrl)
            val found0 = withContext(Dispatchers.Default) { Scraper.categoriesPage(home.body, home.url) }
            // sites that hide their Categories link: try the usual addresses too
            val root = try { java.net.URI(home.url).let { "${it.scheme}://${it.host}" } } catch (_: Throwable) { "" }
            val guesses = if (root.isEmpty() || found0.size >= 2) emptyList() else
                listOf("/categories", "/categories/", "/tags", "/channels", "/genres", "/category").map { root + it }
            val pages = (found0 + guesses).distinctBy { it.trimEnd('/') }.take(6)
            for (u in pages) {
                val (p, _) = fetch(u)
                if (p == null) continue
                val (vids, cols) = withContext(Dispatchers.Default) { Scraper.analyze(p.body, p.url) }
                put(cols.map { Scraper.Category(it.title.replace(Regex("""\s*(\(\s*[\d,.]+\s*[kKmM]?\s*\)|\s\d[\d,.]*\s*[kKmM]?\s*(videos?|clips))\s*$""", RegexOption.IGNORE_CASE), "").trim().take(40), it.page) }
                    .filter { it.name.length >= 2 })
                put(withContext(Dispatchers.Default) { try { Scraper.categories(p.body, p.url) } catch (_: Throwable) { emptyList() } }
                    .filter { c -> vids.none { it.page == c.url } })
            }
            cats = (found.values.toList() + cats.filter { c -> found.values.none { it.url == c.url || it.name.equals(c.name, true) } }).take(300)
            showChips(if (chosen.startsWith(SiteCats.WORD)) chosen else listUrl)
            saveCache(siteUrl)
        }
    }

    /** The same picture, name and length under another address is the same video ("" = not enough to tell). */
    private fun twinOf(c: Card) = if (c.thumb.isEmpty() || c.durationSec <= 0 || c.title.length < 8 || NumberTool.isBare(c.title)) "" else "=" + c.thumb.substringBefore('?') + "|" + c.title.lowercase() + "|" + c.durationSec

    private fun add(cards: List<Card>): Int {
        var n = 0
        var better = false
        for (c in cards) { val k = keyOf(c.page); val t = twinOf(c); val i = seen[k] ?: if (t.isEmpty()) null else seen[t]
            if (i == null) { seen[k] = all.size; if (t.isNotEmpty()) seen[t] = all.size; all.add(c); n++ }
            else if (!NumberTool.isBare(c.title)) { // known only by its number or without a picture: now it has a name
                val o = all.getOrNull(i)
                if (o != null && (NumberTool.isBare(o.title) || o.thumb.isEmpty() && c.thumb.isNotEmpty())) { val m = o.copy(title = if (NumberTool.isBare(o.title)) c.title else o.title, thumb = o.thumb.ifEmpty { c.thumb }, durationSec = maxOf(o.durationSec, c.durationSec)); all[i] = m
                    val at = shown.indexOf(o); if (at >= 0) { shown[at] = m; grid.adapter?.notifyItemChanged(at) } else better = true }
            }
        }
        if (n > 0 || better) refilter()
        return n
    }

    private fun refilter() {
        val hide = Prefs.hideShort(this)
        val now = all.filter { !hide || it.durationSec == 0 || it.durationSec >= 60 }
        val had = shown.size
        // new videos join at the end without redrawing the rest, so a tap or hold is never lost meanwhile
        val grew = had > 0 && now.size >= had && (0 until had).all { now[it] === shown[it] }
        if (!grew || now.size > had) {
            shown.clear(); shown.addAll(now)
            if (grew) grid.adapter?.notifyItemRangeInserted(had, now.size - had) else grid.adapter?.notifyDataSetChanged()
        }
        if (shown.isNotEmpty() && statusBox.visibility == View.VISIBLE) showStatus(null, false)
    }

    override fun onStop() {
        visible = false
        // the finder rests while a video plays or the app is in the background
        if (finder?.isActive == true) { stopFinder(); paused = true }
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        visible = true
        if (tab && ::grid.isInitialized) syncTab()
        val f = Library.favourites(this).map { it.page }
        if (f.size != favs.size || !favs.containsAll(f)) { favs.clear(); favs.addAll(f); if (::grid.isInitialized) grid.adapter?.notifyDataSetChanged() }
        if (paused) { paused = false; if (!finderDone && !loading && listUrl.isNotEmpty()) runFinder() }
    }

    override fun onDestroy() {
        stopFinder(); cacheIo.shutdown()
        super.onDestroy()
    }

    private fun play(c: Card, download: Boolean = false) {
        Related.siteCards = ArrayList(shown)
        startActivity(Intent(this, FindActivity::class.java)
            .putExtra("page", c.page).putExtra("title", c.title).putExtra("thumb", c.thumb).putExtra("stream", c.stream).putExtra("referer", listUrl.ifEmpty { siteUrl }).putExtra("download", download))
    }

    private var picW = 480
    inner class Adapter : RecyclerView.Adapter<Adapter.H>() {
        inner class H(v: View) : RecyclerView.ViewHolder(v) {
            val frame: View = v.findViewById(R.id.frame)
            val thumb: ImageView = v.findViewById(R.id.thumb)
            val dur: TextView = v.findViewById(R.id.dur)
            val fav: View = v.findViewById(R.id.fav)
            val title: TextView = v.findViewById(R.id.title)
        }
        override fun onCreateViewHolder(p: ViewGroup, t: Int): H {
            val v = LayoutInflater.from(p.context).inflate(R.layout.item_video, p, false)
            Ui.font(v)
            val h = H(v)
            val cols = (grid.layoutManager as GridLayoutManager).spanCount
            val inner = (p.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - p.paddingLeft - p.paddingRight
            val wpx = inner / cols - Ui.dp(this@SiteActivity, 12)
            h.frame.layoutParams.height = (wpx * 9 / 16)
            picW = maxOf(120, wpx)
            h.frame.clipToOutline = true
            return h
        }
        override fun getItemCount() = shown.size
        override fun onBindViewHolder(h: H, i: Int) {
            val c = shown.getOrNull(i) ?: return
            h.title.text = c.title.ifEmpty { Scraper.host(c.page) }
            h.dur.visibility = if (c.durationSec > 0) View.VISIBLE else View.GONE
            h.dur.text = Stream.clock(c.durationSec)
            h.thumb.load(c.thumb) {
                addHeader("Referer", listUrl.ifEmpty { siteUrl })
                size(picW, picW * 9 / 16) // decoded no bigger than the card
                allowRgb565(true)
                crossfade(120)
            }
            h.fav.visibility = if (c.page in favs) View.VISIBLE else View.GONE
            h.itemView.setOnClickListener { play(c) }
            h.itemView.setOnLongClickListener { cardMenu(c) { h.bindingAdapterPosition }; true }
        }
    }
}
