package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONObject

/** Real identity, real persisted event rows and exact production charge-event caller. */
object NotificationRestartTest {
    private fun row(f: NotificationAuthorityScenario, t: MonitorIdentity.VehicleTicket, kind: String) =
        JSONObject(NativeStore.scopeSp(f.c, t.vehicleKey).getString("mn_event_" + kind, "")!!)
    private fun phase(f: NotificationAuthorityScenario) = f.c.getSharedPreferences("monitor_charge_" + Notify.digest(f.vin), 0)
    private fun sends(kind: String) = Notify.sends[kind] ?: 0
    private fun rejectOld(f: NotificationAuthorityScenario, old: MonitorIdentity.VehicleTicket, kind: String, at: Long) {
        f.stale(old, "real PendingEvents restart")
        val stored = NativeStore.scopeSp(f.c, old.vehicleKey).getString("mn_event_" + kind, "")
        val charge = phase(f).all.toMap()
        var submissions = 0
        check(PendingEvents.chargePhase(f.c, old, 0, at, -1) == Int.MIN_VALUE) { "old ticket changed physical phase" }
        PendingEvents.raise(f.c, old, kind, at, JSONObject().put("synthetic", true))
        PendingEvents.forget(f.c, old, kind)
        check(!PendingEvents.attempt(f.c, old, kind) { submissions++; true } && submissions == 0)
        check(NativeStore.scopeSp(f.c, old.vehicleKey).getString("mn_event_" + kind, "") == stored)
        check(phase(f).all == charge) { "stale ticket mutated physical phase preferences" }
    }
    @JvmStatic fun main(args: Array<String>) {
        val failures = mutableListOf<String>()
        var passed = 0
        fun scenario(name: String, body: NotificationAuthorityScenario.() -> Unit) {
            NativeStore.enabled = true; NativeStore.notifyEnabled = true
            AppState.foreground = false; Notify.channelOpen = true; Notify.sends.clear()
            CouiAccountRetention.removing.clear()
            try {
                NotificationAuthorityScenario("real-events-" + name).body()
                passed++; println("PASS real notification restart: " + name)
            } catch (failure: Throwable) {
                failures += name + ": " + failure.message
                println("FAIL real notification restart: " + failures.last())
            }
        }
        for (charge in listOf(1, 2)) for (disposition in listOf("submitted", "suppressed", "pending")) {
            val kind = if (charge == 1) PendingEvents.START else PendingEvents.FULL
            scenario("charge=" + charge + " " + disposition + " survives repeated cold restart") {
                publish(a.id, listOf(a, b)); publish(b.id, listOf(a, b)); publish(a.id, listOf(a, b))
                val old = selected(); val authority = version()
                val grants = MonitorIdentity.accounts(c).associate { it.accountId to it.expiresAt }
                val canonical = CouiAccountRetention.latest
                val grantPrefs = c.getSharedPreferences("monitor_grants_v1", 0)
                val leases = grantPrefs.getString("leases", "")
                val sampleAt = System.currentTimeMillis() - 20_000
                NativeStore.notifyEnabled = disposition != "suppressed"
                Notify.channelOpen = disposition != "pending"
                Notify.observe(c, old, charge, sampleAt)
                val original = row(this, old, kind)
                check(original.getString("state") == disposition) { "initial event did not reach expected disposition" }
                val physical = phase(this); val event = physical.getString("event", "")!!
                check(event.isNotBlank() && original.getString("chargeVersion") == event)
                val initialSends = if (disposition == "submitted") 1 else 0
                check(sends(kind) == initialSends) { "initial publisher count mismatch" }
                NativeStore.notifyEnabled = true; Notify.channelOpen = true
                restart()
                check(CouiAccountRetention.latest === canonical && NativeStore.enabled) { "restart changed canonical accounts/background" }
                check(c.getSharedPreferences("monitor_grants_v1", 0) === grantPrefs && phase(this) === physical)
                check(grantPrefs.getString("leases", "") == leases && MonitorIdentity.accounts(c).associate { it.accountId to it.expiresAt } == grants)
                check(version() == authority)
                rejectOld(this, old, kind, sampleAt + 5_000)
                val restored = selected()
                Notify.observe(c, restored, charge, sampleAt + 5_000)
                val after = row(this, restored, kind)
                check(physical.getString("event", "") == event) { "same charge became a new physical event after restart" }
                for (key in listOf("at", "until")) check(after.getLong(key) == original.getLong(key)) { "restart renewed original event " + key }
                for (key in listOf("chargeVersion", "version")) check(after.getString(key) == original.getString(key)) { "restart recreated event " + key }
                val expectedState = if (disposition == "pending") "revoked" else disposition
                check(after.getString("state") == expectedState) { "restart replayed or revived an old event" }
                check(sends(kind) == initialSends) { "ongoing charge re-submitted a physical event" }
                restart(); rejectOld(this, old, kind, sampleAt + 10_000); rejectOld(this, restored, kind, sampleAt + 10_000)
                Notify.observe(c, selected(), charge, sampleAt + 10_000)
                check(physical.getString("event", "") == event && sends(kind) == initialSends)
                check(row(this, selected(), kind).toString() == after.toString()) { "second restart changed event tombstone" }
            }
        }
        scenario("handoff plus cold restart keeps physical event out of successor account") {
            publish(a.id, listOf(a, b))
            val old = selected(); val at = System.currentTimeMillis() - 20_000
            Notify.observe(c, old, 1, at)
            val authority = version(); val event = phase(this).getString("event", "")
            val aRow = row(this, old, PendingEvents.START).toString()
            publish(b.id, listOf(a, b)); restart()
            val successor = selected()
            check(successor.ownerId == b.id && version() == authority)
            Notify.observe(c, successor, 1, at + 5_000)
            check(sends(PendingEvents.START) == 1 && phase(this).getString("event", "") == event)
            check(!NativeStore.scopeSp(c, successor.vehicleKey).contains("mn_event_" + PendingEvents.START)) { "source handoff invented a second physical start" }
            check(row(this, old, PendingEvents.START).toString() == aRow)
            rejectOld(this, old, PendingEvents.START, at + 10_000)
        }
        scenario("new physical transitions still produce start full and next start") {
            publish(); val at = System.currentTimeMillis() - 20_000
            Notify.observe(c, selected(), 1, at)
            val firstEvent = phase(this).getString("event", "")
            restart(); Notify.observe(c, selected(), 1, at + 2_000)
            check(sends(PendingEvents.START) == 1)
            Notify.observe(c, selected(), 2, at + 4_000)
            val fullEvent = phase(this).getString("event", "")
            check(fullEvent != firstEvent && sends(PendingEvents.FULL) == 1)
            restart(); Notify.observe(c, selected(), 2, at + 6_000)
            check(sends(PendingEvents.FULL) == 1)
            Notify.observe(c, selected(), 1, at + 8_000)
            check(phase(this).getString("event", "") != fullEvent && sends(PendingEvents.START) == 2)
            check(row(this, selected(), PendingEvents.START).getLong("at") == at + 8_000)
            check(!NativeStore.scopeSp(c, selected().vehicleKey).contains("mn_event_" + PendingEvents.FULL))
        }
        println("Real notification restart results: " + passed + " passed, " + failures.size + " failed")
        check(failures.isEmpty()) { failures.joinToString("; ") }
    }
}
