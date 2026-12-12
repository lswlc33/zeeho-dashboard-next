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
    val savedMaxPower = preferences.getInt(CouiGaugePowerPolicy.KEY_MAX_POWER_W, CouiGaugePowerPolicy.DEFAULT_MAX_POWER_W)
    val savedBoostStyle = CouiGaugePowerPolicy.normalizeBoostStyle(preferences.getString(CouiGaugePowerPolicy.KEY_BOOST_STYLE, null))
    val savedBoostThreshold = preferences.getInt(CouiGaugePowerPolicy.KEY_BOOST_THRESHOLD_W, CouiGaugePowerPolicy.DEFAULT_BOOST_THRESHOLD_W)
    return GaugePreferences(
        powerFormula = preferences.getString(CouiGaugePowerPolicy.KEY_POWER_FORMULA, null)
            ?: CouiGaugePowerPolicy.DEFAULT_POWER_FORMULA,
        useGpsAbove45 = mode != CouiGaugePowerPolicy.GPS_MODE_OFF,
        gpsMode = mode,
        maxPowerW = CouiGaugePowerPolicy.clampMaxPowerW(savedMaxPower),
        boostStyle = savedBoostStyle,
        boostThresholdW = CouiGaugePowerPolicy.clampMaxPowerW(savedBoostThreshold),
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
            if (key == null || key == CouiGaugePowerPolicy.KEY_POWER_FORMULA || key == CouiGaugePowerPolicy.KEY_MAX_POWER_W || key == CouiGaugePowerPolicy.KEY_BOOST_STYLE || key == CouiGaugePowerPolicy.KEY_BOOST_THRESHOLD_W || key == CouiGaugePowerPolicy.KEY_GPS_ABOVE_45 || key == CouiGaugePowerPolicy.KEY_GPS_MODE) {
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

@Composable
fun CouiGaugeSettingsPage(
    onBack: () -> Unit,
    onOpenExternalDevices: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val store = remember(context) {
        context.getSharedPreferences(CouiGaugePowerPolicy.PREFERENCES_NAME, Context.MODE_PRIVATE)
    }
    val preferences by rememberGaugePreferences()
    var showFormulaDialog by rememberSaveable { mutableStateOf(false) }
    var draftFormula by rememberSaveable { mutableStateOf("") }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    var awaitingGpsPermission by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (awaitingGpsPermission) {
            awaitingGpsPermission = false
            val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true
            permissionDenied = !granted
            store.edit().putBoolean(CouiGaugePowerPolicy.KEY_GPS_ABOVE_45, granted).apply()
        }
    }
    val dismissFormula: () -> Unit = { showFormulaDialog = false }
    val handleBack: () -> Unit = { if (showFormulaDialog) dismissFormula() else onBack() }
    BackHandler(onBack = handleBack)
    CouiPage(
        title = stringResource(R.string.cgs_title),
        modifier = modifier,
        onBack = handleBack,
        wide = isWideWindow(),
        overlays = {
            val validDraft = remember(draftFormula) { CouiGaugePowerPolicy.isValidFormula(draftFormula) }
            val summary = buildString {
                if (!validDraft) appendLine(stringResource(R.string.cgs_formula_error))
                appendLine(stringResource(R.string.cgs_formula_summary))
                append(stringResource(R.string.cgs_current_summary))
            }
            val blur = panelBlur(MaterialBlurDefaults::dialog)
            CouiOverlayLifetime {
                OverlayInputDialog(
                    show = showFormulaDialog,
                    value = draftFormula,
                    onValueChange = { draftFormula = it },
                    title = stringResource(R.string.cgs_power_formula),
                    summary = summary,
                    label = CouiGaugePowerPolicy.DEFAULT_POWER_FORMULA,
                    maxCount = CouiGaugePowerPolicy.MAX_FORMULA_LENGTH,
                    negative = DialogButtonBarAction(text = stringResource(R.string.cgs_formula_cancel), onClick = dismissFormula),
                    positive = DialogButtonBarAction(text = stringResource(R.string.cgs_formula_save), enabled = validDraft) {
                        val formula = draftFormula
                        if (showFormulaDialog && CouiGaugePowerPolicy.isValidFormula(formula)) {
                            store.edit().putString(CouiGaugePowerPolicy.KEY_POWER_FORMULA, formula).apply()
                            dismissFormula()
                        }
                    },
                    onDismissRequest = dismissFormula,
                    backgroundModifier = blur?.backgroundModifier ?: Modifier,
                    backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                    materialStroke = blur != null,
                )
            }
        },
    ) {
        item(key = "gauge_speed") {
            PreferenceCategory(title = stringResource(R.string.cgs_speed_category))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        SwitchPreference(
                            title = stringResource(R.string.cgs_gps_above_45),
                            summary = stringResource(R.string.cgs_gps_summary),
                            checked = preferences.useGpsAbove45,
                            onCheckedChange = { checked ->
                                permissionDenied = false
                                if (!checked || ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                                    awaitingGpsPermission = false
                                    store.edit().putBoolean(CouiGaugePowerPolicy.KEY_GPS_ABOVE_45, checked).apply()
                                } else {
                                    awaitingGpsPermission = true
                                    permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                                }
                            },
                        )
                    }
                    if (permissionDenied) item { BasicComponent(summary = stringResource(R.string.cgs_gps_permission_denied)) }
                }
            }
        }
        item(key = "gauge_power") {
            PreferenceCategory(title = stringResource(R.string.cgs_power_category))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        ArrowPreference(
                            title = stringResource(R.string.cgs_power_formula),
                            onClick = {
                                draftFormula = preferences.powerFormula
                                showFormulaDialog = true
                            },
                        )
                    }
                }
            }
        }
        item(key = "gauge_external") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        ArrowPreference(
                            title = stringResource(R.string.cgs_external_devices),
                            summary = stringResource(R.string.cgs_external_summary),
                            onClick = onOpenExternalDevices,
                        )
                    }
                }
            }
        }
    }
}
