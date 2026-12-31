package io.github.lswlc33.zeehowebnext;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 前台常驻同步服务：按车况调整采样频率，周期 Job 负责系统回收后的兜底。
 * 关闭常驻通知时退出前台态；普通服务仍可能存活，不能把它报成前台保障。
 */
public final class MonitorService extends Service {

    private static final String TAG = "ZeehoWebNext";
    private static final String ACTION_START = "io.github.lswlc33.zeehowebnext.MONITOR_START";
    private static final String ACTION_STOP = "io.github.lswlc33.zeehowebnext.MONITOR_STOP";
    /** 充电中需要更密地追电量与功率（也让"预计充满"更准）。 */
    private static final long TICK_CHARGING_MS = 150_000L;
    /** 整车开机（在骑行）：电量要叠到骑行曲线，1 分钟一采。 */
    private static final long TICK_POWERED_MS = 60_000L;
    /**
     * 静置：省电优先，5 分钟一轮。
     *
     * 2026-11-03 用户明确要求（原来是一律 60 秒）：日常停车时车况几乎不变，
     * 每分钟打三个接口纯粹耗电与耗流量；真正需要密的是骑行和充电。
     * 通知里的「已充 X」「电量 X%」在静置时本来也不需要秒级刷新。
     */
    private static final long TICK_IDLE_MS = 5 * 60_000L;
    /** 超时后至少交给一轮周期 Job，防止页面反复同步登录态立即重起耗尽配额的服务。 */
    private static final long QUOTA_RETRY_MS = 15 * 60_000L;
    /** 状态未知（拿不到锁车/充电态）时不要退回最费电的档，按中间档试。 */
    private static final long TICK_UNKNOWN_MS = 60_000L;
    private static volatile long foregroundRetryAfter;
    private static volatile boolean running;
    private static volatile MonitorService activeService;

    static boolean isRunning() {
        return running;
    }

    /** 只记录真正成功的 startForeground；普通存活与前台保障是两回事。 */
    static boolean isForeground() {
        MonitorService service = activeService;
        return service != null && service.foreground;
    }

    private static final class PollRun {
        final long generation;
        final NativeStore.Session session;
        final long backgroundGeneration;
        volatile boolean cancelled;
        volatile Thread worker;

        PollRun(long generation, NativeStore.Session session, long backgroundGeneration) {
            this.generation = generation;
            this.session = session;
            this.backgroundGeneration = backgroundGeneration;
        }

        void cancel() {
            cancelled = true;
            Thread thread = worker;
            if (thread != null) thread.interrupt();
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    /**
     * 通知/前台态这类「要读 NativeStore」的轻判定放在这里，**绝不在主线程读身份锁**。
     * 单线程足够：这些动作本来就要串行，且都很短。
     */
    private static final ExecutorService BACKGROUND = Executors.newSingleThreadExecutor(work -> {
        Thread t = new Thread(work, "monitor-notify");
        t.setDaemon(true);
        return t;
    });
    private volatile ExecutorService io;
    private volatile boolean cancelled = true;
    private volatile boolean foreground;
    private final Object noticeLock = new Object();
    private CouiMonitorNotification.Content lastNotice;
    private volatile NativeStore.Session pollingSession;
    private volatile long backgroundGeneration;
    private volatile long pollGeneration;
    private volatile PollRun currentPoll;
    private PollSubscription pollSubscription;

    /** One subscriber per Service polling generation, regardless of the number of ticks. */
    private final class PollSubscription implements java.util.function.BooleanSupplier {
        final long generation = pollGeneration;
        final long background = backgroundGeneration;
        @Override public boolean getAsBoolean() {
            return generation == pollGeneration && background == NativeStore.backgroundGeneration() && pollActive();
        }
    }
    private volatile AppLog.Scope serviceScope;
    /**
     * 面板后台检查用的缓存实例。
     *
     * 以前每个 tick 都 {@code new WebCache(...)}：构造器会往全局单线程磁盘队列塞一次
     * {@code prepareInternalBundle()}（校验整包 + 可能解压），而 tick 最短 60 秒一次、
     * 进程活得越久排得越多，等于每轮都做一次没人要的整包校验。这里固定复用一份，
     * 30 分钟节流仍由 WebCache.backgroundCheck 自己判。
     */
    private volatile WebCache panelCache;

    private void event(String phase, String level, String detail) {
        BackgroundProtection.runtimeChanged(this);
        try { AppLog.event(serviceScope, "background", "monitor service", phase, level, detail); }
        catch (RuntimeException ignored) { }
    }

    private void foregroundResult(android.app.Notification notification, boolean submitted, String reason) {
        try { Notify.foregroundResult(this, serviceScope, Notify.ID_SERVICE, notification, submitted, reason); }
        catch (RuntimeException ignored) { }
    }

    static long supervisorRetryAt() {
        return foregroundRetryAfter;
    }

    private static boolean foregroundCoolingDown() {
        return SystemClock.elapsedRealtime() < Math.max(foregroundRetryAfter, RootSupervisor.retryAt());
    }

    private boolean promoteForeground() {
        return promoteForeground(false);
    }

    private boolean promoteForeground(boolean temporary) {
        if (foreground) return true;
        if (foregroundCoolingDown()) return false;
        android.app.Notification notification = null;
        try {
            Notify.ensureChannels(this);
            synchronized (noticeLock) {
                notification = Notify.service(this);
                startForeground(Notify.ID_SERVICE, notification);
                lastNotice = null;
                foreground = true;
            }
            // 仅履行系统时限、马上撤下的占位通知不算历史事件；失败仍须可诊断。
            if (!temporary) foregroundResult(notification, true, "");
            event("promoted", "ok", "foreground_started");
            return true;
        } catch (Exception e) {
            // 后台启动限制、类型/权限与配额异常都可能在提升时才抛，不能让主线程崩溃。
            foreground = false;
            foregroundResult(notification, false, e.getClass().getSimpleName());
            event("failed", "err", "foreground_rejected");
            foregroundRetryAfter = Math.max(foregroundRetryAfter, SystemClock.elapsedRealtime() + TICK_UNKNOWN_MS);
            Log.w(TAG, "promote monitor service failed, fall back to periodic job", e);
            return false;
        }
    }

    private void leaveForeground() {
        try {
            synchronized (noticeLock) {
                stopForeground(true);
                foreground = false;
                lastNotice = null;
            }
            event("demoted", "info", "foreground_removed");
        } catch (Exception e) {
            event("failed", "err", "foreground_remove_failed");
            Log.w(TAG, "stop monitor foreground failed", e);
        }
        try {
            Notify.cancelService(this);
        } catch (Exception e) {
            Log.w(TAG, "cancel monitor notification failed", e);
        }
    }

    /**
     * 前台通知不能只 cancel：关分组时必须连前台态一起撤掉。
     *
     * ⚠️ 2026-11-02 真机 ANR 实证：这里读的是 NativeStore.snapshot()，要拿 NativeStore.LOCK，
     * 而持锁的线程可能正在做 Keystore 加解密（keymint TEE 能占满一核）。以前它被
     * main.post 到主线程跑 —— 一旦锁被占住，UI 线程就在等锁，输入事件 5 秒发不下去。
     * 现在只在后台线程判断，主线程只执行 promote/leaveForeground 这类纯通知动作。
     */
    private void refreshServiceNotification() {
        if (activeService != this || cancelled) return;
        final Context app = getApplicationContext();
        BACKGROUND.execute(() -> {
            if (activeService != this || cancelled) return;
            boolean ready;
            boolean wantForeground;
            try {
                ready = NativeStore.backgroundEnabled(app) && NativeStore.monitorConfigured(app);
                wantForeground = ready && Notify.serviceOn(app);
            } catch (RuntimeException failure) {
                Log.w(TAG, "refresh service notification failed", failure);
                return;
            }
            main.post(() -> {
                if (activeService != this || cancelled) return;
                if (!ready) { stopMonitoring(); return; }
                // 开关可能在后台判定与主线程提交之间再次变化。
                if (wantForeground != Notify.serviceOn(app)) return;
                if (wantForeground && !foreground && !promoteForeground()) { stopMonitoring(); return; }
                if (!wantForeground && foreground) leaveForeground();
                if (wantForeground) queueServiceReading();
            });
        });
    }

    static void refreshServiceReadingNow() {
        MonitorService service = activeService;
        if (service != null) service.queueServiceReading();
    }

    private boolean canPublishReading() {
        return activeService == this && !cancelled && foreground
            && NativeStore.backgroundEnabled(this) && Notify.serviceOn(this);
    }

    private void queueServiceReading() {
        if (!canPublishReading()) return;
        BACKGROUND.execute(() -> {
            try {
                NativeStore.Session session;
                NativeStore.Status status;
                synchronized (NativeStore.LOCK) {
                    if (!canPublishReading()) return;
                    session = NativeStore.snapshot(this);
                    status = NativeStore.status(this);
                }
                CouiMonitorNotification.Content reading = CouiMonitorNotification.content(this, session, status);
                synchronized (NativeStore.LOCK) {
                    if (!canPublishReading() || !NativeStore.sameVehicle(this, session)) return;
                    NativeStore.Status current = NativeStore.status(this);
                    if (current.updatedAt != status.updatedAt || current.batteryAt != status.batteryAt) return;
                    synchronized (noticeLock) {
                        if (canPublishReading() && !reading.equals(lastNotice)
                            && Notify.updateServiceReading(this, reading)) lastNotice = reading;
                    }
                }
            } catch (RuntimeException failure) {
                Log.w(TAG, "refresh monitor reading failed", failure);
            }
        });
    }

    private boolean pollActive() {
        NativeStore.Session session = pollingSession;
        return !cancelled && running && activeService == this && session != null
            && NativeStore.backgroundEnabled(this)
            && backgroundGeneration == NativeStore.backgroundGeneration()
            && NativeStore.monitorConfigured(this);
    }

    private boolean pollActive(PollRun run) {
        return currentPoll == run && !run.cancelled && run.generation == pollGeneration
            && !Thread.currentThread().isInterrupted() && pollActive()
            && run.backgroundGeneration == NativeStore.backgroundGeneration()
            && NativeStore.monitorConfigured(this);
    }

    static void refreshServiceNotificationNow(Context context) {
        MonitorService service = activeService;
        if (service != null) service.main.post(service::refreshServiceNotification);
    }

    private void cancelPolling() {
        synchronized (NativeStore.LOCK) {
            if (!cancelled) event("interrupted", "info", "polling_cancelled");
            cancelled = true;
            if (activeService == this) running = false;
            pollGeneration++;
            pollingSession = null;
            if (pollSubscription != null) Poller.unsubscribe(pollSubscription);
            pollSubscription = null;
            main.removeCallbacks(tick);
            PollRun run = currentPoll;
            currentPoll = null;
            if (run != null) run.cancel();
            ExecutorService executor = io;
            io = null;
            if (executor != null) executor.shutdownNow();
        }
    }

    private void restartPolling(NativeStore.Session session) {
        synchronized (NativeStore.LOCK) {
            cancelPolling();
            pollingSession = session;
            try { serviceScope = AppLog.account(this, session.vehicleAccountId, "", "monitor-service")
                .withRun(java.util.UUID.randomUUID().toString()); } catch (RuntimeException ignored) { }
            event("start", "info", "polling_started");
            backgroundGeneration = NativeStore.backgroundGeneration();
            io = Executors.newSingleThreadExecutor();
            cancelled = false;
            running = activeService == this;
        }
    }

    private void stopMonitoring() {
        cancelPolling();
        // 服务既然要停，就不要替它占着 CPU：租约到期前唤醒锁会一直白耗电。
        MonitorWake.release();
        leaveForeground();
        // timeout 的 startId 可能已经旧了；条件式 stopSelf(startId) 不保证停掉整个服务。
        stopSelf();
        event("end", "info", "stop_requested");
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            // 采样档位：只读内存车况（已在锁内，不额外打接口）。它决定「下一次唤醒闹钟排多远」
            // 与「要不要持唤醒锁」；具体收不收样本仍由 BatteryHistory.wanted 裁决。
            long sampleMs = TICK_UNKNOWN_MS;
            boolean hot = false;
            synchronized (NativeStore.LOCK) {
                if (cancelled || activeService != MonitorService.this) return;
                NativeStore.Session session = NativeStore.snapshot(MonitorService.this);
                if (!NativeStore.backgroundEnabled(MonitorService.this) || !NativeStore.monitorConfigured(MonitorService.this)) {
                    stopMonitoring();
                    return;
                }
                // 同账号刷新 token/切 VIN 与快速关开后台，都要废弃旧请求代次并重建 executor。
                if (!pollActive() || io == null || io.isShutdown()) restartPolling(session);
                NativeStore.Status status = null;
                try { status = NativeStore.status(MonitorService.this); } catch (RuntimeException unknown) { }
                boolean charging = status != null && (status.charge == 1 || status.charge == 2);
                int headLock = status == null ? -1 : status.lock;
                if (charging) { sampleMs = TICK_CHARGING_MS; hot = true; }
                else if (headLock == 0) { sampleMs = TICK_POWERED_MS; hot = true; }
                else if (headLock == 1) { sampleMs = TICK_IDLE_MS; }
            }
            refreshServiceNotification();
            synchronized (NativeStore.LOCK) {
                if (!pollActive() || io == null || io.isShutdown()) return;
                if (currentPoll == null) {
                    if (pollSubscription == null || pollSubscription.generation != pollGeneration) {
                        if (pollSubscription != null) Poller.unsubscribe(pollSubscription);
                        pollSubscription = new PollSubscription();
                    }
                    final PollSubscription subscriber = pollSubscription;
                    final PollRun run = new PollRun(pollGeneration, pollingSession, backgroundGeneration);
                    currentPoll = run;
                    try {
                        io.execute(() -> {
                            run.worker = Thread.currentThread();
                            try {
                                if (pollActive(run)) Poller.poll(MonitorService.this, subscriber, "monitor-service");
                            } catch (Exception e) {
                                if (pollActive(run)) Log.w(TAG, "monitor poll failed", e);
                            } finally {
                                synchronized (NativeStore.LOCK) {
                                    // 被取消的旧 executor 晚返回，也不能释放新一轮的在途槽。
                                    if (currentPoll == run) currentPoll = null;
                                }
                            }
                        });
                    } catch (RuntimeException e) {
                        run.cancel();
                        if (currentPoll == run) currentPoll = null;
                        event("failed", "err", "poll_submission " + e.getClass().getSimpleName());
                        Log.w(TAG, "submit monitor poll failed", e);
                    }
                }
            }
            try {
                // 闲时活：镜像吞吐测速（6h 节流）+ 更新补检查（30min 节流），内部全带闸门；
                // 前台活跃时它自己让路，不与页面请求抢带宽。
                UpdateChecker.backgroundTick(MonitorService.this);
            } catch (Exception e) {
                Log.w(TAG, "background update tick failed", e);
            }
            // 车在骑/在充电时持一把带租约的唤醒锁：CPU 睡过去，已经排好的这一轮会被一直推后，
            // 采样就会整段缺失（12-04 四个大洞的形状）。静置立刻放掉，不改变停车省电的取舍。
            if (hot) MonitorWake.hold(MonitorService.this);
            else MonitorWake.release();
            // 下一轮同时押一条系统闹钟：进程被冻结/回收之后 postDelayed 链就断了，
            // 15 分钟的兜底 Job 在 Doze 下不跑，只有闹钟能把它叫回来。
            MonitorAlarm.scheduleNext(MonitorService.this, sampleMs);
            if (pollActive()) main.postDelayed(this, nextTickMs());
        }
    };

    /**
     * 下一轮轮询间隔：固定 30 秒。
     *
     * 采样节奏不在这里：{@link BatteryHistory#wanted} 按车况单独裁决（充电 150 秒 /
     * 开机 60 秒 / 静置 300 秒一条），这里只决定"多久问一次接口"。刻意不把轮询也拉成
     * 5 分钟——状态跃迁（刚开机、刚开始充电）要能被下一次轮询立刻看见，否则充电会话
     * 的起止和骑行的首尾都会跟着变粗。真正决定"能不能按时采到"的是
     * {@link MonitorWake}（别让 CPU 睡过去）与 {@link MonitorAlarm}（链断了要叫回来）。
     */
    private long nextTickMs() { return 30_000L; }

    private static void event(Context c, String phase, String level, String detail) {
        try { AppLog.event(AppLog.application(c, "monitor-service"), "background", "monitor service", phase, level, detail); }
        catch (RuntimeException ignored) { }
    }

    /**
     * 唤醒闹钟到点后的入口：只踢一轮轮询，不在广播里直接打网络。
     *
     * 广播回调有时间预算，网络请求必须继续留在服务的 executor 上；而且服务没在跑时
     * 也不能只在这个回调里采一次样——那样电池/状态账本会缺上下文。所以这里统一走
     * {@link #start}：服务活着就立刻补一轮 tick，没活着就把它拉起来。
     */
    static void tickNow(Context context) {
        MonitorService service = activeService;
        if (service == null || !running) {
            start(context);
            return;
        }
        service.main.post(() -> {
            if (activeService != service || service.cancelled) return;
            // 先撤掉已排的那一轮，避免闹钟和 postDelayed 同时跑出两次请求。
            service.main.removeCallbacks(service.tick);
            service.tick.run();
        });
    }

    static void start(Context context) {
        // 身份读取与状态判断都可能等 NativeStore.LOCK（加密线程可能正占着），
        // 一律先丢到后台线程；主线程只负责最后 startForegroundService。
        final Context app = context.getApplicationContext();
        if (isMainThread()) {
            BACKGROUND.execute(() -> startOn(app));
            return;
        }
        startOn(app);
    }

    /**
     * 开机广播专用入口：**必须同步**调 startForegroundService，不能复用 {@link #start}。
     *
     * Android 12+ 的「后台启动前台服务」限制对 BOOT_COMPLETED / MY_PACKAGE_REPLACED
     * 接收器有豁免，但豁免只在广播回调还没返回时有效；丢到后台线程再启动，广播早已结束，
     * 进程会被判成后台启动并抛 ForegroundServiceStartNotAllowedException。
     *
     * 服务类型是 specialUse，所以 Android 15 对 dataSync 的两条限制都不适用：
     * 既没有累计 6 小时配额（不必等 onTimeout 被踢下线），开机也不禁止拉起
     * （旧的 boot_datasync_restricted_api35 跳过分支已删除）。仍可能被 OEM 省电策略拒绝，
     * 被拒绝时如实记 failed，不谎报已恢复。
     */
    static void startFromBroadcast(Context context, boolean bootCompleted) {
        final Context app = context.getApplicationContext() == null ? context : context.getApplicationContext();
        if (!NativeStore.backgroundEnabled(app)) {
            event(app, "skipped", "info", "boot_background_disabled");
            return;
        }
        try {
            Intent intent = new Intent(app, MonitorService.class).setAction(ACTION_START);
            if (android.os.Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent);
            else app.startService(intent);
            event(app, "requested", "info", bootCompleted ? "boot_service_start" : "replace_service_start");
        } catch (Exception e) {
            event(app, "failed", "err", "boot_service_start_" + e.getClass().getSimpleName());
            Log.w(TAG, "boot start monitor service failed", e);
        }
    }

    /** 用户点击磁贴的同步入口，保留系统授予的短暂启动窗口；身份仍由服务后台复核。 */
    static boolean startFromUser(Context context) {
        if (!NativeStore.backgroundEnabled(context) || foregroundCoolingDown()) return false;
        if (isRunning()) { start(context); return true; }
        try {
            context.startForegroundService(new Intent(context, MonitorService.class).setAction(ACTION_START));
            event(context, "requested", "info", "tile_service_start");
            return true;
        } catch (RuntimeException rejected) {
            event(context, "failed", "warn", "tile_" + rejected.getClass().getSimpleName());
            return false;
        }
    }

    /** 主线程判定走反射：纯 JVM 回归测试里的 Looper 桩没有 myLooper()，不能硬绑。 */
    private static boolean isMainThread() {
        try {
            Class<?> looper = Class.forName("android.os.Looper");
            String name = Thread.currentThread().getName();
            return "main".equals(name) || looper.getMethod("getMainLooper").invoke(null) == null;
        } catch (Throwable unavailable) {
            return false;
        }
    }

    private static void startOn(Context app) {
        if (!NativeStore.backgroundEnabled(app) || !NativeStore.monitorConfigured(app)) {
            event(app, "skipped", "info", "disabled_or_unconfigured");
            // 用户明确关掉了后台业务，唤醒闹钟也要一起撤掉，否则每分钟醒一次白耗电。
            MonitorAlarm.cancel(app);
            stop(app);
            return;
        }
        if (foregroundCoolingDown()) { event(app, "skipped", "warn", "foreground_cooldown"); return; }
        MonitorService service = activeService;
        if (service != null) {
            synchronized (NativeStore.LOCK) {
                if (activeService == service && service.pollActive() && service.io != null
                    && !service.io.isShutdown()) {
                    // 同一身份的重复 start 只刷新前台策略，不覆盖在途工作或反复瞬挂通知。
                    service.main.post(service::refreshServiceNotification);
                    return;
                }
                if (activeService == service) service.cancelPolling();
            }
        }
        Intent intent = new Intent(app, MonitorService.class).setAction(ACTION_START);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent);
            else app.startService(intent);
            event(app, "requested", "info", "service_start");
        } catch (Exception e) {
            event(app, "failed", "err", e.getClass().getSimpleName());
            Log.w(TAG, "start monitor service failed", e);
            if (service != null) {
                final long generation = service.pollGeneration;
                service.main.post(() -> {
                    // 身份变更已取消旧轮询，重启被系统拒绝时也不能空挂一条前台通知。
                    if (activeService == service && service.cancelled && service.pollGeneration == generation) {
                        service.stopMonitoring();
                    }
                });
            }
        }
    }

    static void stop(Context context) {
        MonitorService service = activeService;
        if (service != null) {
            synchronized (NativeStore.LOCK) {
                service.cancelPolling();
                final long generation = service.pollGeneration;
                service.main.post(() -> {
                    if (activeService == service && service.cancelled && service.pollGeneration == generation) {
                        service.leaveForeground();
                        service.stopSelf();
                    }
                });
            }
        }
        try {
            context.stopService(new Intent(context, MonitorService.class).setAction(ACTION_STOP));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try { serviceScope = AppLog.application(this, "monitor-service").withRun(java.util.UUID.randomUUID().toString()); }
        catch (RuntimeException ignored) { }
        event("created", "info", "service_created");
        activeService = this;
        // 兜底链路的自愈点：COUI 的 Application 是 CouiApp（不是 WebNextApp），
        // 进程冷启动时没有人调 MonitorScheduler/AutoTaskScheduler.ensure。以前只有
        // BootReceiver 会排 Job 与闹钟——用户 force-stop 过、或覆盖安装后没重启，
        // 兜底 Job 就一直是空的，"服务被回收后监控彻底停摆"。
        // 服务在跑说明后台同步本来就该活着，这里补排一次既便宜又幂等（ensure 自身会判开关）。
        BACKGROUND.execute(() -> {
            try { MonitorScheduler.ensure(this); } catch (RuntimeException ignored) { }
            try { AutoTaskScheduler.ensure(this); } catch (RuntimeException ignored) { }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        event("command", "info", "startId=" + startId + " stop=" + (intent != null && ACTION_STOP.equals(intent.getAction())));
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            MonitorAlarm.cancel(this);
            stopMonitoring();
            return START_NOT_STICKY;
        }
        if (foregroundCoolingDown()) {
            stopMonitoring();
            return START_NOT_STICKY;
        }
        // 只读通知偏好，不碰身份锁；小组件不参与前台通知策略。
        final boolean wantsForeground = Notify.serviceOn(this);
        if (!wantsForeground) {
            // ⚠️ 这条分支也必须**立刻履行 startForegroundService 的义务**。
            // Android 规定 startForegroundService() 之后 5 秒内必须调用 startForeground()，
            // 否则抛 ForegroundServiceDidNotStartInTimeException —— 那是**进程级致命异常**，
            // 用户看到的就是"放前台等一会儿直接闪退"（1.5.97/1.5.98 真机实证：
            //   at MonitorService.onStartCommand → ActivityThread.throwRemoteServiceException）。
            // 以前这里只排后台任务、直接 return，等于把义务漏掉了。
            // 现在先举手进一次前台（几毫秒），再收掉通知并把服务停掉：语义仍是"不常驻前台"。
            if (!promoteForeground(true)) {
                stopMonitoring();
                return START_NOT_STICKY;
            }
            leaveForeground();
            cancelled = false;
            running = activeService == this;
            final long startGeneration0 = ++pollGeneration;
            BACKGROUND.execute(() -> readAndStart(startGeneration0));
            return START_NOT_STICKY;
        }
        // 先履行 startForegroundService 的时限义务（不读任何锁），再在后台线程读身份。
        // 以前这里直接在主线程 NativeStore.snapshot()：锁被加密线程占住时会 ANR。
        if (!promoteForeground()) {
            stopMonitoring();
            return START_NOT_STICKY;
        }
        // 前台提升成功即视为服务已在运行；轮询细节稍后在后台线程按新鲜身份补齐。
        // （不能等 background 回包才置位：那会让「刚启动」的窗口里 isRunning() 谎报未运行，
        //   refreshServiceNotification 也会因为 cancelled 还是初值 true 而静默返回。）
        cancelled = false;
        running = activeService == this;
        final long startGeneration = ++pollGeneration;
        BACKGROUND.execute(() -> readAndStart(startGeneration));
        // specialUse 没有累计时间配额，但仍可能被 OEM 省电策略或系统资源回收停掉；
        // 不能只靠 sticky 重启，另有唤醒闹钟与兜底 Job 把服务叫回来。
        return START_NOT_STICKY;
    }

    /** 后台读身份 → 回主线程补齐轮询；旧身份只允许有限、延后的重读。 */
    private void readAndStart(long startGeneration) {
        readAndStart(startGeneration, 0);
    }

    private boolean startCurrent(long startGeneration) {
        return !cancelled && activeService == this && pollGeneration == startGeneration;
    }

    private void retryStartRead(long startGeneration, int attempt) {
        if (!startCurrent(startGeneration)) return;
        if (attempt >= 2) {
            event("skipped", "warn", "startup_identity_unstable");
            stopMonitoring();
            return;
        }
        // 最多三次读取、两次延后；旧启动、关闭和销毁后的回调都不能再提交工作。
        main.postDelayed(() -> {
            if (startCurrent(startGeneration)) BACKGROUND.execute(() -> readAndStart(startGeneration, attempt + 1));
        }, 100L * (attempt + 1));
    }

    private void readAndStart(long startGeneration, int attempt) {
        if (!startCurrent(startGeneration)) return;
        NativeStore.Session session;
        boolean ready;
        long acceptedBackground;
        try {
            synchronized (NativeStore.LOCK) {
                if (!startCurrent(startGeneration)) return;
                session = NativeStore.snapshot(this);
                ready = NativeStore.backgroundEnabled(this) && NativeStore.monitorConfigured(this);
                acceptedBackground = NativeStore.backgroundGeneration();
            }
        } catch (RuntimeException failure) {
            Log.w(TAG, "monitor start read session failed", failure);
            main.post(() -> { if (startCurrent(startGeneration)) stopMonitoring(); });
            return;
        }
        main.post(() -> {
            if (!startCurrent(startGeneration)) return;
            synchronized (NativeStore.LOCK) {
                if (!startCurrent(startGeneration)) return;
                if (!NativeStore.backgroundEnabled(this)) {
                    stopMonitoring();
                    return;
                }
                if (acceptedBackground != NativeStore.backgroundGeneration()) {
                    retryStartRead(startGeneration, attempt);
                    return;
                }
                if (!ready) {
                    stopMonitoring();
                    return;
                }
                if (!pollActive() || io == null || io.isShutdown()) restartPolling(session);
                // 在身份锁内排入首次 tick。随后再切身份也由 tick 复核，不能因旧快照直接漏排。
                main.removeCallbacks(tick);
                main.post(tick);
            }
            refreshServiceNotification();
        });
    }

    private void timedOut() {
        event("timeout", "warn", "foreground_timeout");
        foregroundRetryAfter = Math.max(foregroundRetryAfter, SystemClock.elapsedRealtime() + QUOTA_RETRY_MS);
        RootSupervisor.coolingDown(this, foregroundRetryAfter);
        Log.w(TAG, "monitor foreground timeout, fall back to periodic job");
        stopMonitoring();
    }

    /** Android 15+ 的超时回调是双参数（startId, fgsType），不是 shortService 的单参数版本。 */
    @Override
    public void onTimeout(int startId, int fgsType) {
        timedOut();
    }

    /** 保留旧 shortService/OEM 回调兼容，同样保证取消工作并无条件停止。 */
    @Override
    public void onTimeout(int startId) {
        timedOut();
    }

    @Override
    public void onDestroy() {
        cancelPolling();
        MonitorWake.release();
        if (activeService == this) {
            leaveForeground();
            foreground = false;
            activeService = null;
        }
        panelCache = null;
        BatteryHistory.flush(this);
        event("destroyed", "info", "service_destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
