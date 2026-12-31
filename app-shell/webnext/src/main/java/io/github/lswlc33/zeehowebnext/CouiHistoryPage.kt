package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.EmptyStateSizeType
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardListGroupScope
import io.github.suqi8.coui.kmp.basic.Chip
import io.github.suqi8.coui.kmp.basic.ExpandableGroupContent
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.TabRowWithContour
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.Tooltip
import io.github.suqi8.coui.kmp.basic.TooltipBox
import io.github.suqi8.coui.kmp.basic.TooltipMode
import io.github.suqi8.coui.kmp.basic.rememberTooltipState
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.icon.extended.ChevronBackward
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

private data class HistoryMetric(val key: String, val title: Int, val unit: Int)
private val batteryHistoryMetrics = listOf(
    HistoryMetric("soc", R.string.ch_soc, R.string.ch_percent),
    HistoryMetric("v", R.string.ch_voltage, R.string.ch_volts),
    HistoryMetric("a", R.string.ch_current, R.string.ch_amps),
    HistoryMetric("w", R.string.ch_power, R.string.ch_watts),
)
private data class HistoryLoad(
    val battery: JSONObject = JSONObject(),
    val charge: JSONObject = JSONObject(),
    val month: JSONObject = JSONObject(),
    val trips: List<JSONObject> = emptyList(),
    val tires: JSONObject = JSONObject(),
    /** 前后轮实时读数（tire_monitor.realTimeData）：label → (胎压, 胎温)。 */
    val tireNow: List<Triple<Int, Double?, Double?>> = emptyList(),
    val errors: List<String> = emptyList(),
)

/** 只新增读取/可视化，不修改历史、账号库、原生采样策略或服务。 */
@Composable
fun CouiHistoryPage(
    id: String,
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    rideDate: String? = null,
    onOpenRideDay: (String) -> Unit = {},
    onOpenRideTrip: (String, String) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    val identity = historyIdentity(state)
    val displayScale = rememberCouiBatteryScale(state)
    var range by remember(id, identity) { mutableStateOf("24h") }
    var metricId by remember(id, identity) { mutableStateOf("soc") }
    var selectedSession by remember(id, identity) { mutableStateOf("") }
    var refresh by remember(id, identity) { mutableIntStateOf(0) }
    var data by remember(id, identity) { mutableStateOf(HistoryLoad()) }
    var loading by remember(id, identity) { mutableStateOf(false) }
    var loadFailed by remember(id, identity) { mutableStateOf(false) }
    // 前台静默刷新完成（updatedAt 变化）时本页跟着重读；离开页面时效果随组合销毁自动暂停。
    LaunchedEffect(state.updatedAt) {
        if (state.updatedAt > 0 && !loading && id != "ride") refresh++
    }
    val metric = batteryHistoryMetrics.firstOrNull { it.key == metricId } ?: batteryHistoryMetrics.first()

    // ---- 骑行记录（原版 public/js/app/ride.js）：月 / 近一年 两个 tab + 点某天进日视图 ----
    // 原版是「按月」「近一年」两个独立视图，各自缓存；月度汇总优先用 analyse 的字段，
    // 没有 analyse 才按逐日累加兜底（见 model.js rideRecords）。
    val rideDay = remember(rideDate) { rideDate?.let(::historyDay) }
    var rideView by rememberSaveable(id, identity) { mutableStateOf("month") }
    var rideMonth by rememberSaveable(id, identity, rideDay) {
        mutableStateOf((rideDay ?: LocalDate.now()).toString().take(7).replace('-', '.'))
    }
    var rideShowZero by rememberSaveable(id, identity) { mutableStateOf(false) }
    var rideRefresh by remember(id, identity) { mutableIntStateOf(0) }
    var rideMonthData by remember(id, identity) { mutableStateOf(RideMonthData()) }
    var rideMonthReady by remember(id, identity) { mutableStateOf(false) }
    var rideMonthLoading by remember(id, identity) { mutableStateOf(false) }
    var rideMonthError by remember(id, identity) { mutableStateOf("") }
    var rideYearData by remember(id, identity) { mutableStateOf(RideYearData()) }
    var rideYearReady by remember(id, identity) { mutableStateOf(false) }
    var rideYearLoading by remember(id, identity) { mutableStateOf(false) }
    // 原版 ensureYear：partial=true 表示有月份取不到，整年统计沿用上次结果。
    var rideYearOk by remember(id, identity) { mutableStateOf(false) }
    var rideYearError by remember(id, identity) { mutableStateOf("") }
    var rideTrips by remember(id, identity, rideDay) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var rideTripsReady by remember(id, identity, rideDay) { mutableStateOf(false) }
    var rideTripsLoading by remember(id, identity, rideDay) { mutableStateOf(false) }
    var rideTripsFailed by remember(id, identity, rideDay) { mutableStateOf(false) }
    var rideTripsRefresh by remember(id, identity, rideDay) { mutableIntStateOf(0) }
    var rideTripEnergy by remember(id, identity, rideDay, rideTrips) { mutableStateOf<Map<String, Double>>(emptyMap()) }
    // 已取过数据的那一次「月份 + 刷新计数」：切 tab 回来不该再打一遍接口（原版两个视图各自缓存）。
    var rideMonthLoaded by remember(id, identity) { mutableStateOf("") }
    var rideMonthRefreshed by remember(id, identity) { mutableIntStateOf(-1) }
    var rideYearRefreshed by remember(id, identity) { mutableIntStateOf(-1) }
    LaunchedEffect(id, identity, range, refresh) {
        if (state.vehicle == null) return@LaunchedEffect
        loading = true
        loadFailed = false
        try {
            val result = when (id) {
                "battery_history" -> withContext(Dispatchers.IO) {
                    val session = NativeStore.snapshot(context)
                    if (!historySessionMatches(session, state)) throw IllegalStateException("stale")
                    val report = JSONObject(BatteryHistory.report(context, session.vin, range))
                    if (!NativeStore.sameVehicle(context, session)) throw IllegalStateException("stale")
                    HistoryLoad(battery = report)
                }
                "charge" -> withContext(Dispatchers.IO) {
                    val session = NativeStore.snapshot(context)
                    if (!historySessionMatches(session, state)) throw IllegalStateException("stale")
                    val report = JSONObject(ChargeLog.historySnapshot(context, session))
                    if (report.has("ok") && !report.optBoolean("ok", false)) throw IllegalStateException("history_unreadable")
                    if (!NativeStore.sameVehicle(context, session)) throw IllegalStateException("stale")
                    HistoryLoad(charge = report)
                }
                // 骑行记录的三层各有自己的取数（原版 ensureMonth / ensureYear / renderRideDay 的
                // ride_track 段），所以这条总开关对 ride 不再发请求；见下面的 ride 专用 LaunchedEffect。
                "ride" -> HistoryLoad()
                "tire" -> {
                    // 统计曲线 + 实时读数两次请求：前者画趋势，后者给「现在多少」。
                    val reply = repository.call(if (range == "7d") "tire_stats_7d" else "tire_stats_24h")
                    val now = repository.call("tire_monitor")
                    val readings = now.obj().optJSONArray("realTimeData")?.couiObjects().orEmpty()
                        // 原版顺序固定前轮在前（sensorPosition 1），后轮在后（2）。
                        .sortedBy { historyNumber(it.opt("sensorPosition"))?.toInt() ?: 99 }
                        .mapNotNull { row ->
                            val pos = historyNumber(row.opt("sensorPosition"))?.toInt() ?: return@mapNotNull null
                            val label = when (pos) { 1 -> R.string.ch_front; 2 -> R.string.ch_rear; else -> R.string.ch_sensor }
                            Triple(label, historyNumber(row.opt("tirePressure")), historyNumber(row.opt("tireTemp")))
                        }
                    HistoryLoad(tires = if (reply.ok) reply.obj() else JSONObject(),
                        tireNow = readings,
                        errors = listOf(reply, now).filter { !it.ok }.map { it.message.ifBlank { it.code } })
                }
                else -> HistoryLoad()
            }
            if (historyIdentity(repository.state.value) == identity) data = result
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (historyIdentity(repository.state.value) == identity) loadFailed = true }
        finally { loading = false }
    }

    val sessions = remember(data.charge) { hydratedSessions(data.charge) }
    val session = sessions.firstOrNull { sessionKey(it) == selectedSession } ?: sessions.firstOrNull()

    // ---- 骑行记录取数（拆成三条独立效果，对齐原版三处加载） ----
    // 月：ride_month + analyse 两个请求一起发，analyse 失败只提示「部分分析取不到」，不算整月失败。
    LaunchedEffect(id, identity, rideMonth, rideView, rideRefresh) {
        if (id != "ride" || rideView != "month" || state.vehicle == null) return@LaunchedEffect
        val requestedMonth = rideMonth
        val requestedRefresh = rideRefresh
        if (rideMonthLoaded == requestedMonth && rideMonthRefreshed == requestedRefresh) return@LaunchedEffect
        rideMonthLoading = true
        rideMonthError = ""
        try {
            // resolve 里 month_dot / month_dash 都由 "month" 兜底，只传一个就够，
            // 少传反而会让 month_dash 退回「今天所在的月」。
            val values = mapOf("month" to requestedMonth)
            val (record, analyse) = coroutineScope {
                val a = async { repository.call("ride_month", values) }
                val b = async { repository.call("analyse", values) }
                a.await() to b.await()
            }
            if (historyIdentity(repository.state.value) != identity) return@LaunchedEffect
            if (!record.ok) {
                rideMonthReady = true
                rideMonthError = record.message.ifBlank { record.code }
                    .ifBlank { context.getString(R.string.ch_ride_read_failed) }
            } else {
                rideMonthData = rideMonthModel(record.obj(), if (analyse.ok) analyse.obj() else null)
                rideMonthReady = true
                // 原版：analyse 取不到不算整月失败，只提示「部分分析暂时取不到」。
                if (!analyse.ok) rideMonthError = context.getString(R.string.ch_ride_analyse_partial)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (historyIdentity(repository.state.value) == identity) {
                rideMonthReady = true
                rideMonthError = context.getString(R.string.ch_ride_read_failed)
            }
        } finally {
            rideMonthLoading = false
        }
        // 取消不算取过；正常成功或失败才记录本次请求，失败靠「重试」再推一次计数。
        if (historyIdentity(repository.state.value) == identity) {
            rideMonthLoaded = requestedMonth
            rideMonthRefreshed = requestedRefresh
        }
    }
    // 年：最近 365 天可能跨 13 个月，逐月并发取 ride_month，再按日期收进连续 365 天里。
    LaunchedEffect(id, identity, rideView, rideRefresh) {
        if (id != "ride" || rideView != "year" || state.vehicle == null) return@LaunchedEffect
        val requestedRefresh = rideRefresh
        if (rideYearRefreshed == requestedRefresh) return@LaunchedEffect
        rideYearLoading = true
        rideYearError = ""
        try {
            val range = rideYearRange()
            val replies = coroutineScope { range.months.map { month ->
                async { repository.call("ride_month", mapOf("month" to month)) }
            }.awaitAll() }
            if (historyIdentity(repository.state.value) != identity) return@LaunchedEffect
            if (replies.any { !it.ok || it.obj().optJSONArray("rideRecordList") == null }) {
                // 原版：任一月取不到就整年不更新，只提示。保留上次的按天数据，不拿半年的数冒充全年。
                rideYearReady = true
                rideYearError = context.getString(R.string.ch_ride_year_partial)
            } else {
                rideYearData = rideYearModel(replies.map { it.obj() }, range)
                rideYearOk = true
                rideYearReady = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (historyIdentity(repository.state.value) == identity) {
                rideYearReady = true
                rideYearError = context.getString(R.string.ch_ride_year_partial)
            }
        } finally {
            rideYearLoading = false
        }
        if (historyIdentity(repository.state.value) == identity) {
            rideYearRefreshed = requestedRefresh
        }
    }
    // 日：分段行程一天一次；重进当天也要重取（今天的行程段随时会多出来），失败保留旧列表。
    LaunchedEffect(id, identity, rideDay, rideTripsRefresh) {
        val target = rideDay ?: return@LaunchedEffect
        if (id != "ride" || state.vehicle == null) return@LaunchedEffect
        rideTripsLoading = true
        rideTripsFailed = false
        try {
            // ride_track 的 startDateTime 用 {date_dash}、startTime 用 {month_dash}；
            // 不显式给月份时 month_dash 会退回「今天所在的月」，翻老月份时就会取错区间。
            val values = mapOf("date_dash" to target.toString(), "month" to rideMonth, "page" to "1", "pageSize" to "20")
            val reply = repository.call("ride_track", values)
            if (historyIdentity(repository.state.value) != identity) return@LaunchedEffect
            if (reply.ok) rideTrips = rideTrackTrips(reply.data) else rideTripsFailed = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (historyIdentity(repository.state.value) == identity) rideTripsFailed = true
        } finally {
            rideTripsLoading = false
            rideTripsReady = true
        }
    }

    // 列表先呈现，随后在 IO 线程批量读取当天的本机电量；没有可信采样就不补电耗。
    LaunchedEffect(id, identity, rideDay, rideTrips, rideTripsRefresh, state.updatedAt) {
        rideTripEnergy = emptyMap()
        if (id != "ride" || rideDay == null || rideTrips.isEmpty()) return@LaunchedEffect
        try {
            val energy = rideDayTripEnergy(context, state, rideTrips)
            if (historyIdentity(repository.state.value) == identity) rideTripEnergy = energy
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 本机历史暂不可用是未知，不把缺测写成 0% 或显示失败占位。
        }
    }

    // 日视图当天行（月数据里按日期查）：同时供标题与内容分支使用，避免重复计算。
    val rideDayRow = rideDay?.let { picked -> rideMonthData.rows.firstOrNull { historyDay(it.date) == picked } }
    val title = when {
        // 日视图把当天日期放进顶栏标题，省掉页面内那条自绘「返回 + 刷新」头；返回交给顶栏 onBack。
        rideDayRow != null -> "${rideDayRow.mmdd} ${rideDayRow.wd}"
        rideDay != null -> DateTimeFormatter.ofPattern("MM.dd EEE").format(rideDay)
        id == "charge" -> stringResource(R.string.ch_charge_title)
        id == "ride" -> stringResource(R.string.ch_ride_title)
        id == "tire" -> stringResource(R.string.ch_tire_title)
        else -> stringResource(R.string.ch_battery_title)
    }
    // 顶栏刷新：骑行页刷新当前这一层（日视图刷当天行程、月/年刷新对应视图），其余页走通用刷新。
    val triggerRefresh: () -> Unit = {
        when (id) {
            "ride" -> {
                rideRefresh++
                if (rideDay != null) rideTripsRefresh++
            }
            else -> refresh++
        }
    }
    val (pullBusy, onPullRefresh) = rememberCouiPullRefresh(
        loading || rideMonthLoading || rideYearLoading || rideTripsLoading, triggerRefresh,
    )
    // Destination-scoped state starts a new day/month at the top without resetting on refresh.
    val listState = remember(id, identity, state.demo, rideDate, rideView, rideMonth) { LazyListState() }
    CouiPage(
        title = title,
        listState = listState,
        modifier = modifier,
        onBack = onBack,
        actions = {
            // 刷新统一放顶栏（用户要求取消按钮式刷新）；整页同时支持下拉刷新。
            IconButton(onClick = triggerRefresh, enabled = !pullBusy) {
                Icon(COUIIcons.Refresh, stringResource(R.string.ch_refresh))
            }
        },
        refreshing = pullBusy,
        onRefresh = onPullRefresh,
    ) {
        // 骑行记录自己带状态行（加载/失败/重试都在各视图里），不再叠一张「刷新本机记录」卡，
        // 原版 ride sheet 顶部就是「按月/近一年」两个 tab，没有这层。
        // 加载中不再画「正在读取真实记录」占位行：下拉/顶栏刷新已经有动画（用户要求移除）。
        // 状态卡只在真有事可说（缺车辆、失败、接口错误、存储降级）时出现，否则整块不渲染。
        val statusReport = if (id == "charge") data.charge else data.battery
        val showStatus = id != "ride" && !loading && (
            state.vehicle == null || loadFailed || data.errors.isNotEmpty() ||
                (id in setOf("battery_history", "charge") &&
                    ((statusReport.has("ok") && !statusReport.optBoolean("ok")) ||
                        statusReport.has("degraded") || (historyNumber(statusReport.opt("archived")) ?: 0.0) > 0))
            )
        if (showStatus) item(key = "read_status") {
            HistoryCard {
                if (state.vehicle == null) item { BasicComponent(summary = stringResource(R.string.ch_need_vehicle)) }
                if (loadFailed) item { BasicComponent(summary = stringResource(R.string.ch_read_failed)) }
                data.errors.forEachIndexed { index, error -> item(key = "error$index") {
                    BasicComponent(title = stringResource(R.string.ch_request_error), summary = error.ifBlank { stringResource(R.string.ch_read_failed) })
                } }
                if (id == "battery_history" || id == "charge") {
                    val report = if (id == "charge") data.charge else data.battery
                    if (report.has("ok") && !report.optBoolean("ok")) item { BasicComponent(title = stringResource(R.string.ch_read_failed), summary = report.optString("error")) }
                    if (report.has("degraded") || historyNumber(report.opt("archived"))?.let { it > 0 } == true) item {
                        BasicComponent(summary = stringResource(R.string.ch_storage_warning))
                    }
                }
            }
        }
        if (id == "battery_history" || id == "tire") item(key = "ranges") {
            PreferenceCategory(title = stringResource(R.string.ch_range))
            // 区间选择与同页指标选择统一用 COUI 的 ChipTabRow，替代普通行 + selected 的伪单选。
            val ranges = if (id == "tire") listOf("24h" to R.string.ch_range_day, "7d" to R.string.ch_range_week)
                else listOf("24h" to R.string.ch_range_day, "3d" to R.string.ch_range_three, "7d" to R.string.ch_range_week, "30d" to R.string.ch_range_month)
            io.github.suqi8.coui.kmp.basic.ChipTabRow(
                tabs = ranges.map { stringResource(it.second) },
                selectedTabIndex = ranges.indexOfFirst { it.first == range }.coerceAtLeast(0),
                onTabSelected = { range = ranges[it].first },
                modifier = Modifier.padding(bottom = if (loading) 6.dp else 16.dp),
            )
            // 换区间（尤其 7 天/30 天）要查很久：加载中立刻给一条细进度条，
            // 否则点完 chips 像是没反应（用户反馈）。
            if (loading) LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp).height(3.dp),
                progress = null,
            )
        }
        // 首次加载还没数据时用空状态占位（用户要求）：避免只剩工具栏看着像坏了，成功后整块替换。
        val awaitingFirstLoad = loading && when (id) {
            "tire" -> data.tires.length() == 0
            "battery_history" -> data.battery.length() == 0
            "charge" -> data.charge.length() == 0
            else -> false
        }
        if (awaitingFirstLoad) item(key = "loading_placeholder") {
            EmptyState(
                title = stringResource(R.string.ch_loading_placeholder),
                sizeType = EmptyStateSizeType.Medium,
                modifier = Modifier.fillMaxWidth().height(320.dp).padding(horizontal = 16.dp),
            )
        }
        if (!awaitingFirstLoad) when (id) {
            "battery_history" -> {
                item(key = "battery_summary") {
                    val summary = data.battery.optJSONObject("summary")
                    // 原版电池详情固定四格：最高电量 / 最低电量 / 充电量 / 充电时长。
                    // 字段来自本机 BatteryHistory 摘要（socMax / socMin / chargeKwh / chargeMin）。
                    HistoryStatGrid(
                        cells = listOf(
                            Triple(stringResource(R.string.ch_soc_max), historyNumber(summary?.opt("socMax"))?.let { couiHistoryNumber(it) } ?: "—", "%"),
                            Triple(stringResource(R.string.ch_soc_min), historyNumber(summary?.opt("socMin"))?.let { couiHistoryNumber(it) } ?: "—", "%"),
                            Triple(stringResource(R.string.ch_measured_energy), historyNumber(summary?.opt("chargeKwh"))?.let { couiHistoryNumber(it * displayScale, 2) } ?: "—", "kWh"),
                            Triple(stringResource(R.string.ch_charge_duration), historyNumber(summary?.opt("chargeMin"))?.let { homeDuration(it) } ?: "—", ""),
                        ),
                    )
                    val sampleCount = historyNumber(summary?.opt("sampleCount"))
                    if (sampleCount != null || historyNumber(summary?.opt("coverage")) != null) {
                        HistoryCard {
                            if (sampleCount != null) item { BasicComponent(title = stringResource(R.string.ch_sample_count), summary = couiHistoryNumber(sampleCount, 0)) }
                            historyNumber(summary?.opt("coverage"))?.let { coverage -> item {
                                BasicComponent(title = stringResource(R.string.ch_coverage), summary = stringResource(R.string.ch_value_unit, couiHistoryNumber(coverage * 100), stringResource(R.string.ch_percent)))
                            } }
                        }
                    }
                }
                item(key = "metrics") { HistoryMetricSelector(metricId) { metricId = it } }
                item(key = "battery_chart") {
                    val points = remember(data.battery, metricId, displayScale) { batteryPoints(data.battery.optJSONArray("points"), metricId, bucketed = true).map { it.copy(value = batteryDisplayValue(it.value, metricId, displayScale)) } }
                    HistoryChartCard {
                        CouiHistoryChart(title = stringResource(metric.title), unit = stringResource(metric.unit), points = points,
                            fixedMin = if (metricId == "soc") 0.0 else null, fixedMax = if (metricId == "soc") 100.0 else null)
                    }
                }
            }
            "charge" -> {
                // 原版充电页顶部先给汇总：段数 / 总充电量 / 总时长 / 最近一次。
                item(key = "charge_summary") {
                    val all = data.charge.optJSONArray("sessions")?.couiObjects().orEmpty()
                    val totalKwh = all.sumOf { historyNumber(it.opt("kwh")) ?: 0.0 } * displayScale
                    val totalMin = all.sumOf { chargeDurationMinutes(it) ?: 0.0 }
                    val lastAt = all.maxByOrNull { historyMilliseconds(it.opt("to")) ?: 0L }?.let { historyMilliseconds(it.opt("to")) }
                    HistoryStatGrid(
                        cells = listOf(
                            Triple(stringResource(R.string.ch_charge_sessions), all.size.toString(), ""),
                            Triple(stringResource(R.string.ch_measured_energy), couiHistoryNumber(totalKwh, 2), "kWh"),
                            Triple(stringResource(R.string.ch_charge_duration), if (totalMin > 0) homeDuration(totalMin) else "—", ""),
                            Triple(stringResource(R.string.ch_last_charge_at), lastAt?.let { couiHistoryTime(it) } ?: "—", ""),
                        ),
                    )
                }
                item(key = "charge_list") {
                    PreferenceCategory(title = stringResource(R.string.ch_sessions))
                    HistoryCard {
                        item { BasicComponent(summary = stringResource(R.string.ch_charge_notice)) }
                        if (sessions.isEmpty()) item { BasicComponent(summary = stringResource(R.string.ch_no_sessions)) }
                        sessions.forEachIndexed { index, record -> item(key = "session$index") {
                            val start = historyMilliseconds(record.opt("from"))
                            val end = historyMilliseconds(record.opt("to"))
                            ArrowPreference(title = if (start == null) stringResource(R.string.ch_session_number, index + 1) else couiHistoryTime(start),
                                summary = if (record.optBoolean("ended", true)) end?.let { couiHistoryTime(it) } ?: stringResource(R.string.ch_no_value) else stringResource(R.string.ch_session_open),
                                selected = record === session,
                                onClick = { selectedSession = sessionKey(record) })
                        } }
                    }
                }
                if (session != null) {
                    item(key = "charge_metric") { HistoryMetricSelector(metricId) { metricId = it } }
                    item(key = "charge_chart") {
                        val points = remember(session, metricId, displayScale) { batteryPoints(session.optJSONArray("pts"), metricId, bucketed = false).map { it.copy(value = batteryDisplayValue(it.value, metricId, displayScale)) } }
                        HistoryChartCard {
                            if (session.optBoolean("truncated")) BasicComponent(summary = stringResource(R.string.ch_truncated))
                            CouiHistoryChart(title = stringResource(metric.title), unit = stringResource(metric.unit), points = points,
                                maxGapMs = BatteryReading.MAX_GAP_MS,
                                fixedMin = if (metricId == "soc") 0.0 else null, fixedMax = if (metricId == "soc") 100.0 else null)
                        }
                    }
                }
            }
            "ride" -> {
                // 原版骑行记录的三个视图（public/js/app/ride.js）：顶部「按月 / 近一年」两个 tab，
                // 月视图点「每日记录」的某一行下钻到日视图（RIDE.day），点行程段再进单次详情页。
                // 日视图是月视图之上的一层：先画日视图的返回行，不再是原来的日期输入框。
                val currentMonth = LocalDate.now().toString().take(7).replace('-', '.')
                val monthModel = rideMonthData
                // 复用顶部算好的当天行（同一份月数据），标题也用它。
                val dayRow = rideDayRow
                val dayView = rideDay != null
                if (!dayView) {
                    item(key = "ride_toolbar") {
                        RideToolbar(
                            view = rideView,
                            month = rideMonth,
                            currentMonth = currentMonth,
                            showMonthBar = rideView == "month",
                            onView = { rideView = it },
                            onMonth = { rideMonth = it },
                            onRefresh = { rideRefresh++ },
                        )
                    }
                }
                if (state.vehicle == null) {
                    item(key = "ride_need_vehicle") {
                        RideStateCard(stringResource(R.string.ch_need_vehicle))
                    }
                } else if (rideDay != null) {
                    // ---------------- 日视图（原版 renderRideDay） ----------------
                    // 不再画页面内的「返回 + 刷新」头：日期已进顶栏标题，返回与刷新统一走顶栏。
                    item(key = "ride_day_primary") {
                        val share = if (dayRow != null && monthModel.ok && monthModel.mile > 0)
                            kotlin.math.round(dayRow.mile / monthModel.mile * 100).toInt() else null
                        // 未完成/失败的空列表仍是未知；明确的零里程日才显示 0 段。
                        val segments = if (dayRow != null && dayRow.mile <= 0) 0
                            else if (rideTripsReady && (!rideTripsFailed || rideTrips.isNotEmpty())) rideTrips.size else null
                        val carbon = remember(rideTrips) { rideCarbon(rideTrips) }
                        RideDaySummaryCard(dayRow, segments, share, carbon)
                    }
                    item(key = "ride_day_trips_head") { RideSectionTitle(stringResource(R.string.ch_ride_trips)) }
                    item(key = "ride_day_trips") {
                        RideTripsBlock(
                            noRide = dayRow?.mile == 0.0,
                            trips = rideTrips,
                            energyByTrip = rideTripEnergy,
                            ready = rideTripsReady,
                            failed = rideTripsFailed,
                            loading = rideTripsLoading,
                            onRetry = { rideTripsRefresh++ },
                            onOpen = { trip -> onOpenRideTrip(rideDay.toString(), tripKey(trip)) },
                        )
                    }
                    // 「小时分布」折叠（原版 rideFold）：24 格，一格一小时。
                    item(key = "ride_day_hours") {
                        var open by rememberSaveable(rideDay) { mutableStateOf(false) }
                        val buckets = remember(rideTrips) { rideHourBuckets(rideTrips) }
                        RideFold(title = stringResource(R.string.ch_hour_split), open = open, onToggle = { open = !open }) {
                            val hint = when {
                                dayRow?.mile == 0.0 && rideTrips.isEmpty() -> stringResource(R.string.ch_ride_no_ride_day)
                                rideTrips.isNotEmpty() -> null
                                rideTripsFailed -> stringResource(R.string.ch_ride_hour_failed)
                                rideTripsReady -> stringResource(R.string.ch_ride_hour_empty)
                                else -> stringResource(R.string.ch_ride_hour_pending)
                            }
                            // 折叠内容已经在卡里，这里只放一行文字，不再套一层带外边距的状态卡。
                            if (hint != null) Text(hint, style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                            else RideHourGrid(buckets)
                        }
                    }
                    // 占本月与碳贡献已移入摘要；更多统计只保留驾驶行为。
                    if (dayRow != null) item(key = "ride_day_more") {
                        var open by rememberSaveable(rideDay) { mutableStateOf(false) }
                        RideFold(title = stringResource(R.string.ch_more_stats), open = open, onToggle = { open = !open }) {
                            RideMoreStats(row = dayRow)
                        }
                    }
                } else if (rideView == "year") {
                    // ---------------- 年视图（原版 renderRideYear） ----------------
                    if (!rideYearReady) {
                        item(key = "ride_year_loading") { RideStateCard(stringResource(R.string.ch_ride_loading_year)) }
                    } else if (!rideYearOk) {
                        item(key = "ride_year_failed") {
                            RideStateCard(stringResource(R.string.ch_ride_year_failed), warning = true,
                                onRetry = { rideRefresh++ })
                        }
                    } else {
                        if (rideYearError.isNotBlank()) item(key = "ride_year_warning") {
                            RideStateCard(stringResource(R.string.ch_ride_warning_keep, rideYearError),
                                warning = true, onRetry = { rideRefresh++ })
                        }
                        if (rideYearLoading) item(key = "ride_year_updating") {
                            Text(stringResource(R.string.ch_ride_updating), style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelTertiary,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp))
                        }
                        item(key = "ride_year_hero") { RideYearHeroCard(rideYearData) }
                        item(key = "ride_year_heat") { RideYearHeatCard(rideYearData) }
                        item(key = "ride_year_bars") {
                            RideYearBarsCard(rideYearData.per) { pickedMonth ->
                                rideMonth = pickedMonth; rideView = "month"
                            }
                        }
                    }
                } else {
                    // ---------------- 月视图（原版 renderRideSheet） ----------------
                    if (!rideMonthReady) {
                        item(key = "ride_month_loading") { RideStateCard(stringResource(R.string.ch_ride_loading_month)) }
                    } else {
                        if (rideMonthLoading) item(key = "ride_month_updating") {
                            Text(stringResource(R.string.ch_ride_updating), style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelTertiary,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp))
                        }
                        if (!monthModel.ok) {
                            item(key = "ride_month_failed") {
                                RideStateCard(
                                    stringResource(R.string.ch_ride_load_failed,
                                        rideMonthError.ifBlank { stringResource(R.string.ch_ride_read_failed) }),
                                    warning = true, onRetry = { rideRefresh++ },
                                )
                            }
                        } else {
                            // 原版：analyse 取不到时只提示「部分分析暂时取不到」，数据保留上一份。
                            if (rideMonthError.isNotBlank()) item(key = "ride_month_warning") {
                                RideStateCard(stringResource(R.string.ch_ride_warning_keep, rideMonthError),
                                    warning = true, onRetry = { rideRefresh++ })
                            }
                            item(key = "ride_month_summary") { RideMonthSummaryCard(monthModel, rideMonth) }
                            item(key = "ride_month_days") {
                                RideDailySection(
                                    model = monthModel,
                                    showZero = rideShowZero,
                                    onToggle = { rideShowZero = !rideShowZero },
                                    onOpen = { picked -> historyDay(picked)?.let { onOpenRideDay(it.toString()) } },
                                )
                            }
                        }
                    }
                }
            }
            "tire" -> {
                // 原版 wheelPanel 顶部先给「这条轮现在多少」：当前胎压（带档位色）+ 胎温，
                // 曲线只看趋势。数据来自 tire_monitor 的 realTimeData（sensorPosition 1=前 2=后）。
                // 用户要求：移除「当前读数」卡与「胎压历史使用云端真实序列…」说明卡。
                // 每条轮的数据时间改为写在各自图表标题下方（随该轮采样，不是页面刷新时间）。
                val wheels = data.tires.optJSONArray("data")
                if (wheels == null || wheels.length() == 0) item(key = "tire_empty") { HistoryCard { item { BasicComponent(summary = stringResource(R.string.ch_no_samples)) } } }
                for (index in 0 until minOf(wheels?.length() ?: 0, 4)) {
                    val wheel = wheels?.optJSONObject(index) ?: continue
                    val wheelLabel = when (historyNumber(wheel.opt("sensorPosition"))?.toInt()) {
                        1 -> R.string.ch_front
                        2 -> R.string.ch_rear
                        else -> R.string.ch_sensor
                    }
                    // 胎压与胎温画在同一张图（用户要求不要拆成两张）：压力为主序列用左轴，
                    // 温度作第二序列用独立缩放，标题里同时标出两个单位。
                    item(key = "wheel${index}_combined") {
                        val pressureStat = wheel.optJSONObject("tirePressureStat")
                        val tempStat = wheel.optJSONObject("tireTempStat")
                        val pressurePoints = remember(pressureStat) { tirePoints(pressureStat?.optJSONArray("list")) }
                        val tempPoints = remember(tempStat) { tirePoints(tempStat?.optJSONArray("list")) }
                        HistoryChartCard {
                            CouiHistoryChart(
                                title = stringResource(R.string.ch_wheel_metric, stringResource(wheelLabel), stringResource(R.string.ch_tire_pressure)),
                                unit = stringResource(R.string.ch_bar),
                                points = pressurePoints,
                                maxGapMs = 15 * 60_000L,
                                // 胎压量程固定 0~3 bar（用户指定）。
                                fixedMin = 0.0,
                                fixedMax = 3.0,
                                second = tempPoints.takeIf { it.isNotEmpty() },
                                secondUnit = stringResource(R.string.ch_celsius),
                                // 读数块要写「平均胎压 / 平均胎温」，两项名字都要传进去。
                                label = stringResource(R.string.ch_tire_pressure),
                                secondLabel = stringResource(R.string.ch_temperature),
                                // 最后更新时间取该轮采样里最新那条（前轮/后轮各自一个）。
                                subtitle = listOfNotNull(
                                    pressurePoints.maxOfOrNull { it.timeMs },
                                    tempPoints.maxOfOrNull { it.timeMs },
                                ).maxOrNull()?.let {
                                    stringResource(R.string.ch_last_update_at, couiHistoryTime(it, short = true))
                                }.orEmpty(),
                            )
                        }
                    }
                }
            }
            else -> item(key = "unsupported") { HistoryCard { item { BasicComponent(summary = stringResource(R.string.ch_no_samples)) } } }
        }
    }
}

@Composable
private fun HistoryCard(content: CardListGroupScope.() -> Unit) {
    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup(content = content) }
}

@Composable
private fun HistoryChartCard(content: @Composable () -> Unit) {
    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { content() }
}

@Composable
private fun HistoryMetricSelector(selected: String, onSelect: (String) -> Unit) {
    PreferenceCategory(title = stringResource(R.string.ch_metric))
    io.github.suqi8.coui.kmp.basic.ChipTabRow(
        tabs = batteryHistoryMetrics.map { stringResource(it.title) },
        selectedTabIndex = batteryHistoryMetrics.indexOfFirst { it.key == selected }.coerceAtLeast(0),
        onTabSelected = { onSelect(batteryHistoryMetrics[it].key) },
        modifier = Modifier.padding(bottom = 16.dp),
    )
}

/** One local-history read per day, cancelled with the page and bound to the captured account/owner/VIN. */
private suspend fun rideDayTripEnergy(
    context: android.content.Context,
    state: CouiState,
    trips: List<JSONObject>,
): Map<String, Double> = withContext(Dispatchers.IO) {
    val session = NativeStore.snapshot(context)
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    val ready = session.vehicleReady() && session.vin == state.selectedVin &&
        session.accountId == state.currentAccountId && session.token == state.account?.token && session.uid == state.account?.userid &&
        session.vehicleAccountId == state.vehicle?.ownerAccountId && session.vehicleToken == owner?.token && session.vehicleUid == owner?.userid
    if (!ready || !NativeStore.sameVehicle(context, session)) return@withContext emptyMap()
    val bounds = trips.take(200).mapNotNull { trip ->
        currentCoroutineContext().ensureActive()
        CouiRideEnergyPolicy.bounds(rideText(trip, "startTime"), rideText(trip, "endTime"), rideText(trip, "trajectory"))
            ?.let { tripKey(trip) to it }
    }.toMap()
    val from = bounds.values.minOfOrNull { it.first } ?: return@withContext emptyMap()
    val to = bounds.values.maxOfOrNull { it.last } ?: return@withContext emptyMap()
    if (to - from > 31 * 24 * 60 * 60_000L) return@withContext emptyMap()
    val report = JSONObject(BatteryHistory.spanReport(context, session.vin, from, to))
    if (!report.optBoolean("ok", false) || report.optBoolean("truncated", false)) return@withContext emptyMap()
    val rows = report.optJSONArray("points") ?: return@withContext emptyMap()
    if (rows.length() > 10_000) return@withContext emptyMap()
    val samples = mutableListOf<CouiHistoryPoint>()
    var gapBefore = false
    for (index in 0 until rows.length()) {
        currentCoroutineContext().ensureActive()
        val row = rows.optJSONObject(index)
        val time = CouiRideEnergyPolicy.millis(row?.opt("t"))
        if (time == null) { gapBefore = true; continue }
        // A charging state is a known break even when raw SOC stays flat or decreases.
        val charging = historyNumber(row?.opt("state")) == 1.0
        val soc = historyNumber(row?.opt("soc"))?.takeIf { it in 0.0..100.0 && !charging }
        if (time in from..to) samples += CouiHistoryPoint(time, soc, gapBefore = gapBefore || charging)
        gapBefore = false
    }
    if (!NativeStore.sameVehicle(context, session)) return@withContext emptyMap()
    bounds.mapNotNull { (key, trip) ->
        currentCoroutineContext().ensureActive()
        CouiRideEnergyPolicy.used(samples, trip)?.let { key to it }
    }.toMap()
}

private fun historyIdentity(state: CouiState): List<String> {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    return listOf(state.demo.toString(), state.accountEpoch.toString(), state.vehicleEpoch.toString(), state.currentAccountId, state.account?.token.orEmpty(), state.account?.userid.orEmpty(), state.selectedVin,
        state.vehicle?.ownerAccountId.orEmpty(), owner?.token.orEmpty(), owner?.userid.orEmpty())
}

private fun historySessionMatches(session: NativeStore.Session, state: CouiState): Boolean =
    session.vehicleReady() && session.vin == state.selectedVin && session.accountId == state.currentAccountId &&
        session.vehicleAccountId == state.vehicle?.ownerAccountId && session.token == state.account?.token

internal fun historyNumber(value: Any?): Double? = when (value) {
    null, JSONObject.NULL -> null
    is Number -> value.toDouble()
    is String -> value.takeIf { it.isNotBlank() }?.toDoubleOrNull()
    else -> null
}?.takeIf { it.isFinite() }

/** 本机/轨迹时间的毫秒契约不猜测为秒。 */
private fun historyMilliseconds(value: Any?): Long? = historyNumber(value)?.takeIf {
    it in 946_684_800_000.0..4_102_444_800_000.0 && it % 1.0 == 0.0
}?.toLong()

private fun batteryPoints(array: JSONArray?, key: String, bucketed: Boolean): List<CouiHistoryPoint> {
    val output = mutableListOf<CouiHistoryPoint>()
    var previousBucket: Double? = null
    var skipped = false
    for (index in 0 until minOf(array?.length() ?: 0, 10000)) {
        val row = array?.optJSONObject(index)
        val time = historyMilliseconds(row?.opt("t"))
        if (row == null || time == null) { skipped = true; continue }
        val bucket = historyNumber(row.opt("b"))
        val gap = skipped || row.optBoolean("gap") || row.optBoolean("healthGap") ||
            (bucketed && bucket != null && previousBucket != null && bucket > previousBucket + 1)
        val value = historyNumber(row.opt(key))?.takeUnless { key == "soc" && it !in 0.0..100.0 }
        val odoMeters = row.opt("odo").let { raw ->
            historyNumber(raw)?.takeIf { it >= 0.0 && it <= Int.MAX_VALUE }?.toInt()
        }
        output += CouiHistoryPoint(time, value, odoMeters = odoMeters, gapBefore = gap)
        if (bucket != null) previousBucket = bucket
        skipped = false
    }
    return output.sortedBy { it.timeMs }
}

private fun hydratedSessions(root: JSONObject): List<JSONObject> {
    val records = mutableListOf<JSONObject>()
    root.optJSONObject("current")?.let { if (it.optJSONArray("pts") != null) records += it }
    // historySnapshot 把原 segments hydrate 成 sessions；旧快照只接受确实带 pts 的段。
    for (key in listOf("sessions", "segments")) {
        val array = root.optJSONArray(key) ?: continue
        for (index in 0 until array.length()) array.optJSONObject(index)?.let { if (it.optJSONArray("pts") != null) records += it }
    }
    return records.distinctBy(::sessionKey)
}
private fun sessionKey(row: JSONObject): String = historyText(row, "id").ifBlank { "${row.opt("from")}:${row.opt("to")}:${row.opt("at")}" }
private fun tripKey(row: JSONObject): String = historyText(row, "rideId").ifBlank { "${row.opt("startTime")}:${row.opt("endTime")}" }
private fun historyText(row: JSONObject, key: String) = row.opt(key)?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
private fun historyMonthRows(root: JSONObject): List<JSONObject> = root.optJSONArray("rideRecordList")?.let { array ->
    (0 until minOf(array.length(), 100)).mapNotNull(array::optJSONObject)
}.orEmpty()
private fun historyDay(text: String): LocalDate? = runCatching {
    LocalDate.parse(text.take(10).replace('.', '-'), DateTimeFormatter.ISO_LOCAL_DATE)
}.getOrNull()
private fun historyTrack(text: String?): List<CouiTrackPoint> {
    if (text.isNullOrBlank()) return emptyList()
    val result = mutableListOf<CouiTrackPoint>()
    var skipped = false
    for (row in text.splitToSequence('&').take(20000)) {
        val fields = row.split(',')
        val longitude = fields.getOrNull(0)?.toDoubleOrNull()
        val latitude = fields.getOrNull(1)?.toDoubleOrNull()
        if (longitude == null || latitude == null || !longitude.isFinite() || !latitude.isFinite() ||
            longitude !in -180.0..180.0 || latitude !in -85.0..85.0) { skipped = true; continue }
        result += CouiTrackPoint(longitude, latitude, historyMilliseconds(fields.getOrNull(3)),
            historyNumber(fields.getOrNull(2))?.takeIf { it >= 0 }, historyNumber(fields.getOrNull(4))?.takeIf { it >= 0 }, skipped)
        skipped = false
    }
    return result
}

private fun tirePoints(array: JSONArray?): List<CouiHistoryPoint> {
    val records = mutableListOf<CouiHistoryPoint>()
    for (index in 0 until minOf(array?.length() ?: 0, 10000)) {
        val row = array?.optJSONObject(index) ?: continue
        val seconds = historyNumber(row.opt("time"))?.takeIf { it in 946_684_800.0..4_102_444_800.0 && it % 1.0 == 0.0 } ?: continue
        records += CouiHistoryPoint((seconds * 1000).toLong(), historyNumber(row.opt("value")), historyNumber(row.opt("displayedValue")))
    }
    return records.groupBy { it.timeMs }.map { it.value.last() }.sortedBy { it.timeMs }
}


// ============================ 骑行记录：月 / 年 / 日三层 ============================
// 数据口径照原版 model.js rideRecords / trips / yearRange：
//  · 月度汇总优先 analyse（rideMileage / ridingTimeUnitMinute / maxSpeed），
//    没有 analyse 才按有骑行的天累加——ride_month 里的 rideMileageTotal 是**累计总里程**，不是本月；
//  · 逐日明细一律按日期倒序（最近的在上面），日期定长 yyyy.MM.dd，字符串比较等价时间比较；
//  · 近一年 = 今天往前 364 天，逐月并发取 ride_month 再按日期裁进区间。

/** 一天的骑行记录（原版 rideRecords 的一行）。 */
private data class RideDayRow(
    val date: String,
    val mmdd: String,
    val wd: String,
    val mile: Double,
    val minutes: Double,
    val maxSpeed: Double?,
    val accel: Double?,
    val brakes: Double?,
    val bends: Double?,
)

private data class RideMonthData(
    val ok: Boolean = false,
    val rows: List<RideDayRow> = emptyList(),
    val activeCount: Int = 0,
    val mile: Double = 0.0,
    val minutes: Double = 0.0,
    val maxSpeed: Double? = null,
)

/** 近一年（原版 ensureYear）：按天里程、每月小计、区间端点。 */
private data class RideYearData(
    val days: Map<String, Double> = emptyMap(),
    val per: List<Pair<String, Double>> = emptyList(),
    val total: Double = 0.0,
    val start: String = "",
    val end: String = "",
)

/** 原版 model.js rideRecords：逐日明细 + 月度汇总（analyse 优先，逐日累加兜底）。 */
private fun rideMonthModel(record: JSONObject, analyse: JSONObject?): RideMonthData {
    val rows = historyMonthRows(record).map { row ->
        val info = historyDay(row.optString("date"))
        RideDayRow(
            date = row.optString("date"),
            mmdd = info?.let { "%02d.%02d".format(it.monthValue, it.dayOfMonth) } ?: row.optString("date"),
            wd = info?.let { DateTimeFormatter.ofPattern("EEE", Locale.getDefault()).format(it) }.orEmpty(),
            mile = historyNumber(row.opt("rideMileage")) ?: 0.0,
            minutes = historyNumber(row.opt("ridingTimeDayUnitMinute")) ?: 0.0,
            maxSpeed = historyNumber(row.opt("maxSpeed")),
            accel = historyNumber(row.opt("accelerationTimesDay")),
            brakes = historyNumber(row.opt("brakesTimesDay")),
            bends = historyNumber(row.opt("bendingTimesDay")),
        )
    }.sortedByDescending { it.date }
    val active = rows.filter { it.mile > 0 }
    return RideMonthData(
        ok = true,
        rows = rows,
        activeCount = active.size,
        mile = historyNumber(analyse?.opt("rideMileage")) ?: rows.sumOf { it.mile },
        minutes = historyNumber(analyse?.opt("ridingTimeUnitMinute")) ?: rows.sumOf { it.minutes },
        maxSpeed = historyNumber(analyse?.opt("maxSpeed")) ?: active.mapNotNull { it.maxSpeed }.maxOrNull(),
    )
}

/** 近一年的查询区间（原版 yearRange）：起点 / 终点 / 要逐月取的月份列表。 */
private data class RideYearRange(val start: String, val end: String, val months: List<String>)

/** 原版 yearRange：今天往前 364 天；月份列表从起点的月初到终点。 */
private fun rideYearRange(): RideYearRange {
    val fmt = DateTimeFormatter.ofPattern("yyyy.MM.dd")
    val last = LocalDate.now()
    val first = last.minusDays(364)
    val months = mutableListOf<String>()
    var cursor = first.withDayOfMonth(1)
    while (!cursor.isAfter(last)) {
        months += "%04d.%02d".format(cursor.year, cursor.monthValue)
        cursor = cursor.plusMonths(1)
    }
    return RideYearRange(first.format(fmt), last.format(fmt), months)
}

/** 原版 ensureYear：按月回包拼成 365 天里程表；区间外的日期直接丢掉。 */
private fun rideYearModel(records: List<JSONObject>, range: RideYearRange): RideYearData {
    val start = range.start
    val end = range.end
    val months = range.months
    val days = mutableMapOf<String, Double>()
    val per = mutableListOf<Pair<String, Double>>()
    var total = 0.0
    records.forEachIndexed { index, record ->
        var sum = 0.0
        for (row in historyMonthRows(record)) {
            val date = row.optString("date")
            if (date < start || date > end) continue
            val value = historyNumber(row.opt("rideMileage")) ?: continue
            if (value < 0) continue
            sum += value
            if (value > 0) days[date] = value
        }
        total += sum
        per += (months.getOrNull(index) ?: "") to sum
    }
    return RideYearData(days = days, per = per, total = total, start = start, end = end)
}

/** 原版 model.trips：ridetrack_v2 的 data[].historyList[] 摊平成行程段，按开始时间倒序。 */
private fun rideTrackTrips(data: Any?): List<JSONObject> {
    val days = data as? JSONArray ?: return emptyList()
    val records = mutableListOf<JSONObject>()
    for (day in 0 until minOf(days.length(), 50)) {
        val rows = days.optJSONObject(day)?.optJSONArray("historyList") ?: continue
        for (index in 0 until minOf(rows.length(), 200)) rows.optJSONObject(index)?.let { records += it }
    }
    return records.sortedByDescending { rideText(it, "startTime") }
}

/** 原版 rideNumber：展示副本保留一位小数，模型仍是原始精度。 */
private fun rideNumber(value: Double?): String = value?.let { "%.1f".format(Locale.ROOT, it) } ?: "\u2014"

/** 原版 mile.toFixed(1)：里程固定一位小数。 */
private fun rideFixed1(value: Double): String = "%.1f".format(Locale.ROOT, value)

/** 原版 MODEL.minutesShort：「18h34m」/「45m」/「—」。 */
private fun rideMinutesShort(minutes: Double?): String {
    if (minutes == null || !minutes.isFinite()) return "\u2014"
    val total = minutes.coerceAtLeast(0.0)
    if (total < 60) return "${kotlin.math.round(total).toInt()}m"
    val hours = total.toInt() / 60
    val rest = kotlin.math.round(total % 60).toInt()
    return if (rest > 0) "${hours}h${rest}m" else "${hours}h"
}

/** 「2026.10.11 15:30:15」→「15:30」；跨天由调用方拼完整日期。 */
private fun rideClock(text: String): String {
    val t = text.trim()
    return if (t.length >= 16) t.substring(11, 16) else t
}

/** 「2026.10.11 15:30:15」→ 本地毫秒（服务端给的是本地墙钟，没有时区后缀）。 */
private fun rideMillis(text: String): Long? {
    val t = text.trim()
    if (t.length < 19) return null
    return runCatching {
        LocalDateTime.parse(t.take(19).replace('.', '-'), DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrNull()
}

/**
 * 24 小时里程（原版 hourBuckets）：轨迹点自带「时间戳 + 本段距离」，把每段距离记到
 * **该段结束时刻所在的那个小时**；没有可用轨迹点时才退化成按跨越时长平均摊。
 */
private fun rideHourBuckets(trips: List<JSONObject>): List<Double> {
    val hours = DoubleArray(24)
    val calendar = java.util.Calendar.getInstance()
    fun hourOf(ms: Long) = calendar.apply { timeInMillis = ms }.get(java.util.Calendar.HOUR_OF_DAY)
    trips.forEach { trip ->
        val points = historyTrack(rideText(trip, "trajectory")).filter { it.timeMs != null && (it.distanceMeters ?: 0.0) > 0.0 }
        if (points.size >= 2) {
            points.forEach { point -> hours[hourOf(point.timeMs!!)] += point.distanceMeters!! / 1000.0 }
            return@forEach
        }
        val start = rideMillis(rideText(trip, "startTime")) ?: return@forEach
        val end = rideMillis(rideText(trip, "endTime")) ?: return@forEach
        val mile = historyNumber(trip.opt("rideMileage")) ?: return@forEach
        if (end <= start || mile <= 0) return@forEach
        var cursor = start
        while (cursor < end) {
            val nextHour = (cursor / 3_600_000L + 1) * 3_600_000L
            val overlap = (minOf(nextHour, end) - cursor).coerceAtLeast(0L)
            hours[hourOf(cursor)] += mile * overlap.toDouble() / (end - start)
            cursor = nextHour
        }
    }
    return hours.toList()
}

/** 原版 carbon：只有每一段都带 greenContribution 才求和，缺一段就整格「—」。 */
private fun rideCarbon(trips: List<JSONObject>): Double? {
    if (trips.isEmpty()) return null
    val values = trips.map { historyNumber(it.opt("greenContribution")) }
    if (values.any { it == null }) return null
    return kotlin.math.round(values.sumOf { it!! } * 10) / 10.0
}

private fun rideText(row: JSONObject, key: String): String =
    row.opt(key)?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()

/** 原版 rideLevel：真 0 透明，任何正里程都有颜色；小时档另用一套上界。 */
private fun rideLevel(value: Double, hour: Boolean = false): Int {
    if (value <= 0) return 0
    val cuts = if (hour) doubleArrayOf(8.0, 20.0, 35.0) else doubleArrayOf(25.0, 50.0, 100.0)
    return when {
        value <= cuts[0] -> 1
        value <= cuts[1] -> 2
        value <= cuts[2] -> 3
        else -> 4
    }
}

/** 月份标签「2026 年 10 月」。 */
@Composable
private fun rideMonthLabel(month: String): String {
    val parts = month.split('.')
    val year = parts.getOrNull(0)?.toIntOrNull()
    val mon = parts.getOrNull(1)?.toIntOrNull()
    return if (year != null && mon != null) stringResource(R.string.ch_ride_month_label, year, mon) else month
}

/** 月份前后翻：翻到不存在的月份就原样返回（调用方另有上界判断）。 */
private fun rideMonthShift(month: String, delta: Long): String {
    val parts = month.split('.')
    val year = parts.getOrNull(0)?.toIntOrNull() ?: return month
    val mon = parts.getOrNull(1)?.toIntOrNull() ?: return month
    val shifted = YearMonth.of(year, mon).plusMonths(delta)
    return "%04d.%02d".format(shifted.year, shifted.monthValue)
}

/** 指标格（原版 rideMetric）：上小标题、下大数值 + 单位；big 用于主格，accent 用于次格。 */
@Composable
private fun RideMetricCell(
    label: String,
    value: String,
    unit: String,
    modifier: Modifier = Modifier,
    big: Boolean = false,
    accent: Boolean = false,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                value,
                style = if (big) COUITheme.textStyles.displayS else COUITheme.textStyles.headlineS,
                color = if (accent) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (unit.isNotBlank()) Text(unit, style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(start = 2.dp, bottom = 3.dp))
        }
    }
}

/** Daily hero keeps all six metrics inside one persistent card, including before data arrives. */
@Composable
private fun RideDaySummaryCard(row: RideDayRow?, segments: Int?, share: Int?, carbon: Double?) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                RideMetricCell(stringResource(R.string.rd_mileage), row?.mile?.let(::rideFixed1) ?: stringResource(R.string.ch_no_value),
                    stringResource(R.string.ch_km), Modifier.weight(1f))
                // All six values share the existing maximum-speed headlineS value style.
                RideMetricCell(stringResource(R.string.ch_ride_minutes_short), row?.minutes?.let(::rideMinutesShort) ?: stringResource(R.string.ch_no_value),
                    "", Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                RideMetricCell(stringResource(R.string.ch_max_speed), rideNumber(row?.maxSpeed),
                    stringResource(R.string.ch_kmh), Modifier.weight(1f), accent = true)
                RideMetricCell(stringResource(R.string.ch_trip_segments), segments?.toString() ?: stringResource(R.string.ch_no_value),
                    stringResource(R.string.ch_segments_unit), Modifier.weight(1f), accent = true)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                RideMetricCell(stringResource(R.string.ch_share_month), share?.toString() ?: stringResource(R.string.ch_no_value),
                    stringResource(R.string.ch_percent), Modifier.weight(1f))
                RideMetricCell(stringResource(R.string.ch_ride_carbon), carbon?.let(::rideFixed1) ?: stringResource(R.string.ch_no_value),
                    stringResource(R.string.rd_kg), Modifier.weight(1f))
            }
        }
    }
}

/** 行内小指标（原版 monthRow 里的 ride-secondary 竖排）：左标签右数值。 */
@Composable
private fun RideInlineMetric(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Text(label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary,
            maxLines = 1, modifier = Modifier.weight(1f))
        Text(value, style = COUITheme.textStyles.bodyM, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
    }
}

/** 原版 ride-state：一块状态提示（可带重试）。 */
@Composable
private fun RideStateCard(text: String, warning: Boolean = false, onRetry: (() -> Unit)? = null) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        CardListGroup {
            item { BasicComponent(
                summary = text,
                endActions = if (onRetry == null) null else {
                    { Chip(selected = false, onClick = onRetry, label = stringResource(R.string.ch_ride_retry)) }
                },
            ) }
        }
    }
}

/** 原版 ride-section-title：「行程」等分节标题。 */
@Composable
private fun RideSectionTitle(text: String) {
    Text(text, style = COUITheme.textStyles.headlineS,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 8.dp))
}

/** 顶部工具条（原版 rideToolbar + rideMonthBar）：两个 tab、本月、刷新、月份翻页。 */
@Composable
private fun RideToolbar(
    view: String,
    month: String,
    currentMonth: String,
    showMonthBar: Boolean,
    onView: (String) -> Unit,
    onMonth: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TabRowWithContour(
                tabs = listOf(stringResource(R.string.ch_ride_tab_month), stringResource(R.string.ch_ride_tab_year)),
                selectedTabIndex = if (view == "year") 1 else 0,
                onTabSelected = { onView(if (it == 1) "year" else "month") },
                modifier = Modifier.weight(1f),
            )
        }
        if (showMonthBar) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onMonth(rideMonthShift(month, -1)) }) {
                Icon(COUIIcons.ChevronBackward, stringResource(R.string.ch_ride_prev_month),
                    tint = COUITheme.colorScheme.labelSecondary)
            }
            Text(rideMonthLabel(month), style = COUITheme.textStyles.headlineS, textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f))
            IconButton(onClick = { onMonth(rideMonthShift(month, 1)) }, enabled = month < currentMonth) {
                Icon(COUIIcons.ChevronForward, stringResource(R.string.ch_ride_next_month),
                    tint = if (month < currentMonth) COUITheme.colorScheme.labelSecondary
                    else COUITheme.colorScheme.labelTertiary)
            }
        }
    }
}

/**
 * 月度摘要（原版 ride-month-summary）：左侧本月里程大数 + 骑行天数/时长/最高车速竖排，
 * 右侧整月贡献点阵（一行一周、7 列，没骑过的日子也有灰底轮廓）。
 */
@Composable
private fun RideMonthSummaryCard(model: RideMonthData, month: String) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column {
                        Text(stringResource(R.string.ch_ride_month_total), style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary)
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(rideFixed1(model.mile), style = COUITheme.textStyles.displayM)
                            Text(stringResource(R.string.ch_km), style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary,
                                modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
                        }
                    }
                    RideInlineMetric(stringResource(R.string.ch_ride_days), "${model.activeCount} " + stringResource(R.string.ch_ride_day_unit))
                    RideInlineMetric(stringResource(R.string.ch_ride_minutes_short), rideMinutesShort(model.minutes))
                    RideInlineMetric(stringResource(R.string.ch_max_speed), model.maxSpeed?.let { rideNumber(it) + " km/h" } ?: "\u2014")
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RideMonthDots(model.rows, month)
                }
            }
        }
    }
}

/**
 * 整月贡献点阵（原版 monthRow）：只画当月日期，一行一周（周日开头），
 * 纯预览不可点；三档灰底区分「真 0km / 过去没回报 / 还没到」，有骑行的日子按里程分四档。
 */
@Composable
private fun RideMonthDots(rows: List<RideDayRow>, month: String) {
    val parts = month.split('.')
    val year = parts.getOrNull(0)?.toIntOrNull() ?: return
    val mon = parts.getOrNull(1)?.toIntOrNull() ?: return
    val first = runCatching { LocalDate.of(year, mon, 1) }.getOrNull() ?: return
    val daysInMonth = first.lengthOfMonth()
    // 周日开头（原版 new Date(y, mm-1, 1).getDay()；Kotlin 的 DayOfWeek 是周一=1）。
    val lead = first.dayOfWeek.value % 7
    val todayStamp = "%04d.%02d.%02d".format(LocalDate.now().year, LocalDate.now().monthValue, LocalDate.now().dayOfMonth)
    val byDate = remember(rows) { rows.associateBy { it.date } }
    // 格子列表存「当月第几天」，0 = 补位（月初不对齐的空白和月末补齐）。
    // 不能存里程 Double?：那样「没回报过的日子」会和补位一样变成 null，整月就只剩几个点。
    val dayNums: List<Int> = buildList {
        repeat(lead) { add(0) }
        for (day in 1..daysInMonth) add(day)
        while (size % 7 != 0) add(0)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.ch_ride_heat_few), style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary)
            listOf(0.30f, 0.52f, 0.76f, 1f).forEach { alpha ->
                Box(Modifier.size(9.dp).clip(CircleShape).background(
                    if (alpha >= 1f) COUITheme.colorScheme.primary else COUITheme.colorScheme.primary.copy(alpha = alpha)))
            }
            Text(stringResource(R.string.ch_ride_heat_more), style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary)
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            dayNums.chunked(7).forEach { week ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    week.forEach { day ->
                        if (day == 0) {
                            // 补位格：没有底色也没有轮廓，只是占住格子保证每周对齐。
                            Box(Modifier.weight(1f).aspectRatio(1f))
                        } else {
                            val key = "%04d.%02d.%02d".format(year, mon, day)
                            val row = byDate[key]
                            val future = key > todayStamp
                            val level = rideLevel(row?.mile ?: 0.0)
                            // 三档灰底按「信息可信度」由强到弱：真 0km > 过去没回报 > 还没到。
                            val color = when {
                                level >= 4 -> COUITheme.colorScheme.primary
                                level in 1..3 -> COUITheme.colorScheme.primary.copy(
                                    alpha = listOf(0.30f, 0.52f, 0.76f)[level - 1])
                                future -> COUITheme.colorScheme.labelPrimary.copy(alpha = 0.06f)
                                row != null -> COUITheme.colorScheme.labelPrimary.copy(alpha = 0.18f)
                                else -> COUITheme.colorScheme.labelPrimary.copy(alpha = 0.11f)
                            }
                            Box(Modifier.weight(1f).aspectRatio(1f).clip(CircleShape).background(color))
                        }
                    }
                }
            }
        }
    }
}

/** 「每日记录」标题行 + 仅骑行日/含零里程切换 + 每日行列表（原版 recRow）。 */
@Composable
private fun RideDailySection(
    model: RideMonthData,
    showZero: Boolean,
    onToggle: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val visible = if (showZero) model.rows else model.rows.filter { it.mile > 0 }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ch_ride_daily), style = COUITheme.textStyles.headlineS,
                modifier = Modifier.weight(1f))
            Chip(
                selected = showZero,
                onClick = onToggle,
                label = if (showZero) stringResource(R.string.ch_ride_filter_active, model.activeCount)
                else stringResource(R.string.ch_ride_filter_all, model.rows.size),
            )
        }
        if (visible.isEmpty()) {
            Card(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                CardListGroup { item { BasicComponent(summary = stringResource(
                    if (model.rows.isEmpty()) R.string.ch_ride_empty_month else R.string.ch_ride_empty_active)) } }
            }
        } else {
            Card(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                CardListGroup {
                    visible.forEachIndexed { index, row -> item(key = "day$index") {
                        val meta = if (row.mile > 0) stringResource(R.string.ch_ride_day_meta,
                            rideMinutesShort(row.minutes), rideNumber(row.maxSpeed))
                        else stringResource(R.string.ch_ride_day_meta_zero,
                            rideMinutesShort(row.minutes), rideNumber(row.maxSpeed))
                        BasicComponent(
                            title = "${row.mmdd} ${row.wd}",
                            summary = meta,
                            onClick = { onOpen(row.date) },
                            endActions = {
                                Text(rideFixed1(row.mile), style = COUITheme.textStyles.headlineS)
                                Text(" " + stringResource(R.string.ch_km), style = COUITheme.textStyles.bodyXS,
                                    color = COUITheme.colorScheme.labelSecondary,
                                    modifier = Modifier.padding(start = 1.dp, bottom = 2.dp))
                                Icon(COUIIcons.ChevronForward, null, Modifier.size(16.dp).padding(start = 2.dp),
                                    tint = COUITheme.colorScheme.labelSecondary)
                            },
                        )
                    } }
                }
            }
        }
    }
}

/** 行程段列表（原版 tripRow）：时间段 + 时长/最高车速 + 里程 + 箭头。 */
@Composable
private fun RideTripsBlock(
    noRide: Boolean,
    trips: List<JSONObject>,
    energyByTrip: Map<String, Double>,
    ready: Boolean,
    failed: Boolean,
    loading: Boolean,
    onRetry: () -> Unit,
    onOpen: (JSONObject) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            noRide && trips.isEmpty() -> RideStateCard(stringResource(R.string.ch_ride_no_ride_day))
            !ready -> RideStateCard(stringResource(R.string.ch_ride_loading_trips))
            failed && trips.isEmpty() -> RideStateCard(stringResource(R.string.ch_ride_trips_failed),
                warning = true, onRetry = onRetry)
            else -> {
                if (failed) RideStateCard(stringResource(R.string.ch_ride_trip_upset), warning = true, onRetry = onRetry)
                if (loading && trips.isNotEmpty()) Text(stringResource(R.string.ch_ride_updating),
                    style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                if (trips.isEmpty()) RideStateCard(stringResource(R.string.ch_ride_no_trips_day)) else
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                        CardListGroup {
                            trips.forEachIndexed { index, trip -> item(key = "trip$index") {
                                val start = rideText(trip, "startTime")
                                val end = rideText(trip, "endTime")
                                val range = stringResource(R.string.rd_time_range, rideClock(start), rideClock(end))
                                val minutes = historyNumber(trip.opt("ridingTimeUnitMinute"))
                                val maxSpeed = historyNumber(trip.opt("maxSpeed"))
                                val mile = historyNumber(trip.opt("rideMileage"))
                                val duration = stringResource(R.string.ch_ride_trip_duration_compact, CouiRideEnergyPolicy.minutes(minutes))
                                val energy = energyByTrip[tripKey(trip)]
                                val summary = if (energy == null) stringResource(R.string.ch_ride_trip_meta,
                                    duration, CouiRideEnergyPolicy.compact(maxSpeed))
                                else stringResource(R.string.ch_ride_trip_meta_energy, duration,
                                    CouiRideEnergyPolicy.compact(maxSpeed), CouiRideEnergyPolicy.percent(energy) + "%")
                                BasicComponent(
                                    title = range,
                                    summary = summary,
                                    onClick = { onOpen(trip) },
                                    endActions = {
                                        Text(mile?.let(::rideFixed1) ?: stringResource(R.string.ch_no_value), style = COUITheme.textStyles.headlineXS)
                                        Text(" " + stringResource(R.string.ch_km), style = COUITheme.textStyles.bodyXS,
                                            color = COUITheme.colorScheme.labelSecondary,
                                            modifier = Modifier.padding(start = 1.dp, bottom = 2.dp))
                                        Icon(COUIIcons.ChevronForward, null, Modifier.size(16.dp).padding(start = 2.dp),
                                            tint = COUITheme.colorScheme.labelSecondary)
                                    },
                                )
                            } }
                        }
                    }
            }
        }
    }
}

/** 折叠块（原版 rideFold）：卡里一行标题 + 展开内容。 */
@Composable
private fun RideFold(title: String, open: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    // 标题行与展开内容必须在同一张卡里，否则展开时是两块带圆角的卡片，接缝很明显
    // （用户指出小时分布这类折叠区有这个拼接问题）。
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth()) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = title,
                            onClick = onToggle,
                            endIcon = {
                                Icon(COUIIcons.ExpandMore, null, Modifier.size(18.dp).rotate(if (open) 180f else 0f),
                                    tint = COUITheme.colorScheme.labelSecondary)
                            },
                        )
                    }
                }
                ExpandableGroupContent(expanded = open) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) { content() }
                }
            }
        }
    }
}

/** 24 小时点阵（原版 hourRow）：一格一小时，上界按「一小时最多几十公里」定。 */
@Composable
private fun RideHourGrid(buckets: List<Double>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        buckets.chunked(6).forEachIndexed { rowIndex, row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEachIndexed { column, km ->
                    val hour = rowIndex * 6 + column
                    val level = rideLevel(km, hour = true)
                    val color = when (level) {
                        0 -> COUITheme.colorScheme.container8
                        1 -> COUITheme.colorScheme.primary.copy(alpha = 0.30f)
                        2 -> COUITheme.colorScheme.primary.copy(alpha = 0.52f)
                        3 -> COUITheme.colorScheme.primary.copy(alpha = 0.76f)
                        else -> COUITheme.colorScheme.primary
                    }
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(color).padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("%02d".format(hour), style = COUITheme.textStyles.bodyXS,
                            color = COUITheme.colorScheme.labelSecondary)
                        Text(if (km > 0) "%.1f".format(Locale.ROOT, km) else "\u2014",
                            style = COUITheme.textStyles.bodyXS, maxLines = 1)
                    }
                }
                // 末行不满 6 格时补位，避免最后一行被拉宽。
                repeat(6 - row.size) { Box(Modifier.weight(1f)) }
            }
        }
        Text(stringResource(R.string.ch_ride_hour_used), style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.labelTertiary)
    }
}

/** 更多统计只包含驾驶行为；占本月、碳贡献在顶部摘要里。 */
@Composable
private fun RideMoreStats(row: RideDayRow) {
    val cells = listOf(
        stringResource(R.string.ch_accel_short) to (row.accel?.let { couiHistoryNumber(it, 0) } ?: "\u2014"),
        stringResource(R.string.ch_brake_short) to (row.brakes?.let { couiHistoryNumber(it, 0) } ?: "\u2014"),
        stringResource(R.string.ch_bend_short) to (row.bends?.let { couiHistoryNumber(it, 0) } ?: "\u2014"),
    )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        cells.chunked(2).forEach { line ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                line.forEach { (label, value) ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(label, style = COUITheme.textStyles.bodyXS,
                            color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
                        Text(value, style = COUITheme.textStyles.headlineXS, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
                if (line.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

/** 年视图摘要（原版 ride-hero）：近一年里程 + 骑行天数/日均 + 区间说明。 */
@Composable
private fun RideYearHeroCard(data: RideYearData) {
    val active = data.days.size
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column {
                Text(stringResource(R.string.ch_ride_year_total), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(rideFixed1(data.total), style = COUITheme.textStyles.displayM)
                    Text(stringResource(R.string.ch_km), style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary,
                        modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                RideMetricCell(stringResource(R.string.ch_ride_days), "$active",
                    stringResource(R.string.ch_ride_day_unit), Modifier.weight(1f), accent = true)
                RideMetricCell(stringResource(R.string.ch_ride_year_avg),
                    if (active > 0 && data.total > 0) rideFixed1(data.total / active) else "\u2014",
                    stringResource(R.string.ch_km), Modifier.weight(1f), accent = true)
            }
            Text(
                stringResource(R.string.ch_ride_year_caption, data.start, data.end),
                style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary,
            )
        }
    }
}

/** 年视图热力图：日期连续排成九行，顶上标月份；不再暗示七行星期轴。 */
@Composable
private fun RideYearHeatCard(data: RideYearData) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ch_ride_year_heat), style = COUITheme.textStyles.bodyL)
            if (data.start.isBlank() || data.end.isBlank()) {
                BasicComponent(summary = stringResource(R.string.ch_ride_year_failed))
            } else {
                RideYearHeatmap(data.days, data.start, data.end)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.ch_ride_heat_less), style = COUITheme.textStyles.bodyXS,
                        color = COUITheme.colorScheme.labelTertiary)
                    listOf(0f, 0.32f, 0.52f, 0.74f, 1f).forEach { alpha ->
                        Box(Modifier.size(9.dp).clip(RoundedCornerShape(3.dp)).background(
                            if (alpha <= 0f) COUITheme.colorScheme.labelPrimary.copy(alpha = 0.05f)
                            else if (alpha >= 1f) COUITheme.colorScheme.primary
                            else COUITheme.colorScheme.primary.copy(alpha = alpha)))
                    }
                    Text(stringResource(R.string.ch_ride_heat_more), style = COUITheme.textStyles.bodyXS,
                        color = COUITheme.colorScheme.labelTertiary)
                }
            }
        }
    }
}

/** Nine chronological rows, with one shared cell pitch so every heat tile stays square. */
@Composable
private fun RideYearHeatmap(days: Map<String, Double>, start: String, end: String) {
    val startDate = runCatching {
        LocalDate.parse(start.replace('.', '-'), DateTimeFormatter.ISO_LOCAL_DATE)
    }.getOrNull() ?: return
    val endDate = runCatching {
        LocalDate.parse(end.replace('.', '-'), DateTimeFormatter.ISO_LOCAL_DATE)
    }.getOrNull() ?: return
    val totalDays = ChronoUnit.DAYS.between(startDate, endDate).toInt() + 1
    if (totalDays !in 1..366) return
    val rows = 9
    val columns = (totalDays + rows - 1) / rows
    val primary = COUITheme.colorScheme.primary
    val base = COUITheme.colorScheme.labelPrimary
    val labelColor = COUITheme.colorScheme.labelTertiary
    val labelSize = COUITheme.textStyles.bodyXS.fontSize
    val paint = remember(labelColor) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = labelColor.toArgb() }
    }
    val context = LocalContext.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val labelHeightDp = 18.dp
        val gridHeight = (maxWidth / columns) * rows
        Canvas(Modifier.fillMaxWidth().height(labelHeightDp + gridHeight)) {
            paint.textSize = labelSize.toPx()
            val labelHeight = labelHeightDp.toPx()
            val cellPitch = size.width / columns
            val gap = 2.dp.toPx().coerceAtMost(cellPitch * 0.22f)
            val side = max(1f, cellPitch - gap)
            val cellSize = Size(side, side)
            val corner = androidx.compose.ui.geometry.CornerRadius(side * 0.32f)
            var lastLabelRight = -4.dp.toPx()
            var lastMonth = -1
            for (index in 0 until totalDays) {
                val date = startDate.plusDays(index.toLong())
                val column = index / rows
                val row = index % rows
                val key = "%04d.%02d.%02d".format(date.year, date.monthValue, date.dayOfMonth)
                val level = rideLevel(days[key] ?: 0.0)
                val color = when (level) {
                    0 -> base.copy(alpha = 0.05f)
                    1 -> primary.copy(alpha = 0.32f)
                    2 -> primary.copy(alpha = 0.52f)
                    3 -> primary.copy(alpha = 0.74f)
                    else -> primary
                }
                val left = column * cellPitch + gap / 2
                val top = labelHeight + row * cellPitch + gap / 2
                drawRoundRect(color, topLeft = Offset(left, top), size = cellSize, cornerRadius = corner)
                if (date.monthValue != lastMonth) {
                    lastMonth = date.monthValue
                    val text = if (date.monthValue == 1) context.getString(
                        R.string.ch_ride_heat_year_short, date.year % 100)
                    else context.getString(R.string.ch_ride_heat_month_short, date.monthValue)
                    val textWidth = paint.measureText(text)
                    val labelLeft = left.coerceAtMost((size.width - textWidth).coerceAtLeast(0f))
                    if (labelLeft >= lastLabelRight + 4.dp.toPx()) {
                        drawContext.canvas.nativeCanvas.drawText(text, labelLeft, labelHeight - 4.dp.toPx(), paint)
                        lastLabelRight = labelLeft + textWidth
                    }
                }
            }
        }
    }
}

/**
 * 每月里程柱状图（原版 yearMonthBars）：卡头给「每月里程 + 当前柱的月份与读数」，
 * 左轴是整齐刻度，右侧每根柱下面标月份数字、再下面按年份分组标年份；点柱回到那个月。
 * 「当前柱」取最后一根（最近的那个月），和原版 ride-ybar-active 的初始选中一致。
 */
@Composable
private fun RideYearBarsCard(per: List<Pair<String, Double>>, onPick: (String) -> Unit) {
    // 月份必须是 yyyy.MM，形状不对的（缺月、空串）直接丢掉，和原版 yearMonthBars 的过滤一致。
    val list = remember(per) { per.filter { it.first.length == 7 && it.first[4] == '.' && it.first.take(4).all(Char::isDigit) && it.first.substring(5).toIntOrNull() in 1..12 } }
    val years = remember(list) {
        val groups = mutableListOf<Triple<String, Int, Int>>()
        list.forEachIndexed { index, (month, _) ->
            val year = month.take(4)
            val last = groups.lastOrNull()
            if (last != null && last.first == year) groups[groups.lastIndex] = Triple(year, last.second, last.third + 1)
            else groups += Triple(year, index, 1)
        }
        groups
    }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (list.isEmpty()) {
                BasicComponent(summary = stringResource(R.string.ch_ride_year_failed))
            } else {
                val peak = list.maxOf { it.second }
                val top = rideBarTop(peak)
                val selected = list.lastIndex
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.ch_ride_year_bars), style = COUITheme.textStyles.bodyL)
                        Text(rideMonthLabel(list[selected].first), style = COUITheme.textStyles.bodyXS,
                            color = COUITheme.colorScheme.labelSecondary)
                    }
                    Text(rideFixed1(list[selected].second), style = COUITheme.textStyles.headlineM)
                    Text(stringResource(R.string.ch_km), style = COUITheme.textStyles.bodyXS,
                        color = COUITheme.colorScheme.labelSecondary,
                        modifier = Modifier.padding(start = 2.dp, bottom = 3.dp))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 左轴：上界 / 2/3 / 1/3 / 0，读数是按整齐上界算出来的。
                    Column(Modifier.height(112.dp), verticalArrangement = Arrangement.SpaceBetween) {
                        listOf(top, top * 2 / 3, top / 3, 0.0).forEach { tick ->
                            Text(couiHistoryNumber(kotlin.math.round(tick * 10) / 10.0, 1),
                                style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Row(Modifier.fillMaxWidth().height(112.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                            list.forEachIndexed { index, (month, value) ->
                                Column(
                                    Modifier.weight(1f).fillMaxHeight().clickable { onPick(month) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
                                        // 有里程的柱至少留 2% 高度（原版 .ride-ybar:not(.ride-ybar-zero) 的 min-height:2px）。
                                        val fraction = (value / top).toFloat().coerceIn(0f, 1f)
                                            .coerceAtLeast(if (value > 0) 0.02f else 0f)
                                        Box(
                                            Modifier.fillMaxWidth(0.74f).fillMaxHeight(fraction)
                                                .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                                                .background(
                                                    if (index == selected) COUITheme.colorScheme.primary
                                                    else COUITheme.colorScheme.primary.copy(alpha = 0.68f)),
                                        )
                                    }
                                    Text(month.takeLast(2).trimStart('0'), style = COUITheme.textStyles.bodyXS,
                                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                        color = if (index == selected) COUITheme.colorScheme.primary
                                        else COUITheme.colorScheme.labelTertiary, maxLines = 1)
                                }
                            }
                        }
                        // 原版 ride-month-years：柱底再标一行年份，跨年时按月份跨度分组。
                        if (years.size > 1) Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                            years.forEach { (year, _, count) ->
                                Text(year, style = COUITheme.textStyles.bodyXS, textAlign = TextAlign.Center,
                                    color = COUITheme.colorScheme.labelTertiary, maxLines = 1,
                                    modifier = Modifier.weight(count.toFloat()))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 柱状图整齐上界（原版 yearMonthBars）：1/2/5/10 × 10^n 取档，向上取整。 */
private fun rideBarTop(peak: Double): Double {
    if (peak <= 0) return 1.0
    val rough = peak / 3.0
    val power = 10.0.pow(floor(log10(rough)))
    val step = listOf(1.0, 2.0, 5.0, 10.0).first { it * power >= rough } * power
    return ceil(peak / step) * step
}

/** 四格统计（原版 .batt-summary）：2 列排布，上小标题下大数值。 */
@Composable
internal fun HistoryStatGrid(cells: List<Triple<String, String, String>>) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            cells.chunked(2).forEach { rowCells ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    rowCells.forEach { (label, value, unit) ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(label, style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
                            if (value != "—") {
                                Row(verticalAlignment = Alignment.Bottom) {
                                    Text(value, style = COUITheme.textStyles.headlineM, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                    if (unit.isNotBlank()) Text(unit, style = COUITheme.textStyles.bodyS,
                                        color = COUITheme.colorScheme.labelSecondary,
                                        modifier = Modifier.padding(start = 1.dp, bottom = 3.dp))
                                }
                            } else {
                                val reason = stringResource(R.string.ch_no_samples)
                                val tooltipState = rememberTooltipState()
                                val scope = rememberCoroutineScope()
                                TooltipBox(state = tooltipState,
                                    tooltip = { Tooltip(text = reason, mode = TooltipMode.Info) },
                                    dismissOnTouchOutside = true, enableUserInput = true) {
                                    Row(verticalAlignment = Alignment.Bottom,
                                        modifier = Modifier.clickable { scope.launch { tooltipState.show() } }) {
                                        Text("—", style = COUITheme.textStyles.headlineM)
                                        Icon(COUIIcons.Info, reason, Modifier.size(16.dp),
                                            tint = COUITheme.colorScheme.labelTertiary)
                                    }
                                }
                            }
                        }
                    }
                    if (rowCells.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
