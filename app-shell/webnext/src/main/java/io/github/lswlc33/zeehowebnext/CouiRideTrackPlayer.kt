package io.github.lswlc33.zeehowebnext

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.DropdownDefaults
import io.github.suqi8.coui.kmp.basic.DropdownEntry
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.popup.OverlayDropdownPopup
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Called only while this ride is expanded for replay; removal cancels parsing, playback and tile IO. */
@Composable
internal fun CouiRideTrackPreview(
    trajectory: String,
    sessionKey: List<String>,
    isCurrent: () -> Boolean,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    // Identity and data replace the entire private session, including cursor, viewport and tile cache.
    key(sessionKey, trajectory) {
        val current = rememberUpdatedState(isCurrent)
        var track by remember { mutableStateOf<RideTrack?>(null) }
        var generation by remember { mutableIntStateOf(0) }
        val resumed = rememberRideTrackResumed { track = null; generation++ }
        LaunchedEffect(resumed, generation) {
            track = null
            if (!resumed || !current.value()) return@LaunchedEffect
            val capturedGeneration = generation
            val parsed = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                RideTrackPolicy.parse(trajectory) {
                    job.ensureActive()
                    if (!current.value() || generation != capturedGeneration) throw CancellationException("Track session changed")
                }
            }
            currentCoroutineContext().ensureActive()
            if (current.value() && generation == capturedGeneration) track = parsed
        }
        if (resumed) {
            val ready = track
            if (ready == null) RideTrackPage(modifier, onBack, actions) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    BasicComponent(title = stringResource(R.string.ctr_preparing))
                }
            } else CouiRideTrackPlayer(track = ready, modifier = modifier, isCurrent = { current.value() },
                onBack = onBack, actions = actions)
        }
    }
}

/** Native player; internal so an isolated same-package UI probe can use synthetic tracks. */
@Composable
internal fun CouiRideTrackPlayer(
    track: RideTrack,
    modifier: Modifier = Modifier,
    isCurrent: () -> Boolean = { true },
    onBack: () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    var playing by remember(track) { mutableStateOf(false) }
    val resumed = rememberRideTrackResumed { playing = false }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current = rememberUpdatedState { isCurrent() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    var cursorMs by remember(track) { mutableLongStateOf(track.startMs) }
    var rate by remember(track) { mutableDoubleStateOf(1.0) }
    var ratePicker by remember(track) { mutableStateOf(false) }
    var replayEpoch by remember(track) { mutableIntStateOf(0) }
    var size by remember(track) { mutableStateOf(IntSize.Zero) }
    var viewport by remember(track) { mutableStateOf<RideTrackViewport?>(null) }
    val trackBounds = remember(track) { RideTrackPolicy.bounds(track) }
    var mapGestureActive by remember(track) { mutableStateOf(false) }
    var followAfterMs by remember(track) { mutableLongStateOf(0L) }
    val frame = RideTrackPolicy.frame(track, cursorMs)
    val context = LocalContext.current
    val palette = COUITheme.colorScheme
    val mapDescription = stringResource(R.string.ctr_map_accessibility, track.samples.size)
    val progress = if (track.durationMs > 0) ((cursorMs - track.startMs).toDouble() / track.durationMs).toFloat() else 0f

    LaunchedEffect(resumed) { if (!resumed) playing = false; if (!resumed) ratePicker = false }
    val activeRate = rate
    val activeReplayEpoch = replayEpoch
    LaunchedEffect(track, playing, activeRate, resumed, activeReplayEpoch) {
        fun ownsClock() = isActive && playing && current.value() &&
            replayEpoch == activeReplayEpoch && rate == activeRate
        if (!resumed || !track.playable || !ownsClock()) return@LaunchedEffect
        val startMs = cursorMs
        val started = withFrameNanos { it }
        while (ownsClock()) {
            val now = withFrameNanos { it }
            currentCoroutineContext().ensureActive()
            // 控制先于重组发生：每次暂停、拖动、倍速和重播都使旧时钟失效。
            if (!ownsClock()) return@LaunchedEffect
            cursorMs = RideTrackPolicy.advance(startMs, now - started, activeRate, track.endMs)
            viewport?.let { view ->
                viewport = RideTrackPolicy.follow(view, trackBounds, RideTrackPolicy.frame(track, cursorMs),
                    size.width, size.height, enabled = !mapGestureActive && SystemClock.uptimeMillis() >= followAfterMs)
            }
            if (cursorMs >= track.endMs) {
                playing = false
                return@LaunchedEffect
            }
        }
    }
    LaunchedEffect(track, size) {
        if (size.width > 0 && size.height > 0) viewport = RideTrackPolicy.fit(track, size.width, size.height)
    }

    fun transform(anchor: Offset, pan: Offset, factor: Float) {
        followAfterMs = SystemClock.uptimeMillis() + 1_500L
        val view = viewport ?: return
        viewport = RideTrackPolicy.transform(view, size.width, size.height, anchor.x.toDouble(), anchor.y.toDouble(),
            pan.x.toDouble(), pan.y.toDouble(), factor.toDouble())
    }
    fun zoom(factor: Float) = transform(Offset(size.width / 2f, size.height / 2f), Offset.Zero, factor)

    RideTrackPage(modifier, onBack, actions) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val sideBySide = maxWidth >= 600.dp && maxWidth > maxHeight
            val panelMaxHeight = if (sideBySide) (maxHeight - 16.dp).coerceAtLeast(0.dp) else maxHeight * 0.48f
            if (track.samples.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    BasicComponent(title = stringResource(R.string.ch_no_track))
                }
                return@BoxWithConstraints
            }
            val view = viewport
            RideTrackAdaptiveLayout(sideBySide = sideBySide, map = {
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp))
                    .background(palette.secondaryButton).onSizeChanged { size = it }) {
                    if (view != null && resumed && current.value()) {
                        // Placement follows the viewport; tile requests coalesce by visible keys without cancelling each frame.

                        CouiRideTrackBasemap(view = view, size = size, isCurrent = { current.value() }, modifier = Modifier.fillMaxSize())
                        Canvas(Modifier.fillMaxSize().clipToBounds().semantics { contentDescription = mapDescription }
                            .pointerInput(track) {
                                // Observe before gesture consumption; never consume or compete with pan, pinch or double tap.
                                try {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val touching = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                                            if (!touching && mapGestureActive) followAfterMs = SystemClock.uptimeMillis() + 1_500L
                                            mapGestureActive = touching
                                        }
                                    }
                                } finally {
                                    mapGestureActive = false
                                }
                            }
                            .pointerInput(track) {
                                detectTransformGestures(panZoomLock = true) { anchor, pan, factor, _ -> transform(anchor, pan, factor) }
                            }
                            .pointerInput(track) { detectTapGestures(onDoubleTap = { zoom(2f) }) }) {
                            fun screen(x: Double, y: Double) = Offset(
                                (size.width / 2.0 + (x - view.x) * view.scale).toFloat(),
                                (size.height / 2.0 + (y - view.y) * view.scale).toFloat())
                            val dashed = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))
                            val cursorIndex = frame?.sourceIndex
                            for (index in 1 until track.geometry.size) {
                                val a = track.geometry[index - 1]; val b = track.geometry[index]
                                val completed = cursorIndex != null && b.sourceIndex <= cursorIndex
                                val start = screen(a.x, a.y); val end = screen(b.x, b.y)
                                val edge = RideTrackPolicy.speedEdge(track, a, b)
                                if (edge == null) {
                                    drawLine(palette.labelSecondary, start, end, strokeWidth = 5.dp.toPx(),
                                        cap = StrokeCap.Round, pathEffect = dashed)
                                } else if (start != end) {
                                    val alpha = if (completed) 1f else 0.72f
                                    val stops = RideTrackPolicy.speedColorStops(edge).map { (fraction, hue) ->
                                        fraction to Color.hsv(hue, saturation = 0.48f, value = 0.94f)
                                    }.toTypedArray()
                                    // Shader interpolation changes only the stroke, never the samples or replay clock.
                                    drawLine(brush = Brush.linearGradient(*stops, start = start, end = end),
                                        start = start, end = end, strokeWidth = 5.dp.toPx(),
                                        cap = StrokeCap.Round, alpha = alpha)
                                }
                            }
                            if (frame?.x != null && frame.y != null) {
                                val point = screen(frame.x, frame.y)
                                drawCircle(palette.primary.copy(alpha = 0.22f), 13.dp.toPx(), point)
                                drawCircle(palette.card, 8.dp.toPx(), point)
                                drawCircle(palette.primary, 5.dp.toPx(), point)
                            }
                        }
                    }
                    Column(Modifier.align(Alignment.TopEnd).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RideTrackMapAction(stringResource(R.string.ctr_zoom_in), "+", { zoom(2f) })
                        RideTrackMapAction(stringResource(R.string.ctr_fit), null, { viewport = RideTrackPolicy.fit(track, size.width, size.height) })
                        RideTrackMapAction(stringResource(R.string.ctr_zoom_out), "−", { zoom(0.5f) })
                    }
                }
            }, panel = {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.heightIn(max = panelMaxHeight).verticalScroll(rememberScrollState())) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RideTrackMetric(stringResource(R.string.ctr_speed_label), frame?.speedKmh?.let { couiHistoryNumber(it, 1) + " " + context.getString(R.string.ch_kmh) }
                                ?: stringResource(R.string.ch_no_value), Modifier.weight(1f))
                            RideTrackMetric(stringResource(R.string.ctr_time_label), frame?.let { rideTrackClock(it.timeMs).substringBeforeLast('.') }
                                ?: stringResource(R.string.ch_no_value), Modifier.weight(1f))
                            RideTrackMetric(stringResource(R.string.ctr_distance_label), frame?.distanceMeters?.let { context.getString(R.string.ctr_meters, couiHistoryNumber(it, 0)) }
                                ?: stringResource(R.string.ch_no_value), Modifier.weight(1f))
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RideTrackMetric(stringResource(R.string.ctr_acceleration_label), frame?.dynamics?.accelerationMps2?.let {
                                context.getString(R.string.ctr_mps2, String.format(Locale.getDefault(), "%+.2f", it))
                            } ?: stringResource(R.string.ch_no_value), Modifier.weight(1f))
                            RideTrackMetric(stringResource(R.string.ctr_longitude_label), frame?.x?.let {
                                couiHistoryNumber(RideTrackPolicy.longitude(it), 5)
                            } ?: stringResource(R.string.ch_no_value), Modifier.weight(1f))
                            RideTrackMetric(stringResource(R.string.ctr_latitude_label), frame?.y?.let {
                                couiHistoryNumber(RideTrackPolicy.latitude(it), 5)
                            } ?: stringResource(R.string.ch_no_value), Modifier.weight(1f))
                        }
                        SliderPreference(
                            value = progress,
                            onValueChange = {
                                if (track.playable && resumed && current.value()) {
                                    replayEpoch++
                                    playing = false
                                    cursorMs = RideTrackPolicy.seek(track, it)
                                    viewport?.let { view ->
                                        viewport = RideTrackFollowPolicy.onSeek(view, RideTrackPolicy.frame(track, cursorMs),
                                            size.width, size.height)
                                    }
                                }
                            },
                            title = stringResource(R.string.ctr_progress),
                            valueText = stringResource(R.string.ctr_elapsed, rideTrackElapsed(cursorMs - track.startMs), rideTrackElapsed(track.durationMs)),
                            valueRange = 0f..1f,
                            enabled = track.playable && resumed,
                        )
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RideTrackButton(stringResource(R.string.ctr_replay), {
                                if (current.value() && resumed && track.playable) {
                                    cursorMs = track.startMs
                                    replayEpoch++
                                    playing = true
                                }
                            }, Modifier.weight(1f), enabled = track.playable && resumed)
                            RideTrackButton(stringResource(if (playing) R.string.ctr_pause else R.string.ctr_play), {
                                if (current.value() && resumed && track.playable) {
                                    if (!playing && cursorMs >= track.endMs) cursorMs = track.startMs
                                    replayEpoch++
                                    playing = !playing
                                }
                            }, Modifier.weight(1.35f), enabled = track.playable && resumed, primary = true)
                            // Keep the popup in the opener's Box so COUI anchors it beside the speed button.
                            Box(Modifier.weight(1f)) {
                                CouiOverlayLifetime {
                                    RideTrackButton(
                                        stringResource(R.string.ctr_rate_value, couiHistoryNumber(rate, 1)),
                                        onClick = { if (track.playable && resumed && current.value()) ratePicker = true },
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = track.playable && resumed,
                                    )
                                    OverlayDropdownPopup(
                                        entry = DropdownEntry(items = RideTrackPolicy.rates.map { option ->
                                            DropdownItem(
                                                text = stringResource(R.string.ctr_rate_value, couiHistoryNumber(option, 1)),
                                                selected = rate == option,
                                                onClick = {
                                                    if (track.playable && resumed && current.value()) {
                                                        rate = option
                                                        replayEpoch++
                                                    }
                                                    ratePicker = false
                                                },
                                            )
                                        }),
                                        show = ratePicker && resumed,
                                        onDismiss = { ratePicker = false },
                                        onDismissFinished = {},
                                        maxHeight = 360.dp,
                                        dropdownColors = DropdownDefaults.dropdownColors(),
                                        renderInRootScaffold = true,
                                        collapseOnSelection = true,
                                    )
                                }
                            }
                        }
                        val notice = when {
                            !track.playable -> stringResource(R.string.ctr_no_timeline)
                            frame?.missing == true -> stringResource(R.string.ctr_gap)
                            track.incomplete -> stringResource(R.string.ctr_incomplete)
                            track.truncated -> stringResource(R.string.ctr_truncated, track.samples.size)
                            else -> null
                        }
                        if (notice != null) Text(notice, Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp),
                            style = COUITheme.textStyles.bodyXS, color = palette.labelSecondary)
                    }
                }
            })
        }
    }
}

/** Full COUI page in production and the visual probe; neither can bypass the navigation chrome. */
@Composable
private fun RideTrackPage(
    modifier: Modifier,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable () -> Unit,
) {
    CouiPageScaffold(title = stringResource(R.string.ctr_title), modifier = modifier.fillMaxSize(),
        onBack = onBack, topBarStyle = CouiTopBarStyle.Small, actions = actions) { scope ->
        Box(Modifier.fillMaxSize().padding(scope.contentPadding)) { content() }
    }
}

/** 两块内容只各测量一次；窄屏上下布局，横屏并排，统一保留 16dp 页边距。 */
@Composable
private fun RideTrackAdaptiveLayout(
    sideBySide: Boolean,
    map: @Composable () -> Unit,
    panel: @Composable () -> Unit,
) {
    Layout(content = { Box { map() }; Box { panel() } }, modifier = Modifier.fillMaxSize()) { children, constraints ->
        val margin = 16.dp.roundToPx()
        val gap = 12.dp.roundToPx()
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val innerWidth = (width - margin * 2).coerceAtLeast(0)
        val panelWidth = if (sideBySide) (innerWidth * 0.42f).toInt().coerceIn(
            280.dp.roundToPx().coerceAtMost(innerWidth), 360.dp.roundToPx().coerceAtMost(innerWidth)) else innerWidth
        val panelHeightLimit = if (sideBySide) (height - margin).coerceAtLeast(0) else (height * 0.48f).toInt()
        val controls = children[1].measure(Constraints(minWidth = panelWidth, maxWidth = panelWidth,
            minHeight = 0, maxHeight = panelHeightLimit))
        val mapWidth = if (sideBySide) (innerWidth - panelWidth - gap).coerceAtLeast(0) else innerWidth
        val mapHeight = if (sideBySide) (height - margin).coerceAtLeast(0)
            else (height - controls.height - gap - margin).coerceAtLeast(0)
        val mapPlaceable = children[0].measure(Constraints.fixed(mapWidth, mapHeight))
        layout(width, height) {
            mapPlaceable.placeRelative(margin, 0)
            controls.placeRelative(if (sideBySide) margin + mapWidth + gap else margin,
                if (sideBySide) 0 else mapHeight + gap)
        }
    }
}

@Composable
private fun RideTrackMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
        Text(value, style = COUITheme.textStyles.bodyL, color = COUITheme.colorScheme.labelPrimary)
    }
}

@Composable
private fun RideTrackMapAction(label: String, glyph: String?, onClick: () -> Unit) {
    Card {
        IconButton(onClick = onClick, modifier = Modifier.size(44.dp).semantics { contentDescription = label }) {
            if (glyph == null) Icon(COUIIcons.Location, label, Modifier.size(22.dp))
            else Text(glyph, style = COUITheme.textStyles.headlineXS)
        }
    }
}

@Composable
private fun RideTrackButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, primary: Boolean = false) {
    Button(onClick = onClick, modifier = modifier, enabled = enabled, minWidth = 0.dp, minHeight = 40.dp,
        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton, contentColor = COUITheme.colorScheme.labelPrimary)) {
        Text(text, style = COUITheme.textStyles.bodyS)
    }
}

@Composable
private fun rememberRideTrackResumed(onStopped: () -> Unit): Boolean {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val stopped = rememberUpdatedState(onStopped)
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!resumed) stopped.value()
        }
        lifecycle.addObserver(observer)
        onDispose { resumed = false; lifecycle.removeObserver(observer) }
    }
    return resumed
}

private fun rideTrackClock(timeMs: Long): String = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.getDefault())
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(timeMs))

private fun rideTrackElapsed(timeMs: Long): String {
    val seconds = timeMs.coerceAtLeast(0) / 1_000
    return String.format(Locale.getDefault(), "%d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
}
