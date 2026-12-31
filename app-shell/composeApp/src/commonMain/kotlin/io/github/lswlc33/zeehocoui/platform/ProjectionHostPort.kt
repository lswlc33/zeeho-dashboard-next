package io.github.lswlc33.zeehocoui.platform

import androidx.compose.ui.unit.dp

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.projection.ProjectionCatalog
import io.github.lswlc33.zeehocoui.projection.ProjectionPhase
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import io.github.lswlc33.zeehocoui.projection.ProjectionSnapshot
import io.github.lswlc33.zeehocoui.projection.amapProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Capabilities exposed by the unified projection host, independent of page routes. */
public enum class ProjectionCapability {
    ScreenCapture,
    CarLink,
    Navigation,
    /** Wi-Fi Direct group negotiation from the pairing credentials; Android only. */
    AutomaticP2p,
    ManualWifi,
    CarPlay,
    LandscapeViewer,
    /** The platform can render a moving test pattern onto the instrument. */
    DynamicTest,
}

/** The only platform boundary used by the unified projection pages. */
public interface ProjectionHostPort {
    public val capabilities: Set<ProjectionCapability>
    public val snapshot: StateFlow<ProjectionSnapshot>

    /** Target table, phone link hosts and the current Wi-Fi environment of this platform. */
    public fun catalog(): ProjectionCatalog = ProjectionCatalog()

    public fun settings(): ProjectionSettings
    public fun saveSettings(settings: ProjectionSettings)

    /** Joins the vehicle network (or verifies a manual join). Starts no capture and no output. */
    public suspend fun connectVehicle(request: ProjectionRequest): Boolean

    /** Requests capture permission for the active request, without starting vehicle output. */
    public suspend fun requestScreenCapturePermission(): Boolean

    /** Request-scoped overload used when a page is publishing a new request. */
    public suspend fun requestScreenCapturePermission(request: ProjectionRequest): Boolean =
        requestScreenCapturePermission()

    /** Phone link step 1: starts the local car link source without instrument output. */
    public suspend fun startLocalSource(request: ProjectionRequest): Boolean = start(request)

    public suspend fun start(request: ProjectionRequest): Boolean
    public suspend fun stop(): Boolean
    public suspend fun runDynamicTest(request: ProjectionRequest): Boolean
    public fun availableCarLinkProtocols(): List<String>
    public fun copyLogs(): String
    public suspend fun copyLogsToClipboard(): Boolean = copyLogs().isNotBlank()
    /** Opens the system Wi-Fi settings so a manual connection can be completed. */
    public suspend fun openWifiSettings(): Boolean = false
    public fun enterLandscapeViewer(): Boolean
    public fun exitLandscapeViewer(): Boolean

    /** Live source surface of the running mirror or car link. Draws nothing for navigation. */
    @Composable
    public fun Preview(modifier: Modifier = Modifier)

    /** Reports whether the current preview source has an actual frame to draw. */
    @Composable
    public fun PreviewWithFrameState(modifier: Modifier, onFrameState: (Boolean) -> Unit) { Preview(modifier) }

    /** Host lifetime hook for adapters that own a native observation scope. */
    public fun close() {}
}

/** Only the toolbar shortcut may chain local authorization and vehicle output. */
internal suspend fun ProjectionHostPort.startAmapOneTap(request: ProjectionRequest): Boolean {
    val current = snapshot.value
    val preview = current.previewAvailable && current.request?.identity == request.identity &&
        current.request?.amapProtocol == request.amapProtocol
    if (!preview) {
        startLocalSource(request)
        val source = snapshot.first { it.request !== request || it.phase != ProjectionPhase.SourceStarting }
        if (source.request !== request || source.phase != ProjectionPhase.SourceReady) return false
    }
    return start(request)
}

/** Explicit unsupported host used before a platform adapter is injected. */
public object NoProjectionHostPort : ProjectionHostPort {
    private const val UNSUPPORTED = "projection_host_unsupported"
    private val mutableSnapshot = MutableStateFlow(ProjectionSnapshot())

    override val capabilities: Set<ProjectionCapability> = emptySet()
    override val snapshot: StateFlow<ProjectionSnapshot> = mutableSnapshot.asStateFlow()

    override fun settings(): ProjectionSettings = ProjectionSettings()

    override fun saveSettings(settings: ProjectionSettings) = Unit

    override suspend fun connectVehicle(request: ProjectionRequest): Boolean {
        unsupported(request)
        return false
    }

    override suspend fun requestScreenCapturePermission(): Boolean {
        val request = mutableSnapshot.value.request ?: return false
        unsupported(request)
        return false
    }

    override suspend fun requestScreenCapturePermission(request: ProjectionRequest): Boolean {
        unsupported(request)
        return false
    }

    override suspend fun start(request: ProjectionRequest): Boolean {
        unsupported(request)
        return false
    }

    override suspend fun stop(): Boolean {
        mutableSnapshot.value = ProjectionSnapshot()
        return true
    }

    override suspend fun runDynamicTest(request: ProjectionRequest): Boolean {
        unsupported(request)
        return false
    }

    override fun availableCarLinkProtocols(): List<String> = emptyList()

    override fun copyLogs(): String = mutableSnapshot.value.logs.joinToString("\n") { it.format() }

    override fun enterLandscapeViewer(): Boolean = false

    override fun exitLandscapeViewer(): Boolean = false

    @Composable
    override fun Preview(modifier: Modifier) {
        Box(modifier)
    }

    private fun unsupported(request: ProjectionRequest) {
        mutableSnapshot.value = ProjectionSnapshot(
            request = request,
            phase = io.github.lswlc33.zeehocoui.projection.ProjectionPhase.Failed,
            message = UNSUPPORTED,
        )
    }
}

public val LocalProjectionHostPort = staticCompositionLocalOf<ProjectionHostPort> { NoProjectionHostPort }

/** 投屏预览卡圆角：页面卡片、占位与 Android 预览 Surface 共用，切换时不跳变。 */
public val PREVIEW_CORNER_RADIUS: androidx.compose.ui.unit.Dp = 22.dp
