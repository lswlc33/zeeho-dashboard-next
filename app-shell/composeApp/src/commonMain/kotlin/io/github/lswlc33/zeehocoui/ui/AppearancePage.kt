package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.theme.*
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Explicit appearance choices update the same durable preference model on both hosts. */
@Composable
internal fun AppearancePage(
    preferences: CouiThemePreferences,
    onChange: (CouiThemePreferences) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CouiPage(title = stringResource(Res.string.appearance_shared_title), modifier = modifier, onBack = onBack) {
        item {
            RowsCard {
                item {
                    CouiOverlayLifetime {
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.appearance_shared_mode),
                            items = listOf(stringResource(Res.string.appearance_shared_system), stringResource(Res.string.appearance_shared_light), stringResource(Res.string.appearance_shared_dark)),
                            selectedIndex = CouiThemeMode.entries.indexOf(preferences.mode),
                            onSelectedIndexChange = { index -> CouiThemeMode.entries.getOrNull(index)?.let { onChange(preferences.copy(mode = it)) } },
                        )
                    }
                }
                item {
                    CouiOverlayLifetime {
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.appearance_shared_accent),
                            items = CouiAccent.entries.map { stringResource(accentResource(it)) },
                            selectedIndex = CouiAccent.entries.indexOf(preferences.accent),
                            onSelectedIndexChange = { index -> CouiAccent.entries.getOrNull(index)?.let { onChange(preferences.copy(accent = it)) } },
                        )
                    }
                }
                item {
                    SwitchPreference(
                        title = stringResource(Res.string.appearance_shared_monet),
                        checked = preferences.monetEnabled,
                        onCheckedChange = { onChange(preferences.copy(monetEnabled = it)) },
                    )
                }
            }
        }
    }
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
