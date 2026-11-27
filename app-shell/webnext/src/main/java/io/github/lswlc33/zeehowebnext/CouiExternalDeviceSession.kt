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
internal fun rememberCouiExternalDeviceController(): ExternalDeviceController {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val controller = remember(context) { ExternalDeviceController(context) }
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            controller.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            if (event == Lifecycle.Event.ON_RESUME) controller.refreshEnvironment()
        }
        lifecycle.addObserver(observer)
        controller.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose { lifecycle.removeObserver(observer); controller.close() }
    }
    return controller
}
