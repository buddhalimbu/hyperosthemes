package com.limbu.nexaos

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import org.json.JSONArray
import java.util.Calendar
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** An app, or one of its icons. [cls] may be empty when only the package is known. */
data class IconKey(val pkg: String, val cls: String = "")

object Icons {
    private const val S = 192
    private class Meta(val id: String, val label: String, val hue: String)

    private val byPkg = HashMap<String, Meta>()
    private val byCls = HashMap<String, Meta>()
    private val sym = HashMap<String, Bitmap?>()
    private val uiCache = HashMap<String, Bitmap?>()
    private val tiles = LruCache<String, Bitmap>(220)
    private val clears = LruCache<String, Pair<Bitmap, Boolean>>(220)
    private var ready = false

    /** Pictures drawn for the Layered Glass set, by symbol id. */
    private val AI = mapOf(
        "phone" to "phone", "messages" to "messages", "camera" to "camera", "gallery" to "gallery", "photos" to "gallery",
        "calendar" to "calendar", "clock" to "clock", "weather" to "weather", "settings" to "settings", "files" to "files",
        "notes" to "notes", "music" to "music", "video" to "video", "maps" to "maps", "security" to "security",
        "browser" to "browser", "chrome" to "browser", "themes" to "themes",
    )
    private val TILE_IDS = setOf("calendar", "camera", "chrome", "clock", "files", "gallery", "island", "maps", "messages", "music",
        "notes", "phone", "security", "settings", "tasks", "themes", "tiktok", "video", "weather", "whatsapp")

    private val HUE = mapOf(
        "B" to (0xFF63B7FF to 0xFF1663E8), "G" to (0xFF78F08E to 0xFF16B944), "O" to (0xFFFFB35C to 0xFFF2541B),
        "P" to (0xFFFF8AD0 to 0xFFF0358F), "V" to (0xFFB59BFF to 0xFF6A3CFF), "R" to (0xFFFF7A66 to 0xFFE8203E),
        "T" to (0xFF6FEFFF to 0xFF0A8FB0), "Y" to (0xFFFFE07A to 0xFFFFA800), "W" to (0xFF9AA6BC to 0xFF56617A),
    )

    @Synchronized
    fun init(c: Context) {
        if (ready) return
        ready = true
        try {
            val a = JSONArray(c.assets.open("icons.json").use { it.readBytes().decodeToString() })
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val m = Meta(o.getString("id"), o.getString("label"), o.getString("hue"))
                val p = o.getJSONArray("pkgs")
                for (j in 0 until p.length()) {
                    val s = p.getString(j)
                    if (s.substringAfterLast('.').firstOrNull()?.isUpperCase() == true && s.count { it == '.' } > 2) byCls[s] = m
                    byPkg.putIfAbsent(s, m)
                }
            }
        } catch (_: Exception) {
        }
        // System apps whose package differs between phones.
        fun same(pkg: String, id: String) { byPkg.values.firstOrNull { it.id == id }?.let { byPkg[pkg] = it } }
        same("com.google.android.deskclock", "clock"); same("com.android.deskclock", "clock")
        same("com.google.android.calendar", "calendar"); same("com.android.calendar", "calendar"); same("com.xiaomi.calendar", "calendar")
        same("com.android.settings", "settings"); same("com.android.camera2", "camera"); same("com.miui.gallery", "gallery")
        same("com.android.gallery3d", "gallery"); same("com.android.documentsui", "files"); same("com.google.android.documentsui", "files")
        same("com.mi.android.globalFileexplorer", "files"); same("com.android.fileexplorer", "files")
        same("com.android.chrome", "chrome"); same("org.chromium.webview_shell", "browser")
    }

    private fun meta(k: IconKey): Meta? = byCls[k.cls] ?: byPkg[k.pkg]
    fun idOf(k: IconKey): String? = meta(k)?.id

    fun clear() {
        tiles.evictAll()
        clears.evictAll()
    }

    fun ui(c: Context, n: String): Bitmap? = uiCache.getOrPut(n) { Look.asset(c, "ui/$n.webp") }
    private fun symbol(c: Context, id: String): Bitmap? = sym.getOrPut(id) { Look.asset(c, "sym/$id.webp") }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private fun day() = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)

    /** A square-with-round-corners icon for the colour styles. */
    fun tile(c: Context, k: IconKey, look: Look): Bitmap {
        init(c)
        val m = meta(k)
        val layered = look.icons == ICONS_LAYERED
        val dark = look.dark && !layered
        val live = if (m?.id == "calendar") day() else 0
        val key = "${k.pkg}/${k.cls} ${look.icons} $dark $live"
        tiles.get(key)?.let { return it }
        val out = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888)
        val g = Canvas(out)
        val ai = if (layered && m != null) AI[m.id] else null
        when {
            ai != null -> Look.asset(c, "ai/$ai.webp")?.let { rounded(g, it) }
            m != null && m.id == "calendar" -> calendar(g, dark)
            m != null && m.id in TILE_IDS -> Look.asset(c, "tile/${m.id}_${if (dark) "dark" else "colour"}.webp")?.let { rounded(g, it) }
            m != null && symbol(c, m.id) != null -> made(g, symbol(c, m.id)!!, m.hue, dark)
            else -> own(c, g, k, dark)
        }
        gloss(g, layered)
        tiles.put(key, out)
        return out
    }

    private fun rounded(g: Canvas, b: Bitmap) {
        p.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        g.drawRoundRect(0f, 0f, S.toFloat(), S.toFloat(), S * .25f, S * .25f, p)
        p.shader = null
    }

    private fun base(g: Canvas, a: Int, b: Int) {
        p.shader = LinearGradient(0f, 0f, 0f, S.toFloat(), a, b, Shader.TileMode.CLAMP)
        p.color = Color.WHITE
        g.drawRoundRect(0f, 0f, S.toFloat(), S.toFloat(), S * .25f, S * .25f, p)
        p.shader = null
    }

    private fun made(g: Canvas, s: Bitmap, hue: String, dark: Boolean) {
        val (a, b) = HUE[hue] ?: HUE["B"]!!
        if (dark) base(g, 0xFF2A2D36.toInt(), 0xFF0D0E13.toInt()) else base(g, a.toInt(), b.toInt())
        // colour the white symbol with a gradient
        val q = S * .80f
        val o = (S - q) / 2
        val n = g.saveLayer(null, null)
        g.drawBitmap(s, null, RectF(o, o, o + q, o + q), p)
        p.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
        p.shader = LinearGradient(0f, o, 0f, o + q, if (dark) a.toInt() else Color.WHITE, if (dark) b.toInt() else 0xFFEAF1FF.toInt(), Shader.TileMode.CLAMP)
        g.drawRect(0f, 0f, S.toFloat(), S.toFloat(), p)
        p.shader = null
        p.xfermode = null
        g.restoreToCount(n)
    }

    private fun calendar(g: Canvas, dark: Boolean) {
        val c = Calendar.getInstance()
        if (dark) base(g, 0xFF2A2D36.toInt(), 0xFF0D0E13.toInt()) else base(g, Color.WHITE, 0xFFEEF1F6.toInt())
        val n = g.save()
        val path = android.graphics.Path().apply { addRoundRect(0f, 0f, S.toFloat(), S.toFloat(), S * .25f, S * .25f, android.graphics.Path.Direction.CW) }
        g.clipPath(path)
        p.color = 0xFFFF5D52.toInt()
        g.drawRect(0f, 0f, S.toFloat(), S * .29f, p)
        g.restoreToCount(n)
        p.typeface = Fonts.bold
        p.textAlign = Paint.Align.CENTER
        p.color = Color.WHITE
        p.textSize = S * .15f
        g.drawText((c.getDisplayName(Calendar.DAY_OF_WEEK, Calendar.SHORT, Locale.ENGLISH) ?: "").uppercase(), S / 2f, S * .205f, p)
        p.color = if (dark) Color.WHITE else 0xFF1E212C.toInt()
        p.textSize = S * .50f
        g.drawText("${c.get(Calendar.DAY_OF_MONTH)}", S / 2f, S * .82f, p)
        p.textAlign = Paint.Align.LEFT
    }

    /** Apps without a themed symbol keep their own icon, in the same rounded shape. */
    private fun own(c: Context, g: Canvas, k: IconKey, dark: Boolean) {
        val d = load(c, k) ?: return base(g, 0xFF9AA6BC.toInt(), 0xFF56617A.toInt())
        if (d is AdaptiveIconDrawable) {
            val b = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888)
            val x = Canvas(b)
            // The visible part of an adaptive icon is the middle two thirds.
            val e = S / 4
            for (l in listOf(d.background, d.foreground)) {
                l ?: continue
                l.setBounds(-e, -e, S + e, S + e)
                l.draw(x)
            }
            rounded(g, b)
        } else {
            if (dark) base(g, 0xFF2A2D36.toInt(), 0xFF0D0E13.toInt()) else base(g, Color.WHITE, 0xFFE9EDF5.toInt())
            val q = (S * .15f).toInt()
            d.setBounds(q, q, S - q, S - q)
            d.draw(g)
        }
    }

    /** A soft light edge, brighter for the glass set. */
    private fun gloss(g: Canvas, layered: Boolean) {
        if (layered) {
            p.color = Color.WHITE
            p.shader = LinearGradient(0f, 0f, 0f, S.toFloat(), intArrayOf(0x40FFFFFF, 0x0AFFFFFF, 0x00FFFFFF, 0x2EFFFFFF), floatArrayOf(0f, .34f, .7f, 1f), Shader.TileMode.CLAMP)
            g.drawRoundRect(0f, 0f, S.toFloat(), S.toFloat(), S * .25f, S * .25f, p)
            p.shader = null
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2.4f
        p.shader = LinearGradient(0f, 0f, 0f, S.toFloat(), intArrayOf(if (layered) 0xB3FFFFFF.toInt() else 0x66FFFFFF, 0x14FFFFFF, if (layered) 0x73FFFFFF else 0x33FFFFFF),
            floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
        g.drawRoundRect(1.4f, 1.4f, S - 1.4f, S - 1.4f, S * .245f, S * .245f, p)
        p.shader = null
        p.style = Paint.Style.FILL
    }

    /** For clear glass icons: a symbol to tint (true), or the app's own icon without colour (false). */
    fun clear(c: Context, k: IconKey): Pair<Bitmap, Boolean> {
        init(c)
        val key = "${k.pkg}/${k.cls}"
        clears.get(key)?.let { return it }
        val m = meta(k)
        val s = m?.let { symbol(c, it.id) }
        val r: Pair<Bitmap, Boolean> = if (s != null) s to true else {
            val d = load(c, k)
            val b = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888)
            val x = Canvas(b)
            val mono = if (Build.VERSION.SDK_INT >= 33 && d is AdaptiveIconDrawable) d.monochrome else null
            if (mono != null) {
                val e = S / 5
                mono.setBounds(-e, -e, S + e, S + e)
                mono.setTint(Color.WHITE)
                mono.draw(x)
                b to true
            } else {
                val n = x.saveLayer(null, Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(.12f) }) })
                d?.setBounds(0, 0, S, S)
                d?.draw(x)
                x.restoreToCount(n)
                b to false
            }
        }
        clears.put(key, r)
        return r
    }

    private fun load(c: Context, k: IconKey): Drawable? = try {
        val pm = c.packageManager
        if (k.cls.isNotEmpty()) pm.getActivityIcon(ComponentName(k.pkg, k.cls)) else pm.getApplicationIcon(k.pkg)
    } catch (_: Exception) {
        try { c.packageManager.getApplicationIcon(k.pkg) } catch (_: Exception) { null }
    }
}
