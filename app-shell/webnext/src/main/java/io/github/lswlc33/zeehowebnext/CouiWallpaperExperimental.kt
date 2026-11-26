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
    var zoom by mutableStateOf(1f)
    var panX by mutableStateOf(0f)
    var panY by mutableStateOf(0f)
    var image by mutableStateOf<CouiWallpaperUpload.Image?>(null)
    var busy by mutableStateOf(false)
    var error by mutableStateOf(0)
    fun invalidate() { image = null; busy = uri != null }
    fun select(value: Uri?) { uri = value; zoom = 1f; panX = 0f; panY = 0f; image = null; error = 0 }
}

/** 图片在本机裁成 PNG，按准备、连接、传输三步工作，不走云端保存。 */
@Composable
fun CouiWallpaperExperimentalPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by repository.state.collectAsState()
    val session = rememberWallpaperSession(state)
    val frameKey = listOf(state.demo, state.account, state.selectedVin, state.accountEpoch, state.vehicleEpoch, session?.epoch, session?.vehicleEpoch)
    val frame = remember(frameKey) { session?.let { captureWallpaperIdentity(state, it) } }
    val main = remember(frameKey) { ExpCrop() }
    val speed = remember(frameKey) { ExpCrop() }
    val scope = rememberCoroutineScope()
    var refreshing by remember(frameKey) { mutableStateOf(false) }
    var confirmPreparation by remember(frameKey) { mutableStateOf(false) }
    var feedback by remember(frameKey) { mutableStateOf(0) }
    val slot = remember(frameKey) { (SecureRandom().nextInt(10) + 1).toString() }
    val canvas = couiWallpaperCanvas(state)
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
    var pickTarget by remember { mutableStateOf<Pair<ExpFrame, ExpCrop>?>(null) }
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
    val imagesReady = (main.image != null || speed.image != null) && !main.busy && !speed.busy
    fun prepare() {
        val captured = frame ?: return
        val size = canvas ?: return
        if (!imagesReady || !current(captured)) return
        val front = main.image
        val card = speed.image
        scope.launch {
            transfer?.prepare {
                val home = repository.state.value.obj("vehicle_home")
                val selectedHome = if (home.optString("vinNo") == captured.vin && home.optString("wifiAddress").isNotBlank()) home
                else repository.call("vehicle_home", isCurrent = { current(captured) }).let { require(it.ok); it.obj() }
                check(current(captured))
                withContext(Dispatchers.IO) { couiWallpaperLocalInput(captured, size, selectedHome, slot, front, card) }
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
                    positive = DialogButtonBarAction(stringResource(R.string.cw_confirm), enabled = imagesReady && !locked) {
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
        item("main") { ExpImageEditor(main, frame, canvas?.width, canvas?.height, R.string.cw_main_area, !locked,
            { frame != null && current(frame) }, { choose(main) }) }
        item("speed") { ExpImageEditor(speed, frame, canvas?.speed?.pixelWidth, canvas?.speed?.pixelHeight, R.string.cw_speed_area, !locked,
            { frame != null && current(frame) }, { choose(speed) }) }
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
private fun ExpImageEditor(
    crop: ExpCrop, frame: ExpFrame?, width: Int?, height: Int?, title: Int, enabled: Boolean,
    current: () -> Boolean, choose: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(crop.uri, crop.zoom, crop.panX, crop.panY, width, height, frame) {
        val uri = crop.uri ?: return@LaunchedEffect
        crop.image = null
        if (width == null || height == null || frame == null) return@LaunchedEffect
        crop.busy = true; crop.error = 0
        try {
            delay(200)
            val image = withTimeout(30_000) { CouiWallpaperUpload.cropLocal(context, uri, width, height, crop.zoom, crop.panX, crop.panY, current) }
            if (current()) crop.image = image
        } catch (_: TimeoutCancellationException) { crop.error = R.string.cwp_crop_timeout }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { crop.error = R.string.cw_size_error }
        finally { crop.busy = false }
    }
    ExpCard {
        item { ArrowPreference(title = stringResource(title), summary = stringResource(R.string.cwp_choose_crop),
            enabled = enabled && frame != null && width != null && height != null, onClick = choose) }
        if (crop.uri != null) {
            item { SliderPreference(title = stringResource(R.string.cwp_crop_zoom), value = crop.zoom, onValueChange = { crop.invalidate(); crop.zoom = it }, valueRange = 1f..4f, enabled = enabled) }
            item { SliderPreference(title = stringResource(R.string.cwp_crop_horizontal), value = crop.panX, onValueChange = { crop.invalidate(); crop.panX = it }, valueRange = -1f..1f, enabled = enabled) }
            item { SliderPreference(title = stringResource(R.string.cwp_crop_vertical), value = crop.panY, onValueChange = { crop.invalidate(); crop.panY = it }, valueRange = -1f..1f, enabled = enabled) }
            item { ArrowPreference(title = stringResource(R.string.cwp_remove_image), enabled = enabled, onClick = { crop.select(null) }) }
        }
        if (crop.busy) item { BasicComponent(summary = stringResource(R.string.cwp_cropping)) }
        if (crop.error != 0) item { BasicComponent(summary = stringResource(crop.error)) }
    }
}

@Composable
private fun ExpCard(content: CardListGroupScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) { CardListGroup(content = content) }
}
