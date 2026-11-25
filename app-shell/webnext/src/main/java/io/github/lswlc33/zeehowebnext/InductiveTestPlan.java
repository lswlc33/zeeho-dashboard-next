package io.github.lswlc33.zeehowebnext;

import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 前台测试协调器。只消费 Controller 已接受的状态，不读原始诊断，也不实现车端认证。 */
final class InductiveTestPlan implements AutoCloseable {
    interface Actions {
        void refresh();
        void connect(int role);
        void readRssi();
        void cancel();
        JSONObject snapshot();
        default boolean available() { return true; }
        default String unavailableReason() { return "activity_stopped"; }
    }

    interface Listener { void changed(JSONObject summary); }

    private static final String[] ORDERED_TESTS = {"materials", "connection", "rssi", "hold", "reconnect", "cancel_probe",
        "environment", "permission", "bluetooth_restore", "lifecycle", "distance", "official_compare", "system_bond"};
    static final String[] TESTS = ORDERED_TESTS.clone();
    private static final Set<String> AUTOMATIC = Set.of("materials", "connection", "rssi", "hold", "reconnect", "cancel_probe");
    private static final Set<String> MANUAL = Set.of("environment", "permission", "bluetooth_restore", "lifecycle",
        "distance", "official_compare", "system_bond");
    private static final Set<String> MANUAL_OUTCOMES = Set.of("observed", "failed", "skipped", "cancelled");
    private static final Set<String> REASONS = Set.of("not_run", "plan_started", "plan_finished", "test_finished",
        "invalid_test", "invalid_role", "materials_read_complete", "materials_timeout", "material_missing",
        "connection_services_observed", "rssi_samples_observed", "rssi_sample_timeout", "rssi_test_timeout",
        "rssi_sample_gap", "rssi_value_unavailable", "hold_window_observed", "hold_observation_unavailable",
        "reconnects_observed", "reconnect_timeout", "local_cancel_recorded", "operation_not_started", "observation_limit",
        "stale_session", "identity_changed", "authorization_expired", "authorization_expired_locally", "owner_not_verified",
        "vehicle_fetch_failed", "settings_fetch_failed", "invalid_vehicle_data", "vault_unavailable", "generation_unknown",
        "unsupported_role", "need_bluetooth_permission", "missing_bluetooth_address", "system_pairing_not_available",
        "connect_first", "bluetooth_permission_denied", "bluetooth_disabled", "bluetooth_unavailable",
        "invalid_bluetooth_address", "gatt_connection_unavailable", "gatt_connection_failed", "gatt_connection_timeout",
        "service_discovery_failed", "protocol_service_missing", "protocol_service_limit", "system_pairing_timeout",
        "system_pairing_rejected", "system_pairing_not_bonded", "system_pairing_failed", "gatt_disconnected",
        "bluetooth_connection_failed", "bluetooth_operation_failed", "rssi_read_failed", "rssi_timeout", "unexpected_failure",
        "permission_denied", "permission_granted", "permission_cancelled", "activity_stopped", "activity_destroyed",
        "activity_resumed", "activity_paused", "user_cancelled", "superseded", "callback_stale", "instance_mismatch",
        "no_connection", "already_bonded", "system_bonded", "environment_checked", "bluetooth_off", "bluetooth_on",
        "bluetooth_restored", "page_left", "page_returned", "distance_near", "distance_far", "observed_no_unlock",
        "observed_unlock", "official_pair_success", "official_pair_failure", "official_closed", "official_background",
        "vehicle_locked", "vehicle_awake", "near_vehicle", "system_prompt_shown", "system_prompt_accepted",
        "system_prompt_rejected", "unknown");
    private static final Set<String> STATES = Set.of("idle", "loading", "cached", "configured", "needs_refresh",
        "not_authorized", "deleting", "error", "connecting", "connected_unverified", "connecting_protocol_pending",
        "discovering_services_protocol_pending", "system_bonding_protocol_pending", "system_pairing_requested_protocol_pending",
        "system_bonded_protocol_pending", "system_pairing_timeout_protocol_pending", "system_pairing_failed_protocol_pending",
        "disconnected_protocol_pending", "unsupported_service", "stale_session");
    private static final int MAX_RESULTS = 64;
    private static final int MAX_BUFFERED = 32;
    private static final long MATERIALS_MS = 60_000;
    private static final long CONNECT_MS = 16_000; // GATT 的 15 秒期限之外留一轮存活检查/投递时间。
    private static final long RSSI_MS = 10_000;
    private static final long SAMPLE_MS = 5_000;
    private static final long SAMPLE_INTERVAL_MS = 1_000;
    private static final long HOLD_MS = 30_000;
    private static final long HOLD_TOTAL_MS = 51_000;
    private static final long RECONNECT_ATTEMPT_MS = 15_000;
    private static final long RECONNECT_TOTAL_MS = 40_000;
    private static final long RECONNECT_GAP_MS = 1_000;
    private static final long PROBE_MS = 1_000;
    private static final long GUARD_MS = 1_000;

    private enum Phase { REFRESH, CONNECT, SAMPLE, HOLD, HOLD_SAMPLE, GAP, PROBE }

    private final Handler handler;
    private final Actions actions;
    private final InductiveDiagnostics.Trace trace;
    private final Listener listener;
    private final Map<String, Result> results = new LinkedHashMap<>();
    private Run current;
    private long epoch;
    private long beganAt;
    private boolean begun;
    private boolean finished;
    private boolean finishing;
    private boolean starting;
    private boolean stopping;
    private String selectedTest = "";
    private int selectedRole;

    private static final class Result {
        final String testId, outcome, reason;
        final int role, samples, connectionCount;
        final long durationMs;
        final Integer min, max;

        Result(String testId, int role, String outcome, String reason, long durationMs,
                int samples, Integer min, Integer max, int connectionCount) {
            this.testId = testId; this.role = role; this.outcome = outcome; this.reason = reason;
            this.durationMs = durationMs; this.samples = samples; this.min = min; this.max = max;
            this.connectionCount = connectionCount;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("testId", testId).put("role", role).put("outcome", outcome).put("reason", reason)
                .put("durationMs", durationMs).put("samples", samples).put("rssiMin", min == null ? JSONObject.NULL : min)
                .put("rssiMax", max == null ? JSONObject.NULL : max).put("connectionCount", connectionCount);
        }
    }

    private static final class Run {
        final long epoch, startedAt;
        final String testId;
        final int role;
        final ArrayDeque<State> buffered = new ArrayDeque<>();
        Phase phase;
        long operationId = -1, lastSamples = -1, sampleDeadline, totalDeadline, stageDeadline;
        String stageReason = "";
        int samples, connectionCount, attempts;
        Integer min, max;
        boolean arming, drainPosted, samplePending;
        String obsolete = "";
        Runnable stageTimer, totalTimer, guard;

        Run(long epoch, String testId, int role) {
            this.epoch = epoch; this.testId = testId; this.role = role;
            this.startedAt = SystemClock.elapsedRealtime();
        }
    }

    // 不缓存 Controller 的 JSONObject：它带 VIN/车辆名，延迟任务只需要这些有界原语。
    private static final class State {
        final long operationId, rssiSamples;
        final int role, generation, serviceCount;
        final Integer rssi, rssiStatus;
        final boolean owner, fresh;
        final String state, error;

        State(JSONObject value) {
            operationId = number(value, "operationId", -1, Long.MAX_VALUE);
            rssiSamples = number(value, "rssiSamples", -1, Long.MAX_VALUE);
            role = (int) number(value, "selectedRole", 0, 2);
            generation = (int) number(value, "generation", -1, 3);
            long strength = number(value, "rssi", -127, 20);
            rssi = strength == Long.MIN_VALUE ? null : (int) strength;
            long status = number(value, "rssiStatus", -1, 65535);
            rssiStatus = status == Long.MIN_VALUE ? null : (int) status;
            owner = value != null && Boolean.TRUE.equals(value.opt("ownerVerified"));
            fresh = value != null && Boolean.TRUE.equals(value.opt("authorizationFresh"));
            String next = value == null ? "" : value.optString("state", "");
            state = STATES.contains(next) ? next : "unknown";
            String failure = value == null ? "" : value.optString("error", "");
            error = failure.isEmpty() ? "" : validReason(failure) ? failure : "unexpected_failure";
            JSONArray services = value == null ? null : value.optJSONArray("services");
            serviceCount = services == null ? 0 : Math.min(65, services.length());
        }

        private static long number(JSONObject value, String key, long low, long high) {
            Object raw = value == null ? null : value.opt(key);
            if (!(raw instanceof Number)) return Long.MIN_VALUE;
            String text = raw.toString();
            if (text.length() > 20 || !text.matches("-?(0|[1-9][0-9]*)")) return Long.MIN_VALUE;
            try { long number = Long.parseLong(text); return number >= low && number <= high ? number : Long.MIN_VALUE; }
            catch (NumberFormatException invalid) { return Long.MIN_VALUE; }
        }

        boolean ready() {
            return "connected_unverified".equals(state)
                || "system_bonded_protocol_pending".equals(state) && serviceCount > 0;
        }

        String obsoleteReason() {
            return "stale_session".equals(state) || "stale_session".equals(error) ? "stale_session"
                : "identity_changed".equals(error) ? "identity_changed" : "";
        }
    }

    InductiveTestPlan(Handler handler, Actions actions, InductiveDiagnostics.Trace trace, Listener listener) {
        this.handler = Objects.requireNonNull(handler);
        this.actions = Objects.requireNonNull(actions);
        this.trace = trace;
        this.listener = Objects.requireNonNull(listener);
        // 完整清单从一开始就存在；重测只替换同一项的 latest，旧尝试仍保留在 Trace。
        for (String test : ORDERED_TESTS) for (int role = 1; role <= 2; role++) initial(test, role);
        initial("environment", 0);
        initial("materials", 0);
    }

    static boolean validTest(String testId) { return AUTOMATIC.contains(testId == null ? "" : testId) || MANUAL.contains(testId == null ? "" : testId); }
    static boolean validReason(String reason) { return REASONS.contains(reason == null ? "" : reason); }

    private static String key(String test, int role) { return test + "/" + role; }
    private void initial(String test, int role) { results.put(key(test, role), new Result(test, role, "not_run", "not_run", 0, 0, null, null, 0)); }

    void begin() {
        if (finished || begun) return;
        begun = true; beganAt = SystemClock.elapsedRealtime();
        log("test_plan", "reason", "plan_started", "count", results.size());
        publish();
    }

    void run(String testId, int role) {
        if (finished || finishing || starting || stopping || !available()
                || !AUTOMATIC.contains(testId == null ? "" : testId) || role < 1 || role > 2) return;
        starting = true;
        try { start(testId, role); }
        finally { starting = false; }
    }

    private void start(String testId, int role) {
        begin();
        if (current != null) end(current, "cancelled", "superseded", true);
        if (finished || finishing) return;
        Run run = new Run(++epoch, testId, role);
        current = run; selectedTest = testId; selectedRole = role;
        progress(run);
        log("test_start", "testId", testId, "role", role, "outcome", "running", "reason", "plan_started");
        State before = query(run);
        if (before == null || !live(run)) return;
        String obsolete = before.obsoleteReason();
        if (!obsolete.isEmpty()) { end(run, "failed", obsolete, true); return; }
        if ("materials".equals(testId)) {
            run.phase = Phase.REFRESH;
            stage(run, MATERIALS_MS, "materials_timeout");
            armNew(run, before, actions::refresh);
        } else {
            if (!before.owner || !before.fresh) { end(run, "skipped", "owner_not_verified", false); return; }
            if (before.generation < 1 || before.generation > 3) { end(run, "skipped", "generation_unknown", false); return; }
            if (role == 2 && before.generation != 3) { end(run, "skipped", "unsupported_role", false); return; }
            if ("hold".equals(testId)) total(run, HOLD_TOTAL_MS, "hold_observation_unavailable");
            if ("reconnect".equals(testId)) total(run, RECONNECT_TOTAL_MS, "reconnect_timeout");
            if ("rssi".equals(testId) && before.role == role && before.ready() && before.error.isEmpty()) {
                run.operationId = before.operationId;
                if (run.operationId < 0) { end(run, "failed", "operation_not_started", true); return; }
                sampleStage(run, before, false);
            } else connect(run, before);
        }
        if (live(run)) guard(run);
    }

    private void connect(Run run, State before) {
        run.phase = "cancel_probe".equals(run.testId) ? Phase.PROBE : Phase.CONNECT;
        run.attempts++;
        stage(run, "reconnect".equals(run.testId) ? RECONNECT_ATTEMPT_MS : CONNECT_MS, "gatt_connection_timeout");
        armNew(run, before, () -> actions.connect(run.role));
        if (live(run) && run.phase == Phase.PROBE) {
            // 这里只记录 1 秒后发起本机取消；即使链路提前连上，也不称远端断开验证。
            later(run, PROBE_MS, () -> end(run, "observed", "local_cancel_recorded", true));
        }
    }

    private void armNew(Run run, State before, Runnable command) {
        if (!available(run)) return;
        run.arming = true;
        try {
            command.run();
            if (!live(run)) return;
            State after = query(run);
            if (after == null || !live(run)) return;
            run.operationId = after.operationId;
            if (before.operationId < 0 || after.operationId <= before.operationId) {
                end(run, "failed", "operation_not_started", true); return;
            }
            String obsolete = after.obsoleteReason();
            if (!obsolete.isEmpty()) { end(run, "failed", obsolete, true); return; }
        } catch (RuntimeException unavailable) {
            if (live(run)) end(run, "failed", "unexpected_failure", true);
        } finally {
            run.arming = false;
            drainLater(run);
        }
    }

    void changed(JSONObject status) {
        Run run = current;
        if (finished || finishing || run == null) return;
        State value = new State(status);
        String obsolete = value.obsoleteReason();
        if (!obsolete.isEmpty()) run.obsolete = obsolete;
        if (run.buffered.size() >= MAX_BUFFERED) run.obsolete = "observation_limit";
        else run.buffered.add(value);
        // 同步拒绝和同步回调都可能发生在 Actions 内；先绑定 after 的实际 ticket，再消费事件。
        drainLater(run);
    }

    private void drainLater(Run run) {
        if (!live(run) || run.arming || run.drainPosted) return;
        run.drainPosted = true;
        later(run, 0, () -> {
            run.drainPosted = false;
            if (!run.obsolete.isEmpty()) { end(run, "failed", run.obsolete, true); return; }
            State value;
            while (live(run) && !run.arming && (value = run.buffered.poll()) != null) accepted(run, value);
        });
    }

    private void accepted(Run run, State value) {
        if (!available(run) || expired(run)) return;
        if (run.phase == Phase.GAP || value.operationId != run.operationId) return;
        // 资料读取是车辆级 API，不改变 Controller 的 selectedRole；BLE 证据才要求精确角色。
        if (!"materials".equals(run.testId) && value.role != run.role) return;
        if (failure(run, value, true)) return;
        if (run.phase == Phase.REFRESH) {
            if ("configured".equals(value.state)) {
                if (!value.owner || !value.fresh) end(run, "failed", "owner_not_verified", true);
                else end(run, "passed", "materials_read_complete", false);
            } else if ("not_authorized".equals(value.state)) end(run, "failed", "owner_not_verified", true);
            return;
        }
        if (run.phase == Phase.CONNECT || run.phase == Phase.PROBE) {
            // bonded 广播在服务发现之前也可能到达；只能由本次服务成功态完成连接检查。
            if (!"connected_unverified".equals(value.state)) return;
            if (run.connectionCount >= run.attempts) return;
            run.connectionCount++;
            progress(run);
            if (run.phase == Phase.PROBE) return;
            if ("connection".equals(run.testId)) end(run, "passed", "connection_services_observed", false);
            else if ("rssi".equals(run.testId)) sampleStage(run, value, false);
            else if ("hold".equals(run.testId)) {
                clearStage(run); run.phase = Phase.HOLD;
                later(run, HOLD_MS, () -> {
                    State now = query(run);
                    if (now == null || !live(run) || failure(run, now, false)) return;
                    if (now.operationId != run.operationId || now.role != run.role || !now.ready()) {
                        end(run, "failed", "hold_observation_unavailable", true); return;
                    }
                    // 窗口末重新设基线；窗口内自动 RSSI 或旧缓存值不能替这一次新读数作证。
                    sampleStage(run, now, true);
                });
            } else if ("reconnect".equals(run.testId)) {
                if (run.connectionCount == 2) end(run, "passed", "reconnects_observed", false);
                else gap(run);
            }
            return;
        }
        if (run.phase != Phase.SAMPLE && run.phase != Phase.HOLD_SAMPLE) return;
        if (value.rssiSamples < 0) { sampleFailure(run, "rssi_value_unavailable"); return; }
        if (value.rssiSamples <= run.lastSamples) return;
        if (!run.samplePending || value.rssiSamples != run.lastSamples + 1) { sampleFailure(run, "rssi_sample_gap"); return; }
        if (value.rssiStatus == null || value.rssiStatus != 0 || value.rssi == null) {
            sampleFailure(run, value.rssiStatus != null && value.rssiStatus != 0 ? "rssi_read_failed" : "rssi_value_unavailable"); return;
        }
        run.lastSamples = value.rssiSamples;
        run.samplePending = false;
        clearStage(run);
        run.samples++;
        run.min = run.min == null ? value.rssi : Math.min(run.min, value.rssi);
        run.max = run.max == null ? value.rssi : Math.max(run.max, value.rssi);
        log("test_plan", "testId", run.testId, "role", run.role, "outcome", "running", "reason", "rssi_samples_observed",
            "rssi", value.rssi, "samples", run.samples);
        progress(run);
        if (run.phase == Phase.HOLD_SAMPLE) end(run, "passed", "hold_window_observed", false);
        else if (run.samples == 5) end(run, "passed", "rssi_samples_observed", false);
        else later(run, SAMPLE_INTERVAL_MS, () -> requestSample(run));
    }

    private void sampleStage(Run run, State before, boolean hold) {
        clearStage(run);
        run.phase = hold ? Phase.HOLD_SAMPLE : Phase.SAMPLE;
        run.lastSamples = before.rssiSamples;
        if (run.lastSamples < 0) { sampleFailure(run, "rssi_value_unavailable"); return; }
        if (!hold) total(run, RSSI_MS, "rssi_test_timeout");
        requestSample(run);
    }

    private void requestSample(Run run) {
        if (!live(run)) return;
        State before = query(run);
        if (before == null || !live(run) || failure(run, before, false)) return;
        if (before.operationId != run.operationId || before.role != run.role || !before.ready()) {
            sampleFailure(run, "no_connection"); return;
        }
        run.samplePending = true;
        run.sampleDeadline = SystemClock.elapsedRealtime() + SAMPLE_MS;
        stage(run, SAMPLE_MS, run.phase == Phase.HOLD_SAMPLE ? "hold_observation_unavailable" : "rssi_sample_timeout");
        // 已投递但尚未消费的真实样本交给 changed；snapshot 只作前置检查，绝不拿它补样本。
        if (before.rssiSamples > run.lastSamples) { drainLater(run); return; }
        if (before.rssiSamples < run.lastSamples) { sampleFailure(run, "rssi_sample_gap"); return; }
        if (!available(run)) return;
        run.arming = true;
        try {
            actions.readRssi();
            if (!live(run)) return;
            State after = query(run);
            if (after == null || !live(run)) return;
            if (after.operationId != run.operationId) { sampleFailure(run, "operation_not_started"); return; }
            String obsolete = after.obsoleteReason();
            if (!obsolete.isEmpty()) { end(run, "failed", obsolete, true); return; }
        } catch (RuntimeException unavailable) {
            if (live(run)) sampleFailure(run, "unexpected_failure");
        } finally { run.arming = false; drainLater(run); }
    }

    private void sampleFailure(Run run, String reason) {
        end(run, "failed", run.phase == Phase.HOLD_SAMPLE ? "hold_observation_unavailable" : reason, true);
    }

    private void gap(Run run) {
        clearStage(run);
        run.phase = Phase.GAP;
        run.operationId = -1;
        run.buffered.clear();
        run.arming = true;
        try {
            if (!available(run)) return;
            actions.cancel();
            log("test_plan", "testId", run.testId, "role", run.role, "outcome", "observed", "reason", "local_cancel_recorded",
                "count", run.connectionCount, "durationMs", duration(run));
        } catch (RuntimeException unavailable) { end(run, "failed", "unexpected_failure", true); }
        finally { run.arming = false; drainLater(run); }
        if (live(run)) later(run, RECONNECT_GAP_MS, () -> {
            State before = query(run);
            if (before == null || !live(run) || failure(run, before, false)) return;
            if (!before.owner || !before.fresh) { end(run, "failed", "owner_not_verified", true); return; }
            if (run.attempts >= 2) { end(run, "failed", "reconnect_timeout", true); return; }
            connect(run, before);
        });
    }

    private boolean failure(Run run, State value, boolean callback) {
        String obsolete = value.obsoleteReason();
        if (!obsolete.isEmpty()) { end(run, "failed", obsolete, true); return true; }
        if (!value.error.isEmpty()) {
            if (run.phase == Phase.HOLD_SAMPLE && "rssi_read_failed".equals(value.error)) sampleFailure(run, value.error);
            else {
                boolean permission = "need_bluetooth_permission".equals(value.error) || "bluetooth_permission_denied".equals(value.error);
                end(run, permission && run.connectionCount == 0 && run.phase == Phase.CONNECT && callback ? "skipped" : "failed", value.error, true);
            }
            return true;
        }
        if ("error".equals(value.state) || "unsupported_service".equals(value.state)
                || "disconnected_protocol_pending".equals(value.state)) {
            end(run, "failed", "disconnected_protocol_pending".equals(value.state) ? "gatt_disconnected" : "unexpected_failure", true);
            return true;
        }
        if (run.phase != Phase.REFRESH && (!value.owner || !value.fresh)) {
            end(run, "failed", "owner_not_verified", true); return true;
        }
        return false;
    }

    private State query(Run run) {
        if (!available(run)) return null;
        try { return new State(actions.snapshot()); }
        catch (RuntimeException unavailable) { if (live(run)) end(run, "failed", "unexpected_failure", true); return null; }
    }

    private boolean available() {
        try { return actions.available(); }
        catch (RuntimeException unavailable) { return false; }
    }

    private boolean available(Run run) {
        if (!live(run)) return false;
        if (available()) return true;
        String reason;
        try { reason = actions.unavailableReason(); }
        catch (RuntimeException unavailable) { reason = "activity_stopped"; }
        end(run, "cancelled", validReason(reason) ? reason : "activity_stopped", true);
        return false;
    }

    private boolean expired(Run run) {
        long now = SystemClock.elapsedRealtime();
        if (run.totalDeadline > 0 && now >= run.totalDeadline) {
            end(run, "failed", "hold".equals(run.testId) ? "hold_observation_unavailable"
                : "reconnect".equals(run.testId) ? "reconnect_timeout" : "rssi_test_timeout", true);
            return true;
        }
        if (run.stageDeadline > 0 && now >= run.stageDeadline) {
            end(run, "failed", run.stageReason, true);
            return true;
        }
        return false;
    }

    private void guard(Run run) {
        run.guard = () -> {
            if (!run.obsolete.isEmpty()) { end(run, "failed", run.obsolete, true); return; }
            State value = query(run);
            if (value == null || !live(run) || failure(run, value, false)) return;
            if (run.phase != Phase.GAP && (value.operationId != run.operationId
                    || !"materials".equals(run.testId) && value.role != run.role)) {
                end(run, "cancelled", "superseded", true); return;
            }
            if (expired(run)) return;
            later(run, GUARD_MS, run.guard);
        };
        later(run, GUARD_MS, run.guard);
    }

    private void clearStage(Run run) {
        if (run.stageTimer != null) handler.removeCallbacks(run.stageTimer);
        run.stageTimer = null;
        run.stageDeadline = 0;
        run.stageReason = "";
    }

    private void stage(Run run, long delay, String reason) {
        clearStage(run);
        run.stageDeadline = SystemClock.elapsedRealtime() + delay;
        run.stageReason = reason;
        run.stageTimer = later(run, delay, () -> end(run, "failed", reason, true));
    }

    private void total(Run run, long delay, String reason) {
        if (run.totalTimer != null) handler.removeCallbacks(run.totalTimer);
        run.totalDeadline = SystemClock.elapsedRealtime() + delay;
        run.totalTimer = later(run, delay, () -> end(run, "failed", reason, true));
    }

    private Runnable later(Run run, long delay, Runnable work) {
        if (!live(run)) return null;
        Runnable queued = () -> { if (live(run) && available(run)) work.run(); };
        handler.postAtTime(queued, run, SystemClock.uptimeMillis() + delay);
        return queued;
    }

    private boolean live(Run run) { return !finished && current == run && epoch == run.epoch; }
    private static long duration(Run run) { return Math.max(0, SystemClock.elapsedRealtime() - run.startedAt); }

    private void progress(Run run) {
        if (!live(run)) return;
        results.put(key(run.testId, run.role), new Result(run.testId, run.role, "running", "plan_started", duration(run),
            run.samples, run.min, run.max, run.connectionCount));
        publish();
    }

    private void end(Run run, String outcome, String reason, boolean cancelOwned) {
        if (!live(run)) return;
        // 必须先失效再 cancel；Controller.cancel 的同步 idle 不能覆写刚记录的真实结果。
        current = null; epoch++;
        handler.removeCallbacksAndMessages(run);
        run.buffered.clear();
        if (cancelOwned) {
            try { actions.cancel(); }
            catch (RuntimeException unavailable) { outcome = "failed"; reason = "unexpected_failure"; }
        }
        Result result = new Result(run.testId, run.role, outcome, reason, duration(run), run.samples, run.min, run.max, run.connectionCount);
        results.put(key(run.testId, run.role), result);
        resultEvent(result);
        publish();
    }

    void record(String testId, int role, String outcome, String reason) {
        if (finished || finishing || starting || stopping || !MANUAL.contains(testId == null ? "" : testId) || !validReason(reason)
                || role < 0 || role > 2 || role == 0 && !"environment".equals(testId)) return;
        boolean bonded = "system_bond".equals(testId) && role > 0 && "system_bonded".equals(reason)
            && ("passed".equals(outcome) || "observed".equals(outcome));
        if (!bonded && !MANUAL_OUTCOMES.contains(outcome == null ? "" : outcome)) return;
        if ("already_bonded".equals(reason) && (!"system_bond".equals(testId) || !"observed".equals(outcome))) return;
        if ("system_bonded".equals(reason) && !bonded) return;
        begin();
        if (results.size() >= MAX_RESULTS && !results.containsKey(key(testId, role))) return;
        // 人工记录没有执行任何控制器动作；passed/system_bonded 的真实广播闸门由原生 Activity 负责。
        Result result = new Result(testId, role, outcome, reason, Math.max(0, SystemClock.elapsedRealtime() - beganAt), 0, null, null, 0);
        results.put(key(testId, role), result);
        resultEvent(result);
        publish();
    }

    void cancel() {
        if (finished || finishing || stopping) return;
        stopping = true;
        try {
            if (current != null) end(current, "cancelled", "user_cancelled", true);
            else cancelIdle();
        } finally { stopping = false; }
    }

    void stop(String reason) {
        if (finished || finishing || stopping) return;
        stopping = true;
        try {
            String safe = validReason(reason) ? reason : "unknown";
            if (current != null) end(current, "cancelled", safe, true);
            else cancelIdle();
        } finally { stopping = false; }
    }

    private void cancelIdle() {
        epoch++;
        try { actions.cancel(); }
        catch (RuntimeException unavailable) { log("test_plan", "reason", "unexpected_failure", "count", results.size()); }
    }

    void finish() {
        if (finished || finishing) return;
        // 在 end 的 listener 之前设封存闸门；不把它并入 live，否则最后一项无法取消/记录。
        finishing = true;
        try {
            begin();
            if (current != null) end(current, "cancelled", "test_finished", true);
            else cancelIdle();
            finished = true;
            for (Result result : results.values()) if ("not_run".equals(result.outcome)) resultEvent(result);
            log("test_plan", "reason", "plan_finished", "count", results.size());
            publish();
        } finally { finishing = false; }
    }

    JSONObject snapshot() {
        try {
            JSONArray list = new JSONArray();
            for (Result result : results.values()) list.put(result.json());
            return new JSONObject().put("running", current != null && !finished).put("testId", selectedTest).put("role", selectedRole).put("results", list);
        } catch (Exception impossible) { throw new IllegalStateException("inductive_test_summary_unavailable"); }
    }

    private void resultEvent(Result result) {
        if (result.min == null) log("test_result", "testId", result.testId, "role", result.role, "outcome", result.outcome,
            "reason", result.reason, "durationMs", result.durationMs, "samples", result.samples, "connectionCount", result.connectionCount);
        else log("test_result", "testId", result.testId, "role", result.role, "outcome", result.outcome,
            "reason", result.reason, "durationMs", result.durationMs, "samples", result.samples, "rssiMin", result.min,
            "rssiMax", result.max, "connectionCount", result.connectionCount);
    }

    private void log(String kind, Object... fields) {
        if (trace != null) try { trace.event(kind, fields); } catch (RuntimeException unavailable) { /* 诊断失败不改变真实链路证据。 */ }
    }

    private void publish() { listener.changed(snapshot()); }

    @Override public void close() { if (!finished) { stop("activity_destroyed"); finish(); } }
}
