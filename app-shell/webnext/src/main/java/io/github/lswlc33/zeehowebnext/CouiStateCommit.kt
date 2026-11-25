package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 进入落盘前仍响应取消；提交开始后必须将文件、内存代次和原生会话一并发布。 */
internal suspend fun <T> commitCouiState(block: suspend () -> T): T {
    currentCoroutineContext().ensureActive()
    return withContext(NonCancellable) { block() }
}
