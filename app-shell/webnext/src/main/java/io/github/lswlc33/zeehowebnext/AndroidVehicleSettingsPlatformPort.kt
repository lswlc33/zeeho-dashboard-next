package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.net.Network
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsIdentity
import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPolicy as SharedSettingPolicy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.Socket
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Inject this service beside the existing hosts; no Android page is mounted by it. */
@Composable
public fun rememberAndroidVehicleSettingsPlatformPort(repository: AppRepository): VehicleSettingsPlatformPort {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val host = remember(context, repository) { AndroidVehicleSettingsPlatformPort(context, repository) }
    DisposableEffect(host, lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> host.foreground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
        host.foreground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); host.close() }
    }
    return host
}

private class AndroidVehicleSettingsPlatformPort(val context: Context, val repository: AppRepository) : VehicleSettingsPlatformPort {
    @Volatile var resumed = false
        private set
    private val sessions = mutableSetOf<AndroidVehicleSettingsSession>()
    override fun open(identity: VehicleSettingsIdentity, model: String, isCurrent: () -> Boolean): VehicleSettingsPlatformSession =
        AndroidVehicleSettingsSession(this, identity, model, isCurrent).also { sessions.add(it) }
    fun foreground(value: Boolean) {
        resumed = value
        if (!value) sessions.toList().forEach { it.invalidate() }
    }
    fun remove(session: AndroidVehicleSettingsSession) { sessions.remove(session) }
    fun close() { sessions.toList().forEach { it.close() }; sessions.clear() }
}

private class AndroidVehicleSettingsSession(
    private val host: AndroidVehicleSettingsPlatformPort,
    override val identity: VehicleSettingsIdentity,
    model: String,
    private val pageCurrent: () -> Boolean,
) : VehicleSettingsPlatformSession {
    private val repository = host.repository
    private val app = host.context
    private val feature = AppFeatureIdentity(identity.accountId, identity.ownerId, identity.vin, identity.accountEpoch, identity.vehicleEpoch)
    private val account = repository.state.value.account
    private val owner = repository.state.value.accounts.firstOrNull { it.id == identity.ownerId }
    private val model = model.filterNot(Char::isWhitespace).uppercase(java.util.Locale.ROOT)
    private val closed = AtomicBoolean()
    private val generation = AtomicLong()
    private val socket = AtomicReference<Socket?>()
    private val operationJob = AtomicReference<Job?>()
    private val lock = Mutex()
    @Volatile private var operationGeneration = 0L
    private val mutable = MutableStateFlow(VehicleSettingsPlatformSnapshot(identity = identity))
    override val state: StateFlow<VehicleSettingsPlatformSnapshot> = mutable.asStateFlow()
    private var nativeTireDraft: CouiTirePressureService.Draft? = null
    private var tireRevision = ""
    private var meterNetwork: Network? = null
    private var meterRevision = ""
    private var tireWriteConfirmed = false

    private fun current(): Boolean = !closed.get() && host.resumed && pageCurrent() &&
        generation.get() == operationGeneration && repository.featureIdentityCurrent(feature) &&
        repository.state.value.account == account && repository.state.value.accounts.firstOrNull { it.id == identity.ownerId } == owner &&
        account?.token?.isNotBlank() == true && account.userid.isNotBlank() && owner?.token?.isNotBlank() == true && owner.userid.isNotBlank()
    private fun requireCurrent(owned: Boolean = false) {
        if (!current()) throw AppFailure("STALE_RESULT")
        if (owned && repository.state.value.vehicle?.shared != false) throw AppFailure("DEVICE_OWNER_REQUIRED")
    }
    private suspend fun <T> operation(block: suspend () -> T): T = lock.withLock {
        currentCoroutineContext().ensureActive()
        operationGeneration = generation.get()
        requireCurrent()
        val job = currentCoroutineContext()[Job]
        operationJob.set(job)
        try { block() } finally { operationJob.compareAndSet(job, null) }
    }
    private fun nativeMatches(frame: NativeStore.Session): Boolean = current() && frame.vehicleReady() &&
        frame.accountId == account?.id && frame.token == account?.token && frame.uid == account?.userid &&
        frame.vehicleAccountId == owner?.id && frame.vehicleToken == owner?.token && frame.vehicleUid == owner?.userid &&
        frame.vin == identity.vin && NativeStore.receiptState(frame) == 1
    private suspend fun native(): NativeStore.Session {
        requireCurrent()
        val frame = withContext(Dispatchers.IO) { NativeStore.snapshot(app) }
        currentCoroutineContext().ensureActive()
        if (!nativeMatches(frame) || !NativeStore.sameVehicle(app, frame)) throw AppFailure("STALE_RESULT")
        return frame
    }
    private fun tireIdentity(): CouiTireSpeedPolicy.EditIdentity {
        val s = repository.state.value
        fun AppAccount.asIdentity() = CouiTireSpeedPolicy.AccountIdentity(id, token, userid)
        return CouiTireSpeedPolicy.EditIdentity(if (current()) s.accountEpoch else -1, s.vehicleEpoch,
            s.account?.asIdentity(), s.accounts.firstOrNull { it.id == s.vehicle?.ownerAccountId }?.asIdentity(),
            s.vehicle?.vin.orEmpty(), false, s.vehicle?.shared == true)
    }
    private fun AppReply.nativeReply(): CouiReply {
        val value: Any? = when (val raw = data) {
            is JsonObject -> JSONObject(raw.toString())
            is JsonArray -> JSONArray(raw.toString())
            is JsonPrimitive -> if (raw is JsonNull) null else if (raw.isString) raw.content else raw.booleanOrNull ?: raw.doubleOrNull
            else -> null
        }
        return CouiReply(ok, code, message, value, http, auth, requestAt, receivedAt)
    }
    private val tires = CouiTirePressureService(object : CouiTirePressureService.Host {
        override fun identity() = tireIdentity()
        override suspend fun pause() { delay(650) }
        override suspend fun call(id: String, values: Map<String, String>, body: JSONObject?, isCurrent: () -> Boolean): CouiReply {
            requireCurrent()
            if (!isCurrent()) throw AppFailure("STALE_RESULT")
            val reply = if (body == null) repository.callFeature(feature, id, values) else {
                if (!tireWriteConfirmed) throw AppFailure("CONFIRMATION_REQUIRED")
                requireCurrent(owned = true)
                val ticket = repository.prepareFeatureWrite(feature, id, values, Json.parseToJsonElement(body.toString()).jsonObject)
                try {
                    requireCurrent(owned = true)
                    if (!isCurrent()) throw AppFailure("STALE_RESULT")
                    repository.confirmFeatureWrite(ticket.id)
                } finally { repository.cancelFeatureWrite(ticket.id) }
            }
            currentCoroutineContext().ensureActive(); requireCurrent()
            if (!isCurrent()) throw AppFailure("STALE_RESULT")
            return reply.nativeReply()
        }
    })
    private suspend fun readLocal() {
        val frame = native()
        val values = withContext(Dispatchers.IO) {
            if (!nativeMatches(frame)) throw AppFailure("STALE_RESULT")
            val seat = NativeStore.seatVisibilityFor(app, identity.vin)
            val ck = if (CkModeStore.isCombo(app, identity.vin)) SharedSettingPolicy.CkMode.Combo.key else SharedSettingPolicy.CkMode.Independent.key
            mapOf("ck_mode" to ck, "local-seat-visibility" to seat)
        }
        requireCurrent()
        if (!nativeMatches(frame)) throw AppFailure("STALE_RESULT")
        mutable.update { it.copy(local = values, localPreferencesSupported = true, localReadFailed = false, seatEditable = true) }
    }
    private fun publishTires(draft: CouiTirePressureService.Draft?) {
        requireCurrent()
        nativeTireDraft = draft
        tireRevision = if (draft == null) "" else UUID.randomUUID().toString()
        val readback = draft?.let { VehicleSettingsTireDraft(identity, tireRevision, it.settings.map { setting ->
            VehicleSettingsTireSetting(setting.sensor.id, setting.sensor.position,
                VehicleSettingsPressureBand(setting.band.low, setting.band.high), setting.minimum, setting.maximum)
        }) }
        mutable.update { it.copy(tires = readback) }
    }
    private suspend fun readTires() {
        mutable.update { it.copy(tireLoading = true, tireResult = null) }
        try {
            when (val result = tires.load(tireIdentity())) {
                is CouiTirePressureService.LoadResult.Loaded -> publishTires(result.draft)
                CouiTirePressureService.LoadResult.Failed -> { publishTires(null); mutable.update { it.copy(tireResult = VehicleSettingsPlatformResult.ReadFailed) } }
                CouiTirePressureService.LoadResult.Stale -> throw AppFailure("STALE_RESULT")
            }
        } finally { if (current()) mutable.update { it.copy(tireLoading = false) } }
    }
    override suspend fun refresh() = operation {
        try { readLocal() } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) mutable.update { prev ->
            prev.copy(localReadFailed = true, seatEditable = false,
                localPreferencesSupported = prev.localPreferencesSupported && prev.local.isNotEmpty())
        } }
        requireCurrent()
        readTires()
        readMeter()
    }
    override suspend fun setLocal(key: String, value: String, isCurrent: () -> Boolean): Boolean = operation {
        if (!isCurrent()) return@operation false
        val frame = native()
        val before = state.value.local[key]
        fun guard() = current() && isCurrent() && nativeMatches(frame)
        val saved = when (key) {
            "ck_mode" -> if (before == null || SharedSettingPolicy.CkMode.entries.none { it.key == value }) false else {
                if (before != (if (CkModeStore.isCombo(app, identity.vin)) SharedSettingPolicy.CkMode.Combo.key else SharedSettingPolicy.CkMode.Independent.key)) return@operation false
                CkModeStore.write(app, identity.vin, value == SharedSettingPolicy.CkMode.Combo.key, ::guard)
            }
            "local-seat-visibility" -> if (SharedSettingPolicy.SeatVisibility.entries.none { it.key == value }) false else withContext(Dispatchers.IO) {
                val expected = before ?: NativeStore.seatVisibilityFor(app, identity.vin)
                guard() && NativeStore.seatVisibilityFor(app, identity.vin) == expected && NativeStore.setSeatVisibility(app, frame, value)
            }
            else -> false
        }
        currentCoroutineContext().ensureActive()
        if (!guard()) return@operation false
        readLocal()
        val verified = saved && state.value.local[key] == value
        if (verified && key == "local-seat-visibility") withContext(Dispatchers.IO) {
            if (guard()) { runCatching { ShortcutHelper.ensure(app) }; runCatching { WidgetProviders.updateAll(app) } }
        }
        verified && guard()
    }
    override suspend fun saveTireBands(expected: VehicleSettingsTireDraft, bands: Map<String, VehicleSettingsPressureBand>): VehicleSettingsPlatformResult = operation {
        requireCurrent(owned = true)
        val draft = nativeTireDraft
        if (draft == null || expected != state.value.tires || expected.identity != identity || expected.revision != tireRevision) return@operation VehicleSettingsPlatformResult.Stale
        mutable.update { it.copy(saving = true) }
        try {
            tireWriteConfirmed = true
            val result = tires.save(draft, bands.mapValues { CouiTirePressurePolicy.Band(it.value.low, it.value.high) })
            requireCurrent()
            val mapped = VehicleSettingsPlatformResult.valueOf(result.name)
            // Never rebuild a successful readback from the requested slider values.
            publishTires(null)
            mutable.update { it.copy(tireResult = mapped) }
            if (result == CouiTirePressureService.SaveResult.Saved) readTires()
            mapped
        } finally { tireWriteConfirmed = false; if (current()) mutable.update { it.copy(saving = false) } }
    }
    private suspend fun exchangeBattery(network: Network, setting: String? = null): MeterDisplayWire.Battery = withContext(Dispatchers.IO) {
        requireCurrent(owned = true)
        val frame = native()
        val address = MeterDisplayWire.audioHost(model)
        fun guard() { requireCurrent(owned = true); if (!nativeMatches(frame) || meterHotspot(app, address) != network) throw AppFailure("STALE_RESULT") }
        guard()
        val connection = openMeterSocket(app, "", "", expectedHotspot = network, host = address)
        socket.set(connection)
        try { guard(); MeterDisplayWire.exchangeBattery(connection, model, setting).also { guard(); currentCoroutineContext().ensureActive() } }
        finally { socket.compareAndSet(connection, null); connection.close() }
    }
    private fun meterValue(value: MeterDisplayWire.Battery) = VehicleSettingsMeterBattery(value.version(), value.encoded(), value.volts(), value.ampHours(), value.oem(), meterRevision)
    private suspend fun readMeter() {
        if (!MeterDisplayWire.supportsModel(model) || repository.state.value.vehicle?.shared != false) return
        val network = withContext(Dispatchers.IO) { meterHotspot(app, MeterDisplayWire.audioHost(model)) }
        requireCurrent()
        if (network == null) { meterNetwork = null; mutable.update { it.copy(meterBattery = null) }; return }
        if (network != meterNetwork) { meterNetwork = network; meterRevision = UUID.randomUUID().toString(); mutable.update { it.copy(meterBattery = null) } }
        try {
            val reply = exchangeBattery(network)
            requireCurrent(); mutable.update { it.copy(meterBattery = meterValue(reply)) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) mutable.update { it.copy(meterBattery = null) } }
    }
    override suspend fun refreshMeterBattery() = operation { readMeter() }
    override suspend fun saveMeterBattery(expected: VehicleSettingsMeterBattery, volts: Int?, ampHours: Int?, restoreOem: Boolean): VehicleSettingsPlatformResult = operation {
        requireCurrent(owned = true)
        val network = meterNetwork ?: return@operation VehicleSettingsPlatformResult.Stale
        if (expected != state.value.meterBattery || expected.connectionRevision != meterRevision) return@operation VehicleSettingsPlatformResult.Stale
        val target = if (restoreOem) MeterDisplayWire.OEM_BATTERY else try {
            MeterDisplayWire.batterySetting(volts ?: return@operation VehicleSettingsPlatformResult.Invalid, ampHours ?: return@operation VehicleSettingsPlatformResult.Invalid)
        } catch (_: IllegalArgumentException) { return@operation VehicleSettingsPlatformResult.Invalid }
        mutable.update { it.copy(saving = true) }
        try {
            val before = exchangeBattery(network)
            if (meterValue(before) != expected) {
                mutable.update { it.copy(meterBattery = meterValue(before)) }; return@operation VehicleSettingsPlatformResult.Changed
            }
            val saved = exchangeBattery(network, target)
            if (saved.version() != before.version()) throw AppFailure("INSTRUMENT_CHANGED")
            requireCurrent(); mutable.update { it.copy(meterBattery = meterValue(saved)) }
            if (saved.oem()) VehicleSettingsPlatformResult.Restored else VehicleSettingsPlatformResult.Saved
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) mutable.update { it.copy(meterBattery = null) }; VehicleSettingsPlatformResult.Unverified }
        finally { if (current()) mutable.update { it.copy(saving = false) } }
    }
    fun invalidate() {
        generation.incrementAndGet()
        operationJob.getAndSet(null)?.cancel()
        runCatching { socket.getAndSet(null)?.close() }
        nativeTireDraft = null; meterNetwork = null
        mutable.value = VehicleSettingsPlatformSnapshot(identity = identity)
    }
    override fun close() { if (closed.compareAndSet(false, true)) { invalidate(); host.remove(this) } }
}
