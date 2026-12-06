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
        sample(state,"tireKpaA",220.5,now); metric(state,"tireKpaA",now,220.5,"fresh ordered tire A");
        metric(state,"tireKpaA",now+15001,null,"tire A expires independently");
        sample(state,"tireKpaB",99,now); metric(state,"tireKpaB",now,null,"tire rejects malformed range");
        state.put("telemetryRunning",false); metric(state,"tireKpaA",now,null,"tire requires subscription");
        state.put("telemetryRunning",true);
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
    static void lights() {
        long now=100_000;
        JSONObject state=connected();
        metric(state,"lightRaw",now,null,"missing lamp state cannot become off");
        // All combinations are synthetic here; not every mask was observed on the vehicle.
        int[][] expected = {{},{1},{2},{3},{4},{1,4},{2,4},{3,4},{8},{1,8},{2,8},{3,8},{8,4},{1,8,4},{2,8,4},{3,8,4}};
        for (int light = 0; light <= 15; light++) {
            check(Arrays.equals(CouiGaugePolicy.lightIndicators((double)light), expected[light]), "ordered/grouped lamps " + light);
            sample(state,"lightRaw",light,now);
            metric(state,"lightRaw",now,(double)light,"confirmed lamp raw "+light);
            metric(state,"lightRaw",now+5000,(double)light,"lamp freshness boundary "+light);
            metric(state,"lightRaw",now+5001,null,"expired lamp must disappear "+light);
            metric(state,"lightRaw",now-1,null,"future lamp cannot appear "+light);
        }
        sample(state,"lightRaw",8,now);
        for(String gate:List.of("connected","authenticated","authorizationFresh","dashRunning")) {
            state.put(gate,false); metric(state,"lightRaw",now,null,"lamp requires "+gate);
            check(CouiGaugePolicy.lightIndicators(CouiGaugePolicy.metric(state,"lightRaw",now)).length == 0,"invalid session hides lamp labels");
            state.put(gate,true);
        }
        check(CouiGaugePolicy.lightIndicators(CouiGaugePolicy.metric(state,"lightRaw",now+5001)).length == 0,"expired lamp has no labels");
        for(Object raw:new Object[]{0,16,17,31,255,4294967295L,-1,3.5,"8",JSONObject.NULL,Double.NaN,Double.POSITIVE_INFINITY})
            check(CouiGaugePolicy.lightIndicators(raw).length == 0,"off, unknown bits or malformed lamp has no labels: " + raw);
        check(CouiGaugePolicy.lightIndicators(null).length == 0,"missing lamp has no labels");
        state.put("telemetryRunning",false);
        metric(state,"lightRaw",now,8.0,"lamps remain available in dash-only recovery");
        sample(state,"lightRaw",0,now+1);
        metric(state,"lightRaw",now+1,0.0,"off sample replaces the prior on state");
        sample(state,"lightRaw",8,now);sample(state,"socPercent",95,now+5001);
        metric(state,"lightRaw",now+5001,null,"new battery data cannot revive old lamps");
        for(Object raw:new Object[]{-1,3.5,"8",JSONObject.NULL,4294967296L}) {
            sample(state,"lightRaw",raw,now);metric(state,"lightRaw",now,null,"malformed lamp rejected");
        }
    }
    static void gps() {
        long now = 100_000;
        check(Objects.equals(CouiGaugePolicy.gpsSpeed(true,45.0,12.5,now,now),45.0),"45 inclusive threshold converts GPS m/s to km/h");
        check(Objects.equals(CouiGaugePolicy.gpsSpeed(true,50.0,0.0,now,now),0.0),"valid GPS zero is not missing");
        check(Objects.equals(CouiGaugePolicy.gpsSpeed(true,50.0,13.0,now,now+5000),46.800000000000004),"GPS freshness boundary inclusive");
        check(CouiGaugePolicy.gpsSpeed(false,50.0,12.5,now,now)==null,"default/disabled GPS never replaces vehicle speed");
        for (Double vehicle : new Double[]{null,44.9,Double.NaN,Double.POSITIVE_INFINITY,301.0})
            check(CouiGaugePolicy.gpsSpeed(true,vehicle,12.5,now,now)==null,"missing, stale or subthreshold vehicle speed cannot activate GPS");
        for (Double speed : new Double[]{null,-1.0,100.0,Double.NaN,Double.POSITIVE_INFINITY})
            check(CouiGaugePolicy.gpsSpeed(true,50.0,speed,now,now)==null,"invalid GPS speed falls back to vehicle");
        check(CouiGaugePolicy.gpsSpeed(true,50.0,12.5,now,now+5001)==null,"stale GPS cannot be displayed");
        check(CouiGaugePolicy.gpsSpeed(true,50.0,12.5,now+1,now)==null,"future GPS rejected");
        check(CouiGaugePolicy.gpsSpeed(true,50.0,12.5,0,now)==null,"missing GPS timestamp rejected");
        JSONObject state=connected();sample(state,"speedKph",50,now-5001);
        check(CouiGaugePolicy.gpsSpeed(true,CouiGaugePolicy.metric(state,"speedKph",now),12.5,now,now)==null,"GPS cannot revive expired BLE sample");
        sample(state,"speedKph",50,now);state.put("connected",false);
        check(CouiGaugePolicy.gpsSpeed(true,CouiGaugePolicy.metric(state,"speedKph",now),12.5,now,now)==null,"GPS cannot revive disconnected BLE session");
    }
    static void modes() {
        long now=100_000;
        for(int[] pair:new int[][]{{51,0},{3,1},{15,2},{35,2},{19,3},{32,5},{34,4}}) {
            int raw=pair[0],gear=pair[1];
            check(CouiGaugePolicy.gearCode(raw)==gear,"full BLE1 code "+raw);
            JSONObject gauge=connected();sample(gauge,"modeRaw",raw,now);
            metric(gauge,"modeRaw",now,(double)raw,"gauge preserves full raw code "+raw);
            JSONObject times=new JSONObject();
            JSONObject projected=RideProjection.telemetry(json("modeRaw",raw,"gearCode",(gear+1)%4),json("modeRaw",now,"gearCode",now),times);
            check(projected.optLong("modeRaw")==raw && times.optLong("modeRaw")==now,"projection retains raw value and own timestamp "+raw);
            check(projected.optInt("gearCode",-1)==gear && times.optLong("gearCode")==now,"projection derives exact code instead of legacy override "+raw);
            JSONObject recorded=RideProjection.sample(json("modeRaw",raw),json("modeRaw",now),"ble_dash");
            check(recorded.optJSONObject("values").optLong("modeRaw")==raw,"recorded sample retains full code "+raw);
        }
        for(Object raw:new Object[]{0,1,2,16,18,31,33,36,50,67,4294967295L,-1,3.5,32.5,34.5,"3","34","32",null,JSONObject.NULL,Double.NaN,Double.POSITIVE_INFINITY})
            check(CouiGaugePolicy.gearCode(raw)==-1,"unknown/malformed code never aliases a known gear: "+raw);
        JSONObject times=new JSONObject();
        JSONObject unknown=RideProjection.telemetry(json("modeRaw",67,"gearCode",3),json("modeRaw",now,"gearCode",now),times);
        check(unknown.optLong("modeRaw")==67 && times.optLong("modeRaw")==now,"unknown raw retained for diagnosis");
        check(!unknown.has("gearCode") && !times.has("gearCode"),"unknown raw cannot fall back to known legacy gear");
        JSONObject invalid=RideProjection.telemetry(json("modeRaw",3.5,"gearCode",1),json("modeRaw",now,"gearCode",now),new JSONObject());
        check(!invalid.has("modeRaw") && !invalid.has("gearCode"),"fractional raw rejected rather than truncated");
        JSONObject missingTime=RideProjection.telemetry(json("modeRaw",3,"gearCode",1),json("gearCode",now),new JSONObject());
        check(!missingTime.has("gearCode"),"missing raw time cannot revive a fallback gear");
        JSONObject legacy=RideProjection.telemetry(json("gearCode",2),json("gearCode",now),new JSONObject());
        check(legacy.optInt("gearCode",-1)==2,"existing gear-only records remain readable");
        JSONObject gauge=connected();sample(gauge,"modeRaw",3.5,now);metric(gauge,"modeRaw",now,null,"fractional gauge mode is unknown");
        check(CouiGaugePolicy.gearCode(32.0)==5,"integral numeric hill-hold mode distinct from parking");
        check(CouiGaugePolicy.gearCode(34.0)==4,"legacy parking code 34 still aliases P");
        sample(gauge,"modeRaw",32,now);
        check(CouiGaugePolicy.gearCode(CouiGaugePolicy.metric(gauge,"modeRaw",now+5000))==5,"hill-hold label keeps the existing freshness boundary");
        check(CouiGaugePolicy.gearCode(CouiGaugePolicy.metric(gauge,"modeRaw",now+5001))==-1,"expired parking mode remains unknown");
        gauge.put("connected",false);
        check(CouiGaugePolicy.gearCode(CouiGaugePolicy.metric(gauge,"modeRaw",now))==-1,"disconnected parking mode remains unknown");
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
        manager.emit(ready());check(manager.calls.get(3).equals("dash"),"handshake starts dash before optional periodic data");
        manager.emit(ready());check(manager.calls.get(4).equals("period"),"periodic setup cannot block dash startup");
        manager.emit(ready());manager.emit(ready());check(manager.calls.size()==5,"data notifications cannot repeat subscriptions");
        Handler.tick();check(manager.calls.subList(5,7).equals(List.of("check","renew")),"foreground watch revalidates and renews read-only auth without reconnecting");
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

        f=new Fixture();manager=f.start();manager.emit(json("state","error","reason","auth_failed"));Handler.drain();
        check(manager.closes==1 && !InductiveKeyManager.reserved && Handler.pending()==0,"authorization errors release transport and retire watch without retry");
        check(f.last().optString("reason").equals("auth_failed"),"terminal authorization error remains visible after cleanup");

        f=new Fixture();InductiveKeyManager.constructionThrows=true;f.start();
        check(f.last().optString("reason").equals("initialization_failed") && !InductiveKeyManager.reserved,"construction error is explicit and releases lease");

        Handler.reset();InductiveKeyManager.reset();NativeStore.active=new NativeStore.Session();
        List<JSONObject> invalid=new ArrayList<>();
        CouiGaugeSession broken=new CouiGaugeSession(new Context(),NativeStore.active,()->{throw new IllegalStateException();},invalid::add);
        broken.start();Handler.drain();check(invalid.get(0).optString("state").equals("stale_session"),"guard exceptions fail closed");
    }
    static void renewalAndDiagnostics() {
        Fixture f=new Fixture();InductiveKeyManager manager=f.start();
        manager.emit(ready());manager.emit(ready());manager.emit(ready());manager.emit(ready());
        Handler.advance(301_000);
        check(InductiveKeyManager.creates==1 && manager.closes==0 && Collections.frequency(manager.calls,"renew")==301,
            "long foreground watch checks renewal without rebuilding GATT or replaying subscriptions");
        f.session.close("background");Handler.drain();
        check(manager.diagnostics.size()==1 && manager.diagnostics.get(0).optString("reason").equals("background"),
            "explicit close reason survives actor cleanup");
        int calls=manager.calls.size();Handler.advance(10_000);
        check(manager.calls.size()==calls && Handler.pending()==0,"retired session cannot continue authorization renewal");

        f=new Fixture();manager=f.start();InductiveKeyManager retiring=manager;
        InductiveKeyManager.duringCheck=()->retiring.emit(json("state","error","reason","cloud_auth_expired"));
        Handler.tick();
        check(!manager.calls.contains("renew") && manager.closes==1 && Handler.pending()==0,
            "synchronous authorization revocation during check cannot renew a retired manager");
    }
    static void recovery() {
        Fixture f=new Fixture();InductiveKeyManager manager=f.start();
        for(int attempt=0;attempt<3;attempt++) {
            InductiveKeyManager old=manager;
            old.emit(json("state","error","reason","connect_failed"));
            check(f.last().optString("state").equals("reconnecting") && f.last().optBoolean("busy"),"transient failure enters bounded reconnect");
            check(old.closes==1 && !old.foreground && InductiveKeyManager.reserved,"retry retires prior transport but retains its own lease");
            int delivered=f.values.size();old.emit(ready());
            check(f.values.size()==delivered && !old.calls.contains("connect1"),"late callback from retired manager cannot reconnect");
            long delay=1000L<<attempt;
            Handler.advance(delay-1);check(InductiveKeyManager.creates==attempt+1,"backoff does not reconnect early "+delay);
            Handler.advance(1);manager=InductiveKeyManager.latest;
            check(InductiveKeyManager.creates==attempt+2 && manager.calls.subList(0,2).equals(List.of("readOnly","refresh")) && !manager.calls.contains("connect1"),"retry revalidates read-only identity before BLE "+delay);
        }
        manager.emit(json("state","error","reason","connect_failed"));Handler.drain();
        check(InductiveKeyManager.creates==4 && manager.closes==1 && Handler.pending()==0 && !InductiveKeyManager.reserved,"three consecutive retries exhaust and release transport");
        check(f.last().optString("state").equals("error") && f.last().optString("reason").equals("connect_failed"),"exhausted retry remains explicit");

        f=new Fixture();manager=f.start();manager.emit(json("state","disconnected","reason","link_lost"));
        f.session.close();Handler.drain();Handler.advance(10_000);
        check(InductiveKeyManager.creates==1 && Handler.pending()==0 && !InductiveKeyManager.reserved,"foreground stop cancels scheduled reconnect");

        f=new Fixture();manager=f.start();manager.emit(json("state","disconnected"));f.guard.set(false);Handler.advance(1000);
        check(InductiveKeyManager.creates==1 && Handler.pending()==0 && !InductiveKeyManager.reserved,"changed identity cancels scheduled reconnect");

        f=new Fixture();manager=f.start();manager.emit(json("state","disconnected"));Handler.advance(1000);manager=InductiveKeyManager.latest;
        manager.emit(json("state","ready","canReadVehicle",false));Handler.drain();
        check(!manager.calls.contains("connect1") && !InductiveKeyManager.reserved,"reconnect requires owner verification again");

        f=new Fixture();manager=f.start();manager.emit(json("state","error","reason","cloud_auth_expired"));Handler.drain();Handler.advance(10_000);
        check(InductiveKeyManager.creates==1 && Handler.pending()==0 && !InductiveKeyManager.reserved,"expired authorization never retries automatically");

        for(String reason:List.of("response_timeout","subscription_ack_invalid","response_invalid","write_failed","write_timeout")) {
            f=new Fixture();manager=f.start();manager.emit(ready());manager.emit(ready());manager.emit(ready());
            check(manager.calls.equals(List.of("readOnly","refresh","connect1","dash","period")),"dash is requested before optional period "+reason);
            manager.emit(json("state","error","reason",reason));
            check(f.last().optBoolean("periodUnavailable") && f.last().optString("state").equals("reconnecting"),"optional-period failure recorded "+reason);
            Handler.advance(1000);manager=InductiveKeyManager.latest;
            manager.emit(ready());manager.emit(ready());manager.emit(ready());
            check(manager.calls.equals(List.of("readOnly","refresh","connect1","dash")),"fallback restores gauge without repeating failed periodic request "+reason);
            check(f.last().optBoolean("periodUnavailable") && f.last().optBoolean("connected"),"gauge remains available with explicit periodic limitation "+reason);
            f.session.close();Handler.drain();
        }
    }
    static void stableRecoveryBudget() {
        Fixture f=new Fixture();InductiveKeyManager manager=f.start();
        for(int attempt=0;attempt<4;attempt++) {
            manager.emit(ready());manager.emit(ready());manager.emit(ready());manager.emit(ready());
            manager.emit(json("state","disconnected","reason","gatt_error"));
            if(attempt<3) {
                JSONObject diagnostic=manager.diagnostics.get(manager.diagnostics.size()-1);
                check(diagnostic.optString("stage").equals("reconnecting") && diagnostic.optInt("retryCount")==attempt+1,
                    "short reconnect keeps increasing actual retry count");
                Handler.advance(1000L<<attempt);manager=InductiveKeyManager.latest;
            }
        }
        Handler.drain();
        check(InductiveKeyManager.creates==4 && Handler.pending()==0 && !InductiveKeyManager.reserved,
            "brief successful subscriptions cannot reset retry budget into an infinite reconnect loop");

        f=new Fixture();manager=f.start();manager.emit(json("state","disconnected","reason","gatt_error"));
        Handler.advance(1000);manager=InductiveKeyManager.latest;
        manager.emit(ready());manager.emit(ready());manager.emit(ready());manager.emit(ready());
        Handler.advance(30_000);
        check(manager.diagnostics.stream().anyMatch(d->d.optString("stage").equals("stable") && d.optInt("retryCount")==1),
            "stable connection resets budget only after the complete observation window");
        manager.emit(json("state","disconnected","reason","gatt_error"));
        JSONObject diagnostic=manager.diagnostics.get(manager.diagnostics.size()-1);
        check(diagnostic.optInt("retryCount")==1 && diagnostic.optLong("durationMs")==1000,
            "new failure after a stable connection gets a fresh retry budget");
        f.session.close("manual_disconnect");Handler.drain();Handler.advance(60_000);
        check(Handler.pending()==0 && InductiveKeyManager.creates==2,"manual stop cancels retry and stability timers");
    }
    public static void main(String[] args) {policy();modes();lights();gps();session();recovery();renewalAndDiagnostics();stableRecoveryBudget();System.out.println("CouiGaugeContract PASS: "+checks+" checks (synthetic policy/actor only; real BLE/Android UI unverified)");}
}
