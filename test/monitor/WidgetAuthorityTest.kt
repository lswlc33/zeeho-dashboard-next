package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Real configuration/delete callbacks and production identity/commit gates; no refresh after an action. */
object WidgetAuthorityTest {
    private class Fixture(label: String, publish: Boolean = true) {
        val c = Context("synthetic-widget-authority-" + label)
        val owner = CouiAccount("synthetic-owner", "synthetic-token", "synthetic-uid")
        val x = "synthetic-widget-x"
        val y = "synthetic-widget-y"
        init {
            NativeStore.bound.clear()
            NativeStore.routes.clear()
            NativeStore.enabled = true
            val rows = listOf(x, y).map { Car(owner.id, it, "Synthetic", false) }
            val snapshot = CouiAccountStorage.Snapshot("", listOf(owner),
                listOf(CouiAccountRetention.verified(owner, listOf(x, y))), rows)
            CouiAccountRetention.latest = snapshot
            NativeStore.receipt = route(x)
            NativeStore.routes[x] = route(x)
            NativeStore.routes[y] = route(y)
            if (publish) MonitorIdentity.published(c, snapshot)
        }
        fun route(vin: String) = NativeStore.Session(owner.id, owner.token, owner.userid, vin,
            "Synthetic", owner.id, owner.token, owner.userid, 1, 1)
        fun bind(id: Int = 1, vin: String = x) {
            NativeStore.bound.add(id)
            c.getSharedPreferences("webnext_native", 0).edit().putString("widget_vin_" + id, vin).apply()
        }
        fun start() {
            val routes = NativeStore.widgetIds(c).toList().mapNotNull { NativeStore.vehicleSession(c, NativeStore.widgetEffectiveVin(c, it)) }
            MonitorIdentity.refreshWidgets(c, routes)
        }
        fun selected(vin: String = x) = MonitorIdentity.pollingVehicles(c).single { it.vin == vin }
        fun rejects(t: MonitorIdentity.VehicleTicket, reason: String) {
            var writes = 0
            check(!MonitorIdentity.currentVehicle(c, t)) { reason + ": old ticket is still current" }
            check(!MonitorIdentity.commitVehicle(c, t, Runnable { writes++ })) { reason + ": stale response committed" }
            check(writes == 0)
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        when (args.firstOrNull()) {
            "cold" -> coldStart()
            "delete" -> deletion()
            "aba" -> reconfiguration()
            else -> { deletion(); reconfiguration(); resetAndFallback(); coldStart(); manual(); concurrentPublication() }
        }
        println("PASS widget authority: real onDeleted/setWidgetFor/clearWidgetConfig, immediate stale rejection, ABA, cold start, manual source, serialized publication")
    }
    private fun deletion() {
        val f = Fixture("delete")
        f.bind(); f.start()
        val old = f.selected()
        // Deliberately leave the registry unchanged while Android delivers its deletion callback.
        BaseWidget().onDeleted(f.c, intArrayOf(1))
        f.rejects(old, "real onDeleted before another poll")
        check(MonitorIdentity.pollingVehicles(f.c).isEmpty()) { "deleted id must not be recaptured from a lagging registry" }
        f.start()
        check(MonitorIdentity.pollingVehicles(f.c).isEmpty()) { "stale polling capture must not restore a deleted widget" }
        check(MonitorIdentity.accounts(f.c).isEmpty())
    }
    private fun reconfiguration() {
        val f = Fixture("aba")
        f.bind(); f.start()
        val old = f.selected()
        val staleRoutes = listOf(f.route(f.x))
        NativeStore.setWidgetVin(f.c, 1, f.y)
        f.rejects(old, "real VIN reconfiguration before another poll")
        val y = f.selected(f.y)
        NativeStore.setWidgetVin(f.c, 1, f.x)
        f.rejects(old, "real X to Y to X")
        f.rejects(y, "removed Y")
        val returned = f.selected()
        check(returned.selectionVersion != old.selectionVersion)
        check(!MonitorIdentity.authorized(f.c, returned.accountTicket, "messages"))
        val other = MonitorIdentity.widget(f.c, f.route(f.y))!!
        check(!MonitorIdentity.authorized(f.c, other, "unregistered VIN"))
        NativeStore.setWidgetVin(f.c, 1, f.y)
        MonitorIdentity.refreshWidgets(f.c, staleRoutes)
        f.rejects(returned, "stale polling snapshot after reconfiguration")
        check(MonitorIdentity.pollingVehicles(f.c).none { it.vin == f.x })
        // A layout-only edit must preserve an in-flight vehicle ticket.
        f.start()
        val stable = f.selected(f.y)
        NativeStore.setWidgetFor(f.c, 1, "dark", "1")
        check(MonitorIdentity.currentVehicle(f.c, stable))
    }
    private fun resetAndFallback() {
        val f = Fixture("reset")
        f.bind(vin = f.y); f.start()
        val old = f.selected(f.y)
        NativeStore.clearWidgetConfig(f.c, 1)
        f.rejects(old, "reset to follow current")
        check(f.selected().vin == f.x)
        NativeStore.setWidgetVin(f.c, 0, f.y)
        val global = f.selected(f.y)
        NativeStore.clearWidgetConfig(f.c, 0)
        f.rejects(global, "clear global VIN fallback")
        check(f.selected().vin == f.x)
    }
    private fun coldStart() {
        val f = Fixture("cold", publish = false)
        f.bind()
        CouiAccountRetention.coldPublish = true
        f.start() // First call must initialize canonical state before reading its accounts.
        val t = f.selected()
        check(MonitorIdentity.currentVehicle(f.c, t)) { "first refresh lost widget authority during cold initialization" }
        check(MonitorIdentity.accounts(f.c).isEmpty())
    }
    private fun manual() {
        val f = Fixture("manual")
        MonitorIdentity.refreshWidgets(f.c, listOf(f.route(f.x)), true)
        val current = f.selected()
        check(MonitorIdentity.currentVehicle(f.c, current))
        NativeStore.clearWidgetConfig(f.c, 0)
        check(MonitorIdentity.currentVehicle(f.c, current)) { "widget reset must not revoke independent manual current source" }
        MonitorIdentity.refreshWidgets(f.c, emptyList(), false)
        f.rejects(current, "manual temporary source ends at next automatic refresh")
        MonitorIdentity.refreshWidgets(f.c, listOf(f.route(f.y)), true)
        check(MonitorIdentity.pollingVehicles(f.c).isEmpty()) { "manual input cannot grant a non-current, unbound VIN" }
    }
    private fun concurrentPublication() {
        val f = Fixture("concurrent")
        f.bind(); f.start()
        val old = f.selected()
        val published = CountDownLatch(1)
        val release = CountDownLatch(1)
        SharedPreferences.onApply = Runnable {
            check(Thread.holdsLock(NativeStore.LOCK))
            // A separate thread must still enter GATE while the settings publication is held.
            published.countDown()
            check(release.await(5, TimeUnit.SECONDS))
        }
        val worker = thread {
            NativeStore.setWidgetVin(f.c, 1, f.y)
        }
        check(published.await(5, TimeUnit.SECONDS))
        try { f.rejects(old, "response after preferences publication") }
        finally { SharedPreferences.onApply = null; release.countDown(); worker.join(5000) }
        check(!worker.isAlive) { "widget publication must not hold GATE while applying settings" }
        check(f.selected(f.y).vin == f.y)
    }
}
