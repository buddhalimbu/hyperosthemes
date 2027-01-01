package com.limbu.topisland

import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityEvent
import java.io.File

/*
 * Empty stand-ins, used when the private Top Island module (island/) is not in this folder.
 * They keep the rest of the app building and working. They draw no island.
 */

open class TopIslandApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { file(this).writeText(e.stackTraceToString()) } catch (_: Exception) {}
            before?.uncaughtException(t, e)
        }
    }

    companion object {
        private fun file(c: Context) = File(c.filesDir, "last_crash.txt")
        fun lastCrash(context: Context): String? = try { file(context).takeIf { it.exists() }?.readText() } catch (_: Exception) { null }
        fun clearCrash(context: Context) { file(context).delete() }
    }
}

object IslandHooks { @JvmField var listenerClass: Class<*> = IslandNotificationListener::class.java }

open class IslandAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}

open class IslandNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {}
    override fun onListenerDisconnected() {}
    override fun onNotificationPosted(sbn: StatusBarNotification?) {}
    override fun onNotificationRemoved(sbn: StatusBarNotification?) {}
}

class IslandController { fun bringToFront(force: Boolean = false) {} }

object IslandHost {
    var controller: IslandController? = null
    fun topLayerEnabledInSettings(context: Context): Boolean =
        (Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .split(':').any { it.startsWith(context.packageName + "/") }
}
