package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/** 私有 JSONL，只保存数值白名单；串行有界写入，结束/fsync/摘要加载从不阻塞桥或 UI。 */
final class RideStore {
    interface Listener { void changed(); }
    static final int MAX_SUMMARIES = 30;
    private static final int MAX_FILES = 100, MAX_SAMPLES = 100_000, MAX_LINE = 4096;
    private static final long MAX_FILE_BYTES = 8 * 1024 * 1024L, MAX_OWNER_BYTES = 64 * 1024 * 1024L;
    private static final long MAX_PARSE_BYTES = 16 * 1024 * 1024L;
    private static final Object MIGRATION_IO = new Object();
    static <T> T migrationLocked(java.util.concurrent.Callable<T> work) throws Exception { synchronized (MIGRATION_IO) { return work.call(); } }
    private static final ArrayBlockingQueue<Runnable> QUEUE = new ArrayBlockingQueue<>(128);
    private static final Set<RideStore> WRITERS = new HashSet<>(); // 仅 worker 访问。
    private static final Set<RideStore> FINISHING = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Map<Context, LinkedHashMap<String, RecordsCache>> CACHES = new java.util.WeakHashMap<>();
    private static final class RecordsCache {
        volatile String value = records(false, "", new JSONArray()).toString();
        volatile boolean loading, initialized, invalidated;
        // writer 已知的失败比磁盘上先前写出的 completed 更可信；同进程重扫不能把失败洗掉。
        final Map<String, String> failedFinals = new LinkedHashMap<>();
    }
    static {
        Thread worker = new Thread(() -> {
            while (true) {
                try {
                    Runnable task = QUEUE.poll(1, java.util.concurrent.TimeUnit.SECONDS);
                    synchronized (MIGRATION_IO) {
                    if (task != null) task.run();
                    for (RideStore store : new ArrayList<>(WRITERS)) store.sync(false);
                    // end 独立控制集合不占样本队列；等待所有已受理点写完再结束，绝不挤掉样本。
                    for (RideStore store : FINISHING) {
                        if (store.finished) { store.notifyFinished(); FINISHING.remove(store); }
                        else if (store.pendingSamples.get() == 0) store.finishWorker();
                    }
                    }
                } catch (InterruptedException ignored) { }
                catch (RuntimeException ignored) { }
            }
        }, "ride-store-io");
        worker.setDaemon(true); worker.start();
    }

    private final Context app;
    private final String owner, recordingId;
    private final long startedAt, startedElapsed;
    private final Listener listener;
    private final AtomicLong accepted = new AtomicLong(), pendingSamples = new AtomicLong();
    private final java.util.concurrent.atomic.AtomicBoolean finalNotified = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean writable, failed, ending, finished, opening = true;
    private volatile String failure = "";
    private volatile JSONObject pendingEnd;
    private FileOutputStream output;
    private File file;
    private long bytes, queuedBytes, saved, lastSync, lastElapsed;
    private boolean dirty, deferredOpen;
    private PreparedSample firstSample;
    private final Object admission = new Object();

    private RideStore(Context c, String owner, String recordingId, long startedAt, long startedElapsed, Listener listener) {
        app = c.getApplicationContext(); this.owner = owner; this.recordingId = recordingId;
        this.startedAt = startedAt; this.startedElapsed = startedElapsed; this.listener = listener;
    }
    static RideStore begin(Context c, NativeStore.Session session, String recordingId,
            long startedAt, long startedElapsed, Listener listener) {
        RideStore store = new RideStore(c, ownerHash(session), uuid(recordingId), startedAt, startedElapsed, listener);
        if (!QUEUE.offer(store::openWorker)) { store.opening = false; store.failed("save_queue_full"); }
        return store;
    }
    /** 首包授权前只准备内存；哈希/UUID 校验在最终受理锁外，不排 open 或通知。 */
    static RideStore prepareBegin(Context c, NativeStore.Session session, String recordingId,
            long startedAt, long startedElapsed, Listener listener) {
        RideStore store = new RideStore(c, ownerHash(session), uuid(recordingId), startedAt, startedElapsed, listener);
        store.deferredOpen = true;
        return store;
    }
    /** 共享 GPS/链路小锁内仅受理已序列化首包；不排 worker、IO 或通知。 */
    boolean admitFirst(PreparedSample sample) {
        if (sample == null) return false;
        synchronized (admission) {
            if (!deferredOpen || firstSample != null || ending || failed || finished) return false;
            firstSample = sample; queuedBytes = sample.size;
            pendingSamples.incrementAndGet(); accepted.incrementAndGet(); return true;
        }
    }
    /** 首包受理后才调用，且在共享锁外；一个任务保证 header 与首包不会被 finish 插队。 */
    void openAcceptedFirst() {
        final PreparedSample sample;
        synchronized (admission) {
            if (!deferredOpen || firstSample == null) return;
            deferredOpen = false; sample = firstSample; firstSample = null;
        }
        if (!QUEUE.offer(() -> {
            try {
                openWorker();
                if (output != null && !finished) {
                    writeLine(sample.line); saved++; lastElapsed = Math.max(lastElapsed, sample.elapsedMs); sync(false);
                }
            } catch (Exception unavailable) { failed("save_write_failed"); }
            finally { pendingSamples.decrementAndGet(); }
        })) {
            opening = false; pendingSamples.decrementAndGet(); failed("save_queue_full");
        }
    }

    static String ownerHash(NativeStore.Session s) {
        if (s == null || !s.vehicleReady()) throw new IllegalArgumentException("invalid_scope");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            // 原账号、车主和 VIN 只参与原生归属哈希，不进入 header/summary/投影。
            for (String value : new String[]{s.accountId, s.uid, s.vehicleAccountId, s.vehicleUid, s.vin}) {
                byte[] part = value.getBytes(StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(part.length).array()); digest.update(part);
            }
            StringBuilder out = new StringBuilder();
            for (byte b : digest.digest()) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return out.toString();
        } catch (java.security.GeneralSecurityException unavailable) { throw new IllegalStateException("scope_hash_failed"); }
    }
    private static String uuid(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("invalid_recording_id");
        return id;
    }
    private static File directory(Context app, String owner) { return new File(new File(app.getFilesDir(), "rides-v1"), owner); }

    private void openWorker() {
        WRITERS.add(this);
        try {
            File dir = directory(app, owner);
            if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException();
            List<File> files = list(dir);
            long used = 0;
            for (File entry : files) used += entry.length();
            if (files.size() >= MAX_FILES || used + MAX_FILE_BYTES > MAX_OWNER_BYTES) { failed("save_limit_reached"); return; }
            file = new File(dir, recordingId + ".jsonl");
            if (!file.createNewFile()) throw new java.io.IOException();
            output = new FileOutputStream(file, true);
            write(RideProjection.json("type", "header", "version", 1, "recordingId", recordingId, "startedAt", startedAt));
            sync(true); writable = !failed && !ending; changed();
        } catch (Exception unavailable) { failed("save_open_failed"); }
        finally { opening = false; }
    }

    static final class PreparedSample {
        final String line;
        final int size;
        final long elapsedMs;
        PreparedSample(String line, long elapsedMs) {
            this.line = line; this.elapsedMs = elapsedMs;
            size = line.getBytes(StandardCharsets.UTF_8).length + 1;
        }
    }
    static PreparedSample prepareSample(JSONObject source, JSONObject times, String origin, long elapsedMs) {
        if (!"gps".equals(origin) && !"ble_period".equals(origin) && !"ble_dash".equals(origin)) return null;
        JSONObject clean = RideProjection.sample(source, times, origin);
        JSONObject values = clean.optJSONObject("values"), stamps = clean.optJSONObject("times");
        if (values == null || values.length() == 0 || elapsedMs < 0) return null;
        String line = RideProjection.json("type", "sample", "elapsedMs", elapsedMs,
            "source", origin, "values", values, "times", stamps).toString();
        return new PreparedSample(line, elapsedMs);
    }
    boolean append(JSONObject source, JSONObject times, String origin, long elapsedMs) {
        return admitPrepared(prepareSample(source, times, origin, elapsedMs), true);
    }
    /** GPS 最终闸门锁内只调用本方法：已序列化样本的有界受理，无通知/投影/磁盘/IPC。 */
    boolean admitPrepared(PreparedSample sample) { return admitPrepared(sample, false); }
    private boolean admitPrepared(PreparedSample sample, boolean notify) {
        if (sample == null) return false;
        synchronized (admission) {
            // open 已先入同一串行队列；允许 opening 期间有界受理首包，worker 必先完成 header/fsync。
            if (deferredOpen || (!writable && !opening) || ending || failed) return false;
            if (accepted.get() >= MAX_SAMPLES || queuedBytes + sample.size + 2048 > MAX_FILE_BYTES) {
                admissionFailed("save_limit_reached", notify); return false;
            }
            pendingSamples.incrementAndGet();
            if (QUEUE.size() >= 112 || !QUEUE.offer(() -> {
                try {
                    if (output == null || finished) return;
                    writeLine(sample.line); saved++; lastElapsed = Math.max(lastElapsed, sample.elapsedMs); sync(false);
                } catch (Exception unavailable) { failed("save_write_failed"); }
                finally { pendingSamples.decrementAndGet(); }
            })) {
                pendingSamples.decrementAndGet(); admissionFailed("save_queue_full", notify); return false;
            }
            queuedBytes += sample.size; accepted.incrementAndGet(); return true;
        }
    }
    private void admissionFailed(String why, boolean notify) {
        failed = true; writable = false; failure = why;
        if (notify) changed();
    }
    void gap(long elapsedMs, String reason) {
        if ((!writable && !opening) || ending || failed) return;
        JSONObject event = RideProjection.json("type", "gap", "elapsedMs", Math.max(0, elapsedMs), "reason", RideProjection.code(reason));
        String text = event.toString(); int size = text.getBytes(StandardCharsets.UTF_8).length + 1;
        synchronized (admission) {
            if ((!writable && !opening) || ending || failed) return;
            if (queuedBytes + size + 2048 > MAX_FILE_BYTES) { failed("save_limit_reached"); return; }
            pendingSamples.incrementAndGet();
            if (!QUEUE.offer(() -> {
                try { if (output != null && !finished) writeLine(text); }
                catch (Exception unavailable) { failed("save_write_failed"); }
                finally { pendingSamples.decrementAndGet(); }
            })) { pendingSamples.decrementAndGet(); failed("save_queue_full"); }
            else queuedBytes += size;
        }
    }

    /** 先收回写入受理，最后一批和 end 由同一 worker 顺序 fsync；UI 不等待文件。 */
    void finish(String state, String reason, long elapsedMs) { finish(state, reason, elapsedMs, elapsedMs); }
    /** elapsedMs 保留真实缺口；durationMs 是排除暂停的录制时长，二者不可互换。 */
    void finish(String state, String reason, long elapsedMs, long durationMs) {
        synchronized (admission) {
            if (ending || finished) return;
            ending = true; writable = false;
            pendingEnd = RideProjection.json("type", "end", "recordingId", recordingId,
                "state", endState(state), "reason", RideProjection.code(reason), "endedAt", System.currentTimeMillis(),
                "elapsedMs", Math.max(0, elapsedMs), "durationMs", Math.max(0, durationMs));
        }
        FINISHING.add(this);
    }
    private void finishWorker() {
        if (finished || opening || pendingEnd == null || pendingSamples.get() > 0) return;
        JSONObject end = RideProjection.copy(pendingEnd);
        try {
            end.put("recordedSamples", saved).put("acceptedSamples", accepted.get())
                .put("countIsPartial", failed).put("state", failed ? "save_failed" : end.optString("state"));
            if (output != null) {
                write(end);
                if (!sync(true)) end = failedEnd(end);
            } else if (!failed) failed("save_open_failed");
        } catch (Exception unavailable) { failed("save_finish_failed"); }
        finally {
            if (failed && output != null) {
                // completed 写出以后末次 fsync 仍可能失败；尽力追加失败标记，绝不沿用先前的完整结论。
                JSONObject partial = failedEnd(end);
                try { writeLine("\n" + partial); sync(true); } catch (Exception ignored) { }
            }
            try { if (output != null) output.close(); } catch (Exception unavailable) { failed("save_close_failed"); }
            output = null; pendingEnd = null; WRITERS.remove(this);
            try {
                if (failed) rememberFailedFinal(end);
                loadRecords(app, owner);
            } catch (RuntimeException unavailable) { failed("records_read_failed"); }
            finally { finished = true; notifyFinished(); FINISHING.remove(this); }
        }
    }
    private JSONObject failedEnd(JSONObject end) {
        JSONObject partial = RideProjection.copy(end);
        try { partial.put("state", "save_failed").put("reason", failure).put("countIsPartial", true)
            .put("recordedSamples", saved).put("acceptedSamples", accepted.get()); }
        catch (Exception ignored) { }
        return partial;
    }
    private void rememberFailedFinal(JSONObject end) {
        RecordsCache target = cache(app, owner);
        JSONObject summary = RideProjection.json("recordingId", recordingId, "state", "save_failed", "reason", failure,
            "startedAt", startedAt, "endedAt", end.optLong("endedAt"), "elapsedMs", end.optLong("elapsedMs"),
            "durationMs", Math.max(0, end.optLong("durationMs", end.optLong("elapsedMs"))),
            "recordedSamples", saved, "countIsPartial", true);
        // 单作用域最多 MAX_FILES 个文件/失败结论；只保存安全摘要，不持有凭据或原始回包。
        synchronized (target) {
            if (target.failedFinals.size() >= MAX_FILES && !target.failedFinals.containsKey(recordingId))
                target.failedFinals.remove(target.failedFinals.keySet().iterator().next());
            target.failedFinals.put(recordingId, summary.toString());
        }
    }
    private void notifyFinished() { if (finalNotified.compareAndSet(false, true)) changed(); }
    boolean writable() { return writable && !failed && !ending; }
    boolean failed() { return failed; }
    boolean finished() { return finished; }
    long acceptedSamples() { return accepted.get(); }
    String failure() { return failure; }
    private void failed(String why) { failed = true; writable = false; failure = RideProjection.code(why); changed(); }
    private void changed() { try { if (listener != null) listener.changed(); } catch (RuntimeException ignored) { } }
    private void write(JSONObject line) throws java.io.IOException { writeLine(line.toString()); }
    private void writeLine(String line) throws java.io.IOException {
        byte[] data = (line + "\n").getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX_LINE || bytes + data.length > MAX_FILE_BYTES) throw new java.io.IOException();
        output.write(data); bytes += data.length; dirty = true;
    }
    private boolean sync(boolean force) {
        if (output == null) return !force;
        if (!dirty) return true;
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastSync < 4000L) return true;
        try { output.flush(); output.getFD().sync(); dirty = false; lastSync = now; return true; }
        catch (Exception unavailable) { failed("save_sync_failed"); return false; }
    }
    private static String endState(String state) {
        return "completed".equals(state) || "interrupted".equals(state) || "error".equals(state) || "save_failed".equals(state) ? state : "interrupted";
    }

    private static RecordsCache cache(Context c, String owner) {
        Context app = c.getApplicationContext();
        synchronized (CACHES) {
            LinkedHashMap<String, RecordsCache> owners = CACHES.computeIfAbsent(app, ignored -> new LinkedHashMap<>(8, .75f, true));
            RecordsCache existing = owners.get(owner);
            if (existing == null) {
                if (owners.size() >= 8) {
                    String candidate = null;
                    for (Map.Entry<String, RecordsCache> entry : owners.entrySet()) if (!entry.getValue().loading) { candidate = entry.getKey(); break; }
                    if (candidate == null) return new RecordsCache();
                    owners.remove(candidate);
                }
                existing = new RecordsCache(); owners.put(owner, existing);
            }
            return existing;
        }
    }
    static JSONObject recordsSnapshot(Context c, NativeStore.Session captured) {
        if (captured == null || NativeStore.receiptState(captured) != 1) return records(false, "stale_session", new JSONArray());
        try { return new JSONObject(cache(c, ownerHash(captured)).value); }
        catch (Exception unavailable) { return records(false, "records_unavailable", new JSONArray()); }
    }
    /** 普通 poll 只预热尚未加载/失效的缓存，历史不会随三秒年龄反复挤占写入 worker。 */
    static void ensureRecords(Context c, NativeStore.Session captured) { requestRecords(c, captured, false); }
    /** 显式 records/重试才刷新；读取失败也保持缓存错误，避免 poll 无限重试。 */
    static void requestRecords(Context c, NativeStore.Session captured) { requestRecords(c, captured, true); }
    private static void requestRecords(Context c, NativeStore.Session captured, boolean refresh) {
        if (captured == null || NativeStore.receiptState(captured) != 1) return;
        final String owner;
        try { owner = ownerHash(captured); } catch (RuntimeException invalid) { return; }
        RecordsCache target = cache(c, owner);
        synchronized (target) {
            if (target.loading || (!refresh && target.initialized && !target.invalidated)) return;
            target.loading = true; target.initialized = true; target.invalidated = false;
        }
        Context app = c.getApplicationContext();
        if (!QUEUE.offer(() -> {
            try { loadRecords(app, owner); }
            finally { target.loading = false; }
        })) {
            target.loading = false; target.value = records(false, "records_queue_full", new JSONArray()).toString();
        }
    }
    private static JSONObject records(boolean ready, String error, JSONArray list) {
        return RideProjection.json("recordsReady", ready, "recordsError", error, "records", list);
    }
    private static List<File> list(File dir) throws java.io.IOException {
        List<File> files = new ArrayList<>();
        if (!dir.exists()) return files;
        try (DirectoryStream<java.nio.file.Path> entries = Files.newDirectoryStream(dir.toPath())) {
            int count = 0;
            for (java.nio.file.Path entry : entries) {
                if (++count > MAX_FILES + 1) throw new java.io.IOException();
                String name = entry.getFileName().toString();
                if (name.matches("[0-9a-f-]{36}\\.jsonl") && Files.isRegularFile(entry)) files.add(entry.toFile());
            }
        }
        return files;
    }
    private static void loadRecords(Context app, String owner) {
        RecordsCache target = cache(app, owner);
        List<JSONObject> loaded = new ArrayList<>(); String error = "";
        Map<String, String> authoritative;
        synchronized (target) {
            authoritative = new LinkedHashMap<>(target.failedFinals);
            target.initialized = true; target.invalidated = false;
        }
        boolean ready = true;
        try {
            for (String summary : authoritative.values()) {
                JSONObject value = new JSONObject(summary); loaded.add(value);
                if (error.isEmpty()) error = value.optString("reason", "save_sync_failed");
            }
            List<File> files = list(directory(app, owner));
            files.sort(Comparator.comparingLong(File::lastModified).reversed());
            long remaining = MAX_PARSE_BYTES; int parsedCount = 0;
            for (File file : files) {
                String id = file.getName().substring(0, 36);
                // 失败标记可能根本写不出；writer 的已知失败摘要仍覆盖磁盘中较早的 completed。
                if (authoritative.containsKey(id)) continue;
                boolean active = false;
                for (RideStore store : WRITERS) if (file.equals(store.file)) { active = true; break; }
                if (active) continue;
                if (parsedCount >= MAX_SUMMARIES) break;
                if (remaining <= 0) { if (error.isEmpty()) error = "records_parse_limit"; break; }
                Parsed parsed = parse(file, Math.min(MAX_FILE_BYTES, remaining)); remaining -= parsed.bytes; parsedCount++;
                if (parsed.summary != null) loaded.add(parsed.summary);
                if (error.isEmpty() && !parsed.error.isEmpty()) error = parsed.error;
            }
        } catch (Exception unavailable) { ready = false; if (error.isEmpty()) error = "records_read_failed"; }
        loaded.sort(Comparator.comparingLong((JSONObject value) -> value.optLong("startedAt")).reversed());
        JSONArray summaries = new JSONArray();
        for (JSONObject value : loaded) { if (summaries.length() >= MAX_SUMMARIES) break; summaries.put(value); }
        target.value = records(ready, error, summaries).toString();
    }
    private static final class Parsed {
        long bytes;
        JSONObject summary;
        String error = "";
    }
    private static Parsed parse(File file, long limit) {
        Parsed parsed = new Parsed(); JSONObject header = null, end = null;
        long samples = 0, elapsed = 0; boolean bad = false, eof = false, oversized = false;
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(file), 4096)) {
            while (parsed.bytes < limit) {
                int b = input.read();
                if (b == -1) { eof = true; break; }
                parsed.bytes++;
                if (b != '\n') {
                    if (line.size() >= MAX_LINE) { oversized = true; bad = true; }
                    else if (!oversized) line.write(b);
                    continue;
                }
                if (line.size() == 0 && !oversized) continue;
                if (oversized) { line.reset(); oversized = false; continue; }
                try {
                    JSONObject value = new JSONObject(new String(line.toByteArray(), StandardCharsets.UTF_8));
                    String type = value.optString("type", "");
                    if (header == null) {
                        if (!"header".equals(type) || value.optInt("version") != 1
                            || !(value.optString("recordingId") + ".jsonl").equals(file.getName())) { bad = true; break; }
                        header = value;
                    } else if ("end".equals(type)) {
                        if (end != null) {
                            bad = true;
                            if ("save_failed".equals(value.optString("state")) && value.optBoolean("countIsPartial")
                                && header.optString("recordingId").equals(value.optString("recordingId"))) end = value;
                        } else end = value;
                    } else if (!bad && end == null && "sample".equals(type)) {
                        if (!validStoredSample(value)) bad = true;
                        else { samples++; elapsed = Math.max(elapsed, value.optLong("elapsedMs")); }
                        if (samples > MAX_SAMPLES) { bad = true; break; }
                    } else if (!bad && end == null && "gap".equals(type)) {
                        Object stamp = value.opt("elapsedMs");
                        if (!(stamp instanceof Number) || ((Number) stamp).doubleValue() < 0) bad = true;
                        else elapsed = Math.max(elapsed, ((Number) stamp).longValue());
                    } else bad = true;
                } catch (Exception invalid) { bad = true; }
                finally { line.reset(); }
            }
            if (line.size() > 0 || oversized) bad = true;
            if (!eof && parsed.bytes == file.length()) eof = true;
        } catch (Exception unavailable) { parsed.error = "records_read_failed"; return parsed; }
        if (header == null) { parsed.error = "records_bad_header"; return parsed; }
        boolean partial = bad || !eof;
        if (!eof) parsed.error = "records_parse_limit";
        else if (bad) parsed.error = "records_bad_tail";
        String state = end != null ? endState(end.optString("state")) : "interrupted";
        long started = RideProjection.positiveTime(header.opt("startedAt"));
        long ended = end == null ? 0 : RideProjection.positiveTime(end.opt("endedAt"));
        if (end == null && eof) {
            // 遗留只能证明未正常结束。保留坏尾并追加中断标记，下次仍诚实报告 partial 而不重复写标记。
            end = RideProjection.json("type", "end", "recordingId", header.optString("recordingId"),
                "state", "interrupted", "reason", "unfinished_record", "endedAt", System.currentTimeMillis(),
                "recordedSamples", samples, "elapsedMs", elapsed, "countIsPartial", partial);
            try (FileOutputStream output = new FileOutputStream(file, true)) {
                byte[] marker = ("\n" + end + "\n").getBytes(StandardCharsets.UTF_8);
                if (file.length() + marker.length > MAX_FILE_BYTES) throw new java.io.IOException();
                output.write(marker); output.flush(); output.getFD().sync(); ended = end.optLong("endedAt");
            } catch (Exception unavailable) { parsed.error = "records_recovery_failed"; }
        }
        if (end != null) {
            elapsed = Math.max(elapsed, Math.max(0, end.optLong("elapsedMs")));
            partial |= end.optBoolean("countIsPartial") || end.optLong("recordedSamples", -1) != samples;
        }
        parsed.summary = RideProjection.json("recordingId", header.optString("recordingId"), "state", state,
            "startedAt", started > 0 ? started : null, "endedAt", ended > 0 ? ended : null,
            "elapsedMs", elapsed, "durationMs", end == null ? null : Math.max(0, end.optLong("durationMs", elapsed)),
            "recordedSamples", samples, "countIsPartial", partial,
            "reason", end == null ? "unfinished_record" : RideProjection.code(end.optString("reason", "record_end")));
        return parsed;
    }
    private static boolean validStoredSample(JSONObject line) {
        JSONObject values = line.optJSONObject("values"), times = line.optJSONObject("times");
        Object elapsed = line.opt("elapsedMs");
        if (values == null || values.length() == 0 || times == null || !(elapsed instanceof Number)) return false;
        double duration = ((Number) elapsed).doubleValue();
        if (!Double.isFinite(duration) || duration < 0 || duration != Math.rint(duration)) return false;
        String origin = line.optString("source", "");
        JSONObject clean;
        if ("gps".equals(origin)) clean = RideProjection.sample(
            RideProjection.json("speedKph", values.opt("gpsSpeedKph")),
            RideProjection.json("speedKph", times.opt("gpsSpeedKph")), origin);
        else if ("ble_period".equals(origin) || "ble_dash".equals(origin)) clean = RideProjection.sample(values, times, origin);
        else return false;
        JSONObject filtered = clean.optJSONObject("values"), stamps = clean.optJSONObject("times");
        return filtered != null && stamps != null && filtered.length() == values.length() && stamps.length() == times.length();
    }

}
