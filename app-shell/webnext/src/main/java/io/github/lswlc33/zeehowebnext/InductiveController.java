package io.github.lswlc33.zeehowebnext;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** 原生页面持有会话，网页只能读取状态；没有已验证车端协议时不发认证或车辆控制。 */
final class InductiveController implements AutoCloseable {
    interface Listener { void changed(JSONObject status); }

    private final Context context;
    private final Handler main;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final AtomicLong operation = new AtomicLong();
    private final Listener listener;
    private final NativeStore.Session session;
    private final InductiveDiagnostics.Trace diagnostics;
    private final AppLog.Scope journal;
    private String lastDiagnosticState = "";
    private InductiveVehicle vehicle;
    private InductiveGatt link;
    private String state = "idle";
    private String error = "";
    private int selectedRole = 1;
    private final int[] bonds = {-1, -1};
    private Integer rssi;
    private int rssiSamples;
    private int rssiStatus = -1;
    private List<String> services = new ArrayList<>();
    private volatile boolean closed;
    private static final long AUTHORIZATION_AGE_MS = 5 * 60_000L;

    InductiveController(Context context, NativeStore.Session session, Listener listener) {
        this(context, session, listener, null);
    }

    InductiveController(Context context, NativeStore.Session session, Listener listener,
            InductiveDiagnostics.Trace diagnostics) {
        this(context, session, listener, diagnostics, new Handler(Looper.getMainLooper()));
    }

    InductiveController(Context context, NativeStore.Session session, Listener listener,
            InductiveDiagnostics.Trace diagnostics, Handler handler) {
        this.context = context.getApplicationContext();
        this.session = session;
        this.listener = listener;
        this.diagnostics = diagnostics;
        this.journal = diagnostics == null ? NativeStore.withRun(NativeStore.ownerScope(this.context, session, "inductive"),
            "inductive-" + java.util.UUID.randomUUID()) : diagnostics.journalScope();
        this.main = new Handler(java.util.Objects.requireNonNull(handler).getLooper());
        if (diagnostics == null) NativeStore.journal(journal, "background", "感应连接会话", "started", "info",
            "vehicle=" + NativeStore.journalVehicle(session == null ? "" : session.vin));
    }

    private void log(String kind, Object... fields) {
        if (diagnostics != null) { diagnostics.event(kind, fields); return; }
        // 没有诊断页 Trace 时仍记核心动作/状态；字段必须只来自上面的固定元数据，不能串入车辆材料。
        if (!java.util.Set.of("controller_action", "controller_disconnect", "controller_failure",
            "controller_result_dropped", "controller_state", "controller_end", "connect_request",
            "vault_result", "vehicle_validation").contains(kind)) return;
        StringBuilder detail = new StringBuilder();
        for (int i = 0; i + 1 < fields.length; i += 2) {
            if (detail.length() > 0) detail.append("；");
            detail.append(fields[i]).append('=').append(fields[i + 1]);
        }
        NativeStore.journal(journal, "controller_action".equals(kind) ? "action" : "background", "感应连接", kind,
            kind.contains("failure") ? "err" : kind.contains("dropped") ? "warn" : "info", detail.toString());
    }

    private boolean active() {
        return !closed && session != null && session.vehicleReady() && NativeStore.sameVehicle(context, session);
    }

    boolean authorized() {
        long age = vehicle == null ? Long.MAX_VALUE : System.currentTimeMillis() - vehicle.fetchedAt;
        return active() && vehicle != null && vehicle.ownerVerified && age >= 0 && age <= AUTHORIZATION_AGE_MS
            && !NativeStore.vehicleAuthFailed(context, session);
    }

    void restore() {
        if (!closed) log("controller_action", "operation", "restore");
        if (!active()) { fail("stale_session"); return; }
        disconnect();
        final long ticket = operation.incrementAndGet();
        state = "loading"; error = ""; publish();
        io.execute(() -> {
            if (!accept(ticket)) return;
            try {
                InductiveVehicle cached = InductiveVault.read(context, session);
                log("vault_result", "operation", "restore", "available", cached != null, "ok", true);
                main.post(() -> {
                    if (!accept(ticket)) return;
                    vehicle = cached;
                    state = cached == null ? "needs_refresh" : "cached";
                    publish();
                });
            } catch (Exception unavailable) {
                log("vault_result", "operation", "restore", "ok", false, "reason", "vault_unavailable");
                main.post(() -> { if (accept(ticket)) fail("vault_unavailable"); });
            }
        });
    }

    void refresh() {
        if (!closed) log("controller_action", "operation", "refresh");
        if (!active()) { fail("stale_session"); return; }
        disconnect();
        final long ticket = operation.incrementAndGet();
        state = "loading"; error = ""; publish();
        io.execute(() -> {
            if (!accept(ticket)) return;
            try {
                // 车辆凭据属于捕获的真实车主；网络结果不得借当前「我的」账号重新归属。
                ApiClient api = new ApiClient(session.vehicleToken, journal);
                long started = System.nanoTime();
                log("api_request", "endpoint", "vehicle_home");
                ApiClient.Result home = api.vehicleHome(session.vin);
                logApi("vehicle_home", home, started);
                if (!accept(ticket)) return;
                if (!home.ok || !(home.data instanceof JSONObject)) {
                    main.post(() -> { if (accept(ticket)) fail(home.auth ? "authorization_expired" : "vehicle_fetch_failed"); });
                    return;
                }
                started = System.nanoTime();
                log("api_request", "endpoint", "vehicle_settings");
                ApiClient.Result settings = api.vehicleSettings(session.vin);
                logApi("vehicle_settings", settings, started);
                if (!accept(ticket)) return;
                if (!settings.ok || !(settings.data instanceof JSONObject)) {
                    main.post(() -> { if (accept(ticket)) fail(settings.auth ? "authorization_expired" : "settings_fetch_failed"); });
                    return;
                }
                InductiveVehicle fetched = InductiveVehicle.parse((JSONObject) home.data, (JSONObject) settings.data,
                    session.vin, session.vehicleAccountId, session.vehicleUid, System.currentTimeMillis());
                log("vehicle_validation", "generation", fetched.generation, "ownerVerified", fetched.ownerVerified,
                    "materialAvailable", fetched.materialAvailable, "ble1Present", !fetched.ble1.isEmpty(), "ble2Present", !fetched.ble2.isEmpty());
                synchronized (NativeStore.LOCK) {
                    if (!accept(ticket)) return;
                    InductiveVault.save(context, session, fetched);
                    log("vault_result", "operation", "refresh", "ok", true);
                }
                main.post(() -> {
                    if (!accept(ticket)) return;
                    vehicle = fetched;
                    if (fetched.ownerVerified) NativeStore.setVehicleAuthFailed(context, session, false);
                    state = fetched.ownerVerified ? "configured" : "not_authorized";
                    error = fetched.ownerVerified ? "" : "owner_not_verified";
                    publish();
                });
            } catch (IllegalArgumentException invalid) {
                log("vehicle_validation", "ok", false, "reason", "invalid_vehicle_data", "error", validationReason(invalid));
                main.post(() -> { if (accept(ticket)) fail("invalid_vehicle_data"); });
            } catch (Exception unavailable) {
                log("vault_result", "operation", "refresh", "ok", false, "reason", "vault_unavailable");
                main.post(() -> { if (accept(ticket)) fail("vault_unavailable"); });
            }
        });
    }

    private boolean accept(long ticket) {
        boolean accepted = operation.get() == ticket && active();
        if (!accepted) log("controller_result_dropped", "stale", true, "reason", "superseded");
        return accepted;
    }

    private static String validationReason(IllegalArgumentException invalid) {
        String message = invalid.getMessage();
        return java.util.Set.of("inductive_invalid_vin_mismatch", "inductive_invalid_vin_missing",
            "inductive_invalid_shared_vehicle", "inductive_invalid_home", "inductive_invalid_vin",
            "inductive_invalid_owner_id", "inductive_invalid_owner_uid").contains(message == null ? "" : message)
            ? message : "invalid_vehicle_data";
    }

    private void logApi(String endpoint, ApiClient.Result result, long started) {
        if (diagnostics == null) return;
        log("api_result", "endpoint", endpoint, "durationMs", Math.max(0, (System.nanoTime() - started) / 1_000_000L),
            "http", result.http, "code", result.code, "ok", result.ok, "auth", result.auth, "type", jsonType(result.data));
        if (result.data instanceof JSONObject) logData(endpoint, (JSONObject) result.data);
    }

    private void logData(String source, JSONObject data) {
        boolean vinPresent = data.has("vinNo") && !data.isNull("vinNo") || data.has("vin") && !data.isNull("vin");
        boolean vinMatches = (!data.has("vinNo") || data.isNull("vinNo") || session.vin.equals(data.opt("vinNo")))
            && (!data.has("vin") || data.isNull("vin") || session.vin.equals(data.opt("vin")));
        JSONObject material = data.optJSONObject("encryptInfo");
        log("vehicle_fields", "endpoint", source, "vinPresent", vinPresent, "vinMatches", vinMatches,
            "bindingPresent", data.has("bindingUserId") && !data.isNull("bindingUserId"),
            "ble1Present", data.opt("bluetoothAddress") instanceof String && !data.optString("bluetoothAddress").isEmpty(),
            "ble2Present", data.opt("hmiBluetoothAddress") instanceof String && !data.optString("hmiBluetoothAddress").isEmpty(),
            "keyPresent", material != null && material.opt("key") instanceof String,
            "ivPresent", material != null && material.opt("iv") instanceof String,
            "encryptValuePresent", material != null && material.opt("encryptValue") instanceof String,
            "keyBytes", materialLength(material, "key"), "ivBytes", materialLength(material, "iv"),
            "encryptValueBytes", materialLength(material, "encryptValue"));
        for (String key : new String[]{"inductiveUnlocking", "inductiveUnlocking2", "inductiveUnlocking3Flag"}) {
            log("generation_flag", "endpoint", source, "flag", key, "state", flag(data, key));
        }
        log("generation_flag", "endpoint", source, "flag", "hmiBleMacEnable", "state", flag(data.optJSONObject("bleStatusVO"), "hmiBleMacEnable"));
    }

    private static int materialLength(JSONObject value, String key) {
        Object raw = value == null ? null : value.opt(key);
        if (!(raw instanceof String)) return -1;
        String text = (String) raw;
        return text.length() > 4096 ? -2 : text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    private static int flag(JSONObject value, String key) {
        if (value == null || !value.has(key)) return -2;
        Object raw = value.opt(key);
        if (Boolean.TRUE.equals(raw) || Integer.valueOf(1).equals(raw) || "1".equals(raw) || "true".equals(raw)) return 1;
        if (Boolean.FALSE.equals(raw) || Integer.valueOf(0).equals(raw) || "0".equals(raw) || "false".equals(raw)) return 0;
        if (raw instanceof Number) return ((Number) raw).doubleValue() == 1d ? 1 : ((Number) raw).doubleValue() == 0d ? 0 : -1;
        return -1;
    }

    private static String jsonType(Object value) {
        return value == null || value == JSONObject.NULL ? "null" : value instanceof JSONObject ? "object"
            : value instanceof JSONArray ? "array" : value instanceof String ? "string"
            : value instanceof Boolean ? "boolean" : value instanceof Number ? "number" : "other";
    }

    void connect(int role) {
        if (!closed) log("connect_request", "operation", "connect", "role", role, "authorizationFresh", authorized());
        if (!active()) { fail("stale_session"); return; }
        if (role != 1 && role != 2) { fail("invalid_role"); return; }
        if (!authorized()) { fail("owner_not_verified"); return; }
        if (vehicle.generation < 1 || vehicle.generation > 3) { fail("generation_unknown"); return; }
        if (role == 2 && vehicle.generation != 3) { fail("unsupported_role"); return; }
        if (!permission()) { fail("need_bluetooth_permission"); return; }
        String address = role == 1 ? vehicle.ble1 : vehicle.ble2;
        if (address.isEmpty()) { fail("missing_bluetooth_address"); return; }
        disconnect();
        final long ticket = operation.incrementAndGet();
        selectedRole = role; state = "connecting"; error = ""; publish();
        link = new InductiveGatt(context, main, () -> accept(ticket) && authorized(), (next, bond, strength, discovered, reason) -> {
            if (!accept(ticket)) return;
            state = next; bonds[role - 1] = bond; rssi = strength;
            services = new ArrayList<>(discovered); error = reason;
            publish();
        }, diagnostics);
        link.setRadioListener((connection, sampledRole, strength, result) -> {
            if (!accept(ticket) || sampledRole != selectedRole) return;
            rssiSamples++;
            rssiStatus = result;
            rssi = result == 0 ? strength : null;
        });
        link.connect(address, role);
    }

    void readRssi() {
        if (!active()) { fail("stale_session"); return; }
        if (!authorized()) { fail("owner_not_verified"); return; }
        if (!permission()) { fail("need_bluetooth_permission"); return; }
        if (link == null) { fail("connect_first"); return; }
        link.readRssi();
    }

    void pair() {
        if (!closed) log("controller_action", "operation", "pair", "role", selectedRole);
        if (!active()) { fail("stale_session"); return; }
        if (!authorized() || !vehicle.mayPair(selectedRole)) { fail("system_pairing_not_available"); return; }
        if (!permission()) { fail("need_bluetooth_permission"); return; }
        if (link == null || !("connected_unverified".equals(state)
                || "system_bonded_protocol_pending".equals(state))) {
            fail("connect_first"); return;
        }
        // 这一步仅创建 Android bond。车端登记与认证留在独立协议闸门，不能当完成。
        link.pair();
    }

    private boolean permission() {
        if (Build.VERSION.SDK_INT >= 31) return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
            && context.checkSelfPermission(Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED;
    }

    void disconnect() {
        if (!closed) log("controller_disconnect", "operation", "disconnect", "transportState", state, "error", error == null ? "" : error);
        operation.incrementAndGet();
        if (link != null) { link.close(); link = null; }
        rssi = null; rssiSamples = 0; rssiStatus = -1; services = new ArrayList<>();
        if (!closed) { state = "idle"; error = ""; }
    }

    void invalidatePending() {
        operation.incrementAndGet();
    }

    void checkSession() {
        if (!closed && !active()) { fail("stale_session"); return; }
        if (link != null && !authorized()) { fail("owner_not_verified"); return; }
        publish();
    }

    void cancel() {
        if (!closed) log("controller_action", "operation", "cancel");
        disconnect(); publish();
    }

    void forget() {
        if (!closed) log("controller_action", "operation", "forget");
        if (!active()) { fail("stale_session"); return; }
        disconnect();
        final long ticket = operation.incrementAndGet();
        state = "deleting"; publish();
        io.execute(() -> {
            try {
                synchronized (NativeStore.LOCK) {
                    if (!accept(ticket)) return;
                    InductiveVault.forget(context, session);
                    log("vault_result", "operation", "forget", "ok", true);
                }
                main.post(() -> { if (accept(ticket)) { vehicle = null; bonds[0] = bonds[1] = -1; state = "needs_refresh"; publish(); } });
            } catch (Exception failure) {
                log("vault_result", "operation", "forget", "ok", false, "reason", "vault_unavailable");
                main.post(() -> { if (accept(ticket)) fail("vault_unavailable"); });
            }
        });
    }

    JSONObject snapshot() {
        try {
            JSONObject result = vehicle == null ? new JSONObject() : vehicle.safeJson();
            result.put("vin", session == null ? "" : session.vin);
            result.put("name", vehicle == null && session != null ? session.name : result.optString("name", ""));
            result.put("state", active() ? state : "stale_session").put("error", error);
            result.put("selectedRole", selectedRole).put("bondStates", new JSONArray().put(bonds[0]).put(bonds[1]));
            result.put("rssi", rssi == null ? JSONObject.NULL : rssi).put("services", new JSONArray(services));
            result.put("operationId", operation.get()).put("rssiSamples", rssiSamples).put("rssiStatus", rssiStatus);
            result.put("canReadRssi", authorized() && link != null && "connected_unverified".equals(state));
            result.put("protocolVerified", false).put("vehicleRegistered", false).put("automaticUnlock", false);
            result.put("authorizationFresh", authorized());
            result.put("canConnect", authorized() && vehicle.generation >= 1 && vehicle.generation <= 3);
            result.put("canSystemPair", authorized() && vehicle.mayPair(selectedRole)
                && ("connected_unverified".equals(state) || "system_bonded_protocol_pending".equals(state)));
            return result;
        } catch (Exception impossible) { return new JSONObject(); }
    }

    private void fail(String reason) {
        if (!closed) log("controller_failure", "reason", reason, "transportState", state, "role", selectedRole);
        disconnect();
        if ("authorization_expired".equals(reason) || "invalid_vehicle_data".equals(reason)
                || "vault_unavailable".equals(reason)) vehicle = null;
        if ("authorization_expired".equals(reason) && active()) NativeStore.setVehicleAuthFailed(context, session, true);
        state = "error"; error = reason; publish();
    }

    private void publish() {
        if (closed) return;
        JSONObject value = snapshot();
        String signature = value.optString("state") + "|" + value.optString("error") + "|"
            + selectedRole + "|" + bonds[0] + "|" + bonds[1] + "|" + value.optBoolean("authorizationFresh")
            + "|" + value.optInt("generation", -1) + "|" + value.optBoolean("materialAvailable");
        if (!signature.equals(lastDiagnosticState)) {
            lastDiagnosticState = signature;
            log("controller_state", "transportState", value.optString("state"), "error", value.optString("error"),
                "role", selectedRole, "bondState", bonds[selectedRole - 1], "authorizationFresh", value.optBoolean("authorizationFresh"),
                "generation", value.optInt("generation", -1), "ownerVerified", value.optBoolean("ownerVerified"),
                "materialAvailable", value.optBoolean("materialAvailable"), "protocolVerified", false,
                "vehicleRegistered", false, "automaticUnlock", false);
        }
        listener.changed(value);
    }

    @Override public void close() {
        if (!closed) log("controller_end", "reason", "activity_destroyed", "transportState", state);
        closed = true;
        disconnect();
        io.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
}
