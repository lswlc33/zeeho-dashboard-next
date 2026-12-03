package io.github.lswlc33.zeehowebnext

import android.content.Context
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

/** Synthetic data only. Execute the complete production controller with scaled production deadlines. */
@OptIn(InternalCoroutinesApi::class)
private class DeadlineClock : CoroutineDispatcher(), Delay, AutoCloseable {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    override fun dispatch(context: CoroutineContext, block: Runnable) { worker.execute(block) }
    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        val task = worker.schedule({ continuation.resume(Unit) }, maxOf(1, timeMillis / 100), TimeUnit.MILLISECONDS)
        continuation.invokeOnCancellation { task.cancel(false) }
    }
    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
        val task = worker.schedule(block, maxOf(1, timeMillis / 100), TimeUnit.MILLISECONDS)
        return DisposableHandle { task.cancel(false) }
    }
    override fun close() { worker.shutdownNow() }
}

private class Host : WallpaperTransferJobs.NativeHost {
    var valid = true
    override fun current() = valid
    override fun foreground() = true
    override fun allowAuto() = true
}
private fun home() = JSONObject().put("vinNo", "SYNTHETIC-VIN").put("wifiAddress", "SYNTHETIC-WIFI")

fun main() = runBlocking {
    DeadlineClock().use { clock ->
        val scope = CoroutineScope(SupervisorJob() + clock)
        try {
            var reads = 0
            val entered = CompletableDeferred<Unit>()
            val controller = CouiWallpaperTransfer(Context(), WallpaperIdentity(), Host(), AtomicBoolean(true), false, scope) {
                reads++
                if (reads == 1) { entered.complete(Unit); awaitCancellation() } else home()
            }
            val initial = scope.launch { controller.loadTarget() }
            entered.await()
            controller.connect() // user clicks while the automatic read owns the mutex
            val released = withTimeoutOrNull(900) { initial.join(); while(controller.busy) delay(5); true }
            check(released == true && !controller.loadingTarget && !controller.busy) {
                "WiFi profile read remained loading and connect stayed busy after the profile deadline"
            }
            withContext(clock) { controller.loadTarget() }
            check(controller.ssid.isNotEmpty()) { "Profile mutex must admit an explicit retry after timeout" }
            println("Wallpaper profile timeout + queued connection release + explicit retry: passed")

            val started = CompletableDeferred<Unit>()
            val cancelled = CouiWallpaperTransfer(Context(), WallpaperIdentity(), Host(), AtomicBoolean(true), false, scope) {
                started.complete(Unit); awaitCancellation()
            }
            val work = scope.launch { cancelled.loadTarget() }
            started.await(); work.cancelAndJoin()
            check(!cancelled.loadingTarget) { "Cancellation must clear WiFi loading" }
            println("Wallpaper profile cancellation cleanup: passed")

            val host = Host()
            val late = CouiWallpaperTransfer(Context(), WallpaperIdentity(), host, AtomicBoolean(true), false, scope) {
                host.valid = false; home()
            }
            withContext(clock) { late.loadTarget() }
            check(late.ssid.isEmpty() && !late.loadingTarget) { "Stale vehicle WiFi profile was cached" }
            println("Wallpaper stale profile rejection: passed")
        } finally { scope.cancel() }
    }
}
