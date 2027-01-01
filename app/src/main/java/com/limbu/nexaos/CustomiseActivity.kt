package com.limbu.nexaos

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.WallpaperManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.limbu.topisland.IslandHost
import kotlin.math.roundToInt

/** The app's main page: pick a theme, switch each part on or off, adjust the glass, and set up permissions. */
class CustomiseActivity : Activity() {
    private lateinit var look: Look
    private lateinit var scroll: ScrollView
    private val checks = ArrayList<() -> Unit>()
    private val ink: Int get() = look.ink
    private val dark: Boolean get() = look.dark

    private fun dp(v: Number) = (v.toFloat() * resources.displayMetrics.density).roundToInt()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        build(0)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onResume() { super.onResume(); checks.forEach { it() } }

    private fun bar(): Int { val i = resources.getIdentifier("status_bar_height", "dimen", "android"); return if (i != 0) resources.getDimensionPixelSize(i) else dp(32) }
    private fun rebuild() { build(scroll.scrollY) }

    @Suppress("DEPRECATION")
    private fun build(at: Int) {
        val m = resources.displayMetrics
        look = Look.get(this, m.widthPixels, m.heightPixels)
        checks.clear()
        val f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        window.decorView.systemUiVisibility = if (dark) f else f or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root = FrameLayout(this)
        root.background = BitmapDrawable(resources, look.deep).apply { setDither(true); gravity = Gravity.FILL }
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false }
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(20), dp(16), dp(60)) }
        scroll.addView(c)
        root.addView(View(this).apply { setBackgroundColor(if (dark) 0x40000000 else 0x33FFFFFF) })
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { topMargin = bar() })
        setContentView(root)

        c.addView(text("NexaOS", 32f, true))
        c.addView(text("Themes, panels, home screen and Top Island", 15f, a = .8f).apply { setPadding(0, dp(2), 0, dp(14)) })

        // ---------- theme ----------
        val row = LinearLayout(this)
        for (t in Theme.entries) row.addView(ThemeCard(this, t, dark, Cfg.theme == t, ink) {
            Cfg.theme = t
            if (Cfg.wallpaper != "custom") Cfg.wallpaper = "theme"
            rebuild()
        }, LinearLayout.LayoutParams(0, dp(236), 1f).apply { marginStart = dp(4); marginEnd = dp(4) })
        c.addView(row)
        c.addView(text(Cfg.theme.line, 14f, a = .85f).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(12)) })
        c.addView(choices(listOf("Phone", "Light", "Dark", "Auto"), Cfg.mode) { Cfg.mode = it; rebuild() })
        c.addView(note("Phone follows Android's dark mode. Auto is light from 7 am to 7 pm."))

        // ---------- set up ----------
        val s = card(c, "Set up")
        s.addView(check("Panels and Top layer", "Accessibility. Draws the panels and the island above other apps.", { IslandHost.topLayerEnabledInSettings(this) }) {
            go(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            toast("Downloaded apps → NexaOS → On")
        })
        s.addView(check("Notification access", "Shows notifications, badges and music controls.", { (Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: "").contains(packageName) }) {
            go(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        s.addView(check("Home screen", "Makes NexaOS Home the default launcher.", { isHome() }) { askHome() })
        s.addView(check("Brightness and rotation", "For the slider and the rotation button.", { Sys.canWrite(this) }) { Sys.askWrite(this) })
        s.addView(check("Focus", "Lets the Focus button switch Do Not Disturb.", { getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted }) {
            go(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        })
        s.addView(check("No battery limits", "Keeps everything running.", { getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) }) {
            go(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        })
        s.addView(line("Autostart", "Xiaomi: turn this on so Android can restart NexaOS.", "Open") {
            go(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")), info())
        })
        s.addView(line("Something greyed out?", "App info → ⋮ → Allow restricted settings.", "App info") { go(info()) })

        // ---------- parts ----------
        val q = card(c, "Parts")
        q.addView(toggle("Notification panel", "Swipe down from the top left", Cfg.notifPanel) { Cfg.notifPanel = it })
        q.addView(toggle("Control Centre", "Swipe down from the top right", Cfg.controlCentre) { Cfg.controlCentre = it })
        q.addView(toggle("Swap left and right", null, Cfg.swap) { Cfg.swap = it })
        q.addView(toggle("Panels in landscape", "Off keeps games free of accidental swipes", Cfg.landscape) { Cfg.landscape = it })
        q.addView(toggle("Show the app behind panels", "Uses Android's live blur, if your phone allows it", Cfg.behind) { Cfg.behind = it })
        q.addView(toggle("Lock screen", "Shown before Android's own PIN or fingerprint screen", Cfg.lock) {
            Cfg.lock = it
            if (it) AlertDialog.Builder(this).setTitle("Two Xiaomi permissions").setMessage("Open App info → Other permissions, and allow \"Show on Lock screen\" and \"Open new windows while running in the background\".\n\nYour PIN, pattern and fingerprint stay exactly as they are.")
                .setPositiveButton("App info") { _, _ -> go(info()) }.setNegativeButton("Later", null).show()
        })
        q.addView(toggle("Hide private text on the lock screen", null, Cfg.lockPrivate) { Cfg.lockPrivate = it })

        // ---------- island ----------
        val i = card(c, "Top Island")
        val page = Intent().setClassName(this, "com.limbu.topisland.MainActivity")
        if (packageManager.resolveActivity(page, 0) != null) i.addView(line("Customise the island", "Size, position, corners, bounce, landscape, games, colours, sounds. It always stays above the panels.", "Open") { go(page) })
        else i.addView(words("Not in this build", "This test build has no island. Your separate Top Island app still works with it."))

        // ---------- glass ----------
        val g = card(c, "Glass")
        g.addView(slider("Blur", Cfg.blur) { Cfg.blur = it })
        g.addView(slider("Milky tint", Cfg.tint) { Cfg.tint = it })
        g.addView(slider("Edge light", Cfg.edge) { Cfg.edge = it })
        g.addView(toggle("Low glass", "Simpler glass that uses less battery", Cfg.lowGlass) { Cfg.lowGlass = it })

        // ---------- icons, wallpaper ----------
        val h = card(c, "Home screen")
        h.addView(label("Icons"))
        h.addView(choices(listOf("Theme", "Layered", "iOS tiles", "Clear"), Cfg.icons + 1) { Cfg.icons = it - 1; rebuild() })
        h.addView(label("Wallpaper"))
        val names = listOf("theme" to "Theme") + Look.BUILT_IN
        val strip = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val wr = LinearLayout(this)
        for ((k, n) in names) wr.addView(chip(n, Cfg.wallpaper == k) { Cfg.wallpaper = k; rebuild() })
        wr.addView(chip("My photo", Cfg.wallpaper == "custom") { pick() })
        strip.addView(wr)
        h.addView(strip)
        h.addView(line("Use on Android too", "Sets this wallpaper as the phone's own.", "Set") { setSystemWallpaper() })
        h.addView(toggle("App names", null, Cfg.labels) { Cfg.labels = it })
        h.addView(toggle("Notification badges", null, Cfg.badges) { Cfg.badges = it })
        h.addView(toggle("24-hour clock", null, Cfg.clock24) { Cfg.clock24 = it })
        h.addView(line("Weather town", if (Cfg.city.isBlank()) "Not set. The widget shows the battery instead." else Cfg.city, "Change") { askCity() })
        h.addView(line("Hidden apps", "${Cfg.hidden.size} hidden. They stay in the App Library.", "Show all") { Cfg.hidden = emptySet(); rebuild(); toast("Back on the home screen") })

        c.addView(note("NexaOS changes how the phone looks by drawing its own home screen and panels. It does not change Android itself: your PIN screen, Settings and other apps stay as they are. Switch off Accessibility to remove the panels at once."))
        com.limbu.topisland.TopIslandApp.lastCrash(this)?.let { r ->
            val k = card(c, "Last problem")
            k.addView(line("The app stopped unexpectedly", r.lineSequence().firstOrNull { it.contains("Exception") || it.contains("Error") } ?: "", "Copy") {
                getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("NexaOS", r)); toast("Copied. Paste it to Claude.")
            })
            k.addView(line("Clear this message", null, "Clear") { com.limbu.topisland.TopIslandApp.clearCrash(this); rebuild() })
        }
        checks.forEach { it() }
        scroll.post { scroll.scrollTo(0, at) }
    }

    // ---------- actions ----------

    private fun info() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
    private fun go(vararg i: Intent) { for (x in i) try { startActivity(x); return } catch (_: Exception) {}; toast("This phone has no such page") }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun isHome(): Boolean = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == packageName

    private fun askHome() {
        if (isHome()) { startActivity(Intent(this, HomeActivity::class.java)); return }
        if (Build.VERSION.SDK_INT >= 29) {
            val r = getSystemService(RoleManager::class.java)
            if (r.isRoleAvailable(RoleManager.ROLE_HOME) && !r.isRoleHeld(RoleManager.ROLE_HOME)) try { startActivityForResult(r.createRequestRoleIntent(RoleManager.ROLE_HOME), 7); return } catch (_: Exception) {}
        }
        go(Intent(Settings.ACTION_HOME_SETTINGS), Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
    }

    private fun pick() = try { startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 5) } catch (_: Exception) { toast("No gallery app found") }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(q: Int, r: Int, d: Intent?) {
        super.onActivityResult(q, r, d)
        val u = d?.data ?: return
        if (q != 5 || r != RESULT_OK) return
        if (Look.saveCustom(this, u)) { Cfg.customStamp = System.currentTimeMillis(); Cfg.wallpaper = "custom"; rebuild() } else toast("That picture couldn't be opened")
    }

    private fun setSystemWallpaper() {
        val b = look.sharp
        Thread {
            val ok = try { WallpaperManager.getInstance(this).setBitmap(b); true } catch (_: Exception) { false }
            runOnUiThread { toast(if (ok) "Wallpaper set" else "Android didn't allow it") }
        }.start()
    }

    private fun askCity() {
        val e = EditText(this).apply { setText(Cfg.city); hint = "Kuala Lumpur"; isSingleLine = true }
        val b = FrameLayout(this).apply { setPadding(dp(22), dp(8), dp(22), 0); addView(e) }
        AlertDialog.Builder(this).setTitle("Weather town").setMessage("Only this name is sent to open-meteo.com to get the forecast. Leave it empty to turn weather off.").setView(b)
            .setPositiveButton("Save") { _, _ ->
                Cfg.city = e.text.toString().trim()
                Cfg.weather = ""
                if (Cfg.city.isNotEmpty()) Sys.refreshWeather(true) { ok -> if (!ok) toast("Couldn't find the weather for that town") }
                rebuild()
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------- pieces ----------

    private fun text(s: String, size: Float, bold: Boolean = false, a: Float = 1f) = TextView(this).apply {
        text = s; textSize = size; setTextColor(ink.alpha(a)); typeface = if (bold) Fonts.bold else android.graphics.Typeface.DEFAULT
    }
    private fun label(s: String) = text(s, 14f, true).apply { setPadding(dp(4), dp(12), 0, dp(8)) }
    private fun note(s: String) = text(s, 13f, a = .75f).apply { setPadding(dp(6), dp(8), dp(6), dp(4)) }

    private fun pane(r: Int, a: Float = 1f) = GradientDrawable().apply {
        cornerRadius = dp(r).toFloat()
        setColor((if (dark) 0x24FFFFFF else 0x8CFFFFFF.toInt()).alpha(a))
        setStroke(dp(1), if (dark) 0x2EFFFFFF else 0x8CFFFFFF.toInt())
    }

    private fun card(c: LinearLayout, title: String): LinearLayout {
        c.addView(text(title, 18f, true).apply { setPadding(dp(8), dp(24), 0, dp(8)) })
        return LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = pane(26); setPadding(dp(14), dp(8), dp(14), dp(10)) }.also { c.addView(it) }
    }

    private fun words(t: String, s: String?): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(4), dp(9), dp(8), dp(9))
        addView(text(t, 16f))
        if (!s.isNullOrBlank()) addView(text(s, 13f, a = .72f))
    }

    private fun pill(s: String, strong: Boolean) = TextView(this).apply {
        text = s; textSize = 14f; typeface = Fonts.bold; gravity = Gravity.CENTER
        setTextColor(if (strong) Color.WHITE else ink)
        background = GradientDrawable().apply { cornerRadius = dp(19).toFloat(); setColor(if (strong) deep(look.accent) else if (dark) 0x2EFFFFFF else 0x26121826) }
        setPadding(dp(16), 0, dp(16), 0)
        minHeight = dp(38); minimumHeight = dp(38)
    }
    /** The accent, dark enough for white text. */
    private fun deep(c: Int): Int { val h = FloatArray(3); Color.colorToHSV(c, h); h[2] *= .78f; h[1] = (h[1] * 1.1f).coerceAtMost(1f); return Color.HSVToColor(h) }

    private fun line(t: String, s: String?, b: String, f: () -> Unit): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(words(t, s), LinearLayout.LayoutParams(0, -2, 1f))
        addView(pill(b, false).apply { setOnClickListener { f() } })
    }

    private fun check(t: String, s: String, ok: () -> Boolean, go: String = "Turn on", f: () -> Unit): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(words(t, s), LinearLayout.LayoutParams(0, -2, 1f))
        val slot = FrameLayout(this@CustomiseActivity)
        addView(slot)
        setOnClickListener { f() }
        checks.add {
            slot.removeAllViews()
            val on = ok()
            slot.addView(if (on) text("✓ On", 15f, true).apply { setTextColor(if (dark) 0xFF5BE08A.toInt() else 0xFF0B7A3B.toInt()); setPadding(dp(8), dp(8), dp(8), dp(8)) } else pill(go, true).apply { setOnClickListener { f() } })
        }
    }

    private fun toggle(t: String, s: String?, v: Boolean, f: (Boolean) -> Unit): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(words(t, s), LinearLayout.LayoutParams(0, -2, 1f))
        val w = Switch(this@CustomiseActivity).apply {
            isChecked = v
            contentDescription = t
            fun track(c: Int) = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(c); setSize(dp(52), dp(32)) }
            trackDrawable = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), track(0xFF34C759.toInt()))
                addState(intArrayOf(), track(if (dark) 0x4DFFFFFF else 0x4D485468))
            }
            thumbDrawable = android.graphics.drawable.InsetDrawable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE); setSize(dp(26), dp(26)) }, dp(3))
            switchMinWidth = dp(52)
            background = null
            setOnCheckedChangeListener { _, on -> f(on) }
        }
        addView(w)
        setOnClickListener { w.toggle() }
    }

    private fun slider(t: String, v: Int, f: (Int) -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val n = text("$t  $v%", 15f).apply { setPadding(dp(4), dp(10), 0, dp(2)) }
        addView(n)
        addView(SeekBar(this@CustomiseActivity).apply {
            max = 100; progress = v
            contentDescription = t
            progressTintList = ColorStateList.valueOf(look.accent); thumbTintList = ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = ColorStateList.valueOf(ink.alpha(.4f))
            minimumHeight = dp(40)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { n.text = "$t  $p%" }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar) { f(s.progress) }
            })
        })
    }

    private fun choices(l: List<String>, at: Int, f: (Int) -> Unit): View = LinearLayout(this).apply {
        background = pane(22)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        l.forEachIndexed { i, s ->
            addView(text(s, 14f, i == at).apply {
                gravity = Gravity.CENTER
                isSingleLine = true
                if (i == at) background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(if (dark) 0x4DFFFFFF else Color.WHITE) }
                setOnClickListener { if (i != at) f(i) }
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
    }

    private fun chip(s: String, on: Boolean, f: () -> Unit) = pill(s, on).apply {
        layoutParams = LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(8) }
        setOnClickListener { f() }
    }
}

/** A small live picture of one theme, drawn with the same glass and icons as the home screen. */
@SuppressLint("ViewConstructor")
class ThemeCard(c: Context, private val t: Theme, private val dark: Boolean, private val on: Boolean, private val ink: Int, tap: () -> Unit) : View(c) {
    private var p: Painter? = null
    private val clip = Path()

    init {
        setOnClickListener { tap() }
        contentDescription = t.title + if (on) ", selected" else ""
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        Thread {
            Icons.init(context)
            val l = Look.build(context.applicationContext, t, dark, t.icons, "theme", 420, 420 * 2 )
            post { p = Painter(context, l); invalidate() }
        }.start()
    }

    override fun onDraw(k: Canvas) {
        val d = resources.displayMetrics.density
        val h = height - 26 * d
        val w = minOf(width.toFloat(), h / 2)
        val x = (width - w) / 2
        val g = p ?: return
        k.save()
        k.translate(x, 0f)
        k.scale(w / 1080f, w / 1080f)
        clip.rewind()
        clip.addRoundRect(0f, 0f, 1080f, 2160f, 150f, 150f, Path.Direction.CW)
        k.save()
        k.clipPath(clip)
        g.k = k
        g.wallpaper(2160f)
        g.rect(390f, 40f, 300f, 92f, 46f, Color.BLACK)
        g.glass(68f, 200f, 432f, 432f, 100f)
        g.glass(580f, 200f, 432f, 432f, 100f)
        g.text("1", 690f, 420f, 190f)
        g.symbol("weather", 150f, 280f, 250f)
        listOf("com.android.camera", "com.miui.gallery", "com.xiaomi.calendar", "com.android.settings", "com.android.fileexplorer", "com.miui.notes", "com.google.android.apps.maps", "com.android.deskclock")
            .forEachIndexed { i, s -> g.icon(IconKey(s), 68f + i % 4 * 250, 740f + i / 4 * 270, 196f) }
        g.glass(34f, 1830f, 1012f, 280f, 110f)
        listOf("com.android.dialer", "com.android.mms", "com.android.browser", "com.miui.player").forEachIndexed { i, s -> g.icon(IconKey(s), 76f + i * 244, 1872f, 196f) }
        k.restore()
        if (on) { val q = android.graphics.Paint(3).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 26f; color = t.accent }; k.drawRoundRect(13f, 13f, 1067f, 2147f, 140f, 140f, q) }
        k.restore()
        val tp = android.graphics.Paint(3).apply { textAlign = android.graphics.Paint.Align.CENTER; textSize = 13 * d; typeface = if (on) Fonts.bold else android.graphics.Typeface.DEFAULT; color = ink }
        k.drawText(t.title, width / 2f, height - 6 * d, tp)
    }
}
