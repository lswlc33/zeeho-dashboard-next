package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.ChipTabRow
import io.github.suqi8.coui.kmp.basic.CompProgressIndicator
import io.github.suqi8.coui.kmp.basic.CompProgressIndicatorType
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SnackbarHost
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalPopupMaterialBlur
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.icon.extended.Layers
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.icon.extended.Lock
import io.github.suqi8.coui.kmp.icon.extended.MapAlbum
import io.github.suqi8.coui.kmp.icon.extended.Pin
import io.github.suqi8.coui.kmp.icon.extended.Send
import io.github.suqi8.coui.kmp.icon.extended.Report
import io.github.suqi8.coui.kmp.icon.extended.SearchDevice
import io.github.suqi8.coui.kmp.icon.extended.Unlock
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 全屏大地图页：原版 `openBigMap / renderBigMap / mapVehiclePanel / navigationSheet` 的原生复刻。
 *
 * 为什么不用 [MapTiles]：那个函数只会拼一张以固定坐标为中心的 3×3 瓦片，既不能拖动也不能缩放，
 * 而原版这块是 Leaflet 全屏交互地图。这里按同一套 Web Mercator 公式自己排瓦片，
 * 手势走 `detectTransformGestures`（单指拖动 + 双指缩放），瓦片仍取原版那套 autonavi 接口。
 *
 * 坐标系口径与网页版一致：车辆坐标直接当 GCJ-02 用（高德瓦片就是 GCJ-02，原版也是这么贴的）；
 * 本机定位来自系统 WGS-84，必须先转 GCJ-02 再上屏，否则会偏 50~500 米。
 */
@Composable
fun CouiBigMapPage(
    state: CouiState,
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val backdrop = rememberPageBackdrop()
    val popupBlur = rememberPopupMaterialBlur(backdrop)

    val home = state.obj("vehicle_home")
    val location = home.optJSONObject("location")
    // 车况接口不返回地址（原网页也是拿坐标去高德逆地理）。只有极核偶尔下发的
    // address/addressName 作为兜底，最终展示优先用逆地理结果，见下方 carAddress。
    val reportAddress = mapText(home, "address").ifBlank { location?.let { mapText(it, "address", "addressName") }.orEmpty() }
    val car = location?.let { loc ->
        val lat = mapNumber(loc, "latitude", "lat")
        val lon = mapNumber(loc, "longitude", "lon", "lng")
        if (lat != null && lon != null && abs(lat) <= 85.05112878 && abs(lon) <= 180.0 && !(lat == 0.0 && lon == 0.0)) {
            MapLatLng(lat, lon)
        } else {
            null
        }
    }

    // 逆地理地址：按坐标查一次，换车/挪动超过一个坐标格才重查（缓存由 CouiAmapRegeo 管）。
    // 失败不显示错误、也不清空——继续用接口兜底地址或坐标，避免页面上出现「地址获取失败」。
    var regeoAddress by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(car?.lat, car?.lon) {
        val target = car ?: return@LaunchedEffect
        regeoAddress = CouiAmapRegeo.address(target.lat, target.lon)
    }
    val carAddress = regeoAddress?.takeIf { it.isNotBlank() } ?: reportAddress

    var modeIndex by rememberSaveable { mutableIntStateOf(MapMode.Car.ordinal) }
    val mode = MapMode.entries[modeIndex.coerceIn(0, MapMode.entries.lastIndex)]
    var center by remember { mutableStateOf(car ?: DEFAULT_CENTER) }
    // 默认 17 级：16 级下一屏能装下好几个街区，用户反馈「看不清车到底在哪」；
    // 17 级刚好能辨认周边街道与路口，又不至于只剩几栋楼。
    var zoom by remember { mutableStateOf(DEFAULT_ZOOM) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }

    // 「我的位置」缓存 5 分钟：手机挪了几公里后还画旧点会让直线距离完全不对（原版 ME_TTL_MS）。
    var me by remember { mutableStateOf<MapLatLng?>(null) }
    var meAt by remember { mutableStateOf(0L) }
    var meLoading by remember { mutableStateOf(false) }
    var meError by remember { mutableStateOf<MapLocateError?>(null) }
    var locateToken by remember { mutableIntStateOf(0) }

    // 本机位置同样查逆地理（用户要求两处都用高德结果）。me 已经是 GCJ-02，可直接查。
    var meAddress by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(me?.lat, me?.lon) {
        val target = me ?: return@LaunchedEffect
        meAddress = CouiAmapRegeo.address(target.lat, target.lon)
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            locateToken++
        } else {
            meLoading = false
            meError = MapLocateError.Permission
        }
    }

    fun requestLocate() {
        meError = null
        if (mapHasFinePermission(context)) locateToken++ else permissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    // 车控确认：与原版 carCmdSheet 一样先问一句，再走 repository.control，并且身份变了就丢弃结果。
    var actionsSheet by remember { mutableStateOf(false) }
    var navSheet by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<MapConfirmation?>(null) }
    var preparing by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }

    LaunchedEffect(locateToken) {
        if (locateToken <= 0) return@LaunchedEffect
        meLoading = true
        meError = null
        when (val result = mapLocateOnce(context)) {
            is MapLocateResult.Ok -> {
                me = result.position
                meAt = SystemClock.elapsedRealtime()
            }
            is MapLocateResult.Failed -> meError = result.error
        }
        meLoading = false
    }

    // 只在切到「我的位置/两个都看」时自动取一次（原版 openBigMap 同一时机）。
    // 单独一个 effect、key 只有 mode：否则视野/坐标变化会反复重启它，权限框会被连环弹。
    LaunchedEffect(mode) {
        if (mode != MapMode.Car && !mapMeFresh(me, meAt) && !meLoading) requestLocate()
    }

    LaunchedEffect(mode, car, me, viewport) {
        if (viewport.width <= 0 || viewport.height <= 0) return@LaunchedEffect
        // 视野跟随点集：原版每次重渲染都会按当前点集重新 fitBounds，这里保持同一行为。
        when (mode) {
            MapMode.Car -> car?.let { center = it; zoom = DEFAULT_ZOOM }
            MapMode.Me -> me?.let { center = it; zoom = DEFAULT_ZOOM }
            MapMode.Both -> when {
                car != null && me != null -> {
                    val (fitCenter, fitZoom) = mapFitTwoPoints(car, me!!, viewport)
                    center = fitCenter
                    zoom = fitZoom
                }
                car != null -> { center = car; zoom = DEFAULT_ZOOM }
                me != null -> { center = me!!; zoom = DEFAULT_ZOOM }
            }
        }
    }

    val vehicleName = state.vehicle?.name?.ifBlank { mapText(home, "vehicleName") }?.ifBlank { state.selectedVin }
        ?: stringResource(R.string.home_vehicle)
    val accountName = state.account?.name?.ifBlank { state.account?.userid.orEmpty() } ?: stringResource(R.string.home_unknown)
    val ownerName = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
        ?.let { it.name.ifBlank { it.userid } } ?: stringResource(R.string.home_unknown)
    val identity = mapIdentity(state)
    // 原版 mapVehiclePanel 会按车辆的「隐藏座桶」设置整格去掉，而不是置灰：
    // 有些车主（扶手箱版）根本没这个机构，留一格按不动的按钮只会误导。
    val hideSeat = state.selectedVin.isNotEmpty() && NativeStore.hideSeatCushionFor(context, state.selectedVin)
    val commands = remember(state.selectedVin, home.length(), hideSeat) {
        listOfNotNull(
            MapCommand("unlock", R.string.map_action_unlock, COUIIcons.Unlock,
                mapTruthy(home, "supportNetworkUnlock", "supportUnlock") || mapCapability(state, "ON_AND_OFF")),
            MapCommand("lock", R.string.map_action_lock, COUIIcons.Lock,
                mapTruthy(home, "supportNetworkUnlock", "supportUnlock") || mapCapability(state, "ON_AND_OFF")),
            MapCommand("horn", R.string.map_action_horn, COUIIcons.SearchDevice,
                mapTruthy(home, "loudlySearchCar") || mapCapability(state, "LOUDLY_SEARCH_CAR")),
            if (hideSeat) null else MapCommand("seat", R.string.map_action_seat, COUIIcons.Layers,
                mapTruthy(home, "openCushionFlag")),
        )
    }
    val busy = state.busy || preparing || sending

    /** 打开确认框前先按原版口径核对身份；不再用点击瞬间的身份去发指令。 */
    fun prepare(command: MapCommand) {
        if (busy || !command.allowed) return
        val vehicle = state.vehicle ?: return
        val account = state.account ?: return
        val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return
        val capturedIdentity = identity
        preparing = true
        scope.launch {
            try {
                val session = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
                if (mapIdentity(repository.state.value) != capturedIdentity || !mapNativeMatches(session, state)) {
                    snackbar.showSnackbar(context.getString(R.string.home_control_stale))
                    return@launch
                }
                confirmation = MapConfirmation(command, capturedIdentity, session, vehicleName, accountName, ownerName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snackbar.showSnackbar(context.getString(R.string.home_control_unknown_result))
            } finally {
                preparing = false
            }
        }
    }

    val dash = stringResource(R.string.map_dash)
    val meStatus = when {
        meLoading -> stringResource(R.string.map_locating)
        meError != null -> stringResource(R.string.map_locate_failed)
        me != null -> stringResource(R.string.map_here)
        else -> dash
    }
    val distanceText = if (mode == MapMode.Both && car != null && me != null) {
        val meters = mapDistanceMeters(car, me!!)
        if (meters < 1000) {
            stringResource(R.string.map_distance_meters, meters.roundToInt().toString())
        } else {
            stringResource(R.string.map_distance_km, String.format(Locale.ROOT, "%.1f", meters / 1000.0))
        }
    } else {
        null
    }
    val locateErrorText = meError?.let { error ->
        when (error) {
            MapLocateError.Permission -> stringResource(R.string.map_locate_permission, stringResource(R.string.app_name))
            MapLocateError.NoService -> stringResource(R.string.map_locate_no_service)
            MapLocateError.Unsupported -> stringResource(R.string.map_locate_unsupported)
            is MapLocateError.Timeout -> stringResource(R.string.map_locate_timeout, error.seconds)
            is MapLocateError.Other -> stringResource(R.string.map_locate_error, error.message)
        }
    }

    Box(modifier.fillMaxSize()) {
        // 布局（2026-11-24 用户反馈重做）：页面就是「顶栏 + 地图」两段。
        // 地图占满顶栏以下的全部高度（不再固定 380dp 再留一大片空白），左右与内容区同一 12dp 边距；
        // 车辆/本机信息卡叠在地图底部的毛玻璃上，不再把地图往下挤。
        // 页面仍录进 backdrop，底部面板与对话框的毛玻璃才有采样源。
        CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
            Box(
                Modifier.fillMaxSize()
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                    .background(COUITheme.colorScheme.background),
            ) {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    // 顶部导航栏：返回 + 三段切换，高度固定，不抢地图空间。
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(COUIIcons.Back, stringResource(R.string.coui_back), tint = COUITheme.colorScheme.labelPrimary)
                        }
                        io.github.suqi8.coui.kmp.basic.TabRowWithContour(
                            tabs = listOf(
                                stringResource(R.string.map_mode_car),
                                stringResource(R.string.map_mode_me),
                                stringResource(R.string.map_mode_both),
                            ),
                            selectedTabIndex = modeIndex,
                            onTabSelected = { modeIndex = it },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    // 地图区：weight(1f) 吃掉剩余全部高度，底部只留导航栏安全区。
                    Box(
                        Modifier.weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .navigationBarsPadding()
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (COUITheme.colorScheme.isDark) MAP_BACKGROUND_DARK else MAP_BACKGROUND),
                    ) {
                        MapCanvas(
                            center = center,
                            zoom = zoom,
                            viewport = viewport,
                            // 原版的点集是按模式筛的：只看我时不画车辆，只看车时不画我。
                            car = if (mode == MapMode.Me) null else car,
                            me = if (mode == MapMode.Car) null else me,
                            onViewportChange = { nextCenter, nextZoom -> center = nextCenter; zoom = nextZoom },
                            onCarTap = { if (car != null) actionsSheet = true },
                            modifier = Modifier.fillMaxSize().onSizeChanged { viewport = it },
                        )

                        // 底部信息层：定位失败/定位中的提示 + 距离 + 车辆/本机卡片，
                        // 叠在地图下缘的一层半透明底上（不铺满全宽、不挤地图）。
                        // 之所以要底色：卡片之间的距离文案直接压在瓦片上会看不清。
                        // 底部信息层：定位失败/定位中的提示 + 距离 + 车辆/本机卡片，
                        // 叠在地图下缘的一层底上（不铺满全宽、不挤地图）。
                        // 底色必须**不透明**：之前用 82% 半透明，下面的地图地名会透出来，
                        // 看起来像「地图渲染重影/双字」（用户反馈）。现在实心底色盖住。
                        Column(
                            Modifier.align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .background(
                                    COUITheme.colorScheme.background,
                                    RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                                )
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            when {
                                locateErrorText != null -> MapNoticeCard(
                                    text = locateErrorText,
                                    showRetry = true,
                                    showSettings = meError == MapLocateError.Permission,
                                    onRetry = { requestLocate() },
                                    onSettings = { mapOpenAppSettings(context) },
                                )
                                mode != MapMode.Car && meLoading -> MapNoticeCard(
                                    text = stringResource(R.string.map_locating),
                                    showRetry = false,
                                    showSettings = false,
                                    loading = true,
                                    onRetry = {},
                                    onSettings = {},
                                )
                                mode != MapMode.Car && car == null && me == null -> MapNoticeCard(
                                    text = stringResource(R.string.map_no_points),
                                    showRetry = false,
                                    showSettings = false,
                                    onRetry = {},
                                    onSettings = {},
                                )
                            }
                            if (distanceText != null) {
                                Text(distanceText, style = COUITheme.textStyles.bodyS, maxLines = 1,
                                    color = COUITheme.colorScheme.labelSecondary,
                                    modifier = Modifier.padding(horizontal = 4.dp))
                            }
                            if (mode != MapMode.Me) {
                                MapVehicleCard(
                                    address = carAddress.ifBlank { stringResource(R.string.map_address_return) },
                                    latitude = car?.let { mapCoordinate(it.lat) } ?: dash,
                                    longitude = car?.let { mapCoordinate(it.lon) } ?: dash,
                                    canRecenter = car != null,
                                    onRecenter = {
                                        car?.let {
                                            center = it
                                            zoom = max(zoom, DEFAULT_ZOOM)
                                        }
                                    },
                                    // 用户要求：右侧一个不带文字的导航按钮，点了直接进导航面板。
                                    onNavigate = car?.let { _ -> { navSheet = true } },
                                )
                            }
                            if (mode != MapMode.Car) {
                                MapHereCard(
                                    status = meStatus,
                                    address = meAddress,
                                    latitude = me?.let { mapCoordinate(it.lat) } ?: dash,
                                    longitude = me?.let { mapCoordinate(it.lon) } ?: dash,
                                )
                            }
                        }
                    }
                }
                SnackbarHost(
                    state = snackbar,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp),
                )
            }
        }

        // 浮层放在录制层之外：面板与对话框采样的是"页面本身"而不是自己。
        CompositionLocalProvider(
            LocalPageBackdrop provides backdrop,
            LocalPopupMaterialBlur provides popupBlur,
        ) {
            CouiBottomSheet(
                show = actionsSheet,
                title = stringResource(R.string.map_vehicle_actions),
                onDismiss = { actionsSheet = false },
            ) {
                if (state.demo) {
                    Text(
                        text = stringResource(R.string.coui_demo_readonly),
                        style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp),
                    )
                }
                MapActionGrid(
                    actions = listOf(MapActionTile(R.string.map_action_navigate, COUIIcons.Location, car != null, null)) +
                        commands.map { MapActionTile(it.titleRes, it.icon, it.allowed && !state.demo && !busy, it) },
                    onNavigate = {
                        actionsSheet = false
                        navSheet = true
                    },
                    onCommand = { command ->
                        actionsSheet = false
                        prepare(command)
                    },
                )
                if (commands.any { !it.allowed }) {
                    Text(
                        text = stringResource(R.string.home_control_disabled),
                        style = COUITheme.textStyles.bodyXS,
                        color = COUITheme.colorScheme.labelSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 12.dp),
                    )
                }
            }

            CouiBottomSheet(
                show = navSheet,
                title = stringResource(R.string.map_nav_title),
                onDismiss = { navSheet = false },
            ) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    CardListGroup {
                        mapNavigationProviders.forEach { provider ->
                            item {
                                BasicComponent(
                                    title = stringResource(provider.titleRes),
                                    startAction = {
                                        Icon(provider.icon, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.primary)
                                    },
                                    onClick = {
                                        navSheet = false
                                        val target = car
                                        if (target == null) {
                                            scope.launch { snackbar.showSnackbar(context.getString(R.string.map_nav_no_position)) }
                                        } else {
                                            mapLaunchNavigation(context, provider, target, carAddress) {
                                                scope.launch { snackbar.showSnackbar(context.getString(R.string.map_nav_unavailable)) }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        val frozen = confirmation
        CouiOverlayDialog(
            show = frozen != null,
            title = frozen?.let { stringResource(R.string.home_control_confirm, stringResource(it.command.titleRes)) },
            summary = frozen?.let {
                if (state.demo) stringResource(R.string.coui_demo_readonly)
                else stringResource(R.string.home_control_body, it.vehicleName, it.accountName, it.ownerName)
            },
            onDismissRequest = { if (!sending) confirmation = null },
        ) {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.home_cancel), enabled = !sending) { confirmation = null },
                positive = DialogButtonBarAction(stringResource(R.string.home_confirm), enabled = frozen != null && !busy) {
                    val pending = confirmation ?: return@DialogButtonBarAction
                    confirmation = null
                    sending = true
                    scope.launch {
                        try {
                            val currentState = repository.state.value
                            val matches = withContext(Dispatchers.IO) {
                                val now = NativeStore.snapshot(context)
                                now.epoch == pending.session.epoch && now.vehicleEpoch == pending.session.vehicleEpoch &&
                                    NativeStore.sameVehicle(context, pending.session) && mapNativeMatches(now, currentState)
                            }
                            if (!matches || pending.identity != mapIdentity(repository.state.value)) {
                                snackbar.showSnackbar(context.getString(R.string.home_control_stale))
                                return@launch
                            }
                            val reply = repository.control(pending.command.action)
                            if (pending.identity != mapIdentity(repository.state.value)) {
                                snackbar.showSnackbar(context.getString(R.string.home_control_unknown_result))
                                return@launch
                            }
                            if (!reply.ok || reply.data == false) {
                                snackbar.showSnackbar(context.getString(R.string.home_control_failed,
                                    reply.message.ifBlank { context.getString(R.string.home_control_unknown_result) }))
                                return@launch
                            }
                            val before = repository.state.value.responses["vehicle_home"]
                            repository.refresh()
                            if (pending.identity != mapIdentity(repository.state.value)) {
                                snackbar.showSnackbar(context.getString(R.string.home_control_unknown_result))
                                return@launch
                            }
                            val after = repository.state.value.responses["vehicle_home"]
                            snackbar.showSnackbar(context.getString(if (after != null && after.ok && after !== before) {
                                R.string.home_control_readback
                            } else {
                                R.string.home_control_unconfirmed
                            }))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            snackbar.showSnackbar(context.getString(R.string.home_control_unknown_result))
                        } finally {
                            sending = false
                        }
                    }
                },
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 地图画布：可拖动/可缩放的瓦片底图 + 两个标记
// ---------------------------------------------------------------------------

/**
 * 瓦片地图。所有几何量都用「归一化世界坐标」（0..1）表达：
 * `screen = viewportCenter + (norm - centerNorm) * scale`，`scale = 256 * 2^zoom`。
 * 拖动只改 centerNorm、缩放只改 scale，不必关心整型瓦片层级在插值时的跳变。
 */
@Composable
private fun MapCanvas(
    center: MapLatLng,
    zoom: Float,
    viewport: IntSize,
    car: MapLatLng?,
    me: MapLatLng?,
    onViewportChange: (MapLatLng, Float) -> Unit,
    onCarTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scale = TILE_PX * 2.0.pow(zoom.toDouble())
    // 关键（用户反馈放大后整屏黑）：高德在 19/20 级并不总是有可用瓦片，直接按 zoom 取瓦片会拿到空白→黑屏。
    // 这里把「取瓦片层级」封顶到 18，超过 18 后不再请求新层级，而是用 mapVisibleTiles 里
    // tilePx = scale / 2^tileZoom 把 18 级瓦片放大显示（缩放放大已有瓦片，而不是加载新瓦片）。
    val tileZoom = zoom.roundToInt().coerceIn(TILE_MIN_ZOOM, TILE_FETCH_MAX)
    // 深色开关进缓存 key：瓦片在下载时就已经按主题改好像素，深浅两版互不覆盖。
    val dark = COUITheme.colorScheme.isDark
    // 地图源做成可观察状态：用户切源后这里立刻重组并重新取图（以前写 SharedPreferences 但地图不读）。
    val provider = rememberMapProvider()
    val staticMode = provider == CouiMapProvider.AMAP2
    // 静态图模式下的「当前这张图」：拖动/缩放期间它保持不变，靠下面的偏移公式跟手，
    // 只有手势停下 300ms 才去请求新的——静态图接口不适合每帧调用。
    var staticShot by remember(provider) { mutableStateOf<AmapStaticMapShot?>(null) }
    // 静态图请求失败（没网/额度/key 异常）时回退瓦片，保证地图不会整块空掉或发黑。
    var staticFailed by remember(provider) { mutableStateOf(false) }
    // 瓦片始终作为「底层补位」：静态图还在路上、拖动跑出旧图范围、或者静态图请求失败时，
    // 底下永远有东西撑着，地图不会出现空白/黑块。瓦片本身走全局 LruCache，来回拖不重复下载。
    val tiles = remember(center.lat, center.lon, zoom, tileZoom, viewport) {
        mapVisibleTiles(center, scale, tileZoom, viewport)
    }
    LaunchedEffect(tiles, dark) { BigMapTileCache.ensure(tiles, dark) }

    // 静态图取图时机统一收敛在这里：进入页面/切源/定位跳转/拖动停手后的静默期。
    // LaunchedEffect 的 key 一变就取消上一个、重新计时，天然就是「停手 300ms」的防抖。
    LaunchedEffect(provider, center.lat, center.lon, zoom, viewport, dark) {
        if (!staticMode || viewport.width <= 0 || viewport.height <= 0) return@LaunchedEffect
        // 首张图（进页面/刚切到 amap2）不等：用户盯着空白地图等 300ms 会以为坏了。
        if (staticShot != null) delay(STATIC_DEBOUNCE_MS)
        val request = AmapStaticMap.request(zoom, viewport.width, viewport.height)
        // 整体切 IO：取图与逐像素暗化都不能占主线程。取消（手势继续）会以 CancellationException
        // 传播出去，effect 直接结束——不会被误判成「请求失败」而闪回瓦片。
        val next = withContext(Dispatchers.IO) {
            AmapStaticMap.shot(center.lat, center.lon, request.zoom, request.widthPx, request.heightPx, dark)
        }
        if (next != null) {
            staticShot = next
            staticFailed = false
        } else if (staticShot == null) {
            // 真失败（没网/额度/key 异常）且连一张旧图都没有：回退瓦片，不让地图空着。
            staticFailed = true
        }
        // 已有旧图时失败就静静留着旧图，等下次手势或切源再试，避免样式来回跳。
    }

    val latestCenter = rememberUpdatedState(center)
    val latestZoom = rememberUpdatedState(zoom)
    val latestViewport = rememberUpdatedState(viewport)
    val latestOnChange = rememberUpdatedState(onViewportChange)

    Box(modifier) {
        // 高德栅格瓦片只有白天样式。深色下的原版用 CSS filter 反相（invert + hue-rotate(180deg)
        // + 压亮度/对比度/饱和度）。Compose 的 ColorFilter 在目标机型上不稳定（用户实测无效），
        // 所以改由 BigMapTileCache / AmapStaticMap 在下载后逐像素处理，这里只画处理好的位图。
        val shot = staticShot
        // 位图包装只做一次：拖动时每帧都 asImageBitmap() 会白白多分配对象。
        val shotImage = remember(shot) { shot?.bitmap?.asImageBitmap() }
        // 绘制顺序：底色 → 瓦片（补位）→ 静态图（静态模式且取到图时）。两层叠着画，
        // 静态图还在路上或被防抖挡住时看到的是瓦片，永远不会出现空白/黑块。
        Canvas(Modifier.fillMaxSize()) {
            drawRect(if (dark) MAP_BACKGROUND_DARK else MAP_BACKGROUND)
            // 在绘制期读一次版本号：新瓦片到达时只重绘，不重组整页。
            @Suppress("UNUSED_EXPRESSION")
            BigMapTileCache.version()
            for (tile in tiles) {
                val image = BigMapTileCache.peek(tile.z, tile.x, tile.y, dark) ?: continue
                drawImage(
                    image = image,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(image.width, image.height),
                    dstOffset = IntOffset(tile.left, tile.top),
                    dstSize = IntSize(tile.width, tile.height),
                )
            }
            // 静态图叠在瓦片之上（静态模式且取到图时），失败就当它不存在，直接露出瓦片。
            if (staticMode && shot != null && shotImage != null && !staticFailed) {
                val shotScale = TILE_PX * 2.0.pow(shot.zoom.toDouble())
                // 这张图的地理中心落在屏幕的哪里（当前位置已包含拖动/缩放后的 center）。
                val shotScreenX = size.width / 2f +
                    ((mapNormX(shot.lon) - mapNormX(center.lon)) * scale).toFloat()
                val shotScreenY = size.height / 2f +
                    ((mapNormY(shot.lat) - mapNormY(center.lat)) * scale).toFloat()
                // image 的像素是「请求 size × scale2」的 2 倍图，地理覆盖是 size 个地图像素；
                // 所以屏幕尺寸 = size × (当前 scale / shot.zoom 的 scale)，正好 1:1 不糊。
                val zoomRatio = scale / shotScale
                val dstW = (shot.widthPx * zoomRatio).roundToInt()
                val dstH = (shot.heightPx * zoomRatio).roundToInt()
                drawImage(
                    image = shotImage,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(shot.bitmap.width, shot.bitmap.height),
                    dstOffset = IntOffset((shotScreenX - dstW / 2f).roundToInt(), (shotScreenY - dstH / 2f).roundToInt()),
                    dstSize = IntSize(dstW, dstH),
                )
            }
        }

        // 手势层在地图之上、标记之下：拖动/缩放不会被标记挡住，标记又优先吃掉自己的点击。
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures(panZoomLock = true) { centroid, pan, gestureZoom, _ ->
                        val currentCenter = latestCenter.value
                        val currentZoom = latestZoom.value
                        val size = latestViewport.value
                        if (size.width <= 0 || size.height <= 0) return@detectTransformGestures
                        val oldScale = TILE_PX * 2.0.pow(currentZoom.toDouble())
                        // 内容跟手走，所以中心点朝反方向移动。
                        val panned = MapLatLng(
                            lat = mapLatOfNorm(mapNormY(currentCenter.lat) - pan.y / oldScale),
                            lon = mapLonOfNorm(mapNormX(currentCenter.lon) - pan.x / oldScale),
                        )
                        val nextZoom = (currentZoom + log2(gestureZoom.toDouble()).toFloat()).coerceIn(MIN_ZOOM, MAX_ZOOM)
                        latestOnChange.value(
                            mapZoomAround(panned, currentZoom, nextZoom, centroid.x - size.width / 2.0, centroid.y - size.height / 2.0),
                            nextZoom,
                        )
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { tap ->
                        val currentCenter = latestCenter.value
                        val currentZoom = latestZoom.value
                        val size = latestViewport.value
                        if (size.width <= 0 || size.height <= 0) return@detectTapGestures
                        val nextZoom = min(currentZoom + 1f, MAX_ZOOM)
                        latestOnChange.value(
                            mapZoomAround(currentCenter, currentZoom, nextZoom, tap.x - size.width / 2.0, tap.y - size.height / 2.0),
                            nextZoom,
                        )
                    })
                },
        )

        if (viewport.width > 0 && viewport.height > 0) {
            val originX = viewport.width / 2.0 - mapNormX(center.lon) * scale
            val originY = viewport.height / 2.0 - mapNormY(center.lat) * scale
            car?.let { point ->
                MapMarker(
                    x = (originX + mapNormX(point.lon) * scale).roundToInt(),
                    y = (originY + mapNormY(point.lat) * scale).roundToInt(),
                    label = stringResource(R.string.map_vehicle_label),
                    dotColor = MARKER_CAR,
                    onClick = onCarTap,
                )
            }
            me?.let { point ->
                MapMarker(
                    x = (originX + mapNormX(point.lon) * scale).roundToInt(),
                    y = (originY + mapNormY(point.lat) * scale).roundToInt(),
                    label = stringResource(R.string.map_me_label),
                    dotColor = MARKER_ME,
                    onClick = null,
                )
            }
        }
    }
}

/**
 * 标记：上方小标签 + 白边彩色圆点（原版 Leaflet circleMarker + tooltip 的样子）。
 * 车辆标记可点，点开操作面板；我的标记只展示（原版也是只有车辆标记挂面板）。
 */
@Composable
private fun MapMarker(
    x: Int,
    y: Int,
    label: String,
    dotColor: Color,
    onClick: (() -> Unit)?,
) {
    val colors = COUITheme.colorScheme
    Box(
        modifier = Modifier
            .offset {
                val w = MARKER_WIDTH.roundToPx()
                val h = MARKER_HEIGHT.roundToPx()
                IntOffset(x - w / 2, y - h)
            }
            .size(MARKER_WIDTH, MARKER_HEIGHT)
            .then(
                if (onClick != null) Modifier.pointerInput(onClick) {
                    detectTapGestures { onClick() }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (onClick != null) {
                Text(
                    text = label,
                    style = COUITheme.textStyles.bodyXS,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(colors.card)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
            Box(
                modifier = Modifier.size(12.dp).clip(CircleShape).background(Color.White),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 底部卡片与提示卡
// ---------------------------------------------------------------------------

@Composable
private fun MapVehicleCard(
    address: String,
    latitude: String,
    longitude: String,
    canRecenter: Boolean,
    onRecenter: () -> Unit,
    onNavigate: (() -> Unit)? = null,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        onClick = if (canRecenter) onRecenter else null,
        insideMargin = PaddingValues(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MapCardIcon(COUIIcons.Location)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(stringResource(R.string.map_vehicle_label), style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = address,
                        style = COUITheme.textStyles.headlineXS,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (canRecenter) {
                        Icon(COUIIcons.Location, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.primary)
                    }
                }
                MapCoordinateRow(latitude = latitude, longitude = longitude)
            }
            // 右侧导航按钮用「导航」图标（纸飞机 Send），而不是定位针 Pin：左边是位置、右边是导航。
            if (onNavigate != null) {
                IconButton(onClick = onNavigate) {
                    Icon(COUIIcons.Send, stringResource(R.string.map_nav_title), Modifier.size(22.dp),
                        tint = COUITheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun MapHereCard(status: String, address: String?, latitude: String, longitude: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        insideMargin = PaddingValues(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MapCardIcon(COUIIcons.Location)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(stringResource(R.string.map_me_label), style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
                // 有逆地理地址就显示街道名，拿不到时退回定位状态文案（「本机当前位置」等）。
                Text(address?.takeIf { it.isNotBlank() } ?: status, style = COUITheme.textStyles.headlineXS,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                MapCoordinateRow(latitude = latitude, longitude = longitude)
            }
        }
    }
}

@Composable
private fun MapCardIcon(icon: ImageVector) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(COUITheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = COUITheme.colorScheme.labelTheme)
    }
}

@Composable
private fun MapCoordinateRow(latitude: String, longitude: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.map_longitude, longitude), style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
        Text(stringResource(R.string.map_latitude, latitude), style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
    }
}

@Composable
private fun MapNoticeCard(
    text: String,
    showRetry: Boolean,
    showSettings: Boolean,
    onRetry: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (loading) {
                    CompProgressIndicator(type = CompProgressIndicatorType.Small)
                } else {
                    Icon(COUIIcons.Report, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelSecondary)
                }
                Text(text, style = COUITheme.textStyles.bodyS, modifier = Modifier.weight(1f))
            }
            if (showRetry || showSettings) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (showRetry) {
                        MapSmallButton(text = stringResource(R.string.map_relocate), onClick = onRetry)
                    }
                    if (showSettings) {
                        MapSmallButton(text = stringResource(R.string.map_open_settings), onClick = onSettings)
                    }
                }
            }
        }
    }
}

@Composable
private fun MapSmallButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        minWidth = 0.dp,
        minHeight = 36.dp,
        cornerRadius = 18.dp,
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary,
        ),
    ) { Text(text, style = COUITheme.textStyles.bodyS) }
}

// ---------------------------------------------------------------------------
// 车控面板
// ---------------------------------------------------------------------------

private data class MapCommand(
    val action: String,
    val titleRes: Int,
    val icon: ImageVector,
    val allowed: Boolean,
)

private data class MapConfirmation(
    val command: MapCommand,
    val identity: List<String>,
    val session: NativeStore.Session,
    val vehicleName: String,
    val accountName: String,
    val ownerName: String,
)

/** command 为空表示「导航」那一格：它的落点是导航面板，不是车控指令。 */
private data class MapActionTile(
    val titleRes: Int,
    val icon: ImageVector,
    val enabled: Boolean,
    val command: MapCommand?,
)

/** 原版 .map-vehicle-actions：三列网格、图标在上文字在下。 */
@Composable
private fun MapActionGrid(
    actions: List<MapActionTile>,
    onNavigate: () -> Unit,
    onCommand: (MapCommand) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        actions.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { tile ->
                    Button(
                        onClick = {
                            val command = tile.command
                            if (command == null) onNavigate() else onCommand(command)
                        },
                        modifier = Modifier.weight(1f),
                        enabled = tile.enabled,
                        minWidth = 0.dp,
                        minHeight = 84.dp,
                        cornerRadius = 20.dp,
                        insideMargin = PaddingValues(horizontal = 6.dp, vertical = 12.dp),
                        colors = ButtonDefaults.buttonColors(
                            color = COUITheme.colorScheme.secondaryButton,
                            contentColor = COUITheme.colorScheme.labelPrimary,
                        ),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(tile.icon, null, Modifier.size(22.dp))
                            Text(stringResource(tile.titleRes), style = COUITheme.textStyles.bodyS, maxLines = 1)
                        }
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 导航：四个地图提供商，装了就拉起 App，没装退回网页版
// ---------------------------------------------------------------------------

private data class MapNavigationProvider(val key: String, val titleRes: Int, val icon: ImageVector)

private val mapNavigationProviders = listOf(
    MapNavigationProvider("amap", R.string.map_nav_amap, COUIIcons.Location),
    MapNavigationProvider("baidu", R.string.map_nav_baidu, COUIIcons.Pin),
    MapNavigationProvider("tencent", R.string.map_nav_tencent, COUIIcons.MapAlbum),
    MapNavigationProvider("google", R.string.map_nav_google, COUIIcons.Pin),
)

/**
 * 拉起外部导航。原版在 Android 上用的是 `intent:...#Intent;...;S.browser_fallback_url=...`，
 * 那套 fallback 只有浏览器/WebView 会解析，原生侧的等价做法就是「先 startActivity，失败再开网页」。
 *
 * 为什么不用 PackageManager 按包名判断：Android 11+ 的包可见性会让未在清单 `<queries>` 里
 * 声明的地图包查不到（getPackageInfo / resolveActivity 都返回空），会把装了地图的用户误判成没装。
 * 交给系统解析自定义 scheme，失败再退回网页，才是原版「没装就开网页」的效果。
 */
private fun mapLaunchNavigation(
    context: Context,
    provider: MapNavigationProvider,
    target: MapLatLng,
    address: String,
    onUnavailable: () -> Unit,
) {
    val name = address.trim().ifBlank { "${mapCoordinate(target.lat)}, ${mapCoordinate(target.lon)}" }
    val encodedName = Uri.encode(name)
    val coord = "${target.lat},${target.lon}"
    val app = when (provider.key) {
        "amap" -> "androidamap://route?sourceApplication=zeeho&dname=$encodedName&dlat=${target.lat}&dlon=${target.lon}&dev=0&t=0"
        "baidu" -> "baidumap://map/direction?destination=${Uri.encode("latlng:$coord|name:$name")}&mode=driving&coord_type=gcj02&src=webapp.zeeho.dashboard"
        "tencent" -> "qqmap://map/routeplan?type=drive&fromcoord=CurrentLocation&to=$encodedName&tocoord=$coord&referer=zeeho-dashboard"
        else -> "google.navigation:q=$coord&mode=d"
    }
    val web = when (provider.key) {
        "amap" -> "https://uri.amap.com/navigation?to=${target.lon},${target.lat},$encodedName&mode=car&src=zeeho-dashboard&coordinate=gaode&callnative=1"
        "baidu" -> "https://api.map.baidu.com/direction?origin=${Uri.encode("我的位置")}&destination=${Uri.encode("latlng:$coord|name:$name")}&mode=driving&coord_type=gcj02&output=html&src=webapp.zeeho.dashboard"
        "tencent" -> "https://apis.map.qq.com/uri/v1/routeplan?type=drive&to=$encodedName&tocoord=$coord&referer=zeeho-dashboard"
        else -> "https://www.google.com/maps/dir/?api=1&destination=$coord&travelmode=driving"
    }
    val opened = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(app))) }.isSuccess ||
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web))) }.isSuccess
    if (!opened) onUnavailable()
}

// ---------------------------------------------------------------------------
// 定位：系统 LocationManager + WGS-84 → GCJ-02
// ---------------------------------------------------------------------------

/** 定位失败原因。保留分类而不是一句字符串，是为了给用户「为什么没定位到」的具体说明。 */
private sealed interface MapLocateError {
    data object Permission : MapLocateError
    data object NoService : MapLocateError
    data object Unsupported : MapLocateError
    data class Timeout(val seconds: Int) : MapLocateError
    data class Other(val message: String) : MapLocateError
}

private sealed interface MapLocateResult {
    data class Ok(val position: MapLatLng) : MapLocateResult
    data class Failed(val error: MapLocateError) : MapLocateResult
}

private fun mapHasFinePermission(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun mapMeFresh(me: MapLatLng?, at: Long): Boolean =
    me != null && at > 0 && SystemClock.elapsedRealtime() - at < ME_TTL_MS

private fun mapOpenAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * 取一次本机位置。先吃 30 秒内的 last known（省电、秒回），否则等一次新定位；
 * 超时但有旧点就用旧点——总比让用户盯着「定位失败」强，坐标本身仍是设备真实报告值。
 */
private suspend fun mapLocateOnce(context: Context): MapLocateResult {
    if (!mapHasFinePermission(context)) return MapLocateResult.Failed(MapLocateError.Permission)
    val manager = context.getSystemService(LocationManager::class.java)
        ?: return MapLocateResult.Failed(MapLocateError.Unsupported)
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
    if (providers.isEmpty()) return MapLocateResult.Failed(MapLocateError.NoService)
    val lastKnown = providers
        .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
        .maxByOrNull { it.time }
    if (lastKnown != null && System.currentTimeMillis() - lastKnown.time in 0..30_000L) {
        return MapLocateResult.Ok(mapGcj(lastKnown.longitude, lastKnown.latitude))
    }
    val fresh = withTimeoutOrNull(LOCATE_TIMEOUT_MS) { mapAwaitFix(manager, providers) }
    if (fresh != null) return fresh
    if (lastKnown != null) return MapLocateResult.Ok(mapGcj(lastKnown.longitude, lastKnown.latitude))
    return MapLocateResult.Failed(MapLocateError.Timeout((LOCATE_TIMEOUT_MS / 1000).toInt()))
}

private suspend fun mapAwaitFix(manager: LocationManager, providers: List<String>): MapLocateResult =
    suspendCancellableCoroutine { continuation ->
        val resumed = AtomicBoolean(false)
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!resumed.compareAndSet(false, true)) return
                runCatching { manager.removeUpdates(this) }
                continuation.resume(MapLocateResult.Ok(mapGcj(location.longitude, location.latitude)))
            }
        }
        continuation.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
        try {
            providers.forEach { provider ->
                manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
            }
        } catch (_: SecurityException) {
            // 前一个 provider 可能已注册；正常返回错误不会触发 invokeOnCancellation。
            runCatching { manager.removeUpdates(listener) }
            if (resumed.compareAndSet(false, true)) {
                continuation.resume(MapLocateResult.Failed(MapLocateError.Permission))
            }
        } catch (error: Exception) {
            runCatching { manager.removeUpdates(listener) }
            if (resumed.compareAndSet(false, true)) {
                continuation.resume(MapLocateResult.Failed(MapLocateError.Other(error.message ?: error.javaClass.simpleName)))
            }
        }
    }

// ---------------------------------------------------------------------------
// 坐标投影与换算（与网页版 model.js / ui.js 同一套公式）
// ---------------------------------------------------------------------------

private data class MapLatLng(val lat: Double, val lon: Double)

private enum class MapMode { Car, Me, Both }

private fun mapNormX(lon: Double): Double = (lon + 180.0) / 360.0

private fun mapNormY(lat: Double): Double {
    val clamped = lat.coerceIn(-85.05112878, 85.05112878)
    val rad = clamped * PI / 180.0
    return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0
}

private fun mapLonOfNorm(x: Double): Double {
    var lon = x * 360.0 - 180.0
    while (lon > 180.0) lon -= 360.0
    while (lon < -180.0) lon += 360.0
    return lon
}

private fun mapLatOfNorm(y: Double): Double {
    val n = PI - 2.0 * PI * y
    return (180.0 / PI) * atan(0.5 * (exp(n) - exp(-n)))
}

/** 以 [dx]/[dy]（相对屏幕中心）为锚点缩放：锚点下的地理位置在缩放前后保持不动。 */
private fun mapZoomAround(center: MapLatLng, zoom: Float, newZoom: Float, dx: Double, dy: Double): MapLatLng {
    val oldScale = TILE_PX * 2.0.pow(zoom.toDouble())
    val newScale = TILE_PX * 2.0.pow(newZoom.toDouble())
    return MapLatLng(
        lat = mapLatOfNorm(mapNormY(center.lat) + dy / oldScale - dy / newScale),
        lon = mapLonOfNorm(mapNormX(center.lon) + dx / oldScale - dx / newScale),
    )
}

/**
 * 两点都装进视野：横竖各留 78% / 70%（地图现在占满整页，不必再给底部卡片让大量空间）。
 * 上限 17 级、下限 [FIT_MIN_ZOOM]：两点离得再远也不把缩放拉到「整座城市」那种看不清车的级别，
 * 用户要看全貌可以自己双指缩小。原版 Leaflet fitBounds 也不给无限缩小。
 */
private fun mapFitTwoPoints(a: MapLatLng, b: MapLatLng, viewport: IntSize): Pair<MapLatLng, Float> {
    val ax = mapNormX(a.lon)
    val ay = mapNormY(a.lat)
    val bx = mapNormX(b.lon)
    val by = mapNormY(b.lat)
    val centerX = (ax + bx) / 2.0
    val centerY = (ay + by) / 2.0
    val dx = abs(ax - bx)
    val dy = abs(ay - by)
    val scaleX = if (dx > 1e-9) viewport.width * 0.78 / dx else Double.MAX_VALUE
    val scaleY = if (dy > 1e-9) viewport.height * 0.70 / dy else Double.MAX_VALUE
    val scale = min(scaleX, scaleY)
    val zoom = if (!scale.isFinite() || scale == Double.MAX_VALUE) DEFAULT_ZOOM else log2(scale / TILE_PX).toFloat()
    return MapLatLng(mapLatOfNorm(centerY), mapLonOfNorm(centerX)) to
        zoom.coerceIn(FIT_MIN_ZOOM, DEFAULT_ZOOM)
}

/** 两点直线距离（米）——不是路径距离，只给个量级概念（原版 straightLine）。 */
private fun mapDistanceMeters(a: MapLatLng, b: MapLatLng): Double {
    val radius = 6_371_000.0
    val p = PI / 180.0
    val dLat = (b.lat - a.lat) * p
    val dLon = (b.lon - a.lon) * p
    val s = sin(dLat / 2).pow(2) + cos(a.lat * p) * cos(b.lat * p) * sin(dLon / 2).pow(2)
    return 2 * radius * asin(sqrt(s))
}

private fun mapCoordinate(value: Double): String = String.format(Locale.ROOT, "%.6f", value)

private const val PI = kotlin.math.PI
private const val EARTH_A = 6378245.0
private const val EARTH_EE = 0.00669342162296594323

private fun mapOutOfChina(lon: Double, lat: Double): Boolean =
    lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271

private fun mapTransformLat(x: Double, y: Double): Double {
    var r = -100.0 + x * 2.0 + y * 3.0 + y * 0.2 * y + x * 0.1 + sqrt(abs(x))
    r += ((20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0) / 3.0
    r += ((20.0 * sin(y * PI) + 40.0 * sin((y / 3.0) * PI)) * 2.0) / 3.0
    r += ((150.0 * sin((y / 12.0) * PI) + 300.0 * sin((y / 30.0) * PI)) * 2.0) / 3.0
    return r
}

private fun mapTransformLon(x: Double, y: Double): Double {
    var r = 300.0 + x * 2.0 + y * 0.1 + x * 0.1 + sqrt(abs(x))
    r += ((20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0) / 3.0
    r += ((20.0 * sin(x * PI) + 40.0 * sin((x / 3.0) * PI)) * 2.0) / 3.0
    r += ((160.0 * sin((x / 12.0) * PI) + 320.0 * sin((x * PI) / 30.0)) * 2.0) / 3.0
    return r
}

/** GCJ-02 → WGS-84（迭代逼近）。只在 WGS→GCJ 的反向迭代里用。 */
private fun mapGcjToWgs(lon: Double, lat: Double): Pair<Double, Double> {
    if (mapOutOfChina(lon, lat)) return lon to lat
    var wLon = lon
    var wLat = lat
    repeat(3) {
        val dLat = mapTransformLat(wLon - 105.0, wLat - 35.0)
        val dLon = mapTransformLon(wLon - 105.0, wLat - 35.0)
        val radLat = wLat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1 - EARTH_EE * magic * magic
        val sqrtMagic = sqrt(magic)
        val mLat = (dLat * 180.0) / (((EARTH_A * (1 - EARTH_EE)) / (magic * sqrtMagic)) * PI)
        val mLon = (dLon * 180.0) / ((EARTH_A / sqrtMagic) * cos(radLat) * PI)
        wLat = lat - mLat
        wLon = lon - mLon
    }
    return wLon to wLat
}

/** WGS-84 → GCJ-02：没有正向公式，用反向迭代 3 次逼近（误差 < 1 米）。 */
private fun mapGcj(lon: Double, lat: Double): MapLatLng {
    if (mapOutOfChina(lon, lat)) return MapLatLng(lat, lon)
    var gLon = lon
    var gLat = lat
    repeat(3) {
        val (wLon, wLat) = mapGcjToWgs(gLon, gLat)
        gLon += lon - wLon
        gLat += lat - wLat
    }
    return MapLatLng(gLat, gLon)
}

// ---------------------------------------------------------------------------
// 瓦片：可见范围计算 + 异步下载缓存（接口与原版 ui.js amapTileUrl 一致）
// ---------------------------------------------------------------------------

private data class MapTile(
    val z: Int,
    val x: Int,
    val y: Int,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

private fun mapVisibleTiles(center: MapLatLng, scale: Double, tileZoom: Int, viewport: IntSize): List<MapTile> {
    if (viewport.width <= 0 || viewport.height <= 0) return emptyList()
    val tileCount = 1 shl tileZoom
    val tilePx = scale / tileCount
    if (!tilePx.isFinite() || tilePx <= 0) return emptyList()
    // 归一化坐标 0 对应的屏幕位置；再按 tilePx 换算成瓦片索引。
    val originX = viewport.width / 2.0 - mapNormX(center.lon) * scale
    val originY = viewport.height / 2.0 - mapNormY(center.lat) * scale
    val x0 = floor((0.0 - originX) / tilePx).toInt()
    val x1 = floor((viewport.width - originX) / tilePx).toInt()
    val y0 = floor((0.0 - originY) / tilePx).toInt()
    val y1 = floor((viewport.height - originY) / tilePx).toInt()
    val tiles = ArrayList<MapTile>(((x1 - x0 + 1) * (y1 - y0 + 1)).coerceAtLeast(4))
    for (ty in y0..y1) {
        if (ty < 0 || ty >= tileCount) continue
        for (tx in x0..x1) {
            val wrapped = ((tx % tileCount) + tileCount) % tileCount
            val left = (originX + tx * tilePx).roundToInt()
            val top = (originY + ty * tilePx).roundToInt()
            val right = (originX + (tx + 1) * tilePx).roundToInt()
            val bottom = (originY + (ty + 1) * tilePx).roundToInt()
            if (right <= left || bottom <= top) continue
            tiles += MapTile(tileZoom, wrapped, ty, left, top, right - left, bottom - top)
        }
    }
    return tiles
}

/**
 * 全页共享的瓦片缓存。
 *
 * 为什么放在文件级单例：拖动/缩放时瓦片会反复进出视野，按页面持有缓存的话每次进出都要重下；
 * 页面销毁时缓存也跟着丢，来回切页会重复消耗流量。LruCache 自己按字节淘汰，不会无限涨。
 *
 * 深浅两版分开存：切主题时深色版若不在这里，就从**已缓存的白天原图**现算（[mapDarkenedCopy]），
 * 不会再走一次网络——用户抱怨过切深色后地图还是白天的，重下还会白等一轮。
 */
private object BigMapTileCache {
    private const val MAX_BYTES = 48 * 1024 * 1024
    private val cache = object : LruCache<String, ImageBitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private val inflight = ConcurrentHashMap.newKeySet<String>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    // 应用级下载协程：任务量由可见范围决定，不必每次重组新建 scope。
    private val loader = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loaded = mutableIntStateOf(0)

    /** 已到货瓦片计数；绘制期读它即可在下载完成时自动重绘。 */
    fun version(): Int = loaded.intValue

    fun peek(z: Int, x: Int, y: Int, dark: Boolean): ImageBitmap? =
        cache.get(mapTileKey(z, x, y, dark))

    fun ensure(tiles: List<MapTile>, dark: Boolean) {
        val now = SystemClock.elapsedRealtime()
        for (tile in tiles) {
            val key = mapTileKey(tile.z, tile.x, tile.y, dark)
            if (cache.get(key) != null || !inflight.add(key)) continue
            // 刚失败过的瓦片先别重试，否则一次网络抖动会被每次重组放大成请求风暴。
            val failed = failedAt[key]
            if (failed != null && now - failed < TILE_RETRY_MS) {
                inflight.remove(key)
                continue
            }
            loader.launch {
                try {
                    val bitmap = mapResolveTile(tile.z, tile.x, tile.y, dark)
                    if (bitmap != null) {
                        cache.put(key, bitmap)
                        failedAt.remove(key)
                        loaded.intValue++
                    } else {
                        failedAt[key] = SystemClock.elapsedRealtime()
                    }
                } finally {
                    inflight.remove(key)
                }
            }
        }
    }

    /**
     * 取一片可绘制的瓦片：深色版优先复用已缓存的白天原图，只做像素变换；没有原图才下载。
     */
    private fun mapResolveTile(z: Int, x: Int, y: Int, dark: Boolean): ImageBitmap? {
        val light = cache.get(mapTileKey(z, x, y, dark = false))
        if (!dark) return light ?: mapFetchTile(z, x, y)
        if (light != null) return mapDarkenedCopy(light.asAndroidBitmap()).asImageBitmap()
        // 深色优先、但白天版从没下载过：直接下原图，顺手把白天版也塞进缓存，
        // 用户切回浅色时不用再等网络。
        val raw = mapFetchTile(z, x, y) ?: return null
        cache.put(mapTileKey(z, x, y, dark = false), raw)
        return mapDarkenedCopy(raw.asAndroidBitmap()).asImageBitmap()
    }
}

/** 深浅两版位图分键存：切主题时立刻能取到对应那版，不会出现「暖色瓦片配深色底」。 */
private fun mapTileKey(z: Int, x: Int, y: Int, dark: Boolean): String =
    "$z/$x/$y/" + (if (dark) "d" else "l")

/** 与原版 amapTileUrl 同一套接口与参数（子域 1~4 轮换）。
 *  不要加 scl=2：那版是没中文地名的纯底图；去掉才有地名标识（用户反馈看不到地名）。 */
private fun mapTileUrl(z: Int, x: Int, y: Int, sub: Int): String =
    "https://webrd0$sub.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x=$x&y=$y&z=$z"

/**
 * 下载一片白天瓦片，返回可绘制的位图（深色版本的像素变换由 [BigMapTileCache.mapResolveTile] 负责，
 * 这样同一片原图既能出深色也能出浅色，不重复下载）。
 */
private fun mapFetchTile(z: Int, x: Int, y: Int): ImageBitmap? = try {
    val sub = abs(x + y) % 4 + 1
    val connection = (URL(mapTileUrl(z, x, y, sub)).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8_000
        readTimeout = 8_000
        setRequestProperty("User-Agent", "okhttp/4.9.2")
    }
    val raw: Bitmap? = connection.inputStream.use { BitmapFactory.decodeStream(it) }
    raw?.asImageBitmap()
} catch (_: Exception) {
    null
}

// ---------------------------------------------------------------------------
// 数据读取与身份校验（与首页同一口径；CouiHomePage 里的同名 helper 是 private，不能跨文件复用）
// ---------------------------------------------------------------------------

private fun mapNumber(row: JSONObject, vararg keys: String): Double? {
    for (key in keys) {
        val raw = row.opt(key)
        val value = when {
            raw == null || raw == JSONObject.NULL -> null
            raw is Number -> raw.toDouble()
            raw is String -> raw.trim().takeIf { it.isNotBlank() }?.toDoubleOrNull()
            else -> null
        }
        if (value != null && value.isFinite()) return value
    }
    return null
}

private fun mapText(row: JSONObject, vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
    row.opt(key)?.takeUnless { it == JSONObject.NULL || it is JSONObject || it is JSONArray }
        ?.toString()?.takeIf { it.isNotBlank() }
}.orEmpty()

private fun mapTruthy(row: JSONObject, vararg keys: String): Boolean =
    keys.any { mapText(row, it).lowercase(Locale.ROOT) in setOf("1", "true") }

private fun mapIdentity(state: CouiState): List<String> {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    return listOf(
        state.currentAccountId,
        state.account?.token.orEmpty(),
        state.account?.userid.orEmpty(),
        state.selectedVin,
        state.vehicle?.ownerAccountId.orEmpty(),
        owner?.token.orEmpty(),
        owner?.userid.orEmpty(),
    )
}

private fun mapNativeMatches(session: NativeStore.Session, state: CouiState): Boolean {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId } ?: return false
    return session.vehicleReady() && session.accountId == state.currentAccountId && session.token == state.account?.token &&
        session.uid == state.account?.userid && session.vin == state.selectedVin && session.vehicleAccountId == owner.id &&
        session.vehicleToken == owner.token && session.vehicleUid == owner.userid
}

private fun mapCapability(state: CouiState, code: String): Boolean {
    fun search(value: Any?, depth: Int): Boolean {
        if (depth > 6) return false
        if (value is JSONObject) {
            if (mapText(value, "functionCode") == code) {
                return value.opt("isSupport") == true && value.opt("isSupportSetting") != false
            }
            val keys = value.keys()
            while (keys.hasNext()) if (search(value.opt(keys.next()), depth + 1)) return true
        } else if (value is JSONArray) {
            for (i in 0 until min(value.length(), 500)) if (search(value.opt(i), depth + 1)) return true
        }
        return false
    }
    return state.responses["vehicle_set_items"]?.takeIf { it.ok }?.data?.let { search(it, 0) } == true
}

// ---------------------------------------------------------------------------
// 常量
// ---------------------------------------------------------------------------

private const val TILE_PX = 256.0
private const val MIN_ZOOM = 3f
// 高德瓦片 18~20 级仍可请求（实测 200），把上限提到 20 让用户能继续放大看清门牌/路口。
private const val MAX_ZOOM = 20f
private const val TILE_MIN_ZOOM = 3
private const val TILE_MAX_ZOOM = 20
// 实际去请求瓦片的最大层级：高德 19/20 常返回空白瓦片，放大到更高层级就改成「放大 18 级瓦片」。
private const val TILE_FETCH_MAX = 18
// 两点 fit 的下限：最多缩到 15 级（一屏约 1 公里），再远也不让车辆变成一个点。
private const val FIT_MIN_ZOOM = 15f
private const val LOCATE_TIMEOUT_MS = 15_000L
private const val ME_TTL_MS = 5 * 60 * 1000L
private const val TILE_RETRY_MS = 10_000L
// 静态图防抖：拖动/缩放每帧都会改 center，LaunchedEffect 的 key 变化会自动取消上一个计时，
// 所以只有手势真正停下这么长时间才发一次请求（静态图接口不适合连续调用）。
private const val STATIC_DEBOUNCE_MS = 300L
// 默认 18 级：用户反馈 17 级仍然范围偏大，提到 18 能看清具体楼栋与周边街巷。
private const val DEFAULT_ZOOM = 18f
private val MARKER_WIDTH = 96.dp
private val MARKER_HEIGHT = 40.dp
private val DEFAULT_CENTER = MapLatLng(39.9042, 116.4074)
private val MAP_BACKGROUND = Color(0xFFECF0F3)
private val MAP_BACKGROUND_DARK = Color(0xFF141E28)
private val MARKER_CAR = Color(0xFF16A34A)
private val MARKER_ME = Color(0xFF2563EB)
