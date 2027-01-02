package io.github.lswlc33.zeehowebnext;
import android.content.*;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;import java.util.function.*;import org.json.*;
// Android, API and canonical storage boundaries only. Polling, queue and Service are production.
class NativeStore {
 static final Object LOCK=new Object(); static boolean background=true;static Session now=new Session("B");
 static class Session {String accountId,vehicleAccountId,token,uid,vehicleToken,vin="SYNTHETIC";long epoch=1;
 Session(String id){accountId=vehicleAccountId=token=vehicleToken=uid=id;}boolean vehicleReady(){return true;}}
 static class Status {boolean chargeKnown;int charge,lock;long updatedAt,batteryAt,msgAt;}
 static boolean backgroundEnabled(Context c){return background;}static long backgroundGeneration(){return 1;}
 static boolean monitorConfigured(Context c){return true;}static Session snapshot(Context c){return now;}
 static boolean sameVehicle(Context c,Session s){return s==now;}static Status status(Context c){return new Status();}
 static final Status sampled=new Status();
 static Status statusFor(Context c,Object t){return t instanceof MonitorIdentity.VehicleTicket?sampled:new Status();}static void cleanLegacySnapshots(Context c){}
 static int[] widgetIds(Context c){return new int[0];}static String widgetEffectiveVin(Context c,int id){return "";}
 static Session vehicleSession(Context c,String vin){return null;}static SharedPreferences scopeSp(Context c,String key){return c.getSharedPreferences(key,0);}
}
class MonitorIdentity {
 static class AccountTicket {String accountKey,credentialVersion="v1";AccountTicket(String k){accountKey=k;}}
 static class VehicleTicket {AccountTicket accountTicket;String vin,vehicleKey,selectionVersion="synthetic-selection";}
 static final AccountTicket A=new AccountTicket("A"),B=new AccountTicket("B");
 static List<AccountTicket> accounts(Context c){return List.of(A,B);}static List<VehicleTicket> pollingVehicles(Context c){return List.of();}
  static String physicalVehicleKey(String vin){return "vin:"+vin;}
  static boolean currentVehicle(Context c,VehicleTicket t){return authorized(c,t,"sample");}
  static boolean commitVehicle(Context c,VehicleTicket t,Runnable r){return commitIfAuthorized(c,t,r);}
 static void refreshWidgets(Context c,List<NativeStore.Session>s,boolean manual){}static VehicleTicket widget(Context c,NativeStore.Session s){return null;}
 static NativeStore.Session session(AccountTicket t){return new NativeStore.Session(t.accountKey);}static NativeStore.Session session(VehicleTicket t){return session(t.accountTicket);}
 static boolean authorized(Context c,Object t,String phase){return NativeStore.background;}
 static boolean commitIfAuthorized(Context c,Object t,Runnable action){if(!NativeStore.background)return false;action.run();return true;}
}
class ApiClient {
 static final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
 static final AtomicInteger concurrent=new AtomicInteger(),maximum=new AtomicInteger();
 static final Map<String,AtomicInteger> ownerRunning=new ConcurrentHashMap<>(),ownerMax=new ConcurrentHashMap<>(),requests=new ConcurrentHashMap<>();
 final String token;ApiClient(String token,AppLog.Scope s){this.token=token;}
 static class Result {JSONObject value;Result(JSONObject v){value=v;}void discard(String reason){}}
 static AppLog.Scope accountScope(Context c,NativeStore.Session s,String source,String run,boolean vehicle){return new AppLog.Scope();}
 Result msgList(String uid,int count,int page){
  int n=concurrent.incrementAndGet();maximum.accumulateAndGet(n,Math::max);
  int owner=ownerRunning.computeIfAbsent(token,k->new AtomicInteger()).incrementAndGet();ownerMax.computeIfAbsent(token,k->new AtomicInteger()).accumulateAndGet(owner,Math::max);
  requests.computeIfAbsent(token,k->new AtomicInteger()).incrementAndGet();
  try {if(token.equals("A")){entered.countDown();if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("synthetic A not released");}
   return new Result(new JSONObject().put("messageVOList",new JSONArray()));
  }catch(InterruptedException e){throw new RuntimeException(e);}finally{concurrent.decrementAndGet();ownerRunning.get(token).decrementAndGet();}
 }
 Result integralTotal(String uid){return new Result(new JSONObject());}
 Result userInfo(String uid){return new Result(new JSONObject());}
 static int rides,months,tires;
 Result rideMonth(String vin,String month){months++;return vehicleHome(vin);}
 Result vehicleHome(String v){if(!"sample-car".equals(v))throw new AssertionError("unexpected vehicle");return new Result(new JSONObject());}Result batteryInfo(String v){return vehicleHome(v);}
 Result rideHome(String v){rides++;return vehicleHome(v);}Result vehicleSetItems(String v){tires++;return vehicleHome(v);}Result tireMonitor(String v,Result h,Result i){return vehicleHome(v);}
 static Object tireSensorType(Result h,Result i,String v){return null;}static JSONObject obj(Result r){return r==null?null:r.value;}
}
class StatusFeed {
 static final Map<String,AtomicInteger> commits=new ConcurrentHashMap<>();
 static void apply(Context c,JSONObject j,MonitorIdentity.AccountTicket t,AppLog.Scope s){commits.computeIfAbsent(t.accountKey,k->new AtomicInteger()).incrementAndGet();}
 static void apply(Context c,JSONObject j,MonitorIdentity.VehicleTicket t,AppLog.Scope s){NativeStore.sampled.updatedAt=System.currentTimeMillis();}
}
class Poller {
 static final long RIDE_INTERVAL_MS=600000,TIRE_INTERVAL_MS=1200000;
 static void poll(Context c,BooleanSupplier g,String s){MonitorPolling.run(c,false,g,s);}
 static void unsubscribe(BooleanSupplier g){MonitorPolling.unsubscribe(g);}
 static class TimedResult {final ApiClient.Result result;final long requestAt,receivedAt;TimedResult(ApiClient.Result r,long a,long b){result=r;requestAt=a;receivedAt=b;}
 boolean ok(){return result!=null;}boolean auth(){return false;}JSONObject object(int i){return ApiClient.obj(result);}}
 static JSONObject packet(TimedResult h,TimedResult b,TimedResult m,String vin,long ha,long ba,long ma){return new JSONObject();}
 static void putUserFields(JSONObject j,JSONObject user){}static void putRideMonthDays(JSONObject j,JSONObject ride,String month){}
 static void putExtras(JSONObject j,JSONObject r,JSONObject s,Object t){}static void putTireFields(JSONObject a,JSONObject b){}
}
class AppLog {static class Scope {Scope withRun(String r){return this;}}static Scope account(Context c,String a,String n,String s){return new Scope();}static Scope application(Context c,String s){return new Scope();}static void event(Scope s,String a,String b,String c,String d,String e){}}
class Notify {static final int ID_SERVICE=1;static boolean serviceOn(Context c){return false;}static void ensureChannels(Context c){}static android.app.Notification service(Context c){return new android.app.Notification();}static boolean updateServiceReading(Context c,CouiMonitorNotification.Content r){return true;}static void cancelService(Context c){}static void foregroundResult(Context c,AppLog.Scope s,int id,android.app.Notification n,boolean b,String r){}}
class CouiMonitorNotification {record Content(long at){}static Content content(Context c,NativeStore.Session s,NativeStore.Status t){return new Content(t.updatedAt);}}
class BackgroundProtection {static void runtimeChanged(Context c){}}class RootSupervisor {static long retryAt(){return 0;}static void coolingDown(Context c,long t){}}
class WidgetProviders {static boolean anyBound(Context c){return true;}}class MonitorScheduler {static void ensure(Context c){}}class AutoTaskScheduler {static void ensure(Context c){}}
class WebCache {}
class BatteryHistory {static void flush(Context c){}}class UpdateChecker {static void backgroundTick(Context c){}}
