package io.github.lswlc33.zeehocoui.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionConnectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionDriver
import io.github.lswlc33.zeehocoui.projection.ProjectionDriverResult
import io.github.lswlc33.zeehocoui.projection.ProjectionMapKind
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionOrchestrator
import io.github.lswlc33.zeehocoui.projection.ProjectionPhase
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import io.github.lswlc33.zeehocoui.projection.ProjectionStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Compatibility adapter while native projection transports move behind ProjectionHostPort.
 * It is the only common caller of the old media and CarPlay seams.
 */
@Suppress("DEPRECATION")
public class MediaProjectionHostAdapter(
    private val media: MediaHostPort,
    private val carPlay: IosCarPlayBridge = NoIosCarPlayBridge,
    private val mapHost: ProjectionMapHost = NoProjectionMapHost,
) : ProjectionHostPort {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var currentRequest: ProjectionRequest? = null
    private var currentIdentity: AppFeatureIdentity? = null
    private var closed = false

    private val driver = Driver()
    private val orchestrator = ProjectionOrchestrator(
        driver = driver,
        identityCurrent = { identity -> currentIdentity == identity },
    )

    override val capabilities: Set<ProjectionCapability> = buildSet {
        if (mapHost.available || MediaCapability.ScreenCast in media.capabilities) {
            add(ProjectionCapability.Navigation)
        }
        if (MediaCapability.ScreenCast in media.capabilities) {
            add(ProjectionCapability.ScreenCapture)
            add(ProjectionCapability.ManualWifi)
        }
        if (MediaCapability.CarLife in media.capabilities || carPlay.available) {
            add(ProjectionCapability.CarLink)
        }
        if (carPlay.available) add(ProjectionCapability.CarPlay)
        if (MediaCapability.ScreenCast in media.capabilities && MediaCapability.CarLife in media.capabilities) {
            add(ProjectionCapability.AutomaticP2p)
        }
    }

    override val snapshot: StateFlow<io.github.lswlc33.zeehocoui.projection.ProjectionSnapshot> = orchestrator.snapshot

    init {
        // Native hosts report source, connection and preview changes through these flows. The
        // orchestrator remains the sole owner of the public phase transitions.
        scope.launch {
            combine(media.snapshot, carPlay.state) { _, _ -> Unit }.collect { syncNativeState() }
        }
    }

    override fun settings(): ProjectionSettings {
        val raw = buildMap {
            putAll(media.castSettings())
            putAll(carPlay.projectionSettings())
        }
        return ProjectionSettings(
            targetModel = raw["targetModel"] ?: raw["model"] ?: "ZEEHO",
            targetWidth = raw["targetWidth"]?.toIntOrNull()?.coerceIn(1, 8192) ?: 1024,
            targetHeight = raw["targetHeight"]?.toIntOrNull()?.coerceIn(1, 8192) ?: 480,
            connectionMode = when (raw["connectionMode"]?.uppercase()) {
                "MANUAL", "MANUAL_WIFI", "WIFI" -> ProjectionConnectionMode.ManualWifi
                "CARPLAY" -> ProjectionConnectionMode.CarPlay
                "CARLIFE", "CAR_WITH" -> ProjectionConnectionMode.CarLife
                else -> ProjectionConnectionMode.AutomaticP2p
            },
            protocol = raw["protocol"] ?: raw["host"] ?: "AUTO",
            fps = raw["fps"]?.toIntOrNull()?.coerceIn(1, 120) ?: 30,
            quality = raw["quality"] ?: "balanced",
            mapKind = when (raw["mapKind"]?.lowercase()) {
                "motorcycle" -> ProjectionMapKind.Motorcycle
                "walking" -> ProjectionMapKind.Walking
                "electric" -> ProjectionMapKind.Electric
                else -> ProjectionMapKind.Driving
            },
            followTheme = raw["followTheme"]?.toBooleanStrictOrNull() ?: true,
        )
    }

    override fun saveSettings(settings: ProjectionSettings) {
        val options = mapOf(
            "targetModel" to settings.targetModel,
            "targetWidth" to settings.targetWidth.toString(),
            "targetHeight" to settings.targetHeight.toString(),
            "connectionMode" to settings.connectionMode.name,
            "protocol" to settings.protocol,
            "fps" to settings.fps.toString(),
            "quality" to settings.quality,
            "mapKind" to settings.mapKind.name,
            "followTheme" to settings.followTheme.toString(),
        )
        media.saveCastSettings(options)
        carPlay.saveProjectionSettings(options)
    }

    override suspend fun requestScreenCapturePermission(): Boolean {
        val request = snapshot.value.request ?: return false
        return requestScreenCapturePermission(request)
    }

    override suspend fun requestScreenCapturePermission(request: ProjectionRequest): Boolean {
        if (!begin(request) || request.mode != ProjectionMode.Mirror) return false
        return orchestrator.requestScreenCapturePermission(request)
    }

    override suspend fun start(request: ProjectionRequest): Boolean {
        if (!begin(request)) return false
        return orchestrator.start(request)
    }

    override suspend fun stop(): Boolean {
        if (closed) return true
        val result = orchestrator.stop()
        currentRequest = null
        currentIdentity = null
        return result
    }

    override suspend fun runDynamicTest(request: ProjectionRequest): Boolean {
        if (!begin(request)) return false
        return orchestrator.runDynamicTest(request)
    }

    override fun availableCarLinkProtocols(): List<String> = buildList {
        if (MediaCapability.CarLife in media.capabilities) add("CARLIFE")
        if (carPlay.available) add("CARPLAY")
    }

    override fun copyLogs(): String = orchestrator.copyableLogs()

    override suspend fun copyLogsToClipboard(): Boolean {
        val logs = copyLogs()
        return logs.isNotBlank() && media.copyText(logs)
    }

    override fun enterLandscapeViewer(): Boolean = ProjectionCapability.LandscapeViewer in capabilities

    override fun exitLandscapeViewer(): Boolean = ProjectionCapability.LandscapeViewer in capabilities

    @Composable
    override fun Preview(modifier: Modifier) {
        val state by snapshot.collectAsState()
        val request = state.request
        if (request?.mode == ProjectionMode.CarLink && useCarPlay(request)) {
            carPlay.Preview(modifier)
        } else if (request?.mode == ProjectionMode.CarLink) {
            media.CarLifePreview(request.identity, modifier)
        } else if (request?.mode == ProjectionMode.Navigation) {
            mapHost.Preview(modifier)
        } else {
            Box(modifier)
        }
    }

    @Composable
    override fun LandscapeViewer(modifier: Modifier) {
        val request = snapshot.value.request
        if (request?.mode == ProjectionMode.Navigation) mapHost.LandscapeViewer(modifier) else Preview(modifier)
    }

    override fun close() {
        if (closed) return
        closed = true
        currentRequest?.let { request ->
            if (request.mode == ProjectionMode.CarLink && useCarPlay(request)) {
                runCatching { carPlay.stop() }
            }
        }
        runCatching { media.cancel() }
        scope.cancel()
        currentRequest = null
        currentIdentity = null
    }

    private fun begin(request: ProjectionRequest): Boolean {
        if (closed || request.identity == null) return false
        val active = snapshot.value
        if (active.active && active.request?.requestId != request.requestId) return false
        currentRequest = request
        currentIdentity = request.identity
        return true
    }

    private suspend fun pollNative(request: ProjectionRequest) {
        val identity = request.identity ?: return
        try {
            when (request.mode) {
                ProjectionMode.Mirror -> media.cast(
                    identity = identity,
                    action = "status",
                    home = castHome(),
                    tier = request.settings.quality,
                    fps = request.settings.fps,
                )
                ProjectionMode.CarLink -> if (!useCarPlay(request)) {
                    media.carLife(identity, "status")
                }
                ProjectionMode.Navigation -> Unit
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A status probe is advisory. The next command still returns an explicit failure.
        }
    }

    private fun useCarPlay(request: ProjectionRequest): Boolean {
        if (!carPlay.available || request.mode != ProjectionMode.CarLink) return false
        if (request.settings.protocol.equals("CARPLAY", ignoreCase = true)) return true
        if (request.settings.connectionMode == ProjectionConnectionMode.CarPlay) return true
        return MediaCapability.CarLife !in media.capabilities
    }

    private fun castHome(): JsonObject = buildJsonObject {
        media.snapshot.value.cast.forEach { (key, value) -> put(key, value) }
        val options = settings()
        put("model", options.targetModel)
        put("width", options.targetWidth)
        put("height", options.targetHeight)
    }

    private fun commandOptions(request: ProjectionRequest): JsonObject = buildJsonObject {
        put("model", request.settings.targetModel)
        put("width", request.settings.targetWidth)
        put("height", request.settings.targetHeight)
        put("protocol", request.settings.protocol)
        put("fps", request.settings.fps)
        put("quality", request.settings.quality)
    }

    private fun syncNativeState() {
        val request = currentRequest ?: return
        val current = snapshot.value
        if (current.phase in setOf(ProjectionPhase.Idle, ProjectionPhase.Failed, ProjectionPhase.Stopping)) return
        val native = nativeState(request)
        if (request.mode == ProjectionMode.CarLink && native.sourceReady && ProjectionStep.LocalSource !in current.completedSteps) {
            orchestrator.notifySourceReady(request.requestId, native.message.ifBlank { "projection_source_ready" })
        }
        val afterSource = snapshot.value
        if (native.connected && afterSource.phase !in setOf(ProjectionPhase.Streaming, ProjectionPhase.Stopping, ProjectionPhase.Failed)) {
            orchestrator.notifyConnected(request.requestId, native.message.ifBlank { "projection_connected" })
        }
        if (native.firstFrame && snapshot.value.phase != ProjectionPhase.Streaming) {
            orchestrator.notifyFirstFrame(request.requestId, native.message.ifBlank { "projection_first_frame" })
        }
    }

    private fun nativeState(request: ProjectionRequest): NativeState = when (request.mode) {
        ProjectionMode.Mirror -> castNativeState()
        ProjectionMode.CarLink -> if (useCarPlay(request)) carPlayNativeState() else carLifeNativeState()
        ProjectionMode.Navigation -> castNativeState()
    }

    private fun castNativeState(): NativeState {
        val status = media.snapshot.value.cast
        val phase = status.text("phase").lowercase()
        val sessionActive = status.boolean("sessionActive")
        val outputPhase = phase in setOf("handshaking", "ready", "casting", "active", "paused", "streaming")
        val firstFrame = status.booleanAny("firstFrame", "previewAvailable", "frameReady")
        return NativeState(
            accepted = MediaCapability.ScreenCast in media.capabilities,
            permissionGranted = status.boolean("permissionGranted") || sessionActive || outputPhase,
            connected = sessionActive && outputPhase,
            firstFrame = firstFrame,
            previewAvailable = firstFrame,
            outputStarted = sessionActive,
            message = status.text("reason", "message", "connection", fallback = phase),
        )
    }

    private fun carLifeNativeState(): NativeState {
        val status = media.snapshot.value.carLife
        val source = status.text("source").lowercase()
        val sourceReady = status.boolean("carLifeRunning") || source.contains("start") || source.contains("ready")
        val outputRunning = status.boolean("outputRunning")
        val firstFrame = status.booleanAny("firstFrame", "previewAvailable", "pagePreview")
        return NativeState(
            accepted = MediaCapability.CarLife in media.capabilities,
            sourceReady = sourceReady,
            connected = status.boolean("connected"),
            firstFrame = firstFrame,
            previewAvailable = firstFrame,
            outputStarted = outputRunning,
            message = status.text("error", "connection", "output", fallback = source),
        )
    }

    private fun carPlayNativeState(): NativeState {
        val state = carPlay.state.value
        val connected = state.phase in setOf(IosCarPlayPhase.Connected, IosCarPlayPhase.Streaming)
        val firstFrame = connected && state.previewReady
        return NativeState(
            accepted = carPlay.available,
            sourceReady = connected,
            connected = connected,
            firstFrame = firstFrame,
            previewAvailable = firstFrame,
            outputStarted = connected,
            message = state.message,
        )
    }

    private inner class Driver : ProjectionDriver {
        override suspend fun prepare(request: ProjectionRequest): ProjectionDriverResult {
            if (request.identity == null) return ProjectionDriverResult(accepted = false, message = "projection_identity_required")
            pollNative(request)
            return when (request.mode) {
                ProjectionMode.Mirror -> {
                    val state = nativeState(request)
                    state.result()
                }
                ProjectionMode.CarLink -> {
                    val state = nativeState(request)
                    state.result()
                }
                ProjectionMode.Navigation -> ProjectionDriverResult(
                    accepted = MediaCapability.ScreenCast in media.capabilities,
                    mapReady = true,
                    previewAvailable = true,
                    message = "navigation_map_ready",
                )
            }
        }

        override suspend fun requestScreenCapturePermission(request: ProjectionRequest): ProjectionDriverResult {
            if (request.identity == null || ProjectionCapability.ScreenCapture !in capabilities) {
                return ProjectionDriverResult(accepted = false, message = "screen_capture_unsupported")
            }
            val accepted = commandCast(request, "start")
            pollNative(request)
            val state = nativeState(request)
            return state.result(
                accepted = accepted || state.permissionGranted || state.connected,
                message = state.message.ifBlank { if (accepted) "screen_capture_pending" else "screen_capture_rejected" },
            )
        }

        override suspend fun startLocalSource(request: ProjectionRequest): ProjectionDriverResult {
            if (ProjectionCapability.CarLink !in capabilities) {
                return ProjectionDriverResult(accepted = false, message = "car_link_unsupported")
            }
            val accepted = if (useCarPlay(request)) {
                runCatching {
                    carPlay.start(
                        mapOf(
                            "model" to request.settings.targetModel,
                            "width" to request.settings.targetWidth.toString(),
                            "height" to request.settings.targetHeight.toString(),
                            "protocol" to request.settings.protocol,
                            "fps" to request.settings.fps.toString(),
                            "quality" to request.settings.quality,
                        ),
                    )
                }.getOrDefault(false)
            } else {
                commandCarLife(request, "source")
            }
            pollNative(request)
            return nativeState(request).result(
                accepted = accepted || nativeState(request).sourceReady || nativeState(request).connected,
                message = nativeState(request).message.ifBlank { if (accepted) "projection_source_pending" else "projection_source_rejected" },
            )
        }

        override suspend fun startVehicleOutput(request: ProjectionRequest): ProjectionDriverResult {
            var state = nativeState(request)
            if (state.outputStarted) return state.result()
            val accepted = when (request.mode) {
                ProjectionMode.Mirror -> commandCast(request, "start")
                ProjectionMode.CarLink -> {
                    if (useCarPlay(request)) {
                        // CarPlay's start command owns both the source and its receiver session.
                        state.connected
                    } else {
                        commandCarLife(request, "output")
                    }
                }
                ProjectionMode.Navigation -> commandCast(request, "start")
            }
            pollNative(request)
            state = nativeState(request)
            return state.result(
                accepted = accepted || state.outputStarted || state.connected,
                message = state.message.ifBlank { if (accepted) "projection_output_pending" else "projection_output_rejected" },
            )
        }

        override suspend fun runDynamicTest(request: ProjectionRequest): ProjectionDriverResult {
            if (request.mode != ProjectionMode.CarLink || ProjectionCapability.CarLink !in capabilities) {
                return ProjectionDriverResult(accepted = false, message = "dynamic_test_unsupported")
            }
            val accepted = if (useCarPlay(request)) {
                runCatching { carPlay.action("keyframe") }.getOrDefault(false)
            } else {
                commandCarLife(request, "test")
            }
            pollNative(request)
            val state = nativeState(request)
            return state.result(
                accepted = accepted || state.firstFrame || state.connected,
                message = state.message.ifBlank { if (accepted) "dynamic_test_pending" else "dynamic_test_rejected" },
            )
        }

        override suspend fun stop() {
            val request = currentRequest ?: return
            val identity = request.identity ?: return
            try {
                when (request.mode) {
                    ProjectionMode.Mirror -> media.cast(identity, "stop", castHome())
                    ProjectionMode.CarLink -> if (useCarPlay(request)) {
                        carPlay.stop()
                    } else {
                        media.carLife(identity, "stop-output")
                        media.carLife(identity, "stop-source")
                    }
                    ProjectionMode.Navigation -> media.cast(identity, "stop", castHome())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Stop remains idempotent even when the native session already disappeared.
            }
        }

        private suspend fun commandCast(request: ProjectionRequest, action: String): Boolean {
            val identity = request.identity ?: return false
            return try {
                media.cast(
                    identity = identity,
                    action = action,
                    home = castHome(),
                    tier = request.settings.quality,
                    fps = request.settings.fps,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

        private suspend fun commandCarLife(request: ProjectionRequest, action: String): Boolean {
            val identity = request.identity ?: return false
            return try {
                media.carLife(identity, action, commandOptions(request))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
    }

    private data class NativeState(
        val accepted: Boolean = true,
        val permissionGranted: Boolean = false,
        val sourceReady: Boolean = false,
        val connected: Boolean = false,
        val firstFrame: Boolean = false,
        val previewAvailable: Boolean = false,
        val outputStarted: Boolean = false,
        val message: String = "",
    ) {
        fun result(
            accepted: Boolean = this.accepted,
            message: String = this.message,
        ): ProjectionDriverResult = ProjectionDriverResult(
            accepted = accepted,
            permissionGranted = permissionGranted,
            sourceReady = sourceReady,
            connected = connected,
            firstFrame = firstFrame,
            previewAvailable = previewAvailable,
            message = message,
        )
    }
}

private fun JsonObject.boolean(key: String): Boolean = text(key).equals("true", ignoreCase = true)

private fun JsonObject.booleanAny(vararg keys: String): Boolean = keys.any(::boolean)
