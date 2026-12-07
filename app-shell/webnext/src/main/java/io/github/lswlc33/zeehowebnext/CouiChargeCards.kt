package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import androidx.compose.ui.draw.rotate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Chip
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.Tooltip
import io.github.suqi8.coui.kmp.basic.TooltipBox
import io.github.suqi8.coui.kmp.basic.TooltipMode
import io.github.suqi8.coui.kmp.basic.rememberTooltipState
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 爱车页两张与原网页对齐的电池卡：实时充电卡（充电中才出现）与电池信息卡。
 *
 * 原版口径（public/js/app.js 的 chargeCard / shell.js 的 batteryInfoCard）：
 *  · 充电卡只有 `chargeState == "1"` 时才画，卡头「充电中，预计 HH:MM 充满」+ 副标题「已充时间 X」，
 *    下面三格功率 / 电池温度 / 充电电流；整卡可点，点开是充电曲线面板（chgchart.js 的 chargeSheet）。
 *  · 电池信息卡仅在本机有充电记录或当前充电时展示，点击只打开充电历史面板。
 */

/** 一段本机充电记录（来自 ChargeLog.historySnapshot 的水合结果）。 */
internal data class ChargeSession(
    val id: String,
    val fromMs: Long,
    val toMs: Long,
    val ended: Boolean,
    val socStart: Int?,
    val socEnd: Int?,
    val minutes: Double?,
    val points: List<JSONObject>,
    val hidden: Boolean = false,
    val truncated: Boolean = false,
    val rangeCycle: CouiRangeCycle? = null,
)

/** 本机充电账本。sessions 已按结束/末采样时间倒序，current 是尚未结束的那段。 */
internal data class ChargeLedger(val sessions: List<ChargeSession> = emptyList()) {
    val current: ChargeSession? get() = sessions.firstOrNull { !it.ended }
    val latestEnded: ChargeSession? get() = sessions.firstOrNull { it.ended }
}

/**
 * 读取充电账本。纯 IO 读盘 + JSON 解析，调用方必须放在 Dispatchers.IO 里。
 *
 * 结构见 ChargeLog.hydrate：顶层 `current` 是进行中的段，`sessions` 是已结束的段，
 * 每段带 `pts`（只含确认充电的点）。旧快照（segments/legacy）也一并兼容。
 */
internal fun readChargeLedger(context: android.content.Context, captured: NativeStore.Session = NativeStore.snapshot(context)): ChargeLedger {
    if (!captured.vehicleReady()) return ChargeLedger()
    val raw = runCatching { ChargeLog.historySnapshot(context, captured) }.getOrNull() ?: return ChargeLedger()
    val root = runCatching { JSONObject(raw) }.getOrNull() ?: return ChargeLedger()
    if (root.has("ok") && !root.optBoolean("ok", true)) return ChargeLedger()
    val rows = mutableListOf<JSONObject>()
    root.optJSONObject("current")?.takeIf { it.optJSONArray("pts") != null }?.let { rows += it }
    for (key in listOf("sessions", "segments")) {
        val array = root.optJSONArray(key) ?: continue
        for (index in 0 until array.length()) {
            array.optJSONObject(index)?.takeIf { it.optJSONArray("pts") != null }?.let { rows += it }
        }
    }
    // 旧网页按账号、车主、VIN 存放逐条隐藏标记；统计仍保留这些会话。
    val hidden = runCatching {
        val mirror = JSONObject(PanelStore.get(context, "zeeho.chg.v1@${captured.accountId}") ?: "{}")
            .optJSONObject(captured.vin)
        if (mirror == null || mirror.has("nativeOwnerId") &&
            (mirror.optString("nativeOwnerId") != captured.vehicleAccountId || mirror.optString("nativeOwnerUid") != captured.vehicleUid)) emptySet<String>()
        else mirror.optJSONArray("sessions")?.couiObjects().orEmpty().filter { it.optBoolean("hidden") }
            .mapNotNull { it.optString("id").takeIf(String::isNotBlank) }.toSet()
    }.getOrDefault(emptySet())
    val sessions = rows.distinctBy { it.optString("id").ifBlank { "${it.optLong("from")}:${it.optLong("to")}" } }
        .mapNotNull(::chargeSessionOf)
        .map { it.copy(hidden = it.id in hidden) }
        .sortedByDescending { it.toMs }
    return ChargeLedger(sessions)
}

private fun chargeSessionOf(row: JSONObject): ChargeSession? {
    val pts = row.optJSONArray("pts") ?: return null
    val points = (0 until minOf(pts.length(), 2000)).mapNotNull(pts::optJSONObject)
    val times = points.mapNotNull { historyNumber(it.opt("t"))?.takeIf { t -> t in 946_684_800_000.0..4_102_444_800_000.0 }?.toLong() }
    val from = row.optLong("from", 0).takeIf { it > 0 } ?: times.minOrNull() ?: return null
    val to = row.optLong("to", 0).takeIf { it > 0 } ?: times.maxOrNull() ?: from
    fun socOf(p: JSONObject?) = p?.optInt("soc", -1)?.takeIf { it in 0..100 }
    return ChargeSession(
        id = row.optString("id"),
        fromMs = from,
        toMs = max(to, from),
        ended = row.optBoolean("ended", true),
        socStart = socOf(points.firstOrNull()),
        socEnd = socOf(points.lastOrNull()),
        minutes = chargeDurationMinutes(row),
        points = points,
        truncated = row.optBoolean("truncated") || pts.length() > 2000,
        rangeCycle = couiRangeCycle(row, points, row.optBoolean("truncated") || pts.length() > 2000),
    )
}

/** Prefer a reported duration; ledger stop polling can lag behind the last charging sample. */
internal fun chargeDurationMinutes(row: JSONObject): Double? {
    historyNumber(row.opt("durMin"))?.takeIf { it >= 0 }?.let { return it }
    val points = row.optJSONArray("pts") ?: return null
    val ordered = (0 until points.length()).mapNotNull(points::optJSONObject)
        .mapNotNull { p -> historyNumber(p.opt("t"))?.takeIf { it in 946_684_800_000.0..4_102_444_800_000.0 }?.let { it to p } }
        .sortedBy { it.first }
    if (ordered.isEmpty()) return null
    historyNumber(ordered.last().second.opt("cf"))?.takeIf { it >= 0 }?.let { return it }
    return ((ordered.last().first - ordered.first().first) / 60000.0).takeIf { it > 0 }
}

/** 充电外推结果（照 chargelog.js 的 fit：最近 60 分钟、至少 3 条、跨度 ≥ 4 分钟）。 */
internal data class ChargeEta(
    val ratePerHour: Double,
    val etaMinutes: Double?,
    val atMs: Long?,
    val stalled: Boolean,
    val samples: Int,
    val spanMinutes: Double,
)

private const val ETA_WINDOW_MIN = 60.0
private const val ETA_MIN_SPAN_MIN = 4.0
private const val ETA_MIN_SLOPE = 0.02 // %/分钟：≤1.2%/小时 视为没在涨
private const val ETA_MAX_MINUTES = 12 * 60.0
private const val ETA_MAX_GAP_MS = 5 * 60_000L

/**
 * 从本段采样里按最近增速外推充满时间。
 *
 * 口径与原版一致：样本不够就返回 null（宁可不写，也不给一个误导的钟点）；
 * 最后一条采样超过 5 分钟也判为过期；近 12 小时算不出来的不给钟点。
 */
internal fun chargeEta(points: List<JSONObject>, nowMs: Long = System.currentTimeMillis()): ChargeEta? {
    val samples = points.mapNotNull { p ->
        val t = historyNumber(p.opt("t"))?.takeIf { it > 0 && it <= nowMs }?.toLong() ?: return@mapNotNull null
        Triple(t, p.optInt("soc", -1).takeIf { it in 0..100 }?.toDouble(), p)
    }.sortedBy { it.first }.distinctBy { it.first }
    if (samples.isEmpty() || nowMs - samples.last().first > ETA_MAX_GAP_MS) return null
    var start = 0
    for (i in samples.indices) {
        val sample = samples[i]
        val soc = sample.second
        if (soc == null) { start = i + 1; continue }
        if (i == 0) continue
        val previous = samples[i - 1]
        val previousSoc = previous.second
        val cf = historyNumber(sample.third.opt("cf"))?.takeIf { it >= 0 }
        val previousCf = historyNumber(previous.third.opt("cf"))?.takeIf { it >= 0 }
        if (sample.third.optBoolean("gap") || sample.third.optBoolean("healthGap") ||
            sample.first - previous.first > ETA_MAX_GAP_MS || previousSoc == null ||
            soc < previousSoc || cf != null && previousCf != null && cf < previousCf) start = i
    }
    val series = samples.drop(start).mapNotNull { p -> p.second?.let { p.first to it } }
    if (series.size < 3) return null
    val xEnd = series.last().first
    // A sparse recent window must not fall back across a gap into an older charging session.
    val window = series.filter { it.first >= xEnd - (ETA_WINDOW_MIN * 60_000).toLong() }
    if (window.size < 3) return null
    val spanMin = (window.last().first - window.first().first) / 60000.0
    if (spanMin < ETA_MIN_SPAN_MIN) return null
    val n = window.size
    val mx = window.sumOf { (it.first - xEnd) / 60000.0 } / n
    val my = window.sumOf { it.second } / n
    var numr = 0.0
    var den = 0.0
    for ((t, soc) in window) {
        val x = (t - xEnd) / 60000.0 - mx
        numr += x * (soc - my)
        den += x * x
    }
    val slope = if (den > 0) numr / den else 0.0
    val soc = window.last().second
    val left = max(0.0, 100.0 - soc)
    val etaMin = if (slope > ETA_MIN_SLOPE && left > 0) left / slope else null
    return ChargeEta(
        ratePerHour = slope * 60,
        etaMinutes = etaMin,
        atMs = etaMin?.takeIf { it <= ETA_MAX_MINUTES }?.let { xEnd + (it * 60_000).toLong() },
        stalled = slope <= ETA_MIN_SLOPE,
        samples = n,
        spanMinutes = spanMin,
    )
}

/** 卡头时间：原版 fmtClock（跨天加「明天」）。 */
@Composable
internal fun chargeClock(atMs: Long): String {
    val calendar = java.util.Calendar.getInstance().apply { timeInMillis = atMs }
    val hm = String.format(java.util.Locale.ROOT, "%02d:%02d",
        calendar.get(java.util.Calendar.HOUR_OF_DAY), calendar.get(java.util.Calendar.MINUTE))
    val tomorrowStart = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        add(java.util.Calendar.DAY_OF_YEAR, 1)
    }
    return if (atMs >= tomorrowStart.timeInMillis) stringResource(R.string.home_charge_tomorrow, hm) else hm
}

/** 相对时间（原版 M.relTime）：刚刚 / N 分钟前 / N 小时前 / N 天前。 */
@Composable
internal fun homeRelativeTime(atMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val minutes = ((nowMs - atMs) / 60000.0).coerceAtLeast(0.0)
    return when {
        minutes < 1 -> stringResource(R.string.home_charge_just_now)
        minutes < 60 -> minutes.toInt().let { pluralStringResource(R.plurals.home_charge_minutes_ago, it, it) }
        minutes < 60 * 24 -> (minutes / 60).toInt().let { pluralStringResource(R.plurals.home_charge_hours_ago, it, it) }
        else -> (minutes / (60 * 24)).toInt().let { pluralStringResource(R.plurals.home_charge_days_ago, it, it) }
    }
}
/**
 * 「正在充电」卡（原版 charge-card）：只在充电中显示。
 *
 * @param powerW 充电功率（W）。车机自报优先，缺了按电压 × 电流现算，都没有就不画那一格。
 * @param tempC 电池温度（℃）。0 视为「没上报」（实测未充电时车机给 "0"），整格消失。
 * @param currentA 充电电流（A）。
 */
@Composable
internal fun HomeChargingCard(
    title: String,
    subtitle: String?,
    powerW: Double?,
    tempC: Double?,
    currentA: Double?,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    HomeSurfaceCard(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(
            Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = COUITheme.textStyles.headlineXS, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!subtitle.isNullOrBlank()) {
                        Text(subtitle, style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                // 原版卡头右侧是一颗小箭头（.iconbtn.sm），不是「查看详情」文字按钮：
                // 文字按钮会挤掉标题宽度让「充电中，预计 01:06 充满」折成两行。
                Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp),
                    tint = COUITheme.colorScheme.labelTertiary)
            }
            // 三格只画有读数的项（原版 chgTiles 会 filter 掉空项）：车机没上报电池温度就整格消失，
            // 不留一个「—」占位（实测这批车机 charging 时 batteryTemp 常为 null/0）。
            val cells = buildList {
                powerW?.let { add(Triple(stringResource(R.string.home_charge_power), homeFormat(it, 0), "W")) }
                tempC?.let { add(Triple(stringResource(R.string.home_temperature), homeFormat(it, 1), "℃")) }
                currentA?.let { add(Triple(stringResource(R.string.home_charge_current), homeFormat(it, 1), "A")) }
            }
            if (cells.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    cells.forEach { (label, value, unit) ->
                        ChargeMetricCell(label, value, unit, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** 三格读数（原版 U.tile）：上小标题，下大数值 + 单位。缺值单位一起收起来。 */
@Composable
private fun ChargeMetricCell(title: String, value: String, unit: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = COUITheme.textStyles.headlineM, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            if (unit.isNotBlank()) {
                Text(unit, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.padding(start = 1.dp, bottom = 3.dp))
            }
        }
    }
}


/**
 * 充电详情面板（原版 chargeSheet）：结论 + 电量曲线 + 读数三格 + 完整记录入口。
 *
 * 数据全部来自本机采样（ChargeLog）；车机不给剩余时间，所以时间一律写「按当前增速」，
 * 样本不够就只说明原因，不给钟点。
 */
@Composable
internal fun CouiChargeSheetContent(
    ledger: ChargeLedger,
    powerW: Double?,
    tempC: Double?,
    currentA: Double?,
    chargedForMinutes: Double?,
    soc: Double?,
    onOpenHistory: () -> Unit,
    displayScale: Int = 1,
) {
    val current = ledger.current
    val eta = current?.let { chargeEta(it.points) }
    val lastSoc = current?.socEnd ?: soc?.roundToInt()
    val big: String
    val sub: String
    when {
        current == null && eta == null -> {
            big = stringResource(R.string.home_charge_no_session)
            sub = stringResource(R.string.home_charge_no_session_hint)
        }
        eta == null -> {
            big = stringResource(R.string.home_charge_not_enough)
            sub = stringResource(R.string.home_charge_not_enough_hint,
                current?.points?.size ?: 0, current?.let { homeDurationShort(it.minutes ?: 0.0) } ?: "—")
        }
        eta.stalled -> {
            big = stringResource(R.string.home_charge_stalled)
            sub = stringResource(R.string.home_charge_stalled_hint, homeDurationShort(eta.spanMinutes),
                homeFormat(eta.ratePerHour, 1))
        }
        eta.atMs == null -> {
            big = stringResource(R.string.home_charge_remaining, homeDuration(eta.etaMinutes ?: 0.0))
            sub = stringResource(R.string.home_charge_remaining_hint, homeFormat(eta.ratePerHour, 1))
        }
        else -> {
            big = stringResource(R.string.home_charge_remaining, homeDuration(eta.etaMinutes ?: 0.0))
            sub = stringResource(R.string.home_charge_finish_at, chargeClock(eta.atMs), homeFormat(eta.ratePerHour, 1),
                homeDurationShort(eta.spanMinutes), eta.samples)
        }
    }
    // 结论块：面板第一眼先读「还要多久」，不先看图表。
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(big, style = COUITheme.textStyles.headlineS, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(sub, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }
    }
    // 四格同样只画有读数的项（用户要求：电池温度没上报就隐藏整格，不留「—」）。
    HistoryStatGrid(
        cells = buildList {
            lastSoc?.let { add(Triple(stringResource(R.string.home_soc), it.toString(), "%")) }
            chargedForMinutes?.takeIf { it > 0 }?.let {
                add(Triple(stringResource(R.string.home_charge_duration), homeDuration(it), ""))
            }
            powerW?.let { add(Triple(stringResource(R.string.home_charge_power), homeFormat(it, 0), "W")) }
            tempC?.let { add(Triple(stringResource(R.string.home_temperature), homeFormat(it, 1), "℃")) }
            currentA?.let { add(Triple(stringResource(R.string.home_charge_current), homeFormat(it, 1), "A")) }
        },
    )
    if (current != null && current.points.isNotEmpty()) {
        // 多指标曲线（原版 chgVisible）：电量 / 电压 / 电流 / 功率可以各自开关，默认功率 + 电量。
        // 每条序列 0 起、峰值自适应并留顶部余量（用户要求），关掉的完全不画。
        val metrics = listOf(
            ChargeMetric(R.string.home_soc, R.string.home_soc_unit, "soc", 0),
            ChargeMetric(R.string.home_charge_power, R.string.home_charge_watt, "w", 1),
            ChargeMetric(R.string.home_voltage, R.string.home_unit_v, "v", 2),
            ChargeMetric(R.string.home_charge_current, R.string.home_charge_ampere, "a", 3),
        )
        var visible by remember(current.id) { mutableStateOf(setOf("soc", "w")) }
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.home_charge_curve), style = COUITheme.textStyles.headlineS,
                    modifier = Modifier.padding(horizontal = 16.dp))
                // 开关用 Chip：与全站「筛选/开关」控件同一种样子，可多选。
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    metrics.forEach { metric ->
                        val label = stringResource(metric.title)
                        Chip(selected = metric.key in visible, onClick = {
                            visible = if (metric.key in visible) visible - metric.key else visible + metric.key
                        }, label = label)
                    }
                }
                val series = metrics.filter { it.key in visible }
                    .map { metric ->
                        CouiChartSeries(
                            label = stringResource(metric.title),
                            unit = stringResource(metric.unit),
                            points = chargeCurvePoints(current.points, metric.field, displayScale),
                            colorIndex = metric.colorIndex,
                        )
                    }
                CouiMultiSeriesChart(series = series, modifier = Modifier.fillMaxWidth())
            }
        }
    }
    // 采样明细：充电电流已经在上面格子里，这里只给采样条数与跨度，避免同一读数出现两次。
    if (current != null) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            CardListGroup {
                item {
                    BasicComponent(title = stringResource(R.string.home_charge_samples),
                        summary = stringResource(R.string.home_charge_samples_value, current.points.size,
                            homeDurationShort(current.minutes ?: 0.0)))
                }
            }
        }
    }
    Button(
        onClick = onOpenHistory,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        minHeight = 44.dp,
        colors = ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary,
        ),
    ) { Text(stringResource(R.string.home_charge_open_history), style = COUITheme.textStyles.bodyM) }
}

/** 曲线指标：标题 / 单位 / 采样点字段 / 配色序位。 */
private data class ChargeMetric(val title: Int, val unit: Int, val key: String, val colorIndex: Int) {
    val field: String get() = key
}

/** 采样点 → 曲线点：缺读数留空（曲线断开），不用 0 补。 */
internal fun chargeCurvePoints(points: List<JSONObject>, field: String, scale: Int = 1): List<CouiHistoryPoint> {
    var gap = false
    return points.mapNotNull { p ->
        val time = historyNumber(p.opt("t"))?.toLong()?.takeIf { it > 0 } ?: return@mapNotNull null
        val rawValue = when (field) {
            "soc" -> p.optInt("soc", -1).takeIf { it in 0..100 }?.toDouble()
            "v" -> historyNumber(p.opt("v"))?.takeIf { it > 0 }
            "a" -> historyNumber(p.opt("a"))?.takeIf { it >= 0 }
            // 采样点的功率字段是 w；缺失时按电压 × 电流现算（原版 powerWatt 口径）。
            "w" -> historyNumber(p.opt("w"))?.takeIf { it >= 0 }
                ?: chargeWatt(historyNumber(p.opt("v")), historyNumber(p.opt("a")), null)
            else -> null
        }
        val value = batteryDisplayValue(rawValue, field, scale)
        val gapReason = p.optString("gapReason")
        val gapBefore = p.optBoolean("gap") || gap
        val softSampleGap = value != null && gapReason == "sample-gap"
        val hardGapBefore = value == null || (gapBefore && !softSampleGap)
        if (value == null) gap = true
        CouiHistoryPoint(
            time, value, gapBefore = gapBefore, hardGapBefore = hardGapBefore,
        ).also { if (value != null) gap = false }
    }.sortedBy { it.timeMs }
}

/**
 * 电池信息面板（原版 batterydetail 的「实时读数 + 充电记录」两段）。
 *
 * 健康/容量这类长期统计放在「电池详情」页（本机电量历史），这里只给当前读数与最近几段充电，
 * 两个入口的分工和原版一致：面板看现状，页面看历史。
 */
@Composable
internal fun CouiBatterySheetContent(
    battery: JSONObject,
    voltage: Double?,
    currentA: Double?,
    powerW: Double?,
    tempC: Double?,
    soc: Double?,
    ledger: ChargeLedger,
    onOpenHistory: () -> Unit,
) {
    // 读数行只画真实存在的项：车机没上报的那一项整行消失，不显示「—」占位。
    val rows = buildList {
        soc?.let { add(stringResource(R.string.home_soc) to stringResource(R.string.ch_value_unit, homeFormat(it, 0), "%")) }
        voltage?.let { add(stringResource(R.string.home_voltage) to stringResource(R.string.ch_value_unit, homeFormat(it, 1), "V")) }
        currentA?.let { add(stringResource(R.string.home_current) to stringResource(R.string.ch_value_unit, homeFormat(it, 1), "A")) }
        powerW?.let { add(stringResource(R.string.home_charge_power) to stringResource(R.string.ch_value_unit, homeFormat(it, 0), "W")) }
        tempC?.let { add(stringResource(R.string.home_temperature) to stringResource(R.string.ch_value_unit, homeFormat(it, 1), "℃")) }
        historyNumber(battery.opt("hmiRidableMile"))?.takeIf { it > 0 }?.let {
            add(stringResource(R.string.home_battery_ridable) to stringResource(R.string.ch_value_unit, homeFormat(it, 0), "km"))
        }
    }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        CardListGroup {
            if (rows.isEmpty()) {
                item { BasicComponent(summary = stringResource(R.string.home_battery_no_stats)) }
            } else {
                rows.forEachIndexed { index, (label, value) ->
                    item(key = "row$index") { BasicComponent(title = label, summary = value) }
                }
            }
        }
    }
    PreferenceCategory(title = stringResource(R.string.home_charge_records))
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        CardListGroup {
            val recent = ledger.sessions.take(3)
            if (recent.isEmpty()) {
                item { BasicComponent(summary = stringResource(R.string.home_charge_records_empty)) }
            } else {
                recent.forEachIndexed { index, session ->
                    item(key = "session$index") {
                        val start = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(session.fromMs))
                        val delta = if (session.socStart != null && session.socEnd != null)
                            "${session.socStart}% → ${session.socEnd}%" else null
                        val span = session.minutes?.let { homeDuration(it) }
                        BasicComponent(
                            title = start,
                            summary = listOfNotNull(
                                if (!session.ended) stringResource(R.string.ch_session_open) else null,
                                delta, span,
                            ).joinToString(" · ").ifBlank { stringResource(R.string.home_no_reading) },
                        )
                    }
                }
            }
        }
    }
    Button(
        onClick = onOpenHistory,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        minHeight = 44.dp,
        colors = ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary,
        ),
    ) { Text(stringResource(R.string.home_battery_open_history), style = COUITheme.textStyles.bodyM) }
}

/** 从 vehicle_home 的 `chargeTimeString`（"1h54min"）解析已充分钟数。 */
internal fun chargeChargedMinutes(home: JSONObject): Double? {
    val text = homeText(home, "chargeTimeString").trim()
    if (text.isBlank()) return null
    val match = Regex("^(?:(\\d+)\\s*h)?\\s*(\\d+)\\s*min$", RegexOption.IGNORE_CASE).find(text) ?: return null
    val hours = match.groupValues[1].toDoubleOrNull() ?: 0.0
    val minutes = match.groupValues[2].toDoubleOrNull() ?: return null
    return (hours * 60 + minutes).takeIf { it > 0 }
}

/**
 * 充电功率与电流的口径（原版 MODEL.powerWatt / currentAmp）：
 * 自报功率优先，缺了按电压 × 电流；电流在「电压 × 电流」与自报功率偏差超过 20% 时按功率反推。
 */
internal fun chargeWatt(voltage: Double?, currentA: Double?, declaredW: Double?): Double? {
    declaredW?.takeIf { abs(it) > 0 }?.let { return it.roundToInt().toDouble() }
    if (voltage == null || currentA == null) return null
    return (voltage * currentA).roundToInt().toDouble()
}

internal fun chargeAmp(voltage: Double?, currentA: Double?, declaredW: Double?): Double? {
    val p = declaredW?.takeIf { abs(it) > 0 } ?: return currentA
    val v = voltage?.takeIf { it > 0 } ?: return currentA
    if (currentA == null || abs(v * currentA - p) > abs(p) * 0.2) {
        return (p / v * 10).roundToInt() / 10.0
    }
    return currentA
}

/** 未用到的数组兼容读取（充电账本旧快照可能是裸数组） */
@Suppress("unused")
private fun JSONArray.chargeRows(): List<JSONObject> =
    (0 until minOf(length(), 100)).mapNotNull(::optJSONObject)

/** 原版 recent-charge-card：默认收起，展开看健康/剩余里程/本次充入量及充后用车。 */
@Composable
internal fun CouiRecentChargeCard(
    repository: CouiRepository,
    state: CouiState,
    ledger: ChargeLedger,
    onOpenHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val identity = couiBatteryIdentity(state)
    var expanded by remember(identity) { mutableStateOf(false) }
    val range = rememberCouiRangeSnapshot(state, ledger)
    val usage = range.usage
    val used = usage.used
    val km = usage.km
    val per10 = usage.per10
    val days = usage.days
    val dayText = days?.let { if (it == 0) stringResource(R.string.cb_less_day) else stringResource(R.string.cb_days, it) }
    val short = listOfNotNull(dayText, km?.let { couiHistoryNumber(it, 1) + " km" }).joinToString(" · ")
    HomeSurfaceCard(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column {
            // 标题行是一整块可点控件；打开记录始终是独立 bottom sheet。
            BasicComponent(title = stringResource(R.string.cb_charge_info),
                summary = short.takeIf { it.isNotBlank() }?.let { stringResource(R.string.cb_since_charge) + " · $it" },
                onClick = { expanded = !expanded },
                endActions = { Icon(COUIIcons.ExpandMore,
                    stringResource(if (expanded) R.string.cb_collapse else R.string.cb_expand), Modifier.size(20.dp).rotate(if (expanded) 180f else 0f)) })
            androidx.compose.animation.AnimatedVisibility(
                visible = expanded,
                modifier = Modifier.fillMaxWidth(),
                enter = androidx.compose.animation.expandVertically(expandFrom = Alignment.Top) + androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.shrinkVertically(shrinkTowards = Alignment.Top) + androidx.compose.animation.fadeOut(),
            ) {
                val (data, loading) = rememberCouiBatteryData(repository, state)
                val last = (data.ledger.latestEnded ?: ledger.latestEnded)?.takeIf {
                    it.points.size >= 2 && it.toMs > it.fromMs && it.toMs <= System.currentTimeMillis()
                }
                val summary = last?.let { data.displaySummaries[it.id] }
                val energy = summary?.optJSONObject("energy")
                val estimated = (historyNumber(energy?.opt("estimatedMin")) ?: 0.0) > 0
                val kwh = historyNumber(energy?.opt("totalKwh")) ?: historyNumber(summary?.opt("kwh"))
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (last == null) {
                        Text(stringResource(if (loading) R.string.cb_loading else if (data.error) R.string.cb_read_error else R.string.cb_no_records),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    } else {
                    Text(listOf(couiHistoryTime(last.fromMs), couiHistoryTime(last.toMs)).joinToString(" – ") +
                        if (last.socStart != null && last.socEnd != null) " · ${last.socStart}% → ${last.socEnd}%" else "",
                        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    val empty = range.display.empty
                    val low = range.display.low
                    val remaining = range.display.value
                    // 旧版 recent-charge-stats 是一个连续两列网格；未知健康仍占本来的两格。
                    val healthLabel = stringResource(R.string.cb_health)
                    val healthExplanation = couiHealthExplanation(data)
                    val remainingExplanation = stringResource(R.string.crp_remaining_unavailable)
                    val cells = buildList {
                        val percent = data.health?.let(::couiHealthPercent)
                        val capacity = data.capacity?.let { historyNumber(it.opt("ah")) }
                        add(Triple(stringResource(R.string.cb_health), percent?.let { couiHistoryNumber(it, 1) } ?: "—", if (percent != null) "%" else ""))
                        add(Triple(stringResource(R.string.cb_capacity), capacity?.let { couiHistoryNumber(it, 2) } ?: "—", if (capacity != null) "Ah" else ""))
                        add(Triple(stringResource(R.string.cb_remaining), when {
                            empty -> stringResource(R.string.cb_depleted); low -> stringResource(R.string.cb_reserve)
                            remaining != null -> stringResource(R.string.crp_approx, couiHistoryNumber(remaining, 1)); else -> "—"
                        }, if (remaining != null && !low && !empty) "km" else ""))
                        if (kwh != null) add(Triple(stringResource(if (estimated) R.string.cb_energy_estimated else R.string.cb_energy_measured),
                            couiHistoryNumber(kwh, 3), "kWh"))
                        (historyNumber(summary?.opt("durMin")) ?: last.minutes)?.takeIf { it > 0 }?.let {
                            add(Triple(stringResource(R.string.cb_duration), homeDuration(it), ""))
                        }
                        dayText?.let { add(Triple(stringResource(R.string.cb_since_charge), it, "")) }
                        km?.let { add(Triple(stringResource(R.string.cb_driven), couiHistoryNumber(it, 1), "km")) }
                        used?.let { add(Triple(stringResource(R.string.cb_used), couiHistoryNumber(it, 0), "%")) }
                        per10?.let { add(Triple(stringResource(R.string.cb_per10), couiHistoryNumber(it, 1), "km")) }
                    }
                    cells.chunked(2).forEach { pair -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        pair.forEach { (label, value, unit) ->
                            when {
                                label == healthLabel -> BatteryStat(label, value, unit, Modifier.weight(1f), tooltip = healthExplanation)
                                label == stringResource(R.string.cb_remaining) && value == "—" -> BatteryStat(label, value, unit, Modifier.weight(1f), tooltip = remainingExplanation)
                                else -> BatteryStat(label, value, unit, Modifier.weight(1f))
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    } }
                    if (range.preferences.mode == "estimated" && remaining != null) Text(stringResource(R.string.cb_range_note), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (last != null) Text(stringResource(R.string.cb_charge_estimate_note), Modifier.weight(1f),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        else Spacer(Modifier.weight(1f))
                        SmallSecondaryButton(stringResource(R.string.cb_records), onClick = onOpenHistory)
                    }
                }
            }
        }
    }
}
