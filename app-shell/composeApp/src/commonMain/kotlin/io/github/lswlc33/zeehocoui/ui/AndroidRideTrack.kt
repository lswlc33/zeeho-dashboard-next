package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.popup.OverlayDropdownPopup
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/** Location is composed only for this rider's expanded trip and released on back/collapse. */
@Composable
internal fun AndroidRideTrackPage(trajectory: String, state: AppState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val repository = LocalAndroidRideRepository.current
    val identity = state.historyIdentity()
    val focused = LocalWindowInfo.current.isWindowFocused
    val active = rememberUpdatedState(focused && identity != null && (repository == null || repository.featureIdentityCurrent(identity)))
    var track by remember(trajectory, identity) { mutableStateOf<RideTrack?>(null) }
    LaunchedEffect(trajectory, identity, focused) {
        track = null
        if (!active.value) return@LaunchedEffect
        val parsed = withContext(Dispatchers.Default) { val context = currentCoroutineContext(); RideTrackPolicy.parse(trajectory) { context.ensureActive() } }
        if (active.value) track = parsed
    }
    val ready = track
    if (ready == null) {
        CouiPageScaffold(stringResource(Res.string.android_ride_track_title), modifier, onBack = onBack, topBarStyle = CouiTopBarStyle.Small) { page ->
            Box(Modifier.fillMaxSize().padding(page.contentPadding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
    } else key(ready, identity) { AndroidRideTrackPlayer(ready, state, active.value, onBack, modifier) }
}

@Composable
private fun AndroidRideTrackPlayer(track: RideTrack, state: AppState, active: Boolean, onBack: () -> Unit, modifier: Modifier = Modifier) {
    var playing by remember(track) { mutableStateOf(false) }
    var cursor by remember(track) { mutableLongStateOf(track.startMs) }
    var rate by remember(track) { mutableDoubleStateOf(1.0) }
    var epoch by remember(track) { mutableIntStateOf(0) }
    var follow by remember(track) { mutableStateOf(true) }
    var ratePicker by remember(track) { mutableStateOf(false) }
    var viewportAction by remember(track) { mutableStateOf("") }
    var viewportActionId by remember(track) { mutableIntStateOf(0) }
    val currentActive = rememberUpdatedState(active)
    LaunchedEffect(active) { if (!active) { playing = false; epoch++; ratePicker = false } }
    val capturedRate = rate; val capturedEpoch = epoch
    LaunchedEffect(track, playing, capturedRate, capturedEpoch, active) {
        fun ownsClock() = isActive && playing && currentActive.value && epoch == capturedEpoch && rate == capturedRate
        if (!track.playable || !ownsClock()) return@LaunchedEffect
        val start = cursor; val began = withFrameNanos { it }
        while (ownsClock()) {
            val now = withFrameNanos { it }; currentCoroutineContext().ensureActive()
            if (!ownsClock()) return@LaunchedEffect
            cursor = RideTrackPolicy.advance(start, now - began, capturedRate, track.endMs)
            if (cursor >= track.endMs) { playing = false; break }
        }
    }
    val frame = RideTrackPolicy.frame(track, cursor)
    val mapHost = LocalHistoryHostPort.current; val identity = state.historyIdentity()
    val points = remember(track) { track.samples.map { HistoryMapPoint(it.latitude, it.longitude, it.gapBefore, it.speedKmh) } }
    val playhead = frame?.takeUnless { it.missing }?.let { HistoryMapPoint(RideTrackPolicy.latitude(it.y!!), RideTrackPolicy.longitude(it.x!!), speedKmh = it.speedKmh) }
    val progress = if (track.durationMs > 0) ((cursor - track.startMs).toDouble() / track.durationMs).toFloat() else 0f
    fun command(action: String) { viewportAction = action; viewportActionId++ }
    CouiPageScaffold(stringResource(Res.string.android_ride_track_title), modifier.fillMaxSize(), onBack = onBack, topBarStyle = CouiTopBarStyle.Small) { page ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(page.contentPadding)) {
            val side = androidRideTrackSideBySide(maxWidth, maxHeight)
            val panelMaxHeight = androidRideTrackPanelMaxHeight(maxHeight, side)
            AndroidRideTrackLayout(side, map = {
                Card(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                        if (active && mapHost != null && identity != null) {
                            mapHost.MapSurface(HistoryMapRequest(identity, visible = true, rideVisible = true, track = points, playhead = playhead,
                                followPlayhead = follow, viewportAction = viewportAction, viewportActionId = viewportActionId), Modifier.fillMaxSize())
                        } else if (active) AndroidRideTrackOffline(track, playhead, viewportAction, viewportActionId, Modifier.fillMaxSize())
                        Column(Modifier.align(Alignment.TopEnd).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            TrackMapButton("+", stringResource(Res.string.android_ride_track_zoom_in)) { command("zoom_in") }
                            TrackMapButton("⊙", stringResource(Res.string.android_ride_track_fit)) { command("fit") }
                            TrackMapButton("−", stringResource(Res.string.android_ride_track_zoom_out)) { command("zoom_out") }
                        }
                    }
                }
            }, panel = {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().heightIn(max = panelMaxHeight).verticalScroll(rememberScrollState())) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            AndroidRideTrackMetric(stringResource(Res.string.ride_parity_speed), frame?.speedKmh?.let { androidRideNumber(it, 1) + " km/h" } ?: "—", Modifier.weight(1f))
                            AndroidRideTrackMetric(stringResource(Res.string.android_ride_track_clock), frame?.let { formatHomeLocalDateTime(it.timeMs, "HH:mm:ss") } ?: "—", Modifier.weight(1f))
                            AndroidRideTrackMetric(stringResource(Res.string.android_ride_track_distance), frame?.distanceMeters?.let { androidRideNumber(it, 0) + " m" } ?: "—", Modifier.weight(1f))
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            AndroidRideTrackMetric(stringResource(Res.string.android_ride_track_accel), frame?.dynamics?.accelerationMps2?.let { (if (it >= 0.0) "+" else "") + androidRideNumber(it, 2) + " m/s²" } ?: "—", Modifier.weight(1f))
                            AndroidRideTrackMetric(stringResource(Res.string.android_ride_track_longitude), frame?.x?.let { trackCoordinate(RideTrackPolicy.longitude(it)) } ?: "—", Modifier.weight(1f))
                            AndroidRideTrackMetric(stringResource(Res.string.android_ride_track_latitude), frame?.y?.let { trackCoordinate(RideTrackPolicy.latitude(it)) } ?: "—", Modifier.weight(1f))
                        }
                        SliderPreference(value = progress, onValueChange = { if (active && track.playable) { epoch++; playing = false; cursor = RideTrackPolicy.seek(track, it) } },
                            title = stringResource(Res.string.android_ride_track_progress), valueText = trackElapsed(cursor - track.startMs) + " / " + trackElapsed(track.durationMs),
                            valueRange = 0f..1f, enabled = active && track.playable)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AndroidRideTrackButton(stringResource(Res.string.android_ride_track_restart), onClick = { epoch++; cursor = track.startMs; playing = true }, modifier = Modifier.weight(1f), enabled = active && track.playable)
                            AndroidRideTrackButton(stringResource(if (playing) Res.string.android_ride_track_pause else Res.string.android_ride_track_play), onClick = {
                                epoch++; if (!playing && cursor >= track.endMs) cursor = track.startMs; playing = !playing
                            }, modifier = Modifier.weight(1.35f), enabled = active && track.playable, primary = true)
                            Box(Modifier.weight(1f)) {
                                CouiOverlayLifetime {
                                    AndroidRideTrackButton(androidRideNumber(rate) + "×", onClick = { if (active && track.playable) ratePicker = true },
                                        modifier = Modifier.fillMaxWidth(), enabled = active && track.playable)
                                    OverlayDropdownPopup(
                                        entry = DropdownEntry(items = RideTrackPolicy.rates.map { option ->
                                            DropdownItem(text = androidRideNumber(option) + "×", selected = rate == option, onClick = {
                                                if (active && track.playable) { epoch++; rate = option }
                                                ratePicker = false
                                            })
                                        }),
                                        show = ratePicker && active,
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
                        CardListGroup {
                            item { io.github.suqi8.coui.kmp.preference.SwitchPreference(title = stringResource(Res.string.android_ride_track_follow), checked = follow, onCheckedChange = { follow = it }) }
                        }
                        if (!track.playable || track.incomplete || track.truncated) Text(stringResource(if (!track.playable) Res.string.android_ride_track_no_timeline else Res.string.android_ride_track_gap),
                            Modifier.padding(16.dp), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                    }
                }
            })
        }
    }
}

// Native reference: CouiRideTrackPlayer.kt:197-198; keep the same adaptive panel bounds.
internal fun androidRideTrackSideBySide(maxWidth: Dp, maxHeight: Dp): Boolean = maxWidth >= 600.dp && maxWidth > maxHeight

internal fun androidRideTrackPanelMaxHeight(maxHeight: Dp, sideBySide: Boolean): Dp =
    if (sideBySide) (maxHeight - 16.dp).coerceAtLeast(0.dp) else maxHeight * 0.48f

@Composable
private fun AndroidRideTrackMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
        Text(value, style = COUITheme.textStyles.bodyL, color = COUITheme.colorScheme.labelPrimary)
    }
}

@Composable
private fun AndroidRideTrackButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, primary: Boolean = false) {
    Button(onClick = onClick, modifier = modifier, enabled = enabled, minWidth = 0.dp, minHeight = 40.dp,
        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton, contentColor = COUITheme.colorScheme.labelPrimary)) {
        Text(text, style = COUITheme.textStyles.bodyS)
    }
}

@Composable
private fun TrackMapButton(glyph: String, label: String, onClick: () -> Unit) {
    Card { IconButton(onClick, Modifier.size(44.dp).semantics { contentDescription = label }) { Text(glyph, style = COUITheme.textStyles.headlineXS) } }
}

/** Both content slots are measured once, leaving enough map space above scrollable controls. */
@Composable
private fun AndroidRideTrackLayout(side: Boolean, map: @Composable () -> Unit, panel: @Composable () -> Unit) {
    Layout(content = { Box { map() }; Box { panel() } }, modifier = Modifier.fillMaxSize()) { children, constraints ->
        val margin = 16.dp.roundToPx(); val gap = 12.dp.roundToPx(); val width = constraints.maxWidth; val height = constraints.maxHeight
        val inner = (width - margin * 2).coerceAtLeast(0)
        val panelWidth = if (side) (inner * 0.42f).toInt().coerceIn(minOf(280.dp.roundToPx(), inner), minOf(360.dp.roundToPx(), inner)) else inner
        val panelLimit = if (side) (height - margin).coerceAtLeast(0) else (height * 0.48f).toInt()
        val controls = children[1].measure(Constraints(maxWidth = panelWidth, minWidth = panelWidth, maxHeight = panelLimit))
        val mapWidth = if (side) (inner - panelWidth - gap).coerceAtLeast(0) else inner
        val mapHeight = if (side) (height - margin).coerceAtLeast(0) else (height - controls.height - gap - margin).coerceAtLeast(0)
        val mapChild = children[0].measure(Constraints.fixed(mapWidth, mapHeight))
        layout(width, height) { mapChild.placeRelative(margin, 0); controls.placeRelative(if (side) margin + mapWidth + gap else margin, if (side) 0 else mapHeight + gap) }
    }
}

internal fun trackElapsed(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000L
    return (seconds / 60).toString().padStart(2, '0') + ":" + (seconds % 60).toString().padStart(2, '0')
}
private fun trackCoordinate(value: Double): String {
    val scaled = kotlin.math.round(kotlin.math.abs(value) * 100000).toLong()
    return (if (value < 0) "-" else "") + (scaled / 100000) + "." + (scaled % 100000).toString().padStart(5, '0')
}

@Composable
internal fun AndroidRideTrackOffline(track: RideTrack, playhead: HistoryMapPoint? = null, command: String = "", commandId: Int = 0, modifier: Modifier = Modifier) {
    var size by remember(track) { mutableStateOf(IntSize.Zero) }
    var view by remember(track) { mutableStateOf<RideTrackViewport?>(null) }
    val primary = COUITheme.colorScheme.primary; val secondary = COUITheme.colorScheme.labelSecondary
    LaunchedEffect(track, size) { if (size.width > 0 && size.height > 0) view = RideTrackPolicy.fit(track, size.width, size.height) }
    LaunchedEffect(commandId) { view?.let { current -> view = when(command) {
        "fit" -> RideTrackPolicy.fit(track, size.width, size.height)
        "zoom_in" -> current.copy(zoom = (current.zoom + 1).coerceAtMost(19.0))
        "zoom_out" -> current.copy(zoom = (current.zoom - 1).coerceAtLeast(1.0))
        else -> current
    } } }
    Box(modifier) {
        Canvas(Modifier.fillMaxSize().onSizeChanged { size = it }.pointerInput(track) {
            detectTransformGestures { anchor, pan, zoom, _ -> view?.let { view = RideTrackPolicy.transform(it, size.width, size.height,
                anchor.x.toDouble(), anchor.y.toDouble(), pan.x.toDouble(), pan.y.toDouble(), zoom.toDouble()) } }
        }) {
            val current = view ?: return@Canvas
            fun at(x: Double, y: Double) = Offset((size.width / 2 + (x - current.x) * current.scale).toFloat(), (size.height / 2 + (y - current.y) * current.scale).toFloat())
            track.geometry.zipWithNext().forEach { (a, b) -> if (!b.gapBefore) {
                val start = at(a.x, a.y); val end = at(b.x, b.y); val edge = RideTrackPolicy.speedEdge(track, a, b)
                if (edge != null && start != end) drawLine(Brush.linearGradient(*RideTrackPolicy.speedColorStops(edge).map { (fraction, hue) -> fraction to Color.hsv(hue, 0.8f, 0.85f) }.toTypedArray(), start = start, end = end), start, end, 3.dp.toPx(), StrokeCap.Round)
                else drawLine(primary, start, end, 3.dp.toPx(), StrokeCap.Round)
            } }
            track.samples.firstOrNull()?.let { drawCircle(primary, 5.dp.toPx(), at(it.x, it.y)) }
            track.samples.lastOrNull()?.let { drawCircle(secondary, 5.dp.toPx(), at(it.x, it.y)) }
            playhead?.let { drawCircle(primary, 7.dp.toPx(), at(RideTrackPolicy.normX(it.longitude), RideTrackPolicy.normY(it.latitude))) }
        }
        Text(stringResource(Res.string.ride_parity_track_offline), Modifier.align(Alignment.BottomStart).padding(12.dp), style = COUITheme.textStyles.bodyXS, color = secondary)
    }
}
