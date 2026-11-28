package io.github.lswlc33.zeehowebnext;

import org.json.JSONArray;
import org.json.JSONObject;

/** 单一安全投影；BLE、GPS、通知和文件都不拷贝原始云响应或诊断字段。 */
final class RideProjection {
    private static final String[] METRICS = {"speedKph", "socPercent", "voltageV", "tempC", "powerDeltaRaw"};
    private RideProjection() { }

    static JSONObject telemetry(JSONObject source, JSONObject stamps, JSONObject times) {
        JSONObject values = new JSONObject();
        try {
            for (String key : METRICS) {
                Object raw = source == null ? null : source.opt(key);
                long at = positiveTime(stamps == null ? null : stamps.opt(key));
                if (!(raw instanceof Number) || at == 0) continue;
                double value = ((Number) raw).doubleValue();
                if (!Double.isFinite(value) || !validMetric(key, value)) continue;
                values.put(key, raw); times.put(key, at);
            }
            Object mode = source == null ? null : source.opt("modeRaw");
            long modeAt = positiveTime(stamps == null ? null : stamps.opt("modeRaw"));
            if (mode instanceof Number && modeAt > 0) {
                double value = ((Number) mode).doubleValue();
                if (Double.isFinite(value) && value >= 0 && value <= 0xffffffffL && value == Math.rint(value)) {
                    values.put("modeRaw", mode); times.put("modeRaw", modeAt);
                    int gear = CouiGaugePolicy.gearCode(mode);
                    if (gear >= 0) { values.put("gearCode", gear); times.put("gearCode", modeAt); }
                }
            }
            Object gear = source == null ? null : source.opt("gearCode");
            long gearAt = positiveTime(stamps == null ? null : stamps.opt("gearCode"));
            // 旧存档只有 gearCode 时兼容；有原码时，未知/过期原码不能被旧档位覆盖。
            if ((source == null || !source.has("modeRaw")) && gear instanceof Number && gearAt > 0) {
                double value = ((Number) gear).doubleValue();
                if (value >= 0 && value <= 3 && value == Math.rint(value)) {
                    values.put("gearCode", value); times.put("gearCode", gearAt);
                }
            }
        } catch (Exception ignored) { }
        return values;
    }

    private static boolean validMetric(String key, double value) {
        switch (key) {
            case "speedKph": return value >= 0 && value <= 400;
            case "socPercent": return value >= 0 && value <= 100;
            case "voltageV": return value >= 0 && value <= 200;
            case "tempC": return value >= -80 && value <= 200;
            case "powerDeltaRaw": return value >= -0xffffffffL && value <= 0xffffffffL;
            default: return false;
        }
    }

    static long positiveTime(Object value) {
        if (!(value instanceof Number)) return 0;
        double n = ((Number) value).doubleValue();
        return Double.isFinite(n) && n > 0 && n <= Long.MAX_VALUE && n == Math.rint(n) ? ((Number) value).longValue() : 0;
    }

    private static final java.util.Set<String> REASONS = new java.util.HashSet<>(java.util.Arrays.asList(
        "operation_failed", "foreground_required", "stale_session", "permission_required", "transport_busy", "busy",
        "stale_ticket", "invalid_action", "ending", "initializing", "service_start_failed", "service_start_timeout",
        "snapshot_failed", "notification_start_failed", "notification_update_failed", "location_foreground_failed",
        "bluetooth_disabled", "refresh_required", "sample_gap", "auth_rejected", "owner_not_verified",
        "renew_material_changed", "renew_failed", "renew_queue_full", "user_stop", "notification_stop", "service_destroyed", "task_removed",
        "save_queue_full", "save_limit_reached", "save_open_failed", "save_write_failed", "save_finish_failed",
        "save_close_failed", "save_sync_failed", "records_unavailable", "records_queue_full", "records_parse_limit",
        "records_read_failed", "records_bad_header", "records_bad_tail", "records_recovery_failed", "unfinished_record",
        "record_end", "provider_disabled", "location_request_failed", "waiting_fix", "stale_fix", "gps_snapshot_failed",
        "gatt_error", "connect_timeout", "connect_failed", "write_failed", "write_timeout", "response_timeout",
        "connect_first", "material_encoding", "missing_bluetooth_address", "invalid_vehicle_data", "cloud_failed",
        "subscription_ack_invalid", "auth_failed", "permission_denied", "read_only", "queue_full", "response_invalid",
        "operation_not_ready", "challenge_invalid", "subscription_failed"));
    static String code(String value) {
        // 原生生成的机器码穿透投影；禁止正文、地址及长串混入诊断。
        return value != null && value.matches("[a-z][a-z0-9_]{0,119}") ? value : "operation_failed";
    }

    static JSONObject currentGps(JSONObject value) {
        if (value == null) return gps(false, "disabled", "", null, null, 0);
        long at = positiveTime(value.opt("at")), age = System.currentTimeMillis() - at;
        Object speed = value.opt("speedKph");
        if ("fresh".equals(value.optString("state")) && (!(speed instanceof Number) || at <= 0
                || age < 0 || age >= 10_000L || value.optLong("seq") <= 0))
            return gps(value.optBoolean("enabled"), "stale", "stale_fix", null, null, value.optLong("seq"));
        return copy(value);
    }

    static JSONObject gps(boolean enabled, String state, String reason, Double speed, Long at, long seq) {
        boolean valid = "fresh".equals(state) && speed != null && Double.isFinite(speed)
            && speed >= 0 && speed <= 400 && at != null && at > 0 && seq > 0;
        return json("enabled", enabled, "state", state, "reason", reason == null ? "" : reason,
            "speedKph", valid ? speed : null, "at", valid ? at : null, "seq", Math.max(0, seq));
    }

    static JSONObject build(String ticket, String recordingId, String state, String recordState, String reason,
            JSONObject raw, JSONObject gps, boolean gpsOver50, long samples, long elapsed,
            boolean permission, boolean bluetooth, JSONObject records) {
        JSONObject times = new JSONObject();
        JSONObject metrics = telemetry(raw == null ? null : raw.optJSONObject("telemetry"),
            raw == null ? null : raw.optJSONObject("telemetryTimes"), times);
        // 仅实时展示滤陈旧字段；文件/sample 白名单仍按原始时间轴验证，不抹掉历史数据。
        JSONObject fresh = new JSONObject(), freshTimes = new JSONObject();
        long now = System.currentTimeMillis();
        java.util.Iterator<String> keys = metrics.keys();
        try {
            while (keys.hasNext()) {
                String key = keys.next(); long at = positiveTime(times.opt(key)), age = now - at;
                if (age >= 0 && age < 10_000L) { fresh.put(key, metrics.opt(key)); freshTimes.put(key, at); }
            }
        } catch (Exception ignored) { }
        metrics = fresh; times = freshTimes;
        if (raw == null) raw = new JSONObject();
        boolean terminal = "stopped".equals(state) || "error".equals(state) || "idle".equals(state);
        boolean paired = !terminal && raw.optBoolean("connected") && raw.optInt("bond1") == 12;
        JSONArray steps = new JSONArray().put(json("id", "bond", "done", paired))
            .put(json("id", "bind", "done", false)).put(json("id", "cloud", "done", false))
            .put(json("id", "query", "done", false));
        JSONArray summaries = records == null ? null : records.optJSONArray("records");
        return json("ok", true, "ticket", ticket, "recordingId", recordingId, "state", state,
            "recordState", recordState, "reason", reason, "busy", !terminal && raw.optBoolean("busy"),
            "stage", terminal ? state : raw.optString("state", state), "supported2", raw.opt("supported2"),
            "canReadVehicle", !terminal && raw.optBoolean("canReadVehicle"),
            "canConnect", !terminal && raw.optBoolean("canConnect"), "vehicleName", "",
            "paired", paired, "connected", !terminal && raw.optBoolean("connected"),
            "authenticated", !terminal && raw.optBoolean("authenticated"), "steps", steps,
            "queryPending", false, "telemetry", metrics, "telemetryTimes", times,
            "telemetryRunning", !terminal && raw.optBoolean("telemetryRunning"),
            "dashRunning", !terminal && raw.optBoolean("dashRunning"),
            "dashConfirmed", !terminal && raw.optBoolean("dashConfirmed"),
            "dashSeen", !terminal && raw.optBoolean("dashSeen"),
            "permissionGranted", permission, "bluetoothEnabled", bluetooth,
            "finished", terminal && !"idle".equals(state), "incomplete", false, "pairAvailable", false,
            "recordedSamples", Math.max(0, samples), "elapsedMs", Math.max(0, elapsed),
            "gps", currentGps(gps),
            "gpsOver50", gpsOver50, "renewing", raw.optBoolean("renewing"),
            "renewReason", codeOrEmpty(raw.optString("renewReason", "")),
            "records", summaries == null ? new JSONArray() : copy(summaries),
            "recordsReady", records != null && records.optBoolean("recordsReady"),
            "recordsError", records == null ? "" : codeOrEmpty(records.optString("recordsError", "")));
    }

    static JSONObject idle(JSONObject records) {
        return build("", "", "idle", "waiting", "", null, null, false, 0, 0, false, false, records);
    }
    static String failure(String reason) {
        JSONObject value = idle(null);
        try { value.put("ok", false).put("state", "error").put("recordState", "error").put("reason", code(reason)); }
        catch (Exception ignored) { }
        return value.toString();
    }
    static String accepted(String ticket, boolean accepted, String reason, boolean busy) {
        return json("ok", accepted, "accepted", accepted, "reason", codeOrEmpty(reason), "busy", busy,
            "ticket", ticket == null ? "" : ticket).toString();
    }
    static JSONObject sample(JSONObject source, JSONObject stamps, String origin) {
        JSONObject times = new JSONObject(), values;
        if ("gps".equals(origin)) {
            values = new JSONObject();
            Object speed = source == null ? null : source.opt("speedKph");
            long at = positiveTime(stamps == null ? null : stamps.opt("speedKph"));
            if (speed instanceof Number && at > 0) {
                double n = ((Number) speed).doubleValue();
                if (Double.isFinite(n) && n >= 0 && n <= 400) {
                    try { values.put("gpsSpeedKph", n); times.put("gpsSpeedKph", at); }
                    catch (Exception ignored) { }
                }
            }
        } else values = telemetry(source, stamps, times);
        return json("values", values, "times", times);
    }
    static JSONObject json(Object... pairs) {
        JSONObject out = new JSONObject();
        try { for (int n = 0; n + 1 < pairs.length; n += 2)
            out.put((String) pairs[n], pairs[n + 1] == null ? JSONObject.NULL : pairs[n + 1]); }
        catch (Exception ignored) { }
        return out;
    }
    static JSONObject copy(JSONObject value) {
        try { return new JSONObject(value.toString()); } catch (Exception ignored) { return new JSONObject(); }
    }
    static JSONArray copy(JSONArray value) {
        try { return new JSONArray(value.toString()); } catch (Exception ignored) { return new JSONArray(); }
    }
    private static String codeOrEmpty(String value) { return value == null || value.isEmpty() ? "" : code(value); }
}
