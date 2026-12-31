package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/** Direct counterpart of native CouiCaptchaAdjustment: record explicit input, never fill in points. */
internal class PhoneLoginAdjustment(val startTime: Long, private val startUptime: Long, private val maxLeft: Int) {
    private val samples = mutableListOf(PhoneLoginSample("down", 0, 0))
    private var finished = false
    val position: Int get() = samples.last().x
    val canSubmit: Boolean get() = !finished && samples.size > 1
    fun move(target: Int, uptime: Long): Boolean {
        val next = target.coerceIn(0, maxLeft)
        if (finished || next == position || samples.size >= 4095) return false
        samples += sample("move", next, uptime)
        return true
    }
    fun finish(uptime: Long, now: Long): PhoneLoginTrack? {
        if (!canSubmit) return null
        finished = true
        return PhoneLoginTrack(startTime, now, samples + sample("up", position, uptime))
    }
    private fun sample(type: String, x: Int, uptime: Long): PhoneLoginSample =
        PhoneLoginSample(type, x, (uptime - startUptime).coerceAtLeast(samples.last().elapsed))
}

@Composable
internal fun PhoneLoginCaptchaWidget(
    captcha: PhoneLoginCaptcha,
    port: PhoneLoginHostPort,
    enabled: Boolean,
    onSubmit: (PhoneLoginTrack) -> Unit,
    modifier: Modifier = Modifier,
) {
    var left by remember(captcha) { mutableFloatStateOf(0f) }
    var adjustment by remember(captcha) { mutableStateOf<PhoneLoginAdjustment?>(null) }
    var touchTrack by remember(captcha) { mutableStateOf<PhoneLoginTrack?>(null) }
    var canSubmit by remember(captcha) { mutableStateOf(false) }
    var touching by remember(captcha) { mutableStateOf(false) }
    var focused by remember(captcha) { mutableStateOf(false) }
    val sliderFocus = remember(captcha) { FocusRequester() }
    val latestSubmit by rememberUpdatedState(onSubmit)
    val maxLeft = captcha.maxLeft.toFloat()
    val maxStep = captcha.maxLeft
    val description = stringResource(Res.string.phone_login_captcha_image)
    val positionLabel = stringResource(Res.string.phone_login_captcha_position)
    val stepLeft = stringResource(Res.string.phone_login_step_left)
    val stepRight = stringResource(Res.string.phone_login_step_right)
    val primary = COUITheme.colorScheme.primary
    fun moveTo(target: Float): Boolean {
        val current = adjustment ?: return false
        if (!enabled || touching || !target.isFinite() || !current.move(target.roundToInt(), port.uptimeMillis())) return false
        left = current.position.toFloat()
        canSubmit = current.canSubmit
        return true
    }
    val adjusting = enabled && !touching && adjustment != null
    LaunchedEffect(adjusting) { if (adjusting) sliderFocus.requestFocus() }
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(2f).semantics { contentDescription = description }) {
            drawImage(captcha.background, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
            drawImage(captcha.piece, dstOffset = IntOffset((left * size.width / 720f).roundToInt(), 0),
                dstSize = IntSize((captcha.stripWidth * size.width / 720f).roundToInt(), size.height.roundToInt()))
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(48.dp).background(primary.copy(alpha = if (focused) 0.25f else 0.12f))
            .then(if (adjusting) Modifier
                .semantics {
                    contentDescription = positionLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(left, 0f..maxLeft, (maxStep - 1).coerceAtLeast(0))
                    setProgress { moveTo(it) }
                    customActions = listOf(
                        CustomAccessibilityAction(stepLeft) { moveTo(left - 1f) },
                        CustomAccessibilityAction(stepRight) { moveTo(left + 1f) },
                    )
                }
                .focusRequester(sliderFocus)
                .onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent { event ->
                    val direction = when (event.key) {
                        Key.DirectionLeft -> -1
                        Key.DirectionRight -> 1
                        else -> return@onPreviewKeyEvent false
                    }
                    if (event.type == KeyEventType.KeyDown) moveTo(left + direction * (if (event.isShiftPressed) 1f else 8f))
                    true
                }.focusable() else Modifier)
            .pointerInput(captcha, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    adjustment = null; touchTrack = null; canSubmit = false
                    focused = false; touching = true
                    val initialX = down.position.x
                    val initialLeft = left
                    val started = port.nowMillis()
                    val origin = down.uptimeMillis
                    val samples = mutableListOf<PhoneLoginSample>()
                    fun record(type: String, uptime: Long) {
                        samples += PhoneLoginSample(type, left.roundToInt(), (uptime - origin).coerceAtLeast(samples.lastOrNull()?.elapsed ?: 0L))
                    }
                    try {
                        record("down", origin)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            left = (initialLeft + (change.position.x - initialX) * 720f / size.width.coerceAtLeast(1)).coerceIn(0f, maxLeft)
                            if (!change.pressed) {
                                record("up", change.uptimeMillis)
                                change.consume()
                                if (samples.size <= 4096 && samples.any { it.x != samples.first().x }) {
                                    touchTrack = PhoneLoginTrack(started, port.nowMillis(), samples)
                                    canSubmit = true
                                }
                                break
                            }
                            if (samples.size >= 4095) break
                            record("move", change.uptimeMillis)
                            change.consume()
                        }
                    } finally { touching = false }
                }
            }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize()) {
                drawRect(primary.copy(alpha = 0.2f), size = size.copy(width = size.width * (if (maxLeft > 0f) left / maxLeft else 0f)))
            }
            Text(if (adjusting) stringResource(Res.string.phone_login_position_value, left.roundToInt(), maxStep)
                else stringResource(Res.string.phone_login_captcha_drag), style = COUITheme.textStyles.bodyM)
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(Res.string.phone_login_captcha_send_hint), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary)
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            val ready = touchTrack != null || adjustment != null
            Button(
                colors = if (ready) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
                enabled = enabled && !touching && (!ready || canSubmit),
                onClick = {
                    if (enabled && !touching) {
                        val touch = touchTrack
                        if (touch != null) {
                            touchTrack = null; canSubmit = false
                            latestSubmit(touch)
                        } else {
                            val current = adjustment
                            if (current == null) {
                                left = 0f; canSubmit = false
                                adjustment = PhoneLoginAdjustment(port.nowMillis(), port.uptimeMillis(), maxStep)
                            } else current.finish(port.uptimeMillis(), port.nowMillis())?.let { track ->
                                canSubmit = false; adjustment = null
                                latestSubmit(track)
                            }
                        }
                    }
                },
            ) {
                Text(stringResource(if (ready) Res.string.phone_login_submit_captcha_sms else Res.string.phone_login_adjust))
            }
        }
    }
}
