package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.SharedPreferences
import io.github.lswlc33.zeehowebnext.WidgetTheme.Size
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
            "studio" -> studioSettings()
            else -> { studioSettings(); deletion(); reconfiguration(); resetAndFallback(); coldStart(); manual(); concurrentPublication() }
        }
        println("PASS widget authority: real onDeleted/setWidgetFor/clearWidgetConfig, immediate stale rejection, ABA, cold start, manual source, serialized publication")
    }
    private fun studioSettings() {
        val f = Fixture("studio")
        f.bind(); f.start()
        val c = f.c
        val ticket = f.selected()
        val prefs = c.getSharedPreferences("webnext_native", 0)
        fun stats(id: Int, size: String, charging: Boolean = false) = NativeStore.widgetStats(c, id, size, charging)
        fun config(size: Size) = BaseWidget.configFor(c, 1, size)
        fun layout(size: Size) = config(size).layout(size)
        val beforeHidden = Size.values().associateWith { config(it) }
        val retired = listOf("widget_show_name", "widget_show_time", "widget_time_mode", "widget_studio_statsHidden",
            "widget_showName", "widget_showTime", "widget_timeMode", "widget_statsHidden")
        for (suffix in listOf("", "_1")) {
            prefs.edit().putBoolean("widget_show_name$suffix", false).putBoolean("widget_show_time$suffix", false)
                .putInt("widget_time_mode$suffix", 2).putBoolean("widget_studio_statsHidden$suffix", true)
                .putString("widget_showName$suffix", "0").putString("widget_showTime$suffix", "0")
                .putString("widget_timeMode$suffix", "1").putString("widget_statsHidden$suffix", "1").apply()
        }
        prefs.edit().putString("widget_stats_4x2_v1_1", "range,chargeCount")
            .putString("widget_stats_charging_v1", "power,fullMin,current,charged,batteryTemp,fullAt")
            .putString("widget_showName_2", "0").putBoolean("widget_unrelated", true).apply()
        val old = prefs.all
        for (id in 0..1) for (field in listOf("showName", "showTime", "timeMode", "statsHidden")) {
            NativeStore.setWidgetFor(c, id, field, if (field.startsWith("show")) "1" else "0")
        }
        check(prefs.all == old) { "retired display options must reject writes" }
        check(beforeHidden.all { (size, before) -> before.sameSettings(config(size)) })
        check(config(Size.S2).name == "Synthetic:${f.x}")
        check(layout(Size.W4x2).slots == 2 && layout(Size.W4x4).slots == 6)
        check(stats(1, "1x1").isEmpty())
        check(layout(Size.S1).slots == 0 && layout(Size.S2).slots == 1)
        check(listOf(Size.S1, Size.S2).none { layout(it).art || layout(it).controls })
        check(listOf(Size.W4x2, Size.W4x4).all { layout(it).art && layout(it).controls })
        check(stats(1, "2x2") == listOf("total") && stats(1, "2x2", true) == listOf("fullMin"))
        check(stats(1, "4x2") == listOf("remaining", "chargeCount"))
        check(stats(1, "4x4", true) == listOf("power", "fullMin", "current", "charged", "batteryTemp", "fullAt"))
        check(prefs.all == old) { "reading a legacy range must not rewrite it" }
        val beforeGoals = Size.values().associateWith { config(it) }
        prefs.edit().putInt("widget_studio_tripKm", 80).putInt("widget_studio_reserveKm", 10)
            .putInt("widget_studio_tripKm_1", 40).putInt("widget_studio_reserveKm_1", 5).apply()
        check(beforeGoals.all { (size, before) -> before.sameSettings(config(size)) })
        val retiredGoals = prefs.all
        for (id in 0..1) for (field in listOf("tripKm", "reserveKm")) {
            NativeStore.setWidgetFor(c, id, field, "20")
        }
        check(retiredGoals == prefs.all) { "retired trip fields must reject writes" }
        for (field in WidgetStats.ALL.filterNot { it.retired }) {
            check(WidgetStats.resolve(listOf(field.id), 1).single() == field) { field.id }
        }
        for (style in listOf("garage", "digital", "controls", "line")) {
            prefs.edit().putString("widget_studio_mediumStyle", style)
                .putString("widget_studio_largeStyle", style).apply()
            val legacy = prefs.all
            check(layout(Size.W4x2).art == (style == "garage"))
            check(layout(Size.W4x4).art == (style == "garage" || style == "line"))
            for (size in listOf(Size.W4x2, Size.W4x4)) {
                check(layout(size).controls == (style == "garage" || style == "controls"))
            }
            check(prefs.all == legacy)
        }
        prefs.edit().putBoolean("widget_studio_showArt", false)
            .putString("widget_studio_smallStyle_1", "controls")
            .putString("widget_studio_mediumStyle_1", "garage").apply()
        check(!layout(Size.W4x4).art && !layout(Size.W4x2).art && layout(Size.W4x2).controls)
        check(!layout(Size.S2).controls)
        val global = mapOf("mediumArt" to "1", "largeArt" to "1", "mediumControls" to "0", "largeControls" to "1",
            "accent" to "mint")
        global.forEach { (field, value) -> NativeStore.setWidgetFor(c, 0, field, value) }
        check(!layout(Size.W4x2).art && layout(Size.W4x2).controls) // legacy instance wins over global
        check(layout(Size.W4x4).art && layout(Size.W4x4).controls)
        prefs.edit().putBoolean("widget_studio_showArt_1", false).apply()
        check(!layout(Size.W4x4).art && layout(Size.W4x4).controls)
        val legacy = prefs.all
        NativeStore.setWidgetFor(c, 1, "showArt", "1")
        NativeStore.setWidgetFor(c, 1, "mediumStyle", "digital")
        check(legacy == prefs.all) { "legacy settings must remain read-only" }
        for ((family, size) in listOf("medium" to Size.W4x2, "large" to Size.W4x4)) {
            val other = if (size == Size.W4x2) Size.W4x4 else Size.W4x2
            val untouched = config(other)
            for (art in listOf("1", "0")) for (controls in listOf("1", "0")) {
                val before = config(size)
                NativeStore.setWidgetFor(c, 1, family + "Art", art)
                NativeStore.setWidgetFor(c, 1, family + "Controls", controls)
                val after = config(size)
                check(before.sameSettings(after) == (before.layout(size) == after.layout(size)))
                check(untouched.sameSettings(config(other)))
                val result = after.withName("Preview").layout(size)
                check(result.art == (art == "1") && result.controls == (controls == "1"))
                check(result.slots == if (size == Size.W4x2) 2 else 6)
            }
        }
        check(NativeStore.widgetAccent(c, 1) == "mint")
        check(NativeStore.setWidgetStats(c, 0, "2x2", false, listOf("remaining")))
        check(NativeStore.setWidgetStats(c, 0, "2x2", true, listOf("current")))
        check(NativeStore.setWidgetStats(c, 1, "2x2", true, listOf("power")))
        check(!NativeStore.setWidgetStats(c, 1, "2x2", true, listOf("soh")))
        check(!NativeStore.setWidgetStats(c, 1, "2x2", true, listOf("today", "total")))
        check(!NativeStore.setWidgetStats(c, 2, "2x2", false, listOf("today")))
        check(stats(1, "2x2") == listOf("remaining") && stats(1, "2x2", true) == listOf("power"))
        check(old.all { prefs.all[it.key] == it.value })
        check(MonitorIdentity.currentVehicle(c, ticket))
        NativeStore.clearWidgetConfig(c, 1)
        check(stats(1, "2x2", true) == listOf("current"))
        check(layout(Size.W4x2).art && !layout(Size.W4x2).controls)
        check(layout(Size.W4x4).art && layout(Size.W4x4).controls)
        check(prefs.all.keys.none { it.startsWith("widget_studio_") && it.endsWith("_1") })
        check(retired.all { prefs.contains(it) && !prefs.contains(it + "_1") })
        check(prefs.getInt("widget_studio_tripKm", 0) == 80 && prefs.getInt("widget_studio_reserveKm", 0) == 10)
        NativeStore.setWidgetFor(c, 1, "accent", "blue")
        NativeStore.clearWidgetConfig(c, 0)
        check(NativeStore.widgetAccent(c, 1) == "blue" && NativeStore.widgetAccent(c, 0) == "auto")
        check(retired.none { prefs.contains(it) })
        check(prefs.getString("widget_showName_2", "") == "0" && prefs.getBoolean("widget_unrelated", false))
        check(listOf(Size.W4x2, Size.W4x4).all { layout(it).art && layout(it).controls })
        check(prefs.all.keys.none { it.startsWith("widget_studio_") && !it.endsWith("_1") })
        check(stats(1, "2x2") == listOf("total") && stats(1, "2x2", true) == listOf("fullMin"))
        println("PASS widget studio: fixed display, scoped legacy reset, independent toggles, scalar + slot inheritance, legacy retention, projection and reset")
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
        check(BaseWidget.configFor(f.c, 1, Size.W4x2).name == "Synthetic:${f.y}")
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
