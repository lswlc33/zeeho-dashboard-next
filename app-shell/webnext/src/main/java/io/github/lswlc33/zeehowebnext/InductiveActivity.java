package io.github.lswlc33.zeehowebnext;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 测试操作在独立串行线程执行，界面只显示脱敏快照，不承担车端认证。 */
public final class InductiveActivity extends Activity {
    static final String EXTRA_VIN = "inductive_vin";
    static final String EXTRA_EPOCH = "inductive_epoch";
    static final String EXTRA_FRAME = "inductive_frame";
    private static final int REQUEST_BLUETOOTH = 2101;
    private static final String[] BASIC_TESTS = {"connection", "rssi", "hold", "reconnect", "cancel_probe"};
    private static final String[] MANUAL_TESTS = {"system_bond", "permission", "bluetooth_restore", "lifecycle", "distance", "official_compare"};

    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread controlThread;
    private Handler control;
    private volatile NativeStore.Session session;
    private volatile InductiveController controller;
    private InductiveTestPlan plan;
    private volatile InductiveDiagnostics.Trace activityTrace;
    private InductiveUi ui;
    private volatile boolean stopped;
    private volatile boolean destroyed;
    private volatile long actorRound;
    private volatile long visibilityEpoch;
    private long actorVisibilityEpoch;
    private volatile boolean roundStarted;
    private volatile boolean roundEnded;
    private volatile boolean suiteRunning;
    private volatile boolean startingRound;
    private volatile boolean endingRound;
    private volatile boolean stopRequested;
    private int suiteIndex;
    private long suiteEpoch;
    private String suiteExpected = "";
    private int suiteRole = 1;
    private volatile int selectedRole = 1;
    private int pendingRole;
    private volatile boolean bondPending;
    private int bondRole;
    private boolean bluetoothRecovery;
    private boolean sawBluetoothOff;
    private boolean lifecycleMarked;
    private boolean lifecycleLeft;
    private boolean hadFailure;
    private volatile boolean sessionCheckPending;
    private long createdAt;
    // 每轮（newController）的开始时刻。control_ready 是每轮都会发的，用 createdAt 会得到「距页面打开」的累加假值。
    private volatile long roundStartedAt;
    private volatile long firstDrawAt;
    private JSONObject status = new JSONObject();
    private JSONObject results = new JSONObject();
    private JSONObject environment = new JSONObject();
    private int phase;
    private String selectedTest = "";
    private LinearLayout page;
    private LinearLayout prepareLayer;
    private LinearLayout testsLayer;
    private LinearLayout resultsLayer;
    private LinearLayout testsList;
    private LinearLayout detailLayer;
    private TextView vehicleView;
    private TextView stateView;
    private TextView diagnosticView;
    private TextView generationView;
    private TextView ownerView;
    private TextView materialView;
    private TextView permissionView;
    private TextView adapterView;
    private TextView freshView;
    private TextView progressView;
    private TextView detailTitle;
    private TextView detailDescription;
    private TextView detailResult;
    private TextView resultSummary;
    private LinearLayout resultRows;
    private Button prepare;
    private Button next;
    private Button suite;
    private Button run;
    private Button stop;
    private Button end;
    private Button export;
    private TextView permissionAction;
    private TextView role1;
    private TextView role2;
    private final TextView[] tabs = new TextView[3];
    private final Map<String, TextView> testResults = new LinkedHashMap<>();
    private final Map<String, Button> manualActions = new LinkedHashMap<>();
    private final Runnable sessionWatch = new Runnable() {
        @Override public void run() {
            if (destroyed || stopped) return;
            if (!sessionCheckPending) {
                sessionCheckPending = true;
                postControl(() -> {
                    try { if (!stopped && controller != null) controller.checkSession(); }
                    finally { sessionCheckPending = false; }
                });
            }
            updateFreshness();
            main.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        InductiveUi.applyTheme(this);
        super.onCreate(saved);
        createdAt = SystemClock.elapsedRealtime();
        ui = new InductiveUi(this);
        ui.window();
        drawPage();
        controlThread = new HandlerThread("inductive-tests");
        controlThread.start();
        control = new Handler(controlThread.getLooper());
        String requestedVin = getIntent().getStringExtra(EXTRA_VIN);
        long requestedEpoch = getIntent().getLongExtra(EXTRA_EPOCH, -1);
        long requestedFrame = getIntent().getLongExtra(EXTRA_FRAME, -1);
        page.getViewTreeObserver().addOnDrawListener(new android.view.ViewTreeObserver.OnDrawListener() {
            @Override public void onDraw() {
                if (firstDrawAt != 0) return;
                firstDrawAt = SystemClock.elapsedRealtime();
                // 这里只记录时刻，不单独发事件：initialize() 会带上 scope=page 统一发一条，避免同一面首帧出两条。
            }
        });
        control.post(() -> initialize(requestedVin, requestedEpoch, requestedFrame));
    }

    private void initialize(String vin, long epoch, long frame) {
        if (destroyed) return;
        NativeStore.Session selected = vin == null || vin.isEmpty() ? null : NativeStore.vehicleSession(this, vin);
        if (destroyed) return;
        if (selected == null || !vin.equals(selected.vin) || selected.epoch != epoch || selected.vehicleEpoch != frame) {
            activityTrace = InductiveDiagnostics.begin(this, null, "page_open");
            diagnostic("controller_failure", "reason", "stale_session");
            main.post(() -> {
                if (destroyed) return;
                stateView.setText(R.string.inductive_lab_invalid);
                diagnosticView.setText(R.string.inductive_lab_error_scope);
                updateControls();
            });
            return;
        }
        session = selected;
        if (destroyed) return;
        newController("page_open");
        diagnostic("page_timing", "phase", "session_ready", "scope", "page",
            "durationMs", Math.max(0, SystemClock.elapsedRealtime() - createdAt));
        if (firstDrawAt != 0) diagnostic("page_timing", "phase", "ui_first_frame", "scope", "page",
            "durationMs", Math.max(0, firstDrawAt - createdAt));
        checkEnvironment(true);
        if (!stopped) controller.restore();
        main.post(() -> {
            if (destroyed) return;
            vehicleView.setText(selected.name.isEmpty() ? getString(R.string.inductive_lab_vehicle) : selected.name);
            diagnosticView.setText(R.string.inductive_lab_recording);
            showPhase(0);
            updateControls();
        });
    }

    private void newController(String reason) {
        cancelBond("test_finished");
        if (plan != null) plan.finish();
        if (controller != null) controller.close();
        bondPending = false;
        bluetoothRecovery = false; sawBluetoothOff = false;
        lifecycleMarked = false; lifecycleLeft = false;
        actorVisibilityEpoch = visibilityEpoch;
        activityTrace = InductiveDiagnostics.begin(this, session, reason);
        roundStartedAt = SystemClock.elapsedRealtime();
        final long round = ++actorRound;
        main.post(() -> {
            if (!destroyed && actorRound == round) {
                results = new JSONObject();
                status = new JSONObject();
                hadFailure = false;
                selectedRole = 1;
                ui.tabSelected(role1, true); ui.tabSelected(role2, false);
                updateControls();
            }
        });
        controller = new InductiveController(this, session, value -> {
            if (destroyed || stopped || stopRequested || endingRound || actorVisibilityEpoch != visibilityEpoch || actorRound != round) return;
            handleBond(value);
            if (plan != null) plan.changed(value);
            JSONObject prepared = copy(value);
            final long visible = actorVisibilityEpoch;
            main.post(() -> {
                if (!destroyed && !stopped && visibilityEpoch == visible && actorRound == round) render(prepared);
            });
        }, activityTrace, control);
        plan = new InductiveTestPlan(control, new InductiveTestPlan.Actions() {
            @Override public void refresh() { controller.refresh(); }
            @Override public void connect(int role) { controller.connect(role); }
            @Override public void readRssi() { controller.readRssi(); }
            @Override public void cancel() { controller.cancel(); }
            @Override public JSONObject snapshot() { return controller.snapshot(); }
            @Override public boolean available() { return !stopped && !destroyed && !stopRequested && !endingRound && actorVisibilityEpoch == visibilityEpoch; }
            @Override public String unavailableReason() { return endingRound ? "test_finished" : "activity_stopped"; }
        }, activityTrace, value -> {
            if (destroyed || actorRound != round) return;
            advanceSuite(value);
            JSONObject prepared = copy(value);
            final long visible = actorVisibilityEpoch;
            main.post(() -> {
                if (!destroyed && !stopped && visibilityEpoch == visible && actorRound == round) renderResults(prepared);
            });
        });
        plan.begin();
        // control_ready 每轮都发，必须用本轮起点计时；用 createdAt 会让第二轮/第三轮出现几千毫秒的假值。
        long base = roundStartedAt == 0 ? createdAt : roundStartedAt;
        diagnostic("page_timing", "phase", "control_ready", "scope", "round",
            "durationMs", Math.max(0, SystemClock.elapsedRealtime() - base));
    }

    private void drawPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(ui.page);
        page = ui.column();
        page.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(28));
        scroll.addView(page, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        LinearLayout top = ui.row(page);
        TextView back = ui.action(top, R.string.inductive_back);
        back.setOnClickListener(v -> finish());
        TextView vehicles = ui.action(top, R.string.inductive_change_vehicle);
        vehicles.setOnClickListener(v -> selectVehicle());
        ui.text(page, getString(R.string.inductive_lab_title), 22, false);
        ui.text(page, getString(R.string.inductive_lab_subtitle), 12, true);
        vehicleView = ui.text(page, getString(R.string.inductive_lab_vehicle), 15, false);
        LinearLayout steps = ui.row(page);
        int[] names = {R.string.inductive_step_prepare, R.string.inductive_step_tests, R.string.inductive_step_results};
        for (int i = 0; i < tabs.length; i++) {
            final int target = i;
            tabs[i] = ui.tab(steps, names[i], i == 0, () -> showPhase(target));
            tabs[i].setLayoutParams(new LinearLayout.LayoutParams(0, ui.dp(48), 1));
        }
        LinearLayout state = ui.card(page);
        stateView = ui.text(state, getString(R.string.inductive_lab_loading), 15, false);
        diagnosticView = ui.text(state, getString(R.string.inductive_lab_notice), 12, true);
        prepareLayer = ui.column(); page.addView(prepareLayer);
        testsLayer = ui.column(); page.addView(testsLayer);
        resultsLayer = ui.column(); page.addView(resultsLayer);
        drawPrepare();
        drawTests();
        drawResults();
        testsLayer.setVisibility(View.GONE);
        resultsLayer.setVisibility(View.GONE);
        updateControls();
    }

    private void drawPrepare() {
        LinearLayout info = ui.card(prepareLayer);
        ui.text(info, getString(R.string.inductive_lab_overview), 16, false);
        generationView = ui.text(info, getString(R.string.inductive_lab_generation) + " · " + getString(R.string.inductive_lab_unknown), 14, true);
        ownerView = ui.text(info, getString(R.string.inductive_lab_owner) + " · " + getString(R.string.inductive_lab_unknown), 14, true);
        materialView = ui.text(info, getString(R.string.inductive_lab_material) + " · " + getString(R.string.inductive_lab_not_read), 14, true);
        freshView = ui.text(info, getString(R.string.inductive_lab_not_read), 12, true);
        prepare = ui.button(info, R.string.inductive_lab_prepare_action, true);
        prepare.setOnClickListener(v -> startRound());
        LinearLayout phone = ui.card(prepareLayer);
        ui.text(phone, getString(R.string.inductive_lab_environment), 16, false);
        permissionView = ui.text(phone, getString(R.string.inductive_lab_permission) + " · " + getString(R.string.inductive_lab_unknown), 14, true);
        adapterView = ui.text(phone, getString(R.string.inductive_lab_adapter) + " · " + getString(R.string.inductive_lab_unknown), 14, true);
        TextView check = ui.action(phone, R.string.inductive_lab_check_environment);
        check.setOnClickListener(v -> postVisibleControl(() -> checkEnvironment(true)));
        permissionAction = ui.action(phone, R.string.inductive_lab_permission_action);
        permissionAction.setOnClickListener(v -> requestBluetooth());
        TextView settings = ui.action(phone, R.string.inductive_lab_settings_action);
        settings.setOnClickListener(v -> openSettings(false));
        LinearLayout context = ui.card(prepareLayer);
        ui.text(context, getString(R.string.inductive_lab_context), 15, false);
        ui.text(context, getString(R.string.inductive_lab_test_prerequisites), 12, true);
        TextView mark = ui.action(context, R.string.inductive_lab_mark);
        mark.setOnClickListener(v -> markObservation());
        TextView more = ui.action(context, R.string.inductive_lab_more);
        more.setOnClickListener(v -> tools());
        next = ui.button(prepareLayer, R.string.inductive_lab_next, true);
        next.setOnClickListener(v -> showPhase(1));
    }

    private void drawTests() {
        testsList = ui.column(); testsLayer.addView(testsList);
        LinearLayout roles = ui.row(testsList);
        role1 = ui.tab(roles, R.string.inductive_lab_ble1, true, () -> chooseRole(1));
        role2 = ui.tab(roles, R.string.inductive_lab_ble2, false, () -> chooseRole(2));
        role1.setLayoutParams(new LinearLayout.LayoutParams(0, ui.dp(48), 1));
        role2.setLayoutParams(new LinearLayout.LayoutParams(0, ui.dp(48), 1));
        LinearLayout basic = ui.card(testsList);
        ui.text(basic, getString(R.string.inductive_lab_tests_title), 16, false);
        ui.text(basic, getString(R.string.inductive_lab_tests_hint), 12, true);
        suite = ui.button(basic, R.string.inductive_lab_basic_action, true);
        suite.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle(R.string.inductive_lab_basic_action)
            .setMessage(R.string.inductive_lab_basic_notice).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, (dialog, which) -> startSuite()).show());
        for (String id : BASIC_TESTS) testRow(basic, id);
        LinearLayout manual = ui.card(testsList);
        ui.text(manual, getString(R.string.inductive_lab_manual_title), 16, false);
        for (String id : MANUAL_TESTS) testRow(manual, id);
        progressView = ui.text(testsList, "", 13, true);
        stop = ui.button(testsList, R.string.inductive_lab_stop, false);
        stop.setOnClickListener(v -> stopTest());
        end = ui.button(testsList, R.string.inductive_lab_end, true);
        end.setOnClickListener(v -> endRound(false));
        detailLayer = ui.column(); testsLayer.addView(detailLayer); detailLayer.setVisibility(View.GONE);
        TextView back = ui.action(detailLayer, R.string.inductive_lab_back_list);
        back.setOnClickListener(v -> { selectedTest = ""; testsList.setVisibility(View.VISIBLE); detailLayer.setVisibility(View.GONE); });
        LinearLayout detail = ui.card(detailLayer);
        detailTitle = ui.text(detail, "", 18, false);
        detailDescription = ui.text(detail, "", 14, true);
        detailResult = ui.text(detail, getString(R.string.inductive_lab_not_run), 14, false);
        run = ui.button(detail, R.string.inductive_lab_run, true);
        run.setOnClickListener(v -> runTest(selectedTest));
        manualButton(detail, "system_bond", R.string.inductive_lab_bond_start, this::confirmPair);
        manualButton(detail, "permission", R.string.inductive_lab_permission_action, this::requestBluetooth);
        manualButton(detail, "permission_settings", R.string.inductive_lab_permissions_settings, () -> openSettings(true));
        manualButton(detail, "bluetooth_restore", R.string.inductive_lab_settings_action, () -> {
            postVisibleControl(() -> { bluetoothRecovery = true; checkEnvironment(true); });
            openSettings(false);
        });
        manualButton(detail, "environment", R.string.inductive_lab_check_environment, () -> postVisibleControl(() -> checkEnvironment(true)));
        manualButton(detail, "lifecycle", R.string.inductive_lab_lifecycle_action, this::confirmLifecycle);
        manualButton(detail, "distance", R.string.inductive_lab_record, this::recordDistance);
        manualButton(detail, "official_compare", R.string.inductive_lab_official_action, this::officialComparison);
        Button cancel = ui.button(detailLayer, R.string.inductive_lab_stop, false);
        cancel.setOnClickListener(v -> stopTest());
    }

    private void manualButton(LinearLayout parent, String key, int title, Runnable action) {
        Button button = ui.button(parent, title, false);
        button.setOnClickListener(v -> action.run());
        button.setVisibility(View.GONE);
        manualActions.put(key, button);
    }

    private void testRow(LinearLayout parent, String id) {
        LinearLayout row = ui.column();
        row.setPadding(0, ui.dp(10), 0, ui.dp(10));
        parent.addView(row);
        ui.text(row, getString(testTitle(id)), 15, false);
        TextView outcome = ui.text(row, getString(R.string.inductive_lab_not_run), 12, true);
        testResults.put(id, outcome);
        row.setMinimumHeight(ui.dp(56));
        row.setOnClickListener(v -> showTest(id));
        row.setContentDescription(getString(testTitle(id)));
    }

    private void drawResults() {
        LinearLayout summary = ui.card(resultsLayer);
        ui.text(summary, getString(R.string.inductive_lab_results_title), 18, false);
        resultSummary = ui.text(summary, getString(R.string.inductive_lab_empty_results), 14, false);
        ui.text(summary, getString(R.string.inductive_lab_results_notice), 12, true);
        export = ui.button(summary, R.string.inductive_lab_export, true);
        export.setOnClickListener(v -> endRound(true));
        TextView newRound = ui.action(summary, R.string.inductive_lab_new_round);
        newRound.setOnClickListener(v -> { showPhase(0); startRound(); });
        resultRows = ui.column(); resultsLayer.addView(resultRows);
    }

    private void showPhase(int target) {
        if (destroyed || stopped) return;
        phase = target;
        prepareLayer.setVisibility(target == 0 ? View.VISIBLE : View.GONE);
        testsLayer.setVisibility(target == 1 ? View.VISIBLE : View.GONE);
        resultsLayer.setVisibility(target == 2 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < tabs.length; i++) ui.tabSelected(tabs[i], target == i);
        if (target == 2) updateResultRows();
    }

    private void chooseRole(int role) {
        if (suiteRunning || bondPending || results.optBoolean("running")) {
            toast(R.string.inductive_lab_stop_first); return;
        }
        selectedRole = role;
        ui.tabSelected(role1, role == 1); ui.tabSelected(role2, role == 2);
        updateControls(); updateTestRows();
    }

    private void showTest(String id) {
        selectedTest = id;
        testsList.setVisibility(View.GONE); detailLayer.setVisibility(View.VISIBLE);
        detailTitle.setText(testTitle(id)); detailDescription.setText(testDescription(id));
        for (Map.Entry<String, Button> entry : manualActions.entrySet()) {
            String key = entry.getKey();
            boolean visible = key.equals(id) || "environment".equals(key) && ("permission".equals(id) || "bluetooth_restore".equals(id))
                || "permission_settings".equals(key) && "permission".equals(id);
            entry.getValue().setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        run.setText("system_bond".equals(id) ? R.string.inductive_test_connection : "distance".equals(id) ? R.string.inductive_test_rssi : R.string.inductive_lab_run);
        run.setVisibility(isAutomatic(id) || "system_bond".equals(id) || "distance".equals(id) ? View.VISIBLE : View.GONE);
        updateControls(); updateTestRows();
    }

    private void startRound() {
        if (destroyed || stopped || startingRound || endingRound || stopRequested) return;
        final long visible = visibilityEpoch;
        final long previousRound = actorRound;
        startingRound = true;
        updateControls();
        postControl(() -> {
            try {
                if (session == null || stopped || visibilityEpoch != visible || actorRound != previousRound
                        || !NativeStore.sameVehicle(this, session)) return;
                if (destroyed || stopped || visibilityEpoch != visible || actorRound != previousRound) return;
                suiteRunning = false; suiteEpoch++; suiteExpected = "";
                roundStarted = true; roundEnded = false;
                newController("new_test");
                checkEnvironment(true);
                plan.run("materials", 1);
            } finally {
                startingRound = false;
                main.post(() -> {
                    if (!destroyed && !stopped && visibilityEpoch == visible) {
                        showPhase(0); selectedTest = "";
                        testsList.setVisibility(View.VISIBLE); detailLayer.setVisibility(View.GONE);
                        updateControls();
                    }
                });
            }
        });
    }

    private void runTest(String id) {
        final int role = selectedRole;
        if ("system_bond".equals(id)) id = "connection";
        else if ("distance".equals(id)) id = "rssi";
        final String test = id;
        postVisibleControl(() -> {
            if (plan == null || !roundStarted || roundEnded || suiteRunning || bondPending || stopRequested || endingRound) return;
            checkEnvironment(false);
            plan.run(test, role);
        });
    }

    private void startSuite() {
        final int role = selectedRole;
        postVisibleControl(() -> {
            if (plan == null || !roundStarted || roundEnded || suiteRunning || bondPending || stopRequested || endingRound || plan.snapshot().optBoolean("running")) return;
            suiteRunning = true; suiteIndex = 0; suiteRole = role; suiteEpoch++; suiteExpected = "";
            nextSuite();
        });
    }

    private void nextSuite() {
        if (!suiteRunning || stopped || destroyed || actorVisibilityEpoch != visibilityEpoch || plan == null) return;
        if (suiteIndex >= BASIC_TESTS.length) {
            suiteRunning = false; suiteExpected = "";
            main.post(() -> { if (!destroyed) { progressView.setText(R.string.inductive_lab_ready); updateControls(); } });
            return;
        }
        suiteExpected = BASIC_TESTS[suiteIndex];
        plan.run(suiteExpected, suiteRole);
    }

    private void advanceSuite(JSONObject value) {
        if (!suiteRunning || suiteExpected.isEmpty() || value.optBoolean("running")) return;
        JSONObject entry = result(value, suiteExpected, suiteRole);
        if (entry == null) return;
        String outcome = entry.optString("outcome", "not_run");
        if ("not_run".equals(outcome) || "running".equals(outcome)) return;
        suiteExpected = "";
        if (!("passed".equals(outcome) || "observed".equals(outcome))) {
            suiteRunning = false;
            main.post(() -> { if (!destroyed) { progressView.setText(R.string.inductive_lab_suite_paused); updateControls(); } });
            return;
        }
        suiteIndex++;
        final long epoch = suiteEpoch;
        control.postDelayed(() -> { if (!destroyed && !stopped && suiteEpoch == epoch) nextSuite(); }, 250);
    }

    private void stopTest() {
        if (destroyed || stopped || stopRequested) return;
        pendingRole = 0; stopRequested = true;
        InductiveController current = controller;
        if (current != null) current.invalidatePending();
        updateControls();
        postControl(() -> {
            suiteRunning = false; suiteEpoch++; suiteExpected = "";
            cancelBond("user_cancelled");
            if (plan != null) plan.cancel(); else if (controller != null) controller.cancel();
            stopRequested = false;
            JSONObject prepared = plan == null ? new JSONObject() : copy(plan.snapshot());
            JSONObject vehicle = controller == null ? new JSONObject() : copy(controller.snapshot());
            main.post(() -> { if (!destroyed && !stopped) { render(vehicle); renderResults(prepared); } });
        });
    }

    private void endRound(boolean openLogs) {
        if (destroyed || stopped || endingRound || startingRound || stopRequested || activityTrace == null) return;
        final long visible = visibilityEpoch;
        final long round = actorRound;
        endingRound = true;
        InductiveController current = controller;
        if (current != null) current.invalidatePending();
        updateControls();
        postControl(() -> {
            if (stopped || visibilityEpoch != visible || actorRound != round || activityTrace == null) {
                endingRound = false;
                main.post(() -> { if (!destroyed) updateControls(); });
                return;
            }
            suiteRunning = false; suiteEpoch++; suiteExpected = "";
            cancelBond("test_finished");
            if (plan != null) plan.finish();
            else if (controller != null) controller.cancel();
            roundEnded = true;
            diagnostic("user_action", "operation", openLogs ? "view_log" : "close", "reason", "test_finished");
            main.post(() -> {
                endingRound = false;
                if (destroyed || stopped || visibilityEpoch != visible || actorRound != round || isFinishing()) return;
                showPhase(2); updateControls();
                if (openLogs) startActivity(new Intent(this, InductiveDiagnosticsActivity.class));
            });
        });
    }

    private void render(JSONObject value) {
        status = value;
        stateView.setText(stateText(value.optString("state", "idle")));
        int generation = value.optInt("generation", -1);
        String version = generation == 0 ? getString(R.string.inductive_generation_off)
            : generation >= 1 && generation <= 3 ? getString(R.string.inductive_generation, generation)
            : getString(R.string.inductive_generation_unknown);
        generationView.setText(getString(R.string.inductive_lab_generation) + " · " + version);
        ownerView.setText(getString(R.string.inductive_lab_owner) + " · " + getString(value.optBoolean("ownerVerified")
            ? R.string.inductive_owner_verified : R.string.inductive_owner_pending));
        materialView.setText(getString(R.string.inductive_lab_material) + " · " + getString(value.optBoolean("materialAvailable")
            ? R.string.inductive_material_saved : R.string.inductive_material_missing));
        String error = value.optString("error", "");
        if (!error.isEmpty()) hadFailure = true;
        diagnosticView.setText(!error.isEmpty() ? errorText(error) : getString(hadFailure
            ? R.string.inductive_lab_failure_saved : roundEnded ? R.string.inductive_lab_result_end : R.string.inductive_lab_recording));
        updateFreshness(); updateControls();
    }

    private void renderResults(JSONObject value) {
        results = value;
        boolean running = value.optBoolean("running");
        if (running) {
            String id = value.optString("testId", "connection");
            progressView.setText(suiteRunning ? getString(R.string.inductive_lab_suite_running, suiteIndex + 1, BASIC_TESTS.length, getString(testTitle(id)))
                : getString(R.string.inductive_lab_running, getString(testTitle(id))));
        } else if (!suiteRunning) {
            JSONObject last = result(value, value.optString("testId"), value.optInt("role"));
            if (last != null && !"not_run".equals(last.optString("outcome"))) {
                progressView.setText(getString(testTitle(last.optString("testId"))) + " · " + getString(outcomeText(last.optString("outcome"))));
                if ("failed".equals(last.optString("outcome"))) {
                    hadFailure = true;
                    diagnosticView.setText(R.string.inductive_lab_failure_saved);
                }
            }
        }
        updateTestRows(); updateControls();
        if (phase == 2) updateResultRows();
    }

    private void updateControls() {
        boolean ready = session != null && controller != null && !"stale_session".equals(status.optString("state"));
        boolean transition = startingRound || endingRound || stopRequested;
        boolean running = suiteRunning || bondPending || results.optBoolean("running") || transition;
        boolean loading = "loading".equals(status.optString("state")) || "deleting".equals(status.optString("state"));
        prepare.setEnabled(ready && !running && !loading);
        next.setEnabled(ready && roundStarted && !loading);
        suite.setEnabled(ready && roundStarted && !roundEnded && !running && !loading && status.optBoolean("canConnect") && roleAvailable(status, selectedRole));
        run.setEnabled(ready && roundStarted && !roundEnded && !running && !loading && status.optBoolean("canConnect") && roleAvailable(status, selectedRole));
        stop.setEnabled(ready && !roundEnded && !transition);
        end.setEnabled(ready && roundStarted && !roundEnded && !transition);
        export.setEnabled(activityTrace != null && !transition);
        role2.setEnabled(ready && !running && status.optInt("generation") == 3 && roleAvailable(status, 2));
        role2.setAlpha(role2.isEnabled() ? 1 : .45f);
        role1.setEnabled(!running);
        Button bond = manualActions.get("system_bond");
        if (bond != null) bond.setEnabled(ready && !running && !roundEnded && status.optBoolean("canSystemPair"));
        for (Map.Entry<String, Button> entry : manualActions.entrySet()) if (!"system_bond".equals(entry.getKey())) entry.getValue().setEnabled(ready && !running && !roundEnded);
        permissionAction.setVisibility(environment.optBoolean("permission") ? View.GONE : View.VISIBLE);
        permissionAction.setEnabled(session != null && !destroyed && !stopped && pendingRole == 0);
        tabs[1].setEnabled(ready && roundStarted);
        tabs[2].setEnabled(activityTrace != null);
    }

    private void updateFreshness() {
        long fetched = status.optLong("fetchedAt", 0), age = System.currentTimeMillis() - fetched;
        if (!roundStarted || fetched <= 0) freshView.setText(R.string.inductive_lab_not_read);
        else if (age < 0 || age > 5 * 60_000L || !status.optBoolean("authorizationFresh")) freshView.setText(R.string.inductive_lab_expired);
        else freshView.setText(getString(R.string.inductive_lab_fresh, Math.max(0, (5 * 60_000L - age) / 1000)));
    }

    private void updateTestRows() {
        for (Map.Entry<String, TextView> row : testResults.entrySet()) {
            JSONObject entry = result(results, row.getKey(), selectedRole);
            String outcome = entry == null ? "not_run" : entry.optString("outcome", "not_run");
            row.getValue().setText(outcomeText(outcome)); ui.tone(row.getValue(), outcome);
        }
        if (!selectedTest.isEmpty()) {
            JSONObject entry = result(results, selectedTest, selectedRole);
            detailResult.setText(entry == null ? getString(R.string.inductive_lab_not_run) : resultText(entry));
        }
    }

    private void updateResultRows() {
        resultRows.removeAllViews();
        int recorded = 0, failed = 0, untested = 0;
        for (String id : InductiveTestPlan.TESTS) {
            int role = "environment".equals(id) ? 0 : "materials".equals(id) ? 1 : selectedRole;
            JSONObject entry = result(results, id, role);
            String outcome = entry == null ? "not_run" : entry.optString("outcome", "not_run");
            if ("not_run".equals(outcome)) untested++; else recorded++;
            if ("failed".equals(outcome)) failed++;
            LinearLayout card = ui.card(resultRows);
            ui.text(card, getString(testTitle(id)), 14, false);
            TextView value = ui.text(card, entry == null ? getString(R.string.inductive_lab_not_run) : resultText(entry), 12, true);
            ui.tone(value, outcome);
        }
        resultSummary.setText(getString(R.string.inductive_lab_results_count, recorded, failed, untested));
    }

    private String resultText(JSONObject entry) {
        String text = getString(outcomeText(entry.optString("outcome", "not_run")));
        long duration = entry.optLong("durationMs", 0);
        if (duration > 0) text += " · " + getString(R.string.inductive_lab_elapsed, duration / 1000);
        int samples = entry.optInt("samples", 0);
        if (samples > 0 && entry.has("rssiMin") && entry.has("rssiMax")) text += "\n" + getString(R.string.inductive_lab_samples, samples, entry.optInt("rssiMin"), entry.optInt("rssiMax"));
        int connections = entry.optInt("connectionCount", 0);
        if (connections > 0) text += "\n" + getString(R.string.inductive_lab_connections, connections);
        if ("failed".equals(entry.optString("outcome")) || "skipped".equals(entry.optString("outcome"))) text += "\n" + errorText(entry.optString("reason", "unknown"));
        if ("cancel_probe".equals(entry.optString("testId")) && "observed".equals(entry.optString("outcome"))) text += "\n" + getString(R.string.inductive_test_cancel_probe_desc);
        return text;
    }

    private void checkEnvironment(boolean record) {
        if (session == null || destroyed) return;
        boolean permission = bluetoothPermission();
        boolean available = false, enabled = false;
        try {
            BluetoothManager manager = getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            available = adapter != null;
            if (permission && adapter != null) enabled = adapter.isEnabled();
        } catch (RuntimeException ignored) { }
        JSONObject value = new JSONObject();
        try { value.put("permission", permission).put("available", available).put("enabled", enabled); } catch (Exception ignored) { }
        diagnostic("environment", "permission", permission, "available", available, "enabled", enabled);
        if (record && plan != null && !roundEnded) {
            plan.record("environment", 0, "observed", "environment_checked");
            plan.record("permission", selectedRole, "observed", permission ? "permission_granted" : "permission_denied");
            if (bluetoothRecovery && permission) {
                if (!enabled) { sawBluetoothOff = true; plan.record("bluetooth_restore", selectedRole, "observed", "bluetooth_off"); }
                else plan.record("bluetooth_restore", selectedRole, "observed", sawBluetoothOff ? "bluetooth_restored" : "bluetooth_on");
            }
        }
        JSONObject prepared = copy(value);
        main.post(() -> {
            if (destroyed) return;
            environment = prepared;
            permissionView.setText(getString(R.string.inductive_lab_permission) + " · " + getString(prepared.optBoolean("permission") ? R.string.inductive_lab_yes : R.string.inductive_lab_no));
            adapterView.setText(getString(R.string.inductive_lab_adapter) + " · " + getString(!prepared.optBoolean("available") ? R.string.inductive_bluetooth_unavailable
                : prepared.optBoolean("enabled") ? R.string.inductive_lab_yes : R.string.inductive_bluetooth_disabled));
            updateControls();
        });
    }

    private boolean bluetoothPermission() {
        return Build.VERSION.SDK_INT >= 31 ? checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            : checkSelfPermission(Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestBluetooth() {
        if (destroyed || stopped || session == null || pendingRole != 0) return;
        if (Build.VERSION.SDK_INT < 31 || bluetoothPermission()) {
            postControl(() -> checkEnvironment(true)); return;
        }
        pendingRole = selectedRole;
        final int role = pendingRole;
        updateControls();
        postControl(() -> diagnostic("permission_request", "operation", "permission_request", "role", role, "requestCode", REQUEST_BLUETOOTH));
        requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code != REQUEST_BLUETOOTH || destroyed || isFinishing()) return;
        final int role = pendingRole; pendingRole = 0;
        final boolean granted = grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED;
        updateControls();
        postControl(() -> {
            boolean current = role != 0 && !stopped && session != null && NativeStore.sameVehicle(this, session);
            diagnostic("permission_result", "operation", "permission_result", "role", role, "permission", granted, "stale", !current);
            if (role == 0) checkEnvironment(true);
            if (!current) return;
            if (plan != null && !roundEnded) plan.record("permission", role, "observed", granted ? "permission_granted" : "permission_denied");
            checkEnvironment(true);
            main.post(() -> { if (!destroyed) toast(granted ? R.string.inductive_lab_permission_ready : R.string.inductive_permission_denied); });
        });
    }

    private void openSettings(boolean permission) {
        postControl(() -> diagnostic("user_action", "operation", "settings_open", "reason", permission ? "app_settings" : "bluetooth_settings"));
        try {
            Intent intent = permission ? new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(android.net.Uri.parse("package:" + getPackageName()))
                : new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
            startActivity(intent);
        } catch (RuntimeException unavailable) { toast(R.string.inductive_bluetooth_unavailable); }
    }

    private void confirmPair() {
        final int role = selectedRole;
        final long visible = visibilityEpoch;
        final long round = actorRound;
        new AlertDialog.Builder(this).setTitle(R.string.inductive_lab_bond_start).setMessage(R.string.inductive_pair_notice)
            .setNegativeButton(android.R.string.cancel, (dialog, which) -> postVisibleControl(visible, round, () -> {
                if (plan != null && !roundEnded) plan.record("system_bond", role, "cancelled", "system_prompt_rejected");
            })).setPositiveButton(android.R.string.ok, (dialog, which) -> postVisibleControl(visible, round, () -> {
                if (controller == null || roundEnded || !roundStarted || endingRound || stopRequested || bondPending
                        || suiteRunning || plan == null || plan.snapshot().optBoolean("running")) return;
                JSONObject value = controller.snapshot();
                JSONArray bonds = value.optJSONArray("bondStates");
                if (bonds != null && bonds.optInt(role - 1, -1) == BluetoothDevice.BOND_BONDED) {
                    plan.record("system_bond", role, "observed", "already_bonded"); return;
                }
                if (value.optInt("selectedRole") != role || !value.optBoolean("canSystemPair")) {
                    plan.record("system_bond", role, "skipped", "system_pairing_not_available"); return;
                }
                bondPending = true; bondRole = role;
                diagnostic("user_action", "operation", "pair", "role", role);
                controller.pair();
            })).show();
    }

    private void cancelBond(String reason) {
        if (!bondPending) return;
        bondPending = false;
        if (plan != null) plan.record("system_bond", bondRole, "cancelled", reason);
    }

    private void handleBond(JSONObject value) {
        if (!bondPending || plan == null || value.optInt("selectedRole") != bondRole) return;
        String state = value.optString("state");
        if ("system_bonded_protocol_pending".equals(state)) {
            bondPending = false; plan.record("system_bond", bondRole, "observed", "system_bonded");
        } else if ("error".equals(state) || "system_pairing_timeout_protocol_pending".equals(state)
                || "system_pairing_failed_protocol_pending".equals(state) || !value.optString("error").isEmpty()) {
            bondPending = false;
            String reason = value.optString("error", "unknown");
            plan.record("system_bond", bondRole, "failed", InductiveTestPlan.validReason(reason) ? reason : "unknown");
        }
    }

    private void confirmLifecycle() {
        final long visible = visibilityEpoch;
        final long round = actorRound;
        new AlertDialog.Builder(this).setTitle(R.string.inductive_test_lifecycle).setMessage(R.string.inductive_lab_lifecycle_notice)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, (dialog, which) -> postVisibleControl(visible, round, () -> {
                if (roundEnded) return;
                lifecycleMarked = true; lifecycleLeft = false;
                diagnostic("test_observation", "stage", "before", "role", selectedRole);
            })).show();
    }

    private void recordDistance() {
        final long visible = visibilityEpoch;
        final long round = actorRound;
        int[] names = {R.string.inductive_lab_distance_near, R.string.inductive_lab_distance_away, R.string.inductive_lab_distance_return};
        String[] labels = new String[names.length];
        for (int i = 0; i < names.length; i++) labels[i] = getString(names[i]);
        final int role = selectedRole;
        new AlertDialog.Builder(this).setTitle(R.string.inductive_test_distance).setItems(labels, (dialog, which) -> postVisibleControl(visible, round, () -> {
            if (plan != null && !roundEnded) plan.record("distance", role, "observed", which == 1 ? "distance_far" : "distance_near");
        })).show();
    }

    private void officialComparison() {
        final int role = selectedRole;
        final long visible = visibilityEpoch;
        final long round = actorRound;
        stopTest();
        int[] names = {R.string.inductive_mark_official_closed, R.string.inductive_mark_official_background,
            R.string.inductive_lab_official_success, R.string.inductive_lab_official_failure, R.string.inductive_lab_official_unknown};
        String[] labels = new String[names.length];
        for (int i = 0; i < names.length; i++) labels[i] = getString(names[i]);
        new AlertDialog.Builder(this).setTitle(R.string.inductive_test_official_compare).setMessage(R.string.inductive_lab_official_notice)
            .setPositiveButton(android.R.string.ok, (first, ignored) -> new AlertDialog.Builder(this)
                .setTitle(R.string.inductive_lab_manual_hint).setItems(labels, (dialog, which) -> postVisibleControl(visible, round, () -> {
                    String[] reasons = {"official_closed", "official_background", "official_pair_success", "official_pair_failure", "unknown"};
                    if (plan != null && !roundEnded) plan.record("official_compare", role, "observed", reasons[which]);
                })).show()).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void markObservation() {
        final long visible = visibilityEpoch;
        final long round = actorRound;
        String[] stages = {"vehicle_locked", "vehicle_awake", "official_closed", "official_background", "near_vehicle", "system_prompt_shown",
            "system_prompt_accepted", "system_prompt_rejected", "observed_no_unlock", "test_finished"};
        int[] names = {R.string.inductive_mark_locked, R.string.inductive_mark_awake, R.string.inductive_mark_official_closed, R.string.inductive_mark_official_background,
            R.string.inductive_mark_near, R.string.inductive_mark_prompt, R.string.inductive_mark_accepted, R.string.inductive_mark_rejected, R.string.inductive_mark_no_unlock, R.string.inductive_mark_finished};
        String[] labels = new String[names.length];
        for (int i = 0; i < names.length; i++) labels[i] = getString(names[i]);
        final int role = selectedRole;
        new AlertDialog.Builder(this).setTitle(R.string.inductive_lab_mark).setItems(labels, (dialog, which) -> postVisibleControl(visible, round, () -> diagnostic("test_observation", "stage", stages[which], "role", role))).show();
    }

    private void tools() {
        final long visible = visibilityEpoch;
        final long round = actorRound;
        int[] names = {R.string.inductive_lab_more, R.string.inductive_lab_settings_action, R.string.inductive_lab_forget_local};
        String[] labels = new String[names.length];
        for (int i = 0; i < names.length; i++) labels[i] = getString(names[i]);
        new AlertDialog.Builder(this).setTitle(R.string.inductive_lab_tools).setItems(labels, (dialog, which) -> {
            if (which == 0) new AlertDialog.Builder(this).setMessage(R.string.inductive_lab_more_notice).setPositiveButton(android.R.string.ok, null).show();
            else if (which == 1) openSettings(false);
            else new AlertDialog.Builder(this).setTitle(R.string.inductive_lab_forget_local).setMessage(R.string.inductive_forget_notice)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, (confirm, ignored) -> postVisibleControl(visible, round, () -> {
                    if (controller == null || endingRound) return;
                    suiteRunning = false; suiteEpoch++;
                    cancelBond("user_cancelled");
                    if (plan != null) plan.cancel();
                    controller.forget();
                    roundStarted = false;
                })).show();
        }).show();
    }

    private void selectVehicle() {
        postVisibleControl(() -> {
            if (controller == null || suiteRunning || bondPending || stopRequested || endingRound
                    || plan != null && plan.snapshot().optBoolean("running")) return;
            final long visible = visibilityEpoch;
            final long round = actorRound;
            List<NativeStore.Session> choices = NativeStore.vehicleSessions(this);
            String[] labels = new String[choices.size()];
            for (int i = 0; i < choices.size(); i++) labels[i] = choices.get(i).name.isEmpty() ? getString(R.string.inductive_lab_vehicle) : choices.get(i).name;
            main.post(() -> {
                if (destroyed || stopped || isFinishing()) return;
                new AlertDialog.Builder(this).setTitle(R.string.inductive_change_vehicle).setItems(labels, (dialog, index) -> postVisibleControl(visible, round, () -> {
                    NativeStore.Session target = choices.get(index);
                    if (!NativeStore.sameVehicle(this, target)) return;
                    cancelBond("vehicle_selected");
                    if (plan != null) plan.finish();
                    controller.close();
                    Intent intent = new Intent(this, InductiveActivity.class).putExtra(EXTRA_VIN, target.vin)
                        .putExtra(EXTRA_EPOCH, target.epoch).putExtra(EXTRA_FRAME, target.vehicleEpoch);
                    main.post(() -> { if (!destroyed && !isFinishing()) { startActivity(intent); finish(); } });
                })).show();
            });
        });
    }

    private void diagnostic(String kind, Object... fields) { if (activityTrace != null) activityTrace.event(kind, fields); }
    private void postVisibleControl(Runnable work) { postVisibleControl(visibilityEpoch, actorRound, work); }
    private void postVisibleControl(long visible, long round, Runnable work) {
        postControl(() -> {
            if (!stopped && visibilityEpoch == visible && actorVisibilityEpoch == visible && actorRound == round) work.run();
        });
    }
    private void postControl(Runnable work) {
        Handler handler = control;
        if (handler != null && !destroyed) handler.post(() -> { if (!destroyed) work.run(); });
    }
    private static JSONObject copy(JSONObject value) { try { return new JSONObject(value.toString()); } catch (Exception ignored) { return new JSONObject(); } }
    private static JSONObject result(JSONObject value, String id, int role) {
        JSONArray rows = value.optJSONArray("results");
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject entry = rows.optJSONObject(i);
            if (entry != null && id.equals(entry.optString("testId")) && entry.optInt("role") == role) return entry;
        }
        return null;
    }
    private static boolean isAutomatic(String id) {
        for (String test : BASIC_TESTS) if (test.equals(id)) return true;
        return "materials".equals(id);
    }
    private static boolean roleAvailable(JSONObject value, int role) {
        JSONArray rows = value.optJSONArray("roles");
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject entry = rows.optJSONObject(i);
            if (entry != null && entry.optInt("role") == role) return entry.optBoolean("available");
        }
        return false;
    }
    private void toast(int string) { android.widget.Toast.makeText(this, string, android.widget.Toast.LENGTH_SHORT).show(); }

    private static int outcomeText(String outcome) {
        switch (outcome) {
            case "running": return R.string.inductive_lab_preparing;
            case "passed": return R.string.inductive_lab_passed;
            case "failed": return R.string.inductive_lab_failed;
            case "skipped": return R.string.inductive_lab_skipped;
            case "cancelled": return R.string.inductive_lab_cancelled;
            case "observed": return R.string.inductive_lab_observed;
            default: return R.string.inductive_lab_not_run;
        }
    }

    private static int testTitle(String id) {
        switch (id) {
            case "environment": return R.string.inductive_test_environment;
            case "materials": return R.string.inductive_test_materials;
            case "rssi": return R.string.inductive_test_rssi;
            case "hold": return R.string.inductive_test_hold;
            case "reconnect": return R.string.inductive_test_reconnect;
            case "cancel_probe": return R.string.inductive_test_cancel_probe;
            case "permission": return R.string.inductive_test_permission;
            case "bluetooth_restore": return R.string.inductive_test_bluetooth_restore;
            case "lifecycle": return R.string.inductive_test_lifecycle;
            case "distance": return R.string.inductive_test_distance;
            case "official_compare": return R.string.inductive_test_official_compare;
            case "system_bond": return R.string.inductive_test_system_bond;
            default: return R.string.inductive_test_connection;
        }
    }

    private static int testDescription(String id) {
        switch (id) {
            case "environment": return R.string.inductive_test_environment_desc;
            case "materials": return R.string.inductive_test_materials_desc;
            case "rssi": return R.string.inductive_test_rssi_desc;
            case "hold": return R.string.inductive_test_hold_desc;
            case "reconnect": return R.string.inductive_test_reconnect_desc;
            case "cancel_probe": return R.string.inductive_test_cancel_probe_desc;
            case "permission": return R.string.inductive_test_permission_desc;
            case "bluetooth_restore": return R.string.inductive_test_bluetooth_restore_desc;
            case "lifecycle": return R.string.inductive_test_lifecycle_desc;
            case "distance": return R.string.inductive_test_distance_desc;
            case "official_compare": return R.string.inductive_test_official_compare_desc;
            case "system_bond": return R.string.inductive_test_system_bond_desc;
            default: return R.string.inductive_test_connection_desc;
        }
    }

    private static int stateText(String state) {
        switch (state) {
            case "loading": return R.string.inductive_state_loading;
            case "cached": return R.string.inductive_state_cached;
            case "configured": return R.string.inductive_state_configured;
            case "connecting": case "connecting_protocol_pending": case "discovering_services_protocol_pending": return R.string.inductive_state_connecting;
            case "connected_unverified": return R.string.inductive_state_connected;
            case "bonding": case "system_bonding_protocol_pending": case "system_pairing_requested_protocol_pending": return R.string.inductive_state_bonding;
            case "system_bonded_protocol_pending": return R.string.inductive_state_bonded;
            case "system_pairing_timeout_protocol_pending": case "system_pairing_failed_protocol_pending": case "unsupported_service": return R.string.inductive_state_error;
            case "needs_refresh": return R.string.inductive_state_refresh;
            case "stale_session": return R.string.inductive_state_stale;
            case "not_authorized": return R.string.inductive_state_unauthorized;
            case "deleting": return R.string.inductive_state_deleting;
            case "error": return R.string.inductive_state_error;
            default: return R.string.inductive_lab_start_prompt;
        }
    }

    private String errorText(String error) {
        switch (error) {
            case "need_bluetooth_permission": case "permission_denied": case "bluetooth_permission_denied": return getString(R.string.inductive_permission_denied);
            case "bluetooth_disabled": return getString(R.string.inductive_bluetooth_disabled);
            case "bluetooth_unavailable": return getString(R.string.inductive_bluetooth_unavailable);
            case "owner_not_verified": case "authorization_expired": case "authorization_expired_locally": return getString(R.string.inductive_owner_pending);
            case "stale_session": case "identity_changed": return getString(R.string.inductive_lab_error_scope);
            case "materials_timeout": case "vehicle_fetch_failed": case "settings_fetch_failed": case "invalid_vehicle_data": return getString(R.string.inductive_lab_error_materials);
            case "gatt_connection_timeout": case "service_discovery_failed": case "gatt_connection_failed": case "gatt_disconnected": return getString(R.string.inductive_lab_error_connection_timeout);
            case "rssi_timeout": case "rssi_sample_timeout": case "rssi_test_timeout": return getString(R.string.inductive_lab_error_rssi_timeout);
            case "rssi_sample_gap": case "rssi_value_unavailable": case "rssi_read_failed": return getString(R.string.inductive_lab_error_rssi_unavailable);
            case "hold_observation_unavailable": return getString(R.string.inductive_lab_error_hold);
            case "reconnect_timeout": return getString(R.string.inductive_lab_error_reconnect);
            case "operation_not_started": case "superseded": case "no_connection": return getString(R.string.inductive_lab_error_operation);
            case "vault_unavailable": return getString(R.string.inductive_vault_failed);
            case "unsupported_service": case "protocol_service_missing": return getString(R.string.inductive_service_missing);
            case "missing_bluetooth_address": return getString(R.string.inductive_address_missing);
            case "generation_unknown": case "system_pairing_not_available": return getString(R.string.inductive_generation_unknown);
            case "material_missing": return getString(R.string.inductive_material_missing);
            default: return getString(R.string.inductive_retry_notice);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        stopped = false; AppState.foreground = true;
        final long visible = visibilityEpoch;
        postControl(() -> {
            if (stopped || visibilityEpoch != visible) return;
            actorVisibilityEpoch = visible;
            diagnostic("activity_lifecycle", "reason", "activity_resumed");
            checkEnvironment(true);
            if (lifecycleMarked && lifecycleLeft && plan != null && !roundEnded) {
                plan.record("lifecycle", selectedRole, "observed", "page_returned"); lifecycleMarked = false;
            }
            if (controller != null) controller.checkSession();
        });
        main.removeCallbacks(sessionWatch); main.postDelayed(sessionWatch, 1000);
    }

    @Override protected void onPause() {
        AppState.foreground = false;
        postControl(() -> diagnostic("activity_lifecycle", "reason", "activity_paused"));
        super.onPause();
    }

    @Override protected void onStop() {
        stopped = true; pendingRole = 0; visibilityEpoch++;
        InductiveController current = controller;
        if (current != null) current.invalidatePending();
        main.removeCallbacks(sessionWatch);
        postControl(() -> {
            suiteRunning = false; suiteEpoch++; suiteExpected = "";
            diagnostic("activity_lifecycle", "reason", "activity_stopped");
            if (lifecycleMarked && plan != null && !roundEnded) {
                lifecycleLeft = true; plan.record("lifecycle", selectedRole, "observed", "page_left");
            }
            cancelBond("activity_stopped");
            if (plan != null) plan.stop("activity_stopped"); else if (controller != null) controller.cancel();
            stopRequested = false;
            JSONObject prepared = plan == null ? new JSONObject() : copy(plan.snapshot());
            main.post(() -> { if (!destroyed) { renderResults(prepared); updateControls(); } });
        });
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("test_phase", phase);
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        destroyed = true; stopped = true; pendingRole = 0; visibilityEpoch++;
        InductiveController current = controller;
        if (current != null) current.invalidatePending();
        main.removeCallbacksAndMessages(null);
        Handler handler = control;
        HandlerThread thread = controlThread;
        if (handler != null) handler.post(() -> {
            suiteRunning = false; suiteEpoch++;
            cancelBond("activity_destroyed");
            diagnostic("activity_lifecycle", "reason", "activity_destroyed");
            if (plan != null) plan.finish();
            if (controller != null) controller.close();
            if (thread != null) thread.quitSafely();
        });
        else if (thread != null) thread.quitSafely();
        super.onDestroy();
    }
}
