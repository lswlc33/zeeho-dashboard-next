package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehocoui.navigation.CouiRoute as SharedCouiRoute
import io.github.lswlc33.zeehocoui.navigation.backCouiRoute
import io.github.lswlc33.zeehocoui.navigation.openCouiRoute
import io.github.lswlc33.zeehocoui.navigation.parseCouiRoute

/** Android string routes keep their wire format; all parsing and stack behavior is shared. */
internal object CouiRoutePolicy {
    fun rideDay(date: String): String = SharedCouiRoute.RideDay(date).path
    fun rideTrip(date: String, key: String): String = SharedCouiRoute.RideTrip(date, key).path

    fun rideDayArgs(route: String): String? = (parseCouiRoute(route) as? SharedCouiRoute.RideDay)?.date

    fun rideTripArgs(route: String): Pair<String, String>? =
        (parseCouiRoute(route) as? SharedCouiRoute.RideTrip)?.let { it.date to it.key }

    fun soundApply(audioId: String, slotCode: Int? = null): String {
        if (!audioId.matches(Regex("[0-9]{1,30}"))) return SharedCouiRoute.SoundApplyLocal.path
        return SharedCouiRoute.SoundApply(audioId, slotCode?.takeIf { it in 1..4 }).path
    }

    fun soundApplyArgs(route: String): String? = (parseCouiRoute(route) as? SharedCouiRoute.SoundApply)?.audioId
    fun soundApplySlot(route: String): Int? = (parseCouiRoute(route) as? SharedCouiRoute.SoundApply)?.slotCode

    fun open(history: List<String>, route: String): List<String> =
        openCouiRoute(history.map(::parseCouiRoute), parseCouiRoute(route)).map { it.path }

    fun back(history: List<String>): List<String> = backCouiRoute(history.map(::parseCouiRoute)).map { it.path }
}
