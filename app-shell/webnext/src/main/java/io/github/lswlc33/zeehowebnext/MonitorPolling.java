package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.time.LocalDate;

/** Shared monitor execution. A work item is one account message page or one owner's vehicle sample. */
final class MonitorPolling {
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, work -> {
        Thread t = new Thread(work, "monitor-object"); t.setDaemon(true); return t;
    });
    private static LongSupplier clockSource = System::currentTimeMillis;
    private static final MonitorQueue QUEUE = new MonitorQueue(WORKERS, () -> clockSource.getAsLong());
    private static final Poller.TimedResult NONE = new Poller.TimedResult(null, 0, 0);
    private MonitorPolling() { }
    static MonitorQueue.Snapshot snapshot() { return QUEUE.snapshot(); }
    static void unsubscribe(BooleanSupplier consumer) { QUEUE.unsubscribe(consumer); }
    static void run(Context context, boolean manual, BooleanSupplier caller, String source) {
        Context c = context.getApplicationContext();
        if (!caller.getAsBoolean() || Thread.currentThread().isInterrupted()) return;
        boolean continuing = "monitor-service".equals(source);
        // Each blocking caller owns its wait, even if several callers share the same guard.
        BooleanSupplier subscriber = continuing ? caller : new BooleanSupplier() {
            @Override public boolean getAsBoolean() { return caller.getAsBoolean(); }
        };
        NativeStore.cleanLegacySnapshots(c);
        List<MonitorQueue.Task> tasks = new ArrayList<>();
        List<NativeStore.Session> widgets = new ArrayList<>();
        for (int id : NativeStore.widgetIds(c)) {
            NativeStore.Session route = NativeStore.vehicleSession(c, NativeStore.widgetEffectiveVin(c, id));
            if (route != null) widgets.add(route);
        }
        if (manual) {
            NativeStore.Session current = NativeStore.snapshot(c);
            if (current.vehicleReady()) widgets.add(current);
        }
        MonitorIdentity.refreshWidgets(c, manual || NativeStore.backgroundEnabled(c) ? widgets : Collections.emptyList(), manual);
        List<MonitorIdentity.VehicleTicket> vehicles = MonitorIdentity.pollingVehicles(c);
        for (MonitorIdentity.AccountTicket ticket : MonitorIdentity.accounts(c)) {
            NativeStore.Session s = MonitorIdentity.session(ticket);
            AppLog.Scope scope = ApiClient.accountScope(c, s, source, UUID.randomUUID().toString(), false);
            tasks.add(new MonitorQueue.Task("message|" + ticket.accountKey, ticket.accountKey, ticket.credentialVersion,
                subscriber, shared -> account(c, ticket, shared, scope, manual)));
        }
        for (MonitorIdentity.VehicleTicket ticket : vehicles) {
            NativeStore.Session s = MonitorIdentity.session(ticket);
            AppLog.Scope scope = ApiClient.accountScope(c, s, source, UUID.randomUUID().toString(), true);
            tasks.add(new MonitorQueue.Task("vehicle|" + MonitorIdentity.physicalVehicleKey(ticket.vin), ticket.accountTicket.accountKey,
                ticket.accountTicket.credentialVersion, ticket.selectionVersion, subscriber, shared -> vehicle(c, ticket, shared, scope, manual)));
        }
        List<CompletableFuture<MonitorQueue.Result>> requests = QUEUE.submit(tasks, manual);
        // Service is a continuing subscriber: its next tick must replenish due objects even while
        // another account still has slow work. Jobs/widgets may wait for their admitted cycle.
        if (continuing) return;
        try {
            for (CompletableFuture<?> request : requests) {
                try { request.get(); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return; }
                catch (ExecutionException ignored) { }
            }
        } finally { QUEUE.unsubscribe(subscriber); }
    }
    private static boolean active(BooleanSupplier guard) { return guard.getAsBoolean() && !Thread.currentThread().isInterrupted(); }
    private static Poller.TimedResult request(BooleanSupplier guard, Supplier<ApiClient.Result> call) {
        if (!active(guard)) return NONE;
        long before = System.currentTimeMillis();
        ApiClient.Result result = call.get();
        long after = System.currentTimeMillis();
        if (!active(guard)) { if (result != null) result.discard("monitor_revoked"); return NONE; }
        return new Poller.TimedResult(result, before, after);
    }
    private static MonitorQueue.Result vehicle(Context c, MonitorIdentity.VehicleTicket ticket, BooleanSupplier caller, AppLog.Scope scope, boolean manual) throws Exception {
        BooleanSupplier guard = () -> caller.getAsBoolean() && MonitorIdentity.currentVehicle(c, ticket);
        if (!active(guard)) return new MonitorQueue.Result(true, false, 0);
        NativeStore.Session s = MonitorIdentity.session(ticket);
        ApiClient api = new ApiClient(s.vehicleToken, scope);
        Poller.TimedResult home = request(guard, () -> api.vehicleHome(ticket.vin));
        Poller.TimedResult battery = home.auth() ? NONE : request(guard, () -> api.batteryInfo(ticket.vin));
        if (!active(guard)) return new MonitorQueue.Result(true, false, 0);
        if (home.auth() || battery.auth()) return new MonitorQueue.Result(false, true, 1_800_000);
        if (!home.ok() && !battery.ok()) return new MonitorQueue.Result(false, false, 60_000);
        NativeStore.Status old = NativeStore.statusFor(c, ticket);
        JSONObject json = Poller.packet(home, battery, NONE, ticket.vin, old.updatedAt, old.batteryAt, 0);
        android.content.SharedPreferences prefs = NativeStore.scopeSp(c, ticket.vehicleKey);
        long now = System.currentTimeMillis();
        // A previous source’s successful request is not coverage for an empty vehicle snapshot.
        boolean refill = manual || old.updatedAt == 0;
        JSONObject ride = null;
        JSONObject rideMonth = null;
        String month = LocalDate.now().toString().substring(0, 7);
        if (home.ok() && (refill || now - prefs.getLong("rideFetchedAt", 0) >= Poller.RIDE_INTERVAL_MS)) {
            Poller.TimedResult r = request(guard, () -> api.rideHome(ticket.vin));
            if (r.auth()) return new MonitorQueue.Result(false, true, 1_800_000);
            ride = r.object(0);
            if (ride != null) MonitorIdentity.commitVehicle(c, ticket, () -> prefs.edit().putLong("rideFetchedAt", r.receivedAt).apply());
        }
        if (home.ok() && (refill || now - prefs.getLong("rideMonthFetchedAt", 0) >= Poller.RIDE_INTERVAL_MS)) {
            Poller.TimedResult r = request(guard, () -> api.rideMonth(ticket.vin, month));
            if (r.auth()) return new MonitorQueue.Result(false, true, 1_800_000);
            rideMonth = r.object(0);
            if (rideMonth != null) {
                Poller.putRideMonthDays(json, rideMonth, month);
                if (json.has("monthDays")) {
                    MonitorIdentity.commitVehicle(c, ticket, () -> prefs.edit().putLong("rideMonthFetchedAt", r.receivedAt).apply());
                }
            }
        }
        if (home.ok() && (refill || now - prefs.getLong("tireFetchedAt", 0) >= Poller.TIRE_INTERVAL_MS)) {
            Poller.TimedResult items = request(guard, () -> api.vehicleSetItems(ticket.vin));
            if (items.auth()) return new MonitorQueue.Result(false, true, 1_800_000);
            if (items.ok() && ApiClient.tireSensorType(home.result, items.result, ticket.vin) != null) {
                Poller.TimedResult r = request(guard, () -> api.tireMonitor(ticket.vin, home.result, items.result));
                if (r.auth()) return new MonitorQueue.Result(false, true, 1_800_000);
                JSONObject tire = r.object(0);
                if (tire != null) {
                    JSONObject sample = new JSONObject();
                    Poller.putTireFields(sample, tire);
                    if (sample.length() > 0) {
                        json.put("tireSample", sample.put("at", r.receivedAt).put("requestAt", r.requestAt));
                        MonitorIdentity.commitVehicle(c, ticket, () -> prefs.edit().putLong("tireFetchedAt", r.receivedAt).apply());
                    }
                }
            }
        }
        Poller.putExtras(json, ride, null, null);
        if (!active(guard)) return new MonitorQueue.Result(true, false, 0);
        StatusFeed.apply(c, json, ticket, scope);
        NativeStore.Status status = NativeStore.statusFor(c, ticket);
        return new MonitorQueue.Result(home.ok() && battery.ok(), false,
            MonitorQueue.vehicleInterval(status.charge, status.lock, status.chargeKnown));
    }
    private static MonitorQueue.Result account(Context c, MonitorIdentity.AccountTicket ticket, BooleanSupplier caller, AppLog.Scope scope, boolean manual) throws Exception {
        BooleanSupplier guard = () -> caller.getAsBoolean() && MonitorIdentity.authorized(c, ticket, "request_or_response");
        if (!active(guard)) return new MonitorQueue.Result(true, false, 0);
        NativeStore.Session s = MonitorIdentity.session(ticket);
        ApiClient api = new ApiClient(s.token, scope);
        Poller.TimedResult messages = request(guard, () -> api.msgList(s.uid, 20, 1));
        if (!active(guard)) return new MonitorQueue.Result(true, false, 0);
        if (!messages.ok()) return new MonitorQueue.Result(false, messages.auth(), 60_000);
        NativeStore.Status old = NativeStore.statusFor(c, ticket);
        JSONObject json = Poller.packet(NONE, NONE, messages, "", 0, 0, old.msgAt);
        android.content.SharedPreferences prefs = NativeStore.scopeSp(c, ticket.accountKey);
        JSONObject first = ApiClient.obj(messages.result);
        JSONArray pages = new JSONArray().put(first);
        JSONArray rows = first == null ? null : first.optJSONArray("messageVOList");
        boolean complete = rows != null && rows.length() < 20;
        boolean success = true, auth = false;
        Set<String> seen = new HashSet<>();
        int nextPage = Math.max(2, prefs.getInt("messageNextPage", 2));
        for (int budget = 0; !complete && budget < 2; budget++) {
            int page = nextPage;
            if (rows == null) { success = false; break; }
            boolean progressed = false;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null && seen.add(row.optString("messageId", ""))) progressed = true;
            }
            if (!progressed) { success = false; break; }
            final int number = page;
            Poller.TimedResult next = request(guard, () -> api.msgList(s.uid, 20, number));
            if (!next.ok()) { success = false; auth = next.auth(); break; }
            JSONObject data = ApiClient.obj(next.result); pages.put(data);
            rows = data == null ? null : data.optJSONArray("messageVOList");
            if (rows == null) { success = false; break; }
            complete = rows.length() < 20;
            nextPage = page + 1;
        }
        if (!active(guard)) return new MonitorQueue.Result(true, false, 0);
        json.put("messagePage", first).put("messagePages", pages).put("messagePagesComplete", complete);
        final int resumePage = complete ? 2 : nextPage;
        if (success) MonitorIdentity.commitIfAuthorized(c, ticket, () -> prefs.edit().putInt("messageNextPage", resumePage).apply());
        if (!auth && (manual || System.currentTimeMillis() - prefs.getLong("scoreFetchedAt", 0) >= Poller.RIDE_INTERVAL_MS)) {
            Poller.TimedResult score = request(guard, () -> api.integralTotal(s.uid));
            auth = score.auth();
            Poller.putExtras(json, null, score.object(0), null);
            if (score.ok()) MonitorIdentity.commitIfAuthorized(c, ticket, () -> prefs.edit().putLong("scoreFetchedAt", score.receivedAt).apply());
        }
        if (!auth && (manual || System.currentTimeMillis() - prefs.getLong("userInfoFetchedAt", 0) >= Poller.RIDE_INTERVAL_MS)) {
            Poller.TimedResult user = request(guard, () -> api.userInfo(s.uid));
            auth = user.auth();
            JSONObject userObj = user.object(0);
            if (userObj != null) {
                Poller.putUserFields(json, userObj);
                if (json.has("fans") || json.has("follows") || json.has("posts")) {
                    MonitorIdentity.commitIfAuthorized(c, ticket, () -> prefs.edit().putLong("userInfoFetchedAt", user.receivedAt).apply());
                }
            }
        }
        if (!active(guard)) return new MonitorQueue.Result(true, false, 0);
        StatusFeed.apply(c, json, ticket, scope);
        return new MonitorQueue.Result(success, auth, 60_000);
    }
}
