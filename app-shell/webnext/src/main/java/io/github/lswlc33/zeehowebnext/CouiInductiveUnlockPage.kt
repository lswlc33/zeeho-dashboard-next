package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

private enum class PairAction { REFRESH, ENABLE, PAIR, QUERY }

private fun pairingIdentity(state: CouiState): List<Any?> {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    return listOf(state.accountEpoch, state.vehicleEpoch, state.currentAccountId, state.selectedVin,
        state.account?.token, state.account?.userid, owner?.id, owner?.token, owner?.userid, state.demo)
}

private fun pairingPermission(app: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
    app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

private fun pairingAdapter(app: Context): BluetoothAdapter? =
    runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()

private fun pairingBluetooth(app: Context): Boolean = pairingPermission(app) &&
    runCatching { pairingAdapter(app)?.isEnabled == true }.getOrDefault(false)

private fun JSONObject.allows(action: PairAction): Boolean {
    if (optBoolean("busy")) return false
    if (action == PairAction.REFRESH) return true
    if (!optBoolean("supported2") || optInt("generation", -1) == 3 || !optBoolean("authorizationFresh")) return false
    return when (action) {
        PairAction.ENABLE -> optBoolean("canToggle") && opt("cloudEnabled") == false
        PairAction.PAIR -> optBoolean("canPair") &&
            !(optBoolean("connected") && optInt("bond1", -1) == BluetoothDevice.BOND_BONDED)
        PairAction.QUERY -> optBoolean("connected") && optBoolean("authenticated")
        PairAction.REFRESH -> true
    }
}

/** Existing key manager on one foreground actor. The page never creates an independent Android bond. */
private class CouiPairingSession(
    private val app: Context,
    private val repository: CouiRepository,
    private val identity: List<Any?>,
    private val emit: (JSONObject) -> Unit,
) : AutoCloseable {
    private val closed = AtomicBoolean()
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("coui-inductive-pairing").apply { start() }
    private val actor = Handler(thread.looper)
    @Volatile private var frame: NativeStore.Session? = null
    @Volatile private var manager: InductiveKeyManager? = null
    private var leased = false
    private var radioInUse = false
    private var terminal = false
    private val watch = object : Runnable {
        override fun run() {
            if (closed.get()) return
            if (!current()) { fail("stale_session"); return }
            if (radioInUse && !pairingBluetooth(app)) { fail("bluetooth_unavailable"); return }
            manager?.checkSession()
            if (!terminal && !closed.get()) actor.postDelayed(this, 1000)
        }
    }

    private fun sameIdentity() = pairingIdentity(repository.state.value) == identity

    private fun current(): Boolean {
        val captured = frame ?: return false
        return !closed.get() && sameIdentity() && NativeStore.receiptState(captured) == 1
    }

    private fun publish(value: JSONObject) {
        main.post { if (!closed.get() && sameIdentity()) emit(value) }
    }

    private fun release() {
        try {
            actor.removeCallbacks(watch)
            manager?.close()
        } finally {
            manager = null
            if (leased) { leased = false; InductiveKeyManager.releaseUserTransport() }
        }
    }

    private fun fail(reason: String) {
        terminal = true
        release()
        publish(InductiveKeyManager.json("state", if (reason == "stale_session") reason else "error", "reason", reason))
    }

    fun start() {
        actor.post {
            if (closed.get()) return@post
            try {
                val captured = NativeStore.snapshot(app)
                frame = captured
                if (!current() || !couiWidgetIdentityMatches(repository.state.value, captured) ||
                    !NativeStore.sameVehicle(app, captured)) { fail("stale_session"); return@post }
                if (!InductiveKeyManager.reserveUserTransport()) { fail("transport_busy"); return@post }
                leased = true
                if (!current()) { fail("stale_session"); return@post }
                val next = InductiveKeyManager(app, captured, actor) { value ->
                    if (current()) publish(value)
                }
                manager = next
                next.configureUserEntry(false) { selected ->
                    if (!current()) null else {
                        val result = ApiClient(selected.vehicleToken).vehicleSetItems(selected.vin)
                        if (current() && result.ok) result.data as? JSONArray else null
                    }
                }
                if (!current()) { fail("stale_session"); return@post }
                next.refresh()
                actor.postDelayed(watch, 1000)
            } catch (_: RuntimeException) {
                fail("initialization_failed")
            }
        }
    }

    fun action(action: PairAction) {
        actor.post {
            if (terminal || !current()) return@post
            val held = manager ?: return@post
            val value = held.snapshot()
            if (!value.allows(action)) return@post
            if (action != PairAction.REFRESH && !pairingBluetooth(app)) return@post
            if (!current()) return@post
            when (action) {
                PairAction.REFRESH -> { radioInUse = false; held.refresh() }
                PairAction.ENABLE -> held.setEnabled(true)
                PairAction.PAIR -> { radioInUse = true; held.pair(2) }
                PairAction.QUERY -> { radioInUse = true; held.queryPairStatus() }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        manager?.setForeground(false)
        actor.post { try { release() } finally { thread.quitSafely() } }
    }
}

@Composable
internal fun CouiInductiveUnlockPage(
    repository: CouiRepository,
    onBack: () -> Unit,
    onOpenGauge: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by repository.state.collectAsState()
    val identity = pairingIdentity(state)
    val eligible = !state.demo && state.vehicle != null && state.account != null
    var session by remember(identity) { mutableStateOf<CouiPairingSession?>(null) }
    var status by remember(identity) { mutableStateOf(JSONObject()) }
    var confirmation by remember(identity) { mutableStateOf<PairAction?>(null) }
    var permission by remember(app) { mutableStateOf(pairingPermission(app)) }
    var adapterPresent by remember(app) { mutableStateOf(pairingAdapter(app) != null) }
    var bluetooth by remember(app) { mutableStateOf(pairingBluetooth(app)) }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }

    fun readEnvironment() {
        permission = pairingPermission(app)
        adapterPresent = pairingAdapter(app) != null
        bluetooth = pairingBluetooth(app)
    }
    fun stop() {
        confirmation = null
        session?.close()
        session = null
    }
    fun start() {
        if (!eligible || session != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
            pairingIdentity(repository.state.value) != identity) return
        status = InductiveKeyManager.json("state", "refreshing", "busy", true)
        val next = CouiPairingSession(app, repository, identity) { status = it; readEnvironment() }
        session = next
        next.start()
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { readEnvironment() }
    val bluetoothLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { readEnvironment() }
    DisposableEffect(lifecycle, identity, eligible) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> start()
                Lifecycle.Event.ON_RESUME -> { resumed = true; readEnvironment() }
                Lifecycle.Event.ON_PAUSE -> { resumed = false; confirmation = null }
                // A system bond prompt can pause the Activity; leaving the visible page still cancels it.
                Lifecycle.Event.ON_STOP -> { stop(); status = JSONObject() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        start()
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
    fun back() { if (confirmation != null) confirmation = null else { stop(); onBack() } }
    BackHandler { back() }

    val generation = status.optInt("generation", -1)
    val version = when (generation) {
        0 -> R.string.ciu_state_off
        1 -> R.string.ciu_version_10
        2 -> R.string.ciu_version_20
        3 -> R.string.ciu_version_30
        else -> R.string.ciu_status_unknown
    }
    val busy = status.optBoolean("busy")
    val connected = status.optBoolean("connected")
    val phase = status.optString("state")
    val reason = status.optString("reason")
    val canAct = resumed && eligible && permission && bluetooth
    val canEnable = canAct && status.allows(PairAction.ENABLE)
    val canPair = canAct && status.allows(PairAction.PAIR)
    val canQuery = canAct && status.allows(PairAction.QUERY)
    val confirmed = confirmation
    val enabling = confirmed == PairAction.ENABLE
    CouiPage(title = stringResource(R.string.ciu_title), onBack = ::back, modifier = modifier, overlays = {
        CouiOverlayDialog(
            show = (enabling && canEnable) || (confirmed == PairAction.PAIR && canPair),
            title = stringResource(if (enabling) R.string.ciu_enable else R.string.ciu_pair_confirm_title),
            summary = stringResource(if (enabling) R.string.ciu_enable_confirm else R.string.ciu_pair_confirm_body),
            onDismissRequest = { confirmation = null },
        ) {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.ciu_cancel)) { confirmation = null },
                positive = DialogButtonBarAction(stringResource(R.string.ciu_confirm)) {
                    if (confirmation == confirmed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        confirmation = null
                        if (enabling && canEnable) session?.action(PairAction.ENABLE)
                        if (confirmed == PairAction.PAIR && canPair) session?.action(PairAction.PAIR)
                    }
                },
            )
        }
    }) {
        item("version") {
            PreferenceCategory(title = stringResource(R.string.ciu_current_section))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(title = stringResource(R.string.ciu_vehicle_label),
                            summary = state.vehicle?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.ciu_no_vehicle))
                    }
                    item {
                        BasicComponent(title = stringResource(R.string.ciu_version_label),
                            summary = stringResource(if (status.optBoolean("ownerVerified")) version else R.string.ciu_status_unknown))
                    }
                    item {
                        BasicComponent(title = stringResource(R.string.ciu_state_label),
                            summary = stringResource(pairingPhase(phase, connected)))
                    }
                    if (reason.isNotBlank() && reason != "stale_session") item {
                        BasicComponent(title = stringResource(R.string.ciu_error_label),
                            summary = stringResource(pairingReason(reason)))
                    }
                    item {
                        BasicComponent(title = stringResource(R.string.ciu_refresh), enabled = resumed && eligible && !busy,
                            onClick = {
                                if (session == null || phase == "stale_session" || reason in setOf(
                                        "transport_busy", "initialization_failed", "bluetooth_unavailable")) {
                                    stop(); start()
                                } else session?.action(PairAction.REFRESH)
                            })
                    }
                }
            }
        }
        item("pair") {
            PreferenceCategory(title = stringResource(R.string.ciu_pair_section))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    if (eligible && !permission) {
                        item {
                            BasicComponent(title = stringResource(R.string.ciu_permission), enabled = resumed,
                                onClick = { permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) })
                        }
                        item {
                            ArrowPreference(title = stringResource(R.string.ciu_permission_settings), enabled = resumed,
                                onClick = { runCatching {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", app.packageName, null)))
                                } })
                        }
                    }
                    if (eligible && permission && !bluetooth) item {
                        BasicComponent(title = stringResource(if (adapterPresent) R.string.ciu_enable_bluetooth else R.string.ciu_no_bluetooth),
                            enabled = resumed && adapterPresent,
                            onClick = { runCatching { bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } })
                    }
                    if (status.allows(PairAction.ENABLE)) item {
                        BasicComponent(title = stringResource(R.string.ciu_enable), enabled = canEnable,
                            onClick = { confirmation = PairAction.ENABLE })
                    }
                    item {
                        BasicComponent(title = stringResource(R.string.ciu_pair_step_pair), enabled = canPair,
                            summary = stringResource(when {
                                generation == 3 -> R.string.ciu_pair_v30_unavailable
                                status.opt("supported2") == false -> R.string.ciu_pair_unsupported
                                !status.optBoolean("authorizationFresh") && status.optBoolean("ownerVerified") && !busy -> R.string.ciu_refresh_required
                                else -> R.string.ciu_pair_action_hint
                            }), onClick = { confirmation = PairAction.PAIR })
                    }
                    if (busy || connected) item {
                        BasicComponent(title = stringResource(R.string.ciu_cancel_operation), enabled = resumed,
                            onClick = { stop(); status = InductiveKeyManager.json("state", "cancelled") })
                    }
                    item { BasicComponent(summary = stringResource(R.string.ciu_pair_notice)) }
                }
            }
        }
        item("result") {
            PreferenceCategory(title = stringResource(R.string.ciu_pair_step_result))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(title = stringResource(R.string.ciu_system_bond), summary = stringResource(when (status.optInt("bond1", -1)) {
                            BluetoothDevice.BOND_BONDED -> R.string.ciu_system_bonded
                            BluetoothDevice.BOND_BONDING -> R.string.ciu_stage_bonding
                            BluetoothDevice.BOND_NONE -> R.string.ciu_system_unbonded
                            else -> R.string.ciu_status_unknown
                        }))
                    }
                    item {
                        BasicComponent(title = stringResource(R.string.ciu_cloud_registration),
                            summary = stringResource(if (status.optBoolean("cloudRegistered")) R.string.ciu_confirmed else R.string.ciu_unconfirmed))
                    }
                    item {
                        BasicComponent(title = stringResource(R.string.ciu_vehicle_registration), summary = stringResource(when {
                            status.optBoolean("registrationVerified") -> R.string.ciu_confirmed
                            !status.optBoolean("authorizationFresh") -> R.string.ciu_unconfirmed
                            status.optString("queryState") == "not_registered" -> R.string.ciu_not_registered
                            status.optString("queryState") == "sync_failed" -> R.string.ciu_sync_failed
                            status.optString("queryState") == "pending" -> R.string.ciu_stage_querying
                            else -> R.string.ciu_unconfirmed
                        }))
                    }
                    if (canQuery) item {
                        BasicComponent(title = stringResource(R.string.ciu_query), onClick = { session?.action(PairAction.QUERY) })
                    }
                }
            }
        }
        item("tools") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        ArrowPreference(title = stringResource(R.string.cg_title), summary = stringResource(R.string.cg_entry_note),
                            enabled = eligible && !busy, onClick = { stop(); onOpenGauge() })
                    }
                    item {
                        ArrowPreference(title = stringResource(R.string.cf_open_inductive_diagnostics), enabled = !busy,
                            onClick = { stop(); context.startActivity(Intent(context, InductiveDiagnosticsActivity::class.java)) })
                    }
                }
            }
        }
    }
}

private fun pairingPhase(state: String, connected: Boolean): Int = when (state) {
    "refreshing" -> R.string.ciu_stage_refreshing
    "enabling" -> R.string.ciu_stage_enabling
    "connecting", "discovering", "authenticating" -> R.string.ciu_stage_connecting
    "registering", "broadcast_setting", "registering_cloud" -> R.string.ciu_stage_registering
    "bonding" -> R.string.ciu_stage_bonding
    "querying" -> R.string.ciu_stage_querying
    "cancelled" -> R.string.ciu_stage_cancelled
    "stale_session" -> R.string.ciu_stage_stale
    "error" -> R.string.ciu_stage_error
    "ready" -> if (connected) R.string.ciu_pair_connected else R.string.ciu_stage_ready
    else -> R.string.ciu_status_unknown
}

private fun pairingReason(reason: String): Int = when (reason) {
    "unsupported_2", "unsupported_ble2" -> R.string.ciu_pair_unsupported
    "transport_busy", "busy" -> R.string.ciu_transport_busy
    "stale_session", "owner_not_verified" -> R.string.ciu_stage_stale
    "refresh_required", "cloud_auth_expired" -> R.string.ciu_refresh_required
    "switch_unconfirmed" -> R.string.ciu_switch_unconfirmed
    "bluetooth_permission_denied", "bluetooth_disabled", "bluetooth_unavailable" -> R.string.ciu_bluetooth_check
    "missing_bluetooth_address", "material_encoding", "identity_storage_failed" -> R.string.ciu_material_missing
    "bond_failed" -> R.string.ciu_bond_failed
    "query_unconfirmed" -> R.string.ciu_unconfirmed
    "vehicle_not_registered" -> R.string.ciu_not_registered
    "pair_sync_failed" -> R.string.ciu_sync_failed
    else -> R.string.ciu_operation_failed
}
