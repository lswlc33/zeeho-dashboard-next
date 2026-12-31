package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.util.concurrent.atomic.AtomicLong
import java.util.function.LongSupplier

/** Synthetic principals only. Continuity never grants ownership or revives callback tickets. */
internal class NotificationAuthorityScenario(label: String) {
    val c = Context("synthetic-notification-" + label)
    val a = CouiAccount("synthetic-source-A", "synthetic-token-A", "synthetic-uid-A")
    val b = CouiAccount("synthetic-source-B", "synthetic-token-B", "synthetic-uid-B")
    val vin = "synthetic-continuous-vin"
    fun publish(active: String = a.id, accounts: List<CouiAccount> = listOf(a),
                members: Map<String, List<String>> = accounts.associate { it.id to listOf(vin) }) {
        val snapshot = CouiAccountStorage.Snapshot(active, accounts,
            accounts.map { CouiAccountRetention.verified(it, members[it.id].orEmpty()) },
            accounts.flatMap { account -> members[account.id].orEmpty().map { Car(account.id, it, "Synthetic", true) } })
        CouiAccountRetention.latest = snapshot
        MonitorIdentity.published(c, snapshot)
    }
    fun selected() = MonitorIdentity.pollingVehicles(c).single()
    fun version() = MonitorIdentity.notificationVersion(c, selected()).also { check(it.isNotBlank()) }
    fun restart() {
        val prefs = c.getSharedPreferences("monitor_grants_v1", Context.MODE_PRIVATE)
        val snapshot = CouiAccountRetention.latest ?: error("missing synthetic canonical snapshot")
        MonitorIdentity::class.java.getDeclaredField("states").also { field ->
            field.isAccessible = true
            (field.get(null) as MutableMap<*, *>).clear()
        }
        check(c.getSharedPreferences("monitor_grants_v1", Context.MODE_PRIVATE) === prefs)
        MonitorIdentity.published(c, snapshot)
    }
    fun stale(ticket: MonitorIdentity.VehicleTicket, reason: String) {
        check(!MonitorIdentity.authorized(c, ticket, "late-response")) { reason + ": old callback ticket remains authorised" }
        check(!MonitorIdentity.currentVehicle(c, ticket)) { reason + ": old selected ticket remains current" }
        check(MonitorIdentity.notificationVersion(c, ticket).isEmpty()) { reason + ": old ticket can read physical phase" }
        var effects = 0
        check(!MonitorIdentity.commitIfAuthorized(c, ticket, Runnable { effects++ })) { reason + ": old callback committed" }
        check(!MonitorIdentity.commitVehicle(c, ticket, Runnable { effects++ }) && effects == 0) { reason + ": stale callback produced an effect" }
    }
}

object NotificationAuthorityTest {
    @JvmStatic fun main(args: Array<String>) {
        val saved = CouiAccountRetention.latest
        val enabled = NativeStore.enabled
        val removing = CouiAccountRetention.removing.toSet()
        val clockField = MonitorIdentity::class.java.getDeclaredField("clockSource").also { it.isAccessible = true }
        val savedClock = clockField.get(null)
        val clock = AtomicLong(1_800_000_000_000L)
        val failures = mutableListOf<String>()
        var passed = 0
        fun scenario(name: String, body: NotificationAuthorityScenario.() -> Unit) {
            NativeStore.enabled = true
            CouiAccountRetention.removing.clear()
            clock.set(1_800_000_000_000L)
            try {
                NotificationAuthorityScenario(name).body()
                passed++
                println("PASS notification authority: " + name)
            } catch (failure: Throwable) {
                failures += name + ": " + failure.message
                println("FAIL notification authority: " + failures.last())
            }
        }
        try {
            clockField.set(null, LongSupplier { clock.get() })
            scenario("cold restart preserves exact grants and invalidates old tickets") {
                publish(a.id, listOf(a, b)); publish(b.id, listOf(a, b)); publish(a.id, listOf(a, b))
                val old = selected()
                val initial = version()
                val grants = MonitorIdentity.accounts(c).associate { it.accountId to it.expiresAt }
                val prefs = c.getSharedPreferences("monitor_grants_v1", Context.MODE_PRIVATE)
                val leases = prefs.getString("leases", "")
                clock.addAndGet(5_000)
                restart()
                check(version() == initial) { "unchanged canonical authority lost physical phase on restart" }
                check(MonitorIdentity.accounts(c).associate { it.accountId to it.expiresAt } == grants) { "restart renewed or dropped a canonical grant" }
                check(prefs.getString("leases", "") == leases && NativeStore.enabled) { "restart changed background authority" }
                stale(old, "cold restart")
                val restored = selected()
                clock.addAndGet(5_000)
                restart()
                check(version() == initial) { "second restart changed continuous phase" }
                stale(old, "second restart"); stale(restored, "second restart")
            }
            scenario("overlapping A B A and removal handoff keep physical continuity") {
                publish(a.id, listOf(a, b))
                val old = selected(); val initial = version()
                publish(b.id, listOf(a, b))
                check(selected().ownerId == b.id && version() == initial)
                check(!MonitorIdentity.currentVehicle(c, old) && MonitorIdentity.notificationVersion(c, old).isEmpty())
                publish(a.id, listOf(a, b))
                check(version() == initial && !MonitorIdentity.currentVehicle(c, old))
                publish(b.id, listOf(b))
                check(version() == initial) { "removing one source discarded a continuous authorised successor" }
                stale(old, "removed predecessor")
                restart()
                check(version() == initial) { "handoff continuity did not persist" }
            }
            scenario("sole credential rotation and credential ABA break continuity") {
                publish(); val old = selected(); val initial = version()
                val rotated = a.copy(token = "synthetic-replacement-token")
                publish(a.id, listOf(rotated))
                val replacement = selected(); val replacementVersion = version()
                check(replacementVersion != initial) { "credential rotation reused physical authority" }
                stale(old, "credential rotation")
                publish()
                check(version() != replacementVersion && version() != initial) { "credential ABA resurrected an old phase" }
                stale(old, "credential ABA"); stale(replacement, "credential ABA")
                restart(); stale(old, "credential ABA restart")
            }
            scenario("cold credential replacement cannot restore persisted cohort") {
                publish(); val old = selected(); val initial = version()
                val rotated = a.copy(token = "synthetic-cold-replacement")
                CouiAccountRetention.latest = CouiAccountStorage.Snapshot(rotated.id, listOf(rotated),
                    listOf(CouiAccountRetention.verified(rotated, listOf(vin))), listOf(Car(rotated.id, vin, "Synthetic", true)))
                restart()
                check(version() != initial) { "changed stored credentials restored a previous cohort" }
                stale(old, "cold credential rotation")
            }
            scenario("last source removal and rebind break continuity across restart") {
                publish(); val old = selected(); val initial = version()
                CouiAccountRetention.removing.add(a.id); MonitorIdentity.removing(c, a.id)
                check(MonitorIdentity.pollingVehicles(c).isEmpty())
                stale(old, "last source removal")
                publish("", emptyList()); restart()
                CouiAccountRetention.removing.remove(a.id); publish()
                val rebound = version()
                check(rebound != initial) { "rebind inherited removed physical authority" }
                stale(old, "rebind"); restart()
                check(version() == rebound); stale(old, "rebind restart")
            }
            scenario("membership ABA breaks continuity across restart") {
                publish(); val old = selected(); val initial = version()
                publish(members = mapOf(a.id to emptyList()))
                check(MonitorIdentity.pollingVehicles(c).isEmpty()); stale(old, "membership removed")
                restart(); publish()
                val rebound = version()
                check(rebound != initial) { "membership ABA restored removed physical phase" }
                stale(old, "membership ABA"); restart()
                check(version() == rebound); stale(old, "membership ABA restart")
            }
            scenario("disabled background restart and reenable isolate prior tickets") {
                publish(); val old = selected(); val initial = version()
                NativeStore.enabled = false; MonitorIdentity.backgroundChanged(c, false)
                check(MonitorIdentity.pollingVehicles(c).isEmpty()); stale(old, "background disabled")
                restart(); check(MonitorIdentity.pollingVehicles(c).isEmpty())
                NativeStore.enabled = true; MonitorIdentity.backgroundChanged(c, true)
                val renewed = version()
                check(renewed != initial) { "background ABA restored old phase" }
                stale(old, "background reenabled"); restart()
                check(version() == renewed); stale(old, "background ABA restart")
            }
            scenario("cold clock rollback before persistence breaks continuity") {
                publish(); val old = selected(); val initial = version()
                clock.addAndGet(-1); restart()
                check(version() != initial) { "clock rollback restored persisted phase" }
                stale(old, "cold clock rollback")
            }
            scenario("cold rollback after later publication breaks continuity") {
                publish(); val old = selected(); val initial = version()
                clock.addAndGet(60_000); publish()
                clock.addAndGet(-30_000); restart()
                check(version() != initial) { "rollback behind latest persisted publication reused an earlier notification cohort" }
                stale(old, "cold rollback behind latest publication")
            }
            println("Notification authority results: " + passed + " passed, " + failures.size + " failed")
            check(failures.isEmpty()) { failures.joinToString("; ") }
        } finally {
            clockField.set(null, savedClock)
            NativeStore.enabled = enabled
            CouiAccountRetention.latest = saved
            CouiAccountRetention.removing.clear(); CouiAccountRetention.removing.addAll(removing)
        }
    }
}
