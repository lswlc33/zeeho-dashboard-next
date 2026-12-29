package io.github.lswlc33.zeehowebnext

import android.location.Location
import android.location.LocationManager
import androidx.compose.runtime.ComposeProbe

/** Synthetic callbacks only; does not verify a phone receiver or vehicle. */
fun main() {
    ComposeProbe.reset()
    val manager = LocationManager.instance
    val identity = listOf<Any?>("synthetic-owner", "synthetic-vehicle", 1)
    fun render(active: Boolean, owner: List<Any?> = identity): Location? {
        ComposeProbe.begin()
        return rememberCouiGaugeGps(active, owner)
    }
    check(render(false) == null && manager.requests == 0)
    check(render(true) == null && manager.requests == 1)
    val first = manager.listeners.single()
    first.onLocationChanged(Location("gps"))
    check(render(true)?.speed == 12.5f && manager.requests == 1)
    val positionOnly = Location("gps", speedPresent = false)
    first.onLocationChanged(positionOnly)
    check(render(true) === positionOnly && !positionOnly.hasSpeed())
    first.onLocationChanged(Location("network"))
    check(render(true) == null)
    first.onLocationChanged(Location("gps"))
    first.onProviderDisabled("gps")
    check(render(true) == null)
    first.onLocationChanged(Location("gps"))
    check(render(false) == null && manager.listeners.isEmpty() && manager.removals == 1)
    first.onLocationChanged(Location("gps", speed = 25f))
    check(render(false) == null)
    check(render(true) == null && manager.requests == 2)
    val second = manager.listeners.single()
    second.onLocationChanged(Location("gps"))
    check(render(true) != null)
    val newIdentity = identity + 2
    check(render(true,newIdentity) == null && manager.requests == 3 && manager.removals == 2)
    second.onLocationChanged(Location("gps", speed = 30f))
    check(render(true,newIdentity) == null)
    val current = manager.listeners.single()
    current.onLocationChanged(Location("gps", speed = 15f))
    check(render(true,newIdentity)?.speed == 15f)
    ComposeProbe.reset()
    check(manager.listeners.isEmpty() && manager.removals == 3)
    current.onLocationChanged(Location("gps"))
    manager.denied = true
    check(render(true) == null && manager.listeners.isEmpty())
    ComposeProbe.reset()
    manager.denied = false; manager.unavailable = true
    check(render(true) == null && manager.listeners.isEmpty())
    ComposeProbe.reset()
    println("CouiGaugeGpsContract PASS: 16 lifecycle/callback checks (synthetic Android; real GPS unverified)")
}
