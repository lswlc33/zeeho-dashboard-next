package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** A true result means only that the system picker was presented, not that anything was sent. */
public fun interface RidePosterShare {
    public suspend fun open(image: ImageBitmap): Boolean
}

public val LocalRidePosterShare = staticCompositionLocalOf<RidePosterShare?> { null }

/** The print model accepts only readouts and chart samples, never a record, route or vehicle. */
internal sealed interface RidePosterSeries {
    data class Trip(val interval: String?, val speed: List<AndroidRidePoint>) : RidePosterSeries
    data class Day(val distances: List<Double?>) : RidePosterSeries
    data class Month(val distances: List<Double?>) : RidePosterSeries
}

internal data class RidePosterStats(
    val period: String, val km: Double?, val minutes: Double?, val peakKmh: Double?,
    val series: RidePosterSeries, val carbonKg: Double? = null, val themeHour: Int? = null,
) {
    val date = if (series is RidePosterSeries.Month) androidRideDate("$period-01")?.take(7) ?: "—"
        else androidRideDate(period) ?: "—"
    val distance = androidRideNumber(km)
    val duration = androidRideMinutes(minutes)
    val average = androidRideNumber(androidRideAverageSpeed(km, minutes))
    val peak = androidRideNumber(peakKmh?.takeIf { it >= 0 })
}

internal fun ridePosterInterval(start: String, end: String, bounds: LongRange?): String? {
    fun clock(raw: String, sample: Long?): String? {
        val stamp = raw.trim().replace('T', ' ')
        val date = androidRideDate(stamp)
        val time = stamp.substringAfter(' ', "").take(5)
        if (date != null && time.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))) return "$date $time"
        return sample?.let { formatHomeLocalDateTime(it, "yyyy-MM-dd HH:mm") }
    }
    val from = clock(start, bounds?.first) ?: return null
    val to = clock(end, bounds?.last) ?: return null
    if (to < from) return null
    val finish = if (from.take(10) == to.take(10)) to.takeLast(5) else to
    return from.takeLast(5) + " – " + finish
}

internal fun ridePosterMonthDistances(month: String, today: String, days: List<AndroidRideDay>): List<Double?> {
    val count = if (month == today.take(7)) today.takeLast(2).toInt()
        else androidRideMonthLength(month.take(4).toInt(), month.takeLast(2).toInt())
    val mileage = days.associate { it.date to it.mileage }
    return (1..count).map { mileage[month + "-" + it.toString().padStart(2, '0')] }
}

internal data class RidePosterLabels(
    val heading: String, val detail: String, val chart: String, val empty: String,
    val duration: String, val average: String, val peak: String, val brand: String,
)

internal enum class RidePosterTheme(val sky: Color, val horizon: Color, val accent: Color) {
    Morning(Color(0xFF42527A), Color(0xFFFF9A76), Color(0xFFFFD69C)),
    Forenoon(Color(0xFF185C70), Color(0xFF65D9D2), Color(0xFFB5F4D2)),
    Noon(Color(0xFF28617E), Color(0xFFFFC45B), Color(0xFFFFE5A3)),
    Afternoon(Color(0xFF4B4D83), Color(0xFFFF8E68), Color(0xFFFFC18F)),
    Evening(Color(0xFF563D70), Color(0xFFEF786C), Color(0xFFFFB18E)),
    LateNight(Color(0xFF25385D), Color(0xFF6679B7), Color(0xFFAABEFF)),
    Predawn(Color(0xFF172B48), Color(0xFF526A8A), Color(0xFF9AB8D9));
}

internal fun ridePosterHour(raw: String?): Int? {
    val time = raw?.trim()?.replace('T', ' ')?.substringAfter(' ', "")?.take(2)?.toIntOrNull()
    return time?.takeIf { it in 0..23 }
}
internal fun ridePosterTheme(hour: Int): RidePosterTheme = when (hour) {
    in 5..8 -> RidePosterTheme.Morning
    in 9..11 -> RidePosterTheme.Forenoon
    in 12..13 -> RidePosterTheme.Noon
    in 14..17 -> RidePosterTheme.Afternoon
    in 18..20 -> RidePosterTheme.Evening
    in 21..23 -> RidePosterTheme.LateNight
    else -> RidePosterTheme.Predawn
}

private fun ridePosterTheme(trip: RidePosterSeries.Trip): RidePosterTheme {
    val hour = trip.speed.firstOrNull()?.timeMs?.let { formatHomeLocalDateTime(it, "HH").toInt() }
        ?: trip.interval?.take(2)?.toIntOrNull()
        ?: 0
    return ridePosterTheme(hour)
}

@Composable
internal fun RidePosterCard(title: String, expandedState: MutableState<Boolean>? = null, content: @Composable () -> RidePosterStats) {
    val share = LocalRidePosterShare.current ?: return
    AndroidRideFold(title, expandedState) { RidePosterPreview(content(), share) }
}

@Composable
private fun RidePosterPreview(stats: RidePosterStats, share: RidePosterShare) {
    val series = stats.series
    val detail = when (series) {
        is RidePosterSeries.Trip -> series.interval ?: stringResource(Res.string.ride_poster_no_time)
        is RidePosterSeries.Day -> series.distances.size.takeIf { it > 0 }?.let {
            stringResource(Res.string.ride_poster_segments, it)
        }
        is RidePosterSeries.Month -> {
            val active = series.distances.filterNotNull().filter { it > 0 }
            active.maxOrNull()?.let {
                stringResource(Res.string.ride_poster_days, active.size) + "   ·   " +
                    stringResource(Res.string.ride_poster_best, androidRideNumber(it))
            }
        }
    }
    val carbon = stats.carbonKg?.let { stringResource(Res.string.feedback_ride_records_carbon) + " " + androidRideNumber(it) + " kg" }
    val labels = RidePosterLabels(
        stringResource(when (series) {
            is RidePosterSeries.Trip -> Res.string.ride_poster_heading
            is RidePosterSeries.Day -> Res.string.ride_poster_day
            is RidePosterSeries.Month -> Res.string.ride_poster_month
        }),
        listOfNotNull(detail, carbon).joinToString("   ·   "),
        stringResource(when (series) {
            is RidePosterSeries.Trip -> Res.string.ride_poster_speed
            is RidePosterSeries.Day -> Res.string.ride_poster_trip_km
            is RidePosterSeries.Month -> Res.string.ride_poster_daily_km
        }),
        stringResource(Res.string.ride_parity_no_samples), stringResource(Res.string.ride_parity_duration),
        stringResource(Res.string.ride_parity_average_speed), stringResource(Res.string.ride_parity_max_speed),
        stringResource(Res.string.ios_app_name),
    )
    val measurer = rememberTextMeasurer()
    val image = remember(stats, labels, measurer) { renderRidePoster(stats, labels, measurer) }
    val scope = rememberCoroutineScope()
    var sharing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Image(image, stringResource(Res.string.ride_poster_title),
            Modifier.fillMaxWidth().aspectRatio(4f / 5f).clip(RoundedCornerShape(16.dp)))
        Text(stringResource(if (series is RidePosterSeries.Trip) Res.string.ride_poster_trip_privacy else Res.string.ride_poster_privacy),
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary)
        if (failed) Text(stringResource(Res.string.ride_poster_failed), style = COUITheme.textStyles.bodyS)
        Button(enabled = !sharing, modifier = Modifier.fillMaxWidth(), onClick = {
            sharing = true
            failed = false
            scope.launch {
                try {
                    failed = !share.open(image)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                } finally {
                    sharing = false
                }
            }
        }) { Text(stringResource(Res.string.ride_poster_share)) }
    }
}

/** Poster artwork uses a fixed print palette, independent of the app theme and display density. */
internal fun renderRidePoster(stats: RidePosterStats, labels: RidePosterLabels, measurer: TextMeasurer): ImageBitmap {
    val image = ImageBitmap(1080, 1350)
    val series = stats.series
    val theme = when (series) {
        is RidePosterSeries.Trip -> ridePosterTheme(series)
        is RidePosterSeries.Day -> stats.themeHour?.let(::ridePosterTheme) ?: RidePosterTheme.Morning
        is RidePosterSeries.Month -> stats.themeHour?.let(::ridePosterTheme) ?: RidePosterTheme.Noon
    }
    val sky = theme.sky
    val horizon = theme.horizon
    val accent = theme.accent
    val night = Color(0xFF0B192A)
    val muted = Color(0xFFB3C4D6)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(1080f, 1350f)) {
        drawRideLandscape(night, sky, horizon, accent)
        fun label(text: String, x: Float, centerY: Float, width: Float, px: Int, color: Color,
                  weight: FontWeight = FontWeight.Medium, right: Boolean = false): Float {
            if (text.isEmpty()) return 0f
            val layout = measurer.measure(text, TextStyle(color = color, fontSize = px.sp, fontWeight = weight),
                softWrap = false, density = this, layoutDirection = LayoutDirection.Ltr)
            val fit = minOf(1f, width / layout.size.width)
            val length = layout.size.width * fit
            withTransform({
                translate(if (right) x - length else x, centerY - layout.size.height * fit / 2)
                scale(fit, fit, Offset.Zero)
            }) { drawText(layout) }
            return length
        }
        repeat(3) { i ->
            val x = 76f + i * 22f
            drawLine(accent.copy(alpha = 0.45f + i * 0.27f), Offset(x, 101f), Offset(x + 16f, 69f), 11f, StrokeCap.Round)
        }
        label(labels.heading, 164f, 85f, 470f, 43, Color.White, FontWeight.Bold)
        label(stats.date, 1008f, 85f, 350f, 38, accent, right = true)
        val width = label(stats.distance, 58f, 235f, 796f, 181, Color.White, FontWeight.ExtraBold)
        if (stats.km != null) label("km", 80f + width, 279f, 125f, 60, accent, FontWeight.Bold)
        label(labels.detail, 74f, 368f, 920f, 41, Color.White, FontWeight.SemiBold)
        fun metric(x: Float, name: String, value: String, speed: Boolean = false) {
            label(name, x, 754f, 282f, 33, muted)
            val w = label(value, x, 828f, if (speed) 198f else 279f, 60, Color.White, FontWeight.Bold)
            if (speed && value != "—") label("km/h", x + w + 12f, 839f, 84f, 29, accent)
        }
        metric(74f, labels.duration, stats.duration)
        metric(398f, labels.average, stats.average, true)
        metric(722f, labels.peak, stats.peak, true)
        drawRoundRect(Color.White.copy(alpha = 0.055f), Offset(46f, 909f), Size(988f, 301f), CornerRadius(36f))
        val trip = series as? RidePosterSeries.Trip
        val bars = when (series) {
            is RidePosterSeries.Day -> series.distances
            is RidePosterSeries.Month -> series.distances
            is RidePosterSeries.Trip -> emptyList()
        }
        val peak = trip?.speed?.mapNotNull { it.value }?.maxOrNull() ?: bars.filterNotNull().maxOrNull()
        val unit = if (trip != null) "km/h" else "km"
        label(labels.chart + "  ·  " + unit, 84f, 962f, 635f, 35, Color.White, FontWeight.SemiBold)
        if (peak == null) {
            label(labels.empty, 84f, 1087f, 900f, 34, muted)
        }
        if (peak != null) {
            label("↑ " + androidRideNumber(peak) + " " + unit, 996f, 962f, 276f, 32, accent, right = true)
            fun height(value: Double) = if (peak > 0) (value / peak * 136.0).toFloat() else 0f
            val baseline = 1146f
            repeat(3) { i ->
                val y = baseline - i * 68f
                drawLine(muted.copy(alpha = 0.16f), Offset(86f, y), Offset(994f, y), 2f)
            }
            if (trip != null) {
                val from = trip.speed.first().timeMs
                val to = trip.speed.last().timeMs
                for (segment in androidRideChartSegments(trip.speed, RideTrackPolicy.MAX_INTERPOLATION_MS)) {
                    val path = Path()
                    segment.forEachIndexed { index, point ->
                        val x = 86f + 908f * androidRideChartTimeFraction(point.timeMs, from, to).toFloat()
                        val y = baseline - height(point.value!!)
                        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        if (segment.size == 1) drawCircle(accent, 4f, Offset(x, y))
                    }
                    drawPath(path, accent, style = Stroke(5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                label(formatHomeLocalDateTime(from, "HH:mm"), 84f, 1178f, 300f, 28, muted)
                if (to > from) label(formatHomeLocalDateTime(to, "HH:mm"), 996f, 1178f, 300f, 28, muted, right = true)
            }
            if (bars.isNotEmpty()) {
                val pitch = 908f / bars.size
                val barWidth = (pitch * 0.66f).coerceAtMost(92f)
                bars.forEachIndexed { i, km ->
                    val x = 86f + (i + 0.5f) * pitch
                    if (km != null) {
                        val height = height(km).coerceAtLeast(4f)
                        drawRoundRect(if (km == peak) accent else horizon.copy(alpha = 0.8f),
                            Offset(x - barWidth / 2, baseline - height), Size(barWidth, height), CornerRadius(7f))
                    }
                    val step = (bars.size + 6) / 7
                    if (i % step == 0) {
                        val number = if (series is RidePosterSeries.Day && bars.size <= 7) androidRideNumber(km) else (i + 1).toString()
                        label(number, x - number.length * 8f, 1178f, 110f, 27, muted)
                    }
                }
            }
        }
        label(labels.brand, 74f, 1274f, 705f, 34, muted, FontWeight.Bold)
        repeat(12) { i ->
            val height = listOf(18f, 29f, 12f, 24f)[i % 4]
            val x = 828f + i * 15f
            drawLine(accent.copy(alpha = 0.2f + i * 0.07f), Offset(x, 1274f + height / 2),
                Offset(x + 8f, 1274f - height / 2), 5f, StrokeCap.Round)
        }
    }
    image.prepareToDraw()
    return image
}

private fun DrawScope.drawRideLandscape(night: Color, sky: Color, horizon: Color, accent: Color) {
    drawRect(Brush.verticalGradient(0f to night, 0.60f to sky, 1f to horizon, endY = 572f))
    val sun = Offset(808f, 524f)
    drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.35f), Color.Transparent), sun, 258f), 258f, sun)
    drawCircle(Color(0xFFFFF1CC), 85f, sun)
    listOf(110f, 136f).forEach { radius ->
        drawCircle(Color.White.copy(alpha = 0.25f), radius, sun, style = Stroke(2f))
    }
    drawPath(Path().apply {
        moveTo(0f, 522f); lineTo(113f, 483f); lineTo(214f, 535f); lineTo(384f, 463f)
        lineTo(441f, 498f); lineTo(502f, 478f); lineTo(704f, 572f); lineTo(843f, 542f)
        lineTo(955f, 464f); lineTo(1080f, 511f); lineTo(1080f, 730f); lineTo(0f, 730f); close()
    }, lerp(sky, horizon, 0.44f))
    drawPath(Path().apply {
        moveTo(0f, 463f); lineTo(196f, 515f); lineTo(268f, 552f); lineTo(373f, 533f)
        lineTo(603f, 603f); lineTo(816f, 563f); lineTo(1080f, 451f); lineTo(1080f, 730f); lineTo(0f, 730f); close()
    }, sky)
    drawPath(Path().apply {
        moveTo(0f, 519f); quadraticTo(311f, 577f, 609f, 602f)
        quadraticTo(839f, 599f, 1080f, 521f); lineTo(1080f, 1350f); lineTo(0f, 1350f); close()
    }, night)
    for (i in 0..37) {
        val x = i * 29f
        val edge = kotlin.math.abs(x - 540f) / 540f
        val y = 611f - 76f * edge * edge
        val h = (21 + (i * 37) % 80) * edge
        drawPath(Path().apply {
            moveTo(x, y - h); lineTo(x - h * 0.25f, y); lineTo(x + h * 0.25f, y); close()
        }, night)
    }
    val road = Path().apply {
        moveTo(588f, 599f); cubicTo(210f, 638f, 979f, 606f, 245f, 699f)
        lineTo(510f, 699f); cubicTo(909f, 607f, 312f, 638f, 633f, 599f); close()
    }
    drawPath(road, Brush.verticalGradient(listOf(accent, horizon, night), startY = 599f, endY = 701f))
}
