package io.github.lswlc33.zeehocoui.data

import io.github.lswlc33.zeehocoui.vehicle.settings.*
import io.github.lswlc33.zeehocoui.ui.home.homeRideMonthResponseKey
import io.github.lswlc33.zeehocoui.ui.home.homeRideRequiredMonths
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** StateFlow is the sole published state. No constructor/load method sends requests or imports accounts. */
public class AppRepository(
    private val store: SecureAppStore, private val platform: AppPlatform, private val transport: AppTransport,
) {
    private val mutex = Mutex()
    private val authentication = Mutex()
    private val mutableState = MutableStateFlow(AppState())
    public val state: StateFlow<AppState> = mutableState.asStateFlow()
    private var initialized = false
    private var storageBroken = false
    private var refreshSequence = 0L
    private var homeRideSequence = 0L
    private val verifiedRoutes = mutableSetOf<String>()
    private val imports = mutableMapOf<String, PendingImport>()
    private val controls = mutableMapOf<String, Pair<AppControlTicket, Frame>>()
    // Proof is in-memory only. A restored empty vehicle cache is not a successful live empty list.
    private val settingsRouteState = MutableStateFlow<Set<String>>(emptySet())
    private class SettingsReceipt(
        val repository: AppRepository, val frame: Frame, val identity: VehicleSettingsIdentity,
        val capturedAt: Long, val expiresAt: Long,
    ) : VehicleSettingsReceipt {
        override fun toString(): String = "VehicleSettingsReceipt(redacted)"
    }
    private var controlPending = false

    private data class Frame(val accountEpoch: Long, val vehicleEpoch: Long, val account: AppAccount?, val vehicle: AppVehicle?, val owner: AppAccount?)
    private data class Verified(val token: String, val uid: String, val vehicles: JsonArray)
    private data class PendingImport(val rows: List<AppAccountCodec.Entry>, val frame: Frame, val expiresAt: Long)

    public suspend fun load() {
        mutex.withLock {
            if (initialized) return
            try {
                val raw = store.read()
                val restored = if (raw == null) AppState(accountsLoaded=true) else AppSnapshotCodec.decode(raw)
                mutableState.value = restored.copy(accountEpoch=1,vehicleEpoch=1)
                storageBroken = false; initialized = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                storageBroken = true; initialized = false
                mutableState.value = mutableState.value.copy(error=storageReadFailureCode(failure),accountsLoaded=false)
            }
        }
    }

    private suspend fun ensureLoaded() {
        load()
        if (storageBroken) fail("STORAGE_UNAVAILABLE")
    }
    private fun frameLocked(): Frame {
        val s=state.value
        return Frame(s.accountEpoch,s.vehicleEpoch,s.account,s.vehicle,s.accounts.firstOrNull { it.id==s.vehicle?.ownerAccountId })
    }
    private fun currentLocked(f: Frame, vehicle: Boolean = true): Boolean {
        val s=state.value
        return s.accountEpoch==f.accountEpoch && (!vehicle || s.vehicleEpoch==f.vehicleEpoch) && s.account==f.account &&
            (!vehicle || (s.vehicle?.vin==f.vehicle?.vin && s.vehicle?.ownerAccountId==f.vehicle?.ownerAccountId &&
                s.accounts.firstOrNull { it.id==f.owner?.id }==f.owner))
    }
    private fun requireCurrent(f: Frame, vehicle: Boolean = true) { if (!currentLocked(f,vehicle)) fail("STALE_RESULT") }

    private suspend fun <T> operation(f: Frame? = null, relevant: () -> Boolean = { true }, block: suspend () -> T): T {
        ensureLoaded()
        val captured=f ?: mutex.withLock { frameLocked() }
        try { return block() }
        catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            mutex.withLock { if (currentLocked(captured) && relevant()) mutableState.value=state.value.copy(error="REQUEST_TIMEOUT",busy=false,vehicleListRefreshing=false) }
            fail("REQUEST_TIMEOUT")
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { mutex.withLock {
                if (currentLocked(captured) && relevant()) mutableState.value=state.value.copy(error="CANCELLED",busy=false,vehicleListRefreshing=false)
            } }
            throw cancelled
        } catch (failure: Exception) {
            val safe=(failure as? AppFailure)?.code ?: "OPERATION_FAILED"
            mutex.withLock { if (safe!="STALE_RESULT" && currentLocked(captured) && relevant()) mutableState.value=state.value.copy(error=safe,busy=false,vehicleListRefreshing=false) }
            throw if (failure is AppFailure) failure else AppFailure(safe)
        }
    }

    /** Caller holds mutex. NonCancellable makes a successful platform write and state publication one commit. */
    private suspend fun commitLocked(next: AppState) {
        currentCoroutineContext().ensureActive()
        val text=AppSnapshotCodec.encode(next)
        withContext(NonCancellable) {
            try { store.write(text) } catch (_: Exception) { fail("STORAGE_WRITE") }
            mutableState.value=next
        }
    }
    private fun advanced(s: AppState): AppState = s.copy(accountEpoch=state.value.accountEpoch+1,
        vehicleEpoch=state.value.vehicleEpoch+1,responses=emptyMap(),status=null,control=null,busy=false,
        vehicleListRefreshing=false,error="",failedAccountIds=emptySet())
    private fun clearAccountWork() { verifiedRoutes.clear(); settingsRouteState.value=emptySet(); imports.clear(); controls.clear(); refreshSequence++ }
    private fun choose(s: AppState): AppState {
        if (s.vehicle != null) return s
        val next=s.vehicles.firstOrNull { it.ownerAccountId==s.currentAccountId } ?: s.vehicles.firstOrNull()
        return s.copy(selectedVin=next?.vin.orEmpty(),selectedVehicleAccountId=next?.ownerAccountId.orEmpty())
    }

    public suspend fun selectAccount(id: String) = operation {
        ensureLoaded()
        mutex.withLock {
            val old=state.value
            if (old.accounts.none { it.id==id }) fail("ACCOUNT_NOT_FOUND")
            if (old.currentAccountId==id) return@withLock
            val target=old.vehicles.firstOrNull { it.ownerAccountId==id }
            val next=advanced(old.copy(currentAccountId=id,selectedVin=target?.vin.orEmpty(),selectedVehicleAccountId=target?.ownerAccountId.orEmpty()))
            commitLocked(next); clearAccountWork()
        }
    }

    public suspend fun selectVehicle(ownerId: String, vin: String) = operation {
        ensureLoaded()
        mutex.withLock {
            val s=state.value
            if (s.vehicles.none { it.ownerAccountId==ownerId && it.vin==vin }) fail("VEHICLE_NOT_FOUND")
            if (s.selectedVin==vin && s.selectedVehicleAccountId==ownerId) return@withLock
            commitLocked(s.copy(selectedVin=vin,selectedVehicleAccountId=ownerId,vehicleEpoch=s.vehicleEpoch+1,
                responses=emptyMap(),status=null,control=null,busy=false,error="",vehicleListRefreshing=false))
            controls.clear(); imports.clear(); refreshSequence++
        }
    }

    public suspend fun removeAccount(id: String) = operation {
        ensureLoaded()
        mutex.withLock {
            val s=state.value
            if (s.accounts.none { it.id==id }) fail("ACCOUNT_NOT_FOUND")
            val accounts=s.accounts.filterNot { it.id==id }
            val candidate=s.copy(accounts=accounts,currentAccountId=s.currentAccountId.takeIf { it!=id } ?: accounts.firstOrNull()?.id.orEmpty(),
                vehicles=s.vehicles.filterNot { it.ownerAccountId==id },history=s.history.filterNot { it.accountId==id || it.ownerAccountId==id })
            commitLocked(advanced(choose(candidate))); clearAccountWork()
        }
    }

    public suspend fun setMapVisible(visible: Boolean) = operation {
        ensureLoaded(); mutex.withLock { if (state.value.mapVisible!=visible) commitLocked(state.value.copy(mapVisible=visible,error="")) }
    }

    public suspend fun exportAccounts(): String = operation {
        ensureLoaded(); mutex.withLock { AppAccountCodec.encode(state.value.accounts) }
    }

    /** Explicit preflight only. No network/storage effects; ticket is one-use, expires in two minutes. */
    public suspend fun importAccounts(text: String): AppImportPreview = operation {
        ensureLoaded()
        val rows=AppAccountCodec.decode(text)
        mutex.withLock {
            val id=newId(); val expires=platform.nowMillis()+120_000
            imports.clear(); imports[id]=PendingImport(rows,frameLocked(),expires)
            AppImportPreview(id,rows.size,expires)
        }
    }

    /** Only invoke after the user confirms the preview. Every token/UID is verified before one durable commit. */
    public suspend fun confirmImport(ticketId: String) {
        ensureLoaded()
        val pending=mutex.withLock { imports.remove(ticketId) ?: fail("CONFIRMATION_REQUIRED") }
        operation(pending.frame) {
            if (platform.nowMillis()>=pending.expiresAt) fail("CONFIRMATION_EXPIRED")
            if (!authentication.tryLock()) fail("AUTH_BUSY")
            try {
                mutex.withLock { requireCurrent(pending.frame) }
                val verified=pending.rows.map { verify(it.token,it.userid,pending.frame) }
                saveVerified(verified,pending.frame,"")
            } finally { authentication.unlock() }
        }
    }

    public suspend fun addToken(tokenInput: String, userId: String = "", name: String = "") = operation {
        ensureLoaded()
        val token=AppCredentials.extractToken(tokenInput) ?: fail("TOKEN_INVALID")
        if (userId.isNotEmpty() && !AppCredentials.validUid(userId)) fail("USERID_INVALID")
        if (name.length>80 || name.any { it.code<32 || it.code==127 }) fail("ACCOUNT_NAME")
        if (!authentication.tryLock()) fail("AUTH_BUSY")
        try {
            val f=mutex.withLock { frameLocked() }
            operation(f) { saveVerified(listOf(verify(token,userId.takeIf { it.isNotEmpty() },f)),f,name.trim()) }
        } finally { authentication.unlock() }
    }

    private suspend fun verify(token: String, expectedUid: String?, f: Frame): Verified = withTimeout(16_000) {
        coroutineScope {
            val list=async { withTimeoutOrNull(8_000) { request("vehicle_list",token,f) } ?: fail("AUTH_TIMEOUT") }
            var uid: String?=null
            for (id in listOf("account_uid_like","account_uid_favorite","account_uid_activity")) {
                val reply=withTimeoutOrNull(4_000) { request(id,token,f) } ?: continue
                if (reply.auth) fail("AUTH_EXPIRED")
                if (reply.ok) uid=(reply.obj()["ps0004_01_004_VO"] as? JsonObject)?.text("id")
                    ?.takeIf { AppCredentials.validUid(it) && it!="0" }
                if (uid!=null) break
            }
            val identity=uid ?: fail("AUTH_IDENTITY")
            if (expectedUid!=null && expectedUid!=identity) fail("AUTH_IDENTITY_MISMATCH")
            val vehicles=list.await()
            if (vehicles.auth) fail("AUTH_EXPIRED")
            if (!vehicles.ok) fail(if (vehicles.code=="NETWORK_TIMEOUT") "AUTH_TIMEOUT" else "AUTH_VEHICLES")
            val array=vehicles.data as? JsonArray ?: fail("AUTH_VEHICLES")
            parseVehicles(array,"verification")
            Verified(token,identity,array)
        }
    }

    private suspend fun saveVerified(entries: List<Verified>, f: Frame, name: String) {
        mutex.withLock {
            requireCurrent(f)
            val old=state.value; val accounts=old.accounts.toMutableList(); var vehicles=old.vehicles
            for (entry in entries) {
                if (accounts.any { it.token==entry.token && it.userid!=entry.uid }) fail("ACCOUNT_CONFLICT")
                val existing=accounts.firstOrNull { it.userid==entry.uid }
                val account=existing?.copy(token=entry.token,name=name.ifEmpty { existing.name })
                    ?: AppAccount("a_"+newId(),entry.token,entry.uid,name)
                if (existing==null) accounts+=account else accounts[accounts.indexOf(existing)]=account
                if (accounts.size>AppAccountCodec.MAX_ACCOUNTS) fail("ACCOUNT_LIMIT")
                vehicles=vehicles.filterNot { it.ownerAccountId==account.id }+parseVehicles(entry.vehicles,account.id)
            }
            val next=advanced(choose(old.copy(accounts=accounts,vehicles=vehicles,
                currentAccountId=old.currentAccountId.ifEmpty { accounts.firstOrNull()?.id.orEmpty() })))
            commitLocked(next); clearAccountWork()
            for (entry in entries) accounts.firstOrNull { it.userid==entry.uid }?.let { verifiedRoutes+=it.id }
            settingsRouteState.value=verifiedRoutes.toSet()
        }
    }

    public suspend fun refresh() {
        ensureLoaded()
        val start=mutex.withLock {
            val s=state.value
            if (s.accounts.isEmpty()) { mutableState.value=s.copy(busy=false,vehicleListRefreshing=false,error=""); return }
            val serial=++refreshSequence
            settingsRouteState.value=emptySet()
            mutableState.value=s.copy(busy=true,vehicleListRefreshing=true,error="")
            Triple(frameLocked(),serial,s.accounts)
        }
        val f=start.first; val serial=start.second
        operation(f,relevant={ serial==refreshSequence }) {
            try {
                withTimeout(25_000) {
                    val replies=coroutineScope { start.third.map { a -> async { a to request("vehicle_list",a.token,f) } }.awaitAll() }
                    val nextFrame=mutex.withLock {
                        requireCurrent(f); if (serial!=refreshSequence) fail("STALE_RESULT")
                        var vehicles=state.value.vehicles
                        val failed=mutableSetOf<String>()
                        for ((account,reply) in replies) {
                            if (reply.ok && reply.data is JsonArray) {
                                val parsed=parseVehicles(reply.data,account.id)
                                vehicles=vehicles.filterNot { it.ownerAccountId==account.id }+parsed
                                verifiedRoutes+=account.id
                            } else { failed+=account.id; verifiedRoutes-=account.id }
                        }
                        val s=state.value
                        var next=choose(s.copy(vehicles=vehicles,failedAccountIds=failed,vehicleListRefreshing=false,
                            error=if (failed.isEmpty()) "" else if (replies.any { it.second.auth }) "AUTH_EXPIRED" else "VEHICLE_LIST_FAILED"))
                        if (next.selectedVin!=s.selectedVin || next.selectedVehicleAccountId!=s.selectedVehicleAccountId) {
                            next=next.copy(vehicleEpoch=s.vehicleEpoch+1,responses=emptyMap(),status=null,control=null)
                            controls.clear(); imports.clear()
                        }
                        commitLocked(next)
                        settingsRouteState.value=verifiedRoutes.toSet()
                        frameLocked()
                    }
                    val readIds=buildList {
                        if (nextFrame.account!=null) { add("user_info"); add("integral_total") }
                        if (nextFrame.vehicle!=null && nextFrame.owner?.id in verifiedRoutes) { add("vehicle_home"); add("battery_info"); add("vehicle_set_info"); add("ride_home"); add("ota_records") }
                    }
                    val details=coroutineScope { readIds.map { id -> async {
                        val endpoint=AppEndpoints.all.getValue(id)
                        val account=if (endpoint.vehicle) nextFrame.owner else nextFrame.account
                        id to request(id,account?.token ?: fail("NO_ACCOUNT"),nextFrame)
                    } }.awaitAll().toMap() }
                    mutex.withLock {
                        requireCurrent(nextFrame); if (serial!=refreshSequence) fail("STALE_RESULT")
                        val s=state.value
                        val battery=details["battery_info"]?.takeIf { it.ok }?.obj()
                        val home=details["vehicle_home"]?.takeIf { it.ok }?.obj()
                        val homeAt=details["vehicle_home"]?.takeIf { it.ok }?.receivedAt?.takeIf { it>0 }
                        val batteryAt=details["battery_info"]?.takeIf { it.ok }?.receivedAt?.takeIf { it>0 }
                        val at=listOfNotNull(homeAt,batteryAt).maxOrNull() ?: platform.nowMillis()
                        val status=if (battery==null && home==null) null else status(home,battery,at)
                        val history=appendHistory(s,nextFrame,home,battery,homeAt,batteryAt)
                        val error=s.error.ifEmpty { details.values.firstOrNull { !it.ok }?.let { if (it.auth) "AUTH_EXPIRED" else it.code.ifEmpty { "READ_FAILED" } }.orEmpty() }
                        commitLocked(s.copy(responses=details,status=status,history=history,updatedAt=at,busy=false,error=error))
                    }
                }
            } finally {
                withContext(NonCancellable) { mutex.withLock {
                    if (serial==refreshSequence) mutableState.value=state.value.copy(busy=false,vehicleListRefreshing=false)
                } }
            }
        }
    }

    /** The Home host supplies its local date; only the months intersecting those seven days are read. */
    public suspend fun refreshHomeRideMonths(today: String) {
        val months = homeRideRequiredMonths(today)
        if (months.isEmpty()) return
        ensureLoaded()
        val (frame, serial, rideSerial) = mutex.withLock {
            val frame = frameLocked()
            if (frame.vehicle == null || frame.owner?.id !in verifiedRoutes) return
            Triple(frame, refreshSequence, ++homeRideSequence)
        }
        fun guard() { if (serial != refreshSequence || rideSerial != homeRideSequence) fail("STALE_RESULT") }
        val replies = coroutineScope { months.map { month -> async {
            homeRideMonthResponseKey(month) to request("ride_month", frame.owner?.token ?: fail("NO_ACCOUNT"), frame,
                guard = ::guard, queryOverride = mapOf("month" to month.replace('-', '.')))
        } }.awaitAll().toMap() }
        mutex.withLock {
            requireCurrent(frame); guard(); currentCoroutineContext().ensureActive()
            mutableState.value = state.value.copy(responses = state.value.responses.filterKeys { !it.startsWith("ride_month:") } + replies)
        }
    }

    private suspend fun captureMediaFrame(isCurrent: (() -> Boolean)?): Frame = mutex.withLock {
        if (isCurrent != null && !isCurrent()) fail("STALE_RESULT")
        val f=frameLocked()
        if (f.account==null) fail("NO_ACCOUNT")
        if (f.vehicle==null) fail("NO_VEHICLE")
        if (f.owner==null) fail("VEHICLE_OWNER_MISSING")
        f
    }

    /** Load custom audio using the selected owner account and discard late identity results. */
    public suspend fun loadCustomAudio(
        settingFlag: String = "1", vehicleAction: String = "", isCurrent: (() -> Boolean)? = null,
    ): AppReply {
        ensureLoaded()
        if (settingFlag.length > 32 || vehicleAction.length > 128 ||
            settingFlag.any { it.code < 32 } || vehicleAction.any { it.code < 32 }) fail("MEDIA_QUERY_INVALID")
        val f=captureMediaFrame(isCurrent)
        return operation(f) {
            fun guard() {
                requireCurrent(f)
                if (isCurrent != null && !isCurrent()) fail("STALE_RESULT")
            }
            val reply=request("custom_audio_list",f.owner!!.token,f,guard=::guard,
                queryOverride=mapOf("settingFlag" to settingFlag,"vehicleAction" to vehicleAction))
            mutex.withLock {
                guard()
                mutableState.value=state.value.copy(responses=state.value.responses+("custom_audio_list" to reply))
            }
            reply
        }
    }

    /** Delete one custom audio item and publish success only after a fresh list confirms its absence. */
    public suspend fun deleteCustomAudio(audioId: String, isCurrent: (() -> Boolean)? = null): AppReply {
        ensureLoaded()
        if (!Regex("[0-9]{1,30}").matches(audioId) || audioId.all { it=='0' }) fail("MEDIA_AUDIO_ID_INVALID")
        val f=captureMediaFrame(isCurrent)
        return operation(f) {
            fun guard() {
                requireCurrent(f)
                if (isCurrent != null && !isCurrent()) fail("STALE_RESULT")
            }
            val deleted=request("custom_audio_delete",f.owner!!.token,f,
                body=buildJsonObject {
                    put("vinNo",f.vehicle!!.vin); put("audioId",audioId); put("cacheAudioId","")
                },guard=::guard)
            if (!deleted.ok) {
                mutex.withLock { guard(); mutableState.value=state.value.copy(responses=state.value.responses+("custom_audio_delete" to deleted)) }
                return@operation deleted
            }
            val listed=request("custom_audio_list",f.owner!!.token,f,guard=::guard)
            val present=customAudioContains(listed.data,audioId)
            mutex.withLock {
                guard()
                mutableState.value=state.value.copy(responses=state.value.responses+
                    ("custom_audio_list" to listed)+("custom_audio_delete" to deleted))
            }
            if (!listed.ok || present != false) AppReply(ok=false,code="DELETE_UNVERIFIED",data=listed.data,
                http=listed.http,auth=listed.auth,requestAt=deleted.requestAt,receivedAt=listed.receivedAt)
            else deleted
        }
    }

    /** Only known command bodies below are supported; no general arbitrary write API exists. */
    public suspend fun prepareControl(action: String): AppControlTicket = operation {
        ensureLoaded()
        if (action !in setOf("horn","seat","loud")) fail("UNSUPPORTED_ACTION")
        mutex.withLock {
            val f=frameLocked(); val vehicle=f.vehicle ?: fail("NO_VEHICLE")
            val owner=f.owner ?: fail("VEHICLE_OWNER_MISSING")
            if (owner.id !in verifiedRoutes) fail("VEHICLE_VERIFICATION_REQUIRED")
            if (controlPending) fail("CONTROL_PENDING")
            val ticket=AppControlTicket(newId(),action,owner.id,vehicle.vin,f.accountEpoch,f.vehicleEpoch,platform.nowMillis()+30_000)
            controls.clear(); controls[ticket.id]=ticket to f
            mutableState.value=state.value.copy(control=AppControlResult(action,"PREPARED"),error="")
            ticket
        }
    }

    public suspend fun confirmControl(ticketId: String): AppControlResult {
        ensureLoaded()
        val captured=mutex.withLock {
            val pair=controls.remove(ticketId) ?: fail("CONFIRMATION_REQUIRED")
            requireCurrent(pair.second)
            if (platform.nowMillis()>=pair.first.expiresAt) fail("CONFIRMATION_EXPIRED")
            if (controlPending) fail("CONTROL_PENDING")
            if (pair.first.ownerAccountId !in verifiedRoutes) fail("VEHICLE_VERIFICATION_REQUIRED")
            controlPending=true
            pair
        }
        val ticket=captured.first; val f=captured.second
        var sent=false; var accepted=false
        suspend fun publish(result: AppControlResult) { mutex.withLock { if (currentLocked(f)) mutableState.value=state.value.copy(control=result,error=result.error) } }
        try {
            return withTimeout(25_000) {
                val owner=f.owner ?: fail("VEHICLE_OWNER_MISSING")
                val vin=f.vehicle?.vin ?: fail("NO_VEHICLE")
                mutex.withLock { requireCurrent(f); currentCoroutineContext().ensureActive(); sent=true }
                publish(AppControlResult(ticket.action,"SENDING",sent=true))
                val reply=when (ticket.action) {
                    "horn" -> {
                        val point=buildJsonObject {
                            put("eventId",11631)
                            put("param",buildJsonObject { put("vinNo",vin); put("functionCode","LOUDLY_SEARCH_CAR"); put("type","LOW") }.toString())
                            put("uuid",""); put("zeehoParamTypeBO",JsonNull)
                        }
                        val first=request("car_cmd",owner.token,f,point)
                        if (!first.ok) first else request("car_horn",owner.token,f)
                    }
                    "seat" -> request("set_property2",owner.token,f,buildJsonObject {
                        put("commond","28"); put("commondParam","1"); put("relatedFunctions",JsonNull); put("vcu",vin); put("version","v2")
                    })
                    "loud" -> request("car_ctrl_v2",owner.token,f,buildJsonObject { put("param","4"); put("vin",vin) })
                    else -> fail("UNSUPPORTED_ACTION")
                }
                accepted=reply.ok
                publish(AppControlResult(ticket.action,"READING_BACK",sent=true,accepted=accepted))
                val readback=request(if (ticket.action=="seat") "vehicle_set_info" else "vehicle_home",owner.token,f)
                val unknown=(!reply.ok && reply.http==0) || !readback.ok
                val result=AppControlResult(ticket.action,if (unknown) "OUTCOME_UNKNOWN" else if (accepted) "ACKNOWLEDGED" else "FAILED",
                    sent=true,accepted=accepted,readback=readback,error=when { unknown -> "CONTROL_OUTCOME_UNKNOWN"; !accepted -> reply.code.ifEmpty { "CONTROL_REJECTED" }; else -> "" })
                mutex.withLock {
                    requireCurrent(f)
                    val readId=if (ticket.action=="seat") "vehicle_set_info" else "vehicle_home"
                    mutableState.value=state.value.copy(control=result,error=result.error,responses=state.value.responses+(readId to readback))
                }
                result
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { publish(AppControlResult(ticket.action,if (sent) "OUTCOME_UNKNOWN" else "FAILED",sent,accepted,error=if (sent) "CONTROL_OUTCOME_UNKNOWN" else "CANCELLED")) }
            throw cancelled
        } catch (failure: Exception) {
            val result=AppControlResult(ticket.action,if (sent) "OUTCOME_UNKNOWN" else "FAILED",sent,accepted,
                error=if (sent) "CONTROL_OUTCOME_UNKNOWN" else (failure as? AppFailure)?.code ?: "CONTROL_FAILED")
            publish(result); return result
        } finally { withContext(NonCancellable) { mutex.withLock { controlPending=false } } }
    }

    private suspend fun request(
        id: String, token: String, f: Frame, body: JsonObject? = null,
        guard: () -> Unit = {}, queryOverride: Map<String, String> = emptyMap(),
    ): AppReply {
        currentCoroutineContext().ensureActive()
        val endpoint=AppEndpoints.all[id] ?: fail("ENDPOINT_UNKNOWN")
        mutex.withLock { requireCurrent(f); guard(); currentCoroutineContext().ensureActive() }
        val path=endpoint.path.replace("{vin}",f.vehicle?.vin.orEmpty()).replace("{uid}",encodePath(f.account?.userid.orEmpty()))
        val query=when (id) {
            "ride_home", "ota_records" -> mapOf("vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")))
            "ride_month" -> mapOf("vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")),
                "month" to (queryOverride["month"] ?: fail("MONTH_REQUIRED")))
            "vehicle_set_items" -> mapOf("homepageInvoke" to "1", "vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")))
            "custom_audio_list" -> mapOf("vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")),
                "settingFlag" to queryOverride["settingFlag"].orEmpty().ifEmpty { "1" },
                "vehicleAction" to queryOverride["vehicleAction"].orEmpty())
            "charge_power_options" -> mapOf("flag" to "0", "vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")))
            else -> emptyMap()
        }
        currentCoroutineContext().ensureActive()
        guard()
        val result=try { transport.execute(AppRequest(id,path,token,query,endpoint.method,body)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { AppReply(code="NETWORK",receivedAt=platform.nowMillis()) }
        currentCoroutineContext().ensureActive()
        mutex.withLock {
            requireCurrent(f); guard(); currentCoroutineContext().ensureActive()
            if (result.auth) {
                val rejected=state.value.accounts.filter { it.token==token }.map { it.id }.toSet()
                verifiedRoutes.removeAll(rejected)
                settingsRouteState.value=settingsRouteState.value-rejected
                controls.entries.removeAll { it.value.first.ownerAccountId in rejected }
            }
        }
        return result
    }

    /** Shared settings owns its page coroutine; creating a port only projects local state. */
    public fun vehicleSettingsPort(scope: CoroutineScope, onOpen: (String) -> Unit): VehicleSettingsPort {
        val repository=this
        return object : VehicleSettingsPort {
            override val state: StateFlow<VehicleSettingsState> = combine(repository.state, settingsRouteState) { current, routes ->
                current to routes
            }.map { (current, routes) -> settingsState(current, routes) }
                .stateIn(scope, SharingStarted.Eagerly, settingsState(repository.state.value, settingsRouteState.value))

            override suspend fun captureReceipt(identity: VehicleSettingsIdentity): VehicleSettingsReceipt? {
                currentCoroutineContext().ensureActive()
                return mutex.withLock {
                    if (!settingsWritable(identity)) return@withLock null
                    val now=platform.nowMillis()
                    SettingsReceipt(repository, frameLocked(), identity, now, now+30_000)
                }
            }

            override fun validReceipt(identity: VehicleSettingsIdentity, receipt: VehicleSettingsReceipt): Boolean =
                validSettingsReceipt(identity, receipt)

            override suspend fun call(
                action: String, identity: VehicleSettingsIdentity, receipt: VehicleSettingsReceipt?,
                values: Map<String, String>, body: JsonObject?, isCurrent: () -> Boolean,
            ): VehicleSettingsReply {
                currentCoroutineContext().ensureActive()
                val endpoint=AppEndpoints.all[action] ?: fail("ENDPOINT_UNKNOWN")
                val write=endpoint.method!="GET"
                if (!endpoint.vehicle || (write && body==null)) fail("UNSUPPORTED_SETTING_ACTION")
                if (!write && action !in setOf("vehicle_set_items", "vehicle_set_info", "vehicle_home", "charge_power_options"))
                    fail("UNSUPPORTED_SETTING_ACTION")
                val allowed=if (action=="charge_power_options") mapOf("flag" to "0") else emptyMap()
                if (values.any { (key,value) -> allowed[key]!=value } || !write && body!=null) fail("SETTING_REQUEST_INVALID")
                val captured=mutex.withLock {
                    if (!isCurrent() || settingsIdentity(repository.state.value)!=identity) fail("STALE_RESULT")
                    val f=frameLocked()
                    if (!repository.state.value.accountsLoaded || f.account==null) fail("NO_ACCOUNT")
                    if (f.vehicle==null) fail("NO_VEHICLE")
                    if (f.owner==null) fail("VEHICLE_OWNER_MISSING")
                    if (write && (receipt==null || !validSettingsReceipt(identity,receipt))) fail("CONFIRMATION_REQUIRED")
                    f
                }
                val safeBody=if (write) mutex.withLock {
                    requireCurrent(captured)
                    AppVehicleSettingsBody.validate(action,body,captured.vehicle!!.vin,repository.state.value)
                } else null
                fun guard() {
                    requireCurrent(captured)
                    if (!isCurrent() || settingsIdentity(repository.state.value)!=identity) fail("STALE_RESULT")
                    if (receipt!=null && !validSettingsReceipt(identity,receipt)) fail("CONFIRMATION_EXPIRED")
                    if (write && !settingsWritable(identity)) fail("VEHICLE_VERIFICATION_REQUIRED")
                }
                val reply=request(action,captured.owner!!.token,captured,safeBody,::guard)
                currentCoroutineContext().ensureActive()
                mutex.withLock {
                    requireCurrent(captured)
                    if (!isCurrent() || settingsIdentity(repository.state.value)!=identity) fail("STALE_RESULT")
                    if (!reply.auth) guard()
                    // Publish only fresh reads. A write acknowledgement is never a fabricated readback.
                    if (!write) mutableState.value=repository.state.value.copy(
                        responses=repository.state.value.responses+(action to reply))
                }
                return VehicleSettingsReply(reply.ok,reply.data,reply.code,reply.auth)
            }

            override fun open(destination: String) {
                val now=repository.state.value
                if (!now.accountsLoaded || now.account==null || now.vehicle==null) return
                val known=CouiVehicleSettingCatalog.entries.any { it.destination==destination } ||
                    CouiVehicleSettingCatalog.entries.any { it.actionRef.destination==destination }
                if (known) onOpen(destination)
            }

            override suspend fun setLocal(
                key: String, value: String, identity: VehicleSettingsIdentity, receipt: VehicleSettingsReceipt,
            ): Boolean {
                currentCoroutineContext().ensureActive()
                // SecureAppStore has no settings preference contract. Do not pretend a volatile value was saved.
                if (!validSettingsReceipt(identity,receipt)) return false
                return false
            }
        }
    }

    private fun settingsIdentity(s: AppState): VehicleSettingsIdentity {
        val owner=s.accounts.firstOrNull { it.id==s.vehicle?.ownerAccountId }
        // Revisions are opaque epoch labels, never token/userid hashes or credentials.
        return VehicleSettingsIdentity(s.account?.id.orEmpty(),owner?.id.orEmpty(),s.vehicle?.vin.orEmpty(),
            s.accountEpoch,s.vehicleEpoch,
            if (s.account==null) "" else "account:"+s.accountEpoch,
            if (owner==null) "" else "owner:"+s.accountEpoch+":"+s.vehicleEpoch)
    }

    private fun settingsState(s: AppState, routes: Set<String>): VehicleSettingsState {
        val vehicle=s.vehicle
        val verified=vehicle!=null && vehicle.ownerAccountId in routes
        val preview=s.accountsLoaded && s.accounts.isEmpty()
        return VehicleSettingsState(identity=settingsIdentity(s),
            model=if (verified) appVehicleSettingsModel(s) else "",
            shared=vehicle?.shared==true, accountsLoaded=s.accountsLoaded, preview=preview,
            noVehicleConfirmed=preview,
            battery=s.responses["battery_info"]?.takeIf { it.ok }?.data as? JsonObject,
            local=mapOf("capability.localPreferences" to "unsupported"))
    }

    private fun settingsWritable(identity: VehicleSettingsIdentity): Boolean {
        val s=state.value
        return s.accountsLoaded && !s.vehicleListRefreshing && s.account!=null && s.vehicle!=null &&
            s.vehicle!!.ownerAccountId in settingsRouteState.value && settingsIdentity(s)==identity
    }

    private fun validSettingsReceipt(identity: VehicleSettingsIdentity, receipt: VehicleSettingsReceipt): Boolean {
        val captured=receipt as? SettingsReceipt ?: return false
        val now=platform.nowMillis()
        return captured.repository===this && captured.identity==identity && now>=captured.capturedAt &&
            now<captured.expiresAt && currentLocked(captured.frame) && settingsWritable(identity)
    }

    private fun customAudioContains(data: JsonElement?, target: String): Boolean? {
        val rows=data as? JsonArray ?: (data as? JsonObject)?.let { it["audioList"] as? JsonArray ?: it["list"] as? JsonArray } ?: return null
        for (element in rows) {
            val row=element as? JsonObject ?: return null
            val id=row.text("id").ifEmpty { row.text("audioId") }
            if (id==target) return true
        }
        return false
    }

    private fun parseVehicles(array: JsonArray, owner: String): List<AppVehicle> {
        if (array.size>200) fail("VEHICLE_LIMIT")
        val seen=mutableSetOf<String>()
        return array.mapNotNull { element ->
            val row=element as? JsonObject ?: fail("VEHICLE_FIELDS")
            val vin=row.text("vinNo").trim()
            if (!AppSnapshotCodec.validVin(vin)) fail("VEHICLE_FIELDS")
            if (!seen.add(vin)) null else AppVehicle(vin,row.text("vehicleName"),owner,row)
        }
    }
    // Match the production Android dashboard fields; never derive capacity or fill missing readings.
    private fun status(home: JsonObject?, battery: JsonObject?, at: Long): AppVehicleStatus = AppVehicleStatus(at,
        soc=listOfNotNull(home?.number("bmssoc"), battery?.let { batteryNumber(it,"soc") }).firstOrNull { it in 0.0..100.0 },
        voltage=listOfNotNull(battery?.number("voltage","bmsVoltage"),
            home?.number("voltage","bmsVoltage"), battery?.let { batteryNumber(it,"voltage") }).firstOrNull { it > 0.0 && it <= 300.0 },
        temperatureC=listOfNotNull(battery?.let { batteryNumber(it,"batteryTemp") }, battery?.number("temp"),
            home?.number("batteryTemp","temp")).firstOrNull { it != 0.0 && it in -50.0..150.0 },
        mileageKm=home?.number("totalRideMile","totalMileage","mileage")?.takeIf { it>=0 },
        raw=home ?: JsonObject(emptyMap()))
    private fun batteryNumber(battery: JsonObject, key: String): Double? = battery.number(key)
        ?: ((battery["batteryInfoList"] as? JsonArray)?.firstOrNull() as? JsonObject)?.number(key)
    private fun appendHistory(
        s: AppState, f: Frame, home: JsonObject?, battery: JsonObject?, homeAt: Long?, batteryAt: Long?,
    ): List<AppHistorySample> {
        val now=platform.nowMillis()
        val retained=s.history.filter { it.timeMs>=now-AppSnapshotCodec.RETENTION_MS && it.timeMs<=now+60_000 }
        val account=f.account ?: return retained; val vehicle=f.vehicle ?: return retained; val owner=f.owner ?: return retained
        val observations=linkedMapOf<Long,AppVehicleStatus>()
        fun observe(at: Long?, homeSource: JsonObject?, batterySource: JsonObject?) {
            if (at==null || at<=0 || at>now+60_000 || at<now-AppSnapshotCodec.RETENTION_MS) return
            observations[at]=status(homeSource,batterySource,at)
        }
        if (homeAt!=null && homeAt==batteryAt) observe(homeAt,home,battery)
        else { observe(homeAt,home,null); observe(batteryAt,null,battery) }
        val samples=observations.mapNotNull { (at,value) ->
            if (value.voltage==null && value.temperatureC==null && value.soc==null) null
            else AppHistorySample(account.id,owner.id,vehicle.vin,at,value.voltage,value.temperatureC,value.soc)
        }
        if (samples.isEmpty()) return retained
        val merged=(retained+samples).groupBy { listOf(it.accountId,it.ownerAccountId,it.vin,it.timeMs.toString()) }.values.map { rows ->
            val latest=rows.last()
            latest.copy(voltage=rows.mapNotNull { it.voltage }.lastOrNull(),temperatureC=rows.mapNotNull { it.temperatureC }.lastOrNull(),soc=rows.mapNotNull { it.soc }.lastOrNull())
        }
        return merged.sortedBy { it.timeMs }.takeLast(AppSnapshotCodec.MAX_HISTORY)
    }
    private fun newId(): String {
        val id=platform.randomId().replace("-","")
        if (!Regex("[A-Za-z0-9_]{16,64}").matches(id)) fail("RANDOM_ID")
        return id
    }
    private fun encodePath(value: String): String = value.encodeToByteArray().joinToString("") {
        val n=it.toInt() and 255
        if (n in 65..90 || n in 97..122 || n in 48..57 || n in listOf(45,46,95,126)) n.toChar().toString()
        else "%"+n.toString(16).uppercase().padStart(2,'0')
    }
}
