package com.limbu.nexaos

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import java.lang.ref.WeakReference
import kotlin.math.min

/**
 * The themed lock screen. It sits in front of Android's own lock screen and never replaces it:
 * swiping up always hands over to the phone's real PIN, pattern, face or fingerprint check.
 */
class LockActivity : Activity() {
    companion object {
        private var live: WeakReference<LockActivity>? = null
        val showing: Boolean get() = live?.get()?.isFinishing == false
        fun finishAll() { live?.get()?.finish() }
    }

    private lateinit var v: LockView
    private val redraw: () -> Unit = { v.invalidate() }
    private val tick = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { v.invalidate() } }

    @Suppress("DEPRECATION")
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        live = WeakReference(this)
        setShowWhenLocked(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            (if (Cfg.isDark(this)) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
        v = LockView(this)
        setContentView(v)
        Hub.listen(redraw)
        registerReceiver(tick, IntentFilter().apply { addAction(Intent.ACTION_TIME_TICK); addAction(Intent.ACTION_BATTERY_CHANGED) })
        Sys.watchTorch(this) { v.invalidate() }
    }

    override fun onResume() { super.onResume(); v.reset() }

    /**
     * Asks Android for its PIN, pattern or fingerprint screen. If that screen has not appeared
     * after a moment, this page closes itself, so Android's own lock screen is always reachable.
     */
    fun unlock(then: (() -> Unit)? = null) {
        val k = getSystemService(KeyguardManager::class.java)
        if (!k.isKeyguardLocked) { finish(); then?.invoke(); return }
        Log.i("NexaLock", "asking Android to unlock")
        try {
            k.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { Log.i("NexaLock", "unlocked"); finish(); then?.invoke() }
                override fun onDismissCancelled() { Log.i("NexaLock", "cancelled"); v.reset() }
                override fun onDismissError() { Log.i("NexaLock", "error"); finish() }
            })
        } catch (_: Exception) { finish(); return }
        v.postDelayed({ if (!isFinishing && hasWindowFocus()) { Log.i("NexaLock", "no PIN screen appeared, stepping aside"); finish() } }, 1100)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {}

    override fun onDestroy() {
        Hub.unlisten(redraw)
        try { unregisterReceiver(tick) } catch (_: Exception) {}
        if (live?.get() === this) live = null
        super.onDestroy()
    }
}

@SuppressLint("ViewConstructor")
class LockView(private val act: LockActivity) : Canvas1080(act) {
    private var lift = 0f
    fun reset() { lift = 0f; freshLook() }

    override fun paint() {
        p.wallpaper(tall, (lift / 900f).coerceIn(0f, 1f))
        p.k.save()
        p.k.translate(0f, -lift)
        p.oy = -lift
        p.text(Sys.date(), 540f, 262f, 54f, 1, true)
        p.glassText(Sys.time(), 540f, 460f, 320f)
        val b = Sys.battery(act)
        if (b.charging) p.text("${b.pct}% charged", 540f, 660f, 36f, 1)
        val l = Hub.notes.filter { it.clearable }
        val show = l.take(3)
        var y = tall - 420 - show.size * 210f
        for (n in show) {
            p.glass(40f, y, 1000f, 190f, 62f)
            p.icon(IconKey(n.pkg), 72f, y + 41, 108f)
            val hide = Cfg.lockPrivate && n.private
            p.text(if (hide) n.app else n.title, 212f, y + 70, 36f, bold = true, max = 780f)
            p.text(if (hide) "Notification" else n.text, 212f, y + 122, 32f, a = .9f, max = 780f)
            zone(40f, y, 1000f, 190f) { act.unlock { Hub.open(act.applicationContext, n) } }
            y += 210
        }
        if (l.size > 3) p.text("${l.size - 3} more", 540f, tall - 395, 30f, 1, a = .8f)
        val by = tall - 340
        if (Sys.torch) { p.glass(100f, by, 160f, 160f, 80f, on = -1); p.symbol("bolt_torch", 138f, by + 38, 84f, 0xFF121826.toInt()) }
        else { p.glass(100f, by, 160f, 160f, 80f); p.symbol("bolt_torch", 138f, by + 38, 84f) }
        zone(70f, by - 30, 220f, 220f) { Sys.toggleTorch(act) }
        p.glass(820f, by, 160f, 160f, 80f)
        p.symbol("camera", 858f, by + 38, 84f)
        zone(790f, by - 30, 220f, 220f) { Sys.open(act, Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)) }
        p.text("Swipe up to open", 540f, tall - 92, 31f, 1, a = .85f)
        p.rect(370f, tall - 34, 340f, 10f, 5f, p.look.ink.alpha(.85f))
        p.k.restore()
        p.oy = 0f
    }

    private var moved = false
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (width == 0) return true
        val x = e.x / u
        val y = e.y / u
        track(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = x; downY = y; moved = false }
            MotionEvent.ACTION_MOVE -> { if (far(x, y)) moved = true; if (moved) { lift = (downY - y).coerceAtLeast(0f); invalidate() } }
            MotionEvent.ACTION_UP -> {
                if (!moved) { hit(x, y)?.tap?.invoke(); return true }
                if (lift > 340 || (lift > 60 && speed().second < -900)) act.unlock()
                back()
            }
            // Android may take over a swipe that has clearly started: still unlock.
            MotionEvent.ACTION_CANCEL -> { if (lift > 40) act.unlock(); back() }
        }
        return true
    }

    private fun back() {
        ValueAnimator.ofFloat(min(lift, 900f), 0f).apply { duration = 380; addUpdateListener { lift = it.animatedValue as Float; invalidate() }; start() }
    }
}
