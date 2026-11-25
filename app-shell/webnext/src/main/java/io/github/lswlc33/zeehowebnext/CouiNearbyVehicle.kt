package io.github.lswlc33.zeehowebnext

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

/** 只在爱车页前台且位置隐藏时执行一次有界扫描；结果不落盘、不发送到服务器。 */
@Composable
internal fun rememberCouiNearbyVehicle(state: CouiState, repository: CouiRepository, hidden: Boolean): CouiNearbyState {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scanner = remember { NearbyVehicle(context.applicationContext, Handler(Looper.getMainLooper())) }
    val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
    val mac = NearbyVehicle.address(home?.optString("bluetoothAddress"))
    val name = NearbyVehicle.broadcastName(home?.optString("multimediaBluetoothName"))
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    val key = listOf(state.accountEpoch, state.vehicleEpoch, state.currentAccountId, state.vehicle?.ownerAccountId,
        state.account?.token, state.account?.userid, owner?.token, owner?.userid, state.selectedVin, mac, name)
    var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var revision by remember { mutableIntStateOf(0) }
    var rssi by remember(key, hidden, resumed) { mutableStateOf<Int?>(null) }
    var successSequence by remember(key, hidden, resumed) { mutableLongStateOf(0L) }
    val available = !state.demo && state.vehicle != null && state.responses["vehicle_home"]?.ok == true &&
        (mac.isNotEmpty() || name.isNotEmpty())
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) revision++
    }
    DisposableEffect(lifecycle, scanner) {
        val observer = LifecycleEventObserver { _, event ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) scanner.stop()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); scanner.stop() }
    }
    DisposableEffect(key, hidden, resumed, revision, available) {
        val frame = NativeStore.receiptSnapshot()
        val latest = repository.state.value
        // 不能将旧 state 的 MAC 借同 VIN 的新凭据开扫；仓库与原生两层身份均须一致。
        val valid = available && hidden && resumed && frame != null &&
            couiWidgetIdentityMatches(state, frame) && couiWidgetIdentityMatches(latest, frame) &&
            latest.accountEpoch == state.accountEpoch && latest.vehicleEpoch == state.vehicleEpoch &&
            NativeStore.sameVehicle(context, frame)
        if (valid && NearbyVehicle.hasPermission(context)) {
            scanner.resume()
            scanner.begin("coui-home", revision, frame!!.vehicleEpoch, mac, name, {
                val now = repository.state.value
                val nowHome = now.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
                hidden && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !now.demo &&
                    now.accountEpoch == latest.accountEpoch && now.vehicleEpoch == latest.vehicleEpoch &&
                    couiWidgetIdentityMatches(now, frame) &&
                    NearbyVehicle.address(nowHome?.optString("bluetoothAddress")) == mac &&
                    NearbyVehicle.broadcastName(nowHome?.optString("multimediaBluetoothName")) == name &&
                    NativeStore.sameVehicle(context, frame)
            }, { found -> rssi = found; successSequence++ })
        }
        onDispose { scanner.stop() }
    }
    LaunchedEffect(successSequence, key, hidden, resumed) {
        if (rssi != null) { delay(60_000); rssi = null }
    }
    return CouiNearbyState(rssi, available) {
        if (available && hidden && resumed) {
            if (NearbyVehicle.hasPermission(context)) revision++ else permission.launch(NearbyVehicle.permission())
        }
    }
}
