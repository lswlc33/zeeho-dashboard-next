package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.staticCompositionLocalOf

/** The shared root gives an expanded replay first refusal for system/toolbar back. */
internal val LocalRideBackHandler = staticCompositionLocalOf<((() -> Unit)?) -> Unit> { { _ -> } }
