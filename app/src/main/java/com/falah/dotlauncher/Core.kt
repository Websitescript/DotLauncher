package com.falah.dotlauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.*
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.LruCache
import androidx.preference.PreferenceManager
import kotlin.math.abs

val Int.dp: Int get() = (this * Resources.getSystem().displayMetrics.density).toInt()

fun round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = r.toFloat() }

object P {
    fun sp(c: Context) = PreferenceManager.getDefaultSharedPreferences(c)
    fun str(c: Context, k: String, d: String) = sp(c).getString(k, d) ?: d
    fun bool(c: Context, k: String, d: Boolean) = sp(c).getBoolean(k, d)
    fun int(c: Context, k: String, d: Int) = try { sp(c).getInt(k, d) } catch (e: Exception) { d }
    fun cols(c: Context) = str(c, "cols", "4").toInt()
    fun rows(c: Context) = str(c, "rows", "6").toInt()
}

class Pal(val dark: Boolean, val tile: Int, val fg: Int, val sub: Int, val accent: Int, val scrim: Int)

object T {
    fun get(c: Context): Pal {
        val theme = P.str(c, "theme", "red")
        val sys = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = when (theme) {
            "white" -> false
            "black" -> true
            else -> when (P.str(c, "mode", "system")) { "light" -> false; "dark" -> true; else -> sys }
        }
        val accent = when (theme) {
            "white" -> Color.parseColor("#111111")
            "black" -> Color.WHITE
            else -> Color.parseColor("#D71921")
        }
        return if (dark) Pal(true, Color.parseColor(if (theme == "black") "#000000" else "#1B1B1B"), Color.WHITE, Color.parseColor("#9A9A9A"), accent, Color.parseColor("#EE000000"))
        else Pal(false, Color.parseColor("#F2F2F2"), Color.parseColor("#111111"), Color.parseColor("#6B6B6B"), accent, Color.parseColor("#F2FFFFFF"))
    }
}

class AppEntry(val comp: String, val pkg: String, val label: String)

object Apps {
    var all: List<AppEntry> = emptyList()
    private var map: Map<String, AppEntry> = emptyMap()
    private val extra = HashMap<String, String>()

    fun load(c: Context) {
        val pm = c.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        all = pm.queryIntentActivities(i, 0)
            .filter { it.activityInfo.packageName != c.packageName }
            .map { AppEntry(ComponentName(it.activityInfo.packageName, it.activityInfo.name).flattenToString(), it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .sortedBy { it.label.lowercase() }
        map = all.associateBy { it.comp }
    }

    fun label(c: Context, comp: String): String {
        map[comp]?.let { return it.label }
        return extra.getOrPut(comp) {
            try { c.packageManager.getActivityInfo(ComponentName.unflattenFromString(comp)!!, 0).loadLabel(c.packageManager).toString() } catch (e: Exception) { "" }
        }
    }
}

object Icons {
    private val cache = LruCache<String, Bitmap>(300)
    fun clear() = cache.evictAll()

    fun get(c: Context, comp: String, size: Int, pal: Pal): Bitmap {
        val style = P.str(c, "icon_style", "mono")
        val plate = P.bool(c, "icon_plate", true)
        val key = "$comp|$size|$style|$plate|${pal.tile}|${pal.fg}"
        cache.get(key)?.let { return it }
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val d = load(c, comp)
        if (d != null) {
            val g = if (style == "mono") glyph(d, (if (plate) size * 0.62f else size * 0.84f).toInt().coerceAtLeast(8)) else null
            if (g != null) {
                if (plate) { val p = Paint(Paint.ANTI_ALIAS_FLAG); p.color = pal.tile; cv.drawCircle(size / 2f, size / 2f, size / 2f, p) }
                val gp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                gp.colorFilter = PorterDuffColorFilter(pal.fg, PorterDuff.Mode.SRC_IN)
                cv.drawBitmap(g, (size - g.width) / 2f, (size - g.height) / 2f, gp)
            } else {
                d.setBounds(0, 0, size, size); d.draw(cv)
            }
        }
        cache.put(key, bmp)
        return bmp
    }

    private fun load(c: Context, comp: String): Drawable? = try {
        c.packageManager.getActivityIcon(ComponentName.unflattenFromString(comp)!!)
    } catch (e: Exception) { null }

    private fun lum(c: Int) = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f

    /** Returns an alpha-mask bitmap (white glyph) or null when no clean glyph can be derived. */
    private fun glyph(d: Drawable, s: Int): Bitmap? {
        val bm = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bm)
        val o = (s * 0.235f).toInt()
        if (d is AdaptiveIconDrawable) {
            if (Build.VERSION.SDK_INT >= 33) {
                val m = d.monochrome
                if (m != null) { m.setBounds(-o, -o, s + o, s + o); m.draw(cv); return bm }
            }
            d.setBounds(-o, -o, s + o, s + o)
        } else d.setBounds(0, 0, s, s)
        d.draw(cv)
        val px = IntArray(s * s)
        bm.getPixels(px, 0, s, 0, 0, s, s)
        val hist = IntArray(8)
        var opaque = 0
        for (c in px) if (Color.alpha(c) > 200) { hist[(lum(c) * 7.99f).toInt()]++; opaque++ }
        if (opaque < s * s / 5) return null
        val bi = hist.indices.maxByOrNull { hist[it] } ?: return null
        if (hist[bi] < opaque * 0.35f) return null
        val bg = (bi + 0.5f) / 8f
        for (i in px.indices) {
            val c = px[i]
            val a = Color.alpha(c) / 255f
            val k = (abs(lum(c) - bg) * 3f).coerceIn(0f, 1f)
            px[i] = ((a * k * 255).toInt() shl 24) or 0x00FFFFFF
        }
        bm.setPixels(px, 0, s, 0, 0, s, s)
        return bm
    }
}
