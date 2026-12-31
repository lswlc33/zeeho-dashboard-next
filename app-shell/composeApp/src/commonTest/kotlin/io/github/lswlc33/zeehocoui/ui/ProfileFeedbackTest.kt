package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.profile.*
import kotlinx.serialization.json.*
import kotlin.test.*

class ProfileFeedbackTest {
    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject
    private fun reply(json: String) = AppReply(ok = true, data = obj(json))
    private val account = AppAccount("fixture", "synthetic-only", "user")
    private val base = AppState(accounts = listOf(account), currentAccountId = account.id, selectedVin = "vin")

    @Test fun profileAnalysisDoesNotBorrowHomeOrAnotherMonth() {
        val state = base.copy(responses = mapOf("ride_home" to reply("""{"rideMileage":99}"""),
            "analyse" to reply("""{"rideMileage":88}"""), "profile:analyse:2026-10" to reply("""{"rideMileage":77}""")))
        assertEquals("—", profileModelFromResponses(state, "Account", localDate = "2026-11-01").ride.mileage)
        val current = state.copy(responses = state.responses + ("profile:analyse:2026-11" to reply("""{"rideMileage":0}""")))
        assertEquals("0", profileModelFromResponses(current, "Account", localDate = "2026-11-01").ride.mileage)
    }
    @Test fun failedNamespacedProfileDoesNotExposeOlderSuccess() {
        val state = base.copy(responses = mapOf("user_info" to reply("""{"uid":"user","avatar":"https://old.example/a"}"""),
            "profile:user_info" to AppReply(auth = true)))
        assertEquals("", profileModelFromResponses(state, "Account").user?.avatarUrl)
    }
    @Test fun serviceDaysUseValidDatesOnly() {
        assertEquals(1, profileServiceDays("2028-03-01", "2028-02-29"))
        assertEquals(-1, profileServiceDays("2026-12-08", "2026-12-09"))
        assertNull(profileServiceDays("2026-02-29", "2026-02-28"))
        assertNull(profileServiceDays("2027-01-01", ""))
        val state = base.copy(responses = mapOf("profile:service_recharge" to reply("""{"serviceRechargeVehicleList":[{"vinNo":"other","lastUseDate":9},{"vinNo":"vin","rechargeEndDate":"2026-12-10"}]}""")))
        assertEquals(1, profileModelFromResponses(state, "Account", localDate = "2026-12-09").user?.serviceDaysLeft)
    }
    @Test fun taskPointsAndNativeGroupingUseRealKeys() {
        val snapshot = profileTaskSnapshot(obj("""{"tasks":{"ok":true,"data":{"integralTotal":0,"ps0003_01_002_VOList":[{"code":"1012"},{"code":"1023","completeFlag":1,"integralNumber":2,"remarks":"public"},{"code":"1026","completeFlag":0},{"code":"1020","completeFlag":1},{"code":"1021","completeFlag":"0"}]}},"integral":{"ok":true,"data":{"integralTotal":99}}}"""))
        assertEquals("0", snapshot.points)
        assertEquals(listOf(listOf("1023"), listOf("1026"), listOf("1020"), listOf("1021")), snapshot.groups.map { group -> group.map { it.code } })
        assertEquals("public", snapshot.groups.first().first().remarks)
    }
    @Test fun taskAuthAndMalformedCountsStayUnknown() {
        val snapshot = profileTaskSnapshot(obj("""{"count":{"ok":true,"auth":true,"data":{"count":30,"signStatus":1}},"tasks":{"ok":false,"data":{"integralTotal":8}},"integral":{"ok":true,"data":{"availableIntegralTotal":7}}}"""))
        assertEquals(ProfileBlindState.Unknown, snapshot.blind)
        assertNull(snapshot.days)
        assertEquals("7", snapshot.points)
        assertNull(profileTaskSnapshot(obj("""{"count":{"ok":true,"data":{"count":-1,"signStatus":true}}}""")).signStatus)
    }
    @Test fun taskAcceptsSignCountAliasAndKeepsZero() {
        assertEquals(8, profileTaskSnapshot(obj("""{"count":{"ok":true,"data":{"signCount":"8"}}}""")).days)
        assertEquals(0, profileTaskSnapshot(obj("""{"count":{"ok":true,"data":{"count":0,"signCount":9}}}""")).days)
    }
    @Test fun blindBoxCandidatesDoNotRunActions() {
        fun count(days: Int, status: Int, claimed: Boolean = false) = profileTaskSnapshot(obj("""{"claimed":$claimed,"count":{"ok":true,"data":{"count":$days,"signStatus":$status}}}"""))
        assertEquals(ProfileBlindState.Ready, count(30, 1).blind)
        assertEquals(ProfileBlindState.Claimed, count(30, 1, true).blind)
        assertEquals(ProfileBlindState.Waiting, count(30, 0).blind)
        assertEquals(1, count(29, 1).remaining)
    }
}
