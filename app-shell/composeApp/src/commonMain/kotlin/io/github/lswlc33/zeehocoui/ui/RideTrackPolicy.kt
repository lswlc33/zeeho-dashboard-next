package io.github.lswlc33.zeehocoui.ui

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Only created inside the visible track session. Coordinates never enter the hidden telemetry path. */
internal enum class RideTrackSpeedSource { RECORDED, DERIVED, UNKNOWN }
internal enum class RideTrackMetricQuality { MEASURED, SMOOTHED, INTERPOLATED, LOW_CONFIDENCE, UNKNOWN }
internal data class RideTrackDynamics(
    val accelerationMps2: Double?,
    val decelerationMps2: Double?,
    val source: RideTrackSpeedSource,
    val quality: RideTrackMetricQuality,
    val reason: String? = null,
)

internal data class RideTrackSample(
    val longitude: Double,
    val latitude: Double,
    val x: Double,
    val y: Double,
    val timeMs: Long?,
    val speedKmh: Double?,
    val distanceMeters: Double?,
    val gapBefore: Boolean,
    val speedSource: RideTrackSpeedSource = RideTrackSpeedSource.RECORDED,
)

internal data class RideTrackVertex(val x: Double, val y: Double, val sourceIndex: Int, val gapBefore: Boolean)
internal data class RideTrackSpeedEdge(val startKmh: Double, val endKmh: Double)
internal data class RideTrackTimed(val sample: RideTrackSample, val sourceIndex: Int, val gapBefore: Boolean)
internal data class RideTrackFrame(
    val timeMs: Long,
    val x: Double?,
    val y: Double?,
    val speedKmh: Double?,
    val distanceMeters: Double?,
    val sourceIndex: Int?,
    val interpolated: Boolean = false,
    val dynamics: RideTrackDynamics = RideTrackDynamics(null, null, RideTrackSpeedSource.UNKNOWN, RideTrackMetricQuality.UNKNOWN, "no_sample"),
) { val missing: Boolean get() = x == null || y == null }

internal data class RideTrack(
    val samples: List<RideTrackSample>,
    val geometry: List<RideTrackVertex>,
    val timeline: List<RideTrackTimed>,
    val incomplete: Boolean,
    val truncated: Boolean,
    /** Distance from the first timed point, built from each row's segment distance. */
    val cumulativeDistanceMeters: List<Double?> = emptyList(),
) {
    val startMs: Long get() = timeline.firstOrNull()?.sample?.timeMs ?: 0L
    val endMs: Long get() = timeline.lastOrNull()?.sample?.timeMs ?: startMs
    val durationMs: Long get() = endMs - startMs
    val playable: Boolean get() = timeline.size >= 2 && durationMs > 0L
}

internal data class RideTrackViewport(val x: Double, val y: Double, val zoom: Double) {
    val scale: Double get() = 256.0 * 2.0.pow(zoom)
}
internal data class RideTrackBounds(val minX: Double, val maxX: Double, val minY: Double, val maxY: Double)
internal data class RideTrackTileKey(val z: Int, val x: Int, val y: Int)
internal data class RideTrackTile(val key: RideTrackTileKey, val left: Int, val top: Int, val width: Int, val height: Int)

/** Pure production policy, also executed by the offline regression. No Android, network or storage. */
internal object RideTrackPolicy {
    const val MAX_ROWS = 100_000
    const val MAX_GEOMETRY = 1_800
    const val MAX_INTERPOLATION_MS = 300_000L
    private const val MAX_TEXT = 12_000_000
    private const val MIN_TIME = 946_684_800_000.0
    private const val MAX_TIME = 4_102_444_800_000.0
    val rates = listOf(0.5, 1.0, 1.5, 2.0, 4.0, 8.0, 16.0)

    fun parse(text: String?, checkActive: () -> Unit = {}): RideTrack {
        if (text.isNullOrBlank()) return RideTrack(emptyList(), emptyList(), emptyList(), false, false)
        val samples = ArrayList<RideTrackSample>()
        var skipped = false
        var incomplete = false
        var truncated = text.length > MAX_TEXT
        var lastTimed: RideTrackSample? = null
        val source = text.take(MAX_TEXT)
        // Never parse a partial row at the text-size limit.
        val safeSource = if (truncated) source.substringBeforeLast('&', "") else source
        for ((index, row) in safeSource.splitToSequence('&').withIndex()) {
            if (index >= MAX_ROWS) { truncated = true; break }
            if (index % 256 == 0) checkActive()
            val fields = row.split(',', limit = 6)
            val longitude = number(fields.getOrNull(0))
            val latitude = number(fields.getOrNull(1))
            if (longitude == null || latitude == null || longitude !in -180.0..180.0 || latitude !in -85.0..85.0) {
                skipped = true; incomplete = true; continue
            }
            val rawTime = number(fields.getOrNull(3))
            val time = rawTime?.takeIf { it in MIN_TIME..MAX_TIME && it % 1.0 == 0.0 }?.toLong()
            val previous = samples.lastOrNull()
            if (previous != null && previous.longitude == longitude && previous.latitude == latitude && previous.timeMs == time) continue
            // Duplicate/backward clocks are preview-only. Do not sort them into a made-up journey.
            val orderedTime = time?.takeIf { lastTimed?.timeMs == null || it > lastTimed.timeMs!! }
            if (orderedTime == null) incomplete = true
            if (orderedTime != null && lastTimed != null) {
                val delta = orderedTime - lastTimed.timeMs!!
                val meters = meters(lastTimed.longitude, lastTimed.latitude, longitude, latitude)
                // Reject obvious GPS teleports, but allow real long gaps as disconnected observations.
                if (delta <= MAX_INTERPOLATION_MS && meters > 100.0 && meters * 3_600.0 / delta > 250.0) {
                    skipped = true; incomplete = true; continue
                }
            }
            var x = normX(longitude)
            if (previous != null) {
                // Unwrap around the date line so a short crossing does not become a world-wide line.
                while (x - previous.x > 0.5) x -= 1.0
                while (x - previous.x < -0.5) x += 1.0
            }
            val gap = skipped || (previous != null && (previous.timeMs == null || orderedTime == null ||
                orderedTime - previous.timeMs > MAX_INTERPOLATION_MS))
            if (gap) incomplete = true
            val distanceMeters = number(fields.getOrNull(4))?.takeIf { it >= 0.0 }
            val recordedSpeed = number(fields.getOrNull(2))?.takeIf { it in 0.0..250.0 }
            val derivedSpeed = if (recordedSpeed == null && !gap && lastTimed != null && orderedTime != null && distanceMeters != null) {
                val deltaMs = orderedTime - lastTimed.timeMs!!
                (distanceMeters * 3_600.0 / deltaMs).takeIf { deltaMs in 1..MAX_INTERPOLATION_MS && it.isFinite() && it in 0.0..250.0 }
            } else null
            val speed = recordedSpeed ?: derivedSpeed
            val speedSource = when {
                recordedSpeed != null -> RideTrackSpeedSource.RECORDED
                derivedSpeed != null -> RideTrackSpeedSource.DERIVED
                else -> RideTrackSpeedSource.UNKNOWN
            }
            val sample = RideTrackSample(longitude, latitude, x, normY(latitude), orderedTime,
                speed, distanceMeters, gap, speedSource)
            samples += sample
            if (orderedTime != null) lastTimed = sample
            skipped = false
        }
        checkActive()
        val timed = ArrayList<RideTrackTimed>()
        var gap = false
        samples.forEachIndexed { index, sample ->
            gap = gap || sample.gapBefore || sample.timeMs == null
            if (sample.timeMs != null) {
                timed += RideTrackTimed(sample, index, gap)
                gap = false
            }
        }
        var cumulative = 0.0
        var cumulativeKnown = true
        val cumulativeDistance = samples.mapIndexed { index, sample ->
            if (index == 0) 0.0
            else {
                val segment = sample.distanceMeters
                if (cumulativeKnown && segment != null) {
                    cumulative += segment
                    cumulative
                } else {
                    cumulativeKnown = false
                    null
                }
            }
        }
        return RideTrack(samples, geometry(samples, checkActive), timed, incomplete || skipped, truncated, cumulativeDistance)
    }

    /** Geometry alone is reduced; every accepted millisecond sample stays in the replay timeline. */
    private fun geometry(samples: List<RideTrackSample>, checkActive: () -> Unit): List<RideTrackVertex> {
        if (samples.size <= MAX_GEOMETRY) return samples.mapIndexed { i, p -> RideTrackVertex(p.x, p.y, i, p.gapBefore) }
        val indices = mutableSetOf(0, samples.lastIndex)
        val bucket = ceil(samples.size.toDouble() / (MAX_GEOMETRY / 6 - 1)).toInt()
        for (start in samples.indices step bucket) {
            checkActive()
            val end = min(samples.size, start + bucket)
            val range = start until end
            indices += start; indices += end - 1
            indices += range.minBy { samples[it].x }; indices += range.maxBy { samples[it].x }
            indices += range.minBy { samples[it].y }; indices += range.maxBy { samples[it].y }
        }
        val result = ArrayList<RideTrackVertex>(indices.size)
        var previous = -1
        for (index in indices.sorted()) {
            // A missing section is never accidentally joined by downsampling over its boundary.
            val gap = (previous + 1..index).any { samples[it].gapBefore }
            val point = samples[index]
            result += RideTrackVertex(point.x, point.y, index, gap)
            previous = index
        }
        return result
    }

    /** Color only a real adjacent interval; reduced geometry cannot vouch for omitted speed samples. */
    fun speedEdge(track: RideTrack, a: RideTrackVertex, b: RideTrackVertex): RideTrackSpeedEdge? {
        if (b.gapBefore || b.sourceIndex != a.sourceIndex + 1) return null
        val left = track.samples.getOrNull(a.sourceIndex) ?: return null
        val right = track.samples.getOrNull(b.sourceIndex) ?: return null
        if (right.gapBefore) return null
        val startMs = left.timeMs ?: return null
        val endMs = right.timeMs ?: return null
        if (endMs - startMs !in 1..MAX_INTERPOLATION_MS) return null
        val startSpeed = left.speedKmh?.takeIf { it.isFinite() && it in 0.0..250.0 } ?: return null
        val endSpeed = right.speedKmh?.takeIf { it.isFinite() && it in 0.0..250.0 } ?: return null
        return RideTrackSpeedEdge(startSpeed, endSpeed)
    }

    // Blue, green, yellow, then red. These anchors are independent of the app accent.
    private val speedColorAnchors = listOf(0.0 to 220f, 33.0 to 140f, 66.0 to 55f, 100.0 to 0f)

    internal fun speedColorHue(speedKmh: Double): Float {
        val speed = speedKmh.coerceIn(0.0, 100.0)
        val upper = speedColorAnchors.indexOfFirst { speed <= it.first }.coerceAtLeast(1)
        val (left, leftHue) = speedColorAnchors[upper - 1]
        val (right, rightHue) = speedColorAnchors[upper]
        return leftHue + (rightHue - leftHue) * ((speed - left) / (right - left)).toFloat()
    }

    /** Interior shader stops preserve intermediate hues and the clamped regions. */
    fun speedColorStops(edge: RideTrackSpeedEdge): List<Pair<Float, Float>> = buildList(6) {
        val start = edge.startKmh
        val end = edge.endKmh
        add(0f to speedColorHue(start))
        val anchors = if (start <= end) speedColorAnchors else speedColorAnchors.asReversed()
        for ((speed, hue) in anchors) {
            if (speed > minOf(start, end) && speed < maxOf(start, end)) {
                val fraction = ((speed - start) / (end - start)).toFloat()
                if (fraction > last().first && fraction < 1f) add(fraction to hue)
            }
        }
        add(1f to speedColorHue(end))
    }

    /** Playback is bounded to the timestamped route, even when the chart also contains earlier/later SOC. */
    fun replayTime(track: RideTrack, selectedMs: Long?): Long =
        (selectedMs ?: track.startMs).coerceIn(track.startMs, track.endMs)

    /** Never represent an unobserved time by pinning the preview to a clamped endpoint. */
    fun selectedFrame(track: RideTrack, selectedMs: Long?): RideTrackFrame? {
        if (selectedMs == null || selectedMs !in track.startMs..track.endMs) return null
        return frame(track, selectedMs)?.takeUnless { it.missing }
    }

    fun frame(track: RideTrack, requestedMs: Long): RideTrackFrame? {
        val rows = track.timeline
        if (rows.isEmpty()) return null
        val time = requestedMs.coerceIn(track.startMs, track.endMs)
        var low = 0; var high = rows.lastIndex
        while (low <= high) {
            val middle = (low + high) ushr 1
            val sampleTime = rows[middle].sample.timeMs!!
            if (sampleTime <= time) low = middle + 1 else high = middle - 1
        }
        val index = high.coerceAtLeast(0)
        val left = rows[index]
        val a = left.sample
        if (a.timeMs == time || index == rows.lastIndex) return observed(track, left, index)
        val right = rows[index + 1]
        val b = right.sample
        val duration = b.timeMs!! - a.timeMs!!
        if (right.gapBefore || duration !in 1..MAX_INTERPOLATION_MS) {
            return RideTrackFrame(time, null, null, null, null, null)
        }
        val fraction = (time - a.timeMs).toDouble() / duration
        fun blend(a: Double?, b: Double?): Double? = if (a == null || b == null) null else a + (b - a) * fraction
        val leftDistance = track.cumulativeDistanceMeters.getOrNull(left.sourceIndex)
        val rightDistance = track.cumulativeDistanceMeters.getOrNull(right.sourceIndex)
        val distance = if (leftDistance != null && rightDistance != null)
            blend(leftDistance, rightDistance) else null
        return RideTrackFrame(time, a.x + (b.x - a.x) * fraction, a.y + (b.y - a.y) * fraction,
            blend(a.speedKmh, b.speedKmh), distance, left.sourceIndex, interpolated = true,
            dynamics = interpolatedDynamics(a, b, duration))
    }

    private fun observed(track: RideTrack, point: RideTrackTimed, timelineIndex: Int): RideTrackFrame = point.sample.let {
        RideTrackFrame(it.timeMs!!, it.x, it.y, it.speedKmh,
            track.cumulativeDistanceMeters.getOrNull(point.sourceIndex), point.sourceIndex, false,
            dynamics(track, timelineIndex))
    }

    private fun interpolatedDynamics(a: RideTrackSample, b: RideTrackSample, durationMs: Long): RideTrackDynamics {
        val source = when {
            a.speedKmh == null || b.speedKmh == null -> RideTrackSpeedSource.UNKNOWN
            a.speedSource == RideTrackSpeedSource.RECORDED && b.speedSource == RideTrackSpeedSource.RECORDED -> RideTrackSpeedSource.RECORDED
            else -> RideTrackSpeedSource.DERIVED
        }
        if (b.gapBefore || a.speedKmh == null || b.speedKmh == null || durationMs !in 1..MAX_INTERPOLATION_MS) {
            return RideTrackDynamics(null, null, source, RideTrackMetricQuality.UNKNOWN, "missing_speed")
        }
        val acceleration = ((b.speedKmh - a.speedKmh) / 3.6) / (durationMs / 1000.0)
        if (!acceleration.isFinite()) return RideTrackDynamics(null, null, source, RideTrackMetricQuality.UNKNOWN, "invalid_value")
        return RideTrackDynamics(acceleration, (-acceleration).coerceAtLeast(0.0), source, RideTrackMetricQuality.INTERPOLATED)
    }

    private fun dynamics(track: RideTrack, timelineIndex: Int): RideTrackDynamics {
        val current = track.timeline.getOrNull(timelineIndex) ?: return RideTrackDynamics(null, null, RideTrackSpeedSource.UNKNOWN, RideTrackMetricQuality.UNKNOWN, "no_sample")
        val source = current.sample.speedSource
        if (current.gapBefore) return RideTrackDynamics(null, null, source, RideTrackMetricQuality.UNKNOWN, "gap_or_missing_time")
        val previous = track.timeline.getOrNull(timelineIndex - 1)
        val left = previous ?: current
        val right = if (previous != null) current else track.timeline.getOrNull(timelineIndex + 1)
            ?: return RideTrackDynamics(null, null, source, RideTrackMetricQuality.UNKNOWN, "insufficient_samples")
        if (right.gapBefore || right.sourceIndex != left.sourceIndex + 1) return RideTrackDynamics(null, null, source, RideTrackMetricQuality.UNKNOWN, "gap_or_missing_time")
        // Always subtract in chronological order, including the first frame's forward difference.
        val duration = right.sample.timeMs!! - left.sample.timeMs!!
        val result = interpolatedDynamics(left.sample, right.sample, duration)
        return if (result.accelerationMps2 == null) result else result.copy(quality =
            if (result.source == RideTrackSpeedSource.RECORDED) RideTrackMetricQuality.MEASURED else RideTrackMetricQuality.LOW_CONFIDENCE)
    }

    fun seek(track: RideTrack, progress: Float): Long {
        val safe = progress.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
        return track.startMs + (track.durationMs * safe.toDouble()).toLong()
    }

    /** Shortest interval between two published replay frames; bounds native map and metric work per second. */
    const val PUBLISH_BUDGET_NANOS = 32_000_000L

    /**
     * The clock keeps advancing every display frame; only publication to the map and metrics is bounded.
     * A 120 Hz screen therefore drives at most ~31 map updates per second instead of one per frame.
     */
    fun publishDue(nowNanos: Long, lastPublishedNanos: Long): Boolean =
        nowNanos - lastPublishedNanos >= PUBLISH_BUDGET_NANOS

    /** Monotonic elapsed wall time at the selected rate, never point index or a fixed animation length. */
    fun advance(startMs: Long, elapsedNanos: Long, rate: Double, endMs: Long): Long {
        val safeRate = rate.takeIf { it in rates } ?: 1.0
        val elapsedMs = elapsedNanos.coerceAtLeast(0).toDouble() / 1_000_000.0 * safeRate
        return (startMs + elapsedMs.coerceAtMost((endMs - startMs).coerceAtLeast(0).toDouble()).toLong()).coerceAtMost(endMs)
    }

    fun fit(track: RideTrack, width: Int, height: Int): RideTrackViewport {
        if (track.samples.isEmpty()) return RideTrackViewport(0.5, 0.5, 3.0)
        val minX = track.samples.minOf { it.x }; val maxX = track.samples.maxOf { it.x }
        val minY = track.samples.minOf { it.y }; val maxY = track.samples.maxOf { it.y }
        val availableW = max(1.0, width * 0.78)
        val availableH = max(1.0, height * 0.72)
        val scale = min(availableW / max(1e-9, maxX - minX), availableH / max(1e-9, maxY - minY))
        return RideTrackViewport((minX + maxX) / 2.0, (minY + maxY) / 2.0,
            log2(scale / 256.0).coerceIn(1.0, 17.0))
    }

    /** Cache once per track; playback follows in O(1), without fitting or scanning route points per frame. */
    fun bounds(track: RideTrack): RideTrackBounds? = track.samples.takeIf { it.isNotEmpty() }?.let { samples ->
        RideTrackBounds(samples.minOf { it.x }, samples.maxOf { it.x }, samples.minOf { it.y }, samples.maxOf { it.y })
    }

    /** Follow only at a scale that cannot contain the route; retain the user's chosen zoom. */
    fun follow(view: RideTrackViewport, bounds: RideTrackBounds?, frame: RideTrackFrame?, width: Int, height: Int,
        enabled: Boolean): RideTrackViewport {
        if (!enabled || bounds == null || width <= 0 || height <= 0) return view
        val x = frame?.x?.takeIf { it.isFinite() } ?: return view
        val y = frame.y?.takeIf { it.isFinite() } ?: return view
        // A pixel of tolerance avoids toggling follow for rounding at the viewport edge.
        val routeFits = (bounds.maxX - bounds.minX) * view.scale <= width + 1.0 &&
            (bounds.maxY - bounds.minY) * view.scale <= height + 1.0
        return if (routeFits) view else view.copy(x = x, y = y.coerceIn(0.0, 1.0))
    }

    /** Keep the in-flight batch alive while coalescing new viewports, rather than cancelling on every frame. */
    suspend fun <K> collectTileRequests(requests: Flow<Set<K>>, load: suspend (Set<K>) -> Unit) {
        requests.conflate().collect { load(it) }
    }

    fun transform(view: RideTrackViewport, width: Int, height: Int, anchorX: Double, anchorY: Double,
        panX: Double, panY: Double, factor: Double): RideTrackViewport {
        if (!factor.isFinite() || factor <= 0 || !panX.isFinite() || !panY.isFinite()) return view
        val nextZoom = (view.zoom + log2(factor)).coerceIn(1.0, 20.0)
        val nextScale = 256.0 * 2.0.pow(nextZoom)
        val dx = anchorX - width / 2.0; val dy = anchorY - height / 2.0
        return RideTrackViewport(view.x + dx / view.scale - (dx + panX) / nextScale,
            (view.y + dy / view.scale - (dy + panY) / nextScale).coerceIn(0.0, 1.0), nextZoom)
    }

    fun tiles(view: RideTrackViewport, width: Int, height: Int, maxZoom: Int = 18, minZoom: Int = 1): List<RideTrackTile> {
        if (width <= 0 || height <= 0) return emptyList()
        val zoom = view.zoom.roundToInt().coerceIn(minZoom, maxZoom)
        val count = 1 shl zoom
        val tilePx = view.scale / count
        val originX = width / 2.0 - view.x * view.scale
        val originY = height / 2.0 - view.y * view.scale
        val left = floor(-originX / tilePx).toInt(); val right = floor((width - originX) / tilePx).toInt()
        val top = floor(-originY / tilePx).toInt(); val bottom = floor((height - originY) / tilePx).toInt()
        return buildList {
            for (y in top..bottom) {
                if (y !in 0 until count) continue
                for (x in left..right) {
                    if (size >= 96) break
                    val l = (originX + x * tilePx).roundToInt(); val t = (originY + y * tilePx).roundToInt()
                    val r = (originX + (x + 1) * tilePx).roundToInt(); val b = (originY + (y + 1) * tilePx).roundToInt()
                    // Match Canvas placement: do not request tiles with no visible pixels.
                    if (l >= width || t >= height || r <= 0 || b <= 0) continue
                    add(RideTrackTile(RideTrackTileKey(zoom, ((x % count) + count) % count, y), l, t, r - l, b - t))
                }
            }
        }.sortedBy { val dx = it.left + it.width / 2.0 - width / 2.0; val dy = it.top + it.height / 2.0 - height / 2.0; dx * dx + dy * dy }
    }

    fun normX(longitude: Double): Double = (longitude + 180.0) / 360.0
    fun normY(latitude: Double): Double {
        val radians = latitude.coerceIn(-85.0, 85.0) * PI / 180.0
        return (1.0 - ln(tan(radians) + 1.0 / cos(radians)) / PI) / 2.0
    }
    fun longitude(x: Double): Double = ((x % 1.0 + 1.0) % 1.0) * 360.0 - 180.0
    fun latitude(y: Double): Double = atan(0.5 * (exp(PI - 2.0 * PI * y) - exp(-(PI - 2.0 * PI * y)))) * 180.0 / PI
    private fun number(value: String?): Double? = value?.toDoubleOrNull()?.takeIf { it.isFinite() }
    private fun meters(lon1: Double, lat1: Double, lon2: Double, lat2: Double): Double {
        val dLat = (lat2 - lat1) * PI / 180.0; val dLon = (lon2 - lon1) * PI / 180.0
        val a = sin(dLat / 2).pow(2) + cos(lat1 * PI / 180.0) * cos(lat2 * PI / 180.0) * sin(dLon / 2).pow(2)
        return 6_371_000.0 * 2.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}
