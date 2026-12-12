package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.number
import kotlinx.coroutines.CancellationException
import io.github.lswlc33.zeehocoui.data.text
import kotlinx.serialization.json.JsonObject
import kotlin.math.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jetbrains.compose.resources.stringResource

/** One reported vehicle position for the Home preview and its detail page. */
internal data class ParkingPosition(
    val latitude: Double, val longitude: Double, val address: String,
    val reportedAt: String?, val altitudeMeters: Double?,
)

/** Privacy is checked before inspecting any coordinate, address or timestamp. */
internal fun parkingPositionForDisplay(visible: Boolean, home: JsonObject?): ParkingPosition? {
    if (!visible || home == null) return null
    val location = home["location"] as? JsonObject ?: home
    val lat = location.number("latitude", "lat") ?: return null
    val lon = location.number("longitude", "lon", "lng") ?: return null
    if (lat !in -85.05112878..85.05112878 || lon !in -180.0..180.0 || lat == 0.0 && lon == 0.0) return null
    val time = location.text("locationTime", "time", "gpsTime").ifBlank { home.text("locationTime", "gpsTime") }
        .trim().take(80).takeIf { it.isNotBlank() }
    return ParkingPosition(lat, lon, parkingReportedAddress(home), time, location.number("altitude"))
}

internal fun parkingReportedAddress(home: JsonObject): String = home.text("address").ifBlank {
    (home["location"] as? JsonObject)?.text("address", "locationAddress", "addressName").orEmpty()
}.trim().take(512)

internal fun parkingCoordinate(value: Double): String = (round(value * 100_000.0) / 100_000.0).toString()

internal data class ParkingSessionState(val display: Boolean, val requestsActive: Boolean)

internal fun parkingSessionPolicy(mapVisible: Boolean, identityCurrent: Boolean, windowFocused: Boolean): ParkingSessionState {
    val display = mapVisible && identityCurrent
    return ParkingSessionState(display = display, requestsActive = display && windowFocused)
}

/** Resolve only an explicitly visible position; late replies cannot cross identity or position changes. */
@Composable
internal fun rememberParkingAddress(
    state: AppState,
    position: ParkingPosition?,
    host: HistoryHostPort?,
    visibleSession: Boolean = true,
    requestsActive: Boolean? = null,
): String {
    val window = LocalWindowInfo.current
    val identity = state.historyIdentity()
    val session = parkingSessionPolicy(visibleSession && state.mapVisible, identity != null, requestsActive ?: window.isWindowFocused)
    val displayActive = session.display
    val requestActive = session.requestsActive
    val currentRequest = rememberUpdatedState(requestActive)
    val latitude = position?.latitude; val longitude = position?.longitude; val reportedAddress = position?.address
    var address by remember(identity, displayActive, latitude, longitude, reportedAddress, host) { mutableStateOf("") }
    val current = rememberUpdatedState(state)
    // Focus gates request work, but returning to the foreground retries the same identity/coordinates.
    LaunchedEffect(identity, displayActive, latitude, longitude, reportedAddress, host) {
        snapshotFlow { currentRequest.value }.distinctUntilChanged().collectLatest { activeRequest ->
            if (!activeRequest || identity == null || position == null || host == null) return@collectLatest
            val result = try { host.address(identity, position.latitude, position.longitude) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            val latest = current.value
            val raw = latest.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
            val latestPosition = parkingPositionForDisplay(latest.mapVisible, raw)
            if (currentRequest.value && latest.mapVisible && latest.matchesHistory(identity) && latestPosition != null &&
                latestPosition.latitude == latitude && latestPosition.longitude == longitude && latestPosition.address == reportedAddress) {
                address = result.orEmpty().take(512)
            }
        }
    }
    return if (displayActive) parkingDisplayAddress(address, position?.address.orEmpty()) else ""
}

internal fun parkingDisplayAddress(resolved: String, reported: String): String = resolved.trim().ifBlank { reported.trim() }.take(512)

/** Device fixes use the same GCJ-02 map coordinates as the car before computing their separation. */
internal fun parkingDistanceMeters(a: HistoryMapPoint, b: HistoryMapPoint): Double {
    val dLat = (b.latitude - a.latitude) * PI / 180.0
    val dLon = (b.longitude - a.longitude) * PI / 180.0
    val x = sin(dLat / 2).pow(2) + cos(a.latitude * PI / 180.0) * cos(b.latitude * PI / 180.0) * sin(dLon / 2).pow(2)
    return 6_371_000.0 * 2 * atan2(sqrt(x.coerceIn(0.0, 1.0)), sqrt((1 - x).coerceIn(0.0, 1.0)))
}

@Composable
internal fun rememberParkingPointAddress(
    state: AppState,
    point: HistoryMapPoint?,
    host: HistoryHostPort?,
    visibleSession: Boolean = true,
    requestsActive: Boolean? = null,
): String {
    val window = LocalWindowInfo.current
    val identity = state.historyIdentity()
    val session = parkingSessionPolicy(visibleSession && state.mapVisible, identity != null, requestsActive ?: window.isWindowFocused)
    val displayActive = session.display
    val requestActive = session.requestsActive
    val currentRequest = rememberUpdatedState(requestActive)
    var address by remember(identity, displayActive, point, host) { mutableStateOf("") }
    val latest = rememberUpdatedState(state)
    // Keep the last accepted point address while focus pauses request work; retry on focus return.
    LaunchedEffect(identity, displayActive, point, host) {
        snapshotFlow { currentRequest.value }.distinctUntilChanged().collectLatest { activeRequest ->
            if (!activeRequest || identity == null || point == null || host == null) return@collectLatest
            val result = try { host.address(identity, point.latitude, point.longitude) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (currentRequest.value && latest.value.mapVisible && latest.value.matchesHistory(identity)) address = result.orEmpty().take(512)
        }
    }
    return if (displayActive) address else ""
}

/** Shared settings and the parking layers sheet persist the same observable native map source. */
@Composable
internal fun ParkingMapProviderPreference(onUnavailable: () -> Unit) {
    val host = LocalHistoryHostPort.current
    val provider = host?.mapProvider() ?: "amap"
    val scope = rememberCoroutineScope()
    CouiOverlayLifetime {
        OverlayDropdownPreference(
            items = listOf(stringResource(Res.string.parking_source_amap), stringResource(Res.string.parking_source_amap2)),
            selectedIndex = if (provider == "amap2") 1 else 0,
            title = stringResource(Res.string.parking_map_source),
            onSelectedIndexChange = { index -> scope.launch {
                val saved = try { host?.saveMapProvider(if (index == 1) "amap2" else "amap") == true }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
                if (!saved) onUnavailable()
            } },
        )
    }
}
