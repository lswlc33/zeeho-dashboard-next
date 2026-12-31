package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** 每个可见生命周期/主动刷新最多三次图片读取，不轮询业务接口。 */
internal object CouiAvatarRecovery {
    suspend fun <T : Any> load(fetch: suspend () -> T?): T? = load(::delay, fetch)

    suspend fun <T : Any> load(
        pause: suspend (Long) -> Unit,
        fetch: suspend () -> T?,
    ): T? {
        for (wait in listOf(0L, 2_000L, 5_000L)) {
            currentCoroutineContext().ensureActive()
            if (wait > 0) pause(wait)
            currentCoroutineContext().ensureActive()
            val result = fetch()
            currentCoroutineContext().ensureActive()
            if (result != null) return result
        }
        return null
    }
}
