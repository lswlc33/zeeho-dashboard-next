package io.github.lswlc33.zeehowebnext

/** The provenance of one dashboard telemetry value. */
enum class DashboardTelemetrySource(val priority: Int) {
    UNKNOWN(0),
    CLOUD(1),
    EXTERNAL_DEVICE(2),
    VEHICLE_BLE(3),
}

/** Quality is evaluated at aggregation time; stale or invalid values never enter a snapshot. */
enum class DashboardTelemetryQuality {
    FRESH,
    UNKNOWN,
}

/** A source value supplied by a vehicle, external device, or cloud replay. */
data class DashboardTelemetryCandidate(
    val key: String,
    val value: Double?,
    val source: DashboardTelemetrySource,
    val observedAtMs: Long,
    val identityValid: Boolean = true,
    /** Null uses the policy default for this source. Zero means immediately expired. */
    val maxAgeMs: Long? = null,
)

/** One external-device field. Its maxAgeMs is independent from every other field. */
data class DashboardTelemetryReading(
    val key: String,
    val value: Double?,
    val observedAtMs: Long,
    val identityValid: Boolean = true,
    /** A field-specific freshness window; this is deliberately not shared by the device. */
    val maxAgeMs: Long? = null,
)

/** An adapter boundary for ExternalDevicesState-like objects without importing Android code. */
fun interface DashboardTelemetryReadings {
    fun readings(): Iterable<DashboardTelemetryReading>
}

/** The value exposed to dashboard consumers. Unknown values carry no stale payload. */
data class DashboardTelemetryValue(
    val value: Double?,
    val source: DashboardTelemetrySource,
    val observedAtMs: Long?,
    val quality: DashboardTelemetryQuality,
) {
    val isKnown: Boolean get() = quality == DashboardTelemetryQuality.FRESH && value != null

    companion object {
        fun unknown(): DashboardTelemetryValue = DashboardTelemetryValue(
            value = null,
            source = DashboardTelemetrySource.UNKNOWN,
            observedAtMs = null,
            quality = DashboardTelemetryQuality.UNKNOWN,
        )
    }
}

/** Immutable aggregate, keyed by the metric names supplied by the caller. */
data class DashboardTelemetrySnapshot(
    val values: Map<String, DashboardTelemetryValue>,
    val nowMs: Long,
) {
    operator fun get(key: String): DashboardTelemetryValue = values[key] ?: DashboardTelemetryValue.unknown()

    val knownValues: Map<String, DashboardTelemetryValue>
        get() = values.filterValues { it.isKnown }
}

/**
 * Pure aggregation policy for dashboard telemetry.
 *
 * For each key, a fresh identity-valid value wins by source priority
 * VEHICLE_BLE > EXTERNAL_DEVICE > CLOUD. Values from the same source prefer
 * the newest observation. A source that has no fresh value leaves the key
 * unknown unless another source supplies a fresh value. External readings keep
 * their own maxAgeMs, so one field can expire while another remains usable.
 */
object DashboardTelemetryPolicy {
    const val DEFAULT_VEHICLE_BLE_MAX_AGE_MS: Long = 15_000L
    const val DEFAULT_EXTERNAL_MAX_AGE_MS: Long = 15_000L
    const val DEFAULT_CLOUD_MAX_AGE_MS: Long = 5 * 60_000L

    fun aggregate(
        vehicleCandidates: Iterable<DashboardTelemetryCandidate>,
        externalReadings: Iterable<DashboardTelemetryReading>,
        nowMs: Long,
        defaultVehicleBleMaxAgeMs: Long = DEFAULT_VEHICLE_BLE_MAX_AGE_MS,
        defaultExternalMaxAgeMs: Long = DEFAULT_EXTERNAL_MAX_AGE_MS,
        defaultCloudMaxAgeMs: Long = DEFAULT_CLOUD_MAX_AGE_MS,
    ): DashboardTelemetrySnapshot {
        require(nowMs >= 0) { "nowMs must be non-negative" }
        require(defaultVehicleBleMaxAgeMs >= 0) { "defaultVehicleBleMaxAgeMs must be non-negative" }
        require(defaultExternalMaxAgeMs >= 0) { "defaultExternalMaxAgeMs must be non-negative" }
        require(defaultCloudMaxAgeMs >= 0) { "defaultCloudMaxAgeMs must be non-negative" }

        val candidates = buildList {
            addAll(vehicleCandidates)
            addAll(externalReadings.map { it.toCandidate() })
        }
        val keys = candidates.mapNotNull { it.key.trim().takeIf(String::isNotEmpty) }.toSet()
        val values = keys.associateWith { key ->
            candidates.asSequence()
                .filter { it.key.trim() == key }
                .mapNotNull { it.freshValueOrNull(nowMs, defaultMaxAgeMs(it.source, defaultVehicleBleMaxAgeMs, defaultExternalMaxAgeMs, defaultCloudMaxAgeMs)) }
                .maxWithOrNull(compareBy<DashboardTelemetryValue> { it.source.priority }
                    .thenBy { it.observedAtMs ?: Long.MIN_VALUE })
                ?: DashboardTelemetryValue.unknown()
        }
        return DashboardTelemetrySnapshot(values = values, nowMs = nowMs)
    }

    fun aggregate(
        vehicleCandidates: Iterable<DashboardTelemetryCandidate>,
        external: DashboardTelemetryReadings,
        nowMs: Long,
        defaultVehicleBleMaxAgeMs: Long = DEFAULT_VEHICLE_BLE_MAX_AGE_MS,
        defaultExternalMaxAgeMs: Long = DEFAULT_EXTERNAL_MAX_AGE_MS,
        defaultCloudMaxAgeMs: Long = DEFAULT_CLOUD_MAX_AGE_MS,
    ): DashboardTelemetrySnapshot = aggregate(
        vehicleCandidates = vehicleCandidates,
        externalReadings = external.readings(),
        nowMs = nowMs,
        defaultVehicleBleMaxAgeMs = defaultVehicleBleMaxAgeMs,
        defaultExternalMaxAgeMs = defaultExternalMaxAgeMs,
        defaultCloudMaxAgeMs = defaultCloudMaxAgeMs,
    )

    private fun DashboardTelemetryReading.toCandidate(): DashboardTelemetryCandidate = DashboardTelemetryCandidate(
        key = key,
        value = value,
        source = DashboardTelemetrySource.EXTERNAL_DEVICE,
        observedAtMs = observedAtMs,
        identityValid = identityValid,
        maxAgeMs = maxAgeMs,
    )

    private fun defaultMaxAgeMs(
        source: DashboardTelemetrySource,
        vehicleBleMaxAgeMs: Long,
        externalMaxAgeMs: Long,
        cloudMaxAgeMs: Long,
    ): Long = when (source) {
        DashboardTelemetrySource.VEHICLE_BLE -> vehicleBleMaxAgeMs
        DashboardTelemetrySource.EXTERNAL_DEVICE -> externalMaxAgeMs
        DashboardTelemetrySource.CLOUD -> cloudMaxAgeMs
        DashboardTelemetrySource.UNKNOWN -> 0L
    }

    private fun DashboardTelemetryCandidate.freshValueOrNull(
        nowMs: Long,
        defaultMaxAgeMs: Long,
    ): DashboardTelemetryValue? {
        val ageMs = nowMs - observedAtMs
        val maxAge = maxAgeMs ?: defaultMaxAgeMs
        if (!identityValid || value == null || !value.isFinite() || observedAtMs < 0 || ageMs < 0 || maxAge < 0 || ageMs > maxAge) {
            return null
        }
        return DashboardTelemetryValue(
            value = value,
            source = source,
            observedAtMs = observedAtMs,
            quality = DashboardTelemetryQuality.FRESH,
        )
    }
}
