package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;

// Storage, transport and packet/sink seams only. No election, request coalescing or identity substitute.
final class NativeStore {
    static final Object LOCK = new Object();
    static boolean enabled = true;
    static Session receipt;
    static final Map<Integer, Session> widgets = new LinkedHashMap<>();
    static final class Session {
        final String accountId, token, uid, vin, name, vehicleAccountId, vehicleToken, vehicleUid;
        final long epoch, vehicleEpoch;
        Session(String accountId, String token, String uid, String vin, String name,
                String vehicleAccountId, String vehicleToken, String vehicleUid, long epoch, long vehicleEpoch) {
            this.accountId = accountId; this.token = token; this.uid = uid; this.vin = vin; this.name = name;
            this.vehicleAccountId = vehicleAccountId; this.vehicleToken = vehicleToken;
            this.vehicleUid = vehicleUid; this.epoch = epoch; this.vehicleEpoch = vehicleEpoch;
        }
        boolean vehicleReady() { return !vin.isEmpty() && !vehicleToken.isEmpty(); }
    }
    static final class Status {
        boolean chargeKnown;
        int charge, lock;
        long updatedAt, batteryAt, msgAt;
    }
    static boolean backgroundEnabled(Context c) { return enabled; }
    static Session snapshot(Context c) { return receipt; }
    static Session receiptSnapshot() { return receipt; }
    static void cleanLegacySnapshots(Context c) { }
    static Status statusFor(Context c, Object ticket) { return new Status(); }
    static SharedPreferences scopeSp(Context c, String key) { return c.getSharedPreferences(key, 0); }
    static int[] widgetIds(Context c) { return widgets.keySet().stream().mapToInt(Integer::intValue).toArray(); }
    static String widgetEffectiveVin(Context c, int id) { return widgets.get(id).vin; }
    static Session vehicleSession(Context c, String vin) {
        for (Session route : widgets.values()) if (route.vin.equals(vin)) return route;
        return null;
    }
}

final class AppLog {
    static final class Scope {
        final String accountId, source;
        final boolean vehicle;
        Scope(String accountId, String source, boolean vehicle) {
            this.accountId = accountId; this.source = source; this.vehicle = vehicle;
        }
    }
}

final class ApiClient {
    static final class Call {
        final String endpoint, target, token;
        final AppLog.Scope scope;
        final long startedAt = System.nanoTime();
        volatile long finishedAt;
        Call(String endpoint, String target, String token, AppLog.Scope scope) {
            this.endpoint = endpoint; this.target = target; this.token = token; this.scope = scope;
        }
        boolean vehicle() { return !endpoint.equals("msgList") && !endpoint.equals("integralTotal"); }
    }
    static final class Gate {
        final String endpoint, target, token;
        final AtomicBoolean claimed = new AtomicBoolean();
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        Gate(String endpoint, String target, String token) { this.endpoint = endpoint; this.target = target; this.token = token; }
        boolean matches(Call c) { return endpoint.equals(c.endpoint) && target.equals(c.target) && token.equals(c.token); }
    }
    static final class Result {
        final JSONObject value;
        final Call call;
        Result(JSONObject value, Call call) { this.value = value; this.call = call; }
        void discard(String reason) { discarded.add(new Discard(call, reason)); }
    }
    static final class Discard {
        final Call call;
        final String reason;
        Discard(Call call, String reason) { this.call = call; this.reason = reason; }
    }
    static final List<Call> calls = new CopyOnWriteArrayList<>();
    static final List<Gate> gates = new CopyOnWriteArrayList<>();
    static final List<Discard> discarded = new CopyOnWriteArrayList<>();
    static final List<String> failures = new CopyOnWriteArrayList<>();
    static final Map<String, AtomicInteger> activeVins = new ConcurrentHashMap<>(), maximumVins = new ConcurrentHashMap<>();
    static final Map<String, AtomicInteger> activeTokens = new ConcurrentHashMap<>(), maximumTokens = new ConcurrentHashMap<>();
    static final AtomicInteger active = new AtomicInteger(), maximum = new AtomicInteger();
    final String token;
    final AppLog.Scope scope;
    ApiClient(String token, AppLog.Scope scope) { this.token = token; this.scope = scope; }
    static AppLog.Scope accountScope(Context c, NativeStore.Session s, String source, String run, boolean vehicle) {
        return new AppLog.Scope(vehicle ? s.vehicleAccountId : s.accountId, source, vehicle);
    }
    static Gate block(String endpoint, String target, String token) {
        Gate gate = new Gate(endpoint, target, token); gates.add(gate); return gate;
    }
    static void reset() {
        calls.clear(); gates.clear(); discarded.clear(); failures.clear();
        activeVins.clear(); maximumVins.clear(); activeTokens.clear(); maximumTokens.clear();
        active.set(0); maximum.set(0);
    }
    private static void enter(Map<String, AtomicInteger> running, Map<String, AtomicInteger> max, String key) {
        int n = running.computeIfAbsent(key, ignored -> new AtomicInteger()).incrementAndGet();
        max.computeIfAbsent(key, ignored -> new AtomicInteger()).accumulateAndGet(n, Math::max);
    }
    private Result request(String endpoint, String target) {
        Call call = new Call(endpoint, target, token, scope);
        calls.add(call); // Deliberately record EVERY invocation, including concurrent/duplicate calls.
        maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
        enter(activeTokens, maximumTokens, token);
        if (call.vehicle()) enter(activeVins, maximumVins, target);
        try {
            for (Gate gate : gates) if (gate.matches(call) && gate.claimed.compareAndSet(false, true)) {
                gate.entered.countDown();
                if (!gate.release.await(10, TimeUnit.SECONDS)) {
                    failures.add("Unreleased API gate: " + endpoint + "/" + target);
                    throw new IllegalStateException(failures.get(failures.size() - 1));
                }
            }
            JSONObject value = new JSONObject().put("endpoint", endpoint).put("target", target).put("token", token);
            if (endpoint.equals("msgList")) value.put("messageVOList", new JSONArray());
            return new Result(value, call);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failures.add("Interrupted API gate: " + endpoint + "/" + target);
            throw new IllegalStateException(e);
        } finally {
            call.finishedAt = System.nanoTime();
            if (call.vehicle()) activeVins.get(target).decrementAndGet();
            activeTokens.get(token).decrementAndGet(); active.decrementAndGet();
        }
    }
    Result msgList(String uid, int count, int page) { return request("msgList", uid); }
    Result integralTotal(String uid) { return request("integralTotal", uid); }
    Result vehicleHome(String vin) { return request("vehicleHome", vin); }
    Result batteryInfo(String vin) { return request("batteryInfo", vin); }
    Result rideHome(String vin) { return request("rideHome", vin); }
    Result vehicleSetItems(String vin) { return request("setItems", vin); }
    Result tireMonitor(String vin, Result home, Result items) { return request("tireMonitor", vin); }
    static Object tireSensorType(Result home, Result items, String vin) { return null; }
    static JSONObject obj(Result result) { return result == null ? null : result.value; }
}

final class StatusFeed {
    static final class VehicleWrite {
        final String vin, ownerId, token, vehicleKey, selectionVersion;
        final JSONObject packet;
        VehicleWrite(JSONObject packet, MonitorIdentity.VehicleTicket t) {
            this.packet = packet; vin = t.vin; ownerId = t.ownerId; vehicleKey = t.vehicleKey;
            token = MonitorIdentity.session(t).vehicleToken; selectionVersion = t.selectionVersion;
        }
    }
    static final class AccountWrite {
        final String accountId, token;
        AccountWrite(MonitorIdentity.AccountTicket t) { accountId = t.accountId; token = MonitorIdentity.session(t).token; }
    }
    static final List<VehicleWrite> vehicles = new CopyOnWriteArrayList<>();
    static final List<AccountWrite> accounts = new CopyOnWriteArrayList<>();
    // Intentionally NO authorization/filtering here: stale results must never reach this sink.
    static void apply(Context c, JSONObject packet, MonitorIdentity.VehicleTicket ticket, AppLog.Scope scope) {
        vehicles.add(new VehicleWrite(packet, ticket));
    }
    static void apply(Context c, JSONObject packet, MonitorIdentity.AccountTicket ticket, AppLog.Scope scope) {
        accounts.add(new AccountWrite(ticket));
    }
    static void reset() { vehicles.clear(); accounts.clear(); }
}

final class Poller {
    // Force extras on every admitted sample; preference caching must not hide duplicated vehicle work.
    static final long RIDE_INTERVAL_MS = 0, TIRE_INTERVAL_MS = 0;
    static final class TimedResult {
        final ApiClient.Result result;
        final long requestAt, receivedAt;
        TimedResult(ApiClient.Result result, long requestAt, long receivedAt) {
            this.result = result; this.requestAt = requestAt; this.receivedAt = receivedAt;
        }
        boolean ok() { return result != null; }
        boolean auth() { return false; }
        JSONObject object(int index) { return ApiClient.obj(result); }
    }
    static JSONObject packet(TimedResult home, TimedResult battery, TimedResult messages, String vin, long ha, long ba, long ma) {
        JSONObject packet = new JSONObject().put("vin", vin);
        if (home.ok()) packet.put("home", home.object(0));
        if (battery.ok()) packet.put("battery", battery.object(0));
        if (messages.ok()) packet.put("messages", messages.object(0));
        return packet;
    }
    static void putExtras(JSONObject packet, JSONObject ride, JSONObject score, Object ignored) {
        if (ride != null) packet.put("ride", ride);
        if (score != null) packet.put("score", score);
    }
    static void putTireFields(JSONObject packet, JSONObject tire) { }
}
