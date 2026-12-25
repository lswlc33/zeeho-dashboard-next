package io.github.lswlc33.zeehocoui.projection

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity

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

public enum class ProjectionConnectionMode {
    AutomaticP2p,
    ManualWifi,
    CarPlay,
    CarLife,
}

public enum class ProjectionMapKind {
    Motorcycle,
    Walking,
    Driving,
    Electric,
}

public data class ProjectionSettings(
    val targetModel: String = "ZEEHO",
    val targetWidth: Int = 1024,
    val targetHeight: Int = 480,
    val connectionMode: ProjectionConnectionMode = ProjectionConnectionMode.AutomaticP2p,
    val protocol: String = "AUTO",
    val fps: Int = 30,
    val quality: String = "balanced",
    val mapKind: ProjectionMapKind = ProjectionMapKind.Driving,
    val followTheme: Boolean = true,
)

public sealed interface ProjectionContent {
    public data object FullScreenMirror : ProjectionContent
    public data class LocalCarLink(val protocol: String) : ProjectionContent
    public data class NavigationMap(
        val mapKind: ProjectionMapKind,
        val destinationQuery: String = "",
        val routeReady: Boolean = false,
        val cruise: Boolean = false,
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
)

/** Platform work is deliberately expressed as small, serial steps. */
public interface ProjectionDriver {
    public suspend fun prepare(request: ProjectionRequest): ProjectionDriverResult = ProjectionDriverResult()
    public suspend fun requestScreenCapturePermission(request: ProjectionRequest): ProjectionDriverResult =
        ProjectionDriverResult(accepted = false, message = "screen_capture_unsupported")
    public suspend fun startLocalSource(request: ProjectionRequest): ProjectionDriverResult =
        ProjectionDriverResult(accepted = false, message = "local_source_unsupported")
    public suspend fun startVehicleOutput(request: ProjectionRequest): ProjectionDriverResult =
        ProjectionDriverResult(accepted = false, message = "vehicle_output_unsupported")
    public suspend fun runDynamicTest(request: ProjectionRequest): ProjectionDriverResult =
        ProjectionDriverResult(accepted = false, message = "dynamic_test_unsupported")
    public suspend fun stop() {}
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
) {
    public val active: Boolean
        get() = phase != ProjectionPhase.Idle && phase != ProjectionPhase.Failed
}

/** No-op driver used by previews, unsupported platforms and unit tests. */
public object NoProjectionDriver : ProjectionDriver
