package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

private fun reply(id: Long, read: Boolean = false) = CouiMarketReply(id, read, "synthetic", "Fixture", "Reply")
private class InboxFixture(var snapshot: CouiMarketInboxSnapshot) : CouiMarketInboxTransport {
    val writes = mutableListOf<Long>()
    var beforeLoad: suspend () -> Unit = {}
    var afterWrite: suspend (Long) -> Unit = {}
    var failLoad = false
    override suspend fun load(): CouiMarketInboxSnapshot {
        beforeLoad()
        if (failLoad) throw IllegalStateException("fixture load failure")
        return snapshot
    }
    override suspend fun markRead(id: Long) {
        writes += id
        val wasUnread = snapshot.replies.any { it.id == id && !it.read }
        snapshot = CouiMarketInboxSnapshot(snapshot.replies.map { if (it.id == id) it.copy(read = true) else it },
            (snapshot.unread - if (wasUnread) 1 else 0).coerceAtLeast(0))
        afterWrite(id)
    }
}

private suspend fun settle(inbox: CouiMarketInbox) {
    repeat(1000) { if (!inbox.loading) return; yield() }
    error("inbox did not settle")
}

fun main() = runBlocking {
    fun owner(api: CouiMarketInboxTransport?, current: () -> Boolean = { true }) = CouiMarketInbox(
        available = true, transport = api,
        scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job])), isCurrent = current)

    // 整体 unread 不随当前页中的红点数量变化；读取失败保留已知总数。
    run {
        val api = InboxFixture(CouiMarketInboxSnapshot(listOf(reply(1, true)), 6))
        val inbox = owner(api)
        inbox.refresh(); settle(inbox)
        check(inbox.loaded && inbox.unreadCount == 6 && inbox.replies.none { !it.read })
        api.failLoad = true
        inbox.refresh(); settle(inbox)
        check(inbox.unreadCount == 6 && inbox.error == CouiMarketInboxError.LOAD)
        inbox.dispose()
    }
    run {
        val api = InboxFixture(CouiMarketInboxSnapshot(emptyList(), 0)).apply { failLoad = true }
        val inbox = owner(api)
        inbox.refresh(); settle(inbox)
        check(!inbox.loaded && inbox.error == CouiMarketInboxError.LOAD)
        inbox.dispose()
    }
    // 相同一轮 read-all 共用单飞，只写一次去重后的未读 ID；成功必须读回零。
    run {
        val api = InboxFixture(CouiMarketInboxSnapshot(listOf(reply(1), reply(1), reply(2, true)), 1))
        val gate = CompletableDeferred<Unit>()
        api.beforeLoad = { gate.await() }
        val inbox = owner(api)
        val first = async { inbox.markAllRead() }
        yield()
        val duplicate = async { inbox.markAllRead() }
        yield(); gate.complete(Unit)
        check(first.await() && duplicate.await())
        check(api.writes == listOf(1L) && inbox.unreadCount == 0)
        inbox.dispose()
    }
    // 最近 100 条以外仍有未读，不能伪报全部已读。
    run {
        val api = InboxFixture(CouiMarketInboxSnapshot(listOf(reply(1)), 6))
        val inbox = owner(api)
        check(!inbox.markAllRead())
        check(api.writes == listOf(1L) && inbox.unreadCount == 5 && inbox.error == CouiMarketInboxError.PARTIAL)
        inbox.dispose()
    }
    // POST 的结果未知时不重放；读回计数，同时报告本轮未能完整核实。
    run {
        val api = InboxFixture(CouiMarketInboxSnapshot(listOf(reply(1), reply(2)), 2))
        api.afterWrite = { throw IllegalStateException("fixture ambiguous write") }
        val inbox = owner(api)
        check(!inbox.markAllRead())
        check(api.writes == listOf(1L) && inbox.unreadCount == 1 && inbox.error == CouiMarketInboxError.WRITE)
        inbox.dispose()
    }
    // 非协作式旧读取即便回来，也必须过当前身份/代次检查后才能发布。
    run {
        val api = InboxFixture(CouiMarketInboxSnapshot(listOf(reply(1)), 7))
        val gate = CompletableDeferred<Unit>()
        api.beforeLoad = { withContext(NonCancellable) { gate.await() } }
        var current = true
        val inbox = owner(api) { current }
        inbox.refresh(); yield()
        current = false; gate.complete(Unit); settle(inbox)
        check(!inbox.loaded && inbox.unreadCount == 0 && api.writes.isEmpty())
        check(!inbox.markAllRead())
        inbox.dispose()
    }
    // read-all 作废在途刷新；旧页不能覆盖写后读回。
    run {
        val api = InboxFixture(CouiMarketInboxSnapshot(listOf(reply(1)), 1))
        val gate = CompletableDeferred<Unit>()
        var loads = 0
        api.beforeLoad = { if (++loads == 1) withContext(NonCancellable) { gate.await() } }
        val inbox = owner(api)
        inbox.refresh(); yield()
        val write = async { inbox.markAllRead() }; yield()
        gate.complete(Unit)
        check(write.await() && inbox.unreadCount == 0 && api.writes == listOf(1L))
        inbox.dispose()
    }
    // 账号/地址在一条 POST 后变化，后续 ID 不得继续发送给旧身份。
    run {
        val api = InboxFixture(CouiMarketInboxSnapshot(listOf(reply(1), reply(2)), 2))
        var current = true
        api.afterWrite = { current = false }
        val inbox = owner(api) { current }
        val result = runCatching { inbox.markAllRead() }
        check(result.exceptionOrNull() is CancellationException && api.writes == listOf(1L))
        inbox.dispose()
    }
    // 单条已读同样按服务端状态核实，不能仅本地扣减。
    run {
        val api = InboxFixture(CouiMarketInboxSnapshot(listOf(reply(1)), 1))
        val inbox = owner(api)
        inbox.refresh(); settle(inbox)
        check(inbox.markRead(inbox.replies.single()))
        check(inbox.unreadCount == 0 && inbox.replies.single().read)
        inbox.dispose()
    }
    println("COUI market inbox contract passed: server totals, unknown/error retention, deduped single-flight writes, partial/ambiguous readback, stale identity, refresh ordering, single-row verification")
}
