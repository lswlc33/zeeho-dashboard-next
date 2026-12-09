package io.github.lswlc33.zeehowebnext.cast;

import io.github.lswlc33.zeehowebnext.InstrumentSocketDiagnostics;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import io.github.lswlc33.zeehowebnext.AppLog;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.Socket;
import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 投屏前台服务：把 P2P 组网 → 三路通道 → H.264 编码串成一条会话。
 *
 * <p>线程模型（很重要，改之前先读）：
 * <ul>
 *   <li><b>主线程</b>：只做状态机、通知、事件回调（{@code mainHandler}）；</li>
 *   <li><b>网络线程池</b>（{@link #workers}）：每个被接受的 socket 一个任务，三路通道各自阻塞读；</li>
 *   <li><b>编码线程</b>：{@link CastEncoder} 自己的 drain 线程；</li>
 *   <li>组网回调来自系统 Binder/主线程，直接复用主线程状态机。</li>
 * </ul>
 * 因此这里的字段要么是 volatile，要么只在主线程读写；跨线程的计数器用 long 累加，
 * 读出来允许有瞬时误差（诊断用，不需要精确）。
 *
 * <p>前台服务类型：API 29+ 必须显式声明 {@code mediaProjection}（值 32），
 * 否则 Android 10+ 会直接抛 {@code MissingForegroundServiceTypeException}（Android 14 更严格）。
 */
public final class CastService extends Service implements
        CastP2pLink.Callback,
        CastControlChannel.Listener,
        CastMediaChannel.Host,
        CastFramePuller.Host,
        CastEncoder.Listener {

    private static final String TAG = "ZeehoCastService";

    /* ================= Intent / 通知常量 ================= */

    public static final String ACTION_START = "io.github.lswlc33.zeehowebnext.cast.action.START";
    public static final String ACTION_STOP = "io.github.lswlc33.zeehowebnext.cast.action.STOP";
    public static final String ACTION_PROJECTION_RESULT =
            "io.github.lswlc33.zeehowebnext.cast.action.PROJECTION_RESULT";
    public static final String EXTRA_OPTIONS = "options";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_RESULT_DATA = "result_data";

    /** 通知 id：与 Motexa 同号，方便在 dumpsys 里对照。 */
    public static final int NOTIFICATION_ID = 29041;
    public static final String CHANNEL_ID = "zeeho_cast_capture";
    public static final String CHANNEL_NAME = "投屏";

    /** 学到的“这台车能跑”的档位，按 P2P MAC 存应用私有存储（CAST.md §8.1）。 */
    public static final String PREFS_LEARNED = "zeeho_cast_learned";

    /** 诊断环形缓冲大小（与 JS 侧 200 条对齐）。 */
    public static final int DIAGNOSTIC_LIMIT = 200;
    /** 降档重试前的等待：给车机侧一点时间重建连接（r1.Q1 的 1000 ms）。 */
    public static final long RETRY_DELAY_MS = 1000L;
    /**
     * 拿到录屏授权后一直没 start 会话，就自己收掉服务。
     *
     * <p>为什么需要：Android 10+ 的前台服务 + 录屏授权是“可见的占用”，
     * 页面如果授权完就退出了，服务会一直挂着通知占着录屏。120 s 足够用户点“开始投屏”。
     */
    public static final long PROJECTION_IDLE_TIMEOUT_MS = 120000L;
    /** 10921 断开后的宽限：车机重连会先关旧连接，不能一断就判死。 */
    public static final long MEDIA_LOST_GRACE_MS = 5000L;

    /* ================= 阶段（CAST.md §9） ================= */

    public static final String PHASE_IDLE = "idle";
    public static final String PHASE_PROVISIONING = "provisioning";
    public static final String PHASE_HANDSHAKING = "handshaking";
    public static final String PHASE_READY = "ready";
    public static final String PHASE_ADAPTING = "adapting";
    public static final String PHASE_CASTING = "casting";
    public static final String PHASE_STOPPING = "stopping";
    public static final String PHASE_FAILED = "failed";

    /** 阶段序号：允许向前跳（页面中途打开时 getStatus 可能直接是 casting），只拒绝回退。 */
    private static final String[] PHASE_ORDER = new String[]{
            PHASE_IDLE, PHASE_PROVISIONING, PHASE_HANDSHAKING, PHASE_READY, PHASE_ADAPTING,
            PHASE_CASTING
    };

    /** 事件出口（由 {@code ZeehoCastBridge} 注册，切到主线程后调用）。 */
    public interface EventListener {
        void onCastEvent(JSONObject event);
    }

    private static final AtomicLong projectionDeliverySerial = new AtomicLong();
    private static final String EXTRA_DELIVERY_SERIAL = "projection_delivery_serial";
    private static volatile EventListener eventListener;
    private static volatile CastService instance;
    private static final Object DIAGNOSTIC_LOCK = new Object();
    /**
     * 整词命中的敏感键。用静态集合而不是 {@code java.util.Set.of}：后者是 Java 9 API，
     * 只在 Android 11(30) 起存在，minSdk 26 的机器上会抛 NoSuchMethodError——异常被
     * record() 的 catch(Throwable) 吞掉，表现是「诊断一直为空」而不是崩溃，很难查。
     */
    private static final java.util.Set<String> SECRET_KEYS = new java.util.HashSet<>(java.util.Arrays.asList(
            "key", "iv", "sign", "signature", "authorization", "encryptvalue", "encryptinfo", "clientset"));
    private static final ArrayDeque<JSONObject> DIAGNOSTICS = new ArrayDeque<JSONObject>();
    private static long diagnosticEpoch;
    private static volatile AppLog.Scope pendingProjectionScope;
    private static volatile long pendingProjectionEpoch;
    private volatile AppLog.Scope journalScope;
    private volatile long journalEpoch;
    private static final InheritableThreadLocal<DiagnosticRun> DIAGNOSTIC_RUN = new InheritableThreadLocal<>();
    private volatile long lastJournalProgressAt;
    private static final long JOURNAL_PROGRESS_MS = 60_000L;

    private static final class DiagnosticRun {
        final AppLog.Scope scope;
        final long epoch;
        DiagnosticRun(AppLog.Scope scope, long epoch) { this.scope = scope; this.epoch = epoch; }
    }

    private static AppLog.Scope applicationScope(Context c, String run) {
        try { return AppLog.application(c, "cast").withRun(run); }
        catch (Throwable ignored) { return null; }
    }

    private static void journal(AppLog.Scope scope, String category, String title, String phase, String level, String detail) {
        try { if (scope != null) AppLog.event(scope, category, title, phase, level, detail); }
        catch (Throwable ignored) { }
    }

    private void journalRun(String category, String title, String phase, String level, String detail) {
        synchronized (DIAGNOSTIC_LOCK) {
            if (journalEpoch == diagnosticEpoch) journal(journalScope, category, title, phase, level, detail);
        }
    }

    private static String safeText(String text) {
        try { return AppLog.sanitize(text == null ? "" : text); }
        catch (Throwable ignored) { return "[诊断文本不可用]"; }
    }

    /** 只清诊断环；不关闭投屏、不删二维码/已学档位，旧活动 run 保持旧代次不可重写。 */
    public static void clearAppLogDiagnostics() {
        synchronized (DIAGNOSTIC_LOCK) {
            diagnosticEpoch++;
            DIAGNOSTICS.clear();
        }
    }

    /** 注册事件出口；WebView 侧只需实现一个方法。 */
    public static void setEventListener(EventListener listener) {
        eventListener = listener;
    }

    public static void clearEventListener(EventListener expected) {
        if (eventListener == expected) eventListener = null;
    }

    /* ================= 会话状态 ================= */

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final AtomicLong transportSerial = new AtomicLong();
    private final AtomicLong sessionSerial = new AtomicLong();

    private volatile boolean sessionActive;
    private volatile long sessionId;
    private volatile String phase = PHASE_IDLE;
    private volatile String phaseReason = "";
    private volatile String captureSource = "screen";
    private volatile String frameFormat = "traditional";
    private volatile String tier = CastTiers.DEFAULT_TIER;
    private volatile int retries;
    private volatile boolean projectionReady;
    private volatile long projectionReceipt;
    private volatile java.util.function.BooleanSupplier ownerCurrent;

    private CastProfile profile;
    private CastTiers.Caps caps = new CastTiers.Caps();
    private String chipset = CastTiers.CHIPSET_GENERIC;
    private volatile CastTiers.Plan plan;
    private boolean automaticTier;
    private volatile boolean enhancedRequest;

    private volatile CastP2pLink p2p;
    private volatile CastControlChannel controlChannel;
    private volatile CastMediaChannel mediaChannel;
    private volatile CastFramePuller framePuller;
    private volatile CastEncoder encoder;
    private volatile MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private MediaProjection.Callback projectionCallback;
    private boolean displayCreated;
    private MediaProjectionManager projectionManager;

    private volatile long startedAt;
    private volatile long castingStartedAt;
    private volatile long attemptBaseSentFrames;
    private volatile long sentFramesTotal;
    private volatile long sentBytesTotal;
    private volatile long keyframesTotal;
    private volatile long emptyPullsTotal;
    private volatile long droppedFramesTotal;
    private volatile boolean projectionStopReported;
    /** 本次会话是否已经学过档位（一次会话只学一次）。 */
    private volatile boolean learnedThisSession;
    /** 上次学到 / 本次生效的档位（写进 status，页面可显示）。 */
    private volatile String learnedTier = "";
    /** 媒体结束是否正在处理：避免 close socket 引发的二次回调把我们带进递归降档。 */
    private final java.util.concurrent.atomic.AtomicBoolean endingMedia =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private final Runnable projectionIdleTask = new Runnable() {
        @Override
        public void run() {
            if (!sessionActive) {
                stopSession("projection-idle");
            }
        }
    };

    private final Runnable ownerCheck = new Runnable() {
        @Override public void run() {
            if (!sessionActive || ownerCurrent == null) return;
            if (!ownerIsCurrent(ownerCurrent)) {
                stopSession("cast-owner-changed");
                return;
            }
            mainHandler.postDelayed(this, 1000L);
        }
    };

    private final Runnable retryTask = new Runnable() {
        @Override
        public void run() {
            CastP2pLink link = p2p;
            if (!currentSession(sessionId) || link == null) {
                return;
            }
            endingMedia.set(false);
            if (!link.reprobe()) {
                fail(CastErrors.VEHICLE_DISCONNECTED, "retry without group owner address");
            }
        }
    };

    /* ================= 生命周期 ================= */

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        journalScope = pendingProjectionScope != null ? pendingProjectionScope : applicationScope(this, "cast-service-" + java.util.UUID.randomUUID());
        journalEpoch = pendingProjectionScope != null ? pendingProjectionEpoch : appLogDiagnosticsEpoch();
        recordRun("service-created", payload("sdk", Build.VERSION.SDK_INT));
        projectionManager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        ensureChannel();
    }

    @Override
    public void onDestroy() {
        recordProgress("session-summary", true);
        recordRun("service-destroyed", payload("active", sessionActive, "phase", phase));
        mainHandler.removeCallbacks(projectionIdleTask);
        mainHandler.removeCallbacks(retryTask);
        teardown();
        releaseProjection();
        sessionActive = false;
        instance = null;
        try {
            workers.shutdownNow();
            workers.awaitTermination(800, TimeUnit.MILLISECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) {
            // 系统重建（进程被杀）：不自动续投，避免无授权状态下占着前台服务
            stopSession("recreated-without-consent");
            return START_NOT_STICKY;
        }
        if (ACTION_PROJECTION_RESULT.equals(action)) {
            handleProjectionResult(intent);
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            stopSession("user");
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            handleStart(intent);
            return START_NOT_STICKY;
        }
        Log.w(TAG, "unknown action: " + action);
        return START_NOT_STICKY;
    }

    /* ================= 静态入口（给桥/壳调用） ================= */

    /** 启动一次投屏会话；{@code optionsJson} 见 README 的桥契约。 */
    public static boolean startSession(Context context, String optionsJson) {
        return startSession(context, optionsJson, null);
    }

    public static boolean startSession(Context context, String optionsJson, java.util.function.BooleanSupplier ownerCurrent) {
        CastService current = instance;
        if (current == null || !isProjectionReady()) return false;
        Intent intent = new Intent(context, CastService.class).setAction(ACTION_START);
        intent.putExtra(EXTRA_OPTIONS, optionsJson);
        // 必须走 onMain：handleStart 只在主线程改状态机。以前非主线程只 post 就立刻返回
        // sessionActive（此时还是 false），调用方会把「其实已经开始」判成失败。
        Boolean started = current.onMain(() -> {
            current.handleStart(intent, ownerCurrent);
            return current.sessionActive;
        }, Boolean.FALSE);
        return Boolean.TRUE.equals(started);
    }

    /** 只操作现有服务，不能为了停止再启动一个无授权的 mediaProjection FGS。 */
    public static boolean stopSession(Context context) {
        projectionDeliverySerial.incrementAndGet();
        CastService current = instance;
        if (current != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) current.stopSession("user");
            else current.mainHandler.post(() -> current.stopSession("user"));
        }
        return true;
    }

    /** 把 Activity 的屏幕录制授权结果交给服务（Android 14 要求先有前台服务再采集）。 */
    public static boolean deliverProjectionResult(Context context, int resultCode, Intent data) {
        return deliverProjectionResultWithReceipt(context, resultCode, data) != 0L;
    }

    /** 回执只表示结果已交付；调用方必须等待同一回执的采集授权真正就绪。 */
    public static long deliverProjectionResultWithReceipt(Context context, int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null) return 0L;
        pendingProjectionScope = applicationScope(context, "cast-projection-" + java.util.UUID.randomUUID());
        pendingProjectionEpoch = appLogDiagnosticsEpoch();
        long delivery = projectionDeliverySerial.incrementAndGet();
        Intent intent = new Intent(context, CastService.class).setAction(ACTION_PROJECTION_RESULT);
        intent.putExtra(EXTRA_RESULT_CODE, resultCode);
        intent.putExtra(EXTRA_RESULT_DATA, data);
        intent.putExtra(EXTRA_DELIVERY_SERIAL, delivery);
        return startCompat(context, intent) ? delivery : 0L;
    }

    private static boolean startCompat(Context context, Intent intent) {
        final AppLog.Scope capturedScope = pendingProjectionScope;
        final long capturedEpoch = pendingProjectionEpoch;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
            return true;
        } catch (RuntimeException error) {
            record(capturedScope, capturedEpoch, "service-start-rejected", payload("message", error.getClass().getSimpleName()));
            return false;
        }
    }

    /** 当前是否已有会话在跑（桥用来提前回 session_active）。 */
    public static boolean isSessionActive() {
        CastService current = instance;
        return current != null && current.sessionActive;
    }

    /** 屏幕录制授权是否已就绪（桥用来提前回 projection_permission_required）。 */
    public static boolean isProjectionReady() {
        CastService current = instance;
        return current != null && current.projectionReady && current.projection != null;
    }

    /** 不得把旧授权的 ready 状态当成本次交付已经就绪。 */
    public static boolean isProjectionReady(long receipt) {
        CastService current = instance;
        return receipt != 0L && current != null && current.projectionReceipt == receipt
                && current.projectionReady && current.projection != null;
    }

    /* ================= 屏幕录制授权 ================= */

    private void handleProjectionResult(Intent intent) {
        if (!sessionActive && pendingProjectionScope != null) {
            journalScope = pendingProjectionScope;
            journalEpoch = pendingProjectionEpoch;
        }
        long delivery = intent.getLongExtra(EXTRA_DELIVERY_SERIAL, 0L);
        if (delivery == 0L || !projectionDeliverySerial.compareAndSet(delivery, delivery + 1L)) {
            if (!sessionActive) stopSession("consent-delivery-cancelled");
            return;
        }
        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        // 壳的 compileSdk 未必 >= 33：用老 API（结果 extra 就是 Intent），行为一致。
        Object resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA);
        Intent data = resultData instanceof Intent ? (Intent) resultData : null;
        if (resultCode != Activity.RESULT_OK || data == null) {
            rejectStart(CastErrors.PROJECTION_PERMISSION_REQUIRED, "no consent result");
            return;
        }
        if (sessionActive) {
            // 已有会话时又来一次录屏授权结果：这条 Intent 是用 startForegroundService 拉起的，
            // 如果什么都不做就返回，系统会按「5 秒内没 startForeground」直接崩掉本进程。
            // 这里不碰进行中的会话，只把这次多余的服务实例收掉。
            stopSelf();
            return;
        }
        if (projectionManager == null) {
            rejectStart(CastErrors.PROJECTION_UNAVAILABLE, "no MediaProjectionManager");
            return;
        }
        if (!startForegroundCompat(buildNotification("准备投屏"))) {
            rejectStart(CastErrors.SECURITY_ERROR, "foreground rejected");
            return;
        }
        try {
            releaseProjection();
            projection = projectionManager.getMediaProjection(resultCode, data);
            projectionStopReported = false;
            projectionReady = projection != null;
            if (!projectionReady) {
                rejectStart(CastErrors.PROJECTION_UNAVAILABLE, "getMediaProjection returned null");
                return;
            }
            final MediaProjection owner = projection;
            projectionCallback = new MediaProjection.Callback() {
                @Override public void onStop() {
                    if (projection != owner) return;
                    projectionReady = false;
                    if (sessionActive) fail(CastErrors.PROJECTION_STOPPED, "media projection stopped");
                    else rejectStart(CastErrors.PROJECTION_STOPPED, "idle projection stopped");
                }
            };
            // 必须在唯一一次 createVirtualDisplay 前注册，注册失败也要结束授权而非带病继续。
            projection.registerCallback(projectionCallback, mainHandler);
            projectionReceipt = delivery;
            displayCreated = false;
            recordRun("projection-ready", new JSONObject());
            emitStatus();
            mainHandler.removeCallbacks(projectionIdleTask);
            mainHandler.postDelayed(projectionIdleTask, PROJECTION_IDLE_TIMEOUT_MS);
        } catch (RuntimeException error) {
            rejectStart(CastErrors.PROJECTION_UNAVAILABLE, "getMediaProjection rejected");
        }
    }

    private void releaseProjection() {
        VirtualDisplay display = virtualDisplay;
        virtualDisplay = null;
        if (display != null) {
            try { display.release(); } catch (RuntimeException ignored) { }
        }
        MediaProjection current = projection;
        projection = null;
        projectionReady = false;
        projectionReceipt = 0L;
        displayCreated = false;
        MediaProjection.Callback callback = projectionCallback;
        projectionCallback = null;
        if (current != null) {
            if (callback != null) {
                try { current.unregisterCallback(callback); } catch (RuntimeException ignored) { }
            }
            try {
                current.stop();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void rejectStart(String code, String detail) {
        mainHandler.removeCallbacks(projectionIdleTask);
        mainHandler.removeCallbacks(retryTask);
        sessionActive = false;
        sessionSerial.incrementAndGet();
        teardown();
        releaseProjection();
        setPhase(PHASE_FAILED, code);
        emitError(code, detail);
        stopForegroundCompat();
        stopSelf();
    }

    /* ================= 会话启动 ================= */

    private void handleStart(Intent intent) {
        handleStart(intent, null);
    }

    private void handleStart(Intent intent, java.util.function.BooleanSupplier ownerGuard) {
        if (sessionActive) {
            emitError(CastErrors.SESSION_ACTIVE, "session already running");
            return;
        }
        JSONObject options;
        try {
            String raw = intent.getStringExtra(EXTRA_OPTIONS);
            options = raw == null ? new JSONObject() : new JSONObject(raw);
        } catch (Exception error) {
            rejectStart(CastErrors.BRIDGE_BAD_JSON, "invalid options");
            return;
        }
        JSONObject profileJson = options.optJSONObject("profile");
        CastProfile parsed;
        try {
            parsed = profileJson == null ? null : CastProfile.fromJson(profileJson);
        } catch (Exception error) {
            rejectStart(CastErrors.QR_INVALID, "invalid profile");
            return;
        }
        boolean requireConnectedTarget = options.optBoolean("requireConnectedTarget", false);
        if (requireConnectedTarget && (ownerGuard == null || !ownerIsCurrent(ownerGuard))) {
            rejectStart(CastErrors.SECURITY_ERROR, "cast owner changed");
            return;
        }
        if (parsed == null && (requireConnectedTarget || CastP2pLink.connectedWifiRoute(this, null) == null)) {
            rejectStart(CastErrors.VEHICLE_STATUS_UNAVAILABLE, "connect vehicle Wi-Fi or pair first");
            return;
        }
        String requestedSource = options.optString("captureSource", "screen");
        if (!"screen".equals(requestedSource)) {
            // 只实现了整屏采集；theme 渲染器不在本仓库范围（CAST.md 的 theme 是 Motexa 自有渲染）
            rejectStart(CastErrors.CAPTURE_SOURCE_UNSUPPORTED, "unsupported capture source");
            return;
        }
        String requestedFormat = options.optString("frameFormat", "traditional");
        if (!"traditional".equals(requestedFormat) && !"extended".equals(requestedFormat)) {
            rejectStart(CastErrors.UNSUPPORTED_FRAME_FORMAT, "unsupported frame format");
            return;
        }
        if (projection == null) {
            // 与 Motexa 一致：没有屏幕录制授权就不起传输（r1.p1 的 waiting-projection）
            rejectStart(CastErrors.PROJECTION_PERMISSION_REQUIRED, "call requestProjection first");
            return;
        }

        journalScope = applicationScope(this, "cast-session-" + java.util.UUID.randomUUID());
        journalEpoch = appLogDiagnosticsEpoch();
        lastJournalProgressAt = 0;
        recordRun("session-request", payload("captureSource", requestedSource, "frameFormat", requestedFormat));
        profile = parsed;
        captureSource = requestedSource;
        frameFormat = requestedFormat;
        String requestedTier = options.optString("tier", "");
        automaticTier = !CastTiers.isKnownTier(requestedTier);
        enhancedRequest = false;
        if (!automaticTier) {
            tier = requestedTier;
        } else {
            // 页面没指定就吃“上次学到的档位”，避免每次从 performance 重新试错
            tier = loadLearnedTier(parsed == null ? null : parsed.p2pMac, false);
        }
        learnedTier = tier;
        learnedThisSession = false;
        caps = CastTiers.Caps.fromJson(options);
        chipset = options.optString("chipset", CastTiers.detectChipset());
        retries = 0;
        plan = null;
        sentFramesTotal = 0;
        sentBytesTotal = 0;
        keyframesTotal = 0;
        emptyPullsTotal = 0;
        droppedFramesTotal = 0;
        attemptBaseSentFrames = 0;
        castingStartedAt = 0;
        startedAt = System.currentTimeMillis();

        mainHandler.removeCallbacks(projectionIdleTask);
        sessionId = sessionSerial.incrementAndGet();
        transportSerial.incrementAndGet();
        endingMedia.set(false);
        ownerCurrent = ownerGuard;
        sessionActive = true;
        if (ownerGuard != null) mainHandler.postDelayed(ownerCheck, 1000L);
        if (!startForegroundCompat(buildNotification("正在连接车机"))) {
            rejectStart(CastErrors.SECURITY_ERROR, "foreground rejected");
            return;
        }
        recordRun("session-start", payload("frameFormat", frameFormat, "captureSource", captureSource,
            "tier", tier, "profilePresent", profile != null));
        setPhase(PHASE_PROVISIONING, "");

        final long sid = sessionId;
        final DiagnosticRun diagnosticRun = new DiagnosticRun(journalScope, journalEpoch);
        CastP2pLink link = new CastP2pLink(this, new CastP2pLink.Callback() {
            @Override public void onPhase(String next, String reason) {
                postSession(sid, () -> CastService.this.onPhase(next, reason));
            }
            @Override public void onError(String code, String detail) {
                postSession(sid, () -> fail(code, detail));
            }
            @Override public void onProbed(String host, long elapsed) {
                postSession(sid, () -> CastService.this.onProbed(host, elapsed));
            }
            @Override public void onListenersReady() {
                postSession(sid, () -> CastService.this.onListenersReady());
            }
            @Override public void onSocket(int port, Socket socket) {
                mainHandler.post(() -> {
                    if (!currentSession(sid)) { closeSocket(socket); return; }
                    CastService.this.onSocket(port, socket);
                });
            }
            @Override public void onLog(String event, JSONObject details) { record(diagnosticRun, event, details); }
        }, sessionSerial);
        p2p = link;
        if (requireConnectedTarget) link.startOnConnectedWifi(profile, sessionId);
        else link.start(profile, sessionId);
    }

    private boolean currentSession(long sid) {
        return sessionActive && sessionId == sid && sessionSerial.get() == sid && ownerIsCurrent(ownerCurrent);
    }

    private static boolean ownerIsCurrent(java.util.function.BooleanSupplier guard) {
        try { return guard == null || guard.getAsBoolean(); }
        catch (RuntimeException ignored) { return false; }
    }

    private void postSession(long sid, Runnable action) {
        mainHandler.post(() -> { if (currentSession(sid)) action.run(); });
    }

    private <T> T onMain(java.util.concurrent.Callable<T> action, T fallback) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try { return action.call(); } catch (Exception error) { return fallback; }
        }
        java.util.concurrent.FutureTask<T> task = new java.util.concurrent.FutureTask<T>(action);
        mainHandler.post(task);
        try { return task.get(5, TimeUnit.SECONDS); }
        catch (Exception error) { task.cancel(false); return fallback; }
    }

    private static void closeSocket(Socket socket) {
        try { socket.close(); } catch (Exception ignored) { }
    }

    /* ================= 收尾 / 失败 ================= */

    private void stopSession(String reason) {
        recordProgress("session-summary", true);
        boolean wasActive = sessionActive;
        sessionActive = false;
        if (wasActive) {
            setPhase(PHASE_STOPPING, reason);
        }
        sessionSerial.incrementAndGet();
        mainHandler.removeCallbacks(projectionIdleTask);
        mainHandler.removeCallbacks(retryTask);
        teardown();
        releaseProjection();
        if (wasActive) {
            setPhase(PHASE_IDLE, "");
        } else {
            phase = PHASE_IDLE;
            phaseReason = "";
        }
        recordRun("session-stop", payload("reason", reason));
        stopForegroundCompat();
        stopSelf();
    }

    /** 失败：先报错，再收尾（顺序反了页面会先看到 idle 再看到 error）。 */
    private void fail(String code, String detail) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            final long sid = sessionId;
            mainHandler.post(() -> { if (sessionId == sid && sessionActive) fail(code, detail); });
            return;
        }
        if (!sessionActive) return;
        recordProgress("session-summary", true);
        sessionActive = false;
        mainHandler.removeCallbacks(projectionIdleTask);
        mainHandler.removeCallbacks(retryTask);
        setPhase(PHASE_FAILED, code);
        emitError(code, detail);
        sessionSerial.incrementAndGet();
        teardown();
        releaseProjection();
        stopForegroundCompat();
        stopSelf();
    }

    /** 关闭 socket → 停编码器；可重复调用。 */
    private void teardown() {
        mainHandler.removeCallbacks(ownerCheck);
        ownerCurrent = null;
        transportSerial.incrementAndGet();
        mainHandler.removeCallbacks(mediaLostTask);
        CastP2pLink link = p2p;
        p2p = null;
        if (link != null) {
            try {
                link.stop();
            } catch (RuntimeException error) {
                Log.w(TAG, "p2p stop: " + error);
            }
        }
        if (virtualDisplay != null) {
            try { virtualDisplay.setSurface(null); } catch (RuntimeException ignored) { }
        }
        CastEncoder currentEncoder = encoder;
        encoder = null;
        if (currentEncoder != null) {
            try {
                currentEncoder.stop();
            } catch (RuntimeException error) {
                Log.w(TAG, "encoder stop: " + error);
            }
        }
        controlChannel = null;
        mediaChannel = null;
        framePuller = null;
        plan = null;
        castingStartedAt = 0;
    }

    /* ================= 状态机（CAST.md §9） ================= */

    /**
     * 是否允许流转。
     *
     * <p>规则（与 {@code sdk/vehicle-cast.js} canCastTransition 一致）：
     * <ul>
     *   <li>{@code failed/stopping/idle} 从任何活动态都能进；</li>
     *   <li>{@code adapting} 只从 casting 进，出到 casting；</li>
     *   <li>其余按序号只进不退（页面中途打开时的向前跳是合法的）。</li>
     * </ul>
     */
    static boolean canTransition(String from, String to) {
        if (to == null || to.equals(from)) {
            return true;
        }
        if (PHASE_FAILED.equals(to) || PHASE_STOPPING.equals(to) || PHASE_IDLE.equals(to)) {
            return true;
        }
        if (PHASE_FAILED.equals(from)) {
            return PHASE_PROVISIONING.equals(to);
        }
        if (PHASE_ADAPTING.equals(to)) {
            return PHASE_CASTING.equals(from) || PHASE_ADAPTING.equals(from);
        }
        // adapting 不在 PHASE_ORDER 里（它不是正常前进方向上的阶段），所以必须显式
        // 放行 adapting → casting：降档重试成功后 setPhase(CASTING) 走的就是这一步。
        // 少了这一条，rankOf(adapting) = -1 会把状态永久钉在 adapting，画面永远起不来。
        if (PHASE_ADAPTING.equals(from)) {
            return PHASE_CASTING.equals(to) || PHASE_ADAPTING.equals(to);
        }
        int fromRank = rankOf(from);
        int toRank = rankOf(to);
        if (fromRank < 0 || toRank < 0) {
            return false;
        }
        return toRank >= fromRank;
    }

    private static int rankOf(String phase) {
        for (int i = 0; i < PHASE_ORDER.length; i++) {
            if (PHASE_ORDER[i].equals(phase)) {
                return i;
            }
        }
        return -1;
    }

    private void setPhase(String next, String reason) {
        String current = phase;
        if (next == null || next.equals(current)) {
            phaseReason = reason == null ? "" : reason;
            emitStatus();
            return;
        }
        if (!canTransition(current, next)) {
            recordRun("phase-rejected", payload("from", current, "to", next));
            return;
        }
        phase = next;
        phaseReason = reason == null ? "" : reason;
        if (PHASE_CASTING.equals(next)) {
            castingStartedAt = System.currentTimeMillis();
        }
        if (PHASE_FAILED.equals(next) || PHASE_IDLE.equals(next)) {
            castingStartedAt = 0;
        }
        recordRun("phase", payload("from", current, "to", next, "reason", phaseReason));
        updateNotification();
        emitStatus();
    }

    /* ================= P2P 回调 ================= */

    @Override
    public void onPhase(String nextPhase, String reason) {
        String normalized = normalizePhase(nextPhase);
        if (normalized == null) {
            record("phase-ignored", payload("phase", String.valueOf(nextPhase)));
            return;
        }
        // 降档重试期间会重新跑 “探测 → 开监听”，但对外阶段应该一直是 adapting，
        // 否则页面状态机（只进不退）会把 handshaking/ready 当成非法回退丢掉。
        if (PHASE_ADAPTING.equals(phase)
                && (PHASE_PROVISIONING.equals(normalized) || PHASE_HANDSHAKING.equals(normalized)
                || PHASE_READY.equals(normalized))) {
            record("phase-suppressed", payload("to", normalized));
            return;
        }
        setPhase(normalized, reason);
    }

    /**
     * 把 Motexa 的阶段词映射成本仓词表（CAST.md §9）。
     *
     * <p>Motexa 有 {@code connecting / hotspot-monitor / waiting-projection / stopped}
     * 这些我们没有的阶段；直接透传会让页面状态机（只认 9 个词）拒绝整条事件。
     */
    static String normalizePhase(String raw) {
        if (raw == null) {
            return null;
        }
        if (PHASE_IDLE.equals(raw) || PHASE_PROVISIONING.equals(raw)
                || PHASE_HANDSHAKING.equals(raw) || PHASE_READY.equals(raw)
                || PHASE_CASTING.equals(raw) || PHASE_ADAPTING.equals(raw)
                || PHASE_STOPPING.equals(raw) || PHASE_FAILED.equals(raw)) {
            return raw;
        }
        if ("stopped".equals(raw)) {
            return PHASE_IDLE;
        }
        if ("connecting".equals(raw) || "hotspot-monitor".equals(raw)
                || "waiting-projection".equals(raw)) {
            return PHASE_PROVISIONING;
        }
        return null;
    }

    @Override
    public void onError(String code, String detail) {
        fail(code, detail);
    }

    @Override
    public void onProbed(String goAddress, long elapsedMs) {
        record("status-probe-ok", payload("host", goAddress, "elapsedMs", elapsedMs));
    }

    @Override
    public void onListenersReady() {
        record("listeners-ready", new JSONObject());
    }

    @Override
    public void onSocket(final int port, final Socket socket) {
        if (!sessionActive) { closeSocket(socket); return; }
        final long sid = sessionId;
        final long transport = transportSerial.get();
        switch (port) {
            case CastWire.PORT_CONTROL: {
                if (controlChannel != null) controlChannel.closeQuietly("replaced");
                final CastControlChannel channel = new CastControlChannel(this, new CastControlChannel.Listener() {
                    @Override public void onStartSignal() { postSession(sid, () -> CastService.this.onStartSignal()); }
                    @Override public void onClientInfoAnswered(boolean ok) { postSession(sid, () -> CastService.this.onClientInfoAnswered(ok)); }
                    @Override public void onSerialChecked(String sn, String set) { postSession(sid, () -> CastService.this.onSerialChecked(sn, set)); }
                    @Override public void onFrame(String direction, int code, int bytes) { CastService.this.onFrame(direction, code, bytes); }
                    @Override public void onControlClosed(String reason) { postSession(sid, () -> CastService.this.onControlClosed(reason)); }
                }, transportSerial);
                controlChannel = channel;
                submit(new Runnable() {
                    @Override
                    public void run() {
                        channel.serve(socket, transport);
                    }
                });
                return;
            }
            case CastWire.PORT_MEDIA: {
                if (mediaChannel != null) mediaChannel.closeQuietly("replaced");
                final CastMediaChannel[] holder = new CastMediaChannel[1];
                final CastMediaChannel channel = new CastMediaChannel(new CastMediaChannel.Host() {
                    private boolean current() { return currentSession(sid) && transportSerial.get() == transport && mediaChannel == holder[0]; }
                    @Override public CastTiers.Plan onConfigure(CastWire.CaptureConfig config) {
                        return onMain(() -> current() ? CastService.this.onConfigure(config) : null, null);
                    }
                    @Override public boolean onStartCasting() {
                        return onMain(() -> current() && CastService.this.onStartCasting(), false);
                    }
                    @Override public CastTiers.Plan currentPlan() {
                        return onMain(() -> current() ? CastService.this.currentPlan() : null, null);
                    }
                    @Override public boolean wantsExtendedFrames() { return CastService.this.wantsExtendedFrames(); }
                    @Override public void onFrame(String direction, int code, int bytes) { if (current()) CastService.this.onFrame(direction, code, bytes); }
                    @Override public void onMediaClosed(String reason) {
                        mainHandler.post(() -> {
                            if (current()) {
                                mediaChannel = null;
                                CastService.this.onMediaClosed(reason);
                            }
                        });
                    }
                }, transportSerial);
                holder[0] = channel;
                mediaChannel = channel;
                submit(new Runnable() {
                    @Override
                    public void run() {
                        channel.serve(socket, transport);
                    }
                });
                return;
            }
            case CastWire.PORT_DATA: {
                // 10920 只服务最新一条连接：新连接进来就关掉旧的（CAST.md §3.1）
                CastFramePuller previous = framePuller;
                if (previous != null) {
                    previous.closeQuietly("replaced");
                }
                final CastFramePuller[] holder = new CastFramePuller[1];
                final CastFramePuller puller = new CastFramePuller(new CastFramePuller.Host() {
                    private boolean current() { return currentSession(sid) && transportSerial.get() == transport && framePuller == holder[0]; }
                    @Override public boolean isCasting() { return current() && CastService.this.isCasting(); }
                    @Override public CastEncoder.Frame pollFrame(long timeout) {
                        if (!current()) return null;
                        CastEncoder.Frame frame = CastService.this.pollFrame(timeout);
                        return current() ? frame : null;
                    }
                    @Override public void requestKeyFrame() { if (current()) CastService.this.requestKeyFrame(); }
                    @Override public void onFrameSent(int bytes, boolean key) { postSession(sid, () -> { if (current()) CastService.this.onFrameSent(bytes, key); }); }
                    @Override public void onEmptyPull() { if (current()) CastService.this.onEmptyPull(); }
                    @Override public void onDataClosed(String reason) {
                        mainHandler.post(() -> {
                            if (current()) {
                                framePuller = null;
                                CastService.this.onDataClosed(reason);
                            }
                        });
                    }
                }, transportSerial);
                holder[0] = puller;
                // 先把 extended 决定下来，避免第一帧就带错格式
                CastTiers.Plan current = plan;
                puller.setExtended("extended".equals(frameFormat) && current != null && current.extended);
                // 新连接尚未见过任何参考帧，不能消费旧连接遗留的 P 帧。
                CastEncoder currentEncoder = encoder;
                if (currentEncoder != null) currentEncoder.resetForNewConsumer();
                framePuller = puller;
                submit(new Runnable() {
                    @Override
                    public void run() {
                        puller.serve(socket, transport);
                    }
                });
                return;
            }
            default:
                Log.w(TAG, "unexpected port: " + port);
        }
    }

    @Override
    public void onLog(String event, JSONObject payload) {
        recordRun(event, payload);
    }

    private void submit(Runnable task) {
        final DiagnosticRun diagnosticRun = new DiagnosticRun(journalScope, journalEpoch);
        try {
            workers.execute(() -> {
                DiagnosticRun previous = DIAGNOSTIC_RUN.get();
                DIAGNOSTIC_RUN.set(diagnosticRun);
                try { task.run(); }
                finally { if (previous == null) DIAGNOSTIC_RUN.remove(); else DIAGNOSTIC_RUN.set(previous); }
            });
        } catch (RejectedExecutionException error) {
            Log.w(TAG, "worker rejected: " + error);
        }
    }

    /* ================= 控制通道回调 ================= */

    @Override
    public void onStartSignal() {
        record("start-signal", new JSONObject());
    }

    @Override
    public void onClientInfoAnswered(boolean ok) {
        record("client-info-answered", payload("ok", ok));
    }

    @Override
    public void onSerialChecked(String sn, String clientSet) {
        record("serial-checked", payload("sn", CastProfile.maskSecret(sn, 4),
                "clientSet", clientSet));
    }

    @Override
    public void onFrame(String direction, int code, int bytes) {
        // 心跳等高频帧不进诊断环形缓冲，避免把有用的信息挤掉；只统计
        if (code != CastWire.CMD_HEARTBEAT_A && code != CastWire.CMD_HEARTBEAT_B
                && code != CastWire.CMD_HEARTBEAT_A_REPLY && code != CastWire.CMD_HEARTBEAT_B_REPLY
                && code != CastWire.CMD_PULL_FRAME) {
            record("frame", payload("direction", direction, "code", code, "bytes", bytes));
        }
    }

    @Override
    public void onControlClosed(String reason) {
        record("control-closed", payload("reason", reason));
    }

    /* ================= 媒体通道 Host ================= */

    @Override
    public CastTiers.Plan onConfigure(CastWire.CaptureConfig config) {
        if (config.encoder != CastWire.CODEC_AVC) {
            fail(CastErrors.MEDIA_CODEC_UNSUPPORTED, "requested codec=" + config.encoder);
            return null;
        }
        // 已推流后重复 16 不能改已发布的尺寸/帧格式，重复 112 同样只回确认。
        if (encoder != null && encoder.isRunning() && plan != null) return plan;
        boolean enhanced = config.supportsEnhancedPerformance();
        if (automaticTier && retries == 0 && enhancedRequest != enhanced) {
            CastProfile current = profile;
            tier = loadLearnedTier(current == null ? null : current.p2pMac, enhanced);
            learnedTier = tier;
        }
        enhancedRequest = enhanced;
        CastTiers.Plan computed = CastTiers.plan(config, tier, chipset, caps);
        plan = computed;
        boolean extendedAck = wantsExtendedFrames() && config.extended;
        CastFramePuller puller = framePuller;
        if (puller != null) {
            puller.setExtended(extendedAck);
        }
        JSONObject details = computed.toJson();
        put(details, "requestedWidth", config.width);
        put(details, "requestedHeight", config.height);
        put(details, "requestedFps", config.fps);
        put(details, "requestedBitrate", config.bitrate);
        put(details, "extendedAck", extendedAck);
        record("media-capture-configured", details);
        return computed;
    }

    @Override
    public boolean onStartCasting() {
        if (!sessionActive) return false;
        if (encoder != null && encoder.isRunning()) return true;
        // 用 currentPlan()：车机没发命令 16 就 112 时它会补一份兜底配置
        CastTiers.Plan current = currentPlan();
        if (current == null) {
            // 只 return false 的话，10921 通道会按“编码器不可用”静默断链；
            // CastService.onMediaClosed 在非 casting 阶段直接返回，页面会永远停在 ready。
            fail(CastErrors.ENCODER_UNAVAILABLE, "no capture plan");
            return false;
        }
        if (projection == null) {
            // 同理：以前只 emitError 不改状态，2 秒一次的 getStatus 又把它覆盖回 ready，
            // 页面看到的是“报过错但还显示等待车机开始投屏”。
            fail(CastErrors.PROJECTION_PERMISSION_REQUIRED, "projection lost before start");
            return false;
        }
        final long sid = sessionId;
        final long transport = transportSerial.get();
        CastEncoder created = new CastEncoder(new CastEncoder.Listener() {
            @Override public void onFormatChanged(int w, int h, String name, String mode) { postSession(sid, () -> CastService.this.onFormatChanged(w, h, name, mode)); }
            @Override public void onFramesDropped(int count) { if (transportSerial.get() == transport) CastService.this.onFramesDropped(count); }
            @Override public void onFirstKeyFrame() { postSession(sid, () -> CastService.this.onFirstKeyFrame()); }
            @Override public void onFatal(String code, String detail) { postSession(sid, () -> { if (transportSerial.get() == transport) fail(code, detail); }); }
            @Override public void onProjectionStopped() { }
        });
        if (!created.start(current)) { created.stop(); return false; }
        try {
            if (virtualDisplay == null) {
                // API34 一次授权只能创建一次 VD；失败也不隐式拿旧 token 重试。
                if (displayCreated) throw new SecurityException("projection display already consumed");
                displayCreated = true;
                virtualDisplay = projection.createVirtualDisplay("ZeehoCastCapture", current.width,
                        current.height, CastEncoder.VIRTUAL_DISPLAY_DPI, CastEncoder.VIRTUAL_DISPLAY_FLAGS,
                        created.getInputSurface(), null, mainHandler);
                if (virtualDisplay == null) throw new IllegalStateException("virtual display is null");
            } else {
                virtualDisplay.resize(current.width, current.height, CastEncoder.VIRTUAL_DISPLAY_DPI);
                virtualDisplay.setSurface(created.getInputSurface());
            }
        } catch (RuntimeException error) {
            created.stop();
            fail(CastErrors.PROJECTION_UNAVAILABLE, "capture rejected; request new screen consent");
            return false;
        }
        encoder = created;
        attemptBaseSentFrames = sentFramesTotal;
        endingMedia.set(false);
        CastFramePuller puller = framePuller;
        if (puller != null) {
            puller.setCastingTimeout();
        }
        if (!startForegroundCompat(buildNotification("投屏中 · " + current.width + "×" + current.height))) {
            fail(CastErrors.SECURITY_ERROR, "foreground rejected during capture");
            return false;
        }
        setPhase(PHASE_CASTING, "");
        return true;
    }

    /**
     * 当前档位规划。
     *
     * <p>车机可能不发命令 16 就直接 112；按 r1.A0 的兜底配置补一份
     * {@code 1024x600 / fps 0 / encoder 2 / 2 MiB / extended false}，否则会因为“没配置”直接失败。
     */
    @Override
    public CastTiers.Plan currentPlan() {
        CastTiers.Plan current = plan;
        if (current != null) {
            return current;
        }
        CastWire.CaptureConfig fallback = new CastWire.CaptureConfig(1024, 600, 0,
                CastWire.CODEC_AVC, CastWire.DEFAULT_BITRATE, false);
        CastTiers.Plan computed = CastTiers.plan(fallback, tier, chipset, caps);
        plan = computed;
        record("media-config-fallback", computed.toJson());
        return computed;
    }

    @Override
    public boolean wantsExtendedFrames() {
        return "extended".equals(frameFormat);
    }

    @Override
    public void onMediaClosed(String reason) {
        record("media-closed", payload("reason", reason));
        if (sessionActive && CastErrors.MEDIA_CODEC_UNSUPPORTED.equals(reason)) {
            fail(CastErrors.MEDIA_CODEC_UNSUPPORTED, "receiver requested an unsupported codec");
            return;
        }
        if ("replaced".equals(reason)) {
            // 同端口来了新连接，旧通道被我们主动关掉：不是车机离开。
            return;
        }
        if (PHASE_CASTING.equals(phase)) {
            handleMediaEnded(reason);
            return;
        }
        // READY 阶段 10921 是车机发命令 16/112 的唯一入口，一旦真的断了（不是被替换），
        // 这个会话再也不可能开始推流。以前这里直接返回，服务会一直停在 ready 并挂着
        // 前台通知，直到用户手动停止——属于“看起来还在等”的静默挂死。
        // 给 5 秒宽限：车机重连会先关旧连接再开新连接，瞬时为空是正常现象。
        if (sessionActive && PHASE_READY.equals(phase)) {
            mainHandler.removeCallbacks(mediaLostTask);
            mainHandler.postDelayed(mediaLostTask, MEDIA_LOST_GRACE_MS);
        }
    }

    /** 10921 在 READY 阶段消失超过宽限期：会话已不可能成功，如实失败。 */
    private final Runnable mediaLostTask = new Runnable() {
        @Override
        public void run() {
            if (sessionActive && PHASE_READY.equals(phase) && mediaChannel == null) {
                fail(CastErrors.VEHICLE_DISCONNECTED, "media channel closed before start");
            }
        }
    };

    /* ================= 数据通道 Host ================= */

    @Override
    public boolean isCasting() {
        return PHASE_CASTING.equals(phase) && encoder != null;
    }

    @Override
    public CastEncoder.Frame pollFrame(long timeoutMs) {
        CastEncoder current = encoder;
        return current == null ? null : current.pollFrame(timeoutMs);
    }

    @Override
    public void requestKeyFrame() {
        CastEncoder current = encoder;
        if (current != null) {
            current.requestKeyFrame();
        }
    }

    @Override
    public void onFrameSent(int totalBytes, boolean keyframe) {
        sentFramesTotal++;
        CastP2pLink link = p2p;
        if (link != null && sentFramesTotal == attemptBaseSentFrames + 1) link.markStreaming();
        sentBytesTotal += totalBytes;
        if (keyframe) {
            keyframesTotal++;
        }
        maybeLearnTier();
        recordProgress("frames-progress", false);
    }

    /** 帧信息只做一分钟聚合和收尾摘要；逐帧日志会拖慢编码/IO 并淹没有用事件。 */
    private void recordProgress(String event, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && lastJournalProgressAt > 0 && now - lastJournalProgressAt < JOURNAL_PROGRESS_MS) return;
        if (startedAt <= 0) return;
        lastJournalProgressAt = now;
        JSONObject details = payload("sentFrames", sentFramesTotal, "sentBytes", sentBytesTotal,
            "keyframes", keyframesTotal, "emptyPulls", emptyPullsTotal);
        put(details, "droppedFrames", droppedFramesTotal);
        put(details, "elapsedMs", Math.max(0, now - startedAt));
        put(details, "tier", tier); put(details, "retries", retries);
        recordRun(event, details);
    }

    /**
     * 档位学习（p.b → o1）：跑满 15 s 且发过 ≥150 帧，就把当前档位记成这台车的首选。
     *
     * <p>只写本地偏好，不改变当前会话；下次 start 没指定 tier 时会用它。
     */
    private void maybeLearnTier() {
        if (learnedThisSession || castingStartedAt == 0) {
            return;
        }
        long elapsed = System.currentTimeMillis() - castingStartedAt;
        long sent = Math.max(0L, sentFramesTotal - attemptBaseSentFrames);
        if (!CastTiers.shouldLearnTier(elapsed, (int) sent, false)) {
            return;
        }
        learnedThisSession = true;
        learnedTier = tier;
        CastProfile current = profile;
        if (current != null) {
            saveLearnedTier(current.p2pMac, enhancedRequest, tier);
        }
        record("compatibility-learned", payload("compatibilityTier", tier,
                "elapsedMs", elapsed, "sentFrames", sent));
    }

    @Override
    public void onEmptyPull() {
        emptyPullsTotal++;
    }

    @Override
    public void onDataClosed(String reason) {
        record("data-closed", payload("reason", reason));
        if ("replaced".equals(reason)) {
            // 车机重连：旧连接被我们主动关掉，不代表会话结束
            return;
        }
        if (!PHASE_CASTING.equals(phase)) {
            return;
        }
        handleMediaEnded("data:" + reason);
    }

    /* ================= 媒体会话结束 / 降档（CAST.md §8） ================= */

    /**
     * 媒体通道断了：能降档就降档重试，否则失败。
     *
     * <p>仅本次出过帧且 15 秒内早断、有下一档时降档；稳定后断开不猜成解码不兼容。
     */
    private void handleMediaEnded(String reason) {
        if (!endingMedia.compareAndSet(false, true)) {
            // 已经在一个结束流程里（关 socket 会触发别的通道回调），不重复降档
            return;
        }
        long elapsed = castingStartedAt == 0 ? 0L
                : Math.max(0L, System.currentTimeMillis() - castingStartedAt);
        long sentThisAttempt = Math.max(0L, sentFramesTotal - attemptBaseSentFrames);
        CastP2pLink link = p2p;

        if (link != null && link.isRunning()
                && CastTiers.shouldDowngrade(tier, retries, elapsed, (int) sentThisAttempt, false)) {
            String next = CastTiers.nextTier(tier);
            if (next != null) {
                retries++;
                tier = next;
                transportSerial.incrementAndGet();
                if (virtualDisplay != null) {
                    try { virtualDisplay.setSurface(null); }
                    catch (RuntimeException error) {
                        fail(CastErrors.PROJECTION_UNAVAILABLE, "detach rejected; request new screen consent");
                        return;
                    }
                }
                CastEncoder currentEncoder = encoder;
                encoder = null;
                if (currentEncoder != null) {
                    currentEncoder.stop();
                }
                link.closeAcceptedSockets();
                link.closeListeners();
                controlChannel = null;
                mediaChannel = null;
                framePuller = null;
                plan = null;
                castingStartedAt = 0;
                setPhase(PHASE_ADAPTING, reason);
                record("compatibility-retry-scheduled",
                        payload("compatibilityTier", tier, "retryCount", retries, "reason", reason));
                mainHandler.removeCallbacks(retryTask);
                mainHandler.postDelayed(retryTask, RETRY_DELAY_MS);
                return;
            }
        }
        // 有帧却断、且已经没有重试空间 → 判定“降到底仍不兼容”；否则就是普通断开
        boolean canRetry = CastTiers.nextTier(tier) != null && retries < CastTiers.MAX_RETRIES;
        fail(sentThisAttempt > 0 && !canRetry
                        ? CastErrors.MEDIA_INCOMPATIBLE_AFTER_FALLBACK
                        : CastErrors.VEHICLE_DISCONNECTED,
                reason);
    }

    /* ================= 编码器回调 ================= */

    @Override
    public void onFormatChanged(int width, int height, String codecName, String bitrateMode) {
        record("encoder-format", payload("width", width, "height", height,
                "encoderName", codecName, "bitrateMode", bitrateMode));
    }

    @Override
    public void onFramesDropped(int dropped) {
        droppedFramesTotal += dropped;
    }

    @Override
    public void onFirstKeyFrame() {
        record("encoder-key-frame", new JSONObject());
    }

    @Override
    public void onFatal(String code, String detail) {
        fail(code, detail);
    }

    @Override
    public void onProjectionStopped() {
        if (projectionStopReported || !sessionActive) {
            return;
        }
        projectionStopReported = true;
        fail(CastErrors.PROJECTION_STOPPED, "media projection stopped");
    }

    /* ================= 状态 / 诊断（给桥） ================= */

    private String loadLearnedTier(String p2pMac, boolean enhanced) {
        if (p2pMac == null || p2pMac.length() == 0) {
            return CastTiers.DEFAULT_TIER;
        }
        SharedPreferences preferences =
                getSharedPreferences(PREFS_LEARNED, Context.MODE_PRIVATE);
        String stored = preferences.getString(enhanced ? p2pMac + ":60fps" : p2pMac, "");
        return CastTiers.isKnownTier(stored) ? stored : CastTiers.DEFAULT_TIER;
    }

    private void saveLearnedTier(String p2pMac, boolean enhanced, String learned) {
        if (p2pMac == null || p2pMac.length() == 0 || !CastTiers.isKnownTier(learned)) {
            return;
        }
        try {
            getSharedPreferences(PREFS_LEARNED, Context.MODE_PRIVATE)
                    .edit().putString(enhanced ? p2pMac + ":60fps" : p2pMac, learned).apply();
        } catch (RuntimeException error) {
            Log.w(TAG, "saveLearnedTier: " + error);
        }
    }

    /** 当前状态快照；服务没起来时返回 idle。字段名与 JS applyStatus 对齐。 */
    public static JSONObject statusSnapshot() {
        CastService current = instance;
        if (current == null) {
            JSONObject idle = new JSONObject();
            put(idle, "ok", true);
            put(idle, "phase", PHASE_IDLE);
            put(idle, "reason", "");
            put(idle, "casting", false);
            put(idle, "vehicleConnected", false);
            put(idle, "sessionActive", false);
            put(idle, "projectionReady", false);
            put(idle, "captureSource", "screen");
            put(idle, "frameFormat", "traditional");
            put(idle, "compatibilityTier", CastTiers.DEFAULT_TIER);
            put(idle, "compatibilityRetryCount", 0);
            put(idle, "stats", emptyStats());
            return idle;
        }
        return current.buildStatus();
    }

    private JSONObject buildStatus() {
        JSONObject status = new JSONObject();
        CastEncoder currentEncoder = encoder;
        CastP2pLink link = p2p;
        CastTiers.Plan currentPlan = plan;
        long elapsed = castingStartedAt == 0 ? 0L
                : Math.max(0L, System.currentTimeMillis() - castingStartedAt);
        long sentThisAttempt = Math.max(0L, sentFramesTotal - attemptBaseSentFrames);

        put(status, "ok", true);
        put(status, "phase", phase);
        put(status, "reason", phaseReason);
        put(status, "casting", PHASE_CASTING.equals(phase));
        put(status, "vehicleConnected", link != null && link.isRunning());
        put(status, "projectionReady", projectionReady);
        put(status, "captureSource", captureSource);
        put(status, "frameFormat", frameFormat);
        put(status, "compatibilityTier", tier);
        put(status, "compatibilityRetryCount", retries);
        put(status, "learnedCompatibilityTier", learnedTier);
        put(status, "sessionActive", sessionActive);
        put(status, "elapsedMs", elapsed);
        put(status, "p2p", payload("groupOwnerAddress",
                link == null || link.getGoAddress() == null ? "" : link.getGoAddress()));

        JSONObject stats = new JSONObject();
        put(stats, "sentFrames", sentFramesTotal);
        put(stats, "sentBytes", sentBytesTotal);
        put(stats, "keyframes", keyframesTotal);
        put(stats, "emptyPulls", emptyPullsTotal);
        put(stats, "droppedFrames", droppedFramesTotal);
        put(stats, "fps", estimateFps(elapsed, sentThisAttempt));
        put(status, "stats", stats);

        JSONObject encoderJson = new JSONObject();
        put(encoderJson, "running", currentEncoder != null && currentEncoder.isRunning());
        put(encoderJson, "encoderName", currentEncoder == null ? "" : currentEncoder.getCodecName());
        put(encoderJson, "bitrateMode", currentEncoder == null ? "" : currentEncoder.getBitrateMode());
        put(encoderJson, "queuedFrames", currentEncoder == null ? 0 : currentEncoder.getQueuedFrames());
        put(encoderJson, "parameterSetsReady",
                currentEncoder != null && currentEncoder.hasParameterSets());
        put(encoderJson, "framesProduced", currentEncoder == null ? 0 : currentEncoder.getFramesProduced());
        if (currentPlan != null) {
            put(encoderJson, "plan", currentPlan.toJson());
        }
        put(status, "encoder", encoderJson);
        return status;
    }

    private static JSONObject emptyStats() {
        JSONObject stats = new JSONObject();
        put(stats, "sentFrames", 0);
        put(stats, "sentBytes", 0);
        put(stats, "keyframes", 0);
        put(stats, "emptyPulls", 0);
        put(stats, "droppedFrames", 0);
        put(stats, "fps", 0);
        return stats;
    }

    /** 本次尝试的平均帧率（保留一位小数）；不做滑动窗口，诊断够用。 */
    private static double estimateFps(long elapsedMs, long frames) {
        if (elapsedMs <= 0 || frames <= 0) {
            return 0d;
        }
        double fps = frames * 1000d / elapsedMs;
        return Math.round(fps * 10d) / 10d;
    }

    /** 诊断条目（已打码）。 */
    public static JSONArray diagnostics(int limit) {
        int max = limit <= 0 ? DIAGNOSTIC_LIMIT : Math.min(limit, DIAGNOSTIC_LIMIT);
        JSONArray out = new JSONArray();
        synchronized (DIAGNOSTIC_LOCK) {
            int skip = Math.max(0, DIAGNOSTICS.size() - max);
            int index = 0;
            for (JSONObject item : DIAGNOSTICS) {
                if (index++ < skip) {
                    continue;
                }
                out.put(item);
            }
        }
        return out;
    }

    /** 记一条诊断；先结构脱敏再遮蔽任意文本，帧/关键帧只计数不逐帧刷应用日志。 */
    public static void record(String event, JSONObject details) {
        DiagnosticRun run = DIAGNOSTIC_RUN.get();
        CastService current = instance;
        if (run == null && current != null) run = new DiagnosticRun(current.journalScope, current.journalEpoch);
        if (run == null) {
            synchronized (DIAGNOSTIC_LOCK) { run = new DiagnosticRun(null, diagnosticEpoch); }
        }
        record(run, event, details);
    }

    public static long appLogDiagnosticsEpoch() {
        synchronized (DIAGNOSTIC_LOCK) { return diagnosticEpoch; }
    }

    public static void record(AppLog.Scope scope, long epoch, String event, JSONObject details) {
        record(new DiagnosticRun(scope, epoch), event, details);
    }

    private void recordRun(String event, JSONObject details) {
        record(new DiagnosticRun(journalScope, journalEpoch), event, details);
    }

    // Export only fixed enum values and known scalar metrics, never arbitrary text or nested bodies.
    private static final java.util.Set<String> SAFE_DIAGNOSTIC_EVENTS = new java.util.HashSet<>(java.util.Arrays.asList(
        "p2p-group-reused", "p2p-discovery-started", "p2p-discovery-failed", "p2p-peer-list", "p2p-connect-requested", "p2p-connect-accepted", "p2p-group-not-formed", "p2p-group-formed", "status-probe", "listener-ready", "socket-rejected", "socket-accepted", "p2p-state-changed", "p2p-connection-changed", "p2p-discovery-changed", "p2p-request-peers-failed", "service-created", "service-destroyed", "service-start-rejected", "projection-ready", "session-request", "session-start", "session-stop", "phase-rejected", "phase", "phase-ignored", "phase-suppressed", "status-probe-ok", "listeners-ready", "start-signal", "client-info-answered", "serial-checked", "frame", "control-closed", "media-capture-configured", "media-config-fallback", "media-closed", "compatibility-learned", "data-closed", "compatibility-retry-scheduled", "encoder-format", "encoder-key-frame", "foreground-rejected", "session-error", "frames-progress", "session-summary", "wifi-auto-requested", "wifi-auto-verified", "wifi-auto-unverified", "wifi-auto-failed",
        "status-route", "status-discovery", "status-connect", "status-request-sent", "status-reply-failed",
        "status-probe-rejected", "listener-bind-failed", "projection-consent-delivered"));
    private static final java.util.Set<String> SAFE_DIAGNOSTIC_VALUES = new java.util.HashSet<>(java.util.Arrays.asList(
        "qr_input_invalid", "qr_version_invalid", "qr_version_unsupported", "connection_mode_unsupported", "pairing_field_missing", "model_id_invalid", "network_name_invalid", "network_credential_invalid", "device_address_missing", "device_address_invalid", "serial_invalid", "qr_invalid", "native_bridge_missing", "bridge_bad_json", "bridge_method_missing", "bridge_timeout", "wifi_permission_denied", "ssid_unknown", "wifi_disabled", "wifi_direct_unsupported", "hotspot_active", "p2p_connect_failed", "p2p_timeout", "vehicle_not_found", "wifi_direct_disabled", "projection_permission_required", "projection_unavailable", "projection_stopped", "vehicle_status_unavailable", "vehicle_status_rejected", "vehicle_disconnected", "listener_port_unavailable", "encoder_unavailable", "media_incompatible_after_fallback", "unsupported_frame_format", "capture_source_unsupported", "media_codec_unsupported", "media_config_invalid", "session_active", "security_error", "internal_error", "idle", "provisioning", "handshaking", "ready", "adapting", "casting", "stopping", "failed", "performance", "balanced", "compatibility", "traditional", "extended", "screen", "wifi", "p2p", "in", "out", "tcp", "connected", "cancelled", "h264", "default", "codec-default", "bitrate-safe", "resolution-safe", "decoder-safe", "lan_tcp", "wifi_direct_tcp",
        "p2p-network", "p2p-interface", "ECONNREFUSED", "ETIMEDOUT", "ENETUNREACH", "EHOSTUNREACH",
        "EADDRINUSE", "EADDRNOTAVAIL", "ECONNRESET", "EPERM", "EACCES", "BindException",
        "ConnectException", "IOException", "SocketException", "EOFException", "SecurityException", "NoRouteToHostException"));
    private static final java.util.Set<String> SAFE_DIAGNOSTIC_METRICS = new java.util.HashSet<>(java.util.Arrays.asList(
        "elapsedMs", "durationMs", "sentFrames", "sentBytes", "keyframes", "emptyPulls", "droppedFrames",
        "retries", "retryCount", "attempt", "peerCount", "port", "code", "reason", "sdk", "width", "height", "fps",
        "bitrate", "bytes", "retry", "delayMs", "status", "httpStatus", "active", "ok", "matched",
        "profilePresent", "wifiDirectEnabled", "connected", "discoveryActive", "timeout",
        "requestedWidth", "requestedHeight", "requestedFps", "requestedBitrate", "extendedAck", "codec", "levelId"));
    private static final java.util.Set<String> SAFE_DIAGNOSTIC_ENUMS = new java.util.HashSet<>(java.util.Arrays.asList(
        "phase", "from", "to", "reason", "code", "error", "tier", "compatibilityTier", "captureSource",
        "frameFormat", "direction", "mode", "state"));

    private static Object sanitizeValue(Object value) throws Exception {
        JSONObject out = new JSONObject();
        if (!(value instanceof JSONObject)) return out;
        JSONObject input = (JSONObject) value;
        java.util.Iterator<String> keys = input.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object scalar = input.opt(key);
            if (SAFE_DIAGNOSTIC_METRICS.contains(key) && (scalar instanceof Number || scalar instanceof Boolean)) {
                if (!(scalar instanceof Number) || Double.isFinite(((Number) scalar).doubleValue())) out.put(key, scalar);
            } else if (("targetIpv4".equals(key) || "localIpv4".equals(key)) && scalar instanceof String
                    && ((String) scalar).matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")) {
                try {
                    String address = InstrumentSocketDiagnostics.localIpv4(java.net.InetAddress.getByName((String) scalar));
                    if (!address.isEmpty()) out.put(key, address);
                } catch (java.net.UnknownHostException ignored) { }
            } else if (SAFE_DIAGNOSTIC_ENUMS.contains(key) && scalar instanceof String) {
                String text = (String) scalar;
                out.put(key, SAFE_DIAGNOSTIC_VALUES.contains(text) ? text : "redacted");
            }
        }
        String transport = input.optString("transport", "lan_tcp");
        out.put("transport", "wifi_direct_tcp".equals(transport) ? "wifi_direct_tcp" : "lan_tcp");
        String code = input.optString("code", "");
        if (CastErrors.P2P_TIMEOUT.equals(code)) out.put("timeout", true);
        return out;
    }

    private static void record(DiagnosticRun run, String event, JSONObject details) {
        try {
            JSONObject clean = (JSONObject) sanitizeValue(CastProfile.redact(details == null ? new JSONObject() : details));
            JSONObject entry = new JSONObject();
            put(entry, "at", System.currentTimeMillis());
            String safeEvent = SAFE_DIAGNOSTIC_EVENTS.contains(event) ? event : "diagnostic";
            put(entry, "event", safeEvent);
            put(entry, "payload", clean);
            synchronized (DIAGNOSTIC_LOCK) {
                if (run.epoch != diagnosticEpoch) return;
                DIAGNOSTICS.addLast(entry);
                while (DIAGNOSTICS.size() > DIAGNOSTIC_LIMIT) DIAGNOSTICS.pollFirst();
                if (!"frame".equals(event) && !"encoder-key-frame".equals(event)) {
                    String level = event != null && (event.contains("failed") || event.contains("error") || event.contains("rejected"))
                        ? "warn" : "info";
                    journal(run.scope, "background", "投屏", safeEvent, level, clean.toString());
                }
            }
        } catch (Throwable ignored) { /* 辅助诊断不能影响媒体/连接状态机。 */ }
    }

    /* ================= 事件 ================= */

    private void emitStatus() {
        JSONObject event = new JSONObject();
        put(event, "type", "status");
        put(event, "status", buildStatus());
        dispatch(event);
    }

    private void emitError(String code, String detail) {
        recordRun("session-error", payload("code", code));
        JSONObject event = new JSONObject();
        put(event, "type", "error");
        put(event, "error", code);
        put(event, "message", CastErrors.text(code));
        put(event, "detail", detail == null ? "" : detail);
        dispatch(event);
    }

    private void dispatch(final JSONObject event) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                EventListener listener = eventListener;
                if (listener == null) {
                    return;
                }
                try {
                    listener.onCastEvent(event);
                } catch (RuntimeException error) {
                    Log.w(TAG, "event listener threw: " + error);
                }
            }
        });
    }

    /* ================= 通知 ================= */

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        NotificationChannel existing = manager.getNotificationChannel(CHANNEL_ID);
        if (existing != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("极核投屏（屏幕采集）");
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private Notification buildNotification(String text) {
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setContentTitle("极核投屏")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOngoing(true)
                .setShowWhen(false);
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch != null) {
            PendingIntent pending = PendingIntent.getActivity(this, 0, launch,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                            ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                            : PendingIntent.FLAG_UPDATE_CURRENT);
            builder.setContentIntent(pending);
        }
        Intent stop = new Intent(this, CastService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        builder.addAction(android.R.drawable.ic_menu_close_clear_cancel,
                getString(io.github.lswlc33.zeehowebnext.R.string.cast_stop), stopPending);
        return builder.build();
    }

    private boolean startForegroundCompat(Notification notification) {
        journalRun("notification", "投屏常驻通知", "attempt", "info", "notificationId=" + NOTIFICATION_ID + "；channel=" + CHANNEL_ID);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            io.github.lswlc33.zeehowebnext.AppNotificationHistory.record(this, journalScope, "cast", null, NOTIFICATION_ID, notification, true, "");
            journalRun("notification", "投屏常驻通知", "submitted", "ok", "已提交系统；notificationId=" + NOTIFICATION_ID + "；channel=" + CHANNEL_ID);
            return true;
        } catch (RuntimeException error) {
            io.github.lswlc33.zeehowebnext.AppNotificationHistory.record(this, journalScope, "cast", null, NOTIFICATION_ID, notification, false, error.getClass().getSimpleName());
            journalRun("notification", "投屏常驻通知", "failed", "err", "notificationId=" + NOTIFICATION_ID + "；error=" + error.getClass().getSimpleName());
            recordRun("foreground-rejected", payload("message", error.getClass().getSimpleName()));
            return false;
        }
    }

    private void updateNotification() {
        if (!sessionActive) {
            return;
        }
        String text;
        if (PHASE_CASTING.equals(phase)) {
            text = "投屏中";
        } else if (PHASE_ADAPTING.equals(phase)) {
            text = "正在降档重试";
        } else if (PHASE_READY.equals(phase)) {
            text = "等待车机开始投屏";
        } else {
            text = "正在连接车机";
        }
        NotificationManager manager = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
        journalRun("notification", "投屏通知更新", "attempt", "info", "notificationId=" + NOTIFICATION_ID + "；phase=" + phase);
        Notification notification = null;
        if (manager != null) {
            try {
                notification = buildNotification(text);
                manager.notify(NOTIFICATION_ID, notification);
                String blocked = null;
                try {
                    if (!manager.areNotificationsEnabled()) blocked = "应用通知被系统关闭";
                    NotificationChannel channel = Build.VERSION.SDK_INT >= 26 ? manager.getNotificationChannel(CHANNEL_ID) : null;
                    if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) blocked = "投屏渠道被系统关闭";
                } catch (RuntimeException ignored) { blocked = "通知许可检查不可用"; }
                io.github.lswlc33.zeehowebnext.AppNotificationHistory.record(this, journalScope, "cast", null, NOTIFICATION_ID, notification, blocked == null, blocked);
                journalRun("notification", "投屏通知更新", blocked == null ? "submitted" : "blocked",
                    blocked == null ? "ok" : "warn", blocked == null ? "已提交系统；不代表已送达" : blocked);
            } catch (RuntimeException failure) {
                io.github.lswlc33.zeehowebnext.AppNotificationHistory.record(this, journalScope, "cast", null, NOTIFICATION_ID, notification, false, failure.getClass().getSimpleName());
                journalRun("notification", "投屏通知更新", "failed", "err", failure.getClass().getSimpleName());
            }
        } else journalRun("notification", "投屏通知更新", "blocked", "warn", "系统通知服务不可用");
    }

    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
            journalRun("notification", "撤销投屏通知", "cancelled", "info", "notificationId=" + NOTIFICATION_ID + "；已提交系统撤销");
        } catch (RuntimeException failure) {
            journalRun("notification", "撤销投屏通知", "cancel_failed", "warn", failure.getClass().getSimpleName());
        }
    }

    /* ================= JSON 小工具 ================= */

    private static JSONObject payload(String key, Object value) {
        JSONObject json = new JSONObject();
        put(json, key, value);
        return json;
    }

    private static JSONObject payload(String key1, Object value1, String key2, Object value2) {
        JSONObject json = payload(key1, value1);
        put(json, key2, value2);
        return json;
    }

    private static JSONObject payload(String key1, Object value1, String key2, Object value2,
                                      String key3, Object value3) {
        JSONObject json = payload(key1, value1, key2, value2);
        put(json, key3, value3);
        return json;
    }

    private static JSONObject payload(String key1, Object value1, String key2, Object value2,
                                      String key3, Object value3, String key4, Object value4) {
        JSONObject json = payload(key1, value1, key2, value2, key3, value3);
        put(json, key4, value4);
        return json;
    }

    private static void put(JSONObject json, String key, Object value) {
        try {
            json.put(key, value);
        } catch (Exception ignored) {
            // 常量 key，不会抛
        }
    }
}
