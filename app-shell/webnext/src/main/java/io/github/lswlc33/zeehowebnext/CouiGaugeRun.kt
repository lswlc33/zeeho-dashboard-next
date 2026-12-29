package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.DeviceExternalSnapshot
import io.github.lswlc33.zeehocoui.platform.DeviceHostSnapshot
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import org.json.JSONObject

/** One read-only transport per vehicle. Neither the actor nor the service retains the page or Activity. */
internal class CouiGaugeRun(
    private val app: Context,
    val frame: NativeStore.Session,
    private val identity: AppFeatureIdentity,
    private val selection: StateFlow<AppState>,
) {
    companion object {
        var active: CouiGaugeRun? = null
            private set
    }

    private val account = selection.value.account
    private val owner = selection.value.accounts.first { it.id == identity.ownerAccountId }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = app.getSharedPreferences(CouiGaugePowerPolicy.PREFERENCES_NAME, Context.MODE_PRIVATE)
    private var settings = readGaugePreferences(prefs)
    private val mutable = MutableStateFlow(DeviceHostSnapshot())
    val state = mutable.asStateFlow()
    private var gauge: CouiGaugeSession? = null
    private var rawGauge: JSONObject? = null
    private var retry: Job? = null
    private var retries = 0
    @Volatile private var closed = false
    @Volatile private var attempt = 0L
    var retained = false
        private set
    var notification: CouiGaugeNotification? = null
        private set
    var keepRunningInBackground = false
        private set
    private var gpsManager: LocationManager? = null
    private var gpsListener: LocationListener? = null
    private var gps: Pair<Double, Long>? = null
    private val gpsFusion = CouiGaugeImuGpsFusion(app) { publishGauge() }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        settings = readGaugePreferences(prefs)
        updateGps()
        publishGauge()
    }

    // Epochs belong to one repository. A recreated Activity has a fresh repository.
    fun matchesSelection(now: AppState): Boolean = now.accountsLoaded && now.account == account &&
        now.accounts.firstOrNull { it.id == identity.ownerAccountId } == owner &&
        now.vehicle?.vin == identity.vin && now.vehicle?.ownerAccountId == identity.ownerAccountId &&
        now.vehicle?.shared == false

    private fun selected(): Boolean {
        val now = selection.value
        return !closed && now.accountEpoch == identity.accountEpoch && now.vehicleEpoch == identity.vehicleEpoch && matchesSelection(now)
    }

    fun current(): Boolean = selected() && NativeStore.receiptState(frame) == 1

    // A durable commit briefly makes even a matching receipt unavailable. Never use that gap as authorization.
    private suspend fun verified(): Boolean {
        if (!selected()) return false
        if (NativeStore.receiptState(frame) == 0) {
            if (!withContext(Dispatchers.IO) { NativeStore.sameVehicle(app, frame) }) return false
        }
        return current()
    }

    fun start() {
        active?.close()
        active = this
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        connect()
        scope.launch { selection.collect { if (!selected()) close() } }
        scope.launch {
            while (isActive) {
                delay(1_000)
                if (!verified()) { close(); return@launch }
                publishGauge() // Expire each field even when the vehicle stops emitting frames.
            }
        }
    }

    private var externalJob: Job? = null
    fun observeExternal(source: StateFlow<DeviceExternalSnapshot>?) {
        externalJob?.cancel()
        if (source == null) { mutable.update { it.copy(external = DeviceExternalSnapshot()) }; return }
        externalJob = scope.launch { source.collect { value -> mutable.update { it.copy(external = value) } } }
    }

    fun refreshNotification() {
        if (!current() || !CouiGaugePolicy.linked(rawGauge) || !CouiGaugeService.allowed(app)) {
            clearNotification()
            return
        }
        keepRunningInBackground = true
        if (notification == null) notification = CouiGaugeNotification(app, this, scope)
        notification?.start()
    }

    fun clearNotification() {
        val notice = notification
        notification = null
        notice?.close()
    }

    fun keep() { retained = true }

    private fun updateGauge(value: JSONObject) {
        val linked = CouiGaugePolicy.linked(value)
        val changed = linked != CouiGaugePolicy.linked(rawGauge)
        rawGauge = value
        if (changed && !linked) clearNotification()
        updateGps()
        publishGauge()
        if (changed && linked) refreshNotification()
    }

    fun connect() {
        retry?.cancel()
        val serial = ++attempt
        gauge?.close()
        updateGauge(InductiveKeyManager.json("state", "connecting", "busy", true))
        gauge = CouiGaugeSession(app, frame, { serial == attempt && current() }, { value ->
            scope.launch {
                if (serial != attempt) return@launch
                if (!current()) {
                    if (value.optString("state") != "stale_session") return@launch
                    if (!verified()) { close(); return@launch }
                    if (serial != attempt) return@launch
                }
                updateGauge(value)
                if (CouiGaugePolicy.linked(value)) retries = 0
                if (value.optString("state") !in setOf("disconnected", "error", "stale_session")) return@launch
                // The actor already performs its own 1/2/4 s recovery. Resume the page-level backoff only after it exits.
                if (needsUser(value)) return@launch
                val waitMs = when (retries++) { 0 -> 2_500L; 1 -> 4_500L; else -> 8_000L }
                retry = scope.launch {
                    delay(waitMs)
                    if (verified()) connect() else close()
                }
            }
        }).also { it.start() }
    }

    fun close() {
        if (closed) return
        closed = true
        if (active === this) active = null
        scope.cancel()
        gauge?.close()
        stopGps()
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        clearNotification()
        mutable.value = DeviceHostSnapshot()
    }

    private fun needsUser(value: JSONObject?): Boolean = value?.optString("reason") in
        setOf("cloud_auth_expired", "authorization_expired", "permission_denied", "owner_not_verified")

    private fun publishGauge() {
        if (!current()) return
        val raw = rawGauge
        val now = System.currentTimeMillis()
        val output = buildJsonObject {
            put("state", CouiGaugePolicy.status(raw, now)); put("connected", CouiGaugePolicy.linked(raw))
            put("busy", raw?.optBoolean("busy") == true); put("reason", raw?.optString("reason").orEmpty())
            put("needsUser", needsUser(raw))
            val speed = CouiGaugePolicy.metric(raw, "speedKph", now)
            val nowElapsed = SystemClock.elapsedRealtime()
            val fusedMps = gpsFusion.currentSpeedMps(nowElapsed)
            val anchor = gpsFusion.lastGpsAnchor() ?: gps
            val gpsSpeed = when (settings.gpsMode) {
                CouiGaugePowerPolicy.GPS_MODE_ALWAYS -> fusedMps?.let { it * 3.6 }
                    ?: anchor?.let { (mps, at) ->
                        val age = nowElapsed - at
                        if (mps.isFinite() && mps >= 0 && mps * 3.6 <= 300.0 && at > 0 && age in 0..5000) mps * 3.6 else null
                    }
                CouiGaugePowerPolicy.GPS_MODE_ABOVE_45 -> {
                    val mps = fusedMps ?: anchor?.first
                    val at = anchor?.second ?: 0L
                    if (mps != null) CouiGaugePolicy.gpsSpeed(true, speed, mps, at, nowElapsed) else null
                }
                else -> null
            }
            (gpsSpeed ?: speed)?.let { put("speedKph", it) }; put("gps", gpsSpeed != null)
            listOf("socPercent", "voltageV", "tempC", "modeRaw", "lightRaw", "powerDeltaRaw", "tireKpaA", "tireKpaB", "tireTempCA", "tireTempCB").forEach { key ->
                CouiGaugePolicy.metric(raw, key, now)?.let { put(key, it) }
            }
        }
        mutable.update { it.copy(gauge = output, powerFormula = settings.powerFormula, gpsMode = settings.gpsMode) }
    }
    private fun updateGps() {
        val permitted = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val gpsMode = settings.gpsMode
        val wantsGps = when (gpsMode) {
            CouiGaugePowerPolicy.GPS_MODE_ALWAYS -> true
            CouiGaugePowerPolicy.GPS_MODE_ABOVE_45 -> CouiGaugePolicy.linked(rawGauge)
            else -> false
        }
        if (!current() || !wantsGps || !permitted) { stopGps(); return }
        if (gpsListener != null) return
        val manager = app.getSystemService(LocationManager::class.java) ?: return
        val listener = object : LocationListener {
            override fun onLocationChanged(value: Location) {
                if (!current() || settings.gpsMode == CouiGaugePowerPolicy.GPS_MODE_OFF || app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
                val at = value.elapsedRealtimeNanos / 1_000_000L
                val nowElapsed = SystemClock.elapsedRealtime()
                val age = nowElapsed - at
                if (value.provider == LocationManager.GPS_PROVIDER && value.hasSpeed() && value.speed.isFinite() && value.speed >= 0 && age in 0..5000) {
                    val mps = value.speed.toDouble()
                    val bearing = if (value.hasBearing() && value.bearing.isFinite()) value.bearing.toDouble() else null
                    val speedAcc = if (Build.VERSION.SDK_INT >= 26 && value.hasSpeedAccuracy() && value.speedAccuracyMetersPerSecond.isFinite()) {
                        value.speedAccuracyMetersPerSecond.toDouble()
                    } else null
                    gps = mps to at
                    gpsFusion.onGpsSample(mps, at, bearing, speedAcc, nowElapsed)
                } else {
                    gps = null
                    gpsFusion.clearGps()
                    publishGauge()
                }
            }
            override fun onProviderDisabled(provider: String) { gps = null; gpsFusion.clearGps(); publishGauge() }
            override fun onProviderEnabled(provider: String) = Unit
            @Deprecated("Android compatibility") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        try {
            gpsFusion.start()
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, listener, Looper.getMainLooper())
            gpsManager = manager; gpsListener = listener
        } catch (_: RuntimeException) { stopGps() }
    }
    private fun stopGps() {
        gpsFusion.stop()
        gpsListener?.let { runCatching { gpsManager?.removeUpdates(it) } }
        gpsListener = null; gpsManager = null; gps = null
    }
}
