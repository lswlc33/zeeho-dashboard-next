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
        flushLogs();c=new Context();NativeStore.reset();MonitorIdentity.reset();Alerts.raised.clear();NotifyLog.rows.clear();clearProcessState();
        c.manager.beforeNotify=(tag,id)->{if(tag!=null&&tag.startsWith("mon|")){check(Thread.holdsLock(MonitorIdentity.GATE)&&Thread.holdsLock(Notify.CARD_LOCK),"system submission escaped canonical/card gate");}};
        Notify.ensureChannels(c);
    }
    static void flushLogs()throws Exception{((ExecutorService)field("MONITOR_LOG")).submit(()->{}).get(5,TimeUnit.SECONDS);}
    static MonitorIdentity.VehicleTicket car(String owner,String key,String vin){
        key="scope:"+Notify.digest(key);
        var t=new MonitorIdentity.VehicleTicket(new MonitorIdentity.AccountTicket(owner),key,vin);MonitorIdentity.targets.add(t);NativeStore.states.put(key,status(vin));return t;
    }
    static NativeStore.Status status(String vin){NativeStore.Status s=new NativeStore.Status();s.vin=vin;s.vehicleName="Synthetic vehicle";s.chargeKnown=true;s.charge=1;s.soc=53;s.power=321;s.fullMin=41;s.updatedAt=System.currentTimeMillis();s.batteryAt=s.updatedAt;return s;}
    static void canonical(MonitorIdentity.VehicleTicket t){NativeStore.Status s=NativeStore.states.get(t.vehicleKey);StatusFeed.sink.vehicle(c,t,s,s,new JSONObject(),NativeStore.ownerScope(c,MonitorIdentity.session(t),"poll"));}
    static String key(MonitorIdentity.VehicleTicket t){return NotificationManager.key(Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(t.vin),"charge_progress"),Notify.ID_CHARGE);}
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
                PanelStore.dual(c,a.vehicleKey);redraw();Notification changed=card(a);check(posts(a)==2&&changed.text.equals("642W")&&changed.subText!=null&&changed.subText.contains("预计 ")&&changed.subText.contains("充满"),"setting scale/ETA failed immediate visible redraw");
                canonical(a);check(posts(a)==2,"poll ignored setting redraw successful signature");flushLogs();
                check(NotifyLog.rows.stream().anyMatch(row->row.contains("owner-a")&&row.contains(Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(a.vin),"charge_progress"))),"submitted scope/tag log absent");
                check(((Map<?,?>)field("SUBMITTED_SCOPES")).containsKey(key(a)),"tracking not keyed by complete object");
            });
            scenario("frozen owner display scale avoids native route lock during publication",()->{
                var a=car("display-owner","display-owner-scope","synthetic-display-vin");
                var b=car("display-shared","display-shared-scope",a.vin);
                PanelStore.dual(c,b.vehicleKey);canonical(a);
                check(card(a).text.equals("321W"),"selected owner inherited another scope display scale");
                PanelStore.dual(c,a.vehicleKey);
                CountDownLatch locked=new CountDownLatch(1),release=new CountDownLatch(1);
                ExecutorService io=Executors.newFixedThreadPool(2);
                try {
                    Future<?> held=io.submit(()->{synchronized(NativeStore.LOCK){locked.countDown();await(release);}});
                    check(locked.await(5,TimeUnit.SECONDS),"native reader lock not held");
                    Future<?> display=io.submit(CouiNotifyPublisherContract::redraw);display.get(2,TimeUnit.SECONDS);
                    check(card(a).text.equals("642W"),"frozen source scale not reflected while native route lock held");
                    release.countDown();held.get(5,TimeUnit.SECONDS);
                } finally {release.countDown();io.shutdownNow();}
                Collections.swap(MonitorIdentity.targets,0,1);canonical(b);
                check(card(b).text.equals("321W"),"new source inherited former source display scale");
            });
            scenario("settings first and delayed onStop redraw then canonical submit once",()->{
                var a=car("owner-b","scope-b","synthetic-vin-b");a.foreground=true;redraw();check(posts(a)==0,"foreground submitted");
                ExecutorService io=Executors.newSingleThreadExecutor();CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
                try{Future<?> queued=io.submit(()->{entered.countDown();await(release);redraw();});check(entered.await(5,TimeUnit.SECONDS),"display queue not entered");a.foreground=false;release.countDown();queued.get(5,TimeUnit.SECONDS);}finally{release.countDown();io.shutdownNow();}
                canonical(a);check(posts(a)==1&&card(a)!=null,"onStop/first redraw has duplicate or missing card");
                a.foreground=true;redraw();check(card(a)==null,"foreground target not suppressed");a.foreground=false;canonical(a);check(posts(a)==2,"target could not resume after suppression");
            });
            scenario("parallel canonical and redraw isolate different physical vehicles and PendingIntents",()->{
                var a=car("owner-c","scope-c","shared-synthetic-vin");var b=car("owner-d","scope-d","different-synthetic-vin");
                ExecutorService pool=Executors.newFixedThreadPool(3);try{Future<?> f=pool.submit(()->canonical(a));Future<?> g=pool.submit(CouiNotifyPublisherContract::redraw);Future<?> h=pool.submit(()->canonical(b));f.get(5,TimeUnit.SECONDS);g.get(5,TimeUnit.SECONDS);h.get(5,TimeUnit.SECONDS);}finally{pool.shutdownNow();}
                check(posts(a)==1&&posts(b)==1&&card(a)!=null&&card(b)!=null,"parallel double submit/cross owner collision");
                check(card(a).contentIntent!=card(b).contentIntent&&!card(a).contentIntent.intent.data.toString().equals(card(b).contentIntent.intent.data.toString()),"PendingIntent alias across owners");
                a.foreground=true;redraw();check(card(a)==null&&card(b)!=null&&posts(b)==1,"current object suppression cancelled other owner");
                NativeStore.states.get(b.vehicleKey).charge=0;redraw();check(card(b)==null,"stopped charging did not precisely remove progress");
            });
            scenario("one VIN uses one card and charge phase through account handoff",()->{
                var a=car("physical-owner","physical-scope-a","one-physical-synthetic-vin");
                var b=car("physical-shared","physical-scope-b",a.vin);
                NativeStore.Status before=status(a.vin);before.chargeKnown=false;
                StatusFeed.sink.vehicle(c,a,NativeStore.states.get(a.vehicleKey),before,new JSONObject().put("charging",1),new AppLog.Scope(a.accountTicket.accountKey));
                Notification original=card(a);canonical(b);redraw();
                check(original!=null&&posts(a)==1&&c.manager.active.values().stream().filter(n->n.getId()==Notify.ID_CHARGE).count()==1,"same VIN duplicated card");
                check(Alerts.raised.getOrDefault(MonitorIdentity.physicalVehicleKey(a.vin)+"|"+PendingEvents.START,0)==1,"initial charge start absent");
                b.foreground=true;redraw();check(card(a)==null,"same VIN foreground under shared account did not suppress owner card");b.foreground=false;
                revoke(a,MonitorIdentity.RevocationReason.LEASE_EXPIRED);
                StatusFeed.sink.vehicle(c,b,NativeStore.states.get(b.vehicleKey),before,new JSONObject().put("charging",1),new AppLog.Scope(b.accountTicket.accountKey));
                Notification replacement=card(b);
                check(replacement!=null&&replacement.contentIntent!=original.contentIntent&&routeValid(b,replacement),"source handoff kept stale account receipt");
                check(Alerts.raised.getOrDefault(MonitorIdentity.physicalVehicleKey(a.vin)+"|"+PendingEvents.START,0)==1,"handoff generated a second charge start");
                NativeStore.Status stale=NativeStore.states.get(b.vehicleKey);long currentAt=stale.updatedAt;stale.updatedAt=currentAt-1;stale.batteryAt=currentAt-1;stale.charge=0;
                StatusFeed.sink.vehicle(c,b,stale,stale,new JSONObject().put("charging",0),new AppLog.Scope(b.accountTicket.accountKey));
                stale.updatedAt=currentAt+1;stale.batteryAt=currentAt+1;stale.charge=1;
                StatusFeed.sink.vehicle(c,b,stale,stale,new JSONObject().put("charging",1),new AppLog.Scope(b.accountTicket.accountKey));
                check(Alerts.raised.getOrDefault(MonitorIdentity.physicalVehicleKey(a.vin)+"|"+PendingEvents.START,0)==1&&Alerts.raised.getOrDefault(MonitorIdentity.physicalVehicleKey(a.vin)+"|"+PendingEvents.STOP,0)==0,"older status rolled the physical charging phase backwards");
                replacement=card(b);check(replacement!=null&&routeValid(b,replacement),"fresh successor sample did not restore its receipt");
                revoke(a,MonitorIdentity.RevocationReason.ACCOUNT_REMOVED);canonical(a);redraw();
                check(card(b)==replacement&&!routeValid(a,original),"old account revoke cancelled successor or kept old receipt");
                NativeStore.states.get(b.vehicleKey).charge=0;
                StatusFeed.sink.vehicle(c,b,NativeStore.states.get(b.vehicleKey),before,new JSONObject().put("charging",0),new AppLog.Scope(b.accountTicket.accountKey));
                check(card(b)==null&&Alerts.raised.getOrDefault(MonitorIdentity.physicalVehicleKey(b.vin)+"|"+PendingEvents.STOP,0)==1,"physical charging stop not singular");
            });
            scenario("full publisher preserves new charge cycles through A B A sources",()->{
                var a=car("cycle-owner-a","cycle-scope-a","synthetic-publisher-cycle-vin");
                var b=car("cycle-owner-b","cycle-scope-b",a.vin);
                long at=System.currentTimeMillis()-5_000;
                NativeStore.states.get(a.vehicleKey).chargeKnown=false;
                chargeSample(a,1,at);Collections.swap(MonitorIdentity.targets,0,1);chargeSample(b,0,at+1);
                Collections.swap(MonitorIdentity.targets,0,1);chargeSample(a,1,at+2);chargeSample(a,1,at+3);
                String start=NotificationManager.key(Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(a.vin),PendingEvents.START),Notify.ID_START);
                check(c.manager.submissions.getOrDefault(start,0)==2,"returning source lost or repeated a new physical START");
                Collections.swap(MonitorIdentity.targets,0,1);chargeSample(b,2,at+4);
                Collections.swap(MonitorIdentity.targets,0,1);chargeSample(a,0,at+5);
                Collections.swap(MonitorIdentity.targets,0,1);chargeSample(b,1,at+6);chargeSample(b,2,at+7);
                String full=NotificationManager.key(Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(a.vin),PendingEvents.FULL),Notify.ID_FULL);
                check(c.manager.submissions.getOrDefault(full,0)==2,"returning source lost a new physical FULL");
                check(new JSONObject(NativeStore.scopeSp(c,b.vehicleKey).getString("mn_event_charge_full","")).optString("state").equals("submitted"),"successful event receipt not retained in captured source scope");
            });
            scenario("permission channel and submit failure recover without consuming successful signature",()->{
                var a=car("owner-e","scope-e","synthetic-vin-e");c.permission=-1;redraw();canonical(a);check(posts(a)==0,"permission blocked submit counted");c.permission=0;
                c.manager.getNotificationChannel(Notify.CH_CHARGE).importance=0;redraw();check(posts(a)==0,"blocked channel counted");c.manager.getNotificationChannel(Notify.CH_CHARGE).importance=2;
                c.manager.fail=true;redraw();check(posts(a)==0,"throwing system submit consumed receipt");c.manager.fail=false;redraw();canonical(a);check(posts(a)==1,"recovery duplicate or signature lost");
                NativeStore.disabled.add(NativeStore.N_CHARGE_PROGRESS);Notify.cancelGroup(c,NativeStore.N_CHARGE_PROGRESS);check(card(a)==null,"group off left progress");redraw();check(posts(a)==1,"group off rebuilt progress");NativeStore.disabled.clear();redraw();check(posts(a)==2&&routeValid(a,card(a)),"group reenable failed to resume fresh card");
            });
            for(var reason:MonitorIdentity.RevocationReason.values())scenario("precise revoke and stale redraw: "+reason,()->{
                var a=car("owner-f","scope-f","same-synthetic-vin");var b=car("owner-g","scope-g","different-synthetic-vin");canonical(a);canonical(b);Notification progress=card(a);oneShot(a);
                Notification one=c.manager.active.get(NotificationManager.key(Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(a.vin),PendingEvents.STOP),Notify.ID_STOP)).getNotification();
                MonitorIdentity.beforeCommit=()->revoke(a,reason);redraw();check(card(a)==null&&card(b)!=null&&posts(a)==1,"revoked/stale redraw resurrected or cancelled wrong vehicle");
                boolean expired=reason==MonitorIdentity.RevocationReason.LEASE_EXPIRED;
                check(c.manager.active.containsKey(NotificationManager.key(Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(a.vin),PendingEvents.STOP),Notify.ID_STOP))==expired,"lease/hard revoke one-shot cancellation mismatch");
                check(routeValid(a,one)==expired,"lease/hard revoke retained route incorrectly");
                check(expired||!routeValid(a,progress),"hard revoke retained prior progress receipt");
                check(!((Map<?,?>)field("SUBMITTED_SCOPES")).containsKey(key(a))&&((Map<?,?>)field("SUBMITTED_SCOPES")).containsKey(key(b)),"scope tracking cancellation hit wrong key");
            });
            scenario("cold process retires legacy vehicle tags, preserves messages and rebuilds progress",()->{
                var a=car("owner-h","scope-h","synthetic-vin-h");canonical(a);oneShot(a);seed(null,Notify.ID_CHARGE);seed(null,Notify.ID_SERVICE);seed(null,Notify.ID_RIDE);
                String legacy=Notify.monitorVehicleTag("synthetic-legacy-scope",PendingEvents.START), message=Notify.monitorMessageTag("synthetic-account", "synthetic-message");
                synchronized(MonitorIdentity.GATE){synchronized(Notify.CARD_LOCK){seed(legacy,Notify.ID_START);seed(message,Notify.MSG_ID);}}
                clearProcessState();Notify.ensureChannels(c);
                check(!c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_CHARGE))&&card(a)==null,"cold migration kept singleton/surviving progress");
                check(c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_SERVICE))&&c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_RIDE))&&c.manager.active.containsKey(NotificationManager.key(Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(a.vin),PendingEvents.STOP),Notify.ID_STOP)),"cold migration cancelled service/ride/one-shot");
                check(!c.manager.active.containsKey(NotificationManager.key(legacy,Notify.ID_START))&&c.manager.active.containsKey(NotificationManager.key(message,Notify.MSG_ID)),"migration kept membership-scoped duplicate or removed independent message");
                redraw();check(posts(a)==2&&card(a)!=null,"cold process did not rebuild authorized progress");
                Notify.cancelAll(c);check(card(a)!=null&&c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_RIDE))&&c.manager.active.containsKey(NotificationManager.key(null,Notify.ID_SERVICE)),"legacy account clear cancelled monitor/service/ride");
            });
            scenario("charge notification formats subText/body, hides missing fields and disables ride notification",()->{
                check(c.manager.getNotificationChannel(Notify.CH_RIDE)==null,"ride channel should not be created");
                check(!Notify.updateRide(c,new JSONObject(),"11111111-1111-1111-1111-111111111111"),"ride update notification should be disabled");
                var a=car("owner-fmt","scope-fmt","synthetic-vin-fmt");
                NativeStore.Status s=NativeStore.states.get(a.vehicleKey);
                s.power=2007; s.voltage=76.0; s.current=4.1; s.chargedMin=20; s.eta="预计 00:36 充满"; s.fullMin=-1;
                canonical(a); Notification n=card(a);
                check("已充 20min · 预计 00:36 充满".equals(n.subText),"unexpected full subText: "+n.subText);
                check("2007W · 76V · 4.1A".equals(n.text),"unexpected full body: "+n.text);
                // ETA unknown -> hide ETA, keep charged; current missing -> derive from power/voltage
                s.eta=""; s.fullMin=-1; s.current=Double.NaN; s.power=760; s.voltage=76.0;
                redraw(); n=card(a);
                check("已充 20min".equals(n.subText),"ETA should hide when unavailable: "+n.subText);
                check("760W · 76V · 10.0A".equals(n.text),"current should derive when power & voltage known: "+n.text);
                // Power missing -> derive from voltage * current; charged missing -> show ETA only
                s.chargedMin=-1; s.charged=""; s.eta="预计 01:15 充满"; s.power=-1; s.voltage=76.0; s.current=4.1;
                redraw(); n=card(a);
                check("预计 01:15 充满".equals(n.subText),"charged should hide when unavailable: "+n.subText);
                check("312W · 76V · 4.1A".equals(n.text),"power should derive from voltage * current: "+n.text);
                // All subText and electrical fields unavailable -> subText null, body fallback
                s.eta="";
                s.chargedMin=-1; s.charged=""; s.power=-1; s.voltage=Double.NaN; s.voltageText=""; s.current=Double.NaN;
                redraw(); n=card(a);
                check(n.subText==null,"subText should be null when charged & ETA unavailable: "+n.subText);
                check(c.getString(R.string.notify_charge_unknown).equals(n.text),"body should fallback when all metrics unavailable: "+n.text);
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
    static void chargeSample(MonitorIdentity.VehicleTicket t,int charge,long at){
        NativeStore.Status old=NativeStore.states.get(t.vehicleKey),s=status(t.vin);s.updatedAt=s.batteryAt=at;s.charge=charge;
        NativeStore.states.put(t.vehicleKey,s);
        StatusFeed.sink.vehicle(c,t,s,old,new JSONObject().put("charging",charge),new AppLog.Scope(t.accountTicket.accountKey));
    }
    static void await(CountDownLatch latch){try{if(!latch.await(5,TimeUnit.SECONDS))throw new AssertionError("synthetic display queue timeout");}catch(InterruptedException e){throw new RuntimeException(e);}}
}
final class NativeStore {
    static final Object LOCK=new Object();static final Map<String,Status> states=new HashMap<>();static final Set<String> disabled=new HashSet<>();static boolean background=true;
    static final String N_MESSAGE="message",N_CHARGE_START="start",N_CHARGE_PROGRESS="progress",N_CHARGE_FULL="full",N_CHARGE_STOP="stop",N_LOW="low",N_OFFLINE="offline",N_TIRE="tire",N_AUTH="auth",N_TASK="task",N_CAPTURE="capture",N_ACTION="action",N_SERVICE="service";
    static void reset(){states.clear();disabled.clear();background=true;PanelStore.reset();}
    static boolean notifyOn(Context c,String group){return !disabled.contains(group);}static boolean backgroundEnabled(Context c){return background;}
    static SharedPreferences scopeSp(Context c,String scope){return c.getSharedPreferences(scope,0);}static Status statusFor(Context c,MonitorIdentity.VehicleTicket t){CouiNotifyPublisherContract.check(Thread.holdsLock(MonitorIdentity.GATE),"snapshot read outside gate");return states.get(t.vehicleKey);}
    static AppLog.Scope ownerScope(Context c,Session s,String origin){CouiNotifyPublisherContract.check(!Thread.holdsLock(MonitorIdentity.GATE),"scope account lookup under gate");return new AppLog.Scope(s.accountId);}
    static AppLog.Scope journalScope(Object...v){return new AppLog.Scope("synthetic");}static AppLog.Scope accountScope(Object...v){return new AppLog.Scope("synthetic");}
    static Session receiptSnapshot(){return null;}
    static Session snapshot(Context c){return new Session("synthetic-current");}static Set<String> sentMessageTags(Object...v){return Set.of();}static boolean messageSent(Object...v){return false;}static void markMessageSent(Object...v){}
    static long vehicleAuthFailedAt(Object...v){return 0;}static long authFailedAt(Object...v){return 0;}static boolean vehicleAuthFailed(Object...v){return false;}static boolean authFailed(Object...v){return false;}static void setStopNotified(Object...v){}static void setTaskIds(Object...v){}static String taskIds(Object...v){return "";}static String prizeType(Object...v){return "";}
    static boolean sameAccount(Context c,Session s){return true;}static boolean sameVehicle(Context c,Session s){return true;}static AppLog.Scope withRun(AppLog.Scope s,String run){return s;}
    static final class Session{String token="synthetic-account-secret",vehicleToken="synthetic-owner-secret",name="Synthetic",accountId,vehicleAccountId,uid="synthetic-uid",vehicleUid="synthetic-owner-uid",vin="synthetic-vin";Session(String id){accountId=vehicleAccountId=id;}boolean signinReady(){return true;}boolean vehicleReady(){return true;}}
    static final class Status{long updatedAt,batteryAt,msgAt,fullMinAt;boolean chargeKnown;int charge,soc=-1,power,fullMin,noRead,online,chargedMin;double voltage=Double.NaN,current=Double.NaN;String vin="",vehicleName="",eta="",msgTitle="",charged="",voltageText="";}
}
final class MonitorIdentity{
    static final Object GATE=new Object();static final List<VehicleTicket> targets=new ArrayList<>();static Runnable beforeCommit;static ReasonedRevocationListener listener;
    enum RevocationReason{LEASE_EXPIRED,CLOCK_INVALID,ACCOUNT_REMOVED,CREDENTIAL_CHANGED,MEMBERSHIP_REMOVED,BACKGROUND_DISABLED}
    interface ReasonedRevocationListener{void revoked(Context c,RevocationEvent event);}
    static final class RevocationEvent{final Map<String,RevocationReason> accountReasons=new HashMap<>(),vehicleReasons=new HashMap<>();}
    static final class AccountTicket{final String accountKey;final String credentialVersion="synthetic-credential-version",grantVersion="synthetic-grant-version";String origin="monitor";boolean allowed=true;AccountTicket(String key){accountKey=key;}}
    static final class VehicleTicket{final AccountTicket accountTicket;final String vehicleKey,vin,membershipVersion="synthetic-membership",name="Synthetic Vehicle",selectionVersion=java.util.UUID.randomUUID().toString();boolean allowed=true,foreground;VehicleTicket(AccountTicket a,String key,String vin){accountTicket=a;vehicleKey=key;this.vin=vin;}}
    static void reset(){targets.clear();beforeCommit=null;listener=null;}
    static void addReasonedRevocationListener(ReasonedRevocationListener l){listener=l;}
    static List<VehicleTicket> monitoredVehicles(Context c){CouiNotifyPublisherContract.check(!Thread.holdsLock(GATE),"canonical enumeration inside gate");return targets.stream().filter(t->t.allowed&&t.accountTicket.allowed).filter(t->targets.stream().filter(v->v.allowed&&v.accountTicket.allowed&&v.vin.equals(t.vin)).findFirst().orElse(null)==t).toList();}
    static NativeStore.Session session(VehicleTicket t){return new NativeStore.Session(t.accountTicket.accountKey);}static NativeStore.Session session(AccountTicket t){return new NativeStore.Session(t.accountKey);}
    static boolean commitIfAuthorized(Context c,VehicleTicket t,Runnable r){synchronized(GATE){Runnable hook=beforeCommit;beforeCommit=null;if(hook!=null)hook.run();if(!t.allowed||!t.accountTicket.allowed||!NativeStore.background)return false;r.run();return true;}}
    static boolean commitVehicle(Context c,VehicleTicket t,Runnable r){return commitIfAuthorized(c,t,()->{if(targets.stream().filter(v->v.allowed&&v.accountTicket.allowed&&v.vin.equals(t.vin)).findFirst().orElse(null)==t)r.run();});}
    static boolean authorized(Context c,VehicleTicket t,String phase){return t.allowed&&t.accountTicket.allowed&&NativeStore.background;}
    static String notificationVersion(Context c,VehicleTicket t){return authorized(c,t,"")?"synthetic-continuous-authority":"";}
    static String physicalVehicleKey(String vin){return "vin:"+Notify.digest(vin);}
    static boolean isForegroundVehicle(VehicleTicket t){return targets.stream().anyMatch(v->v.vin.equals(t.vin)&&v.foreground);}
    static void revoke(Context c,VehicleTicket t,RevocationReason reason){synchronized(GATE){t.allowed=false;RevocationEvent event=new RevocationEvent();event.vehicleReasons.put(t.vehicleKey,reason);if(reason==RevocationReason.ACCOUNT_REMOVED||reason==RevocationReason.CREDENTIAL_CHANGED){t.accountTicket.allowed=false;event.accountReasons.put(t.accountTicket.accountKey,reason);}listener.revoked(c,event);}}
}
final class StatusFeed{static MonitorSink sink;interface MonitorSink{void vehicle(Context c,MonitorIdentity.VehicleTicket t,NativeStore.Status s,NativeStore.Status old,JSONObject accepted,AppLog.Scope scope);void account(Context c,MonitorIdentity.AccountTicket t,NativeStore.Status s,JSONObject accepted,AppLog.Scope scope);}static void setMonitorSink(MonitorSink s){sink=s;}static boolean freshVehicle(NativeStore.Status s){return true;}}
final class AppLog{static String sanitizeJournalField(String text){return text;}static Scope account(Object...args){return new Scope("synthetic");}static final class Scope{final String account,accountId;Scope(String key){account=key;accountId=key;}}}
final class NotifyLog{static final List<String>rows=Collections.synchronizedList(new ArrayList<>());static void trace(Object...v){save(v);}static void record(Object...v){save(v);}static void save(Object[]v){StringBuilder s=new StringBuilder();for(Object x:v)s.append(x instanceof AppLog.Scope?((AppLog.Scope)x).account:x).append('|');rows.add(s.toString());}}
final class PanelStore {
    private static volatile BatteryDisplay batteryDisplay=new BatteryDisplay(null,null,Collections.emptySet());
    /* PRODUCTION_PANEL_DISPLAY */
    static void reset(){batteryDisplay=new BatteryDisplay(null,null,Collections.emptySet());}
    static void dual(Context c,String scope){batteryDisplay=new BatteryDisplay(c.getApplicationContext(),null,Set.of(scope));}
}
final class CouiAccountRetention {
    static String vehicleKey(Context c,String vin){
        if(Thread.holdsLock(MonitorIdentity.GATE))throw new AssertionError("VIN display route would acquire NativeStore.LOCK under GATE");
        synchronized(NativeStore.LOCK){return MonitorIdentity.targets.stream().filter(t->t.vin.equals(vin)).findFirst().map(t->t.vehicleKey).orElse(null);}
    }
}
final class Alerts{static final Map<String,Integer> raised=new HashMap<>();static void raiseMonitor(Context c,MonitorIdentity.VehicleTicket t,String kind,long at,int soc,double pressure){raised.merge(MonitorIdentity.physicalVehicleKey(t.vin)+"|"+kind,1,Integer::sum);PendingEvents.raise(c,t,kind,at,new JSONObject().put("soc",soc).put("pressure",pressure));}static void checkStatus(Object...v){}}
final class MessageNotifier{static void notifyUnread(Object...v){}static void revokeMonitor(Object...v){}}
final class AppState{static boolean foreground;}
final class CouiMainActivity{}
final class AutoCaptureService{static final String ACTION_STOP="stop";}
final class RideService{static final String ACTION_STOP="stop",EXTRA_RECORDING_ID="id";}
final class MonitorService{static boolean isForeground(){return true;}static void refreshServiceNotificationNow(Object...v){}}
final class CouiGaugePolicy{static int gearCode(Object...v){return -1;}}
final class CouiMonitorNotification{static final class Content{String getTitle(){return "Synthetic";}String getText(){return "Synthetic";}}}
final class AutoTaskRunner{static final class Account{String label="";}static final class Control{Account account;AppLog.Scope logScope;boolean active(Object...v){return false;}String accountId(){return "";}}}
