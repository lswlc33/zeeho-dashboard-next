package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import io.github.suqi8.coui.kmp.theme.COUIThemeColor
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController

/**
 * COUI 2.1.0 普通 Light/Dark/System 模式通过 themeColor 应用主题色族；
 * keyColor 只供 Monet 模式使用。保留官方明暗中性色和面板色，避免把整页染成主题色。
 */
@Composable
internal fun rememberCouiThemeController(themeMode: String, accent: Color): ThemeController =
    remember(themeMode, accent) {
        ThemeController(
            colorSchemeMode = when (themeMode) {
                "light" -> ColorSchemeMode.Light
                "dark" -> ColorSchemeMode.Dark
                else -> ColorSchemeMode.System
            },
            themeColor = COUIThemeColor.fromColor(accent),
        )
    }
