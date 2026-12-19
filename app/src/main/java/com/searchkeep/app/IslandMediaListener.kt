package com.searchkeep.app

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject

/**
 * Dynamic Island sensing for the user's device.
 *
 * Requires the user to grant <b>Notification access</b> in Android settings —
 * the app cannot know which apps are playing music or posting alerts on an
 * unknown phone model otherwise. Once granted this listener:
 *
 *  - resolves the active [MediaSession] (any player on the device) and pushes
 *    title / artist / playing state into the island, with live playback and
 *    metadata callbacks, and exposes play/pause/skip to the island controls;
 *  - forwards notification alerts (title/text of non-ongoing notifications,
 *    excluding this app) to the island pill.
 */
class IslandMediaListener : NotificationListenerService() {

    companion object {
        @Volatile private var primary: MediaController? = null
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var lastAlertKey: String = ""
        @Volatile private var lastAlertAt = 0L

        fun sendAction(action: String) {
            mainHandler.post {
                val c = primary ?: return@post
                val tc = c.transportControls ?: return@post
                when (action) {
                    "toggle" -> {
                        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
                        if (playing) tc.pause() else tc.play()
                    }
                    "next" -> tc.skipToNext()
                    "prev" -> tc.skipToPrevious()
                }
            }
        }

        private fun pushMedia() {
            val c = primary
            val playing = c?.playbackState?.state == PlaybackState.STATE_PLAYING
            val json = if (c == null) null else JSONObject()
                .put("playing", playing)
                .put("title", c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "")
                .put("artist", c.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: c.metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: "")
            IslandOverlayService.instance?.onMedia(json)
        }

        private fun setPrimary(c: MediaController?) {
            primary = c
            pushMedia()
        }
    }

    private val componentName by lazy { ComponentName(this, IslandMediaListener::class.java) }
    private var trackedCallback: Pair<MediaController, MediaController.Callback>? = null

    override fun onListenerConnected() {
        refreshSessions()
        IslandOverlayService.instance?.onNotifAccessChanged()
    }

    override fun onListenerDisconnected() {
        releaseTracking()
        setPrimary(null)
    }

    override fun onDestroy() {
        releaseTracking()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        forwardAlert(sbn)
        // Ongoing notifications are how media players stay alive — a change
        // here usually means a track or playback-state change.
        if (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT != 0) {
            refreshSessions()
        }
    }

    private fun refreshSessions() {
        try {
            val msm = getSystemService(MediaSessionManager::class.java) ?: return
            val controllers = try {
                msm.getActiveSessions(componentName)
            } catch (_: SecurityException) {
                return
            }
            val best = controllers.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PLAYING && it.metadata != null
            } ?: controllers.firstOrNull { it.playbackState != null && it.metadata != null }
                ?: controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }

            releaseTracking()
            if (best != null) {
                val cb = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) = pushMedia()
                    override fun onMetadataChanged(metadata: MediaMetadata?) = pushMedia()
                }
                best.registerCallback(cb)
                trackedCallback = best to cb
            }
            setPrimary(best)
        } catch (_: Exception) {
            // never crash the island over media sensing
        }
    }

    private fun releaseTracking() {
        trackedCallback?.let { (c, cb) -> runCatching { c.unregisterCallback(cb) } }
        trackedCallback = null
    }

    private fun forwardAlert(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val body = text.ifBlank { title }
        if (body.isBlank()) return
        val key = "${sbn.packageName}|$body"
        val now = SystemClock.elapsedRealtime()
        if (key == lastAlertKey && now - lastAlertAt < 4000) return
        lastAlertKey = key
        lastAlertAt = now
        val app = try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(sbn.packageName, 0)
            ).toString()
        } catch (_: Exception) {
            sbn.packageName
        }
        IslandOverlayService.instance?.onAlert(app, body)
    }
}
