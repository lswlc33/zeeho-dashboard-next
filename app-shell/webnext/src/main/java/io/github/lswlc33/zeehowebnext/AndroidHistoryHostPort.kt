package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.location.LocationManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
import org.json.JSONArray
import org.json.JSONObject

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
    private val context = context.applicationContext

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
                        val energy = (summary?.get("energy") as? JsonObject)?.historyNumber("totalKwh") ?: summary?.historyNumber("kwh")
                        energy?.let { put("kwh", it) }
                        (summary?.get("energy") as? JsonObject)?.let { put("energy", it) }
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

    private val parkingAddresses = CouiParkingAddressResolver()

    override suspend fun address(identity: AppFeatureIdentity, latitude: Double, longitude: Double): String? {
        val caller = currentCoroutineContext()
        fun allowed() = caller[Job]?.isActive != false && current(identity) && repository.state.value.mapVisible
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
        provider: HistoryMapNavigationProvider): Boolean {
        fun allowed() = current(identity) && repository.state.value.mapVisible && latitude.isFinite() && longitude.isFinite() &&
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
        if (provider != CouiMapProvider.AMAP && provider != CouiMapProvider.AMAP2) return false
        return withContext(Dispatchers.IO) { context.getSharedPreferences("coui_ui", 0).edit().putString(CouiMapProvider.KEY, provider).commit() }
    }

    override fun openLocationSettings(): Boolean = runCatching {
        val manager = context.getSystemService(LocationManager::class.java)
        val enabled = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).any { manager?.isProviderEnabled(it) == true }
        val intent = if (!enabled) Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    @Composable
    override fun MapSurface(request: HistoryMapRequest, modifier: Modifier) {
        val app by repository.state.collectAsState()
        val rideConsent = request.rideVisible && request.track.isNotEmpty()
        val window = LocalWindowInfo.current
        // Ride callers already own their explicit focus gate. Parking also pauses for OS windows.
        val focusedSession = rideConsent || window.isWindowFocused
        if (!request.visible || !(app.mapVisible || rideConsent) || !current(request.identity)) return
        // The key belongs to the visible identity, so car refreshes never discard a real device fix.
        key(request.identity) {
            var active by remember { mutableStateOf(true) }
            DisposableEffect(Unit) { onDispose { active = false } }
            val latestRequest = rememberUpdatedState(request)
            val identityCurrent = { active && latestRequest.value.visible &&
                (repository.state.value.mapVisible || latestRequest.value.rideVisible && latestRequest.value.track.isNotEmpty()) && current(request.identity) }
            val isCurrent = { identityCurrent() &&
                (latestRequest.value.rideVisible && latestRequest.value.track.isNotEmpty() || window.isWindowFocused) }
            var size by remember { mutableStateOf(IntSize.Zero) }
            var camera by remember { mutableStateOf<RideTrackViewport?>(null) }
            var phone by remember { mutableStateOf<HistoryMapPoint?>(null) }
            var locating by remember { mutableStateOf(false) }
            var permissionPending by remember { mutableStateOf(false) }
            var permissionResult by remember { mutableStateOf<Boolean?>(null) }
            var locateJob by remember { mutableStateOf<Job?>(null) }
            var locateError by remember { mutableStateOf<HistoryMapLocationError?>(null) }
            var handledLocate by remember { mutableIntStateOf(0) }
            var manualCamera by remember(request.mode) { mutableStateOf(false) }
            var cameraPositionInitialized by remember(request.mode) { mutableStateOf(false) }
            var locatedCamera by remember { mutableIntStateOf(0) }
            val scope = rememberCoroutineScope()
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
                    return RideTrackPolicy.fit(RideTrack(samples, emptyList(), emptyList(), false, false), size.width, size.height)
                }
                return RideTrackViewport(0.5, 0.5, 3.0)
            }
            suspend fun locateOnce() {
                if (!isCurrent() || locating) return
                locating = true; locateError = null
                try {
                    val manager = context.getSystemService(LocationManager::class.java)
                    if (manager == null) { locateError = HistoryMapLocationError.Unsupported; return }
                    if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                        locateError = HistoryMapLocationError.Permission; return
                    }
                    val enabled = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).any {
                        runCatching { manager.isProviderEnabled(it) }.getOrDefault(false)
                    }
                    if (!enabled) { locateError = HistoryMapLocationError.NoService; return }
                    val result = historyMapLocateOnce(context)
                    currentCoroutineContext().ensureActive()
                    if (isCurrent()) {
                        if (result != null) {
                            phone = result; manualCamera = false
                            if (latestRequest.value.mode == null) camera = pointView(result) else locatedCamera++
                        }
                        else locateError = HistoryMapLocationError.Timeout
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: SecurityException) { if (isCurrent()) locateError = HistoryMapLocationError.Permission }
                catch (_: Exception) { if (isCurrent()) locateError = HistoryMapLocationError.Other }
                finally { if (isCurrent()) locating = false }
            }
            // Keep the launcher registered while an OS permission dialog temporarily removes focus.
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
                permissionPending = false
                if (identityCurrent()) permissionResult = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true
            }
            LaunchedEffect(focusedSession, permissionResult) {
                if (!focusedSession) {
                    locateJob?.cancel(); locateJob = null
                    locating = false
                } else if (isCurrent()) {
                    when (permissionResult) {
                        true -> { permissionResult = null; locateJob = scope.launch { locateOnce() } }
                        false -> { permissionResult = null; locateError = HistoryMapLocationError.Permission }
                        null -> Unit
                    }
                }
            }
            LaunchedEffect(request.locate, focusedSession) {
                if (!request.interactive || request.locate <= handledLocate || !isCurrent()) return@LaunchedEffect
                handledLocate = request.locate
                if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                    locateJob = scope.launch { locateOnce() }
                else if (!permissionPending) {
                    permissionPending = true; permissionResult = null; locateError = null
                    permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            }
            LaunchedEffect(phone, locating, permissionPending, locateError, focusedSession) {
                if (isCurrent()) latestRequest.value.onLocation?.invoke(HistoryMapLocationState(phone, locating || permissionPending, locateError))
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
                        interactive = request.interactive, requestsActive = focusedSession)
                    HistoryTrackRouteLayer(track, view, size, colors.primary, colors.labelSecondary, identityCurrent, Modifier.matchParentSize())
                    // Moving markers never rebuild the route's prepared speed segments or shaders.
                    Canvas(Modifier.matchParentSize()) {
                        if (!identityCurrent()) return@Canvas
                        val scale = view.scale
                        fun point(x: Double, y: Double) = Offset((size.width / 2 + (x - view.x) * scale).toFloat(), (size.height / 2 + (y - view.y) * scale).toFloat())
                        if (request.interactive && track.samples.isEmpty() && request.mode != HistoryMapMode.Me) car?.let {
                            val p = point(RideTrackPolicy.normX(it.longitude), RideTrackPolicy.normY(it.latitude))
                            drawCircle(colors.card, 10.dp.toPx(), p); drawCircle(colors.primary, 7.dp.toPx(), p)
                        }
                        if (request.mode != HistoryMapMode.Vehicle) phone?.let {
                            val p = point(RideTrackPolicy.normX(it.longitude), RideTrackPolicy.normY(it.latitude))
                            drawCircle(colors.card, 10.dp.toPx(), p); drawCircle(colors.labelSecondary, 7.dp.toPx(), p)
                        }
                        request.playhead?.takeIf { historyMapValid(it.latitude, it.longitude) }?.let {
                            val p = point(RideTrackPolicy.normX(it.longitude), RideTrackPolicy.normY(it.latitude))
                            drawCircle(colors.card, 10.dp.toPx(), p); drawCircle(colors.primary, 6.dp.toPx(), p)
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
