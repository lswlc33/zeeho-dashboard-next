package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.platform.*
import kotlinx.serialization.json.*
import kotlin.test.*

class PhoneLoginProtocolTest {
    private val phone = "19900000000" // Synthetic only; never sent.
    private fun track() = PhoneLoginTrack(1_000L, 1_300L, listOf(
        PhoneLoginSample("down", 0, 0L), PhoneLoginSample("move", 120, 100L), PhoneLoginSample("up", 120, 300L)))

    @Test fun matchesNativeSmsEnvelopeAndDoesNotFillInMovement() {
        val body = PhoneLoginProtocol.smsBody(phone, "synthetic-challenge", 110, 360, 42, 610, track())
        assertEquals(setOf("areaCode", "phone", "imageCaptchaId", "imageCaptchaTrackBO"), body.keys)
        assertEquals("86", body["areaCode"]?.jsonPrimitive?.content)
        val drag = body.getValue("imageCaptchaTrackBO").jsonObject
        assertEquals(720, drag["bgImageWidth"]?.jsonPrimitive?.int)
        assertEquals(360, drag["bgImageHeight"]?.jsonPrimitive?.int)
        assertEquals("1000", drag["startSlidingTime"]?.jsonPrimitive?.content)
        assertTrue(drag.getValue("startSlidingTime").jsonPrimitive.isString)
        val points = drag.getValue("trackList").jsonArray
        assertEquals(3, points.size)
        assertEquals(listOf("down", "move", "up"), points.map { it.jsonObject.getValue("type").jsonPrimitive.content })
        assertEquals(listOf(0, 120, 120), points.map { it.jsonObject.getValue("x").jsonPrimitive.int })
        assertTrue(points.all { it.jsonObject.getValue("y").jsonPrimitive.int == 42 })
    }
    @Test fun rejectsOutOfBoundsReversedTimeAndUnboundedTracks() {
        fun rejected(samples: List<PhoneLoginSample>) = assertFailsWith<AppFailure> {
            PhoneLoginProtocol.smsBody(phone, "synthetic", 110, 360, 42, 610, PhoneLoginTrack(1_000, 1_300, samples))
        }
        rejected(listOf(PhoneLoginSample("down",0,0), PhoneLoginSample("up",611,100)))
        rejected(listOf(PhoneLoginSample("down",0,0), PhoneLoginSample("move",1,100), PhoneLoginSample("up",1,99)))
        rejected(List(4097) { PhoneLoginSample("move",1,it.toLong()) })
        rejected(listOf(PhoneLoginSample("down",0,0), PhoneLoginSample("generated",1,1), PhoneLoginSample("up",1,2)))
    }
    @Test fun adjustmentRecordsOnlyExplicitMovesAndIsConsumedOnce() {
        val adjustment = PhoneLoginAdjustment(1_000, 100, 610)
        assertNull(adjustment.finish(101, 1_001))
        assertFalse(adjustment.move(0, 110))
        assertTrue(adjustment.move(120, 150))
        assertTrue(adjustment.move(121, 149))
        val result = assertNotNull(adjustment.finish(200, 1_100))
        assertEquals(listOf(0L,50L,50L,100L), result.samples.map { it.elapsed })
        assertEquals(listOf(0,120,121,121), result.samples.map { it.x })
        assertNull(adjustment.finish(210, 1_110))
        assertFalse(adjustment.move(122, 220))
    }
    @Test fun loginDoesNotSendLocationAndKeepsTokenPriority() {
        val body = PhoneLoginProtocol.loginBody(phone,"123456")
        for (key in listOf("province","city","latitude","longitude","referralCode"))
            assertEquals("", body[key]?.jsonPrimitive?.content)
        val primary = "SYNTHETIC_ONLY_PHONE_TOKEN_A"
        val fallback = "SYNTHETIC_ONLY_PHONE_TOKEN_B"
        assertEquals(primary,PhoneLoginProtocol.accessToken(buildJsonObject {
            put("tokenInfo",buildJsonObject { put("access_token",primary) }); put("token",fallback)
        }))
        assertFailsWith<AppFailure> { PhoneLoginProtocol.accessToken(buildJsonObject { put("access_token","null") }) }
        assertFailsWith<AppFailure> { PhoneLoginProtocol.accessToken(buildJsonObject { put("tokenInfo",buildJsonObject { put("access_token",true) }) }) }
    }
    @Test fun validationAndDiagnosticStringsNeverExposeInputs() {
        assertFalse(PhoneLoginProtocol.validPhone("123"))
        assertFalse(PhoneLoginProtocol.validCode("12a4"))
        assertFalse(PhoneLoginProtocol.validCode("123456789"))
        assertEquals("PhoneLoginTrack(redacted)",track().toString())
        assertEquals("PhoneLoginSample(redacted)",track().samples.first().toString())
    }
}
