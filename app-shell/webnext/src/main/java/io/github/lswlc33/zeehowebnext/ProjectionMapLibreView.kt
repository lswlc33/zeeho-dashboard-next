package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import io.github.lswlc33.zeehocoui.ui.HistoryMapPoint
import io.github.lswlc33.zeehocoui.ui.ProjectionMapCameraAction
import io.github.lswlc33.zeehocoui.ui.ProjectionMapHeadingMode
import io.github.lswlc33.zeehocoui.ui.ProjectionMapRequest
import io.github.lswlc33.zeehocoui.ui.ProjectionNavPlace
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real vector 3D renderer for projection navigation. OpenFreeMap provides the WGS-84 vector basemap
 * (including building extrusions); AMap GCJ-02 coordinates are converted before every overlay write.
 */
internal class ProjectionMapLibreView(context: Context) : FrameLayout(context) {
    private val mapView: MapView
    private var map: MapLibreMap? = null
    private var loadedStyle: Style? = null
    private var request: ProjectionMapRequest? = null
    private var appliedDark: Boolean? = null
    private var cameraKey: String? = null
    private var started = false
    private var destroyed = false

    init {
        MapLibre.getInstance(context)
        val options = MapLibreMapOptions.createFromAttributes(context)
            .attributionEnabled(true)
            .logoEnabled(false)
            .localIdeographFontFamilyEnabled(true)
            .localIdeographFontFamily("sans-serif")
        mapView = MapView(context, options)
        addView(mapView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        mapView.onCreate(null)
        mapView.getMapAsync(::onMapReady)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!started && !destroyed) {
            started = true
            mapView.onStart()
            mapView.onResume()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (started && !destroyed) {
            destroyed = true
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    fun setRequest(value: ProjectionMapRequest) {
        if (destroyed) return
        request = value
        applyRequest()
    }

    private fun onMapReady(ready: MapLibreMap) {
        if (destroyed) return
        map = ready
        ready.uiSettings.apply {
            setCompassEnabled(false)
            setLogoEnabled(false)
            setAttributionEnabled(true)
            setAttributionGravity(Gravity.BOTTOM or Gravity.START)
        }
        ready.addOnCameraIdleListener {
            val current = request ?: return@addOnCameraIdleListener
            if (!current.interactive) return@addOnCameraIdleListener
            val position = ready.cameraPosition
            current.onCameraIdle(position.bearing, position.zoom)
        }
        applyRequest()
    }

    private fun applyRequest() {
        val value = request ?: return
        val ready = map ?: return
        if (mapView.width == 0 || mapView.height == 0) {
            mapView.post { applyRequest() }
            return
        }
        if (appliedDark != value.dark) {
            appliedDark = value.dark
            loadedStyle = null
            val expectedDark = value.dark
            val url = if (expectedDark) DARK_STYLE else DAY_STYLE
            ready.setStyle(Style.Builder().fromUri(url)) { style ->
                if (destroyed || request?.dark != expectedDark) {
                    applyRequest()
                    return@setStyle
                }
                loadedStyle = style
                ensureBuildings(style, expectedDark)
                localizeBaseLabels(style)
                ensureOverlayLayers(style, expectedDark)
                request?.let { updateOverlays(style, it) }
                configureGestures(ready, request?.interactive == true)
                applyCamera(ready, request ?: return@setStyle)
            }
        }
        loadedStyle?.let { updateOverlays(it, value) }
        configureGestures(ready, value.interactive)
        applyCamera(ready, value)
    }

    private fun configureGestures(ready: MapLibreMap, interactive: Boolean) {
        ready.uiSettings.setAllGesturesEnabled(interactive)
        ready.uiSettings.setRotateGesturesEnabled(interactive)
        ready.uiSettings.setTiltGesturesEnabled(interactive)
        ready.uiSettings.setZoomGesturesEnabled(interactive)
        ready.uiSettings.setDoubleTapGesturesEnabled(interactive)
    }

    private fun applyCamera(ready: MapLibreMap, value: ProjectionMapRequest) {
        val key = listOf(value.resetKey, value.interactive, value.route.hashCode(), value.origin, value.destination?.id, value.cameraAction, value.cameraActionId, value.headingMode, value.headingDegrees).joinToString("|")
        if (key == cameraKey) return
        cameraKey = key
        val route = value.route.map(::wgs84LatLng)
        val origin = value.origin?.let(::wgs84LatLng)
        val destination = value.destination?.let { wgs84LatLng(it.point) }
        if (route.size > 1) {
            val overview = value.cameraAction == ProjectionMapCameraAction.Overview ||
                (!value.interactive && value.cameraAction != ProjectionMapCameraAction.Follow)
            if (!overview) {
                val routeHeading = bearing(value.origin, value.route.getOrNull(1))
                // North-up is stable at zero degrees. Route-forward follows the
                // next leg. Phone mode preserves the current map/device heading
                // supplied by the shared HUD and falls back to the route heading
                // until a heading sample is available.
                val heading = when (value.headingMode) {
                    ProjectionMapHeadingMode.North -> 0.0
                    ProjectionMapHeadingMode.Phone -> value.headingDegrees ?: routeHeading
                    ProjectionMapHeadingMode.Route -> routeHeading
                }
                val target = origin ?: route.first()
                val position = CameraPosition.Builder()
                    .target(target)
                    .zoom(max(value.zoom, 16.4))
                    .tilt(58.0)
                    .bearing(heading)
                    .build()
                ready.moveCamera(CameraUpdateFactory.newCameraPosition(position))
                return
            }
            val bounds = LatLngBounds.Builder().apply {
                route.forEach { include(it) }
                origin?.let { include(it) }
                destination?.let { include(it) }
            }.build()
            val padding = intArrayOf(dp(30), dp(64), dp(30), dp(72))
            val fitted = ready.getCameraForLatLngBounds(bounds, padding)
            val previewTilt = if (value.interactive) 45.0 else 48.0
            val position = if (fitted != null) {
                CameraPosition.Builder().target(fitted.target).zoom(fitted.zoom).tilt(previewTilt).bearing(0.0).build()
            } else {
                CameraPosition.Builder().target(origin ?: route.first()).zoom(max(value.zoom - 2.0, 12.0)).tilt(previewTilt).bearing(0.0).build()
            }
            ready.moveCamera(CameraUpdateFactory.newCameraPosition(position))
            return
        }
        val target = origin ?: destination ?: return
        val heading = when (value.headingMode) {
            ProjectionMapHeadingMode.North -> 0.0
            ProjectionMapHeadingMode.Phone -> value.headingDegrees ?: 0.0
            ProjectionMapHeadingMode.Route -> value.headingDegrees ?: 0.0
        }
        val position = CameraPosition.Builder()
            .target(target)
            .zoom(value.zoom)
            .tilt(if (value.interactive) 58.0 else 38.0)
            .bearing(if (value.interactive) heading else 0.0)
            .build()
        ready.moveCamera(CameraUpdateFactory.newCameraPosition(position))
    }

    /** OpenFreeMap's default styles prefer Latin names; this map is presented in Chinese. */
    private fun localizeBaseLabels(style: Style) {
        val textField = Expression.coalesce(
            Expression.get("name:zh-Hans"),
            Expression.get("name:zh"),
            Expression.get("name:zh-Hant"),
            Expression.get("name:nonlatin"),
            Expression.get("name"),
            Expression.get("name_en"),
            Expression.get("name:en"),
            Expression.get("name:latin"),
        )
        style.layers.filterIsInstance<SymbolLayer>()
            .filterNot { it.id.contains("shield") }
            .forEach { it.setProperties(PropertyFactory.textField(textField)) }
    }

    private fun ensureBuildings(style: Style, dark: Boolean) {
        if (style.getLayer("building-3d") != null || style.getLayer("projection-3d-buildings") != null) return
        val layer = FillExtrusionLayer("projection-3d-buildings", "openmaptiles")
            .withSourceLayer("building")
            .withProperties(
                PropertyFactory.fillExtrusionHeight(Expression.get("render_height")),
                PropertyFactory.fillExtrusionBase(Expression.get("render_min_height")),
                PropertyFactory.fillExtrusionColor(Color.parseColor(if (dark) "#34465B" else "#D8D0C1")),
                PropertyFactory.fillExtrusionOpacity(0.86f),
            )
        if (style.getLayer("building") != null) style.addLayerAbove(layer, "building") else style.addLayer(layer)
    }

    private fun ensureOverlayLayers(style: Style, dark: Boolean) {
        if (style.getSource(SOURCE_ROUTE) != null) return
        style.addSource(GeoJsonSource(SOURCE_ROUTE, emptyCollection()))
        style.addSource(GeoJsonSource(SOURCE_ORIGIN, emptyCollection()))
        style.addSource(GeoJsonSource(SOURCE_DESTINATION, emptyCollection()))
        style.addSource(GeoJsonSource(SOURCE_PLACES, emptyCollection()))
        style.addSource(GeoJsonSource(SOURCE_PLACES_LABEL, emptyCollection()))
        style.addSource(GeoJsonSource(SOURCE_TRAFFIC, emptyCollection()))
        val routeColor = if (dark) "#55C7FF" else "#176BFF"
        val labelColor = if (dark) "#FFFFFF" else "#172033"
        val haloColor = if (dark) "#0A1624" else "#FFFFFF"
        style.addLayer(
            LineLayer(LAYER_ROUTE_GLOW, SOURCE_ROUTE).withProperties(
                PropertyFactory.lineColor(routeColor),
                PropertyFactory.lineWidth(13f),
                PropertyFactory.lineOpacity(0.28f),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            )
        )
        style.addLayer(
            LineLayer(LAYER_ROUTE, SOURCE_ROUTE).withProperties(
                PropertyFactory.lineColor(routeColor),
                PropertyFactory.lineWidth(6.5f),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            )
        )
        for ((index, color) in TRAFFIC_COLORS.withIndex()) {
            val layer = LineLayer(TRAFFIC_LAYER_PREFIX + (index + 1), SOURCE_TRAFFIC).withFilter(
                Expression.eq(Expression.get("status"), Expression.literal((index + 1).toString()))
            ).withProperties(
                PropertyFactory.lineColor(color),
                PropertyFactory.lineWidth(5.2f),
                PropertyFactory.lineOpacity(0.92f),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            )
            style.addLayer(layer)
        }
        style.addLayer(
            CircleLayer(LAYER_PLACES, SOURCE_PLACES).withProperties(
                PropertyFactory.circleRadius(5.5f),
                PropertyFactory.circleColor("#F59E0B"),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(1.8f),
            )
        )
        style.addLayer(
            CircleLayer(LAYER_ORIGIN, SOURCE_ORIGIN).withProperties(
                PropertyFactory.circleRadius(8f),
                PropertyFactory.circleColor("#176BFF"),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(2.8f),
            )
        )
        style.addLayer(
            CircleLayer(LAYER_DESTINATION, SOURCE_DESTINATION).withProperties(
                PropertyFactory.circleRadius(8f),
                PropertyFactory.circleColor("#EF4444"),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(2.8f),
            )
        )
        style.addLayer(symbolLayer(LAYER_PLACES_LABEL, SOURCE_PLACES_LABEL, labelColor, haloColor, 11.5f, allowOverlap = false, sortByRank = true))
        style.addLayer(symbolLayer(LAYER_DESTINATION_LABEL, SOURCE_DESTINATION, labelColor, haloColor, 13.5f, allowOverlap = true))
    }

    private fun symbolLayer(id: String, source: String, labelColor: String, haloColor: String, size: Float, allowOverlap: Boolean, sortByRank: Boolean = false): SymbolLayer {
        val layer = SymbolLayer(id, source).withProperties(
            PropertyFactory.textField(Expression.get("name")),
            PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
            PropertyFactory.textSize(size),
            PropertyFactory.textColor(labelColor),
            PropertyFactory.textHaloColor(haloColor),
            PropertyFactory.textHaloWidth(2f),
            PropertyFactory.textAllowOverlap(allowOverlap),
            PropertyFactory.textPadding(6f),
            PropertyFactory.textMaxWidth(7f),
            PropertyFactory.textOffset(arrayOf(0f, 1.15f)),
        )
        if (sortByRank) layer.setProperties(PropertyFactory.symbolSortKey(Expression.get("rank")))
        return layer
    }

    private fun updateOverlays(style: Style, value: ProjectionMapRequest) {
        val route = if (value.route.size > 1) {
            val line = LineString.fromLngLats(value.route.map(::pointFrom))
            FeatureCollection.fromFeatures(listOf(Feature.fromGeometry(line)))
        } else emptyCollection()
        val origin = value.origin?.let { Feature.fromGeometry(pointFrom(it)) }
        val destination = value.destination?.let { featureWithName(it) }
        val places = value.places.take(12).map(::featureWithName)
        val placeLabels = value.places.filter { it.name.isNotBlank() }.take(5).mapIndexed { index, place -> featureWithName(place, index) }
        val traffic = FeatureCollection.fromFeatures(value.traffic.mapNotNull { road ->
            if (road.points.size < 2) return@mapNotNull null
            Feature.fromGeometry(LineString.fromLngLats(road.points.map(::pointFrom))).apply {
                addStringProperty("status", road.status.toString())
            }
        })
        (style.getSourceAs<GeoJsonSource>(SOURCE_ROUTE))?.setGeoJson(route)
        (style.getSourceAs<GeoJsonSource>(SOURCE_ORIGIN))?.setGeoJson(single(origin))
        (style.getSourceAs<GeoJsonSource>(SOURCE_DESTINATION))?.setGeoJson(single(destination))
        (style.getSourceAs<GeoJsonSource>(SOURCE_PLACES))?.setGeoJson(FeatureCollection.fromFeatures(places))
        (style.getSourceAs<GeoJsonSource>(SOURCE_PLACES_LABEL))?.setGeoJson(FeatureCollection.fromFeatures(placeLabels))
        (style.getSourceAs<GeoJsonSource>(SOURCE_TRAFFIC))?.setGeoJson(traffic)
    }

    private fun featureWithName(place: ProjectionNavPlace, rank: Int = 0): Feature =
        Feature.fromGeometry(pointFrom(place.point)).apply {
            addStringProperty("name", place.name.take(48))
            addNumberProperty("rank", rank)
        }

    private fun pointFrom(point: HistoryMapPoint): Point = wgs84LatLng(point).let { Point.fromLngLat(it.longitude, it.latitude) }

    private fun single(feature: Feature?): FeatureCollection =
        if (feature == null) emptyCollection() else FeatureCollection.fromFeatures(listOf(feature))

    private fun emptyCollection(): FeatureCollection = FeatureCollection.fromFeatures(emptyList<Feature>())

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val DAY_STYLE = "https://tiles.openfreemap.org/styles/liberty"
        private const val DARK_STYLE = "https://tiles.openfreemap.org/styles/dark"
        private const val SOURCE_ROUTE = "pn-route"
        private const val SOURCE_ORIGIN = "pn-origin"
        private const val SOURCE_DESTINATION = "pn-destination"
        private const val SOURCE_PLACES = "pn-places"
        private const val SOURCE_PLACES_LABEL = "pn-places-label"
        private const val SOURCE_TRAFFIC = "pn-traffic"
        private const val TRAFFIC_LAYER_PREFIX = "pn-traffic-"
        private val TRAFFIC_COLORS = arrayOf("#22C55E", "#FACC15", "#EF4444", "#991B1B")
        private const val LAYER_ROUTE_GLOW = "pn-route-glow"
        private const val LAYER_ROUTE = "pn-route-line"
        private const val LAYER_ORIGIN = "pn-origin-circle"
        private const val LAYER_DESTINATION = "pn-destination-circle"
        private const val LAYER_PLACES = "pn-places-circle"
        private const val LAYER_DESTINATION_LABEL = "pn-destination-label"
        private const val LAYER_PLACES_LABEL = "pn-places-label"

        private fun bearing(from: HistoryMapPoint?, to: HistoryMapPoint?): Double {
            if (from == null || to == null) return 0.0
            val lat1 = Math.toRadians(from.latitude)
            val lat2 = Math.toRadians(to.latitude)
            val deltaLon = Math.toRadians(to.longitude - from.longitude)
            return (Math.toDegrees(atan2(sin(deltaLon) * cos(lat2), cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(deltaLon))) + 360.0) % 360.0
        }

        private fun wgs84LatLng(point: HistoryMapPoint): LatLng {
            val gcjLat = point.latitude
            val gcjLng = point.longitude
            if (gcjLng < 72.004 || gcjLng > 137.8347 || gcjLat < 0.8293 || gcjLat > 55.8271) return LatLng(gcjLat, gcjLng)
            val x = gcjLng - 105.0
            val y = gcjLat - 35.0
            var dLat = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
            dLat += (20.0 * sin(6.0 * x * Math.PI) + 20.0 * sin(2.0 * x * Math.PI)) * 2.0 / 3.0
            dLat += (20.0 * sin(y * Math.PI) + 40.0 * sin(y / 3.0 * Math.PI)) * 2.0 / 3.0
            dLat += (160.0 * sin(y / 12.0 * Math.PI) + 320.0 * sin(y * Math.PI / 30.0)) * 2.0 / 3.0
            var dLng = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
            dLng += (20.0 * sin(6.0 * x * Math.PI) + 20.0 * sin(2.0 * x * Math.PI)) * 2.0 / 3.0
            dLng += (20.0 * sin(x * Math.PI) + 40.0 * sin(x / 3.0 * Math.PI)) * 2.0 / 3.0
            dLng += (150.0 * sin(x / 12.0 * Math.PI) + 300.0 * sin(x / 30.0 * Math.PI)) * 2.0 / 3.0
            val radLat = gcjLat / 180.0 * Math.PI
            val a = 6378245.0
            val ee = 0.00669342162296594323
            val magic = 1.0 - ee * sin(radLat) * sin(radLat)
            val sqrtMagic = sqrt(magic)
            dLat = (dLat * 180.0) / ((a * (1.0 - ee)) / (magic * sqrtMagic) * Math.PI)
            dLng = (dLng * 180.0) / (a / sqrtMagic * cos(radLat) * Math.PI)
            return LatLng((gcjLat * 2.0 - (gcjLat + dLat)).coerceIn(-85.0, 85.0), (gcjLng * 2.0 - (gcjLng + dLng)).coerceIn(-180.0, 180.0))
        }
    }
}
