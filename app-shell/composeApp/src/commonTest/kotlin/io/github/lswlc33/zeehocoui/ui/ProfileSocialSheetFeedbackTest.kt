package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppAccount
import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.profileSocialReplyIsUsable
import io.github.lswlc33.zeehocoui.data.profileSocialResponsesAfterReply
import io.github.lswlc33.zeehocoui.profile.profileModelFromResponses
import io.github.lswlc33.zeehocoui.profile.profileSocialFromResponses
import io.github.lswlc33.zeehocoui.profile.profileSocialRequestAllowed
import io.github.lswlc33.zeehocoui.profile.profileSocialSheetMaxHeight
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import androidx.compose.ui.unit.dp

class ProfileSocialSheetFeedbackTest {
    private val account = AppAccount("synthetic-account", "synthetic-token", "user", "Profile")
    private fun reply(json: String) = AppReply(ok = true, data = Json.parseToJsonElement(json))

    @Test
    fun failedOrMissingSocialPageKeepsLastGoodSameIdentityResponses() {
        val retained = reply("""{"uid":"user","list":[{"id":"kept"}]}""")
        val page2 = reply("""{"uid":"user","list":[{"id":"page-2"}]}""")
        val fans = reply("""{"uid":"user","list":[{"id":"fan"}]}""")
        val otherEpoch = reply("""{"uid":"user","list":[{"id":"other-epoch"}]}""")
        val responses = mapOf(
            "profile:social:3:4:follows:1" to retained,
            "profile:social:3:4:follows:2" to page2,
            "profile:social:3:4:fans:1" to fans,
            "profile:social:2:4:follows:1" to otherEpoch,
        )
        assertSame(responses, profileSocialResponsesAfterReply(
            responses, 3, 4, "follows", 1, AppReply(ok = false), account.userid,
        ))
        assertSame(responses, profileSocialResponsesAfterReply(
            responses, 3, 4, "follows", 1, reply("""{"unexpected":true}"""), account.userid,
        ))
        assertSame(responses, profileSocialResponsesAfterReply(
            responses, 3, 4, "follows", 1, reply("""{"uid":"different-user","list":[]}"""), account.userid,
        ))
        assertTrue(profileSocialReplyIsUsable("follows", reply("""{"uid":"user","list":[]}"""), account.userid))
        assertSame(responses, profileSocialResponsesAfterReply(
            responses, 3, 4, "follows", 2, AppReply(ok = false), account.userid,
        ))
    }

    @Test
    fun successfulRefreshReplacesOnlyItsIdentityAndCategory() {
        val old = reply("""{"uid":"user","list":[{"id":"old"}]}""")
        val fans = reply("""{"uid":"user","list":[{"id":"fan"}]}""")
        val otherEpoch = reply("""{"uid":"user","list":[{"id":"other"}]}""")
        val responses = mapOf(
            "profile:social:3:4:follows:1" to old,
            "profile:social:3:4:follows:2" to old,
            "profile:social:3:4:fans:1" to fans,
            "profile:social:2:4:follows:1" to otherEpoch,
        )
        val fresh = reply("""{"uid":"user","list":[]}""")
        val refreshed = profileSocialResponsesAfterReply(responses, 3, 4, "follows", 1, fresh, account.userid)
        assertEquals(fresh, refreshed["profile:social:3:4:follows:1"])
        assertEquals(old, refreshed["profile:social:3:4:follows:2"])
        assertEquals(fans, refreshed["profile:social:3:4:fans:1"])
        assertEquals(otherEpoch, refreshed["profile:social:2:4:follows:1"])
        val addedPage = profileSocialResponsesAfterReply(
            refreshed, 3, 4, "follows", 2, reply("""{"uid":"user","list":[{"id":"next"}]}"""), account.userid,
        )
        assertEquals(fresh, addedPage["profile:social:3:4:follows:1"])
    }

    @Test
    fun failedLaterPageKeepsItsPriorRowsAndRetryPosition() {
        val firstPage = (1..20).joinToString(",") { "{\"id\":\"follow-$it\"}" }
        val baseState = AppState(
            accounts = listOf(account), currentAccountId = account.id, accountEpoch = 3, vehicleEpoch = 4,
            responses = mapOf(
                "profile:social:3:4:follows:1" to reply("""{"uid":"user","list":[$firstPage]}"""),
                "profile:social:3:4:follows:2" to reply("""{"uid":"user","list":[{"id":"old-page-2"}]}"""),
            ),
        )
        val snapshot = profileSocialFromResponses(baseState, "follows", requestFailed = true, failedPage = 2)
        assertTrue(snapshot.rows.any { it["id"]?.toString() == "\"old-page-2\"" })
        assertTrue(snapshot.moreFailed)
        assertEquals(2, snapshot.nextPage)
        assertEquals("", snapshot.nextCursor)
    }

    @Test
    fun summaryCountsMapVendorFollowingSeparatelyFromFans() {
        val correct = AppState(
            accounts = listOf(account), currentAccountId = account.id,
            responses = mapOf("profile:user_info" to reply("""{"uid":"user","followCount":12,"fansCount":5}""")),
        )
        val model = profileModelFromResponses(correct, "Profile")
        assertEquals("12", model.user?.follows)
        assertEquals("5", model.user?.fans)

        val vendorCounts = correct.copy(responses = mapOf(
            "profile:user_info" to reply("""{"uid":"user","followersNum":99,"fansNum":7}"""),
        ))
        val vendorModel = profileModelFromResponses(vendorCounts, "Profile")
        assertEquals("99", vendorModel.user?.follows)
        assertEquals("7", vendorModel.user?.fans)
    }

    @Test
    fun focusAndDismissGateRequestsWithoutChangingSheetGeometry() {
        assertTrue(profileSocialRequestAllowed(focused = true, sheetActive = true, identityCurrent = true))
        assertFalse(profileSocialRequestAllowed(focused = false, sheetActive = true, identityCurrent = true))
        assertFalse(profileSocialRequestAllowed(focused = true, sheetActive = false, identityCurrent = true))
        assertFalse(profileSocialRequestAllowed(focused = true, sheetActive = true, identityCurrent = false))
        assertEquals(300.dp, profileSocialSheetMaxHeight(400.dp))
    }
}
