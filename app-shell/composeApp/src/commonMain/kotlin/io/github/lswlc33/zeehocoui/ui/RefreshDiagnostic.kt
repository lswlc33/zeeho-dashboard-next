package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppReply

/** Only fixed endpoint IDs/reasons and bounded HTTP status may leave the private response model. */
internal fun safeRefreshDiagnostic(error: String, replies: Map<String, AppReply>): String? {
    val readIds = setOf("user_info", "integral_total", "vehicle_home", "battery_info", "vehicle_set_info", "ride_home", "ota_records")
    val reasons = setOf("SERVER_REJECTED", "AUTH_EXPIRED", "RESPONSE_JSON", "RESPONSE_SIZE",
        "NETWORK", "NETWORK_TIMEOUT", "HTTP_REDIRECT", "REQUEST_INVALID", "READ_FAILED")
    val failed = replies.filter { (id, reply) -> id in readIds && !reply.ok }
    if (error.isEmpty() || failed.values.none { it.code == error }) return null
    return failed.entries.sortedBy { it.key }.joinToString("; ") { (id, reply) ->
        val reason = reply.code.takeIf { it in reasons } ?: "READ_FAILED"
        val http = reply.http.takeIf { it in 100..599 } ?: 0
        "$id: $reason (HTTP $http)"
    }.takeIf { it.isNotEmpty() }
}
