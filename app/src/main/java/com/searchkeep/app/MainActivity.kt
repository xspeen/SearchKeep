package com.searchkeep.app

import android.graphics.Color
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.WebBackForwardList
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader

/**
 * Search Keep — native Android shell around the original SearchKeep web design.
 *
 * The design (app/src/main/assets/index.html) is a byte-identical copy of the
 * original HTML and is served through WebViewAssetLoader so it runs on a stable
 * https://appassets.androidplatform.net origin. That gives the app reliable,
 * persistent localStorage — exactly the behavior the design expects in a browser.
 *
 * Platform glue the WebView cannot provide itself is injected at runtime by
 * [ShellScript]: native text-to-speech for "Pronounce"/"Read aloud", real
 * Android notifications for reminders, and the intro-once flow (returning
 * users see only the splash logo, then go straight into the app).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var assetLoader: WebViewAssetLoader
    private lateinit var root: FrameLayout
    private lateinit var tts: TtsSpeaker
    private lateinit var notifier: Notifier

    /**
     * True on WebViews too old to resolve env(safe-area-inset-*): the shell then
     * letterboxes the content with the design's own background color so layout
     * still respects the status/navigation bars. Modern WebViews report the
     * insets to the page itself (viewport-fit=cover) and this stays false.
     */
    @Volatile private var legacySafeAreaFallback = false
    @Volatile private var envSafeAreaSupported = false
    @Volatile private var pendingTopInset = 0
    @Volatile private var pendingBottomInset = 0

    private var pendingFileCallback: android.webkit.ValueCallback<Array<android.net.Uri>>? = null

    private val fileChooser =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = pendingFileCallback
            pendingFileCallback = null
            if (cb == null) return@registerForActivityResult
            val uris = AppChromeClient.parseFileChooserResult(result.resultCode, result.data)
            cb.onReceiveValue(uris)
        }

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notifier.onPermissionResult(granted)
        }

    /* ---- Dynamic Island permission flow ----
       The island is an overlay on an unknown phone model: it needs
       SYSTEM_ALERT_WINDOW (display over other apps) to appear, and
       notification access to sense the user's music and alerts. */
    private val overlayPermLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
            afterOverlayPermissionAttempt()
        }

    private val notifAccessLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
            maybeStartIslandService()
            IslandOverlayService.instance?.onNotifAccessChanged()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdgeFullscreen()

        tts = TtsSpeaker(this) {
            runOnUiThread {
                if (::webView.isInitialized) {
                    webView.evaluateJavascript("window.__skSpeakDone&&window.__skSpeakDone()", null)
                }
            }
        }
        notifier = Notifier(this)

        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView = WebView(this).apply {
            setBackgroundColor(SplashBg)
            webViewClient = PageClient(assetLoader) { injectShellScript() }
            webChromeClient = AppChromeClient(this@MainActivity)
            setDownloadListener(BlobDownloadListener(this@MainActivity, this))
            addJavascriptInterface(NativeBridge(this@MainActivity), "NativeBridge")
            addJavascriptInterface(PlatformBridge(this@MainActivity, tts, notifier), "SKNative")
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true               // localStorage for notes/labels/prefs
                databaseEnabled = true
                allowFileAccess = false
                allowContentAccess = true
                cacheMode = WebSettings.LOAD_DEFAULT
                // Reminder chimes and dictionary audio fire from timers, not taps
                mediaPlaybackRequiresUserGesture = false
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                useWideViewPort = true
            }
        }

        root = FrameLayout(this)
        root.addView(webView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)
        applyWindowInsetsHandling()

        // Restore state across process death; otherwise cold start.
        val restored: WebBackForwardList? =
            if (savedInstanceState != null) webView.restoreState(savedInstanceState) else null
        if (restored == null) {
            webView.loadUrl(START_URL)
        }

        // Back gesture/press: follow in-app history if any exists, otherwise exit.
        onBackPressedDispatcher.addCallback(this) {
            if (webView.canGoBack()) webView.goBack() else finish()
        }
    }

    override fun onResume() {
        super.onResume()
        handleIslandOnResume()
    }

    /** Starts the Dynamic Island overlay if enabled + permitted, else offers it once. */
    private fun handleIslandOnResume() {
        if (IslandPrefs.enabled(this)) {
            maybeStartIslandService()
            return
        }
        if (IslandPrefs.askedPrompt(this)) return
        IslandPrefs.setAskedPrompt(this)
        showIslandIntroDialog()
    }

    private fun showIslandIntroDialog() {
        val dialog = AlertDialog.Builder(this)
            .setTitle("Dynamic Island")
            .setMessage(
                "SearchKeep can now show a Dynamic Island on your phone:\n\n" +
                    "\u2022  Adapts to your device\u2019s camera cutout position\n" +
                    "\u2022  Music waves, volume, battery and alert sensing\n" +
                    "\u2022  Save a note instantly without opening the app\n" +
                    "\u2022  Swipe to hide, tap to expand the glass drawer\n\n" +
                    "Android requires your permission for this: display over other " +
                    "apps, and notification access for music & alerts."
            )
            .setPositiveButton("Enable") { _, _ -> requestIslandOverlayPermission() }
            .setNegativeButton("Not now", null)
            .create()
        dialog.window?.let { w ->
            // keep the WebView intact behind the dialog
            runCatching {
                w.setBackgroundDrawableResource(android.R.color.transparent)
            }
        }
        dialog.show()
    }

    private fun requestIslandOverlayPermission() {
        if (Settings.canDrawOverlays(this)) {
            afterOverlayPermissionAttempt()
            return
        }
        runCatching {
            overlayPermLauncher.launch(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }
    }

    private fun afterOverlayPermissionAttempt() {
        if (!Settings.canDrawOverlays(this)) return
        IslandPrefs.setEnabled(this, true)
        maybeStartIslandService()
        if (!IslandPrefs.notifAccessGranted(this)) showIslandNotifAccessDialog()
    }

    private fun showIslandNotifAccessDialog() {
        AlertDialog.Builder(this)
            .setTitle("Music & alerts sensing")
            .setMessage(
                "To sense music, volume changes and alerts from your device, " +
                    "turn on Notification access for SearchKeep in the next screen."
            )
            .setPositiveButton("Open settings") { _, _ ->
                runCatching {
                    notifAccessLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            }
            .setNegativeButton("Later", null)
            .show()
    }

    fun maybeStartIslandService() {
        if (!IslandPrefs.enabled(this)) return
        if (!Settings.canDrawOverlays(this)) return
        runCatching {
            ContextCompat.startForegroundService(
                this, Intent(this, IslandOverlayService::class.java)
            )
        }
    }

    /**
     * Full-viewport, edge-to-edge layout. The design opts in with
     * viewport-fit=cover and places everything itself using
     * env(safe-area-inset-*), which modern WebViews populate with the real
     * system bar insets when the window does not fit them.
     */
    private fun enableEdgeToEdgeFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        } else {
            window.isNavigationBarContrastEnforced = false
        }
    }

    /**
     * The keyboard is handled natively (bottom padding) and the IME insets are
     * zeroed for the WebView so the design's own visualViewport logic and the
     * native padding never double up. System bar insets are passed through
     * untouched so the page can consume them via env().
     */
    private fun applyWindowInsetsHandling() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout()
            val sysBars = insets.getInsets(bars)
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom

            pendingTopInset = sysBars.top
            pendingBottomInset = sysBars.bottom

            val topPad = if (legacySafeAreaFallback) sysBars.top else 0
            val bottomPad = when {
                imeVisible && imeBottom > 0 -> imeBottom
                legacySafeAreaFallback -> sysBars.bottom
                else -> 0
            }
            root.setPadding(0, topPad, 0, bottomPad)

            val handled = WindowInsetsCompat.Type.ime() or
                (if (legacySafeAreaFallback) bars else 0)
            WindowInsetsCompat.Builder(insets)
                .setInsets(handled, Insets.NONE)
                .build()
        }
    }

    /** Runs when the design reports its resolved env(safe-area-inset-*) values. */
    fun onSafeAreaProbe(envTop: Int, envBottom: Int, pass: Int) {
        if (envTop > 0 || envBottom > 0) {
            envSafeAreaSupported = true
            return
        }
        if (pass >= 2 && !envSafeAreaSupported &&
            (pendingTopInset > 0 || pendingBottomInset > 0)
        ) {
            legacySafeAreaFallback = true
            runOnUiThread { root.requestApplyInsets() }
        }
    }

    /** Injects the runtime compatibility script (see [ShellScript]). */
    private fun injectShellScript() {
        webView.evaluateJavascript(ShellScript.BOOT_JS, null)
    }

    /** Shows the Android 13+ notification permission dialog once, if needed. */
    fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return
        when (notifier.permissionStatus(this)) {
            "granted", "denied" -> return
            else -> {
                notifier.markAsked()
                notifPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    /** Called by [AppChromeClient.onShowFileChooser] when the design opens an image/json picker. */
    fun pickFile(
        callback: android.webkit.ValueCallback<Array<android.net.Uri>>,
        intent: android.content.Intent
    ): Boolean {
        return try {
            fileChooser.launch(intent)
            pendingFileCallback = callback
            true
        } catch (e: android.content.ActivityNotFoundException) {
            pendingFileCallback = null
            callback.onReceiveValue(null)
            false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onDestroy() {
        // Detach and destroy cleanly to avoid leaking the renderer.
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
        tts.shutdown()
        super.onDestroy()
    }

    companion object {
        const val TAG = "SearchKeep"
        const val DEFAULT_DOMAIN = WebViewAssetLoader.DEFAULT_DOMAIN
        const val START_URL = "https://$DEFAULT_DOMAIN/assets/index.html"
        const val SplashBg = 0xFF0A090F.toInt()
    }
}
