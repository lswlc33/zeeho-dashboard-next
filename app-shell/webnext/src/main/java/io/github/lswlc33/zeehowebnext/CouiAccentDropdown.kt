package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.DropdownEntry
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.preference.WindowDropdownPreference
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun CouiAccentDropdown(accentKey: String, onSelect: (String) -> Unit) {
    // Display order is independent of the default selection.
    val selectedKey = accentPresets.firstOrNull { it.first == accentKey }?.first ?: DEFAULT_COUI_ACCENT
    WindowDropdownPreference(
        title = stringResource(R.string.home_theme_color),
        startAction = { AccentSwatch(selectedKey) },
        entry = DropdownEntry(accentPresets.map { (key, label) ->
            DropdownItem(text = stringResource(label), selected = key == selectedKey,
                icon = { slot -> AccentSwatch(key, slot) }, onClick = { onSelect(key) })
        }),
    )
}

@Composable
internal fun CouiVehicleThemeDropdown(themeKey: String, onSelect: (String) -> Unit) {
    val selectedKey = if (themeKey == VEHICLE_THEME_NINEBOT) VEHICLE_THEME_NINEBOT else VEHICLE_THEME_GEOMETRY
    WindowDropdownPreference(
        title = stringResource(R.string.home_theme_vehicle),
        entry = DropdownEntry(listOf(
            DropdownItem(
                text = stringResource(R.string.home_theme_geometry),
                selected = selectedKey == VEHICLE_THEME_GEOMETRY,
                onClick = { onSelect(VEHICLE_THEME_GEOMETRY) },
            ),
            DropdownItem(
                text = stringResource(R.string.home_theme_ninebot),
                selected = selectedKey == VEHICLE_THEME_NINEBOT,
                onClick = { onSelect(VEHICLE_THEME_NINEBOT) },
            ),
        )),
    )
}

internal const val VEHICLE_THEME_GEOMETRY = "geometry"
internal const val VEHICLE_THEME_NINEBOT = "ninebot"

@Composable
private fun AccentSwatch(key: String, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = androidx.compose.ui.Alignment.Center) {
        // Monet 没有固定色值：必须显示系统色板的当前主色，而不是"当前生效"的强调色
        // （否则选中蓝色时 Monet 那一行也画成蓝色，与它实际会应用的系统色不符）。
        val swatch = if (key == "monet") {
            rememberCouiSystemPalette().primary(COUITheme.colorScheme.isDark)
        } else {
            accentColor(key)
        }
        Box(Modifier.size(18.dp).background(swatch, CircleShape))
    }
}
