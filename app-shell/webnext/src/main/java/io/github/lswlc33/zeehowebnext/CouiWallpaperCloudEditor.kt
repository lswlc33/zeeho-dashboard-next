@file:OptIn(io.github.suqi8.coui.kmp.interfaces.ExperimentalScrollBarApi::class)

package io.github.lswlc33.zeehowebnext

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.VerticalScrollBar
import io.github.suqi8.coui.kmp.basic.rememberScrollBarAdapter
import io.github.suqi8.coui.kmp.squircle.SquircleShape
import io.github.suqi8.coui.kmp.squircle.isSquircleEnabled
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.rememberCOUIFlingBehavior
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.InputPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** 此页面由身份和画布共同定界。选图和编辑只生成本地 JPEG，仅确认按钮能提交。 */
@Composable
internal fun CouiWallpaperCloudEditor(
    repository: CouiRepository, frame: WallpaperIdentity, canvas: WallpaperCanvas, writable: Boolean,
    modifier: Modifier = Modifier, onExit: (message: Int, reason: String, reload: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val alive = remember { AtomicBoolean(true) }
    DisposableEffect(Unit) { onDispose { alive.set(false) } }
    val main = remember { WallpaperLayerDraft() }
    val speed = remember { WallpaperLayerDraft() }
    val mainFrame = WallpaperFraming(canvas, WallpaperLayer.MAIN, main.edit)
    val speedFrame = WallpaperFraming(canvas, WallpaperLayer.SPEED, speed.edit)
    var name by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<WallpaperCloudReview<CouiWallpaperUpload.Image>?>(null) }
    var picking by remember { mutableStateOf<WallpaperLayerDraft?>(null) }
    var attempted by remember { mutableStateOf<WallpaperReviewKey?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember(main.generation, speed.generation) { mutableStateOf(0) }
    fun current(): Boolean {
        val state = repository.state.value
        return alive.get() && wallpaperCloudWritable(state, frame) && couiWallpaperCanvas(state) == canvas
    }
    fun key() = WallpaperReviewKey(canvas, main.generation, speed.generation)
    fun editable() = writable && !busy && pending == null && picking == null && current()
    val enabled = writable && !busy && pending == null && picking == null
    RenderWallpaperLayer(main, mainFrame, WallpaperEditorOutput.CLOUD_JPEG, ::current)
    RenderWallpaperLayer(speed, speedFrame, WallpaperEditorOutput.CLOUD_JPEG, ::current)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = picking; picking = null
        if (target != null && uri != null && editable()) {
            target.select(uri)
            if (name.isBlank()) name = context.getString(R.string.cw_name_default)
        }
    }
    fun choose(layer: WallpaperLayerDraft) {
        if (!editable()) return
        picking = layer
        picker.launch(arrayOf("image/*"))
    }
    fun snapshot() = WallpaperCloudReview.capture(key(), name, main.image, speed.uri != null, speed.image)
    fun close() {
        if (!alive.getAndSet(false)) return
        scope.cancel()
        val uncertain = busy || message == R.string.cw_upload_unknown
        onExit(if (uncertain) R.string.cw_upload_unknown else 0, "", uncertain)
    }
    val back = { if (pending != null) pending = null else close() }
    BackHandler(onBack = back)

    fun confirm(review: WallpaperCloudReview<CouiWallpaperUpload.Image>) {
        if (pending !== review || busy) return
        pending = null
        fun valid() = current() && review.matches(key(), name)
        if (!valid() || attempted == review.key) return
        busy = true; attempted = review.key; message = 0
        scope.launch {
            try {
                // 与旧版相同的属主/VIN/成品字节票据。先持久化，再允许发送，网络结果未知也不释放。
                val recorded = withContext(Dispatchers.IO) {
                    val material = review.main.bytes.sha256Hex() + "|" + review.speed?.bytes?.sha256Hex().orEmpty()
                    val ticket = (frame.owner.userid + "|" + frame.vin + "|" + material).toByteArray().sha256Hex()
                    synchronized(NativeStore.LOCK) {
                        val store = context.getSharedPreferences("coui_wallpaper_upload_attempts", Context.MODE_PRIVATE)
                        valid() && !store.getBoolean(ticket, false) && store.edit().putBoolean(ticket, true).commit()
                    }
                }
                if (!valid()) return@launch
                if (!recorded) { message = R.string.cw_upload_unknown; return@launch }
                val result = CouiWallpaperUpload.upload(frame.vin, frame.owner.token, review.name, review.main, review.speed, canvas, ::valid)
                if (!valid()) return@launch
                if (result.unknown) { message = R.string.cw_upload_unknown; return@launch }
                if (!result.accepted) { message = R.string.cw_error; return@launch }
                // 上传已获官方 ID；单独的审核回读失败不能把已受理的上传倒退成结果未知。
                val data = try {
                    val read = repository.call("wallpaper_detail", mapOf("wallpaperId" to result.wallpaperId), isCurrent = ::valid)
                    read.data.takeIf { read.ok }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (!valid()) return@launch
                val (feedback, reason) = wallpaperUploadAudit(data, result.wallpaperId)
                alive.set(false)
                onExit(feedback, reason, true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (valid()) message = R.string.cw_upload_unknown }
            finally { busy = false }
        }
    }

    WallpaperCloudEditorLayout(
        canvas = canvas, main = main, speed = speed, name = name, enabled = enabled, busy = busy, message = message,
        submitEnabled = enabled && snapshot() != null && attempted != key(),
        onNameChange = { name = it.take(80) }, onChooseMain = { choose(main) }, onChooseSpeed = { choose(speed) },
        onAlignSpeed = { if (editable()) speed.alignFrom(main, mainFrame) },
        onSubmit = { if (editable() && attempted != key()) pending = snapshot() }, onBack = back, modifier = modifier,
        overlays = {
            val review = pending
            CouiOverlayDialog(show = review != null, title = stringResource(R.string.cw_upload_confirm_title),
                summary = review?.let { r -> context.getString(R.string.cw_upload_confirm_body, r.name, r.main.width, r.main.height,
                    r.speed?.let { context.getString(R.string.cw_confirm_speed_size, it.width, it.height) }.orEmpty()) },
                onDismissRequest = { pending = null }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(R.string.cw_cancel)) { pending = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cw_confirm), recommended = true, enabled = writable && !busy && review != null) {
                        if (review != null) confirm(review)
                    })
            }
        })
}

/** 生产页和隔离截图共用的完整布局；只接收草稿与回调，不持有账号或发送请求。 */
@Composable
internal fun WallpaperCloudEditorLayout(
    canvas: WallpaperCanvas, main: WallpaperLayerDraft, speed: WallpaperLayerDraft, name: String,
    enabled: Boolean, busy: Boolean, message: Int, submitEnabled: Boolean,
    onNameChange: (String) -> Unit, onChooseMain: () -> Unit, onChooseSpeed: () -> Unit,
    onAlignSpeed: () -> Unit, onSubmit: () -> Unit, onBack: () -> Unit,
    modifier: Modifier = Modifier, overlays: @Composable () -> Unit = {},
) {
    val mainFrame = WallpaperFraming(canvas, WallpaperLayer.MAIN, main.edit)
    val speedFrame = WallpaperFraming(canvas, WallpaperLayer.SPEED, speed.edit)
    val listState = rememberLazyListState()
    var nameBounds by remember { mutableStateOf<Rect?>(null) }
    var previewTop by remember { mutableStateOf(Float.NaN) }
    val inputClearance = with(LocalDensity.current) { 8.dp.toPx() }
    BoxWithConstraints(modifier = modifier.imePadding()) {
        val shortWindow = maxHeight < 220.dp
        LaunchedEffect(shortWindow, maxHeight) {
            if (shortWindow) {
                withFrameNanos { }
                withFrameNanos { }
                nameBounds?.let { input ->
                    if (previewTop.isFinite()) listState.scrollBy((input.bottom - previewTop + inputClearance).coerceAtLeast(0f))
                }
            }
        }
        CouiPageScaffold(title = stringResource(R.string.cw_new), modifier = if (shortWindow) Modifier.fillMaxSize().statusBarsPadding() else Modifier.fillMaxSize(), onBack = onBack,
            wide = isWideWindow(), topBarContainer = { bar -> if (!shortWindow) bar() },
            bottomBar = {
                Box(Modifier.onGloballyPositioned { previewTop = it.boundsInRoot().top }) {
                    WallpaperCloudEditorPreview(canvas, main.image, speed.image, shortWindow)
                }
            },
        ) { page ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(state = listState, modifier = Modifier.couiPageScroll(page), contentPadding = page.contentPadding,
                flingBehavior = rememberCOUIFlingBehavior(),
            ) {
                item("name") { WallpaperEditorCard {
                    item { BasicComponent(summary = stringResource(R.string.cw_area_hint)) }
                    item {
                        Box(Modifier.fillMaxWidth().onGloballyPositioned { nameBounds = it.boundsInRoot() }) {
                            InputPreference(value = name, onValueChange = onNameChange, title = stringResource(R.string.cw_name), maxCount = 80, enabled = enabled)
                        }
                    }
                } }
                item("main") { WallpaperLayerEditor(main, mainFrame, R.string.cw_pick_main, enabled, onChooseMain) }
                item("speed") { WallpaperLayerEditor(speed, speedFrame, R.string.cw_pick_speed, enabled, onChooseSpeed) }
                item("align") { WallpaperEditorCard { item {
                    ArrowPreference(title = stringResource(R.string.cwp_align_speed), summary = stringResource(R.string.cwp_align_speed_hint),
                        enabled = enabled && main.image != null, onClick = onAlignSpeed)
                } } }
                // 操作属于整份草稿，独立置于设置卡片之外；预览始终留在 Scaffold 底栏。
                item("submit") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                        if (message != 0) Text(stringResource(message), color = COUITheme.colorScheme.labelSecondary,
                            modifier = Modifier.padding(bottom = 12.dp))
                        LoadingButton(text = stringResource(R.string.cw_upload_send), loadingText = stringResource(R.string.cw_uploading),
                            isLoading = busy, enabled = submitEnabled, onClick = onSubmit, modifier = Modifier.fillMaxWidth(),
                            colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
                    }
                }
            }
            VerticalScrollBar(adapter = rememberScrollBarAdapter(listState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(), trackPadding = page.contentPadding)
            overlays()
        }
        }
    }
}

@Composable
private fun WallpaperCloudEditorPreview(canvas: WallpaperCanvas, main: CouiWallpaperUpload.Image?, speed: CouiWallpaperUpload.Image?, compact: Boolean) {
    val colors = COUITheme.colorScheme
    val outline = if (isSquircleEnabled()) SquircleShape(CardDefaults.CornerRadius, COUIRoundCorner.Normal.Weight)
        else RoundedCornerShape(CardDefaults.CornerRadius)
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.backgroundWithCard).navigationBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        if (compact) {
            Card(Modifier.padding(vertical = 2.dp).width(minOf(maxWidth - 32.dp, 240.dp)).border(0.5.dp, colors.divider, outline),
                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.cw_preview_title), color = colors.labelSecondary, fontSize = 12.sp)
                    Box(Modifier.width(24.dp * (canvas.width.toFloat() / canvas.height))) {
                        WallpaperCloudEditorPreviewImage(canvas, main, speed)
                    }
                }
            }
        } else {
        val previewWidth = minOf(maxWidth - 32.dp, maxHeight * 0.32f * (canvas.width.toFloat() / canvas.height))
        Card(Modifier.padding(vertical = 8.dp).width(previewWidth).border(0.5.dp, colors.divider, outline),
            insideMargin = PaddingValues(12.dp),
        ) {
            Text(stringResource(R.string.cw_preview_title), color = colors.labelSecondary, fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 8.dp))
            WallpaperCloudEditorPreviewImage(canvas, main, speed)
        }
        }
    }
}

@Composable
private fun WallpaperCloudEditorPreviewImage(canvas: WallpaperCanvas, main: CouiWallpaperUpload.Image?, speed: CouiWallpaperUpload.Image?) {
    val colors = COUITheme.colorScheme
    WallpaperInstrumentPreview(canvas, speed != null,
        main = { area ->
            if (main != null) WallPreview(main, R.string.cw_main_area, area)
            else Box(area, contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.cw_preview_empty), color = colors.labelSecondary, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
            }
        },
        speed = { area -> speed?.let { WallPreview(it, R.string.cw_speed_area, area) } })
}
