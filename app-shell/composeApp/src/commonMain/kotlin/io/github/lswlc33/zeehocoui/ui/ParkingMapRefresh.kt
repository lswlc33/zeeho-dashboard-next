package io.github.lswlc33.zeehocoui.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Owned by the visible page's LaunchedEffect; requests never overlap or outlive its coroutine. */
internal suspend fun pollParkingPosition(isCurrent: () -> Boolean, refresh: suspend () -> Unit) {
    while (true) {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return
        try {
            refresh()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A transient failure leaves the last position visible and retries silently next interval.
        }
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return
        delay(30_000L)
    }
}
