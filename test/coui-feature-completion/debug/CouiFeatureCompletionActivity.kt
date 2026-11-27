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
import androidx.compose.foundation.layout.width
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
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 仅 -I 显式启用的独立包测试；空仓库不 initialize，轨迹完全合成。 */
class CouiFeatureCompletionActivity : ComponentActivity() {
    var showTrack by mutableStateOf(true)
    var showMessages by mutableStateOf(true)
    var mountMessages by mutableStateOf(true)
    internal var externalProbe: ExternalDeviceController? = null
    val unexpectedFixtureRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile var syntheticMessageLoads = 0
        private set
    @Volatile internal var messageProbeRepository: CouiRepository? = null
        private set
    // Synthetic VIN only, no accounts/repository/transport on the dual page.
    var dualVin by mutableStateOf(SYNTHETIC_DUAL_A)
    @Volatile var dualMount: Any? = null
        private set
    @Volatile var actualDark = false
        private set
    internal lateinit var updateDialogs: CouiUpdateDialogsState
    private val rideChartCase get() = intent.getStringExtra("page")?.takeIf { it == "ride-soc" || it == "ride-soc-missing" }
    // The history reader drops old/future samples. Keep the synthetic route and native samples on the same clock.
    private val fixtureStart by lazy { (System.currentTimeMillis() / 60_000 - 120) * 60_000 }
    private val batteryChart get() = intent.getStringExtra("page") == "battery-ocv"
    private val chartVin get() = when {
        batteryChart -> "SYNTHETIC-OCV"
        rideChartCase == "ride-soc-missing" -> "SYNTHETIC-SOC-MISSING"
        else -> "SYNTHETIC-SOC"
    }

    private fun rideClock(time: Long): String = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", java.util.Locale.ROOT)
        .format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    private fun seedChartHistory() {
        val prefs = getSharedPreferences("webnext_native", MODE_PRIVATE)
        check(prefs.edit().putString("account_id", RIDE_ACCOUNT).putString("vehicle_account_id", RIDE_ACCOUNT)
            .putString("uid", RIDE_ACCOUNT).putString("vehicle_uid", RIDE_ACCOUNT)
            .putString("token", RIDE_TOKEN).putString("vehicle_token", RIDE_TOKEN).putString("vin", chartVin).commit())
        val points = when {
            batteryChart -> listOf(20 to 64.0, 50 to 78.0, 70 to 72.0, 90 to 84.0).mapIndexed { index, (soc, voltage) ->
                BatteryHistory.Rec(fixtureStart + index * 60_000L, voltage, 3.0, voltage * 3,
                    soc, 23, 0, 1, -1, -1)
            }
            rideChartCase == "ride-soc-missing" -> emptyList()
            else -> listOf(-40 to 99, -20 to 94, 0 to 83, 10 to 82, 10 to 82, 20 to 82,
                45 to 81, 60 to 79, 70 to 77, 90 to 70, 100 to 65).map { (offset, soc) ->
                BatteryHistory.Rec(fixtureStart + offset * 1000L, 72.0, 3.0, 216.0, soc, 23, 0, 1, -1, -1)
            }
        }
        if (batteryChart) check(PanelStore.put(this, "zeeho.cap.v1.series", JSONObject().put(chartVin, 20).toString()))
        // Reuse the real encoder but bypass the recorder's rate limit and side effects.
        val fileFor = BatteryHistory::class.java.getDeclaredMethod("fileFor", android.content.Context::class.java, String::class.java)
            .apply { isAccessible = true }
        val rewrite = BatteryHistory::class.java.getDeclaredMethod("rewrite", File::class.java, List::class.java)
            .apply { isAccessible = true }
        rewrite.invoke(null, fileFor.invoke(null, this, chartVin), points)
    }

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
        // Real callers open this panel after their Scaffold has mounted. The runner does the same.
        if (intent.getStringExtra("page") == "refactor-messages") showMessages = false
        val fixturePage = rideChartCase != null || batteryChart || intent.getStringExtra("page") in setOf("signin", "messages", "ride", "map", "updates", "refactor-messages", "migration")
        // This transport can never fall through to credentials, account APIs or vehicle control.
        val repository by lazy { if (fixturePage) syntheticRepository() else CouiRepository(this) }
        if (intent.getStringExtra("page") == "ride" || rideChartCase != null) {
            // Isolated package only: prove default collapse independently of global privacy hiding.
            check(PanelStore.put(this, "zeeho.map-visibility.v1", "{\"home\":false,\"ride\":true}"))
        }
        if (rideChartCase != null || batteryChart) seedChartHistory()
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
                            "refactor-messages" -> {
                                val state by repository.state.collectAsState()
                                if (mountMessages) CouiTopBarMessageSheet(showMessages, state, repository, { showMessages = false })
                            }
                            "migration" -> CouiMigrationPage(repository, { finish() })
                            "external" -> {
                                val external = remember { ExternalDeviceController(this, null) { false }.also { externalProbe = it } }
                                androidx.compose.runtime.DisposableEffect(external) { onDispose { external.close() } }
                                CouiExternalDevicesPage(external, { finish() })
                            }
                            "ride-chart" -> CouiPage(title = getString(R.string.rdv_speed_soc_chart), onBack = { finish() }) {
                                item { io.github.suqi8.coui.kmp.basic.Card(Modifier.padding(horizontal = 16.dp)) {
                                    CouiRideHistoryChart(
                                        speed = listOf(CouiHistoryPoint(1700000000000, 10.0), CouiHistoryPoint(1700000010000, 30.0),
                                            CouiHistoryPoint(1700000020000, null), CouiHistoryPoint(1700000030000, 20.0)),
                                        soc = listOf(CouiHistoryPoint(1700000000000, 80.0), CouiHistoryPoint(1700000010000, 79.0),
                                            CouiHistoryPoint(1700000020000, null), CouiHistoryPoint(1700000030000, 77.0)),
                                        summary = {},
                                    )
                                } }
                            }
                            "updates" -> CouiSystemDialogs(updateDialogs, foregroundOpen = 0)
                            "ride" -> CouiRideDetailPage("2023-11-14", "synthetic-trip", repository, { finish() })
                            "ride-soc", "ride-soc-missing" -> CouiRideDetailPage(rideClock(fixtureStart).take(10),
                                "synthetic-trip", repository, { finish() })
                            "battery-ocv" -> CouiBatteryPage(repository, { finish() })
                            "charge-chart" -> CouiPage(title = getString(R.string.ch_charge_title), onBack = { finish() }) {
                                item {
                                    Column(Modifier.padding(start = 16.dp)) {
                                        CouiHistoryChart(title = "SOC", unit = "%", points = (0..6).map {
                                            CouiHistoryPoint(fixtureStart + it * 8 * 3_600_000L, 20.0 + it * 11)
                                        }, modifier = Modifier.width(260.dp), fixedMin = 0.0, fixedMax = 100.0)
                                    }
                                }
                            }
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
        val durableMessages = intent.getStringExtra("page") == "refactor-messages"
        val messages = JSONArray()
            .put(JSONObject().put("id", SYNTHETIC_MESSAGE_A).put("title", "SYNTHETIC MESSAGE A").put("unread", true))
            .put(JSONObject().put("messageId", SYNTHETIC_MESSAGE_B).put("title", "SYNTHETIC MESSAGE B").put("unread", true))
            .put(JSONObject().put("title", "SYNTHETIC IDLESS MESSAGE").put("unread", true))
        // Light exercises the normalized id/messageId contract; dark exercises the real server wire shape.
        val messageData = if (intent.getBooleanExtra("dark", false)) JSONObject().put("messageVOList", JSONArray()
            .put(JSONObject().put("messageId", SYNTHETIC_MESSAGE_A).put("content", "SYNTHETIC MESSAGE A").put("unread", "0"))
            .put(JSONObject().put("messageId", SYNTHETIC_MESSAGE_B).put("content", "SYNTHETIC MESSAGE B").put("unread", "0"))
            .put(JSONObject().put("content", "SYNTHETIC IDLESS MESSAGE").put("unread", "0")))
            else JSONObject().put("list", messages)
        val repository = CouiRepository(this, CouiTransport { request ->
            when {
                durableMessages && request.endpoint.id == "msg_list" -> {
                    syntheticMessageLoads++
                    CouiReply(ok = true, data = messageData)
                }
                durableMessages && request.endpoint.id == "msg_unread" -> CouiReply(ok = true, data = JSONObject().put("noRead", 3))
                else -> {
                    unexpectedFixtureRequests += request.endpoint.id
                    error("Unexpected fixture transport request: " + request.endpoint.id)
                }
            }
        })
        val chartFixture = rideChartCase != null || batteryChart
        val track = if (rideChartCase == null) SYNTHETIC_TRACK else SYNTHETIC_TRACK.split('&').joinToString("&") { row ->
            row.split(',').toMutableList().apply { this[3] = (this[3].toLong() - 1700000000000L + fixtureStart).toString() }
                .joinToString(",")
        }
        val record = JSONObject().put("rideId", "synthetic-trip")
            .put("startTime", if (chartFixture) rideClock(fixtureStart) else "2023-11-14 22:13:20")
            .put("endTime", if (chartFixture) rideClock(fixtureStart + 60_000) else "2023-11-14 22:14:20")
            .put("rideMileage", 0.647).put("ridingTimeUnitMinute", 1).put("maxSpeed", 30)
            .put("startAddr", JSONObject().put("name", "SYNTHETIC START").toString())
            .put("endAddr", JSONObject().put("name", "SYNTHETIC END").toString()).put("trajectory", track)
        val reply = CouiReply(ok = true, data = JSONArray().put(JSONObject().put("historyList", JSONArray().put(record))))
        val fixture = CouiState(
            accounts = if (chartFixture) listOf(CouiAccount(RIDE_ACCOUNT, RIDE_TOKEN, RIDE_ACCOUNT)) else emptyList(),
            currentAccountId = if (chartFixture) RIDE_ACCOUNT else "",
            vehicles = listOf(CouiVehicle(if (chartFixture) chartVin else "SYNTHETIC-NOT-A-VIN", "Synthetic fixture",
                if (chartFixture) RIDE_ACCOUNT else "")),
            selectedVin = if (chartFixture) chartVin else "SYNTHETIC-NOT-A-VIN", demo = !batteryChart,
            responses = mapOf("ride_track" to reply, "msg_list" to CouiReply(ok = true,
                data = JSONObject().put("list", JSONArray())), "msg_unread" to CouiReply(ok = true,
                data = JSONObject().put("noRead", 0))),
        )
        val field = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutable = field.get(repository) as MutableStateFlow<CouiState>
        // Non-demo synthetic identity is required to exercise the real durable local-read path.
        // Bypass initialize only in this opt-in source set: never load private account storage or hydrate credentials.
        if (durableMessages) {
            messageProbeRepository = repository
            CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repository, true)
            mutable.value = fixture.copy(accounts = listOf(CouiAccount(SYNTHETIC_MESSAGE_ACCOUNT, "SYNTHETIC-NON-CREDENTIAL", SYNTHETIC_MESSAGE_USER)),
                currentAccountId = SYNTHETIC_MESSAGE_ACCOUNT, demo = false)
        } else mutable.value = fixture
        return repository
    }
    companion object {
        private const val RIDE_ACCOUNT = "SYNTHETIC-RIDE-ACCOUNT"
        private const val RIDE_TOKEN = "SYNTHETIC-RIDE-NON-CREDENTIAL"
        const val SYNTHETIC_MESSAGE_ACCOUNT = "SYNTHETIC-MESSAGE-ACCOUNT"
        const val SYNTHETIC_MESSAGE_USER = "SYNTHETIC-MESSAGE-USER"
        const val SYNTHETIC_MESSAGE_A = "SYNTHETIC-MESSAGE-ID-A"
        const val SYNTHETIC_MESSAGE_B = "SYNTHETIC-MESSAGE-ID-B"
        const val SYNTHETIC_DUAL_A = "SYNTHETIC-DUAL-A"
        const val SYNTHETIC_DUAL_B = "SYNTHETIC-DUAL-B"
        // 完全合成的位置和毫秒时间，不能引用真实账号、VIN 或骑行数据。
        private const val SYNTHETIC_TRACK = "12.0,8.0,10,1700000000000,0&12.0010,8.0002,20,1700000010000,114&12.0016,8.0012,30,1700000020000,244&12.0028,8.0016,28,1700000030000,384&12.0035,8.0008,22,1700000045000,502&12.0048,8.0010,25,1700000060000,647"
    }
}
