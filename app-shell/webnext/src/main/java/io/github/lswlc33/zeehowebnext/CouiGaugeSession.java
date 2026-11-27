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
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (!current()) { stale(); return; }
            InductiveKeyManager held = manager;
            if (held == null) return;
            held.checkSession();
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
        if (!current()) { stale(); return; }
        try {
            InductiveKeyManager next = new InductiveKeyManager(app, frame, actor, this::changed);
            manager = next;
            next.configureUserEntry(true, null);
            // close 可能与构造交错；后台撤权后绝不重新开闸或发送 refresh。
            if (!current()) { next.setForeground(false); stale(); return; }
            next.refresh(); actor.postDelayed(watch, 1000);
        } catch (RuntimeException unavailable) { failed("initialization_failed"); }
    }

    private void changed(JSONObject value) {
        if (!current()) { stale(); return; }
        if (!value.optBoolean("busy") && value.optString("state").equals("ready")) {
            InductiveKeyManager held = manager;
            if (held == null) return;
            if (chain.equals("refresh")) {
                if (!value.optBoolean("canReadVehicle")) { failed("owner_not_verified"); return; }
                chain = "connect"; emit(value); held.connect(1); return;
            } else if (chain.equals("connect")) {
                chain = "period"; emit(value); held.startTelemetry(); return;
            } else if (chain.equals("period")) {
                chain = "dash"; emit(value); held.startDash(); return;
            } else if (chain.equals("dash")) chain = "";
        }
        emit(value);
        String state = value.optString("state");
        if (state.equals("error") || state.equals("stale_session")) close();
    }

    private void emit(JSONObject value) { if (current()) listener.accept(value); }
    private void failed(String reason) {
        if (!closed.get()) listener.accept(InductiveKeyManager.json("state", "error", "reason", reason));
        close();
    }
    private void stale() {
        if (!closed.get()) listener.accept(InductiveKeyManager.json("state", "stale_session"));
        close();
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        InductiveKeyManager held = manager;
        // 即时原子撤权先于 actor 清理，已排队的云/BLE 回调不能继续握手或订阅。
        if (held != null) held.setForeground(false);
        actor.post(() -> {
            try {
                actor.removeCallbacks(watch);
                InductiveKeyManager current = manager;
                if (current != null) { current.setForeground(false); current.close(); }
            } finally {
                manager = null;
                if (leased) { leased = false; InductiveKeyManager.releaseUserTransport(); }
                thread.quitSafely();
            }
        });
    }
}
