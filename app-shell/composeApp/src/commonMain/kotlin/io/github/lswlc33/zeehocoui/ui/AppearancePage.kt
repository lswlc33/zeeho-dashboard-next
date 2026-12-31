package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.theme.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.preference.WindowDropdownPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.platformDynamicColors
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Original Android theme panel controls and ordering, with the shared durable preference model. */
@Composable
internal fun AppearancePage(
    preferences: CouiThemePreferences,
    onChange: (CouiThemePreferences) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: ((String) -> Unit)? = null,
) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(Res.string.secondary_unavailable)
    fun open(route: String) { if (onOpen != null) onOpen(route) else scope.launch { snackbar.showSnackbar(unavailable) } }
    CouiPage(title = stringResource(Res.string.secondary_home_topbar_theme), modifier = modifier, onBack = onBack, snackbarHostState = snackbar) {
        item {
            PreferenceCategory(title = stringResource(Res.string.secondary_home_theme_mode))
            SegmentButton(
                items = listOf(stringResource(Res.string.secondary_home_theme_system), stringResource(Res.string.secondary_home_theme_light), stringResource(Res.string.secondary_home_theme_dark)),
                selectedIndex = CouiThemeMode.entries.indexOf(preferences.mode),
                onSelectedIndexChange = { index -> CouiThemeMode.entries.getOrNull(index)?.let { onChange(preferences.copy(mode = it)) } },
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
        }
        item {
            RowsCard(Modifier.animateItem(fadeOutSpec = null)) { item {
                SwitchPreference(
                    title = stringResource(Res.string.secondary_home_theme_monet),
                    summary = stringResource(Res.string.secondary_home_theme_monet_hint),
                    checked = preferences.monetEnabled,
                    onCheckedChange = { onChange(preferences.copy(monetEnabled = it)) },
                )
            } }
        }
        item { PreferenceCategory(title = stringResource(Res.string.secondary_home_theme_personal)) }
        item {
            RowsCard(Modifier.animateItem(fadeOutSpec = null)) { item { ArrowPreference(
                title = stringResource(Res.string.secondary_home_theme_vehicle_art),
                summary = stringResource(Res.string.secondary_home_theme_vehicle_art_hint),
                onClick = { open("vehicle_model") },
            ) } }
        }
        item {
            RowsCard(Modifier.animateItem(fadeOutSpec = null)) { item { ArrowPreference(
                title = stringResource(Res.string.secondary_app_custom_wallpaper_title),
                summary = stringResource(Res.string.secondary_app_custom_wallpaper_summary),
                onClick = { open("home_wallpaper") },
            ) } }
        }
        item { PreferenceCategory(title = stringResource(Res.string.secondary_home_theme_color)) }
        item {
            RowsCard(Modifier.animateItem(fadeOutSpec = null)) { item { CouiOverlayLifetime { AndroidSecondaryAccentDropdown(preferences.accent) { onChange(preferences.copy(accent = it)) } } } }
        }
    }
}

@Composable
internal fun AndroidSecondaryAccentDropdown(accent: CouiAccent, onSelect: (CouiAccent) -> Unit) {
    WindowDropdownPreference(
        title = stringResource(Res.string.secondary_home_theme_color),
        startAction = { AndroidSecondaryAccentSwatch(accent) },
        entry = DropdownEntry(CouiAccent.entries.map { value -> DropdownItem(
            text = stringResource(accentResource(value)),
            selected = value == accent,
            icon = { slot -> AndroidSecondaryAccentSwatch(value, slot) },
            onClick = { onSelect(value) },
        ) }),
    )
}

@Composable
private fun AndroidSecondaryAccentSwatch(accent: CouiAccent, modifier: Modifier = Modifier) {
    val swatch = if (accent == CouiAccent.Monet) platformDynamicColors(dark = COUITheme.colorScheme.isDark).primary else couiAccentColor(accent.key)
    Box(modifier, contentAlignment = Alignment.Center) { Box(Modifier.size(18.dp).background(swatch, CircleShape)) }
}

private fun accentResource(accent: CouiAccent): StringResource = when (accent) {
    CouiAccent.Monet -> Res.string.appearance_shared_system_accent
    CouiAccent.Blue -> Res.string.appearance_shared_blue
    CouiAccent.Cyan -> Res.string.appearance_shared_cyan
    CouiAccent.Teal -> Res.string.appearance_shared_teal
    CouiAccent.Green -> Res.string.appearance_shared_green
    CouiAccent.Lime -> Res.string.appearance_shared_lime
    CouiAccent.Yellow -> Res.string.appearance_shared_yellow
    CouiAccent.Orange -> Res.string.appearance_shared_orange
    CouiAccent.Red -> Res.string.appearance_shared_red
    CouiAccent.Pink -> Res.string.appearance_shared_pink
    CouiAccent.Purple -> Res.string.appearance_shared_purple
}
