package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;

/** Synthetic metadata only: never reads existing app journals or opens a network connection. */
final class CouiNetworkLogPrivacyContract {
    private static int checks;
    private static void check(boolean ok, String description) {
        checks++;
        if (!ok) throw new AssertionError(description);
    }
    private static JSONObject row(Context context, String id) throws Exception {
        JSONArray rows = new JSONObject(AppLog.readJson(context, "", 200)).getJSONArray("entries");
        JSONObject found = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject next = rows.getJSONObject(i);
            if (id.equals(next.optString("id"))) {
                check(found == null, "one row per logical request");
                found = next;
            }
        }
        check(found != null, "request is visible in journal");
        return found;
    }
    private static JSONObject rowByApi(Context context, String api) throws Exception {
        JSONArray rows = new JSONObject(AppLog.readJson(context, "", 200)).getJSONArray("entries");
        JSONObject found = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject next = rows.getJSONObject(i);
            if (!api.equals(next.optString("api"))) continue;
            found = next;
        }
        check(found != null, "request alias is visible in journal: " + api);
        return found;
    }
    public static void main(String[] args) throws Exception {        Context context = new Context(new File(args[0]));
        AppLog.Scope scope = AppLog.account(context, "synthetic-private-account-id", "synthetic-private-account-name", "native-api");
        AppLog.NetworkRequest observed = AppLog.startNetwork(scope, "ota_check_version", "GET");
        JSONObject queued = row(context, observed.id());
        check("queued".equals(queued.optString("phase")) && "not_sent".equals(queued.optString("transport")), "queue is not a sent request");
        observed.executing(); observed.sent(); observed.headers(200);
        observed.complete("10000", true, false);
        JSONObject completed = row(context, observed.id());
        check(completed.optInt("status") == 200 && "ok".equals(completed.optString("business")), "HTTP and business recorded separately");
        check("pending".equals(completed.optString("disposition")), "transport completion does not claim repository adoption");
        long terminalAt = completed.optLong("responseAt");
        observed.failed("transport_error"); observed.timeout(); observed.cancelled(); observed.complete("500", false, false);
        JSONObject sticky = row(context, observed.id());
        check(sticky.optLong("responseAt") == terminalAt && "ok".equals(sticky.optString("business")), "racing terminal callbacks cannot overwrite result");
        observed.discarded(); observed.discarded();
        JSONObject discarded = row(context, observed.id());
        check(discarded.optInt("status") == 200 && "ok".equals(discarded.optString("business")) && "discarded".equals(discarded.optString("disposition")), "late stale result retains HTTP and business");

        AppLog.NetworkRequest streamFailure = AppLog.startNetwork(scope, "ota_check_version", "GET");
        streamFailure.executing(); streamFailure.sent(); streamFailure.headers(503); streamFailure.failed("transport_error");
        JSONObject failed = row(context, streamFailure.id());
        check(failed.optInt("status") == 503 && "unknown".equals(failed.optString("business")), "headers survive subsequent stream failure");
        AppLog.NetworkRequest rejected = AppLog.startNetwork(scope, "ota_check_version", "GET"); rejected.rejected();
        JSONObject busy = row(context, rejected.id());
        check("not_sent".equals(busy.optString("transport")) && "rejected".equals(busy.optString("phase")), "queue rejection never claims a network send");
        AppLog.NetworkRequest unknown = AppLog.startNetwork(scope, "ota_check_version", "GET");
        unknown.headers(200); unknown.complete("10000", false, true);
        check("unknown".equals(row(context, unknown.id()).optString("business")), "malformed or truncated response remains unknown");
        String unsafe = "https://synthetic-private-host.invalid/synthetic-private-vin?token=synthetic-private-token";
        AppLog.NetworkRequest privacy = AppLog.startNetwork(scope, unsafe, unsafe);
        privacy.failed(unsafe); privacy.discarded();
        AppLog.NetworkRequest nullInputs = AppLog.startNetwork(scope, null, null); nullInputs.failed(null);
        check("unknown".equals(row(context, nullInputs.id()).optString("api")), "null metadata cannot break network work");
        AppLog.NetworkRequest businessFailure = AppLog.startNetwork(scope, "set_property", "POST");
        businessFailure.headers(200); businessFailure.complete("40001", false, false);
        check("err".equals(row(context, businessFailure.id()).optString("level")), "business failure is searchable by error level");
        AppLog.Request applicationRequest = AppLog.startMetadataRequest(null, "integral_tasks", "GET");
        applicationRequest.executing(); applicationRequest.sent(); applicationRequest.headers(200);
        applicationRequest.finishApiResponse(200, "10000", "", true, false, new JSONObject(), 2, false, "");
        check(AppLog.readJson(context, "", 200).contains("integral_tasks"), "default Java clients retain application-scope metadata");
        AppLog.Request legacy = AppLog.startMetadataRequest(scope, "vehicle_home", "POST");
        legacy.executing(); legacy.sent(); legacy.headers(200);
        legacy.requestHeaders(java.util.Map.of("Authorization", "synthetic-private-token", "Cookie", "synthetic-private-cookie"));
        legacy.finishApiResponse(200, "10000", "synthetic-private-server-message", true, false,
            new JSONObject().put("encryptInfo", "synthetic-private-key").put("wifiAddress", "synthetic-private-wifi"), 500, false, "synthetic-private-token");
        AppLog.Request defaultOff = AppLog.startMetadataRequest(scope, "battery_info", "GET");
        defaultOff.requestHeaders(java.util.Map.of("Authorization", "synthetic-private-token"));
        check("".equals(rowByApi(context, "battery_info").optString("reqHeaders")), "detailed headers are off by default");
        AppLog.setDetailEnabled(context, true);
        check(AppLog.detailEnabled(context), "detailed mode switch is observable");
        AppLog.Request detailed = AppLog.startMetadataRequest(scope, "ride_home", "POST",
            "/v1.0/app/cfmoto/vehiclehomepage/query", new JSONObject().put("vin", "SYNTHETIC"));
        detailed.executing();
        detailed.requestHeaders(java.util.Map.of("Content-Type", "application/json", "cfmoto-x-sign", "synthetic-signature",
            "Authorization", "synthetic-private-token"));
        detailed.sent(); detailed.headers(200);
        detailed.finishApiResponse(200, "10000", "", true, false, new JSONObject().put("soc", 72), 40, false, "");
        JSONObject detail = rowByApi(context, "ride_home");
        check(detail.optString("reqBody").contains("SYNTHETIC"), "detailed mode records a bounded request body");
        check(detail.optString("reqHeaders").toLowerCase().contains("content-type"), "detailed mode records request headers");
        check(detail.optString("reqHeaders").contains("synthetic-signature"), "signature headers stay reproducible in detailed mode");
        check(!detail.optString("reqHeaders").contains("synthetic-private-token"), "Authorization value stays hidden in detailed mode");
        check(detail.optString("url").contains("vehiclehomepage") && !detail.optString("url").contains("://"), "detailed rows keep the path without a host");
        check(detail.optString("respBody").contains("soc"), "detailed mode records a bounded response excerpt");
        AppLog.NetworkRequest coui = AppLog.startNetwork(scope, "vehicle_home", "GET", "/v1/vehiclehomepage");
        coui.headers(200);
        coui.detailResponse(new JSONObject().put("soc", 72).put("marker", "SYNTHETIC_RESPONSE"));
        coui.complete("10000", true, false);
        check(row(context, coui.id()).optString("respBody").contains("SYNTHETIC_RESPONSE"),
            "COUI transport response body reaches the detailed journal row");
        AppLog.NetworkRequest empty = AppLog.startNetwork(scope, "vehicle_list", "GET", "/v1/vehicle");
        empty.headers(200); empty.complete("10000", true, false);
        JSONObject emptyRow = row(context, empty.id());
        check(emptyRow.optString("respBody").isEmpty() && !emptyRow.optBoolean("respTruncated"),
            "an empty detailed response stays empty instead of a metadata marker");
        StringBuilder large = new StringBuilder();
        for (int i = 0; i < 40_000; i++) large.append('x');
        AppLog.NetworkRequest capped = AppLog.startNetwork(scope, "msg_list", "GET", "/v1/message/list");
        capped.detailResponse(large.toString()); capped.complete("10000", true, false);
        JSONObject cappedRow = row(context, capped.id());
        check(cappedRow.optBoolean("respTruncated") && cappedRow.optString("respBody").contains("超出单条上限"),
            "a capped detailed response is flagged as truncated");
        AppLog.setDetailEnabled(context, false);
        check(!AppLog.detailEnabled(context), "detailed mode can be switched off");
        legacy.discard("synthetic-private-vin");
        for (String stage : new String[]{"start", "ready", "error", "stop"}) AppLog.networkPlatform(scope, "audio_preview", stage);
        JSONArray platformRows = new JSONObject(AppLog.readJson(context, "", 200)).getJSONArray("entries");
        int platformCount = 0;
        for (int i = 0; i < platformRows.length(); i++) {
            JSONObject next = platformRows.getJSONObject(i);
            if (!next.optString("title").contains("audio_preview")) continue;
            platformCount++;
            check("event".equals(next.optString("kind")) && "network".equals(next.optString("category")), "platform lifecycle is a network event");
            check(!next.has("status") && !next.has("httpOk") && !next.has("business"), "platform events never invent HTTP or business success");
        }
        check(platformCount == 4, "all four allowlisted platform phases are visible");
        AppLog.networkPlatform(scope, unsafe, "start"); AppLog.networkPlatform(scope, "audio_preview", unsafe);
        AppLog.networkPlatform(scope, null, null);
        check(new JSONObject(AppLog.readJson(context, "", 200)).getJSONArray("entries").length() == platformRows.length(), "unsafe platform metadata is rejected");
        String[] meterStages = {"start", "ready", "install_requested", "error", "cancelled", "outcome_unknown", "stop"};
        for (String stage : meterStages) AppLog.networkPlatform(scope, "meter_phone_ota", stage);
        JSONArray meterRows = new JSONObject(AppLog.readJson(context, "", 200)).getJSONArray("entries");
        int meterCount = 0;
        java.util.Set<String> seenMeterStages = new java.util.HashSet<>();
        for (int i = 0; i < meterRows.length(); i++) {
            JSONObject next = meterRows.getJSONObject(i);
            if (!next.optString("title").contains("meter_phone_ota")) continue;
            meterCount++;
            String stage = next.optString("phase");
            seenMeterStages.add(stage);
            check("event".equals(next.optString("kind")) && "network".equals(next.optString("category")), "TCP OTA stages are network events");
            for (String httpField : new String[]{"status", "httpOk", "business", "method", "requestHeaders", "responseHeaders", "requestBody", "responseBody"}) {
                check(!next.has(httpField), "TCP OTA never invents HTTP fields: " + httpField);
            }
            check(AppLog.networkAccountAlias(scope.sessionId, scope.accountId).equals(next.optString("accountId")), "TCP OTA retains a session-hashed frozen owner");
            check(("platform_session=meter_phone_ota;stage=" + stage).equals(next.optString("detail")), "TCP OTA contains fixed safe metadata only");
            if ("outcome_unknown".equals(stage)) check("warn".equals(next.optString("level")), "possible side effects remain an unknown outcome warning");
        }
        check(meterCount == meterStages.length && seenMeterStages.containsAll(java.util.Arrays.asList(meterStages)), "all fixed TCP OTA stages are visible once");
        AppLog.networkPlatform(scope, "meter_phone_ota", unsafe);
        AppLog.networkPlatform(scope, "meter_phone_ota", null);
        for (String stage : new String[]{"success", "installed", "200", "HTTP_200"}) AppLog.networkPlatform(scope, "meter_phone_ota", stage);
        for (String stage : new String[]{"install_requested", "cancelled", "outcome_unknown"}) AppLog.networkPlatform(scope, "audio_preview", stage);
        check(new JSONObject(AppLog.readJson(context, "", 200)).getJSONArray("entries").length() == meterRows.length(), "unsafe or invented OTA stages are rejected and cannot broaden other platform aliases");
        AppLog.networkPlatform(null, "meter_phone_ota", "start");
        check(new JSONObject(AppLog.readJson(context, "", 200)).getJSONArray("entries").length() == meterRows.length() + 1, "TCP OTA can fall back to application metadata without a captured owner");
        String journal = AppLog.readJson(context, "", 200), exported = AppLog.exportText(context);
        for (String secret : new String[]{"synthetic-private-account-id", "synthetic-private-account-name", "synthetic-private-host", "synthetic-private-vin", "synthetic-private-token", "synthetic-private-cookie", "synthetic-private-key", "synthetic-private-wifi", "synthetic-private-server-message"}) {
            check(!journal.contains(secret), "private input absent from journal");
            check(!exported.contains(secret), "private input absent from export");
        }
        check(journal.contains("ota_check_version") && exported.contains("ota_check_version"), "safe endpoint remains searchable and exportable");
        AppLog.Scope offline = AppLog.application(context, "meter-pack-push").withRun("meter-pack-fixture");
        for (int i = 0; i < 48; i++) {
            AppLog.event(offline, "network", "仪表固件推送", "fixture", "info", "x".repeat(2400));
        }
        AppLog.event(offline, "network", "仪表固件推送", "trigger", "info", "+3000ms → OTA");
        String full = AppLog.exportText(context);
        check(full.indexOf("+3000ms → OTA") > 128 * 1024 && full.contains("meter-pack-fixture"),
            "offline OTA event retained after 128 KiB with its original run");
        System.out.println("PASS synthetic safe network lifecycle and privacy: " + checks + " assertions");
    }
}