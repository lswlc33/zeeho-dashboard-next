package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import org.json.JSONObject;
import org.json.JSONArray;
import java.lang.reflect.*;
import java.util.*;

/** Synthetic metadata only. This is not real device, provider, account or vehicle acceptance. */
public final class CouiBleLogContract {
    private static int checks;
    private static void check(boolean value, String why) {
        checks++; if (!value) throw new AssertionError(why);
    }
    private static void privacy() throws Exception {
        JSONObject raw = new JSONObject().put("operation", "writeCharacteristic").put("phase", "completed")
            .put("status", 133).put("durationMs", 42).put("retryCount", 0).put("mtu", 247)
            .put("newState", 2).put("previous", 11).put("accepted", false).put("ctrl", 144)
            .put("token", "synthetic-sensitive-token").put("accountId", "synthetic-account")
            .put("vin", "SYNTHETIC_VEHICLE").put("address", "02:00:00:00:00:01")
            .put("name", "synthetic-sensitive-name").put("payload", "synthetic-sensitive-body")
            .put("digest", "sha256:synthetic-sensitive-digest").put("service", UUID.randomUUID().toString())
            .put("detail", new JSONObject().put("status", 0)).put("frames", new JSONArray().put("sensitive"));
        JSONObject safe = BleLogMetadata.project(new JSONObject(raw.toString()));
        check(safe.optInt("status") == 133 && safe.optLong("durationMs") == 42, "parsed GATT code and duration survive");
        check(safe.optInt("mtu") == 247 && safe.has("retryCount") && safe.optInt("retryCount") == 0, "MTU and explicit retry count");
        check(safe.optInt("newState") == 2 && safe.optInt("previous") == 11, "connection and previous bond state");
        check(safe.has("accepted") && !safe.optBoolean("accepted"), "negative acceptance is not converted to success");
        for (String key : List.of("token", "accountId", "vin", "address", "name", "payload", "digest", "service", "detail", "frames"))
            check(!safe.has(key), "sensitive/unknown/nested field omitted: " + key);
        check(!safe.toString().contains("synthetic-sensitive"), "no raw identity/body/digest in projected output");
        JSONObject hostile = BleLogMetadata.project(new JSONObject().put("operation", "synthetic-sensitive-token")
            .put("reason", "02:00:00:00:00:01").put("phase", "SYNTHETIC_VEHICLE")
            .put("status", "133").put("durationMs", 1.5).put("count", Long.MAX_VALUE).put("ok", "true"));
        check("unknown".equals(hostile.optString("operation")) && "unknown".equals(hostile.optString("reason")), "text values are fixed enums");
        check(!hostile.has("status") && !hostile.has("durationMs") && !hostile.has("count") && !hostile.has("ok"), "wrong types and oversized numeric values fail closed");
        check("warn".equals(BleLogMetadata.level("ble_callback", safe)), "nonzero GATT status has warning severity");
        check("warn".equals(BleLogMetadata.level("ble_bond", new JSONObject().put("phase", "rejected"))), "pair rejection has warning severity");
        check("warn".equals(BleLogMetadata.level("auth_result", new JSONObject().put("accepted", false).put("result", 1))), "explicit auth rejection remains a failure");
        check("info".equals(BleLogMetadata.level("ble_write", new JSONObject().put("status", 0))), "write receipt never labels vehicle success");
        check(BleLogMetadata.communicationEvent("protocol_response") && BleLogMetadata.communicationEvent("ble_bond"), "handshake and system pairing exported");
        check(BleLogMetadata.communicationEvent("ble_failure") && BleLogMetadata.communicationEvent("ble_cancel"), "terminal failure/cancellation cannot be lost from export");
        check(!BleLogMetadata.communicationEvent("telemetry") && !BleLogMetadata.communicationEvent("synthetic-sensitive-token"), "event names fail closed");
    }

    private static void journalMirror() throws Exception {
        Class<?> storeType = Class.forName(InductiveKeyJournal.class.getName() + "$Store");
        Constructor<?> storeCtor = storeType.getDeclaredConstructor(Context.class); storeCtor.setAccessible(true);
        Object store = storeCtor.newInstance(new Context()); // no writer thread or I/O is started
        Constructor<InductiveKeyJournal> journalCtor = InductiveKeyJournal.class.getDeclaredConstructor(storeType, NativeStore.Session.class);
        journalCtor.setAccessible(true);
        InductiveKeyJournal journal = journalCtor.newInstance(store, new NativeStore.Session());
        Class<?> entryType = Class.forName(InductiveKeyJournal.class.getName() + "$Entry");
        Constructor<?> entryCtor = entryType.getDeclaredConstructor(InductiveKeyJournal.class, String.class, String.class, long.class, long.class);
        entryCtor.setAccessible(true);
        Method mirror = InductiveKeyJournal.class.getDeclaredMethod("mirror", entryType); mirror.setAccessible(true);
        int start = AppLog.rows.size();
        JSONObject data = new JSONObject().put("operation", "writeDescriptor").put("phase", "accepted")
            .put("status", 0).put("bytes", 2).put("token", "synthetic-sensitive-token");
        mirror.invoke(journal, entryCtor.newInstance(journal, "ble_operation", new JSONObject().put("detail", data).toString(), 1L, 100L));
        data.put("phase", "completed").put("durationMs", 18);
        mirror.invoke(journal, entryCtor.newInstance(journal, "ble_operation", new JSONObject().put("detail", data).toString(), 2L, 101L));
        check(AppLog.rows.size() == start + 2, "CCCD API acceptance and async completion are both retained without throttle loss");
        JSONObject event = AppLog.rows.get(start + 1), detail = event.getJSONObject("detail");
        check(event.optString("run").matches("[0-9a-f-]{36}") && event.optString("source").equals("inductive-key"), "random diagnostic correlation and application source");
        check(!event.has("accountId") && !detail.has("vehicle") && !detail.has("token"), "mirror carries no account, stable vehicle alias or credentials");
        check(detail.optLong("seq") == 2 && detail.optLong("durationMs") == 18 && detail.has("retryCount"), "journal mirror preserves safe diagnosis facts");
        data.put("operation", "notification").put("phase", "frame").put("ctrl", 0xf3);
        mirror.invoke(journal, entryCtor.newInstance(journal, "ble_notify", new JSONObject().put("detail", data).toString(), 3L, 102L));
        check(AppLog.rows.size() == start + 2, "successful periodic telemetry cannot crowd handshake export");
        data.put("ctrl", 0x93).put("status", 133);
        mirror.invoke(journal, entryCtor.newInstance(journal, "ble_notify", new JSONObject().put("detail", data).toString(), 4L, 103L));
        check(AppLog.rows.size() == start + 3 && AppLog.rows.get(start + 2).optString("level").equals("warn"), "auth response metadata and failure severity retained");
    }

    private static void gaugeLifecycleMirror() throws Exception {
        Class<?> storeType = Class.forName(InductiveKeyJournal.class.getName() + "$Store");
        Constructor<?> storeCtor = storeType.getDeclaredConstructor(android.content.Context.class); storeCtor.setAccessible(true);
        Constructor<?> journalCtor = InductiveKeyJournal.class.getDeclaredConstructor(storeType, NativeStore.Session.class); journalCtor.setAccessible(true);
        InductiveKeyJournal journal = (InductiveKeyJournal) journalCtor.newInstance(storeCtor.newInstance(new Context()), new NativeStore.Session());
        Class<?> entryType = Class.forName(InductiveKeyJournal.class.getName() + "$Entry");
        Constructor<?> entryCtor = entryType.getDeclaredConstructor(InductiveKeyJournal.class, String.class, String.class, long.class, long.class);
        entryCtor.setAccessible(true);
        Method mirror = InductiveKeyJournal.class.getDeclaredMethod("mirror", entryType); mirror.setAccessible(true);
        check(BleLogMetadata.communicationEvent("gauge_session"), "gauge lifecycle enters the safe export boundary");
        for(String cause:List.of("background","page_disposed","identity_changed","manual_disconnect","environment_changed","terminal_state")) {
            JSONObject raw = new JSONObject().put("stage","close").put("reason",cause).put("retryCount",3)
                .put("token","synthetic-sensitive-token").put("vin","SYNTHETIC_VEHICLE");
            mirror.invoke(journal, entryCtor.newInstance(journal,"gauge_session",new JSONObject().put("detail",raw).toString(),10L,200L));
            JSONObject detail = AppLog.rows.get(AppLog.rows.size()-1).optJSONObject("detail");
            check(detail.optString("reason").equals(cause) && detail.optInt("retryCount")==3,
                "safe close cause and actual retry count survive mirroring: " + cause);
            check(!detail.has("token") && !detail.has("vin"), "gauge lifecycle never exports synthetic identifiers");
        }
        JSONObject safe=BleLogMetadata.project(new JSONObject().put("reason","synthetic-sensitive-cause").put("retryCount",2));
        check(safe.optString("reason").equals("unknown"), "unknown lifecycle cause remains redacted");
    }

    private static void controller() {
        AppLog.rows.clear();
        CouiControllerContract.main(new String[0]);
        check(!AppLog.rows.isEmpty(), "production controller emitted metadata");
        boolean connection = false, discovery = false, writeAccepted = false, writeCompleted = false;
        for (JSONObject event : AppLog.rows) {
            JSONObject detail = event.optJSONObject("detail");
            check(detail != null && detail.has("seq") && detail.has("retryCount"), "controller diagnostic sequence and retry metadata");
            String output = event.toString();
            check(!output.contains("synthetic-account") && !output.contains("synthetic-token")
                && !output.contains("02:00:") && !output.contains("6AA500") && !output.contains("B354")
                && !output.contains("preferredAddress"), "controller log has no account, address, command or endpoint");
            check(event.optString("run").matches("[0-9a-f-]{36}"), "controller correlation is random per session");
            String operation = detail.optString("operation"), phase = detail.optString("phase");
            connection |= operation.equals("connection") && detail.has("newState") && detail.has("status");
            discovery |= operation.equals("discoverServices") && phase.equals("completed");
            writeAccepted |= operation.equals("writeCharacteristic") && phase.equals("accepted");
            writeCompleted |= operation.equals("writeCharacteristic") && phase.equals("completed") && detail.has("durationMs");
        }
        check(connection && discovery && writeAccepted && writeCompleted, "all real controller transport stages observed");
    }
    public static void main(String[] args) throws Exception {
        privacy(); journalMirror(); gaugeLifecycleMirror(); controller();
        System.out.println("COUI BLE log privacy/mirror contracts PASS (" + checks + " assertions; synthetic only)");
    }
}
