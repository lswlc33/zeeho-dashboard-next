package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.SharedPreferences
import android.app.Activity
import android.content.pm.ActivityInfo
import android.Manifest
import androidx.core.view.ViewCompat
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.location.LocationManager
import android.location.Address
import android.location.Geocoder
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppHistorySample
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.ParkingMapVisit
import io.github.lswlc33.zeehocoui.data.AppState as SharedAppState
import io.github.lswlc33.zeehocoui.ui.*
import io.github.lswlc33.zeehoshared.BatteryAnalysis
import io.github.lswlc33.zeehoshared.BatteryChargeSession
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.basic.Text
import io.github.lswlc33.zeehocoui.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.pow

/** All adjacent samples are retained; gaps and unknown speed keep the existing drawing semantics. */
private class HistoryTrackDrawSegment(
    val from: RideTrackSample,
    val to: RideTrackSample,
    val gradient: HistoryTrackGradient?,
)

/** A unit gradient is allocated once; only its reusable local matrix follows the viewport. */
private class HistoryTrackGradient(edge: RideTrackSpeedEdge) {
    private val stops = RideTrackPolicy.speedColorStops(edge)
    // The native speed palette represents measured speed, independently of the app theme.
    private val shader = android.graphics.LinearGradient(
        0f, 0f, 1f, 0f,
        IntArray(stops.size) { Color.hsv(stops[it].second, saturation = 0.48f, value = 0.94f).toArgb() },
        FloatArray(stops.size) { stops[it].first },
        android.graphics.Shader.TileMode.CLAMP,
    )
    private val matrix = android.graphics.Matrix()
    private val values = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    val brush = object : ShaderBrush() {
        override fun createShader(size: androidx.compose.ui.geometry.Size): Shader = shader
    }

    fun place(from: Offset, to: Offset) {
        val dx = to.x - from.x
        val dy = to.y - from.y
        // Maps the unit x-axis onto this exact projected segment, including reversed directions.
        values[0] = dx; values[1] = -dy; values[2] = from.x
        values[3] = dy; values[4] = dx; values[5] = from.y
        matrix.setValues(values)
        shader.setLocalMatrix(matrix)
    }
}

@Composable
private fun HistoryTrackRouteLayer(
    track: RideTrack,
    view: RideTrackViewport,
    viewportSize: IntSize,
    primary: Color,
    secondary: Color,
    isCurrent: () -> Boolean,
    modifier: Modifier,
) {
    val segments = remember(track) {
        buildList {
            for (index in 1 until track.samples.size) {
                val from = track.samples[index - 1]
                val to = track.samples[index]
                if (to.gapBefore) continue
                val a = from.speedKmh
                val b = to.speedKmh
                add(HistoryTrackDrawSegment(from, to,
                    if (a != null && b != null) HistoryTrackGradient(RideTrackSpeedEdge(a, b)) else null))
            }
        }
    }
    val dayOutline = COUITheme.colorScheme.labelPrimary.copy(alpha = 0.88f)
    val showOutline = !COUITheme.colorScheme.isDark
    Canvas(modifier) {
        if (!isCurrent()) return@Canvas
        val scale = view.scale
        val width = viewportSize.width / 2
        val height = viewportSize.height / 2
        val stroke = 3.dp.toPx()
        fun project(sample: RideTrackSample) = Offset(
            (width + (sample.x - view.x) * scale).toFloat(),
            (height + (sample.y - view.y) * scale).toFloat(),
        )
        // A dark casing separates speed colours from light roads without changing the night palette.
        if (showOutline) for (index in segments.indices) {
            val segment = segments[index]
            drawLine(dayOutline, project(segment.from), project(segment.to), strokeWidth = stroke + 3.dp.toPx(), cap = StrokeCap.Round)
        }
        for (index in segments.indices) {
            val segment = segments[index]
            val from = project(segment.from)
            val to = project(segment.to)
            val gradient = segment.gradient
            if (gradient != null && from != to) {
                gradient.place(from, to)
                drawLine(gradient.brush, from, to, strokeWidth = stroke, cap = StrokeCap.Round)
            } else drawLine(primary, from, to, strokeWidth = stroke, cap = StrokeCap.Round)
        }
        track.samples.firstOrNull()?.let { drawCircle(primary, 5.dp.toPx(), project(it)) }
        track.samples.lastOrNull()?.let { drawCircle(secondary, 5.dp.toPx(), project(it)) }
    }
}

/** Reads the existing stores/calculator and map renderer. It never creates a CouiRepository or invokes a page. */
class AndroidHistoryHostPort(context: Context, private val repository: AppRepository) : HistoryHostPort {
    private val activity = context as? Activity
    private val context = context.applicationContext
    private var projectionPreviousOrientation: Int? = null
    private val projectionPreferences: SharedPreferences by lazy { context.getSharedPreferences("coui_projection_navigation", Context.MODE_PRIVATE) }

    private fun current(identity: AppFeatureIdentity): Boolean = repository.featureIdentityCurrent(identity)
    private fun JsonObject.historyNumber(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite)

    override suspend fun read(request: HistoryReadRequest): HistoryHostReadout? {
        if (!current(request.identity)) return null
        val app: SharedAppState = repository.state.value
        val captured = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
        if (!nativeMatches(captured, app) || !current(request.identity)) return null
        val generation = BatteryHistory.generation()
        val panelRevision = PanelStore.revision()
        // Keep the existing calculator/cache/owner checks; this is a model adapter, never the old UI.
        val data = if (request.includeAnalysis) CouiBatteryStore.load(context, nativeState(app), request.range, request.force) else null
        val result = withContext(Dispatchers.IO) {
            val span = request.fromMs?.let { fromValue ->
                val from = fromValue
                request.toMs?.let { toValue ->
                    val to = toValue
                    if (to >= from) JSONObject(BatteryHistory.spanReport(context, captured.vin, from, to)) else null
                }
            }
            val report = if (request.telemetryOnly) JSONObject().put("ok", true).put("points", JSONArray())
                else span ?: data?.history ?: JSONObject(BatteryHistory.report(context, captured.vin, request.range))
            val samples = linkedMapOf<Long, AppHistorySample>()
            val socBreaks = linkedSetOf<Long>()
            var breakPending = false
            val points = if (request.telemetryOnly) JSONArray() else report.optJSONArray("points") ?: JSONArray()
            for (index in 0 until points.length()) {
                val row = points.optJSONObject(index) ?: continue
                val time = historyNumber(row.opt("t"))?.toLong()?.takeIf { it > 0 }
                if (time == null) { breakPending = true; continue }
                val charging = historyNumber(row.opt("state")) == 1.0
                if (breakPending || charging) socBreaks += time
                breakPending = charging
                val soc = historyNumber(row.opt("soc"))?.takeIf { it in 0.0..100.0 && (span == null || !charging) }
                samples[time] = AppHistorySample(app.currentAccountId, app.selectedVehicleAccountId, app.selectedVin, time,
                    voltage = historyNumber(row.opt("v")), soc = soc)
            }
            val key = JSONArray().put(app.currentAccountId).put(app.selectedVehicleAccountId).put(app.selectedVin).toString()
            for (sample in CouiBatteryTelemetryStore.samples(context, key)) {
                if (request.fromMs?.let { sample.timeMs < it } == true || request.toMs?.let { sample.timeMs > it } == true) continue
                val previous = samples[sample.timeMs]
                samples[sample.timeMs] = AppHistorySample(app.currentAccountId, app.selectedVehicleAccountId, app.selectedVin, sample.timeMs,
                    sample.voltage ?: previous?.voltage, sample.tempC, previous?.soc)
            }
            val analysis = data?.let(::analysis) ?: BatteryAnalysis(history = report.sharedObject())
            val rawCharge = if (request.includeAnalysis) JSONObject(ChargeLog.historySnapshot(context, captured)) else null
            val charge = rawCharge?.takeIf { it.optBoolean("ok", true) }?.let { raw ->
                // Curves remain original samples; only displayed measured energy uses the shared calculator's projection.
                val sessions = data?.ledger?.sessions.orEmpty().map { session ->
                    val summary = analysis.displaySummaries[session.id]
                    buildJsonObject {
                        put("id", session.id); put("from", session.fromMs); put("to", session.toMs)
                        put("ended", session.ended); put("truncated", session.truncated); put("hidden", session.hidden)
                        session.minutes?.let { put("durMin", it) }
                        val energy = (summary?.get("energy") as? JsonObject)?.takeUnless { session.truncated }
                        put("energy", energy ?: JsonNull)
                        put("kwh", energy?.get("totalKwh") ?: JsonNull)
                        chargeEta(session.points)?.let { eta -> put("eta", buildJsonObject {
                            eta.etaMinutes?.let { put("minutes", it) }; eta.atMs?.let { put("at", it) }
                            put("ratePerHour", eta.ratePerHour); put("stalled", eta.stalled)
                            put("samples", eta.samples); put("spanMinutes", eta.spanMinutes)
                        }) }
                        put("pts", JsonArray(session.points.map { point -> buildJsonObject {
                            val raw = point.sharedObject()
                            raw.forEach { (key, value) -> put(key, value) }
                            for (field in listOf("a", "w")) {
                                val measured = if (field == "w") raw.historyNumber("w")
                                    ?: chargeWatt(raw.historyNumber("v"), raw.historyNumber("a"), null) else raw.historyNumber(field)
                                batteryDisplayValue(measured, field, analysis.scale)?.let { put(field, it) }
                            }
                        } }))
                    }
                }
                JsonObject(raw.sharedObject() + mapOf("sessions" to JsonArray(sessions.filter { it["ended"]?.jsonPrimitive?.booleanOrNull != false }),
                    "current" to (sessions.firstOrNull { it["ended"]?.jsonPrimitive?.booleanOrNull == false } ?: JsonNull),
                    "live" to liveCharge(app, analysis.scale)))
            }
            HistoryHostReadout(request.identity, samples.values.sortedBy { it.timeMs }, analysis, charge,
                localAnalysisAvailable = data != null, error = data?.error == true || !report.optBoolean("ok", true) || rawCharge?.optBoolean("ok", true) == false, socBreaks = socBreaks)
        }
        currentCoroutineContext().ensureActive()
        return result.takeIf { current(request.identity) && NativeStore.receiptState(captured) == 1 &&
            generation == BatteryHistory.generation() && panelRevision == PanelStore.revision() }
    }

    override suspend fun saveBatterySpec(identity: AppFeatureIdentity, spec: HistoryBatterySpec): Boolean {
        if (!spec.valid || !current(identity)) return false
        val saved = withContext(Dispatchers.IO) {
            val captured = NativeStore.snapshot(context)
            if (!current(identity) || !nativeMatches(captured, repository.state.value)) false
            else CouiBatteryStore.saveNominal(context, identity.vin, spec.voltage, spec.ampHours, spec.series, spec.dual)
        }
        currentCoroutineContext().ensureActive()
        return saved && current(identity)
    }

    override suspend fun batteryRange(identity: AppFeatureIdentity): BatteryRangeReadout? {
        if (!current(identity)) return null
        val app = repository.state.value
        val captured = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
        if (!nativeMatches(captured, app) || !current(identity)) return null
        val state = nativeState(app)
        val prefs = withContext(Dispatchers.IO) { CouiRangeStore.read(context, captured) }
        val trips = if (prefs.mode == "estimated") CouiDynamicRideHistory.load(context, state, captured, System.currentTimeMillis()) { id, params, valid ->
            if (!current(identity) || !valid()) CouiReply(code = "STALE_RESULT")
            else nativeReply(repository.callFeature(identity, id, params))
        } else emptyList()
        val snapshot = withContext(Dispatchers.IO) {
            if (!current(identity) || !nativeMatches(captured, repository.state.value)) null
            else CouiRangeStore.load(context, state.copy(dischargeTrips = trips), captured, readChargeLedger(context, captured), trips)
                .also {
                    CouiRangeStore.syncSaved(context, state, captured, trips)
                    MonitorService.refreshServiceReadingNow()
                }
        } ?: return null
        currentCoroutineContext().ensureActive()
        return BatteryRangeReadout(identity, BatteryRangePreferences(snapshot.preferences.mode, snapshot.preferences.fullKm),
            snapshot.estimate.basis, snapshot.estimate.reason, snapshot.remaining,
            daysSinceCharge = snapshot.usage.days, drivenKm = snapshot.usage.km, usedPercent = snapshot.usage.used,
            kmPerTenPercent = snapshot.usage.per10, lowReserve = snapshot.display.low, depleted = snapshot.display.empty).takeIf {
            current(identity) && nativeMatches(captured, repository.state.value)
        }
    }

    override suspend fun saveBatteryRange(identity: AppFeatureIdentity, preferences: BatteryRangePreferences): Boolean {
        if (!preferences.valid || !current(identity)) return false
        val saved = withContext(Dispatchers.IO) {
            val captured = NativeStore.snapshot(context)
            val state = nativeState(repository.state.value)
            if (!current(identity) || !nativeMatches(captured, repository.state.value)) false
            else CouiRangeStore.save(context, captured, CouiRangePolicy.preferences(preferences.mode, preferences.fullKm)).also { ok ->
                if (ok && current(identity) && nativeMatches(captured, repository.state.value)) {
                    CouiRangeStore.syncSaved(context, state, captured)
                    MonitorService.refreshServiceReadingNow()
                }
            }
        }
        currentCoroutineContext().ensureActive()
        return saved && current(identity)
    }

    /** Current metrics use actual HTTP replies, never the historical ledger's absent temperature. */
    private fun homeNumber(row: JSONObject, vararg keys: String): Double? = keys.firstNotNullOfOrNull { key ->
        historyNumber(row.opt(key))
    }

    private fun liveCharge(app: SharedAppState, scale: Int): JsonObject {
        val home = app.responses["vehicle_home"]?.takeIf { it.ok }?.data?.toString()?.let(::JSONObject) ?: JSONObject()
        val battery = app.responses["battery_info"]?.takeIf { it.ok }?.data?.toString()?.let(::JSONObject) ?: JSONObject()
        val voltage = homeNumber(battery, "voltage", "bmsVoltage")?.takeIf { it > 0 }
            ?: homeNumber(home, "voltage", "bmsVoltage")?.takeIf { it > 0 }
        val amps = homeNumber(battery, "current")
        val power = homeNumber(battery, "power") ?: homeNumber(home, "batteryPower")
        val temp = listOfNotNull(couiBatteryNativeTempC(battery), homeNumber(battery, "temp"), homeNumber(home, "batteryTemp", "temp"))
            .firstOrNull { it != 0.0 && it in -50.0..150.0 }
        return buildJsonObject {
            put("chargeState", home.optString("chargeState"))
            homeNumber(home, "bmssoc")?.takeIf { it in 0.0..100.0 }?.let { put("soc", it) }
            chargeChargedMinutes(home)?.let { put("chargedMinutes", it) }
            batteryDisplayValue(chargeWatt(voltage, amps, power), "w", scale)?.let { put("w", it) }
            batteryDisplayValue(chargeAmp(voltage, amps, power), "a", scale)?.let { put("a", it) }
            temp?.let { put("temp", it) }; voltage?.let { put("v", it) }
        }
    }

    override fun navigate(identity: AppFeatureIdentity, latitude: Double, longitude: Double, address: String): Boolean {
        if (!current(identity) || !repository.state.value.mapVisible || !latitude.isFinite() || !longitude.isFinite() ||
            latitude !in -85.0..85.0 || longitude !in -180.0..180.0) return false
        val (lon, lat) = historyMapWgs(longitude, latitude)
        val label = address.take(512)
        val uri = Uri.parse("geo:0,0?q=" + Uri.encode("$lat,$lon" + if (label.isBlank()) "" else " ($label)"))
        return runCatching {
            if (!current(identity) || !repository.state.value.mapVisible) return false
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    private fun navigationAllowed(identity: AppFeatureIdentity) = current(identity) &&
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override suspend fun projectionCity(identity: AppFeatureIdentity, point: HistoryMapPoint): ProjectionNavCity? {
        val caller = currentCoroutineContext()
        fun allowed() = caller[Job]?.isActive != false && navigationAllowed(identity)
        caller.ensureActive()
        if (!allowed()) return null
        CouiAmapRegeo.projectionCity(point.latitude, point.longitude, ::allowed)?.let { return it }
        if (!Geocoder.isPresent() || !allowed()) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val address = Geocoder(context, Locale.CHINA)
                    .getFromLocation(point.latitude, point.longitude, 1).orEmpty().firstOrNull()
                    ?: return@runCatching null
                if (!allowed()) return@runCatching null
                val name = listOf(address.locality, address.subAdminArea, address.adminArea)
                    .mapNotNull { it?.trim()?.takeIf(String::isNotBlank) }.firstOrNull() ?: return@runCatching null
                val code = address.postalCode?.trim().orEmpty()
                ProjectionNavCity(name, code, code)
            }.getOrNull()
        }
    }

    override suspend fun searchProjectionPlaces(identity: AppFeatureIdentity, city: ProjectionNavCity, keyword: String): List<ProjectionNavPlace>? {
        val caller = currentCoroutineContext()
        fun allowed() = caller[Job]?.isActive != false && navigationAllowed(identity)
        caller.ensureActive()
        if (!allowed()) return null
        val amap = CouiAmapRegeo.searchProjectionPlaces(city, keyword, ::allowed)
        if (!amap.isNullOrEmpty()) return amap
        // A local geocoder keeps search usable on a vehicle Wi-Fi network without Internet or
        // without a configured AMap identity. It is only a fallback; route planning still uses
        // the verified map provider and never fabricates a route from this result.
        if (!Geocoder.isPresent() || !allowed()) return amap
        val fallback = withContext(Dispatchers.IO) {
            runCatching {
                Geocoder(context, Locale.CHINA).getFromLocationName(keyword.trim().take(100), 8)
                    .orEmpty().mapIndexedNotNull { index, address ->
                        if (!allowed()) return@runCatching emptyList()
                        val lat = address.latitude
                        val lon = address.longitude
                        if (!lat.isFinite() || !lon.isFinite()) return@mapIndexedNotNull null
                        val label = address.featureName?.trim().orEmpty().ifBlank { keyword.trim() }.take(160)
                        val line = address.getAddressLine(0)?.trim().orEmpty().take(512)
                        ProjectionNavPlace(
                            id = "geocoder-$index-${lat.toBits()}-${lon.toBits()}",
                            name = label,
                            district = address.locality?.trim().orEmpty().ifBlank { city.name }.take(160),
                            address = line,
                            point = HistoryMapPoint(lat, lon),
                        )
                    }
            }.getOrNull()
        }
        return fallback ?: amap
    }

    override suspend fun nearbyProjectionPlaces(identity: AppFeatureIdentity, point: HistoryMapPoint): List<ProjectionNavPlace>? {
        val caller = currentCoroutineContext()
        fun allowed() = caller[Job]?.isActive != false && navigationAllowed(identity)
        caller.ensureActive()
        if (!allowed()) return null
        return CouiAmapRegeo.nearbyProjectionPlaces(point.latitude, point.longitude, ::allowed)
    }

    override suspend fun planProjectionRoute(identity: AppFeatureIdentity, origin: HistoryMapPoint, destination: HistoryMapPoint, mode: ProjectionNavMode): ProjectionNavRoute? {
        val caller = currentCoroutineContext()
        fun allowed() = caller[Job]?.isActive != false && navigationAllowed(identity)
        caller.ensureActive()
        if (!allowed()) return null
        return CouiAmapRegeo.planProjectionRoute(origin, destination, mode, ::allowed)
    }

    override suspend fun projectionWeather(identity: AppFeatureIdentity, city: ProjectionNavCity): ProjectionNavWeather? {
        val caller = currentCoroutineContext()
        fun allowed() = caller[Job]?.isActive != false && navigationAllowed(identity)
        caller.ensureActive()
        if (!allowed()) return null
        return CouiAmapRegeo.projectionWeather(city, ::allowed)
    }

    override suspend fun projectionTraffic(identity: AppFeatureIdentity, points: List<HistoryMapPoint>): ProjectionNavTraffic? {
        val caller = currentCoroutineContext()
        fun allowed() = caller[Job]?.isActive != false && navigationAllowed(identity)
        caller.ensureActive()
        if (!allowed()) return null
        return CouiAmapRegeo.projectionTraffic(points, ::allowed)
    }

    override fun projectionNavigationPreferences(): ProjectionNavigationPreferences {
        val defaults = ProjectionNavigationPreferences()
        return ProjectionNavigationPreferences(
            orientation = ProjectionFullscreenOrientation.entries.firstOrNull { it.name.equals(projectionPreferences.getString("orientation", null), true) } ?: defaults.orientation,
            theme = projectionPreferences.getInt("theme", defaults.theme).coerceIn(0, 2),
            mode = ProjectionNavMode.entries.firstOrNull { it.name.equals(projectionPreferences.getString("mode", null), true) } ?: defaults.mode,
            width = projectionPreferences.getInt("width", defaults.width).takeIf { it in 320..3840 } ?: defaults.width,
            height = projectionPreferences.getInt("height", defaults.height).takeIf { it in 240..2160 } ?: defaults.height,
        )
    }

    override fun saveProjectionNavigationPreferences(value: ProjectionNavigationPreferences) {
        projectionPreferences.edit()
            .putString("orientation", value.orientation.name)
            .putInt("theme", value.theme.coerceIn(0, 2))
            .putString("mode", value.mode.name)
            .putInt("width", value.width.coerceIn(320, 3840))
            .putInt("height", value.height.coerceIn(240, 2160))
            .apply()
    }

    override fun projectionCutoutInGap(top: Float, bottom: Float): Boolean {
        val view = activity?.window?.decorView ?: return false
        val holes = ViewCompat.getRootWindowInsets(view)?.displayCutout?.boundingRects ?: return false
        return holes.isNotEmpty() && holes.all { it.top >= top * view.height && it.bottom <= bottom * view.height }
    }

    override fun setProjectionFullscreen(enabled: Boolean, orientation: String) {
        val screen = activity ?: return
        if (enabled) {
            if (projectionPreviousOrientation == null) projectionPreviousOrientation = screen.requestedOrientation
            screen.requestedOrientation = when (orientation) {
                "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                "auto" -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            applyProjectionSystemBars(screen, true)
            return
        }
        projectionPreviousOrientation?.let { screen.requestedOrientation = it }
        projectionPreviousOrientation = null
        applyProjectionSystemBars(screen, false)
    }

    @Suppress("DEPRECATION")
    private fun applyProjectionSystemBars(screen: Activity, immersive: Boolean) {
        val window = screen.window
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.insetsController ?: return
            if (immersive) {
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsets.Type.systemBars())
            } else {
                controller.show(WindowInsets.Type.systemBars())
            }
            return
        }
        window.decorView.systemUiVisibility = if (immersive) {
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN
        } else View.SYSTEM_UI_FLAG_VISIBLE
    }

    override fun logProjectionNavigation(event: String, result: String) {
        AppLog.event(context, "action", "投屏导航", event.take(40), "info", "result=${result.take(40)}")
    }
    private val parkingAddresses = CouiParkingAddressResolver()

    override suspend fun address(identity: AppFeatureIdentity, latitude: Double, longitude: Double, visit: ParkingMapVisit?): String? {
        val caller = currentCoroutineContext()
        fun allowed() = caller[Job]?.isActive != false && current(identity) && repository.state.value.parkingVisible(identity, visit)
        caller.ensureActive()
        if (!allowed()) return null
        return parkingAddresses.resolve(identity, latitude, longitude, ::allowed,
            primary = {
                val result = CouiAmapRegeo.addressForSession(latitude, longitude, ::allowed)
                if (BuildConfig.DEBUG) android.util.Log.d("COUI_MAP_ADDRESS", if (result.address != null) "AMAP_RESOLVED" else "AMAP_" + result.failure?.name.orEmpty())
                result.address
            },
            fallback = {
                val present = android.location.Geocoder.isPresent()
                val result = parkingSystemAddress(context, latitude, longitude, ::allowed)
                if (BuildConfig.DEBUG) android.util.Log.d("COUI_MAP_ADDRESS", if (result != null) "SYSTEM_RESOLVED" else if (!present) "SYSTEM_UNAVAILABLE" else "SYSTEM_NO_RESULT")
                result
            })
    }

    override fun navigate(identity: AppFeatureIdentity, latitude: Double, longitude: Double, address: String,
        provider: HistoryMapNavigationProvider, visit: ParkingMapVisit?): Boolean {
        fun allowed() = current(identity) && repository.state.value.parkingVisible(identity, visit) && latitude.isFinite() && longitude.isFinite() &&
            latitude in -85.05112878..85.05112878 && longitude in -180.0..180.0 && !(latitude == 0.0 && longitude == 0.0)
        if (!allowed()) return false
        val label = address.trim().take(512).ifBlank { "$latitude, $longitude" }
        val name = Uri.encode(label)
        val coord = "$latitude,$longitude"
        val (wLon, wLat) = historyMapWgs(longitude, latitude)
        val app = when (provider) {
            HistoryMapNavigationProvider.Amap -> "androidamap://route?sourceApplication=zeeho&dname=$name&dlat=$latitude&dlon=$longitude&dev=0&t=0"
            HistoryMapNavigationProvider.Baidu -> "baidumap://map/direction?destination=" + Uri.encode("latlng:$coord|name:$label") + "&mode=driving&coord_type=gcj02&src=webapp.zeeho.dashboard"
            HistoryMapNavigationProvider.Tencent -> "qqmap://map/routeplan?type=drive&fromcoord=CurrentLocation&to=$name&tocoord=$coord&referer=zeeho-dashboard"
            HistoryMapNavigationProvider.Google -> "google.navigation:q=$wLat,$wLon&mode=d"
        }
        val web = when (provider) {
            HistoryMapNavigationProvider.Amap -> "https://uri.amap.com/navigation?to=$longitude,$latitude,$name&mode=car&src=zeeho-dashboard&coordinate=gaode&callnative=1"
            HistoryMapNavigationProvider.Baidu -> "https://api.map.baidu.com/direction?origin=" + Uri.encode("我的位置") + "&destination=" + Uri.encode("latlng:$coord|name:$label") + "&mode=driving&coord_type=gcj02&output=html&src=webapp.zeeho.dashboard"
            HistoryMapNavigationProvider.Tencent -> "https://apis.map.qq.com/uri/v1/routeplan?type=drive&to=$name&tocoord=$coord&referer=zeeho-dashboard"
            HistoryMapNavigationProvider.Google -> "https://www.google.com/maps/dir/?api=1&destination=$wLat,$wLon&travelmode=driving"
        }
        fun open(url: String): Boolean = allowed() && runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        return open(app) || open(web)
    }

    @Composable
    override fun mapProvider(): String = rememberMapProvider()

    override suspend fun saveMapProvider(provider: String): Boolean {
        if (provider != CouiMapProvider.AMAP && !CouiMapProvider.usesStaticMap(provider)) return false
        return withContext(Dispatchers.IO) { context.getSharedPreferences("coui_ui", 0).edit().putString(CouiMapProvider.KEY, provider).commit() }
    }

    override suspend fun locateDevice(): HistoryMapPoint? = withContext(Dispatchers.IO) { historyMapLocateOnce(context) }

    override fun openLocationSettings(): Boolean = runCatching {
        val manager = context.getSystemService(LocationManager::class.java)
        val enabled = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).any { manager?.isProviderEnabled(it) == true }
        val intent = if (!enabled) Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    @Composable
    override fun rememberDeviceHeading(): State<Double?> {
        val heading = remember { mutableStateOf<Double?>(null) }
        DisposableEffect(Unit) {
            val manager = context.getSystemService(SensorManager::class.java)
            val sensor = manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            val listener = if (manager != null && sensor != null) object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val rotation = FloatArray(9)
                    val orientation = FloatArray(3)
                    SensorManager.getRotationMatrixFromVector(rotation, event.values)
                    SensorManager.getOrientation(rotation, orientation)
                    val next = (Math.toDegrees(orientation[0].toDouble()) + 360.0) % 360.0
                    val current = heading.value
                    if (current == null || Math.abs(current - next) > 1.5) heading.value = next
                }

                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            } else null
            if (manager != null && sensor != null && listener != null) manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
            onDispose {
                if (manager != null && listener != null) manager.unregisterListener(listener)
                heading.value = null
            }
        }
        return heading
    }

    @Composable
    override fun ProjectionMap3D(request: ProjectionMapRequest, modifier: Modifier) {
        if (!request.visible || !navigationAllowed(request.identity)) return
        key(request.identity) {
            AndroidView(modifier = modifier, factory = { ProjectionMapLibreView(it) }, update = { view ->
                if (navigationAllowed(request.identity)) {
                    view.setRequest(request)
                }
            })
        }
    }

    @Composable
    override fun MapSurface(request: HistoryMapRequest, modifier: Modifier) {
        val app by repository.state.collectAsState()
        val rideConsent = request.rideVisible && request.track.isNotEmpty()
        val window = LocalWindowInfo.current
        // Ride callers already own their explicit focus gate. Parking also pauses for OS windows.
        val focusedSession = rideConsent || window.isWindowFocused
        if (!request.visible || !(app.parkingVisible(request.identity, request.parkingVisit) || rideConsent) || !current(request.identity)) return
        // The key belongs to the visible identity, so car refreshes never discard a real device fix.
        key(request.identity) {
            var active by remember { mutableStateOf(true) }
            DisposableEffect(Unit) { onDispose { active = false } }
            val latestRequest = rememberUpdatedState(request)
            val identityCurrent = { active && latestRequest.value.visible &&
                (repository.state.value.parkingVisible(request.identity, latestRequest.value.parkingVisit) ||
                    latestRequest.value.rideVisible && latestRequest.value.track.isNotEmpty()) && current(request.identity) }
            val isCurrent = { identityCurrent() &&
                (latestRequest.value.rideVisible && latestRequest.value.track.isNotEmpty() || window.isWindowFocused) }
            var size by remember { mutableStateOf(IntSize.Zero) }
            var camera by remember { mutableStateOf<RideTrackViewport?>(null) }
            var phone by remember { mutableStateOf<HistoryMapPoint?>(null) }
            var phoneHeading by remember { mutableStateOf<Double?>(null) }
            var compassHeading by remember { mutableStateOf<Double?>(null) }
            var locating by remember { mutableStateOf(false) }
            var permissionPending by remember { mutableStateOf(false) }
            var permissionResult by remember { mutableStateOf<Boolean?>(null) }
            var permissionDenied by remember(request.identity, request.locate) { mutableStateOf(false) }
            var locationUpdates by remember { mutableStateOf<HistoryMapLocationUpdates?>(null) }
            var locateError by remember { mutableStateOf<HistoryMapLocationError?>(null) }
            var manualCamera by remember(request.mode) { mutableStateOf(false) }
            var cameraPositionInitialized by remember(request.mode) { mutableStateOf(false) }
            var locatedCamera by remember { mutableIntStateOf(0) }
            val track = remember(request.track) {
                var gapPending = false
                val points = request.track.mapNotNull { point ->
                    if (!historyMapValid(point.latitude, point.longitude)) { gapPending = true; null }
                    else {
                        val sample = RideTrackSample(point.longitude, point.latitude, RideTrackPolicy.normX(point.longitude), RideTrackPolicy.normY(point.latitude),
                            null, point.speedKmh?.takeIf { it.isFinite() && it in 0.0..250.0 }, null, point.gapBefore || gapPending)
                        gapPending = false
                        sample
                    }
                }
                RideTrack(points, points.mapIndexed { index, point -> RideTrackVertex(point.x, point.y, index, point.gapBefore) }, emptyList(), false, false)
            }
            val car = remember(request.latitude, request.longitude) {
                val lat = request.latitude; val lon = request.longitude
                if (lat != null && lon != null && historyMapValid(lat, lon)) HistoryMapPoint(lat, lon) else null
            }
            val hasCameraPosition = when (request.mode) {
                HistoryMapMode.Me -> phone != null
                HistoryMapMode.Both -> car != null || phone != null
                HistoryMapMode.Vehicle -> car != null
                null -> track.samples.isNotEmpty() || car != null
            }
            fun pointView(point: HistoryMapPoint, zoom: Double = request.zoom) =
                RideTrackViewport(RideTrackPolicy.normX(point.longitude), RideTrackPolicy.normY(point.latitude), zoom.coerceIn(1.0, 20.0))
            fun fittedView(): RideTrackViewport {
                if (request.mode == null && track.samples.isNotEmpty()) return RideTrackPolicy.fit(track, size.width, size.height)
                val targets = when (request.mode) {
                    HistoryMapMode.Me -> listOfNotNull(phone)
                    HistoryMapMode.Both -> listOfNotNull(car, phone)
                    else -> listOfNotNull(car)
                }
                if (targets.size == 1) return pointView(targets.first())
                if (targets.size > 1) {
                    val samples = targets.map { p -> RideTrackSample(p.longitude, p.latitude, RideTrackPolicy.normX(p.longitude), RideTrackPolicy.normY(p.latitude), null, null, null, false) }
                    val fitted = RideTrackPolicy.fit(RideTrack(samples, emptyList(), emptyList(), false, false), size.width, size.height)
                    // Parking points are usually tens of meters apart. The shared route fit caps at z17,
                    // which leaves this two-point parking view much wider than the requested z18 detail view.
                    val targetZoom = request.zoom.coerceAtMost(19.0)
                    val targetScale = 256.0 * 2.0.pow(targetZoom)
                    val minX = samples.minOf { it.x }; val maxX = samples.maxOf { it.x }
                    val minY = samples.minOf { it.y }; val maxY = samples.maxOf { it.y }
                    val targetFits = (maxX - minX) * targetScale <= size.width * 0.78 &&
                        (maxY - minY) * targetScale <= size.height * 0.72
                    return if (fitted.zoom < targetZoom && targetFits) fitted.copy(zoom = targetZoom) else fitted
                }
                return RideTrackViewport(0.5, 0.5, 3.0)
            }
            fun stopLocationUpdates() {
                locationUpdates?.stop()
                locationUpdates = null
                locating = false
                phoneHeading = null
                compassHeading = null
            }
            fun startLocationUpdates() {
                if (!isCurrent() || !latestRequest.value.locationActive || locationUpdates != null) return
                val manager = context.getSystemService(LocationManager::class.java)
                if (manager == null) { locateError = HistoryMapLocationError.Unsupported; return }
                if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    locateError = HistoryMapLocationError.Permission
                    return
                }
                val enabled = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).any {
                    runCatching { manager.isProviderEnabled(it) }.getOrDefault(false)
                }
                if (!enabled) { locateError = HistoryMapLocationError.NoService; return }
                locating = true
                locateError = null
                locationUpdates = historyMapStartUpdates(
                    context = context,
                    onLocation = { point, bearing ->
                        if (isCurrent() && latestRequest.value.locationActive) {
                            val firstFix = phone == null
                            phone = point
                            if (bearing != null) phoneHeading = bearing
                            locating = false
                            locateError = null
                            manualCamera = false
                            if (firstFix) {
                                if (latestRequest.value.mode == null) camera = pointView(point) else locatedCamera++
                            }
                        }
                    },
                    onError = { error ->
                        if (isCurrent()) {
                            locating = false
                            locateError = error
                        }
                    },
                )
            }
            DisposableEffect(Unit) {
                onDispose { stopLocationUpdates() }
            }
            DisposableEffect(request.locationActive, focusedSession) {
                if (!request.locationActive || !focusedSession) {
                    compassHeading = null
                    onDispose { }
                } else {
                    val manager = context.getSystemService(SensorManager::class.java)
                    val sensor = manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
                    val listener = if (manager != null && sensor != null) object : SensorEventListener {
                        override fun onSensorChanged(event: SensorEvent) {
                            if (!isCurrent()) return
                            val rotation = FloatArray(9)
                            val orientation = FloatArray(3)
                            SensorManager.getRotationMatrixFromVector(rotation, event.values)
                            SensorManager.getOrientation(rotation, orientation)
                            compassHeading = (Math.toDegrees(orientation[0].toDouble()) + 360.0) % 360.0
                        }
                        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
                    } else null
                    if (listener != null && sensor != null) manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
                    onDispose {
                        if (listener != null) manager?.unregisterListener(listener)
                        compassHeading = null
                    }
                }
            }
            // Keep the launcher registered while an OS permission dialog temporarily removes focus.
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
                permissionPending = false
                if (identityCurrent()) permissionResult = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true
            }
            LaunchedEffect(request.locationActive, request.locate, focusedSession, permissionResult, permissionDenied) {
                if (!request.locationActive || !focusedSession) {
                    stopLocationUpdates()
                    return@LaunchedEffect
                }
                if (!isCurrent()) return@LaunchedEffect
                when (permissionResult) {
                    true -> { permissionResult = null; permissionDenied = false; startLocationUpdates() }
                    false -> { permissionResult = null; permissionDenied = true; locateError = HistoryMapLocationError.Permission }
                    null -> if (!permissionDenied && locationUpdates == null && !permissionPending) {
                        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                            startLocationUpdates()
                        else {
                            permissionPending = true; locateError = null
                            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }
                    }
                }
            }
            LaunchedEffect(phone, phoneHeading, compassHeading, locating, permissionPending, locateError, focusedSession) {
                if (isCurrent()) latestRequest.value.onLocation?.invoke(
                    HistoryMapLocationState(phone, locating || permissionPending, locateError, headingDegrees = compassHeading ?: phoneHeading)
                )
            }
            LaunchedEffect(request.recenter, request.mode, request.zoom, locatedCamera) {
                manualCamera = false
                if (size.width > 0 && size.height > 0 && isCurrent()) {
                    camera = fittedView()
                    cameraPositionInitialized = hasCameraPosition
                }
            }
            LaunchedEffect(track, size, request.mode, car, phone, request.zoom, focusedSession, request.preserveViewportOnPositionUpdate, request.interactive) {
                val followPositions = !request.preserveViewportOnPositionUpdate || !request.interactive
                // A fallback world view must not consume the first valid position/size initialization.
                if (!manualCamera && (followPositions || !cameraPositionInitialized) &&
                    size.width > 0 && size.height > 0 && isCurrent()) {
                    camera = fittedView()
                    cameraPositionInitialized = hasCameraPosition
                }
            }
            LaunchedEffect(request.viewportActionId) {
                if (request.viewportActionId <= 0 || !isCurrent()) return@LaunchedEffect
                val before = camera ?: fittedView()
                camera = when (request.viewportAction) {
                    "fit" -> fittedView().also { manualCamera = false }
                    "zoom_in" -> before.copy(zoom = (before.zoom + 1).coerceAtMost(20.0)).also { manualCamera = true }
                    "zoom_out" -> before.copy(zoom = (before.zoom - 1).coerceAtLeast(1.0)).also { manualCamera = true }
                    "recenter_vehicle" -> car?.let { pointView(it, kotlin.math.max(before.zoom, request.zoom)) } ?: before
                    "recenter_me" -> phone?.let { pointView(it, kotlin.math.max(before.zoom, request.zoom)) } ?: before
                    else -> before
                }
                cameraPositionInitialized = cameraPositionInitialized || (hasCameraPosition && size.width > 0 && size.height > 0)
            }
            val bounds = remember(track) { RideTrackPolicy.bounds(track) }
            LaunchedEffect(request.playhead, request.followPlayhead) {
                val point = request.playhead ?: return@LaunchedEffect
                val before = camera ?: return@LaunchedEffect
                if (isCurrent() && historyMapValid(point.latitude, point.longitude)) {
                    val frame = RideTrackFrame(0L, RideTrackPolicy.normX(point.longitude), RideTrackPolicy.normY(point.latitude), point.speedKmh, null, null)
                    camera = RideTrackPolicy.follow(before, bounds, frame, size.width, size.height, request.followPlayhead)
                }
            }
            val colors = COUITheme.colorScheme
            val latestCamera = rememberUpdatedState(camera)
            val gestures = if (request.interactive) Modifier.pointerInput(request.identity) {
                detectTransformGestures { anchor, pan, factor, _ ->
                    val before = latestCamera.value
                    if (before != null && isCurrent()) {
                        manualCamera = true
                        camera = RideTrackPolicy.transform(before, size.width, size.height, anchor.x.toDouble(), anchor.y.toDouble(), pan.x.toDouble(), pan.y.toDouble(), factor.toDouble())
                    }
                }
            }.pointerInput(request.identity) {
                detectTapGestures(onDoubleTap = { tap ->
                    val before = latestCamera.value
                    if (before != null && isCurrent()) {
                        manualCamera = true
                        camera = RideTrackPolicy.transform(before, size.width, size.height, tap.x.toDouble(), tap.y.toDouble(), 0.0, 0.0, 2.0)
                    }
                }, onTap = { tap ->
                    val before = latestCamera.value
                    val vehicle = latestRequest.value.latitude?.let { lat -> latestRequest.value.longitude?.let { lon -> HistoryMapPoint(lat, lon) } }
                    if (before != null && vehicle != null && isCurrent() && latestRequest.value.mode != HistoryMapMode.Me) {
                        val x = size.width / 2 + (RideTrackPolicy.normX(vehicle.longitude) - before.x) * before.scale
                        val y = size.height / 2 + (RideTrackPolicy.normY(vehicle.latitude) - before.y) * before.scale
                        if (kotlin.math.hypot(tap.x - x, tap.y - y) <= 36.dp.toPx()) {
                            manualCamera = true; camera = pointView(vehicle, kotlin.math.max(before.zoom, request.zoom))
                        }
                    }
                })
            } else Modifier
            Box(modifier.onSizeChanged { size = it }.clipToBounds().then(gestures)) {
                val view = camera
                if (view != null && identityCurrent()) {
                    CouiRideTrackBasemap(view, size, isCurrent, Modifier.matchParentSize(), satellite = request.satellite,
                        interactive = request.interactive, requestsActive = focusedSession, darkOverride = request.darkMode)
                    HistoryTrackRouteLayer(track, view, size, colors.primary, colors.labelSecondary, identityCurrent, Modifier.matchParentSize())
                    // Moving markers never rebuild the route's prepared speed segments or shaders.
                    Canvas(Modifier.matchParentSize()) {
                        if (!identityCurrent()) return@Canvas
                        val scale = view.scale
                        fun point(x: Double, y: Double) = Offset((size.width / 2 + (x - view.x) * scale).toFloat(), (size.height / 2 + (y - view.y) * scale).toFloat())
                        if (request.interactive && track.samples.isEmpty() && request.mode != HistoryMapMode.Me) car?.let {
                            val p = point(RideTrackPolicy.normX(it.longitude), RideTrackPolicy.normY(it.latitude))
                            drawCircle(colors.card, 10.dp.toPx(), p); drawCircle(HistoryMapVehicleMarkerColor, 7.dp.toPx(), p)
                        }
                        if (request.mode != HistoryMapMode.Vehicle) phone?.let {
                            val p = point(RideTrackPolicy.normX(it.longitude), RideTrackPolicy.normY(it.latitude))
                            val heading = compassHeading ?: phoneHeading
                            if (heading != null) {
                                val radius = 54.dp.toPx()
                                val halfAngle = 30.0
                                val path = Path().apply {
                                    moveTo(p.x, p.y)
                                    for (index in 0..18) {
                                        val angle = Math.toRadians(-90.0 - halfAngle + (halfAngle * 2.0 * index / 18.0))
                                        lineTo(p.x + (kotlin.math.cos(angle) * radius).toFloat(), p.y + (kotlin.math.sin(angle) * radius).toFloat())
                                    }
                                    close()
                                }
                                rotate(heading.toFloat(), p) {
                                    drawPath(path, Brush.radialGradient(
                                        colors = listOf(HistoryMapUserMarkerColor.copy(alpha = 0.38f), HistoryMapUserMarkerColor.copy(alpha = 0f)),
                                        center = p,
                                        radius = radius,
                                    ))
                                }
                            }
                            drawCircle(colors.card, 10.dp.toPx(), p); drawCircle(HistoryMapUserMarkerColor, 7.dp.toPx(), p)
                        }
                        request.playhead?.takeIf { historyMapValid(it.latitude, it.longitude) }?.let {
                            val p = point(RideTrackPolicy.normX(it.longitude), RideTrackPolicy.normY(it.latitude))
                            drawCircle(colors.card, 10.dp.toPx(), p); drawCircle(HistoryMapVehicleMarkerColor, 6.dp.toPx(), p)
                        }
                    }
                    if (request.mode != null) {
                        @Composable fun marker(point: HistoryMapPoint, label: String) {
                            val x = size.width / 2 + (RideTrackPolicy.normX(point.longitude) - view.x) * view.scale
                            val y = size.height / 2 + (RideTrackPolicy.normY(point.latitude) - view.y) * view.scale
                            Text(label, modifier = Modifier.absoluteOffset { IntOffset(x.toInt() - 44.dp.roundToPx(), y.toInt() - 35.dp.roundToPx()) }
                                .width(88.dp).background(colors.card, RoundedCornerShape(8.dp)).padding(horizontal = 4.dp, vertical = 2.dp),
                                style = COUITheme.textStyles.bodyXS, color = colors.labelPrimary, textAlign = TextAlign.Center)
                        }
                        if (request.mode != HistoryMapMode.Me) car?.let { marker(it, stringResource(Res.string.parking_mode_car)) }
                        if (request.mode != HistoryMapMode.Vehicle) phone?.let { marker(it, stringResource(Res.string.parking_mode_me)) }
                    }
                }
                if (request.onLocation == null && (locating || locateError != null)) Text(
                    stringResource(if (locating) Res.string.history_shared_locating else Res.string.history_shared_locate_failed),
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp), style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
            }
        }
    }

    private fun historyMapValid(latitude: Double, longitude: Double): Boolean = latitude.isFinite() && longitude.isFinite() &&
        latitude in -85.05112878..85.05112878 && longitude in -180.0..180.0 && !(latitude == 0.0 && longitude == 0.0)

    private fun nativeMatches(session: NativeStore.Session, state: SharedAppState): Boolean {
        val account = state.account ?: return false
        val owner = state.accounts.firstOrNull { it.id == state.selectedVehicleAccountId } ?: return false
        return state.vehicle != null && session.vehicleReady() && session.accountId == account.id && session.token == account.token &&
            session.uid == account.userid && session.vin == state.selectedVin && session.vehicleAccountId == owner.id &&
            session.vehicleToken == owner.token && session.vehicleUid == owner.userid && NativeStore.receiptState(session) == 1
    }

    private fun nativeState(app: SharedAppState): CouiState = CouiState(
        accounts = app.accounts.map { CouiAccount(it.id, it.token, it.userid, it.name, it.confirmedName) },
        currentAccountId = app.currentAccountId,
        vehicles = app.vehicles.filter { it.vin == app.selectedVin && it.ownerAccountId == app.selectedVehicleAccountId }
            .map { CouiVehicle(it.vin, it.name, it.ownerAccountId) },
        selectedVin = app.selectedVin, selectedVehicleAccountId = app.selectedVehicleAccountId,
        updatedAt = app.updatedAt, accountEpoch = app.accountEpoch, vehicleEpoch = app.vehicleEpoch,
        responses = app.responses.mapValues { (_, reply) -> nativeReply(reply) })

    private fun nativeReply(reply: io.github.lswlc33.zeehocoui.data.AppReply): CouiReply = CouiReply(
        ok = reply.ok, code = reply.code, message = reply.message, http = reply.http, auth = reply.auth,
        requestAt = reply.requestAt, receivedAt = reply.receivedAt, data = when (val value = reply.data) {
            is JsonObject -> JSONObject(value.toString()); is JsonArray -> JSONArray(value.toString()); else -> null
        })

    private fun JSONObject.sharedObject(): JsonObject = Json.parseToJsonElement(toString()) as JsonObject
    private fun analysis(data: CouiBatteryData): BatteryAnalysis = BatteryAnalysis(
        history = data.history.sharedObject(), summaries = data.summaries.mapValues { it.value.sharedObject() },
        displaySummaries = data.displaySummaries.mapValues { it.value.sharedObject() }, capacity = data.capacity?.sharedObject(),
        health = data.health?.sharedObject(), ocv = data.ocv?.sharedObject(), nominal = data.nominal.sharedObject(), scale = data.scale,
        limited = data.limited, sessions = data.ledger.sessions.map { session -> BatteryChargeSession(session.id, session.fromMs,
            session.toMs, session.ended, session.socStart?.toDouble(), session.socEnd?.toDouble(), session.minutes, session.hidden, session.truncated) })
}
