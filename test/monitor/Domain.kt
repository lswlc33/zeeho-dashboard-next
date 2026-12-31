package io.github.lswlc33.zeehowebnext
import android.content.Context
import java.security.MessageDigest
internal data class CouiAccount(val id:String,val token:String,val userid:String)
internal object CouiAccountStorage { data class Snapshot(val activeId:String,val accounts:List<CouiAccount>,val proofs:List<CouiAccountRetention.Proof>,val vehicles:List<Car>?) }
internal data class Car(val ownerAccountId:String,val vin:String,val name:String,val shared:Boolean=false)
internal fun Car.isSharedVehicle()=shared
internal object CouiAccountRetention {
 data class Proof(val id:String,val credentialDigest:String,val vins:List<String>)
 var latest:CouiAccountStorage.Snapshot?=null
 var frozen=org.json.JSONArray()
 fun frozenTelemetry(c:Context,key:String)=frozen
 fun vehicleKey(c:Context,vin:String)=NativeStore.vehicleSession(c,vin)?.let{scopeKey(it.vehicleAccountId,it.vehicleUid,vin)}
 val removing=hashSetOf<String>()
 fun monitorSnapshot(c:Context)=latest
 fun uidDigest(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it)}
 fun scopeKey(id:String,uid:String,vin:String)="scope:"+uidDigest(id+"|"+uidDigest(uid)+"|"+vin)
 fun verified(a:CouiAccount,v:List<String>)=Proof(a.id,uidDigest(a.token+"|"+a.userid),v)
 fun matches(p:Proof,a:CouiAccount)=p.id==a.id && p.credentialDigest==verified(a,emptyList()).credentialDigest
 fun accountAllowed(c:Context,id:String,token:String,uid:String)=id !in removing && latest?.accounts?.any{it.id==id && it.token==token && it.userid==uid}==true
 fun vehicleAllowed(c:Context,id:String,token:String,uid:String,vin:String)=accountAllowed(c,id,token,uid) && latest?.proofs?.any{p->p.id==id && vin in p.vins && latest!!.accounts.any{matches(p,it)}}==true
}
internal object NativeStore {
 val LOCK=Any()
 val widgets=linkedMapOf<Int,Session>()
 fun widgetIds(c:Context)=widgets.keys.toIntArray()
 fun widgetEffectiveVin(c:Context,id:Int)=widgets[id]?.vin.orEmpty()
 fun snapshot(c:Context)=receipt ?: error("no synthetic receipt")
 fun vehicleSession(c:Context,vin:String):Session? {
  val snapshot=CouiAccountRetention.latest ?: return null
  val owner=snapshot.vehicles?.firstOrNull{it.vin==vin}?.ownerAccountId ?: return null
  val account=snapshot.accounts.firstOrNull{it.id==owner} ?: return null
  if(!CouiAccountRetention.vehicleAllowed(c,owner,account.token,account.userid,vin)) return null
  return Session(snapshot.activeId,"synthetic-token", "synthetic-uid",vin,"synthetic",owner,account.token,account.userid,1,1)
 }
 var enabled=true
 fun backgroundEnabled(c:Context)=enabled
 class Session(val accountId:String,val token:String,val uid:String,val vin:String,val name:String,val vehicleAccountId:String,val vehicleToken:String,val vehicleUid:String,val epoch:Long,val vehicleEpoch:Long) { fun vehicleReady()=vin.isNotEmpty() && vehicleToken.isNotEmpty() }
 var receipt:Session?=null
 fun receiptSnapshot()=receipt
}
internal object AppState { var foreground=false }
