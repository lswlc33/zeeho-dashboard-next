package io.github.lswlc33.zeehowebnext;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** 服务自持 GPS；只接真实 hasSpeed，不读坐标，也不以回执/poll时刻给旧 fix 续命。 */
final class RideGps implements AutoCloseable {
    interface Listener {
        void changed(JSONObject snapshot);
        void sample(double speedKph, long at, long elapsedNanos, long sequence, long registrationGeneration);
        default void diagnostics(JSONObject value) { }
    }
    private static final long FRESH_NS = 10_000_000_000L;
    private final Context app;
    private final Handler actor;
    private final BooleanSupplier owned;
    private final Listener listener;
    private final Object lock = new Object();
    private final Object sampleLock;
    private final AtomicLong generation = new AtomicLong();
    private final List<Registration> registrations = new ArrayList<>();
    private volatile boolean enabled, closed, permissionBlocked;
    private volatile String cached = RideProjection.gps(false, "disabled", "", null, null, 0).toString();
    private double speed = Double.NaN;
    private long at, fixNanos, gpsNanos, sequence;
    private String state = "disabled", reason = "";
    private final java.util.Map<String, Long> rejected = new java.util.LinkedHashMap<>();
    private long received, lastDiagnostic;
    private String diagnosticState = "";

    private static final class Registration {
        final LocationManager manager;
        final LocationListener listener;
        final String provider;
        Registration(LocationManager manager, LocationListener listener, String provider) {
            this.manager = manager; this.listener = listener; this.provider = provider;
        }
    }

    RideGps(Context c, Handler actor, BooleanSupplier owned, Listener listener) {
        this(c, actor, owned, listener, new Object());
    }
    RideGps(Context c, Handler actor, BooleanSupplier owned, Listener listener, Object sampleLock) {
        app = c.getApplicationContext(); this.actor = actor; this.owned = owned; this.listener = listener;
        this.sampleLock = sampleLock;
    }
    /** 调用方在关闭共享的小锁内完成最终受理；只读内存，不在这里做投影/通知/IPC。 */
    boolean admitSample(long registrationGeneration, java.util.function.BooleanSupplier admission) {
        synchronized (sampleLock) {
            return enabled && !closed && !permissionBlocked && generation.get() == registrationGeneration
                && current() && admission.getAsBoolean();
        }
    }
    private long nextGeneration() {
        synchronized (sampleLock) { return generation.incrementAndGet(); }
    }

    static boolean permission(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    private boolean finePermission() {
        return app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    private boolean current() {
        try { return !closed && owned.getAsBoolean(); } catch (RuntimeException revoked) { return false; }
    }

    /** 权限恢复必须由前台显式 gps_on 再授权，tick 不能悄悄启动曾被拒绝的采集。 */
    void setEnabled(boolean value) {
        if (!value) { disableImmediately(); return; }
        if (!current()) return;
        // 显式重试才重建失效监听；普通 tick 不反复重注册，且不沿用上次定位。
        if (enabled && ("stale".equals(state) || "error".equals(state))) { detach(); clearFix(); }
        boolean granted = permission(app);
        synchronized (sampleLock) {
            if (closed || !current()) return;
            enabled = true; permissionBlocked = !granted;
        }
        if (permissionBlocked) {
            detach(); clearFix(); state = "permission_required"; reason = "permission_required"; publish(); return;
        }
        reconcile(); publish();
    }

    void tick() {
        if (!enabled || closed) return;
        if (!current()) { disableImmediately(); return; }
        if (!permission(app)) {
            permissionBlocked = true; detach(); clearFix(); state = "permission_required";
            reason = "permission_required"; publish(); return;
        }
        if (permissionBlocked) { publish(); return; }
        reconcile();
        if (fixNanos > 0 && !fresh()) { state = "stale"; reason = "stale_fix"; }
        publish();
    }

    private void reconcile() {
        if (!enabled || !current() || permissionBlocked) return;
        LocationManager manager = app.getSystemService(LocationManager.class);
        boolean gps = false, network = false;
        try {
            gps = manager != null && finePermission() && manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
            network = manager != null && manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (SecurityException denied) {
            permissionBlocked = true; detach(); clearFix(); state = "permission_required"; reason = "permission_required"; return;
        } catch (RuntimeException unavailable) { }
        List<String> wanted = new ArrayList<>();
        if (gps) wanted.add(LocationManager.GPS_PROVIDER);
        if (network) wanted.add(LocationManager.NETWORK_PROVIDER);
        boolean same;
        synchronized (lock) {
            same = registrations.size() == wanted.size();
            for (Registration registration : registrations)
                same &= registration.manager == manager && wanted.contains(registration.provider);
        }
        if (same && !wanted.isEmpty()) return;
        detach(); clearFix();
        if (wanted.isEmpty()) { state = "unavailable"; reason = "provider_disabled"; return; }
        long run = nextGeneration();
        List<Registration> created = new ArrayList<>();
        boolean denied = false;
        try {
            for (String provider : wanted) {
                LocationListener callbacks = callbacks(run, provider);
                Registration registration = new Registration(manager, callbacks, provider);
                // Binder IPC 都在字段锁之外；关闭期间即刻变代，登记返回后再守一次。
                created.add(registration);
                manager.requestLocationUpdates(provider, 1000L, 0f, callbacks, actor.getLooper());
            }
        } catch (SecurityException missing) { denied = true; }
        catch (RuntimeException failed) {
            remove(created); state = "error"; reason = "location_request_failed"; return;
        }
        boolean allowed = !denied && permission(app) && current();
        boolean keep;
        synchronized (lock) {
            keep = allowed && enabled && !closed && generation.get() == run;
            if (keep) registrations.addAll(created);
        }
        if (!keep) {
            remove(created);
            if (denied || !permission(app)) {
                permissionBlocked = true; state = "permission_required"; reason = "permission_required";
            }
            return;
        }
        state = "waiting"; reason = "waiting_fix";
    }

    private LocationListener callbacks(long run, String provider) {
        return new LocationListener() {
            @Override public void onLocationChanged(Location location) { accept(run, provider, location); }
            @Override public void onProviderDisabled(String name) {
                if (generation.get() == run && enabled) { detach(); clearFix(); reconcile(); publish(); }
            }
            @Override public void onProviderEnabled(String name) {
                if (generation.get() == run && enabled) { reconcile(); publish(); }
            }
            @Override public void onStatusChanged(String name, int status, Bundle extras) { }
        };
    }

    private void accept(long run, String provider, Location location) {
        if (!enabled || !current() || generation.get() != run) return;
        received++;
        if (location == null || !location.hasSpeed()) { reject("no_speed"); return; }
        if (!permission(app)) { permissionBlocked = true; detach(); clearFix(); state = "permission_required";
            reason = "permission_required"; publish(); return; }
        double value = location.getSpeed() * 3.6;
        long actualNanos = location.getElapsedRealtimeNanos(), nowNanos = SystemClock.elapsedRealtimeNanos();
        long age = nowNanos - actualNanos;
        if (!Double.isFinite(value) || value < 0 || value > 400) { reject("invalid_speed"); return; }
        if (actualNanos <= 0 || age < 0 || age >= FRESH_NS) { reject("invalid_age"); return; }
        if (LocationManager.NETWORK_PROVIDER.equals(provider) && gpsNanos > 0
                && nowNanos - gpsNanos >= 0 && nowNanos - gpsNanos < FRESH_NS) { reject("gps_primary"); return; }
        // 定位和手机墙钟不是同一时钟；只用单调时间排序，真实年龄不能被接收时间续命。
        if (actualNanos <= fixNanos) { reject("out_of_order"); return; }
        long sampledAt = System.currentTimeMillis() - age / 1_000_000L;
        if (sampledAt <= 0 || !current() || !enabled || generation.get() != run) return;
        synchronized (lock) {
            if (!enabled || closed || generation.get() != run || !current()) return;
            speed = value; at = sampledAt; fixNanos = actualNanos;
            if (LocationManager.GPS_PROVIDER.equals(provider)) gpsNanos = actualNanos;
            sequence++; state = "fresh"; reason = "";
        }
        if (!enabled || !current() || generation.get() != run) return;
        // 先交付本点的连接代次/采样事实，再发状态；服务不再拿上一点的落盘结果过滤新点。
        try { listener.sample(value, sampledAt, actualNanos, sequence, run); }
        finally { if (enabled && current() && generation.get() == run) publish(); }
    }

    private boolean fresh() {
        long age = SystemClock.elapsedRealtimeNanos() - fixNanos;
        return enabled && fixNanos > 0 && sequence > 0 && Double.isFinite(speed)
            && age >= 0 && age < FRESH_NS;
    }
    private JSONObject value() {
        boolean valid = "fresh".equals(state) && fresh();
        long age = SystemClock.elapsedRealtimeNanos() - fixNanos;
        // 当前墙钟只用于展示格式，年龄始终来自原fix；回拨/校时不会使旧点复活。
        long sampledAt = valid ? System.currentTimeMillis() - age / 1_000_000L : 0;
        return RideProjection.gps(enabled, "fresh".equals(state) && !valid ? "stale" : state,
            "fresh".equals(state) && !valid ? "stale_fix" : reason,
            valid ? speed : null, valid ? sampledAt : null, sequence);
    }
    private void reject(String why) {
        rejected.put(why, Math.min(Long.MAX_VALUE - 1, rejected.getOrDefault(why, 0L)) + 1);
        diagnostics(false);
    }
    private void diagnostics(boolean changed) {
        long now = SystemClock.elapsedRealtime();
        if (!changed && now - lastDiagnostic < 30_000L) return;
        lastDiagnostic = now;
        JSONObject counts = new JSONObject();
        try { for (java.util.Map.Entry<String, Long> entry : rejected.entrySet()) counts.put(entry.getKey(), entry.getValue()); }
        catch (Exception ignored) { }
        try { listener.diagnostics(RideProjection.json("state", state, "reason", reason, "received", received,
            "accepted", sequence, "rejected", counts)); } catch (RuntimeException ignored) { }
    }
    private void publish() {
        JSONObject value;
        synchronized (lock) { value = value(); cached = value.toString(); }
        try { listener.changed(value); } catch (RuntimeException ignored) { }
        String currentState = value.optString("state") + ":" + value.optString("reason");
        if (!currentState.equals(diagnosticState)) { diagnosticState = currentState; diagnostics(true); }
        else diagnostics(false);
    }
    JSONObject snapshot() { synchronized (lock) { return value(); } }
    JSONObject snapshotAfter(long earliestNanos) {
        synchronized (lock) {
            JSONObject value = value();
            if ("fresh".equals(value.optString("state")) && fixNanos < earliestNanos)
                return RideProjection.gps(enabled, enabled ? "waiting" : "disabled", "connect_first", null, null, sequence);
            return value;
        }
    }

    /** 先作废回调，再在锁外立即摘监听；不等 actor 排队，也不保留旧 fix。 */
    void disableImmediately() {
        synchronized (sampleLock) { enabled = false; generation.incrementAndGet(); }
        detach();
        synchronized (lock) {
            clearFix(); state = "disabled"; reason = ""; permissionBlocked = false;
            cached = RideProjection.gps(false, "disabled", "", null, null, sequence).toString();
        }
    }
    private void clearFix() { speed = Double.NaN; at = 0; fixNanos = 0; gpsNanos = 0; }
    private void detach() {
        nextGeneration();
        List<Registration> old;
        synchronized (lock) { old = new ArrayList<>(registrations); registrations.clear(); }
        remove(old);
    }
    private static void remove(List<Registration> old) {
        for (Registration registration : old) {
            try { registration.manager.removeUpdates(registration.listener); } catch (RuntimeException ignored) { }
        }
    }
    @Override public void close() {
        synchronized (sampleLock) { closed = true; }
        disableImmediately();
    }
}
