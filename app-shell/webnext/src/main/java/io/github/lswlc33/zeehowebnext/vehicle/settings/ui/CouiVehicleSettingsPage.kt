package io.github.lswlc33.zeehowebnext

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.lswlc33.zeehowebnext.LocalRootWallpaper
import io.github.lswlc33.zeehowebnext.HomeSurfaceIconButton
import io.github.lswlc33.zeehowebnext.HomeSurfaceCard as Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.ColorSwatchPicker
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.RadioButtonPreference
import io.github.suqi8.coui.kmp.preference.RangeSliderPreference
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.preference.SwitchLoadingPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import io.github.suqi8.coui.kmp.squircle.isSquircleEnabled
import io.github.suqi8.coui.kmp.squircle.squircleClip
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import io.github.suqi8.coui.kmp.basic.ExpandableGroupContent
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.icon.extended.Hide
import io.github.suqi8.coui.kmp.icon.extended.Show
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.VolumeUp
import io.github.suqi8.coui.kmp.theme.COUITheme
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import androidx.compose.foundation.clickable

/**
 * AE7 氛围灯官方选色页的 6×4 固定色板：顺序即色号 1..24，不可按名字重排。
 * 色值来自旧网页版 settings-model.js 的 LIGHT_COLOR_ROWS（车主提供的官方 App 选色页截图取色），
 * 车机只回色号，本地需要同一份色值才能画出对应色块。
 */
private val LIGHT_PALETTE_HEX = listOf(
    0xFFFFFFFF, 0xFFEA3323, 0xFFF7D246, 0xFF7EDF42, 0xFF52B5F9, 0xFF7616F6,
    0xFFD09748, 0xFFF1DDA8, 0xFFFCF350, 0xFFD7F150, 0xFFE4782F, 0xFFDC7882,
    0xFFEA3386, 0xFFEC5BF8, 0xFFD2F8E9, 0xFFC0E2E3, 0xFF75FBC8, 0xFFBDEBFB,
    0xFF6BD6FA, 0xFF334BF3, 0xFF1A2167, 0xFFCEABA9, 0xFFAC9DF8, 0xFF6E79ED,
)

/** 快捷方式组首行的「独立/组合」显示口径（原版 local_ck_mode），按 VIN 存本机、不写车机。 */
internal object CkModeStore {
    private const val PREFS = "coui_ck_mode"
    fun isCombo(context: android.content.Context, vin: String): Boolean =
        vin.isNotBlank() && context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getString("ck_mode_$vin", null) == CouiVehicleSettingPolicy.CkMode.Combo.key
    suspend fun write(context: android.content.Context, vin: String, combo: Boolean, isCurrent: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (vin.isBlank() || !isCurrent()) return@withContext false
            val editor = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
                .putString("ck_mode_$vin", if (combo) CouiVehicleSettingPolicy.CkMode.Combo.key
                else CouiVehicleSettingPolicy.CkMode.Independent.key)
            isCurrent() && editor.commit()
        }
}

/** Capability-gated COUI settings; every cloud write is confirmed once and verified by server read-back. */
@Composable
fun CouiVehicleSettingsPage(
    repository: CouiRepository,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onOpen: (String) -> Unit = {},
    // 顶栏三颗按钮（消息/主题/APP 设置）由调用方注入主题状态；二级页只显示返回箭头时可不传。
    themeMode: String = "system",
    accentKey: String = DEFAULT_COUI_ACCENT,
    monetEnabled: Boolean = false,
    onThemeModeChanged: (String) -> Unit = {},
    onAccentChanged: (String) -> Unit = {},
    onMonetChanged: (Boolean) -> Unit = {},
) {
    val state by repository.state.collectAsState()
    if (CouiVehicleSettingPreview.required(state.previewMode != CouiPreviewMode.None, state.accountsLoaded, state.noVehicleConfirmed)) {
        CouiReadOnlyVehicleSettings(state, onBack, modifier) { onOpen("accounts") }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vin = state.selectedVin
    val accountId = state.currentAccountId
    val vehicleIdentity = listOf(state.accountEpoch.toString(), state.vehicleEpoch.toString(),
        state.currentAccountId, state.account?.token.orEmpty(), state.account?.userid.orEmpty(),
        state.vehicle?.ownerAccountId.orEmpty(), vin)
    val appFeedback = LocalCouiAppFeedback.current
    val snackbar = appFeedback ?: remember { SnackbarHostState() }
    var capabilities by remember(vehicleIdentity) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var chargeOptions by remember(vehicleIdentity) { mutableStateOf<List<CouiVehicleSettingPolicy.ChargePowerOption>>(emptyList()) }
    var editor by remember(vehicleIdentity) { mutableStateOf<VehicleSetting?>(null) }
    var editorOpen by remember(vehicleIdentity) { mutableStateOf(false) }
    var editorChoice by remember(vehicleIdentity) { mutableStateOf<Pair<VehicleSetting, String>?>(null) }
    var seatVisibility by remember(vehicleIdentity) { mutableStateOf<CouiVehicleSettingPolicy.SeatVisibility?>(null) }
    var seatDraft by remember(vehicleIdentity) { mutableStateOf<SeatVisibilityEdit?>(null) }
    var seatSaving by remember(vehicleIdentity) { mutableStateOf(false) }

    var tireBandSheet by remember(vehicleIdentity) { mutableStateOf(false) }
    var batteryInfoSheet by remember(vehicleIdentity) { mutableStateOf(false) }
    var tireBandEdit by remember(vehicleIdentity) { mutableStateOf<CouiTirePressureService.Draft?>(null) }
    var tireSettings by remember(vehicleIdentity) { mutableStateOf<CouiTirePressureService.Draft?>(null) }
    var tireBandLoading by remember(vehicleIdentity) { mutableStateOf(false) }
    var tireBandSaving by remember(vehicleIdentity) { mutableStateOf(false) }
    var tireBandError by remember(vehicleIdentity) { mutableStateOf<Int?>(null) }
    var values by remember(vehicleIdentity) { mutableStateOf<JSONObject?>(null) }
    var speedReadValid by remember(vehicleIdentity) { mutableStateOf(false) }
    var home by remember(vehicleIdentity) { mutableStateOf<JSONObject?>(null) }
    var inductiveGeneration by remember(vehicleIdentity) { mutableStateOf(-1) }
    // AE7「充电信息」的读数来自 battery_info（不在 vehicle_set_info 里），单独取一份。
    val battery = state.obj("battery_info")
    var loading by remember(vehicleIdentity) { mutableStateOf(false) }
    var writing by remember(vehicleIdentity) { mutableStateOf(false) }
    // 正在写入/回读的那一项：开关在「请求发出→回读完成」之间显示加载中，而不是先跳状态。
    var writingKey by remember(vehicleIdentity) { mutableStateOf("") }
    var pending by remember(vehicleIdentity) { mutableStateOf<PendingVehicleWrite?>(null) }
    var status by remember(vehicleIdentity) { mutableStateOf("") }
    // 读取失败与写入结果只用浮层反馈，不在列表顶部插入临时行。
    LaunchedEffect(status, writing) {
        if (status.isNotBlank() && !writing) snackbar.showSnackbar(status)
    }
    var reload by remember(vehicleIdentity) { mutableStateOf(0) }
    val batteryModel = meterVehicleModel(state)
    val batteryHost = MeterDisplayWire.audioHost(batteryModel)
    val batteryHotspot = observeMeterHotspot(context,
        ae5iMeterVehicle(state) || ae3MeterVehicle(state), batteryHost)
    val batteryLease = rememberCouiFeatureRequestScope(vehicleIdentity, batteryHotspot, batteryModel)
    var meterBattery by remember(batteryLease) { mutableStateOf<MeterDisplayWire.Battery?>(null) }
    var meterBatteryEdit by remember(batteryLease) { mutableStateOf<MeterDisplayWire.Battery?>(null) }
    var savingMeterBattery by remember(batteryLease) { mutableStateOf(false) }
    fun checkBatterySession() {
        batteryLease.checkCurrent()
        val current = repository.state.value
        if (current.accountEpoch != state.accountEpoch || current.vehicleEpoch != state.vehicleEpoch ||
            current.currentAccountId != accountId || current.selectedVin != vin ||
            current.vehicle?.ownerAccountId != state.vehicle?.ownerAccountId || meterVehicleModel(current) != batteryModel ||
            !(ae5iMeterVehicle(current) || ae3MeterVehicle(current)) || batteryHotspot == null ||
            meterHotspot(context, batteryHost) != batteryHotspot) {
            throw IOException("Instrument context changed")
        }
    }
    fun exchangeBattery(setting: String? = null): MeterDisplayWire.Battery {
        checkBatterySession()
        return openMeterSocket(context, "", "", expectedHotspot = batteryHotspot, host = batteryHost).use {
            checkBatterySession()
            MeterDisplayWire.exchangeBattery(it, batteryModel, setting)
        }.also { checkBatterySession() }
    }
    if (batteryHotspot != null) CouiPagePolling(15_000, identity = batteryLease) {
        if (meterBattery == null && !savingMeterBattery) {
            try {
                meterBattery = withContext(Dispatchers.IO) { exchangeBattery() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: IOException) { }
        }
    }
    fun saveMeterBattery(setting: String) {
        val expected = meterBatteryEdit ?: return
        if (savingMeterBattery || expected != meterBattery) return
        meterBatteryEdit = null
        savingMeterBattery = true
        status = ""
        scope.launch {
            try {
                val (reply, message) = withContext(Dispatchers.IO) {
                    val actual = exchangeBattery()
                    if (actual != expected) actual to R.string.ae5i_battery_changed
                    else {
                        val saved = exchangeBattery(setting)
                        if (saved.version() != actual.version()) throw IOException("Instrument version changed")
                        saved to if (saved.oem()) R.string.ae5i_battery_restored else R.string.ae5i_battery_saved
                    }
                }
                if (!batteryLease.isActive) return@launch
                meterBattery = reply
                status = context.getString(message)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: IOException) {
                if (batteryLease.isActive) {
                    meterBattery = null
                    status = context.getString(R.string.ae5i_unconfirmed)
                }
            } finally { savingMeterBattery = false }
        }
    }
    // 折叠分组默认全收起：与原网页 viewSettings 一致（展开态只在内存，重进页面回到收起）。
    // 用 rememberSaveable 存展开的分组名：从「车机壁纸」等子页返回时（根 entry 会离开组合），
    // 展开状态仍能恢复，不再「一返回就全收起重来一遍」（用户反馈的返回体验差）。
    var expandedCsv by rememberSaveable(vehicleIdentity) { mutableStateOf("") }
    var showUnavailable by rememberSaveable(vehicleIdentity) { mutableStateOf(false) }
    var unavailableToast by remember(vehicleIdentity) { mutableStateOf<Toast?>(null) }
    DisposableEffect(vehicleIdentity) {
        onDispose {
            unavailableToast?.cancel()
            unavailableToast = null
        }
    }
    fun isGroupExpanded(name: String): Boolean = expandedCsv.split(',').any { it == name }

    val localIdentity = state.tireBandIdentity()
    val sharedVehicle = localIdentity.shared
    val tireService = remember(repository, vehicleIdentity) {
        CouiTirePressureService(object : CouiTirePressureService.Host {
            override fun identity() = repository.state.value.tireBandIdentity()
            override suspend fun call(id: String, values: Map<String, String>, body: JSONObject?, isCurrent: () -> Boolean) =
                repository.call(id, values, body, isCurrent = isCurrent)
            override suspend fun pause() { delay(650) }
        })
    }
    suspend fun readTireSettings(identity: CouiTireSpeedPolicy.EditIdentity, openEditor: Boolean) {
        tireBandLoading = true
        try {
            val result = tireService.load(identity)
            if (repository.state.value.tireBandIdentity() != identity) return
            when (result) {
                is CouiTirePressureService.LoadResult.Loaded -> {
                    tireSettings = result.draft
                    if (openEditor && tireBandSheet) tireBandEdit = result.draft
                }
                CouiTirePressureService.LoadResult.Failed -> {
                    tireSettings = null
                    if (openEditor) tireBandError = R.string.ctsp_tire_read_failed
                }
                CouiTirePressureService.LoadResult.Stale -> if (openEditor) tireBandError = R.string.cv_stale
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (repository.state.value.tireBandIdentity() == identity) {
                tireSettings = null
                if (openEditor) tireBandError = R.string.ctsp_tire_read_failed
            }
        } finally { tireBandLoading = false }
    }
    LaunchedEffect(localIdentity, reload) {
        if (state.vehicle != null && !state.demo && !tireBandSheet && !tireBandSaving) {
            readTireSettings(localIdentity, openEditor = false)
        }
    }
    LaunchedEffect(localIdentity) {
        if (vin.isBlank() || state.demo) return@LaunchedEffect
        val mode = withContext(Dispatchers.IO) { NativeStore.seatVisibilityFor(context, vin) }
        if (repository.state.value.tireBandIdentity() == localIdentity) {
            seatVisibility = CouiVehicleSettingPolicy.SeatVisibility.fromKey(mode)
        }
    }

    fun applyRead(items: CouiReply, info: CouiReply, vehicleHome: CouiReply?, powers: CouiReply?) {
        home = (vehicleHome?.data as? JSONObject)?.takeIf { vehicleHome.ok && it.optString("vinNo") == vin }
        val settingsSnapshot = (info.data as? JSONObject)?.takeIf { info.ok }
        val generation = InductiveVehicle.resolveGeneration(home, settingsSnapshot)
        if (generation >= 0) inductiveGeneration = generation
        if (!items.ok || items.data !is JSONArray || !info.ok || info.data !is JSONObject) {
            speedReadValid = false
            status = context.getString(R.string.cv_read_error)
        } else {
            capabilities = (0 until items.array().length()).mapNotNull(items.array()::optJSONObject)
            values = info.obj(); speedReadValid = true
            if (powers != null) chargeOptions = CouiVehicleSettingResolver.parseChargePowerOptions(if (powers.ok) powers.data else null)
        }
    }

    LaunchedEffect(vehicleIdentity, reload) {
        if (state.vehicle == null) return@LaunchedEffect
        loading = true; status = ""
        // 极速入口只认本次成功回读，刷新失败后不得继续借用上次读数放行。
        speedReadValid = false
        home = null
        try {
            val (items, info, vehicleHome, powers) = CouiVehicleSettingsLoader.load { id, arguments ->
                repository.call(id, arguments)
            }
            if (repository.state.value.accountEpoch != state.accountEpoch ||
                repository.state.value.vehicleEpoch != state.vehicleEpoch ||
                repository.state.value.selectedVin != vin || repository.state.value.vehicle?.ownerAccountId != state.vehicle?.ownerAccountId) return@LaunchedEffect
            applyRead(items, info, vehicleHome, powers)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { status = context.getString(R.string.cv_read_error) }
        finally { loading = false }
    }

    // 全局同步完成后跟进显示；编辑、确认或写入期间保留草稿，关闭后补用最新快照。
    CouiVehicleSettingsSync(state, blocked = loading || writing || editorOpen || editorChoice != null || pending != null ||
        seatDraft != null || seatSaving || tireBandEdit != null || tireBandSaving) { items, info, vehicleHome, powers ->
        applyRead(items, info, vehicleHome, powers)
    }

    val confirmedModel = home?.optString("vehicleType")?.takeIf(String::isNotBlank)
        ?: state.obj("vehicle_home").takeIf { it.optString("vinNo") == vin }
            ?.optString("vehicleType")?.takeIf(String::isNotBlank)
        ?: state.vehicle?.raw?.optString("vehicleType").orEmpty()
    var ckModeCombo by remember(context, localIdentity) { mutableStateOf(CkModeStore.isCombo(context, vin)) }
    var ckModeSaving by remember(localIdentity) { mutableStateOf(false) }
    fun settingSnapshot() = VehicleSettingsSnapshot(values, battery, capabilities, chargeOptions,
        inductiveGeneration, speedReadValid, tireSettingsLoaded = tireSettings?.identity == localIdentity,
        meterBatteryConfirmed = meterBattery != null && batteryLease.isActive)
    val lithiumReadings = CouiVehicleSettingResolver.hasLithiumReadings(settingSnapshot())
    val batterySummary = stringResource(R.string.cbt_live_summary,
        couiBatteryNativeNumber(battery, "voltage")?.let { couiHistoryNumber(it, 1) } ?: "—",
        couiBatteryNativeTempC(battery)?.let { couiHistoryNumber(it, 1) } ?: "—",
        couiBatteryNativeSoh(battery)?.let { couiHistoryNumber(it, 0) } ?: "—")
    val settingsContext = VehicleSettingsContext(confirmedModel, state.demo, sharedVehicle,
        loading || tireBandLoading, writing || tireBandSaving,
        state.vehicle != null, ckModeCombo, seatVisibility != null, CouiTireSpeedPolicy.editable(localIdentity), seatSaving,
        showUnavailable = showUnavailable)
    val settingText: (Int, List<Any>) -> String = { resource, args -> context.getString(resource, *args.toTypedArray()) }
    val pageModel = CouiVehicleSettingResolver.resolvePage(settingsContext, settingSnapshot(), settingText)
    val allByGroup = pageModel.groups
    val orderedGroups = allByGroup.keys.toList()
    fun valueOf(spec: VehicleSetting) = CouiVehicleSettingResolver.valueOf(spec, settingSnapshot())
    fun supported(spec: VehicleSetting) = CouiVehicleSettingResolver.supported(spec, settingsContext, settingSnapshot())
    fun validIdentity(write: PendingVehicleWrite) = CouiVehicleWriteGuard.validIdentity(
        write, repository.state.value, NativeStore.receiptState(write.native))
    // Host 调用读取当前 State，极速写前刷新后的支持判断不等待下一帧重组。
    val supportNow by rememberUpdatedState(newValue = { spec: VehicleSetting -> supported(spec) })
    val service = remember(vehicleIdentity, repository, context) {
        CouiVehicleSettingsService(object : CouiVehicleSettingsService.Host {
            override fun validIdentity(write: PendingVehicleWrite) = CouiVehicleWriteGuard.validIdentity(
                write, repository.state.value, NativeStore.receiptState(write.native))
            override fun supported(spec: VehicleSetting) = supportNow(spec)
            override suspend fun beforeWrite(write: PendingVehicleWrite): Boolean {
                if (write.setting.command != "142" || meterHotspot(context) == null) return true
                return try {
                    withContext(Dispatchers.IO) {
                        val version = openMeterSocket(context, "", "").use {
                            MeterDisplayWire.exchange(it, null).version()
                        }
                        if (version == "WS.2.04") openMeterSocket(context, "", "").use {
                            MeterDisplayWire.exchangeOemKey(it)
                        }
                    }
                    validIdentity(write)
                } catch (_: Exception) {
                    status = context.getString(R.string.meter_key_oem_failed)
                    false
                }
            }
            override suspend fun call(id: String, body: JSONObject?, isCurrent: (() -> Boolean)?): CouiReply =
                repository.call(id, body = body, isCurrent = isCurrent)
            override fun updateValues(next: JSONObject) { values = next }
            override fun speedReadValid(valid: Boolean) { speedReadValid = valid }
            override fun writing(key: String?) { writing = key != null; writingKey = key.orEmpty() }
            override fun status(message: String) { status = message }
            override fun text(resource: Int, vararg args: Any) = context.getString(resource, *args)
        })
    }
    fun offer(spec: VehicleSetting, value: String) {
        val prepared = CouiVehicleWriteGuard.prepare(spec, value, values, valueOf(spec), supported(spec),
            repository.state.value, vin, state.accountEpoch, state.vehicleEpoch, loading, writing) ?: return
        scope.launch {
            val native = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
            val draft = prepared.capture(native)
            if (validIdentity(draft)) pending = draft else status = context.getString(R.string.cv_stale)
        }
    }

    // 眼睛控制灰显设置项，默认隐藏；消息通知 / 主题 / APP 设置仍沿用通用顶栏。
    val topBar = rememberCouiCommonTopBarState()
    // 下拉刷新令牌：isRefreshing 一定能翻转，不会把页面卡在 Refreshing。
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(loading || writing) { reload++ }

    CouiPage(title = stringResource(R.string.cv_title), onBack = onBack, modifier = modifier,
        transparentBackground = onBack == null && LocalRootWallpaper.current,
        snackbarHostState = snackbar.takeIf { appFeedback == null },
        actions = {
            HomeSurfaceIconButton(onClick = {
                val next = !showUnavailable
                showUnavailable = next
                unavailableToast?.cancel()
                unavailableToast = Toast.makeText(context,
                    if (next) R.string.csd_unavailable_shown else R.string.csd_unavailable_hidden,
                    Toast.LENGTH_SHORT).also { it.show() }
            }, enabled = state.vehicle != null) {
                Icon(if (showUnavailable) COUIIcons.Hide else COUIIcons.Show,
                    stringResource(if (showUnavailable) R.string.csd_hide_unavailable else R.string.csd_show_unavailable))
            }
            CouiCommonTopBarActions(state = state, bar = topBar)
        },
        // 车辆设置页也支持下拉刷新：重新读 vehicle_set_items / vehicle_set_info。
        // 写入过程中不放开刷新，避免回读值把正在确认的那一项冲掉。
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
        overlays = {
            CouiMeterBatteryEditor(
                current = meterBatteryEdit,
                onDismiss = { meterBatteryEdit = null },
                onSave = ::saveMeterBattery,
            )
            val seatEdit = seatDraft
            CouiSeatVisibilitySheet(
                edit = seatEdit?.takeIf { it.identity == localIdentity },
                saving = seatSaving,
                current = seatVisibility,
                onDismiss = { if (!seatSaving) seatDraft = null },
                onChoose = { seatDraft = seatEdit?.copy(mode = it) },
                onSave = save@{
                    val edit = seatDraft ?: return@save
                    if (seatSaving || repository.state.value.tireBandIdentity() != edit.identity) return@save
                    seatSaving = true
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) {
                                if (repository.state.value.tireBandIdentity() != edit.identity) false
                                else NativeStore.setSeatVisibility(context, edit.native, edit.mode.key)
                            }
                            if (repository.state.value.tireBandIdentity() != edit.identity) return@launch
                            if (saved) {
                                seatVisibility = edit.mode
                                seatDraft = null
                                withContext(Dispatchers.IO) {
                                    runCatching { ShortcutHelper.ensure(context) }
                                    runCatching { WidgetProviders.updateAll(context) }
                                }
                            } else status = context.getString(if (NativeStore.receiptState(edit.native) != 1)
                                R.string.cv_stale else R.string.cvs_seat_save_failed)
                        } finally { seatSaving = false }
                    }
                },
            )
            val tireEdit = tireBandEdit
            var tireRanges by remember(tireEdit, tireBandSheet) {
                mutableStateOf(tireEdit?.settings?.associate { setting ->
                    setting.sensor.id to (setting.band.low.toFloat()..setting.band.high.toFloat())
                }.orEmpty())
            }
            val tireEditable = tireEdit != null && CouiTireSpeedPolicy.editable(tireEdit.identity)
            val validTireRanges = tireEdit?.settings?.takeIf { it.isNotEmpty() }?.all { setting ->
                tireRanges[setting.sensor.id]?.let { range ->
                    CouiTirePressurePolicy.band(setting, range.start.toDouble(), range.endInclusive.toDouble())
                } != null
            } == true
            CouiBottomSheet(
                show = tireBandSheet,
                title = stringResource(R.string.cv_tire_band),
                subtitle = stringResource(if (state.demo) R.string.ctsp_tire_demo_read_only else R.string.ctsp_tire_hint),
                onDismiss = {
                    if (!tireBandSaving) {
                        tireBandSheet = false; tireBandEdit = null
                        if (!tireBandLoading) reload++
                    }
                },
            ) {
                if (tireBandLoading) Text(
                    stringResource(R.string.ctsp_tire_loading),
                    Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp),
                    style = COUITheme.textStyles.bodyS,
                )
                tireEdit?.settings?.forEach { setting ->
                    TireBandSlider(
                        title = stringResource(if (setting.sensor.position == 1) R.string.cv_tire_band_front else R.string.cv_tire_band_rear),
                        range = tireRanges.getValue(setting.sensor.id),
                        allowedRange = setting.minimum.toFloat()..setting.maximum.toFloat(),
                        enabled = tireEditable && !tireBandSaving && !tireBandLoading,
                        onRangeChange = { tireRanges = tireRanges + (setting.sensor.id to it); tireBandError = null },
                    )
                }
                val error = tireBandError ?: if (tireEdit != null && !validTireRanges) R.string.ctsp_tire_invalid else null
                if (error != null) Text(
                    text = stringResource(error),
                    modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.error,
                )
                Button(
                    onClick = {
                        val edit = tireEdit ?: return@Button
                        if (tireBandSaving || tireBandLoading) return@Button
                        val bands = edit.settings.associate { setting ->
                            val range = tireRanges.getValue(setting.sensor.id)
                            setting.sensor.id to (CouiTirePressurePolicy.band(setting,
                                range.start.toDouble(), range.endInclusive.toDouble()) ?: return@Button)
                        }
                        tireBandSaving = true; tireBandError = null
                        scope.launch {
                            try {
                                val result = tireService.save(edit, bands)
                                if (repository.state.value.tireBandIdentity() != edit.identity) return@launch
                                when (result) {
                                    CouiTirePressureService.SaveResult.Saved -> {
                                        tireSettings = edit.copy(settings = edit.settings.map { it.copy(band = bands.getValue(it.sensor.id)) })
                                        status = context.getString(R.string.cv_tire_band_saved)
                                        tireBandSheet = false; tireBandEdit = null
                                    }
                                    CouiTirePressureService.SaveResult.Invalid -> tireBandError = R.string.ctsp_tire_invalid
                                    CouiTirePressureService.SaveResult.Stale -> tireBandError = R.string.cv_stale
                                    CouiTirePressureService.SaveResult.ReadOnly -> tireBandError = R.string.ctsp_tire_read_only
                                    CouiTirePressureService.SaveResult.ReadFailed -> tireBandError = R.string.ctsp_tire_read_failed
                                    CouiTirePressureService.SaveResult.Changed -> tireBandError = R.string.ctsp_tire_changed
                                    CouiTirePressureService.SaveResult.Rejected -> tireBandError = R.string.ctsp_tire_save_failed
                                    CouiTirePressureService.SaveResult.Unverified -> tireBandError = R.string.ctsp_tire_unverified
                                    CouiTirePressureService.SaveResult.Partial -> tireBandError = R.string.ctsp_tire_partial
                                }
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { tireBandError = R.string.ctsp_tire_unverified }
                            finally { tireBandSaving = false }
                        }
                    },
                    enabled = tireEditable && !tireBandSaving && !tireBandLoading && validTireRanges,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    minHeight = 48.dp,
                    colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(stringResource(if (tireBandSaving) R.string.ctsp_tire_saving else R.string.cv_tire_band_save),
                        style = COUITheme.textStyles.bodyL)
                }
            }
            CouiBottomSheet(show = batteryInfoSheet && lithiumReadings,
                title = stringResource(R.string.cv_battery_info),
                subtitle = stringResource(R.string.cbt_live_hint),
                onDismiss = { batteryInfoSheet = false }) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    CardListGroup {
                        item { BasicComponent(title = stringResource(R.string.cbt_live_title), summary = batterySummary) }
                        item { ArrowPreference(title = stringResource(R.string.cbt_title),
                            summary = stringResource(R.string.cbt_hint), onClick = {
                                if (repository.state.value.tireBandIdentity() == localIdentity) {
                                    batteryInfoSheet = false
                                    onOpen("battery_telemetry_history")
                                }
                            }) }
                    }
                }
            }
            CouiCommonTopBarSheets(
                state = state,
                repository = repository,
                bar = topBar,
                themeMode = themeMode,
                accentKey = accentKey,
                monetEnabled = monetEnabled,
                onThemeModeChanged = onThemeModeChanged,
                onAccentChanged = onAccentChanged,
                onMonetChanged = onMonetChanged,
                onOpen = onOpen,
            )
            // 弹层保持在 Scaffold 的 overlays 中，不随折叠/滚出列表而卸载。
            val editing = editor
            CouiVehicleSettingEditor(
                show = editorOpen,
                spec = editing,
                current = editing?.let(::valueOf).orEmpty(),
                busy = writing || loading,
                onDismiss = { editorOpen = false; editorChoice = null },
                onSelect = { spec, value -> editorChoice = spec to value; editorOpen = false },
                onDismissFinished = {
                    val choice = editorChoice
                    editorChoice = null; editor = null
                    if (choice != null) offer(choice.first, choice.second)
                },
            )
            val change = pending
            CouiOverlayDialog(show = change != null, title = stringResource(R.string.cv_confirm_title),
                summary = change?.let {
                    val linked = CouiVehicleSettingActions.confirmationFields(it.setting)
                    val notes = CouiVehicleSettingResolver.vehicleNotes(it.setting, values)
                    context.getString(if (it.setting.noState) R.string.cvp_phone_confirm else R.string.cv_confirm_body,
                        it.vin, context.getString(it.setting.title),
                        if (it.setting.noState || it.before.isBlank()) context.getString(R.string.cv_not_available) else settingValueLabel(it.setting, it.before, context),
                        settingValueLabel(it.setting, it.value, context)) +
                        (if (it.setting.bodyKind == "button_test") "\n\n" + context.getString(R.string.cvp_button_test_warning) else "") +
                        (if (linked.isEmpty()) "" else "\n\n" + context.getString(R.string.cv_side_effects, linked.joinToString("、") { key -> context.getString(key) })) +
                        (if (notes.isEmpty()) "" else "\n\n" + notes.joinToString("\n"))
                },
                onDismissRequest = { if (!writing) pending = null }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cv_cancel), onClick = { pending = null }),
                    positive = DialogButtonBarAction(stringResource(R.string.cv_confirm), recommended = true, enabled = !writing, onClick = {
                        val selected = pending ?: return@DialogButtonBarAction
                        pending = null
                        scope.launch { service.execute(selected) }
                    }),
                )
            }
        }) {
        if (state.vehicle == null) item("no-vehicle") {
            Text(
                text = stringResource(R.string.cv_no_vehicle),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
            )
        }
        // 外设是手机本地能力；没有云端车辆时仍可从智能外设进入。
        if (state.vehicle == null) item(key = "local-smart-peripherals") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { ArrowPreference(title = stringResource(R.string.cext_title),
                        summary = stringResource(R.string.cvs_list_external_hint), onClick = { onOpen("external_devices") }) }
                }
            }
        }
        // 原网页 viewSettings 的分组是「默认全部收起、点开才展开」的 COUI 折叠组。
        // 注意这段在 CouiPage 的 LazyListScope 里、不是 Composable 上下文，所以用 context.getString
        // 取标题（不能用 stringResource），否则编译期就会报 @Composable invocation 错误。
        val groupTitles = orderedGroups.associateWith { context.getString(it.title) }
        if (state.vehicle != null) {
            for (group in orderedGroups) {
                // 行和分组均来自同一次解析，空分组随灰显行一同隐藏。
                val list = allByGroup[group].orEmpty()
                // 原版每组是一个独立圆角行：左边图标 + 标题，右边数字徽标 + 展开箭头。
                // COUI 的 ExpandableGroupHeader 只有标题/箭头，所以这里用 BasicComponent 的
                // startAction / endBadgeCount / endIcon 三个槽位自己拼出同样的结构。
                val groupKey = "group-${group.name}"
                // 用户要求：分组展开后「分组和设置要连在一起」，不能变成两块独立圆角卡。
                // 原版 .group-card 就是一张卡：上半 .group-head、下半 .group-body，展开时整卡变高。
                // 所以这里把头部与内容放进同一个 item、同一张 Card。
                item(key = groupKey) {
                    val isExpanded = isGroupExpanded(group.name)
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
                        cornerRadius = 18.dp,
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        Column {
                            GroupHeaderRow(
                                title = groupTitles[group].orEmpty(),
                                count = if (loading || values == null) null else list.size,
                                expanded = isExpanded,
                                icon = groupIcon(group),
                                onClick = {
                                    val set = expandedCsv.split(',').filter { it.isNotBlank() }.toMutableSet()
                                    if (!set.add(group.name)) set.remove(group.name)
                                    expandedCsv = set.joinToString(",")
                                },
                            )
                            ExpandableGroupContent(expanded = isExpanded) {
                                CardListGroup {
                                list.forEach { row -> item(key = row.definition.id) {
                                    val definition = row.definition
                                    val resolved = row.setting
                                    if (resolved == null) {
                                        when (definition.id) {
                                            CouiVehicleSettingCatalog.meterBatteryId -> meterBattery?.let { current ->
                                                ArrowPreference(title = stringResource(definition.title),
                                                    summary = if (current.oem()) stringResource(R.string.ae5i_battery_oem)
                                                        else stringResource(R.string.ae5i_battery_value, current.volts(), current.ampHours()),
                                                    enabled = row.canOpen && !savingMeterBattery,
                                                    onClick = { meterBatteryEdit = current })
                                            }
                                            "local-seat-visibility" -> {
                                                val mode = seatVisibility
                                                ArrowPreference(title = stringResource(definition.title),
                                                    summary = mode?.let { stringResource(seatVisibilityLabel(it)) },
                                                    enabled = row.canOpen,
                                                    onClick = {
                                                        val receipt = NativeStore.receiptSnapshot()
                                                        if (mode == null || receipt == null ||
                                                            repository.state.value.tireBandIdentity() != localIdentity ||
                                                            !localIdentity.matchesSeatReceipt(receipt)) {
                                                            status = context.getString(R.string.cv_stale)
                                                        } else seatDraft = SeatVisibilityEdit(localIdentity, receipt, mode)
                                                    })
                                            }
                                            "local-controller" -> CouiControllerEntry(supported = row.enabled,
                                                onOpen = { definition.destination?.let(onOpen) })
                                            else -> if (definition.id in vehicleEntryBetaIds) {
                                                VehicleBetaEntry(title = stringResource(definition.title),
                                                    summary = vehicleEntryHint(definition.id)?.let { stringResource(it) },
                                                    enabled = row.canOpen,
                                                    onClick = { definition.destination?.let(onOpen) })
                                            } else ArrowPreference(title = stringResource(definition.title),
                                                summary = vehicleEntryHint(definition.id)?.let { stringResource(it) },
                                                enabled = row.canOpen,
                                                onClick = { definition.destination?.let(onOpen) })
                                        }
                                    } else {
                                        val spec = resolved.spec
                                        val raw = resolved.raw
                                        val usable = resolved.supported
                                        val issue = resolved.issue
                                        val descriptor = when {
                                            spec.bodyKind.startsWith("speed:") -> if (usable) settingValueLabel(spec, raw, context)
                                                else context.getString(R.string.cvs_speed_not_applicable)
                                            !resolved.modelAllowed && confirmedModel.isNotBlank() -> context.getString(R.string.cvs_speed_ae7_only)
                                            else -> settingDescriptor(spec, raw, issue, resolved.explanation, context)
                                        }
                                    if (spec.rowKey == "batteryInfo" && lithiumReadings) {
                                        ArrowPreference(title = stringResource(spec.title), summary = batterySummary,
                                            enabled = resolved.canOpen, onClick = { batteryInfoSheet = true })
                                    } else if (spec.bodyKind == "tire_band") {
                                        // 逐轮配置来自云端传感器接口，不读取旧本地偏好。
                                        ArrowPreference(
                                            title = stringResource(spec.title),
                                            summary = CouiSettingDisplayPolicy.summary(tireSettings?.takeIf { it.identity == localIdentity }?.let {
                                                tireBandSummary(context, it.settings)
                                            } ?: context.getString(R.string.ctsp_tire_read_failed),
                                                issue?.let { context.getString(settingIssueTitle(it)) }, null, controlShowsValue = false),
                                            enabled = resolved.canOpen,
                                            onClick = {
                                                val identity = repository.state.value.tireBandIdentity()
                                                if (identity != localIdentity) status = context.getString(R.string.cv_stale)
                                                else {
                                                    tireBandEdit = null; tireBandError = null; tireBandSheet = true
                                                    scope.launch { readTireSettings(identity, openEditor = true) }
                                                }
                                            },
                                        )
                                    } else if (spec.bodyKind == "ck_mode") {
                                        // 原版 local_ck_mode：独立/组合只是本页显示口径（按 VIN 存本机），
                                        // 切换不写车机；下面的左/右/组合键行随模式整组显隐。
                                        OverlayDropdownPreference(
                                            items = listOf(stringResource(R.string.cv_ck_mode_independent),
                                                stringResource(R.string.cv_ck_mode_combo)),
                                            selectedIndex = if (ckModeCombo) 1 else 0,
                                            title = stringResource(spec.title),
                                            summary = stringResource(R.string.cv_ck_mode_hint),
                                            enabled = resolved.canEdit && !ckModeSaving,
                                            onSelectedIndexChange = select@{ index ->
                                                val combo = index == 1
                                                val current = { repository.state.value.tireBandIdentity() == localIdentity }
                                                if (index !in 0..1 || !resolved.canEdit || ckModeSaving || combo == ckModeCombo || !current()) return@select
                                                ckModeSaving = true
                                                scope.launch {
                                                    try {
                                                        val saved = CkModeStore.write(context, localIdentity.vin, combo, current)
                                                        if (!current()) return@launch
                                                        if (saved) ckModeCombo = combo
                                                        else status = context.getString(R.string.cv_ck_mode_save_failed)
                                                    } catch (cancelled: CancellationException) {
                                                        throw cancelled
                                                    } catch (_: Exception) {
                                                        if (current()) status = context.getString(R.string.cv_ck_mode_save_failed)
                                                    } finally { ckModeSaving = false }
                                                }
                                            },
                                        )
                                    } else if (spec.bodyKind in setOf("share", "nfc")) {
                                        // 导航由主代理接入对应管理面板，本行不再错误切换 NFC 属性。
                                        ArrowPreference(
                                            title = stringResource(spec.title),
                                            summary = descriptor,
                                            enabled = resolved.canOpen,
                                            onClick = { definition.destination?.let(onOpen) },
                                        )
                                    } else if (spec.noState || spec.bodyKind == "button_test" || spec.bodyKind.startsWith("speed:")) {
                                        ArrowPreference(
                                            title = stringResource(spec.title),
                                            summary = descriptor,
                                            enabled = resolved.canOpen,
                                            onClick = { editor = spec; editorChoice = null; editorOpen = true },
                                        )
                                    } else if (spec.noWrite) {
                                        // 只读行：没有实测到的云端写入指令（或本来就没有写通道）。
                                        // 只展示当前值 + 「只读」说明，不画一个点不动、也不弹确认框的假控件。
                                        BasicComponent(
                                            title = stringResource(spec.title),
                                            summary = descriptor,
                                            enabled = usable,
                                        )
                                    } else when (spec.control) {
                                        VehicleControl.Switch -> SwitchLoadingPreference(
                                            checked = raw == "1",
                                            onCheckedChange = { checked -> offer(spec, if (checked) "1" else "0") },
                                            title = stringResource(spec.title),
                                            // 请求发出 → 回读完成之间显示 COUI 开关的加载态（用户要求）。
                                            // 判据必须是「正在写的这一项」：writingKey 在 execute() 里被设成 rowKey。
                                            isLoading = writing && writingKey == spec.rowKey,
                                            summary = descriptor,
                                            enabled = resolved.canEdit,
                                        )
                                        VehicleControl.Choice -> {
                                            val knownIndex = spec.options.indexOfFirst { it.first == raw }
                                            val offset = if (knownIndex < 0) 1 else 0
                                            val options = (if (offset == 1) listOf(context.getString(R.string.cvp_choose_value)) else emptyList()) +
                                                spec.options.map { (value, _) -> optionLabel(spec, value, context) }
                                            OverlayDropdownPreference(items = options, selectedIndex = if (knownIndex < 0) 0 else knownIndex,
                                                title = stringResource(spec.title), summary = descriptor,
                                                enabled = resolved.canOpen,
                                                onSelectedIndexChange = { index -> spec.options.getOrNull(index - offset)?.let { offer(spec, it.first) } })
                                        }
                                        VehicleControl.Palette -> {
                                            // 官方取色版：行尾保留当前色号，点行进 6×4 色板；
                                            // 写入仍走统一的确认 + 回读链路，选色本身不直接下发。
                                            ArrowPreference(
                                                title = stringResource(spec.title),
                                                summary = descriptor,
                                                startAction = {
                                                    val id = raw.toIntOrNull()
                                                    if (id != null && id in 1..LIGHT_PALETTE_HEX.size) {
                                                        // 色板色值来自官方截图，是固定样本色，不是自绘 UI 配色。
                                                        Box(Modifier.size(18.dp).background(
                                                            Color(LIGHT_PALETTE_HEX[id - 1]), CircleShape))
                                                    }
                                                },
                                                enabled = resolved.canOpen,
                                                onClick = { editor = spec; editorChoice = null; editorOpen = true },
                                            )
                                        }
                                        VehicleControl.Slider -> {
                                            val power = spec.bodyKind == "chargePower"
                                            val current = if (power) spec.options.indexOfFirst { it.first == raw }
                                                .takeIf { it >= 0 }?.toFloat() else raw.toFloatOrNull()
                                            var draft by remember(spec.rowKey, raw, spec.options) { mutableStateOf(current ?: spec.range.start) }
                                            if (current == null || current !in spec.range) BasicComponent(title = stringResource(spec.title), summary = descriptor, enabled = false)
                                            else SliderPreference(value = draft, onValueChange = { draft = it },
                                                title = stringResource(spec.title), summary = descriptor,
                                                valueText = if (power) spec.options.getOrNull(draft.roundToInt())?.first
                                                    ?.let { settingValueLabel(spec, it, context) }.orEmpty() else "${draft.roundToInt()}%",
                                                enabled = resolved.canOpen,
                                                valueRange = spec.range, steps = spec.steps, onValueChangeFinished = {
                                                    val value = if (power) CouiVehicleSettingPolicy.chargePowerWriteValue(
                                                        draft.roundToInt(), spec.options.mapNotNull { it.first.toIntOrNull() },
                                                    ) else {
                                                        val increment = if (spec.key == "soundEffectSetting.soundSize") 10 else 5
                                                        ((draft / increment).roundToInt() * increment).toString()
                                                    }
                                                    if (value != null && value != raw) offer(spec, value)
                                                    draft = current
                                                })
                                        }
                                        // 值型行（Value）永远只读：没有可点的控件，只把当前值摆在行尾。
                                        VehicleControl.Value -> BasicComponent(
                                            title = stringResource(spec.title),
                                            summary = descriptor,
                                            enabled = usable,
                                        )
                                    }
                                    }
                                } }
                            }
                                }
                            }
                        }
                    }
                }

            // 原版 viewSettings 末尾的独立 widgetCard：桌面小组件入口不在「我的」页，
            // 而是设置项列表之后单独一张卡（2026-10-20 用户要求它是独立卡，不混进云能力表）。
            pageModel.independent.forEach { row ->
                item(key = row.definition.id) {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp).padding(bottom = 16.dp)) {
                        CardListGroup { item { ArrowPreference(title = stringResource(row.definition.title),
                            summary = stringResource(R.string.cf_widgets_hint), enabled = row.canOpen,
                            onClick = { row.definition.destination?.let(onOpen) }) } }
                    }
                }
            }
        }
    }
}

/** 「测试」标签标记：CarLife / 投屏 / 壁纸 / 固件更新仍在验证阶段。 */
private val vehicleEntryBetaIds = setOf("action-carlife", "action-cast", "action-wallpaper", "action-firmware")

/**
 * 带「测试」标签的入口行。
 * 标签必须紧跟标题文字（用户 2026-12-03 要求），而 ArrowPreference 的 title 只接受字符串、
 * 没有标题槽，标签只能落到行尾，还会把箭头挤成另一套对齐。这里改用 BasicComponent 的
 * 自定义内容重载：行高、内边距、涟漪、箭头位置都由 COUI 负责，只有左侧内容换成
 * 「标题 + 标签」的行。
 */
@Composable
private fun VehicleBetaEntry(title: String, summary: String?, enabled: Boolean, onClick: () -> Unit) {
    BasicComponent(
        content = {
            // COUI 把自定义内容放在行高固定、顶部对齐的区域里，不撑满就会在标题下方留出空行。
            Column(modifier = Modifier.fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = COUITheme.textStyles.bodyL, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(6.dp))
                    VehicleEntryBetaTag()
                }
                // 中文 values 里投屏/壁纸/固件更新的提示串是空字符串，空串也会占一行高，
                // 必须按空白判定，否则这几行会比其它入口高出半个行距。
                if (!summary.isNullOrBlank()) {
                    Text(summary, style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        },
        endIcon = { Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp)) },
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun VehicleEntryBetaTag() {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(COUITheme.colorScheme.primary.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            stringResource(R.string.cvs_entry_beta),
            style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.primary,
            maxLines = 1,
        )
    }
}

/** 附加入口只在这里选展示摘要；目的地与排序来自 Catalog。 */
private fun vehicleEntryHint(id: String): Int? = when (id) {
    "inductive-unlock" -> R.string.cvs_list_inductive_hint
    "action-cast" -> R.string.cvs_list_cast_hint
    "action-wallpaper" -> R.string.cvs_list_wallpaper_hint
    "action-firmware" -> R.string.cvs_list_firmware_hint
    "action-audio" -> R.string.cv_tool_audio_hint
    "local-external-device" -> R.string.cvs_list_external_hint
    // CarLife 原先把桌面小组件的提示串串到自己行上，用户要求这一行不带描述。
    else -> null
}

/** 每个分组对应的图标（原版 group-head .gi 里那组线性图标）。 */
// 组图标 2026-11-28 按车主指定换 Material Symbols（车主列了九组；音效/快捷方式/行车记录仪保持 COUI 图标）。
internal fun groupIcon(group: VehicleGroup) = when (group) {
    VehicleGroup.Key -> CouiMaterialSymbols.Key
    VehicleGroup.Ride -> CouiMaterialSymbols.CarGear
    VehicleGroup.Assist -> CouiMaterialSymbols.AssistantNavigation
    VehicleGroup.Safety -> CouiMaterialSymbols.ShieldLock
    VehicleGroup.Sensor -> CouiMaterialSymbols.Accessible
    VehicleGroup.Meter -> CouiMaterialSymbols.Speed4Progress
    VehicleGroup.Sound -> COUIIcons.VolumeUp
    VehicleGroup.Light -> CouiMaterialSymbols.Lightstrip
    VehicleGroup.Shortcut -> COUIIcons.Settings
    VehicleGroup.Battery -> CouiMaterialSymbols.EvStation
    VehicleGroup.Smart -> CouiMaterialSymbols.TireRepair
    VehicleGroup.Recorder -> COUIIcons.Settings
}

/**
 * 原版设置页的折叠分组卡（.group-card + .group-head）。
 *
 * COUI 的 ExpandableGroupHeader 只有标题和箭头、没有图标块与数字徽标，所以按原版 CSS 自绘：
 * 56dp 高、18dp 圆角、水平 14dp / 垂直 12dp、元素间距 10dp；图标块 32×32 圆角 10、
 * 底色是 primary 9% 混合（展开时换成 primaryContainer）；数字是透明底的 11sp tabular；
 * 箭头在展开时旋转 180°（原版 `.group-head.open .gv`）。
 */
@Composable
internal fun GroupHeaderRow(
    title: String,
    count: Int?,
    expanded: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = COUITheme.colorScheme
    // 点击高亮（ripple）必须跟着**卡片本来的形状**裁切。卡片开了 COUI 平滑圆角（超椭圆），
    // 只用 RoundedCornerShape 裁，圆角处仍会露出一圈方角高亮；开了 squircle 就用同一套
    // squircleClip（与 Card 的 squircleSurface 同 radius / 同 weight），形状完全对齐。
    // 注意：展开时头部不是卡片底边，底部圆角裁不裁都看不见，所以这里统一四角。
    val clipModifier = if (isSquircleEnabled()) Modifier.squircleClip(18.dp, COUIRoundCorner.Normal.Weight)
        else Modifier.clip(RoundedCornerShape(18.dp))
    // 只画头部行，卡片由调用方开——这样展开时头部与内容在同一张卡里，视觉上连成一块。
    Row(
        modifier = modifier.fillMaxWidth().height(56.dp)
            .then(clipModifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.primary.copy(alpha = if (expanded) 0.18f else 0.09f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(18.dp), tint = colors.primary)
        }
        Text(title, modifier = Modifier.weight(1f), style = COUITheme.textStyles.bodyL,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        if (count != null) Text(count.toString(), style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
        Icon(COUIIcons.ExpandMore, null, Modifier.size(18.dp).rotate(if (expanded) 180f else 0f),
            tint = colors.labelSecondary)
    }
}


@Composable
private fun CouiVehicleSettingEditor(
    show: Boolean,
    spec: VehicleSetting?,
    current: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSelect: (VehicleSetting, String) -> Unit,
    onDismissFinished: () -> Unit,
) {
    val context = LocalContext.current
    val speed = spec?.bodyKind?.startsWith("speed:") == true
    val palette = spec?.control == VehicleControl.Palette
    // ColorSwatchPicker 要求色表跨重组保持同一实例，按 6×4 切成官方 App 的四行。
    val paletteRows = remember(spec?.rowKey) { LIGHT_PALETTE_HEX.chunked(6).map { row -> row.map { Color(it) } } }
    var tab by remember(spec?.rowKey, show) { mutableStateOf(0) }
    var custom by remember(spec?.rowKey, show) { mutableStateOf(if (speed) current else "") }
    val parsed = CouiVehicleSettingPolicy.customValue(custom, speed)
    CouiBottomSheet(
        show = show,
        title = spec?.let { stringResource(it.title) },
        subtitle = when {
            palette -> stringResource(R.string.cvp_light_palette_hint)
            spec?.noState == true -> stringResource(R.string.cvp_phone_unknown)
            speed -> stringResource(R.string.cvp_speed_custom_hint)
            else -> stringResource(R.string.cvp_button_test_warning)
        },
        onDismiss = onDismiss,
        onDismissFinished = onDismissFinished,
    ) {
        if (spec != null) {
            if (palette) {
                val currentId = current.toIntOrNull()
                val currentLabel = if (currentId != null && currentId in 1..LIGHT_PALETTE_HEX.size)
                    stringResource(R.string.cv_color_id, currentId)
                else stringResource(R.string.cv_not_available)
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.cvp_light_palette_current, currentLabel),
                            style = COUITheme.textStyles.bodyM,
                        )
                        paletteRows.forEachIndexed { rowIndex, row ->
                            ColorSwatchPicker(
                                colors = row,
                                selectedIndex = currentId?.minus(1)?.takeIf { it / 6 == rowIndex }?.rem(6) ?: -1,
                                // 选色只落到待确认写入，确认与回读仍由调用方统一处理。
                                onSwatchSelected = { index -> onSelect(spec, (rowIndex * 6 + index + 1).toString()) },
                                enabled = !busy,
                            )
                        }
                    }
                }
            } else {
                if (speed) io.github.suqi8.coui.kmp.basic.ChipTabRow(
                    tabs = listOf(stringResource(R.string.cvp_preset), stringResource(R.string.cvp_custom)),
                    selectedTabIndex = tab,
                    onTabSelected = { tab = it },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        if (spec.noState) {
                            // 不把未知状态伪装成关；提供明确的开启和关闭动作。
                            item { BasicComponent(title = stringResource(R.string.cv_switch_on), enabled = !busy,
                                onClick = { onSelect(spec, "1") }) }
                            item { BasicComponent(title = stringResource(R.string.cv_switch_off), enabled = !busy,
                                onClick = { onSelect(spec, "0") }) }
                        } else if (speed && tab == 0) {
                            item {
                                val labels = listOf(stringResource(R.string.cvp_choose_preset)) + spec.options.map { optionLabel(spec, it.first, context) }
                                val selected = spec.options.indexOfFirst { it.first == current } + 1
                                OverlayDropdownPreference(items = labels, selectedIndex = selected,
                                    title = stringResource(R.string.cvp_preset),
                                    summary = if (selected == 0 && current.isNotBlank()) stringResource(R.string.csd_speed_outside) else null,
                                    enabled = !busy,
                                    onSelectedIndexChange = { index -> spec.options.getOrNull(index - 1)?.let { onSelect(spec, it.first) } })
                            }
                        } else {
                            item { InputPreference(value = custom, onValueChange = { custom = it },
                                title = stringResource(if (speed) R.string.cvp_custom_speed else R.string.cvp_test_value),
                                hint = stringResource(if (speed) R.string.cvp_speed_input_hint else R.string.cvp_button_input_hint),
                                enabled = !busy, maxCount = if (speed) 3 else 4,
                                errorMessage = if (custom.isNotBlank() && parsed == null) stringResource(if (speed) R.string.cvp_speed_invalid else R.string.cvp_button_invalid) else "") }
                            item { BasicComponent(title = stringResource(R.string.cv_apply), enabled = !busy && parsed != null,
                                onClick = { parsed?.let { onSelect(spec, it) } }) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 一档的显示文案。
 * options 里第二项是 0 表示「按 key 的语义自动生成」（各模式极速 / 灯色 / 时长…），
 * 这里集中一处，避免下拉选项与行内摘要各拼一套、两边不一致。
 * 注意 `automaticShutdownTimeout` 的自动档位是**分钟**：它的 key 里也含 "Time"（Timeout），
 * 所以必须先判断这条，否则会被当成秒（旧实现就是这个坑）。
 */
private fun optionLabel(spec: VehicleSetting, value: String, context: android.content.Context): String {
    spec.optionLabels[value]?.let { return it }
    val declared = spec.options.firstOrNull { it.first == value }?.second ?: 0
    if (declared != 0) return context.getString(declared)
    val number = value.toIntOrNull() ?: return context.getString(R.string.csd_unknown_value)
    return when {
        // 官方 App 选色页没有色名，只按色板格子的色号展示，不把协议内部值编造成颜色名称。
        spec.key.endsWith("Color") -> context.getString(R.string.cv_color_id, number)
        spec.key == "automaticShutdownTimeout" -> context.getString(R.string.cv_minutes, number)
        spec.key.contains("Speed") && number in 0..999 -> if (value == "999") context.getString(R.string.cv_unlimited)
            else context.getString(R.string.cv_speed, number)
        spec.key.contains("Time") -> context.getString(R.string.cv_seconds, number)
        else -> context.getString(R.string.csd_unknown_value)
    }
}

internal fun settingValueLabel(spec: VehicleSetting, raw: String, context: android.content.Context): String = when {
    raw.isBlank() -> context.getString(R.string.cv_not_available)
    // 按键测试就是用户主动输入的试验值，确认框必须如实保留它，不能替换成另一个动作名称。
    spec.bodyKind == "button_test" -> raw
    spec.noState || spec.control == VehicleControl.Switch -> when (raw) {
        "1" -> context.getString(R.string.cv_switch_on)
        "0" -> context.getString(R.string.cv_switch_off)
        else -> context.getString(R.string.csd_unknown_value)
    }
    spec.control == VehicleControl.Value -> when {
        spec.unit.isNotBlank() && raw.toDoubleOrNull()?.isFinite() == true -> "$raw ${spec.unit}"
        spec.key == "mediaBluetoothMusicChannel" -> context.getString(R.string.csd_channel_unrecognized)
        else -> context.getString(R.string.csd_unknown_value)
    }
    spec.bodyKind == "chargePower" -> optionLabel(spec, raw, context)
    spec.control == VehicleControl.Slider && raw.toFloatOrNull()?.isFinite() == true -> "$raw%"
    spec.options.any { it.first == raw } || spec.bodyKind.startsWith("speed:") -> optionLabel(spec, raw, context)
    else -> context.getString(R.string.csd_unknown_value)
}

private fun settingIssueTitle(issue: CouiSettingDisplayPolicy.Issue): Int = when (issue) {
    CouiSettingDisplayPolicy.Issue.SharedVehicle -> R.string.cv_shared_readonly
    CouiSettingDisplayPolicy.Issue.NotLoaded -> R.string.csd_not_loaded
    CouiSettingDisplayPolicy.Issue.UnsupportedModel -> R.string.csd_model_unavailable
    CouiSettingDisplayPolicy.Issue.Unsupported -> R.string.csd_unsupported
    CouiSettingDisplayPolicy.Issue.MissingValue -> R.string.csd_missing_value
    CouiSettingDisplayPolicy.Issue.InvalidValue -> R.string.csd_invalid_value
    CouiSettingDisplayPolicy.Issue.UnknownOption -> R.string.csd_unknown_option
    CouiSettingDisplayPolicy.Issue.ReadOnly -> R.string.csd_read_only
}

private fun settingDescriptor(
    spec: VehicleSetting,
    raw: String,
    issue: CouiSettingDisplayPolicy.Issue?,
    explanation: String?,
    context: android.content.Context,
): String? {
    val actionOnly = spec.noState || spec.bodyKind in setOf("nfc", "share", "tire_band", "button_test")
    val controlShowsValue = !spec.noWrite && !actionOnly && !spec.bodyKind.startsWith("speed:") &&
        spec.control in setOf(VehicleControl.Switch, VehicleControl.Choice, VehicleControl.Slider, VehicleControl.Palette)
    return CouiSettingDisplayPolicy.summary(
        current = if (actionOnly) null else settingValueLabel(spec, raw, context),
        issue = issue?.let { context.getString(settingIssueTitle(it)) },
        explanation = explanation,
        controlShowsValue = controlShowsValue,
    )
}

/** 胎压警戒区间通过云端传感器配置；本地身份仅用于会话校验。 */
/** 账号凭据与车辆属主凭据分别捕获，同 VIN 换属主也会使旧面板失效。 */
private fun CouiState.tireBandIdentity(): CouiTireSpeedPolicy.EditIdentity {
    fun CouiAccount.identity() = CouiTireSpeedPolicy.AccountIdentity(id, token, userid)
    return CouiTireSpeedPolicy.EditIdentity(accountEpoch, vehicleEpoch, account?.identity(),
        accounts.firstOrNull { it.id == vehicle?.ownerAccountId }?.identity(), selectedVin, demo,
        vehicle?.raw?.optString("sharedFlag") in setOf("1", "true"))
}

/** 官方分类标题 + 独立卡片 + 区间偏好，数值和拖动区域由 COUI 排版。 */
@Composable
private fun TireBandSlider(
    title: String,
    range: ClosedFloatingPointRange<Float>,
    allowedRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onRangeChange: (ClosedFloatingPointRange<Float>) -> Unit,
) {
    Column {
        PreferenceCategory(title = title)
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item {
                    RangeSliderPreference(
                        value = range,
                        onValueChange = onRangeChange,
                        title = stringResource(R.string.ctsp_tire_warning_range),
                        summary = stringResource(R.string.ctsp_tire_bounds_hint, allowedRange.start, allowedRange.endInclusive),
                        valueText = stringResource(R.string.ctsp_tire_range_value, range.start, range.endInclusive),
                        enabled = enabled,
                        valueRange = allowedRange,
                        steps = ((allowedRange.endInclusive - allowedRange.start) * 10).roundToInt().minus(1).coerceAtLeast(0),
                    )
                }
            }
        }
    }
}

private fun tireBandSummary(context: android.content.Context, settings: List<CouiTirePressurePolicy.Setting>): String =
    settings.sortedBy { it.sensor.position }.joinToString(" · ") {
        context.getString(if (it.sensor.position == 1) R.string.cv_tire_band_front else R.string.cv_tire_band_rear) +
            " " + context.getString(R.string.ctsp_tire_range_value, it.band.low, it.band.high)
    }

private data class SeatVisibilityEdit(
    val identity: CouiTireSpeedPolicy.EditIdentity,
    val native: NativeStore.Session,
    val mode: CouiVehicleSettingPolicy.SeatVisibility,
)

private fun CouiTireSpeedPolicy.EditIdentity.matchesSeatReceipt(session: NativeStore.Session): Boolean {
    val account = account ?: return false
    val owner = owner ?: return false
    return CouiTireSpeedPolicy.editable(this) && session.vehicleReady() && session.vin == vin &&
        session.accountId == account.id && session.token == account.token && session.uid == account.userId &&
        session.vehicleAccountId == owner.id && session.vehicleToken == owner.token && session.vehicleUid == owner.userId &&
        NativeStore.receiptState(session) == 1
}

private fun seatVisibilityLabel(mode: CouiVehicleSettingPolicy.SeatVisibility): Int = when (mode) {
    CouiVehicleSettingPolicy.SeatVisibility.ShowAll -> R.string.cvs_seat_show_all
    CouiVehicleSettingPolicy.SeatVisibility.HideStatus -> R.string.cvs_seat_hide_status
    CouiVehicleSettingPolicy.SeatVisibility.HideOpenAction -> R.string.cvs_seat_hide_action
    CouiVehicleSettingPolicy.SeatVisibility.HideAll -> R.string.cvs_seat_hide_all
}

@Composable
private fun CouiSeatVisibilitySheet(
    edit: SeatVisibilityEdit?,
    saving: Boolean,
    current: CouiVehicleSettingPolicy.SeatVisibility?,
    onDismiss: () -> Unit,
    onChoose: (CouiVehicleSettingPolicy.SeatVisibility) -> Unit,
    onSave: () -> Unit,
) {
    CouiBottomSheet(show = edit != null, title = stringResource(R.string.cvs_seat_title),
        subtitle = stringResource(R.string.cvs_seat_hint), onDismiss = onDismiss) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                CouiVehicleSettingPolicy.SeatVisibility.entries.forEach { option ->
                    item(key = option.key) {
                        RadioButtonPreference(title = stringResource(seatVisibilityLabel(option)),
                            selected = option == edit?.mode, enabled = edit != null && !saving,
                            onClick = { onChoose(option) })
                    }
                }
            }
        }
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.cv_cancel), enabled = !saving, onClick = onDismiss),
            positive = DialogButtonBarAction(stringResource(R.string.cvs_save_local),
                enabled = edit != null && edit.mode != current && !saving, recommended = true, onClick = onSave),
        )
    }
}
