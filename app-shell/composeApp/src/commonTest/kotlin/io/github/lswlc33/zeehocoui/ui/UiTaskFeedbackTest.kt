package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class UiTaskFeedbackTest {
    @Test fun eachFailedAttemptPublishesFeedbackAfterReleasingBusy() = runTest {
        val failures = mutableListOf<String>()
        lateinit var task: UiTask
        task = UiTask(backgroundScope, onError = { code ->
            assertFalse(task.busy)
            failures += code
        })
        repeat(2) {
            task.run { throw AppFailure("NETWORK_TIMEOUT") }
            runCurrent()
        }
        assertEquals(listOf("NETWORK_TIMEOUT", "NETWORK_TIMEOUT"), failures)
    }

    @Test fun cancellingAnOldAttemptCannotPublishItsLateFailure() = runTest {
        val release = CompletableDeferred<Unit>()
        val failures = mutableListOf<String>()
        val task = UiTask(backgroundScope, onError = failures::add)
        task.run {
            withContext(NonCancellable) { release.await() }
            throw AppFailure("NETWORK")
        }
        runCurrent()
        task.cancel()
        task.run { throw AppFailure("STORAGE_WRITE") }
        runCurrent()
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf("STORAGE_WRITE"), failures)
        assertFalse(task.busy)
    }

    @Test fun cancellationAndDiscardedIdentityResultsDoNotPublishFeedback() = runTest {
        val failures = mutableListOf<String>()
        val task = UiTask(backgroundScope, onError = failures::add)
        task.run { throw CancellationException("cancelled") }
        runCurrent()
        task.run { throw AppFailure("STALE_RESULT") }
        runCurrent()
        assertTrue(failures.isEmpty())
        assertFalse(task.busy)
    }
}
