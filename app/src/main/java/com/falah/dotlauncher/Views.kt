package com.falah.dotlauncher

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.*
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.view.animation.OvershootInterpolator
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.ceil

// ---------- grid + item frame ----------

class ItemFrame(c: Context) : FrameLayout(c) {
    var onLong: (() -> Unit)? = null
    private val h = Handler(Looper.getMainLooper())
    private var sx = 0f
    private var sy = 0f
    private var fired = false
    private val slop = ViewConfiguration.get(c).scaledTouchSlop
    private val r = Runnable { fired = true; onLong?.invoke() }

    private fun press(down: Boolean) {
        val v = getChildAt(0) ?: return
        if (down) v.animate().scaleX(.92f).scaleY(.92f).setDuration(100).start()
        else v.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(2.4f)).start()
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { sx = e.x; sy = e.y; fired = false; press(true); h.postDelayed(r, ViewConfiguration.getLongPressTimeout().toLong()) }
            MotionEvent.ACTION_MOVE -> if (abs(e.x - sx) > slop || abs(e.y - sy) > slop) h.removeCallbacks(r)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { h.removeCallbacks(r); press(false) }
        }
        return fired
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { h.removeCallbacks(r); press(false) }
        return super.onTouchEvent(e) || fired
    }
}

class GridPage(c: Context, var page: Int, val cols: Int, val rows: Int, val build: (Item) -> View, val onEmptyLong: () -> Unit, val onEmptyClick: () -> Unit) : ViewGroup(c) {
    private val prev = HashMap<String, Rect>()
    private var lastPage = Int.MIN_VALUE

    init {
        setOnLongClickListener { onEmptyLong(); true }
        setOnClickListener { onEmptyClick() }
    }

    fun bind() {
        if (page != lastPage) { prev.clear(); lastPage = page }
        removeAllViews()
        Store.items.filter { it.page == page }.toList().forEach { addView(build(it)) }
    }

    override fun onMeasure(wm: Int, hm: Int) {
        val w = MeasureSpec.getSize(wm); val h = MeasureSpec.getSize(hm)
        setMeasuredDimension(w, h)
        val cw = w / cols; val ch = h / rows
        for (i in 0 until childCount) {
            val v = getChildAt(i); val item = v.tag as Item
            v.measure(MeasureSpec.makeMeasureSpec(item.w * cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(item.h * ch, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (r - l == 0 || b - t == 0) return
        val cw = (r - l) / cols; val ch = (b - t) / rows
        var idx = 0
        val present = HashSet<String>()
        for (i in 0 until childCount) {
            val v = getChildAt(i); val item = v.tag as Item
            val nl = item.x * cw; val nt = item.y * ch; val nr = (item.x + item.w) * cw; val nb = (item.y + item.h) * ch
            v.layout(nl, nt, nr, nb)
            present.add(item.id)
            val old = prev[item.id]
            if (old == null) {
                if (Anim.entry || item.id in Anim.fresh) pop(v, idx++)
            } else if (old.left != nl || old.top != nt || old.width() != nr - nl || old.height() != nb - nt) {
                morph(v, old, nl, nt, nr, nb)
            }
            prev[item.id] = Rect(nl, nt, nr, nb)
        }
        prev.keys.retainAll(present)
    }

    private fun pop(v: View, i: Int) {
        v.scaleX = .5f; v.scaleY = .5f; v.alpha = 0f
        v.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(i * 28L).setDuration(420).setInterpolator(OvershootInterpolator(1.4f)).start()
    }

    private fun morph(v: View, old: Rect, nl: Int, nt: Int, nr: Int, nb: Int) {
        if (old.width() <= 0 || old.height() <= 0) return
        v.pivotX = 0f; v.pivotY = 0f
        v.translationX = (old.left - nl).toFloat(); v.translationY = (old.top - nt).toFloat()
        v.scaleX = old.width().toFloat() / (nr - nl); v.scaleY = old.height().toFloat() / (nb - nt)
        v.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(340).setInterpolator(OvershootInterpolator(0.9f)).start()
    }
}

// ---------- app + folder tiles ----------

class AppTile(c: Context, var comp: String, val pal: Pal, val scale: Float = 1f, val showLabel: Boolean = true, val big: Boolean = false) : View(c) {
    private var bmp: Bitmap? = null
    private var label = Apps.label(c, comp)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)

    init { tp.textAlign = Paint.Align.CENTER; tp.color = pal.fg; bg.color = pal.tile }

    fun set(newComp: String) { comp = newComp; label = Apps.label(context, comp); bmp = null; invalidate() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { bmp = null }

    override fun onDraw(cv: Canvas) {
        val w = width; val h = height
        if (w == 0 || h == 0) return
        tp.textSize = 12f * resources.displayMetrics.density
        val labelH = if (showLabel) tp.textSize * 1.7f else 0f
        val ico: Int
        val top: Float
        if (big) {
            val pad = 4.dp.toFloat()
            val rad = min(w, h) * 0.2f
            cv.drawRoundRect(pad, pad, w - pad, h - pad, rad, rad, bg)
            ico = (min(w * 0.5f, (h - labelH) * 0.62f) * scale).toInt().coerceAtLeast(16)
            top = max(pad, (h - labelH - ico) / 2f)
        } else {
            ico = min(min(w * 0.82f, (h - labelH) * 0.92f) * scale, w.toFloat()).toInt().coerceAtLeast(16)
            top = max(0f, (h - labelH - ico) / 2f)
        }
        var b = bmp
        if (b == null || b.width != ico) { b = Icons.get(context, comp, ico, pal); bmp = b }
        cv.drawBitmap(b, (w - ico) / 2f, top, null)
        if (showLabel) {
            val t = TextUtils.ellipsize(label, tp, w - 8f, TextUtils.TruncateAt.END).toString()
            cv.drawText(t, w / 2f, top + ico + tp.textSize * 1.2f, tp)
        }
    }
}

class FolderTile(c: Context, val item: Item, val pal: Pal, val onLaunch: (String) -> Unit, val onOpen: () -> Unit) : View(c) {
    private val rects = mutableListOf<Pair<RectF, String>>()
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var lx = 0f
    private var ly = 0f

    init {
        tp.textAlign = Paint.Align.CENTER; tp.color = pal.fg
        setOnClickListener {
            val hit = rects.firstOrNull { it.first.contains(lx, ly) }
            if (hit != null) onLaunch(hit.second) else onOpen()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { lx = e.x; ly = e.y }
        return super.onTouchEvent(e)
    }

    override fun onDraw(cv: Canvas) {
        rects.clear()
        val w = width.toFloat(); val h = height.toFloat()
        if (w == 0f) return
        bg.color = pal.tile
        tp.textSize = 12f * resources.displayMetrics.density
        if (item.w == 1 && item.h == 1) {
            val scale = P.int(context, "icon_size", 100) / 100f
            val labelH = if (P.bool(context, "labels", true)) tp.textSize * 1.7f else 0f
            val d = min(min(w * 0.82f, (h - labelH) * 0.92f) * scale, w)
            val top = max(0f, (h - labelH - d) / 2f)
            cv.drawCircle(w / 2, top + d / 2, d / 2, bg)
            val m = d * 0.14f; val cell = (d - 2 * m) / 2
            item.kids.take(4).forEachIndexed { i, k ->
                val s = (cell * 0.85f).toInt().coerceAtLeast(8)
                val x = w / 2 - d / 2 + m + (i % 2) * cell + (cell - s) / 2
                val y = top + m + (i / 2) * cell + (cell - s) / 2
                cv.drawBitmap(Icons.get(context, k, s, pal), x, y, null)
            }
            if (labelH > 0) {
                val t = TextUtils.ellipsize(item.label ?: "Folder", tp, w - 8f, TextUtils.TruncateAt.END).toString()
                cv.drawText(t, w / 2, top + d + tp.textSize * 1.2f, tp)
            }
        } else {
            val pad = 4.dp.toFloat()
            val rad = min(w, h) * 0.2f
            cv.drawRoundRect(pad, pad, w - pad, h - pad, rad, rad, bg)
            val inner = 8.dp.toFloat()
            val bw = w - 2 * pad - 2 * inner; val bh = h - 2 * pad - 2 * inner
            val n = item.kids.size.coerceIn(1, 12)
            var best = 1; var bestS = 0f
            for (c in 1..4) {
                val r = ceil(n / c.toFloat()).toInt()
                if (r > 4) continue
                val sz = min(bw / c, bh / r)
                if (sz > bestS + 0.5f) { bestS = sz; best = c }
            }
            val cols = best; val rows = ceil(n / best.toFloat()).toInt()
            val cell = min(bw / cols, bh / rows)
            val ox = pad + inner + (bw - cell * cols) / 2; val oy = pad + inner + (bh - cell * rows) / 2
            val s = (cell * 0.8f).toInt().coerceAtLeast(8)
            item.kids.take(cols * rows).forEachIndexed { i, k ->
                val x = ox + (i % cols) * cell; val y = oy + (i / cols) * cell
                cv.drawBitmap(Icons.get(context, k, s, pal), x + (cell - s) / 2, y + (cell - s) / 2, null)
                rects.add(RectF(x, y, x + cell, y + cell) to k)
            }
        }
    }
}

// ---------- dot-matrix text ----------

object Dot {
    private val g = mapOf(
        '0' to "01110,10001,10011,10101,11001,10001,01110",
        '1' to "00100,01100,00100,00100,00100,00100,01110",
        '2' to "01110,10001,00001,00010,00100,01000,11111",
        '3' to "11110,00001,00001,01110,00001,00001,11110",
        '4' to "00010,00110,01010,10010,11111,00010,00010",
        '5' to "11111,10000,11110,00001,00001,10001,01110",
        '6' to "00110,01000,10000,11110,10001,10001,01110",
        '7' to "11111,00001,00010,00100,01000,01000,01000",
        '8' to "01110,10001,10001,01110,10001,10001,01110",
        '9' to "01110,10001,10001,01111,00001,00010,01100",
        ':' to "0,0,1,0,1,0,0",
        '%' to "11001,11010,00010,00100,01000,01011,10011"
    )

    private fun rows(ch: Char) = (g[ch] ?: g['0']!!).split(",")

    fun fit(cv: Canvas, s: String, box: RectF, p: Paint, left: Boolean = false) {
        val glyphs = s.map { rows(it) }
        val units = glyphs.sumOf { it[0].length + 1 } - 1
        val u = min(box.width() / units, box.height() / 7f)
        var x = if (left) box.left else box.centerX() - units * u / 2
        val y = box.centerY() - 3.5f * u
        for (gl in glyphs) {
            for (r in 0 until 7) for (c in 0 until gl[0].length) if (gl[r][c] == '1') cv.drawCircle(x + c * u + u / 2, y + r * u + u / 2, u * 0.4f, p)
            x += (gl[0].length + 1) * u
        }
    }
}

// ---------- built-in (Nothing-style) widgets ----------

abstract class WBase(c: Context, val pal: Pal, val pill: Boolean = false) : View(c) {
    protected val bgP = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    protected open fun fill() = pal.tile
    protected fun onColor(bg: Int) = if (Color.luminance(bg) > 0.5f) Color.BLACK else Color.WHITE

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val m = 4.dp.toFloat()
        bgP.color = fill()
        val r = if (pill) (min(w, h) - 2 * m) / 2 else min(w, h) * 0.2f
        cv.drawRoundRect(m, m, w - m, h - m, r, r, bgP)
        content(cv, w, h)
    }

    protected abstract fun content(cv: Canvas, w: Float, h: Float)

    protected fun text(cv: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align) {
        tp.textSize = size; tp.color = color; tp.textAlign = align; cv.drawText(s, x, y, tp)
    }
}

class AnalogClock(c: Context, val pal: Pal) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val cx = w / 2; val cy = h / 2
        val r = min(w, h) / 2 - 4.dp
        p.style = Paint.Style.FILL; p.color = pal.tile; cv.drawCircle(cx, cy, r, p)
        val cal = Calendar.getInstance()
        val s = cal.get(Calendar.SECOND) + cal.get(Calendar.MILLISECOND) / 1000f
        val mi = cal.get(Calendar.MINUTE) + s / 60f
        val hr = (cal.get(Calendar.HOUR) % 12) + mi / 60f
        p.strokeCap = Paint.Cap.ROUND; p.color = pal.fg
        for (i in 0 until 60) {
            val a = Math.toRadians(i * 6.0 - 90).toFloat()
            val major = i % 5 == 0
            val l = if (major) r * 0.1f else r * 0.045f
            p.strokeWidth = if (major) r * 0.03f else r * 0.012f
            cv.drawLine(cx + cos(a) * (r * 0.92f - l), cy + sin(a) * (r * 0.92f - l), cx + cos(a) * r * 0.92f, cy + sin(a) * r * 0.92f, p)
        }
        hand(cv, cx, cy, hr * 30f, r * 0.5f, r * 0.07f, pal.fg)
        hand(cv, cx, cy, mi * 6f, r * 0.75f, r * 0.045f, pal.fg)
        hand(cv, cx, cy, s * 6f, r * 0.85f, r * 0.02f, pal.accent)
        p.color = pal.accent; cv.drawCircle(cx, cy, r * 0.045f, p)
        postInvalidateDelayed(33)
    }

    private fun hand(cv: Canvas, cx: Float, cy: Float, deg: Float, len: Float, wd: Float, col: Int) {
        p.color = col; p.strokeWidth = wd
        val a = Math.toRadians(deg - 90.0).toFloat()
        cv.drawLine(cx, cy, cx + cos(a) * len, cy + sin(a) * len, p)
    }
}

class DotClock(c: Context, pal: Pal) : WBase(c, pal) {
    override fun content(cv: Canvas, w: Float, h: Float) {
        val now = Date()
        val t = SimpleDateFormat(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", Locale.getDefault()).format(now)
        val d = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(now).uppercase()
        val m = 16.dp.toFloat()
        p.color = pal.fg
        Dot.fit(cv, t, RectF(m, h * 0.14f, w - m, h * 0.68f), p)
        text(cv, d, w / 2, h * 0.86f, min(h * 0.1f, 13.dp.toFloat()), pal.sub, Paint.Align.CENTER)
        postInvalidateDelayed(1000)
    }
}

class BatteryTile(c: Context, pal: Pal) : WBase(c, pal) {
    override fun content(cv: Canvas, w: Float, h: Float) {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val lvl = if (i == null) 0 else i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / max(1, i.getIntExtra(BatteryManager.EXTRA_SCALE, 100))
        val st = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val chg = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val m = 16.dp.toFloat()
        text(cv, if (chg) "CHARGING" else "BATTERY", m, h * 0.22f, min(h * 0.1f, 12.dp.toFloat()), pal.sub, Paint.Align.LEFT)
        p.color = pal.fg
        Dot.fit(cv, "$lvl%", RectF(m, h * 0.28f, w - m, h * 0.62f), p, true)
        val n = 20; val step = (w - 2 * m) / n; val rad = min(step * 0.32f, h * 0.05f)
        for (k in 0 until n) {
            p.color = if (k < lvl * n / 100) (if (lvl <= 15 && !chg) pal.accent else pal.fg) else pal.sub
            cv.drawCircle(m + step * k + step / 2, h * 0.8f, rad, p)
        }
        postInvalidateDelayed(15000)
    }
}

class RotateTile(c: Context, pal: Pal) : WBase(c, pal, true) {
    init {
        setOnClickListener {
            try {
                if (Settings.System.canWrite(context)) {
                    val cur = Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1)
                    Settings.System.putInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1 - cur)
                    invalidate()
                } else {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            } catch (e: Exception) { }
        }
    }

    override fun content(cv: Canvas, w: Float, h: Float) {
        val on = Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 1
        val col = if (on) pal.fg else pal.sub
        val s = min(w, h) * 0.3f
        val cx = w / 2; val cy = h * 0.42f; val r = s * 0.5f
        p.style = Paint.Style.STROKE; p.strokeWidth = s * 0.12f; p.strokeCap = Paint.Cap.ROUND; p.color = col
        val rect = RectF(cx - r, cy - r, cx + r, cy + r)
        cv.drawArc(rect, 20f, 140f, false, p); cv.drawArc(rect, 200f, 140f, false, p)
        p.style = Paint.Style.FILL
        text(cv, "Auto-rotate", w / 2, h * 0.78f, min(h * 0.11f, 12.dp.toFloat()), col, Paint.Align.CENTER)
    }
}

class DateTile(c: Context, pal: Pal) : WBase(c, pal) {
    override fun content(cv: Canvas, w: Float, h: Float) {
        val now = Date(); val m = 16.dp.toFloat()
        val day = SimpleDateFormat("d", Locale.getDefault()).format(now)
        val wk = SimpleDateFormat("EEEE", Locale.getDefault()).format(now).uppercase()
        val mon = SimpleDateFormat("MMM yyyy", Locale.getDefault()).format(now).uppercase()
        p.color = pal.fg
        if (w >= h * 1.5f) {
            Dot.fit(cv, day, RectF(m, h * 0.18f, w * 0.42f, h * 0.82f), p, true)
            text(cv, wk, w * 0.48f, h * 0.48f, min(h * 0.14f, 15.dp.toFloat()), pal.fg, Paint.Align.LEFT)
            text(cv, mon, w * 0.48f, h * 0.68f, min(h * 0.12f, 13.dp.toFloat()), pal.sub, Paint.Align.LEFT)
        } else {
            Dot.fit(cv, day, RectF(m, h * 0.14f, w - m, h * 0.58f), p)
            text(cv, wk, w / 2, h * 0.76f, min(h * 0.1f, 14.dp.toFloat()), pal.fg, Paint.Align.CENTER)
            text(cv, mon, w / 2, h * 0.9f, min(h * 0.08f, 12.dp.toFloat()), pal.sub, Paint.Align.CENTER)
        }
        postInvalidateDelayed(60000)
    }
}

class StatTile(c: Context, pal: Pal, val kind: String) : WBase(c, pal) {
    override fun content(cv: Canvas, w: Float, h: Float) {
        val total: Long
        val used: Long
        val title: String
        if (kind == "storage") {
            val s = StatFs(Environment.getDataDirectory().path)
            total = s.totalBytes; used = total - s.availableBytes; title = "STORAGE"
        } else {
            val mi = ActivityManager.MemoryInfo()
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
            total = mi.totalMem; used = total - mi.availMem; title = "MEMORY"
        }
        val pct = (used * 100 / max(1L, total)).toInt()
        val m = 16.dp.toFloat()
        val sz = min(h * 0.1f, 12.dp.toFloat())
        text(cv, title, m, h * 0.22f, sz, pal.sub, Paint.Align.LEFT)
        text(cv, String.format(Locale.US, "%.1f / %.0f GB", used / 1e9, total / 1e9), w - m, h * 0.22f, sz, pal.sub, Paint.Align.RIGHT)
        p.color = pal.fg
        Dot.fit(cv, "$pct%", RectF(m, h * 0.28f, w - m, h * 0.62f), p, true)
        val n = 20; val step = (w - 2 * m) / n; val rad = min(step * 0.32f, h * 0.05f)
        for (k in 0 until n) {
            p.color = if (k < pct * n / 100) (if (pct >= 90) pal.accent else pal.fg) else pal.sub
            cv.drawCircle(m + step * k + step / 2, h * 0.8f, rad, p)
        }
        postInvalidateDelayed(10000)
    }
}

object Widgets {
    val kinds = listOf(
        "clock_analog" to "Analog clock", "clock_dot" to "Dot clock", "date" to "Date",
        "battery" to "Battery", "storage" to "Storage", "ram" to "Memory", "rotate" to "Auto-rotate"
    )

    fun size(k: String): Pair<Int, Int> = when (k) {
        "clock_analog" -> 2 to 2
        "clock_dot", "battery", "date", "storage", "ram" -> 2 to 1
        else -> 1 to 1
    }

    fun create(c: Context, k: String, pal: Pal): View = when (k) {
        "clock_analog" -> AnalogClock(c, pal)
        "clock_dot" -> DotClock(c, pal)
        "battery" -> BatteryTile(c, pal)
        "storage", "ram" -> StatTile(c, pal, k)
        "rotate" -> RotateTile(c, pal)
        else -> DateTile(c, pal)
    }
}
