package io.github.lswlc33.zeehowebnext

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.CompProgressIndicator
import io.github.suqi8.coui.kmp.basic.CompProgressIndicatorType
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme

/**
 * 车辆素材的**展示层**：把 [CouiVehicleStyle.Style] 画出来（3D / 静态立绘 / 空态）。
 *
 * 为什么单独一层：主页 hero 与「车辆立绘 / 3D 模型」设置页必须是同一套渲染口径，否则会出现
 * 「设置页里能转、主页里白屏」这种两边都觉得自己没错的情况。收敛成一个 composable 之后，
 * 调用方只决定**放哪儿、多大**，不再自己判断通道、不再自己拼 WebView。
 *
 * 三条实测依据（2026-11-22，来自原 CouiVehicleModelPage 的注释）：
 *  - 官方 3D 地址是 OSS 上的 `model3d/<ts>.glb`，文件头 `glTF` 魔数、glTF 2.0、无 extensionsRequired；
 *  - OSS 对 glb 返回 `Access-Control-Allow-Origin: *`，WebView 里跨源取模型不会被 CORS 拦；
 *  - model-viewer 4.0.0 的 dist 是 ESM，WebView 里常被静默丢弃，所以这里用 UMD 构建。
 *
 * 使用方只需要：
 * ```
 * val style = CouiVehicleStyle.resolve(context, vin, home)
 * if (style.hasVisual) CouiVehicleArtStage(style, vin, Modifier.fillMaxSize())
 * ```
 */
@Composable
internal fun CouiVehicleArtStage(
    style: CouiVehicleStyle.Style,
    vin: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    /** 3D 加载失败时是否在展台下缘压一条「原因 + 重试」状态条（设置页要，主页 hero 不要）。 */
    showStatusOverlay: Boolean = true,
    /** 完全没有任何素材时的占位；不传就画一句「图片未下发或加载失败」。 */
    emptyContent: (@Composable () -> Unit)? = null,
    framing: VehicleArtFraming = VehicleArtFraming.Centered,
    /** 只有首页传入；设置页继续只展示和操作模型。 */
    doubleTapIdentity: Any? = null,
    onDoubleTap: (() -> Unit)? = null,
    retainedSession: CouiVehicleViewerSession? = null,
    active: Boolean = true,
) {
    val modelUrl = style.modelUrl
    val use3d = style.use3d && modelUrl.isNotBlank()
    val session = retainedSession ?: rememberCouiVehicleViewerSession(vin)
    // COUI keeps the covered entry STARTED. Keep its session, not a drawable WebView,
    // while the foreground route (e.g. navigation preview) resizes the same window.
    if (use3d) {
        val entryState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
        if (entryState != Lifecycle.State.RESUMED) {
            Box(modifier)
            return
        }
    }
    DisposableEffect(session, use3d, modelUrl, vin) {
        if (use3d) session.select(modelUrl, vin, style.paintColor, style.paintFinish) else session.clearModel()
        onDispose { }
    }
    val status = session.statusFor(modelUrl, vin)
    val gestureIdentity = listOf(doubleTapIdentity, vin, style, session.renderEpoch)
    val activeDoubleTap = onDoubleTap.takeIf { active }
    val gestureModifier = rememberVehicleArtDoubleTapModifier(gestureIdentity, activeDoubleTap, observePointers = !use3d)
    // A 3D model keeps its own rotate gesture: the viewer is a child node, so it handles the drag
    // first, and this parent consumes it in the Main pass - after the viewer, before the page list
    // and the root pager - so neither scrolls or flips from a gesture that started on the model.
    val ownedDragModifier = if (use3d) Modifier.pointerInput(vin) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Main).changes.forEach { it.consume() }
            }
        }
    } else Modifier
    Box(modifier.then(gestureModifier).then(ownedDragModifier), contentAlignment = Alignment.Center) {
        if (!use3d) {
            val local = style.localPicFile
            when {
                local != null -> LocalArtImage(file = local, contentDescription = contentDescription, framing = framing)
                style.picUrl.isNotBlank() -> ModelArtImage(
                    url = style.picUrl,
                    contentDescription = contentDescription,
                    empty = emptyContent,
                    framing = framing,
                )
                emptyContent != null -> emptyContent()
                else -> Text(
                    text = stringResource(R.string.vm_no_image),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelTertiary,
                )
            }
            return@Box
        }
        // Poster stays under the transparent official model until ready; for repo/custom 3D models
        // avoid flashing the old official 2D image while switching.
        if (status !is ModelStatus.Ready && style.source == CouiVehicleStyle.Source.Official) {
            val local = style.localPicFile
            if (local != null) {
                LocalArtImage(file = local, contentDescription = contentDescription, framing = framing)
            } else if (style.picUrl.isNotBlank()) {
                ModelArtImage(url = style.picUrl, contentDescription = contentDescription, framing = framing)
            }
        }
        if (session.canShow(modelUrl, vin)) {
            ModelViewerHost(
                url = modelUrl,
                vin = vin,
                session = session,
                modifier = Modifier.fillMaxSize(),
                doubleTapIdentity = gestureIdentity,
                onDoubleTap = activeDoubleTap,
                active = active,
                paintColor = style.paintColor,
                paintFinish = style.paintFinish,
            )
        }
        when {
            status is ModelStatus.Loading -> CompProgressIndicator(
                type = CompProgressIndicatorType.Small,
                modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
            )
            showStatusOverlay && status is ModelStatus.Failed -> ModelStageStatus(
                status = status,
                onRetry = { if (active) session.retry() },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
            status is ModelStatus.Failed -> Button(
                onClick = { if (active) session.retry() },
                minWidth = 0.dp,
                minHeight = 32.dp,
                cornerRadius = 16.dp,
                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
            ) { Text(stringResource(R.string.vm_retry), style = COUITheme.textStyles.bodyS) }
        }
    }

}

/** 静态图只在 Final pass 观察；滚动/翻页已消费的事件不能再拼成双击。 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun rememberVehicleArtDoubleTapModifier(
    identity: Any?,
    onDoubleTap: (() -> Unit)?,
    observePointers: Boolean = true,
): Modifier {
    val policy = rememberVehicleDoubleTapPolicy(identity, onDoubleTap != null)
    val latest by rememberUpdatedState(onDoubleTap)
    val host = LocalView.current
    val mounted = remember(policy) { booleanArrayOf(true) }
    DisposableEffect(policy) {
        onDispose { mounted[0] = false; policy.reset() }
    }
    if (onDoubleTap == null) return Modifier
    val label = stringResource(R.string.cg_title)
    val accessible = Modifier.semantics {
        customActions = listOf(CustomAccessibilityAction(label) {
            latest?.let { it(); true } ?: false
        })
    }
    if (!observePointers) return accessible
    return accessible.pointerInput(policy) {
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val change = event.changes.singleOrNull()
                    if (change == null || change.isConsumed ||
                        change.position.x < 0 || change.position.x >= size.width ||
                        change.position.y < 0 || change.position.y >= size.height) {
                        policy.reset()
                        continue
                    }
                    // 包含批量历史采样，避免快速拖出再拖回被误当成短按。
                    for (sample in change.historical) {
                        if (sample.position.x < 0 || sample.position.x >= size.width ||
                            sample.position.y < 0 || sample.position.y >= size.height) policy.reset()
                        else policy.onEvent(identity, CouiVehicleDoubleTapPolicy.MOVE, sample.uptimeMillis,
                            1, change.id.value, sample.position.x, sample.position.y)
                    }
                    val action = when {
                        change.pressed && !change.previousPressed -> CouiVehicleDoubleTapPolicy.DOWN
                        !change.pressed && change.previousPressed -> CouiVehicleDoubleTapPolicy.UP
                        else -> CouiVehicleDoubleTapPolicy.MOVE
                    }
                    if (policy.onEvent(identity, action, change.uptimeMillis, 1,
                            change.id.value, change.position.x, change.position.y)) {
                        val accepted = latest
                        // 抬起先完整交给底层，再进行页面导航；卸载/停用后的排队任务作废。
                        host.post { if (mounted[0] && latest != null && host.isAttachedToWindow) accepted?.invoke() }
                    }
                }
            }
        } finally { policy.reset() }
    }
}

@Composable
private fun rememberVehicleDoubleTapPolicy(identity: Any?, enabled: Boolean): CouiVehicleDoubleTapPolicy {
    val context = LocalContext.current
    val timing = LocalViewConfiguration.current
    val platform = remember(context) { ViewConfiguration.get(context) }
    return remember(identity, enabled, timing, platform) {
        CouiVehicleDoubleTapPolicy(timing.longPressTimeoutMillis, timing.doubleTapMinTimeMillis,
            timing.doubleTapTimeoutMillis, platform.scaledTouchSlop.toFloat(), platform.scaledDoubleTapSlop.toFloat())
    }
}

/** 纯旁听：返回值只表示识别成功，调用方的 OnTouchListener 仍始终返回 false。 */
private fun observeVehicleArtTouch(
    policy: CouiVehicleDoubleTapPolicy,
    identity: Any?,
    event: MotionEvent,
    width: Int,
    height: Int,
): Boolean {
    fun outside(x: Float, y: Float) = x < 0 || x >= width || y < 0 || y >= height
    if (event.pointerCount != 1 || outside(event.x, event.y)) {
        policy.reset()
        return false
    }
    for (index in 0 until event.historySize) {
        val x = event.getHistoricalX(index)
        val y = event.getHistoricalY(index)
        if (outside(x, y)) policy.reset()
        else policy.onEvent(identity, CouiVehicleDoubleTapPolicy.MOVE, event.getHistoricalEventTime(index),
            1, event.getPointerId(0).toLong(), x, y)
    }
    return policy.onEvent(identity, event.actionMasked, event.eventTime, event.pointerCount,
        event.getPointerId(0).toLong(), event.x, event.y)
}

internal enum class VehicleArtFraming { Centered, Hero }

/** 首页仅去除透明画布留白，立绘设置页继续使用原本居中的完整画布。 */
@Composable
internal fun VehicleArtBitmap(
    bitmap: Bitmap,
    contentDescription: String?,
    framing: VehicleArtFraming = VehicleArtFraming.Centered,
) {
    val hero = framing == VehicleArtFraming.Hero
    var shown by remember(bitmap, hero) {
        mutableStateOf(if (hero) HomeVehicleImageCache.peekHero(bitmap) else bitmap)
    }
    LaunchedEffect(bitmap, hero) {
        shown = if (hero) runCatching { HomeVehicleImageCache.hero(bitmap) }.getOrDefault(bitmap) else bitmap
    }
    shown?.let {
        val visibility = remember(it, hero) { MutableTransitionState(false) }
        visibility.targetState = true
        AnimatedVisibility(visibleState = visibility, enter = fadeIn(tween(160))) {
            Image(
                bitmap = remember(it) { it.asImageBitmap() },
                contentDescription = contentDescription,
                alignment = if (hero) Alignment.BottomCenter else Alignment.Center,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().then(if (hero) Modifier.padding(bottom = 2.dp) else Modifier.padding(12.dp)),
            )
        }
    }
}


/**
 * 把 [CouiVehicleStyle.Style] 的一句话状态翻译成人话（设置页与主页共用同一套口径）。
 * 空串表示「没什么要额外说明的」。
 */
@Composable
internal fun styleStatusText(style: CouiVehicleStyle.Style): String = when (style.fallback) {
    CouiVehicleStyle.Fallback.CustomMissing -> stringResource(R.string.vm_style_fallback_custom)
    CouiVehicleStyle.Fallback.PresetUnresolved -> stringResource(R.string.vm_style_fallback_preset)
    CouiVehicleStyle.Fallback.NoOfficial3d -> stringResource(R.string.vm_style_fallback_no_3d)
    null -> when (style.source) {
        CouiVehicleStyle.Source.Custom -> stringResource(R.string.vm_style_using_custom, style.name)
        CouiVehicleStyle.Source.Repo -> stringResource(R.string.vm_style_using_repo, style.name)
        CouiVehicleStyle.Source.Official -> stringResource(
            if (style.use3d) R.string.vm_style_using_official_3d else R.string.vm_style_using_official,
        )
        CouiVehicleStyle.Source.None -> stringResource(R.string.vm_style_no_asset)
    }
}

/** 3D 失败原因。带资源 id 而不带内联中文，界面统一走 stringResource。 */
internal enum class ModelFailure(val text: Int) {
    /** 没有任何可用的 3D 地址（官方没下发，或预设地址不可用）。 */
    NoUrl(R.string.vm_reason_no_url),

    /** 下了地址但不是可交给 model-viewer 的 glb/gltf。 */
    BadUrl(R.string.vm_reason_bad_url),

    /** WebView 缺 WebGL。 */
    NoWebGl(R.string.vm_reason_webview),

    /** model-viewer 的脚本没加载上。 */
    Renderer(R.string.vm_reason_renderer),

    /** 模型本身加载失败（404 / 格式坏 / 解码失败）。 */
    Model(R.string.vm_reason_model),

    /** 既没 load 也没 error（脚本被静默丢弃 / 网络极慢）。 */
    Timeout(R.string.vm_reason_timeout),

    /** 主文档加载失败（网络、DNS、TLS 等）。 */
    Page(R.string.vm_reason_webview),
}

/** 3D 展台状态；Failed 一律带真实原因，界面直说「暂不可用，原因：…」。 */
internal sealed interface ModelStatus {
    data object Loading : ModelStatus
    data object Ready : ModelStatus
    data class Failed(val failure: ModelFailure, val detail: String = "") : ModelStatus
}

/**
 * 把原因渲染成一句人话。原因文案本身不带格式位，detail（地址 / 内部错误串）以
 * 「原因（detail）」拼在外面——这样 detail 为空时不会露出光秃秃的 `%1$s`。
 */
@Composable
internal fun failureText(failure: ModelFailure, detail: String): String {
    val reason = stringResource(failure.text)
    return if (detail.isBlank()) reason else stringResource(R.string.vm_reason_detail, reason, detail)
}

/**
 * 静态立绘（接口 / 仓库地址）：复用 [HomeVehicleImageCache]（HTTPS-only、限 3 MiB、禁跳转、带 WebP 兜底）。
 * 失败留空不炸布局，也不假装图在。
 */
@Composable
internal fun ModelArtImage(
    url: String,
    contentDescription: String? = null,
    empty: (@Composable () -> Unit)? = null,
    framing: VehicleArtFraming = VehicleArtFraming.Centered,
) {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf(HomeVehicleImageCache.peek(url)) }
    var missing by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) {
        if (url.isBlank()) return@LaunchedEffect
        if (bitmap == null) {
            bitmap = runCatching { HomeVehicleImageCache.load(context, url) }.getOrNull()
            missing = bitmap == null
        }
    }
    val image: Bitmap? = bitmap
    when {
        image != null -> VehicleArtBitmap(image, contentDescription, framing)
        (missing || url.isBlank()) && empty != null -> empty()
        missing || url.isBlank() -> Text(
            text = stringResource(R.string.vm_no_image),
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelTertiary,
        )
        else -> CompProgressIndicator(
            type = CompProgressIndicatorType.LargeWithTextVertical,
            text = stringResource(R.string.vm_image_loading),
            modifier = Modifier.height(80.dp),
        )
    }
}

/** 画本机自定义立绘：直接从私有目录解码（图片缓存只收 HTTPS，不走那条路）。 */
@Composable
internal fun LocalArtImage(
    file: java.io.File,
    contentDescription: String? = null,
    framing: VehicleArtFraming = VehicleArtFraming.Centered,
) {
    val fileKey = listOf(file.absolutePath, file.lastModified(), file.length())
    var bitmap by remember(fileKey) { mutableStateOf(HomeVehicleImageCache.peekLocal(file)) }
    var settled by remember(fileKey) { mutableStateOf(bitmap != null) }
    LaunchedEffect(fileKey) {
        if (bitmap == null) bitmap = runCatching { HomeVehicleImageCache.local(file) }.getOrNull()
        settled = true
    }
    val bmp = bitmap
    when {
        bmp != null -> VehicleArtBitmap(bmp, contentDescription, framing)
        !settled -> CompProgressIndicator(
            type = CompProgressIndicatorType.LargeWithTextVertical,
            text = stringResource(R.string.vm_image_loading),
            modifier = Modifier.height(80.dp),
        )
        else -> Text(
            text = stringResource(R.string.vm_custom_invalid),
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        )
    }
}

/** 展台下缘的状态条：失败时给出原因 + 重试（加载中不显示，交给进度指示）。 */
@Composable
internal fun ModelStageStatus(
    status: ModelStatus,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown = status as? ModelStatus.Failed ?: return
    Column(
        modifier = modifier.fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
            .background(COUITheme.colorScheme.backgroundWithCard.copy(alpha = 0.92f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.vm_unavailable, failureText(shown.failure, shown.detail)),
            style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.labelSecondary,
        )
        // 只有「加载失败」才给重试：地址没下发 / 形态不对时重试没有任何意义，按钮只会骗人。
        if (shown.failure != ModelFailure.NoUrl && shown.failure != ModelFailure.BadUrl) {
            Button(
                onClick = onRetry,
                minWidth = 0.dp,
                minHeight = 32.dp,
                cornerRadius = 16.dp,
                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                colors = ButtonDefaults.buttonColors(
                    color = COUITheme.colorScheme.secondaryButton,
                    contentColor = COUITheme.colorScheme.labelPrimary,
                ),
            ) { Text(stringResource(R.string.vm_retry), style = COUITheme.textStyles.bodyS) }
        }
    }
}

/** The owner session retains one WebView; AndroidView only attaches a current host. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ModelViewerHost(
    url: String,
    vin: String,
    session: CouiVehicleViewerSession,
    modifier: Modifier = Modifier,
    doubleTapIdentity: Any? = null,
    onDoubleTap: (() -> Unit)? = null,
    active: Boolean = true,
    paintColor: String = "",
    paintFinish: String = "gloss",
) {
    val gesture = rememberVehicleDoubleTapPolicy(listOf(doubleTapIdentity, url, session.renderEpoch, vin), onDoubleTap != null)
    val latestGesture by rememberUpdatedState(gesture)
    val latestIdentity by rememberUpdatedState(doubleTapIdentity)
    val latestDoubleTap by rememberUpdatedState(onDoubleTap)
    val attachment = remember(session, session.renderEpoch) { Any() }
    DisposableEffect(session, attachment) {
        onDispose { latestGesture.reset(); session.detach(attachment) }
    }
    key(session, session.renderEpoch) {
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                session.obtainView(url, vin) { requests, report ->
                    val bridge = object {
                        @JavascriptInterface
                        fun state(value: String?) {
                            runCatching { android.util.Log.i("CouiVehicleModel", "event=" + modelEventDiagnostic(value)) }
                            runCatching { report(parseModelEvent(value.orEmpty())) }
                        }
                    }
                    WebView(ctx).apply {
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = false
                            databaseEnabled = false
                            allowFileAccess = false
                            allowContentAccess = false
                            javaScriptCanOpenWindowsAutomatically = false
                            mediaPlaybackRequiresUserGesture = true
                            setSupportZoom(false)
                            builtInZoomControls = false
                            useWideViewPort = true
                            loadWithOverviewMode = true
                        }
                        addJavascriptInterface(bridge, BRIDGE_NAME)
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest):
                                android.webkit.WebResourceResponse = requests.intercept(request)
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) report(ModelStatus.Failed(ModelFailure.Page))
                            }
                        }
                        webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                                android.util.Log.i("CouiVehicleModel", "console level=" + message.messageLevel() + " line=" + message.lineNumber())
                                return true
                            }
                        }
                        loadDataWithBaseURL(BASE_URL, modelViewerHtml(url, paintColor, paintFinish), "text/html", "utf-8", null)
                    }
                }
            },
            onRelease = { session.detach(attachment) },
            update = { view ->
                session.attach(attachment, active)
                val jsColor = jsEscape(paintColor)
                val jsFinish = jsEscape(paintFinish.ifBlank { "gloss" })
                view.evaluateJavascript("window.__zeehoApplyPaint && window.__zeehoApplyPaint('$jsColor','$jsFinish')", null)
                view.setOnTouchListener { target, event ->
                    val observer = latestGesture
                    val capturedIdentity = latestIdentity
                    val accepted = latestDoubleTap
                    if (!session.canInteract(attachment) || accepted == null) observer.reset()
                    else if (observeVehicleArtTouch(observer, capturedIdentity, event, target.width, target.height)) {
                        target.post {
                            if (session.canInteract(attachment) && target.isAttachedToWindow &&
                                latestGesture === observer && latestIdentity == capturedIdentity && latestDoubleTap != null) accepted()
                        }
                    }
                    // Observe only: retain model camera events; touch-action blocks both swipe directions.
                    false
                }
            },
        )
    }
}

private const val BRIDGE_NAME = "ZeehoModel"
private const val BASE_URL = "https://coui-vehicle-art.local/"
private const val MODEL_VIEWER_SCRIPT = "/vehicle-viewer/model-viewer-umd.min.js"


/**
 * 单页 HTML：model-viewer 占满视口，`touch-action: none` 屏蔽横竖滑动，避免和点按翻转冲突。
 * 相机参数照抄原版 app.js:3840：`camera-orbit="0deg 90deg 2.6m"` + `camera-target="0m auto auto"`。
 * 关键是 target 的 Y/Z 必须是 auto —— 让 model-viewer 按模型实际包围盒取景；
 * 写死 `0m 0.55m 0m` 时第三方车模原点不同，会被框到画面外（实测 ready 但画面空白）。
 */
internal fun modelViewerHtml(rawUrl: String, paintColor: String = "", paintFinish: String = "gloss"): String {
    val src = jsEscape(rawUrl)
    val initPaintColor = jsEscape(paintColor)
    val initPaintFinish = jsEscape(paintFinish.ifBlank { "gloss" })
    return """
        <!doctype html>
        <html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval'; style-src 'unsafe-inline'; connect-src https: data: blob:; img-src https: data: blob:; worker-src blob:; child-src blob:; object-src 'none'; base-uri 'none'; frame-src 'none'">
        <style>
          :root{color-scheme:light dark}
          html,body{margin:0;padding:0;width:100%;height:100%;background:transparent;overflow:hidden}
          model-viewer{position:fixed;left:0;top:0;background:transparent;--progress-bar-color:transparent}
        </style>
        </head><body>
        <script>
          (function () {
            var report = function (value) {
              try { if (window.$BRIDGE_NAME && window.$BRIDGE_NAME.state) window.$BRIDGE_NAME.state(value); } catch (e) {}
            };
            var settled = false, booted = false;
            var finish = function (value) { if (settled) return; settled = true; report(value); };
            // Arm before loading the external runtime, including a script that never calls onload.
            setTimeout(function () { finish('error:timeout'); }, 180000);
            window.__zeehoRendererFailed = function () { finish('renderer'); };
            window.__zeehoBoot = function () {
              if (booted || settled) return;
              booted = true;
              try {
              var Viewer = window.customElements && window.customElements.get('model-viewer');
              if (!Viewer) { finish('noscript'); return; }
              // Pin before element construction/src, otherwise decoder defaults can reach a CDN.
              Viewer.dracoDecoderLocation = '$BASE_URL' + 'vehicle-viewer/draco/1.5.6/';
              Viewer.ktx2TranscoderLocation = '$BASE_URL' + 'vehicle-viewer/basis/2021-04-15-ba1c3e4/';
              Viewer.meshoptDecoderLocation = '$BASE_URL' + 'vehicle-viewer/meshopt/0.18.1/meshopt_decoder.js';
              var probe = document.createElement('canvas');
              if (!window.WebGLRenderingContext || !(probe.getContext('webgl') || probe.getContext('experimental-webgl'))) {
                finish('nowebgl'); return;
              }
              report('webgl');
              var mv = document.createElement('model-viewer');
              mv.id = 'mv';
              var attrs = {
                alt: '', 'camera-controls': '', 'touch-action': 'none', 'interaction-prompt': 'none',
                'shadow-intensity': '0', exposure: '1', 'camera-orbit': '0deg 90deg 2.6m',
                'camera-target': '0m auto auto', 'min-camera-orbit': '-90deg 0deg auto',
                'max-camera-orbit': '90deg 180deg auto', 'interpolation-decay': '200',
                'disable-tap': '', 'disable-zoom': '', 'disable-pan': '', loading: 'eager', reveal: 'auto'
              };
              Object.keys(attrs).forEach(function (name) { mv.setAttribute(name, attrs[name]); });
              // Pixel sizing survives WebView builds whose percentage/vh canvas height is zero.
              var fit = function () {
                var w = document.documentElement.clientWidth || window.innerWidth || 1;
                var h = document.documentElement.clientHeight || window.innerHeight || 1;
                mv.style.width = w + 'px'; mv.style.height = h + 'px';
              };
              fit(); window.addEventListener('resize', fit); setTimeout(fit, 200);
              mv.addEventListener('progress', function (event) {
                if (settled) return;
                var total = (event && event.detail && event.detail.totalProgress) || 0;
                var pct = Math.min(99, Math.max(0, Math.floor(total * 100)));
                if (pct > 0) report('progress:' + pct);
              });
              var pendingPaint = { color: '$initPaintColor', finish: '$initPaintFinish' };
              var origMats = null;
              var parseHex = function (h) {
                var s = (h || '').trim().replace(/^#/, '');
                if (!/^[0-9a-fA-F]{6}$/.test(s)) return null;
                var toLin = function (c) { var v = c / 255; return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); };
                return [toLin(parseInt(s.slice(0,2),16)), toLin(parseInt(s.slice(2,4),16)), toLin(parseInt(s.slice(4,6),16)), 1];
              };
              var isBodyMat = function (m, base) {
                var n = ((m && m.name) || '').toLowerCase();
                if (/tire|tyre|wheel|rim|glass|window|lamp|light|led|chrome|seat|saddle|rubber|brake|disc|screen|dash|meter|logo|badge|bolt|screw|spring|shock|mirror|chain|belt|cable|hose|wire|stand|pedal|grip|handle|black|dark|carbon/.test(n)) return false;
                if (/body|paint|shell|fairing|carpaint|panel|cover|fender|hood|tank|side|front|rear|main|color|coat/.test(n)) return true;
                if (m.alphaMode === 'BLEND' || (base && base[3] < 0.95)) return false;
                if (base && base[0] < 0.04 && base[1] < 0.04 && base[2] < 0.04) return false;
                return true;
              };
              window.__zeehoApplyPaint = function (hex, fin) {
                pendingPaint = { color: hex || '', finish: fin || 'gloss' };
                try {
                  if (!mv || !mv.model || !mv.model.materials) return;
                  var mats = mv.model.materials;
                  if (!origMats) {
                    origMats = mats.map(function (m) {
                      var p = m.pbrMetallicRoughness;
                      return {
                        base: p && p.baseColorFactor ? p.baseColorFactor.slice() : [1,1,1,1],
                        met: p ? p.metallicFactor : 0,
                        rough: p ? p.roughnessFactor : 0.5,
                        body: isBodyMat(m, p && p.baseColorFactor)
                      };
                    });
                  }
                  var rgba = parseHex(pendingPaint.color);
                  var met = pendingPaint.finish === 'metallic' ? 0.72 : (pendingPaint.finish === 'matte' ? 0.12 : 0.28);
                  var rough = pendingPaint.finish === 'matte' ? 0.68 : (pendingPaint.finish === 'metallic' ? 0.24 : 0.18);
                  for (var i = 0; i < mats.length; i++) {
                    var o = origMats[i], p = mats[i].pbrMetallicRoughness;
                    if (!p || !o.body) continue;
                    if (!rgba) {
                      p.setBaseColorFactor(o.base);
                      p.setMetallicFactor(o.met);
                      p.setRoughnessFactor(o.rough);
                    } else {
                      p.setBaseColorFactor(rgba);
                      p.setMetallicFactor(met);
                      p.setRoughnessFactor(rough);
                    }
                  }
                } catch (e) {}
              };
              window.__zeehoLoadModel = function (nextUrl, hex, fin) {
                if (!nextUrl) return false;
                settled = false;
                origMats = null;
                pendingPaint = { color: hex || '', finish: fin || 'gloss' };
                mv.setAttribute('src', nextUrl);
                return true;
              };
              mv.addEventListener('load', function () {
                if (settled) return;
                fit();
                if (pendingPaint.color) window.__zeehoApplyPaint(pendingPaint.color, pendingPaint.finish);
                finish('ready');
              });
              mv.addEventListener('error', function (event) {
                var detail = (event && event.detail) || {};
                finish('error:' + (detail.type || mv.error || 'load'));
              });
              mv.setAttribute('src', "$src");
              document.body.appendChild(mv);
              if (!(mv instanceof Viewer)) finish('notupgraded');
              else if (!settled) report('script');
              } catch (e) { finish('renderer'); }
            };
          })();
        </script>
        <script src="$MODEL_VIEWER_SCRIPT" onload="window.__zeehoBoot()"
          onerror="window.__zeehoRendererFailed()"></script>
        </body></html>
    """.trimIndent()
}

/** 把 JS 侧事件串转成状态；进度事件只用于确认「还在加载」，不单独占一档。 */
internal fun parseModelEvent(value: String): ModelStatus = when {
    value == "ready" -> ModelStatus.Ready
    // Download completion is not renderer completion: only the load event may report Ready.
    value.startsWith("progress:") -> ModelStatus.Loading
    // webgl / script 是阶段性探针，都还在加载路上。
    value == "webgl" || value == "script" -> ModelStatus.Loading
    value == "nowebgl" -> ModelStatus.Failed(ModelFailure.NoWebGl)
    // 内置脚本没加载上（固定 runtime / CSP / 解析失败 / custom element 没升级）。
    value == "renderer" || value == "noscript" || value == "notupgraded" ->
        ModelStatus.Failed(ModelFailure.Renderer)
    // 既没 load 也没 error：多半是脚本被静默丢掉（详见 HTML 里的超时注释）。
    value == "error:timeout" -> ModelStatus.Failed(ModelFailure.Timeout)
    value.startsWith("error:") -> ModelStatus.Failed(
        ModelFailure.Model, value.removePrefix("error:").ifBlank { "unknown" },
    )
    else -> ModelStatus.Loading
}

/** Logcat 只使用固定枚举；真实 detail 仍由原有状态回调交给界面。 */
internal fun modelEventDiagnostic(value: String?): String = when (val event = parseModelEvent(value.orEmpty())) {
    ModelStatus.Loading -> "loading"
    ModelStatus.Ready -> "ready"
    is ModelStatus.Failed -> "failed:" + event.failure.name
}

/** 拼进 JS 字符串字面量的转义：引号/反斜杠/尖括号都不能原样进去。 */
private fun jsEscape(value: String): String = buildString(value.length + 16) {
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
