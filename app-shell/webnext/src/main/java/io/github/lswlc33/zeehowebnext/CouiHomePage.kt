package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.blur.couiMaterialBlur
import io.github.suqi8.coui.kmp.basic.CircularProgressIndicator
import io.github.suqi8.coui.kmp.basic.CircularProgressType
import io.github.suqi8.coui.kmp.basic.CompProgressIndicator
import io.github.suqi8.coui.kmp.basic.CompProgressIndicatorType
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.EmptyStateSizeType
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.IconButtonDefaults
import io.github.suqi8.coui.kmp.basic.TopAppBarDefaults
import io.github.suqi8.coui.kmp.icon.extended.Hide
import io.github.suqi8.coui.kmp.icon.extended.Show
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.RollingNumber
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.TagView
import io.github.suqi8.coui.kmp.basic.TagViewDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Home
import io.github.suqi8.coui.kmp.icon.extended.Image
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.icon.extended.Layers
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.icon.extended.Lock
import io.github.suqi8.coui.kmp.icon.extended.MapAlbum
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.SearchDevice
import io.github.suqi8.coui.kmp.icon.extended.Timer
import io.github.suqi8.coui.kmp.icon.extended.Tune
import io.github.suqi8.coui.kmp.icon.extended.Unlock
import io.github.suqi8.coui.kmp.icon.extended.VolumeUp
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.preference.CardEntranceItem
import io.github.suqi8.coui.kmp.preference.CardEntrancePreference
import io.github.suqi8.coui.kmp.preference.CardEntranceType
import io.github.suqi8.coui.kmp.preference.CardInstructionPage
import io.github.suqi8.coui.kmp.preference.CardInstructionPreference
import io.github.suqi8.coui.kmp.preference.LoadingPreferenceCategory
import io.github.suqi8.coui.kmp.preference.RadioButtonPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.ProgressIndicatorDefaults
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.ui.text.style.TextAlign
import io.github.suqi8.coui.kmp.icon.extended.Report
import io.github.suqi8.coui.kmp.icon.extended.Email
import io.github.suqi8.coui.kmp.icon.extended.Theme
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.defaultMinSize
import io.github.suqi8.coui.kmp.preference.MarkPreference
import io.github.suqi8.coui.kmp.preference.MarkWithDividerPreference
import io.github.suqi8.coui.kmp.preference.ButtonPreference
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.icon.extended.All
import io.github.suqi8.coui.kmp.basic.SegmentButton
import androidx.compose.foundation.layout.IntrinsicSize

private data class HomeCommand(val action: String, val title: Int, val icon: ImageVector, val allowed: Boolean)
private data class HomeConfirmation(
    val command: HomeCommand,
    val identity: List<String>,
    val session: NativeStore.Session,
    val vehicleName: String,
    val accountName: String,
    val ownerName: String,
)

/** 爱车专用首页：界面只读取 repository 快照，车控确认绑定账号/属主/原生两层代次。 */
@Composable
fun CouiHomePage(
    state: CouiState,
    repository: CouiRepository,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDarkChanged: (Boolean) -> Unit = {},
    themeMode: String = "system",
    accentKey: String = DEFAULT_COUI_ACCENT,
    monetEnabled: Boolean = false,
    onThemeModeChanged: (String) -> Unit = {},
    onAccentChanged: (String) -> Unit = {},
    onMonetChanged: (Boolean) -> Unit = {},
    active: Boolean = true,
    topTip: (@Composable () -> Unit)? = null,
    externalDevices: ExternalDevicesState = ExternalDevicesState(),
    onHeroPagerTouchLockChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val preview = rememberCouiFirstRunPreview(state)
    val previewMode = state.previewMode
    val readOnly = previewMode != CouiPreviewMode.None
    // 主题/深色偏好与「我的」页共用同一份 coui_ui，避免两处开关不同步。
    val preferences = remember { context.getSharedPreferences("coui_ui", 0) }
    val scope = rememberCoroutineScope()
    val locationVisibility = if (readOnly) CouiMapVisibility(shown = false, ready = false, busy = false, toggle = {})
        else rememberCouiMapVisibility("home", listOf("home"))
    val uiRevision = rememberUiPrefsRevision()
    val identity = homeIdentity(state)
    val vehicleTheme = remember(preferences, uiRevision, identity) {
        preferences.getString("vehicle_theme", VEHICLE_THEME_GEOMETRY).orEmpty()
            .takeIf { it == VEHICLE_THEME_NINEBOT } ?: VEHICLE_THEME_GEOMETRY
    }
    val displayMode = remember(preferences, uiRevision) {
        preferences.getString("acc_mode", "separate").orEmpty()
    }
    val appFeedback = LocalCouiAppFeedback.current
    val snackbar = appFeedback ?: remember { SnackbarHostState() }
    val homeReply = state.responses["vehicle_home"]?.takeIf { it.ok }
    val home = preview?.home ?: homeReply?.obj() ?: JSONObject()
    val battery = preview?.battery ?: state.responses["battery_info"]?.takeIf { it.ok }?.obj() ?: JSONObject()
    val ride = preview?.ride ?: state.responses["ride_home"]?.takeIf { it.ok }?.obj() ?: JSONObject()
    val vehicle = preview?.vehicle ?: state.vehicle
    val account = state.account
    val owner = state.accounts.firstOrNull { it.id == vehicle?.ownerAccountId }
    val vehicleName = vehicle?.name?.ifBlank { homeText(home, "vehicleName") }?.ifBlank { vehicle.vin }
        ?: stringResource(R.string.home_vehicle)
    // 账号名统一走 homeAccountLabel：用户名优先，不显示账号 ID / 内部「测试账号」备注。
    val accountName = account?.let { homeAccountLabel(it, state) } ?: stringResource(R.string.home_unknown)
    val ownerName = owner?.let { homeAccountLabel(it, state) } ?: stringResource(R.string.home_unknown)
    val soc = homeNumber(home, "bmssoc")?.takeIf { it in 0.0..100.0 }
    val voltage = homeNumber(battery, "voltage", "bmsVoltage")?.takeIf { it > 0 }
        ?: homeNumber(home, "voltage", "bmsVoltage")?.takeIf { it > 0 }
    val displayScale = if (readOnly) 1 else rememberCouiBatteryScale(state)
    val rawCurrent = homeNumber(battery, "current")
    val current = batteryDisplayValue(rawCurrent, "a", displayScale)
    // ---- 充电卡口径（原版 MODEL.powerWatt / currentAmp / chargeState）----
    // 充电判据只认 chargeState == "1"：实测停着的车会报 "0" + 正电流，按电流判会误判成在充电。
    val charging = homeText(home, "chargeState") == "1"
    val chargedForMinutes = chargeChargedMinutes(home)
    val declaredWatt = homeNumber(battery, "power") ?: homeNumber(home, "batteryPower")
    // 先按原始值校正功率/电流，再统一投影一次，避免 V×已翻倍电流与自报功率混算。
    val chargePowerW = batteryDisplayValue(chargeWatt(voltage, rawCurrent, declaredWatt), "w", displayScale)
    val chargeCurrentA = batteryDisplayValue(chargeAmp(voltage, rawCurrent, declaredWatt), "a", displayScale)
    // 电池温度：车机没上报时写 "0"（实测未充电时如此），0 ℃ 不是有效读数，按没上报处理。
    // 与 Zeeho APP 同口径：battery_info 顶层优先，缺失再取 batteryInfoList 首项，最后退车况。
    val batteryTemp = listOfNotNull(
        couiBatteryNativeTempC(battery),
        homeNumber(battery, "temp"),
        homeNumber(home, "batteryTemp", "temp"),
    ).firstOrNull { it != 0.0 && it in -50.0..150.0 }
    val totalKm = homeNumber(home, "totalRideMile")?.takeIf { it >= 0 }
    val todayKm = homeNumber(ride, "rideMileageDay")?.takeIf { it >= 0 }
    val lastKm = homeNumber(ride, "lastRideMileage")?.takeIf { it >= 0 }
    val lastMinutes = homeNumber(ride, "lastRidingTimeUnitMinute")?.takeIf { it >= 0 }
    val location = home.optJSONObject("location") ?: JSONObject()
    val address = homeText(home, "address").ifBlank { homeText(location, "address", "addressName") }
    val longitude = homeNumber(location, "longitude")?.takeIf { it in -180.0..180.0 }
    val latitude = homeNumber(location, "latitude")?.takeIf { it in -90.0..90.0 }
    // 位置文案优先用高德逆地理（AmapIdentity + scode，与原网页 amap-address.js 同口径）；
    // 车况接口只给经纬度，回档地址不一定是车当前位置。逆地理失败再退回接口地址/坐标。
    var regeoAddress by remember(identity, longitude, latitude) { mutableStateOf("") }
    LaunchedEffect(identity, longitude, latitude, locationVisibility.shown) {
        // 隐藏状态不做逆地理请求，也不创建地图；真正移除敏感内容，不能只盖视觉遮罩。
        if (locationVisibility.shown && longitude != null && latitude != null) {
            try { regeoAddress = CouiAmapRegeo.address(latitude, longitude).orEmpty() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { regeoAddress = "" }
        }
    }
    val nearby = if (readOnly) null else rememberCouiNearbyVehicle(state, repository, hidden = locationVisibility.ready && !locationVisibility.shown && active)
    val nearbyPresent = preview == null && !locationVisibility.shown && nearby?.rssi != null
    val locationText = if (preview != null) stringResource(R.string.coui_preview_location)
    else if (!locationVisibility.shown) nearby?.rssi?.let {
        stringResource(R.string.cui_home_nearby_present, it)
    } ?: stringResource(R.string.cp_location_hidden)
    else regeoAddress.ifBlank { address }.ifBlank {
        if (longitude != null && latitude != null) context.getString(R.string.home_location_coordinates,
            homeFormat(longitude, 5), homeFormat(latitude, 5)) else context.getString(R.string.home_location_missing)
    }
    val imageUrl = homeText(home, "vehiclePicUrl").ifBlank { vehicle?.raw?.let { homeText(it, "vehiclePicUrl") }.orEmpty() }
    val styleRevision = rememberVehicleStyleRevision()
    val officialAssets = remember(homeReply, imageUrl) { CouiVehicleStyle.officialAssets(home, imageUrl) }
    var styleChoice by remember(identity) { mutableStateOf<CouiVehicleStyle.Style?>(null) }
    var styleResolved by remember(identity) { mutableStateOf(false) }
    LaunchedEffect(identity, styleRevision, officialAssets) {
        if (preview != null) return@LaunchedEffect
        val target = vehicle ?: return@LaunchedEffect
        styleChoice = withContext(Dispatchers.IO) {
            runCatching { CouiVehicleStyle.resolve(context, target.vin, officialAssets) }.getOrNull()
        }
        styleResolved = true
    }
    LaunchedEffect(identity, styleRevision, state.updatedAt, active) {
        try { if (active && !readOnly) syncCouiWidgetCar(context, state) { repository.state.value } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* 图片失败不影响首页，后续样式变化可重试。 */ }
    }
    // 图片状态在 lazy item 外，滑离英雄卡再回来不会重新请求。
    val fallbackImageUrl = imageUrl.takeIf { styleResolved && styleChoice?.hasVisual != true }.orEmpty()
    var image by remember(identity, fallbackImageUrl) { mutableStateOf(HomeVehicleImageCache.peek(fallbackImageUrl)) }
    var imageLoading by remember(identity, fallbackImageUrl) { mutableStateOf(fallbackImageUrl.isNotBlank() && image == null) }
    val controlRequests by repository.controlRequests.collectAsState()
    val sending = controlRequests.isNotEmpty()
    var preparingConfirmation by remember(repository) { mutableStateOf(false) }
    var selecting by remember(repository) { mutableStateOf(false) }
    var confirmation by remember(repository) { mutableStateOf<HomeConfirmation?>(null) }
    var localIdentityEpoch by remember(repository) { mutableStateOf(0L) }
    // 车辆切换已移到顶栏（原网页 vswitch），这里只控制选择对话框。
    // 顶栏五个入口（原版 topbar-controls）：警告 / 消息 / 主题 / APP设置 四个按钮 + 车辆标题。
    // 全部用底部面板（OverlayBottomSheet）承载，不跳页。
    var vehiclePicker by remember(repository) { mutableStateOf(false) }
    LaunchedEffect(vehiclePicker) {
        if (vehiclePicker) repository.refreshVehicleLists()
    }
    var alertSheet by remember(repository) { mutableStateOf(false) }
    var messageSheet by remember(repository) { mutableStateOf(false) }
    var themeSheet by remember(repository) { mutableStateOf(false) }
    var pendingThemeRoute by remember(repository) { mutableStateOf<String?>(null) }
    var appSettingsSheet by remember(repository) { mutableStateOf(false) }
    // 未读数决定顶栏消息角标是否出现：冷启动时 uid 可能还没就绪，这里在身份就绪后补拉一次，
    // 保证「有未读就一定出现图标 + 数量」（用户要求）。
    LaunchedEffect(identity) { if (preview == null) runCatching { repository.call("msg_unread") } }
    // 上次充电来自本机原生的完整充电账本（ChargeLog），不是云端接口字段。
    // 充电账本全量读取（进行中的段 + 已结束的段），供「正在充电」卡与两个面板共用。
    // 跟着车况刷新一起重读：充电采样由原生服务持续写入，不重读面板里的曲线就不动了。
    var chargeLedger by remember(repository, identity, state.demo) { mutableStateOf(ChargeLedger()) }
    LaunchedEffect(identity, state.demo, state.updatedAt, charging) {
        if (vehicle == null || state.demo || readOnly) return@LaunchedEffect
        val ledger = withContext(Dispatchers.IO) {
            runCatching {
                val captured = NativeStore.snapshot(context)
                if (homeNativeMatches(captured, state)) readChargeLedger(context, captured) else null
            }.getOrNull()
        }
        if (ledger != null && homeIdentity(repository.state.value) == identity) chargeLedger = ledger
    }
    // 充电中保留曲线面板，电池详情为独立页；历史记录另用专属面板。
    var chargeSheet by remember(identity) { mutableStateOf(false) }
    var chargeHistorySheet by remember(identity) { mutableStateOf(false) }
    var openHistoryAfterChargeSheet by remember(identity) { mutableStateOf(false) }
    val rangeDisplay = if (preview != null) CouiRangeDisplay(preview.remainingKm, low = false, empty = false)
        else if (readOnly) CouiRangeStore.snapshot(state, chargeLedger, CouiRangePreferences()).display
        else rememberCouiRangeSnapshot(state, chargeLedger).display
    var heroMetric by remember(preferences, preview) { mutableStateOf(if (preview != null) "range"
        else CouiHomeInteractionPolicy.metric(preferences.getString("hero_metric", "voltage"))) }
    var versionTaps by remember(identity) { mutableStateOf(CouiVersionTapState()) }
    var speedLimitRequest by remember(identity) { mutableStateOf<List<String>?>(null) }
    var enablingSpeedLimit by remember(identity) { mutableStateOf(false) }
    val busy = state.busy || sending || selecting
    val latestActive by rememberUpdatedState(active)
    val latestBusy by rememberUpdatedState(busy)
    val haptic = rememberCouiHaptic()
    val openGaugeFromArt: (() -> Unit)? = if (active && !readOnly && !busy && vehicle != null && account != null && !state.demo) {
        {
            val current = repository.state.value
            // 导航也重新验身份：旧车图、旧账号或失活首页的迟到 UP 不得打开新车辆仪表。
            if (latestActive && !latestBusy && !current.busy && !current.demo &&
                current.account != null && current.vehicle != null && homeIdentity(current) == identity) {
                haptic(CouiHapticEffect.Switch)
                onOpen("gauge")
            }
        }
    } else null
    LaunchedEffect(identity) { confirmation = null; localIdentityEpoch++ }
    LaunchedEffect(identity, fallbackImageUrl) {
        if (fallbackImageUrl.isNotBlank() && image == null) {
            try { image = HomeVehicleImageCache.load(context, fallbackImageUrl) }
            finally { imageLoading = false }
        }
    }
    // 车控只保留三键：寻车（短按普通 / 长按高声）、开关锁（按当前锁车状态二选一）、开坐垫。
    // headLock/headLockState 为真表示整车已关锁，此时应提供「解锁」；否则提供「上锁」。
    val locked = homeTruthy(home, "headLock", "headLockState")
    val seatVisibility = rememberHomeSeatVisibility(vehicle?.vin.orEmpty(), state.demo)
    val controls = CouiRemoteControlPolicy.evaluate(vehicle?.vin.orEmpty(), controlRequests)
    val hornCommand = HomeCommand("horn", R.string.home_horn, COUIIcons.SearchDevice, controls.horn)
    val loudCommand = HomeCommand("loud", R.string.home_loud, COUIIcons.VolumeUp, controls.horn)
    val lockCommand = if (locked) HomeCommand("unlock", R.string.home_unlock, COUIIcons.Unlock, controls.lock)
        else HomeCommand("lock", R.string.home_lock, COUIIcons.Lock, controls.lock)
    val seatCommand = HomeCommand("seat", R.string.home_seat, COUIIcons.Layers, controls.seat)

    /** 从 tires 结果里取一条轮子读数；缺 pressure 就不画那个气泡（原版同样 return ''）。 */
    fun tireRow(pos: String): TireReading? {
        val root = preview?.tires ?: state.responses["tire_monitor"]?.takeIf { it.ok }?.data
        // 真实响应的数组叫 realTimeData；wheels / tireList 是早期猜测，留作兜底。
        val wheels = when (root) {
            is JSONObject -> root.optJSONArray("realTimeData")
                ?: root.optJSONArray("wheels") ?: root.optJSONArray("tireList")
            is JSONArray -> root
            else -> null
        } ?: return null
        // 真实字段是 sensorPosition：1 = 前轮，2 = 后轮（原版 tirehist 的口径）。
        val want = if (pos == "front") 1 else 2
        val row = wheels.couiObjects().firstOrNull { row ->
            homeNumber(row, "sensorPosition")?.toInt() == want
        } ?: return null
        val pressure = homeNumber(row, "tirePressure", "pressure") ?: return null
        return TireReading(
            pressure = pressure,
            temp = homeNumber(row, "tireTemp", "temp", "temperature"),
            level = if (homeNumber(row, "warningType")?.toInt() ?: 0 >= 1) "warn" else "",
        )
    }
    suspend fun doRefresh() {
        selecting = true
        try { repository.refresh() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { snackbar.showSnackbar(context.getString(R.string.home_refresh_failed)) }
        finally { selecting = false }
    }
    fun refresh() {
        if (busy || preview != null) return
        scope.launch { doRefresh() }
    }
    // 统一 helper 负责令牌、跨帧翻转和等待空闲；业务 busy 不再直接驱动手势状态。
    val (refreshing, onPullRefresh) = rememberCouiPullRefresh(busy) { refresh() }
    fun confirm(command: HomeCommand) {
        if (readOnly || preparingConfirmation || confirmation != null || vehicle == null || account == null) return
        if (!CouiRemoteControlPolicy.evaluate(vehicle.vin, repository.controlRequests.value).allows(command.action)) return
        val epoch = localIdentityEpoch
        preparingConfirmation = true
        scope.launch {
            try {
                val captured = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
                if (epoch != localIdentityEpoch || homeIdentity(repository.state.value) != identity || !homeNativeMatches(captured, state)) {
                    snackbar.showSnackbar(context.getString(R.string.home_control_stale))
                    return@launch
                }
                confirmation = HomeConfirmation(command, identity, captured, vehicleName, accountName, ownerName)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { snackbar.showSnackbar(context.getString(R.string.home_control_unknown_result)) }
            finally { preparingConfirmation = false }
        }
    }
    val voltageText = homeUnit(voltage, R.string.home_unit_v)
    val currentText = homeUnit(current, R.string.home_unit_a)
    val totalText = homeUnit(totalKm, R.string.home_unit_km)
    val todayText = homeUnit(todayKm, R.string.home_unit_km)
    val lastDistanceText = homeUnit(lastKm, R.string.home_unit_km)
    val lastDurationText = homeUnit(lastMinutes, R.string.home_unit_min)
    val batteryTitle = stringResource(R.string.home_battery_detail)
    val batteryHint = stringResource(R.string.home_battery_summary, voltageText, currentText)
    val rideTitle = stringResource(R.string.home_ride_detail)
    val rideHint = if (lastKm != null || lastMinutes != null) stringResource(R.string.home_ride_summary, lastDistanceText, lastDurationText)
        else stringResource(R.string.home_ride_hint)
    val tireTitle = stringResource(R.string.home_tire_detail)
    val tireHint = stringResource(R.string.home_tire_hint)
    val chargeTitle = stringResource(R.string.home_charge_detail)
    val chargeHint = stringResource(R.string.home_charge_hint)
    val locationTitle = stringResource(R.string.home_location)
    val entries = remember(batteryTitle, batteryHint, rideTitle, rideHint, tireTitle, tireHint, chargeTitle, chargeHint, locationTitle, locationText, locationVisibility.shown, locationVisibility.toggle, onOpen) {
        listOf(
            CardEntranceItem(batteryTitle, batteryHint, icon = { HomeEntranceIcon(COUIIcons.Info) }, onClick = { onOpen("battery") }),
            CardEntranceItem(rideTitle, rideHint, icon = { HomeEntranceIcon(COUIIcons.MapAlbum) }, onClick = { onOpen("ride") }),
            CardEntranceItem(tireTitle, tireHint, icon = { HomeEntranceIcon(COUIIcons.Tune) }, onClick = { onOpen("tire") }),
            CardEntranceItem(chargeTitle, chargeHint, icon = { HomeEntranceIcon(COUIIcons.Timer) }, onClick = { onOpen("charge") }),
            CardEntranceItem(locationTitle, locationText, type = CardEntranceType.Large,
                icon = { HomeEntranceIcon(COUIIcons.Location) }, onClick = { if (locationVisibility.shown) onOpen("big_map") else locationVisibility.toggle() }),
        )
    }
    // 各页与消息面板共用车辆 + 壁纸未读总数；未核对完时保留消息入口，暂不显示数字。
    val unreadCount = couiVisibleMessageUnread(state)
    val batteryRemoved = vehicle?.let { it.ownerAccountId == state.currentAccountId && state.batteryAlerts[it.vin]?.isRemoved == true } == true
    val anomalyItems = homeAnomalies(home, state, seatVisibility.hidesStatus, batteryRemoved)
    val anomalyCount = anomalyItems.size
    // 只为实际出现的动作预留空间，车名尽量展开，且不会覆盖通知按钮。
    // 尺寸跟随 COUI 组件常量，不能把 40dp 按钮误算成 48dp。
    val actionSlots = if (preview != null) 1 else 3 + (if (anomalyCount > 0) 1 else 0)
    val titleActionInset = 16.dp + IconButtonDefaults.MinWidth * actionSlots +
        TopAppBarDefaults.ActionItemSpacing * (actionSlots - 1)
    // semantics 的 lambda 不是 @Composable，stringResource 必须先在外面取好再塞进去。
    val switchVehicleLabel = stringResource(R.string.home_vehicle_switch)
    CouiPage(
        transparentBackground = LocalRootWallpaper.current,
        // 顶栏默认收起的小标题。标题文字由我们自己画（车名 + COUI 下箭头图标），
        // 这样箭头是正规组件图标而不是难看的文字符号，整块点击区域也够大（用户反馈箭头几乎点不到）。
        title = "",
        modifier = modifier,
        topBarStyle = CouiTopBarStyle.Small,
        topBarContainer = { bar ->
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth()) {
                if (vehicleTheme != VEHICLE_THEME_NINEBOT) bar()
                Row(
                    modifier = Modifier
                        .align(androidx.compose.ui.Alignment.TopStart)
                        // 这一条是叠在 SmallTopAppBar 之上的，自己也要吃状态栏内边距，
                        // 否则会被状态栏压住（整块点击区落到状态栏下面按不到）。
                        .statusBarsPadding()
                        .height(56.dp)
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = titleActionInset)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = state.accounts.isNotEmpty() || state.demo) { vehiclePicker = true }
                        .padding(horizontal = 6.dp)
                        .semantics { contentDescription = switchVehicleLabel },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = vehicleName,
                        style = COUITheme.textStyles.headlineS,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (preview == null) Icon(COUIIcons.ExpandMore, null, Modifier.size(20.dp),
                        tint = COUITheme.colorScheme.labelSecondary)
                }
            }
        },
        snackbarHostState = snackbar.takeIf { appFeedback == null },
        // 首页三页（爱车 / 车辆设置 / 我的）都要能下拉刷新：爱车刷云端车况，另外两页刷各自的数据。
        refreshing = refreshing,
        onRefresh = onPullRefresh.takeUnless { preview != null },
        actions = {
            if (preview != null) {
                CouiPreviewAccountAction { appSettingsSheet = true }
            } else {
            // 消息入口常驻；未读数只控制角标。异常入口仍按实际车况显示。
            if (anomalyCount > 0) {
                HomeBadgedIcon(icon = COUIIcons.Report, count = anomalyCount,
                    description = stringResource(R.string.chf_vehicle_anomalies), warning = true) { alertSheet = true }
            }
            HomeBadgedIcon(icon = COUIIcons.Email, count = unreadCount,
                description = stringResource(if (unreadCount == null) R.string.cmi_messages_pending else R.string.home_topbar_messages)) { messageSheet = true }
            HomeSurfaceIconButton(onClick = { themeSheet = true }) {
                Icon(COUIIcons.Theme, stringResource(R.string.home_topbar_theme))
            }
            HomeSurfaceIconButton(onClick = { appSettingsSheet = true }) {
                Icon(COUIIcons.Settings, stringResource(R.string.home_topbar_settings))
            }
            }
        },
        overlays = {
            CouiBottomSheet(
                show = speedLimitRequest != null,
                title = stringResource(R.string.cui_home_speed_title),
                subtitle = stringResource(R.string.cui_home_speed_hint),
                onDismiss = { if (!enablingSpeedLimit) speedLimitRequest = null },
            ) {
                val expected = speedLimitRequest
                io.github.suqi8.coui.kmp.basic.LoadingButton(
                    text = stringResource(R.string.cui_home_speed_enable), isLoading = enablingSpeedLimit,
                    colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.textButtonColorsPrimary(),
                    enabled = expected != null && !state.demo,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    onClick = {
                        val captured = speedLimitRequest ?: return@LoadingButton
                        if (enablingSpeedLimit) return@LoadingButton
                        enablingSpeedLimit = true
                        scope.launch {
                            try {
                                val answer = repository.saveSetting("71", "1") { homeIdentity(repository.state.value) == captured }
                                if (homeIdentity(repository.state.value) == captured) {
                                    if (answer.ok && answer.data != false) {
                                        speedLimitRequest = null
                                        repository.call("vehicle_set_info")
                                        if (homeIdentity(repository.state.value) != captured) return@launch
                                        snackbar.showSnackbar(context.getString(R.string.cui_home_speed_enabled))
                                    } else snackbar.showSnackbar(context.getString(R.string.cui_home_speed_failed))
                                }
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) {
                                if (homeIdentity(repository.state.value) == captured)
                                    snackbar.showSnackbar(context.getString(R.string.cui_home_speed_failed))
                            } finally { enablingSpeedLimit = false }
                        }
                    },
                )
            }
            // ---- 顶栏四个按钮的底部面板（原版都是 U.sheet，这里统一 OverlayBottomSheet）----
            // 拖动条 + 可拖拽 + 嵌套滚动 + 材质描边，全部按 COUI 17 面板规格。
            CouiBottomSheet(
                show = alertSheet,
                // 这颗图标由「车辆异常」触发（离线/拔电/低电量/坐垫/胎压），标题不能写成「数据更新延迟」。
                title = stringResource(R.string.chf_vehicle_anomalies),
                onDismiss = { alertSheet = false },
            ) {
                // 原版「数据更新延迟 / 异常」面板：逐项列出当前异常与数据新鲜度。
                val items = anomalyItems
                if (items.isEmpty()) {
                    Text(stringResource(R.string.home_alert_none), style = COUITheme.textStyles.bodyM,
                        color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                } else {
                    items.forEach { item ->
                        Text(item, style = COUITheme.textStyles.bodyM,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp))
                    }
                }
            }
            CouiTopBarMessageSheet(
                show = messageSheet,
                state = state,
                repository = repository,
                onDismiss = { messageSheet = false },
            )
            CouiBottomSheet(
                show = themeSheet,
                title = stringResource(R.string.home_topbar_theme),
                // 用户要求：去掉「深浅模式 · 主题色」副标题（下面已有分段标题）。
                onDismiss = { themeSheet = false },
                onDismissFinished = {
                    val route = pendingThemeRoute
                    pendingThemeRoute = null
                    if (route != null) onOpen(route)
                },
            ) {
                // 三段设置：外观模式与莫奈开关、主题色、个性化。
                PreferenceCategory(title = stringResource(R.string.home_theme_mode))
                SegmentButton(
                    items = listOf(
                        stringResource(R.string.home_theme_system),
                        stringResource(R.string.home_theme_light),
                        stringResource(R.string.home_theme_dark),
                    ),
                    selectedIndex = when (themeMode) { "light" -> 1; "dark" -> 2; else -> 0 },
                    onSelectedIndexChange = { index ->
                        val picked = listOf("system", "light", "dark")[index]
                        onThemeModeChanged(picked)
                        onDarkChanged(picked == "dark")
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp),
                )
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    CardListGroup { item {
                        SwitchPreference(
                            title = stringResource(R.string.home_theme_monet),
                            summary = stringResource(R.string.home_theme_monet_hint),
                            checked = monetEnabled,
                            onCheckedChange = onMonetChanged,
                        )
                    } }
                }
                PreferenceCategory(title = stringResource(R.string.home_theme_personal))
                // 用户要求：移除「自定义仪表盘」入口（表盘已不能替换，功能过时）。
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    CardListGroup { item {
                        ArrowPreference(
                            title = stringResource(R.string.home_theme_vehicle_art),
                            summary = stringResource(R.string.home_theme_vehicle_art_hint),
                            // 原版这里是独立的车辆立绘/3D 模型页（app/vehicle-style.js），
                            // 现在接到 vehicle_model 路由。
                            onClick = { pendingThemeRoute = "vehicle_model"; themeSheet = false },
                        )
                    } }
                }
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp)) {
                    CardListGroup { item {
                        ArrowPreference(
                            title = stringResource(R.string.app_custom_wallpaper_title),
                            summary = stringResource(R.string.app_custom_wallpaper_summary),
                            onClick = { pendingThemeRoute = HOME_WALLPAPER_ROUTE; themeSheet = false },
                        )
                    } }
                }
                PreferenceCategory(title = stringResource(R.string.home_theme_color))
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    CardListGroup { item {
                        CouiAccentDropdown(accentKey) { picked ->
                            preferences.edit().putString("accent", picked).apply()
                            onAccentChanged(picked)
                        }
                    } }
                }
            }
            // APP 设置：与「我的」页底部按钮打开的是同一个组件（用户要求统一）。
            CouiAppSettingsSheet(
                show = appSettingsSheet,
                state = state,
                repository = repository,
                onDismiss = { appSettingsSheet = false },
                onOpen = onOpen,
            )
            // 顶栏车辆切换弹出的选择框（原网页 vswitch → 车辆列表弹层）。
            // 列表内容按「车辆显示」偏好过滤（APP 设置里选）：
            //  · 分离模式（separate，默认）：只列当前账号自己的车；
            //  · 聚合模式（aggregate）：同 VIN 只显示一次，车主优先；没有车主的共享车仍显示。
            // 页级订阅 coui_ui；设置页改 acc_mode 后列表立即按新口径重算。
            val pickerVehicles = remember(state.vehicles, state.currentAccountId, displayMode) {
                state.vehiclePickerVehicles(aggregate = displayMode == "aggregate")
            }
            CouiBottomSheet(
                show = vehiclePicker,
                title = stringResource(R.string.home_vehicle_switch),
                // 用户要求：「车辆属主」这行文字不写（属主信息已经进到每个车辆行里）。
                subtitle = null,
                onDismiss = { vehiclePicker = false },
            ) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    CardListGroup {
                        if (pickerVehicles.isEmpty()) {
                            item { BasicComponent(summary = stringResource(R.string.home_no_vehicle)) }
                        }
                        pickerVehicles.forEach { item ->
                            item(key = item.ownerAccountId to item.vin) {
                                // 车辆选择没有编辑需求，用不带 divider 的勾选行（用户要求）；
                                // 点整行即选中，勾选圈同步反映当前车辆。
                                MarkPreference(
                                    checked = item.vin == state.selectedVin && item.ownerAccountId == state.vehicle?.ownerAccountId,
                                    onClick = {
                                        if ((item.vin != state.selectedVin || item.ownerAccountId != state.vehicle?.ownerAccountId) && !busy) {
                                            vehiclePicker = false
                                            confirmation = null
                                            selecting = true
                                            scope.launch {
                                                try { repository.selectVehicle(item.vin, item.ownerAccountId) }
                                                catch (cancelled: CancellationException) { throw cancelled }
                                                catch (_: Exception) { snackbar.showSnackbar(context.getString(R.string.home_refresh_failed)) }
                                                finally { selecting = false }
                                            }
                                        }
                                    },
                                    title = item.name.ifBlank { item.vin },
                                    // 摘要：车架号 + 车主名（用户要求把「车辆属主」写进这一行）；
                                    // 共享车改写成「被共享账号：分享给我的人」，不再只显示自己的账号。
                                    summary = vehicleRowSummary(item, state),
                                    enabled = !busy,
                                )
                            }
                        }
                    }
                }
                Button(
                    onClick = { scope.launch { repository.refreshVehicleLists() } },
                    enabled = !state.vehicleListRefreshing && state.accounts.isNotEmpty() && !state.demo,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 10.dp),
                ) {
                    Text(stringResource(if (state.vehicleListRefreshing) R.string.cvl_refreshing else R.string.cvl_retry))
                }
                // 底部当前车辆信息：原版换车面板下方那块，给出车型 / VIN / 账号 / 里程 / 电量。
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 10.dp)) {
                    CardListGroup {
                        item { BasicComponent(title = stringResource(R.string.home_current_vehicle), summary = vehicleName) }
                        item { BasicComponent(title = stringResource(R.string.home_model),
                            summary = currentModelText(home, vehicle)) }
                        item { BasicComponent(title = "VIN", summary = state.selectedVin) }
                        item {
                            BasicComponent(
                                title = stringResource(
                                    if (vehicle?.isSharedVehicle() == true) R.string.home_shared_from
                                    else R.string.home_account
                                ),
                                // 共享车写「被共享账号」（分享给我的人）；自己的车写账号名，
                                // 属主同名只写一次，避免「A / A」看起来像两个账号。
                                summary = if (vehicle?.isSharedVehicle() == true) {
                                    homeSharedFromText(vehicle)
                                } else if (accountName == ownerName) accountName else "$accountName / $ownerName",
                            )
                        }
                        item { BasicComponent(title = stringResource(R.string.home_total_mileage), summary = totalText) }
                        // 用户要求：电量条目移除（上面 hero 已经有电量，这里重复且没有必要）。
                    }
                }
            }
            // ---- 充电详情面板（原版 chargeSheet）：结论 + 电量曲线 + 读数 ----
            CouiBottomSheet(
                show = chargeSheet,
                title = stringResource(R.string.home_charging),
                subtitle = chargedForMinutes?.let { stringResource(R.string.home_charged_for, homeDuration(it)) },
                onDismiss = { chargeSheet = false },
                onDismissFinished = {
                    if (openHistoryAfterChargeSheet) {
                        openHistoryAfterChargeSheet = false
                        chargeHistorySheet = true
                    }
                },
            ) {
                CouiChargeSheetContent(
                    ledger = chargeLedger,
                    powerW = chargePowerW,
                    tempC = batteryTemp,
                    currentA = chargeCurrentA,
                    chargedForMinutes = chargedForMinutes,
                    soc = soc,
                    onOpenHistory = { openHistoryAfterChargeSheet = true; chargeSheet = false },
                    displayScale = displayScale,
                )
            }
            // 充电记录与电池详情分开：此处只有充电历史及单次记录，不掺健康/OCV。
            CouiChargeHistorySheet(repository, chargeHistorySheet) { chargeHistorySheet = false }
            val frozen = confirmation
            CouiOverlayDialog(
                show = frozen != null,
                title = frozen?.let { stringResource(R.string.home_control_confirm, stringResource(it.command.title)) },
                summary = frozen?.let { stringResource(R.string.home_control_body, it.vehicleName, it.accountName, it.ownerName) },
                onDismissRequest = { confirmation = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.home_cancel)) { confirmation = null },
                    positive = DialogButtonBarAction(stringResource(R.string.home_confirm), recommended = true,
                        enabled = frozen != null && controls.allows(frozen.command.action)) {
                        val pending = confirmation ?: return@DialogButtonBarAction
                        confirmation = null
                        scope.launch {
                            try {
                                val currentState = repository.state.value
                                val matches = withContext(Dispatchers.IO) {
                                    val now = NativeStore.snapshot(context)
                                    now.epoch == pending.session.epoch && now.vehicleEpoch == pending.session.vehicleEpoch &&
                                        NativeStore.sameVehicle(context, pending.session) && homeNativeMatches(now, currentState) &&
                                        (pending.command.action != "seat" || !NativeStore.hideSeatCushionFor(context, now.vin))
                                }
                                if (!matches || pending.identity != homeIdentity(repository.state.value)) {
                                    snackbar.showSnackbar(context.getString(R.string.home_control_stale))
                                    return@launch
                                }
                                val reply = repository.control(pending.command.action, isCurrent = {
                                    pending.identity == homeIdentity(repository.state.value) && NativeStore.receiptState(pending.session) == 1
                                })
                                if (pending.identity != homeIdentity(repository.state.value)) {
                                    snackbar.showSnackbar(context.getString(R.string.home_control_unknown_result))
                                    return@launch
                                }
                                if (!reply.ok || reply.data == false) {
                                    val message = when (reply.code) {
                                        "CONTROL_PENDING" -> R.string.coui_control_pending
                                        "CONTROL_TIMEOUT" -> R.string.coui_control_timeout
                                        else -> R.string.coui_request_failed
                                    }
                                    snackbar.showSnackbar(context.getString(message))
                                    return@launch
                                }
                                val before = repository.state.value.responses["vehicle_home"]
                                repository.refresh()
                                if (pending.identity != homeIdentity(repository.state.value)) {
                                    snackbar.showSnackbar(context.getString(R.string.home_control_unknown_result))
                                    return@launch
                                }
                                val after = repository.state.value.responses["vehicle_home"]
                                snackbar.showSnackbar(context.getString(if (after != null && after.ok && after !== before)
                                    R.string.home_control_readback else R.string.home_control_unconfirmed))
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { snackbar.showSnackbar(context.getString(R.string.home_control_unknown_result)) }
                        }
                    },
                )
            }
        },
    ) {
        if (readOnly) item(key = "preview_notice") { CouiPreviewNotice(previewMode) }
        if (state.demo) item(key = "demo_label") {
            TagView(text = stringResource(R.string.coui_demo), modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp))
        }
        if (account == null && preview == null) {
            item(key = "account_empty") {
                EmptyState(
                    title = stringResource(R.string.home_no_account), subtitle = stringResource(R.string.home_no_account_hint),
                    actionText = stringResource(R.string.home_add_account), onActionClick = { onOpen("accounts") },
                    sizeType = EmptyStateSizeType.Medium,
                    modifier = Modifier.fillMaxWidth().height(300.dp).padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    illustration = { Icon(COUIIcons.Home, null, Modifier.size(72.dp), tint = COUITheme.colorScheme.primary) },
                )
            }
            // 原网页空账号态只有一处说明；这里不再重复一张同文案的说明卡。
        } else if (vehicle == null) {
            item(key = "vehicle_empty") {
                EmptyState(title = stringResource(R.string.home_no_vehicle), subtitle = stringResource(R.string.home_no_vehicle_hint),
                    actionText = stringResource(R.string.home_refresh), onActionClick = { refresh() },
                    modifier = Modifier.fillMaxWidth().height(270.dp).padding(horizontal = 16.dp).padding(bottom = 12.dp))
            }
        } else if (vehicleTheme == VEHICLE_THEME_NINEBOT) {
            item(key = "vehicle_ninebot") {
                val colors = COUITheme.colorScheme
                val frontTire = tireRow("front")
                val rearTire = tireRow("rear")
                val blue = colors.primary
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(vehicleName, modifier = Modifier.weight(1f), style = COUITheme.textStyles.headlineM,
                                    color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Icon(COUIIcons.Info, stringResource(R.string.home_vehicle), Modifier.size(20.dp), tint = colors.labelSecondary)
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(soc?.toInt()?.toString()?.plus("%") ?: "—", style = COUITheme.textStyles.headlineL, color = colors.labelPrimary)
                                    Text(stringResource(R.string.home_battery_ridable) + " " + (rangeDisplay.value?.let { homeFormat(it) } ?: "—") + " " + stringResource(R.string.home_total_mileage_unit),
                                        style = COUITheme.textStyles.bodyM, color = colors.labelSecondary)
                                }
                                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(if (charging) stringResource(R.string.home_charging) else stringResource(R.string.home_vehicle),
                                        style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
                                    Text(if (locked) stringResource(R.string.home_lock_on) else stringResource(R.string.home_lock_off),
                                        style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
                                }
                            }
                            Box(
                                Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)).background(colors.container8),
                            ) {
                                Box(Modifier.fillMaxWidth((soc ?: 0.0).coerceIn(0.0, 100.0).toFloat() / 100f).fillMaxSize().clip(RoundedCornerShape(4.dp)).background(blue))
                            }
                            Box(
                                modifier = Modifier.fillMaxWidth().height(300.dp).homeSurfaceBackground(RoundedCornerShape(18.dp), colors.container8),
                                contentAlignment = Alignment.Center,
                            ) {
                                val artStyle = styleChoice
                                val artBitmap = image
                                // 与几何主题同一套车图回退顺序：预览车图 → 3D/立绘 → 网络车图 → 暂无图片，
                                // 避免韭号主题在没有 3D 素材时只剩一句「暂无车辆图片」。
                                when {
                                    preview != null -> androidx.compose.foundation.Image(
                                        androidx.compose.ui.res.painterResource(R.drawable.widget_car_preview), vehicleName,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    artStyle != null && artStyle.hasVisual -> CouiVehicleArtStage(
                                        style = artStyle, vin = vehicle.vin, modifier = Modifier.fillMaxWidth().height(292.dp),
                                        contentDescription = vehicleName, showStatusOverlay = false, framing = VehicleArtFraming.Centered,
                                        doubleTapIdentity = identity, onDoubleTap = openGaugeFromArt,
                                        retainedSession = LocalHomeVehicleViewerSession.current, active = active,
                                    )
                                    artBitmap != null -> Box(Modifier.fillMaxSize().then(rememberVehicleArtDoubleTapModifier(
                                        listOf(identity, fallbackImageUrl, artBitmap), openGaugeFromArt,
                                    ))) { VehicleArtBitmap(artBitmap, vehicleName, VehicleArtFraming.Hero) }
                                    !styleResolved || imageLoading -> CompProgressIndicator(
                                        type = CompProgressIndicatorType.LargeWithTextVertical,
                                        text = stringResource(R.string.home_loading_image), modifier = Modifier.fillMaxHeight(0.6f),
                                    )
                                    else -> Text(stringResource(R.string.home_vehicle_image_unavailable), style = COUITheme.textStyles.bodyS,
                                        color = colors.labelSecondary)
                                }
                                frontTire?.let { reading -> TireBubble(reading, Modifier.align(Alignment.CenterStart).padding(start = 4.dp), onClick = { onOpen("tire") }) }
                                rearTire?.let { reading -> TireBubble(reading, Modifier.align(Alignment.CenterEnd).padding(end = 4.dp), onClick = { onOpen("tire") }) }
                            }
                            Row(Modifier.fillMaxWidth().height(58.dp).homeSurfaceBackground(RoundedCornerShape(29.dp), colors.container8).padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                NinebotActionIcon("power", blue, Modifier.size(34.dp))
                                Text(stringResource(R.string.home_ninebot_power), style = COUITheme.textStyles.bodyM, color = colors.labelPrimary, modifier = Modifier.weight(1f))
                                Text("›", style = COUITheme.textStyles.headlineM, color = colors.labelSecondary)
                            }
                        }
                    }
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                NinebotActionButton(stringResource(seatCommand.title), "seat", !readOnly && seatCommand.allowed, blue, { confirm(seatCommand) }, Modifier.weight(1f))
                                NinebotActionButton(stringResource(R.string.home_ninebot_power), "power", false, blue, {}, Modifier.weight(1f))
                                NinebotActionButton(stringResource(R.string.home_ninebot_more), "more", false, blue, {}, Modifier.weight(1f))
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                NinebotActionButton(stringResource(R.string.home_ninebot_inductive), "inductive", false, blue, {}, Modifier.weight(1f))
                                NinebotActionButton(stringResource(R.string.home_ninebot_rider), "rider", false, blue, {}, Modifier.weight(1f))
                                NinebotActionButton(stringResource(R.string.home_ninebot_flash), "flash", !readOnly && loudCommand.allowed, blue, { confirm(loudCommand) }, Modifier.weight(1f))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (locationVisibility.shown) {
                            HomeLocationCard(
                                title = stringResource(R.string.home_location), text = locationText, nearbyPresent = nearbyPresent,
                                meta = null, latLng = homeLatLng(home), modifier = Modifier.weight(1f), visibility = locationVisibility,
                                onClick = if (readOnly) null else ({ onOpen("big_map") }),
                            )
                        }
                        HomeRideCard(
                            todayKm = todayKm, monthKm = totalKm, monthMinutes = lastMinutes, avgSpeed = null,
                            days = emptyList(), modifier = Modifier.weight(1f), onClick = { onOpen("ride") },
                        )
                    }
                }
            }
        } else {
            item(key = "vehicle_hero") {
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)
                    .lockHorizontalPagerWhileTouched(onHeroPagerTouchLockChanged)) {
                    // hero 卡内边距按原版 .hero-card（padding: 12px 16px 14px）来：
                    // 外层页面左右留白是 16dp（原版 --gutter: 16px），卡内再收 16dp，
                    // 两者加起来 32dp 才是原版的文字起点。之前卡外 20 + 卡内 20 = 40dp，
                    // 在窄屏上比其它页明显往里缩（用户反馈「两边多出边距」）。
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        // 状态胶囊布局（用户要求）：左侧「在线 / 未充电」，最右「已关锁」，坐垫放右二（已关锁左边）。
                        // 用一条 Row + 中间 weight 撑开：左组靠左、右组靠右，窄屏也不会挤成竖条。
                        val onlineRaw = homeText(home, "onlineStatus").lowercase(Locale.ROOT)
                        val chargeState = homeText(home, "chargeState")
                        val headLock = homeTruthy(home, "headLock", "headLockState")
                        val seatLockRaw = homeText(home, "seatLockState", "seatLock")
                        val seatLock = when (seatLockRaw.lowercase(Locale.ROOT)) {
                            "1", "true" -> true
                            "0", "false" -> false
                            else -> null
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (anomalyItems.isNotEmpty() && preview == null) {
                                HomeStatusTag(
                                    text = stringResource(R.string.chf_anomaly_status),
                                    tone = HomeTagTone.Warn,
                                    modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { alertSheet = true },
                                )
                            } else {
                                HomeStatusTag(text = stringResource(when (onlineRaw) {
                                    "1", "true", "online" -> R.string.home_online
                                    "0", "false", "offline" -> R.string.home_offline
                                    else -> R.string.home_unknown
                                }), tone = when (onlineRaw) {
                                    "1", "true", "online" -> HomeTagTone.Safe
                                    "0", "false", "offline" -> HomeTagTone.Warn
                                    else -> HomeTagTone.Neutral
                                })
                            }
                            HomeStatusTag(text = stringResource(when (chargeState) {
                                "1" -> R.string.home_charging
                                "0", "2" -> R.string.home_not_charging
                                else -> R.string.home_charge_unknown
                            }), tone = if (chargeState == "1") HomeTagTone.Charging else HomeTagTone.Neutral)
                            Spacer(Modifier.weight(1f))
                            if (!seatVisibility.hidesStatus) HomeStatusTag(
                                text = stringResource(when (seatLock) {
                                    true -> R.string.home_seat_locked
                                    false -> R.string.home_seat_unlocked
                                    null -> R.string.home_seat_unknown
                                }),
                                tone = when (seatLock) { true -> HomeTagTone.Safe; false -> HomeTagTone.Warn; else -> HomeTagTone.Neutral },
                            )
                            HomeStatusTag(text = stringResource(if (headLock) R.string.home_lock_on else R.string.home_lock_off),
                                tone = if (headLock) HomeTagTone.Safe else HomeTagTone.Warn)
                        }
                        val front = tireRow("front")
                        val rear = tireRow("rear")
                        val fontScale = LocalDensity.current.fontScale
                        val heroLayout = CouiHomeLayoutPolicy.hero(front != null || rear != null, fontScale)
                        val colors = COUITheme.colorScheme
                        val batteryTint = when (CouiHomeLayoutPolicy.batteryTone(soc, charging)) {
                            CouiHomeLayoutPolicy.BatteryTone.Unknown -> colors.labelTertiary
                            CouiHomeLayoutPolicy.BatteryTone.Charging -> colors.primary
                            CouiHomeLayoutPolicy.BatteryTone.Normal -> colors.primary
                            CouiHomeLayoutPolicy.BatteryTone.Low -> colors.error
                            CouiHomeLayoutPolicy.BatteryTone.Critical -> colors.error
                        }
                        BoxWithConstraints(
                            // 三段行距各收 2dp：4dp 给车图，2dp 给状态胶囊，卡片外高不变。
                            modifier = Modifier.fillMaxWidth().height(heroLayout.stageHeight.dp + 4.dp).clipToBounds(),
                        ) {
                            val artFraction = CouiHomeLayoutPolicy.heroArtWidthFraction(maxWidth.value, fontScale)
                            val readoutWidth = (maxWidth / 2 - 4.dp).coerceAtLeast(0.dp)
                            // 车图独立定高并在展台底部对齐：素材或胎压晚到都不移动展台。
                            Box(Modifier.align(Alignment.TopCenter).height(heroLayout.artHeight.dp + 4.dp)
                                .fillMaxWidth(artFraction), contentAlignment = Alignment.Center) {
                                val heroStyle = styleChoice
                                val bitmap = image
                                when {
                                    preview != null -> androidx.compose.foundation.Image(
                                        androidx.compose.ui.res.painterResource(R.drawable.widget_car_preview), vehicleName,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    !styleResolved || imageLoading -> CompProgressIndicator(
                                        type = CompProgressIndicatorType.LargeWithTextVertical,
                                        text = stringResource(R.string.home_loading_image), modifier = Modifier.fillMaxHeight(0.6f),
                                    )
                                    heroStyle != null && heroStyle.hasVisual -> CouiVehicleArtStage(
                                        style = heroStyle, vin = vehicle.vin, modifier = Modifier.fillMaxSize(),
                                        contentDescription = vehicleName, showStatusOverlay = false,
                                        framing = VehicleArtFraming.Hero,
                                        doubleTapIdentity = identity, onDoubleTap = openGaugeFromArt,
                                        retainedSession = LocalHomeVehicleViewerSession.current, active = active,
                                    )
                                    bitmap != null -> Box(Modifier.fillMaxSize().then(rememberVehicleArtDoubleTapModifier(
                                        listOf(identity, fallbackImageUrl, bitmap), openGaugeFromArt,
                                    ))) { VehicleArtBitmap(bitmap, vehicleName, VehicleArtFraming.Hero) }
                                    else -> EmptyState(title = stringResource(R.string.home_vehicle_image_unavailable),
                                        sizeType = EmptyStateSizeType.Small, modifier = Modifier.fillMaxHeight(0.5f))
                                }
                            }
                            // 读数画在车图之上，并各占自己的半边；大字体时车图会先让位。
                            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(heroLayout.readoutHeight.dp)) {
                                Column(Modifier.align(Alignment.CenterStart).widthIn(max = readoutWidth),
                                    horizontalAlignment = Alignment.Start) {
                                    Text(stringResource(R.string.home_soc), style = COUITheme.textStyles.bodyXS,
                                        color = colors.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Row(verticalAlignment = Alignment.Bottom) {
                                        if (soc != null) {
                                            val socStyle = if (soc % 1.0 == 0.0) COUITheme.textStyles.displayM else COUITheme.textStyles.displayS
                                            if (soc % 1.0 == 0.0) RollingNumber(value = soc.toInt(), rollOnesDigit = true,
                                                style = socStyle, color = batteryTint)
                                            else Text(homeFormat(soc), style = socStyle, color = batteryTint, maxLines = 1)
                                            Text(stringResource(R.string.home_soc_unit), style = COUITheme.textStyles.bodyS,
                                                modifier = Modifier.padding(bottom = 4.dp), color = batteryTint)
                                        } else Text("—", style = COUITheme.textStyles.displayM, color = colors.labelTertiary)
                                    }
                                }
                                val showRange = heroMetric == "range"
                                val shownValue = if (showRange) rangeDisplay.value else voltage
                                val metricLabel = stringResource(if (showRange) R.string.crp_title else R.string.home_voltage)
                                Column(
                                    modifier = Modifier.align(Alignment.CenterEnd)
                                        .widthIn(max = readoutWidth)
                                        .defaultMinSize(minWidth = 64.dp, minHeight = 64.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(enabled = !readOnly) {
                                            heroMetric = CouiHomeInteractionPolicy.nextMetric(heroMetric)
                                            preferences.edit().putString("hero_metric", heroMetric).apply()
                                        }.padding(vertical = 4.dp)
                                        .semantics { contentDescription = context.getString(R.string.cui_home_metric_toggle) },
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.End,
                                ) {
                                    if (heroMetric == "hidden") {
                                        Text("···", style = COUITheme.textStyles.headlineM, color = COUITheme.colorScheme.labelTertiary)
                                    } else {
                                        Text(metricLabel, style = COUITheme.textStyles.bodyXS, color = colors.labelTertiary,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val rangeText = when {
                                            showRange && rangeDisplay.empty -> stringResource(R.string.cb_depleted)
                                            showRange && rangeDisplay.low -> stringResource(R.string.cb_reserve)
                                            shownValue != null -> homeFormat(shownValue, if (showRange) 0 else 1)
                                            else -> "—"
                                        }
                                        Row(verticalAlignment = Alignment.Bottom) {
                                            Text(rangeText, style = if (rangeText.length > 5) COUITheme.textStyles.headlineS else COUITheme.textStyles.displayS,
                                                color = if (shownValue != null || showRange && (rangeDisplay.low || rangeDisplay.empty))
                                                    COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelTertiary, maxLines = 1)
                                            if (shownValue != null && !(showRange && (rangeDisplay.low || rangeDisplay.empty))) {
                                                Text(if (showRange) "km" else stringResource(R.string.home_unit_v),
                                                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                                                    modifier = Modifier.padding(start = 2.dp, bottom = 3.dp))
                                            }
                                        }
                                    }
                                }
                            }
                            // 胎压独占预留带；无读数时不留空白，单轮时仍保留对应左右位置。
                            // 原版胎压气泡是可点的：点开就是该轮的压力/温度历史曲线。
                            // 这里两个气泡都进同一个「胎压监测」页（页面里按前后轮分组看）。
                            val openTire: (() -> Unit)? = if (readOnly) null else ({ onOpen("tire") })
                            if (front != null) TireBubble(front, Modifier.align(Alignment.BottomStart).padding(bottom = 4.dp), openTire)
                            if (rear != null) TireBubble(rear, Modifier.align(Alignment.BottomEnd).padding(bottom = 4.dp), openTire)
                        }
                        // 第一笔 SOC 还没到时保留位置，但不把未知误画成 0%。
                        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))) {
                            if (soc != null) LinearProgressIndicator(progress = (soc / 100.0).toFloat(),
                                modifier = Modifier.fillMaxSize(), height = 6.dp,
                                colors = ProgressIndicatorDefaults.progressIndicatorColors(foregroundColor = batteryTint))
                        }
                        // 底部 meta 行：总里程 · 信号 · 同步时间（原版 hero-meta）。
                        val receivedAt = homeReply?.receivedAt?.takeIf { it > 0 } ?: state.updatedAt.takeIf { it > 0 }
                        val meta = buildList {
                            add(stringResource(R.string.home_total_mileage) + " " + totalText)
                            homeText(home, "signalLevel", "signal").takeIf { it.isNotBlank() }?.let {
                                add(stringResource(R.string.home_signal) + " " + it)
                            }
                            receivedAt?.let {
                                add(stringResource(R.string.home_synced_at, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it))))
                            }
                        }
                        Text(meta.joinToString("  ·  "), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    }
                }
            }
        }
        if (topTip != null) item(key = "app_update_tip") { topTip() }
        if (vehicleTheme != VEHICLE_THEME_NINEBOT && (account != null || preview != null) && vehicle != null) {
            item(key = "vehicle_controls") {
                // 三键车控：寻车（短按普通 / 长按高声）、开关锁（按当前状态二选一）、开坐垫。
                // 不再显示「车辆控制」标题和「部分操作需…」说明（用户明确要求去掉）。
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HomeControlButton(
                        title = stringResource(hornCommand.title),
                        icon = hornCommand.icon,
                        enabled = !readOnly && hornCommand.allowed,
                        onClick = { confirm(hornCommand) },
                        onLongClick = { confirm(loudCommand) },
                        modifier = Modifier.weight(1f),
                    )
                    HomeControlButton(
                        title = stringResource(lockCommand.title),
                        icon = lockCommand.icon,
                        enabled = !readOnly && lockCommand.allowed,
                        onClick = { confirm(lockCommand) },
                        modifier = Modifier.weight(1f),
                    )
                    if (!seatVisibility.hidesOpenAction) HomeControlButton(
                        title = stringResource(seatCommand.title),
                        icon = seatCommand.icon,
                        enabled = !readOnly && seatCommand.allowed,
                        onClick = { confirm(seatCommand) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (!readOnly && externalDevices.telemetryDevice != null) item(key = "external_device") {
                CouiExternalTelemetryCard(externalDevices, onClick = { onOpen("external_devices") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
            }
            // ---- 正在充电卡（原版 charge-card）：只在 chargeState == "1" 时出现 ----
            // 用户要求的版式：算出预计充满时间时，标题只写「充电中」，
            // 预计时间与已充时间一起放到下面那行描述里；算不出来就只留「充电中 · 已充时间 X」。
            if (charging) item(key = "charging") {
                val eta = remember(chargeLedger, state.updatedAt) {
                    chargeLedger.current?.let { chargeEta(it.points) }
                }
                // 版式（用户指定）：算得出预计时间时，标题只放「预计 明天 01:34 充满」，
                // 「充电中，已充时间 X」整句下沉为描述；算不出来时标题回到「充电中」。
                val charged = chargedForMinutes?.let { homeDuration(it) }
                val title = (preview?.eta ?: eta?.atMs)?.let { stringResource(R.string.home_charge_eta_sub, chargeClock(it)) }
                    ?: stringResource(R.string.home_charging)
                val subtitle = charged?.let { stringResource(R.string.home_charge_charging_sub, it) }
                    ?: stringResource(R.string.home_charge_charging_sub_plain)
                HomeChargingCard(
                    title = title,
                    subtitle = subtitle,
                    powerW = chargePowerW,
                    tempC = batteryTemp,
                    currentA = chargeCurrentA,
                    onClick = if (readOnly) null else ({ chargeSheet = true }),
                )
            }
            // ---- 车辆位置 + 最近骑行：原版 .duo 双列卡 ----
            item(key = "duo") {
                BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                val cardWidth = ((maxWidth - 12.dp) / 2).coerceAtLeast(0.dp)
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .height(CouiHomeLayoutPolicy.duoHeight(cardWidth.value, LocalDensity.current.fontScale).dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HomeLocationCard(
                        title = locationTitle, text = locationText, nearbyPresent = nearbyPresent,
                        // 原版 .loc-meta 一行给「时间 更新 · 海拔 x m」。用户反馈海拔多出一行（换行），
                        // 这里把时间压成「时分」再拼，保证整体只占一行；卡片内 meta 也改回单行。
                        meta = listOfNotNull(
                            homeText(home.optJSONObject("location") ?: home, "locationTime", "time", "gpsTime")
                                .takeIf { it.isNotBlank() }?.let { raw ->
                                    // 只保留最后一段（"11/24 14:59" -> "14:59"），避免过长换行。
                                    val short = raw.substringAfterLast(' ').ifBlank { raw }
                                    stringResource(R.string.chf_location_updated, short)
                                },
                            homeNumber(home.optJSONObject("location") ?: home, "altitude")
                                ?.takeIf { locationVisibility.shown }?.let { stringResource(R.string.home_altitude, kotlin.math.round(it).toInt()) },
                        ).joinToString(" · ").takeIf { it.isNotBlank() },
                        latLng = homeLatLng(home).takeIf { locationVisibility.shown },
                        modifier = Modifier.weight(1f),
                        visibility = locationVisibility,
                        // 原版未揭开时先显示位置；揭开后才能进入大地图。
                        onClick = if (readOnly) null else ({ if (locationVisibility.shown) onOpen("big_map") else locationVisibility.toggle() }),
                    )
                    // 真实字段名：vehicle_home 给 rideMileageMonth / avgVelocityMonth，
                    // ride_home 给 rideMileageDay / lastRideMileage / lastRidingTimeUnitMinute。
                    // 之前用的是 todayMile/monthMile/avgSpeed 这类不存在的名字，所以四格全是「—」。
                    HomeRideCard(
                        todayKm = homeNumber(ride, "rideMileageDay") ?: homeNumber(home, "rideMileageDay", "todayMile", "todayKm"),
                        monthKm = homeNumber(home, "rideMileageMonth") ?: homeNumber(home, "monthMile", "monthKm"),
                        monthMinutes = homeNumber(home, "ridingTimeMonthUnitMinute")
                            ?: homeNumber(home, "monthMinutes", "rideMinutes")
                            ?: homeNumber(ride, "ridingTimeMonthUnitMinute"),
                        avgSpeed = homeNumber(home, "avgVelocityMonth") ?: homeNumber(home, "avgSpeed"),
                        // ride_month 的 mileages[]/ridingTimes[] 是按天的最近记录（原版 rm.days 来源）。
                        days = homeRideDays(ride),
                        modifier = Modifier.weight(1f),
                        onClick = if (readOnly) null else ({ onOpen("ride") }),
                    )
                }
                }
            }
            if (!readOnly && !charging && state.vehicle != null) item(key = "last_charge") {
                CouiRecentChargeCard(repository, state, chargeLedger, onOpenHistory = { chargeHistorySheet = true })
            }
            // 页脚只显示版本和更新时间，刷新沿用顶栏入口。
            item(key = "home_footer") {
                val updated = preview?.updatedAt ?: homeReply?.receivedAt?.takeIf { it > 0 } ?: state.updatedAt.takeIf { it > 0 }
                val footer = buildList {
                    // 「演示模式」顶部已有 TagView，页脚不再重复写一次。
                    add("V" + BuildConfig.VERSION_NAME)
                    updated?.let { add(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) + " " + stringResource(R.string.home_updated)) }
                }.joinToString("  ·  ")
                Text(footer, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)
                    .clickable(enabled = !readOnly && state.vehicle != null && !state.demo) {
                        val tapped = CouiHomeInteractionPolicy.versionTap(versionTaps, android.os.SystemClock.elapsedRealtime())
                        versionTaps = tapped.first
                        if (tapped.second) speedLimitRequest = homeIdentity(state)
                    }.padding(vertical = 8.dp),
                    style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            if (state.error.isNotBlank()) item(key = "home_error") {
                val errorTitle = stringResource(R.string.home_error_title)
                val errorPages = remember(errorTitle, state.error) { listOf(CardInstructionPage(title = errorTitle, summary = state.error)) }
                CardInstructionPreference(
                    errorPages,
                    Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp).then(
                        if (LocalRootWallpaper.current) Modifier.homeSurfaceBackground(
                            RoundedCornerShape(io.github.suqi8.coui.kmp.preference.CardInstructionPreferenceDefaults.CornerRadius),
                        ) else Modifier,
                    ),
                    colors = if (LocalRootWallpaper.current) {
                        io.github.suqi8.coui.kmp.preference.CardInstructionPreferenceDefaults.cardInstructionPreferenceColors(
                            containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        )
                    } else io.github.suqi8.coui.kmp.preference.CardInstructionPreferenceDefaults.cardInstructionPreferenceColors(),
                )
            }
        }
        item(key = "home_bottom_inset") { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun HomeEntranceIcon(image: ImageVector) {
    Icon(image, contentDescription = null, modifier = Modifier.size(28.dp), tint = COUITheme.colorScheme.primary)
}

/** 正常和充电状态跟随主题主色，警示使用错误色，未知状态使用中性色。 */
private enum class HomeTagTone { Safe, Charging, Warn, Neutral }

@Composable
private fun HomeStatusTag(text: String, tone: HomeTagTone, modifier: Modifier = Modifier) {
    val colors = COUITheme.colorScheme
    val container = when (tone) {
        HomeTagTone.Safe, HomeTagTone.Charging -> colors.containerThemeHalftone
        HomeTagTone.Warn, HomeTagTone.Neutral -> colors.container8
    }
    val content = when (tone) {
        HomeTagTone.Warn -> colors.error
        HomeTagTone.Neutral -> colors.labelSecondary
        else -> colors.labelPrimary
    }
    TagView(text = text, modifier = modifier, shape = CircleShape,
        colors = TagViewDefaults.tagViewColors(containerColor = container, contentColor = content),
        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp))
}

@Composable
private fun homeUnit(value: Double?, unit: Int): String = if (value == null) stringResource(R.string.home_no_reading)
    else stringResource(R.string.home_number_unit, homeFormat(value), stringResource(unit))

internal fun homeFormat(value: Double, digits: Int = 1) = NumberFormat.getNumberInstance().apply { maximumFractionDigits = digits }.format(value)

/** 固定一位小数（2.0 → "2.0"）。胎压这类读数不能用 maximumFractionDigits —— 它会把 2.0 缩成 2。 */
private fun oneDecimal(value: Double): String = String.format(Locale.ROOT, "%.1f", value)
private fun homeNumber(row: JSONObject, vararg keys: String): Double? = keys.firstNotNullOfOrNull { key ->
    val raw = row.opt(key)
    when (raw) {
        null, JSONObject.NULL -> null
        is Number -> raw.toDouble()
        is String -> raw.trim().takeIf { it.isNotBlank() }?.toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }
}
internal fun homeText(row: JSONObject, vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
    row.opt(key)?.takeUnless { it == JSONObject.NULL || it is JSONObject || it is JSONArray }?.toString()?.takeIf { it.isNotBlank() }
}.orEmpty()
private fun homeTruthy(row: JSONObject, vararg keys: String) = keys.any { homeText(row, it).lowercase(Locale.ROOT) in setOf("1", "true") }
private fun homeIdentity(state: CouiState): List<String> {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    return listOf(state.accountEpoch.toString(), state.vehicleEpoch.toString(), state.currentAccountId, state.account?.token.orEmpty(), state.account?.userid.orEmpty(), state.selectedVin,
        state.vehicle?.ownerAccountId.orEmpty(), owner?.token.orEmpty(), owner?.userid.orEmpty())
}
private fun homeNativeMatches(session: NativeStore.Session, state: CouiState): Boolean {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId } ?: return false
    return session.vehicleReady() && session.accountId == state.currentAccountId && session.token == state.account?.token &&
        session.uid == state.account?.userid && session.vin == state.selectedVin && session.vehicleAccountId == owner.id &&
        session.vehicleToken == owner.token && session.vehicleUid == owner.userid
}


/** 首页车图轮位上的胎压气泡（原版 .tirebub）：毛玻璃小胶囊，压力+单位+温度。 */
private data class TireReading(val pressure: Double, val temp: Double?, val level: String)

@Composable
private fun TireBubble(reading: TireReading, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val colors = COUITheme.colorScheme
    val tone = when (reading.level) {
        "warn", "bad" -> colors.error
        else -> colors.primary
    }
    Row(
        modifier = modifier
            .homeSurfaceBackground(RoundedCornerShape(11.dp), colors.container8)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // 胎压统一一位小数（用户反馈：2.0 不能缩成 2）。
        Text(oneDecimal(reading.pressure), style = COUITheme.textStyles.bodyM, color = tone)
        Text("bar", style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
        reading.temp?.let { Text(homeFormat(it, 0) + "°", style = COUITheme.textStyles.bodyXS, color = colors.labelTertiary) }
    }
}

/** 顶栏图标入口常驻；已确认的正数叠在右上角，未知数量不显示角标。 */
@Composable
private fun HomeBadgedIcon(icon: ImageVector, count: Int?, description: String, warning: Boolean = false, onClick: () -> Unit) {
    val colors = COUITheme.colorScheme
    Box {
        HomeSurfaceIconButton(onClick = onClick) { Icon(icon, description) }
        if (count != null && count > 0) Box(
            modifier = Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-4).dp)
                .defaultMinSize(minWidth = 15.dp, minHeight = 15.dp)
                .clip(CircleShape)
                .background(if (warning) colors.error else colors.primary)
                .padding(horizontal = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (count > 99) "99+" else count.toString(),
                style = COUITheme.textStyles.bodyXS,
                color = if (warning) colors.onError else colors.onPrimary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun NinebotActionIcon(kind: String, tint: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = w * 0.075f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
        when (kind) {
            "seat" -> {
                drawRoundRect(tint, androidx.compose.ui.geometry.Offset(w * .18f, h * .18f), androidx.compose.ui.geometry.Size(w * .64f, h * .24f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * .08f), style = stroke)
                drawLine(tint, androidx.compose.ui.geometry.Offset(w * .28f, h * .44f), androidx.compose.ui.geometry.Offset(w * .72f, h * .44f), strokeWidth = stroke.width)
                drawLine(tint, androidx.compose.ui.geometry.Offset(w * .34f, h * .44f), androidx.compose.ui.geometry.Offset(w * .22f, h * .78f), strokeWidth = stroke.width)
                drawLine(tint, androidx.compose.ui.geometry.Offset(w * .66f, h * .44f), androidx.compose.ui.geometry.Offset(w * .78f, h * .78f), strokeWidth = stroke.width)
            }
            "power" -> {
                drawArc(tint, 35f, 290f, false, style = stroke)
                drawLine(tint, androidx.compose.ui.geometry.Offset(w * .5f, h * .08f), androidx.compose.ui.geometry.Offset(w * .5f, h * .50f), strokeWidth = stroke.width)
            }
            "more" -> {
                listOf(.25f, .5f, .75f).forEach { x -> drawCircle(tint, w * .12f, androidx.compose.ui.geometry.Offset(w * x, h * .5f)) }
            }
            "inductive" -> {
                drawArc(tint, 205f, 130f, false, style = stroke)
                drawArc(tint, 215f, 110f, false, style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke.width, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                drawCircle(tint, w * .08f, androidx.compose.ui.geometry.Offset(w * .5f, h * .5f))
            }
            "rider" -> {
                drawCircle(tint, w * .13f, androidx.compose.ui.geometry.Offset(w * .5f, h * .25f))
                drawArc(tint, 205f, 130f, false, style = stroke)
            }
            else -> {
                drawLine(tint, androidx.compose.ui.geometry.Offset(w * .56f, h * .08f), androidx.compose.ui.geometry.Offset(w * .28f, h * .52f), strokeWidth = stroke.width)
                drawLine(tint, androidx.compose.ui.geometry.Offset(w * .28f, h * .52f), androidx.compose.ui.geometry.Offset(w * .54f, h * .48f), strokeWidth = stroke.width)
                drawLine(tint, androidx.compose.ui.geometry.Offset(w * .54f, h * .48f), androidx.compose.ui.geometry.Offset(w * .38f, h * .92f), strokeWidth = stroke.width)
            }
        }
    }
}

@Composable
private fun NinebotActionButton(title: String, kind: String, enabled: Boolean, tint: androidx.compose.ui.graphics.Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = COUITheme.colorScheme
    Column(modifier = modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled = enabled, onClick = onClick).padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        NinebotActionIcon(kind, if (enabled) tint else colors.labelTertiary, Modifier.size(30.dp))
        Text(title, style = COUITheme.textStyles.bodyXS, color = if (enabled) colors.labelPrimary else colors.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 首页车控键：圆角卡片 + 图标 + 标题，支持长按（寻车长按 = 高声寻车）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeControlButton(
    title: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = COUITheme.colorScheme
    Box(
        modifier = modifier
            .homeSurfaceBackground(RoundedCornerShape(18.dp), colors.cardBackground)
            .combinedClickable(enabled = enabled, onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(icon, null, Modifier.size(24.dp), tint = if (enabled) colors.labelPrimary else colors.labelTertiary)
            Text(title, style = COUITheme.textStyles.bodyS, maxLines = 1,
                color = if (enabled) colors.labelPrimary else colors.labelTertiary)
        }
    }
}

@Composable
internal fun Modifier.homeSurfaceBackground(
    shape: androidx.compose.ui.graphics.Shape,
    defaultColor: androidx.compose.ui.graphics.Color = CardDefaults.defaultColors().color,
): Modifier {
    if (!LocalRootWallpaper.current) return clip(shape).background(defaultColor, shape)
    val config = LocalHomeWallpaperSurface.current
    val backdrop = LocalHomeWallpaperBackdrop.current
    val canBlur = LocalCouiBlurEnabled.current && backdrop != null &&
        io.github.suqi8.coui.kmp.blur.isRuntimeShaderSupported()
    val alpha = if (config.blur && !canBlur) 1f else config.alpha.coerceIn(0f, 1f)
    val material = if (config.blur && canBlur) {
        Modifier.couiMaterialBlur(
            backdrop = requireNotNull(backdrop),
            style = io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults.dialog(COUITheme.colorScheme.isDark).copy(
                mixColor = androidx.compose.ui.graphics.Color.Transparent,
                blendColor = androidx.compose.ui.graphics.Color.Transparent,
            ),
        )
    } else Modifier
    // Dark COUI card colors are translucent white tints. Resolve the theme surface first;
    // replacing the token's alpha directly turns those cards solid white.
    val surface = CardDefaults.defaultColors().color.compositeOver(COUITheme.colorScheme.background)
    return clip(shape)
        .then(material)
        .background(surface.copy(alpha = alpha), shape)
}

@Composable
internal fun HomeSurfaceIconButton(onClick: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit) {
    if (!LocalRootWallpaper.current) {
        IconButton(onClick = onClick, enabled = enabled) { content() }
        return
    }
    IconButton(
        onClick = onClick,
        modifier = Modifier.homeSurfaceBackground(CircleShape),
        enabled = enabled,
        material = false,
        backgroundColor = androidx.compose.ui.graphics.Color.Transparent,
    ) { content() }
}

@Composable
internal fun HomeSurfaceButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minWidth: androidx.compose.ui.unit.Dp = io.github.suqi8.coui.kmp.basic.ButtonDefaults.MinWidth,
    minHeight: androidx.compose.ui.unit.Dp = io.github.suqi8.coui.kmp.basic.ButtonDefaults.MinHeight,
    cornerRadius: androidx.compose.ui.unit.Dp = io.github.suqi8.coui.kmp.basic.ButtonDefaults.CornerRadius,
    colors: io.github.suqi8.coui.kmp.basic.ButtonColors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.buttonColors(),
    insideMargin: PaddingValues = io.github.suqi8.coui.kmp.basic.ButtonDefaults.InsideMargin,
    materialBackdrop: Boolean = true,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val customSurface = LocalRootWallpaper.current
    // ButtonDefaults.CornerRadius uses Dp.Unspecified to request a height-derived capsule.
    // Never pass that NaN sentinel to RoundedCornerShape: Compose resolves it to four NaN px corners.
    val surfaceShape = if (cornerRadius == androidx.compose.ui.unit.Dp.Unspecified) CircleShape else RoundedCornerShape(cornerRadius)
    val surfaceModifier = if (customSurface) modifier.homeSurfaceBackground(surfaceShape) else modifier
    val buttonColors = if (customSurface) colors.copy(
        color = androidx.compose.ui.graphics.Color.Transparent,
        disabledColor = androidx.compose.ui.graphics.Color.Transparent,
        contentColor = COUITheme.colorScheme.labelPrimary,
        disabledContentColor = COUITheme.colorScheme.labelTertiary,
    ) else colors
    Button(
        onClick = onClick, modifier = surfaceModifier, enabled = enabled,
        minWidth = minWidth, minHeight = minHeight, cornerRadius = cornerRadius,
        colors = buttonColors, insideMargin = insideMargin,
        material = if (customSurface) io.github.suqi8.coui.kmp.basic.ButtonMaterial.None else io.github.suqi8.coui.kmp.basic.ButtonMaterial.Auto,
        materialBackdrop = !customSurface && materialBackdrop,
        content = content,
    )
}

@Composable
internal fun HomeSurfaceCard(
    modifier: Modifier = Modifier,
    cornerRadius: androidx.compose.ui.unit.Dp = CardDefaults.CornerRadius,
    insideMargin: PaddingValues = CardDefaults.InsideMargin,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val customSurface = LocalRootWallpaper.current
    val defaults = CardDefaults.defaultColors()
    val cardColors = if (customSurface) defaults.copy(color = androidx.compose.ui.graphics.Color.Transparent) else defaults
    val surfaceModifier = if (customSurface) modifier.homeSurfaceBackground(RoundedCornerShape(cornerRadius)) else modifier
    if (onClick == null) {
        io.github.suqi8.coui.kmp.basic.Card(
            modifier = surfaceModifier,
            cornerRadius = cornerRadius,
            insideMargin = insideMargin,
            colors = cardColors,
        ) { content() }
    } else {
        io.github.suqi8.coui.kmp.basic.Card(
            modifier = surfaceModifier,
            cornerRadius = cornerRadius,
            insideMargin = insideMargin,
            colors = cardColors,
            onClick = onClick,
        ) { content() }
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    HomeSurfaceCard(modifier = modifier, content = content)
}

// ---------------------------------------------------------------------------
// 首页自研卡片：原版 .card（白卡 18px 圆角、11-12px 内边距）在 COUI 主题下没有等价组件，
// 按原版 CSS 规格自己拼，保证留白比例与信息层次一致。
// ---------------------------------------------------------------------------
/** 卡片容器：18px 圆角 + 原版内边距，可点击。 */
@Composable
private fun HomeCardBox(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    // 用 COUI 的 Card 承载，语义色与同页其它卡片一致（自绘 backgroundColor 会和页面底太接近）。
    // 双列共享父 Row 的高度，内容在同一可用高度内布局。
    HomeSurfaceCard(
        modifier = modifier.fillMaxHeight(),
        cornerRadius = 18.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 11.dp),
        onClick = onClick,
    ) { Box(Modifier.fillMaxWidth()) { content() } }
}

/** 双列卡的紧凑标题行；高度随标题字体增加。 */
@Composable
private fun HomeCardHead(icon: ImageVector, title: String,
                         endAction: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 24.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelSecondary)
        Text(title, modifier = Modifier.weight(1f), style = COUITheme.textStyles.bodyM, maxLines = 1, overflow = TextOverflow.Ellipsis)
        endAction?.invoke()
    }
}

/** 指标格：上小标题、下大数值（原版 .tile）。 */
@Composable
private fun HomeTile(k: String, v: String, unit: String? = null, modifier: Modifier = Modifier,
                     valueStyle: androidx.compose.ui.text.TextStyle = COUITheme.textStyles.headlineXS) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // 半宽骑行卡再分两列时，单位放标签避免大字体把数值挤成276…。
        Text(if (unit.isNullOrBlank()) k else if (unit.length >= 4) "$k\n$unit" else "$k · $unit", style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
        Text(v, style = valueStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** 车辆位置卡：卡头 + 吃剩余高度的地图预览 + meta 行（原版 mapbox.sm）。 */
@Composable
private fun HomeLocationCard(
    title: String,
    text: String,
    nearbyPresent: Boolean,
    meta: String?,
    latLng: Pair<Double, Double>?,
    modifier: Modifier = Modifier,
    visibility: CouiMapVisibility,
    onClick: (() -> Unit)?,
) {
    HomeCardBox(modifier = modifier, onClick = onClick) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            HomeCardHead(COUIIcons.Location, title) {
                if (onClick != null) CouiMapPrivacyButton(visibility = visibility, track = false, modifier = Modifier.size(24.dp), compact = true)
            }
            // 真实瓦片底图（原版 .mapbox 用 Leaflet + 高德瓦片）。
            // 有坐标就画地图，坐标缺失才退回文字占位。
            // 地图使用标题和文字以外的剩余空间，双列共享外部高度。
            androidx.compose.foundation.layout.BoxWithConstraints(
                modifier = Modifier.fillMaxWidth().weight(1f).homeSurfaceBackground(RoundedCornerShape(16.dp), COUITheme.colorScheme.container8),
                contentAlignment = Alignment.Center,
            ) {
                val mapHeight = maxHeight
                if (visibility.shown && latLng != null) {
                    // 只放大显示内容，不改变预览框本身的长宽比。
                    // 瓦片就是原版那套高德 webrd（autonavi，见 MapTiles 的 url()）。
                    // zoom 18：实测高德 z19 是空白图（纯黑），18 才有街道与地名；MapTiles 内部也会封顶 18。
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        MapTiles(latitude = latLng.first, longitude = latLng.second, height = mapHeight,
                            zoom = 18, dark = COUITheme.colorScheme.isDark)
                        Icon(COUIIcons.Location, null, Modifier.size(26.dp),
                            tint = COUITheme.colorScheme.primary)
                    }
                } else {
                    Text(text, style = COUITheme.textStyles.bodyS,
                        color = if (nearbyPresent) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary,
                        maxLines = 3, overflow = TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
            if (visibility.shown) CouiTrailingAddress(text)
            // 用户反馈「海拔多出一行」：改成单行（时间已压成时分，整体能放进半宽卡）。
            if (!meta.isNullOrBlank()) Text(meta, style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 地址保留右侧门牌等具体信息；长内容向左溢出并淡出，不改变文字方向。 */
@Composable
private fun CouiTrailingAddress(address: String) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()
        .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(
                androidx.compose.ui.graphics.Color.Transparent, androidx.compose.ui.graphics.Color.Black),
                endX = 18.dp.toPx()), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
        }.clipToBounds()) {
        Text(address, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
            maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
            modifier = Modifier.wrapContentWidth(Alignment.End, unbounded = true).align(Alignment.CenterEnd))
    }
}

/** 最近骑行卡：卡头 + 2×2 指标格（今日/本月/时长/均速）+ 最近 7 天里程柱状图。 */
@Composable
private fun HomeRideCard(
    todayKm: Double?,
    monthKm: Double?,
    monthMinutes: Double?,
    avgSpeed: Double?,
    days: List<Pair<String, Double>> = emptyList(),
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)?,
) {
    HomeCardBox(modifier = modifier, onClick = onClick) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // 2026-11-28 车主指定：最近骑行卡头换 Material Symbols 的 Conversion Path。
            HomeCardHead(CouiMaterialSymbols.ConversionPath, stringResource(R.string.home_recent_ride))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HomeTile(stringResource(R.string.home_today), todayKm?.let { homeFormat(it) } ?: "—", null, Modifier.weight(1f))
                HomeTile(stringResource(R.string.home_this_month), monthKm?.let { homeFormat(it) } ?: "—", null, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // 时长（如 24h32m）比纯数字宽，用小一号字号，避免在半宽格里被省略成「24h3…」。
                HomeTile(stringResource(R.string.home_duration), monthMinutes?.let { homeDurationShort(it) } ?: "—", null, Modifier.weight(1f),
                    valueStyle = COUITheme.textStyles.headlineXS)
                HomeTile(stringResource(R.string.home_avg_speed), avgSpeed?.let { homeFormat(it) } ?: "—", null, Modifier.weight(1f))
            }
            // 原版 U.bars：每格柱高按当日里程占最近 7 天最大值的比例，最后一根是今天。
            if (days.isNotEmpty()) {
                val peak = days.maxOfOrNull { it.second }?.coerceAtLeast(1.0) ?: 1.0
                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    days.forEachIndexed { index, (_, km) ->
                        // 只表达趋势：不画日期标签（用户明确不要），柱子四角全圆。
                        Box(modifier = Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
                            val fraction = (km / peak).toFloat().coerceIn(0.08f, 1f)
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                Box(
                                    Modifier.fillMaxWidth().fillMaxHeight(fraction)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(
                                            if (index == days.lastIndex) COUITheme.colorScheme.primary
                                            else COUITheme.colorScheme.primary.copy(alpha = 0.45f),
                                        ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 把分钟数格式化成原版的「4 小时 14 分」/「13h32m」。 */
@Composable
internal fun homeDuration(minutes: Double): String {
    val total = minutes.toInt().coerceAtLeast(0)
    if (total < 60) return stringResource(R.string.chf_duration_minutes, total)
    val h = total / 60
    val m = total % 60
    return if (m == 0) stringResource(R.string.chf_duration_hours, h)
    else stringResource(R.string.chf_duration_hours_minutes, h, m)
}

/**
 * 顶栏「数据更新延迟 / 异常」面板的内容（原版 openStaleData / openAnomaly）。
 *
 * 原版只认五条明确异常：离线 / 电池拔出 / 电量<20% / 坐垫未锁 / 胎压<1bar；
 * 数据新鲜度单独一条，绝不把「时间不明」当成异常。
 */
@Composable
private fun homeAnomalies(home: org.json.JSONObject, state: CouiState, hideSeatStatus: Boolean, batteryRemoved: Boolean): List<String> {
    val out = mutableListOf<String>()
    val online = homeText(home, "onlineStatus").lowercase(Locale.ROOT)
    if (online in setOf("0", "false", "offline")) out += stringResource(R.string.chf_anomaly_offline)
    if (batteryRemoved) out += stringResource(R.string.chf_anomaly_battery_removed)
    // 电量口径跟首页胶囊一致：车况里真实字段是 bmssoc（soc 是早期猜测，实测为 null），
    // 之前只读 soc 所以「电量低于 20%」永远判不出来。
    val soc = homeNumber(home, "bmssoc", "soc")
    val charging = homeText(home, "chargeState") == "1"
    if (soc != null && soc < 20 && !charging) out += stringResource(R.string.chf_anomaly_low_battery)
    val seatLock = homeText(home, "seatLockState", "seatLock").lowercase(Locale.ROOT)
    if (!hideSeatStatus && seatLock in setOf("0", "false")) out += stringResource(R.string.chf_anomaly_seat)
    // 胎压读数在 tire_monitor.realTimeData 里（车况对象没有 frontPressure/rearPressure 这两个字段），
    // 之前读车况所以「胎压过低」也永远不触发——顶栏那颗异常图标因此永远不亮。
    val tireRoot = state.responses["tire_monitor"]?.takeIf { it.ok }?.data
    val wheels = when (tireRoot) {
        is JSONObject -> tireRoot.optJSONArray("realTimeData")
            ?: tireRoot.optJSONArray("wheels") ?: tireRoot.optJSONArray("tireList")
        is JSONArray -> tireRoot
        else -> null
    }
    val lowTire = wheels?.couiObjects()?.any { row ->
        (homeNumber(row, "tirePressure", "pressure") ?: Double.MAX_VALUE) < 1.0
    } == true
    if (lowTire) out += stringResource(R.string.chf_anomaly_tire)
    return out
}


/** token / 账号 ID 打码：保留头 8 位与尾 4 位（原版 accSub / 账号详情同一口径）。 */
internal fun maskToken(value: String): String = when {
    value.isBlank() -> "—"
    value.length <= 12 -> value
    else -> value.take(8) + "…" + value.takeLast(4)
}


/** 消息面板副标题（原版 msgSheet 的 sub 口径）：未读数 / 最近条数 / 未取到，三者分开说。 */
/** 主题色预设（id → 文案资源）。颜色值在 [accentColor] 里给，供根层 ThemeController 用。 */
internal val accentPresets = listOf(
    "monet" to R.string.home_accent_monet,
    "blue" to R.string.home_accent_blue,
    "cyan" to R.string.home_accent_cyan,
    "teal" to R.string.home_accent_teal,
    "green" to R.string.home_accent_green,
    "lime" to R.string.home_accent_lime,
    "yellow" to R.string.home_accent_yellow,
    "orange" to R.string.home_accent_orange,
    "red" to R.string.home_accent_red,
    "pink" to R.string.home_accent_pink,
    "purple" to R.string.home_accent_purple,
)


/**
 * 从车况里取经纬度。真实响应把坐标放在 `location` 子对象里
 * （location.latitude / location.longitude），不是顶层字段；顶层只作兼容兜底。
 */
private fun homeLatLng(home: org.json.JSONObject): Pair<Double, Double>? {
    val location = home.optJSONObject("location")
    val lat = homeNumber(location ?: home, "latitude", "lat") ?: return null
    val lon = homeNumber(location ?: home, "longitude", "lon", "lng") ?: return null
    return lat to lon
}


/** 更短的时长格式（卡片格子里用）：13h32m / 45m。 */
internal fun homeDurationShort(minutes: Double): String {
    val total = minutes.toInt()
    if (total < 60) return "${total}m"
    val h = total / 60
    val m = total % 60
    return if (m == 0) "${h}h" else "${h}h${m}m"
}


/**
 * 最近 7 天里程柱：milages[] 在 ride_home（ride_month 只有 rideRecordList，没有按日数组）。
 * 取最后 7 个，label 用 MM/dd。
 */
private fun homeRideDays(ride: org.json.JSONObject): List<Pair<String, Double>> {
    val raw = ride.optJSONArray("mileages") ?: return emptyList()
    val values = (0 until raw.length()).mapNotNull { index ->
        when (val v = raw.opt(index)) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        }
    }
    if (values.isEmpty()) return emptyList()
    val tail = values.takeLast(7)
    val today = java.time.LocalDate.now()
    return tail.mapIndexed { index, km ->
        val date = today.minusDays((tail.size - 1 - index).toLong())
        java.time.format.DateTimeFormatter.ofPattern("d").format(date) to km
    }
}

/** 车辆清单自带的车型文案：真实字段是 vehicleType / typeName / type，缺了返回空串。 */
internal fun CouiVehicle.vehicleModelText(): String =
    homeText(raw, "vehicleType", "typeName", "type", "vehicleTypeName")

/** 当前车辆的车型：先读车况（最权威），再退回车辆清单。 */
internal fun currentModelText(home: JSONObject, vehicle: CouiVehicle?): String =
    homeText(home, "typeName", "type", "vehicleType").ifBlank { vehicle?.vehicleModelText().orEmpty() }


/**
 * 账号显示名：默认用「用户名」（当前账号取 user_info 的昵称），不再回退到账号 ID，
 * 也不显示「测试账号」这类内部备注。取不到昵称时才用用户自己填的备注，最后才是占位。
 */
@Composable
internal fun homeAccountLabel(account: CouiAccount, state: CouiState, index: Int = -1): String {
    // 实时档案与持久用户名都只使用已核验身份；未选中账号也能显示已确认名字。
    if (account.id == state.currentAccountId) {
        val profile = state.responses["user_info"]?.let { CouiAccountNamePolicy.username(it, account.userid) }.orEmpty()
        if (profile.isNotBlank()) return profile
    }
    if (account.confirmedName.isNotBlank()) return account.confirmedName
    if (account.id == state.currentAccountId) {
        val legacy = state.responses["account_uid_like"]?.let { reply ->
            val user = reply.obj().optJSONObject("ps0004_01_002_VO") ?: return@let ""
            CouiAccountNamePolicy.username(reply.copy(data = user), account.userid)
        }.orEmpty()
        if (legacy.isNotBlank()) return legacy
    }
    // 备注可能是内部的「测试账号」这类占位名（也可能带空格/后缀），一律不作为显示名；
    // 同样绝不回落到账号 ID。
    val stored = account.name.trim().takeIf {
        it.isNotBlank() && it != account.userid && !it.contains("测试账号")
    }
    if (stored != null) return stored
    return if (index >= 0) stringResource(R.string.chf_account_number, index + 1)
    else stringResource(R.string.chf_account)
}


/**
 * 车辆选择行摘要：车架号 + 车主名（原版换车面板把「属主」单列一行，用户要求并进这一行）。
 * 共享车（别人分享给我的）改成「被共享账号：<分享人>」，语义是「这车不属于当前账号」。
 */
@Composable
private fun vehicleRowSummary(vehicle: CouiVehicle, state: CouiState): String {
    val vinText = vehicle.vin
    return if (vehicle.isSharedVehicle()) {
        "$vinText · " + stringResource(R.string.home_shared_account, homeSharedFromText(vehicle))
    } else {
        val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId }
        val ownerLabel = owner?.let { homeAccountLabel(it, state, state.accounts.indexOfFirst { a -> a.id == it.id }) }
            ?: stringResource(R.string.home_unknown)
        "$vinText · " + stringResource(R.string.home_owner_name, ownerLabel)
    }
}

/** 共享车的来源名：vehicle/list 的 shareNickName 是「分享给我的人」的昵称，缺了写「他人」。 */
@Composable
private fun homeSharedFromText(vehicle: CouiVehicle): String =
    homeText(vehicle.raw, "shareNickName", "shareNick").ifBlank { stringResource(R.string.chf_other_person) }


@Composable
private fun rememberHomeSeatVisibility(vin: String, demo: Boolean): CouiVehicleSettingPolicy.SeatVisibility {
    val context = LocalContext.current
    var mode by remember(context, vin, demo) {
        mutableStateOf(if (vin.isBlank() || demo) CouiVehicleSettingPolicy.SeatVisibility.ShowAll
            else CouiVehicleSettingPolicy.SeatVisibility.fromKey(NativeStore.seatVisibilityFor(context, vin)))
    }
    DisposableEffect(context, vin, demo) {
        val stop = if (vin.isNotBlank() && !demo) {
            val refresh = Runnable {
                mode = CouiVehicleSettingPolicy.SeatVisibility.fromKey(NativeStore.seatVisibilityFor(context, vin))
            }
            NativeStore.observeSeatVisibility(context, refresh).also { refresh.run() }
        } else null
        onDispose { stop?.run() }
    }
    return mode
}

/** 设置页保存车辆样式后立即更新首页，不等待下一次网络刷新。 */
@Composable
internal fun rememberVehicleStyleRevision(): Int {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(CouiVehicleStyle.PREFS, 0) }
    var revision by remember(prefs) { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return revision
}


/** Persist the vehicle-only theme and always publish a change for active Compose screens. */
internal fun saveCouiVehicleTheme(
    preferences: android.content.SharedPreferences,
    picked: String,
) {
    if (preferences.getString("vehicle_theme", VEHICLE_THEME_GEOMETRY) == picked) return
    val nextRevision = preferences.getInt("vehicle_theme_revision", 0) + 1
    preferences.edit()
        .putString("vehicle_theme", picked)
        .putInt("vehicle_theme_revision", nextRevision)
        .apply()
}

/**
 * `coui_ui` 偏好的变更计数：换车面板的过滤口径、主题色等都要在面板里改完就生效，
 * 不能等一次网络刷新。用 prefs 监听（回调即写盘后触发）。
 */
@Composable
internal fun rememberUiPrefsRevision(): Int {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("coui_ui", 0) }
    var revision by remember(prefs) { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return revision
}


/** 显隐状态只保留可见性；真实地址和坐标不会被放进隐藏占位的语义树。 */
internal data class CouiMapVisibility(
    val shown: Boolean,
    val ready: Boolean,
    val busy: Boolean,
    val toggle: () -> Unit,
)

/** 原版 mapPreference：home 与 ride 独立持久化；当前会话每条轨迹保留自己的覆盖。 */
private object CouiLocationPrivacy {
    val revision = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private const val KEY = "zeeho.map-visibility.v1"
    private val mutex = Mutex()
    private var initialRideShown: Boolean? = null
    private val rides = mutableMapOf<List<String>, Boolean>()

    suspend fun read(context: android.content.Context, kind: String, identity: List<String>): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val value = PanelStore.get(context, KEY)
                val saved = value?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
                if (kind == "home") saved.opt("home") == true else {
                    if (initialRideShown == null) initialRideShown = saved.opt("ride") == true
                    rides[identity] ?: (initialRideShown == true)
                }
            }
        }

    suspend fun write(context: android.content.Context, kind: String, identity: List<String>, shown: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                // 读取失败或旧 JSON 损坏时保留原件，不能拿空对象覆盖用户的另一项偏好。
                val snapshot = PanelStore.readState(context, KEY)
                if (!snapshot.available) return@withLock false
                val saved = if (snapshot.value == null) JSONObject()
                    else runCatching { JSONObject(snapshot.value) }.getOrNull() ?: return@withLock false
                saved.put(kind, shown)
                val ok = PanelStore.put(context, KEY, saved.toString())
                if (ok) {
                    if (kind == "ride") rides[identity] = shown
                    revision.value += 1
                }
                ok
            }
        }
}

@Composable
internal fun rememberCouiMapVisibility(kind: String, identity: List<String>): CouiMapVisibility {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val appFeedback = LocalCouiAppFeedback.current
    fun notifySaveFailure() {
        if (appFeedback != null) scope.launch { appFeedback.showSnackbar(context.getString(R.string.cp_save_failed)) }
        else android.widget.Toast.makeText(context, R.string.cp_save_failed, android.widget.Toast.LENGTH_SHORT).show()
    }
    var shown by remember(kind, identity) { mutableStateOf(false) }
    var ready by remember(kind, identity) { mutableStateOf(false) }
    var saving by remember(kind, identity) { mutableStateOf(false) }
    val revision by CouiLocationPrivacy.revision.collectAsState()
    LaunchedEffect(kind, identity, revision) {
        shown = CouiLocationPrivacy.read(context, kind, identity)
        ready = true
    }
    return CouiMapVisibility(shown, ready, saving) {
        if (ready && !saving) {
            val target = !shown
            // 隐藏立即生效；显示则先确认持久化成功，避免保存失败仍意外暴露地图。
            if (!target) shown = false
            saving = true
            scope.launch {
                try {
                    if (CouiLocationPrivacy.write(context, kind, identity, target)) shown = target
                    else notifySaveFailure()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    notifySaveFailure()
                } finally { saving = false }
            }
        }
    }
}

@Composable
internal fun CouiMapPrivacyButton(visibility: CouiMapVisibility, track: Boolean, modifier: Modifier = Modifier, compact: Boolean = false) {
    val label = stringResource(when {
        track && visibility.shown -> R.string.cp_hide_track
        track -> R.string.cp_show_track
        visibility.shown -> R.string.cp_hide_location
        else -> R.string.cp_show_location
    })
    IconButton(
        onClick = visibility.toggle, enabled = visibility.ready && !visibility.busy, modifier = modifier,
        material = false, backgroundColor = androidx.compose.ui.graphics.Color.Transparent,
        minWidth = if (compact) 28.dp else 40.dp, minHeight = if (compact) 28.dp else 40.dp,
    ) {
        Icon(if (visibility.shown) COUIIcons.Hide else COUIIcons.Show, label, Modifier.size(20.dp))
    }
}
