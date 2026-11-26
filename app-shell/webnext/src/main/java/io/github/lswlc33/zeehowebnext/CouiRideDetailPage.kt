package io.github.lswlc33.zeehowebnext

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * 某一次骑行记录（原版 renderRideTrip，public/js/app/ride.js 988-1100）。
 *
 * 干嘛的：骑行记录页的「当日行程」列表点进来，1:1 复刻原版单次行程弹层，但已按真机反馈重排：
 *  · 顶部主/次指标合并成一格（里程 / 时长 / 最高车速 / 均速，统一字号），不再分两卡；
 *  · 「轨迹」区块用真实瓦片底图（[MapTiles]）叠加轨迹折线，速度与电量叠加在同一张双轴折线图
 *    （各自图例），不再拆成两张丑图；
 *  · 不再页面内自绘返回按钮：返回统一走顶栏 onBack；刷新走顶栏 onBack 旁的刷新图标。
 *
 * 数据来源：
 *  · 行程本体 = `ride_track`（ridetrack_v2）里 `historyList` 的那一条，按 rideId 找；
 *    page 由列表页传入，否则第 2 页以后的行程会找不到；
 *  · 电量 = 本机 BatteryHistory 的原始采样（原版也只有 App 壳里有这个桥），
 *    取数窗口照原版 ensureTripSoc 的做法向两侧各扩 10 分钟，短行程两端才不会缺半截；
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
    val mapVisibility = rememberCouiMapVisibility("ride", listOf(state.demo.toString()) + identity + listOf(date, tripKey))
    val day = remember(date) { runCatching { LocalDate.parse(date) }.getOrNull() ?: LocalDate.now() }
    var trip by remember(date, tripKey) { mutableStateOf<JSONObject?>(null) }
    var points by remember(date, tripKey) { mutableStateOf<List<CouiTrackPoint>>(emptyList()) }
    var socPoints by remember(date, tripKey) { mutableStateOf<List<CouiHistoryPoint>>(emptyList()) }
    var socReady by remember(date, tripKey) { mutableStateOf(false) }
    var loading by remember(date, tripKey) { mutableStateOf(true) }
    var errors by remember(date, tripKey) { mutableStateOf<List<String>>(emptyList()) }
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
        socReady = false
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
            trip = record
            points = rideDetailTrack(record?.optString("trajectory"))
            loading = false
            val soc = record?.let { rideDetailSocSpan(context, state, it, points) }
            if (rideDetailIdentity(repository.state.value) == identity) {
                // 本段取不到本机采样也要落一条结果：否则卡片会永远停在「正在读取」。
                socPoints = soc.orEmpty()
                socReady = true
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
    val speedPoints = remember(points) {
        points.mapNotNull { point -> point.timeMs?.let { CouiHistoryPoint(it, point.speedKmh, gapBefore = point.gapBefore) } }
            .sortedBy { it.timeMs }
    }
    // 原版 tripTitle：单次行程通常同一天，只显示 HH:mm；跨天才带完整日期。
    val sameDay = start != null && end != null && start.toLocalDate() == end.toLocalDate()
    val title = if (start != null && end != null) stringResource(R.string.rd_time_range,
        rideDetailClockLabel(start, sameDay), rideDetailClockLabel(end, sameDay))
    else stringResource(R.string.rd_title_fallback)

    // 下拉刷新令牌：isRefreshing 一定能翻转，不会把页面卡在 Refreshing。
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(loading) { refresh++ }

    CouiPage(
        title = title,
        modifier = modifier,
        onBack = onBack,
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
        if (state.vehicle == null) item(key = "ride_need_vehicle") { RideListCard { item { BasicComponent(summary = stringResource(R.string.ch_need_vehicle)) } } }
        errors.forEachIndexed { index, error -> item(key = "ride_error$index") {
            RideListCard { item { BasicComponent(title = stringResource(R.string.ch_request_error), summary = error.ifBlank { stringResource(R.string.ch_read_failed) }) } }
        } }
        if (record == null && !loading) item(key = "ride_missing") {
            RideListCard { item { BasicComponent(summary = stringResource(R.string.rd_no_trip)) } }
        }
        if (record != null) {
            // 主/次指标合并成一格：里程 / 时长 / 最高车速 / 均速，统一用最高车速那一档字号。
            item(key = "ride_stats") {
                RideMetricCard(
                    cells = listOf(
                        Triple(stringResource(R.string.rd_mileage), miles?.let { couiHistoryNumber(it, 1) } ?: stringResource(R.string.ch_no_value), stringResource(R.string.ch_km)),
                        Triple(stringResource(R.string.rd_duration), rideDetailMinutesShort(minutes), ""),
                        Triple(stringResource(R.string.ch_max_speed), maxSpeed?.let { couiHistoryNumber(it, 1) } ?: stringResource(R.string.ch_no_value), stringResource(R.string.ch_kmh)),
                        Triple(stringResource(R.string.rd_avg_speed), avgSpeed?.let { couiHistoryNumber(it, 1) } ?: stringResource(R.string.ch_no_value), stringResource(R.string.ch_kmh)),
                    ),
                )
            }
            item(key = "ride_track_head") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.rd_track), style = COUITheme.textStyles.bodyL, modifier = Modifier.weight(1f))
                    CouiMapPrivacyButton(visibility = mapVisibility, track = true)
                }
            }
            // 原版「轨迹」是一整块（.ride-track）：瓦片底图 + 轨迹折线在上，速度/电量叠加曲线紧贴其下。
            item(key = "ride_track") {
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        // 地址与轨迹底图共用一把闸门；隐藏时完全不组合地图或轨迹几何。
                        if (mapVisibility.shown) RideTrackMap(points = points)
                        else Box(Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(16.dp))
                            .background(COUITheme.colorScheme.container8), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.cp_track_hidden), style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                        }
                        if (speedPoints.size >= 2 || socPoints.size >= 2) {
                            RideCombinedChart(speed = speedPoints, soc = socPoints)
                            // 耗电说明：这是数据（起止电量差），不是操作提示，保留。
                            val sampled = socPoints.mapNotNull { it.value }
                            val first = sampled.firstOrNull()
                            val last = sampled.lastOrNull()
                            if (first != null && last != null && sampled.size >= 2) {
                                val legend = if (last <= first) stringResource(R.string.rd_soc_used,
                                    kotlin.math.round(first - last).toInt(), kotlin.math.round(first).toInt(),
                                    kotlin.math.round(last).toInt())
                                else stringResource(R.string.rd_soc_change,
                                    kotlin.math.round(first).toInt(), kotlin.math.round(last).toInt())
                                Text(legend, style = COUITheme.textStyles.bodyXS,
                                    color = COUITheme.colorScheme.labelSecondary)
                            }
                        } else {
                            // 本机采样还没读到时不写「正在读取」，直接说这段没有速度数据（用户要求去掉加载占位）。
                            BasicComponent(title = stringResource(R.string.rd_speed_chart),
                                summary = stringResource(R.string.rd_no_speed))
                        }
                    }
                }
            }
            val fromAddress = if (mapVisibility.shown) rideDetailAddress(record.optString("startAddr")) else ""
            val toAddress = if (mapVisibility.shown) rideDetailAddress(record.optString("endAddr")) else ""
            if (!mapVisibility.shown && (record.optString("startAddr").isNotBlank() || record.optString("endAddr").isNotBlank())) {
                item(key = "ride_addresses_hidden") {
                    RideListCard {
                        item { BasicComponent(title = stringResource(R.string.ch_start), summary = stringResource(R.string.cp_address_hidden)) }
                        item { BasicComponent(title = stringResource(R.string.ch_end), summary = stringResource(R.string.cp_address_hidden)) }
                    }
                }
            }
            if (fromAddress.isNotBlank() || toAddress.isNotBlank()) item(key = "ride_addresses") {
                RideListCard {
                    item { BasicComponent(title = stringResource(R.string.ch_start),
                        summary = fromAddress.ifBlank { stringResource(R.string.rd_no_address) }) }
                    item { BasicComponent(title = stringResource(R.string.ch_end),
                        summary = toAddress.ifBlank { stringResource(R.string.rd_no_address) }) }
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

/** 原版 ride-primary-grid / ride-secondary-two：2 列指标格，上小标题下大数值 + 单位。 */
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

/**
 * 轨迹地图：真实高德瓦片底图（[MapTiles]，以轨迹包围盒中心为中心）+ 叠加轨迹折线。
 *
 * 为什么自己算投影：MapTiles 只拼一张以给定坐标为中心的 3×3 瓦片（1536×1536 位图），
 * 再按 cover 缩放居中裁切，并不暴露内部变换。这里用与它完全相同的 Web Mercator 公式
 * 反推每个轨迹点落在 1536 位图上的像素，再套同一套 cover 变换，折线就能严丝合缝压在地图上。
 * 起点主色、终点灰点，缺口用虚线表达缺测。
 */
@Composable
private fun RideTrackMap(points: List<CouiTrackPoint>, modifier: Modifier = Modifier) {
    val colors = COUITheme.colorScheme
    val valid = remember(points) {
        points.filter {
            it.longitude.isFinite() && it.latitude.isFinite() &&
                it.longitude in -180.0..180.0 && it.latitude in -85.0..85.0
        }
    }
    // 所有 remember 放在分支之前、数量恒定，避免轨迹从空到有数据时槽位错位。
    val centerLat = remember(valid) { if (valid.isEmpty()) 0.0 else (valid.minOf { it.latitude } + valid.maxOf { it.latitude }) / 2.0 }
    val centerLon = remember(valid) { if (valid.isEmpty()) 0.0 else (valid.minOf { it.longitude } + valid.maxOf { it.longitude }) / 2.0 }
    val zoom = remember(valid) { if (valid.size < 2) 16 else rideTrackZoom(valid) }
    val mapHeight = 200.dp
    val dark = colors.isDark
    var box by remember { mutableStateOf(IntSize.Zero) }
    if (valid.isEmpty()) {
        Box(modifier.fillMaxWidth().height(mapHeight)
            .clip(RoundedCornerShape(16.dp)).background(colors.container8)) {
            Text(stringResource(R.string.ch_no_track), style = COUITheme.textStyles.bodyS,
                color = colors.labelSecondary, modifier = Modifier.align(Alignment.Center).padding(horizontal = 16.dp))
        }
        return
    }
    Box(modifier.fillMaxWidth().height(mapHeight).clip(RoundedCornerShape(16.dp)).background(colors.container8)) {
        // 底图铺满整个盒子；轨迹折线用同一套 cover 变换叠在 Canvas 上。
        MapTiles(latitude = centerLat, longitude = centerLon, height = mapHeight, zoom = zoom, dark = dark)
        val primary = colors.primary
        val secondary = colors.labelSecondary
        Canvas(Modifier.fillMaxSize().onSizeChanged { box = it }) {
            if (box.width <= 0 || box.height <= 0) return@Canvas
            val n = 1 shl zoom
            val cx = floor(rideTileX(centerLon, n)).toInt()
            val cy = floor(rideTileY(centerLat, n)).toInt()
            val bmpSize = 512f * 3f
            // 与 MapTiles 相同的 cover：短边铺满、居中裁切，比例不变形。
            val scale = max(size.width / bmpSize, size.height / bmpSize)
            val drawW = bmpSize * scale
            val drawH = bmpSize * scale
            val left = (size.width - drawW) / 2f
            val top = (size.height - drawH) / 2f
            fun screen(p: CouiTrackPoint): Offset {
                val px = ((rideTileX(p.longitude, n) - (cx - 1)) * 512.0).toFloat()
                val py = ((rideTileY(p.latitude, n) - (cy - 1)) * 512.0).toFloat()
                return Offset(left + px * scale, top + py * scale)
            }
            val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))
            for (index in 1 until valid.size) {
                val previous = valid[index - 1]
                val current = valid[index]
                val timeGap = previous.timeMs != null && current.timeMs != null &&
                    (current.timeMs - previous.timeMs !in 1..300_000L)
                val missing = current.gapBefore || timeGap
                drawLine(
                    color = if (missing) secondary else primary,
                    start = screen(previous),
                    end = screen(current),
                    strokeWidth = if (missing) 1.dp.toPx() else 3.dp.toPx(),
                    pathEffect = if (missing) dash else null,
                    cap = StrokeCap.Round,
                )
            }
            drawCircle(primary, 5.dp.toPx(), screen(valid.first()))
            drawCircle(secondary, 5.dp.toPx(), screen(valid.last()))
        }
    }
}

/**
 * 速度 + 电量叠加折线（双轴）：左轴车速 km/h，右轴电量 %，两条线各自图例。
 * 不再拆成「速度曲线 / 电量曲线」两张图，也不再带「轻点选择采样」之类的说明文字。
 */
@Composable
private fun RideCombinedChart(
    speed: List<CouiHistoryPoint>,
    soc: List<CouiHistoryPoint>,
    modifier: Modifier = Modifier,
) {
    val colors = COUITheme.colorScheme
    val speedRows = remember(speed) { speed.filter { it.value?.isFinite() == true && it.timeMs > 0 }.sortedBy { it.timeMs } }
    val socRows = remember(soc) { soc.filter { it.value?.isFinite() == true && it.timeMs > 0 }.sortedBy { it.timeMs } }
    if (speedRows.isEmpty() && socRows.isEmpty()) return
    val context = LocalContext.current
    val times = speedRows.map { it.timeMs } + socRows.map { it.timeMs }
    val from = times.minOrNull() ?: 0L
    val to = times.maxOrNull() ?: from
    val span = (to - from).coerceAtLeast(1L).toDouble()
    val speedTop = rideNiceSpeedTop(speedRows.maxOfOrNull { it.value!! } ?: 0.0)
    val speedColor = colors.primary
    val socColor = colors.secondary
    val labels = colors.labelSecondary
    val grid = colors.divider
    val captionSize = COUITheme.textStyles.bodyXS.fontSize
    // 与其它图表同一套：长按拖动探针 + 常显读数（松手看平均），不再"点一下松一下"。
    var probing by remember(speedRows, socRows) { mutableStateOf(false) }
    var probeX by remember(speedRows, socRows) { mutableStateOf<Float?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val measurer = rememberTextMeasurer()
    val labelStyle = androidx.compose.ui.text.TextStyle(fontSize = captionSize)
    val density = androidx.compose.ui.platform.LocalDensity.current
    // 左边距按最宽的车速刻度实测（以前固定 46dp，两位数刻度时留白过多）。
    val speedTicks = remember(speedTop) { (0..4).map { couiHistoryNumber(speedTop * (4 - it) / 4.0, 0) } }
    val leftPad = remember(speedTicks) {
        with(density) {
            ((speedTicks.maxOfOrNull { measurer.measure(it, labelStyle).size.width } ?: 0) + 12.dp.toPx())
        }
    }
    val rightPad = with(density) { 30.dp.toPx() }
    Column(modifier) {
        // 图例：左车速、右电量，用各自线的颜色标记。
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            RideLegendDot(speedColor, stringResource(R.string.rd_speed_chart))
            RideLegendDot(socColor, stringResource(R.string.rd_soc_chart))
        }
        Canvas(Modifier.fillMaxWidth().height(200.dp).padding(horizontal = 12.dp)
            .onSizeChanged { size = it }
            .pointerInput(speedRows, socRows, size) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset -> probing = true; probeX = offset.x },
                    onDrag = { change, _ -> probeX = change.position.x; change.consume() },
                    onDragEnd = { probing = false; probeX = null },
                    onDragCancel = { probing = false; probeX = null },
                )
            }) {
            val left = leftPad
            val right = max(left + 1f, size.width - rightPad)
            val top = 10.dp.toPx()
            val bottom = size.height - 26.dp.toPx()
            fun x(time: Long) = if (to == from) (left + right) / 2f else (left + (time - from) / span * (right - left)).toFloat()
            fun ySpeed(value: Double) = (bottom - (value / speedTop.coerceAtLeast(1.0)) * (bottom - top)).toFloat()
            fun ySoc(value: Double) = (bottom - (value / 100.0) * (bottom - top)).toFloat()
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = labels.toArgb(); textSize = captionSize.toPx()
            }
            for (step in 0..4) {
                val py = top + (bottom - top) * step / 4f
                drawLine(grid, Offset(left, py), Offset(right, py), strokeWidth = 1.dp.toPx())
                paint.textAlign = android.graphics.Paint.Align.RIGHT
                paint.color = labels.toArgb()
                drawContext.canvas.nativeCanvas.drawText(
                    couiHistoryNumber(speedTop * (4 - step) / 4.0, 0), left - 6.dp.toPx(), py + 4.dp.toPx(), paint)
                // 右轴电量：0..100%，与左轴各自独立，避免两量纲互相压平。
                paint.textAlign = android.graphics.Paint.Align.LEFT
                paint.color = socColor.toArgb()
                drawContext.canvas.nativeCanvas.drawText(
                    (25 * (4 - step)).toString(), right + 6.dp.toPx(), py + 4.dp.toPx(), paint)
            }
            // 平滑 + 降采样：与 CouiHistoryChart / 多指标图共用同一套绘制辅助。
            fun drawSeries(rows: List<CouiHistoryPoint>, color: Color, y: (Double) -> Float) {
                var previous: CouiHistoryPoint? = null
                downsample(rows, maxPoints = max(8, (right - left).toInt())).forEach { point ->
                    val value = point.value ?: return@forEach
                    previous?.let { before ->
                        val gap = point.gapBefore || point.timeMs - before.timeMs > 10 * 60_000L
                        drawSmoothSegment(
                            start = Offset(x(before.timeMs), y(before.value!!)),
                            end = Offset(x(point.timeMs), y(value)),
                            color = if (gap) labels.copy(alpha = 0.5f) else color,
                            width = if (gap) 1.dp.toPx() else 2.dp.toPx(),
                            dashed = gap,
                        )
                    }
                    previous = point
                }
            }
            if (speedRows.size >= 2) drawSeries(speedRows, speedColor) { ySpeed(it) }
            if (socRows.size >= 2) drawSeries(socRows, socColor) { ySoc(it) }
            // 探针：竖线 + 两条序列在该时刻的圆点。
            probeX?.let { raw ->
                val px = raw.coerceIn(left, right)
                drawLine(labels.copy(alpha = 0.6f), Offset(px, top), Offset(px, bottom), strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())))
                val target = from + ((px - left) / (right - left)) * span
                speedRows.minByOrNull { abs(it.timeMs - target) }?.let { point ->
                    val py = ySpeed(point.value!!)
                    drawCircle(colors.backgroundWithCard, 6.dp.toPx(), Offset(x(point.timeMs), py))
                    drawCircle(speedColor, 4.dp.toPx(), Offset(x(point.timeMs), py))
                }
                socRows.minByOrNull { abs(it.timeMs - target) }?.let { point ->
                    val py = ySoc(point.value!!)
                    drawCircle(colors.backgroundWithCard, 6.dp.toPx(), Offset(x(point.timeMs), py))
                    drawCircle(socColor, 4.dp.toPx(), Offset(x(point.timeMs), py))
                }
            }
            paint.color = labels.toArgb()
            paint.textAlign = android.graphics.Paint.Align.LEFT
            drawContext.canvas.nativeCanvas.drawText(couiHistoryTime(from, short = true), left, size.height - 8.dp.toPx(), paint)
            if (to != from) {
                paint.textAlign = android.graphics.Paint.Align.RIGHT
                drawContext.canvas.nativeCanvas.drawText(couiHistoryTime(to, short = true), right, size.height - 8.dp.toPx(), paint)
            }
        }
        // 读数块常显：按住看该时刻，松手看整段平均（与其它图表一致，避免页面跳动）。
        val readout = if (probing && probeX != null) {
            val left = leftPad
            val right = max(left + 1f, size.width - rightPad)
            val px = probeX!!.coerceIn(left, right)
            val target = from + (((px - left) / (right - left)) * (to - from).coerceAtLeast(1L))
            val speedPoint = speedRows.minByOrNull { abs(it.timeMs - target) }
            val socPoint = socRows.minByOrNull { abs(it.timeMs - target) }
            couiHistoryTime(speedPoint?.timeMs ?: socPoint?.timeMs ?: to) to listOfNotNull(
                speedPoint?.let { "${context.getString(R.string.rd_speed_chart)} ${couiHistoryNumber(it.value!!, 0)} km/h" },
                socPoint?.let { "${context.getString(R.string.rd_soc_chart)} ${couiHistoryNumber(it.value!!, 0)} %" },
            ).joinToString("  ·  ")
        } else {
            context.getString(R.string.ch_chart_average) to listOfNotNull(
                speedRows.takeIf { it.isNotEmpty() }?.let {
                    "${context.getString(R.string.ch_avg_of, context.getString(R.string.rd_speed_chart))} " +
                        "${couiHistoryNumber(it.sumOf { p -> p.value!! } / it.size, 0)} km/h"
                },
                socRows.takeIf { it.isNotEmpty() }?.let {
                    "${context.getString(R.string.ch_avg_of, context.getString(R.string.rd_soc_chart))} " +
                        "${couiHistoryNumber(it.sumOf { p -> p.value!! } / it.size, 0)} %"
                },
            ).joinToString("  ·  ")
        }
        BasicComponent(
            title = readout.first,
            summary = readout.second,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

@Composable
private fun RideLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(" " + label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
private fun RideListCard(content: CardListGroupScope.() -> Unit) {
    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) { CardListGroup(content = content) }
}

/** 车速轴整齐上界：向上取整到 10，避免刻度出现 27.3 这种碎数。 */
private fun rideNiceSpeedTop(value: Double): Double = when {
    value <= 0.0 -> 1.0
    else -> ceil(value / 10.0) * 10.0
}

/**
 * 底图缩放级别：让轨迹包围盒落在 3×3 瓦片区域约 70% 内。
 * 经纬跨度换算到 Web Mercator 归一化空间取较大者，再反解 2^zoom。
 */
private fun rideTrackZoom(points: List<CouiTrackPoint>): Int {
    if (points.size < 2) return 17
    val minLon = points.minOf { it.longitude }; val maxLon = points.maxOf { it.longitude }
    val minLat = points.minOf { it.latitude }; val maxLat = points.maxOf { it.latitude }
    fun merc(lat: Double): Double {
        val rad = lat * PI / 180.0
        return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0
    }
    val spanX = (maxLon - minLon) / 360.0
    val spanY = abs(merc(maxLat) - merc(minLat))
    val span = max(max(spanX, spanY), 1e-9)
    val zoom = floor(log2(2.1 / span)).toInt()
    return zoom.coerceIn(12, 17)
}

/** 经度 → 瓦片 X 坐标（浮点，含小数），n = 2^zoom。 */
private fun rideTileX(longitude: Double, n: Int): Double = (longitude + 180.0) / 360.0 * n

/** 纬度 → 瓦片 Y 坐标（浮点，含小数），与 MapTiles/TileLoader 同一套 Web Mercator。 */
private fun rideTileY(latitude: Double, n: Int): Double {
    val rad = latitude * PI / 180.0
    return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n
}

/** 本页身份快照：换账号/车辆后丢弃迟到响应（和 CouiHistoryPage 同一口径）。 */
private fun rideDetailIdentity(state: CouiState): List<String> {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    return listOf(state.currentAccountId, state.account?.token.orEmpty(), state.account?.userid.orEmpty(), state.selectedVin,
        state.vehicle?.ownerAccountId.orEmpty(), owner?.token.orEmpty(), owner?.userid.orEmpty())
}

/**
 * 本段行程的电量采样（原版 ensureTripSoc）：本机 BatteryHistory 原始采样，
 * 时间窗按「行程起止 ± 10 分钟」取，短行程两端才不会缺采样。
 * 返回 null 表示本机读不到（没有车辆会话/记录不可用），空列表表示窗口内没有采样。
 */
private suspend fun rideDetailSocSpan(
    context: android.content.Context,
    state: CouiState,
    record: JSONObject,
    points: List<CouiTrackPoint>,
): List<CouiHistoryPoint>? = withContext(Dispatchers.IO) {
    val session = NativeStore.snapshot(context)
    val ready = session.vehicleReady() && session.vin == state.selectedVin &&
        session.accountId == state.currentAccountId && session.vehicleAccountId == state.vehicle?.ownerAccountId &&
        session.token == state.account?.token
    if (!ready) return@withContext null
    // 起止时间优先用接口给的本地墙钟；接口没给才退回轨迹首末点的毫秒时间戳。
    val clockStart = rideDetailClock(record.optString("startTime"))
    val clockEnd = rideDetailClock(record.optString("endTime"))
    val startMs = clockStart?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
        ?: points.firstOrNull { it.timeMs != null }?.timeMs
        ?: return@withContext null
    val endMs = clockEnd?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
        ?: points.lastOrNull { it.timeMs != null }?.timeMs
        ?: return@withContext null
    if (endMs <= startMs) return@withContext null
    val pad = 10 * 60_000L
    val report = runCatching { JSONObject(BatteryHistory.spanReport(context, session.vin, startMs - pad, endMs + pad)) }
        .getOrNull() ?: return@withContext null
    if (!report.optBoolean("ok", false)) return@withContext null
    val rows = report.optJSONArray("points") ?: return@withContext listOf()
    val samples = mutableListOf<Pair<Long, Double>>()
    for (index in 0 until minOf(rows.length(), 10000)) {
        val row = rows.optJSONObject(index) ?: continue
        val time = rideDetailNumber(row.opt("t"))?.takeIf { it > 0 }?.toLong() ?: continue
        val soc = rideDetailNumber(row.opt("soc"))?.takeIf { it in 0.0..100.0 } ?: continue
        samples += time to soc
    }
    if (!NativeStore.sameVehicle(context, session)) return@withContext null
    val ordered = samples.distinctBy { it.first }.sortedBy { it.first }
    // 原版 speedChart：区间内至少两条真实采样才画线；区间外前后各取一条真实采样把两端顶到边缘，
    // 但它们是「窗外读数」，只用于画线，不足以在中间伪造趋势。
    val inRange = ordered.filter { it.first in startMs..endMs }
    if (inRange.size < 2) return@withContext listOf()
    val before = ordered.lastOrNull { it.first < startMs }
    val after = ordered.firstOrNull { it.first > endMs }
    val drawn = buildList {
        if (before != null) add(before)
        addAll(inRange)
        if (after != null) add(after)
    }
    // 电量采样约 1 分钟一条，超过 10 分钟的空档按缺测画虚线，不硬连成实测。
    drawn.mapIndexed { index, (time, soc) ->
        val gap = index > 0 && time - drawn[index - 1].first > 10 * 60_000L
        CouiHistoryPoint(time, soc, gapBefore = gap)
    }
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

/** 原版 model.js parseTrajectory：`lng,lat,speed,ts,dist&...`，非法段跳过并标缺口。 */
private fun rideDetailTrack(text: String?): List<CouiTrackPoint> {
    if (text.isNullOrBlank()) return emptyList()
    val result = mutableListOf<CouiTrackPoint>()
    var skipped = false
    for (row in text.splitToSequence('&').take(20000)) {
        val fields = row.split(',')
        val longitude = fields.getOrNull(0)?.toDoubleOrNull()
        val latitude = fields.getOrNull(1)?.toDoubleOrNull()
        if (longitude == null || latitude == null || !longitude.isFinite() || !latitude.isFinite() ||
            longitude !in -180.0..180.0 || latitude !in -85.0..85.0) { skipped = true; continue }
        result += CouiTrackPoint(longitude, latitude, rideDetailMillis(fields.getOrNull(3)),
            rideDetailNumber(fields.getOrNull(2))?.takeIf { it >= 0 },
            rideDetailNumber(fields.getOrNull(4))?.takeIf { it >= 0 }, skipped)
        skipped = false
    }
    return result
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
