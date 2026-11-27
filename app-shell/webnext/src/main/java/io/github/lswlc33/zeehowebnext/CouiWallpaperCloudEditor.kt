package io.github.lswlc33.zeehowebnext

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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

    CouiPage(title = stringResource(R.string.cw_new), modifier = modifier, onBack = back, overlays = {
        val review = pending
        CouiOverlayDialog(show = review != null, title = stringResource(R.string.cw_upload_confirm_title),
            summary = review?.let { r -> context.getString(R.string.cw_upload_confirm_body, r.name, r.main.width, r.main.height,
                r.speed?.let { context.getString(R.string.cw_confirm_speed_size, it.width, it.height) }.orEmpty()) },
            onDismissRequest = { pending = null }) {
            DialogButtonBar(negative = DialogButtonBarAction(stringResource(R.string.cw_cancel)) { pending = null },
                positive = DialogButtonBarAction(stringResource(R.string.cw_confirm), enabled = writable && !busy && review != null) {
                    if (review != null) confirm(review)
                })
        }
    }) {
        item("name") { WallpaperEditorCard {
            item { BasicComponent(summary = stringResource(R.string.cw_area_hint)) }
            item { InputPreference(value = name, onValueChange = { name = it.take(80) }, title = stringResource(R.string.cw_name), maxCount = 80, enabled = enabled) }
        } }
        item("main") { WallpaperLayerEditor(main, mainFrame, R.string.cw_pick_main, enabled) { choose(main) } }
        item("speed") { WallpaperLayerEditor(speed, speedFrame, R.string.cw_pick_speed, enabled) { choose(speed) } }
        item("align") { WallpaperEditorCard { item {
            ArrowPreference(title = stringResource(R.string.cwp_align_speed), summary = stringResource(R.string.cwp_align_speed_hint),
                enabled = enabled && main.image != null, onClick = { if (editable()) speed.alignFrom(main, mainFrame) })
        } } }
        if (main.image != null || speed.image != null) item("preview") {
            WallpaperInstrumentPreview(canvas, speed.image != null, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                main = { area -> main.image?.let { WallPreview(it, R.string.cw_main_area, area) } },
                speed = { area -> speed.image?.let { WallPreview(it, R.string.cw_speed_area, area) } })
        }
        item("upload") { WallpaperEditorCard {
            if (message != 0) item { BasicComponent(summary = stringResource(message)) }
            item { LoadingButton(text = stringResource(R.string.cw_upload_send), loadingText = stringResource(R.string.cw_uploading), isLoading = busy,
                enabled = enabled && snapshot() != null && attempted != key(), onClick = { if (editable() && attempted != key()) pending = snapshot() },
                modifier = Modifier.fillMaxWidth().padding(16.dp)) }
        } }
    }
}
