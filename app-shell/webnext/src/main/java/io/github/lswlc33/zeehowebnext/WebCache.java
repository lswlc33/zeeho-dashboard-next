package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 网页静态快照缓存。
 *
 * 线上产物是单个自包含 index.html（约 640KB）+ manifest + 4 个图标 + version.json；
 * 每次发布 version.json 的 build 都会变。壳只缓存这些同源静态资源，接口数据、字体、
 * 车辆图片、地图瓦片仍然走网络。
 *
 * 目录：
 *   files/webcache/snapshots/<build-id>/{index.html,version.json,manifest.webmanifest,icons/,meta.json}
 *   files/webcache/.tmp-<build-id>/   下载中的临时目录
 *
 * prefs 里存的是目录 id（build 做过字符替换）；meta.json 里存原始 build，用于和线上比对。
 */
final class WebCache {

    private static final String TAG = "ZeehoWebNext";
    private static final String SP = "webnext";
    private static final String K_ACTIVE = "active_id";
    private static final String K_PENDING = "pending_id";
    /** 后台静默检查面板更新的最近一次时间（epoch ms）：节流用，见 backgroundCheck()。 */
    private static final String K_BG_CHECK_AT = "bg_panel_check_at";
    /**
     * 快照健康账本：key = `snap_fail_<build-id>`，value = 连续「启动后没 ready」的次数。
     *
     * 为什么需要（2026-10-26 用户报障）：壳更新后如果旧快照的页面跑不起来（壳与页面的桥接约定变了、
     * 混淆产物坏了一个字节、下载时被网关截断但长度仍过闸），页面会停在自带的「页面没能加载完成」——
     * 那是**页面内的 DOM 失败态**，原生 onReceivedError/onReceivedHttpError 一个都不会触发
     * （资源确实"成功"返回了），于是原生覆盖层不会出现、没有任何重试出口。
     * 用户点页面上的「重新加载」也只会拿回**同一份**坏快照（intercept 只按路径匹配，
     * 查询串不参与判定）。而全仓没有任何地方丢 active 快照 → 只能清应用数据恢复。
     *
     * 现在：每次启动记一笔「这份快照还没 ready」；真正 ready 了就把计数清零。
     * 同一份快照连续 {@link #MAX_BOOT_FAILS} 次启动都没 ready，就判定它坏了——丢弃并重新初始化，
     * 下次启动自然走在线版/新下载。取 2 而不是 1：弱网下首次脚本解析慢也会超过 ready 超时，
     * 一次就丢缓存会让地铁/电梯里的每次启动都退回在线版（更慢）。
     */
    private static final String K_SNAP_FAIL = "snap_fail_";
    /** 网络兜底已经绕过这份快照：相同 build 也必须重下，不能被「已是最新」短路。 */
    private static final String K_SNAP_REPAIR = "snap_repair_";
    private static final int MAX_BOOT_FAILS = 2;
    private static final String META = "meta.json";
    private static final String INDEX = "index.html";
    private static final String VERSION = "version.json";
    private static final String MANIFEST = "manifest.webmanifest";
    /** 投屏资料页（车辆设置 → 投屏）：和主页面同源，单独一个 html。 */
    private static final String VEHICLE_INFO = "vehicle-info.html";
    private static final String[] ICONS = {
        "icons/icon-192.png",
        "icons/icon-512.png",
        "icons/icon-maskable-512.png",
        "icons/apple-touch-icon.png",
    };
    private static final Pattern BUILD_META = Pattern.compile(
        "<meta\\s+name=[\"']build[\"']\\s+content=[\"']([^\"']+)[\"']",
        Pattern.CASE_INSENSITIVE);

    /**
     * 主源：面板页面本身就从这个源加载（同源，拦截才认得出）。
     * 失败时的镜像顺序由 {@link RemoteSources} 统一提供 —— 与 APK 更新共用一份地址表，
     * 免得两边各写一份、改了一边忘了另一边。
     */
    static final String LOGICAL_ORIGIN = "https://lswlc33.github.io/zeeho-3d-models/";
    static final String CF_ORIGIN = "https://zhb.xn--fiqz59cpva341l.top/";
    static final String K_PANEL_LINE = "panel_line";

    static String panelLine(Context context) {
        return "cf".equals(context.getSharedPreferences(SP, Context.MODE_PRIVATE).getString(K_PANEL_LINE, "cf")) ? "cf" : "github";
    }

    /** 用户是否显式选过线路（偏好键存在）。网页据此只弹一次线路选择。 */
    static boolean panelLineChosen(Context context) {
        return context.getSharedPreferences(SP, Context.MODE_PRIVATE).contains(K_PANEL_LINE);
    }

    private static final long MAX_ASSET = 8 * 1024 * 1024L;
    private static final int MAX_VERSION = 256 * 1024;
    private static final String MOCK = "mock.json";
    private static final String INTERNAL_BUNDLE = "internal-panel.zip";
    private static final String K_INTERNAL_BUILD = "internal_bundle_build";
    private static final String K_INTERNAL_ID = "internal_bundle_id";
    private static final String K_INTERNAL_OLD_ACTIVE = "internal_bundle_old_active";
    private static final String K_INTERNAL_OLD_PENDING = "internal_bundle_old_pending";
    private static final String K_INTERNAL_IDENTITY = "internal_bundle_identity";
    // 禁用位只会写 true；身份限定这次明确重置，换了内容的新 APK 不被旧禁用永久封死。
    private static final String K_DISABLE_INTERNAL_BUNDLE = "disableInternalBundle";
    private static final String K_DISABLED_INTERNAL_IDENTITY = "disabled_internal_bundle_identity";
    private static final String NO_INTERNAL_BUNDLE = "none";
    // 首次初始化验收与旧缓存首页放行是两回事；辅助投屏页始终是可选项。
    private static final String[] NATIVE_PATHS = {
        INDEX, MOCK, VERSION, MANIFEST, ICONS[0], ICONS[1], ICONS[2], ICONS[3], "theme.LICENSE.txt"
    };
    private static final String[] OPTIONAL_PATHS = {
        MANIFEST, ICONS[0], ICONS[1], ICONS[2], ICONS[3], VEHICLE_INFO, "theme.LICENSE.txt"
    };
    private static final long MAX_INTERNAL_BUNDLE = 16 * 1024 * 1024L;
    private static final String[] INTERNAL_PATHS = {
        INDEX, MOCK, VERSION, MANIFEST, "sw.js", "theme.LICENSE.txt",
        ICONS[0], ICONS[1], ICONS[2], ICONS[3]
    };

    private String currentLine() {
        String captured = taskLine.get();
        return captured != null ? captured : panelLine(app);
    }

    private String sourceUrl(String line, int i, String rel) {
        return RemoteSources.sourceUrl(line, i, baseUrl, rel);
    }

    /** 同一目录的导航/读者共用 pin；删除用 CAS 封口，避免「查完无人使用」后读者才进来。 */
    private static final class DirectoryLease {
        private final java.util.concurrent.atomic.AtomicInteger users = new java.util.concurrent.atomic.AtomicInteger();
        boolean pin() {
            int count;
            do { count = users.get(); if (count < 0) return false; }
            while (!users.compareAndSet(count, count + 1));
            return true;
        }
        void unpin() { users.decrementAndGet(); }
        boolean beginDelete() { return users.compareAndSet(0, -1); }
        void endDelete() { users.compareAndSet(-1, 0); }
        boolean inUse() { return users.get() > 0; }
    }
    private static final java.util.concurrent.ConcurrentMap<File, DirectoryLease> DIRECTORY_LEASES =
        new java.util.concurrent.ConcurrentHashMap<>();
    private static DirectoryLease lease(File dir) {
        return DIRECTORY_LEASES.computeIfAbsent(dir.getAbsoluteFile(), ignored -> new DirectoryLease());
    }

    static final class Snapshot {
        final File dir;
        final String build;
        /** 仅表示后台已核对有界文件、格式和 HTML build；不是发布者签名或内容可信证明。 */
        final boolean structurallyValid;
        volatile boolean documentUsable, initializationComplete, retired;
        final DirectoryLease lease;
        final Map<String, VerifiedBytes> content = new HashMap<>();
        final String actualSource;

        Snapshot(File dir, String build) {
            this(dir, build, false, readSource(dir));
        }
        Snapshot(File dir, String build, boolean structurallyValid, String actualSource) {
            this.dir = dir; this.build = build; this.structurallyValid = structurallyValid;
            this.documentUsable = structurallyValid; this.lease = lease(dir);
            this.actualSource = actualSource == null ? "" : actualSource;
        }
        private static String readSource(File dir) {
            try { return new JSONObject(readAll(new File(dir, META))).optString("actualSource", ""); }
            catch (Exception ignored) { return ""; }
        }
    }

    /** 主文档一轮加载的不可变身份；source 只由实际主文档拦截结果确定。 */
    static final class Navigation {
        final String id;
        final String url;
        final Snapshot snapshot;
        volatile String source;
        volatile boolean invalidated;
        private boolean bootNoted;
        private int bootFails;
        private final java.util.concurrent.atomic.AtomicBoolean pinned = new java.util.concurrent.atomic.AtomicBoolean();

        Navigation(String id, String url, Snapshot snapshot) {
            this.id = id;
            this.url = documentUrl(url);
            this.snapshot = snapshot;
            this.source = snapshot == null || "1".equals(Uri.parse(url).getQueryParameter("fallback"))
                ? "network" : "loading";
        }

        void release() {
            if (snapshot != null && pinned.compareAndSet(true, false)) snapshot.lease.unpin();
        }

        boolean matchesReady(String navigationId, String documentUrl, String build) {
            if (invalidated || !id.equals(navigationId) || !url.equals(WebCache.documentUrl(documentUrl))
                || build == null || build.trim().isEmpty()) return false;
            if (!id.equals(Uri.parse(documentUrl).getQueryParameter("_shellNav"))) return false;
            if ("snapshot".equals(source)) return snapshot != null && snapshot.build.equals(build);
            return "network".equals(source);
        }
    }

    interface Progress {
        void onProgress(int percent, long done, long total);
        // 默认空实现保留三参数 lambda；资源序号不是字节进度，也不把本地读取伪装成下载。
        default void onResource(int index, int count) {}
    }

    public interface Callback {
        void onSuccess();

        void onError(String message);
    }

    interface UpdateCallback {
        void onUpdateReady(String build);

        void onNoUpdate();

        void onError(String message);
    }

    private final Context app;
    private final String baseUrl;
    private final File root;
    private final File snapshots;
    private volatile SharedPreferences prefs;
    private static final Object DISK_LOCK = new Object();
    private static final Map<String, CacheState> STATES = new HashMap<>();
    private final CacheState state;
    private static final class CacheState {
        boolean hydrated;
        boolean internalBundlePresent, internalBundlePrepared;
        String internalIdentity = "";
        Snapshot active, pending;
        StaticReset reset;
        final java.util.Set<Snapshot> pinned = new java.util.HashSet<>();
        final Map<String, Snapshot> healthOwners = new HashMap<>();
        final Map<String, Snapshot> discardedHealth = new HashMap<>();
        final java.util.Set<Snapshot> retired = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    }
    private static final class StaticReset {
        final WebCache owner;
        final long generation;
        final Snapshot fallbackActive, fallbackPending;
        final java.util.Set<Snapshot> oldSnapshots;
        final java.util.Set<File> oldDirectories;
        Snapshot candidate;
        boolean completed;
        StaticReset(WebCache owner, long generation, Snapshot active, Snapshot pending,
                    java.util.Set<Snapshot> oldSnapshots, java.util.Set<File> oldDirectories) {
            this.owner = owner; this.generation = generation;
            fallbackActive = active; fallbackPending = pending;
            this.oldSnapshots = oldSnapshots; this.oldDirectories = oldDirectories;
        }
    }
    private void syncStateLocked() { active = state.active; pending = state.pending; }
    private void publishLocked(Snapshot a, Snapshot p) {
        // 先 pin 新指针再放旧指针；同 build 也可能换了目录，不能留给删除者一个空窗。
        if (a != state.active && a != null && !a.lease.pin()) throw new IllegalStateException("snapshot_busy");
        if (p != state.pending && p != null && !p.lease.pin()) {
            if (a != state.active && a != null) a.lease.unpin();
            throw new IllegalStateException("snapshot_busy");
        }
        if (a != state.active && state.active != null) state.active.lease.unpin();
        if (p != state.pending && state.pending != null) state.pending.lease.unpin();
        state.active = a; state.pending = p;
        for (Snapshot snapshot : new Snapshot[] { a, p }) {
            if (snapshot != null) state.healthOwners.putIfAbsent(safeId(snapshot.build), snapshot);
        }
        for (WebCache cache : LIVE) if (cache.state == state) cache.syncStateLocked();
    }
    private void hydrate() {
        prefs = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
        final long generation;
        synchronized (DISK_LOCK) {
            if (state.hydrated) { syncStateLocked(); return; }
            generation = GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L);
        }
        // 完整结构检查只在磁盘线程，不能在主线程构造、promote 或共享锁内读/哈希整包。
        try { ensureCacheDirectories(); } catch (IOException failure) { throw new IllegalStateException(failure); }
        Snapshot a = read(prefs.getString(K_ACTIVE, null)), p = read(prefs.getString(K_PENDING, null));
        if (a == null) a = recoverFromBak();
        synchronized (DISK_LOCK) {
            if (stopped || state.hydrated || generation != GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L)) { syncStateLocked(); return; }
            state.hydrated = true; publishLocked(a, p);
        }
        if (a == null) prefs.edit().remove(K_ACTIVE).apply();
        if (p == null) prefs.edit().remove(K_PENDING).apply();
    }
    private static final ExecutorService DISK_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "web-cache-disk"); t.setDaemon(true); t.setPriority(Thread.NORM_PRIORITY - 1); return t;
    });
    private static final java.util.Set<WebCache> LIVE = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private final String ownerId = java.util.UUID.randomUUID().toString();
    private static final java.util.Map<String, Long> GENERATIONS = new HashMap<>();
    private final ThreadLocal<Long> taskGeneration = new ThreadLocal<>();
    private final ThreadLocal<String> taskLine = new ThreadLocal<>();
    private final ThreadLocal<Long> taskLineEpoch = new ThreadLocal<>();
    private final ThreadLocal<String> htmlSource = new ThreadLocal<>();
    private final ThreadLocal<Progress> nativeProgress = new ThreadLocal<>();
    private final ThreadLocal<Boolean> nativeComplete = new ThreadLocal<>();
    private final ThreadLocal<StaticReset> nativeReset = new ThreadLocal<>();
    private final ThreadLocal<java.util.function.BooleanSupplier> nativeCurrent = new ThreadLocal<>();
    private volatile boolean stopped;
    private volatile HttpURLConnection connection;
    private void execute(Runnable task) {
        if (stopped) throw new java.util.concurrent.RejectedExecutionException("cache stopped");
        DISK_WORKER.execute(() -> {
            if (stopped) return;
            synchronized (DISK_LOCK) {
                syncStateLocked();
                taskGeneration.set(GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L));
            }
            // 网络等待只占后台串行队列，不能拿磁盘锁冻结前台 promote/discard。
            try { taskLine.set(panelLine(app)); } catch (RuntimeException unavailable) { /* hydrate 在任务内报告失败，不能提前丢回调。 */ }
            taskLineEpoch.set(RemoteSources.lineEpoch());
            try { task.run(); } finally { taskGeneration.remove(); taskLine.remove(); taskLineEpoch.remove(); htmlSource.remove(); }
        });
    }
    private volatile Snapshot active;
    private final ThreadLocal<AppLog.Scope> requestScope = new ThreadLocal<>();
    private volatile Snapshot pending;
    private volatile Navigation navigation;
    private final java.util.concurrent.atomic.AtomicBoolean repairRunning =
        new java.util.concurrent.atomic.AtomicBoolean();

    WebCache(Context context, String baseUrl) { this(context, baseUrl, true); }

    WebCache(Context context, String baseUrl, boolean prepareBundle) {
        this.app = context.getApplicationContext();
        this.baseUrl = baseUrl;
        this.root = new File(app.getFilesDir(), "webcache");
        this.snapshots = new File(root, "snapshots");
        synchronized (DISK_LOCK) {
            state = STATES.computeIfAbsent(root.getAbsolutePath(), ignored -> new CacheState());
            LIVE.add(this); syncStateLocked();
        }
        if (prepareBundle) DISK_WORKER.execute(() -> {
            if (!stopped) try { prepareInternalBundle(); }
            catch (Exception failure) { Log.w(TAG, "cache hydration failed; startup will retry"); }
        });
    }

    /**
     * 上次换快照时进程被杀在两次 rename 之间，唯一可用的旧快照只剩 `.bak-<id>`。
     *
     * 为什么必须在这里救（2026-11-04 审查）：`downloadSnapshot` 的顺序是
     * 旧目录 rename 成 `.bak-<id>` → 新目录 rename 成正式名 → 删 `.bak`。
     * 中间被杀时正式目录不存在（active 读成 null），而 `cleanupTmp()` 会把所有
     * `.bak-*` 无条件删掉——用户下次启动既没有新快照也没有旧快照，离线直接白屏，
     * 只能重新联网下载。`.bak` 本来就是"这一份是当前唯一可回退副本"的意思，
     * 只要它校验通过就恢复回正式目录名，别当垃圾清掉。
     *
     * 只恢复**第一份**校验通过的（正常情况下最多一份），其余留给 cleanupTmp 清。
     */
    private Snapshot recoverFromBak() {
        File[] bs = snapshots.listFiles();
        if (bs == null) return null;
        for (File bak : bs) {
            String name = bak.getName();
            if (!name.startsWith(".bak-")) continue;
            String id = name.substring(".bak-".length());
            if (id.isEmpty() || !id.equals(safeId(id))) continue;
            if (!valid(bak)) continue;                       // 半截/损坏的不救，交给清理
            File target = new File(snapshots, id);
            if (target.exists()) continue;                   // 正式目录已经在，没必要救
            if (!bak.renameTo(target)) {
                Log.w(TAG, "recover .bak snapshot failed: " + name);
                continue;
            }
            Snapshot s = read(id);
            if (s == null) continue;
            prefs.edit().putString(K_ACTIVE, id).apply();
            log("recovered", "warn", "从上次中断的换快照中恢复：" + id);
            Log.w(TAG, "recovered active snapshot from " + name);
            return s;
        }
        return null;
    }

    private AppLog.Scope scope() {
        AppLog.Scope scope = requestScope.get();
        if (scope == null) {
            scope = RemoteSources.logScope(app, "web-cache");
            requestScope.set(scope);
        }
        return scope;
    }

    private void log(String phase, String level, String detail) {
        RemoteSources.event(scope(), "background", "panel cache", phase, level, detail);
    }

    /**
     * 面板快照状态（页面状态块 / 爱车页横条用）。
     *
     * state:
     *   idle      还没有可用快照（首启未完成）
     *   latest    已是最新
     *   update    远端有新版但还没下好
     *   ready     **已经下好待重启**（pending 就绪）—— 爱车页横条就是为这个状态加的
     */
    String statusJson() {
        JSONObject o = new JSONObject();
        try {
            Snapshot a = active;
            Snapshot p = pending;
            String cur = a == null ? "" : a.build;
            String pen = p == null ? "" : p.build;
            boolean hasPending = p != null && (a == null || !p.build.equals(a.build));
            o.put("current", cur);
            o.put("pending", pen);
            o.put("state", hasPending ? "ready" : (a == null ? "idle" : "latest"));
            o.put("remote", lastRemoteBuild);
        } catch (Exception ignored) { }
        return o.toString();
    }

    /** 最近一次从远端读到/想更新的 build（未下载成功时用来显示「发现新版本」）。 */
    private volatile String lastRemoteBuild = "";
    Snapshot active() {
        return active;
    }

    boolean hasActive() {
        return active != null;
    }

    boolean hasPending() {
        Snapshot p = pending;
        Snapshot a = active;
        return p != null && (a == null || !p.build.equals(a.build));
    }

    // ---------------- 快照健康（见 K_SNAP_FAIL 的注释） ----------------

    /** 页面每次主文档导航都先固定 URL/id/候选快照；子资源和投屏资料页不进入健康账本。 */
    Navigation prepareNavigation(String id, String url) {
        Navigation n = new Navigation(id, url, active);
        if (n.snapshot != null && n.snapshot.lease.pin()) n.pinned.set(true);
        Navigation old = navigation;
        navigation = n;
        if (old != null) old.release();
        return n;
    }

    void clearNavigation() {
        Navigation old = navigation;
        navigation = null;
        if (old != null) old.release();
        // 只排一次后台收尾；没有等待使用者归零的重试循环。
        if (!stopped) DISK_WORKER.execute(this::cleanupOld);
    }

    /** URL 的 hash 不产生新文档，不参加 ready 的文档身份比较。 */
    static String documentUrl(String url) {
        if (url == null) return "";
        int hash = url.indexOf('#');
        return hash < 0 ? url : url.substring(0, hash);
    }

    boolean isPanelDocument(String url) {
        if (url == null) return false;
        try {
            Uri u = Uri.parse(url);
            // 辅助投屏页不是主面板，不能运行主文档 ready/看门狗协议。
            if (PanelSites.find(u.getHost()) != null) {
                return PanelSites.isAllowedPage(u) && !u.getPath().endsWith("/" + VEHICLE_INFO);
            }
            // 调试用的自定义 baseUrl 不在 PanelSites 里，保留原判定。
            Uri b = Uri.parse(baseUrl);
            if (!eq(u.getScheme(), b.getScheme()) || !eq(u.getHost(), b.getHost()) || port(u) != port(b)) return false;
            String bp = b.getPath() == null ? "/" : b.getPath();
            if (!bp.endsWith("/")) bp += "/";
            String p = u.getPath() == null ? "/" : u.getPath();
            return p.equals(bp) || p.equals(bp + INDEX) || p.equals(bp.substring(0, bp.length() - 1));
        } catch (Exception e) {
            return false;
        }
    }

    /** 每轮只记一次，且只记真正从磁盘返回的主文档；网络 fallback 不能消耗/清除本地失败次数。 */
    int noteBootAttempt(Navigation n) {
        if (n == null) return 0;
        synchronized (n) {
            if (n.bootNoted) return n.bootFails;
            n.bootNoted = true;
            if (n.snapshot == null || !"snapshot".equals(n.source)) return 0;
            synchronized (DISK_LOCK) {
                if (state.retired.contains(n.snapshot)) return 0;
                String buildId = safeId(n.snapshot.build);
                Snapshot discarded = state.discardedHealth.get(buildId);
                if (discarded != null && state.healthOwners.get(buildId) == discarded) {
                    // 清理排队时同 build 已经重新启动：旧账先归零，新账在同一个短锁内接管。
                    prefs.edit().remove(K_SNAP_FAIL + buildId).remove(K_SNAP_REPAIR + buildId).apply();
                    state.discardedHealth.remove(buildId);
                }
                state.healthOwners.put(buildId, n.snapshot);
                String key = K_SNAP_FAIL + buildId;
                n.bootFails = prefs.getInt(key, 0) + 1;
                prefs.edit().putInt(key, n.bootFails).apply();
                return n.bootFails;
            }
        }
    }

    /** 只有这轮实际加载的本地快照、同 build 的 ready 才清账；active 被热切换也不能误清新快照。 */
    void markBootHealthy(Navigation n, String build) {
        if (n == null || !"snapshot".equals(n.source) || n.snapshot == null || !n.snapshot.build.equals(build)) return;
        synchronized (DISK_LOCK) {
            String buildId = safeId(build);
            if (state.retired.contains(n.snapshot) || state.healthOwners.get(buildId) != n.snapshot) return;
            String key = K_SNAP_FAIL + buildId;
            if (prefs.getInt(key, 0) != 0) prefs.edit().remove(key).apply();
        }
    }

    private boolean needsRepair(Snapshot s) {
        return s != null && (!valid(s.dir)
            || prefs.getBoolean(K_SNAP_REPAIR + safeId(s.build), false)
            || prefs.getInt(K_SNAP_FAIL + safeId(s.build), 0) > 0);
    }

    private void noteNetworkFallback(Navigation n) {
        if (n == null || n.snapshot == null) return;
        synchronized (DISK_LOCK) {
            String buildId = safeId(n.snapshot.build);
            if (state.retired.contains(n.snapshot) || state.healthOwners.get(buildId) != n.snapshot) return;
            prefs.edit().putBoolean(K_SNAP_REPAIR + buildId, true).apply();
        }
    }

    /** 网络页运行成功不证明坏磁盘健康；在后台重新下载它报的 build，即使 active 恰好同 build。 */
    void repairAfterNetworkReady(String build) {
        if (build == null || build.trim().isEmpty() || !repairRunning.compareAndSet(false, true)) return;
        final AppLog.Scope scope = RemoteSources.logScope(app, "panel-repair");
        execute(() -> {
            requestScope.set(scope);
            try {
                if (internalBundlePresent()) return;
                String versionJson = fetchVersion();
                if (!build.equals(parseBuild(versionJson))) throw new IOException("ready build mismatch");
                downloadSnapshot(build, versionJson, null, true);
                // 磁盘文件已原子替换，旧失败次数不属于这份新下载；下次本地启动重新记账。
                prefs.edit().remove(K_SNAP_REPAIR + safeId(build)).remove(K_SNAP_FAIL + safeId(build)).apply();
                cleanupOld();
                Log.i(TAG, "network-ready snapshot repaired: " + build);
            } catch (Exception e) {
                Log.w(TAG, "network-ready snapshot repair failed");
            } finally {
                requestScope.remove();
                repairRunning.set(false);
            }
        });
    }

    /**
     * 这个失败次数算不算"快照坏了"。**纯函数**，方便离线单测（见 test/cache-recovery-smoke.mjs 里
     * 那份真 javac 编译的运行）；判定口径只在这里一处。
     */
    static boolean isUnhealthy(int bootFails) {
        return bootFails >= MAX_BOOT_FAILS;
    }

    /**
     * 启动 N 次都没 ready 的快照判定为坏：删掉它与它的健康记录，返回是否真的丢了。
     *
     * 丢掉之后 active 为 null → 主文档放行网络（intercept 里 `if (s == null) return null`），
     * 下次启动会走 initializeAsync 重新下载一份干净的。**账号数据不在这个目录里**
     * （`files/panel_store.json` 是独立的），所以这一步不会碰登录态。
     */
    boolean discardUnhealthyActive() {
        Snapshot a = active;
        SharedPreferences p = prefs;
        if (a == null || p == null || !isUnhealthy(p.getInt(K_SNAP_FAIL + safeId(a.build), 0))) return false;
        discardActive(); return true;
    }

    /** 前台只作废引用和世代；文件清理留给共享磁盘队列，绝不阻塞点击。 */
    void discardActive() {
        final Snapshot oldActive, oldPending;
        final long clearGeneration;
        synchronized (DISK_LOCK) {
            syncStateLocked(); oldActive = active; oldPending = pending;
            clearGeneration = GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L) + 1;
            GENERATIONS.put(root.getAbsolutePath(), clearGeneration);
            for (Snapshot snapshot : new Snapshot[] { oldActive, oldPending }) {
                if (snapshot == null) continue;
                state.retired.add(snapshot);
                String buildId = safeId(snapshot.build);
                if (state.healthOwners.get(buildId) == snapshot) state.discardedHealth.put(buildId, snapshot);
            }
            state.hydrated = true; publishLocked(null, null);
        }
        DISK_WORKER.execute(() -> {
            if (prefs == null) prefs = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
            synchronized (DISK_LOCK) {
                // 排队的旧清理只处理自己丢弃的世代；不得抹掉另一实例后来发布的同 build 健康账。
                if (clearGeneration == GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L)) {
                    SharedPreferences.Editor edit = prefs.edit();
                    if (state.active == null) edit.remove(K_ACTIVE);
                    if (state.pending == null) edit.remove(K_PENDING);
                    for (Snapshot snapshot : new Snapshot[] { oldActive, oldPending }) {
                        if (snapshot == null) continue;
                        String buildId = safeId(snapshot.build);
                        if (state.discardedHealth.get(buildId) == snapshot && state.healthOwners.get(buildId) == snapshot) {
                            edit.remove(K_SNAP_FAIL + buildId).remove(K_SNAP_REPAIR + buildId);
                            state.discardedHealth.remove(buildId);
                            state.healthOwners.remove(buildId);
                        }
                    }
                    edit.apply();
                }
            }
            if (oldActive != null && !inUse(oldActive.dir) && oldActive.lease.beginDelete()) {
                try { deleteTree(oldActive.dir); } finally { oldActive.lease.endDelete(); }
            }
            if (oldPending != null && !inUse(oldPending.dir) && oldPending.lease.beginDelete()) {
                try { deleteTree(oldPending.dir); } finally { oldPending.lease.endDelete(); }
            }
            cleanupOld();
        });
    }

    /** APK 自带内测网页；回调在共享磁盘 worker，调用方负责切回 UI 线程。无 asset 时成功但不改快照。 */
    public void prepareInternalBundleAsync(Callback callback) {
        try {
            execute(() -> {
                try { prepareInternalBundle(); if (!stopped) callback.onSuccess(); }
                catch (Exception failure) { if (!stopped) callback.onError(readable(failure)); }
            });
        } catch (java.util.concurrent.RejectedExecutionException unavailable) { callback.onError("cache_unavailable"); }
    }

    private boolean internalBundlePresent() {
        synchronized (DISK_LOCK) { return state.internalBundlePresent; }
    }

    /** 只允许 APK 签名覆盖的固定 asset，不接受文件路径、URL 或外部存储输入。 */
    private String internalBundleIdentity() throws IOException {
        boolean present = false;
        for (String asset : app.getAssets().list("")) if (INTERNAL_BUNDLE.equals(asset)) { present = true; break; }
        if (!present) return NO_INTERNAL_BUNDLE;
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            long total = 0;
            try (InputStream asset = app.getAssets().open(INTERNAL_BUNDLE)) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = asset.read(buffer)) != -1) {
                    checkTransfer();
                    if (count > MAX_INTERNAL_BUNDLE - total) throw new IOException("internal bundle limit");
                    digest.update(buffer, 0, count); total += count;
                }
            }
            StringBuilder identity = new StringBuilder();
            for (byte value : digest.digest()) identity.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            return identity.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IOException(impossible); }
    }

    private boolean internalBundleDisabled(String identity) throws IOException {
        if (!prefs.getBoolean(K_DISABLE_INTERNAL_BUNDLE, false)) return false;
        String disabled = prefs.getString(K_DISABLED_INTERNAL_IDENTITY, "");
        if (disabled.isEmpty()) {
            // 旧 bool 的首次迁移必须保持禁用；不能把「还没记录身份」解释成新包并复活。
            if (!NO_INTERNAL_BUNDLE.equals(identity)) {
                if (!prefs.edit().putString(K_DISABLED_INTERNAL_IDENTITY, identity).commit())
                    throw new IOException("cache_checkpoint_failed");
            }
            return true;
        }
        return disabled.equals(identity);
    }

    private boolean prepareInternalBundle() throws IOException {
        prefs = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
        String identity = internalBundleIdentity();
        boolean present = !NO_INTERNAL_BUNDLE.equals(identity);
        boolean disabled = internalBundleDisabled(identity);
        hydrate();
        checkTransfer();
        synchronized (DISK_LOCK) {
            if (state.reset != null) throw new IOException("snapshot_busy");
            state.internalBundlePresent = present && !disabled;
            state.internalIdentity = identity;
        }
        if (!present || disabled) {
            restoreBeforeInternalBundle();
            return false;
        }
        synchronized (DISK_LOCK) {
            if (state.internalBundlePrepared && active != null && !active.retired
                && active.dir.getName().equals(prefs.getString(K_INTERNAL_ID, ""))
                && identity.equals(prefs.getString(K_INTERNAL_IDENTITY, ""))) return true;
        }
        requireCompatibleEngine();
        ensureCacheDirectories();
        File tmp = new File(root, ".tmp-" + ownerId + "-internal-" + java.util.UUID.randomUUID());
        File destination = null;
        boolean published = false;
        try {
            requireSafePath(tmp);
            if (!tmp.mkdirs()) throw new IOException("cache_unavailable");
            try (InputStream asset = app.getAssets().open(INTERNAL_BUNDLE)) { extractInternalBundle(asset, tmp); }
            String build = validateInternalSnapshot(tmp);
            String installedId = prefs.getString(K_INTERNAL_ID, "");
            Snapshot installed = identity.equals(prefs.getString(K_INTERNAL_IDENTITY, ""))
                && build.equals(prefs.getString(K_INTERNAL_BUILD, "")) ? read(installedId) : null;
            if (installed != null) {
                try {
                    if (!build.equals(validateInternalSnapshot(installed.dir))) installed = null;
                } catch (IOException invalid) { installed = null; }
            }
            if (installed != null) {
                activateInternalBundle(installed, build);
                return true;
            }
            // 独立最终目录：永不覆盖同 build 的远端快照，失败和断电都保留旧正式目录。
            destination = new File(snapshots, "internal-" + java.util.UUID.randomUUID());
            requireSafePath(destination);
            checkTransfer();
            if (destination.exists()) throw new IOException("snapshot_busy");
            if (!tmp.renameTo(destination)) throw new IOException("cache rename failed");
            Snapshot candidate = new Snapshot(destination, build, true, "apk:" + INTERNAL_BUNDLE);
            candidate.initializationComplete = true;
            activateInternalBundle(candidate, build);
            published = true;
            return true;
        } finally {
            deleteTree(tmp);
            if (!published && destination != null && !inUse(destination)) deleteTree(destination);
        }
    }

    private static boolean internalPath(String path) {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.contains("..")
            || path.indexOf(92) >= 0 || path.contains(":")) return false;
        for (String allowed : INTERNAL_PATHS) if (allowed.equals(path)) return true;
        return false;
    }

    /** 限制解压后的字节而非 zip 声明长度；不创建目录条目，不跟随链接，每次写入都过原路径闸门。 */
    private void extractInternalBundle(InputStream asset, File tmp) throws IOException {
        java.util.Set<String> seen = new java.util.HashSet<>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(asset))) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                String path = entry.getName();
                if (entry.isDirectory() || !internalPath(path) || !seen.add(path)) throw new IOException("invalid internal bundle path");
                File out = new File(tmp, path), parent = out.getParentFile();
                requireSafePath(parent); requireSafePath(out);
                if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("cache_unavailable");
                long written = 0;
                try (FileOutputStream stream = new FileOutputStream(out)) {
                    int count;
                    while ((count = zip.read(buffer)) != -1) {
                        checkTransfer();
                        if (count > MAX_ASSET - written || count > MAX_INTERNAL_BUNDLE - total) throw new IOException("internal bundle limit");
                        requireSafePath(out);
                        stream.write(buffer, 0, count); written += count; total += count;
                    }
                    if (written == 0) throw new IOException("empty internal bundle asset");
                    stream.getFD().sync();
                }
                zip.closeEntry();
            }
        }
        if (seen.size() != INTERNAL_PATHS.length) throw new IOException("incomplete internal bundle");
        String build = parseBuild(decodeText(new ValidationFile(root.getParentFile(), tmp, VERSION).readBounded(MAX_VERSION)));
        if (build == null) throw new IOException("invalid internal bundle build");
        // meta 由壳生成，不接受 zip 自报的可信状态；版本和 HTML 仍交给原结构校验。
        writeText(new File(tmp, META), "{\"build\":" + JSONObject.quote(build)
            + ",\"actualSource\":\"apk:" + INTERNAL_BUNDLE + "\"}");
    }

    private String validateInternalSnapshot(File dir) throws IOException {
        String build = validateSnapshot(dir);
        long total = 0;
        for (String path : INTERNAL_PATHS) {
            ValidationFile file = new ValidationFile(root.getParentFile(), dir, path);
            byte[] bytes = file.readBounded(MAX_ASSET);
            total += bytes.length;
            if (total > MAX_INTERNAL_BUNDLE) throw new IOException("internal bundle limit");
            validateContent(path, bytes, build);
            file.checkUnchanged();
        }
        String metaBuild = parseBuild(decodeText(new ValidationFile(root.getParentFile(), dir, META).readBounded(MAX_VERSION)));
        if (!build.equals(metaBuild)) throw new IOException("internal bundle meta mismatch");
        return build;
    }

    private void pinSnapshotLocked(Snapshot snapshot) {
        if (snapshot != null && state.pinned.add(snapshot) && !snapshot.lease.pin()) {
            state.pinned.remove(snapshot); throw new IllegalStateException("snapshot_busy");
        }
    }

    private void unpinSnapshotLocked(Snapshot snapshot) {
        if (snapshot != null && state.pinned.remove(snapshot)) snapshot.lease.unpin();
    }

    private void retireLocked(Snapshot snapshot) {
        if (snapshot != null) { snapshot.retired = true; state.retired.add(snapshot); }
    }

    /** commit 是磁盘 IO；只在 worker、共享短锁之外落盘，失败恢复的是当下指针而非旧捕获值。 */
    private void restorePointers() {
        Snapshot a, p;
        synchronized (DISK_LOCK) { a = state.active; p = state.pending; }
        SharedPreferences.Editor restore = prefs.edit();
        if (a == null) restore.remove(K_ACTIVE); else restore.putString(K_ACTIVE, a.dir.getName());
        if (p == null) restore.remove(K_PENDING); else restore.putString(K_PENDING, p.dir.getName());
        restore.commit();
    }

    private void activateInternalBundle(Snapshot candidate, String build) throws IOException {
        Snapshot oldActive = read(prefs.getString(K_INTERNAL_OLD_ACTIVE, null));
        Snapshot oldPending = read(prefs.getString(K_INTERNAL_OLD_PENDING, null));
        String prefsInternalId = prefs.getString(K_INTERNAL_ID, "");
        String prefsInternalBuild = prefs.getString(K_INTERNAL_BUILD, "");
        String previousIdentity = prefs.getString(K_INTERNAL_IDENTITY, "");
        boolean first = prefsInternalId.isEmpty();
        synchronized (DISK_LOCK) {
            checkTransfer(); syncStateLocked();
            if (state.reset != null) throw new IOException("snapshot_busy");
            if (first) { oldActive = active; oldPending = pending; }
        }
        SharedPreferences.Editor edit = prefs.edit().putString(K_ACTIVE, candidate.dir.getName()).remove(K_PENDING)
            .putString(K_INTERNAL_ID, candidate.dir.getName()).putString(K_INTERNAL_BUILD, build)
            .putString(K_INTERNAL_IDENTITY, state.internalIdentity);
        if (first) {
            if (oldActive != null) edit.putString(K_INTERNAL_OLD_ACTIVE, oldActive.dir.getName());
            if (oldPending != null) edit.putString(K_INTERNAL_OLD_PENDING, oldPending.dir.getName());
        }
        try {
            if (!edit.commit()) throw new IOException("cache_checkpoint_failed");
            checkTransfer();
            synchronized (DISK_LOCK) {
                checkTransfer();
                if (state.reset != null) throw new IOException("snapshot_busy");
                pinSnapshotLocked(oldActive); pinSnapshotLocked(oldPending);
                candidate.initializationComplete = true;
                publishLocked(candidate, null);
                state.internalBundlePrepared = true;
            }
        } catch (IOException failure) {
            restorePointers();
            SharedPreferences.Editor restore = prefs.edit();
            if (first) restore.remove(K_INTERNAL_ID).remove(K_INTERNAL_BUILD).remove(K_INTERNAL_IDENTITY)
                .remove(K_INTERNAL_OLD_ACTIVE).remove(K_INTERNAL_OLD_PENDING);
            else restore.putString(K_INTERNAL_ID, prefsInternalId).putString(K_INTERNAL_BUILD, prefsInternalBuild)
                .putString(K_INTERNAL_IDENTITY, previousIdentity);
            restore.commit();
            throw failure;
        }
    }

    /** 正式 APK 或同包明确禁用时只恢复远端回退，不再把被禁用的内部页面自动设为 active。 */
    private void restoreBeforeInternalBundle() throws IOException {
        String id = prefs.getString(K_INTERNAL_ID, "");
        if (id.isEmpty()) return;
        Snapshot oldActive = read(prefs.getString(K_INTERNAL_OLD_ACTIVE, null));
        Snapshot oldPending = read(prefs.getString(K_INTERNAL_OLD_PENDING, null));
        boolean restore;
        synchronized (DISK_LOCK) { checkTransfer(); syncStateLocked(); restore = active == null || active.dir.getName().equals(id); }
        SharedPreferences.Editor edit = prefs.edit();
        if (restore) {
            if (oldActive == null) edit.remove(K_ACTIVE); else edit.putString(K_ACTIVE, oldActive.dir.getName());
            if (oldPending == null) edit.remove(K_PENDING); else edit.putString(K_PENDING, oldPending.dir.getName());
        }
        edit.remove(K_INTERNAL_ID).remove(K_INTERNAL_BUILD).remove(K_INTERNAL_IDENTITY)
            .remove(K_INTERNAL_OLD_ACTIVE).remove(K_INTERNAL_OLD_PENDING);
        if (!edit.commit()) { restorePointers(); throw new IOException("cache_checkpoint_failed"); }
        try {
            synchronized (DISK_LOCK) {
                checkTransfer();
                Snapshot internal = state.active;
                if (restore) { publishLocked(oldActive, oldPending); retireLocked(internal); }
                for (Snapshot pinned : new java.util.ArrayList<>(state.pinned)) unpinSnapshotLocked(pinned);
                state.internalBundlePrepared = false;
            }
        } catch (IOException cancelled) { restorePointers(); throw cancelled; }
    }

    /** 冷启动先探测固定 APK asset；成功导入后才让 Main 捕获快照身份。 */
    void prepareStartupAsync(Runnable ready) {
        prepareStartupAsync(ready, ignored -> { });
    }

    void prepareStartupAsync(Runnable ready, java.util.function.Consumer<String> failed) {
        execute(() -> {
            try {
                // 构造时 prefs/文件系统可能短暂不可用；失败不能永久消费启动闸门。
                boolean internal = prepareInternalBundle();
                if (!internal) promotePendingAtStartup();
                discardUnhealthyActive();
                if (!stopped) ready.run();
            } catch (Exception failure) {
                if (!stopped) failed.accept(readable(failure));
            }
        });
    }

    boolean promotePendingAtStartup() { return promotePendingNow() != null; }

    /** pending 已在后台检查结构；前台只交换引用，后续拦截仍检查实际修订字节。 */
    Snapshot promotePendingNow() {
        final Snapshot p;
        synchronized (DISK_LOCK) {
            syncStateLocked(); p = pending;
            if (state.internalBundlePresent || state.reset != null) return null;
            if (p == null || !p.structurallyValid || (active != null && p.build.equals(active.build))) return null;
            publishLocked(p, null);
        }
        DISK_WORKER.execute(() -> {
            if (prefs == null) prefs = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
            synchronized (DISK_LOCK) {
                if (state.active != p) return;
                prefs.edit().putString(K_ACTIVE, p.dir.getName()).remove(K_PENDING).apply();
            }
            cleanupOld();
        });
        return p;
    }

    /** 首次启动/缓存损坏：下载并激活一个完整快照。 */
    void initializeAsync(Progress progress, Callback cb) {
        final AppLog.Scope scope = RemoteSources.logScope(app, "panel-initialize");
        execute(() -> {
            requestScope.set(scope);
            String outcome = "end";
            log("start", "info", "initialize");
            try {
                if (prepareInternalBundle()) { cb.onSuccess(); return; }
                if (active != null && !needsRepair(active)) { cb.onSuccess(); return; }
                String versionJson = fetchVersion();
                String build = parseBuild(versionJson);
                if (build == null) throw new IOException("version.json 没有 build");
                // 首启只等 index.html：manifest/图标不是页面渲染的前置条件，等它们
                // 会让首屏白等 4~5 个 RTT。先把页面放出来，资源在同一个 worker 里继续补。
                Snapshot s = downloadSnapshot(build, versionJson, progress, false);
                cleanupOld();
                cb.onSuccess();
                downloadOptionalAssets(s.dir, build, null);
                s.initializationComplete = validateCompleteSnapshot(s);
                Log.i(TAG, "optional assets ready: " + build);
            } catch (Exception e) {
                outcome = "failed";
                Log.w(TAG, "initialize failed");
                cb.onError(readable(e));
            } finally {
                log("end", "failed".equals(outcome) ? "err" : "info", "outcome=" + outcome);
                requestScope.remove();
            }
        });
    }

    private Snapshot remoteFallback(Snapshot snapshot) {
        if (snapshot == null || snapshot.actualSource.startsWith("apk:") || snapshot.dir.getName().startsWith("internal-")) return null;
        return read(snapshot.dir.getName());
    }

    /** 后台先退役一代引用；唯一可用的远端旧快照 pin 到事务结束，绝不整棵删 snapshots。 */
    private StaticReset resetStaticResources(java.util.function.BooleanSupplier current) throws IOException {
        checkTransfer();
        if (!current.getAsBoolean()) throw new IOException("cancelled");
        hydrate(); ensureCacheDirectories();
        String identity = internalBundleIdentity();
        Snapshot oldActive = active, oldPending = pending;
        Snapshot fallbackActive = remoteFallback(oldActive), fallbackPending = remoteFallback(oldPending);
        if (fallbackActive == null) fallbackActive = remoteFallback(read(prefs.getString(K_INTERNAL_OLD_ACTIVE, null)));
        if (fallbackPending == null) fallbackPending = remoteFallback(read(prefs.getString(K_INTERNAL_OLD_PENDING, null)));
        java.util.Set<File> directories = new java.util.HashSet<>();
        File[] children = snapshots.listFiles();
        if (children == null) throw new IOException("unreadable_directory");
        java.util.Collections.addAll(directories, children);
        children = root.listFiles();
        if (children == null) throw new IOException("unreadable_directory");
        for (File child : children) if (child.getName().startsWith(".tmp-")) directories.add(child);
        final StaticReset reset;
        synchronized (DISK_LOCK) {
            checkTransfer();
            if (!current.getAsBoolean()) throw new IOException("cancelled");
            if (state.reset != null) throw new IOException("snapshot_busy");
            long generation = GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L) + 1;
            GENERATIONS.put(root.getAbsolutePath(), generation); taskGeneration.set(generation);
            java.util.Set<Snapshot> old = new java.util.HashSet<>(state.healthOwners.values());
            old.addAll(state.pinned);
            if (state.active != null) old.add(state.active);
            if (state.pending != null) old.add(state.pending);
            for (WebCache live : LIVE) if (live.state == state && live.navigation != null && live.navigation.snapshot != null)
                old.add(live.navigation.snapshot);
            reset = new StaticReset(this, generation, fallbackActive, fallbackPending, old, directories);
            state.reset = reset; nativeReset.set(reset);
            pinSnapshotLocked(fallbackActive); pinSnapshotLocked(fallbackPending);
        }
        SharedPreferences.Editor edit = prefs.edit().putBoolean(K_DISABLE_INTERNAL_BUNDLE, true)
            .putString(K_DISABLED_INTERNAL_IDENTITY, identity)
            .remove(K_ACTIVE).remove(K_PENDING).remove(K_INTERNAL_ID).remove(K_INTERNAL_BUILD).remove(K_INTERNAL_IDENTITY)
            .remove(K_INTERNAL_OLD_ACTIVE).remove(K_INTERNAL_OLD_PENDING).remove(K_BG_CHECK_AT);
        // 进程被杀也只会恢复远端回退；同 APK 内测包不会经 active 指针绕过禁用。
        if (fallbackActive != null) edit.putString(K_ACTIVE, fallbackActive.dir.getName());
        if (fallbackPending != null) edit.putString(K_PENDING, fallbackPending.dir.getName());
        for (String key : prefs.getAll().keySet())
            if (key.startsWith(K_SNAP_FAIL) || key.startsWith(K_SNAP_REPAIR)) edit.remove(key);
        if (!edit.commit()) throw new IOException("cache_checkpoint_failed");
        synchronized (DISK_LOCK) {
            checkTransfer();
            for (Snapshot snapshot : reset.oldSnapshots) retireLocked(snapshot);
            for (Snapshot pinned : new java.util.ArrayList<>(state.pinned))
                if (pinned != fallbackActive && pinned != fallbackPending) unpinSnapshotLocked(pinned);
            for (WebCache live : LIVE) if (live.state == state && live.navigation != null) live.navigation.invalidated = true;
            state.healthOwners.clear(); state.discardedHealth.clear();
            state.internalBundlePresent = false; state.internalBundlePrepared = false;
            state.hydrated = true; publishLocked(null, null);
        }
        cleanupResetDirectories(reset);
        checkTransfer();
        return reset;
    }

    private void cleanupResetDirectories(StaticReset reset) {
        for (File dir : reset.oldDirectories) {
            try {
                requireSafePath(dir);
                if (dir.getParentFile().equals(snapshots)) deleteSnapshotDirectory(dir);
                else deleteManagedTree(dir, 0);
            } catch (IOException failure) {
                // 删除失败只是残留，不能拿它抹掉唯一回退副本或否定已下载的新快照。
                Log.w(TAG, "retired cache cleanup deferred");
            }
        }
    }

    private void finishStaticReset(StaticReset reset, boolean success) throws IOException {
        if (reset == null || reset.completed) return;
        Snapshot a = success ? reset.candidate : reset.fallbackActive;
        Snapshot p = success ? null : reset.fallbackPending;
        if (success && (a == null || !a.initializationComplete)) throw new IOException("incomplete_snapshot");
        boolean current;
        synchronized (DISK_LOCK) {
            current = state.reset == reset && reset.generation == GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L);
        }
        if (success) checkTransfer();
        if (current) {
            SharedPreferences.Editor edit = prefs.edit();
            if (a == null) edit.remove(K_ACTIVE); else edit.putString(K_ACTIVE, a.dir.getName());
            if (p == null) edit.remove(K_PENDING); else edit.putString(K_PENDING, p.dir.getName());
            if (!edit.commit() && success) throw new IOException("cache_checkpoint_failed");
        }
        synchronized (DISK_LOCK) {
            if (success) checkTransfer();
            if (state.reset == reset) {
                if (reset.generation == GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L)) {
                    publishLocked(a, p);
                    if (success) {
                        retireLocked(reset.fallbackActive); retireLocked(reset.fallbackPending);
                        state.healthOwners.clear();
                        if (a != null) state.healthOwners.put(safeId(a.build), a);
                    }
                }
                for (Snapshot snapshot : reset.oldSnapshots) retireLocked(snapshot);
                for (Snapshot pinned : new java.util.ArrayList<>(state.pinned)) unpinSnapshotLocked(pinned);
                state.internalBundlePresent = false; state.internalBundlePrepared = false;
                state.reset = null;
            }
            reset.completed = true;
        }
        if (!success && reset.candidate != null) deleteSnapshotDirectory(reset.candidate.dir);
        cleanupResetDirectories(reset);
    }

    /** 旧有效缓存首页可离线进入；完整性结果由后台读/下载产生，UI 这里只读内存、不碰磁盘。 */
    boolean canEnterActive() {
        Snapshot a = active;
        return a != null && a.structurallyValid && a.documentUsable && !a.retired && !stopped;
    }

    /** 仅表示首次初始化必需集合已在后台验过；不承诺可选 vehicle-info 页离线可用。 */
    boolean hasCompleteActive() {
        Snapshot a = active;
        return a != null && a.structurallyValid && a.documentUsable && !a.retired && !stopped
            && a.initializationComplete;
    }

    private boolean validateInitializedResources(Snapshot snapshot) {
        try {
            // index/build/mock 已由这一轮 validateSnapshot 验过，不能为完整标记再整包读一遍。
            String[] paths = snapshot.actualSource.startsWith("apk:") ? INTERNAL_PATHS : NATIVE_PATHS;
            for (String path : paths) {
                if (INDEX.equals(path)) continue;
                ValidationFile file = new ValidationFile(root.getParentFile(), snapshot.dir, path);
                if (!MOCK.equals(path) && !VERSION.equals(path)) validateContent(path, file.readBounded(MAX_ASSET), snapshot.build);
                file.checkUnchanged();
            }
            return true;
        } catch (IOException invalid) { return false; }
    }

    private boolean validateCompleteSnapshot(Snapshot snapshot) {
        try {
            if (!snapshot.build.equals(validateSnapshot(snapshot.dir))) return false;
            return validateInitializedResources(snapshot);
        } catch (IOException invalid) { return false; }
    }

    /** force 明确清空静态资源后联网；账号、设置、历史以及 BootHealth 都不在清理范围。 */
    void initializeNativeAsync(boolean force, Progress progress, Callback cb) {
        initializeNativeAsync(force, progress, cb, () -> true);
    }

    void initializeNativeAsync(boolean force, Progress progress, Callback cb,
                               java.util.function.BooleanSupplier current) {
        try { execute(() -> {
            requestScope.set(RemoteSources.logScope(app, "panel-native-initialize"));
            nativeProgress.set(progress); nativeComplete.set(true); nativeCurrent.set(current);
            boolean success = false;
            String error = null;
            try {
                if (force) resetStaticResources(current);
                else if (prepareInternalBundle() && hasCompleteActive()) {
                    checkTransfer(); success = true;
                }
                if (!success) {
                    checkTransfer();
                    if (!force && hasCompleteActive() && !needsRepair(active)) success = true;
                    else {
                        String versionJson = fetchVersion();
                        String build = parseBuild(versionJson);
                        if (build == null) throw new IOException("invalid version build");
                        Snapshot downloaded = downloadSnapshot(build, versionJson, progress, true);
                        checkTransfer();
                        if (!downloaded.initializationComplete) throw new IOException("incomplete_snapshot");
                        StaticReset reset = nativeReset.get();
                        if (reset != null) finishStaticReset(reset, true);
                        else promotePendingNow();
                        checkTransfer();
                        if (!hasCompleteActive()) throw new IOException("incomplete_snapshot");
                        prefs.edit().remove(K_SNAP_REPAIR + safeId(build)).remove(K_SNAP_FAIL + safeId(build)).apply();
                        cleanupOld(); success = true;
                    }
                }
            } catch (Exception failure) { error = readable(failure); }
            finally {
                StaticReset reset = nativeReset.get();
                if (!success && reset != null && !reset.completed) {
                    try { finishStaticReset(reset, false); }
                    catch (Exception failure) { Log.w(TAG, "cache reset rollback failed"); }
                }
                nativeReset.remove(); nativeCurrent.remove(); nativeComplete.remove(); nativeProgress.remove(); requestScope.remove();
            }
            if (!stopped && current.getAsBoolean()) {
                if (success) cb.onSuccess(); else cb.onError(error == null ? "cache_unavailable" : error);
            }
        }); } catch (java.util.concurrent.RejectedExecutionException unavailable) { cb.onError("cache_unavailable"); }
    }

    /** 先同步作废提交资格，再在独立线程断网，UI 不等待磁盘队列或网络锁。 */
    void cancelNative() {
        stopped = true;
        clearNavigation();
        HttpURLConnection c = connection;
        if (c != null) {
            Thread cancel = new Thread(c::disconnect, "web-cache-native-cancel");
            cancel.setDaemon(true); cancel.start();
        }
    }

    /** 手动检查页面版本：只取远端 build，不下载；下载交给 restartPage 的 checkForUpdateAsync。 */
    String remoteBuild() throws IOException {
        requestScope.set(RemoteSources.logScope(app, "panel-check-manual"));
        try {
            requireCompatibleEngine();
            String line = panelLine(app);
            // 手动查询只读所选通道的小清单，不等待后台下载队列或串行镜像兜底。
            String url = RemoteSources.sourceUrl(line, 0, baseUrl, VERSION) + "?_=" + System.currentTimeMillis();
            String versionJson = RemoteSources.fetchTextOnce(url, MAX_VERSION, 5000,
                requestScope.get(), null, -1, "cf".equals(line));
            String build = parseBuild(versionJson);
            if (build == null) throw new IOException("面板版本信息无效");
            return build;
        } finally { requestScope.remove(); }
    }

    String pendingBuild() {
        Snapshot p = pending;
        return p == null ? "" : p.build;
    }

    /** 后台检查更新；远端 build 与 active/pending 都不同才下载。 */
    void checkForUpdateAsync(UpdateCallback cb) {
        final AppLog.Scope scope = RemoteSources.logScope(app, "panel-update");
        execute(() -> {
            requestScope.set(scope);
            String outcome = "end";
            // 2026-11-03 日志审计：这条以前每次检查都记 start + end 两条，
            // 而"检查完是最新版"本来就是常态——30 分钟一次、每次 2 条、detail 恒为
            // update_check/outcome=end，占日志却零信息量（真机 30 分钟 29 条）。
            // 现在只有失败才记（那才需要事后追）；成功检查不写日志。
            try {
                if (prepareInternalBundle()) { cb.onNoUpdate(); return; }
                String versionJson = fetchVersion();
                String build = parseBuild(versionJson);
                if (build == null) {
                    cb.onNoUpdate();
                    return;
                }
                Snapshot a = active;
                if (a != null && build.equals(a.build) && !needsRepair(a)) {
                    lastRemoteBuild = "";
                    clearPendingIfDifferent(build);
                    cb.onNoUpdate();
                    return;
                }
                Snapshot p = pending;
                if (p != null && build.equals(p.build) && valid(p.dir)) {
                    cb.onUpdateReady(build);
                    return;
                }
                lastRemoteBuild = build;
                Snapshot s = downloadSnapshot(build, versionJson, null, true);
                if (active != null && active.dir.equals(s.dir)) {
                    prefs.edit().remove(K_SNAP_REPAIR + safeId(build)).remove(K_SNAP_FAIL + safeId(build)).apply();
                    cb.onNoUpdate(); return;
                }
                cleanupOld();
                Log.i(TAG, "update ready: " + build);
                cb.onUpdateReady(build);
            } catch (Exception e) {
                outcome = "failed";
                Log.w(TAG, "update check failed");
                cb.onError(readable(e));
            } finally {
                if ("failed".equals(outcome)) log("end", "err", "update_check_failed");
                requestScope.remove();
            }
        });
    }

    /** 后台静默检查的最小间隔：30 分钟一次，别把节流外的流量花在 version.json 上。 */
    private static final long BG_CHECK_INTERVAL_MS = 30 * 60_000L;

    /**
     * 后台静默更新面板（2026-10-19）：由 MonitorService 的周期 tick 调用。
     * 检查远端 build → 不同就整包下载成 pending → 用户下次空闲（页面无弹层/无输入）时
     * 由 MainActivity 的 idleTick 自动切过去并 reload——全程无感，不打扰使用。
     * 30 分钟节流（K_BG_CHECK_AT）；已有 pending 时只刷新时间戳、不重复下载。
     */
    void backgroundCheck() {
        // 服务可在没有 Activity 时独立起跑；只停面板下载，不影响车况/账号后台任务。
        // 2026-11-06：UNKNOWN 不再算不兼容，旧内核由网页闸门劝离（见 blocksDownload）。
        if (WebViewCompatibility.blocksDownload(WebViewCompatibility.inspect())) return;
        long now = System.currentTimeMillis();
        if (prefs == null) return;
        long last = prefs.getLong(K_BG_CHECK_AT, 0L);
        if (now - last < BG_CHECK_INTERVAL_MS) return;
        prefs.edit().putLong(K_BG_CHECK_AT, now).apply();
        if (hasPending()) return;   // 已有就绪的更新等着应用，不用再查
        checkForUpdateAsync(new UpdateCallback() {
            @Override public void onUpdateReady(String build) {
                Log.i(TAG, "background panel update ready: " + build + "（空闲时自动应用）");
            }
            @Override public void onNoUpdate() { /* 已是最新：静默 */ }
            @Override public void onError(String message) {
                Log.w(TAG, "background panel check failed");
            }
        });
    }

    /**
     * 后台补齐 active 快照缺的 manifest/图标。首启时这些资源不挡页面，进程可能没等它们下完
     * 就被杀；下次启动补一次，避免离线时一直缺图标（页面本身不依赖它们）。
     */
    void ensureOptionalAssetsAsync() {
        Snapshot a = active;
        if (a == null || stopped || a.retired) return;
        final AppLog.Scope scope = RemoteSources.logScope(app, "panel-optional-assets");
        execute(() -> {
            requestScope.set(scope);
            if (!a.lease.pin()) { requestScope.remove(); return; }
            try {
                checkTransfer();
                if (a.retired) return;
                // 缺失与格式检查、下载和完整验收共用集合，全部留在后台；不能只查 manifest/图标。
                downloadOptionalAssets(a.dir, a.build, null);
                a.initializationComplete = validateCompleteSnapshot(a);
                Log.i(TAG, "optional assets repaired: " + a.build);
            } catch (IOException cancelled) { /* 取消这一轮即可，不排无限补齐重试。 */ }
            finally { a.lease.unpin(); requestScope.remove(); }
        });
    }

    /** 与下载共用 worker：清理不能删除下载中的 .tmp，也不能换 active 或重载页面。 */
    void manageSnapshots(boolean clear, java.util.function.Consumer<String> callback) {
        final long deadline = System.currentTimeMillis() + 14_000L;
        try {
            execute(() -> {
                String error = "";
                try {
                    if (System.currentTimeMillis() > deadline) throw new IOException("snapshot_busy");
                    if (clear) {
                        if (java.nio.file.Files.isSymbolicLink(root.toPath()) || java.nio.file.Files.isSymbolicLink(snapshots.toPath()))
                            throw new IOException("unsafe_path");
                        java.util.Set<String> keep = new java.util.HashSet<>();
                        Snapshot a = active, p = pending;
                        Navigation n = navigation;
                        if (a != null) keep.add(a.dir.getCanonicalPath());
                        if (p != null) keep.add(p.dir.getCanonicalPath());
                        if (n != null && n.snapshot != null) keep.add(n.snapshot.dir.getCanonicalPath());
                        File[] old = snapshots.listFiles();
                        if (snapshots.exists() && old == null) throw new IOException("unreadable_directory");
                        if (old != null) for (File file : old) {
                            if (!keep.contains(file.getCanonicalPath()) && !file.getName().startsWith(".bak-"))
                                deleteSnapshotDirectory(file);
                        }
                        File[] temporary = root.listFiles();
                        if (temporary == null) throw new IOException("unreadable_directory");
                        for (File file : temporary) if (file.getName().startsWith(".tmp-" + ownerId + "-")) deleteManagedTree(file, 0);
                    }
                } catch (Exception failure) { error = "snapshot_clear_failed"; }
                callback.accept(error);
            });
        } catch (java.util.concurrent.RejectedExecutionException stopped) { callback.accept("cache_unavailable"); }
    }

    private static boolean inUse(File file) {
        if (lease(file).inUse()) return true;
        synchronized (DISK_LOCK) {
            for (CacheState state : STATES.values()) {
                for (Snapshot snapshot : state.pinned) if (snapshot.dir.equals(file)) return true;
            }
            for (WebCache cache : LIVE) {
                Snapshot a = cache.active, p = cache.pending; Navigation n = cache.navigation;
                if ((a != null && a.dir.equals(file)) || (p != null && p.dir.equals(file))
                    || (n != null && n.snapshot != null && n.snapshot.dir.equals(file))) return true;
            }
            return false;
        }
    }

    private void deleteSnapshotDirectory(File dir) throws IOException {
        requireSafePath(dir);
        DirectoryLease lease = lease(dir);
        if (inUse(dir) || !lease.beginDelete()) return;
        try { deleteManagedTree(dir, 0); }
        finally { lease.endDelete(); }
    }

    private static void deleteManagedTree(File file, int depth) throws IOException {
        if (depth > 32 || java.nio.file.Files.isSymbolicLink(file.toPath())) throw new IOException("unsafe_path");
        if (!file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) throw new IOException("unreadable_directory");
            for (File child : children) deleteManagedTree(child, depth + 1);
        }
        java.nio.file.Files.delete(file.toPath());
    }

    void shutdown() {
        stopped = true;
        clearNavigation();
        HttpURLConnection c = connection; if (c != null) c.disconnect();
    }

    // ---------------- WebView 拦截 ----------------

    WebResourceResponse intercept(WebResourceRequest req) {
        if (req == null || !"GET".equalsIgnoreCase(req.getMethod())) return null;
        Uri u = req.getUrl();
        if (u == null) return null;
        // 2026-11-06：两个域名互相 301 之后，同一个面板可能从不同 host 请求资源。
        // 这里按**URL 自己所属的站点**取 basePath，而不是固定用启动时的 baseUrl：
        //   · github.io 那份根在 /zeeho-3d-models/；
        //   · 独立域名那份挂在 /。
        // 只认 PanelSites 里列出的 host；自定义调试 baseUrl 走下面的兼容分支。
        String bp;
        PanelSites.Site site = PanelSites.find(u.getHost());
        if (site != null) {
            if (!PanelSites.isPanelUrl(u)) return null;
            bp = site.basePath;
        } else {
            Uri b = Uri.parse(baseUrl);
            if (!eq(u.getScheme(), b.getScheme()) || !eq(u.getHost(), b.getHost()) || port(u) != port(b)) {
                return null;
            }
            bp = b.getPath() == null ? "/" : b.getPath();
            if (!bp.endsWith("/")) bp += "/";
        }
        String p = u.getPath() == null ? "/" : u.getPath();
        if (p.equals(bp.substring(0, bp.length() - 1))) p = bp;
        if (!p.startsWith(bp)) return null;
        String rel = p.substring(bp.length());

        if (rel.isEmpty() || INDEX.equals(rel)) {
            Navigation n = navigation;
            boolean tracked = req.isForMainFrame() && n != null && n.url.equals(documentUrl(u.toString()))
                && n.id.equals(u.getQueryParameter("_shellNav"));
            if ("1".equals(u.getQueryParameter("fallback")) && !internalBundlePresent()) {
                if (tracked) { noteNetworkFallback(n); n.source = "network"; }
                return networkResponse(INDEX);
            }
            Snapshot s = tracked ? n.snapshot : active;
            WebResourceResponse r = s == null ? null : cachedResponse(s, INDEX, "text/html");
            if (tracked) {
                n.source = r == null ? "network" : "snapshot";
                if (r != null) noteBootAttempt(n); else noteNetworkFallback(n);
            }
            return r != null ? r : networkResponse(INDEX);
        }
        if ("sw.js".equals(rel)) return textResponse(404, "Not Found", "application/javascript", "");
        if (cachePath(rel)) {
            Navigation n = navigation;
            Snapshot s = n == null ? active : "network".equals(n.source) ? null : n.snapshot;
            String mime = rel.endsWith(".html") ? "text/html" : rel.endsWith(".png") ? "image/png"
                : rel.endsWith(".json") ? "application/json" : rel.endsWith(".webmanifest") ? "application/manifest+json" : "text/plain";
            WebResourceResponse response = s == null ? null : cachedResponse(s, rel, mime);
            return response != null ? response : networkResponse(rel);
        }
        // CF 缺资源不能让逻辑 origin 的 WebView 请求悄悄返回 GitHub。
        if (rel.endsWith(".html") || rel.endsWith(".js") || rel.endsWith(".css") || rel.startsWith("icons/")) return networkResponse(rel);
        return null;
    }

    /** 网络兜底不落盘，不借用旧快照身份；线路变化后的旧响应不能交付。 */
    private WebResourceResponse networkResponse(String rel) {
        if (rel.isEmpty() || rel.startsWith("/") || rel.contains("..") || rel.indexOf(92) >= 0 || rel.contains("%"))
            return textResponse(404, "Not Found", "text/plain", "");
        String line = panelLine(app);
        taskLine.set(line); taskLineEpoch.set(RemoteSources.lineEpoch());
        synchronized (DISK_LOCK) { taskGeneration.set(GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L)); }
        try {
            requireCompatibleEngine();
            for (int i = 0; i < RemoteSources.count(line); i++) {
                HttpURLConnection c = null;
                try {
                    c = openGet(sourceUrl(line, i, rel) + "?_=" + System.currentTimeMillis(), i == 0 ? 15000 : 6000, "identity");
                    byte[] bytes;
                    try (InputStream in = c.getInputStream()) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; int count;
                        while ((count = in.read(buffer)) != -1) {
                            if (out.size() + count > MAX_ASSET) throw new IOException("asset limit");
                            checkTransfer(); out.write(buffer, 0, count);
                        }
                        bytes = out.toByteArray();
                    }
                    checkTransfer();
                    String mime = rel.endsWith(".html") ? "text/html" : rel.endsWith(".js") ? "application/javascript"
                        : rel.endsWith(".css") ? "text/css" : rel.endsWith(".png") ? "image/png"
                        : rel.endsWith(".json") ? "application/json" : rel.endsWith(".webmanifest") ? "application/manifest+json" : "text/plain";
                    return new WebResourceResponse(mime, mime.startsWith("image/") ? null : "utf-8", 200, "OK",
                        Map.of("Cache-Control", "no-store", "Content-Length", String.valueOf(bytes.length)), new ByteArrayInputStream(bytes));
                } catch (IOException failure) { /* 只在当前线路内尝试其他源。 */ }
                finally { if (c != null) c.disconnect(); }
            }
        } catch (IOException failure) { /* 传输失败，不是发布认证失败。 */ }
        finally { taskLine.remove(); taskLineEpoch.remove(); taskGeneration.remove(); connection = null; requestScope.remove(); }
        return textResponse(502, "Bad Gateway", "text/plain", "network_unavailable");
    }

    private static boolean cachePath(String path) {
        if (INDEX.equals(path) || VERSION.equals(path) || MOCK.equals(path) || MANIFEST.equals(path)
            || VEHICLE_INFO.equals(path) || "theme.LICENSE.txt".equals(path)) return true;
        for (String icon : ICONS) if (icon.equals(path)) return true;
        return false;
    }
    private static final class VerifiedBytes {
        final String revision;
        final byte[] bytes;
        VerifiedBytes(String revision, byte[] bytes) { this.revision = revision; this.bytes = bytes; }
    }
    private WebResourceResponse cachedResponse(Snapshot snapshot, String path, String mime) {
        if (!snapshot.structurallyValid || !cachePath(path) || !snapshot.lease.pin()) return null;
        try {
            synchronized (snapshot.content) {
                ValidationFile file = new ValidationFile(root.getParentFile(), snapshot.dir, path);
                String revision = file.revision.size() + ":" + file.revision.lastModifiedTime() + ":" + file.revision.fileKey();
                VerifiedBytes cached = snapshot.content.get(path);
                if (cached == null || !revision.equals(cached.revision)) {
                    byte[] bytes = file.readBounded(VERSION.equals(path) ? MAX_VERSION : MAX_ASSET);
                    validateContent(path, bytes, snapshot.build);
                    cached = new VerifiedBytes(revision, bytes);
                    snapshot.content.put(path, cached);
                } else file.checkUnchanged();
                if (INDEX.equals(path)) snapshot.documentUsable = true;
                Map<String, String> headers = new HashMap<>();
                headers.put("Cache-Control", "no-store"); headers.put("Content-Length", String.valueOf(cached.bytes.length));
                // 返回同一不可变字节；pin 只保护读盘窗口，已交付的流不再依赖目录存活。
                return new WebResourceResponse(mime, mime.startsWith("image/") ? null : "utf-8", 200, "OK",
                    headers, new ByteArrayInputStream(cached.bytes));
            }
        } catch (IOException failure) {
            if (!VEHICLE_INFO.equals(path)) snapshot.initializationComplete = false;
            if (INDEX.equals(path)) snapshot.documentUsable = false;
            return null;
        } finally { snapshot.lease.unpin(); }
    }

    /** f 是否真的位于 dir 之内（canonical 路径前缀比较，挡掉 ../ 逃逸）。 */
    private static boolean inside(File dir, File f) {
        try {
            String base = dir.getCanonicalPath() + File.separator;
            return f.getCanonicalPath().startsWith(base);
        } catch (Exception e) {
            return false;
        }
    }

    private WebResourceResponse fileResponse(File f, String mime) {
        if (f == null || !f.isFile()) return null;
        try {
            Map<String, String> h = new HashMap<>();
            h.put("Cache-Control", "no-store");
            h.put("Content-Length", String.valueOf(f.length()));
            String encoding = mime.startsWith("image/") ? null : "utf-8";
            return new WebResourceResponse(mime, encoding, 200, "OK", h, new FileInputStream(f));
        } catch (Exception e) {
            return null;
        }
    }

    private WebResourceResponse textResponse(int code, String reason, String mime, String body) {
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "no-store");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        h.put("Content-Length", String.valueOf(bytes.length));
        return new WebResourceResponse(mime, "utf-8", code, reason, h, new ByteArrayInputStream(bytes));
    }

    // ---------------- 下载 / 校验 ----------------

    /**
     * 只改线路偏好，**不下载任何东西**：线路决定下一次面板更新 / APK 更新从哪条源取，
     * 当前快照与正在显示的页面都不动，所以这一步是瞬时的。
     *
     * 为什么不再预下载整套资源（2026-11-07 用户要求）：两条线路发布的是同一份 build
     * （实测 CF 与 GitHub 的 version.json 完全一致），切线路时重下 3MB 首页再原子替换快照，
     * 在国内镜像上要几十秒到一分钟，换来的只是"来源字段"变了；内容本来就一样。
     *
     * 返回空串表示成功，否则是给界面看的错误码（与其它线路接口同格式）。
     */
    String switchLine(String line) {
        if (!("github".equals(line) || "cf".equals(line))) return "bad_line";
        synchronized (DISK_LOCK) {
            if (stopped) return "cache_unavailable";
            if (prefs == null) prefs = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
            String previous = panelLine(app);
            // commit 而不是 apply：界面要靠返回值确认真的落盘，失败必须如实报错。
            if (!prefs.edit().putString(K_PANEL_LINE, line).commit()) {
                // Android commit(false) 仍可能改掉内存里的值；显式写回旧线路，
                // 不能让界面显示成切好了、实际下次更新还是走老源。
                prefs.edit().putString(K_PANEL_LINE, previous).commit();
                return "cache_checkpoint_failed";
            }
            // 线路世代推进：在飞的清单/公告请求与更新检查据此作废。
            // 同线路也要落盘（记「已选过」），但内容没变，不必作废在飞请求。
            if (!line.equals(previous)) RemoteSources.invalidateLine();
            return "";
        }
    }

    private Snapshot downloadSnapshot(String build, String versionJson, Progress progress,
                                      boolean withOptional) throws IOException {
        if (internalBundlePresent()) throw new IOException("internal_bundle_active");
        cleanupTmp();
        if (!build.equals(parseBuild(versionJson))) throw new IOException("invalid version build");
        ensureCacheDirectories();
        String id = safeId(build) + "-" + java.util.UUID.randomUUID();
        File tmp = new File(root, ".tmp-" + ownerId + "-" + id);
        File finalDir = new File(snapshots, id);
        boolean kept = false;
        try {
            deleteTree(tmp);
            if (!tmp.mkdirs()) throw new IOException("无法创建缓存目录");
            // 每次下载用唯一目录；同 build 的回退/导航也不改名、不覆盖，失败仍保留旧完整字节。

            downloadAsset(INDEX, new File(tmp, INDEX), build, progress);
            downloadAsset(MOCK, new File(tmp, MOCK), build, null);
            writeText(new File(tmp, VERSION), versionJson);
            long indexBytes = new File(tmp, INDEX).length();
            if (Boolean.TRUE.equals(nativeComplete.get())) {
                for (String path : NATIVE_PATHS) {
                    if (INDEX.equals(path) || MOCK.equals(path) || VERSION.equals(path)) continue;
                    File out = new File(tmp, path), parent = out.getParentFile();
                    requireSafePath(parent);
                    if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("cache_unavailable");
                    downloadAsset(path, out, build, progress);
                }
            } else if (withOptional) downloadOptionalAssets(tmp, build, progress);

            JSONObject meta = new JSONObject();
            meta.put("build", build);
            meta.put("createdAt", System.currentTimeMillis());
            meta.put("actualSource", htmlSource.get() == null ? "" : htmlSource.get());
            writeText(new File(tmp, META), meta.toString());

            validateSnapshot(tmp);
            Snapshot staged = new Snapshot(tmp, build, true, htmlSource.get());
            staged.initializationComplete = validateInitializedResources(staged);
            if (Boolean.TRUE.equals(nativeComplete.get()) && !staged.initializationComplete)
                throw new IOException("incomplete_snapshot");
            checkTransfer();
            requireSafePath(finalDir);
            if (finalDir.exists() || !tmp.renameTo(finalDir)) throw new IOException("cache rename failed");
            Snapshot verifiedSnapshot = new Snapshot(finalDir, build, true, htmlSource.get());
            verifiedSnapshot.initializationComplete = staged.initializationComplete;
            StaticReset reset = nativeReset.get();
            if (reset != null) {
                synchronized (DISK_LOCK) {
                    checkTransfer();
                    if (state.reset != reset) throw new IOException("cache_generation_cancelled");
                    reset.candidate = verifiedSnapshot;
                }
            } else {
                Snapshot current;
                boolean activate;
                synchronized (DISK_LOCK) {
                    checkTransfer(); current = state.active;
                    activate = !withOptional || current == null || current.build.equals(build);
                }
                SharedPreferences.Editor edit = prefs.edit();
                if (activate) edit.putString(K_ACTIVE, id).remove(K_PENDING);
                else edit.putString(K_PENDING, id);
                try {
                    if (!edit.commit()) throw new IOException("cache_checkpoint_failed");
                    synchronized (DISK_LOCK) {
                        checkTransfer();
                        if (state.reset != null) throw new IOException("snapshot_busy");
                        publishLocked(activate ? verifiedSnapshot : current, activate ? null : verifiedSnapshot);
                    }
                } catch (IOException failure) { restorePointers(); throw failure; }
            }
            kept = true;
            log("ready", "ok", "snapshot_saved");
            Log.i(TAG, "snapshot ready: " + build
                + " wireBytes=" + indexBytes
                + " htmlBytes=" + new File(finalDir, INDEX).length());
            return verifiedSnapshot;
        } catch (Exception e) {
            deleteTree(tmp);
            if (!kept) try { deleteSnapshotDirectory(finalDir); } catch (IOException ignored) { /* 失败候选可留待下轮后台清理。 */ }
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException(e);
        }
    }

    private void downloadOptionalAssets(File dir, String build, Progress progress) {
        if (internalBundlePresent()) return;
        java.util.Set<String> paths = new java.util.LinkedHashSet<>();
        for (String required : NATIVE_PATHS)
            if (!INDEX.equals(required) && !VERSION.equals(required)) paths.add(required);
        java.util.Collections.addAll(paths, OPTIONAL_PATHS);
        for (String rel : paths) {
            File out = new File(dir, rel), part = new File(out.getPath() + ".part");
            try {
                checkTransfer();
                if (!inside(root, out)) throw new IOException("unsafe_path");
                if (out.isFile()) {
                    try { validateContent(rel, new ValidationFile(root.getParentFile(), dir, rel).readBounded(MAX_ASSET), build); continue; }
                    catch (IOException invalid) { /* 格式不通过才重新补资源。 */ }
                }
                requireSafePath(out); requireSafePath(part);
                File parent = out.getParentFile();
                if (parent != null) requireSafePath(parent);
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cache_unavailable");
                downloadAsset(rel, part, build, progress);
                checkTransfer(); requireSafePath(out); requireSafePath(part);
                // .part 的验证按目标 rel，而非临时后缀；原子移动成功前读者只见旧完整文件。
                java.nio.file.Files.move(part.toPath(), out.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException failure) { part.delete(); log("optional_failed", "warn", "asset=" + rel); }
        }
    }

    /** 只数真正联网的原生资源；version 已在循环前获取，落盘不另算下载项。 */
    private void notifyNativeResource(String rel) throws IOException {
        Progress observer = nativeProgress.get();
        if (!Boolean.TRUE.equals(nativeComplete.get()) || observer == null) return;
        int index = 0, count = 0;
        for (String path : NATIVE_PATHS) {
            if (VERSION.equals(path)) continue;
            ++count;
            if (path.equals(rel)) index = count;
        }
        if (index == 0) return;
        checkTransfer();
        observer.onResource(index, count);
    }

    /** 每个资源都使用冻结线路的候选表；保留格式检查，不做发布验签或 hash pin。 */
    private void downloadAsset(String rel, File out, String build, Progress progress) throws IOException {
        if (!cachePath(rel)) throw new IOException("invalid asset path");
        // 转换资源时先清界面旧字节；镜像重试留在同一序号，不增加资源数。
        notifyNativeResource(rel);
        String line = currentLine();
        IOException last = null;
        for (int i = 0; i < RemoteSources.count(line); i++) {
            checkTransfer();
            String url = sourceUrl(line, i, rel) + "?_=" + System.currentTimeMillis();
            try {
                downloadTo(url, out, (done, total) -> {
                    Progress observer = nativeProgress.get();
                    if (observer != null) observer.onProgress(total > 0 ? percent(done, total, 0, 100) : -1, done, total);
                    else if (progress != null) progress.onProgress(percent(done, total, 0, 100), done, total);
                }, i == 0 ? 15000 : 6000);
                validateContent(rel, new ValidationFile(root.getParentFile(), out.getParentFile(), out.getName()).readBounded(MAX_ASSET), build);
                checkTransfer();
                if (INDEX.equals(rel)) htmlSource.set(url);
                return;
            } catch (IOException failure) { out.delete(); last = failure; }
        }
        throw new IOException("all sources failed: " + rel, last);
    }

    private void checkTransfer() throws IOException {
        java.util.function.BooleanSupplier current = nativeCurrent.get();
        if (stopped || Thread.currentThread().isInterrupted() || (current != null && !current.getAsBoolean()))
            throw new IOException("cancelled");
        synchronized (DISK_LOCK) {
            Long generation = taskGeneration.get(), epoch = taskLineEpoch.get();
            if ((generation != null && generation.longValue() != GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L))
                || (epoch != null && epoch.longValue() != RemoteSources.lineEpoch())
                || (taskLine.get() != null && !taskLine.get().equals(panelLine(app)))) throw new IOException("cache_generation_cancelled");
        }
    }

    /** 重定向显式受限为最多五跳；CF 不出域，其余只认统一源表的根路径。 */
    private HttpURLConnection openGet(String url, int connectMs, String encoding) throws IOException {
        return openGet(url, connectMs, encoding, null);
    }

    private HttpURLConnection openGet(String url, int connectMs, String encoding,
                                    AppLog.Request observation) throws IOException {
        String current = url;
        for (int hop = 0; hop <= 5; hop++) {
            checkTransfer();
            HttpURLConnection c = observation == null
                    ? NetworkHttp.open(new URL(current), "web_cache")
                    : (HttpURLConnection) new URL(current).openConnection();
            connection = c;
            try {
                checkTransfer();
                c.setConnectTimeout(connectMs); c.setReadTimeout(Math.max(8000, connectMs * 2));
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("Accept-Encoding", encoding);
                c.setRequestProperty("Cache-Control", "no-cache"); c.setRequestProperty("User-Agent", "ZeehoWebNext");
                if (observation != null) observation.sent();
                int code = c.getResponseCode();
                RemoteSources.logHeaders(observation, code);
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    if (hop == 5) throw new IOException("redirect limit");
                    current = RemoteSources.redirectTarget(current, c.getHeaderField("Location"), "cf".equals(currentLine()));
                    c.disconnect(); continue;
                }
                if (code != 200) throw new IOException("HTTP " + code);
                checkTransfer(); return c;
            } catch (IOException | RuntimeException failure) { c.disconnect(); throw failure; }
        }
        throw new IOException("redirect limit");
    }

    private void downloadTo(String url, File out, ProgressFn fn) throws IOException {
        downloadTo(url, out, fn, 15000);
    }

    /**
     * connectMs：连接超时。主源给 15s（国内正常也就 1~3s）；镜像给**更短**的，
     * 否则一个死掉的镜像会白耗 15s —— 4 个源各试 2 次就是两分钟，用户只会觉得卡住。
     */
    private void downloadTo(String url, File out, ProgressFn fn, int connectMs) throws IOException {
        requireCompatibleEngine();
        HttpURLConnection c = null;
        AppLog.Request observation = RemoteSources.startLog(scope(), "panel artifact", "GET", url, null);
        boolean finished = false;
        long written = 0;
        try {
            requireSafePath(out);
            c = openGet(url, connectMs, "gzip", observation);
            int code = 200;
            long len = c.getContentLengthLong();
            CountingInputStream counting = new CountingInputStream(
                new BufferedInputStream(c.getInputStream()));
            PushbackInputStream pb = new PushbackInputStream(counting, 2);
            byte[] magic = new byte[2];
            int m = pb.read(magic);
            if (m > 0) pb.unread(magic, 0, m);
            boolean gz = m == 2 && (magic[0] & 0xff) == 0x1f && (magic[1] & 0xff) == 0x8b;
            InputStream in = gz ? new GZIPInputStream(pb) : pb;
            try (InputStream src = in; OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                long last = 0;
                while ((n = src.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    written += n;
                    if (written > MAX_ASSET) throw new IOException("asset limit");
                    checkTransfer();
                    long done = counting.getCount();
                    long now = System.currentTimeMillis();
                    if (fn != null && (now - last >= 80 || (len > 0 && done >= len))) {
                        last = now;
                        fn.onBytes(done, len);
                    }
                }
                checkTransfer();
                if (os instanceof FileOutputStream) ((FileOutputStream) os).getFD().sync();
                if (fn != null) fn.onBytes(counting.getCount(), len);
            }
            RemoteSources.finishLog(observation, code, "wireBytes=" + counting.getCount(), true, written, false);
            finished = true;
        } catch (IOException | RuntimeException failure) {
            if (!finished) RemoteSources.failLog(observation, failure);
            throw failure;
        } finally {
            if (c != null) c.disconnect();
            connection = null;
        }
    }

    /** 统计从网络实际读到的字节（gzip 时是压缩后的传输量，用来显示进度）。 */
    private static final class CountingInputStream extends FilterInputStream {
        private long count;

        CountingInputStream(InputStream in) {
            super(in);
        }

        long getCount() {
            return count;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) count++;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) count += n;
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long s = super.skip(n);
            if (s > 0) count += s;
            return s;
        }
    }

    /** 最后一层流量闸门覆盖初始化、更新、补资源和线路切换，不能因没有前台宿主绕过去。 */
    private static void requireCompatibleEngine() throws IOException {
        if (WebViewCompatibility.blocksDownload(WebViewCompatibility.inspect())) throw new IOException("webview_incompatible");
    }

    private String fetchText(String url, int max) throws IOException {
        return fetchText(url, max, 15000);
    }

    private String fetchText(String url, int max, int connectMs) throws IOException {
        requireCompatibleEngine();
        HttpURLConnection c = null;
        AppLog.Request observation = RemoteSources.startLog(scope(), "panel manifest", "GET", url, null);
        boolean finished = false;
        try {
            c = openGet(url, connectMs, "identity", observation);
            int code = 200;
            byte[] bytes;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > max) throw new IOException("manifest limit");
                    checkTransfer();
                }
                bytes = bos.toByteArray();
            }
            RemoteSources.finishLog(observation, code, "", true, bytes.length, bytes.length > max);
            finished = true;
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException failure) {
            if (!finished) RemoteSources.failLog(observation, failure);
            throw failure;
        } finally {
            if (c != null) c.disconnect();
            connection = null;
        }
    }

    /** version.json 的相对路径（带时间戳防缓存）；实际走哪个源由 fetchTextFallback 决定。 */
    private String versionRel() {
        return VERSION;
    }

    /** 小清单保留主源竞速与缓存镜像兜底；CF 线路只允许 CF 候选。 */
    private String fetchVersion() throws IOException {
        requireCompatibleEngine();
        final boolean owned = taskLine.get() == null;
        if (owned) { taskLine.set(panelLine(app)); taskLineEpoch.set(RemoteSources.lineEpoch()); }
        try {
            checkTransfer();
            String json = RemoteSources.fetchTextRace(currentLine(), baseUrl, versionRel(), MAX_VERSION,
                body -> parseBuild(body) != null);
            checkTransfer();
            return json;
        } finally { if (owned) { taskLine.remove(); taskLineEpoch.remove(); } }
    }

    private static String parseBuild(String json) {
        try {
            Object value = new JSONObject(json).opt("build");
            if (!(value instanceof String)) return null;
            String build = (String) value;
            if (safeId(build).startsWith(".")) return null;
            if (build.isEmpty() || build.length() > 160 || !build.equals(build.trim()) || ".".equals(build) || "..".equals(build)) return null;
            for (int i = 0; i < build.length(); i++) if (Character.isISOControl(build.charAt(i))) return null;
            return build;
        } catch (Exception e) { return null; }
    }

    private static String parseBuildMeta(String html) {
        Matcher m = BUILD_META.matcher(html);
        return m.find() ? m.group(1) : null;
    }

    private static int percent(long done, long total, int base, int span) {
        if (total <= 0 || done <= 0) return base;
        int p = (int) Math.min(100, done * 100 / total);
        return Math.min(base + span, base + p * span / 100);
    }

    private Snapshot read(String id) {
        if (id == null || id.isEmpty() || !id.equals(safeId(id)) || id.startsWith(".")) return null;
        File dir = new File(snapshots, id);
        try {
            String build = validateSnapshot(dir);
            Snapshot snapshot = new Snapshot(dir, build, true, Snapshot.readSource(dir));
            snapshot.initializationComplete = validateInitializedResources(snapshot);
            return snapshot;
        } catch (IOException failure) { return null; }
    }

    private boolean valid(File dir) {
        try { validateSnapshot(dir); return true; }
        catch (IOException failure) { return false; }
    }

    /** 普通缓存只核对结构；legacy 允许 meta build，旧 signed 清单不参与授权也不妨碍迁移。 */
    private String validateSnapshot(File dir) throws IOException {
        requireSafePath(dir);
        if (!dir.isDirectory()) throw new IOException("invalid snapshot directory");
        ValidationFile index = new ValidationFile(root.getParentFile(), dir, INDEX);
        ValidationFile identity = new ValidationFile(root.getParentFile(), dir, new File(dir, VERSION).exists() ? VERSION : META);
        String build = parseBuild(decodeText(identity.readBounded(MAX_VERSION)));
        if (build == null) throw new IOException("invalid snapshot build");
        validateContent(INDEX, index.readBounded(MAX_ASSET), build);
        // 旧单文件快照可能没有外置 mock，存在时仍须符合普通 JSON 格式。
        ValidationFile mock = null;
        if (new File(dir, MOCK).exists()) {
            mock = new ValidationFile(root.getParentFile(), dir, MOCK);
            validateContent(MOCK, mock.readBounded(MAX_ASSET), build);
        }
        index.checkUnchanged(); identity.checkUnchanged();
        if (mock != null) mock.checkUnchanged();
        return build;
    }

    private static String decodeText(byte[] bytes) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException invalid) { throw new IOException("invalid UTF-8", invalid); }
    }

    private static void validateContent(String path, byte[] bytes, String build) throws IOException {
        if (bytes.length == 0 || bytes.length > MAX_ASSET) throw new IOException("asset limit");
        if (path.endsWith(".png")) {
            byte[] magic = { (byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a };
            if (bytes.length < magic.length) throw new IOException("invalid PNG");
            for (int i = 0; i < magic.length; i++) if (bytes[i] != magic[i]) throw new IOException("invalid PNG");
            return;
        }
        String text = decodeText(bytes);
        if (INDEX.equals(path)) {
            if (!build.equals(parseBuildMeta(text))) throw new IOException("HTML build mismatch");
        } else if (VERSION.equals(path)) {
            if (bytes.length > MAX_VERSION || !build.equals(parseBuild(text))) throw new IOException("version build mismatch");
        } else if (MOCK.equals(path) || MANIFEST.equals(path)) {
            try { new JSONObject(text); } catch (Exception invalid) { throw new IOException("invalid JSON asset", invalid); }
        } else if (VEHICLE_INFO.equals(path) && !text.toLowerCase(java.util.Locale.ROOT).contains("<html")) {
            throw new IOException("invalid HTML asset");
        }
    }

    private void ensureCacheDirectories() throws IOException {
        requireSafePath(root); requireSafePath(snapshots);
        if (!snapshots.isDirectory() && !snapshots.mkdirs()) throw new IOException("cache_unavailable");
    }

    private void requireSafePath(File file) throws IOException {
        requireSafePath(root.getParentFile(), file);
    }

    /** files 以上可有系统别名；私有边界本身和内部节点仍不能是链接，也不能逃出真实边界。 */
    private static void requireSafePath(File filesBoundary, File file) throws IOException {
        if (filesBoundary == null || file == null) throw new IOException("unsafe_path");
        java.nio.file.Path boundary = filesBoundary.toPath().toAbsolutePath().normalize();
        java.nio.file.Path target = file.toPath().toAbsolutePath().normalize();
        if (!target.startsWith(boundary)) throw new IOException("unsafe_path");
        // 必须按 lexical 节点走到边界；canonical 相等不能提前停，内部链接可能指回根。
        for (java.nio.file.Path p = target; ; p = p.getParent()) {
            if (java.nio.file.Files.isSymbolicLink(p)) throw new IOException("unsafe_path");
            if (p.equals(boundary)) break;
        }
        if (!file.getCanonicalFile().toPath().startsWith(filesBoundary.getCanonicalFile().toPath()))
            throw new IOException("unsafe_path");
    }

    private void writeText(File file, String text) throws IOException {
        requireSafePath(file);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8)); out.getFD().sync();
        }
    }

    /** 只在本轮后台检查中存活；没有跨轮文件修订豁免，也不把打开的 FD 交给 Snapshot。 */
    private static final class ValidationFile {
        final File filesBoundary;
        final File file;
        final java.nio.file.attribute.BasicFileAttributes revision;

        // 仅兼容静态快照来源读取；仍检查 dir 本身，不能 canonicalize 后抹掉链接节点。
        ValidationFile(File dir, String path) throws IOException {
            this(dir, dir, path);
        }

        ValidationFile(File filesBoundary, File dir, String path) throws IOException {
            this.filesBoundary = filesBoundary;
            file = new File(dir, path);
            requireSafePath(filesBoundary, file);
            if (!inside(dir, file)) throw new IOException("invalid snapshot path");
            revision = attributes();
            if (!revision.isRegularFile()) throw new IOException("invalid snapshot file");
        }

        private java.nio.file.attribute.BasicFileAttributes attributes() throws IOException {
            return java.nio.file.Files.readAttributes(file.toPath(),
                java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        }

        void checkUnchanged() throws IOException {
            requireSafePath(filesBoundary, file);
            java.nio.file.attribute.BasicFileAttributes now = attributes();
            if (!now.isRegularFile() || now.size() != revision.size()
                || !now.lastModifiedTime().equals(revision.lastModifiedTime())
                || !java.util.Objects.equals(now.fileKey(), revision.fileKey())) {
                throw new IOException("snapshot revision changed");
            }
        }

        byte[] readBounded(long limit) throws IOException {
            if (revision.size() > limit || revision.size() > Integer.MAX_VALUE) throw new IOException("asset limit");
            try (InputStream in = new FileInputStream(file)) {
                // 已通过上限与修订检查的长度可精确预分配，避免扩容额外复制整份 HTML。
                ByteArrayOutputStream out = new ByteArrayOutputStream((int) revision.size());
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    // 以起读修订的长度为上限，增长中的文件不能先分配整包再检查。
                    if (count > revision.size() - out.size()) throw new IOException("snapshot size changed");
                    out.write(buffer, 0, count);
                }
                if (out.size() != revision.size()) throw new IOException("snapshot size changed");
                checkUnchanged();
                return out.toByteArray();
            }
        }
    }

    private void clearPendingIfDifferent(String build) {
        Snapshot p;
        synchronized (DISK_LOCK) {
            try { checkTransfer(); } catch (IOException cancelled) { return; }
            syncStateLocked(); p = pending;
            Long expected = taskGeneration.get();
            if (p == null || p.build.equals(build)
                || (expected != null && expected.longValue() != GENERATIONS.getOrDefault(root.getAbsolutePath(), 0L))) return;
            publishLocked(active, null);
            prefs.edit().remove(K_PENDING).apply();
        }
        try { deleteSnapshotDirectory(p.dir); }
        catch (IOException failure) { Log.w(TAG, "pending cache cleanup deferred"); }
    }

    private void cleanupTmp() {
        File[] files = root.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.getName().startsWith(".tmp-" + ownerId + "-")) deleteTree(file);
        }
        // .bak 是老版本中断交换留下的唯一回退；仍由 recoverFromBak 处理，不能当下载垃圾删。
    }

    /** 只保留 active/pending；旧快照不再留一份回退，省约 0.7MB（用户 2026-10-18 定的取舍）。 */
    private void cleanupOld() {
        // 只在后台磁盘队列遍历/清理；引用检查用短锁，不让构造/promote 等目录删除。
        File[] files = snapshots.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (!file.isDirectory() || file.getName().startsWith(".bak-") || !new File(file, INDEX).isFile()) continue;
            try { deleteSnapshotDirectory(file); }
            catch (IOException failure) { Log.w(TAG, "retired snapshot cleanup deferred"); }
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists() || java.nio.file.Files.isSymbolicLink(f.toPath())) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private static String safeId(String build) {
        return build.replaceAll("[^0-9A-Za-z._-]", "_");
    }

    private static String readable(Exception e) {
        // 界面只给用户看得懂的原因；完整堆栈在 initialize/update 的 Log.w 里
        if (e instanceof java.net.UnknownHostException
            || e instanceof java.net.ConnectException
            || e instanceof java.net.SocketTimeoutException
            || e instanceof java.io.EOFException) {
            return "网络连接失败";
        }
        String m = e.getMessage();
        if (m == null || m.isEmpty()) return "未知错误";
        if (m.startsWith("HTTP ")) return "服务器返回 " + m;
        if (m.contains("stream") || m.contains("Connection refused")
            || m.contains("Failed to connect")) {
            return "网络连接失败";
        }
        return m;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equalsIgnoreCase(b);
    }

    private static int port(Uri u) {
        if (u.getPort() >= 0) return u.getPort();
        return "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
    }

    private static String readAll(File f) throws IOException {
        return decodeText(new ValidationFile(f.getParentFile(), f.getName()).readBounded(MAX_ASSET));
    }

    private interface ProgressFn {
        void onBytes(long done, long total);
    }
}
