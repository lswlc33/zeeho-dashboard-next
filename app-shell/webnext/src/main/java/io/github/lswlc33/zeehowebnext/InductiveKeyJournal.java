package io.github.lswlc33.zeehowebnext;

import android.app.Application;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * 真实感应客户端的独立元数据账本，不复用连接测试室的白名单，也不保存认证物料。
 * event 只做有界内存快照；进程内唯一日志线程负责私有 JSONL。seq 是 run 内入站序号，
 * 不是落盘回执；队列丢弃会留下序号空洞，并由独立 writer run 的 summary 解释。
 * SAF 快照在日志线程冻结，外部 provider 的 open/write/close 绝不在该线程执行。
 */
final class InductiveKeyJournal {
    static final String SCHEMA = "zeeho.inductive.key.v1";
    private static final int RECENT = 80, MAX_QUEUE = 256, FILES = 4;
    private static final int FILE_BYTES = 1024 * 1024, FILE_EVENTS = 2048;
    private static final int ROW_BYTES = 32 * 1024, EXPORT_BYTES = 8 * 1024 * 1024;
    private static final long RETENTION_MS = 7 * 24 * 60 * 60_000L;
    private static final long EXPORT_TIMEOUT_MS = 15_000L;
    private static final long EXPORT_RESULT_MS = 15 * 60_000L;
    private static final Object RESULTS_LOCK = new Object();
    private static final ExportStatus[] RESULTS = new ExportStatus[8];
    private static int resultNext;
    private static final String HIDDEN = "[redacted]";
    private static final Object INIT = new Object();
    private static volatile Store store;
    private static final AtomicReference<ExportJob> EXPORT = new AtomicReference<>();
    // 单活还必须覆盖超时后的清理：provider 不肯退出时拒绝后续导出，不能无限增生线程。
    private static final ThreadPoolExecutor SAF_IO = executor("inductive-key-export");
    private static final ThreadPoolExecutor CANCEL_IO = executor("inductive-key-cancel");
    private static final ScheduledThreadPoolExecutor TIMER = timer();
    private static final Pattern LABEL = Pattern.compile("[A-Za-z_][A-Za-z0-9_.:-]{0,79}");
    private static final Pattern RUN = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern VEHICLE = Pattern.compile("vehicle-[0-9a-f]{12}");
    private static final Pattern MAC = Pattern.compile("(?i)(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}|\\b[0-9a-f]{12}\\b");
    private static final Pattern BEARER = Pattern.compile("(?i)\\b(?:Bearer|Basic)\\s+[^\\s,;\"'<>\\[\\]]+");
    private static final Pattern VIN = Pattern.compile("(?i)\\b[A-HJ-NPR-Z0-9]{17}\\b");
    private static final Pattern OPAQUE = Pattern.compile("(?:[A-Fa-f0-9]{16,}|[A-Za-z0-9_+/=-]{24,})");
    private static final Pattern SECRET = Pattern.compile("token|password|passwd|secret|credential|authorization|"
        + "authcode|cookie|sessionid|key|encrypt|nonce|mac|address|deviceid|uniqueidentify|vin|serial|"
        + "challenge|ciphertext|reply|ltk|signature|private|seed|qrcode|imei|imsi");
    private static final Pattern SECRET_PAIRS = Pattern.compile("(?i)(?:[\"']?[a-z0-9_.-]*(?:token|password|"
        + "secret|key|iv|encryptvalue|nonce|mac|address|deviceid|uniqueidentify|vin|serial|challenge|"
        + "ciphertext|reply|ltk|authorization|authcode|cookie)[a-z0-9_.-]*[\"']?\\s*[:=]\\s*)"
        + "(?:\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^\\s,;&<>]+)");
    private static final Set<String> TEXT_FIELDS = set("event", "phase", "reason", "ctrl", "status", "state", "code",
        "error", "operation", "source", "stage", "type", "kind", "transport", "outcome", "mode", "unit", "digestkind",
        "lasterror", "checksum", "endpoint");
    private static final Set<String> OPERATIONS = set("getBondState", "connectGatt", "pair", "createBond",
        "readRemoteRssi", "connection", "requestMtu", "writeDescriptor", "discoverServices",
        "setCharacteristicNotification", "writeCharacteristic", "send", "notification", "registerReceiver",
        "bondStateChanged", "state", "close", "unregisterReceiver", "unsubscribe", "disconnect", "queue",
        "ready", "frame", "initialize", "broadcast", "failed", "complete", "refresh", "switch", "connect", "save",
        "serviceChanged");
    private static final Set<String> CAPABILITY_FIELDS = set("socpercent", "currenta", "powerw", "sohpercent",
        "remainingkm", "speedkph");
    private static final Set<String> CAPABILITY_REASONS = set("unit_unverified", "field_unverified",
        // 奇数 socRaw 表示 .5% 的假设未经证实，日志里要保留这个固定原因串。
        "half_step_unverified");
    private static final Pattern FIXED_TEXT = Pattern.compile("[A-Za-z_][A-Za-z0-9_.:-]{0,127}|[0-9]{1,10}");
    private static final Pattern SHA256_DIGEST = Pattern.compile("(?i)sha256:(?:[0-9a-f]{12}|[0-9a-f]{64})");
    private static final Pattern HEX_DIGEST = Pattern.compile("(?i)(?:[0-9a-f]{1,12}|[0-9a-f]{64})");
    private static final Set<String> MIRROR = set("journal_begin", "enable", "disable", "enable_requested",
        "enable_succeeded", "enable_failed", "disable_requested", "disable_succeeded", "disable_failed",
        "switch_request", "switch_success", "switch_failure", "pair_start", "pair_success", "pair_failure",
        "pair_requested", "pair_succeeded", "pair_failed", "auth_start", "auth_success", "auth_failure",
        "authentication_started", "authentication_succeeded", "authentication_failed", "protocol_phase",
        "protocol_stage", "connect", "connected", "disconnect", "cancel", "forget", "export_success", "export_failure",
        // 与真实 Manager 的低频生命周期/认证阶段对齐；telemetry 每帧仍只进独立账本。
        "session_start", "session_end", "refresh_start", "refresh_result", "switch_requested", "switch_result",
        "connect_start", "auth_result", "bind_ack", "system_bond", "broadcast_ack", "cloud_registered",
        "pair_query_result", "query_start", "query_unconfirmed", "telemetry_started", "telemetry_stopped", "operation_cancelled", "operation_failed",
        "dash_started", "dash_stopped", "dash_stop_unconfirmed", "dash_unconfirmed");

    private final Store owner;
    private final String id = UUID.randomUUID().toString();
    private final String vehicle;
    private final Ring ring = new Ring();
    private final AtomicLong sequence = new AtomicLong(), dropped = new AtomicLong();
    // 仅日志线程访问；应用日志采用无账号归属范围，只使用随机本轮诊断 ID。
    private AppLog.Scope scope;
    private boolean scopeCaptured;
    private long lastMirror;
    private String lastMirrorName = "";

    private InductiveKeyJournal(Store owner, NativeStore.Session session) {
        this.owner = owner;
        String alias = "none";
        try {
            if (session != null && session.vin != null && session.vin.length() <= 512) {
                String hashed = NativeStore.journalVehicle(session.vin);
                if (VEHICLE.matcher(hashed).matches()) alias = hashed;
            }
        } catch (Throwable ignored) { alias = "unknown"; }
        vehicle = alias;
    }

    /** 不读 prefs/目录、不等待磁盘或身份锁；日志线程自己初始化。 */
    static InductiveKeyJournal begin(Context c, NativeStore.Session session) {
        InductiveKeyJournal journal = new InductiveKeyJournal(get(c), session);
        if (journal.owner != null) journal.owner.latest = journal;
        journal.event("journal_begin", null);
        return journal;
    }

    String runId() { return id; }

    /** 在入队前脱敏并冻结，避免调用方复用 JSONObject 后把原始响应带进后台。 */
    void event(String event, JSONObject details) {
        try {
            long at = System.currentTimeMillis(), elapsed = SystemClock.elapsedRealtime();
            Budget budget = new Budget();
            JSONObject clean;
            try { clean = details == null ? new JSONObject() : object(details, 0, budget); }
            catch (Throwable ignored) {
                if (owner != null) { owner.sanitizeFailures.incrementAndGet(); owner.changed.incrementAndGet(); }
                clean = new JSONObject().put("reason", "sanitize_failed");
            }
            if (budget.truncated && owner != null) {
                owner.sanitizeTruncations.incrementAndGet(); owner.changed.incrementAndGet();
            }
            String name = label(event, "event"), row;
            long seq = sequence.incrementAndGet();
            row = row(id, vehicle, seq, at, elapsed, name, clean, "client");
            if (row.getBytes(StandardCharsets.UTF_8).length > ROW_BYTES) {
                clean = new JSONObject().put("reason", "event_size_limit");
                row = row(id, vehicle, seq, at, elapsed, name, clean, "client");
                if (owner != null) { owner.sanitizeTruncations.incrementAndGet(); owner.changed.incrementAndGet(); }
            }
            // 环与磁盘是两条回执：队列满时也保留 UI 最近事件，锁内只交换不可变字符串。
            ring.add(row);
            if (owner == null || !owner.offer(new Entry(this, name, row, seq, elapsed))) {
                dropped.incrementAndGet();
                if (owner != null) {
                    owner.queueDropped.incrementAndGet(); owner.lastQueueDropAt = at;
                    owner.lastQueueDropSeq = seq; owner.lastQueueDropRun = id; owner.changed.incrementAndGet();
                }
            }
        } catch (Throwable ignored) {
            dropped.incrementAndGet();
            if (owner != null) { owner.sanitizeFailures.incrementAndGet(); owner.changed.incrementAndGet(); }
        }
    }

    /** JSON 解析在锁外；返回对象与写端完全不共享。 */
    JSONArray recent() { return ring.copy(); }

    private void mirror(Entry entry) {
        try {
            boolean result = entry.name.endsWith("failed") || entry.name.endsWith("failure")
                || entry.name.endsWith("success") || entry.name.endsWith("succeeded") || entry.name.endsWith("_result");
            boolean communication = BleLogMetadata.communicationEvent(entry.name);
            if (!MIRROR.contains(entry.name) && !communication) return;
            JSONObject detail = BleLogMetadata.project(new JSONObject(entry.json).optJSONObject("detail"));
            int ctrl = detail.optInt("ctrl", -1);
            // 高频遥测与成功 RSSI 只进原有有界账本，保留握手/配对回执的导出空间。
            if (communication && (ctrl == 0xf3 || ctrl == 0xfd || ctrl == 124 || ctrl == 0xfc)
                    && !"warn".equals(BleLogMetadata.level(entry.name, detail))) return;
            if ("readRemoteRssi".equals(detail.optString("operation"))
                    && !"warn".equals(BleLogMetadata.level(entry.name, detail))) return;
            if (!communication && !result && entry.name.equals(lastMirrorName)
                    && lastMirror != 0 && entry.elapsed - lastMirror < 1000) return;
            lastMirror = entry.elapsed; lastMirrorName = entry.name;
            if (!scopeCaptured) {
                scopeCaptured = true;
                scope = AppLog.application(owner.app, "inductive-key").withRun(id);
            }
            detail.put("seq", entry.seq);
            // 不自动重发写入；重连由 generation/operationId 另行关联。
            if (!detail.has("retryCount")) detail.put("retryCount", 0);
            NativeStore.journal(scope, communication ? "background" : "action", "Inductive key", entry.name,
                BleLogMetadata.level(entry.name, detail), detail.toString());
        } catch (Throwable ignored) { }
    }

    private static Store get(Context c) {
        if (store != null) return store;
        try {
            Context app = c == null ? null : c.getApplicationContext();
            if (app == null && c instanceof Application) app = c;
            if (app == null) return null; // 不拿 Activity 兜底，避免常驻线程泄漏界面。
            synchronized (INIT) {
                if (store == null) {
                    Store created = new Store(app);
                    Thread worker = new Thread(created::loop, "inductive-key-journal");
                    worker.setDaemon(true);
                    worker.start();
                    store = created;
                }
                return store;
            }
        } catch (Throwable ignored) { return null; }
    }

    private static final class Entry {
        final InductiveKeyJournal journal;
        final String name, json;
        final long seq, elapsed;
        Entry(InductiveKeyJournal journal, String name, String json, long seq, long elapsed) {
            this.journal = journal; this.name = name; this.json = json; this.seq = seq; this.elapsed = elapsed;
        }
    }

    private static final class Ring {
        final String[] rows = new String[RECENT];
        int next, count;
        synchronized void add(String json) {
            rows[next] = json; next = (next + 1) % RECENT; count = Math.min(RECENT, count + 1);
        }
        JSONArray copy() {
            String[] snapshot;
            synchronized (this) {
                snapshot = new String[count];
                for (int i = 0; i < count; i++) snapshot[i] = rows[(next - count + i + RECENT) % RECENT];
            }
            JSONArray result = new JSONArray();
            for (String json : snapshot) {
                try { result.put(new JSONObject(json)); } catch (Throwable ignored) { }
            }
            return result;
        }
    }

    private static String row(String run, String vehicle, long seq, long at, long elapsed,
                              String event, JSONObject detail, String source) throws Exception {
        return new JSONObject().put("runid", run).put("at", at).put("elapsed", elapsed).put("seq", seq)
            .put("event", event).put("detail", detail).put("source", source).put("vehicle", vehicle)
            .put("protocolVerified", false).put("automaticUnlockVerified", false).toString();
    }

    private static final class Budget {
        int nodes = 256, chars = 4096;
        boolean truncated;
        boolean take() { if (nodes-- > 0) return true; truncated = true; return false; }
        String clip(String value, int limit) {
            int size = Math.min(value.length(), Math.min(limit, Math.max(0, chars)));
            if (size < value.length()) truncated = true;
            chars -= size;
            return value.substring(0, size);
        }
    }

    private static Set<String> set(String... values) {
        // 不依赖 Set.of（旧 Android 没有该 API，本工程未开启 core-library desugaring）。
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }

    private static String normalized(String key) {
        return key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static boolean secret(String key) {
        return "iv".equals(key) || key.endsWith("iv") || "uid".equals(key) || "uuid".equals(key)
            || "sign".equals(key) || "auth".equals(key) || SECRET.matcher(key).find();
    }

    private static boolean payload(String key) {
        return key.contains("payload") || key.contains("raw") || key.contains("packet") || key.contains("frame")
            || key.contains("lengthdelimited") || key.contains("unknown") || key.contains("devicejson")
            || key.equals("json") || key.equals("body") || key.equals("response") || key.equals("request")
            || key.equals("data") || key.equals("bytes") || key.equals("hex") || key.equals("base64")
            || key.equals("blob");
    }

    /** 只认 SOC 的精确数值槽；不能因别的字段名字带 raw 就把 JSON/认证字节当遥测放行。 */
    private static boolean socRawNumber(Object value) {
        if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                || value instanceof Float || value instanceof Double)) return false;
        double number = ((Number) value).doubleValue();
        return Double.isFinite(number) && number >= 0 && number <= 0xffffffffL && number == Math.rint(number);
    }

    /** 功率只放行两个精确槽位的有界整数，不放行近似键名、字符串或未知 raw 载荷。 */
    private static boolean powerRawNumber(String key, Object value) {
        if (!"powerRaw".equals(key) && !"powerDeltaRaw".equals(key)) return false;
        if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                || value instanceof Float || value instanceof Double)) return false;
        double number = ((Number) value).doubleValue();
        double min = "powerRaw".equals(key) ? 0 : -1500;
        double max = "powerRaw".equals(key) ? 100000 : 98500;
        return Double.isFinite(number) && number >= min && number <= max && number == Math.rint(number);
    }

    /** 敏感字段只能例外保存真正的计数/存在性/短摘要，不能借 keyBytes 名字夹带字符串密钥。 */
    private static boolean metadata(String key, Object value) {
        if ("socraw".equals(key) && socRawNumber(value)) return true;
        boolean size = key.endsWith("length") || key.endsWith("bytes") || key.endsWith("count") || key.equals("length")
            || key.equals("bytes");
        if (size && (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte)) {
            long n = ((Number) value).longValue(); return n >= 0 && n <= Integer.MAX_VALUE;
        }
        if ((key.endsWith("present") || key.endsWith("available")) && value instanceof Boolean) return true;
        if (secret(key) || !(value instanceof String)) return false;
        String text = (String) value;
        if ("digest".equals(key) && text.length() <= 71
                && (SHA256_DIGEST.matcher(text).matches() || HEX_DIGEST.matcher(text).matches())) return true;
        return (key.endsWith("digest") || key.endsWith("checksum")) && text.length() <= 12
            && text.matches("[0-9a-fA-F]{1,12}");
    }

    private static String metadataText(String key, String value, Budget budget) {
        // 上游已经算过 SHA-256：保留其短前缀，不再对摘要字符串求 hash；二次导出清洗保持幂等。
        if ("digest".equals(key)) {
            if (value.regionMatches(true, 0, "sha256:", 0, 7)) {
                return budget.clip("sha256:" + value.substring(7, Math.min(19, value.length())).toLowerCase(Locale.ROOT), 19);
            }
            return budget.clip(value.substring(0, Math.min(12, value.length())).toLowerCase(Locale.ROOT), 12);
        }
        return budget.clip(value, 12);
    }

    private static JSONObject object(JSONObject input, int depth, Budget budget) throws Exception {
        return object(input, depth, budget, false);
    }

    private static JSONObject object(JSONObject input, int depth, Budget budget, boolean capabilities) throws Exception {
        JSONObject out = new JSONObject();
        if (depth >= 4) { budget.truncated = true; return out.put("truncated", true); }
        Iterator<String> keys = input.keys();
        int count = 0;
        while (count++ < 64 && budget.nodes > 0 && keys.hasNext()) {
            String original = keys.next();
            if (!budget.take()) break;
            String key = label(budget.clip(original == null ? "" : original, 64), "field");
            String norm = normalized(original == null ? "" : original.substring(0, Math.min(128, original.length())));
            Object value = input.opt(original);
            if ("protocolverified".equals(norm) || "automaticunlockverified".equals(norm)) value = false;
            else if ("auth".equals(original) && value instanceof Boolean) { /* 仅精确布尔状态，不放行字符串认证物料。 */ }
            else if (powerRawNumber(original, value)) { /* 保留已验证数值槽位，不放宽通用raw规则。 */ }
            else if (metadata(norm, value)) {
                if (value instanceof String) value = metadataText(norm, (String) value, budget);
            }
            else if (secret(norm)) value = HIDDEN;
            else if (payload(norm)) value = summary(value);
            else if ("unsupported".equals(original) && value instanceof JSONObject)
                value = object((JSONObject) value, depth + 1, budget, true);
            else if (capabilities && CAPABILITY_FIELDS.contains(norm) && value instanceof String
                    && CAPABILITY_REASONS.contains(value)) value = budget.clip((String) value, 32);
            else value = value(value, depth + 1, budget, norm);
            out.put(key, value);
        }
        if (keys.hasNext()) {
            budget.truncated = true;
            if (out.length() < 64) out.put("truncated", true);
        }
        return out;
    }

    private static Object value(Object value, int depth, Budget budget, String key) throws Exception {
        if (value == null || value == JSONObject.NULL) return JSONObject.NULL;
        if (value instanceof Boolean || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) return value;
        if (value instanceof Double || value instanceof Float) {
            return Double.isFinite(((Number) value).doubleValue()) ? value : JSONObject.NULL;
        }
        if (value instanceof byte[]) return summary(value);
        if (value instanceof JSONObject) return object((JSONObject) value, depth, budget);
        if (value instanceof JSONArray) {
            JSONArray input = (JSONArray) value, out = new JSONArray();
            if (depth >= 4) { budget.truncated = true; return out; }
            int length = Math.min(64, input.length());
            // 不认识的纯字节数组只能留长度/摘要，防止把认证字节改名后作为数字数组落盘。
            if (byteArray(input)) return summary(input);
            for (int i = 0; i < length && budget.take(); i++) out.put(value(input.opt(i), depth + 1, budget, key));
            if (out.length() < input.length()) budget.truncated = true;
            return out;
        }
        if (!(value instanceof String)) return HIDDEN; // 不调用任意对象的 toString（也可能携带整个响应）。
        if ("operation".equals(key)) return OPERATIONS.contains(value) ? budget.clip((String) value, 64) : summary(value);
        String text = budget.clip((String) value, 512);
        String trim = text.trim();
        if (trim.startsWith("{") || trim.startsWith("[") || trim.startsWith("<") || trim.contains("://")) return summary(value);
        text = text.replaceAll("[\\p{Cntrl}\\u2028\\u2029]", " ");
        text = BEARER.matcher(text).replaceAll(HIDDEN);
        text = SECRET_PAIRS.matcher(text).replaceAll(HIDDEN);
        text = MAC.matcher(text).replaceAll(HIDDEN);
        text = VIN.matcher(text).replaceAll(HIDDEN);
        if (HIDDEN.equals(text)) return text;
        // 任意 message/error 正文也可能回显短凭据；仅放行固定协议槽位的短枚举，其余只留结构摘要。
        if (!TEXT_FIELDS.contains(key) || !FIXED_TEXT.matcher(text).matches()
                || text.indexOf('_') < 0 && OPAQUE.matcher(text).matches()) return summary(value);
        return text;
    }

    private static boolean byteArray(JSONArray array) {
        if (array.length() == 0) return false;
        int count = Math.min(64, array.length());
        for (int i = 0; i < count; i++) {
            Object v = array.opt(i);
            if (!(v instanceof Integer || v instanceof Long || v instanceof Byte || v instanceof Short)) return false;
            long n = ((Number) v).longValue(); if (n < 0 || n > 255) return false;
        }
        return true;
    }

    /** 未知 length-delimited 内容仅留长度与前缀 SHA-256 的 6 字节；不是全内容校验和。 */
    private static JSONObject summary(Object value) throws Exception {
        JSONObject out = new JSONObject();
        byte[] prefix = null;
        if (value instanceof byte[]) {
            byte[] bytes = (byte[]) value;
            prefix = java.util.Arrays.copyOf(bytes, Math.min(4096, bytes.length));
            out.put("length", bytes.length).put("unit", "bytes");
        } else if (value instanceof String) {
            String text = (String) value;
            prefix = text.substring(0, Math.min(512, text.length())).getBytes(StandardCharsets.UTF_8);
            out.put("length", text.length()).put("unit", "utf16");
        } else if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            out.put("length", array.length()).put("unit", "elements");
            if (byteArray(array)) {
                prefix = new byte[Math.min(64, array.length())];
                for (int i = 0; i < prefix.length; i++) prefix[i] = (byte) ((Number) array.opt(i)).intValue();
            }
        } else if (value instanceof JSONObject) out.put("length", ((JSONObject) value).length()).put("unit", "keys");
        else out.put("redacted", true);
        if (prefix != null) {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(prefix);
            StringBuilder hex = new StringBuilder(12);
            for (int i = 0; i < 6; i++) hex.append(String.format(Locale.ROOT, "%02x", digest[i] & 255));
            out.put("digest", hex.toString()).put("digestBytes", prefix.length).put("digestKind", "sha256_prefix");
        }
        return out;
    }

    private static String label(String input, String fallback) {
        if (input == null || input.length() > 80 || !LABEL.matcher(input).matches()
                || MAC.matcher(input).find() || VIN.matcher(input).find()
                || input.indexOf('_') < 0 && OPAQUE.matcher(input).matches()) return fallback;
        return input;
    }

    private static final class Store {
        final Context app;
        final ArrayBlockingQueue<Object> queue = new ArrayBlockingQueue<>(MAX_QUEUE);
        final Ring controls = new Ring();
        final String writerRun = UUID.randomUUID().toString();
        final AtomicLong queueDropped = new AtomicLong(), diskDropped = new AtomicLong(), ioErrors = new AtomicLong();
        final AtomicLong sanitizeFailures = new AtomicLong(), sanitizeTruncations = new AtomicLong();
        final AtomicLong changed = new AtomicLong(1), exportsOk = new AtomicLong(), exportsFailed = new AtomicLong();
        volatile InductiveKeyJournal latest;
        volatile String lastError = "none";
        volatile long errorAt;
        File dir;
        OutputStream output;
        boolean ready;
        long retryAt, pruneAt, summaryAt, flushedAt, reported, writerSeq, rotations, pruned, repairedBytes;
        long uncertainEvents, written, invalidRows;
        volatile long lastQueueDropAt, lastQueueDropSeq;
        volatile String lastQueueDropRun = "";
        final long[] sizes = new long[FILES], firstAt = new long[FILES];
        final int[] counts = new int[FILES];
        int unflushed;

        Store(Context app) { this.app = app; }
        boolean offer(Object work) { return queue.offer(work); }

        void loop() {
            while (true) {
                try {
                    Object work = queue.poll(500, TimeUnit.MILLISECONDS);
                    if (work instanceof ExportJob) {
                        ExportJob job = (ExportJob) work;
                        try {
                            if (!job.expired()) {
                                byte[] bytes = freeze(job);
                                job.expectedBytes = bytes.length;
                                if (!job.expired()) {
                                    job.retain();
                                    try { SAF_IO.execute(() -> job.write(bytes)); }
                                    catch (Throwable ignored) { job.release(); job.finish(false, "rejected", "worker_rejected"); }
                                }
                            }
                        } catch (Throwable ignored) { fail("export_freeze"); job.finish(false, "freeze", "freeze_failed"); }
                        finally { job.release(); }
                    } else if (work instanceof String) {
                        if (!append((String) work)) { diskDropped.incrementAndGet(); changed.incrementAndGet(); }
                    } else if (work instanceof Entry) {
                        Entry entry = (Entry) work;
                        if (!append(entry.json)) {
                            diskDropped.incrementAndGet(); entry.journal.dropped.incrementAndGet(); changed.incrementAndGet();
                        }
                        entry.journal.mirror(entry);
                    }
                    if (ready && output != null && unflushed > 0 && SystemClock.elapsedRealtime() - flushedAt >= 500) flush();
                    if (ready && SystemClock.elapsedRealtime() >= pruneAt) prune();
                    summaryIfNeeded();
                } catch (InterruptedException ignored) { /* 无公开关闭接口；业务不依赖线程中断。 */ }
                catch (Throwable ignored) { fail("writer_loop"); }
            }
        }

        void fail(String reason) {
            ioErrors.incrementAndGet(); changed.incrementAndGet();
            lastError = reason; errorAt = System.currentTimeMillis();
            uncertainEvents += unflushed; unflushed = 0;
            ready = false; retryAt = SystemClock.elapsedRealtime() + 5000;
            OutputStream previous = output; output = null;
            if (previous != null) try { previous.close(); } catch (Throwable ignored) { }
        }

        File slot(int index) throws Exception {
            File file = new File(dir, "journal-" + index + ".jsonl");
            if (Files.isSymbolicLink(file.toPath()) || (file.exists() && !file.isFile())
                    || !file.getCanonicalFile().getParentFile().equals(dir.getCanonicalFile())) throw new IOException("unsafe_slot");
            return file;
        }

        boolean initialize() {
            if (ready) return true;
            if (SystemClock.elapsedRealtime() < retryAt) return false;
            try {
                File base = app.getFilesDir();
                dir = new File(base, "inductive-key");
                if (Files.isSymbolicLink(dir.toPath()) || !dir.getCanonicalFile().getParentFile().equals(base.getCanonicalFile())
                        || (!dir.isDirectory() && !dir.mkdirs())) throw new IOException("private_directory");
                for (int i = 0; i < FILES; i++) inspect(i);
                ready = true;
                prune();
                return true;
            } catch (Throwable ignored) { fail("initialize"); return false; }
        }

        void inspect(int index) throws Exception {
            File file = slot(index);
            sizes[index] = firstAt[index] = 0; counts[index] = 0;
            if (!file.exists()) return;
            if (file.length() > FILE_BYTES) { remove(index); return; }
            byte[] data = read(file);
            int start = 0, end = 0, count = 0;
            long oldest = Long.MAX_VALUE;
            for (int i = 0; i < data.length; i++) if (data[i] == '\n') {
                if (++count > FILE_EVENTS || i - start > ROW_BYTES) { remove(index); return; }
                try {
                    long at = new JSONObject(new String(data, start, i - start, StandardCharsets.UTF_8)).optLong("at", 0);
                    if (at > 0) oldest = Math.min(oldest, at);
                } catch (Throwable ignored) {
                    invalidRows++; lastError = "invalid_row"; errorAt = System.currentTimeMillis(); changed.incrementAndGet();
                }
                start = end = i + 1;
            }
            // 崩溃留下半行时只截掉本类固定文件的尾巴，不让下一条拼接成不可解析的大行。
            if (end < data.length) {
                try (RandomAccessFile repair = new RandomAccessFile(file, "rw")) { repair.setLength(end); }
                repairedBytes += data.length - end; changed.incrementAndGet();
            }
            sizes[index] = end; counts[index] = count;
            firstAt[index] = oldest == Long.MAX_VALUE ? file.lastModified() : oldest;
        }

        void remove(int index) throws Exception {
            File file = slot(index);
            if (file.exists() && !file.delete()) throw new IOException("delete_slot");
            sizes[index] = firstAt[index] = 0; counts[index] = 0;
            pruned++; changed.incrementAndGet();
        }

        void prune() throws Exception {
            long cutoff = System.currentTimeMillis() - RETENTION_MS;
            for (int i = 0; i < FILES; i++) if (firstAt[i] > 0 && firstAt[i] < cutoff) {
                // 混合文件整份删：宁可少留一些近期事件，也不让低频 run 将旧秘密留过七天。
                if (i == 0) closeOutput();
                remove(i);
            }
            pruneAt = SystemClock.elapsedRealtime() + 60_000;
        }

        void flush() throws Exception { output.flush(); unflushed = 0; flushedAt = SystemClock.elapsedRealtime(); }
        void closeOutput() throws Exception {
            if (output != null) {
                OutputStream previous = output;
                previous.flush(); previous.close(); output = null; unflushed = 0;
            }
        }

        void rotate() throws Exception {
            closeOutput();
            File oldest = slot(FILES - 1);
            if (oldest.exists() && !oldest.delete()) throw new IOException("rotate_delete");
            for (int i = FILES - 1; i > 0; i--) {
                File from = slot(i - 1);
                if (from.exists() && !from.renameTo(slot(i))) throw new IOException("rotate_rename");
                sizes[i] = sizes[i - 1]; counts[i] = counts[i - 1]; firstAt[i] = firstAt[i - 1];
            }
            sizes[0] = firstAt[0] = 0; counts[0] = 0;
            rotations++; changed.incrementAndGet();
        }

        boolean append(String json) {
            try {
                if (!initialize()) return false;
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                if (bytes.length > ROW_BYTES) throw new IOException("row_limit");
                long at = new JSONObject(json).optLong("at", System.currentTimeMillis());
                if (at < System.currentTimeMillis() - RETENTION_MS) return false;
                if (counts[0] >= FILE_EVENTS || sizes[0] + bytes.length + 1 > FILE_BYTES) rotate();
                if (output == null) output = new BufferedOutputStream(new FileOutputStream(slot(0), true), 8192);
                output.write(bytes); output.write('\n');
                sizes[0] += bytes.length + 1; counts[0]++; unflushed++; written++;
                firstAt[0] = firstAt[0] == 0 ? at : Math.min(firstAt[0], at);
                if (unflushed >= 16 || SystemClock.elapsedRealtime() - flushedAt >= 500) flush();
                return true;
            } catch (Throwable ignored) { fail("append"); return false; }
        }

        JSONObject stats() throws Exception {
            long bytes = 0, events = 0;
            for (int i = 0; i < FILES; i++) { bytes += sizes[i]; events += counts[i]; }
            return new JSONObject().put("queueDropped", queueDropped.get()).put("diskDropped", diskDropped.get())
                .put("ioErrors", ioErrors.get()).put("sanitizeFailures", sanitizeFailures.get())
                .put("sanitizeTruncations", sanitizeTruncations.get()).put("uncertainBufferedEvents", uncertainEvents)
                .put("rotations", rotations).put("prunedFiles", pruned).put("repairedTailBytes", repairedBytes)
                .put("acceptedWrites", written).put("bufferedEvents", unflushed).put("queued", queue.size())
                .put("fileBytes", bytes).put("fileEvents", events).put("lastError", lastError).put("errorAt", errorAt)
                .put("invalidRows", invalidRows).put("lastQueueDropAt", lastQueueDropAt)
                .put("lastQueueDropSeq", lastQueueDropSeq).put("lastQueueDropRun", lastQueueDropRun)
                .put("exportsOk", exportsOk.get()).put("exportsFailed", exportsFailed.get());
        }

        void summaryIfNeeded() {
            long revision = changed.get(), now = SystemClock.elapsedRealtime();
            if (revision == reported || now < summaryAt) return;
            summaryAt = now + 1000;
            try {
                String json = row(writerRun, "none", ++writerSeq, System.currentTimeMillis(), now,
                    "journal_summary", stats(), "journal");
                controls.add(json);
                if (append(json)) reported = revision;
            } catch (Throwable ignored) { fail("summary"); }
        }

        byte[] freeze(ExportJob job) throws Exception {
            if (!initialize()) throw new IOException("journal_unavailable");
            prune();
            if (output != null) flush();
            JSONArray events = new JSONArray();
            int unreadable = 0;
            long cutoff = System.currentTimeMillis() - RETENTION_MS;
            for (int index = FILES - 1; index >= 0 && !job.expired(); index--) {
                try {
                    File file = slot(index);
                    if (!file.exists()) continue;
                    byte[] data = read(file);
                    int start = 0, lines = 0;
                    for (int i = 0; i < data.length && !job.expired(); i++) if (data[i] == '\n') {
                        if (++lines > FILE_EVENTS) { unreadable++; break; }
                        if (i - start > ROW_BYTES) { unreadable++; start = i + 1; continue; }
                        try {
                            JSONObject raw = new JSONObject(new String(data, start, i - start, StandardCharsets.UTF_8));
                            long at = raw.optLong("at", 0), seq = raw.optLong("seq", 0), elapsed = raw.optLong("elapsed", -1);
                            String run = raw.optString("runid", ""), alias = raw.optString("vehicle", "none");
                            if (!RUN.matcher(run).matches() || at <= 0 || seq <= 0 || elapsed < 0) unreadable++;
                            else if (at >= cutoff) events.put(new JSONObject(row(run, VEHICLE.matcher(alias).matches() ? alias : "none",
                                seq, at, elapsed, label(raw.optString("event"), "event"),
                                object(raw.optJSONObject("detail") == null ? new JSONObject() : raw.optJSONObject("detail"), 0, new Budget()),
                                "journal".equals(raw.optString("source")) ? "journal" : "client")));
                        } catch (Throwable ignored) { unreadable++; }
                        start = i + 1;
                    }
                    if (start < data.length) unreadable++;
                } catch (Throwable ignored) { unreadable++; }
            }
            InductiveKeyJournal active = latest;
            String appVersionName = "unknown";
            Object appVersionCode = "unknown";
            try {
                // 只在日志线程冻结时读取安装包信息，不凭 UI/testBuild 推断用户版本。
                PackageInfo info = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
                if (info.versionName != null) appVersionName = info.versionName;
                appVersionCode = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : (long) info.versionCode;
            } catch (Throwable ignored) { /* 包信息不可用仍允许导出。 */ }
            JSONObject result = new JSONObject().put("schema", SCHEMA).put("exportId", job.id)
                .put("appVersionName", appVersionName).put("appVersionCode", appVersionCode).put("sdk", Build.VERSION.SDK_INT)
                .put("at", System.currentTimeMillis()).put("elapsed", SystemClock.elapsedRealtime())
                .put("timeUnits", "at=unix_ms;elapsed=elapsedRealtime_ms;seq=per_run_ingress")
                .put("warning", "Metadata only; original packet/raw payloads are not stored and cannot be reconstructed."
                    + " Digests are shortened identifiers, not payloads or proof of protocol acceptance.")
                .put("protocolVerified", false).put("automaticUnlockVerified", false)
                .put("limits", new JSONObject().put("retentionDays", 7).put("files", FILES).put("fileBytes", FILE_BYTES)
                    .put("totalBytes", FILES * FILE_BYTES).put("fileEvents", FILE_EVENTS).put("queue", MAX_QUEUE)
                    .put("recent", RECENT).put("depth", 4).put("keys", 64).put("array", 64).put("stringChars", 512)
                    .put("nodes", 256).put("textChars", 4096).put("exportBytes", EXPORT_BYTES))
                .put("writer", stats().put("unreadableRecords", unreadable)).put("events", events)
                .put("recent", active == null ? new JSONArray() : active.recent()).put("journalRecent", controls.copy())
                .put("recentRunid", active == null ? "" : active.id).put("recentRunDropped", active == null ? 0 : active.dropped.get());
            byte[] bytes = result.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > EXPORT_BYTES) throw new IOException("export_limit");
            return bytes;
        }

        byte[] read(File file) throws Exception {
            if (file.length() > FILE_BYTES) throw new IOException("file_limit");
            try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count, total = 0;
                while ((count = in.read(buffer)) != -1) {
                    if (count == 0 || (total += count) > FILE_BYTES) throw new IOException("read_limit");
                    out.write(buffer, 0, count);
                }
                return out.toByteArray();
            }
        }
    }

    private static ThreadPoolExecutor executor(String name) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1), runnable -> {
            Thread thread = new Thread(runnable, name); thread.setDaemon(true); return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    private static ScheduledThreadPoolExecutor timer() {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "inductive-key-export-timeout"); thread.setDaemon(true); return thread;
        });
        // 只在获得单活槽后安排一项期限任务，成功时立即移除；不使用它给遥测排队。
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }

    /** 兼容旧调用方：回调仍在主线程；新页面只保存 jobId，不捕获 Activity。 */
    static void export(Context c, Uri destination, Consumer<Boolean> callback) {
        beginExport(c, destination, callback);
    }

    /** 仅排队、不等待文件或 provider；即使拒绝也返回可查询的一次性任务 ID。 */
    static String beginExport(Context c, Uri destination) { return beginExport(c, destination, null); }

    private static String beginExport(Context c, Uri destination, Consumer<Boolean> callback) {
        Store owner = get(c);
        ExportJob job = new ExportJob(owner, destination, callback);
        if (owner == null) job.finish(false, "rejected", "journal_unavailable");
        else if (!validDestination(destination)) job.finish(false, "rejected", "invalid_uri");
        else if (!EXPORT.compareAndSet(null, job)) job.finish(false, "rejected", "busy");
        else {
            job.record("export_start", job.snapshot());
            try {
                job.timer = TIMER.schedule(job.timeout, EXPORT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (job.done.get()) job.timer.cancel(false);
                if (!owner.offer(job)) { job.finish(false, "rejected", "queue_full"); job.release(); }
            } catch (Throwable ignored) {
                job.finish(false, "rejected", "worker_rejected"); job.release();
            }
        }
        return job.id;
    }

    /** 不含 URI、异常原文或 Context；writtenBytes 只统计已正常返回的 write，不代表失败目标的精确长度。 */
    static final class ExportStatus {
        final String jobId, phase, reason;
        final boolean done, ok;
        final long expectedBytes, writtenBytes, durationMs, finishedAt;
        ExportStatus(String id, boolean done, boolean ok, String phase, String reason,
                     long expected, long written, long duration, long finishedAt) {
            jobId = id; this.done = done; this.ok = ok; this.phase = phase; this.reason = reason;
            expectedBytes = expected; writtenBytes = written; durationMs = duration; this.finishedAt = finishedAt;
        }
    }

    /** 只访问进程内固定容量结果与单活任务；丢失/过期返回 null，绝不重开原 URI。 */
    static ExportStatus exportStatus(String jobId) {
        if (jobId == null) return null;
        long now = SystemClock.elapsedRealtime();
        synchronized (RESULTS_LOCK) {
            for (int i = 0; i < RESULTS.length; i++) {
                ExportStatus value = RESULTS[i];
                if (value == null) continue;
                if (now - value.finishedAt >= EXPORT_RESULT_MS) { RESULTS[i] = null; continue; }
                if (jobId.equals(value.jobId)) return value;
            }
            // 与 remember 同锁，防止恰好在查完结果、读取单活槽前完成释放而短暂误报丢失。
            ExportJob active = EXPORT.get();
            if (active == null || !jobId.equals(active.id)) return null;
            ExportStatus value = active.snapshot();
            return value.done ? null : value;
        }
    }

    private static void remember(ExportStatus value) {
        synchronized (RESULTS_LOCK) {
            RESULTS[resultNext] = value;
            resultNext = (resultNext + 1) % RESULTS.length;
        }
    }

    private static boolean validDestination(Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme()) || !uri.isHierarchical()) return false;
        String authority = uri.getAuthority(), path = uri.getPath();
        return authority != null && authority.length() <= 255 && authority.matches("[A-Za-z0-9_.-]+")
            && path != null && path.startsWith("/") && path.length() <= 2048 && uri.toString().length() <= 4096
            && uri.getQuery() == null && uri.getFragment() == null;
    }

    private static void deliver(Consumer<Boolean> callback, boolean ok) {
        if (callback == null) return;
        try { Main.HANDLER.post(() -> { try { callback.accept(ok); } catch (Throwable ignored) { } }); }
        catch (Throwable ignored) { /* 主 looper 已退出时不在错误线程补发 UI 回调。 */ }
    }

    private static final class ExportJob {
        final Store owner;
        final Uri destination;
        final String id = UUID.randomUUID().toString();
        final CancellationSignal cancellation = new CancellationSignal();
        final AtomicBoolean done = new AtomicBoolean();
        final AtomicInteger workers = new AtomicInteger(1); // 入站冻结任务占一个引用，清理也必须归还。
        final long startedAt = SystemClock.elapsedRealtime();
        final long deadline = startedAt + EXPORT_TIMEOUT_MS;
        final Runnable timeout = () -> finish(false, "timeout", timeoutReason());
        final AtomicLong eventSequence = new AtomicLong();
        volatile String phase = "freeze";
        volatile long expectedBytes, writtenBytes;
        volatile ExportStatus terminal;
        volatile Consumer<Boolean> callback;
        volatile ScheduledFuture<?> timer;
        volatile OutputStream stream;

        ExportJob(Store owner, Uri destination, Consumer<Boolean> callback) {
            this.owner = owner; this.destination = destination; this.callback = callback;
        }
        void retain() { workers.incrementAndGet(); }
        void release() { if (workers.decrementAndGet() == 0) EXPORT.compareAndSet(this, null); }
        ExportStatus snapshot() {
            ExportStatus result = terminal;
            return result != null ? result : new ExportStatus(id, false, false, phase, "none",
                expectedBytes, writtenBytes, Math.max(0, SystemClock.elapsedRealtime() - startedAt), 0);
        }
        void record(String event, ExportStatus result) {
            if (owner == null) return;
            try {
                // runid 就是本次 jobId；固定枚举与字节统计不经异常原文/目标 URI 拼接。
                String json = row(id, "none", eventSequence.incrementAndGet(), System.currentTimeMillis(),
                    SystemClock.elapsedRealtime(), event, new JSONObject().put("phase", result.phase)
                        .put("reason", result.reason).put("done", result.done).put("ok", result.ok)
                        .put("expectedBytes", result.expectedBytes).put("writtenBytes", result.writtenBytes)
                        .put("durationMs", result.durationMs), "journal");
                owner.controls.add(json);
                if (!owner.offer(json)) { owner.queueDropped.incrementAndGet(); owner.changed.incrementAndGet(); }
            } catch (Throwable ignored) { owner.sanitizeFailures.incrementAndGet(); owner.changed.incrementAndGet(); }
        }
        String timeoutReason() {
            switch (phase) {
                case "open": return "open_timeout";
                case "write": return "write_timeout";
                case "flush": return "flush_timeout";
                case "close": return "close_timeout";
                default: return "freeze_timeout";
            }
        }
        boolean expired() {
            if (!done.get() && SystemClock.elapsedRealtime() >= deadline) timeout.run();
            return done.get();
        }
        void finish(boolean ok, String endPhase, String reason) {
            // 先占 finishing 引用再发布 done：否则写线程可能在 cancel 排队前错误释放单活槽。
            retain();
            try {
                if (!done.compareAndSet(false, true)) return;
                long now = SystemClock.elapsedRealtime();
                if (ok && now >= deadline) { ok = false; endPhase = "timeout"; reason = timeoutReason(); }
                ExportStatus result = new ExportStatus(id, true, ok, endPhase, reason,
                    expectedBytes, writtenBytes, Math.max(0, now - startedAt), now);
                synchronized (RESULTS_LOCK) {
                    remember(result);
                    terminal = result;
                }
                try { if (timer != null) timer.cancel(false); } catch (Throwable ignored) { }
                if (owner != null) {
                    if (ok) owner.exportsOk.incrementAndGet(); else owner.exportsFailed.incrementAndGet();
                    owner.changed.incrementAndGet();
                }
                record("rejected".equals(endPhase) ? "export_rejected" : "export_finish", result);
                Consumer<Boolean> target = callback; callback = null;
                // cancel() 也可能跨 Binder 阻塞；拒绝任务不碰 provider，清理只属于已占槽任务。
                if (!ok && EXPORT.get() == this && !"rejected".equals(endPhase)) {
                    retain();
                    try {
                        CANCEL_IO.execute(() -> {
                            try {
                                try { cancellation.cancel(); } catch (Throwable ignored) { }
                                OutputStream out = stream;
                                if (out != null) try { out.close(); } catch (Throwable ignored) { }
                            } finally { release(); }
                        });
                    } catch (Throwable ignored) { release(); }
                }
                deliver(target, ok);
            } finally { release(); }
        }
        void write(byte[] bytes) {
            try {
                if (expired()) return;
                phase = "open";
                ParcelFileDescriptor descriptor = owner.app.getContentResolver().openFileDescriptor(destination, "wt", cancellation);
                if (descriptor == null) { finish(false, "open", "no_descriptor"); return; }
                try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor)) {
                    stream = out;
                    phase = "write";
                    for (int offset = 0; offset < bytes.length; offset += 8192) {
                        if (expired()) return;
                        int count = Math.min(8192, bytes.length - offset);
                        out.write(bytes, offset, count);
                        writtenBytes += count;
                    }
                    if (expired()) return;
                    phase = "flush";
                    out.flush();
                    if (expired()) return;
                    phase = "close";
                }
                if (!expired()) finish(true, "close", "none"); // 完整 write/flush/close 且未超时才算成功。
            } catch (Throwable ignored) { finish(false, phase, phase + "_failed"); }
            finally { stream = null; release(); }
        }
    }
}
