package io.github.lswlc33.zeehowebnext

import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehowebnext.cast.ZeehoCastShell
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.DatePicker
import io.github.suqi8.coui.kmp.basic.DateValue
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.text.NumberFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

private data class FeatureField(val title: Int, val keys: List<String>, val unit: Int = 0)
private data class FeatureSetting(
    val key: String,
    val command: String,
    val title: Int,
    val first: String = "0",
    val second: String = "1",
    val firstLabel: Int = R.string.cf_off,
    val secondLabel: Int = R.string.cf_on,
)
private data class SettingChange(
    val setting: FeatureSetting,
    val before: String,
    val after: String,
    val identity: List<String>,
)
private data class FeatureRead(val id: String, val values: Map<String, String> = emptyMap())

private val featureSettings = listOf(
    FeatureSetting("automaticShutdown", "32", R.string.cf_automatic_shutdown),
    FeatureSetting("automaticParking", "51", R.string.cf_automatic_parking),
    FeatureSetting("precisionEndurance", "55", R.string.cf_precision_range),
    FeatureSetting("extendedRange", "72", R.string.cf_extended_range),
    FeatureSetting("comeHomeWithYou", "56", R.string.cf_come_home),
    FeatureSetting("emergencyBrakeFlash", "107", R.string.cf_brake_flash),
    FeatureSetting("mileageUnit", "2", R.string.cf_mileage_unit, "1", "2", R.string.cf_metric, R.string.cf_imperial),
    FeatureSetting("temperatureUnit", "3", R.string.cf_temperature_unit, "1", "2", R.string.cf_celsius, R.string.cf_fahrenheit),
    FeatureSetting("timeFormat", "5", R.string.cf_time_format, "1", "2", R.string.cf_12hour, R.string.cf_24hour),
)

/** 数据写入与设备副作用只在确认后执行；展示与请求均绑定打开页面时的账号和车辆。 */
@Composable
fun CouiFeaturePage(
    id: String,
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    val identity = featureIdentity(state)
    val scope = rememberCoroutineScope()
    var results by remember(id, identity) { mutableStateOf<Map<String, CouiReply>>(emptyMap()) }
    var nativeData by remember(id, identity) { mutableStateOf(JSONObject()) }
    var loading by remember(id, identity) { mutableStateOf(id == "ota") }
    var writing by remember(id, identity) { mutableStateOf(false) }
    var feedback by remember(id, identity) { mutableIntStateOf(0) }
    var failure by remember(id, identity) { mutableStateOf("") }
    // 写入结论同时浮出提示，避免长列表底部操作后看不到顶部状态。
    LaunchedEffect(feedback, writing) {
        if (id != "ota" && feedback != 0 && !writing) {
            android.widget.Toast.makeText(context, context.getString(feedback), android.widget.Toast.LENGTH_LONG).show()
        }
    }
    var refresh by remember(id, identity) { mutableIntStateOf(0) }
    // 前台静默刷新完成后跟着重读本功能依赖的接口（不置加载态，写入中不打断）。
    LaunchedEffect(state.updatedAt) {
        if (state.updatedAt > 0 && !loading && !writing) refresh++
    }
    var page by rememberSaveable(id, identity) { mutableIntStateOf(1) }
    var date by rememberSaveable(id, identity) { mutableStateOf(LocalDate.now().toString()) }
    var dateDialog by remember { mutableStateOf(false) }
    var dateDraft by remember { mutableStateOf(LocalDate.now().toDateValue()) }
    var pending by remember(id, identity) { mutableStateOf<SettingChange?>(null) }
    var confirmAction by remember(id, identity) { mutableStateOf("") }
    var wallpaperId by rememberSaveable(id, identity) { mutableStateOf("") }
    val feature = CouiFeatureCatalog.find(id)
    val title = stringResource(feature?.title ?: R.string.cf_settings)
    val selectedDate = runCatching { LocalDate.parse(date) }.getOrDefault(LocalDate.now())
    val reads = featureReads(id, selectedDate, page, wallpaperId)
    val busy = loading || writing

    LaunchedEffect(id, identity, date, page, wallpaperId, refresh) {
        loading = true
        failure = ""
        try {
            val loaded = linkedMapOf<String, CouiReply>()
            for (read in reads) {
                val reply = repository.call(read.id, read.values)
                if (featureIdentity(repository.state.value) != identity) return@LaunchedEffect
                loaded[read.id] = reply
            }
            val local = withContext(Dispatchers.IO) { featureNativeData(context, id) }
            if (featureIdentity(repository.state.value) != identity) return@LaunchedEffect
            results = loaded
            nativeData = local
            loaded.values.firstOrNull { !it.ok }?.let { reply ->
                failure = reply.message.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.cf_request_failed, reply.code.ifBlank { reply.http.toString() })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            feedback = R.string.cf_read_failed
        } finally {
            loading = false
        }
    }

    fun startNative(action: String) {
        scope.launch {
            writing = true
            feedback = 0
            try {
                if (featureIdentity(repository.state.value) != identity) {
                    feedback = R.string.cf_stale
                    return@launch
                }
                when (action) {
                    "keys" -> {
                        val session = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
                        if (session.vin != state.selectedVin || !session.vehicleReady()
                            || session.accountId != state.currentAccountId) {
                            feedback = R.string.cf_native_failed
                            return@launch
                        }
                        context.startActivity(Intent(context, InductiveKeyActivity::class.java)
                            .putExtra(InductiveKeyActivity.EXTRA_VIN, session.vin)
                            .putExtra(InductiveKeyActivity.EXTRA_EPOCH, session.epoch)
                            .putExtra(InductiveKeyActivity.EXTRA_FRAME, session.vehicleEpoch))
                    }
                    "diagnostics" -> context.startActivity(Intent(context, InductiveDiagnosticsActivity::class.java))
                    "app_settings" -> context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${context.packageName}")))
                    "battery_settings" -> context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    "widget" -> {
                        val manager = AppWidgetManager.getInstance(context)
                        if (manager.isRequestPinAppWidgetSupported) {
                            val accepted = manager.requestPinAppWidget(ComponentName(context, Widget2x2::class.java), null, null)
                            feedback = if (accepted) R.string.cf_widget_request_sent else R.string.cf_widget_unsupported
                        } else feedback = R.string.cf_widget_unsupported
                    }
                    "wallpaper" -> {
                        val detail = results["wallpaper_detail"]?.takeIf { it.ok }?.obj() ?: JSONObject()
                        val session = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
                        if (session.vin != state.selectedVin || !session.vehicleReady()
                            || session.accountId != state.currentAccountId) {
                            feedback = R.string.cf_native_failed
                            return@launch
                        }
                        val spec = runCatching { WallpaperActivity.Spec.parse(detail.toString()) }.getOrNull()
                        if (spec == null) {
                            feedback = R.string.cf_wallpaper_metadata_missing
                            return@launch
                        }
                        val intent = WallpaperActivity.entryIntent(context, session, spec)
                        try { context.startActivity(intent) }
                        catch (failed: RuntimeException) { WallpaperActivity.discardEntry(intent); throw failed }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback = R.string.cf_native_failed
            } finally {
                writing = false
            }
        }
    }

    // 下拉刷新令牌：isRefreshing 一定能翻转，不会把页面卡在 Refreshing。
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(loading || writing) { refresh++ }

    CouiPage(
        title = title,
        onBack = onBack,
        modifier = modifier,
        // 功能详情页也支持下拉刷新（重读该功能依赖的接口）。写入中不放开。
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
        overlays = {
            val change = pending
            CouiOverlayDialog(
                show = change != null,
                title = stringResource(R.string.cf_confirm_setting),
                summary = change?.let {
                    stringResource(R.string.cf_confirm_setting_body,
                        state.vehicle?.name?.ifBlank { state.selectedVin } ?: state.selectedVin,
                        stringResource(it.setting.title),
                        stringResource(it.setting.label(it.before)),
                        stringResource(it.setting.label(it.after)))
                },
                onDismissRequest = { if (!writing) pending = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cf_cancel), enabled = !writing) { pending = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cf_confirm), enabled = change != null && !busy) {
                        val frozen = pending ?: return@DialogButtonBarAction
                        pending = null
                        scope.launch {
                            writing = true
                            feedback = 0
                            try {
                                if (featureIdentity(repository.state.value) != frozen.identity) {
                                    feedback = R.string.cf_stale
                                    return@launch
                                }
                                // 再读一次，避免确认期间服务端状态变化后反向覆盖用户的另一处操作。
                                val before = repository.call("vehicle_set_info")
                                if (featureIdentity(repository.state.value) != frozen.identity) {
                                    feedback = R.string.cf_stale
                                    return@launch
                                }
                                if (!before.ok) { failure = before.message; feedback = R.string.cf_read_failed; return@launch }
                                results = results + ("vehicle_set_info" to before)
                                if (featureValue(before.data, frozen.setting.key) != frozen.before) {
                                    feedback = R.string.cf_value_changed
                                    return@launch
                                }
                                val reply = repository.saveSetting(frozen.setting.command, frozen.after,
                                    isCurrent = { featureIdentity(repository.state.value) == frozen.identity })
                                if (featureIdentity(repository.state.value) != frozen.identity) {
                                    feedback = R.string.cf_stale
                                    return@launch
                                }
                                if (!reply.ok) {
                                    failure = reply.message.ifBlank { context.getString(R.string.cf_request_failed, reply.code) }
                                    return@launch
                                }
                                feedback = R.string.cf_write_unconfirmed
                                for (attempt in 0 until 3) {
                                    delay(700)
                                    val readback = repository.call("vehicle_set_info")
                                    if (featureIdentity(repository.state.value) != frozen.identity) {
                                        feedback = R.string.cf_stale
                                        break
                                    }
                                    results = results + ("vehicle_set_info" to readback)
                                    if (readback.ok && featureValue(readback.data, frozen.setting.key) == frozen.after) {
                                        feedback = R.string.cf_write_verified
                                        break
                                    }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                feedback = R.string.cf_write_unconfirmed
                            } finally { writing = false }
                        }
                    },
                )
            }
            CouiOverlayDialog(
                show = dateDialog,
                title = stringResource(R.string.cf_choose_date),
                onDismissRequest = { dateDialog = false },
                customContent = {
                    DatePicker(
                        value = dateDraft,
                        onValueChange = { dateDraft = it },
                        minDate = DateValue(2015, 1, 1),
                        maxDate = LocalDate.now().toDateValue(),
                    )
                },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cf_cancel)) { dateDialog = false },
                    positive = DialogButtonBarAction(stringResource(R.string.cf_confirm)) {
                        date = LocalDate.of(dateDraft.year, dateDraft.month, dateDraft.day).toString()
                        page = 1
                        dateDialog = false
                    },
                )
            }
            CouiOverlayDialog(
                show = confirmAction.isNotEmpty(),
                title = stringResource(when (confirmAction) {
                    "read_all" -> R.string.cf_read_all
                    "clear_all" -> R.string.cf_clear_all
                    "ota_check" -> R.string.cf_ota_check
                    else -> R.string.cf_export_logs
                }),
                summary = stringResource(when (confirmAction) {
                    "read_all" -> R.string.cf_read_all_confirm
                    "clear_all" -> R.string.cf_clear_all_confirm
                    "ota_check" -> R.string.cf_ota_check_confirm
                    else -> R.string.cf_export_logs_confirm
                }),
                onDismissRequest = { confirmAction = "" },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cf_cancel)) { confirmAction = "" },
                    positive = DialogButtonBarAction(stringResource(R.string.cf_confirm), enabled = !busy) {
                        val action = confirmAction
                        confirmAction = ""
                        scope.launch {
                            writing = true
                            feedback = 0
                            try {
                                if (featureIdentity(repository.state.value) != identity) {
                                    feedback = R.string.cf_stale
                                    return@launch
                                }
                                if (action == "read_all") {
                                    val sent = repository.call("msg_read_all")
                                    if (featureIdentity(repository.state.value) != identity) return@launch
                                    if (!sent.ok) { failure = sent.message; feedback = R.string.cf_read_failed; return@launch }
                                    val readback = repository.call("msg_unread")
                                    if (featureIdentity(repository.state.value) != identity) return@launch
                                    results = results + ("msg_unread" to readback)
                                    feedback = if (readback.ok && featureValue(readback.data, "noRead") == "0")
                                        R.string.cf_read_all_verified else R.string.cf_write_unconfirmed
                                    refresh++
                                } else if (action == "clear_all") {
                                    // 原版「一键清除」= msg_del_all；发完回读未读数确认。
                                    val sent = repository.call("msg_del_all")
                                    if (featureIdentity(repository.state.value) != identity) return@launch
                                    if (!sent.ok) { failure = sent.message; feedback = R.string.cf_read_failed; return@launch }
                                    val readback = repository.call("msg_unread")
                                    if (featureIdentity(repository.state.value) != identity) return@launch
                                    results = results + ("msg_unread" to readback)
                                    feedback = if (readback.ok && featureValue(readback.data, "noRead") == "0")
                                        R.string.cf_clear_all_verified else R.string.cf_write_unconfirmed
                                    refresh++
                                } else if (action == "ota_check") {
                                    val sent = repository.call("ota_check_version",
                                        isCurrent = { featureIdentity(repository.state.value) == identity })
                                    if (featureIdentity(repository.state.value) != identity) return@launch
                                    feedback = if (!sent.ok) R.string.cf_read_failed else when (sent.data) {
                                        true -> R.string.cif_check_has_update
                                        false -> R.string.cif_check_no_update
                                        else -> R.string.cif_check_unknown
                                    }
                                    if (sent.ok) refresh++
                                } else if (action == "logs") {
                                    val receipt = withContext(Dispatchers.IO) { AppLogExport.export(context) }
                                    feedback = if (receipt.isNullOrBlank()) R.string.cf_export_failed else R.string.cf_exported
                                }
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { feedback = R.string.cf_read_failed }
                            finally { writing = false }
                        }
                    },
                )
            }
        },
    ) {
        if (id != "ota") item(key = "status") {
            FeatureCard {
                item {
                    BasicComponent(
                        title = stringResource(if (busy) R.string.cf_refreshing else R.string.cf_refresh),
                        summary = stringResource(R.string.cf_refresh_hint),
                        enabled = !busy,
                        onClick = { refresh++ },
                    )
                }
                if (state.account == null && reads.isNotEmpty()) item { FeatureNotice(R.string.cf_need_account) }
                if (state.vehicle == null && id !in listOf("tasks", "messages") && reads.isNotEmpty()) {
                    item { FeatureNotice(R.string.cf_need_vehicle) }
                }
                if (feedback != 0) item { FeatureNotice(feedback) }
                if (failure.isNotBlank()) item { BasicComponent(title = stringResource(R.string.cf_result), summary = failure) }
            }
        }
        if (id in listOf("ride", "tasks")) item(key = "date") {
            FeatureCard {
                item {
                    BasicComponent(
                        title = stringResource(R.string.cf_date),
                        summary = date,
                        enabled = !busy,
                        onClick = { dateDraft = selectedDate.toDateValue(); dateDialog = true },
                    )
                }
                item { FeatureNotice(R.string.cf_date_hint) }
            }
        }
        when (id) {
            "battery", "charge" -> {
                item(key = "battery") {
                    PreferenceCategory(title = stringResource(R.string.cf_recent))
                    FeatureFields(results["battery_info"]?.data, batteryFields)
                }
                if (id == "charge") {
                    item(key = "charge_state") {
                        val charge = featureValue(results["vehicle_home"]?.data, "chargeState")
                        FeatureCard {
                            item {
                                BasicComponent(title = stringResource(R.string.cf_charge_state), summary = stringResource(
                                    when (charge) { "1" -> R.string.cf_charging; "0" -> R.string.cf_not_charging; else -> R.string.cf_unknown }))
                            }
                        }
                    }
                    item(key = "charge_history") {
                        PreferenceCategory(title = stringResource(R.string.cf_history))
                        FeatureRecords(nativeData, emptyList())
                    }
                }
            }
            "tire" -> {
                item(key = "tire_current") {
                    PreferenceCategory(title = stringResource(R.string.cf_recent))
                    FeatureRecords(results["tire_monitor"]?.data, tireFields, wheelNames = true)
                }
                item(key = "tire_history") {
                    PreferenceCategory(title = stringResource(R.string.cf_history))
                    FeatureRecords(results["tire_stats_24h"]?.data, tireFields, wheelNames = true)
                }
            }
            "ride" -> {
                item(key = "ride_month") {
                    PreferenceCategory(title = stringResource(R.string.cf_monthly))
                    FeatureFields(results["ride_month"]?.data, rideFields)
                }
                item(key = "rides") {
                    PreferenceCategory(title = stringResource(R.string.cf_records))
                    FeatureRecords(results["ride_track"]?.data, rideFields)
                }
            }
            "messages" -> {
                item(key = "messages_actions") {
                    FeatureCard {
                        item { BasicComponent(title = stringResource(R.string.cf_unread,
                            featureValue(results["msg_unread"]?.data, "noRead").ifBlank { stringResource(R.string.cf_not_available) })) }
                        item { BasicComponent(title = stringResource(R.string.cf_read_all), enabled = !busy && state.account != null,
                            onClick = { confirmAction = "read_all" }) }
                    }
                }
                item(key = "messages_list") { FeatureRecords(results["msg_list"]?.data, commonFields) }
            }
            "tasks" -> {
                item(key = "tasks_notice") {
                    FeatureCard {
                        item { FeatureNotice(R.string.cf_tasks_readonly) }
                        item { BasicComponent(title = stringResource(if (featureValue(results["signin_count"]?.data, "signStatus") == "1")
                            R.string.cf_signed_today else R.string.cf_not_signed_today)) }
                    }
                }
                item(key = "tasks_list") { FeatureRecords(results["integral_tasks"]?.data, commonFields, tasks = true) }
                item(key = "signin_list") {
                    PreferenceCategory(title = stringResource(R.string.cf_history))
                    FeatureRecords(results["signin_info"]?.data, commonFields)
                }
            }
            "settings", "vehicle_props" -> {
                if (id == "vehicle_props") {
                    // 原版车辆属性页：四个部件版本 tile（BMS/ECU/HMI/OTA）+ 车型 + VIN + 云盒版本 + 激活日期。
                    // 之前这里是通用字段平铺，没有部件 tile。
                    item(key = "props") {
                        val home = state.obj("vehicle_home")
                        // 真实来源是 iotProperties 数组：identify 以 _Firmware 结尾的项才是部件版本
                        // （原版 model.js:641-643 就是这么筛的）。vehicle_home 没有 firmware[] 字段，
                        // 之前按那个名字取，四格永远是「—」。
                        val iot = home.optJSONArray("iotProperties")?.couiObjects().orEmpty()
                        fun fw(key: String) = iot.firstOrNull { it.optString("identify") == key }
                            ?.optString("value").orEmpty()
                        FeatureCard {
                            item { CouiPropertyValueRow(stringResource(R.string.vp_meter), fw("BMS_Firmware")) }
                            item { CouiPropertyValueRow(stringResource(R.string.vp_ecu), fw("ECU_Firmware")) }
                            item { CouiPropertyValueRow(stringResource(R.string.vp_hmi), fw("HMI_Firmware")) }
                            item { CouiPropertyValueRow(stringResource(R.string.vp_ota_version), home.optString("otaVersion")) }
                            item { CouiPropertyValueRow(stringResource(R.string.vp_model),
                                home.optString("vehicleType").ifBlank { home.optString("type") }.ifBlank { home.optString("typeName") }) }
                            item { CouiPropertyValueRow(stringResource(R.string.coui_vin), state.selectedVin, showBelow = true) }
                            item { CouiPropertyValueRow(stringResource(R.string.vp_cloud_box), fw("TBOX_Firmware")) }
                            item { CouiPropertyValueRow(stringResource(R.string.vp_activated), home.optString("activationDate")) }
                        }
                    }
                    item(key = "capabilities") {
                        PreferenceCategory(title = stringResource(R.string.cf_capabilities))
                        FeatureRecords(results["vehicle_set_items"]?.data, commonFields)
                    }
                }
                item(key = "settings") {
                    PreferenceCategory(title = stringResource(R.string.cf_server_values))
                    FeatureCard {
                        item { FeatureNotice(R.string.cf_setting_hint) }
                        val data = results["vehicle_set_info"]?.takeIf { it.ok }?.data
                        val available = featureSettings.filter { featureValue(data, it.key) in listOf(it.first, it.second) }
                        if (available.isEmpty()) item { FeatureNotice(R.string.cf_no_generic_data) }
                        available.forEach { setting ->
                            item(key = setting.key) {
                                val value = featureValue(data, setting.key)
                                val next = if (value == setting.first) setting.second else setting.first
                                BasicComponent(
                                    title = stringResource(setting.title),
                                    summary = stringResource(R.string.cf_current_value, stringResource(setting.label(value)), stringResource(setting.label(next))),
                                    enabled = !busy,
                                    onClick = { pending = SettingChange(setting, value, next, identity) },
                                )
                            }
                        }
                    }
                }
            }
            "ota" -> {
                val unavailable = when {
                    state.account == null -> R.string.cf_need_account
                    state.vehicle == null -> R.string.cf_need_vehicle
                    else -> null
                }
                if (unavailable == null) item(key = "ota_info") {
                    CouiInstrumentFirmwareInfo(reply = results["ota_info"], loading = loading)
                } else item(key = "ota_unavailable") {
                    FeatureCard { item { FeatureNotice(unavailable) } }
                }
                item(key = "ota_check") {
                    Button(
                        onClick = { confirmAction = "ota_check" },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                        enabled = !busy && unavailable == null,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        materialBackdrop = false,
                    ) { Text(stringResource(if (writing) R.string.cif_checking else R.string.cf_ota_check)) }
                }
                if (feedback != 0) item(key = "ota_feedback") {
                    FeatureCard { item { FeatureNotice(feedback) } }
                }
                if (unavailable == null) item(key = "ota_records") {
                    val reply = results["ota_records"]
                    CouiInstrumentFirmwareRecords(reply = reply, loading = loading,
                        rows = featureRecords(reply?.takeIf { it.ok }?.data).take(50))
                }
            }
            "wallpapers" -> {
                item(key = "wallpapers_notice") { FeatureCard { item { FeatureNotice(R.string.cf_wallpaper_hint) } } }
                item(key = "wallpapers_list") {
                    FeatureRecords(results["wallpaper_page"]?.data, commonFields, onRecord = { record ->
                        val found = featureValue(record, "id", "wallpaperId")
                        if (found.isNotBlank()) wallpaperId = found
                    })
                }
                if (wallpaperId.isNotBlank()) item(key = "wallpaper_detail") {
                    PreferenceCategory(title = stringResource(R.string.cf_details))
                    FeatureFields(results["wallpaper_detail"]?.data, commonFields)
                    FeatureCard {
                        item { ArrowPreference(title = stringResource(R.string.cf_open_wallpaper), enabled = !busy && results["wallpaper_detail"]?.ok == true,
                            onClick = { startNative("wallpaper") }) }
                    }
                }
            }
            "audio" -> {
                item(key = "audio_notice") { FeatureCard { item { FeatureNotice(R.string.cf_audio_readonly) } } }
                item(key = "audio_volume") { FeatureFields(results["vehicle_set_info"]?.data,
                    listOf(FeatureField(R.string.cf_volume, listOf("soundSize")))) }
                item(key = "audio_list") { FeatureRecords(results["custom_audio_list"]?.data, commonFields) }
            }
            "services" -> {
                // 原版 svipSheet：到期时间/剩余天数/激活日期/车辆/原始状态位，
                // 并明确「只看到期时间，不拿 serviceRechargeStatus 当布尔」。
                item(key = "services") {
                    val root = results["service_recharge"]?.data as? JSONObject
                    val rows = root?.optJSONArray("serviceRechargeVehicleList")?.couiObjects().orEmpty()
                    val current = rows.firstOrNull { it.optString("vinNo") == state.selectedVin } ?: rows.firstOrNull()
                    if (current == null) {
                        FeatureCard { item { BasicComponent(summary = stringResource(R.string.sv_no_service)) } }
                    } else {
                        FeatureCard {
                            item { BasicComponent(title = stringResource(R.string.sv_vehicle),
                                summary = current.optString("vehicleName").ifBlank { state.vehicle?.name.orEmpty() }) }
                            item { BasicComponent(title = stringResource(R.string.sv_end_date),
                                summary = current.optString("rechargeEndDate").ifBlank { "—" }) }
                            item { BasicComponent(title = stringResource(R.string.sv_days_left),
                                summary = current.opt("lastUseDate")?.toString().orEmpty().ifBlank { "—" }) }
                            item { BasicComponent(title = stringResource(R.string.sv_activate_date),
                                summary = current.optString("activationDate").ifBlank { "—" }) }
                            item { BasicComponent(title = stringResource(R.string.sv_raw_status),
                                summary = current.optString("serviceRechargeStatus").ifBlank { "—" }) }
                            item { BasicComponent(summary = stringResource(R.string.sv_status_note)) }
                        }
                    }
                }
            }
            "inductive" -> {
                // 原版 inductive 页有两个模式：配对（感应解锁 2.0）与孪生仪表。这里补上双入口
                // 与配对状态摘要；完整蓝牙配对流程走原生 InductiveKeyActivity（已在跑）。
                item(key = "inductive") {
                    FeatureCard {
                        item { BasicComponent(title = stringResource(R.string.ind_pair_mode),
                            summary = stringResource(R.string.ind_pair_hint),
                            enabled = !busy && state.vehicle != null, onClick = { startNative("keys") }) }
                        item { BasicComponent(title = stringResource(R.string.ind_twin_mode),
                            summary = stringResource(R.string.ind_twin_hint),
                            enabled = !busy && state.vehicle != null, onClick = { startNative("keys") }) }
                        item { BasicComponent(title = stringResource(R.string.cf_open_inductive_diagnostics),
                            enabled = !busy, onClick = { startNative("diagnostics") }) }
                        item { BasicComponent(summary = stringResource(R.string.ind_note)) }
                    }
                }
            }
            "logs" -> item(key = "logs") {
                FeatureCard { item { BasicComponent(title = stringResource(R.string.cf_export_logs), enabled = !busy, onClick = { confirmAction = "logs" }) } }
            }
            "cache" -> item(key = "cache") {
                FeatureCard {
                    item { BasicComponent(title = stringResource(R.string.cf_cache_size), summary = featureBytes(context, nativeData.optLong("bytes"))) }
                    item { FeatureNotice(R.string.cf_cache_notice) }
                    item { ArrowPreference(title = stringResource(R.string.cf_open_app_settings), onClick = { startNative("app_settings") }) }
                }
            }
            "background" -> item(key = "background") {
                FeatureCard {
                    item { FeatureNotice(R.string.cf_background_notice) }
                    item { BasicComponent(title = stringResource(R.string.cf_battery_optimization), summary = stringResource(if (nativeData.optBoolean("battery")) R.string.cf_on else R.string.cf_off)) }
                    item { BasicComponent(title = stringResource(R.string.cf_notifications), summary = stringResource(if (nativeData.optBoolean("notifications")) R.string.cf_on else R.string.cf_off)) }
                    item { ArrowPreference(title = stringResource(R.string.cf_open_battery_settings), onClick = { startNative("battery_settings") }) }
                    item { ArrowPreference(title = stringResource(R.string.cf_open_app_settings), onClick = { startNative("app_settings") }) }
                }
            }
            "widgets" -> item(key = "widgets") {
                FeatureCard {
                    item { BasicComponent(title = stringResource(R.string.cf_widgets_count, nativeData.optInt("widgets"))) }
                    item { FeatureNotice(R.string.cf_widget_notice) }
                    item { BasicComponent(title = stringResource(R.string.cf_add_widget), enabled = !busy && state.vehicle != null, onClick = { startNative("widget") }) }
                }
            }
            "cast" -> item(key = "cast") {
                FeatureCard {
                    item { FeatureNotice(R.string.cf_cast_notice) }
                    item { BasicComponent(title = stringResource(R.string.cf_cast_permission), summary = stringResource(if (nativeData.optBoolean("permissions")) R.string.cf_on else R.string.cf_off)) }
                    item { ArrowPreference(title = stringResource(R.string.cf_open_app_settings), onClick = { startNative("app_settings") }) }
                }
            }
            else -> item(key = "unsupported") { FeatureCard { item { FeatureNotice(R.string.cf_no_generic_data) } } }
        }
        if (id in listOf("messages", "wallpapers", "ride")) item(key = "pagination") {
            FeatureCard {
                item { BasicComponent(title = stringResource(R.string.cf_page, page)) }
                item { BasicComponent(title = stringResource(R.string.cf_previous), enabled = page > 1 && !busy, onClick = { page-- }) }
                item { BasicComponent(title = stringResource(R.string.cf_next), enabled = !busy && featureRecords(results[
                    when (id) { "messages" -> "msg_list"; "wallpapers" -> "wallpaper_page"; else -> "ride_track" }]?.data).size >= 20,
                    onClick = { page++ }) }
            }
        }
    }
}

@Composable
private fun FeatureCard(content: io.github.suqi8.coui.kmp.basic.CardListGroupScope.() -> Unit) {
    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup(content = content) }
}

@Composable
private fun FeatureNotice(text: Int) { BasicComponent(summary = stringResource(text)) }

/** 短值用 COUI 行尾；窄窗口、大字体及长值仍显示完整的可换行正文。 */
@Composable
internal fun CouiPropertyValueRow(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    showBelow: Boolean = false,
    startAction: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val text = value.ifBlank { stringResource(R.string.cf_not_available) }
    val style = COUITheme.textStyles.bodyS
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = with(LocalDensity.current) { (maxWidth * 0.43f).roundToPx().coerceAtLeast(0) }
        val inTail = !showBelow && '\n' !in text && !measurer.measure(
            text = text, style = style, maxLines = 1, softWrap = false, constraints = Constraints(maxWidth = width),
        ).hasVisualOverflow
        BasicComponent(
            title = title,
            summary = text.takeUnless { inTail },
            startAction = startAction,
            endActions = if (inTail) { { CouiTrailingValue(text) } } else null,
            onClick = onClick,
        )
    }
}

@Composable
private fun FeatureFields(data: Any?, fields: List<FeatureField>) {
    val context = LocalContext.current
    FeatureCard {
        val present = fields.filter { featureValue(data, *it.keys.toTypedArray()).isNotBlank() }
        if (present.isEmpty()) item { FeatureNotice(R.string.cf_no_generic_data) }
        present.forEach { field ->
            item(key = field.title) {
                BasicComponent(title = stringResource(field.title), summary = featureFormat(context, field, featureValue(data, *field.keys.toTypedArray())))
            }
        }
    }
}

@Composable
private fun FeatureRecords(
    data: Any?,
    fields: List<FeatureField>,
    wheelNames: Boolean = false,
    tasks: Boolean = false,
    onRecord: ((JSONObject) -> Unit)? = null,
) {
    val context = LocalContext.current
    val records = featureRecords(data).take(50)
    FeatureCard {
        if (records.isEmpty()) item { BasicComponent(title = stringResource(R.string.cf_empty), summary = stringResource(R.string.cf_empty_hint)) }
        records.forEachIndexed { index, row ->
            item(key = index) {
                val name = if (wheelNames) when (featureValue(row, "position", "tirePosition")) {
                    "1" -> stringResource(R.string.cf_front)
                    "2" -> stringResource(R.string.cf_rear)
                    else -> stringResource(R.string.cf_record, index + 1)
                } else featureValue(row, "name", "title", "messageTitle", "wallpaperName", "audioName", "serviceName", "taskName", "startAddr")
                    .ifBlank { stringResource(R.string.cf_record, index + 1) }
                val lines = mutableListOf<String>()
                featureValue(row, "content", "messageContent", "remarks", "description", "endAddr").takeIf { it.isNotBlank() }?.let { lines += it.take(600) }
                fields.forEach { field ->
                    val value = featureValue(row, *field.keys.toTypedArray())
                    if (value.isNotBlank()) lines += context.getString(field.title) + ": " + featureFormat(context, field, value)
                }
                if (tasks) {
                    val complete = featureValue(row, "completeFlag")
                    lines += context.getString(if (complete == "1") R.string.cf_complete else R.string.cf_incomplete)
                }
                BasicComponent(title = name, summary = lines.distinct().joinToString("\n").ifBlank { context.getString(R.string.cf_not_available) },
                    onClick = onRecord?.let { callback -> { callback(row) } })
            }
        }
    }
}

private fun FeatureSetting.label(value: String): Int = if (value == first) firstLabel else secondLabel
private fun LocalDate.toDateValue() = DateValue(year, monthValue, dayOfMonth)

private fun featureIdentity(state: CouiState): List<String> {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    return listOf(state.accountEpoch.toString(), state.vehicleEpoch.toString(), state.demo.toString(),
        state.currentAccountId, state.account?.token.orEmpty(), state.account?.userid.orEmpty(),
        state.selectedVin, state.vehicle?.ownerAccountId.orEmpty(), owner?.token.orEmpty(), owner?.userid.orEmpty())
}

private fun featureReads(id: String, date: LocalDate, page: Int, wallpaperId: String): List<FeatureRead> {
    val dates = mapOf("date_dash" to date.toString(), "month_dash" to date.toString().take(7),
        "month_dot" to date.toString().take(7).replace('-', '.'))
    return when (id) {
        "battery", "charge" -> listOf(FeatureRead("battery_info"), FeatureRead("vehicle_home"))
        "tire" -> listOf(FeatureRead("tire_monitor"), FeatureRead("tire_stats_24h"))
        "ride" -> listOf(FeatureRead("ride_month", dates), FeatureRead("ride_track", dates + ("page" to page.toString())))
        "messages" -> listOf(FeatureRead("msg_list", mapOf("page" to page.toString(), "pageSize" to "20")), FeatureRead("msg_unread"))
        "tasks" -> listOf(FeatureRead("integral_tasks"), FeatureRead("signin_count"), FeatureRead("signin_info", dates))
        "settings" -> listOf(FeatureRead("vehicle_set_info"))
        "vehicle_props" -> listOf(FeatureRead("vehicle_props"), FeatureRead("vehicle_set_items"), FeatureRead("vehicle_set_info"))
        "ota" -> listOf(FeatureRead("ota_info"), FeatureRead("ota_records"))
        "wallpapers" -> listOf(FeatureRead("wallpaper_page", mapOf("pageNum" to page.toString(), "pageSize" to "20"))) +
            if (wallpaperId.isBlank()) emptyList() else listOf(FeatureRead("wallpaper_detail", mapOf("wallpaperId" to wallpaperId)))
        "audio" -> listOf(FeatureRead("custom_audio_list"), FeatureRead("vehicle_set_info"))
        "services" -> listOf(FeatureRead("service_recharge"))
        else -> emptyList()
    }
}

private fun featureValue(data: Any?, vararg keys: String): String {
    fun find(value: Any?, depth: Int): String {
        if (depth > 5) return ""
        if (value is JSONObject) {
            for (key in keys) {
                val found = value.opt(key)
                if (found != null && found != JSONObject.NULL && found !is JSONObject && found !is JSONArray
                    && found.toString().isNotBlank() && found.toString() != "null") return found.toString()
            }
            val iterator = value.keys()
            while (iterator.hasNext()) {
                val child = value.opt(iterator.next())
                if (child is JSONObject) find(child, depth + 1).takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return ""
    }
    return find(data, 0)
}

private fun featureRecords(data: Any?): List<JSONObject> {
    fun records(value: Any?, depth: Int): List<JSONObject> {
        if (depth > 5) return emptyList()
        if (value is JSONArray) return (0 until value.length()).mapNotNull { value.optJSONObject(it) }
        if (value is JSONObject) {
            // 优先选业务列表，避免误把计数、分页或身份对象当作一条记录。
            for (key in listOf("historyList", "records", "list", "rows", "data", "items", "messageList", "taskList", "tireList", "vehicleTireMonitoringList", "result", "signList")) {
                val child = value.opt(key)
                if (child is JSONArray) return records(child, depth + 1)
                if (child is JSONObject) records(child, depth + 1).takeIf { it.isNotEmpty() }?.let { return it }
            }
            val iterator = value.keys()
            while (iterator.hasNext()) {
                val child = value.opt(iterator.next())
                if (child is JSONArray || child is JSONObject) records(child, depth + 1).takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        return emptyList()
    }
    val list = records(data, 0)
    return if (list.isEmpty() && data is JSONObject && featureValue(data, "name", "title", "serviceName", "tirePressure").isNotBlank()) listOf(data) else list
}

private fun featureFormat(context: Context, field: FeatureField, raw: String): String {
    if (field.title in listOf(R.string.cf_sample_time, R.string.cf_start, R.string.cf_end, R.string.cf_expiry)) {
        val numeric = raw.toLongOrNull()
        if (numeric != null && numeric >= 1_000_000_000L) {
            val at = if (numeric < 100_000_000_000L) numeric * 1000 else numeric
            return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))
        }
        return raw
    }
    val number = raw.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return raw
    val format = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }
    val text = format.format(number)
    if (field.unit == -1) return context.getString(R.string.cf_percent, text)
    return if (field.unit != 0) context.getString(R.string.cf_number_unit, text, context.getString(field.unit)) else text
}

private fun featureBytes(context: Context, bytes: Long): String {
    var value = bytes.coerceAtLeast(0).toDouble()
    val units = listOf(R.string.cf_unit_bytes, R.string.cf_unit_kib, R.string.cf_unit_mib, R.string.cf_unit_gib)
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) { value /= 1024; unit++ }
    return context.getString(R.string.cf_number_unit, NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(value), context.getString(units[unit]))
}

private fun featureNativeData(context: Context, id: String): JSONObject = when (id) {
    "charge" -> runCatching { JSONObject(ChargeLog.historySnapshot(context, NativeStore.snapshot(context))) }.getOrDefault(JSONObject())
    "cache" -> {
        val bytes = listOfNotNull(context.cacheDir, context.externalCacheDir).sumOf { root ->
            root.walkTopDown().maxDepth(10).take(10000).filter { it.isFile }.sumOf { it.length() }
        }
        JSONObject().put("bytes", bytes)
    }
    "background" -> JSONObject()
        .put("battery", context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true)
        .put("notifications", context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true)
    "widgets" -> {
        val manager = AppWidgetManager.getInstance(context)
        val count = listOf(Widget1x1::class.java, Widget2x2::class.java, Widget4x2::class.java, Widget4x4::class.java)
            .sumOf { manager.getAppWidgetIds(ComponentName(context, it)).size }
        JSONObject().put("widgets", count)
    }
    "cast" -> JSONObject().put("permissions", ZeehoCastShell.castPermissions().all {
        context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
    })
    else -> JSONObject()
}

private val batteryFields = listOf(
    FeatureField(R.string.cf_soc, listOf("bmssoc", "soc"), -1),
    FeatureField(R.string.cf_voltage, listOf("voltage", "bmsVoltage"), R.string.cf_unit_volts),
    FeatureField(R.string.cf_current, listOf("current"), R.string.cf_unit_amps),
    FeatureField(R.string.cf_power, listOf("power"), R.string.cf_unit_watts),
    FeatureField(R.string.cf_temperature, listOf("batteryTemp"), R.string.cf_unit_celsius),
    FeatureField(R.string.cf_soh, listOf("soh"), -1),
    FeatureField(R.string.cf_range, listOf("remainingMileage", "remainingMile", "remainingRange"), R.string.cf_unit_km),
    FeatureField(R.string.cf_charge_count, listOf("chargeCount", "chargingCount")),
    FeatureField(R.string.cf_full_charge_time, listOf("fullChargeTime"), R.string.cf_unit_minutes),
    FeatureField(R.string.cf_sample_time, listOf("reportTime", "updateTime")),
)
private val tireFields = listOf(
    FeatureField(R.string.cf_tire_pressure, listOf("tirePressure", "pressure", "displayedValue"), R.string.cf_unit_bar),
    FeatureField(R.string.cf_temperature, listOf("tireTemp", "temperature"), R.string.cf_unit_celsius),
    FeatureField(R.string.cf_sample_time, listOf("reportTime", "time", "updateTime")),
)
private val rideFields = listOf(
    FeatureField(R.string.cf_distance, listOf("rideMileage", "mileage", "distance"), R.string.cf_unit_km),
    FeatureField(R.string.cf_total_mileage, listOf("rideMileageTotal", "totalRideMileage", "totalRideMile"), R.string.cf_unit_km),
    FeatureField(R.string.cf_duration, listOf("rideTime", "duration")),
    FeatureField(R.string.cf_speed, listOf("avgSpeed", "averageSpeed"), R.string.cf_unit_kmh),
    FeatureField(R.string.cf_start, listOf("startDateTime", "startTime")),
    FeatureField(R.string.cf_end, listOf("endDateTime", "endTime")),
)
private val commonFields = listOf(
    FeatureField(R.string.cf_sample_time, listOf("createDate", "createTime", "reportTime", "date", "time")),
    FeatureField(R.string.cf_version, listOf("versionName", "targetVersion", "version", "softwareVersion")),
    FeatureField(R.string.cf_status, listOf("statusName", "status", "state")),
    FeatureField(R.string.cf_points, listOf("integralNumber", "totalIntegral", "integral")),
    FeatureField(R.string.cf_expiry, listOf("expireTime", "endTime", "expireDate", "validEndTime")),
    FeatureField(R.string.cf_vin, listOf("vinNo", "vin")),
    FeatureField(R.string.cf_nickname, listOf("nickName", "nickname", "userName")),
)
