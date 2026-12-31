package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateModel
import io.github.lswlc33.zeehocoui.profile.ProfileUpdatePhase
import io.github.lswlc33.zeehocoui.ui.HomeNotice.FRONT_TIRE
import io.github.lswlc33.zeehocoui.ui.HomeNotice.REAR_TIRE
import io.github.lswlc33.zeehocoui.ui.HomeNotice.UPDATE
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HomeNoticesTest {
    private val available = ProfileUpdateModel(phase = ProfileUpdatePhase.AVAILABLE, availableVersion = "new", canDownload = true)
    private val both = mapOf(FRONT_TIRE to true, REAR_TIRE to true)
    private val empty = HomeNoticeQueue()

    @Test
    fun overflowFillsTheFirstVacancyWithoutReorderingSamePriorityAlerts() {
        val queue = empty.observe(mapOf(REAR_TIRE to true)).observe(both)
        assertEquals(listOf(REAR_TIRE, FRONT_TIRE), queue.visible(available, true, "", ""))
        assertEquals(listOf(FRONT_TIRE, UPDATE), queue.dismissTire(REAR_TIRE).visible(available, true, "", ""))
        assertEquals(listOf(REAR_TIRE, UPDATE), queue.observe(both + (FRONT_TIRE to false)).visible(available, true, "", ""))
    }

    @Test
    fun absentDataDoesNotRearmADismissedWarning() {
        val queue = empty.observe(both).dismissTire(FRONT_TIRE).observe(emptyMap())
        assertEquals(emptyList(), queue.visible(null, true, "", ""))
        assertEquals(listOf(REAR_TIRE), queue.observe(both).visible(null, true, "", ""))
        val cleared = queue.observe(mapOf(FRONT_TIRE to false))
        assertEquals(listOf(FRONT_TIRE, REAR_TIRE), cleared.observe(both).visible(null, true, "", ""))
    }

    @Test
    fun progressAndRetryEachUseOneSlotUntilReleased() {
        val queue = empty.observe(both)
        val downloading = available.copy(phase = ProfileUpdatePhase.DOWNLOADING)
        assertEquals(listOf(UPDATE, FRONT_TIRE), queue.visible(downloading, true, "", ""))
        assertEquals(listOf(UPDATE, FRONT_TIRE), queue.visible(available, true, "", "failed"))
        assertEquals(listOf(UPDATE, REAR_TIRE), queue.dismissTire(FRONT_TIRE).visible(downloading, true, "", ""))
        assertEquals(listOf(FRONT_TIRE, REAR_TIRE), queue.visible(available, true, "new", ""))
    }

    @Test
    fun updateVisibilityRespectsHostChannelAndDismissedVersion() {
        assertEquals(emptyList(), empty.visible(available, false, "", ""))
        assertEquals(emptyList(), empty.visible(available, true, "new", ""))
        assertEquals(listOf(UPDATE), empty.visible(available, true, "old", ""))
        val ci = available.copy(ciChannel = true, canDownload = false)
        assertEquals(emptyList(), empty.visible(ci, true, "", ""))
        assertEquals(listOf(UPDATE), empty.visible(ci.copy(releasePage = "release"), false, "", ""))
    }

    @Test
    fun onlyFreshLiveTelemetryCanRaiseOrClearAlerts() {
        val reply = AppReply(ok = true, receivedAt = 100, data = Json.parseToJsonElement(
            """[{"sensorPosition":1,"pressure":2.1,"warningType":1},{"sensorPosition":2,"warningType":0}]"""))
        assertEquals(mapOf(FRONT_TIRE to true, REAR_TIRE to false), homeTires(reply, "test", 101).warnings)
        val expired = homeTires(reply, "test", 100 + HOME_DATA_STALE_AFTER_MS)
        assertEquals(2.1, expired.front?.pressure)
        assertEquals(emptyMap(), expired.warnings)
        for (bad in listOf(null, reply.copy(retained = true), reply.copy(auth = true), reply.copy(stale = true),
            reply.copy(ok = false), reply.copy(receivedAt = 0))) {
            assertEquals(emptyMap(), homeTires(bad, "test", 101).warnings)
        }
    }

    @Test
    fun foreignAndUnknownWheelDataCannotChangeAlertState() {
        val reply = AppReply(ok = true, receivedAt = 100, data = Json.parseToJsonElement(
            """{"vinNo":"test","realTimeData":[{"sensorPosition":1,"vin":"other","warningType":1,"pressure":2.0},
                {"sensorPosition":2,"tirePressure":2.3}]}"""))
        assertEquals(HomeTires(), homeTires(reply, "other", 101))
        val matching = homeTires(reply, "test", 101)
        assertNull(matching.front)
        assertEquals(2.3, matching.rear?.pressure)
        assertEquals(emptyMap(), matching.warnings)
    }
}
