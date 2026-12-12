package com.example.carwithin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import com.example.carwithin.vendor.carlife.CarLifeLink
import com.example.carwithin.vendor.media.H264Decoder
import io.github.lswlc33.zeehowebnext.CouiCarLifeActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

internal data class ProjectionState(
    val source: String = "车机互联未连接",
    val connection: String = "仪表未连接",
    val output: String = "投屏未开始",
    val peers: List<WifiP2pDevice> = emptyList(),
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val carLifeRunning: Boolean = false,
    val width: Int = InstrumentOutput.WIDTH,
    val height: Int = InstrumentOutput.HEIGHT,
    val outputRunning: Boolean = false,
    val testPattern: Boolean = false,
    val fps: Int = 20,
    val highRateSupported: Boolean = false,
    val keyActions: Map<CarLifeKeyBinding, CarLifeKeyAction> = emptyMap(),
    val model: InstrumentModel = InstrumentModel.ZEEHO,
    val hostMode: String = LocalCarLifeHost.MODE_AUTO,
    val displayArea: DisplayArea = DisplayArea.FULL,
    val logs: List<String> = emptyList(),
)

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
    private var output: InstrumentOutput? = null
    private var foreground = false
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
            it.copy(fps = settings.getInt("fps", 20).takeIf { fps -> fps in listOf(20, 25, 30) } ?: 20,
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
                if (next != route) {
                    stopOutput()
                    mutableState.update { it.copy(highRateSupported = false, fps = if (it.fps == 60) 30 else it.fps) }
                }
                route = next
                mutableState.update { it.copy(
                    connected = next != null,
                    connecting = false,
                    connection = next?.let { "已连接 " + it.target().name() } ?: it.connection,
                    output = if (next == null && autoOutput) "等待连接仪表" else it.output,
                ) }
                if (next != null) {
                    val key = state.value.model.name
                    settings.edit().putString("target_name_" + key, next.target().name())
                        .putString("target_mac_" + key, next.target().mac()).apply()
                    if (autoOutput) startOutput(false)
                }
            }
            override fun connectionStatus(message: String, connecting: Boolean) {
                mutableState.update { it.copy(connection = message, connecting = connecting) }
            }
        })
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "投屏会话", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopOutput()
            stopCarLife()
        }
        return START_NOT_STICKY
    }

    internal fun scan() = p2p.scan()

    internal fun setDisplayArea(area: DisplayArea) {
        val profile = state.value.model.profile
        if (output != null || !area.validFor(profile.width(), profile.height())) return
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

    internal fun disconnect() = p2p.disconnect()

    internal fun selectModel(modelName: String) {
        val next = InstrumentModel.entries.firstOrNull { it.name == modelName } ?: return
        if (output != null) return
        settings.edit().putString("instrument_model", next.name).apply()
        val profile = next.profile
        val nextArea = state.value.displayArea.takeIf { it.validFor(profile.width(), profile.height()) } ?: DisplayArea.FULL
        mutableState.update { it.copy(model = next, displayArea = nextArea) }
        record("切换投屏对象：" + next.title)
    }

    internal fun selectHostMode(mode: String) {
        if (source != null) return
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
        if (fps == 60 && !state.value.highRateSupported) return
        mutableState.update { it.copy(fps = fps) }
        settings.edit().putInt("fps", fps).apply()
    }

    internal fun startCarLife(withInstrument: Boolean = false, canReconnect: Boolean = false) {
        if (source != null) return
        if (state.value.testPattern) stopOutput()
        keepRunning()
        val host = resolvedHost()
        val session = CarLifeSession(state.value.fps)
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
        receiver.execute { session.link.connect(45_000) }
        if (autoOutput) prepareInstrument(canReconnect)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                receiver.execute { session.link.requestKeyframe() }
            }
        }, 50_000)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                finishSource(session, "等待 " + hostLabel + " 首帧超时，请检查车联版本与无线连接界面")
            }
        }, 75_000)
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
        source?.let { finishSource(it, "CarLife 已停止") }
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

    internal fun startOutput(testPattern: Boolean) {
        val target = route ?: return
        if ((!testPattern && source == null) || output != null) return
        keepRunning()
        lateinit var session: InstrumentOutput
        val settings = state.value
        var failed: String? = null
        session = InstrumentOutput(
            this, target, settings.model.profile, settings.displayArea, if (testPattern) null else preview,
            requestedFps = settings.fps,
            onKey = { code, type ->
                val now = SystemClock.uptimeMillis()
                main.post { if (output === session) keys.handle(code, type, now) }
            },
            onHighRate = { supported ->
                main.post {
                    if (output === session && route == target) {
                        mutableState.update {
                            it.copy(highRateSupported = supported, fps = if (!supported && it.fps == 60) 30 else it.fps)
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
                        if (message.contains("失败")) failed = message
                        record(message)
                    }
                }
            },
            onFinished = {
                main.post {
                    if (output === session) stopOutput(failed ?: "仪表投屏会话已结束")
                }
            },
        )
        output = session
        if (!testPattern) source?.enableInstrument(true)
        mutableState.update { it.copy(
            outputRunning = true,
            testPattern = testPattern,
            output = if (testPattern) "正在发送动态测试图" else "等待 CarLife 画面",
        ) }
        sender.execute { session.run() }
    }

    internal fun pauseOutput() {
        autoOutput = false
        stopOutput()
    }

    private fun stopOutput(message: String = "投屏已停止") {
        val session = output ?: return
        output = null
        keys.reset()
        session.stop()
        source?.enableInstrument(false)
        mutableState.update { it.copy(outputRunning = false, testPattern = false, output = message) }
        releaseForegroundIfIdle()
    }

    internal fun attachPreview(surface: Surface) {
        previewSurface = surface
        source?.let { session ->
            session.attach(surface)
            receiver.execute { session.requestFrame() }
        }
    }

    internal fun detachPreview(surface: Surface) {
        if (previewSurface !== surface) return
        previewSurface = null
        source?.attach(null)
    }

    internal fun touch(action: Int, x: Float, y: Float): Boolean {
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

    private fun keepRunning() {
        if (foreground) return
        startService(Intent(this, ProjectionService::class.java))
        val open = PendingIntent.getActivity(this, 0, Intent(this, CouiCarLifeActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, ProjectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("CarLife")
            .setContentText("车联会话运行中")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
        try {
            startForeground(1, notification)
        } catch (failure: RuntimeException) {
            io.github.lswlc33.zeehowebnext.AppNotificationHistory.record(this, null, "carlife", null, 1, notification, false, failure.javaClass.simpleName)
            throw failure
        }
        foreground = true
        io.github.lswlc33.zeehowebnext.AppNotificationHistory.record(this, null, "carlife", null, 1, notification, true, "")
    }

    private fun releaseForegroundIfIdle() {
        if (source == null && output == null && foreground) {
            foreground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        output?.stop()
        output = null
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
        val link = CarLifeLink(this, InstrumentOutput.WIDTH, InstrumentOutput.HEIGHT, fps)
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
                dispatch { finishSource(this, "收到不支持的 CarLife 画布 " + width + "×" + height) }
                return
            }
            this.width = width
            this.height = height
            dispatch { mutableState.update { it.copy(width = width, height = height) } }
            onState("CarLife 已协商 " + width + "×" + height + " · " + fps + " FPS，等待画面")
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
                if (key && sps != null && pps != null && !hasPicture) {
                    hasPicture = true
                    dispatch { record("CarLife 已接收首个完整关键帧") }
                }
                surfaceDecoder.feed(bytes, key, sps, pps, lastPts, width, height)
                feedInstrument(bytes, key)
                report()
            } catch (error: Exception) {
                dispatch { finishSource(this, "CarLife 视频格式异常 · " + error.message) }
            }
        }

        override fun onClosed(reason: String) = dispatch { finishSource(this, reason) }
        override fun onDecoderReady(width: Int, height: Int) = Unit
        override fun onDecoderError(message: String) = dispatch {
            stopOutput("仪表转码失败 · " + message)
            record(message)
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
