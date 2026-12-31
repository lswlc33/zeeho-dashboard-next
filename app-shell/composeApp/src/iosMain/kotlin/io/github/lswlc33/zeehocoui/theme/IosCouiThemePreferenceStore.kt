@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.theme

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSUserDefaults

/** Appearance is non-sensitive and survives process restarts in its own coui_ui defaults suite. */
public class IosCouiThemePreferenceStore : CouiThemePreferenceStore {
    private val storage = NSUserDefaults(suiteName = CouiThemePreferenceKeys.STORE)
    private val mutablePreferences = MutableStateFlow(CouiThemePreferences.fromStored(
        themeMode = storage.stringForKey(CouiThemePreferenceKeys.MODE),
        accentKey = storage.stringForKey(CouiThemePreferenceKeys.ACCENT),
        monetEnabled = storage.boolForKey(CouiThemePreferenceKeys.MONET),
        musicCardVisible = storage.objectForKey(CouiThemePreferenceKeys.MUSIC_CARD_VISIBLE)?.let { storage.boolForKey(CouiThemePreferenceKeys.MUSIC_CARD_VISIBLE) } ?: true,
        currentMediaArtworkBackgroundEnabled = storage.objectForKey(CouiThemePreferenceKeys.CURRENT_MEDIA_ARTWORK_BACKGROUND)?.let { storage.boolForKey(CouiThemePreferenceKeys.CURRENT_MEDIA_ARTWORK_BACKGROUND) } ?: false,
        wsVehicles = storage.stringForKey(CouiThemePreferenceKeys.WS_VEHICLES) ?: "",
        homeLayout = storage.stringForKey(CouiThemePreferenceKeys.HOME_LAYOUT) ?: "default",
    ))
    override val preferences: StateFlow<CouiThemePreferences> = mutablePreferences.asStateFlow()

    override fun update(preferences: CouiThemePreferences) {
        storage.setObject(preferences.mode.key, forKey = CouiThemePreferenceKeys.MODE)
        storage.setObject(preferences.accent.key, forKey = CouiThemePreferenceKeys.ACCENT)
        storage.setBool(preferences.monetEnabled, forKey = CouiThemePreferenceKeys.MONET)
        storage.setBool(preferences.musicCardVisible, forKey = CouiThemePreferenceKeys.MUSIC_CARD_VISIBLE)
        storage.setBool(preferences.currentMediaArtworkBackgroundEnabled, forKey = CouiThemePreferenceKeys.CURRENT_MEDIA_ARTWORK_BACKGROUND)
        storage.setObject(preferences.wsVehicles, forKey = CouiThemePreferenceKeys.WS_VEHICLES)
        storage.setObject(preferences.homeLayout, forKey = CouiThemePreferenceKeys.HOME_LAYOUT)
        mutablePreferences.value = preferences
    }
}

private val sharedIosThemePreferenceStore: CouiThemePreferenceStore by lazy { IosCouiThemePreferenceStore() }

@Composable
public actual fun rememberCouiThemePreferenceStore(): CouiThemePreferenceStore = sharedIosThemePreferenceStore
