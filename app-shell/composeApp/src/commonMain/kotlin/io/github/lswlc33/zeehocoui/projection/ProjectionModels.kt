package io.github.lswlc33.zeehocoui.projection

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import kotlinx.serialization.json.JsonObject

/** The three kinds of content that share the vehicle projection transport. */
public enum class ProjectionMode {
    Mirror,
    CarLink,
    Navigation,
}

/** The user-visible milestones for each projection mode. */
public enum class ProjectionStep {
    Permission,
    LocalSource,
    VehicleOutput,
}

/** A transport phase is only advanced by an accepted native result. */
public enum class ProjectionPhase {
    Idle,
    Preparing,
    AwaitingPermission,
    Connecting,
    SourceStarting,
    SourceReady,
    Handshaking,
    WaitingFirstFrame,
    Streaming,
    Stopping,
    Failed,
}

public enum class ProjectionMapKind {
    Motorcycle,
    Walking,
    Driving,
    Electric,
}

/** How the phone reaches the vehicle network before any output starts. */
public enum class ProjectionConnectionMode {
    /** Android only: Wi-Fi Direct group negotiated from the pairing credentials. */
    AutomaticP2p,
    /** The user joins the vehicle Wi-Fi by hand; output starts only after the SSID matches. */
    ManualWifi,
    CarPlay,
    CarLife,
}

/** One instrument class of the upstream target table: it fixes the output frame size. */
public data class ProjectionInstrument(
    val id: String,
    val title: String,
    val width: Int,
    val height: Int,
    val fps: Int,
) {
    public val aspectRatio: Float get() = if (height <= 0) 16f / 9f else width.toFloat() / height
}

public const val AMAP_PROTOCOL: String = "AMAP_PRIVILEGED"

public enum class AmapAccess { Shizuku, Root }

internal val String.isAmapProtocol: Boolean
    get() = this == AMAP_PROTOCOL

internal val ProjectionRequest.amapProtocol: String?
    get() = (content as? ProjectionContent.LocalCarLink)?.protocol?.takeIf { mode == ProjectionMode.CarLink && it.isAmapProtocol }

// Virtual displays are opt-in, even when there are no installed CarLife hosts.
internal val ProjectionCatalog.defaultLinkHosts: List<ProjectionLinkHost>
    get() {
        val hosts = linkHosts.filterNot { it.id.isAmapProtocol }
        return hosts.filter { it.installed }.ifEmpty { hosts }
    }

internal fun ProjectionCatalog.protocolHosts(supportsAmap: Boolean, autoLabel: String): List<ProjectionLinkHost> {
    val normal = defaultLinkHosts
    if (!supportsAmap) return normal
    val amap = linkHosts.filter { it.installed && it.id.isAmapProtocol }
    if (amap.isEmpty()) return normal
    return normal.ifEmpty { listOf(ProjectionLinkHost("AUTO", autoLabel, false)) } + amap
}

/** A phone-side CarLife class host the local car link can launch. */
public data class ProjectionLinkHost(
    val id: String,
    val title: String,
    val installed: Boolean,
    val protocolMinor: Int = 0,
)

/** Environment facts for the vehicle connection. Never carries the Wi-Fi password itself. */
public data class ProjectionWifiState(
    val wifiEnabled: Boolean = false,
    /** A Wi-Fi route is present; it is the vehicle only when [vehicleConnected] is true. */
    val wifiConnected: Boolean = false,
    val vehicleConnected: Boolean = false,
    val hotspotActive: Boolean = false,
    val directSupported: Boolean = false,
    val permissionGranted: Boolean = false,
    /** Pairing credentials (SSID, password, P2P address) were parsed from the vehicle response. */
    val credentialsAvailable: Boolean = false,
    val ssid: String = "",
    /** Shown only on the settings page and copied on explicit request; never logged. */
    val password: String = "",
    /** A CastErrors style code; blank when the environment is ready. */
    val environmentError: String = "",
)

/** Everything the settings page and the workspaces need to render target-specific options. */
public data class ProjectionCatalog(
    val instruments: List<ProjectionInstrument> = emptyList(),
    val linkHosts: List<ProjectionLinkHost> = emptyList(),
    val wifi: ProjectionWifiState = ProjectionWifiState(),
) {
    public fun instrument(id: String): ProjectionInstrument? = instruments.firstOrNull { it.id == id }
}

public data class ProjectionSettings(
    val targetModel: String = "ZEEHO",
    val targetWidth: Int = 1024,
    val targetHeight: Int = 480,
    val connectionMode: ProjectionConnectionMode = ProjectionConnectionMode.AutomaticP2p,
    /** Reuse the saved vehicle network automatically on the next projection. */
    val rememberConnection: Boolean = true,
    val protocol: String = "AUTO",
    val fps: Int = 30,
    val quality: String = "auto",
    val mapKind: ProjectionMapKind = ProjectionMapKind.Driving,
    val followTheme: Boolean = true,
    val displayMode: String = "original",
    val amapAccess: AmapAccess = AmapAccess.Shizuku,
)

public sealed interface ProjectionContent {
    public data object FullScreenMirror : ProjectionContent
    public data class LocalCarLink(
        val protocol: String,
        val amapAccess: AmapAccess = AmapAccess.Shizuku,
    ) : ProjectionContent
    public data class NavigationMap(
        val mapKind: ProjectionMapKind,
        val destinationQuery: String = "",
        val routeReady: Boolean = false,
        val cruise: Boolean = false,
        /** Renderer arguments already in the native frame format; empty keeps the vehicle idle. */
        val frameArgs: JsonObject = JsonObject(emptyMap()),
    ) : ProjectionContent
}

public data class ProjectionRequest(
    val mode: ProjectionMode,
    val content: ProjectionContent,
    val settings: ProjectionSettings,
    val identity: AppFeatureIdentity? = null,
    val requestId: String = "projection-${mode.name.lowercase()}",
)

/** A bounded result from a platform adapter. Sensitive values must never be put in message. */
public data class ProjectionDriverResult(
    val accepted: Boolean = true,
    val permissionGranted: Boolean = false,
    val sourceReady: Boolean = false,
    val connected: Boolean = false,
    val firstFrame: Boolean = false,
    val mapReady: Boolean = false,
    val previewAvailable: Boolean = false,
    val message: String = "",
    val wifi: ProjectionWifiState = ProjectionWifiState(),
)

/** Platform work is deliberately expressed as small, serial steps. */
public interface ProjectionDriver {
    public suspend fun prepare(request: ProjectionRequest): ProjectionDriverResult = ProjectionDriverResult()
    /** Brings the phone onto the vehicle network before capture or output; idempotent. */
    public suspend fun connectVehicle(request: ProjectionRequest): ProjectionDriverResult =
        ProjectionDriverResult(accepted = true, connected = true)
    /** Environment facts only; it must never join a network, request permission or start output. */
    public suspend fun environment(): ProjectionWifiState = ProjectionWifiState()
    public suspend fun requestScreenCapturePermission(request: ProjectionRequest): ProjectionDriverResult =
        ProjectionDriverResult(accepted = false, message = "screen_capture_unsupported")
    public suspend fun startLocalSource(request: ProjectionRequest): ProjectionDriverResult =
        ProjectionDriverResult(accepted = false, message = "local_source_unsupported")
    public suspend fun startVehicleOutput(request: ProjectionRequest): ProjectionDriverResult =
        ProjectionDriverResult(accepted = false, message = "vehicle_output_unsupported")
    public suspend fun runDynamicTest(request: ProjectionRequest): ProjectionDriverResult =
        ProjectionDriverResult(accepted = false, message = "dynamic_test_unsupported")
    public suspend fun stop(): Boolean = true
}

public data class ProjectionSnapshot(
    val request: ProjectionRequest? = null,
    val phase: ProjectionPhase = ProjectionPhase.Idle,
    val step: ProjectionStep? = null,
    val completedSteps: Set<ProjectionStep> = emptySet(),
    val sourceReady: Boolean = false,
    val connected: Boolean = false,
    val firstFrame: Boolean = false,
    val previewAvailable: Boolean = false,
    val message: String = "",
    val logs: List<ProjectionLogEntry> = emptyList(),
    val wifi: ProjectionWifiState = ProjectionWifiState(),
    val dynamicTest: Boolean = false,
) {
    public val active: Boolean
        get() = phase != ProjectionPhase.Idle && phase != ProjectionPhase.Failed
}

/** No-op driver used by previews, unsupported platforms and unit tests. */
public object NoProjectionDriver : ProjectionDriver
