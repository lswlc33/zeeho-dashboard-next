package io.github.lswlc33.zeehocoui.surfaces

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Native host owns persistence; this boundary never logs its payload. */
public interface PlatformSystemSurfaces {
    public val supported: Boolean
    public suspend fun synchronize(payload: String): String
    public fun pollAction(): String?
    public suspend fun presentation(payload: String): String? = null
    public fun allowsSeat(vin: String): Boolean = true
    public fun uptimeMs(): Long = 0
}

public data class SystemSurfacesResult(val ok: Boolean, val code: String)
public data class PendingSurfaceAction(val id: String, val action: String, val ownerID: String, val createdAt: Long) {
    override fun toString(): String = "PendingSurfaceAction(action=$action,redacted)"
}
@kotlinx.serialization.Serializable
public data class SystemSurfaceDesign(
    // Legacy style keys only supply defaults when reading older preferences.
    val smallStyle: String = "garage",
    val mediumStyle: String = "garage",
    val largeStyle: String = "digital",
    val tripKm: Int = 0,
    val reserveKm: Int = 10,
    val showArt: Boolean = true,
    val lockPrivacy: Boolean = true,
    val autoCompact: Boolean = true,
    val showReceipt: Boolean = true,
    val liveGauge: Boolean = false,
    val accent: String = "auto",
    val smallStat: String = "total",
    val smallChargingStat: String = "",
    val smallAction: String = "",
    val mediumArt: Boolean = showArt && mediumStyle == "garage",
    val largeArt: Boolean = showArt && (largeStyle == "garage" || largeStyle == "line"),
    val smallControls: Boolean = smallStyle == "controls",
    val mediumControls: Boolean = mediumStyle == "garage" || mediumStyle == "controls",
    val largeControls: Boolean = largeStyle == "garage" || largeStyle == "controls",
) {
    val targetKm: Int? get() = WidgetStudioPolicy.targetKm(tripKm, reserveKm)
}

private val designJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

public data class SystemSurfacesState(
    val supported: Boolean = false, val loaded: Boolean = false,
    val enabled: Boolean = false, val backgroundRefresh: Boolean = false,
    val liveVehicle: Boolean = true, val liveCharging: Boolean = true,
    val showName: Boolean = true, val showTime: Boolean = true, val darkMode: Int = -1,
    /** 4×4 大号六格统计（空表示沿用默认顺序）。 */
    val stats: List<String> = emptyList(), val statsHidden: Boolean = false,
    /** 4×2 中号两格统计（空表示沿用默认顺序）；与大号各自持久化，互不覆盖。 */
    val mediumStats: List<String> = emptyList(),
    /** 充电态独立统计格（空表示沿用默认充电指标）。 */
    val chargingStats: List<String> = emptyList(),
    /** 充电态 4×2 独立两格统计（空表示沿用日常中号指标）。 */
    val mediumChargingStats: List<String> = emptyList(),
    /** 灵动岛紧凑态左右两个数值指标 id。 */
    val compactLeading: String = "soc", val compactTrailing: String = "range",
    val design: SystemSurfaceDesign = SystemSurfaceDesign(),
    val busy: Boolean = false, val errorCode: String = "", val statusCode: String = "",
    val keepAliveMode: String = "off",
    val keepAliveActive: Boolean = false,
    val keepAliveStatus: String = "off",
    val keepAliveError: String = "",
    val lastBackgroundSampleAt: Long? = null,
    val backgroundSampleFailed: Boolean = false,
    val locationAuth: String = "notDetermined",
    val liveActivityAuthorized: Boolean = true,
    val liveActivityOutcome: String = "",
    val liveActivityGeneration: Long = -1,
    val lastSyncAt: Long? = null,
    val appGroupAvailable: Boolean = true,
    val widgetCredentialUnavailable: Boolean = false,
    val widgetTimelineAt: Long? = null,
    val widgetTimelineOrigin: String = "",
    val widgetTimelineReason: String = "",
    val canEditPresentation: Boolean = false,
    val presentationStatus: String = "",
    val generatedFamilies: Set<String> = emptySet(),
    val iosMajor: Int = 0, val iosMinor: Int = 0,
    val controlActions: Set<String> = emptySet(),
    val androidWidget: Boolean = false,
)

/** All host transactions are serialized. An identity transition revokes before publishing its successor. */
public class SystemSurfacesController(
    public val repository: AppRepository,
    private val platform: PlatformSystemSurfaces,
    private val appPlatform: AppPlatform,
    private val credentials: AppProtocolCredentials? = null,
    private val syncWidgetsByDefault: Boolean = false,
) {
    private val mutex = Mutex()
    private val actionMutex = Mutex()
    private var attached = false
    private val mutableState = MutableStateFlow(SystemSurfacesState(supported=platform.supported))
    public val state: StateFlow<SystemSurfacesState> = mutableState.asStateFlow()
    private val mutablePending = MutableStateFlow<AppControlTicket?>(null)
    public val pendingControl: StateFlow<AppControlTicket?> = mutablePending.asStateFlow()
    private val chargeHistory = MutableStateFlow<PendingSurfaceAction?>(null)
    public val pendingChargeHistory: StateFlow<PendingSurfaceAction?> = chargeHistory.asStateFlow()
    private var job: Job? = null
    private var controllerScope: CoroutineScope? = null
    private var receiptJob: Job? = null
    private var studioVisible = false
    private var committed = state.value
    private var revision = 0L
    private var operation = ""
    private var autoDisabled = false
    private var refreshDeclined = false
    private var writeJob: Job? = null
    private var lastEditAt = 0L
    private val edits = mutableListOf<(SystemSurfacesState) -> SystemSurfacesState>()
    private var identity: Frame? = null
    private var scopeID = ""
    private var actionsSince = 0L
    private val consumed = linkedMapOf<String, Long>()
    private data class Frame(val account: AppAccount, val owner: AppAccount, val vin: String,
        val accountEpoch: Long, val vehicleEpoch: Long)
    private fun frame(s: AppState = repository.state.value): Frame? {
        val a=s.account ?: return null
        val v=s.vehicle ?: return null
        val owner=s.accounts.firstOrNull { it.id==v.ownerAccountId } ?: return null
        // Profile labels are not part of the credential or vehicle session.
        fun AppAccount.session() = AppAccount(id, token, userid)
        return Frame(a.session(), owner.session(), v.vin, s.accountEpoch, s.vehicleEpoch)
    }
    private fun current(f: Frame?): Boolean = frame()==f
    public fun start(scope: CoroutineScope) {
        if (!platform.supported) return
        if (job?.isActive==true) return
        job=scope.launch {
            coroutineScope {
                controllerScope = this
                launch {
                    var previous: AppState? = null
                    repository.controlRouteUpdates.filter { it.accountsLoaded }.collect { new ->
                        val old = previous
                        previous = new
                        val sameSnapshot = old != null && frame(old) == frame(new) &&
                            old.vehicle?.name == new.vehicle?.name && old.status?.observedAt == new.status?.observedAt &&
                            surfaceSources.all { old.responses[it] == new.responses[it] } && state.value.errorCode.isEmpty()
                        // A list refresh alone is transient. Once settled, compare the live gate with
                        // actions actually sent, not two reads of the same mutable verification state.
                        if (!sameSnapshot) {
                            synchronize()
                            return@collect
                        }
                        if (new.vehicleListRefreshing || !state.value.enabled) return@collect
                        val verified = new.vehicle?.let(repository::verifiedControlRoute) == true
                        if (state.value.controlActions.isNotEmpty() != verified) {
                            synchronize(forceReload = false, controlsOnlyFor = frame(new) ?: return@collect)
                        }
                    }
                }
                launch { while (isActive) { consumePendingAction(); delay(900) } }
            }
        }
    }
    public fun stop() { job?.cancel(); job=null; controllerScope=null; dismissPendingControl() }
    public fun dismissPendingControl() { mutablePending.value=null }

    private fun failure(code: String): Nothing = throw AppFailure(code)
    private fun safeCode(value: String): String = value.takeIf { it.length in 1..80 && it.all { c -> c.isLetterOrDigit() || c=='_' || c=='-' } } ?: "SURFACE_HOST_ERROR"
    private suspend fun call(payload: JsonObject, f: Frame?): JsonObject {
        currentCoroutineContext().ensureActive()
        if (!current(f)) failure("STALE_RESULT")
        val raw=platform.synchronize(payload.toString())
        currentCoroutineContext().ensureActive()
        if (!current(f)) failure("STALE_RESULT")
        if (raw.length>32_768) failure("SURFACE_RESPONSE_SIZE")
        val reply=Json.parseToJsonElement(raw) as? JsonObject ?: failure("SURFACE_RESPONSE_JSON")
        if ((reply["ok"] as? JsonPrimitive)?.booleanOrNull!=true) failure(safeCode(reply.text("code")))
        return reply
    }
    private fun JsonObject.flag(key: String, default: Boolean=false)=(this[key] as? JsonPrimitive)?.booleanOrNull ?: default
    private fun SystemSurfacesState.withSettings(settings: JsonObject): SystemSurfacesState {
        fun JsonObject.fields(key: String): List<String> =
            (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        val stats=settings.fields("stats")
        val chargingStats=settings.fields("chargingStats")
        // 旧配置只有一份共用列表：中号按原生同一口径取前两格，不能显示成另一套默认值。
        val mediumStats=if (settings["mediumStats"]==null) stats.take(2) else settings.fields("mediumStats")
        val mediumChargingStats=if (settings["mediumChargingStats"]==null) chargingStats.take(2)
            else settings.fields("mediumChargingStats")
        val compactLeading=(settings["compactLeading"] as? JsonPrimitive)?.contentOrNull?.takeIf { it in compactFields } ?: "soc"
        val compactTrailing=(settings["compactTrailing"] as? JsonPrimitive)?.contentOrNull?.takeIf { it in compactFields } ?: "range"
        val design = settings["design"]?.let { designJson.decodeFromJsonElement<SystemSurfaceDesign>(it) }
            ?: SystemSurfaceDesign(autoCompact = compactLeading == "soc" && compactTrailing == "range")
        val dark=(settings["darkMode"] as? JsonPrimitive)?.intOrNull ?: -1
        if (dark !in -1..1 || stats.size>6 || stats.distinct().size!=stats.size || stats.any { it !in statFields } ||
            mediumStats.size>2 || mediumStats.distinct().size!=mediumStats.size || mediumStats.any { it !in statFields } ||
            chargingStats.size>6 || chargingStats.distinct().size!=chargingStats.size || chargingStats.any { it !in statFields } ||
            mediumChargingStats.size>2 || mediumChargingStats.distinct().size!=mediumChargingStats.size ||
            mediumChargingStats.any { it !in statFields }) failure("SURFACE_CONFIGURATION_INVALID")
        return copy(
            showName=settings.flag("showName",true),showTime=settings.flag("showTime",true),darkMode=dark,
            stats=stats,statsHidden=settings.flag("statsHidden"),mediumStats=mediumStats,chargingStats=chargingStats,
            mediumChargingStats=mediumChargingStats,
            compactLeading=compactLeading,compactTrailing=compactTrailing,design=design)
    }

    private fun apply(reply: JsonObject) {
        val c=reply["configuration"] as? JsonObject ?: failure("SURFACE_CONFIGURATION_MISSING")
        val settings=c["settings"] as? JsonObject ?: buildJsonObject {}
        val base = if (operation.isEmpty()) state.value.withSettings(settings) else state.value
        val updated = base.copy(loaded=true,enabled=c.flag("enabled"),
            backgroundRefresh=c.flag("independentRefreshEnabled"),liveVehicle=c.flag("liveVehicle"),liveCharging=c.flag("liveCharging"),
            keepAliveMode=c.text("keepAliveMode").takeIf { it in keepAliveModes } ?: "off")
        val runtime = reply["runtime"] as? JsonObject
        mutableState.value = if (runtime != null) updated.withRuntime(runtime) else updated
    }

    private fun SystemSurfacesState.withRuntime(runtime: JsonObject): SystemSurfacesState {
        val generation = (runtime["liveActivityGeneration"] as? JsonPrimitive)?.longOrNull
            ?: failure("SURFACE_RUNTIME_INVALID")
        val outcome = runtime.text("liveActivityOutcome")
        val keepAliveActive = runtime.flag("keepAliveActive")
        val probeAt = (runtime["backgroundSampleAt"] as? JsonPrimitive)?.longOrNull
        return copy(
            keepAliveMode = runtime.text("keepAliveMode").takeIf { it in keepAliveModes } ?: keepAliveMode,
            keepAliveActive=keepAliveActive,
            lastBackgroundSampleAt = if (runtime.text("keepAliveMode") == "off") null else
                listOfNotNull(lastBackgroundSampleAt, probeAt).maxOrNull(),
            backgroundSampleFailed = backgroundSampleFailed && runtime.text("keepAliveMode") != "off" &&
                (probeAt ?: 0L) <= (lastBackgroundSampleAt ?: 0L),
            keepAliveStatus = runtime.text("keepAliveStatus").takeIf { it in keepAliveStatuses } ?: "system_error",
            keepAliveError = runtime.text("keepAliveError"), locationAuth = runtime.text("locationAuth"),
            liveActivityAuthorized = runtime.flag("liveActivityAuthorized"),
            lastSyncAt = (runtime["lastSyncAt"] as? JsonPrimitive)?.longOrNull,
            liveActivityGeneration = generation,
            liveActivityOutcome = if (generation == liveActivityGeneration && outcome == "queued" &&
                liveActivityOutcome.isNotEmpty() && liveActivityOutcome != "queued") liveActivityOutcome else outcome,
            iosMajor = (runtime["iosMajor"] as? JsonPrimitive)?.intOrNull ?: iosMajor,
            iosMinor = (runtime["iosMinor"] as? JsonPrimitive)?.intOrNull ?: iosMinor,
            appGroupAvailable = runtime.flag("appGroupAvailable"),
            widgetCredentialUnavailable = runtime.flag("widgetCredentialUnavailable"),
            widgetTimelineAt = (runtime["widgetTimelineAt"] as? JsonPrimitive)?.longOrNull,
            widgetTimelineOrigin = runtime.text("widgetTimelineOrigin"),
            widgetTimelineReason = runtime.text("widgetTimelineReason"),
        )
    }

    /** Read a receipt without re-publishing a snapshot, credentials or a new ActivityKit request. */
    public suspend fun readRuntime() {
        val expected = repository.captureFeatureIdentity()
        val generation = state.value.liveActivityGeneration
        mutex.withLock {
            val f = frame() ?: return
            if (!repository.featureIdentityCurrent(expected) || identity != f || !state.value.enabled ||
                generation != state.value.liveActivityGeneration) return
            try {
                val reply = call(buildJsonObject { put("readOnly", true) }, f)
                if (reply["owner"] != owner(f)) return
                val runtime = reply["runtime"] as? JsonObject ?: failure("SURFACE_RUNTIME_INVALID")
                val updated = state.value.withRuntime(runtime)
                // A native charge check can advance the generation while Compose is suspended.
                if (updated.liveActivityGeneration == generation ||
                    (updated.liveActivityGeneration > generation && runtime["backgroundSampleAt"] != null)) {
                    mutableState.value = updated
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (current(f)) mutableState.value = state.value.copy(errorCode = (error as? AppFailure)?.code ?: "SURFACE_HOST_ERROR")
            }
        }
    }

    private fun controls(f: Frame): Set<String> {
        val vehicle = repository.state.value.vehicle ?: return emptySet()
        if (!current(f) || !repository.verifiedControlRoute(vehicle)) return emptySet()
        return if (platform.allowsSeat(f.vin)) setOf("horn", "seat", "loud") else setOf("horn", "loud")
    }

    // All presentation messages are serialized with ownership changes, but never carry vehicle data or grants.
    private suspend fun studio(f: Frame?, action: String, desired: SystemSurfacesState? = null,
        id: String = "", startedAt: Long = 0): JsonObject? {
        if (!current(f)) failure("STALE_RESULT")
        val payload = buildJsonObject {
            put("action", action)
            if (action == "restore" || action == "prune") {
                put("members", JsonArray(repository.state.value.accounts.map { JsonPrimitive(hash(it.id)) }))
            }
            if (f != null) {
                put("owner", owner(f))
                put("viewer", hash(f.account.id)); put("holder", hash(f.owner.id))
                put("active", state.value.enabled)
                put("independentRefreshEnabled", state.value.backgroundRefresh)
                put("accountStatsAllowed", f.account.id == f.owner.id)
                put("controlActions", JsonArray(controls(f).map(::JsonPrimitive)))
                put("baseRevision", revision); put("operationID", id)
                if (startedAt > 0) put("startedAt", startedAt)
                if (desired != null) put("settings", configuration(desired).getValue("settings"))
            }
        }
        val reply = try {
            val raw = platform.presentation(payload.toString()) ?: return null
            if (raw.length > 32_768) failure("SURFACE_RESPONSE_SIZE")
            Json.parseToJsonElement(raw).jsonObject
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            buildJsonObject { put("status", "unknown") }
        }
        if (!current(f)) {
            if (action == "receipts") return null
            failure("STALE_RESULT")
        }
        return reply
    }

    private fun acceptStudio(reply: JsonObject) {
        val status = reply.text("status")
        val settings = reply["settings"] as? JsonObject
        if (settings != null) {
            autoDisabled = reply.flag("disabled", autoDisabled)
            refreshDeclined = reply.flag("refreshDeclined", refreshDeclined)
            revision = reply.getValue("revision").jsonPrimitive.long
            operation = reply.text("operationID")
            committed = committed.withSettings(settings)
        }
        val ready = status !in setOf("unknown", "conflict", "stale") && operation.isNotEmpty()
        val next = state.value.withSettings(configuration(committed).getValue("settings").jsonObject).copy(
            presentationStatus = if (status == "stale") "conflict" else status,
            canEditPresentation = ready, generatedFamilies = emptySet())
        mutableState.value = if (edits.isEmpty()) next else edits.fold(next) { s, patch -> patch(s) }
            .copy(presentationStatus = "saving")
        if (status == "requested" && edits.isEmpty()) watchReceipts()
    }

    private suspend fun restoreStudio(f: Frame) {
        committed = state.value.copy(controlActions = controls(f))
        mutableState.value = committed
        val reply = studio(f, "restore", committed) ?: return
        acceptStudio(reply)
    }

    public fun editPresentation(expectedAccountEpoch: Long, expectedVehicleEpoch: Long,
        change: (SystemSurfacesState) -> SystemSurfacesState) {
        val scope = controllerScope ?: return
        val f = identity ?: return
        if (!state.value.canEditPresentation || !current(f) || f.accountEpoch != expectedAccountEpoch ||
            f.vehicleEpoch != expectedVehicleEpoch) return
        val next = change(state.value)
        if (next == state.value) return
        receiptJob?.cancel()
        lastEditAt = platform.uptimeMs()
        edits += change
        mutableState.value = next.copy(presentationStatus = "saving", generatedFamilies = emptySet())
        if (writeJob?.isActive == true) return
        writeJob = scope.launch {
            while (edits.isNotEmpty() && current(f) && identity == f) {
                // Let a burst of sliders / adjacent selectors converge without cancelling submitted work.
                if (committed.design.lockPrivacy || !state.value.design.lockPrivacy) delay(100)
                mutex.withLock {
                    if (!current(f) || identity != f || edits.isEmpty()) return@withLock
                    val batch = edits.toList()
                    val startedAt = lastEditAt
                    val id = appPlatform.randomId()
                    var draft = batch.fold(committed) { s, patch -> patch(s) }
                    try {
                        var reply = studio(f, "commit", draft, id, startedAt) ?: failure("SURFACE_HOST_ERROR")
                        if (reply.text("status") == "stale") {
                            acceptStudio(reply)
                            draft = batch.fold(committed) { s, patch -> patch(s) }
                            reply = studio(f, "commit", draft, id, startedAt) ?: failure("SURFACE_HOST_ERROR")
                        }
                        if (reply.text("status") == "unknown") {
                            reply = studio(f, "recover", id = id) ?: failure("SURFACE_HOST_ERROR")
                        }
                        edits.subList(0, batch.size).clear()
                        acceptStudio(reply)
                        if (!state.value.canEditPresentation) edits.clear()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        edits.clear()
                        if (current(f)) mutableState.update { it.copy(presentationStatus = "unknown", canEditPresentation = false) }
                    }
                }
            }
        }
    }

    public fun setStudioVisible(visible: Boolean) {
        studioVisible = visible
        if (!visible) { receiptJob?.cancel(); return }
        if (state.value.presentationStatus in setOf("unknown", "privacyPending", "local")) {
            controllerScope?.launch {
                try { readStudioStatus() }
                catch (e: CancellationException) { throw e }
                catch (_: AppFailure) { /* A vehicle switch retires this read. */ }
            }
            return
        }
        watchReceipts()
    }

    public suspend fun readStudioStatus() {
        val expected = frame() ?: return
        mutex.withLock {
            if (expected != identity || !current(expected) || edits.isNotEmpty()) return
            if (state.value.presentationStatus in setOf("unknown", "privacyPending", "local")) restoreStudio(expected)
            watchReceipts()
        }
        readRuntime()
    }

    private fun watchReceipts() {
        receiptJob?.cancel()
        val f = identity ?: return
        if (!studioVisible || state.value.presentationStatus !in setOf("requested", "generated")) return
        val expected = operation
        receiptJob = controllerScope?.launch {
            for (gap in listOf(1_000L, 4_000L, 5_000L)) {
                delay(gap)
                mutex.withLock {
                    if (!studioVisible || !current(f) || identity != f || expected != operation || edits.isNotEmpty()) return@launch
                    val result = studio(f, "receipts", id = expected) ?: return@launch
                    if (result.text("operationID") != expected) return@launch
                    val families = (result["families"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        ?.filter { it in setOf("small", "medium", "large") }?.toSet().orEmpty()
                    if (families.isNotEmpty()) mutableState.update { it.copy(presentationStatus = "generated", generatedFamilies = families) }
                    if (families.size == 3) return@launch
                }
            }
        }
    }

    private suspend fun transition(f: Frame?) {
        val previous = identity
        if (attached && previous == f && (state.value.appGroupAvailable || edits.isNotEmpty())) {
            if (f != null && edits.isEmpty() && state.value.presentationStatus in setOf("privacyPending", "unknown")) restoreStudio(f)
            return
        }
        writeJob?.cancel(); receiptJob?.cancel(); edits.clear()
        revision = 0L; operation = ""; autoDisabled = false; refreshDeclined = false
        mutableState.update { it.copy(canEditPresentation = false, presentationStatus = "", generatedFamilies = emptySet(), controlActions = emptySet()) }
        mutablePending.value = null
        chargeHistory.value = null
        // Removing an unrelated account advances both epochs. Retire old work, not this grant.
        if (state.value.appGroupAvailable && previous != null && f != null && previous.account == f.account &&
            previous.owner == f.owner && previous.vin == f.vin) {
            actionsSince = appPlatform.nowMillis()
            identity = f
            restoreStudio(f)
            return
        }
        actionsSince = 0L
        mutableState.update { it.copy(lastBackgroundSampleAt = null, backgroundSampleFailed = false) }
        // Only adopt a cold-start receipt after checking both account/vehicle hashes and its scope.
        if ((!attached || !state.value.appGroupAvailable) && f != null) {
            val saved = call(buildJsonObject { put("readOnly", true) }, f)
            val runtime = saved["runtime"] as? JsonObject
            if (runtime != null && !runtime.flag("appGroupAvailable", true)) {
                scopeID = appPlatform.randomId().replace("-", "")
                identity = f
                mutableState.value = SystemSurfacesState(supported = true, loaded = true).withRuntime(runtime)
                restoreStudio(f)
                attached = true
                return
            }
            val savedOwner = saved["owner"] as? JsonObject
            val candidate = savedOwner?.text("scopeID").orEmpty()
            if (candidate.length in 16..96 && candidate.all { it.isLetterOrDigit() || it == '_' || it == '-' } &&
                savedOwner == JsonObject(owner(f) + ("scopeID" to JsonPrimitive(candidate)))) {
                // The legacy defaults mirror can contain retired slots. Migrate through the native typed reader.
                val old = saved.getValue("configuration").jsonObject
                val seed = if (runtime?.flag("privatePresentation") == true)
                    JsonObject(saved + ("configuration" to JsonObject(old - "settings"))) else saved
                apply(seed)
                scopeID = candidate
                identity = f
                restoreStudio(f)
                attached = true
                return
            }
        }
        // When the final account disappears, shutdown must not depend on a successful read or a new scope.
        apply(call(buildJsonObject { put("clear", true) }, f))
        scopeID = if (f == null) "" else appPlatform.randomId().replace("-", "")
            .takeIf { it.length in 16..96 && it.all { c -> c.isLetterOrDigit() || c == '_' } }
            ?: failure("SURFACE_RANDOM_ID")
        identity = f
        if (f != null) restoreStudio(f) else studio(null, "prune")
        attached = true
    }
    private suspend fun transact(expectedAccountEpoch: Long? = null, expectedVehicleEpoch: Long? = null,
        block: suspend (Frame?) -> Unit): SystemSurfacesResult = mutex.withLock {
        if (!platform.supported) return@withLock SystemSurfacesResult(false,"UNSUPPORTED")
        mutableState.value=state.value.copy(busy=true,errorCode="")
        try {
            val s=repository.state.value
            if (!s.accountsLoaded) failure("ACCOUNTS_NOT_LOADED")
            if ((expectedAccountEpoch!=null && expectedAccountEpoch!=s.accountEpoch) ||
                (expectedVehicleEpoch!=null && expectedVehicleEpoch!=s.vehicleEpoch)) failure("STALE_RESULT")
            val f=frame(); transition(f); block(f)
            mutableState.value=state.value.copy(busy=false,errorCode="",statusCode="synchronized")
            SystemSurfacesResult(true,"synchronized")
        } catch (cancelled: CancellationException) {
            mutableState.value=state.value.copy(busy=false,errorCode="CANCELLED"); throw cancelled
        } catch (e: Exception) {
            val code=(e as? AppFailure)?.code ?: "SURFACE_HOST_ERROR"
            mutableState.value=state.value.copy(busy=false,errorCode=code)
            SystemSurfacesResult(false,code)
        }
    }
    public suspend fun synchronize(): SystemSurfacesResult = synchronize(forceReload = false)

    private suspend fun synchronize(forceReload: Boolean, controlsOnlyFor: Frame? = null): SystemSurfacesResult = transact { f ->
        // Restore ownership first, but never replace a good snapshot with history-only startup state.
        if (repository.state.value.status?.stale != false || f == null) {
            if (forceReload) failure("NO_SURFACE_DATA")
            return@transact
        }
        if (!state.value.appGroupAvailable) {
            if (forceReload) failure("APP_GROUP_UNAVAILABLE")
            return@transact
        }
        if (controlsOnlyFor != null) {
            // Another transaction may have published the actions while this collector waited.
            if (f == controlsOnlyFor && state.value.enabled && !autoDisabled && controls(f) != state.value.controlActions) {
                publish(f, state.value)
            }
            return@transact
        }
        if (syncWidgetsByDefault) {
            if (autoDisabled) {
                if (forceReload) failure("SURFACE_DISABLED")
                return@transact
            }
            val background = !refreshDeclined && (!state.value.enabled || state.value.backgroundRefresh)
            publish(f, state.value.copy(enabled = true, backgroundRefresh = background),
                approved = background, forceReload = forceReload)
            return@transact
        }
        if (state.value.enabled) publish(f, state.value, forceReload = forceReload)
    }
    public suspend fun setKeepAliveMode(mode: String, expectedAccountEpoch: Long? = null,
        expectedVehicleEpoch: Long? = null): SystemSurfacesResult = transact(expectedAccountEpoch, expectedVehicleEpoch) { f ->
        if (mode !in keepAliveModes) failure("INVALID_SETTINGS")
        apply(call(buildJsonObject {
            put("keepAliveMode", mode)
            if (mode != "off") {
                if (!state.value.enabled || f == null) failure("SURFACE_DISABLED")
                put("ownerID", ownerID(f))
            }
        }, f))
    }
    public suspend fun setEnabled(enabled: Boolean, expectedAccountEpoch: Long? = null,
        expectedVehicleEpoch: Long? = null): SystemSurfacesResult = transact(expectedAccountEpoch,expectedVehicleEpoch) { f ->
        if (!enabled) {
            apply(call(buildJsonObject { put("clear",true) },f))
            autoDisabled = true
            if (f != null) saveConsent(f, "disable")
            return@transact
        }
        publish(f,state.value.copy(enabled=true))
        if (f != null) saveConsent(f, "enable")
        autoDisabled = false
    }

    private suspend fun saveConsent(f: Frame, action: String) {
        val result = studio(f, action) ?: return
        if (result.text("status") != "recorded") failure("SURFACE_CONSENT_NOT_SAVED")
    }
    public suspend fun setLiveActivities(liveVehicle: Boolean, liveCharging: Boolean,
        expectedAccountEpoch: Long, expectedVehicleEpoch: Long): SystemSurfacesResult =
        transact(expectedAccountEpoch, expectedVehicleEpoch) { f ->
            publish(f, state.value.copy(liveVehicle = liveVehicle, liveCharging = liveCharging))
        }

    public suspend fun setPresentation(liveVehicle: Boolean, liveCharging: Boolean, showName: Boolean,
        showTime: Boolean, darkMode: Int, stats: List<String>, statsHidden: Boolean,
        compactLeading: String? = null, compactTrailing: String? = null,
        chargingStats: List<String>? = null, mediumStats: List<String>? = null,
        mediumChargingStats: List<String>? = null, expectedAccountEpoch: Long? = null,
        expectedVehicleEpoch: Long? = null, design: SystemSurfaceDesign? = null
    ): SystemSurfacesResult = transact(expectedAccountEpoch, expectedVehicleEpoch) { f ->
        val compactLead = compactLeading ?: state.value.compactLeading
        val compactTrail = compactTrailing ?: state.value.compactTrailing
        val charging = chargingStats?.toList() ?: state.value.chargingStats
        val medium = mediumStats?.toList() ?: state.value.mediumStats
        val mediumCharging = mediumChargingStats?.toList() ?: state.value.mediumChargingStats
        if (darkMode !in -1..1 || stats.size>6 || stats.distinct().size!=stats.size || stats.any { it !in statFields } ||
            medium.size>2 || medium.distinct().size!=medium.size || medium.any { it !in statFields } ||
            charging.size>6 || charging.distinct().size!=charging.size || charging.any { it !in statFields } ||
            mediumCharging.size>2 || mediumCharging.distinct().size!=mediumCharging.size ||
            mediumCharging.any { it !in statFields } ||
            compactLead !in compactFields || compactTrail !in compactFields) failure("INVALID_SETTINGS")
        val next = state.value.copy(liveVehicle=liveVehicle,liveCharging=liveCharging,showName=showName,
            showTime=showTime,darkMode=darkMode,stats=stats.toList(),statsHidden=statsHidden,
            compactLeading=compactLead,compactTrailing=compactTrail,design=design ?: state.value.design,
            mediumStats=medium,chargingStats=charging,mediumChargingStats=mediumCharging)
        if (operation.isNotEmpty() && f != null) {
            if (edits.isNotEmpty()) failure("SURFACE_EDIT_PENDING")
            val reply = studio(f, "commit", next, appPlatform.randomId()) ?: failure("SURFACE_HOST_ERROR")
            acceptStudio(reply)
            if (reply.text("status") !in setOf("requested", "local", "privacyPending")) failure("SURFACE_HOST_ERROR")
            if (liveVehicle == state.value.liveVehicle && liveCharging == state.value.liveCharging) return@transact
        }
        publish(f, next)
    }
    public suspend fun setBackgroundRefresh(enabled: Boolean, credentialApproved: Boolean = false,
        expectedAccountEpoch: Long? = null, expectedVehicleEpoch: Long? = null): SystemSurfacesResult = transact(expectedAccountEpoch,expectedVehicleEpoch) { f ->
        if (enabled && !credentialApproved) failure("CREDENTIAL_CONFIRMATION_REQUIRED")
        if (enabled && !state.value.enabled) failure("SURFACE_DISABLED")
        if (!enabled) {
            apply(call(buildJsonObject { put("revokeCredential", true) }, f))
            refreshDeclined = true
            if (f != null) saveConsent(f, "decline")
            return@transact
        }
        publish(f,state.value.copy(backgroundRefresh=true),credentialApproved)
        if (f != null) saveConsent(f, "approve")
        refreshDeclined = false
    }
    public suspend fun clear(): SystemSurfacesResult = transact { f ->
        mutablePending.value=null
        apply(call(buildJsonObject { put("clear",true) },f))
        autoDisabled = true
        if (f != null) saveConsent(f, "disable")
    }
    public suspend fun refresh(): SystemSurfacesResult {
        try { repository.refresh() } catch (c: CancellationException) { throw c }
        catch (e: Exception) { return SystemSurfacesResult(false,(e as? AppFailure)?.code ?: "REFRESH_FAILED") }
        return synchronize(forceReload = true)
    }
    private fun hash(value: String): String {
        val bytes=appPlatform.digest("SHA-256",value.encodeToByteArray())
        if (bytes.size!=32) failure("SURFACE_DIGEST")
        return bytes.joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
    }
    private fun owner(f: Frame): JsonObject = buildJsonObject {
        put("scopeID",scopeID)
        put("accountHash",hash(f.account.id+"\u0000"+f.owner.id+"\u0000"+f.owner.userid))
        put("accountVINHash",hash(f.account.id+"\u0000"+f.owner.id+"\u0000"+f.owner.userid+"\u0000"+f.vin))
    }
    private fun ownerID(f: Frame): String = owner(f).text("accountVINHash")+"."+scopeID
    private suspend fun publish(f: Frame?, desired: SystemSurfacesState, approved: Boolean=false,
                                forceReload: Boolean = false) {
        if (state.value.presentationStatus in setOf("conflict", "unknown")) failure("SURFACE_SETTINGS_UNAVAILABLE")
        val actions = f?.let { controls(it) }.orEmpty()
        val value = if (operation.isEmpty()) desired else desired.withSettings(configuration(committed).getValue("settings").jsonObject)
        val payload=buildJsonObject {
            put("configuration",configuration(value))
            put("editRevision", revision); put("operationID", operation)
            put("accountStatsAllowed", f != null && f.account.id == f.owner.id)
            put("controlActions", JsonArray(actions.map(::JsonPrimitive)))
            if (forceReload || state.value.presentationStatus == "local") put("forceWidgetReload", true)
            val artUrl = SurfaceSnapshotSanitizer.artUrl(repository.state.value)
            if (artUrl != null) put("vehicleArtURL", artUrl)
            if (desired.enabled) {
                val captured=f ?: failure("NO_VEHICLE")
                put("snapshot",snapshot(captured))
                if (approved) {
                    val material=credentials ?: failure("SURFACE_CREDENTIAL_UNAVAILABLE")
                    put("credentialApproved",true)
                    put("credential",buildJsonObject {
                        put("ownerID",ownerID(captured)); put("vin",captured.vin); put("token",captured.owner.token)
                        put("appID",material.appId); put("appSecret",material.appSecret); put("updatedAt",appPlatform.nowMillis())
                    })
                }
            }
        }
        apply(call(payload,f))
        mutableState.update { it.copy(controlActions = actions) }
        if (operation.isNotEmpty() && state.value.presentationStatus in setOf("local", "privacyPending")) {
            mutableState.update { it.copy(presentationStatus = "requested") }
            watchReceipts()
        }
    }
    private fun configuration(s: SystemSurfacesState): JsonObject = buildJsonObject {
        put("enabled",s.enabled); put("independentRefreshEnabled",s.backgroundRefresh && s.enabled)
        put("dualDisplay",false); put("liveVehicle",s.liveVehicle); put("liveCharging",s.liveCharging)
        put("keepAliveMode",s.keepAliveMode)
        put("settings",buildJsonObject {
            put("showName",s.showName); put("showTime",s.showTime); put("darkMode",s.darkMode)
            // 4×4 与 4×2 各自一份列表：尺寸之间与充电态之间都不共享、不互相覆盖。
            put("stats",JsonArray(s.stats.map(::JsonPrimitive))); put("statsHidden",s.statsHidden)
            put("mediumStats",JsonArray(s.mediumStats.map(::JsonPrimitive)))
            put("chargingStats",JsonArray(s.chargingStats.map(::JsonPrimitive)))
            put("mediumChargingStats",JsonArray(s.mediumChargingStats.map(::JsonPrimitive)))
            put("compactLeading",s.compactLeading); put("compactTrailing",s.compactTrailing)
            put("design", designJson.encodeToJsonElement(s.design))
        })
    }
    private val widgetMeasurements = setOf("socPercent", "rangeKm", "voltage", "current", "power",
        "totalMileKm", "charging", "chargeProgressPercent")

    private fun snapshot(f: Frame): JsonObject {
        val s=repository.state.value; val status=s.status ?: failure("NO_SURFACE_DATA")
        val now=appPlatform.nowMillis(); val at=status.observedAt
        if (!current(f) || at<946_684_800_000L || at>now+30_000 || now-at>=900_000) failure("SURFACE_DATA_EXPIRED")
        val vehicle = SurfaceSnapshotSanitizer.vehicle(s, at, now)
        if (vehicle.keys.none { it in widgetMeasurements }) failure("NO_SURFACE_DATA")
        return buildJsonObject {
            val captured = maxOf(at, (vehicle["statsUpdatedAt"] as? JsonPrimitive)?.longOrNull ?: at)
            put("version",1); put("owner",owner(f)); put("capturedAt",captured); put("expiresAt",at+900_000)
            put("vehicle", vehicle)
        }
    }
    /** Display-only samples: never publish coordinates, renew the vehicle snapshot or write credentials. */
    public suspend fun publishGauge(identity: AppFeatureIdentity, session: String, source: String,
        speedKph: Double, updatedAt: Long) {
        if (!state.value.design.liveGauge || appPlatform.nowMillis() - updatedAt !in -1_000L..<10_000L) return
        gaugeEvent(identity, session, buildJsonObject {
            put("source", source); put("speedKph", speedKph); put("updatedAt", updatedAt)
        })
    }

    public suspend fun stopGauge(identity: AppFeatureIdentity, session: String) = gaugeEvent(identity, session, null)

    private suspend fun gaugeEvent(expected: AppFeatureIdentity, session: String, sample: JsonObject?) {
        mutex.withLock {
            val currentFrame = frame() ?: return
            if (currentFrame != identity || !state.value.enabled || !repository.featureIdentityCurrent(expected)) return
            if (sample != null && !state.value.design.liveGauge) return
            try {
                val reply = call(buildJsonObject {
                    put("ownerID", ownerID(currentFrame)); put("gaugeSession", session)
                    if (sample != null) put("gauge", sample)
                }, currentFrame)
                val runtime = reply["runtime"] as? JsonObject ?: return
                mutableState.value = state.value.withRuntime(runtime)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (current(currentFrame)) mutableState.value = state.value.copy(
                    errorCode = (error as? AppFailure)?.code ?: "SURFACE_HOST_ERROR")
            }
        }
    }

    public fun takeChargeHistory(request: PendingSurfaceAction): Boolean {
        if (!chargeHistory.compareAndSet(request, null)) return false
        val f = frame() ?: return false
        return state.value.enabled && identity == f && request.ownerID == ownerID(f) &&
            appPlatform.nowMillis() - request.createdAt in 0L..<120_000L
    }

    /** Mailbox only prepares a one-use repository ticket. Only the application's confirmation UI may send it. */
    public suspend fun consumePendingAction(): PendingSurfaceAction? = actionMutex.withLock {
        consumeActionLocked()
    }
    // Only actionMutex touches this window. Scope keys isolate owners without clearing it mid-poll.
    private fun acceptAction(id: String, created: Long, expires: Long, now: Long): Boolean {
        if (id.isBlank() || id.length > 128 || created < actionsSince ||
            created > now + 30_000 || created < now - 120_000 ||
            expires<=now || expires > created + 120_000) return false
        val key = "$scopeID:$id"
        consumed.entries.removeAll { it.value <= now }
        if (key in consumed) return false
        // 900 ms polling normally yields fewer than 170 live IDs, including clock skew.
        if (consumed.size >= 512) consumed.remove(consumed.keys.first())
        consumed[key] = expires
        return true
    }
    private suspend fun consumeActionLocked(): PendingSurfaceAction? {
        if (!platform.supported || !state.value.loaded) return null
        val raw=platform.pollAction() ?: return null
        if (raw.length>4096) return null
        return try {
            val json=Json.parseToJsonElement(raw) as? JsonObject ?: return null
            val action=json.text("action")
            val id=json.text("id")
            val created=(json["createdAt"] as? JsonPrimitive)?.longOrNull ?: return null
            if (action=="background_refresh") {
                val f = frame() ?: return null
                val expectedOwner = owner(f)
                val epoch = json.text("epoch")
                val expires=(json["expiresAt"] as? JsonPrimitive)?.longOrNull ?: return null
                val now=appPlatform.nowMillis()
                if (identity != f || json.text("ownerID") != ownerID(f) || epoch != expectedOwner.text("scopeID") ||
                    !acceptAction(id, created, expires, now)) return null
                if (!state.value.enabled || state.value.keepAliveMode == "off") return null
                // The repository publishes one combined state; the collector above owns snapshot delivery.
                val sampledAt = try {
                    repository.refreshBackground()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: AppFailure) {
                    if (identity == f && current(f) && state.value.keepAliveMode != "off" &&
                        failure.code !in setOf("BACKGROUND_BUSY", "STALE_RESULT")) {
                        mutableState.update { it.copy(backgroundSampleFailed = true) }
                    }
                    return null
                }
                if (identity != f || !current(f) || state.value.keepAliveMode == "off") return null
                mutableState.update { it.copy(lastBackgroundSampleAt = sampledAt, backgroundSampleFailed = false) }
                return PendingSurfaceAction(id,action,ownerID(f),created)
            }
            if (!state.value.enabled) return null
            val f=frame() ?: return null
            val expires=(json["expiresAt"] as? JsonPrimitive)?.longOrNull ?: return null
            val now=appPlatform.nowMillis()
            val navigation = action == "charge_history"
            if (identity!=f || json.text("ownerID")!=ownerID(f) ||
                (json["requiresConfirmation"] as? JsonPrimitive)?.booleanOrNull != !navigation ||
                !acceptAction(id, created, expires, now)) return null
            val result=PendingSurfaceAction(id,action,json.text("ownerID"),created)
            if (navigation) {
                chargeHistory.value = result
                return result
            }
            if (action=="refresh") { refresh(); return result }
            if (action !in setOf("horn","seat","loud")) failure("SURFACE_ACTION_UNSUPPORTED")
            if (created > now || now - created >= 60_000 || action !in controls(f)) return null
            if ((mutablePending.value?.expiresAt ?: 0) > now) failure("CONTROL_PENDING")
            val ticket=repository.prepareControl(action, fromWidget = true)
            if (!current(f) || identity!=f || !state.value.enabled) return null
            mutablePending.value=ticket
            result
        } catch (c: CancellationException) { throw c }
        catch (e: Exception) { mutableState.value=state.value.copy(errorCode=(e as? AppFailure)?.code ?: "SURFACE_ACTION_INVALID"); null }
    }
    public companion object {
        private val surfaceSources = listOf("vehicle_home", "battery_info", "ride_home", "vehicle_set_info", "integral_total", "user_info", "tire_monitor", "msg_unread")
        public val keepAliveModes: Set<String> = setOf("off", "charging", "always")
        public val keepAliveStatuses: Set<String> = setOf("off", "permission_required", "waiting_for_charge", "running", "system_error")
        public val statFields: Set<String> = setOf("today","last","duration","total","soc","range","voltage","current","power","chargeState","fullAt","charged","tireFront","tireRear","tirePair","tireTempFront","tireTempRear","integral","unread")
        /** 两侧自定义指标仅允许单个数值；单位由原生展示层提供。 */
        public val compactFields: Set<String> = statFields - setOf("chargeState","fullAt","charged","tirePair")
    }
}
