package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.utils.rememberCOUIFlingBehavior
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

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

private fun JSONObject.allowsPairRequest(): Boolean {
    if (optBoolean("busy") || !optBoolean("supported2") || optInt("generation", -1) == 3 ||
        !optBoolean("ownerVerified") || !optBoolean("authorizationFresh") ||
        !optBoolean("materialReady") || opt("cloudEnabled") != true) return false
    return optBoolean("canPair") &&
        !(optBoolean("connected") && optInt("bond1", -1) == BluetoothDevice.BOND_BONDED)
}

/** Existing key manager on one foreground actor. The page never creates an independent Android bond. */
private class CouiPairingSession(
    private val app: Context,
    private val repository: CouiRepository,
    private val identity: List<Any?>,
    private val emit: (JSONObject) -> Unit,
) : AutoCloseable {
    private val closed = AtomicBoolean()
    private val requestEpoch = AtomicLong()
    private var awaitingRequestStart = false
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
        val request = requestEpoch.get()
        val started = awaitingRequestStart && value.optBoolean("pairRequestStarted")
        if (started) awaitingRequestStart = false
        value.put("pairRequestStarted", started)
        main.post {
            if (!closed.get() && sameIdentity() && request == requestEpoch.get() &&
                (!started || current())) emit(value)
        }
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

    /** Only a direct page click may reach the existing system/official pairing request. */
    fun requestPair() {
        requestEpoch.incrementAndGet()
        actor.post {
            if (terminal || !current()) { fail("stale_session"); return@post }
            val held = manager ?: return@post
            val value = held.snapshot()
            if (!value.allowsPairRequest() || !pairingBluetooth(app)) {
                awaitingRequestStart = false
                publish(value.put("requestRejected", true).put("pairRequestStarted", false))
                return@post
            }
            if (!current()) { fail("stale_session"); return@post }
            radioInUse = true
            awaitingRequestStart = true
            held.requestPairOnly(2)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        manager?.setForeground(false)
        actor.post { try { release() } finally { thread.quitSafely() } }
    }
}

@Composable
// 已废弃：主入口已迁移至 AndroidDeviceInductivePage (composeApp/src/commonMain/.../ui/AndroidDeviceConnectionPages.kt)，请勿再修改此旧页面。
@Deprecated("已废弃：已迁移至 AndroidDeviceInductivePage (composeApp/src/commonMain/.../ui/AndroidDeviceConnectionPages.kt)，请勿再修改此旧页面")
internal fun CouiInductiveUnlockPage(
    repository: CouiRepository,
    onBack: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenGauge: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by repository.state.collectAsState()
    val identity = pairingIdentity(state)
    val eligible = !state.demo && state.vehicle != null && state.account != null
    val scope = rememberCoroutineScope()
    val snackbar = remember(identity) { SnackbarHostState() }
    var session by remember(identity) { mutableStateOf<CouiPairingSession?>(null) }
    var status by remember(identity) { mutableStateOf(JSONObject()) }
    var pendingRequest by remember(identity) { mutableStateOf(false) }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }

    fun stop() {
        pendingRequest = false
        session?.close()
        session = null
    }
    fun start() {
        if (!eligible || session != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
            pairingIdentity(repository.state.value) != identity) return
        status = InductiveKeyManager.json("state", "refreshing", "busy", true)
        val next = CouiPairingSession(app, repository, identity) { value ->
            status = value
            // A manager call, BIND acknowledgement or an existing bond is not a verified pairing result.
            // Report only the real request-start signal; all later pairing results stay out of this UI.
            if (pendingRequest && value.optBoolean("pairRequestStarted")) {
                pendingRequest = false
                scope.launch { snackbar.showSnackbar(context.getString(R.string.ciu_request_started)) }
            } else if (pendingRequest && (value.optBoolean("requestRejected") ||
                    value.optString("state") in setOf("error", "stale_session") ||
                    (!value.optBoolean("busy") && value.optString("state") == "ready"))) {
                pendingRequest = false
                scope.launch { snackbar.showSnackbar(context.getString(R.string.ciu_request_not_started)) }
            }
        }
        session = next
        next.start()
    }
    // Granting permission or enabling Bluetooth never resumes a previously captured pairing action.
    // The user must click Pair this phone again after returning from either system prompt.
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val bluetoothLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    DisposableEffect(lifecycle, identity, eligible) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> start()
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> resumed = false
                // A system prompt can pause the Activity. Leaving retires only this local session.
                Lifecycle.Event.ON_STOP -> { stop(); status = JSONObject() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        start()
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
    fun back() { stop(); onBack() }
    BackHandler { back() }

    val version = when (status.optInt("generation", -1)) {
        0 -> R.string.ciu_state_off
        1 -> R.string.ciu_version_10
        2 -> R.string.ciu_version_20
        3 -> R.string.ciu_version_30
        else -> R.string.ciu_status_unknown
    }
    val canPair = resumed && eligible && session != null && !pendingRequest && status.allowsPairRequest()
    CouiPageScaffold(
        title = stringResource(R.string.ciu_title),
        onBack = ::back,
        modifier = modifier,
        snackbarHostState = snackbar,
        actions = {
            IconButton(onClick = { stop(); start() }, enabled = eligible && resumed) {
                Icon(COUIIcons.Refresh, stringResource(R.string.cap_refresh))
            }
        },

    ) { page ->
        LazyColumn(
            modifier = Modifier.couiPageScroll(page),
            contentPadding = page.contentPadding,
            flingBehavior = rememberCOUIFlingBehavior(),
        ) {
            item("vehicle") {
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
                            Button(enabled = canPair, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                colors = ButtonDefaults.buttonColorsPrimary(), onClick = {
                                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                        pairingIdentity(repository.state.value) == identity && canPair && !pendingRequest) {
                                        when {
                                            !pairingPermission(app) -> permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                                            !pairingBluetooth(app) -> runCatching {
                                                bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                                            }.onFailure {
                                                scope.launch { snackbar.showSnackbar(context.getString(R.string.ciu_request_not_started)) }
                                            }
                                            else -> { pendingRequest = true; session?.requestPair() }
                                        }
                                    }
                                }) {
                                Text(stringResource(R.string.ciu_pair_step_pair))
                            }
                        }
                    }
                }
            }
        }
    }
}
