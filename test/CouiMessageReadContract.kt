package io.github.lswlc33.zeehowebnext

import android.content.Context
import androidx.compose.runtime.ComposeProbe
import androidx.compose.ui.platform.LocalContext
import org.json.JSONArray
import org.json.JSONObject

private fun fixtureState() = CouiState(
    accounts = listOf(CouiAccount("fixture-account", "fixture-token", "fixture-user")),
    currentAccountId = "fixture-account", accountEpoch = 7,
    vehicles = listOf(CouiVehicle("fixture-vin", "fixture-car", "fixture-account")),
    selectedVin = "fixture-vin", vehicleEpoch = 11,
)
private fun message(id: String, unread: Boolean = true) = JSONObject().put("id", id).put("unread", unread)
private fun loaded(vararg ids: String) = CouiReply(ok = true,
    data = JSONObject().put("list", JSONArray().also { list -> ids.forEach { list.put(message(it)) } }))
private fun frame(state: CouiState): Pair<Set<String>, (String) -> Unit> {
    ComposeProbe.begin()
    return rememberCouiMessageReads(state)
}
fun main() {
    val state = fixtureState()
    val identity = state.messageReadIdentity()
    val records = linkedSetOf<String>()
    val mark: (String) -> Unit = { records += it }
    val session = CouiMessageReadSession(identity)
    session.markAll(identity, mark)
    check(records.isEmpty()) { "Opening without a successful load must not mark cached records" }
    check(!session.accept(loaded("failed-only").copy(ok = false), identity))
    check(!session.accept(CouiReply(ok = true, data = JSONObject()), identity))
    check(!session.accept(CouiReply(ok = true, data = JSONArray()), identity))
    session.markAll(identity, mark)
    check(records.isEmpty())
    check(session.accept(loaded("m-1", "m-2", "m-1", "", "x".repeat(257)), identity))
    session.markOne("not-loaded", identity, mark)
    check(records.isEmpty())
    session.markOne("m-1", identity, mark)
    check(records == setOf("m-1"))
    session.markAll(identity, mark)
    check(records == setOf("m-1", "m-2"))
    check(session.accept(loaded("m-3"), identity))
    check(!session.accept(loaded("refresh-failed").copy(ok = false), identity))
    session.close(identity, mark)
    check(records == setOf("m-1", "m-2", "m-3")) { "Close marks the union of successfully loaded records only" }
    val calls = mutableListOf<String>()
    session.close(identity) { calls += it }
    session.markAll(identity) { calls += it }
    check(!session.accept(loaded("late"), identity))
    check(calls.isEmpty()) { "Dismiss + disposal is idempotent and late loads are rejected" }
    // Synthetic identities cover account, token/user, owner, VIN, switch-away/back epochs and demo.
    val changes = listOf(
        state.copy(currentAccountId = "other"), state.copy(accountEpoch = 8),
        state.copy(accounts = listOf(state.account!!.copy(token = "rotated"))),
        state.copy(accounts = listOf(state.account!!.copy(userid = "other-user"))),
        state.copy(selectedVin = "other-vin"), state.copy(vehicleEpoch = 12),
        state.copy(vehicles = listOf(state.vehicle!!.copy(ownerAccountId = "other-owner"))),
        state.copy(demo = true),
    )
    for (changed in changes) {
        val old = CouiMessageReadSession(identity)
        check(old.accept(loaded("owned"), identity))
        check(!old.accept(loaded("stale"), changed.messageReadIdentity()))
        old.markOne("owned", changed.messageReadIdentity()) { error("stale single read") }
        old.markAll(changed.messageReadIdentity()) { error("stale all read") }
        old.close(changed.messageReadIdentity()) { error("stale close") }
        check(!old.accept(loaded("reopened"), identity))
    }
    for (exit in listOf("back", "mask", "gesture", "close", "parent-hide", "dispose")) {
        val sheet = MessageSheetCallbackProbe(state)
        sheet.session.accept(loaded(exit), identity)
        if (exit in listOf("parent-hide", "dispose")) sheet.dispose() else sheet.dismiss()
        sheet.dispose()
        check(sheet.marked == setOf(exit))
        check(sheet.dismissals == if (exit in listOf("parent-hide", "dispose")) 0 else 1)
    }
    val detail = MessageSheetCallbackProbe(state)
    detail.session.accept(loaded("detail-only"), identity)
    detail.detailShown = true
    detail.dismiss()
    check(!detail.detailShown && detail.marked.isEmpty() && detail.dismissals == 0 && !detail.session.closed)
    detail.dismiss()
    check(detail.marked == setOf("detail-only") && detail.dismissals == 1)
    val staleCallback = MessageSheetCallbackProbe(state)
    staleCallback.session.accept(loaded("old-account-row"), identity)
    staleCallback.repository.state.value = changes.first()
    staleCallback.dismiss()
    staleCallback.dispose()
    check(staleCallback.marked.isEmpty() && staleCallback.dismissals == 0)
    val duplicate = MessageSheetCallbackProbe(state)
    duplicate.session.accept(loaded("once"), identity)
    duplicate.dismiss()
    duplicate.dismiss()
    duplicate.dispose()
    check(duplicate.marked == setOf("once") && duplicate.dismissals == 1)
    val prefs = Context.MemoryPreferences()
    LocalContext.current = Context(prefs)
    val (_, persistentMark) = frame(state)
    val persistent = CouiMessageReadSession(identity)
    persistent.accept(loaded("persist-1", "persist-2"), identity)
    persistent.markAll(identity, persistentMark)
    check(prefs.getStringSet("fixture-user", emptySet()) == setOf("persist-1", "persist-2"))
    ComposeProbe.clear() // Fresh composition reads the existing persistent key; no migration/reset.
    check(frame(state).first == setOf("persist-1", "persist-2"))
    val other = state.copy(accounts = listOf(CouiAccount("other", "other-token", "other-user")), currentAccountId = "other", accountEpoch = 8)
    check(frame(other).first.isEmpty())
    val stale = CouiMessageReadSession(identity)
    stale.accept(loaded("should-not-persist"), identity)
    stale.close(other.messageReadIdentity(), frame(other).second)
    check(prefs.getStringSet("other-user", emptySet()).isEmpty())
    check("should-not-persist" !in prefs.getStringSet("fixture-user", emptySet()))
    check(vehicleUnreadCount(10, listOf(message("persist-1"), message("persist-2")), setOf("persist-1", "persist-2")) == 8)
    check(vehicleUnreadCount(-1, listOf(message("persist-1"), message("unloaded")), setOf("persist-1")) == 1)
    check(vehicleUnreadCount(1, listOf(message("same"), message("same")), setOf("same")) == 0)
    val empty = CouiMessageReadSession(identity)
    check(empty.accept(loaded(), identity))
    empty.close(identity) { error("empty success cannot invent IDs") }
    println("PASS message read sessions: loaded-only, failures, refresh union, six exits, idempotence, eight identity guards, persistence and badge counts")
}
