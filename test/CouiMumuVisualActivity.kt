package io.github.lswlc33.zeehowebnext

import android.app.Application
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.data.AppState as SharedState
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.ui.ZeehoCouiApp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.UUID

private const val PROBE_ID = "io.github.lswlc33.zeehocoui.mumuaccept20261208"
private const val VEHICLE = "SYNTHETIC_VISUAL_VEHICLE"
private const val USER_ID = "synthetic-visual-user"

class CouiMumuVisualApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        check(packageName == PROBE_ID)
        check(checkSelfPermission("android.permission.INTERNET") == PackageManager.PERMISSION_DENIED)
    }
}

/** Explicit test source only: production root, navigation and pages; synthetic memory state, no network. */
class CouiMumuVisualActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        check(packageName == PROBE_ID)
        val scenario = intent.getStringExtra("scenario") ?: "fixture"
        val route = intent.getStringExtra("route").orEmpty()
        val apple = intent.getBooleanExtra("apple", false)
        val initial = if (scenario == "empty" || scenario == "storage_error") null else AppSnapshotCodec.encode(SharedState(
            accounts = listOf(AppAccount("synthetic_visual", "SYNTHETIC_VISUAL_TOKEN_ONLY", USER_ID, "验收账号", "离线合成用户")),
            currentAccountId = "synthetic_visual",
            vehicles = listOf(AppVehicle(VEHICLE, "离线验收车辆", "synthetic_visual", buildJsonObject {
                put("vinNo", VEHICLE); put("vehicleName", "离线验收车辆"); put("vehicleType", "AE6"); put("deviceName", "AE6")
            })), selectedVin = VEHICLE, selectedVehicleAccountId = "synthetic_visual", mapVisible = false, accountsLoaded = true))
        val store = object : SecureAppStore {
            var saved = initial
            override suspend fun read(): String? { if (scenario == "storage_error") throw AppFailure("STORAGE_READ"); return saved }
            override suspend fun write(value: String) { saved = value }
        }
        val platform = object : AppPlatform {
            override fun nowMillis() = System.currentTimeMillis()
            override fun randomId() = UUID.randomUUID().toString()
            override fun digest(algorithm: String, bytes: ByteArray) = MessageDigest.getInstance(algorithm).digest(bytes)
            override fun encryptUnlockSecret(vin: String, lockFlag: Int): String = throw AppFailure("OFFLINE_WRITE_REJECTED")
        }
        val repository = AppRepository(store, platform, AppTransport { request ->
            if (scenario == "loading") delay(20_000)
            if (scenario == "network_error") AppReply(code = "NETWORK", receivedAt = platform.nowMillis())
            else {
                val data: JsonElement = when (request.endpointId) {
                    "vehicle_list" -> buildJsonArray { add(buildJsonObject { put("vinNo", VEHICLE); put("vehicleName", "离线验收车辆"); put("deviceName", "AE6") }) }
                    "account_uid_like", "account_uid_activity", "account_uid_favorite" -> buildJsonObject { put("ps0004_01_004_VO", buildJsonObject { put("id", USER_ID) }) }
                    "user_info" -> buildJsonObject { put("nickName", "离线合成用户"); put("signature", "MuMu 离线视觉验收") }
                    "vehicle_home" -> buildJsonObject { put("headLock", "1"); put("seatLock", "1"); put("online", "1"); put("chargeState", "0"); put("soc", 72); put("voltage", 73.2); put("totalMileage", 1256.5); put("remainMileage", 68) }
                    "battery_info" -> buildJsonObject { put("batteryInfoList", buildJsonArray { add(buildJsonObject { put("voltage", 73.2); put("soc", 72); put("batteryTemp", 26) }) }) }
                    "vehicle_set_items", "vehicle_set_info", "charge_power_options" -> JsonObject(emptyMap())
                    "car_share_list", "nfc_list", "ride_month", "ride_track", "custom_audio_list", "wallpaper_page", "tire_stats_24h", "tire_stats_7d", "msg_list" -> JsonArray(emptyList())
                    else -> JsonObject(emptyMap())
                }
                AppReply(ok = true, code = "10000", data = data, http = 200, requestAt = platform.nowMillis(), receivedAt = platform.nowMillis())
            }
        })
        val files = object : PlatformFileExchange {
            override suspend fun importJson(): String? = null
            override suspend fun exportJson(suggestedName: String, json: String) = false
        }
        val host = object : RepositorySystemHostPort(repository) {
            override val capabilities = setOf("background", "notifications", "notification_history", "widgets", "logs", "cache", "automation", "tasks", "capture", "recovery", "messages", "services")
            override suspend fun read(section: String, identity: SystemHostIdentity, args: JsonObject) = buildJsonObject {
                put("enabled", false); put("rows", JsonArray(emptyList())); put("groups", JsonObject(emptyMap())); put("allowed", false)
            }
            override suspend fun perform(action: String, identity: SystemHostIdentity, args: JsonObject): JsonObject = throw AppFailure("OFFLINE_WRITE_REJECTED")
        }
        setContent {
            var pending by remember { mutableStateOf(if (route.isBlank()) null else PendingHostRequest("visual-" + UUID.randomUUID(), AppHostRequestKind.OpenRoute, route = route)) }
            var backEnabled by remember { mutableStateOf(false) }
            var goBack by remember { mutableStateOf<(() -> Unit)?>(null) }
            BackHandler(enabled = backEnabled) { goBack?.invoke() }
            val offlineMedia = remember { object : MediaHostPort by NoMediaHostPort {
                override fun createResourceClient(): io.ktor.client.HttpClient? = null
            } }
            CompositionLocalProvider(LocalSystemHostPort provides host, LocalMediaHostPort provides offlineMedia) {
                ZeehoCouiApp(repository, files,
                    capabilities = AppHostCapabilities(androidSystem = !apple, widgets = !apple, diagnostics = apple, androidProjection = !apple, carWithin = apple),
                    iosDiagnosticsEnabled = apple,
                    hostRequest = pending, hostRequestCurrent = { true }, onDismissHostRequest = { pending = null },
                    onBackHandler = { enabled, action -> backEnabled = enabled; goBack = action },
                    onDarkChanged = { dark -> enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                        navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }) })
            }
        }
    }
}
