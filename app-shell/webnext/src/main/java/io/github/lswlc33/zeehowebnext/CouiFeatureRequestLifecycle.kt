package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** A fresh request lease for each mounted STARTED visit and each identity key change. */
@Composable
internal fun rememberCouiFeatureRequestScope(vararg keys: Any?): CouiFeatureRequestScope {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val holder = remember(lifecycle, *keys) {
        mutableStateOf(CouiFeatureRequestScope {
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }.also { if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) it.close() })
    }
    DisposableEffect(lifecycle, holder) {
        fun synchronize() {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                if (!holder.value.isActive) holder.value = CouiFeatureRequestScope {
                    lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                }
            } else holder.value.close()
        }
        val observer = LifecycleEventObserver { _, _ -> synchronize() }
        lifecycle.addObserver(observer)
        synchronize()
        onDispose { lifecycle.removeObserver(observer); holder.value.close() }
    }
    return holder.value
}
