package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayInputDialog
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference

internal fun readGaugePreferences(preferences: SharedPreferences): GaugePreferences {
    val legacyBool = preferences.getBoolean(CouiGaugePowerPolicy.KEY_GPS_ABOVE_45, false)
    val storedMode = preferences.getString(CouiGaugePowerPolicy.KEY_GPS_MODE, null)
    val mode = if (storedMode != null) CouiGaugePowerPolicy.normalizeGpsMode(storedMode)
        else if (legacyBool) CouiGaugePowerPolicy.GPS_MODE_ABOVE_45 else CouiGaugePowerPolicy.GPS_MODE_OFF
    fun current(key: String, default: Int) = preferences.getInt(key, default)
        .takeIf { it in CouiGaugePowerPolicy.CURRENT_RANGE_A } ?: default
    val savedBoostStyle = CouiGaugePowerPolicy.normalizeBoostStyle(preferences.getString(CouiGaugePowerPolicy.KEY_BOOST_STYLE, null))
    return GaugePreferences(
        powerFormula = preferences.getString(CouiGaugePowerPolicy.KEY_POWER_FORMULA, null)
            ?: CouiGaugePowerPolicy.DEFAULT_POWER_FORMULA,
        useGpsAbove45 = mode != CouiGaugePowerPolicy.GPS_MODE_OFF,
        gpsMode = mode,
        maxOutputCurrentA = current(CouiGaugePowerPolicy.KEY_MAX_OUTPUT_CURRENT_A, CouiGaugePowerPolicy.DEFAULT_MAX_OUTPUT_CURRENT_A),
        maxRegenCurrentA = current(CouiGaugePowerPolicy.KEY_MAX_REGEN_CURRENT_A, CouiGaugePowerPolicy.DEFAULT_MAX_REGEN_CURRENT_A),
        boostStyle = savedBoostStyle,
        boostThresholdA = current(CouiGaugePowerPolicy.KEY_BOOST_THRESHOLD_A, CouiGaugePowerPolicy.DEFAULT_BOOST_THRESHOLD_A),
        nitroTimerEnabled = preferences.getBoolean(CouiGaugePowerPolicy.KEY_NITRO_TIMER_ENABLED, false),
        nitroCooldownSeconds = preferences.getInt(CouiGaugePowerPolicy.KEY_NITRO_COOLDOWN_SECONDS, CouiGaugePowerPolicy.DEFAULT_NITRO_COOLDOWN_SECONDS)
            .takeIf { it in CouiGaugePowerPolicy.NITRO_COOLDOWN_RANGE_SECONDS } ?: CouiGaugePowerPolicy.DEFAULT_NITRO_COOLDOWN_SECONDS,
    )
}

/** Preserve the last 0.13/0.14 GPS choice once, including an explicit opt-out. */
internal fun migrateLegacyGaugeGpsPreferences(store: SharedPreferences, legacy: SharedPreferences) {
    val migratedKey = "gps_speed_v1_migrated"
    if (store.getBoolean(migratedKey, false)) return
    val editor = store.edit()
    val legacyKey = "zeeho.gauge.gps-speed.v1"
    if (legacy.contains(legacyKey)) {
        editor.putBoolean(CouiGaugePowerPolicy.KEY_GPS_ABOVE_45, legacy.getBoolean(legacyKey, false))
    }
    editor.putBoolean(migratedKey, true).apply()
}

/** Observable settings for a gauge, including writes made by the settings page. */
@Composable
fun rememberGaugePreferences(): State<GaugePreferences> {
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences(CouiGaugePowerPolicy.PREFERENCES_NAME, Context.MODE_PRIVATE).also { store ->
            migrateLegacyGaugeGpsPreferences(store, context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE))
        }
    }
    val state = remember(preferences) { mutableStateOf(readGaugePreferences(preferences)) }
    val listener = remember(preferences) {
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == CouiGaugePowerPolicy.KEY_POWER_FORMULA || key == CouiGaugePowerPolicy.KEY_MAX_OUTPUT_CURRENT_A || key == CouiGaugePowerPolicy.KEY_MAX_REGEN_CURRENT_A || key == CouiGaugePowerPolicy.KEY_BOOST_STYLE || key == CouiGaugePowerPolicy.KEY_BOOST_THRESHOLD_A ||
                key == CouiGaugePowerPolicy.KEY_NITRO_TIMER_ENABLED || key == CouiGaugePowerPolicy.KEY_NITRO_COOLDOWN_SECONDS || key == CouiGaugePowerPolicy.KEY_GPS_ABOVE_45 || key == CouiGaugePowerPolicy.KEY_GPS_MODE) {
                state.value = readGaugePreferences(preferences)
            }
        }
    }
    DisposableEffect(preferences, listener) {
        preferences.registerOnSharedPreferenceChangeListener(listener)
        state.value = readGaugePreferences(preferences)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return state
}


