package io.github.lswlc33.zeehowebnext;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** 原生感应钥匙页：业务、私有资料与诊断文件都在 actor，主线程只显示已复制的回报。 */
public final class InductiveKeyActivity extends Activity {
    static final String EXTRA_VIN = "inductive_vin";
    static final String EXTRA_EPOCH = "inductive_epoch";
    static final String EXTRA_FRAME = "inductive_frame";
    /**
     * 初始 Tab：只有隐藏入口（网页长按「车辆设置」标题 / 设置页底部小链接）会带它。
     *
     * <p>用字符串而不是 int：桥和 Intent 里多一个原始数字没有语义，字符串能自解释；
     * 不带这个 extra 时仍是原来的第 1 个 Tab，普通配对入口的启动载荷保持三个 extra 不变。
     */
    static final String EXTRA_TAB = "inductive_tab";
    /** {@link #EXTRA_TAB} 取这个值 = 直接落到第 4 个「调试」Tab。 */
    static final String TAB_DEBUG = "debug";
    private static final int REQUEST_BLUETOOTH = 2301;
    private static final int REQUEST_EXPORT = 2302;
    private static final int REQUEST_DEBUG_EXPORT = 2303;
    /**
     * 调试台已迁到网页（2026-11-13）：{@link #TAB_DEBUG} 仍是「调试入口」的语义标记，
     * 但不再对应本地 Tab 下标——原生页现在只有 3 个 Tab。
     */
    private static final int TAB_COUNT = 3;
    private static final long FRAME_MS = 250;
    private static final long STALE_MS = 10_000;
    private static final String[] METRICS = {"speedKph", "socPercent", "voltageV", "currentA",
        "powerDeltaRaw", "tempC", "sohPercent", "remainingKm", "headLockState"};
    private static final int[] METRIC_LABELS = {R.string.inductive_key_speed, R.string.inductive_key_soc,
        R.string.inductive_key_voltage, R.string.inductive_key_current, R.string.inductive_key_power_delta,
        R.string.inductive_key_temperature, R.string.inductive_key_soh, R.string.inductive_key_remaining,
        R.string.inductive_key_head_lock};
    private static final int[] METRIC_UNITS = {R.string.inductive_key_unit_speed, R.string.inductive_key_unit_percent,
        R.string.inductive_key_unit_voltage, R.string.inductive_key_unit_current, 0,
        R.string.inductive_key_unit_temperature, R.string.inductive_key_unit_percent,
        R.string.inductive_key_unit_distance, 0};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final DecimalFormat numbers = new DecimalFormat("0.##");
    // 帧流每 250ms 刷一次，格式化器只建一份；SimpleDateFormat 非线程安全，这里只在主线程用。
    private final SimpleDateFormat debugTimes = new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault());
    private HandlerThread actorThread;
    private Handler actor;
    // 唯一允许主线程调用的 Manager API 是无阻塞 setForeground；其他访问全部串行到 actor。
    private volatile InductiveKeyManager manager;
    private volatile boolean visible;
    private volatile boolean destroyed;
    private volatile long visibilityEpoch;
    private long actorVisibilityEpoch;
    private long actorAck;
    private boolean initialRefreshSent;
    private NativeStore.Session actorSession;
    private String requestedVin;
    private long requestedEpoch, requestedFrame;

    private InductiveUi ui;
    private volatile InductiveUi preparedUi;
    private volatile boolean preparedDark;
    private ScrollView scroll;
    private final LinearLayout[] layers = new LinearLayout[TAB_COUNT];
    private final TextView[] tabs = new TextView[TAB_COUNT];
    private final int[] scrollPositions = new int[TAB_COUNT];
    private final TextView[] metricValues = new TextView[METRICS.length];
    private final TextView[] metricTimes = new TextView[METRICS.length];
    private TextView socLabel, socHint, powerHint, unitsHint;
    private String vehicleName = "";
    private int selectedTab;
    private int generation = 2;
    private boolean rawExpanded;
    private boolean sessionValidated;
    private boolean environmentKnown, permissionAllowed, bluetoothPresent, bluetoothEnabled;
    private boolean permissionRequested, permissionInFlight;
    private boolean actionPending, interruptPending;
    private long actionSequence;
    private boolean exportPending, exportAwaitingResult;
    private String exportJobId;
    private String exportMessage = "";
    private TextView exportResultView;
    private AlertDialog confirmation;
    // Model 的 JSONObject 不再修改；跨线程发布前连同嵌套对象、数组一起深拷贝。
    private Model shown = new Model(new JSONObject(), "", "", 0);
    private Model pending;
    private long pendingEpoch, lastRenderAt;
    private boolean renderQueued;
    private TextView vehicleView, stateView, reasonView, cloudView, generationView, versionView, ownerView;
    private TextView bond1View, bond2View, bindView, vehicleRegisteredView, cloudRegisteredView, registrationView, queryNotice;
    private TextView permissionView, bluetoothView, permissionAction, permissionSettings;
    private TextView generation2, generation3, generationHint, connectionView, telemetryView, dashView, freshnessView;
    private TextView rssiView, rawAction, rawView, diagnosticSummary, diagnosticCodes, eventView;
    private TextView refreshAction, exportAction, queryAction, disconnectAction, cancelAction, rssiAction, laboratoryAction;
    private Button enableButton, disableButton, pairButton, connect1Button, connect2Button, startButton, stopButton,
        dashStartButton, dashStopButton;

    // ---- 调试 Tab（第 4 个）。命令清单、风险分级与默认 payload 全在 BtDebugCommands，这里只管收集参数与展示。
    /** 窗口只显示最近 50 条；Manager 那边保留 200 条用于导出。 */
    private static final int DEBUG_FRAME_ROWS = 50;
    // 与 InductiveKeyManager.debugSpeedGuard 同一口径：>3 km/h 视为车在动，读数超过 5 秒算过期。
    private static final long DEBUG_SPEED_MAX_AGE_MS = 5_000L;
    private static final double DEBUG_SPEED_LIMIT_KPH = 3;

    // 调试页全部平铺，不再有内部滚动视口（命令卡与帧流卡都直接挂进卡片，靠外层页面滚动）。
    private LinearLayout debugCommandCard, debugFrameList, debugCommandsCard, debugFramesCard, debugConnectionCard;
    private final List<CommandRow> debugRows = new ArrayList<>();
    private final List<TextView> debugFrameRows = new ArrayList<>();
    private TextView debugStateView, debugMtuView, debugRssiView, debugAuthView, debugNoticeView, debugGuardView;
    private TextView debugCountView, debugMessageView, debugPauseAction, debugFrameEmptyView;
    private Button debugConnectButton, debugDisconnectButton, debugRssiButton;
    private AlertDialog debugDialog;
    /** 本页是否已打开全放行白名单；只在调试 Tab 可见时 true，离开即复位。 */
    private boolean debugActive, debugPaused;
    // 本次页面停留里是否已经为「打开全放行」征求过同意。onStop 不重置它：
    // 同一次停留里反复弹框只会训练用户闭眼点确定，反而削弱警惕。
    private boolean debugConsentAsked;
    private boolean debugExportPending, debugExportAwaitingResult;
    private String debugFrameSignature = "";
    private String debugEnvironment = "";
    private String debugSpeedBlock;
    private String debugMessage = "";

    private static final class CommandRow {
        final BtDebugCommands.Command command;
        final Button send;
        CommandRow(BtDebugCommands.Command command, Button send) { this.command = command; this.send = send; }
    }

    private static final class Model {
        final JSONObject value;
        final String raw, events;
        final long ack;
        Model(JSONObject value, String raw, String events, long ack) {
            this.value = value; this.raw = raw; this.events = events; this.ack = ack;
        }
    }

    private interface Action { void run(InductiveKeyManager value); }

    private final Runnable renderFrame = new Runnable() {
        @Override public void run() {
            renderQueued = false;
            if (ui == null || pending == null || !isVisible(pendingEpoch)) return;
            shown = pending;
            pending = null;
            lastRenderAt = SystemClock.elapsedRealtime();
            if (shown.ack >= actionSequence) { actionPending = false; interruptPending = false; }
            render(shown);
        }
    };

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (!visible || destroyed) return;
            pollExport();
            // 时钟也走同一合并渲染闸门；旧样本保留数值，但十秒后明确标旧读数。
            if (pending == null) accept(shown, visibilityEpoch);
            final long epoch = visibilityEpoch;
            if (actor != null) actor.post(() -> {
                if (!isVisible(epoch) || manager == null) return;
                actorVisibilityEpoch = epoch;
                try { manager.checkSession(); checkEnvironment(epoch); publish(manager.snapshot(), epoch); }
                catch (RuntimeException failure) { publishFailure("environment_check_failed", epoch); }
            });
            main.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        // 这里只选资源主题；用户保存的主题色在 actor 预读，避免首帧等待 prefs/磁盘。
        boolean systemDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        setTheme(systemDark ? R.style.InductiveThemeDark : R.style.InductiveThemeLight);
        super.onCreate(saved);
        requestedVin = getIntent().getStringExtra(EXTRA_VIN);
        requestedEpoch = getIntent().getLongExtra(EXTRA_EPOCH, -1);
        requestedFrame = getIntent().getLongExtra(EXTRA_FRAME, -1);
        if (saved != null) {
            selectedTab = Math.max(0, Math.min(TAB_COUNT - 1, saved.getInt("key_tab", 0)));
            generation = saved.getInt("key_generation", 2) == 3 ? 3 : 2;
            rawExpanded = saved.getBoolean("key_raw", false);
            exportPending = saved.getBoolean("key_export", false);
            exportAwaitingResult = saved.getBoolean("key_export_awaiting", false);
            exportJobId = saved.getString("key_export_job");
            String message = saved.getString("key_export_message");
            if (message != null) exportMessage = message;
            debugPaused = saved.getBoolean("key_debug_paused", false);
            // 导出进行中进程被杀：没有可续的 job，明确报"未确认"，不要假装还在导出。
            if (saved.getBoolean("key_debug_export", false)) {
                debugExportPending = true;
                debugExportAwaitingResult = saved.getBoolean("key_debug_export_awaiting", false);
                debugMessage = getString(R.string.inductive_key_debug_export_unconfirmed);
            }
            // 旧状态里的 URI 不自动重放；没有可重连任务时明确提示未确认，让用户重新选择。
            if (saved.getParcelable("key_export_uri") != null) {
                exportPending = true; exportAwaitingResult = false;
            }
            int[] positions = saved.getIntArray("key_scroll");
            if (positions != null && positions.length == TAB_COUNT) System.arraycopy(positions, 0, scrollPositions, 0, TAB_COUNT);
        }
        // 调试 Tab 已迁到网页（见 public/js/app/bt-debug.js）：EXTRA_TAB=TAB_DEBUG 不再落到本地页，
        // 页面留在第 1 个「钥匙管理」Tab。入口许可与调试会话都由网页侧自己申请。
        TextView loading = new TextView(this);
        loading.setText(R.string.inductive_key_loading);
        loading.setTextSize(16);
        loading.setPadding(24, 24, 24, 24);
        setContentView(loading);
        actorThread = new HandlerThread("inductive-key-ui");
        actorThread.start();
        actor = new Handler(actorThread.getLooper());
        actor.post(() -> {
            if (destroyed) return;
            boolean dark = systemDark;
            try { dark = getSharedPreferences("webnext", MODE_PRIVATE).getBoolean("last_dark", systemDark); }
            catch (RuntimeException malformed) { /* 损坏的主题快照退回系统色，不影响钥匙资料。 */ }
            preparedDark = dark;
            preparedUi = new InductiveUi(this);
            final long epoch = visibilityEpoch;
            main.post(() -> installUi(epoch));
        });
    }

    private void installUi(long epoch) {
        if (!isVisible(epoch) || ui != null || preparedUi == null) return;
        setTheme(preparedDark ? R.style.InductiveThemeDark : R.style.InductiveThemeLight);
        ui = preparedUi;
        preparedUi = null;
        ui.window();
        drawPage();
        if (pending == null) accept(shown, epoch);
        else accept(pending, epoch);
    }

    private void activate(long epoch) {
        if (!isVisible(epoch)) return;
        actorVisibilityEpoch = epoch;
        checkEnvironment(epoch);
        if (manager == null) {
            NativeStore.Session selected = requestedVin == null || requestedVin.isEmpty() ? null
                : NativeStore.vehicleSession(getApplicationContext(), requestedVin);
            NativeStore.Session current = NativeStore.snapshot(getApplicationContext());
            if (!isVisible(epoch)) return;
            if (selected == null || !selected.vehicleReady() || !requestedVin.equals(selected.vin)
                    || selected.epoch != requestedEpoch || selected.vehicleEpoch != requestedFrame
                    || !requestedVin.equals(current.vin) || current.epoch != requestedEpoch
                    || current.vehicleEpoch != requestedFrame || !NativeStore.sameVehicle(getApplicationContext(), selected)) {
                publishFailure("stale_session", epoch);
                return;
            }
            actorSession = selected;
            String name = selected.name.isEmpty() ? getString(R.string.inductive_key_vehicle) : selected.name;
            main.post(() -> {
                if (!isVisible(epoch)) return;
                sessionValidated = true;
                vehicleName = name;
                if (vehicleView != null) setText(vehicleView, name);
            });
            manager = new InductiveKeyManager(getApplicationContext(), selected, actor,
                value -> publish(value, actorVisibilityEpoch));
            // onStop 可能发生在构造期间；赋引用后再次检查，不能在后台偷偷 refresh。
            if (!isVisible(epoch)) {
                manager.setForeground(false);
                manager.cancel();
                return;
            }
        }
        // 构造与 onResume 可能交错；只有仍可见的主线程任务能开闸，actor 不复活旧页面。
        main.post(() -> {
            if (!isVisible(epoch) || manager == null) return;
            manager.setForeground(true);
            actor.post(() -> {
                if (!isVisible(epoch) || manager == null) return;
                actorVisibilityEpoch = epoch;
                if (!initialRefreshSent) {
                    initialRefreshSent = true;
                    manager.refresh();
                } else manager.checkSession();
                publish(manager.snapshot(), epoch);
            });
        });
    }

    private void checkEnvironment(long epoch) {
        boolean allowed = Build.VERSION.SDK_INT < 31
            || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        BluetoothManager service = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = service == null ? null : service.getAdapter();
        boolean present = adapter != null;
        boolean enabled = false;
        if (present && allowed) {
            try { enabled = adapter.isEnabled(); }
            catch (SecurityException revoked) { allowed = false; }
        }
        final boolean connectAllowed = allowed, hasAdapter = present, adapterEnabled = enabled;
        main.post(() -> {
            if (!isVisible(epoch)) return;
            environmentKnown = true; permissionAllowed = connectAllowed;
            bluetoothPresent = hasAdapter; bluetoothEnabled = adapterEnabled;
            if (pending == null) accept(shown, epoch);
        });
    }

    private void publish(JSONObject value, long epoch) {
        if (!isVisible(epoch)) return;
        JSONObject copied = copy(value);
        Model model = new Model(copied, rawFields(copied), recentEvents(copied), actorAck);
        main.post(() -> { if (isVisible(epoch)) accept(model, epoch); });
    }

    private void publishFailure(String reason, long epoch) {
        JSONObject failure = new JSONObject();
        try {
            failure.put("state", "error"); failure.put("reason", reason);
            failure.put("busy", false); failure.put("ready", false); failure.put("testBuild", true);
        } catch (Exception ignored) { /* 固定字段不含外部输入。 */ }
        publish(failure, epoch);
    }

    private void accept(Model model, long epoch) {
        if (!isVisible(epoch)) return;
        pending = model; pendingEpoch = epoch;
        if (ui == null || renderQueued) return;
        renderQueued = true;
        main.postDelayed(renderFrame, Math.max(0, FRAME_MS - (SystemClock.elapsedRealtime() - lastRenderAt)));
    }

    private void drawPage() {
        scroll = new ScrollView(this);
        // 不再用 fitsSystemWindows：它只在静止时把 padding 让给系统栏，一滚动内容就顶到状态栏
        // 下面去（真机上「配对状态查询」那行标题被切掉一半就是这么来的）。改成显式监听 insets，
        // 把状态栏/导航栏高度加进 ScrollView 自身的 padding —— ScrollView 的 padding 会同时约束
        // 滚动内容的可视边界，滚到顶也不会钻到状态栏底下。
        scroll.setClipToPadding(false);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(ui.page);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout page = ui.column();
        page.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(28));
        scroll.addView(page, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        TextView back = ui.action(page, R.string.inductive_key_back);
        back.setOnClickListener(view -> finish());
        ui.title(page, getString(R.string.inductive_key_title), 22, false);
        vehicleView = ui.text(page, vehicleName.isEmpty() ? getString(R.string.inductive_key_vehicle) : vehicleName, 14, true);
        LinearLayout choices = ui.row(page);
        int[] titles = {R.string.inductive_key_tab_keys, R.string.inductive_key_tab_live,
            R.string.inductive_key_tab_diagnostics};
        for (int i = 0; i < tabs.length; i++) {
            final int tab = i;
            tabs[i] = ui.tab(choices, titles[i], i == selectedTab, () -> selectTab(tab));
            tabs[i].setLayoutParams(new LinearLayout.LayoutParams(0, ui.dp(48), 1));
            layers[i] = ui.column();
            page.addView(layers[i], new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        drawKeys(layers[0]); drawLive(layers[1]); drawDiagnostics(layers[2]);
        for (int i = 0; i < layers.length; i++) layers[i].setVisibility(i == selectedTab ? View.VISIBLE : View.GONE);
        scroll.post(() -> { if (!destroyed) scroll.scrollTo(0, scrollPositions[selectedTab]); });
        render(shown);
    }

    private void drawKeys(LinearLayout parent) {
        LinearLayout status = ui.card(parent);
        LinearLayout heading = heading(status, R.string.inductive_key_status_title);
        refreshAction = headerAction(heading, R.string.inductive_key_refresh);
        refreshAction.setOnClickListener(view -> dispatch(value -> value.refresh(), false));
        stateView = ui.title(status, getString(R.string.inductive_key_loading), 19, false);
        reasonView = ui.text(status, "", 13, true);
        cloudView = valueRow(status, R.string.inductive_key_cloud_switch);
        generationView = valueRow(status, R.string.inductive_key_generation_label);
        versionView = valueRow(status, R.string.inductive_key_version_label);
        ownerView = valueRow(status, R.string.inductive_key_owner_label);
        ui.text(status, getString(R.string.inductive_key_generation_notice), 12, true);

        LinearLayout keys = ui.card(parent);
        heading(keys, R.string.inductive_key_actions_title);
        LinearLayout switches = ui.row(keys);
        enableButton = rowButton(switches, R.string.inductive_key_enable, false);
        disableButton = rowButton(switches, R.string.inductive_key_disable, false);
        enableButton.setOnClickListener(view -> confirm(R.string.inductive_key_enable,
            getString(R.string.inductive_key_enable_notice), () -> dispatch(value -> value.setEnabled(true), false)));
        disableButton.setOnClickListener(view -> confirm(R.string.inductive_key_disable,
            getString(R.string.inductive_key_disable_notice), () -> dispatch(value -> value.setEnabled(false), false)));
        ui.text(keys, getString(R.string.inductive_key_pair_generation), 13, true);
        LinearLayout versions = ui.row(keys);
        generation2 = ui.tab(versions, R.string.inductive_key_generation_2, generation == 2, () -> selectGeneration(2));
        generation3 = ui.tab(versions, R.string.inductive_key_generation_3, generation == 3, () -> selectGeneration(3));
        generation2.setLayoutParams(new LinearLayout.LayoutParams(0, ui.dp(48), 1));
        generation3.setLayoutParams(new LinearLayout.LayoutParams(0, ui.dp(48), 1));
        generationHint = ui.text(keys, getString(R.string.inductive_key_ble2_pending), 12, true);
        pairButton = ui.button(keys, R.string.inductive_key_pair, true);
        pairButton.setOnClickListener(view -> {
            if (!bluetoothReady()) return;
            final int chosen = generation;
            confirm(R.string.inductive_key_pair, getString(R.string.inductive_key_pair_notice,
                getString(chosen == 3 ? R.string.inductive_key_generation_3 : R.string.inductive_key_generation_2)),
                () -> dispatch(value -> value.pair(chosen), false));
        });
        TextView acceptance = ui.text(keys, getString(R.string.inductive_key_acceptance), 12, true);
        acceptance.setTextColor(ui.warning);
        cancelAction = ui.action(keys, R.string.inductive_key_cancel);
        cancelAction.setOnClickListener(view -> dispatch(value -> value.cancel(), true));

        LinearLayout registration = ui.card(parent);
        LinearLayout registrationHeading = heading(registration, R.string.inductive_key_registration_title);
        queryAction = headerAction(registrationHeading, R.string.inductive_key_query_pair);
        queryAction.setOnClickListener(view -> {
            if (bluetoothReady()) dispatch(value -> value.queryPairStatus(), false);
        });
        bond1View = valueRow(registration, R.string.inductive_key_bond1);
        bond2View = valueRow(registration, R.string.inductive_key_bond2);
        bindView = valueRow(registration, R.string.inductive_key_bind_receipt);
        vehicleRegisteredView = valueRow(registration, R.string.inductive_key_vehicle_registered);
        cloudRegisteredView = valueRow(registration, R.string.inductive_key_cloud_registered);
        registrationView = valueRow(registration, R.string.inductive_key_registration_verified);
        queryNotice = ui.text(registration, "", 12, true);
        queryNotice.setTextColor(ui.warning);
        queryNotice.setVisibility(View.GONE);

        LinearLayout environment = ui.card(parent);
        heading(environment, R.string.inductive_key_environment_title);
        permissionView = valueRow(environment, R.string.inductive_key_permission_label);
        bluetoothView = valueRow(environment, R.string.inductive_key_bluetooth_label);
        permissionAction = ui.action(environment, R.string.inductive_key_permission_action);
        permissionAction.setOnClickListener(view -> requestBluetooth());
        permissionSettings = ui.action(environment, R.string.inductive_key_permission_settings);
        permissionSettings.setOnClickListener(view -> openSettings(true));
        TextView settings = ui.action(environment, R.string.inductive_key_bluetooth_settings);
        settings.setOnClickListener(view -> openSettings(false));
    }

    private void drawLive(LinearLayout parent) {
        LinearLayout connection = ui.card(parent);
        LinearLayout title = heading(connection, R.string.inductive_key_readonly_title);
        disconnectAction = headerAction(title, R.string.inductive_key_disconnect);
        disconnectAction.setOnClickListener(view -> dispatch(value -> value.disconnect(), true));
        connectionView = ui.title(connection, getString(R.string.inductive_key_disconnected), 17, false);
        ui.text(connection, getString(R.string.inductive_key_readonly_notice), 12, true);
        connect1Button = ui.button(connection, R.string.inductive_key_connect1, true);
        connect2Button = ui.button(connection, R.string.inductive_key_connect2, false);
        connect1Button.setOnClickListener(view -> { if (bluetoothReady()) dispatch(value -> value.connect(1), false); });
        connect2Button.setOnClickListener(view -> { if (bluetoothReady()) dispatch(value -> value.connect(2), false); });
        telemetryView = ui.text(connection, getString(R.string.inductive_key_telemetry_stopped), 13, true);
        LinearLayout subscriptions = ui.row(connection);
        startButton = rowButton(subscriptions, R.string.inductive_key_start_telemetry, true);
        stopButton = rowButton(subscriptions, R.string.inductive_key_stop_telemetry, false);
        startButton.setOnClickListener(view -> { if (bluetoothReady()) dispatch(value -> value.startTelemetry(), false); });
        stopButton.setOnClickListener(view -> dispatch(value -> value.stopTelemetry(), true));
        // 仪表数据（车速/功率）走独立指令 114，与上面的周期上报互不代替。
        dashView = ui.text(connection, getString(R.string.inductive_key_dash_stopped), 13, true);
        LinearLayout dashRow = ui.row(connection);
        dashStartButton = rowButton(dashRow, R.string.inductive_key_start_dash, true);
        dashStopButton = rowButton(dashRow, R.string.inductive_key_stop_dash, false);
        dashStartButton.setOnClickListener(view -> { if (bluetoothReady()) dispatch(value -> value.startDash(), false); });
        dashStopButton.setOnClickListener(view -> dispatch(value -> value.stopDash(), true));
        ui.text(connection, getString(R.string.inductive_key_dash_notice), 12, true);

        LinearLayout metrics = ui.card(parent);
        LinearLayout metricsHeading = heading(metrics, R.string.inductive_key_telemetry_title);
        rssiAction = headerAction(metricsHeading, R.string.inductive_key_read_rssi);
        rssiAction.setOnClickListener(view -> { if (bluetoothReady()) dispatch(value -> value.readRssi(), false); });
        freshnessView = ui.title(metrics, getString(R.string.inductive_key_no_sample), 14, true);
        socHint = ui.text(metrics, getString(R.string.inductive_key_soc_raw_notice), 12, true);
        powerHint = ui.text(metrics, getString(R.string.inductive_key_power_delta_notice), 12, true);
        powerHint.setVisibility(View.GONE);
        unitsHint = ui.text(metrics, getString(R.string.inductive_key_units_unverified), 12, true);
        unitsHint.setVisibility(View.GONE);
        for (int i = 0; i < METRICS.length; i += 2) {
            LinearLayout row = ui.row(metrics);
            metricCell(row, i);
            if (i + 1 < METRICS.length) metricCell(row, i + 1);
        }
        rssiView = valueRow(metrics, R.string.inductive_key_rssi_label);
        ui.text(metrics, getString(R.string.inductive_key_rssi_notice), 12, true);
        LinearLayout raw = ui.card(parent);
        rawAction = ui.action(raw, R.string.inductive_key_raw_show);
        rawAction.setOnClickListener(view -> {
            rawExpanded = !rawExpanded;
            rawAction.setText(rawExpanded ? R.string.inductive_key_raw_hide : R.string.inductive_key_raw_show);
            rawView.setVisibility(rawExpanded ? View.VISIBLE : View.GONE);
        });
        rawView = ui.text(raw, getString(R.string.inductive_key_raw_empty), 12, true);
        rawView.setTypeface(Typeface.MONOSPACE);
        rawView.setTextIsSelectable(true);
        rawView.setVisibility(rawExpanded ? View.VISIBLE : View.GONE);
        ui.text(raw, getString(R.string.inductive_key_raw_notice), 12, true);
    }

    private void drawDiagnostics(LinearLayout parent) {
        LinearLayout summary = ui.card(parent);
        LinearLayout title = heading(summary, R.string.inductive_key_diagnostic_title);
        exportAction = headerAction(title, R.string.inductive_key_export);
        exportAction.setOnClickListener(view -> confirmExport());
        diagnosticSummary = ui.text(summary, getString(R.string.inductive_key_loading), 14, false);
        diagnosticCodes = ui.text(summary, "", 12, true);
        diagnosticCodes.setTypeface(Typeface.MONOSPACE);
        diagnosticCodes.setTextIsSelectable(true);
        ui.text(summary, getString(R.string.inductive_key_export_privacy_short), 12, true);
        exportResultView = ui.text(summary, exportMessage, 13, true);
        exportResultView.setTextIsSelectable(true);
        showExportMessage();
        LinearLayout events = ui.card(parent);
        heading(events, R.string.inductive_key_events_title);
        eventView = ui.text(events, getString(R.string.inductive_key_events_empty), 13, true);
        eventView.setTextIsSelectable(true);
        LinearLayout laboratory = ui.card(parent);
        laboratoryAction = ui.action(laboratory, R.string.inductive_key_laboratory);
        laboratoryAction.setOnClickListener(view -> confirm(R.string.inductive_key_laboratory,
            getString(R.string.inductive_key_laboratory_notice), this::openLaboratory));
    }

    /**
     * 第 4 个 Tab：蓝牙调试台。
     *
     * <p>垂直预算按 1156x2510（约 837dp 高）倒推，只有两张固定卡 + 两张滚动卡：
     * 连接卡（状态/指标/按钮/提示）、命令卡（内嵌滚动）、帧流卡（内嵌滚动 + 帧数 + 导出按钮）。
     * 导出按钮放在帧流卡底部而不是单独一张卡，正是为了省掉一整张卡的标题行与内边距。
     *
     * <p>本页不发任何自有指令：发送一律走 {@link InductiveKeyManager#debugSend}（actor 线程），
     * 风险分级、期望应答与车速闸门都由它和 {@link BtDebugCommands} 决定，界面只做收集与展示。
     */
    private void drawDebug(LinearLayout parent) {
        // 连接卡：状态 + 三个指标同一行 + 两个按钮。三个指标挤一行是为了给命令区留高度。
        debugConnectionCard = ui.card(parent);
        LinearLayout title = heading(debugConnectionCard, R.string.inductive_key_debug_connection_title);
        debugRssiButton = headerButton(title, R.string.inductive_key_debug_read_rssi);
        debugRssiButton.setOnClickListener(view -> { if (bluetoothReady()) dispatch(value -> value.readRssi(), false); });
        debugStateView = ui.title(debugConnectionCard, getString(R.string.inductive_key_disconnected), 15, false);
        LinearLayout metrics = ui.row(debugConnectionCard);
        debugMtuView = debugMetric(metrics, R.string.inductive_key_debug_mtu_label);
        debugRssiView = debugMetric(metrics, R.string.inductive_key_debug_rssi_label);
        debugAuthView = debugMetric(metrics, R.string.inductive_key_debug_auth_label);
        LinearLayout actions = ui.row(debugConnectionCard);
        debugConnectButton = rowButton(actions, R.string.inductive_key_debug_connect, true);
        debugDisconnectButton = rowButton(actions, R.string.inductive_key_debug_disconnect, false);
        debugConnectButton.setOnClickListener(view -> { if (bluetoothReady()) dispatch(value -> value.connect(1), false); });
        debugDisconnectButton.setOnClickListener(view -> dispatch(value -> value.disconnect(), true));
        // 调试模式提示与车速闸门共用一行：两段不会同时有意义（闸门只对危险命令生效）。
        debugNoticeView = ui.text(debugConnectionCard, getString(R.string.inductive_key_debug_off), 11, true);
        debugGuardView = ui.text(debugConnectionCard, "", 11, true);
        debugGuardView.setTextColor(ui.danger);
        debugGuardView.setVisibility(View.GONE);

        // 命令卡：全部平铺，不再套内部滚动框。
        // 之前用定高 ScrollView（屏高 22%、上限 210dp）把 25 条命令塞进一个很矮的视口里，
        // 真机上只露出 1.5 条、右侧发送按钮还被挤出可视区，用户直接以为"只有一条命令、没法发送"。
        // 现在整页自己就是 ScrollView，命令直接挂进卡片，靠外层页面滚动——可见条数不再受内部视口限制。
        debugCommandsCard = ui.card(parent);
        heading(debugCommandsCard, R.string.inductive_key_debug_commands_title);
        debugCommandCard = ui.column();
        debugCommandsCard.addView(debugCommandCard, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        drawDebugCommands();

        // 帧流卡：同样平铺。帧数本来就由 DEBUG_FRAME_LIMIT 控制（200 条），
        // 全画出来会很长，所以这里只渲染最近 12 条，超出的用一行计数说明。
        debugFramesCard = ui.card(parent);
        LinearLayout frameHeading = heading(debugFramesCard, R.string.inductive_key_debug_frames_title);
        debugPauseAction = headerAction(frameHeading, R.string.inductive_key_debug_pause);
        debugPauseAction.setOnClickListener(view -> {
            debugPaused = !debugPaused;
            debugPauseAction.setText(debugPaused ? R.string.inductive_key_debug_resume : R.string.inductive_key_debug_pause);
            if (!debugPaused) { debugFrameSignature = ""; render(shown); }
            updateControls();
        });
        TextView clearFrames = headerAction(frameHeading, R.string.inductive_key_debug_clear);
        clearFrames.setOnClickListener(view -> clearDebugFrames());
        debugFrameList = ui.column();
        debugFramesCard.addView(debugFrameList, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        debugFrameEmptyView = ui.text(debugFramesCard, getString(R.string.inductive_key_debug_frames_empty), 11, true);
        debugCountView = ui.text(debugFramesCard, getString(R.string.inductive_key_debug_log_count, 0, 0), 11, true);
        LinearLayout logActions = ui.row(debugFramesCard);
        Button export = rowButton(logActions, R.string.inductive_key_debug_export, true);
        export.setOnClickListener(view -> confirmDebugExport());
        Button clearLog = rowButton(logActions, R.string.inductive_key_debug_clear, false);
        clearLog.setOnClickListener(view -> clearDebugLog());
        debugMessageView = ui.text(debugFramesCard, "", 11, true);
        debugMessageView.setVisibility(View.GONE);
        debugMessageView.setTextIsSelectable(true);
        if (!debugMessage.isEmpty()) showDebugMessage(debugMessage);
    }


    private TextView debugMetric(LinearLayout row, int label) {
        LinearLayout cell = ui.column();
        row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ui.text(cell, getString(label), 11, true);
        TextView value = ui.title(cell, getString(R.string.inductive_key_dash), 16, false);
        return value;
    }

    private Button headerButton(LinearLayout parent, int title) {
        Button action = ui.button(parent, title, false);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(44));
        params.setMargins(ui.dp(4), 0, 0, ui.dp(8));
        action.setLayoutParams(params);
        action.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
        return action;
    }

    /** 命令清单只建一次：25 条固定命令，状态变化只改按钮可用性与提示色。 */
    private void drawDebugCommands() {
        debugRows.clear();
        for (BtDebugCommands.Risk risk : BtDebugCommands.Risk.values()) {
            List<BtDebugCommands.Command> group = BtDebugCommands.byRisk(risk);
            if (group.isEmpty()) continue;
            TextView header = ui.text(debugCommandCard, getString(debugRiskTitle(risk)), 12, true);
            header.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            if (risk == BtDebugCommands.Risk.DANGER) header.setTextColor(ui.danger);
            else if (risk == BtDebugCommands.Risk.CAUTION) header.setTextColor(ui.warning);
            for (BtDebugCommands.Command command : group) debugRow(command);
        }
    }

    private void debugRow(BtDebugCommands.Command command) {
        LinearLayout row = ui.row(debugCommandCard);
        // 左列必须能被压缩：weight=1 + width=0 在 HORIZONTAL 里是"占满剩余"，但里面的
        // schema 文本很长（BleRssiResult{ble1_rssi,ble2_rssi} 这类），默认会按内容把
        // 行撑到屏幕外，把右边的发送按钮整个顶出可见区——实测真机上 19 条可发送命令
        // 一个按钮都没渲染出来。所以这里显式钉死"左列可收缩、右列固定宽"。
        LinearLayout left = ui.column();
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView label = ui.text(left, command.label, 13, false);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        // opcode 用十进制 + 十六进制并列：协议文档两套写法都有，只给一种会让对照抓包时多算一步。
        String opcode = command.opcode + " / 0x" + hex(command.opcode);
        TextView schema = ui.text(left, opcode + " \u00b7 " + command.name + "\n" + command.payloadSchema, 11, true);
        schema.setTypeface(Typeface.MONOSPACE);
        // 长 schema 折行而不是把整行撑宽：不折行时 HORIZONTAL 会按内容测量，
        // 左列拿到超屏宽度，右列按钮直接被挤出可视区。
        schema.setSingleLine(false);
        schema.setMaxLines(3);
        if (!command.sendable) {
            TextView passive = ui.text(row, getString(R.string.inductive_key_debug_receive_only), 11, true);
            passive.setGravity(Gravity.CENTER);
            passive.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(76), ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        Button send = ui.button(row, R.string.inductive_key_debug_send, false);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ui.dp(72), ui.dp(44));
        params.setMargins(ui.dp(6), 0, 0, ui.dp(8));
        send.setLayoutParams(params);
        send.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4));
        // 按钮必须在 HORIZONTAL 行里"不被压缩"：默认 weight=0 已经够，但显式写清楚，
        // 免得以后有人给 row 加 weight 时把按钮挤没。
        send.setSingleLine(true);
        send.setOnClickListener(view -> openDebugSend(command));
        debugRows.add(new CommandRow(command, send));
    }

    private static int debugRiskTitle(BtDebugCommands.Risk risk) {
        switch (risk) {
            case SAFE: return R.string.inductive_key_debug_risk_safe;
            case CAUTION: return R.string.inductive_key_debug_risk_caution;
            default: return R.string.inductive_key_debug_risk_danger;
        }
    }

    /**
     * 发送前的参数收集。有 schema 的命令给「字段表单 + 快捷预设」，用户填业务值就行；
     * 只有没有已证 schema 的推送帧才退回原始十六进制框。
     *
     * <p>为什么改：旧版 25 条命令里只有 3 条预填了字节，其余全是空白 hex 输入框——
     * 等于要求用户自己手算 protobuf 的 tag/varint，实际根本没法用（用户 2026-11-13 反馈）。
     * 字段号与类型取自 {@code Meter.proto}，字节由 {@link BtDebugCommands#encode} 生成。
     *
     * <p>编码失败（字段格式/取值域）不关框：关掉再弹会让用户重打一遍，而数字/hex 手误
     * 正是最常见的输入错误。真正的内容闸门仍由 Manager 在 actor 上执行，界面不做安全边界。
     */
    private void openDebugSend(BtDebugCommands.Command command) {
        if (!visible || destroyed || debugDialog != null || confirmation != null) return;
        if (manager == null || !shown.value.optBoolean("authenticated")) { toast(R.string.inductive_key_debug_need_auth); return; }
        String blocked = dangerBlock(command);
        if (blocked != null) { toast(blocked); return; }
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        ui.text(body, getString(R.string.inductive_key_debug_payload_title, command.label), 15, false);
        TextView schema = ui.text(body, command.opcode + " / 0x" + hex(command.opcode) + " \u00b7 " + command.payloadSchema, 11, true);
        schema.setTypeface(Typeface.MONOSPACE);
        // 风险说明固定在上方：它是这条命令最该先看到的东西，不能跟着表单滚出视野。
        if (command.warning != null && !command.warning.isEmpty()) {
            TextView warning = ui.text(body, command.warning, 12, true);
            warning.setTextColor(ui.danger);
        }
        // 107 有 4 个字段 + 6 个预设：整块平铺会把按钮挤出屏幕，
        // 所以表单与预设放进自滚视口里，高度按内容估并封顶。
        // 不能用 weight=1：AlertDialog 的尺寸是 wrap_content，weighted 子项在 wrap_content
        // 父容器里拿到的是"剩余空间"，通常算成 0，整块表单会塌成一条线。
        ScrollView form = new ScrollView(this);
        form.setFillViewport(false);
        form.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout formBody = ui.column();
        form.addView(formBody, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(form, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, debugFormHeight(command)));
        // 字段值与输入框同序；没有字段时只用原始 hex 框。
        List<BtDebugCommands.PayloadField> fields = command.fields;
        final List<EditText> editors = new ArrayList<>();
        final List<BtDebugCommands.PayloadField> formFields = new ArrayList<>();
        final EditText hexEditor;
        final TextView count;
        final TextView preview;
        if (fields.isEmpty()) {
            ui.text(formBody, getString(R.string.inductive_key_debug_payload_no_schema), 11, true);
            hexEditor = debugInput();
            hexEditor.setHint(R.string.inductive_key_debug_payload_hint);
            LinearLayout.LayoutParams input = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(64));
            input.setMargins(0, ui.dp(4), 0, ui.dp(4));
            formBody.addView(hexEditor, input);
            count = ui.text(formBody, "", 11, true);
            preview = count;
            debugByteCount(hexEditor, count);
        } else {
            hexEditor = null;
            formFields.addAll(fields);
            // 预览在最后一行：填完字段视线自然落到"将发送什么"，不用往回找。
            // 先建控件、后挂载：预设按钮的回调要捕获它，而它必须排在预设之后。
            preview = ui.label("", 11, true);
            preview.setTypeface(Typeface.MONOSPACE);
            count = preview;
            for (BtDebugCommands.PayloadField field : fields) {
                addDebugField(formBody, field, editors);
            }
            // 快捷预设：把常用组合一键填进表单，省掉记住枚举值的负担。
            // 每行最多两颗：1156px 屏上 6-7 颗挤一行，中文按钮文字会被压成省略号。
            if (command.presets.length > 0) {
                ui.text(formBody, getString(R.string.inductive_key_debug_payload_preset_title), 11, true);
                LinearLayout presets = null;
                for (int index = 0; index < command.presets.length; index++) {
                    if (index % 2 == 0) presets = ui.row(formBody);
                    String[] preset = command.presets[index];
                    Button jump = ui.button(presets, R.string.inductive_key_debug_payload_preset, false);
                    jump.setText(preset[0]);
                    jump.setTextSize(12);
                    jump.setAllCaps(false);
                    jump.setLayoutParams(new LinearLayout.LayoutParams(0, ui.dp(40), 1));
                    jump.setPadding(ui.dp(4), 0, ui.dp(4), 0);
                    jump.setOnClickListener(view -> applyDebugPreset(preset[1], formFields, editors, preview));
                }
            }
            LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            previewParams.setMargins(0, ui.dp(2), 0, ui.dp(4));
            formBody.addView(preview, previewParams);
            bindDebugPreview(formFields, editors, preview);
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(R.string.inductive_key_debug_send)
            .setView(body)
            .setNegativeButton(R.string.inductive_key_not_now, null)
            .setPositiveButton(R.string.inductive_key_debug_send, null)
            .create();
        debugDialog = dialog;
        dialog.setOnShowListener(ignored -> {
            Button send = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (send == null) return;
            send.setOnClickListener(view -> {
                byte[] payload;
                if (hexEditor != null) {
                    payload = parseHex(hexEditor.getText().toString());
                    if (payload == null) {
                        String message = hexError(hexEditor.getText().toString());
                        count.setText(getString(R.string.inductive_key_debug_payload_invalid, message));
                        count.setTextColor(ui.danger);
                        return;
                    }
                } else {
                    try {
                        payload = BtDebugCommands.encode(formFields, debugValues(editors));
                    } catch (IllegalArgumentException invalid) {
                        count.setText(getString(R.string.inductive_key_debug_payload_field_invalid,
                            debugFieldError(invalid.getMessage())));
                        count.setTextColor(ui.danger);
                        return;
                    }
                }
                dialog.dismiss();
                if (command.risk == BtDebugCommands.Risk.DANGER) confirmDebugDanger(command, payload);
                else sendDebug(command, payload);
            });
        });
        dialog.setOnDismissListener(ignored -> {
            if (debugDialog == dialog) debugDialog = null;
            if (visible) updateControls();
        });
        dialog.show();
        updateControls();
    }

    /**
     * 表单视口高度：每个字段约 68dp（标签一行 + 输入框一行），每个预设按钮占一行 48dp，
     * 再用 40% 屏高封顶——超出就自己滚，保证「发送/取消」始终留在屏幕上。
     * 这里用的是估算，不是精确测量：弹框宽度未知、文字折行数也随字号变，精确值要靠二次布局，
     * 而估算偏小只会让视口更早开始滚动，不会把按钮推出屏幕。
     */
    private int debugFormHeight(BtDebugCommands.Command command) {
        int content = ui.dp(command.fields.isEmpty() ? 76 : command.fields.size() * 68);
        if (command.presets.length > 0) content += ui.dp(24 + ((command.presets.length + 1) / 2) * 48);
        int available = getResources().getDisplayMetrics().heightPixels;
        int cap = available > 0 ? Math.max(ui.dp(140), available * 2 / 5) : ui.dp(320);
        return Math.min(Math.max(content, ui.dp(76)), cap);
    }

    /** 一条可填字段：标签 + 取值域说明 + 输入框。NUMBER/BOOL 走数字键盘，BYTES/TEXT 走文本键。 */
    private void addDebugField(LinearLayout body, BtDebugCommands.PayloadField field, List<EditText> editors) {
        TextView label = ui.text(body, field.name + "  ·  " + field.label, 12, false);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        EditText editor = debugInput();
        editor.setMinLines(1);
        editor.setMaxLines(field.type == BtDebugCommands.FieldType.BYTES ? 3 : 1);
        editor.setText(field.initial);
        if (field.type == BtDebugCommands.FieldType.NUMBER) {
            editor.setInputType(InputType.TYPE_CLASS_NUMBER);
        } else if (field.type == BtDebugCommands.FieldType.BOOL) {
            editor.setHint("0/1");
        } else if (field.type == BtDebugCommands.FieldType.TEXT) {
            editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            editor.setHint(R.string.inductive_key_debug_field_text_hint);
        } else {
            editor.setHint(R.string.inductive_key_debug_field_bytes_hint);
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, ui.dp(2), 0, ui.dp(6));
        body.addView(editor, params);
        editors.add(editor);
    }

    /** 当前表单值；顺序与 {@link BtDebugCommands.Command#fields} 一致。 */
    private static String[] debugValues(List<EditText> editors) {
        String[] values = new String[editors.size()];
        for (int index = 0; index < editors.size(); index++) values[index] = editors.get(index).getText().toString();
        return values;
    }

    /**
     * 预设赋值形如 {@code 1=1;2=2}（字段号=值）；按字段号回填，不靠位置。
     *
     * <p>值支持两种占位符，因为这两类值用户手算不现实：
     * <ul>
     *   <li>{@code @now} —— 点这一下时的秒级时间戳（4G 车控的 msg_id 就是服务器秒级时间戳）。</li>
     *   <li>{@code @bytes:N} —— 字段 N 当前十六进制内容折成的字节数（19 的 file_size 必须等于 body 长度）。</li>
     * </ul>
     */
    private void applyDebugPreset(String assignments, List<BtDebugCommands.PayloadField> fields,
            List<EditText> editors, TextView count) {
        String[] pairs = assignments == null ? new String[0] : assignments.split(";");
        for (String pair : pairs) {
            int split = pair.indexOf('=');
            if (split <= 0) continue;
            int number;
            try { number = Integer.parseInt(pair.substring(0, split).trim()); }
            catch (NumberFormatException ignored) { continue; }
            String value = resolveDebugPresetValue(pair.substring(split + 1).trim(), fields, editors);
            for (int index = 0; index < fields.size(); index++) {
                if (fields.get(index).number == number) { editors.get(index).setText(value); break; }
            }
        }
        updateDebugPreview(fields, editors, count);
    }

    /** 展开占位符；解析不出来就返回空串（让预览行报具体原因，而不是灌一个假数字）。 */
    private String resolveDebugPresetValue(String value, List<BtDebugCommands.PayloadField> fields,
            List<EditText> editors) {
        if ("@now".equals(value)) return String.valueOf(System.currentTimeMillis() / 1000L);
        if (value.startsWith("@bytes:")) {
            int target;
            try { target = Integer.parseInt(value.substring("@bytes:".length()).trim()); }
            catch (NumberFormatException ignored) { return ""; }
            for (int index = 0; index < fields.size(); index++) {
                if (fields.get(index).number != target) continue;
                String hex = editors.get(index).getText().toString().replace(" ", "").replace("\n", "").trim();
                return String.valueOf(hex.length() / 2);
            }
            return "";
        }
        return value;
    }

    /** 预设回填后立即刷新预览；输入监听走 {@link #bindDebugPreview}。 */
    private void updateDebugPreview(List<BtDebugCommands.PayloadField> fields, List<EditText> editors, TextView count) {
        renderDebugPreview(fields, editors, count);
    }

    /**
     * 实时把当前表单编码成字节数 + 十六进制预览。用户能直接看到"这些参数会发出什么"，
     * 不必等到发送后才从帧流里反推；编码失败时把字段名和原因写在预览行。
     *
     * <p>只挂一次监听：每次弹框都是新建的 EditText，重复调用不会累积到同一控件上。
     */
    private void bindDebugPreview(List<BtDebugCommands.PayloadField> fields, List<EditText> editors, TextView count) {
        for (EditText editor : editors) {
            editor.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence value, int start, int count2, int after) { }
                @Override public void onTextChanged(CharSequence value, int start, int before, int count2) { }
                @Override public void afterTextChanged(android.text.Editable value) {
                    renderDebugPreview(fields, editors, count);
                }
            });
        }
        renderDebugPreview(fields, editors, count);
    }

    private void renderDebugPreview(List<BtDebugCommands.PayloadField> fields, List<EditText> editors, TextView count) {
        try {
            byte[] payload = BtDebugCommands.encode(fields, debugValues(editors));
            count.setTextColor(ui.muted);
            count.setText(payload.length == 0
                ? getString(R.string.inductive_key_debug_payload_count, 0, InductiveKeyCodec.MAX_PAYLOAD)
                : getString(R.string.inductive_key_debug_payload_preview, payload.length,
                    InductiveKeyCodec.hex(payload)));
        } catch (IllegalArgumentException invalid) {
            count.setTextColor(ui.danger);
            count.setText(getString(R.string.inductive_key_debug_payload_field_invalid,
                debugFieldError(invalid.getMessage())));
        }
    }

    /** {@code 字段名:原因} -> 可读说明；未知原因原样保留，不吞掉原始码。 */
    private String debugFieldError(String message) {
        String text = message == null ? "" : message;
        int split = text.indexOf(':');
        String name = split < 0 ? "" : text.substring(0, split);
        String reason = split < 0 ? text : text.substring(split + 1);
        String detail;
        switch (reason) {
            case "number_format": detail = getString(R.string.inductive_key_debug_field_reason_number); break;
            case "number_range": detail = getString(R.string.inductive_key_debug_field_reason_range); break;
            case "bool_value": detail = getString(R.string.inductive_key_debug_field_reason_bool); break;
            case "bytes_odd": detail = getString(R.string.inductive_key_debug_field_reason_odd); break;
            case "bytes_format": detail = getString(R.string.inductive_key_debug_field_reason_hex); break;
            // 单字段/整包超限都是 Codec 抛的 protobuf_size；这里必须说清是"总量超了"，
            // 否则用户只会看到一句英文码，不知道该删哪个字段。
            case "protobuf_size": case "frame_size":
                detail = getString(R.string.inductive_key_debug_field_reason_size, InductiveKeyCodec.MAX_PAYLOAD); break;
            default: detail = reason;
        }
        return name.isEmpty() ? detail : name + " — " + detail;
    }

    /**
     * 危险命令二次确认：必须勾选才能点发送。按钮在勾选前置灰而不是"点了再报错"——
     * 这条链路一旦发出去收不回，确认动作必须是显式的。
     */
    private void confirmDebugDanger(BtDebugCommands.Command command, byte[] payload) {
        if (!visible || destroyed || debugDialog != null) return;
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        TextView warning = ui.text(body, command.warning == null ? command.label : command.warning, 13, false);
        warning.setTextColor(ui.danger);
        TextView hex = ui.text(body, command.opcode + " / 0x" + hex(command.opcode) + " \u00b7 "
            + (payload.length == 0 ? getString(R.string.inductive_key_dash) : InductiveKeyCodec.hex(payload)), 11, true);
        hex.setTypeface(Typeface.MONOSPACE);
        CheckBox accept = new CheckBox(this);
        accept.setText(R.string.inductive_key_debug_danger_check);
        accept.setTextColor(ui.text);
        accept.setTextSize(14);
        accept.setMinHeight(ui.dp(48));
        accept.setButtonTintList(android.content.res.ColorStateList.valueOf(ui.danger));
        body.addView(accept, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(R.string.inductive_key_debug_danger_title)
            .setView(body)
            .setNegativeButton(R.string.inductive_key_not_now, null)
            .setPositiveButton(R.string.inductive_key_debug_send, null)
            .create();
        debugDialog = dialog;
        dialog.setOnShowListener(ignored -> {
            Button send = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (send == null) return;
            send.setEnabled(false);
            accept.setOnCheckedChangeListener((view, checked) -> send.setEnabled(checked));
            send.setOnClickListener(view -> {
                if (!accept.isChecked()) return;
                dialog.dismiss();
                sendDebug(command, payload);
            });
        });
        dialog.setOnDismissListener(ignored -> {
            if (debugDialog == dialog) debugDialog = null;
            if (visible) updateControls();
        });
        dialog.show();
        updateControls();
    }

    /**
     * 真正的发送。走 dispatch 保持"同一时刻只有一条在飞"，但提示文案要跟着闸门结果：
     * dispatch 被 busy/旧会话挡掉时不能先说"已请求发送"，否则用户会以为发出去过。
     */
    private void sendDebug(BtDebugCommands.Command command, byte[] payload) {
        if (!visible || destroyed || manager == null) return;
        if (actionPending || interruptPending || shown.value.optBoolean("busy")) {
            toast(R.string.inductive_key_debug_reason_busy);
            return;
        }
        final String label = command.label;
        showDebugMessage(getString(R.string.inductive_key_debug_send_requested, label));
        dispatch(value -> value.debugSend(command.opcode, payload, command.expectAck, command.defaultTimeout, frame -> {
            final boolean acked = frame != null;
            main.post(() -> {
                if (destroyed) return;
                if (!acked) {
                    // Manager 把"被闸门拒绝"也回调成 null（不等应答的成功发送同样回调 null），
                    // 两者靠 snapshot 里的 reason 区分：拒绝时 reason 非空，正常发送时为空。
                    // 这样一次刻意的车速拦截就不会继续显示成"已请求发送"。
                    String reason = reasonText(shown.value.optString("reason", ""));
                    if (!reason.isEmpty()) { showDebugMessage(reason); return; }
                }
                showDebugMessage(getString(acked ? R.string.inductive_key_debug_send_ack : R.string.inductive_key_debug_send_written, label));
            });
        }), false);
    }

    /**
     * 危险命令的界面侧车速闸门，与 {@code InductiveKeyManager.debugSpeedGuard} 同一口径：
     * 这里只负责提前置灰并说明原因，真正的拒绝仍由 Manager 在 actor 上做（界面不是安全边界）。
     */
    private String dangerBlock(BtDebugCommands.Command command) {
        if (command == null || command.risk != BtDebugCommands.Risk.DANGER) return null;
        JSONObject telemetry = shown.value.optJSONObject("telemetry");
        Object raw = telemetry == null ? null : telemetry.opt("speedKph");
        if (!(raw instanceof Number)) return getString(R.string.inductive_key_debug_speed_unknown);
        JSONObject times = shown.value.optJSONObject("telemetryTimes");
        long sampledAt = times == null ? shown.value.optLong("telemetryAt", 0)
            : times.optLong("speedKph", shown.value.optLong("telemetryAt", 0));
        long now = System.currentTimeMillis();
        if (sampledAt <= 0 || sampledAt > now + 3000 || now - sampledAt > DEBUG_SPEED_MAX_AGE_MS)
            return getString(R.string.inductive_key_debug_speed_stale);
        double speed = ((Number) raw).doubleValue();
        // NaN/负数是坏样本，不能因为比较结果为 false 就当停车。
        if (!(speed >= 0)) return getString(R.string.inductive_key_debug_speed_unknown);
        return speed > DEBUG_SPEED_LIMIT_KPH ? getString(R.string.inductive_key_debug_speed_moving, numbers.format(speed)) : null;
    }

    /** 十六进制输入框：单行偏窄会看不全 payload，所以给两到四行；关闭个性化学习与自动填充。 */
    private EditText debugInput() {
        EditText view = new EditText(this);
        view.setTextSize(14);
        view.setTextColor(ui.text);
        view.setHintTextColor(ui.muted);
        view.setTypeface(Typeface.MONOSPACE);
        view.setGravity(Gravity.TOP | Gravity.START);
        view.setMinLines(2);
        view.setMaxLines(4);
        view.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        ui.inputBackground(view, 12);
        view.setSaveEnabled(false);
        view.setSaveFromParentEnabled(false);
        view.setFreezesText(false);
        view.setImeOptions(view.getImeOptions() | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        if (Build.VERSION.SDK_INT >= 26) view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        view.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        // 上限按协议帧最大载荷的两倍字符数：240 字节 = 480 个 hex 字符。
        view.setFilters(new InputFilter[]{new InputFilter.LengthFilter(InductiveKeyCodec.MAX_PAYLOAD * 2 + 16)});
        return view;
    }

    private void debugByteCount(EditText editor, TextView count) {
        editor.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count2, int after) { }
            @Override public void onTextChanged(CharSequence value, int start, int before, int count2) { }
            @Override public void afterTextChanged(android.text.Editable value) {
                String text = value == null ? "" : value.toString().trim();
                int bytes = text.isEmpty() ? 0 : text.length() / 2;
                count.setTextColor(ui.muted);
                count.setText(getString(R.string.inductive_key_debug_payload_count, bytes, InductiveKeyCodec.MAX_PAYLOAD));
            }
        });
    }

    /** 空串是合法的空载荷；其他情况交给 Codec 校验长度/字符，返回 null 表示不合法。 */
    private static byte[] parseHex(String text) {
        String clean = text == null ? "" : text.replace(" ", "").replace("\n", "").trim();
        if (clean.isEmpty()) return new byte[0];
        try { return InductiveKeyCodec.hex(clean, InductiveKeyCodec.MAX_PAYLOAD); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private static String hexError(String text) {
        String clean = text == null ? "" : text.replace(" ", "").replace("\n", "").trim();
        if ((clean.length() & 1) != 0) return "odd_length";
        if (clean.length() > InductiveKeyCodec.MAX_PAYLOAD * 2) return "too_long";
        return "bad_digit";
    }

    private static String hex(int value) {
        String text = Integer.toHexString(value & 255);
        return text.length() < 2 ? "0" + text : text;
    }

    private void showDebugMessage(String message) {
        if (debugMessageView == null) return;
        debugMessage = message == null ? "" : message;
        setText(debugMessageView, debugMessage);
        debugMessageView.setVisibility(debugMessage.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void clearDebugFrames() {
        debugFrameSignature = "";
        for (TextView row : debugFrameRows) row.setText("");
        debugFrameRows.clear();
        debugFrameList.removeAllViews();
        // 直接投 actor 而不是走 dispatch：debugClear 只清调试窗口，不碰协议状态，
        // 但 dispatch 会被 busy（正等回执）挡掉，用户点了"清空"却什么都没清会很像坏了。
        final long epoch = visibilityEpoch;
        if (actor != null) actor.post(() -> {
            if (!isVisible(epoch) || manager == null) return;
            manager.debugClear();
            publish(manager.snapshot(), epoch);
        });
    }

    private void clearDebugLog() {
        // 两处都要清：Manager 的窗口喂界面，BtDebugLog 的 JSONL 喂导出，只清一处会让导出里留着刚删的帧。
        BtDebugLog.clear();
        clearDebugFrames();
        showDebugMessage("");
    }

    private void confirmDebugExport() {
        if (debugExportPending) return;
        confirm(R.string.inductive_key_debug_export, getString(R.string.inductive_key_debug_export_notice), () -> {
            debugExportPending = true; debugExportAwaitingResult = true;
            showDebugMessage(getString(R.string.inductive_key_debug_export_running));
            String date = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/markdown").putExtra(Intent.EXTRA_TITLE,
                    getString(R.string.inductive_key_debug_export_filename, date));
            try { startActivityForResult(intent, REQUEST_DEBUG_EXPORT); }
            catch (RuntimeException unavailable) {
                debugExportPending = false; debugExportAwaitingResult = false;
                showDebugMessage(getString(R.string.inductive_key_debug_export_failed, "no_picker"));
                updateControls();
            }
        });
    }

    /** 导出要读 64MB 上限的日志文件，必须离开主线程；结果只回主线程改文案。 */
    private void finishDebugExport(Uri target) {
        debugExportPending = true;
        debugExportAwaitingResult = false;
        showDebugMessage(getString(R.string.inductive_key_debug_export_running));
        // 用带名字的 daemon 线程而不是裸 new Thread：与 InductiveDiagnostics 同口径。
        // 非 daemon 的工作线程会在 Activity 被销毁后把进程钉住，而导出可能正在等 SAF 的慢 IO。
        Thread worker = new Thread(() -> {
            String failure = BtDebugLog.exportTo(getApplicationContext(), target);
            main.post(() -> {
                if (destroyed) return;
                debugExportPending = false;
                showDebugMessage(failure == null ? getString(R.string.inductive_key_debug_export_ok)
                    : getString(R.string.inductive_key_debug_export_failed, failure));
                updateControls();
            });
        }, "bt-debug-export");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 进入调试 Tab：打开全放行白名单并开始一轮日志会话。
     *
     * <p>顺序不能反：Manager 的 debugPush/debugObserve 只在 {@code debugAllowAll()} 为真时记录，
     * 先开会话再开白名单会丢掉进入页面后最早那几帧。
     */
    /**
     * 首次进入调试 Tab 前的本地确认。
     *
     * <p>为什么必须有一次：调试 Tab 会打开「全放行」白名单（能发任意 ctrl，含锁车/充电电流/
     * 远程车控），而入口来自网页桥 {@code openBtDebug}——面板内容来自远程 HTTPS 且不做发布验签，
     * 被篡改的页面可以随时把用户带到这里。确认框把「进入全放行」这个决定放回用户手里：
     * 远程内容能触发导航，但没法替你点掉这一次确认。
     *
     * <p>只在**首次**进入时问（{@code debugConsentAsked}），Tab 内来回切换不再打断——
     * 同一次页面停留里反复弹窗只会变成"闭眼点确定"，反而削弱警惕。
     */
    private void requestDebugConsent(long epoch) {
        if (debugConsentAsked) { enterDebug(); return; }
        debugConsentAsked = true;
        if (!isVisible(epoch) || destroyed) return;
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(R.string.inductive_key_debug_consent_title)
            .setMessage(R.string.inductive_key_debug_consent_message)
            .setCancelable(false)
            .setNegativeButton(R.string.inductive_key_debug_consent_cancel, (which, args) -> {
                // 拒绝就退回第 1 个「钥匙」Tab：留在调试 Tab 但白名单没开，界面上全是灰按钮，
                // 比退回去更让人困惑。
                if (destroyed) return;
                selectedTab = 0;
                drawPage();
            })
            .setPositiveButton(R.string.inductive_key_debug_consent_confirm, (which, args) -> {
                if (destroyed) return;
                enterDebug();
            })
            .create();
        dialog.show();
    }

    private void enterDebug() {
        if (debugActive) return;
        debugActive = true;
        BtDebugLog.attach(getApplicationContext());
        String date = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        BtDebugLog.beginSession("dbg-" + date);
        InductiveKeyBleClient.setDebugAllowAll(true);
        debugFrameSignature = "";
        debugEnvironment = "";
        if (debugNoticeView != null) setText(debugNoticeView, getString(R.string.inductive_key_debug_on));
        // 白名单刚变，旧快照里 debugAllowAll=false；主动拉一次，不用等下一次 250ms 推送。
        final long epoch = visibilityEpoch;
        if (actor != null) actor.post(() -> {
            if (isVisible(epoch) && manager != null) publish(manager.snapshot(), epoch);
        });
    }

    /**
     * 离开调试 Tab 或页面：无条件复位全放行白名单。
     *
     * <p>白名单是 static volatile，不随会话重建；只要漏一次复位，之后所有连接都会带着"能发任意 ctrl"
     * 的权限跑在后台。切 Tab 时只复位白名单、<b>不断开</b>：危险命令要靠仪表数据给车速，
     * 而仪表数据在"实时数据"页开启，断开会把这个正常流程锁死。
     *
     * @param disconnect 离开前台/销毁时为 true，让调试放行过的链路不在无人看管时继续活着
     */
    private void leaveDebug(boolean disconnect) {
        boolean wasActive = debugActive;
        debugActive = false;
        debugPaused = false;
        InductiveKeyBleClient.setDebugAllowAll(false);
        BtDebugLog.endSession();
        if (debugNoticeView != null) setText(debugNoticeView, getString(R.string.inductive_key_debug_off));
        if (!wasActive || !disconnect) return;
        // 这里**不能**再判 isVisible：onStop 先置 visible=false 并自增 epoch，之后取到的 epoch
        // 必然让 isVisible 为假，post 出去的任务会直接 return——那正是老代码"看似断开、实际
        // 靠 onStop 末尾那条无条件 cancel 兜底"的原因。断链是离场的确定动作，与"当前是否可见"无关，
        // 所以直接 post 一个不带可见性判据的任务。
        if (actor == null) return;
        actor.post(() -> {
            if (manager == null) return;
            manager.disconnect();
            publish(manager.snapshot(), visibilityEpoch);
        });
    }

    private void renderDebug(JSONObject value) {
        if (ui == null || debugStateView == null) return;
        setText(debugStateView, connectionText(value));
        int mtu = value.optInt("mtu", 0);
        setText(debugMtuView, mtu > 0 ? getString(R.string.inductive_key_debug_mtu_value, mtu)
            : getString(R.string.inductive_key_dash));
        setText(debugRssiView, metric(value.opt("rssi"), R.string.inductive_key_unit_rssi));
        long remaining = value.optLong("authRemainingMs", 0);
        boolean authenticated = value.optBoolean("authenticated");
        setText(debugAuthView, authenticated && remaining > 0
            ? getString(R.string.inductive_key_debug_auth_value, (remaining + 999) / 1000)
            : getString(R.string.inductive_key_debug_auth_none));
        setText(debugNoticeView, getString(debugActive ? R.string.inductive_key_debug_on : R.string.inductive_key_debug_off));
        debugNoticeView.setTextColor(debugActive ? ui.warning : ui.muted);
        // 车速闸门只算一次，按钮置灰与说明行共用同一结论；否则 5 条 DANGER 命令每帧要各算一遍。
        debugSpeedBlock = dangerGuardText(value);
        setText(debugGuardView, debugSpeedBlock == null ? "" : debugSpeedBlock);
        debugGuardView.setVisibility(debugSpeedBlock == null ? View.GONE : View.VISIBLE);
        JSONArray frames = value.optJSONArray("debugFrames");
        long dropped = value.optLong("debugDropped", 0);
        setText(debugCountView, getString(R.string.inductive_key_debug_log_count,
            frames == null ? 0 : frames.length(), dropped));
        if (debugActive) {
            // 环境快照只在链路状态变化时重写：environment() 会查一次 PackageManager（Binder 调用），
            // 而这是 250ms 一次的渲染路径，不能每帧都查。
            // authMs 进 key：认证完成（0 → 真实毫秒）本身是一次要落进导出头部的状态变化，
            // 只在 mtu/rssi/connected 变化时重写会漏掉它——2026-11-13 的导出里「认证完成」恒为"未知"，
            // 就是这里传了写死的 0 且没有别的触发点。
            long authMs = value.optLong("authMs", 0);
            String environment = mtu + "/" + value.optInt("rssi", 0) + "/" + value.optBoolean("connected")
                + "/" + authMs;
            if (!environment.equals(debugEnvironment)) {
                debugEnvironment = environment;
                BtDebugLog.environment(requestedVin == null ? "" : requestedVin, value.optBoolean("connected"),
                    mtu, value.optInt("rssi", 0), authMs);
            }
        }
        if (!debugPaused) renderDebugFrames(frames);
        // updateDebugControls 由 updateControls() 统一调用，这里不再重复。
    }

    /**
     * 危险命令被车速挡住的原因；没有则返回 null。
     *
     * <p>未认证时一律返回 null：那时按钮本来就因为"没连接"置灰，再叠一句"车速未知"会把
     * 真正该先做的事（连接并认证）藏起来。
     */
    private String dangerGuardText(JSONObject value) {
        if (!value.optBoolean("authenticated")) return null;
        for (BtDebugCommands.Command command : BtDebugCommands.byRisk(BtDebugCommands.Risk.DANGER)) {
            String blocked = dangerBlock(command);
            if (blocked != null) return blocked;
        }
        return null;
    }

    private void renderDebugFrames(JSONArray frames) {
        if (debugFrameList == null) return;
        int total = frames == null ? 0 : frames.length();
        int from = Math.max(0, total - DEBUG_FRAME_ROWS);
        StringBuilder signature = new StringBuilder().append(total);
        for (int i = from; i < total; i++) {
            JSONObject entry = frames.optJSONObject(i);
            if (entry == null) continue;
            signature.append(':').append(entry.optLong("seq", 0)).append(entry.optString("outcome", ""));
        }
        String next = signature.toString();
        if (next.equals(debugFrameSignature)) return;
        debugFrameSignature = next;
        int shown = total - from;
        while (debugFrameRows.size() < shown) {
            TextView row = ui.label("", 11, true);
            row.setTypeface(Typeface.MONOSPACE);
            row.setTextIsSelectable(true);
            row.setPadding(ui.dp(2), ui.dp(3), ui.dp(2), ui.dp(3));
            debugFrameList.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            debugFrameRows.add(row);
        }
        while (debugFrameRows.size() > shown) {
            TextView row = debugFrameRows.remove(debugFrameRows.size() - 1);
            debugFrameList.removeView(row);
        }
        for (int i = 0; i < shown; i++) {
            JSONObject entry = frames.optJSONObject(from + i);
            TextView row = debugFrameRows.get(i);
            if (entry == null) { row.setText(""); continue; }
            setText(row, debugFrameText(entry));
            row.setTextColor(debugFrameColor(entry));
        }
        // 0 帧时给一句说明，否则卡片里就是"窗口 0 帧"下面一片空白，看不出是没连还是没发。
        debugFrameEmptyView.setVisibility(shown == 0 ? View.VISIBLE : View.GONE);
        // 帧流卡现在是平铺的（没有内部滚动视口），新帧到达不再自动滚到底：
        // 那是内部视口时代的行为，平铺后"自动滚动外层页面"会把用户正在看的命令区顶走。
    }

    private CharSequence debugFrameText(JSONObject entry) {
        String dir = entry.optString("dir");
        long rtt = entry.optLong("rttMs", -1);
        String outcome = entry.optString("outcome");
        StringBuilder out = new StringBuilder();
        long at = entry.optLong("at", 0);
        out.append(at > 0 ? debugTimes.format(new Date(at)) : getString(R.string.inductive_key_dash)).append(' ');
        out.append("tx".equals(dir) ? "\u2192" : "\u2190").append(' ');
        out.append(entry.optInt("ctrl", -1)).append(' ').append(clip(entry.optString("name"), 26));
        out.append(' ').append(entry.optInt("bytes", 0)).append('B');
        if (entry.optBoolean("redacted")) out.append(" [redacted]");
        if (rtt >= 0) out.append(' ').append(rtt).append("ms");
        if (!outcome.isEmpty()) out.append(" \u00b7 ").append(outcome);
        return out.toString();
    }

    private int debugFrameColor(JSONObject entry) {
        String outcome = entry.optString("outcome");
        if ("timeout".equals(outcome) || "failed".equals(outcome) || "write_failed".equals(outcome)
            || "rejected".equals(outcome)) return ui.danger;
        if ("cancelled".equals(outcome)) return ui.warning;
        return "tx".equals(entry.optString("dir")) ? ui.primary : ui.text;
    }

    private void updateDebugControls(JSONObject value) {
        if (debugConnectButton == null) return;
        boolean idle = visible && !destroyed && manager != null && !actionPending && !interruptPending
            && !value.optBoolean("busy") && debugDialog == null && confirmation == null;
        boolean connected = value.optBoolean("connected");
        boolean authenticated = value.optBoolean("authenticated");
        boolean canConnect = value.optBoolean("canConnect", value.optBoolean("ready")
            && value.optBoolean("ownerVerified") && value.optBoolean("authorizationFresh"));
        debugConnectButton.setEnabled(idle && canConnect && !connected);
        debugDisconnectButton.setEnabled(idle && connected);
        debugRssiButton.setEnabled(idle && connected);
        boolean allow = debugActive && authenticated && idle;
        // 5 条 DANGER 命令共用同一个车速结论：闸门按命令的 risk 判定，不按 opcode 逐条重算。
        boolean dangerAllowed = debugSpeedBlock == null;
        for (CommandRow row : debugRows) {
            row.send.setEnabled(allow && (row.command.risk != BtDebugCommands.Risk.DANGER || dangerAllowed));
        }
    }

    private LinearLayout heading(LinearLayout parent, int title) {
        LinearLayout row = ui.row(parent);
        TextView label = ui.title(row, getString(title), 16, false);
        label.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    private TextView headerAction(LinearLayout parent, int title) {
        TextView action = ui.action(parent, title);
        action.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(48)));
        return action;
    }

    private TextView valueRow(LinearLayout parent, int label) {
        LinearLayout row = ui.row(parent);
        TextView name = ui.text(row, getString(label), 13, true);
        name.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView value = ui.text(row, getString(R.string.inductive_key_unknown), 14, false);
        value.setGravity(Gravity.END);
        value.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return value;
    }

    private Button rowButton(LinearLayout row, int title, boolean prominent) {
        Button value = ui.button(row, title, prominent);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        params.setMargins(ui.dp(2), 0, ui.dp(2), ui.dp(8));
        value.setLayoutParams(params);
        return value;
    }

    private void metricCell(LinearLayout row, int index) {
        LinearLayout cell = ui.column();
        cell.setPadding(0, 0, ui.dp(8), 0);
        row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView label = ui.text(cell, getString(METRIC_LABELS[index]), 12, true);
        if (index == 1) socLabel = label;
        metricValues[index] = ui.title(cell, getString(R.string.inductive_key_dash), index < 2 ? 23 : 18, false);
        metricTimes[index] = ui.text(cell, "", 11, true);
        metricTimes[index].setVisibility(View.GONE);
    }

    private void selectTab(int tab) {
        if (scroll == null || selectedTab == tab) return;
        scrollPositions[selectedTab] = scroll.getScrollY();
        selectedTab = tab;
        for (int i = 0; i < layers.length; i++) {
            layers[i].setVisibility(i == tab ? View.VISIBLE : View.GONE);
            ui.tabSelected(tabs[i], i == tab);
        }
        final long epoch = visibilityEpoch;
        scroll.post(() -> { if (isVisible(epoch) && selectedTab == tab) scroll.scrollTo(0, scrollPositions[tab]); });
    }

    private void selectGeneration(int selected) {
        if (actionPending || shown.value.optBoolean("busy") || confirmation != null) return;
        if (selected == 3 && !shown.value.optBoolean("supportedBle2")) return;
        generation = selected;
        updateControls();
    }

    private void render(Model model) {
        if (ui == null) return;
        JSONObject value = model.value;
        String state = value.optString("state");
        String reason = value.optString("reason");
        setText(stateView, getString(stateText(state)));
        ui.tone(stateView, value.optBoolean("busy") ? "running" : "error".equals(state) ? "error" : "idle");
        boolean queryUnconfirmed = "unconfirmed".equals(value.optString("queryState"));
        String explanation = reasonText(reason);
        setText(reasonView, explanation);
        reasonView.setVisibility(explanation.isEmpty() ? View.GONE : View.VISIBLE);
        setText(cloudView, nullableBoolean(value, "cloudEnabled", R.string.inductive_key_enabled, R.string.inductive_key_disabled));
        setText(generationView, generationLabel(value.optInt("generation", -1)));
        setText(versionView, readable(value.opt("currentVersion")));
        setText(ownerView, getString(value.optBoolean("ownerVerified")
            ? value.optBoolean("authorizationFresh") ? R.string.inductive_key_owner_fresh : R.string.inductive_key_owner_expired
            : R.string.inductive_key_owner_unknown));
        setText(bond1View, getString(bondText(value.optInt("bond1", -1))));
        setText(bond2View, getString(bondText(value.optInt("bond2", -1))));
        setText(bindView, getString(value.optBoolean("bindAcknowledged")
            ? R.string.inductive_key_bind_acknowledged : R.string.inductive_key_bind_unacknowledged));
        setText(vehicleRegisteredView, nullableBoolean(value, "vehicleRegistered", R.string.inductive_key_confirmed, R.string.inductive_key_not_registered));
        setText(cloudRegisteredView, nullableBoolean(value, "cloudRegistered", R.string.inductive_key_recorded, R.string.inductive_key_not_recorded));
        setText(registrationView, queryUnconfirmed ? getString(R.string.inductive_key_query_unconfirmed)
            : nullableBoolean(value, "registrationVerified", R.string.inductive_key_verified, R.string.inductive_key_not_verified));
        // 部分步骤有回执不是配对成功；独立显示事实，不遮盖上面的真实故障原因。
        setText(queryNotice, queryUnconfirmed ? getString(value.optBoolean("bindAcknowledged")
            ? R.string.inductive_key_query_partial_notice : R.string.inductive_key_query_unconfirmed_notice) : "");
        queryNotice.setVisibility(queryUnconfirmed ? View.VISIBLE : View.GONE);
        setText(permissionView, getString(!environmentKnown ? R.string.inductive_key_unknown
            : permissionAllowed ? R.string.inductive_key_permission_granted : R.string.inductive_key_permission_missing));
        setText(bluetoothView, getString(!environmentKnown || bluetoothPresent && !permissionAllowed ? R.string.inductive_key_unknown
            : !bluetoothPresent ? R.string.inductive_key_bluetooth_absent
            : bluetoothEnabled ? R.string.inductive_key_enabled : R.string.inductive_key_disabled));
        setText(connectionView, connectionText(value));
        setText(telemetryView, getString(value.optBoolean("telemetryRunning")
            ? R.string.inductive_key_telemetry_running : R.string.inductive_key_telemetry_stopped));
        // 四个事实分开报：开关已发( dashRunning )、车给了回执( dashConfirmed )、真的在推( dashSeen )、是否新鲜。
        boolean dashOn = value.optBoolean("dashRunning");
        boolean dashConfirmed = value.optBoolean("dashConfirmed");
        boolean dashSeen = value.optBoolean("dashSeen");
        long dashAt = value.optLong("dashAt", 0);
        boolean dashFresh = dashSeen && dashAt > 0 && System.currentTimeMillis() - dashAt <= STALE_MS;
        setText(dashView, getString(!dashOn ? R.string.inductive_key_dash_stopped
            : dashSeen && dashFresh ? R.string.inductive_key_dash_running
            : dashSeen ? R.string.inductive_key_dash_stale
            : dashConfirmed ? R.string.inductive_key_dash_awaiting : R.string.inductive_key_dash_unconfirmed));
        JSONObject telemetry = value.optJSONObject("telemetry");
        long at = value.optLong("telemetryAt", 0);
        boolean old = at <= 0 || at > System.currentTimeMillis() + 3000 || System.currentTimeMillis() - at > STALE_MS;
        boolean hasSocPercent = telemetry != null && finiteNumber(telemetry.opt("socPercent"));
        JSONObject times = value.optJSONObject("telemetryTimes");
        JSONObject fields = value.optJSONObject("fields");
        boolean unverifiedUnits = fields != null && ("static_schema_unverified".equals(fields.optString("status"))
            || Boolean.FALSE.equals(fields.opt("unitsVerified"))) || Boolean.FALSE.equals(value.opt("unitsVerified"));
        unitsHint.setVisibility(unverifiedUnits ? View.VISIBLE : View.GONE);
        setText(socLabel, getString(hasSocPercent ? R.string.inductive_key_soc : R.string.inductive_key_soc_raw));
        socHint.setVisibility(hasSocPercent ? View.GONE : View.VISIBLE);
        powerHint.setVisibility(telemetry != null && finiteNumber(telemetry.opt("powerDeltaRaw"))
            ? View.VISIBLE : View.GONE);
        for (int i = 0; i < METRICS.length; i++) {
            String key = i == 1 && !hasSocPercent ? "socRaw" : METRICS[i];
            Object field = telemetry == null ? null : telemetry.opt(key);
            // socPercent = socRaw/2 由 Telemetry 给出；奇数原值（半格假设未证实）只回退到原值显示。
            // 功率只显示扣除1500后的有符号原值；倍率未证，不沿用旧powerW或附加W。
            String text = (i == 4 || i == 1 && !hasSocPercent) ? numeric(field)
                : METRIC_UNITS[i] == 0 ? readable(field) : metric(field, METRIC_UNITS[i]);
            setText(metricValues[i], text);
            long metricAt = times == null ? at : times.optLong(key, 0);
            long now = System.currentTimeMillis();
            boolean metricOld = metricAt <= 0 || metricAt > now + 3000 || now - metricAt > STALE_MS;
            metricValues[i].setTextColor(metricOld ? ui.muted : ui.text);
            boolean hasValue = field != null && field != JSONObject.NULL && !getString(R.string.inductive_key_dash).equals(text);
            metricTimes[i].setVisibility(hasValue && metricOld ? View.VISIBLE : View.GONE);
            if (hasValue && metricOld) {
                setText(metricTimes[i], metricAt <= 0 || metricAt > now + 3000
                    ? getString(R.string.inductive_key_metric_time_unknown)
                    : getString(R.string.inductive_key_metric_stale, Math.max(0, now - metricAt) / 1000));
                metricTimes[i].setTextColor(ui.warning);
            }
        }
        setText(freshnessView, freshness(at));
        freshnessView.setTextColor(old ? ui.warning : ui.primary);
        setText(rssiView, metric(value.opt("rssi"), R.string.inductive_key_unit_rssi));
        setText(rawView, model.raw.isEmpty() ? getString(R.string.inductive_key_raw_empty) : model.raw);
        setText(diagnosticSummary, getString(R.string.inductive_key_diagnostic_summary,
            getString(value.optBoolean("testBuild", true) ? R.string.inductive_key_test_build : R.string.inductive_key_build),
            getString(stateText(state)), value.optLong("operationId", 0),
            getString(value.optBoolean("authenticated") ? R.string.inductive_key_confirmed : R.string.inductive_key_not_verified),
            getString(value.optBoolean("registrationVerified") ? R.string.inductive_key_verified : R.string.inductive_key_not_verified)));
        setText(diagnosticCodes, getString(R.string.inductive_key_diagnostic_codes, state.isEmpty() ? "-" : state,
            reason.isEmpty() ? "-" : reason));
        setText(eventView, model.events.isEmpty() ? getString(R.string.inductive_key_events_empty) : model.events);
        renderDebug(value);
        updateControls();
    }

    private void updateControls() {
        if (ui == null) return;
        JSONObject value = shown.value;
        boolean idle = visible && !destroyed && manager != null && !actionPending && !interruptPending
            && !value.optBoolean("busy") && confirmation == null;
        boolean ownerFresh = value.optBoolean("ownerVerified") && value.optBoolean("authorizationFresh");
        boolean toggle = value.optBoolean("canToggle", ownerFresh);
        boolean connect = value.optBoolean("canConnect", value.optBoolean("ready") && ownerFresh
            && value.optBoolean("ble1Present") && value.optBoolean("materialReady"));
        boolean pair = value.optBoolean("canPair", connect);
        boolean ble2 = value.optBoolean("supportedBle2") && value.optBoolean("ble2Present");
        if (!value.optBoolean("supportedBle2") && generation == 3) generation = 2;
        if (generation2.isSelected() != (generation == 2)) ui.tabSelected(generation2, generation == 2);
        if (generation3.isSelected() != (generation == 3)) ui.tabSelected(generation3, generation == 3);
        generation2.setEnabled(idle); generation3.setEnabled(idle && value.optBoolean("supportedBle2"));
        generation3.setAlpha(value.optBoolean("supportedBle2") ? 1f : .45f);
        generationHint.setVisibility(value.optBoolean("supportedBle2") ? View.GONE : View.VISIBLE);
        refreshAction.setEnabled(idle);
        Object cloud = value.opt("cloudEnabled");
        enableButton.setEnabled(idle && toggle && !Boolean.TRUE.equals(cloud));
        disableButton.setEnabled(idle && toggle && !Boolean.FALSE.equals(cloud));
        pairButton.setEnabled(idle && pair && (generation == 2 || ble2));
        boolean connected = value.optBoolean("connected");
        boolean authenticated = connected && value.optBoolean("authenticated");
        connect1Button.setEnabled(idle && connect && (!connected || value.optInt("role") != 1));
        connect2Button.setEnabled(idle && connect && ble2 && (!connected || value.optInt("role") != 2));
        queryAction.setEnabled(idle && authenticated);
        startButton.setEnabled(idle && authenticated && !value.optBoolean("telemetryRunning"));
        dashStartButton.setEnabled(idle && authenticated && !value.optBoolean("dashRunning"));
        // 停订阅、取消、断开不被 busy 锁死，否则认证/登记过程中用户无法及时停止。
        boolean interrupt = visible && !destroyed && manager != null && !interruptPending && confirmation == null;
        stopButton.setEnabled(interrupt && value.optBoolean("telemetryRunning"));
        dashStopButton.setEnabled(interrupt && value.optBoolean("dashRunning"));
        cancelAction.setEnabled(interrupt && (value.optBoolean("busy") || actionPending || connected));
        disconnectAction.setEnabled(interrupt && (value.optBoolean("busy") || actionPending || connected));
        rssiAction.setEnabled(idle && connected);
        permissionAction.setVisibility(!environmentKnown || permissionAllowed ? View.GONE : View.VISIBLE);
        permissionAction.setEnabled(visible && !permissionInFlight);
        permissionSettings.setVisibility(permissionRequested && !permissionAllowed ? View.VISIBLE : View.GONE);
        exportAction.setEnabled(visible && !exportPending && confirmation == null);
        laboratoryAction.setEnabled(visible && sessionValidated && !interruptPending && confirmation == null);
        // 调试 Tab 的按钮可用性随每次渲染刷新；命令行的按钮在 updateDebugControls 里逐个判车速闸门。
        if (debugStateView != null) updateDebugControls(value);
    }

    private void dispatch(Action work, boolean interrupt) {
        if (!visible || destroyed || manager == null) return;
        if (interrupt ? interruptPending : actionPending || interruptPending || shown.value.optBoolean("busy")) return;
        final long epoch = visibilityEpoch;
        final long sequence = ++actionSequence;
        actionPending = true;
        if (interrupt) interruptPending = true;
        updateControls();
        actor.post(() -> {
            if (!isVisible(epoch) || manager == null) return;
            actorVisibilityEpoch = epoch;
            try { work.run(manager); }
            catch (RuntimeException failure) {
                actorAck = sequence;
                publishFailure("operation_failed", epoch);
                return;
            }
            actorAck = sequence;
            publish(manager.snapshot(), epoch);
        });
    }

    private void confirm(int title, String message, Runnable action) {
        if (!visible || destroyed || confirmation != null) return;
        final long epoch = visibilityEpoch;
        AtomicBoolean consumed = new AtomicBoolean();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setNegativeButton(R.string.inductive_key_not_now, null)
            .setPositiveButton(R.string.inductive_key_confirm, (value, which) -> {
                if (isVisible(epoch) && consumed.compareAndSet(false, true)) action.run();
            }).create();
        confirmation = dialog;
        dialog.setOnDismissListener(value -> {
            if (confirmation == dialog) confirmation = null;
            if (visible) updateControls();
        });
        dialog.show();
        updateControls();
    }

    private boolean bluetoothReady() {
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestBluetooth();
            return false;
        }
        if (!environmentKnown || !bluetoothPresent || !bluetoothEnabled) {
            toast(!environmentKnown ? R.string.inductive_key_environment_wait
                : bluetoothPresent ? R.string.inductive_key_bluetooth_off : R.string.inductive_key_bluetooth_absent);
            return false;
        }
        return true;
    }

    private void requestBluetooth() {
        if (!visible || destroyed || permissionInFlight) return;
        if (Build.VERSION.SDK_INT < 31
                || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            checkEnvironmentAsync();
            return;
        }
        permissionRequested = true; permissionInFlight = true;
        updateControls();
        requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != REQUEST_BLUETOOTH) return;
        permissionInFlight = false;
        checkEnvironmentAsync();
        if (visible) toast(grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED
            ? R.string.inductive_key_permission_retry : R.string.inductive_key_permission_denied);
        // 授权返回不保存或重放 pair/connect；用户再次点击才会执行。
    }

    private void checkEnvironmentAsync() {
        final long epoch = visibilityEpoch;
        if (actor != null && visible) actor.post(() -> { if (isVisible(epoch)) checkEnvironment(epoch); });
    }

    private void openSettings(boolean permissions) {
        if (!visible) return;
        try {
            Intent intent = permissions ? new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())) : new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
            startActivity(intent);
        } catch (RuntimeException unavailable) { toast(R.string.inductive_key_settings_failed); }
    }

    private void openLaboratory() {
        if (!visible || destroyed || !sessionValidated || interruptPending) return;
        final long epoch = visibilityEpoch;
        final long sequence = ++actionSequence;
        actionPending = true; interruptPending = true;
        updateControls();
        actor.post(() -> {
            if (!isVisible(epoch)) return;
            if (manager != null) manager.cancel();
            actorAck = sequence;
            NativeStore.Session current = NativeStore.snapshot(getApplicationContext());
            if (actorSession == null || !requestedVin.equals(current.vin)
                    || !NativeStore.sameVehicle(getApplicationContext(), actorSession)) {
                publishFailure("stale_session", epoch);
                return;
            }
            main.post(() -> {
                if (!isVisible(epoch)) return;
                try {
                    // 旧测试室必须沿用旧类自己的常量，且先完成本页 cancel，避免两页争同一连接。
                    startActivity(new Intent(this, InductiveActivity.class)
                        .putExtra(InductiveActivity.EXTRA_VIN, requestedVin)
                        .putExtra(InductiveActivity.EXTRA_EPOCH, requestedEpoch)
                        .putExtra(InductiveActivity.EXTRA_FRAME, requestedFrame));
                } catch (RuntimeException unavailable) {
                    actionPending = false; interruptPending = false;
                    toast(R.string.inductive_key_laboratory_failed); updateControls();
                }
            });
        });
    }

    private void confirmExport() {
        if (exportPending) return;
        confirm(R.string.inductive_key_export, getString(R.string.inductive_key_export_notice), () -> {
            exportPending = true; exportAwaitingResult = true;
            exportJobId = null;
            exportMessage = getString(R.string.inductive_key_export_selecting);
            showExportMessage();
            String date = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, getString(R.string.inductive_key_export_filename, date));
            try { startActivityForResult(intent, REQUEST_EXPORT); }
            catch (RuntimeException unavailable) {
                exportPending = false; exportAwaitingResult = false;
                exportMessage = getString(R.string.inductive_key_export_failed);
                showExportMessage(); updateControls();
            }
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQUEST_DEBUG_EXPORT) {
            if (!debugExportAwaitingResult || destroyed) return;
            debugExportAwaitingResult = false;
            if (result != RESULT_OK || data == null || data.getData() == null) {
                debugExportPending = false;
                showDebugMessage(getString(R.string.inductive_key_debug_export_cancelled));
                if (visible) updateControls();
                return;
            }
            finishDebugExport(data.getData());
            return;
        }
        if (request != REQUEST_EXPORT || !exportAwaitingResult || destroyed) return;
        exportAwaitingResult = false;
        if (result != RESULT_OK || data == null || data.getData() == null) {
            exportPending = false;
            exportMessage = getString(R.string.inductive_key_export_cancelled);
            if (visible) { showExportMessage(); updateControls(); }
            return;
        }
        // URI 交付当场交给进程级队列；不可经过会随 Activity 销毁而丢弃的 actor。
        exportPending = true;
        exportJobId = InductiveKeyJournal.beginExport(getApplicationContext(), data.getData());
        exportMessage = getString(R.string.inductive_key_export_running);
        if (visible) { showExportMessage(); pollExport(); updateControls(); }
    }

    private void pollExport() {
        if (!visible || destroyed) return;
        if (exportJobId != null) {
            InductiveKeyJournal.ExportStatus result = InductiveKeyJournal.exportStatus(exportJobId);
            if (result != null && !result.done) { exportPending = true; return; }
            // 只消费当前 jobId 的一次终态；页面恢复不写文件，也不触发任何车辆操作。
            exportMessage = result == null ? getString(R.string.inductive_key_export_unconfirmed)
                : getString(result.ok ? R.string.inductive_key_export_result_ok : R.string.inductive_key_export_result_failed,
                    result.phase, result.reason, result.writtenBytes, result.expectedBytes);
            exportJobId = null; exportPending = false; exportAwaitingResult = false;
        } else if (exportPending && !exportAwaitingResult) {
            exportPending = false;
            exportMessage = getString(R.string.inductive_key_export_unconfirmed);
        }
        showExportMessage();
        updateControls();
    }

    private void showExportMessage() {
        if (!visible || destroyed || exportResultView == null) return;
        setText(exportResultView, exportMessage);
        exportResultView.setVisibility(exportMessage.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private String freshness(long at) {
        long now = System.currentTimeMillis();
        if (at <= 0) return getString(R.string.inductive_key_no_sample);
        if (at > now + 3000) return getString(R.string.inductive_key_sample_time_unknown);
        String time = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(at));
        long age = Math.max(0, now - at);
        return getString(age > STALE_MS ? R.string.inductive_key_sample_stale : R.string.inductive_key_sample_fresh,
            time, age / 1000);
    }

    private static boolean finiteNumber(Object field) {
        if (!(field instanceof Number)) return false;
        double value = ((Number) field).doubleValue();
        return !Double.isNaN(value) && !Double.isInfinite(value);
    }

    private String numeric(Object field) {
        return finiteNumber(field) ? numbers.format(((Number) field).doubleValue()) : getString(R.string.inductive_key_dash);
    }

    private String metric(Object field, int unit) {
        if (!finiteNumber(field)) return getString(R.string.inductive_key_dash);
        return getString(unit, numeric(field));
    }

    private String readable(Object value) {
        if (value == null || value == JSONObject.NULL || value instanceof JSONObject || value instanceof JSONArray)
            return getString(R.string.inductive_key_dash);
        String text = String.valueOf(value);
        return text.isEmpty() ? getString(R.string.inductive_key_dash) : clip(text, 160);
    }

    private String nullableBoolean(JSONObject value, String key, int yes, int no) {
        Object field = value.opt(key);
        return getString(field instanceof Boolean ? (Boolean) field ? yes : no : R.string.inductive_key_unknown);
    }

    private String generationLabel(int value) {
        switch (value) {
            case 0: return getString(R.string.inductive_key_generation_off);
            case 1: return getString(R.string.inductive_key_generation_1);
            case 2: return getString(R.string.inductive_key_generation_2);
            case 3: return getString(R.string.inductive_key_generation_3);
            default: return getString(R.string.inductive_key_unknown);
        }
    }

    private String connectionText(JSONObject value) {
        if (!value.optBoolean("connected")) return getString(R.string.inductive_key_disconnected);
        int role = value.optInt("role", 0);
        String channel = role == 1 ? getString(R.string.inductive_key_role1)
            : role == 2 ? getString(R.string.inductive_key_role2) : getString(R.string.inductive_key_unknown);
        return getString(value.optBoolean("authenticated") ? R.string.inductive_key_authenticated : R.string.inductive_key_connected, channel);
    }

    private static int bondText(int bond) {
        switch (bond) {
            case 10: return R.string.inductive_key_bond_none;
            case 11: return R.string.inductive_key_bonding;
            case 12: return R.string.inductive_key_bonded;
            default: return R.string.inductive_key_unknown;
        }
    }

    private static int stateText(String state) {
        switch (state) {
            case "refreshing": case "loading": return R.string.inductive_key_loading;
            case "stale_session": return R.string.inductive_key_stale_session;
            case "enabling": return R.string.inductive_key_enabling;
            case "disabling": return R.string.inductive_key_disabling;
            case "pairing": return R.string.inductive_key_pairing;
            case "connecting": return R.string.inductive_key_connecting;
            case "authenticating": return R.string.inductive_key_authenticating;
            case "bonding": return R.string.inductive_key_bonding;
            case "querying": return R.string.inductive_key_querying;
            case "registering": return R.string.inductive_key_registering;
            case "subscribing": return R.string.inductive_key_subscribing;
            case "ready": return R.string.inductive_key_ready;
            case "error": return R.string.inductive_key_error;
            case "cancelled": return R.string.inductive_key_cancelled;
            case "idle": return R.string.inductive_key_idle;
            case "connected": case "authenticated": return R.string.inductive_key_readonly_ready;
            default: return R.string.inductive_key_idle;
        }
    }

    private String reasonText(String reason) {
        switch (reason) {
            case "": case "idle": case "ready": case "refreshing": case "enabling": case "disabling":
            case "pairing": case "authenticating": case "bonding": case "querying": case "registering": case "subscribing": return "";
            case "need_bluetooth_permission": case "permission_denied": case "bluetooth_permission_denied": return getString(R.string.inductive_key_permission_denied);
            case "bluetooth_disabled": return getString(R.string.inductive_key_bluetooth_off);
            case "bluetooth_unavailable": return getString(R.string.inductive_key_bluetooth_absent);
            case "stale_session": case "identity_changed": case "session_changed": return getString(R.string.inductive_key_stale_session);
            case "owner_not_verified": case "not_authorized": return getString(R.string.inductive_key_owner_unknown);
            case "authorization_expired": case "authorization_expired_locally": return getString(R.string.inductive_key_owner_expired);
            case "unsupported_ble2": return getString(R.string.inductive_key_ble2_pending);
            case "missing_bluetooth_address": case "ble1_missing": case "ble2_missing": return getString(R.string.inductive_key_address_missing);
            case "material_missing": case "material_not_ready": case "needs_refresh": case "refresh_required":
            case "material_encoding": return getString(R.string.inductive_key_material_missing);
            case "setting_unconfirmed": case "setting_not_confirmed": case "cloud_setting_unconfirmed":
            case "switch_unconfirmed": return getString(R.string.inductive_key_setting_unconfirmed);
            case "registration_unconfirmed": case "registration_not_verified": case "vehicle_not_registered":
            case "pair_sync_failed": return getString(R.string.inductive_key_registration_unconfirmed);
            case "vault_unavailable": case "identity_unavailable": case "identity_storage_failed": return getString(R.string.inductive_key_storage_failed);
            case "no_connection": case "not_authenticated": case "authentication_required":
            case "connect_first": return getString(R.string.inductive_key_connect_first);
            case "authentication_failed": case "auth_failed": case "auth_rejected":
            case "challenge_invalid": return getString(R.string.inductive_key_auth_failed);
            case "enable_first": return getString(R.string.inductive_key_enable_first);
            case "broadcast_rejected": return getString(R.string.inductive_key_broadcast_rejected);
            case "bond_failed": case "bond_timeout": case "bond_rejected": case "system_bond_failed": return getString(R.string.inductive_key_bond_failed);
            case "response_invalid": case "bind_ack_invalid": case "pair_status_invalid":
            case "subscription_ack_invalid": case "invalid_vehicle_data": return getString(R.string.inductive_key_response_invalid);
            case "response_timeout": return getString(R.string.inductive_key_response_timeout);
            case "write_failed": return getString(R.string.inductive_key_connection_failed);
            case "operation_not_ready": return getString(R.string.inductive_key_connect_first);
            case "unsupported_service": case "protocol_service_missing": case "unsupported_protocol": return getString(R.string.inductive_key_service_missing);
            case "gatt_connection_timeout": case "gatt_connection_failed": case "service_discovery_failed": case "gatt_disconnected": return getString(R.string.inductive_key_connection_failed);
            case "rssi_timeout": case "rssi_read_failed": return getString(R.string.inductive_key_rssi_failed);
            case "cancelled": case "activity_stopped": case "activity_destroyed": return getString(R.string.inductive_key_cancelled);
            case "environment_check_failed": return getString(R.string.inductive_key_environment_wait);
            // 调试台专属：这几条都是"故意的拦截"，不能让用户看到「检查网络后重试」这种误导文案，
            // 否则一次刻意的车速安全拦截会被当成网络故障去排查。
            case "vehicle_moving": return getString(R.string.inductive_key_debug_reason_moving);
            case "vehicle_speed_unknown": case "vehicle_speed_stale":
                return getString(R.string.inductive_key_debug_reason_speed_unknown);
            case "debug_disabled": return getString(R.string.inductive_key_debug_reason_debug_disabled);
            case "read_only": return getString(R.string.inductive_key_debug_reason_read_only);
            // 内容闸门的两类拒绝：用户以为"点了没反应"，真相是这一帧根本没发出去。
            // 必须说清"为什么"（0 不编码 / 空包等于没执行），否则会被当成功能坏了或网络问题。
            case "payload_all_default": return getString(R.string.inductive_key_debug_reason_all_default);
            case "driving_mode_required": return getString(R.string.inductive_key_debug_reason_driving_mode_required);
            case "driving_mode_range": return getString(R.string.inductive_key_debug_reason_driving_mode_range);
            case "driving_mode_format": return getString(R.string.inductive_key_debug_reason_driving_mode_format);
            default: return getString(R.string.inductive_key_retry);
        }
    }

    private String rawFields(JSONObject value) {
        JSONObject fields = value.optJSONObject("fields");
        JSONObject telemetry = value.optJSONObject("telemetry");
        JSONObject extra = new JSONObject();
        if (telemetry != null) {
            Iterator<String> names = telemetry.keys();
            while (names.hasNext()) {
                String name = names.next();
                boolean known = false;
                for (String metric : METRICS) if (metric.equals(name)) { known = true; break; }
                if (!known) try { extra.put(name, telemetry.opt(name)); } catch (Exception ignored) { }
            }
        }
        if ((fields == null || fields.length() == 0) && extra.length() == 0) return "";
        try {
            JSONObject preview = new JSONObject();
            if (fields != null && fields.length() > 0) preview.put("fields", fields);
            if (extra.length() > 0) preview.put("telemetryUnknown", extra);
            String raw = preview.toString(2);
            return raw.length() > 12_000 ? clip(raw, 12_000) + "\n" + getString(R.string.inductive_key_preview_limited) : raw;
        } catch (Exception malformed) { return getString(R.string.inductive_key_raw_unavailable); }
    }

    private String recentEvents(JSONObject value) {
        JSONArray events = value.optJSONArray("events");
        if (events == null || events.length() == 0) return "";
        StringBuilder result = new StringBuilder();
        SimpleDateFormat times = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        for (int i = Math.max(0, events.length() - 16); i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event == null) continue;
            if (result.length() > 0) result.append("\n\n");
            long at = event.optLong("at", 0);
            String time = at > 0 ? times.format(new Date(at)) : getString(R.string.inductive_key_dash);
            String code = clip(event.optString("event"), 100);
            String detail = clip(event.optString("detail"), 600);
            result.append(getString(R.string.inductive_key_event_row, time, code,
                detail.isEmpty() ? getString(R.string.inductive_key_dash) : detail));
        }
        if (events.length() > 16) result.append("\n\n").append(getString(R.string.inductive_key_preview_limited));
        return result.toString();
    }

    private static JSONObject copy(JSONObject value) {
        try { return value == null ? new JSONObject() : new JSONObject(value.toString()); }
        catch (Exception malformed) { return new JSONObject(); }
    }

    private static String clip(String value, int limit) {
        return value.length() > limit ? value.substring(0, limit) + "\u2026" : value;
    }

    private static void setText(TextView view, CharSequence value) {
        if (view != null && !value.toString().contentEquals(view.getText())) view.setText(value);
    }

    private boolean isVisible(long epoch) { return visible && !destroyed && visibilityEpoch == epoch; }
    private void toast(int text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }
    /** 需要拼参数的原因（车速多少、十六进制哪里错）走这条，文案仍来自 strings.xml。 */
    private void toast(CharSequence text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }

    @Override protected void onResume() {
        super.onResume();
        if (destroyed) return;
        if (!visible) { visible = true; visibilityEpoch++; }
        AppState.foreground = true;
        final long epoch = visibilityEpoch;
        installUi(epoch);
        InductiveKeyManager current = manager;
        if (current != null) current.setForeground(true);
        actor.post(() -> { if (isVisible(epoch)) activate(epoch); });
        main.removeCallbacks(clock); main.postDelayed(clock, 1000);
        if (ui != null) accept(shown, epoch);
        pollExport();
    }

    @Override protected void onPause() {
        // 权限和系统配对弹窗会 pause，不能把正常确认过程误判成离页取消。
        AppState.foreground = false;
        super.onPause();
    }

    @Override protected void onStop() {
        visible = false; visibilityEpoch++;
        // 调试台离开前台必须收干净：先复位全放行白名单，再让 actor 断开连接。
        // 权限和系统配对弹窗也会触发 onStop，但调试台此时必然在后台，复位是安全的一侧。
        leaveDebug(true);
        InductiveKeyManager current = manager;
        if (current != null) current.setForeground(false);
        actionPending = false; interruptPending = false;
        main.removeCallbacks(clock); main.removeCallbacks(renderFrame);
        renderQueued = false; pending = null;
        if (confirmation != null) { confirmation.dismiss(); confirmation = null; }
        if (debugDialog != null) { debugDialog.dismiss(); debugDialog = null; }
        if (actor != null) actor.post(() -> { if (manager != null) manager.cancel(); });
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        if (scroll != null) scrollPositions[selectedTab] = scroll.getScrollY();
        out.putInt("key_tab", selectedTab); out.putInt("key_generation", generation);
        out.putIntArray("key_scroll", scrollPositions); out.putBoolean("key_raw", rawExpanded);
        out.putBoolean("key_export", exportPending); out.putBoolean("key_export_awaiting", exportAwaitingResult);
        out.putString("key_export_job", exportJobId);
        out.putString("key_export_message", exportMessage);
        out.putBoolean("key_debug_paused", debugPaused);
        out.putBoolean("key_debug_export", debugExportPending);
        out.putBoolean("key_debug_export_awaiting", debugExportAwaitingResult);
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        destroyed = true; visible = false; visibilityEpoch++;
        // onStop 已复位过；这里再调一次是幂等的兜底，防止某些机型只走 destroy 不走 stop。
        leaveDebug(true);
        InductiveKeyManager current = manager;
        if (current != null) current.setForeground(false);
        main.removeCallbacksAndMessages(null);
        if (confirmation != null) { confirmation.dismiss(); confirmation = null; }
        if (debugDialog != null) { debugDialog.dismiss(); debugDialog = null; }
        Handler handler = actor;
        HandlerThread thread = actorThread;
        if (handler != null) handler.post(() -> {
            try { if (manager != null) manager.close(); }
            finally { manager = null; actorSession = null; if (thread != null) thread.quitSafely(); }
        });
        else if (thread != null) thread.quitSafely();
        preparedUi = null;
        super.onDestroy();
    }
}
