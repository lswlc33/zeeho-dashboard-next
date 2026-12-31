package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import org.json.JSONObject;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 一次用户点击对应一个只读前台 actor；没有登记、开关、解锁或调试发送入口。 */
final class CouiGaugeSession implements AutoCloseable {
    private final Context app;
    private final NativeStore.Session frame;
    private final BooleanSupplier identityCurrent;
    private final Consumer<JSONObject> listener;
    private final HandlerThread thread = new HandlerThread("coui-gauge");
    private final Handler actor;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile InductiveKeyManager manager;
    private boolean leased;
    private String chain = "refresh";
    private int managerGeneration, retryAttempts;
    private boolean periodUnavailable;
    private static final long STABLE_CONNECTION_MS = 30_000L;
    private final Runnable retry = this::openManager;
    private final Runnable stable = () -> {
        if (!current() || manager == null || !chain.isEmpty()) return;
        manager.gaugeSessionEvent("stable", "connected", retryAttempts, STABLE_CONNECTION_MS);
        retryAttempts = 0;
    };
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (!current()) { stale(); return; }
            InductiveKeyManager held = manager;
            if (held != null) {
                held.checkSession();
                // checkSession 可能同步关闭或替换 manager，不能给退役连接续权。
                if (current() && manager == held) held.renewReadOnly();
            }
            if (!closed.get()) actor.postDelayed(this, 1000);
        }
    };

    CouiGaugeSession(Context context, NativeStore.Session captured, BooleanSupplier guard, Consumer<JSONObject> changed) {
        app = context.getApplicationContext(); frame = captured; identityCurrent = guard; listener = changed;
        thread.start(); actor = new Handler(thread.getLooper());
    }

    void start() { if (started.compareAndSet(false, true) && !closed.get()) actor.post(this::initialize); }

    private boolean current() {
        try { return !closed.get() && frame != null && identityCurrent.getAsBoolean() && NativeStore.receiptState(frame) == 1; }
        catch (RuntimeException unavailable) { return false; }
    }

    private void initialize() {
        if (!current() || !NativeStore.sameVehicle(app, frame) || !current()) { stale(); return; }
        if (!InductiveKeyManager.reserveUserTransport()) { failed("transport_busy"); return; }
        leased = true;
        openManager();
        if (!closed.get()) actor.postDelayed(watch, 1000);
    }

    private void openManager() {
        if (!current() || !NativeStore.sameVehicle(app, frame) || !current()) { stale(); return; }
        chain = "refresh";
        int generation = ++managerGeneration;
        try {
            InductiveKeyManager next = new InductiveKeyManager(app, frame, actor,
                value -> changed(generation, value));
            manager = next;
            next.configureUserEntry(true, null);
            // close 可能与构造交错；后台撤权后绝不重新开闸或发送 refresh。
            if (!current()) { next.setForeground(false); stale(); return; }
            next.refresh();
        } catch (RuntimeException unavailable) { failed("initialization_failed"); }
    }

    private void changed(int generation, JSONObject value) {
        if (generation != managerGeneration || manager == null || closed.get()) return;
        if (!current()) { stale(); return; }
        String state = value.optString("state"), reason = value.optString("reason");
        boolean periodFailed = chain.equals("period") && state.equals("error")
            && (reason.equals("response_timeout") || reason.equals("write_failed")
                || reason.equals("write_timeout") || reason.equals("subscription_ack_invalid")
                || reason.equals("response_invalid"));
        if (periodFailed) periodUnavailable = true;
        // 授权复查、材料变化这类失败可以靠重连（refresh 会重新取车辆材料）自行收敛；
        // 真正需要用户处理的 cloud_auth_expired / permission 类失败不在此列，仍按终态处理。
        boolean revalidating = state.equals("error")
            && (reason.equals("refresh_required") || reason.equals("renew_material_changed")
                || reason.equals("connect_first") || reason.equals("operation_not_ready"));
        boolean transientFailure = state.equals("disconnected") || state.equals("error")
            && (reason.equals("gatt_error") || reason.equals("connect_timeout") || reason.equals("connect_failed")
                || reason.equals("write_failed") || reason.equals("write_timeout") || reason.equals("response_timeout"));
        // 身份或回执确实变了时上面的 current() 已经拦下；到这里还能报 stale_session 的，都是链路自身的
        // 维护性复查抖动（管理器把瞬时失权上报成 stale_session），按有界重连处理而不是永久停机。
        boolean recoverable = state.equals("stale_session");
        if (periodFailed || transientFailure || revalidating || recoverable) {
            if (retryAttempts < 3) { reconnect(reason); return; }
        }
        if (!value.optBoolean("busy") && value.optString("state").equals("ready")) {
            InductiveKeyManager held = manager;
            if (held == null) return;
            if (chain.equals("refresh")) {
                if (!value.optBoolean("canReadVehicle")) { failed("owner_not_verified"); return; }
                chain = "connect"; emit(value); held.connect(1); return;
            } else if (chain.equals("connect")) {
                chain = "dash"; emit(value); held.startDash(); return;
            } else if (chain.equals("dash")) {
                if (!periodUnavailable) {
                    chain = "period"; emit(value); held.startTelemetry(); return;
                }
                connected();
            } else if (chain.equals("period")) { connected(); }
        }
        emit(value);
        if (state.equals("error") || state.equals("stale_session") || state.equals("disconnected")) close("terminal_state");
    }

    /** 订阅回执不能证明链路稳定；短时间反复掉线仍共用同一轮重试预算。 */
    private void connected() {
        chain = "";
        actor.removeCallbacks(stable);
        if (retryAttempts > 0) actor.postDelayed(stable, STABLE_CONNECTION_MS);
    }

    /** 只恢复用户已发起的前台只读会话；每次重建均重新核验属主/授权，不重放车辆写操作。 */
    private void reconnect(String reason) {
        actor.removeCallbacks(stable);
        InductiveKeyManager old = manager;
        manager = null; managerGeneration++;
        if (old != null) {
            old.gaugeSessionEvent("reconnecting", reason, retryAttempts + 1, 1000L << retryAttempts);
            old.setForeground(false); old.close();
        }
        emit(InductiveKeyManager.json("state", "reconnecting", "busy", true, "reason", reason));
        actor.postDelayed(retry, 1000L << retryAttempts++);
    }

    private void emit(JSONObject value) {
        if (!current()) return;
        try { value.put("periodUnavailable", periodUnavailable); } catch (Exception ignored) { }
        listener.accept(value);
    }
    private void failed(String reason) {
        if (!closed.get()) listener.accept(InductiveKeyManager.json("state", "error", "reason", reason));
        close("terminal_state");
    }
    private void stale() {
        if (!closed.get()) listener.accept(InductiveKeyManager.json("state", "stale_session"));
        close("identity_changed");
    }

    @Override public void close() { close("session_closed"); }

    void close(String reason) {
        if (!closed.compareAndSet(false, true)) return;
        InductiveKeyManager held = manager;
        // 即时原子撤权先于 actor 清理，已排队的云/BLE 回调不能继续握手或订阅。
        if (held != null) held.setForeground(false);
        actor.post(() -> {
            try {
                actor.removeCallbacks(watch);
                actor.removeCallbacks(retry);
                actor.removeCallbacks(stable);
                InductiveKeyManager current = manager;
                if (current != null) {
                    current.gaugeSessionEvent("close", reason, retryAttempts, 0);
                    current.setForeground(false); current.close();
                }
            } finally {
                manager = null;
                if (leased) { leased = false; InductiveKeyManager.releaseUserTransport(); }
                thread.quitSafely();
            }
        });
    }
}
