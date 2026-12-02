package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.mutableIntStateOf
import io.github.suqi8.coui.kmp.basic.LoadingButton
import androidx.compose.foundation.layout.PaddingValues
import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ChipTabRow
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.VolumeUp
import io.github.suqi8.coui.kmp.icon.extended.VolumeOff
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import android.content.Context

/**
 * 音效市场（原版 audio-sources.js 的 market 分页）。
 *
 * 目录本身是**静态数据**（dashboard/public/js/audio-catalog.js 里的 28 条），
 * 筛选与分页全在客户端，只有「下架名单」需要联网（/audio/hidden，公开只读）。
 * 所以这里把目录打包进 assets，既不需要市场 base 也可离线浏览；
 * 下架名单拿不到时**不渲染任何条目**（原版 fail-closed 口径：拿不到名单就当全部不可信，
 * 否则已下架的条目会重新公开）。
 */
@Composable
fun CouiAudioMarketPage(
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    val lifecycleRequests = rememberCouiFeatureRequestScope(repository, state.accountEpoch, state.vehicleEpoch)
    val requestScope = remember(lifecycleRequests) {
        val accountEpoch = state.accountEpoch
        val vehicleEpoch = state.vehicleEpoch
        lifecycleRequests.child {
            val current = repository.state.value
            current.accountEpoch == accountEpoch && current.vehicleEpoch == vehicleEpoch
        }
    }
    val parentScope = rememberCoroutineScope()
    val pageJob = remember(requestScope) { SupervisorJob(parentScope.coroutineContext[Job]) }
    val scope = remember(pageJob) { CoroutineScope(parentScope.coroutineContext + pageJob) }
    val snackbar = remember { SnackbarHostState() }
    var catalog by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var categories by remember { mutableStateOf<List<String>>(emptyList()) }
    var hidden by remember { mutableStateOf<Set<String>?>(null) }
    var hiddenOk by remember { mutableStateOf(false) }
    var category by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var page by remember { mutableStateOf(1) }
    var playing by remember { mutableStateOf("") }
    // 「使用」：先下载音频再走上传播；写操作必须经确认，且同一文件只提交一次。
    var useAction by remember(requestScope) { mutableStateOf<MarketUse?>(null) }
    var useBusy by remember(requestScope) { mutableStateOf(false) }
    // 正在下载/提交的那条音频 id：只有那一行显示加载态。
    var useTargetId by remember(requestScope) { mutableStateOf("") }
    var useErrors by remember(requestScope) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var loadBusy by remember { mutableStateOf(true) }
    // 市场不可用时的重试令牌（空态点一下重新拉目录与下架名单）。
    var retryToken by remember { mutableIntStateOf(0) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var previewLog by remember { mutableStateOf<MarketAudioPreviewLog?>(null) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var previewRequests by remember { mutableStateOf<CouiFeatureRequestScope?>(null) }
    var previewFile by remember { mutableStateOf<java.io.File?>(null) }
    fun stopPreview() {
        previewRequests?.close(); previewRequests = null
        previewJob?.cancel(); previewJob = null
        previewLog?.stop(); previewLog = null
        player?.let { runCatching { it.stop() }; runCatching { it.release() } }; player = null
        previewFile?.delete(); previewFile = null
        playing = ""
    }

    // 重试同时重读目录与下架名单；名单未确认前仍不展示条目。
    LaunchedEffect(retryToken, requestScope) {
        if (!requestScope.isActive) return@LaunchedEffect
        loadBusy = true
        hiddenOk = false
        hidden = null
        try {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val text = context.assets.open("coui_audio_market.json")
                        .use { it.readBytes().toString(Charsets.UTF_8) }
                    val root = JSONObject(text)
                    val array = root.getJSONArray("items")
                    val items = (0 until array.length()).mapNotNull(array::optJSONObject)
                    items to items.map { it.optString("category") }.filter { it.isNotBlank() }.distinct()
                }.getOrNull()
            }
            catalog = loaded?.first.orEmpty()
            categories = loaded?.second.orEmpty()
            hidden = runInterruptible(Dispatchers.IO) { fetchAudioHidden(requestScope) }
            requestScope.checkCurrent()
            hiddenOk = loaded != null && hidden != null
            page = 1
        } finally {
            loadBusy = false
        }
    }
    DisposableEffect(requestScope) { onDispose {
        requestScope.close()
        pageJob.cancel()
        stopPreview()
    } }
    // STARTED 边界关闭连接的同时停止本地播放器，不等待页面重新进入组合。
    val audioLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(audioLifecycle, requestScope) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
            if (!audioLifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) stopPreview()
        }
        audioLifecycle.addObserver(observer)
        onDispose { audioLifecycle.removeObserver(observer) }
    }

    val visible = remember(catalog, hidden, category, query) {
        val blocked = hidden
        if (blocked == null) emptyList() else catalog.filter { item ->
            val id = item.optString("id")
            val name = item.optString("name")
            val tags = item.optString("tags")
            id.isNotBlank() && id !in blocked &&
                (category.isEmpty() || item.optString("category") == category) &&
                (query.isBlank() || name.contains(query, ignoreCase = true) || tags.contains(query, ignoreCase = true))
        }
    }
    val pageSize = 24
    val pageCount = ((visible.size + pageSize - 1) / pageSize).coerceAtLeast(1)
    val currentPage = page.coerceIn(1, pageCount)
    val pageItems = visible.drop((currentPage - 1) * pageSize).take(pageSize)

    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(loadBusy || useBusy) { retryToken++ }

    CouiPage(
        title = stringResource(R.string.am_title),
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = snackbar,
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
        overlays = {
            val action = useAction
            CouiOverlayDialog(
                show = action != null,
                title = stringResource(R.string.am_use_confirm_title),
                summary = action?.let {
                    val name = it.item.optString("name").trim().take(30).ifBlank { context.getString(R.string.am_unnamed) }
                    context.getString(R.string.am_use_confirm_body, name)
                },
                onDismissRequest = { if (!useBusy) useAction = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.coui_cancel), enabled = !useBusy) { useAction = null },
                    positive = DialogButtonBarAction(stringResource(R.string.coui_confirm), enabled = !useBusy, recommended = true) {
                        if (useBusy) return@DialogButtonBarAction
                        val target = action ?: return@DialogButtonBarAction
                        useAction = null
                        useBusy = true
                        useTargetId = target.item.optString("id")
                        scope.launch {
                            try {
                                requestScope.checkCurrent()
                                val captured = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
                                requestScope.checkCurrent()
                                val current = {
                                    requestScope.isActive && couiWidgetIdentityMatches(repository.state.value, captured) &&
                                        NativeStore.sameVehicle(context, captured)
                                }
                                if (!current() || !captured.vehicleReady() || captured.vehicleToken.isBlank()) {
                                    snackbar.showSnackbar(context.getString(R.string.am_use_need_vehicle)); return@launch
                                }
                                // Validate the captured account and vehicle owner before recording the attempt.
                                val claimed = withContext(Dispatchers.IO) {
                                    current() && CouiAudioUpload.claimAttempt(context, captured.vin, target.picked, target.name)
                                }
                                if (!current()) return@launch
                                if (!claimed) {
                                    snackbar.showSnackbar(context.getString(R.string.am_use_blocked)); return@launch
                                }
                                val outcome = withContext(Dispatchers.IO) {
                                    CouiAudioUpload.upload(
                                        captured.vin, captured.vehicleToken, target.name, target.picked,
                                        requestScope = requestScope, isCurrent = current,
                                    )
                                }
                                if (!current()) return@launch
                                snackbar.showSnackbar(context.getString(
                                    when {
                                        outcome.accepted -> R.string.am_use_ok
                                        outcome.unknown -> R.string.am_use_unknown
                                        else -> R.string.am_use_failed
                                    },
                                ))
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) {
                                if (requestScope.isActive) snackbar.showSnackbar(context.getString(R.string.am_use_unknown))
                            }
                            finally { useBusy = false; useTargetId = "" }
                        }
                    },
                )
            }
        },
    ) {
        item(key = "status") {
            AudioMarketStatus(
                ready = hiddenOk,
                total = visible.size,
                page = currentPage,
                hasPrev = currentPage > 1 && !loadBusy,
                hasNext = currentPage < pageCount && !loadBusy,
                onPrev = { page = (currentPage - 1).coerceAtLeast(1) },
                onNext = { page = (currentPage + 1).coerceAtMost(pageCount) },
            )
        }
        if (categories.isNotEmpty()) item(key = "filters") {
            ChipTabRow(
                tabs = listOf(stringResource(R.string.am_all)) + categories,
                selectedTabIndex = if (category.isEmpty()) 0 else categories.indexOf(category).let { if (it < 0) 0 else it + 1 },
                onTabSelected = { index ->
                    category = if (index == 0) "" else categories.getOrNull(index - 1).orEmpty()
                    page = 1
                },
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }
        if (pageItems.isEmpty()) item(key = "empty") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = stringResource(when {
                                loadBusy -> R.string.cfr_audio_loading
                                !hiddenOk -> R.string.am_unavailable
                                else -> R.string.am_empty
                            }),
                            summary = if (!loadBusy && !hiddenOk) stringResource(R.string.am_retry_hint) else null,
                            onClick = if (!loadBusy && !hiddenOk) ({ retryToken++ }) else null,
                        )
                    }
                }
            }
        }
        pageItems.forEachIndexed { index, item ->
            item(key = "audio-${item.optString("id")}") {
                AudioMarketRow(
                    item = item,
                    playing = playing == item.optString("id"),
                    busy = useBusy && useTargetId == item.optString("id"),
                    useEnabled = !useBusy && useAction == null && !loadBusy,
                    failure = useErrors[item.optString("id")],
                    onPreview = {
                        val id = item.optString("id")
                        val url = item.optString("url")
                        val wasPlaying = playing == id
                        stopPreview()
                        if (wasPlaying) {
                            playing = ""
                        } else if (safeAudioUrl(url) != null && requestScope.isActive) {
                            val requests = requestScope.child()
                            previewRequests = requests
                            playing = id
                            val sessionLog = MarketAudioPreviewLog(
                                AppLog.application(context.applicationContext, "audio-market-preview")
                                    .withRun(java.util.UUID.randomUUID().toString()),
                            )
                            previewLog = sessionLog
                            previewJob = scope.launch {
                                try {
                                    val result = runInterruptible(Dispatchers.IO) {
                                        MarketAudioDownloader.download(context, item, requests, preserveOriginal = true)
                                    }
                                    requests.checkCurrent()
                                    val picked = (result as? MarketAudioDownloader.Download.Ok)?.picked
                                        ?: throw java.io.IOException("AUDIO_PREVIEW_UNAVAILABLE")
                                    val file = java.io.File.createTempFile("market-audio-preview-", ".audio", context.cacheDir)
                                    previewFile = file
                                    runInterruptible(Dispatchers.IO) { file.writeBytes(picked.bytes); requests.checkCurrent() }
                                    requests.checkCurrent()
                                    val created = MediaPlayer()
                                    player = created
                                    // 播放器只读本地文件；所有远程字节都经可断连、禁跳转的页面连接。
                                    created.setDataSource(file.absolutePath)
                                    created.setOnPreparedListener { mp ->
                                        if (requests.isActive && player === mp) { sessionLog.ready(); mp.start() }
                                        else if (player === mp) stopPreview()
                                    }
                                    created.setOnCompletionListener { mp -> if (player === mp) stopPreview() }
                                    created.setOnErrorListener { mp, _, _ ->
                                        sessionLog.error()
                                        if (player === mp) stopPreview()
                                        true
                                    }
                                    created.prepareAsync()
                                } catch (cancelled: CancellationException) {
                                    if (previewRequests === requests) stopPreview()
                                    throw cancelled
                                } catch (_: Exception) {
                                    sessionLog.error()
                                    if (previewRequests === requests) stopPreview()
                                    if (requestScope.isActive) snackbar.showSnackbar(context.getString(R.string.am_play_failed))
                                }
                            }
                        } else {
                            scope.launch { snackbar.showSnackbar(context.getString(R.string.am_url_rejected)) }
                        }
                    },
                    onUse = {
                        if (useBusy || useAction != null || loadBusy) return@AudioMarketRow
                        val id = item.optString("id")
                        // 点击当场占位，不能等协程开始后才置 busy，否则连点可重复下载。
                        useBusy = true
                        useTargetId = id
                        useErrors = useErrors - id
                        scope.launch {
                            try {
                                val failure = when (val result = runInterruptible(Dispatchers.IO) { MarketAudioDownloader.download(context, item, requestScope) }) {
                                    is MarketAudioDownloader.Download.Ok -> {
                                        requestScope.checkCurrent()
                                        useAction = MarketUse(item, result.picked)
                                        null
                                    }
                                    MarketAudioDownloader.Download.TooLarge -> R.string.am_use_compress_failed
                                    MarketAudioDownloader.Download.Failed -> R.string.am_use_download_failed
                                }
                                if (failure != null) {
                                    useErrors = useErrors + (id to failure)
                                    scope.launch { snackbar.showSnackbar(context.getString(failure)) }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                useErrors = useErrors + (id to R.string.am_use_download_failed)
                                scope.launch { snackbar.showSnackbar(context.getString(R.string.am_use_download_failed)) }
                            } finally {
                                useBusy = false
                                useTargetId = ""
                            }
                        }
                    },
                )
            }
        }
    }
}

/** 状态行：总数 / 页码 / 上下页（原版 market 底部翻页）。 */
@Composable
private fun AudioMarketStatus(
    ready: Boolean,
    total: Int,
    page: Int,
    hasPrev: Boolean,
    hasNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(if (ready) R.string.am_count else R.string.am_unavailable_hint, total),
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    text = stringResource(R.string.am_prev), onClick = onPrev, enabled = hasPrev,
                    modifier = Modifier.weight(1f), minWidth = 0.dp,
                    minHeight = ButtonDefaults.MinHeightSmall,
                    insideMargin = ButtonDefaults.InsideMarginSmall,
                    textStyle = ButtonDefaults.textStyleSmall(),
                )
                Text(stringResource(R.string.am_page, page), style = COUITheme.textStyles.bodyM)
                TextButton(
                    text = stringResource(R.string.am_next), onClick = onNext, enabled = hasNext,
                    modifier = Modifier.weight(1f), minWidth = 0.dp,
                    minHeight = ButtonDefaults.MinHeightSmall,
                    insideMargin = ButtonDefaults.InsideMarginSmall,
                    textStyle = ButtonDefaults.textStyleSmall(),
                )
            }
        }
    }
}

/** 单条音效行：名称 / 作者·分类·时长 / 试听 + 使用。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioMarketRow(
    item: JSONObject,
    playing: Boolean,
    onPreview: () -> Unit,
    onUse: () -> Unit,
    // 下载/提交进行中：按钮变加载态且禁用，避免「点了像没反应」与并发下载同一文件。
    busy: Boolean = false,
    useEnabled: Boolean = true,
    failure: Int? = null,
) {
    val name = item.optString("name").ifBlank { stringResource(R.string.am_unnamed) }
    val author = item.optString("author")
    val category = item.optString("category")
    val durationMs = item.optLong("duration_ms", 0L)
    val meta = listOf(author, category, formatMarketDuration(durationMs)).filter { it.isNotBlank() }.joinToString(" · ")
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                        .background(COUITheme.colorScheme.container8),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (playing) COUIIcons.VolumeOff else COUIIcons.VolumeUp,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = if (playing) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary,
                    )
                }
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(name, style = COUITheme.textStyles.bodyL, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (meta.isNotBlank()) Text(meta, style = COUITheme.textStyles.bodyXS,
                        color = COUITheme.colorScheme.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (failure != null) Text(
                stringResource(failure),
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.error,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SmallSecondaryButton(
                    text = stringResource(if (playing) R.string.am_stop else R.string.am_preview),
                    onClick = onPreview,
                )
                LoadingButton(
                    text = stringResource(R.string.am_use),
                    onClick = onUse,
                    isLoading = busy,
                    loadingText = stringResource(R.string.cfr_audio_processing),
                    enabled = busy || useEnabled,
                    minWidth = 0.dp,
                    minHeight = 32.dp,
                    cornerRadius = 16.dp,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    textStyle = COUITheme.textStyles.bodyS,
                    colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

/** MediaPlayer 只提供平台会话事件；不推断其内部 HTTP 请求或业务成功。 */
private class MarketAudioPreviewLog(private val logScope: AppLog.Scope) {
    private var finished = false
    private var prepared = false

    init { AppLog.networkPlatform(logScope, "audio_market_preview", "start") }

    fun ready() {
        if (finished || prepared) return
        prepared = true
        AppLog.networkPlatform(logScope, "audio_market_preview", "ready")
    }

    fun error() {
        if (finished) return
        finished = true
        AppLog.networkPlatform(logScope, "audio_market_preview", "error")
    }

    fun stop() {
        if (finished) return
        finished = true
        AppLog.networkPlatform(logScope, "audio_market_preview", "stop")
    }
}

/** 只接受安全的 HTTPS 直链（与原版 safeURL 同口径：禁 userInfo、必须 https）。 */
/** 「使用」待确认项：条目 + 已下载好的音频字节。 */
private data class MarketUse(val item: JSONObject, val picked: CouiAudioUpload.Picked) {
    val name: String = MarketAudioDownloader.name(item)
}

/**
 * 把市场里的音频下载成可上传播的字节（走 CouiAudioUpload 的同一套上限与类型判定）。
 * 下载与上传是两件事：下载失败就报下载失败，不要伪装成上传失败。
 */
private object MarketAudioDownloader {
    private const val MAX_BYTES = CouiAudioUpload.MAX_BYTES
    /** 下载上限：市场里几十秒的高码率 mp3 会到几百 KB，先整段拿下来再压到上传上限内。 */
    private const val DOWNLOAD_MAX_BYTES = 8 * 1024 * 1024

    fun name(item: JSONObject): String =
        item.optString("name").trim().take(30).ifBlank { "音效" }

    /** 下载超 8MB、或压到 200KB 以内失败时返回该标记，界面据此说明「无法压缩」。 */
    sealed interface Download {
        data class Ok(val picked: CouiAudioUpload.Picked) : Download
        data object TooLarge : Download
        data object Failed : Download
    }

    fun download(context: Context, item: JSONObject, requestScope: CouiFeatureRequestScope, preserveOriginal: Boolean = false): Download {
        requestScope.checkCurrent()
        val url = safeAudioUrl(item.optString("url")) ?: return Download.Failed
        var connection: HttpURLConnection? = null
        return try {
            connection = NetworkHttp.open(URL(url), "audio_market")
            requestScope.attach(connection)
            connection.apply {
                connectTimeout = 8000
                readTimeout = 15000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "okhttp/4.9.2")
            }
            requestScope.checkCurrent()
            val status = connection.responseCode
            requestScope.checkCurrent()
            if (status != 200) return Download.Failed
            val type = connection.contentType.orEmpty().lowercase()
            // 源站对 mp3 常常回 application/x-www-form-urlencoded（酷狗 CDN 就是这样），
            // 所以按「扩展名 + MIME」双判据，和本地选文件同一口径，不单看 Content-Type。
            val linkName = url.substringAfterLast('/').substringBefore('?')
            val audioByName = listOf(".mp3", ".m4a", ".aac", ".ogg", ".flac", ".wav")
                .any { linkName.endsWith(it, ignoreCase = true) }
            if (!type.startsWith("audio/") && !audioByName) return Download.Failed
            // 超过下载上限（8MB）才放弃；上传上限（200KB）交给下面的转码处理。
            if (connection.contentLengthLong > DOWNLOAD_MAX_BYTES) return Download.TooLarge
            val bytes = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    requestScope.checkCurrent()
                    val n = input.read(buffer)
                    requestScope.checkCurrent()
                    if (n < 0) break
                    if (out.size() + n > DOWNLOAD_MAX_BYTES) return Download.TooLarge
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
            requestScope.checkCurrent()
            if (bytes.isEmpty()) return Download.Failed
            val name = linkName
            val mime = when {
                type.startsWith("audio/") -> type.substringBefore(';')
                name.endsWith(".mp3", true) -> "audio/mpeg"
                name.endsWith(".m4a", true) -> "audio/mp4"
                name.endsWith(".aac", true) -> "audio/aac"
                name.endsWith(".ogg", true) -> "audio/ogg"
                name.endsWith(".flac", true) -> "audio/flac"
                else -> "audio/wav"
            }
            val picked = CouiAudioUpload.Picked(bytes, name.ifBlank { "audio" }, mime, bytes.sha256Hex())
            if (preserveOriginal || picked.bytes.size <= MAX_BYTES) return Download.Ok(picked)
            // 超过车机 200KB 上限：用系统编解码器重编码成窄带 AAC。
            // 压不下来就返回 TooLarge，界面如实说明，不拿超限文件去上传。
            requestScope.checkCurrent()
            val shrunk = CouiAudioTranscode.transcode(context, picked, MAX_BYTES)
            requestScope.checkCurrent()
            if (shrunk == null) return Download.TooLarge
            Download.Ok(shrunk)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            requestScope.checkCurrent()
            Download.Failed
        } finally {
            connection?.let(requestScope::release)
        }
    }
}

private fun safeAudioUrl(url: String): String? = runCatching {
    val uri = URI(url)
    if (uri.scheme != "https" || uri.userInfo != null || uri.host == null) null else uri.toString()
}.getOrNull()

/** 拉下架名单（公开只读，不带会话票据；失败返回 null 让调用方 fail-closed）。 */
private const val AUDIO_HIDDEN_MAX_BYTES = 512 * 1024

private fun fetchAudioHidden(requestScope: CouiFeatureRequestScope): Set<String>? {
    requestScope.checkCurrent()
    var connection: HttpURLConnection? = null
    return try {
        val base = "https://zeeho.wintsa123.top"
        connection = NetworkHttp.open(URL("$base/audio/hidden"), "audio_market_hidden")
        requestScope.attach(connection)
        connection.apply {
            connectTimeout = 8000
            readTimeout = 8000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "okhttp/4.9.2")
        }
        requestScope.checkCurrent()
        val status = connection.responseCode
        requestScope.checkCurrent()
        if (status != HttpURLConnection.HTTP_OK || connection.contentLengthLong > AUDIO_HIDDEN_MAX_BYTES) return null
        val text = connection.inputStream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                requestScope.checkCurrent()
                val count = input.read(buffer)
                requestScope.checkCurrent()
                if (count < 0) break
                if (out.size() + count > AUDIO_HIDDEN_MAX_BYTES) return null
                out.write(buffer, 0, count)
            }
            out.toString("UTF-8")
        }
        requestScope.checkCurrent()
        val ids = JSONObject(text).optJSONArray("ids") ?: return null
        (0 until ids.length()).mapNotNull { ids.optString(it).takeIf(String::isNotBlank) }.toSet()
            .also { requestScope.checkCurrent() }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { requestScope.checkCurrent(); null }
    finally { connection?.let(requestScope::release) }
}

/** 时长格式化：1:23 / 0:35。 */
private fun formatMarketDuration(ms: Long): String {
    if (ms <= 0) return ""
    val total = ms / 1000
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}
