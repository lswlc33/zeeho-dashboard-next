package io.github.lswlc33.zeehowebnext

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.security.SecureRandom

private typealias ExpFrame = WallpaperIdentity
/** 图片在本机裁成 PNG，按准备、连接、传输三步工作，不走云端保存。 */
@Composable
fun CouiWallpaperExperimentalPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by repository.state.collectAsState()
    val session = rememberWallpaperSession(state)
    val frameKey = listOf(state.demo, state.account, state.selectedVin, state.accountEpoch, state.vehicleEpoch, session?.epoch, session?.vehicleEpoch)
    val frame = remember(frameKey) { session?.let { captureWallpaperIdentity(state, it) } }
    val canvas = couiExperimentalWallpaperCanvas(state)
    val main = remember(frameKey, canvas) { WallpaperLayerDraft() }
    val speed = remember(frameKey, canvas) { WallpaperLayerDraft() }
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
    var pickTarget by remember(frameKey, canvas) { mutableStateOf<Pair<ExpFrame, WallpaperLayerDraft>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val picked = pickTarget; pickTarget = null
        if (uri != null && picked != null && current(picked.first)) picked.second.select(uri)
    }
    fun choose(target: WallpaperLayerDraft) {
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
    fun draftCurrent() = frame != null && current(frame) && couiExperimentalWallpaperCanvas(repository.state.value) == canvas
    RenderWallpaperLayer(main, mainFrame, WallpaperEditorOutput.LOCAL_PNG, ::draftCurrent)
    RenderWallpaperLayer(speed, speedFrame, WallpaperEditorOutput.LOCAL_PNG, ::draftCurrent)
    fun alignSpeed() {
        if (locked || !draftCurrent() || mainFrame == null) return
        // 对齐只替换速度卡的本地取景，绝不调用 prepare、send 或云保存。
        speed.alignFrom(main, mainFrame)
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
            WallpaperEditorCard {
                item { BasicComponent(title = stringResource(R.string.cwp_canvas), summary = canvas?.let { "${it.width} × ${it.height}" } ?: stringResource(R.string.cwp_experimental_canvas_unknown)) }
                item { ArrowPreference(title = stringResource(R.string.cw_exp_refresh), enabled = !refreshing && !locked, onClick = { refresh() }) }
            }
        }
        item("main") { WallpaperLayerEditor(main, mainFrame, R.string.cw_main_area, !locked && frame != null) { choose(main) } }
        item("speed") { WallpaperLayerEditor(speed, speedFrame, R.string.cw_speed_area, !locked && frame != null) { choose(speed) } }
        item("align_speed") { WallpaperEditorCard {
            item { ArrowPreference(title = stringResource(R.string.cwp_align_speed), summary = stringResource(R.string.cwp_align_speed_hint),
                enabled = !locked && frame != null && main.image != null, onClick = ::alignSpeed) }
        } }
        if (main.image != null || speed.image != null) item("preview") {
            WallpaperInstrumentPreview(canvas, speed.image != null, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                main = { area -> main.image?.let { WallPreview(it, R.string.cw_main_area, area) } },
                speed = { area -> speed.image?.let { WallPreview(it, R.string.cw_speed_area, area) } })
        }
        if (feedback != 0) item("feedback") { WallpaperEditorCard { item { BasicComponent(summary = stringResource(feedback)) } } }
        wallpaperTransferSteps(transfer, local = true, prepareEnabled = imagesReady && canvas != null,
            onPrepare = { confirmPreparation = true })
    }
}
