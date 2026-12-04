package com.falah.dotlauncher

import android.app.Dialog
import android.app.SearchManager
import android.app.WallpaperManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.*
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MP = ViewGroup.LayoutParams.MATCH_PARENT
private const val WC = ViewGroup.LayoutParams.WRAP_CONTENT

private fun topRound(color: Int, r: Int) = GradientDrawable().apply {
    setColor(color)
    val f = r.toFloat()
    cornerRadii = floatArrayOf(f, f, f, f, 0f, 0f, 0f, 0f)
}

class LauncherActivity : AppCompatActivity() {
    private lateinit var pal: Pal
    private lateinit var root: FrameLayout
    private lateinit var content: LinearLayout
    private lateinit var pager: ViewPager2
    private lateinit var dock: GridPage
    private lateinit var dots: LinearLayout
    private lateinit var dragBar: LinearLayout
    private lateinit var zRemove: TextView
    private lateinit var zEdit: TextView
    private lateinit var panel: LinearLayout
    private lateinit var drawer: Drawer
    private lateinit var host: AppWidgetHost
    private lateinit var awm: AppWidgetManager
    private lateinit var wp: WallpaperManager
    private lateinit var gd: GestureDetector
    private var dotViews: List<View> = emptyList()
    private var cols = 4
    private var rows = 6
    private var dragging: Item? = null
    private var editMode = false
    private var resizer: ResizeOverlay? = null
    private var sig = ""
    private var builtRev = -1
    private var topI = 0
    private var botI = 0
    private var edgeDir = 0
    private var pendingId = -1
    private var pendingInfo: AppWidgetProviderInfo? = null
    private val ui = Handler(Looper.getMainLooper())
    private val edgeRun = object : Runnable {
        override fun run() {
            if (edgeDir == 0) return
            val n = pager.currentItem + edgeDir
            if (n in 0 until pager.adapter!!.itemCount) pager.currentItem = n
            ui.postDelayed(this, 900)
        }
    }
    private val pkgRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            Apps.load(c)
            Store.sync(c, cols, rows, !P.bool(c, "drawer_enabled", true) && i.action == Intent.ACTION_PACKAGE_ADDED)
            if (::pager.isInitialized) refresh()
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this); Apps.load(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        awm = AppWidgetManager.getInstance(this)
        wp = WallpaperManager.getInstance(this)
        host = AppWidgetHost(this, 1024)
        root = FrameLayout(this)
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val s = ins.getInsets(WindowInsetsCompat.Type.systemBars())
            val k = ins.getInsets(WindowInsetsCompat.Type.ime())
            topI = s.top; botI = max(s.bottom, k.bottom)
            applyInsets(); ins
        }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, pkgRx, f, ContextCompat.RECEIVER_EXPORTED)
        gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null || dragging != null || drawer.isShown || editMode || resizer != null) return false
                val dy = e2.y - e1.y
                if (abs(dy) > 80.dp && abs(vy) > 800 && abs(vy) > abs(vx) * 1.5f) {
                    if (dy < 0 && P.bool(this@LauncherActivity, "drawer_enabled", true)) drawer.open(false)
                    else if (dy > 0 && P.bool(this@LauncherActivity, "swipe_down", true)) expandShade()
                }
                return false
            }
        })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    resizer != null -> endResize()
                    drawer.isShown -> drawer.close()
                    editMode -> exitEdit()
                    else -> pager.currentItem = 0
                }
            }
        })
        build()
    }

    override fun onDestroy() { super.onDestroy(); try { unregisterReceiver(pkgRx) } catch (e: Exception) { } }
    override fun onStart() { super.onStart(); try { host.startListening() } catch (e: Exception) { } }
    override fun onStop() { super.onStop(); try { host.stopListening() } catch (e: Exception) { } }

    override fun onResume() {
        super.onResume()
        val sp = P.sp(this)
        val en = P.bool(this, "drawer_enabled", true)
        if (!en && sp.getBoolean("_drawer_seen", true)) Store.sync(this, P.cols(this), P.rows(this), true)
        sp.edit().putBoolean("_drawer_seen", en).apply()
        if (sig != prefSig() || builtRev != Store.rev) build()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!::drawer.isInitialized) return
        drawer.close(); exitEdit(); endResize()
        pager.setCurrentItem(0, true)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean { gd.onTouchEvent(ev); return super.dispatchTouchEvent(ev) }

    private fun prefSig() = P.sp(this).all.filterKeys { !it.startsWith("_") }.toString()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun expandShade() {
        try {
            val sb = getSystemService("statusbar")
            Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(sb)
        } catch (e: Exception) { }
    }

    // ---------- build ----------
    private fun transformer(kind: String): ViewPager2.PageTransformer? = when (kind) {
        "slide" -> null
        "cube" -> ViewPager2.PageTransformer { page, pos ->
            page.pivotX = if (pos < 0) page.width.toFloat() else 0f
            page.pivotY = page.height / 2f
            page.rotationY = (-30f * pos).coerceIn(-30f, 30f)
            page.alpha = if (abs(pos) >= 1f) 0f else 1f
        }
        "fade" -> ViewPager2.PageTransformer { page, pos ->
            page.translationX = -pos * page.width
            page.alpha = 1f - min(1f, abs(pos))
        }
        else -> ViewPager2.PageTransformer { page, pos ->
            val a = min(1f, abs(pos))
            page.alpha = 1f - a * .7f
            val s = 1f - a * .12f
            page.scaleX = s; page.scaleY = s
        }
    }

    private fun build() {
        pal = T.get(this); Icons.clear()
        cols = P.cols(this); rows = P.rows(this)
        Store.seed(this, cols, rows)
        editMode = false; resizer = null
        Anim.entry = true
        ui.postDelayed({ Anim.entry = false }, 900)
        WindowCompat.getInsetsController(window, root).apply { isAppearanceLightStatusBars = !pal.dark; isAppearanceLightNavigationBars = !pal.dark }
        root.removeAllViews()
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pager = ViewPager2(this)
        pager.adapter = PagesAdapter()
        pager.setPageTransformer(transformer(P.str(this, "transition", "depth")))
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, offset: Float, px: Int) { dotProgress(position + offset); wpOffset(position + offset) }
        })
        content.addView(pager, LinearLayout.LayoutParams(MP, 0, 1f))
        dots = LinearLayout(this).apply { gravity = Gravity.CENTER }
        content.addView(dots, LinearLayout.LayoutParams(MP, 18.dp))
        val spos = P.str(this, "search_pos", "bottom")
        if (spos == "above") content.addView(searchBar(), searchLp())
        dock = GridPage(this, -1, 4, 1, { makeView(it) }, { enterEdit() }, { exitEdit() })
        dock.bind()
        content.addView(dock, LinearLayout.LayoutParams(MP, resources.displayMetrics.widthPixels / 4))
        if (spos == "bottom") content.addView(searchBar(), searchLp())
        root.addView(content, FrameLayout.LayoutParams(MP, MP))

        dragBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        zRemove = zone("✕  Remove"); zEdit = zone("✎  Edit")
        dragBar.addView(zRemove, LinearLayout.LayoutParams(0, MP, 1f).apply { setMargins(12.dp, 0, 6.dp, 0) })
        dragBar.addView(zEdit, LinearLayout.LayoutParams(0, MP, 1f).apply { setMargins(6.dp, 0, 12.dp, 0) })
        root.addView(dragBar, FrameLayout.LayoutParams(MP, 60.dp))

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; visibility = View.GONE
            background = topRound(pal.tile, 28.dp); setPadding(8.dp, 0, 8.dp, 0)
        }
        panel.addView(panelBtn("▣", "Wallpaper") { exitEdit(); startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Wallpaper")) }, LinearLayout.LayoutParams(0, WC, 1f))
        panel.addView(panelBtn("◫", "Widgets") { showWidgetSheet() }, LinearLayout.LayoutParams(0, WC, 1f))
        panel.addView(panelBtn("⇄", "Effects") { effectsDialog() }, LinearLayout.LayoutParams(0, WC, 1f))
        panel.addView(panelBtn("⚙", "Settings") { exitEdit(); startActivity(Intent(this, SettingsActivity::class.java)) }, LinearLayout.LayoutParams(0, WC, 1f))
        root.addView(panel, FrameLayout.LayoutParams(MP, 120.dp, Gravity.BOTTOM))

        drawer = Drawer(this, pal, P.bool(this, "drawer_enabled", true))
        root.addView(drawer, FrameLayout.LayoutParams(MP, MP))

        root.setOnDragListener { _, e ->
            when (e.action) {
                DragEvent.ACTION_DRAG_STARTED -> dragging != null
                DragEvent.ACTION_DRAG_LOCATION -> { onMove(e.x, e.y); true }
                DragEvent.ACTION_DROP -> { dragging?.let { onDrop(it, e.x, e.y) }; true }
                DragEvent.ACTION_DRAG_ENDED -> { endDrag(); true }
                else -> true
            }
        }
        applyInsets(); updateDots()
        sig = prefSig(); builtRev = Store.rev
    }

    private fun zone(t: String) = TextView(this).apply {
        text = t; gravity = Gravity.CENTER; textSize = 15f; setTextColor(pal.fg); background = round(pal.tile, 30.dp)
    }

    private fun panelBtn(sym: String, label: String, act: () -> Unit): View {
        val ll = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val ic = TextView(this).apply {
            text = sym; textSize = 22f; gravity = Gravity.CENTER; setTextColor(pal.fg)
            background = round(if (pal.dark) 0x22FFFFFF else 0x14000000, 28.dp)
        }
        ll.addView(ic, LinearLayout.LayoutParams(56.dp, 56.dp))
        ll.addView(TextView(this).apply { text = label; textSize = 12f; setTextColor(pal.fg); gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(WC, WC).apply { topMargin = 6.dp })
        ll.setOnClickListener { act() }
        ll.pressable()
        return ll
    }

    private fun searchLp() = LinearLayout.LayoutParams(MP, 52.dp).apply { setMargins(14.dp, 6.dp, 14.dp, 8.dp) }

    private fun searchBar() = TextView(this).apply {
        text = "Search"; gravity = Gravity.CENTER; textSize = 15f; setTextColor(pal.fg)
        background = round(pal.tile, 26.dp)
        val ic = ContextCompat.getDrawable(context, android.R.drawable.ic_menu_search)?.mutate()
        ic?.setTint(pal.fg)
        setCompoundDrawablesWithIntrinsicBounds(ic, null, null, null)
        compoundDrawablePadding = 8.dp; setPadding(18.dp, 0, 40.dp, 0)
        setOnClickListener { drawer.open(true) }
        pressable()
    }

    private fun applyInsets() {
        if (!::content.isInitialized) return
        content.setPadding(0, topI, 0, botI)
        (dragBar.layoutParams as FrameLayout.LayoutParams).topMargin = topI + 8.dp
        (panel.layoutParams as FrameLayout.LayoutParams).height = 120.dp + botI
        panel.setPadding(8.dp, 0, 8.dp, botI)
        drawer.setInsets(topI, botI)
        dragBar.requestLayout(); panel.requestLayout()
    }

    fun pageCount(): Int {
        val m = Store.items.filter { it.page >= 0 }.maxOfOrNull { it.page } ?: 0
        return m + 1 + (if (dragging != null) 1 else 0)
    }

    private inner class PagesAdapter : RecyclerView.Adapter<PagesAdapter.VH>() {
        inner class VH(val g: GridPage) : RecyclerView.ViewHolder(g)
        override fun getItemCount() = pageCount()
        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH {
            val g = GridPage(this@LauncherActivity, 0, cols, rows, { makeView(it) }, { enterEdit() }, { exitEdit() })
            g.layoutParams = ViewGroup.LayoutParams(MP, MP)
            return VH(g)
        }
        override fun onBindViewHolder(h: VH, pos: Int) { h.g.page = pos; h.g.bind() }
    }

    private fun currentGrid(): GridPage? {
        val rv = pager.getChildAt(0) as? RecyclerView ?: return null
        return (rv.findViewHolderForAdapterPosition(pager.currentItem) as? PagesAdapter.VH)?.g
    }

    fun refresh() {
        Store.fixFolders()
        pager.adapter!!.notifyDataSetChanged()
        val n = pageCount()
        if (pager.currentItem >= n) pager.setCurrentItem(n - 1, false)
        dock.bind(); updateDots(); builtRev = Store.rev
        ui.postDelayed({ Anim.fresh.clear() }, 800)
    }

    private fun updateDots() {
        dots.removeAllViews()
        val n = pageCount()
        if (n < 2) { dotViews = emptyList(); return }
        val l = ArrayList<View>()
        for (i in 0 until n) {
            val v = View(this)
            v.background = round(pal.fg, 4.dp)
            dots.addView(v, LinearLayout.LayoutParams(6.dp, 6.dp).apply { setMargins(3.dp, 0, 3.dp, 0) })
            l.add(v)
        }
        dotViews = l
        dotProgress(pager.currentItem.toFloat())
    }

    private fun dotProgress(pos: Float) {
        for ((i, v) in dotViews.withIndex()) {
            val k = 1f - min(1f, abs(i - pos))
            val w = (6 + 10 * k).toInt().dp
            if (v.layoutParams.width != w) { v.layoutParams.width = w; v.requestLayout() }
            v.alpha = .35f + .65f * k
        }
    }

    private fun wpOffset(pos: Float) {
        val n = pageCount()
        if (n < 2) return
        try { root.windowToken?.let { wp.setWallpaperOffsets(it, pos / (n - 1), 0.5f) } } catch (e: Exception) { }
    }

    // ---------- edit mode (ColorOS-style) ----------
    private fun enterEdit() {
        if (editMode || dragging != null || resizer != null) return
        editMode = true
        root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        content.pivotX = root.width / 2f; content.pivotY = 0f
        content.animate().scaleX(.8f).scaleY(.8f).translationY(8.dp.toFloat()).setDuration(300).setInterpolator(DecelerateInterpolator()).start()
        pager.background = round(if (pal.dark) 0x1FFFFFFF else 0x14000000, 24.dp)
        panel.animate().cancel()
        panel.visibility = View.VISIBLE
        panel.translationY = 200.dp.toFloat()
        panel.animate().translationY(0f).setDuration(320).setInterpolator(DecelerateInterpolator()).start()
    }

    private fun exitEdit() {
        if (!editMode) return
        editMode = false
        content.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(260).setInterpolator(DecelerateInterpolator()).start()
        pager.background = null
        panel.animate().translationY(300.dp.toFloat()).setDuration(220).withEndAction { if (!editMode) panel.visibility = View.GONE }.start()
    }

    private fun effectsDialog() {
        val n = arrayOf("Slide", "Depth", "Cube", "Fade")
        val v = arrayOf("slide", "depth", "cube", "fade")
        AlertDialog.Builder(this).setTitle("Page effect").setItems(n) { _, i ->
            P.sp(this).edit().putString("transition", v[i]).apply(); build()
        }.show()
    }

    // ---------- widget sheet with previews ----------
    private fun showWidgetSheet() {
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val sh = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16.dp, 18.dp, 16.dp, 8.dp); background = topRound(pal.tile, 28.dp) }
        sh.addView(TextView(this).apply { text = "Widgets"; textSize = 20f; setTextColor(pal.fg) })
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(section("Dot widgets"))
        body.addView(grid(Widgets.kinds.map { (k, n) ->
            val (w, h) = Widgets.size(k)
            val bw = w * 64.dp; val bh = h * 64.dp
            val r = min(min(140.dp / bw.toFloat(), 104.dp / bh.toFloat()), 1f)
            card(Widgets.create(this, k, pal), (bw * r).toInt(), (bh * r).toInt(), n, "$w×$h") {
                dlg.dismiss(); exitEdit(); placeNew(Item("builtin", 0, 0, 0, w, h, kind = k))
            }
        }))
        body.addView(section("App widgets"))
        val cw = pager.width.toFloat() / cols; val chh = pager.height.toFloat() / rows
        val list = awm.installedProviders.sortedBy { it.loadLabel(packageManager).lowercase() }
        body.addView(grid(list.mapNotNull { info ->
            try {
                val iv = ImageView(this)
                iv.scaleType = ImageView.ScaleType.FIT_CENTER
                iv.setImageDrawable(info.loadPreviewImage(this, 0) ?: info.loadIcon(this, 0))
                val w = ceil(info.minWidth / cw).toInt().coerceIn(1, cols); val h = ceil(info.minHeight / chh).toInt().coerceIn(1, rows)
                card(iv, 140.dp, 104.dp, info.loadLabel(packageManager).toString(), "$w×$h") { dlg.dismiss(); exitEdit(); bindWidget(info) }
            } catch (e: Exception) { null }
        }))
        val sv = ScrollView(this); sv.addView(body)
        sh.addView(sv, LinearLayout.LayoutParams(MP, 0, 1f))
        dlg.setContentView(sh, ViewGroup.LayoutParams(MP, MP))
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)); setGravity(Gravity.BOTTOM)
            setLayout(MP, (resources.displayMetrics.heightPixels * 0.72f).toInt()); setWindowAnimations(R.style.SheetAnim)
        }
        dlg.show()
    }

    private fun section(t: String) = TextView(this).apply {
        text = t; textSize = 13f; setTextColor(pal.sub); setPadding(4.dp, 16.dp, 0, 6.dp)
    }

    private fun grid(cards: List<View>): GridLayout {
        val g = GridLayout(this); g.columnCount = 2
        for (c in cards) g.addView(c, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
            width = 0; setMargins(4.dp, 4.dp, 4.dp, 4.dp)
        })
        return g
    }

    private fun card(preview: View, pw: Int, ph: Int, name: String, size: String, click: () -> Unit): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(8.dp, 10.dp, 8.dp, 10.dp); background = round(if (pal.dark) 0x22FFFFFF else 0x12000000, 20.dp)
        }
        val fr = FrameLayout(this)
        fr.addView(preview, FrameLayout.LayoutParams(pw, ph, Gravity.CENTER))
        val ov = View(this)
        ov.setOnClickListener { click() }
        ov.pressable(card)
        fr.addView(ov, FrameLayout.LayoutParams(MP, MP))
        card.addView(fr, LinearLayout.LayoutParams(MP, 112.dp))
        card.addView(TextView(this).apply { text = name; setTextColor(pal.fg); textSize = 13f; gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        card.addView(TextView(this).apply { text = size; setTextColor(pal.sub); textSize = 11f; gravity = Gravity.CENTER })
        return card
    }

    // ---------- item views ----------
    fun makeView(item: Item): View {
        val f = ItemFrame(this); f.tag = item
        val scale = P.int(this, "icon_size", 100) / 100f
        val labels = P.bool(this, "labels", true) && item.page >= 0
        when (item.type) {
            "app" -> { f.addView(AppTile(this, item.comp!!, pal, scale, labels, item.w > 1 || item.h > 1)); f.setOnClickListener { launch(item.comp!!) } }
            "folder" -> f.addView(FolderTile(this, item, pal, { launch(it) }, { openFolder(item) }))
            "builtin" -> f.addView(Widgets.create(this, item.kind ?: "", pal))
            "widget" -> sysWidget(item, f)
        }
        if (dragging?.id == item.id) f.alpha = .3f
        f.onLong = { startDrag(item, f) }
        return f
    }

    private fun sysWidget(item: Item, f: ItemFrame) {
        val info = awm.getAppWidgetInfo(item.wid)
        if (info == null) { Store.items.remove(item); Store.save(); return }
        val hv = host.createView(this, item.wid, info)
        hv.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val d = resources.displayMetrics.density
            val wd = ((r - l) / d).toInt(); val hd = ((b - t) / d).toInt()
            hv.updateAppWidgetSize(null, wd, hd, wd, hd)
        }
        f.addView(hv)
    }

    fun launch(comp: String) {
        try {
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName.unflattenFromString(comp))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            startActivity(i)
            drawer.close()
        } catch (e: Exception) { toast("Can't open this app") }
    }

    private fun pkgOf(comp: String) = ComponentName.unflattenFromString(comp)!!.packageName
    fun appInfo(comp: String) { try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkgOf(comp)))) } catch (e: Exception) { } }
    fun uninstall(comp: String) { try { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkgOf(comp)))) } catch (e: Exception) { } }

    fun addToHome(comp: String) {
        val f = Store.findFree(1, 1, cols, rows, pager.currentItem)
        if (f == null) { toast("Home screen is full"); return }
        val it = Item("app", f.first, f.second, f.third, comp = comp)
        Anim.fresh.add(it.id)
        Store.items.add(it); Store.save()
        drawer.close(); refresh(); pager.setCurrentItem(f.first, true)
    }

    fun appMenu(comp: String, anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add("Add to home"); m.menu.add("App info"); m.menu.add("Uninstall")
        m.setOnMenuItemClickListener {
            when (it.title.toString()) { "Add to home" -> addToHome(comp); "App info" -> appInfo(comp); else -> uninstall(comp) }
            true
        }
        m.show()
    }

    // ---------- drag and drop ----------
    private fun startDrag(item: Item, v: View) {
        if (P.bool(this, "lock", false)) { toast("Layout is locked"); return }
        if (resizer != null) return
        val before = pageCount()
        dragging = item
        v.alpha = .3f
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (v.startDragAndDrop(ClipData.newPlainText("item", item.id), View.DragShadowBuilder(v), item, 0)) {
            dragBar.animate().cancel()
            dragBar.visibility = View.VISIBLE; dragBar.alpha = 0f; dragBar.translationY = -90.dp.toFloat()
            dragBar.animate().translationY(0f).alpha(1f).setDuration(240).setInterpolator(DecelerateInterpolator()).start()
            if (pageCount() > before) pager.adapter!!.notifyItemInserted(pageCount() - 1)
            updateDots()
        } else dragging = null
    }

    private fun inV(v: View, x: Float, y: Float, s: Float = 1f): Boolean {
        if (v.visibility != View.VISIBLE) return false
        val a = IntArray(2); val b = IntArray(2)
        v.getLocationInWindow(a); root.getLocationInWindow(b)
        val l = a[0] - b[0]; val t = a[1] - b[1]
        return x >= l && x <= l + v.width * s && y >= t && y <= t + v.height * s
    }

    private fun rel(v: View, x: Float, y: Float, s: Float = 1f): PointF {
        val a = IntArray(2); val b = IntArray(2)
        v.getLocationInWindow(a); root.getLocationInWindow(b)
        return PointF((x - (a[0] - b[0])) / s, (y - (a[1] - b[1])) / s)
    }

    private fun onMove(x: Float, y: Float) {
        val dir = if (x < 36.dp) -1 else if (x > root.width - 36.dp) 1 else 0
        if (dir != edgeDir) { ui.removeCallbacks(edgeRun); edgeDir = dir; if (dir != 0) ui.postDelayed(edgeRun, 600) }
        val r = inV(zRemove, x, y); val e = inV(zEdit, x, y)
        zRemove.animate().scaleX(if (r) 1.08f else 1f).scaleY(if (r) 1.08f else 1f).setDuration(120).start()
        zEdit.animate().scaleX(if (e) 1.08f else 1f).scaleY(if (e) 1.08f else 1f).setDuration(120).start()
    }

    private fun onDrop(d: Item, x: Float, y: Float) {
        val s = content.scaleX
        when {
            inV(zRemove, x, y) -> removeItem(d)
            inV(zEdit, x, y) -> editItem(d)
            inV(dock, x, y, s) -> { val p = rel(dock, x, y, s); dropTo(d, -1, (p.x / (dock.width / 4f)).toInt(), 0) }
            inV(pager, x, y, s) -> {
                val p = rel(pager, x, y, s)
                dropTo(d, pager.currentItem, (p.x / (pager.width / cols.toFloat())).toInt(), (p.y / (pager.height / rows.toFloat())).toInt())
            }
        }
    }

    private fun endDrag() {
        ui.removeCallbacks(edgeRun); edgeDir = 0
        dragging = null
        dragBar.animate().translationY(-90.dp.toFloat()).alpha(0f).setDuration(200).withEndAction { if (dragging == null) dragBar.visibility = View.GONE }.start()
        zRemove.scaleX = 1f; zRemove.scaleY = 1f; zEdit.scaleX = 1f; zEdit.scaleY = 1f
        refresh()
    }

    private fun dropTo(d: Item, page: Int, cx: Int, cy: Int) {
        val c = if (page == -1) 4 else cols
        val r = if (page == -1) 1 else rows
        if (page == -1 && (d.w > 1 || d.h > 1 || d.type == "widget" || d.type == "builtin")) { toast("Dock fits small icons and folders only"); return }
        val x = cx.coerceIn(0, max(0, c - d.w)); val y = cy.coerceIn(0, max(0, r - d.h))
        val t = Store.at(page, x, y, d.id)
        if (t != null && d.type == "app" && d.w == 1 && d.h == 1) {
            if (t.type == "folder") { t.kids.add(d.comp!!); Store.items.remove(d); Store.save(); return }
            if (t.type == "app" && t.w == 1 && t.h == 1) {
                val f = Item("folder", t.page, t.x, t.y, label = "Folder")
                f.kids.add(t.comp!!); f.kids.add(d.comp!!)
                Anim.fresh.add(f.id)
                Store.items.remove(t); Store.items.remove(d); Store.items.add(f); Store.save(); return
            }
        }
        if (Store.free(page, x, y, d.w, d.h, c, r, d.id)) {
            if (d.page != page) Anim.fresh.add(d.id)
            d.page = page; d.x = x; d.y = y; Store.save()
        } else toast("No space there")
    }

    private fun removeItem(d: Item) {
        if (d.type == "widget") try { host.deleteAppWidgetId(d.wid) } catch (e: Exception) { }
        Store.items.remove(d); Store.save()
    }

    // ---------- edit dialogs + drag-to-resize ----------
    private fun editItem(item: Item) {
        val opts = mutableListOf("Resize (drag)", "Quick sizes")
        if (item.type == "folder") opts.add("Rename")
        if (item.type == "app") { opts.add("App info"); opts.add("Uninstall") }
        AlertDialog.Builder(this).setItems(opts.toTypedArray()) { _, i ->
            when (opts[i]) {
                "Resize (drag)" -> startResize(item)
                "Quick sizes" -> quickSizes(item)
                "Rename" -> renameDialog(item)
                "App info" -> appInfo(item.comp!!)
                "Uninstall" -> uninstall(item.comp!!)
            }
        }.show()
    }

    private fun startResize(item: Item) {
        if (item.page < 0) { toast("Items in the dock stay 1x1"); return }
        val delay = if (editMode) 330L else 0L
        exitEdit()
        if (pager.currentItem != item.page) pager.setCurrentItem(item.page, false)
        ui.postDelayed({
            if (resizer != null) return@postDelayed
            val a = IntArray(2); val b = IntArray(2)
            pager.getLocationInWindow(a); root.getLocationInWindow(b)
            val ov = ResizeOverlay(this, item, pal, cols, rows, (a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat(), pager.width.toFloat(), pager.height.toFloat(),
                { currentGrid()?.requestLayout() }, { endResize() })
            resizer = ov
            root.addView(ov, FrameLayout.LayoutParams(MP, MP))
            toast("Drag the handles to resize, tap outside to finish")
        }, delay)
    }

    private fun endResize() {
        val ov = resizer ?: return
        resizer = null
        Store.save()
        ov.animate().alpha(0f).setDuration(160).withEndAction { root.removeView(ov); refresh() }.start()
    }

    private fun quickSizes(item: Item) {
        if (item.page == -1) { toast("Items in the dock stay 1x1"); return }
        val sizes = mutableListOf("1x1", "2x1", "1x2", "2x2")
        if (item.type == "builtin" || item.type == "widget") { sizes.add("4x1"); sizes.add("4x2"); sizes.add("4x3") }
        AlertDialog.Builder(this).setTitle("Size (columns x rows)").setItems(sizes.toTypedArray()) { _, i ->
            val (nw, nh) = sizes[i].split("x").map { it.toInt() }
            if (nw > cols || nh > rows) { toast("Doesn't fit this grid"); return@setItems }
            val x = item.x.coerceAtMost(cols - nw); val y = item.y.coerceAtMost(rows - nh)
            if (Store.free(item.page, x, y, nw, nh, cols, rows, item.id)) {
                item.w = nw; item.h = nh; item.x = x; item.y = y; Store.save(); refresh()
            } else toast("Not enough space")
        }.show()
    }

    private fun renameDialog(item: Item) {
        val et = EditText(this); et.setText(item.label ?: "Folder"); et.setSingleLine()
        AlertDialog.Builder(this).setTitle("Rename folder").setView(et)
            .setPositiveButton("OK") { _, _ -> item.label = et.text.toString().ifBlank { "Folder" }; Store.save(); refresh() }
            .setNegativeButton("Cancel", null).show()
    }

    fun openFolder(f: Item) {
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val ll = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(12.dp, 16.dp, 12.dp, 16.dp) }
        ll.addView(TextView(this).apply { text = f.label ?: "Folder"; setTextColor(pal.fg); textSize = 18f; gravity = Gravity.CENTER })
        val g = GridLayout(this); g.columnCount = 4
        val cell = resources.displayMetrics.widthPixels * 9 / 10 / 4 - 6.dp
        for (k in f.kids.toList()) {
            val t = AppTile(this, k, pal, 0.8f)
            t.layoutParams = GridLayout.LayoutParams().apply { width = cell; height = (cell * 1.1f).toInt() }
            t.setOnClickListener { launch(k); dlg.dismiss() }
            t.pressable()
            t.setOnLongClickListener {
                f.kids.remove(k)
                val s = Store.findFree(1, 1, cols, rows, pager.currentItem)
                if (s != null) Store.items.add(Item("app", s.first, s.second, s.third, comp = k))
                Store.fixFolders(); Store.save(); refresh(); dlg.dismiss(); toast("Moved to home screen"); true
            }
            g.addView(t)
        }
        val sv = ScrollView(this); sv.addView(g)
        ll.addView(sv)
        dlg.setContentView(ll)
        dlg.window?.setBackgroundDrawable(round(pal.tile, 28.dp))
        dlg.window?.setLayout(resources.displayMetrics.widthPixels * 9 / 10, WC)
        dlg.window?.setWindowAnimations(R.style.PopAnim)
        dlg.show()
    }

    // ---------- widgets ----------
    private fun placeNew(item: Item) {
        val f = Store.findFree(item.w, item.h, cols, rows, pager.currentItem)
        if (f == null) { toast("No space left"); return }
        item.page = f.first; item.x = f.second; item.y = f.third
        Anim.fresh.add(item.id)
        Store.items.add(item); Store.save(); refresh(); pager.setCurrentItem(f.first, true)
    }

    private fun bindWidget(info: AppWidgetProviderInfo) {
        val id = host.allocateAppWidgetId(); pendingId = id; pendingInfo = info
        if (awm.bindAppWidgetIdIfAllowed(id, info.provider)) configureWidget(id, info)
        else {
            val i = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            try { startActivityForResult(i, 21) } catch (e: Exception) { host.deleteAppWidgetId(id); toast("Can't bind widget") }
        }
    }

    private fun configureWidget(id: Int, info: AppWidgetProviderInfo) {
        if (info.configure != null) {
            try { host.startAppWidgetConfigureActivityForResult(this, id, 0, 22, null) } catch (e: Exception) { placeWidget(id, info) }
        } else placeWidget(id, info)
    }

    private fun placeWidget(id: Int, info: AppWidgetProviderInfo) {
        val cw = pager.width.toFloat() / cols; val ch = pager.height.toFloat() / rows
        val w = ceil(info.minWidth / cw).toInt().coerceIn(1, cols)
        val h = ceil(info.minHeight / ch).toInt().coerceIn(1, rows)
        val f = Store.findFree(w, h, cols, rows, pager.currentItem)
        if (f == null) { host.deleteAppWidgetId(id); toast("No space left"); return }
        val item = Item("widget", f.first, f.second, f.third, w, h, wid = id)
        Anim.fresh.add(item.id)
        Store.items.add(item); Store.save(); refresh(); pager.setCurrentItem(f.first, true)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(rc: Int, res: Int, d: Intent?) {
        super.onActivityResult(rc, res, d)
        val info = pendingInfo
        if (rc == 21) { if (res == RESULT_OK && info != null) configureWidget(pendingId, info) else host.deleteAppWidgetId(pendingId) }
        if (rc == 22) { if (res == RESULT_OK && info != null) placeWidget(pendingId, info) else host.deleteAppWidgetId(pendingId) }
    }
}

// ---------- drag-to-resize overlay ----------
class ResizeOverlay(
    val act: LauncherActivity, val item: Item, val pal: Pal, val cols: Int, val rows: Int,
    val gx: Float, val gy: Float, val gw: Float, val gh: Float,
    val onChange: () -> Unit, val onDone: () -> Unit
) : View(act) {
    private val cw = gw / cols
    private val ch = gh / rows
    private var dl = tl(); private var dt = tt(); private var dr = tr(); private var db = tb()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var active = 0 // 1=left 2=top 3=right 4=bottom

    init { alpha = 0f; animate().alpha(1f).setDuration(200).start() }

    private fun tl() = gx + item.x * cw
    private fun tt() = gy + item.y * ch
    private fun tr() = gx + (item.x + item.w) * cw
    private fun tb() = gy + (item.y + item.h) * ch

    override fun onDraw(cv: Canvas) {
        dl += (tl() - dl) * .35f; dt += (tt() - dt) * .35f; dr += (tr() - dr) * .35f; db += (tb() - db) * .35f
        val rect = RectF(dl, dt, dr, db)
        cv.save(); cv.clipOutRect(rect); cv.drawColor(0x66000000); cv.restore()
        p.style = Paint.Style.FILL; p.color = 0x55FFFFFF
        for (i in 0..cols) for (j in 0..rows) cv.drawCircle(gx + i * cw, gy + j * ch, 2.dp.toFloat(), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.dp.toFloat(); p.color = pal.accent
        val rad = 20.dp.toFloat()
        cv.drawRoundRect(rect, rad, rad, p)
        val mx = (dl + dr) / 2; val my = (dt + db) / 2
        handle(cv, dl, my, true); handle(cv, dr, my, true); handle(cv, mx, dt, false); handle(cv, mx, db, false)
        if (abs(tl() - dl) > .5f || abs(tt() - dt) > .5f || abs(tr() - dr) > .5f || abs(tb() - db) > .5f) postInvalidateOnAnimation()
    }

    private fun handle(cv: Canvas, x: Float, y: Float, vertical: Boolean) {
        val a = 4.dp.toFloat(); val b = 14.dp.toFloat()
        val r = if (vertical) RectF(x - a, y - b, x + a, y + b) else RectF(x - b, y - a, x + b, y + a)
        p.style = Paint.Style.FILL; p.color = Color.WHITE
        cv.drawRoundRect(r, a, a, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.dp.toFloat(); p.color = pal.accent
        cv.drawRoundRect(r, a, a, p)
    }

    private fun handleAt(x: Float, y: Float): Int {
        val mx = (dl + dr) / 2; val my = (dt + db) / 2
        val pts = listOf(dl to my, mx to dt, dr to my, mx to db)
        var best = 0; var bd = 44.dp.toFloat()
        for ((i, pt) in pts.withIndex()) {
            val d = Math.hypot((x - pt.first).toDouble(), (y - pt.second).toDouble()).toFloat()
            if (d < bd) { bd = d; best = i + 1 }
        }
        return best
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { active = handleAt(e.x, e.y); if (active == 0) onDone() }
            MotionEvent.ACTION_MOVE -> if (active != 0) {
                val px = (e.x - gx) / cw; val py = (e.y - gy) / ch
                var nx = item.x; var ny = item.y; var nw = item.w; var nh = item.h
                when (active) {
                    1 -> { val nl = px.roundToInt().coerceIn(0, item.x + item.w - 1); nw = item.x + item.w - nl; nx = nl }
                    3 -> { val nr = px.roundToInt().coerceIn(item.x + 1, cols); nw = nr - item.x }
                    2 -> { val nt = py.roundToInt().coerceIn(0, item.y + item.h - 1); nh = item.y + item.h - nt; ny = nt }
                    4 -> { val nb = py.roundToInt().coerceIn(item.y + 1, rows); nh = nb - item.y }
                }
                if ((nx != item.x || ny != item.y || nw != item.w || nh != item.h) && Store.free(item.page, nx, ny, nw, nh, cols, rows, item.id)) {
                    item.x = nx; item.y = ny; item.w = nw; item.h = nh
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onChange(); invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> active = 0
        }
        return true
    }
}

// ---------- app drawer / local search ----------
class Drawer(val act: LauncherActivity, val pal: Pal, val listAll: Boolean) : FrameLayout(act) {
    private val input = EditText(act)
    private val rv = RecyclerView(act)
    private val col = LinearLayout(act)
    private var shown: List<AppEntry> = emptyList()
    private var animIn = false
    private var downX = 0f
    private var downY = 0f
    private var atTop = false
    private var dragY = false
    private var vt: VelocityTracker? = null
    private val slop = ViewConfiguration.get(act).scaledTouchSlop

    class VH(val t: AppTile) : RecyclerView.ViewHolder(t)

    private inner class Adp : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = shown.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH {
            val tile = AppTile(act, "", pal, 0.68f)
            tile.layoutParams = RecyclerView.LayoutParams(MP, (resources.displayMetrics.widthPixels / 4 * 1.0f).toInt())
            return VH(tile)
        }
        override fun onBindViewHolder(h: VH, pos: Int) {
            val e = shown[pos]
            h.t.set(e.comp)
            h.t.setOnClickListener { act.launch(e.comp) }
            h.t.setOnLongClickListener { act.appMenu(e.comp, h.t); true }
            h.t.pressable()
            h.t.animate().cancel()
            if (animIn) {
                h.t.alpha = 0f; h.t.translationY = 36.dp.toFloat()
                h.t.animate().alpha(1f).translationY(0f).setStartDelay(min(pos, 24) * 18L).setDuration(260).start()
            } else { h.t.alpha = 1f; h.t.translationY = 0f }
        }
    }

    init {
        visibility = GONE; setBackgroundColor(pal.scrim); isClickable = true
        col.orientation = LinearLayout.VERTICAL
        input.hint = "Search apps"; input.setSingleLine(); input.imeOptions = EditorInfo.IME_ACTION_SEARCH
        input.setTextColor(pal.fg); input.setHintTextColor(pal.sub)
        input.background = round(pal.tile, 26.dp); input.setPadding(20.dp, 0, 20.dp, 0)
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { filter(s?.toString() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        input.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEARCH) { go(); true } else false }
        rv.layoutManager = GridLayoutManager(act, 4)
        rv.adapter = Adp()
        col.addView(input, LinearLayout.LayoutParams(MP, 52.dp).apply { setMargins(16.dp, 12.dp, 16.dp, 8.dp) })
        col.addView(rv, LinearLayout.LayoutParams(MP, 0, 1f))
        addView(col, LayoutParams(MP, MP))
        filter("")
    }

    fun setInsets(t: Int, b: Int) { col.setPadding(0, t, 0, b) }

    private fun filter(q: String) {
        shown = if (q.isBlank()) (if (listAll) Apps.all else emptyList())
        else Apps.all.filter { it.label.contains(q, true) }.sortedBy { !it.label.startsWith(q, true) }
        rv.adapter?.notifyDataSetChanged()
    }

    private fun go() {
        val q = input.text.toString()
        if (shown.isNotEmpty()) act.launch(shown[0].comp)
        else if (q.isNotBlank()) try { act.startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
    }

    // swipe down (from the top of the list) to close
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; dragY = false
                atTop = !rv.canScrollVertically(-1)
                vt?.recycle(); vt = VelocityTracker.obtain(); vt?.addMovement(e)
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                if (atTop && !dragY && e.rawY - downY > slop && abs(e.rawY - downY) > abs(e.rawX - downX)) dragY = true
            }
        }
        return dragY
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        vt?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (dragY) {
                val dy = max(0f, e.rawY - downY)
                translationY = dy
                alpha = 1f - min(1f, dy / max(1, height)) * .7f
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragY) {
                vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                if (translationY > height * .25f || vy > 1200f) close()
                else animate().translationY(0f).alpha(1f).setDuration(220).start()
                dragY = false
            }
        }
        return true
    }

    fun open(focus: Boolean) {
        animate().cancel()
        animIn = true
        postDelayed({ animIn = false }, 700)
        input.setText("")
        visibility = VISIBLE
        alpha = 0f
        translationY = if (height > 0) height * .25f else 400f
        animate().translationY(0f).alpha(1f).setDuration(260).setInterpolator(DecelerateInterpolator()).start()
        if (focus) {
            input.requestFocus()
            post { (act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, 0) }
        }
    }

    fun close() {
        if (!isShown) return
        (act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
        input.clearFocus()
        animate().translationY(height.toFloat()).alpha(0f).setDuration(200)
            .withEndAction { visibility = GONE; alpha = 1f; translationY = 0f }.start()
    }
}
