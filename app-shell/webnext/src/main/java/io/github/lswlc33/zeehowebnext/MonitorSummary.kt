package io.github.lswlc33.zeehowebnext

import android.content.Context

/** Presentation facts only: process heartbeat and successful business samples remain separate. */
internal data class MonitorSummary(
    val currentVehicles: Int = 0,
    val retainedAccounts: Int = 0,
    val retainedVehicles: Int = 0,
    val leaseMinutes: Int = 0,
    val running: Int = 0,
    val queued: Int = 0,
    val retrying: Int = 0,
    val auth: Int = 0,
    val nextRetry: Long = 0,
    val lastSuccess: Long = 0,
) {
    companion object {
        fun read(context: Context): MonitorSummary {
            val accounts = MonitorIdentity.accounts(context)
            val vehicles = MonitorIdentity.monitoredVehicles(context)
            val retained = accounts.filter { it.expiresAt != Long.MAX_VALUE }
            val queue = MonitorPolling.snapshot()
            val now = System.currentTimeMillis()
            val success = vehicles.maxOfOrNull { NativeStore.statusFor(context, it).let { s -> maxOf(s.updatedAt, s.batteryAt) } } ?: 0L
            return MonitorSummary(
                currentVehicles = vehicles.count { it.accountTicket.expiresAt == Long.MAX_VALUE },
                retainedAccounts = retained.size,
                retainedVehicles = vehicles.count { it.accountTicket.expiresAt != Long.MAX_VALUE },
                leaseMinutes = retained.minOfOrNull { ((it.expiresAt - now).coerceAtLeast(0) + 59_999) / 60_000 }?.toInt() ?: 0,
                running = queue.running, queued = queue.queued, retrying = queue.retrying, auth = queue.auth,
                nextRetry = queue.nextRetry, lastSuccess = success,
            )
        }
    }
}
