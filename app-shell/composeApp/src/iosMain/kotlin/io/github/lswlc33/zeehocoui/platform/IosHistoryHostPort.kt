@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.ui.*
import io.github.lswlc33.zeehoshared.BatteryAnalysis
import kotlinx.cinterop.*
import kotlinx.serialization.json.*
import platform.CoreLocation.*
import platform.Foundation.*
import platform.MapKit.*
import platform.UIKit.*
import platform.darwin.NSObject
import kotlin.math.*

/**
 * iOS implementation of [HistoryHostPort]:
 * - Native Apple MapKit ([MKMapView]) with GCJ-02 <-> WGS-84 conversion for China basemaps.
 * - CoreLocation one-shot positioning for "My location" / "Both" modes.
 * - Native navigation handoff (Apple Maps / Amap / Baidu / Tencent / Google).
 * - Local sample ledger & battery spec / range preference persistence in NSUserDefaults,
 *   allowing background keep-alive charging observations to feed battery analysis.
 */
public class IosHistoryHostPort(
    private val repository: AppRepository,
) : HistoryHostPort {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val json = Json { ignoreUnknownKeys = true }

    private fun normVin(vin: String): String = vin.trim().uppercase()
    private fun samplesKey(vin: String): String = "zeehocoui.ios.samples.v1." + normVin(vin)
    private fun specKey(vin: String): String = "zeehocoui.ios.battery_spec.v1." + normVin(vin)
    private fun rangeKey(vin: String): String = "zeehocoui.ios.range_pref.v1." + normVin(vin)

    private data class IosSampleRow(
        val timeMs: Long,
        val soc: Double?,
        val charging: Boolean?,
        val voltage: Double?,
        val currentA: Double?,
        val temperatureC: Double?,
    )

    /** Record a fresh vehicle observation into the local iOS ledger (called on foreground & background refreshes). */
    public fun recordObservation(state: AppState) {
        val vehicle = state.vehicle ?: return
        val status = state.status ?: return
        val vin = normVin(vehicle.vin)
        if (vin.isEmpty() || status.observedAt < 946_684_800_000L) return
        val bat = state.responses["battery_info"]?.takeIf { it.ok }?.obj()
        val cell = (bat?.get("batteryInfoList") as? JsonArray)?.firstOrNull() as? JsonObject ?: bat
        val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
        val charging = parseCharging(cell) ?: parseCharging(home)
        val currentA = (cell?.get("current") as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
        val existing = loadSamples(vin).toMutableList()
        val last = existing.lastOrNull()
        if (last != null && abs(status.observedAt - last.timeMs) < 25_000L &&
            last.soc == status.soc && last.charging == charging &&
            last.voltage == status.voltage && last.currentA == currentA
        ) return
        existing.add(
            IosSampleRow(
                timeMs = status.observedAt,
                soc = status.soc,
                charging = charging,
                voltage = status.voltage,
                currentA = currentA,
                temperatureC = status.temperatureC,
            )
        )
        val trimmed = if (existing.size > 720) existing.takeLast(720) else existing
        saveSamples(vin, trimmed)
    }

    private fun parseCharging(obj: JsonObject?): Boolean? {
        if (obj == null) return null
        (obj["charging"] as? JsonPrimitive)?.booleanOrNull?.let { return it }
        for (k in listOf("chargeState", "chargeStatus", "chargingStatus")) {
            val n = (obj[k] as? JsonPrimitive)?.doubleOrNull
            if (n == 1.0) return true
            if (n == 0.0) return false
        }
        return null
    }

    private fun loadSamples(vin: String): List<IosSampleRow> {
        val raw = defaults.stringForKey(samplesKey(vin)) ?: return emptyList()
        val arr = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val t = (obj["t"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            IosSampleRow(
                timeMs = t,
                soc = (obj["soc"] as? JsonPrimitive)?.doubleOrNull,
                charging = (obj["chg"] as? JsonPrimitive)?.booleanOrNull,
                voltage = (obj["v"] as? JsonPrimitive)?.doubleOrNull,
                currentA = (obj["a"] as? JsonPrimitive)?.doubleOrNull,
                temperatureC = (obj["temp"] as? JsonPrimitive)?.doubleOrNull,
            )
        }.sortedBy { it.timeMs }
    }

    private fun saveSamples(vin: String, samples: List<IosSampleRow>) {
        val arr = buildJsonArray {
            samples.forEach { s ->
                add(buildJsonObject {
                    put("t", s.timeMs)
                    s.soc?.let { put("soc", it) }
                    s.charging?.let { put("chg", it) }
                    s.voltage?.let { put("v", it) }
                    s.currentA?.let { put("a", it) }
                    s.temperatureC?.let { put("temp", it) }
                })
            }
        }
        defaults.setObject(arr.toString(), forKey = samplesKey(vin))
        defaults.synchronize()
    }

    private fun loadBatterySpec(vin: String): HistoryBatterySpec? {
        val raw = defaults.stringForKey(specKey(vin)) ?: return null
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val v = (obj["v"] as? JsonPrimitive)?.doubleOrNull
        val ah = (obj["ah"] as? JsonPrimitive)?.doubleOrNull
        val cells = (obj["cells"] as? JsonPrimitive)?.intOrNull
        val dual = (obj["dual"] as? JsonPrimitive)?.booleanOrNull ?: false
        return HistoryBatterySpec(v, ah, cells, dual).takeIf { it.valid }
    }

    override suspend fun saveBatterySpec(identity: AppFeatureIdentity, spec: HistoryBatterySpec): Boolean {
        if (!spec.valid || !repository.featureIdentityCurrent(identity)) return false
        val vin = normVin(identity.vin)
        if (vin.isEmpty()) return false
        val obj = buildJsonObject {
            spec.voltage?.let { put("v", it) }
            spec.ampHours?.let { put("ah", it) }
            spec.series?.let { put("cells", it) }
            put("dual", spec.dual)
        }
        defaults.setObject(obj.toString(), forKey = specKey(vin))
        defaults.synchronize()
        return true
    }

    override suspend fun batteryRange(identity: AppFeatureIdentity): BatteryRangeReadout? {
        if (!repository.featureIdentityCurrent(identity)) return null
        val vin = normVin(identity.vin)
        val pref = loadRangePref(vin)
        val st = repository.state.value
        val soc = st.status?.soc
        val home = st.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
        val reportedRemaining = home?.number("hmiRidableMile", "remainingMileage", "range", "rangeKm")
        val remaining = when (pref.mode) {
            "custom" -> if (soc != null && pref.fullKm != null) (soc / 100.0) * pref.fullKm else reportedRemaining
            else -> reportedRemaining
        }
        return BatteryRangeReadout(
            identity = identity,
            preferences = pref,
            basis = pref.mode,
            remainingKm = remaining,
        )
    }

    override suspend fun saveBatteryRange(identity: AppFeatureIdentity, preferences: BatteryRangePreferences): Boolean {
        if (!preferences.valid || !repository.featureIdentityCurrent(identity)) return false
        val vin = normVin(identity.vin)
        if (vin.isEmpty()) return false
        val obj = buildJsonObject {
            put("mode", preferences.mode)
            preferences.fullKm?.let { put("fullKm", it) }
        }
        defaults.setObject(obj.toString(), forKey = rangeKey(vin))
        defaults.synchronize()
        return true
    }

    private fun loadRangePref(vin: String): BatteryRangePreferences {
        val raw = defaults.stringForKey(rangeKey(vin)) ?: return BatteryRangePreferences()
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return BatteryRangePreferences()
        val mode = (obj["mode"] as? JsonPrimitive)?.contentOrNull ?: "default"
        val fullKm = (obj["fullKm"] as? JsonPrimitive)?.doubleOrNull
        return BatteryRangePreferences(mode, fullKm).takeIf { it.valid } ?: BatteryRangePreferences()
    }

    override suspend fun read(request: HistoryReadRequest): HistoryHostReadout? {
        if (!repository.featureIdentityCurrent(request.identity)) return null
        val vin = normVin(request.identity.vin)
        val all = loadSamples(vin)
        val nowMs = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
        val windowMs = when (request.range) {
            "24h" -> 24L * 3600_000L
            "7d" -> 7L * 86_400_000L
            "30d" -> 30L * 86_400_000L
            else -> 365L * 86_400_000L
        }
        val from = request.fromMs ?: (nowMs - windowMs)
        val to = request.toMs ?: nowMs
        val filtered = all.filter { it.timeMs in from..to }.map { row ->
            AppHistorySample(
                accountId = request.identity.accountId,
                ownerAccountId = request.identity.ownerAccountId,
                vin = request.identity.vin,
                timeMs = row.timeMs,
                voltage = row.voltage,
                temperatureC = row.temperatureC,
                soc = row.soc,
            )
        }
        val analysis = if (request.includeAnalysis) computeIosBatteryAnalysis(all, loadBatterySpec(vin)) else BatteryAnalysis()
        return HistoryHostReadout(
            identity = request.identity,
            samples = filtered,
            analysis = analysis,
            localAnalysisAvailable = all.isNotEmpty(),
            error = false,
        )
    }

    /**
     * Estimate battery capacity (Ah) from continuous local charging segments with positive current
     * and >= 20% SOC delta. Never fabricates capacity from SOC alone or server SOH.
     */
    private fun computeIosBatteryAnalysis(samples: List<IosSampleRow>, spec: HistoryBatterySpec?): BatteryAnalysis {
        if (samples.size < 3) return BatteryAnalysis()
        val estimates = mutableListOf<Double>()
        var segStartSoc: Double? = null
        var segAh = 0.0
        var prev: IosSampleRow? = null
        fun flush(endSoc: Double?) {
            val start = segStartSoc
            if (start != null && endSoc != null) {
                val deltaSoc = endSoc - start
                if (deltaSoc >= 20.0 && segAh > 0.5) {
                    val est = segAh / (deltaSoc / 100.0)
                    if (est in 5.0..500.0) estimates.add(est)
                }
            }
            segStartSoc = null
            segAh = 0.0
        }
        for (s in samples) {
            val p = prev
            val gapOk = p != null && (s.timeMs - p.timeMs) in 1_000L..900_000L
            if (s.charging == true && s.soc != null) {
                if (segStartSoc == null || !gapOk || p?.charging != true) {
                    flush(p?.soc)
                    segStartSoc = s.soc
                    segAh = 0.0
                } else {
                    val dtHours = (s.timeMs - p.timeMs) / 3_600_000.0
                    val cur = listOfNotNull(p.currentA?.let(::abs), s.currentA?.let(::abs))
                        .takeIf { it.isNotEmpty() }?.average()
                    if (cur != null && cur in 0.5..200.0) {
                        segAh += cur * dtHours
                    }
                }
            } else {
                flush(p?.soc)
            }
            prev = s
        }
        flush(prev?.soc)
        if (estimates.isEmpty()) return BatteryAnalysis()
        val sorted = estimates.sorted()
        val medianAh = sorted[sorted.size / 2]
        val ratedAh = spec?.ampHours?.takeIf { it > 0 }
        val healthPct = ratedAh?.let { ((medianAh / it) * 100.0).coerceIn(10.0, 120.0) }
        val payload = buildJsonObject {
            putJsonObject("capacity") { put("ah", medianAh) }
            putJsonObject("health") {
                put("reason", if (healthPct != null) "estimate" else "no_spec")
                if (healthPct != null) put("percent", healthPct)
            }
        }
        return BatteryAnalysis.fromJson(payload.toString())
    }

    override fun navigate(identity: AppFeatureIdentity, latitude: Double, longitude: Double, address: String): Boolean =
        navigate(identity, latitude, longitude, address, HistoryMapNavigationProvider.Amap)

    override fun navigate(
        identity: AppFeatureIdentity,
        latitude: Double,
        longitude: Double,
        address: String,
        provider: HistoryMapNavigationProvider,
    ): Boolean {
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        val label = address.ifBlank { "Vehicle" }
        val encoded = (label as NSString).stringByAddingPercentEncodingWithAllowedCharacters(
            NSCharacterSet.URLQueryAllowedCharacterSet
        ) ?: "Vehicle"
        val (wgsLat, wgsLon) = gcj02ToWgs84(latitude, longitude)
        val candidates = when (provider) {
            HistoryMapNavigationProvider.Amap -> listOf(
                "iosamap://navi?sourceApplication=ZeehoCoui&poiname=$encoded&lat=$latitude&lon=$longitude&dev=0&style=2",
                "http://maps.apple.com/?daddr=$wgsLat,$wgsLon&dirflg=d",
            )
            HistoryMapNavigationProvider.Baidu -> listOf(
                "baidumap://map/direction?destination=latlng:$latitude,$longitude|name:$encoded&coord_type=gcj02&mode=driving&src=ios.zeeho.coui",
                "http://maps.apple.com/?daddr=$wgsLat,$wgsLon&dirflg=d",
            )
            HistoryMapNavigationProvider.Tencent -> listOf(
                "qqmap://map/routeplan?type=drive&to=$encoded&tocoord=$latitude,$longitude&referer=ZeehoCoui",
                "http://maps.apple.com/?daddr=$wgsLat,$wgsLon&dirflg=d",
            )
            HistoryMapNavigationProvider.Google -> listOf(
                "comgooglemaps://?daddr=$wgsLat,$wgsLon&directionsmode=driving",
                "http://maps.apple.com/?daddr=$wgsLat,$wgsLon&dirflg=d",
            )
        }
        val app = UIApplication.sharedApplication
        for (rawUrl in candidates) {
            val url = NSURL.URLWithString(rawUrl) ?: continue
            if (app.canOpenURL(url)) {
                app.openURL(url, options = emptyMap<Any?, Any?>(), completionHandler = null)
                return true
            }
        }
        val appleUrl = NSURL.URLWithString("http://maps.apple.com/?daddr=$wgsLat,$wgsLon&dirflg=d") ?: return false
        app.openURL(appleUrl, options = emptyMap<Any?, Any?>(), completionHandler = null)
        return true
    }

    @Composable
    override fun mapProvider(): String = "apple"

    override fun openLocationSettings(): Boolean {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return false
        UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any?>(), completionHandler = null)
        return true
    }

    @Composable
    override fun MapSurface(request: HistoryMapRequest, modifier: Modifier) {
        if (!request.visible) return
        val holder = remember { IosMapHolder() }
        val latestOnLocation by rememberUpdatedState(request.onLocation)

        DisposableEffect(holder) {
            onDispose { holder.dispose() }
        }

        LaunchedEffect(request.locate) {
            if (request.locate > 0) {
                holder.requestLocation { state -> latestOnLocation?.invoke(state) }
            }
        }

        UIKitView(
            modifier = modifier,
            factory = {
                holder.createMapView(request)
            },
            update = { mapView ->
                holder.updateMapView(mapView, request)
            },
        )
    }
}

private class IosMapHolder {
    private var mapDelegate: IosMapViewDelegate? = null
    private var locationManager: CLLocationManager? = null
    private var locationDelegate: IosLocationDelegate? = null
    private var lastCarCoord: Pair<Double, Double>? = null
    private var lastUserCoord: Pair<Double, Double>? = null
    private var lastTrackKey: Int = 0
    private var lastRecenter: Int = -1
    private var lastViewportActionId: Int = -1
    private var lastPlayhead: HistoryMapPoint? = null
    private var hasPositionedCamera: Boolean = false
    private var carAnnotation: MKPointAnnotation? = null
    private var playheadAnnotation: MKPointAnnotation? = null

    fun createMapView(request: HistoryMapRequest): MKMapView {
        val mapView = MKMapView()
        val delegate = IosMapViewDelegate()
        mapDelegate = delegate
        mapView.delegate = delegate
        mapView.showsCompass = request.interactive
        mapView.showsScale = request.interactive
        applyInteraction(mapView, request.interactive)
        updateMapView(mapView, request)
        return mapView
    }

    private fun applyInteraction(mapView: MKMapView, interactive: Boolean) {
        mapView.scrollEnabled = interactive
        mapView.zoomEnabled = interactive
        mapView.rotateEnabled = interactive
        mapView.pitchEnabled = false
        mapView.userInteractionEnabled = interactive
    }

    fun updateMapView(mapView: MKMapView, request: HistoryMapRequest) {
        applyInteraction(mapView, request.interactive)
        val targetMapType = if (request.satellite) MKMapTypeHybrid else MKMapTypeStandard
        if (mapView.mapType != targetMapType) mapView.mapType = targetMapType
        mapView.showsUserLocation = request.mode == HistoryMapMode.Me || request.mode == HistoryMapMode.Both

        // 1. Vehicle marker
        val lat = request.latitude?.takeIf { it.isFinite() && it in -90.0..90.0 && (it != 0.0 || request.longitude != 0.0) }
        val lon = request.longitude?.takeIf { it.isFinite() && it in -180.0..180.0 }
        val carWgs = if (lat != null && lon != null) gcj02ToWgs84(lat, lon) else null
        if (carWgs != lastCarCoord) {
            carAnnotation?.let { mapView.removeAnnotation(it) }
            carAnnotation = if (carWgs != null) {
                MKPointAnnotation().apply {
                    setCoordinate(CLLocationCoordinate2DMake(carWgs.first, carWgs.second))
                    setTitle("车辆位置")
                    mapView.addAnnotation(this)
                }
            } else null
            val positionChanged = lastCarCoord != null
            lastCarCoord = carWgs
            if (carWgs != null && (!hasPositionedCamera || !request.preserveViewportOnPositionUpdate || !positionChanged)) {
                centerOn(mapView, carWgs.first, carWgs.second, request.zoom)
                hasPositionedCamera = true
            }
        }

        // 2. Track polylines (segmented at gapBefore, never connecting gaps)
        val trackKey = request.track.hashCode()
        if (trackKey != lastTrackKey) {
            lastTrackKey = trackKey
            mapView.removeOverlays(mapView.overlays)
            if (request.track.isNotEmpty()) {
                val segments = mutableListOf<MutableList<Pair<Double, Double>>>()
                for (pt in request.track) {
                    if (!pt.latitude.isFinite() || !pt.longitude.isFinite()) continue
                    if (segments.isEmpty() || pt.gapBefore) segments.add(mutableListOf())
                    segments.last().add(gcj02ToWgs84(pt.latitude, pt.longitude))
                }
                var boundingRect: CValue<MKMapRect>? = null
                for (seg in segments) {
                    if (seg.size < 2) continue
                    memScoped {
                        val coords = allocArray<CLLocationCoordinate2D>(seg.size)
                        seg.forEachIndexed { i, (sLat, sLon) ->
                            coords[i].latitude = sLat
                            coords[i].longitude = sLon
                        }
                        val polyline = MKPolyline.polylineWithCoordinates(coords, count = seg.size.convert())
                        mapView.addOverlay(polyline)
                        val r = polyline.boundingMapRect
                        boundingRect = if (boundingRect == null) r else MKMapRectUnion(boundingRect!!, r)
                    }
                }
                boundingRect?.let { rect ->
                    mapView.setVisibleMapRect(rect, edgePadding = UIEdgeInsetsMake(32.0, 32.0, 32.0, 32.0), animated = false)
                    hasPositionedCamera = true
                }
            }
        }

        // 3. Playhead marker
        if (request.playhead != lastPlayhead) {
            lastPlayhead = request.playhead
            playheadAnnotation?.let { mapView.removeAnnotation(it) }
            val ph = request.playhead
            playheadAnnotation = if (ph != null && ph.latitude.isFinite() && ph.longitude.isFinite()) {
                val (pLat, pLon) = gcj02ToWgs84(ph.latitude, ph.longitude)
                if (request.followPlayhead) centerOn(mapView, pLat, pLon, request.zoom)
                MKPointAnnotation().apply {
                    setCoordinate(CLLocationCoordinate2DMake(pLat, pLon))
                    setTitle("回放位置")
                    mapView.addAnnotation(this)
                }
            } else null
        }

        // 4. Explicit recenter / mode change
        if (request.recenter != lastRecenter) {
            lastRecenter = request.recenter
            fitMode(mapView, request.mode, carWgs, lastUserCoord, request.zoom)
        }

        // 5. Explicit viewport actions
        if (request.viewportActionId != lastViewportActionId && request.viewportAction.isNotBlank()) {
            lastViewportActionId = request.viewportActionId
            when (request.viewportAction) {
                "recenter_vehicle" -> carWgs?.let { centerOn(mapView, it.first, it.second, request.zoom) }
                "recenter_me" -> lastUserCoord?.let { centerOn(mapView, it.first, it.second, request.zoom) }
                "zoom_in" -> zoomBy(mapView, 0.5)
                "zoom_out" -> zoomBy(mapView, 2.0)
            }
        }
    }

    private fun centerOn(mapView: MKMapView, lat: Double, lon: Double, zoom: Double) {
        val spanMeters = (1200.0 * 2.0.pow(16.0 - zoom)).coerceIn(200.0, 50_000.0)
        val region = MKCoordinateRegionMakeWithDistance(CLLocationCoordinate2DMake(lat, lon), spanMeters, spanMeters)
        mapView.setRegion(region, animated = true)
    }

    private fun zoomBy(mapView: MKMapView, factor: Double) {
        mapView.region.useContents {
            val nextLat = (span.latitudeDelta * factor).coerceIn(0.0005, 60.0)
            val nextLon = (span.longitudeDelta * factor).coerceIn(0.0005, 60.0)
            val nextRegion = MKCoordinateRegionMake(
                CLLocationCoordinate2DMake(center.latitude, center.longitude),
                MKCoordinateSpanMake(nextLat, nextLon),
            )
            mapView.setRegion(nextRegion, animated = true)
        }
    }

    private fun fitMode(
        mapView: MKMapView,
        mode: HistoryMapMode?,
        carWgs: Pair<Double, Double>?,
        userWgs: Pair<Double, Double>?,
        zoom: Double,
    ) {
        when (mode) {
            HistoryMapMode.Me -> userWgs?.let { centerOn(mapView, it.first, it.second, zoom) }
            HistoryMapMode.Both -> {
                if (carWgs != null && userWgs != null) {
                    val midLat = (carWgs.first + userWgs.first) / 2.0
                    val midLon = (carWgs.second + userWgs.second) / 2.0
                    val latDelta = (abs(carWgs.first - userWgs.first) * 1.6).coerceAtLeast(0.004)
                    val lonDelta = (abs(carWgs.second - userWgs.second) * 1.6).coerceAtLeast(0.004)
                    mapView.setRegion(
                        MKCoordinateRegionMake(
                            CLLocationCoordinate2DMake(midLat, midLon),
                            MKCoordinateSpanMake(latDelta, lonDelta),
                        ),
                        animated = true,
                    )
                } else {
                    (carWgs ?: userWgs)?.let { centerOn(mapView, it.first, it.second, zoom) }
                }
            }
            else -> carWgs?.let { centerOn(mapView, it.first, it.second, zoom) }
        }
    }

    fun requestLocation(callback: (HistoryMapLocationState) -> Unit) {
        if (!CLLocationManager.locationServicesEnabled()) {
            callback(HistoryMapLocationState(error = HistoryMapLocationError.NoService))
            return
        }
        val mgr = locationManager ?: CLLocationManager().also {
            it.desiredAccuracy = kCLLocationAccuracyBest
            locationManager = it
        }
        val delegate = IosLocationDelegate(
            onResult = { wgsLat, wgsLon ->
                lastUserCoord = wgsLat to wgsLon
                val (gcjLat, gcjLon) = wgs84ToGcj02(wgsLat, wgsLon)
                callback(HistoryMapLocationState(point = HistoryMapPoint(gcjLat, gcjLon), locating = false, error = null))
            },
            onError = { err ->
                callback(HistoryMapLocationState(locating = false, error = err))
            },
        )
        locationDelegate = delegate
        mgr.delegate = delegate
        val status = mgr.authorizationStatus
        when (status) {
            kCLAuthorizationStatusDenied, kCLAuthorizationStatusRestricted -> {
                callback(HistoryMapLocationState(locating = false, error = HistoryMapLocationError.Permission))
            }
            kCLAuthorizationStatusNotDetermined -> {
                callback(HistoryMapLocationState(locating = true))
                mgr.requestWhenInUseAuthorization()
            }
            else -> {
                callback(HistoryMapLocationState(locating = true))
                mgr.requestLocation()
            }
        }
    }

    fun dispose() {
        locationManager?.stopUpdatingLocation()
        locationManager?.delegate = null
        locationManager = null
        locationDelegate = null
        mapDelegate = null
    }
}

private class IosMapViewDelegate : NSObject(), MKMapViewDelegateProtocol {
    override fun mapView(mapView: MKMapView, rendererForOverlay: MKOverlayProtocol): MKOverlayRenderer {
        val polyline = rendererForOverlay as? MKPolyline
        if (polyline != null) {
            return MKPolylineRenderer(polyline = polyline).apply {
                strokeColor = UIColor.systemBlueColor
                lineWidth = 4.0
            }
        }
        return MKOverlayRenderer(overlay = rendererForOverlay)
    }
}

private class IosLocationDelegate(
    private val onResult: (Double, Double) -> Unit,
    private val onError: (HistoryMapLocationError) -> Unit,
) : NSObject(), CLLocationManagerDelegateProtocol {
    override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
        val loc = didUpdateLocations.lastOrNull() as? CLLocation ?: return
        loc.coordinate.useContents {
            if (latitude.isFinite() && longitude.isFinite()) {
                onResult(latitude, longitude)
            }
        }
    }

    override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
        val err = when (didFailWithError.code.toInt()) {
            kCLErrorDenied.toInt() -> HistoryMapLocationError.Permission
            else -> HistoryMapLocationError.Other
        }
        onError(err)
    }

    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
        when (manager.authorizationStatus) {
            kCLAuthorizationStatusAuthorizedAlways, kCLAuthorizationStatusAuthorizedWhenInUse -> manager.requestLocation()
            kCLAuthorizationStatusDenied, kCLAuthorizationStatusRestricted -> onError(HistoryMapLocationError.Permission)
            else -> Unit
        }
    }
}

// MARK: - GCJ-02 <-> WGS-84 coordinate conversion for China Apple MapKit alignment

private const val GCJ_A = 6378245.0
private const val GCJ_EE = 0.00669342162296594323

private fun outOfChina(lat: Double, lon: Double): Boolean =
    lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271

private fun transformLat(x: Double, y: Double): Double {
    var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
    ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
    ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
    ret += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
    return ret
}

private fun transformLon(x: Double, y: Double): Double {
    var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
    ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
    ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
    ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
    return ret
}

private fun wgs84ToGcj02(lat: Double, lon: Double): Pair<Double, Double> {
    if (outOfChina(lat, lon)) return lat to lon
    var dLat = transformLat(lon - 105.0, lat - 35.0)
    var dLon = transformLon(lon - 105.0, lat - 35.0)
    val radLat = lat / 180.0 * PI
    var magic = sin(radLat)
    magic = 1.0 - GCJ_EE * magic * magic
    val sqrtMagic = sqrt(magic)
    dLat = (dLat * 180.0) / ((GCJ_A * (1.0 - GCJ_EE)) / (magic * sqrtMagic) * PI)
    dLon = (dLon * 180.0) / (GCJ_A / sqrtMagic * cos(radLat) * PI)
    return (lat + dLat) to (lon + dLon)
}

private fun gcj02ToWgs84(lat: Double, lon: Double): Pair<Double, Double> {
    if (outOfChina(lat, lon)) return lat to lon
    val (gLat, gLon) = wgs84ToGcj02(lat, lon)
    return (lat * 2.0 - gLat) to (lon * 2.0 - gLon)
}
