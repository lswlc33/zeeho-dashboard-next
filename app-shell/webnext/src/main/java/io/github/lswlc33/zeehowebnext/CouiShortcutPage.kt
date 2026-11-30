package io.github.lswlc33.zeehowebnext

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ShortcutReview(
    val session: NativeStore.Session, val vehicle: String, val account: String, val owner: String,
    val lockObservation: CouiReply?, val lockObservedAt: Long,
)

private fun shortcutIdentity(state: CouiState): List<String> {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    return listOf(state.accountEpoch.toString(), state.vehicleEpoch.toString(), state.currentAccountId,
        state.account?.token.orEmpty(), state.account?.userid.orEmpty(), state.selectedVin,
        state.vehicle?.ownerAccountId.orEmpty(), owner?.token.orEmpty(), owner?.userid.orEmpty(), state.demo.toString())
}

private fun shortcutNativeMatches(session: NativeStore.Session, state: CouiState): Boolean {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId } ?: return false
    return !state.demo && session.vehicleReady() && session.accountId == state.currentAccountId &&
        session.token == state.account?.token && session.uid == state.account?.userid && session.vin == state.selectedVin &&
        session.vehicleAccountId == owner.id && session.vehicleToken == owner.token && session.vehicleUid == owner.userid
}

private fun shortcutLockAction(state: CouiState): String? {
    val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj() ?: return null
    return CouiShortcutCommands.lockAction(home.opt("headLock")?.toString(), home.opt("headLockState")?.toString())
}

private fun shortcutTitle(action: String): Int = when (action) {
    "horn" -> R.string.launcher_shortcut_find
    "loud" -> R.string.launcher_shortcut_horn
    "lock" -> R.string.launcher_shortcut_lock
    "unlock" -> R.string.launcher_shortcut_unlock
    else -> R.string.launcher_shortcut_seat
}

/** A foreground-only confirmation page; Dashboard keeps the same repository and navigation beneath it. */
@Composable
internal fun CouiShortcutPage(repository: CouiRepository, request: CouiShortcutRequest, onClose: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("coui_ui", 0) }
    val controller = rememberCouiThemeController(prefs.getString("theme_mode", "system").orEmpty(),
        prefs.getString("accent", "blue").orEmpty(), prefs.getBoolean("monet_enabled", false))
    COUITheme(controller = controller, textStyles = CouiFonts.textStyles()) {
        ShortcutConfirmation(repository, request, onClose)
    }
}

@Composable
private fun ShortcutConfirmation(repository: CouiRepository, request: CouiShortcutRequest, onClose: () -> Unit) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    val controlRequests by repository.controlRequests.collectAsState()
    val controls = CouiRemoteControlPolicy.evaluate(state.selectedVin, controlRequests)
    val scope = rememberCoroutineScope()
    var sendingJob by remember(request) { mutableStateOf<Job?>(null) }
    var review by remember(request) { mutableStateOf<ShortcutReview?>(null) }
    var status by remember(request) { mutableIntStateOf(R.string.launcher_shortcut_preparing) }
    var selected by remember(request) { mutableStateOf(CouiShortcutCommands.control(request.command)) }
    var consumed by remember(request) { mutableStateOf(false) }
    // Warm launches bind immediately; cold launches bind when persisted accounts first finish loading.
    val arrival = remember(request) { repository.state.value.takeIf { it.accountsLoaded }?.let(::shortcutIdentity) }
    DisposableEffect(request) {
        request.onCancel = { sendingJob?.cancel() }
        onDispose { request.cancel() }
    }
    fun close() { request.cancel(); onClose() }
    BackHandler { close() }
    LaunchedEffect(request) {
        repository.initialize()
        val loaded = repository.state.first { it.accountsLoaded && !it.busy && !it.vehicleListRefreshing }
        if (!request.bind(arrival ?: shortcutIdentity(loaded))) return@LaunchedEffect
        repository.state.first { !it.busy && !it.vehicleListRefreshing }
        var current = repository.state.value
        var lockObservedAt = 0L
        status = when {
            !request.matches(shortcutIdentity(current)) -> R.string.home_control_stale
            current.account == null -> R.string.home_no_account_hint
            current.vehicle == null -> R.string.home_no_vehicle_hint
            current.demo -> R.string.launcher_shortcut_unavailable
            else -> 0
        }
        if (status != 0) return@LaunchedEffect
        if (request.command == "lock_control") {
            val before = current.responses["vehicle_home"]
            try { repository.refresh() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { status = R.string.launcher_shortcut_lock_unknown; return@LaunchedEffect }
            current = repository.state.value
            if (!request.matches(shortcutIdentity(current))) {
                status = R.string.home_control_stale; return@LaunchedEffect
            }
            val fresh = current.responses["vehicle_home"]
            if (fresh == null || !fresh.ok || fresh === before) {
                status = R.string.launcher_shortcut_lock_unknown; return@LaunchedEffect
            }
        }
        if (request.command == "lock_control") lockObservedAt = android.os.SystemClock.elapsedRealtime()
        val session = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
        if (!request.matches(shortcutIdentity(repository.state.value)) || !shortcutNativeMatches(session, current)) {
            status = R.string.home_control_stale
            return@LaunchedEffect
        }
        if (selected == "seat" && withContext(Dispatchers.IO) { NativeStore.hideSeatCushionFor(context, session.vin) }) {
            status = R.string.launcher_shortcut_unavailable
            return@LaunchedEffect
        }
        if (request.command == "lock_control") {
            selected = shortcutLockAction(current)
            if (selected == null) { status = R.string.launcher_shortcut_lock_unknown; return@LaunchedEffect }
        }
        val unnamed = context.getString(R.string.launcher_shortcut_unnamed_account)
        val owner = current.accounts.first { it.id == current.vehicle?.ownerAccountId }
        review = ShortcutReview(session, current.vehicle!!.name.ifBlank { context.getString(R.string.launcher_shortcut_vehicle) },
            current.account!!.name.ifBlank { unnamed }, owner.name.ifBlank { unnamed },
            if (request.command == "lock_control") current.responses["vehicle_home"] else null, lockObservedAt)
    }
    LaunchedEffect(shortcutIdentity(state), review) {
        if (review != null && !request.matches(shortcutIdentity(state))) {
            request.cancel()
            review = null
            status = if (consumed) R.string.home_control_unknown_result else R.string.home_control_stale
        }
    }
    CouiPage(title = stringResource(R.string.launcher_shortcut_title), onBack = { close() }, modifier = Modifier.fillMaxSize()) {
        item {
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    val frozen = review
                    if (status != 0) Text(stringResource(status))
                    if (frozen != null) {
                        Text(stringResource(R.string.home_control_body, frozen.vehicle, frozen.account, frozen.owner))
                        if (selected != null) Text(stringResource(R.string.home_control_confirm, stringResource(shortcutTitle(selected!!))))
                        val action = selected
                        if (!consumed) Button(
                            enabled = status == 0 && action != null && controls.allows(action),
                            onClick = confirm@{
                                val command = selected ?: return@confirm
                                if (request.command == "lock_control" && !CouiShortcutCommands.lockObservationFresh(
                                        frozen.lockObservedAt, android.os.SystemClock.elapsedRealtime())) {
                                    status = R.string.launcher_shortcut_lock_unknown; return@confirm
                                }
                                if (!request.confirm(command, shortcutIdentity(repository.state.value))) return@confirm
                                consumed = true
                                status = R.string.launcher_shortcut_sending
                                sendingJob = scope.launch {
                                    try {
                                        val matches = withContext(Dispatchers.IO) {
                                            val now = NativeStore.snapshot(context)
                                            now.epoch == frozen.session.epoch && now.vehicleEpoch == frozen.session.vehicleEpoch &&
                                                NativeStore.sameVehicle(context, frozen.session) && shortcutNativeMatches(now, repository.state.value) &&
                                                (command != "seat" || !NativeStore.hideSeatCushionFor(context, now.vin)) &&
                                                (request.command != "lock_control" ||
                                                    CouiShortcutCommands.lockObservationFresh(frozen.lockObservedAt, android.os.SystemClock.elapsedRealtime()) &&
                                                    repository.state.value.responses["vehicle_home"] === frozen.lockObservation &&
                                                    shortcutLockAction(repository.state.value) == command)
                                        }
                                        if (!matches || !request.matches(shortcutIdentity(repository.state.value))) {
                                            status = R.string.home_control_stale
                                            return@launch
                                        }
                                        val reply = repository.control(command, isCurrent = {
                                            request.matches(shortcutIdentity(repository.state.value)) && NativeStore.receiptState(frozen.session) == 1 &&
                                                (request.command != "lock_control" ||
                                                    CouiShortcutCommands.lockObservationFresh(frozen.lockObservedAt, android.os.SystemClock.elapsedRealtime()) &&
                                                    repository.state.value.responses["vehicle_home"] === frozen.lockObservation &&
                                                    shortcutLockAction(repository.state.value) == command)
                                        })
                                        if (!request.matches(shortcutIdentity(repository.state.value))) {
                                            status = R.string.home_control_unknown_result
                                        } else if (!reply.ok || reply.data == false) {
                                            status = when (reply.code) {
                                                "CONTROL_PENDING" -> R.string.coui_control_pending
                                                "CONTROL_TIMEOUT" -> R.string.coui_control_timeout
                                                else -> R.string.coui_request_failed
                                            }
                                        } else {
                                            val before = repository.state.value.responses["vehicle_home"]
                                            repository.refresh()
                                            val after = repository.state.value.responses["vehicle_home"]
                                            status = if (!request.matches(shortcutIdentity(repository.state.value))) R.string.home_control_unknown_result
                                                else if (after != null && after.ok && after !== before) R.string.home_control_readback
                                                else R.string.home_control_unconfirmed
                                        }
                                    } catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { status = R.string.home_control_unknown_result }
                                }
                            },
                        ) { Text(stringResource(R.string.home_confirm)) }
                    }
                    Button(onClick = { close() }) { Text(stringResource(R.string.launcher_shortcut_back)) }
                }
            }
        }
    }
}
