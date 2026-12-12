package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable

/** Returns the physical display corner radius in pixels so fullscreen effects hug the hardware bezel. */
@Composable
internal expect fun rememberScreenCornerRadiusPx(): Float
