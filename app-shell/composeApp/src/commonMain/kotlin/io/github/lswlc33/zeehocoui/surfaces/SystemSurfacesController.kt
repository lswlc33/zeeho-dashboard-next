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
}

public data class SystemSurfacesResult(val ok: Boolean, val code: String)
public data class PendingSurfaceAction(val id: String, val action: String, val ownerID: String, val createdAt: Long) {
    override fun toString(): String = "PendingSurfaceAction(action=$action,redacted)"
}
@kotlinx.serialization.Serializable
public data class SystemSurfaceDesign(
    val smallStyle: String = "garage",
    val mediumStyle: String = "garage",
    val largeStyle: String = "digital",
    val tripKm: Int = 0,
    val reserveKm: Int = 10,
    val showArt: Boolean = true,
    val lockPrivacy: Boolean = false,
    val autoCompact: Boolean = true,
    val showReceipt: Boolean = true,
    val liveGauge: Boolean = false,
    val accent: String = "auto",
) {
    val targetKm: Int? get() = if (tripKm == 0) null else tripKm + reserveKm
}

private val designJson = Json { encodeDefaults = true }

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
                launch {
                    // Match the inputs of SurfaceSnapshotSanitizer. Transient flags, dialogs,
                    // map visibility and unrelated feature replies must not rewrite the App Group.
                    repository.state.filter { it.accountsLoaded }.distinctUntilChanged { old, new ->
                        frame(old) == frame(new) && old.vehicle?.name == new.vehicle?.name &&
                            old.status?.observedAt == new.status?.observedAt &&
                            surfaceSources.all { old.responses[it] == new.responses[it] } &&
                            state.value.errorCode.isEmpty()
                    }.collect { synchronize() }
                }
                launch { while (isActive) { consumePendingAction(); delay(900) } }
            }
        }
    }
    public fun stop() { job?.cancel(); job=null; dismissPendingControl() }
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
    private fun apply(reply: JsonObject) {
        val c=reply["configuration"] as? JsonObject ?: failure("SURFACE_CONFIGURATION_MISSING")
        val settings=c["settings"] as? JsonObject ?: buildJsonObject {}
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
        val updated = state.value.copy(loaded=true,enabled=c.flag("enabled"),
            backgroundRefresh=c.flag("independentRefreshEnabled"),liveVehicle=c.flag("liveVehicle"),liveCharging=c.flag("liveCharging"),
            showName=settings.flag("showName",true),showTime=settings.flag("showTime",true),darkMode=dark,
            stats=stats,statsHidden=settings.flag("statsHidden"),mediumStats=mediumStats,chargingStats=chargingStats,
            mediumChargingStats=mediumChargingStats,
            compactLeading=compactLeading,compactTrailing=compactTrailing,design=design,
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

    private suspend fun transition(f: Frame?) {
        val previous = identity
        if (attached && previous == f) return
        mutablePending.value = null
        chargeHistory.value = null
        // Removing an unrelated account advances both epochs. Retire old work, not this grant.
        if (previous != null && f != null && previous.account == f.account &&
            previous.owner == f.owner && previous.vin == f.vin) {
            actionsSince = appPlatform.nowMillis()
            identity = f
            return
        }
        actionsSince = 0L
        mutableState.update { it.copy(lastBackgroundSampleAt = null, backgroundSampleFailed = false) }
        // Only adopt a cold-start receipt after checking both account/vehicle hashes and its scope.
        if (!attached && f != null) {
            val saved = call(buildJsonObject { put("readOnly", true) }, f)
            val savedOwner = saved["owner"] as? JsonObject
            val candidate = savedOwner?.text("scopeID").orEmpty()
            if (candidate.length in 16..96 && candidate.all { it.isLetterOrDigit() || it == '_' || it == '-' } &&
                savedOwner == JsonObject(owner(f) + ("scopeID" to JsonPrimitive(candidate)))) {
                apply(saved)
                scopeID = candidate
                identity = f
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

    private suspend fun synchronize(forceReload: Boolean): SystemSurfacesResult = transact { f ->
        // Restore ownership first, but never replace a good snapshot with history-only startup state.
        if (repository.state.value.status?.stale != false || f == null) {
            if (forceReload) failure("NO_SURFACE_DATA")
            return@transact
        }
        if (!state.value.appGroupAvailable) {
            if (forceReload) failure("APP_GROUP_UNAVAILABLE")
            return@transact
        }
        if (syncWidgetsByDefault) {
            val background = !state.value.enabled || state.value.backgroundRefresh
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
        } else publish(f,state.value.copy(enabled=true))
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
        publish(f,state.value.copy(liveVehicle=liveVehicle,liveCharging=liveCharging,showName=showName,
            showTime=showTime,darkMode=darkMode,stats=stats.toList(),statsHidden=statsHidden,
            compactLeading=compactLead,compactTrailing=compactTrail,design=design ?: state.value.design,
            mediumStats=medium,chargingStats=charging,mediumChargingStats=mediumCharging))
    }
    public suspend fun setBackgroundRefresh(enabled: Boolean, credentialApproved: Boolean = false,
        expectedAccountEpoch: Long? = null, expectedVehicleEpoch: Long? = null): SystemSurfacesResult = transact(expectedAccountEpoch,expectedVehicleEpoch) { f ->
        if (enabled && !credentialApproved) failure("CREDENTIAL_CONFIRMATION_REQUIRED")
        if (enabled && !state.value.enabled) failure("SURFACE_DISABLED")
        publish(f,state.value.copy(backgroundRefresh=enabled),enabled && credentialApproved)
    }
    public suspend fun clear(): SystemSurfacesResult = transact { f ->
        mutablePending.value=null
        apply(call(buildJsonObject { put("clear",true) },f))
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
        val payload=buildJsonObject {
            put("configuration",configuration(desired))
            if (forceReload) put("forceWidgetReload", true)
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
            put("version",1); put("owner",owner(f)); put("capturedAt",at); put("expiresAt",at+900_000)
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
            val ticket=repository.prepareControl(action)
            if (!current(f) || identity!=f || !state.value.enabled) return null
            mutablePending.value=ticket
            result
        } catch (c: CancellationException) { throw c }
        catch (e: Exception) { mutableState.value=state.value.copy(errorCode=(e as? AppFailure)?.code ?: "SURFACE_ACTION_INVALID"); null }
    }
    public companion object {
        private val surfaceSources = listOf("vehicle_home", "battery_info", "ride_home", "vehicle_set_info", "integral_total", "user_info")
        public val keepAliveModes: Set<String> = setOf("off", "charging", "always")
        public val keepAliveStatuses: Set<String> = setOf("off", "permission_required", "waiting_for_charge", "running", "system_error")
        public val statFields: Set<String> = setOf("today","last","duration","total","soc","range","voltage","current","power","chargeState","fullAt","charged","tireFront","tireRear","tirePair","tireTempFront","tireTempRear","integral","unread")
        /** 两侧自定义指标仅允许单个数值；单位由原生展示层提供。 */
        public val compactFields: Set<String> = statFields - setOf("chargeState","fullAt","charged","tirePair")
    }
}
