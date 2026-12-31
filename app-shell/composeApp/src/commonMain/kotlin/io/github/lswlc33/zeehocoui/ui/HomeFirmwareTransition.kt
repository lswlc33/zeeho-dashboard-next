package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun vehicleModeKey(repository: AppRepository?, vin: String): String? = remember(repository, vin) {
    if (vin.isBlank()) null else repository?.featureSha256(vin.encodeToByteArray())
}

@Composable
internal fun firmwareTransition(trigger: Int): Modifier {
    val progress = remember { Animatable(1f) }
    val accent = COUITheme.colorScheme.primary
    LaunchedEffect(trigger) {
        if (trigger > 0) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(580, easing = FastOutSlowInEasing))
        }
    }
    return Modifier.graphicsLayer {
        scaleX = 1f - .035f * (1f - progress.value)
        scaleY = scaleX
    }.drawWithContent {
        drawContent()
        val t = progress.value
        if (t < 1f) drawCircle(accent.copy(alpha = .24f * (1f - t)), Offset(size.width, size.height).getDistance() * t, Offset.Zero)
    }
}
