package vn.maylauncher.car.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.view.KeyEvent

data class MediaInfo(
    val title: String,
    val artist: String,
    val sourcePackage: String,
    val isPlaying: Boolean,
    val albumArt: Bitmap?
)

class MediaBridge(
    private val context: Context,
    private val onUpdate: (MediaInfo?) -> Unit
) {
    private val sessionManager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val listenerComponent = ComponentName(context, MayNotificationListenerService::class.java)

    private var activeController: MediaController? = null
    private var lastInfo: MediaInfo? = null
    val current: MediaInfo? get() = lastInfo
    private var artSource: Bitmap? = null
    private var artScaled: Bitmap? = null

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = emitCurrent()
        override fun onMetadataChanged(metadata: MediaMetadata?) = emitCurrent()
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        bindBestController(controllers)
    }

    fun hasNotificationAccess(): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
        return enabled.contains(context.packageName)
    }

    fun openNotificationAccessSettings() {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun start() {
        if (!hasNotificationAccess()) {
            publish(null)
            return
        }
        try {
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent)
            bindBestController(sessionManager.getActiveSessions(listenerComponent))
        } catch (_: SecurityException) {
            publish(null)
        }
    }

    fun stop() {
        try {
            sessionManager.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        activeController?.unregisterCallback(controllerCallback)
        activeController = null
    }

    fun togglePlayPause() {
        val ctrl = activeController
        if (ctrl != null) {
            val state = ctrl.playbackState?.state
            if (state == PlaybackState.STATE_PLAYING) {
                ctrl.transportControls.pause()
            } else {
                ctrl.transportControls.play()
            }
        } else {
            dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
    }

    fun next() {
        activeController?.transportControls?.skipToNext() ?: dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
    }

    fun previous() {
        activeController?.transportControls?.skipToPrevious() ?: dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }

    private fun dispatchMediaKey(keyCode: Int) {
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun bindBestController(controllers: List<MediaController>?) {
        activeController?.unregisterCallback(controllerCallback)
        activeController = controllers?.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers?.firstOrNull()

        activeController?.registerCallback(controllerCallback)
        emitCurrent()
    }

    /** App nhạc báo trạng thái liên tục (vị trí phát); chỉ vẽ lại khi nội dung hiển thị đổi. */
    private fun publish(info: MediaInfo?) {
        if (info != null && info == lastInfo) return
        lastInfo = info
        onUpdate(info)
    }

    /** Thu nhỏ ảnh bìa: nhiều app gửi ảnh trên 1000px cho một ô 72dp. */
    private fun thumbnail(source: Bitmap?): Bitmap? {
        if (source === artSource) return artScaled
        artSource = source
        artScaled = source?.let { src ->
            val longest = maxOf(src.width, src.height)
            if (longest <= ART_MAX_PX) src else runCatching {
                Bitmap.createScaledBitmap(
                    src,
                    (src.width * ART_MAX_PX / longest).coerceAtLeast(1),
                    (src.height * ART_MAX_PX / longest).coerceAtLeast(1),
                    true
                )
            }.getOrDefault(src)
        }
        return artScaled
    }

    private fun emitCurrent() {
        val ctrl = activeController
        if (ctrl == null) {
            publish(null)
            return
        }
        val meta = ctrl.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: "Đang phát media"
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ctrl.packageName
        val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val playing = ctrl.playbackState?.state == PlaybackState.STATE_PLAYING

        publish(
            MediaInfo(
                title = title,
                artist = artist,
                sourcePackage = ctrl.packageName,
                isPlaying = playing,
                albumArt = thumbnail(art)
            )
        )
    }

    private companion object {
        const val ART_MAX_PX = 240
    }
}
