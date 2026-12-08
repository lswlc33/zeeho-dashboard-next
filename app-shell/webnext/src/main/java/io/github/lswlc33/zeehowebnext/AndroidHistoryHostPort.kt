package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln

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
            val report = span ?: data?.history ?: JSONObject(BatteryHistory.report(context, captured.vin, request.range))
            val samples = linkedMapOf<Long, AppHistorySample>()
            val points = report.optJSONArray("points") ?: JSONArray()
            for (index in 0 until points.length()) {
                val row = points.optJSONObject(index) ?: continue
                val time = historyNumber(row.opt("t"))?.toLong()?.takeIf { it > 0 } ?: continue
                val soc = historyNumber(row.opt("soc"))?.takeIf { it in 0.0..100.0 && (span == null || historyNumber(row.opt("state")) != 1.0) }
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
                        chargeEta(session.points)?.etaMinutes?.let { put("etaMinutes", it) }
                        put("pts", JsonArray(session.points.map { point -> buildJsonObject {
                            val raw = point.sharedObject()
                            raw.forEach { (key, value) -> put(key, value) }
                            if (analysis.scale == 2) for (field in listOf("a", "w")) raw.historyNumber(field)?.let { put(field, it * 2) }
                        } }))
                    }
                }
                JsonObject(raw.sharedObject() + mapOf("sessions" to JsonArray(sessions.filter { it["ended"]?.jsonPrimitive?.booleanOrNull != false }),
                    "current" to (sessions.firstOrNull { it["ended"]?.jsonPrimitive?.booleanOrNull == false } ?: JsonNull)))
            }
            HistoryHostReadout(request.identity, samples.values.sortedBy { it.timeMs }, analysis, charge,
                localAnalysisAvailable = data != null, error = data?.error == true || !report.optBoolean("ok", true) || rawCharge?.optBoolean("ok", true) == false)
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

    override suspend fun address(identity: AppFeatureIdentity, latitude: Double, longitude: Double): String? {
        if (!current(identity) || !repository.state.value.mapVisible) return null
        val result = CouiAmapRegeo.address(latitude, longitude)
        currentCoroutineContext().ensureActive()
        return result.takeIf { current(identity) && repository.state.value.mapVisible }
    }

    @Composable
    override fun MapSurface(request: HistoryMapRequest, modifier: Modifier) {
        val isCurrent = { request.visible && repository.state.value.mapVisible && current(request.identity) }
        if (!isCurrent()) return
        var handledLocate by remember(request.identity) { mutableIntStateOf(0) }
        // Hidden requests never inspect coordinates and never compose a tile renderer.
        key(request.identity, request.track, request.latitude, request.longitude) {
            var size by remember { mutableStateOf(IntSize.Zero) }
            var track by remember { mutableStateOf<RideTrack?>(null) }
            var view by remember { mutableStateOf<RideTrackViewport?>(null) }
            var phone by remember { mutableStateOf<HistoryMapPoint?>(null) }
            var locating by remember { mutableStateOf(false) }
            var locateFailed by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            suspend fun locateOnce() {
                if (!isCurrent()) return
                locating = true
                locateFailed = false
                try {
                    val result = historyMapLocateOnce(context)
                    currentCoroutineContext().ensureActive()
                    if (isCurrent()) {
                        phone = result
                        locateFailed = result == null
                        if (result != null) view = RideTrackViewport(RideTrackPolicy.normX(result.longitude), RideTrackPolicy.normY(result.latitude), 16.0)
                    }
                } finally { if (isCurrent()) locating = false }
            }
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
                if (isCurrent()) {
                    if (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) scope.launch { locateOnce() }
                    else locateFailed = true
                }
            }
            LaunchedEffect(request.locate) {
                if (request.locate <= handledLocate || !isCurrent()) return@LaunchedEffect
                handledLocate = request.locate
                if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) locateOnce()
                else permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
            LaunchedEffect(request.track, request.latitude, request.longitude) {
                val next = withContext(Dispatchers.Default) {
                    val points = request.track.map { point -> RideTrackSample(point.longitude, point.latitude,
                        RideTrackPolicy.normX(point.longitude), RideTrackPolicy.normY(point.latitude), null, null, null, point.gapBefore) }
                    RideTrack(points, points.mapIndexed { index, point -> RideTrackVertex(point.x, point.y, index, point.gapBefore) }, emptyList(), false, false)
                }
                if (isCurrent()) track = next
            }
            LaunchedEffect(track, size, request.recenter) {
                val ready = track ?: return@LaunchedEffect
                if (size.width <= 0 || size.height <= 0 || !isCurrent()) return@LaunchedEffect
                val latitude = request.latitude
                val longitude = request.longitude
                view = if (ready.samples.isNotEmpty()) RideTrackPolicy.fit(ready, size.width, size.height)
                    else if (latitude != null && longitude != null)
                        RideTrackViewport(RideTrackPolicy.normX(longitude), RideTrackPolicy.normY(latitude), 16.0) else null
            }
            val color = COUITheme.colorScheme.primary
            val endpoint = COUITheme.colorScheme.labelSecondary
            Box(modifier.onSizeChanged { size = it }.pointerInput(request.identity) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val before = view
                    if (before != null && isCurrent()) view = before.copy(x = before.x - pan.x / before.scale,
                        y = (before.y - pan.y / before.scale).coerceIn(0.0, 1.0),
                        zoom = (before.zoom + ln(zoom.toDouble()) / ln(2.0)).coerceIn(3.0, 18.0))
                }
            }) {
                val camera = view
                if (camera != null && isCurrent()) {
                    CouiRideTrackBasemap(camera, size, isCurrent, Modifier.matchParentSize())
                    Canvas(Modifier.matchParentSize()) {
                        fun point(x: Double, y: Double) = Offset((size.width / 2 + (x - camera.x) * camera.scale).toFloat(),
                            (size.height / 2 + (y - camera.y) * camera.scale).toFloat())
                        val samples = track?.samples.orEmpty()
                        samples.zipWithNext().forEach { (a, b) -> if (!b.gapBefore)
                            drawLine(color, point(a.x, a.y), point(b.x, b.y), 3.dp.toPx(), StrokeCap.Round) }
                        samples.firstOrNull()?.let { drawCircle(color, 5.dp.toPx(), point(it.x, it.y)) }
                        samples.lastOrNull()?.let { drawCircle(endpoint, 5.dp.toPx(), point(it.x, it.y)) }
                        val latitude = request.latitude
                        val longitude = request.longitude
                        if (samples.isEmpty() && latitude != null && longitude != null)
                            drawCircle(color, 7.dp.toPx(), point(RideTrackPolicy.normX(longitude), RideTrackPolicy.normY(latitude)))
                        phone?.let { drawCircle(endpoint, 7.dp.toPx(), point(RideTrackPolicy.normX(it.longitude), RideTrackPolicy.normY(it.latitude))) }
                    }
                }
                if (locating || locateFailed) Text(stringResource(if (locating) Res.string.history_shared_locating else Res.string.history_shared_locate_failed),
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary)
            }
        }
    }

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
        updatedAt = app.updatedAt, accountEpoch = app.accountEpoch, vehicleEpoch = app.vehicleEpoch)

    private fun JSONObject.sharedObject(): JsonObject = Json.parseToJsonElement(toString()) as JsonObject
    private fun analysis(data: CouiBatteryData): BatteryAnalysis = BatteryAnalysis(
        history = data.history.sharedObject(), summaries = data.summaries.mapValues { it.value.sharedObject() },
        displaySummaries = data.displaySummaries.mapValues { it.value.sharedObject() }, capacity = data.capacity?.sharedObject(),
        health = data.health?.sharedObject(), ocv = data.ocv?.sharedObject(), nominal = data.nominal.sharedObject(), scale = data.scale,
        limited = data.limited, sessions = data.ledger.sessions.map { session -> BatteryChargeSession(session.id, session.fromMs,
            session.toMs, session.ended, session.socStart?.toDouble(), session.socEnd?.toDouble(), session.minutes, session.hidden, session.truncated) })
}
