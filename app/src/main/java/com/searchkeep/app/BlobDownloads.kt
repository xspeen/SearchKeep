package com.searchkeep.app

import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.webkit.DownloadListener
import android.webkit.WebView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/**
 * The design's "Export backup" builds a Blob URL and clicks an <a download>.
 * WebView cannot download blob: URLs natively, so this listener fetches the blob
 * inside the page (same origin, zero page modification) and passes the bytes to
 * [NativeBridge], which writes them into the public Downloads folder.
 */
class BlobDownloadListener(
    private val activity: MainActivity,
    private val webView: WebView
) : DownloadListener {

    override fun onDownloadStart(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String,
        contentLength: Long
    ) {
        Log.d(MainActivity.TAG, "download requested: $url ($mimeType)")
        if (!url.startsWith("blob:")) {
            Log.w(MainActivity.TAG, "ignoring non-blob download: $url")
            return
        }
        val mime = mimeType.ifBlank { "application/octet-stream" }
        val filename = parseFilename(contentDisposition) ?: defaultNameFor(mime)
        fetchBlobInPage(url, filename, mime)
    }

    private fun parseFilename(disposition: String): String? {
        val m = Regex("""filename\*?=\"?([^\";]+)\"?""").find(disposition) ?: return null
        return m.groupValues[1].trim().ifBlank { null }
    }

    private fun defaultNameFor(mime: String): String = when {
        mime.contains("json") -> "search-keep-backup.json"
        mime.startsWith("image/") -> "search-keep-image"
        else -> "search-keep-download"
    }

    /** Runs in the page's own JS context; only reads the blob the page just created. */
    private fun fetchBlobInPage(blobUrl: String, filename: String, mime: String) {
        val script = """
            (function(){
              fetch(${q(blobUrl)})
                .then(function(r){ return r.blob(); })
                .then(function(b){
                   var fr = new FileReader();
                   fr.onload  = function(){ NativeBridge.saveBlob(fr.result, ${q(filename)}, ${q(mime)}, true); };
                   fr.onerror = function(){ NativeBridge.saveBlob('', ${q(filename)}, ${q(mime)}, false); };
                   fr.readAsDataURL(b);
                })
                .catch(function(){ NativeBridge.saveBlob('', ${q(filename)}, ${q(mime)}, false); });
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private fun q(s: String): String = JSONObject.quote(s)
}

/** JS bridge exposed as window.NativeBridge (added via addJavascriptInterface). */
class NativeBridge(private val activity: MainActivity) {

    @android.webkit.JavascriptInterface
    fun saveBlob(dataUrl: String, filename: String, mime: String, ok: Boolean) {
        if (!ok || dataUrl.isBlank()) {
            toast("Couldn't save the file")
            return
        }
        val comma = dataUrl.indexOf(',')
        val meta = if (dataUrl.startsWith("data:") && comma > 5) dataUrl.substring(5, comma) else ""
        val bytes = try {
            if (meta.endsWith(";base64")) {
                Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
            } else {
                dataUrl.substring(comma + 1).toByteArray(Charsets.UTF_8)
            }
        } catch (e: Exception) {
            null
        }
        if (bytes == null || bytes.isEmpty()) {
            toast("Couldn't save the file")
            return
        }
        thread(name = "sk-save") {
            when (val r = saveToDownloads(filename.ifBlank { "search-keep-backup.json" }, mime.ifBlank { "application/octet-stream" }, bytes)) {
                is SaveResult.Ok -> toast("Saved to Downloads · ${r.name}")
                is SaveResult.NeedsPermission -> activity.runOnUiThread {
                    Toast.makeText(activity, "Allow storage access, then tap Export again", Toast.LENGTH_LONG).show()
                    if (Build.VERSION.SDK_INT < 29) {
                        androidx.core.app.ActivityCompat.requestPermissions(
                            activity, arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1001
                        )
                    }
                }
                is SaveResult.Failed -> toast("Couldn't save the file")
            }
        }
    }

    private sealed class SaveResult {
        data class Ok(val name: String) : SaveResult()
        object NeedsPermission : SaveResult()
        object Failed : SaveResult()
    }

    private fun saveToDownloads(name: String, mime: String, bytes: ByteArray): SaveResult {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = activity.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return SaveResult.Failed
                val written = resolver.openOutputStream(uri)?.use { it.write(bytes); true } ?: false
                if (written) SaveResult.Ok(name)
                else {
                    resolver.delete(uri, null, null)
                    SaveResult.Failed
                }
            } else {
                val granted = androidx.core.app.ActivityCompat.checkSelfPermission(
                    activity, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (!granted) SaveResult.NeedsPermission else legacyWrite(name, bytes)
            }
        } catch (e: Exception) {
            Log.e(MainActivity.TAG, "save failed", e)
            SaveResult.Failed
        }
    }

    /** Android 8.x and older: public Downloads dir via java.io.File. */
    private fun legacyWrite(name: String, bytes: ByteArray): SaveResult {
        return try {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (dir == null || !(dir.exists() || dir.mkdirs())) return SaveResult.Failed
            var target = File(dir, name)
            var n = 1
            val base = name.substringBeforeLast('.')
            val ext = name.substringAfterLast('.', "bin")
            while (target.exists()) {
                target = File(dir, "$base ($n).$ext")
                n++
            }
            target.writeBytes(bytes)
            SaveResult.Ok(target.name)
        } catch (e: Exception) {
            Log.e(MainActivity.TAG, "legacy save failed", e)
            SaveResult.Failed
        }
    }

    private fun toast(msg: String) {
        activity.runOnUiThread {
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
        }
    }
}
