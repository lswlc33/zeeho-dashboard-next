package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.util.concurrent.atomic.AtomicLong
import java.util.function.LongSupplier

/** Executes real publication/prune/revocation paths; only canonical storage is synthetic. */
object RevocationTest {
 @JvmStatic fun main(args: Array<String>) {
  val clock = AtomicLong(10_000_000)
  MonitorIdentity::class.java.getDeclaredField("clockSource").also { it.isAccessible=true; it.set(null,LongSupplier { clock.get() }) }
  val c = Context("synthetic-revocation-root")
  val a = CouiAccount("synthetic-a","synthetic-token-a","synthetic-uid-a")
  val b = CouiAccount("synthetic-b","synthetic-token-b","synthetic-uid-b")
  var accounts = listOf(a,b)
  var members = mapOf(a.id to listOf("synthetic-shared","synthetic-a2"),b.id to listOf("synthetic-shared","synthetic-b2"))
  fun accountKey(owner: CouiAccount) = CouiAccountRetention.scopeKey(owner.id,owner.userid,"")
  fun vehicleKey(owner: CouiAccount, vin: String="synthetic-shared") = CouiAccountRetention.scopeKey(owner.id,owner.userid,vin)
  fun publish(active: String) {
   val snapshot = CouiAccountStorage.Snapshot(active,accounts,accounts.map { CouiAccountRetention.verified(it,members[it.id].orEmpty()) },accounts.flatMap { owner -> members[owner.id].orEmpty().map { Car(owner.id,it,"Synthetic") } })
   CouiAccountRetention.latest=snapshot; MonitorIdentity.published(c,snapshot)
  }
  val events = mutableListOf<MonitorIdentity.RevocationEvent>()
  val legacy = mutableListOf<Pair<Set<String>,Set<String>>>()
  val reasoned = MonitorIdentity.ReasonedRevocationListener { _,event -> events += event }
  val old = MonitorIdentity.RevocationListener { _,aa,vv -> legacy += aa.toSet() to vv.toSet() }
  MonitorIdentity.addReasonedRevocationListener(reasoned); MonitorIdentity.addRevocationListener(old)
  publish(a.id)
  val captured = MonitorIdentity.vehicles(c).first { it.ownerId==a.id }
  publish(b.id); check(events.isEmpty()) // UI switch has no revocation.
  clock.addAndGet(3_600_000); MonitorIdentity.accounts(c)
  val expiry = events.single()
  check(expiry.accountReasons==mapOf(accountKey(a) to MonitorIdentity.RevocationReason.LEASE_EXPIRED))
  check(expiry.vehicleReasons.keys==members[a.id]!!.map { vehicleKey(a,it) }.toSet())
  check(expiry.vehicleReasons.values.all { it==MonitorIdentity.RevocationReason.LEASE_EXPIRED })
  check(MonitorIdentity.historyAuthorized(c,captured)); check(!MonitorIdentity.authorized(c,captured,"after_expiry"))
  check(legacy.single()==expiry.accountReasons.keys to expiry.vehicleReasons.keys)
  // Maps and their key views are immutable even if a client retains the event.
  check(runCatching { (expiry.vehicleReasons as MutableMap<String,MonitorIdentity.RevocationReason>).clear() }.isFailure)
  events.clear(); legacy.clear()
  // One publication has different causes on A and B; the A membership pass must not overwrite its credential cause.
  accounts=listOf(a.copy(token="synthetic-new-token"),b)
  members=members+(a.id to emptyList())+(b.id to listOf("synthetic-shared"))
  publish(b.id)
  val mixed=events.single()
  check(mixed.accountReasons[accountKey(a)]==MonitorIdentity.RevocationReason.CREDENTIAL_CHANGED)
  check(mixed.vehicleReasons[vehicleKey(a)]==MonitorIdentity.RevocationReason.CREDENTIAL_CHANGED)
  check(mixed.vehicleReasons[vehicleKey(b,"synthetic-b2")]==MonitorIdentity.RevocationReason.MEMBERSHIP_REMOVED)
  check(vehicleKey(b) !in mixed.vehicleReasons)
  check(legacy.single()==mixed.accountReasons.keys to mixed.vehicleReasons.keys)
  check(expiry.accountReasons.values.single()==MonitorIdentity.RevocationReason.LEASE_EXPIRED)
  // An inner event is independent, and the legacy listener still receives each outer event's own scopes.
  events.clear(); legacy.clear()
  var nested=false
  val nester=MonitorIdentity.ReasonedRevocationListener { _,event ->
   if (!nested && event.accountReasons.values.contains(MonitorIdentity.RevocationReason.CREDENTIAL_CHANGED)) {
    nested=true; MonitorIdentity.backgroundChanged(c,false)
   }
  }
  MonitorIdentity.addReasonedRevocationListener(nester)
  accounts=accounts.map { if(it.id==b.id) it.copy(token="synthetic-b-new") else it }; publish(b.id)
  check(nested && events.size==2)
  val outer=events[0];val inner=events[1]
  check(outer.accountReasons==mapOf(accountKey(b) to MonitorIdentity.RevocationReason.CREDENTIAL_CHANGED))
  check(inner.accountReasons.values.all { it==MonitorIdentity.RevocationReason.BACKGROUND_DISABLED })
  check(legacy[0]==inner.accountReasons.keys to inner.vehicleReasons.keys)
  check(legacy[1]==outer.accountReasons.keys to outer.vehicleReasons.keys)
  MonitorIdentity.removeReasonedRevocationListener(nester)
  MonitorIdentity.backgroundChanged(c,true)
  events.clear(); legacy.clear()
  // Account deletion is destructive in both begin-removal and canonical publication.
  MonitorIdentity.removing(c,a.id)
  check(events.single().accountReasons==mapOf(accountKey(a) to MonitorIdentity.RevocationReason.ACCOUNT_REMOVED))
  events.clear(); accounts=accounts.filter { it.id!=a.id }; publish(b.id)
  check(events.single().accountReasons==mapOf(accountKey(a) to MonitorIdentity.RevocationReason.ACCOUNT_REMOVED))
  // Clock rollback is conservative authority loss, never normal expiry.
  members=members+(b.id to listOf("synthetic-shared"))
  accounts=listOf(a,b);publish(a.id);publish(b.id)
  events.clear();clock.decrementAndGet();MonitorIdentity.accounts(c)
  check(events.single().accountReasons[accountKey(a)]==MonitorIdentity.RevocationReason.CLOCK_INVALID)
  MonitorIdentity.removeReasonedRevocationListener(reasoned);MonitorIdentity.removeRevocationListener(old)
  val count=events.size;MonitorIdentity.backgroundChanged(c,false);check(events.size==count)
  println("PASS production revocation reasons: expiry/history, credential, membership, background, deletion, clock rollback, mixed scopes, immutable nested events and legacy listener compatibility")
 }
}
