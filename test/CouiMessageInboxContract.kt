package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject

private fun expect(value: Boolean, label: String) { check(value) { label } }
private fun rawPage(start: Int, count: Int, unread: Any = 0, noRead: Int? = 26): CouiReply {
    val rows = JSONArray()
    repeat(count) { rows.put(JSONObject().put("messageId", "synthetic-" + (start + it)).put("content", "Synthetic message").put("unread", unread)) }
    val data = JSONObject().put("messageVOList", rows)
    noRead?.let { data.put("noRead", it) }
    return CouiReply(ok = true, data = data)
}
private fun count(value: Int?) = CouiReply(ok = true, data = JSONObject().apply { value?.let { put("noRead", it) } })
private fun parsed(reply: CouiReply, page: Int = 1, size: Int = 20) = checkNotNull(parseCouiMessagePage(reply, page, size))
private suspend fun settle() { repeat(40) { yield() } }

fun main() = runBlocking {
    val raw = rawPage(0, 20)
    raw.obj().put("totalPages", 3).put("opaqueEvidence", "synthetic")
    val normalized = normalizeCouiMessageReply(raw)
    expect(raw.obj().optJSONArray("list") == null, "raw return must remain untouched")
    expect(normalized.obj().optString("opaqueEvidence") == "synthetic", "preserve metadata")
    expect(normalized.obj().optJSONArray("messageVOList")!!.optJSONObject(0)!!.opt("unread").toString() == "0", "retain raw flag")
    expect(parsed(normalized).rows.all { it.vehicleMessageUnread() }, "raw zero means unread, normalized Boolean stays unread")
    expect(parsed(rawPage(0, 1, 1)).rows.none { it.vehicleMessageUnread() }, "raw one means read")
    expect(parsed(rawPage(0, 1, true)).rows.single().vehicleMessageUnread(), "Boolean true means normalized unread")
    expect(!normalizeCouiMessageReply(rawPage(0, 1, noRead = null)).obj().has("noRead"), "missing unread never becomes zero")
    expect(count(null).messageUnreadCount() == null && !CouiReply(data = JSONObject().put("noRead", 0)).ok, "unknown/failure are not zero")

    val pages = CouiMessagePages()
    val one = checkNotNull(pages.begin())
    expect(pages.begin() == null, "one pending page")
    pages.fail(one)
    expect(pages.nextPage == 1, "failure never advances page")
    val first = checkNotNull(pages.begin())
    expect(pages.accept(first, parsed(raw)), "first page accepts")
    expect(pages.nextPage == 2 && pages.rows.size == 20 && pages.hasMore, "first page retained")
    val read = pages.rows.map { it.vehicleMessageId() }.toMutableSet()
    read += "synthetic-historical-not-in-page"
    expect(vehicleUnreadCount(26, pages.rows, read) == 6, "do not clamp global count to first page or subtract historical IDs")
    val second = checkNotNull(pages.begin())
    expect(pages.accept(second, parsed(rawPage(20, 6), 2)), "second page accepts")
    read += pages.rows.map { it.vehicleMessageId() }
    expect(pages.rows.size == 26 && !pages.hasMore, "append and short raw page terminates")
    expect(vehicleUnreadCount(26, pages.rows, read) == 0, "all retained loaded IDs eliminate phantom six")
    expect(vehicleUnreadCount(6, parsed(rawPage(0, 20, 1)).rows, read) == 6, "server count is not clamped when source rows are read")
    pages.reset()
    val stale = checkNotNull(pages.begin())
    pages.reset()
    expect(!pages.accept(stale, parsed(rawPage(70, 20))), "refresh invalidates in-flight lease")
    val newer = checkNotNull(pages.begin())
    pages.accept(newer, parsed(rawPage(0, 20)))
    val repeat = checkNotNull(pages.begin())
    pages.accept(repeat, parsed(rawPage(0, 20), 2))
    expect(!pages.hasMore && pages.repeatedPage && pages.rows.size == 20, "repeated page stops infinite loading")
    val dedup = CouiMessagePages(3)
    dedup.accept(checkNotNull(dedup.begin()), parsed(rawPage(0, 3), size = 3))
    dedup.accept(checkNotNull(dedup.begin()), parsed(rawPage(2, 3), 2, 3))
    expect(dedup.rows.size == 5 && dedup.hasMore, "dedup does not treat deduped length as short raw page")
    expect(parsed(rawPage(0, 20).also { it.obj().put("hasMore", false) }).terminal, "explicit reliable metadata ends paging")

    // Exercise the production Repository, not only the injected controller boundary.
    val fixtureDir = java.nio.file.Files.createTempDirectory("coui-message-repo-").toFile()
    try {
        var allowed = true
        var transportCalls = 0
        var held: CompletableDeferred<CouiReply>? = null
        val entered = CompletableDeferred<Unit>()
        val transport = object : CouiTransport {
            override suspend fun execute(request: CouiApi.Request): CouiReply {
                transportCalls++
                val pending = held
                if (pending != null) { entered.complete(Unit); return pending.await() }
                return if (request.endpoint.id == "msg_read_all") CouiReply(ok = true, data = false) else rawPage(0, 20)
            }
        }
        val repository = CouiRepository(android.content.Context(fixtureDir), transport)
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repository, true)
        @Suppress("UNCHECKED_CAST")
        val flow = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
            .get(repository) as kotlinx.coroutines.flow.MutableStateFlow<CouiState>
        val account = CouiAccount("synthetic-account", "synthetic-token", "synthetic-user")
        flow.value = CouiState(accounts = listOf(account), currentAccountId = account.id)
        val returned = repository.call("msg_list", isCurrent = { allowed })
        expect(returned.obj().optJSONArray("messageVOList") != null && returned.obj().optJSONArray("list") == null,
            "Repository.call returns raw source page")
        val cache = repository.state.value.responses["msg_list"]
        expect(cache?.obj()?.optJSONArray("list")?.length() == 20, "canonical state contains normalized UI page")
        expect(!repository.call("msg_read_all", isCurrent = { allowed }).ok, "explicit server false is a failed write")
        held = CompletableDeferred()
        val pending = async { repository.call("msg_list", mapOf("page" to "2"), isCurrent = { allowed }) }
        entered.await()
        allowed = false
        held!!.complete(rawPage(50, 20))
        expect(pending.await().code == "STALE", "Repository rejects post-network generation change")
        expect(repository.state.value.responses["msg_list"] === cache, "stale page cannot replace canonical cache")
        val before = transportCalls
        expect(repository.call("msg_read_all", isCurrent = { allowed }).code == "STALE" && transportCalls == before,
            "guarded stale read-all never dispatches")
    } finally { fixtureDir.deleteRecursively() }

    expect(!parseCouiMessagePage(rawPage(0, 20).copy(data = rawPage(0, 20).obj().put("total", 6)), 1, 20)!!.terminal,
        "contradictory row total cannot truncate a full source page")

    var identity: List<Any> = listOf("synthetic-account", "synthetic-user", "synthetic-token", 1L, false)
    val captured = identity
    val marked = mutableSetOf<String>()
    var listStarts = 0
    var writes = 0
    var active = 0
    var maxActive = 0
    var pageTwo = CompletableDeferred<CouiReply>()
    var mode = "normal"
    val calls = mutableListOf<String>()
    val inbox = CouiMessageInboxController(this, captured, { identity }, { id, values, current ->
        active++; maxActive = maxOf(maxActive, active)
        try {
            expect(current(), "only current generation is dispatched")
            calls += id + ":" + values["page"].orEmpty()
            when (id) {
                "msg_list" -> {
                    listStarts++
                    if (values["page"] == "2") pageTwo.await()
                    else if (mode == "written") rawPage(100, 2, 1, 0) else rawPage(0, 20)
                }
                "msg_read_all" -> { writes++; mode = "written"; CouiReply(ok = true) }
                else -> count(if (mode == "written") 0 else 26)
            }
        } finally { active-- }
    }, { marked }, { marked += it }, count(26))
    inbox.refresh(); settle()
    expect(inbox.rows.size == 20 && !inbox.loading, "refresh settles")
    inbox.loadMore(); inbox.loadMore(); settle()
    expect(listStarts == 2, "duplicate bottom events request page two once")
    inbox.refresh(); settle()
    expect(active == 1, "refresh waits behind active page")
    pageTwo.complete(rawPage(20, 6)); settle()
    expect(inbox.rows.size == 20 && inbox.rows.none { it.vehicleMessageId() == "synthetic-25" }, "stale page cannot append after refresh")
    expect(maxActive == 1 && !inbox.loading, "all page/unread traffic remains serial")
    pageTwo = CompletableDeferred()
    inbox.loadMore(); settle()
    val allRead = async(start = CoroutineStart.UNDISPATCHED) { inbox.markAllRead() }
    expect(!inbox.markAllRead(), "second confirmed read-all cannot double-send")
    pageTwo.complete(rawPage(20, 6)); settle()
    expect(allRead.await() && writes == 1 && inbox.unreadCount == 0, "read-all verified by unread readback plus reload")
    expect(calls.takeLast(3) == listOf("msg_read_all:", "msg_unread:", "msg_list:1"), "write then unread then reload, exactly once")
    expect(inbox.rows.size == 2 && inbox.rows.none { it.vehicleMessageUnread() }, "reload replaces stale evidence")

    suspend fun readbackCase(writeOk: Boolean, unread: Int?): Pair<Boolean, CouiMessageReadAllResult> {
        val probe = CouiMessageInboxController(this@runBlocking, captured, { identity }, { id, _, _ ->
            when(id) { "msg_read_all" -> CouiReply(ok = writeOk); "msg_unread" -> count(unread); else -> rawPage(0, 1) }
        }, { emptySet() }, {}, count(8))
        val ok = probe.markAllRead()
        return ok to probe.readAllResult
    }
    expect(readbackCase(false, 0) == (false to CouiMessageReadAllResult.FAILED), "explicit failure is not success")
    expect(readbackCase(true, null) == (false to CouiMessageReadAllResult.UNCONFIRMED), "missing unread readback is unknown")
    expect(readbackCase(true, 6) == (false to CouiMessageReadAllResult.UNCONFIRMED), "remaining server unread is unknown, never local fake zero")
    val late = CompletableDeferred<CouiReply>()
    val identityProbe = CouiMessageInboxController(this, captured, { identity }, { _, _, _ -> late.await() }, { emptySet() }, {})
    identityProbe.refresh(); settle()
    identity = listOf("other-account", "other-user", "other-token", 2L, false)
    identity = captured.toMutableList().apply { this[3] = 3L }
    late.complete(rawPage(70, 20)); settle()
    expect(identityProbe.rows.isEmpty() && !identityProbe.available, "A-B-A epochs discard old-account completion")
    inbox.dispose()
    expect(!inbox.available, "disposed controller cannot accept returning identity")
    println("PASS production message inbox: raw evidence, flags, 26-row ledger, serial paging, dedup, terminal metadata, failure retry, repeated-page stop, refresh/read-all generations, A-B-A, guarded readback failure/unknown")
}
