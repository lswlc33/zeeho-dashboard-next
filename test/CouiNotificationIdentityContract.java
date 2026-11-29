package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Synthetic fixtures only. No Android service, credentials, vehicle data, or network is used. */
public final class CouiNotificationIdentityContract {
    static final Context C = new Context();
    static int passed, failed;
    interface Scenario { void run() throws Exception; }
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static void await(CountDownLatch latch) {
        try { check(latch.await(5, TimeUnit.SECONDS), "fixture synchronization timeout"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }
    static NativeStore.Session session(String account, String credential, long epoch, long vehicleEpoch) {
        return new NativeStore.Session("synthetic-"+account,"synthetic-"+credential,"synthetic-user-"+account,
            "synthetic-vehicle-"+vehicleEpoch,"synthetic-model","synthetic-owner","synthetic-owner-secret",
            "synthetic-owner-user",epoch,vehicleEpoch);
    }
    static NativeStore.Session original() { return session("a","secret-a",1,1); }
    static NativeStore.Session other() { return session("b","secret-b",2,2); }
    static void reset() throws Exception {
        NativeStore.reset(original()); Notify.reset(); ApiClient.reset();
        Field retry=MessageNotifier.class.getDeclaredField("retryAfter"); retry.setAccessible(true); retry.setLong(null,0);
    }
    static void scenario(String name, Scenario body) {
        try { reset(); body.run(); passed++; System.out.println("PASS "+name); }
        catch (Throwable e) { failed++; System.out.println("FAIL "+name+": "+e.getMessage()); }
    }
    static JSONObject message(String id, boolean unread) {
        return new JSONObject().put("messageId",id).put("unread",unread?"0":"1")
            .put("content","synthetic notification").put("messageTime","1800000000000");
    }
    static boolean notifyCurrent() { return MessageNotifier.notifyUnread(C, NativeStore.expected); }
    static void cleanDrop() {
        check(Notify.sends==0 && Notify.marks==0,"stale request submitted notification or tombstone");
    }
    static void feed() throws Exception {
        NativeStore.Session captured=NativeStore.expected;
        StatusFeed.apply(C,new JSONObject().put("msgAt",System.currentTimeMillis()).put("noRead",7)
            .put("msgId","synthetic-head"),captured,false,false);
        StatusFeed.awaitPageSync();
    }
    static final class Switch implements Runnable {
        final CountDownLatch attempted=new CountDownLatch(1), done=new CountDownLatch(1);
        final Runnable change;
        Thread thread;
        Switch(Runnable change) { this.change=change; }
        public void run() {
            thread=new Thread(()->{attempted.countDown(); try {change.run();} finally {done.countDown();}},"synthetic-switch");
            thread.setDaemon(true); thread.start(); await(attempted);
            // At an unlocked check/commit gap, complete the switch deterministically before returning.
            if(!Thread.holdsLock(NativeStore.LOCK)) await(done);
        }
        void finish() { await(done); }
    }
    public static void main(String[] args) throws Exception {
        try {
            scenario("current-account-notifies-once-and-deduplicates",()->{
                check(notifyCurrent()&&notifyCurrent(),"current request rejected");
                check(Notify.sends==1&&Notify.marks==1,"duplicate notification or tombstone");
            });
            scenario("queued-stale-session-does-not-fetch",()->{
                NativeStore.change(other()); check(!notifyCurrent(),"stale queue accepted");
                cleanDrop(); check(ApiClient.calls==0,"stale queue fetched message list");
            });
            scenario("account-switch-during-fetch-drops-notification",()->{
                ApiClient.duringFetch=()->NativeStore.change(other());
                check(!notifyCurrent(),"stale fetch accepted"); cleanDrop();
            });
            scenario("account-ABA-during-fetch-drops-notification",()->{
                ApiClient.duringFetch=()->{NativeStore.change(other());NativeStore.change(session("a","secret-a",3,3));};
                check(!notifyCurrent(),"account ABA accepted"); cleanDrop();
            });
            scenario("credential-ABA-during-fetch-drops-notification",()->{
                ApiClient.duringFetch=()->{NativeStore.change(session("a","secret-next",2,2));NativeStore.change(session("a","secret-a",3,3));};
                check(!notifyCurrent(),"credential ABA accepted"); cleanDrop();
            });
            scenario("changed-token-is-account-identity",()->{
                ApiClient.duringFetch=()->NativeStore.change(session("a","secret-next",1,1));
                check(!notifyCurrent(),"changed token accepted"); cleanDrop();
            });
            scenario("vehicle-switch-keeps-account-message-valid",()->{
                ApiClient.duringFetch=()->NativeStore.change(session("a","secret-a",1,2));
                check(notifyCurrent(),"vehicle change rejected account message");
                check(Notify.sends==1&&Notify.marks==1,"valid account message missing");
            });
            scenario("notification-and-tombstone-hold-identity-lock",()->{
                check(notifyCurrent(),"current request rejected");
                check(Notify.unlocked==0,"notification or tombstone submitted outside identity lock");
            });
            scenario("switch-after-check-cannot-interleave-notification",()->{
                Switch change=new Switch(()->NativeStore.change(other())); Notify.beforeDedupe=change;
                notifyCurrent(); change.finish();
                check(Notify.stale==0,"notification committed after account switch");
                check(Notify.sends==1&&Notify.marks==1,"original atomic commit incomplete");
            });
            scenario("switch-between-message-items-drops-rest",()->{
                ApiClient.list=new JSONArray().put(message("synthetic-one",true)).put(message("synthetic-two",true));
                ApiClient.beforeSecond=()->NativeStore.change(other());
                check(!notifyCurrent(),"partially stale batch accepted");
                check(Notify.sends==1&&Notify.marks==1&&Notify.stale==0,"second stale message submitted");
            });
            scenario("concurrent-current-requests-deduplicate-atomically",()->{
                CyclicBarrier gate=new CyclicBarrier(2);
                Notify.beforeDedupe=()->{if(!Thread.holdsLock(NativeStore.LOCK))try{gate.await(5,TimeUnit.SECONDS);}catch(Exception e){throw new AssertionError(e);}};
                AtomicReference<Throwable> error=new AtomicReference<>();
                Runnable task=()->{try{check(notifyCurrent(),"current concurrent request rejected");}catch(Throwable e){error.set(e);}};
                Thread one=new Thread(task),two=new Thread(task);one.start();two.start();one.join(6000);two.join(6000);
                check(!one.isAlive()&&!two.isAlive()&&error.get()==null,"concurrent fixture failed");
                check(Notify.sends==1&&Notify.marks==1,"concurrent duplicate notification");
            });
            scenario("status-current-account-advances-watermark",()->{
                feed(); check(NativeStore.seenWrites==1&&NativeStore.seen==7,"current watermark missing");
            });
            scenario("status-account-switch-drops-watermark",()->{
                ApiClient.duringFetch=()->NativeStore.change(other()); feed(); cleanDrop();
                check(NativeStore.seenWrites==0,"foreign-account watermark written");
            });
            scenario("status-account-ABA-drops-watermark",()->{
                ApiClient.duringFetch=()->{NativeStore.change(other());NativeStore.change(session("a","secret-a",3,3));};
                feed(); cleanDrop(); check(NativeStore.seenWrites==0,"old-epoch watermark written");
            });
            scenario("watermark-check-and-write-hold-one-lock",()->{
                Switch change=new Switch(()->NativeStore.change(other()));
                Notify.afterMark=()->NativeStore.afterSnapshot=change;
                feed(); change.finish();
                check(NativeStore.staleSeen==0&&NativeStore.unlockedSeen==0,"watermark check/write switch gap");
                check(NativeStore.seen==0,"new account inherited old watermark");
            });
            scenario("watermark-ABA-cannot-reuse-captured-strings",()->{
                Switch change=new Switch(()->{NativeStore.change(other());NativeStore.change(session("a","secret-a",3,3));});
                Notify.afterMark=()->NativeStore.afterSnapshot=change;
                feed(); change.finish();
                check(NativeStore.staleSeen==0&&NativeStore.unlockedSeen==0,"ABA watermark check/write gap");
                check(NativeStore.seen==0,"new epoch inherited old watermark");
            });
            scenario("status-vehicle-switch-keeps-account-watermark",()->{
                ApiClient.duringFetch=()->NativeStore.change(session("a","secret-a",1,2));
                feed(); check(NativeStore.seen==7&&Notify.sends==1,"vehicle epoch suppressed account result");
            });
            scenario("failed-system-submit-keeps-retry-and-no-tombstone",()->{
                Notify.submitOk=false; check(!notifyCurrent(),"failed submit reported success");
                check(Notify.marks==0,"failed submit wrote tombstone");
            });
            scenario("all-read-response-can-advance-account-watermark",()->{
                ApiClient.list=new JSONArray().put(message("synthetic-read",false)); feed();
                check(Notify.sends==0&&Notify.marks==0&&NativeStore.seen==7,"all-read handling changed");
            });
            System.out.println("RESULT "+passed+" passed, "+failed+" failed (synthetic offline notification identity)");
        } finally {
            Field io=StatusFeed.class.getDeclaredField("IO");io.setAccessible(true);((ExecutorService)io.get(null)).shutdownNow();
        }
        if(failed>0) throw new AssertionError("notification identity failures="+failed);
    }
}

final class NativeStore {
    static final Object LOCK=new Object();
    /* PRODUCTION_SESSION */
    /* PRODUCTION_SAME_ACCOUNT */
    static volatile Session current,expected;
    static volatile Runnable afterSnapshot;
    static int seen,seenWrites,staleSeen,unlockedSeen;
    static Status status=new Status();
    static void reset(Session s){current=expected=s;afterSnapshot=null;seen=seenWrites=staleSeen=unlockedSeen=0;status=new Status();}
    static Session snapshot(Context c){Session value;synchronized(LOCK){value=current;}Runnable hook=afterSnapshot;afterSnapshot=null;if(hook!=null)hook.run();return value;}
    static boolean equalAccount(Session a,Session b){return a!=null&&b!=null&&a.epoch==b.epoch&&a.accountId.equals(b.accountId)&&a.token.equals(b.token)&&a.uid.equals(b.uid);}
    static void change(Session next){synchronized(LOCK){boolean account=!equalAccount(current,next);current=next;if(account){seen=0;Notify.cards=0;}}}
    static boolean sameVehicle(Context c,Session s){return sameAccount(c,s)&&s.vehicleEpoch==current.vehicleEpoch;}
    static void withVehicle(Context c,Session s,Runnable action){synchronized(LOCK){if(sameVehicle(c,s))action.run();}}
    static AppLog.Scope ownerScope(Object... a){return new AppLog.Scope();}
    static AppLog.Scope journalScope(Object... a){return new AppLog.Scope();}
    static AppLog.Scope accountScope(Object... a){return new AppLog.Scope();}
    static void journal(Object... a){} static String journalVehicle(String value){return "synthetic";}
    static void setLastPageSync(Object... a){} static String vehicleName(Object... a){return "synthetic";}
    static Status status(Object... a){return status;} static Status statusFor(Object... a){return status;}
    static void saveStatus(Context c,Session s,Status value){status=value;}
    static void saveStatusFor(Object... a){}
    static boolean backgroundEnabled(Object... a){return true;}static boolean messagesEnabled(Object... a){return true;}
    static boolean chargingEnabled(Object... a){return false;}static boolean fullNotified(Object... a){return false;}static boolean stopNotified(Object... a){return false;}
    static void setFullNotified(Object... a){} static void setStopNotified(Object... a){}
    static int seenNoRead(Context c){return seen;}static String notifiedMsgId(Context c){return "";}
    static void setSeen(Context c,int count,String id){seenWrites++;if(!Thread.holdsLock(LOCK))unlockedSeen++;if(!equalAccount(expected,current))staleSeen++;seen=count;}
    static final class Status {
        long updatedAt,vehicleRequestAt,batteryAt,batteryRequestAt,msgAt,msgRequestAt;
        String vin="",vehicleName="",msgTitle="",msgId="",msgTime="";
        int noRead=-1,charge; boolean chargeKnown;
        Status copy(){Status s=new Status();s.updatedAt=updatedAt;s.vehicleRequestAt=vehicleRequestAt;s.batteryAt=batteryAt;s.batteryRequestAt=batteryRequestAt;s.msgAt=msgAt;s.msgRequestAt=msgRequestAt;s.noRead=noRead;s.msgId=msgId;return s;}
        void apply(JSONObject j){if(j.has("noRead"))noRead=j.optInt("noRead",-1);if(j.has("msgId"))msgId=j.optString("msgId");}
        boolean sameData(Status other){return false;}
    }
}
final class AppLog {static final class Scope{}}
final class AppState {static boolean foreground;}
final class ApiClient {
    static volatile Runnable duringFetch,beforeSecond;
    static JSONArray list;static int calls;
    ApiClient(String token,AppLog.Scope scope){}
    static void reset(){duringFetch=beforeSecond=null;calls=0;list=new JSONArray().put(CouiNotificationIdentityContract.message("synthetic-one",true));}
    static final class Result {boolean ok=true;Object data;Result(Object value){data=value;}}
    Result msgList(String uid,int size,int page){
        CouiNotificationIdentityContract.check(!Thread.holdsLock(NativeStore.LOCK),"network executed under identity lock");calls++;
        Runnable hook=duringFetch;duringFetch=null;if(hook!=null)hook.run();
        return new Result(new JSONObject().put("messageVOList",list));
    }
    static String text(JSONObject m,String key){
        if("messageId".equals(key)&&"synthetic-two".equals(m.optString(key))){Runnable hook=beforeSecond;beforeSecond=null;if(hook!=null)hook.run();}
        return m.optString(key);
    }
}
final class MonitorService { static void refreshServiceReadingNow() {} }

final class Notify {
    static final String CH_MSG="synthetic-channel";
    static int sends,marks,stale,unlocked,cards;static boolean submitOk;
    static volatile Runnable beforeDedupe,afterMark;
    static Set<String> tombstones=ConcurrentHashMap.newKeySet();
    static void reset(){sends=marks=stale=unlocked=cards=0;submitOk=true;beforeDedupe=afterMark=null;tombstones.clear();}
    static boolean allowed(Object... a){return true;}
    static boolean messageAlreadySent(Context c,String account,String id){boolean sent=tombstones.contains(account+":"+id);Runnable hook=beforeDedupe;if(hook!=null)hook.run();return sent;}
    static synchronized boolean messageOne(Context c,String id,String content,String official,long when){sends++;cards++;effect();return submitOk;}
    static synchronized void markMessageSent(Context c,String account,String id){marks++;effect();tombstones.add(account+":"+id);Runnable hook=afterMark;afterMark=null;if(hook!=null)hook.run();}
    static void effect(){if(!Thread.holdsLock(NativeStore.LOCK))unlocked++;if(!NativeStore.equalAccount(NativeStore.expected,NativeStore.current))stale++;}
    static void withScope(AppLog.Scope scope,Runnable action){action.run();}
    static void cancelMessage(Object... a){}static void cancelAllCharge(Object... a){}
    static void cancelChargeProgress(Object... a){}static void cancelChargeStop(Object... a){}
    static void pendingStart(Object... a){}static void pendingStop(Object... a){}
    static boolean chargeFull(Object... a){return false;}static void chargeProgress(Object... a){}
    static void retryVehicleEvents(Object... a){}
}
final class PendingEvents {
    static final String START="start",STOP="stop";
    static boolean current(Context c,NativeStore.Session s,boolean vehicle){return vehicle?NativeStore.sameVehicle(c,s):NativeStore.sameAccount(c,s);}
    static boolean hasStartCycle(Object... a){return false;}static void forget(Object... a){}static void suppress(Object... a){}
}
final class WidgetProviders {static void updateAll(Object... a){}}
final class BatteryHistory {static void record(Object... a){}}
final class ChargeLog {static void recordHistory(Object... a){}static void startSession(Object... a){}}
final class BatteryReading {static final long MAX_GAP_MS=1000;}
final class Alerts {static void checkStatus(Object... a){}}
