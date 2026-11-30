package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.github.suqi8.coui.kmp.theme.COUIThemeColor
import io.github.suqi8.coui.kmp.theme.Colors
import io.github.suqi8.coui.kmp.theme.darkColorScheme
import io.github.suqi8.coui.kmp.theme.lightColorScheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController

// 未保存主题色时复用青色预设；读取默认值不写回或替换用户已选颜色。
internal const val DEFAULT_COUI_ACCENT = "cyan"

/**
 * 取色来源与莫奈开关独立：关闭时只覆盖强调色，保留 COUI 普通明暗色板。
 * 开启时预设色使用官方 TonalSpot；系统色直接复用进程缓存，避免库在没有
 * keyColor 的 Monet 分支中每次重组都读取系统设置并重新生成色板。
 */
@Composable
internal fun rememberCouiThemeController(
    themeMode: String,
    accentKey: String,
    monetEnabled: Boolean,
): ThemeController {
    val system = if (accentKey == "monet") rememberCouiSystemPalette() else null
    return remember(themeMode, accentKey, monetEnabled, system) {
        val mode = when (themeMode) {
            "light" -> ColorSchemeMode.Light
            "dark" -> ColorSchemeMode.Dark
            else -> ColorSchemeMode.System
        }
        if (!monetEnabled) {
            val lightAccent = system?.light?.primary ?: accentColor(accentKey)
            val darkAccent = system?.dark?.primary ?: accentColor(accentKey)
            ThemeController(
                colorSchemeMode = mode,
                lightColors = accentBaseColors(lightColorScheme(), lightAccent),
                darkColors = accentBaseColors(darkColorScheme(), darkAccent),
                themeColor = COUIThemeColor.fromColor(lightAccent, darkAccent),
            )
        } else if (system != null) {
            // themeColor 为空，直接返回缓存的完整系统色板。
            ThemeController(
                colorSchemeMode = mode,
                lightColors = system.light,
                darkColors = system.dark,
            )
        } else {
            ThemeController(
                colorSchemeMode = when (themeMode) {
                    "light" -> ColorSchemeMode.MonetLight
                    "dark" -> ColorSchemeMode.MonetDark
                    else -> ColorSchemeMode.MonetSystem
                },
                keyColor = accentColor(accentKey),
            )
        }
    }
}

// 官方 themeColor 覆盖强调色；配对实心强调色上的前景，不改变中性色与语义色。
private fun accentBaseColors(base: Colors, accent: Color): Colors {
    val luminance = accent.luminance()
    val onAccent = if ((luminance + 0.05f) / 0.05f >= 1.05f / (luminance + 0.05f)) Color.Black else Color.White
    return base.copy(
        onPrimary = onAccent,
        labelOnColor = onAccent,
        disabledOnPrimaryButton = onAccent.copy(alpha = base.disabledOnPrimaryButton.alpha),
    )
}

/** 主题色预设；根层由 COUI 生成对应的强调色槽位。 */
internal fun accentColor(key: String): Color = when (key) {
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
    else -> accentColor(DEFAULT_COUI_ACCENT)
}
