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
    val selectedKey = accentPresets.firstOrNull { it.first == accentKey }?.first ?: accentPresets.first().first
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
private fun AccentSwatch(key: String, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = androidx.compose.ui.Alignment.Center) {
        // Monet 没有固定色值；色点直接显示当前系统色板的主色。
        val swatch = if (key == "monet") COUITheme.colorScheme.primary else accentColor(key)
        Box(Modifier.size(18.dp).background(swatch, CircleShape))
    }
}
