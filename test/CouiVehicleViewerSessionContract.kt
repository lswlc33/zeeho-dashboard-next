package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.runtime.ContractComposition
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private var checks = 0
private fun verify(value: Boolean, reason: String) { check(value) { reason }; checks += 1 }
private suspend fun await(reason: String, predicate: () -> Boolean) {
    withTimeout(5000) { while (!predicate()) delay(5) }
    verify(predicate(), reason)
}
private class Factory {
    val views = mutableListOf<WebView>()
    val adapters = mutableListOf<CouiVehicleViewerRequests>()
    val reports = mutableListOf<(ModelStatus) -> Unit>()
    fun create(adapter: CouiVehicleViewerRequests, report: (ModelStatus) -> Unit): WebView {
        adapters += adapter; reports += report
        return WebView().also { it.htmlLoads += 1; views += it }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
fun main() = runBlocking {
    val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "contract-main") }.asCoroutineDispatcher()
    Dispatchers.setMain(dispatcher)
    try {
        withContext(Dispatchers.Main) {
            val context = Context()
            val vin = "SYNTHETIC-VEHICLE-A"
            val url = "https://cdn.example.org/models/synthetic.glb?signature=fixture"
            CouiAccountRetention.keys[vin] = "synthetic-owner-a"
            val session = CouiVehicleViewerSession(context)
            session.setForeground(true)
            session.select(url, vin)
            await("background owner capture authorizes source") { session.canShow(url, vin) }
            val factory = Factory()
            val first = session.obtainView(url, vin, factory::create)
            val token = Any()
            session.attach(token, true)
            verify(first.resumeCalls == 1 && session.canInteract(token), "visible foreground host resumes")
            first.setOnTouchListener(Any())
            factory.reports[0](ModelStatus.Ready)
            await("ready event stored by retained owner") { session.statusFor(url, vin) is ModelStatus.Ready }
            factory.reports[0](ModelStatus.Loading)
            delay(30)
            verify(session.statusFor(url, vin) is ModelStatus.Ready, "late progress never resets Ready")
            val parent = ViewGroup(); parent.addView(first)
            session.detach(token)
            verify(first.touchListener == null && !session.canInteract(token), "lazy detach clears native callback")
            verify(first.pauseCalls >= 2 && first.destroyCalls == 0, "lazy detach pauses without destroying")
            session.setForeground(false)
            session.setForeground(true)
            verify(first.parent == null && first.resumeCalls == 1, "covered model stays detached when the Activity resumes")
            val beforeEpoch = session.renderEpoch
            session.select(url, vin)
            val rebound = session.obtainView(url, vin, factory::create)
            val newToken = Any(); session.attach(newToken, true)
            verify(first === rebound && factory.views.size == 1 && first.htmlLoads == 1, "remount retains exact view and one HTML load")
            verify(session.renderEpoch == beforeEpoch && session.statusFor(url, vin) is ModelStatus.Ready, "remount retains attempt and Ready state")
            verify(first.parent == null, "remount removes old AndroidView parent")
            val newParent = ViewGroup(); newParent.addView(rebound)
            session.detach(token)
            verify(session.canInteract(newToken) && rebound.parent === newParent, "late old detach cannot detach the new host")
            session.attach(newToken, false)
            verify(!session.canInteract(newToken) && first.destroyCalls == 0, "inactive tab pauses same view")
            session.attach(newToken, true)
            session.setForeground(false)
            verify(!session.canInteract(newToken), "background disables queued native gesture")
            session.setForeground(true)
            verify(session.canInteract(newToken), "foreground restores current host")

            session.retry()
            verify(first.destroyCalls == 1 && factory.adapters[0].closed, "retry closes requests and destroys replaced view")
            verify(first.releases == listOf("stop", "bridge:ZeehoModel", "url:about:blank"), "replacement stops loading and revokes bridge before destroy")
            verify(!session.canInteract(newToken) && session.renderEpoch > beforeEpoch, "retry invalidates attachment and render generation")
            await("retry reauthorizes") { session.canShow(url, vin) }
            factory.reports[0](ModelStatus.Ready); delay(30)
            verify(session.statusFor(url, vin) is ModelStatus.Loading, "old generation report cannot settle retry")
            val second = session.obtainView(url, vin, factory::create)
            verify(second !== first && factory.views.size == 2, "retry allocates exactly one replacement")
            session.detach(Any())
            verify(second.destroyCalls == 0, "unrelated dispose cannot destroy current slot")
            factory.reports[1](ModelStatus.Failed(ModelFailure.Model))
            await("failure settles the generation") { session.statusFor(url, vin) is ModelStatus.Failed }
            factory.reports[1](ModelStatus.Ready); delay(50)
            verify(session.statusFor(url, vin) is ModelStatus.Failed, "late ready cannot overwrite a failed terminal")
            val changed = "https://cdn.example.org/models/second.gltf"
            session.select(changed, vin)
            verify(second.destroyCalls == 1 && factory.adapters[1].closed, "new model releases old resources immediately")
            await("new model authorization") { session.canShow(changed, vin) }
            factory.reports[1](ModelStatus.Ready); delay(30)
            verify(session.statusFor(changed, vin) is ModelStatus.Loading, "old model cannot publish into new model")
            val third = session.obtainView(changed, vin, factory::create)
            session.clearModel()
            verify(third.destroyCalls == 1 && !session.canShow(changed, vin), "switch to picture clears retained renderer")
            session.close(); session.close()
            verify(third.destroyCalls == 1, "final disposal is idempotent")
            session.select(url, vin); delay(20)
            verify(!session.canShow(url, vin), "closed owner cannot resurrect from new selection")

            val denied = CouiVehicleViewerSession(context)
            denied.select(url, "")
            await("blank VIN reports failure") { denied.statusFor(url, "") is ModelStatus.Failed }
            verify(!denied.canShow(url, ""), "blank identity never authorizes")
            denied.close()
            val unknown = CouiVehicleViewerSession(context)
            unknown.select(url, "SYNTHETIC-UNKNOWN")
            await("missing owner reports failure") { unknown.statusFor(url, "SYNTHETIC-UNKNOWN") is ModelStatus.Failed }
            verify(!unknown.canShow(url, "SYNTHETIC-UNKNOWN"), "unknown key never allocates WebView")
            unknown.close()

            val entered = CountDownLatch(1); val release = CountDownLatch(1); val captures = AtomicInteger()
            CouiAccountRetention.beforeRead = { target ->
                if (target == "SYNTHETIC-SLOW") { captures.incrementAndGet(); entered.countDown(); release.await(3, TimeUnit.SECONDS) }
            }
            CouiAccountRetention.keys["SYNTHETIC-SLOW"] = "synthetic-owner-a"
            val racing = CouiVehicleViewerSession(context)
            racing.select(url, "SYNTHETIC-SLOW")
            await("owner lookup actually runs on independent IO thread") { entered.count == 0L }
            racing.select(url, "SYNTHETIC-SLOW")
            racing.select(changed, vin)
            release.countDown(); CouiAccountRetention.beforeRead = null
            await("replacement survives canceled capture") { racing.canShow(changed, vin) }
            verify(captures.get() == 1 && !racing.canShow(url, "SYNTHETIC-SLOW"), "same-key pending capture deduplicates and late result cannot replace current")
            racing.close()

            val timeoutEntered = CountDownLatch(1); val timeoutRelease = CountDownLatch(1)
            CouiAccountRetention.keys["SYNTHETIC-TIMEOUT"] = "synthetic-owner-a"
            CouiAccountRetention.beforeRead = { target ->
                if (target == "SYNTHETIC-TIMEOUT") {
                    timeoutEntered.countDown()
                    timeoutRelease.await(3, TimeUnit.SECONDS)
                }
            }
            val shortDeadline = CouiVehicleViewerSession(context, loadingTimeoutMillis = 150L)
            shortDeadline.select(url, "SYNTHETIC-TIMEOUT")
            await("short-deadline owner lookup reaches IO") { timeoutEntered.count == 0L }
            await("native timeout starts before blocked owner IO") {
                (shortDeadline.statusFor(url, "SYNTHETIC-TIMEOUT") as? ModelStatus.Failed)?.failure == ModelFailure.Timeout
            }
            timeoutRelease.countDown(); CouiAccountRetention.beforeRead = null
            delay(30)
            verify(shortDeadline.statusFor(url, "SYNTHETIC-TIMEOUT") is ModelStatus.Failed, "late owner capture cannot replace timeout")
            shortDeadline.close()

            val ordered = CouiVehicleViewerSession(context)
            ordered.select(url, vin)
            await("ordered test source authorized") { ordered.canShow(url, vin) }
            val orderedFactory = Factory(); ordered.obtainView(url, vin, orderedFactory::create)
            val firstGuard = CountDownLatch(1); val releaseGuard = CountDownLatch(1)
            val guardReads = AtomicInteger()
            CouiAccountRetention.beforeRead = {
                if (guardReads.incrementAndGet() == 1) {
                    firstGuard.countDown()
                    releaseGuard.await(3, TimeUnit.SECONDS)
                }
            }
            try {
                orderedFactory.reports[0](ModelStatus.Failed(ModelFailure.Model))
                await("first terminal event waits on owner IO") { firstGuard.count == 0L }
                orderedFactory.reports[0](ModelStatus.Ready)
                delay(50)
                verify(guardReads.get() == 1 && ordered.statusFor(url, vin) is ModelStatus.Loading,
                    "late ready cannot overtake the first terminal owner check")
            } finally {
                releaseGuard.countDown(); CouiAccountRetention.beforeRead = null
            }
            await("first terminal arrival wins") { ordered.statusFor(url, vin) is ModelStatus.Failed }
            ordered.close()

            val guarded = CouiVehicleViewerSession(context)
            guarded.select(url, vin)
            await("guarded source authorized") { guarded.canShow(url, vin) }
            val guardFactory = Factory(); val guardedView = guarded.obtainView(url, vin, guardFactory::create)
            CouiAccountRetention.keys[vin] = "synthetic-owner-b"
            verify(!withContext(Dispatchers.IO) { guardFactory.adapters[0].isCurrent() }, "stream guard rejects owner switch")
            guardFactory.reports[0](ModelStatus.Ready); delay(30)
            verify(guarded.statusFor(url, vin) is ModelStatus.Loading, "owner-switched JS report is discarded")
            guarded.close()
            verify(guardedView.destroyCalls == 1 && !withContext(Dispatchers.IO) { guardFactory.adapters[0].isCurrent() }, "closed guard stays revoked")

            LocalContext.current = context
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            lifecycle.moveTo(Lifecycle.State.RESUMED)
            val composition = ContractComposition()
            val owned = composition.render { rememberCouiVehicleViewerSession("synthetic-owner-epoch-a") }
            verify(composition.render { rememberCouiVehicleViewerSession("synthetic-owner-epoch-a") } === owned,
                "root remembers same owner across recomposition")
            owned.select(url, vin)
            await("root session authorized") { owned.canShow(url, vin) }
            val ownerFactory = Factory(); val ownerView = owned.obtainView(url, vin, ownerFactory::create)
            val ownerToken = Any(); owned.attach(ownerToken, true)
            lifecycle.moveTo(Lifecycle.State.CREATED)
            verify(!owned.canInteract(ownerToken) && ownerView.destroyCalls == 0, "lifecycle stop pauses retained renderer")
            lifecycle.moveTo(Lifecycle.State.RESUMED)
            verify(owned.canInteract(ownerToken), "lifecycle resume restores renderer")
            val replacement = composition.render { rememberCouiVehicleViewerSession("synthetic-owner-epoch-b") }
            verify(replacement !== owned && ownerView.destroyCalls == 1 && ownerFactory.adapters[0].closed,
                "account/vehicle epoch change destroys old Activity-owned slot")
            verify(lifecycle.observerCount == 1, "identity replacement removes old lifecycle observer")
            replacement.select(url, vin)
            await("replacement owner authorized") { replacement.canShow(url, vin) }
            val finalFactory = Factory(); val finalView = replacement.obtainView(url, vin, finalFactory::create)
            lifecycle.moveTo(Lifecycle.State.DESTROYED)
            verify(finalView.destroyCalls == 1 && !replacement.canShow(url, vin), "Activity destruction closes retained view")
            composition.dispose()
            verify(finalView.destroyCalls == 1 && lifecycle.observerCount == 0, "owner composition disposal removes observers exactly once")
            verify(CouiAccountRetention.readThreads.isNotEmpty() && CouiAccountRetention.readThreads.none { it == "contract-main" },
                "all captured/current vehicle ownership lookups stay off Main")
            verify(parseModelEvent("ready") is ModelStatus.Ready && parseModelEvent("progress:100") is ModelStatus.Loading, "only the load event may declare native readiness")
            verify(parseModelEvent("progress:50") is ModelStatus.Loading && parseModelEvent("script") is ModelStatus.Loading, "setup/progress stay Loading")
            verify((parseModelEvent("nowebgl") as ModelStatus.Failed).failure == ModelFailure.NoWebGl, "WebGL failure preserves reason")
            verify((parseModelEvent("error:timeout") as ModelStatus.Failed).failure == ModelFailure.Timeout, "timeout exposes safe retry reason")
            verify(listOf("noscript", "notupgraded", "renderer").all { (parseModelEvent(it) as ModelStatus.Failed).failure == ModelFailure.Renderer }, "local runtime failures preserve renderer reason")
            verify(modelEventDiagnostic("error:https://models.example.org/private.gltf?signature=fixture") == "failed:Model", "diagnostics omit model URL/query/detail")
        }
        println("PASS retained vehicle viewer lifecycle: $checks assertions (offline boundaries, not Android dispatch acceptance)")
    } finally { Dispatchers.resetMain(); dispatcher.close() }
}
