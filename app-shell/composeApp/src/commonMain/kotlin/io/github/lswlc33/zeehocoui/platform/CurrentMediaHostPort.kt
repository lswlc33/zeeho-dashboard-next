package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Metadata observed from the current system media session, when the platform exposes one. */
public data class CurrentMediaSnapshot(
    public val title: String = "",
    public val artist: String = "",
    public val album: String = "",
    public val artworkUrl: String = "",
    public val artwork: ImageBitmap? = null,
    public val durationMs: Long = 0L,
    public val positionMs: Long = 0L,
    public val playing: Boolean = false,
    /** Native spectrum samples when available; empty means the UI uses its low amplitude fallback. */
    public val spectrum: List<Float> = emptyList(),
)

public enum class CurrentMediaAction { TogglePlayPause, Previous, Next, Seek }

/** Current system media is separate from MediaHostPort.previewAudio(). */
public interface CurrentMediaHostPort {
    /** True only when the host can observe a system media session. */
    public val supported: Boolean
    /** True when Android needs the user to grant notification-listener media access. */
    public val accessRequired: Boolean get() = false
    public val snapshot: StateFlow<CurrentMediaSnapshot?>
    /** Refreshes the host-owned observation; unsupported hosts return null. */
    public suspend fun refresh(): CurrentMediaSnapshot? = null
    /** Sends a media-session transport command. */
    public suspend fun control(action: CurrentMediaAction, positionMs: Long = 0L): Boolean = false
    /** Opens the platform page where media-session access can be granted. */
    public fun openAccessSettings(): Boolean = false
}

/** iOS currently has no supported API for observing arbitrary third-party playback. */
public object NoCurrentMediaHostPort : CurrentMediaHostPort {
    override val supported: Boolean = false
    override val snapshot: StateFlow<CurrentMediaSnapshot?> =
        MutableStateFlow<CurrentMediaSnapshot?>(null).asStateFlow()
    override suspend fun refresh(): CurrentMediaSnapshot? = null
}

public val LocalCurrentMediaHostPort =
    staticCompositionLocalOf<CurrentMediaHostPort> { NoCurrentMediaHostPort }
