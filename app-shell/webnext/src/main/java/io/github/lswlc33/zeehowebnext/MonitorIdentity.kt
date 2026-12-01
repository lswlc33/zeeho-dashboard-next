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
            if (!enabled) notify(s, s.snapshot?.accounts.orEmpty().map { CouiAccountRetention.scopeKey(it.id, it.userid, "") }.toSet(), s.members.keys.toSet(), RevocationReason.BACKGROUND_DISABLED)
        }
    }
    fun removing(c: Context, id: String) = synchronized(GATE) {
        val s = states[root(c)] ?: return@synchronized
        val a = s.snapshot?.accounts?.firstOrNull { it.id == id } ?: return@synchronized
        s.grants.remove(id)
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
    @JvmStatic fun refreshWidgets(c: Context, sessions: List<NativeStore.Session>) {
        synchronized(GATE) { widgetKeys[root(c)] = sessions.map { CouiAccountRetention.scopeKey(it.vehicleAccountId, it.vehicleUid, it.vin) }.toSet() }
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
        return AppState.foreground && ui.vehicleAccountId == t.ownerId && ui.vehicleUid == t.accountTicket.uid && ui.vehicleToken == t.accountTicket.token && ui.vin == t.vin
    }
}
