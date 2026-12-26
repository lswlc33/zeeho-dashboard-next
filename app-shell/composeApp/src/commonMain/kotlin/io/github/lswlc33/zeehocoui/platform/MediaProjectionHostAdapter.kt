package io.github.lswlc33.zeehocoui.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.projection.ProjectionCatalog
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * The unified projection host on top of the platform media seam.
 *
 * It owns no protocol: connection, capture and instrument output stay in the native
 * `CastService` / `ProjectionService` chain reached through [MediaHostPort]. What it
 * adds is the one thing the pages must never do themselves — sequencing the vehicle
 * network, the content source and the instrument output into a single request, and
 * refusing to report a frame that the platform has not actually produced.
 */
@Suppress("DEPRECATION")
public class MediaProjectionHostAdapter(
    private val media: MediaHostPort,
    private val carPlay: IosCarPlayBridge = NoIosCarPlayBridge,
    private val mapHost: ProjectionMapHost = NoProjectionMapHost,
    /** Reads the last `vehicle_home` reply; its `wifiAddress` carries the pairing credentials. */
    private val vehicleHome: () -> JsonObject? = { null },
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
        if (MediaCapability.CarLife in media.capabilities) add(ProjectionCapability.DynamicTest)
        if (carPlay.available) add(ProjectionCapability.CarPlay)
        // Wi-Fi Direct group negotiation exists only on the Android cast chain.
        if (MediaCapability.ScreenCast in media.capabilities && MediaCapability.CarLife in media.capabilities) {
            add(ProjectionCapability.AutomaticP2p)
        }
        if (mapHost.available) add(ProjectionCapability.LandscapeViewer)
    }

    override val snapshot: StateFlow<io.github.lswlc33.zeehocoui.projection.ProjectionSnapshot> = orchestrator.snapshot

    init {
        // Native hosts report source, connection and preview changes through these flows. The
        // orchestrator remains the sole owner of the public phase transitions.
        scope.launch {
            combine(media.snapshot, carPlay.state) { _, _ -> Unit }.collect { syncNativeState() }
        }
    }

    /* ------------------------------------------------------------------ settings */

    override fun settings(): ProjectionSettings {
        val raw = buildMap {
            putAll(media.castSettings())
            putAll(carPlay.projectionSettings())
        }
        val carLife = media.snapshot.value.carLife
        val savedModel = carLife.text("model").ifBlank { raw["targetModel"].orEmpty() }
        val savedHost = carLife.text("hostMode").ifBlank { raw["protocol"].orEmpty() }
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
        val mediaOptions = mapOf(
            "fps" to settings.fps.toString(),
            "quality" to settings.quality,
            "displayMode" to settings.displayMode,
            "connectionMode" to settings.connectionMode.name,
            "rememberConnection" to settings.rememberConnection.toString(),
            "mapKind" to settings.mapKind.name,
            "followTheme" to settings.followTheme.toString(),
        )
        media.saveCastSettings(mediaOptions)
        carPlay.saveProjectionSettings(mediaOptions + mapOf("targetModel" to settings.targetModel))
        scope.launch {
            // The instrument class is owned by the native CarLife session: it fixes the
            // output frame size and which P2P device name counts as the selected meter.
            val identity = currentIdentity ?: return@launch
            val selected = instrument(settings.targetModel)?.id ?: return@launch
            runCatching { media.carLife(identity, "model", buildJsonObject { put("model", selected) }) }
            runCatching {
                media.carLife(identity, "host", buildJsonObject { put("host", settings.protocol.ifBlank { HOST_AUTO }) })
            }
        }
    }

    /* ------------------------------------------------------------------- catalog */

    override fun catalog(): ProjectionCatalog {
        val carLife = media.snapshot.value.carLife
        val instruments = rows(carLife["models"]).mapNotNull { row ->
            ProjectionInstrument(
                id = row.text("id"),
                title = row.text("title").ifBlank { row.text("id") },
                width = row.text("width").toIntOrNull() ?: 0,
                height = row.text("height").toIntOrNull() ?: 0,
                fps = row.text("fps").toIntOrNull() ?: 0,
            ).takeIf { it.id.isNotBlank() && it.width > 0 && it.height > 0 }
        }
        val hosts = rows(carLife["linkHosts"]).mapNotNull { row ->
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
        val cast = media.snapshot.value.cast
        val environment = cast.text("environmentError")
        val pairing = CastPairing.parse(pairingText())
        val credentials = cast.text("profileAvailable") == "true" || pairing?.valid == true
        val vehicleConnected = cast.text("wifiVerified") == "true" ||
            media.snapshot.value.carLife.text("connected") == "true"
        return ProjectionWifiState(
            wifiEnabled = cast.text("wifiEnabled") == "true" || environment == "wifi_permission_denied" ||
                environment == "hotspot_active" || environment == "wifi_direct_unsupported",
            wifiConnected = vehicleConnected || environment.isBlank(),
            vehicleConnected = vehicleConnected,
            hotspotActive = environment == "hotspot_active",
            directSupported = environment != "wifi_direct_unsupported",
            permissionGranted = environment != "wifi_permission_denied",
            credentialsAvailable = credentials,
            // The network name is shown to the user; the password is copied only on request.
            ssid = cast.text("ssid").ifBlank { pairing?.ssid.orEmpty() },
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
        return runCatching { media.cast(identity, "wifi-settings", castHome()) }.getOrDefault(false)
    }

    override fun enterLandscapeViewer(): Boolean = ProjectionCapability.LandscapeViewer in capabilities

    override fun exitLandscapeViewer(): Boolean = ProjectionCapability.LandscapeViewer in capabilities

    @Composable
    override fun Preview(modifier: Modifier) {
        val state by snapshot.collectAsState()
        val request = state.request
        when {
            request == null -> Unit
            request.mode == ProjectionMode.CarLink && useCarPlay(request) -> carPlay.Preview(modifier)
            request.mode == ProjectionMode.CarLink -> media.CarLifePreview(request.identity, modifier)
            request.mode == ProjectionMode.Navigation -> mapHost.Preview(modifier)
            // Mirroring has no frame tap on this platform yet; the page draws its own waiting
            // state so a mirror preview can never be mistaken for a navigation map.
            else -> Unit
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

    /* ------------------------------------------------------------------- wiring */

    private fun begin(request: ProjectionRequest): Boolean {
        if (closed || request.identity == null) return false
        val active = snapshot.value
        if (active.active && active.request?.requestId != request.requestId) return false
        currentRequest = request
        currentIdentity = request.identity
        return true
    }

    /** The pairing text from the vehicle response; it is the only source of SSID and password. */
    private fun pairingText(): String = vehicleHome()?.text("wifiAddress").orEmpty()

    private fun instrument(id: String): ProjectionInstrument? = catalog().instrument(id)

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
        // Without the pairing text the native cast chain has no SSID, password or P2P
        // address and every action would silently degrade to "not ready".
        pairingText().takeIf { it.isNotBlank() }?.let { put("wifiAddress", it) }
    }

    private fun commandOptions(request: ProjectionRequest): JsonObject = buildJsonObject {
        put("model", request.settings.targetModel)
        put("width", request.settings.targetWidth)
        put("height", request.settings.targetHeight)
        put("protocol", request.settings.protocol)
        put("fps", request.settings.fps)
        put("quality", request.settings.quality)
    }

    /**
     * The native CarPlay session validates the instrument size and the vehicle hotspot
     * credentials before it starts; the pairing text is the only place they come from.
     */
    private fun carPlayOptions(request: ProjectionRequest): Map<String, String> {
        val profile = CastPairing.parse(pairingText())
        return mapOf(
            "model" to request.settings.targetModel,
            "width" to request.settings.targetWidth.toString(),
            "height" to request.settings.targetHeight.toString(),
            "protocol" to request.settings.protocol,
            "fps" to request.settings.fps.toString(),
            "quality" to request.settings.quality,
            "channel" to (profile?.channel ?: 36).toString(),
            "ssid" to profile?.ssid.orEmpty(),
            "password" to profile?.password.orEmpty(),
        )
    }

    private fun navigationArgs(request: ProjectionRequest): JsonObject {
        val content = request.content as? ProjectionContent.NavigationMap
        val base = buildJsonObject {
            put("width", request.settings.targetWidth.coerceIn(320, 3840))
            put("height", request.settings.targetHeight.coerceIn(240, 2160))
            put("mode", request.settings.mapKind.name)
            put("cruise", content?.cruise == true)
        }
        val frame = content?.frameArgs ?: JsonObject(emptyMap())
        return JsonObject(base + frame)
    }

    /**
     * Polls the native status so the snapshot reflects the real session. A failed probe
     * is advisory: the next command still returns an explicit failure.
     */
    private suspend fun pollNative(request: ProjectionRequest) {
        val identity = request.identity ?: return
        try {
            when (request.mode) {
                ProjectionMode.Mirror -> media.cast(
                    identity = identity,
                    action = "status",
                    home = castHome(),
                    tier = request.settings.quality,
                    displayMode = request.settings.displayMode,
                    fps = request.settings.fps,
                )
                ProjectionMode.CarLink -> if (!useCarPlay(request)) media.carLife(identity, "status")
                ProjectionMode.Navigation -> media.carLife(identity, "status")
            }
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
        ProjectionMode.Mirror -> castNativeState()
        ProjectionMode.CarLink -> if (useCarPlay(request)) carPlayNativeState() else carLifeNativeState()
        ProjectionMode.Navigation -> carLifeNativeState(navigation = true)
    }

    private fun castNativeState(): NativeState {
        val status = media.snapshot.value.cast
        val phase = status.text("phase").lowercase()
        val sessionActive = status.text("sessionActive") == "true"
        val outputPhase = phase in setOf("handshaking", "ready", "casting", "active", "paused", "streaming")
        val firstFrame = status.text("firstFrame") == "true" || status.text("previewAvailable") == "true"
        return NativeState(
            accepted = MediaCapability.ScreenCast in media.capabilities,
            permissionGranted = status.text("permissionGranted") == "true" || sessionActive || outputPhase,
            connected = (status.text("wifiVerified") == "true" || sessionActive) && (outputPhase || sessionActive),
            firstFrame = firstFrame,
            previewAvailable = firstFrame,
            outputStarted = sessionActive,
            message = status.text("reason", "message", "connection", fallback = phase),
            wifi = wifiState(),
        )
    }

    private fun carLifeNativeState(navigation: Boolean = false): NativeState {
        val status = media.snapshot.value.carLife
        val source = status.text("source").lowercase()
        val sourceReady = status.text("carLifeRunning") == "true" || source.contains("start") || source.contains("ready")
        val outputRunning = status.text("outputRunning") == "true"
        val firstFrame = status.text("firstFrame") == "true" || status.text("previewAvailable") == "true"
        val navigationRunning = status.text("navigationRunning") == "true"
        return NativeState(
            accepted = MediaCapability.CarLife in media.capabilities,
            sourceReady = if (navigation) navigationRunning else sourceReady,
            connected = status.text("connected") == "true",
            firstFrame = firstFrame,
            previewAvailable = firstFrame || navigationRunning,
            outputStarted = outputRunning,
            message = status.text("error", "connection", "output", fallback = source),
            wifi = wifiState(),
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
            if (request.identity == null) return ProjectionDriverResult(accepted = false, message = "需要账号与车辆信息")
            pollNative(request)
            val state = nativeState(request)
            return when (request.mode) {
                ProjectionMode.Mirror -> state.result()
                ProjectionMode.CarLink -> state.result()
                ProjectionMode.Navigation -> ProjectionDriverResult(
                    accepted = MediaCapability.CarLife in media.capabilities || MediaCapability.ScreenCast in media.capabilities,
                    mapReady = true,
                    previewAvailable = true,
                    message = "导航内容已就绪",
                    wifi = state.wifi,
                )
            }
        }

        override suspend fun environment(): ProjectionWifiState {
            val identity = currentIdentity
            if (identity != null) pollNative(currentRequest ?: return wifiState())
            return wifiState()
        }

        /**
         * Brings the phone onto the vehicle network. Android negotiates the Wi-Fi Direct
         * group from the pairing credentials (or, in manual mode, only verifies the SSID
         * the user joined by hand). iOS has no P2P: it joins the vehicle hotspot through
         * the system prompt or relies on the CarPlay session.
         */
        override suspend fun connectVehicle(request: ProjectionRequest): ProjectionDriverResult {
            val identity = request.identity ?: return ProjectionDriverResult(accepted = false, message = "需要账号与车辆信息")
            if (request.mode == ProjectionMode.CarLink && useCarPlay(request)) {
                return ProjectionDriverResult(accepted = true, connected = true, message = "CarPlay 会话由启动步骤建立")
            }
            pollNative(request)
            nativeState(request).takeIf { it.connected }?.let { return it.result() }
            val manual = request.settings.connectionMode == ProjectionConnectionMode.ManualWifi
            val environment = wifiState()
            if (manual && !environment.wifiEnabled) {
                return ProjectionDriverResult(accepted = false, message = "Wi-Fi 未开启，请先开启 Wi-Fi 并连接车机网络", wifi = environment)
            }
            return when (request.mode) {
                ProjectionMode.Mirror -> {
                    if (pairingText().isBlank() && !manual) {
                        ProjectionDriverResult(accepted = false, message = "缺少车机配对信息，请先在投放设置中手动连接车机 Wi-Fi", wifi = environment)
                    } else {
                        val action = if (manual) "check" else "connect"
                        val accepted = commandCast(request, action)
                        pollNative(request)
                        val state = nativeState(request)
                        state.result(
                            accepted = accepted || state.connected,
                            message = state.message.ifBlank { if (state.connected) "车机网络已连接" else "车机网络连接失败，请确认车机已进入投屏模式" },
                        )
                    }
                }
                ProjectionMode.CarLink, ProjectionMode.Navigation -> {
                    val accepted = runCatching { media.carLife(identity, "vehicle-connect") }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(false)
                    pollNative(request)
                    val state = nativeState(request)
                    state.result(
                        accepted = accepted || state.connected,
                        message = state.message.ifBlank { if (state.connected) "车机网络已连接" else "未找到车机，请确认车机已进入投屏模式" },
                    )
                }
            }
        }

        override suspend fun requestScreenCapturePermission(request: ProjectionRequest): ProjectionDriverResult {
            if (request.identity == null || ProjectionCapability.ScreenCapture !in capabilities) {
                return ProjectionDriverResult(accepted = false, message = "此设备不支持录屏")
            }
            val accepted = commandCast(request, "start")
            pollNative(request)
            val state = nativeState(request)
            return state.result(
                accepted = accepted || state.permissionGranted || state.connected,
                message = state.message.ifBlank { if (accepted) "等待录屏授权" else "录屏授权被拒绝" },
            )
        }

        override suspend fun startLocalSource(request: ProjectionRequest): ProjectionDriverResult {
            if (ProjectionCapability.CarLink !in capabilities) {
                return ProjectionDriverResult(accepted = false, message = "此设备不支持手机互联")
            }
            val accepted = if (useCarPlay(request)) {
                runCatching { carPlay.start(carPlayOptions(request)) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(false)
            } else {
                commandCarLife(request, "source")
            }
            pollNative(request)
            val state = nativeState(request)
            return state.result(
                accepted = accepted || state.sourceReady || state.connected,
                message = state.message.ifBlank { if (accepted) "已启动本机车联，等待画面" else "本机车联启动失败" },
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
                        waitForInstrumentRoute()
                        commandCarLife(request, "output")
                    }
                }
                ProjectionMode.Navigation -> {
                    waitForInstrumentRoute()
                    runCatching { media.carLife(request.identity!!, "navigation-start", navigationArgs(request)) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(false)
                }
            }
            pollNative(request)
            state = nativeState(request)
            return state.result(
                accepted = accepted || state.outputStarted || state.connected,
                message = state.message.ifBlank { if (accepted) "车机输出已启动，等待首帧" else "车机输出启动失败" },
            )
        }

        override suspend fun runDynamicTest(request: ProjectionRequest): ProjectionDriverResult {
            if (ProjectionCapability.DynamicTest !in capabilities) {
                return ProjectionDriverResult(accepted = false, message = "此设备不支持动态图投送测试")
            }
            val identity = request.identity ?: return ProjectionDriverResult(accepted = false, message = "需要账号与车辆信息")
            waitForInstrumentRoute()
            val accepted = runCatching { media.carLife(identity, "test") }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(false)
            pollNative(request)
            val state = nativeState(request)
            val streaming = media.snapshot.value.carLife.text("testPattern") == "true"
            return state.result(
                accepted = accepted || streaming,
                firstFrame = streaming,
                previewAvailable = streaming,
                connected = streaming || state.connected,
                message = if (streaming) "动态测试图正在投送" else state.message.ifBlank { "动态图测试启动失败" },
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
                    ProjectionMode.Navigation -> media.carLife(identity, "navigation-stop")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Stop remains idempotent even when the native session already disappeared.
            }
        }

        /** The instrument route is negotiated asynchronously; output is rejected without it. */
        private suspend fun waitForInstrumentRoute() {
            withTimeoutOrNull(ROUTE_WAIT_MS) {
                while (media.snapshot.value.carLife.text("connected") != "true") delay(150)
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
                    displayMode = request.settings.displayMode,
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
        val wifi: ProjectionWifiState = ProjectionWifiState(),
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
        /** Bounded wait for the P2P route; `navigation-connect` itself allows 45 s. */
        private const val ROUTE_WAIT_MS = 46_000L
        private const val HOST_AUTO = "AUTO"
        private const val DEFAULT_INSTRUMENT = "ZEEHO"
    }
}

private fun rows(value: kotlinx.serialization.json.JsonElement?): List<JsonObject> =
    (value as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
