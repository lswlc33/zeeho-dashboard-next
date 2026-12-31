package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import io.github.lswlc33.zeehocoui.ui.ProjectionHudLayout
import io.github.lswlc33.zeehocoui.ui.ProjectionMapCameraAction
import io.github.lswlc33.zeehocoui.ui.ProjectionMapRequest

@Composable
internal fun ProjectionTileSurface(request: ProjectionMapRequest, modifier: Modifier) {
    val origin = request.origin ?: return
    val context = LocalContext.current
    val density = LocalDensity.current.density
    var size by remember { mutableStateOf(IntSize.Zero) }
    var revision by remember { mutableIntStateOf(0) }
    val map = remember(context) { ProjectionTileMap(context) { revision++ } }
    DisposableEffect(map) { onDispose { map.close() } }
    val width = size.width.toFloat()
    val height = size.height.toFloat()
    val bounds = modifier.clipToBounds().onSizeChanged { size = it }
    if (size == IntSize.Zero) {
        Canvas(bounds) {}
        return
    }
    val hud = remember(size, density) { ProjectionHudLayout(width, height, 48f * density) }
    val overview = request.cameraAction == ProjectionMapCameraAction.Overview ||
        (!request.interactive && request.route.size > 1 && request.cameraAction != ProjectionMapCameraAction.Follow)
    var manual by remember(size, request.cameraActionId, request.resetKey) { mutableStateOf<ProjectionTileCamera?>(null) }
    val ratio = maxOf(1f, density * 0.8f)
    val camera = when {
        request.cameraPaused && manual != null -> requireNotNull(manual)
        overview -> {
            val area = if (request.interactive) hud.overviewArea else Rect(width * 0.1f, height * 0.18f, width * 0.9f, height * 0.82f)
            ProjectionTileCamera.overview(origin, request.route, request.destination?.point, area, request.zoom, ratio)
        }
        else -> ProjectionTileCamera.follow(origin, Offset(width * request.targetScreenX, height * request.targetScreenY),
            request.zoom, request.headingDegrees ?: 0.0, ratio)
    }
    val tiles = remember(camera, size, request.dark) { camera.viewport(size.width, size.height, request.dark) }
    LaunchedEffect(map, tiles) { map.move(tiles) }
    LaunchedEffect(camera, origin, size) {
        request.onCameraIdle(camera.heading, camera.zoom)
        request.labels.onTarget(camera.placeTarget)
        val p = camera.pixel(origin)
        request.onOriginPosition?.invoke(p.x / width, p.y / height)
    }
    val latestCamera by rememberUpdatedState(camera)
    val latestRequest by rememberUpdatedState(request)
    fun transform(focus: Offset, pan: Offset, zoom: Float, rotation: Float) {
        manual = (manual ?: latestCamera).transform(focus, pan, zoom, rotation)
        latestRequest.onUserGesture?.invoke()
    }
    val touch = if (!request.interactive) bounds else bounds
        .pointerInput(size, request.cameraActionId) { detectTapGestures(onDoubleTap = { transform(it, Offset.Zero, 2f, 0f) }) }
        .pointerInput(size, request.cameraActionId) { detectTransformGestures { focus, pan, zoom, rotation ->
            transform(focus, pan, zoom, rotation)
        } }
    Canvas(touch) {
        revision // Observe tile completions only during drawing.
        map.draw(drawContext.canvas.nativeCanvas, camera, tiles, request.dark, width, height,
            origin, request.destination?.point, request.route, request.headingDegrees ?: 0.0,
            hud.scale, overview, request.traffic, request.labels, hud.takeIf { request.interactive })
    }
}
