package io.github.lswlc33.zeehocoui.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.projection.ProjectionCatalog
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import io.github.lswlc33.zeehocoui.projection.ProjectionSnapshot
import io.github.lswlc33.zeehocoui.projection.ProjectionWifiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

public interface ProjectionMapHost {
    public val available: Boolean

    @Composable
    public fun Preview(modifier: Modifier = Modifier)

    @Composable
    public fun LandscapeViewer(modifier: Modifier = Modifier)
}

public object NoProjectionMapHost : ProjectionMapHost {
    override val available: Boolean = false

    @Composable
    override fun Preview(modifier: Modifier) { Box(modifier) }

    @Composable
    override fun LandscapeViewer(modifier: Modifier) { Box(modifier) }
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

    @Composable
    public fun Preview(modifier: Modifier = Modifier)

    @Composable
    public fun LandscapeViewer(modifier: Modifier = Modifier)

    /** Host lifetime hook for adapters that own a native observation scope. */
    public fun close() {}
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

    @Composable
    override fun LandscapeViewer(modifier: Modifier) {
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
