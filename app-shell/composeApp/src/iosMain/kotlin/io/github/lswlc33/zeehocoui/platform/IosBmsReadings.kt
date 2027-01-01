package io.github.lswlc33.zeehocoui.platform

/** Only a primary measurement proves that a BMS is reporting live power data. */
internal class IosBmsReadings {
    private val updated = LongArray(6)
    private var reading = ExternalBmsReading()
    var lastPrimaryAt = 0L
        private set

    fun accept(sample: ExternalBmsReading, now: Long) {
        fun value(slot: Int, input: Double?, range: ClosedFloatingPointRange<Double>, old: Double?): Double? {
            if (input == null || input !in range) return old
            updated[slot] = now
            if (slot < 3) lastPrimaryAt = now
            return input
        }
        reading = ExternalBmsReading(
            value(0, sample.voltage, 0.0..1000.0, reading.voltage),
            value(1, sample.current, -10000.0..10000.0, reading.current),
            value(2, sample.power, -10000000.0..10000000.0, reading.power),
            value(3, sample.deltaVoltage, 0.0..10.0, reading.deltaVoltage),
            value(4, sample.temperature, -100.0..250.0, reading.temperature),
            sample.chargeState?.also { updated[5] = now } ?: reading.chargeState,
        )
    }

    fun fresh(now: Long): ExternalBmsReading {
        fun live(slot: Int) = now - updated[slot] in 0L until TIMEOUT_MS
        return ExternalBmsReading(
            reading.voltage.takeIf { live(0) }, reading.current.takeIf { live(1) },
            reading.power.takeIf { live(2) }, reading.deltaVoltage.takeIf { live(3) },
            reading.temperature.takeIf { live(4) }, reading.chargeState.takeIf { live(5) },
        )
    }

    companion object {
        const val TIMEOUT_MS = 15_000L
    }
}
