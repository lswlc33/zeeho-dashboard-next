package io.github.lswlc33.zeehowebnext

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.COUIPopupUtils.Companion.COUIPopupHost
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

private fun acceptanceChineseContext(base: Context): Context = base.createConfigurationContext(
    Configuration(base.resources.configuration).apply { setLocales(LocaleList(Locale.SIMPLIFIED_CHINESE)) }
)

/** Opt-in only. Do not initialize production background services, accounts, or schedulers. */
class CouiUiAcceptanceApplication : Application() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(acceptanceChineseContext(base))

    override fun onCreate() {
        super.onCreate()
        check(packageName == ACCEPTANCE_PACKAGE)
        check(checkSelfPermission("android.permission.INTERNET") == PackageManager.PERMISSION_DENIED)
    }
}

internal const val ACCEPTANCE_PACKAGE = "io.github.lswlc33.zeehocoui.uiaccept20261128"
private const val SYNTHETIC_ACCOUNT = "SYNTHETIC-ACCEPTANCE-ACCOUNT"
private const val SYNTHETIC_TOKEN = "SYNTHETIC-NOT-A-CREDENTIAL"
private const val SYNTHETIC_VIN = "SYNTHETIC-ACCEPTANCE-NOT-VIN"

/** Real production pages, synthetic inputs only; no account initialize() and no transport fallthrough. */
class CouiUiAcceptanceActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(acceptanceChineseContext(base))

    val unexpectedFixtureRequests = CopyOnWriteArrayList<String>()
    val fixtureRequests = CopyOnWriteArrayList<String>()
    val firmwareTargets = CopyOnWriteArrayList<String>()
    @Volatile var actualDark = false
        private set
    @Volatile var lastDestination = ""
        private set
    @Volatile internal var wallpaperEdits = WallpaperTransform() to WallpaperTransform()
        private set
    private val fixtureStart = (System.currentTimeMillis() / 60_000 - 120) * 60_000
    val fixtureDate: String get() = Instant.ofEpochMilli(fixtureStart).atZone(ZoneId.systemDefault()).toLocalDate().toString()
    private val trackText by lazy {
        (0..32).joinToString("&") { index ->
            val seconds = index * 12L + (index / 4) * 5
            val lon = 12.0 + index * 0.0007
            val lat = 8.0 + kotlin.math.sin(index / 4.0) * 0.0015 + index * 0.0001
            val speed = listOf(10, 10, 28, 50, 50, 30, 0, 14, 30)[index % 9]
            listOf(lon, lat, speed, fixtureStart + seconds * 1000, index * 85).joinToString(",")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(packageName == ACCEPTANCE_PACKAGE)
        check(checkSelfPermission("android.permission.INTERNET") == PackageManager.PERMISSION_DENIED)
        requestedOrientation = if (intent.getBooleanExtra("landscape", false))
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        enableEdgeToEdge()
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !intent.getBooleanExtra("dark", false)
            isAppearanceLightNavigationBars = !intent.getBooleanExtra("dark", false)
        }
        seedLocalHistory()
        val hidden = intent.getStringExtra("page") == "map-hidden"
        check(PanelStore.put(this, "zeeho.map-visibility.v1", JSONObject().put("home", !hidden).put("ride", !hidden).toString()))
        val repository = fixtureRepository()
        val root = intent.getStringExtra("page") ?: "map"
        setContent {
            val controller = rememberCouiThemeController(
                if (intent.getBooleanExtra("dark", false)) "dark" else "light", "green", monetEnabled = false,
            )
            COUITheme(controller = controller, textStyles = CouiFonts.textStyles()) {
                val dark = COUITheme.colorScheme.isDark
                SideEffect { actualDark = dark }
                CompositionLocalProvider(LocalCouiBlurEnabled provides true, LocalCOUIMaterialEffectEnabled provides true,
                    io.github.suqi8.coui.kmp.squircle.LocalSquircleEnabled provides true) {
                    Scaffold(popupHost = { COUIPopupHost() }) {
                        var route by remember { mutableStateOf(root) }
                        fun open(destination: String) { lastDestination = destination; route = destination }
                        val back = { if (route != root) route = root else finish() }
                        BackHandler { back() }
                        key(route) {
                            when (route) {
                                "map", "map-hidden" -> {
                                    val state by repository.state.collectAsState()
                                    CouiBigMapPage(state, repository, back)
                                }
                                "ride-month" -> CouiHistoryPage("ride", repository, back,
                                    onOpenRideDay = { open("ride-day") }, onOpenRideTrip = { _, _ -> open("ride-detail") })
                                "ride-day" -> CouiHistoryPage("ride", repository, back, rideDate = fixtureDate,
                                    onOpenRideTrip = { _, _ -> open("ride-detail") })
                                "ride-detail" -> CouiRideDetailPage(fixtureDate, "synthetic-acceptance-trip", repository, back)
                                "battery-history" -> CouiHistoryPage("battery_history", repository, back)
                                "battery-ocv" -> CouiBatteryPage(repository, back)
                                "firmware", "firmware-current", "firmware-unknown" -> CouiFirmwareCheckPage(repository, back, onOpen = ::open)
                                "tire" -> CouiHistoryPage("tire", repository, back)
                                "ota_push" -> CouiMeterOtaPage(repository, back, onOpen = ::open)
                                "ota_settings" -> CouiMeterOtaSettingsPage(back)
                                "wallpaper", "wallpaper-framing" -> SyntheticWallpaper(back)
                                "replay" -> {
                                    val track = remember { RideTrackPolicy.parse(trackText) }
                                    check(track.samples.size >= 25)
                                    CouiRideTrackPlayer(track, onBack = back)
                                }
                                else -> error("Unrecognized isolated page: " + route)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun clock(time: Long) = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
        .format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    private fun monthReply(month: String): CouiReply {
        val selected = YearMonth.parse(month.replace('.', '-'))
        val today = LocalDate.now()
        val rows = JSONArray()
        for (number in 1..selected.lengthOfMonth()) {
            val date = selected.atDay(number)
            if (date.isAfter(today)) continue
            val mileage = if (number % 5 == 0) 0.0 else 2.0 + number % 8 * 1.7
            rows.put(JSONObject().put("date", date.toString().replace('-', '.')).put("rideMileage", mileage)
                .put("ridingTimeDayUnitMinute", mileage * 3).put("maxSpeed", if (mileage == 0.0) 0 else 42)
                .put("accelerationTimesDay", number % 4).put("brakesTimesDay", number % 3).put("bendingTimesDay", number % 5))
        }
        return CouiReply(ok = true, data = JSONObject().put("rideRecordList", rows))
    }

    private fun trackReply(): CouiReply {
        val record = JSONObject().put("rideId", "synthetic-acceptance-trip")
            .put("startTime", clock(fixtureStart)).put("endTime", clock(fixtureStart + 424_000))
            .put("rideMileage", 2.72).put("ridingTimeUnitMinute", 17).put("maxSpeed", 98).put("greenContribution", 0.64)
            .put("startAddr", JSONObject().put("name", "SYNTHETIC START").toString())
            .put("endAddr", JSONObject().put("name", "SYNTHETIC END").toString()).put("trajectory", trackText)
        val missingEnergy = JSONObject(record.toString()).put("rideId", "synthetic-acceptance-no-energy")
            .put("startTime", clock(fixtureStart - 3_600_000)).put("endTime", clock(fixtureStart - 2_580_000))
            .put("ridingTimeUnitMinute", 17).put("greenContribution", 0.36).put("trajectory", "")
            .put("startAddr", JSONObject().put("name", "SYNTHETIC UNSAMPLED START").toString())
            .put("endAddr", JSONObject().put("name", "SYNTHETIC UNSAMPLED END").toString())
        return CouiReply(ok = true, data = JSONArray().put(JSONObject().put("historyList", JSONArray().put(record).put(missingEnergy))))
    }

    private fun tireReply(): CouiReply {
        val startSeconds = fixtureStart / 1000
        fun points(position: Int, temperature: Boolean) = JSONArray().apply {
            for (index in 0..32) {
                val value = if (index == 16) JSONObject.NULL else if (temperature)
                    24.0 + 5.0 * kotlin.math.sin(index / 4.0) + position - 1
                else 2.15 + 0.45 * kotlin.math.sin(index / 3.0) + (position - 1) * 0.05
                put(JSONObject().put("time", startSeconds + index * 37L + (index / 4) * 5L).put("value", value))
            }
        }
        val rows = JSONArray()
        for (position in 1..2) rows.put(JSONObject().put("sensorPosition", position)
            .put("tirePressureStat", JSONObject().put("list", points(position, false)))
            .put("tireTempStat", JSONObject().put("list", points(position, true))))
        return CouiReply(ok = true, data = JSONObject().put("data", rows))
    }

    private fun fixtureRepository(): CouiRepository {
        val repository = CouiRepository(this, CouiTransport { request ->
            val id = request.endpoint.id
            fixtureRequests += id
            if (request.endpoint.method != "GET" || id !in setOf("ride_month", "analyse", "ride_track", "ota_info", "ota_content", "ota_check_version", "tire_stats_24h", "tire_stats_7d", "tire_monitor")) {
                unexpectedFixtureRequests += id
                error("Rejected unexpected fixture request: " + id)
            }
            when (id) {
                "ride_month" -> monthReply(request.query.getValue("month"))
                "analyse" -> CouiReply(ok = true, data = JSONObject()) // Real per-day fallback, not guessed totals.
                "ride_track" -> trackReply()
                "ota_info" -> CouiReply(ok = true, data = JSONObject()
                    .put("softwareVersion", "SW.1.03.91")
                    .put("fileInfo", JSONObject().put("fileName", "fixture-meter.bin")
                        .put("fileSize", 1024).put("fileUrl", "https://example.test/meter.bin?sign=fixture-secret")))
                "ota_content" -> CouiReply(ok = true, data = JSONObject().put("fileInfoList", JSONArray()
                    .put(JSONObject().put("fileName", "fixture-official.bin").put("fileSize", 2048)
                        .put("fileUrl", "https://example.test/official.bin?sign=fixture-secret"))))
                "ota_check_version" -> CouiReply(ok = true, data = when (intent.getStringExtra("page")) {
                    "firmware-current" -> false
                    "firmware-unknown" -> "false" // A string is not the API boolean false.
                    else -> true
                }).also { firmwareTargets += request.query["targetVersion"].orEmpty() }
                "tire_stats_24h", "tire_stats_7d" -> tireReply()
                "tire_monitor" -> CouiReply(ok = true, data = JSONObject().put("realTimeData", JSONArray()))
                else -> error("No fixture: " + id)
            }
        })
        val home = JSONObject().put("vinNo", SYNTHETIC_VIN)
            .put("location", JSONObject().put("latitude", 8.0).put("longitude", 12.0)
                .put("address", "SYNTHETIC VEHICLE LOCATION"))
        val tireCapabilities = JSONArray().put(JSONObject().put("functionCode", "TIRE_MONITORING").put("isSupport", true))
        val fixture = CouiState(accounts = listOf(CouiAccount(SYNTHETIC_ACCOUNT, SYNTHETIC_TOKEN, SYNTHETIC_ACCOUNT)),
            currentAccountId = SYNTHETIC_ACCOUNT,
            vehicles = listOf(CouiVehicle(SYNTHETIC_VIN, "SYNTHETIC FIXTURE", SYNTHETIC_ACCOUNT)),
            selectedVin = SYNTHETIC_VIN, demo = false,
            responses = mapOf("vehicle_home" to CouiReply(ok = true, data = home),
                "vehicle_set_items" to CouiReply(ok = true, data = tireCapabilities)))
        // Test-source-only reflection: never load private accounts or call initialize().
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repository, true)
        val field = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val state = field.get(repository) as MutableStateFlow<CouiState>
        state.value = fixture
        return repository
    }

    private fun seedLocalHistory() {
        check(packageName == ACCEPTANCE_PACKAGE)
        check(getSharedPreferences("webnext_native", MODE_PRIVATE).edit()
            .putString("account_id", SYNTHETIC_ACCOUNT).putString("vehicle_account_id", SYNTHETIC_ACCOUNT)
            .putString("uid", SYNTHETIC_ACCOUNT).putString("vehicle_uid", SYNTHETIC_ACCOUNT)
            .putString("token", SYNTHETIC_TOKEN).putString("vehicle_token", SYNTHETIC_TOKEN).putString("vin", SYNTHETIC_VIN).commit())
        val ocv = intent.getStringExtra("page") == "battery-ocv"
        if (ocv) check(PanelStore.put(this, "zeeho.cap.v1.series", JSONObject().put(SYNTHETIC_VIN, 20).toString()))
        val samples = buildList {
            // Synthetic 20-series resting plateaus: four 5-minute observations per SOC bin.
            // The last old point is 95 minutes before the sampled trip, safely outside BOTH trip windows.
            for (index in 0 until 60) {
                val soc = 90 - (index / 4) * 5
                val voltage = 60.0 + soc * 0.27
                add(BatteryHistory.Rec(fixtureStart - 390 * 60_000L + index * 5 * 60_000L,
                    voltage, 0.1, voltage * 0.1, soc, 23, 0, 0, -1, -1))
            }
            // Exactly 90 -> 66 in the actual irregular 424-second trip; recorded riding time is separately 17min.
            for (index in 0..32) {
                val seconds = index * 12L + (index / 4) * 5
                add(BatteryHistory.Rec(fixtureStart + seconds * 1000, 72.0 + kotlin.math.sin(index / 3.0),
                    3.0, 216.0, 90 - kotlin.math.round(index * 24.0 / 32).toInt(), 23, 0, 1, index * 85, -1))
            }
        }
        val fileFor = BatteryHistory::class.java.getDeclaredMethod("fileFor", android.content.Context::class.java, String::class.java).apply { isAccessible = true }
        val rewrite = BatteryHistory::class.java.getDeclaredMethod("rewrite", File::class.java, List::class.java).apply { isAccessible = true }
        rewrite.invoke(null, fileFor.invoke(null, this, SYNTHETIC_VIN), samples)
    }

    @Composable
    private fun SyntheticWallpaper(onBack: () -> Unit) {
        val canvas = remember { WallpaperCanvas(1024, 600) }
        val source = remember { syntheticImage() }
        val main = remember { WallpaperLayerDraft().apply { select(source) } }
        val speed = remember { WallpaperLayerDraft().apply { select(source) } }
        val alive = remember { AtomicBoolean(true) }
        DisposableEffect(Unit) { onDispose { alive.set(false) } }
        val mainFrame = WallpaperFraming(canvas, WallpaperLayer.MAIN, main.edit)
        val speedFrame = WallpaperFraming(canvas, WallpaperLayer.SPEED, speed.edit)
        RenderWallpaperLayer(main, mainFrame, WallpaperEditorOutput.CLOUD_JPEG, alive::get)
        RenderWallpaperLayer(speed, speedFrame, WallpaperEditorOutput.CLOUD_JPEG, alive::get)
        var name by remember { mutableStateOf("SYNTHETIC WALLPAPER") }
        var layer by remember { mutableStateOf<WallpaperLayer?>(null) }
        val close = { if (layer == null) onBack() else layer = null }
        val active = layer
        val committed = main.edit to speed.edit
        SideEffect { wallpaperEdits = committed }
        BackHandler(onBack = close)
        if (active != null) WallpaperFramingPage(canvas, main, speed, active, alive::get, close, close)
        else WallpaperCloudEditorLayout(canvas, main, speed, name, enabled = true, busy = false, message = 0,
            submitEnabled = false, onNameChange = { name = it },
            onChooseMain = { layer = WallpaperLayer.MAIN }, onChooseSpeed = { layer = WallpaperLayer.SPEED },
            onSubmit = { error("Upload is deliberately disabled in isolated acceptance") }, onBack = onBack)
    }

    private fun syntheticImage(): Uri {
        val file = File(cacheDir, "synthetic-wallpaper-source.jpg")
        val bitmap = Bitmap.createBitmap(1600, 1000, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, 1600f, 1000f, intArrayOf(0xff175c70.toInt(), 0xff63c5a4.toInt(), 0xfff4c66d.toInt()), null, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, 1600f, 1000f, paint)
            paint.shader = null; paint.color = android.graphics.Color.WHITE; paint.textSize = 80f
            canvas.drawText("SYNTHETIC", 170f, 340f, paint)
            paint.textSize = 170f; canvas.drawText("72", 690f, 650f, paint)
            paint.textSize = 44f; canvas.drawText("ISOLATED UI FIXTURE", 470f, 820f, paint)
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        } finally { bitmap.recycle() }
        return Uri.fromFile(file)
    }
}
