package io.github.lswlc33.zeehocoui.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Reads and observes the existing Android file, including import transactions and removals. */
public class AndroidCouiThemePreferenceStore(context: Context) : CouiThemePreferenceStore {
    private val storage = context.applicationContext.getSharedPreferences(CouiThemePreferenceKeys.STORE, Context.MODE_PRIVATE)
    private val mutablePreferences = MutableStateFlow(read())
    override val preferences: StateFlow<CouiThemePreferences> = mutablePreferences.asStateFlow()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == CouiThemePreferenceKeys.WS_VEHICLES || key == CouiThemePreferenceKeys.HOME_LAYOUT || key == CouiThemePreferenceKeys.MODE || key == CouiThemePreferenceKeys.ACCENT || key == CouiThemePreferenceKeys.MONET || key == CouiThemePreferenceKeys.MUSIC_CARD_VISIBLE || key == CouiThemePreferenceKeys.CURRENT_MEDIA_ARTWORK_BACKGROUND) {
            mutablePreferences.value = read()
        }
    }

    internal fun observe() {
        storage.registerOnSharedPreferenceChangeListener(listener)
        mutablePreferences.value = read()
    }

    internal fun stopObserving() { storage.unregisterOnSharedPreferenceChangeListener(listener) }

    private fun read(): CouiThemePreferences = CouiThemePreferences.fromStored(
        themeMode = storage.getString(CouiThemePreferenceKeys.MODE, CouiThemeMode.System.key),
        accentKey = storage.getString(CouiThemePreferenceKeys.ACCENT, DEFAULT_COUI_ACCENT),
        monetEnabled = storage.getBoolean(CouiThemePreferenceKeys.MONET, false),
        musicCardVisible = storage.getBoolean(CouiThemePreferenceKeys.MUSIC_CARD_VISIBLE, true),
        currentMediaArtworkBackgroundEnabled = storage.getBoolean(CouiThemePreferenceKeys.CURRENT_MEDIA_ARTWORK_BACKGROUND, false),
        wsVehicles = storage.getString(CouiThemePreferenceKeys.WS_VEHICLES, "") ?: "",
        homeLayout = storage.getString(CouiThemePreferenceKeys.HOME_LAYOUT, "default") ?: "default",
    )

    override fun update(preferences: CouiThemePreferences) {
        storage.edit()
            .putString(CouiThemePreferenceKeys.MODE, preferences.mode.key)
            .putString(CouiThemePreferenceKeys.ACCENT, preferences.accent.key)
            .putBoolean(CouiThemePreferenceKeys.MONET, preferences.monetEnabled)
            .putBoolean(CouiThemePreferenceKeys.MUSIC_CARD_VISIBLE, preferences.musicCardVisible)
            .putBoolean(CouiThemePreferenceKeys.CURRENT_MEDIA_ARTWORK_BACKGROUND, preferences.currentMediaArtworkBackgroundEnabled)
            .putString(CouiThemePreferenceKeys.WS_VEHICLES, preferences.wsVehicles)
            .putString(CouiThemePreferenceKeys.HOME_LAYOUT, preferences.homeLayout)
            .apply()
        mutablePreferences.value = preferences
    }
}

@Composable
public actual fun rememberCouiThemePreferenceStore(): CouiThemePreferenceStore {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { AndroidCouiThemePreferenceStore(context) }
    DisposableEffect(store) {
        store.observe()
        onDispose { store.stopObserving() }
    }
    return store
}
