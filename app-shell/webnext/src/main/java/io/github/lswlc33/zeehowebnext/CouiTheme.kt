package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import io.github.lswlc33.zeehocoui.theme.CouiThemePalette
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferences
import io.github.lswlc33.zeehocoui.theme.couiAccentColor
import io.github.lswlc33.zeehocoui.theme.rememberSharedCouiThemeController
import io.github.suqi8.coui.kmp.theme.ThemeController

internal const val DEFAULT_COUI_ACCENT = io.github.lswlc33.zeehocoui.theme.DEFAULT_COUI_ACCENT

/** Preserve every Android caller and the existing foreground-invalidated Monet palette cache. */
@Composable
internal fun rememberCouiThemeController(
    themeMode: String,
    accentKey: String,
    monetEnabled: Boolean,
): ThemeController {
    val system = if (accentKey == "monet") rememberCouiSystemPalette() else null
    val sharedPalette = remember(system) { system?.let { CouiThemePalette(it.light, it.dark) } }
    return rememberSharedCouiThemeController(
        preferences = CouiThemePreferences.fromStored(themeMode, accentKey, monetEnabled),
        systemPalette = sharedPalette,
    )
}

internal fun accentColor(key: String): Color = couiAccentColor(key)
