package io.github.lswlc33.zeehocoui.ui

import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

class RidePosterTest {
    @Test fun formatsLocalIntervalAndMarksOvernightFinish() {
        assertEquals("08:30 – 09:15", ridePosterInterval("2024-02-29 08:30:03", "2024-02-29T09:15:17", null))
        assertEquals("23:45 – 2025-01-01 00:12", ridePosterInterval("2024.12.31 23:45", "2025.01.01 00:12", null))
        assertNull(ridePosterInterval("2024-02-29", "2024-02-29 09:15", null))
        assertNull(ridePosterInterval("2024-02-29 25:00", "2024-02-29 09:15", null))
        assertNull(ridePosterInterval("2024-02-29 13:54", "2024-02-29 09:15", null))
        val start = assertNotNull(androidRideWallTime("2024-02-29 08:30:00"))
        assertEquals("08:30 – 08:50", ridePosterInterval("", "", start..start + 1_200_000))
    }

    @Test fun mapsEveryHourToOneOfSevenTimeOfDayThemes() {
        assertEquals(RidePosterTheme.Predawn, ridePosterTheme(0))
        assertEquals(RidePosterTheme.Predawn, ridePosterTheme(4))
        assertEquals(RidePosterTheme.Morning, ridePosterTheme(5))
        assertEquals(RidePosterTheme.Morning, ridePosterTheme(8))
        assertEquals(RidePosterTheme.Forenoon, ridePosterTheme(9))
        assertEquals(RidePosterTheme.Forenoon, ridePosterTheme(11))
        assertEquals(RidePosterTheme.Noon, ridePosterTheme(12))
        assertEquals(RidePosterTheme.Noon, ridePosterTheme(13))
        assertEquals(RidePosterTheme.Afternoon, ridePosterTheme(14))
        assertEquals(RidePosterTheme.Afternoon, ridePosterTheme(17))
        assertEquals(RidePosterTheme.Evening, ridePosterTheme(18))
        assertEquals(RidePosterTheme.Evening, ridePosterTheme(20))
        assertEquals(RidePosterTheme.LateNight, ridePosterTheme(21))
        assertEquals(RidePosterTheme.LateNight, ridePosterTheme(23))
        assertEquals(7, RidePosterTheme.entries.toSet().size)
    }

    @Test fun calendarPreservesMissingDaysAndExcludesFutureDates() {
        val days = listOf(
            AndroidRideDay("2024-02-03", buildJsonObject { put("rideMileage", 7.5) }),
            AndroidRideDay("2024-02-01", buildJsonObject { put("rideMileage", 0) }),
        )
        assertEquals(listOf(0.0, null, 7.5), ridePosterMonthDistances("2024-02", "2024-02-03", days))
        assertEquals(29, ridePosterMonthDistances("2024-02", "2024-03-12", days).size)
        val missing = RidePosterStats("not a date", null, null, -1.0, RidePosterSeries.Day(emptyList()))
        assertEquals(listOf("—", "—", "—", "—", "—"),
            listOf(missing.date, missing.distance, missing.duration, missing.average, missing.peak))
    }

    @Test fun rendersRealSeriesOnFixedSizeCanvas() {
        val labels = RidePosterLabels("MY RIDE", "08:30 – 09:15", "Speed profile", "No samples",
            "Duration", "Average speed", "Maximum speed", "Zeeho Dashboard")
        val measurer = TextMeasurer(createFontFamilyResolver(), Density(2.5f, 1.4f), LayoutDirection.Ltr)
        fun png(stats: RidePosterStats, text: RidePosterLabels): ByteArray {
            val image = renderRidePoster(stats, text, measurer)
            assertEquals(1080, image.width)
            assertEquals(1350, image.height)
            return assertNotNull(Image.makeFromBitmap(image.asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)).bytes
        }
        val points = listOf(12.0, 18.0, 36.0, 24.0).mapIndexed { i, v -> AndroidRidePoint(1_700_000_000_000L + i * 60_000, v) }
        val trip = RidePosterStats("2024-02-29", 12.5, 45.0, 36.0, RidePosterSeries.Trip(labels.detail, points))
        val morning = png(trip, labels)
        assertTrue(morning.take(8).toByteArray().contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)))
        assertTrue(!morning.contentEquals(png(trip, labels.copy(detail = "18:30 – 19:15"))))
        val gap = points.mapIndexed { i, p -> p.copy(gapBefore = i == 2) }
        assertTrue(!morning.contentEquals(png(trip.copy(series = RidePosterSeries.Trip(labels.detail, gap)), labels)))
        val day = trip.copy(series = RidePosterSeries.Day(listOf(8.5, 4.0)))
        val month = trip.copy(period = "2024-02", series = RidePosterSeries.Month(listOf(8.5, null, 4.0)))
        assertEquals("2024-02", month.date)
        assertTrue(!png(day, labels).contentEquals(png(month, labels)))
        assertTrue(!png(month, labels).contentEquals(png(month.copy(series = RidePosterSeries.Month(listOf(8.5, 0.0, 4.0))), labels)))
    }
}
