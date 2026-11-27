package io.github.lswlc33.zeehowebnext

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

internal enum class WallpaperEditorOutput { LOCAL_PNG, CLOUD_JPEG }

internal class WallpaperLayerDraft {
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

    /** 从整屏原图拷贝一次取景。后续微调只改当前层，不沿用整屏压缩图。 */
    fun alignFrom(main: WallpaperLayerDraft, mainFrame: WallpaperFraming) {
        val sourceUri = main.uri ?: return
        val size = main.image?.sourceSize ?: return
        select(sourceUri, mainFrame.alignSpeed(size), size)
    }

    fun reframe(value: WallpaperTransform) {
        if (value != edit || error != 0) select(uri, value, source)
    }
}

@Composable
internal fun RenderWallpaperLayer(crop: WallpaperLayerDraft, framing: WallpaperFraming?, output: WallpaperEditorOutput, current: () -> Boolean) {
    val context = LocalContext.current
    val generation = crop.generation
    LaunchedEffect(crop, generation, framing, output) {
        val uri = crop.uri ?: return@LaunchedEffect
        if (framing == null || !current()) return@LaunchedEffect
        fun fresh() = crop.generation == generation && current()
        try {
            delay(200)
            // 读文件分块只需检查草稿代次和协程取消；不为每 16 KiB 重新解析一遍车况。
            val stillSelected = { crop.generation == generation }
            val image = withTimeout(30_000) {
                when (output) {
                    WallpaperEditorOutput.LOCAL_PNG -> CouiWallpaperUpload.renderEditorPng(context, uri, framing, stillSelected)
                    WallpaperEditorOutput.CLOUD_JPEG -> CouiWallpaperUpload.renderEditorJpeg(context, uri, framing, stillSelected)
                }
            }
            if (fresh()) { crop.source = image.sourceSize; crop.image = image }
        } catch (_: TimeoutCancellationException) { if (fresh()) crop.error = R.string.cwp_crop_timeout }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (fresh()) crop.error = R.string.cw_size_error }
    }
}

@Composable
internal fun WallpaperLayerEditor(crop: WallpaperLayerDraft, framing: WallpaperFraming?, title: Int, enabled: Boolean, choose: () -> Unit) {
    val source = crop.source
    WallpaperEditorCard {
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
internal fun WallpaperEditorCard(content: CardListGroupScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) { CardListGroup(content = content) }
}
