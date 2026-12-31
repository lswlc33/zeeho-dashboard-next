package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.util.concurrent.atomic.AtomicLong
import java.util.function.LongSupplier

/** Executes production election/commit gates; every account, credential and VIN is synthetic. */
object VinSelectionTest {
 private const val LEASE_MS = 3_600_000L

 @JvmStatic fun main(args: Array<String>) {
  val clock = AtomicLong(20_000_000)
  val clockField = MonitorIdentity::class.java.getDeclaredField("clockSource").also { it.isAccessible = true }
  val previousClock = clockField.get(null)
  val previousEnabled = NativeStore.enabled
  val previousForeground = AppState.foreground
  val previousReceipt = NativeStore.receipt
  val previousSnapshot = CouiAccountRetention.latest
  clockField.set(null, LongSupplier { clock.get() })
  NativeStore.enabled = true
  try {
   accountSources(clock)
   widgetSources(clock)
  } finally {
   clockField.set(null, previousClock)
   NativeStore.enabled = previousEnabled
   AppState.foreground = previousForeground
   NativeStore.receipt = previousReceipt
   CouiAccountRetention.latest = previousSnapshot
  }
  println("PASS VIN election: owned priority, ungranted isolation, independent messages/history, exact lease takeover, selected ABA, stable selection, credential/membership/background revocation, widget scope and physical foreground suppression")
 }

 private class Fixture(label: String) {
  val c = Context("synthetic-vin-selection-" + label)
  val owner = CouiAccount("synthetic-owner-" + label, "synthetic-owner-token-" + label, "synthetic-owner-uid-" + label)
  val shared = CouiAccount("synthetic-shared-" + label, "synthetic-shared-token-" + label, "synthetic-shared-uid-" + label)
  val ungranted = CouiAccount("synthetic-ungranted-" + label, "synthetic-ungranted-token-" + label, "synthetic-ungranted-uid-" + label)
  val vin = "synthetic-one-physical-car-" + label
  val otherVin = "synthetic-other-physical-car-" + label
  val ungrantedVin = "synthetic-ungranted-physical-car-" + label
  // Put the ungranted owned copy and active shared copy before the eligible owned copy.
  var accounts = listOf(ungranted, shared, owner)
  var members = mapOf(owner.id to listOf(vin), shared.id to listOf(vin, otherVin), ungranted.id to listOf(vin, ungrantedVin))

  fun publish(active: String) {
   val snapshot = CouiAccountStorage.Snapshot(active, accounts,
    accounts.map { CouiAccountRetention.verified(it, members[it.id].orEmpty()) },
    accounts.flatMap { a -> members[a.id].orEmpty().map { Car(a.id, it, "Synthetic", shared = a.id == shared.id) } })
   CouiAccountRetention.latest = snapshot
   MonitorIdentity.published(c, snapshot)
  }

  fun primary(targetVin: String = vin) = MonitorIdentity.pollingVehicles(c).single { it.vin == targetVin }
  fun route(a: CouiAccount, targetVin: String = vin) = NativeStore.Session(
   a.id, a.token, a.userid, targetVin, "Synthetic", a.id, a.token, a.userid, 1, 1)
 }

 private fun acceptsSample(f: Fixture, t: MonitorIdentity.VehicleTicket, phase: String) {
  var writes = 0
  check(MonitorIdentity.currentVehicle(f.c, t)) { phase + ": selected ticket must be current" }
  check(MonitorIdentity.commitVehicle(f.c, t, Runnable { writes++ })) { phase + ": selected sample must commit" }
  check(writes == 1) { phase + ": selected sample callback must run exactly once" }
 }

 private fun rejectsSample(f: Fixture, t: MonitorIdentity.VehicleTicket, phase: String) {
  var writes = 0
  check(!MonitorIdentity.currentVehicle(f.c, t)) { phase + ": stale or unelected ticket must not be current" }
  check(!MonitorIdentity.commitVehicle(f.c, t, Runnable { writes++ })) { phase + ": stale or unelected sample must be rejected" }
  check(writes == 0) { phase + ": rejected sample callback must not run" }
 }

 private fun acceptsHistory(f: Fixture, t: MonitorIdentity.VehicleTicket, phase: String) {
  var writes = 0
  check(MonitorIdentity.historyAuthorized(f.c, t)) { phase + ": admitted history must retain its owner" }
  check(MonitorIdentity.commitHistory(f.c, t, Runnable { writes++ })) { phase + ": admitted history must commit" }
  check(writes == 1) { phase + ": history callback must run exactly once" }
 }

 private fun rejectsHistory(f: Fixture, t: MonitorIdentity.VehicleTicket, phase: String) {
  var writes = 0
  check(!MonitorIdentity.historyAuthorized(f.c, t)) { phase + ": destructive change must revoke history" }
  check(!MonitorIdentity.commitHistory(f.c, t, Runnable { writes++ })) { phase + ": revoked history must not commit" }
  check(writes == 0) { phase + ": revoked history callback must not run" }
 }

 private fun accountSources(clock: AtomicLong) {
  val f = Fixture("accounts")
  f.publish(f.owner.id)
  val initiallyOwned = f.primary()
  check(initiallyOwned.ownerId == f.owner.id)
  clock.addAndGet(60_000)
  f.publish(f.shared.id)
  val owned = f.primary()
  check(owned.ownerId == f.owner.id) { "eligible owned membership must beat active shared membership" }
  check(owned.selectionVersion.isNotBlank() && owned.selectionVersion == initiallyOwned.selectionVersion) {
   "moving the same primary into its lease must preserve the election"
  }
  val messages = MonitorIdentity.accounts(f.c).associateBy { it.accountId }
  check(messages.keys == setOf(f.owner.id, f.shared.id)) { "only the two independently granted accounts may poll messages" }
  check(messages.getValue(f.owner.id).accountKey != messages.getValue(f.shared.id).accountKey)
  val messageWrites = mutableSetOf<String>()
  messages.values.forEach { t ->
   check(MonitorIdentity.authorized(f.c, t, "messages"))
   check(MonitorIdentity.commitIfAuthorized(f.c, t, Runnable { messageWrites += t.accountKey }))
   val account = f.accounts.single { it.id == t.accountId }
   val session = MonitorIdentity.session(t)
   check(session.token == account.token && session.uid == account.userid) { "each message request must use its own credential" }
  }
  check(messageWrites == messages.values.map { it.accountKey }.toSet())
  val allMemberships = MonitorIdentity.vehicles(f.c)
  check(allMemberships.size == 3 && allMemberships.count { it.vin == f.vin } == 2) {
   "history enumeration must keep both granted memberships of a physical VIN"
  }
  check(allMemberships.none { it.ownerId == f.ungranted.id }) { "membership alone must not create a grant" }
  val sharedMembership = allMemberships.single { it.ownerId == f.shared.id && it.vin == f.vin }
  check(owned.vehicleKey == CouiAccountRetention.scopeKey(f.owner.id, f.owner.userid, f.vin))
  check(sharedMembership.vehicleKey == CouiAccountRetention.scopeKey(f.shared.id, f.shared.userid, f.vin))
  check(owned.vehicleKey != sharedMembership.vehicleKey) { "history keys must retain membership ownership" }
  val physicalKey = MonitorIdentity.physicalVehicleKey(f.vin)
  check(physicalKey != owned.vehicleKey && physicalKey != sharedMembership.vehicleKey)
  check(physicalKey == MonitorIdentity.physicalVehicleKey(sharedMembership.vin))
  check(physicalKey != MonitorIdentity.physicalVehicleKey(f.otherVin))
  val admittedHistoryKeys = mutableSetOf<String>()
  listOf(owned, sharedMembership).forEach { t ->
   check(MonitorIdentity.commitHistory(f.c, t, Runnable { admittedHistoryKeys += t.vehicleKey }))
  }
  check(admittedHistoryKeys == setOf(owned.vehicleKey, sharedMembership.vehicleKey))
  check(MonitorIdentity.authorized(f.c, sharedMembership, "history_membership"))
  rejectsSample(f, sharedMembership, "unelected shared history membership")
  rejectsSample(f, allMemberships.single { it.ownerId == f.owner.id }, "membership ticket without selection")
  check(MonitorIdentity.pollingVehicles(f.c).map { it.vin }.toSet() == setOf(f.vin, f.otherVin))
  check(MonitorIdentity.monitoredVehicles(f.c).size == 2) { "one monitor target per VIN must preserve unrelated VINs" }
  acceptsSample(f, owned, "owned primary")
  repeat(4) { check(f.primary().selectionVersion == owned.selectionVersion) { "repeated election must preserve the same primary version" } }
  f.publish(f.shared.id)
  check(f.primary().selectionVersion == owned.selectionVersion) { "unchanged publication must preserve the primary version" }

  val ownerDeadline = messages.getValue(f.owner.id).expiresAt
  check(ownerDeadline == clock.get() + LEASE_MS) { "switching accounts must grant exactly one hour" }
  clock.set(ownerDeadline - 1)
  check(f.primary().selectionVersion == owned.selectionVersion) { "owned must keep priority until the last millisecond of its lease" }
  clock.set(ownerDeadline)
  val firstShared = f.primary()
  check(firstShared.ownerId == f.shared.id && firstShared.accountTicket.origin == "monitor") {
   "shared must take over exactly when the owned lease expires"
  }
  val sharedSession = MonitorIdentity.session(firstShared)
  check(sharedSession.vehicleAccountId == f.shared.id && sharedSession.vehicleToken == f.shared.token && sharedSession.vehicleUid == f.shared.userid) {
   "shared takeover must use the shared account's own credential"
  }
  check(MonitorIdentity.accounts(f.c).map { it.accountId } == listOf(f.shared.id))
  check(!MonitorIdentity.authorized(f.c, messages.getValue(f.owner.id), "expired_messages"))
  check(MonitorIdentity.authorized(f.c, messages.getValue(f.shared.id), "active_messages"))
  rejectsSample(f, owned, "expired owned source")
  acceptsHistory(f, owned, "expired owned source")
  acceptsSample(f, firstShared, "shared takeover")

  f.publish(f.owner.id)
  val regainedOwned = f.primary()
  check(regainedOwned.ownerId == f.owner.id && regainedOwned.vehicleKey == owned.vehicleKey)
  check(regainedOwned.selectionVersion != owned.selectionVersion) { "owned source returning after expiry must have a new election" }
  rejectsSample(f, owned, "old owned ticket after regrant")
  acceptsHistory(f, owned, "old owned history after regrant")
  check(MonitorIdentity.authorized(f.c, firstShared, "superseded_shared")) { "the shared grant remains valid after losing the election" }
  rejectsSample(f, firstShared, "shared replaced by regranted owned")
  acceptsHistory(f, firstShared, "shared replaced by regranted owned")
  acceptsSample(f, regainedOwned, "regranted owned")

  // Return to the same shared grant after an intervening owned election: A/B/A must not revive A.
  clock.incrementAndGet()
  f.publish(f.shared.id)
  check(f.primary().selectionVersion == regainedOwned.selectionVersion)
  val secondDeadline = MonitorIdentity.accounts(f.c).single { it.accountId == f.owner.id }.expiresAt
  clock.set(secondDeadline)
  val returnedShared = f.primary()
  check(returnedShared.ownerId == f.shared.id && returnedShared.vehicleKey == firstShared.vehicleKey)
  check(returnedShared.accountTicket.grantVersion == firstShared.accountTicket.grantVersion)
  check(returnedShared.accountTicket.credentialVersion == firstShared.accountTicket.credentialVersion)
  check(returnedShared.membershipVersion == firstShared.membershipVersion)
  check(returnedShared.selectionVersion != firstShared.selectionVersion) { "selection ABA must rotate the selected ticket even while the grant stays valid" }
  check(MonitorIdentity.authorized(f.c, firstShared, "shared_aba"))
  rejectsSample(f, firstShared, "old shared selected ticket after ABA")
  acceptsHistory(f, firstShared, "shared history after selection ABA")
  acceptsSample(f, returnedShared, "returned shared primary")

  f.publish(f.owner.id)
  val beforeRotation = f.primary()
  AppState.foreground = true
  NativeStore.receipt = f.route(f.shared)
  check(MonitorIdentity.isForegroundVehicle(beforeRotation)) { "same VIN on a shared account page must suppress the owned card" }
  check(!MonitorIdentity.isForegroundAccount(beforeRotation.accountTicket)) { "physical foreground suppression must not merge account messages" }
  check(MonitorIdentity.isForegroundAccount(MonitorIdentity.accounts(f.c).single { it.accountId == f.shared.id }))
  NativeStore.receipt = f.route(f.shared, f.otherVin)
  check(!MonitorIdentity.isForegroundVehicle(beforeRotation)) { "another VIN on the shared page must not suppress the owned card" }
  NativeStore.receipt = f.route(f.shared)
  AppState.foreground = false
  check(!MonitorIdentity.isForegroundVehicle(beforeRotation)) { "a background page must not suppress a vehicle card" }
  NativeStore.receipt = null

  val replacement = f.owner.copy(token = "synthetic-rotated-owner-token")
  f.accounts = f.accounts.map { if (it.id == f.owner.id) replacement else it }
  f.publish(f.owner.id)
  val rotated = f.primary()
  check(rotated.ownerId == f.owner.id && rotated.selectionVersion != beforeRotation.selectionVersion)
  check(MonitorIdentity.session(rotated).vehicleToken == replacement.token)
  rejectsSample(f, beforeRotation, "token rotation")
  rejectsHistory(f, beforeRotation, "token rotation")
  acceptsSample(f, rotated, "rotated credential")

  val unrelated = f.primary(f.otherVin)
  f.members = f.members + (f.owner.id to emptyList())
  f.publish(f.owner.id)
  check(f.primary().ownerId == f.shared.id) { "unbinding owned membership must select eligible shared membership" }
  check(MonitorIdentity.accounts(f.c).any { it.accountId == f.owner.id }) { "unbinding a VIN must retain the owner's separate message grant" }
  rejectsSample(f, rotated, "unbound membership")
  rejectsHistory(f, rotated, "unbound membership")
  f.members = f.members + (f.owner.id to listOf(f.vin))
  f.publish(f.owner.id)
  val rebound = f.primary()
  check(rebound.ownerId == f.owner.id && rebound.membershipVersion != rotated.membershipVersion)
  check(rebound.selectionVersion != rotated.selectionVersion)
  rejectsSample(f, rotated, "old membership after rebind")
  rejectsHistory(f, rotated, "old membership after rebind")
  check(f.primary(f.otherVin).selectionVersion == unrelated.selectionVersion) { "another VIN's primary must survive membership changes" }
  acceptsSample(f, rebound, "rebound owned membership")

  NativeStore.enabled = false
  MonitorIdentity.backgroundChanged(f.c, false)
  check(MonitorIdentity.accounts(f.c).isEmpty() && MonitorIdentity.pollingVehicles(f.c).isEmpty())
  rejectsSample(f, rebound, "background disabled")
  rejectsHistory(f, rebound, "background disabled")
  NativeStore.enabled = true
  MonitorIdentity.backgroundChanged(f.c, true)
  val reenabled = f.primary()
  check(reenabled.ownerId == f.owner.id && reenabled.selectionVersion != rebound.selectionVersion)
  rejectsSample(f, rebound, "old ticket after background reenable")
  rejectsHistory(f, rebound, "old history after background reenable")
  acceptsSample(f, reenabled, "reenabled background")
 }

 private fun widgetSources(clock: AtomicLong) {
  clock.incrementAndGet()
  val f = Fixture("widgets")
  f.publish("") // No account has ever received a monitor/message grant in this fixture.
  val ownerRoute = f.route(f.owner)
  val sharedRoute = f.route(f.shared)
  fun refreshWidgets(routes: List<NativeStore.Session>) {
   NativeStore.widgets.clear()
   routes.forEachIndexed { index, route -> NativeStore.widgets[index + 1] = route }
   MonitorIdentity.refreshWidgets(f.c, routes)
  }
  refreshWidgets(listOf(sharedRoute, ownerRoute))
  val owned = f.primary()
  check(owned.ownerId == f.owner.id && owned.accountTicket.origin == "widget")
  check(MonitorIdentity.pollingVehicles(f.c).size == 1) { "two widgets for one physical VIN must elect only one source" }
  check(MonitorIdentity.monitoredVehicles(f.c).isEmpty()) { "widget selection must not appear as a monitor grant" }
  check(MonitorIdentity.accounts(f.c).isEmpty() && MonitorIdentity.vehicles(f.c).isEmpty())
  val ownedWidget = MonitorIdentity.widget(f.c, ownerRoute)!!
  val sharedWidget = MonitorIdentity.widget(f.c, sharedRoute)!!
  listOf(ownedWidget, sharedWidget, owned).forEach { t ->
   check(MonitorIdentity.authorized(f.c, t, "widget_vehicle"))
   check(!MonitorIdentity.authorized(f.c, t.accountTicket, "widget_messages")) { "a widget must never authorize its account's messages" }
   var messageWrites = 0
   check(!MonitorIdentity.commitIfAuthorized(f.c, t.accountTicket, Runnable { messageWrites++ }))
   check(messageWrites == 0)
  }
  rejectsSample(f, sharedWidget, "unelected shared widget")
  rejectsSample(f, ownedWidget, "widget membership without selected version")
  val otherWidget = MonitorIdentity.widget(f.c, f.route(f.shared, f.otherVin))!!
  val ungrantedWidget = MonitorIdentity.widget(f.c, f.route(f.ungranted))!!
  check(!MonitorIdentity.authorized(f.c, otherWidget, "unregistered_widget_vin"))
  check(!MonitorIdentity.authorized(f.c, ungrantedWidget, "unregistered_widget_owner"))
  rejectsSample(f, otherWidget, "widget cannot grant another VIN")
  rejectsSample(f, ungrantedWidget, "unregistered third account cannot steal widget source")
  acceptsSample(f, owned, "owned widget primary")
  repeat(4) { check(f.primary().selectionVersion == owned.selectionVersion) }

  refreshWidgets(listOf(sharedRoute))
  val shared = f.primary()
  check(shared.ownerId == f.shared.id && shared.accountTicket.origin == "widget")
  check(MonitorIdentity.session(shared).vehicleToken == f.shared.token)
  rejectsSample(f, owned, "removed owned widget")
  acceptsSample(f, shared, "shared widget takeover")
  refreshWidgets(listOf(sharedRoute, ownerRoute))
  val returned = f.primary()
  check(returned.ownerId == f.owner.id && returned.selectionVersion != owned.selectionVersion)
  check(MonitorIdentity.authorized(f.c, owned, "widget_aba")) { "restoring the same widget restores membership authority only" }
  rejectsSample(f, owned, "old selected widget after ABA")
  acceptsSample(f, returned, "returned owned widget")
  check(MonitorIdentity.accounts(f.c).isEmpty()) { "widget changes must never mint account grants" }
  refreshWidgets(emptyList())
  check(MonitorIdentity.pollingVehicles(f.c).isEmpty())
  rejectsSample(f, returned, "all widgets removed")
 }
}
