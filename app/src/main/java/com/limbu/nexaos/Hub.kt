package com.limbu.nexaos

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.StatusBarNotification
import com.limbu.topisland.IslandNotificationListener
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** One card in the notification panel. */
class Note(
    val key: String, val pkg: String, val app: String, val title: String, val text: String,
    val time: Long, val intent: PendingIntent?, val autoCancel: Boolean, val clearable: Boolean, val private: Boolean,
)

/** Current notifications, shared by the panel, the lock screen and the badges. */
object Hub {
    private val main = Handler(Looper.getMainLooper())
    var notes: List<Note> = emptyList()
        private set
    var service: NexaListener? = null
    private val listeners = LinkedHashSet<() -> Unit>()

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }

    fun set(n: List<Note>) {
        main.post {
            notes = n
            listeners.toList().forEach { it() }
        }
    }

    fun count(pkg: String): Int = notes.count { it.pkg == pkg && it.clearable }

    fun dismiss(n: Note) { try { service?.cancelNotification(n.key) } catch (_: Exception) {} }
    fun clear() { try { service?.cancelAllNotifications() } catch (_: Exception) {} }

    fun open(c: Context, n: Note) {
        val pi = n.intent
        if (pi == null) { Sys.launch(c, n.pkg); return }
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val o = android.app.ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(c, 0, null, null, null, null, o.toBundle())
            } else pi.send()
            if (n.autoCancel) dismiss(n)
        } catch (_: Exception) {
            Sys.launch(c, n.pkg)
        }
    }
}

/** Android gives the app one notification listener: it feeds Top Island first, then the panel. */
class NexaListener : IslandNotificationListener() {
    private val names = HashMap<String, String>()
    private val h = Handler(Looper.getMainLooper())
    private val push = Runnable { refresh() }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Hub.service = this
        refresh()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (Hub.service === this) Hub.service = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        soon()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        soon()
    }

    private fun soon() {
        h.removeCallbacks(push)
        h.postDelayed(push, 120)
    }

    private fun refresh() {
        val list = try { activeNotifications?.toList() ?: emptyList() } catch (_: Exception) { return }
        Hub.set(list.mapNotNull { note(it) }.sortedByDescending { it.time })
    }

    private fun note(s: StatusBarNotification): Note? {
        val n = s.notification ?: return null
        if (s.packageName == packageName) return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val x = n.extras
        if (x.containsKey(Notification.EXTRA_MEDIA_SESSION)) return null
        val title = x.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (x.getCharSequence(Notification.EXTRA_TEXT) ?: x.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return null
        val app = names.getOrPut(s.packageName) {
            try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(s.packageName, 0)).toString() } catch (_: Exception) { s.packageName }
        }
        return Note(s.key, s.packageName, app, title.ifEmpty { app }, text.replace('\n', ' '), s.postTime, n.contentIntent,
            n.flags and Notification.FLAG_AUTO_CANCEL != 0, s.isClearable, n.visibility != Notification.VISIBILITY_PUBLIC)
    }
}

/** Reads and changes real phone settings. Nothing here pretends: if Android forbids it, the system page opens. */
object Sys {
    fun launch(c: Context, pkg: String) {
        try {
            c.startActivity((c.packageManager.getLaunchIntentForPackage(pkg) ?: return).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    fun open(c: Context, vararg tries: Intent): Boolean {
        for (i in tries) try {
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        } catch (_: Exception) {
        }
        return false
    }

    fun time(): String = SimpleDateFormat(if (Cfg.clock24) "HH:mm" else "h:mm", Locale.ENGLISH).format(Date())
    fun date(): String = SimpleDateFormat("EEEE, d MMMM", Locale.ENGLISH).format(Date())

    class Battery(val pct: Int, val charging: Boolean)
    fun battery(c: Context): Battery {
        val i = c.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val l = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, 50) ?: 50
        val s = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return Battery(l * 100 / s.coerceAtLeast(1), (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
    }

    private fun caps(c: Context): NetworkCapabilities? = try {
        c.getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) }
    } catch (_: Exception) { null }

    @Suppress("DEPRECATION")
    fun wifiOn(c: Context): Boolean = try { (c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled } catch (_: Exception) { false }
    fun onWifi(c: Context) = caps(c)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    fun dataOn(c: Context): Boolean = Settings.Global.getInt(c.contentResolver, "mobile_data", 0) == 1
    fun airplane(c: Context): Boolean = Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
    fun bluetooth(c: Context): Boolean = try {
        Settings.Global.getInt(c.contentResolver, Settings.Global.BLUETOOTH_ON, 0) == 1 || c.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    } catch (_: Exception) { false }

    fun openWifi(c: Context) = open(c, *(if (Build.VERSION.SDK_INT >= 29) arrayOf(Intent(Settings.Panel.ACTION_WIFI)) else emptyArray()), Intent(Settings.ACTION_WIFI_SETTINGS))
    fun openData(c: Context) = open(c, *(if (Build.VERSION.SDK_INT >= 29) arrayOf(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)) else emptyArray()), Intent(Settings.ACTION_DATA_ROAMING_SETTINGS), Intent(Settings.ACTION_WIRELESS_SETTINGS))

    // ---------- brightness, rotation ----------
    fun canWrite(c: Context) = Settings.System.canWrite(c)
    fun askWrite(c: Context) = open(c, Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${c.packageName}")))

    private fun maxBright(c: Context): Int = try {
        val id = c.resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        if (id != 0) c.resources.getInteger(id).coerceAtLeast(255) else 255
    } catch (_: Exception) { 255 }

    /** The eye sees brightness as a curve, so the slider uses a square. */
    fun brightness(c: Context): Float = try {
        kotlin.math.sqrt(Settings.System.getInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS).toFloat() / maxBright(c)).coerceIn(0f, 1f)
    } catch (_: Exception) { .5f }

    fun setBrightness(c: Context, v: Float) {
        if (!canWrite(c)) return
        try {
            Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (v * v * maxBright(c)).roundToInt().coerceAtLeast(1))
        } catch (_: Exception) {
        }
    }

    fun rotationLocked(c: Context) = Settings.System.getInt(c.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 0
    fun toggleRotation(c: Context) {
        if (!canWrite(c)) { askWrite(c); return }
        Settings.System.putInt(c.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (rotationLocked(c)) 1 else 0)
    }

    // ---------- sound ----------
    private fun am(c: Context) = c.getSystemService(AudioManager::class.java)
    fun volume(c: Context): Float = am(c).let { it.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / it.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    fun setVolume(c: Context, v: Float) = try { am(c).let { it.setStreamVolume(AudioManager.STREAM_MUSIC, (v * it.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt(), 0) } } catch (_: Exception) {}

    fun dnd(c: Context) = c.getSystemService(NotificationManager::class.java).currentInterruptionFilter.let { it > NotificationManager.INTERRUPTION_FILTER_ALL }
    fun toggleDnd(c: Context) {
        val n = c.getSystemService(NotificationManager::class.java)
        if (!n.isNotificationPolicyAccessGranted) { open(c, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)); return }
        n.setInterruptionFilter(if (dnd(c)) NotificationManager.INTERRUPTION_FILTER_ALL else NotificationManager.INTERRUPTION_FILTER_PRIORITY)
    }

    // ---------- torch ----------
    var torch = false
        private set
    private var torchId: String? = null
    private var torchWatch = false
    fun watchTorch(c: Context, changed: () -> Unit) {
        if (torchWatch) return
        torchWatch = true
        try {
            val cm = c.getSystemService(CameraManager::class.java)
            torchId = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            cm.registerTorchCallback(object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(id: String, on: Boolean) { if (id == torchId) { torch = on; changed() } }
            }, Handler(Looper.getMainLooper()))
        } catch (_: Exception) {
        }
    }
    fun toggleTorch(c: Context) { try { torchId?.let { c.getSystemService(CameraManager::class.java).setTorchMode(it, !torch) } } catch (_: Exception) {} }

    fun openCamera(c: Context) = open(c, Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
    fun openTimer(c: Context) = open(c, Intent(android.provider.AlarmClock.ACTION_SHOW_TIMERS), Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS))
    fun openCalculator(c: Context) {
        val known = listOf("com.miui.calculator", "com.google.android.calculator", "com.android.calculator2", "com.sec.android.app.popupcalculator")
        (known.firstOrNull { c.packageManager.getLaunchIntentForPackage(it) != null })?.let { launch(c, it); return }
        open(c, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR))
    }

    fun nextAlarm(c: Context): String? = try {
        c.getSystemService(android.app.AlarmManager::class.java).nextAlarmClock?.let {
            SimpleDateFormat(if (Cfg.clock24) "EEE HH:mm" else "EEE h:mm a", Locale.ENGLISH).format(Date(it.triggerTime))
        }
    } catch (_: Exception) { null }

    // ---------- weather (Open-Meteo, no key, only the town name you typed is sent) ----------
    class Weather(val temp: Int, val code: Int, val hi: Int, val lo: Int, val place: String) {
        val words: String get() = when (code) {
            0 -> "Clear"; 1, 2 -> "Partly cloudy"; 3 -> "Cloudy"; 45, 48 -> "Fog"
            in 51..57 -> "Drizzle"; in 61..67, in 80..82 -> "Rain"; in 71..77, 85, 86 -> "Snow"; in 95..99 -> "Thunderstorm"; else -> "—"
        }
    }
    fun weather(): Weather? = try {
        JSONObject(Cfg.weather).let { Weather(it.getInt("t"), it.getInt("c"), it.getInt("h"), it.getInt("l"), it.getString("p")) }
    } catch (_: Exception) { null }

    private var busy = false
    fun refreshWeather(force: Boolean = false, done: (Boolean) -> Unit = {}) {
        val city = Cfg.city
        if (city.isBlank() || busy || (!force && System.currentTimeMillis() - Cfg.weatherAt < 45 * 60_000)) return
        busy = true
        Thread {
            val r = try {
                val g = JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + URLEncoder.encode(city, "UTF-8"))).getJSONArray("results").getJSONObject(0)
                val f = JSONObject(get("https://api.open-meteo.com/v1/forecast?latitude=${g.getDouble("latitude")}&longitude=${g.getDouble("longitude")}" +
                    "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&timezone=auto"))
                val n = f.getJSONObject("current")
                val d = f.getJSONObject("daily")
                JSONObject().put("t", n.getDouble("temperature_2m").roundToInt()).put("c", n.getInt("weather_code"))
                    .put("h", d.getJSONArray("temperature_2m_max").getDouble(0).roundToInt()).put("l", d.getJSONArray("temperature_2m_min").getDouble(0).roundToInt())
                    .put("p", g.getString("name")).toString()
            } catch (_: Exception) { null }
            Handler(Looper.getMainLooper()).post {
                busy = false
                if (r != null) { Cfg.weatherAt = System.currentTimeMillis(); Cfg.weather = r }
                done(r != null)
            }
        }.start()
    }

    private fun get(u: String): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 12000
        c.readTimeout = 12000
        return try { c.inputStream.bufferedReader().use { it.readText() } } finally { c.disconnect() }
    }
}

/** The song that is playing, with real controls. */
class Media(private val c: Context) {
    private var ctl: MediaController? = null
    fun refresh() {
        ctl = try {
            val l = c.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(c, NexaListener::class.java))
            l.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: l.firstOrNull { it.metadata != null }
        } catch (_: Exception) { null }
    }
    val playing: Boolean get() = ctl?.playbackState?.state == PlaybackState.STATE_PLAYING
    val title: String? get() = ctl?.metadata?.let { it.getString(MediaMetadata.METADATA_KEY_TITLE) ?: it.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) }
    val artist: String get() = ctl?.metadata?.let { it.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: it.getString(MediaMetadata.METADATA_KEY_ALBUM) }.orEmpty()
    val art: Bitmap? get() = ctl?.metadata?.let { it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: it.getBitmap(MediaMetadata.METADATA_KEY_ART) }
    fun toggle() { ctl?.transportControls?.let { if (playing) it.pause() else it.play() } }
    fun next() { ctl?.transportControls?.skipToNext() }
    fun previous() { ctl?.transportControls?.skipToPrevious() }
    fun open() { ctl?.packageName?.let { Sys.launch(c, it) } }
}
