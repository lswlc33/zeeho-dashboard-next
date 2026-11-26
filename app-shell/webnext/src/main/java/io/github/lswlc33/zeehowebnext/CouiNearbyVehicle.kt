package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

internal data class CouiNearbyState(val rssi: Int?, val available: Boolean, val requestScan: () -> Unit)

/** 爱车页前台且位置隐藏时自动执行有界短扫；结果仅供首页显示，不落盘、不联网。 */
@Composable
internal fun rememberCouiNearbyVehicle(state: CouiState, repository: CouiRepository, hidden: Boolean): CouiNearbyState {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scanner = remember(context) { NearbyVehicle(context, Handler(Looper.getMainLooper())) }
    val leases = remember(scanner) { CouiNearbyLease() }
    val latestState = rememberUpdatedState(state)
    val latestHidden = rememberUpdatedState(hidden)
    val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
    val mac = NearbyVehicle.address(home?.optString("bluetoothAddress"))
    val name = NearbyVehicle.broadcastName(home?.optString("multimediaBluetoothName"))
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    val key = listOf(state.accountEpoch, state.vehicleEpoch, state.currentAccountId, state.vehicle?.ownerAccountId,
        state.account?.token, state.account?.userid, owner?.token, owner?.userid, state.selectedVin, mac, name)
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var revision by remember { mutableIntStateOf(0) }
    var rssi by remember(key, hidden, resumed) { mutableStateOf<Int?>(null) }
    var successSequence by remember(key, hidden, resumed) { mutableLongStateOf(0L) }
    var permissionPending by remember { mutableStateOf(false) }
    val clearResult = rememberUpdatedState { rssi = null }
    val available = couiNearbyRealVehicle(state) && home != null && (mac.isNotEmpty() || name.isNotEmpty())
    val preferences = remember(context) { context.getSharedPreferences("coui-nearby-permission", Context.MODE_PRIVATE) }
    // 系统升级到附近设备权限后可申请一次新权限组；换页、换车、重启不重置拒绝记录。
    val permissionKey = if (Build.VERSION.SDK_INT >= 31) "nearby-v1" else "location-v1"
    fun missingPermissions() = couiNearbyMissingPermissions(Build.VERSION.SDK_INT) {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }
    fun eligible(frame: NativeStore.Session): Boolean {
        val input = latestState.value
        val now = repository.state.value
        val nowHome = now.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
        return available && latestHidden.value && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            couiNearbyRealVehicle(input) && couiNearbyRealVehicle(now) &&
            input.accountEpoch == state.accountEpoch && input.vehicleEpoch == state.vehicleEpoch &&
            now.accountEpoch == state.accountEpoch && now.vehicleEpoch == state.vehicleEpoch &&
            couiWidgetIdentityMatches(state, frame) && couiWidgetIdentityMatches(input, frame) &&
            couiWidgetIdentityMatches(now, frame) && nowHome != null &&
            NearbyVehicle.address(nowHome.optString("bluetoothAddress")) == mac &&
            NearbyVehicle.broadcastName(nowHome.optString("multimediaBluetoothName")) == name &&
            NativeStore.sameVehicle(context, frame)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionPending = false
        // 只唤醒当前页面重新核验系统权限与完整身份，绝不复用申请时的车辆回调。
        revision++
    }
    DisposableEffect(lifecycle, scanner) {
        val observer = LifecycleEventObserver { _, event ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!resumed) {
                leases.invalidate()
                scanner.stop()
                clearResult.value()
            } else if (event == Lifecycle.Event.ON_RESUME) {
                // 即使暂停/恢复发生在同一次重组前，也必须取得全新扫描租约。
                revision++
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); leases.invalidate(); scanner.stop() }
    }
    DisposableEffect(scanner, lifecycle, key, hidden, resumed, revision, available) {
        val ticket = leases.open()
        val frame = NativeStore.receiptSnapshot()
        if (hidden && resumed && frame != null && eligible(frame) && missingPermissions().isEmpty()) {
            scanner.resume()
            scanner.begin("coui-home", revision, frame.vehicleEpoch, mac, name, {
                ticket.active && eligible(frame) && missingPermissions().isEmpty()
            }, { found ->
                // Java 已检查回执；这里再守租约，防止暂停后同身份恢复时接纳旧任务。
                if (ticket.active && eligible(frame) && missingPermissions().isEmpty()) {
                    rssi = found
                    successSequence++
                }
            })
        }
        onDispose { ticket.close(); scanner.stop() }
    }
    // 仓库身份改变时主动停扫，不必等下一次 BLE 回调才释放扫描器。
    LaunchedEffect(repository, scanner, lifecycle, key, hidden, resumed, revision, available) {
        repository.state.collect {
            scanner.recheck()
            val frame = NativeStore.receiptSnapshot()
            if (frame == null || !eligible(frame) || missingPermissions().isNotEmpty()) {
                leases.invalidate()
                scanner.stop()
                rssi = null
            }
        }
    }
    LaunchedEffect(scanner, lifecycle, key, hidden, resumed, revision, available) {
        val frame = NativeStore.receiptSnapshot()
        val missing = missingPermissions()
        if (hidden && resumed && frame != null && eligible(frame) && missing.isNotEmpty() &&
            !permissionPending && !preferences.getBoolean(permissionKey, false)) {
            // 先持久化再弹系统权限框；拒绝、进程重建和账号切换都不会重复申请。
            if (preferences.edit().putBoolean(permissionKey, true).commit()) {
                permissionPending = true
                try { permission.launch(missing.toTypedArray()) }
                catch (_: IllegalStateException) { permissionPending = false }
            }
        }
    }
    LaunchedEffect(successSequence, key, hidden, resumed) {
        if (rssi != null) { delay(60_000); rssi = null }
    }
    val displayFrame = NativeStore.receiptSnapshot()
    val visibleRssi = rssi?.takeIf { displayFrame != null && eligible(displayFrame) && missingPermissions().isEmpty() }
    return CouiNearbyState(visibleRssi, available) {
        val frame = NativeStore.receiptSnapshot()
        if (frame != null && eligible(frame) && missingPermissions().isEmpty()) revision++
    }
}
