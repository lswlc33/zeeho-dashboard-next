package io.github.lswlc33.zeehowebnext

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import io.github.suqi8.coui.kmp.theme.*
import kotlinx.coroutines.flow.MutableStateFlow

/** 仅Debug且独立uiprobe包可进入；假传输不联网，演示内容不写账号库或原生会话。 */
class CouiUiProbeActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        val config = android.content.res.Configuration(newBase.resources.configuration).apply { setLocale(java.util.Locale.SIMPLIFIED_CHINESE) }
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(BuildConfig.DEBUG && packageName.endsWith(".uiprobe"))
        val route = intent.getStringExtra("screen").orEmpty()
        val dark = intent.getBooleanExtra("dark", false)
        val scale = intent.getFloatExtra("font", 1f)
        val liveFixture = intent.getBooleanExtra("fixture", false)
        val demo = !intent.getBooleanExtra("empty", false) && !liveFixture && route !in setOf("background", "widgets", "logs", "cache", "automation")
        val repository = CouiRepository(applicationContext, CouiTransport { request ->
            val data: Any? = when (request.endpoint.id) {
                "car_share_list" -> org.json.JSONArray().put(org.json.JSONObject().put("id", "ui_share").put("sharePhone", "13800138000").put("shareUserId", "ui_recipient").put("shareName", "离线界面样例").put("positioning", "1").put("rideHistory", "0"))
                "nfc_list" -> org.json.JSONArray().put(org.json.JSONObject().put("id", "ui_nfc").put("nfcNo", "1").put("nfcName", "较长的NFC卡片名称用于布局检查").put("createDate", "2026-11-26"))
                else -> null
            }
            if (data != null) CouiReply(ok = true, data = data) else CouiReply(code = "UI_PROBE_OFFLINE")
        })
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repository, true)
        @Suppress("UNCHECKED_CAST")
        val flow = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }.get(repository) as MutableStateFlow<CouiState>
        val state = if (liveFixture) {
            val account = CouiAccount("ui_fixture", "ui_fixture_token", "ui_fixture_uid", "离线界面样例")
            CouiState(accounts = listOf(account), currentAccountId = account.id,
                vehicles = listOf(CouiVehicle("UI_FIXTURE_VIN", "离线界面样例", account.id)), selectedVin = "UI_FIXTURE_VIN")
        } else if (demo) CouiDemo.read(this) else CouiState()
        flow.value = state
        enableEdgeToEdge()
        setContent {
            val controller = remember(dark) { ThemeController(if (dark) ColorSchemeMode.Dark else ColorSchemeMode.Light) }
            val density = LocalDensity.current
            COUITheme(controller = controller) {
                CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                    val modifier = Modifier.fillMaxSize()
                    val back = { finish(); Unit }
                    when (route) {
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
                        "profile" -> CouiProfileContent(state, repository, {}, dark, {}, {}, modifier)
                        "settings" -> CouiVehicleSettingsPage(repository, back, modifier)
                        "battery" -> CouiBatteryPage(repository, back, modifier)
                        "ride", "charge", "tire" -> CouiHistoryPage(route, repository, back, modifier)
                        "ride_detail" -> CouiRideDetailPage("2026-11-26", "ui-probe", repository, back, modifier)
                        "background", "widgets" -> CouiSystemPage(route, repository, back, modifier)
                        "logs", "cache", "automation" -> CouiUtilityPage(route, repository, back, modifier)
                        "vehicle_model" -> CouiVehicleModelPage(state, back, modifier)
                        "vehicle_share" -> CouiVehicleSharePage(repository, back, modifier)
                        "vehicle_nfc" -> CouiNfcPage(repository, back, modifier)
                        "wallpapers" -> CouiWallpaperPage(repository, back, modifier)
                        "wallpaper_experimental" -> CouiWallpaperExperimentalPage(repository, back, modifier)
                        "audio", "cast" -> CouiMediaFeaturePage(route, repository, back, modifier)
                        "audio_market" -> CouiAudioMarketPage(repository, back, modifier)
                        "tasks" -> CouiTasksPage(repository, back, modifier)
                        "accounts" -> CouiAddAccountPage(repository, back, modifier)
                        "phone" -> CouiPage(stringResourceForProbe(), modifier, onBack = back) { item { PhoneLoginSection(repository, io.github.suqi8.coui.kmp.basic.SnackbarHostState(), {}) } }
                        "recovery" -> CouiMigrationPage(repository, back, modifier)
                        "capture" -> CouiCapturePage(repository, back, modifier)
                        "big_map" -> CouiBigMapPage(state, repository, back, modifier)
                        "location" -> CouiLocationPage(state, back, modifier)
                        "catalog" -> CouiPageScaffold(stringResourceForProbe(), modifier, onBack = back) { page -> CouiSettingsContent(state, {}, Modifier.fillMaxSize().then(Modifier.padding(page.contentPadding))) }
                        "social" -> CouiUiSocialProbe(repository, back)
                        "update" -> CouiPage(stringResourceForProbe(), modifier, onBack = back) { item { CouiUpdateCard() } }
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
