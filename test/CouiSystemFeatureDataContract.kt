package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.serialization.json.*

private fun reply(value: String, ok: Boolean = true) = AppReply(ok = ok, data = Json.parseToJsonElement(value))
private fun state(vararg responses: Pair<String, AppReply>) = AppState(
    accounts = listOf(AppAccount("a", "fixture-token", "fixture-user")), currentAccountId = "a",
    selectedVin = "selected", selectedVehicleAccountId = "a",
    vehicles = listOf(AppVehicle("selected", "Selected vehicle", "a")), responses = mapOf(*responses),
)

fun main() {
    check(androidSystemMessages(AppState()).let { !it.loaded && it.unreadCount == null && it.rows.isEmpty() })
    check(androidSystemMessages(state("msg_list" to reply("{}"))).loaded.not())
    check(androidSystemMessages(state("msg_list" to reply("""{"list":[]}"""))).let { it.loaded && it.rows.isEmpty() && it.unreadCount == null })
    check(androidSystemMessages(state("msg_list" to reply("""{"list":[]}""", false))).loaded.not())
    val native = androidSystemMessages(state("msg_list" to reply("""{"noRead":2,"messageVOList":[{"messageId":"m1","content":"Native title","messageTimeStr":"Original time","unread":0,"extra":"{\"detail\":\"Native body\",\"imageUrl\":\"https://example.invalid/image\"}"},{"id":"m2","content":"Read message","unread":1}]}""")))
    check(native.loaded && native.unreadCount == 2 && native.rows.size == 2)
    check(native.rows[0].let { it.id == "m1" && it.title == "Native title" && it.time == "Original time" && it.body == "Native body" && it.unread && it.imageUrl == "https://example.invalid/image" })
    check(!native.rows[1].unread)
    val notifications = state("msg_list" to reply("""{"messageVOList":[
        {"content":"Only body","extra":"broken JSON"},
        {"title":"Subject","content":"Long text"},
        {"content":"Summary","extra":{"description":"Full content"}},
        {"content":"Preview","msgContent":"Full message"}
    ]}"""))
    for (kind in listOf(1, 2, 4)) {
        val rows = androidSystemMessages(notifications, kind).rows
        check(rows.first().id.isEmpty() && rows.first().body == "Only body")
        check(rows[1].title == "Subject" && rows[1].body == "Long text")
        check(rows[2].title == "Summary" && rows[2].body == "Full content")
        check(rows[3].body == "Full message")
    }
    val alerts = androidSystemMessages(notifications, 3).rows
    check(alerts[0].title == "Only body" && alerts[0].body.isEmpty())
    check(alerts[1].body == "Long text")
    val nested = state("msg_list" to reply("""{"list":[{"title":"Order","extra":{"content":"Payment complete"}}]}"""))
    check(androidSystemMessages(nested, 4).rows.single().body == "Payment complete")
    val visibleImage = state("msg_list" to reply("""{"list":[{"id":"image","thumb":"https://example.invalid/image"}]}""")).copy(mapVisible = true)
    check(androidSystemMessages(visibleImage).rows.single().imageUrl == "https://example.invalid/image")
    check(androidSystemMessages(visibleImage.copy(mapVisible = false)).rows.single().imageUrl == "https://example.invalid/image")
    val normalized = androidSystemMessages(state("msg_list" to reply("""{"list":[{"title":"Title","content":"Title","unread":true,"thumb":"http://insecure.invalid"},{"msgTitle":"Fallback","createDate":"Raw date","body":"Text","unread":false}]}"""), "msg_unread" to reply("""{"noRead":0}""")))
    check(normalized.unreadCount == 0 && normalized.rows[0].unread && normalized.rows[0].body.isEmpty() && normalized.rows[0].imageUrl == null)
    check(normalized.rows[1].let { it.title == "Fallback" && it.time == "Raw date" && it.body == "Text" && !it.unread })
    check(androidSystemMessages(state("msg_unread" to reply("""{"noRead":-1}"""))).unreadCount == null)
    check(androidSystemService(AppState()) == null)
    val serviceReply = reply("""{"serviceRechargeVehicleList":[{"vinNo":"first","vehicleName":"First","lastUseDate":0,"serviceRechargeStatus":"active-looking-raw"},{"vinNo":"selected","vehicleName":"","rechargeEndDate":"Original expiry","lastUseDate":7,"activationDate":"Original activation","serviceRechargeStatus":0}]}""")
    val selected = androidSystemService(state("service_recharge" to serviceReply))!!
    check(selected.let { it.vehicle == "Selected vehicle" && it.daysLeft == "7" && it.endDate == "Original expiry" && it.activateDate == "Original activation" && it.rawStatus == "0" })
    val first = androidSystemService(state("service_recharge" to serviceReply).copy(selectedVin = "missing"))!!
    check(first.vehicle == "First" && first.daysLeft == "0" && first.rawStatus == "active-looking-raw")
    check(androidSystemService(state("service_recharge" to serviceReply.copy(ok = false))) == null)
    check(androidSystemService(state("service_recharge" to reply("""{"serviceRechargeVehicleList":[]}"""))) == null)
    check(androidSystemService(state("service_recharge" to serviceReply).copy(currentAccountId = "missing")) == null)
    println("PASS shared system feature mapping: native/normalized inbox, unread unknown/zero, HTTPS-only image metadata independent of Home visibility, failed/no-account data, service selected-VIN/first fallback and raw status")
}
