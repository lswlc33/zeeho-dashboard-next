package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Invented identities only. Exercises complete production persistence and acceptance paths. */
object StatusProjectionTest {
    private var checks = 0
    private fun expect(value: Boolean, why: String) { checks++; if (!value) throw AssertionError(why) }
    private class Fixture(val label: String) {
        val c = Context("synthetic-status-projection-" + label)
        val a = CouiAccount("synthetic-owner-A-" + label, "synthetic-token-A", "synthetic-uid-A")
        var b = CouiAccount("synthetic-viewer-B-" + label, "synthetic-token-B", "synthetic-uid-B")
        val vin = "SYNTHETIC-SHARED-VIN-" + label
        val other = "SYNTHETIC-OTHER-VIN-" + label
        var members = mapOf(a.id to listOf(vin), b.id to listOf(vin, other))
        var accounts = listOf(b, a)
        var aShared = false
        var bShared = true
        init {
            // Enable the production setting before State initializes; no background behavior is faked.
            c.getSharedPreferences("webnext_native", 0).edit().putBoolean("background", true).apply()
            publish(a); publish(b); route(b)
            expect(selected().ownerId == a.id, "owned A remains elected while shared B is current")
        }
        fun publish(active: CouiAccount) {
            val snapshot = CouiAccountStorage.Snapshot(active.id, accounts,
                accounts.map { CouiAccountRetention.verified(it, members[it.id].orEmpty()) },
                accounts.flatMap { account -> members[account.id].orEmpty().map { target ->
                    Car(account.id, target, "Synthetic " + account.id, if (account.id == a.id) aShared else bShared && target == vin)
                } })
            CouiAccountRetention.latest = snapshot
            MonitorIdentity.published(c, snapshot)
        }
        fun route(account: CouiAccount, target: String = vin): NativeStore.Session {
            val rows = JSONArray()
            for (v in members[account.id].orEmpty()) rows.put(JSONObject().put("vin", v)
                .put("name", "Synthetic " + account.id).put("accountId", account.id)
                .put("token", account.token).put("uid", account.userid))
            return NativeStore.updateSessionV2(c, JSONObject().put("accountId", account.id)
                .put("token", account.token).put("uid", account.userid).put("vin", target)
                .put("name", "Synthetic " + account.id).put("vehicles", rows))
        }
        fun selected() = MonitorIdentity.pollingVehicles(c).single { it.vin == vin }
        fun physical(ticket: MonitorIdentity.VehicleTicket, soc: Int, at: Long, request: Long = at) {
            StatusFeed.apply(c, JSONObject().put("vehicleAt", at).put("vehicleRequestAt", request)
                .put("batteryAt", at).put("batteryRequestAt", request).put("soc", soc)
                .put("lock", 1).put("integral", 9999).put("msgTitle", "forbidden physical message"), ticket, AppLog.Scope())
        }
        fun account(account: CouiAccount, score: Int, unread: Int, at: Long) {
            val ticket = MonitorIdentity.accounts(c).single { it.accountId == account.id }
            StatusFeed.apply(c, JSONObject().put("msgAt", at).put("msgRequestAt", at)
                .put("noRead", unread).put("msgTitle", "message-" + account.id)
                .put("msgId", "id-" + account.id).put("integral", score), ticket, AppLog.Scope())
        }
        fun prefs(account: CouiAccount, target: String) = NativeStore.scopeSp(c,
            CouiAccountRetention.scopeKey(account.id, account.userid, target)).all
    }
    /** Block Android's local prefs apply after the page read/merge, then let a monitor commit. */
    private fun concurrentPageMonitor(now: Long, splitDomains: Boolean) {
        val f = Fixture(if (splitDomains) "concurrent-split-domains" else "concurrent-late-page")
        val ticket = f.selected()
        f.physical(ticket, 60, now)
        val page = f.route(f.a)
        val paused = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val local = f.c.getSharedPreferences("webnext_native", 0)
        val pageThread = Thread({
            try {
                val batteryAt = now + if (splitDomains) 12_000 else 8_000
                val batteryRequest = now + if (splitDomains) 11_000 else 6_000
                StatusFeed.apply(f.c, JSONObject().put("vehicleAt", now + 8_000).put("vehicleRequestAt", now + 6_000)
                    .put("lock", 0).put("batteryAt", batteryAt).put("batteryRequestAt", batteryRequest).put("soc", 25),
                    page, false, false)
            } catch (t: Throwable) { failure.set(t) }
        }, "synthetic-page-commit")
        android.content.SharedPreferences.beforeApply = java.util.function.Consumer { prefs ->
            if (prefs === local && Thread.currentThread() === pageThread) {
                paused.countDown()
                check(resume.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "page commit was never released" }
            }
        }
        // Let the monitor finish its NativeStore reads before the page pauses while holding LOCK.
        CouiRangeStore.afterRangeRead = Runnable {
            pageThread.start()
            expect(paused.await(5, java.util.concurrent.TimeUnit.SECONDS), "page reached the real local persistence boundary")
        }
        try {
            f.physical(ticket, 90, now + 10_000, now + 9_000)
            expect(paused.count == 0L, "monitor commit interleaved with page persistence")
        } finally {
            CouiRangeStore.afterRangeRead = null
            resume.countDown()
            pageThread.join(5_000)
            android.content.SharedPreferences.beforeApply = null
        }
        expect(!pageThread.isAlive, "page and monitor commits finish without a lock cycle")
        failure.get()?.let { throw AssertionError("page commit failed", it) }
        val source = NativeStore.statusFor(f.c, ticket)
        expect(source.updatedAt == now + 10_000 && source.vehicleRequestAt == now + 9_000 && source.lock == 1,
            "interleaved page commit cannot roll back the newer vehicle domain")
        val expectedBatteryAt = now + if (splitDomains) 12_000 else 10_000
        val expectedBatteryRequest = now + if (splitDomains) 11_000 else 9_000
        expect(source.batteryAt == expectedBatteryAt && source.batteryRequestAt == expectedBatteryRequest
            && source.soc == if (splitDomains) 25 else 90,
            "interleaved commits preserve the newest battery domain independently")
        expect(NativeStore.status(f.c).soc == source.soc, "display reads the final elected source after concurrent commits")
    }
    private fun accountSurvivesRejectedSource(now: Long) {
        val f = Fixture("rejected-source-account")
        f.aShared = true
        f.publish(f.a)
        val viewer = f.route(f.a)
        val selected = f.selected()
        expect(selected.ownerId == f.a.id, "shared A is current before owned B publication")
        f.physical(selected, 60, now)
        val aBefore = f.prefs(f.a, f.vin)
        val bBefore = f.prefs(f.b, f.vin)
        StatusProjectionHooks.afterSource = Runnable {
            f.bShared = false
            f.publish(f.a)
        }
        try {
            StatusFeed.apply(f.c, JSONObject().put("vehicleAt", now + 8000).put("vehicleRequestAt", now + 8000)
                .put("batteryAt", now + 8000).put("batteryRequestAt", now + 8000).put("soc", 9)
                .put("msgAt", now + 8000).put("msgRequestAt", now + 8000).put("noRead", 7)
                .put("msgTitle", "valid viewer message").put("integral", 333), viewer, false, false)
        } finally { StatusProjectionHooks.afterSource = null }
        expect(f.selected().ownerId == f.b.id && !MonitorIdentity.currentVehicle(f.c, selected),
            "real canonical publication rejects captured source without changing viewer")
        expect(NativeStore.sameAccount(f.c, viewer) && NativeStore.sameVehicle(f.c, viewer),
            "viewer credentials and epochs stay legal across physical handoff")
        val local = NativeStore.localStatus(f.c)
        expect(local.noRead == 7 && local.msgTitle == "valid viewer message" && local.integral == 333
            && local.msgAt == now + 8000 && local.msgRequestAt == now + 8000,
            "source gate rejection preserves independent viewer message and score domains")
        expect(local.soc == -1 && f.prefs(f.a, f.vin) == aBefore && f.prefs(f.b, f.vin) == bBefore,
            "account fallback never revives rejected physical fields or source writes")
    }
    private fun pinnedBattery(now: Long) {
        val f = Fixture("pinned-battery")
        val ticket = MonitorIdentity.pollingVehicles(f.c).single { it.vin == f.other }
        fun apply(at: Long, data: JSONObject, request: Long = at): NativeStore.Status {
            StatusFeed.apply(f.c, data.put("batteryAt", at).put("batteryRequestAt", request), ticket, AppLog.Scope())
            return NativeStore.statusFor(f.c, ticket)
        }
        apply(now, JSONObject().put("soc", 80).put("remaining", 38).put("rangeMile", 40000)
            .put("batteryTemp", 27).put("soh", 92).put("chargeCount", 24).put("chargeDays", 3)
            .put("voltage", 73).put("voltageText", "73").put("current", 2).put("power", 146))
        val changed = apply(now + 1000, JSONObject().put("soc", 56).put("rangeMile", 21000))
        expect(changed.rangeMile == 21000 && changed.remaining.isNaN(),
            "new pinned meter is not hidden behind a previous derived range when derivation is absent")
        expect(changed.batteryTemp == 27.0 && changed.chargeCount == 24 && changed.chargeDays == 3,
            "omitted fields do not clear prior measurements")
        val late = apply(now + 2000, JSONObject().put("vehicleAt", now + 2000).put("lock", 1)
            .put("remaining", 99).put("rangeMile", JSONObject.NULL).put("batteryTemp", JSONObject.NULL)
            .put("chargeDays", 12), now)
        expect(late.lock == 1 && late.batteryTemp == 27.0 && late.rangeMile == 21000
            && late.remaining.isNaN() && late.chargeDays == 3, "new home cannot admit late battery or derived fields")
        val clear = JSONObject().put("soc", 54)
        for (key in listOf("batteryTemp", "soh", "chargeCount", "rangeMile", "remaining", "chargeDays",
            "voltage", "voltageText", "current", "power")) clear.put(key, JSONObject.NULL)
        val missing = apply(now + 3000, clear)
        expect(missing.soc == 54 && missing.batteryTemp.isNaN() && missing.soh.isNaN()
            && missing.chargeCount == -1 && missing.rangeMile == -1 && missing.remaining.isNaN()
            && missing.chargeDays == -1, "accepted battery nulls clear old values through persistence")
        expect(missing.voltage.isNaN() && missing.voltageText.isEmpty() && missing.current.isNaN()
            && missing.power == -1, "unknown electrical readings cannot fall back to stale voltage text")
        val zero = apply(now + 4000, JSONObject().put("rangeMile", 0).put("chargeCount", 0).put("remaining", 0))
        expect(zero.rangeMile == 0 && zero.chargeCount == 0 && zero.remaining == 0.0, "zero remains measured")
        expect(NativeStore.statusFor(f.c, f.selected()).soc == -1, "pinned update does not touch active car")
    }
    private fun restartProjection(now: Long) {
        val f = Fixture("widget-restart")
        f.members = mapOf(f.a.id to listOf(f.vin), f.b.id to listOf(f.other))
        f.publish(f.a)
        f.route(f.a)
        fun restart() {
            // Recreate process-local identity state, not the application’s persisted preferences.
            MonitorIdentity::class.java.getDeclaredField("states").also { field ->
                field.isAccessible = true
                (field.get(null) as MutableMap<*, *>).clear()
            }
            f.publish(f.a)
        }
        val before = f.selected()
        f.physical(before, 63, now)
        restart()
        expect(!MonitorIdentity.currentVehicle(f.c, before), "cold start never revives the old ticket")
        expect(NativeStore.statusFor(f.c, f.vin)?.soc == 63, "first offline widget redraw restores the same source")
        f.physical(before, 4, now + 1_000)
        expect(NativeStore.statusFor(f.c, f.selected()).soc == 63, "stale callback cannot overwrite restored data")
        restart()
        expect(NativeStore.statusFor(f.c, f.selected()).batteryAt == now, "re-reading a restored sample preserves its clock")
        f.members = f.members + (f.a.id to emptyList())
        f.publish(f.a)
        f.members = f.members + (f.a.id to listOf(f.vin))
        f.publish(f.a)
        expect(NativeStore.statusFor(f.c, f.selected()).soc == -1, "removing and re-adding the VIN breaks continuity")
        restart()
        expect(NativeStore.statusFor(f.c, f.selected()).soc == -1, "a later restart cannot restore pre-removal data")
    }
    @JvmStatic fun main(args: Array<String>) {
        val f = Fixture("current")
        val now = System.currentTimeMillis() - 20_000
        val first = f.selected()
        f.account(f.a, 101, 2, now)
        f.account(f.b, 202, 3, now)
        val viewer = NativeStore.vehicleSession(f.c, f.vin)!!
        val bBefore = f.prefs(f.b, f.vin)
        f.physical(first, 61, now)
        expect(NativeStore.statusFor(f.c, f.vin)?.soc == 61,
            "shared B VIN reads the actual selected A physical snapshot")
        val shown = NativeStore.status(f.c)
        expect(shown.soc == 61 && shown.updatedAt == now && shown.batteryAt == now,
            "current native snapshot advances from elected A while B route remains selected")
        expect(shown.integral == 202 && shown.noRead == 3 && shown.msgTitle == "message-" + f.b.id,
            "display joins current viewer B messages and integral, never elected A account data")
        expect(f.prefs(f.b, f.vin) == bBefore, "projection never copies A snapshot into B physical storage")
        expect(NativeStore.statusFor(f.c, viewer)?.soc == 61, "captured fixed widget viewer reads the selected legal source")
        // A message-only page update must not persist its displayed A physical data under B.
        StatusFeed.apply(f.c, JSONObject().put("msgAt", now + 1000).put("msgRequestAt", now + 1000)
            .put("noRead", 4).put("msgTitle", "B page message"), viewer, false, false)
        expect(f.prefs(f.b, f.vin) == bBefore, "message-only page merge never copies projected physical data")
        expect(NativeStore.localStatus(f.c).soc == -1 && NativeStore.status(f.c).soc == 61,
            "raw page state remains independent of physical display projection")
        expect(NativeStore.status(f.c).noRead == 4 && NativeStore.status(f.c).msgTitle == "B page message",
            "newer viewer page message wins independently over older monitor message")
        expect(NativeStore.statusFor(f.c, first).integral == -1, "physical source never stores account integral")
        expect(NativeStore.accountIntegral(f.c) == 202, "integral follows viewer account independent of vehicle source")
        f.physical(first, 70, now + 2000)
        f.physical(first, 9, now + 3000, now)
        expect(NativeStore.status(f.c).soc == 70, "late physical request cannot replace newer accepted clock")
        f.route(f.b, f.other)
        expect(NativeStore.statusFor(f.c, viewer) == null, "captured viewer vehicle epoch expires on current car switch")
        val rebound = NativeStore.vehicleSession(f.c, f.vin)!!
        expect(NativeStore.statusFor(f.c, rebound)?.soc == 70, "fixed legal VIN can read elected source after rebinding current epoch")
        f.route(f.b)
        expect(NativeStore.statusFor(f.c, viewer) == null, "A to B to A route cycle never revives old viewer epoch")
        // A keeps credentials/history, but loses current VIN membership. B becomes the new source.
        f.members = f.members + (f.a.id to emptyList())
        f.publish(f.b)
        val next = f.selected()
        expect(next.ownerId == f.b.id, "membership withdrawal changes the real election")
        expect(NativeStore.status(f.c).soc == -1, "old A source is unreadable immediately after source change")
        f.physical(first, 8, now + 4000)
        expect(f.prefs(f.a, f.vin)["soc"] == 70, "late old elected ticket cannot mutate previous source storage")
        expect(NativeStore.statusFor(f.c, first).soc == -1, "revoked elected ticket cannot read retained old physical storage")
        f.physical(next, 45, now + 5000)
        expect(NativeStore.status(f.c).soc == 45, "new B source advances normally")
        // Revoke viewer membership with native route prefs intentionally stale.
        f.members = f.members + (f.b.id to listOf(f.other))
        f.publish(f.b)
        expect(NativeStore.statusFor(f.c, f.vin) == null && NativeStore.status(f.c).soc == -1,
            "viewer membership withdrawal masks physical data before native route synchronization")
        // Re-add the exact owner and credentials: membership/selection receipts must still rotate.
        f.members = f.members + (f.a.id to listOf(f.vin)) + (f.b.id to listOf(f.vin, f.other))
        f.publish(f.b); f.route(f.b)
        expect(f.selected().ownerId == f.a.id && NativeStore.status(f.c).soc == -1,
            "re-added same credentials cannot resurrect previous A membership sample")
        f.physical(first, 7, now + 6000)
        expect(NativeStore.status(f.c).soc == -1, "old receipt remains rejected after delete and re-add")
        f.physical(f.selected(), 33, now + 7000)
        expect(NativeStore.status(f.c).soc == 33, "fresh re-added source sample advances display")
        val g = Fixture("credential")
        val old = g.selected()
        g.physical(old, 55, now)
        g.b = g.b.copy(token = "synthetic-replaced-token-B")
        g.accounts = listOf(g.b, g.a); g.publish(g.b)
        expect(NativeStore.status(g.c).soc == -1 && NativeStore.statusFor(g.c, g.vin) == null,
            "stale viewer credentials cannot read another legal source")
        val h = Fixture("page-clock")
        val hSource = h.selected()
        h.physical(hSource, 60, now)
        val hPage = h.route(h.a)
        StatusFeed.apply(h.c, JSONObject().put("vehicleAt", now + 5000).put("vehicleRequestAt", now + 5000)
            .put("batteryAt", now + 5000).put("batteryRequestAt", now + 5000).put("soc", 81), hPage, false, false)
        h.physical(hSource, 7, now + 6000, now + 4000)
        expect(NativeStore.status(h.c).soc == 81, "older monitor request cannot overwrite a newer page sample from the same source")
        expect(NativeStore.statusFor(h.c, hSource).batteryRequestAt == now + 5000,
            "source storage preserves page request clock for monitor late response rejection")
        h.physical(hSource, 90, now + 7000)
        StatusFeed.apply(h.c, JSONObject().put("vehicleAt", now + 8000).put("vehicleRequestAt", now + 6000)
            .put("batteryAt", now + 8000).put("batteryRequestAt", now + 6000).put("soc", 9), hPage, false, false)
        expect(NativeStore.status(h.c).soc == 90 && NativeStore.statusFor(h.c, hSource).soc == 90,
            "older page request cannot overwrite a newer monitor sample from the same source")
        concurrentPageMonitor(now, false)
        concurrentPageMonitor(now, true)
        accountSurvivesRejectedSource(now)
        pinnedBattery(now)
        restartProjection(now)
        println("production NativeStore + StatusFeed + MonitorIdentity: " + checks + " assertions passed")
    }
}
