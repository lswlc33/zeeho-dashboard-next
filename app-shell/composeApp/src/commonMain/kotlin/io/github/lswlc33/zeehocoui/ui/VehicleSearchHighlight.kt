package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

internal suspend fun playSearchFocusFlash(flashAlpha: Animatable<Float, *>) {
    flashAlpha.snapTo(0f)
    flashAlpha.animateTo(0.32f, tween(180))
    delay(280)
    flashAlpha.animateTo(0f, tween(380))
}

internal fun Modifier.searchFocusFlashOverlay(
    alpha: Float,
    color: Color,
    cornerRadius: Dp = 12.dp,
): Modifier = if (alpha <= 0.001f) this else drawWithContent {
    drawContent()
    val radius = cornerRadius.toPx()
    drawRoundRect(color = color.copy(alpha = alpha), cornerRadius = CornerRadius(radius, radius))
}

@Composable
internal fun rememberSubpageSearchFlashAlpha(
    active: Boolean,
    listState: LazyListState,
    itemIndex: Int,
): Float {
    val flashAlpha = remember { Animatable(0f) }
    LaunchedEffect(active, itemIndex) {
        if (!active) return@LaunchedEffect
        // Wait for route transition to settle before scrolling and flashing.
        delay(320)
        val viewportHeight = listState.layoutInfo.viewportSize.height.takeIf { it > 0 } ?: 1200
        listState.animateScrollToItem(itemIndex.coerceAtLeast(0), -(viewportHeight * 0.22f).roundToInt())
        playSearchFocusFlash(flashAlpha)
    }
    return flashAlpha.value
}

@Composable
internal fun searchFocusHighlightColor(): Color = COUITheme.colorScheme.primary
