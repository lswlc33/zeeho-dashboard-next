package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.system.Os;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/** 私有 KV 只返回已落盘的成功；账号迁移不能拿内存成功当删除旧源的凭据。 */
final class PanelStore {
    private static final String FILE = "panel_store.json";
    private static final int MAX_KEY_LENGTH = 256;
    private static final int MAX_VALUE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_STORE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_RECOVERY_FILES = 32;
    private static final long MAX_RECOVERY_BYTES = MAX_STORE_BYTES * 4L;
    private static final Object LOCK = new Object();
    // 先拿私有库锁，再非阻塞尝试写门闩；忙时释放读锁再等，不能反向持锁形成等待环。
    // 恢复镜像在预热和校验后只持写门闩进入身份锁，原生日志仍可读取 AccountPool。
    private static final ReentrantLock WRITE_LOCK = new ReentrantLock();
    // 排队时不取私有库锁；即使同步删除的是不存在的键，也要让先前请求失效。
    private static final AtomicLong REVISION = new AtomicLong();

    // 所有访问都在 LOCK 内；弱引用不把已销毁 Activity 留在私有库缓存里。
    private static final Map<Context, File> CONTEXT_FILES = new WeakHashMap<>();
    private static File file;
    private static JSONObject data;
    private static String allJson;
    private static String bootstrapJson;
    private static boolean unavailable;
    private static boolean persisted;
    private static final String DUAL_BATTERY_KEY = "zeeho.cap.v1.dual";
    // 绘制经常已持身份锁，不能再读盘/等待私有库锁；只发布成功落盘的同一份偏好。
    private static volatile BatteryDisplay batteryDisplay = new BatteryDisplay(null, null, Collections.emptySet());
    private static final java.util.concurrent.CopyOnWriteArrayList<Runnable> batteryDisplayListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    private static final java.util.concurrent.CopyOnWriteArrayList<Runnable> batteryConfigListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final AtomicLong batteryConfigRevision = new AtomicLong();
    private static Context batteryConfigContext;
    private static List<String> batteryConfigValues;

    static long batteryConfigRevision() { return batteryConfigRevision.get(); }
    static void addBatteryConfigListener(Runnable listener) { batteryConfigListeners.addIfAbsent(listener); }
    static void removeBatteryConfigListener(Runnable listener) { batteryConfigListeners.remove(listener); }

    private static void publishBatteryConfig(Context c, JSONObject current) {
        List<String> values = java.util.Arrays.asList(current.optString(DUAL_BATTERY_KEY, null),
            current.optString("zeeho.cap.v1.nominal", null), current.optString("zeeho.cap.v1.series", null));
        if (batteryConfigContext == c.getApplicationContext() && values.equals(batteryConfigValues)) return;
        batteryConfigContext = c.getApplicationContext();
        batteryConfigValues = values;
        batteryConfigRevision.incrementAndGet();
        for (Runnable listener : batteryConfigListeners) {
            try { listener.run(); } catch (RuntimeException ignored) { /* 页面失效不能阻断持久化。 */ }
        }
    }

    static void addBatteryDisplayListener(Runnable listener) { batteryDisplayListeners.addIfAbsent(listener); }
    static void removeBatteryDisplayListener(Runnable listener) { batteryDisplayListeners.remove(listener); }

    private static void batteryDisplayChanged() {
        for (Runnable listener : batteryDisplayListeners) {
            try { listener.run(); } catch (RuntimeException ignored) { /* 单个页面不能阻断设置提交。 */ }
        }
    }

    private static final class BatteryDisplay {
        final Context context;
        final String raw;
        final Set<String> dualVins;

        BatteryDisplay(Context context, String raw, Set<String> dualVins) {
            this.context = context; this.raw = raw; this.dualVins = dualVins;
        }
    }

    /** 启动 worker 预热；调用方不能持身份锁，提交后的镜像更新则与原子落盘同序。 */
    static void warmBatteryDisplay(Context c) {
        if (c == null) return;
        synchronized (LOCK) {
            try { publishBatteryDisplay(c, load(c)); }
            catch (Exception unavailable) {
                batteryDisplay = new BatteryDisplay(c.getApplicationContext(), null, Collections.emptySet());
                batteryDisplayChanged();
            }
        }
    }

    private static boolean batteryVin(String vin) {
        return vin != null && vin.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}");
    }

    /** 只读已验证属主命名空间；不接纳歧义的旧 VIN-only 偏好。 */
    static int batteryDisplayScale(Context c, String statusVin) {
        String key = c == null || !batteryVin(statusVin) ? null : CouiAccountRetention.vehicleKey(c, statusVin);
        return batteryDisplayScaleForScope(c, key);
    }

    /** Frozen source-scope lookup for callers that already hold MonitorIdentity.GATE. */
    static int batteryDisplayScaleForScope(Context c, String vehicleKey) {
        BatteryDisplay current = batteryDisplay;
        boolean validScope = vehicleKey != null && vehicleKey.matches("scope:[a-f0-9]{64}");
        return validScope && c != null && current.context == c.getApplicationContext()
            && current.dualVins.contains(vehicleKey) ? 2 : 1;
    }

    private static void publishBatteryDisplay(Context c, JSONObject current) {
        String raw = current.optString(DUAL_BATTERY_KEY, null);
        BatteryDisplay previous = batteryDisplay;
        if (previous.context == c.getApplicationContext()
            && (raw == null ? previous.raw == null : raw.equals(previous.raw))) {
            publishBatteryConfig(c, current);
            return;
        }
        Set<String> vins = new HashSet<>();
        try {
            JSONObject map = new JSONObject(raw == null ? "{}" : raw);
            for (Iterator<String> keys = map.keys(); keys.hasNext();) {
                String vin = keys.next();
                if (vin.matches("scope:[a-f0-9]{64}") && Boolean.TRUE.equals(map.opt(vin))) vins.add(vin);
            }
        } catch (Exception malformed) { vins.clear(); }
        batteryDisplay = new BatteryDisplay(c.getApplicationContext(), raw, Collections.unmodifiableSet(vins));
        batteryDisplayChanged();
        publishBatteryConfig(c, current);
    }

    private PanelStore() {
    }

    private static JSONObject load(Context c) throws Exception {
        // 原生镜像会在身份锁里读取只读 AccountPool；预热过的同一 Context 只走内存。
        // 不再为每次账号备注查询调用 getFilesDir（Android Context 首次访问可能检查/创建目录）。
        File known = CONTEXT_FILES.get(c);
        if (file != null && file.equals(known) && data != null) {
            if (unavailable) throw new IOException("Panel store unavailable");
            return data;
        }
        File dir = c.getFilesDir();
        if (dir == null) throw new IOException("Private directory unavailable");
        File target = new File(dir, FILE);
        if (!target.equals(file)) {
            file = target;
            data = null;
            unavailable = false;
        }
        CONTEXT_FILES.put(c, target);
        if (unavailable) throw new IOException("Panel store unavailable");
        if (data != null) return data;
        allJson = null;
        bootstrapJson = null;
        persisted = false;
        try {
            if (!Files.readAttributes(dir.toPath(), BasicFileAttributes.class).isDirectory()) {
                throw new IOException("Private directory unavailable");
            }
            JSONObject loaded;
            try {
                loaded = parse(readBounded(file));
            } catch (NoSuchFileException missing) {
                // 正式文件确实不存在才扫描恢复源；正式坏库仍 fail-closed，不能拿旧备份遮盖损坏。
                if (!Files.readAttributes(dir.toPath(), BasicFileAttributes.class).isDirectory()
                        || !Files.notExists(file.toPath())) throw missing;
                List<File> candidates = new ArrayList<>();
                for (String suffix : new String[]{".new", ".tmp", ".bak"}) {
                    File candidate = new File(dir, FILE + suffix);
                    if (!Files.notExists(candidate.toPath(), LinkOption.NOFOLLOW_LINKS)) candidates.add(candidate);
                }
                // 新事务用独占新文件；中途进程退出留下的文件也必须进入完整校验。
                try (DirectoryStream<Path> entries =
                        Files.newDirectoryStream(dir.toPath(), FILE + ".write-*.new")) {
                    List<File> writes = new ArrayList<>();
                    for (Path entry : entries) {
                        // 发现第 33 份就整批拒绝，不扫描前几份后默选；未知唯一原件全部保留。
                        if (candidates.size() + writes.size() >= MAX_RECOVERY_FILES) {
                            throw new RecoveryLimitException("candidate count exceeds 32");
                        }
                        writes.add(entry.toFile());
                    }
                    // 仅确定性优先级，不代表随机命名的新候选是最新版本。
                    writes.sort(Comparator.comparing(File::getName));
                    candidates.addAll(writes);
                }
                if (candidates.isEmpty()) {
                    data = new JSONObject();
                    publishBatteryDisplay(c, data);
                    return data;
                }
                RecoveryBudget budget = new RecoveryBudget();
                byte[] recovered = null;
                loaded = null;
                for (File candidate : candidates) {
                    try {
                        byte[] bytes = readBounded(candidate, budget);
                        JSONObject valid = parse(bytes);
                        // 先完整校验每一个候选再选优先项；坏 .new 不能挡住合法 .bak。
                        if (recovered == null) { recovered = bytes; loaded = valid; }
                    } catch (RecoveryLimitException limit) {
                        // 总预算不足时不能把尚未校验的候选当无效，再发布先前已读的一份。
                        throw limit;
                    } catch (Exception invalidCandidate) {
                        // 保留坏/不可读原件；任何候选都不能被当成下一次事务的可截断临时文件。
                    }
                }
                if (recovered == null) throw new IOException("No valid panel store recovery candidate");
                // 内存恢复不是持久成功：独立文件 fsync + rename 成功之后才开放读写与 no-op。
                writeBytes(recovered);
            }
            persisted = true;
            data = loaded;
            publishBatteryDisplay(c, loaded);
            return data;
        } catch (Exception failure) {
            // 损坏/IO/恢复失败锁死本进程写入口；保留恢复源，重启后才重新尝试。
            unavailable = true;
            if (failure instanceof RecoveryLimitException) {
                // 固定容量原因与可恢复说明，不输出账号、文件正文或具体路径；本进程只记录一次。
                Log.w("PanelStore", "Panel store recovery paused; originals retained: " + failure.getClass().getSimpleName());
            }
            throw failure;
        }
    }

    private static JSONObject parse(byte[] bytes) throws Exception {
        String text = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString();
        Json json = new Json(text);
        JSONObject loaded = json.values();
        json.end();
        return loaded;
    }

    /** 正式文件与恢复候选共用有界读取和严格解析；读不了不能退成空库。 */
    private static byte[] readBounded(File f) throws IOException {
        return readBounded(f, null);
    }

    private static byte[] readBounded(File f, RecoveryBudget budget) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(f.toPath(), BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() > MAX_STORE_BYTES) {
            throw new IOException("Invalid panel store file");
        }
        if (budget != null && attributes.size() > budget.remaining()) {
            throw new RecoveryLimitException("total read budget exceeds 32 MiB");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (SeekableByteChannel in = Files.newByteChannel(f.toPath())) {
            ByteBuffer buffer = ByteBuffer.allocate(8192);
            while (true) {
                buffer.clear();
                if (budget != null) {
                    if (budget.remaining() == 0) {
                        // 恰好用完预算也能确认完整 EOF；候选增长则拒绝，绝不再读预算外的字节。
                        if (in.position() == in.size()) break;
                        throw new RecoveryLimitException("total read budget exceeds 32 MiB");
                    }
                    buffer.limit((int) Math.min(buffer.capacity(), budget.remaining()));
                }
                int n = in.read(buffer);
                if (n == -1) break;
                // 无效 JSON、读到一半失败的候选也消耗预算，不能每候选重置成 8 MiB。
                if (budget != null) budget.used += n;
                if (out.size() + n > MAX_STORE_BYTES) throw new IOException("Panel store too large");
                out.write(buffer.array(), 0, n);
            }
        }
        return out.toByteArray();
    }

    private static final class RecoveryBudget {
        long used;
        long remaining() { return MAX_RECOVERY_BYTES - used; }
    }

    private static final class RecoveryLimitException extends IOException {
        RecoveryLimitException(String reason) {
            super("Panel store recovery paused: " + reason
                + "; all originals retained. Back up all candidates for manual recovery, then restart; do not clear app data.");
        }
    }

    private static void writeBytes(byte[] bytes) throws Exception {
        AtomicWrite write = new AtomicWrite(file);
        FileOutputStream out = null;
        try {
            out = write.startWrite();
            out.write(bytes);
            write.finishWrite(out);
        } catch (Exception failure) {
            write.failWrite(out);
            throw failure;
        }
    }

    static String all(Context c) {
        synchronized (LOCK) {
            try {
                load(c);
                if (allJson == null) allJson = data.toString();
                return allJson == null ? "null" : allJson;
            } catch (Exception failure) {
                return "null";
            }
        }
    }

    /** 按键读取不序列化整个库；后台账号池和诊断迁移都不需要其他记录。 */
    static String get(Context c, String key) {
        if (!validKey(key)) return null;
        synchronized (LOCK) {
            try {
                JSONObject current = load(c);
                return current.has(key) ? current.getString(key) : null;
            } catch (Exception failure) { return null; }
        }
    }

    /** 单键强快照供后台恢复使用；缺键不是坏库，revision 与值在同一把锁内读取。 */
    static final class ReadState {
        final boolean available;
        final String value;
        final long revision;
        private final File source;

        ReadState(boolean available, String value, long revision) {
            this.available = available;
            this.value = value;
            this.revision = revision;
            this.source = file;
        }
    }

    static ReadState readState(Context c, String key) {
        synchronized (LOCK) {
            if (!validKey(key)) return new ReadState(false, null, REVISION.get());
            try {
                JSONObject current = load(c);
                return new ReadState(true, current.has(key) ? current.getString(key) : null, REVISION.get());
            } catch (Exception failure) {
                return new ReadState(false, null, REVISION.get());
            }
        }
    }

    /** 校验旧快照并阻止提交越过原生同步；callback 不得写 PanelStore，也不替调用方做磁盘 IO。 */
    static boolean withReadState(Context c, String key, ReadState expected, java.util.function.BooleanSupplier callback) {
        if (expected == null || !expected.available || callback == null || !validKey(key)) return false;
        boolean acquired = false;
        try {
            while (!acquired) {
                synchronized (LOCK) {
                    acquired = WRITE_LOCK.tryLock();
                    if (acquired) {
                        try {
                            JSONObject current = load(c);
                            String value = current.has(key) ? current.getString(key) : null;
                            if (!file.equals(expected.source) || REVISION.get() != expected.revision
                                    || (value == null ? expected.value != null : !value.equals(expected.value))) return false;
                        } catch (Exception failure) { return false; }
                    }
                }
                if (!acquired) {
                    WRITE_LOCK.lock();
                    WRITE_LOCK.unlock();
                }
            }
            // 到这里库已在内存中；等原生锁时写门闩仍封住切号/删号，但不占用私有库读锁。
            return callback.getAsBoolean() && REVISION.get() == expected.revision;
        } finally { if (acquired) WRITE_LOCK.unlock(); }
    }

    /** 只排除诊断正文，不删除旧迁移源；旧页面的 all() 仍保持完整兼容。 */
    static String bootstrap(Context c) {
        synchronized (LOCK) {
            try {
                JSONObject current = load(c);
                if (bootstrapJson == null) {
                    JSONObject small = new JSONObject();
                    for (Iterator<String> keys = current.keys(); keys.hasNext();) {
                        String key = keys.next();
                        if (!"zeeho.diag.v1".equals(key)) small.put(key, current.getString(key));
                    }
                    bootstrapJson = small.toString();
                }
                return bootstrapJson == null ? "null" : bootstrapJson;
            } catch (Exception failure) { return "null"; }
        }
    }

    static boolean put(Context c, String key, String value) {
        if (!validKey(key) || !validValue(value)) return false;
        try {
            return commit(c, new JSONObject().put(key, value), Collections.emptySet());
        } catch (Exception invalid) {
            return false;
        }
    }

    static boolean remove(Context c, String key) {
        if (!validKey(key)) return false;
        return commit(c, new JSONObject(), Collections.singleton(key));
    }

    static boolean commit(Context c, String text) {
        if (!fitsUtf8(text, MAX_STORE_BYTES)) return false;
        try {
            Json json = new Json(text);
            Changes changes = json.transaction();
            json.end();
            return commit(c, changes.puts, changes.removes);
        } catch (Exception invalid) {
            return false;
        }
    }

    static long revision() {
        return REVISION.get();
    }

    /** 旧缓存只能覆盖受理时的旧值；校验和真实提交共用锁，不给同步清空留下复活窗口。 */
    static boolean commitConditional(Context c, String text, long revision) {
        if (!fitsUtf8(text, MAX_STORE_BYTES)) return false;
        try {
            Json json = new Json(text);
            Changes changes = json.transaction(true);
            json.end();
            return commit(c, changes.puts, changes.removes, changes.expected, revision);
        } catch (Exception invalid) {
            return false;
        }
    }

    private static boolean commit(Context c, JSONObject puts, Set<String> removes) {
        return commit(c, puts, removes, null, 0);
    }

    private static boolean commit(Context c, JSONObject puts, Set<String> removes,
                                  Map<String, String> expected, long revision) {
        return commit(c, puts, removes, expected, revision, null);
    }

    static boolean putMonitor(Context c, String key, String value, MonitorIdentity.VehicleTicket ticket) {
        if (!validKey(key) || value == null || !fitsUtf8(value, MAX_VALUE_BYTES)) return false;
        try { return commit(c, new JSONObject().put(key, value), Collections.emptySet(), null, 0, ticket); }
        catch (Exception invalid) { return false; }
    }

    private static boolean commit(Context c, JSONObject puts, Set<String> removes,
                                  Map<String, String> expected, long revision, MonitorIdentity.VehicleTicket ticket) {
        return commit(c, puts, removes, expected, revision, ticket, null);
    }
    static boolean putHistory(Context c, String key, String value, MonitorIdentity.VehicleTicket ticket, HistoryClear.Mark mark) {
        if (!validKey(key) || value == null || !fitsUtf8(value, MAX_VALUE_BYTES) || mark == null) return false;
        try { return commit(c, new JSONObject().put(key,value), Collections.emptySet(), null, 0, ticket, mark); }
        catch (Exception failure) { return false; }
    }
    private static boolean commit(Context c, JSONObject puts, Set<String> removes,
                                  Map<String, String> expected, long revision, MonitorIdentity.VehicleTicket ticket, HistoryClear.Mark mark) {
        while (true) {
            synchronized (LOCK) {
                if (WRITE_LOCK.tryLock()) {
                    try { return commitLocked(c, puts, removes, expected, revision, ticket, mark); }
                    finally { WRITE_LOCK.unlock(); }
                }
            }
            // 不占用私有库读锁等待原生同步；醒来重新核对 CAS/revision，绝不沿用旧检查。
            WRITE_LOCK.lock();
            WRITE_LOCK.unlock();
        }
    }

    private static boolean commitLocked(Context c, JSONObject puts, Set<String> removes,
                                        Map<String, String> expected, long revision, MonitorIdentity.VehicleTicket ticket, HistoryClear.Mark mark) {
        synchronized (LOCK) {
            try {
                if (expected != null && REVISION.get() != revision) return false;
                JSONObject current = load(c);
                if (expected != null) {
                    for (Map.Entry<String, String> entry : expected.entrySet()) {
                        String key = entry.getKey(), value = entry.getValue();
                        if (value == null ? current.has(key)
                                : !current.has(key) || !value.equals(current.getString(key))) return false;
                    }
                }
                boolean changed = false;
                for (String key : removes) if (current.has(key)) { changed = true; break; }
                for (Iterator<String> keys = puts.keys(); keys.hasNext() && !changed;) {
                    String key = keys.next();
                    changed = !current.has(key) || !current.getString(key).equals(puts.getString(key));
                }
                // 已持久的相同值才可直接确认；坏库仍须先经过 load 的 fail-closed 闸门。
                if (!changed) {
                    if (mark != null && !HistoryClear.commit(c, mark, () -> {})) return false;
                    if (ticket != null && !MonitorIdentity.authorized(c, ticket, "telemetry_noop")) return false;
                    // 真正新库的空事务也必须落盘，不能把仅内存 {} 当作可删除迁移源的凭据。
                    if (!persisted) {
                        String text = current.toString();
                        if (!fitsUtf8(text, MAX_STORE_BYTES)) return false;
                        writeBytes(text.getBytes(StandardCharsets.UTF_8));
                        persisted = true;
                    }
                    publishBatteryDisplay(c, current);
                    REVISION.incrementAndGet();
                    return true;
                }
                JSONObject next = new JSONObject();
                for (Iterator<String> keys = current.keys(); keys.hasNext();) {
                    String key = keys.next();
                    if (!removes.contains(key)) next.put(key, current.getString(key));
                }
                for (Iterator<String> keys = puts.keys(); keys.hasNext();) {
                    String key = keys.next();
                    next.put(key, puts.getString(key));
                }
                String text = next.toString();
                if (!fitsUtf8(text, MAX_STORE_BYTES)) return false;
                byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                if (ticket == null && mark == null) writeBytes(bytes);
                else {
                    File staged = Files.createTempFile(file.getParentFile().toPath(), "telemetry-", ".new").toFile();
                    try (FileOutputStream out = new FileOutputStream(staged)) { out.write(bytes); out.getFD().sync(); }
                    if (!MonitorFiles.publish(c, ticket, mark, staged, file)) return false;
                }
                // 同一把锁内先提交磁盘再交换快照；没有等待主线程或未确认成功的防抖任务。
                persisted = true;
                data = next;
                allJson = text;
                bootstrapJson = null;
                publishBatteryDisplay(c, next);
                REVISION.incrementAndGet();
                return true;
            } catch (Exception failure) {
                return false;
            }
        }
    }

    /** 兼容旧生命周期调用；每次事务已同步持久，不再需要主线程补写。 */
    static void flush(Context c) {
    }

    private static boolean validKey(String key) {
        return key != null && key.startsWith("zeeho.") && key.length() <= MAX_KEY_LENGTH
            && fitsUtf8(key, MAX_KEY_LENGTH * 4);
    }

    private static boolean validValue(String value) {
        return fitsUtf8(value, MAX_VALUE_BYTES);
    }

    private static boolean fitsUtf8(String text, int limit) {
        if (text == null || text.length() > limit) return false;
        int bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch < 0x80) bytes++;
            else if (ch < 0x800) bytes += 2;
            else if (Character.isHighSurrogate(ch)) {
                if (++i == text.length() || !Character.isLowSurrogate(text.charAt(i))) return false;
                bytes += 4;
            } else if (Character.isLowSurrogate(ch)) return false;
            else bytes += 3;
            if (bytes > limit) return false;
        }
        return true;
    }

    private static final class AtomicWrite {
        private final File target;
        private File temporary;

        AtomicWrite(File target) {
            this.target = target;
        }

        FileOutputStream startWrite() throws IOException {
            // createTempFile 原子占有新路径；绝不打开/截断任何已存在的唯一恢复输入。
            temporary = Files.createTempFile(target.getParentFile().toPath(), FILE + ".write-", ".new").toFile();
            return new FileOutputStream(temporary);
        }

        void finishWrite(FileOutputStream out) throws Exception {
            out.getFD().sync();
            out.close();
            // AtomicFile.finishWrite 只记录 rename 错误；Os.rename 原子替换且失败会抛错。
            Os.rename(temporary.getPath(), target.getPath());
        }

        void failWrite(FileOutputStream out) {
            if (out != null) try { out.close(); } catch (IOException ignored) { }
            // 只清理本事务独占创建的副本，恢复候选与正式原件从不进入删除路径。
            if (temporary != null) {
                try { Files.deleteIfExists(temporary.toPath()); } catch (IOException ignored) { }
            }
        }
    }

    private static final class Changes {
        final JSONObject puts;
        final Set<String> removes;
        final Map<String, String> expected;

        Changes(JSONObject puts, Set<String> removes, Map<String, String> expected) {
            this.puts = puts;
            this.removes = removes;
            this.expected = expected;
        }
    }

    // Android 的 JSONObject 解析允许非标准 JSON；只接受所需的双引号字符串结构，脏事务整批拒绝。
    private static final class Json {
        private final String text;
        private int at;

        Json(String text) {
            this.text = text;
        }

        JSONObject values() throws Exception {
            require('{');
            JSONObject values = new JSONObject();
            if (take('}')) return values;
            do {
                String key = string();
                require(':');
                String value = string();
                if (!validKey(key) || !validValue(value) || values.has(key)) throw invalid();
                values.put(key, value);
                if (take('}')) return values;
                require(',');
            } while (true);
        }

        Map<String, String> expected() throws Exception {
            require('{');
            Map<String, String> values = new HashMap<>();
            if (take('}')) return values;
            do {
                String key = string();
                require(':');
                String value;
                if (take('n')) {
                    // null 是不存在的旧值，不接受 JSONObject 的宽松类型转换。
                    if (!text.startsWith("ull", at)) throw invalid();
                    at += 3;
                    value = null;
                } else value = string();
                if (!validKey(key) || (value != null && !validValue(value)) || values.containsKey(key)) throw invalid();
                values.put(key, value);
                if (take('}')) return values;
                require(',');
            } while (true);
        }

        Changes transaction() throws Exception {
            return transaction(false);
        }

        Changes transaction(boolean conditional) throws Exception {
            require('{');
            JSONObject puts = null;
            Set<String> removes = null;
            Map<String, String> expected = null;
            do {
                String field = string();
                require(':');
                if ("puts".equals(field) && puts == null) puts = values();
                else if (conditional && "expected".equals(field) && expected == null) expected = expected();
                else if ("removes".equals(field) && removes == null) {
                    removes = new HashSet<>();
                    require('[');
                    if (!take(']')) {
                        do {
                            String key = string();
                            if (!validKey(key) || !removes.add(key)) throw invalid();
                            if (take(']')) break;
                            require(',');
                        } while (true);
                    }
                } else throw invalid();
                if (take('}')) break;
                require(',');
            } while (true);
            if (conditional && (expected == null || (puts == null && removes == null))) throw invalid();
            if (puts == null) puts = new JSONObject();
            if (removes == null) removes = Collections.emptySet();
            Set<String> touched = new HashSet<>(removes);
            for (Iterator<String> keys = puts.keys(); keys.hasNext();) {
                String key = keys.next();
                if (!touched.add(key)) throw invalid();
            }
            if (conditional && !expected.keySet().equals(touched)) throw invalid();
            return new Changes(puts, removes, expected);
        }

        String string() throws IOException {
            require('"');
            StringBuilder value = new StringBuilder();
            while (at < text.length()) {
                char ch = text.charAt(at++);
                if (ch == '"') return value.toString();
                if (ch < 0x20) throw invalid();
                if (ch == '\\') {
                    if (at == text.length()) throw invalid();
                    switch (text.charAt(at++)) {
                        case '"': ch = '"'; break;
                        case '\\': ch = '\\'; break;
                        case '/': ch = '/'; break;
                        case 'b': ch = '\b'; break;
                        case 'f': ch = '\f'; break;
                        case 'n': ch = '\n'; break;
                        case 'r': ch = '\r'; break;
                        case 't': ch = '\t'; break;
                        case 'u':
                            int code = 0;
                            for (int i = 0; i < 4; i++) {
                                if (at == text.length()) throw invalid();
                                int digit = "0123456789abcdef".indexOf(Character.toLowerCase(text.charAt(at++)));
                                if (digit < 0) throw invalid();
                                code = code * 16 + digit;
                            }
                            ch = (char) code;
                            break;
                        default: throw invalid();
                    }
                }
                value.append(ch);
            }
            throw invalid();
        }

        boolean take(char ch) {
            while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++;
            if (at == text.length() || text.charAt(at) != ch) return false;
            at++;
            return true;
        }

        void require(char ch) throws IOException {
            if (!take(ch)) throw invalid();
        }

        void end() throws IOException {
            while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++;
            if (at != text.length()) throw invalid();
        }

        IOException invalid() {
            return new IOException("Invalid panel store JSON");
        }
    }
}
