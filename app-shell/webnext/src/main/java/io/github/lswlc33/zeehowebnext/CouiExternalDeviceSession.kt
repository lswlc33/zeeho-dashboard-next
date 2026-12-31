package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** 捕获账号与车辆属主的双身份及代次；不以原生桥的异步投影判断选车是否就绪。 */
internal data class CouiExternalDeviceIdentity(
    val accountId: String, val accountToken: String, val accountUserId: String,
    val ownerId: String, val ownerToken: String, val ownerUserId: String,
    val vin: String, val accountEpoch: Long, val vehicleEpoch: Long,
)

internal fun CouiState.externalDeviceIdentity(): CouiExternalDeviceIdentity? {
    if (demo) return null
    val current = account ?: return null
    val selected = vehicle ?: return null
    val owner = accounts.firstOrNull { it.id == selected.ownerAccountId } ?: return null
    // 车辆归属账号才提供车辆凭据；另一当前账号失效不能冒充所选车辆不可用。
    if (owner.id.isBlank() || owner.token.isBlank() || owner.id in failedAccountIds || selected.vin.isBlank()) return null
    return CouiExternalDeviceIdentity(current.id, current.token, current.userid, owner.id, owner.token, owner.userid,
        selected.vin, accountEpoch, vehicleEpoch)
}

/** 外设由已接受欢迎说明的主界面持有；换页保留会话，后台释放GATT，回前台重连。 */
@Composable
internal fun rememberCouiExternalDeviceController(state: CouiState, repository: CouiRepository): ExternalDeviceController {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 身份切换创建空连接会话；旧 controller 的 GATT/扫描/迟到回调随 effect 释放。
    val identity = state.externalDeviceIdentity()
    val controller = remember(context, identity, state.accountEpoch, state.vehicleEpoch) {
        ExternalDeviceController(context, identity?.vin) {
            identity != null && repository.state.value.externalDeviceIdentity() == identity
        }
    }
    // 生命周期 owner 可换绑；只有控制器实例退役或主界面卸载才永久关闭连接对象。
    DisposableEffect(controller) { onDispose { controller.close() } }
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            controller.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            if (event == Lifecycle.Event.ON_RESUME) controller.refreshEnvironment()
        }
        lifecycle.addObserver(observer)
        controller.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose { lifecycle.removeObserver(observer) }
    }
    return controller
}
