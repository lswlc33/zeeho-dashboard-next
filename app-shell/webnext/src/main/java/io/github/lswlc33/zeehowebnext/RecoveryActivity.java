package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 原生欢迎与恢复入口：不创建 WebView，不读取网页状态或调用 JS。 */
public final class RecoveryActivity extends Activity {
    public static final String EXTRA_REASON = "recovery_reason";
    public static final String EXTRA_ENTER = "from_recovery";
    public static final String EXTRA_FROM_RECOVERY = EXTRA_ENTER;
    private static final String EXTRA_SHOW_RECOVERY = "show_recovery";
    private static final ExecutorService ACCOUNTS = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-recovery-accounts"); t.setDaemon(true); return t;
    });
    private static final ExecutorService CONTROL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-recovery-control"); t.setDaemon(true); return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private RecoveryUi ui;
    private StartupController controller;
    private StartupController.Subscription subscription;
    private StartupController.State state;
    private volatile AccountBackupService accountService;
    private static final java.util.concurrent.atomic.AtomicBoolean APPLYING = new java.util.concurrent.atomic.AtomicBoolean();
    private WebViewCompatibility.Result engine;
    private AlertDialog dialog, backupDialog, versionDialog;
    private EditText secretEditor;
    private volatile long epoch;
    private volatile boolean resumed, destroyed;
    private boolean accountBusy;
    private String reason = "";
    private String appVersion = "", cachedBuild = "";
    private long appCode, installedAt;
    private boolean autoEnterPending, entering, updatingLine, preflightPending, controlFailed, stayInRecovery;
    private String softwareLine = "github";

    /** 只保留公开请求票据，不持有 Activity、账号预览或输入内容。 */
    private static final java.util.concurrent.atomic.AtomicLong REQUEST_SEQUENCE = new java.util.concurrent.atomic.AtomicLong();
    private static volatile InitializationRequest activeInitializationRequest;
    private static final class InitializationRequest {
        final long requestId = REQUEST_SEQUENCE.incrementAndGet();
        final long afterTaskId;
        volatile long taskId;
        volatile boolean queued, submitted, failed;
        InitializationRequest(long afterTaskId) { this.afterTaskId = afterTaskId; }
    }
    private volatile InitializationRequest initializationRequest;

    /** 手动打开即使没有失败原因也留在恢复页。 */
    public static void open(Context context, String reason) {
        launchRecovery(context, reason, true);
    }

    /** 普通通知和小组件先走后台预检；空原因不冒充用户手动打开恢复页。 */
    public static void route(Context context, String reason) {
        String value = publicReason(reason);
        launchRecovery(context, value, !value.isEmpty());
    }

    private static void launchRecovery(Context context, String reason, boolean showRecovery) {
        Intent intent = new Intent(context, RecoveryActivity.class)
            .putExtra(EXTRA_REASON, publicReason(reason))
            .putExtra(EXTRA_SHOW_RECOVERY, showRecovery)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    private boolean ordinaryEntry() {
        Intent intent = getIntent();
        return reason.isEmpty() && (intent == null || !intent.getBooleanExtra(EXTRA_SHOW_RECOVERY, false));
    }

    private static String publicReason(String value) {
        if (value == null || value.isEmpty()) return "";
        switch (value) {
            case "unsafe": case "renderer": case "ready_timeout": case "resources":
            case "engine": case "unfinished": case "webview": case "load_failed": case "startup_failed": return value;
            default: return "load_failed";
        }
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.RecoveryLaunchTheme);
        super.onCreate(savedInstanceState);
        reason = publicReason(getIntent() == null ? null : getIntent().getStringExtra(EXTRA_REASON));
        restoreRequestState(savedInstanceState);
        ui = new RecoveryUi(this); ui.build();
        if (ordinaryEntry() && !stayInRecovery) {
            findViewById(android.R.id.content).setVisibility(View.INVISIBLE);
        }
        DialogCoordinator.bindNative(this);
        ui.initialize.setOnClickListener(v -> initialize());
        ui.cancel.setOnClickListener(v -> cancelTask());
        ui.enter.setOnClickListener(v -> enter());
        ui.copy.setOnClickListener(v -> exportAccounts());
        ui.paste.setOnClickListener(v -> paste());
        ui.input.setOnClickListener(v -> input("", false));
        ui.backupMenu.setOnClickListener(v -> showMenu(R.string.recovery_backup_title, ui.backupBody));
        ui.versionMenu.setOnClickListener(v -> showMenu(R.string.recovery_version_title, ui.versionBody));
        ui.update.setOnClickListener(v -> {
            if (resumed && !destroyed && !updatingLine) { dismissDialog(); UpdateChecker.checkNative(this); }
        });
        ui.softwareLine.setOnCheckedChangeListener((group, checkedId) -> {
            if (!updatingLine) changeSoftwareLine(checkedId == ui.softwareCf.getId() ? "cf" : "github");
        });
        accountEnabled(false); renderError();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent);
        reason = publicReason(intent == null ? null : intent.getStringExtra(EXTRA_REASON));
        autoEnterPending = false;
        stayInRecovery = !ordinaryEntry();
        findViewById(android.R.id.content).setVisibility(View.VISIBLE);
        renderError();
        // SINGLE_TOP 可以直接回到 resumed 宿主，不保证再触发 onResume。
        if (resumed && !destroyed) resumePreflight();
    }

    @Override protected void onResume() {
        // 回到已存在的恢复页也要重新取得原生窗口身份，不只在首次创建时绑定。
        DialogCoordinator.bindNative(this);
        super.onResume(); resumed = true;
        resumePreflight();
        UpdateChecker.onResume(this);
    }

    private void resumePreflight() {
        final long current = ++epoch;
        noticeWaiting = false;
        StartupNotice.clearResolved(this);
        if (subscription != null) { subscription.close(); subscription = null; }
        accountBusy = true; accountEnabled(false);
        preflightPending = true; autoEnterPending = false;
        ui.initialize.setEnabled(false); ui.enter.setEnabled(false);
        findViewById(android.R.id.content).setVisibility(ordinaryEntry() && !stayInRecovery && !controlFailed
            && !initializationRequested && !noticeRequested && !APPLYING.get() ? View.INVISIBLE : View.VISIBLE);
        submitControl(current, () -> {
            if (!live(current)) return;
            StartupController c = StartupController.get(getApplicationContext());
            StartupController.State beforeInspection = c.snapshot();
            c.refresh();
            String previousReason = publicReason(BootHealth.reason(getApplicationContext()));
            WebViewCompatibility.Result inspected = WebViewCompatibility.inspect();
            String version = ""; long code = 0, installation = 0;
            try {
                PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
                version = info.versionName == null ? "" : info.versionName;
                code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
                installation = info.lastUpdateTime;
            } catch (Exception unavailable) { }
            boolean welcomeRequired = BootHealth.needsWelcome(getApplicationContext(), installation);
            String selectedLine = UpdateChecker.softwareLine(getApplicationContext());
            String localBuild = c.cachedBuild();
            final String localVersion = version; final long localCode = code, localInstallation = installation;
            post(current, () -> {
                controller = c; engine = inspected; appVersion = localVersion; appCode = localCode;
                installedAt = localInstallation; softwareLine = selectedLine;
                preflightPending = false; controlFailed = false; updatingLine = false;
                if (reason.isEmpty()) reason = previousReason;
                autoEnterPending = !welcomeRequired && ordinaryEntry() && !blocked() && !stayInRecovery
                    && !initializationRequested && !noticeRequested;
                if (welcomeRequired) submitControl(current, () -> {
                    if (live(current)) BootHealth.welcomeShown(getApplicationContext(), localInstallation);
                });
                findViewById(android.R.id.content).setVisibility(autoEnterPending && !APPLYING.get() ? View.INVISIBLE : View.VISIBLE);
                cachedBuild = localBuild;
                // 已在后台完成的本次任务先消费真实结果，再展示新一轮只读预检。
                if (initializationRequested && initializationRequest != null
                        && initializationRequest.taskId == beforeInspection.taskId && !beforeInspection.busy
                        && !"checking".equals(beforeInspection.phase)) {
                    render(beforeInspection);
                }
                if (initializationRequested && initializationRequest != null && initializationRequest.failed) {
                    controlFailure(current); return;
                }
                subscription = c.subscribe(value -> { if (live(current)) render(value); });
                render(c.snapshot()); renderVersion(); renderError();
                if (noticeRequested || initializationRequested) continueInitialization(current);
            });
        });
        refreshAccounts(current);
    }

    private void submitControl(long current, Runnable action) {
        try {
            CONTROL.execute(() -> {
                try { action.run(); }
                catch (RuntimeException failed) { controlFailure(current); }
            });
        } catch (RuntimeException failed) { controlFailure(current); }
    }

    private void controlFailure(long current) {
        post(current, () -> {
            preflightPending = false; controlFailed = true; updatingLine = false;
            autoEnterPending = false; stayInRecovery = true;
            noticeWaiting = false; noticeRequested = false;
            StartupNotice.clearResolved(this);
            consumeInitialization();
            findViewById(android.R.id.content).setVisibility(View.VISIBLE);
            ui.progress.setVisibility(View.GONE); ui.cancel.setVisibility(View.GONE);
            // 失败后按钮执行纯本地预检，不凭残留状态误启动下载；公开文案不包含异常详情。
            ui.initialize.setEnabled(true); ui.enter.setEnabled(false);
            renderError();
        });
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        saveRequestState(outState);
    }

    private void saveRequestState(Bundle outState) {
        // 旋转和深色模式只续接公开票据；绝不保存预览、账号 ID 或输入中的登录凭据。
        outState.putBoolean("recovery_initialization_requested", initializationRequested);
        outState.putLong("recovery_last_task", lastInitializationResult);
        outState.putBoolean("recovery_notice_requested", noticeRequested);
        outState.putBoolean("recovery_stay", stayInRecovery);
        outState.putBoolean("recovery_control_failed", controlFailed);
        outState.putString("recovery_public_reason", publicReason(reason));
        InitializationRequest request = initializationRequest;
        outState.putLong("recovery_request_id", request == null ? 0 : request.requestId);
        outState.putLong("recovery_request_after", request == null ? 0 : request.afterTaskId);
        outState.putLong("recovery_request_task", request == null ? 0 : request.taskId);
    }

    private void restoreRequestState(Bundle savedState) {
        if (savedState == null) return;
        initializationRequested = savedState.getBoolean("recovery_initialization_requested", false);
        lastInitializationResult = savedState.getLong("recovery_last_task", 0);
        noticeRequested = savedState.getBoolean("recovery_notice_requested", false);
        stayInRecovery = savedState.getBoolean("recovery_stay", false);
        controlFailed = savedState.getBoolean("recovery_control_failed", false);
        reason = publicReason(savedState.getString("recovery_public_reason", reason));
        long requestId = savedState.getLong("recovery_request_id", 0);
        InitializationRequest request = activeInitializationRequest;
        if (requestId != 0 && request != null && request.requestId == requestId) initializationRequest = request;
        else if (initializationRequested) {
            // 进程已重启时旧 Application 任务不在；只保留意图，按新的控制器重检须知与票据。
            initializationRequest = null;
            noticeRequested = true;
        }
    }

    @Override protected void onPause() {
        resumed = false; ++epoch;
        noticeWaiting = false;
        StartupNotice.clearResolved(this);
        if (subscription != null) { subscription.close(); subscription = null; }
        dismissDialog();
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true; resumed = false; ++epoch;
        StartupNotice.clearResolved(this);
        if (subscription != null) { subscription.close(); subscription = null; }
        dismissDialog(); main.removeCallbacksAndMessages(null);
        if (ui != null) ui.destroy();
        UpdateChecker.onHostDestroyed(this);
        // 任务属于 Application；销毁 UI 只解绑，取消只能由用户显式点击。
        super.onDestroy();
    }

    private boolean live(long current) { return !destroyed && resumed && epoch == current && !isFinishing(); }
    private void post(long current, Runnable action) {
        main.post(() -> { if (live(current)) action.run(); });
    }
    private boolean blocked() { return engine == null || WebViewCompatibility.blocksDownload(engine); }

    private boolean noticeWaiting, noticeRequested;
    private boolean initializationRequested;
    private long lastInitializationResult;
    private void initialize() {
        if (!resumed || destroyed || preflightPending) return;
        if (controlFailed || controller == null || engine == null) { resumePreflight(); return; }
        if (blocked() || noticeWaiting || initializationRequested || state != null && state.busy) return;
        autoEnterPending = false; stayInRecovery = true;
        initializationRequested = true;
        lastInitializationResult = controller.snapshot().taskId;
        InitializationRequest request = new InitializationRequest(lastInitializationResult);
        initializationRequest = request; activeInitializationRequest = request;
        continueInitialization(epoch);
    }

    private void continueInitialization(long current) {
        if (!live(current) || controller == null || preflightPending || controlFailed || blocked() || !initializationRequested) return;
        InitializationRequest request = initializationRequest;
        if (request == null) {
            request = new InitializationRequest(controller.snapshot().taskId);
            initializationRequest = request; activeInitializationRequest = request;
        }
        if (request.failed) { controlFailure(current); return; }
        if (request.queued || request.taskId > 0) return;
        if (request.submitted) { consumeInitialization(); if (state != null) render(state); return; }
        if (state != null && state.busy) return;
        try {
            if (StartupNotice.needsNotice(this)) waitForNotice(current);
            else { noticeRequested = false; beginInitialization(current); }
        } catch (RuntimeException failed) { controlFailure(current); }
    }

    private void waitForNotice(long current) {
        if (!live(current) || noticeWaiting || !initializationRequested) return;
        noticeRequested = true; noticeWaiting = true;
        setInitializationStatus(getString(R.string.recovery_status_pending));
        ui.progress.setIndeterminate(true); ui.progress.setVisibility(View.VISIBLE);
        ui.initialize.setEnabled(false); ui.enter.setEnabled(false);
        StartupNotice.onResolved(this, () -> main.post(() -> {
            if (!live(current) || !noticeWaiting || !noticeRequested || !initializationRequested) return;
            noticeWaiting = false; noticeRequested = false;
            beginInitialization(current);
        }));
        // 新前台轮次重新挂同宿主 continuation；兜底只结束等待，不写入同意标记。
        StartupNotice.maybeShowNotice(this);
        watchNotice(current, 0);
    }

    private void watchNotice(long current, int round) {
        main.postDelayed(() -> {
            if (!live(current) || !noticeWaiting) return;
            try {
                if (StartupNotice.noticeShown(this)) return;
                if (round >= 5) StartupNotice.resolveWithoutNotice(this);
                else watchNotice(current, round + 1);
            } catch (RuntimeException failed) { controlFailure(current); }
        }, 500);
    }

    private void beginInitialization(long current) {
        if (!live(current) || controller == null || blocked() || controlFailed || !initializationRequested) return;
        final StartupController c = controller;
        final InitializationRequest request = initializationRequest;
        if (request == null || request.queued || request.taskId > 0 || state != null && state.busy) return;
        final boolean force = true; // 用户明确初始化时清理静态资源并重新拉取，不复用内测 bundle。
        noticeRequested = false; noticeWaiting = false; request.queued = true; request.submitted = true;
        setInitializationStatus(getString(R.string.recovery_status_pending));
        ui.progress.setIndeterminate(true); ui.progress.setVisibility(View.VISIBLE);
        ui.initialize.setEnabled(false); ui.enter.setEnabled(false);
        try {
            CONTROL.execute(() -> {
                try {
                    // 只传 Application 控制器和公开票据；暂停/重建不取消已经交给后台的任务。
                    synchronized (c) {
                        StartupController.State before = c.snapshot();
                        if (before.busy || before.taskId != request.afterTaskId) return;
                        c.initialize(force);
                        request.taskId = c.snapshot().taskId;
                    }
                } catch (RuntimeException failed) { request.failed = true; }
                finally {
                    request.queued = false;
                    post(current, () -> {
                        if (initializationRequest != request || !initializationRequested) return;
                        if (request.failed) controlFailure(current);
                        else {
                            render(c.snapshot());
                            if (request.taskId == 0) { consumeInitialization(); render(c.snapshot()); }
                        }
                    });
                }
            });
        } catch (RuntimeException failed) { request.queued = false; request.failed = true; controlFailure(current); }
    }

    private void consumeInitialization() {
        initializationRequested = false;
        noticeRequested = false; noticeWaiting = false;
        InitializationRequest request = initializationRequest;
        initializationRequest = null;
        if (activeInitializationRequest == request) activeInitializationRequest = null;
    }

    private static boolean cancellable(StartupController.State value) {
        return value != null && value.busy && ("preparing".equals(value.phase) || "downloading".equals(value.phase));
    }

    private void cancelTask() {
        if (!resumed || controller == null || !cancellable(state)) return;
        final StartupController c = controller; final long task = state.taskId; final long current = epoch;
        final String phase = state.phase;
        // 点击即消费本次初始化与自动进入，后续只读 refresh 的旧 ready 绝不是新初始化成功。
        consumeInitialization(); autoEnterPending = false; stayInRecovery = true;
        lastInitializationResult = task;
        StartupNotice.clearResolved(this);
        ui.cancel.setEnabled(false);
        submitControl(current, () -> {
            if (!live(current)) return;
            synchronized (c) {
                StartupController.State active = c.snapshot();
                // 身份与阶段一起核对，并与 cancel 原子化；不能误取消另一窗口的新票据。
                if (active.taskId != task || !phase.equals(active.phase) || !cancellable(active)) return;
                c.cancel();
                c.refresh(); // 后台纯只读预检，恢复仍有效的旧缓存入口，不重复下载。
            }
        });
    }

    private void enter() {
        if (resumed && engine != null && WebViewCompatibility.blocksDownload(engine)) {
            finish();
            return;
        }
        if (!resumed || preflightPending || controlFailed || blocked() || controller == null || state == null || !state.ready
                || state.busy || initializationRequested || noticeWaiting || accountBusy || APPLYING.get()) return;
        if (!controller.readinessCache()) { render(controller.snapshot()); return; }
        launchPanel();
    }

    private void launchPanel() {
        if (entering || !resumed || destroyed || preflightPending || controlFailed || blocked() || state == null || !state.ready
                || state.busy || initializationRequested || noticeWaiting || updatingLine || APPLYING.get()) return;
        entering = true;
        try {
            Intent panelIntent = new Intent(this, MainActivity.class).putExtra(EXTRA_ENTER, true);
            // 把启动 RecoveryActivity 时带进来的调试 extra（如 base_url）透传给 MainActivity，
            // 否则 debug 壳永远吃不到本机测试服地址——readDebugBaseUrl 只认 MainActivity 的 intent。
            Intent src = getIntent();
            if (src != null && src.getExtras() != null) panelIntent.putExtras(src.getExtras());
            panelIntent.putExtra(EXTRA_ENTER, true);
            startActivity(panelIntent);
            finish();
        } catch (RuntimeException failed) {
            entering = false;
            autoEnterPending = false;
            findViewById(android.R.id.content).setVisibility(View.VISIBLE);
            toast(R.string.recovery_enter_failed);
        }
    }

    private void setInitializationStatus(String status) {
        ui.status.setText(getString(R.string.recovery_status_title, status));
    }

    private void render(StartupController.State value) {
        state = value;
        InitializationRequest request = initializationRequest;
        if (initializationRequested && request != null && request.failed) { controlFailure(epoch); return; }
        if (initializationRequested && request != null && !request.queued && request.submitted && request.taskId == 0) {
            consumeInitialization(); request = null;
        }
        if (initializationRequested && request != null && !value.busy && !"checking".equals(value.phase)) {
            boolean matching = request.taskId > 0 && value.taskId == request.taskId;
            boolean finished = matching || request.taskId > 0 && value.taskId > request.taskId;
            if (finished) {
                // 只有本次票据的 ready 能报成功；旧缓存 ready 和其他阶段只表示资源状态。
                boolean initialized = matching && value.ready && "ready".equals(value.phase);
                lastInitializationResult = value.taskId;
                consumeInitialization();
                if (initialized) { reason = ""; toast(R.string.recovery_initialized); }
            }
        }
        boolean rejected = engine != null && WebViewCompatibility.blocksDownload(engine);
        boolean known = "downloading".equals(value.phase) && value.total > 0;
        String status = getString(rejected ? R.string.recovery_status_blocked
            : !initializationRequested && value.ready && !value.busy ? R.string.recovery_status_done : R.string.recovery_status_pending);
        if (!rejected && known) status = getString(R.string.recovery_status_progress,
            (int) Math.min(100, Math.max(0, value.done * 100.0 / value.total)));
        setInitializationStatus(status);
        ui.progress.setVisibility(!controlFailed && (value.busy || initializationRequested || noticeWaiting) ? View.VISIBLE : View.GONE);
        ui.progress.setIndeterminate(!known);
        if (known) ui.progress.setProgress((int) Math.min(1000, Math.max(0, value.done * 1000.0 / value.total)));
        boolean downloading = "downloading".equals(value.phase) && value.busy;
        ui.bytes.setVisibility(downloading ? View.VISIBLE : View.GONE);
        if (downloading) {
            String done = android.text.format.Formatter.formatShortFileSize(this, Math.max(0, value.done));
            String bytes = known ? getString(R.string.recovery_bytes, done,
                android.text.format.Formatter.formatShortFileSize(this, value.total))
                : getString(R.string.recovery_bytes_unknown, done);
            ui.bytes.setText(value.resourceIndex > 0 && value.resourceCount >= value.resourceIndex
                ? getString(R.string.recovery_resource_progress, value.resourceIndex, value.resourceCount, bytes) : bytes);
        }
        ui.initialize.setText(value.ready ? R.string.recovery_reinitialize : R.string.recovery_initialize);
        ui.initialize.setEnabled(!preflightPending && (controlFailed || !blocked() && !value.busy
            && !initializationRequested && !noticeWaiting && !updatingLine));
        boolean cancelAllowed = !controlFailed && !preflightPending && cancellable(value);
        ui.initialize.setVisibility(cancelAllowed ? View.GONE : View.VISIBLE);
        ui.cancel.setVisibility(cancelAllowed ? View.VISIBLE : View.GONE); ui.cancel.setEnabled(cancelAllowed);
        ui.enter.setText(rejected ? R.string.recovery_exit : R.string.recovery_enter);
        ui.enter.setEnabled(!preflightPending && !controlFailed && (rejected || !blocked() && value.ready && !value.busy
            && !initializationRequested && !noticeWaiting && !accountBusy && !APPLYING.get() && !updatingLine));
        if (value.ready && controller != null && !controlFailed && !initializationRequested) {
            final long current = epoch; final StartupController c = controller;
            submitControl(current, () -> {
                if (!live(current)) return;
                String build = c.cachedBuild(); post(current, () -> { cachedBuild = build; renderVersion(); });
            });
        }
        renderError();
        if (autoEnterPending && !preflightPending && !controlFailed && !initializationRequested && !noticeWaiting
                && !value.busy && !"checking".equals(value.phase) && !accountBusy && !APPLYING.get()) {
            autoEnterPending = false;
            if (value.ready && !blocked()) launchPanel();
            else findViewById(android.R.id.content).setVisibility(View.VISIBLE);
        }
        if (initializationRequested && noticeRequested && !noticeWaiting && !value.busy) continueInitialization(epoch);
    }

    private void renderError() {
        if (ui == null) return;
        if (engine != null && WebViewCompatibility.blocksDownload(engine)) {
            ui.errorCard.setVisibility(View.VISIBLE);
            ui.error.setText(getString(R.string.recovery_engine_blocked, engine.describe(), WebViewCompatibility.MIN_MAJOR));
            return;
        }
        if (controlFailed) {
            ui.errorCard.setVisibility(View.VISIBLE);
            ui.error.setText(getString(R.string.recovery_init_error, getString(R.string.recovery_init_error_generic)));
            return;
        }
        if (state != null && "error".equals(state.phase)) {
            String error = state.error == null ? "" : state.error;
            int message = error.contains("unsafe_path") ? R.string.recovery_reason_unsafe
                : error.contains("internal bundle") ? R.string.recovery_init_error_bundle
                : R.string.recovery_init_error_generic;
            ui.errorCard.setVisibility(View.VISIBLE);
            ui.error.setText(getString(R.string.recovery_init_error, getString(message)));
            return;
        }
        ui.errorCard.setVisibility(reason.isEmpty() ? View.GONE : View.VISIBLE);
        switch (reason) {
            case "unsafe": ui.error.setText(R.string.recovery_reason_unsafe); break;
            case "renderer": ui.error.setText(R.string.recovery_reason_renderer); break;
            case "ready_timeout": ui.error.setText(R.string.recovery_reason_timeout); break;
            case "resources": ui.error.setText(R.string.recovery_reason_resources); break;
            case "engine": case "webview": ui.error.setText(R.string.recovery_reason_engine); break;
            case "unfinished": ui.error.setText(R.string.recovery_reason_unfinished); break;
            default: ui.error.setText(R.string.recovery_reason_generic);
        }
    }

    private void renderVersion() {
        String version = appVersion.isEmpty() ? getString(R.string.recovery_unknown) : appVersion;
        String build = cachedBuild.isEmpty() ? getString(R.string.recovery_no_build) : cachedBuild;
        String environment = engine == null ? getString(R.string.recovery_unknown) : engine.describe();
        ui.appVersion.setText(getString(R.string.recovery_app_version, version, appCode));
        ui.panelVersion.setText(build);
        ui.webView.setText(environment);
        ui.minimum.setText(getString(R.string.recovery_minimum, WebViewCompatibility.MIN_MAJOR));
        ui.softwareOfficial.setEnabled(!updatingLine); ui.softwareCf.setEnabled(!updatingLine);
        ui.update.setEnabled(!updatingLine);
        renderSoftwareLine();
        boolean unknown = engine != null && engine.state == WebViewCompatibility.State.UNKNOWN;
        ui.engineHint.setVisibility(unknown ? View.VISIBLE : View.GONE);
        if (unknown) ui.engineHint.setText(R.string.recovery_engine_unknown);
    }

    private void renderSoftwareLine() {
        ui.softwareLine.setOnCheckedChangeListener(null);
        ui.softwareLine.check("cf".equals(softwareLine) ? ui.softwareCf.getId() : ui.softwareOfficial.getId());
        ui.softwareLine.setOnCheckedChangeListener((group, checkedId) -> {
            if (!updatingLine) changeSoftwareLine(checkedId == ui.softwareCf.getId() ? "cf" : "github");
        });
    }

    private void changeSoftwareLine(String line) {
        if (!resumed || destroyed || updatingLine || line.equals(softwareLine)) return;
        updatingLine = true;
        ui.softwareOfficial.setEnabled(false); ui.softwareCf.setEnabled(false); ui.update.setEnabled(false);
        ui.initialize.setEnabled(false); ui.enter.setEnabled(false);
        final long current = epoch;
        CONTROL.execute(() -> {
            boolean saved = false;
            try { if (live(current)) saved = UpdateChecker.setSoftwareLine(this, line); }
            catch (RuntimeException unavailable) { /* 写盘失败只恢复界面选择，不伪报成功。 */ }
            final boolean committed = saved;
            String selected;
            try { selected = UpdateChecker.softwareLine(getApplicationContext()); }
            catch (RuntimeException unavailable) { selected = softwareLine; }
            final String actualLine = selected;
            post(current, () -> {
                softwareLine = actualLine;
                updatingLine = false;
                renderSoftwareLine();
                ui.softwareOfficial.setEnabled(true); ui.softwareCf.setEnabled(true); ui.update.setEnabled(true);
                if (state != null) render(state);
                if (!committed) toast(R.string.recovery_line_failed);
            });
        });
    }

    private void refreshAccounts(long current) {
        ACCOUNTS.execute(() -> {
            if (!live(current)) return;
            try {
                if (accountService == null) accountService = new AccountBackupService(getApplicationContext());
                AccountBackupService.Snapshot value = accountService.snapshot();
                post(current, () -> {
                    endAccount();
                    ui.accounts.setText(value.status == AccountBackupService.Status.READY
                        ? getString(R.string.recovery_account_count, value.accounts.size()) : getString(statusString(value.status)));
                });
            } catch (RuntimeException failed) { accountFailure(current); }
        });
    }

    private boolean beginAccount() {
        if (!resumed || destroyed || accountBusy || accountService == null || APPLYING.get()) return false;
        accountBusy = true; accountEnabled(false); ui.accounts.setText(R.string.recovery_processing);
        ui.enter.setEnabled(false); return true;
    }
    private void endAccount() {
        accountBusy = false; accountEnabled(true);
        if (state != null) render(state);
    }
    private void accountEnabled(boolean enabled) {
        ui.copy.setEnabled(enabled); ui.paste.setEnabled(enabled); ui.input.setEnabled(enabled);
    }

    private void exportAccounts() {
        if (!beginAccount()) return;
        final long current = epoch;
        ACCOUNTS.execute(() -> {
            if (!live(current)) return;
            try {
                AccountBackupService.ExportResult result = accountService.exportAccounts();
                post(current, () -> {
                    endAccount();
                    if (result.status != AccountBackupService.Status.READY || result.json == null) {
                        ui.accounts.setText(statusString(result.status)); return;
                    }
                    if (Build.VERSION.SDK_INT < 29) {
                        // 旧系统的后台应用可读剪贴板，不替用户把登录凭据自动写进去。
                        input(result.json, true); return;
                    }
                    try {
                        ClipboardManager manager = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (manager == null) throw new IllegalStateException("CLIPBOARD_UNAVAILABLE");
                        ClipData clip = ClipData.newPlainText(getString(R.string.recovery_clip_label), result.json);
                        if (Build.VERSION.SDK_INT >= 33) {
                            // 敏感标记只隐藏系统预览，不加密剪贴板，也不能阻止有权限的读取者。
                            PersistableBundle extras = new PersistableBundle();
                            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true); clip.getDescription().setExtras(extras);
                        }
                        manager.setPrimaryClip(clip);
                        ui.accounts.setText(getString(R.string.recovery_copied, result.count));
                    } catch (RuntimeException unavailable) { input(result.json, true); }
                });
            } catch (RuntimeException failed) { accountFailure(current); }
        });
    }

    /** 仅在明确点击时读取文本；不 coerceToText，以免触发 URI / provider IO。 */
    private void paste() {
        if (accountBusy || !resumed) return;
        try {
            ClipboardManager manager = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData clip = manager == null ? null : manager.getPrimaryClip();
            CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
            if (text == null || text.length() == 0) { input("", false); return; }
            if (text.length() > 1024 * 1024) { ui.accounts.setText(R.string.recovery_invalid_input); return; }
            preview(text.toString());
        } catch (RuntimeException unavailable) { toast(R.string.recovery_clip_failed); input("", false); }
    }

    private void input(String value, boolean exported) {
        if (!resumed || accountBusy) return;
        dismissDialog();
        LinearLayout body = ui.column(); body.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(8));
        if (exported) ui.add(body, ui.text(R.string.recovery_copy_fallback_hint, 14, ui.muted, false));
        EditText editor = ui.secretInput(); editor.setHint(R.string.recovery_input_hint); editor.setText(value);
        ui.add(body, editor); secretEditor = editor;
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setTitle(exported ? R.string.recovery_copy_fallback_title : R.string.recovery_input_title).setView(body)
            .setNegativeButton(R.string.recovery_back, null);
        if (!exported) builder.setPositiveButton(R.string.recovery_preview, (d, which) -> {
            String text = editor.getText().toString(); editor.setText(""); preview(text);
        });
        AlertDialog next = builder.create();
        showDialog(next, true);
    }

    private void preview(String text) {
        if (!beginAccount()) return;
        final long current = epoch;
        ACCOUNTS.execute(() -> {
            if (!live(current)) return;
            try {
                AccountBackupService.Preview preview = accountService.importPreview(text);
                post(current, () -> {
                    endAccount();
                    if (preview.status != AccountBackupService.Status.READY) { ui.accounts.setText(statusString(preview.status)); return; }
                    showPreview(preview);
                });
            } catch (RuntimeException failed) { accountFailure(current); }
        });
    }

    private void showPreview(AccountBackupService.Preview preview) {
        String details = getString(R.string.recovery_preview_details, preview.userids.size(),
            TextUtils.join("\n", preview.userids), preview.added, preview.unchanged);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(R.string.recovery_preview_title)
            .setNegativeButton(R.string.recovery_back, null);
        if (preview.requiresPolicy) {
            builder.setMessage(details + "\n\n" + getString(R.string.recovery_conflicts, TextUtils.join("\n", preview.replacementUserids)))
                .setNeutralButton(R.string.recovery_keep, (d, w) -> apply(preview, AccountBackupService.Policy.KEEP_EXISTING))
                .setPositiveButton(R.string.recovery_replace, (d, w) -> apply(preview, AccountBackupService.Policy.REPLACE_EXISTING));
        } else builder.setMessage(details).setPositiveButton(R.string.recovery_apply, (d, w) -> apply(preview, null));
        showDialog(builder.create(), true);
    }

    private void apply(AccountBackupService.Preview preview, AccountBackupService.Policy policy) {
        if (!beginAccount()) return;
        if (!APPLYING.compareAndSet(false, true)) { endAccount(); return; }
        final long current = epoch;
        ACCOUNTS.execute(() -> {
            // 暂停/销毁后的确认不能开始写入；已经提交的事务不谎称取消或自动重复。
            if (!live(current)) { APPLYING.set(false); return; }
            try {
                AccountBackupService.ApplyResult result = accountService.apply(preview, policy);
                AccountBackupService.Status status = result.status;
                if (status == AccountBackupService.Status.COMMITTED_SYNC_PENDING) {
                    // 只同步镜像，不回放 apply；持久提交成功与镜像失败必须分开说明。
                    // 已提交的恢复不能因镜像异常改称未保存，也不能自动重放 apply。
                    try { if (accountService.synchronizeNative()) status = AccountBackupService.Status.COMMITTED; }
                    catch (RuntimeException unavailable) { /* 保留明确的镜像待同步结果。 */ }
                }
                final AccountBackupService.Status outcome = status;
                final boolean committed = outcome == AccountBackupService.Status.COMMITTED
                    || outcome == AccountBackupService.Status.COMMITTED_SYNC_PENDING;
                AccountBackupService.Snapshot refreshed = null;
                if (committed) try { refreshed = accountService.snapshot(); }
                catch (RuntimeException unavailable) { /* 提交已经完成；数量重读失败不能改称未确认恢复。 */ }
                final AccountBackupService.Snapshot accounts = refreshed;
                APPLYING.set(false);
                post(current, () -> {
                    endAccount();
                    if (committed) {
                        ui.accounts.setText(accounts != null && accounts.status == AccountBackupService.Status.READY
                            ? getString(R.string.recovery_account_count, accounts.accounts.size())
                            : getString(statusString(outcome)));
                        toast(statusString(outcome));
                    } else ui.accounts.setText(statusString(outcome));
                });
            } catch (RuntimeException failed) { APPLYING.set(false); accountFailure(current); }
        });
    }

    private void accountFailure(long current) {
        post(current, () -> { endAccount(); ui.accounts.setText(R.string.recovery_account_failed); });
    }
    private static int statusString(AccountBackupService.Status status) {
        switch (status) {
            case EMPTY: return R.string.recovery_empty;
            case MISSING_USER_ID: return R.string.recovery_missing_user_id;
            case STORAGE_BROKEN: return R.string.recovery_storage_broken;
            case POOL_BROKEN: return R.string.recovery_pool_broken;
            case INVALID_INPUT: return R.string.recovery_invalid_input;
            case TOKEN_OWNER_CONFLICT: return R.string.recovery_owner_conflict;
            case CAPACITY: return R.string.recovery_capacity;
            case STALE: return R.string.recovery_stale;
            case POLICY_REQUIRED: return R.string.recovery_policy_required;
            case COMMITTED: return R.string.recovery_restored;
            case COMMITTED_SYNC_PENDING: return R.string.recovery_sync_pending;
            default: return R.string.recovery_account_failed;
        }
    }

    private void showMenu(int title, View body) {
        // 不用顶栏切换打断敏感输入；关闭菜单不取消后台原子恢复。
        if (!resumed || destroyed || dialog != null) return;
        AlertDialog next = body == ui.backupBody ? backupDialog : versionDialog;
        if (next == null) {
            next = new AlertDialog.Builder(this).setTitle(title).setView(body)
                .setNegativeButton(R.string.recovery_dismiss, null).create();
            // 同一弹窗重复 show，不将已挂载的内容塞进新的 parent。
            if (body == ui.backupBody) backupDialog = next;
            else versionDialog = next;
        }
        showDialog(next, body == ui.backupBody);
    }

    private void showDialog(AlertDialog next, boolean sensitive) {
        if (!resumed || destroyed) return;
        if (dialog != null && dialog != next) dialog.dismiss();
        dialog = next;
        next.setOnDismissListener(d -> {
            next.setOnDismissListener(null);
            if (dialog == next) {
                if (secretEditor != null) secretEditor.setText("");
                secretEditor = null; dialog = null;
            }
        });
        next.show();
        if (sensitive && next.getWindow() != null) next.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ui.styleDialog(next);
    }
    private void dismissDialog() {
        if (secretEditor != null) secretEditor.setText("");
        secretEditor = null;
        AlertDialog current = dialog; dialog = null;
        if (current != null) current.dismiss();
    }
    private void toast(int text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
