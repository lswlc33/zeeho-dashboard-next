package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BooleanSupplier
import java.util.function.LongSupplier

/** All identities/VINs are invented; requests are counted before any transport blocking. */
object VinPollingTest {
    private val clock = AtomicLong(40_000_000L)
    private var checks = 0
    private val callers = mutableListOf<Caller>()
    private val subscriptions = mutableListOf<BooleanSupplier>()

    private fun expect(value: Boolean, why: String) {
        checks++
        if (!value) throw AssertionError(why)
    }
    private fun await(why: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!condition()) {
            if (System.nanoTime() >= deadline) throw AssertionError("Timed out: " + why)
            Thread.sleep(2)
        }
        expect(true, why)
    }
    private fun idle() = await("real queue drains") {
        val snapshot = MonitorPolling.snapshot()
        snapshot.running == 0 && snapshot.queued == 0
    }
    private fun entered(gate: ApiClient.Gate, why: String) =
        expect(gate.entered.await(6, TimeUnit.SECONDS), why)
    private fun requests(endpoint: String, target: String, token: String? = null) =
        ApiClient.calls.filter { it.endpoint == endpoint && it.target == target && (token == null || it.token == token) }

    private class Caller(val c: Context, manual: Boolean, source: String) {
        val active = AtomicBoolean(true)
        private val failure = AtomicReference<Throwable>()
        val thread = Thread({
            try { MonitorPolling.run(c, manual, BooleanSupplier { active.get() }, source) }
            catch (problem: Throwable) { failure.set(problem) }
        }, "synthetic-" + source)
        init { callers += this; thread.start() }
        fun waiting() = await(thread.name + " has submitted and joined queue futures") {
            thread.state == Thread.State.WAITING && thread.stackTrace.any {
                it.className == "java.util.concurrent.CompletableFuture"
            }
        }
        fun finish() {
            thread.join(6_000)
            expect(!thread.isAlive, thread.name + " finishes its own wait")
            failure.get()?.let { throw AssertionError(thread.name + " failed", it) }
        }
    }
    private fun service(c: Context): BooleanSupplier {
        val consumer = BooleanSupplier { true }
        subscriptions += consumer
        MonitorPolling.run(c, false, consumer, "monitor-service")
        return consumer
    }

    private class Fixture(val label: String, extraB: Boolean = false) {
        val c = Context("synthetic-vin-polling-" + label)
        val a = CouiAccount("synthetic-owner-A-" + label, "synthetic-token-A-" + label, "synthetic-uid-A-" + label)
        val b = CouiAccount("synthetic-shared-B-" + label, "synthetic-token-B-" + label, "synthetic-uid-B-" + label)
        val vin = "synthetic-common-vin-" + label
        val otherVin = "synthetic-distinct-vin-" + label
        // B appears first and becomes active, so list order/active route cannot manufacture A's priority.
        val accounts = listOf(b, a)
        var members = mapOf(a.id to listOf(vin), b.id to if (extraB) listOf(vin, otherVin) else listOf(vin))
        init {
            idle(); ApiClient.reset(); StatusFeed.reset(); NativeStore.widgets.clear()
            NativeStore.enabled = true
            NativeStore.receipt = route(b)
        }
        fun route(account: CouiAccount, targetVin: String = vin) = NativeStore.Session(
            account.id, account.token, account.userid, targetVin, "Synthetic", account.id, account.token, account.userid, 1, 1)
        fun publish(active: CouiAccount) {
            val snapshot = CouiAccountStorage.Snapshot(active.id, accounts,
                accounts.map { CouiAccountRetention.verified(it, members[it.id].orEmpty()) },
                accounts.flatMap { account -> members[account.id].orEmpty().map { target ->
                    Car(account.id, target, "Synthetic", account.id == b.id && target == vin)
                } })
            CouiAccountRetention.latest = snapshot
            MonitorIdentity.published(c, snapshot)
        }
        fun bothGranted() {
            publish(a); clock.addAndGet(1_000); publish(b)
            expect(MonitorIdentity.accounts(c).map { it.accountId }.toSet() == setOf(a.id, b.id), label + ": two actual grants")
        }
        fun selected() = MonitorIdentity.pollingVehicles(c).single { it.vin == vin }
        fun credentials() {
            ApiClient.calls.forEach { call ->
                val owner = accounts.single { it.id == call.scope.accountId }
                expect(call.token == owner.token, label + ": API uses its own scope owner's token for " + call.endpoint)
                if (!call.vehicle()) expect(call.target == owner.userid, label + ": message/score UID matches its token")
            }
            expect(ApiClient.failures.isEmpty(), label + ": transport gates completed normally")
        }
    }

    private fun vehicleRound(vin: String, owner: CouiAccount, count: Int) {
        for (endpoint in listOf("vehicleHome", "batteryInfo", "rideHome", "setItems")) {
            val calls = requests(endpoint, vin)
            expect(calls.size == count, endpoint + ": exactly " + count + " calls for one physical VIN; got " + calls.size)
            expect(calls.all { it.token == owner.token && it.scope.accountId == owner.id && it.scope.vehicle },
                endpoint + ": selected source uses its own vehicle credential")
        }
        val writes = StatusFeed.vehicles.filter { it.vin == vin }
        expect(writes.size == count, "one StatusFeed vehicle sample per admitted VIN cycle")
        writes.forEach { write ->
            expect(write.ownerId == owner.id && write.token == owner.token && write.selectionVersion.isNotBlank(),
                "StatusFeed keeps selected source and election version")
            for (part in listOf("home", "battery", "ride")) {
                expect(write.packet.getJSONObject(part).optString("token") == owner.token,
                    "StatusFeed " + part + " payload came from the selected source token")
            }
        }
    }
    private fun independentMessages(f: Fixture, count: Int) {
        for (account in f.accounts) {
            expect(requests("msgList", account.userid).size == count, "each granted account gets its own message page per cycle")
            expect(requests("msgList", account.userid).all { it.token == account.token && !it.scope.vehicle },
                "message token is never borrowed from another membership")
            expect(StatusFeed.accounts.count { it.accountId == account.id && it.token == account.token } == count,
                "each account's message result reaches its own status scope")
        }
    }

    private fun mergedConsumers() {
        val f = Fixture("merged", extraB = true)
        f.bothGranted()
        NativeStore.widgets[1] = f.route(f.b)
        NativeStore.widgets[2] = f.route(f.b) // duplicate widget references must not create a second sample
        val all = MonitorIdentity.vehicles(f.c)
        expect(all.size == 3 && all.count { it.vin == f.vin } == 2, "history enumeration preserves both same-VIN memberships")
        expect(all.filter { it.vin == f.vin }.map { it.vehicleKey }.toSet().size == 2, "membership storage keys stay independent")
        expect(f.selected().ownerId == f.a.id, "granted owner A beats active shared B")
        expect(MonitorIdentity.pollingVehicles(f.c).map { it.vin }.toSet() == setOf(f.vin, f.otherVin), "distinct VIN survives election")
        val aMessages = ApiClient.block("msgList", f.a.userid, f.a.token)
        val bMessages = ApiClient.block("msgList", f.b.userid, f.b.token)
        val home = ApiClient.block("vehicleHome", f.vin, f.a.token)
        val job = Caller(f.c, false, "monitor-job")
        entered(aMessages, "Job starts A messages")
        entered(bMessages, "Job starts B messages independently")
        val subscription = service(f.c)
        val widget = Caller(f.c, true, "widget-manual")
        widget.waiting()
        // All callers are admitted before either message completes; this is one shared polling round.
        aMessages.release.countDown(); bMessages.release.countDown()
        entered(home, "one elected A vehicle request starts")
        expect(requests("vehicleHome", f.vin).size == 1, "Job/Service/manual widget join one physical vehicle request")
        job.active.set(false); job.thread.interrupt(); job.finish()
        expect(home.release.count == 1L, "stopping Job wait does not release the in-flight API call")
        home.release.countDown(); widget.finish(); idle()
        MonitorPolling.unsubscribe(subscription)
        independentMessages(f, 1)
        vehicleRound(f.vin, f.a, 1)
        vehicleRound(f.otherVin, f.b, 1)
        expect(ApiClient.maximum.get() == 2, "real queue runs two independent accounts concurrently")
        expect(ApiClient.maximumVins.values.all { it.get() == 1 }, "one request at a time for each physical VIN")
        expect(ApiClient.maximumTokens.values.all { it.get() == 1 }, "same account never overlaps across messages and vehicles")
        f.credentials()
        // A later due round must really execute again; deduplication must not suppress future samples.
        clock.addAndGet(300_000)
        MonitorPolling.run(f.c, false, BooleanSupplier { true }, "monitor-job")
        idle(); independentMessages(f, 2); vehicleRound(f.vin, f.a, 2); vehicleRound(f.otherVin, f.b, 2)
        f.credentials()
        println("PASS VIN merged callers: A/B messages once per round; one four-endpoint vehicle sample per VIN; Job stop preserves Service/widget; next round re-runs")
    }

    private fun handoff(expire: Boolean) {
        val reason = if (expire) "lease-expiry" else "membership-unbind"
        val f = Fixture(reason)
        f.bothGranted()
        val oldTicket = f.selected()
        val oldHome = ApiClient.block("vehicleHome", f.vin, f.a.token)
        val newHome = ApiClient.block("vehicleHome", f.vin, f.b.token)
        val job = Caller(f.c, false, "monitor-job")
        entered(oldHome, reason + ": A's old response is held in transport")
        if (expire) {
            clock.set(MonitorIdentity.accounts(f.c).single { it.accountId == f.a.id }.expiresAt)
        } else {
            f.members = f.members + (f.a.id to emptyList())
            f.publish(f.b)
        }
        val selectedB = f.selected()
        expect(selectedB.ownerId == f.b.id && selectedB.selectionVersion != oldTicket.selectionVersion,
            reason + ": B is elected with a fresh selection version")
        expect(!MonitorIdentity.currentVehicle(f.c, oldTicket), reason + ": A ticket is stale before its API returns")
        val subscription = service(f.c)
        // Wait through any B message work. A broken per-owner slot would start B's held home
        // request here, rather than passing a check during the executor's scheduling window.
        await(reason + ": successor is waiting or exposes forbidden overlap") {
            val state = MonitorPolling.snapshot()
            newHome.entered.count == 0L || state.running == 1 && state.queued >= 1
        }
        expect(MonitorPolling.snapshot().queued >= 1, reason + ": successor waits in the real queue")
        expect(requests("vehicleHome", f.vin, f.b.token).isEmpty(), reason + ": B cannot overlap A's physical VIN request")
        oldHome.release.countDown()
        entered(newHome, reason + ": B starts after the old request settles")
        job.finish()
        expect(StatusFeed.vehicles.isEmpty(), reason + ": the old response never enters StatusFeed")
        val oldCall = requests("vehicleHome", f.vin, f.a.token).single()
        val newCall = requests("vehicleHome", f.vin, f.b.token).single()
        expect(oldCall.finishedAt > 0 && newCall.startedAt >= oldCall.finishedAt,
            reason + ": physical VIN transport is serial across account handoff")
        expect(ApiClient.maximumVins.getValue(f.vin).get() == 1, reason + ": same VIN maximum concurrency is exactly one")
        expect(ApiClient.discarded.any { it.call === oldCall && it.reason == "monitor_revoked" },
            reason + ": rejected A response is explicitly discarded")
        for (endpoint in listOf("batteryInfo", "rideHome", "setItems")) {
            expect(requests(endpoint, f.vin, f.a.token).isEmpty(), reason + ": stale source cannot continue " + endpoint)
        }
        newHome.release.countDown(); idle(); MonitorPolling.unsubscribe(subscription)
        for (endpoint in listOf("vehicleHome", "batteryInfo", "rideHome", "setItems")) {
            expect(requests(endpoint, f.vin, f.b.token).size == 1, reason + ": B uses its own token exactly once for " + endpoint)
        }
        val write = StatusFeed.vehicles.single()
        expect(write.ownerId == f.b.id && write.token == f.b.token && write.selectionVersion == selectedB.selectionVersion,
            reason + ": only the successor B sample is published")
        for (part in listOf("home", "battery", "ride")) {
            expect(write.packet.getJSONObject(part).optString("token") == f.b.token, reason + ": accepted payload uses B's credential")
        }
        expect(write.vehicleKey != oldTicket.vehicleKey, reason + ": accepted status stays B-scoped")
        f.credentials()
        println("PASS VIN " + reason + ": held A response discarded before StatusFeed; B waits without VIN overlap and uses B credentials")
    }

    private fun widgetPriority() {
        val f = Fixture("widget-priority")
        f.members = f.members + (f.a.id to listOf(f.vin, f.otherVin))
        f.publish(f.b) // A has a membership and widget permission, but has NEVER received a monitor grant.
        NativeStore.receipt = f.route(f.a)
        NativeStore.widgets[1] = f.route(f.a)
        NativeStore.widgets[2] = f.route(f.a, f.otherVin)
        MonitorPolling.run(f.c, true, BooleanSupplier { true }, "widget-manual")
        idle()
        val targets = MonitorIdentity.pollingVehicles(f.c)
        expect(targets.single { it.vin == f.vin }.ownerId == f.b.id, "granted shared B monitor beats owned A widget-only route")
        val widget = targets.single { it.vin == f.otherVin }
        expect(widget.ownerId == f.a.id && widget.accountTicket.origin == "widget", "unrelated widget-only VIN is actually sampled")
        expect(MonitorIdentity.accounts(f.c).map { it.accountId } == listOf(f.b.id), "widget permission does not manufacture an A message grant")
        expect(!MonitorIdentity.authorized(f.c, widget.accountTicket, "messages"), "widget ticket cannot authorize account messages")
        expect(requests("msgList", f.a.userid).isEmpty() && StatusFeed.accounts.none { it.accountId == f.a.id },
            "no A message request or message StatusFeed write from widget-only permission")
        expect(requests("msgList", f.b.userid, f.b.token).size == 1, "granted B retains its independent messages")
        vehicleRound(f.vin, f.b, 1); vehicleRound(f.otherVin, f.a, 1); f.credentials()
        println("PASS VIN widget priority: granted monitor beats widget-only owner; distinct widget VIN polls; widget grants no messages")
    }

    @JvmStatic fun main(args: Array<String>) {
        val identityClock = MonitorIdentity::class.java.getDeclaredField("clockSource").also { it.isAccessible = true }
        val queueClock = MonitorPolling::class.java.getDeclaredField("clockSource").also { it.isAccessible = true }
        val previousIdentityClock = identityClock.get(null)
        val previousQueueClock = queueClock.get(null)
        identityClock.set(null, LongSupplier { clock.get() }); queueClock.set(null, LongSupplier { clock.get() })
        try {
            mergedConsumers(); handoff(expire = true); handoff(expire = false); widgetPriority()
            println("PASS real MonitorIdentity + MonitorPolling + MonitorQueue VIN integration: " + checks + " checks; no Android.jar; synthetic external/storage/status boundaries only")
        } catch (failure: Throwable) {
            System.err.println("VIN regression observed API calls: " + ApiClient.calls.joinToString { it.endpoint + "/" + it.target + " via " + it.scope.accountId })
            System.err.println("VIN regression StatusFeed writes: " + StatusFeed.vehicles.joinToString { it.vin + " via " + it.ownerId })
            throw failure
        } finally {
            ApiClient.gates.forEach { it.release.countDown() }
            callers.forEach { it.active.set(false); it.thread.interrupt() }
            subscriptions.forEach { MonitorPolling.unsubscribe(it) }
            callers.forEach { it.thread.join(2_000) }
            identityClock.set(null, previousIdentityClock); queueClock.set(null, previousQueueClock)
        }
    }
}
