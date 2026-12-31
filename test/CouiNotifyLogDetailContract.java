package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

final class CouiNotifyLogDetailContract {
    private static int checks;

    private static void check(boolean passed, String name) {
        checks++;
        if (!passed) throw new AssertionError(name);
    }

    private static JSONObject legacy(long at, String account, boolean ok) throws Exception {
        return new JSONObject().put("kind", "service").put("title", "前台服务通知")
            .put("detail", "notificationId=1000；channel=service").put("accountId", account)
            .put("ok", ok).put("phase", ok ? "submitted" : "failed").put("at", at);
    }

    private static void history(Context c) throws Exception {
        long now = 1_000_000L;
        JSONObject newest = legacy(now, "a", true), repeated = legacy(now - 1000, "a", true);
        JSONObject other = legacy(now - 2000, "b", true), failed = legacy(now - 3000, "a", false);
        JSONObject beforeFailure = legacy(now - 4000, "a", true);
        JSONObject old = legacy(now - 950_000, "a", true);
        JSONObject aCharge = new JSONObject().put("kind", "charge_start").put("ok", true);
        JSONObject bCharge = new JSONObject(aCharge.toString());
        JSONObject realStart = legacy(now - 5, "a", true).put("title", "Background sync service");
        JSONObject capture = legacy(now - 100, "a", true).put("kind", "capture");
        List<JSONObject> rows = NotifyLog.compactHistory(c, List.of(newest, aCharge, bCharge, capture, repeated,
            other, failed, beforeFailure, old));
        check(rows.size() == 8 && "fixture:2:2".equals(rows.getFirst().optString("text")), "duplicate monitor states group");
        check(rows.getFirst().optInt("mergedCount") == 2 && rows.getFirst().optLong("at") == now
            && rows.getFirst().optLong("firstAt") == now - 1000, "merged count and epoch millis endpoints");
        check(!newest.has("text") && rows.getFirst() != newest, "legacy logs unchanged");
        check(rows.get(1) == aCharge && rows.get(2) == bCharge && rows.get(3) == capture, "business notifications unchanged");
        check(rows.get(5) == failed && !failed.has("mergedCount"), "foreground failure preserved");
        check("b".equals(rows.get(4).optString("accountId")) && !rows.get(4).has("text"), "account boundary");
        check(!rows.get(6).has("text") && !rows.get(7).has("text"), "failure and window split groups");
        check(NotifyLog.compactHistory(c, List.of(newest, realStart, repeated)).size() == 3, "real foreground transition preserved");
        File stored = new File(c.getFilesDir(), "notify/notify_log.json");
        check(stored.getParentFile().mkdirs(), "synthetic history directory created");
        String original = new JSONArray().put(newest).put(repeated).toString();
        Files.writeString(stored.toPath(), original, StandardCharsets.UTF_8);
        check(NotifyLog.read(c).size() == 1 && new JSONArray(NotifyLog.json(c)).length() == 1, "existing native and Web readers use compact history");
        check(original.equals(Files.readString(stored.toPath())), "reading grouped entries never rewrites history");
    }

    private static void journal(Context c) throws Exception {
        String syntheticToken = "fixture-opaque-credential";
        String marker = "synthetic-end";
        JSONObject payload = new JSONObject().put("data", new JSONObject().put("content", "a".repeat(6000) + marker)
            .put("accessToken", "fixture-secret-token").put("password", "fixture-password")
            .put("Authorization", "fixture-auth-header").put("extra", "echo=" + syntheticToken));
        long bytes = payload.toString().getBytes(StandardCharsets.UTF_8).length;
        String small = AppLog.nativeResponseText(payload, bytes, false, syntheticToken);
        check(small.contains(marker) && !small.contains("超出单条上限"), "bounded JSON survives former 4 KiB clipping point");
        check(!small.contains(syntheticToken) && !small.contains("fixture-secret-token")
            && !small.contains("fixture-auth-header") && !small.contains("fixture-password"), "structured response credentials masked");
        check(new JSONObject(small).optJSONObject("response") != null, "small response remains valid JSON");
        String oversized = AppLog.nativeResponseText(payload, 32_000, false, syntheticToken);
        JSONObject summary = new JSONObject(oversized);
        check(summary.optBoolean("bodyOmitted") && summary.optBoolean("logBodyOmitted") && !oversized.contains(marker), "large response summary");
        check(new JSONObject(AppLog.nativeResponseText(payload, bytes, true, syntheticToken)).optBoolean("truncated"), "transport truncation remains distinct");
        String escaped = AppLog.nativeResponseText(new JSONObject().put("array", new JSONArray().put("漢".repeat(6200))),
            8000, false, syntheticToken);
        check(new JSONObject(escaped).optBoolean("logBodyOmitted"), "serialized UTF-8 budget enforced too");
        check(AppLog.sanitizeJournalField("a".repeat(140_000) + marker).endsWith(marker), "readback retains fields above legacy sanitizer cap");
        String largeText = AppLog.sanitizeJournalField("😀".repeat(AppLog.MAX_ROW_BYTES / 4 + 1));
        check(largeText.getBytes(StandardCharsets.UTF_8).length <= AppLog.MAX_ROW_BYTES
            && StandardCharsets.UTF_8.newEncoder().canEncode(largeText), "Unicode-safe byte cap includes marker");

        AppLog.Scope scope = AppLog.application(c, "synthetic-contract");
        AppLog.Request request = AppLog.startRequest(scope, "synthetic-api", "GET", "https://invalid.example", null);
        request.finishApiResponse(200, "10000", "fixture " + syntheticToken, true, false, payload, bytes, false, syntheticToken);
        JSONArray entries = new JSONObject(AppLog.readJson(c, "", 10)).optJSONArray("entries");
        check(entries != null && entries.length() == 1, "journal row persisted");
        String row = entries.optJSONObject(0).optString("respBody");
        check(row.contains(marker) && !row.contains(syntheticToken), "journal readback keeps the safe response");
        AppLog.Request tooLarge = AppLog.startRequest(scope, "synthetic-api", "GET", "https://invalid.example", null);
        tooLarge.finishApiResponse(200, "synthetic-code", "synthetic-status", true, false, payload, 32000, false, syntheticToken);
        AppLog.Request unstructured = AppLog.startRequest(scope, "synthetic-api", "GET", "https://invalid.example", null);
        unstructured.finish(200, "synthetic-other", "", true, false, "b".repeat(9000) + "unstructured-tail");
        String exported = AppLog.exportText(c);
        check(exported.contains(marker) && !exported.contains(syntheticToken) && !exported.contains("fixture-password"), "TXT export reads retained redacted body");
        check(exported.contains("logBodyOmitted") && exported.contains("synthetic-code") && exported.contains("synthetic-status"), "exported large response keeps bounded summary and status");
        check(!exported.contains("unstructured-tail"), "generic native response budget unchanged");

        AppLog.Scope route = AppLog.application(c, "meter-pack-push");
        AppLog.event(route, "network", "synthetic OTA", "route", "info", "fixture-route-probe");
        AppLog.event(route.withRun("fixture-meter-pack"), "network", "synthetic OTA", "trigger", "info", "fixture-ota-trigger");
        String filler = "x".repeat(3900);
        for (int i = 0; i < AppLog.MAX_BYTES / filler.length() + 64; i++) {
            AppLog.event(scope, "network", "synthetic chatter", "test", "info", filler);
            if (i % 128 == 127) AppLog.flush(c);
        }
        exported = AppLog.exportText(c);
        check(!exported.contains("fixture-route-probe"), "capacity evicts ordinary route probes");
        check(exported.contains("fixture-meter-pack") && exported.contains("fixture-ota-trigger"),
            "capacity retains native OTA stages with a run ID");
    }

    private static void contentHistory(Context c) throws Exception {
        android.app.Notification card = new android.app.Notification();
        String expanded = "通知正文\n" + "完整文字😀".repeat(750) + "tail-marker";
        card.extras.putCharSequence(android.app.Notification.EXTRA_TITLE, new StringBuilder("实际构建标题"));
        card.extras.putCharSequence(android.app.Notification.EXTRA_TEXT, "短正文");
        card.extras.putCharSequence(android.app.Notification.EXTRA_BIG_TEXT, expanded);
        card.extras.putString(android.app.Notification.EXTRA_SUMMARY_TEXT, "实际摘要");
        card.extras.putString(android.app.Notification.EXTRA_SUB_TEXT, "附加说明");
        card.extras.putString(android.app.Notification.EXTRA_TEMPLATE, "android.app.Notification$BigTextStyle");
        card.extras.putString("private-extra", "fixture-unrelated-secret");
        JSONObject captured = AppNotificationHistory.capture(card, "fixture-tag", 1002);
        check(captured.optInt("schema") == 2 && captured.optBoolean("contentCaptured"), "actual notification content captured");
        check(captured.optString("title").equals("实际构建标题") && captured.optString("bigText").equals(expanded), "styled title and complete expanded text");
        check(captured.optString("summary").equals("实际摘要") && captured.optString("style").endsWith("BigTextStyle"), "summary and style preserved");
        check(!captured.toString().contains("fixture-unrelated-secret") && !captured.toString().contains("fixture-tag"), "unrelated extras and raw tag excluded");
        check(captured.optString("notificationKey").equals(NotificationHistoryPolicy.key("fixture-tag", 1002))
            && !captured.optString("notificationKey").equals(NotificationHistoryPolicy.key("different-tag", 1002)), "stable tag/id identity");
        String safe = NotificationHistoryPolicy.safe("Authorization: Bearer bearer-fixture secret=secret-fixture password=pass-fixture token=token-fixture fixture-current-token fixture-vehicle-token raw-explicit-fixture END", "raw-explicit-fixture");
        check(!safe.contains("bearer-fixture") && !safe.contains("secret-fixture") && !safe.contains("pass-fixture")
            && !safe.contains("token-fixture") && !safe.contains("fixture-current-token") && !safe.contains("fixture-vehicle-token")
            && !safe.contains("raw-explicit-fixture") && safe.endsWith("END"), "credentials masked without removing safe body");
        AppNotificationHistory.recordCaptured(c, null, "charge_progress", captured, true, "");
        JSONObject update = new JSONObject(captured.toString()).put("at", captured.optLong("at") + 1000).put("text", "更新正文");
        AppNotificationHistory.recordCaptured(c, null, "charge_progress", update, true, "");
        List<JSONObject> rows = NotifyLog.read(c);
        check(rows.size() == 1 && rows.getFirst().optInt("updates") == 2 && rows.getFirst().optString("text").equals("更新正文"), "ongoing card replaces latest state");
        check(rows.getFirst().optLong("firstAt") == captured.optLong("at") && rows.getFirst().optLong("at") == update.optLong("at"), "update timestamps preserved");
        AppNotificationHistory.recordCaptured(c, null, "charge_start", captured, true, "");
        AppNotificationHistory.recordCaptured(c, null, "charge_start", update, true, "");
        check(NotifyLog.read(c).size() == 3, "important alerts remain separate events with same notification id");
        AppNotificationHistory.recordCaptured(c, null, "charge_progress", update, false, "SyntheticReject");
        AppNotificationHistory.recordCaptured(c, null, "charge_progress", new JSONObject(update.toString()).put("at", update.optLong("at") + 1), true, "");
        check(NotifyLog.read(c).size() == 5 && !NotifyLog.read(c).get(1).optBoolean("ok"), "failure retained and splits state replacement");
        JSONObject missing = NotificationHistoryPolicy.project(new JSONObject().put("kind", "message").put("title", "legacy"));
        check(missing.optBoolean("legacyContentMissing") && missing.optString("text").isEmpty() && !missing.has("notificationId"), "legacy missing content is explicit without invented id or body");
        JSONObject oldBody = NotificationHistoryPolicy.project(new JSONObject().put("text", "old actual content"));
        check(!oldBody.optBoolean("legacyContentMissing") && oldBody.optString("text").equals("old actual content"), "old available content retained");
        JSONObject projection = NotifyLog.readForHistory(c).getFirst();
        check(projection.optString("bigText").equals(expanded) && projection.optInt("notificationId") == 1002
            && !projection.has("detail") && projection.optBoolean("ok"), "safe projection keeps full contents and submission metadata only");
        JSONObject empty = AppNotificationHistory.capture(null, null, 1000);
        check(!empty.optBoolean("contentCaptured") && empty.optString("text").isEmpty(), "unbuilt attempts never fabricate notification text");
    }

    public static void main(String[] args) throws Exception {
        history(new Context(new File(args[0], "history")));
        contentHistory(new Context(new File(args[0], "content-history")));
        File journalDir = new File(args[0], "journal");
        check(journalDir.mkdir(), "synthetic journal directory created");
        journal(new Context(journalDir));
        System.out.println("PASS synthetic notification and log detail contract: " + checks + " assertions");
    }
}
