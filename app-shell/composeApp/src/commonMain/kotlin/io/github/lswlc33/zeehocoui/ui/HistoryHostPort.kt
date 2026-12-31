package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehoshared.BatteryAnalysis
import kotlinx.serialization.json.JsonObject

/** Platform storage only. Cloud reads always use AppRepository.callFeature in common code. */
data class HistoryReadRequest(
    val identity: AppFeatureIdentity,
    val range: String = "24h",
    val fromMs: Long? = null,
    val toMs: Long? = null,
    val includeAnalysis: Boolean = false,
    val force: Boolean = false,
    /** Read only the persisted battery_info voltage/temperature observations. */
    val telemetryOnly: Boolean = false,
)

data class HistoryHostReadout(
    val identity: AppFeatureIdentity,
    val samples: List<AppHistorySample> = emptyList(),
    val analysis: BatteryAnalysis = BatteryAnalysis(),
    val chargeHistory: JsonObject? = null,
    val localAnalysisAvailable: Boolean = false,
    val error: Boolean = false,
    /** Charging points and the first valid point after missing timestamps break SOC interpolation. */
    val socBreaks: Set<Long> = emptySet(),
)

/** Local manual pack specifications. An empty pair clears the override, never substitutes SOC/SOH. */
data class HistoryBatterySpec(val voltage: Double?, val ampHours: Double?, val series: Int?, val dual: Boolean) {
    val valid: Boolean get() = (voltage == null && ampHours == null ||
        voltage?.let { it.isFinite() && it in 1.0..160.0 } == true &&
            ampHours?.let { it.isFinite() && it in 0.1..5000.0 } == true) && (series == null || series in 1..40)
}

internal fun historyBatterySpec(voltage: String, ampHours: String, series: String, dual: Boolean): HistoryBatterySpec? {
    if ((voltage.isBlank()) != (ampHours.isBlank())) return null
    val v = if (voltage.isBlank()) null else voltage.toDoubleOrNull() ?: return null
    val a = if (ampHours.isBlank()) null else ampHours.toDoubleOrNull() ?: return null
    val cells = if (series.isBlank()) null else series.toIntOrNull() ?: return null
    return HistoryBatterySpec(v, a, cells, dual).takeIf { it.valid }
}

/**
 * Shared vehicle/ride map values use the service GCJ-02 basis. `latitude` remains first and
 * `longitude` second; common code never applies a visual offset or swaps axes. Both platforms
 * preserve this basis for China map overlays and convert WGS-84 device fixes to GCJ-02 for
 * comparisons and camera fitting. iOS retains WGS-84 separately for geocoding/navigation APIs.
 */
data class HistoryMapPoint(val latitude: Double, val longitude: Double, val gapBefore: Boolean = false, val speedKmh: Double? = null)
data class ProjectionNavCity(val name: String, val code: String, val adcode: String = code)
enum class ProjectionPlaceKind { Charging, Parking, Hospital, School, Residential, Building, Shop, Food, Other }
data class ProjectionNavPlace(
    val id: String, val name: String, val district: String, val address: String, val point: HistoryMapPoint,
    val kind: ProjectionPlaceKind = ProjectionPlaceKind.Other,
)
data class ProjectionNavStep(val instruction: String, val distanceMeters: Long, val action: String, val road: String, val endPointIndex: Int)
data class ProjectionNavRoute(val points: List<HistoryMapPoint>, val distanceMeters: Long, val durationSeconds: Long, val steps: List<ProjectionNavStep> = emptyList(), val usedMode: ProjectionNavMode = ProjectionNavMode.Driving)
enum class ProjectionNavMode { Driving, Motorcycle, Bicycle }
enum class ProjectionFullscreenOrientation { Landscape, Portrait, Auto }
data class ProjectionNavigationPreferences(
    val orientation: ProjectionFullscreenOrientation = ProjectionFullscreenOrientation.Landscape,
    val theme: Int = 2,
    val mode: ProjectionNavMode = ProjectionNavMode.Driving,
    val width: Int = 1280,
    val height: Int = 720,
)
enum class ProjectionMapCameraAction { None, Follow, Overview }
/** Camera orientation for the interactive projection map. */
enum class ProjectionMapHeadingMode { Phone, North, Route }
data class ProjectionNavWeather(val weather: String, val temperature: String, val wind: String, val humidity: String, val reportTime: String)
data class ProjectionNavTrafficRoad(val status: Int, val points: List<HistoryMapPoint>, val name: String = "")
data class ProjectionNavTraffic(val summary: String, val roads: List<ProjectionNavTrafficRoad>)
/** Complete local map state for the projection navigation surface. All coordinates are GCJ-02. */
data class ProjectionMapRequest(
    val identity: AppFeatureIdentity,
    val visible: Boolean,
    val origin: HistoryMapPoint? = null,
    val destination: ProjectionNavPlace? = null,
    val route: List<HistoryMapPoint> = emptyList(),
    val labels: ProjectionMapLabels = ProjectionMapLabels(),
    val dark: Boolean = false,
    val interactive: Boolean = false,
    val zoom: Double = 16.3,
    val headingDegrees: Double? = null,
    val resetKey: Int = 0,
    val traffic: List<ProjectionNavTrafficRoad> = emptyList(),
    val cameraAction: ProjectionMapCameraAction = ProjectionMapCameraAction.None,
    val cameraActionId: Int = 0,
    /** Phone keeps the current device/map heading, North locks north to the top, and Route follows the next leg. */
    val headingMode: ProjectionMapHeadingMode = ProjectionMapHeadingMode.Route,
    /** Target point position inside the map viewport, 0 at the start edge and 1 at the end edge. */
    val targetScreenX: Float = 0.5f,
    val targetScreenY: Float = 0.5f,
    /** Receives camera gesture results so the shared HUD can show the real map bearing and zoom. */
    val onCameraIdle: (bearing: Double, zoom: Double) -> Unit = { _, _ -> },
    /** Stops automatic camera updates while the user has moved the map away from the guided view. */
    val cameraPaused: Boolean = false,
    /** Fires when the user pans or rotates the map, so the HUD can leave follow mode. */
    val onUserGesture: (() -> Unit)? = null,
    /** Reports the origin marker position as viewport fractions so the compass can follow the map. */
    val onOriginPosition: ((x: Float, y: Float) -> Unit)? = null,
)
enum class HistoryMapMode { Vehicle, Me, Both }
enum class HistoryMapLocationError { Permission, NoService, Timeout, Unsupported, Other }
data class HistoryMapLocationState(
    val point: HistoryMapPoint? = null, val locating: Boolean = false, val error: HistoryMapLocationError? = null,
    val headingDegrees: Double? = null,
)
enum class HistoryMapNavigationProvider { Amap, Baidu, Tencent, Google }
data class HistoryMapRequest(
    val identity: AppFeatureIdentity,
    val visible: Boolean,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val track: List<HistoryMapPoint> = emptyList(),
    val recenter: Int = 0,
    /** Callers increment this when a device fix is needed; composing a map never requests permission. */
    val locate: Int = 0,
    /** Keep device location updates active only while the parking page is visible and focused. */
    val locationActive: Boolean = false,
    /** Home previews allow the enclosing card to handle taps; detail maps accept gestures. */
    val interactive: Boolean = true,
    val satellite: Boolean = false,
    val darkMode: Boolean? = null,
    /** Null keeps the ride-map behaviour; parking explicitly chooses its displayed positions. */
    val mode: HistoryMapMode? = null,
    val zoom: Double = 16.0,
    val onLocation: ((HistoryMapLocationState) -> Unit)? = null,
    val playhead: HistoryMapPoint? = null,
    val followPlayhead: Boolean = false,
    val viewportAction: String = "",
    val viewportActionId: Int = 0,
    /** Explicit consent for this expanded ride; it never changes the Home privacy preference. */
    val rideVisible: Boolean = false,
    /** Interactive parking keeps its viewport across position refreshes; previews still follow. */
    val preserveViewportOnPositionUpdate: Boolean = false,
    val parkingVisit: ParkingMapVisit? = null,
) {
    fun canDisplay(): Boolean = visible && (track.isEmpty() || rideVisible) && parkingVisit?.allows(identity) != false
}

/** Implementations must revalidate both the shared capture and native storage receipt after IO. */
interface HistoryHostPort {
    suspend fun read(request: HistoryReadRequest): HistoryHostReadout?
    suspend fun saveBatterySpec(identity: AppFeatureIdentity, spec: HistoryBatterySpec): Boolean
    suspend fun batteryRange(identity: AppFeatureIdentity): BatteryRangeReadout? = null
    suspend fun saveBatteryRange(identity: AppFeatureIdentity, preferences: BatteryRangePreferences): Boolean = false
    fun navigate(identity: AppFeatureIdentity, latitude: Double, longitude: Double, address: String): Boolean
    fun navigate(identity: AppFeatureIdentity, latitude: Double, longitude: Double, address: String,
        provider: HistoryMapNavigationProvider, visit: ParkingMapVisit? = null): Boolean = navigate(identity, latitude, longitude, address)
    fun supportedMapProviders(): List<String> = listOf("amap", "amap2", "amap3")
    @Composable fun mapProvider(): String = "amap"
    suspend fun saveMapProvider(provider: String): Boolean = false
    fun openLocationSettings(): Boolean = false
    // 用户进入投屏导航后获取本机定位（GCJ-02），不读取停车位置或更改首页隐私开关。
    suspend fun locateDevice(): HistoryMapPoint? = null
    suspend fun address(identity: AppFeatureIdentity, latitude: Double, longitude: Double, visit: ParkingMapVisit): String? = null
    suspend fun projectionCity(identity: AppFeatureIdentity, point: HistoryMapPoint): ProjectionNavCity? = null
    suspend fun searchProjectionPlaces(identity: AppFeatureIdentity, city: ProjectionNavCity, keyword: String): List<ProjectionNavPlace>? = null
    suspend fun nearbyProjectionPlaces(identity: AppFeatureIdentity, point: HistoryMapPoint): List<ProjectionNavPlace>? = null
    suspend fun planProjectionRoute(identity: AppFeatureIdentity, origin: HistoryMapPoint, destination: HistoryMapPoint, mode: ProjectionNavMode): ProjectionNavRoute? = null
    suspend fun projectionWeather(identity: AppFeatureIdentity, city: ProjectionNavCity): ProjectionNavWeather? = null
    suspend fun projectionTraffic(identity: AppFeatureIdentity, points: List<HistoryMapPoint>): ProjectionNavTraffic? = null
    fun projectionNavigationPreferences(): ProjectionNavigationPreferences = ProjectionNavigationPreferences()
    fun saveProjectionNavigationPreferences(value: ProjectionNavigationPreferences) {}
    fun setProjectionFullscreen(enabled: Boolean, orientation: String = "landscape") {}
    fun projectionCutoutInGap(top: Float, bottom: Float): Boolean = false

    /** Device heading in degrees, or null when no rotation sensor is available. */
    @Composable fun rememberDeviceHeading(): State<Double?> = remember { mutableStateOf(null) }
    fun logProjectionNavigation(event: String, result: String) {}
    @Composable fun MapSurface(request: HistoryMapRequest, modifier: Modifier = Modifier)
    /** Interactive projection map. Android renders raster tiles; other hosts retain their map surface. */
    @Composable fun ProjectionMap3D(request: ProjectionMapRequest, modifier: Modifier = Modifier) {
        val origin = request.origin ?: request.destination?.point ?: request.route.firstOrNull() ?: return
        MapSurface(HistoryMapRequest(identity = request.identity, visible = request.visible, latitude = origin.latitude,
            longitude = origin.longitude, track = request.route, interactive = request.interactive,
            rideVisible = request.route.isNotEmpty(), darkMode = request.dark, zoom = request.zoom), modifier)
    }
}

val LocalHistoryHostPort = staticCompositionLocalOf<HistoryHostPort?> { null }

internal fun AppState.historyIdentity(): AppFeatureIdentity? =
    if (account == null || vehicle == null) null else AppFeatureIdentity(
        currentAccountId, selectedVehicleAccountId, selectedVin, accountEpoch, vehicleEpoch)

internal fun AppState.matchesHistory(identity: AppFeatureIdentity): Boolean = historyIdentity() == identity
