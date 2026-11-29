package io.github.lswlc33.zeehowebnext

import androidx.activity.compose.BackHandler
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.InputView
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

private data class PhoneCaptcha(
    val id: String,
    val background: Bitmap,
    val piece: Bitmap,
    val width: Int,
    val height: Int,
    val pieceY: Int,
) {
    val stripWidth: Float get() = piece.width.toFloat() * 360f / piece.height
}

/**
 * 手机号登录表单（原版 credentialFlow 的 phone 方式）。
 *
 * 从旧的「手机号登录」整页里抽出来，作为「添加账号」页的第二个页签内容：
 * 手机号 → 拼图验证 → 短信验证码 → 登录并验证账号。触摸和显式调节都只记录
 * 实际用户输入，官方服务仍是拼图是否通过的唯一判据。
 */
@Composable
internal fun PhoneLoginSection(
    repository: CouiRepository,
    snackbar: SnackbarHostState,
    onLoggedIn: () -> Unit,
    isPageCurrent: () -> Boolean = { true },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var captcha by remember { mutableStateOf<PhoneCaptcha?>(null) }
    var smsReady by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }
    var generation by remember { mutableStateOf(0L) }
    var progress by remember { mutableStateOf(CouiAuthProgress.CAPTCHA) }
    fun cancelRequest() {
        generation += 1
        request?.cancel(); request = null; busy = false; feedback = null
        // 短信或登录可能已到达服务端；不自动重发，拼图也不可复用。
        captcha = null
    }
    BackHandler(enabled = busy) { cancelRequest(); onLoggedIn() }
    DisposableEffect(Unit) { onDispose { generation += 1; request?.cancel() } }

    fun fetchCaptcha() {
        if (busy) return
        if (!phone.matches(Regex("1[3-9][0-9]{9}"))) {
            scope.launch { snackbar.showSnackbar(context.getString(R.string.cat_phone_invalid)) }
            return
        }
        val capturedPhone = phone
        generation += 1
        val run = generation
        busy = true
        feedback = null
        progress = CouiAuthProgress.CAPTCHA
        smsReady = false
        code = ""
        captcha = null
        request = scope.launch {
            try {
                val reply = withTimeout(20_000) { repository.call("auth_captcha", body = JSONObject().put("phone", capturedPhone)) }
                if (run != generation || !isPageCurrent()) return@launch
                if (!reply.ok) { busy = false; snackbar.showSnackbar(context.getString(R.string.cat_captcha_failed)); return@launch }
                val loaded = withTimeout(20_000) { withContext(Dispatchers.IO) { decodePhoneCaptcha(reply.obj()) } }
                if (run == generation && phone == capturedPhone) captcha = loaded
            } catch (timeout: TimeoutCancellationException) {
                if (run == generation) {
                    busy = false
                    feedback = context.getString(R.string.cauth_phone_timeout)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (run == generation) { busy = false; snackbar.showSnackbar(context.getString(R.string.cat_captcha_failed)) }
            }
            finally { if (run == generation) busy = false }
        }
    }

    fun sendSms(track: JSONArray, start: Long, end: Long) {
        val picture = captcha ?: return
        if (busy || !isPageCurrent() || track.length() < 2 || track.length() > 4096) return
        val run = ++generation
        val capturedPhone = phone
        busy = true
        feedback = null
        // 请求发出后即作废：超时和取消都不能让旧拼图被再次提交。
        captcha = null
        smsReady = false
        code = ""
        progress = CouiAuthProgress.SMS
        request = scope.launch {
            try {
                val drag = JSONObject().put("bgImageWidth", 720).put("bgImageHeight", 360)
                    .put("sliderImageWidth", picture.width).put("sliderImageHeight", picture.height)
                    .put("startSlidingTime", start.toString()).put("endSlidingTime", end.toString()).put("trackList", track)
                val body = JSONObject().put("areaCode", "86").put("phone", capturedPhone)
                    .put("imageCaptchaId", picture.id).put("imageCaptchaTrackBO", drag)
                val reply = withTimeout(20_000) { repository.call("auth_sms", body = body) }
                if (run != generation || !isPageCurrent()) return@launch
                smsReady = reply.ok
                busy = false
                snackbar.showSnackbar(context.getString(if (reply.ok) R.string.cat_sms_sent else R.string.cat_sms_failed))
            } catch (timeout: TimeoutCancellationException) {
                if (run == generation) {
                    busy = false
                    feedback = context.getString(R.string.cauth_phone_timeout)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (run == generation) { busy = false; captcha = null; snackbar.showSnackbar(context.getString(R.string.cat_sms_failed)) }
            } finally { if (run == generation) busy = false }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.cat_login_notice),
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary,
            modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 16.dp),
        )
        // 手机号：COUI InputView（自带卡片），title 为卡片内标题、label 为输入框占位提示。
        InputView(
            value = phone,
            onValueChange = {
                phone = it.filter(Char::isDigit).take(11)
                generation += 1; captcha = null; smsReady = false; code = ""; feedback = null
            },
            title = stringResource(R.string.cat_phone_title),
            label = stringResource(R.string.cat_phone_placeholder),
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
        )
        // 获取/刷新拼图：整宽 LoadingButton，加载时显示「正在发送…」。
        LoadingButton(
            text = stringResource(if (captcha == null) R.string.cat_captcha_get else R.string.cat_captcha_refresh),
            onClick = ::fetchCaptcha,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            // 取码与提交拼图都算「发送中」；进入验证码阶段后这个按钮就不该再转圈，
            // 否则登录提交时会出现两个按钮同时加载。
            isLoading = busy && !smsReady,
            loadingText = stringResource(R.string.cat_sending),
            // 双保险：fetchCaptcha 里也有 busy 守卫，这里 enabled 不再叠加 busy，
            // 否则加载中按钮会掉成禁用灰，loadingText 的「正在发送…」就看不见了。
            enabled = true,
            colors = ButtonDefaults.textButtonColorsPrimary(),
        )
        captcha?.let { picture ->
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.padding(20.dp)) {
                    Text(stringResource(R.string.cat_captcha_hint), style = COUITheme.textStyles.bodyS)
                    Spacer(Modifier.height(12.dp))
                    PhoneCaptchaSlider(picture, !busy, onSubmit = ::sendSms)
                }
            }
        }
        if (smsReady) {
            // 短信验证码：用 InputView + 数字键盘。COUI 另有分格的 CodeTextField，但它没有
            // title / label 两个文案位，本页要求「标题 + 占位提示」语义，所以这里仍用 InputView；
            // 长度上限沿用原来的 8 位（服务端给的验证码可能不是固定 6 位）。
            InputView(
                value = code,
                onValueChange = { code = it.filter(Char::isDigit).take(8); feedback = null },
                title = stringResource(R.string.cat_sms_code),
                label = stringResource(R.string.cat_sms_code_placeholder),
                enabled = !busy,
                maxCount = 8,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            )
            // 确认登录：整宽 LoadingButton，加载时显示「正在验证…」。
            LoadingButton(
                text = stringResource(R.string.cat_login_submit),
                onClick = {
                    if (busy) return@LoadingButton
                    val run = ++generation
                    val submittedPhone = phone
                    val submittedCode = code
                    busy = true
                    feedback = null
                    progress = CouiAuthProgress.LOGIN
                    request = scope.launch {
                        try {
                            val body = JSONObject().put("phone", submittedPhone).put("authCode", submittedCode)
                                .put("province", "").put("city", "").put("latitude", "").put("longitude", "").put("referralCode", "")
                            val reply = withTimeout(20_000) { repository.call("auth_login", body = body) }
                            if (run != generation || !isPageCurrent()) return@launch
                            if (!reply.ok) { busy = false; snackbar.showSnackbar(context.getString(R.string.cat_login_failed)); return@launch }
                            val data = reply.obj()
                            val token = data.optJSONObject("tokenInfo")?.optString("access_token").orEmpty().ifBlank {
                                data.optString("access_token").ifBlank { data.optString("token") }
                            }
                            if (token.isBlank() || token == "null") {
                                busy = false
                                snackbar.showSnackbar(context.getString(R.string.cat_login_no_token)); return@launch
                            }
                            withTimeout(20_000) {
                                repository.addToken(token, isCurrent = { run == generation && isPageCurrent() }, onProgress = {
                                    if (run == generation) progress = it
                                })
                            }
                            if (run == generation && isPageCurrent()) {
                                code = ""; phone = ""; smsReady = false
                                onLoggedIn()
                            }
                        } catch (timeout: TimeoutCancellationException) {
                            if (run == generation) {
                                busy = false
                                if (progress == CouiAuthProgress.SAVED && isPageCurrent()) onLoggedIn()
                                else feedback = context.getString(
                                    if (progress == CouiAuthProgress.SAVING) R.string.cauth_save_timeout else R.string.cauth_phone_timeout,
                                )
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) {
                            if (run == generation) {
                                busy = false
                                feedback = context.authFeedback(error, context.getString(R.string.cat_login_verify_failed))
                            }
                        } finally { if (run == generation) { busy = false; request = null } }
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                isLoading = busy,
                loadingText = stringResource(progress.authMessage()),
                // 加载中靠 isLoading 拦点击（onClick 里还留了一层 busy 守卫）。
                enabled = code.length >= 4,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
        AuthValidationNotice(busy, progress, ::cancelRequest, phoneLogin = true, feedback = feedback)
    }
}

@Composable
private fun PhoneCaptchaSlider(captcha: PhoneCaptcha, enabled: Boolean, onSubmit: (JSONArray, Long, Long) -> Unit) {
    var left by remember(captcha.id) { mutableFloatStateOf(0f) }
    var adjustment by remember(captcha.id) { mutableStateOf<CouiCaptchaAdjustment?>(null) }
    var canSubmit by remember(captcha.id) { mutableStateOf(false) }
    var touching by remember(captcha.id) { mutableStateOf(false) }
    var focused by remember(captcha.id) { mutableStateOf(false) }
    val sliderFocus = remember(captcha.id) { FocusRequester() }
    val latestSubmit by rememberUpdatedState(onSubmit)
    val maxLeft = (720f - captcha.stripWidth).coerceAtLeast(0f)
    val maxStep = maxLeft.roundToInt()
    val background = remember(captcha) { captcha.background.asImageBitmap() }
    val piece = remember(captcha) { captcha.piece.asImageBitmap() }
    val description = stringResource(R.string.cat_captcha_image)
    val adjustmentLabel = stringResource(R.string.cat_captcha_position)
    val stepLeft = stringResource(R.string.cat_captcha_step_left)
    val stepRight = stringResource(R.string.cat_captcha_step_right)
    val primary = COUITheme.colorScheme.primary
    fun moveTo(target: Float): Boolean {
        val current = adjustment ?: return false
        if (!enabled || touching || !target.isFinite() || !current.move(target.roundToInt(), SystemClock.uptimeMillis())) return false
        left = current.position.toFloat()
        canSubmit = current.canSubmit
        return true
    }
    Canvas(Modifier.fillMaxWidth().aspectRatio(2f).semantics { contentDescription = description }) {
        drawImage(background, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
        drawImage(piece, dstOffset = IntOffset((left * size.width / 720f).roundToInt(), 0),
            dstSize = IntSize((captcha.stripWidth * size.width / 720f).roundToInt(), size.height.roundToInt()))
    }
    Spacer(Modifier.height(12.dp))
    val adjusting = enabled && !touching && adjustment != null
    LaunchedEffect(adjusting) { if (adjusting) sliderFocus.requestFocus() }
    Box(Modifier.fillMaxWidth().height(48.dp).background(primary.copy(alpha = if (focused) 0.25f else 0.12f))
        .then(if (adjusting) Modifier
            .semantics {
                contentDescription = adjustmentLabel
                progressBarRangeInfo = ProgressBarRangeInfo(left, 0f..maxStep.toFloat(), (maxStep - 1).coerceAtLeast(0))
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
                if (event.type == KeyEventType.KeyDown) {
                    val step = if (event.isShiftPressed) 1f else 8f
                    moveTo(left + direction * step)
                }
                true
            }
            .focusable() else Modifier)
        .pointerInput(captcha.id, enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                if (adjustment != null) {
                    adjustment = null
                    canSubmit = false
                    left = 0f
                }
                focused = false
                touching = true
                val initialX = down.position.x
                val initialLeft = left
                val started = System.currentTimeMillis()
                val origin = down.uptimeMillis
                val track = JSONArray()
                fun record(kind: String, uptime: Long) {
                    track.put(JSONObject().put("t", (uptime - origin).coerceAtLeast(0))
                        .put("type", kind).put("x", left.roundToInt()).put("y", captcha.pieceY))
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
                            if (track.length() <= 4096) latestSubmit(track, started, System.currentTimeMillis())
                            break
                        }
                        if (track.length() >= 4095) break
                        record("move", change.uptimeMillis)
                        change.consume()
                    }
                } finally {
                    touching = false
                }
            }
        }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) { drawRect(primary.copy(alpha = 0.2f), size = size.copy(width = size.width * (if (maxLeft > 0) left / maxLeft else 0f))) }
        if (adjusting) {
            Text(stringResource(R.string.cat_captcha_position_value, left.roundToInt(), maxStep), style = COUITheme.textStyles.bodyM)
        } else {
            Text(stringResource(R.string.cat_captcha_drag), style = COUITheme.textStyles.bodyM)
        }
    }
    Spacer(Modifier.height(8.dp))
    val active = adjustment
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Button(
            colors = if (active == null) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColorsPrimary(),
            enabled = enabled && !touching && (active == null || canSubmit),
            onClick = {
                if (enabled && !touching) {
                    val current = adjustment
                    if (current == null) {
                        left = 0f
                        adjustment = CouiCaptchaAdjustment(System.currentTimeMillis(), SystemClock.uptimeMillis(), maxStep)
                    } else {
                        current.finish(SystemClock.uptimeMillis())?.let { samples ->
                            canSubmit = false
                            val track = JSONArray()
                            samples.forEach { sample ->
                                track.put(JSONObject().put("t", sample.elapsed).put("type", sample.type)
                                    .put("x", sample.x).put("y", captcha.pieceY))
                            }
                            latestSubmit(track, current.startTime, System.currentTimeMillis())
                        }
                    }
                }
            },
        ) {
            Text(stringResource(if (active == null) R.string.cat_captcha_adjust else R.string.cat_captcha_submit))
        }
    }
}

private fun decodePhoneCaptcha(data: JSONObject): PhoneCaptcha {
    val id = data.getString("imageCaptchaId")
    require(id.isNotBlank())
    val background = decodePhoneImage(data.getString("backgroundImage"))
    val piece = decodePhoneImage(data.getString("sliderImage"))
    require(background.width == 720 && background.height == 360 && piece.height == 360 && piece.width in 1..719)
    var minY = piece.height
    for (y in 0 until piece.height) for (x in 0 until piece.width) {
        if ((piece.getPixel(x, y) ushr 24) > 16 && y < minY) minY = y
    }
    return PhoneCaptcha(id, background, piece, data.optInt("sliderImageWidth", 110),
        data.optInt("sliderImageHeight", 360), if (minY < piece.height) minY else 0)
}

private fun decodePhoneImage(raw: String): Bitmap {
    require(raw.length <= 6 * 1024 * 1024)
    val bytes = if (raw.startsWith("https://")) {
        val url = URL(raw)
        require(url.host.endsWith(".zeehoev.com") || url.host == "zeehoev.com" || url.host.endsWith(".aliyuncs.com"))
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000; connection.readTimeout = 15_000; connection.instanceFollowRedirects = false
            require(connection.responseCode in 200..299)
            connection.inputStream.use { input ->
                val out = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) { val n = input.read(buffer); if (n < 0) break; require(out.size() + n <= 4 * 1024 * 1024); out.write(buffer, 0, n) }
                out.toByteArray()
            }
        } finally { connection.disconnect() }
    } else Base64.decode(raw.substringAfter("base64,", raw), Base64.DEFAULT)
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    require(options.outWidth in 1..2048 && options.outHeight in 1..2048)
    return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
}
