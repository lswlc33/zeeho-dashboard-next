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
    ))
    override val preferences: StateFlow<CouiThemePreferences> = mutablePreferences.asStateFlow()

    override fun update(preferences: CouiThemePreferences) {
        storage.setObject(preferences.mode.key, forKey = CouiThemePreferenceKeys.MODE)
        storage.setObject(preferences.accent.key, forKey = CouiThemePreferenceKeys.ACCENT)
        storage.setBool(preferences.monetEnabled, forKey = CouiThemePreferenceKeys.MONET)
        mutablePreferences.value = preferences
    }
}

private val sharedIosThemePreferenceStore: CouiThemePreferenceStore by lazy { IosCouiThemePreferenceStore() }

@Composable
public actual fun rememberCouiThemePreferenceStore(): CouiThemePreferenceStore = sharedIosThemePreferenceStore
