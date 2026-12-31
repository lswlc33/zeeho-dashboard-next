package io.github.lswlc33.zeehowebnext;

import android.app.Notification;
import android.content.Context;
import android.os.Bundle;
import org.json.JSONObject;

/** Captures only visible text from the exact Notification submitted by the app. Never serializes extras/intents. */
public final class AppNotificationHistory {
    private AppNotificationHistory() { }

    static JSONObject capture(Notification notification, String tag, int id, String... secrets) {
        JSONObject content = new JSONObject();
        try {
            content.put("schema", 2).put("at", System.currentTimeMillis())
                .put("notificationId", id).put("notificationKey", NotificationHistoryPolicy.key(tag, id))
                .put("contentCaptured", notification != null);
            if (notification == null) return content;
            Bundle extras = notification.extras;
            content.put("title", text(extras, Notification.EXTRA_TITLE, secrets))
                .put("text", text(extras, Notification.EXTRA_TEXT, secrets))
                .put("bigText", text(extras, Notification.EXTRA_BIG_TEXT, secrets))
                .put("bigTitle", text(extras, Notification.EXTRA_TITLE_BIG, secrets))
                .put("summary", text(extras, Notification.EXTRA_SUMMARY_TEXT, secrets))
                .put("subText", text(extras, Notification.EXTRA_SUB_TEXT, secrets))
                .put("style", text(extras, Notification.EXTRA_TEMPLATE, secrets))
                .put("channel", NotificationHistoryPolicy.safe(notification.getChannelId(), secrets));
        } catch (RuntimeException ignored) {
            try { content.put("contentCaptured", false); } catch (Exception unused) { }
        } catch (Exception ignored) { }
        return content;
    }

    private static String text(Bundle extras, String key, String[] secrets) {
        Object value = extras == null ? null : extras.get(key);
        return value instanceof CharSequence ? NotificationHistoryPolicy.safe(value.toString(), secrets) : "";
    }

    /** Called after notify/startForeground returns (or in its failure branch), never by a builder. */
    public static void record(Context context, AppLog.Scope scope, String kind, String tag, int id,
                              Notification notification, boolean success, String reason) {
        try { recordCaptured(context, scope, kind, capture(notification, tag, id), success, reason); }
        catch (Exception ignored) { /* History must not alter notification/service success. */ }
    }

    static void recordCaptured(Context context, AppLog.Scope scope, String kind, JSONObject content,
                               boolean success, String reason) {
        String phase = success ? "submitted" : "failed";
        String detail = "notificationId=" + content.optInt("notificationId")
            + ";channel=" + content.optString("channel");
        NotifyLog.record(context, scope, kind, content.optString("title"), content.optString("text"),
            success, reason, phase, success ? "ok" : "warn", detail, content);
    }
}
