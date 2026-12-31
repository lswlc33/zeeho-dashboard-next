package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only Home receives the dashboard-owned slot; settings previews keep their own lifetime. */
internal val LocalHomeVehicleViewerSession = staticCompositionLocalOf<CouiVehicleViewerSession?> { null }

/** Remember above Pager/lazy content. Identity changes retire the old owner, including pending IO. */
@Composable
internal fun rememberCouiVehicleViewerSession(identity: Any?): CouiVehicleViewerSession {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val session = remember(context, lifecycle, identity) { CouiVehicleViewerSession(context.applicationContext) }
    DisposableEffect(session, lifecycle) {
        session.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, _ ->
            if (lifecycle.currentState == Lifecycle.State.DESTROYED) session.close()
            else session.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); session.close() }
    }
    return session
}

/**
 * One bounded slot, never a static Activity pool. All methods except the captured request guard
 * run on Main. Lazy/Pager detachment clears callbacks and pauses this same WebView; only a new
 * source, retry, account/vehicle owner or final owner disposal destroys it.
 */
internal class CouiVehicleViewerSession(
    private val context: Context,
    private val loadingTimeoutMillis: Long = 180_000L,
) {
    private data class Source(val url: String, val vin: String, val attempt: Int)
    private val closed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pending: Job? = null
    private var deadline: Job? = null
    private var events: Channel<ModelStatus>? = null
    private var eventConsumer: Job? = null
    private var source: Source? = null
    private var generation = 0L
    private var contentAlive = AtomicBoolean(false)
    private var currentOwner: (() -> Boolean)? = null
    private var requests: CouiVehicleViewerRequests? = null
    private var view: WebView? = null
    private var platformLog: CouiPlatformWebViewLog? = null
    private var attachment: Any? = null
    private var active = false
    private var foreground = false
    private var resumed: Boolean? = null

    var renderEpoch by mutableIntStateOf(0)
        private set
    private var authorized by mutableStateOf(false)
    private var status by mutableStateOf<ModelStatus>(ModelStatus.Loading)

    fun statusFor(url: String, vin: String): ModelStatus =
        if (matches(url, vin)) status else ModelStatus.Loading

    fun canShow(url: String, vin: String): Boolean = matches(url, vin) && authorized && !closed.get()

    fun select(url: String, vin: String, paintColor: String = "", paintFinish: String = "gloss") {
        if (closed.get() || matches(url, vin)) return
        val existingView = view
        val existingRequests = requests
        val guard = currentOwner
        // Hot-swap model inside the already-booted model-viewer WebView when VIN is unchanged:
        // avoids re-creating WebView, re-parsing 1.1 MB model-viewer JS, and recreating WebGL context.
        if (existingView != null && existingRequests != null && guard != null &&
            authorized && source?.vin == vin && status !is ModelStatus.Failed) {
            hotSwapModel(Source(url, vin, 0), existingView, existingRequests, guard, paintColor, paintFinish)
            return
        }
        select(Source(url, vin, 0))
    }

    private fun hotSwapModel(
        next: Source,
        targetView: WebView,
        targetRequests: CouiVehicleViewerRequests,
        guard: () -> Boolean,
        paintColor: String,
        paintFinish: String,
    ) {
        source = next
        status = ModelStatus.Loading
        deadline?.cancel()
        events?.close()
        eventConsumer?.cancel()
        generation += 1
        val expectedGeneration = generation
        targetRequests.updateUrl(next.url)
        val queue = Channel<ModelStatus>(Channel.UNLIMITED)
        events = queue
        eventConsumer = scope.launch {
            for (event in queue) {
                val ok = withContext(Dispatchers.IO) { guard() }
                if (!ok || closed.get() || generation != expectedGeneration || status !is ModelStatus.Loading) continue
                status = event
                when (event) {
                    ModelStatus.Ready -> platformLog?.ready()
                    is ModelStatus.Failed -> platformLog?.error()
                    else -> Unit
                }
                if (event !is ModelStatus.Loading) { deadline?.cancel(); queue.close() }
            }
        }
        deadline = scope.launch {
            delay(loadingTimeoutMillis)
            if (!closed.get() && generation == expectedGeneration && status is ModelStatus.Loading) {
                status = ModelStatus.Failed(ModelFailure.Timeout)
                queue.close()
                platformLog?.error()
            }
        }
        val jsUrl = jsEscapeForSession(next.url)
        val jsColor = jsEscapeForSession(paintColor)
        val jsFinish = jsEscapeForSession(paintFinish.ifBlank { "gloss" })
        targetView.evaluateJavascript(
            "window.__zeehoLoadModel ? window.__zeehoLoadModel('$jsUrl','$jsColor','$jsFinish') : false",
            null,
        )
    }

    internal fun dispatchBridgeEvent(event: ModelStatus) {
        events?.trySend(event)
    }

    fun retry() {
        val previous = source ?: return
        if (!closed.get()) select(previous.copy(attempt = previous.attempt + 1))
    }

    fun clearModel() {
        if (source == null) return
        releaseContent()
        source = null
        renderEpoch += 1
        status = ModelStatus.Loading
    }

    private fun select(next: Source) {
        releaseContent()
        source = next
        status = ModelStatus.Loading
        renderEpoch += 1
        val expectedGeneration = generation
        val alive = AtomicBoolean(true)
        contentAlive = alive
        // Native fallback also covers a silent bridge, a constructor failure and owner lookup stalls.
        deadline = scope.launch {
            delay(loadingTimeoutMillis)
            if (!closed.get() && generation == expectedGeneration && alive.get() && status is ModelStatus.Loading) {
                status = ModelStatus.Failed(ModelFailure.Timeout)
                requests?.close()
                events?.close()
                platformLog?.error()
            }
        }
        // Retention lookup can fall back to disk. Never read it from composition/Main or gestures.
        pending = scope.launch {
            val captured = withContext(Dispatchers.IO) {
                if (next.vin.isBlank()) null else runCatching {
                    CouiAccountRetention.vehicleKey(context, next.vin)
                }.getOrNull()
            }
            if (closed.get() || generation != expectedGeneration || !alive.get() || status !is ModelStatus.Loading) return@launch
            if (captured == null) {
                status = ModelStatus.Failed(ModelFailure.Model)
                return@launch
            }
            // Only immutable identity plus atomics are captured by WebView's background requests.
            currentOwner = {
                alive.get() && !closed.get() && runCatching {
                    CouiAccountRetention.vehicleKey(context, next.vin) == captured
                }.getOrDefault(false)
            }
            authorized = true
        }
    }

    /** Called by AndroidView.factory only after authorization; unchanged selection never reloads HTML. */
    fun obtainView(
        url: String,
        vin: String,
        factory: (CouiVehicleViewerRequests, (ModelStatus) -> Unit) -> WebView,
    ): WebView {
        check(canShow(url, vin))
        val existing = view
        if (existing != null) {
            // Revoke the old token before the replacement AndroidView can adopt this view.
            detachHost()
            return existing
        }
        val guard = checkNotNull(currentOwner)
        val expectedGeneration = generation
        val adapter = CouiVehicleViewerRequests(context, url, vin, guard)
        requests = adapter
        val log = CouiPlatformWebViewLog("model_webview")
        platformLog = log
        val queue = Channel<ModelStatus>(Channel.UNLIMITED)
        events = queue
        // A single consumer preserves bridge/error arrival order across suspended owner checks.
        eventConsumer = scope.launch {
            for (next in queue) {
                val current = withContext(Dispatchers.IO) { guard() }
                if (!current || closed.get() || generation != expectedGeneration || status !is ModelStatus.Loading) continue
                status = next
                when (next) {
                    ModelStatus.Ready -> log.ready()
                    is ModelStatus.Failed -> log.error()
                    else -> Unit
                }
                if (next !is ModelStatus.Loading) { deadline?.cancel(); queue.close() }
            }
        }
        return try {
            factory(adapter) { next ->
                dispatchBridgeEvent(next)
            }.also { view = it; log.start(); applyRuntime() }
        } catch (error: Throwable) {
            adapter.close()
            requests = null
            log.stop()
            platformLog = null
            deadline?.cancel()
            queue.close()
            if (status is ModelStatus.Loading) status = ModelStatus.Failed(ModelFailure.Page)
            throw error
        }
    }

    fun attach(token: Any, enabled: Boolean) {
        if (closed.get()) return
        if (attachment !== token) view?.setOnTouchListener(null)
        attachment = token
        active = enabled
        applyRuntime()
    }

    fun detach(token: Any) {
        if (attachment === token) detachHost()
    }

    private fun detachHost() {
        attachment = null
        active = false
        val target = view ?: return
        target.setOnTouchListener(null)
        applyRuntime()
        (target.parent as? ViewGroup)?.removeView(target)
    }

    fun canInteract(token: Any): Boolean = !closed.get() && attachment === token && active && foreground

    fun setForeground(value: Boolean) {
        foreground = value
        applyRuntime()
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        releaseContent()
        source = null
        scope.cancel()
    }

    private fun matches(url: String, vin: String): Boolean = source?.let { it.url == url && it.vin == vin } == true

    private fun applyRuntime() {
        val target = view ?: return
        val shouldResume = !closed.get() && foreground && active && attachment != null
        if (resumed == shouldResume) return
        resumed = shouldResume
        runCatching { if (shouldResume) target.onResume() else target.onPause() }
        // pauseTimers() is deliberately avoided: it affects every WebView in this process.
    }

    private fun releaseContent() {
        generation += 1
        contentAlive.set(false)
        currentOwner = null
        authorized = false
        pending?.cancel()
        pending = null
        deadline?.cancel()
        deadline = null
        events?.close()
        events = null
        eventConsumer?.cancel()
        eventConsumer = null
        requests?.close()
        requests = null
        platformLog?.stop()
        platformLog = null
        attachment = null
        active = false
        resumed = null
        val previous = view
        view = null
        if (previous != null) {
            runCatching { previous.setOnTouchListener(null) }
            runCatching { (previous.parent as? ViewGroup)?.removeView(previous) }
            runCatching { previous.onPause() }
            runCatching { previous.stopLoading() }
            runCatching { previous.removeJavascriptInterface("ZeehoModel") }
            runCatching { previous.loadUrl("about:blank") }
            runCatching { previous.destroy() }
        }
    }
}

private fun jsEscapeForSession(value: String): String = buildString(value.length + 16) {
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\'' -> append("\\'")
            '<' -> append("\\u003c")
            '>' -> append("\\u003e")
            '&' -> append("\\u0026")
            '\n', '\r' -> Unit
            else -> append(ch)
        }
    }
}
