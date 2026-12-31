package io.github.lswlc33.zeehowebnext

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import io.github.lswlc33.zeehocoui.ui.home.homeRideMonthResponseKey
import io.github.lswlc33.zeehocoui.ui.home.homeRideRequiredMonths
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Native account/vehicle data owner. UI must confirm control() before invoking it.
 * A successful write is an API acknowledgement, not proof that the vehicle executed it.
 */
class CouiRepository internal constructor(context: Context, private val api: CouiTransport,
    private val refreshDeadlineMs: Long = 25_000, private val controlDeadlineMs: Long = 25_000) {
    constructor(context: Context) : this(context, CouiApi())
    private val app = context.applicationContext
    private val storage = CouiAccountStorage(app)
    private val mutex = Mutex()
    private val mutation = Mutex()
    private val authAttempt = Mutex()
    private val vehicleListRefresh = Mutex()
    private val authScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var authHydration: Job? = null
    private val mutableState = MutableStateFlow(CouiState())
    val state: StateFlow<CouiState> = mutableState.asStateFlow()
    private val mutableControlRequests = MutableStateFlow<Set<CouiRemoteControlPolicy.Request>>(emptySet())
    internal val controlRequests: StateFlow<Set<CouiRemoteControlPolicy.Request>> = mutableControlRequests.asStateFlow()
    private var initialized = false
    private var storageBroken = false
    private var accountEpoch = 0L
    private var vehicleEpoch = 0L
    private var refreshEpoch = 0L
    private var activeRefresh: Long? = null
    private var activeRefreshDone: CompletableDeferred<Unit>? = null
    private var completedRefresh: Long? = null
    private val visibleRefresh = Mutex()
    private var vehicleListsReadAt = 0L
    private val requests = LinkedHashMap<Job, RequestScope>()
    private val messageWrites = HashMap<Long, CompletableDeferred<CouiReply>>()
    private val failedCredentials = HashSet<String>()
    private val authEvidence = HashMap<String, AuthEvidence>()
    private val unavailableRoutes = HashSet<String>()
    private val tickets = HashMap<String, Long>()
    private var sequence = 0L

    private data class Frame(
        val accountEpoch: Long,
        val vehicleEpoch: Long,
        val account: CouiAccount?,
        val vehicle: CouiVehicle?,
        val owner: CouiAccount?,
    )
    // Scope ordering to the exact credential: a late 401 for a replaced token must not reject its successor.
    private data class AuthEvidence(val token: String, val stamp: Long)
    private data class Verified(val token: String, val uid: String, val vehicles: JSONArray,
        val nickname: String = "", val profile: CouiReply? = null, val evidenceStamp: Long = 0L)
    private data class AuthRefresh(val frame: Frame, val account: CouiAccount, val verified: Verified)
    private data class RequestScope(val vehicle: Boolean, val refresh: Long?)
    private class Rejected(val safeMessage: String) : Exception(safeMessage)

    suspend fun initialize() {
        mutation.withLock {
            mutex.withLock {
                if (initialized) return
                try {
                    val (loaded, restored) = withContext(Dispatchers.IO) {
                        CouiMigrationStore.recover(app)
                        val saved = storage.load()
                        saved to (saved.vehicles ?: restoreCouiRoutes(app, saved.accounts))
                    }
                    commitCouiState {
                        // 先恢复上次已验证且凭据仍完全一致的路由，离线刷新不能把原生选车清空。
                        // 云写入口保持关闭，直到本次列表查询成功；退出/删号不会使用这个恢复路径。
                        unavailableRoutes.addAll(loaded.accounts.map { it.id })
                        mutableState.value = CouiState(accounts = loaded.accounts, currentAccountId = loaded.activeId,
                            vehicles = restored, selectedVin = loaded.selectedVin, selectedVehicleAccountId = loaded.selectedVehicleAccountId,
                            accountsLoaded = true)
                        initialized = true
                        advanceAccountLocked()
                        syncNativeLocked()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    storageBroken = true
                    initialized = true
                    // 读取失败不等于空账号；保留账号池和原生会话供恢复。
                    mutableState.value = CouiState(error = "账号私有存储无法读取；已保留原文件，请勿清除应用数据")
                }
            }
        }
        // 首次安装保持真实会话为空；只读预览由界面独立提供。
        if (!storageBroken && mutableState.value.accounts.isNotEmpty()) refresh()
    }

    internal suspend fun addToken(text: String, name: String = "", isCurrent: (() -> Boolean)? = null,
        onProgress: (CouiAuthProgress) -> Unit = {}) {
        // 第二次点击不排队，避免取消后队列里的旧 token 又开始验证。
        if (!authAttempt.tryLock()) throw authFailure(R.string.cauth_already_running)
        try {
            ensureInitialized()
            val token = CouiCredentials.extractToken(text) ?: throw IllegalStateException("未找到明确的登录 token")
            val before = mutex.withLock { captureLocked() }
            // 用验证开始序号与之后到达的认证回执比较，避免旧验证覆盖较新的同凭据 401。
            val verificationStamp = mutex.withLock { sequence += 1; sequence }
            // 网络验证不持有 mutation；切号/删号可以立即推进代次，旧验证在提交前必然失效。
            val verified = verify(token, null, before, onProgress, verificationStamp)
            onProgress(CouiAuthProgress.SAVING)
            guardedMutation {
                mutex.withLock {
                    currentCoroutineContext().ensureActive()
                    if (isCurrent != null && !isCurrent()) throw Rejected(app.getString(R.string.cauth_cancelled))
                    requireCurrentLocked(before, false)
                    val old = mutableState.value
                    val sameToken = old.accounts.firstOrNull { it.token == token }
                    val sameUid = old.accounts.firstOrNull { it.userid == verified.uid }
                    if (sameToken != null && sameToken.userid != verified.uid) throw Rejected("凭据与账号归属冲突")
                    val existingAccountId = (sameUid ?: sameToken)?.id
                    if (existingAccountId != null && existingAccountId in failedCredentials &&
                        authEvidence[existingAccountId]?.let { it.token == token && it.stamp > verified.evidenceStamp } == true) {
                        throw Rejected("验证后该账号登录态已失效，未保存旧验证结果")
                    }
                    if (vehicleEpoch != before.vehicleEpoch) throw Rejected("账号或车辆已切换，旧操作未保存")
                    val account = CouiAccountNamePolicy.confirm(
                        (sameUid ?: sameToken)?.copy(token = token) ?: verifiedAccount(token, verified.uid),
                        verified.nickname, name,
                    )
                    val accounts = if (old.accounts.any { it.id == account.id }) old.accounts.map { if (it.id == account.id) account else it }
                        else old.accounts + account
                    if (accounts.size > CouiAccountStorage.MAX_ACCOUNTS) throw Rejected("最多保存 20 个账号")
                    val vehicles = mergeVehicles(old.vehicles.filterNot { it.ownerAccountId == account.id } + parseVehicles(verified.vehicles, account.id), accounts)
                    // 其余账号必须已有完整池空列表证明；首个/唯一账号由本次验证独立证明。
                    val noVehicleConfirmed = old.accountsLoaded && verified.vehicles.length() == 0 && vehicles.isEmpty() &&
                        (accounts.size == 1 || old.noVehicleConfirmed)
                    val next = old.copy(accounts = accounts, currentAccountId = old.currentAccountId.ifEmpty { account.id },
                        vehicles = vehicles, selectedVin = old.selectedVin.takeIf { vin -> vehicles.any { it.vin == vin } }
                            ?: vehicles.firstOrNull()?.vin.orEmpty(), error = "", responses = emptyMap(), batteryAlerts = emptyMap(),
                        noVehicleConfirmed = noVehicleConfirmed).let {
                        it.copy(selectedVehicleAccountId = it.vehicle?.ownerAccountId.orEmpty())
                    }
                    commitCouiState {
                        persistLocked(next, listOf(CouiAccountRetention.verified(account, vehicles.filter { it.ownerAccountId == account.id }.map { it.vin })))
                        failedCredentials.remove(account.id)
                        unavailableRoutes.remove(account.id)
                        advanceAccountLocked()
                        mutableState.value = next.copy(accountEpoch = accountEpoch, vehicleEpoch = vehicleEpoch, busy = false)
                        syncNativeLocked()
                        scheduleAuthHydrationLocked(AuthRefresh(captureLocked(), account, verified))
                        onProgress(CouiAuthProgress.SAVED)
                    }
                }
            }
            // 已验证列表已随账号原子保存；车况与慢档案在独立、有身份边界的后台任务补全。
        } finally { authAttempt.unlock() }
    }

    /** Strict backup contract; all entries are verified before a single durable commit. */
    suspend fun importAccounts(text: String) {
        ensureInitialized()
        guardedMutation {
            val rows = try { CouiAccountStorage.decodeBackup(text) }
                catch (_: Exception) { throw Rejected("备份格式无效，应为仅含 token、userid 的 JSON 数组") }
            val before = mutex.withLock { captureLocked() }
            val verified = ArrayList<Verified>(rows.size)
            for ((token, uid) in rows) verified += verify(token, uid, before)
            mutex.withLock {
                requireCurrentLocked(before, false)
                if (vehicleEpoch != before.vehicleEpoch) throw Rejected("账号或车辆已切换，旧操作未保存")
                val old = mutableState.value
                val accounts = old.accounts.toMutableList()
                var vehicles = old.vehicles
                for (entry in verified) {
                    val conflict = accounts.firstOrNull { it.token == entry.token && it.userid != entry.uid }
                    if (conflict != null) throw Rejected("备份存在 token 与 userid 归属冲突")
                    val existing = accounts.firstOrNull { it.userid == entry.uid }
                    val account = CouiAccountNamePolicy.confirm(
                        existing?.copy(token = entry.token) ?: verifiedAccount(entry.token, entry.uid),
                        entry.nickname,
                    )
                    if (existing == null) accounts += account else accounts[accounts.indexOf(existing)] = account
                    vehicles = vehicles.filterNot { it.ownerAccountId == account.id } + parseVehicles(entry.vehicles, account.id)
                }
                if (accounts.size > CouiAccountStorage.MAX_ACCOUNTS) throw Rejected("导入后超过 20 个账号，未保存任何条目")
                vehicles = mergeVehicles(vehicles, accounts)
                val next = old.copy(accounts = accounts.toList(), currentAccountId = old.currentAccountId.ifEmpty { accounts.first().id },
                    vehicles = vehicles, selectedVin = old.selectedVin.takeIf { vin -> vehicles.any { it.vin == vin } }
                        ?: vehicles.firstOrNull()?.vin.orEmpty(), responses = emptyMap(), batteryAlerts = emptyMap(), error = "",
                    noVehicleConfirmed = false).let {
                    it.copy(selectedVehicleAccountId = it.vehicle?.ownerAccountId.orEmpty())
                }
                commitCouiState {
                    persistLocked(next, verified.map { entry -> CouiAccountRetention.verified(accounts.first { it.userid == entry.uid }, vehicles.filter { vehicle -> accounts.first { it.userid == entry.uid }.id == vehicle.ownerAccountId }.map { it.vin }) })
                    verified.forEach { entry -> accounts.firstOrNull { it.token == entry.token }?.let { failedCredentials.remove(it.id) } }
                    advanceAccountLocked()
                    mutableState.value = next.copy(accountEpoch = accountEpoch, vehicleEpoch = vehicleEpoch, busy = false)
                    syncNativeLocked()
                }
            }
        }
        refresh()
    }

    /** 迁移只做本地完整性校验，联网刷新独立验证凭据，不因离线丢弃用户历史。 */
    internal suspend fun importMigration(plan: CouiMigrationPlan, expectedAccountEpoch: Long? = null, expectedVehicleEpoch: Long? = null): CouiMigrationReport {
        ensureInitialized()
        val report = mutation.withLock {
            mutex.withLock {
                if (storageBroken) throw CouiMigrationFailure("RECOVERY_REQUIRED")
                if (expectedAccountEpoch != null && (accountEpoch != expectedAccountEpoch || vehicleEpoch != expectedVehicleEpoch))
                    throw CouiMigrationFailure("MIGRATION_IDENTITY_CHANGED")
                val before = withContext(Dispatchers.IO) { storage.load() }
                val merged = CouiFullMigration.mergeSelection(plan, CouiAccountStorage.mergeMigration(before, plan.accounts, plan.active, plan.selectedVin))
                commitCouiState {
                    // 在任何落盘之前取消旧身份请求，禁止迟到的车况再写回当前会话。
                    advanceAccountLocked()
                    val result = withContext(NonCancellable + Dispatchers.IO) {
                        CouiMigrationStore.apply(app, plan, merged.snapshot, merged.ids, storage)
                    }
                    val restored = withContext(Dispatchers.IO) {
                        (merged.snapshot.vehicles.orEmpty() + restoreCouiRoutes(app, merged.snapshot.accounts))
                            .distinctBy { it.ownerAccountId to it.vin }
                    }
                    failedCredentials.clear(); unavailableRoutes.clear()
                    unavailableRoutes.addAll(merged.snapshot.accounts.map { it.id })
                    mutableState.value = CouiState(accounts = merged.snapshot.accounts,
                        currentAccountId = merged.snapshot.activeId, vehicles = restored, selectedVin = merged.snapshot.selectedVin,
                        selectedVehicleAccountId = merged.snapshot.selectedVehicleAccountId,
                        accountEpoch = accountEpoch, vehicleEpoch = vehicleEpoch, accountsLoaded = true)
                    syncNativeLocked()
                    result
                }
            }
        }
        refresh()
        return report
    }

    suspend fun exportAccounts(): String {
        check(!state.value.demo) { "DEMO" }
        ensureInitialized()
        return mutex.withLock {
            if (storageBroken) throw IllegalStateException("ACCOUNT_STORAGE_UNAVAILABLE")
            val s = mutableState.value
            CouiAccountStorage.encodeBackup(s.accounts.sortedBy { if (it.id == s.currentAccountId) 0 else 1 })
        }
    }

    /**
     * 切换当前账号。
     *
     * @param followVehicle 分离模式（每个账号看自己的车）传 true：切账号的同时把选中车辆换成
     *   该账号自己的车（车主车优先，其次共享车）。聚合模式传 false —— 所有账号的车都在列表里，
     *   当前车辆没必要跟着跳。
     */
    suspend fun selectAccount(id: String, followVehicle: Boolean = false) {
        check(!state.value.demo) { "DEMO" }
        ensureInitialized()
        guardedMutation {
            mutex.withLock {
                val old = mutableState.value
                if (old.accounts.none { it.id == id }) throw Rejected("账号不存在")
                if (old.currentAccountId == id) return@withLock
                // 换账号时先按目标账号挑车；该账号暂时没有车辆（列表未刷新）就保留原选择，
                // 等 refresh 回来后再由 refreshVehicleLists 兜底成第一辆。
                val target = if (followVehicle) old.vehicles
                    .filter { it.ownerAccountId == id }
                    .sortedBy { if (it.isSharedVehicle()) 1 else 0 }
                    .firstOrNull() else null
                val next = old.copy(
                    currentAccountId = id,
                    selectedVin = target?.vin ?: old.selectedVin,
                    selectedVehicleAccountId = (target ?: old.vehicle)?.ownerAccountId.orEmpty(),
                    responses = emptyMap(), batteryAlerts = emptyMap(),
                    error = "", noVehicleConfirmed = false,
                )
                commitCouiState {
                    persistLocked(next)
                    advanceAccountLocked()
                    if (target != null && (target.vin != old.selectedVin || target.ownerAccountId != old.vehicle?.ownerAccountId)) advanceVehicleLocked()
                    mutableState.value = next.copy(accountEpoch = accountEpoch, vehicleEpoch = vehicleEpoch, busy = false)
                    syncNativeLocked()
                }
            }
        }
        refresh()
    }

    suspend fun removeAccount(id: String) {
        check(!state.value.demo) { "DEMO" }
        ensureInitialized()
        guardedMutation {
            mutex.withLock {
                val old = mutableState.value
                val removed = old.accounts.firstOrNull { it.id == id }
                if (removed == null) {
                    if (withContext(Dispatchers.IO) { storage.load().retired.any { it.id == id } }) {
                        withContext(Dispatchers.IO) { NativeStore.revokeRemovedAccount(app, id) }
                        syncNativeLocked(strict = true)
                    }
                    return@withLock
                }
                // Cancel captured requests before taking the frozen copy. Archive failure leaves login intact.
                advanceAccountLocked()
                CouiAccountRetention.beginRemoval(app, id)
                try {
                val retirement = withContext(Dispatchers.IO) {
                    NativeStore.retentionLocked(app) {
                        CouiAccountRetention.freeze(app, removed, old.vehicles.filter { it.ownerAccountId == id }.map { it.vin })
                    }
                }
                val accounts = old.accounts.filterNot { it.id == id }
                val vehicles = old.vehicles.filterNot { it.ownerAccountId == id }
                val next = old.copy(accounts = accounts,
                    currentAccountId = old.currentAccountId.takeIf { current -> accounts.any { it.id == current } } ?: accounts.firstOrNull()?.id.orEmpty(),
                    vehicles = vehicles, selectedVin = old.selectedVin.takeIf { vin -> vehicles.any { it.vin == vin } } ?: vehicles.firstOrNull()?.vin.orEmpty(),
                    responses = emptyMap(), batteryAlerts = emptyMap(), error = "", noVehicleConfirmed = false).let { it.copy(selectedVehicleAccountId = it.vehicle?.ownerAccountId.orEmpty()) }
                commitCouiState {
                    persistLocked(next, retirement = retirement)
                    failedCredentials.remove(id)
                    unavailableRoutes.remove(id)
                    mutableState.value = next.copy(accountEpoch = accountEpoch, vehicleEpoch = vehicleEpoch, busy = false)
                    // Canonical removal already masks stale native/pool projections, including after a crash.
                    withContext(Dispatchers.IO) { NativeStore.revokeRemovedAccount(app, id) }
                    syncNativeLocked(strict = true)
                }
                } finally { CouiAccountRetention.endRemoval(app, id) }
            }
        }
        refresh()
    }

    suspend fun selectVehicle(vin: String, ownerAccountId: String? = null) {
        if (state.value.demo) return
        ensureInitialized()
        guardedMutation {
            mutex.withLock {
                val old = mutableState.value
                val target = if (ownerAccountId != null) old.vehicles.firstOrNull { it.vin == vin && it.ownerAccountId == ownerAccountId }
                    else old.vehicles.filter { it.vin == vin }.minByOrNull { if (it.isSharedVehicle()) 1 else 0 }
                if (target == null) throw Rejected("车辆不在已验证的账号列表中")
                if (old.selectedVin == vin && old.vehicle?.ownerAccountId == target.ownerAccountId) return@withLock
                val next = old.copy(selectedVin = vin, selectedVehicleAccountId = target.ownerAccountId,
                    responses = old.responses.filterKeys { !isVehicle(it) }, error = "", noVehicleConfirmed = false)
                commitCouiState {
                    persistLocked(next)
                    advanceVehicleLocked()
                    mutableState.value = next.copy(accountEpoch = accountEpoch, vehicleEpoch = vehicleEpoch)
                    syncNativeLocked()
                }
            }
        }
        refresh()
    }

    /**
     * Only home aggregates are automatic; other pages invoke call() independently.
     *
     * @param silent 定时刷新不置 busy，也不会取代已有刷新。响应按端点发布；updatedAt 表示本轮读完。
     */
    suspend fun refresh(silent: Boolean = false) = refreshInternal(silent)

    /** 回到前台立即同步；复用在途刷新，短暂切换只复用确实成功且足够新的车况。 */
    internal suspend fun refreshVisible() {
        ensureInitialized()
        val frame = mutex.withLock {
            if (storageBroken || state.value.demo || state.value.account == null) return
            captureLocked()
        }
        visibleRefresh.withLock {
            val pending = mutex.withLock {
                if (!currentLocked(frame, frame.vehicle != null) || vehicleEpoch != frame.vehicleEpoch) return
                activeRefreshDone
            }
            pending?.await()
            val fresh = mutex.withLock {
                if (!currentLocked(frame, frame.vehicle != null) || vehicleEpoch != frame.vehicleEpoch) return
                val now = System.currentTimeMillis()
                val ids = if (frame.vehicle != null) listOf("vehicle_home", "battery_info") else listOf("user_info")
                completedRefresh == refreshEpoch && ids.all { id -> mutableState.value.responses[id]?.let { reply ->
                    reply.ok && reply.receivedAt > 0 && now - reply.receivedAt in 0..VISIBLE_FRESH_MS
                } == true }
            }
            if (!fresh) refreshInternal(silent = true, currentFirst = true, expected = frame)
        }
    }

    /** 弹窗每次打开都排到旧列表查询之后重拉；只刷新列表，不重复全套车况。 */
    suspend fun refreshVehicleLists() {
        if (state.value.demo) return
        ensureInitialized()
        refreshVehicleLists(null)
    }

    internal suspend fun refreshProfileSummary(accountGeneration: Long, vehicleGeneration: Long, includePoints: Boolean = true) {
        if (state.value.demo) return
        ensureInitialized()
        val frame = mutex.withLock {
            if (accountEpoch != accountGeneration || vehicleEpoch != vehicleGeneration || state.value.demo) return
            captureLocked()
        }
        val endpoints = buildList {
            if (frame.vehicle != null) addAll(listOf("analyse", "service_recharge"))
            if (frame.account != null) {
                add("account_uid_like")
                if (includePoints) add("integral_total")
            }
        }
        coroutineScope {
            endpoints.map { endpoint ->
                async {
                    try { callCaptured(endpoint, emptyMap(), null, frame) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
            }.awaitAll()
        }
    }

    private suspend fun refreshInternal(silent: Boolean, auth: AuthRefresh? = null,
        currentFirst: Boolean = false, expected: Frame? = null) {
        if (state.value.demo) return
        ensureInitialized()
        val completion = CompletableDeferred<Unit>()
        val run = mutex.withLock {
            if (storageBroken || state.value.demo || silent && activeRefresh != null ||
                expected != null && (!currentLocked(expected, expected.vehicle != null) || vehicleEpoch != expected.vehicleEpoch) ||
                auth != null && (!currentLocked(auth.frame, auth.frame.vehicle != null) ||
                vehicleEpoch != auth.frame.vehicleEpoch)) return
            refreshEpoch += 1
            activeRefresh = refreshEpoch
            activeRefreshDone = completion
            // 只取消刷新所属的读工作，不能连带取消已确认的独立写入或回读。
            requests.filterValues { it.refresh != null }.keys.toList().forEach(Job::cancel)
            if (!silent) mutableState.value = mutableState.value.copy(busy = true)
            refreshEpoch
        }
        try {
            val completed = withTimeoutOrNull(refreshDeadlineMs) { refreshRound(run, auth, currentFirst); true }
            if (completed == null && !silent) mutex.withLock {
                if (activeRefresh == run) mutableState.value = mutableState.value.copy(error = "刷新超时，请稍后重试")
            }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
            if (!silent) mutex.withLock {
                if (activeRefresh == run) mutableState.value = mutableState.value.copy(error = "刷新未完成，请稍后重试")
            }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (activeRefresh == run) {
                        activeRefresh = null
                        activeRefreshDone = null
                        mutableState.value = mutableState.value.copy(busy = false)
                    }
                    completion.complete(Unit)
                }
            }
        }
    }

    private suspend fun refreshRound(run: Long, auth: AuthRefresh?, currentFirst: Boolean) {
        // 刚添加账号已经取得本轮真实列表；不重复请求，更不让添加流程等全车况。
        if (auth == null && !currentFirst) refreshVehicleLists(run)
        val frame = mutex.withLock {
            if (run != refreshEpoch || auth != null && (!currentLocked(auth.frame, auth.frame.vehicle != null) ||
                vehicleEpoch != auth.frame.vehicleEpoch)) return
            captureLocked()
        }
        val ids = buildList {
            if (frame.vehicle != null) addAll(listOf("vehicle_home", "battery_info", "tire_monitor", "ride_home", "vehicle_set_items", "vehicle_set_info"))
            if (frame.account != null) addAll(listOf("user_info", "integral_total", "signin_count", "msg_unread"))
        }
        val rideMonths = if (frame.vehicle == null) emptyList() else homeRideRequiredMonths(LocalDate.now().toString())
        coroutineScope {
            val reads = ids.filterNot { id -> id == "user_info" && auth != null &&
                CouiAccountNamePolicy.sameIdentity(frame.account, auth.account)
            }.map { id -> async {
                // 首页同批读取最近车辆通知，避免拔电消息被下一条通知盖过去。
                val args = if (id == "msg_unread" && frame.vehicle != null) mapOf("pageSize" to "20") else emptyMap()
                callCaptured(id, args, null, frame, run)
            } }
            val months = rideMonths.map { month -> async {
                callCaptured("ride_month", mapOf("month" to month), null, frame, run)
            } }
            (reads + months).awaitAll()
        }
        val nativeProjection = withContext(Dispatchers.IO) {
            mutex.withLock {
                if (run == refreshEpoch && currentLocked(frame, true)) {
                    // Capture state + session together; snapshot may wait on native storage locks.
                    mutableState.value to NativeStore.snapshot(app)
                } else null
            }
        }
        nativeProjection?.let { projection ->
            val (capturedState, capturedSession) = projection
            val preferences = withContext(Dispatchers.IO) { CouiRangeStore.read(app, capturedSession) }
            val trips = if (preferences.mode == "estimated") {
                CouiDynamicRideHistory.load(app, capturedState, capturedSession, System.currentTimeMillis()) { id, values, current ->
                    call(id, values, null, current)
                }
            } else {
                emptyList()
            }
            val stateWithTrips = capturedState.copy(dischargeTrips = trips)
            mutex.withLock {
                if (run == refreshEpoch && currentLocked(frame, true) && NativeStore.sameVehicle(app, capturedSession)) {
                    mutableState.value = mutableState.value.copy(dischargeTrips = trips)
                } else return@let
            }
            CouiNativeFeed.apply(app, stateWithTrips, capturedSession, trips)
        }
        // 本机采样与充电账本已写入后再通知子页，避免历史页先读到上一轮数据。
        // updatedAt 仅表示本轮完成；成功与新鲜度仍以各端点的真实回执判断。
        mutex.withLock {
            if (run == refreshEpoch && currentLocked(frame, frame.vehicle != null) && vehicleEpoch == frame.vehicleEpoch) {
                completedRefresh = run
                mutableState.value = mutableState.value.copy(updatedAt = System.currentTimeMillis())
            }
        }
        // 自动同步先给当前车辆出数，再低频核验完整列表；不放宽车辆写入的归属校验。
        val listsDue = mutex.withLock { currentFirst && System.currentTimeMillis() - vehicleListsReadAt >= VEHICLE_LIST_INTERVAL_MS }
        if (listsDue) refreshVehicleLists(run)
    }

    suspend fun call(id: String, values: Map<String, String> = emptyMap(), body: JSONObject? = null,
        isCurrent: (() -> Boolean)? = null): CouiReply {
        if (state.value.demo) {
            return if (id in SIDE_EFFECT_ENDPOINTS) failure("DEMO", app.getString(R.string.coui_demo_readonly))
            else state.value.responses[id] ?: failure("DEMO_NO_SAMPLE", app.getString(R.string.coui_no_data))
        }
        ensureInitialized()
        val frame = mutex.withLock {
            if (isCurrent != null && !isCurrent()) return stale()
            captureLocked()
        }
        suspend fun send() = callCaptured(id, values.toMap(), body?.let { JSONObject(it.toString()) }, frame,
            isMessageCurrent = isCurrent)
        if (id != "msg_read_all") return send()
        val owned = CompletableDeferred<CouiReply>()
        val pending = mutex.withLock {
            if (!currentLocked(frame, false)) return stale()
            messageWrites.getOrPut(frame.accountEpoch) { owned }
        }
        if (pending !== owned) return pending.await()
        try {
            return send().also { owned.complete(it) }
        } finally {
            owned.cancel()
            withContext(NonCancellable) { mutex.withLock { messageWrites.remove(frame.accountEpoch, owned) } }
        }
    }

    /** UI confirmation is required before entry. The whole button request is reserved until its reply. */
    suspend fun control(action: String, isCurrent: (() -> Boolean)? = null): CouiReply {
        if (state.value.demo) return failure("DEMO", app.getString(R.string.coui_demo_readonly))
        ensureInitialized()
        val (frame, pending) = mutex.withLock {
            if (isCurrent != null && !isCurrent()) return stale()
            val frame = captureLocked()
            val vin = frame.vehicle?.vin ?: return failure("NO_VEHICLE", "请先选择已验证车辆")
            val pending = CouiRemoteControlPolicy.request(vin, action)
                ?: return failure("UNSUPPORTED_ACTION", "不支持的车控动作")
            if (pending in mutableControlRequests.value) {
                return failure("CONTROL_PENDING", app.getString(R.string.coui_control_pending))
            }
            mutableControlRequests.value = mutableControlRequests.value + pending
            frame to pending
        }
        try {
            return withTimeoutOrNull(controlDeadlineMs) {
                val vin = pending.vin
                fun point(function: String, type: String): JSONObject = JSONObject().put("eventId", 11631)
                    .put("param", JSONObject().put("vinNo", vin).put("functionCode", function).put("type", type).toString())
                    .put("uuid", "").put("zeehoParamTypeBO", JSONObject.NULL)
                when (action) {
                    "horn" -> {
                        val point = callCaptured("car_cmd", emptyMap(), point("LOUDLY_SEARCH_CAR", "LOW"), frame,
                            isMessageCurrent = isCurrent)
                        if (!point.ok) point else callCaptured("car_horn", emptyMap(), null, frame, isMessageCurrent = isCurrent)
                    }
                    "lock", "unlock" -> {
                        val flag = if (action == "unlock") 1 else 0
                        val first = callCaptured("car_cmd", emptyMap(), point("ON_AND_OFF", if (flag == 1) "ON" else "OFF"), frame,
                            isMessageCurrent = isCurrent)
                        if (!first.ok) first else {
                            val encrypted = try { CouiCredentials.unlockSecret(vin, flag) }
                                catch (_: Exception) { return@withTimeoutOrNull failure("ENCRYPTION", "云解锁加密失败，未发送") }
                            callCaptured("net_unlock", emptyMap(), JSONObject().put("secret", encrypted).put("vinNo", vin).put("lockFlag", flag), frame,
                                isMessageCurrent = isCurrent)
                        }
                    }
                    "seat" -> callCaptured("set_property2", emptyMap(), propertyBody("28", "1", vin), frame, isMessageCurrent = isCurrent)
                    "loud" -> callCaptured("car_ctrl_v2", emptyMap(), JSONObject().put("param", "4").put("vin", vin), frame, isMessageCurrent = isCurrent)
                    else -> failure("UNSUPPORTED_ACTION", "不支持的车控动作")
                }
            } ?: failure("CONTROL_TIMEOUT", app.getString(R.string.coui_control_timeout))
        } finally {
            // Release on reply, failure, timeout or cancellation, before UI readback and feedback.
            withContext(NonCancellable) {
                mutex.withLock { mutableControlRequests.value = mutableControlRequests.value - pending }
            }
        }
    }

    /** Captured numeric commond values; unknown commands never reach the network. */
    suspend fun saveSetting(command: String, value: String, isCurrent: (() -> Boolean)? = null): CouiReply {
        if (state.value.demo) return failure("DEMO", app.getString(R.string.coui_demo_readonly))
        ensureInitialized()
        val frame = mutex.withLock {
            if (isCurrent != null && !isCurrent()) return stale()
            captureLocked()
        }
        val vin = frame.vehicle?.vin ?: return failure("NO_VEHICLE", "请先选择已验证车辆")
        if (value.length > 1024 || value.any { it.code < 32 }) return failure("SETTING_VALUE", "设置值无效")
        if (command !in SETTING_COMMANDS) return failure("UNSUPPORTED_SETTING", "该设置尚未确认写入指令")
        if (!validSetting(command, value)) return failure("SETTING_VALUE", "设置值不在已确认范围内")
        return callCaptured("set_property", emptyMap(), propertyBody(command, value, vin,
            if (command in setOf("45", "55", "72")) "" else "v2"), frame, isMessageCurrent = isCurrent)
    }

    private suspend fun ensureInitialized() { if (!initialized) initialize() }

    private suspend fun guardedMutation(block: suspend () -> Unit) {
        mutation.withLock {
            if (storageBroken) {
                mutex.withLock { mutableState.value = mutableState.value.copy(error = "账号存储不可用，未写入") }
                throw IllegalStateException("账号存储不可用，未写入")
            }
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: CouiAuthRequestException) {
                mutex.withLock { mutableState.value = mutableState.value.copy(error = failure.message.orEmpty()) }
                throw failure
            }
            catch (failure: Rejected) {
                mutex.withLock { mutableState.value = mutableState.value.copy(error = failure.safeMessage) }
                throw IllegalStateException(failure.safeMessage)
            }
            catch (failure: Exception) {
                // 兜底分支也要带上真实原因：之前只显示通用文案，等于把 token 无效 / 网络失败 /
                // 解析失败全揉成一句「账号操作失败」，现场根本没法判断。
                val reason = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
                val message = "账号操作失败：$reason"
                mutex.withLock { mutableState.value = mutableState.value.copy(error = message) }
                throw IllegalStateException(message)
            }
        }
    }

    private fun authFailure(messageId: Int) = CouiAuthRequestException(messageId, app.getString(messageId))

    private suspend fun verify(token: String, expectedUid: String?, frame: Frame,
        onProgress: (CouiAuthProgress) -> Unit = {}, evidenceStamp: Long = 0L): Verified {
        val observations = java.util.concurrent.ConcurrentLinkedQueue<CouiRequestObservation>()
        try {
        val result = try {
            CouiAuthVerificationPolicy().verify(expectedUid, request = { id, uid ->
                val endpoint = CouiEndpoints.byId.getValue(id).let { endpoint ->
                    if (uid == null) endpoint else endpoint.copy(path = endpoint.path.replace("{uid}", android.net.Uri.encode(uid)))
                }
                request(endpoint, emptyMap(), token, null, frame, false).also { reply ->
                    reply.observation?.let(observations::add)
                }
            }, onProgress = onProgress)
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw authFailure(R.string.cauth_timeout)
        } catch (failure: CouiAuthValidationException) {
            throw authFailure(when (failure.reason) {
                CouiAuthFailure.EXPIRED -> R.string.cauth_expired
                CouiAuthFailure.VEHICLES -> R.string.cauth_vehicle_failed
                CouiAuthFailure.IDENTITY -> R.string.cauth_identity_failed
                CouiAuthFailure.MISMATCH -> R.string.cauth_identity_mismatch
                CouiAuthFailure.TIMEOUT -> R.string.cauth_timeout
            })
        }
        // 车辆来源仍是同一 token 的服务端列表；绝不从粘贴内容或 token 载荷恢复属主。
        parseVehicles(result.vehicles, "verify")
        val nickname = result.profile?.let { CouiAccountNamePolicy.username(it, result.uid) }.orEmpty()
        return Verified(token, result.uid, result.vehicles, nickname, result.profile, evidenceStamp).also {
            val current = mutex.withLock { currentLocked(frame, false) }
            observations.forEach { observation -> if (current) observation.adopted() else observation.discarded() }
        }
        } catch (failure: Throwable) {
            observations.forEach { it.discarded() }
            throw failure
        }
    }

    /** 调用方持有 mutex；后台结果必须同时匹配保存后的账号代次、车辆代次及完整凭据。 */
    private fun scheduleAuthHydrationLocked(seed: AuthRefresh) {
        authHydration?.cancel()
        authHydration = authScope.launch {
            try {
                // 非当前账号也补全其自己的档案；不能误用当前账号的 UID/token。
                coroutineScope {
                    val name = async {
                        var observation: CouiRequestObservation? = null
                        var handled = false
                        try {
                            // 验证已拿到的成功档案也要发布；聚合刷新会跳过这次 user_info。
                            val verifiedProfile = seed.verified.profile?.takeIf { it.ok && !it.auth }
                            val stamp = mutex.withLock {
                                if (verifiedProfile != null) seed.verified.evidenceStamp else { sequence += 1; sequence }
                            }
                            val reply = verifiedProfile ?: withTimeoutOrNull(8_000) {
                                val endpoint = CouiEndpoints.byId.getValue("user_info").let {
                                    it.copy(path = it.path.replace("{uid}", android.net.Uri.encode(seed.account.userid)))
                                }
                                request(endpoint, emptyMap(), seed.account.token, null, seed.frame, false, logAccount = seed.account)
                                    .also { observation = it.observation }
                            } ?: return@async
                            if (!reply.ok || reply.auth) return@async
                            val username = CouiAccountNamePolicy.username(reply, seed.account.userid)
                            mutex.withLock {
                                if (!currentLocked(seed.frame, seed.frame.vehicle != null) || vehicleEpoch != seed.frame.vehicleEpoch)
                                    return@withLock
                                val old = mutableState.value
                                if (old.accounts.none { CouiAccountNamePolicy.sameIdentity(it, seed.account) } ||
                                    seed.account.id in failedCredentials ||
                                    CouiAccountNamePolicy.sameIdentity(old.account, seed.account) &&
                                    (tickets["user_info"] ?: 0L) > stamp) return@withLock
                                val accounts = if (username.isEmpty()) old.accounts else old.accounts.map {
                                    if (CouiAccountNamePolicy.sameIdentity(it, seed.account)) CouiAccountNamePolicy.confirm(it, username) else it
                                }
                                val responses = if (CouiAccountNamePolicy.sameIdentity(old.account, seed.account))
                                    old.responses + ("user_info" to reply) else old.responses
                                commitCouiState {
                                    if (accounts != old.accounts) persistLocked(old.copy(accounts = accounts))
                                    if (accounts != old.accounts || responses != old.responses) {
                                        mutableState.value = old.copy(accounts = accounts, responses = responses)
                                    }
                                    // Mark inside the commit: prompt cancellation after publication must not discard it.
                                    observation?.adopted()
                                    handled = true
                                }
                            }
                        } finally {
                            if (!handled) observation?.discarded()
                        }
                    }
                    // 当前账号档案也由上面的专属分支补全，聚合刷新不再请求第二次。
                    withTimeoutOrNull(20_000) { refreshInternal(silent = true, auth = seed) }
                    name.await()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* 保存已成功；可选补全失败等待正常刷新，不回滚账号。 */ }
        }
    }

    private suspend fun refreshVehicleLists(run: Long?) = vehicleListRefresh.withLock listRefresh@ {
        val frame = mutex.withLock {
            if (storageBroken || state.value.demo || run != null && run != refreshEpoch) return@withLock null
            mutableState.value = mutableState.value.copy(vehicleListRefreshing = true, noVehicleConfirmed = false)
            captureLocked()
        } ?: return@listRefresh
        var completed = false
        try {
            // 等待旧查询不占本次期限，重开时不能因旧请求正在进行而跳过更新。
            completed = withTimeoutOrNull(refreshDeadlineMs) { refreshVehicleListsRound(run); true } == true
            if (!completed) mutex.withLock {
                if (currentLocked(frame, false) && (run == null || run == refreshEpoch)) {
                    mutableState.value = mutableState.value.copy(error = "车辆列表刷新超时，请稍后重试")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutex.withLock {
                if (currentLocked(frame, false) && (run == null || run == refreshEpoch)) {
                    mutableState.value = mutableState.value.copy(error = app.getString(R.string.coui_repository_vehicle_list_unavailable))
                }
            }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (!completed && currentLocked(frame, false) && (run == null || run == refreshEpoch)) {
                        mutableState.value = mutableState.value.copy(noVehicleConfirmed = false)
                    }
                    mutableState.value = mutableState.value.copy(vehicleListRefreshing = false)
                }
            }
        }
    }

    private suspend fun refreshVehicleListsRound(run: Long?) {
        val (frame, accounts) = mutex.withLock {
            if (storageBroken || state.value.demo || run != null && run != refreshEpoch) return
            captureLocked() to mutableState.value.accounts.map { it to ++sequence }
        }
        if (accounts.isEmpty()) return
        val pending = java.util.concurrent.ConcurrentLinkedQueue<CouiRequestObservation>()
        try {
            val verifiedOwners = java.util.concurrent.ConcurrentHashMap<String, Verified>()
            val results = coroutineScope { accounts.map { (account, stamp) -> async {
                // A local migration claim cannot become proof just because its vehicle-list request succeeded.
                val reply = if (!CouiAccountRetention.hasProof(app, account)) {
                    try {
                        val checked = verify(account.token, account.userid, frame)
                        verifiedOwners[account.id] = checked
                        CouiReply(ok = true, data = checked.vehicles)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { CouiReply(code = "ACCOUNT_VERIFICATION_REQUIRED") }
                } else request(CouiEndpoints.byId.getValue("vehicle_list"), emptyMap(), account.token, null, frame, false, run, logAccount = account)
                reply.observation?.let(pending::add)
                Triple(account, stamp, reply)
            } }.awaitAll() }
            mutex.withLock {
                if (!currentLocked(frame, false) || run != null && run != refreshEpoch) {
                    return
                }
                vehicleListsReadAt = if (results.all { (_, _, reply) -> reply.ok && reply.data is JSONArray })
                    System.currentTimeMillis() else 0L
                commitCouiState {
                    val old = mutableState.value
                    val vehicles = ArrayList<CouiVehicle>()
                    var error = ""
                    for ((account, stamp, reply) in results) {
                        val newest = authEvidence[account.id]?.takeIf { it.token == account.token }?.stamp ?: 0L
                        if (reply.auth && stamp < newest) {
                            reply.observation?.let { observation ->
                                if (pending.remove(observation)) observation.discarded()
                            }
                            vehicles += old.vehicles.filter { it.ownerAccountId == account.id }
                            continue
                        }
                        if (reply.ok && reply.data is JSONArray) {
                            vehicles += parseVehicles(reply.data, account.id)
                            if (stamp >= newest) {
                                authEvidence[account.id] = AuthEvidence(account.token, stamp)
                                failedCredentials.remove(account.id)
                            }
                            unavailableRoutes.remove(account.id)
                        } else {
                            val currentAuthFailure = reply.auth && stamp >= newest
                            if (currentAuthFailure) {
                                authEvidence[account.id] = AuthEvidence(account.token, stamp)
                                failedCredentials += account.id
                            }
                            unavailableRoutes += account.id
                            // 暂时断网不能删除用户选车；保留已验证列表，但车辆写入口保持关闭。
                            vehicles += old.vehicles.filter { it.ownerAccountId == account.id }
                            error = if (currentAuthFailure) "部分账号登录态失效，请重新粘贴 token" else app.getString(R.string.coui_repository_vehicle_write_paused)
                        }
                    }
                    val merged = mergeVehicles(vehicles, old.accounts)
                    val previousOwner = old.vehicle?.ownerAccountId
                    val selectionResolved = if (previousOwner != null) results.any { (account, _, reply) ->
                        account.id == previousOwner && reply.ok && reply.data is JSONArray
                    } else results.all { (_, _, reply) -> reply.ok && reply.data is JSONArray }
                    val selected = old.selectedVin.takeIf { vin -> merged.any { it.vin == vin } }
                        ?: old.selectedVin.takeIf { !selectionResolved && it.isNotEmpty() }
                        ?: merged.firstOrNull()?.vin.orEmpty()
                    val oldRoutes = old.vehicles.map { it.vin to it.ownerAccountId }
                    val newRoutes = merged.map { it.vin to it.ownerAccountId }
                    val next = old.copy(vehicles = merged, selectedVin = selected, error = error, noVehicleConfirmed = false,
                        responses = if (oldRoutes == newRoutes && old.selectedVin == selected) old.responses else old.responses.filterKeys { !isVehicle(it) }).let {
                        it.copy(selectedVehicleAccountId = it.vehicle?.ownerAccountId.orEmpty())
                    }
                    val proofs = results.mapNotNull { (account, _, reply) ->
                        if (reply.ok && reply.data is JSONArray && (verifiedOwners.containsKey(account.id) || CouiAccountRetention.hasProof(app, account)))
                            CouiAccountRetention.verified(account, merged.filter { it.ownerAccountId == account.id }.map { it.vin }) else null
                    }
                    persistLocked(next, proofs)
                    if (oldRoutes != newRoutes || old.selectedVin != selected) advanceVehicleLocked()
                    mutableState.value = next.copy(accountEpoch = accountEpoch, vehicleEpoch = vehicleEpoch,
                        noVehicleConfirmed = old.accountsLoaded && old.accounts.isNotEmpty() && merged.isEmpty() &&
                            old.accounts.none { it.id in failedCredentials } &&
                            results.all { (_, _, reply) -> reply.ok && !reply.auth && reply.data is JSONArray && reply.data.length() == 0 })
                    // Removal is part of the non-cancellable commit, after durable save and publication.
                    results.forEach { (_, _, reply) -> reply.observation?.let { observation ->
                        if (pending.remove(observation)) observation.adopted()
                    } }
                    syncNativeLocked()
                }
            }
        } finally {
            // awaitAll may abort after some siblings already returned their HTTP/business result.
            pending.forEach { it.discarded() }
        }
    }

    private suspend fun callCaptured(id: String, values: Map<String, String>, body: JSONObject?, frame: Frame, run: Long? = null,
        isMessageCurrent: (() -> Boolean)? = null): CouiReply {
        val canonical = when (id) { "set_items" -> "vehicle_set_items"; "set_info" -> "vehicle_set_info"; else -> id }
        val endpoint = CouiEndpoints.byId[canonical] ?: return failure("UNKNOWN_ENDPOINT", "接口未登记")
        val vehicleRequest = isVehicle(canonical)
        val publicRequest = canonical in PUBLIC_ENDPOINTS
        val token = if (publicRequest) "" else if (vehicleRequest) frame.owner?.token.orEmpty() else frame.account?.token.orEmpty()
        if (!publicRequest && token.isEmpty()) return failure("NO_ACCOUNT", if (vehicleRequest) "缺少已验证车辆属主凭据" else "请先添加账号")
        if (vehicleRequest && frame.vehicle == null) return failure("NO_VEHICLE", "请先选择已验证车辆")
        if (canonical == "wallpaper_save" || canonical == "custom_audio_add") return failure("MULTIPART_REQUIRED", "该上传接口需要原生 multipart 文件传输，当前 JSON call 不支持")
        if (canonical == "set_charge_power") return failure("UNVERIFIED_WRITE", "充电功率写入路径尚未抓包确认，未发送")
        if (body != null && endpoint.method == "GET") return failure("UNEXPECTED_BODY", "只读 GET 接口不接受请求体")
        if (endpoint.method in setOf("POST", "PUT") && canonical !in setOf("car_horn", "post_share") && body == null) return failure("BODY_REQUIRED", "该操作需要明确请求体")
        var tireSetting: CouiTirePressurePolicy.Setting? = null
        if (canonical in setOf("tire_sensor_setting", "set_tire_sensor_setting")) {
            val writing = canonical == "set_tire_sensor_setting"
            if (writing && frame.vehicle?.isSharedVehicle() == true) return failure("SHARED_READONLY", "共享车辆不允许修改胎压预警范围")
            val sensorId = CouiTirePressurePolicy.sensorId(if (writing) body?.opt("sensorId") else values["sensorId"])
                ?: return failure("TIRE_SENSOR_IDENTITY", "缺少有效的胎压传感器标识")
            val vin = frame.vehicle?.vin.orEmpty()
            // POST 重新核对本车监测，不能靠调用者提供的任意 sensorId 绕过车辆属主路由。
            val monitoring = if (writing) callCaptured("tire_monitor", emptyMap(), null, frame, run, isMessageCurrent)
                else mutex.withLock { mutableState.value.responses["tire_monitor"] }
                    ?: callCaptured("tire_monitor", emptyMap(), null, frame, run, isMessageCurrent)
            if (!monitoring.ok || monitoring.auth) return failure("TIRE_SENSOR_UNKNOWN", "无法核验本车胎压传感器，请刷新后重试")
            val sensor = CouiTirePressurePolicy.sensors(monitoring.data, vin).singleOrNull { it.id == sensorId }
                ?: return failure("TIRE_SENSOR_IDENTITY", "传感器与本车监测记录不符，未发送")
            if (writing) {
                val read = callCaptured("tire_sensor_setting", mapOf("sensorId" to sensor.id), null, frame, run, isMessageCurrent)
                if (!read.ok || read.auth) return failure("TIRE_SETTING_UNKNOWN", "无法核验当前胎压配置，未发送")
                tireSetting = CouiTirePressurePolicy.setting(read.data, sensor, vin)
                    ?: return failure("TIRE_SETTING_UNKNOWN", "胎压配置缺失或归属不符，未发送")
            }
        }
        val isTire = canonical in setOf("tire_monitor", "tire_stats_24h", "tire_stats_7d")
        val requestValues = if (isTire) {
            fun native(reply: CouiReply?, vin: String): ApiClient.Result = ApiClient.Result().apply {
                ok = reply?.ok == true; auth = reply?.auth == true; data = reply?.data; requestVin = vin
            }
            val vin = frame.vehicle?.vin.orEmpty()
            val known = mutex.withLock { mutableState.value.responses }
            val home = known["vehicle_home"] ?: callCaptured("vehicle_home", emptyMap(), null, frame, run)
            val items = known["vehicle_set_items"] ?: callCaptured("vehicle_set_items", emptyMap(), null, frame, run)
            val sensor = ApiClient.tireSensorType(native(home, vin), native(items, vin), vin)
                ?: return failure("TIRE_TYPE_UNKNOWN", "无法确认该车辆的胎压传感器类型，请先刷新车辆能力")
            values + ("sensorType" to sensor)
        } else values
        if (canonical == "car_share_cancel" &&
            (values["sharePhone"]?.matches(Regex("[0-9]{11}")) != true || values["sharedUserId"].isNullOrBlank() || values["sharedUserId"]!!.length > 128))
            return failure("SHARE_IDENTITY", "取消分享需要原记录的手机号与用户标识")
        val params = try { resolve(endpoint, requestValues, frame) } catch (_: Exception) { return failure("MISSING_PARAMETER", "接口参数缺失或与当前身份不符") }
        val responseKey = try {
            if (canonical == "ride_month") homeRideMonthResponseKey(params.second.getValue("month")) else canonical
        } catch (_: Exception) { return failure("MISSING_PARAMETER", "月份参数无效") }
        val safeBody = try { validateBody(canonical, body, frame, tireSetting) } catch (_: Exception) { return failure("BODY_IDENTITY", "请求体车辆／账号身份与捕获身份不符") }
        val stamp = mutex.withLock {
            if (!currentLocked(frame, vehicleRequest) || run != null && run != refreshEpoch || isMessageCurrent?.invoke() == false) return stale()
            val shared = mutableState.value.vehicle?.raw?.optString("sharedFlag") in setOf("1", "true")
            val managementWrite = canonical in setOf("car_share_save", "car_share_cancel", "nfc_rename", "set_tire_sensor_setting") ||
                canonical == "set_property" && safeBody?.optString("commond") in setOf("91", "92")
            val nfcCleanup = canonical == "set_property" && safeBody?.optString("commond") == "91" &&
                safeBody.optString("commondParam") == "1"
            if (shared && managementWrite && !nfcCleanup) return failure("SHARED_READONLY", "共享车辆不允许修改分享或NFC钥匙")
            val accountId = if (vehicleRequest) frame.owner?.id else frame.account?.id
            if (!publicRequest && accountId in failedCredentials) return failure("AUTH_REQUIRED", "该账号登录态已失效，请更新 token", auth = true)
            if (vehicleRequest && canonical in SIDE_EFFECT_ENDPOINTS && accountId in unavailableRoutes && !nfcCleanup) {
                return failure("ROUTE_UNAVAILABLE", "请先刷新并成功核验车辆列表，再执行车辆操作")
            }
            sequence += 1
            tickets[responseKey] = sequence
            sequence
        }
        val reply = request(endpoint.copy(path = params.first), params.second, token, safeBody, frame, vehicleRequest, run, isMessageCurrent).let { result ->
            if (canonical in SIDE_EFFECT_ENDPOINTS && result.ok && result.data == false)
                result.copy(ok = false, message = result.message.ifBlank { "服务端未接受本次操作" }) else result
        }
        return try {
        val stored = if (canonical == "msg_list" || canonical == "msg_channel_list") withContext(Dispatchers.Default) { normalizeMessages(reply) } else reply
        mutex.withLock {
            if (!currentLocked(frame, vehicleRequest) || run != null && run != refreshEpoch || isMessageCurrent?.invoke() == false ||
                canonical == "user_info" && vehicleEpoch != frame.vehicleEpoch) {
                reply.observation?.discarded()
                return@withLock stale()
            }
            val credentialId = if (publicRequest) null else if (vehicleRequest) frame.owner?.id else frame.account?.id
            if (credentialId != null) {
                val newest = authEvidence[credentialId]?.takeIf { it.token == token }?.stamp ?: 0L
                if (reply.auth && stamp < newest) {
                    reply.observation?.discarded()
                    return@withLock stale()
                }
                if ((reply.ok || reply.auth) && stamp >= newest) authEvidence[credentialId] = AuthEvidence(token, stamp)
                if (reply.auth && credentialId !in failedCredentials) commitCouiState {
                    failedCredentials += credentialId
                    mutableState.value = mutableState.value.copy(noVehicleConfirmed = false)
                    // 新的失效回执仍须立刻撤销原生路由。
                    syncNativeLocked()
                }
                if (reply.ok && stamp > newest && credentialId in failedCredentials) commitCouiState {
                    // 已在途且更新的成功回执，也能恢复被先到的旧 401 暂停的凭据。
                    failedCredentials.remove(credentialId)
                    if (mutableState.value.error == REQUEST_AUTH_FAILED) {
                        mutableState.value = mutableState.value.copy(error = "")
                    }
                    syncNativeLocked()
                }
            }
            if (tickets[responseKey] == stamp) {
                val responses = mutableState.value.responses + (responseKey to stored) + when (canonical) {
                    "vehicle_set_items" -> mapOf("set_items" to reply)
                    "vehicle_set_info" -> mapOf("set_info" to reply)
                    else -> emptyMap()
                }
                val old = mutableState.value
                val account = frame.account
                val username = if (canonical == "user_info" && account != null)
                    CouiAccountNamePolicy.username(reply, account.userid) else ""
                val accounts = if (username.isEmpty()) old.accounts else old.accounts.map { saved ->
                    if (CouiAccountNamePolicy.sameIdentity(saved, account)) CouiAccountNamePolicy.confirm(saved, username) else saved
                }
                val batteryAlerts = when (canonical) {
                    "msg_unread", "msg_list" -> {
                        val vins = old.vehicles.filter { it.ownerAccountId == account?.id }.mapTo(mutableSetOf()) { it.vin }
                        val observed = CouiVehicleAlerts.fromMessages(reply, vins, System.currentTimeMillis())
                        old.batteryAlerts.filterKeys { it in vins } + observed.mapValues { (vin, at) ->
                            val prior = old.batteryAlerts[vin] ?: CouiBatteryAlert()
                            prior.copy(removedAt = maxOf(prior.removedAt, at))
                        }
                    }
                    "vehicle_home" -> {
                        val vin = frame.vehicle?.vin.orEmpty()
                        val at = if (reply.ok && frame.owner?.id == account?.id)
                            CouiVehicleAlerts.latestBatteryReport(reply.obj(), vin, System.currentTimeMillis()) else null
                        if (at == null) old.batteryAlerts else {
                            val prior = old.batteryAlerts[vin] ?: CouiBatteryAlert()
                            old.batteryAlerts + (vin to prior.copy(reportedAt = maxOf(prior.reportedAt, at)))
                        }
                    }
                    else -> old.batteryAlerts
                }
                val next = old.copy(accounts = accounts, responses = responses, batteryAlerts = batteryAlerts,
                    error = if (reply.auth) REQUEST_AUTH_FAILED else old.error)
                if (accounts != old.accounts) commitCouiState {
                    // 先落盘再发布快照；档案名变化不推进身份代次，也不让同批车辆响应失效。
                    persistLocked(next)
                    mutableState.value = next
                } else mutableState.value = next
            }
            // Callers retain the raw page as evidence; only the canonical cache is normalized.
            reply.observation?.adopted()
            reply
        } } catch (failure: Throwable) {
            reply.observation?.discarded()
            throw failure
        }
    }

    private suspend fun request(endpoint: CouiEndpoint, query: Map<String, String>, token: String, body: JSONObject?,
        frame: Frame, vehicle: Boolean, run: Long? = null, isMessageCurrent: (() -> Boolean)? = null,
        logAccount: CouiAccount? = null): CouiReply = coroutineScope {
        // Newly pasted credentials must not inherit the previously selected account's log scope.
        val account = logAccount?.takeIf { it.token == token }
            ?: listOfNotNull(frame.owner, frame.account).firstOrNull { it.token == token }
        val observed = java.util.concurrent.atomic.AtomicReference<CouiRequestObservation?>()
        val task = async(start = CoroutineStart.LAZY) {
            val observation = CouiNetworkLog.request(AppLog.account(app, account?.id.orEmpty(), "", "coui-api"), endpoint)
            observed.set(observation)
            try {
                val reply = api.execute(CouiApi.Request(endpoint, endpoint.path, query, token, body,
                    endpoint.id == "auth_login", observation = observation, sideEffect = endpoint.id in SIDE_EFFECT_ENDPOINTS,
                    isCurrent = isMessageCurrent))
                reply.copy(observation = reply.observation ?: observation)
            } catch (failure: Throwable) {
                observation.discarded()
                throw failure
            }
        }
        mutex.withLock {
            if (!currentLocked(frame, vehicle) || run != null && run != refreshEpoch || isMessageCurrent?.invoke() == false) {
                task.cancel()
                return@coroutineScope stale()
            }
            requests[task] = RequestScope(vehicle, run)
        }
        try {
            task.start()
            task.await()
        } catch (cancelled: CancellationException) {
            observed.get()?.discarded()
            currentCoroutineContext().ensureActive()
            stale()
        } finally {
            withContext(NonCancellable) { mutex.withLock { requests.remove(task) } }
        }
    }

    /** Normalize the cached UI page without discarding raw flags or paging metadata. */
    private fun normalizeMessages(reply: CouiReply): CouiReply = normalizeCouiMessageReply(reply)

    private fun captureLocked(): Frame {
        val s = mutableState.value
        val vehicle = s.vehicle
        return Frame(accountEpoch, vehicleEpoch, s.account, vehicle,
            vehicle?.let { v -> s.accounts.firstOrNull { it.id == v.ownerAccountId } })
    }
    private fun currentLocked(frame: Frame, vehicle: Boolean): Boolean {
        val s = mutableState.value
        return accountEpoch == frame.accountEpoch && CouiAccountNamePolicy.sameIdentity(s.account, frame.account) &&
            (!vehicle || vehicleEpoch == frame.vehicleEpoch && s.selectedVin == frame.vehicle?.vin &&
                s.vehicle?.ownerAccountId == frame.owner?.id &&
                s.vehicles.any { it.vin == frame.vehicle.vin && it.ownerAccountId == frame.owner?.id } &&
                s.accounts.any { CouiAccountNamePolicy.sameIdentity(it, frame.owner) })
    }
    private fun requireCurrentLocked(frame: Frame, vehicle: Boolean) { if (!currentLocked(frame, vehicle)) throw Rejected("账号或车辆已切换，旧操作未保存") }
    private fun advanceAccountLocked() {
        authHydration?.cancel()
        accountEpoch += 1
        vehicleEpoch += 1
        refreshEpoch += 1
        activeRefresh = null
        activeRefreshDone?.complete(Unit)
        activeRefreshDone = null
        vehicleListsReadAt = 0L
        mutableState.value = mutableState.value.copy(accountEpoch = accountEpoch, vehicleEpoch = vehicleEpoch, busy = false,
            noVehicleConfirmed = false)
        requests.keys.toList().forEach(Job::cancel)
        requests.clear()
        tickets.clear()
        authEvidence.clear()
    }
    private fun advanceVehicleLocked() {
        authHydration?.cancel()
        vehicleEpoch += 1
        mutableState.value = mutableState.value.copy(vehicleEpoch = vehicleEpoch)
        requests.filterValues { it.vehicle }.keys.toList().forEach(Job::cancel)
        requests.entries.removeAll { it.value.vehicle }
    }
    private suspend fun verifiedAccount(token: String, uid: String): CouiAccount = withContext(Dispatchers.IO) {
        val saved = storage.load()
        val created = storage.createAccount(token, uid, "")
        CouiAccountRetention.restoredId(saved, uid)?.let { created.copy(id = it) } ?: created
    }
    private suspend fun persistLocked(next: CouiState, proofs: List<CouiAccountRetention.Proof> = emptyList(),
        retirement: CouiAccountRetention.Retired? = null) = withContext(Dispatchers.IO) {
        val previous = storage.load()
        val retainedProofs = previous.proofs.filter { prior -> proofs.none { it.id == prior.id } && next.accounts.any { CouiAccountRetention.matches(prior, it) } }
        storage.save(CouiAccountStorage.Snapshot(next.accounts, next.currentAccountId, next.selectedVin,
            next.vehicle?.ownerAccountId.orEmpty(), next.vehicles,
            previous.retired + listOfNotNull(retirement), retainedProofs + proofs.map { CouiAccountRetention.mergeHistory(previous, it) }))
    }
    private suspend fun syncNativeLocked(strict: Boolean = false) {
        // 与原生路由使用同一份认证证据；网络错误不冒充 token 失效。
        mutableState.value = mutableState.value.copy(failedAccountIds = failedCredentials.toSet())
        val s = mutableState.value
        val account = s.account
        val routes = JSONArray()
        // 原生桥以 VIN 寻址，只投影一条执行路由；当前明确选中的账号优先，不能覆盖完整账号关联。
        s.vehicles.groupBy { it.vin }.values.forEach { entries ->
            val vehicle = entries.firstOrNull { it.vin == s.selectedVin && it.ownerAccountId == s.vehicle?.ownerAccountId }
                ?: entries.minBy { if (it.isSharedVehicle()) 1 else 0 }
            val owner = s.accounts.firstOrNull { it.id == vehicle.ownerAccountId }
            // 只用 failedCredentials（凭据真失效）判定，不再看 unavailableRoutes：
            // 后者是「这一次请求没拿到」，一次网络抖动就会把原生车控凭据清空并抬 vehicleEpoch，
            // 让正在等待的车控被判 stale。断网时保留上一次的 routes 才是正确行为。
            if (owner != null && owner.id !in failedCredentials) routes.put(JSONObject().put("vin", vehicle.vin).put("name", vehicle.name)
                .put("accountId", owner.id).put("token", owner.token).put("uid", owner.userid))
        }
        val selectedOwner = s.accounts.firstOrNull { it.id == s.vehicle?.ownerAccountId }
        val doc = JSONObject().put("accountId", account?.id ?: "coui_empty").put("token", account?.token ?: "")
            .put("uid", account?.userid ?: "").put("vin", s.selectedVin).put("name", s.vehicle?.name ?: "").put("vehicles", routes)
            .put("vehicleAccountId", selectedOwner?.id.orEmpty()).put("vehicleToken", selectedOwner?.token.orEmpty())
            .put("vehicleUid", selectedOwner?.userid.orEmpty())
        try {
            withContext(NonCancellable + Dispatchers.IO) {
                // 读-改-写：PanelStore 里的账号档案还带着 vehicles / vin / bindingUid /
                // credentialRev / addedAt / mode / aggregateVin / legacyClosed 以及用户的
                // noSign（「参与批量签到」）。旧实现用只含 6 个字段的新对象整体覆盖，
                // 会把用户的开关与档案静默重置，必须先把原文档读出来再逐字段合并。
                val poolState = PanelStore.readState(app, AccountPool.KEY)
                check(poolState.available)
                val previous = poolState.value?.let { raw ->
                    JSONObject(raw).also { check(it.optDouble("v", 0.0) == 1.0 && it.optJSONArray("accounts") != null) }
                }
                val existing = HashMap<String, JSONObject>()
                previous?.optJSONArray("accounts")?.couiObjects()?.forEach { row ->
                    row.optString("id").takeIf { it.isNotBlank() }?.let { existing[it] = row }
                }
                val rows = JSONArray()
                s.accounts.forEach { item ->
                    val base = existing[item.id]?.let { JSONObject(it.toString()) } ?: CouiAccountRetention.accountPreferences(app, item.id)
                    base.put("id", item.id).put("token", item.token).put("uid", item.userid).put("label", item.name)
                    // invalidAt：只在真的失效时写时间，恢复后清回 0。
                    base.put("invalidAt", if (item.id in failedCredentials) {
                        base.optLong("invalidAt").takeIf { it > 0 } ?: System.currentTimeMillis()
                    } else 0L)
                    if (!base.has("noSign")) base.put("noSign", false)
                    if (!base.has("addedAt")) base.put("addedAt", System.currentTimeMillis())
                    rows.put(base)
                }
                val next = (previous?.let { JSONObject(it.toString()) } ?: JSONObject())
                    .put("v", 1).put("active", s.currentAccountId).put("accounts", rows)
                check(PanelStore.put(app, AccountPool.KEY, next.toString()))
                NativeStore.updateSessionV2(app, doc)
            }
        } catch (failure: Exception) {
            mutableState.value = mutableState.value.copy(error = "账号已保存，原生会话同步失败；下次刷新会重试")
            if (strict) throw IllegalStateException("ACCOUNT_CREDENTIAL_REVOCATION_INCOMPLETE", failure)
        }
    }

    private fun resolve(endpoint: CouiEndpoint, input: Map<String, String>, frame: Frame): Pair<String, Map<String, String>> {
        val today = LocalDate.now()
        val vin = frame.vehicle?.vin.orEmpty()
        // 车辆类接口用属主凭据发请求（见 callCaptured 的 token 选择），uid 也必须取属主：
        // 聚合模式下当前账号 ≠ 车辆属主时，混用会带着 A 的 token 报 B 的 uid。
        val uid = if (isVehicle(endpoint.id)) frame.owner?.userid.orEmpty().ifBlank { frame.account?.userid.orEmpty() }
        else frame.account?.userid.orEmpty()
        for (key in listOf("vin", "vinNo", "vcu")) require(input[key].isNullOrEmpty() || input[key] == vin)
        for (key in listOf("uid", "userId", "userid")) require(input[key].isNullOrEmpty() || input[key] == uid)
        val values = input.toMutableMap()
        values["vin"] = vin
        values["uid"] = uid
        values["month_dot"] = (input["month_dot"] ?: input["month"] ?: today.format(DateTimeFormatter.ofPattern("yyyy.MM"))).replace('-', '.')
        values["month_dash"] = (input["month_dash"] ?: input["month"] ?: today.toString().take(7)).replace('.', '-')
        values["date"] = input["date"] ?: today.toString()
        values["date_dash"] = (input["date_dash"] ?: values.getValue("date")).replace('.', '-')
        val home = mutableState.value.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
        values["carUid"] = if (home?.optString("vinNo") == vin) home.opt("bindingUserId")?.toString().orEmpty() else frame.vehicle?.raw?.opt("bindingUserId")?.toString().orEmpty()
        if (input.containsKey("carUid")) require(input["carUid"] == values["carUid"])
        if ("integralId" !in values) values["integralId"] = mutableState.value.responses["integral_total"]?.takeIf { it.ok }?.obj()?.optString("uuid").orEmpty()
        fun fill(template: String): String = Regex("\\{([A-Za-z_]+)\\}").replace(template) { match ->
            values[match.groupValues[1]]?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("MISSING")
        }
        val path = fill(endpoint.path)
        require(!path.contains('?') && !path.contains('#') && !path.contains("..") && path.none { it.code < 32 })
        val query = LinkedHashMap<String, String>()
        if (endpoint.id == "custom_audio_list") {
            require(input["vehicleAction"].isNullOrEmpty() || input["vehicleAction"] in setOf("1", "2", "3", "4"))
        }
        endpoint.query.forEach { (key, template) ->
            val value = if (endpoint.id == "custom_audio_list" && key == "vehicleAction") input[key].orEmpty()
                else if (template.isEmpty()) "" else if (!template.contains('{') && !input[key].isNullOrEmpty()) input.getValue(key) else fill(template)
            if (value.isNotEmpty()) query[key] = value
        }
        return path to query
    }

    private fun validateBody(id: String, input: JSONObject?, frame: Frame, tireSetting: CouiTirePressurePolicy.Setting? = null): JSONObject? {
        val body = input?.let { JSONObject(it.toString()) } ?: return null
        val vin = frame.vehicle?.vin.orEmpty()
        if (isVehicle(id)) {
            for (key in listOf("vin", "vinNo", "vcu")) if (body.has(key)) require(body.opt(key) is String && body.getString(key) == vin)
            when (id) {
                "set_property" -> {
                    require(body.optString("vcu") == vin)
                    require(body.opt("commond") is String && body.opt("commondParam") is String)
                    val command = body.getString("commond")
                    val parameter = body.getString("commondParam")
                    require(command in SETTING_COMMANDS && parameter.length <= 1024 && parameter.none { it.code < 32 } && validSetting(command, parameter))
                    require(body.opt("version") is String && body.getString("version") in setOf("", "v2"))
                    if (command == "45") require(body.getString("version").isEmpty())
                }
                "set_tire_sensor_setting" -> {
                    require(tireSetting != null && CouiTirePressurePolicy.writeBody(tireSetting, body) != null)
                }
                "set_custom_driving_mode_enable" -> {
                    require(io.github.lswlc33.zeehowebnext.vehicle.settings.CouiCustomDriveModePolicy.validEnableBody(body, vin))
                }
                "set_custom_driving_mode_setting" -> {
                    require(io.github.lswlc33.zeehowebnext.vehicle.settings.CouiCustomDriveModePolicy.validSettingBody(body, vin))
                }
                "set_property2", "set_sound_size", "set_lowpower", "set_charge_power" -> require(body.optString("vcu") == vin)
                "set_low_power_phone_remind" -> {
                    require(body.optString("vinNo") == vin)
                    require(body.opt("lowPowerPhoneReminder") is Number && body.getInt("lowPowerPhoneReminder") in 0..1 &&
                        body.getDouble("lowPowerPhoneReminder") == body.getInt("lowPowerPhoneReminder").toDouble())
                    for (key in listOf("lowPowerPhoneReminderStartTime", "lowPowerPhoneReminderEndTime")) {
                        val value = body.opt(key)
                        require(value is String && value.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9])?")))
                    }
                }
                "car_ctrl_v2" -> require(body.optString("vin") == vin)
                "wallpaper_use", "car_share_save", "nfc_rename" -> {
                    require(body.optString("vinNo") == vin)
                    when (id) {
                        "wallpaper_use" -> {
                            val wallpaperId = body.opt("wallpaperId")
                            require(wallpaperId is Number && body.keys().asSequence().toSet() == setOf("vinNo", "wallpaperId") &&
                                wallpaperId.toString().matches(Regex("[0-9]{1,19}")) && wallpaperId.toString().toLongOrNull() != null)
                        }
                        "car_share_save" -> require(body.optString("sharePhone").matches(Regex("[0-9]{11}")) && body.optString("shareType") == "permanent")
                        "nfc_rename" -> require(body.optString("nfcId").isNotBlank() && body.optString("nfcName").trim().length in 1..20)
                    }
                }
                "wallpaper_bt_report" -> {
                    require(body.optString("jobId").matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) && body.opt("success") is Boolean)
                    require(body.keys().asSequence().all { it in setOf("jobId", "success", "reason") })
                    if (body.has("reason") && body.opt("reason") != JSONObject.NULL) {
                        val reason = body.opt("reason")
                        require(reason is String && reason.length <= 256 && reason.none { it.code < 32 || it.code == 127 })
                    }
                }
                "net_unlock" -> require(body.optString("vinNo") == vin && body.opt("lockFlag") is Number)
                "car_cmd" -> require(JSONObject(body.getString("param")).getString("vinNo") == vin)
            }
        }
        return body
    }

    private fun parseVehicles(rows: JSONArray, ownerId: String): List<CouiVehicle> {
        val result = ArrayList<CouiVehicle>(rows.length())
        val vins = HashSet<String>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            // 单行脏数据不该让整个账号一辆车都刷不出来：跳过坏行，其余照常返回。
            val vin = row.optString("vinNo").trim()
            if (!vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) || !vins.add(vin)) {
                // 用仓库层已有的日志入口（不新增 API）：application 级别的诊断事件。
                AppLog.event(app, "vehicle", "skip invalid vehicle row", "parse", "warn", "index=$i")
                continue
            }
            result += CouiVehicle(vin, row.optString("vehicleName", "未命名车辆"), ownerId, JSONObject(row.toString()))
        }
        return result
    }
    private fun mergeVehicles(vehicles: List<CouiVehicle>, accounts: List<CouiAccount>): List<CouiVehicle> {
        val rank = accounts.mapIndexed { index, a -> a.id to index }.toMap()
        // 列表属于账号，不是全局车库；同 VIN 在不同账号下的车主/共享权限都要保留。
        return vehicles.filter { it.ownerAccountId in rank }.distinctBy { it.ownerAccountId to it.vin }
            .sortedBy { rank.getValue(it.ownerAccountId) }
    }
    private fun propertyBody(command: String, value: String, vin: String, version: String = "v2") = JSONObject()
        .put("commond", command).put("commondParam", value).put("relatedFunctions", JSONObject.NULL).put("vcu", vin).put("version", version)
    private fun validSetting(command: String, value: String): Boolean {
        if (command == "101") return runCatching {
            val data = JSONObject(value)
            val soundType = data.opt("soundType")
            val nr = data.opt("nr")
            soundType is Number && soundType.toInt().toDouble() == soundType.toDouble() && soundType.toInt() in 1..4 &&
                nr is String && nr.matches(Regex("[0-9]{1,3}")) && nr.toInt() in 1..CouiSoundFrame.MAX_AUDIO_NO
        }.getOrDefault(false)
        if (command == "63" && value.startsWith("{")) return runCatching {
            val data = JSONObject(value)
            val speed = data.opt("speed")
            data.optString("rideModel") in setOf("eco", "street", "sport") && speed is Number &&
                speed.toDouble().isFinite() && speed.toDouble() == data.optInt("speed").toDouble() && data.optInt("speed") in 0..999
        }.getOrDefault(false)
        val n = value.toIntOrNull() ?: return false
        return when (command) {
            "2", "3", "5" -> n in 1..2
            "54" -> n in setOf(1, 3, 5)
            "61" -> n in 0..3
            "62", "81", "82" -> n in 0..2
            "33", "58" -> n in 3..180
            "108" -> n in 1..120
            "152", "153", "154" -> n in 1..24
            "150", "151" -> n in 1..4
            "158" -> n in 1..3
            "45" -> n > 0
            "63" -> n == 1
            "69" -> n in setOf(10, 15, 20, 25)
            "92" -> n > 0
            "142", "136", "137", "149" -> CouiVehicleSettingPolicy.validButtonCode(command, n)
            else -> n in 0..1
        }
    }
    private fun isVehicle(id: String): Boolean = id.startsWith("ride_month:") || id in VEHICLE_ENDPOINTS || id == "set_items" || id == "set_info"
    private fun failure(code: String, message: String, auth: Boolean = false) = CouiReply(code = code, message = message, auth = auth)
    private fun stale() = failure("STALE", "账号或车辆已切换，已丢弃旧响应；操作可能已送达，不会自动重发")

    companion object {
        private const val VISIBLE_FRESH_MS = 3_000L
        private const val VEHICLE_LIST_INTERVAL_MS = 5 * 60_000L
        private const val REQUEST_AUTH_FAILED = "该请求所属账号登录态失效，请更新 token"
        // 说明：此处曾有 内置测试凭据与首次冷启动自动导入逻辑，
        // 已按安全审计移除——凭据只能由用户在「添加账号」里自己粘贴/抓取。
        private val PUBLIC_ENDPOINTS = setOf("auth_captcha", "auth_sms", "auth_login")
        // GET mutations are explicitly classified too; no background refresh invokes these endpoints.
        internal val SIDE_EFFECT_ENDPOINTS = setOf("auth_captcha", "auth_sms", "auth_login", "adjust_by_share", "post_publish", "post_like", "post_share", "post_delete",
            "msg_read_all", "msg_del_all", "msg_channel_read_all", "msg_channel_read", "msg_channel_delete", "msg_channel_del_all", "car_share_save", "car_share_cancel", "nfc_rename", "wallpaper_bt_report", "wallpaper_use", "wallpaper_delete", "wallpaper_save", "custom_audio_add", "custom_audio_delete",
            "set_motoPlay", "set_property", "set_property2", "set_sound_size", "set_lowpower", "set_low_power_phone_remind", "set_charge_power", "set_tire_sensor_setting", "set_custom_driving_mode_enable", "set_custom_driving_mode_setting", "car_horn", "car_ctrl_v2", "car_cmd", "net_unlock") + CouiMallEndpoints.writes
        private val VEHICLE_ENDPOINTS = setOf("car_share_list", "car_share_save", "car_share_cancel", "nfc_list", "nfc_rename", "nfc_write_status", "wallpaper_bt_report", "vehicle_home", "battery_info", "tire_monitor", "tire_stats_24h", "tire_stats_7d", "tire_sensor_setting", "set_tire_sensor_setting",
            "vehicle_set_items", "vehicle_set_info", "custom_driving_mode", "set_custom_driving_mode_enable", "set_custom_driving_mode_setting", "vcu_lock_status", "ride_home", "ride_month", "ride_track", "analyse", "service_recharge", "ota_records",
            "wallpaper_page", "wallpaper_count", "wallpaper_detail", "wallpaper_vehicle", "wallpaper_use", "wallpaper_progress", "wallpaper_delete", "wallpaper_save",
            "theme_list", "ota_info", "ota_content", "ota_check_version", "ota_status", "ota_list", "ota_redpoint", "ota_upstatus", "car_horn", "car_ctrl_v2", "car_cmd", "net_unlock",
            "set_motoPlay", "set_property", "set_property2", "set_sound_size", "set_lowpower", "set_low_power_phone_remind", "charge_power_options", "set_charge_power", "custom_audio_list", "custom_audio_add", "custom_audio_delete")
        private val SETTING_COMMANDS = setOf("101", "45", "71", "91", "92", "2", "3", "5", "32", "33", "51", "54", "55", "56", "57", "58", "59", "61", "62", "63", "38", "64", "69", "66", "72", "73", "74", "81", "82", "90", "103", "107", "108", "136", "137", "142", "149", "150", "151", "152", "153", "154", "156", "158", "160", "161", "109", "180", "181")
    }
}

/** Preserve server fields, raw flags and paging metadata; normalize only the UI list. */
internal fun normalizeCouiMessageReply(reply: CouiReply): CouiReply {
    val data = reply.data as? JSONObject ?: return reply
    val raw = data.optJSONArray("messageVOList") ?: data.optJSONArray("list") ?: return reply
    val rows = JSONArray()
    for (i in 0 until raw.length()) {
        val row = raw.optJSONObject(i) ?: continue
        val normalized = JSONObject(row.toString())
        if (data.optJSONArray("messageVOList") != null) {
            val extra = row.optJSONObject("extra") ?: runCatching { JSONObject(row.optString("extra")) }.getOrNull() ?: JSONObject()
            var address = extra.optString("address")
            runCatching { JSONObject(address).optString("address").takeIf(String::isNotBlank)?.let { address = it } }
            val location = extra.optString("location").split(',')
            normalized.put("id", row.couiText("id", "messageId", fallback = ""))
                .put("type", row.optString("messageType"))
                .put("title", row.optString("content"))
                .put("time", row.couiText("messageTime", "messageTimeStr", fallback = ""))
                .put("timeShort", row.optString("messageTimeStr"))
                .put("detail", extra.optString("detail"))
                .put("address", address)
                .put("lat", location.getOrNull(0)?.trim().orEmpty())
                .put("lng", location.getOrNull(1)?.trim().orEmpty())
                .put("thumb", extra.couiText("addressThumbnail", "imageUrl", fallback = "")
                    .ifBlank { row.couiText("imageUrl", "addressThumbnail", fallback = "") })
        }
        rows.put(normalized.put("unread", row.vehicleMessageUnread()))
    }
    return reply.copy(data = JSONObject(data.toString()).put("list", rows))
}
