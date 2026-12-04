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
        StatusFeed.setMonitorSink(null);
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
    static JSONObject pages(JSONArray... lists) {
        JSONArray pages = new JSONArray();
        for(JSONArray list:lists) pages.put(new JSONObject().put("messageVOList",list));
        return new JSONObject().put("messagePages",pages);
    }
    static JSONObject tirePacket(long at, JSONObject... rows) throws Exception {
        JSONObject fields = new JSONObject();
        JSONArray sensors = new JSONArray();
        for(JSONObject row:rows) sensors.put(row);
        Poller.putTireFields(fields,new JSONObject().put("realTimeData",sensors));
        return new JSONObject().put("tireSample",fields.put("at",at).put("requestAt",at-1));
    }
    static void monitorScenarios() throws Exception {
        final AppLog.Scope scope = new AppLog.Scope();
        scenario("scoped tags and tracking use complete object identity",()->{
            String a = Notify.monitorVehicleTag("vehicle-A",PendingEvents.START);
            String b = Notify.monitorVehicleTag("vehicle-B",PendingEvents.START);
            check(!Notify.notificationKey(a,100).equals(Notify.notificationKey(b,100)),"vehicle tag alias");
            check(!Notify.monitorMessageTag("account-A","same").equals(Notify.monitorMessageTag("account-B","same")),"account tag alias");
        });
        scenario("click receipts and progress revoke only the intended objects",()->{ Notify.checkRoutes(C); Notify.checkProgress(); });
        scenario("pages, official time, per-account failed submission and watermark",()->{
            var a = new MonitorIdentity.AccountTicket("message-A");
            var b = new MonitorIdentity.AccountTicket("message-B");
            String mid = "same-synthetic-mid";
            String second = "other-synthetic-mid";
            JSONObject m = message(mid,true).put("messageTimeStr","official label");
            JSONObject multi = pages(new JSONArray().put(m),new JSONArray().put(message(second,true)));
            Notify.rejects.add(a.accountKey+mid);
            MessageNotifier.notifyUnread(C,a,multi,scope);
            MessageNotifier.notifyUnread(C,b,multi,scope);
            check(!MessageNotifier.monitorMessageSubmitted(C,a.accountKey,Notify.digest(mid)),"failed row tombstoned");
            check(MessageNotifier.monitorMessageSubmitted(C,a.accountKey,Notify.digest(second)),"second page lost on failure");
            check(MessageNotifier.monitorMessageSubmitted(C,b.accountKey,Notify.digest(mid)),"A failure blocked B");
            String ka=Notify.monitorMessageTag(a.accountKey,mid),kb=Notify.monitorMessageTag(b.accountKey,mid);
            check(Notify.delivered.get(kb)==1_800_000_000_000L && MessageNotifier.officialTime("1800000000000", "official label").equals(Notify.displayed.get(kb)),"official time lost");
            var prefs=NativeStore.scopeSp(C,a.accountKey);
            check(!Notify.delivered.containsKey(ka)&&prefs.getLong("mn_message_retry",0)>System.currentTimeMillis(),"failure did not back off");
            Notify.rejects.clear(); prefs.edit().putLong("mn_message_retry",0).apply();
            MessageNotifier.notifyUnread(C,a,pages(),scope);
            check(Notify.delivered.containsKey(ka),"pending row not retried when absent from new page");
            a.foreground=true; MessageNotifier.notifyUnread(C,a,multi,scope);
            check(!Notify.delivered.containsKey(ka)&&Notify.delivered.containsKey(kb),"foreground cancelled another account");
            a.foreground=false; MessageNotifier.notifyUnread(C,a,multi,scope);
            check(!Notify.delivered.containsKey(ka),"switch cleared sent tombstone");
        });
        scenario("blocked channel and hard revoke leave no false submit",()->{
            var a=new MonitorIdentity.AccountTicket("channel-A");
            var b=new MonitorIdentity.AccountTicket("channel-B");
            JSONObject data=pages(new JSONArray().put(message("blocked",true)));
            Notify.channelOpen=false; MessageNotifier.notifyUnread(C,a,data,scope);
            var prefs=NativeStore.scopeSp(C,a.accountKey);
            check(prefs.getLong("mn_message_retry",0)>0 && prefs.getLong("mn_message_submitted_at",0)==0,"channel block took success path");
            a.allowed=false;
            MessageNotifier.revokeMonitor(C,a.accountKey);
            Notify.channelOpen=true;
            MessageNotifier.notifyUnread(C,a,data,scope);
            MessageNotifier.notifyUnread(C,b,data,scope);
            check(!Notify.delivered.containsKey(Notify.monitorMessageTag(a.accountKey,"blocked"))
                && Notify.delivered.containsKey(Notify.monitorMessageTag(b.accountKey,"blocked")),"revoked source still eligible or affects B");
            var expired=new MonitorIdentity.AccountTicket("channel-expired");
            NativeStore.scopeSp(C,expired.accountKey).edit().putString("mn_message_pending",new JSONArray().put(
                message("blocked",true).put("created",1L).put("until",2L)).toString()).apply();
            MessageNotifier.notifyUnread(C,expired,data,scope);
            check(!Notify.delivered.containsKey(Notify.monitorMessageTag(expired.accountKey,"blocked")),"seen unread renewed expired TTL");
            check(!MessageNotifier.monitorMessageSubmitted(C,expired.accountKey,Notify.digest("blocked")),"expiry falsely marked submitted");
        });
        scenario("vehicle pending isolation, TTL, permission change and revoke",()->{
            var a=new MonitorIdentity.AccountTicket("pending-A");
            var v1=new MonitorIdentity.VehicleTicket(a,"pending-A-car-1");
            var v2=new MonitorIdentity.VehicleTicket(a,"pending-A-car-2");
            long now=System.currentTimeMillis();
            PendingEvents.raise(C,v1,PendingEvents.STOP,now,new JSONObject());
            PendingEvents.raise(C,v2,PendingEvents.STOP,now,new JSONObject());
            var p=NativeStore.scopeSp(C,v1.vehicleKey);
            var before=new JSONObject(p.getString("mn_event_charge_stop",""));
            check(!PendingEvents.attempt(C,v1,PendingEvents.STOP,()->false),"failed attempt reported success");
            PendingEvents.raise(C,v1,PendingEvents.STOP,now+10,new JSONObject());
            var after=new JSONObject(p.getString("mn_event_charge_stop",""));
            check(before.optLong("until")==after.optLong("until") && after.optLong("retryAfter")>now,"failure renewed TTL or lost retry");
            check(PendingEvents.attempt(C,v2,PendingEvents.STOP,()->true),"other car blocked by first car failure");
            v1.allowed=false;
            PendingEvents.revokeMonitor(C,v1.vehicleKey,null);
            check(!PendingEvents.attempt(C,v1,PendingEvents.STOP,()->{throw new AssertionError("revoked side effect");}),"revoked event posted");
            v1.allowed=true;
            PendingEvents.raise(C,v1,PendingEvents.START,now-120_001,new JSONObject());
            check(!PendingEvents.attempt(C,v1,PendingEvents.START,()->true),"expired start posted");
            PendingEvents.raise(C,v1,PendingEvents.FULL,now,new JSONObject());
            PendingEvents.invalidateMonitorGroup(C,NativeStore.N_CHARGE_FULL);
            check(!PendingEvents.attempt(C,v1,PendingEvents.FULL,()->true),"disabled group resurrected old event");
        });
        scenario("official tire warnings survive missing pressure, stale packets and shared VIN",()->{
            var a = new MonitorIdentity.AccountTicket("tire-A");
            var b = new MonitorIdentity.AccountTicket("tire-B");
            var va = new MonitorIdentity.VehicleTicket(a,"tire-A-shared-vin");
            var vb = new MonitorIdentity.VehicleTicket(b,"tire-B-shared-vin");
            StatusFeed.setMonitorSink(new StatusFeed.MonitorSink(){
                public void vehicle(Context c,MonitorIdentity.VehicleTicket t,NativeStore.Status s,NativeStore.Status old,JSONObject packet,AppLog.Scope identity){
                    Alerts.checkStatus(c,t,s,old,packet);
                }
                public void account(Context c,MonitorIdentity.AccountTicket t,NativeStore.Status s,JSONObject packet,AppLog.Scope identity){}
            });
            long now=System.currentTimeMillis()-100;
            JSONObject frontBad=new JSONObject().put("sensorPosition",1).put("warningType",3);
            JSONObject rearBad=new JSONObject().put("sensorPosition",2).put("tirePressure",1.1);
            JSONObject frontOk=new JSONObject().put("sensorPosition",1).put("warningType",0);
            StatusFeed.apply(C,tirePacket(now,frontBad,rearBad),va,scope);
            StatusFeed.apply(C,tirePacket(now,frontBad),vb,scope);
            check(PendingEvents.data(C,va,PendingEvents.TIRE_FRONT)!=null&&PendingEvents.data(C,va,PendingEvents.TIRE_REAR)!=null,
                "official warning without pressure or separate rear event lost");
            StatusFeed.apply(C,tirePacket(now,frontOk),va,scope);
            StatusFeed.apply(C,tirePacket(now-100,frontOk),va,scope);
            StatusFeed.apply(C,tirePacket(now+10,new JSONObject().put("sensorPosition",1).put("tireTemp",30)),va,scope);
            check(PendingEvents.data(C,va,PendingEvents.TIRE_FRONT)!=null,"duplicate, delayed, or missing evidence cleared A");
            StatusFeed.apply(C,tirePacket(now+20,frontOk),va,scope);
            check(PendingEvents.data(C,va,PendingEvents.TIRE_FRONT)==null && PendingEvents.data(C,va,PendingEvents.TIRE_REAR)!=null
                && PendingEvents.data(C,vb,PendingEvents.TIRE_FRONT)!=null,"fresh front clear touched rear or other vehicle");
            StatusFeed.apply(C,tirePacket(now-31*60_000,frontBad),new MonitorIdentity.VehicleTicket(a,"stale-tire"),scope);
            check(!NativeStore.scopeSp(C,"stale-tire").contains("mn_event_tire_front"),"expired tire alert posted");
        });
        System.out.println("RESULT "+passed+" passed, "+failed+" failed (scoped production notification paths)");
        if(failed>0) throw new AssertionError("monitor notification failures="+failed);
    }

    static synchronized long nextClock() { return ++clock; }
    static long clock = System.currentTimeMillis() - 30_000;
    static JSONObject accountPacket(JSONObject payload) {
        long at=nextClock();
        return payload.put("msgAt",at).put("msgRequestAt",at).put("noRead",1).put("msgId","synthetic-head");
    }
    static JSONObject vehiclePacket(int charge) {
        long at=nextClock();
        return new JSONObject().put("vehicleAt",at).put("vehicleRequestAt",at).put("charging",charge).put("soc",50).put("online",1);
    }
    static void canonical(MonitorIdentity.AccountTicket ticket, JSONObject payload) {
        StatusFeed.apply(C,accountPacket(payload),ticket,new AppLog.Scope());
    }
    static int pending(MonitorIdentity.AccountTicket t) {
        return new JSONArray(NativeStore.scopeSp(C,t.accountKey).getString("mn_message_pending","[]")).length();
    }
    static void installSink() {
        StatusFeed.setMonitorSink(new StatusFeed.MonitorSink(){
            public void account(Context c,MonitorIdentity.AccountTicket t,NativeStore.Status s,JSONObject j,AppLog.Scope scope) {
                MessageNotifier.notifyUnread(c,t,j,scope);
            }
            public void vehicle(Context c,MonitorIdentity.VehicleTicket t,NativeStore.Status s,NativeStore.Status old,JSONObject j,AppLog.Scope scope) {
                MonitorIdentity.commitIfAuthorized(c,t,()->{ synchronized(Notify.CARD_LOCK) {Notify.monitorVehicle(c,t,s,old,j,scope);} });
            }
        });
    }
    static void uiFeed(NativeStore.Session captured,JSONObject j) throws Exception {
        StatusFeed.apply(C,j,captured,AppState.foreground,false);
        StatusFeed.awaitPageSync();
        check(ApiClient.calls==0 && Notify.sends==0 && Notify.marks==0 && Notify.legacyEffects==0,
            "UI projection performed business notification effects");
    }
    static void crossScenarios() throws Exception {
        scenario("failed pending -> foreground read -> away empty never submits",()->{
            installSink(); var a=new MonitorIdentity.AccountTicket("read-A"); var b=new MonitorIdentity.AccountTicket("read-B");
            String mid="same-mid";
            Notify.rejects.add(a.accountKey+mid);
            canonical(a,pages(new JSONArray().put(message(mid,true))));
            canonical(b,pages(new JSONArray().put(message(mid,true))));
            check(pending(a)==1 && Notify.messagePosts.size()==1,"failed setup did not retain only A pending");
            a.foreground=true;
            canonical(a,pages(new JSONArray().put(message(mid,false))));
            check(pending(a)==0 && !MessageNotifier.monitorMessageSubmitted(C,a.accountKey,Notify.digest(mid))
                && NativeStore.scopeSp(C,a.accountKey).getLong("mn_message_submitted_at",0)==0,"read reconciliation falsified a receipt");
            Notify.rejects.clear(); a.foreground=false;
            NativeStore.scopeSp(C,a.accountKey).edit().putLong("mn_message_retry",0).apply();
            canonical(a,pages());
            check(!Notify.delivered.containsKey(Notify.monitorMessageTag(a.accountKey,mid))
                && Notify.delivered.containsKey(Notify.monitorMessageTag(b.accountKey,mid))
                && Notify.messagePosts.get(Notify.monitorMessageTag(b.accountKey,mid))==1,"read item retried or other account affected");
        });
        scenario("foreground unread retains original TTL and recovers without false receipt",()->{
            installSink(); var a=new MonitorIdentity.AccountTicket("unread-A"); String mid="unread";
            Notify.rejects.add(a.accountKey+mid); canonical(a,pages(new JSONArray().put(message(mid,true))));
            var p=NativeStore.scopeSp(C,a.accountKey);
            JSONObject before=new JSONArray(p.getString("mn_message_pending","[]")).optJSONObject(0);
            a.foreground=true; canonical(a,pages(new JSONArray().put(message(mid,true))));
            JSONObject after=new JSONArray(p.getString("mn_message_pending","[]")).optJSONObject(0);
            check(before.optLong("created")==after.optLong("created") && before.optLong("until")==after.optLong("until")
                && !MessageNotifier.monitorMessageSubmitted(C,a.accountKey,Notify.digest(mid)),"foreground renewed TTL or marked success");
            Notify.rejects.clear();a.foreground=false;p.edit().putLong("mn_message_retry",0).apply();canonical(a,pages());
            check(Notify.messagePosts.get(Notify.monitorMessageTag(a.accountKey,mid))==1 && pending(a)==0,"still-unread pending failed to recover");
            a.foreground=true;canonical(a,pages(new JSONArray().put(message(mid,false))));
            check(MessageNotifier.monitorMessageSubmitted(C,a.accountKey,Notify.digest(mid)) && Notify.delivered.isEmpty(),"read erased success tombstone or kept card");
            a.foreground=false;canonical(a,pages(new JSONArray().put(message(mid,true))));
            check(Notify.messagePosts.get(Notify.monitorMessageTag(a.accountKey,mid))==1,"foreground read erased successful dedupe");
        });
        for(boolean canonicalFirst:new boolean[]{false,true}) scenario("UI/canonical same-mid order canonicalFirst="+canonicalFirst,()->{
            installSink();var a=new MonitorIdentity.AccountTicket("order-A");var b=new MonitorIdentity.AccountTicket("order-B");
            JSONObject packet=pages(new JSONArray().put(message("shared",true)));
            if(canonicalFirst)canonical(a,packet);
            check(!notifyCurrent(),"retired Session entry claimed success"); uiFeed(NativeStore.expected,accountPacket(packet));
            if(!canonicalFirst)canonical(a,packet);
            canonical(a,packet);canonical(b,packet);
            check(Notify.messagePosts.size()==2 && Notify.messagePosts.values().stream().allMatch(n->n==1),"mixed entry duplicate or cross-account alias");
            a.foreground=true;canonical(a,pages(new JSONArray().put(message("shared",false))));
            check(!Notify.delivered.containsKey(Notify.monitorMessageTag(a.accountKey,"shared"))
                && Notify.delivered.containsKey(Notify.monitorMessageTag(b.accountKey,"shared")),"A read cancelled B card");
        });
        scenario("queued page crosses onStop while canonical submits once",()->{
            installSink();var a=new MonitorIdentity.AccountTicket("onStop-A");JSONObject data=pages(new JSONArray().put(message("race",true)));
            Field field=StatusFeed.class.getDeclaredField("IO");field.setAccessible(true);ExecutorService io=(ExecutorService)field.get(null);
            CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
            Future<?> blocked=io.submit(()->{entered.countDown();await(release);});await(entered);
            try {
                NativeStore.Session s=NativeStore.expected;AppState.foreground=true;
                StatusFeed.pageAsync(C,accountPacket(data).put("vin",s.vin).put("sessionId",s.vehicleEpoch).put("uid",s.uid).toString());
                AppState.foreground=false;canonical(a,data);
            } finally {release.countDown();}
            blocked.get(5,TimeUnit.SECONDS);StatusFeed.awaitPageSync();canonical(a,data);
            check(Notify.messagePosts.get(Notify.monitorMessageTag(a.accountKey,"race"))==1 && ApiClient.calls==0 && Notify.sends==0
                && NativeStore.seenWrites==0,"onStop spawned legacy card, fetch or success watermark");
        });
        scenario("UI and canonical vehicle paths share sole publisher and precise cancellation",()->{
            installSink();var a=new MonitorIdentity.AccountTicket("vehicle-A");var b=new MonitorIdentity.AccountTicket("vehicle-B");
            var va=new MonitorIdentity.VehicleTicket(a,"vehicle-A-same-vin");var vb=new MonitorIdentity.VehicleTicket(b,"vehicle-B-different-vin","different-synthetic-vin");
            NativeStore.Session captured=NativeStore.expected;
            ExecutorService pool=Executors.newFixedThreadPool(2);
            try {
                Future<?> ui=pool.submit(()->{try{uiFeed(captured,vehiclePacket(1));}catch(Exception e){throw new RuntimeException(e);}});
                Future<?> monitor=pool.submit(()->StatusFeed.apply(C,vehiclePacket(1),va,new AppLog.Scope()));
                ui.get(5,TimeUnit.SECONDS);monitor.get(5,TimeUnit.SECONDS);
            } finally {pool.shutdownNow();}
            StatusFeed.apply(C,vehiclePacket(1),vb,new AppLog.Scope());
            String pa=Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(va.vin),"charge_progress"),pb=Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(vb.vin),"charge_progress");
            String sa=Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(va.vin),PendingEvents.START),sb=Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(vb.vin),PendingEvents.START);
            check(Integer.valueOf(1).equals(Notify.vehiclePosts.get(pa)) && Integer.valueOf(1).equals(Notify.vehiclePosts.get(pb)) && Integer.valueOf(1).equals(Notify.vehiclePosts.get(sa))
                && Integer.valueOf(1).equals(Notify.vehiclePosts.get(sb)) && Notify.legacyEffects==0,"parallel UI path duplicated vehicle card or legacy effects: "+Notify.vehiclePosts);
            uiFeed(captured,vehiclePacket(2));StatusFeed.reconcileBackground(C);
            check(Notify.delivered.containsKey(pa) && Notify.delivered.containsKey(pb) && Notify.legacyEffects==0,"UI full/settings cancelled canonical progress");
            StatusFeed.apply(C,vehiclePacket(1),va,new AppLog.Scope());
            check(Notify.vehiclePosts.get(pa)==1 && Notify.vehiclePosts.get(sa)==1,"unchanged canonical sample repeated progress/start");
            va.foreground=true;StatusFeed.apply(C,vehiclePacket(1),va,new AppLog.Scope());
            check(!Notify.delivered.containsKey(pa) && Notify.delivered.containsKey(pb) && Notify.delivered.containsKey(sb),"A suppression cancelled B card");
            int count=Notify.vehiclePosts.size();va.allowed=false;StatusFeed.apply(C,vehiclePacket(2),va,new AppLog.Scope());
            check(Notify.vehiclePosts.size()==count,"revoked vehicle submitted a card");
        });
        scenario("physical charge cycles survive A/B/A receipt tombstones",()->{
            var a=new MonitorIdentity.VehicleTicket(new MonitorIdentity.AccountTicket("cycle-A"),"cycle-scope-A","synthetic-cycle-vin");
            var b=new MonitorIdentity.VehicleTicket(new MonitorIdentity.AccountTicket("cycle-B"),"cycle-scope-B",a.vin);
            long at=System.currentTimeMillis()-5_000;
            chargeSample(a,1,-1,at);chargeSample(b,0,-1,at+1);chargeSample(a,1,1,at+2);
            String start=Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(a.vin),PendingEvents.START);
            check(Notify.vehiclePosts.getOrDefault(start,0)==2,"second physical START was lost to the returning account tombstone");
            chargeSample(a,1,1,at+3);
            check(Notify.vehiclePosts.getOrDefault(start,0)==2,"unchanged phase replayed a submitted event");
            chargeSample(b,2,0,at+4);chargeSample(a,0,1,at+5);chargeSample(b,1,2,at+6);chargeSample(b,2,1,at+7);
            String full=Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(a.vin),PendingEvents.FULL);
            check(Notify.vehiclePosts.getOrDefault(full,0)==2,"second physical FULL was lost to the returning account tombstone");
        });
        scenario("removed owner cannot lend charge phase to a later different UID",()->{
            var a=new MonitorIdentity.VehicleTicket(new MonitorIdentity.AccountTicket("retired-A"),"retired-scope-A","synthetic-rebound-vin");
            long at=System.currentTimeMillis()-5_000;chargeSample(a,1,-1,at);a.allowed=false;
            var b=new MonitorIdentity.VehicleTicket(new MonitorIdentity.AccountTicket("new-UID-B"),"new-scope-B",a.vin);b.notificationVersion="new-authority";
            chargeSample(b,0,-1,at+1);
            String stop=Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(b.vin),PendingEvents.STOP);
            check(Notify.vehiclePosts.getOrDefault(stop,0)==0,"new owner inherited the retired owner charging phase");
            chargeSample(b,1,0,at+2);
            String start=Notify.monitorVehicleTag(MonitorIdentity.physicalVehicleKey(b.vin),PendingEvents.START);
            check(Notify.vehiclePosts.getOrDefault(start,0)==2,"new owner first charging transition was suppressed by retired phase");
        });
    }
    static void chargeSample(MonitorIdentity.VehicleTicket t,int charge,int previous,long at){
        NativeStore.Status s=new NativeStore.Status();s.vin=t.vin;s.chargeKnown=true;s.charge=charge;s.soc=53;s.updatedAt=s.batteryAt=at;
        NativeStore.Status old=new NativeStore.Status();old.chargeKnown=previous>=0;old.charge=previous;
        synchronized(MonitorIdentity.GATE){synchronized(Notify.CARD_LOCK){
            Notify.monitorVehicle(C,t,s,old,new JSONObject().put("charging",charge),new AppLog.Scope());
        }}
    }
    static void uiIdentityScenarios() throws Exception {
        scenario("retired UI entry cannot fetch or report submission",()->{
            check(!notifyCurrent() && !notifyCurrent(),"retired publisher claimed success");cleanDrop();check(ApiClient.calls==0,"UI entry fetched");
        });
        scenario("current UI account data stays visible without notification receipts",()->{
            uiFeed(NativeStore.expected,accountPacket(pages()));
            check(NativeStore.status.noRead==1 && NativeStore.status.msgAt>0 && NativeStore.seenWrites==0,"UI data missing or receipt fabricated");
        });
        for(String change:new String[]{"account","ABA","credential","vehicle","owner","vehicleABA"}) scenario("strict UI projection guard "+change,()->{
            NativeStore.Session captured=NativeStore.expected;
            switch(change){
                case "account":NativeStore.change(other());break;
                case "ABA":NativeStore.change(other());NativeStore.change(session("a","secret-a",3,3));break;
                case "credential":NativeStore.change(session("a","secret-next",1,1));break;
                case "vehicle":NativeStore.change(session("a","secret-a",1,2));break;
                case "owner":NativeStore.change(new NativeStore.Session(captured.accountId,captured.token,captured.uid,captured.vin,captured.name,
                    "synthetic-other-owner","synthetic-other-owner-token","synthetic-other-owner-uid",captured.epoch,captured.vehicleEpoch));break;
                case "vehicleABA":NativeStore.change(session("a","secret-a",1,2));NativeStore.change(session("a","secret-a",1,3));break;
            }
            JSONObject mixed=accountPacket(pages());JSONObject vehicle=vehiclePacket(2);
            mixed.put("vehicleAt",vehicle.optLong("vehicleAt")).put("charging",2).put("soc",50);
            uiFeed(captured,mixed);
            boolean sameAccount="vehicle".equals(change)||"owner".equals(change)||"vehicleABA".equals(change);
            check(NativeStore.status.noRead==(sameAccount?1:-1),"account epoch/token protection changed");
            check(!NativeStore.status.chargeKnown && NativeStore.status.updatedAt==0,"vehicle epoch/owner protection changed");
        });
        scenario("stale queued page cannot cross account ABA",()->{
            NativeStore.Session captured=NativeStore.expected;
            synchronized(NativeStore.LOCK){
                StatusFeed.pageAsync(C,accountPacket(pages()).put("vin",captured.vin).put("sessionId",captured.vehicleEpoch).toString());
                NativeStore.change(other());NativeStore.change(session("a","secret-a",3,3));
            }
            StatusFeed.awaitPageSync();check(NativeStore.status.msgAt==0 && NativeStore.seenWrites==0,"old queued UI epoch wrote new account");cleanDrop();
        });
        scenario("canonical commit remains independent from current UI identity",()->{
            installSink();var a=new MonitorIdentity.AccountTicket("background-A");NativeStore.change(other());
            canonical(a,pages(new JSONArray().put(message("independent",true))));
            check(Notify.messagePosts.size()==1,"UI identity blocked valid canonical lease");
            a.allowed=false;canonical(a,pages(new JSONArray().put(message("revoked",true))));
            check(Notify.messagePosts.size()==1 && !MessageNotifier.monitorMessageSubmitted(C,a.accountKey,Notify.digest("revoked")),"revoked canonical ticket reached side effects");
        });
    }
    public static void main(String[] args) throws Exception {
        try {
            if(args.length>0 && "--monitor".equals(args[0])) monitorScenarios();
            else uiIdentityScenarios();
            crossScenarios();
            System.out.println("TOTAL "+passed+" passed, "+failed+" failed (synthetic production notification paths)");
        } finally {
            Field io=StatusFeed.class.getDeclaredField("IO");io.setAccessible(true);((ExecutorService)io.get(null)).shutdownNow();
        }
        if(failed>0)throw new AssertionError("notification identity failures="+failed);
    }
}

final class NativeStore {
    static final Object LOCK=new Object();
    static final String N_CHARGE_START="start", N_CHARGE_STOP="stop", N_CHARGE_FULL="full", N_CHARGE_PROGRESS="progress",
        N_LOW="low", N_TIRE="tire", N_MESSAGE="message", N_OFFLINE="offline", N_AUTH="auth";
    static final Set<String> disabled = new HashSet<>();
    static boolean notifyOn(Context c,String group){return !disabled.contains(group);}
    static final Set<String> scopes=new HashSet<>();
    static android.content.SharedPreferences scopeSp(Context c,String key){scopes.add(key);return c.getSharedPreferences(key,0);}
    static long backgroundGeneration(){return 0;}
    static boolean alertLow(Context c){return true;} static boolean alertTire(Context c){return true;}
    static boolean lowNotified(Context c){return false;} static boolean vehicleAuthFailed(Context c, Session s){return false;}
    static void setLowNotified(Context c,boolean on){} static void setTireNotified(Context c,boolean on){}
    static AppLog.Scope withRun(AppLog.Scope s,String run){return s;}
    /* PRODUCTION_SESSION */
    /* PRODUCTION_SAME_ACCOUNT */
    /* PRODUCTION_RECEIPT_STATE */
    static volatile boolean receiptChanging;
    static volatile Session receiptSession;
    static volatile Session current,expected;
    static volatile Runnable afterSnapshot;
    static int seen,seenWrites,staleSeen,unlockedSeen;
    static Status status=new Status();
    static void reset(Session s){for(String key:scopes)CouiNotificationIdentityContract.C.getSharedPreferences(key,0).edit().clear().apply();scopes.clear();scopedStatus.clear();disabled.clear();current=expected=receiptSession=s;receiptChanging=false;afterSnapshot=null;seen=seenWrites=staleSeen=unlockedSeen=0;status=new Status();AppState.foreground=false;}
    static Session snapshot(Context c){Session value;synchronized(LOCK){value=current;}Runnable hook=afterSnapshot;afterSnapshot=null;if(hook!=null)hook.run();return value;}
    static boolean equalAccount(Session a,Session b){return a!=null&&b!=null&&a.epoch==b.epoch&&a.accountId.equals(b.accountId)&&a.token.equals(b.token)&&a.uid.equals(b.uid);}
    static void change(Session next){synchronized(LOCK){boolean account=!equalAccount(current,next);current=receiptSession=next;if(account){seen=0;Notify.cards=0;}}}
    /* PRODUCTION_SAME_VEHICLE */
    static Session vehicleSession(Context c,String vin){return current.vin.equals(vin)?current:null;}
    static void withVehicle(Context c,Session s,Runnable action){synchronized(LOCK){if(sameVehicle(c,s))action.run();}}
    static AppLog.Scope ownerScope(Object... a){return new AppLog.Scope();}
    static AppLog.Scope journalScope(Object... a){return new AppLog.Scope();}
    static AppLog.Scope accountScope(Object... a){return new AppLog.Scope();}
    static void journal(Object... a){} static String journalVehicle(String value){return "synthetic";}
    static void setLastPageSync(Object... a){} static String vehicleName(Object... a){return "synthetic";}
    static final Map<String,Status> scopedStatus=new HashMap<>();
    static Status status(Object... a){return status;} static Status statusFor(Object... a){return status;}
    static Status localStatus(Context c){return status;} static Status statusForSource(Context c,Session s){return status;}
    static Status statusFor(Context c,MonitorIdentity.AccountTicket t){return scopedStatus.computeIfAbsent(t.accountKey,k->new Status());}
    static Status statusFor(Context c,MonitorIdentity.VehicleTicket t){return scopedStatus.computeIfAbsent(t.vehicleKey,k->new Status());}
    static void saveStatusFor(Context c,MonitorIdentity.AccountTicket t,Status s){scopedStatus.put(t.accountKey,s);}
    static void saveStatusFor(Context c,MonitorIdentity.VehicleTicket t,Status s){scopedStatus.put(t.vehicleKey,s);}
    static void saveStatus(Context c,Session s,Status value){status=value;}
    static void saveStatusFor(Object... a){}
    static void updateStatusFor(Context c,Session s,String vin,java.util.function.UnaryOperator<Status> update){if(sameVehicle(c,s))update.apply(statusForSource(c,s));}
    static boolean backgroundEnabled(Object... a){return true;}static boolean messagesEnabled(Object... a){return true;}
    static boolean chargingEnabled(Object... a){return false;}static boolean fullNotified(Object... a){return false;}static boolean stopNotified(Object... a){return false;}
    static void setFullNotified(Object... a){} static void setStopNotified(Object... a){}
    static int accountIntegral(Context c){return -1;}
    static int seenNoRead(Context c){return seen;}static String notifiedMsgId(Context c){return "";}
    static void setSeen(Context c,int count,String id){seenWrites++;if(!Thread.holdsLock(LOCK))unlockedSeen++;if(!equalAccount(expected,current))staleSeen++;seen=count;}
    static final class Status {
        long updatedAt,vehicleRequestAt,batteryAt,batteryRequestAt,msgAt,msgRequestAt;
        String vin="",vehicleName="",msgTitle="",msgId="",msgTime="",power="",eta=""; int fullMin;
        int noRead=-1,charge,soc=-1,online=-1,integral=-1; boolean chargeKnown;
        Status copy(){Status s=new Status();s.updatedAt=updatedAt;s.vehicleRequestAt=vehicleRequestAt;s.batteryAt=batteryAt;s.batteryRequestAt=batteryRequestAt;s.msgAt=msgAt;s.msgRequestAt=msgRequestAt;s.noRead=noRead;s.msgId=msgId;s.charge=charge;s.chargeKnown=chargeKnown;s.soc=soc;s.online=online;s.vin=vin;s.power=power;s.eta=eta;s.fullMin=fullMin;return s;}
        void apply(JSONObject j){if(j.has("noRead"))noRead=j.optInt("noRead",-1);if(j.has("msgId"))msgId=j.optString("msgId");if(j.has("charging")){chargeKnown=!j.isNull("charging");charge=j.optInt("charging",-1);}if(j.has("soc"))soc=j.optInt("soc",-1);if(j.has("online"))online=j.optInt("online",-1);}
        boolean sameData(Status other){return false;}
    }
}
final class AppLog {static final class Scope{String accountId="",account="";} static Scope account(Object... a){return new Scope();} static void event(Object... a){}}
final class AppState {static boolean foreground;}
final class ApiClient {
    static volatile Runnable duringFetch,beforeSecond;
    static JSONArray list;static int calls;
    ApiClient(String token,AppLog.Scope scope){}
    static void reset(){duringFetch=beforeSecond=null;calls=0;list=new JSONArray().put(CouiNotificationIdentityContract.message("synthetic-one",true));}
    static final class Result {boolean ok=true,auth;Object data;Result(Object value){data=value;} void discard(String reason) {}}
    Result vehicleHome(String vin){return null;} Result vehicleSetItems(String vin){return null;}
    Result tireMonitor(String vin,Result home,Result items){return null;}
    static Object tireSensorType(Object... v){return null;}
    static JSONObject obj(Result r){return r.data instanceof JSONObject?(JSONObject)r.data:null;}
    static AppLog.Scope accountScope(Object... v){return new AppLog.Scope();}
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
    static final String CH_MSG="synthetic-channel",MONITOR_TAG="mon|";
    static final Object CARD_LOCK=new Object();
    static final Map<String,Long> delivered = new HashMap<>();
    static final Map<String,String> displayed = new HashMap<>();
    static final Set<String> rejects = new HashSet<>();
    static boolean channelOpen = true;
    private static final String MONITOR_ROUTE_EPOCH = "mn_route_epoch";
    private static final int ID_CHARGE=900,ID_START=901,ID_STOP=902,ID_FULL=903;
    static int legacyEffects;
    static final Map<String,Integer> messagePosts=new HashMap<>(),vehiclePosts=new HashMap<>();
    /* PRODUCTION_MONITOR_VEHICLE */
    /* PRODUCTION_MONITOR_PROGRESS */
    static boolean postMonitorVehicle(Context c,MonitorIdentity.VehicleTicket t,AppLog.Scope scope,String kind,int soc,double pressure,NativeStore.Status current){
        CouiNotificationIdentityContract.check(Thread.holdsLock(MonitorIdentity.GATE) && Thread.holdsLock(CARD_LOCK),"vehicle commit outside shared gate/card lock");
        String tag=monitorVehicleTag(MonitorIdentity.physicalVehicleKey(t.vin),kind); String key=notificationKey(tag,ID_CHARGE); String signature=current==null?"event":current.soc+"|"+current.power+"|"+current.eta; if("charge_progress".equals(kind)&&Progress.seen(key,signature))return true;vehiclePosts.merge(tag,1,Integer::sum);delivered.put(tag,1L);if("charge_progress".equals(kind))Progress.remember(key,signature);return true;
    }
    static void cancelMonitor(Context c,String tag,int id){delivered.remove(tag);Progress.forget(notificationKey(tag,id));}
    /* PRODUCTION_NOTIFICATION_IDENTITY */
    static void checkRoutes(Context c) {
        String key = "route-car", credential = "synthetic-credential", kind = PendingEvents.STOP;
        String proof = routeProof(c,"vehicle",key,kind,credential,true);
        CouiNotificationIdentityContract.check(monitorRouteValid(c,"vehicle",key,kind,credential,proof),"exact route refused");
        CouiNotificationIdentityContract.check(!monitorRouteValid(c,"vehicle",key,kind,"other-credential",proof)
            && !monitorRouteValid(c,"vehicle","route-other",kind,credential,proof)
            && !monitorRouteValid(c,"vehicle",key,PendingEvents.START,credential,proof),"different target or credential accepted");
        revokeRoute(c,key,MonitorIdentity.RevocationReason.LEASE_EXPIRED);
        CouiNotificationIdentityContract.check(monitorRouteValid(c,"vehicle",key,kind,credential,proof)
            && shouldCancelMonitorCard(MonitorIdentity.RevocationReason.LEASE_EXPIRED,ID_CHARGE)
            && !shouldCancelMonitorCard(MonitorIdentity.RevocationReason.LEASE_EXPIRED,123),"lease cancelled one-shot or kept progress");
        PendingEvents.invalidateMonitorGroup(c,NativeStore.N_CHARGE_STOP);
        CouiNotificationIdentityContract.check(!monitorRouteValid(c,"vehicle",key,kind,credential,proof),"disabled group resurrected click receipt");
        String newProof = routeProof(c,"vehicle",key,kind,credential,true);
        revokeRoute(c,key,MonitorIdentity.RevocationReason.MEMBERSHIP_REMOVED);
        CouiNotificationIdentityContract.check(!monitorRouteValid(c,"vehicle",key,kind,credential,newProof)
            && shouldCancelMonitorCard(MonitorIdentity.RevocationReason.MEMBERSHIP_REMOVED,123),"hard revoke kept route or card");
    }
    static void checkProgress() {
        String a=notificationKey(monitorVehicleTag("car-A","charge_progress"),ID_CHARGE);
        String b=notificationKey(monitorVehicleTag("car-B","charge_progress"),ID_CHARGE);
        Progress.remember(a,"payload");
        CouiNotificationIdentityContract.check(!Progress.seen(b,"payload"),"car A suppressed car B progress");
        Progress.remember(b,"payload");
        Progress.clear();
        Progress.forget(a);
        CouiNotificationIdentityContract.check(Progress.seen(b,"payload")&&!Progress.seen(a,"payload"),"legacy switch or A cancel wiped B progress");
    }
    static boolean messageOne(Context c,MonitorIdentity.AccountTicket t,AppLog.Scope s,String id,String body,String time,long when){
        CouiNotificationIdentityContract.check(Thread.holdsLock(MonitorIdentity.GATE),"submission outside monitor gate");
        if(rejects.contains(t.accountKey+id))return false;
        String key=monitorMessageTag(t.accountKey,id); messagePosts.merge(key,1,Integer::sum);delivered.put(key,when); displayed.put(key,time); return true;
    }
    static void cancelMonitorMessages(Context c,String key) {delivered.keySet().removeIf(k->k.startsWith(MONITOR_TAG+key+"|"));}
    static void cancelMonitorMessage(Context c,String key,String id){delivered.remove(monitorMessageTag(key,id));}
    static void pendingOffline(Object... a){legacyEffects++;} static void pendingTire(Object... a){legacyEffects++;} static boolean lowBattery(Object... a){legacyEffects++;return false;}
    static int sends,marks,stale,unlocked,cards;static boolean submitOk;
    static volatile Runnable beforeDedupe,afterMark;
    static Set<String> tombstones=ConcurrentHashMap.newKeySet();
    static void reset(){sends=marks=stale=unlocked=cards=legacyEffects=0;submitOk=true;beforeDedupe=afterMark=null;tombstones.clear();delivered.clear();displayed.clear();rejects.clear();messagePosts.clear();vehiclePosts.clear();channelOpen=true;}
    static boolean allowed(Object... a){return channelOpen;}
    static boolean messageAlreadySent(Context c,String account,String id){boolean sent=tombstones.contains(account+":"+id);Runnable hook=beforeDedupe;if(hook!=null)hook.run();return sent;}
    static synchronized boolean messageOne(Context c,String id,String content,String official,long when){sends++;cards++;effect();return submitOk;}
    static synchronized void markMessageSent(Context c,String account,String id){marks++;effect();tombstones.add(account+":"+id);Runnable hook=afterMark;afterMark=null;if(hook!=null)hook.run();}
    static void effect(){if(!Thread.holdsLock(NativeStore.LOCK))unlocked++;if(!NativeStore.equalAccount(NativeStore.expected,NativeStore.current))stale++;}
    static void withScope(AppLog.Scope scope,Runnable action){action.run();}
    static void cancelMessage(Object... a){legacyEffects++;}static void cancelAllCharge(Object... a){legacyEffects++;}
    static void cancelChargeProgress(Object... a){legacyEffects++;}static void cancelChargeStop(Object... a){legacyEffects++;}
    static void pendingStart(Object... a){legacyEffects++;}static void pendingStop(Object... a){legacyEffects++;}
    static boolean chargeFull(Object... a){legacyEffects++;return false;}static void chargeProgress(Object... a){legacyEffects++;}
    static void retryVehicleEvents(Object... a){legacyEffects++;}
}
final class WidgetProviders {static void updateAll(Object... a){}}
final class BatteryHistory {static void record(Object... a){}}
final class ChargeLog {static void recordHistory(Object... a){}static void startSession(Object... a){}}
final class BatteryReading {static final long MAX_GAP_MS=1000;}
final class NotifyLog { static void trace(Object... a){} }
final class CouiBatteryTelemetryStore {static void record(Object... a){}}
final class Poller {
    static boolean active(Context c,NativeStore.Session s,java.util.function.BooleanSupplier g){return g.getAsBoolean();}
    /* PRODUCTION_TIRE_FIELDS */
}
final class MonitorIdentity {
    static final Object GATE = new Object();
    enum RevocationReason { LEASE_EXPIRED, MEMBERSHIP_REMOVED }
    static final class AccountTicket {
        final String accountKey, credentialVersion="mock-credential", grantVersion="mock-grant", origin="monitor";
        boolean allowed=true, foreground;
        AccountTicket(String key){accountKey=key;}
    }
    static final class VehicleTicket {
        final AccountTicket accountTicket;
        final String vehicleKey,membershipVersion="mock-member",name="Synthetic",vin;
        boolean allowed=true,foreground;
        String notificationVersion="continuous-authority";
        VehicleTicket(AccountTicket account,String key){this(account,key,"shared-synthetic-vin");}
        VehicleTicket(AccountTicket account,String key,String vin){accountTicket=account;vehicleKey=key;this.vin=vin;}
    }
    static String notificationVersion(Context c,VehicleTicket t){return authorized(c,t,"")?t.notificationVersion:"";}
    static String physicalVehicleKey(String vin){return "vin:"+Notify.digest(vin);}
    static boolean commitVehicle(Context c,VehicleTicket t,Runnable r){return commitIfAuthorized(c,t,r);}
    static boolean authorized(Context c,VehicleTicket t,String phase){return t.allowed && t.accountTicket.allowed;}
    static boolean commitIfAuthorized(Context c,VehicleTicket t,Runnable r){synchronized(GATE){if(!authorized(c,t,""))return false;r.run();return true;}}
    static boolean commitIfAuthorized(Context c,AccountTicket t,Runnable r){synchronized(GATE){if(!t.allowed)return false;r.run();return true;}}
    static boolean isForegroundAccount(AccountTicket t){return t.foreground;}
    static boolean isForegroundVehicle(VehicleTicket t){return t.foreground;}
    static NativeStore.Session session(VehicleTicket t){return NativeStore.current;}
}
