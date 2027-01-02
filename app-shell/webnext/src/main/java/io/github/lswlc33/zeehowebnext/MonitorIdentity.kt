package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Canonical background authority. GATE never acquires NativeStore.LOCK or performs network/crypto IO. */
internal object MonitorIdentity {
    private val GATE = Any()
    private const val LEASE_MS = 60 * 60_000L
    private const val PREFS = "monitor_grants_v1"
    private var clockSource: java.util.function.LongSupplier = java.util.function.LongSupplier { System.currentTimeMillis() }
    private fun now() = clockSource.asLong
    class AccountTicket internal constructor(
        @JvmField val accountId: String, @JvmField val uidDigest: String,
        @JvmField val credentialVersion: String, @JvmField val grantVersion: String,
        @JvmField val expiresAt: Long, @JvmField val origin: String,
        @JvmField val accountKey: String, internal val token: String, internal val uid: String,
        internal val root: String, internal val backgroundVersion: Long,
    )
    class VehicleTicket internal constructor(
        @JvmField val accountTicket: AccountTicket, @JvmField val ownerId: String,
        @JvmField val ownerUidDigest: String, @JvmField val vin: String,
        @JvmField val vehicleKey: String, @JvmField val membershipVersion: String,
        @JvmField val name: String,
        @JvmField val selectionVersion: String = "",
        // Only the two stored sample stamps can cross a restart. Live tickets always rotate.
        @JvmField val sampleSelection: String = selectionVersion,
        @JvmField val sampleMembership: String = membershipVersion,
    )
    fun interface RevocationListener { fun revoked(context: Context, accountKeys: Set<String>, vehicleKeys: Set<String>) }
    enum class RevocationReason { LEASE_EXPIRED, CLOCK_INVALID, ACCOUNT_REMOVED, CREDENTIAL_CHANGED, MEMBERSHIP_REMOVED, BACKGROUND_DISABLED }
    /** One immutable event per publication; retained safely even across nested callbacks. */
    class RevocationEvent internal constructor(accounts: Map<String, RevocationReason>, vehicles: Map<String, RevocationReason>) {
        @JvmField val accountReasons: Map<String, RevocationReason> = java.util.Collections.unmodifiableMap(LinkedHashMap(accounts))
        @JvmField val vehicleReasons: Map<String, RevocationReason> = java.util.Collections.unmodifiableMap(LinkedHashMap(vehicles))
    }
    fun interface ReasonedRevocationListener { fun revoked(context: Context, event: RevocationEvent) }
    private val reasonedListeners = CopyOnWriteArrayList<ReasonedRevocationListener>()
    @JvmStatic fun addReasonedRevocationListener(listener: ReasonedRevocationListener) { reasonedListeners.addIfAbsent(listener) }
    @JvmStatic fun removeReasonedRevocationListener(listener: ReasonedRevocationListener) { reasonedListeners.remove(listener) }
    private val listeners = CopyOnWriteArrayList<RevocationListener>()
    @JvmStatic fun addRevocationListener(listener: RevocationListener) { listeners.addIfAbsent(listener) }
    @JvmStatic fun removeRevocationListener(listener: RevocationListener) { listeners.remove(listener) }
    private class Grant(var deadline: Long, val version: String = UUID.randomUUID().toString())
    private class State(val context: Context) {
        var snapshot: CouiAccountStorage.Snapshot? = null
        val grants = linkedMapOf<String, Grant>()
        val credentials = hashMapOf<String, Pair<String, String>>()
        val restoredCredentials = hashMapOf<String, String>()
        val members = hashMapOf<String, String>()
        val selections = linkedMapOf<String, Pair<String, VehicleTicket>>()
        val notificationCohorts = hashMapOf<String, Pair<Set<String>, String>>()
        val restoredNotificationCohorts = hashMapOf<String, Pair<Set<String>, String>>()
        val restoredSamples = hashMapOf<String, JSONObject>()
        var notificationRestorationPending = true
        var enabled = NativeStore.backgroundEnabled(context)
        var background = 0L
        var clock = 0L
        init {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = now()
            val savedAt = p.getLong("at", 0)
            if (savedAt > 0 && now >= savedAt) runCatching {
                val rows = JSONObject(p.getString("leases", "{}") ?: "{}")
                rows.keys().forEach { id ->
                    val row = rows.getJSONObject(id)
                    val deadline = row.getLong("until")
                    if (deadline > now && deadline <= savedAt + LEASE_MS && row.optString("credential").isNotBlank()) {
                        grants[id] = Grant(deadline)
                        restoredCredentials[id] = row.getString("credential")
                    }
                }
            }
            val notificationAt = p.getLong("notification_at", 0)
            if (enabled && notificationAt > 0 && now >= maxOf(savedAt, notificationAt)) runCatching {
                val rows = JSONObject(p.getString("notification_cohorts", "{}") ?: "{}")
                rows.keys().forEach { key ->
                    val row = rows.getJSONObject(key)
                    val values = row.getJSONArray("sources")
                    val sources = (0 until values.length()).map { values.getString(it) }.toSet()
                    val version = row.getString("version")
                    if (key.matches(Regex("vin:[a-f0-9]{64}")) && sources.isNotEmpty() && version.isNotBlank())
                        restoredNotificationCohorts[key] = sources to version
                    if (key in restoredNotificationCohorts && row.optString("sampleSelection").isNotBlank() &&
                        row.optString("sampleMembership").isNotBlank()) restoredSamples[key] = row
                }
            }
            clock = now
        }
    }
    private val states = hashMapOf<String, State>()
    private fun root(c: Context) = c.filesDir.absolutePath
    private fun ensure(c: Context) { CouiAccountRetention.monitorSnapshot(c) }
    /** Called under canonical publication, independent of any UI route/epoch. */
    fun published(c: Context, snapshot: CouiAccountStorage.Snapshot) = synchronized(GATE) {
        val s = states.getOrPut(root(c)) { State(c.applicationContext) }
        val now = now()
        val previous = s.snapshot
        if (previous != null && previous.activeId != snapshot.activeId) {
            val old = previous.accounts.firstOrNull { it.id == previous.activeId }
            if (old != null && snapshot.accounts.any { it.id == old.id && it.userid == old.userid && it.token == old.token })
                s.grants[old.id] = Grant(now + LEASE_MS, s.grants[old.id]?.version ?: UUID.randomUUID().toString())
        }
        // Initial process restoration never manufactures a new lease for a stored previous active account.
        val oldAccounts = previous?.accounts.orEmpty().associateBy { it.id }
        val revokedAccounts = linkedMapOf<String, RevocationReason>()
        val revokedVehicles = linkedMapOf<String, RevocationReason>()
        oldAccounts.values.forEach { old ->
            if (snapshot.accounts.none { it.id == old.id && it.token == old.token && it.userid == old.userid }) {
                val reason = if (snapshot.accounts.none { it.id == old.id }) RevocationReason.ACCOUNT_REMOVED else RevocationReason.CREDENTIAL_CHANGED
                revokedAccounts[CouiAccountRetention.scopeKey(old.id, old.userid, "")] = reason
                s.grants.remove(old.id)
                previous?.proofs?.firstOrNull { it.id == old.id }?.vins?.forEach { revokedVehicles[CouiAccountRetention.scopeKey(old.id, old.userid, it)] = reason }
            }
        }
        val currentMembers = linkedSetOf<String>()
        snapshot.accounts.forEach { a ->
            val credential = CouiAccountRetention.verified(a, emptyList()).credentialDigest + ":" + CouiAccountRetention.uidDigest(a.userid)
            if (s.restoredCredentials[a.id]?.let { it != credential } == true) s.grants.remove(a.id)
            if (s.credentials[a.id]?.first != credential) s.credentials[a.id] = credential to UUID.randomUUID().toString()
            snapshot.proofs.firstOrNull { CouiAccountRetention.matches(it, a) }?.vins?.forEach { vin ->
                val key = CouiAccountRetention.scopeKey(a.id, a.userid, vin)
                currentMembers += key
                s.members.putIfAbsent(key, UUID.randomUUID().toString())
            }
        }
        s.members.keys.toList().filter { it !in currentMembers }.forEach { revokedVehicles.putIfAbsent(it, RevocationReason.MEMBERSHIP_REMOVED); s.members.remove(it) }
        s.credentials.keys.retainAll(snapshot.accounts.map { it.id }.toSet())
        s.restoredCredentials.clear()
        // Rotate/revoke old credentials before granting the current canonical identity.
        snapshot.accounts.firstOrNull { it.id == snapshot.activeId }?.let { a ->
            if (s.grants[a.id]?.deadline != Long.MAX_VALUE)
                s.grants[a.id] = Grant(Long.MAX_VALUE, s.grants[a.id]?.version ?: UUID.randomUUID().toString())
        }
        s.snapshot = snapshot
        prune(s, now)
        selectVehicles(s)
        persist(s, now)
        if (revokedAccounts.isNotEmpty() || revokedVehicles.isNotEmpty()) notify(s, revokedAccounts, revokedVehicles)
    }
    private fun persist(s: State, now: Long) {
        val rows = JSONObject()
        s.grants.filterValues { it.deadline != Long.MAX_VALUE && it.deadline > now }.forEach { (id, g) ->
            rows.put(id, JSONObject().put("until", g.deadline).put("credential", s.credentials[id]?.first.orEmpty()))
        }
        s.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("leases", rows.toString()).putLong("at", now).apply()
    }
    private fun notify(s: State, accounts: Set<String>, vehicles: Set<String>, reason: RevocationReason) =
        notify(s, accounts.associateWith { reason }, vehicles.associateWith { reason })
    private fun notify(s: State, accounts: Map<String, RevocationReason>, vehicles: Map<String, RevocationReason>) {
        val event = RevocationEvent(accounts, vehicles)
        reasonedListeners.forEach { runCatching { it.revoked(s.context, event) } }
        listeners.forEach { runCatching { it.revoked(s.context, event.accountReasons.keys, event.vehicleReasons.keys) } }
    }
    private fun prune(s: State, now: Long) {
        val expired = s.grants.filter { (id, g) -> id != s.snapshot?.activeId && (g.deadline <= now || now < s.clock) }.keys
        val accounts = linkedSetOf<String>(); val vehicles = linkedSetOf<String>()
        expired.forEach { id ->
            s.grants.remove(id)
            s.snapshot?.accounts?.firstOrNull { it.id == id }?.let { a ->
                accounts += CouiAccountRetention.scopeKey(id, a.userid, "")
                s.snapshot?.proofs?.firstOrNull { CouiAccountRetention.matches(it, a) }?.vins?.forEach { vehicles += CouiAccountRetention.scopeKey(id, a.userid, it) }
            }
        }
        val clockInvalid = now < s.clock
        s.clock = now
        if (accounts.isNotEmpty()) notify(s, accounts, vehicles, if (clockInvalid) RevocationReason.CLOCK_INVALID else RevocationReason.LEASE_EXPIRED)
    }
    @JvmStatic fun backgroundChanged(c: Context, enabled: Boolean) {
        ensure(c)
        synchronized(GATE) {
            val s = states[root(c)] ?: return
            s.enabled = enabled; s.background++
            selectVehicles(s)
            if (!enabled) notify(s, s.snapshot?.accounts.orEmpty().map { CouiAccountRetention.scopeKey(it.id, it.userid, "") }.toSet(), s.members.keys.toSet(), RevocationReason.BACKGROUND_DISABLED)
        }
    }
    fun removing(c: Context, id: String) = synchronized(GATE) {
        val s = states[root(c)] ?: return@synchronized
        val a = s.snapshot?.accounts?.firstOrNull { it.id == id } ?: return@synchronized
        s.grants.remove(id)
        selectVehicles(s)
        val vehicles = s.snapshot?.proofs?.firstOrNull { it.id == id }?.vins.orEmpty().map { CouiAccountRetention.scopeKey(id, a.userid, it) }.toSet()
        notify(s, setOf(CouiAccountRetention.scopeKey(id, a.userid, "")), vehicles, RevocationReason.ACCOUNT_REMOVED)
        persist(s, now())
    }
    /** Already admitted history retains its frozen owner after normal lease expiry; destructive changes still revoke. */
    @JvmStatic fun historyAuthorized(c: Context, t: VehicleTicket): Boolean = synchronized(GATE) {
        val s = states[root(c)] ?: return@synchronized false
        t.accountTicket.root == root(c) && s.credentials[t.ownerId]?.second == t.accountTicket.credentialVersion &&
            s.background == t.accountTicket.backgroundVersion && s.members[t.vehicleKey] == t.membershipVersion &&
            CouiAccountRetention.vehicleAllowed(c, t.ownerId, t.accountTicket.token, t.accountTicket.uid, t.vin)
    }
    @JvmStatic fun commitHistory(c: Context, t: VehicleTicket, action: Runnable): Boolean = synchronized(GATE) {
        if (!historyAuthorized(c, t)) false else { action.run(); true }
    }
    /** Deletion/recovery barriers participate in the same commit boundary. */
    fun barrier(c: Context, action: () -> Unit) = synchronized(GATE) { action() }
    private fun account(s: State, id: String, origin: String = "monitor"): AccountTicket? {
        val a = s.snapshot?.accounts?.firstOrNull { it.id == id } ?: return null
        if (!CouiAccountRetention.accountAllowed(s.context, a.id, a.token, a.userid)) return null
        val g = s.grants[id]
        if (origin == "monitor" && (!s.enabled || g == null || g.deadline <= now())) return null
        return AccountTicket(a.id, CouiAccountRetention.uidDigest(a.userid), s.credentials[id]?.second ?: return null,
            g?.version ?: "widget", g?.deadline ?: 0L, origin, CouiAccountRetention.scopeKey(a.id, a.userid, ""),
            a.token, a.userid, root(s.context), s.background)
    }
    @JvmStatic fun accounts(c: Context): List<AccountTicket> {
        ensure(c)
        return synchronized(GATE) {
            val s = states[root(c)] ?: return emptyList()
            prune(s, now())
            s.snapshot?.accounts.orEmpty().mapNotNull { account(s, it.id) }
        }
    }
    @JvmStatic fun vehicles(c: Context): List<VehicleTicket> {
        val accounts = accounts(c)
        return synchronized(GATE) { accounts.flatMap { a ->
            val s = states[root(c)] ?: return@flatMap emptyList()
            s.snapshot?.proofs?.firstOrNull { it.id == a.accountId }?.vins.orEmpty().mapNotNull { vehicle(s, a, it) }
        } }
    }
    /** Physical identity is for scheduling/presentation only; vehicleKey stays account-scoped. */
    @JvmStatic fun physicalVehicleKey(vin: String): String = "vin:" + CouiAccountRetention.uidDigest(vin)
    @JvmStatic fun pollingVehicles(c: Context): List<VehicleTicket> {
        ensure(c)
        return synchronized(GATE) {
            val s = states[root(c)] ?: return emptyList()
            prune(s, now())
            selectVehicles(s)
        }
    }
    @JvmStatic fun monitoredVehicles(c: Context): List<VehicleTicket> = pollingVehicles(c).filter { it.accountTicket.origin == "monitor" }
    private fun selectVehicles(s: State): List<VehicleTicket> {
        val snapshot = s.snapshot ?: return emptyList()
        val widgets = widgetKeys[root(s.context)].orEmpty()
        val allCandidates = snapshot.accounts.flatMap { owner ->
            val monitor = account(s, owner.id)
            val a = monitor ?: account(s, owner.id, "widget") ?: return@flatMap emptyList()
            snapshot.proofs.firstOrNull { CouiAccountRetention.matches(it, owner) }?.vins.orEmpty().mapNotNull { vin ->
                val t = vehicle(s, a, vin) ?: return@mapNotNull null
                if (monitor != null || t.vehicleKey in widgets) t else null
            }
        }
        val cohorts = allCandidates.filter { it.accountTicket.origin == "monitor" }.groupBy { it.vin }
        val priorCohorts = s.notificationCohorts.toMap()
        s.notificationCohorts.keys.retainAll(cohorts.keys)
        cohorts.forEach { (vin, tickets) ->
            val sources = tickets.map { t -> listOf(t.vehicleKey, t.accountTicket.credentialVersion,
                t.accountTicket.grantVersion, t.membershipVersion, t.accountTicket.backgroundVersion.toString()).joinToString(":") }.toSet()
            val previous = s.notificationCohorts[vin]
            val restored = s.restoredNotificationCohorts[physicalVehicleKey(vin)]?.takeIf { old ->
                old.first.any { it in durableNotificationSources(s, tickets) }
            }
            val version = previous?.takeIf { old -> old.first.any { it in sources } }?.second
                ?: restored?.second ?: UUID.randomUUID().toString()
            s.notificationCohorts[vin] = sources to version
        }
        val candidates = allCandidates.sortedWith(compareBy<VehicleTicket> { if (it.accountTicket.origin == "monitor") 0 else 1 }
            .thenBy { t -> if (snapshot.vehicles?.firstOrNull { it.ownerAccountId == t.ownerId && it.vin == t.vin }?.isSharedVehicle() == false) 0 else 1 }
            .thenBy { if (it.ownerId == snapshot.activeId) 0 else 1 })
            .distinctBy { it.vin }
        val previous = s.selections.toMap()
        s.selections.clear()
        val elected = candidates.map { t ->
            val a = t.accountTicket
            val signature = listOf(t.vehicleKey, a.credentialVersion, a.grantVersion, t.membershipVersion,
                a.backgroundVersion.toString(), a.origin).joinToString(":")
            val existing = previous[t.vin]?.takeIf { it.first == signature }?.second
            val restored = if (a.origin == "monitor" && s.notificationRestorationPending) {
                s.restoredSamples[physicalVehicleKey(t.vin)]?.takeIf {
                    it.optString("sampleSource") == durableSource(s, t)
                }
            } else null
            val version = existing?.selectionVersion ?: UUID.randomUUID().toString()
            val selected = VehicleTicket(a, t.ownerId, t.ownerUidDigest, t.vin, t.vehicleKey, t.membershipVersion,
                t.name, version, existing?.sampleSelection ?: restored?.getString("sampleSelection") ?: version,
                existing?.sampleMembership ?: restored?.getString("sampleMembership") ?: t.membershipVersion)
            s.selections[t.vin] = signature to selected
            selected
        }
        // Unlike deduplicated notifications, a sample belongs to exactly one elected source.
        val changed = cohorts.keys.any { previous[it]?.first != s.selections[it]?.first }
        if (s.notificationRestorationPending || changed || priorCohorts != s.notificationCohorts) {
            val rows = JSONObject()
            cohorts.forEach { (vin, tickets) ->
                val selected = s.selections.getValue(vin).second
                rows.put(physicalVehicleKey(vin), JSONObject().put("sources", JSONArray(durableNotificationSources(s, tickets)))
                    .put("version", s.notificationCohorts.getValue(vin).second)
                    .put("sampleSource", durableSource(s, selected))
                    .put("sampleSelection", selected.sampleSelection).put("sampleMembership", selected.sampleMembership))
            }
            s.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("notification_cohorts", rows.toString()).putLong("notification_at", now()).apply()
            s.notificationRestorationPending = false
            s.restoredNotificationCohorts.clear()
            s.restoredSamples.clear()
        }
        return elected
    }
    private fun durableSource(s: State, t: VehicleTicket): String =
        t.vehicleKey + ":" + s.credentials.getValue(t.ownerId).first
    /** Only credential-bound hashes survive restart; in-process membership/grant generations stay strict. */
    private fun durableNotificationSources(s: State, tickets: List<VehicleTicket>): Set<String> =
        tickets.map { durableSource(s, it) }.toSet()
    @JvmStatic fun currentVehicle(c: Context, t: VehicleTicket): Boolean = synchronized(GATE) {
        valid(c, t) && selectVehicles(states[root(c)] ?: return false).any {
            it.vin == t.vin && it.vehicleKey == t.vehicleKey && it.selectionVersion == t.selectionVersion
        }
    }
    /** Shared presentation survives a handoff only while at least one authorised source continues. */
    @JvmStatic fun notificationVersion(c: Context, t: VehicleTicket): String = synchronized(GATE) {
        if (!currentVehicle(c, t) || t.accountTicket.origin != "monitor") ""
        else states[root(c)]?.notificationCohorts?.get(t.vin)?.second.orEmpty()
    }
    /** Only the elected source may accept new samples/cards; admitted history keeps its owner gate. */
    @JvmStatic fun commitVehicle(c: Context, t: VehicleTicket, action: Runnable): Boolean = synchronized(GATE) {
        if (!currentVehicle(c, t)) false else { action.run(); true }
    }
    private fun vehicle(s: State, a: AccountTicket, vin: String): VehicleTicket? {
        if (!CouiAccountRetention.vehicleAllowed(s.context, a.accountId, a.token, a.uid, vin)) return null
        val key = CouiAccountRetention.scopeKey(a.accountId, a.uid, vin)
        return VehicleTicket(a, a.accountId, a.uidDigest, vin, key, s.members[key] ?: return null,
            s.snapshot?.vehicles?.firstOrNull { it.ownerAccountId == a.accountId && it.vin == vin }?.name.orEmpty())
    }
    /** Independent widget permission only; it never grants the owner messages or other vehicles. */
    @JvmStatic fun widget(c: Context, session: NativeStore.Session): VehicleTicket? {
        ensure(c)
        return synchronized(GATE) {
            val s = states[root(c)] ?: return null
            val a = account(s, session.vehicleAccountId, "widget") ?: return null
            if (a.token != session.vehicleToken || a.uid != session.vehicleUid) return null
            vehicle(s, a, session.vin)
        }
    }
    @JvmStatic fun authorized(c: Context, t: AccountTicket, phase: String): Boolean = synchronized(GATE) { valid(c, t) }
    @JvmStatic fun authorized(c: Context, t: VehicleTicket, phase: String): Boolean = synchronized(GATE) { valid(c, t) }
    private fun valid(c: Context, t: AccountTicket, allowWidget: Boolean = false): Boolean {
        val s = states[root(c)] ?: return false
        prune(s, now())
        if (t.root != root(c) || s.credentials[t.accountId]?.second != t.credentialVersion || s.background != t.backgroundVersion ||
            !CouiAccountRetention.accountAllowed(c, t.accountId, t.token, t.uid)) return false
        if (t.origin == "widget") return allowWidget // widget grants can never authorize owner messages
        val g = s.grants[t.accountId] ?: return false
        return s.enabled && g.version == t.grantVersion && (s.snapshot?.activeId == t.accountId || g.deadline > now())
    }
    private fun valid(c: Context, t: VehicleTicket): Boolean {
        if (!valid(c, t.accountTicket, true)) return false
        val s = states[root(c)] ?: return false
        if (s.members[t.vehicleKey] != t.membershipVersion || !CouiAccountRetention.vehicleAllowed(c, t.ownerId, t.accountTicket.token, t.accountTicket.uid, t.vin)) return false
        if (t.accountTicket.origin == "widget") {
            // Capture widget references before entering GATE through refreshWidgets; no UI lock inversion.
            return widgetKeys[root(c)]?.contains(t.vehicleKey) == true
        }
        return true
    }
    private val widgetKeys = hashMapOf<String, Set<String>>()
    private val desktopWidgetKeys = hashMapOf<String, Set<String>>()
    private val manualWidgetKeys = hashMapOf<String, Set<String>>()
    // Accessed only with NativeStore.LOCK, before GATE. Android's id registry may lag onDeleted.
    private val deletedWidgetIds = hashMapOf<String, MutableSet<Int>>()
    private fun widgetSessions(c: Context): List<NativeStore.Session> = NativeStore.widgetIds(c)
        .filter { it !in deletedWidgetIds[root(c)].orEmpty() }
        .mapNotNull { NativeStore.vehicleSession(c, NativeStore.widgetEffectiveVin(c, it)) }
    private fun widgetSessionKeys(c: Context, sessions: List<NativeStore.Session>): Set<String> {
        val accounts = states[root(c)]?.snapshot?.accounts.orEmpty()
        return sessions.filter { route -> accounts.any {
            it.id == route.vehicleAccountId && it.userid == route.vehicleUid && it.token == route.vehicleToken
        } && CouiAccountRetention.vehicleAllowed(c, route.vehicleAccountId, route.vehicleToken, route.vehicleUid, route.vin)
        }.map { CouiAccountRetention.scopeKey(it.vehicleAccountId, it.vehicleUid, it.vin) }.toSet()
    }
    private fun selectWidgets(c: Context) {
        val key = root(c)
        widgetKeys[key] = desktopWidgetKeys[key].orEmpty() + manualWidgetKeys[key].orEmpty()
        states[key]?.let { selectVehicles(it) }
    }
    /** Capture live references under LOCK, then publish under GATE; stale poll captures cannot restore a removed VIN. */
    @JvmStatic @JvmOverloads fun refreshWidgets(c: Context, sessions: List<NativeStore.Session>, manual: Boolean = false) {
        ensure(c)
        synchronized(NativeStore.LOCK) {
            val liveVins = widgetSessions(c).map { it.vin }.toSet()
            val current = if (manual) NativeStore.snapshot(c).takeIf { it.vehicleReady() } else null
            synchronized(GATE) {
                desktopWidgetKeys[root(c)] = widgetSessionKeys(c, sessions.filter { it.vin in liveVins })
                manualWidgetKeys[root(c)] = widgetSessionKeys(c, sessions.filter { route -> current != null &&
                    route.vin == current.vin && route.vehicleAccountId == current.vehicleAccountId &&
                    route.vehicleUid == current.vehicleUid && route.vehicleToken == current.vehicleToken })
                selectWidgets(c)
            }
        }
    }
    /** Revoke before the preferences become visible. The write and live capture never run under GATE. */
    @JvmStatic fun widgetConfigChanged(c: Context, write: Runnable) {
        ensure(c)
        synchronized(NativeStore.LOCK) {
            synchronized(GATE) {
                desktopWidgetKeys[root(c)] = emptySet()
                selectWidgets(c)
            }
            try { write.run() } finally {
                val live = widgetSessions(c)
                synchronized(GATE) {
                    val s = states[root(c)]
                    desktopWidgetKeys[root(c)] = if (s?.enabled == true || manualWidgetKeys[root(c)].orEmpty().isNotEmpty())
                        widgetSessionKeys(c, live) else emptySet()
                    selectWidgets(c)
                }
            }
        }
    }
    @JvmStatic fun widgetsDeleted(c: Context, ids: IntArray) {
        ensure(c)
        synchronized(NativeStore.LOCK) {
            deletedWidgetIds.getOrPut(root(c)) { hashSetOf() }.addAll(ids.toList())
            val live = widgetSessions(c)
            synchronized(GATE) {
                val s = states[root(c)]
                desktopWidgetKeys[root(c)] = if (s?.enabled == true || manualWidgetKeys[root(c)].orEmpty().isNotEmpty())
                    widgetSessionKeys(c, live) else emptySet()
                selectWidgets(c)
            }
        }
    }
    @JvmStatic fun commitIfAuthorized(c: Context, t: AccountTicket, action: Runnable): Boolean = synchronized(GATE) {
        if (!valid(c, t)) false else { action.run(); true }
    }
    @JvmStatic fun commitIfAuthorized(c: Context, t: VehicleTicket, action: Runnable): Boolean = synchronized(GATE) {
        if (!valid(c, t)) false else { action.run(); true }
    }
    @JvmStatic fun session(t: AccountTicket): NativeStore.Session = NativeStore.Session(t.accountId, t.token, t.uid, "", "", t.accountId, t.token, t.uid, 0, 0)
    @JvmStatic fun session(t: VehicleTicket): NativeStore.Session = NativeStore.Session(t.ownerId, t.accountTicket.token, t.accountTicket.uid, t.vin, t.name, t.ownerId, t.accountTicket.token, t.accountTicket.uid, 0, 0)
    @JvmStatic fun isForegroundAccount(t: AccountTicket): Boolean {
        val ui = NativeStore.receiptSnapshot() ?: return false
        return AppState.foreground && ui.accountId == t.accountId && ui.uid == t.uid && ui.token == t.token
    }
    @JvmStatic fun isForegroundVehicle(t: VehicleTicket): Boolean {
        val ui = NativeStore.receiptSnapshot() ?: return false
        return AppState.foreground && ui.vin == t.vin
    }
}
