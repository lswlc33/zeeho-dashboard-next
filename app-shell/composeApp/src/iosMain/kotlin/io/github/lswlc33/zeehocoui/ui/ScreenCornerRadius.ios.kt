package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

@Composable
internal actual fun rememberScreenCornerRadiusPx(): Float = with(LocalDensity.current) { 44.dp.toPx() }
