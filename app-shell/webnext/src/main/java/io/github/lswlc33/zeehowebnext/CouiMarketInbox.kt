package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class CouiMarketReply(
    val id: Long,
    val read: Boolean,
    val wallpaperId: String,
    val author: String,
    val content: String,
)

internal data class CouiMarketInboxSnapshot(val replies: List<CouiMarketReply>, val unread: Int)

/** 传输只绑定当前所选账号；不可复用车辆属主或原生上传会话。 */
internal interface CouiMarketInboxTransport {
    suspend fun load(): CouiMarketInboxSnapshot
    suspend fun markRead(id: Long)
}

internal enum class CouiMarketInboxError { CONFIG, LOAD, WRITE, PARTIAL }

/** Dashboard 唯一持有，市场入口与全局信封共用；所有状态更新在持有它的主线程 scope。 */
internal class CouiMarketInbox(
    val available: Boolean,
    private val transport: CouiMarketInboxTransport?,
    private val scope: CoroutineScope,
    private val isCurrent: () -> Boolean,
    initialError: CouiMarketInboxError? = null,
) {
    var unreadCount by mutableIntStateOf(0)
        private set
    var replies by mutableStateOf<List<CouiMarketReply>>(emptyList())
        private set
    var loaded by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var markingRead by mutableStateOf(false)
        private set
    var error by mutableStateOf(initialError)
        private set

    private val requests = Mutex()
    private var refreshJob: Job? = null
    private var allRead: CompletableDeferred<Boolean>? = null
    private var generation = 0L
    @Volatile private var disposed = false

    private fun current(): Boolean = !disposed && isCurrent()
    private fun checkCurrent(ticket: Long) {
        if (!current() || ticket != generation) throw CancellationException("STALE_MARKET_INBOX")
    }

    private fun publish(snapshot: CouiMarketInboxSnapshot, ticket: Long) {
        checkCurrent(ticket)
        require(snapshot.unread >= 0 && snapshot.replies.all { it.id > 0 })
        replies = snapshot.replies.distinctBy { it.id }
        // 服务端 unread 覆盖整个收件箱；列表只有最近 100 条，不能按当前页重算或钳制。
        unreadCount = snapshot.unread
        loaded = true
    }

    fun refresh() {
        if (!available || transport == null || !current() || loading || markingRead) return
        val ticket = ++generation
        loading = true
        refreshJob = scope.launch {
            try {
                requests.withLock {
                    checkCurrent(ticket)
                    val snapshot = transport.load()
                    publish(snapshot, ticket)
                    error = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current() && ticket == generation) error = CouiMarketInboxError.LOAD
                // 失败保留已知计数；初次失败由 loaded=false 表示未知，而不是伪装成零条。
            } finally {
                if (ticket == generation) loading = false
            }
        }
    }

    /** 调用方先确认用户意图；重复点击共享同一轮写入，不自动重放任何 POST。 */
    suspend fun markAllRead(): Boolean {
        allRead?.let { return it.await() }
        val flight = CompletableDeferred<Boolean>()
        allRead = flight
        try {
            val result = markReadIds(null)
            flight.complete(result)
            return result
        } catch (cancelled: CancellationException) {
            flight.cancel(cancelled)
            throw cancelled
        } finally {
            if (allRead === flight) allRead = null
        }
    }

    suspend fun markRead(reply: CouiMarketReply): Boolean {
        if (replies.none { it.id == reply.id && !it.read }) return false
        return markReadIds(setOf(reply.id))
    }

    private suspend fun markReadIds(ids: Set<Long>?): Boolean {
        val api = transport ?: return false
        if (!available || !current() || markingRead) return false
        val ticket = ++generation
        markingRead = true
        refreshJob?.cancel()
        loading = false
        try {
            return requests.withLock {
                checkCurrent(ticket)
                val before = api.load()
                publish(before, ticket)
                var writeFailed = false
                for (reply in before.replies.distinctBy { it.id }) {
                    if (reply.read || (ids != null && reply.id !in ids)) continue
                    checkCurrent(ticket)
                    try {
                        api.markRead(reply.id)
                        checkCurrent(ticket)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // 发送失败可能已落服务端，停止本轮；只读回，不重试写请求。
                        writeFailed = true
                        break
                    }
                }
                checkCurrent(ticket)
                val after = api.load()
                publish(after, ticket)
                val verified = !writeFailed && if (ids == null) after.unread == 0 else
                    ids.all { id -> after.replies.any { it.id == id && it.read } }
                error = when {
                    writeFailed -> CouiMarketInboxError.WRITE
                    !verified -> CouiMarketInboxError.PARTIAL
                    else -> null
                }
                verified
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (current() && ticket == generation) error = CouiMarketInboxError.WRITE
            return false
        } finally {
            if (ticket == generation) markingRead = false
        }
    }

    fun dispose() {
        disposed = true
        ++generation
        scope.cancel()
    }
}
