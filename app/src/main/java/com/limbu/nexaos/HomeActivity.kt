package com.limbu.nexaos

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class App(val key: IconKey, val label: String, val user: UserHandle, val cat: Int, val installed: Long) {
    val id = key.pkg + "/" + key.cls + (if (user == Process.myUserHandle()) "" else "#" + user.hashCode())
}

/** The home screen: widgets, pages of apps, dock, search and the App Library. */
class HomeActivity : Activity() {
    private lateinit var home: HomeView
    private lateinit var field: EditText
    private val relook = { home.freshLook(); bars() }
    private val badge = { home.invalidate() }
    private val tick = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (Cfg.mode == 3) relook()
            home.invalidate()
        }
    }
    private val packages = object : LauncherApps.Callback() {
        override fun onPackageRemoved(p: String, u: UserHandle) = home.loadApps()
        override fun onPackageAdded(p: String, u: UserHandle) = home.loadApps()
        override fun onPackageChanged(p: String, u: UserHandle) { Icons.clear(); home.loadApps() }
        override fun onPackagesAvailable(p: Array<out String>, u: UserHandle, r: Boolean) = home.loadApps()
        override fun onPackagesUnavailable(p: Array<out String>, u: UserHandle, r: Boolean) = home.loadApps()
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        val root = FrameLayout(this)
        home = HomeView(this)
        root.addView(home)
        field = EditText(this).apply {
            background = null
            hint = "Search apps"
            isSingleLine = true
            typeface = Fonts.light
            textSize = 18f
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            visibility = View.GONE
            setPadding(0, 0, 0, 0)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) { home.query = e.toString(); home.invalidate() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
            setOnEditorActionListener { _, _, _ -> home.openFirst(); true }
        }
        root.addView(field, FrameLayout.LayoutParams(10, 10))
        setContentView(root)
        home.onSearch = { on -> search(on) }
        bars()
        home.loadApps()
        getSystemService(LauncherApps::class.java).registerCallback(packages, Handler(Looper.getMainLooper()))
        Cfg.listen(relook)
        Hub.listen(badge)
        registerReceiver(tick, IntentFilter().apply { addAction(Intent.ACTION_TIME_TICK); addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED); addAction(Intent.ACTION_TIME_CHANGED) })
    }

    @Suppress("DEPRECATION")
    private fun bars() {
        val f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        window.decorView.systemUiVisibility = if (Cfg.isDark(this)) f else f or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    private fun search(on: Boolean) {
        val imm = getSystemService(InputMethodManager::class.java)
        if (on) {
            val u = home.width / 1080f
            field.layoutParams = FrameLayout.LayoutParams((800 * u).toInt(), (110 * u).toInt()).apply { leftMargin = (170 * u).toInt(); topMargin = (190 * u).toInt() }
            field.setTextColor(home.p.look.ink)
            field.setHintTextColor(home.p.look.ink.alpha(.55f))
            field.visibility = View.VISIBLE
            field.requestFocus()
            field.post { imm.showSoftInput(field, 0) }
        } else {
            imm.hideSoftInputFromWindow(field.windowToken, 0)
            field.setText("")
            field.visibility = View.GONE
        }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        if (i.hasCategory(Intent.CATEGORY_HOME)) home.goHome()
    }

    override fun onResume() {
        super.onResume()
        home.freshLook()
        bars()
        Sys.refreshWeather()
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        relook()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { home.back() }

    override fun onDestroy() {
        Cfg.unlisten(relook)
        Hub.unlisten(badge)
        getSystemService(LauncherApps::class.java).unregisterCallback(packages)
        unregisterReceiver(tick)
        super.onDestroy()
    }
}

@SuppressLint("ViewConstructor")
class HomeView(private val act: Activity) : Canvas1080(act) {
    private companion object {
        const val ICON = 172f
        const val X0 = 68f
        const val DX = 256f
        const val DY = 272f
        const val FIRST_Y = 672f
        const val PAGE_Y = 210f
    }

    private val la = act.getSystemService(LauncherApps::class.java)
    private var apps: List<App> = emptyList()
    private var order = ArrayList<App>()
    private var dock = ArrayList<App>()
    private val main = Handler(Looper.getMainLooper())

    private var pos = 0f            // which page is shown, with the fraction while swiping
    private var startPos = 0f
    private var anim: ValueAnimator? = null
    private var libY = 0f
    private var startLib = 0f
    private var folder: Pair<String, List<App>>? = null
    private var folderY = 0f
    private var menu: App? = null
    private var menuX = 0f
    private var menuY = 0f
    private var drag: App? = null
    private var dragX = 0f
    private var dragY = 0f
    private var pressed: App? = null
    private var searching = 0f
    private var resultsY = 0f
    var query = ""
    var onSearch: (Boolean) -> Unit = {}

    private val dockY: Float get() = tall - 386f
    private val searchY: Float get() = dockY - 108f
    private val rowsFirst: Int get() = ((searchY - FIRST_Y + 30) / DY).toInt().coerceIn(1, 5)
    private val rows: Int get() = ((searchY - PAGE_Y + 30) / DY).toInt().coerceIn(2, 8)
    private val perFirst: Int get() = rowsFirst * 4
    private val per: Int get() = rows * 4
    private val appPages: Int get() = 1 + max(0, (order.size - perFirst + per - 1) / per)
    private val libPage: Int get() = appPages

    // ---------- apps ----------

    fun loadApps() {
        Thread {
            val l = ArrayList<App>()
            try {
                for (u in la.profiles) for (a in la.getActivityList(null, u)) {
                    if (a.componentName.className == CustomiseActivity::class.java.name && false) continue
                    l.add(App(IconKey(a.componentName.packageName, a.componentName.className), a.label?.toString() ?: a.componentName.packageName,
                        u, a.applicationInfo.category, a.firstInstallTime))
                }
            } catch (_: Exception) {
            }
            Icons.init(context)
            l.sortBy { it.label.lowercase() }
            main.post { arrange(l) }
        }.start()
    }

    private fun arrange(l: List<App>) {
        apps = l
        val by = l.associateBy { it.id }
        fun first(vararg ids: String): App? = ids.firstNotNullOfOrNull { id -> l.firstOrNull { Icons.idOf(it.key) == id } }
        if (Cfg.dock.isEmpty() && l.isNotEmpty()) {
            val d = listOfNotNull(first("phone"), first("messages"), first("browser", "chrome"), first("music", "spotify", "ytmusic")).distinct()
            Cfg.dock = (d + l.filter { it !in d }.take(4 - d.size)).map { it.id }
        }
        dock = ArrayList(Cfg.dock.mapNotNull { by[it] })
        val rank = listOf("camera", "gallery", "calendar", "clock", "weather", "settings", "files", "notes", "music", "video", "maps", "security", "themes",
            "whatsapp", "youtube", "facebook", "instagram", "tiktok", "messenger", "telegram", "playstore", "gmail", "chrome", "browser", "calculator")
        val known = Cfg.order.mapNotNull { by[it] }
        val saved = Cfg.order.toSet()
        val fresh = l.filter { it.id !in saved }
        val add = if (saved.isEmpty()) fresh.sortedBy { a -> rank.indexOf(Icons.idOf(a.key)).let { if (it < 0) 999 else it } } else fresh
        val hid = Cfg.hidden
        order = ArrayList((known + add).filter { it.id !in hid && it !in dock })
        if (l.isNotEmpty()) Cfg.order = order.map { it.id }
        pos = pos.coerceIn(0f, libPage.toFloat())
        invalidate()
    }

    private fun save() {
        Cfg.order = order.map { it.id }
        Cfg.dock = dock.map { it.id }
    }

    private fun start(a: App, x: Float, y: Float) {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val s = (ICON * u).toInt()
        val l = IntArray(2).also { getLocationOnScreen(it) }
        val px = (x * u).toInt()
        val py = (y * u).toInt()
        try {
            la.startMainActivity(ComponentName(a.key.pkg, a.key.cls), a.user, Rect(l[0] + px, l[1] + py, l[0] + px + s, l[1] + py + s),
                ActivityOptions.makeClipRevealAnimation(this, px, py, s, s).toBundle())
        } catch (_: Exception) {
            Sys.launch(context, a.key.pkg)
        }
        if (searching > 0) closeSearch()
    }

    // ---------- drawing ----------

    override fun paint() {
        p.wallpaper(tall)
        if (apps.isEmpty()) return
        val quiet = max(searching, if (folder != null) 1f else 0f)
        if (quiet < 1f) {
            val lib = (pos - (libPage - 1)).coerceIn(0f, 1f)
            for (i in 0..libPage) {
                val dx = (i - pos) * 1080f
                if (dx <= -1080 || dx >= 1080) continue
                p.k.save()
                p.k.translate(dx, 0f)
                p.ox = dx
                if (i == libPage) library(dx) else page(i, dx)
                p.k.restore()
                p.ox = 0f
            }
            if (lib < 1f) bottom(lib)
        }
        if (searching > 0) search(searching)
        folder?.let { openFolder(it) }
        drag?.let { p.icon(it.key, dragX - ICON * .56f, dragY - ICON * .56f, ICON * 1.12f) }
        menu?.let { menu(it) }
    }

    private fun page(i: Int, dx: Float) {
        if (i == 0) { weatherOrBattery(68f, 176f); dateWidget(580f, 176f) }
        val from = if (i == 0) 0 else perFirst + (i - 1) * per
        val n = if (i == 0) perFirst else per
        val y0 = if (i == 0) FIRST_Y else PAGE_Y
        for (j in 0 until n) {
            val a = order.getOrNull(from + j) ?: break
            cell(a, X0 + j % 4 * DX, y0 + j / 4 * DY, dx, true)
        }
    }

    private fun cell(a: App, x: Float, y: Float, dx: Float, label: Boolean) {
        if (a === drag) return
        val s = if (a === pressed) ICON * .94f else ICON
        val o = (ICON - s) / 2
        p.icon(a.key, x + o, y + o, s)
        if (label && Cfg.labels) p.text(a.label, x + ICON / 2, y + ICON + 32, 28f, 1, max = 236f)
        if (Cfg.badges) {
            val n = Hub.count(a.key.pkg)
            if (n > 0) {
                val t = if (n > 99) "99+" else "$n"
                val w = max(50f, p.measure(t, 28f, true) + 26)
                p.rect(x + ICON - w + 14, y - 14, w, 50f, 25f, 0xFFFF3B30.toInt())
                p.text(t, x + ICON - w / 2 + 14, y + 11, 28f, 1, true, Color.WHITE)
            }
        }
        zone(x + dx - 20, y - 16, ICON + 40, ICON + 74) { start(a, x + dx, y) }.also { zoneApps.add(zones.last() to a) }
    }

    private val zoneApps = ArrayList<Pair<Zone, App>>()
    override fun onDraw(canvas: android.graphics.Canvas) { zoneApps.clear(); super.onDraw(canvas) }

    private fun bottom(lib: Float) {
        val dy = lib * 460f
        p.k.save()
        p.k.translate(0f, dy)
        p.oy = dy
        // search pill, with dots while there is more than one page
        p.glass(430f, searchY, 220f, 76f, 38f)
        p.symbol("search", 458f, searchY + 18, 40f)
        p.text("Search", 510f, searchY + 38, 30f)
        zone(400f, searchY - 20 + dy, 280f, 116f) { openSearch() }
        p.glass(34f, dockY, 1012f, 262f, 104f)
        val n = dock.size
        val gap = if (n < 2) 0f else (932f - ICON) / 3
        val x0 = 540 - ((n - 1) * gap + ICON) / 2
        dock.forEachIndexed { i, a -> cell(a, x0 + i * gap, dockY + 45, 0f, false) }
        p.k.restore()
        p.oy = 0f
    }

    private fun weatherOrBattery(x: Float, y: Float) {
        p.glass(x, y, 432f, 432f, 100f)
        val w = Sys.weather()
        if (Cfg.city.isNotBlank() && w != null) {
            p.text(w.place, x + 44, y + 68, 36f, bold = true, max = 340f)
            p.text("${w.temp}°", x + 40, y + 166, 118f)
            p.symbol(if (w.code <= 1) "display_sun" else "weather", x + 36, y + 240, 76f)
            p.text(w.words, x + 44, y + 346, 32f, max = 350f)
            p.text("H ${w.hi}°  L ${w.lo}°", x + 44, y + 388, 28f, a = .8f)
            zone(x, y, 432f, 432f) { Sys.refreshWeather(true) }
            return
        }
        val b = Sys.battery(context)
        p.arc(x + 216, y + 190, 116f, 24f, 0f, 360f, p.look.ink.alpha(.16f))
        p.arc(x + 216, y + 190, 116f, 24f, -90f, 3.6f * b.pct, if (b.charging) 0xFF34C759.toInt() else if (b.pct <= 20) 0xFFFF453A.toInt() else p.look.accent)
        p.symbol(if (b.charging) "bolt" else "battery", x + 166, y + 140, 100f)
        p.text("${b.pct}%", x + 216, y + 366, 52f, 1, true)
        zone(x, y, 432f, 432f) { Sys.open(context, Intent(Intent.ACTION_POWER_USAGE_SUMMARY), Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }
    }

    private fun dateWidget(x: Float, y: Float) {
        p.glass(x, y, 432f, 432f, 100f)
        val f = { s: String -> java.text.SimpleDateFormat(s, java.util.Locale.ENGLISH).format(java.util.Date()) }
        p.text(f("EEEE"), x + 44, y + 68, 36f, bold = true, c = if (p.look.dark) 0xFFFF8A80.toInt() else 0xFFD92D20.toInt())
        p.text(f("d"), x + 40, y + 172, 130f)
        p.text(f("MMMM"), x + 44, y + 290, 34f, bold = true)
        val al = Sys.nextAlarm(context)
        p.text(if (al != null) "Alarm $al" else "No alarms set", x + 44, y + 344, 30f, a = .85f, max = 350f)
        zone(x, y, 432f, 432f) { if (al != null) Sys.open(context, Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)) else Sys.open(context, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)) }
    }

    // ---------- App Library ----------

    private val catNames = linkedMapOf(
        -2 to "Recently added", ApplicationInfo.CATEGORY_SOCIAL to "Social", ApplicationInfo.CATEGORY_GAME to "Games",
        ApplicationInfo.CATEGORY_VIDEO to "Entertainment", ApplicationInfo.CATEGORY_IMAGE to "Photos", ApplicationInfo.CATEGORY_PRODUCTIVITY to "Productivity",
        ApplicationInfo.CATEGORY_MAPS to "Travel", ApplicationInfo.CATEGORY_NEWS to "News", -3 to "Utilities", -1 to "Other",
    )

    private fun groups(): List<Pair<String, List<App>>> {
        val g = apps.groupBy { a ->
            val id = Icons.idOf(a.key)
            when {
                a.cat == ApplicationInfo.CATEGORY_AUDIO -> ApplicationInfo.CATEGORY_VIDEO
                catNames.containsKey(a.cat) && a.cat >= 0 -> a.cat
                id in setOf("whatsapp", "messages", "phone", "contacts", "telegram", "messenger", "facebook", "instagram", "viber", "signal", "discord", "snapchat", "threads", "x", "twitter") -> ApplicationInfo.CATEGORY_SOCIAL
                id in setOf("tiktok", "youtube", "music", "video", "spotify", "netflix", "ytmusic") -> ApplicationInfo.CATEGORY_VIDEO
                id in setOf("camera", "gallery", "photos", "capcut") -> ApplicationInfo.CATEGORY_IMAGE
                id in setOf("notes", "calendar", "gmail", "drive", "docs", "sheets", "files") -> ApplicationInfo.CATEGORY_PRODUCTIVITY
                id == "maps" -> ApplicationInfo.CATEGORY_MAPS
                id != null -> -3
                else -> -1
            }
        }
        val new = apps.sortedByDescending { it.installed }.take(8)
        return catNames.mapNotNull { (k, n) -> if (k == -2) n to new else g[k]?.let { n to it } }
    }

    private fun library(dx: Float) {
        val h = 110f
        val gs = groups()
        val cell = 470f
        val rows = (gs.size + 1) / 2
        libY = libY.coerceIn(min(0f, tall - 120 - (330 + rows * (cell + 96))), 0f)
        p.k.save()
        p.k.clipRect(0f, 306f, 1080f, tall)
        gs.forEachIndexed { i, (name, l) ->
            val x = 52f + i % 2 * 506f
            val y = 330f + i / 2 * (cell + 96) + libY
            if (y > tall || y < -cell) return@forEachIndexed
            p.glass(x, y, cell, cell, 104f)
            val s = 176f
            val g = 46f
            for (j in 0 until min(4, l.size)) {
                val ix = x + g + j % 2 * (s + 26)
                val iy = y + g + j / 2 * (s + 26)
                if (j == 3 && l.size > 4) {
                    for (q in 0 until min(4, l.size - 3)) p.icon(l[3 + q].key, ix + q % 2 * 92, iy + q / 2 * 92, 84f)
                    zone(ix + dx, iy, s, s) { folder = name to l; folderY = 0f; invalidate() }
                } else {
                    p.icon(l[j].key, ix, iy, s)
                    zone(ix + dx, iy, s, s) { start(l[j], ix, iy) }.also { zoneApps.add(zones.last() to l[j]) }
                }
            }
            p.text(name, x + cell / 2, y + cell + 36, 30f, 1, true)
        }
        p.k.restore()
        p.glass(52f, 180f, 976f, h, 55f)
        p.symbol("search", 88f, 180 + 30f, 50f)
        p.text("App Library", 540f, 180 + h / 2, 36f, 1)
        zone(52f + dx, 170f, 976f, 130f) { openSearch() }
    }

    private fun openFolder(f: Pair<String, List<App>>) {
        p.wallpaper(tall, 1f, if (p.look.dark) 0x33000000 else 0x33FFFFFF)
        zones.clear()
        zoneApps.clear()
        zone(0f, 0f, 1080f, tall) { folder = null; invalidate() }
        val n = (f.second.size + 3) / 4
        folderY = folderY.coerceIn(min(0f, tall - 160 - (420 + n * DY)), 0f)
        p.text(f.first, 540f, 260 + folderY, 64f, 1, true)
        f.second.forEachIndexed { i, a -> val y = 400 + i / 4 * DY + folderY; if (y > -300 && y < tall) cell(a, X0 + i % 4 * DX, y, 0f, true) }
    }

    // ---------- search ----------

    private fun openSearch() {
        query = ""
        resultsY = 0f
        menu = null
        onSearch(true)
        run(searching, 1f, 200) { searching = it }
    }

    private fun closeSearch() {
        onSearch(false)
        run(searching, 0f, 180) { searching = it }
    }

    private fun results(): List<App> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return apps.sortedBy { order.indexOf(it).let { i -> if (i < 0) 999 else i } }.take(8)
        return apps.filter { it.label.lowercase().contains(q) }.sortedBy { !it.label.lowercase().startsWith(q) }
    }

    fun openFirst() { results().firstOrNull()?.let { start(it, 454f, 400f) } }

    private fun search(a: Float) {
        p.wallpaper(tall, a, (if (p.look.dark) 0x40000000 else 0x40FFFFFF).alpha(a))
        if (a < .6f) return
        zones.clear()
        zoneApps.clear()
        zone(0f, 0f, 1080f, tall) { closeSearch() }
        p.glass(52f, 180f, 976f, 130f, 65f, deep = true)
        p.symbol("search", 92f, 217f, 56f)
        zone(52f, 180f, 976f, 130f) { }
        val l = results()
        p.text(if (query.isBlank()) "Suggestions" else if (l.isEmpty()) "No apps found" else "Apps", 72f, 380 + resultsY, 34f, bold = true)
        resultsY = resultsY.coerceIn(min(0f, 1200 - (440 + (l.size + 3) / 4 * DY)), 0f)
        l.forEachIndexed { i, x -> val y = 440 + i / 4 * DY + resultsY; if (y > 310 && y < tall) cell(x, X0 + i % 4 * DX, y, 0f, true) }
    }

    // ---------- long press menu ----------

    private fun entries(a: App): List<Pair<String, () -> Unit>> {
        val e = ArrayList<Pair<String, () -> Unit>>()
        e.add("App info" to { la.startAppDetailsActivity(ComponentName(a.key.pkg, a.key.cls), a.user, null, null) })
        if (a in dock) e.add("Remove from dock" to { dock.remove(a); order.add(0, a); save() })
        else {
            if (dock.size < 4) e.add("Add to dock" to { dock.add(a); order.remove(a); Cfg.hidden = Cfg.hidden - a.id; save() })
            if (a in order) e.add("Hide from home screen" to { order.remove(a); Cfg.hidden = Cfg.hidden + a.id; save() })
            else e.add("Show on home screen" to { Cfg.hidden = Cfg.hidden - a.id; order.add(a); save() })
        }
        if (a.key.pkg != context.packageName) e.add("Uninstall" to { Sys.open(context, Intent(Intent.ACTION_DELETE, Uri.parse("package:${a.key.pkg}"))) })
        e.add("Customise home screen" to { act.startActivity(Intent(act, CustomiseActivity::class.java)) })
        return e
    }

    private fun menu(a: App) {
        val e = entries(a)
        val w = 560f
        val h = e.size * 108f + 24
        val x = (menuX - w / 2).coerceIn(34f, 1046 - w)
        val y = if (menuY + 130 + h > tall - 120) menuY - 130 - h else menuY + 130
        zone(0f, 0f, 1080f, tall) { menu = null; invalidate() }
        p.rect(0f, 0f, 1080f, tall, 0f, if (p.look.dark) 0x66000000 else 0x33FFFFFF)
        p.icon(a.key, menuX - ICON / 2, menuY - ICON / 2, ICON)
        p.glass(x, y, w, h, 60f, white = if (p.look.dark) .05f else .30f, deep = true)
        e.forEachIndexed { i, (t, go) ->
            val yy = y + 12 + i * 108
            p.text(t, x + 48, yy + 54, 36f, c = if (t == "Uninstall") 0xFFFF453A.toInt() else p.look.ink)
            if (i > 0) p.rect(x + 40, yy, w - 80, 1.5f, 0f, p.look.ink.alpha(.14f))
            zone(x, yy, w, 108f) { menu = null; go(); invalidate() }
        }
    }

    // ---------- touch ----------

    private var mode = 0  // 0 deciding, 1 sideways, 2 scroll, 3 drag, 4 done
    private val longPress = Runnable {
        val a = zoneApps.lastOrNull { (z, _) -> downX >= z.l && downX <= z.r && downY >= z.t && downY <= z.b }?.second
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (a == null) {
            if (folder == null && searching == 0f) { mode = 4; act.startActivity(Intent(act, CustomiseActivity::class.java)) }
            return@Runnable
        }
        menu = a
        menuX = downX.coerceIn(120f, 960f)
        menuY = downY.coerceIn(200f, tall - 160)
        pressed = null
        mode = 5 // may still become a drag
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (width == 0) return true
        val x = e.x / u
        val y = e.y / u
        track(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                anim?.cancel()
                downX = x; downY = y
                startPos = pos; startLib = when { folder != null -> folderY; searching > 0 -> resultsY; else -> libY }
                mode = 0
                if (menu == null) {
                    pressed = zoneApps.lastOrNull { (z, _) -> x >= z.l && x <= z.r && y >= z.t && y <= z.b }?.second
                    main.postDelayed(longPress, 420)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - downX
                val dy = y - downY
                if (mode == 5 && far(x, y)) {
                    val a = menu
                    if (a != null && folder == null && searching == 0f && (a in order || a in dock)) { drag = a; mode = 3 } else mode = 4
                    menu = null
                }
                if (mode == 3) { dragX = x; dragY = y; edge(x); invalidate(); return true }
                if (mode == 0 && far(x, y) && menu == null) {
                    main.removeCallbacks(longPress)
                    pressed = null
                    val inLib = pos > libPage - .5f
                    mode = when {
                        folder != null || searching > 0 -> 2
                        abs(dx) > abs(dy) -> 1
                        inLib -> 2
                        dy > 0 -> { openSearch(); 4 }
                        else -> { run(pos, libPage.toFloat(), 420) { pos = it }; 4 }
                    }
                }
                if (mode == 1) {
                    var n = startPos - dx / 1080f
                    if (n < 0) n *= .35f
                    if (n > libPage) n = libPage + (n - libPage) * .35f
                    pos = n
                    invalidate()
                }
                if (mode == 2) {
                    when { folder != null -> folderY = startLib + dy; searching > 0 -> resultsY = startLib + dy; else -> libY = startLib + dy }
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                main.removeCallbacks(longPress)
                main.removeCallbacks(flip)
                pressed = null
                val (vx, vy) = speed()
                when (mode) {
                    0 -> if (e.actionMasked == MotionEvent.ACTION_UP) hit(x, y)?.tap?.invoke()
                    1 -> {
                        val t = if (abs(vx) > 500) (if (vx < 0) kotlin.math.floor(startPos.toDouble()).toInt() + 1 else kotlin.math.ceil(startPos.toDouble()).toInt() - 1) else pos.roundToInt()
                        run(pos, t.coerceIn(0, libPage).toFloat(), 320) { pos = it }
                    }
                    2 -> if (abs(vy) > 300) {
                        val d = vy * .28f
                        when { folder != null -> run(folderY, folderY + d, 520) { folderY = it }; searching > 0 -> run(resultsY, resultsY + d, 520) { resultsY = it }; else -> run(libY, libY + d, 520) { libY = it } }
                    }
                    3 -> drop()
                }
                mode = 0
                invalidate()
            }
        }
        return true
    }

    /** Holding an icon at the edge turns the page. */
    private var edgeDir = 0
    private val flip = object : Runnable {
        override fun run() {
            val t = (pos.roundToInt() + edgeDir).coerceIn(0, appPages - 1)
            run(pos, t.toFloat(), 260) { pos = it }
            main.postDelayed(this, 850)
        }
    }
    private fun edge(x: Float) {
        val d = if (x < 50) -1 else if (x > 1030) 1 else 0
        if (d == edgeDir) return
        edgeDir = d
        main.removeCallbacks(flip)
        if (d != 0) main.postDelayed(flip, 450)
    }

    private fun drop() {
        val a = drag ?: return
        drag = null
        edgeDir = 0
        if (dragY > dockY - 40) {
            val full = dock.size >= 4 && a !in dock
            if (!full) {
                order.remove(a)
                dock.remove(a)
                dock.add(((dragX - 34) / (1012f / (dock.size + 1))).toInt().coerceIn(0, dock.size), a)
            }
        } else {
            val pg = pos.roundToInt().coerceIn(0, appPages - 1)
            val col = ((dragX - 12) / DX).toInt().coerceIn(0, 3)
            val row = ((dragY - (if (pg == 0) FIRST_Y else PAGE_Y)) / DY).toInt().coerceIn(0, (if (pg == 0) rowsFirst else rows) - 1)
            val at = (if (pg == 0) 0 else perFirst + (pg - 1) * per) + row * 4 + col
            dock.remove(a)
            order.remove(a)
            order.add(at.coerceIn(0, order.size), a)
        }
        save()
    }

    private fun run(a: Float, b: Float, ms: Long, f: (Float) -> Unit) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(a, b).apply {
            duration = ms
            interpolator = DecelerateInterpolator(1.9f)
            addUpdateListener { f(it.animatedValue as Float); invalidate() }
            start()
        }
    }

    fun goHome() {
        menu = null
        folder = null
        if (searching > 0) closeSearch() else if (pos != 0f) run(pos, 0f, 380) { pos = it }
        invalidate()
    }

    fun back() {
        when {
            menu != null -> menu = null
            folder != null -> folder = null
            searching > 0 -> closeSearch()
            else -> goHome()
        }
        invalidate()
    }
}
