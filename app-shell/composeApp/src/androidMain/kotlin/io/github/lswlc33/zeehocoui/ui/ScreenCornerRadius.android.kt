package io.github.lswlc33.zeehocoui.ui

import android.os.Build
import android.view.RoundedCorner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

@Composable
internal actual fun rememberScreenCornerRadiusPx(): Float {
    val view = LocalView.current
    val density = LocalDensity.current
    val fallback = with(density) { 38.dp.toPx() }
    return remember(view, fallback) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val insets = view.rootWindowInsets
            val radii = listOf(
                insets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius,
                insets?.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius,
                insets?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius,
                insets?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius,
            ).mapNotNull { it?.takeIf { r -> r > 0 } }
            radii.maxOrNull()?.toFloat() ?: fallback
        } else {
            fallback
        }
    }
}
