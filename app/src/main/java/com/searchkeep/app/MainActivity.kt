package com.searchkeep.app

import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebBackForwardList
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewAssetLoader

/**
 * Search Keep — native Android shell around the original SearchKeep web design.
 *
 * The design (app/src/main/assets/index.html) is a byte-identical copy of the
 * original HTML and is served through WebViewAssetLoader so it runs on a stable
 * https://appassets.androidplatform.net origin. That gives the app reliable,
 * persistent localStorage — exactly the behavior the design expects in a browser.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var assetLoader: WebViewAssetLoader

    private var pendingFileCallback: android.webkit.ValueCallback<Array<android.net.Uri>>? = null

    private val fileChooser =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = pendingFileCallback
            pendingFileCallback = null
            if (cb == null) return@registerForActivityResult
            val uris = AppChromeClient.parseFileChooserResult(result.resultCode, result.data)
            cb.onReceiveValue(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView = WebView(this).apply {
            setBackgroundColor(SplashBg)
            webViewClient = PageClient(assetLoader)
            webChromeClient = AppChromeClient(this@MainActivity)
            setDownloadListener(BlobDownloadListener(this@MainActivity, this))
            addJavascriptInterface(NativeBridge(this@MainActivity), "NativeBridge")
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
        setContentView(webView)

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
        super.onDestroy()
    }

    companion object {
        const val TAG = "SearchKeep"
        const val DEFAULT_DOMAIN = WebViewAssetLoader.DEFAULT_DOMAIN
        const val START_URL = "https://$DEFAULT_DOMAIN/assets/index.html"
        const val SplashBg = 0xFF0A090F.toInt()
    }
}
