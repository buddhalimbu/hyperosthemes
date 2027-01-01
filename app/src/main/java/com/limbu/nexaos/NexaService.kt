package com.limbu.nexaos

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.limbu.topisland.IslandAccessibilityService
import com.limbu.topisland.IslandHooks
import com.limbu.topisland.TopIslandApp

class NexaApp : TopIslandApp() {
    override fun onCreate() {
        IslandHooks.listenerClass = NexaListener::class.java
        super.onCreate()
        Cfg.init(this)
        Fonts.init(this)
    }
}

/** One service for everything that must sit above other apps: the panels, and Top Island on top of them. */
class NexaService : IslandAccessibilityService() {
    companion object { var me: NexaService? = null; private set }

    lateinit var panels: PanelHost
        private set
    private val main = Handler(Looper.getMainLooper())
    private val again: () -> Unit = { panels.update() }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> { panels.close(false); panels.update(); for (t in longArrayOf(700, 1800, 5500)) main.postDelayed(lockSoon, t) }
                Intent.ACTION_SCREEN_ON -> { lockSoon.run(); main.postDelayed({ panels.update() }, 300) }
                Intent.ACTION_USER_PRESENT -> { main.removeCallbacks(lockSoon); LockActivity.finishAll(); for (x in longArrayOf(150, 900)) main.postDelayed({ panels.update() }, x) }
            }
        }
    }

    override fun onServiceConnected() {
        panels = PanelHost(this)
        panels.update()          // first, so that the island's window is added above it
        super.onServiceConnected()
        me = this
        registerReceiver(screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) })
        Cfg.listen(again)
        Sys.watchTorch(this) {}
        // Get the wallpaper, blur and icon list ready, so the first swipe is not slow.
        val s = android.graphics.Point().also { @Suppress("DEPRECATION") getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealSize(it) }
        Thread { try { Icons.init(this); Look.get(this, minOf(s.x, s.y), maxOf(s.x, s.y)) } catch (_: Throwable) {} }.start()
    }

    private val kg by lazy { getSystemService(KeyguardManager::class.java) }
    private val lockSoon = Runnable { showLock() }

    /** Waits until Android has really locked the phone, so that its own lock screen is always behind this one. */
    private fun showLock() {
        if (!Cfg.lock || LockActivity.showing || !kg.isKeyguardLocked) return
        // Never cover a phone call.
        if (getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL) return
        try {
            startActivity(Intent(this, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION))
        } catch (_: Exception) {
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::panels.isInitialized) return
        panels.close(false)
        main.postDelayed({ panels.update() }, 200)
    }

    override fun onDestroy() {
        me = null
        Cfg.unlisten(again)
        try { unregisterReceiver(screen) } catch (_: Exception) {}
        if (::panels.isInitialized) panels.destroy()
        super.onDestroy()
    }
}
