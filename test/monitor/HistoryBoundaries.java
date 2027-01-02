package io.github.lswlc33.zeehowebnext;
import android.content.Context;import java.io.*;import org.json.*;
// Only Android/canonical identity/log boundaries are synthetic; all history IO is production.
class AppLog {static class Scope {String accountId="synthetic",sessionId="test";long generation=1;}}
class NativeStore {
 static final Object LOCK=new Object();
 static class Status implements Cloneable {
  int lock=0,totalMile=-1,chargedMin=-1,noRead=-1,charge,soc=-1,integral=-1,fans=-1,follows=-1,posts=-1; boolean chargeKnown;
  long updatedAt,vehicleRequestAt,batteryAt,batteryRequestAt,msgAt,msgRequestAt;
  String vin="",vehicleName="",msgTitle="",msgId="",msgTime="";
  Status copy(){try{return (Status)clone();}catch(CloneNotSupportedException e){throw new AssertionError(e);}}
  void apply(JSONObject j){soc=j.optInt("soc",soc);if(j.has("charging")){charge=j.optInt("charging",-1);chargeKnown=charge>=0;}}
  boolean sameData(Status s){return soc==s.soc;}
 }
 static class Session {String accountId,token="synthetic-token",uid,vin,name="synthetic",vehicleAccountId,vehicleToken="synthetic-token",vehicleUid;long epoch=1,vehicleEpoch=1;
 Session(String owner,String uid,String vin){this.accountId=owner;this.uid=uid;this.vin=vin;this.vehicleAccountId=owner;this.vehicleUid=uid;}
 boolean vehicleReady(){return true;}boolean accountReady(){return true;}}
 static volatile Session selected=new Session("synthetic-A","synthetic-uid-A","synthetic-vin");
 static Session snapshot(Context c){return selected;}
 static boolean sameVehicle(Context c,Session s){return s==selected;}
 static boolean sameAccount(Context c,Session s){return s==selected;}
 static int receiptState(Session s){return s==selected?1:-1;}
 static void withVehicle(Context c,Session s,Runnable r){synchronized(LOCK){if(sameVehicle(c,s))r.run();}}
 static volatile Status shown=new Status();static volatile int writes;
 static int accountIntegral(Context c){return -1;}
 static Status status(Context c){return shown;}
 static Status localStatus(Context c){return shown;}
 static Status statusForSource(Context c,Session s){return s==selected?shown:null;}
 static Status statusFor(Context c,MonitorIdentity.VehicleTicket t){return t.scoped;}
 static Status statusFor(Context c,Object t){return new Status();}
 static void saveStatusFor(Context c,MonitorIdentity.VehicleTicket t,Status s){t.scoped=s;}
 static void saveStatusFor(Object... a){}
 static void updateStatusFor(Context c,Session s,String vin,java.util.function.UnaryOperator<Status> update){if(sameVehicle(c,s))update.apply(statusForSource(c,s));}
 static void saveStatus(Context c,Session s,Status next){if(s==selected){shown=next;writes++;}}
 static android.content.SharedPreferences scopeSp(Context c,String key){throw new AssertionError("unexpected tire sample");}
 static String vehicleName(Context c,String vin){return vin;}
 static void setLastPageSync(Object... a){}static void setSeen(Object... a){}static int seenNoRead(Context c){return 0;}
 static String notifiedMsgId(Context c){return "";}
 static boolean backgroundEnabled(Context c){return MonitorIdentity.enabled;}static boolean messagesEnabled(Context c){return false;}
 static boolean chargingEnabled(Context c){return false;}
 static boolean fullNotified(Context c){return false;}static boolean stopNotified(Context c){return false;}
 static void setFullNotified(Object... a){}static void setStopNotified(Object... a){}
 static AppLog.Scope vehicleScope(Context c,String v,String source){return new AppLog.Scope();}
 static AppLog.Scope journalScope(Context c,Session s,String source){return new AppLog.Scope();}
 static AppLog.Scope ownerScope(Context c,Session s,String source){return new AppLog.Scope();}
 static String journalVehicle(String v){return "synthetic vehicle";}
 static void journal(AppLog.Scope s,String type,String title,String phase,String level,String detail){}
}
class CouiRangeStore {
 static void attachDerivedRangeMetrics(Context c,NativeStore.Session s,JSONObject packet,NativeStore.Status old){}
}
class CouiAccountRetention {
 static String vehicleKey(Context c,String v){return v.equals(NativeStore.selected.vin)?NativeStore.selected.vehicleAccountId+"-"+v:v;}
 static String recentKey(Context c,String v){return v;}
 static File[] frozenFiles(Context c,String v,String category){return new File[0];}
 static void clearCategory(Context c,String k){}
 static void clearScope(Context c,String scope,String k){}
}
class CouiBatteryTelemetryStore {static volatile Runnable duringRecord;
 static void record(Context c,MonitorIdentity.VehicleTicket t,JSONObject j){
  if(Thread.holdsLock(NativeStore.LOCK)||Thread.holdsLock(MonitorIdentity.GATE))throw new AssertionError("telemetry under identity lock");
  Runnable action=duringRecord;if(action!=null)action.run();
 }
 static void clearAll(Context c){}static void clearScope(Context c,String key,String owner,String vin){}}
class MonitorIdentity {
 static final Object GATE=new Object(); static volatile boolean enabled=true; static long generation;
 static void background(boolean on){synchronized(GATE){if(enabled!=on){enabled=on;generation++;}}}
 static class AccountTicket{}
 static boolean commitIfAuthorized(Context c,AccountTicket t,Runnable r){throw new AssertionError("unexpected account packet");}
 static class VehicleTicket {final String vehicleKey,vin,name="synthetic";final long version=generation;
 volatile NativeStore.Status scoped=new NativeStore.Status();final NativeStore.Session session;volatile boolean lease=true,member=true;
 VehicleTicket(String owner,String vin){this.vin=vin;vehicleKey=owner+"-"+vin;session=new NativeStore.Session(owner,"uid-"+owner,vin);}}
 static NativeStore.Session session(VehicleTicket t){return t.session;}
 static boolean authorized(Context c,VehicleTicket t,String phase){return enabled&&t.version==generation&&t.lease&&t.member;}
 static boolean historyAuthorized(Context c,VehicleTicket t){return t.member;}
 static boolean commitVehicle(Context c,VehicleTicket t,Runnable r){return commitIfAuthorized(c,t,r);}
 static boolean commitIfAuthorized(Context c,VehicleTicket t,Runnable r){synchronized(GATE){if(!authorized(c,t,"commit"))return false;r.run();return true;}}
 static boolean commitHistory(Context c,VehicleTicket t,Runnable r){synchronized(GATE){if(!historyAuthorized(c,t))return false;r.run();return true;}}
}
class WidgetProviders {static void updateAll(Context c){}}
class MonitorService {static void refreshServiceReadingNow(){}}
class AppState {static boolean foreground;}
class MessageNotifier {static boolean notifyUnread(Context c,NativeStore.Session s){return false;}}
class PendingEvents {
 static final String START="start",STOP="stop";
 static boolean current(Context c,NativeStore.Session s,boolean vehicle){return NativeStore.sameVehicle(c,s);}
 static boolean hasStartCycle(Object... a){return false;}
 static void forget(Object... a){}static void suppress(Object... a){}
}
class Alerts {static void checkStatus(Object... a){}}
class Notify {
 static void withScope(AppLog.Scope scope,Runnable r){r.run();}
 static void cancelMessage(Object... a){}static void cancelAllCharge(Object... a){}
 static void cancelChargeProgress(Object... a){}static void cancelChargeStop(Object... a){}
 static void pendingStart(Object... a){}static void pendingStop(Object... a){}
 static boolean chargeFull(Object... a){return false;}static void chargeProgress(Object... a){}
 static void retryVehicleEvents(Object... a){}
}
