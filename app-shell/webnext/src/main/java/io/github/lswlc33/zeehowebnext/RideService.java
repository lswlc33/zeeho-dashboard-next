package io.github.lswlc33.zeehowebnext;

import android.app.Notification;
import android.app.Service;
import android.Manifest;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** 用户显式开始的只读录制。一个 service 持有 BLE/GPS，网页最小化不撤权，不自动恢复/开机启动。 */
public final class RideService extends Service {
    public static final String ACTION_STOP = "io.github.lswlc33.zeehowebnext.RIDE_STOP";
    public static final String EXTRA_RECORDING_ID = "ride_id";
    private static final String ACTION_BEGIN = "io.github.lswlc33.zeehowebnext.RIDE_BEGIN", EXTRA_TICKET = "ride_ticket";
    private static final Object COORDINATION = new Object();
    private static volatile Run active;
    private static final ArrayDeque<Run> FINALS = new ArrayDeque<>();
    private static final long FINAL_TTL_MS = 30 * 60_000L, START_TIMEOUT_MS = 15_000L;
    private final Handler main = new Handler(android.os.Looper.getMainLooper());
    private volatile Run run;
    private HandlerThread thread;
    private Handler actor;
    private volatile InductiveKeyManager manager;
    private volatile RideGps gps;
    private volatile RideStore store;
    private volatile boolean notificationActive, destroyed, locationForeground;
    private JSONObject raw = new JSONObject(), gpsValue = RideProjection.gps(false, "disabled", "", null, null, 0);
    private String chain = "", reason = "", recordState = "waiting", state = "waiting";
    private long lastBleElapsed, finalElapsed, lastNotification;
    // sample/gap 的单调时间轴保留暂停；duration 只累加有本轮有效 BLE 的录制区间。
    private long recordStartElapsed, recordingSince, recordedDuration, gpsAfterNanos;
    private volatile InductiveKeyManager.ReadLink recordingLink, displayLink;
    private volatile long displayBleElapsed, displayAfterNanos;
    private boolean everSampled, materialRetry, resourcesEnded;

    private static final class Run {
        final Context app;
        final NativeStore.Session captured;
        final String ticket = UUID.randomUUID().toString(), recordingId = UUID.randomUUID().toString();
        final long startedAt = System.currentTimeMillis(), startedElapsed = SystemClock.elapsedRealtime();
        final AtomicBoolean lease = new AtomicBoolean(true), ending = new AtomicBoolean();
        final Object gpsSampleLock = new Object();
        volatile boolean gpsWanted, gpsOver50, gpsAuthorizedAtBegin, started, closed, revoked;
        volatile long gpsAction;
        volatile RideService service;
        volatile String snapshot;
        volatile long endedElapsed;
        Run(Context c, NativeStore.Session captured, boolean gpsEnabled) {
            app = c.getApplicationContext(); this.captured = captured; gpsWanted = gpsEnabled;
            gpsAuthorizedAtBegin = gpsEnabled && RideGps.permission(app);
            JSONObject gps = RideProjection.gps(gpsEnabled, gpsEnabled ? RideGps.permission(app) ? "waiting" : "permission_required" : "disabled",
                gpsEnabled && !RideGps.permission(app) ? "permission_required" : "", null, null, 0);
            snapshot = RideProjection.build(ticket, recordingId, "waiting", "waiting", "",
                RideProjection.json("busy", true, "state", "initializing"), gps, false, 0, 0,
                blePermission(app), false, null).toString();
        }
        void release() { if (lease.compareAndSet(true, false)) InductiveKeyManager.releaseUserTransport(); }
    }

    /** 仅内存，pending/starting/ending 都占用租约，避免旧前台 GPS 或 pair2 抢开另一条链路。 */
    static boolean isActive(Context c) {
        Run held = active; return held != null && held.app == c.getApplicationContext();
    }

    static String begin(Context c, NativeStore.Session captured, boolean gpsEnabled) {
        Context app = c.getApplicationContext();
        if (!AppState.foreground) return RideProjection.failure("foreground_required");
        if (!scopeValid(captured)) return RideProjection.failure("stale_session");
        if (!blePermission(app)) return RideProjection.failure("permission_required");
        Run selected;
        synchronized (COORDINATION) {
            pruneFinals();
            Run held = active;
            if (held != null && !held.closed) {
                if (held.app != app || !sameScope(held.captured, captured)) return RideProjection.failure("transport_busy");
                if (held.revoked || held.ending.get()) return RideProjection.failure("busy");
                return checkedSnapshot(held, captured);
            }
            if (InductiveKeyManager.transportBusy() || !InductiveKeyManager.reserveUserTransport())
                return RideProjection.failure("transport_busy");
            selected = new Run(app, captured, gpsEnabled);
            if (!scopeValid(captured) || !AppState.foreground || !blePermission(app)) {
                selected.release(); return RideProjection.failure("stale_session");
            }
            active = selected;
        }
        // Intent 只携带一次性 UUID；账号/token/车主材料永远只在原生内存。
        try {
            app.startForegroundService(new Intent(app, RideService.class).setAction(ACTION_BEGIN).putExtra(EXTRA_TICKET, selected.ticket));
        } catch (RuntimeException denied) { finishPending(selected, "service_start_failed"); }
        new Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (active == selected && !selected.started && !selected.closed) finishPending(selected, "service_start_timeout");
        }, START_TIMEOUT_MS);
        return checkedSnapshot(selected, captured);
    }

    static String poll(Context c, NativeStore.Session captured, String ticket) {
        if (!scopeValid(captured)) return RideProjection.failure("stale_session");
        String wanted = ticket == null ? "" : ticket;
        Context app = c.getApplicationContext();
        RideStore.ensureRecords(app, captured);
        Run held = active;
        if (held != null && held.app == app && sameScope(held.captured, captured)
                && (wanted.isEmpty() || held.ticket.equals(wanted))) return checkedSnapshot(held, captured);
        if (!wanted.isEmpty()) {
            synchronized (COORDINATION) {
                pruneFinals();
                for (Run ended : FINALS) if (ended.app == app && ended.ticket.equals(wanted) && sameScope(ended.captured, captured))
                    return checkedSnapshot(ended, captured);
            }
            return RideProjection.failure("stale_ticket");
        }
        JSONObject idle = RideProjection.idle(RideStore.recordsSnapshot(app, captured));
        return scopeValid(captured) ? idle.toString() : RideProjection.failure("stale_session");
    }

    static String action(Context c, NativeStore.Session captured, String ticket, String action) {
        String wanted = ticket == null ? "" : ticket;
        if (!scopeValid(captured)) return RideProjection.accepted(wanted, false, "stale_session", false);
        if (!"retry".equals(action) && !"gps_on".equals(action) && !"gps_off".equals(action)
            && !"gps_auto_on".equals(action) && !"gps_auto_off".equals(action)
            && !"records".equals(action) && !"stop".equals(action))
            return RideProjection.accepted(wanted, false, "invalid_action", false);
        Run held = active;
        if ("records".equals(action) && wanted.isEmpty()) {
            RideStore.requestRecords(c, captured); return RideProjection.accepted("", true, "", false);
        }
        if (held == null || held.app != c.getApplicationContext() || !held.ticket.equals(wanted) || !sameScope(held.captured, captured)) {
            if ("stop".equals(action)) {
                synchronized (COORDINATION) {
                    for (Run ended : FINALS) if (ended.ticket.equals(wanted) && ended.app == c.getApplicationContext()
                            && sameScope(ended.captured, captured)) return RideProjection.accepted(wanted, true, "", false);
                }
            }
            return RideProjection.accepted(wanted, false, "stale_ticket", false);
        }
        if ("stop".equals(action)) { requestEnd(held, "completed", "user_stop"); return RideProjection.accepted(wanted, true, "", false); }
        if (held.revoked || held.closed || held.ending.get()) return RideProjection.accepted(wanted, false, "ending", true);
        if ("records".equals(action)) { RideStore.requestRecords(c, captured); return RideProjection.accepted(wanted, true, "", false); }
        if (("gps_on".equals(action) || "gps_off".equals(action) || "gps_auto_on".equals(action) || "gps_auto_off".equals(action))
                && !AppState.foreground) return RideProjection.accepted(wanted, false, "foreground_required", false);
        RideService service = held.service;
        if (service == null || service.actor == null) return RideProjection.accepted(wanted, false, "busy", true);
        if (!scopeValid(captured) || active != held) return RideProjection.accepted(wanted, false, "stale_session", false);
        if (held.service != null && (held.service.destroyed || held.closed)) return RideProjection.accepted(wanted, false, "ending", true);
        long gpsAction = held.gpsAction;
        if ("gps_on".equals(action) || "gps_off".equals(action)) {
            synchronized (held.gpsSampleLock) {
                gpsAction = ++held.gpsAction;
                held.gpsWanted = "gps_on".equals(action);
                if (!held.gpsWanted) held.gpsOver50 = false;
            }
        }
        if ("gps_off".equals(action) && service.gps != null) service.gps.disableImmediately();
        final long acceptedGpsAction = gpsAction;
        final boolean locationAuthorized = RideGps.permission(c);
        boolean accepted = service.actor.post(() -> service.execute(held, action, acceptedGpsAction, locationAuthorized));
        return RideProjection.accepted(wanted, accepted, accepted ? "" : "ending", accepted);
    }

    static void identityChanged(Context c) {
        Run held = active;
        if (held == null || held.app != c.getApplicationContext()) return;
        if (!scopeValid(held.captured)) { requestEnd(held, "interrupted", "stale_session"); return; }
        RideService service = held.service;
        if (service != null && service.actor != null) service.actor.post(() -> {
            if (active != held || held.revoked) return;
            if (!NativeStore.sameVehicle(held.app, held.captured)) requestEnd(held, "interrupted", "stale_session");
        });
    }
    private static boolean scopeValid(NativeStore.Session captured) {
        return captured != null && captured.vehicleReady() && NativeStore.receiptState(captured) == 1;
    }
    private static boolean sameScope(NativeStore.Session a, NativeStore.Session b) {
        return a != null && b != null && a.epoch == b.epoch && a.vehicleEpoch == b.vehicleEpoch
            && a.accountId.equals(b.accountId) && a.token.equals(b.token) && a.uid.equals(b.uid)
            && a.vin.equals(b.vin) && a.vehicleAccountId.equals(b.vehicleAccountId)
            && a.vehicleToken.equals(b.vehicleToken) && a.vehicleUid.equals(b.vehicleUid);
    }
    private static String checkedSnapshot(Run held, NativeStore.Session captured) {
        if (!sameScope(held.captured, captured) || !scopeValid(captured)) return RideProjection.failure("stale_session");
        String immutable = held.snapshot;
        try {
            JSONObject out = new JSONObject(immutable), records = RideStore.recordsSnapshot(held.app, captured);
            out.put("records", records.optJSONArray("records")).put("recordsReady", records.optBoolean("recordsReady"))
                .put("recordsError", records.optString("recordsError", ""));
            RideService service = held.service;
            out.put("gps", service == null ? RideProjection.currentGps(out.optJSONObject("gps")) : service.projectedGps());
            if (!scopeValid(captured)) return RideProjection.failure("stale_session");
            return out.toString();
        } catch (Exception ignored) { return RideProjection.failure("snapshot_failed"); }
    }
    private static void pruneFinals() {
        long now = SystemClock.elapsedRealtime();
        FINALS.removeIf(value -> now - value.endedElapsed > FINAL_TTL_MS);
        while (FINALS.size() > 4) FINALS.removeFirst();
    }
    private static void finishPending(Run held, String why) {
        synchronized (COORDINATION) {
            if (held.started || held.closed) return;
            held.revoked = true; held.ending.set(true); held.closed = true; held.endedElapsed = SystemClock.elapsedRealtime();
            held.snapshot = RideProjection.build(held.ticket, held.recordingId, "error", "error", why,
                null, null, false, 0, 0, blePermission(held.app), false, null).toString();
            if (active == held) active = null;
            FINALS.addLast(held); pruneFinals();
        }
        held.release();
    }
    private static void requestEnd(Run held, String endState, String why) {
        if (held == null) return;
        final RideService service;
        synchronized (COORDINATION) {
            if (held.closed || !held.ending.compareAndSet(false, true)) return;
            held.revoked = true; service = held.service;
            // 与 onStartCommand 的 claim 共锁：不能在 started=true、service 尚未可见的缝隙遗失 stop。
            if (service == null || service.actor == null) { finishPending(held, why); return; }
        }
        service.clearNotification();
        InductiveKeyManager manager = service.manager;
        if (manager != null) manager.setForeground(false);
        RideGps gps = service.gps;
        if (gps != null) gps.disableImmediately();
        held.gpsOver50 = false;
        service.actor.post(() -> service.end(endState, why));
    }

    @Override public void onCreate() {
        super.onCreate();
        thread = new HandlerThread("ride-service"); thread.start(); actor = new Handler(thread.getLooper());
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) { if (run == null) stopSelfResult(startId); return START_NOT_STICKY; }
        if (ACTION_STOP.equals(intent.getAction())) {
            Run held = active; String id = intent.getStringExtra(EXTRA_RECORDING_ID);
            if (held != null && held.service == this && held.recordingId.equals(id)) requestEnd(held, "completed", "notification_stop");
            else if (run == null) { Notify.cancelRideFor(this, id); stopSelfResult(startId); }
            return START_NOT_STICKY;
        }
        String ticket = intent.getStringExtra(EXTRA_TICKET);
        Run selected = active;
        if (!ACTION_BEGIN.equals(intent.getAction()) || selected == null || !selected.ticket.equals(ticket)
            || selected.closed || selected.revoked || !scopeValid(selected.captured)) {
            if (run == null) stopSelfResult(startId); return START_NOT_STICKY;
        }
        synchronized (COORDINATION) {
            if (active != selected || selected.closed || selected.revoked || !scopeValid(selected.captured)
                || (run != null && run != selected) || destroyed) return START_NOT_STICKY;
            if (selected.started) return START_NOT_STICKY;
            selected.started = true; selected.service = this; run = selected;
        }
        Notification notification = null;
        try {
            if (!blePermission(this)) throw new SecurityException();
            notification = Notify.rideNotification(this, new JSONObject(selected.snapshot), selected.recordingId);
            if (Build.VERSION.SDK_INT >= 29) startForeground(Notify.ID_RIDE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else startForeground(Notify.ID_RIDE, notification);
            notificationActive = true;
            Notify.foregroundResult(this, null, Notify.ID_RIDE, notification, true, "");
        } catch (Exception unavailable) {
            Notify.foregroundResult(this, null, Notify.ID_RIDE, notification, false, unavailable.getClass().getSimpleName());
            requestEnd(selected, "error", "notification_start_failed"); return START_NOT_STICKY;
        }
        actor.post(this::initialize);
        return START_NOT_STICKY;
    }
    private boolean owned() {
        Run held = run;
        return held != null && active == held && held.service == this && !destroyed && notificationActive
            && !held.revoked && !held.closed && !held.ending.get() && scopeValid(held.captured);
    }
    private void initialize() {
        Run held = run;
        if (!owned() || !NativeStore.sameVehicle(this, held.captured)) { requestEnd(held, "interrupted", "stale_session"); return; }
        gps = new RideGps(this, actor, () -> owned() && held.gpsWanted && locationForeground, new RideGps.Listener() {
            @Override public void changed(JSONObject value) { gpsValue = value; project(); }
            @Override public void sample(double speedKph, long at, long elapsedNanos, long sequence, long registrationGeneration) {
                recordGps(held, speedKph, at, elapsedNanos, registrationGeneration);
            }
            @Override public void diagnostics(JSONObject value) {
                AppLog.event(RideService.this, "telemetry", "GPS", "sampling", "info", value.toString());
            }
        }, held.gpsSampleLock);
        manager = new InductiveKeyManager(this, held.captured, actor, this::changed);
        manager.configureUserEntry(true, null); manager.configureServiceReadOnly(this::owned);
        manager.configureReadLink(held.gpsSampleLock, link -> {
            // 生命周期撤权可能来自主线程；先变代，actor 再落 gap/投影，绝不在受理锁内 IO。
            if (android.os.Looper.myLooper() == actor.getLooper()) linkChanged(link);
            else actor.post(() -> linkChanged(link));
        });
        manager.setReadSampleListener(this::recordBle);
        if (!owned()) { requestEnd(held, "interrupted", "stale_session"); return; }
        if (held.gpsWanted) {
            if (held.gpsAuthorizedAtBegin) enableGps();
            else { gpsValue = RideProjection.gps(true, "permission_required", "permission_required", null, null, 0); project(); }
        }
        chain = "refresh"; manager.refresh();
        actor.postDelayed(watch, 1000L); project();
    }
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (!owned()) { if (run != null && !run.ending.get()) requestEnd(run, "interrupted", "stale_session"); return; }
            if (!NativeStore.sameVehicle(RideService.this, run.captured)) { requestEnd(run, "interrupted", "stale_session"); return; }
            if (NativeStore.vehicleAuthFailed(RideService.this, run.captured)) { requestEnd(run, "error", "cloud_auth_expired"); return; }
            if (!blePermission(RideService.this)) { requestEnd(run, "error", "permission_required"); return; }
            if (!RideGps.permission(RideService.this) && locationForeground) {
                if (gps != null) gps.disableImmediately();
                foregroundTypes(false); gpsValue = RideProjection.gps(run.gpsWanted, "permission_required", "permission_required", null, null, 0);
            }
            if (gps != null) gps.tick();
            if (manager != null) { manager.checkSession(); if (owned()) manager.renewReadOnly(); }
            if (!owned()) return;
            if (everSampled && store != null && !store.failed()
                && SystemClock.elapsedRealtime() - lastBleElapsed >= 10_000L && !"gap".equals(recordState)) {
                pauseRecording("sample_gap", lastBleElapsed + 10_000L);
            }
            project(); actor.postDelayed(this, 1000L);
        }
    };
    private void changed(JSONObject value) {
        if (!owned()) return;
        raw = RideProjection.copy(value);
        if (!value.optBoolean("busy") && "ready".equals(value.optString("state"))) {
            if ("refresh".equals(chain)) {
                if (!value.optBoolean("canReadVehicle")) { reason = "refresh_required"; chain = ""; }
                else if (!bluetoothEnabled(this)) { reason = "bluetooth_disabled"; chain = ""; }
                else { chain = "connect"; manager.connect(1); project(); return; }
            } else if ("connect".equals(chain)) { chain = "period"; manager.startTelemetry(); project(); return; }
            else if ("period".equals(chain)) { chain = "dash"; manager.startDash(); project(); return; }
            else if ("dash".equals(chain)) { chain = ""; materialRetry = false; }
        } else if (!value.optBoolean("busy") && ("error".equals(value.optString("state")) || "stale_session".equals(value.optString("state")))) {
            String why = RideProjection.code(value.optString("reason", "operation_failed"));
            chain = ""; reason = why;
            if ("auth_rejected".equals(why) || why.startsWith("ble_auth_rejected_") || NativeStore.vehicleAuthFailed(this, run.captured)
                || "stale_session".equals(value.optString("state"))) {
                boolean authFailed = "auth_rejected".equals(why) || why.startsWith("ble_auth_rejected_") || NativeStore.vehicleAuthFailed(this, run.captured);
                requestEnd(run, authFailed ? "error" : "interrupted", why); return;
            }
            if ("renew_material_changed".equals(why) && !materialRetry) {
                materialRetry = true; markGap(why); chain = "refresh"; manager.refresh(); project(); return;
            }
            markGap(why);
        }
        project();
    }
    private void linkChanged(InductiveKeyManager.ReadLink link) {
        if (run == null || run.closed || manager == null) return;
        if (recordingLink != null && recordingLink != link) pauseRecording("connect_first", link.at);
        if (displayLink != null && displayLink != link) { displayLink = null; displayBleElapsed = 0; }
        project();
    }
    private boolean recordingCurrent(InductiveKeyManager source, InductiveKeyManager.ReadLink link, long sampleNanos) {
        long now = SystemClock.elapsedRealtime(), age = now - lastBleElapsed;
        return source != null && source == manager && link != null && link == recordingLink
            && source.readLinkCurrent(link) && recordingSince > 0
            && age >= 0 && age < 10_000L && sampleNanos >= gpsAfterNanos
            && sampleNanos <= SystemClock.elapsedRealtimeNanos();
    }
    private void recordGps(Run held, double speedKph, long at, long elapsedNanos, long registrationGeneration) {
        RideStore writer = store; RideGps registration = gps; InductiveKeyManager source = manager;
        InductiveKeyManager.ReadLink link = recordingLink;
        if (!owned() || run != held || writer == null || registration == null
            || !recordingCurrent(source, link, elapsedNanos)) { gpsAdmissionRejected("connect_first"); return; }
        RideStore.PreparedSample prepared = RideStore.prepareSample(RideProjection.json("speedKph", speedKph),
            RideProjection.json("speedKph", at), "gps", Math.max(0, elapsedNanos / 1_000_000L - recordStartElapsed));
        // 共享 gpsSampleLock 同时保护注册代次和实时链路代次；这里只受理字符串，无 IO/通知/投影。
        boolean accepted = registration.admitSample(registrationGeneration,
            () -> source.admitReadLink(link, () -> run == held && held.gpsWanted && owned() && writer == store
                && recordingCurrent(source, link, elapsedNanos) && writer.admitPrepared(prepared)));
        if (writer.failed()) { pauseRecording(writer.failure(), SystemClock.elapsedRealtime()); recordState = "save_failed"; }
        if (!accepted) gpsAdmissionRejected(writer.failure());
        // GPS 只能补速度样本，不能独自开始/恢复 BLE 的 recording 状态或续 BLE 新鲜度。
        project();
    }
    private void recordBle(JSONObject values, JSONObject times, String origin) {
        Run held = run; InductiveKeyManager source = manager;
        if (!owned() || source == null || (!"ble_period".equals(origin) && !"ble_dash".equals(origin))) return;
        InductiveKeyManager.ReadLink link = source.readLink();
        if (!source.readLinkCurrent(link)) return;
        long now = SystemClock.elapsedRealtime();
        RideStore.PreparedSample prepared = RideStore.prepareSample(values, times, origin,
            store == null ? 0 : Math.max(0, now - recordStartElapsed));
        if (prepared == null) return; // 无有效白名单数值，不能开文件或启动计时。
        // 实时显示只认本连接有效帧，不依赖异步保存能否受理；共享锁内只搬内存字段。
        if (!source.admitReadLink(link, () -> {
            if (!owned()) return false;
            if (displayLink != link) displayAfterNanos = link.atNanos;
            displayBleElapsed = now; displayLink = link;
            return true;
        })) return;
        if (recordingLink != null && (recordingLink != link || now - lastBleElapsed >= 10_000L))
            pauseRecording("sample_gap", Math.min(now, lastBleElapsed + 10_000L));
        boolean first = store == null;
        if (first) {
            if (!owned() || source.readLink() != link) return;
            recordStartElapsed = now;
            // 先准备纯内存 writer；首包与撤权在同一小锁内竞争，不能提前排 open。
            store = RideStore.prepareBegin(this, held.captured, held.recordingId, System.currentTimeMillis(), now,
                () -> actor.post(this::storeChanged));
        }
        RideStore writer = store;
        boolean accepted = source.admitReadLink(link, () -> owned() && writer == store
            && (first ? writer.admitFirst(prepared) : writer.admitPrepared(prepared)));
        if (first) {
            if (accepted) writer.openAcceptedFirst(); // 实际 IO 入队在共享锁外，成功受理即保留此首包。
            else if (writer == store) { store = null; recordStartElapsed = 0; }
        }
        if (accepted) {
            if (recordingSince == 0) { recordingSince = now; gpsAfterNanos = link.atNanos; }
            recordingLink = link; lastBleElapsed = now; everSampled = true;
            recordState = "recording"; reason = "";
        } else if (writer.failed()) {
            pauseRecording(writer.failure(), now); recordState = "save_failed"; reason = writer.failure();
        }
        project();
    }
    private void storeChanged() {
        if (store == null) return;
        if (store.failed()) { recordState = "save_failed"; reason = store.failure(); }
        if (run != null && run.ending.get() && store.finished()) completeEnd();
        else project();
    }
    private void markGap(String why) { pauseRecording(why, SystemClock.elapsedRealtime()); }
    private void pauseRecording(String why, long at) {
        if (recordingSince > 0) {
            recordedDuration += Math.max(0, Math.min(at, lastBleElapsed + 10_000L) - recordingSince);
            recordingSince = 0;
            if (store != null && !store.failed()) store.gap(Math.max(0, at - recordStartElapsed), why);
        }
        recordingLink = null; reason = RideProjection.code(why);
        if (store == null || !store.failed()) recordState = everSampled ? "gap" : "waiting";
    }
    private void execute(Run expected, String action, long gpsAction, boolean locationAuthorized) {
        if (run != expected || !owned() || !NativeStore.sameVehicle(this, expected.captured)) return;
        if ("retry".equals(action)) {
            if (manager != null && !raw.optBoolean("busy")) {
                markGap("connect_first"); reason = ""; chain = "refresh"; manager.refresh();
            }
        } else if ("gps_on".equals(action)) {
            if (expected.gpsAction != gpsAction || !expected.gpsWanted) return;
            if (locationAuthorized && RideGps.permission(this)) enableGps();
            else { gpsValue = RideProjection.gps(true, "permission_required", "permission_required", null, null, 0); project(); }
        } else if ("gps_off".equals(action)) {
            if (expected.gpsAction != gpsAction || expected.gpsWanted) return;
            expected.gpsOver50 = false;
            if (gps != null) { gps.setEnabled(false); gpsValue = gps.snapshot(); }
            foregroundTypes(false); project();
        } else if ("gps_auto_on".equals(action)) { expected.gpsOver50 = true; project(); }
        else if ("gps_auto_off".equals(action)) { expected.gpsOver50 = false; project(); }
    }
    private void enableGps() {
        if (!owned() || gps == null) return;
        if (!RideGps.permission(this)) {
            gps.disableImmediately(); gpsValue = RideProjection.gps(true, "permission_required", "permission_required", null, null, 0);
            foregroundTypes(false); project(); return;
        }
        // Location 类型先由合法前台通知承载，再登记监听；缺权/失败不留后台偷偷采集。
        if (!foregroundTypes(true)) {
            gps.disableImmediately(); gpsValue = RideProjection.gps(true, "error", "location_foreground_failed", null, null, 0); project(); return;
        }
        if (owned()) gps.setEnabled(true);
    }
    private boolean foregroundTypes(boolean location) {
        if (!owned() || !blePermission(this) || (location && !RideGps.permission(this))) return false;
        Notification notification = null;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
                if (location) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
                notification = Notify.rideNotification(this, new JSONObject(run.snapshot), run.recordingId);
                startForeground(Notify.ID_RIDE, notification, types);
                Notify.foregroundResult(this, null, Notify.ID_RIDE, notification, true, "");
            }
            locationForeground = location;
            return true;
        } catch (Exception failed) {
            Notify.foregroundResult(this, null, Notify.ID_RIDE, notification, false, failed.getClass().getSimpleName());
            if (location) locationForeground = false;
            return false;
        }
    }
    private long elapsed() {
        return store == null ? 0 : recordedDuration + (recordingSince == 0 ? 0
            : Math.max(0, Math.min(SystemClock.elapsedRealtime(), lastBleElapsed + 10_000L) - recordingSince));
    }
    private long timeline() { return store == null ? 0 : Math.max(0, SystemClock.elapsedRealtime() - recordStartElapsed); }
    private JSONObject liveRaw() {
        JSONObject value = RideProjection.copy(raw);
        InductiveKeyManager source = manager;
        boolean linked = source != null && source.readLinkCurrent(source.readLink()) && owned();
        try {
            value.put("connected", linked).put("authenticated", linked);
            if (!linked) {
                value.put("telemetryRunning", false).put("dashRunning", false).put("dashConfirmed", false).put("dashSeen", false);
            }
            long age = SystemClock.elapsedRealtime() - displayBleElapsed;
            if (!linked || displayLink == null || !source.readLinkCurrent(displayLink) || age < 0 || age >= 10_000L) {
                value.put("telemetry", new JSONObject()).put("telemetryTimes", new JSONObject()).put("dashSeen", false);
            }
        } catch (Exception ignored) { }
        return value;
    }
    private long gpsRejected, lastGpsRejectedLog;
    private void gpsAdmissionRejected(String why) {
        gpsRejected++;
        long now = SystemClock.elapsedRealtime();
        if (now - lastGpsRejectedLog < 30_000L) return;
        lastGpsRejectedLog = now;
        AppLog.event(this, "telemetry", "GPS", "record_rejected", "info",
            RideProjection.json("reason", RideProjection.code(why), "count", gpsRejected).toString());
    }
    private JSONObject projectedGps() {
        Run held = run; RideGps listener = gps; InductiveKeyManager source = manager;
        if (held == null || listener == null) return RideProjection.currentGps(gpsValue);
        // 服务权限/FGS门未通过时helper尚未启用，不能用disabled掩掉用户开启意图和恢复提示。
        if (held.gpsWanted && !locationForeground) return RideProjection.currentGps(gpsValue);
        JSONObject current = listener.snapshot();
        if (!"fresh".equals(current.optString("state"))) return current;
        InductiveKeyManager.ReadLink link = displayLink;
        long now = SystemClock.elapsedRealtime(), age = now - displayBleElapsed;
        if (owned() && held.gpsWanted && source != null && link != null && source.readLinkCurrent(link)
            && age >= 0 && age < 10_000L) {
            JSONObject sampled = listener.snapshotAfter(displayAfterNanos);
            if (link == displayLink && owned() && source.readLinkCurrent(link)) return sampled;
        }
        return RideProjection.gps(held.gpsWanted, held.gpsWanted ? "waiting" : "disabled",
            held.gpsWanted ? "connect_first" : "", null, null, 0);
    }
    private void project() {
        Run held = run; if (held == null || held.closed) return;
        InductiveKeyManager source = manager;
        if (recordingLink != null && (source == null || !source.readLinkCurrent(recordingLink)))
            pauseRecording("connect_first", source == null || source.readLink().connected
                ? SystemClock.elapsedRealtime() : source.readLink().at);
        if (store != null && store.failed()) { pauseRecording(store.failure(), SystemClock.elapsedRealtime()); recordState = "save_failed"; }
        state = held.ending.get() ? "ending" : "save_failed".equals(recordState) ? "error"
            : "waiting".equals(recordState) ? "waiting" : "gap".equals(recordState) ? "gap" : "recording";
        JSONObject value = RideProjection.build(held.ticket, held.recordingId, state, recordState, reason, liveRaw(),
            projectedGps(), held.gpsOver50, store == null ? 0 : store.acceptedSamples(),
            held.ending.get() ? finalElapsed : elapsed(), blePermission(this), bluetoothEnabled(this), null);
        held.snapshot = value.toString();
        long now = SystemClock.elapsedRealtime();
        if (notificationActive && !held.revoked && now - lastNotification >= 1000L) {
            lastNotification = now;
            // false 也可能只是同内容/节流/渠道拦截，不能把可见性误当成前台服务已被撤权。
            Notify.updateRide(this, value, held.recordingId);
        }
    }
    private String requestedEndState = "interrupted";
    private void end(String finalState, String why) {
        if (run == null || run.closed || resourcesEnded) return;
        resourcesEnded = true;
        pauseRecording(why, SystemClock.elapsedRealtime());
        requestedEndState = finalState; reason = RideProjection.code(why); recordState = "ending"; finalElapsed = elapsed();
        actor.removeCallbacks(watch);
        boolean resourcesFailed = false;
        try { if (manager != null) { manager.setForeground(false); manager.close(); } }
        catch (RuntimeException unavailable) { resourcesFailed = true; }
        finally { manager = null; }
        try { if (gps != null) { gps.close(); gpsValue = gps.snapshot(); } }
        catch (RuntimeException unavailable) { resourcesFailed = true; gpsValue = RideProjection.gps(false, "disabled", "", null, null, 0); }
        run.gpsOver50 = false;
        clearNotification();
        if (resourcesFailed) { requestedEndState = "interrupted"; reason = "service_destroyed"; }
        project();
        if (store != null) {
            store.finish(requestedEndState, reason, timeline(), finalElapsed);
            if (store.finished()) completeEnd();
            else actor.postDelayed(finishWatch, 500L);
        } else completeEnd();
    }
    private final Runnable finishWatch = new Runnable() {
        @Override public void run() {
            if (run == null || run.closed) return;
            if (store == null || store.finished()) completeEnd();
            else actor.postDelayed(this, 500L);
        }
    };
    private void completeEnd() {
        Run held = run; if (held == null || held.closed) return;
        actor.removeCallbacks(finishWatch);
        recordState = store != null && store.failed() ? "save_failed" : requestedEndState;
        state = "error".equals(recordState) || "save_failed".equals(recordState) ? "error" : "stopped";
        held.snapshot = RideProjection.build(held.ticket, held.recordingId, state, recordState, reason, liveRaw(),
            projectedGps(), false, store == null ? 0 : store.acceptedSamples(), finalElapsed,
            blePermission(this), bluetoothEnabled(this), null).toString();
        held.closed = true; held.endedElapsed = SystemClock.elapsedRealtime();
        synchronized (COORDINATION) { FINALS.addLast(held); pruneFinals(); }
        main.post(() -> {
            if (destroyed) { retire(held); thread.quitSafely(); }
            else stopSelf();
        });
    }
    private static void retire(Run held) {
        synchronized (COORDINATION) {
            if (active == held) active = null;
            held.release();
        }
    }
    private void clearNotification() {
        notificationActive = false;
        Run held = run;
        if (held == null) return;
        try { Notify.cancelRideFor(this, held.recordingId); } catch (RuntimeException ignored) { }
        // stopForeground 是服务主线程操作；不等异步写盘才能撤卡。
        main.post(() -> {
            if (run != held || notificationActive) return;
            try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (RuntimeException ignored) { }
            try { Notify.cancelRideFor(this, held.recordingId); } catch (RuntimeException ignored) { }
        });
    }
    @Override public void onTaskRemoved(Intent rootIntent) {
        Run held = run;
        if (held != null && held.service == this && !held.closed) requestEnd(held, "completed", "task_removed");
        else clearNotification();
        super.onTaskRemoved(rootIntent);
    }
    @Override public void onDestroy() {
        destroyed = true;
        clearNotification();
        Run held = run;
        if (held != null && !held.closed) {
            held.revoked = true; held.ending.set(true);
            if (manager != null) manager.setForeground(false);
            try { if (gps != null) gps.close(); } catch (RuntimeException ignored) { }
            actor.post(() -> end("interrupted", "service_destroyed"));
        }
        if (held != null && held.closed) retire(held);
        if (actor != null) actor.post(() -> {
            if (manager != null) { manager.close(); manager = null; }
            // writer 的异步结束回调还要回 actor，不能在 flush 前退出 looper。
            if (held == null || held.closed) thread.quitSafely();
        });
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
    private static boolean blePermission(Context c) {
        if (Build.VERSION.SDK_INT >= 31)
            return c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
            && c.checkSelfPermission(Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED;
    }
    private static boolean bluetoothEnabled(Context c) {
        try {
            BluetoothManager manager = c.getSystemService(BluetoothManager.class);
            return manager != null && manager.getAdapter() != null && manager.getAdapter().isEnabled();
        } catch (RuntimeException denied) { return false; }
    }
}
