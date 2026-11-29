package io.github.lswlc33.zeehowebnext

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import io.github.suqi8.coui.kmp.theme.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/** 仅 Debug 且独立 uiprobe 包可进入；假传输不联网，取消/超时测试也不写正式数据。 */
class CouiUiProbeActivity : ComponentActivity() {
    internal val authVehicleRequests = AtomicInteger()
    internal val authVehicleCancelled = AtomicInteger()
    internal var dialogResult: Boolean? = null
    @Volatile internal var updateLayoutBounds: android.graphics.Rect? = null
    internal fun probeText(id: Int): String {
        val zh = android.content.res.Configuration(resources.configuration).apply { setLocale(java.util.Locale.SIMPLIFIED_CHINESE) }
        return createConfigurationContext(zh).getString(id)
    }
    override fun attachBaseContext(newBase: android.content.Context) {
        val config = android.content.res.Configuration(newBase.resources.configuration).apply { setLocale(java.util.Locale.SIMPLIFIED_CHINESE) }
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(BuildConfig.DEBUG && packageName.endsWith(".uiprobe"))
        val route = intent.getStringExtra("screen").orEmpty()
        val dark = intent.getBooleanExtra("dark", false)
        val showcase = route == "home_showcase"
        val scale = intent.getFloatExtra("font", 1f)
        val homePolish = intent.getBooleanExtra("polish", false)
        val authProbe = route == "auth_validation"
        val rideFixture = intent.getBooleanExtra("rideFixture", false)
        val messageCount = intent.getIntExtra("messageCount", 0).coerceIn(0, 30)
        val liveFixture = intent.getBooleanExtra("fixture", false) || messageCount > 0 || rideFixture
        val messageImageUrl = "https://ui-fixture.invalid/message-thumbnail.png"
        val fixtureUser = intent.getStringExtra("messageFixtureUser") ?: "ui_fixture_uid"
        val messages = JSONObject().put("noRead", if (messageCount > 0) 1 else 0).put("messageVOList", org.json.JSONArray().apply {
            repeat(messageCount) { index -> put(JSONObject().put("messageId", "message-$index")
                .put("content", "Offline message ${index + 1}").put("unread", if (index == 0) 1 else if (index == 1) 0 else 1)
                .put("extra", JSONObject().put("detail", "Offline details ${index + 1}")
                    .put("addressThumbnail", if (index == 1) messageImageUrl else "").toString())) }
        })
        if (messageCount > 1) {
            val field = HomeVehicleImageCache::class.java.getDeclaredField("cache").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val cache = field.get(HomeVehicleImageCache) as android.util.LruCache<String, android.graphics.Bitmap>
            cache.put(messageImageUrl, android.graphics.Bitmap.createBitmap(320, 180, android.graphics.Bitmap.Config.ARGB_8888)
                .apply { eraseColor(android.graphics.Color.rgb(76, 135, 188)) })
        }
        val rideDay = java.time.LocalDate.now().withDayOfMonth(1).toString()
        val demo = !intent.getBooleanExtra("empty", false) && !liveFixture && !authProbe && route !in setOf("background", "notifications", "widgets", "logs", "cache", "automation")
        val repository = CouiRepository(applicationContext, CouiTransport { request ->
            val data: Any? = when (request.endpoint.id) {
                "vehicle_list" -> if (authProbe) {
                    authVehicleRequests.incrementAndGet()
                    try { awaitCancellation() } finally { authVehicleCancelled.incrementAndGet() }
                } else null
                "account_uid_like" -> if (authProbe) JSONObject().put("ps0004_01_004_VO", JSONObject().put("id", "ui_auth_fixture")) else null
                "msg_unread" -> if (homePolish) org.json.JSONObject().put("noRead", if (intent.getIntExtra("icons", 2) > 0) 3 else 0) else null
                "msg_list" -> if (messageCount > 0) messages else null
                "ride_month" -> if (rideFixture) JSONObject().put("rideRecordList", org.json.JSONArray().put(
                    JSONObject().put("date", rideDay).put("rideMileage", 7.0).put("ridingTimeDayUnitMinute", 12))) else null
                "analyse" -> if (rideFixture) JSONObject().put("rideMileage", 7.0) else null
                "ride_track" -> if (rideFixture) org.json.JSONArray().put(JSONObject().put("historyList", org.json.JSONArray().put(
                    JSONObject().put("rideId", "ui/test:ride").put("rideMileage", 7.0).put("ridingTimeUnitMinute", 12)
                        .put("startTime", "$rideDay 08:00:00").put("endTime", "$rideDay 08:12:00")
                        .put("trajectory", "121.47,31.23,25,1750000000,0&121.48,31.24,26,1750000100,150")))) else null
                "car_share_list" -> org.json.JSONArray().put(org.json.JSONObject().put("id", "ui_share").put("sharePhone", "13800138000").put("shareUserId", "ui_recipient").put("shareName", "离线界面样例").put("positioning", "1").put("rideHistory", "0"))
                "nfc_list" -> org.json.JSONArray().put(org.json.JSONObject().put("id", "ui_nfc").put("nfcNo", "1").put("nfcName", "较长的NFC卡片名称用于布局检查").put("createDate", "2026-11-26"))
                else -> null
            }
            if (data != null) CouiReply(ok = true, data = data) else CouiReply(code = "UI_PROBE_OFFLINE")
        })
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repository, true)
        @Suppress("UNCHECKED_CAST")
        val flow = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }.get(repository) as MutableStateFlow<CouiState>
        val state = if (homePolish) {
            // 合成离线布局样例，无原生会话；传输只返回本类的假响应。
            val sample = CouiDemo.read(this)
            val account = CouiAccount("ui_polish", "ui_polish_token", "ui_polish_uid", "已确认用户名样例", "已确认用户名样例")
            val second = CouiAccount("ui_polish_other", "ui_polish_other_token", "ui_polish_other_uid", "另一个已确认用户名", "另一个已确认用户名")
            val icons = intent.getIntExtra("icons", 2)
            val home = org.json.JSONObject(sample.obj("vehicle_home").toString())
                // 专项用自造的长地址；清除默认坐标，不触发瓦片或逆地理请求。
                .apply { if (intent.getBooleanExtra("layoutFixture", false)) remove("location") }
                .put("address", "样例省样例市很长的行政区与道路名称以及园区入口东侧三号楼地下车库B2第128号停车位")
                .put("onlineStatus", if (icons > 1) "0" else "1").put("seatLockState", "1").put("headLock", "1").put("bmssoc", 68).put("chargeState", "1")
            sample.copy(accounts = listOf(account, second), currentAccountId = account.id,
                vehicles = listOf(CouiVehicle("UI_POLISH_VIN", "极核城市通勤长名称车辆样例", account.id)), selectedVin = "UI_POLISH_VIN", demo = false,
                responses = sample.responses + mapOf("vehicle_home" to CouiReply(ok = true, data = home),
                    "tire_monitor" to if (intent.getBooleanExtra("tires", false)) sample.responses.getValue("tire_monitor")
                        else CouiReply(ok = true, data = org.json.JSONObject()),
                    "msg_unread" to CouiReply(ok = true, data = org.json.JSONObject().put("noRead", if (icons > 0) 3 else 0))))
        } else if (liveFixture) {
            val account = CouiAccount("ui_fixture", "ui_fixture_token", fixtureUser, "离线界面样例")
            CouiState(accounts = listOf(account), currentAccountId = account.id,
                vehicles = listOf(CouiVehicle("UI_FIXTURE_VIN", "离线界面样例", account.id)), selectedVin = "UI_FIXTURE_VIN")
        } else if (demo) CouiDemo.read(this) else CouiState()
        flow.value = state.copy(
            error = intent.getStringExtra("feedback").orEmpty(),
            responses = state.responses,
        )
        if (showcase || route == "welcome") {
            getSharedPreferences("coui_ui", MODE_PRIVATE).edit()
                .putString("theme_mode", if (dark) "dark" else "light")
                .putString("accent", if (showcase) "purple" else "blue").apply()
        }
        if (route == "big_map" && intent.hasExtra("mapProvider")) {
            getSharedPreferences("coui_ui", MODE_PRIVATE).edit()
                .putString(CouiMapProvider.KEY, CouiMapProvider.normalize(intent.getStringExtra("mapProvider"))).apply()
        }
        if (intent.hasExtra("location") || showcase) kotlinx.coroutines.runBlocking {
            PanelStore.put(this@CouiUiProbeActivity, "zeeho.map-visibility.v1", org.json.JSONObject().put("home", intent.getBooleanExtra("location", false)).toString())
        }
        fun bars(useDark: Boolean) {
            val style = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { useDark }
            enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        }
        bars(dark)
        setContent {
            val controller = rememberCouiThemeController(if (dark) "dark" else "light",
                if (showcase) "purple" else "blue", monetEnabled = false)
            val density = LocalDensity.current
            COUITheme(controller = controller) {
                CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                    val modifier = Modifier.fillMaxSize()
                    val back = { finish(); Unit }
                    when (route) {
                        "navigation" -> CouiDashboard(repository, onDarkChanged = {})
                        "home_showcase" -> CouiDashboard(repository, onDarkChanged = ::bars)
                        "welcome" -> CouiWelcome(onContinue = { dialogResult = true; finish() }, onExit = back, onDarkChanged = ::bars)
                        "model_stage" -> {
                            val vin = "UI_MODEL_FIXTURE"
                            val fixture = java.io.File(getExternalFilesDir(null), "model-fixture.glb")
                            val saved = remember { if (fixture.isFile) CouiVehicleArtStore.save(this@CouiUiProbeActivity, vin, true, android.net.Uri.fromFile(fixture), fixture.name) else null }
                            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(COUITheme.colorScheme.primary), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                if (saved != null) CouiVehicleArtStage(CouiVehicleStyle.Style(true, "", CouiVehicleArtStore.localUrlFor(vin, true), null,
                                    CouiVehicleStyle.Source.Custom, CouiVehicleStyle.Channel.Model3d), vin,
                                    Modifier.fillMaxWidth().height(260.dp), showStatusOverlay = true)
                            }
                        }
                        "home" -> CouiHomePage(state, repository, {}, modifier, active = false)
                        "home_update" -> {
                            var show by remember { mutableStateOf(true) }
                            val tip: (@Composable () -> Unit)? = if (show) {
                                { CouiStartupUpdateBanner(onUpdate = {}, onDismiss = { show = false }) }
                            } else null
                            CouiHomePage(state, repository, {}, modifier, active = false, topTip = tip)
                        }
                        "profile" -> CouiProfileContent(state, repository, {}, dark, {}, {}, modifier)
                        "settings" -> CouiVehicleSettingsPage(repository, back, modifier)
                        "battery" -> CouiBatteryPage(repository, back, modifier)
                        "charge_panel" -> {
                            var open by remember { mutableStateOf(true) }
                            val record = remember {
                                val now = System.currentTimeMillis()
                                ChargeSession("probe-charge", now - 7_200_000, now - 3_600_000, true, 20, 80, 60.0, emptyList())
                            }
                            CouiPage(probeText(R.string.cb_charge_info), modifier, onBack = back, overlays = {
                                CouiChargeHistoryPanel(CouiBatteryData(ledger = ChargeLedger(listOf(record))), false, open) { open = false }
                            }) { }
                        }
                        "ride", "charge", "tire" -> CouiHistoryPage(route, repository, back, modifier)
                        "ride_detail" -> CouiRideDetailPage("2026-11-26", "ui-probe", repository, back, modifier)
                        "background", "notifications", "widgets" -> CouiSystemPage(route, repository, back, modifier)
                        "logs", "cache", "automation" -> CouiUtilityPage(route, repository, back, modifier)
                        "vehicle_model" -> CouiVehicleModelPage(state, back, modifier)
                        "vehicle_share" -> CouiVehicleSharePage(repository, back, modifier)
                        "vehicle_nfc" -> CouiNfcPage(repository, back, modifier)
                        "wallpapers" -> CouiWallpaperPage(repository, back, modifier)
                        "wallpaper_experimental" -> CouiWallpaperExperimentalPage(repository, back, modifier)
                        "audio", "cast" -> CouiMediaFeaturePage(route, repository, back, modifier)
                        "audio_market" -> CouiAudioMarketPage(repository, back, modifier)
                        "tasks" -> CouiTasksPage(repository, back, modifier)
                        "accounts", "auth_validation" -> CouiAddAccountPage(repository, back, modifier)
                        "phone" -> CouiPage(stringResourceForProbe(), modifier, onBack = back) { item { PhoneLoginSection(repository, io.github.suqi8.coui.kmp.basic.SnackbarHostState(), {}) } }
                        "recovery" -> CouiMigrationPage(repository, back, modifier)
                        "capture" -> CouiCapturePage(repository, back, modifier)
                        "big_map" -> CouiBigMapPage(state, repository, back, modifier)
                        "location" -> CouiLocationPage(state, back, modifier)
                        "catalog" -> CouiPageScaffold(stringResourceForProbe(), modifier, onBack = back) { page -> CouiSettingsContent(state, {}, Modifier.fillMaxSize().then(Modifier.padding(page.contentPadding))) }
                        "social" -> CouiUiSocialProbe(repository, back)
                        "update" -> CouiPage(stringResourceForProbe(), modifier, onBack = back) { item { CouiUpdateCard() } }
                        "update_inline_layout" -> {
                            // Component-only layout fixture: this ComponentActivity is not a native download host.
                            androidx.compose.foundation.layout.Box(modifier, contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
                                CouiPage(stringResourceForProbe(), Modifier.width(intent.getIntExtra("widthDp", 320).dp)
                                    .fillMaxHeight().onGloballyPositioned { coordinates ->
                                        val bounds = coordinates.boundsInWindow()
                                        updateLayoutBounds = android.graphics.Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
                                    }, onBack = back) {
                                    item {
                                        CouiStartupUpdateBanner(onUpdate = {}, onDismiss = {},
                                            progress = intent.getFloatExtra("progress", 0.43f),
                                            notes = "Synthetic component layout only.\n100% does not mean installation completed.",
                                            onCancel = { dialogResult = true })
                                    }
                                }
                            }
                        }
                        "announcement", "update_progress" -> CouiPage(stringResourceForProbe(), modifier, onBack = back, overlays = {
                            var shown by remember { mutableStateOf(true) }
                            if (shown && route == "announcement") CouiAnnouncementDialog(
                                JSONObject().put("id", "offline-fixture")
                                    .put("title", intent.getStringExtra("noticeTitle") ?: "公告样例")
                                    .put("text", intent.getStringExtra("noticeText") ?: "离线公告"),
                                onConfirm = { dialogResult = it; shown = false }, onClose = { shown = false },
                            )
                            if (shown && route == "update_progress") CouiDownloadDialog(0.43f) {
                                dialogResult = true
                                shown = false
                            }
                        }) {}
                        else -> CouiFeaturePage(route, repository, back, modifier)
                    }
                }
            }
        }
    }
}
@Composable private fun stringResourceForProbe() = androidx.compose.ui.res.stringResource(R.string.coui_settings)

@Composable private fun CouiUiSocialProbe(repository: CouiRepository, onBack: () -> Unit) {
    var shown by remember { mutableStateOf(true) }
    CouiPage("离线明细生命周期", onBack = onBack, overlays = {
        if (shown) CouiSocialSheet(repository, "fans", { shown = false })
    }) { item { io.github.suqi8.coui.kmp.basic.Button(onClick = { shown = true }) { io.github.suqi8.coui.kmp.basic.Text("重新打开明细") } } }
}
