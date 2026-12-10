package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.surfaces.WidgetPreviewState
import kotlin.test.*

class WidgetTooltipFeedbackTest {
    @Test fun interruptedRefreshKeepsExistingSnapshotVisible() {
        val first = WidgetPreviewState<String>().beginRead(7, "4x4").acceptRead(7, "4x4", "first snapshot")
        val paused = first.beginRead(7, "4x4").finishRead(7, "4x4")
        assertEquals("first snapshot", paused.snapshotFor(7, "4x4"))
        assertFalse(paused.loadingFor(7, "4x4"))
    }

    @Test fun newTargetNeverDisplaysAnotherWidgetsPreview() {
        val first = WidgetPreviewState<String>().beginRead(7, "4x4").acceptRead(7, "4x4", "widget seven")
        val second = first.beginRead(8, "2x2")
        assertNull(second.snapshotFor(8, "2x2"))
        assertEquals("widget seven", second.snapshotFor(7, "4x4"))
        assertTrue(second.loadingFor(8, "2x2"))
    }

    @Test fun staleReplyCannotReplaceTheCurrentPreviewRequest() {
        val current = WidgetPreviewState<String>().beginRead(8, "2x2")
        val stale = current.acceptRead(7, "4x4", "stale")
        assertNull(stale.snapshotFor(7, "4x4"))
        assertTrue(stale.loadingFor(8, "2x2"))
    }

    @Test fun refocusReloadKeepsLastGoodSnapshotVisible() {
        val lastGood = WidgetPreviewState<String>().beginRead(8, "2x2").acceptRead(8, "2x2", "last good")
        val loading = lastGood.beginRead(8, "2x2")
        assertEquals("last good", loading.snapshotFor(8, "2x2"))
        assertTrue(loading.loadingFor(8, "2x2"))
    }
}
