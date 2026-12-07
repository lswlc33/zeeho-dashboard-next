package io.github.lswlc33.zeehowebnext

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.clickable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardListGroupScope
import io.github.suqi8.coui.kmp.basic.ExpandableGroupContent
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.Tooltip
import io.github.suqi8.coui.kmp.basic.TooltipBox
import io.github.suqi8.coui.kmp.basic.TooltipMode
import io.github.suqi8.coui.kmp.basic.rememberTooltipState
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * 某一次骑行记录（原版 renderRideTrip，public/js/app/ride.js 988-1100）。
 *
 * 干嘛的：骑行记录页的「当日行程」列表点进来，1:1 复刻原版单次行程弹层，但已按真机反馈重排：
 *  · 顶部主/次指标合并成一格（里程 / 时长 / 最高车速 / 均速，统一字号），不再分两卡；
 *  · 速度与 SOC 共用真实毫秒时间轴；轨迹展开是本行程独立的展示意图，收起立即释放位置内容；
 *  · 全屏回放保留完整毫秒时间轴；列表预览不包含播放器；
 *  · 不再页面内自绘返回按钮：返回统一走顶栏 onBack；刷新走顶栏 onBack 旁的刷新图标。
 *
 * 数据来源：
 *  · 行程本体 = `ride_track`（ridetrack_v2）里 `historyList` 的那一条，按 rideId 找；
 *    page 由列表页传入，否则第 2 页以后的行程会找不到；
 *  · 电量 = 本机 BatteryHistory 的原始采样（原版也只有 App 壳里有这个桥），
 *    只绘制行程时间内的真实读数，不补齐缺测或借用窗外读数；
 *  · 轨迹点 = trajectory 字符串（`lng,lat,speed,ts,dist&...`）。
 */
@Composable
fun CouiRideDetailPage(
    date: String,
    tripKey: String,
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    page: Int = 1,
) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    val identity = rideDetailIdentity(state)
    // A new destination/owner starts at the top; refreshes and fullscreen replay keep this state.
    val listState = remember(date, tripKey, page, identity, state.demo) { LazyListState() }
    var trackExpanded by remember(date, tripKey, page, identity, state.demo) { mutableStateOf(false) }
    val day = remember(date) { runCatching { LocalDate.parse(date) }.getOrNull() ?: LocalDate.now() }
    var trip by remember(date, tripKey, page, identity) { mutableStateOf<JSONObject?>(null) }
    var speedSamples by remember(date, tripKey, page, identity) { mutableStateOf<List<CouiHistoryPoint>>(emptyList()) }
    var socPoints by remember(date, tripKey, page, identity) { mutableStateOf<List<CouiHistoryPoint>>(emptyList()) }
    var loading by remember(date, tripKey, page, identity) { mutableStateOf(true) }
    var errors by remember(date, tripKey, page, identity) { mutableStateOf<List<String>>(emptyList()) }
    var refresh by remember(date, tripKey) { mutableIntStateOf(0) }
    // 前台静默刷新完成后跟着重读本段行程。
    LaunchedEffect(state.updatedAt) {
        if (state.updatedAt > 0 && !loading) refresh++
    }
    var moreOpen by remember(date, tripKey) { mutableStateOf(false) }

    LaunchedEffect(date, tripKey, refresh, identity, page) {
        if (state.vehicle == null) return@LaunchedEffect
        loading = true
        errors = emptyList()
        try {
            val month = day.toString().take(7)
            // 分页要和列表页保持一致：接口默认只回第 1 页 20 条，翻到第 2 页的行程
            // 若不带上 page，就会在第 1 页里找不到，误报「行程不存在」。
            val reply = repository.call("ride_track", mapOf(
                "date" to day.toString(), "month" to month,
                "page" to page.toString(), "pageSize" to "20",
            ))
            if (rideDetailIdentity(repository.state.value) != identity) return@LaunchedEffect
            if (!reply.ok) {
                errors = listOf(reply.message.ifBlank { reply.code })
                trip = null
                loading = false
                return@LaunchedEffect
            }
            val record = rideDetailTrips(reply.data).firstOrNull { rideDetailTripKey(it) == tripKey }
            val samples = withContext(Dispatchers.Default) { rideDetailSpeedSamples(record?.optString("trajectory")) }
            if (rideDetailIdentity(repository.state.value) != identity) return@LaunchedEffect
            trip = record
            speedSamples = samples
            loading = false
            val soc = record?.let { rideDetailSocSpan(context, state, it, samples) }
            if (rideDetailIdentity(repository.state.value) == identity) {
                socPoints = soc.orEmpty()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (rideDetailIdentity(repository.state.value) == identity) {
                trip = null
                errors = emptyList()
            }
        } finally {
            loading = false
        }
    }

    val record = trip
    val start = rideDetailClock(record?.optString("startTime"))
    val end = rideDetailClock(record?.optString("endTime"))
    val miles = rideDetailNumber(record?.opt("rideMileage"))
    val minutes = rideDetailNumber(record?.opt("ridingTimeUnitMinute"))
    val maxSpeed = rideDetailNumber(record?.opt("maxSpeed"))
    // 均速照原版：时长 > 0 才算，否则给「—」而不是 0。
    val avgSpeed = if (minutes != null && minutes > 0 && miles != null) miles / (minutes / 60.0) else null
    val speedPoints = remember(speedSamples) { speedSamples.sortedBy { it.timeMs } }
    val tripBounds = remember(start, end, speedPoints) { rideDetailBounds(start, end, speedPoints) }
    val energyUsed = remember(socPoints, tripBounds) { tripBounds?.let { CouiRideEnergyPolicy.used(socPoints, it) } }
    // No validated full-pack energy field is currently available; keep Wh/km unknown until one exists.
    val whPerKm = remember(energyUsed, miles) { CouiRideEnergyPolicy.whPerKm(null, energyUsed, miles) }
    val whPerKmUnavailableReason = stringResource(R.string.rd_wh_per_km_unavailable)
    // 原版 tripTitle：单次行程通常同一天，只显示 HH:mm；跨天才带完整日期。
    val sameDay = start != null && end != null && start.toLocalDate() == end.toLocalDate()
    val title = if (start != null && end != null) stringResource(R.string.rd_time_range,
        rideDetailClockLabel(start, sameDay), rideDetailClockLabel(end, sameDay))
    else stringResource(R.string.rd_title_fallback)

    var trackOpen by remember(date, tripKey, page, identity, state.demo) { mutableStateOf(false) }
    val collapseTrack = { trackOpen = false; trackExpanded = false }
    if (trackOpen && trackExpanded && record != null) {
        BackHandler(onBack = collapseTrack)
        val trajectory = record.optString("trajectory")
        CouiRideTrackPreview(
            trajectory = trajectory,
            sessionKey = identity + listOf(date, tripKey, page.toString()),
            isCurrent = { trackOpen && trackExpanded && rideDetailIdentity(repository.state.value) == identity &&
                repository.state.value.demo == state.demo },
            modifier = modifier,
            onBack = collapseTrack,
        )
        return
    }

    // 下拉刷新令牌：isRefreshing 一定能翻转，不会把页面卡在 Refreshing。
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(loading) { refresh++ }

    CouiPage(
        title = title,
        modifier = modifier,
        onBack = onBack,
        listState = listState,
        actions = {
            // 刷新统一放顶栏（用户要求不在页面里自绘刷新按钮）。
            IconButton(onClick = { refresh++ }, enabled = !loading) {
                Icon(COUIIcons.Refresh, stringResource(R.string.ch_refresh))
            }
        },
        // 单次行程详情也支持下拉刷新（重读本段行程与轨迹）。
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
    ) {
        // Keep the first key and its metric height from the first frame. Otherwise the only
        // initial key is coui_page_tail, which LazyColumn anchors below newly loaded content.
        item(key = "ride_stats") {
            RideMetricCard(cells = listOf(
                Triple(stringResource(R.string.rd_mileage), miles?.let { couiHistoryNumber(it, 1) } ?: stringResource(R.string.ch_no_value), stringResource(R.string.ch_km)),
                Triple(stringResource(R.string.rd_duration), rideDetailMinutesShort(minutes), ""),
                Triple(stringResource(R.string.ch_max_speed), maxSpeed?.let { couiHistoryNumber(it, 1) } ?: stringResource(R.string.ch_no_value), stringResource(R.string.ch_kmh)),
                Triple(stringResource(R.string.rd_avg_speed), avgSpeed?.let { couiHistoryNumber(it, 1) } ?: stringResource(R.string.ch_no_value), stringResource(R.string.ch_kmh)),
            ))
        }
        if (state.vehicle == null) item(key = "ride_need_vehicle") { RideListCard { item { BasicComponent(summary = stringResource(R.string.ch_need_vehicle)) } } }
        errors.forEachIndexed { index, error -> item(key = "ride_error$index") {
            RideListCard { item { BasicComponent(title = stringResource(R.string.ch_request_error), summary = error.ifBlank { stringResource(R.string.ch_read_failed) }) } }
        } }
        if (record == null && !loading) item(key = "ride_missing") {
            RideListCard { item { BasicComponent(summary = stringResource(R.string.rd_no_trip)) } }
        }
        if (record != null) {
            item(key = "ride_speed") {
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Column(Modifier.fillMaxWidth()) {
                        CouiRideHistoryChart(speed = speedPoints, soc = socPoints) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                RideMetricValue(
                                    label = stringResource(R.string.rd_avg_speed),
                                    value = avgSpeed?.let { couiHistoryNumber(it, 1) } ?: stringResource(R.string.ch_no_value),
                                    unit = if (avgSpeed == null) "" else stringResource(R.string.ch_kmh),
                                    modifier = Modifier.weight(1f),
                                )
                                RideMetricValue(
                                    label = stringResource(R.string.rd_trip_energy),
                                    value = whPerKm?.let { CouiRideEnergyPolicy.compact(it) } ?: stringResource(R.string.ch_no_value),
                                    unit = if (whPerKm == null) "" else stringResource(R.string.rd_wh_per_km),
                                    modifier = Modifier.semantics {
                                        contentDescription = whPerKmUnavailableReason
                                    }.weight(1f),
                                    tooltip = whPerKmUnavailableReason.takeIf { whPerKm == null },
                                )
                            }
                        }
                    }
                }
            }
            item(key = "ride_track") {
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Column(Modifier.fillMaxWidth()) {
                        CardListGroup {
                            item {
                                BasicComponent(title = stringResource(R.string.rd_track),
                                    summary = stringResource(if (trackExpanded) R.string.rdv_collapse_track else R.string.rdv_expand_track),
                                    endIcon = { Icon(COUIIcons.ExpandMore, null,
                                        Modifier.size(20.dp).rotate(if (trackExpanded) 180f else 0f),
                                        tint = COUITheme.colorScheme.labelSecondary) },
                                    onClick = { trackExpanded = !trackExpanded })
                            }
                        }
                        // Expansion authorizes only this ride. Remove the position subtree immediately,
                        // including during collapse animation; never change the Home privacy preference.
                        ExpandableGroupContent(expanded = trackExpanded) {
                            if (trackExpanded) {
                                val fromAddress = rideDetailAddress(record.optString("startAddr"))
                                val toAddress = rideDetailAddress(record.optString("endAddr"))
                                RideStaticTrackPreview(trajectory = record.optString("trajectory"),
                                    sessionKey = identity + listOf(date, tripKey, page.toString(), state.demo.toString()),
                                    isCurrent = { trackExpanded && !trackOpen &&
                                        rideDetailIdentity(repository.state.value) == identity && repository.state.value.demo == state.demo },
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).clickable { trackOpen = true })
                                CardListGroup {
                                    item { BasicComponent(title = stringResource(R.string.ch_start),
                                        summary = fromAddress.ifBlank { stringResource(R.string.rd_no_address) }) }
                                    item { BasicComponent(title = stringResource(R.string.ch_end),
                                        summary = toAddress.ifBlank { stringResource(R.string.rd_no_address) }) }
                                }
                            }
                        }
                    }
                }
            }
            item(key = "ride_more") {
                // 标题行与展开内容放在同一张卡里，展开时不会有「两块圆角拼一起」的接缝。
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    Column(Modifier.fillMaxWidth()) {
                        CardListGroup {
                            item {
                                BasicComponent(
                                    title = stringResource(R.string.rd_more_stats),
                                    endIcon = {
                                        Icon(COUIIcons.ExpandMore, null, Modifier.size(18.dp).rotate(if (moreOpen) 180f else 0f),
                                            tint = COUITheme.colorScheme.labelSecondary)
                                    },
                                    onClick = { moreOpen = !moreOpen },
                                )
                            }
                        }
                        ExpandableGroupContent(expanded = moreOpen) {
                            RideMetricCard(
                                cells = listOf(
                                    Triple(stringResource(R.string.rd_accel), rideDetailNumber(record.opt("accelerationTimes"))?.let { couiHistoryNumber(it, 0) } ?: stringResource(R.string.ch_no_value), stringResource(R.string.rd_times)),
                                    Triple(stringResource(R.string.rd_brakes), rideDetailNumber(record.opt("brakesTimes"))?.let { couiHistoryNumber(it, 0) } ?: stringResource(R.string.ch_no_value), stringResource(R.string.rd_times)),
                                    Triple(stringResource(R.string.rd_bends), rideDetailNumber(record.opt("bendingTimes"))?.let { couiHistoryNumber(it, 0) } ?: stringResource(R.string.ch_no_value), stringResource(R.string.rd_times)),
                                    // 碳贡献（greenContribution，kg）只有分段行程这一层带，日/月接口没有。
                                    Triple(stringResource(R.string.rd_green), rideDetailNumber(record.opt("greenContribution"))?.let { couiHistoryNumber(it, 1) } ?: stringResource(R.string.ch_no_value), stringResource(R.string.rd_kg)),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Read-only overview. Coordinates exist only while this visible card owns a resumed session. */
@Composable
private fun RideStaticTrackPreview(
    trajectory: String,
    sessionKey: List<String>,
    isCurrent: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    key(sessionKey, trajectory) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val current = rememberUpdatedState(isCurrent)
        var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
        var generation by remember { mutableIntStateOf(0) }
        var track by remember { mutableStateOf<RideTrack?>(null) }
        var viewportSize by remember { mutableStateOf(IntSize.Zero) }
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, _ ->
                resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                if (!resumed) { track = null; generation++ }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer); track = null }
        }
        LaunchedEffect(resumed, generation) {
            track = null
            if (!resumed || !current.value()) return@LaunchedEffect
            val capturedGeneration = generation
            val parsed = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                RideTrackPolicy.parse(trajectory) {
                    job.ensureActive()
                    if (!current.value()) throw CancellationException("Track preview owner changed")
                }
            }
            if (resumed && capturedGeneration == generation && current.value() &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) track = parsed
        }
        val palette = COUITheme.colorScheme
        val ready = track
        val description = stringResource(R.string.rdv_preview_accessibility)
        val startMarker = stringResource(R.string.rdv_start_marker)
        val endMarker = stringResource(R.string.rdv_end_marker)
        val markerTextSize = COUITheme.textStyles.bodyXS.fontSize
        Box(modifier.height(200.dp).clip(RoundedCornerShape(20.dp)).background(palette.secondaryButton)
            .onSizeChanged { viewportSize = it }.semantics { contentDescription = description }) {
            if (ready != null && ready.samples.isNotEmpty() && resumed && current.value()) {
                // Fit all accepted observations, including preview-only points without a clock.
                val view = remember(ready, viewportSize) { RideTrackPolicy.fit(ready, viewportSize.width, viewportSize.height) }
                CouiRideTrackBasemap(view = view, size = viewportSize,
                    isCurrent = { current.value() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
                    modifier = Modifier.fillMaxSize())
                Canvas(Modifier.fillMaxSize().clipToBounds()) {
                    fun screen(x: Double, y: Double) = Offset(
                        (size.width / 2.0 + (x - view.x) * view.scale).toFloat(),
                        (size.height / 2.0 + (y - view.y) * view.scale).toFloat())
                    val dashed = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))
                    for (index in 1 until ready.geometry.size) {
                        val a = ready.geometry[index - 1]; val b = ready.geometry[index]
                        drawLine(if (b.gapBefore) palette.labelSecondary else palette.primary,
                            screen(a.x, a.y), screen(b.x, b.y), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round,
                            pathEffect = if (b.gapBefore) dashed else null)
                    }
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = palette.onPrimary.toArgb(); textSize = markerTextSize.toPx(); textAlign = android.graphics.Paint.Align.CENTER
                    }
                    fun marker(point: RideTrackSample, label: String, color: Color) {
                        val center = screen(point.x, point.y)
                        drawCircle(palette.backgroundWithCard, 13.dp.toPx(), center)
                        drawCircle(color, 11.dp.toPx(), center)
                        drawContext.canvas.nativeCanvas.drawText(label, center.x,
                            center.y - (paint.ascent() + paint.descent()) / 2f, paint)
                    }
                    marker(ready.samples.first(), startMarker, palette.primary)
                    marker(ready.samples.last(), endMarker, palette.primary)
                }
            } else BasicComponent(summary = stringResource(if (ready == null) R.string.ctr_preparing else R.string.ch_no_track),
                modifier = Modifier.align(Alignment.Center))
        }
        if (ready?.truncated == true || ready?.incomplete == true) {
            BasicComponent(summary = if (ready.truncated) stringResource(R.string.ctr_truncated, ready.samples.size)
                else stringResource(R.string.ctr_incomplete))
        }
    }
}

/** 原版 ride-primary-grid / ride-secondary-two：2 列指标格，上小标题下大数值 + 单位。 */
@Composable
private fun RideMetricValue(label: String, value: String, unit: String, modifier: Modifier = Modifier, tooltip: String? = null) {
    if (tooltip == null) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, style = COUITheme.textStyles.headlineM, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (unit.isNotBlank()) Text(unit, style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
            }
        }
    } else {
        val tooltipState = rememberTooltipState()
        val scope = rememberCoroutineScope()
        TooltipBox(state = tooltipState, tooltip = { Tooltip(text = tooltip, mode = TooltipMode.Info) }, enableUserInput = true) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
                    Icon(COUIIcons.Info, tooltip, Modifier.size(16.dp).clickable { scope.launch { tooltipState.show() } }, tint = COUITheme.colorScheme.labelTertiary)
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(value, style = COUITheme.textStyles.headlineM, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (unit.isNotBlank()) Text(unit, style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun RideMetricCard(cells: List<Triple<String, String, String>>) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            cells.chunked(2).forEach { rowCells ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    rowCells.forEach { (label, value, unit) ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(label, style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
                            Row(verticalAlignment = Alignment.Bottom) {
                                // 统一用最高车速那一档字号（headlineM），不因里程/时长再放大。
                                Text(value, style = COUITheme.textStyles.headlineM,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false))
                                if (unit.isNotBlank()) Text(unit, style = COUITheme.textStyles.bodyS,
                                    color = COUITheme.colorScheme.labelSecondary,
                                    modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RideListCard(content: CardListGroupScope.() -> Unit) {
    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) { CardListGroup(content = content) }
}

/** 本页身份快照：换账号/车辆后丢弃迟到响应（和 CouiHistoryPage 同一口径）。 */
private fun rideDetailIdentity(state: CouiState): List<String> {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    return listOf(state.accountEpoch.toString(), state.vehicleEpoch.toString(), state.demo.toString(), state.currentAccountId, state.account?.token.orEmpty(), state.account?.userid.orEmpty(), state.selectedVin,
        state.vehicle?.ownerAccountId.orEmpty(), owner?.token.orEmpty(), owner?.userid.orEmpty())
}

/**
 * 本段行程的电量采样：读取行程起止前后各 10 分钟的本机真实毫秒读数。
 * 扩展窗口只补充已有采样，不插值、不合成、不重算双电 SOC；无效值仍作为断点。
 * 返回 null 表示本机读不到（没有车辆会话/记录不可用），空列表表示窗口内没有采样。
 */
private suspend fun rideDetailSocSpan(
    context: android.content.Context,
    state: CouiState,
    record: JSONObject,
    speedSamples: List<CouiHistoryPoint>,
): List<CouiHistoryPoint>? = withContext(Dispatchers.IO) {
    val session = NativeStore.snapshot(context)
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    val ready = session.vehicleReady() && session.vin == state.selectedVin &&
        session.accountId == state.currentAccountId && session.token == state.account?.token && session.uid == state.account?.userid &&
        session.vehicleAccountId == state.vehicle?.ownerAccountId && session.vehicleToken == owner?.token && session.vehicleUid == owner?.userid
    if (!ready || !NativeStore.sameVehicle(context, session)) return@withContext null
    // 起止时间优先用接口给的本地墙钟；接口没给才退回轨迹首末点的毫秒时间戳。
    val clockStart = rideDetailClock(record.optString("startTime"))
    val clockEnd = rideDetailClock(record.optString("endTime"))
    // The chart samples only a prefix; missing wall-clock endpoints cannot use a truncated trajectory.
    if ((clockStart == null || clockEnd == null) &&
        record.optString("trajectory").splitToSequence('&').take(20_001).count() > 20_000) return@withContext null
    val bounds = rideDetailBounds(clockStart, clockEnd, speedSamples) ?: return@withContext null
    val tripStartMs = bounds.first
    val tripEndMs = bounds.last
    val windowStartMs = (tripStartMs - 10 * 60_000L).coerceAtLeast(1L)
    val windowEndMs = tripEndMs + 10 * 60_000L
    val report = runCatching { JSONObject(BatteryHistory.spanReport(context, session.vin, windowStartMs, windowEndMs)) }
        .getOrNull() ?: return@withContext null
    if (!report.optBoolean("ok", false) || report.optBoolean("truncated", false)) return@withContext null
    val rows = report.optJSONArray("points") ?: return@withContext listOf()
    if (rows.length() > 10_000) return@withContext null
    val samples = mutableListOf<CouiHistoryPoint>()
    var gapBefore = false
    for (index in 0 until rows.length()) {
        currentCoroutineContext().ensureActive()
        val row = rows.optJSONObject(index)
        val time = rideDetailMillis(row?.opt("t"))
        if (time == null) { gapBefore = true; continue }
        // Keep charging observations unknown/broken instead of treating them as ride consumption.
        val charging = rideDetailNumber(row?.opt("state")) == 1.0
        val soc = rideDetailNumber(row?.opt("soc"))?.takeIf { it in 0.0..100.0 && !charging }
        if (time in windowStartMs..windowEndMs) samples += CouiHistoryPoint(time, soc, gapBefore = gapBefore || charging)
        gapBefore = false
    }
    if (!NativeStore.sameVehicle(context, session)) return@withContext null
    rideChartEdgeSamples(rideChartRows(samples, 0.0, 100.0), bounds)
}

private fun rideDetailBounds(start: LocalDateTime?, end: LocalDateTime?, speed: List<CouiHistoryPoint>): LongRange? {
    val zone = ZoneId.systemDefault()
    val from = start?.atZone(zone)?.toInstant()?.toEpochMilli() ?: speed.minOfOrNull { it.timeMs } ?: return null
    val to = end?.atZone(zone)?.toInstant()?.toEpochMilli() ?: speed.maxOfOrNull { it.timeMs } ?: return null
    return (from..to).takeIf { to > from }
}

/** 原版 model.js trips()：ridetrack_v2 的 data[].historyList[] 摊平成行程段，按开始时间倒序。 */
private fun rideDetailTrips(data: Any?): List<JSONObject> {
    val days = data as? org.json.JSONArray ?: return emptyList()
    val records = mutableListOf<JSONObject>()
    for (day in 0 until minOf(days.length(), 50)) {
        val rows = days.optJSONObject(day)?.optJSONArray("historyList") ?: continue
        for (index in 0 until minOf(rows.length(), 200)) rows.optJSONObject(index)?.let { records += it }
    }
    return records.sortedByDescending { rideDetailText(it, "startTime") }
}

/** 曲线只读时间与车速。地图隐藏时不解析经纬度，也不构造轨迹点。 */
private fun rideDetailSpeedSamples(text: String?): List<CouiHistoryPoint> {
    if (text.isNullOrBlank()) return emptyList()
    return buildList {
        var skipped = false
        for (row in text.splitToSequence('&').take(20_000)) {
            val fields = row.split(',', limit = 5)
            val time = rideDetailMillis(fields.getOrNull(3))
            if (time == null) {
                skipped = true
                continue
            }
            val speed = rideDetailNumber(fields.getOrNull(2))?.takeIf { it >= 0 }
            add(CouiHistoryPoint(time, speed, gapBefore = skipped))
            skipped = false
        }
    }
}

private fun rideDetailTripKey(row: JSONObject): String =
    rideDetailText(row, "rideId").ifBlank { "${row.opt("startTime")}:${row.opt("endTime")}" }

private fun rideDetailText(row: JSONObject, key: String): String =
    row.opt(key)?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()

private fun rideDetailNumber(value: Any?): Double? = when (value) {
    null, JSONObject.NULL -> null
    is Number -> value.toDouble()
    is String -> value.takeIf { it.isNotBlank() }?.toDoubleOrNull()
    else -> null
}?.takeIf { it.isFinite() }

/** 轨迹第 4 个字段是毫秒时间戳；不猜秒，也不接受落在 2000 年以前的值。 */
private fun rideDetailMillis(value: Any?): Long? = rideDetailNumber(value)?.takeIf {
    it in 946_684_800_000.0..4_102_444_800_000.0 && it % 1.0 == 0.0
}?.toLong()

/** 接口给的是本地墙钟（`2026.11.22 15:39:00`），没有时区后缀，按本地时间解释。 */
private fun rideDetailClock(text: String?): LocalDateTime? {
    if (text.isNullOrBlank()) return null
    val trimmed = text.trim()
    if (trimmed.length < 16) return null
    val normalized = trimmed.take(10).replace('.', '-').replace('/', '-') + "T" + trimmed.substring(11).replace(' ', 'T')
    return runCatching { LocalDateTime.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE_TIME) }.getOrNull()
}

/** 原版 hmShort：同一天只显示 HH:mm，跨天才带完整「MM.dd HH:mm」。 */
@Composable
private fun rideDetailClockLabel(value: LocalDateTime, sameDay: Boolean): String {
    val pattern = if (sameDay) "HH:mm" else "MM.dd HH:mm"
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val locale = configuration.locales[0]
    val formatter = remember(pattern, locale) { DateTimeFormatter.ofPattern(pattern, locale) }
    return formatter.format(value)
}

/** 原版 MODEL.minutesShort：「18h34m」/「45m」。 */
private fun rideDetailMinutesShort(minutes: Double?): String {
    if (minutes == null || !minutes.isFinite()) return "\u2014"
    val total = minutes.coerceAtLeast(0.0)
    if (total < 60) return "${total.roundToInt()}m"
    val hours = total.toInt() / 60
    val rest = (total % 60).roundToInt()
    return if (rest > 0) "${hours}h${rest}m" else "${hours}h"
}

/** 原版 addrText：起终点是 JSON 字符串 `{"address":…,"name":…}`，解析失败就当空。 */
private fun rideDetailAddress(raw: String): String {
    if (raw.isBlank()) return ""
    return runCatching {
        val row = JSONObject(raw)
        rideDetailText(row, "name").ifBlank { rideDetailText(row, "address") }
    }.getOrDefault("")
}
