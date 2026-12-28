package io.github.lswlc33.zeehocoui.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.projection.ProjectionCatalog
import io.github.lswlc33.zeehocoui.projection.ProjectionConnectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionDriver
import io.github.lswlc33.zeehocoui.projection.ProjectionDriverResult
import io.github.lswlc33.zeehocoui.projection.ProjectionInstrument
import io.github.lswlc33.zeehocoui.projection.ProjectionLinkHost
import io.github.lswlc33.zeehocoui.projection.ProjectionMapKind
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionOrchestrator
import io.github.lswlc33.zeehocoui.projection.ProjectionPhase
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import io.github.lswlc33.zeehocoui.projection.ProjectionStep
import io.github.lswlc33.zeehocoui.projection.ProjectionWifiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The unified projection host.
 *
 * It owns no protocol: every mode (whole-phone mirror, local car link, navigation map) is one
 * [MediaHostPort.project] call with a different [io.github.lswlc33.zeehocoui.projection.ProjectionContent],
 * and the platform engine owns connection, encoding and the instrument protocol. What this
 * adapter adds is the sequencing the pages must never do themselves — vehicle network first,
 * then the content, then the instrument output — and the refusal to report a frame the engine
 * has not produced.
 */
public class MediaProjectionHostAdapter(
    private val media: MediaHostPort,
    private val carPlay: IosCarPlayBridge = NoIosCarPlayBridge,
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
        val cast = MediaCapability.ScreenCast in media.capabilities
        val carLife = MediaCapability.CarLife in media.capabilities
        // Navigation frames are produced by the Android engine's CarLife transport; iOS has
        // no native map-frame producer and must not advertise the capability.
        if (carLife) add(ProjectionCapability.Navigation)
        if (cast) {
            add(ProjectionCapability.ScreenCapture)
            add(ProjectionCapability.ManualWifi)
        }
        if (carLife || carPlay.available) add(ProjectionCapability.CarLink)
        if (carLife) add(ProjectionCapability.DynamicTest)
        if (carPlay.available) add(ProjectionCapability.CarPlay)
        // Wi-Fi Direct group negotiation exists only on the Android engine.
        if (cast && carLife) add(ProjectionCapability.AutomaticP2p)
        add(ProjectionCapability.LandscapeViewer)
    }

    override val snapshot: StateFlow<io.github.lswlc33.zeehocoui.projection.ProjectionSnapshot> = orchestrator.snapshot

    init {
        // The engine reports source, connection and frame changes through this flow. The
        // orchestrator remains the sole owner of the public phase transitions.
        scope.launch {
            combine(media.snapshot, carPlay.state) { _, _ -> Unit }.collect { syncNativeState() }
        }
    }

    /* ------------------------------------------------------------------ settings */

    override fun settings(): ProjectionSettings {
        val raw = media.castSettings() + carPlay.projectionSettings()
        val engine = media.snapshot.value.carLife
        // The user's last choice wins; the engine snapshot is the fallback for a first run.
        val savedModel = raw["targetModel"].orEmpty().ifBlank { engine.text("model") }
        val savedHost = raw["protocol"].orEmpty().ifBlank { engine.text("hostMode") }
        val savedInstrument = instrument(savedModel)
        return ProjectionSettings(
            targetModel = savedModel.ifBlank { DEFAULT_INSTRUMENT },
            targetWidth = savedInstrument?.width ?: raw["targetWidth"]?.toIntOrNull()?.coerceIn(1, 8192) ?: 1024,
            targetHeight = savedInstrument?.height ?: raw["targetHeight"]?.toIntOrNull()?.coerceIn(1, 8192) ?: 480,
            connectionMode = when (raw["connectionMode"]?.uppercase()) {
                "MANUAL", "MANUAL_WIFI", "WIFI" -> ProjectionConnectionMode.ManualWifi
                "CARPLAY" -> ProjectionConnectionMode.CarPlay
                "CARLIFE", "CAR_WITH" -> ProjectionConnectionMode.CarLife
                else -> ProjectionConnectionMode.AutomaticP2p
            },
            rememberConnection = raw["rememberConnection"]?.toBooleanStrictOrNull() ?: true,
            protocol = savedHost.ifBlank { HOST_AUTO },
            fps = raw["fps"]?.toIntOrNull()?.coerceIn(1, 120) ?: 30,
            quality = raw["quality"] ?: "auto",
            mapKind = when (raw["mapKind"]?.lowercase()) {
                "motorcycle" -> ProjectionMapKind.Motorcycle
                "walking" -> ProjectionMapKind.Walking
                "electric" -> ProjectionMapKind.Electric
                else -> ProjectionMapKind.Driving
            },
            followTheme = raw["followTheme"]?.toBooleanStrictOrNull() ?: true,
            displayMode = raw["displayMode"] ?: "original",
        )
    }

    override fun saveSettings(settings: ProjectionSettings) {
        media.saveCastSettings(
            mapOf(
                "fps" to settings.fps.toString(),
                "quality" to settings.quality,
                "displayMode" to settings.displayMode,
                "connectionMode" to settings.connectionMode.name,
                "rememberConnection" to settings.rememberConnection.toString(),
                "mapKind" to settings.mapKind.name,
                "followTheme" to settings.followTheme.toString(),
                "targetModel" to settings.targetModel,
                "protocol" to settings.protocol,
            ),
        )
        carPlay.saveProjectionSettings(mapOf("targetModel" to settings.targetModel))
        // The instrument class and link host are owned by the engine: they fix the output
        // frame size and which local car link app is launched. The settings page is often
        // opened before any projection request exists, so remember the pending choice and
        // apply it on the next request rather than dropping it.
        pendingEngineConfig = EngineConfig(settings.targetModel, settings.protocol, settings.fps, settings.quality, settings.displayMode)
        val identity = currentIdentity ?: return
        scope.launch { applyEngineConfig(identity) }
    }

    /* ------------------------------------------------------------------- catalog */

    override fun catalog(): ProjectionCatalog {
        val engine = media.snapshot.value.carLife
        val instruments = rows(engine["models"]).mapNotNull { row ->
            ProjectionInstrument(
                id = row.text("id"),
                title = row.text("title").ifBlank { row.text("id") },
                width = row.text("width").toIntOrNull() ?: 0,
                height = row.text("height").toIntOrNull() ?: 0,
                fps = row.text("fps").toIntOrNull() ?: 0,
            ).takeIf { it.id.isNotBlank() && it.width > 0 && it.height > 0 }
        }
        val hosts = rows(engine["linkHosts"]).mapNotNull { row ->
            ProjectionLinkHost(
                id = row.text("id"),
                title = row.text("title").ifBlank { row.text("id") },
                installed = row.text("installed") == "true",
                protocolMinor = row.text("protocolMinor").toIntOrNull() ?: 0,
            ).takeIf { it.id.isNotBlank() }
        }.ifEmpty {
            if (carPlay.available) listOf(ProjectionLinkHost("CARPLAY", "CarPlay", installed = true)) else emptyList()
        }
        return ProjectionCatalog(instruments = instruments, linkHosts = hosts, wifi = wifiState())
    }

    /** Environment facts only. It never joins a network, requests a permission or starts output. */
    private fun wifiState(): ProjectionWifiState {
        val engine = media.snapshot.value.carLife
        val environment = engine.text("environmentError")
        val vehicleConnected = engine.text("connected") == "true" || engine.text("vehicleWifiRoute") == "true"
        return ProjectionWifiState(
            wifiEnabled = engine.text("wifiEnabled") == "true",
            wifiConnected = vehicleConnected || environment.isBlank(),
            vehicleConnected = vehicleConnected,
            hotspotActive = environment == "hotspot_active",
            directSupported = engine.text("directSupported") == "true",
            permissionGranted = environment != "wifi_permission_denied",
            credentialsAvailable = engine.text("profileAvailable") == "true",
            ssid = engine.text("ssid"),
            password = engine.text("password"),
            environmentError = environment,
        )
    }

    /* ------------------------------------------------------------------ actions */

    override suspend fun connectVehicle(request: ProjectionRequest): Boolean {
        if (!begin(request)) return false
        return orchestrator.connectVehicle(request)
    }

    override suspend fun requestScreenCapturePermission(): Boolean {
        val request = snapshot.value.request ?: return false
        return requestScreenCapturePermission(request)
    }

    override suspend fun requestScreenCapturePermission(request: ProjectionRequest): Boolean {
        if (!begin(request) || request.mode != ProjectionMode.Mirror) return false
        return orchestrator.requestScreenCapturePermission(request)
    }

    override suspend fun startLocalSource(request: ProjectionRequest): Boolean {
        if (!begin(request)) return false
        return orchestrator.startLocalSource(request)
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

    override fun availableCarLinkProtocols(): List<String> = catalog().linkHosts
        .filter { it.installed }
        .map { it.id }
        .ifEmpty { catalog().linkHosts.map { it.id } }

    override fun copyLogs(): String = orchestrator.copyableLogs()

    override suspend fun copyLogsToClipboard(): Boolean {
        val logs = copyLogs()
        return logs.isNotBlank() && media.copyText(logs)
    }

    override suspend fun openWifiSettings(): Boolean {
        val identity = currentIdentity ?: return false
        return runCatching { media.openProjectionWifiSettings().also { media.project(identity, "status") } }.getOrDefault(false)
    }

    override fun enterLandscapeViewer(): Boolean = ProjectionCapability.LandscapeViewer in capabilities

    override fun exitLandscapeViewer(): Boolean = ProjectionCapability.LandscapeViewer in capabilities

    @Composable
    override fun Preview(modifier: Modifier) { PreviewWithFrameState(modifier) {} }

    @Composable
    override fun PreviewWithFrameState(modifier: Modifier, onFrameState: (Boolean) -> Unit) {
        val state by snapshot.collectAsState()
        val mediaState by media.snapshot.collectAsState()
        val request = state.request
        val castLive = mediaState.cast.text("sessionActive") == "true" || mediaState.cast.text("previewReady") == "true"
        when {
            // Mirroring and car link show the live engine surface. Navigation has no surface
            // here: the page draws the real map, so a mirror preview can never fall back to a map.
            request == null && castLive -> media.CarLifePreviewWithFrameState(currentIdentity, modifier, onFrameState)
            request == null -> Box(modifier)
            request.mode == ProjectionMode.CarLink && useCarPlay(request) -> carPlay.Preview(modifier)
            request.mode == ProjectionMode.Navigation -> media.ProjectionNavigationPreview(request.identity, modifier)
            else -> media.CarLifePreviewWithFrameState(request.identity, modifier, onFrameState)
        }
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

    /* ------------------------------------------------------------------- wiring */

    private fun begin(request: ProjectionRequest): Boolean {
        if (closed || request.identity == null) return false
        val active = snapshot.value
        if (active.active && active.request?.requestId != request.requestId) return false
        currentRequest = request
        currentIdentity = request.identity
        return true
    }

    private data class EngineConfig(
        val model: String,
        val protocol: String,
        val fps: Int,
        val quality: String,
        val displayMode: String,
    )

    private var pendingEngineConfig: EngineConfig? = null

    /**
     * Pushes the selected instrument class, link host and output shape to the engine.
     * Returns false when a step was refused so the caller keeps the pending choice and
     * retries instead of silently dropping it.
     */
    private suspend fun applyEngineConfig(identity: AppFeatureIdentity): Boolean {
        val pending = pendingEngineConfig ?: return true
        var ok = true
        suspend fun apply(key: String, build: () -> JsonObject) {
            val accepted = runCatching { media.configureProjection(identity, key, build()) }.getOrDefault(false)
            if (!accepted) ok = false
        }
        instrument(pending.model)?.let { chosen ->
            apply("model") { buildJsonObject { put("model", chosen.id) } }
        }
        if (pending.protocol.isNotBlank()) apply("host") { buildJsonObject { put("host", pending.protocol) } }
        apply("fps") { buildJsonObject { put("fps", pending.fps) } }
        apply("quality") { buildJsonObject { put("quality", pending.quality) } }
        if (pending.displayMode.isNotBlank()) apply("displayMode") { buildJsonObject { put("displayMode", pending.displayMode) } }
        return ok
    }

    private fun instrument(id: String): ProjectionInstrument? = catalog().instrument(id)

    private fun useCarPlay(request: ProjectionRequest): Boolean {
        if (!carPlay.available || request.mode != ProjectionMode.CarLink) return false
        if (request.settings.protocol.equals("CARPLAY", ignoreCase = true)) return true
        if (request.settings.connectionMode == ProjectionConnectionMode.CarPlay) return true
        return MediaCapability.CarLife !in media.capabilities
    }

    private fun navigationArgs(request: ProjectionRequest): JsonObject {
        val content = request.content as? io.github.lswlc33.zeehocoui.projection.ProjectionContent.NavigationMap
        val base = buildJsonObject {
            put("width", request.settings.targetWidth.coerceIn(320, 3840))
            put("height", request.settings.targetHeight.coerceIn(240, 2160))
            put("mode", request.settings.mapKind.name)
            put("cruise", content?.cruise == true)
        }
        return JsonObject(base + (content?.frameArgs ?: JsonObject(emptyMap())))
    }

    private fun engineContent(request: ProjectionRequest): io.github.lswlc33.zeehocoui.projection.ProjectionContent? =
        when (request.mode) {
            ProjectionMode.Mirror -> io.github.lswlc33.zeehocoui.projection.ProjectionContent.FullScreenMirror
            ProjectionMode.CarLink -> io.github.lswlc33.zeehocoui.projection.ProjectionContent.LocalCarLink(request.settings.protocol)
            ProjectionMode.Navigation -> io.github.lswlc33.zeehocoui.projection.ProjectionContent.NavigationMap(
                mapKind = request.settings.mapKind,
                cruise = (request.content as? io.github.lswlc33.zeehocoui.projection.ProjectionContent.NavigationMap)?.cruise == true,
                frameArgs = navigationArgs(request),
            )
        }

    /** Re-reads the engine so the snapshot reflects the real session; a failed probe is advisory. */
    private suspend fun pollNative(request: ProjectionRequest) {
        val identity = request.identity ?: return
        try {
            if (useCarPlay(request)) return
            media.project(identity, "status", args = buildJsonObject { put("mode", request.mode.name) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A status probe is advisory. The next command still returns an explicit failure.
        }
    }

    private fun syncNativeState() {
        val request = currentRequest ?: return
        val current = snapshot.value
        if (current.phase in setOf(ProjectionPhase.Idle, ProjectionPhase.Failed, ProjectionPhase.Stopping)) return
        val native = nativeState(request)
        if (request.mode == ProjectionMode.CarLink && native.sourceReady && ProjectionStep.LocalSource !in current.completedSteps) {
            orchestrator.notifySourceReady(request.requestId, native.message.ifBlank { "本机车联画面已就绪" })
        }
        val afterSource = snapshot.value
        if (native.connected && afterSource.phase !in setOf(ProjectionPhase.Streaming, ProjectionPhase.Stopping, ProjectionPhase.Failed)) {
            orchestrator.notifyConnected(request.requestId, native.message.ifBlank { "车机连接已建立" })
        }
        if (native.firstFrame && snapshot.value.phase != ProjectionPhase.Streaming) {
            orchestrator.notifyFirstFrame(request.requestId, native.message.ifBlank { "已收到首帧" })
        }
    }

    private fun nativeState(request: ProjectionRequest): NativeState = when (request.mode) {
        ProjectionMode.Mirror -> engineNativeState(sourceReady = { it.text("localScreenRunning") == "true" })
        ProjectionMode.CarLink -> if (useCarPlay(request)) carPlayNativeState()
        else engineNativeState(sourceReady = { it.text("carLifeRunning") == "true" })
        ProjectionMode.Navigation -> engineNativeState(
            sourceReady = { it.text("navigationRunning") == "true" },
            navigation = true,
        )
    }

    private fun engineNativeState(sourceReady: (JsonObject) -> Boolean, navigation: Boolean = false): NativeState {
        val engine = media.snapshot.value.carLife
        // iOS ReplayKit mirror state lives in the `cast` map; Android's engine owns `carLife`.
        val cast = media.snapshot.value.cast
        val outputRunning = engine.text("outputRunning") == "true"
        val testPattern = engine.text("testPattern") == "true"
        val castSession = cast.text("sessionActive") == "true"
        val castPreviewReady = cast.text("previewReady") == "true"
        return NativeState(
            accepted = true,
            permissionGranted = engine.text("permissionGranted") == "true" ||
                engine.text("localScreenRunning") == "true" || castSession,
            sourceReady = sourceReady(engine) || (navigation && castSession),
            connected = engine.text("connected") == "true" || cast.text("wifiVerified") == "true",
            firstFrame = engine.text("firstFrame") == "true" || castPreviewReady,
            previewAvailable = engine.text("previewAvailable") == "true" || castSession || castPreviewReady,
            outputStarted = outputRunning || castSession,
            message = engine.text("error", "connection", "output", fallback = engine.text("source"))
                .ifBlank { cast.text("reason", fallback = cast.text("phase")) },
            wifi = wifiState(),
            testPattern = testPattern,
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
            val identity = request.identity ?: return ProjectionDriverResult(accepted = false, message = "需要账号与车辆信息")
            if (applyEngineConfig(identity)) pendingEngineConfig = null
            pollNative(request)
            val state = nativeState(request)
            return when (request.mode) {
                ProjectionMode.Mirror, ProjectionMode.CarLink -> state.result()
                ProjectionMode.Navigation -> ProjectionDriverResult(
                    accepted = ProjectionCapability.Navigation in capabilities,
                    mapReady = true,
                    connected = state.connected,
                    message = "导航内容已就绪",
                    wifi = state.wifi,
                )
            }
        }

        override suspend fun environment(): ProjectionWifiState {
            currentRequest?.let { pollNative(it) }
            return wifiState()
        }

        /**
         * Brings the phone onto the vehicle network. Android negotiates the Wi-Fi Direct group
         * from the pairing credentials; manual mode only verifies the network the user joined.
         * iOS has no P2P: CarPlay establishes its own session.
         */
        override suspend fun connectVehicle(request: ProjectionRequest): ProjectionDriverResult {
            val identity = request.identity ?: return ProjectionDriverResult(accepted = false, message = "需要账号与车辆信息")
            if (request.mode == ProjectionMode.CarLink && useCarPlay(request)) {
                return ProjectionDriverResult(accepted = true, connected = true, message = "CarPlay 会话由启动步骤建立")
            }
            pollNative(request)
            nativeState(request).takeIf { it.connected }?.let { return it.result() }
            // "Reconnect automatically" off means the user joins the vehicle Wi-Fi by hand:
            // only verify that join instead of negotiating P2P behind their back.
            val manual = request.settings.connectionMode == ProjectionConnectionMode.ManualWifi || !request.settings.rememberConnection
            val environment = wifiState()
            if (manual && !environment.wifiEnabled) {
                return ProjectionDriverResult(accepted = false, message = "Wi-Fi 未开启，请先开启 Wi-Fi 并连接车机网络", wifi = environment)
            }
            if (manual && !environment.vehicleConnected && !environment.credentialsAvailable) {
                return ProjectionDriverResult(
                    accepted = false,
                    message = "请先在系统 Wi-Fi 中连接车机网络（或关闭“下次自动连接”）",
                    wifi = environment,
                )
            }
            val accepted = command(request) { media.connectProjection(identity, manual) }
            pollNative(request)
            val state = nativeState(request)
            return state.result(
                accepted = accepted && state.connected,
                connected = state.connected,
                message = when {
                    state.connected -> "车机网络已连接"
                    environment.environmentError == "wifi_disabled" -> "Wi-Fi 未开启，请先开启 Wi-Fi"
                    environment.environmentError == "hotspot_active" -> "热点已开启，请先关闭热点"
                    environment.environmentError == "wifi_permission_denied" -> "缺少附近设备或定位权限"
                    !environment.credentialsAvailable && !manual -> "缺少车机配对信息，请在投放设置中手动连接车机 Wi-Fi"
                    else -> state.message.ifBlank { "未找到车机，请确认车机已进入投屏模式" }
                },
            )
        }

        override suspend fun requestScreenCapturePermission(request: ProjectionRequest): ProjectionDriverResult {
            val identity = request.identity
            if (identity == null || ProjectionCapability.ScreenCapture !in capabilities) {
                return ProjectionDriverResult(accepted = false, message = "此设备不支持录屏")
            }
            // Ask for screen capture before touching the vehicle network: the system consent
            // dialog must appear immediately, and the granted result is cached by the host for
            // the later start step. Connection is handled by the output step.
            val granted = command(request) { media.project(it, "request-permission") }
            pollNative(request)
            val state = nativeState(request)
            val permission = granted || state.permissionGranted
            return state.copy(permissionGranted = permission).result(
                accepted = permission,
                message = if (permission) "录屏权限已获得" else "录屏权限未授予",
            )
        }

        override suspend fun startLocalSource(request: ProjectionRequest): ProjectionDriverResult {
            if (ProjectionCapability.CarLink !in capabilities) {
                return ProjectionDriverResult(accepted = false, message = "此设备不支持手机互联")
            }
            val accepted = if (useCarPlay(request)) {
                runCatching { carPlay.start(mapOf("model" to request.settings.targetModel)) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(false)
            } else {
                // Step 1 only starts the local car link source (host app + link); the
                // instrument output is started separately by the second step.
                command(request) { media.project(it, "start-source", engineContent(request)) }
            }
            pollNative(request)
            val state = nativeState(request)
            return state.result(
                accepted = accepted || state.sourceReady,
                message = state.message.ifBlank { if (accepted) "已启动本机车联，等待画面" else "本机车联启动失败" },
            )
        }

        override suspend fun startVehicleOutput(request: ProjectionRequest): ProjectionDriverResult {
            nativeState(request).takeIf { it.outputStarted }?.let { return it.result() }
            val accepted = when (request.mode) {
                ProjectionMode.CarLink -> if (useCarPlay(request)) {
                    nativeState(request).connected
                } else {
                    command(request) { media.project(it, "start", engineContent(request)) }
                }
                ProjectionMode.Mirror, ProjectionMode.Navigation ->
                    command(request) { media.project(it, "start", engineContent(request)) }
            }
            pollNative(request)
            val state = nativeState(request)
            return state.result(
                accepted = accepted || state.outputStarted || state.connected,
                message = state.message.ifBlank { if (accepted) "车机输出已启动，等待首帧" else "车机输出启动失败" },
            )
        }

        override suspend fun runDynamicTest(request: ProjectionRequest): ProjectionDriverResult {
            if (ProjectionCapability.DynamicTest !in capabilities) {
                return ProjectionDriverResult(accepted = false, message = "此设备不支持动态图投送测试")
            }
            val accepted = command(request) { media.project(it, "test") }
            pollNative(request)
            val state = nativeState(request)
            val streaming = state.testPattern
            return state.result(
                accepted = accepted || streaming,
                firstFrame = streaming,
                previewAvailable = streaming,
                connected = streaming || state.connected,
                message = if (streaming) "动态测试图正在投送" else state.message.ifBlank { "动态图测试启动失败，请先连接车机" },
            )
        }

        override suspend fun stop() {
            val request = currentRequest ?: return
            val identity = request.identity ?: return
            try {
                if (request.mode == ProjectionMode.CarLink && useCarPlay(request)) carPlay.stop()
                else media.project(identity, "stop")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Stop remains idempotent even when the engine session already disappeared.
            }
        }

        private suspend fun command(request: ProjectionRequest, block: suspend (AppFeatureIdentity) -> Boolean): Boolean {
            val identity = request.identity ?: return false
            return try {
                block(identity)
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
        val wifi: ProjectionWifiState = ProjectionWifiState(),
        val testPattern: Boolean = false,
    ) {
        fun result(
            accepted: Boolean = this.accepted,
            message: String = this.message,
            firstFrame: Boolean = this.firstFrame,
            previewAvailable: Boolean = this.previewAvailable,
            connected: Boolean = this.connected,
        ): ProjectionDriverResult = ProjectionDriverResult(
            accepted = accepted,
            permissionGranted = permissionGranted,
            sourceReady = sourceReady,
            connected = connected,
            firstFrame = firstFrame,
            previewAvailable = previewAvailable,
            message = message,
            wifi = wifi,
        )
    }

    public companion object {
        private const val HOST_AUTO = "AUTO"
        private const val DEFAULT_INSTRUMENT = "ZEEHO"
    }
}

private fun rows(value: kotlinx.serialization.json.JsonElement?): List<JsonObject> =
    (value as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
