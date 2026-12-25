package io.github.lswlc33.zeehocoui.theme

import androidx.compose.runtime.Composable
import java.util.prefs.Preferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private class JvmCouiThemePreferenceStore : CouiThemePreferenceStore {
    private val storage = Preferences.userRoot().node("io/github/lswlc33/zeehocoui/" + CouiThemePreferenceKeys.STORE)
    private val mutablePreferences = MutableStateFlow(CouiThemePreferences.fromStored(
        storage.get(CouiThemePreferenceKeys.MODE, CouiThemeMode.System.key),
        storage.get(CouiThemePreferenceKeys.ACCENT, DEFAULT_COUI_ACCENT),
        storage.getBoolean(CouiThemePreferenceKeys.MONET, false),
        storage.getBoolean(CouiThemePreferenceKeys.MUSIC_CARD_VISIBLE, true),
        storage.getBoolean(CouiThemePreferenceKeys.CURRENT_MEDIA_ARTWORK_BACKGROUND, false),
        wsVehicles = storage.get(CouiThemePreferenceKeys.WS_VEHICLES, ""),
        homeLayout = storage.get(CouiThemePreferenceKeys.HOME_LAYOUT, "default"),
    ))
    override val preferences: StateFlow<CouiThemePreferences> = mutablePreferences.asStateFlow()

    override fun update(preferences: CouiThemePreferences) {
        storage.put(CouiThemePreferenceKeys.MODE, preferences.mode.key)
        storage.put(CouiThemePreferenceKeys.ACCENT, preferences.accent.key)
        storage.putBoolean(CouiThemePreferenceKeys.MONET, preferences.monetEnabled)
        storage.putBoolean(CouiThemePreferenceKeys.MUSIC_CARD_VISIBLE, preferences.musicCardVisible)
        storage.putBoolean(CouiThemePreferenceKeys.CURRENT_MEDIA_ARTWORK_BACKGROUND, preferences.currentMediaArtworkBackgroundEnabled)
        storage.put(CouiThemePreferenceKeys.WS_VEHICLES, preferences.wsVehicles)
        storage.put(CouiThemePreferenceKeys.HOME_LAYOUT, preferences.homeLayout)
        storage.flush()
        mutablePreferences.value = preferences
    }
}

private val sharedJvmThemePreferenceStore: CouiThemePreferenceStore by lazy { JvmCouiThemePreferenceStore() }

@Composable
public actual fun rememberCouiThemePreferenceStore(): CouiThemePreferenceStore = sharedJvmThemePreferenceStore
