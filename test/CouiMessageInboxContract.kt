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

private fun checkBatteryAlerts() {
    val vin = "synthetic-vin"
    val removedAt = 1_790_000_000_000L
    val now = removedAt + 60_000L
    val message = JSONObject().put("content", "电池已断开")
        .put("extra", JSONObject().put("carInfo", JSONObject().put("vinNo", vin).toString())
            .put("eventTime", removedAt / 1000).toString())
    val oldMessage = JSONObject().put("vinNo", vin).put("content", "电池已拔出").put("messageTime", removedAt - 1000)
    val futureMessage = JSONObject().put("vinNo", vin).put("content", "电池已取出").put("messageTime", now + 1000)
    val otherMessage = JSONObject().put("vinNo", "other-vin").put("content", "电池已移除").put("messageTime", removedAt)
    val invalidMessage = JSONObject().put("vinNo", vin).put("content", "电池已拔出").put("messageTime", "2026-02-30 08:00:00+08:00")
    val data = JSONObject().put("messageVOList", JSONArray().put(message).put(oldMessage)
        .put(futureMessage).put(otherMessage).put(invalidMessage))
    val reply = CouiReply(ok = true, data = data)
    val removals = CouiVehicleAlerts.fromMessages(reply, setOf(vin), now)
    expect(removals == mapOf(vin to removedAt), "use latest valid removal from the matched VIN")
    expect(CouiVehicleAlerts.fromMessages(reply.copy(ok = false), setOf(vin), now).isEmpty(), "ignore failed polls")
    val home = JSONObject().put("vinNo", vin)
    var alert = CouiBatteryAlert(removedAt = checkNotNull(removals[vin]))
    fun active(): Boolean {
        val at = CouiVehicleAlerts.latestBatteryReport(home, vin, now)
        if (at != null) alert = alert.copy(reportedAt = maxOf(alert.reportedAt, at))
        return alert.isRemoved
    }
    fun report(time: Any, soc: Any = 42, id: String = "BMSSOC") {
        home.put("iotProperties", JSONArray().put(JSONObject().put("identify", id).put("value", soc).put("time", time)))
    }
    expect(active(), "a removal persists without newer evidence")
    report(removedAt)
    expect(active(), "a simultaneous SOC cannot clear a removal")
    report(now + 1000)
    expect(active(), "a future SOC cannot clear a removal")
    report(now, "—")
    expect(active(), "an invalid SOC cannot clear a removal")
    report(now, id = "SPEED")
    expect(active(), "unrelated telemetry cannot clear a removal")
    report(java.time.Instant.ofEpochMilli(now).toString(), 0)
    expect(!active(), "a newer valid SOC clears the removal, including zero percent")
    home.remove("iotProperties")
    expect(!active(), "a partial home refresh must not revive an already cleared removal")
    home.put("vinNo", "other-vin")
    report(now)
    expect(CouiVehicleAlerts.latestBatteryReport(home, vin, now) == null, "ignore SOC from another VIN")
    expect(alert.copy(removedAt = now + 1000).isRemoved, "a subsequent removal can be reported again")
}

fun main() = runBlocking {
    checkBatteryAlerts()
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

    val allLocalReads = (0 until 26).map { "synthetic-$it" }.toSet() + "synthetic-old-server-read"
    expect(confirmedVehicleUnreadCount(26, emptyList(), allLocalReads, false) == null,
        "cold rows do not expose the uncorrected server count or subtract every historical ID")
    expect(confirmedVehicleUnreadCount(26, parsed(rawPage(0, 20)).rows, allLocalReads, false) == null,
        "first page cannot confirm the locally read six still on page two")
    expect(confirmedVehicleUnreadCount(6, parsed(rawPage(0, 1, 1)).rows, allLocalReads, true) == 6,
        "terminal evidence excludes historical or server-read IDs from the deduction")
    expect(confirmedVehicleUnreadCount(-1, emptyList(), emptySet(), true) == null, "missing server count stays unknown")
    expect(messageUnreadTotal(7) == 7, "only vehicle messages contribute to the global badge")
    expect(messageUnreadTotal(null) == null && messageUnreadTotal(-1) == null, "unconfirmed vehicle total stays unknown")
    expect(messageUnreadTotal(Int.MAX_VALUE) == Int.MAX_VALUE, "confirmed vehicle total stays intact")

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
    val coldCalls = mutableListOf<String>()
    val coldSecondPage = CompletableDeferred<CouiReply>()
    var coldMarks = 0
    val coldInbox = CouiMessageInboxController(this, captured, { identity }, { id, values, _ ->
        coldCalls += id + ":" + values["page"].orEmpty()
        when (id) {
            "msg_list" -> if (values["page"] == "2") coldSecondPage.await() else rawPage(0, 20)
            "msg_unread" -> count(26)
            else -> error("cold reconciliation must not write")
        }
    }, { allLocalReads }, { coldMarks++ }, count(26))
    expect(coldInbox.unreadCount == null, "cold controller starts unconfirmed rather than high")
    coldInbox.reconcileUnread(); settle()
    expect(coldInbox.rows.size == 20 && coldInbox.loading && coldInbox.unreadCount == null,
        "automatic read-only reconciliation waits for the second page")
    coldSecondPage.complete(rawPage(20, 6)); settle()
    expect(coldInbox.unreadCount == 0 && !coldInbox.loading && coldMarks == 0,
        "all 26 local reads are reconciled without marking prefetched rows")
    expect(coldCalls == listOf("msg_list:1", "msg_unread:", "msg_list:2"), "cold reconciliation only requests needed pages")
    coldInbox.reconcileUnread(); settle()
    expect(coldCalls.size == 3, "settled count never restarts automatic reconciliation")

    val market = CouiMarketInboxController(loaded = false, unreadCount = 5)
    LocalCouiMarketInbox.current = market
    expect(couiVisibleMessageUnread(CouiState(), coldInbox) == 0, "confirmed vehicle badge remains zero while wallpaper is unloaded")
    market.loaded = true
    expect(couiVisibleMessageUnread(CouiState(), coldInbox) == 0, "wallpaper replies never change the global vehicle badge")
    market.available = false
    expect(couiVisibleMessageUnread(CouiState(), coldInbox) == 0, "wallpaper availability never changes the global badge")
    LocalCouiMarketInbox.current = null

    val historical = CouiMessageInboxController(this, captured, { identity }, { id, _, _ ->
        if (id == "msg_unread") count(6) else rawPage(0, 2, 1, 6)
    }, { allLocalReads }, {}, count(6))
    historical.reconcileUnread(); settle()
    expect(historical.unreadCount == 6, "historical ledger never deducts server-read or absent messages")
    LocalCouiMarketInbox.current = market.apply { available = true; loaded = true; unreadCount = 5 }
    expect(couiVisibleMessageUnread(CouiState(), historical) == 6, "global badge remains vehicle-only when wallpaper replies are unread")
    LocalCouiMarketInbox.current = null

    var failedRequests = 0
    val unknown = CouiMessageInboxController(this, captured, { identity }, { id, _, _ ->
        failedRequests++
        if (id == "msg_unread") count(null) else rawPage(0, 1, noRead = null)
    }, { emptySet() }, {})
    unknown.reconcileUnread(); settle()
    expect(unknown.unreadCount == null && unknown.issue == CouiMessageInboxIssue.LOAD_FAILED, "failed count stays unknown")
    repeat(3) { unknown.reconcileUnread() }; settle()
    expect(failedRequests == 2, "failed count cannot trigger an effect request loop")
    unknown.refresh(); settle()
    expect(failedRequests == 4 && unknown.unreadCount == null, "explicit refresh can retry a failed reconciliation")

    val repeated = CouiMessageInboxController(this, captured, { identity }, { id, _, _ ->
        if (id == "msg_unread") count(26) else rawPage(0, 20)
    }, { allLocalReads }, {}, count(26))
    repeated.reconcileUnread(); settle()
    expect(repeated.issue == CouiMessageInboxIssue.REPEATED_PAGE && repeated.unreadCount == null,
        "a repeated page stops loading but never confirms an incomplete total")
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
    println("PASS production message inbox: raw flags, cold 26-row reconciliation, historical/server-read exclusion, vehicle-only global total, unknown/error/repeated evidence, bounded automatic retry, serial paging, refresh/read-all generations, A-B-A, guarded readback")
}
