package com.falah.dotlauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** type: app | folder | builtin | widget.  page -1 = dock. */
class Item(
    var type: String, var page: Int, var x: Int, var y: Int,
    var w: Int = 1, var h: Int = 1,
    var comp: String? = null, var label: String? = null,
    val kids: MutableList<String> = mutableListOf(),
    var kind: String? = null, var wid: Int = -1,
    val id: String = UUID.randomUUID().toString()
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("type", type); put("page", page); put("x", x); put("y", y); put("w", w); put("h", h)
        put("comp", comp ?: ""); put("label", label ?: ""); put("kind", kind ?: ""); put("wid", wid)
        put("kids", JSONArray(kids))
    }

    companion object {
        fun from(o: JSONObject): Item {
            val k = mutableListOf<String>()
            val a = o.optJSONArray("kids")
            if (a != null) for (i in 0 until a.length()) k.add(a.getString(i))
            return Item(
                o.getString("type"), o.getInt("page"), o.getInt("x"), o.getInt("y"), o.optInt("w", 1), o.optInt("h", 1),
                o.optString("comp").ifEmpty { null }, o.optString("label").ifEmpty { null }, k,
                o.optString("kind").ifEmpty { null }, o.optInt("wid", -1), o.getString("id")
            )
        }
    }
}

object Store {
    val items = mutableListOf<Item>()
    var rev = 0
    private lateinit var file: File

    fun init(c: Context) {
        if (::file.isInitialized) return
        file = File(c.filesDir, "layout.json")
        load()
    }

    private fun load() {
        items.clear()
        if (!file.exists()) return
        try {
            val a = JSONObject(file.readText()).getJSONArray("items")
            for (i in 0 until a.length()) items.add(Item.from(a.getJSONObject(i)))
        } catch (e: Exception) { }
    }

    fun save() {
        val a = JSONArray(); items.forEach { a.put(it.toJson()) }
        file.writeText(JSONObject().put("items", a).toString())
        rev++
    }

    fun at(page: Int, x: Int, y: Int, ignore: String? = null) =
        items.firstOrNull { it.page == page && it.id != ignore && x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h }

    fun free(page: Int, x: Int, y: Int, w: Int, h: Int, cols: Int, rows: Int, ignore: String?): Boolean {
        if (x < 0 || y < 0 || x + w > cols || y + h > rows) return false
        for (dx in 0 until w) for (dy in 0 until h) if (at(page, x + dx, y + dy, ignore) != null) return false
        return true
    }

    fun findFree(w: Int, h: Int, cols: Int, rows: Int, from: Int): Triple<Int, Int, Int>? {
        for (pg in from until from + 30) for (y in 0..rows - h) for (x in 0..cols - w)
            if (free(pg, x, y, w, h, cols, rows, null)) return Triple(pg, x, y)
        return null
    }

    private fun pk(comp: String) = ComponentName.unflattenFromString(comp)?.packageName ?: ""

    fun fixFolders() {
        for (f in items.filter { it.type == "folder" }.toList()) {
            if (f.kids.isEmpty()) items.remove(f)
            else if (f.kids.size == 1) {
                items.add(Item("app", f.page, f.x, f.y, comp = f.kids[0]))
                items.remove(f)
            }
        }
    }

    /** Drops uninstalled apps; optionally places every app that is not on the home screen yet. */
    fun sync(c: Context, cols: Int, rows: Int, autoFill: Boolean) {
        val pkgs = Apps.all.map { it.pkg }.toSet()
        items.removeAll { it.type == "app" && pk(it.comp!!) !in pkgs }
        items.filter { it.type == "folder" }.forEach { f -> f.kids.removeAll { pk(it) !in pkgs } }
        fixFolders()
        if (autoFill) {
            val placed = items.flatMap { if (it.type == "app") listOf(it.comp!!) else if (it.type == "folder") it.kids else emptyList() }.map { pk(it) }.toMutableSet()
            for (a in Apps.all) if (a.pkg !in placed) {
                val f = findFree(1, 1, cols, rows, 0) ?: break
                items.add(Item("app", f.first, f.second, f.third, comp = a.comp)); placed.add(a.pkg)
            }
        }
        save()
    }

    fun seed(c: Context, cols: Int, rows: Int) {
        if (items.isNotEmpty() || P.bool(c, "_seeded", false)) return
        P.sp(c).edit().putBoolean("_seeded", true).apply()
        val pm = c.packageManager
        val intents = listOf(
            Intent(Intent.ACTION_DIAL), Intent(Intent.ACTION_SENDTO, Uri.parse("sms:")),
            Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")), Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        )
        var slot = 0
        for (intent in intents) {
            val pkg = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName ?: continue
            val e = Apps.all.firstOrNull { a -> a.pkg == pkg } ?: continue
            if (items.any { it.page == -1 && it.comp == e.comp }) continue
            items.add(Item("app", -1, slot++, 0, comp = e.comp))
        }
        items.add(Item("builtin", 0, 0, 0, 2, 2, kind = "clock_analog"))
        items.add(Item("builtin", 0, 2, 0, 2, 1, kind = "battery"))
        items.add(Item("builtin", 0, 2, 1, 2, 1, kind = "torch"))
        if (!P.bool(c, "drawer_enabled", true)) sync(c, cols, rows, true) else save()
    }

    // ---- backup / restore ----
    fun backup(c: Context): String {
        val o = JSONObject(); o.put("v", 1)
        val a = JSONArray(); items.forEach { a.put(it.toJson()) }; o.put("items", a)
        val pj = JSONObject()
        for ((k, v) in P.sp(c).all) {
            if (k.startsWith("_")) continue
            val e = JSONObject()
            when (v) {
                is Boolean -> { e.put("t", "b"); e.put("v", v) }
                is Int -> { e.put("t", "i"); e.put("v", v) }
                is String -> { e.put("t", "s"); e.put("v", v) }
                is Float -> { e.put("t", "f"); e.put("v", v.toDouble()) }
                is Long -> { e.put("t", "l"); e.put("v", v) }
                else -> continue
            }
            pj.put(k, e)
        }
        o.put("prefs", pj)
        return o.toString(2)
    }

    fun restore(c: Context, s: String): Boolean = try {
        val o = JSONObject(s)
        val a = o.getJSONArray("items")
        val list = (0 until a.length()).map { Item.from(a.getJSONObject(it)) }
        items.clear(); items.addAll(list)
        val ed = P.sp(c).edit()
        val pj = o.optJSONObject("prefs")
        if (pj != null) for (k in pj.keys()) {
            val e = pj.getJSONObject(k)
            when (e.getString("t")) {
                "b" -> ed.putBoolean(k, e.getBoolean("v"))
                "i" -> ed.putInt(k, e.getInt("v"))
                "s" -> ed.putString(k, e.getString("v"))
                "f" -> ed.putFloat(k, e.getDouble("v").toFloat())
                "l" -> ed.putLong(k, e.getLong("v"))
            }
        }
        ed.putBoolean("_seeded", true).apply()
        save()
        true
    } catch (e: Exception) { false }

    fun reset(c: Context) {
        items.clear()
        P.sp(c).edit().putBoolean("_seeded", false).apply()
        save()
    }
}
