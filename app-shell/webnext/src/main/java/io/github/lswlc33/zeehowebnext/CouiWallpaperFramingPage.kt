package io.github.lswlc33.zeehowebnext

import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

@Composable
internal fun WallpaperFramingPage(
    canvas: WallpaperCanvas, main: WallpaperLayerDraft, speed: WallpaperLayerDraft, initialLayer: WallpaperLayer,
    editable: () -> Boolean, onClose: () -> Unit, onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val front = remember(main) { WallpaperLayerDraft().apply { select(main.uri, main.edit) } }
    val card = remember(speed) { WallpaperLayerDraft().apply { select(speed.uri, speed.edit) } }
    var layer by remember { mutableStateOf(initialLayer) }
    var picking by remember { mutableStateOf<WallpaperLayerDraft?>(null) }
    var readRevision by remember { mutableStateOf(0) }
    var replaced by remember { mutableStateOf(emptySet<WallpaperLayerDraft>()) }
    val enabled = editable()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = picking
        picking = null
        if (uri != null && editable() && target != null) {
            target.select(uri)
            replaced = replaced + target
            readRevision++
        }
    }
    val mainResult = rememberFramingPreview(front.uri, readRevision, editable)
    val speedResult = if (card.uri == front.uri) mainResult else rememberFramingPreview(card.uri, readRevision, editable)
    val mainPreview = mainResult?.getOrNull()
    val speedPreview = speedResult?.getOrNull()
    val isSpeed = layer == WallpaperLayer.SPEED
    val active = if (isSpeed) card else front
    val result = if (isSpeed) speedResult else mainResult
    val source = result?.getOrNull()?.sourceSize
    val adjusting = enabled && picking == null && source != null
    val mainFrame = WallpaperFraming(canvas, WallpaperLayer.MAIN, front.edit)
    val speedFrame = WallpaperFraming(canvas, WallpaperLayer.SPEED, card.edit)
    var moveInput by remember { mutableStateOf("1") }
    var zoomInput by remember { mutableStateOf("1") }
    val moveStep = moveInput.replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.1..1000.0 }
    val zoomStep = zoomInput.replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.1..100.0 }

    fun adjust(panX: Double, panY: Double, zoom: Double) {
        if (source == null || picking != null || !editable() || !zoom.isFinite()) return
        val requested = WallpaperTransform(zoom, active.edit.panX + panX, active.edit.panY + panY)
        active.reframe(WallpaperFraming(canvas, layer, requested).fit(source).transform)
    }

    CouiPage(title = stringResource(if (isSpeed) R.string.cwp_framing_speed else R.string.cwp_framing_main),
        modifier = modifier.imePadding(), onBack = onClose, topBarStyle = CouiTopBarStyle.Small,
    ) {
        item("workspace") {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center) {
                val width = minOf(maxWidth, 540.dp)
                Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SegmentButton(items = listOf(stringResource(R.string.cw_main_area), stringResource(R.string.cw_speed_area)),
                        selectedIndex = if (isSpeed) 1 else 0, enabled = enabled && picking == null,
                        onSelectedIndexChange = { layer = WallpaperLayer.entries[it] }, modifier = Modifier.fillMaxWidth())
                    WallpaperFramingStage(canvas, isSpeed, mainFrame, speedFrame, mainPreview, speedPreview, adjusting,
                        Modifier.fillMaxWidth().height((width * canvas.height.toFloat() / canvas.width).coerceIn(115.dp, 240.dp)),
                    ) { x, y, zoom -> adjust(x, y, active.edit.zoom * zoom) }
                    val hint = when {
                        active.uri == null -> R.string.cwp_framing_empty
                        result == null -> R.string.cwp_cropping
                        result.isFailure -> if (result.exceptionOrNull() is TimeoutCancellationException) R.string.cwp_crop_timeout else R.string.cw_size_error
                        else -> R.string.cwp_framing_gestures
                    }
                    Text(stringResource(hint), color = COUITheme.colorScheme.labelSecondary, style = COUITheme.textStyles.bodyS)
                }
            }
        }
        if (active.uri != null) item("gamepad:$layer") {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                Column(Modifier.width(540.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextField(value = moveInput, onValueChange = { moveInput = it.take(8) }, isError = moveStep == null,
                            modifier = Modifier.weight(1f), label = stringResource(R.string.cwp_framing_move_step),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
                            useLabelAsPlaceholder = false, enabled = adjusting)
                        TextField(value = zoomInput, onValueChange = { zoomInput = it.take(8) }, isError = zoomStep == null,
                            modifier = Modifier.weight(1f), label = stringResource(R.string.cwp_framing_zoom_step),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
                            useLabelAsPlaceholder = false, enabled = adjusting)
                    }
                    val move = moveStep ?: 0.0
                    val zoom = (zoomStep ?: 0.0) / 100
                    val canMove = adjusting && moveStep != null
                    val canZoom = adjusting && zoomStep != null
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            WallpaperPadKey("↑", R.string.cwp_framing_up, canMove) { adjust(0.0, -move, active.edit.zoom) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                WallpaperPadKey("←", R.string.cwp_framing_left, canMove) { adjust(-move, 0.0, active.edit.zoom) }
                                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                    Spacer(Modifier.size(14.dp).background(COUITheme.colorScheme.divider, CircleShape))
                                }
                                WallpaperPadKey("→", R.string.cwp_framing_right, canMove) { adjust(move, 0.0, active.edit.zoom) }
                            }
                            WallpaperPadKey("↓", R.string.cwp_framing_down, canMove) { adjust(0.0, move, active.edit.zoom) }
                        }
                        WallpaperPadKey("↻", R.string.cwp_framing_reset, adjusting, repeatOnHold = false) {
                            if (editable()) active.reframe(WallpaperTransform())
                        }
                        Row {
                            WallpaperPadKey("−", R.string.cwp_framing_out, canZoom) { adjust(0.0, 0.0, active.edit.zoom - zoom) }
                            WallpaperPadKey("+", R.string.cwp_framing_in, canZoom) { adjust(0.0, 0.0, active.edit.zoom + zoom) }
                        }
                    }
                }
            }
        }
        item("actions") {
            WallpaperEditorCard {
                item { ArrowPreference(title = stringResource(if (active.uri == null) R.string.cwp_framing_choose else R.string.cw_replace_image),
                    enabled = enabled && picking == null, onClick = {
                        if (editable() && picking == null) {
                            picking = active
                            picker.launch(arrayOf("image/*"))
                        }
                    }) }
                if (isSpeed) item {
                    ArrowPreference(title = stringResource(R.string.cwp_align_speed), summary = stringResource(R.string.cwp_align_speed_hint),
                        enabled = enabled && picking == null && mainPreview != null, onClick = {
                            if (editable() && picking == null && mainPreview != null) card.alignFrom(front, mainFrame, mainPreview.sourceSize)
                        })
                }
                if (active.uri != null) item {
                    ArrowPreference(title = stringResource(R.string.cwp_remove_image), enabled = enabled && picking == null,
                        onClick = { if (editable() && picking == null) active.select(null) })
                }
            }
            Button(onClick = {
                if (editable() && picking == null) {
                    if (front in replaced || main.uri != front.uri || main.edit != front.edit) main.select(front.uri, front.edit)
                    if (card in replaced || speed.uri != card.uri || speed.edit != card.edit) speed.select(card.uri, card.edit)
                    onDone()
                }
            }, enabled = enabled && picking == null && (front.uri == null || mainPreview != null) && (card.uri == null || speedPreview != null),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), colors = ButtonDefaults.buttonColorsPrimary(),
            ) { Text(stringResource(R.string.cwp_framing_done)) }
        }
    }
}

@Composable
private fun rememberFramingPreview(uri: Uri?, revision: Int, editable: () -> Boolean): Result<CouiWallpaperUpload.FramingPreview>? {
    val context = LocalContext.current
    val current by rememberUpdatedState(editable)
    val state = key(uri, revision) {
        produceState<Result<CouiWallpaperUpload.FramingPreview>?>(null) {
            if (uri == null || !current()) return@produceState
            value = try {
                Result.success(withTimeout(30_000) { CouiWallpaperUpload.loadFramingPreview(context, uri) })
            } catch (timeout: TimeoutCancellationException) {
                Result.failure(timeout)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }
    }
    return state.value
}

@Composable
private fun WallpaperPadKey(symbol: String, label: Int, enabled: Boolean, repeatOnHold: Boolean = true, action: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val perform by rememberUpdatedState(action)
    var repeating by remember { mutableStateOf(false) }
    LaunchedEffect(pressed, repeating, enabled) {
        if (!pressed || !enabled) repeating = false
        else if (repeating) while (true) {
            delay(100)
            perform()
        }
    }
    val colors = COUITheme.colorScheme
    val description = stringResource(label)
    Box(Modifier.size(48.dp)
        .semantics { contentDescription = description }
        .combinedClickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button,
            onLongClick = if (repeatOnHold) ({ perform(); repeating = true }) else null, onClick = action)
        .padding(2.dp).clip(RoundedCornerShape(14.dp))
        .background(if (pressed && enabled) colors.primary else colors.container8),
        contentAlignment = Alignment.Center) {
        Text(symbol, modifier = Modifier.clearAndSetSemantics {}, style = COUITheme.textStyles.headlineXS,
            color = if (pressed && enabled) colors.onPrimary else if (enabled) colors.labelPrimary else colors.labelTertiary)
    }
}

@Composable
private fun WallpaperFramingStage(
    canvas: WallpaperCanvas, editingSpeed: Boolean, main: WallpaperFraming, speed: WallpaperFraming,
    mainPreview: CouiWallpaperUpload.FramingPreview?, speedPreview: CouiWallpaperUpload.FramingPreview?, enabled: Boolean,
    modifier: Modifier = Modifier, onTransform: (Double, Double, Double) -> Unit,
) {
    val transform by rememberUpdatedState(onTransform)
    val colors = COUITheme.colorScheme
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    fun viewportScale(width: Float, height: Float) = 0.84f * minOf(width / canvas.width, height / canvas.height)
    Canvas(modifier.clip(RoundedCornerShape(20.dp)).background(colors.container8)
        .pointerInput(canvas, editingSpeed, enabled, mainPreview, speedPreview) {
            if (enabled) detectTransformGestures { _, pan, zoom, _ ->
                val scale = viewportScale(size.width.toFloat(), size.height.toFloat())
                if (scale > 0f) transform(pan.x.toDouble() / scale, pan.y.toDouble() / scale, zoom.toDouble())
            }
        }) {
        val scale = viewportScale(size.width, size.height)
        val w = canvas.width * scale
        val h = canvas.height * scale
        val left = (size.width - w) / 2
        val top = (size.height - h) / 2
        val full = Rect(left, top, left + w, top + h)
        val slot = canvas.speed
        val card = Rect(left + (slot.left * scale).toFloat(), top + (slot.top * scale).toFloat(),
            left + ((slot.left + slot.width) * scale).toFloat(), top + ((slot.top + slot.height) * scale).toFloat())
        fun image(preview: CouiWallpaperUpload.FramingPreview?, framing: WallpaperFraming, bounds: Rect, alpha: Int) {
            if (preview == null) return
            val fit = framing.fit(preview.sourceSize)
            val x = bounds.left + (fit.left * scale).toFloat()
            val y = bounds.top + (fit.top * scale).toFloat()
            paint.alpha = alpha
            drawIntoCanvas { target ->
                target.nativeCanvas.drawBitmap(preview.bitmap, null,
                    RectF(x, y, x + (fit.drawWidth * scale).toFloat(), y + (fit.drawHeight * scale).toFloat()), paint)
            }
        }
        if (!editingSpeed) image(mainPreview, main, full, 75)
        clipRect(full.left, full.top, full.right, full.bottom) {
            drawRect(Color.Black, full.topLeft, full.size)
            image(mainPreview, main, full, 255)
        }
        if (editingSpeed) {
            image(speedPreview, speed, card, 75)
            clipRect(card.left, card.top, card.right, card.bottom) {
                drawRect(Color.Black, card.topLeft, card.size)
                image(speedPreview, speed, card, 255)
            }
        }
        val crop = if (editingSpeed) card else full
        // 双描边在浅色和深色原图上都能标出裁切边界。
        drawRect(Color.Black.copy(alpha = 0.55f), crop.topLeft, crop.size, style = Stroke(3.dp.toPx()))
        drawRect(Color.White, crop.topLeft, crop.size, style = Stroke(1.dp.toPx()))
    }
}
