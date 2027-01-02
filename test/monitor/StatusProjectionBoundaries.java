package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import java.util.*;
import java.util.concurrent.Callable;
import org.json.JSONObject;

// Unrelated IO / Android effects only. Production source validation and merge logic remain intact.
final class StatusProjectionHooks {
 static Runnable afterSource;
 static void afterSourceCapture(){Runnable hook=afterSource;afterSource=null;if(hook!=null)hook.run();}
}
final class AppLog {
 static final class Scope { String accountId="synthetic"; Scope withRun(String id){return this;} }
 static Scope scope(Context c,NativeStore.Session s,String source){return new Scope();}
 static Scope account(Context c,String id,String name,String source){return new Scope();}
 static void event(Scope s,String a,String b,String d,String e,String f){}
}
final class AccountPool {
 static final class Entry {String id="",token="",uid="",label="";boolean sameCredential(Entry o){return o!=null&&id.equals(o.id)&&token.equals(o.token)&&uid.equals(o.uid);}}
 static Entry find(Context c,String id){return null;}
 static List<Entry> participants(Context c){return Collections.emptyList();}
}
final class AutoTaskScheduler {static void cancel(Context c){}}
final class Notify {static void cancelAll(Context c){}static void cancelVehicle(Context c){}}
final class BatteryHistory {
 static <T>T retentionLocked(Context c,Callable<T> work)throws Exception{return work.call();}
 static void retentionAssertIdle(){}
 static void record(Object... args){}
}
final class ChargeLog {
 static void retentionDrain(Context c){}
 static <T>T migrationLocked(Callable<T> work)throws Exception{return work.call();}
 static void recordHistory(Object... args){}
}
final class CouiBatteryTelemetryStore {
 static void record(Context c,MonitorIdentity.VehicleTicket t,JSONObject j){
  if(Thread.holdsLock(NativeStore.LOCK))throw new AssertionError("telemetry under NativeStore.LOCK");
 }
}
class BaseWidget {}
final class WidgetProviders {
 static List<Class<? extends BaseWidget>> allClasses(){return Collections.emptyList();}
 static int updates; static void updateAll(Context c){updates++;}
}
final class WidgetStats {
 static final int SLOTS=6,SLOTS_4X2=2,SLOTS_2X2=1;
 static final class Field {String id;boolean retired;}
 static List<Field> resolve(List<String> ids,int slots,boolean charging){return Collections.emptyList();}
 static Field byId(String id){return null;}
}
final class CouiRangeStore {
 static Runnable afterRangeRead;
 static void attachDerivedRangeMetrics(Context c,NativeStore.Session s,JSONObject packet,NativeStore.Status old){
  if(afterRangeRead!=null)afterRangeRead.run();
 }
}
final class BatteryReading {
 static final long MAX_GAP_MS=300_000L;
 static int chargeState(Object home,Object battery,String text){throw new AssertionError("unexpected charge text in projection test");}
}
final class MonitorService {static void refreshServiceReadingNow(){}}
final class PendingEvents {
 static boolean current(Context c,NativeStore.Session s,boolean vehicle){return vehicle?NativeStore.sameVehicle(c,s):NativeStore.sameAccount(c,s);}
}
