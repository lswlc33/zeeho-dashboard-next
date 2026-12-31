package io.github.lswlc33.zeehocoui.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutomationSettingsScrollTest {
    @Test
    fun resetsAfterTheFirstSnapshotButNotLaterRefreshes() {
        val policy = AutomationSettingsInitialScrollPolicy()

        assertFalse(policy.shouldScrollToTop(hasSnapshot = false))
        assertTrue(policy.shouldScrollToTop(hasSnapshot = true))
        assertFalse(policy.shouldScrollToTop(hasSnapshot = true))
        assertFalse(policy.shouldScrollToTop(hasSnapshot = false))
        assertFalse(policy.shouldScrollToTop(hasSnapshot = true))
    }

    @Test
    fun aFreshEntryOrIdentityGetsItsOwnInitialReset() {
        val previousEntry = AutomationSettingsInitialScrollPolicy()
        assertTrue(previousEntry.shouldScrollToTop(hasSnapshot = true))
        assertFalse(previousEntry.shouldScrollToTop(hasSnapshot = true))

        val newEntryOrIdentity = AutomationSettingsInitialScrollPolicy()
        assertFalse(newEntryOrIdentity.shouldScrollToTop(hasSnapshot = false))
        assertTrue(newEntryOrIdentity.shouldScrollToTop(hasSnapshot = true))
    }
}
