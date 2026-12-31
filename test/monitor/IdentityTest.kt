package io.github.lswlc33.zeehowebnext
import android.content.Context
import java.util.concurrent.atomic.AtomicLong
import java.util.function.LongSupplier
object IdentityTest {
 @JvmStatic fun main(args:Array<String>) {
  val clock=AtomicLong(1_000_000)
  MonitorIdentity::class.java.getDeclaredField("clockSource").also{it.isAccessible=true;it.set(null,LongSupplier{clock.get()})}
  val c=Context("synthetic-root")
  var accounts=(1..4).map{CouiAccount("synthetic-owner-"+it,"synthetic-credential-"+it,"synthetic-uid-"+it)}
  val sameVin="synthetic-same-vin"
  var membership=accounts.associate{it.id to listOf(sameVin,"synthetic-second-"+it.id)}
  fun publish(active:Int) {
   val snap=CouiAccountStorage.Snapshot(accounts[active-1].id,accounts,accounts.map{CouiAccountRetention.verified(it,membership[it.id].orEmpty())},accounts.flatMap{a->membership[a.id].orEmpty().map{Car(a.id,it,"Synthetic")}})
   CouiAccountRetention.latest=snap; MonitorIdentity.published(c,snap)
  }
  fun keys()=MonitorIdentity.accounts(c).map{it.accountId}.toSet()
  fun vehicle(owner:Int,vin:String=sameVin)=MonitorIdentity.vehicles(c).first{it.ownerId==accounts[owner-1].id && it.vin==vin}
  publish(1);check(keys()==setOf(accounts[0].id));check(MonitorIdentity.vehicles(c).size==2)
  val a=vehicle(1); clock.addAndGet(60_000);publish(2)
  val deadlineA=MonitorIdentity.accounts(c).first{it.accountId==accounts[0].id}.expiresAt
  clock.addAndGet(60_000);publish(3)
  check(keys().size==3);check(MonitorIdentity.vehicles(c).size==6)
  check(vehicle(2).vehicleKey!=a.vehicleKey);check(MonitorIdentity.authorized(c,a,"late_response"))
  val deadlineB=MonitorIdentity.accounts(c).first{it.accountId==accounts[1].id}.expiresAt
  check(deadlineB>deadlineA);check(MonitorIdentity.accounts(c).none{it.accountId==accounts[3].id})
  MonitorIdentity::class.java.getDeclaredField("states").also{it.isAccessible=true;(it.get(null) as MutableMap<*,*>).clear()}
  clock.addAndGet(60_000);publish(3)
  check(MonitorIdentity.accounts(c).first{it.accountId==accounts[0].id}.expiresAt==deadlineA)
  val restoredA=vehicle(1);val restoredB=vehicle(2)
  clock.set(deadlineA);check(!MonitorIdentity.authorized(c,restoredA,"response"));check(MonitorIdentity.historyAuthorized(c,restoredA))
  check(MonitorIdentity.authorized(c,restoredB,"response"));check(keys().size==2)
  publish(1);clock.addAndGet(5_000);publish(3)
  check(MonitorIdentity.accounts(c).first{it.accountId==accounts[0].id}.expiresAt==clock.get()+3_600_000)
  val d=accounts[3];val route=NativeStore.Session(d.id,d.token,d.userid,sameVin,"Synthetic",d.id,d.token,d.userid,1,1)
  NativeStore.widgets[1]=route
  MonitorIdentity.refreshWidgets(c,listOf(route));val widget=MonitorIdentity.widget(c,route)!!
  check(MonitorIdentity.authorized(c,widget,"widget"));check(!MonitorIdentity.authorized(c,widget.accountTicket,"messages"));check(keys().none{it==d.id})
  NativeStore.widgets.clear()
  MonitorIdentity.refreshWidgets(c,emptyList());check(!MonitorIdentity.authorized(c,widget,"widget_removed"))
  val old=vehicle(3);accounts=accounts.mapIndexed{i,x->if(i==2)x.copy(token="synthetic-replacement")else x};publish(3)
  check(!MonitorIdentity.authorized(c,old,"old_credential"));check(!MonitorIdentity.historyAuthorized(c,old));check(MonitorIdentity.authorized(c,vehicle(3),"new_credential"))
  val bound=vehicle(3);membership=membership+(accounts[2].id to emptyList());publish(3);check(!MonitorIdentity.authorized(c,bound,"unbind"));check(!MonitorIdentity.historyAuthorized(c,bound))
  membership=membership+(accounts[2].id to listOf(sameVin));publish(3);check(vehicle(3).membershipVersion!=bound.membershipVersion)
  val beforeOff=vehicle(3);NativeStore.enabled=false;MonitorIdentity.backgroundChanged(c,false);check(!MonitorIdentity.authorized(c,beforeOff,"off"))
  NativeStore.enabled=true;MonitorIdentity.backgroundChanged(c,true);check(!MonitorIdentity.authorized(c,beforeOff,"old_background"));check(MonitorIdentity.authorized(c,vehicle(3),"new_background"))
  var effects=0;val removed=vehicle(3);CouiAccountRetention.removing+=accounts[2].id;MonitorIdentity.removing(c,accounts[2].id)
  check(!MonitorIdentity.commitIfAuthorized(c,removed,Runnable{effects++}));check(!MonitorIdentity.commitHistory(c,removed,Runnable{effects++}));check(effects==0)
  println("PASS identity: independent A/B/C leases, exact restart, renew, expiry/history distinction, owner VIN isolation, widget isolation, rotation, membership, disable, deletion")
 }
}
