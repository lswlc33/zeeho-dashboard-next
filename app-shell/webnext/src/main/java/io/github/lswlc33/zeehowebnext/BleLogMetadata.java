package io.github.lswlc33.zeehowebnext;

import org.json.JSONObject;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** Application-log boundary: metadata only, never protocol bodies, device identifiers or digests. */
final class BleLogMetadata {
    private BleLogMetadata() { }
    private static Set<String> set(String... values) { return new HashSet<>(Arrays.asList(values)); }
    private static final Set<String> EVENTS = set("ble_operation", "ble_callback", "ble_bond", "ble_services",
        "ble_write", "ble_notify", "ble_stream", "ble_state", "ble_release", "ble_rejected", "ble_stale",
        "ble_listener_error", "ble_failure", "ble_cancel", "protocol_request", "protocol_write", "protocol_response", "response_timeout",
        "pair_request_started", "pair_request_complete", "existing_bond_connected", "gauge_session");
    private static final Set<String> NUMBERS = set("seq", "operationId", "generation", "role", "ctrl", "sent",
        "expected", "ack", "status", "result", "state", "previous", "bondState", "mtu", "bytes", "length",
        "chunk", "count", "durationMs", "timeoutMs", "retryCount", "newState", "serviceCount",
        "characteristicCount", "descriptorCount", "properties", "writeType", "suppressedCount");
    private static final Set<String> FLAGS = set("accepted", "connected", "current", "stale", "ok", "soft",
        "authenticated", "cloudRegistered", "systemBonded", "bindAcknowledged", "partOfPair", "available",
        "enabled", "readable", "writable", "notifiable", "indicatable", "transportLe", "autoConnect");
    private static final Set<String> TEXT_KEYS = set("operation", "phase", "reason", "state", "stage", "outcome");
    private static final Set<String> TEXT = set("unknown", "getBondState", "connectGatt", "pair", "createBond",
        "readRemoteRssi", "connection", "requestMtu", "writeDescriptor", "discoverServices",
        "setCharacteristicNotification", "writeCharacteristic", "send", "notification", "registerReceiver",
        "bondStateChanged", "state", "close", "unregisterReceiver", "unsubscribe", "disconnect", "queue",
        "ready", "frame", "initialize", "broadcast", "failed", "complete", "completed", "refresh", "switch",
        "connect", "save", "serviceChanged", "onConnectionStateChange", "onServicesDiscovered",
        "onMtuChanged", "onCharacteristicRead", "onCharacteristicWrite", "onCharacteristicChanged",
        "onDescriptorRead", "onDescriptorWrite", "onServiceChanged", "onReadRemoteRssi", "observed", "waiting", "accepted", "received", "rejected",
        "fallback", "hid_service", "skipped", "timeout", "stale", "exception", "queued", "writing", "started",
        "requested", "connecting", "initializing", "connected", "disconnected", "cancelled", "idle", "error",
        "scanning", "discovering", "done", "authenticating", "registering", "registering_cloud", "bonding",
        "broadcast_setting", "querying", "subscribing", "auth", "challenge", "response", "gatt_only",
        "mtu_fallback", "mtu_negotiated", "rssi_failed", "notification_too_large", "notification_queue_full",
        "operation_stale", "characteristic_mismatch", "duplicate_callback", "cleanup_active", "cleanup_inactive",
        "permission_denied", "gatt_error", "listener_exception", "not_connected", "queue_full", "invalid_payload",
        "unsupported_command", "operation_busy", "unsupported_ble2", "unsupported_role", "invalid_address",
        "bluetooth_disabled", "bluetooth_unavailable", "bond_failed", "bond_timeout", "notify_failed",
        "missing_service", "missing_characteristic", "permission_required", "transport_busy", "stale_session",
        "auth_expired", "identity_unavailable", "unsupported_device", "prefer_k1", "connect_failed",
        "discover_failed", "unsupported_characteristic", "write_unavailable", "selection_required",
        "selection_unavailable", "not_ready", "invalid_preset", "write_failed", "write_not_sent", "write_timeout",
        "connecting_timeout", "discovering_timeout", "writing_timeout", "scan_complete", "scan_stop_failed",
        "scan_failed", "no_devices", "read_only", "refresh_required", "enable_first", "unsupported_2",
        "material_encoding", "challenge_invalid", "operation_not_ready", "response_timeout", "response_invalid",
        "bind_ack_invalid", "broadcast_rejected", "pair_status_invalid", "query_unconfirmed", "pair_sync_failed",
        "vehicle_not_registered", "ack_unowned", "callback_stale", "instance_mismatch", "no_connection",
        "reconnecting", "stable", "background", "page_disposed", "identity_changed", "manual_disconnect",
        "environment_changed", "restart_requested", "terminal_state", "session_closed");

    static boolean communicationEvent(String name) { return EVENTS.contains(name); }

    /** Fail closed on unknown keys, strings, nested objects, arrays, floating numbers and raw byte arrays. */
    static JSONObject project(JSONObject input) {
        JSONObject out = new JSONObject();
        if (input == null) return out;
        try {
            Iterator<String> keys = input.keys();
            int visited = 0;
            while (keys.hasNext() && visited++ < 128) {
                String key = keys.next(); Object value = input.opt(key);
                if (NUMBERS.contains(key) && value instanceof Number
                        && value.toString().matches("-?[0-9]{1,8}")) {
                    long number = ((Number) value).longValue();
                    if (number >= -1 && number <= 86_400_000L) out.put(key, number);
                } else if (FLAGS.contains(key) && value instanceof Boolean) out.put(key, value);
                else if (TEXT_KEYS.contains(key) && value instanceof String) {
                    String text = (String) value;
                    if (TEXT.contains(text)) out.put(key, text);
                    else if ("reason".equals(key) && text.matches("ble_auth_rejected_status_(unknown|[0-9]{1,5})"))
                        out.put(key, text);
                    else out.put(key, "unknown");
                }
            }
        } catch (Exception ignored) { /* Partial safe metadata is preferable to leaking an error message. */ }
        return out;
    }

    static String level(String event, JSONObject metadata) {
        if (event.contains("timeout") || event.contains("failed") || event.contains("failure")) return "warn";
        if (metadata != null && (metadata.optLong("status", 0) != 0 || metadata.optLong("result", 0) != 0
                || metadata.has("accepted") && !metadata.optBoolean("accepted")
                || metadata.has("ok") && !metadata.optBoolean("ok")
                || set("rejected", "timeout", "stale", "exception").contains(metadata.optString("phase")))) return "warn";
        return "info"; // Transport receipt never claims vehicle authentication or unlock success.
    }
}
