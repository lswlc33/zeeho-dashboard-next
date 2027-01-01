package com.example.carwithin

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import io.github.lswlc33.zeehocoui.projection.AmapAccess
import io.github.lswlc33.zeehocoui.ui.ProjectionHudState
import io.github.lswlc33.zeehocoui.ui.ProjectionNavFix
import android.Manifest
import android.app.Notification
import io.github.lswlc33.zeehowebnext.AppLog
import io.github.lswlc33.zeehowebnext.R
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.location.LocationManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import com.example.carwithin.vendor.carlife.CarLifeLink
import com.example.carwithin.vendor.media.H264Decoder
import io.github.lswlc33.zeehowebnext.vehiclelink.CastP2pLink
import io.github.lswlc33.zeehowebnext.vehiclelink.CastProfile
import io.github.lswlc33.zeehowebnext.CouiMainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Bounded wait for the instrument route and the P2P rescan throttle. */
private const val CONNECT_TIMEOUT_MS = 45_000L
private const val RESCAN_INTERVAL_MS = 3_000L
private const val LOCAL_SCREEN_RESIZE_DEBOUNCE_MS = 160L
private const val LOCAL_SCREEN_FIRST_FRAME_TIMEOUT_MS = 350L
private const val LOCAL_SCREEN_RETIRED_READER_GRACE_MS = 1_200L
private const val LOCAL_SCREEN_RESIZE_RETRIES = 2

internal data class ProjectionState(
    val source: String = "车机互联未连接",
    val connection: String = "仪表未连接",
    val output: String = "投屏未开始",
    val peers: List<WifiP2pDevice> = emptyList(),
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val carLifeRunning: Boolean = false,
    val amapTarget: AmapTarget? = null,
    val amapAccess: AmapAccess? = null,
    val amapError: String = "",
    val linkError: String = "",
    val outputError: String = "",
    val localScreenRunning: Boolean = false,
    val navigationRunning: Boolean = false,
    val navigationFix: ProjectionNavFix? = null,
    val width: Int = InstrumentOutput.WIDTH,
    val height: Int = InstrumentOutput.HEIGHT,
    val outputRunning: Boolean = false,
    /** True after the encoder actually wrote a frame to the instrument link. */
    val firstFrameSent: Boolean = false,
    val testPattern: Boolean = false,
    val fps: Int = 60,
    val displayMode: String = "fullscreen",
    val highQuality: Boolean = true,
    val highRateSupported: Boolean = false,
    val keyActions: Map<CarLifeKeyBinding, CarLifeKeyAction> = emptyMap(),
    val model: InstrumentModel = InstrumentModel.ZEEHO,
    val hostMode: String = LocalCarLifeHost.MODE_AUTO,
    val displayArea: DisplayArea = DisplayArea.FULL,
    val logs: List<String> = emptyList(),
) {
    val amapProtocol: String get() = amapTarget?.protocol.orEmpty()
    val amapSize: AmapSize
        get() = if (amapTarget != null) AmapSize(width, height)
            else AmapSize.forProfile(model.profile, displayArea)
}

private class LocalScreenCapture(
    val projection: MediaProjection,
    val callback: MediaProjection.Callback,
    val requestedSize: Pair<Int, Int>?,
    val densityDpi: Int,
    val width: Int,
    val height: Int,
    val reader: ImageReader,
    val display: VirtualDisplay,
    val bitmap: Bitmap,
    val buffer: ByteArray,
) {
    var lastFrameAt = 0L
    var firstFrameAt = 0L
    var resizeRecoveryAttempts = 0
}

/**
 * The one content contract of the projection engine. Every phone-to-instrument feature
 * hands one of these to [ProjectionService.project]; connection, encoding and the
 * instrument protocol are shared and never chosen by the caller.
 */
internal sealed interface ProjectionContent {
    /** Whole-phone mirroring from an already granted MediaProjection result. */
    data class Screen(val resultCode: Int, val resultData: Intent, val requestedSize: Pair<Int, Int>? = null) : ProjectionContent
    /** The local car link host (CarLife / CarWith / Car+ / Jovi) feeding the instrument. */
    data class CarLink(val hostMode: String, val amapAccess: AmapAccess) : ProjectionContent
    /** Navigation frames rendered from [args] (route, origin, HUD text). */
    data class Navigation(val args: JsonObject) : ProjectionContent
}

/** What the caller asks the engine to do with a [ProjectionContent]. */
internal enum class ProjectionAction { Connect, Start, Stop, Test, Status }

class ProjectionService : Service() {
    internal inner class LocalBinder : Binder() {
        val service get() = this@ProjectionService
    }

    private val main = Handler(Looper.getMainLooper())
    private val receiver = Executors.newSingleThreadExecutor()
    private val sender = Executors.newSingleThreadExecutor()
    private val mutableState = MutableStateFlow(ProjectionState())
    internal val state = mutableState.asStateFlow()
    private val preview = VideoPreview()
    private var previewSurface: Surface? = null
    private lateinit var p2p: P2pController
    private var route: P2pController.Route? = null
    private var source: CarLifeSession? = null
    private var amap: AmapSession? = null
    private var localScreenCapture: LocalScreenCapture? = null
    private val resizeLocalScreenRunnable = Runnable { resizeLocalScreenCapture() }
    private val closeRetiredLocalReadersRunnable = Runnable { closeRetiredLocalReaders() }
    private val retiredLocalReaders = ArrayList<ImageReader>()
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) scheduleLocalScreenResize()
        }
    }
    private var navigationRenderer: ProjectionNavigationRenderer? = null
    private var navigationGps: ProjectionNavigationGps? = null
    private var output: InstrumentOutput? = null
    private var cpuLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var foreground = false
    private var mediaProjectionForeground = false
    private var autoOutput = false
    private val settings by lazy { getSharedPreferences("projection", MODE_PRIVATE) }

    private val keys = CarLifeKeys({ task, delay -> main.postDelayed(task, delay) }, main::removeCallbacks, { binding ->
        state.value.keyActions[binding] ?: binding.defaultAction
    }, { action ->
        val session = source
        if (session != null && action != CarLifeKeyAction.NONE) {
            if (action == CarLifeKeyAction.PLAY_PAUSE) {
                val audio = getSystemService(android.media.AudioManager::class.java)
                val code = android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                audio?.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
                audio?.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
            } else {
                session.link.hardKey(action.wireCode)
            }
        }
    }, {
        if (source == null) pauseOutput() else stopCarLife()
    })

    internal fun selectKeyAction(binding: CarLifeKeyBinding, action: CarLifeKeyAction) {
        settings.edit().putString("key_" + binding.name, action.name).apply()
        mutableState.update { it.copy(keyActions = it.keyActions + (binding to action)) }
    }

    override fun onCreate() {
        super.onCreate()

        val savedModel = settings.getString("instrument_model", null)
            ?.let { saved -> InstrumentModel.entries.firstOrNull { it.name == saved } }
            ?: InstrumentModel.ZEEHO
        val savedHostMode = settings.getString("carlife_host_mode", LocalCarLifeHost.MODE_AUTO)
            ?.takeIf { it == LocalCarLifeHost.MODE_AUTO || LocalCarLifeHost.parseMode(it) != null }
            ?: LocalCarLifeHost.MODE_AUTO
        val profile = savedModel.profile
        val savedArea = DisplayArea(settings.getInt("zeeho_area_left", 0), settings.getInt("zeeho_area_right", 0),
            settings.getInt("zeeho_area_top", 0), settings.getInt("zeeho_area_bottom", 0))
        mutableState.update {
            it.copy(fps = settings.getInt("fps", 60).takeIf { fps -> fps in listOf(20, 25, 30, 60) } ?: 60,
                displayMode = settings.getString("display_mode", "fullscreen").takeIf { it == "original" } ?: "fullscreen",
                highQuality = settings.getBoolean("high_quality", true),
                model = savedModel,
                hostMode = savedHostMode,
                keyActions = CarLifeKeyBinding.entries.associateWith { binding ->
                    val saved = settings.getString("key_" + binding.name, null)
                    CarLifeKeyAction.entries.firstOrNull { action -> action.name == saved } ?: binding.defaultAction
                },
                displayArea = savedArea.takeIf { area -> area.validFor(profile.width(), profile.height()) } ?: DisplayArea.FULL)
        }
        p2p = P2pController(this, object : P2pController.Listener {
            override fun log(message: String) = record(message)
            override fun peers(peers: List<WifiP2pDevice>) = mutableState.update { it.copy(peers = peers) }
            override fun route(next: P2pController.Route?) {
                if (next != route && next?.refines(route) != true) {
                    if (navigationRenderer != null) stopNavigation("仪表连接已断开")
                    else stopOutput(error = if (next == null) getString(R.string.cl_instrument_link_lost) else "")
                    mutableState.update { it.copy(highRateSupported = false) }
                }
                route = next
                if (next == null && localScreenCapture != null) stopLocalScreenCapture("仪表连接已断开")
                if (next == null && navigationRenderer != null) stopNavigation("仪表连接已断开")
                mutableState.update { it.copy(
                    connected = next != null,
                    linkError = if (next != null) "" else it.linkError,
                    connecting = false,
                    connection = next?.let { "已连接 " + it.target().name() } ?: it.connection,
                    output = if (next == null && autoOutput) "等待连接仪表" else it.output,
                ) }
                if (next != null && !p2p.usingWifi()) {
                    val key = state.value.model.name
                    settings.edit().putString("target_name_" + key, next.target().name())
                        .putString("target_mac_" + key, next.target().mac()).apply()
                }
                if (next != null && autoOutput && output == null) startOutput(false)
            }
            override fun connectionStatus(message: String, connecting: Boolean) {
                mutableState.update { it.copy(connection = message, connecting = connecting) }
            }
        })
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "投屏会话", NotificationManager.IMPORTANCE_LOW))
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, main)
    }

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopNavigation()
            stopLocalScreenCapture()
            stopOutput()
            stopCarLife()
        }
        return START_NOT_STICKY
    }

    internal fun scan() = p2p.scan()

    internal fun setDisplayArea(area: DisplayArea) {
        val profile = state.value.model.profile
        if (output != null || amap != null || !area.validFor(profile.width(), profile.height())) return
        settings.edit().putInt("zeeho_area_left", area.left()).putInt("zeeho_area_right", area.right())
            .putInt("zeeho_area_top", area.top()).putInt("zeeho_area_bottom", area.bottom()).apply()
        mutableState.update { it.copy(displayArea = area) }
    }

    internal fun connect(device: WifiP2pDevice) {
        if (!state.value.model.matches(device.deviceName)) return
        runCatching { Target(device.deviceName.orEmpty(), device.deviceAddress.orEmpty()) }
            .onSuccess { p2p.connect(it, false) }
            .onFailure { record("设备缺少完整名称或地址") }
    }

    private fun savedInstrument(): Target? {
        val key = state.value.model.name
        val name = settings.getString("target_name_" + key, null) ?: return null
        val mac = settings.getString("target_mac_" + key, null) ?: return null
        return runCatching { Target(name, mac) }.getOrNull()
    }

    private fun connectDiscoveredTarget(pairedMac: String?): Boolean {
        if (state.value.connected || state.value.connecting) return state.value.connected
        val saved = savedInstrument()
        val device = state.value.peers.firstOrNull { peer ->
            state.value.model.matches(peer.deviceName) && when {
                pairedMac != null -> pairedMac.equals(peer.deviceAddress, ignoreCase = true)
                saved != null -> saved.matches(peer.deviceName, peer.deviceAddress)
                else -> true
            }
        } ?: return false
        connect(device)
        return true
    }

    internal fun disconnect() {
        stopLocalScreenCapture("仪表连接已断开")
        p2p.disconnect()
    }

    internal fun selectModel(modelName: String) {
        val next = InstrumentModel.entries.firstOrNull { it.name == modelName } ?: return
        if (output != null || amap != null) return
        settings.edit().putString("instrument_model", next.name).apply()
        val profile = next.profile
        val nextArea = state.value.displayArea.takeIf { it.validFor(profile.width(), profile.height()) } ?: DisplayArea.FULL
        mutableState.update { it.copy(model = next, displayArea = nextArea) }
        record("切换投屏对象：" + next.title)
    }

    internal fun selectHostMode(mode: String) {
        if (amap != null || source != null || localScreenCapture != null) return
        val normalized = if (mode == LocalCarLifeHost.MODE_AUTO) LocalCarLifeHost.MODE_AUTO
            else LocalCarLifeHost.parseMode(mode)?.name ?: LocalCarLifeHost.MODE_AUTO
        settings.edit().putString("carlife_host_mode", normalized).apply()
        mutableState.update { it.copy(hostMode = normalized) }
        val label = LocalCarLifeHost.parseMode(normalized)?.title ?: "自动识别"
        record("切换连接协议：" + label)
    }

    internal fun resolvedHost(): LocalCarLifeHost? =
        LocalCarLifeHost.resolve(state.value.hostMode, LocalCarLifeHost.installed(this))

    internal fun launchHost(context: android.content.Context) {
        val host = resolvedHost()
        if (host != null) {
            host.launch(context, ::record)
        } else {
            record("未检测到已安装的车联宿主（小米 CarWith / OPPO Car+ / vivo Jovi / 百度 CarLife+），请手动打开车联界面")
        }
    }

    internal fun selectFps(fps: Int) {
        if (source != null || output != null || fps !in listOf(20, 25, 30, 60)) return
        mutableState.update { it.copy(fps = fps) }
        settings.edit().putInt("fps", fps).apply()
    }

    internal fun applyFirmwareMode(ws: Boolean) {
        if (source != null || output != null || localScreenCapture != null) return
        // Keep the saved WS choice when switching to an official vehicle.
        val full = ws && settings.getString("display_mode", "fullscreen") != "original"
        mutableState.update { it.copy(displayMode = if (full) "fullscreen" else "original") }
    }

    internal fun selectDisplayMode(mode: String) {
        if (source != null || output != null || mode !in listOf("original", "fullscreen")) return
        settings.edit().putString("display_mode", mode).apply()
        mutableState.update { it.copy(displayMode = mode) }
    }

    internal fun selectQuality(high: Boolean) {
        if (source != null || output != null) return
        settings.edit().putBoolean("high_quality", high).apply()
        mutableState.update { it.copy(highQuality = high) }
    }

    internal fun startCarLife(withInstrument: Boolean = false, canReconnect: Boolean = false, requestedFps: Int = state.value.fps) {
        if (amap != null || source != null || localScreenCapture != null) return
        if (state.value.testPattern) stopOutput()
        keepRunning()
        val host = resolvedHost()
        val session = CarLifeSession(requestedFps)
        if (host != null) {
            session.link.configureHost(host.protocolMinor, host.defersChannels, host.officialDeviceInfo)
        }
        val hostLabel = host?.title ?: "本机车联组件"
        val protoTag = "4." + (host?.protocolMinor ?: 0) + (if (host?.defersChannels == true) " 延后开通道" else "")
        source = session
        autoOutput = withInstrument
        session.attach(previewSurface)
        mutableState.update { it.copy(carLifeRunning = true, source = "等待 " + hostLabel + " 连接") }
        record("启动车机互联（" + hostLabel + " · " + protoTag + "）")
        session.trace("connect", "fps=$requestedFps timeoutMs=45000")
        receiver.execute { session.link.connect(45_000) }
        if (autoOutput) prepareInstrument(canReconnect)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                receiver.execute { session.link.requestKeyframe() }
            }
        }, 50_000)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                failSource(session, "等待 " + hostLabel + " 首帧超时，请检查车联版本与无线连接界面")
            }
        }, 75_000)
    }

    /**
     * Starts the existing CarLife source and restores the last verified instrument target.
     * Navigation uses this as an orchestration primitive so the user does not have to leave
     * the navigation page and manually repeat the CarLife setup steps.
     */
    internal fun ensureNavigationConnection(canReconnect: Boolean): Boolean {
        if (route != null) return true
        if (source == null) {
            startCarLife(withInstrument = true, canReconnect = canReconnect)
        } else {
            prepareInstrument(canReconnect)
        }
        return true
    }


    private fun prepareInstrument(canReconnect: Boolean) {
        if (route != null) {
            startOutput(false)
            return
        }
        val model = state.value.model
        val key = model.name
        val name = settings.getString("target_name_" + key, null)
        val mac = settings.getString("target_mac_" + key, null)
        val target = if (name != null && mac != null && model.matches(name)) {
            runCatching { Target(name, mac) }.getOrNull()
        } else null
        val message = when {
            state.value.connecting -> "等待连接仪表"
            target == null -> "请在当前输出中选择仪表"
            !canReconnect -> "请在当前输出中授权并连接仪表"
            else -> "正在重连上次的仪表"
        }
        mutableState.update { it.copy(output = message) }
        record("CarLife 自动输出 · " + message)
        if (target != null && canReconnect && !state.value.connecting) p2p.connect(target, true)
    }

    internal fun stopCarLife() {
        stopAmap()
        source?.let { finishSource(it, "CarLife 已停止") }
    }

    private fun failSource(session: CarLifeSession, message: String) {
        if (source !== session) return
        session.trace("source_failed", "picture=${session.hasPicture}", "warn")
        if (!session.fallback.downgrade(false)) {
            finishSource(session, message)
            return
        }
        session.trace("retry", "fps=30")
        val resumeOutput = autoOutput
        source = null
        stopOutput()
        session.close()
        record(message + " · 降至 30 FPS 重试一次")
        startCarLife(withInstrument = resumeOutput, requestedFps = 30)
        launchHost(this)
    }

    private fun finishSource(session: CarLifeSession, message: String) {
        if (source !== session) return
        source = null
        autoOutput = false
        if (!state.value.testPattern) {
            stopOutput()
            mutableState.update { it.copy(output = "投屏已停止") }
        }
        session.close()
        mutableState.update { it.copy(carLifeRunning = false, source = message) }
        record(message)
        releaseForegroundIfIdle()
    }

    internal fun linkFailed(message: Int): Boolean {
        val reason = getString(message)
        mutableState.update { it.copy(linkError = reason, connection = reason) }
        return false
    }

    /** Only a paired SSID on its exact Android Network can become a manual instrument route. */
    internal fun useVehicleWifi(profile: CastProfile): Boolean {
        val wifi = CastP2pLink.targetWifiRoute(this, profile) ?: return false
        val target = Target.pairedWifi(profile.ssid, profile.p2pMac, savedInstrument()) ?: return false
        p2p.useWifi(P2pController.Route(target, wifi.iface, wifi.local, wifi.remote, wifi.network))
        return true
    }

    /** Bounded Wi-Fi Direct discovery after the explicit connection request. */
    internal suspend fun connectVehicle(pairedMac: String? = null): Boolean {
        if (route != null) return true
        mutableState.update { it.copy(linkError = "") }
        val ready = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            var nextScanAt = 0L
            while (!state.value.connected) {
                val now = SystemClock.elapsedRealtime()
                // Throttled fallback: wait for the current attempt before rescanning.
                if (!state.value.connecting && now >= nextScanAt) {
                    scan()
                    nextScanAt = now + RESCAN_INTERVAL_MS
                }
                connectDiscoveredTarget(pairedMac)
                delay(300)
            }
            true
        } != null
        if (!ready) return linkFailed(R.string.cl_instrument_not_found)
        record("仪表路由已连接")
        return true
    }

    /**
     * Starts [content] on the instrument output. The caller has already brought the
     * route up with [connectVehicle]; the engine picks the frame source, starts the
     * encoder session and reports every stage through [record].
     */
    internal suspend fun project(content: ProjectionContent): Boolean {
        if (route == null || !state.value.connected) return linkFailed(R.string.cl_instrument_link_lost)
        // One content at a time: switching content replaces the previous frame source
        // instead of stacking a second encoder on the same instrument output. CarLink is
        // the exception: step 1 may already have started its local source, and step 2
        // only starts the instrument output on top of it.
        if (content is ProjectionContent.CarLink && AmapTarget.fromProtocol(content.hostMode) != null) {
            val session = amap ?: return false
            if (session.target.protocol != content.hostMode || session.access != content.amapAccess || !state.value.carLifeRunning) return false
            startOutput(false)
            return state.value.outputRunning
        }
        if (amap != null) return false
        return when (content) {
            is ProjectionContent.Screen -> {
                if (source != null || navigationRenderer != null) {
                    record("已有投送内容在运行，请先停止"); false
                } else if (localScreenCapture != null) {
                    // The mirror preview is already capturing; starting the projection only
                    // needs the instrument output on top of that source.
                    if (output == null) startOutput(false)
                    state.value.outputRunning
                } else {
                    startLocalScreenCapture(content.resultCode, content.resultData, content.requestedSize)
                }
            }
            is ProjectionContent.CarLink -> {
                if (localScreenCapture != null || navigationRenderer != null) {
                    record("已有投送内容在运行，请先停止"); false
                } else {
                    selectHostMode(content.hostMode)
                    if (source != null) {
                        // The local car link source is already running from step 1.
                        if (output == null) startOutput(false)
                        state.value.carLifeRunning
                    } else {
                        val before = state.value
                        startCarLife(withInstrument = true, canReconnect = true)
                        launchHost(this)
                        state.value.carLifeRunning || state.value.source != before.source
                    }
                }
            }
            is ProjectionContent.Navigation -> {
                if (source != null || localScreenCapture != null || navigationRenderer != null) {
                    record("已有投送内容在运行，请先停止"); false
                } else {
                    startNavigation(content.args)
                }
            }
        }
    }

    /**
     * Phone link step 1: starts the local car link source (the host app and its CarLife
     * link) without starting the instrument output. Idempotent while the source is alive.
     */
    internal fun startCarLinkSource(hostMode: String, amapAccess: AmapAccess): Boolean {
        AmapTarget.fromProtocol(hostMode)?.let { return startAmap(it, amapAccess) }
        if (amap != null) return false
        if (route == null || !state.value.connected) { record("仪表路由未连接，无法启动本机车联"); return false }
        if (source != null) return true
        if (localScreenCapture != null || navigationRenderer != null) { record("已有投送内容在运行，请先停止"); return false }
        selectHostMode(hostMode)
        startCarLife(withInstrument = false, canReconnect = true)
        launchHost(this)
        return source != null
    }

    private fun startAmap(target: AmapTarget, access: AmapAccess): Boolean {
        amap?.let { return it.target == target && it.access == access }
        if (source != null || output != null || localScreenCapture != null || navigationRenderer != null) return false
        if (!target.canLaunch(this)) {
            val message = target.message(this, R.string.cl_amap_missing)
            mutableState.update { it.copy(amapError = message, source = message) }
            return false
        }
        val size = state.value.amapSize
        val session = AmapSession(this, target, access, size, ::amapReady, ::amapFailed)
        amap = session
        autoOutput = false
        keepRunning()
        mutableState.update { it.copy(
            amapTarget = target, amapAccess = access, amapError = "", linkError = "", outputError = "", carLifeRunning = false,
            source = target.message(this, R.string.cl_amap_request), width = size.width, height = size.height,
        ) }
        session.start()
        return true
    }

    private fun amapReady(session: AmapSession, size: AmapSize) {
        if (session !== amap) return
        mutableState.update { it.copy(
            carLifeRunning = true, source = session.target.message(this, R.string.cl_amap_ready), width = size.width, height = size.height,
        ) }
        session.attach(previewSurface)
    }

    private fun amapFailed(session: AmapSession, error: Int) {
        if (session === amap) stopAmap(session.target.message(this, error))
    }

    private fun stopAmap(error: String = "") {
        val session = amap ?: return
        autoOutput = false
        stopOutput()
        amap = null
        session.close()
        val message = error.ifBlank { session.target.message(this, R.string.cl_amap_stopped) }
        mutableState.update { it.copy(
            amapTarget = null, amapAccess = null, amapError = error, carLifeRunning = false, source = message,
            width = InstrumentOutput.WIDTH, height = InstrumentOutput.HEIGHT,
        ) }
        record(message)
        releaseForegroundIfIdle()
    }

    /** Copies the latest mirrored or car link frame into [target] for the Compose preview. */
    internal suspend fun copyPreviewForUi(serial: Long, target: Bitmap?): Pair<Long, Bitmap?> {
        val capture = localScreenCapture
        val result = withContext(Dispatchers.Default) { preview.copyForPreview(serial, target) }
        return if (capture === localScreenCapture) result else serial to null
    }

    /** Copies the exact composed navigation frame also sent to InstrumentOutput. */
    internal suspend fun copyNavigationPreviewForUi(serial: Long, target: Bitmap?): Pair<Long, Bitmap?> {
        val renderer = navigationRenderer ?: return serial to null
        val result = withContext(Dispatchers.Default) { renderer.preview.copyForPreview(serial, target) }
        return if (renderer === navigationRenderer) result else serial to null
    }

    /** Sends the animated test pattern on the same instrument output as real content. */
    internal fun runDynamicTest(): Boolean {
        if (amap != null || route == null || !state.value.connected) return false
        if (source != null || localScreenCapture != null || navigationRenderer != null) stopOutput("切换到动态测试图")
        startOutput(true)
        return state.value.testPattern
    }

    /** Stops the current content and releases the instrument output; the route is kept. */
    internal fun stopProjection() {
        stopNavigation()
        stopLocalScreenCapture()
        if (state.value.testPattern) stopOutput("动态测试图已停止") else stopOutput()
        autoOutput = false
    }

    /**
     * Starts only the local screen capture and the Compose preview, without touching the
     * instrument route or output. The user's capture consent is consumed here so the
     * mirror preview appears as soon as permission is granted.
     */
    internal fun startLocalScreenPreview(resultCode: Int, resultData: Intent, requestedSize: Pair<Int, Int>? = null): Boolean =
        startLocalScreenCapture(resultCode, resultData, requestedSize, previewOnly = true)

    /** Starts the instrument output for an already-capturing mirror preview. */
    internal fun startLocalScreenOutput(): Boolean {
        if (localScreenCapture == null || route == null || !state.value.connected) return false
        if (output == null) startOutput(false)
        return output != null
    }

    internal fun startLocalScreenCapture(
        resultCode: Int,
        resultData: Intent,
        requestedSize: Pair<Int, Int>?,
        previewOnly: Boolean = false,
    ): Boolean {
        if (amap != null || source != null || output != null || localScreenCapture != null) return false
        if (!previewOnly && (route == null || !state.value.connected)) return false
        main.removeCallbacks(resizeLocalScreenRunnable)
        closeRetiredLocalReaders()
        val manager = getSystemService(MediaProjectionManager::class.java) ?: return false
        keepRunning(mediaProjection = true)
        var projection: MediaProjection? = null
        var callback: MediaProjection.Callback? = null
        var capture: LocalScreenCapture? = null
        try {
            val owner = manager.getMediaProjection(resultCode, resultData) ?: run {
                releaseForegroundIfIdle()
                return false
            }
            projection = owner
            val metrics = displayMetricsForCapture()
            val densityDpi = metrics.densityDpi
            val (width, height) = localScreenCaptureSize(requestedSize, metrics)
            val projectionCallback = object : MediaProjection.Callback() {
                override fun onStop() {
                    main.post {
                        if (localScreenCapture?.projection === owner) stopLocalScreenCapture("系统已停止屏幕共享")
                    }
                }

                override fun onCapturedContentResize(width: Int, height: Int) {
                    scheduleLocalScreenResize()
                }
            }
            callback = projectionCallback
            owner.registerCallback(projectionCallback, main)
            val session = createLocalScreenCapture(owner, projectionCallback, requestedSize, densityDpi, width, height)
            capture = session
            preview.clear()
            localScreenCapture = session
            bindLocalScreenCapture(session)
            mutableState.update { it.copy(localScreenRunning = true, source = "本机画面采集中") }
            record(if (previewOnly) "启动本机画面预览" else "启动本机画面投屏")
            if (!previewOnly) startOutput(false)
            return true
        } catch (failure: RuntimeException) {
            capture?.let { session ->
                stopOutput("本机画面投屏启动失败")
                localScreenCapture = null
                releaseLocalScreenCapture(session)
            } ?: run {
                callback?.let { projection?.unregisterCallback(it) }
                projection?.stop()
            }
            mutableState.update { it.copy(localScreenRunning = false, source = "本机画面投屏启动失败") }
            releaseForegroundIfIdle()
            record("本机画面投屏启动失败：" + failure.javaClass.simpleName)
            return false
        }
    }

    @Suppress("DEPRECATION")
    private fun displayMetricsForCapture(): DisplayMetrics {
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            ?: error("默认显示不可用")
        val metrics = DisplayMetrics()
        display.getRealMetrics(metrics)
        return metrics
    }

    private fun localScreenCaptureSize(requestedSize: Pair<Int, Int>?, metrics: DisplayMetrics): Pair<Int, Int> {
        if (requestedSize != null) return requestedSize
        val size = FramePacing.captureSize(state.value.model.profile, metrics.widthPixels, metrics.heightPixels)
        return size[0] to size[1]
    }

    private fun createLocalScreenCapture(
        owner: MediaProjection,
        callback: MediaProjection.Callback,
        requestedSize: Pair<Int, Int>?,
        densityDpi: Int,
        width: Int,
        height: Int,
    ): LocalScreenCapture {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        var bitmap: Bitmap? = null
        try {
            val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap = frame
            val display = owner.createVirtualDisplay(
                "CarWithinLocalScreen", width, height, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, main,
            ) ?: error("本机屏幕虚拟显示创建失败")
            return LocalScreenCapture(
                owner, callback, requestedSize, densityDpi, width, height,
                reader, display, frame, ByteArray(width * height * 4),
            )
        } catch (failure: RuntimeException) {
            bitmap?.recycle()
            reader.close()
            throw failure
        }
    }

    private fun bindLocalScreenCapture(session: LocalScreenCapture) {
        session.reader.setOnImageAvailableListener({ images ->
            if (localScreenCapture !== session) return@setOnImageAvailableListener
            images.acquireLatestImage()?.use { image ->
                val now = SystemClock.uptimeMillis()
                if (now - session.lastFrameAt < 1_000L / minOf(state.value.fps, 30)) return@use
                val plane = image.planes.firstOrNull() ?: return@use
                val crop = image.cropRect
                if (!LocalScreenFrame.copy(
                        plane.buffer, plane.pixelStride, plane.rowStride,
                        image.width, image.height,
                        crop.left, crop.top, crop.right, crop.bottom,
                        session.width, session.height, session.buffer,
                    )
                ) return@use
                if (session.firstFrameAt == 0L) {
                    session.firstFrameAt = now
                    closeRetiredLocalReaders()
                }
                session.lastFrameAt = now
                session.bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(session.buffer))
                preview.update(session.bitmap)
            }
        }, main)
    }

    private fun scheduleLocalScreenResize() {
        main.removeCallbacks(resizeLocalScreenRunnable)
        main.postDelayed(resizeLocalScreenRunnable, LOCAL_SCREEN_RESIZE_DEBOUNCE_MS)
    }

    private fun resizeLocalScreenCapture() {
        val session = localScreenCapture ?: return
        if (session.requestedSize != null) return
        val (width, height) = localScreenCaptureSize(null, displayMetricsForCapture())
        if (width == session.width && height == session.height) return
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val frame = try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        } catch (failure: RuntimeException) {
            reader.close()
            record("本机画面方向切换失败：" + failure.javaClass.simpleName)
            return
        }
        val next = LocalScreenCapture(
            session.projection, session.callback, null, session.densityDpi, width, height,
            reader, session.display, frame, ByteArray(width * height * 4),
        )
        bindLocalScreenCapture(next)
        localScreenCapture = next
        try {
            // Android 14+ allows only one createVirtualDisplay() per MediaProjection session.
            // Detach before resizing so frames rendered at the old size cannot land in the new
            // reader with a different layout; then attach the new surface at the new size.
            session.display.setSurface(null)
            session.display.resize(width, height, session.densityDpi)
            session.display.setSurface(reader.surface)
        } catch (failure: RuntimeException) {
            localScreenCapture = session
            reader.setOnImageAvailableListener(null, null)
            val restored = try {
                session.display.setSurface(null)
                session.display.resize(session.width, session.height, session.densityDpi)
                session.display.setSurface(session.reader.surface)
                true
            } catch (restoreFailure: RuntimeException) {
                false
            }
            reader.close()
            frame.recycle()
            if (restored) {
                record("本机画面方向切换失败：" + failure.javaClass.simpleName)
            } else {
                stopLocalScreenCapture("本机画面方向切换失败")
            }
            return
        }
        session.reader.setOnImageAvailableListener(null, null)
        retireLocalReader(session.reader)
        session.bitmap.recycle()
        armLocalScreenResizeRecovery(next)
    }

    private fun armLocalScreenResizeRecovery(session: LocalScreenCapture) {
        main.postDelayed({
            if (localScreenCapture !== session || session.firstFrameAt != 0L) return@postDelayed
            if (session.resizeRecoveryAttempts >= LOCAL_SCREEN_RESIZE_RETRIES) {
                record("本机画面方向切换后未收到有效画面")
                return@postDelayed
            }
            session.resizeRecoveryAttempts++
            try {
                session.display.setSurface(null)
                session.display.resize(session.width, session.height, session.densityDpi)
                session.display.setSurface(session.reader.surface)
            } catch (failure: RuntimeException) {
                record("本机画面方向切换恢复失败：" + failure.javaClass.simpleName)
                return@postDelayed
            }
            armLocalScreenResizeRecovery(session)
        }, LOCAL_SCREEN_FIRST_FRAME_TIMEOUT_MS)
    }

    private fun retireLocalReader(reader: ImageReader) {
        reader.setOnImageAvailableListener(null, null)
        retiredLocalReaders.add(reader)
        main.removeCallbacks(closeRetiredLocalReadersRunnable)
        main.postDelayed(closeRetiredLocalReadersRunnable, LOCAL_SCREEN_RETIRED_READER_GRACE_MS)
    }

    private fun closeRetiredLocalReaders() {
        main.removeCallbacks(closeRetiredLocalReadersRunnable)
        if (retiredLocalReaders.isEmpty()) return
        retiredLocalReaders.forEach { reader -> runCatching { reader.close() } }
        retiredLocalReaders.clear()
    }

    internal fun stopLocalScreenCapture(message: String = "本机画面投屏已停止") {
        val session = localScreenCapture ?: return
        main.removeCallbacks(resizeLocalScreenRunnable)
        stopOutput(message)
        localScreenCapture = null
        releaseLocalScreenCapture(session)
        preview.clear()
        mutableState.update { it.copy(localScreenRunning = false, source = message) }
        record(message)
        releaseForegroundIfIdle()
    }

    private fun releaseLocalScreenCapture(session: LocalScreenCapture) {
        session.reader.setOnImageAvailableListener(null, null)
        session.display.release()
        session.projection.unregisterCallback(session.callback)
        session.projection.stop()
        session.reader.close()
        session.bitmap.recycle()
        closeRetiredLocalReaders()
    }

    private fun navigationUnavailable(): Boolean {
        val reason = getString(R.string.cl_navigation_gps_unavailable)
        mutableState.update { it.copy(outputError = reason, output = reason) }
        record(reason)
        return false
    }

    internal fun startNavigation(args: JsonObject): Boolean {
        // Cruise mode renders the current vehicle position without a planned
        // destination. Destination mode still requires a validated route.
        val cruise = (args["cruise"] as? JsonPrimitive)?.contentOrNull == "true"
        // The shared navigation page reports whether it has a phone fix, not the Home card preference.
        val mapVisible = (args["mapVisible"] as? JsonPrimitive)?.contentOrNull != "false"
        val hasOrigin = args["origin"] is JsonObject
        if (amap != null || source != null || !mapVisible || !hasOrigin || (route == null && !cruise) || !state.value.connected || localScreenCapture != null || navigationRenderer != null) return false
        val manager = getSystemService(LocationManager::class.java)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED ||
            !manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) return navigationUnavailable()
        if (output != null) stopOutput("切换到导航帧")
        val gps = ProjectionNavigationGps(manager, main) { fix ->
            mutableState.update { it.copy(navigationFix = fix) }
        }
        try {
            keepRunning(navigation = true)
            gps.start()
        } catch (_: SecurityException) {
            if (foreground) releaseForegroundIfIdle() else stopSelf()
            return navigationUnavailable()
        }
        navigationGps = gps
        val renderer = ProjectionNavigationRenderer(this, main, args) { message ->
            record(message)
            mutableState.update { it.copy(output = message) }
        }
        navigationRenderer = renderer
        if (!renderer.start(state.value.model.profile, state.value.displayArea)) {
            stopNavigation("导航帧启动失败")
            return false
        }
        mutableState.update { it.copy(navigationRunning = true, source = "导航帧准备中") }
        startOutput(false)
        if (output == null) {
            stopNavigation("导航帧投放启动失败")
            return false
        }
        record("启动独立导航帧投放")
        return true
    }

    internal fun transformNavigation(size: IntSize, focus: Offset, pan: Offset, factor: Float, rotation: Float) {
        navigationRenderer?.transform(size, focus, pan, factor, rotation)
    }

    internal fun updateNavigationHud(view: ProjectionHudState) {
        navigationRenderer?.updateHud(view)
    }

    internal fun stopNavigation(message: String = "导航帧投放已停止") {
        val renderer = navigationRenderer ?: return
        navigationRenderer = null
        navigationGps?.close()
        navigationGps = null
        renderer.stop()
        stopOutput(message)
        mutableState.update { it.copy(navigationRunning = false, navigationFix = null, source = message, output = message) }
        record(message)
        releaseForegroundIfIdle()
    }

    internal fun startOutput(testPattern: Boolean) {
        val target = route ?: return
        if (amap != null && (testPattern || !state.value.carLifeRunning)) return
        if ((!testPattern && amap == null && source == null && localScreenCapture == null && navigationRenderer == null) || (testPattern && (localScreenCapture != null || navigationRenderer != null)) || output != null) return
        keepRunning()
        lateinit var session: InstrumentOutput
        val settings = state.value
        var failed: String? = null
        val framePreview = if (testPattern) null else amap?.preview ?: navigationRenderer?.preview ?: preview
        session = InstrumentOutput(
            this, target, settings.model.profile.withBitrate(if (settings.highQuality) maxOf(settings.model.profile.bitrate(), 6_291_456) else settings.model.profile.bitrate()), settings.displayArea, framePreview,
            requestedFps = minOf(settings.fps, source?.fallback?.fps() ?: if (amap != null || localScreenCapture != null || navigationRenderer != null) 30 else settings.fps),
            preserveSourceAspect = localScreenCapture != null || amap != null,
            displayMode = settings.displayMode,
            onKey = { code, type ->
                val now = SystemClock.uptimeMillis()
                main.post { if (output === session) keys.handle(code, type, now) }
            },
            onHighRate = { supported ->
                main.post {
                    if (output === session) {
                        mutableState.update {
                            it.copy(highRateSupported = supported)
                        }
                    }
                }
            },
            onStatus = { status ->
                main.post {
                    if (output === session) mutableState.update { it.copy(output = status) }
                }
            },
            onLog = { message ->
                main.post {
                    if (output === session) {
                        record(message)
                    }
                }
            },
            onFailure = { message ->
                main.post {
                    if (output === session) {
                        failed = message
                        record(message)
                    }
                }
            },
            onFinished = {
                main.post {
                    if (output === session) {
                        if (navigationRenderer != null) stopNavigation(failed ?: "导航帧投放会话已结束")
                        else stopOutput(failed ?: "仪表投屏会话已结束", failed.orEmpty())
                    }
                }
            },
            onFirstFrame = {
                main.post {
                    if (output === session) {
                        mutableState.update { it.copy(firstFrameSent = true, output = "已向仪表发送首帧") }
                        record("已向仪表发送首帧")
                    }
                }
            },
        )
        // Only instrument transmission needs power; preview, pairing and MediaProjection do not.
        if (localScreenCapture == null) {
            cpuLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CarWithin:Output").apply { acquire() }
            @Suppress("DEPRECATION")
            wifiLock = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "CarWithin:Output").apply { acquire() }
        }
        output = session
        if (!testPattern) source?.enableInstrument(true)
        mutableState.update { it.copy(
            outputRunning = true, outputError = "",
            testPattern = testPattern,
            output = when {
                testPattern -> "正在发送动态测试图"
                it.amapTarget != null -> it.amapTarget.message(this, R.string.cl_amap_output)
                else -> "等待 CarLife 画面"
            },
        ) }
        sender.execute { session.run() }
    }

    internal fun pauseOutput() {
        autoOutput = false
        if (navigationRenderer != null) {
            stopNavigation()
            return
        }
        if (localScreenCapture != null) {
            stopLocalScreenCapture()
            return
        }
        stopOutput()
    }

    private fun stopOutput(message: String = "投屏已停止", error: String = "") {
        val session = output ?: return
        output = null
        wifiLock?.release()
        wifiLock = null
        cpuLock?.release()
        cpuLock = null
        keys.reset()
        session.stop()
        source?.enableInstrument(false)
        mutableState.update { it.copy(outputRunning = false, firstFrameSent = false, testPattern = false, output = message, outputError = error) }
        releaseForegroundIfIdle()
    }

    internal fun attachPreview(surface: Surface) {
        previewSurface = surface
        amap?.attach(surface)
        source?.let { session ->
            session.attach(surface)
            receiver.execute { session.requestFrame() }
        }
    }

    internal fun detachPreview(surface: Surface) {
        if (previewSurface !== surface) return
        previewSurface = null
        amap?.attach(null)
        source?.attach(null)
    }

    internal fun touch(action: Int, x: Float, y: Float): Boolean {
        amap?.let { return state.value.carLifeRunning && it.touch(action, x, y) }
        val session = source ?: return false
        val width = session.link.canvasWidth
        val height = session.link.canvasHeight
        if (!session.hasPicture || width <= 0 || height <= 0) return false
        return session.link.touch(action, (x * width).toInt(), (y * height).toInt())
    }

    internal fun record(message: String) {
        if (message.isBlank()) return
        android.util.Log.i("CarWithin", message)
        mutableState.update { it.copy(logs = (listOf(message) + it.logs).take(30)) }
    }

    private fun keepRunning(mediaProjection: Boolean = false, navigation: Boolean = false) {
        if (foreground && !navigation && (!mediaProjection || mediaProjectionForeground)) return
        if (!foreground) startService(Intent(this, ProjectionService::class.java))
        val open = PendingIntent.getActivity(this, 0, Intent(this, CouiMainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, ProjectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle(amap?.let { getString(it.target.titleRes) } ?: "CarLife")
            .setContentText(if (navigation) getString(R.string.cl_navigation_active) else "车联会话运行中")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val base = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
                val type = when {
                    navigation -> ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                    mediaProjection -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    else -> 0
                }
                startForeground(1, notification, base or type)
            } else {
                startForeground(1, notification)
            }
        } catch (failure: RuntimeException) {
            io.github.lswlc33.zeehowebnext.AppNotificationHistory.record(this, null, "carlife", null, 1, notification, false, failure.javaClass.simpleName)
            throw failure
        }
        foreground = true
        mediaProjectionForeground = mediaProjectionForeground || mediaProjection
        io.github.lswlc33.zeehowebnext.AppNotificationHistory.record(this, null, "carlife", null, 1, notification, true, "")
    }

    private fun releaseForegroundIfIdle() {
        if (amap == null && source == null && localScreenCapture == null && navigationRenderer == null && output == null && foreground) {
            foreground = false
            mediaProjectionForeground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        stopNavigation()
        stopOutput()
        amap?.close()
        amap = null
        localScreenCapture?.let { capture ->
            localScreenCapture = null
            releaseLocalScreenCapture(capture)
        }
        val session = source
        source = null
        session?.close()
        p2p.close()
        receiver.shutdownNow()
        sender.shutdown()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private inner class CarLifeSession(fps: Int) : CarLifeLink.Callback, H264Decoder.Listener {
        private val started = SystemClock.elapsedRealtime()
        private val journal = AppLog.application(this@ProjectionService, "carlife-projection").withRun("carlife-" + java.util.UUID.randomUUID())
        fun trace(stage: String, detail: String, level: String = "info") {
            AppLog.event(journal, "network", "CarLife 投屏", stage, level, "elapsedMs=${SystemClock.elapsedRealtime() - started} $detail")
        }
        val fallback = ProjectionRateFallback(fps)
        val link = CarLifeLink(this, state.value.model.profile.width(), state.value.model.profile.height(), fps)
        private val surfaceDecoder = SurfaceAvcDecoder(main)
        private var instrumentDecoder: H264Decoder? = null
        private var instrumentWaitingForKey = false
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null
        private var received = 0L
        private var lastReceived = 0L
        private var lastRendered = 0L
        private var lastRequested = 0L
        private var width = InstrumentOutput.WIDTH
        private var height = InstrumentOutput.HEIGHT
        private var lastPts = 0L
        private var lastReport = 0L
        private var closed = false
        @Volatile var hasPicture = false
            private set

        override fun onState(message: String) = dispatch {
            mutableState.update { it.copy(source = message) }
            record(message)
        }

        @Synchronized
        override fun onVideoInit(width: Int, height: Int, fps: Int) {
            if (width !in 16..3840 || height !in 16..2160) {
                dispatch { failSource(this, "收到不支持的 CarLife 画布 " + width + "×" + height) }
                return
            }
            this.width = width
            this.height = height
            dispatch { mutableState.update { it.copy(width = width, height = height) } }
            trace("video_init", "width=$width height=$height fps=$fps")
            onState("CarLife 已协商 " + width + "×" + height + " · " + fps + " FPS，等待画面")
            main.postDelayed({
                if (source === this && !hasPicture) {
                    trace("frame_timeout", "timeoutMs=15000", "warn")
                    failSource(this, "CarLife 首帧超时")
                }
            }, 15_000)
        }

        @Synchronized
        override fun onVideoFrame(data: ByteArray, timestampSec: Long) {
            if (closed) return
            try {
                val bytes = Avc.annexB(data)
                lastPts = maxOf(lastPts + 1, SystemClock.elapsedRealtimeNanos() / 1000)
                received++
                val key = Avc.hasNal(bytes, 5)
                sps = Avc.parameterSet(bytes, 7) ?: sps
                pps = Avc.parameterSet(bytes, 8) ?: pps
                if (received == 1L) trace("first_packet", "bytes=${data.size} key=$key sps=${sps != null} pps=${pps != null}")
                if (key && sps != null && pps != null && !hasPicture) {
                    trace("first_keyframe", "frames=$received")
                    hasPicture = true
                    dispatch { record("CarLife 已接收首个完整关键帧") }
                }
                surfaceDecoder.feed(bytes, key, sps, pps, lastPts, width, height)
                feedInstrument(bytes, key)
                report()
            } catch (error: Exception) {
                dispatch { failSource(this, "CarLife 视频格式异常 · " + error.message) }
            }
        }

        override fun onClosed(reason: String) = dispatch { failSource(this, reason) }
        override fun onDecoderReady(width: Int, height: Int) = dispatch { trace("decoder_ready", "width=$width height=$height") }
        override fun onDecoderError(message: String) = dispatch {
            trace("decoder_failed", "picture=$hasPicture", "warn")
            failSource(this, "仪表转码失败 · " + message)
        }

        override fun onBitmap(bitmap: Bitmap) = preview.update(bitmap)
        override fun onFrameRendered(totalFrames: Long, luminance: Int) = Unit

        @Synchronized
        fun attach(surface: Surface?) {
            if (!closed) surfaceDecoder.attach(surface)
        }

        fun requestFrame() {
            if (!link.isClosed) link.requestKeyframe()
        }

        @Synchronized
        fun enableInstrument(enabled: Boolean) {
            instrumentDecoder?.release()
            instrumentDecoder = if (enabled) H264Decoder(this) else null
            instrumentWaitingForKey = enabled
            preview.clear()
            if (enabled) receiver.execute { requestFrame() }
        }

        private fun feedInstrument(bytes: ByteArray, key: Boolean) {
            val decoder = instrumentDecoder ?: return
            var frame = bytes
            if (instrumentWaitingForKey) {
                if (!key) return
                val serial = sps ?: return
                val picture = pps ?: return
                frame = Avc.join(Avc.join(serial, picture), bytes)
                instrumentWaitingForKey = false
            }
            decoder.feed(frame, 0, frame.size, lastPts, width, height)
        }

        private fun report() {
            val now = SystemClock.elapsedRealtime()
            if (lastReport == 0L) {
                lastReport = now
                return
            }
            val duration = now - lastReport
            if (duration < 1000) return
            val rendered = surfaceDecoder.framesRendered
            val actualWidth = surfaceDecoder.width.takeIf { it > 0 } ?: width
            val actualHeight = surfaceDecoder.height.takeIf { it > 0 } ?: height
            val description = String.format(
                java.util.Locale.ROOT,
                "CarLife %d×%d · 接收 %.1f / 预览 %.1f FPS",
                actualWidth, actualHeight,
                (received - lastReceived) * 1000.0 / duration,
                (rendered - lastRendered) * 1000.0 / duration,
            )
            lastReport = now
            lastReceived = received
            lastRendered = rendered
            android.util.Log.i("CarWithinPreview", description + " · 解码输入丢帧 " + surfaceDecoder.dropped)
            dispatch { mutableState.update { it.copy(source = description, width = actualWidth, height = actualHeight) } }
            if (surfaceDecoder.needsKeyFrame && now - lastRequested >= 3000) {
                lastRequested = now
                receiver.execute { requestFrame() }
            }
        }

        private fun dispatch(block: () -> Unit) {
            main.post { if (source === this) block() }
        }

        @Synchronized
        fun close() {
            trace("close", "frames=$received picture=$hasPicture")
            closed = true
            link.stop()
            surfaceDecoder.closeCodec()
            instrumentDecoder?.release()
            instrumentDecoder = null
            preview.clear()
        }
    }

    companion object {
        private const val CHANNEL = "projection"
        private const val STOP = "com.example.carwithin.STOP_PROJECTION"
    }
}
