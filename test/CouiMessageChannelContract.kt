package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject

private fun expect(value: Boolean, label: String) { check(value) { label } }
private fun count(value: Int?) = CouiReply(ok = true, data = JSONObject().apply { value?.let { put("noRead", it) } })
private fun rawPage(start: Int, count: Int, unread: Any = 0, noRead: Int? = null): CouiReply {
    val rows = JSONArray()
    repeat(count) { rows.put(JSONObject().put("messageId", "synthetic-" + (start + it)).put("content", "Synthetic message").put("unread", unread)) }
    return CouiReply(ok = true, data = JSONObject().put("messageVOList", rows).apply { noRead?.let { put("noRead", it) } })
}
private suspend fun settle() { repeat(40) { yield() } }

fun main() = runBlocking {
    expect(CouiMessageChannel.ordered.map { it.kind } == listOf(3, 1, 2, 4, null), "five channels map to official messageKind 3/1/2/4 and IM")
    expect(CouiMessageChannel.default == CouiMessageChannel.VEHICLE, "vehicle channel is the default")
    expect(CouiMessageChannel.ordered.first() == CouiMessageChannel.VEHICLE, "vehicle channel is first")
    expect(CouiMessageChannel.SYSTEM.kind == 1 && CouiMessageChannel.INTERACT.kind == 2 && CouiMessageChannel.DEAL.kind == 4, "system/interact/deal kinds")
    expect(CouiMessageChannel.CHAT.kind == null && CouiMessageChannel.CHAT.chat && !CouiMessageChannel.CHAT.serverBacked, "chat is not list_v2 backed")
    expect(CouiReply(ok = true, data = 12).allUnreadCount() == 12, "integer allUnRead")
    expect(CouiReply(ok = true, data = JSONObject().put("noRead", 5)).allUnreadCount() == 5, "object allUnRead")
    expect(CouiReply(ok = false, data = 12).allUnreadCount() == null, "failed allUnRead stays unknown")
    expect(CouiReply(ok = true, data = "x").allUnreadCount() == null, "invalid allUnRead stays unknown")

    var identity: List<Any> = listOf("synthetic-account", "synthetic-user", "synthetic-token", 1L, false)
    val captured = identity
    var mode = "normal"
    val calls = mutableListOf<String>()
    var late: CompletableDeferred<CouiReply>? = null
    val request: suspend (String, Map<String, String>, () -> Boolean) -> CouiReply = { id, values, _ ->
        calls += id + ":" + values["messageKind"].orEmpty() + ":" + values["page"].orEmpty() + ":" + values["messageId"].orEmpty()
        when (id) {
            "msg_all_unread" -> CouiReply(ok = true, data = 9)
            "msg_channel_unread" -> count(when (mode) {
                "readall" -> 0
                "deleted" -> 1
                "readone" -> 3
                else -> 4
            })
            "msg_channel_list" -> when (mode) {
                "readall" -> rawPage(0, 1, 1, 0)
                "deleted" -> rawPage(0, 0, 0, 1)
                "readone" -> rawPage(0, 2, 1, 3)
                "late" -> late!!.await()
                else -> rawPage(0, 2, 0, 4)
            }
            "msg_channel_read_all" -> { mode = "readall"; CouiReply(ok = true) }
            "msg_channel_read" -> { mode = "readone"; CouiReply(ok = true) }
            "msg_channel_delete", "msg_channel_del_all" -> { mode = "deleted"; CouiReply(ok = true) }
            else -> count(null)
        }
    }
    val vehicle = CouiMessageInboxController(this, captured, { identity }, request, { emptySet() }, {}, null, CouiMessageChannel.VEHICLE)
    val channels = CouiMessageChannelsController(this, captured, { identity }, request, vehicle, CouiReply(ok = true, data = 9))
    expect(channels.selected == CouiMessageChannel.VEHICLE, "controller opens on vehicle")
    expect(channels.totalUnread == 9, "initial all-channel unread is retained")
    expect(channels.controller(CouiMessageChannel.CHAT) == null, "chat has no fabricated controller")

    channels.select(CouiMessageChannel.SYSTEM)
    val system = checkNotNull(channels.controller(CouiMessageChannel.SYSTEM))
    system.refresh(); settle()
    expect(system.rows.size == 2 && system.unreadCount == 4, "system channel loads list_v2 and unread")
    expect(calls.contains("msg_channel_list:1:1:") && calls.contains("msg_channel_unread:1::"), "system requests carry messageKind=1")

    expect(system.markAllRead() && system.readAllResult == CouiMessageReadAllResult.VERIFIED, "system read-all verifies unread readback and reload")
    expect(system.unreadCount == 0 && system.rows.size == 1, "read-all reload replaces rows")
    expect(calls.contains("msg_channel_read_all:1::"), "read-all carries messageKind=1")

    mode = "normal"; system.refresh(); settle()
    expect(system.deleteOne("synthetic-0") && system.writeResult == CouiMessageWriteResult.VERIFIED, "single delete verifies readback")
    expect(system.rows.isEmpty() && system.unreadCount == 1, "single delete reloads the channel")
    expect(calls.contains("msg_channel_delete:1::synthetic-0"), "delete carries kind and messageId")

    mode = "normal"; system.refresh(); settle()
    expect(system.deleteAll() && system.writeResult == CouiMessageWriteResult.VERIFIED, "clear-all verifies readback")
    expect(calls.contains("msg_channel_del_all:1::"), "clear-all carries messageKind=1")

    mode = "normal"; system.refresh(); settle()
    expect(system.markOneServer("synthetic-1") && system.writeResult == CouiMessageWriteResult.VERIFIED, "single read verifies readback")
    expect(calls.contains("msg_channel_read:1::synthetic-1"), "single read carries kind and messageId")

    channels.refreshTotal(); settle()
    expect(channels.totalUnread == 9 && calls.count { it.startsWith("msg_all_unread") } == 1, "total unread refresh is explicit and bounded")

    mode = "late"; late = CompletableDeferred()
    channels.select(CouiMessageChannel.DEAL)
    val deal = checkNotNull(channels.controller(CouiMessageChannel.DEAL))
    val pending = async { deal.refresh() }
    settle()
    identity = listOf("other-account", "other-user", "other-token", 2L, false)
    late!!.complete(rawPage(0, 1, 0, 2))
    pending.await(); settle()
    expect(deal.rows.isEmpty() && !deal.available, "account switch discards an in-flight channel page")
    expect(channels.controller(CouiMessageChannel.DEAL) === deal, "channel controllers stay per-channel and stable")

    vehicle.dispose(); channels.dispose()
    expect(channels.controller(CouiMessageChannel.SYSTEM) == null || !channels.available, "disposed channels stop being available")
    println("PASS multichannel message center: order/default, official kinds, all-unread, per-channel paging/unread/read-all/read-one/delete/clear, identity invalidation, chat gap")
}
