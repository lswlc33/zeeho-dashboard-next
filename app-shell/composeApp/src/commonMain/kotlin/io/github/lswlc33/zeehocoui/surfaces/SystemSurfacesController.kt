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
public data class SystemSurfacesState(
    val supported: Boolean = false, val loaded: Boolean = false,
    val enabled: Boolean = false, val backgroundRefresh: Boolean = false,
    val liveVehicle: Boolean = false, val liveCharging: Boolean = false,
    val showName: Boolean = true, val showTime: Boolean = true, val darkMode: Int = -1,
    val stats: List<String> = emptyList(), val statsHidden: Boolean = false,
    val busy: Boolean = false, val errorCode: String = "", val statusCode: String = "",
    val keepAliveMode: String = "off",
    val keepAliveActive: Boolean = false,
    val locationAuth: String = "notDetermined",
    val liveActivityAuthorized: Boolean = true,
    val liveActivityOutcome: String = "",
    val appGroupAvailable: Boolean = true,
)

/** All host transactions are serialized. An identity transition revokes before publishing its successor. */
public class SystemSurfacesController(
    public val repository: AppRepository,
    private val platform: PlatformSystemSurfaces,
    private val appPlatform: AppPlatform,
    private val credentials: AppProtocolCredentials? = null,
) {
    private val mutex = Mutex()
    private val actionMutex = Mutex()
    private var attached = false
    private var persistedOwner: JsonObject? = null
    private val mutableState = MutableStateFlow(SystemSurfacesState(supported=platform.supported))
    public val state: StateFlow<SystemSurfacesState> = mutableState.asStateFlow()
    private val mutablePending = MutableStateFlow<AppControlTicket?>(null)
    public val pendingControl: StateFlow<AppControlTicket?> = mutablePending.asStateFlow()
    private var job: Job? = null
    private var identity: Frame? = null
    private var scopeID = ""
    private val consumed = mutableSetOf<String>()
    private data class Frame(val account: AppAccount, val owner: AppAccount, val vin: String,
        val accountEpoch: Long, val vehicleEpoch: Long)
    private fun frame(): Frame? {
        val s=repository.state.value
        val a=s.account ?: return null
        val v=s.vehicle ?: return null
        val owner=s.accounts.firstOrNull { it.id==v.ownerAccountId } ?: return null
        return Frame(a,owner,v.vin,s.accountEpoch,s.vehicleEpoch)
    }
    private fun current(f: Frame?): Boolean = frame()==f
    public fun start(scope: CoroutineScope) {
        if (!platform.supported) return
        if (job?.isActive==true) return
        job=scope.launch {
            coroutineScope {
                launch { repository.state.collect { if (it.accountsLoaded) synchronize() } }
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
    private fun apply(reply: JsonObject) {
        val c=reply["configuration"] as? JsonObject ?: failure("SURFACE_CONFIGURATION_MISSING")
        val settings=c["settings"] as? JsonObject ?: buildJsonObject {}
        fun JsonObject.flag(key: String, default: Boolean=false)=(this[key] as? JsonPrimitive)?.booleanOrNull ?: default
        val stats=(settings["stats"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        val dark=(settings["darkMode"] as? JsonPrimitive)?.intOrNull ?: -1
        if (dark !in -1..1 || stats.size>6 || stats.distinct().size!=stats.size || stats.any { it !in statFields }) failure("SURFACE_CONFIGURATION_INVALID")
        val runtime = reply["runtime"] as? JsonObject
        val keepAlive = (runtime?.text("keepAliveMode") ?: c.text("keepAliveMode")).takeIf { it in keepAliveModes } ?: state.value.keepAliveMode
        val keepAliveActive = runtime?.flag("keepAliveActive", state.value.keepAliveActive) ?: state.value.keepAliveActive
        val locationAuth = runtime?.text("locationAuth")?.takeIf { it.isNotBlank() } ?: state.value.locationAuth
        val liveAuthorized = runtime?.flag("liveActivityAuthorized", state.value.liveActivityAuthorized) ?: state.value.liveActivityAuthorized
        val liveOutcome = runtime?.text("liveActivityOutcome") ?: state.value.liveActivityOutcome
        val appGroupOk = runtime?.flag("appGroupAvailable", state.value.appGroupAvailable) ?: state.value.appGroupAvailable
        mutableState.value=state.value.copy(loaded=true,enabled=c.flag("enabled"),
            backgroundRefresh=c.flag("independentRefreshEnabled"),liveVehicle=c.flag("liveVehicle"),liveCharging=c.flag("liveCharging"),
            showName=settings.flag("showName",true),showTime=settings.flag("showTime",true),darkMode=dark,
            stats=stats,statsHidden=settings.flag("statsHidden"),
            keepAliveMode=keepAlive,keepAliveActive=keepAliveActive,locationAuth=locationAuth,
            liveActivityAuthorized=liveAuthorized,liveActivityOutcome=liveOutcome,appGroupAvailable=appGroupOk)
    }
    private suspend fun bootstrap(f: Frame?) {
        if (state.value.loaded) return
        val saved=call(buildJsonObject { put("readOnly",true) },f)
        persistedOwner=saved["owner"] as? JsonObject
        val savedOwner=persistedOwner
        val expected=f?.let { owner(it) }
        val sameOwner=savedOwner!=null && expected!=null &&
            savedOwner.text("accountHash")==expected.text("accountHash") &&
            savedOwner.text("accountVINHash")==expected.text("accountVINHash")
        if (savedOwner!=null && !sameOwner) {
            // Native clear invalidates the owner first, even if later Keychain cleanup fails.
            apply(call(buildJsonObject { put("clear",true) },f))
            persistedOwner=null
        } else {
            // Preserve same-owner display preferences; background credentials need fresh consent.
            apply(call(buildJsonObject { put("revokeCredential",true) },f))
        }
    }
    private suspend fun transition(f: Frame?) {
        if (attached && identity==f) return
        mutablePending.value=null; consumed.clear()
        val saved=persistedOwner
        if (!attached && f!=null && saved!=null) {
            val candidate=saved.text("scopeID")
            val expected=owner(f)
            if (candidate.length in 16..96 && candidate.all { it.isLetterOrDigit() || it=='_' || it=='-' }
                && saved.text("accountHash")==expected.text("accountHash")
                && saved.text("accountVINHash")==expected.text("accountVINHash")) {
                scopeID=candidate; identity=f; attached=true; persistedOwner=null
                return
            }
        }
        // A real identity change revokes the former account before publishing its successor.
        val reply=call(buildJsonObject { put("clear",true) },f)
        apply(reply)
        identity=f; attached=true; persistedOwner=null
        scopeID=appPlatform.randomId().replace("-", "").takeIf { it.length in 16..96 && it.all { c -> c.isLetterOrDigit() || c=='_' } }
            ?: failure("SURFACE_RANDOM_ID")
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
            val f=frame(); bootstrap(f); transition(f); block(f)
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
    private fun currentChargingHint(): Boolean? {
        val s = repository.state.value
        val bat = s.responses["battery_info"]?.takeIf { it.ok }?.obj()
        val cell = (bat?.get("batteryInfoList") as? JsonArray)?.firstOrNull() as? JsonObject ?: bat
        val home = s.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
        fun parse(obj: JsonObject?): Boolean? {
            if (obj == null) return null
            (obj["charging"] as? JsonPrimitive)?.booleanOrNull?.let { return it }
            for (k in listOf("chargeState", "chargeStatus", "chargingStatus")) {
                val n = (obj[k] as? JsonPrimitive)?.doubleOrNull
                if (n == 1.0) return true
                if (n == 0.0) return false
            }
            return null
        }
        return parse(cell) ?: parse(home)
    }
    public suspend fun synchronize(): SystemSurfacesResult = transact { f ->
        if (state.value.enabled) {
            publish(f,state.value)
        } else {
            val charging = currentChargingHint()
            if (charging != null && state.value.keepAliveMode != "off") {
                apply(call(buildJsonObject {
                    put("readOnly", true)
                    put("chargingHint", charging)
                }, f))
            }
        }
    }
    public suspend fun setKeepAliveMode(mode: String): SystemSurfacesResult = transact { f ->
        if (mode !in keepAliveModes) failure("INVALID_SETTINGS")
        val charging = currentChargingHint()
        val reply = call(buildJsonObject {
            put("keepAliveMode", mode)
            if (charging != null) put("chargingHint", charging)
        }, f)
        apply(reply)
    }
    public suspend fun setEnabled(enabled: Boolean, expectedAccountEpoch: Long? = null,
        expectedVehicleEpoch: Long? = null): SystemSurfacesResult = transact(expectedAccountEpoch,expectedVehicleEpoch) { f ->
        if (!enabled) {
            apply(call(buildJsonObject { put("clear",true) },f))
        } else publish(f,state.value.copy(enabled=true,backgroundRefresh=false))
    }
    public suspend fun setPresentation(liveVehicle: Boolean, liveCharging: Boolean, showName: Boolean,
        showTime: Boolean, darkMode: Int, stats: List<String>, statsHidden: Boolean): SystemSurfacesResult = transact { f ->
        if (darkMode !in -1..1 || stats.size>6 || stats.distinct().size!=stats.size || stats.any { it !in statFields }) failure("INVALID_SETTINGS")
        publish(f,state.value.copy(liveVehicle=liveVehicle,liveCharging=liveCharging,showName=showName,
            showTime=showTime,darkMode=darkMode,stats=stats.toList(),statsHidden=statsHidden))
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
        return synchronize()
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
    private suspend fun publish(f: Frame?, desired: SystemSurfacesState, approved: Boolean=false) {
        val payload=buildJsonObject {
            put("configuration",configuration(desired))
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
            put("stats",JsonArray(s.stats.map(::JsonPrimitive))); put("statsHidden",s.statsHidden)
        })
    }
    private fun snapshot(f: Frame): JsonObject {
        val s=repository.state.value; val status=s.status ?: failure("NO_SURFACE_DATA")
        val now=appPlatform.nowMillis(); val at=status.observedAt
        if (!current(f) || at<946_684_800_000L || at>now+30_000 || now-at>=900_000) failure("SURFACE_DATA_EXPIRED")
        return buildJsonObject {
            put("version",1); put("owner",owner(f)); put("capturedAt",at); put("expiresAt",at+900_000)
            put("vehicle",SurfaceSnapshotSanitizer.vehicle(s,at,now))
        }
    }
    /** Mailbox only prepares a one-use repository ticket. Only the application's confirmation UI may send it. */
    public suspend fun consumePendingAction(): PendingSurfaceAction? = actionMutex.withLock {
        consumeActionLocked()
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
                if (id.isBlank() || consumed.contains(id)) return null
                if (consumed.size>=256) consumed.clear()
                consumed+=id
                if (frame()!=null) refresh()
                return PendingSurfaceAction(id,action,"",created)
            }
            if (!state.value.enabled) return null
            val f=frame() ?: return null
            val expires=(json["expiresAt"] as? JsonPrimitive)?.longOrNull ?: return null
            val now=appPlatform.nowMillis()
            if (identity!=f || json.text("ownerID")!=ownerID(f) || (json["requiresConfirmation"] as? JsonPrimitive)?.booleanOrNull!=true ||
                id.isBlank() || id.length>128 || consumed.contains(id) || created>now+30_000 || created<now-120_000 || expires<=now || expires>created+120_000) return null
            if (consumed.size>=256) return null
            consumed+=id
            val result=PendingSurfaceAction(id,action,json.text("ownerID"),created)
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
        public val keepAliveModes: Set<String> = setOf("off", "charging", "always")
        public val statFields: Set<String> = setOf("today","last","duration","total","soc","range","voltage","current","power","chargeState","fullAt","charged","tireFront","tireRear","tirePair","tireTempFront","tireTempRear","integral","unread")
    }
}
