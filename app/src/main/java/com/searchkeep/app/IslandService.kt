package com.searchkeep.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Preferences for the Dynamic Island feature. Kept in native SharedPreferences so
 * the overlay WebView (a separate WebView profile with no localStorage sharing
 * with the main app) can rely on them.
 */
object IslandPrefs {
    const val PREFS = "sk_island_prefs"
    val MODULES = setOf("music", "volume", "alerts", "battery")

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", false)
    fun setEnabled(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("enabled", v).apply()

    fun askedPrompt(ctx: Context) = prefs(ctx).getBoolean("asked_prompt", false)
    fun setAskedPrompt(ctx: Context) = prefs(ctx).edit().putBoolean("asked_prompt", true).apply()

    fun module(ctx: Context, key: String) = prefs(ctx).getBoolean(key, true)
    fun setModule(ctx: Context, key: String, v: Boolean) = prefs(ctx).edit().putBoolean(key, v).apply()

    fun align(ctx: Context) = prefs(ctx).getString("align", "auto") ?: "auto"
    fun setAlign(ctx: Context, v: String) =
        prefs(ctx).edit().putString("align", if (v in listOf("auto", "center", "left", "right")) v else "auto").apply()

    fun nudge(ctx: Context) = prefs(ctx).getInt("nudge", 0)
    fun setNudge(ctx: Context, v: Int) = prefs(ctx).edit().putInt("nudge", v.coerceIn(-12, 12)).apply()

    /** True when the user granted Notification Listener access (music + alert sensing). */
    fun notifAccessGranted(ctx: Context): Boolean = try {
        NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    } catch (_: Exception) {
        false
    }
}

/**
 * Quick notes captured from the island drawer. Stored in an internal JSON file and
 * drained into the main app's notes storage by the runtime shell script the next
 * time the app is opened — the original design itself is never modified.
 */
object QuickNoteStore {
    private val lock = Any()
    private fun file(ctx: Context) = File(ctx.filesDir, "island_notes.json")

    fun add(ctx: Context, text: String) {
        if (text.isBlank()) return
        synchronized(lock) {
            val arr = read(ctx)
            arr.put(text)
            file(ctx).writeText(arr.toString())
        }
    }

    /** Returns and clears the pending quick notes. */
    fun drain(ctx: Context): List<String> {
        synchronized(lock) {
            val arr = read(ctx)
            val out = (0 until arr.length()).map { arr.getString(it) }
            if (out.isNotEmpty()) file(ctx).writeText("[]")
            return out
        }
    }

    private fun read(ctx: Context): JSONArray = try {
        JSONArray(file(ctx).readText())
    } catch (_: Exception) {
        JSONArray()
    }
}

/**
 * The Dynamic Island overlay.
 *
 * The user's phone model is unknown to the app, so instead of hard-coding a
 * position the island reads the real [android.graphics.Rect] cutout / camera
 * hole of the device and centers itself on it (status-bar middle when there is
 * no cutout), and every module the island can show requires the user to grant
 * the corresponding Android permission first:
 *
 *  - `SYSTEM_ALERT_WINDOW` ("Display over other apps") — required for the
 *    island to appear at all; requested from [MainActivity].
 *  - Notification access (a NotificationListenerService, see [IslandMediaListener])
 *    — required for music sensing and alert surfacing.
 *
 * The island UI is a WebView rendering `assets/island.html` (a new file — the
 * frozen design parts stay byte-identical). Tapping the pill expands the
 * overlay window downward; swiping horizontally hides it until the next
 * device event brings it back.
 */
class IslandOverlayService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var webView: WebView
    private var windowManager: WindowManager? = null
    private var added = false
    private var expanded = false
    private var hideUntil = 0L
    private var lastVolumeEvent = 0L

    // last known device state, re-served to the island after (re)load
    @Volatile private var batteryLevel = -1
    @Volatile private var batteryCharging = false
    @Volatile private var mediaJson: JSONObject? = null
    @Volatile private var mediaTitle: String = ""
    @Volatile private var mediaArtist: String = ""
    @Volatile private var mediaPlaying = false

    companion object {
        const val ACTION_STOP = "com.searchkeep.app.island.STOP"
        const val NOTIF_CHANNEL = "dynamic_island"
        const val NOTIF_ID = 4100

        /** Running instance, used by the media listener (same process). */
        @Volatile var instance: IslandOverlayService? = null

        // island geometry in dp (CSS px in the island WebView map to dp)
        const val PILL_W = 128f
        const val PILL_H = 38f
        const val DRAWER_W = 348f
        const val GAP = 10f
        const val MARGIN = 8f
    }

    // ---------------------------------------------------------------- service

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !IslandPrefs.enabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground()
        if (!Settings.canDrawOverlays(this)) {
            // permission revoked after grant — nothing we can do from here
            stopSelf()
            return START_NOT_STICKY
        }
        mainHandler.post { createIslandViewIfNeeded() }
        return START_STICKY
    }

    private fun startAsForeground() {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, IslandOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, NOTIF_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle("SearchKeep Dynamic Island")
            .setContentText("Island active — tap the pill to expand, swipe it to hide")
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp)
            .addAction(0, "Turn off", stop)
            .setColor(0xFF64B5F6.toInt())
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) {
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        ServiceCompat.startForeground(this, NOTIF_ID, n, type)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(NOTIF_CHANNEL, "Dynamic Island", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Keeps the Dynamic Island overlay alive"
                    setShowBadge(false)
                }
            )
        }
    }

    override fun onDestroy() {
        instance = null
        hideHandler.removeCallbacksAndMessages(null)
        mainHandler.post {
            runCatching {
                if (added) windowManager?.removeView(webView)
                webView.destroy()
            }
        }
        runCatching { unregisterReceiver(volumeReceiver) }
        runCatching { unregisterReceiver(batteryReceiver) }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- island view

    private fun createIslandViewIfNeeded() {
        if (added || !Settings.canDrawOverlays(this)) return
        if (!::webView.isInitialized) {
            val assetLoader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
                .build()
            webView = WebView(this).apply {
                setBackgroundColor(Color.TRANSPARENT)
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?, request: android.webkit.WebResourceRequest?
                    ) = request?.url?.let { assetLoader.shouldInterceptRequest(it) }
                }
                addJavascriptInterface(IslandBridge(this@IslandOverlayService), "IslandBridge")
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                }
            }
            webView.loadUrl("https://${MainActivity.DEFAULT_DOMAIN}/assets/island.html")
        }
        attachOverlay()
        registerSensors()
        pushInitial()
    }

    private fun windowParams(width: Int, height: Int, x: Int, y: Int, focusable: Boolean): WindowManager.LayoutParams {
        val p = WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE),
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        p.x = x
        p.y = y
        if (Build.VERSION.SDK_INT >= 31) {
            // Liquid glass: system blur behind the island window where the
            // device supports cross-window blur; degrades to translucency.
            runCatching {
                p.setBlurBehindRadius((20 * density()).toInt())
                p.flags = p.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            }
        }
        return p
    }

    private fun attachOverlay() {
        val g = geometry(expanded)
        val p = windowParams(g.w, g.h, g.x, g.y, focusable = expanded)
        runCatching {
            windowManager?.addView(webView, p)
            added = true
        }
    }

    /** Recomputes size/position and updates the overlay window. */
    private fun relayout(expand: Boolean) {
        expanded = expand
        if (!added) return
        val g = geometry(expanded)
        val p = windowParams(g.w, g.h, g.x, g.y, focusable = expanded)
        runCatching { windowManager?.updateViewLayout(webView, p) }
    }

    // ---------------------------------------------------------------- geometry

    private fun density(): Float = resources.displayMetrics.density

    private fun screenPx(): Point {
        val wm = windowManager
            ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager)
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            Point(b.width(), b.height())
        } else {
            @Suppress("DEPRECATION")
            val d = wm.defaultDisplay
            val pt = Point()
            @Suppress("DEPRECATION")
            d.getRealSize(pt)
            pt
        }
    }

    /** The real camera cutout / punch-hole of this device, or null. */
    private fun cutoutRect(): Rect? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            @Suppress("DEPRECATION")
            windowManager?.defaultDisplay?.cutout?.boundingRects
                ?.firstOrNull { !it.isEmpty }
        } else null
    } catch (_: Exception) {
        null
    }

    private fun statusBarPx(): Int = try {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) resources.getDimensionPixelSize(id) else (24 * density()).toInt()
    } catch (_: Exception) {
        (24 * density()).toInt()
    }

    private data class Geo(val w: Int, val h: Int, val x: Int, val y: Int)

    /**
     * Positions the island window. Horizontal anchor follows the user's
     * alignment choice; `auto` centers the pill on the device's actual camera
     * cutout (falling back to screen center when there is none). Vertical
     * anchor is the cutout/status-bar center plus the user's nudge.
     */
    private fun geometry(expanded: Boolean): Geo {
        val dm = density()
        val screen = screenPx()
        val cutout = cutoutRect()
        val sb = statusBarPx()

        val w = ((if (expanded) DRAWER_W else PILL_W) * dm).toInt()
        val pillH = (PILL_H * dm).toInt()
        val h = if (expanded) ((PILL_H + GAP + 432f).coerceAtMost(480f) * dm).toInt() else pillH

        val cutCx = cutout?.centerX()?.toFloat()
        val centerX: Float = when (val align = IslandPrefs.align(this)) {
            "center" -> screen.x / 2f
            "left" -> MARGIN * dm + w / 2f
            "right" -> screen.x - MARGIN * dm - w / 2f
            else -> cutCx ?: screen.x / 2f // auto
        }
        val centerY = (cutout?.centerY()?.toFloat() ?: (sb / 2f)) + IslandPrefs.nudge(this) * dm

        var x = (centerX - w / 2f).toInt()
        x = x.coerceIn((MARGIN * dm).toInt(), (screen.x - w - MARGIN * dm).toInt().coerceAtLeast((MARGIN * dm).toInt()))
        var y = (centerY - pillH / 2f).toInt()
        y = y.coerceAtLeast(0)
        if (expanded && y + h > screen.y - (MARGIN * dm).toInt()) {
            y = (screen.y - h - (MARGIN * dm).toInt()).coerceAtLeast(0)
        }
        return Geo(w, h, x, y)
    }

    // ---------------------------------------------------------------- sensors

    private var sensorsRegistered = false

    private fun registerSensors() {
        if (sensorsRegistered) return
        sensorsRegistered = true
        runCatching { registerReceiver(volumeReceiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION")) }
        runCatching { registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
        // initial battery
        runCatching {
            val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            readBattery(i)
        }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val stream = intent?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) ?: -1
            if (stream != AudioManager.STREAM_MUSIC && stream != -1) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastVolumeEvent < 250) return
            lastVolumeEvent = now
            pushVolume()
            if (IslandPrefs.module(this@IslandOverlayService, "volume")) unhide()
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { readBattery(intent) }
    }

    private fun readBattery(intent: Intent?) {
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        if (level < 0 || scale <= 0) return
        batteryLevel = level * 100 / scale
        batteryCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        pushBattery()
    }

    private fun audio(): AudioManager = getSystemService(AudioManager::class.java)

    private fun volumePct(): Int {
        val am = audio() ?: return 0
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
    }

    // ---------------------------------------------------------------- events -> island

    private fun pushToIsland(type: String, json: JSONObject?) {
        mainHandler.post {
            if (added && ::webView.isInitialized) {
                webView.evaluateJavascript(
                    "window.__islandPush('$type', ${json?.toString() ?: "null"});", null
                )
            }
        }
    }

    private fun pushVolume() {
        pushToIsland("volume", JSONObject().put("pct", volumePct()))
    }

    private fun pushBattery() {
        pushToIsland(
            "battery",
            JSONObject().put("level", batteryLevel).put("charging", batteryCharging)
        )
    }

    fun onMedia(json: JSONObject?) {
        if (json != null) {
            mediaJson = json
            mediaTitle = json.optString("title", "")
            mediaArtist = json.optString("artist", "")
            mediaPlaying = json.optBoolean("playing", false)
        } else {
            mediaJson = null; mediaTitle = ""; mediaArtist = ""; mediaPlaying = false
        }
        pushToIsland("media", mediaJson)
        if (mediaPlaying && IslandPrefs.module(this, "music")) unhide()
    }

    fun onAlert(app: String, text: String) {
        pushToIsland("alert", JSONObject().put("app", app).put("text", text))
    }

    fun onNotifAccessChanged() {
        pushToIsland("notifAccess", JSONObject().put("granted", IslandPrefs.notifAccessGranted(this)))
    }

    private fun pushInitial() {
        // The island page pulls its full state via IslandBridge.bootstrap()
        // when its script boots, so a fresh push of the latest values is enough.
        pushVolume()
        pushBattery()
        pushToIsland("media", mediaJson)
        pushToIsland(
            "notifAccess",
            JSONObject().put("granted", IslandPrefs.notifAccessGranted(this))
        )
    }

    /** The island page re-reads the full state through [IslandBridge.bootstrap]. */
    @JavascriptInterface
    fun bootstrap(): String {
        val prefsJson = JSONObject()
            .put("music", IslandPrefs.module(this, "music"))
            .put("volume", IslandPrefs.module(this, "volume"))
            .put("alerts", IslandPrefs.module(this, "alerts"))
            .put("battery", IslandPrefs.module(this, "battery"))
            .put("align", IslandPrefs.align(this))
            .put("nudge", IslandPrefs.nudge(this))
        return JSONObject()
            .put("prefs", prefsJson)
            .put("notifAccess", IslandPrefs.notifAccessGranted(this))
            .put("battery", JSONObject().put("level", batteryLevel).put("charging", batteryCharging))
            .put("volume", JSONObject().put("pct", volumePct()))
            .put(
                "media",
                JSONObject()
                    .put("playing", mediaPlaying)
                    .put("title", mediaTitle)
                    .put("artist", mediaArtist)
            )
            .toString()
    }

    // ---------------------------------------------------------------- hide / show

    private val hideHandler = Handler(Looper.getMainLooper())
    private var hideRunnable: Runnable? = null

    fun hideFor(ms: Long) {
        hideUntil = SystemClock.elapsedRealtime() + ms
        mainHandler.post {
            if (added) {
                runCatching { windowManager?.removeView(webView) }
                added = false
            }
        }
        hideRunnable?.let { hideHandler.removeCallbacks(it) }
        val r = Runnable {
            if (IslandPrefs.enabled(this) && Settings.canDrawOverlays(this)) {
                mainHandler.post { if (!added) { attachOverlay(); pushInitial() } }
            }
        }
        hideRunnable = r
        hideHandler.postDelayed(r, ms)
    }

    private fun unhide() {
        if (added) return
        hideUntil = 0
        hideRunnable?.let { hideHandler.removeCallbacks(it) }
        mainHandler.post {
            if (!added && IslandPrefs.enabled(this) && Settings.canDrawOverlays(this)) {
                attachOverlay()
                pushInitial()
            }
        }
    }

    // ---------------------------------------------------------------- JS bridge (island -> native)

    /**
     * Bridge exposed to the island WebView as window.IslandBridge. Every
     * method runs on the WebView's JS bridge thread; UI work is hopped to the
     * main thread internally.
     */
    inner class IslandBridge(private val svc: IslandOverlayService) {

        @JavascriptInterface
        fun bootstrap(): String = svc.bootstrap()

        @JavascriptInterface
        fun saveQuickNote(text: String): String {
            QuickNoteStore.add(svc, text)
            return "saved"
        }

        @JavascriptInterface
        fun setExpanded(on: Int) {
            svc.mainHandler.post { svc.relayout(on == 1) }
        }

        @JavascriptInterface
        fun setPref(key: String, on: Int) {
            if (key in IslandPrefs.MODULES) {
                IslandPrefs.setModule(svc, key, on == 1)
            }
        }

        @JavascriptInterface
        fun setAlign(align: String) {
            IslandPrefs.setAlign(svc, align)
            svc.mainHandler.post { svc.relayout(svc.expanded) }
        }

        @JavascriptInterface
        fun setNudge(dp: Int) {
            IslandPrefs.setNudge(svc, dp)
            svc.mainHandler.post { svc.relayout(svc.expanded) }
        }

        @JavascriptInterface
        fun setVolume(pct: Int) {
            runCatching {
                val am = svc.audio() ?: return
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                am.setStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    (pct.coerceIn(0, 100) * max / 100).coerceIn(0, max), 0
                )
            }
        }

        @JavascriptInterface
        fun mediaAction(action: String) {
            IslandMediaListener.sendAction(action)
        }

        @JavascriptInterface
        fun openMainApp() {
            runCatching {
                svc.startActivity(
                    Intent(svc, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                )
            }
        }

        @JavascriptInterface
        fun openNotifAccess() {
            runCatching {
                svc.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        @JavascriptInterface
        fun hideIsland(ms: Long) {
            svc.hideFor(ms)
        }

        @JavascriptInterface
        fun turnOff() {
            IslandPrefs.setEnabled(svc, false)
            svc.stopSelf()
        }

        @JavascriptInterface
        fun log(msg: String) {
            android.util.Log.d("SearchKeepIsland", msg)
        }
    }
}

/**
 * Starts the island again after a device reboot, when the user has it enabled
 * and still holds the overlay permission.
 */
class IslandBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!IslandPrefs.enabled(context)) return
        if (!Settings.canDrawOverlays(context)) return
        runCatching {
            ContextCompat.startForegroundService(
                context, Intent(context, IslandOverlayService::class.java)
            )
        }
    }
}
