package com.searchkeep.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader

/**
 * URL loading rules:
 *  - the app itself (appassets origin, about:, blob:, data:) stays inside the WebView;
 *  - anything else (should never happen from the design) is handed to the system browser.
 *
 * [onPageReady] fires on every finished page load so the shell can inject its
 * runtime compatibility script (speech, notifications, intro-once).
 */
class PageClient(
    private val assetLoader: WebViewAssetLoader,
    private val onPageReady: () -> Unit
) : WebViewClient() {

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest
    ): Boolean {
        val url = request.url
        val scheme = url.scheme ?: return false
        if (url.host == MainActivity.DEFAULT_DOMAIN) return false
        when (scheme) {
            "about", "blob", "data", "javascript" -> return false
        }
        return try {
            view.context.startActivity(Intent(Intent.ACTION_VIEW, url))
            true
        } catch (e: Exception) {
            true // never let the shell navigate away from the design
        }
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        if (url != null) onPageReady()
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError
    ) {
        // Sub-resource failures (offline fonts/landing photos) are expected;
        // the design ships its own gradient fallbacks for those.
        if (request.isForMainFrame) {
            Log.w(MainActivity.TAG, "Main frame error: ${error.description}")
        }
    }
}

/** Chrome-side glue: file choosers (image/json pickers) + console piping to logcat. */
class AppChromeClient(private val activity: Activity) : WebChromeClient() {

    override fun onShowFileChooser(
        webView: WebView,
        callback: ValueCallback<Array<Uri>>,
        params: FileChooserParams
    ): Boolean {
        val intent = params.createIntent()
        return (activity as? MainActivity)?.pickFile(callback, intent)
            ?: run { callback.onReceiveValue(null); false }
    }

    override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
        Log.d(MainActivity.TAG, "[console] ${msg.message()} (${msg.sourceId()}:${msg.lineNumber()})")
        return true
    }

    companion object {
        /** Normalizes the picker result; null on cancel so the input can be re-opened. */
        fun parseFileChooserResult(resultCode: Int, data: Intent?): Array<Uri>? {
            val parsed = FileChooserParams.parseResult(resultCode, data)
            if (parsed != null) return parsed
            return if (resultCode == Activity.RESULT_OK && data?.data != null) arrayOf(data.data!!) else null
        }
    }
}
