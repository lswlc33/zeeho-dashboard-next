package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * App 专属电量历史。
 *
 * 设计目标：后台每 60 秒记一条车况，保留 31 天，页面按 24h/3d/7d/30d 拉取统计。
 * 车机接口本身不提供历史曲线，只能由壳自己采样；没有网络/没有 token 时自然没有记录。
 *
 * 存储（files/battery/hist-<sha256(vin) 前 16 位>.bin）：
 *   [magic int]["ZBAT"][version int]
 *   之后是一串 chunk：
 *     v4（现行）  [plainLen int][compLen int][ivLen=0 int][Deflate 压缩的明文]
 *     v3 及更早  [plainLen int][compLen int][ivLen=12 int][iv 12B][AES-GCM 密文]
 *   每条记录 24 字节（v3/v4 相同）：
 *     long time / byte soc / short 电压(0.1V) / short 电流(0.1A，带符号) / short 功率(W，带符号)
 *     / byte 温度(未知=-128) / byte 充电态(0xFF未知) / byte 整机开机(0xFF未知)
 *     / int 总里程(米，0xFFFFFFFF未知) / short 已充分钟(0xFFFF未知)。
 *   v2 每条 36 字节、v1 每条 16 字节仍可读取，首次追加时原子迁移到 v4；密钥别名与文件名不变。
 *
 * ⚠️ 2026-11-04 起**不再加密**（v4 明文 + Deflate）。原因不是"省事"，是真出过事故：
 *   用户装了 Oh My Keymint 这类 Keystore 注入模块，把本包加进了它的 scoop 列表，
 *   于是本 App 拿到的密钥从系统 Keystore 那把变成了模块 TA 里的另一把。
 *   AES-GCM 校验必然失败 → 解密报 IOException → 写入 175 次全部失败、读取静默返回 0 条，
 *   用户侧看到的就是「这两天的电量记录读不到了」，而且完全看不出是密钥问题。
 *   这些数据本来就在 App 私有目录里（/data/data/<pkg>/files，非 root 读不到），
 *   加一层不可导出的密钥换来的保密性有限，却把一个纯展示用的历史曲线变成了
 *   单点故障——一旦密钥不可用就 100% 丢数据。所以现在只压缩不加密。
 *   旧 v3 密文仍可按 legacy 路径读（本文件里 decrypt 分支保留），密钥不可用时
 *   整份旧文件会被原样挪成 .legacy 归档而不是删掉，日后密钥恢复仍能找回。
 *
 * 为什么把三种量合成一张表（2026-11-03 用户要求）：
 *   - 电量曲线、充电会话、骑行叠线、容量反解读的本来就是**同一批采样**；
 *     以前电量历史存一份二进制、充电账本又存一份 JSON、估算窗口再存一份，
 *     等于同一分钟的数据写三遍、fsync 三遍，全都在 NativeStore.LOCK 里。
 *   - 现在 payload 只落一次盘，充电会话由「充电态」在读取时切段派生（见 ChargeLog），
 *     新增字段（整机开机/总里程/已充分钟）也让以后的统计不必再开 segunda 表。
 *
 * 为什么这样存：
 *   - 独立保存功率，既保留小数电流，也避免自报功率被 V×A 的量化误差覆盖；
 *   - 定点数存电压/电流而不是 double：车机本来就是 0.1 的刻度，double 的低位全是噪声，
 *     会把 Deflate 从「几乎压不动」变成「能压掉一半以上」；
 *   - 每条通过采样节奏的记录立即交串行写线程 Deflate + fsync，不再等 8 条攒满；
 *     受理不等于持久成功，进程被杀仍可能丢正在排队或写失败的记录；
 *   - **不加密**（2026-11-04 起，见上文事故说明）：数据在 App 私有目录，加密带来的
 *     唯一额外保护是可忽略的，代价却是密钥一变就永久读不出；文件名仍不含 VIN；
 *   - 31 天保留期在写入时按需重写，页面只拿到降采样后的点（最多约 360 个），不会把整月原始数据塞进 JS 桥。
 *
 * 采样节奏随车状态动态调整（见 recordGapMs）：静置 5 分钟、整车开机 1 分钟、充电 2.5 分钟。
 * 只记录 StatusFeed 传来的本次真实电池 sample（不从缓存车况补字段）。
 * 只有状态明确为 1 才是充电；未知不能假装充/放，超过五分钟的缺测区间不积分。
 */
final class BatteryHistory {

    private static final String TAG = "ZeehoWebNext";
    private static final int MAGIC = 0x5a424154;             // "ZBAT"
    /** 4 = 明文 + Deflate（现行）；3 = AES-GCM（只读，兼容旧文件）。 */
    private static final int VERSION = 4;
    /** 最后一个需要 Keystore 才能读的版本；≤ 它的块都是密文。 */
    private static final int ENCRYPTED_MAX_VERSION = 3;
    private static final int V1_REC_SIZE = 16;
    private static final int V2_REC_SIZE = 36;
    private static final int REC_SIZE = 24;
    // 实时采样逐条排队落盘；只合并重写已经持久化的前缀，不能把 FIFO 待写点提前并进去。
    // v1/v2 读取器本来允许每块最多 4096 点，256 不改格式或密钥。
    private static final int REWRITE_CHUNK_RECORDS = 256;
    // 逐点 fsync 不变；至少攒出 1024 个已持久碎块且块数能减半，才值得后台重写。
    // 失败后再新增 1024 块才重试，不能让磁盘故障把每点追加变成全量扫描。
    private static final int COMPACT_MIN_CHUNKS = 1024;
    private static final int MAX_CHUNK_RECORDS = 4096;
    private static final long RETENTION_MS = 31L * 24 * 60 * 60 * 1000;
    /**
     * 采样节奏（2026-11-03 用户定）：静置最省电；整车开机说明在骑行，电量要叠到骑行曲线，所以加密；
     * 充电要算充入电量与电池健康，也要加密。
     *
     * 状态跃迁（插枪/拔枪、开机/关机）**不按间隔等**，立刻落一条：否则一次 2 分钟的短充
     * 会被下一次「静置 5 分钟」整段吞掉，曲线看着就是断的。
     */
    private static final long GAP_IDLE_MS = 5L * 60_000L;
    private static final long GAP_POWERED_MS = 60_000L;
    private static final long GAP_CHARGING_MS = 150_000L;
    /** 轮询 tick 是 60 秒，对齐误差会把 5 分钟档拖成 6 分钟；留 10 秒余量别让曲线被拉稀。 */
    private static final long GAP_SLOP_MS = 10_000L;
    private static final long MAX_GAP_FOR_ENERGY_MS = BatteryReading.MAX_GAP_MS;
    private static final long REPORT_CACHE_MS = 60_000L;
    private static final long TRIM_GAP_MS = 24L * 60 * 60 * 1000;
    private static final long MAX_FILE_BYTES = 2L * 1024 * 1024;
    private static final String KEY_ALIAS = "zeeho_battery_history_v1";

    private static final Object LOCK = new Object();
    /**
     * 单线程串行写盘：加密与 fsync 只在这里，绝不在任何身份锁里做。
     * 电池历史是纯展示数据，写慢一点没关系；卡住 UI 才是致命的。
     */
    // 所有待写块（含正在写的一块）共用有界 FIFO；失败不摘除，不让同 VIN 新块越过它。
    private static final int MAX_PENDING_RECORDS = 4096;
    private static final long MAX_READ_BYTES = 8L * 1024 * 1024;
    private static final int MAX_READ_RECORDS = 100_000;
    private static final int MAX_SPAN_POINTS = 8192;
    private static final Object IO_LOCK = new Object();
    private static final java.util.concurrent.ThreadPoolExecutor WRITER =
        new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(16), work -> {
                Thread t = new Thread(work, "battery-history-write"); t.setDaemon(true); return t;
            }, new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    private static boolean pumpQueued;
    private static long generation;
    static long generation() { synchronized (LOCK) { return generation; } }
    private static int queuedRecordsLocked() {
        int count = pendingCount;
        for (PendingBlock block : stalledBlocks) count += block.count;
        if (activeClear != null) for (PendingBlock block : activeClear.blocks) count += block.count;
        return count;
    }
    private static ClearBackup activeClear;
    private static final class ClearBackup {
        final List<PendingBlock> blocks = new ArrayList<>();
        final java.util.Set<String> removedLive = new java.util.HashSet<>();
        final java.util.Set<String> failedScopes = new java.util.HashSet<>();
        boolean scanned;
        final AppLog.Scope scope;
        ClearBackup(AppLog.Scope scope) { this.scope = scope; }
    }
    private static String pendingVin = "";
    private static MonitorIdentity.VehicleTicket pendingTicket;
    private static HistoryClear.Mark pendingClear;
    private static ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private static int pendingCount;
    // 只在内存保存提交时的日志身份；后台 flush 不得按届时当前账号重新归属旧点。
    private static final List<AppLog.Scope> pendingScopes = new ArrayList<>();
    /**
     * 换车时旧尾块写失败，就先挂在这里继续重试；不能因为它挡住新车的数据，
     * 也不能把旧点写进新车（VIN 串车比丢几个点严重得多）。
     */
    private static final List<PendingBlock> stalledBlocks = new ArrayList<>();
    private static final class Watermark {
        long at, trim; int state = -1, powered = -1;
    }
    private static final java.util.Map<String, Watermark> watermarks = new java.util.HashMap<>();
    private static long lastRecordAt;
    private static long lastTrimAt;
    /** 上一条已接受样本的充电态/整车开机，用来识别跃迁（见 wanted）。 */
    private static int lastState = -1;
    private static int lastPowered = -1;
    /** 切 VIN 后还没读到持久化水位；读要解密，所以留到锁外做（见 record）。 */
    private static boolean needWatermark;
    /** 待整理的车：只登记，真正的 rewrite 排在本轮写之后（见 maybeTrimLocked）。 */
    private static String pendingTrimVin = "";
    private static AppLog.Scope pendingTrimScope;
    private static SecretKey key;

    private static String cacheVin = "";
    private static String cacheRange = "";
    private static String cacheJson = "";
    private static long cacheAt;

    /**
     * 最近采样的内存环，只服务「还要充多久」这一个高频调用。
     *
     * 通知构建路径（Notify.timeText ← StatusFeed.applyLocked）是**持身份锁**调进来的，
     * 那里一旦解密历史就又是一次 ANR。所以估算只读这份环：record() 时顺手写进内存，
     * 进程重启后第一轮估算退回「已充 X」，等后台预热把环填上再恢复。
     */
    private static final int RECENT_CAP = 128;
    private static final List<Rec> RECENT = new ArrayList<>();
    private static String recentVin = "";
    /** 预热只做一次；失败也不重排，避免每轮 tick 都去解密。 */
    private static boolean recentWarmRequested;

    // 「某个时间窗里的原始采样」缓存：单次行程的速度曲线要叠一条电量线，
    // 每点开一段行程就查一次 31 天历史（还要解密全部 chunk）太贵，所以按 (vin, from, to) 短缓存。
    // 只缓存最近一次被问到的窗口：用户在同一段行程里来回折叠/展开时够用，跨行程自然会换窗口。
    private static String spanVin = "";
    private static long spanFrom = -1;
    private static long spanTo = -1;
    private static String spanJson = "";
    private static long spanAt;

    private BatteryHistory() {
    }

    /** 只消费本次电池样本；不能用合并后的 s 给缺字段的 partial 响应补齐。 */
    static void record(Context context, String vin, NativeStore.Status s, JSONObject j) {
        record(context, vin, s, j, context == null ? null : NativeStore.vehicleScope(context, vin, "battery-history"));
    }

    static void record(Context context, String vin, NativeStore.Status s, JSONObject j, AppLog.Scope scope) {
        if (context == null || j == null || vin == null || vin.isEmpty()) return;
        String key = CouiAccountRetention.vehicleKey(context, vin);
        if (key != null) recordScoped(context, key, s, j, scope, null);
    }

    static void record(Context context, MonitorIdentity.VehicleTicket ticket, NativeStore.Status s, JSONObject j, AppLog.Scope scope) {
        MonitorIdentity.commitIfAuthorized(context, ticket, () -> recordScoped(context, ticket.vehicleKey, s, j, scope, ticket));
    }

    private static void recordScoped(Context context, String vin, NativeStore.Status s, JSONObject j, AppLog.Scope scope, MonitorIdentity.VehicleTicket ticket) {
        JSONObject sample = j.optJSONObject("sample");
        long t = j.optLong("batteryAt", 0);
        HistoryClear.Mark clear = HistoryClear.capture(context, vin, j.optLong("batteryRequestAt", t), t);
        if (clear == null) return;
        if (sample == null || t <= 0 || t > System.currentTimeMillis()
            || sample.optLong("batteryAt", 0) != t) return;
        double rawSoc = number(sample, "soc");
        if (!Double.isFinite(rawSoc) || rawSoc < 0 || rawSoc > 100) return;
        int soc = (int) Math.round(rawSoc);
        double v = BatteryReading.voltage(sample.opt("voltage"));
        double a = number(sample, "current");
        if (!BatteryReading.complete(soc, v, a)) return;
        // sample.power/current 已走 MODEL 规则；真实 0 不能再被当「未自报」重算成别的值。
        double w = number(sample, "power");
        if (!Double.isFinite(w)) return;
        long vehicleAt = j.optLong("vehicleAt", 0);
        int state = -1;
        // 新协议已由 StatusFeed 重验来源；电池自己的码不需home时钟，旧协议仍只认同轮两域。
        String source = sample.optString("chargeSource", "");
        boolean batteryOwned = "battery".equals(source) && sample.opt("chargeCode") instanceof String
            && !sample.optString("chargeCode", "").trim().isEmpty();
        boolean vehicleOwned = (source.isEmpty() || "vehicle".equals(source)) && vehicleAt > 0
            && sample.optLong("vehicleAt", 0) == vehicleAt && Math.abs(vehicleAt - t) <= 90_000L;
        if (batteryOwned || vehicleOwned) {
            state = sample.optInt("charging", -1);
            if (state < 0 || state > 2) state = -1;
            if (!source.isEmpty() && (!(sample.opt("chargeCode") instanceof String)
                || sample.optString("chargeCode", "").trim().isEmpty()
                || "1".equals(sample.optString("chargeCode", "").trim()) != (state == 1))) state = -1;
        }
        // 整车开机 = headLockState 未锁（见下），只有本轮 vehicle 域真被接受才可信。
        int powered = powered(s, state);
        // 总里程与已充时长只用于事后对账，取不到就标记未知，绝不拿缓存值补齐。
        int odo = s != null ? s.totalMile : -1;
        int chargedMin = j.optInt("chargedMin", -1);
        // A missing value belongs to this accepted sample, never to the cached prior session.
        // ⚠️ 2026-11-02 真机 ANR 实证：这里的加密与磁盘 IO 绝不能在本方法的临界区里做。
        // 调用方（StatusFeed.applyLocked）本身已经持有 NativeStore.LOCK，而 Keystore 的
        // AES-GCM 在 K90 上走 keymint TEE，单次可占满一核（内核态为主）。一旦在锁里加密，
        // UI 线程与 JS 同步桥同时等锁 → 输入事件 5 秒发不下去 = 用户说的「点一下整个卡住」。
        // 所以临界区只做内存记账，加密/落盘一律交给 WRITER 在锁外串行执行。
        Context c = context.getApplicationContext();
        synchronized (LOCK) {
            // A clear may have won after capture while this admission waited for LOCK.
            // Recheck inside the same memory boundary clear uses before adding recent/FIFO.
            if (!HistoryClear.commit(context, clear, () -> { })) return;
            if (!pendingVin.equals(vin)) {
                drainPendingLocked(c);
                pendingVin = vin;
                Watermark mark = watermarks.computeIfAbsent(vin, ignored -> new Watermark());
                lastRecordAt = mark.at; lastTrimAt = mark.trim;
                lastState = mark.state; lastPowered = mark.powered;
            }
            pendingTicket = ticket; pendingClear = clear;
            if (!wanted(t, state, powered)) return;
            if (queuedRecordsLocked() >= MAX_PENDING_RECORDS) {
                schedulePumpLocked(c);
                NativeStore.journal(scope, "battery", "电池历史队列已满", "rejected", "err",
                    "保留已有未落盘采样，未接受本次样本");
                return;
            }
            byte[] rec = encode(t, v, a, w, soc, -128, state, powered, odo, chargedMin);
            pending.write(rec, 0, rec.length);
            pendingCount++;
            if (scope != null) pendingScopes.add(scope);
            rememberRecentLocked(vin, new Rec(t, v, a, w, soc, -128, state, powered, odo, chargedMin));
            lastRecordAt = t;
            lastState = state;
            lastPowered = powered;
            invalidateCachesLocked();
            // 充电 150 秒一条，等 8 条会留下近 20 分钟的易失窗口。只改变排队时机，
            // 不改变采样节奏；同 VIN 失败块仍在前面，压缩/fsync 仍只由锁外 worker 做。
            drainPendingLocked(c);
            maybeTrimLocked(c, System.currentTimeMillis(), scope);
            Watermark mark = watermarks.computeIfAbsent(vin, ignored -> new Watermark());
            mark.at = lastRecordAt; mark.trim = lastTrimAt; mark.state = lastState; mark.powered = lastPowered;
        }
        NativeStore.journal(scope, "battery", "电池样本", "accepted", "info",
            NativeStore.journalVehicle(vin) + "；sampleAt=" + t + "；soc=" + soc + "；voltage=" + v
                + "；current=" + a + "；power=" + w + "；charging=" + state + "；powered=" + powered
                + "；已受理并排队，持久成功以 flushed 回执为准");
    }

    /**
     * 这一条该不该收（调用方持 LOCK）。
     *
     * 三档节奏之外还有一条硬规则：**状态跃迁立刻收**。充电从无到有、从有到无，
     * 整车开机/关机翻面，都必须留下精确的那一条——否则充电会话的起止就只能靠
     * 「上一个 5 分钟点」近似，短充会被整段吞掉，充电时长与充入电量也会跟着偏。
     */
    private static boolean wanted(long t, int state, int powered) {
        if (t <= lastRecordAt) return false;
        if (lastRecordAt <= 0) return true;                       // 这台车的第一条
        boolean edge = (state != lastState && (state >= 0 || lastState >= 0))
            || (powered != lastPowered && powered >= 0 && lastPowered >= 0);
        return edge || t - lastRecordAt >= recordGapMs(state, powered) - GAP_SLOP_MS;
    }

    /** 三档节奏：充电 2.5 分钟 > 开机 1 分钟 > 静置 5 分钟（充电最费电也最需要精度）。 */
    private static long recordGapMs(int state, int powered) {
        if (state == 1 || state == 2) return GAP_CHARGING_MS;
        if (powered == 1 || powered < 0 || state < 0) return GAP_POWERED_MS;
        return GAP_IDLE_MS;
    }

    /**
     * 整车是否开机。`headLockState` 的语义是「整车开机/关机」而不是龙头锁：
     * 1 = 已锁/关机、0 = 已开机（2026-10-30 真机对照：远程开机后它从 1 翻到 0）。
     * `NativeStore.Status.lock` 就是它，-1 表示这一轮没拿到，不能猜成「开机」。
     * 充电时整车一定通着电，即使锁车状态没更新也按开机算——那样电量采样才够密。
     */
    private static int powered(NativeStore.Status s, int state) {
        if (state == 1 || state == 2) return 1;
        if (s == null) return -1;
        return s.lock == 0 ? 1 : s.lock == 1 ? 0 : -1;
    }

    private static void invalidateCachesLocked() {
        cacheAt = 0;
        spanAt = 0;
    }

    /** 换车要连内存环一起换：旧车的点绝不能混进新车的充电增速。 */
    private static void rememberRecentLocked(String vin, Rec r) {
        if (!vin.equals(recentVin)) {
            recentVin = vin;
            RECENT.clear();
            recentWarmRequested = false;
        }
        RECENT.add(r);
        while (RECENT.size() > RECENT_CAP) RECENT.remove(0);
    }

    /**
     * 最近采样的副本（只含当前 VIN）。调用方**持锁**可以直接用；
     * 估算路径就靠它避免在身份锁里解密。
     */
    static List<Rec> recentLocked(String vin) {
        synchronized (LOCK) {
            if (vin == null || !vin.equals(recentVin)) return new ArrayList<>();
            return new ArrayList<>(RECENT);
        }
    }

    /**
     * 进程刚起来时内存环是空的，通知里的"预计充满"会暂时失踪。
     * 这里在**后台线程**把最近 65 分钟的真实采样解密出来塞进环（有闸门，只跑一次）。
     * 绝不能在持有身份锁的线程调用——那是这次 ANR 的同一条路。
     */
    static void warmRecent(Context c, String requestedVin) {
        final String vin = c == null ? null : CouiAccountRetention.vehicleKey(c, requestedVin);
        if (c == null || vin == null || vin.isEmpty()) return;
        synchronized (LOCK) {
            if (recentWarmRequested || (vin.equals(recentVin) && !RECENT.isEmpty())) return;
            recentWarmRequested = true;
        }
        final Context app = c.getApplicationContext();
        final long warmGeneration = generation();
        try {
            WRITER.execute(() -> {
                try {
                    long now = System.currentTimeMillis();
                    List<Rec> all = readAll(fileFor(app, vin));
                    List<Rec> keep = new ArrayList<>();
                    for (Rec r : all) if (r.t >= now - 65 * 60_000L) keep.add(r);
                    synchronized (LOCK) {
                        if (warmGeneration != generation) return;
                        if (!vin.equals(recentVin) && !recentVin.isEmpty()) return;   // 期间换车：不覆盖新车
                        // 期间已经攒到实时样本（record 写过环）就不要用磁盘内容覆盖它：
                        // 磁盘可能比内存旧，甚至刚被清空（用户清了历史），覆盖等于把新点丢了。
                        if (vin.equals(recentVin) && !RECENT.isEmpty()) return;
                        recentVin = vin;
                        RECENT.clear();
                        RECENT.addAll(keep);
                        int extra = RECENT.size() - RECENT_CAP;
                        if (extra > 0) RECENT.subList(0, extra).clear();
                    }
                } catch (Exception e) {
                    Log.w(TAG, "battery recent warm failed", e);
                }
            });
        } catch (Throwable rejected) {
            Log.w(TAG, "battery recent warm rejected", rejected);
        }
    }

    /**
     * 页面退到后台/任务结束时再次催交尾块与失败 FIFO。
     * 普通采样已逐条异步排队；这里只是补充机会，不能依赖强杀时一定收到生命周期回调。
     *
     * 生命周期收尾可以等一小会儿（进程马上要回收，数据不能丢），但**绝不为此在主线程加密**：
     * 主线程调用只排队不等待，后台线程才等写入落地。
     */
    static void flush(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        // ⚠️ **旧失败块必须先重试**（2026-11-04 审查）：
        // 以前先出新尾块，写线程落盘后再重试旧块；而旧块落盘前会按磁盘末点裁一次
        // （trimAlreadyPersisted），发现"我已经比磁盘尾点旧"就整块当已存丢掉——
        // 实际那条从没写成功，故障恢复后中间那段数据永久缺失（探针：接受 3 点、磁盘只剩 2 点）。
        // 排队顺序就是写线程的执行顺序，所以把旧块排到前面，它的裁剪基准才不会被新块污染。
        retryStalled(app);
        synchronized (LOCK) {
            flushPendingLocked(app);
        }
        if (!onMainThread()) awaitWrites(3000);
    }

    /** 主线程判定抽出来：纯 JVM 回归测试没有 android.os.Looper，不能硬写。 */
    private static boolean onMainThread() {
        try {
            Class<?> looper = Class.forName("android.os.Looper");
            Object mine = looper.getMethod("myLooper").invoke(null);
            Object main = looper.getMethod("getMainLooper").invoke(null);
            return mine != null && mine == main;
        } catch (Throwable unavailable) {
            return false;   // 桌面 JVM/单测：按后台线程处理（等待是安全的）
        }
    }

    /** 清除推进世代；删除排在同一写队列，超时返回 busy 而不是假成功。归档另行显式清理。 */
    static void clearStored(Context c) throws IOException {
        HistoryClear.advance(c, null);
        CouiBatteryTelemetryStore.clearAll(c);
        CouiAccountRetention.clearCategory(c, "batteryHistory");
        final java.util.concurrent.Future<?> clear;
        AppLog.Scope scope = NativeStore.journalScope(c, NativeStore.snapshot(c), "battery-history");
        synchronized (LOCK) {
            if (activeClear != null) throw new IOException("history_busy");
            final ClearBackup backup = new ClearBackup(scope);
            backup.blocks.addAll(stalledBlocks);
            if (!pendingVin.isEmpty() && pendingCount > 0) backup.blocks.add(new PendingBlock(pendingVin,
                pending.toByteArray(), pendingCount, new ArrayList<>(pendingScopes), generation));
            try {
                clear = WRITER.submit(() -> finishClear(c, backup));
            } catch (java.util.concurrent.RejectedExecutionException full) { throw new IOException("history_busy", full); }
            // 备份不被读取/泵处理，但计入总预算。旧任务立即失效，busy 也不能提前复活。
            activeClear = backup;
            generation++;
            watermarks.clear();
            pending.reset(); pendingCount = 0; pendingVin = ""; lastRecordAt = 0; lastTrimAt = 0;
            pendingScopes.clear(); stalledBlocks.clear();
            RECENT.clear(); recentVin = ""; recentWarmRequested = false;
            lastState = -1; lastPowered = -1;
            pendingTrimVin = ""; pendingTrimScope = null;
            cacheVin = ""; cacheRange = ""; cacheJson = "";
            spanVin = ""; spanFrom = -1; spanTo = -1; spanJson = "";
            invalidateCachesLocked();
        }
        try { clear.get(5, java.util.concurrent.TimeUnit.SECONDS); }
        catch (java.util.concurrent.TimeoutException timeout) { throw new IOException("history_busy", timeout); }
        catch (Exception failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof java.io.UncheckedIOException) throw ((java.io.UncheckedIOException) cause).getCause();
            throw new IOException("history_clear_failed", failure);
        }
    }

    static void clearScope(Context c, MonitorIdentity.VehicleTicket ticket) throws IOException {
        String key = ticket.vehicleKey;
        HistoryClear.advance(c, key);
        NativeStore.Session owner = MonitorIdentity.session(ticket);
        CouiBatteryTelemetryStore.clearScope(c, key, owner.vehicleAccountId, owner.vin);
        CouiAccountRetention.clearScope(c, key, "batteryHistory");
        synchronized (IO_LOCK) {
            synchronized (LOCK) {
                stalledBlocks.removeIf(block -> block.vin.equals(key));
                watermarks.remove(key);
                if (key.equals(recentVin)) { RECENT.clear(); recentVin=""; recentWarmRequested=false; }
                if (pendingVin.equals(key)) {
                    pending.reset(); pendingCount=0; pendingScopes.clear(); pendingVin="";
                    lastRecordAt=0; lastTrimAt=0; lastState=-1; lastPowered=-1;
                }
                invalidateCachesLocked();
            }
            File file = fileFor(c,key);
            if (file.exists() && !file.delete()) throw new IOException("history_clear_failed");
            TAILS.remove(file.getPath());
        }
    }

    private static void finishClear(Context c, ClearBackup backup) {
        IOException failure = null;
        int restored = 0, discarded = 0;
        synchronized (IO_LOCK) {
            try { deleteLiveForClear(c, backup); }
            catch (IOException error) { failure = error; }
            synchronized (LOCK) {
                List<PendingBlock> old = new ArrayList<>();
                for (PendingBlock block : backup.blocks) {
                    String name = "hist-" + sha(block.vin).substring(0, 16) + ".bin";
                    // 已成功删除 live 的作用域永远不恢复；未删作用域失败时恢复其原受理顺序。
                    if (failure == null || backup.removedLive.contains(name)
                        || (backup.scanned && !backup.failedScopes.contains(name))) discarded += block.count;
                    else {
                        old.add(new PendingBlock(block.vin, block.plain, block.count, block.scopes, generation, block.ticket, block.clear));
                        restored += block.count;
                    }
                }
                old.addAll(stalledBlocks); stalledBlocks.clear(); stalledBlocks.addAll(old);
                if (activeClear == backup) activeClear = null;
                invalidateCachesLocked();
                // 失败后恢复只排一次，写失败仍有界留队列；之后新点不能越过恢复的旧块。
                schedulePumpLocked(c);
            }
            TAILS.clear();
        }
        NativeStore.journal(backup.scope, "battery", "清除电池历史", failure == null ? "reset" : "reset_partial",
            failure == null ? "ok" : "err", "已删除作用域=" + backup.removedLive.size()
                + "；已取消旧采样=" + discarded + "；未删作用域恢复待写=" + restored
                + "；失败不等于没有改变，救援归档保留");
        if (failure != null) throw new java.io.UncheckedIOException(new IOException(
            backup.removedLive.isEmpty() ? "history_clear_failed" : "history_clear_partial", failure));
    }

    private static void deleteLiveForClear(Context c, ClearBackup backup) throws IOException {
        File dir = new File(c.getFilesDir(), "battery");
        if (Files.isSymbolicLink(dir.toPath())) throw new IOException("unsafe_path");
        File[] files = dir.listFiles();
        if (dir.exists() && files == null) throw new IOException("unreadable_directory");
        IOException failure = null;
        if (files != null) for (File file : files) {
            if (!file.getName().matches("hist-[0-9a-f]{16}\\.bin(?:\\.tmp)?")) continue;
            try {
                if (Files.isSymbolicLink(file.toPath()) || !file.isFile()) throw new IOException("unsafe_path");
                Files.delete(file.toPath());
                if (file.getName().endsWith(".bin")) backup.removedLive.add(file.getName());
            } catch (IOException error) {
                String name = file.getName();
                backup.failedScopes.add(name.endsWith(".tmp") ? name.substring(0, name.length() - 4) : name);
                failure = error;
            }
        }
        backup.scanned = true;
        if (failure != null) throw failure;
    }

    private static boolean archiveName(String name) {
        return name.matches("hist-[0-9a-f]{16}\\.bin\\.legacy-v[1-4]-[A-Za-z0-9-]+\\.bin");
    }

    private static void deleteStored(Context c, boolean archives) throws IOException {
        File dir = new File(c.getFilesDir(), "battery");
        if (Files.isSymbolicLink(dir.toPath())) throw new IOException("unsafe_path");
        File[] files = dir.listFiles();
        if (dir.exists() && files == null) throw new IOException("unreadable_directory");
        if (files != null) for (File file : files) {
            boolean selected = archives ? archiveName(file.getName())
                : file.getName().matches("hist-[0-9a-f]{16}\\.bin(?:\\.tmp)?");
            if (!selected) continue;
            if (Files.isSymbolicLink(file.toPath()) || !file.isFile()) throw new IOException("unsafe_path");
            Files.delete(file.toPath());
        }
        TAILS.clear();
    }

    /** 唯一救援材料不自动删除；只供用户单独确认的归档清理类别调用。 */
    static void clearArchives(Context c) throws IOException {
        synchronized (IO_LOCK) { deleteStored(c, true); }
        synchronized (LOCK) { invalidateCachesLocked(); }
    }

    static void visitArchives(Context c, java.util.function.Consumer<File> visitor) {
        File dir = new File(c.getFilesDir(), "battery");
        File[] files = dir.listFiles();
        if (files != null) for (File file : files) if (archiveName(file.getName())) visitor.accept(file);
    }

    static void visitStored(Context c, java.util.function.Consumer<File> visitor) {
        File[] files = new File(c.getFilesDir(), "battery").listFiles();
        if (files != null) for (File file : files)
            if (!archiveName(file.getName())) visitor.accept(file);
    }

    /**
     * 把某台车最近一段的**原始采样**取出来（已按时间升序，已合并内存尾块与写失败挂起块）。
     * 这是 `ChargeLog` 派生充电会话的唯一数据源：两张表合并之后，
     * 充电曲线不再自己存一份点，而是从同一批电量采样里按「充电态」切段。
     */
    private static final Map<String, String> READ_STATUS = new LinkedHashMap<>();
    static JSONObject storageStatus(Context c, String vin) {
        String key = CouiAccountRetention.vehicleKey(c, vin);
        return key == null ? new JSONObject() : storageStatusScoped(c, key);
    }

    private static JSONObject storageStatusScoped(Context c, String vin) {
        JSONObject out = new JSONObject();
        try {
            synchronized (LOCK) {
                String status = READ_STATUS.get(vin);
                if (status != null) out.put("degraded", status);
            }
            int count = archivedCount(fileFor(c, vin));
            if (count > 0) out.put("archived", count);
        } catch (Exception ignored) { }
        return out;
    }

    private static List<Rec> unique(List<Rec> all) {
        java.util.TreeMap<Long, Rec> points = new java.util.TreeMap<>();
        for (Rec r : all) points.put(r.t, r);
        return new ArrayList<>(points.values());
    }

    private static List<Rec> samplesFor(Context c, String vin) {
        final long readGeneration = generation();
        retryStalled(c);
        if (!awaitWrites(5000)) throw new IllegalStateException("history_busy");
        List<byte[]> tails = new ArrayList<>();
        List<Rec> all;
        synchronized (IO_LOCK) {
            synchronized (LOCK) {
                if (vin.equals(pendingVin) && pendingCount > 0) tails.add(pending.toByteArray());
                for (PendingBlock block : stalledBlocks) if (vin.equals(block.vin)) tails.add(block.plain);
            }
            ReadResult result = readAllStatus(fileFor(c, vin));
            all = result.records;
            for (File frozen : CouiAccountRetention.frozenFiles(c, vin, "batteryHistory")) {
                ReadResult retained = readAllStatus(frozen);
                all.addAll(retained.records);
                if (result.degraded == null && retained.degraded != null) result = new ReadResult(all, retained.degraded);
            }
            synchronized (LOCK) {
                if (readGeneration != generation) throw new IllegalStateException("history_cleared");
                if (result.degraded == null) READ_STATUS.remove(vin); else READ_STATUS.put(vin, result.degraded);
                while (READ_STATUS.size() > 16) READ_STATUS.remove(READ_STATUS.keySet().iterator().next());
            }
        }
        for (byte[] tail : tails) all.addAll(decodeAll(tail));
        return unique(all);
    }

    /**
     * 供充电账本用的原始采样视图，保留全部状态并带上已充时长。
     * 未知态不参与开/封段，但读取侧必须用它留下缺口证据，不能过滤后把两端伪装连续。
     */
    static JSONArray chargeSamples(Context c, String vin, long from, long to) {
        JSONArray out = new JSONArray();
        if (c == null || vin == null || vin.isEmpty() || to <= from) return out;
        vin = CouiAccountRetention.vehicleKey(c, vin);
        if (vin == null) return out;
        for (Rec r : samplesFor(c.getApplicationContext(), vin)) {
            if (r.t < from || r.t > to) continue;
            try {
                out.put(point(r));
            } catch (Exception ignored) { }
        }
        return out;
    }

    static String report(Context context, String vin, String range) {
        vin = context == null ? null : CouiAccountRetention.vehicleKey(context, vin);
        if (context == null || vin == null || vin.isEmpty()) {
            return emptyReport(range);
        }
        Context c = context.getApplicationContext();
        String r = normalizeRange(range);
        synchronized (LOCK) {
            if (r.equals(cacheRange) && vin.equals(cacheVin) && cacheAt > 0
                && System.currentTimeMillis() - cacheAt < REPORT_CACHE_MS) return cacheJson;
        }
        final long readGeneration = generation();
        String json;
        try {
            List<Rec> all = samplesFor(c, vin);
            JSONObject status = storageStatusScoped(c, vin);
            json = buildReport(all, r, System.currentTimeMillis(), status.optString("degraded", null),
                status.optInt("archived", 0), CouiAccountRetention.frozenFiles(c, vin, "batteryHistory").length > 0);
        } catch (IllegalStateException busy) { return "{\"ok\":false,\"error\":\"history_busy\"}"; }
        synchronized (LOCK) {
            if (readGeneration != generation) return "{\"ok\":false,\"error\":\"history_cleared\"}";
            if (vin.equals(pendingVin) || pendingVin.isEmpty()) {
                cacheVin = vin; cacheRange = r; cacheJson = json; cacheAt = System.currentTimeMillis();
            }
        }
        return json;
    }

    /**
     * OCV 估算用的有界原始采样；超过上限时均匀取点，不偏向静置而抹掉动态反证。
     * 数组顺序固定为 [t, soc, v, a, state, powered]；截断报告不能证明连续静置。
     */
    static String ocvReport(Context context, String vin) {
        if (context == null || vin == null || vin.isEmpty()) return ocvFailure("history_unavailable");
        vin = CouiAccountRetention.vehicleKey(context, vin);
        if (vin == null) return ocvFailure("account_verification_required");
        final long readGeneration = generation();
        try {
            Context c = context.getApplicationContext();
            List<Rec> all = samplesFor(c, vin);
            JSONObject status = storageStatusScoped(c, vin);
            boolean hasRetained = CouiAccountRetention.frozenFiles(c, vin, "batteryHistory").length > 0;
            long now = System.currentTimeMillis();
            List<Rec> retained = new ArrayList<>();
            for (Rec r : all) if ((hasRetained || r.t >= now - RETENTION_MS) && r.t <= now) retained.add(r);
            final int limit = 6000;
            List<Rec> selected = retained;
            if (retained.size() > limit) {
                selected = new ArrayList<>(limit);
                for (int i = 0; i < limit; i++) {
                    int index = (int) ((long) i * (retained.size() - 1) / (limit - 1));
                    selected.add(retained.get(index));
                }
            }
            boolean truncated = selected.size() < retained.size();
            long from = retained.isEmpty() ? 0 : retained.get(0).t;
            long to = retained.isEmpty() ? 0 : retained.get(retained.size() - 1).t;
            int archived = status.optInt("archived", 0);
            String degraded = status.optString("degraded", "");
            // 只剩救援归档时不能称「从未采样」；仍保留归档计数，不读旧档或删除原件。
            if (degraded.isEmpty() && retained.isEmpty() && archived > 0) degraded = "archived_history";
            JSONObject metadata = new JSONObject().put("from", from).put("to", to).put("count", retained.size())
                .put("returnedCount", selected.size()).put("truncated", truncated)
                .put("samplingStrategy", truncated ? "uniform" : "raw")
                .put("staticInferenceAllowed", !truncated && degraded.isEmpty()).put("archived", archived);
            JSONObject root = new JSONObject().put("ok", true).put("from", from).put("to", to)
                .put("count", retained.size()).put("returnedCount", selected.size()).put("truncated", truncated)
                .put("archived", archived).put("metadata", metadata);
            if (!degraded.isEmpty()) {
                root.put("degraded", degraded);
                metadata.put("degraded", degraded);
            }
            JSONArray samples = new JSONArray();
            for (Rec r : selected) samples.put(new JSONArray().put(r.t).put(r.soc).put(r.v)
                .put(r.a).put(r.state).put(r.powered));
            root.put("samples", samples);
            synchronized (LOCK) {
                if (readGeneration != generation) return ocvFailure("history_cleared");
            }
            return root.toString();
        } catch (IllegalStateException failure) {
            return ocvFailure("history_cleared".equals(failure.getMessage()) ? "history_cleared" : "history_busy");
        } catch (Exception failure) { return ocvFailure("history_read_failed"); }
    }

    private static String ocvFailure(String error) {
        return "{\"ok\":false,\"error\":\"" + error + "\"}";
    }

    /**
     * 某个时间窗里的**原始采样**（不降采样）：单次行程的速度曲线上要叠一条同时间轴的电量线。
     * 与 report 的区别：report 是按 24h/3d/7d/30d 分桶给"看形状"的曲线，这里要的是
     * "这段行程覆盖的那几分钟/几十分钟里，车机到底记过哪几个点"，所以一条不抽。
     *
     * 返回 { ok, from, to, points:[{t,soc,v,a,w}], count }。
     * 时间窗由调用方按行程起止给（必要余量也由调用方决定），
     * 窗口外的点不返回；没有记录就是空数组，绝不拿相邻行程或充电时的读数冒充。
     */
    static String spanReport(Context context, String vin, long from, long to) {
        if (context == null || vin == null || vin.isEmpty() || to <= from) {
            return emptySpan(from, to);
        }
        vin = CouiAccountRetention.vehicleKey(context, vin);
        if (vin == null) return emptySpan(from, to);
        boolean hasRetained = CouiAccountRetention.frozenFiles(context, vin, "batteryHistory").length > 0;
        // 上限 31 天：调用方传错一个秒/毫秒混用的值就会问出一整年的窗口，
        // 那样解密+序列化都在主线程上白跑一趟（JS 桥是同步的）。
        if (!hasRetained && to > RETENTION_MS && from < to - RETENTION_MS) from = to - RETENTION_MS;
        Context c = context.getApplicationContext();
        final long readGeneration = generation();
        List<Rec> all;
        try { all = samplesFor(c, vin); }
        catch (IllegalStateException busy) { return "{\"ok\":false,\"error\":\"history_busy\"}"; }
        long now = System.currentTimeMillis();
        List<Rec> hit = new ArrayList<>();
        for (Rec r : all) {
            // 桥调用方已决定时间窗；这里再放宽会串入相邻行程/充电记录。
            if (r.t >= from && r.t <= to && (hasRetained || r.t >= now - RETENTION_MS) && r.t <= now) hit.add(r);
        }
        String json = spanJson(hit, from, to);
        synchronized (LOCK) {
            if (readGeneration != generation) return "{\"ok\":false,\"error\":\"history_cleared\"}";
            if (vin.equals(pendingVin) || pendingVin.isEmpty()) {
                spanVin = vin;
                spanFrom = from;
                spanTo = to;
                spanJson = json;
                spanAt = System.currentTimeMillis();
            }
        }
        return json;
    }

    private static String spanJson(List<Rec> list, long from, long to) {
        JSONObject root = new JSONObject();
        try {
            root.put("ok", true);
            root.put("from", from);
            root.put("to", to);
            root.put("count", Math.min(list.size(), MAX_SPAN_POINTS));
            if (list.size() > MAX_SPAN_POINTS) root.put("truncated", true);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < Math.min(list.size(), MAX_SPAN_POINTS); i++) arr.put(point(list.get(i)));
            root.put("points", arr);
        } catch (Exception e) {
            Log.w(TAG, "battery span report failed", e);
            return emptySpan(from, to);
        }
        return root.toString();
    }

    private static String emptySpan(long from, long to) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            o.put("from", from);
            o.put("to", to);
            o.put("count", 0);
            o.put("points", new JSONArray());
        } catch (Exception ignored) {
        }
        return o.toString();
    }

    // ---------------- 记录编解码 ----------------

    /**
     * v3 一条 24 字节。**定点数而不是 double**：车机给的就是 0.1V / 0.1A / 1W 的刻度，
     * double 的低位全是噪声，Deflate 完全压不掉（v2 每点 36 字节几乎原样落盘）。
     * 换成 short 之后同一段车况的尾数变成常量，压缩率实测能到 60~70%。
     *
     * 未知值一律用各自的哨兵（short MIN_VALUE / int -1 / byte -128 / byte -1），不用 0 顶替：
     * 0V、0A、0km 都是合法读数，用 0 当"没拿到"会让统计把真 0 当缺测。
     */
    private static byte[] encode(long t, double v, double a, double w, int soc, int temp,
                                 int state, int powered, int odo, int chargedMin) {
        ByteBuffer b = ByteBuffer.allocate(REC_SIZE);
        b.putLong(t);
        b.put((byte) clamp(soc, 0, 100));
        b.putShort(deci(v));
        b.putShort(deci(a));
        b.putShort(watt(w));
        b.put((byte) temp);
        b.put((byte) (state >= 0 && state <= 2 ? state : -1));
        b.put((byte) (powered == 0 || powered == 1 ? powered : -1));
        b.putInt(odo >= 0 ? odo : -1);
        b.putShort((short) (chargedMin >= 0 && chargedMin <= 65_534 ? chargedMin : -1));
        return b.array();
    }

    private static short deci(double value) {
        if (!Double.isFinite(value)) return Short.MIN_VALUE;
        double scaled = Math.round(value * 10);
        if (scaled < Short.MIN_VALUE + 1 || scaled > Short.MAX_VALUE) return Short.MIN_VALUE;
        return (short) scaled;
    }

    private static short watt(double value) {
        if (!Double.isFinite(value)) return Short.MIN_VALUE;
        double scaled = Math.round(value);
        if (scaled < Short.MIN_VALUE + 1 || scaled > Short.MAX_VALUE) return Short.MIN_VALUE;
        return (short) scaled;
    }

    private static double undeci(short raw) {
        return raw == Short.MIN_VALUE ? Double.NaN : raw / 10.0;
    }

    private static double unwatt(short raw) {
        return raw == Short.MIN_VALUE ? Double.NaN : raw;
    }

    private static Rec decode(ByteBuffer b, int version) {
        long t = b.getLong();
        // v3 与 v4 记录布局一致，不能写成 version == VERSION。
        if (version >= 3) {
            int soc = b.get() & 0xff;
            double v = undeci(b.getShort());
            double a = undeci(b.getShort());
            double w = unwatt(b.getShort());
            int temp = b.get();
            int state = b.get();
            int powered = b.get();
            int odo = b.getInt();
            int chargedMin = b.getShort() & 0xffff;
            if (chargedMin == 0xffff) chargedMin = -1;
            if (state < 0 || state > 2) state = -1;
            if (powered != 0 && powered != 1) powered = -1;
            if (odo < 0) odo = -1;
            return new Rec(t, v, a, w, soc, temp, state, powered, odo, chargedMin);
        }
        double v = version == 1 ? b.getShort() / 10.0 : b.getDouble();
        double a = version == 1 ? b.getShort() / 10.0 : b.getDouble();
        double w = version == 1 ? BatteryReading.powerWatt(v, a, Double.NaN) : b.getDouble();
        int soc = b.get() & 0xff;
        int temp = b.get();
        int state = b.get();
        b.get();
        if (state < 0 || state > 2) state = -1;
        // v1/v2 没有整机开机/里程/已充时长：读成未知，绝不按"当前车况"倒推历史。
        return new Rec(t, v, a, w, soc, temp, state, -1, -1, -1);
    }

    private static List<Rec> decodeAll(byte[] plain) {
        return decodeAll(plain, VERSION);
    }

    private static List<Rec> decodeAll(byte[] plain, int version) {
        List<Rec> out = new ArrayList<>();
        ByteBuffer b = ByteBuffer.wrap(plain);
        int size = recSize(version);
        while (b.remaining() >= size) {
            Rec r = decode(b, version);
            if (r.t > 0 && BatteryReading.complete(r.soc, r.v, r.a) && Double.isFinite(r.w)) out.add(r);
        }
        return out;
    }

    /**
     * 版本 → 单条记录字节数。
     *
     * ⚠️ v3 与 v4 **记录格式完全相同**（只差在块是否加密），所以不能再用
     * 「是 VERSION 就用 REC_SIZE，否则按 v2」那种写法——那会把 v3 当成 36 字节读，整份旧文件错位。
     */
    private static int recSize(int version) {
        if (version == 1) return V1_REC_SIZE;
        if (version == 2) return V2_REC_SIZE;
        return REC_SIZE;                                  // v3 / v4
    }

    private static double number(JSONObject j, String key) {
        return j == null || j.isNull(key) ? Double.NaN : BatteryReading.number(j.opt(key));
    }

    // ---------------- 文件读写 ----------------

    private static File fileFor(Context c, String vin) {
        File dir = new File(c.getFilesDir(), "battery");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.w(TAG, "battery history dir create failed");
        }
        return new File(dir, "hist-" + sha(vin).substring(0, 16) + ".bin");
    }

    /**
     * 把内存尾块**摘下来**交给锁外的串行写线程。调用方持 LOCK，但本方法绝不加密、不碰磁盘。
     *
     * 2026-11-02 真机 ANR 实证：Keystore 的 AES-GCM 在 K90 上走 keymint TEE，单次可占满一核
     * （内核态为主，keymint 进程 46% CPU）。以前 appendChunk 整段跑在 LOCK 里，而 StatusFeed
     * 又是持 NativeStore.LOCK 调进来的 —— UI 线程和 JS 同步桥一起等锁，输入事件 5 秒发不下去。
     *
     * 摘块必须在锁内完成：换 VIN / 清空历史 / 并发 record 都不能看到半截尾块。
     * 写失败时 WRITER 会把旧块挂进 stalledBlocks 继续重试，**不会**记到别的车上。
     */
    private static boolean drainPendingLocked(Context c) {
        if (pendingCount <= 0) {
            pending.reset(); pendingScopes.clear();
            return true;
        }
        if (pendingVin.isEmpty()) return false;
        final String vin = pendingVin;
        final byte[] plain = pending.toByteArray();
        final int count = pendingCount;
        final List<AppLog.Scope> scopes = new ArrayList<>(pendingScopes);
        pending.reset();
        pendingCount = 0; pendingScopes.clear();
        enqueueWrite(c.getApplicationContext(), vin, plain, count, scopes);
        return true;
    }

    /** 兼容旧名（测试与既有调用都认这个）；语义等同 drainPendingLocked。 */
    private static boolean flushPendingLocked(Context c) {
        return drainPendingLocked(c);
    }

    /** 失败块仍留 FIFO；所有自动满块、flush 和读前重试走同一泵。 */
    private static void retryStalled(Context c) {
        synchronized (LOCK) { schedulePumpLocked(c.getApplicationContext()); }
    }

    private static final class PendingBlock {
        final String vin;
        final byte[] plain;
        final int count;
        final List<AppLog.Scope> scopes;
        final long generation;
        final MonitorIdentity.VehicleTicket ticket;
        final HistoryClear.Mark clear;
        PendingBlock(String vin, byte[] plain, int count, List<AppLog.Scope> scopes, long generation) {
            this(vin, plain, count, scopes, generation, pendingTicket);
        }
        PendingBlock(String vin, byte[] plain, int count, List<AppLog.Scope> scopes, long generation, MonitorIdentity.VehicleTicket ticket) {
            this(vin, plain, count, scopes, generation, ticket, pendingClear);
        }
        PendingBlock(String vin, byte[] plain, int count, List<AppLog.Scope> scopes, long generation, MonitorIdentity.VehicleTicket ticket, HistoryClear.Mark clear) {
            this.vin = vin; this.plain = plain; this.count = count; this.scopes = scopes;
            this.generation = generation; this.ticket = ticket; this.clear = clear;
        }
    }

    private static void enqueueWrite(Context c, String vin, byte[] plain, int count, List<AppLog.Scope> scopes) {
        synchronized (LOCK) {
            stalledBlocks.add(new PendingBlock(vin, plain, count, scopes, generation));
            schedulePumpLocked(c);
        }
    }

    private static void schedulePumpLocked(Context c) {
        if (activeClear != null || pumpQueued || stalledBlocks.isEmpty()) return;
        pumpQueued = true;
        final long queuedGeneration = generation;
        try { WRITER.execute(() -> pump(c, queuedGeneration)); }
        catch (java.util.concurrent.RejectedExecutionException rejected) { pumpQueued = false; }
    }

    private static void pump(Context c, long pumpGeneration) {
        // 不同 VIN 不互相饿死；同 VIN 遇失败后本轮禁止其后续块越过。
        java.util.Set<String> blocked = new java.util.HashSet<>();
        try {
            while (true) {
                PendingBlock block = null;
                synchronized (LOCK) {
                    if (pumpGeneration != generation) return;
                    for (PendingBlock candidate : stalledBlocks) {
                        if (!blocked.contains(candidate.vin)) { block = candidate; break; }
                    }
                    if (block == null) return;
                }
                try {
                    synchronized (IO_LOCK) {
                        synchronized (LOCK) {
                            if (block.generation != generation || !stalledBlocks.contains(block)) continue;
                        }
                        File file = fileFor(c, block.vin);
                        if (block.ticket != null && !MonitorIdentity.historyAuthorized(c, block.ticket)) {
                            synchronized (LOCK) { stalledBlocks.remove(block); }
                            continue;
                        }
                        File output = file;
                        if (block.clear != null) {
                            output = new File(file.getPath() + ".monitor-stage");
                            if (java.nio.file.Files.isSymbolicLink(output.toPath())) throw new IOException("history_stage_symlink");
                            if (file.exists()) java.nio.file.Files.copy(file.toPath(), output.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                            else if (output.exists() && !output.delete()) throw new IOException("history_stage_stale");
                        }
                        ensureAppendable(output, block.vin, block.scopes);
                        byte[] fresh = trimAlreadyPersisted(output, block.plain);
                        appendChunk(output, fresh, block.vin, block.scopes);
                        if (block.clear != null && !MonitorFiles.publish(c, block.ticket, block.clear, output, file)) {
                            if (!HistoryClear.commit(c, block.clear, () -> {}) || block.ticket != null && !MonitorIdentity.historyAuthorized(c, block.ticket)) {
                                synchronized (LOCK) { stalledBlocks.remove(block); }
                                continue;
                            }
                            throw new IOException("history_publish_failed");
                        }
                        synchronized (LOCK) {
                            if (block.generation != generation) continue;
                            stalledBlocks.remove(block);
                            invalidateCachesLocked();
                        }
                        pendingResult(block.vin, block.scopes, "flushed", "ok",
                            "已同步写入电池历史；count=" + block.count);
                        runPendingTrimIfAny(c);
                        compactPersistedIfNeeded(c, block.vin, file,
                            block.scopes.isEmpty() ? null : block.scopes.get(0));
                    }
                } catch (Exception failure) {
                    blocked.add(block.vin);
                    Log.w(TAG, "battery history write failed", failure);
                    pendingResult(block.vin, block.scopes, "flush_failed", "err",
                        "写入失败，FIFO 保留重试；count=" + block.count
                            + "；error=" + failure.getClass().getSimpleName());
                }
            }
        } finally {
            synchronized (LOCK) {
                pumpQueued = false;
                if (pumpGeneration != generation) schedulePumpLocked(c);
                else for (PendingBlock pendingBlock : stalledBlocks) {
                    // 空队列检查与 finally 之间可能刚受理新点，不能把它留到下一次采样才催写。
                    // 本轮已经失败的 VIN 不自旋，仍等下一次外部触发重试。
                    if (!blocked.contains(pendingBlock.vin)) { schedulePumpLocked(c); break; }
                }
            }
        }
    }

    /**
     * 写线程侧的去重：切回一台**久未写过的车**时，内存里没有它的水位（见 record 的设计），
     * 于是这一轮可能带着几条磁盘上已经存在的点。落盘前用磁盘真实尾点裁一次，
     * 保证「换了 VIN 再换回来」不会把同一个时刻写成两条。
     *
     * 前 8 字节是时间戳（大端 long），可以直接比大小，不需要解密：整块里时间单调递增。
     */
    private static byte[] trimAlreadyPersisted(File file, byte[] plain) {
        if (plain.length < REC_SIZE) return plain;
        TailState state = TAILS.get(file.getPath());
        long lastAt = state != null && state.matches(file) ? state.lastAt : lastTimestamp(file);
        if (lastAt <= 0) return plain;
        // 找到第一条「比磁盘尾点更新」的记录，从它开始保留。
        int keep = -1;
        ByteBuffer b = ByteBuffer.wrap(plain);
        while (b.remaining() >= REC_SIZE) {
            if (b.getLong() > lastAt) { keep = b.position() - 8; break; }
            b.position(b.position() + REC_SIZE - 8);
        }
        if (keep < 0) return new byte[0];               // 全被磁盘覆盖：这条尾块不用写
        return keep == 0 ? plain : java.util.Arrays.copyOfRange(plain, keep, plain.length);
    }

    /**
     * 磁盘上最后一条记录的时间戳；没有文件/尾部读不出就返回 0。
     *
     * 只解密**最后一块**：块头里有明文长度，尾部定位是常数开销，
     * 不需要为了拿一个水位把 31 天历史全解一遍（那正是这条路径以前最贵的地方）。
     */
    private static long lastTimestamp(File file) {
        if (!file.isFile() || file.length() <= 8) return 0;
        // v1/v2 旧格式要整份解密才能拿到尾点，那正是这条路径想省掉的开销；
        // 旧格式的迁移由 appendChunk 的 migrateOrArchive 负责，这里直接返回 0 跳过裁剪。
        try (DataInputStream probe = new DataInputStream(new java.io.BufferedInputStream(new FileInputStream(file)))) {
            if (probe.readInt() != MAGIC) return 0;
            if (probe.readInt() != VERSION) return 0;
        } catch (Exception ignored) {
            return 0;
        }
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            if (in.readInt() != MAGIC) return 0;
            int version = in.readInt();
            if (version < 1 || version > VERSION) return 0;
            int size = recSize(version);
            long offset = 8, lastStart = -1;
            int lastPlain = 0, lastIv = 0, lastComp = 0;
            // 顺序扫块头（每块只读 12 字节），记下最后一块的位置与长度。
            while (offset + 12 <= in.length()) {
                in.seek(offset);
                int plainLen = in.readInt();
                int compLen = in.readInt();
                int ivLen = in.readInt();
                if (!chunkHeaderOk(version, plainLen, compLen, ivLen, size)) return 0;
                long body = 12L + ivLen + compLen + (version >= 4 ? 0 : 16);
                if (offset + body > in.length()) return 0;      // 半截块：交给写失败重试
                lastStart = offset; lastPlain = plainLen; lastIv = ivLen; lastComp = compLen;
                offset += body;
            }
            if (lastStart < 0) return 0;
            in.seek(lastStart + 12L);
            // v4 明文块尾部可直接解压——不碰 Keystore，也就不会因为密钥变了拿不到水位。
            byte[] plain;
            if (version >= 4) {
                byte[] compressed = new byte[lastComp];
                in.readFully(compressed);
                plain = inflate(compressed, lastPlain);
            } else {
                byte[] iv = new byte[lastIv];
                in.readFully(iv);
                byte[] cipherText = new byte[lastComp + 16];
                in.readFully(cipherText);
                plain = inflate(decrypt(cipherText, iv), lastPlain);
            }
            List<Rec> recs = decodeAll(plain, version);
            return recs.isEmpty() ? 0 : recs.get(recs.size() - 1).t;
        } catch (Exception ignored) {
            return 0;   // 尾部不可读：当作没有水位，交给 appendChunk 自己报错
        }
    }

    /** 供生命周期 flush 用：等已排队写入落地（不加身份锁、不在调用线程加密）。 */
    private static boolean awaitWrites(long timeoutMs) {
        try {
            java.util.concurrent.Future<?> marker = WRITER.submit(() -> { });
            marker.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            return true;
        } catch (Exception busy) { return false; }
    }

    /** 显式带 vin 与身份：写盘/整理都在锁外跑，事后的身份不能用「届时当前」重算。 */
    private static void pendingResult(String vin, List<AppLog.Scope> scopes, String phase, String level, String detail) {
        try {
            java.util.Set<String> reported = new java.util.HashSet<>();
            for (AppLog.Scope scope : scopes) {
                String key = scope.accountId + "|" + scope.sessionId + "|" + scope.generation;
                if (reported.add(key)) NativeStore.journal(scope, "battery", "电池历史写入", phase, level,
                    NativeStore.journalVehicle(vin) + "；" + detail);
            }
        } catch (Throwable ignored) { /* 诊断结果不能改变尾块的保留/清空语义。 */ }
    }

    // 可靠尾状态只在 IO_LOCK 下使用，长度/mtime 变化即失效；热追加不再两遍扫描整本。
    private static final Map<String, TailState> TAILS = new LinkedHashMap<>();
    private static final class TailState {
        final long length, modified, lastAt;
        final int chunks, records, nextCompact;
        TailState(File file, long lastAt, int chunks, int records, int nextCompact) {
            length = file.length(); modified = file.lastModified(); this.lastAt = lastAt;
            this.chunks = chunks; this.records = records; this.nextCompact = nextCompact;
        }
        boolean matches(File file) { return length == file.length() && modified == file.lastModified(); }
        boolean fragmented() {
            return chunks >= nextCompact && chunks >= COMPACT_MIN_CHUNKS
                && chunks >= 2L * ((records + REWRITE_CHUNK_RECORDS - 1L) / REWRITE_CHUNK_RECORDS);
        }
    }

    private static final class ScanStats {
        int chunks, records;
    }

    private static void ensureAppendable(File file, String vin, List<AppLog.Scope> scopes) throws Exception {
        if (!file.exists() || file.length() == 0) return;
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile()) throw new IOException("unsafe_path");
        TailState cached = TAILS.get(file.getPath());
        if (cached != null && cached.matches(file)) return;
        int version;
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != MAGIC) throw new IOException("battery history magic invalid");
            version = in.readInt();
        }
        if (version < 1 || version > VERSION) throw new IOException("battery history version unsupported");
        if (file.length() > MAX_READ_BYTES) throw new IOException("history_too_large");
        TailState verified = null;
        if (version < VERSION) migrateOrArchive(file, version, vin, scopes);
        else {
            try { verified = verifyTail(file); }
            catch (IOException damaged) {
                if (overBudget(damaged)) throw damaged;
                // 只能证明前缀完整；整份原件先归档，再重写可读前缀，坏尾永远不直接抹掉。
                List<Rec> prefix = readAll(file, false);
                archiveLegacy(file, version, damaged, vin, scopes);
                rewrite(file, prefix);
            }
        }
        // 严格扫描顺便建立块计数与尾水位；不为碎块统计再扫描一次块头。
        TAILS.put(file.getPath(), verified != null ? verified : verifyTail(file));
        while (TAILS.size() > 16) TAILS.remove(TAILS.keySet().iterator().next());
    }

    private static void appendChunk(File file, byte[] plain, String vin, List<AppLog.Scope> scopes)
            throws Exception {
        if (plain.length == 0) return;
        ensureAppendable(file, vin, scopes);
        TailState previous = TAILS.get(file.getPath());
        if (previous != null && !previous.matches(file)) previous = null;
        byte[] compressed = deflate(plain);
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("battery history dir create failed");
        }
        // 写入失败退回原长度，保留队列重试时不会在半截 chunk 后再追加一份。
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            long originalLength = out.length();
            out.seek(originalLength);
            try {
                if (originalLength == 0) {
                    out.writeInt(MAGIC);
                    out.writeInt(VERSION);
                }
                out.writeInt(plain.length);
                out.writeInt(compressed.length);
                out.writeInt(0);                      // v4 没有 IV：明文块
                out.write(compressed);
                out.getFD().sync();
            } catch (IOException e) {
                out.setLength(originalLength);
                throw e;
            }
        }
        List<Rec> written = decodeAll(plain);
        long last = written.isEmpty() ? 0 : written.get(written.size() - 1).t;
        TAILS.put(file.getPath(), new TailState(file, last,
            (previous == null ? 0 : previous.chunks) + 1,
            (previous == null ? 0 : previous.records) + plain.length / REC_SIZE,
            previous == null ? COMPACT_MIN_CHUNKS : previous.nextCompact));
        while (TAILS.size() > 16) TAILS.remove(TAILS.keySet().iterator().next());
    }

    /**
     * 把旧版本文件迁移到 v4。
     *
     * 认证失败、缺密钥或坏尾都先保留完整原件，再恢复严格可读的前缀与新采样。
     * 归档失败立即停止，不能追加新格式；超预算不当损坏修复，也不自动删归档。
     */
    private static void migrateOrArchive(File file, int version, String vin, List<AppLog.Scope> scopes)
            throws Exception {
        List<Rec> recovered;
        try {
            recovered = readAll(file, true);
        } catch (IOException e) {
            if (overBudget(e)) throw e;
            recovered = readAll(file, false);
            archiveLegacy(file, version, e, vin, scopes);
            rewrite(file, recovered);
            return;
        }
        rewrite(file, recovered);
    }

    /** 把读不开的旧文件挪成 `<原名>.legacy-<version>-<yyyyMMdd-HHmmss>.bin`。 */
    private static void archiveLegacy(File file, int version, Exception cause,
                                      String vin, List<AppLog.Scope> scopes) throws IOException {
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US);
        File dest = new File(file.getPath() + ".legacy-v" + version + "-" + fmt.format(new java.util.Date()) + "-" + java.util.UUID.randomUUID() + ".bin");
        if (dest.exists()) throw new IOException("archive_conflict");
        boolean moved = file.renameTo(dest);
        Log.w(TAG, "battery history legacy archived=" + moved + " version=" + version
            + (moved ? " dest=" + dest.getName() : ""), cause);
        // 这条必须进应用日志：用户看到的"记录没了"要能在这里对上号，
        // 否则只能靠 root + logcat 才能发现是密钥问题。
        for (AppLog.Scope scope : scopes) {
            NativeStore.journal(scope, "battery", "电池历史归档", moved ? "archived" : "archive_failed",
                moved ? "warn" : "err",
                NativeStore.journalVehicle(vin) + "；旧 v" + version + " 电池历史无法完整读取（密钥、认证或文件损坏）；"
                    + (moved ? "原件已归档为 " + dest.getName() + "，未删除"
                    : "归档失败，原件仍留在原处")
                    + "；error=" + cause.getClass().getSimpleName());
        }
        if (!moved || file.exists() || !dest.isFile()) throw new IOException("archive_failed");
        TAILS.remove(file.getPath());
    }

    /** 冷路径完整验证块内容；热路径由可靠尾状态避免每次全文件扫描。 */
    private static TailState verifyTail(File file) throws IOException {
        // 冷路径逐块验证内容：中间坏块也不能被后续热追加永久掩盖。
        // 热路径由 TailState 避免重复扫描；读/修复预算见 readAll。
        ScanStats stats = new ScanStats();
        List<Rec> records = readAll(file, true, stats);
        long lastAt = records.isEmpty() ? 0 : records.get(records.size() - 1).t;
        return new TailState(file, lastAt, stats.chunks, stats.records, COMPACT_MIN_CHUNKS);
    }

    private static List<Rec> readAll(File file) {
        try {
            return readAll(file, false);
        } catch (IOException e) {
            Log.w(TAG, "battery history read failed", e);
            return new ArrayList<>();
        }
    }

    /**
     * 读整份文件，并把「为什么读不出来」带出来。
     *
     * 以前读失败只 Log.w 一行然后返回空列表，前端拿到的和「本来就没有采样」完全一样，
     * 于是密钥失效时用户看到的是「还没有电量记录」——一个把 A 说成 B 的谎。
     * 现在区分成：真正为空 / 文件不可读 / 旧密文密钥不可用。
     */
    private static final class ReadResult {
        final List<Rec> records;
        /** null=正常；否则是给前端看的诊断标记。 */
        final String degraded;
        ReadResult(List<Rec> records, String degraded) {
            this.records = records;
            this.degraded = degraded;
        }
    }

    private static ReadResult readAllStatus(File file) {
        if (file == null || !file.isFile()) return new ReadResult(new ArrayList<>(), null);
        try {
            return new ReadResult(readAll(file, true), null);
        } catch (IOException e) {
            String kind = isKeyUnavailable(e) ? "legacy_key_unavailable" : "unreadable";
            Log.w(TAG, "battery history unreadable kind=" + kind, e);
            // 严格读失败后仍要**尽量把能读的前缀捞出来**：尾块写坏时前面几百条是好的，
            // 直接返回空会让曲线整条消失（这就是原来那个"读不到"的观感）。
            // 捞出来的部分照样带 degraded 标记，前端会说明"这一段之后的可能缺失"。
            List<Rec> salvage;
            try {
                salvage = readAll(file, false);
            } catch (IOException ignored) {
                salvage = new ArrayList<>();
            }
            return new ReadResult(salvage, kind);
        }
    }

    private static boolean overBudget(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if ("history_too_large".equals(t.getMessage()) || "history_too_many_points".equals(t.getMessage())) return true;
            if (t.getCause() == t) break;
        }
        return false;
    }

    private static boolean isKeyUnavailable(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof javax.crypto.AEADBadTagException) return false;
            if (t.getCause() == t) break;
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof GeneralSecurityException) return true;
            String m = t.getMessage();
            if (m != null && m.contains("key unavailable")) return true;
            if (t.getCause() == t) break;
        }
        return false;
    }

    /** 归档文件数量：有就说明曾经因为密钥不可用而放弃过一批历史，前端要能看到。 */
    private static int archivedCount(File live) {
        File dir = live == null ? null : live.getParentFile();
        if (dir == null || !dir.isDirectory()) return 0;
        String prefix = live.getName() + ".legacy-";
        String[] names = dir.list();
        if (names == null) return 0;
        int n = 0;
        for (String name : names) if (name.startsWith(prefix)) n++;
        return n;
    }

    private static List<Rec> readAll(File file, boolean strict) throws IOException {
        return readAll(file, strict, null);
    }

    private static List<Rec> readAll(File file, boolean strict, ScanStats stats) throws IOException {
        List<Rec> out = new ArrayList<>();
        if (file == null || !file.isFile()) return out;
        if (file.length() > MAX_READ_BYTES) throw new IOException("history_too_large");
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != MAGIC) throw new IOException("battery history magic invalid");
            int version = in.readInt();
            if (version < 1 || version > VERSION) throw new IOException("battery history version unsupported");
            // 每份文件只有一个版本头，追加前必须先完整迁移，不能混写 v3/v4。
            int size = recSize(version);
            int recordsRead = 0;
            while (true) {
                // 干净 EOF 可以结束；半截头/密文在 strict 迁移或 trim 时必须拒绝重写。
                int first = in.read();
                if (first < 0) break;
                int plainLen = (first << 24) | (in.readUnsignedByte() << 16)
                    | (in.readUnsignedByte() << 8) | in.readUnsignedByte();
                int compLen = in.readInt();
                int ivLen = in.readInt();
                if (!chunkHeaderOk(version, plainLen, compLen, ivLen, size)) {
                    throw new IOException("battery history chunk header invalid");
                }
                if ((recordsRead += plainLen / size) > MAX_READ_RECORDS) throw new IOException("history_too_many_points");
                out.addAll(decodeAll(readChunkBody(in, version, plainLen, compLen, ivLen), version));
                if (stats != null) { stats.chunks++; stats.records = recordsRead; }
            }
        } catch (Exception e) {
            if (strict) throw new IOException("battery history read incomplete", e);
            Log.w(TAG, "battery history read failed", e);
        }
        Collections.sort(out, Comparator.comparingLong(x -> x.t));
        return out;
    }

    /** 块头是否自洽；ivLen 在 v4（明文块）必须为 0，v3 及更早必须是 12。 */
    private static boolean chunkHeaderOk(int version, int plainLen, int compLen, int ivLen, int size) {
        if (plainLen <= 0 || plainLen % size != 0 || plainLen > size * MAX_CHUNK_RECORDS) return false;
        if (compLen <= 0 || compLen > plainLen + 4096) return false;
        return version >= 4 ? ivLen == 0 : ivLen == 12;
    }

    /** 读一块的正文并解压；v3 及更早还要先解密。密钥不可用会抛 IOException。 */
    private static byte[] readChunkBody(DataInputStream in, int version,
                                        int plainLen, int compLen, int ivLen) throws IOException {
        if (version >= 4) {
            byte[] compressed = new byte[compLen];
            in.readFully(compressed);
            return inflate(compressed, plainLen);
        }
        byte[] iv = new byte[ivLen];
        in.readFully(iv);
        byte[] cipherText = new byte[compLen + 16];
        in.readFully(cipherText);
        byte[] compressed;
        try { compressed = decrypt(cipherText, iv); }
        catch (javax.crypto.AEADBadTagException authentication) {
            // 认证失败也可能是密文损坏，不能断言一定换了密钥。
            throw new IOException("battery history authentication failed", authentication);
        } catch (Exception unavailable) { throw new IOException("battery history key unavailable", unavailable); }
        return inflate(compressed, plainLen);
    }

    private static byte[] deflate(byte[] plain) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(64, plain.length / 2));
        Deflater d = new Deflater(Deflater.BEST_SPEED);
        try (DeflaterOutputStream out = new DeflaterOutputStream(bos, d)) {
            out.write(plain);
        } finally {
            d.end();
        }
        return bos.toByteArray();
    }

    private static byte[] inflate(byte[] compressed, int expected) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(expected);
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(compressed))) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > expected + 64) throw new IOException("battery history inflate overflow");
            }
        }
        byte[] out = bos.toByteArray();
        if (out.length != expected) throw new IOException("battery history size mismatch");
        return out;
    }

    /**
     * 只给**读旧文件**用：v3 及更早的块是 AES-GCM 密文。
     *
     * ⚠️ 2026-11-04 起不再写入密文（见类注释的事故说明），所以这里只剩 decrypt 方向；
     * encrypt 已删除。这段代码保留的唯一价值是：用户一旦把 Keystore 劫持模块的配置改回来，
     * 那些旧 `.bin` / `.legacy-*.bin` 还能被重新读出来。
     */
    private static byte[] decrypt(byte[] data, byte[] iv) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
        return cipher.doFinal(data);
    }

    private static SecretKey key() throws Exception {
        if (key != null) return key;
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            key = (SecretKey) ks.getKey(KEY_ALIAS, null);
            if (key != null) return key;
        }
        // ⚠️ 只在读旧密文时可能走到这里：老用户从 v3 升级上来、系统里还没有这把钥匙。
        // 这种情况下必然解不开，直接失败比"凭空造一把新钥匙"更诚实——
        // 后者会让上层的"密钥不可用"诊断变成静默的假成功。
        throw new java.security.GeneralSecurityException("battery history key missing");
    }

    /**
     * 每日整理（读全文件 → 过滤 → 重写）。**调用方持 LOCK**，但整理本身
     * 要解压整份历史，绝不能占着身份锁跑，所以只决定「该整理了」就交给 WRITER。
     * 一天最多一次；推迟几秒没有任何影响。
     */
    private static void maybeTrimLocked(Context c, long now, AppLog.Scope scope) {
        if (lastTrimAt > 0 && now - lastTrimAt < TRIM_GAP_MS) return;
        if (pendingVin.isEmpty()) return;
        final String vin = pendingVin;
        // 只登记内存请求；不在调用者持有的身份锁里创建目录/探测磁盘。
        // 先占位，避免同一轮里重复排队；真的失败也不会每小时重排。
        lastTrimAt = now;
        // ⚠️ 只登记「该整理了」，真正的 rewrite 由 enqueueWrite 在**这批点落盘之后**触发。
        //
        // 为什么不能在这里直接入队：record 排 trim 时本轮样本还在内存尾块里（要攒够 8 条
        // 才 drain）。trim 先跑就会拿着"文件里还没有那几条新点"的内容整份 rewrite 回去，
        // 等于把刚采的样本删掉——真机表现就是"采了几小时只剩零星几个点"。
        pendingTrimVin = vin;
        pendingTrimScope = scope;
    }

    /** 一批点真正落盘之后再做整理；此时文件内容 = 磁盘旧点 + 刚落盘的这批，不会漏。 */
    private static void runPendingTrimIfAny(Context c) {
        final String vin;
        final AppLog.Scope scope;
        synchronized (LOCK) {
            vin = pendingTrimVin;
            scope = pendingTrimScope;
            pendingTrimVin = "";
            pendingTrimScope = null;
        }
        if (vin.isEmpty()) return;
        trimFile(c.getApplicationContext(), vin, fileFor(c.getApplicationContext(), vin),
            System.currentTimeMillis(), scope);
    }

    /** 只在写线程持 IO_LOCK、当点 fsync 与 FIFO 成功回执之后调用；不检查内存尾点。 */
    private static void compactPersistedIfNeeded(Context c, String vin, File file, AppLog.Scope scope) {
        TailState state = TAILS.get(file.getPath());
        if (state == null || !state.matches(file) || !state.fragmented()) return;
        // 先记本轮尝试水位；重写失败仍可追加，每点不能重复全扫同一本坏盘。
        TAILS.put(file.getPath(), new TailState(file, state.lastAt, state.chunks, state.records,
            state.chunks + COMPACT_MIN_CHUNKS));
        trimFile(c, vin, file, System.currentTimeMillis(), scope);
    }

    private static void trimFile(Context c, String vin, File file, long queuedAt, AppLog.Scope scope) {
        final long trimGeneration = generation();
        try {
            // 不能拿只解到前半截的文件重写；读坏块时原件应留在原地等排查。
            ScanStats stats = new ScanStats();
            List<Rec> all = readAll(file, true, stats);
            // 新的碎块优化不能借过滤无效采样改变原件；无法逐条还原时只保留，不压实。
            if (stats.records != all.size()) throw new IOException("history_record_not_roundtrippable");
            // 整理只重写已经持久化的前缀，绝不把 pending 或排队块提前落盘。
            // 否则更晚的内存尾点会推进磁盘最大水位，FIFO 中尚未提交的旧块被误当重复裁掉。
            // 未落盘点仍由 pending/stalled 各自持有，随后只能按 pump 的提交次序追加。
            Collections.sort(all, Comparator.comparingLong(r -> r.t));
            // cutoff 用**执行时刻**而不是排队时刻：trim 在写线程队列里可能等一会儿，
            // 用它自己的时钟才不会因为排队延迟把边界上的点多留或少留。
            long cutoff = System.currentTimeMillis() - RETENTION_MS;
            List<Rec> keep = new ArrayList<>();
            for (Rec r : all) if (r.t >= cutoff) keep.add(r);
            boolean fragmented = stats.chunks >= COMPACT_MIN_CHUNKS
                && stats.chunks >= 2L * ((all.size() + REWRITE_CHUNK_RECORDS - 1L) / REWRITE_CHUNK_RECORDS);
            if (keep.size() != all.size() || file.length() > MAX_FILE_BYTES || fragmented) {
                synchronized (LOCK) { if (trimGeneration != generation) return; }
                rewrite(file, keep);
                long lastAt = keep.isEmpty() ? 0 : keep.get(keep.size() - 1).t;
                TAILS.put(file.getPath(), new TailState(file, lastAt,
                    (keep.size() + REWRITE_CHUNK_RECORDS - 1) / REWRITE_CHUNK_RECORDS,
                    keep.size(), COMPACT_MIN_CHUNKS));
                while (TAILS.size() > 16) TAILS.remove(TAILS.keySet().iterator().next());
                synchronized (LOCK) { if (trimGeneration == generation) invalidateCachesLocked(); }
                NativeStore.journal(scope, "battery", "电池历史整理", "trimmed", "ok",
                    NativeStore.journalVehicle(vin) + "；保留=" + keep.size() + "；移除=" + (all.size() - keep.size())
                        + "；queuedAt=" + queuedAt);
            }
        } catch (Exception e) {
            Log.w(TAG, "battery history trim failed", e);
            NativeStore.journal(scope, "battery", "电池历史整理", "trim_failed", "err",
                NativeStore.journalVehicle(vin) + "；原件保留；error=" + e.getClass().getSimpleName());
        }
    }

    private static void rewrite(File file, List<Rec> records) throws Exception {
        File tmp = new File(file.getPath() + ".tmp");
        Files.deleteIfExists(tmp.toPath());
        try (FileOutputStream fos = new FileOutputStream(tmp);
             DataOutputStream out = new DataOutputStream(fos)) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            for (int i = 0; i < records.size(); i += REWRITE_CHUNK_RECORDS) {
                int end = Math.min(records.size(), i + REWRITE_CHUNK_RECORDS);
                byte[] plain = new byte[(end - i) * REC_SIZE];
                ByteBuffer buf = ByteBuffer.wrap(plain);
                for (int k = i; k < end; k++) {
                    Rec r = records.get(k);
                    buf.put(encode(r.t, r.v, r.a, r.w, r.soc, r.temp, r.state, r.powered, r.odo, r.chargedMin));
                }
                byte[] compressed = deflate(plain);
                out.writeInt(plain.length);
                out.writeInt(compressed.length);
                out.writeInt(0);                      // v4 没有 IV：明文块
                out.write(compressed);
            }
            out.flush();
            fos.getFD().sync();
        }
        // 原子替换不可用就失败并保留原件，不退化为 delete-then-rename。
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** 迁移与日常写盘共用 IO 锁，读取和替换之间不能插入新的历史写入。 */
    static <T> T retentionLocked(Context c, java.util.concurrent.Callable<T> operation) throws Exception {
        flush(c);
        if (!awaitWrites(5000)) throw new IllegalStateException("history_busy");
        synchronized (IO_LOCK) { return operation.call(); }
    }

    static void retentionAssertIdle() {
        synchronized (LOCK) {
            if (activeClear != null || pendingCount > 0 || !stalledBlocks.isEmpty()) throw new IllegalStateException("history_busy");
        }
    }

    static <T> T migrationLocked(java.util.concurrent.Callable<T> operation) throws Exception {
        synchronized (IO_LOCK) {
            try { return operation.call(); }
            finally {
                TAILS.clear();
                synchronized (LOCK) {
                    invalidateCachesLocked();
                    RECENT.clear(); recentVin = ""; recentWarmRequested = false;
                }
            }
        }
    }

    /** 只接收可跨应用读取的 v4；旧 Keystore 密文不能冒充迁移成功。相同时间优先本机。 */
    static int prepareMigration(File source, File current, File output) throws Exception {
        try (DataInputStream in = new DataInputStream(new FileInputStream(source))) {
            if (in.readInt() != MAGIC) throw new IOException("MIGRATION_HISTORY_INVALID");
            if (in.readInt() != VERSION) throw new IOException("MIGRATION_HISTORY_ENCRYPTED");
        }
        List<Rec> incoming = readAll(source, true);
        java.util.TreeMap<Long, Rec> merged = new java.util.TreeMap<>();
        for (Rec r : incoming) {
            if (r.t <= 0 || r.t > System.currentTimeMillis() + 300_000L || r.soc < -1 || r.soc > 100)
                throw new IOException("MIGRATION_HISTORY_INVALID");
            merged.put(r.t, r);
        }
        if (current.exists()) for (Rec r : readAll(current, true)) merged.put(r.t, r);
        if (merged.size() > MAX_READ_RECORDS) throw new IOException("MIGRATION_HISTORY_LIMIT");
        rewrite(output, new ArrayList<>(merged.values()));
        readAll(output, true);
        return incoming.size();
    }

    // ---------------- 统计 ----------------

    private static String buildReport(List<Rec> all, String range, long now) {
        return buildReport(all, range, now, null, 0);
    }

    /**
     * @param degraded 读盘降级标记：null=正常，`legacy_key_unavailable`=旧密文密钥不可用，
     *                 `unreadable`=文件读不开。前端据此显示"读不出来"而不是"还没有记录"。
     * @param archived 已归档的旧文件数量（>0 表示曾经被迫放弃过一批历史）。
     */
    private static String buildReport(List<Rec> all, String range, long now,
                                      String degraded, int archived) { return buildReport(all, range, now, degraded, archived, false); }

    private static String buildReport(List<Rec> all, String range, long now, String degraded, int archived, boolean hasRetained) {
        long span = rangeMs(range);
        long from = Math.max(now - span, now - RETENTION_MS);
        List<Rec> inRange = new ArrayList<>();
        List<Rec> retained = new ArrayList<>();
        for (Rec r : all) {
            if ((hasRetained || r.t >= now - RETENTION_MS) && r.t <= now) retained.add(r);
            if (r.t >= from && r.t <= now) inRange.add(r);
        }
        Collections.sort(inRange, Comparator.comparingLong(x -> x.t));
        Collections.sort(retained, Comparator.comparingLong(x -> x.t));

        JSONObject root = new JSONObject();
        try {
            root.put("ok", true);
            root.put("range", range);
            root.put("from", from);
            root.put("to", now);
            root.put("count", inRange.size());
            root.put("points", pointsJson(inRange, from, now, bucketMs(range)));
            // 使用原始相邻放电点，降采样曲线不能证明两点之间没有插电。
            JSONArray rangePoints = new JSONArray();
            for (int i = 1; i < retained.size(); i++) {
                Rec a = retained.get(i - 1), b = retained.get(i);
                if (a.state == 0 && b.state == 0 && b.t > a.t && b.t - a.t <= 900_000L
                    && a.soc > b.soc && a.soc - b.soc <= 5 && a.odo >= 0 && b.odo > a.odo) {
                    rangePoints.put(point(a)); rangePoints.put(point(b));
                }
            }
            root.put("rangePoints", rangePoints.length() <= 6000 ? rangePoints : new JSONArray());
            // 读不出来时，前端的空图必须能分清是"没采到"还是"读不到"。
            if (degraded != null) {
                root.put("degraded", degraded);
            }
            if (archived > 0) root.put("archived", archived);

            // 2026-10-21 用户要求：**不再统计放电量**（放电时电流波动大，
            // 按"电压×电流对时间积分"算出来的是个测不准的假数，用户原话"这个没法测出来"），
            // 「上一次放电」整块同理移除。放电的判定逻辑（isDischarge）保留：
            // 充电会话的边界判定还依赖它，删了会让"充电中"和"放电中"的区分出错。
            JSONObject summary = new JSONObject();
            int max = -1;
            int min = 101;
            double chargeKwh = 0;
            long chargeMs = 0;
            for (Rec r : inRange) {
                if (r.soc > max) max = r.soc;
                if (r.soc < min) min = r.soc;
            }
            for (int i = 0; i + 1 < retained.size(); i++) {
                Rec r = retained.get(i), n = retained.get(i + 1);
                long fullDt = BatteryReading.intervalMillis(r.t, n.t);
                long start = Math.max(from, r.t), end = Math.min(now, n.t);
                if (fullDt <= 0 || end <= start || r.state != 1 || n.state != 1) continue;
                // 区间两端都确认充电，且没有长缺测，才按实际覆盖时间计入。
                // 与 lastCharge 一样用梯形积分，时间窗边界按原区间比例裁切。
                double p0 = power(r), p1 = power(n);
                double atStart = p0 + (p1 - p0) * (start - r.t) / fullDt;
                double atEnd = p0 + (p1 - p0) * (end - r.t) / fullDt;
                chargeKwh += (atStart + atEnd) / 2 * (end - start) / 3_600_000_000.0;
                chargeMs += end - start;
            }
            summary.put("socMax", max < 0 ? JSONObject.NULL : max);
            summary.put("socMin", min > 100 ? JSONObject.NULL : min);
            summary.put("chargeKwh", round2(chargeKwh));
            summary.put("chargeMin", Math.round(chargeMs / 60_000.0));
            // 采样覆盖率：用户看到的「断断续续」在图上是空档，但统计卡里也必须能解释，
            // 否则「充电量 2.32kWh」看着像整次充电的总量，其实只覆盖了一部分时间。
            summary.put("sampleCount", inRange.size());
            summary.put("coverage", coverage(inRange, from, now, bucketMs(range)));
            root.put("summary", summary);

            // 只给「上一次充电」。放电那段不再发（前端也不再渲染）。
            root.put("lastCharge", nullable(sessionJson(lastSession(retained, true, now, hasRetained), now, true)));
        } catch (Exception e) {
            Log.w(TAG, "battery history report failed", e);
            return emptyReport(range);
        }
        return root.toString();
    }

    private static JSONArray pointsJson(List<Rec> list, long from, long to, long bucket) {
        JSONArray arr = new JSONArray();
        if (list.isEmpty()) return arr;
        Map<Long, Rec> buckets = new LinkedHashMap<>();
        for (Rec r : list) {
            long b = Math.max(0, (r.t - from) / bucket);
            buckets.put(b, r);          // 同一桶保留最后一条：曲线按"桶末状态"画
        }
        for (Map.Entry<Long, Rec> e : buckets.entrySet()) {
            Rec r = e.getValue();
            try {
                JSONObject p = point(r);
                // 桶号缺口留给前端画「没采到」，不能让折线自己连过去冒充实测。
                p.put("b", e.getKey());
                arr.put(p);
            } catch (Exception ignored) {
            }
        }
        return arr;
    }

    /** 单点 JSON。字段名短是历史包袱（画图与探针都认这一套），新字段只加在尾部。 */
    private static JSONObject point(Rec r) throws Exception {
        JSONObject p = new JSONObject();
        p.put("t", r.t);
        p.put("soc", r.soc);
        p.put("v", r.v);
        p.put("a", r.a);
        p.put("w", r.w);
        p.put("state", r.state);
        // 只在有值时才带，避免把「未知」写成 0 让前端当成关机/零里程。
        if (r.powered >= 0) p.put("pwr", r.powered);
        if (r.odo >= 0) p.put("odo", r.odo);
        if (r.chargedMin >= 0) p.put("cf", r.chargedMin);
        return p;
    }

    /**
     * 时间窗内的采样覆盖率（0~1，按"有多少个桶拿到过真实采样"算）。
     *
     * 为什么按桶：采样是 1/2.5/5 分钟三档，按点数除时间没有意义；
     * 按桶数能直接对上用户在图上看到的格子。空桶可能是关机省电，也可能是服务被杀，
     * 两种情况对用户都一样——"这段没记到"，所以合并成一个数。
     */
    private static Object coverage(List<Rec> list, long from, long to, long bucket) {
        long span = to - from;
        if (span <= 0 || list.isEmpty()) return 0;
        long buckets = Math.max(1, span / bucket + 1);
        java.util.Set<Long> hit = new java.util.HashSet<>();
        for (Rec r : list) hit.add(Math.max(0, (r.t - from) / bucket));
        double value = Math.min(1.0, (double) hit.size() / buckets);
        return round2(value);
    }

    private static Session lastSession(List<Rec> all, boolean charging, long now) { return lastSession(all, charging, now, false); }

    private static Session lastSession(List<Rec> all, boolean charging, long now, boolean hasRetained) {
        Session last = null;
        Session cur = null;
        Rec tail = null;
        for (Rec r : all) {
            if ((!hasRetained && r.t < now - RETENTION_MS) || r.t > now) continue;
            tail = r;
            boolean match = charging ? r.state == 1 : isDischarge(r);
            if (!match) {
                if (cur != null) {
                    last = cur;
                    cur = null;
                }
                continue;
            }
            if (cur == null || BatteryReading.intervalMillis(cur.end, r.t) == 0) {
                if (cur != null) last = cur;
                cur = new Session(charging, r);
            } else {
                cur.add(r);
            }
        }
        if (cur != null) last = cur;
        if (last == null) return null;
        boolean tailInSession = tail != null && tail.t == last.end
            && (charging ? tail.state == 1 : isDischarge(tail));
        last.ongoing = tailInSession && now - last.end <= MAX_GAP_FOR_ENERGY_MS;
        return last;
    }

    private static JSONObject sessionJson(Session s, long now, boolean charging) throws Exception {
        if (s == null) return null;
        JSONObject j = new JSONObject();
        j.put("start", s.start);
        j.put("end", s.end);
        j.put("startSoc", s.startSoc);
        j.put("endSoc", s.endSoc);
        // ongoing 只是最后一条仍新鲜；不能把最新点之后的墙上时间冒充采样时长。
        j.put("minutes", Math.max(0, Math.round(s.sampleMs / 60_000.0)));
        j.put("kwh", round2(s.kwh));
        j.put("peakW", Math.round(s.peakW));
        j.put("ongoing", s.ongoing);
        j.put("charging", charging);
        return j;
    }

    private static Object nullable(Object o) {
        return o == null ? JSONObject.NULL : o;
    }

    private static boolean isDischarge(Rec r) {
        return r.state == 0 && Math.abs(r.a) >= 0.3;
    }

    private static double power(Rec r) {
        return Double.isFinite(r.w) ? Math.abs(r.w) : 0;
    }

    private static long rangeMs(String range) {
        switch (range) {
            case "3d": return 3L * 24 * 60 * 60 * 1000;
            case "7d": return 7L * 24 * 60 * 60 * 1000;
            case "30d": return RETENTION_MS;
            default: return 24L * 60 * 60 * 1000;
        }
    }

    private static long bucketMs(String range) {
        switch (range) {
            case "3d": return 15L * 60 * 1000;
            case "7d": return 30L * 60 * 1000;
            case "30d": return 2L * 60 * 60 * 1000;
            default: return 5L * 60 * 1000;
        }
    }

    private static String normalizeRange(String range) {
        if ("3d".equals(range) || "7d".equals(range) || "30d".equals(range)) return range;
        return "24h";
    }

    private static String emptyReport(String range) {
        String r = normalizeRange(range);
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            o.put("range", r);
            o.put("count", 0);
            o.put("points", new JSONArray());
            JSONObject s = new JSONObject();
            s.put("socMax", JSONObject.NULL);
            s.put("socMin", JSONObject.NULL);
            s.put("chargeKwh", 0);
            s.put("chargeMin", 0);
            s.put("sampleCount", 0);
            s.put("coverage", 0);
            o.put("summary", s);
            o.put("lastCharge", JSONObject.NULL);
        } catch (Exception ignored) {
        }
        return o.toString();
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static int clamp(long v, int lo, int hi) {
        return (int) Math.max(lo, Math.min(hi, v));
    }

    private static String sha(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static final class Enc {
        final byte[] iv;
        final byte[] data;
        Enc(byte[] iv, byte[] data) {
            this.iv = iv;
            this.data = data;
        }
    }
    // 注：Enc 现在只被测试与旧格式分析引用；写入路径已不再产生密文（见类注释）。

    /**
     * 单条采样。包内可见：ChargeLog 要按「充电态」把同一批采样切成会话，
     * 不能再自己存一份（2026-11-03 合并）。
     */
    static final class Rec {
        final long t;
        final double v;
        final double a;
        final double w;
        final int soc;
        final int temp;
        final int state;
        /** 整车开机：1 开机 / 0 关（已锁车）/ -1 未知（v1/v2 旧记录恒为 -1）。 */
        final int powered;
        /** 总里程（米）；-1 = 未知。 */
        final int odo;
        /** 车机自报的已充时长（分钟）；-1 = 未知。 */
        final int chargedMin;

        Rec(long t, double v, double a, double w, int soc, int temp, int state,
            int powered, int odo, int chargedMin) {
            this.t = t;
            this.v = v;
            this.a = a;
            this.w = w;
            this.soc = soc;
            this.temp = temp;
            this.state = state;
            this.powered = powered;
            this.odo = odo;
            this.chargedMin = chargedMin;
        }
    }

    private static final class Session {
        final boolean charging;
        final long start;
        long end;
        int startSoc;
        int endSoc;
        double kwh;
        double peakW;
        double lastW;
        long sampleMs;
        boolean ongoing;

        Session(boolean charging, Rec r) {
            this.charging = charging;
            this.start = r.t;
            this.end = r.t;
            this.startSoc = r.soc;
            this.endSoc = r.soc;
            this.peakW = power(r);
            this.lastW = power(r);
        }

        void add(Rec r) {
            long dt = BatteryReading.intervalMillis(end, r.t);
            kwh += (lastW + power(r)) / 2 * dt / 3_600_000_000.0;
            sampleMs += dt;
            peakW = Math.max(peakW, power(r));
            lastW = power(r);
            end = r.t;
            endSoc = r.soc;
        }
    }
}
