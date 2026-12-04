package com.falah.dotlauncher

import android.app.Dialog
import android.app.SearchManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.*
import android.graphics.PointF
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.*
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

private const val MP = ViewGroup.LayoutParams.MATCH_PARENT
private const val WC = ViewGroup.LayoutParams.WRAP_CONTENT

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
    private lateinit var drawer: Drawer
    private lateinit var host: AppWidgetHost
    private lateinit var awm: AppWidgetManager
    private lateinit var gd: GestureDetector
    private var cols = 4
    private var rows = 6
    private var dragging: Item? = null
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
                if (e1 == null || dragging != null || drawer.isShown) return false
                val dy = e2.y - e1.y
                if (abs(dy) > 80.dp && abs(vy) > 800 && abs(vy) > abs(vx) * 1.5f) {
                    if (dy < 0 && P.bool(this@LauncherActivity, "drawer_enabled", true)) drawer.open(false)
                    else if (dy > 0 && P.bool(this@LauncherActivity, "swipe_down", true)) expandShade()
                }
                return false
            }
        })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (drawer.isShown) drawer.close() else pager.currentItem = 0 }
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
        if (::drawer.isInitialized) drawer.close()
        if (::pager.isInitialized) pager.setCurrentItem(0, false)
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
    private fun build() {
        pal = T.get(this); Icons.clear()
        cols = P.cols(this); rows = P.rows(this)
        Store.seed(this, cols, rows)
        WindowCompat.getInsetsController(window, root).apply { isAppearanceLightStatusBars = !pal.dark; isAppearanceLightNavigationBars = !pal.dark }
        root.removeAllViews()
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pager = ViewPager2(this)
        pager.adapter = PagesAdapter()
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() { override fun onPageSelected(position: Int) { updateDots() } })
        content.addView(pager, LinearLayout.LayoutParams(MP, 0, 1f))
        dots = LinearLayout(this).apply { gravity = Gravity.CENTER }
        content.addView(dots, LinearLayout.LayoutParams(MP, 18.dp))
        val spos = P.str(this, "search_pos", "bottom")
        if (spos == "above") content.addView(searchBar(), searchLp())
        dock = GridPage(this, -1, 4, 1, { makeView(it) }, { homeMenu() })
        dock.bind()
        content.addView(dock, LinearLayout.LayoutParams(MP, resources.displayMetrics.widthPixels / 4))
        if (spos == "bottom") content.addView(searchBar(), searchLp())
        root.addView(content, FrameLayout.LayoutParams(MP, MP))

        dragBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        zRemove = zone("✕  Remove"); zEdit = zone("✎  Edit")
        dragBar.addView(zRemove, LinearLayout.LayoutParams(0, MP, 1f).apply { setMargins(12.dp, 0, 6.dp, 0) })
        dragBar.addView(zEdit, LinearLayout.LayoutParams(0, MP, 1f).apply { setMargins(6.dp, 0, 12.dp, 0) })
        root.addView(dragBar, FrameLayout.LayoutParams(MP, 60.dp))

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

    private fun searchLp() = LinearLayout.LayoutParams(MP, 52.dp).apply { setMargins(14.dp, 6.dp, 14.dp, 8.dp) }

    private fun searchBar() = TextView(this).apply {
        text = "Search"; gravity = Gravity.CENTER; textSize = 15f; setTextColor(pal.fg)
        background = round(pal.tile, 26.dp)
        val ic = ContextCompat.getDrawable(context, android.R.drawable.ic_menu_search)?.mutate()
        ic?.setTint(pal.fg)
        setCompoundDrawablesWithIntrinsicBounds(ic, null, null, null)
        compoundDrawablePadding = 8.dp; setPadding(18.dp, 0, 40.dp, 0)
        setOnClickListener { drawer.open(true) }
    }

    private fun applyInsets() {
        if (!::content.isInitialized) return
        content.setPadding(0, topI, 0, botI)
        (dragBar.layoutParams as FrameLayout.LayoutParams).topMargin = topI + 8.dp
        drawer.setInsets(topI, botI)
    }

    fun pageCount(): Int {
        val m = Store.items.filter { it.page >= 0 }.maxOfOrNull { it.page } ?: 0
        return m + 1 + (if (dragging != null) 1 else 0)
    }

    private inner class PagesAdapter : RecyclerView.Adapter<PagesAdapter.VH>() {
        inner class VH(val g: GridPage) : RecyclerView.ViewHolder(g)
        override fun getItemCount() = pageCount()
        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH {
            val g = GridPage(this@LauncherActivity, 0, cols, rows, { makeView(it) }, { homeMenu() })
            g.layoutParams = ViewGroup.LayoutParams(MP, MP)
            return VH(g)
        }
        override fun onBindViewHolder(h: VH, pos: Int) { h.g.page = pos; h.g.bind() }
    }

    fun refresh() {
        Store.fixFolders()
        pager.adapter!!.notifyDataSetChanged()
        val n = pageCount()
        if (pager.currentItem >= n) pager.setCurrentItem(n - 1, false)
        dock.bind(); updateDots(); builtRev = Store.rev
    }

    private fun updateDots() {
        dots.removeAllViews()
        val n = pageCount(); if (n < 2) return
        for (i in 0 until n) {
            val v = View(this)
            v.background = round(pal.fg, 4.dp)
            v.alpha = if (i == pager.currentItem) 1f else .35f
            dots.addView(v, LinearLayout.LayoutParams(6.dp, 6.dp).apply { setMargins(3.dp, 0, 3.dp, 0) })
        }
    }

    // ---------- item views ----------
    fun makeView(item: Item): View {
        val f = ItemFrame(this); f.tag = item
        val scale = P.int(this, "icon_size", 100) / 100f
        val labels = P.bool(this, "labels", true) && item.page >= 0
        when (item.type) {
            "app" -> { f.addView(AppTile(this, item.comp!!, pal, scale, labels)); f.setOnClickListener { launch(item.comp!!) } }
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
        Store.items.add(Item("app", f.first, f.second, f.third, comp = comp)); Store.save()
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
        val before = pageCount()
        dragging = item
        v.alpha = .3f
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (v.startDragAndDrop(ClipData.newPlainText("item", item.id), View.DragShadowBuilder(v), item, 0)) {
            dragBar.visibility = View.VISIBLE
            if (pageCount() > before) pager.adapter!!.notifyItemInserted(pageCount() - 1)
            updateDots()
        } else dragging = null
    }

    private fun inV(v: View, x: Float, y: Float): Boolean {
        if (v.visibility != View.VISIBLE) return false
        val a = IntArray(2); val b = IntArray(2)
        v.getLocationInWindow(a); root.getLocationInWindow(b)
        val l = a[0] - b[0]; val t = a[1] - b[1]
        return x >= l && x <= l + v.width && y >= t && y <= t + v.height
    }

    private fun rel(v: View, x: Float, y: Float): PointF {
        val a = IntArray(2); val b = IntArray(2)
        v.getLocationInWindow(a); root.getLocationInWindow(b)
        return PointF(x - (a[0] - b[0]), y - (a[1] - b[1]))
    }

    private fun onMove(x: Float, y: Float) {
        val dir = if (x < 36.dp) -1 else if (x > root.width - 36.dp) 1 else 0
        if (dir != edgeDir) { ui.removeCallbacks(edgeRun); edgeDir = dir; if (dir != 0) ui.postDelayed(edgeRun, 600) }
        val r = inV(zRemove, x, y); val e = inV(zEdit, x, y)
        zRemove.scaleX = if (r) 1.06f else 1f; zRemove.scaleY = zRemove.scaleX
        zEdit.scaleX = if (e) 1.06f else 1f; zEdit.scaleY = zEdit.scaleX
    }

    private fun onDrop(d: Item, x: Float, y: Float) {
        when {
            inV(zRemove, x, y) -> removeItem(d)
            inV(zEdit, x, y) -> editItem(d)
            inV(dock, x, y) -> { val p = rel(dock, x, y); dropTo(d, -1, (p.x / (dock.width / 4f)).toInt(), 0) }
            inV(pager, x, y) -> {
                val p = rel(pager, x, y)
                dropTo(d, pager.currentItem, (p.x / (pager.width / cols.toFloat())).toInt(), (p.y / (pager.height / rows.toFloat())).toInt())
            }
        }
    }

    private fun endDrag() {
        ui.removeCallbacks(edgeRun); edgeDir = 0
        dragging = null
        dragBar.visibility = View.GONE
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
                Store.items.remove(t); Store.items.remove(d); Store.items.add(f); Store.save(); return
            }
        }
        if (Store.free(page, x, y, d.w, d.h, c, r, d.id)) { d.page = page; d.x = x; d.y = y; Store.save() } else toast("No space there")
    }

    private fun removeItem(d: Item) {
        if (d.type == "widget") try { host.deleteAppWidgetId(d.wid) } catch (e: Exception) { }
        Store.items.remove(d); Store.save()
    }

    // ---------- edit dialogs ----------
    private fun editItem(item: Item) {
        val opts = mutableListOf("Resize")
        if (item.type == "folder") opts.add("Rename")
        if (item.type == "app") { opts.add("App info"); opts.add("Uninstall") }
        AlertDialog.Builder(this).setItems(opts.toTypedArray()) { _, i ->
            when (opts[i]) {
                "Resize" -> resizeDialog(item)
                "Rename" -> renameDialog(item)
                "App info" -> appInfo(item.comp!!)
                "Uninstall" -> uninstall(item.comp!!)
            }
        }.show()
    }

    private fun resizeDialog(item: Item) {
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
            val t = AppTile(this, k, pal)
            t.layoutParams = GridLayout.LayoutParams().apply { width = cell; height = (cell * 1.15f).toInt() }
            t.setOnClickListener { launch(k); dlg.dismiss() }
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
        dlg.show()
    }

    // ---------- widgets / menu ----------
    private fun homeMenu() {
        val o = arrayOf("Nothing-style widgets", "System widgets", "Wallpaper", "Launcher settings")
        AlertDialog.Builder(this).setItems(o) { _, i ->
            when (i) {
                0 -> builtinPicker()
                1 -> pickSystemWidget()
                2 -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Wallpaper"))
                3 -> startActivity(Intent(this, SettingsActivity::class.java))
            }
        }.show()
    }

    private fun builtinPicker() {
        AlertDialog.Builder(this).setItems(Widgets.kinds.map { it.second }.toTypedArray()) { _, i ->
            val k = Widgets.kinds[i].first; val (w, h) = Widgets.size(k)
            placeNew(Item("builtin", 0, 0, 0, w, h, kind = k))
        }.show()
    }

    private fun placeNew(item: Item) {
        val f = Store.findFree(item.w, item.h, cols, rows, pager.currentItem)
        if (f == null) { toast("No space left"); return }
        item.page = f.first; item.x = f.second; item.y = f.third
        Store.items.add(item); Store.save(); refresh(); pager.setCurrentItem(f.first, true)
    }

    private fun pickSystemWidget() {
        val list = awm.installedProviders.sortedBy { it.loadLabel(packageManager).lowercase() }
        val names = list.map { it.loadLabel(packageManager) + "  ·  " + it.provider.packageName }
        AlertDialog.Builder(this).setTitle("System widgets").setItems(names.toTypedArray()) { _, i -> bindWidget(list[i]) }.show()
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
        val item = Item("widget", 0, 0, 0, w, h, wid = id)
        val f = Store.findFree(w, h, cols, rows, pager.currentItem)
        if (f == null) { host.deleteAppWidgetId(id); toast("No space left"); return }
        item.page = f.first; item.x = f.second; item.y = f.third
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

// ---------- app drawer / local search ----------
class Drawer(val act: LauncherActivity, val pal: Pal, val listAll: Boolean) : FrameLayout(act) {
    private val input = EditText(act)
    private val rv = RecyclerView(act)
    private val col = LinearLayout(act)
    private var shown: List<AppEntry> = emptyList()

    class VH(val t: AppTile) : RecyclerView.ViewHolder(t)

    private inner class Adp : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = shown.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH {
            val tile = AppTile(act, "", pal)
            tile.layoutParams = RecyclerView.LayoutParams(MP, (resources.displayMetrics.widthPixels / 4 * 1.15f).toInt())
            return VH(tile)
        }
        override fun onBindViewHolder(h: VH, pos: Int) {
            val e = shown[pos]
            h.t.set(e.comp)
            h.t.setOnClickListener { act.launch(e.comp) }
            h.t.setOnLongClickListener { act.appMenu(e.comp, h.t); true }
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

    fun open(focus: Boolean) {
        animate().cancel()
        input.setText("")
        visibility = VISIBLE
        translationY = if (height > 0) height.toFloat() else 2000f
        animate().translationY(0f).setDuration(220).start()
        if (focus) {
            input.requestFocus()
            post { (act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, 0) }
        }
    }

    fun close() {
        if (!isShown) return
        (act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
        input.clearFocus()
        animate().translationY(height.toFloat()).setDuration(180).withEndAction { visibility = GONE }.start()
    }
}
