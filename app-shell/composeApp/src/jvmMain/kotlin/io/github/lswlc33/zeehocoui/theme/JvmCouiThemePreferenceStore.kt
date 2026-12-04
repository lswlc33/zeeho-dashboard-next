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
    ))
    override val preferences: StateFlow<CouiThemePreferences> = mutablePreferences.asStateFlow()

    override fun update(preferences: CouiThemePreferences) {
        storage.put(CouiThemePreferenceKeys.MODE, preferences.mode.key)
        storage.put(CouiThemePreferenceKeys.ACCENT, preferences.accent.key)
        storage.putBoolean(CouiThemePreferenceKeys.MONET, preferences.monetEnabled)
        storage.flush()
        mutablePreferences.value = preferences
    }
}

private val sharedJvmThemePreferenceStore: CouiThemePreferenceStore by lazy { JvmCouiThemePreferenceStore() }

@Composable
public actual fun rememberCouiThemePreferenceStore(): CouiThemePreferenceStore = sharedJvmThemePreferenceStore
