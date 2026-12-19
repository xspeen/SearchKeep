package com.searchkeep.app

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.JavascriptInterface
import androidx.core.app.NotificationCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Native speech for the design's "Pronounce" / "Read aloud" buttons.
 *
 * Android WebView does not implement the Web Speech API, so the shell injects a
 * small speechSynthesis shim (see [ShellScript]) that forwards every utterance
 * here. The design itself is never modified.
 */
class TtsSpeaker(context: Context, private val onFinished: () -> Unit) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null

    @Volatile private var ready = false
    @Volatile private var failed = false
    private var pending: Triple<String, String, Float>? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                engine.language = Locale.US
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) = onFinished()
                    override fun onError(utteranceId: String?) = onFinished()
                })
                ready = true
                pending?.let { doSpeak(it.first, it.second, it.third) }
                pending = null
            } else {
                failed = true
            }
        }
    }

    /** Called from the JS bridge thread. */
    fun speak(text: String, lang: String, rate: Float) {
        if (text.isBlank()) return
        mainHandler.post {
            when {
                failed -> onFinished()
                !ready -> pending = Triple(text, lang, rate)
                else -> doSpeak(text, lang, rate)
            }
        }
    }

    private fun doSpeak(text: String, lang: String, rate: Float) {
        val engine = tts ?: return
        engine.language = parseLocale(lang)
        engine.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sk-utterance")
    }

    private fun parseLocale(lang: String): Locale {
        val parts = lang.split('-', '_')
        return when {
            parts.size >= 2 -> Locale(parts[0], parts[1])
            parts.size == 1 && parts[0].length == 2 -> Locale(parts[0])
            else -> Locale.US
        }
    }

    fun stop() {
        mainHandler.post {
            pending = null
            tts?.stop()
        }
    }

    fun shutdown() {
        tts?.shutdown()
        tts = null
    }
}

/**
 * Real Android notifications for the design's reminders. WebView has no Web
 * Notifications API, so the injected Notification shim forwards to this class.
 * Also owns the POST_NOTIFICATIONS runtime permission flow (Android 13+).
 */
class Notifier(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Reminders",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Note reminders from Search Keep" }
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    /** Web-style permission state: granted / default / denied. */
    fun permissionStatus(activity: Activity): String {
        if (Build.VERSION.SDK_INT < 33) return "granted"
        val granted = ContextCompat.checkSelfPermission(
            activity, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return "granted"
        val asked = prefs.getBoolean(KEY_ASKED, false)
        // After one soft denial Android still shows the dialog on request;
        // treat that as "default" so the design keeps asking until hard-denied.
        val canAskAgain = !asked ||
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity, Manifest.permission.POST_NOTIFICATIONS
            )
        return if (canAskAgain) "default" else "denied"
    }

    fun markAsked() = prefs.edit().putBoolean(KEY_ASKED, true).apply()

    fun onPermissionResult(granted: Boolean) {
        if (granted) prefs.edit().putBoolean(KEY_ASKED, true).apply()
    }

    /** Posts a reminder notification if the user allows notifications. */
    fun post(title: String, body: String) {
        if (title.isBlank() && body.isBlank()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(title.ifBlank { context.getString(R.string.app_name) })
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setColor(0xFF64B5F6.toInt())
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        try {
            ContextCompat.getSystemService(context, NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Permission revoked between the check and the post — ignore.
        }
    }

    companion object {
        const val CHANNEL_ID = "reminders"
        const val PREFS = "sk_native_prefs"
        const val KEY_ASKED = "notif_asked"
        const val NOTIFICATION_ID = 4001
    }
}

/**
 * JS bridge exposed as window.SKNative. All methods may be called from any JS
 * context in the design; UI work is hopped to the main thread internally.
 */
class PlatformBridge(
    private val activity: MainActivity,
    private val tts: TtsSpeaker,
    private val notifier: Notifier
) {
    @JavascriptInterface
    fun speak(text: String, lang: String, rate: Float) = tts.speak(text, lang, rate)

    @JavascriptInterface
    fun stopSpeak() = tts.stop()

    @JavascriptInterface
    fun notifPermission(): String = notifier.permissionStatus(activity)

    @JavascriptInterface
    fun requestNotifications() {
        activity.runOnUiThread { activity.requestNotificationPermissionIfNeeded() }
    }

    @JavascriptInterface
    fun postNotification(title: String, body: String) = notifier.post(title, body)

    @JavascriptInterface
    fun safeAreaProbe(envTop: Int, envBottom: Int, pass: Int) {
        activity.onSafeAreaProbe(envTop, envBottom, pass)
    }

    /** Drains quick notes saved from the Dynamic Island overlay, if any. */
    @JavascriptInterface
    fun takeQuickNotes(): String {
        val notes = QuickNoteStore.drain(activity)
        return org.json.JSONArray(notes).toString()
    }
}

/**
 * Compatibility script injected into the design at runtime (onPageFinished).
 * It does NOT modify the design: it only fills WebView platform gaps and adds
 * the "intro once" behaviour — returning users see the splash logo only.
 */
object ShellScript {
    const val BOOT_JS = """(function () {
  if (window.__skShellBooted) { return; }
  window.__skShellBooted = true;

  /* ---- Web Speech shim: Android WebView has no speechSynthesis ---- */
  if (!('speechSynthesis' in window)) {
    function SkUtterance(text) {
      this.text = (text == null ? '' : String(text));
      this.lang = 'en-US'; this.rate = 1; this.pitch = 1; this.volume = 1;
      this.voice = null; this.onstart = null; this.onend = null; this.onerror = null;
    }
    window.SpeechSynthesisUtterance = SkUtterance;
    var skCurrent = null;
    var skSynth = {
      speaking: false, pending: false, paused: false,
      getVoices: function () { return []; },
      cancel: function () {
        try { SKNative.stopSpeak(); } catch (e) {}
        skSynth.speaking = false; skCurrent = null;
      },
      pause: function () {},
      resume: function () {},
      speak: function (u) {
        skCurrent = u || {};
        skSynth.speaking = true;
        try {
          SKNative.speak(String(skCurrent.text || ''), String(skCurrent.lang || 'en-US'), Number(skCurrent.rate) || 1);
        } catch (e) { skSynth.speaking = false; skCurrent = null; }
      }
    };
    window.speechSynthesis = skSynth;
    window.__skSpeakDone = function () {
      skSynth.speaking = false;
      var u = skCurrent; skCurrent = null;
      if (u && typeof u.onend === 'function') { try { u.onend(); } catch (e) {} }
    };
  }

  /* ---- Web Notifications shim: WebView has no Notification API ---- */
  if (!('Notification' in window)) {
    function SkNotification(title, options) {
      var o = options || {};
      try { SKNative.postNotification(String(title == null ? '' : title), String(o.body == null ? '' : o.body)); } catch (e) {}
    }
    try {
      Object.defineProperty(SkNotification, 'permission', {
        get: function () {
          try { return SKNative.notifPermission(); } catch (e) { return 'default'; }
        }
      });
    } catch (e) { SkNotification.permission = 'default'; }
    SkNotification.requestPermission = function (cb) {
      try { SKNative.requestNotifications(); } catch (e) {}
      if (typeof cb === 'function') { try { cb('granted'); } catch (e) {} }
      return { then: function (f) { if (f) { try { f('granted'); } catch (e) {} } return this; }, catch: function () { return this; } };
    };
    window.Notification = SkNotification;
  }

  /* ---- Intro once: returning users see only the splash, then the app ---- */
  try {
    var SK_INTRO_KEY = 'search_keep_intro_done_v1';
    var skLanding = document.getElementById('landing');
    var skFooter = document.getElementById('landingFooter');
    var skAskNotify = function (delay) {
      setTimeout(function () { try { SKNative.requestNotifications(); } catch (e) {} }, delay);
    };
    if (skLanding && skFooter) {
      if (localStorage.getItem(SK_INTRO_KEY) === '1') {
        skFooter.classList.add('compressed');
        skLanding.classList.add('app-entered');
        skAskNotify(3500);
      } else {
        var skBtn = document.getElementById('actionBtn');
        if (skBtn) {
          skBtn.addEventListener('click', function () {
            try {
              var skLabel = document.getElementById('actionBtnLabel');
              if (skLabel && skLabel.textContent === 'Get Started') {
                localStorage.setItem(SK_INTRO_KEY, '1');
                skAskNotify(1200);
              }
            } catch (e) {}
          });
        }
      }
    }
  } catch (e) {}

  /* ---- Note textarea auto-grow ----
     The design's note editor textarea is a fixed-height box (min-height 140px).
     Long pasted text gets clipped inside it and ends up hidden behind the
     floating format strip instead of laying out over the note background.
     This grows the textarea to fit its content (Keep-style) so pasted text
     always lays out on the background. The design itself is not modified. */
  try {
    var skTa = document.getElementById('editorNoteTextarea');
    if (skTa) {
      var skGrow = function () {
        try {
          if (skTa.style.display === 'none' || skTa.offsetParent === null) return;
          skTa.style.height = 'auto';
          var h = skTa.scrollHeight;
          skTa.style.height = h > 0 ? (h + 2) + 'px' : '';
        } catch (e) {}
      };
      skTa.addEventListener('input', skGrow);
      skTa.addEventListener('paste', function () { setTimeout(skGrow, 20); });
      window.addEventListener('resize', function () { setTimeout(skGrow, 60); });
      /* the editor body is a flex column; without this the grown textarea is
         squeezed back to the visible height and the text clips again */
      skTa.style.flexShrink = '0';
      var skHook = function (name) {
        var fn = window[name];
        if (typeof fn === 'function') {
          window[name] = function () {
            var r = fn.apply(this, arguments);
            setTimeout(skGrow, 80);
            return r;
          };
        }
      };
      skHook('openFullEditor');
      skHook('openExistingNoteInEditor');
      skGrow();
    }
  } catch (e) {}

  /* ---- Dynamic Island quick notes ----
     Notes saved from the island overlay are stored natively (the overlay
     WebView cannot reach this page's localStorage). Import them into the
     design's own note storage on load and whenever the app comes back to
     the front, then re-render. The design itself is not modified. */
  function skImportQuickNotes() {
    try {
      if (!window.SKNative || !SKNative.takeQuickNotes) return;
      var raw = SKNative.takeQuickNotes();
      if (!raw) return;
      var arr = JSON.parse(raw);
      if (!Array.isArray(arr) || !arr.length) return;
      if (typeof notesData === 'undefined' || typeof persistNotes !== 'function') return;
      arr.forEach(function (txt) {
        var body = String(txt == null ? '' : txt);
        var nl = body.indexOf('\n');
        var title = nl > 0 ? body.slice(0, nl).trim() : '';
        var text = nl > 0 ? body.slice(nl + 1).trim() : body;
        notesData.unshift({
          id: Date.now() + Math.floor(Math.random() * 999),
          title: title,
          body: text,
          trashed: false,
          pinned: false,
          editedAt: 'just now'
        });
      });
      persistNotes();
      if (typeof activeWorkspaceTab !== 'undefined') { try { activeWorkspaceTab = 'home'; } catch (e) {} }
      if (typeof renderWorkspace === 'function') { try { renderWorkspace(); } catch (e) {} }
      if (typeof showSlowMoTopToast === 'function') {
        try { showSlowMoTopToast(arr.length + (arr.length > 1 ? ' notes' : ' note') + ' from Dynamic Island', 'blue'); } catch (e) {}
      }
    } catch (e) {}
  }
  setTimeout(skImportQuickNotes, 250);
  document.addEventListener('visibilitychange', function () {
    if (!document.hidden) { setTimeout(skImportQuickNotes, 150); }
  });

  /* ---- Safe-area probe: env() support check for older WebViews ---- */
  function skProbeSafeArea(pass) {
    try {
      var d = document.createElement('div');
      d.style.cssText = 'position:fixed;top:-9999px;left:-9999px;visibility:hidden;padding-top:env(safe-area-inset-top);padding-bottom:env(safe-area-inset-bottom);';
      document.body.appendChild(d);
      var cs = getComputedStyle(d);
      var t = Math.round(parseFloat(cs.paddingTop) || 0);
      var b = Math.round(parseFloat(cs.paddingBottom) || 0);
      d.parentNode.removeChild(d);
      SKNative.safeAreaProbe(t, b, pass);
    } catch (e) {}
  }
  skProbeSafeArea(1);
  setTimeout(function () { skProbeSafeArea(2); }, 1500);
})();"""
}
