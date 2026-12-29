package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehocoui.ui.ProjectionHudLayout
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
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
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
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
import kotlin.math.roundToInt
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
            .attributionEnabled(false)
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) {
            cameraKey = null
            mapView.post { applyRequest() }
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
            setAttributionEnabled(false)
        }
        ready.addOnCameraIdleListener {
            val current = request ?: return@addOnCameraIdleListener
            reportOrigin(true)
            if (!current.interactive) return@addOnCameraIdleListener
            val position = ready.cameraPosition
            current.onCameraIdle(position.bearing, position.zoom)
        }
        ready.addOnCameraMoveStartedListener { reason ->
            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                request?.takeIf { it.interactive }?.onUserGesture?.invoke()
            }
        }
        ready.addOnCameraMoveListener { reportOrigin(false) }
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
                restyleBaseMap(style, expectedDark)
                ensureLanduse(style, expectedDark)
                ensureBuildings(style, expectedDark)
                ensurePoi(style, expectedDark)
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

    private var lastOriginReport = 0L

    private fun reportOrigin(force: Boolean) {
        val current = request ?: return
        val callback = current.onOriginPosition ?: return
        val origin = current.origin ?: return
        val projection = map?.projection ?: return
        val width = mapView.width
        val height = mapView.height
        if (width <= 0 || height <= 0) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastOriginReport < 50L) return
        lastOriginReport = now
        val point = projection.toScreenLocation(wgs84LatLng(origin))
        callback((point.x / width).coerceIn(-0.5f, 1.5f), (point.y / height).coerceIn(-0.5f, 1.5f))
    }

    private fun configureGestures(ready: MapLibreMap, interactive: Boolean) {
        ready.uiSettings.setAllGesturesEnabled(interactive)
        ready.uiSettings.setRotateGesturesEnabled(interactive)
        ready.uiSettings.setTiltGesturesEnabled(interactive)
        ready.uiSettings.setZoomGesturesEnabled(interactive)
        ready.uiSettings.setDoubleTapGesturesEnabled(interactive)
    }

    private fun applyCamera(ready: MapLibreMap, value: ProjectionMapRequest) {
        val width = mapView.width
        val height = mapView.height
        val key = listOf(
            value.resetKey, value.interactive, value.route.hashCode(), value.origin, value.destination?.id,
            value.cameraAction, value.cameraActionId, value.headingMode, value.headingDegrees,
            width, height, value.targetScreenX, value.targetScreenY, value.cameraPaused,
        ).joinToString("|")
        if (key == cameraKey) return
        cameraKey = key
        if (value.cameraPaused) { reportOrigin(true); return }
        val anchorX = value.targetScreenX.coerceIn(0.05f, 0.95f)
        val anchorY = value.targetScreenY.coerceIn(0.05f, 0.95f)
        // MapLibre centers the camera target inside the padded content area. Padding the
        // opposite side moves the current position toward the requested viewport anchor.
        val anchorPadding = intArrayOf(
            ((anchorX - 0.5f).coerceAtLeast(0f) * 2f * width).roundToInt(),
            ((anchorY - 0.5f).coerceAtLeast(0f) * 2f * height).roundToInt(),
            ((0.5f - anchorX).coerceAtLeast(0f) * 2f * width).roundToInt(),
            ((0.5f - anchorY).coerceAtLeast(0f) * 2f * height).roundToInt(),
        )
        val route = value.route.map(::wgs84LatLng)
        val origin = value.origin?.let(::wgs84LatLng)
        val destination = value.destination?.let { wgs84LatLng(it.point) }
        if (route.size > 1) {
            val overview = value.cameraAction == ProjectionMapCameraAction.Overview ||
                (!value.interactive && value.cameraAction != ProjectionMapCameraAction.Follow)
            if (!overview) {
                ready.setPadding(anchorPadding[0], anchorPadding[1], anchorPadding[2], anchorPadding[3])
                val routeHeading = bearing(value.route.first(), value.route[1])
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
            ready.setPadding(0, 0, 0, 0)
            val padding = if (value.interactive) {
                val hud = ProjectionHudLayout(width.toFloat(), height.toFloat(), dp(48).toFloat())
                intArrayOf(hud.overviewArea.left.roundToInt(), hud.overviewArea.top.roundToInt(),
                    (width - hud.overviewArea.right).roundToInt(), (height - hud.overviewArea.bottom).roundToInt())
            } else intArrayOf(dp(30), dp(64), dp(30), dp(72))
            val fitted = ready.getCameraForLatLngBounds(bounds, padding, 0.0, 0.0)
            val previewTilt = if (value.interactive) 0.0 else 48.0
            val position = if (fitted != null) {
                CameraPosition.Builder().target(fitted.target).zoom(fitted.zoom).tilt(previewTilt).bearing(0.0).build()
            } else {
                CameraPosition.Builder().target(origin ?: route.first()).zoom(max(value.zoom - 2.0, 12.0)).tilt(previewTilt).bearing(0.0).build()
            }
            ready.moveCamera(CameraUpdateFactory.newCameraPosition(position))
            return
        }
        val target = origin ?: destination ?: return
        val overview = value.interactive && value.cameraAction == ProjectionMapCameraAction.Overview
        val heading = when (value.headingMode) {
            ProjectionMapHeadingMode.North -> 0.0
            ProjectionMapHeadingMode.Phone -> value.headingDegrees ?: 0.0
            ProjectionMapHeadingMode.Route -> value.headingDegrees ?: 0.0
        }
        ready.setPadding(anchorPadding[0], anchorPadding[1], anchorPadding[2], anchorPadding[3])
        val position = CameraPosition.Builder()
            .target(target)
            .zoom(if (overview) value.zoom - 4.0 else value.zoom)
            .tilt(when { overview -> 0.0; value.interactive -> 58.0; else -> 38.0 })
            .bearing(if (value.interactive && !overview) heading else 0.0)
            .build()
        ready.moveCamera(CameraUpdateFactory.newCameraPosition(position))
    }

    private fun localizedNameExpression(): Expression = Expression.coalesce(
        Expression.get("name:zh-Hans"),
        Expression.get("name:zh"),
        Expression.get("name:zh-Hant"),
        Expression.get("name:nonlatin"),
        Expression.get("name"),
        Expression.get("name_en"),
        Expression.get("name:en"),
        Expression.get("name:latin"),
    )

    /** OpenFreeMap's default styles prefer Latin names; this map is presented in Chinese. */
    private fun localizeBaseLabels(style: Style) {
        val textField = localizedNameExpression()
        style.layers.filterIsInstance<SymbolLayer>()
            .filterNot { it.id.contains("shield") }
            .forEach { it.setProperties(PropertyFactory.textField(textField)) }
    }

    /** Fiord is a blue-grey basemap; deepen it into a saturated night palette with legible roads. */
    private fun restyleBaseMap(style: Style, dark: Boolean) {
        (style.getLayer("park_outline") as? LineLayer)?.setProperties(PropertyFactory.lineOpacity(0f))
        if (!dark) return
        (style.getLayer("background") as? BackgroundLayer)?.setProperties(
            PropertyFactory.backgroundColor("#05101E"),
        )
        (style.getLayer("water") as? FillLayer)?.setProperties(
            PropertyFactory.fillColor("#0A2A45"),
        )
        (style.getLayer("waterway") as? LineLayer)?.setProperties(
            PropertyFactory.lineColor("#11405F"),
        )
        (style.getLayer("landuse_residential") as? FillLayer)?.setProperties(
            PropertyFactory.fillColor("#0E2036"),
            PropertyFactory.fillOpacity(0.85f),
        )
        (style.getLayer("landcover_wood") as? FillLayer)?.setProperties(
            PropertyFactory.fillColor("#0A202E"),
            PropertyFactory.fillOpacity(0.85f),
        )
        (style.getLayer("park") as? FillLayer)?.setProperties(
            PropertyFactory.fillColor("#0C2B2C"),
            PropertyFactory.fillOpacity(0.72f),
        )
        (style.getLayer("building") as? FillLayer)?.setProperties(
            PropertyFactory.fillColor("#1F3A57"),
            PropertyFactory.fillOutlineColor("#2E547C"),
        )
        (style.getLayer("aeroway-area") as? FillLayer)?.setProperties(
            PropertyFactory.fillColor("#1B3552"),
        )
        val lineColors = mapOf(
            "aeroway-taxiway" to "#25405F",
            "aeroway-runway-casing" to "#182C43",
            "aeroway-runway" to "#2D4C70",
            "road_area_pier" to "#233B56",
            "road_pier" to "#233B56",
            "highway_path" to "#2A4565",
            "highway_minor" to "#3A5A7E",
            "highway_major_casing" to "#0D2036",
            "highway_major_inner" to "#4C78A8",
            "highway_major_subtle" to "#2B4968",
            "highway_motorway_casing" to "#0F2540",
            "highway_motorway_inner" to "#5E93C8",
            "highway_motorway_subtle" to "#355C86",
            "tunnel_motorway_casing" to "#0F2540",
            "tunnel_motorway_inner" to "#3A6188",
            "railway" to "#223A55",
            "railway_dashline" to "#0C2034",
            "railway_service" to "#1C324B",
            "railway_service_dashline" to "#0C2034",
            "railway_transit" to "#223A55",
            "railway_transit_dashline" to "#0C2034",
        )
        lineColors.forEach { (id, color) ->
            (style.getLayer(id) as? LineLayer)?.setProperties(PropertyFactory.lineColor(color))
        }
        val labels = listOf(
            Triple("water_name", "#86B3DE", 11.5f),
            Triple("highway_name_other", "#C9DCF0", 12.5f),
            Triple("highway_name_motorway", "#E4F0FD", 13.5f),
            Triple("highway_ref", "#E8F2FF", 11.5f),
            Triple("place_other", "#9DB8D4", 12f),
            Triple("place_suburb", "#CBDDF0", 13f),
            Triple("place_village", "#C2D6EA", 13f),
            Triple("place_town", "#C2D6EA", 13.5f),
            Triple("place_city", "#D3E3F5", 15f),
            Triple("place_city_large", "#E1EEFA", 17f),
            Triple("place_state", "#B6CCE2", 12f),
            Triple("place_country_other", "#C2D6EA", 13f),
            Triple("place_country_minor", "#C2D6EA", 13f),
            Triple("place_country_major", "#D3E3F5", 14f),
        )
        labels.forEach { (id, color, size) ->
            (style.getLayer(id) as? SymbolLayer)?.setProperties(
                PropertyFactory.textColor(color),
                PropertyFactory.textSize(size),
                PropertyFactory.textOpacity(0.96f),
                PropertyFactory.textHaloColor("#050D19"),
                PropertyFactory.textHaloWidth(1.8f),
                PropertyFactory.textHaloBlur(0.4f),
            )
        }
    }

    /** Commercial, residential and green blocks add depth that the flat fiord palette lacks. */
    private fun ensureLanduse(style: Style, dark: Boolean) {
        if (!dark || style.getLayer(LAYER_LANDUSE) != null) return
        val color = Expression.match(
            Expression.get("class"),
            Expression.literal("commercial"), Expression.literal("#18324F"),
            Expression.literal("retail"), Expression.literal("#1B2E4A"),
            Expression.literal("industrial"), Expression.literal("#13273D"),
            Expression.literal("residential"), Expression.literal("#0F2237"),
            Expression.literal("school"), Expression.literal("#14313E"),
            Expression.literal("university"), Expression.literal("#14313E"),
            Expression.literal("hospital"), Expression.literal("#1B2B43"),
            Expression.literal("park"), Expression.literal("#0D2B2E"),
            Expression.literal("pitch"), Expression.literal("#0E2D2C"),
            Expression.literal("stadium"), Expression.literal("#0E2D2C"),
            Expression.literal("cemetery"), Expression.literal("#0F252C"),
            Expression.literal("railway"), Expression.literal("#122134"),
            Expression.literal("construction"), Expression.literal("#14273D"),
            Expression.literal("military"), Expression.literal("#13202F"),
            Expression.literal("rgba(0,0,0,0)"),
        )
        val layer = FillLayer(LAYER_LANDUSE, "openmaptiles")
            .withSourceLayer("landuse")
            .withProperties(
                PropertyFactory.fillColor(color),
                PropertyFactory.fillOpacity(0.9f),
            )
        val anchor = style.getLayer("waterway")?.id
        if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
    }

    private fun ensureBuildings(style: Style, dark: Boolean) {
        if (style.getLayer("building-3d") != null || style.getLayer("projection-3d-buildings") != null) return
        val height = Expression.product(
            Expression.max(
                Expression.coalesce(Expression.get("render_height"), Expression.literal(15f)),
                Expression.literal(15f),
            ),
            Expression.literal(1.2f),
        )
        val base = Expression.coalesce(
            Expression.get("render_min_height"),
            Expression.literal(0f),
        )
        val layer = FillExtrusionLayer("projection-3d-buildings", "openmaptiles")
            .withSourceLayer("building")
            .withProperties(
                PropertyFactory.fillExtrusionHeight(height),
                PropertyFactory.fillExtrusionBase(base),
                PropertyFactory.fillExtrusionColor(if (dark) "#2E547C" else "#D8D0C1"),
                PropertyFactory.fillExtrusionOpacity(1f),
                PropertyFactory.fillExtrusionVerticalGradient(true),
            )
        val firstSymbol = style.layers.firstOrNull { it is SymbolLayer }?.id
        if (firstSymbol != null) style.addLayerBelow(layer, firstSymbol) else style.addLayer(layer)
    }

    /** Colored POI badges with localized labels, registered at runtime against the OpenMapTiles poi layer. */
    private fun ensurePoi(style: Style, dark: Boolean) {
        if (!dark || style.getLayer(LAYER_POI) != null) return
        val zh = resources.configuration.locales[0].language.startsWith("zh")
        val icons = mapOf(
            ICON_POI_FOOD to poiIconBitmap(if (zh) "餐" else "F", "#FF8A3D"),
            ICON_POI_SHOP to poiIconBitmap(if (zh) "购" else "S", "#F472B6"),
            ICON_POI_TRANSPORT to poiIconBitmap(if (zh) "车" else "P", "#38BDF8"),
            ICON_POI_LODGING to poiIconBitmap(if (zh) "宿" else "H", "#A78BFA"),
            ICON_POI_MEDICAL to poiIconBitmap(if (zh) "医" else "M", "#F43F5E"),
            ICON_POI_EDUCATION to poiIconBitmap(if (zh) "学" else "E", "#22C55E"),
            ICON_POI_ATTRACTION to poiIconBitmap(if (zh) "景" else "A", "#10B981"),
            ICON_POI_SERVICE to poiIconBitmap(if (zh) "服" else "S", "#94A3B8"),
        )
        icons.forEach { (id, bitmap) -> style.addImage(id, bitmap) }
        val icon = Expression.match(
            Expression.get("class"),
            Expression.literal("restaurant"), Expression.literal(ICON_POI_FOOD),
            Expression.literal("fast_food"), Expression.literal(ICON_POI_FOOD),
            Expression.literal("cafe"), Expression.literal(ICON_POI_FOOD),
            Expression.literal("bar"), Expression.literal(ICON_POI_FOOD),
            Expression.literal("pub"), Expression.literal(ICON_POI_FOOD),
            Expression.literal("ice_cream"), Expression.literal(ICON_POI_FOOD),
            Expression.literal("shop"), Expression.literal(ICON_POI_SHOP),
            Expression.literal("grocery"), Expression.literal(ICON_POI_SHOP),
            Expression.literal("supermarket"), Expression.literal(ICON_POI_SHOP),
            Expression.literal("bakery"), Expression.literal(ICON_POI_SHOP),
            Expression.literal("clothes"), Expression.literal(ICON_POI_SHOP),
            Expression.literal("railway"), Expression.literal(ICON_POI_TRANSPORT),
            Expression.literal("subway"), Expression.literal(ICON_POI_TRANSPORT),
            Expression.literal("bus"), Expression.literal(ICON_POI_TRANSPORT),
            Expression.literal("tram"), Expression.literal(ICON_POI_TRANSPORT),
            Expression.literal("ferry"), Expression.literal(ICON_POI_TRANSPORT),
            Expression.literal("airport"), Expression.literal(ICON_POI_TRANSPORT),
            Expression.literal("parking"), Expression.literal(ICON_POI_TRANSPORT),
            Expression.literal("fuel"), Expression.literal(ICON_POI_TRANSPORT),
            Expression.literal("charging_station"), Expression.literal(ICON_POI_TRANSPORT),
            Expression.literal("lodging"), Expression.literal(ICON_POI_LODGING),
            Expression.literal("hotel"), Expression.literal(ICON_POI_LODGING),
            Expression.literal("hospital"), Expression.literal(ICON_POI_MEDICAL),
            Expression.literal("pharmacy"), Expression.literal(ICON_POI_MEDICAL),
            Expression.literal("doctors"), Expression.literal(ICON_POI_MEDICAL),
            Expression.literal("school"), Expression.literal(ICON_POI_EDUCATION),
            Expression.literal("college"), Expression.literal(ICON_POI_EDUCATION),
            Expression.literal("university"), Expression.literal(ICON_POI_EDUCATION),
            Expression.literal("library"), Expression.literal(ICON_POI_EDUCATION),
            Expression.literal("kindergarten"), Expression.literal(ICON_POI_EDUCATION),
            Expression.literal("park"), Expression.literal(ICON_POI_ATTRACTION),
            Expression.literal("garden"), Expression.literal(ICON_POI_ATTRACTION),
            Expression.literal("museum"), Expression.literal(ICON_POI_ATTRACTION),
            Expression.literal("theatre"), Expression.literal(ICON_POI_ATTRACTION),
            Expression.literal("cinema"), Expression.literal(ICON_POI_ATTRACTION),
            Expression.literal("stadium"), Expression.literal(ICON_POI_ATTRACTION),
            Expression.literal("attraction"), Expression.literal(ICON_POI_ATTRACTION),
            Expression.literal("monument"), Expression.literal(ICON_POI_ATTRACTION),
            Expression.literal("place_of_worship"), Expression.literal(ICON_POI_ATTRACTION),
            Expression.literal(ICON_POI_SERVICE),
        )
        val layer = SymbolLayer(LAYER_POI, "openmaptiles")
            .withSourceLayer("poi")
            .withFilter(
                Expression.all(
                    Expression.has("name"),
                    Expression.has("class"),
                    Expression.lte(
                        Expression.coalesce(Expression.get("rank"), Expression.literal(99)),
                        Expression.literal(15),
                    ),
                )
            )
            .withProperties(
                PropertyFactory.iconImage(icon),
                PropertyFactory.iconSize(0.42f),
                PropertyFactory.iconAllowOverlap(false),
                PropertyFactory.iconIgnorePlacement(false),
                PropertyFactory.iconPadding(3f),
                PropertyFactory.textField(localizedNameExpression()),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textSize(11.5f),
                PropertyFactory.textColor("#E8F1FA"),
                PropertyFactory.textHaloColor("#07111F"),
                PropertyFactory.textHaloWidth(1.8f),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, 1.15f)),
                PropertyFactory.textMaxWidth(7.5f),
                PropertyFactory.textPadding(3f),
                PropertyFactory.textAllowOverlap(false),
                PropertyFactory.symbolSortKey(Expression.get("rank")),
            )
        layer.setMinZoom(15f)
        val firstSymbol = style.layers.firstOrNull { it is SymbolLayer }?.id
        if (firstSymbol != null) style.addLayerBelow(layer, firstSymbol) else style.addLayer(layer)
    }

    private fun ensureOverlayLayers(style: Style, dark: Boolean) {
        if (style.getSource(SOURCE_ROUTE) != null) return
        style.addSource(GeoJsonSource(SOURCE_ROUTE, emptyCollection()))
        style.addSource(GeoJsonSource(SOURCE_ORIGIN, emptyCollection()))
        style.addSource(GeoJsonSource(SOURCE_DESTINATION, emptyCollection()))
        style.addSource(GeoJsonSource(SOURCE_PLACES, emptyCollection()))
        style.addSource(GeoJsonSource(SOURCE_PLACES_LABEL, emptyCollection()))
        style.addSource(GeoJsonSource(SOURCE_TRAFFIC, emptyCollection()))
        style.addImage(ROUTE_ARROW_IMAGE, routeArrowBitmap())
        style.addImage(ORIGIN_ARROW_IMAGE, originArrowBitmap())
        val routeColor = if (dark) "#2B8CFF" else "#176BFF"
        val casingColor = if (dark) "#E6F2FF" else "#FFFFFF"
        val highlightColor = if (dark) "#8FCBFF" else "#8EC5FF"
        val haloColor = if (dark) "#07111F" else "#FFFFFF"
        for ((index, color) in TRAFFIC_COLORS.withIndex()) {
            val status = index + 2
            val layer = LineLayer(TRAFFIC_LAYER_PREFIX + status, SOURCE_TRAFFIC).withFilter(
                Expression.eq(Expression.get("status"), Expression.literal(status.toString()))
            ).withProperties(
                PropertyFactory.lineColor(color),
                PropertyFactory.lineWidth(6f),
                PropertyFactory.lineOpacity(0.95f),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            )
            style.addLayer(layer)
        }
        style.addLayer(
            LineLayer(LAYER_ROUTE_GLOW, SOURCE_ROUTE).withProperties(
                PropertyFactory.lineColor(routeColor),
                PropertyFactory.lineWidth(32f),
                PropertyFactory.lineOpacity(0.32f),
                PropertyFactory.lineBlur(14f),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            )
        )
        style.addLayer(
            LineLayer(LAYER_ROUTE_CASING, SOURCE_ROUTE).withProperties(
                PropertyFactory.lineColor(casingColor),
                PropertyFactory.lineWidth(17f),
                PropertyFactory.lineOpacity(0.98f),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            )
        )
        style.addLayer(
            LineLayer(LAYER_ROUTE, SOURCE_ROUTE).withProperties(
                PropertyFactory.lineColor(routeColor),
                PropertyFactory.lineWidth(13f),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            )
        )
        style.addLayer(
            LineLayer(LAYER_ROUTE_HIGHLIGHT, SOURCE_ROUTE).withProperties(
                PropertyFactory.lineColor(highlightColor),
                PropertyFactory.lineWidth(3.4f),
                PropertyFactory.lineOpacity(0.92f),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round"),
            )
        )
        style.addLayer(
            SymbolLayer(LAYER_ROUTE_ARROWS, SOURCE_ROUTE).withProperties(
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                PropertyFactory.symbolSpacing(76f),
                PropertyFactory.iconImage(ROUTE_ARROW_IMAGE),
                PropertyFactory.iconSize(0.78f),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                PropertyFactory.iconKeepUpright(false),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            )
        )
        style.addLayer(
            CircleLayer(LAYER_PLACES, SOURCE_PLACES).withProperties(
                PropertyFactory.circleRadius(4.6f),
                PropertyFactory.circleColor("#FFB74D"),
                PropertyFactory.circleStrokeColor(haloColor),
                PropertyFactory.circleStrokeWidth(1.6f),
            )
        )
        style.addLayer(
            CircleLayer(LAYER_ORIGIN_GLOW, SOURCE_ORIGIN).withProperties(
                PropertyFactory.circleRadius(28f),
                PropertyFactory.circleColor(routeColor),
                PropertyFactory.circleOpacity(0.22f),
                PropertyFactory.circleBlur(0.8f),
            )
        )
        style.addLayer(
            CircleLayer(LAYER_DESTINATION, SOURCE_DESTINATION).withProperties(
                PropertyFactory.circleRadius(8.6f),
                PropertyFactory.circleColor("#FF4D4F"),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(3f),
            )
        )
        style.addLayer(
            SymbolLayer(LAYER_ORIGIN_ARROW, SOURCE_ORIGIN).withProperties(
                PropertyFactory.iconImage(ORIGIN_ARROW_IMAGE),
                PropertyFactory.iconSize(0.78f),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            )
        )
        style.addLayer(symbolLayer(LAYER_PLACES_LABEL, SOURCE_PLACES_LABEL, "#DCE8F7", haloColor, 10.5f, allowOverlap = false, sortByRank = true))
    }

    /** A thick white chevron repeated along the route to show the driving direction. */
    private fun routeArrowBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val path = Path().apply {
            moveTo(28f, 66f)
            lineTo(48f, 38f)
            lineTo(68f, 66f)
        }
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 0, 0, 0)
            style = Paint.Style.STROKE
            strokeWidth = 19f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, shadow)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 12f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, paint)
        return bitmap
    }

    /** Blue vehicle arrow with a white outline and soft shadow for the route origin. */
    private fun originArrowBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val path = Path().apply {
            moveTo(96f, 16f)
            lineTo(156f, 166f)
            lineTo(96f, 134f)
            lineTo(36f, 166f)
            close()
        }
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 0, 0, 0)
            maskFilter = BlurMaskFilter(10f, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.save()
        canvas.translate(0f, 7f)
        canvas.drawPath(path, shadow)
        canvas.restore()
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 22f
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, outline)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2B8CFF")
        }
        canvas.drawPath(path, fill)
        return bitmap
    }

    /** Rounded square badge with a white border and a localized category glyph. */
    private fun poiIconBitmap(glyph: String, color: String): Bitmap {
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val rect = RectF(8f, 8f, 120f, 120f)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.parseColor(color)
        }
        canvas.drawRoundRect(rect, 32f, 32f, fill)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 7f
            this.color = Color.WHITE
        }
        canvas.drawRoundRect(rect, 32f, 32f, border)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = 72f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val baseline = 64f - (text.descent() + text.ascent()) / 2f
        canvas.drawText(glyph, 64f, baseline, text)
        return bitmap
    }

    private fun symbolLayer(id: String, source: String, labelColor: String, haloColor: String, size: Float, allowOverlap: Boolean, sortByRank: Boolean = false): SymbolLayer {
        val layer = SymbolLayer(id, source).withProperties(
            PropertyFactory.textField(Expression.get("name")),
            PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
            PropertyFactory.textSize(size),
            PropertyFactory.textColor(labelColor),
            PropertyFactory.textHaloColor(haloColor),
            PropertyFactory.textHaloWidth(1.8f),
            PropertyFactory.textAllowOverlap(allowOverlap),
            PropertyFactory.textPadding(6f),
            PropertyFactory.textMaxWidth(7f),
            PropertyFactory.textOffset(arrayOf(0f, 1.15f)),
        )
        if (sortByRank) layer.setProperties(PropertyFactory.symbolSortKey(Expression.get("rank")))
        return layer
    }

    private fun updateOverlays(style: Style, value: ProjectionMapRequest) {
        val arrowHeading = if (value.route.size > 1) bearing(value.route.first(), value.route[1]) else value.headingDegrees ?: 0.0
        style.getLayerAs<SymbolLayer>(LAYER_ORIGIN_ARROW)?.setProperties(
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconRotate(arrowHeading.toFloat()),
            PropertyFactory.iconSize(if (value.cameraAction == ProjectionMapCameraAction.Overview) 0.48f else 0.78f),
        )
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
        private const val DARK_STYLE = "https://tiles.openfreemap.org/styles/fiord"
        private const val SOURCE_ROUTE = "pn-route"
        private const val SOURCE_ORIGIN = "pn-origin"
        private const val SOURCE_DESTINATION = "pn-destination"
        private const val SOURCE_PLACES = "pn-places"
        private const val SOURCE_PLACES_LABEL = "pn-places-label"
        private const val SOURCE_TRAFFIC = "pn-traffic"
        private const val TRAFFIC_LAYER_PREFIX = "pn-traffic-"
        private val TRAFFIC_COLORS = arrayOf("#FACC15", "#EF4444", "#991B1B")
        private const val LAYER_ROUTE_GLOW = "pn-route-glow"
        private const val LAYER_ROUTE_CASING = "pn-route-casing"
        private const val LAYER_ROUTE = "pn-route-line"
        private const val LAYER_ROUTE_HIGHLIGHT = "pn-route-highlight"
        private const val LAYER_ROUTE_ARROWS = "pn-route-arrows"
        private const val ROUTE_ARROW_IMAGE = "pn-route-arrow"
        private const val LAYER_ORIGIN_GLOW = "pn-origin-glow"
        private const val LAYER_ORIGIN_ARROW = "pn-origin-arrow"
        private const val ORIGIN_ARROW_IMAGE = "pn-origin-arrow-image"
        private const val LAYER_DESTINATION = "pn-destination-circle"
        private const val LAYER_PLACES = "pn-places-circle"
        private const val LAYER_PLACES_LABEL = "pn-places-label"
        private const val LAYER_LANDUSE = "projection-landuse"
        private const val LAYER_POI = "projection-poi"
        private const val ICON_POI_FOOD = "pn-poi-food"
        private const val ICON_POI_SHOP = "pn-poi-shop"
        private const val ICON_POI_TRANSPORT = "pn-poi-transport"
        private const val ICON_POI_LODGING = "pn-poi-lodging"
        private const val ICON_POI_MEDICAL = "pn-poi-medical"
        private const val ICON_POI_EDUCATION = "pn-poi-education"
        private const val ICON_POI_ATTRACTION = "pn-poi-attraction"
        private const val ICON_POI_SERVICE = "pn-poi-service"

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
