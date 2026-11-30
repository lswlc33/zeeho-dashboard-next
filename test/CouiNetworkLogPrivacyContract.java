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
    public static void main(String[] args) throws Exception {
        Context context = new Context(new File(args[0]));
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
        String journal = AppLog.readJson(context, "", 200), exported = AppLog.exportText(context);
        for (String secret : new String[]{"synthetic-private-account-id", "synthetic-private-account-name", "synthetic-private-host", "synthetic-private-vin", "synthetic-private-token", "synthetic-private-cookie", "synthetic-private-key", "synthetic-private-wifi", "synthetic-private-server-message"}) {
            check(!journal.contains(secret), "private input absent from journal");
            check(!exported.contains(secret), "private input absent from export");
        }
        check(journal.contains("ota_check_version") && exported.contains("ota_check_version"), "safe endpoint remains searchable and exportable");
        System.out.println("PASS synthetic safe network lifecycle and privacy: " + checks + " assertions");
    }
}
