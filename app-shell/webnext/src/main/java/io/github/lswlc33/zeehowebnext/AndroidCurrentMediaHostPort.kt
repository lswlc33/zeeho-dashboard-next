package io.github.lswlc33.zeehowebnext

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import io.github.lswlc33.zeehocoui.platform.CurrentMediaAction
import io.github.lswlc33.zeehocoui.platform.CurrentMediaHostPort
import io.github.lswlc33.zeehocoui.platform.CurrentMediaSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Empty listener component used by MediaSessionManager to authorize active-session access. */
public class CurrentMediaNotificationListenerService : NotificationListenerService()

@Composable
public fun rememberAndroidCurrentMediaHostPort(): CurrentMediaHostPort {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidCurrentMediaHostPort(context) }
}

private class AndroidCurrentMediaHostPort(context: Context) : CurrentMediaHostPort {
    private val app = context.applicationContext
    private val manager = app.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(app, CurrentMediaNotificationListenerService::class.java)
    private val state = MutableStateFlow<CurrentMediaSnapshot?>(null)
    private var activeController: MediaController? = null
    private data class ArtworkKey(
        val session: MediaSession.Token,
        val mediaId: String?,
        val title: String,
        val artist: String,
        val album: String,
        val uri: String,
        val bitmapGeneration: Int?,
    )

    @Volatile private var artworkCache: Pair<ArtworkKey, ImageBitmap>? = null

    override val supported: Boolean = true
    @Volatile override var accessRequired: Boolean = false
        private set
    override val snapshot: StateFlow<CurrentMediaSnapshot?> = state.asStateFlow()

    override suspend fun refresh(): CurrentMediaSnapshot? = withContext(Dispatchers.IO) {
        val controllers = try {
            manager.getActiveSessions(listenerComponent)
        } catch (_: SecurityException) {
            accessRequired = true
            activeController = null
            state.value = null
            return@withContext null
        }
        accessRequired = false
        val controller = controllers.firstOrNull { it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING }
            ?: controllers.firstOrNull()
        activeController = controller
        val next = controller?.let(::snapshotOf)
        state.value = next
        next
    }

    override suspend fun control(action: CurrentMediaAction, positionMs: Long): Boolean {
        val controller = activeController ?: refresh()?.let { activeController } ?: return false
        return withContext(Dispatchers.Main.immediate) {
            try {
                when (action) {
                    CurrentMediaAction.TogglePlayPause -> {
                        if (controller.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING) controller.transportControls.pause()
                        else controller.transportControls.play()
                    }
                    CurrentMediaAction.Previous -> controller.transportControls.skipToPrevious()
                    CurrentMediaAction.Next -> controller.transportControls.skipToNext()
                    CurrentMediaAction.Seek -> controller.transportControls.seekTo(positionMs.coerceAtLeast(0L))
                }
                true
            } catch (_: RuntimeException) {
                false
            }
        }
    }

    override fun openAccessSettings(): Boolean {
        return try {
            app.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun snapshotOf(controller: MediaController): CurrentMediaSnapshot {
        val metadata = controller.metadata
        val playback = controller.playbackState
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0L } ?: 0L
        val basePosition = playback?.position?.takeIf { it >= 0L } ?: 0L
        val elapsed = if (playback?.state == android.media.session.PlaybackState.STATE_PLAYING && playback.lastPositionUpdateTime > 0L) {
            val speed = playback.playbackSpeed.takeIf { it.isFinite() } ?: 1f
            ((SystemClock.elapsedRealtime() - playback.lastPositionUpdateTime).coerceAtLeast(0L) * speed).toLong()
        } else 0L
        val position = (basePosition + elapsed).coerceAtLeast(0L).let { if (duration > 0L) it.coerceAtMost(duration) else it }
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
            .ifBlank { metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE).orEmpty() }
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
            .ifBlank { metadata?.getString(MediaMetadata.METADATA_KEY_AUTHOR).orEmpty() }
            .ifBlank { metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE).orEmpty() }
        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val artworkUri = metadata?.getString(MediaMetadata.METADATA_KEY_ART_URI).orEmpty()
            .ifBlank { metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI).orEmpty() }
        return CurrentMediaSnapshot(
            title = title,
            artist = artist,
            album = album,
            artworkUrl = artworkUri,
            artwork = artworkOf(controller.sessionToken, metadata, artworkUri, title, artist, album),
            durationMs = duration,
            positionMs = position,
            playing = playback?.state == android.media.session.PlaybackState.STATE_PLAYING,
            spectrum = emptyList(),
        )
    }

    private fun artworkOf(
        session: MediaSession.Token,
        metadata: MediaMetadata?,
        artworkUri: String,
        title: String,
        artist: String,
        album: String,
    ): ImageBitmap? {
        val embedded = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val key = ArtworkKey(
            session, metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID),
            title, artist, album, artworkUri, embedded?.generationId,
        )
        artworkCache?.let { if (it.first == key) return it.second }
        val artwork = (embedded ?: decodeArtworkUri(artworkUri))?.scaleForArtwork()?.asImageBitmap()
        artworkCache = artwork?.let { key to it }
        return artwork
    }

    private fun decodeArtworkUri(value: String): Bitmap? {
        if (value.isBlank()) return null
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return null
        if (uri.scheme !in setOf("content", "file")) return null
        return runCatching { app.contentResolver.openInputStream(uri)?.use(BitmapFactory::decodeStream) }.getOrNull()
    }
}

private fun Bitmap.scaleForArtwork(): Bitmap {
    val longest = maxOf(width, height)
    if (longest <= 768) return this
    val ratio = 768f / longest.toFloat()
    return Bitmap.createScaledBitmap(this, (width * ratio).toInt().coerceAtLeast(1), (height * ratio).toInt().coerceAtLeast(1), true)
}
