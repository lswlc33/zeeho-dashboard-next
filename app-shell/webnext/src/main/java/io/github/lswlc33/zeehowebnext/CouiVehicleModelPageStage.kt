package io.github.lswlc33.zeehowebnext

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.CompProgressIndicator
import io.github.suqi8.coui.kmp.basic.CompProgressIndicatorType
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
) {
    val modelUrl = style.modelUrl
    val use3d = style.use3d && modelUrl.isNotBlank()
    // 重试次数只影响 WebView 重建，不改变 style（资源地址仍是同一个）。
    var attempt by remember(modelUrl) { mutableIntStateOf(0) }
    var status by remember(modelUrl, attempt) { mutableStateOf<ModelStatus>(ModelStatus.Loading) }
    // 迟到的进度事件不能把已就绪的状态改回加载中，否则模型渲染出来了界面却说还在加载。
    fun settle(next: ModelStatus) {
        if (status is ModelStatus.Ready && next is ModelStatus.Loading) return
        status = next
    }
    // 从静态立绘切回 3D（或换模型）时会重建 WebView，状态必须回到「加载中」。
    LaunchedEffect(use3d, modelUrl, attempt) { if (use3d) status = ModelStatus.Loading }

    val gestureIdentity = listOf(doubleTapIdentity, vin, style, attempt)
    // 3D 上不挂 Compose 手势节点：原生观察器只旁听，旋转等事件仍全部交给 WebView。
    val gestureModifier = rememberVehicleArtDoubleTapModifier(gestureIdentity, onDoubleTap, observePointers = !use3d)
    Box(modifier.then(gestureModifier), contentAlignment = Alignment.Center) {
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

        // 立绘在下层：3D 就绪时同一帧内撤掉，绝不会和模型叠在一起（原版硬约束，
        // 见 vehicle-style.js 的 setFallbackHidden 注释）。
        if (status !is ModelStatus.Ready) {
            val local = style.localPicFile
            if (local != null) {
                LocalArtImage(file = local, contentDescription = contentDescription, framing = framing)
            } else if (style.picUrl.isNotBlank()) {
                ModelArtImage(url = style.picUrl, contentDescription = contentDescription, framing = framing)
            }
        }
        ModelViewerHost(
            url = modelUrl,
            attempt = attempt,
            vin = vin,
            onStatus = { settle(it) },
            modifier = Modifier.fillMaxSize(),
            doubleTapIdentity = gestureIdentity,
            onDoubleTap = onDoubleTap,
        )
        if (showStatusOverlay && status !is ModelStatus.Ready) {
            ModelStageStatus(
                status = status,
                onRetry = { attempt += 1 },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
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
    var shown by remember(bitmap, hero) { mutableStateOf(bitmap.takeUnless { hero && it.hasAlpha() }) }
    LaunchedEffect(bitmap, hero) {
        // 不先画未裁的车图：裁边与解码一样在画面首次出现前完成，避免加载后再缩放一次。
        if (hero && bitmap.hasAlpha()) shown = withContext(Dispatchers.Default) {
            runCatching { trimVehicleArt(bitmap) }.getOrDefault(bitmap)
        }
    }
    shown?.let {
        Image(
            bitmap = remember(it) { it.asImageBitmap() },
            contentDescription = contentDescription,
            alignment = if (hero) Alignment.BottomCenter else Alignment.Center,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().then(if (hero) Modifier.padding(bottom = 2.dp) else Modifier.padding(12.dp)),
        )
    }
}

private fun trimVehicleArt(bitmap: Bitmap): Bitmap {
    val readable = if (bitmap.config == Bitmap.Config.HARDWARE) {
        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return bitmap
    } else bitmap
    val width = readable.width
    val height = readable.height
    val row = IntArray(width)
    var left = width
    var top = height
    var right = -1
    var bottom = -1
    for (y in 0 until height) {
        readable.getPixels(row, 0, width, 0, y, width, 1)
        for (x in row.indices) {
            // 忽略近乎透明的噪点和远处阴影，不让它们撑大立绘边界。
            if (row[x] ushr 24 < 24) continue
            left = minOf(left, x)
            right = maxOf(right, x)
            top = minOf(top, y)
            bottom = y
        }
    }
    if (right < left || bottom < top) return bitmap
    // 留少量边缘给抗锯齿和紧贴车身的阴影。
    val rim = (maxOf(width, height) / 100).coerceAtLeast(1)
    left = (left - rim).coerceAtLeast(0)
    top = (top - rim).coerceAtLeast(0)
    right = (right + rim + 1).coerceAtMost(width)
    bottom = (bottom + rim + 1).coerceAtMost(height)
    if (left == 0 && top == 0 && right == width && bottom == height) return bitmap
    return Bitmap.createBitmap(readable, left, top, right - left, bottom - top)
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
    var bitmap by remember(url) { mutableStateOf(HomeVehicleImageCache.peek(url)) }
    var missing by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) {
        if (url.isBlank()) return@LaunchedEffect
        if (bitmap == null) {
            bitmap = runCatching { HomeVehicleImageCache.load(url) }.getOrNull()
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
    // 性能：decodeFile 是磁盘 IO + 解码，不能放在 remember{} 里同步跑（会在组合期卡主线程）。
    var bitmap by remember(file.absolutePath, file.lastModified()) { mutableStateOf<Bitmap?>(null) }
    // 解码还没结束就先报「无法读取」是错的：大图解码要几十毫秒到几百毫秒，
    // 期间界面会先闪一句错误文案再变成图片。这里显式区分「加载中」与「解码失败」。
    var settled by remember(file.absolutePath, file.lastModified()) { mutableStateOf(false) }
    LaunchedEffect(file.absolutePath, file.lastModified()) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching { decodeArtThumbnail(file) }.getOrNull()
        }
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

/**
 * 用系统 WebView 承载 model-viewer。
 *
 * 为什么不用原生 GL：项目里没有 glTF 渲染依赖，而 model-viewer 就 1 个脚本文件（jsDelivr 带
 * `access-control-allow-origin: *`），与网页版同一套渲染口径，视觉不会跑偏。
 *
 * 安全边界：只加载自己拼的 HTML（`loadDataWithBaseURL` 到 jsDelivr 的 https 源）；
 * 禁 file/content 访问、禁弹窗、外部导航一律拦掉；JS 桥只暴露一个 `state(String)` 回调。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ModelViewerHost(
    url: String,
    attempt: Int,
    vin: String,
    onStatus: (ModelStatus) -> Unit,
    modifier: Modifier = Modifier,
    doubleTapIdentity: Any? = null,
    onDoubleTap: (() -> Unit)? = null,
) {
    val latest by rememberUpdatedState(onStatus)
    val gesture = rememberVehicleDoubleTapPolicy(listOf(doubleTapIdentity, url, attempt, vin), onDoubleTap != null)
    val latestGesture by rememberUpdatedState(gesture)
    val latestIdentity by rememberUpdatedState(doubleTapIdentity)
    val latestDoubleTap by rememberUpdatedState(onDoubleTap)
    // key：地址或重试次数变了就整节点重建；旧 WebView 在对应的 DisposableEffect 里销毁，
    // 不留僵尸渲染进程（否则重试几次就是几个 WebView 在后台吃内存）。
    key(url, attempt) {
        val holder = remember { arrayOfNulls<WebView>(1) }
        val platformLog = remember { CouiPlatformWebViewLog("model_webview") }
        DisposableEffect(Unit) {
            onDispose { platformLog.stop(); latestGesture.reset(); destroySafely(holder[0]); holder[0] = null }
        }
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                val handler = Handler(Looper.getMainLooper())
                val bridge = object {
                    // 参数必须可空：JS 传 null 时 Kotlin 的非空参数会直接抛 IllegalArgumentException，
                    // 异常会穿回 WebView 的桥调用里，表现为难查的 JS 报错。
                    @JavascriptInterface
                    fun state(value: String?) {
                        // 桥可能在任何线程被调用；任何异常都在这里吞掉，不穿回 WebView。
                        // 诊断只记解析后的固定状态；第三方事件 detail 可能含素材 URL 或其它原文。
                        runCatching { android.util.Log.i("CouiVehicleModel", "event=" + modelEventDiagnostic(value)) }
                        runCatching {
                            when (parseModelEvent(value.orEmpty())) {
                                ModelStatus.Ready -> platformLog.ready()
                                is ModelStatus.Failed -> platformLog.error()
                                else -> Unit
                            }
                        }
                        runCatching { handler.post { latest(parseModelEvent(value.orEmpty())) } }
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
                        // 本机自定义素材：虚拟主机名由宿主精确放行，只有这个 host 能读到私有目录里的文件。
                        // 不用 data: URL（7MB glb 转 base64 会膨胀且易被 CSP 拦），也不开 allowFileAccess
                        //（那等于把整个文件系统交给页面）。
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): android.webkit.WebResourceResponse? {
                            val target = request.url?.toString().orEmpty()
                            if (!CouiVehicleArtStore.isLocalUrl(target)) return null
                            val file = CouiVehicleArtStore.stream(ctx, vin, channel3d = true) ?: return null
                            // 页面文档的 origin 是 jsDelivr，取本机素材属于跨源请求；
                            // 少这个头 model-viewer 的 fetch 会直接被 CORS 拦掉。
                            return android.webkit.WebResourceResponse(
                                "model/gltf-binary",
                                "UTF-8",
                                200,
                                "OK",
                                mapOf("Access-Control-Allow-Origin" to "*"),
                                file.inputStream(),
                            )
                        }

                        // 这一页不需要离开文档：任何跳转都拦下，避免把 WebView 变成任意网页浏览器。
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError,
                        ) {
                            if (request.isForMainFrame) {
                                platformLog.error()
                                latest(ModelStatus.Failed(ModelFailure.Page, error.description?.toString().orEmpty()))
                            }
                        }
                    }
                    // 只保留控制台等级和行号；正文和脚本来源可能含账号、素材 URL 或本机路径。
                    webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                            android.util.Log.i("CouiVehicleModel", "console level=" + message.messageLevel() + " line=" + message.lineNumber())
                            return true
                        }
                    }
                    setOnTouchListener { view, event ->
                        val observer = latestGesture
                        val capturedIdentity = latestIdentity
                        val accepted = latestDoubleTap
                        if (accepted == null) observer.reset()
                        else if (observeVehicleArtTouch(observer, capturedIdentity, event, view.width, view.height)) {
                            view.post {
                                if (holder[0] === view && view.isAttachedToWindow && latestGesture === observer &&
                                    latestIdentity == capturedIdentity && latestDoubleTap != null) accepted()
                            }
                        }
                        // 绝不消费 DOWN/MOVE/UP：保留原有 model-viewer 相机与滚动协商。
                        false
                    }
                    holder[0] = this
                    platformLog.start()
                    loadDataWithBaseURL(BASE_URL, modelViewerHtml(url), "text/html", "utf-8", null)
                }
            },
        )
    }
}

/** WebView 只在主线程销毁；异常吞掉，因为这里已经在收尾路径上。 */
private fun destroySafely(view: WebView?) {
    if (view == null) return
    runCatching {
        view.stopLoading()
        view.removeJavascriptInterface(BRIDGE_NAME)
        view.loadUrl("about:blank")
        view.destroy()
    }
}

private const val BRIDGE_NAME = "ZeehoModel"

/** 与网页版同一逻辑源：jsDelivr（model-viewer 与模型都在 CORS `*` 之下，跨源可取）。 */
private const val BASE_URL = "https://cdn.jsdelivr.net/"

// 用 UMD 构建：WebView 里 ESM（type="module"）经常被静默丢弃——既不 load 也不 error，
// 界面只能靠超时兜底。UMD 是普通 script，加载成败都能被 onload/onerror 感知。
private const val MODEL_VIEWER_SCRIPT =
    "https://cdn.jsdelivr.net/npm/@google/model-viewer@4.0.0/dist/model-viewer-umd.min.js"

/**
 * 单页 HTML：model-viewer 占满视口，`touch-action: pan-y` 把横拖留给旋转、竖滑还给页面滚动。
 * 相机参数照抄原版 app.js:3840：`camera-orbit="0deg 90deg 2.6m"` + `camera-target="0m auto auto"`。
 * 关键是 target 的 Y/Z 必须是 auto —— 让 model-viewer 按模型实际包围盒取景；
 * 写死 `0m 0.55m 0m` 时第三方车模原点不同，会被框到画面外（实测 ready 但画面空白）。
 */
private fun modelViewerHtml(rawUrl: String): String {
    val src = jsEscape(rawUrl)
    return """
        <!doctype html>
        <html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>
          :root{color-scheme:light dark}
          html,body{margin:0;padding:0;width:100%;height:100%;background:transparent;overflow:hidden}
          /* 关键：不能只写 width/height:100%。实测这台 WebView 里 html/body 的百分比高度解析成 0，
             model-viewer 因此拿到 0 高画布（状态 ready 但画面空白）；fixed 不依赖父级高度链。 */
          model-viewer{position:fixed;left:0;top:0;background:transparent;--progress-bar-color:transparent}
        </style>
        </head><body>
        <model-viewer id="mv" src="$src" alt=""
          camera-controls touch-action="pan-y" interaction-prompt="none"
          shadow-intensity="0" exposure="1"
          camera-orbit="0deg 90deg 2.6m" camera-target="0m auto auto"
          min-camera-orbit="-90deg 0deg auto" max-camera-orbit="90deg 180deg auto"
          interpolation-decay="200" disable-tap disable-zoom disable-pan
          loading="eager" reveal="auto"></model-viewer>
        <script>
          (function () {
            var report = function (value) {
              try { if (window.$BRIDGE_NAME && window.$BRIDGE_NAME.state) window.$BRIDGE_NAME.state(value); } catch (e) {}
            };
            var probe = document.createElement('canvas');
            if (!window.WebGLRenderingContext || !(probe.getContext('webgl') || probe.getContext('experimental-webgl'))) {
              report('nowebgl'); return;
            }
            report('webgl');
            var mv = document.getElementById('mv');
            // 这台 WebView 把百分比高度与视口单位都量成 0（实测 model-viewer 画布 css=0x0），
            // 所以尺寸必须按像素写死在元素上；viewport 变化时再校准一次。
            var fit = function () {
              var w = document.documentElement.clientWidth || window.innerWidth || 1;
              var h = document.documentElement.clientHeight || window.innerHeight || 1;
              mv.style.width = w + 'px';
              mv.style.height = h + 'px';
            };
            fit();
            window.addEventListener('resize', fit);
            setTimeout(fit, 200);
            // 诊断：脚本是否真的把 custom element 升级了。没有这一步，失败只能靠超时兜底，
            // 分不清是「脚本没到」还是「脚本到了但模型取不到」。
            window.__zeehoProbe = function () {
              if (!window.customElements.get('model-viewer')) { report('noscript'); return; }
              if (!(mv instanceof window.customElements.get('model-viewer'))) { report('notupgraded'); return; }
              report('script');
            };
            // 兜底超时：模型动辄 7~13MB，弱网下 30 秒根本下不完，放宽到 180 秒；
            // 同时把进度事件报出去，界面能知道还在动。
            var settled = false;
            var finish = function (value) { if (settled) return; settled = true; report(value); };
            mv.addEventListener('progress', function (event) {
              // settled 之后不能再报进度：ready 之后模型还会补一帧 progress:100，
              // 那条会把状态从「已就绪」改回「加载中」，界面就永远停在加载。
              if (settled) return;
              var total = (event && event.detail && event.detail.totalProgress) || 0;
              var pct = Math.round(total * 100);
              if (pct > 0) report('progress:' + pct);
            });
            setTimeout(function () { if (!settled && !mv.loaded) finish('error:timeout'); }, 180000);
            mv.addEventListener('load', function () {
              settled = true;
              // 就绪后再校准一次尺寸：WebView 首帧的 clientHeight 可能还没稳定。
              fit();
              report('ready');
            });
            mv.addEventListener('error', function (event) {
              var detail = (event && event.detail) || {};
              finish('error:' + (detail.type || mv.error || 'load'));
            });
          })();
        </script>
        <script src="$MODEL_VIEWER_SCRIPT"
          onload="setTimeout(function(){try{window.__zeehoProbe&&window.__zeehoProbe()}catch(e){}},300)"
          onerror="try{window.$BRIDGE_NAME.state('renderer')}catch(e){}"></script>
        </body></html>
    """.trimIndent()
}

/** 把 JS 侧事件串转成状态；进度事件只用于确认「还在加载」，不单独占一档。 */
internal fun parseModelEvent(value: String): ModelStatus = when {
    value == "ready" -> ModelStatus.Ready
    // 进度 100% 就是就绪：不同型号/构建的事件顺序不一定先 load 再 progress。
    value == "progress:100" -> ModelStatus.Ready
    value.startsWith("progress:") -> ModelStatus.Loading
    // webgl / script 是阶段性探针，都还在加载路上。
    value == "webgl" || value == "script" -> ModelStatus.Loading
    value == "nowebgl" -> ModelStatus.Failed(ModelFailure.NoWebGl)
    // 脚本根本没加载上（jsDelivr 不通 / CSP / 解析失败 / custom element 没升级）。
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

/**
 * 按需降采样解码本机立绘。
 *
 * 用户自选图片上限 8MB，但 8MB 的 PNG 很容易是 4000×4000：ARGB_8888 整幅解码 = 64MB，
 * 首页 hero 与设置页各一份就会在低内存机型上直接 OOM。这里先用 inJustDecodeBounds
 * 读尺寸，再按「长边 ≤ 1024」算 inSampleSize（与 HomeVehicleImageCache 同一口径）。
 */
private fun decodeArtThumbnail(file: java.io.File): Bitmap? {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    var sample = 1
    while (longest / (sample * 2) >= 1024) sample *= 2
    val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
    return android.graphics.BitmapFactory.decodeFile(file.absolutePath, options)
}
