package io.github.lswlc33.zeehowebnext

import androidx.activity.compose.BackHandler
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardListGroupScope
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.security.SecureRandom

private typealias ExpFrame = WallpaperIdentity
private class ExpCrop {
    var uri by mutableStateOf<Uri?>(null)
    var edit by mutableStateOf(WallpaperTransform())
        private set
    var source by mutableStateOf<WallpaperSourceSize?>(null)
    var image by mutableStateOf<CouiWallpaperUpload.Image?>(null)
    var error by mutableStateOf(0)
    var generation by mutableStateOf(0)
        private set

    fun select(value: Uri?, transform: WallpaperTransform = WallpaperTransform(), size: WallpaperSourceSize? = null) {
        uri = value; source = size; edit = transform
        image = null; error = 0; generation++
    }

    fun reframe(value: WallpaperTransform) {
        if (value != edit || error != 0) select(uri, value, source)
    }
}

/** 图片在本机裁成 PNG，按准备、连接、传输三步工作，不走云端保存。 */
@Composable
fun CouiWallpaperExperimentalPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by repository.state.collectAsState()
    val session = rememberWallpaperSession(state)
    val frameKey = listOf(state.demo, state.account, state.selectedVin, state.accountEpoch, state.vehicleEpoch, session?.epoch, session?.vehicleEpoch)
    val frame = remember(frameKey) { session?.let { captureWallpaperIdentity(state, it) } }
    val canvas = couiWallpaperCanvas(state)
    val main = remember(frameKey, canvas) { ExpCrop() }
    val speed = remember(frameKey, canvas) { ExpCrop() }
    val scope = rememberCoroutineScope()
    var refreshing by remember(frameKey) { mutableStateOf(false) }
    var confirmPreparation by remember(frameKey) { mutableStateOf(false) }
    var feedback by remember(frameKey) { mutableStateOf(0) }
    val slot = remember(frameKey) { (SecureRandom().nextInt(10) + 1).toString() }
    val transfer = rememberCouiWallpaperTransfer(repository, frame, local = true)
    val locked = transfer?.busy == true || transfer?.packageReady == true
    val close = { transfer?.close(); onBack() }
    BackHandler {
        when {
            confirmPreparation -> confirmPreparation = false
            transfer?.confirm == true -> transfer.confirm = false
            else -> close()
        }
    }
    fun current(captured: ExpFrame) = wallpaperIdentityCurrent(repository.state.value, captured)
    var pickTarget by remember(frameKey, canvas) { mutableStateOf<Pair<ExpFrame, ExpCrop>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val picked = pickTarget; pickTarget = null
        if (uri != null && picked != null && current(picked.first)) picked.second.select(uri)
    }
    fun choose(target: ExpCrop) {
        val captured = frame ?: return
        if (!current(captured)) return
        pickTarget = captured to target
        picker.launch(arrayOf("image/*"))
    }
    fun refresh() {
        if (refreshing) return
        scope.launch {
            refreshing = true
            try { repository.call("vehicle_home") }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback = R.string.cw_error }
            finally { refreshing = false }
        }
    }
    // 解码归属页面而不是 LazyColumn 的可见项：滚到打包按钮也不能取消屏外图层。
    val mainFrame = canvas?.let { WallpaperFraming(it, WallpaperLayer.MAIN, main.edit) }
    val speedFrame = canvas?.let { WallpaperFraming(it, WallpaperLayer.SPEED, speed.edit) }
    fun draftCurrent() = frame != null && current(frame) && couiWallpaperCanvas(repository.state.value) == canvas
    RenderExpCrop(main, mainFrame, ::draftCurrent)
    RenderExpCrop(speed, speedFrame, ::draftCurrent)
    fun alignSpeed() {
        val uri = main.uri ?: return
        val size = main.image?.sourceSize ?: return
        if (locked || !draftCurrent() || mainFrame == null) return
        // 对齐只替换速度卡的本地取景，绝不调用 prepare、send 或云保存。
        speed.select(uri, mainFrame.alignSpeed(size), size)
    }
    val imagesReady = (main.image != null || speed.image != null) &&
        (main.uri == null || main.image != null) && (speed.uri == null || speed.image != null)
    fun prepare() {
        val captured = frame ?: return
        val size = canvas ?: return
        if (!imagesReady || locked || !draftCurrent()) return
        val front = main.image
        val card = speed.image
        scope.launch {
            transfer?.prepare { home ->
                check(draftCurrent())
                withContext(Dispatchers.IO) { couiWallpaperLocalInput(captured, size, home, slot, front, card) }
            }
        }
    }
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(refreshing) { refresh() }
    CouiPage(title = stringResource(R.string.cw_exp_title), modifier = modifier, onBack = close,
        refreshing = pullRefreshing, onRefresh = onPullRefresh, overlays = {
            WallpaperTransferConfirmation(transfer)
            CouiOverlayDialog(show = confirmPreparation, title = stringResource(R.string.cwt_build),
                summary = stringResource(R.string.cwt_prepare_confirm), onDismissRequest = { confirmPreparation = false }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(R.string.cw_cancel)) { confirmPreparation = false },
                    positive = DialogButtonBarAction(stringResource(R.string.cw_confirm), enabled = imagesReady && !locked, recommended = true) {
                        confirmPreparation = false
                        prepare()
                    })
            }
        }) {
        item("canvas") {
            ExpCard {
                item { BasicComponent(title = stringResource(R.string.cwp_canvas), summary = canvas?.let { "${it.width} × ${it.height}" } ?: stringResource(R.string.cwp_canvas_unknown)) }
                item { ArrowPreference(title = stringResource(R.string.cw_exp_refresh), enabled = !refreshing && !locked, onClick = { refresh() }) }
            }
        }
        item("main") { ExpImageEditor(main, mainFrame, R.string.cw_main_area, !locked && frame != null) { choose(main) } }
        item("speed") { ExpImageEditor(speed, speedFrame, R.string.cw_speed_area, !locked && frame != null) { choose(speed) } }
        item("align_speed") { ExpCard {
            item { ArrowPreference(title = stringResource(R.string.cwp_align_speed), summary = stringResource(R.string.cwp_align_speed_hint),
                enabled = !locked && frame != null && main.image != null, onClick = ::alignSpeed) }
        } }
        if (main.image != null || speed.image != null) item("preview") {
            WallpaperInstrumentPreview(canvas, speed.image != null, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                main = { area -> main.image?.let { WallPreview(it, R.string.cw_main_area, area) } },
                speed = { area -> speed.image?.let { WallPreview(it, R.string.cw_speed_area, area) } })
        }
        if (feedback != 0) item("feedback") { ExpCard { item { BasicComponent(summary = stringResource(feedback)) } } }
        wallpaperTransferSteps(transfer, local = true, prepareEnabled = imagesReady && canvas != null,
            onPrepare = { confirmPreparation = true })
    }
}

@Composable
private fun RenderExpCrop(crop: ExpCrop, framing: WallpaperFraming?, current: () -> Boolean) {
    val context = LocalContext.current
    val generation = crop.generation
    LaunchedEffect(crop, generation, framing) {
        val uri = crop.uri ?: return@LaunchedEffect
        if (framing == null || !current()) return@LaunchedEffect
        fun fresh() = crop.generation == generation && current()
        try {
            delay(200)
            // 读文件分块只需检查草稿代次和协程取消；不为每 16 KiB 重新解析一遍车况。
            val image = withTimeout(30_000) { CouiWallpaperUpload.renderEditorPng(context, uri, framing) { crop.generation == generation } }
            if (fresh()) { crop.source = image.sourceSize; crop.image = image }
        } catch (_: TimeoutCancellationException) { if (fresh()) crop.error = R.string.cwp_crop_timeout }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (fresh()) crop.error = R.string.cw_size_error }
    }
}

@Composable
private fun ExpImageEditor(crop: ExpCrop, framing: WallpaperFraming?, title: Int, enabled: Boolean, choose: () -> Unit) {
    val source = crop.source
    val fit = if (source != null && framing != null) framing.fit(source) else null
    ExpCard {
        item { ArrowPreference(title = stringResource(title), summary = stringResource(R.string.cwp_choose_crop),
            enabled = enabled && framing != null, onClick = choose) }
        if (source != null && framing != null) {
            val fit = framing.fit(source)
            val t = fit.transform
            item { SliderPreference(title = stringResource(R.string.cwp_crop_zoom), value = t.zoom.toFloat(),
                onValueChange = { zoom -> crop.reframe(framing.copy(edit = t.copy(zoom = zoom.toDouble())).fit(source).transform) }, valueRange = 1f..fit.zoomLimit.toFloat(), enabled = enabled) }
            // 滑杆代表取景窗口位置（向右取景时，原图向左移），保存的始终是逻辑像素。
            item { SliderPreference(title = stringResource(R.string.cwp_crop_horizontal),
                value = if (fit.maxPanX > 0) (-t.panX / fit.maxPanX).toFloat() else 0f,
                onValueChange = { crop.reframe(t.copy(panX = -it * fit.maxPanX)) }, valueRange = -1f..1f, enabled = enabled && fit.maxPanX > 0) }
            item { SliderPreference(title = stringResource(R.string.cwp_crop_vertical),
                value = if (fit.maxPanY > 0) (-t.panY / fit.maxPanY).toFloat() else 0f,
                onValueChange = { crop.reframe(t.copy(panY = -it * fit.maxPanY)) }, valueRange = -1f..1f, enabled = enabled && fit.maxPanY > 0) }
            item { ArrowPreference(title = stringResource(R.string.cwp_framing_reset), enabled = enabled,
                onClick = { crop.reframe(WallpaperTransform()) }) }
        }
        if (crop.uri != null) {
            item { ArrowPreference(title = stringResource(R.string.cwp_remove_image), enabled = enabled, onClick = { crop.select(null) }) }
            if (crop.image == null && crop.error == 0) item { BasicComponent(summary = stringResource(R.string.cwp_cropping)) }
        }
        if (crop.error != 0) item { BasicComponent(summary = stringResource(crop.error)) }
    }
}

@Composable
private fun ExpCard(content: CardListGroupScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) { CardListGroup(content = content) }
}
