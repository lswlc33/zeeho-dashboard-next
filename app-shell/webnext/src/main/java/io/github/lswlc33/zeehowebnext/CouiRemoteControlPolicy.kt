package io.github.lswlc33.zeehowebnext

/** 基本车控只在同一车辆、同一按钮的请求等待期间禁用；服务端负责判断车辆能力。 */
internal object CouiRemoteControlPolicy {
    data class Request(val vin: String, val button: String)

    data class Availability(val horn: Boolean = true, val lock: Boolean = true, val seat: Boolean = true) {
        fun allows(action: String): Boolean = when (action) {
            "horn", "loud" -> horn
            "lock", "unlock" -> lock
            "seat" -> seat
            else -> false
        }
    }

    fun request(vin: String, action: String): Request? {
        val button = when (action) {
            "horn", "loud" -> "horn"
            "lock", "unlock" -> "lock"
            "seat" -> "seat"
            else -> return null
        }
        return Request(vin, button)
    }

    fun evaluate(vin: String, waiting: Set<Request> = emptySet()): Availability = Availability(
        horn = request(vin, "horn") !in waiting,
        lock = request(vin, "lock") !in waiting,
        seat = request(vin, "seat") !in waiting,
    )
}
