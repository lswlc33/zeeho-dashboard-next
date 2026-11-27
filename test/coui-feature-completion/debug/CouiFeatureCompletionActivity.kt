package io.github.lswlc33.zeehowebnext

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.theme.COUITheme

/** 仅 -I 显式启用的独立包测试；空仓库不 initialize，轨迹完全合成。 */
class CouiFeatureCompletionActivity : ComponentActivity() {
    var showTrack by mutableStateOf(true)
    // Synthetic VIN only, no accounts/repository/transport on the dual page.
    var dualVin by mutableStateOf(SYNTHETIC_DUAL_A)
    @Volatile var dualMount: Any? = null
        private set
    @Volatile var actualDark = false
        private set
    internal lateinit var updateDialogs: CouiUpdateDialogsState
    fun openSyntheticUpdate() {
        check(packageName.endsWith(".featureprobe"))
        updateDialogs.choose(UpdateChecker.Metadata(BuildConfig.VERSION_CODE.toLong() + 1L,
            "synthetic-ui-probe", "SYNTHETIC NOTES BEGIN\nSynthetic fixture: visible notes before source choice.\nSYNTHETIC NOTES END",
            WebCache.panelLine(this), RemoteSources.lineEpoch()))
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(packageName.endsWith(".featureprobe"))
        requestedOrientation = if (intent.getBooleanExtra("landscape", false)) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        enableEdgeToEdge()
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !intent.getBooleanExtra("dark", false)
            isAppearanceLightNavigationBars = !intent.getBooleanExtra("dark", false)
        }
        val fixturePage = intent.getStringExtra("page") in setOf("signin", "messages", "ride", "map", "updates")
        // This transport can never fall through to credentials, account APIs or vehicle control.
        val repository by lazy { if (fixturePage) syntheticRepository() else CouiRepository(this) }
        if (intent.getStringExtra("page") == "ride") {
            // Isolated package only: prove default collapse independently of global privacy hiding.
            check(PanelStore.put(this, "zeeho.map-visibility.v1", "{\"home\":false,\"ride\":true}"))
        }
        if (intent.getStringExtra("page") == "updates") {
            // Register only the test host; no production update query is invoked.
            getSharedPreferences("webnext", 0).edit().putBoolean("startup_notice_seen", true).apply()
            DialogCoordinator.bindNative(this)
            updateDialogs = CouiUpdateDialogsState(this)
        }
        setContent {
            val controller = rememberCouiThemeController(
                if (intent.getBooleanExtra("dark", false)) "dark" else "light", "green",
            )
            COUITheme(controller = controller) {
                val dark = COUITheme.colorScheme.isDark
                SideEffect { actualDark = dark }
                CompositionLocalProvider(LocalCouiBlurEnabled provides true, LocalCOUIMaterialEffectEnabled provides true) {
                    Scaffold {
                        when (intent.getStringExtra("page")) {
                            "dual" -> DualBatteryProjection()
                            "signin" -> Column(Modifier.padding(top = 72.dp)) {
                                // Five semantic presentations: signed / gift / supplement / missed / unknown.
                                SigninCalendar(listOf(3, 0, 1, 4, 2, null).mapIndexed { index, state ->
                                    Triple("2026-01-0" + (index + 1), "0" + (index + 1), state)
                                })
                            }
                            "messages" -> {
                                val state by repository.state.collectAsState()
                                CouiTopBarMessageSheet(true, state, repository, { finish() })
                            }
                            "updates" -> CouiSystemDialogs(updateDialogs, foregroundOpen = 0)
                            "ride" -> CouiRideDetailPage("2023-11-14", "synthetic-trip", repository, { finish() })
                            // No vehicle_home coordinates: public production default center, no regeo or locate.
                            "map" -> CouiBigMapPage(repository.state.value, repository, { finish() })
                            "gauge" -> CouiGaugePage(repository, { finish() })
                            "widgets" -> CouiWidgetSettingsPage(repository, { finish() })
                            else -> if (showTrack) {
                                val track = remember { RideTrackPolicy.parse(SYNTHETIC_TRACK) }
                                CouiRideTrackPlayer(track, onBack = { finish() })
                            }
                        }
                    }
                }
            }
        }
    }
    /** Real production projection APIs; labels are debug-only accessibility assertions. */
    @Composable
    private fun DualBatteryProjection() {
        val mount = remember { Any() }
        SideEffect { dualMount = mount }
        val state = CouiState(selectedVin = dualVin, demo = false)
        val scale = rememberCouiBatteryScale(state)
        fun shown(value: Double?): String = value?.let {
            if (it % 1.0 == 0.0) it.toLong().toString() else it.toString()
        } ?: "—"
        Column(Modifier.padding(top = 72.dp, start = 24.dp, end = 24.dp)) {
            Text("SYNTHETIC production battery projection")
            Text("vin=" + state.selectedVin)
            Text("scale=" + scale)
            for ((field, raw) in listOf("a" to 1.0, "w" to 1.0, "ah" to 1.0, "kwh" to 1.0,
                "soc" to 50.0, "v" to 72.0, "temp" to 25.0, "cycles" to 7.0)) {
                Text(field + "=" + shown(batteryDisplayValue(raw, field, scale)))
            }
            for (field in listOf("a", "w", "ah", "kwh")) {
                Text("unknown-" + field + "=" + shown(batteryDisplayValue(null, field, scale)))
            }
        }
    }
    /** Private reflection is confined to this explicitly opted-in test source set. */
    private fun syntheticRepository(): CouiRepository {
        check(packageName.endsWith(".featureprobe"))
        val repository = CouiRepository(this, CouiTransport { error("Unexpected fixture transport request") })
        val record = JSONObject().put("rideId", "synthetic-trip")
            .put("startTime", "2023-11-14 22:13:20").put("endTime", "2023-11-14 22:14:20")
            .put("rideMileage", 0.647).put("ridingTimeUnitMinute", 1).put("maxSpeed", 30)
            .put("startAddr", JSONObject().put("name", "SYNTHETIC START").toString())
            .put("endAddr", JSONObject().put("name", "SYNTHETIC END").toString()).put("trajectory", SYNTHETIC_TRACK)
        val reply = CouiReply(ok = true, data = JSONArray().put(JSONObject().put("historyList", JSONArray().put(record))))
        val fixture = CouiState(
            vehicles = listOf(CouiVehicle("SYNTHETIC-NOT-A-VIN", "Synthetic fixture", "")),
            selectedVin = "SYNTHETIC-NOT-A-VIN", demo = true,
            responses = mapOf("ride_track" to reply, "msg_list" to CouiReply(ok = true,
                data = JSONObject().put("list", JSONArray())), "msg_unread" to CouiReply(ok = true,
                data = JSONObject().put("noRead", 0))),
        )
        val field = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutable = field.get(repository) as MutableStateFlow<CouiState>
        mutable.value = fixture
        return repository
    }
    companion object {
        const val SYNTHETIC_DUAL_A = "SYNTHETIC-DUAL-A"
        const val SYNTHETIC_DUAL_B = "SYNTHETIC-DUAL-B"
        // 完全合成的位置和毫秒时间，不能引用真实账号、VIN 或骑行数据。
        private const val SYNTHETIC_TRACK = "12.0,8.0,10,1700000000000,0&12.0010,8.0002,20,1700000010000,114&12.0016,8.0012,30,1700000020000,244&12.0028,8.0016,28,1700000030000,384&12.0035,8.0008,22,1700000045000,502&12.0048,8.0010,25,1700000060000,647"
    }
}
