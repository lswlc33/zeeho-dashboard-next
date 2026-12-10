package io.github.lswlc33.zeehowebnext;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Pure history retention/redaction policy; no notification sending or account lookup. */
final class NotificationHistoryPolicy {
    private static final long STATE_WINDOW_MS = 15 * 60_000L;
    private static final String HIDDEN = "[credential hidden]";
    private static final Pattern PRIVATE_PAIR = Pattern.compile(
        "(?i)([\"']?\\b(?:[a-z0-9_-]*token[a-z0-9_-]*|[a-z0-9_-]*secret[a-z0-9_-]*|password|pwd|credential|api[_-]?key|authorization|cookie)[\"']?\\s*[:=]\\s*)(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^\\s<>&,;\\x5b\\x5d]+)");
    private static final Pattern PRIVATE_XML = Pattern.compile(
        "(?is)(<(?:[\\w.-]+:)?(?:[\\w-]*secret[\\w-]*|password|pwd|credential|authorization|cookie)\\b[^>]*>)[^<]*");

    private NotificationHistoryPolicy() { }

    static String safe(String value, String... secrets) {
        String text = value == null ? "" : value;
        if (secrets != null) for (String secret : secrets) {
            if (secret != null && !secret.isEmpty()) text = text.replace(secret, HIDDEN);
        }
        // The active personal/vehicle credentials are in a lock-free immutable receipt; never take business locks here.
        NativeStore.Session session = NativeStore.receiptSnapshot();
        if (session != null) {
            if (session.token != null && !session.token.isEmpty()) text = text.replace(session.token, HIDDEN);
            if (session.vehicleToken != null && !session.vehicleToken.isEmpty()) text = text.replace(session.vehicleToken, HIDDEN);
        }
        // Scrub Bearer before an Authorization pair can otherwise consume only its prefix.
        text = AppLog.sanitizeJournalField(text);
        text = PRIVATE_PAIR.matcher(text).replaceAll("$1" + HIDDEN);
        text = PRIVATE_XML.matcher(text).replaceAll("$1" + HIDDEN);
        // Notification.Builder already bounds each visible field. Do not apply UI/log-preview clipping.
        return AppLog.sanitizeJournalField(text);
    }

    static String key(String tag, int id) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                ((tag == null ? "" : tag) + "|" + id).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    static boolean replaceState(JSONObject previous, JSONObject next) {
        String kind = next.optString("kind");
        boolean state = "service".equals(kind) || "ride".equals(kind) || "charge_progress".equals(kind)
            || "cast".equals(kind) || "carlife".equals(kind);
        long gap = next.optLong("at") - previous.optLong("at");
        return state && next.optBoolean("ok") && previous.optBoolean("ok")
            && next.optInt("schema") >= 2 && previous.optInt("schema") >= 2
            && !next.optString("notificationKey").isEmpty()
            && kind.equals(previous.optString("kind"))
            && next.optString("notificationKey").equals(previous.optString("notificationKey"))
            && next.optString("accountId").equals(previous.optString("accountId"))
            && next.optString("sessionId").equals(previous.optString("sessionId"))
            && gap >= 0 && gap <= STATE_WINDOW_MS;
    }

    static JSONObject project(JSONObject source, String... secrets) throws Exception {
        JSONObject result = new JSONObject();
        for (String field : new String[]{"eventId", "kind", "title", "text", "bigText", "bigTitle", "summary",
                "subText", "style", "channel", "notificationKey", "reason", "phase"}) {
            result.put(field, safe(source.optString(field), secrets));
        }
        for (String field : new String[]{"schema", "at", "firstAt", "updates", "notificationId", "mergedCount"}) {
            if (source.has(field)) result.put(field, source.optLong(field));
        }
        if (source.has("ok")) result.put("ok", source.optBoolean("ok"));
        result.put("contentCaptured", source.optBoolean("contentCaptured", false));
        boolean legacyMissing = source.optInt("schema") < 2
            && (source.optString("text").trim().isEmpty() || source.optInt("mergedCount") > 1);
        result.put("legacyContentMissing", legacyMissing);
        // Legacy compaction used a count label as text; it is metadata, not recovered notification content.
        if (legacyMissing && source.optInt("mergedCount") > 1) result.put("text", "");
        return result;
    }
}
