package io.github.lswlc33.zeehowebnext
import android.content.Context
import org.json.JSONObject
import org.json.JSONArray
internal data class CouiReply(val ok:Boolean=false,val receivedAt:Long=0,val requestAt:Long=0){fun obj()=JSONObject()}
internal data class CouiState(val account:CouiAccount?=null,val vehicle:Car?=null,val demo:Boolean=false,val selectedVin:String="",val accounts:List<CouiAccount> = emptyList(),val responses:Map<String,CouiReply> = emptyMap(),val accountEpoch:Long=1,val vehicleEpoch:Long=1)
internal object PanelStore {
 val data=mutableMapOf<String,String>()
 fun get(c:Context,key:String)=data[key]
 fun put(c:Context,key:String,value:String):Boolean{data[key]=value;return true}
 fun putHistory(c:Context,key:String,value:String,ticket:MonitorIdentity.VehicleTicket?,mark:HistoryClear.Mark):Boolean {
  var saved=false
  val publish=Runnable {saved=HistoryClear.commit(c,mark,Runnable{data[key]=value})}
  if(ticket==null)publish.run() else MonitorIdentity.commitHistory(c,ticket,publish)
  return saved
 }
 fun putMonitor(c:Context,key:String,value:String,ticket:MonitorIdentity.VehicleTicket):Boolean=MonitorIdentity.commitHistory(c,ticket,Runnable{data[key]=value})
}
object TelemetryTest {
 @JvmStatic fun main(args:Array<String>){
  val c=Context(System.getProperty("test.telemetry.root"))
  c.filesDir.mkdirs()
  val a=CouiAccount("synthetic-A","synthetic-token-A","synthetic-uid-A")
  val b=CouiAccount("synthetic-B","synthetic-token-B","synthetic-uid-B")
  fun snapshot(active:String)=CouiAccountStorage.Snapshot(active,listOf(a,b),listOf(CouiAccountRetention.verified(a,listOf("same-vin")),CouiAccountRetention.verified(b,listOf("same-vin"))),listOf(Car(a.id,"same-vin","A"),Car(b.id,"same-vin","B")))
  var snap=snapshot(a.id);CouiAccountRetention.latest=snap;MonitorIdentity.published(c,snap)
  snap=snapshot(b.id);CouiAccountRetention.latest=snap;MonitorIdentity.published(c,snap)
  val tickets=MonitorIdentity.vehicles(c);val ta=tickets.first{it.ownerId==a.id};val tb=tickets.first{it.ownerId==b.id}
  val t=System.currentTimeMillis()-300000
  fun row(at:Long,v:Double?,temp:Double?)=JSONObject().put("batteryAt",at).put("voltage",v ?: JSONObject.NULL).put("batteryTemp",temp ?: JSONObject.NULL)
  val key="zeeho.coui.battery.telemetry.v1"
  CouiBatteryTelemetryStore.record(c,ta,row(t,72.0,null));CouiBatteryTelemetryStore.record(c,tb,row(t,81.0,29.0))
  var root=JSONObject(PanelStore.get(c,key)!!)
  check(root.getJSONArray(ta.vehicleKey).getJSONObject(0).isNull("c")){"unknown temperature remains null"}
  check(root.getJSONArray(tb.vehicleKey).getJSONObject(0).optDouble("v",0.0)==81.0){"same VIN owner scopes isolated"}
  CouiBatteryTelemetryStore.record(c,ta,row(t+1000,72.01,null));CouiBatteryTelemetryStore.record(c,ta,row(t+2000,73.0,30.0))
  root=JSONObject(PanelStore.get(c,key)!!);check(root.getJSONArray(ta.vehicleKey).length()==1);check(root.getJSONArray(ta.vehicleKey).getJSONObject(0).optDouble("v",0.0)==73.0)
  CouiBatteryTelemetryStore.record(c,ta,row(t+62000,74.0,31.0));CouiBatteryTelemetryStore.record(c,ta,row(t+1000,70.0,20.0))
  root=JSONObject(PanelStore.get(c,key)!!);check(root.getJSONArray(ta.vehicleKey).length()==2){"append gap and late/duplicate exclusion"}
  // Legacy viewer key and frozen rows are merged only for the verified owner+VIN.
  val legacy=JSONArray().put("synthetic-old-viewer").put(a.id).put("same-vin").toString()
  root.put(legacy,JSONArray().put(JSONObject().put("t",t-60000).put("v",71).put("c",28)))
  root.put(JSONArray().put(a.id).put(b.id).put("other-vin").toString(),JSONArray().put(JSONObject().put("t",t-50000).put("v",99)))
  CouiAccountRetention.frozen=JSONArray().put(JSONObject().put("t",t-120000).put("v",70).put("c",27))
  PanelStore.put(c,key,root.toString());val readKey=JSONArray().put(b.id).put(a.id).put("same-vin").toString()
  val merged=CouiBatteryTelemetryStore.samples(c,readKey)
  check(merged.size==4&&merged.first().voltage==70.0&&merged[1].voltage==71.0&&merged.last().voltage==74.0){"legacy, frozen and stable rows merged without other-owner/vehicle contamination: $merged"}
  val admitted=HistoryClear.capture(c,ta.vehicleKey,t,t)!!
  HistoryClear.advance(c,ta.vehicleKey);CouiBatteryTelemetryStore.clearScope(c,ta.vehicleKey,a.id,"same-vin")
  root=JSONObject(PanelStore.get(c,key)!!)
  check(!root.has(ta.vehicleKey)&&!root.has(legacy)&&root.has(tb.vehicleKey)){"scope clear erases stable+old owner keys but preserves other owner same VIN"}
  check(CouiBatteryTelemetryStore.samples(c,readKey).isEmpty()){"cleared scope reads empty even if an old frozen row remains"}
  check(!PanelStore.putHistory(c,key,"old serialized rows",ta,admitted)){"old staged telemetry publish rejected"}
  CouiBatteryTelemetryStore.record(c,ta,row(t+120000,75.0,32.0));check(JSONObject(PanelStore.get(c,key)!!).optJSONArray(ta.vehicleKey)==null){"late telemetry request cannot resurrect"}
  var fresh=System.currentTimeMillis();while(HistoryClear.capture(c,ta.vehicleKey,fresh,fresh)==null)fresh=System.currentTimeMillis()
  CouiBatteryTelemetryStore.record(c,ta,row(fresh,76.0,33.0).put("batteryRequestAt",fresh));check(JSONObject(PanelStore.get(c,key)!!).has(ta.vehicleKey)){"postclear request writes normally"}
  check(CouiBatteryTelemetryStore.samples(c,readKey).single().voltage==76.0){"new telemetry is visible without old rows"}
  HistoryClear.advance(c,null);CouiBatteryTelemetryStore.clearAll(c);check(JSONObject(PanelStore.get(c,key)!!).length()==0&&CouiBatteryTelemetryStore.samples(c,readKey).isEmpty()){"category clear erases all live telemetry"}
  val before=PanelStore.get(c,key);MonitorIdentity.backgroundChanged(c,false);CouiBatteryTelemetryStore.record(c,ta,row(t+180000,75.0,32.0));check(before==PanelStore.get(c,key)){"revoked ticket cannot record telemetry"}
  println("PASS production telemetry store + policy + native reading: owner isolation, unknown fields, interval/duplicate rules, old/frozen compatibility and revoked publish; synthetic storage/UI boundaries")
 }
}
