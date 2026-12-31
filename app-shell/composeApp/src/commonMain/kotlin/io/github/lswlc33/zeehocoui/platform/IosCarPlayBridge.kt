package io.github.lswlc33.zeehocoui.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

public enum class IosCarPlayPhase { Idle, Starting, Connected, Streaming, Stopping, Failed }

public data class IosCarPlayState(
    val phase: IosCarPlayPhase = IosCarPlayPhase.Idle,
    val message: String = "",
    val logs: List<String> = emptyList(),
    val previewReady: Boolean = false,
    val outputListening: Boolean = false,
    val outputConnected: Boolean = false,
    val outputStarted: Boolean = false,
    val firstFrame: Boolean = false,
    val outputFailed: Boolean = false,
)

/** iOS CarPlay transport boundary. Android deliberately uses this unavailable implementation. */
public interface IosCarPlayBridge {
    public val available: Boolean
    public val state: StateFlow<IosCarPlayState>
    public val projectionSettingsState: StateFlow<Map<String, String>>
    public fun projectionSettings(): Map<String, String> = emptyMap()
    public fun saveProjectionSettings(options: Map<String, String>) {}
    public fun wifiPassword(ssid: String): String = ""
    public fun saveWifiPassword(ssid: String, password: String): Boolean = false
    public fun start(options: Map<String, String>): Boolean
    public fun stop(): Boolean
    public fun action(action: String): Boolean
    @Composable public fun Preview(modifier: Modifier) { Box(modifier) }
}

public object NoIosCarPlayBridge : IosCarPlayBridge {
    private val emptyState = MutableStateFlow(IosCarPlayState()).asStateFlow()
    override val available: Boolean = false
    override val state: StateFlow<IosCarPlayState> = emptyState
    override val projectionSettingsState: StateFlow<Map<String, String>> = MutableStateFlow<Map<String, String>>(emptyMap()).asStateFlow()
    override fun start(options: Map<String, String>): Boolean = false
    override fun stop(): Boolean = false
    override fun action(action: String): Boolean = false
}

public val LocalIosCarPlayBridge = staticCompositionLocalOf<IosCarPlayBridge> { NoIosCarPlayBridge }
