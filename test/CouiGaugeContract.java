package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** Synthetic data only: no account, hardware, network, registration or vehicle-control access. */
public final class CouiGaugeContract {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }
    static JSONObject json(Object... args) { return InductiveKeyManager.json(args); }
    static JSONObject connected() { return json("connected",true,"authenticated",true,"authorizationFresh",true,"state","ready",
        "telemetryRunning",true,"dashRunning",true,"telemetry",new JSONObject(),"telemetryTimes",new JSONObject()); }
    static void sample(JSONObject state, String key, Object value, Object time) {
        state.optJSONObject("telemetry").put(key,value); state.optJSONObject("telemetryTimes").put(key,time);
    }
    static void metric(JSONObject state,String key,long now,Double expected,String message) {
        check(Objects.equals(CouiGaugePolicy.metric(state,key,now),expected),message);
    }
    static void policy() {
        long now=100_000;
        check(CouiGaugePolicy.status(null,now).equals("idle"),"idle has no sample");
        JSONObject state=connected();
        metric(state,"speedKph",now,null,"missing speed cannot become zero");
        sample(state,"speedKph",0,now);
        metric(state,"speedKph",now,0.0,"a real stationary sample remains zero");
        check(CouiGaugePolicy.status(state,now).equals("live"),"real sample differs from ACK");
        metric(state,"speedKph",now+5000,0.0,"freshness inclusive boundary");
        metric(state,"speedKph",now+5001,null,"stale zero is unknown");
        metric(state,"speedKph",now-1,null,"future timestamp rejected after clock rollback");
        for(String gate:List.of("connected","authenticated","authorizationFresh","dashRunning")) {
            state.put(gate,false); metric(state,"speedKph",now,null,"invalid gate "+gate); state.put(gate,true);
        }
        sample(state,"speedKph","0",now); metric(state,"speedKph",now,null,"numeric string not trusted");
        sample(state,"speedKph",0,"100000"); metric(state,"speedKph",now,null,"timestamp string not trusted");
        sample(state,"speedKph",301,now); metric(state,"speedKph",now,null,"out of range rejected");
        sample(state,"speedKph",45,now-5001); sample(state,"socPercent",95,now);
        metric(state,"speedKph",now,null,"new battery report cannot revive old speed");
        metric(state,"socPercent",now,95.0,"fresh periodic battery reading survives");
        state.put("dashRunning",false); metric(state,"socPercent",now,95.0,"battery channel is independent");
        state.put("telemetryRunning",false); metric(state,"socPercent",now,null,"inactive battery subscription");
        state=connected();
        for(Object[] item:List.of(new Object[]{"socPercent",100.5},new Object[]{"voltageV",201},new Object[]{"tempC",-51},new Object[]{"modeRaw",-1})) {
            sample(state,(String)item[0],item[1],now); metric(state,(String)item[0],now,null,"invalid sensor range");
        }
        sample(state,"tempC",-15.5,now);metric(state,"tempC",now,-15.5,"negative temperature preserved");
        sample(state,"powerDeltaRaw",-5,now);metric(state,"powerDeltaRaw",now,-5.0,"raw power offset not clamped/scaled");
        sample(state,"powerW",-100,now);metric(state,"powerW",now,null,"unverified watts never projected");
        check(CouiGaugePolicy.status(state,now).equals("unconfirmed"),"request does not prove ACK or data");
        state.put("dashConfirmed",true);check(CouiGaugePolicy.status(state,now).equals("awaiting_sample"),"ACK does not prove sample");
        state.put("dashSeen",true);check(CouiGaugePolicy.status(state,now).equals("expired"),"old seen frame cannot look live");
        sample(state,"speedKph",22,now);check(CouiGaugePolicy.status(state,now).equals("live"),"sample can arrive after soft timeout");
        state.put("authorizationFresh",false);check(CouiGaugePolicy.status(state,now).equals("disconnected"),"expired auth masks all readings");
        check(CouiGaugePolicy.status(json("state","stale_session"),now).equals("stale_session"),"identity replacement explicit");
    }
    static final class Fixture {
        final List<JSONObject> values=new ArrayList<>();
        final NativeStore.Session frame=new NativeStore.Session();
        final AtomicBoolean guard=new AtomicBoolean(true);
        final CouiGaugeSession session;
        Fixture() { Handler.reset();InductiveKeyManager.reset();NativeStore.active=frame;
            session=new CouiGaugeSession(new Context(),frame,guard::get,values::add); }
        InductiveKeyManager start() {session.start();Handler.drain();return InductiveKeyManager.latest;}
        JSONObject last() { return values.get(values.size()-1); }
    }
    static JSONObject ready() {return json("state","ready","canReadVehicle",true,"connected",true,"authenticated",true,"authorizationFresh",true);}
    static void session() {
        Fixture f=new Fixture();InductiveKeyManager manager=f.start();
        f.session.start();Handler.drain();check(InductiveKeyManager.creates==1,"one start creates one actor lease");
        check(manager.calls.equals(List.of("readOnly","refresh")),"explicit refresh before any Bluetooth operation");
        manager.emit(ready());check(manager.calls.get(2).equals("connect1"),"owner verification enters BLE1 only");
        manager.emit(ready());check(manager.calls.get(3).equals("period"),"handshake precedes periodic data request");
        manager.emit(ready());check(manager.calls.get(4).equals("dash"),"periodic setup precedes virtual request");
        manager.emit(ready());manager.emit(ready());check(manager.calls.size()==5,"data notifications cannot repeat subscriptions");
        Handler.tick();check(manager.calls.get(5).equals("check"),"foreground watch revalidates auth");
        f.session.close();check(!manager.foreground,"foreground permission revoked before actor cleanup");
        int delivered=f.values.size();manager.emit(ready());check(f.values.size()==delivered,"late callback is discarded after close");
        f.session.close();Handler.drain();check(manager.closes==1 && InductiveKeyManager.releases==1,"close and lease release idempotent");
        check(Handler.pending()==0 && HandlerThread.quits==1,"watch and thread are fully retired");

        f=new Fixture();f.session.start();f.session.close();Handler.drain();
        check(InductiveKeyManager.creates==0,"stop before initialization prevents handshake");

        f=new Fixture();f.guard.set(false);f.start();check(InductiveKeyManager.creates==0 && f.last().optString("state").equals("stale_session"),"wrong identity rejected before manager");

        f=new Fixture();NativeStore.duringVerify=()->NativeStore.active=new NativeStore.Session();f.start();
        check(InductiveKeyManager.creates==0,"identity changed during strong validation rejected");

        f=new Fixture();InductiveKeyManager.reserved=true;f.start();
        check(f.last().optString("reason").equals("transport_busy"),"other session lease cannot be stolen");
        check(InductiveKeyManager.reserved && InductiveKeyManager.releases==0,"failure cannot release another session lease");

        f=new Fixture();manager=f.start();manager.emit(json("state","ready","canReadVehicle",false));Handler.drain();
        check(!manager.calls.contains("connect1") && manager.closes==1,"owner failure never connects");

        f=new Fixture();manager=f.start();NativeStore.active=new NativeStore.Session();manager.emit(ready());Handler.drain();
        check(!manager.calls.contains("connect1") && manager.closes==1,"late prior-account callback cannot connect");
        check(f.last().optString("state").equals("stale_session"),"receipt replacement clears current view");

        f=new Fixture();manager=f.start();f.guard.set(false);Handler.tick();
        check(manager.closes==1 && Handler.pending()==0,"watch closes switched vehicle without callback");

        f=new Fixture();CouiGaugeSession closing=f.session;InductiveKeyManager.duringConstruct=closing::close;manager=f.start();
        check(!manager.foreground && manager.closes==1 && !manager.calls.contains("refresh"),"close during construction cannot reopen foreground gate");
        check(InductiveKeyManager.releases==1,"construction race releases lease");

        f=new Fixture();manager=f.start();manager.emit(json("state","error","reason","connect_failed"));Handler.drain();
        check(manager.closes==1 && !InductiveKeyManager.reserved && Handler.pending()==0,"terminal errors release transport and retire watch");
        check(f.last().optString("reason").equals("connect_failed"),"terminal error remains visible after cleanup");

        f=new Fixture();InductiveKeyManager.constructionThrows=true;f.start();
        check(f.last().optString("reason").equals("initialization_failed") && !InductiveKeyManager.reserved,"construction error is explicit and releases lease");

        Handler.reset();InductiveKeyManager.reset();NativeStore.active=new NativeStore.Session();
        List<JSONObject> invalid=new ArrayList<>();
        CouiGaugeSession broken=new CouiGaugeSession(new Context(),NativeStore.active,()->{throw new IllegalStateException();},invalid::add);
        broken.start();Handler.drain();check(invalid.get(0).optString("state").equals("stale_session"),"guard exceptions fail closed");
    }
    public static void main(String[] args) {policy();session();System.out.println("CouiGaugeContract PASS: "+checks+" checks (synthetic policy/actor only; real BLE/Android UI unverified)");}
}
