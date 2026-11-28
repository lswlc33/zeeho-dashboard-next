package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** 只记录结构化连接诊断；原始响应、地址、密钥和异常正文不得进入记录或导出。 */
final class InductiveDiagnostics {
    static final String SCHEMA = "zeeho.inductive.connection.v1";
    static final int MAX_RUNS = 16;
    static final int MAX_EVENTS = 1024;
    static final int MAX_RUN_BYTES = 512 * 1024;
    static final int MAX_TOTAL_BYTES = 2 * 1024 * 1024;
    private static final int MAX_DETAIL_BYTES = 96 * 1024;
    private static final int MAX_PENDING = 256;
    private static final long RETENTION_MS = 7 * 24 * 60 * 60_000L;
    private static final Object QUEUE_LOCK = new Object();
    private static final java.util.concurrent.atomic.AtomicLong diagnosticEpoch = new java.util.concurrent.atomic.AtomicLong();
    private static final Object SALT_LOCK = new Object();
    private static final AtomicInteger pending = new AtomicInteger();
    private static final AtomicInteger rejected = new AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicBoolean exportBusy = new java.util.concurrent.atomic.AtomicBoolean();
    private static volatile String exportState = "idle";
    private static final java.util.concurrent.atomic.AtomicReference<ExportJob> currentExport = new java.util.concurrent.atomic.AtomicReference<>();
    private static final java.util.concurrent.atomic.AtomicBoolean providerOccupied = new java.util.concurrent.atomic.AtomicBoolean();
    private static final ExecutorService EXPORT_IO = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "inductive-export"); thread.setDaemon(true); return thread;
    });
    private static final java.util.concurrent.ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "inductive-export-timeout"); thread.setDaemon(true); return thread;
    });
    private static final ExecutorService CLOSE_IO = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "inductive-export-close"); thread.setDaemon(true); return thread;
    });
    private static final long EXPORT_TIMEOUT_MS = 30_000L;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "inductive-diagnostics");
        thread.setDaemon(true);
        return thread;
    });
    private static final Set<String> NUMBERS = Set.of("status", "state", "previous", "bondState", "role",
        "rssi", "mtu", "generation", "durationMs", "ageMs", "timeoutMs", "properties", "permissions",
        "serviceCount", "characteristicCount", "descriptorCount", "instanceId", "writeType", "http", "bytes", "length",
        "keyBytes", "ivBytes", "encryptValueBytes", "sdk", "versionCode", "requestCode", "count",
        "operationId", "samples", "rssiMin", "rssiMax", "connectionCount", "testCount");
    private static final Set<String> BOOLEANS = Set.of("accepted", "connected", "current", "stale",
        "available", "enabled", "permission", "connectPermission", "legacyPermission", "adminPermission",
        "locationPermission", "notificationsPermission", "batteryExempt", "powerSave", "interactive",
        "ownerVerified", "materialAvailable", "vehicleEnabled", "ble1Present", "ble2Present", "keyPresent",
        "ivPresent", "encryptValuePresent", "vinPresent", "vinMatches", "bindingPresent", "settingsVinPresent",
        "truncated", "ok", "auth", "authorizationFresh", "canConnect", "canSystemPair", "protocolVerified",
        "vehicleRegistered", "automaticUnlock", "autoConnect", "transportLe", "resumed", "systemPrompt",
        "hasHome", "hasSettings", "readable", "writable", "notifiable", "indicatable");
    private static final Set<String> TEXT_KEYS = Set.of("operation", "reason", "error", "phase", "source",
        "endpoint", "flag", "kind", "stage", "type", "transportState", "testId", "outcome", "scope");
    private static final Set<String> TEXT_VALUES = Set.of("page_open", "vehicle_selected", "new_test",
        "restore", "refresh", "connect", "pair", "disconnect", "cancel", "forget", "close", "snapshot",
        "idle", "loading", "cached", "configured", "needs_refresh", "not_authorized", "deleting", "error",
        "connecting", "connected_unverified", "connecting_protocol_pending", "discovering_services_protocol_pending",
        "system_bonding_protocol_pending", "system_pairing_requested_protocol_pending", "system_bonded_protocol_pending",
        "system_pairing_timeout_protocol_pending", "disconnected_protocol_pending", "unsupported_service",
        "cancelled", "stale_session", "authorization_expired", "owner_not_verified", "vehicle_fetch_failed",
        "settings_fetch_failed", "invalid_vehicle_data", "vault_unavailable", "generation_unknown", "invalid_role",
        "unsupported_role", "need_bluetooth_permission", "missing_bluetooth_address", "system_pairing_not_available",
        "connect_first", "bluetooth_permission_denied", "bluetooth_disabled", "bluetooth_unavailable",
        "invalid_bluetooth_address", "gatt_connection_unavailable", "gatt_connection_failed", "gatt_connection_timeout",
        "service_discovery_failed", "protocol_service_missing", "protocol_service_limit", "system_pairing_timeout",
        "system_pairing_rejected", "system_pairing_not_bonded", "unexpected_failure", "permission_denied",
        "permission_granted", "permission_cancelled", "activity_stopped", "activity_destroyed", "activity_resumed",
        "activity_paused", "identity_changed", "authorization_expired_locally", "user_cancelled", "superseded",
        "instance_mismatch", "callback_stale", "bluetooth_off", "receiver_unavailable", "no_connection",
        "BluetoothGatt", "SecurityException", "IOException", "IllegalArgumentException", "JSONException",
        "RuntimeException", "Exception", "vehicle_home", "vehicle_settings", "before", "after", "complete",
        "home", "settings", "missing", "null", "invalid", "true", "false", "string", "object", "array",
        "boolean", "number", "other", "inductiveUnlocking", "inductiveUnlocking2", "inductiveUnlocking3Flag",
        "hmiBleMacEnable", "bondStateChanged", "adapterStateChanged", "connectGatt", "discoverServices",
        "readRemoteRssi", "createBond", "onConnectionStateChange", "onServicesDiscovered", "onReadRemoteRssi",
        "onMtuChanged", "onCharacteristicRead", "onCharacteristicWrite", "onCharacteristicChanged",
        "onDescriptorRead", "onDescriptorWrite", "onServiceChanged", "registerReceiver", "unregisterReceiver",
        "permission_request", "permission_result", "settings_open", "bluetooth_settings", "app_settings",
        "view_log", "export_requested", "export_cancelled", "export_written", "export_failed", "export_snapshot",
        "storage_unavailable", "event_limit", "file_limit", "queue_limit", "privacy_filtered", "details_limit",
        "vehicle_locked", "vehicle_awake", "official_closed", "official_background", "near_vehicle", "retry",
        "system_prompt_shown", "system_prompt_accepted", "system_prompt_rejected", "observed_no_unlock",
        "observed_unlock", "official_pair_success", "official_pair_failure", "test_finished", "unknown",
        // page_timing 的 scope：round=本轮起点，page=页面创建（ui_created/session_ready/ui_first_frame 用）。
        "round", "page",
        "primary", "secondary", "system_pairing_failed_protocol_pending", "system_pairing_failed", "gatt_disconnected",
        "bluetooth_connection_failed", "bluetooth_operation_failed", "rssi_read_failed",
        "inductive_invalid_vin_mismatch", "inductive_invalid_vin_missing", "inductive_invalid_shared_vehicle",
        "inductive_invalid_home", "inductive_invalid_vin", "inductive_invalid_owner_id", "inductive_invalid_owner_uid",
        "materials", "connection", "rssi", "hold", "reconnect", "cancel_probe", "environment", "permission", "bluetooth_restore",
        "lifecycle", "distance", "official_compare", "system_bond", "not_run", "running", "passed", "failed", "skipped",
        "observed", "plan_started", "plan_finished", "invalid_test", "material_missing", "materials_read_complete",
        "materials_timeout", "connection_services_observed", "rssi_samples_observed", "rssi_sample_timeout", "rssi_test_timeout",
        "rssi_sample_gap", "rssi_value_unavailable", "rssi_timeout", "hold_window_observed", "hold_observation_unavailable",
        "reconnects_observed", "reconnect_timeout", "local_cancel_recorded", "operation_not_started", "observation_limit",
        "already_bonded", "system_bonded", "environment_checked", "bluetooth_on", "bluetooth_restored", "page_left",
        "page_returned", "distance_near", "distance_far", "ui_created", "session_ready", "control_ready", "ui_first_frame");
    private static final Set<String> KINDS = Set.of("controller_action", "controller_disconnect", "controller_failure",
        "controller_result_dropped", "controller_state", "controller_end", "connect_request", "vault_result", "api_request",
        "api_result", "vehicle_validation", "vehicle_fields", "generation_flag", "gatt_connect_request", "gatt_call_result",
        "bond_observed", "bond_request", "bond_ignored", "bond_timeout", "bond_call_result", "gatt_timeout", "gatt_exception",
        "gatt_cancel", "gatt_callback_connection", "gatt_callback_services", "gatt_callback_rssi", "gatt_callback_mtu",
        "gatt_callback_io", "gatt_structure", "adapter_broadcast", "bond_broadcast", "receiver_state", "gatt_callback_dropped",
        "gatt_callback_accepted", "gatt_state", "gatt_end", "gatt_release", "user_action", "test_observation", "activity_lifecycle",
        "permission_request", "permission_result", "environment", "diagnostic_failure", "privacy_filtered", "limit",
        "test_start", "test_result", "test_plan", "page_timing");
    private static final Set<String> ARRAYS = Set.of("services", "characteristics", "descriptors", "flags");

    static final class Trace {
        private final Context context;
        private final long epoch;
        private final String runId = java.util.UUID.randomUUID().toString();
        private final AppLog.Scope journal;
        private File file;
        private final long startElapsed = SystemClock.elapsedRealtime();
        private final long startedAt = System.currentTimeMillis();
        private int sequence, written;
        private boolean initialized;
        private boolean limitWritten;
        private volatile boolean queueRejected;
        private volatile boolean limited;
        private volatile String failure = "";

        private Trace(Context c, NativeStore.Session session, String reason) {
            Context app = c.getApplicationContext();
            context = app == null ? c : app;
            epoch = diagnosticEpoch.get();
            journal = AppLog.application(context, "inductive").withRun(runId);
            String why = TEXT_VALUES.contains(reason) ? reason : "unknown";
            synchronized (QUEUE_LOCK) {
                if (epoch == diagnosticEpoch.get()) NativeStore.journal(journal, "background", "感应连接诊断", "started", "info", "reason=" + why);
            }
            enqueue(() -> {
                try {
                    file = new File(directory(context), "run-" + runId + ".jsonl");
                    JSONObject header = metadata(context, session, reason, startedAt).put("runId", runId);
                    ensureDirectory(file.getParentFile());
                    append(header);
                    initialized = true;
                    trim(context, file);
                } catch (Exception error) { failed("storage_unavailable"); }
            }, true);
        }

        void event(String kind, Object... fields) {
            if (epoch != diagnosticEpoch.get()) return;
            JSONObject details = new JSONObject();
            boolean filtered = false;
            try {
                for (int i = 0; i + 1 < fields.length; i += 2) {
                    if (!(fields[i] instanceof String)) { filtered = true; continue; }
                    String key = (String) fields[i];
                    Object value = safeValue(key, fields[i + 1], 0);
                    if (value == null) filtered = true;
                    else details.put(key, value);
                }
                if (fields.length % 2 != 0) filtered = true;
                if (details.toString().getBytes(StandardCharsets.UTF_8).length > MAX_DETAIL_BYTES) {
                    details = new JSONObject().put("reason", "details_limit").put("truncated", true);
                    limited = true;
                }
                if (!KINDS.contains(kind)) { kind = "privacy_filtered"; filtered = true; }
                if (filtered) { details.put("truncated", true); limited = true; }
                synchronized (QUEUE_LOCK) {
                    if (epoch != diagnosticEpoch.get()) return;
                    // 通信回执再经导出元数据白名单；高频 RSSI/结构逐项与 API 正文不进应用日志。
                    if (!Set.of("gatt_callback_rssi", "gatt_structure",
                        "api_request", "api_result", "vehicle_fields", "generation_flag", "page_timing").contains(kind)) {
                        String level = "";
                        if (details.optBoolean("stale") || kind.contains("dropped") || kind.contains("ignored")) level = "warn";
                        else if (kind.contains("failure") || kind.contains("exception") || kind.contains("timeout")
                            || details.has("ok") && !details.optBoolean("ok")) level = "err";
                        else if (details.optBoolean("ok") || "test_result".equals(kind) && "passed".equals(details.optString("outcome"))) level = "ok";
                        NativeStore.journal(journal, "user_action".equals(kind) || "controller_action".equals(kind) ? "action" : "background",
                            "感应连接", kind, level.isEmpty() ? "info" : level,
                            BleLogMetadata.project(details).put("seq", sequence + 1)
                                .put("durationMs", Math.max(0, SystemClock.elapsedRealtime() - startElapsed))
                                .put("retryCount", 0).toString());
                    }

                    JSONObject row = new JSONObject().put("kind", kind).put("seq", ++sequence)
                        .put("at", System.currentTimeMillis()).put("ms", Math.max(0, SystemClock.elapsedRealtime() - startElapsed))
                        .put("details", details);
                    enqueue(() -> {
                        try {
                            if (!initialized || file == null || !file.isFile()) {
                                failed("storage_unavailable");
                                return;
                            }
                            if (queueRejected) marker("queue_limit");
                            if (written >= MAX_EVENTS || file.length() + row.toString().getBytes(StandardCharsets.UTF_8).length + 256 > MAX_RUN_BYTES) {
                                marker(written >= MAX_EVENTS ? "event_limit" : "file_limit");
                                limited = true;
                                return;
                            }
                            append(row); written++;
                            trim(context, file);
                        } catch (Exception error) { failed("storage_unavailable"); }
                    }, false);
                }
            } catch (Exception error) { failed("privacy_filtered"); }
        }

        boolean limited() { return limited; }
        String failure() { return failure; }
        AppLog.Scope journalScope() { return journal; }

        private void failed(String reason) {
            synchronized (QUEUE_LOCK) {
                if (epoch != diagnosticEpoch.get()) return;
                limited = true; failure = reason;
                try {
                    context.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE).edit()
                        .putBoolean("recording_incomplete", true).apply();
                } catch (RuntimeException ignored) { }
            }
        }

        private void enqueue(Runnable action, boolean required) {
            if (epoch != diagnosticEpoch.get()) return;
            if (!submit(() -> { if (epoch == diagnosticEpoch.get()) action.run(); })) {
                queueRejected = true;
                failed("queue_limit");
            }
        }

        private void marker(String reason) throws Exception {
            if (limitWritten || file.length() + 128 > MAX_RUN_BYTES) return;
            limitWritten = true;
            append(new JSONObject().put("kind", "limit").put("reason", reason));
        }

        private void append(JSONObject row) throws Exception {
            byte[] bytes = (row.toString() + "\n").getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                out.write(bytes);
                out.getFD().sync();
            }
        }
    }

    static Trace begin(Context c, NativeStore.Session session, String reason) {
        return new Trace(c, session, reason);
    }

    private static JSONObject metadata(Context c, NativeStore.Session session, String reason, long startedAt) throws Exception {
        return new JSONObject().put("kind", "metadata").put("schema", SCHEMA).put("startedAt", startedAt)
            .put("runId", UUID.randomUUID().toString()).put("reason", TEXT_VALUES.contains(reason) ? reason : "unknown")
            .put("vehicle", alias(c, session, false)).put("account", alias(c, session, true))
            .put("environment", environment(c));
    }

    private static boolean submit(Runnable work) { return submit(work, null); }

    private static boolean submit(Runnable work, Runnable stale) {
        synchronized (QUEUE_LOCK) {
            if (pending.get() >= MAX_PENDING) { rejected.incrementAndGet(); return false; }
            long epoch = diagnosticEpoch.get();
            pending.incrementAndGet();
            IO.execute(() -> {
                try {
                    if (epoch == diagnosticEpoch.get()) work.run();
                    else if (stale != null) stale.run();
                } finally { pending.decrementAndGet(); }
            });
            return true;
        }
    }

    static void read(Context c, Consumer<JSONObject> callback) {
        Runnable unavailable = () -> {
            try { callback.accept(new JSONObject().put("schema", SCHEMA).put("reportUnavailable", true).put("queueRejected", true)); }
            catch (Exception ignored) { }
        };
        if (!submit(() -> {
            try { recoverSnapshots(c); } catch (Exception ignored) { }
            callback.accept(report(c));
        }, unavailable)) unavailable.run();
    }

    static boolean exportBusy() { return exportBusy.get(); }
    static String exportState() { return exportState; }
    static String latestSnapshot(Context c) {
        String id = c.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE).getString("latest_snapshot", "");
        return id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}") ? id : "";
    }

    static void freeze(Context c, Consumer<String> callback) {
        if (!exportBusy.compareAndSet(false, true)) { callback.accept(""); return; }
        exportState = "loading";
        Context app = c.getApplicationContext();
        if (!submit(() -> {
            String id = "";
            File output = null, partial = null;
            boolean committed = false;
            try {
                recoverSnapshots(app);
                JSONObject report = report(app);
                if (report.optBoolean("reportUnavailable")) throw new IllegalStateException();
                byte[] bytes = report.toString(2).getBytes(StandardCharsets.UTF_8);
                if (bytes.length > 3 * MAX_TOTAL_BYTES) throw new IllegalArgumentException();
                File dir = new File(directory(app), "exports"); ensureDirectory(dir);
                id = UUID.randomUUID().toString();
                File file = new File(dir, id + ".json"), temp = new File(dir, id + ".part");
                output = file; partial = temp;
                try (FileOutputStream out = new FileOutputStream(temp)) { out.write(bytes); out.getFD().sync(); }
                if (!temp.renameTo(file)) throw new IllegalStateException();
                String digest = hex(MessageDigest.getInstance("SHA-256").digest(bytes));
                if (!app.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE).edit()
                        .putString("snapshot-" + id, digest).putString("latest_snapshot", id).commit()) throw new IllegalStateException();
                committed = true;
                trimSnapshots(app, file);
            } catch (Exception ignored) { id = ""; }
            finally {
                if (!committed && output != null) output.delete();
                if (partial != null) partial.delete();
                exportState = id.isEmpty() ? "export_failed" : "export_snapshot";
                exportBusy.set(false);
            }
            callback.accept(id);
        }, () -> callback.accept(""))) {
            exportState = "export_failed"; exportBusy.set(false); callback.accept("");
        }
    }

    static boolean hasSnapshot(Context c, String id) {
        try { return snapshotBytes(c, id).length > 0; }
        catch (Exception invalid) { return false; }
    }

    private static byte[] snapshotBytes(Context c, String id) throws Exception {
        File file = snapshot(c, id);
        if (!file.isFile() || file.length() > 3 * MAX_TOTAL_BYTES) throw new IllegalArgumentException();
        byte[] bytes;
        try (FileInputStream in = new FileInputStream(file)) { bytes = readBounded(in, 3 * MAX_TOTAL_BYTES); }
        if (bytes.length > 3 * MAX_TOTAL_BYTES) throw new IllegalArgumentException();
        String digest = hex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!digest.equals(c.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE).getString("snapshot-" + id, ""))) throw new IllegalArgumentException();
        return bytes;
    }

    private static boolean validDestination(Uri destination) {
        return destination != null && "content".equals(destination.getScheme()) && destination.isHierarchical()
            && destination.getAuthority() != null && !destination.getAuthority().isEmpty();
    }

    private static File snapshot(Context c, String id) {
        if (id == null || !id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw new IllegalArgumentException();
        return new File(new File(directory(c), "exports"), id + ".json");
    }

    private static final class ExportJob {
        final Consumer<Boolean> callback;
        final CancellationSignal cancellation = new CancellationSignal();
        final java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        volatile OutputStream stream;
        volatile java.util.concurrent.ScheduledFuture<?> timeout;
        final Runnable expire = () -> finish(false);
        ExportJob(Consumer<Boolean> callback) { this.callback = callback; }
        void finish(boolean ok) {
            if (!done.compareAndSet(false, true)) return;
            if (timeout != null) timeout.cancel(false);
            currentExport.compareAndSet(this, null);
            exportState = ok ? "export_written" : "export_failed";
            exportBusy.set(false);
            if (!ok) {
                CLOSE_IO.execute(() -> {
                    try { cancellation.cancel(); } catch (RuntimeException ignored) { }
                    OutputStream out = stream;
                    if (out != null) try { out.close(); } catch (Exception ignored) { }
                });
            }
            callback.accept(ok);
        }
    }

    static void cancelExport() {
        ExportJob job = currentExport.get();
        if (job != null) job.finish(false);
    }

    static void exportSnapshot(Context c, String id, Uri destination, Consumer<Boolean> callback) {
        if (!validDestination(destination) || !exportBusy.compareAndSet(false, true)) { callback.accept(false); return; }
        if (providerOccupied.get()) { exportBusy.set(false); callback.accept(false); return; }
        exportState = "loading";
        Context app = c.getApplicationContext();
        ExportJob job = new ExportJob(callback);
        currentExport.set(job);
        job.timeout = TIMER.schedule(job.expire, EXPORT_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        if (!submit(() -> {
            if (job.done.get()) return;
            try {
                byte[] bytes = snapshotBytes(app, id);
                if (job.done.get()) return;
                if (!providerOccupied.compareAndSet(false, true)) { job.finish(false); return; }
                EXPORT_IO.execute(() -> {
                    try {
                        if (job.done.get()) return;
                        ParcelFileDescriptor descriptor = app.getContentResolver().openFileDescriptor(destination, "wt", job.cancellation);
                        if (descriptor == null) throw new IllegalStateException();
                        try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor)) {
                            job.stream = out;
                            if (job.done.get()) return;
                            out.write(bytes); out.flush();
                        }
                        job.finish(true);
                    } catch (Exception ignored) { job.finish(false); }
                    finally { job.stream = null; providerOccupied.set(false); }
                });
            } catch (Exception ignored) { job.finish(false); }
        }, () -> job.finish(false))) job.finish(false);
    }

    static void export(Context c, Uri destination, Consumer<Boolean> callback) {
        if (!validDestination(destination)) { callback.accept(false); return; }
        freeze(c, id -> {
            if (id.isEmpty()) callback.accept(false);
            else exportSnapshot(c, id, destination, callback);
        });
    }

    private static void recoverSnapshots(Context c) throws Exception {
        File dir = new File(directory(c), "exports");
        File[] values = dir.listFiles(f -> f.isFile() && f.getName().matches("[0-9a-f-]{36}\\.(?:part|json)"));
        if (values == null) return;
        var prefs = c.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE);
        int checked = 0;
        for (File file : values) {
            if (++checked > 64) break;
            String id = file.getName().substring(0, 36);
            if (file.getName().endsWith(".part") || !prefs.getString("snapshot-" + id, "").matches("[0-9a-f]{64}")) {
                file.delete();
            }
        }
    }

    private static void trimSnapshots(Context c, File current) {
        File[] values = current.getParentFile().listFiles(f -> f.isFile() && f.getName().matches("[0-9a-f-]{36}\\.json"));
        if (values == null) return;
        Arrays.sort(values, Comparator.comparingLong(File::lastModified).reversed());
        int kept = 1;
        for (File file : values) {
            if (file.equals(current)) continue;
            if (kept++ >= 2 && file.delete()) {
                String id = file.getName().substring(0, 36);
                c.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE).edit().remove("snapshot-" + id).apply();
            }
        }
    }

    static JSONObject report(Context c) {
        JSONObject result = new JSONObject();
        JSONArray runs = new JSONArray();
        int unreadable = 0, incomplete = 0;
        try {
            List<File> files = files(c);
            long bytes = 0;
            for (File file : files) {
                if (file.length() > MAX_RUN_BYTES || (bytes += file.length()) > MAX_TOTAL_BYTES || runs.length() >= MAX_RUNS) {
                    unreadable++; continue;
                }
                try {
                    JSONArray events = new JSONArray();
                    JSONObject metadata = null;
                    boolean tail = false, ended = false;
                    int eventCount = 0;
                    long expectedSequence = 1, lastMs = -1;
                    boolean markerSeen = false;
                    byte[] raw;
                    try (FileInputStream in = new FileInputStream(file)) { raw = readBounded(in, MAX_RUN_BYTES); }
                    if (raw.length > MAX_RUN_BYTES) throw new IllegalArgumentException();
                    int start = 0;
                    for (int end = 0; end <= raw.length; end++) {
                        if (end < raw.length && raw[end] != 10) continue;
                        if (end == start) { start = end + 1; continue; }
                        if (end == raw.length) { tail = true; break; }
                        try {
                            String line = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                                .onUnmappableCharacter(CodingErrorAction.REPORT)
                                .decode(ByteBuffer.wrap(raw, start, end - start)).toString();
                            JSONObject row = new JSONObject(line);
                            if (metadata == null) {
                                if (!"metadata".equals(row.optString("kind")) || !SCHEMA.equals(row.optString("schema"))) throw new IllegalArgumentException();
                                metadata = safeMetadata(row);
                            } else {
                                JSONObject cleaned = safeEvent(row);
                                if (cleaned == null) { tail = true; }
                                else if ("limit".equals(cleaned.optString("kind"))) {
                                    if (!markerSeen) { events.put(cleaned); markerSeen = true; }
                                    else tail = true;
                                }
                                else if (eventCount >= MAX_EVENTS) { tail = true; }
                                else {
                                    long seq = cleaned.optLong("seq"), ms = cleaned.optLong("ms");
                                    if (seq != expectedSequence || ms < lastMs) tail = true;
                                    expectedSequence = seq + 1; lastMs = ms;
                                    events.put(cleaned); eventCount++;
                                    // 两种终态都算本轮结束：controller_end=页面销毁，plan_finished=用户点了「结束本轮」。
                                    // 只认 controller_end 会把正常结束的轮次显示成未收尾（真机导出里就这样）。
                                    String kind = cleaned.optString("kind");
                                    ended |= "controller_end".equals(kind)
                                        || ("test_plan".equals(kind)
                                            && "plan_finished".equals(cleaned.optJSONObject("details").optString("reason")));
                                }
                            }
                        } catch (Exception error) { tail = true; }
                        start = end + 1;
                    }
                    if (metadata == null) throw new IllegalArgumentException();
                    if (tail) incomplete++;
                    runs.put(new JSONObject().put("metadata", metadata).put("events", events).put("incomplete", tail)
                        .put("runEnded", ended).put("summary", summarize(events)));
                } catch (Exception error) { unreadable++; }
            }
            result.put("schema", SCHEMA).put("exportedAt", System.currentTimeMillis()).put("runs", runs)
                .put("recordingIncomplete", c.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE).getBoolean("recording_incomplete", false))
                .put("unreadableRuns", unreadable).put("incompleteRuns", incomplete).put("queueRejectedOperations", rejected.get())
                .put("retentionPrunedRuns", c.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE).getInt("pruned", 0))
                .put("limits", new JSONObject().put("runs", MAX_RUNS).put("eventsPerRun", MAX_EVENTS)
                    .put("totalBytes", MAX_TOTAL_BYTES).put("retentionDays", 7))
                .put("privacy", "No VIN, vehicle name, account identifiers, MAC, token, key, IV, raw responses or BLE payloads")
                .put("protocolVerified", false).put("vehicleRegistered", false).put("physicalUnlockVerified", false)
                .put("officialAppTrafficCaptured", false)
                .put("limitations", "Own-app connection/system-bond diagnostics only. User observations are not protocol verification. No authentication/registration/automatic unlock is implemented. GATT payloads and other apps are not captured.");
        } catch (Exception error) {
            try { result.put("schema", SCHEMA).put("runs", runs).put("reportUnavailable", true).put("protocolVerified", false); }
            catch (Exception ignored) { }
        }
        return result;
    }

    private static JSONObject summarize(JSONArray events) throws Exception {
        JSONObject summary = new JSONObject();
        String lastState = "unknown", lastError = "";
        int attempts = 0, callbacks = 0, bonds = 0, stale = 0;
        JSONArray testResults = new JSONArray();
        int tests = 0, failedTests = 0;
        boolean limited = false;
        for (int i = 0; i < events.length(); i++) {
            JSONObject row = events.optJSONObject(i), details = row.optJSONObject("details");
            String kind = row.optString("kind");
            if ("connect_request".equals(kind)) attempts++;
            if (kind.startsWith("gatt_callback")) callbacks++;
            if ("bond_request".equals(kind)) bonds++;
            if (details != null) {
                if (details.has("transportState")) lastState = details.optString("transportState");
                if (details.has("error")) lastError = details.optString("error");
                if (details.optBoolean("stale")) stale++;
                limited |= details.optBoolean("truncated");
                if ("test_result".equals(kind)) {
                    tests++;
                    if ("failed".equals(details.optString("outcome"))) failedTests++;
                    if (testResults.length() < 128) {
                        JSONObject entry = new JSONObject();
                        for (String key : new String[]{"testId", "role", "outcome", "reason", "durationMs", "samples",
                                "rssiMin", "rssiMax", "connectionCount"}) {
                            if (details.has(key)) entry.put(key, details.opt(key));
                        }
                        testResults.put(entry);
                    } else limited = true;
                }
            }
            limited |= "limit".equals(kind) || "diagnostic_failure".equals(kind);
        }
        return summary.put("connectAttempts", attempts).put("gattCallbacks", callbacks).put("systemBondRequests", bonds)
            .put("staleEvents", stale).put("lastState", lastState).put("lastError", lastError).put("limited", limited)
            .put("testsRecorded", tests).put("testsFailed", failedTests).put("testResults", testResults);
    }

    private static Object safeValue(String key, Object value, int depth) throws Exception {
        if (depth > 4) return null;
        if ("code".equals(key) && value instanceof String && ((String) value).matches("[0-9]{1,8}|")) return value;
        if (NUMBERS.contains(key) && value instanceof Number && Double.isFinite(((Number) value).doubleValue())) return value;
        if (BOOLEANS.contains(key) && value instanceof Boolean) return value;
        if (TEXT_KEYS.contains(key) && value instanceof String && (TEXT_VALUES.contains(value) || "".equals(value))) return value;
        if ("uuid".equals(key) && value instanceof String && ((String) value).matches("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            return ((String) value).toLowerCase(Locale.ROOT);
        }
        if (ARRAYS.contains(key) && value instanceof JSONArray) {
            JSONArray clean = new JSONArray();
            JSONArray input = (JSONArray) value;
            if (input.length() > 256) return null;
            for (int i = 0; i < input.length(); i++) {
                if (!(input.opt(i) instanceof JSONObject)) return null;
                JSONObject row = (JSONObject) input.opt(i), output = new JSONObject();
                var keys = row.keys();
                while (keys.hasNext()) {
                    String field = keys.next();
                    Object safe = safeValue(field, row.opt(field), depth + 1);
                    if (safe == null) return null;
                    output.put(field, safe);
                }
                clean.put(output);
            }
            return clean;
        }
        return null;
    }

    private static JSONObject safeEvent(JSONObject row) throws Exception {
        String kind = row.optString("kind");
        if (!KINDS.contains(kind)) return null;
        if ("limit".equals(kind)) {
            String reason = row.optString("reason");
            return new JSONObject().put("kind", "limit").put("reason", Set.of("event_limit", "file_limit", "queue_limit").contains(reason) ? reason : "event_limit");
        }
        JSONObject details = row.optJSONObject("details");
        if (details == null || !(row.opt("seq") instanceof Number) || !(row.opt("at") instanceof Number)
                || !(row.opt("ms") instanceof Number)) return null;
        JSONObject clean = new JSONObject();
        var keys = details.keys();
        while (keys.hasNext()) {
            String key = keys.next(); Object value = safeValue(key, details.opt(key), 0);
            if (value == null) return null;
            clean.put(key, value);
        }
        return new JSONObject().put("kind", kind).put("seq", row.opt("seq")).put("at", row.opt("at"))
            .put("ms", row.opt("ms")).put("details", clean);
    }

    private static JSONObject safeMetadata(JSONObject row) throws Exception {
        JSONObject clean = new JSONObject().put("schema", SCHEMA);
        for (String key : new String[]{"runId", "vehicle", "account"}) {
            Object value = row.opt(key);
            if (!(value instanceof String) || !("runId".equals(key) ? ((String) value).matches("[0-9a-f-]{36}")
                    : ((String) value).matches("(?:vehicle|account)-[0-9a-f]{16}|unavailable"))) throw new IllegalArgumentException();
            clean.put(key, value);
        }
        if (!(row.opt("startedAt") instanceof Number)) throw new IllegalArgumentException();
        String reason = row.optString("reason");
        clean.put("startedAt", row.opt("startedAt")).put("reason", TEXT_VALUES.contains(reason) ? reason : "unknown");
        JSONObject env = row.optJSONObject("environment"), safe = new JSONObject();
        if (env != null) {
            for (String key : new String[]{"manufacturer", "model", "release", "appVersion"}) {
                Object value = env.opt(key);
                if (value instanceof String) safe.put(key, platformText((String) value));
            }
            for (String key : new String[]{"sdk", "versionCode"}) if (env.opt(key) instanceof Number) safe.put(key, env.opt(key));
        }
        return clean.put("environment", safe);
    }

    private static JSONObject environment(Context c) throws Exception {
        PackageInfo info = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
        return new JSONObject().put("manufacturer", platformText(Build.MANUFACTURER)).put("model", platformText(Build.MODEL))
            .put("sdk", Build.VERSION.SDK_INT).put("release", platformText(Build.VERSION.RELEASE))
            .put("appVersion", platformText(info.versionName)).put("versionCode", Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode);
    }

    private static String platformText(String value) {
        if (value == null || value.length() > 80 || !value.matches("[A-Za-z0-9 ._+()/:-]*")) return "unknown";
        if (value.matches(".*[0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){5}.*")
                || value.toLowerCase(Locale.ROOT).matches(".*(?:bearer|token|secret|password|authorization|cookie).*")) return "unknown";
        return value;
    }

    private static String alias(Context c, NativeStore.Session session, boolean account) throws Exception {
        if (session == null) return "unavailable";
        var prefs = c.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE);
        String salt;
        synchronized (SALT_LOCK) {
            salt = prefs.getString("salt", "");
            if (!salt.matches("[0-9a-f]{64}")) {
                byte[] bytes = new byte[32]; new SecureRandom().nextBytes(bytes); salt = hex(bytes);
                if (!prefs.edit().putString("salt", salt).commit()) return "unavailable";
            }
        }
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        for (String value : account ? new String[]{salt, "account", session.accountId}
                : new String[]{salt, "vehicle", session.vehicleAccountId, session.vehicleUid, session.vin}) {
            byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
            hash.update(ByteBuffer.allocate(4).putInt(bytes.length).array()); hash.update(bytes);
        }
        return (account ? "account-" : "vehicle-") + hex(hash.digest()).substring(0, 16);
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) text.append(String.format(Locale.ROOT, "%02x", value & 255));
        return text.toString();
    }

    private static byte[] readBounded(InputStream in, int limit) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer, 0, Math.min(buffer.length, limit + 1 - bytes.size()))) != -1) {
            bytes.write(buffer, 0, count);
            if (bytes.size() > limit) throw new IllegalArgumentException();
        }
        return bytes.toByteArray();
    }

    /** 中央清理只删诊断：作废已排队/活动 trace，绝不能碰配对与 InductiveVault 密钥。 */
    static void clearAppLogDiagnostics(Context c) throws java.io.IOException {
        java.util.concurrent.Future<?> clear;
        synchronized (QUEUE_LOCK) {
            diagnosticEpoch.incrementAndGet();
            ExportJob export = currentExport.get();
            if (export != null) export.finish(false);
            exportState = "idle"; exportBusy.set(false);
            // 清理任务不吃有限事件队列额度；先排 barrier 再放锁，新 Trace 必须写在删除之后。
            clear = IO.submit(() -> {
                try {
                    deleteDiagnosticTree(directory(c));
                    if (!c.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE).edit().clear().commit()) {
                        throw new java.io.IOException("diagnostics_preferences_clear_failed");
                    }
                    rejected.set(0);
                } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            });
        }
        try { clear.get(30, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new java.io.IOException("diagnostics_clear_interrupted", interrupted);
        } catch (java.util.concurrent.TimeoutException timeout) {
            throw new java.io.IOException("diagnostics_clear_timeout", timeout);
        } catch (java.util.concurrent.ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof java.io.UncheckedIOException) throw ((java.io.UncheckedIOException) cause).getCause();
            throw new java.io.IOException("diagnostics_clear_failed", cause);
        }
    }

    private static void deleteDiagnosticTree(File root) throws java.io.IOException {
        if (java.nio.file.Files.isSymbolicLink(root.toPath())) throw new java.io.IOException("unsafe_path");
        if (!root.exists()) return;
        if (!root.isDirectory()) throw new java.io.IOException("unsafe_path");
        File[] entries = root.listFiles();
        if (entries == null) throw new java.io.IOException("unreadable_directory");
        for (File file : entries) {
            if (java.nio.file.Files.isSymbolicLink(file.toPath())) throw new java.io.IOException("unsafe_path");
            if (file.isDirectory()) deleteDiagnosticTree(file);
            else if (file.isFile()) java.nio.file.Files.delete(file.toPath());
            else throw new java.io.IOException("unsafe_path");
        }
        java.nio.file.Files.delete(root.toPath());
    }

    private static File directory(Context c) { return new File(c.getNoBackupFilesDir(), "inductive-diagnostics"); }

    private static void ensureDirectory(File dir) throws Exception {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException();
    }

    private static List<File> files(Context c) {
        File dir = directory(c);
        if (dir.exists() && !dir.isDirectory()) throw new IllegalStateException();
        File[] values = dir.listFiles(file -> file.isFile() && file.getName().matches("run-[0-9a-f-]{36}\\.jsonl"));
        if (values == null) {
            if (dir.exists()) throw new IllegalStateException();
            return new ArrayList<>();
        }
        Arrays.sort(values, Comparator.comparingLong(File::lastModified).reversed());
        return new ArrayList<>(Arrays.asList(values));
    }

    private static void trim(Context c, File current) {
        List<File> values = files(c);
        long total = current.isFile() ? current.length() : 0;
        int kept = current.isFile() ? 1 : 0, removed = 0;
        for (File file : values) {
            if (file.equals(current)) continue;
            boolean expired = System.currentTimeMillis() - file.lastModified() > RETENTION_MS;
            if (expired || kept >= MAX_RUNS || total + file.length() > MAX_TOTAL_BYTES) {
                if (file.delete()) removed++;
            } else { kept++; total += file.length(); }
        }
        if (removed > 0) {
            var prefs = c.getSharedPreferences("inductive_diagnostics", Context.MODE_PRIVATE);
            long next = (long) prefs.getInt("pruned", 0) + removed;
            prefs.edit().putInt("pruned", (int) Math.min(Integer.MAX_VALUE, next)).apply();
        }
    }
}
