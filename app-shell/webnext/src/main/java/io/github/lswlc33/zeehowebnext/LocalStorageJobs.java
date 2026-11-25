package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.system.Os;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** 小 ticket 桥只排队；磁盘确认在进程级串行队列完成，页面不能指定任何文件路径。 */
final class LocalStorageJobs {
    private static final int MAX_TEXT = 2 * 1024 * 1024;
    private static final int MAX_TASKS = 16;
    private static final long RESULT_TTL_MS = 120_000L;
    private static final long DIAG_AGE_MS = 3 * 24 * 60 * 60_000L;
    private static final Set<String> CLEARABLE = Set.of("pageSnapshots", "webHttp", "batteryHistory", "chargeEstimate", "chargeHistory", "nativeLogs");
    private static final Object JOB_LOCK = new Object();
    private static final Object DIAG_LOCK = new Object();
    private static final LinkedHashMap<String, Task> TASKS = new LinkedHashMap<>();
    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(8), r -> {
            Thread thread = new Thread(r, "local-storage"); thread.setDaemon(true); return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    // SAF 等用户选择不能把诊断 read/clear、账号 KV 或缓存管理的串行队列饿死。
    private static final ThreadPoolExecutor EXPORT_IO = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(1), r -> {
            Thread thread = new Thread(r, "app-log-export"); thread.setDaemon(true); return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    private static final ThreadPoolExecutor IMAGE_EXPORT_IO = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(1), r -> {
            Thread thread = new Thread(r, "image-export"); thread.setDaemon(true); return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    private static int queuedChars, queuedImageChars;

    private LocalStorageJobs() { }

    private static final class Task {
        final String ticket = UUID.randomUUID().toString();
        final String kind;
        final java.util.function.IntSupplier receiptGuard;
        boolean done, ok;
        String json = "", error = "";
        long finishedAt;
        Task(String kind, java.util.function.IntSupplier receiptGuard) { this.kind = kind; this.receiptGuard = receiptGuard; }
    }

    private interface Work { String run() throws Exception; }
    private interface Accept { void run() throws Exception; }

    /** 只接受固定操作；append 入队前已经遮蔽，clear 在返回 ticket 之前就封旧 epoch。 */
    static String beginAppLog(Context context, String op, String json) {
        if (context == null || !Set.of("read", "append", "clear", "export").contains(op == null ? "" : op)) return "";
        if (json != null && json.length() > AppLog.MAX_IMPORT_BYTES) return "";
        Context appContext = context.getApplicationContext();
        final Context app = appContext == null ? context : appContext;
        if ("clear".equals(op)) {
            AtomicReference<AppLog.ClearTicket> clear = new AtomicReference<>();
            return enqueue("appLog", 0, () -> AppLog.finishClear(clear.get()),
                () -> clear.set(AppLog.acceptClear(app)));
        }
        final String payload = json == null || json.isEmpty() ? "{}" : json;
        if ("append".equals(op)) {
            // enqueue 最终仍按原 payload.length() 计账；注定超队列预算的载荷先拒，别白做全量清洗。
            // 这里只查 O(1) 字符长度，不代替 prepareAppend 的严格 UTF-8 字节/深度/entry 校验。
            if (payload.length() > 4L * MAX_TEXT) return "";
            try {
                AppLog.PreparedAppend append = AppLog.prepareAppend(app, payload);
                // closure 只捕获已打码的 Row 和 app，不捕获 payload；压缩留给 app-journal 落盘线程。
                return enqueue("appLog", payload.length(), () -> AppLog.append(app, append));
            } catch (Exception failure) {
                String error = safeError(failure);
                return enqueue("appLog", 0, () -> { throw new IOException(error); });
            }
        }
        if ("export".equals(op)) {
            try {
                AppLog.validateJson(payload, 4096, false);
                if (new JSONObject(payload).keys().hasNext()) throw new IOException("invalid_export_options");
            } catch (Exception failure) {
                String error = safeError(failure);
                return enqueue("appLog", 0, () -> { throw new IOException(error); });
            }
            // SAF 必须保留 Activity，现代 MediaStore 只用 Application；后台 ticket 等真正发布。
            return enqueue(EXPORT_IO, "appLog", 0, () -> AppLogExport.export(context), null);
        }
        return enqueue("appLog", payload.length(), () -> {
            AppLog.validateJson(payload, 4096, false);
            JSONObject request = new JSONObject(payload);
            Object after = request.opt("after"), limit = request.opt("limit");
            if (after != null && !(after instanceof String)) throw new IOException("invalid_cursor");
            if (limit != null && (!(limit instanceof Number) || !Double.isFinite(((Number) limit).doubleValue())
                || ((Number) limit).doubleValue() != ((Number) limit).intValue())) throw new IOException("invalid_limit");
            Object since = request.opt("sinceRevision");
            if (since != null && (!(since instanceof Number) || !Double.isFinite(((Number) since).doubleValue())
                || ((Number) since).doubleValue() != ((Number) since).longValue())) throw new IOException("invalid_revision");
            return AppLog.readJson(app, after == null ? "" : (String) after, limit == null ? 200 : ((Number) limit).intValue(),
                since == null ? null : ((Number) since).longValue());
        });
    }

    static String beginDiag(Context context, String op, String json) {
        if (context == null || !("read".equals(op) || "write".equals(op) || "clear".equals(op))) return "";
        if (json != null && json.length() > MAX_TEXT) return "";
        final Context app = context.getApplicationContext();
        if ("clear".equals(op)) {
            AtomicReference<AppLog.ClearTicket> clear = new AtomicReference<>();
            return enqueue("diag", 0, () -> { AppLog.finishClear(clear.get()); return "[]"; },
                () -> clear.set(AppLog.acceptClear(app)));
        }
        final long generation = appLogGeneration(app);
        return enqueue("diag", json == null ? 0 : json.length(), () -> {
            if ("write".equals(op)) {
                String normalized = normalizeDiag(json);
                synchronized (DIAG_LOCK) {
                    if (appLogGeneration(app) != generation) throw new IOException("generation_mismatch");
                    return writeDiag(app, normalized);
                }
            }
            File file = diagFile(app);
            if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return normalizeDiag(readText(file));
            String legacy = PanelStore.get(app, "zeeho.diag.v1");
            return legacy == null ? "[]" : normalizeDiag(legacy);
        });
    }

    private static long appLogGeneration(Context app) {
        try { return new JSONObject(AppLog.sessionJson(app)).optLong("generation"); }
        catch (Exception ignored) { return 0; }
    }

    /** 完整充电账本只接受当前车主/frame；受理桥不解析 JSON，也不能等业务锁/磁盘。 */
    static String beginChargeHistory(MainActivity activity, String op, String json) {
        if (activity == null || !Set.of("read", "clear").contains(op == null ? "" : op)
            || json == null || json.length() > 4096) return "";
        final Context app = activity.getApplicationContext();
        final AtomicReference<NativeStore.Session> captured = new AtomicReference<>();
        // request 冻结调用时的 VIN/车主/frame（不带 token），不能排队后拿新 frame 覆盖旧载荷。
        // captured 为 null 时 poll 只回 pending/原错误，不碰 NativeStore.LOCK；真正执行前才捕获真实凭据。
        java.util.function.BooleanSupplier guard = () -> {
            NativeStore.Session actor = captured.get();
            return actor == null || chargeCurrent(app, actor);
        };
        java.util.function.IntSupplier receiptGuard = () -> {
            NativeStore.Session actor = captured.get();
            // 未捕获只可能还在排队或已被严格拒绝；不抹掉原失败回执，也不提供任何日志/身份原文。
            return actor == null ? 1 : NativeStore.receiptState(actor);
        };
        return enqueue(IO, "chargeHistory", json.length(), () -> {
            AppLog.validateJson(json, 4096, false);
            JSONObject request = new JSONObject(json);
            synchronized (NativeStore.LOCK) {
                NativeStore.Session actor = NativeStore.snapshot(app);
                if (!matchesChargeRequest(request, actor) || !chargeCurrent(app, actor)) throw new IOException("stale_session");
                captured.set(actor);
            }
            if (!guard.getAsBoolean()) throw new IOException("stale_session");
            // 页面采样可能正占业务锁写电量历史；等待串行屏障必须在锁外，否则死锁/首屏卡住。
            StatusFeed.awaitPageSync();
            if (!guard.getAsBoolean()) throw new IOException("stale_session");
            NativeStore.Session actor = captured.get();
            String result = "clear".equals(op) ? ChargeLog.clearHistory(app, actor) : ChargeLog.historySnapshot(app, actor);
            if (!guard.getAsBoolean()) throw new IOException("stale_session");
            JSONObject data = new JSONObject(result);
            if (!Boolean.TRUE.equals(data.opt("ok"))) throw new IOException(data.optString("error", "history_failed"));
            return result;
        }, null, receiptGuard);
    }

    /** OCV 读取沿用充电历史的网页身份握手，受理线程不解析 JSON 或等业务锁。 */
    static String beginBatteryOcv(MainActivity activity, String json) {
        if (activity == null || json == null || json.length() > 4096) return "";
        final Context app = activity.getApplicationContext();
        final AtomicReference<NativeStore.Session> captured = new AtomicReference<>();
        final java.util.concurrent.atomic.AtomicLong generation = new java.util.concurrent.atomic.AtomicLong(-1);
        java.util.function.BooleanSupplier guard = () -> {
            NativeStore.Session actor = captured.get();
            return actor != null && chargeCurrent(app, actor) && generation.get() == BatteryHistory.generation();
        };
        java.util.function.IntSupplier receiptGuard = () -> {
            NativeStore.Session actor = captured.get();
            if (actor == null) return 1;
            return generation.get() == BatteryHistory.generation() ? NativeStore.receiptState(actor) : -1;
        };
        return enqueue(IO, "batteryOcv", json.length(), () -> {
            AppLog.validateJson(json, 4096, false);
            JSONObject request = new JSONObject(json);
            synchronized (NativeStore.LOCK) {
                NativeStore.Session actor = NativeStore.snapshot(app);
                if (!matchesChargeRequest(request, actor) || !chargeCurrent(app, actor)) throw new IOException("stale_session");
                captured.set(actor);
                generation.set(BatteryHistory.generation());
            }
            if (!guard.getAsBoolean()) throw new IOException("stale_session");
            // 等网页本轮采样落入历史；不能在 NativeStore.LOCK 内等待这个串行屏障。
            StatusFeed.awaitPageSync();
            if (!guard.getAsBoolean()) throw new IOException("stale_session");
            NativeStore.Session actor = captured.get();
            JSONObject data = new JSONObject(BatteryHistory.ocvReport(app, actor.vin));
            if (!data.optBoolean("ok", false)) throw new IOException(data.optString("error", "history_failed"));
            JSONObject metadata = data.optJSONObject("metadata");
            if (metadata == null) throw new IOException("history_failed");
            metadata.put("vin", actor.vin).put("ownerId", actor.vehicleAccountId).put("ownerUid", actor.vehicleUid)
                .put("frame", actor.vehicleEpoch).put("sessionId", actor.vehicleEpoch).put("scopeVerified", true);
            data.put("vin", actor.vin).put("ownerId", actor.vehicleAccountId).put("ownerUid", actor.vehicleUid);
            if (!guard.getAsBoolean()) throw new IOException("stale_session");
            return data.toString();
        }, null, receiptGuard);
    }

    /** 行程原始点异步桥：冻结 frame/清除世代，受理和轮询不执行历史 I/O。 */
    static String beginBatterySpan(MainActivity activity, long from, long to) {
        if (activity == null || from < 0 || to <= from) return "";
        Context app = activity.getApplicationContext();
        final NativeStore.Session captured = NativeStore.receiptSnapshot();
        if (captured == null) return "";
        final long generation = BatteryHistory.generation();
        return enqueue(IO, "batterySpan", 0, () -> {
            if (!chargeCurrent(app, captured) || generation != BatteryHistory.generation()) throw new IOException("stale_session");
            JSONObject data = new JSONObject(BatteryHistory.spanReport(app, captured.vin, from, to));
            if (!data.optBoolean("ok", false)) throw new IOException(data.optString("error", "history_failed"));
            if (!chargeCurrent(app, captured) || generation != BatteryHistory.generation()) throw new IOException("stale_session");
            JSONArray points = data.optJSONArray("points"), rows = new JSONArray();
            for (int i = 0; points != null && i < points.length(); i++) {
                JSONObject p = points.optJSONObject(i);
                rows.put(new JSONArray().put(p.opt("t")).put(p.opt("soc")).put(p.opt("v"))
                    .put(p.opt("a")).put(p.opt("w")).put(p.opt("temp")).put(p.opt("state")));
            }
            return data.put("points", rows).toString();
        }, null, () -> generation == BatteryHistory.generation() ? NativeStore.receiptState(captured) : -1);
    }

    private static boolean matchesChargeRequest(JSONObject request, NativeStore.Session captured) {
        Object vin = request.opt("vin"), owner = request.opt("ownerId"), uid = request.opt("ownerUid"), frame = request.opt("sessionId");
        if (!(vin instanceof String) || ((String) vin).isEmpty() || !(owner instanceof String)
            || !(uid instanceof String) || !(frame instanceof Number)) return false;
        double value = ((Number) frame).doubleValue();
        return Double.isFinite(value) && value > 0 && value <= 9007199254740991d && value == Math.floor(value)
            && ((Number) frame).longValue() == captured.vehicleEpoch && vin.equals(captured.vin)
            && owner.equals(captured.vehicleAccountId) && uid.equals(captured.vehicleUid);
    }

    private static boolean chargeCurrent(Context app, NativeStore.Session captured) {
        synchronized (NativeStore.LOCK) {
            return captured != null && captured.vehicleReady() && NativeStore.sameAccount(app, captured)
                && NativeStore.sameVehicle(app, captured) && captured.vin.equals(NativeStore.snapshot(app).vin);
        }
    }

    /** SAF 与大 base64 只占独立有界队列；正常日志/账号/充电清理不等待用户选文件。 */
    static String beginImageExport(MainActivity activity, String op, String json) {
        if (activity == null || !"save".equals(op) || json == null || json.isEmpty()
            || json.length() > ImageExport.MAX_JSON_CHARS) return "";
        final NativeStore.Session captured = NativeStore.snapshot(activity);
        // 不在桥线程解析数 MiB；helper 在真正 dispatch 前再校验 VIN、载荷与冻结身份。
        return enqueue(IMAGE_EXPORT_IO, "imageExport", json.length(),
            () -> ImageExport.save(activity, json, captured), null, null);
    }

    /** 导出内嵌的 root 保活模块 zip 到「下载/zeehodashboard/」（现代系统免权限）。 */
    static String beginKeepaliveSave(MainActivity activity, String op) {
        if (activity == null || !"save".equals(op)) return "";
        // Android 8/9 的 SAF 需要 Activity；导出等待不可占普通存储队列。
        return enqueue(EXPORT_IO, "keepalive", 0, () -> KeepaliveModule.save(activity), null);
    }

    static String beginCache(MainActivity activity, String op, String json) {
        if (activity == null || !("stats".equals(op) || "clear".equals(op))) return "";
        if (json != null && json.length() > 4096) return "";
        final Context app = activity.getApplicationContext();
        final Set<String> selected = new LinkedHashSet<>();
        if ("clear".equals(op)) {
            try {
                validateArray(json);
                JSONArray ids = new JSONArray(json);
                if (ids.length() > CLEARABLE.size()) throw new IOException("invalid_categories");
                for (int i = 0; i < ids.length(); i++) {
                    Object id = ids.get(i);
                    if (!(id instanceof String) || !CLEARABLE.contains(id) || !selected.add((String) id))
                        throw new IOException("invalid_categories");
                }
            } catch (Exception failure) {
                String error = safeError(failure);
                return enqueue("cache", 0, () -> { throw new IOException(error); });
            }
        }
        AtomicReference<AppLog.ClearTicket> clear = new AtomicReference<>();
        return enqueue("cache", json == null ? 0 : json.length(), () -> {
            JSONArray cleared = new JSONArray(), clearErrors = new JSONArray();
            for (String id : selected) {
                try {
                    if ("pageSnapshots".equals(id)) {
                        CountDownLatch done = new CountDownLatch(1);
                        AtomicReference<String> error = new AtomicReference<>("");
                        activity.managePageSnapshots(true, value -> { error.set(value); done.countDown(); });
                        if (!done.await(15, TimeUnit.SECONDS)) throw new IOException("snapshot_busy");
                        if (!error.get().isEmpty()) throw new IOException(error.get());
                    } else if ("webHttp".equals(id)) {
                        CountDownLatch done = new CountDownLatch(1);
                        AtomicReference<Boolean> ok = new AtomicReference<>(false);
                        activity.clearWebHttpCache(value -> { ok.set(value); done.countDown(); });
                        if (!done.await(12, TimeUnit.SECONDS) || !ok.get()) throw new IOException("webview_unavailable");
                    } else if ("batteryHistory".equals(id)) BatteryHistory.clearStored(app);
                    else if ("chargeEstimate".equals(id)) ChargeLog.clearStored(app);
                    else if ("chargeHistory".equals(id)) {
                        StatusFeed.awaitPageSync();
                        ChargeLog.clearStoredHistory(app);
                    } else AppLog.finishClear(clear.get());
                    cleared.put(id);
                } catch (Exception failure) { clearErrors.put(id + ": " + safeError(failure)); }
            }
            // 删除的事实回执先保留；随后容量扫描失败，不能把已删记录说成未删或要求重删。
            JSONArray statsErrors = new JSONArray();
            JSONObject data;
            try { data = cacheStats(app, statsErrors); }
            catch (Exception failure) {
                statsErrors.put("stats: " + safeError(failure));
                data = new JSONObject().put("categories", new JSONArray());
            }
            JSONArray legacyErrors = new JSONArray();
            for (int i = 0; i < clearErrors.length(); i++) legacyErrors.put(clearErrors.get(i));
            for (int i = 0; i < statsErrors.length(); i++) legacyErrors.put(statsErrors.get(i));
            // errors 仅兼容旧页面；新页面按阶段分别消费三个数组，不从统计错误反推清理结果。
            return data.put("cleared", cleared).put("clearErrors", clearErrors).put("statsErrors", statsErrors)
                .put("errors", legacyErrors).toString();
        }, selected.contains("nativeLogs") ? () -> clear.set(AppLog.acceptClear(app)) : null);
    }

    private static String enqueue(String kind, int chars, Work work) { return enqueue(kind, chars, work, null); }

    private static String enqueue(String kind, int chars, Work work, Accept accepted) {
        return enqueue(IO, kind, chars, work, accepted);
    }

    private static String enqueue(ThreadPoolExecutor worker, String kind, int chars, Work work, Accept accepted) {
        return enqueue(worker, kind, chars, work, accepted, null);
    }

    private static String enqueue(ThreadPoolExecutor worker, String kind, int chars, Work work, Accept accepted,
                                  java.util.function.IntSupplier receiptGuard) {
        synchronized (JOB_LOCK) {
            pruneResults();
            if (TASKS.size() >= MAX_TASKS) {
                Iterator<Task> values = TASKS.values().iterator();
                while (values.hasNext()) if (values.next().done) { values.remove(); break; }
            }
            boolean image = worker == IMAGE_EXPORT_IO;
            long queued = image ? queuedImageChars : queuedChars;
            long limit = image ? 2L * ImageExport.MAX_JSON_CHARS : 4L * MAX_TEXT;
            if (TASKS.size() >= MAX_TASKS || queued + chars > limit) return "";
            Task task = new Task(kind, receiptGuard);
            TASKS.put(task.ticket, task);
            if (image) queuedImageChars += chars; else queuedChars += chars;
            CountDownLatch acceptance = new CountDownLatch(1);
            AtomicReference<String> acceptanceError = new AtomicReference<>("");
            try {
                worker.execute(() -> {
                    String json = "", error = "";
                    try {
                        acceptance.await();
                        if (!acceptanceError.get().isEmpty()) throw new IOException(acceptanceError.get());
                        json = work.run();
                    } catch (Exception failure) { error = safeError(failure); }
                    synchronized (JOB_LOCK) {
                        if (image) queuedImageChars -= chars; else queuedChars -= chars;
                        task.json = json; task.error = error; task.ok = error.isEmpty();
                        task.done = true; task.finishedAt = System.currentTimeMillis();
                    }
                });
                try { if (accepted != null) accepted.run(); }
                catch (Exception failure) { acceptanceError.set(safeError(failure)); }
                finally { acceptance.countDown(); }
                return task.ticket;
            } catch (java.util.concurrent.RejectedExecutionException full) {
                if (image) queuedImageChars -= chars; else queuedChars -= chars;
                TASKS.remove(task.ticket); return "";
            }
        }
    }

    static String poll(String kind, String ticket) {
        final Task task;
        synchronized (JOB_LOCK) {
            pruneResults();
            task = ticket == null ? null : TASKS.get(ticket);
            if (task == null || !task.kind.equals(kind)) return envelope(ticket, true, false, "", "unknown_ticket");
        }
        // charge 的回执只核对进程内 volatile 身份，不等正在落盘的 NativeStore.LOCK。
        // 切换中不能误报 stale/成功：先回无数据 pending；真正 worker 授权仍用 chargeCurrent 强校验。
        if (task.receiptGuard != null) {
            synchronized (JOB_LOCK) { if (!task.done) return envelope(ticket, false, false, "", ""); }
            int receipt = task.receiptGuard.getAsInt();
            if (receipt == 0) return envelope(ticket, false, false, "", "");
            if (receipt != 1) return envelope(ticket, true, false, "", "stale_session");
        }
        synchronized (JOB_LOCK) {
            return envelope(ticket, task.done, task.ok, task.json, task.error);
        }
    }

    private static void pruneResults() {
        long now = System.currentTimeMillis();
        Iterator<Task> values = TASKS.values().iterator();
        while (values.hasNext()) { Task task = values.next(); if (task.done && now - task.finishedAt > RESULT_TTL_MS) values.remove(); }
    }

    private static String envelope(String ticket, boolean done, boolean ok, String json, String error) {
        try { return new JSONObject().put("ticket", ticket == null ? "" : ticket).put("done", done)
            .put("ok", ok).put("json", json).put("error", error).toString(); }
        catch (Exception impossible) { return "{\"done\":true,\"ok\":false,\"error\":\"result_failed\"}"; }
    }

    private static String safeError(Exception failure) {
        // 不把文件路径、正文或账号值带回页面错误字段。
        String message = failure.getMessage();
        return message != null && message.matches("[a-z_]{1,40}") ? message : "storage_failed";
    }

    private static File diagFile(Context app) { return new File(new File(app.getFilesDir(), "diagnostics"), "requests.json"); }

    private static String normalizeDiag(String text) throws Exception {
        validateArray(text);
        JSONArray input = new JSONArray(text), output = new JSONArray();
        long now = System.currentTimeMillis(), cutoff = now - DIAG_AGE_MS;
        if (input.length() > 4096) throw new IOException("too_many_entries");
        for (int i = 0; i < input.length(); i++) {
            Object value = input.get(i);
            if (!(value instanceof JSONObject)) throw new IOException("invalid_entry");
            Object at = ((JSONObject) value).opt("at");
            if (!(at instanceof Number) || !Double.isFinite(((Number) at).doubleValue()) || ((Number) at).doubleValue() <= 0)
                throw new IOException("invalid_entry");
            if (((Number) at).doubleValue() > cutoff && ((Number) at).doubleValue() <= now + 60_000L) output.put(value);
        }
        String normalized = output.toString();
        if (normalized.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT) throw new IOException("too_large");
        return normalized;
    }

    /** Android JSONObject 允许宽松语法，先用严格流式 parser 拒绝伪 JSON 和尾部垃圾。 */
    private static void validateArray(String text) throws Exception {
        if (text == null || text.length() > MAX_TEXT || !StandardCharsets.UTF_8.newEncoder().canEncode(text)
            || text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT) throw new IOException("too_large");
        // JSONObject 递归解析深度无界；先限嵌套，避免一个合法但极深的输入耗尽 worker 栈。
        int depth = 0; boolean string = false, escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (string) {
                if (escaped) escaped = false;
                else if (ch == '\\') escaped = true;
                else if (ch == '"') string = false;
            } else if (ch == '"') string = true;
            else if (ch == '[' || ch == '{') { if (++depth > 32) throw new IOException("too_deep"); }
            else if (ch == ']' || ch == '}') depth--;
        }
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setLenient(false);
            reader.beginArray();
            while (reader.hasNext()) reader.skipValue();
            reader.endArray();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("invalid_json");
        }
    }

    private static String readText(File file) throws Exception {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("invalid_file");
        try (InputStream in = Files.newInputStream(file.toPath())) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; int n;
            while ((n = in.read(buffer)) != -1) { if (out.size() + n > MAX_TEXT) throw new IOException("too_large"); out.write(buffer, 0, n); }
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(out.toByteArray())).toString();
        }
    }

    private static String writeDiag(Context app, String text) throws Exception {
        File target = diagFile(app), dir = target.getParentFile();
        if (Files.isSymbolicLink(dir.toPath()) || (!dir.isDirectory() && !dir.mkdirs())) throw new IOException("directory_unavailable");
        File temp = new File(dir, "requests.json.new");
        if (Files.isSymbolicLink(target.toPath()) || Files.isSymbolicLink(temp.toPath())) throw new IOException("invalid_file");
        boolean started = false;
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                started = true; out.write(text.getBytes(StandardCharsets.UTF_8)); out.getFD().sync();
            }
            Os.rename(temp.getPath(), target.getPath());
            return text;
        } catch (Exception failure) {
            if (started) try { Files.deleteIfExists(temp.toPath()); } catch (Exception ignored) { }
            throw failure;
        }
    }

    /** loader 在 AppLog state 锁外调用；每个既存 legacy 来源独立原子洗回，失败仍保留原件。 */
    static void redactLegacyDiag(Context app) throws Exception {
        synchronized (DIAG_LOCK) {
            Exception failure = null;
            File file = diagFile(app);
            try {
                if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    String old = readText(file), redacted = AppLog.redactLegacyDiag(old);
                    if (!redacted.equals(old)) writeDiag(app, redacted);
                }
            } catch (Exception error) { failure = error; }
            try {
                String old = PanelStore.get(app, "zeeho.diag.v1");
                if (old != null) {
                    String redacted = AppLog.redactLegacyDiag(old);
                    if (!redacted.equals(old) && !PanelStore.put(app, "zeeho.diag.v1", redacted)) throw new IOException("legacy_diag_write_failed");
                }
            } catch (Exception error) { if (failure == null) failure = error; }
            if (failure != null) throw failure;
        }
    }

    static void clearLegacyDiag(Context app) throws Exception {
        // 墓碑优先落盘，再移除唯一 legacy KV；账号/偏好/任务结果都不在删除名单里。
        synchronized (DIAG_LOCK) {
            writeDiag(app, "[]");
            if (PanelStore.get(app, "zeeho.diag.v1") != null && !PanelStore.remove(app, "zeeho.diag.v1"))
                throw new IOException("legacy_diag_clear_failed");
        }
    }

    private static JSONObject cacheStats(Context app, JSONArray errors) throws Exception {
        JSONArray categories = new JSONArray(); File files = app.getFilesDir();
        category(categories, errors, "pageSnapshots", "页面快照", true, "仅清旧版本和临时残件，保留当前、待更新与下载中的页面。", new File(files, "webcache"));
        File http = new File(app.getCacheDir(), "WebView");
        long[] web = new long[2]; collectHttp(http, web, 0, errors);
        categories.put(row("webHttp", "网页资源缓存", web, true, "不清账号、网页偏好或离线页面；回执仅表示清理命令返回，不保证缓存文件已归零，使用中可能再次产生。"));
        // 2026-11-03 合并后：所有采样只在「电量历史」这一张表里（充电曲线也从它派生），
        // 充电记录只保留「哪几段是充电」的边界与删除水位，所以三个类目描述要如实分开。
        lockedCategory(categories, errors, "batteryHistory", "电量历史", "清除现行原生电量采样（充电曲线的点也来自这里）；新采样可能继续产生，不删除救援归档或旧密钥。", visitor -> BatteryHistory.visitStored(app, visitor));
        lockedCategory(categories, errors, "batteryArchives", "电量历史救援归档", "可能是恢复旧采样的唯一备份，不在缓存管理里删除。", visitor -> BatteryHistory.visitArchives(app, visitor));
        lockedCategory(categories, errors, "chargeEstimate", "充电估算残留", "只清旧版本留下的估算文件；新版已不再写这份数据。", visitor -> ChargeLog.visitStored(app, visitor));
        lockedCategory(categories, errors, "chargeHistory", "充电记录分段", "只清「哪几段是充电」的边界与删除水位，不动电量采样本身。", visitor -> ChargeLog.visitHistoryStored(app, visitor));
        lockedCategory(categories, errors, "nativeLogs", "应用日志", "清除统一应用日志与旧诊断，新事件可能继续产生；不清账号、任务奖品、电量业务记录或已导出的 TXT。", visitor -> {
            AppLog.visitStored(app, visitor); NotifyLog.visitStored(app, visitor); CaptureLog.visitStored(app, visitor);
            visitor.accept(new File(files, "diagnostics"));
            visitor.accept(new File(app.getNoBackupFilesDir(), "inductive-diagnostics"));
        });
        // 固定白名单只统计，不扫其他业务目录，也不把系统 Keystore 的未知大小编造为零。
        category(categories, errors, "protected", "原生受保护资料", false, "原生偏好、配对材料和安装包仅统计，不随缓存清理；账号库和请求诊断另列分类，系统密钥大小不计。",
            new File(files.getParentFile(), "shared_prefs"), app.getNoBackupFilesDir(), new File(app.getCacheDir(), "update"));
        return new JSONObject().put("categories", categories).put("errors", errors);
    }

    private static JSONObject row(String id, String title, long[] size, boolean clearable, String note) throws Exception {
        return new JSONObject().put("id", id).put("title", title).put("bytes", size[0]).put("count", size[1]).put("clearable", clearable).put("note", note);
    }

    private static void category(JSONArray categories, JSONArray errors, String id, String title, boolean clearable, String note, File... files) throws Exception {
        long[] total = new long[2];
        for (File file : files) try { measure(file, total, 0); } catch (Exception failure) { errors.put(id + ": stats_incomplete"); }
        categories.put(row(id, title, total, clearable, note));
    }

    private interface Visit { void accept(java.util.function.Consumer<File> visitor); }

    private static void lockedCategory(JSONArray categories, JSONArray errors, String id, String title, String note, Visit visit) throws Exception {
        long[] total = new long[2];
        visit.accept(file -> {
            try { measure(file, total, 0); }
            catch (Exception failure) { errors.put(id + ": stats_incomplete"); }
        });
        categories.put(row(id, title, total, CLEARABLE.contains(id), note));
    }

    private static void collectHttp(File dir, long[] total, int depth, JSONArray errors) {
        try {
            if (depth > 8 || Files.isSymbolicLink(dir.toPath())) return;
            if (!dir.exists()) return;
            if ("HTTP Cache".equals(dir.getName())) { measure(dir, total, 0); return; }
            File[] children = dir.listFiles(); if (children == null) throw new IOException();
            for (File child : children) if (child.isDirectory()) collectHttp(child, total, depth + 1, errors);
        } catch (Exception failure) { errors.put("webHttp: stats_incomplete"); }
    }

    static void measure(File file, long[] total, int depth) throws IOException {
        if (Files.isSymbolicLink(file.toPath()) || depth > 32 || total[1] >= 100_000) throw new IOException("unsafe_path");
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
        if (file.isFile()) { total[0] += file.length(); total[1]++; return; }
        File[] children = file.listFiles(); if (children == null) throw new IOException("unreadable_directory");
        for (File child : children) measure(child, total, depth + 1);
    }

    static void deleteTree(File file, int depth) throws IOException {
        if (depth > 32 || Files.isSymbolicLink(file.toPath())) throw new IOException("unsafe_path");
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles(); if (children == null) throw new IOException("unreadable_directory");
            for (File child : children) deleteTree(child, depth + 1);
        }
        Files.delete(file.toPath());
    }
}
