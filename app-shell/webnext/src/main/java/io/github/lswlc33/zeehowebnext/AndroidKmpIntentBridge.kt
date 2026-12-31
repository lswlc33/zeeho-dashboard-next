package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.Intent
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.AppHostRequestIdentity
import io.github.lswlc33.zeehocoui.platform.AppHostRequestKind
import io.github.lswlc33.zeehocoui.platform.PendingHostRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Parse only known host actions. Intent extras never supply credentials, VINs, or command authority.
 * The process-local entry retains the original notification proof / one-use shortcut request.
 * This adapter never calls a cloud control, prepareControl, or confirmControl. */
internal class AndroidKmpIntentBridge(context: Context) {
    private val app = context.applicationContext
    private class Entry(
        val kind: AppHostRequestKind,
        val monitor: CouiMonitorNotificationRoute? = null,
        val shortcut: CouiShortcutRequest? = null,
        val gaugeAction: String? = null,
    ) {
        @Volatile var identity: List<String>? = null
        @Volatile var target: CouiMonitorNotificationRoute.Target? = null
        @Volatile var active: Boolean = true
    }
    private val entries = ConcurrentHashMap<String, Entry>()

    /** Call only for a new launch/new Intent, never a restored Bundle or recreation Intent. */
    fun take(intent: Intent?): PendingHostRequest? {
        return try { when {
            intent?.action == Notify.MONITOR_OPEN -> {
                val route = CouiMonitorNotificationRoute.take(intent) ?: return null
                val kind = if (route.type == "message") AppHostRequestKind.MonitorMessage else AppHostRequestKind.MonitorVehicle
                register(Entry(kind, monitor = route), route = if (route.type == "message") "messages" else "")
            }
            CouiGaugeService.isGaugeTap(intent?.action) ->
                register(Entry(AppHostRequestKind.OpenRoute, gaugeAction = intent?.action), route = "gauge")
            intent?.action == BackgroundTileService.OPEN_SETTINGS -> register(Entry(AppHostRequestKind.OpenRoute), route = "background")
            else -> {
                val shortcut = CouiLauncherShortcuts.take(intent) ?: return null
                register(Entry(AppHostRequestKind.ShortcutControl, shortcut = shortcut), command = shortcut.command)
            }
        } } catch (_: RuntimeException) { null }
    }

    private fun register(entry: Entry, route: String = "", command: String = ""): PendingHostRequest {
        if (entries.size >= 16) clear()
        val id = UUID.randomUUID().toString()
        entries[id] = entry
        return PendingHostRequest(id, entry.kind, route = route, command = command)
    }

    /** Resolves local proof and selection only. Vehicle writes still require a later explicit user confirmation. */
    suspend fun resolve(request: PendingHostRequest, repository: AppRepository): PendingHostRequest? {
        val entry = entries[request.id]?.takeIf { it.active && it.kind == request.kind } ?: return null
        if (entry.kind == AppHostRequestKind.OpenRoute && entry.gaugeAction == null) return request
        repository.load()
        if (!repository.state.value.accountsLoaded || !entry.active) return null
        return when (entry.kind) {
            AppHostRequestKind.OpenRoute -> request.copy(identity = publicIdentity(repository.state.value))
            AppHostRequestKind.ShortcutControl -> resolveShortcut(request, repository.state.value)
            AppHostRequestKind.MonitorVehicle, AppHostRequestKind.MonitorMessage -> resolveMonitor(request, entry, repository)
        }
    }

    fun resolveShortcut(request: PendingHostRequest, state: AppState): PendingHostRequest? {
        val entry = entries[request.id]?.takeIf { it.active && it.kind == AppHostRequestKind.ShortcutControl } ?: return null
        val shortcut = entry.shortcut ?: return null
        val identity = identity(state) ?: return null
        if (!bind(entry, identity) || !shortcut.bind(identity)) return null
        if (!nativeAllowed(state)) return null
        val action = CouiShortcutCommands.control(shortcut.command) ?: shortcut.command
        return request.copy(command = action, identity = publicIdentity(state))
    }

    private suspend fun resolveMonitor(request: PendingHostRequest, entry: Entry, repository: AppRepository): PendingHostRequest? {
        val route = entry.monitor ?: return null
        val before = repository.state.value
        val resolved = withContext(Dispatchers.IO) { route.resolve(app) } ?: return null
        if (!entry.active || !sameEpoch(before, repository.state.value) || !route.isAllowed(app, resolved)) return null
        val account = repository.state.value.accounts.firstOrNull {
            it.id == resolved.account.id && it.token == resolved.account.token && it.userid == resolved.account.userid
        } ?: return null
        if (repository.state.value.currentAccountId != account.id) repository.selectAccount(account.id)
        var state = repository.state.value
        if (!entry.active || state.currentAccountId != account.id || !accountMatches(state, resolved) || !route.isAllowed(app, resolved)) return null
        if (route.type == "vehicle") {
            if (state.vehicles.none { it.ownerAccountId == account.id && it.vin == resolved.vin }) return null
            repository.selectVehicle(account.id, resolved.vin)
            state = repository.state.value
            if (state.currentAccountId != account.id || state.selectedVehicleAccountId != account.id || state.selectedVin != resolved.vin ||
                !accountMatches(state, resolved) || !route.isAllowed(app, resolved)) return null
        }
        val captured = identity(state, requireVehicle = route.type == "vehicle") ?: return null
        if (!bind(entry, captured)) return null
        entry.target = resolved
        val result = request.copy(identity = publicIdentity(state), openLiveCharge = route.liveCharge)
        return if (route.type == "message") readMonitorMessage(result, entry, repository) else result
    }

    private suspend fun readMonitorMessage(request: PendingHostRequest, entry: Entry, repository: AppRepository): PendingHostRequest? {
        val route = entry.monitor ?: return null
        return try {
            withTimeoutOrNull(15_000) {
                val fingerprints = HashSet<String>()
                val pageSize = 20
                for (page in 1..30) {
                    if (!isCurrent(request, repository.state.value)) return@withTimeoutOrNull null
                    val reply = repository.callFeature(repository.captureFeatureIdentity(), "msg_list", mapOf("page" to "$page", "pageSize" to "$pageSize"))
                    if (!isCurrent(request, repository.state.value)) return@withTimeoutOrNull null
                    val data: Any? = when (val body = reply.data) {
                        is JsonObject -> JSONObject(body.toString())
                        is JsonArray -> JSONArray(body.toString())
                        else -> null
                    }
                    val parsed = parseCouiMessagePage(CouiReply(reply.ok, reply.code, reply.message, data, reply.http, reply.auth,
                        reply.requestAt, reply.receivedAt), page, pageSize) ?: break
                    if (!fingerprints.add(parsed.fingerprint)) break
                    val row = parsed.rows.firstOrNull { Notify.digest(it.vehicleMessageId()) == route.item }
                    if (row != null) {
                        if (!isCurrent(request, repository.state.value)) return@withTimeoutOrNull null
                        return@withTimeoutOrNull request.copy(
                            title = row.couiText("title", "msgTitle", fallback = ""),
                            body = row.couiText("detail", "content", "msgContent", "body", fallback = ""))
                    }
                    if (parsed.terminal) break
                }
                null
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    /** Recheck immediately before rendering proof-bound content or consuming a shortcut. */
    fun isCurrent(request: PendingHostRequest, state: AppState): Boolean {
        val entry = entries[request.id]?.takeIf { it.active && it.kind == request.kind } ?: return false
        if (entry.kind == AppHostRequestKind.OpenRoute) return entry.gaugeAction == null ||
            (request.identity?.matches(state) == true && CouiGaugeService.isGaugeTap(entry.gaugeAction) &&
                CouiGaugeRun.active?.matchesSelection(state) == true)
        if (request.identity?.matches(state) != true) return false
        val current = identity(state, requireVehicle = entry.kind != AppHostRequestKind.MonitorMessage) ?: return false
        if (entry.identity != current) return false
        if (entry.shortcut != null) return entry.shortcut.matches(current) && nativeAllowed(state)
        val route = entry.monitor ?: return false
        val target = entry.target ?: return false
        return accountMatches(state, target) && route.isAllowed(app, target)
    }

    /** Invoke ONLY from a visible user-confirmation action. Returns an action name; sends nothing.
     * The shared root next prepares its own AppRepository ticket and rechecks both epochs. */
    fun consumeShortcut(request: PendingHostRequest, state: AppState, action: String): String? {
        if (!isCurrent(request, state)) return null
        val entry = entries[request.id] ?: return null
        val shortcut = entry.shortcut ?: return null
        val current = identity(state) ?: return null
        if (!shortcut.confirm(action, current)) return null
        dismiss(request.id)
        return action
    }

    fun dismiss(id: String) {
        entries.remove(id)?.let { it.active = false; it.shortcut?.cancel() }
    }
    /** Host calls on pause/destroy; a resumed or recreated screen cannot replay an old command. */
    fun clear() { entries.keys.toList().forEach(::dismiss) }

    private fun bind(entry: Entry, identity: List<String>): Boolean = synchronized(entry) {
        if (!entry.active) return@synchronized false
        val previous = entry.identity
        if (previous != null && previous != identity) { entry.active = false; entry.shortcut?.cancel(); false }
        else { entry.identity = identity.toList(); true }
    }
    private fun identity(state: AppState, requireVehicle: Boolean = true): List<String>? {
        if (!state.accountsLoaded) return null
        val account = state.account ?: return null
        val vehicle = state.vehicle
        val owner = state.accounts.firstOrNull { it.id == vehicle?.ownerAccountId }
        if (requireVehicle && (vehicle == null || owner == null)) return null
        return listOf(account.id, account.token, account.userid, owner?.id.orEmpty(), owner?.token.orEmpty(), owner?.userid.orEmpty(),
            vehicle?.vin.orEmpty(), state.accountEpoch.toString(), state.vehicleEpoch.toString())
    }
    private fun publicIdentity(state: AppState) = AppHostRequestIdentity(state.currentAccountId, state.selectedVehicleAccountId,
        state.selectedVin, state.accountEpoch, state.vehicleEpoch)
    private fun nativeAllowed(state: AppState): Boolean {
        val account = state.account ?: return false
        val vehicle = state.vehicle ?: return false
        val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return false
        return CouiAccountRetention.accountAllowed(app, account.id, account.token, account.userid) &&
            CouiAccountRetention.vehicleAllowed(app, owner.id, owner.token, owner.userid, vehicle.vin)
    }
    private fun accountMatches(state: AppState, target: CouiMonitorNotificationRoute.Target): Boolean =
        state.accounts.any { it.id == target.account.id && it.token == target.account.token && it.userid == target.account.userid }
    private fun sameEpoch(before: AppState, after: AppState): Boolean = before.accountEpoch == after.accountEpoch &&
        before.vehicleEpoch == after.vehicleEpoch && before.currentAccountId == after.currentAccountId &&
        before.selectedVehicleAccountId == after.selectedVehicleAccountId && before.selectedVin == after.selectedVin
}
