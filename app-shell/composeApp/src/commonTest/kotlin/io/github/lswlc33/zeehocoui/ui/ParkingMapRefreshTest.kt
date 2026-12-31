package io.github.lswlc33.zeehocoui.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ParkingMapRefreshTest {
    @Test fun readsImmediatelyThenEveryThirtySecondsAndStopsOnExit() = runTest {
        val reads = mutableListOf<Long>()
        val polling = launch { pollParkingPosition({ true }) { reads += testScheduler.currentTime } }
        runCurrent()
        assertEquals(listOf(0L), reads)
        advanceTimeBy(29_999); runCurrent()
        assertEquals(listOf(0L), reads)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(0L, 30_000L), reads)
        polling.cancelAndJoin()
        advanceTimeBy(90_000); runCurrent()
        assertEquals(listOf(0L, 30_000L), reads)
    }

    @Test fun slowAndFailedReadsNeverOverlapOrRetryEarly() = runTest {
        val reads = mutableListOf<Long>()
        var inFlight = 0
        val polling = launch {
            pollParkingPosition({ true }) {
                reads += testScheduler.currentTime
                inFlight++
                assertEquals(1, inFlight)
                try {
                    delay(5_000)
                    if (reads.size == 1) error("Synthetic unavailable position")
                } finally { inFlight-- }
            }
        }
        runCurrent()
        advanceTimeBy(34_999); runCurrent()
        assertEquals(listOf(0L), reads)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(0L, 35_000L), reads)
        polling.cancelAndJoin()
        assertEquals(0, inFlight)
    }

    @Test fun visibilityAndIdentityGuardIsCheckedBeforeEveryRead() = runTest {
        var focused = true
        var visible = true
        var identity = 1
        var reads = 0
        suspend fun pollCapturedIdentity(captured: Int) = pollParkingPosition(
            { focused && visible && identity == captured },
            { reads++ },
        )
        for (reason in 0..2) {
            focused = true; visible = true
            val captured = identity
            val polling = launch { pollCapturedIdentity(captured) }
            runCurrent()
            assertEquals(reason + 1, reads)
            when (reason) {
                0 -> focused = false
                1 -> visible = false
                else -> identity++
            }
            advanceTimeBy(30_000); runCurrent()
            assertEquals(reason + 1, reads)
            assertTrue(polling.isCompleted)
        }
        visible = false
        pollCapturedIdentity(identity)
        assertEquals(3, reads)
    }

    @Test fun cancellationStopsAnInFlightRead() = runTest {
        val entered = CompletableDeferred<Unit>()
        val neverCompletes = CompletableDeferred<Unit>()
        var released = false
        var reads = 0
        val polling = launch {
            pollParkingPosition({ true }) {
                reads++
                entered.complete(Unit)
                try { neverCompletes.await() } finally { released = true }
            }
        }
        entered.await()
        polling.cancelAndJoin()
        assertTrue(released)
        advanceTimeBy(90_000); runCurrent()
        assertEquals(1, reads)
    }

    @Test fun cancellationFromTheRefreshIsPropagated() = runTest {
        assertFailsWith<CancellationException> {
            pollParkingPosition({ true }) { throw CancellationException("Synthetic cancelled request") }
        }
    }
}
