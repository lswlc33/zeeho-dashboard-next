package io.github.lswlc33.zeehocoui.profile

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Synthetic platform replies only: no accounts, permissions, service starts or network. */
class ProfileBackgroundBindingTest {
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun background(text: String) = profileBackgroundModel(ProfileBackgroundReads(background = obj(text)))
    private fun automation(text: String) = profileBackgroundModel(ProfileBackgroundReads(automation = obj(text)))
    private fun notifications(text: String) = profileBackgroundModel(ProfileBackgroundReads(notifications = obj(text)))

    @Test fun missingAndMalformedStayUnknown() {
        assertEquals(ProfileBackgroundModel(), profileBackgroundModel(ProfileBackgroundReads()))
        val malformed = background("""{"background":"true","running":1,"scheduled":null}""")
        assertEquals(ProfileBackgroundIndicator.UNKNOWN, malformed.guard)
        assertFalse(malformed.rootEnhanced)
        assertEquals(4, malformed.protectionUnknown)
        assertEquals(ProfileBackgroundIndicator.UNKNOWN,
            automation("""{"enabled":true,"time":"29:00","random":false,"accounts":[]}""").tasks)
        assertEquals(ProfileBackgroundIndicator.UNKNOWN,
            notifications("""{"allowed":true,"groups":{"message":"true"},"channels":{"message":true}}""").notifications)
    }

    @Test fun backgroundRuntimeDoesNotBorrowRootOrHeartbeat() {
        assertEquals(ProfileBackgroundIndicator.OFF,
            background("""{"background":false,"running":true,"scheduled":true}""").guard)
        assertEquals(ProfileBackgroundIndicator.RUNNING,
            background("""{"background":true,"running":true,"scheduled":false,"root":{"rootGranted":false}}""").guard)
        assertEquals(ProfileBackgroundIndicator.PERIODIC,
            background("""{"background":true,"running":false,"scheduled":true}""").guard)
        assertEquals(ProfileBackgroundIndicator.STOPPED,
            background("""{"background":true,"running":false,"scheduled":false,"heartbeat":999,"root":{"rootGranted":true,"running":true,"active":true}}""").guard)
        assertEquals(ProfileBackgroundIndicator.UNKNOWN,
            background("""{"background":true,"running":false,"scheduled":true,"scheduleReadError":true}""").guard)
    }

    @Test fun rootNeedsGrantConnectionAndWatchIndependently() {
        for (grant in listOf(false, true)) for (connected in listOf(false, true)) for (watch in listOf(false, true)) {
            val value = background("""{"background":false,"running":false,"root":{"rootGranted":$grant,"running":$connected,"active":$watch}}""")
            assertEquals(grant && connected && watch, value.rootEnhanced)
            assertEquals(ProfileBackgroundIndicator.OFF, value.guard)
        }
        assertFalse(background("""{"rootReadError":true,"root":{"rootGranted":true,"running":true,"active":true}}""").rootEnhanced)
    }

    @Test fun protectionCountsOnlyVerifiableFacts() {
        val value = background("""{"notificationsAllowed":true,"batteryIgnoring":false,"exactAlarm":null,"overlay":true,"overlayGranted":true,"overlayAttached":false}""")
        assertEquals(4, value.protectionTotal)
        assertEquals(1, value.optimized)
        assertEquals(1, value.protectionUnknown)
        assertEquals(2, background("""{"notificationsAllowed":true,"batteryIgnoring":false,"exactAlarm":null,"overlay":true,"overlayGranted":true,"overlayAttached":true}""").optimized)
    }

    @Test fun enabledTasksUseOnlyAvailableParticipatingAccountChoices() {
        val value = automation("""{"enabled":true,"time":"08:30","random":true,"range":30,"accounts":[{"id":"fixture-a","available":true,"participating":true,"sign":true,"tasks":false},{"id":"fixture-b","available":true,"participating":false,"sign":false,"tasks":true}]}""")
        assertEquals(ProfileBackgroundIndicator.ENABLED, value.tasks)
        assertEquals(listOf("08:30"), value.signTimes)
        assertTrue(value.taskTimes.isEmpty())
        assertEquals(30, value.randomRangeMinutes)
        val legacy = automation("""{"enabled":true,"time":"06:00","random":true,"range":15,"accounts":[{"id":"fixture-a","available":true,"participating":true,"sign":true,"tasks":false}]}""")
        assertEquals(ProfileBackgroundIndicator.ENABLED, legacy.tasks)
        assertEquals(listOf("06:00"), legacy.signTimes)
        assertEquals(15, legacy.randomRangeMinutes)
        val task = automation("""{"enabled":true,"time":"21:05","random":false,"accounts":[{"available":true,"participating":true,"sign":false,"tasks":true}]}""")
        assertEquals(listOf("21:05"), task.taskTimes)
        assertTrue(task.signTimes.isEmpty())
    }

    @Test fun taskOffAndNoScopeRemainDistinct() {
        assertEquals(ProfileBackgroundIndicator.OFF, automation("""{"enabled":false}""").tasks)
        val noScope = automation("""{"enabled":true,"time":"09:15","random":false,"accounts":[{"available":false,"participating":false,"sign":true,"tasks":true}]}""")
        assertEquals(ProfileBackgroundIndicator.NEEDS_SETUP, noScope.tasks)
        assertEquals(listOf("09:15"), noScope.presetTimes)
        assertTrue(noScope.signTimes.isEmpty())
        assertTrue(noScope.taskTimes.isEmpty())
        assertEquals(ProfileBackgroundIndicator.UNKNOWN,
            automation("""{"enabled":true,"time":"09:15","random":false,"accounts":[{"available":true,"participating":true,"sign":null,"tasks":true}]}""").tasks)
    }

    @Test fun notificationPermissionSettingsAndChannelRemainIndependent() {
        assertEquals(ProfileBackgroundIndicator.BLOCKED, notifications("""{"allowed":false,"groups":{"message":true},"channels":{"message":true}}""").notifications)
        assertEquals(ProfileBackgroundIndicator.OFF, notifications("""{"allowed":true,"groups":{"message":false},"channels":{"message":null}}""").notifications)
        val blocked = notifications("""{"allowed":true,"groups":{"message":true},"channels":{"message":false}}""")
        assertEquals(ProfileBackgroundIndicator.BLOCKED, blocked.notifications)
        assertEquals(0, blocked.notificationEnabled)
        val missing = notifications("""{"allowed":true,"groups":{"message":true},"channels":{"message":null}}""")
        assertEquals(ProfileBackgroundIndicator.UNKNOWN, missing.notifications)
        assertEquals(1, missing.notificationUnknown)
        val mixed = notifications("""{"allowed":true,"groups":{"message":true,"task":true,"service":false},"channels":{"message":true,"task":null,"service":true}}""")
        assertEquals(ProfileBackgroundIndicator.ENABLED, mixed.notifications)
        assertEquals(1, mixed.notificationEnabled)
        assertEquals(3, mixed.notificationTotal)
        assertEquals(1, mixed.notificationUnknown)
    }

    @Test fun sectionReadFailuresCannotEraseSameIdentityLastGood() {
        val first = ProfileBackgroundReads().accept("background", obj("""{"background":false}"""))
            .accept("automation", obj("""{"enabled":false}"""))
        val unchanged = first.accept("background", JsonObject(emptyMap()))
        assertEquals(first, unchanged)
        val next = unchanged.accept("notifications", obj("""{"allowed":false}"""))
        assertEquals(first.background, next.background)
        assertEquals(first.automation, next.automation)
        assertEquals(ProfileBackgroundIndicator.BLOCKED, profileBackgroundModel(next).notifications)
        assertEquals(ProfileBackgroundModel(), profileBackgroundModel(ProfileBackgroundReads()))
    }
}
