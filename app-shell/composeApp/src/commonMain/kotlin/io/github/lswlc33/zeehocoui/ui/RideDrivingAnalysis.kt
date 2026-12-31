package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.stringResource

internal fun rideEventRate(count: Double?, km: Double?): Double? {
    if (km == null || km <= 0 || count == null || count < 0) return null
    return (count * 100 / km).takeIf(Double::isFinite)
}

internal fun rideKmPerTen(km: Double?, soc: List<AndroidRidePoint>, bounds: LongRange?): Double? {
    if (km == null || km <= 0) return null
    val drop = androidRideDaySocDrop(soc, listOf(bounds)) ?: return null
    return (km * 10 / drop).takeIf { drop > 0 && it.isFinite() }
}

internal data class RideSpeedTimes(val bandMs: List<Long>) {
    val totalMs = bandMs.sum()
    val movingMs = totalMs - bandMs.first()
}

/** Hold each recorded speed until the next valid sample, never beyond the ride or across a break. */
internal fun rideSpeedTimes(speed: List<AndroidRidePoint>, bounds: LongRange?): RideSpeedTimes? {
    if (bounds == null) return null
    val bands = MutableList(5) { 0L }
    for (i in 1 until speed.size) {
        val first = speed[i - 1]
        val next = speed[i]
        val v = first.value ?: continue
        if (next.gapBefore || next.value == null || next.timeMs - first.timeMs !in 1..RideTrackPolicy.MAX_INTERPOLATION_MS) continue
        val duration = minOf(bounds.last, next.timeMs) - maxOf(bounds.first, first.timeMs)
        if (duration <= 0) continue
        val index = when {
            v == 0.0 -> 0
            v <= 20 -> 1
            v <= 40 -> 2
            v <= 60 -> 3
            else -> 4
        }
        bands[index] += duration
    }
    return RideSpeedTimes(bands).takeIf { it.totalMs > 0 }
}

@Composable
internal fun RideDrivingAnalysis(
    record: JsonObject, speed: List<AndroidRidePoint>, soc: List<AndroidRidePoint>, bounds: LongRange?,
) {
    val distance = remember(record, soc, bounds) { rideKmPerTen(record.number("rideMileage"), soc, bounds) }
    val times = remember(speed, bounds) { rideSpeedTimes(speed, bounds) }
    val styles = COUITheme.textStyles
    val colors = COUITheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(Res.string.battery_recent_per10, "10%"), Modifier.weight(1f), style = styles.bodyS)
            Text(distance?.let { androidRideNumber(it) + " km" } ?: "—", style = styles.headlineS)
        }
        if (distance == null) Text(stringResource(Res.string.ride_analysis_soc_hint),
            style = styles.bodyXS, color = colors.labelSecondary)
        Text(stringResource(Res.string.ride_analysis_bands), Modifier.padding(top = 8.dp), style = styles.headlineXS)
        if (times == null) {
            Text(stringResource(Res.string.ride_parity_no_samples), style = styles.bodyS, color = colors.labelSecondary)
            return@Column
        }
        fun percent(ms: Long) = androidRideNumber(ms * 100.0 / times.totalMs) + "%"
        Text(stringResource(Res.string.ride_analysis_motion, percent(times.movingMs), percent(times.bandMs.first())),
            style = styles.bodyS)
        val bandNames = listOf("0", "0 < v ≤ 20", "20 < v ≤ 40", "40 < v ≤ 60", "v > 60")
        times.bandMs.forEachIndexed { index, ms ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(bandNames[index], Modifier.width(88.dp), style = styles.bodyXS, color = colors.labelSecondary)
                Box(Modifier.weight(1f).height(6.dp).background(colors.container8, CircleShape)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(ms.toFloat() / times.totalMs).background(colors.primary, CircleShape))
                }
                Text(percent(ms), style = styles.bodyS)
            }
        }
        Text(stringResource(Res.string.ride_analysis_basis, androidRideNumber(times.totalMs / 60_000.0, 2)),
            style = styles.bodyXS, color = colors.labelSecondary)
    }
}
