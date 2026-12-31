import io.github.lswlc33.zeehowebnext.DashboardTelemetryCandidate
import io.github.lswlc33.zeehowebnext.DashboardTelemetryPolicy
import io.github.lswlc33.zeehowebnext.DashboardTelemetryQuality
import io.github.lswlc33.zeehowebnext.DashboardTelemetryReading
import io.github.lswlc33.zeehowebnext.DashboardTelemetrySource

/** Pure JVM contract; run with the policy source and the Kotlin compiler, without Android dependencies. */
fun main() {
    val now = 100_000L
    val snapshot = DashboardTelemetryPolicy.aggregate(
        vehicleCandidates = listOf(
            DashboardTelemetryCandidate("speed", 42.0, DashboardTelemetrySource.VEHICLE_BLE, now - 1_000),
            DashboardTelemetryCandidate("battery", 80.0, DashboardTelemetrySource.VEHICLE_BLE, now - 1_000),
            DashboardTelemetryCandidate("invalid", 99.0, DashboardTelemetrySource.VEHICLE_BLE, now - 1_000, identityValid = false),
        ),
        externalReadings = listOf(
            DashboardTelemetryReading("speed", 12.0, now - 1_000, maxAgeMs = 2_000),
            DashboardTelemetryReading("battery", 70.0, now - 1_000, maxAgeMs = 2_000),
            DashboardTelemetryReading("temperature", 31.0, now - 2_000, maxAgeMs = 1_000),
            DashboardTelemetryReading("temperature", 28.0, now - 3_000, maxAgeMs = 10_000),
        ),
        nowMs = now,
        defaultCloudMaxAgeMs = 5_000,
    )
    check(snapshot["speed"].value == 42.0 && snapshot["speed"].source == DashboardTelemetrySource.VEHICLE_BLE)
    check(snapshot["battery"].value == 80.0 && snapshot["battery"].quality == DashboardTelemetryQuality.FRESH)
    check(snapshot["temperature"].value == 28.0) // each external field keeps its own freshness window
    check(snapshot["invalid"].quality == DashboardTelemetryQuality.UNKNOWN)

    val fallback = DashboardTelemetryPolicy.aggregate(
        vehicleCandidates = listOf(
            DashboardTelemetryCandidate("range", 50.0, DashboardTelemetrySource.VEHICLE_BLE, now - 20_000),
            DashboardTelemetryCandidate("range", 48.0, DashboardTelemetrySource.CLOUD, now - 1_000),
        ),
        externalReadings = emptyList(),
        nowMs = now,
    )
    check(fallback["range"].value == 48.0 && fallback["range"].source == DashboardTelemetrySource.CLOUD)

    val unknown = DashboardTelemetryPolicy.aggregate(
        vehicleCandidates = listOf(DashboardTelemetryCandidate("soc", 50.0, DashboardTelemetrySource.VEHICLE_BLE, now - 16_000)),
        externalReadings = emptyList(),
        nowMs = now,
    )
    check(unknown["soc"].quality == DashboardTelemetryQuality.UNKNOWN)
}
