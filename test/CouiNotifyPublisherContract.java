package io.github.lswlc33.zeehowebnext;

import android.app.*;
import android.content.*;
import org.json.JSONObject;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** Synthetic Android/canonical boundaries. Notify.java is compiled and executed in its entirety. */
public final class CouiNotifyPublisherContract {
    static Context c; static int passed, assertions; static final List<String> failures=new ArrayList<>();
    static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
    interface Checked {void run() throws Exception;}
    static void scenario(String name,Checked action)throws Exception{
        reset();try{action.run();flushLogs();System.out.println("PASS "+name);passed++;}catch(Throwable failure){failures.add(name+": "+failure);System.out.println("FAIL "+name+": "+failure);failure.printStackTrace(System.out);}
    }
    static Object field(String name)throws Exception{Field f=Notify.class.getDeclaredField(name);f.setAccessible(true);return f.get(null);}
    static void clearProcessState()throws Exception{
        Field f=Notify.class.getDeclaredField("monitorInstalled");f.setAccessible(true);f.setBoolean(null,false);
        ((Map<?,?>)field("SUBMITTED_SCOPES")).clear();Class<?> progress=Class.forName(Notify.class.getName()+"$Progress");Field seen=progress.getDeclaredField("SEEN");seen.setAccessible(true);((Map<?,?>)seen.get(null)).clear();
    }
    static void reset()throws Exception{
        flushLogs();c=new Context();NativeStore.reset();MonitorIdentity.reset();PendingEvents.versions.clear();NotifyLog.rows.clear();clearProcessState();
        c.manager.beforeNotify=(tag,id)->{if(tag!=null&&tag.startsWith("mon|")){check(Thread.holdsLock(MonitorIdentity.GATE)&&Thread.holdsLock(Notify.CARD_LOCK),"system submission escaped canonical/card gate");}};
        Notify.ensureChannels(c);
    }
    static void flushLogs()throws Exception{((ExecutorService)field("MONITOR_LOG")).submit(()->{}).get(5,TimeUnit.SECONDS);}
    static MonitorIdentity.VehicleTicket car(String owner,String key,String vin){
        var t=new MonitorIdentity.VehicleTicket(new MonitorIdentity.AccountTicket(owner),key,vin);MonitorIdentity.targets.add(t);NativeStore.states.put(key,status(vin));return t;
    }
    static NativeStore.Status status(String vin){NativeStore.Status s=new NativeStore.Status();s.vin=vin;s.vehicleName="Synthetic vehicle";s.chargeKnown=true;s.charge=1;s.soc=53;s.power=321;s.fullMin=41;s.updatedAt=System.currentTimeMillis();s.batteryAt=s.updatedAt;return s;}
    static void canonical(MonitorIdentity.VehicleTicket t){NativeStore.Status s=NativeStore.states.get(t.vehicleKey);StatusFeed.sink.vehicle(c,t,s,s,new JSONObject(),NativeStore.ownerScope(c,MonitorIdentity.session(t),"poll"));}
    static String key(MonitorIdentity.VehicleTicket t){return NotificationManager.key(Notify.monitorVehicleTag(t.vehicleKey,"charge_progress"),Notify.ID_CHARGE);}
    static int posts(MonitorIdentity.VehicleTicket t){return c.manager.submissions.getOrDefault(key(t),0);}
    static Notification card(MonitorIdentity.VehicleTicket t){var a=c.manager.active.get(key(t));return a==null?null:a.getNotification();}
    static void redraw(){Notify.refreshBatteryDisplay(c);}
    static void seed(String tag,int id){c.manager.notify(tag,id,new Notification.Builder(c,Notify.CH_CHARGE).setVisibility(Notification.VISIBILITY_PUBLIC).build());}
    static void oneShot(MonitorIdentity.VehicleTicket t)throws Exception{
        Method m=Notify.class.getDeclaredMethod("postMonitorVehicle",Context.class,MonitorIdentity.VehicleTicket.class,AppLog.Scope.class,String.class,int.class,double.class,NativeStore.Status.class);m.setAccessible(true);
        synchronized(MonitorIdentity.GATE){synchronized(Notify.CARD_LOCK){check((Boolean)m.invoke(null,c,t,new AppLog.Scope(t.accountTicket.accountKey),PendingEvents.STOP,53,-1d,null),"one-shot system submission failed");}}
    }
    static void revoke(MonitorIdentity.VehicleTicket t,MonitorIdentity.RevocationReason reason){MonitorIdentity.revoke(c,t,reason);}
    static boolean routeValid(MonitorIdentity.VehicleTicket t,Notification n){List<String> p=n.contentIntent.intent.data.getPathSegments();return Notify.monitorRouteValid(c,"vehicle",p.get(0),p.get(1),MonitorIdentity.session(t).vehicleToken,p.get(2));}
    public static void main(String[]args)throws Exception{
        try{
            scenario("canonical then settings redraw shares card, receipt, privacy and scope log",()->{
                var a=car("owner-a","scope-a","same-synthetic-vin");canonical(a);Notification n=card(a);
                check(n!=null&&n.visibility==Notification.VISIBILITY_PRIVATE&&n.publicVersion!=null,"private/publicVersion missing");
                check(n.publicVersion.text==null&&n.publicVersion.subText==null&&n.publicVersion.title.equals(c.getString(R.string.app_name)),"publicVersion exposed vehicle/account data");
                check(n.contentIntent.intent.action.equals(Notify.MONITOR_OPEN)&&routeValid(a,n),"canonical click receipt missing");
                redraw();Notify.chargeProgress(c,status("untrusted-ui-vin"));canonical(a);check(posts(a)==1&&!c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_CHARGE)),"unchanged redraw duplicated or legacy card revived");
                PanelStore.scale=2;redraw();Notification changed=card(a);check(posts(a)==2&&changed.text.contains("642 W")&&changed.text.contains("预计 ")&&changed.text.contains("充满"),"setting scale/ETA failed immediate visible redraw");
                canonical(a);check(posts(a)==2,"poll ignored setting redraw successful signature");flushLogs();
                check(NotifyLog.rows.stream().anyMatch(row->row.contains("scope-a")&&row.contains(Notify.monitorVehicleTag(a.vehicleKey,"charge_progress"))),"submitted scope/tag log absent");
                check(((Map<?,?>)field("SUBMITTED_SCOPES")).containsKey(key(a)),"tracking not keyed by complete object");
            });
            scenario("settings first and delayed onStop redraw then canonical submit once",()->{
                var a=car("owner-b","scope-b","synthetic-vin-b");a.foreground=true;redraw();check(posts(a)==0,"foreground submitted");
                ExecutorService io=Executors.newSingleThreadExecutor();CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
                try{Future<?> queued=io.submit(()->{entered.countDown();await(release);redraw();});check(entered.await(5,TimeUnit.SECONDS),"display queue not entered");a.foreground=false;release.countDown();queued.get(5,TimeUnit.SECONDS);}finally{release.countDown();io.shutdownNow();}
                canonical(a);check(posts(a)==1&&card(a)!=null,"onStop/first redraw has duplicate or missing card");
                a.foreground=true;redraw();check(card(a)==null,"foreground target not suppressed");a.foreground=false;canonical(a);check(posts(a)==2,"target could not resume after suppression");
            });
            scenario("parallel canonical and redraw isolate owners with same VIN and PendingIntents",()->{
                var a=car("owner-c","scope-c","shared-synthetic-vin");var b=car("owner-d","scope-d","shared-synthetic-vin");
                ExecutorService pool=Executors.newFixedThreadPool(3);try{Future<?> f=pool.submit(()->canonical(a));Future<?> g=pool.submit(CouiNotifyPublisherContract::redraw);Future<?> h=pool.submit(()->canonical(b));f.get(5,TimeUnit.SECONDS);g.get(5,TimeUnit.SECONDS);h.get(5,TimeUnit.SECONDS);}finally{pool.shutdownNow();}
                check(posts(a)==1&&posts(b)==1&&card(a)!=null&&card(b)!=null,"parallel double submit/cross owner collision");
                check(card(a).contentIntent!=card(b).contentIntent&&!card(a).contentIntent.intent.data.toString().equals(card(b).contentIntent.intent.data.toString()),"PendingIntent alias across owners");
                a.foreground=true;redraw();check(card(a)==null&&card(b)!=null&&posts(b)==1,"current object suppression cancelled other owner");
                NativeStore.states.get(b.vehicleKey).charge=0;redraw();check(card(b)==null,"stopped charging did not precisely remove progress");
            });
            scenario("permission channel and submit failure recover without consuming successful signature",()->{
                var a=car("owner-e","scope-e","synthetic-vin-e");c.permission=-1;redraw();canonical(a);check(posts(a)==0,"permission blocked submit counted");c.permission=0;
                c.manager.getNotificationChannel(Notify.CH_CHARGE).importance=0;redraw();check(posts(a)==0,"blocked channel counted");c.manager.getNotificationChannel(Notify.CH_CHARGE).importance=2;
                c.manager.fail=true;redraw();check(posts(a)==0,"throwing system submit consumed receipt");c.manager.fail=false;redraw();canonical(a);check(posts(a)==1,"recovery duplicate or signature lost");
                NativeStore.disabled.add(NativeStore.N_CHARGE_PROGRESS);Notify.cancelGroup(c,NativeStore.N_CHARGE_PROGRESS);check(card(a)==null,"group off left progress");redraw();check(posts(a)==1,"group off rebuilt progress");NativeStore.disabled.clear();redraw();check(posts(a)==2&&routeValid(a,card(a)),"group reenable failed to resume fresh card");
            });
            for(var reason:MonitorIdentity.RevocationReason.values())scenario("precise revoke and stale redraw: "+reason,()->{
                var a=car("owner-f","scope-f","same-synthetic-vin");var b=car("owner-g","scope-g","same-synthetic-vin");canonical(a);canonical(b);Notification progress=card(a);oneShot(a);
                Notification one=c.manager.active.get(NotificationManager.key(Notify.monitorVehicleTag(a.vehicleKey,PendingEvents.STOP),Notify.ID_STOP)).getNotification();
                MonitorIdentity.beforeCommit=()->revoke(a,reason);redraw();check(card(a)==null&&card(b)!=null&&posts(a)==1,"revoked/stale redraw resurrected or cancelled wrong vehicle");
                boolean expired=reason==MonitorIdentity.RevocationReason.LEASE_EXPIRED;
                check(c.manager.active.containsKey(NotificationManager.key(Notify.monitorVehicleTag(a.vehicleKey,PendingEvents.STOP),Notify.ID_STOP))==expired,"lease/hard revoke one-shot cancellation mismatch");
                check(routeValid(a,one)==expired,"lease/hard revoke retained route incorrectly");
                check(expired||!routeValid(a,progress),"hard revoke retained prior progress receipt");
                check(!((Map<?,?>)field("SUBMITTED_SCOPES")).containsKey(key(a))&&((Map<?,?>)field("SUBMITTED_SCOPES")).containsKey(key(b)),"scope tracking cancellation hit wrong key");
            });
            scenario("cold process removes only old singleton and rebuilds canonical snapshots",()->{
                var a=car("owner-h","scope-h","synthetic-vin-h");canonical(a);oneShot(a);seed(null,Notify.ID_CHARGE);seed(null,Notify.ID_SERVICE);seed(null,Notify.ID_RIDE);
                clearProcessState();Notify.ensureChannels(c);
                check(!c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_CHARGE))&&card(a)==null,"cold migration kept singleton/surviving progress");
                check(c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_SERVICE))&&c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_RIDE))&&c.manager.active.containsKey(NotificationManager.key(Notify.monitorVehicleTag(a.vehicleKey,PendingEvents.STOP),Notify.ID_STOP)),"cold migration cancelled service/ride/one-shot");
                redraw();check(posts(a)==2&&card(a)!=null,"cold process did not rebuild authorized progress");
                Notify.cancelAll(c);check(card(a)!=null&&c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_RIDE))&&c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_SERVICE)),"legacy account clear cancelled monitor/service/ride");
            });
            scenario("stale, mismatched, widget-only and disabled snapshots never publish",()->{
                var a=car("owner-i","scope-i","synthetic-vin-i");NativeStore.states.get(a.vehicleKey).updatedAt=System.currentTimeMillis()-31*60_000;NativeStore.states.get(a.vehicleKey).batteryAt=0;redraw();check(posts(a)==0,"stale snapshot published");
                NativeStore.states.put(a.vehicleKey,status("other-vin"));redraw();check(posts(a)==0,"mismatched snapshot published");
                NativeStore.states.put(a.vehicleKey,status(a.vin));a.accountTicket.origin="widget";redraw();check(posts(a)==0,"widget-only created monitor card");a.accountTicket.origin="monitor";
                NativeStore.background=false;redraw();canonical(a);check(posts(a)==0,"background off authorized publication");NativeStore.background=true;redraw();check(posts(a)==1,"background reenable unable to redraw authorized sample");
            });
            System.out.println("RESULT "+passed+" passed, "+failures.size()+" failed; "+assertions+" assertions (complete production Notify runtime; synthetic Android/canonical boundaries)");
            if(!failures.isEmpty())throw new AssertionError(failures.toString());
        }finally{((ExecutorService)field("MONITOR_LOG")).shutdownNow();}
    }
    static void await(CountDownLatch latch){try{if(!latch.await(5,TimeUnit.SECONDS))throw new AssertionError("synthetic display queue timeout");}catch(InterruptedException e){throw new RuntimeException(e);}}
}
final class NativeStore {
    static final Object LOCK=new Object();static final Map<String,Status> states=new HashMap<>();static final Set<String> disabled=new HashSet<>();static boolean background=true;
    static final String N_MESSAGE="message",N_CHARGE_START="start",N_CHARGE_PROGRESS="progress",N_CHARGE_FULL="full",N_CHARGE_STOP="stop",N_LOW="low",N_OFFLINE="offline",N_TIRE="tire",N_AUTH="auth",N_TASK="task",N_CAPTURE="capture",N_ACTION="action",N_SERVICE="service";
    static void reset(){states.clear();disabled.clear();background=true;PanelStore.scale=1;}
    static boolean notifyOn(Context c,String group){return !disabled.contains(group);}static boolean backgroundEnabled(Context c){return background;}
    static SharedPreferences scopeSp(Context c,String scope){return c.getSharedPreferences(scope,0);}static Status statusFor(Context c,MonitorIdentity.VehicleTicket t){CouiNotifyPublisherContract.check(Thread.holdsLock(MonitorIdentity.GATE),"snapshot read outside gate");return states.get(t.vehicleKey);}
    static AppLog.Scope ownerScope(Context c,Session s,String origin){CouiNotifyPublisherContract.check(!Thread.holdsLock(MonitorIdentity.GATE),"scope account lookup under gate");return new AppLog.Scope(s.accountId);}
    static AppLog.Scope journalScope(Object...v){return new AppLog.Scope("synthetic");}static AppLog.Scope accountScope(Object...v){return new AppLog.Scope("synthetic");}
    static Session snapshot(Context c){return new Session("synthetic-current");}static Set<String> sentMessageTags(Object...v){return Set.of();}static boolean messageSent(Object...v){return false;}static void markMessageSent(Object...v){}
    static long vehicleAuthFailedAt(Object...v){return 0;}static long authFailedAt(Object...v){return 0;}static boolean vehicleAuthFailed(Object...v){return false;}static boolean authFailed(Object...v){return false;}static void setStopNotified(Object...v){}static void setTaskIds(Object...v){}static String taskIds(Object...v){return "";}static String prizeType(Object...v){return "";}
    static final class Session{String token="synthetic-account-secret",vehicleToken="synthetic-owner-secret",name="Synthetic",accountId;Session(String id){accountId=id;}}
    static final class Status{long updatedAt,batteryAt,msgAt;boolean chargeKnown;int charge,soc=-1,power,fullMin,noRead,online,chargedMin;String vin="",vehicleName="",eta="",msgTitle="",charged="";}
}
final class MonitorIdentity{
    static final Object GATE=new Object();static final List<VehicleTicket> targets=new ArrayList<>();static Runnable beforeCommit;static ReasonedRevocationListener listener;
    enum RevocationReason{LEASE_EXPIRED,CLOCK_INVALID,ACCOUNT_REMOVED,CREDENTIAL_CHANGED,MEMBERSHIP_REMOVED,BACKGROUND_DISABLED}
    interface ReasonedRevocationListener{void revoked(Context c,RevocationEvent event);}
    static final class RevocationEvent{final Map<String,RevocationReason> accountReasons=new HashMap<>(),vehicleReasons=new HashMap<>();}
    static final class AccountTicket{final String accountKey;String origin="monitor";boolean allowed=true;AccountTicket(String key){accountKey=key;}}
    static final class VehicleTicket{final AccountTicket accountTicket;final String vehicleKey,vin,name="Synthetic Vehicle";boolean allowed=true,foreground;VehicleTicket(AccountTicket a,String key,String vin){accountTicket=a;vehicleKey=key;this.vin=vin;}}
    static void reset(){targets.clear();beforeCommit=null;listener=null;}
    static void addReasonedRevocationListener(ReasonedRevocationListener l){listener=l;}
    static List<VehicleTicket> vehicles(Context c){CouiNotifyPublisherContract.check(!Thread.holdsLock(GATE),"canonical enumeration inside gate");return new ArrayList<>(targets);}
    static NativeStore.Session session(VehicleTicket t){return new NativeStore.Session(t.accountTicket.accountKey);}static NativeStore.Session session(AccountTicket t){return new NativeStore.Session(t.accountKey);}
    static boolean commitIfAuthorized(Context c,VehicleTicket t,Runnable r){synchronized(GATE){Runnable hook=beforeCommit;beforeCommit=null;if(hook!=null)hook.run();if(!t.allowed||!t.accountTicket.allowed||!NativeStore.background)return false;r.run();return true;}}
    static boolean isForegroundVehicle(VehicleTicket t){return t.foreground;}
    static void revoke(Context c,VehicleTicket t,RevocationReason reason){synchronized(GATE){t.allowed=false;RevocationEvent event=new RevocationEvent();event.vehicleReasons.put(t.vehicleKey,reason);if(reason==RevocationReason.ACCOUNT_REMOVED||reason==RevocationReason.CREDENTIAL_CHANGED){t.accountTicket.allowed=false;event.accountReasons.put(t.accountTicket.accountKey,reason);}listener.revoked(c,event);}}
}
final class StatusFeed{static MonitorSink sink;interface MonitorSink{void vehicle(Context c,MonitorIdentity.VehicleTicket t,NativeStore.Status s,NativeStore.Status old,JSONObject accepted,AppLog.Scope scope);void account(Context c,MonitorIdentity.AccountTicket t,NativeStore.Status s,JSONObject accepted,AppLog.Scope scope);}static void setMonitorSink(MonitorSink s){sink=s;}static boolean freshVehicle(NativeStore.Status s){return true;}}
final class PendingEvents{
    static final String START="charge_start",STOP="charge_stop",FULL="charge_full",LOW="low",OFFLINE="offline",TIRE_FRONT="tire_front",TIRE_REAR="tire_rear",AUTH="auth",VEHICLE_AUTH="vehicle_auth";static final String[]MONITOR_KINDS={START,STOP,FULL,LOW,OFFLINE,TIRE_FRONT,TIRE_REAR};static final Map<String,Long>versions=new HashMap<>();
    static String group(String kind){switch(kind){case START:return NativeStore.N_CHARGE_START;case STOP:return NativeStore.N_CHARGE_STOP;case FULL:return NativeStore.N_CHARGE_FULL;case "charge_progress":return NativeStore.N_CHARGE_PROGRESS;default:return kind;}}
    static long monitorGroupVersion(Context c,String group){return versions.getOrDefault(group,0L);}static void invalidateMonitorGroup(Context c,String group){versions.merge(group,1L,Long::sum);}static void revokeMonitor(Object...v){}static void forget(Object...v){}static JSONObject data(Object...v){return null;}static boolean attempt(Context c,Object t,String kind,BooleanSupplier action){return action.getAsBoolean();}static boolean current(Object...v){return true;}static void raise(Object...v){}static void suppress(Object...v){}static void clearCharge(Object...v){}static void clearVehicle(Object...v){}static void clearGroup(Object...v){}static void clearAll(Object...v){}
}
final class AppLog{static final class Scope{final String account,accountId;Scope(String key){account=key;accountId=key;}}}
final class NotifyLog{static final List<String>rows=Collections.synchronizedList(new ArrayList<>());static void trace(Object...v){save(v);}static void record(Object...v){save(v);}static void save(Object[]v){StringBuilder s=new StringBuilder();for(Object x:v)s.append(x instanceof AppLog.Scope?((AppLog.Scope)x).account:x).append('|');rows.add(s.toString());}}
final class PanelStore{static int scale=1;static int batteryDisplayScale(Object...v){return scale;}}
final class Alerts{static void raiseMonitor(Object...v){}static void checkStatus(Object...v){}}
final class MessageNotifier{static void notifyUnread(Object...v){}static void revokeMonitor(Object...v){}}
final class CouiMainActivity{}
final class AutoCaptureService{static final String ACTION_STOP="stop";}
final class RideService{static final String ACTION_STOP="stop",EXTRA_RECORDING_ID="id";}
final class MonitorService{static boolean isForeground(){return true;}static void refreshServiceNotificationNow(Object...v){}}
final class CouiGaugePolicy{static int gearCode(Object...v){return -1;}}
final class CouiMonitorNotification{static final class Content{String getTitle(){return "Synthetic";}String getText(){return "Synthetic";}}}
final class AutoTaskRunner{static final class Account{String label="";}static final class Control{Account account;AppLog.Scope logScope;boolean active(Object...v){return false;}String accountId(){return "";}}}
