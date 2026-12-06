package io.github.lswlc33.zeehocoui.profile

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.serialization.json.*

private var checks = 0
private fun verify(value: Boolean, label: String) { checks++; check(value) { label } }
private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

fun main() {
    val account = AppAccount("synthetic-account", "", "synthetic-user")
    val vehicle = AppVehicle("synthetic-vin", "", account.id)
    val frame = AppState(accounts = listOf(account), currentAccountId = account.id,
        vehicles = listOf(vehicle), selectedVin = vehicle.vin, selectedVehicleAccountId = account.id)
    fun reply(data: String, ok: Boolean = true, auth: Boolean = false) = AppReply(ok = ok, auth = auth, data = json(data))
    fun state(vararg values: Pair<String, AppReply>) = frame.copy(responses = mapOf(*values))
    verify(!profileSocialFromResponses(AppState(), "signin").hasAccount, "fresh install stays signed out")
    verify(profileSocialFromResponses(frame, "signin").month == null, "missing month stays unknown")
    verify(profileSocialFromResponses(frame, "signin").signCount == "—", "missing count is not zero")
    for (kind in listOf("signin", "green", "posts", "likes", "fans", "follows")) {
        verify(isProfileSocialKind(kind), "supported local stat")
        verify(!profileSocialFromResponses(frame, kind).available, "no fabricated detail")
    }
    verify(!isProfileSocialKind("unknown"), "unknown is not an invented social group")
    verify(!profileSocialFromResponses(state("mine_fans" to reply("true")), "fans").available, "successful scalar cannot masquerade as feed")
    verify(!profileSocialFromResponses(state("signin_info" to reply("{}"), "signin_count" to reply("{}")), "signin").available, "missing sign fields are explicitly unavailable")
    val signin = """{"integral":7,"beforeSignDetailVos":[{"createDate":"2026-11-30","signStatue":3,"integralScore":99}],"nowSignDetailVos":[{"createDate":"2026-12-01","signStatue":0,"integralScore":2},{"createDate":"2026-12-02","signStatue":1,"integralScore":3},{"createDate":"2026-12-03","signStatue":2,"integralScore":-4},{"createDate":"2026-12-04","signStatue":3},{"createDate":"2026-12-05","signStatue":4},{"createDate":"2026-12-06","signStatue":6,"integralScore":4},{"createDate":"2026-12-07","signStatue":"3","integralScore":"40"}],"afterSignDetailVos":[{"createDate":"2027-01-01"},{"signStatue":3}]}"""
    val signed = profileSocialFromResponses(state("signin_info" to reply(signin), "signin_count" to reply("""{"signCount":8}""")), "signin")
    verify(signed.available && signed.signCount == "8" && signed.signScore == "7", "successful sign fields")
    verify(signed.month == ProfileSigninMonth(4, 2, 1, 1, 9), "only current month numeric statuses and positive points")
    verify(signed.days.map { it.day } == listOf("30", "01", "02", "03", "04", "05", "06", "07", "01"), "calendar keeps previous/current/next order")
    verify(signed.days[7].status == null, "string status remains unknown")
    val emptyMonth = profileSocialFromResponses(state("signin_info" to reply("""{"nowSignDetailVos":[]}""")), "signin")
    verify(emptyMonth.month == ProfileSigninMonth(0, 0, 0, 0, 0), "explicit empty month is zero records")
    verify(profileSocialFromResponses(state("signin_info" to reply(signin, false)), "signin").days.isEmpty(), "failed signin ignored")
    verify(profileSocialFromResponses(state("signin_info" to reply(signin, auth = true)), "signin").month == null, "auth response ignored")
    val wrapped = profileSocialFromResponses(state("signin_info" to reply("""{"data":{"integral":5,"nowSignDetailVos":[]}}""")), "signin")
    verify(wrapped.signScore == "5", "Android data object wrapper supported")
    val foreign = profileSocialFromResponses(state("signin_info" to reply("""{"uid":"foreign-user","integral":99}""")), "signin")
    verify(foreign.signScore == "—", "explicit other-account response rejected")
    verify(profileSocialFromResponses(state("vehicle_home" to reply("""{"greenContribution":0}""")), "green").green == "0", "real zero retained")
    verify(profileSocialFromResponses(state("vehicle_home" to reply("""{"green":17.4}""")), "green").green == "17.4", "green source alias")
    verify(profileSocialFromResponses(state("vehicle_home" to reply("""{"vin":"other-vin","green":9}""")), "green").green == "—", "other vehicle rejected")
    verify(profileSocialFromResponses(state("vehicle_home" to reply("""{"green":9}""")).copy(vehicles = emptyList()), "green").green == "—", "no selected vehicle cannot borrow green")
    for ((kind, key) in listOf("posts" to "mine_article", "fans" to "mine_fans", "follows" to "mine_follows")) {
        verify(profileSocialFromResponses(state(key to reply("""[{"id":"1","nickName":"saved"}]""")), kind).rows.size == 1, "successful cached feed")
        verify(profileSocialFromResponses(state(key to reply("""[{"id":"1"}]""", false)), kind).rows.isEmpty(), "failed feed discarded")
        verify(profileSocialFromResponses(state(key to reply("""[{"id":"1"}]""", auth = true)), kind).rows.isEmpty(), "auth feed discarded")
    }
    for (key in listOf("list", "rows", "records", "data", "tzList")) {
        val objectRows = JsonObject(mapOf(key to json("""[{"id":"1"},null,2]""")))
        verify(profileSocialRows("fans", objectRows).size == 1, "supported list wrapper")
    }
    verify(profileSocialRows("likes", json("""{"ps0004_02_002_VO":{"tzList":[{"id":"2"}]}}""")).size == 1, "fixed likes wrapper")
    verify(profileSocialRows("fans", json("""{"arbitrary":{"list":[{"id":"1"}]}}""")).isEmpty(), "no arbitrary recursive rows")
    val pages = profileSocialFromResponses(state("mine_article" to reply("""[{"postId":"p1"},{"postId":"p2"}]"""),
        "mine_article_more" to reply("""[{"postId":"p2"},{"postId":"p3"}]""")), "posts")
    verify(pages.rows.map { it.text("postId") } == listOf("p1", "p2", "p3"), "cached extra page deduplicated in order")
    verify(profileSocialFromResponses(state("mine_article_more" to reply("""[{"postId":"p1"}]""")), "posts").rows.isEmpty(), "orphan extra page ignored")
    val post = buildJsonObject {
        put("pictureUrls", """[{"url":"https://invalid.example/a","show":false},{"url":"https://invalid.example/b"},{"url":"javascript:bad"}]""")
        put("content", "Hi &&topic&&there")
        put("isFollow", true)
        put("mutual", 0)
    }
    verify(profileSocialPictures(post) == listOf("https://invalid.example/b"), "hidden and non-http pictures omitted")
    verify(profileSocialPostText(post) == "Hi there", "Android server marker stripping")
    verify(profileSocialFlag(post, "isFollow") && !profileSocialFlag(post, "mutual"), "evidence-only relationship flags")
    verify(profileSocialPictures(json("""{"bpictures":[{"url":"http://invalid.example/a","show":0}],"coverPictureUrl":"https://invalid.example/cover"}""") as JsonObject) == listOf("https://invalid.example/cover"), "cover fallback")
    println("PASS shared profile social production projection: " + checks + " checks")
}
