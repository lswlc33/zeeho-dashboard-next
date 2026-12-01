package io.github.lswlc33.zeehowebnext

/** Bridges the single dashboard-owned external-device state into field-level telemetry. */
fun ExternalDevicesState.dashboardTelemetryReadings(): DashboardTelemetryReadings = DashboardTelemetryReadings {
    val identityValid = telemetryDevice != null
    val observedAtMs = lastDataAtMs
    val maxAgeMs = DashboardTelemetryPolicy.DEFAULT_EXTERNAL_MAX_AGE_MS
    listOfNotNull(
        reading.voltage?.let { DashboardTelemetryReading("voltage_v", it, observedAtMs, identityValid, maxAgeMs) },
        reading.current?.let { DashboardTelemetryReading("current_a", it, observedAtMs, identityValid, maxAgeMs) },
        reading.power?.let { DashboardTelemetryReading("power_w", it, observedAtMs, identityValid, maxAgeMs) },
        reading.deltaVoltage?.let { DashboardTelemetryReading("delta_voltage_v", it, observedAtMs, identityValid, maxAgeMs) },
        reading.temperature?.let { DashboardTelemetryReading("temperature_c", it, observedAtMs, identityValid, maxAgeMs) },
    )
}
