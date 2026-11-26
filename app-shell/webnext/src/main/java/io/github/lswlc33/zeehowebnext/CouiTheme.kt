package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.github.suqi8.coui.kmp.theme.COUIThemeColor
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController

/**
 * 主题色键 "monet" 走 COUI 的 Monet 模式：不传 themeColor/keyColor，由库读取系统
 * 动态色板（Android 12+ 原生角色，ColorOS 自定义色板由库解析）。普通 Light/Dark/System
 * 仍用 themeColor 生成强调色族，保留官方明暗中性色和面板色，避免把整页染成主题色。
 */
@Composable
internal fun rememberCouiThemeController(themeMode: String, accentKey: String): ThemeController =
    remember(themeMode, accentKey) {
        val monet = accentKey == "monet"
        ThemeController(
            colorSchemeMode = when {
                monet -> when (themeMode) {
                    "light" -> ColorSchemeMode.MonetLight
                    "dark" -> ColorSchemeMode.MonetDark
                    else -> ColorSchemeMode.MonetSystem
                }
                themeMode == "light" -> ColorSchemeMode.Light
                themeMode == "dark" -> ColorSchemeMode.Dark
                else -> ColorSchemeMode.System
            },
            // Monet 必须留空：themeColor 会覆盖系统色板，keyColor 会改成手动种子色。
            themeColor = if (monet) null else COUIThemeColor.fromColor(accentColor(accentKey)),
        )
    }
