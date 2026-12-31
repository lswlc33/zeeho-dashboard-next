@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.UIKit.UIView
import platform.Foundation.NSUserDefaults

/** Swift owns the actual CarPlaySessionController; this is the narrow Kotlin/Native seam. */
public interface IosCarPlayDelegate {
    public val previewView: UIView
    public var onState: ((String, String) -> Unit)?
    public var onLog: ((String) -> Unit)?
    public var onPreviewState: ((String) -> Unit)?
    public var onOutputState: ((String) -> Unit)?
    public fun start(options: Map<String, String>): Boolean
    public fun stop(): Boolean
    public fun action(action: String): Boolean
    public fun wifiPassword(ssid: String): String
    public fun saveWifiPassword(ssid: String, password: String): Boolean
}

public class IosNativeCarPlayBridge(private val delegate: IosCarPlayDelegate) : IosCarPlayBridge {
    private val mutable = MutableStateFlow(IosCarPlayState())
    override val available: Boolean = true
    override val state: StateFlow<IosCarPlayState> = mutable.asStateFlow()

    init {
        delegate.onState = { phase, message ->
            val next = phase.toCarPlayPhase()
            if (next != mutable.value.phase) IosAppLog.event("carplay", "CarPlay", "phase=${next.name}", next == IosCarPlayPhase.Failed)
            mutable.value = mutable.value.copy(phase = next, message = message)
        }
        delegate.onLog = { line ->
            mutable.value = mutable.value.copy(logs = (mutable.value.logs + line).takeLast(50))
        }
        delegate.onOutputState = { state ->
            val flags = state.toIntOrNull() ?: 0
            mutable.value = mutable.value.copy(
                outputListening = flags and 1 != 0,
                outputConnected = flags and 2 != 0,
                outputStarted = flags and 4 != 0,
                firstFrame = flags and 8 != 0,
                outputFailed = state == "failed",
            )
        }
        delegate.onPreviewState = { ready ->
            val next = ready == "true"
            if (next != mutable.value.previewReady) IosAppLog.event("carplay", "CarPlay", "previewReady=$next")
            mutable.value = mutable.value.copy(previewReady = next)
        }
    }

    private val projectionDefaults = NSUserDefaults(suiteName = "coui_ui")
    private var passwordRevision = 0
    private val mutableProjectionSettings = MutableStateFlow(projectionSettings())
    override val projectionSettingsState: StateFlow<Map<String, String>> = mutableProjectionSettings.asStateFlow()
    override fun projectionSettings(): Map<String, String> = buildMap {
        listOf("fps", "quality", "model", "wifiMode", "customSsid", "customChannel", "ssid", "channel").forEach { key ->
            projectionDefaults.stringForKey("carplay_" + key)?.let { put(key, it) }
        }
    }
    override fun saveProjectionSettings(options: Map<String, String>) {
        options.filterKeys { it in setOf("fps", "quality", "model", "wifiMode", "customSsid", "customChannel", "ssid", "channel") }.forEach { (key, value) ->
            projectionDefaults.setObject(value, forKey = "carplay_" + key)
        }
        mutableProjectionSettings.value = projectionSettings() + ("passwordRevision" to passwordRevision.toString())
    }
    override fun start(options: Map<String, String>): Boolean = delegate.start(options).also {
        IosAppLog.event("carplay", "CarPlay", "startAccepted=$it", !it)
    }
    override fun stop(): Boolean = delegate.stop()
    override fun action(action: String): Boolean = delegate.action(action)
    override fun wifiPassword(ssid: String): String = delegate.wifiPassword(ssid)
    override fun saveWifiPassword(ssid: String, password: String): Boolean = delegate.saveWifiPassword(ssid, password).also { if (it) { passwordRevision++; mutableProjectionSettings.value = projectionSettings() + ("passwordRevision" to passwordRevision.toString()) } }

    @Composable
    override fun Preview(modifier: Modifier) {
        UIKitView(modifier = modifier, factory = { delegate.previewView }, update = {})
    }
}

private fun String.toCarPlayPhase(): IosCarPlayPhase = when (this) {
    "Starting" -> IosCarPlayPhase.Starting
    "Connected" -> IosCarPlayPhase.Connected
    "Streaming" -> IosCarPlayPhase.Streaming
    "Stopping" -> IosCarPlayPhase.Stopping
    "Failed" -> IosCarPlayPhase.Failed
    else -> IosCarPlayPhase.Idle
}
