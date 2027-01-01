package com.limbu.nexaos

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import com.limbu.topisland.IslandHost
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Owns the two windows the service draws: an invisible strip along the top edge that notices
 * the swipe, and the panel itself. Top Island's window is always put back above them.
 */
class PanelHost(private val svc: NexaService) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val kg = svc.getSystemService(KeyguardManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var strip: View? = null
    private var panel: PanelView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var notif = true
    private var behind = false
    val open: Boolean get() = panel != null

    private fun size() = Point().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(it) }
    private fun stripHeight(): Int {
        val id = svc.resources.getIdentifier("status_bar_height", "dimen", "android")
        val d = svc.resources.displayMetrics.density
        return max((24 * d).toInt(), if (id != 0) svc.resources.getDimensionPixelSize(id) else 0)
    }

    private fun params(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    /** Adds or removes the strip, whichever fits the settings, the lock screen and the rotation. */
    fun update() {
        val land = svc.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val want = (Cfg.notifPanel || Cfg.controlCentre) && !kg.isKeyguardLocked && (!land || Cfg.landscape)
        if (!want) close(false)
        if (want && strip == null) {
            val v = object : View(svc) {
                @SuppressLint("ClickableViewAccessibility")
                override fun onTouchEvent(e: MotionEvent): Boolean { swipe(e); return true }
            }
            val p = params(WindowManager.LayoutParams.MATCH_PARENT, stripHeight(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            p.title = "NexaOS strip"
            try { wm.addView(v, p); strip = v } catch (_: Exception) {}
            front()
        } else if (!want) strip?.let { try { wm.removeView(it) } catch (_: Exception) {}; strip = null }
    }

    /** Top Island stays above everything this app draws. */
    private fun front() = main.post { IslandHost.controller?.bringToFront(force = true) }

    private var sx = 0f
    private var sy = 0f
    private var begun = false
    private fun swipe(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; begun = false }
            MotionEvent.ACTION_MOVE -> {
                val d = e.rawY - sy
                if (!begun && d > 14 * svc.resources.displayMetrics.density) {
                    begun = true
                    if (panel == null) show(side())
                }
                if (begun) panel?.pull(d)
            }
            MotionEvent.ACTION_UP -> if (begun) panel?.release(e.rawY - sy)
            // Some Android versions also give the swipe to their own shade and cancel ours.
            // The swipe down had already started, so finish opening and put Android's shade away.
            MotionEvent.ACTION_CANCEL -> {
                val d = e.rawY - sy
                android.util.Log.i("NexaPanel", "swipe cancelled by Android after $d px, begun=$begun")
                if (begun || d > 4 * svc.resources.displayMetrics.density) {
                    if (panel == null) show(side())
                    panel?.settle(1f)
                    hideShade()
                }
            }
        }
    }

    /** true = notifications, false = Control Centre */
    private fun side(): Boolean {
        val n = (sx < size().x / 2f) != Cfg.swap
        return if (n) Cfg.notifPanel else !Cfg.controlCentre
    }

    private var shadeToo = false
    private fun hideShade() {
        if (Build.VERSION.SDK_INT < 31) return
        shadeToo = true
        for (t in longArrayOf(0, 180, 420, 900, 1700)) main.postDelayed({ if (panel != null) svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) }, t)
    }

    fun show(notifications: Boolean) {
        if (panel != null) return
        notif = notifications
        val s = size()
        behind = Cfg.behind && Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled
        val v = PanelView(svc, this, notifications, behind)
        val p = params(s.x, s.y, if (behind) WindowManager.LayoutParams.FLAG_BLUR_BEHIND else 0)
        p.title = "NexaOS panel"
        if (behind && Build.VERSION.SDK_INT >= 31) p.blurBehindRadius = 1
        lp = p
        try { wm.addView(v, p); panel = v } catch (_: Exception) { return }
        v.requestFocus()
        front()
    }

    fun blur(t: Float) {
        if (!behind || Build.VERSION.SDK_INT < 31) return
        val p = lp ?: return
        val r = max(1, (t * 90).toInt())
        if (abs(r - p.blurBehindRadius) < 6 && r != 1 && r < 88) return
        p.blurBehindRadius = r
        try { panel?.let { wm.updateViewLayout(it, p) } } catch (_: Exception) {}
    }

    fun openFully(notifications: Boolean) { show(notifications); panel?.settle(1f) }
    fun close(animate: Boolean = true) { if (animate) panel?.settle(0f) else gone() }

    fun gone() {
        val v = panel ?: return
        panel = null
        v.stop()
        try { wm.removeView(v) } catch (_: Exception) {}
        // Never leave Android's own shade open behind a closed panel.
        if (shadeToo && Build.VERSION.SDK_INT >= 31) svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        shadeToo = false
    }

    fun destroy() {
        gone()
        strip?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        strip = null
    }

    fun action(a: Int) { close(false); main.postDelayed({ svc.performGlobalAction(a) }, 260) }
    fun then(f: () -> Unit) { close(); f() }
}

@SuppressLint("ViewConstructor")
class PanelView(private val svc: NexaService, private val host: PanelHost, private val notes: Boolean, private val behind: Boolean) : Canvas1080(svc) {
    private var open = 0f
    private var base = 0f
    private var anim: ValueAnimator? = null
    private val media = Media(svc)
    private val main = Handler(Looper.getMainLooper())
    private val again: () -> Unit = { invalidate() }
    private val relook: () -> Unit = { freshLook() }
    private val beat = object : Runnable { override fun run() { media.refresh(); invalidate(); main.postDelayed(this, 1000) } }
    private var scroll = 0f
    private var scroll0 = 0f
    private val expanded = HashSet<String>()
    private var slide: String? = null
    private var slideX = 0f
    private var bright = Sys.brightness(svc)
    private var vol = Sys.volume(svc)

    init {
        isFocusableInTouchMode = true
        Hub.listen(again)
        Cfg.listen(relook)
        Sys.watchTorch(svc) { invalidate() }
        main.post(beat)
    }

    fun stop() {
        anim?.cancel()
        main.removeCallbacks(beat)
        Hub.unlisten(again)
        Cfg.unlisten(relook)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) { settle(0f); return true }
        return super.dispatchKeyEvent(e)
    }

    // ---------- opening and closing ----------

    fun pull(d: Float) { anim?.cancel(); open = (d / (height.coerceAtLeast(1600) * .36f)).coerceIn(0f, 1f); host.blur(open); invalidate() }
    fun release(d: Float) = settle(if (d > height.coerceAtLeast(1600) * .09f) 1f else 0f)

    fun settle(to: Float) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(open, to).apply {
            duration = (120 + 260 * abs(to - open)).toLong()
            interpolator = PathInterpolator(.22f, .9f, .28f, 1f)
            addUpdateListener { open = it.animatedValue as Float; host.blur(open); invalidate(); if (to == 0f && open <= .002f) post { host.gone() } }
            start()
        }
    }

    override fun paint() {
        val a = open
        p.see = behind
        if (behind) p.k.drawColor((if (p.look.dark) 0x66060A1A else 0x66F4F7FC).alpha(a))
        else {
            val n = p.k.saveLayerAlpha(0f, 0f, 1080f, tall, (min(1f, a * 1.5f) * 255).toInt())
            p.wallpaper(tall, if (notes) .55f else 1f, if (p.look.dark) 0x38060A1A else 0x33F4F7FC)
            p.k.restoreToCount(n)
        }
        zone(0f, 0f, 1080f, tall) { settle(0f) }
        if (a < .12f) return
        val t = ((a - .12f) / .88f).coerceIn(0f, 1f)
        val layer = if (t < 1f) p.k.saveLayerAlpha(0f, 0f, 1080f, tall, (t * 255).toInt()) else -1
        val dy = (1 - t) * -170f
        p.k.save()
        p.k.translate(0f, dy)
        p.oy = dy
        status()
        if (notes) notifications() else controls()
        p.k.restore()
        p.oy = 0f
        if (layer >= 0) p.k.restoreToCount(layer)
        p.rect(370f, tall - 30, 340f, 10f, 5f, p.look.ink.alpha(.85f * t))
    }

    private fun status() {
        val c = svc
        if (!notes) p.text(Sys.time(), 70f, 70f, 42f, bold = true)
        val b = Sys.battery(c)
        p.battery(944f, 70f, b.pct, b.charging)
        var x = 886f
        if (Sys.airplane(c)) { p.symbol("plane", x, 46f, 48f); x -= 58 }
        if (Sys.onWifi(c)) { p.symbol("wifi", x, 45f, 48f); x -= 58 }
        if (!Sys.airplane(c)) { p.symbol("signal", x, 45f, 48f); x -= 58 }
        if (Sys.dnd(c)) p.symbol("moon", x, 47f, 44f)
    }

    // ---------- notifications ----------

    private fun ago(t: Long): String { val m = (System.currentTimeMillis() - t) / 60000; return if (m < 1) "now" else if (m < 60) "${m}m" else if (m < 1440) "${m / 60}h" else "${m / 1440}d" }

    private val cards = ArrayList<Pair<Zone, Note>>()

    private fun notifications() {
        cards.clear()
        val groups = Hub.notes.groupBy { it.pkg }.values.toList()
        var total = 640f
        groups.forEach { g -> total += if (g[0].pkg in expanded) g.size * 210f else 210f + min(2, g.size - 1) * 16f }
        scroll = scroll.coerceIn(min(0f, tall - 220 - total), 0f)
        val s = scroll
        p.text(Sys.date(), 540f, 236 + s * .9f, 48f, 1, true)
        p.glassText(Sys.time(), 540f, 400 + s * .9f, 230f)
        var y = 570f + s
        p.text(if (groups.isEmpty()) "No notifications" else "Notifications", 62f, y, 40f, bold = true)
        if (Hub.service == null) p.text("Turn on Notification access in NexaOS", 62f, y + 60, 32f, a = .8f)
        if (Hub.notes.any { it.clearable }) {
            p.glass(826f, y - 38, 192f, 76f, 38f)
            p.text("Clear", 922f, y, 32f, 1, true)
            zone(806f, y - 60, 232f, 120f) { Hub.clear() }
        }
        y += 74
        for (g in groups) {
            val many = g.size > 1 && g[0].pkg !in expanded
            if (many) {
                for (i in min(2, g.size - 1) downTo 1) if (y < tall) p.glass(40f + i * 34, y + i * 16, 1000f - i * 68, 190f, 62f, a = .55f)
                card(g[0], y, g.size) { expanded.add(g[0].pkg); invalidate() }
                y += 210f + min(2, g.size - 1) * 16f
            } else g.forEach { n -> card(n, y, 1) { Hub.open(svc, n); settle(0f) }; y += 210f }
        }
    }

    private fun card(n: Note, y: Float, count: Int, tap: () -> Unit) {
        if (y > tall || y < -200) return
        val dx = if (slide == n.key) slideX else 0f
        val a = (1 - abs(dx) / 900f).coerceIn(0f, 1f)
        p.glass(40f + dx, y, 1000f, 190f, 62f, white = if (p.look.dark) .02f else .08f, a = a)
        p.icon(IconKey(n.pkg), 72f + dx, y + 41, 108f, a)
        val w = p.measure(ago(n.time), 28f)
        p.text(ago(n.time), 1000f + dx, y + 54, 28f, 2, a = .75f * a)
        p.text(n.title, 212f + dx, y + 54, 36f, bold = true, a = a, max = 750f - w)
        p.text(n.text, 212f + dx, y + 104, 32f, a = .95f * a, max = 780f)
        p.text(if (count > 1) "${n.app}  ·  ${count - 1} more" else n.app, 212f + dx, y + 148, 27f, a = .7f * a, max = 780f)
        zone(40f, y, 1000f, 190f, tap)
        if (count == 1 && n.clearable) cards.add(zones.last() to n)
    }

    // ---------- control centre ----------

    private val c = 222f
    private val g = 36f
    private val m = 42f
    private fun cx(i: Int) = m + i * (c + g)
    private fun cy(i: Float) = 210f + i * (c + g)

    private fun round(x: Float, y: Float, s: Float, sym: String, on: Boolean, col: Int, tap: () -> Unit) {
        if (on) { p.glass(x, y, s, s, s / 2, on = col); p.symbol(sym, x + s * .24f, y + s * .24f, s * .52f, Color.WHITE) }
        else { p.glass(x, y, s, s, s / 2, white = .06f, deep = true); p.symbol(sym, x + s * .24f, y + s * .24f, s * .52f) }
        zone(x, y, s, s) { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); tap() }
    }

    private fun controls() {
        val s = svc
        val big = 2 * c + g
        // connections: Android lets apps show these, and its own sheet changes them
        p.glass(cx(0), cy(0f), big, big, 110f, deep = true)
        val q = 186f
        val o = 36f
        val a0 = cx(0) + o
        val a1 = cx(0) + big - o - q
        val b0 = cy(0f) + o
        val b1 = cy(0f) + big - o - q
        round(a0, b0, q, "plane", Sys.airplane(s), 0xFFFF9500.toInt()) { host.then { Sys.open(s, Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS), Intent(Settings.ACTION_WIRELESS_SETTINGS)) } }
        round(a1, b0, q, "transfer", Sys.dataOn(s) && !Sys.airplane(s), 0xFF34C759.toInt()) { host.then { Sys.openData(s) } }
        round(a0, b1, q, "wifi", Sys.wifiOn(s), 0xFF0A84FF.toInt()) { host.then { Sys.openWifi(s) } }
        round(a1, b1, q, "bluetooth", Sys.bluetooth(s), 0xFF0A84FF.toInt()) { host.then { Sys.open(s, Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } }

        player(cx(2), cy(0f), big)

        round(cx(0), cy(2f), c, "updater", !Sys.rotationLocked(s), 0xFF34C759.toInt()) { if (!Sys.canWrite(s)) host.then { Sys.askWrite(s) } else { Sys.toggleRotation(s); invalidate() } }
        round(cx(1), cy(2f), c, if (p.look.dark) "moon" else "display_sun", p.look.dark, 0xFF5E5CE6.toInt()) { Cfg.mode = if (p.look.dark) 1 else 2 }
        // Focus
        val f = Sys.dnd(s)
        if (f) p.glass(cx(0), cy(3f), big, c, c / 2, on = 0xFF5E5CE6.toInt()) else p.glass(cx(0), cy(3f), big, c, c / 2, deep = true)
        val fc = if (f) Color.WHITE else p.look.ink
        p.symbol("dnd", cx(0) + 46, cy(3f) + 61, 100f, fc)
        p.text("Focus", cx(0) + 172, cy(3f) + 88, 38f, bold = true, c = fc)
        p.text(if (f) "On" else "Off", cx(0) + 172, cy(3f) + 138, 31f, c = fc, a = .85f)
        zone(cx(0), cy(3f), big, c) { val n = s.getSystemService(android.app.NotificationManager::class.java); if (!n.isNotificationPolicyAccessGranted) host.then { Sys.toggleDnd(s) } else { Sys.toggleDnd(s); main.postDelayed({ invalidate() }, 150) } }

        slider(cx(2), cy(2f), "display_sun", bright)
        slider(cx(3), cy(2f), "sound", vol)

        round(cx(0), cy(4f), c, "bolt_torch", Sys.torch, 0xFFFFCC00.toInt()) { Sys.toggleTorch(s) }
        round(cx(1), cy(4f), c, "hourglass", false, 0) { host.then { Sys.openTimer(s) } }
        round(cx(2), cy(4f), c, "calculator", false, 0) { host.then { Sys.openCalculator(s) } }
        round(cx(3), cy(4f), c, "camera", false, 0) { host.then { Sys.openCamera(s) } }
        round(cx(0), cy(5f), c, "scanner", false, 0) { if (Build.VERSION.SDK_INT >= 28) host.action(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT) }
        round(cx(1), cy(5f), c, "lock", false, 0) { if (Build.VERSION.SDK_INT >= 28) host.action(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) }
        power(cx(2), cy(5f))
        round(cx(3), cy(5f), c, "settings", false, 0) { host.then { s.startActivity(Intent(s, CustomiseActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }

        val y = cy(6f) + 10
        p.glass(300f, y, 480f, 92f, 46f, deep = true)
        p.text("Android quick settings", 540f, y + 46, 32f, 1)
        zone(300f, y, 480f, 92f) { host.action(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) }
    }

    private fun power(x: Float, y: Float) {
        p.glass(x, y, c, c, c / 2, white = .06f, deep = true)
        p.arc(x + c / 2, y + c / 2 + 4, 42f, 9f, -52f, 284f, p.look.ink)
        p.rect(x + c / 2 - 4.5f, y + c / 2 - 54, 9f, 50f, 4.5f, p.look.ink)
        zone(x, y, c, c) { host.action(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG) }
    }

    private fun player(x: Float, y: Float, w: Float) {
        p.glass(x, y, w, w, 110f, deep = true)
        val t = media.title
        val art = media.art
        if (art != null) {
            p.k.save()
            val path = android.graphics.Path().apply { addRoundRect(x + 44, y + 44, x + 174, y + 174, 32f, 32f, android.graphics.Path.Direction.CW) }
            p.k.clipPath(path)
            p.image(art, x + 44, y + 44, 130f, 130f)
            p.k.restore()
        } else p.icon(IconKey("com.miui.player"), x + 44, y + 44, 130f)
        p.text(t ?: "Not playing", x + 44, y + 228, 36f, bold = true, max = w - 88)
        p.text(if (t == null) "Play something to see it here" else media.artist, x + 44, y + 278, 29f, a = .8f, max = w - 88)
        zone(x, y, w, 300f) { if (t != null) host.then { media.open() } }
        val cy = y + 382
        val k = p.look.ink.alpha(if (t == null) .4f else 1f)
        val l = x + 96
        p.poly(k, l + 22, cy - 26, l - 8, cy, l + 22, cy + 26)
        p.poly(k, l - 6, cy - 26, l - 36, cy, l - 6, cy + 26)
        val r = x + w - 96
        p.poly(k, r - 22, cy - 26, r + 8, cy, r - 22, cy + 26)
        p.poly(k, r + 6, cy - 26, r + 36, cy, r + 6, cy + 26)
        val mid = x + w / 2
        if (media.playing) { p.rect(mid - 28, cy - 36, 19f, 72f, 7f, k); p.rect(mid + 9, cy - 36, 19f, 72f, 7f, k) }
        else p.poly(k, mid - 24, cy - 38, mid + 38, cy, mid - 24, cy + 38)
        zone(l - 70, cy - 60, 130f, 120f) { media.previous(); later() }
        zone(mid - 65, cy - 60, 130f, 120f) { media.toggle(); later() }
        zone(r - 60, cy - 60, 130f, 120f) { media.next(); later() }
    }

    private fun later() { main.postDelayed({ media.refresh(); invalidate() }, 250) }

    private fun slider(x: Float, y: Float, sym: String, v: Float) {
        val h = 2 * c + g
        p.glass(x, y, c, h, 104f, deep = true)
        val path = android.graphics.Path().apply { addRoundRect(x, y, x + c, y + h, 104f, 104f, android.graphics.Path.Direction.CW) }
        p.k.save()
        p.k.clipPath(path)
        p.rect(x, y + h * (1 - v), c, h * v, 0f, if (p.look.dark) 0xEBFFFFFF.toInt() else Color.WHITE)
        p.k.restore()
        p.symbol(sym, x + c / 2 - 44, y + h - 132, 88f, if (v > .2f) 0xFF3A4152.toInt() else p.look.ink)
    }

    private fun sliderAt(x: Float, y: Float): Int {
        if (notes || open < 1f || y < cy(2f) || y > cy(2f) + 2 * c + g) return 0
        return if (x in cx(2)..cx(2) + c) 1 else if (x in cx(3)..cx(3) + c) 2 else 0
    }

    // ---------- touch ----------

    private var mode = 0 // 0 deciding, 1 scroll, 2 slide a card, 3 close, 4 slider
    private var which = 0
    private var from = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (width == 0) return true
        val x = e.x / u
        val y = e.y / u
        track(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x; downY = y; scroll0 = scroll; mode = 0; base = open
                which = sliderAt(x, y)
                from = if (which == 1) bright else vol
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - downX
                val dy = y - downY
                if (mode == 0 && far(x, y)) mode = when {
                    which == 1 && !Sys.canWrite(svc) -> { host.then { Sys.askWrite(svc) }; 9 }
                    which != 0 -> 4
                    notes && abs(dx) > abs(dy) && cards.any { (z, _) -> downX >= z.l && downX <= z.r && downY >= z.t && downY <= z.b } -> {
                        slide = cards.last { (z, _) -> downX >= z.l && downX <= z.r && downY >= z.t && downY <= z.b }.second.key; 2
                    }
                    // Swiping up from the bottom, or anywhere on the Control Centre, closes the panel.
                    dy < 0 && (!notes || downY > tall - 190 || Hub.notes.isEmpty()) -> 3
                    notes -> 1
                    else -> 9
                }
                when (mode) {
                    1 -> { scroll = scroll0 + dy; invalidate() }
                    2 -> { slideX = dx; invalidate() }
                    3 -> { open = (base + dy / 1100f).coerceIn(0f, 1f); host.blur(open); invalidate() }
                    4 -> {
                        val v = (from - dy / (2 * c + g)).coerceIn(0f, 1f)
                        if (which == 1) { bright = v; Sys.setBrightness(svc, v) } else { vol = v; Sys.setVolume(svc, v) }
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val (vx, vy) = speed()
                when (mode) {
                    0 -> if (e.actionMasked == MotionEvent.ACTION_UP && which == 0) hit(x, y)?.tap?.invoke()
                    1 -> if (abs(vy) > 300) fling(vy)
                    2 -> {
                        val n = Hub.notes.firstOrNull { it.key == slide }
                        if (n != null && (abs(slideX) > 380 || abs(vx) > 1500)) { val to = if (slideX > 0) 1100f else -1100f; move(slideX, to) { slideX = it; if (it == to) { Hub.dismiss(n) } } }
                        else move(slideX, 0f) { slideX = it }
                    }
                    3 -> settle(if (vy < -600 || open < .72f) 0f else 1f)
                }
                mode = 0
            }
        }
        return true
    }

    private var mv: ValueAnimator? = null
    private fun fling(v: Float) = move(scroll, scroll + v * .3f) { scroll = it }
    private fun move(a: Float, b: Float, f: (Float) -> Unit) {
        mv?.cancel()
        mv = ValueAnimator.ofFloat(a, b).apply {
            duration = 320
            interpolator = PathInterpolator(.2f, .8f, .3f, 1f)
            addUpdateListener { f(it.animatedValue as Float); invalidate() }
            start()
        }
    }
}
