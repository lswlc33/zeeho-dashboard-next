package io.github.lswlc33.zeehocoui.ui

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pure synthetic projections only; no account, service, read, write, or permission action. */
class NotificationHistoryFeedbackTest {
    @Test
    fun normalAndPersistentFiltersAreDisjointAndKeepUnknownKindsVisible() {
        val projection = projectNotificationHistory(
            loaded = true,
            data = buildJsonObject {
                put("rows", buildJsonArray {
                    add(row("service", "event-service"))
                    add(row("ride", "event-ride"))
                    add(row("charge_progress", "event-charge"))
                    add(row("cast", "event-cast"))
                    add(row("carlife", "event-carlife"))
                    add(row("message", "event-message"))
                    add(row("future_kind", "event-future"))
                })
            },
        )

        assertEquals(NotificationHistoryLoadState.Content, projection.state)
        val persistent = filterNotificationHistoryEntries(projection.entries, persistent = true)
        val normal = filterNotificationHistoryEntries(projection.entries, persistent = false)
        assertEquals(listOf("event-service", "event-ride", "event-charge", "event-cast", "event-carlife"), persistent.map { it.stableKey })
        assertEquals(listOf("event-message", "event-future"), normal.map { it.stableKey })
        assertTrue(persistent.none { it in normal })
        assertEquals(projection.entries.size, persistent.size + normal.size)
    }

    @Test
    fun loadingErrorUnknownEmptyAndContentRemainDistinct() {
        assertEquals(
            NotificationHistoryLoadState.Loading,
            projectNotificationHistory(loaded = false, data = buildJsonObject { put("rows", buildJsonArray { }) }).state,
        )
        assertEquals(
            NotificationHistoryLoadState.Error,
            projectNotificationHistory(loaded = false, data = buildJsonObject { put("error", "read failed") }).state,
        )
        assertEquals(
            NotificationHistoryLoadState.Unknown,
            projectNotificationHistory(loaded = true, data = buildJsonObject { }).state,
        )
        assertEquals(
            NotificationHistoryLoadState.Unknown,
            projectNotificationHistory(loaded = true, data = buildJsonObject {
                put("rows", buildJsonArray { add(JsonPrimitive("not-a-notification")) })
            }).state,
        )
        assertEquals(
            NotificationHistoryLoadState.Empty,
            projectNotificationHistory(loaded = true, data = buildJsonObject { put("rows", buildJsonArray { }) }).state,
        )
        assertEquals(
            NotificationHistoryLoadState.Content,
            projectNotificationHistory(loaded = true, data = buildJsonObject {
                put("rows", buildJsonArray { add(row("message", "event-content")) })
            }).state,
        )
    }

    @Test
    fun projectionRetainsStableIdentityLongBodyAndAdditionalFields() {
        val longBody = "很长的通知正文".repeat(1_200)
        val entry = notificationHistoryEntryProjection(
            buildJsonObject {
                put("eventId", "stable-event")
                put("kind", "message")
                put("at", 123_456L)
                put("title", "A title")
                put("updates", 4)
                put("mergedCount", 3)
                put("ok", true)
                put("reason", "additional reason")
                put("contentCaptured", true)
                put("text", longBody)
                put("bigTitle", "Expanded title")
                put("bigText", "Expanded body")
                put("summary", "Summary note")
                put("subText", "Additional text")
            },
            index = 9,
        )

        assertEquals("stable-event", entry.stableKey)
        assertEquals(123_456L, entry.atMillis)
        assertEquals("A title", entry.title)
        assertEquals(4L, entry.updateCount)
        assertEquals(3L, entry.mergedCount)
        assertEquals(NotificationHistoryDeliveryState.Submitted, entry.deliveryState)
        assertEquals(longBody, entry.text)
        val fields = notificationHistoryContentFields(entry)
        assertEquals(
            listOf(
                NotificationHistoryContentKind.Text,
                NotificationHistoryContentKind.ExpandedTitle,
                NotificationHistoryContentKind.ExpandedText,
                NotificationHistoryContentKind.Summary,
                NotificationHistoryContentKind.AdditionalText,
            ),
            fields.map { it.kind },
        )
        assertEquals(longBody, fields.first().value)
        assertEquals("Expanded body", fields[2].value)
        assertEquals("Summary note", fields[3].value)
        assertEquals("Additional text", fields[4].value)
    }

    @Test
    fun missingIdentityAndDeliveryRemainExplicitlyUnknown() {
        val entry = notificationHistoryEntryProjection(buildJsonObject { put("kind", "message") }, index = 6)
        assertEquals("notification-6", entry.stableKey)
        assertEquals(NotificationHistoryDeliveryState.Unknown, entry.deliveryState)
        assertEquals(1L, entry.updateCount)
        assertFalse(notificationHistoryIsPersistent(entry))

        val failed = notificationHistoryEntryProjection(buildJsonObject { put("ok", false) }, index = 0)
        assertEquals(NotificationHistoryDeliveryState.Failed, failed.deliveryState)
    }

    @Test
    fun legacyAndMissingContentStayDistinctAndDuplicateFieldsAreNotRepeated() {
        val legacy = notificationHistoryEntryProjection(buildJsonObject {
            put("legacyContentMissing", true)
            put("mergedCount", 5)
        }, index = 0)
        assertTrue(legacy.legacyContentMissing)
        assertFalse(legacy.contentCaptured)
        assertEquals(5L, legacy.mergedCount)

        val captured = notificationHistoryEntryProjection(buildJsonObject {
            put("contentCaptured", true)
            put("text", "same body")
            put("bigText", "same body")
            put("subText", "additional note")
        }, index = 1)
        assertTrue(captured.contentCaptured)
        assertFalse(captured.legacyContentMissing)
        assertEquals(listOf("same body", "additional note"), notificationHistoryContentFields(captured).map { it.value })
    }

    private fun row(kind: String, eventId: String) = buildJsonObject {
        put("kind", kind)
        put("eventId", eventId)
        put("at", 100L)
        put("title", "title-$eventId")
    }
}
