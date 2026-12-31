package io.github.lswlc33.zeehowebnext;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 充电会话账本。
 *
 * 2026-11-03 起**不再自己存采样点**：原始采样只有一份，在 BatteryHistory 的统一表里
 * （soc/电压/电流/功率/温度/充电态/整车开机/总里程/已充时长）。
 * 这里只保存「哪几段是充电」这件事本身——段 id 与起止时刻、清除水位、owner 与 revision。
 *
 * 为什么要合并（用户要求，也是实际缺陷）：
 *   以前同一分钟的电池读数被写三遍：电量历史一份二进制、这里的 charge-history JSON 一份、
 *   还有 charge_log.json 的估算窗口一份。而 charge_log.json 每次追加都要重写整份 JSON 并 fsync，
 *   最长 600 点 × 12 VIN —— 一个纯展示用的估算还比主账本更贵，且全程在 NativeStore.LOCK 里。
 *   现在三份合一：采样只落一次盘，充电会话在**读取时**按「充电态」把采样切段派生出来。
 *
 * 读取时的开销守则（2026-11-02 真机 ANR 的教训，别再犯）：
 *   解密是 Keystore/TEE 的重活，**绝不能持 NativeStore.LOCK 做**。所以每一条读路径都先
 *   在锁内冻结身份、出锁解密采样、再回锁校验身份没变；期间换车/换号就整份作废。
 */
final class ChargeLog {

    /** 旧版估算窗口文件；只读不写，留给升级前的旧装置兜底，新写入一律走统一表。 */
    private static final String LEGACY_FILE = "charge_log.json";
    private static final String HISTORY_DIR = "charge-history";
    private static final int VERSION = 3;
    /** 读旧账本时认得的老格式：v2 带完整 pts，升级后一次性折叠成段边界 + legacy 曲线。 */
    private static final int V2_VERSION = 2;
    private static final long HISTORY_MS = 31L * 24 * 60 * 60 * 1000;
    private static final int MAX_PENDING_HISTORY = 4096;
    private static final String FLOOR_FILE = "floor.json";
    private static final long MAX_HISTORY_BYTES = 2 * 1024 * 1024L;
    private static final int MAX_POINTS = 600;
    private static final long MIN_GAP_MS = 20_000L;
    private static final long WINDOW_MS = 60 * 60 * 1000L;
    private static final Map<String, PendingHistory> pendingHistory = new LinkedHashMap<>();
    private static final Object HISTORY_IO = new Object();
    private static long historyGeneration;
    private static boolean pumpQueued;
    private static HistoryClearBackup activeHistoryClear;
    private static final class HistoryClearBackup {
        final Map<String, PendingHistory> items = new LinkedHashMap<>();
        final AppLog.Scope scope;
        boolean committed;
        HistoryClearBackup(AppLog.Scope scope) { this.scope = scope; }
    }

    private static HistoryClearBackup isolateClear(Context c, NativeStore.Session owner) throws java.io.IOException {
        AppLog.Scope scope = NativeStore.ownerScope(c, owner, "charge-history");
        synchronized (ChargeLog.class) {
            if (activeHistoryClear != null) throw new java.io.IOException("history_busy");
            HistoryClearBackup backup = new HistoryClearBackup(scope);
            String prefix = owner == null ? null : identity(c, owner) + "|";
            for (Map.Entry<String, PendingHistory> entry : pendingHistory.entrySet()) {
                if (prefix == null || entry.getKey().startsWith(prefix)) backup.items.put(entry.getKey(), entry.getValue());
            }
            for (String key : backup.items.keySet()) pendingHistory.remove(key);
            historyGeneration++; activeHistoryClear = backup;
            return backup;
        }
    }

    private static void settleClear(Context c, HistoryClearBackup backup) {
        synchronized (ChargeLog.class) {
            if (!backup.committed) {
                Map<String, PendingHistory> restored = new LinkedHashMap<>(backup.items);
                for (Map.Entry<String, PendingHistory> entry : pendingHistory.entrySet()) restored.putIfAbsent(entry.getKey(), entry.getValue());
                pendingHistory.clear(); pendingHistory.putAll(restored);
            }
            if (activeHistoryClear == backup) activeHistoryClear = null;
            scheduleHistoryLocked(c);
        }
        NativeStore.journal(backup.scope, "charge", "清除充电记录结算", backup.committed ? "reset" : "reset_failed",
            backup.committed ? "ok" : "err", "清除水位已持久=" + backup.committed
                + "；" + (backup.committed ? "已取消旧待写状态=" : "未提交清除，恢复原序待写状态=") + backup.items.size());
    }
    private static final java.util.concurrent.ThreadPoolExecutor HISTORY_WRITER =
        new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(16), work -> {
                Thread t = new Thread(work, "charge-history-write"); t.setDaemon(true); return t;
            }, new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());

    /** 写失败的待写水位：只带自己的 owner/段，不能记到别的车上。 */
    private static final class PendingHistory {
        final int state;
        final long stateAt;
        final AppLog.Scope scope;
        final NativeStore.Session session;
        final Context context;
        final MonitorIdentity.VehicleTicket ticket;
        final HistoryClear.Mark clear;
        final long requestAt, chargedAt;
        final int chargedMin;
        PendingHistory(int state, long stateAt, AppLog.Scope scope, NativeStore.Session session, Context context,
                       MonitorIdentity.VehicleTicket ticket, HistoryClear.Mark clear, long requestAt,
                       int chargedMin, long chargedAt) {
            this.state = state; this.stateAt = stateAt; this.scope = scope;
            this.session = session; this.context = context; this.ticket = ticket;
            this.clear = clear; this.requestAt = requestAt; this.chargedMin = chargedMin; this.chargedAt = chargedAt;
        }
    }

    private ChargeLog() {
    }

    /** 旧估算文件清理入口：新写入已不在这个文件里，这里只负责把历史残留删掉。 */
    static void clearStored(Context c) throws java.io.IOException {
        CouiAccountRetention.clearCategory(c, "chargeEstimate");
        synchronized (HISTORY_IO) {
            File dir = c.getApplicationContext().getFilesDir();
            for (String name : new String[]{LEGACY_FILE, LEGACY_FILE + ".tmp"}) {
                File file = new File(dir, name);
                if (Files.isSymbolicLink(file.toPath()) || (file.exists() && !file.isFile())) throw new java.io.IOException("unsafe_path");
                Files.deleteIfExists(file.toPath());
            }
        }
    }

    static void visitStored(Context c, java.util.function.Consumer<File> visitor) {
        visitor.accept(new File(c.getFilesDir(), LEGACY_FILE));
        visitor.accept(new File(c.getFilesDir(), LEGACY_FILE + ".tmp"));
    }

    /** 旧桥兼容：估算窗口就是统一表里「最近一段充电」的尾部，不再单独存一份。 */
    static JSONObject snapshot(Context c) {
        JSONObject all = new JSONObject();
        if (c == null) return all;
        NativeStore.Session session = NativeStore.snapshot(c.getApplicationContext());
        if (session == null || !session.vehicleReady()) return all;
        try {
            all.put(session.vin, BatteryHistory.chargeSamples(c.getApplicationContext(), session.vin,
                System.currentTimeMillis() - WINDOW_MS, System.currentTimeMillis()));
        } catch (Exception ignored) { }
        return all;
    }

    /**
     * 读当前车主的完整充电账本。
     *
     * 锁内只冻结身份；采样解密在锁外；最后回锁确认身份没变。
     * 期间换车/换号/被清理，一律返回失败——宁可让页面重试，也不能把 A 车的曲线画到 B 车上。
     */
    static String historySnapshot(Context c, NativeStore.Session captured) {
        if (!selected(c, captured)) return failure("stale_session");
        HistoryClear.prepareCharge(c);
        final String retainedKey = CouiAccountRetention.vehicleKey(c, captured.vin);
        if (retainedKey == null) return failure("account_verification_required");
        final long generation;
        final long batteryGeneration = BatteryHistory.generation();
        synchronized (ChargeLog.class) { generation = historyGeneration; scheduleHistoryLocked(c); }
        if (!awaitHistory()) return failure("history_busy");
        try {
            JSONObject ledger;
            synchronized (HISTORY_IO) {
                File file = historyFile(c, captured);
                trimHistory(file.getParentFile(), file);
                ledger = readLedger(file);
                if (ledger == null) return failure("history_unreadable");
                if (ledger.length() == 0) ledger = emptyHistory(c, captured);
                applyFloor(c, retainedKey, ledger);
                if (!sameOwner(ledger, captured)) return failure("owner_mismatch");
                for (File frozenFile : CouiAccountRetention.frozenFiles(c, retainedKey, "chargeHistory")) {
                    JSONObject frozen = readLedger(frozenFile, false, true);
                    if (frozen == null || !sameOwner(frozen, captured)) return failure("retained_history_unreadable");
                    applyFloor(c, retainedKey, frozen);
                    ledger = mergeFrozenHistory(ledger, frozen);
                }
            }
            JSONObject result = hydrate(c, captured, ledger);
            if (!selected(c, captured)) return failure("stale_session");
            synchronized (ChargeLog.class) {
                if (generation != historyGeneration || batteryGeneration != BatteryHistory.generation()) return failure("history_cleared");
            }
            return result == null ? failure("history_unreadable") : result.toString();
        } catch (Exception failure) { return failure("history_unreadable"); }
    }

    private static boolean awaitHistory() {
        try { HISTORY_WRITER.submit(() -> { }).get(5, java.util.concurrent.TimeUnit.SECONDS); return true; }
        catch (Exception busy) { return false; }
    }

    private static void applyFloor(Context c, String scopeKey, JSONObject ledger) throws Exception {
        File dir = new File(c.getFilesDir(), HISTORY_DIR);
        long clearedAt = HistoryClear.chargeWatermark(c, scopeKey);
        if (clearedAt < 0) throw new java.io.IOException("invalid_charge_clear");
        long floor = Math.max(readClearAllFloor(dir), clearedAt);
        if (ledger.optLong("clearAt", 0) < floor) {
            ledger.put("clearAt", floor).put("at", Math.max(floor, ledger.optLong("at", 0)))
                .put("current", JSONObject.NULL).put("segments", new JSONArray()).put("legacy", new JSONArray())
                .put("state", -1).put("revision", Math.max(readFloorRevision(dir), ledger.optLong("revision", 0)));
        }
    }

    /** 原生单一真相的清除回执。删除水位随账本原子提交，旧采样点不能复活成新会话。 */
    static String clearHistory(Context c, NativeStore.Session captured) {
        if (!selected(c, captured)) return failure("stale_session");
        final HistoryClearBackup backup;
        try { backup = isolateClear(c, captured); }
        catch (java.io.IOException busy) { return failure("history_busy"); }
        try {
            JSONObject ledger;
            synchronized (HISTORY_IO) {
                if (!selected(c, captured)) return failure("stale_session");
                File file = historyFile(c, captured);
                ledger = readLedger(file);
                if (ledger == null) return failure("history_unreadable");
                if (ledger.length() == 0) ledger = emptyHistory(c, captured);
                if (!sameOwner(ledger, captured)) return failure("owner_mismatch");
                String key = CouiAccountRetention.vehicleKey(c, captured.vin);
                if (key == null) return failure("account_verification_required");
                HistoryClear.advanceCharge(c, key);
                backup.committed = true;
                CouiAccountRetention.clearScope(c, key, "chargeHistory");
                applyFloor(c, key, ledger);
                tombstone(ledger);
                if (!writeLedger(file, ledger)) return failure("history_write_failed");
            }
            if (!selected(c, captured)) return failure("stale_session");
            return response(ledger, captured);
        } catch (Exception failure) { return failure("history_write_failed"); }
        finally { settleClear(c, backup); }
    }

    /** 缓存管理的全部 scope 清理：只处理合法本类文件，墓碑不能当缓存删掉。 */
    static void clearHistoryStored(Context c) throws java.io.IOException {
        HistoryClearBackup backup = isolateClear(c, null);
        try { synchronized (HISTORY_IO) { clearHistoryStoredIo(c, backup); } }
        finally { settleClear(c, backup); }
    }
    private static void clearHistoryStoredIo(Context c, HistoryClearBackup backup) throws java.io.IOException {
        File dir = new File(c.getApplicationContext().getFilesDir(), HISTORY_DIR);
        if (Files.isSymbolicLink(dir.toPath())) throw new java.io.IOException("unsafe_path");
        File[] files = dir.listFiles(file -> file.getName().matches("charge-[0-9a-f]{64}\\.json"));
        if (dir.exists() && files == null) throw new java.io.IOException("unreadable_directory");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("history_directory_failed");
        if (files == null) files = new File[0];
        // 未落第一条的失败队列也属于全清范围；先持久全局下限，空scope以后不能补旧点。
        try {
            HistoryClear.advanceCharge(c, null);
            backup.committed = true;
            CouiAccountRetention.clearCategory(c, "chargeHistory");
            long at = Math.max(HistoryClear.chargeWatermark(c, "*"), readFloor(dir));
            long revision = Math.max(at, readFloorRevision(dir) + 1);
            if (!atomicWrite(new File(dir, FLOOR_FILE), new JSONObject().put("version", VERSION)
                .put("at", at).put("clearAll", at).put("revision", revision))) {
                throw new java.io.IOException("history_floor_write_failed");
            }
            // floor 是全作用域权威墓碑：后续个别 JSON 整理失败也不能恢复清前状态。
            backup.committed = true;
        } catch (Exception e) { throw new java.io.IOException("history_floor_write_failed", e); }
        boolean failed = false;
        for (File file : files) {
            JSONObject ledger = readLedger(file);
            if (ledger == null || !validLedger(ledger)) { failed = true; continue; }
            try {
                tombstone(ledger);
                if (!writeLedger(file, ledger)) failed = true;

            } catch (Exception e) { failed = true; }
        }
        if (failed) throw new java.io.IOException("history_clear_incomplete");
    }

    static void clearStoredHistory(Context c) throws java.io.IOException { clearHistoryStored(c); }

    static void visitHistoryStored(Context c, java.util.function.Consumer<File> visitor) {
        visitor.accept(new File(c.getApplicationContext().getFilesDir(), HISTORY_DIR));
    }

    /**
     * 记一条充电态水位。
     *
     * 这里**只记「段」这件事**：进入充电开一段、离开充电封一段。点本身已经在
     * StatusFeed 的同一个位置进了统一采样表，所以不再复制。
     * 身份锁内只冻结并受理有界状态；读写 JSON 在独立串行 worker 中，不能用小文件替锁内 I/O 辩护。
     */
    static boolean recordHistory(Context c, NativeStore.Session session, JSONObject sample, int chargedMin,
                                 int state, long stateAt, long requestAt, AppLog.Scope scope) {
        synchronized (NativeStore.LOCK) {
            if (!selected(c, session)) return false;
            String scopeKey = CouiAccountRetention.vehicleKey(c, session.vin);
            long chargedAt = chargedMin >= 0 ? System.currentTimeMillis() : 0L;
            return scopeKey != null && enqueueHistory(c, session, null, scopeKey, state, stateAt, requestAt, chargedMin, chargedAt, scope);
        }
    }

    static boolean recordHistory(Context c, MonitorIdentity.VehicleTicket ticket, JSONObject sample, int chargedMin,
                                 int state, long stateAt, long requestAt, AppLog.Scope scope) {
        final boolean[] accepted = {false};
        long chargedAt = chargedMin >= 0 ? System.currentTimeMillis() : 0L;
        MonitorIdentity.commitIfAuthorized(c, ticket, () -> accepted[0] = enqueueHistory(c,
            MonitorIdentity.session(ticket), ticket, ticket.vehicleKey, state, stateAt, requestAt, chargedMin, chargedAt, scope));
        return accepted[0];
    }

    private static boolean enqueueHistory(Context c, NativeStore.Session session, MonitorIdentity.VehicleTicket ticket,
                                          String scopeKey, int state, long stateAt, long requestAt, int chargedMin,
                                          long chargedAt, AppLog.Scope scope) {
        if (stateAt <= 0 || stateAt > System.currentTimeMillis() || state < 0 || state > 2) return false;
        synchronized (ChargeLog.class) {
            HistoryClear.Mark clear = HistoryClear.captureCharge(c, scopeKey, requestAt, stateAt);
            if (clear == null) return false;
            String key = identity(c, session) + "|" + stateAt;
            int queued = pendingHistory.size() + (activeHistoryClear == null ? 0 : activeHistoryClear.items.size());
            if (queued >= MAX_PENDING_HISTORY && !pendingHistory.containsKey(key)) return false;
            pendingHistory.putIfAbsent(key, new PendingHistory(state, stateAt, scope, session,
                c.getApplicationContext(), ticket, clear, requestAt, chargedMin, chargedAt));
            scheduleHistoryLocked(c.getApplicationContext());
            return true;
        }
    }

    private static String identity(Context c, NativeStore.Session session) {
        return c.getFilesDir().getPath() + "|" + session.vehicleAccountId + "|" + session.vehicleUid + "|" + session.vin;
    }

    private static void scheduleHistoryLocked(Context c) {
        if (activeHistoryClear != null || pumpQueued || pendingHistory.isEmpty()) return;
        pumpQueued = true;
        try { HISTORY_WRITER.execute(() -> pumpHistory(c)); }
        catch (java.util.concurrent.RejectedExecutionException full) { pumpQueued = false; }
    }

    private static void pumpHistory(Context c) {
        java.util.Set<String> blocked = new java.util.HashSet<>();
        try {
            while (true) {
                String key = null; PendingHistory item = null;
                synchronized (ChargeLog.class) {
                    if (activeHistoryClear != null) return;
                    for (Map.Entry<String, PendingHistory> entry : pendingHistory.entrySet()) {
                        if (!blocked.contains(identity(entry.getValue().context, entry.getValue().session))) {
                            key = entry.getKey(); item = entry.getValue(); break;
                        }
                    }
                    if (item == null) return;
                }
                boolean saved;
                synchronized (HISTORY_IO) {
                    synchronized (ChargeLog.class) {
                        if (pendingHistory.get(key) != item) {
                            pendingHistory.remove(key, item); continue;
                        }
                    }
                    // 已受理的是历史事实，不是待授权的新请求；切车/切号只改变当前显示，
                    // 不能把 A 的受理队列当成功丢掉，也不能借当前 B 的身份重算落盘路径。
                    saved = !HistoryClear.chargeCurrent(item.context, item.clear)
                        || item.ticket != null && !MonitorIdentity.historyAuthorized(item.context, item.ticket)
                        || writeState(item);
                }
                synchronized (ChargeLog.class) {
                    // clear 可能在磁盘 I/O 期间已受理：其任务随后在 HISTORY_IO 下写墓碑。
                    // 此处只能消费仍属于同一受理项的记录，不将旧项成功传播给新世代。
                    if (saved && pendingHistory.get(key) == item) pendingHistory.remove(key);
                }
                if (!saved) blocked.add(identity(item.context, item.session));
            }
        } finally {
            synchronized (ChargeLog.class) {
                pumpQueued = false;
                for (PendingHistory item : pendingHistory.values()) {
                    if (!blocked.contains(identity(item.context, item.session))) {
                        scheduleHistoryLocked(item.context); break;
                    }
                }
            }
        }
    }

    private static boolean writeState(PendingHistory item) {
        Context c = item.context;
        NativeStore.Session session = item.session;
        int state = item.state;
        long stateAt = item.stateAt;
        int chargedMin = item.chargedMin;
        long chargedAt = item.chargedAt;
        MonitorIdentity.VehicleTicket ticket = item.ticket;
        // 只能由受理 FIFO 的 worker 调用；凭据/frame 已在受理时强验。
        // 后续只保存冻结 owner 的本地历史，仍受同作用域墓碑与 HISTORY_IO 串行提交约束。
        try {
            File file = historyFile(c, session);
            JSONObject ledger = readLedger(file);
            if (ledger == null) return false;
            if (ledger.length() == 0) ledger = emptyHistory(c, session);
            applyFloor(c, item.clear.key, ledger);
            if (!sameOwner(ledger, session)) return false;
            long clearAt = ledger.optLong("clearAt", 0), previousAt = ledger.optLong("at", 0);
            if (stateAt <= clearAt || stateAt <= previousAt || (clearAt > 0 && item.requestAt <= clearAt)) return true;
            if (stateAt > System.currentTimeMillis() || state < 0 || state > 2) return false;
            int before = ledger.optInt("state", -1); boolean changed = false;
            if (state == 1) {
                JSONObject current = ledger.optJSONObject("current");
                long from = chargedMin >= 0 ? chargedAt - chargedMin * 60_000L : stateAt;
                if (before != 1) {
                    ledger.put("current", new JSONObject().put("id", UUID.randomUUID().toString()).put("from", from));
                    changed = true;
                } else if (current != null && chargedMin >= 0 && current.optLong("from", 0) != from) {
                    current.put("from", from);
                    changed = true;
                }
            } else if (before == 1) { endCurrent(ledger, stateAt); changed = true; }
            ledger.put("at", stateAt).put("state", state).put("revision", nextRevision(ledger));
            File staged = new File(file.getPath() + ".monitor-stage");
            if (!writeLedger(staged, ledger)) return false;
            // HISTORY_IO is held through this check and rename, the same lock used by both clears.
            if (!HistoryClear.chargeCurrent(c, item.clear)) { staged.delete(); return true; }
            if (!MonitorFiles.publish(c, ticket, staged, file)) return ticket != null && !MonitorIdentity.historyAuthorized(c, ticket);
            if (changed && (state != 1 || before != 1)) NativeStore.journal(item.scope, "charge", state == 1 ? "充电记录开始" : "充电记录已结束",
                state == 1 ? "history_started" : "history_ended", "ok", NativeStore.journalVehicle(session.vin)
                    + "；sampleAt=" + stateAt + "；revision=" + ledger.optLong("revision", 0));
            return true;
        } catch (Exception failure) { return false; }
    }

    private static boolean selected(Context c, NativeStore.Session session) {
        synchronized (NativeStore.LOCK) {
            return c != null && session != null && session.vehicleReady() && NativeStore.sameVehicle(c, session)
                && session.vin.equals(NativeStore.snapshot(c).vin);
        }
    }

    private static JSONObject emptyHistory(Context c, NativeStore.Session session) throws Exception {
        File dir = new File(c.getApplicationContext().getFilesDir(), HISTORY_DIR);
        long floor = readFloor(dir);
        long revision = readFloorRevision(dir);
        JSONObject ledger = new JSONObject().put("version", VERSION).put("vin", session.vin)
            .put("ownerId", session.vehicleAccountId).put("ownerUid", session.vehicleUid)
            .put("revision", revision).put("clearAt", floor).put("at", floor).put("state", -1)
            .put("current", JSONObject.NULL).put("segments", new JSONArray()).put("legacy", new JSONArray());
        // 旧版的估算历史只在这个文件里；账本是空的时候正好把它接过来，别让用户升级即丢历史。
        importLegacyEstimate(dir, session.vin, ledger);
        return ledger;
    }

    /**
     * 把旧版 `charge_log.json` 里这台车的估算采样折成一条 legacy 曲线。
     *
     * 旧文件结构是 `{ "<vin>": [{t,soc,v,a,w,cf}, …] }`（每台车一整个数组，最多 600 点）。
     * 那些点从来没有进过统一采样表，不接过来就随升级一起消失了。
     * 只有带 owner 证据且**账本还是空的时候**才接一次；接完不删原文件（留给 `chargeEstimate` 清理类目处理），
     * 所以重复调用是幂等的——第二次会看到账本已经非空而跳过。
     */
    private static void importLegacyEstimate(File dir, String vin, JSONObject ledger) {
        File legacy = new File(dir.getParentFile(), LEGACY_FILE);
        if (!legacy.isFile() || Files.isSymbolicLink(legacy.toPath())
            || legacy.length() > MAX_HISTORY_BYTES) return;
        try {
            String text = new String(Files.readAllBytes(legacy.toPath()), StandardCharsets.UTF_8);
            JSONObject all = new JSONObject(text);
            // 旧生产数组没有 owner 证据，保留原文件但绝不并入当前身份。
            JSONObject owned = all.optJSONObject(vin);
            if (owned == null || !ledger.optString("ownerId", "").equals(owned.optString("ownerId", ""))
                || !ledger.optString("ownerUid", "").equals(owned.optString("ownerUid", ""))) return;
            JSONArray points = owned.optJSONArray("pts");
            if (points == null || points.length() < 2) return;
            JSONArray curve = new JSONArray();
            long previous = 0;
            for (int i = 0; i < points.length(); i++) {
                JSONObject p = points.optJSONObject(i);
                if (!validPoint(p)) continue;
                long t = p.optLong("t", 0);
                if (t <= previous || t <= ledger.optLong("clearAt", 0) || t > System.currentTimeMillis()) continue;            // 旧文件允许乱序，这里按严格递增重建
                previous = t;
                curve.put(new JSONObject().put("t", t).put("soc", p.optInt("soc", -1))
                    .put("v", p.opt("v")).put("a", p.opt("a")).put("w", p.opt("w"))
                    .put("cf", p.opt("cf")));
            }
            if (curve.length() < 2) return;
            JSONObject session = new JSONObject().put("id", "legacy-estimate-" + vin.hashCode())
                .put("ended", true)
                .put("at", curve.optJSONObject(curve.length() - 1).optLong("t", 0))
                .put("pts", curve);
            ledger.optJSONArray("legacy").put(session);
            NativeStore.journal(null, "charge", "导入旧版充电估算", "migrated", "ok",
                NativeStore.journalVehicle(vin) + "；points=" + curve.length()
                    + "；旧版只存最近的估算窗口，曲线比完整记录短");
        } catch (Exception ignored) {
            // 旧文件坏了不影响新账本：用户只是看不到那段旧曲线。
        }
    }

    private static boolean sameOwner(JSONObject ledger, NativeStore.Session session) {
        return validLedger(ledger) && session.vin.equals(ledger.optString("vin", ""))
            && session.vehicleAccountId.equals(ledger.optString("ownerId", ""))
            && session.vehicleUid.equals(ledger.optString("ownerUid", ""));
    }

    private static boolean validLedger(JSONObject ledger) {
        if (ledger == null || ledger.optInt("version", -1) != VERSION
            || ledger.optString("vin", "").isEmpty() || ledger.optString("ownerId", "").isEmpty()) return false;
        JSONArray segments = ledger.optJSONArray("segments");
        JSONArray legacy = ledger.optJSONArray("legacy");
        if (segments == null || legacy == null) return false;
        JSONObject current = ledger.optJSONObject("current");
        if (!ledger.isNull("current") && current == null) return false;
        if (current != null && current.optString("id", "").isEmpty()) return false;
        for (int i = 0; i < segments.length(); i++) {
            JSONObject s = segments.optJSONObject(i);
            if (s == null || s.optString("id", "").isEmpty() || s.optLong("from", 0) <= 0
                || s.optLong("to", 0) < s.optLong("from", 0)) return false;
        }
        // legacy 是升级前留下的完整曲线，形状校验沿用老规则（点严格递增、字段齐全）。
        for (int i = 0; i < legacy.length(); i++) if (!validSegment(legacy.optJSONObject(i))) return false;
        return ledger.optLong("revision", -1) >= 0 && ledger.optLong("clearAt", -1) >= 0;
    }

    private static boolean validSegment(JSONObject segment) {
        if (segment == null || segment.optString("id", "").isEmpty()) return false;
        JSONArray pts = segment.optJSONArray("pts");
        if (pts == null || pts.length() > MAX_POINTS) return false;
        long previous = 0;
        for (int i = 0; i < pts.length(); i++) {
            JSONObject p = pts.optJSONObject(i);
            if (!validPoint(p) || !Double.isFinite(BatteryReading.number(p.opt("w")))) return false;
            long t = p.optLong("t", 0);
            if (t <= previous) return false;
            previous = t;
        }
        return true;
    }

    private static void endCurrent(JSONObject ledger, long at) throws Exception {
        JSONObject current = ledger.optJSONObject("current");
        if (current == null) return;
        JSONArray segments = ledger.optJSONArray("segments");
        JSONArray legacy = ledger.optJSONArray("legacy");
        JSONArray next = new JSONArray();
        // 新段在最前：「最近一次」永远排第一。
        next.put(new JSONObject().put("id", current.optString("id", ""))
            .put("from", current.optLong("from", at)).put("to", at));
        for (int i = 0; segments != null && i < segments.length(); i++) next.put(segments.opt(i));
        ledger.put("segments", next).put("current", JSONObject.NULL);
        retainNewest(ledger);
    }

        private static JSONObject mergeFrozenHistory(JSONObject live, JSONObject frozen) throws Exception {
        JSONObject merged = new JSONObject(live.toString());
        for (String category : new String[]{"segments", "legacy"}) {
            java.util.LinkedHashMap<String, JSONObject> unique = new java.util.LinkedHashMap<>();
            JSONArray old = frozen.optJSONArray(category), current = live.optJSONArray(category);
            for (JSONArray array : new JSONArray[]{old, current}) for (int i = 0; array != null && i < array.length(); i++) {
                JSONObject row = array.optJSONObject(i);
                if (row != null) unique.put(row.optString("id", ""), row);
            }
            if ("segments".equals(category)) {
                JSONObject open = frozen.optJSONObject("current");
                if (open != null && frozen.optLong("at", 0) > open.optLong("from", 0)) unique.putIfAbsent(open.optString("id", ""),
                    new JSONObject(open.toString()).put("to", frozen.optLong("at", 0)));
            }
            JSONArray rows = new JSONArray(); for (JSONObject row : unique.values()) rows.put(row);
            merged.put(category, rows);
        }
        // Eviction floors are not user deletion. Explicit clear has its own archive tombstones.
        merged.put("clearAt", Math.min(live.optLong("clearAt", 0), frozen.optLong("clearAt", 0)))
            .put("revision", Math.max(live.optLong("revision", 0), frozen.optLong("revision", 0)))
            .put("retained", true);
        return merged;
    }

    private static long sessionTime(JSONObject s) {
        JSONArray pts = s.optJSONArray("pts");
        return pts != null && pts.length() > 0 ? pts.optJSONObject(pts.length() - 1).optLong("t", 0)
            : s.optLong("to", s.optLong("from", 0));
    }

    /** 不猜数组顺序：新段与迁移段一起按真实结束/末采样时刻保留最近记录。 */
    private static void retainNewest(JSONObject ledger) throws Exception {
        java.util.List<JSONObject> all = new ArrayList<>();
        for (String key : new String[]{"segments", "legacy"}) {
            JSONArray items = ledger.optJSONArray(key);
            for (int i = 0; items != null && i < items.length(); i++) all.add(items.optJSONObject(i));
        }
        all.sort(Comparator.comparingLong(ChargeLog::sessionTime).reversed());
        JSONArray segments = new JSONArray(), legacy = new JSONArray();
        for (int i = 0; i < all.size(); i++) {
            JSONObject item = all.get(i);
            if (sessionTime(item) < System.currentTimeMillis() - HISTORY_MS) continue;
            if (item.optJSONArray("pts") == null) segments.put(item); else legacy.put(item);
        }
        ledger.put("segments", segments).put("legacy", legacy);
    }

    private static long nextRevision(JSONObject ledger) {
        return Math.max(System.currentTimeMillis(), ledger.optLong("revision", 0) + 1);
    }

    private static void tombstone(JSONObject ledger) throws Exception {
        long at = Math.max(System.currentTimeMillis(), Math.max(ledger.optLong("clearAt", 0), ledger.optLong("at", 0)));
        ledger.put("clearAt", at).put("at", at).put("current", JSONObject.NULL)
            .put("segments", new JSONArray()).put("state", -1).put("revision", nextRevision(ledger));
        // 清理充电记录只清「哪几段是充电」，原始采样属于电量历史，由它自己的清空入口负责。
        ledger.put("legacy", new JSONArray());
    }

    /** 清除回执：只回水位与身份，不带采样点（清除后本来就该是空的）。 */
    private static String response(JSONObject ledger, NativeStore.Session session) throws Exception {
        JSONObject out = new JSONObject().put("ok", true).put("version", V2_VERSION)
            .put("vin", ledger.optString("vin", session.vin))
            .put("ownerId", ledger.optString("ownerId", session.vehicleAccountId))
            .put("ownerUid", ledger.optString("ownerUid", session.vehicleUid))
            .put("revision", ledger.optLong("revision", 0))
            .put("clearAt", ledger.optLong("clearAt", 0))
            .put("at", ledger.optLong("at", 0))
            .put("state", ledger.optInt("state", -1))
            .put("current", JSONObject.NULL)
            .put("sessions", new JSONArray());
        return out.toString();
    }

    // ---------------- 段 → 点（读取时派生） ----------------

    /**
     * 把段边界还原成桥要的 v2 形状：`{current:{id,at,pts}, sessions:[{id,ended:true,at,pts}]}`。
     *
     * 点来自统一采样表：段窗口内**确认充电**（state==1）的那些采样。
     * 空档不做任何插值，只按真实时间排；界面拿到的是"这段到底采到了什么"。
     */
    private static JSONObject hydrate(Context c, NativeStore.Session session, JSONObject ledger) {
        try {
            long clearAt = ledger.optLong("clearAt", 0);
            JSONObject current = ledger.optJSONObject("current");
            JSONArray segments = ledger.optJSONArray("segments");
            JSONArray legacy = ledger.optJSONArray("legacy");
            JSONObject out = new JSONObject().put("ok", true).put("version", V2_VERSION)
                .put("vin", ledger.optString("vin", "")).put("ownerId", ledger.optString("ownerId", ""))
                .put("ownerUid", ledger.optString("ownerUid", "")).put("revision", ledger.optLong("revision", 0))
                .put("clearAt", clearAt).put("at", ledger.optLong("at", 0)).put("state", ledger.optInt("state", -1));

            // **只读一次采样表**：解密是 Keystore/TEE 的重活，按段各读一次会把代价乘上段数
            //（12 段 = 12 次全量解密）。这里一次取到位，再在内存里按窗口切片。
            long now = System.currentTimeMillis();
            java.util.List<JSONObject> pool = new ArrayList<>();
            if (c != null) {
                JSONArray samples = BatteryHistory.chargeSamples(c, session.vin, clearAt, now);
                for (int i = 0; i < samples.length(); i++) {
                    JSONObject p = samples.optJSONObject(i);
                    if (p != null) pool.add(p); // 未知态也要进入段窗口，给下一确认点留下缺口证据。
                }
            }

            JSONArray sessions = new JSONArray();
            if (current != null) {
                long from = Math.max(clearAt, current.optLong("from", 0));
                JSONObject curve = slice(pool, Math.max(clearAt + 1, from), now);
                JSONArray pts = curve.optJSONArray("pts");
                out.put("current", curve.put("id", current.optString("id", ""))
                    .put("ended", false).put("at", pts.length() == 0 ? from : pts.optJSONObject(pts.length() - 1).optLong("t", from)));
            } else {
                out.put("current", JSONObject.NULL);
            }
            for (int i = 0; segments != null && i < segments.length(); i++) {
                JSONObject s = segments.optJSONObject(i);
                if (s == null) continue;
                long from = Math.max(clearAt, s.optLong("from", 0)), to = s.optLong("to", 0);
                if (to <= from || (!ledger.optBoolean("retained", false) && to < now - HISTORY_MS)) continue;
                JSONObject curve = slice(pool, Math.max(clearAt + 1, from), to);
                sessions.put(curve.put("id", s.optString("id", ""))
                    .put("ended", true).put("at", to));
            }
            // 旧曲线也必须遵守 clearAt，不能绕过清除水位拖累整份网页镜像。
            for (int i = 0; legacy != null && i < legacy.length(); i++) {
                JSONObject s = legacy.optJSONObject(i);
                if (s != null) {
                    JSONArray pts = new JSONArray(), source = s.optJSONArray("pts");
                    for (int n = 0; source != null && n < source.length(); n++) {
                        JSONObject p = source.optJSONObject(n);
                        if (p != null && p.optLong("t", 0) > clearAt && p.optLong("t", 0) <= now && (ledger.optBoolean("retained", false) || p.optLong("t", 0) >= now - HISTORY_MS)) pts.put(p);
                    }
                    if (pts.length() > 0) sessions.put(new JSONObject(s.toString()).put("pts", pts)
                        .put("at", pts.optJSONObject(pts.length() - 1).optLong("t", 0)));
                }
            }
            java.util.List<JSONObject> sorted = new ArrayList<>();
            for (int i = 0; i < sessions.length(); i++) sorted.add(sessions.optJSONObject(i));
            sorted.sort(Comparator.comparingLong((JSONObject item) -> item.optLong("at", 0)).reversed());
            sessions = new JSONArray(); for (JSONObject item : sorted) sessions.put(item);
            out.put("sessions", sessions);
            if (c != null) {
                JSONObject diagnostics = BatteryHistory.storageStatus(c, session.vin);
                if (diagnostics.has("degraded")) out.put("degraded", diagnostics.opt("degraded"));
                if (diagnostics.has("archived")) out.put("archived", diagnostics.opt("archived"));
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 段窗口仍最多返回末尾 600 个确认充电点，计数与边界另外返回供完整 span 回填。
     * 必须先走完真实状态序列再裁剪：未知点不是充电点，却是不能跨过去积分的证据。
     */
    private static JSONObject slice(java.util.List<JSONObject> pool, long from, long to) throws Exception {
        java.util.ArrayDeque<JSONObject> points = new java.util.ArrayDeque<>();
        int rawCount = 0;
        boolean unknownGap = false;
        for (JSONObject p : pool) {
            long t = p.optLong("t", 0);
            if (t < from || t > to) continue;
            int state = p.optInt("state", -1);
            if (state != 1) {
                // 明确停止/充满仍由账本开封段，不把上一段的 unknown 搬进重插后的新段。
                unknownGap = state < 0;
                continue;
            }
            JSONObject point = new JSONObject(p.toString());
            if (unknownGap) point.put("gap", true).put("healthGap", true).put("gapReason", "unknown-state");
            unknownGap = false;
            rawCount++;
            points.addLast(point);
            if (points.size() > MAX_POINTS) points.removeFirst();
        }
        JSONArray out = new JSONArray();
        for (JSONObject point : points) out.put(point);
        return new JSONObject().put("pts", out).put("rawCount", rawCount)
            .put("truncated", rawCount > MAX_POINTS).put("from", from).put("to", to);
    }

    private static String failure(String error) {
        return "{\"ok\":false,\"error\":\"" + error + "\"}";
    }

    /** 与充电账本的串行落盘共用锁；迁移不改变旧应用文件。 */
    static void retentionDrain(Context c) {
        synchronized (ChargeLog.class) { scheduleHistoryLocked(c); }
        if (!awaitHistory()) throw new IllegalStateException("history_busy");
        synchronized (ChargeLog.class) {
            if (activeHistoryClear != null || !pendingHistory.isEmpty()) throw new IllegalStateException("history_busy");
        }
    }

    static <T> T migrationLocked(java.util.concurrent.Callable<T> operation) throws Exception {
        synchronized (HISTORY_IO) { return operation.call(); }
    }

    static String migrationName(String ownerId, String ownerUid, String vin) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(
            new JSONArray().put(ownerId).put(ownerUid).put(vin).toString().getBytes(StandardCharsets.UTF_8));
        StringBuilder name = new StringBuilder("charge-");
        for (byte b : hash) name.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return name.append(".json").toString();
    }

    /** 将全局墓碑物化到每条迁移账本；容量驱逐与用户清空的水位都不能倒退。 */
    static JSONObject migrationFloor(File dir) throws Exception {
        long at = readFloor(dir);
        File file = new File(dir, FLOOR_FILE);
        if (!file.exists()) return new JSONObject().put("clearAt", 0).put("revision", 0);
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        AccountBackupCodec.parseStrict(text, 1024);
        JSONObject raw = new JSONObject(text);
        for (String key : new String[]{"at", "clearAll", "revision"}) {
            if (!raw.has(key)) continue;
            Object value = raw.opt(key);
            if (!(value instanceof Number)) throw new java.io.IOException("MIGRATION_CHARGE_INVALID");
            Number number = (Number) value;
            if (!Double.isFinite(number.doubleValue()) || number.longValue() < 0
                || number.doubleValue() != (double) number.longValue() || number.longValue() == Long.MAX_VALUE)
                throw new java.io.IOException("MIGRATION_CHARGE_INVALID");
        }
        long clear = Math.max(at, raw.optLong("clearAll", 0));
        return new JSONObject().put("clearAt", clear).put("revision", Math.max(clear, raw.optLong("revision", clear)));
    }

    /** 两边先通过原账本完整校验；以段 ID 去重，并保留双方较高的删除水位。 */
    static int prepareMigration(File source, File current, File output, String ownerId, String uid, JSONObject sourceFloor) throws Exception {
        JSONObject incoming = readLedger(source, false);
        if (incoming == null || !validLedger(incoming) || !uid.equals(incoming.optString("ownerUid")))
            throw new java.io.IOException("MIGRATION_CHARGE_INVALID");
        String vin = incoming.getString("vin");
        if (!source.getName().equals(migrationName(incoming.getString("ownerId"), uid, vin)))
            throw new java.io.IOException("MIGRATION_CHARGE_INVALID");
        JSONObject local = current.exists() ? readLedger(current, false) : null;
        if (current.exists() && (local == null || !validLedger(local)
            || !ownerId.equals(local.optString("ownerId")) || !uid.equals(local.optString("ownerUid"))
            || !vin.equals(local.optString("vin")))) throw new java.io.IOException("MIGRATION_CHARGE_INVALID");
        long floor = Math.max(incoming.optLong("clearAt"), local == null ? 0 : local.optLong("clearAt"));
        JSONObject localFloor = migrationFloor(current.getParentFile());
        floor = Math.max(floor, Math.max(sourceFloor.getLong("clearAt"), localFloor.getLong("clearAt")));
        long revision = Math.max(Math.max(incoming.optLong("revision"), local == null ? 0 : local.optLong("revision")),
            Math.max(sourceFloor.getLong("revision"), localFloor.getLong("revision")));
        if (revision == Long.MAX_VALUE) throw new java.io.IOException("MIGRATION_CHARGE_INVALID");
        JSONObject merged = new JSONObject((local == null ? incoming : local).toString());
        merged.put("ownerId", ownerId).put("ownerUid", uid).put("clearAt", floor)
            .put("revision", revision + 1).put("at", Math.max(floor, merged.optLong("at")));
        int count = 0;
        for (String field : new String[]{"segments", "legacy"}) {
            Map<String, JSONObject> items = new LinkedHashMap<>();
            for (JSONObject doc : new JSONObject[]{incoming, local}) {
                if (doc == null) continue;
                JSONArray rows = doc.getJSONArray(field);
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    long end = "segments".equals(field) ? row.optLong("to") : row.optLong("at");
                    if (end <= floor) continue;
                    JSONObject kept = new JSONObject(row.toString());
                    if ("segments".equals(field)) {
                        kept.put("from", Math.max(floor + 1, kept.getLong("from")));
                    } else {
                        JSONArray points = kept.getJSONArray("pts"), remaining = new JSONArray();
                        for (int j = 0; j < points.length(); j++)
                            if (points.getJSONObject(j).optLong("t") > floor) remaining.put(points.getJSONObject(j));
                        if (remaining.length() == 0) continue;
                        kept.put("pts", remaining);
                    }
                    items.put(kept.getString("id"), kept);
                }
            }
            if ("segments".equals(field)) {
                JSONObject active = incoming.optJSONObject("current");
                if (active != null && (local == null || local.optJSONObject("current") == null
                    || !active.optString("id").equals(local.getJSONObject("current").optString("id")))) {
                    long from = active.optLong("from"), to = Math.max(from, active.optLong("at", incoming.optLong("at")));
                    if (from > 0 && to > floor) items.putIfAbsent(active.getString("id"), new JSONObject(active.toString()).put("from", Math.max(from, floor + 1)).put("to", to));
                }
            }
            JSONArray result = new JSONArray();
            for (JSONObject item : items.values()) result.put(item);
            count += result.length(); merged.put(field, result);
        }
        if (local == null || (merged.optJSONObject("current") != null
            && merged.getJSONObject("current").optLong("from") <= floor))
            merged.put("current", JSONObject.NULL).put("state", -1);
        if (!validLedger(merged)) throw new java.io.IOException("MIGRATION_CHARGE_INVALID");
        byte[] bytes = merged.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_HISTORY_BYTES) throw new java.io.IOException("MIGRATION_HISTORY_LIMIT");
        try (FileOutputStream out = new FileOutputStream(output)) { out.write(bytes); out.flush(); out.getFD().sync(); }
        return count;
    }

    // ---------------- 文件读写 ----------------

    private static File historyFile(Context c, NativeStore.Session session) throws Exception {
        File dir = new File(c.getApplicationContext().getFilesDir(), HISTORY_DIR);
        if (Files.isSymbolicLink(dir.toPath()) || (dir.exists() && !dir.isDirectory())) throw new java.io.IOException("unsafe_path");
        String identity = new JSONArray().put(session.vehicleAccountId).put(session.vehicleUid).put(session.vin).toString();
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
        StringBuilder name = new StringBuilder("charge-");
        for (byte b : hash) name.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return new File(dir, name.append(".json").toString());
    }

    /**
     * 读账本。v2（带 pts 的老格式）读进来后**就地折叠并落盘**成 v3：
     * 段边界进 segments，原曲线进 legacy（有界、只在升级后第一次读取时存在）。
     *
     * 落盘是必要的：不写回的话每次启动读都要重新解析一遍完整 pts + 降采样，
     * 而且旧文件会一直停在"随时可能被读成半截"的状态。写回失败不影响本次读取
     * （内存里已经是折叠好的），下次读再试。
     *
     * 返回 null = 文件存在但读不懂（损坏/超限），调用方不能当成空账本覆盖。
     */
    private static JSONObject readLedger(File file) { return readLedger(file, true); }

    /**
     * @param persist true 时把 v2 迁移结果写回磁盘（正常读路径）；
     *                false 时不写（容量整理路径：这些文件马上就要被删，写回去纯属浪费，
     *                而且 writeLedger → trimHistory → readLedger 会形成重入）。
     */
    private static JSONObject readLedger(File file, boolean persist) { return readLedger(file, persist, false); }

    private static JSONObject readLedger(File file, boolean persist, boolean preserve) {
        if (Files.isSymbolicLink(file.toPath()) || (file.exists() && !file.isFile())) return null;
        if (!file.exists()) return new JSONObject();
        if (file.length() > MAX_HISTORY_BYTES) return null;
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192]; int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                if (out.size() > MAX_HISTORY_BYTES) return null;
            }
            JSONObject raw = new JSONObject(out.toString(StandardCharsets.UTF_8.name()));
            if (raw.optInt("version", -1) == VERSION) {
                if (!validLedger(raw)) return null;
                if (!preserve) retainNewest(raw);
                return raw;
            }
            if (raw.optInt("version", -1) != V2_VERSION) return null;
            JSONObject migrated = migrateV2(raw, preserve);
            if (migrated == null) return null;
            // 迁移结果写回：失败也不影响本次返回（调用方拿到的是可用的 v3 结构）。
            if (persist) writeLedger(file, migrated);
            return migrated;
        } catch (Exception e) { return null; }
    }

    /** v2 → v3：只保留「段」与可读的旧曲线，不再持有逐点增量副本。 */
    private static JSONObject migrateV2(JSONObject raw) { return migrateV2(raw, false); }

    private static JSONObject migrateV2(JSONObject raw, boolean preserve) {
        try {
            String vin = raw.optString("vin", ""), ownerId = raw.optString("ownerId", ""), ownerUid = raw.optString("ownerUid", "");
            if (vin.isEmpty() || ownerId.isEmpty()) return null;
            JSONArray segments = new JSONArray(), legacy = new JSONArray();
            JSONObject current = raw.optJSONObject("current");
            if (current != null) {
                // v2 的「进行中段」只有 pts 没有边界；把它的曲线当成一条**已结束**的旧曲线归档，
                // 升级后下一次充电会自然开新段。不能把它留成 current：新账本没有它的起点，
                // 而且会让「state==1 时不新开段」的判断误吞掉升级后的第一次充电。
                JSONArray pts = current.optJSONArray("pts");
                if (validSegment(current) && pts != null && pts.length() >= 2) {
                    legacy.put(boundedLegacy(current));
                }
            }
            JSONArray sessions = raw.optJSONArray("sessions");
            for (int i = 0; sessions != null && i < sessions.length(); i++) {
                JSONObject s = sessions.optJSONObject(i);
                if (!validSegment(s)) return null;
                legacy.put(boundedLegacy(s));
            }
            JSONObject migrated = new JSONObject().put("version", VERSION).put("vin", vin)
                .put("ownerId", ownerId).put("ownerUid", ownerUid)
                .put("revision", Math.max(0, raw.optLong("revision", 0)))
                .put("clearAt", Math.max(0, raw.optLong("clearAt", 0)))
                .put("at", Math.max(0, raw.optLong("at", 0)))
                // 状态归零：旧账本的 state 对应的是它自己的 current 段，迁移后已经没有那个段了。
                // 留着 1 会让升级后的第一次充电被当成"已在充电中"，白白丢掉一整段。
                .put("state", -1)
                .put("current", JSONObject.NULL).put("segments", segments).put("legacy", legacy);
            if (!preserve) retainNewest(migrated);
            return migrated;
        } catch (Exception e) { return null; }
    }

    /**
     * 旧曲线降采样到 120 点再存：它只是升级前的一次性备份，新架构的曲线都从统一表现算。
     * 不复用网页那边的 80 点是因为这里的段数更多（最多 12 段），留点形状余量。
     */
    private static JSONObject boundedLegacy(JSONObject segment) throws Exception {
        JSONArray pts = segment.optJSONArray("pts");
        JSONArray out = new JSONArray();
        if (pts != null && pts.length() > 0) {
            int limit = 120;
            if (pts.length() <= limit) {
                for (int i = 0; i < pts.length(); i++) out.put(pts.optJSONObject(i));
            } else {
                double step = (pts.length() - 1.0) / (limit - 1.0);
                for (int i = 0; i < limit; i++) out.put(pts.optJSONObject((int) Math.round(i * step)));
            }
        }
        return new JSONObject().put("id", segment.optString("id", UUID.randomUUID().toString()))
            .put("ended", true)
            .put("at", out.length() == 0 ? segment.optLong("at", 0)
                : out.optJSONObject(out.length() - 1).optLong("t", segment.optLong("at", 0)))
            .put("pts", out);
    }

    private static boolean writeLedger(File file, JSONObject ledger) {
        File dir = file.getParentFile();
        if (dir == null || Files.isSymbolicLink(dir.toPath()) || (!dir.isDirectory() && !dir.mkdirs())) return false;
        if (Files.isSymbolicLink(file.toPath()) || (file.exists() && !file.isFile())) return false;
        return atomicWrite(file, ledger);
    }

    /** Retention is bounded per vehicle, never by deleting another owner's scope. */
    private static boolean trimHistory(File dir, File keep) {
        return dir != null && !Files.isSymbolicLink(dir.toPath());
    }

    private static long readFloor(File dir) throws Exception {
        File file = new File(dir, FLOOR_FILE);
        if (!file.exists()) return 0;
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile() || file.length() > 1024) throw new java.io.IOException("invalid_floor");
        JSONObject floor = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        // 老装置写的是 v2 的 floor，仍然认；只有结构不对才当坏文件。
        int version = floor.optInt("version", 0);
        if ((version != VERSION && version != V2_VERSION) || floor.optLong("at", -1) < 0) throw new java.io.IOException("invalid_floor");
        return floor.optLong("at", 0);
    }

    // clearAll 单独保存：容量驱逐 floor 只约束空 scope，不能清掉其余仍保留作用域的当前段。
    private static long readClearAllFloor(File dir) throws Exception {
        File file = new File(dir, FLOOR_FILE);
        if (!file.exists()) return 0;
        readFloor(dir);
        JSONObject floor = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        return floor.optLong("clearAll", 0);
    }

    private static long readFloorRevision(File dir) throws Exception {
        File file = new File(dir, FLOOR_FILE);
        if (!file.exists()) return 0;
        long at = readFloor(dir);
        JSONObject floor = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        return Math.max(at, floor.optLong("revision", at));
    }

    private static boolean atomicWrite(File file, JSONObject ledger) {
        File tmp = new File(file.getPath() + ".tmp");
        if (Files.isSymbolicLink(tmp.toPath()) || (tmp.exists() && !tmp.isFile())) return false;
        byte[] bytes = ledger.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_HISTORY_BYTES) return false;
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes); out.getFD().sync();
        } catch (Exception e) { return false; }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (Exception e) { tmp.delete(); return false; }
    }

    // ---------------- 旧的估算入口（保持签名，改成读统一表） ----------------

    /** 旧的「充电采样重置」：统一表里没有可重置的估算窗口，只留一条诊断。 */
    static void startSession(Context c, String vin) {
        startSession(c, vin, c == null ? null : NativeStore.vehicleScope(c, vin, "charge-log"));
    }

    static void startSession(Context c, String vin, AppLog.Scope scope) {
        if (c == null || vin == null || vin.isEmpty()) return;
        NativeStore.journal(scope, "charge", "充电采样重置", "reset", "ok",
            NativeStore.journalVehicle(vin) + "；估算窗口改为从电量历史现算，无需重置");
    }

    static void append(Context c, String vin, int soc, double voltage, double current,
                       int chargedMin, double declaredPower, long sampleAt) {
        append(c, vin, soc, voltage, current, chargedMin, declaredPower, sampleAt,
            c == null ? null : NativeStore.vehicleScope(c, vin, "charge-log"));
    }

    /**
     * 旧的「估算样本追加」：采样已经在统一表里了，这里不再存第二份，也不再记日志——
     * 每个采样点打一条日志会把统一时间线冲掉（一天几百条"采样由电量历史统一保存"）。
     * 生产代码已不再调用（见 StatusFeed），保留签名只为旧回归与旧壳兼容。
     */
    static void append(Context c, String vin, int soc, double voltage, double current,
                       int chargedMin, double declaredPower, long sampleAt, AppLog.Scope scope) {
        // 采样落盘由 BatteryHistory 在同一个位置完成，这里刻意什么都不做。
    }

    /**
     * 按最近 60 分钟的电量增速估"还要多少分钟"。样本不足/几乎没涨就返回 -1，
     * 调用方据此改为显示"已充 X"（用户 2026-10-16 的口径）。
     *
     * ⚠️ 这个函数由 `Notify.timeText` 在 `StatusFeed.applyLocked` 里调用——**调用时身份锁已被持有**。
     * 所以它只能读 BatteryHistory 的**内存环**，绝不能碰磁盘/Keystore：
     * 2026-11-02 那次 5 秒 ANR 就是锁内做 TEE 解密。环没预热就先不给预估（退回"已充 X"），
     * 预热由 `BatteryHistory.warmRecent` 在写线程里补。
     */
    static int estimateMinutes(Context c, String vin, int soc) {
        if (c == null || vin == null || vin.isEmpty() || soc < 0 || soc >= 100) return -1;
        // warmRecent 只往写线程排一次任务（不解密、不等待），所以持锁调用也是安全的。
        BatteryHistory.warmRecent(c.getApplicationContext(), vin);
        return estimateFrom(BatteryHistory.recentLocked(CouiAccountRetention.recentKey(c, vin)), soc, System.currentTimeMillis());
    }

    /** 拟合本身是纯计算；抽出来便于回归直接喂合成采样。 */
    static int estimateFrom(java.util.List<BatteryHistory.Rec> samples, int soc, long now) {
        if (samples == null || samples.isEmpty() || soc < 0 || soc >= 100) return -1;
        // 从最新点向前找连续充电段（state==1 且间隔不超过五分钟），旧段或断档都不能跨过去拟合。
        int first = -1;
        long previousAt = 0;
        for (int i = samples.size() - 1; i >= 0; i--) {
            BatteryHistory.Rec p = samples.get(i);
            if (p.state != 1) break;
            if (p.t < now - WINDOW_MS) break;
            if (previousAt > 0 && BatteryReading.intervalMillis(p.t, previousAt) == 0) break;
            first = i;
            previousAt = p.t;
        }
        if (first < 0 || samples.size() - first < 3) return -1;
        long t0 = samples.get(first).t;
        double sx = 0, sy = 0, sxx = 0, sxy = 0;
        int n = 0;
        for (int i = first; i < samples.size(); i++) {
            BatteryHistory.Rec p = samples.get(i);
            if (p.t < now - WINDOW_MS || p.t > now) return -1;
            double x = (p.t - t0) / 60000.0;
            sx += x; sy += p.soc; sxx += x * x; sxy += x * p.soc;
            n++;
        }
        if (n < 3) return -1;
        double den = n * sxx - sx * sx;
        if (den <= 0.0001) return -1;
        double slope = (n * sxy - sx * sy) / den;   // %/分钟
        if (!Double.isFinite(slope) || slope <= 0.02) return -1;
        int min = (int) Math.round((100 - soc) / slope);
        if (min <= 0 || min > 12 * 60) return -1;
        return min;
    }

    private static boolean validPoint(JSONObject p) {
        if (p == null || p.optLong("t", 0) <= 0) return false;
        return BatteryReading.complete(p.optInt("soc", -1), BatteryReading.number(p.opt("v")),
            BatteryReading.number(p.opt("a")));
    }
}
