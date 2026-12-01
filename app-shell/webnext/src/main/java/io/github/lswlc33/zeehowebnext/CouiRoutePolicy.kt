package io.github.lswlc33.zeehowebnext

/** 根路由固定保留；重复打开已有页面回到该层，系统返回与顶栏返回共用一次弹栈。 */
internal object CouiRoutePolicy {
    fun rideDay(date: String): String = "ride_day/$date"
    fun rideTrip(date: String, key: String): String = "ride_trip/$date/$key"

    fun rideDayArgs(route: String): String? = route.takeIf { it.startsWith("ride_day/") }
        ?.substringAfter('/')?.takeIf { it.isNotBlank() }

    fun rideTripArgs(route: String): Pair<String, String>? {
        val parts = route.split('/', limit = 3)
        return if (parts.size == 3 && parts[0] == "ride_trip" && parts[1].isNotBlank() && parts[2].isNotBlank())
            parts[1] to parts[2] else null
    }

    fun soundApply(audioId: String, slotCode: Int? = null): String {
        if (!audioId.matches(Regex("[0-9]{1,30}"))) return "sound_apply"
        return "sound_apply/" + audioId + if (slotCode != null && slotCode in 1..4) "/$slotCode" else ""
    }

    fun soundApplyArgs(route: String): String? =
        Regex("sound_apply/([0-9]{1,30})(?:/[1-4])?").matchEntire(route)?.groupValues?.get(1)

    fun soundApplySlot(route: String): Int? = if (soundApplyArgs(route) != null)
        route.split('/').getOrNull(2)?.toIntOrNull() else null

    fun open(history: List<String>, route: String): List<String> {
        val stack = history.takeIf { it.firstOrNull() == "" } ?: listOf("")
        if (route.isEmpty()) return listOf("")
        if (stack.last() == route) return stack
        val index = stack.indexOf(route)
        return if (index >= 0) stack.take(index + 1) else stack + route
    }
    fun back(history: List<String>): List<String> =
        history.let { stack ->
            if (stack.size > 1 && stack.first() == "") stack.dropLast(1) else listOf("")
        }
}
