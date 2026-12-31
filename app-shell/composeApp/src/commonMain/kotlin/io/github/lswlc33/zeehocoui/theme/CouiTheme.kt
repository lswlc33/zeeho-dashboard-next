package io.github.lswlc33.zeehocoui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.github.suqi8.coui.kmp.theme.COUIThemeColor
import io.github.suqi8.coui.kmp.theme.Colors
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
import io.github.suqi8.coui.kmp.theme.darkColorScheme
import io.github.suqi8.coui.kmp.theme.lightColorScheme
import io.github.suqi8.coui.kmp.theme.platformDynamicColors

/** A host may inject its existing process cache and invalidate it on foreground entry. */
public class CouiThemePalette(public val light: Colors, public val dark: Colors)

/** All hosts use the same immutable COUI 2.1.0 controller and independent Monet semantics. */
@Composable
public fun rememberSharedCouiThemeController(
    preferences: CouiThemePreferences,
    systemPalette: CouiThemePalette? = null,
): ThemeController {
    val system = if (preferences.accent == CouiAccent.Monet) {
        systemPalette ?: rememberSharedSystemPalette()
    } else null
    return remember(preferences, system) { createCouiThemeController(preferences, system) }
}

private object SharedSystemPaletteCache {
    var palette: CouiThemePalette? = null
}

@Composable
private fun rememberSharedSystemPalette(): CouiThemePalette {
    SharedSystemPaletteCache.palette?.let { return it }
    val palette = CouiThemePalette(
        light = platformDynamicColors(dark = false),
        dark = platformDynamicColors(dark = true),
    )
    SharedSystemPaletteCache.palette = palette
    return palette
}

/** Non-composable factory makes mode/accent/Monet behavior identical for every root. */
public fun createCouiThemeController(
    preferences: CouiThemePreferences,
    systemPalette: CouiThemePalette? = null,
): ThemeController {
    val mode = when (preferences.mode) {
        CouiThemeMode.Light -> ColorSchemeMode.Light
        CouiThemeMode.Dark -> ColorSchemeMode.Dark
        CouiThemeMode.System -> ColorSchemeMode.System
    }
    val system = systemPalette.takeIf { preferences.accent == CouiAccent.Monet }
    return if (!preferences.monetEnabled) {
        val lightAccent = system?.light?.primary ?: couiAccentColor(preferences.accent.key)
        val darkAccent = system?.dark?.primary ?: couiAccentColor(preferences.accent.key)
        ThemeController(
            colorSchemeMode = mode,
            lightColors = accentBaseColors(lightColorScheme(), lightAccent),
            darkColors = accentBaseColors(darkColorScheme(), darkAccent),
            themeColor = COUIThemeColor.fromColor(lightAccent, darkAccent),
        )
    } else if (system != null) {
        ThemeController(colorSchemeMode = mode, lightColors = system.light, darkColors = system.dark)
    } else {
        ThemeController(
            colorSchemeMode = when (preferences.mode) {
                CouiThemeMode.Light -> ColorSchemeMode.MonetLight
                CouiThemeMode.Dark -> ColorSchemeMode.MonetDark
                CouiThemeMode.System -> ColorSchemeMode.MonetSystem
            },
            keyColor = couiAccentColor(preferences.accent.key),
        )
    }
}

private fun accentBaseColors(base: Colors, accent: Color): Colors {
    val luminance = accent.luminance()
    val onAccent = if ((luminance + 0.05f) / 0.05f >= 1.05f / (luminance + 0.05f)) Color.Black else Color.White
    return base.copy(
        onPrimary = onAccent,
        labelOnColor = onAccent,
        disabledOnPrimaryButton = onAccent.copy(alpha = base.disabledOnPrimaryButton.alpha),
    )
}

/** Brand preset swatches deliberately preserve the established Android ARGB colors. */
public fun couiAccentColor(key: String): Color = when (key) {
    "blue" -> Color(0xFF3B82F6)
    "cyan" -> Color(0xFF06B6D4)
    "teal" -> Color(0xFF14B8A6)
    "green" -> Color(0xFF22C55E)
    "lime" -> Color(0xFF84CC16)
    "yellow" -> Color(0xFFEAB308)
    "orange" -> Color(0xFFF97316)
    "red" -> Color(0xFFEF4444)
    "pink" -> Color(0xFFEC4899)
    "purple" -> Color(0xFF8B5CF6)
    else -> couiAccentColor(DEFAULT_COUI_ACCENT)
}
