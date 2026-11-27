package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController

/**
 * 主题色键 "monet" 使用系统动态色板。
 *
 * 不直接走库的 `ColorSchemeMode.Monet*`：库在没有 keyColor 时，`currentColors()`
 * **每次重组**都调用 `platformDynamicColors()`（跨进程读系统设置 + JSON 解析 +
 * materialkolor 重建色板，外加每帧日志），这就是选中 Monet 后整页卡顿的根因。
 * 这里把同一函数的结果按进程缓存一次，作为 lightColors/darkColors 注入普通的
 * System/Light/Dark 模式（themeColor 留空），色值与 Monet 模式逐项一致。
 *
 * 预设色也交给库的 Monet TonalSpot 生成明暗色阶；fromColor 只复制 seed 和透明度，
 * 不会生成深浅 tonal roles。带 keyColor 的官方 Monet 分支内部使用 remember，
 * 仅在 seed/明暗变化时重建色板，不会逐帧读取系统或重建。
 */
@Composable
internal fun rememberCouiThemeController(themeMode: String, accentKey: String): ThemeController {
    val monet = accentKey == "monet"
    val system = if (monet) rememberCouiSystemPalette() else null
    return remember(themeMode, accentKey, system) {
        val mode = when (themeMode) {
            "light" -> ColorSchemeMode.Light
            "dark" -> ColorSchemeMode.Dark
            else -> ColorSchemeMode.System
        }
        if (system != null) {
            // themeColor 为空 ⇒ themed() 原样返回缓存色板，不再逐帧重算。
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

/** 主题色预设；根层由 COUI 生成对应的强调色槽位。 */
internal fun accentColor(key: String): Color = when (key) {
    "cyan" -> Color(0xFF06B6D4)
    "teal" -> Color(0xFF14B8A6)
    "green" -> Color(0xFF22C55E)
    "lime" -> Color(0xFF84CC16)
    "yellow" -> Color(0xFFEAB308)
    "orange" -> Color(0xFFF97316)
    "red" -> Color(0xFFEF4444)
    "pink" -> Color(0xFFEC4899)
    "purple" -> Color(0xFF8B5CF6)
    else -> Color(0xFF3B82F6)
}
