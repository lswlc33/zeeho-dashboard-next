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
    fun socialState(kind: String, data: String, page: Int = 1) =
        frame.copy(responses = mapOf(profileSocialResponseKey(frame, kind, page) to reply(data)))
    verify(!profileSocialFromResponses(AppState(), "signin").hasAccount, "fresh install stays signed out")
    verify(profileSocialFromResponses(frame, "signin").month == null, "missing month stays unknown")
    verify(profileSocialFromResponses(frame, "signin").signCount == "—", "missing count is not zero")
    for (kind in listOf("signin", "green", "posts", "likes", "fans", "follows")) {
        verify(isProfileSocialKind(kind), "supported local stat")
        verify(!profileSocialFromResponses(frame, kind).available, "no fabricated detail")
    }
    verify(!isProfileSocialKind("unknown"), "unknown is not an invented social group")
    verify(profileSocialFromResponses(socialState("fans", "true"), "fans").feedState == ProfileSocialFeedState.Error,
        "successful scalar cannot masquerade as a feed")
    verify(profileSocialFromResponses(frame, "posts").feedState == ProfileSocialFeedState.Unknown,
        "missing page is unknown, not an empty list")
    verify(profileSocialFromResponses(frame, "posts", loading = true).feedState == ProfileSocialFeedState.Loading,
        "initial request reports loading")
    verify(profileSocialFromResponses(frame, "posts", requestFailed = true).feedState == ProfileSocialFeedState.Error,
        "transport failure is distinct from unknown")
    verify(profileSocialFromResponses(socialState("fans", "[]"), "fans").feedState == ProfileSocialFeedState.Empty,
        "only a successful explicit empty list reports no data")
    verify(profileSocialFromResponses(socialState("fans", "[]", 1).copy(responses = mapOf(
        profileSocialResponseKey(frame, "fans", 1) to AppReply(ok = false, auth = true))), "fans").feedState ==
        ProfileSocialFeedState.AuthenticationRequired, "authentication failure is distinct from an empty list")
    verify(!profileSocialFromResponses(state("signin_info" to reply("{}"), "signin_count" to reply("{}")), "signin").available, "missing sign fields are explicitly unavailable")
    val signin = """{"integral":7,"beforeSignDetailVos":[{"createDate":"2026-11-30","signStatue":3,"integralScore":99}],"nowSignDetailVos":[{"createDate":"2026-12-01","signStatue":0,"integralScore":2},{"createDate":"2026-12-02","signStatue":1,"integralScore":3},{"createDate":"2026-12-03","signStatue":2,"integralScore":-4},{"createDate":"2026-12-04","signStatue":3},{"createDate":"2026-12-05","signStatue":4},{"createDate":"2026-12-06","signStatue":6,"integralScore":4},{"createDate":"2026-12-07","signStatue":"3","integralScore":"40"}],"afterSignDetailVos":[{"createDate":"2027-01-01"},{"signStatue":3}]}"""
    val signed = profileSocialFromResponses(state("signin_info" to reply(signin), "signin_count" to reply("""{"signCount":8}""")), "signin")
    verify(signed.available && signed.signCount == "8" && signed.signScore == "7", "successful sign fields")
    verify(signed.month == ProfileSigninMonth(4, 2, 1, 1, 9), "only current month numeric statuses and positive points")
    verify(signed.days.map { it.day } == listOf("30", "01", "02", "03", "04", "05", "06", "07", "01"), "calendar keeps previous/current/next order")
    verify(signed.days[7].status == null, "string status remains unknown")
    val weeks = signinWeeks(signed.days, "2026-12-08")
    val week = weeks.first()
    verify(weeks.size == 5 && week.first().date == "2026-11-30" && week[0].state == SigninState.Outside, "Monday alignment")
    verify(!week[1].joinsStart && week[1].joinsEnd && week[2].joinsStart && !week[2].joinsEnd, "gift connects until gap")
    verify(week[3].state == SigninState.Missed && week[5].state == SigninState.Supplement, "missed and makeup stay distinct")
    verify(!week[4].joinsStart && !week[4].joinsEnd && week[6].state.signed, "isolated sign and status 6")
    verify(weeks[1][1].state == SigninState.Unknown && weeks[1][2].state == SigninState.Future, "missing vs future")
    val filled = signinWeeks(signed.days.map { it.copy(status = 3) }, "2026-12-07")
    verify(filled[0][5].joinsStart && filled[0][5].joinsEnd && !filled[0][6].joinsEnd && !filled[1][0].joinsStart,
        "filled gaps reconnect without crossing week boundaries")
    val leap = signinWeeks(listOf(ProfileSigninDay("29", "2024-02-29", 3, true)), "2024-02-29")
    verify(leap.last()[3].date == "2024-02-29" && leap.last()[3].state.signed, "leap day")
    verify(signinWeeks(listOf(ProfileSigninDay("01", "2026-08-01", 3, true)), "2026-08-01").size == 6, "six rows")
    verify(signinWeeks(signed.days.filterNot { it.currentMonth }, "2026-12-01").isEmpty(), "no inferred month")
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
    for (kind in listOf("posts", "fans", "follows")) {
        val items = profileSocialFromResponses(socialState(kind, """[{"id":"1","nickName":"record"}]"""), kind)
        verify(items.feedState == ProfileSocialFeedState.Content && items.rows.size == 1, "successful current-epoch feed")
        val failed = frame.copy(responses = mapOf(profileSocialResponseKey(frame, kind, 1) to reply("[]", false)))
        verify(profileSocialFromResponses(failed, kind).feedState == ProfileSocialFeedState.Error, "failed feed is not empty")
        val auth = frame.copy(responses = mapOf(profileSocialResponseKey(frame, kind, 1) to reply("[]", auth = true)))
        verify(profileSocialFromResponses(auth, kind).feedState == ProfileSocialFeedState.AuthenticationRequired, "auth feed is not empty")
        val otherEpoch = frame.copy(accountEpoch = frame.accountEpoch + 1)
        verify(profileSocialFromResponses(otherEpoch.copy(responses = items.let {
            mapOf(profileSocialResponseKey(frame, kind, 1) to reply("""[{"id":"1"}]"""))
        }), kind).feedState == ProfileSocialFeedState.Unknown, "old epoch response is never borrowed")
    }
    val personRows = frame.copy(responses = mapOf(profileSocialResponseKey(frame, "fans", 1) to
        reply("""{"data":[{"userId":"synthetic-person","nickName":"Follower"}]}""")))
    verify(profileSocialFromResponses(personRows, "fans").rows.single().text("nickName") == "Follower",
        "row identity belongs to another person and is not mistaken for response owner")
    val foreignOwner = socialState("fans", """{"uid":"foreign-user","data":[]}""")
    verify(profileSocialFromResponses(foreignOwner, "fans").feedState == ProfileSocialFeedState.Error,
        "mismatched response identity is rejected")
    for (key in listOf("list", "rows", "records", "data", "tzList")) {
        val objectRows = JsonObject(mapOf(key to json("""[{"id":"1"},null,2]""")))
        verify(profileSocialRows("fans", objectRows).size == 1, "supported list wrapper")
    }
    verify(profileSocialRows("likes", json("""{"ps0004_02_002_VO":{"tzList":[{"id":"2"}]}}""")).size == 1, "fixed likes wrapper")
    verify(profileSocialRows("fans", json("""{"arbitrary":{"list":[{"id":"1"}]}}""")).isEmpty(), "no arbitrary recursive rows")
    val firstPosts = JsonArray((1..20).map { index -> buildJsonObject {
        put("postId", "p$index")
        put("createDate", if (index == 20) "cursor-20" else "cursor-$index")
    } }).toString()
    val nextPosts = """[{"postId":"p20"},{"postId":"p21"}]"""
    val paged = frame.copy(responses = mapOf(
        profileSocialResponseKey(frame, "posts", 1) to reply(firstPosts),
        profileSocialResponseKey(frame, "posts", 2) to reply(nextPosts),
    ))
    val pages = profileSocialFromResponses(paged, "posts")
    verify(pages.rows.size == 21 && pages.rows.last().text("postId") == "p21", "cursor pages append real posts and deduplicate")
    verify(!pages.canLoadMore, "short final post page ends pagination")
    verify(profileSocialFromResponses(frame.copy(responses = mapOf(
        profileSocialResponseKey(frame, "posts", 2) to reply("""[{"postId":"orphan"}]""")
    )), "posts").feedState == ProfileSocialFeedState.Unknown, "orphan extra page cannot populate a feed")
    val firstFans = JsonArray((1..20).map { buildJsonObject { put("id", "f$it") } }).toString()
    val fans = profileSocialFromResponses(socialState("fans", firstFans), "fans")
    verify(fans.canLoadMore && fans.nextPage == 2, "full people page exposes the next page")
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
