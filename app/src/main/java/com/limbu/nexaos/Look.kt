package com.limbu.nexaos

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.Calendar
import kotlin.math.max
import kotlin.math.roundToInt

/** Icon looks. */
const val ICONS_LAYERED = 0   // colour glass icons (Emerald)
const val ICONS_TILES = 1     // iOS colour tiles, black tiles in dark mode (Sunset)
const val ICONS_CLEAR = 2     // clear glass icons (Ice)

enum class Theme(val key: String, val title: String, val line: String, val icons: Int, val accent: Int) {
    EMERALD("emerald", "Emerald Glass", "Green glass, colour glass icons", ICONS_LAYERED, 0xFF1FB57C.toInt()),
    SUNSET("sunset", "Sunset Glass", "Peach and plum, iOS colour and dark icons", ICONS_TILES, 0xFFF0628A.toInt()),
    ICE("ice", "Ice Glass", "Blue waves, clear glass icons", ICONS_CLEAR, 0xFF2E8BFF.toInt()),
}

/** Everything the user can choose, apart from Top Island's own settings. */
object Cfg {
    private lateinit var p: SharedPreferences
    private val listeners = LinkedHashSet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun init(c: Context) {
        if (!::p.isInitialized) p = c.applicationContext.getSharedPreferences("nexa", Context.MODE_PRIVATE)
    }

    var theme: Theme
        get() = Theme.entries.firstOrNull { it.key == p.getString("theme", "emerald") } ?: Theme.EMERALD
        set(v) = put { putString("theme", v.key) }
    /** 0 follow the phone, 1 light, 2 dark, 3 by time of day */
    var mode: Int get() = p.getInt("mode", 0); set(v) = put { putInt("mode", v) }
    /** "theme", a built-in name, or "custom" */
    var wallpaper: String get() = p.getString("wallpaper", "theme")!!; set(v) = put { putString("wallpaper", v) }
    var customStamp: Long get() = p.getLong("customStamp", 0); set(v) = put { putLong("customStamp", v) }
    /** -1 = the theme's own icons */
    var icons: Int get() = p.getInt("icons", -1); set(v) = put { putInt("icons", v) }
    var labels: Boolean get() = p.getBoolean("labels", true); set(v) = put { putBoolean("labels", v) }
    var badges: Boolean get() = p.getBoolean("badges", true); set(v) = put { putBoolean("badges", v) }
    var clock24: Boolean get() = p.getBoolean("clock24", false); set(v) = put { putBoolean("clock24", v) }

    // glass
    var blur: Int get() = p.getInt("blur", 45); set(v) = put { putInt("blur", v) }
    var tint: Int get() = p.getInt("tint", 50); set(v) = put { putInt("tint", v) }
    var edge: Int get() = p.getInt("edge", 60); set(v) = put { putInt("edge", v) }
    var lowGlass: Boolean get() = p.getBoolean("lowGlass", false); set(v) = put { putBoolean("lowGlass", v) }

    // parts
    var notifPanel: Boolean get() = p.getBoolean("notifPanel", true); set(v) = put { putBoolean("notifPanel", v) }
    var controlCentre: Boolean get() = p.getBoolean("controlCentre", true); set(v) = put { putBoolean("controlCentre", v) }
    var swap: Boolean get() = p.getBoolean("swap", false); set(v) = put { putBoolean("swap", v) }
    var landscape: Boolean get() = p.getBoolean("landscape", false); set(v) = put { putBoolean("landscape", v) }
    var behind: Boolean get() = p.getBoolean("behind", false); set(v) = put { putBoolean("behind", v) }
    var lock: Boolean get() = p.getBoolean("lock", false); set(v) = put { putBoolean("lock", v) }
    var lockPrivate: Boolean get() = p.getBoolean("lockPrivate", true); set(v) = put { putBoolean("lockPrivate", v) }

    // weather
    var city: String get() = p.getString("city", "")!!; set(v) = put { putString("city", v) }
    var weather: String get() = p.getString("weather", "")!!; set(v) = put { putString("weather", v) }
    var weatherAt: Long get() = p.getLong("weatherAt", 0); set(v) { p.edit().putLong("weatherAt", v).apply() }

    // home screen
    var order: List<String>
        get() = p.getString("order", "")!!.split('|').filter { it.isNotEmpty() }
        set(v) { p.edit().putString("order", v.joinToString("|")).apply() }
    var dock: List<String>
        get() = p.getString("dock", "")!!.split('|').filter { it.isNotEmpty() }
        set(v) { p.edit().putString("dock", v.joinToString("|")).apply() }
    var hidden: Set<String>
        get() = p.getStringSet("hidden", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("hidden", HashSet(v)).apply() }

    private fun put(f: SharedPreferences.Editor.() -> Unit) {
        p.edit().apply(f).apply()
        main.post { listeners.toList().forEach { it() } }
    }

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }

    fun isDark(c: Context): Boolean = when (mode) {
        1 -> false
        2 -> true
        3 -> Calendar.getInstance().get(Calendar.HOUR_OF_DAY).let { it < 7 || it >= 19 }
        else -> c.applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
    }
}

/** The colours, wallpaper and glass for one theme in one mode. */
class Look(
    val theme: Theme,
    val dark: Boolean,
    val icons: Int,
    /** wallpaper, sharp, cropped to the screen's shape */
    val sharp: Bitmap,
    /** small blurred copy used inside the glass */
    val soft: Bitmap,
    /** strongly blurred copy used behind open panels */
    val deep: Bitmap,
) {
    val ink: Int = if (dark) 0xFFFFFFFF.toInt() else 0xFF121826.toInt()
    val accent: Int get() = theme.accent

    companion object {
        val BUILT_IN = listOf("himalaya" to "Himalaya", "horizon" to "Horizon", "lagoon" to "Black Lagoon", "coast" to "Coast Road")
        private var key = ""
        private var cached: Look? = null

        fun customFile(c: Context) = File(c.filesDir, "wallpaper.jpg")

        @Synchronized
        fun get(c: Context, w: Int, h: Int): Look {
            val dark = Cfg.isDark(c)
            val icons = if (Cfg.icons < 0) Cfg.theme.icons else Cfg.icons
            val k = "${Cfg.theme.key} $dark $icons ${Cfg.wallpaper} ${Cfg.customStamp} ${Cfg.blur} ${w}x$h"
            cached?.let { if (k == key) return it }
            val look = build(c, Cfg.theme, dark, icons, Cfg.wallpaper, w, h)
            key = k
            cached = look
            return look
        }

        fun build(c: Context, t: Theme, dark: Boolean, icons: Int, wall: String, w: Int, h: Int): Look {
            val raw = load(c, t, dark, wall)
            // Built-in extra wallpapers and photos get a light wash or a dimming so the text stays readable.
            val wash = wall != "theme"
            val sharp = crop(raw, w, h, if (!wash) 0 else if (dark) 0x38000814 else 0x66FFFFFF)
            if (sharp !== raw) raw.recycle()
            val sw = 216
            val sh = max(1, (sw.toFloat() * h / w).roundToInt())
            val small = Bitmap.createScaledBitmap(sharp, sw, sh, true)
            val soft = Blur.box(small, 1 + Cfg.blur * 5 / 100)
            val deep = Blur.box(small, 14)
            return Look(t, dark, icons, sharp, soft, deep)
        }

        private fun load(c: Context, t: Theme, dark: Boolean, wall: String): Bitmap {
            if (wall == "custom") try {
                BitmapFactory.decodeFile(customFile(c).path)?.let { return it }
            } catch (_: Throwable) {
            }
            val name = if (wall == "theme" || wall == "custom") "${t.key}_${if (dark) "dark" else "light"}" else wall
            return asset(c, "wall/$name.webp") ?: asset(c, "wall/emerald_dark.webp")!!
        }

        private fun crop(b: Bitmap, w: Int, h: Int, wash: Int): Bitmap {
            val ow = minOf(w, 1080)
            val oh = (ow.toFloat() * h / w).roundToInt()
            val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
            val s = max(ow.toFloat() / b.width, oh.toFloat() / b.height)
            val m = Matrix()
            m.postScale(s, s)
            m.postTranslate((ow - b.width * s) / 2, (oh - b.height * s) / 2)
            val k = Canvas(out)
            k.drawBitmap(b, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
            if (wash != 0) k.drawColor(wash)
            return out
        }

        fun asset(c: Context, path: String): Bitmap? = try {
            c.assets.open(path).use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        }

        /** Copies the chosen photo into the app, scaled down to a sensible size. */
        fun saveCustom(c: Context, uri: Uri): Boolean = try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            c.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
            var n = 1
            while (o.outWidth / (n * 2) >= 1080 && o.outHeight / (n * 2) >= 2000) n *= 2
            val b = c.contentResolver.openInputStream(uri)!!.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = n })
            }!!
            customFile(c).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            true
        } catch (_: Throwable) {
            false
        }
    }
}

object Blur {
    /** Three box blurs, close to a Gaussian. Used on a small copy, so it takes a few milliseconds. */
    fun box(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        var a = IntArray(w * h)
        var b = IntArray(w * h)
        src.getPixels(a, 0, w, 0, 0, w, h)
        repeat(3) {
            pass(a, b, w, h, radius)
            pass(b, a, h, w, radius)
        }
        return Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Blurs the rows and writes them out turned on their side. */
    private fun pass(s: IntArray, d: IntArray, w: Int, h: Int, r: Int) {
        val n = 2 * r + 1
        for (y in 0 until h) {
            var cr = 0
            var cg = 0
            var cb = 0
            val row = y * w
            for (i in -r..r) {
                val c = s[row + i.coerceIn(0, w - 1)]
                cr += c shr 16 and 255; cg += c shr 8 and 255; cb += c and 255
            }
            for (x in 0 until w) {
                d[x * h + y] = (255 shl 24) or ((cr / n) shl 16) or ((cg / n) shl 8) or (cb / n)
                val o = s[row + (x - r).coerceAtLeast(0)]
                val i = s[row + (x + r + 1).coerceAtMost(w - 1)]
                cr += (i shr 16 and 255) - (o shr 16 and 255)
                cg += (i shr 8 and 255) - (o shr 8 and 255)
                cb += (i and 255) - (o and 255)
            }
        }
    }
}
