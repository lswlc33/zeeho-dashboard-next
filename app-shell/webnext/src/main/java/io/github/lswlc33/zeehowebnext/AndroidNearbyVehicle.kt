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
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import kotlinx.coroutines.delay

/** Android 共享爱车页的有界只读蓝牙短扫；仅在位置隐藏且身份、凭据均有效时返回 RSSI，不落盘、不联网。 */
internal fun nearbyRealVehicle(state: AppState): Boolean {
    val account = state.account ?: return false
    val vehicle = state.vehicle ?: return false
    val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return false
    return state.selectedVin.isNotBlank() && vehicle.vin == state.selectedVin &&
        vehicle.ownerAccountId == state.selectedVehicleAccountId &&
        listOf(account.id, account.token, account.userid, owner.id, owner.token, owner.userid).all { it.isNotBlank() }
}

@Composable
internal fun rememberAndroidNearbyVehicleRssi(
    repository: AppRepository,
    identity: AppFeatureIdentity?,
    hidden: Boolean,
): Int? {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scanner = remember(context) { NearbyVehicle(context, Handler(Looper.getMainLooper())) }
    val leases = remember(scanner) { CouiNearbyLease() }
    val state by repository.state.collectAsState()
    val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
    val mac = NearbyVehicle.address(home?.text("bluetoothAddress"))
    val name = NearbyVehicle.broadcastName(home?.text("multimediaBluetoothName"))
    val account = state.account
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    val key = listOf(identity, state.accountEpoch, state.vehicleEpoch, state.currentAccountId,
        state.selectedVehicleAccountId, state.selectedVin, account?.id, account?.token, account?.userid,
        owner?.id, owner?.token, owner?.userid, mac, name)
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var revision by remember { mutableIntStateOf(0) }
    var rssi by remember(key, hidden, resumed) { mutableStateOf<Int?>(null) }
    var successSequence by remember(key, hidden, resumed) { mutableLongStateOf(0L) }
    var permissionPending by remember { mutableStateOf(false) }
    val clearResult = rememberUpdatedState { rssi = null }
    val latestHidden = rememberUpdatedState(hidden)
    val latestResumed = rememberUpdatedState(resumed)
    val available = identity != null && nearbyRealVehicle(state) && home != null && (mac.isNotEmpty() || name.isNotEmpty())
    val preferences = remember(context) { context.getSharedPreferences("coui-nearby-permission", Context.MODE_PRIVATE) }
    // 系统升级到附近设备权限后可申请一次新权限组；换页、换车、重启不重置拒绝记录。
    val permissionKey = if (Build.VERSION.SDK_INT >= 31) "nearby-v1" else "location-v1"
    fun missingPermissions() = couiNearbyMissingPermissions(Build.VERSION.SDK_INT) {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }
    fun eligible(now: AppState): Boolean {
        val target = identity ?: return false
        val nowAccount = now.account ?: return false
        val nowOwner = now.accounts.firstOrNull { it.id == now.vehicle?.ownerAccountId } ?: return false
        val nowHome = now.responses["vehicle_home"]?.takeIf { it.ok }?.obj() ?: return false
        return available && latestHidden.value && latestResumed.value &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            repository.featureIdentityCurrent(target) && nearbyRealVehicle(now) &&
            nowAccount.id == account?.id && nowAccount.token == account?.token && nowAccount.userid == account?.userid &&
            nowOwner.id == owner?.id && nowOwner.token == owner?.token && nowOwner.userid == owner?.userid &&
            now.accountEpoch == state.accountEpoch && now.vehicleEpoch == state.vehicleEpoch &&
            now.currentAccountId == state.currentAccountId &&
            now.selectedVehicleAccountId == state.selectedVehicleAccountId &&
            now.selectedVin == state.selectedVin &&
            NearbyVehicle.address(nowHome.text("bluetoothAddress")) == mac &&
            NearbyVehicle.broadcastName(nowHome.text("multimediaBluetoothName")) == name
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
                revision++
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); leases.invalidate(); scanner.stop() }
    }
    DisposableEffect(scanner, lifecycle, key, hidden, resumed, revision, available) {
        val ticket = leases.open()
        if (hidden && resumed && available && eligible(repository.state.value) && missingPermissions().isEmpty()) {
            scanner.resume()
            scanner.begin("shared-home", revision, identity?.vehicleEpoch ?: 0L, mac, name, {
                ticket.active && eligible(repository.state.value) && missingPermissions().isEmpty()
            }, { found ->
                // Java 已检查回执；这里再守租约，防止暂停后同身份恢复时接纳旧任务。
                if (ticket.active && eligible(repository.state.value) && missingPermissions().isEmpty()) {
                    rssi = found
                    successSequence++
                }
            })
        }
        onDispose { ticket.close(); scanner.stop() }
    }
    // 仓库身份或凭据改变时主动停扫，不必等下一次 BLE 回调才释放扫描器。
    LaunchedEffect(repository, scanner, lifecycle, key, hidden, resumed, revision, available) {
        repository.state.collect {
            scanner.recheck()
            if (!eligible(it) || missingPermissions().isNotEmpty()) {
                leases.invalidate()
                scanner.stop()
                rssi = null
            }
        }
    }
    LaunchedEffect(scanner, lifecycle, key, hidden, resumed, revision, available) {
        val missing = missingPermissions()
        if (hidden && resumed && available && eligible(repository.state.value) && missing.isNotEmpty() &&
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
    return rssi?.takeIf { hidden && resumed && available && eligible(repository.state.value) && missingPermissions().isEmpty() }
}
