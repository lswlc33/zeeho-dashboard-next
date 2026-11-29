package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** 外设由已接受欢迎说明的主界面持有；换页保留会话，后台释放GATT，回前台重连。 */
@Composable
internal fun rememberCouiExternalDeviceController(state: CouiState, repository: CouiRepository): ExternalDeviceController {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 身份切换创建空连接会话；旧 controller 的 GATT/扫描/迟到回调随 effect 释放。
    val identity = state.accessIdentity()
    val controller = remember(context, identity, state.accountEpoch, state.vehicleEpoch) {
        val frame = NativeStore.receiptSnapshot()
        ExternalDeviceController(context, identity?.vin) {
            identity != null && frame != null && repository.state.value.accessIdentity() == identity &&
                couiWidgetIdentityMatches(repository.state.value, frame) && NativeStore.sameVehicle(context, frame)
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
