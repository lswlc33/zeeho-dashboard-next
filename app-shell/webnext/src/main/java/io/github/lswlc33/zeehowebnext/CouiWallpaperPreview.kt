package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.theme.COUITheme

/** 预览与打包共用仪表尺寸；速度卡只占车机画布中的对应区域，不放大成第二张竖图。 */
@Composable
internal fun WallpaperInstrumentPreview(
    canvas: WallpaperCanvas?,
    showSpeed: Boolean,
    modifier: Modifier = Modifier,
    speedBox: WallpaperSpeedBox? = null,
    main: @Composable (Modifier) -> Unit,
    speed: @Composable (Modifier) -> Unit,
) {
    val display = canvas ?: WallpaperCanvas(1024, 600)
    val slot = speedBox ?: display.speed
    BoxWithConstraints(
        modifier.fillMaxWidth().aspectRatio(display.width.toFloat() / display.height)
            .clip(RoundedCornerShape(12.dp)).background(COUITheme.colorScheme.container8),
    ) {
        main(Modifier.fillMaxSize())
        if (showSpeed) speed(
            Modifier.absoluteOffset(x = maxWidth * (slot.left / display.width).toFloat(), y = maxHeight * (slot.top / display.height).toFloat())
                .requiredSize(maxWidth * (slot.width / display.width).toFloat(), maxHeight * (slot.height / display.height).toFloat())
                .clip(RoundedCornerShape(6.dp)),
        )
    }
}
