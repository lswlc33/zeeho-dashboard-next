package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 可选的车况提醒（默认全关）。只做"明确、不会误报"的三类：
 *   · 低电量：≤20% 且未充电，同一次放电只提醒一次，充电或回到 25% 以上后复位；
 *   · 车辆离线：在线 → 离线的那一次跃迁；
 *   · 胎压异常：车机 warningType 非 0，或压力低于 1.9 bar（15 分钟兜底任务里才查，不进 60 秒轮询）。
 *
 * 没有做「未锁车」：headLockState 实际是整车开机/关机，骑车途中就是"未锁"，
 * 按它提醒会在每次骑行时误报，不能据此判断用户是否忘记锁车。
 */
final class Alerts {

    private static final String TAG = "ZeehoWebNext";
    private static final float TIRE_WARN_BAR = 1.9f;

    private Alerts() {
    }

    static void checkStatus(Context c, NativeStore.Status s, NativeStore.Status old, boolean foreground) {
        checkStatus(c, s, old, foreground, true);
    }

    static void checkStatus(Context c, NativeStore.Status s, NativeStore.Status old, boolean foreground, boolean onlineUpdated) {
        if (s.soc >= 25 || (s.chargeKnown && (s.charge == 1 || s.charge == 2))) {
            NativeStore.setLowNotified(c, false);
        }
        if (!StatusFeed.freshVehicle(s)) return;
        NativeStore.Session session = NativeStore.snapshot(c);
        if (onlineUpdated && s.online == 1) PendingEvents.forget(c, session, PendingEvents.OFFLINE);
        if (onlineUpdated && s.online == 0 && old.online == 1) {
            Notify.pendingOffline(c, session, s, foreground || !NativeStore.backgroundEnabled(c));
        }
        if (foreground || !NativeStore.backgroundEnabled(c)) return;
        if (NativeStore.alertLow(c) && s.chargeKnown && s.charge == 0
            && s.soc >= 0 && s.soc <= 20 && !NativeStore.lowNotified(c)) {
            if (Notify.lowBattery(c, s)) NativeStore.setLowNotified(c, true);
        }
    }

    /** Monitor input is a clock-filtered, already accepted sample. This path never fetches. */
    static void checkStatus(Context c, MonitorIdentity.VehicleTicket t, NativeStore.Status s,
                            NativeStore.Status old, JSONObject accepted) {
        long at = Math.max(s.updatedAt, s.batteryAt);
        boolean charging = s.chargeKnown && (s.charge == 1 || s.charge == 2);
        if (charging || s.soc >= 25) PendingEvents.forget(c, t, PendingEvents.LOW);
        else if ((accepted.has("soc") || accepted.has("charging")) && s.chargeKnown && s.charge == 0
            && s.soc >= 0 && s.soc <= 20) raiseMonitor(c, t, PendingEvents.LOW, at, s.soc, -1);
        if (accepted.has("online") && !accepted.isNull("online")) {
            if (s.online == 1) PendingEvents.forget(c, t, PendingEvents.OFFLINE);
            else if (s.online == 0 && old.online == 1) raiseMonitor(c, t, PendingEvents.OFFLINE, s.updatedAt, -1, -1);
        }
        monitorTire(c, t, accepted, "Front", PendingEvents.TIRE_FRONT, accepted.optLong("tireAtFront", 0));
        monitorTire(c, t, accepted, "Rear", PendingEvents.TIRE_REAR, accepted.optLong("tireAtRear", 0));
    }

    private static void monitorTire(Context c, MonitorIdentity.VehicleTicket t, JSONObject accepted,
                                    String side, String kind, long at) {
        if (at <= 0 || !NativeStore.notifyOn(c, NativeStore.N_TIRE)) return;
        double pressure = accepted.optDouble("tire" + side, -1);
        int warning = accepted.optInt("tireWarning" + side, -1);
        if (warning > 0 || pressure >= 0 && pressure < TIRE_WARN_BAR) raiseMonitor(c, t, kind, at, -1, pressure);
        else if (warning == 0 || pressure >= TIRE_WARN_BAR) PendingEvents.forget(c, t, kind);
    }

    static void raiseMonitor(Context c, MonitorIdentity.VehicleTicket t, String kind, long at, int soc, double pressure) {
        try { PendingEvents.raise(c, t, kind, at, new JSONObject().put("soc", soc).put("pressure", pressure)); }
        catch (Exception ignored) { }
    }

    /** 胎压检查：只在 15 分钟兜底任务里调用，避免给 60 秒轮询再加一个请求。 */
    static void checkTire(Context c) {
        checkTire(c, () -> true);
    }

    static void checkTire(Context c, java.util.function.BooleanSupplier callerGuard) {
        checkTire(c, callerGuard, "tire-alert");
    }

    static void checkTire(Context c, java.util.function.BooleanSupplier callerGuard, String source) {
        long backgroundGeneration = NativeStore.backgroundGeneration();
        java.util.function.BooleanSupplier guard = () -> callerGuard.getAsBoolean() && NativeStore.backgroundEnabled(c)
            && backgroundGeneration == NativeStore.backgroundGeneration();
        if (!NativeStore.alertTire(c)) return;
        NativeStore.Session session = NativeStore.snapshot(c);
        if (NativeStore.vehicleAuthFailed(c, session)) return;
        String token = session.vehicleToken, vin = session.vin;
        if (!Poller.active(c, session, guard)) return;
        final AppLog.Scope scope = ApiClient.accountScope(c, session, source,
            java.util.UUID.randomUUID().toString(), true);
        String phase = "end";
        tireEvent(scope, "start", "check");
        try {
            ApiClient api = new ApiClient(token, scope);
            // 提醒独立运行，没有 Poller 的同轮首页；三段都守卫，依赖失败不猜类型。
            ApiClient.Result home = tireRequest(c, session, guard, () -> api.vehicleHome(vin));
            if (home == null) { phase = "interrupted"; return; }
            if (!home.ok || home.auth) { phase = "failed"; return; }
            ApiClient.Result items = tireRequest(c, session, guard, () -> api.vehicleSetItems(vin));
            if (items == null) { phase = "interrupted"; return; }
            if (!items.ok || items.auth) { phase = "failed"; return; }
            if (ApiClient.tireSensorType(home, items, vin) == null) return;
            ApiClient.Result r = tireRequest(c, session, guard, () -> api.tireMonitor(vin, home, items));
            if (r == null) { phase = "interrupted"; return; }
            if (!r.ok || r.auth) { phase = "failed"; return; }
            JSONObject d = ApiClient.obj(r);
            if (d == null) return;
            JSONArray list = d.optJSONArray("realTimeData");
            if (list == null) return;
            long at = System.currentTimeMillis();
            boolean sawSensor = false, anyBad = false;
            for (int i = 0; i < list.length(); i++) {
                JSONObject sensor = list.optJSONObject(i);
                if (sensor == null) continue;
                int position = sensor.optInt("sensorPosition", 0);
                if (position != 1 && position != 2) continue;
                double pressure = sensor.optDouble("tirePressure", Double.NaN);
                int warn = sensor.optInt("warningType", 0);
                boolean pressureKnown = Double.isFinite(pressure) && pressure >= 0;
                if (!pressureKnown && !sensor.has("warningType")) continue;
                sawSensor = true;
                boolean bad = warn > 0 || (pressureKnown && pressure < TIRE_WARN_BAR);
                synchronized (NativeStore.LOCK) {
                    if (!Poller.active(c, session, guard) || !NativeStore.alertTire(c)) return;
                    String kind = position == 1 ? PendingEvents.TIRE_FRONT : PendingEvents.TIRE_REAR;
                    if (bad) {
                        anyBad = true;
                        Notify.pendingTire(c, session, position, pressure, warn, at);
                    } else PendingEvents.forget(c, session, kind);
                }
            }
            if (sawSensor && !anyBad) NativeStore.setTireNotified(c, false);
        } catch (Exception e) {
            phase = "failed";
            Log.w(TAG, "tire alert check failed", e);
        } finally {
            tireEvent(scope, "end", "outcome=" + phase);
        }
    }

    private static ApiClient.Result tireRequest(Context c, NativeStore.Session session,
                                                java.util.function.BooleanSupplier guard,
                                                java.util.function.Supplier<ApiClient.Result> call) {
        if (!Poller.active(c, session, guard)) return null;
        ApiClient.Result result = call.get();
        if (!Poller.active(c, session, guard)) {
            if (result != null) result.discard("cancelled_or_stale_session");
            return null;
        }
        return result;
    }

    private static void tireEvent(AppLog.Scope scope, String phase, String detail) {
        try { AppLog.event(scope, "background", "tire alert", phase, "failed".equals(phase) ? "err" : "info", detail); }
        catch (RuntimeException ignored) { }
    }
}
