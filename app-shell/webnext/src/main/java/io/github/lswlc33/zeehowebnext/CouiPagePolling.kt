package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** 仅界面状态观察：不可见时取消轮询，回到可见状态立即读一次；不管理后台业务。 */
@Composable
internal fun CouiPagePolling(
    intervalMs: Long,
    lifecycle: Lifecycle = LocalLifecycleOwner.current.lifecycle,
    identity: Any? = Unit,
    poll: suspend (Int) -> Unit,
) {
    require(intervalMs > 0)
    val currentPoll by rememberUpdatedState(poll)
    LaunchedEffect(lifecycle, intervalMs, identity) {
        // 直接响应生命周期停止，不能依赖后台页面是否还有机会重组。
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var tick = 0
            while (currentCoroutineContext().isActive) {
                currentPoll(tick++)
                delay(intervalMs)
            }
        }
    }
}
