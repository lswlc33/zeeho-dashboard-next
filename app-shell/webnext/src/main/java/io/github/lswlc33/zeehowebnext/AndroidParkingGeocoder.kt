package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Android's installed geocoder only; never a public HTTP search or a changed map provider. */
internal suspend fun parkingSystemAddress(context: Context, latitude: Double, longitude: Double,
    isCurrent: () -> Boolean): String? {
    currentCoroutineContext().ensureActive()
    if (!isCurrent() || !Geocoder.isPresent() || !latitude.isFinite() || !longitude.isFinite() ||
        latitude !in -85.05112878..85.05112878 || longitude !in -180.0..180.0 ||
        latitude == 0.0 && longitude == 0.0) return null
    // Car/map points are GCJ-02; Android Geocoder requires WGS-84.
    val (wgsLongitude, wgsLatitude) = historyMapWgs(longitude, latitude)
    val result = try {
        val geocoder = Geocoder(context.applicationContext, Locale.getDefault())
        withTimeoutOrNull(8_000L) {
            if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine<String?> { continuation ->
                val completed = AtomicBoolean(false)
                fun finish(value: String?) {
                    if (completed.compareAndSet(false, true) && continuation.isActive)
                        continuation.resume(value.takeIf { isCurrent() })
                }
                continuation.invokeOnCancellation { completed.set(true) }
                if (!continuation.isActive || !isCurrent()) finish(null)
                else try {
                    geocoder.getFromLocation(wgsLatitude, wgsLongitude, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) { finish(parkingAddressLine(addresses)) }
                        override fun onError(errorMessage: String?) { finish(null) }
                    })
                } catch (_: Exception) { finish(null) }
            } else runInterruptible(Dispatchers.IO) {
                // Older platform calls cannot retract a binder request already sent. Ignore its late result.
                if (!isCurrent()) null else {
                    @Suppress("DEPRECATION")
                    val addresses = geocoder.getFromLocation(wgsLatitude, wgsLongitude, 1)
                    parkingAddressLine(addresses.orEmpty()).takeIf { isCurrent() }
                }
            }
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }
    currentCoroutineContext().ensureActive()
    return result.takeIf { isCurrent() }
}

private fun parkingAddressLine(addresses: List<Address>): String? = addresses.firstOrNull()?.let { address ->
    (0..address.maxAddressLineIndex).mapNotNull { address.getAddressLine(it)?.trim()?.takeIf(String::isNotEmpty) }
        .distinct().joinToString(" ").trim().takeIf(String::isNotEmpty)?.take(512)
}
