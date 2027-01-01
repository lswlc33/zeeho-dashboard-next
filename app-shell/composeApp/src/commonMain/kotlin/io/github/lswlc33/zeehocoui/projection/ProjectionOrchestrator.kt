package io.github.lswlc33.zeehocoui.projection

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.time.Clock

/** Serializes one projection session and rejects results from an obsolete identity/session. */
public class ProjectionOrchestrator(
    private val driver: ProjectionDriver = NoProjectionDriver,
    private val identityCurrent: (AppFeatureIdentity) -> Boolean = { true },
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutableSnapshot = MutableStateFlow(ProjectionSnapshot())
    public val snapshot: StateFlow<ProjectionSnapshot> = mutableSnapshot.asStateFlow()

    private var operationSerial: Long = 0L
    private var activeSerial: Long = 0L
    private var activeRequest: ProjectionRequest? = null
    private var busy: Boolean = false

    /** ReplayKit and CarPlay start asynchronously. Only native observations can complete a step. */
    internal suspend fun startExternal(request: ProjectionRequest, command: suspend () -> String?): Boolean {
        if (busy) return false
        busy = true
        val serial = ++operationSerial
        activeSerial = serial
        activeRequest = request
        publish(request, ProjectionPhase.Preparing, stepFor(request.mode), event = "output · preparing")
        return try {
            val error = command()
            if (!isCurrent(request, serial)) return false
            if (error != null) {
                fail(request, serial, error)
                return false
            }
            mutableSnapshot.value = mutableSnapshot.value.copy(
                phase = if (request.mode == ProjectionMode.Mirror) ProjectionPhase.AwaitingPermission else ProjectionPhase.SourceStarting,
            )
            true
        } finally {
            busy = false
        }
    }

    /** Replace, rather than latch, all facts from the current transport. A pull and a media
     * start can arrive in either order. Sending a frame does not confirm display on the dash. */
    internal fun observeExternal(
        request: ProjectionRequest,
        sourcePhase: ProjectionPhase,
        previewReady: Boolean,
        listening: Boolean,
        pulled: Boolean,
        started: Boolean,
        sent: Boolean,
        outputFailed: Boolean,
        wifi: ProjectionWifiState,
    ) {
        mutableSnapshot.update { current ->
            if (activeRequest !== request || current.request != request || !current.active || current.phase == ProjectionPhase.Preparing ||
                current.phase == ProjectionPhase.Stopping) return@update current
            val ready = sourcePhase == ProjectionPhase.SourceReady
            val connected = ready && !outputFailed && pulled
            val firstFrame = connected && started && sent
            val (phase, event) = when {
                sourcePhase == ProjectionPhase.Idle -> ProjectionPhase.Idle to "output · stopped"
                sourcePhase == ProjectionPhase.Failed -> ProjectionPhase.Failed to "output · failed"
                sourcePhase == ProjectionPhase.AwaitingPermission -> sourcePhase to "output · picker"
                !ready -> sourcePhase to "output · source-starting"
                outputFailed -> ProjectionPhase.SourceReady to "output · failed"
                firstFrame -> ProjectionPhase.Streaming to "output · sent"
                connected && started -> ProjectionPhase.WaitingFirstFrame to "output · sending"
                connected -> ProjectionPhase.Handshaking to "output · pulled"
                started || listening -> ProjectionPhase.Connecting to "output · listening"
                else -> ProjectionPhase.SourceReady to "output · source-ready"
            }
            val log = if (current.message == event) current.logs
                else (current.logs + ProjectionLogEntry(nowMillis(), event)).takeLast(100)
            current.copy(
                phase = phase,
                step = if (ready) ProjectionStep.VehicleOutput else stepFor(request.mode),
                completedSteps = buildSet {
                    if (ready) add(stepFor(request.mode))
                    if (firstFrame) add(ProjectionStep.VehicleOutput)
                },
                sourceReady = ready,
                previewAvailable = previewReady && (ready || sourcePhase == ProjectionPhase.SourceStarting),
                connected = connected,
                firstFrame = firstFrame,
                message = event,
                wifi = wifi,
                logs = log,
            )
        }
    }

    public suspend fun start(request: ProjectionRequest): Boolean {
        if (busy) return false
        busy = true
        val serial = ++operationSerial
        activeSerial = serial
        activeRequest = request
        publish(request, ProjectionPhase.Preparing, stepFor(request.mode), event = "开始${request.mode.displayName}")
        return try {
            val prepared = driver.prepare(request)
            if (!isCurrent(request, serial)) return false
            if (!prepared.accepted) {
                fail(request, serial, prepared.message.ifBlank { "准备失败" })
                return false
            }
            // Step two must never launch or re-authorize a missing virtual display.
            val amapOutput = request.amapProtocol != null
            if (amapOutput && !prepared.sourceReady) {
                fail(request, serial, prepared.message.ifBlank { "amap · disconnected" })
                return false
            }
            val preparedSnapshot = mutableSnapshot.value.copy(
                step = if (amapOutput) ProjectionStep.VehicleOutput else stepFor(request.mode),
                completedSteps = if (amapOutput) setOf(ProjectionStep.LocalSource) else mutableSnapshot.value.completedSteps,
                sourceReady = amapOutput || mutableSnapshot.value.sourceReady,
                previewAvailable = amapOutput || prepared.previewAvailable,
                message = prepared.message,
                wifi = prepared.wifi,
            )
            mutableSnapshot.value = preparedSnapshot
            // Every mode first needs the phone on the vehicle network. A failure here
            // is reported as its own step so the log shows whether capture or the
            // connection was the cause.
            if (!prepared.connected) {
                mutableSnapshot.value = mutableSnapshot.value.copy(phase = ProjectionPhase.Connecting, message = "正在连接车机网络")
                appendLog("连接车机网络")
                val link = driver.connectVehicle(request)
                if (!isCurrent(request, serial)) return false
                mutableSnapshot.value = mutableSnapshot.value.copy(wifi = link.wifi)
                if (!link.accepted) {
                    fail(request, serial, link.message.ifBlank { "车机网络连接失败" })
                    return false
                }
                if (!link.connected) {
                    mutableSnapshot.value = mutableSnapshot.value.copy(
                        phase = ProjectionPhase.Connecting,
                        step = ProjectionStep.VehicleOutput,
                        message = link.message.ifBlank { "等待车机网络" },
                    )
                    appendLog("等待车机网络")
                    return false
                }
                appendLog("车机网络已连接")
            }
            when (request.mode) {
                ProjectionMode.Mirror -> startMirror(request, serial, prepared)
                ProjectionMode.CarLink -> startCarLink(request, serial, prepared)
                ProjectionMode.Navigation -> startNavigation(request, serial, prepared)
            }
        } finally {
            busy = false
        }
    }

    /** Requests system screen capture without starting the vehicle output. */
    public suspend fun requestScreenCapturePermission(request: ProjectionRequest): Boolean {
        if (request.mode != ProjectionMode.Mirror || busy) return false
        val serial = ++operationSerial
        activeSerial = serial
        activeRequest = request
        publish(request, ProjectionPhase.AwaitingPermission, ProjectionStep.Permission, event = "请求录屏权限")
        busy = true
        return try {
            val result = driver.requestScreenCapturePermission(request)
            if (!isCurrent(request, serial)) return false
            when {
                !result.accepted -> {
                    fail(request, serial, result.message.ifBlank { "录屏权限请求失败" })
                    false
                }
                !result.permissionGranted -> {
                    mutableSnapshot.value = mutableSnapshot.value.copy(
                        phase = ProjectionPhase.AwaitingPermission,
                        step = ProjectionStep.Permission,
                        message = result.message,
                    )
                    appendLog("等待录屏权限")
                    false
                }
                else -> {
                    val preview = result.sourceReady || result.previewAvailable
                    mutableSnapshot.value = mutableSnapshot.value.copy(
                        phase = if (preview) ProjectionPhase.SourceReady else ProjectionPhase.Idle,
                        step = if (preview) ProjectionStep.VehicleOutput else ProjectionStep.LocalSource,
                        completedSteps = mutableSnapshot.value.completedSteps + ProjectionStep.Permission,
                        sourceReady = mutableSnapshot.value.sourceReady || result.sourceReady,
                        previewAvailable = mutableSnapshot.value.previewAvailable || result.previewAvailable,
                        message = result.message,
                    )
                    appendLog("录屏权限已获得")
                    true
                }
            }
        } finally {
            busy = false
        }
    }

    public suspend fun runDynamicTest(request: ProjectionRequest): Boolean {
        if (busy) return false
        busy = true
        val serial = ++operationSerial
        activeSerial = serial
        activeRequest = request
        publish(request, ProjectionPhase.Connecting, ProjectionStep.VehicleOutput, event = "开始动态图投送测试", dynamicTest = true)
        return try {
            val link = driver.connectVehicle(request)
            if (!isCurrent(request, serial)) return false
            mutableSnapshot.value = mutableSnapshot.value.copy(wifi = link.wifi)
            if (!link.accepted || !link.connected) {
                fail(request, serial, link.message.ifBlank { "车机网络未连接，无法投送测试图" })
                return false
            }
            appendLog("车机网络已连接")
            val result = driver.runDynamicTest(request)
            if (!isCurrent(request, serial)) return false
            observeDynamicTest(request, result)
            mutableSnapshot.value.firstFrame
        } finally {
            busy = false
        }
    }

    /** A test has no local preview. Only its own live output can confirm a sent frame. */
    internal fun observeDynamicTest(request: ProjectionRequest, result: ProjectionDriverResult) {
        mutableSnapshot.update { current ->
            if (!current.dynamicTest || current.request !== request || !current.active ||
                current.phase == ProjectionPhase.Stopping || !isCurrent(request, activeSerial)) return@update current
            val (phase, event) = when {
                !result.accepted || !result.connected -> ProjectionPhase.Failed to result.message.ifBlank { "动态图测试失败" }
                result.firstFrame -> ProjectionPhase.Streaming to "动态图首帧已发送"
                current.firstFrame -> ProjectionPhase.Failed to "动态图投送已中断"
                else -> ProjectionPhase.WaitingFirstFrame to "等待动态图首帧"
            }
            if (current.phase == phase) return@update current
            val sent = phase == ProjectionPhase.Streaming
            current.copy(
                phase = phase,
                connected = phase != ProjectionPhase.Failed,
                firstFrame = sent,
                completedSteps = if (sent) setOf(ProjectionStep.VehicleOutput) else emptySet(),
                message = event,
                logs = (current.logs + ProjectionLogEntry(nowMillis(), event)).takeLast(100),
            )
        }
    }

    /**
     * Only an AMap virtual display can start offline. A pending launch stays in
     * [ProjectionPhase.SourceStarting] until the host reports a real preview frame.
     */
    public suspend fun startLocalSource(request: ProjectionRequest): Boolean {
        if (request.mode != ProjectionMode.CarLink || busy) return false
        busy = true
        val serial = ++operationSerial
        activeSerial = serial
        activeRequest = request
        publish(request, ProjectionPhase.Preparing, ProjectionStep.LocalSource, event = "开始本机车联")
        return try {
            val prepared = driver.prepare(request)
            if (!isCurrent(request, serial)) return false
            if (!prepared.accepted) {
                fail(request, serial, prepared.message.ifBlank { "准备失败" })
                return false
            }
            mutableSnapshot.value = mutableSnapshot.value.copy(wifi = prepared.wifi)
            if (!prepared.connected && request.amapProtocol == null) {
                mutableSnapshot.value = mutableSnapshot.value.copy(phase = ProjectionPhase.Connecting, message = "正在连接车机网络")
                appendLog("连接车机网络")
                val link = driver.connectVehicle(request)
                if (!isCurrent(request, serial)) return false
                mutableSnapshot.value = mutableSnapshot.value.copy(wifi = link.wifi)
                if (!link.accepted || !link.connected) {
                    fail(request, serial, link.message.ifBlank { "车机网络未连接" })
                    return false
                }
                appendLog("车机网络已连接")
            }
            if (prepared.sourceReady || ProjectionStep.LocalSource in mutableSnapshot.value.completedSteps) {
                mutableSnapshot.value = mutableSnapshot.value.copy(
                    phase = ProjectionPhase.SourceReady,
                    step = ProjectionStep.VehicleOutput,
                    sourceReady = true,
                    previewAvailable = request.amapProtocol != null || mutableSnapshot.value.previewAvailable,
                    completedSteps = mutableSnapshot.value.completedSteps + ProjectionStep.LocalSource,
                    message = prepared.message.ifBlank { "本机车联画面已就绪" },
                )
                return true
            }
            mutableSnapshot.value = mutableSnapshot.value.copy(
                phase = ProjectionPhase.SourceStarting,
                step = ProjectionStep.LocalSource,
                message = "正在启动本机车联",
            )
            appendLog("启动本机车联")
            val source = driver.startLocalSource(request)
            if (!isCurrent(request, serial)) return false
            if (!source.accepted) {
                fail(request, serial, source.message.ifBlank { "本机车联启动失败" })
                return false
            }
            if (!source.sourceReady) {
                mutableSnapshot.value = mutableSnapshot.value.copy(
                    phase = ProjectionPhase.SourceStarting,
                    step = ProjectionStep.LocalSource,
                    message = source.message.ifBlank { "等待本机车联画面" },
                )
                appendLog("等待本机车联画面")
                return false
            }
            mutableSnapshot.value = mutableSnapshot.value.copy(
                phase = ProjectionPhase.SourceReady,
                step = ProjectionStep.VehicleOutput,
                sourceReady = true,
                previewAvailable = request.amapProtocol != null || mutableSnapshot.value.previewAvailable,
                completedSteps = mutableSnapshot.value.completedSteps + ProjectionStep.LocalSource,
                message = source.message.ifBlank { "本机车联画面已就绪" },
            )
            appendLog("本机车联画面已就绪")
            true
        } finally {
            busy = false
        }
    }

    /** Match the live source and the instrument independently; a preview is not a sent frame. */
    internal fun observeAmap(request: ProjectionRequest, native: ProjectionDriverResult, outputRunning: Boolean) {
        mutableSnapshot.update { current ->
            if (busy || current.request !== request || current.phase == ProjectionPhase.Stopping) return@update current
            val output = current.phase == ProjectionPhase.WaitingFirstFrame || current.phase == ProjectionPhase.Streaming
            val ready = native.sourceReady
            val (phase, event) = when {
                !native.accepted || current.sourceReady && !ready ->
                    ProjectionPhase.Failed to native.message.ifBlank { "amap · disconnected" }
                output && !native.connected -> ProjectionPhase.Failed to "amap · link-lost"
                output && !outputRunning -> ProjectionPhase.Failed to native.message.ifBlank { "amap · output-failed" }
                output && native.firstFrame && !current.firstFrame -> ProjectionPhase.Streaming to "output · sent"
                ready && !current.sourceReady -> ProjectionPhase.SourceReady to "output · source-ready"
                else -> return@update current
            }
            val sent = phase == ProjectionPhase.Streaming
            current.copy(
                phase = phase,
                step = if (ready) ProjectionStep.VehicleOutput else ProjectionStep.LocalSource,
                completedSteps = buildSet {
                    if (ready) add(ProjectionStep.LocalSource)
                    if (sent) add(ProjectionStep.VehicleOutput)
                },
                sourceReady = ready,
                previewAvailable = ready,
                connected = sent || ready && native.connected,
                firstFrame = sent,
                message = event,
                logs = (current.logs + ProjectionLogEntry(nowMillis(), event)).takeLast(100),
            )
        }
    }

    /** Re-reads the environment without starting anything; used by the settings page. */
    public suspend fun connectVehicle(request: ProjectionRequest): Boolean {
        if (busy) return false
        busy = true
        val serial = ++operationSerial
        activeSerial = serial
        activeRequest = request
        publish(request, ProjectionPhase.Connecting, ProjectionStep.VehicleOutput, event = "检查车机网络")
        return try {
            val link = driver.connectVehicle(request)
            if (!isCurrent(request, serial)) return false
            mutableSnapshot.value = mutableSnapshot.value.copy(wifi = link.wifi)
            when {
                !link.accepted -> {
                    fail(request, serial, link.message.ifBlank { "车机网络连接失败" })
                    false
                }
                !link.connected -> {
                    mutableSnapshot.value = mutableSnapshot.value.copy(
                        message = link.message.ifBlank { "车机网络未连接" },
                    )
                    appendLog("车机网络未连接")
                    false
                }
                else -> {
                    mutableSnapshot.value = mutableSnapshot.value.copy(
                        phase = ProjectionPhase.SourceReady,
                        connected = true,
                        message = link.message.ifBlank { "车机网络已连接" },
                    )
                    appendLog("车机网络已连接")
                    true
                }
            }
        } finally {
            busy = false
        }
    }

    /** Idle environment probe that keeps the log and never changes the session phase. */
    public suspend fun probeEnvironment(): ProjectionWifiState {
        if (busy) return mutableSnapshot.value.wifi
        val state = driver.environment()
        mutableSnapshot.value = mutableSnapshot.value.copy(wifi = state)
        return state
    }

    public suspend fun stop(): Boolean = stopWith { driver.stop() }

    internal suspend fun stopWith(command: suspend () -> Boolean): Boolean {
        val previous = mutableSnapshot.value
        if (previous.phase == ProjectionPhase.Stopping) return false
        if (!busy && mutableSnapshot.value.phase == ProjectionPhase.Idle && activeRequest == null) return true
        busy = true
        val request = activeRequest
        val serial = ++operationSerial
        activeSerial = serial
        if (request != null) {
            mutableSnapshot.value = mutableSnapshot.value.copy(phase = ProjectionPhase.Stopping, message = "正在停止")
            appendLog("开始停止投送")
        }
        return try {
            if (!command()) return false
            mutableSnapshot.value = mutableSnapshot.value.copy(
                request = null,
                dynamicTest = false,
                phase = ProjectionPhase.Idle,
                step = null,
                completedSteps = emptySet(),
                sourceReady = false,
                connected = false,
                firstFrame = false,
                previewAvailable = false,
                message = "",
            )
            activeRequest = null
            true
        } finally {
            if (mutableSnapshot.value.phase == ProjectionPhase.Stopping) mutableSnapshot.value = previous
            busy = false
        }
    }

    /** Called by a host when a source becomes ready after the initial command returned. */
    public fun notifySourceReady(requestId: String, message: String = "本机源已就绪") {
        val current = mutableSnapshot.value
        if (!isActiveRequest(requestId)) return
        mutableSnapshot.value = current.copy(
            phase = ProjectionPhase.SourceReady,
            step = ProjectionStep.VehicleOutput,
            sourceReady = true,
            completedSteps = current.completedSteps + ProjectionStep.LocalSource,
            message = message,
            logs = current.logs + ProjectionLogEntry(nowMillis(), message),
        )
    }

    /** Called by a host after the vehicle control handshake succeeds. */
    public fun notifyConnected(requestId: String, message: String = "车机连接已建立") {
        val current = mutableSnapshot.value
        if (!isActiveRequest(requestId)) return
        mutableSnapshot.value = current.copy(
            phase = ProjectionPhase.Handshaking,
            step = ProjectionStep.VehicleOutput,
            connected = true,
            message = message,
            logs = current.logs + ProjectionLogEntry(nowMillis(), message),
        )
    }

    /** Called by a host after the first real video frame or map surface is available. */
    public fun notifyFirstFrame(requestId: String, message: String = "已收到首帧") {
        val current = mutableSnapshot.value
        if (!isActiveRequest(requestId)) return
        mutableSnapshot.value = current.copy(
            phase = ProjectionPhase.Streaming,
            step = ProjectionStep.VehicleOutput,
            connected = true,
            firstFrame = true,
            previewAvailable = true,
            completedSteps = current.completedSteps + ProjectionStep.VehicleOutput,
            message = message,
            logs = current.logs + ProjectionLogEntry(nowMillis(), message),
        )
    }

    public fun copyableLogs(): String = mutableSnapshot.value.logs.joinToString("\n") { it.format() }

    private suspend fun startMirror(
        request: ProjectionRequest,
        serial: Long,
        prepared: ProjectionDriverResult,
    ): Boolean {
        var permission = prepared
        if (!permission.permissionGranted) {
            mutableSnapshot.value = mutableSnapshot.value.copy(
                phase = ProjectionPhase.AwaitingPermission,
                step = ProjectionStep.Permission,
                message = "需要录屏权限",
            )
            appendLog("请求录屏权限")
            permission = driver.requestScreenCapturePermission(request)
            if (!isCurrent(request, serial)) return false
        }
        if (!permission.accepted) {
            fail(request, serial, permission.message.ifBlank { "录屏权限请求失败" })
            return false
        }
        if (!permission.permissionGranted) {
            mutableSnapshot.value = mutableSnapshot.value.copy(
                phase = ProjectionPhase.AwaitingPermission,
                step = ProjectionStep.Permission,
                message = permission.message.ifBlank { "等待系统授权" },
            )
            appendLog("等待录屏授权")
            return false
        }
        mutableSnapshot.value = mutableSnapshot.value.copy(
            phase = ProjectionPhase.Connecting,
            step = ProjectionStep.VehicleOutput,
            completedSteps = mutableSnapshot.value.completedSteps + ProjectionStep.Permission,
            message = "录屏权限已获得，开始连接车机",
        )
        appendLog("录屏权限已获得，开始连接车机")
        return startOutput(request, serial)
    }

    private suspend fun startCarLink(
        request: ProjectionRequest,
        serial: Long,
        prepared: ProjectionDriverResult,
    ): Boolean {
        if (!prepared.sourceReady) {
            mutableSnapshot.value = mutableSnapshot.value.copy(
                phase = ProjectionPhase.SourceStarting,
                step = ProjectionStep.LocalSource,
                message = prepared.message.ifBlank { "正在启动本机车联" },
            )
            appendLog("启动本机车联")
            val source = driver.startLocalSource(request)
            if (!isCurrent(request, serial)) return false
            if (!source.accepted) {
                fail(request, serial, source.message.ifBlank { "本机车联启动失败" })
                return false
            }
            if (!source.sourceReady) {
                mutableSnapshot.value = mutableSnapshot.value.copy(
                    phase = ProjectionPhase.SourceStarting,
                    step = ProjectionStep.LocalSource,
                    message = source.message.ifBlank { "等待本机车联画面" },
                )
                appendLog("等待本机车联画面")
                return false
            }
            mutableSnapshot.value = mutableSnapshot.value.copy(
                phase = ProjectionPhase.SourceReady,
                step = ProjectionStep.VehicleOutput,
                sourceReady = true,
                completedSteps = mutableSnapshot.value.completedSteps + ProjectionStep.LocalSource,
            )
            appendLog("本机车联画面已就绪")
        } else {
            mutableSnapshot.value = mutableSnapshot.value.copy(
                phase = ProjectionPhase.SourceReady,
                step = ProjectionStep.VehicleOutput,
                sourceReady = true,
                completedSteps = mutableSnapshot.value.completedSteps + ProjectionStep.LocalSource,
                message = prepared.message.ifBlank { "本机车联画面已就绪" },
            )
        }
        return startOutput(request, serial)
    }

    private suspend fun startNavigation(
        request: ProjectionRequest,
        serial: Long,
        prepared: ProjectionDriverResult,
    ): Boolean {
        if (!prepared.mapReady && !prepared.previewAvailable) {
            fail(request, serial, prepared.message.ifBlank { "导航地图尚未就绪" })
            return false
        }
        mutableSnapshot.value = mutableSnapshot.value.copy(
            phase = ProjectionPhase.Connecting,
            step = ProjectionStep.VehicleOutput,
            previewAvailable = true,
            message = prepared.message.ifBlank { "地图已就绪，开始连接车机" },
        )
        appendLog("导航地图已就绪，开始连接车机")
        return startOutput(request, serial)
    }

    private suspend fun startOutput(request: ProjectionRequest, serial: Long): Boolean {
        val output = driver.startVehicleOutput(request)
        if (!isCurrent(request, serial)) return false
        if (!output.accepted) {
            fail(request, serial, output.message.ifBlank { "车机输出启动失败" })
            return false
        }
        return when {
            !output.connected -> {
                mutableSnapshot.value = mutableSnapshot.value.copy(
                    phase = ProjectionPhase.Connecting,
                    step = ProjectionStep.VehicleOutput,
                    message = output.message.ifBlank { "正在连接车机" },
                )
                appendLog("等待车机连接")
                false
            }
            // Only a real delivered frame may enter Streaming: a ready map or a started
            // source is a preview surface, not a confirmed frame.
            !output.firstFrame -> {
                mutableSnapshot.value = mutableSnapshot.value.copy(
                    phase = ProjectionPhase.WaitingFirstFrame,
                    step = ProjectionStep.VehicleOutput,
                    connected = true,
                    previewAvailable = output.previewAvailable || mutableSnapshot.value.previewAvailable,
                    message = output.message.ifBlank { "等待车机首帧" },
                )
                appendLog("车机已连接，等待首帧")
                false
            }
            else -> {
                mutableSnapshot.value = mutableSnapshot.value.copy(
                    phase = ProjectionPhase.Streaming,
                    step = ProjectionStep.VehicleOutput,
                    connected = true,
                    firstFrame = output.firstFrame,
                    previewAvailable = output.previewAvailable || output.firstFrame,
                    completedSteps = mutableSnapshot.value.completedSteps + ProjectionStep.VehicleOutput,
                    message = output.message.ifBlank { "正在投送" },
                )
                appendLog("已收到首帧，开始投送")
                true
            }
        }
    }

    private fun publish(
        request: ProjectionRequest,
        phase: ProjectionPhase,
        step: ProjectionStep?,
        event: String,
        dynamicTest: Boolean = false,
    ) {
        mutableSnapshot.value = ProjectionSnapshot(
            dynamicTest = dynamicTest,
            request = request,
            phase = phase,
            step = step,
            logs = listOf(ProjectionLogEntry(nowMillis(), event)),
        )
    }

    private fun appendLog(event: String) {
        mutableSnapshot.value = mutableSnapshot.value.copy(
            logs = (mutableSnapshot.value.logs + ProjectionLogEntry(nowMillis(), event)).takeLast(100),
        )
    }

    private fun fail(request: ProjectionRequest, serial: Long, reason: String) {
        if (!isCurrent(request, serial)) return
        mutableSnapshot.value = mutableSnapshot.value.copy(
            phase = ProjectionPhase.Failed,
            step = mutableSnapshot.value.step,
            message = reason,
            logs = (mutableSnapshot.value.logs + ProjectionLogEntry(nowMillis(), reason)).takeLast(100),
        )
    }

    private fun isActiveRequest(requestId: String): Boolean =
        activeRequest?.requestId == requestId && mutableSnapshot.value.request?.requestId == requestId

    private fun isCurrent(request: ProjectionRequest, serial: Long): Boolean =
        operationSerial == serial && activeSerial == serial &&
            (request.identity == null || identityCurrent(request.identity))

    private fun stepFor(mode: ProjectionMode): ProjectionStep = when (mode) {
        ProjectionMode.Mirror -> ProjectionStep.Permission
        ProjectionMode.CarLink -> ProjectionStep.LocalSource
        ProjectionMode.Navigation -> ProjectionStep.VehicleOutput
    }

    private val ProjectionMode.displayName: String
        get() = when (this) {
            ProjectionMode.Mirror -> "手机镜像"
            ProjectionMode.CarLink -> "手机互联"
            ProjectionMode.Navigation -> "投屏导航"
        }
}
