package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Loose-coupled IMU + GPS speed fusion (complementary / bias-corrected filter).
 *
 * Uses Android TYPE_LINEAR_ACCELERATION + TYPE_ROTATION_VECTOR to project phone acceleration
 * into horizontal East/North frame and along the current GPS bearing, providing low-latency
 * forward speed prediction between 1 Hz GPS fixes while compensating GPS fix age and sensor bias.
 */
internal class CouiGaugeImuGpsFusion(
    context: Context,
    private val onUpdated: () -> Unit,
) : SensorEventListener {
    private val sensorManager = context.applicationContext.getSystemService(SensorManager::class.java)
    private val linearAccel = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val rotationVector = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val main = Handler(Looper.getMainLooper())

    private var running = false
    private val rotationMatrix = FloatArray(9)
    private var hasRotation = false

    // Fusion state (m/s, m/s^2)
    private var fusedMps: Double = Double.NaN
    private var accelBias: Double = 0.0
    private var lastFwdAccel: Double = 0.0
    private var lastAccelNs: Long = 0L

    // Latest GPS reference
    private var lastGpsMps: Double = Double.NaN
    private var lastGpsElapsedMs: Long = 0L
    private var lastBearingRad: Double = Double.NaN
    private var lastBearingElapsedMs: Long = 0L
    private var lastEmitElapsedMs: Long = 0L

    fun start() {
        if (running) return
        running = true
        resetState()
        val mgr = sensorManager ?: return
        linearAccel?.let { mgr.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, main) }
        rotationVector?.let { mgr.registerListener(this, it, SensorManager.SENSOR_DELAY_UI, main) }
    }

    fun stop() {
        if (!running) return
        running = false
        runCatching { sensorManager?.unregisterListener(this) }
        resetState()
    }

    private fun resetState() {
        hasRotation = false
        fusedMps = Double.NaN
        accelBias = 0.0
        lastFwdAccel = 0.0
        lastAccelNs = 0L
        lastGpsMps = Double.NaN
        lastGpsElapsedMs = 0L
        lastBearingRad = Double.NaN
        lastBearingElapsedMs = 0L
        lastEmitElapsedMs = 0L
    }

    fun clearGps() {
        fusedMps = Double.NaN
        lastGpsMps = Double.NaN
        lastGpsElapsedMs = 0L
        lastFwdAccel = 0.0
    }

    fun onGpsSample(
        speedMps: Double,
        elapsedMs: Long,
        bearingDeg: Double?,
        speedAccuracyMps: Double?,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ) {
        if (!speedMps.isFinite() || speedMps < 0.0 || speedMps * 3.6 > 300.0) return
        val lagSec = ((nowElapsedMs - elapsedMs) / 1000.0).coerceIn(0.0, 1.5)
        if (bearingDeg != null && bearingDeg.isFinite() && speedMps >= 1.2) {
            lastBearingRad = Math.toRadians(bearingDeg)
            lastBearingElapsedMs = nowElapsedMs
        }
        lastGpsMps = speedMps
        lastGpsElapsedMs = elapsedMs

        if (speedMps < 0.35) {
            // Stationary clamp prevents zero-speed drift.
            fusedMps = 0.0
            accelBias = (accelBias * 0.8 + lastFwdAccel * 0.2).coerceIn(-1.5, 1.5)
            lastFwdAccel = 0.0
            lastEmitElapsedMs = nowElapsedMs
            onUpdated()
            return
        }

        // Compensate GPS reporting lag using recent forward acceleration.
        val lagCompensatedGps = (speedMps + lastFwdAccel * lagSec).coerceIn(0.0, 83.33)
        if (!fusedMps.isFinite()) {
            fusedMps = lagCompensatedGps
        } else {
            // Higher GPS accuracy -> stronger pull toward GPS; lower accuracy -> trust IMU longer.
            val alpha = when {
                speedAccuracyMps == null || !speedAccuracyMps.isFinite() -> 0.55
                speedAccuracyMps <= 0.6 -> 0.70
                speedAccuracyMps <= 1.5 -> 0.55
                else -> 0.35
            }
            val innovation = lagCompensatedGps - fusedMps
            fusedMps = (fusedMps + alpha * innovation).coerceIn(0.0, 83.33)
            // Slow online bias correction from innovation.
            accelBias = (accelBias - innovation * 0.04).coerceIn(-1.5, 1.5)
        }
        lastEmitElapsedMs = nowElapsedMs
        onUpdated()
    }

    /** Returns fused speed in m/s when a fresh GPS anchor exists within 5 seconds. */
    fun currentSpeedMps(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Double? {
        if (!fusedMps.isFinite() || lastGpsElapsedMs <= 0L) return null
        val age = nowElapsedMs - lastGpsElapsedMs
        if (age !in 0L..5_000L) return null
        return fusedMps.coerceIn(0.0, 83.33)
    }

    fun lastGpsAnchor(): Pair<Double, Long>? {
        if (!lastGpsMps.isFinite() || lastGpsElapsedMs <= 0L) return null
        return lastGpsMps to lastGpsElapsedMs
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!running) return
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                hasRotation = true
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val prevNs = lastAccelNs
                lastAccelNs = event.timestamp
                if (prevNs <= 0L || !fusedMps.isFinite()) return
                val nowElapsed = SystemClock.elapsedRealtime()
                if (lastGpsElapsedMs <= 0L || nowElapsed - lastGpsElapsedMs > 5_000L) return
                val dt = ((event.timestamp - prevNs) / 1_000_000_000.0).coerceIn(0.0, 0.25)
                if (dt <= 0.0) return

                val ax = event.values[0].toDouble()
                val ay = event.values[1].toDouble()
                val az = event.values[2].toDouble()
                val fwdRaw = if (hasRotation && lastBearingRad.isFinite() && nowElapsed - lastBearingElapsedMs <= 8_000L) {
                    // World East (X) and North (Y) horizontal acceleration projected onto GPS bearing.
                    val aEast = rotationMatrix[0] * ax + rotationMatrix[1] * ay + rotationMatrix[2] * az
                    val aNorth = rotationMatrix[3] * ax + rotationMatrix[4] * ay + rotationMatrix[5] * az
                    aEast * sin(lastBearingRad) + aNorth * cos(lastBearingRad)
                } else {
                    // Without valid bearing/orientation, decay previous acceleration rather than guessing sign.
                    lastFwdAccel * 0.85
                }
                val netAccel = (fwdRaw - accelBias).coerceIn(-8.0, 8.0)
                val filtered = if (abs(netAccel) < 0.12) 0.0 else netAccel
                lastFwdAccel = lastFwdAccel * 0.65 + filtered * 0.35

                val next = (fusedMps + lastFwdAccel * dt).coerceIn(0.0, 83.33)
                fusedMps = if (next < 0.2 && abs(lastFwdAccel) < 0.2) 0.0 else next

                // Throttle UI updates to ~10 Hz between 1 Hz GPS fixes.
                if (nowElapsed - lastEmitElapsedMs >= 100L) {
                    lastEmitElapsedMs = nowElapsed
                    onUpdated()
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
