package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** 观察器换绑只移除观察器；身份变更或页面卸载才销毁仪表会话。 */
@Composable
internal fun ObserveCouiGaugeLifecycle(
    identity: List<Any?>,
    lifecycle: Lifecycle,
    onResumed: (Boolean) -> Unit,
    onRetired: () -> Unit,
) {
    val resumedChanged by rememberUpdatedState(onResumed)
    DisposableEffect(identity) {
        onDispose { onRetired() }
    }
    DisposableEffect(lifecycle) {
        var lastResumed: Boolean? = null
        fun synchronize() {
            val next = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (lastResumed != next) {
                lastResumed = next
                resumedChanged(next)
            }
        }
        val observer = LifecycleEventObserver { _, _ -> synchronize() }
        lifecycle.addObserver(observer)
        // Registry 绑定时会回放多个历史事件；只交付一次当前状态。
        synchronize()
        onDispose { lifecycle.removeObserver(observer) }
    }
}
