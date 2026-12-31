package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.abs

/** Synthetic coordinates/replies only. No real device, account, key or network is used. */
internal suspend fun testParkingAddress() = coroutineScope {
    // Fixed WGS-84 -> GCJ-02 reference vector; tests inverse against independent expected values.
    val gcj = historyMapGcj(116.397128, 39.916527)
    check(abs(gcj.longitude - 116.40337249402477) < 0.000002)
    check(abs(gcj.latitude - 39.91793074924595) < 0.000002)
    val wgs = historyMapWgs(116.40337249402477, 39.91793074924595)
    check(abs(wgs.first - 116.397128) < 0.000002 && abs(wgs.second - 39.916527) < 0.000002)
    for ((lon, lat) in listOf(121.47 to 31.23, 113.26 to 23.13, 104.06 to 30.67, 87.61 to 43.82)) {
        val point = historyMapGcj(lon, lat)
        val restored = historyMapWgs(point.longitude, point.latitude)
        check(abs(lon - restored.first) < 0.000002 && abs(lat - restored.second) < 0.000002)
    }
    check(historyMapWgs(-0.1278, 51.5074) == (-0.1278 to 51.5074))
    check(historyMapGcj(-0.1278, 51.5074) == HistoryMapPoint(51.5074, -0.1278))

    var now = 10_000L
    val resolver = CouiParkingAddressResolver { now }
    var primary = 0; var fallback = 0
    suspend fun resolve(owner: Any = "owner-A", lat: Double = 31.2, current: () -> Boolean = { true }, answer: String? = "system reply"): String? =
        resolver.resolve(owner, lat, 121.4, current, { primary++; null }, { fallback++; answer })
    check(resolve(current = { false }) == null && primary == 0 && fallback == 0)
    check(resolve(lat = Double.NaN) == null && primary == 0 && fallback == 0)
    check(resolve() == "system reply" && primary == 1 && fallback == 1)
    repeat(3) { check(resolve() == "system reply") }
    check(primary == 1 && fallback == 1)
    now += 30 * 60_000L
    check(resolve() == "system reply" && primary == 2 && fallback == 2)
    check(resolve(owner = "owner-B", answer = "other reply") == "other reply" && primary == 3)
    check(resolve(owner = "owner-A", answer = "new reply") == "new reply" && primary == 4)
    check(resolve(lat = 31.3, answer = null) == null)
    val failedCalls = primary
    repeat(3) { check(resolve(lat = 31.3, answer = null) == null) }
    check(primary == failedCalls)
    now += 5 * 60_000L
    check(resolve(lat = 31.3, answer = "recovered") == "recovered" && primary == failedCalls + 1)
    var fallbackUnused = 0
    check(resolver.resolve("owner-A", 31.4, 121.4, { true }, { "amap reply" }, { fallbackUnused++; "wrong" }) == "amap reply")
    check(fallbackUnused == 0)
    check(resolver.resolve("owner-A", 31.5, 121.4, { true }, { error("synthetic provider failure") }, { "fallback" }) == "fallback")
    var active = true
    check(resolver.resolve("owner-A", 31.6, 121.4, { active }, { active=false; "late" }, { fallbackUnused++; "wrong" }) == null)
    check(fallbackUnused == 0)
    active = true
    check(resolver.resolve("owner-A", 31.6, 121.4, { active }, { "fresh" }, { null }) == "fresh")

    val started = CompletableDeferred<Unit>()
    val canceledPrimary = launch {
        resolver.resolve("owner-A", 31.7, 121.4, { true }, { started.complete(Unit); awaitCancellation() }, { fallbackUnused++; "wrong" })
    }
    started.await(); canceledPrimary.cancelAndJoin()
    check(fallbackUnused == 0)
    check(resolver.resolve("owner-A", 31.7, 121.4, { true }, { "after cancellation" }, { null }) == "after cancellation")
    val fallbackStarted = CompletableDeferred<Unit>()
    val canceledFallback = launch {
        resolver.resolve("owner-A", 31.8, 121.4, { true }, { null }, { fallbackStarted.complete(Unit); awaitCancellation() })
    }
    fallbackStarted.await(); canceledFallback.cancelAndJoin()
    check(resolver.resolve("owner-A", 31.8, 121.4, { true }, { "retry" }, { null }) == "retry")
    val shared = CouiParkingAddressResolver { now }
    val gate = CompletableDeferred<Unit>(); val entered = CompletableDeferred<Unit>(); var requests = 0
    val first = async { shared.resolve("owner", 31.2, 121.4, { true }, { requests++; entered.complete(Unit); gate.await(); "once" }, { null }) }
    entered.await()
    val second = async { shared.resolve("owner", 31.2, 121.4, { true }, { requests++; "wrong" }, { null }) }
    yield(); gate.complete(Unit)
    check(first.await() == "once" && second.await() == "once" && requests == 1)
    repeat(21) { shared.resolve("owner", 32.0 + it / 100.0, 121.4, { true }, { "entry" }, { null }) }
    shared.resolve("owner", 31.2, 121.4, { true }, { requests++; "refetched" }, { null })
    check(requests == 2)

    val context = Context()
    val answer = Address(Locale.ROOT).apply { setAddressLine(0, "  system fixture  ") }
    Geocoder.calls = 0; Geocoder.reply = listOf(answer); Geocoder.present = true; Geocoder.completeImmediately = true
    Build.VERSION.SDK_INT = 33
    check(parkingSystemAddress(context, gcj.latitude, gcj.longitude, { false }) == null && Geocoder.calls == 0)
    Geocoder.present = false
    check(parkingSystemAddress(context, gcj.latitude, gcj.longitude, { true }) == null && Geocoder.calls == 0)
    Geocoder.present = true
    check(parkingSystemAddress(context, gcj.latitude, gcj.longitude, { true }) == "system fixture")
    check(abs(Geocoder.latitude - 39.916527) < 0.000002 && abs(Geocoder.longitude - 116.397128) < 0.000002)
    Build.VERSION.SDK_INT = 29
    check(parkingSystemAddress(context, gcj.latitude, gcj.longitude, { true }) == "system fixture")
    check(abs(Geocoder.latitude - 39.916527) < 0.000002 && abs(Geocoder.longitude - 116.397128) < 0.000002)
    Build.VERSION.SDK_INT = 33; Geocoder.completeImmediately = false; Geocoder.listener = null
    var delivered = false
    val late = launch { parkingSystemAddress(context, gcj.latitude, gcj.longitude, { true }); delivered = true }
    withTimeout(1_000) { while (Geocoder.listener == null) yield() }
    val oldListener = Geocoder.listener!!
    late.cancelAndJoin(); oldListener.onGeocode(mutableListOf(answer)); oldListener.onError("synthetic late error")
    check(!delivered)
    Geocoder.listener = null; active = true
    val changedIdentity = async { parkingSystemAddress(context, gcj.latitude, gcj.longitude, { active }) }
    withTimeout(1_000) { while (Geocoder.listener == null) yield() }
    active = false; Geocoder.listener!!.onGeocode(mutableListOf(answer))
    check(changedIdentity.await() == null)
    Geocoder.completeImmediately = true; Geocoder.reply = listOf(Address(Locale.ROOT))
    check(parkingSystemAddress(context, gcj.latitude, gcj.longitude, { true }) == null)
    println("PASS parking address: fixed GCJ/WGS vector, outside-China identity, fallback ordering, owner cache isolation, TTL/LRU, hidden/stale/canceled requests, Android API33/29 and late callbacks (synthetic boundaries)")
}
