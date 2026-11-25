package io.github.lswlc33.zeehowebnext;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** 普通悬浮窗增强：不依赖 Activity、无障碍或特权服务，不把窗口存活当成业务执行证明。 */
final class BackgroundProtection {
    private static final String PREFS = "coui_background_protection", KEY = "overlay_enabled";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "background-protection"); thread.setDaemon(true); return thread;
    });
    private static final AtomicLong REVISION = new AtomicLong();
    private static final Object OWNER = new Object();
    private static volatile Context app;
    private static SharedPreferences options, nativePreferences;
    private static AppOpsManager appOps;
    private static BackgroundWindowLease<View> lease;
    private static volatile String state = "off", failure = "";
    private static volatile boolean attached;
    // Android 对监听器只保留弱引用；应用持有引用，配置变化后才不会静默丢失回调。
    private static final SharedPreferences.OnSharedPreferenceChangeListener OPTION_LISTENER = (p, key) -> refresh(app);
    private static final SharedPreferences.OnSharedPreferenceChangeListener NATIVE_LISTENER = (p, key) -> {
        if (key == null || key.equals("background") || key.equals("account_epoch") || key.equals("vehicle_epoch")
                || key.equals("token") || key.equals("vin") || key.startsWith("widget_") || key.equals("accounts")) refresh(app);
    };
    private static final AppOpsManager.OnOpChangedListener OP_LISTENER = (op, pkg) -> refresh(app);
    private static final Runnable RECHECK = () -> { if (app != null && enabled(app)) refresh(app); };

    static final class Snapshot {
        final boolean enabled, granted, attached;
        final String state, failure;
        Snapshot(boolean enabled, boolean granted, boolean attached, String state, String failure) {
            this.enabled = enabled; this.granted = granted; this.attached = attached; this.state = state; this.failure = failure;
        }
    }

    static void initialize(Context context) {
        if (Looper.myLooper() != Looper.getMainLooper()) { MAIN.post(() -> initialize(context)); return; }
        if (app != null) return;
        app = context.getApplicationContext();
        options = app.getSharedPreferences(PREFS, 0);
        nativePreferences = app.getSharedPreferences("webnext_native", 0);
        lease = new BackgroundWindowLease<>(new BackgroundWindowLease.Host<View>() {
            @Override public View attach() {
                View view = new View(app);
                view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override public void onViewAttachedToWindow(View v) {
                        MAIN.post(() -> { if (lease.current() == v) { attached = v.isAttachedToWindow(); state = attached ? "attached" : "attaching"; } });
                    }
                    @Override public void onViewDetachedFromWindow(View v) {
                        MAIN.post(() -> {
                            if (lease.detached(v)) {
                                attached = false; state = "detached";
                                // 非主动移除时有限重试；不在 detach 回调中递归 addView。
                                long ticket = REVISION.get();
                                MAIN.postDelayed(() -> apply(ticket, configured, 1), 400);
                            }
                        });
                    }
                });
                WindowManager.LayoutParams p = new WindowManager.LayoutParams(1, 1,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
                p.alpha = 0f;
                p.gravity = Gravity.TOP | Gravity.START;
                p.setTitle("Background protection");
                app.getSystemService(WindowManager.class).addView(view, p);
                return view;
            }
            @Override public void remove(View view) {
                try { app.getSystemService(WindowManager.class).removeViewImmediate(view); }
                catch (IllegalArgumentException alreadyRemoved) { if (view.isAttachedToWindow()) throw alreadyRemoved; }
            }
        });
        options.registerOnSharedPreferenceChangeListener(OPTION_LISTENER);
        nativePreferences.registerOnSharedPreferenceChangeListener(NATIVE_LISTENER);
        try {
            appOps = app.getSystemService(AppOpsManager.class);
            appOps.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, app.getPackageName(), OP_LISTENER);
        } catch (RuntimeException ignored) { /* 部分系统不支持监听，授权返回和有限周期核对兜底。 */ }
        if (app.getSharedPreferences("root_supervisor", 0).getBoolean("enabled", false)) RootSupervisor.initialize(app);
        refresh(app);
    }

    private static volatile boolean configured;
    static boolean enabled(Context context) { return context.getApplicationContext().getSharedPreferences(PREFS, 0).getBoolean(KEY, false); }
    static boolean configured() { return configured; }
    static void setEnabled(Context context, boolean on) {
        context.getApplicationContext().getSharedPreferences(PREFS, 0).edit().putBoolean(KEY, on).apply();
        refresh(context);
    }
    static Snapshot snapshot(Context context) {
        boolean granted = Settings.canDrawOverlays(context);
        return new Snapshot(enabled(context), granted, attached && granted, state, failure);
    }
    static void refresh(Context context) {
        if (context == null) return;
        Context application = context.getApplicationContext();
        long ticket = REVISION.incrementAndGet();
        // 关闭或撤权先清理，不等待凭据锁；配置检测继续为磁贴提供真实状态。
        if (!enabled(application) || !NativeStore.backgroundEnabled(application) || !Settings.canDrawOverlays(application)) {
            MAIN.post(() -> {
                initialize(application);
                apply(ticket, configured, 0);
            });
        }
        if (!NativeStore.backgroundEnabled(application)) {
            MAIN.post(() -> {
                initialize(application);
                apply(ticket, false, 0);
                BackgroundTileService.refresh(application);
            });
            return;
        }
        IO.execute(() -> {
            if (ticket != REVISION.get()) return;
            boolean ready = false;
            try { ready = NativeStore.backgroundEnabled(application) && NativeStore.monitorConfigured(application); }
            catch (RuntimeException ignored) { }
            final boolean valid = ready;
            MAIN.post(() -> {
                initialize(application);
                if (ticket != REVISION.get()) return;
                configured = valid;
                apply(ticket, valid, 0);
                BackgroundTileService.refresh(application);
            });
        });
    }

    private static void apply(long ticket, boolean valid, int attempt) {
        if (app == null || ticket != REVISION.get()) return;
        boolean on = enabled(app), background = NativeStore.backgroundEnabled(app), granted = Settings.canDrawOverlays(app);
        boolean wanted = on && background && valid && granted;
        MAIN.removeCallbacks(RECHECK);
        try {
            boolean wasAttached = attached;
            lease.reconcile(ticket, OWNER, wanted);
            attached = hasAttachedWindow();
            failure = "";
            if (attached != wasAttached) log(attached ? "attached" : "removed", "window_state_changed");
            state = !on ? "off" : !background ? "background_off" : !valid ? "unconfigured" : !granted ? "permission" : attached ? "attached" : "attaching";
        } catch (Exception error) {
            attached = hasAttachedWindow();
            state = "failed";
            failure = error.getClass().getSimpleName();
            log("failed", failure);
            if (attempt < 2) MAIN.postDelayed(() -> apply(ticket, valid, attempt + 1), attempt == 0 ? 400 : 1200);
        }
        // 关闭时没有循环心跳；开启后低频复核撤权/退出账号，不持 WakeLock，也不自动重启业务。
        if (on) MAIN.postDelayed(RECHECK, 30_000L);
    }

    private static boolean hasAttachedWindow() {
        for (View view : lease.windows()) if (view.isAttachedToWindow()) return true;
        return false;
    }
    static void onForeground(Context context) {
        refresh(context);
        Context application = context.getApplicationContext();
        IO.execute(() -> {
            try {
                MonitorScheduler.ensure(application);
                AutoTaskScheduler.ensure(application);
                boolean ready = NativeStore.backgroundEnabled(application) && NativeStore.monitorConfigured(application);
                MAIN.post(() -> {
                    // 核对完成时页面可能已经离开，不把前台启动资格留到后台使用。
                    if (ready && AppState.foreground) MonitorService.startFromUser(application);
                });
            } catch (RuntimeException error) { log("restore_failed", error.getClass().getSimpleName()); }
        });
    }
    static void runtimeChanged(Context context) {
        refresh(context);
    }
    private static void log(String phase, String detail) {
        try { AppLog.event(AppLog.application(app, "background-protection"), "background", "overlay", phase, phase.endsWith("failed") ? "warn" : "info", detail); }
        catch (RuntimeException ignored) { }
    }
}
