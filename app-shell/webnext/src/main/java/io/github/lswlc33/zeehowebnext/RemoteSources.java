package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;

/**
 * 产物下载的多源兜底（面板快照与 APK 更新共用）。本类只管"网络原语"，不碰任何
 * 偏好落盘——按源偏好调度（测速冠军 / 上次成功源）属于调用方（UpdateChecker），
 * 这样离线测试用一个只有 getString 的迷你 prefs mock 就能编译本类。
 *
 * 为什么需要多源：壳的所有远端产物都放在 GitHub Pages（lswlc33.github.io）。国内访问它是
 * **间歇性**失败（DNS 污染 / TLS 重置 / 单个节点抽风），而不是稳定不通。所以问题不在
 * 选错域名，而在**只有一条路且没有重试**：只要那一次没成，功能就直接报错。
 *
 * 策略按"要什么"分两类：
 * - 清单/小文本：{@link #fetchTextRace} 主源与第一个镜像**并行竞速**（两家都直连源站、
 *   内容即时），谁先回用谁；都失败再串行走剩余镜像。清单卡住等于整条更新链路卡住。
 * - 大文件：调用方按测速偏好排好候选顺序，逐源调 {@link #downloadOnce}。延迟慢不代表
 *   下载快，偏好来自闲时吞吐采样（见 UpdateChecker），不是拍脑袋的静态顺序。
 *
 * 镜像表 2026-11-04 实测校准（本机国内网络，256KB Range 采样）：ghfast.top 吞吐最高
 * （≈15KB/s，主导下载），gh-proxy.com 次之（≈5.3），raw 再次（≈3.2），jsDelivr 末位
 * （≈1.6，且 @main 有数小时 CDN 缓存、清单会滞后、单文件 20MB 上限），不参与竞速。
 * 注意主源 github.io 本身吞吐最差（≈0.3KB/s），所以**候选顺序不能只按"主源优先"**——
 * 那在国内等于每次都从最慢的路开始；主源只保证"始终在序列里"，不保证排第一。
 * ghproxy.net 已整体超时，别再放回表里（占位只会白等）。
 */
final class RemoteSources {

    private static final String TAG = "ZeehoWebNext";

    /** 仓库根（raw / 反代拼 main 分支，jsDelivr 用 @main 版本号写法）。 */
    private static final String GH_RAW =
            "https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/";
    /** 国内吞吐实测最高（2026-11-04：256KB 采样 ≈15KB/s），下载首选镜像，也是竞速的另一家。 */
    private static final String GH_FAST =
            "https://ghfast.top/https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/";
    private static final String GH_PROXY =
            "https://gh-proxy.com/https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/";
    private static final String JSDELIVR =
            "https://cdn.jsdelivr.net/gh/lswlc33/zeeho-3d-models@main/";
    private static final String CF_ROOT = "https://zhb.xn--fiqz59cpva341l.top/";
    private static final String GITHUB_ROOT = "https://lswlc33.github.io/zeeho-3d-models/";

    /** 名称只用于展示、id 只用于偏好键；地址不能混进用户的线路列表。 */
    private static final class Source {
        final String id, name, type, base;

        Source(String id, String name, String type, String base) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.base = base;
        }
    }

    private static final Source CF_SOURCE = new Source("cf", "CF线路", "static", CF_ROOT);
    // 保留既有 GH 的兜底顺序；官方线路最后可尝试 CF，CF 线路却只有它自己。
    private static final Source[] OFFICIAL = {
            new Source("origin", "GitHub官方", "static", GITHUB_ROOT),
            new Source("ghfast", "ghfast镜像", "proxy", GH_FAST),
            new Source("ghproxy", "gh-proxy镜像", "proxy", GH_PROXY),
            new Source("raw", "GitHub原始文件", "raw", GH_RAW),
            new Source("jsdelivr", "jsDelivr镜像", "cdn", JSDELIVR),
            CF_SOURCE,
    };
    private static final Source[] APK_SOURCES = {
            CF_SOURCE, OFFICIAL[3], OFFICIAL[0], OFFICIAL[1], OFFICIAL[2], OFFICIAL[4],
    };
    // 只记录进程内线路世代；调用方还要比较捕获的线路，不能代替持久化选择。
    private static final AtomicLong LINE_EPOCH = new AtomicLong();
    private static final int MAX_REDIRECTS = 5;

    /**
     * {基础地址, 名字}；静态顺序就是串行兜底顺序，数组第一项还会作为竞速的第二家。
     * 顺序按实测吞吐排（不是按"离源站近"排）：ghfast > gh-proxy > raw > jsDelivr。
     * 注意 relPath 一律按**仓库根**拼接。
     */
    private static final String[][] MIRRORS = {
            {GH_FAST, "ghfast.top"},
            {GH_PROXY, "gh-proxy.com"},
            {GH_RAW, "raw.githubusercontent"},
            {JSDELIVR, "cdn.jsdelivr.net"},
    };

    /** 主源连接超时：国内正常 1~3s，15s 已经够宽容。 */
    private static final int MAIN_CONNECT_MS = 15000;
    /** 镜像连接超时：镜像只是兜底，连不上就赶紧换下一个。 */
    private static final int MIRROR_CONNECT_MS = 6000;
    /** 竞速总预算：超过就不再等赢家，直接转剩余镜像的串行兜底。 */
    private static final long RACE_BUDGET_MS = 20000;

    private RemoteSources() {
    }

    // 静态下载助手不借当前账号；无显式范围时由连接层补固定别名的应用级元数据。
    static AppLog.Scope logScope(Context c, String source) {
        try { return AppLog.application(c, source).withRun(java.util.UUID.randomUUID().toString()); }
        catch (RuntimeException ignored) { return null; }
    }

    static AppLog.Request startLog(AppLog.Scope scope, String api, String method, String url, Object body) {
        // null 范围不能创建一个发布沉默的 Request，否则 openFollowing 会漏掉元数据兜底。
        if (scope == null) return null;
        String alias = "APK download".equals(api) ? "app_update"
            : "panel artifact".equals(api) || "panel manifest".equals(api) ? "web_cache"
            : "notices manifest".equals(api) ? "notices" : "remote_source";
        try {
            AppLog.Request request = AppLog.startMetadataRequest(scope, alias, method, url);
            request.executing();
            return request;
        }
        catch (RuntimeException ignored) { return null; }
    }

    static void logHeaders(AppLog.Request request, int http) {
        if (request != null) try { request.headers(http); } catch (RuntimeException ignored) { }
    }

    static void finishLog(AppLog.Request request, int http, String message, boolean ok, long bytes,
                          boolean truncated) {
        if (request == null) return;
        try { request.finish(http, "", message, ok, false, new JSONObject().put("bytes", bytes)
            .put("bodyOmitted", true).put("truncated", truncated)); }
        catch (Exception ignored) { }
    }

    static void failLog(AppLog.Request request, Throwable failure) {
        if (request != null) try { request.failed(failure); } catch (RuntimeException ignored) { }
    }

    static void event(AppLog.Scope scope, String category, String title, String phase, String level, String detail) {
        try { AppLog.event(scope, category, title, phase, level, detail); }
        catch (RuntimeException ignored) { }
    }

    /**
     * 内部调试通道：镜像站名/评分/切源过程属于实现细节，**不能进普通应用日志**——
     * 用户在「应用日志」里能直接看到 event 详情，那就等于把调度过程摆到用户眼前（要求"全无感"）。
     * logcat 同样只保留固定分类，不复制调用方的标题、站点地址、路径或异常原文。
     */
    static void debug(AppLog.Scope scope, String title, String detail) {
        try { Log.d(TAG, "remote source diagnostic"); } catch (RuntimeException ignored) { }
    }

    static int count() {
        return MIRRORS.length + 1;
    }

    /** 第 i 个候选源：0 = 主源（primary），1..n = 镜像。 */
    static String base(int i, String primary) {
        return i == 0 ? primary : MIRRORS[i - 1][0];
    }

    static String name(int i) {
        return i == 0 ? "origin" : MIRRORS[i - 1][1];
    }

    private static boolean cfLine(String line) {
        return "cf".equals(line);
    }

    private static Source source(String line, int index) {
        if (cfLine(line)) {
            if (index != 0) throw new IndexOutOfBoundsException("CF source index");
            return CF_SOURCE;
        }
        return OFFICIAL[index];
    }

    static int count(String line) {
        return cfLine(line) ? 1 : OFFICIAL.length;
    }

    /** 仓库相对路径同时适配 CF 静态根与 raw 镜像根，不接受绝对路径或编码逃逸。 */
    static String sourceUrl(String line, int index, String primary, String relPath) {
        try {
            relativePath(relPath);
            Source selected = source(line, index);
            String root = !cfLine(line) && index == 0 && primary != null ? primary : selected.base;
            URI baseUri = checkedUri(root);
            if (!recognized(baseUri, cfLine(line)) && !(loopback(baseUri) && !cfLine(line)))
                throw new IOException("Unknown release source");
            if (baseUri.getRawQuery() != null || baseUri.getRawFragment() != null
                    || !baseUri.getRawPath().endsWith("/")) throw new IOException("Invalid source root");
            String result = root + relPath;
            checkedUri(result);
            return result;
        } catch (IOException invalid) {
            // 此接口没有 checked exception；校验必须在打开连接前失败，不能偷偷换源掩盖调用错误。
            throw new IllegalArgumentException("Invalid release source path", invalid);
        }
    }

    static String sourceId(String line, int index) {
        return source(line, index).id;
    }

    static String sourceName(String line, int index) {
        return source(line, index).name;
    }

    static int apkSourceCount() { return APK_SOURCES.length; }

    static String apkSourceId(int index) { return APK_SOURCES[index].id; }

    static String apkSourceName(int index) { return APK_SOURCES[index].name; }

    static int apkSourceIndex(String id) {
        if (id == null) return -1;
        for (int i = 0; i < APK_SOURCES.length; i++) if (APK_SOURCES[i].id.equals(id)) return i;
        return -1;
    }

    static String apkSourceUrl(String line, String sourceId, String primary, String relPath) {
        try {
            relativePath(relPath);
            int index = apkSourceIndex(sourceId);
            if (index < 0) throw new IOException("Unknown APK source");
            Source selected = APK_SOURCES[index];
            String root = !cfLine(line) && "origin".equals(selected.id) && primary != null ? primary : selected.base;
            URI baseUri = checkedUri(root);
            boolean cfOnly = "cf".equals(selected.id);
            if (!recognized(baseUri, cfOnly) && !(loopback(baseUri) && !cfOnly))
                throw new IOException("Unknown release source");
            if (baseUri.getRawQuery() != null || baseUri.getRawFragment() != null
                    || !baseUri.getRawPath().endsWith("/")) throw new IOException("Invalid source root");
            String result = root + relPath;
            checkedUri(result);
            return result;
        } catch (IOException invalid) {
            throw new IllegalArgumentException("Invalid release source path", invalid);
        }
    }

    static long lineEpoch() {
        return LINE_EPOCH.get();
    }

    static void invalidateLine() {
        LINE_EPOCH.incrementAndGet();
    }

    /** 共享线路选择提交成功后调用；保留旧名称供网页提交/回滚使用。 */
    static void lineChanged() { invalidateLine(); }

    private static void relativePath(String path) throws IOException {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.endsWith("/")
                || !path.matches("[A-Za-z0-9._/-]+")) throw new IOException("Invalid relative path");
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part))
                throw new IOException("Release path escape");
        }
    }

    static int connectTimeout(int i) {
        return i == 0 ? MAIN_CONNECT_MS : MIRROR_CONNECT_MS;
    }

    /**
     * 「复制链接」的默认地址：**实测吞吐最高的镜像**（MIRRORS 第一项 = ghfast.top），不用主源。
     * 主源 github.io 在国内实测只有 ≈0.3KB/s（25 秒下不完 7KB），复制它是把用户送进一条
     * 下不完的路；镜像地址粘到浏览器/下载器里能直接下完整包。只拼地址、不发请求。
     */
    static String shareBase() {
        return MIRRORS[0][0];
    }

    /**
     * 「复制链接」的镜像选择列表：{@link #mirrorShareNames()} 供单选弹窗展示站名，
     * {@link #mirrorShareBase(int)} 按同下标取地址——两处顺序都锚定 MIRRORS（吞吐降序），
     * 默认勾选项恒为首位（= 旧的 shareBase 行为）。主源 github.io **不进列表**：复制它是
     * 让用户在国内从最慢的路开始下，没有选择价值。只读静态表、不发请求。
     */
    static int mirrorShareCount() {
        return MIRRORS.length;
    }

    static String mirrorShareName(int i) {
        return MIRRORS[i][1];
    }

    static String mirrorShareBase(int i) {
        return MIRRORS[i][0];
    }

    // ---------------- 清单：竞速优先，串行兜底 ----------------

    /** 清单正文校验器：竞速里**先校验再判赢**，否则错误页/半截 JSON 一快就会顶掉健康源。 */
    interface Verifier {
        boolean valid(String body);
    }

    /**
     * 竞速取小文本（清单）：主源与第一个镜像并行请求，**第一个通过 {@link Verifier} 的**获胜；
     * 两家都没给出有效正文（或超预算）再按静态顺序串行走剩余镜像（同样要先过校验）。
     * 为什么必须带校验：竞速以"拿到字符串"为成功时，一个 200 的错误页会先到并顶掉健康源，
     * 校验发生在竞速之后就再也等不到正确的那个了。
     * 输家的连接会被尽力断开；中断等待线程时同样断开所有在飞连接并立刻抛出，不再继续兜底。
     * 这里不绑定账号范围；每条连接只记固定别名与生命周期，不暴露镜像地址或正文。
     */
    static String fetchTextRace(String primary, String relPath, int maxBytes, Verifier verifier) throws IOException {
        return fetchTextRaceInternal(null, primary, relPath, maxBytes, verifier, true);
    }

    static String fetchTextRace(String line, String primary, String relPath, int maxBytes,
                                Verifier verifier) throws IOException {
        return fetchTextRace(line, primary, relPath, maxBytes, verifier, null);
    }

    /** 原生更新持有单源连接，切线可断开 CF/串行兜底的阻塞读；竞速由父线程中断收尾。 */
    static String fetchTextRace(String line, String primary, String relPath, int maxBytes,
                                Verifier verifier, HttpURLConnection[] owner) throws IOException {
        if (cfLine(line)) {
            // CF 只有一次请求，不启动外域竞速，也不把失败伪装成 GH 兜底成功。
            String body = fetchTextOnce(freshTextUrl(sourceUrl(line, 0, primary, relPath)), maxBytes,
                    MAIN_CONNECT_MS, null, owner, owner == null ? -1 : 0, true);
            if (verifier != null && !verifier.valid(body)) throw new IOException("清单内容无效");
            return body;
        }
        return fetchTextRaceInternal(line, primary, relPath, maxBytes, verifier, false, owner);
    }

    private static String freshTextUrl(String url) {
        // 元信息必须破 CDN 缓存；先解析纯相对路径再加时间戳，不能把 query 当文件路径。
        return url + (url.indexOf('?') >= 0 ? "&" : "?") + "_=" + System.currentTimeMillis();
    }

    private static String raceUrl(String line, int index, String primary, String relPath, boolean legacy) {
        if (!legacy) return freshTextUrl(sourceUrl(line, index, primary, relPath));
        try { relativePath(relPath); }
        catch (IOException invalid) { throw new IllegalArgumentException("Invalid release source path", invalid); }
        return base(index, primary) + relPath;
    }

    private static String fetchTextRaceInternal(String line, String primary, String relPath, int maxBytes,
                                                Verifier verifier, boolean legacy) throws IOException {
        return fetchTextRaceInternal(line, primary, relPath, maxBytes, verifier, legacy, null);
    }

    private static String fetchTextRaceInternal(String line, String primary, String relPath, int maxBytes,
                                                Verifier verifier, boolean legacy, HttpURLConnection[] owner) throws IOException {
        int candidates = legacy ? count() : count(line);
        // 在启动线程之前验证全部地址，避免参数错误留下无人管理的竞速连接。
        final String[] urls = new String[candidates];
        for (int i = 0; i < candidates; i++) urls[i] = raceUrl(line, i, primary, relPath, legacy);
        int racers = Math.min(2, candidates);
        final String[] winner = new String[1];
        final IOException[] failures = new IOException[racers];
        final HttpURLConnection[] conns = new HttpURLConnection[racers];
        final Thread[] threads = new Thread[racers];
        final CountDownLatch won = new CountDownLatch(1);
        final CountDownLatch ended = new CountDownLatch(racers);
        for (int i = 0; i < racers; i++) {
            final int idx = i;
            threads[i] = new Thread(() -> {
                try {
                    String body = fetchTextOnce(urls[idx], maxBytes, connectTimeout(idx), null, conns, idx);
                    if (verifier != null && !verifier.valid(body)) {
                        throw new IOException("清单内容无效");
                    }
                    synchronized (winner) {
                        if (winner[0] == null) { winner[0] = body; won.countDown(); }
                    }
                } catch (IOException e) {
                    failures[idx] = e;
                    Log.w(TAG, "remote source race failed");
                } finally {
                    ended.countDown();
                }
            }, "zeeho-manifest-race-" + (legacy ? name(idx) : sourceId(line, idx)));
            threads[i].start();
        }
        // 等第一个有效赢家或全部失败或预算耗尽；await(25ms) 兼作轮询节拍
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RACE_BUDGET_MS);
        try {
            while (true) {
                String got;
                synchronized (winner) { got = winner[0]; }
                if (got != null || ended.getCount() == 0 || System.nanoTime() >= deadline) break;
                won.await(25, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            // 中断 = 调用方不要结果了：断开所有在飞连接，不再发兜底请求（否则取消形同虚设）
            for (Thread racer : threads) if (racer != null) racer.interrupt();
            closeAlways(conns);
            Thread.currentThread().interrupt();
            throw new IOException("已取消");
        }
        String body;
        synchronized (winner) { body = winner[0]; }
        if (body != null) {
            // 输家可能还挂在 connect/read 上：尽力断开（含已自己断开的赢家，重复 disconnect 无害）
            for (Thread racer : threads) if (racer != null) racer.interrupt();
            closeAlways(conns);
            return body;
        }
        // 竞速源全失败/无效：剩余镜像按静态顺序串行兜底，同样必须过校验
        for (Thread racer : threads) if (racer != null) racer.interrupt();
        closeAlways(conns);
        // 竞速预算已耗尽：先停止旧轮，再进入串行兜底，不能两轮抢带宽。
        IOException last = null;
        for (IOException e : failures) if (e != null) last = e;
        for (int i = racers; i < candidates; i++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
            try {
                String candidate = fetchTextOnce(urls[i], maxBytes, connectTimeout(i), null,
                        owner, owner == null ? -1 : 0);
                if (verifier != null && !verifier.valid(candidate)) {
                    last = new IOException("清单内容无效(" + (legacy ? name(i) : sourceId(line, i)) + ")");
                    continue;
                }
                return candidate;
            } catch (IOException e) {
                last = e;
                Log.w(TAG, "remote source text failed");
            }
        }
        // 竞速阶段失败时把在飞连接收干净，别让它们陪着兜底一起占用网络
        for (Thread racer : threads) if (racer != null) racer.interrupt();
        closeAlways(conns);
        throw last != null ? last : new IOException("取不到 " + relPath);
    }

    private static void closeAlways(HttpURLConnection[] conns) {
        synchronized (conns) {
            for (HttpURLConnection c : conns) if (c != null) try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    // ---------------- 单次请求 ----------------

    private static URI checkedUri(String value) throws IOException {
        try {
            URI uri = new URI(value);
            if (uri.getHost() == null || uri.getRawUserInfo() != null
                    || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())))
                throw new IOException("Invalid release URL");
            checkedPath(uri.getRawPath());
            return uri;
        } catch (URISyntaxException | NullPointerException invalid) {
            throw new IOException("Invalid release URL", invalid);
        }
    }

    private static void checkedPath(String path) throws IOException {
        // 不做 URL 解码后再拼接：%2f、%2e 与反斜杠可能被 CDN/代理再次解释成上级目录。
        if (path == null || path.indexOf('%') >= 0 || path.indexOf('\\') >= 0)
            throw new IOException("Release path escape");
        for (String part : path.split("/", -1)) {
            if (".".equals(part) || "..".equals(part)) throw new IOException("Release path escape");
        }
    }

    private static boolean loopback(URI uri) {
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return "localhost".equals(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
    }

    private static boolean recognized(URI uri, boolean cfOnly) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || (uri.getPort() != -1 && uri.getPort() != 443))
            return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT), path = uri.getRawPath();
        if (host.equals("zhb.xn--fiqz59cpva341l.top")) return path.startsWith("/");
        if (cfOnly) return false;
        // 镜像域承载别人的仓库；必须同时认 host 和这个仓库根，不能只认域名。
        for (Source source : OFFICIAL) {
            URI root = URI.create(source.base);
            if (host.equals(root.getHost()) && path.startsWith(root.getRawPath())) return true;
        }
        return false;
    }

    /** 只检查一跳；循环检测与五跳上限由持有连接的上层负责，取消时才能及时断开。 */
    static String redirectTarget(String current, String location, boolean cfOnly) throws IOException {
        URI from = checkedUri(current);
        if (location == null || location.isEmpty()) throw new IOException("Missing redirect location");
        try {
            URI relative = new URI(location);
            checkedPath(relative.getRawPath());
            if (relative.getRawUserInfo() != null || relative.getRawFragment() != null)
                throw new IOException("Invalid redirect target");
            URI target = checkedUri(from.resolve(relative).toString());
            boolean local = !cfOnly && loopback(from) && loopback(target)
                    && from.getScheme().equalsIgnoreCase(target.getScheme())
                    && from.getHost().equalsIgnoreCase(target.getHost()) && from.getPort() == target.getPort();
            if (!local && (!recognized(from, cfOnly) || !recognized(target, cfOnly)))
                throw new IOException("Redirect outside release sources");
            return target.toString();
        } catch (URISyntaxException invalid) {
            throw new IOException("Invalid redirect target", invalid);
        }
    }

    /** 调试清单只允许固定产物目录或本机夹具，不把 Intent extra 变成任意网络入口。 */
    static boolean manifestOverrideAllowed(String line, String value) {
        try {
            URI uri = checkedUri(value);
            if (uri.getRawFragment() != null) return false;
            if (!cfLine(line) && loopback(uri)) return true;
            if (!recognized(uri, cfLine(line))) return false;
            String withoutQuery = value.split("\\?", 2)[0];
            for (int i = 0; i < count(line); i++) {
                if ((source(line, i).base + "app/version.json").equals(withoutQuery)) return true;
            }
            return false;
        } catch (IOException invalid) { return false; }
    }

    private static boolean redirectCode(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    private static String redirectKey(String url) throws IOException {
        URI uri = checkedUri(url);
        int port = uri.getPort() == 443 && "https".equalsIgnoreCase(uri.getScheme()) ? -1 : uri.getPort();
        return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (port == -1 ? "" : ":" + port) + uri.getRawPath()
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
    }

    /** 响应码与连接绑定，调用方复用逐跳观测结果，避免再次读取响应头。 */
    static final class Response {
        final HttpURLConnection connection;
        final int code;

        Response(HttpURLConnection connection, int code) {
            this.connection = connection;
            this.code = code;
        }
    }

    private static Response openFollowing(String url, int connectMs, int readMs,
            String encoding, String range, AppLog.Request observation, HttpURLConnection[] out, int slot,
            boolean cfOnly) throws IOException {
        // 跳转策略沿用请求捕获的线路，不随中间 host 改变；官方线路的 CF 候选允许合法 GH 跳转。
        if (cfOnly && !recognized(checkedUri(url), true)) throw new IOException("Not a CF release source");
        Set<String> visited = new HashSet<>();
        String current = url;
        for (int hops = 0; ; hops++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
            if (!visited.add(redirectKey(current))) throw new IOException("Redirect loop");
            HttpURLConnection c = observation == null
                    ? NetworkHttp.open(new URL(current), "remote_source")
                    : (HttpURLConnection) new URL(current).openConnection();
            boolean keep = false;
            try {
                if (out != null) synchronized (out) { out[slot] = c; }
                if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
                c.setConnectTimeout(connectMs);
                c.setReadTimeout(readMs);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("Accept-Encoding", encoding);
                c.setRequestProperty("Cache-Control", "no-cache");
                c.setRequestProperty("User-Agent", "ZeehoWebNext");
                if (range != null) c.setRequestProperty("Range", range);
                if (observation != null) observation.sent();
                int code = c.getResponseCode();
                // 收到响应头即记真实状态；之后取消/读正文失败也不能把已知 HTTP 状态丢掉。
                logHeaders(observation, code);
                if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
                if (!redirectCode(code)) { keep = true; return new Response(c, code); }
                if (hops >= MAX_REDIRECTS) throw new IOException("Too many redirects");
                current = redirectTarget(current, c.getHeaderField("Location"), cfOnly);
            } finally {
                if (!keep) c.disconnect();
            }
        }
    }

    static String fetchTextOnce(String url, int maxBytes, int connectMs) throws IOException {
        return fetchTextOnce(url, maxBytes, connectMs, null);
    }

    static String fetchTextOnce(String url, int maxBytes, int connectMs, AppLog.Scope scope) throws IOException {
        return fetchTextOnce(url, maxBytes, connectMs, scope, null, -1);
    }

    /**
     * 取清单用：连接层只记固定别名与生命周期，不复制清单内容或镜像地址。
     */
    static String fetchTextQuiet(String url, int maxBytes, int connectMs) throws IOException {
        return fetchTextOnce(url, maxBytes, connectMs, null, null, -1);
    }

    /** 同上，但把连接存进 out[slot]，供竞速赢家断开输家。 */
    static String fetchTextOnce(String url, int maxBytes, int connectMs, AppLog.Scope scope,
                                HttpURLConnection[] out, int slot) throws IOException {
        return fetchTextOnce(url, maxBytes, connectMs, scope, out, slot, false);
    }

    static String fetchTextOnce(String url, int maxBytes, int connectMs, AppLog.Scope scope,
                                HttpURLConnection[] out, int slot, boolean cfOnly) throws IOException {
        HttpURLConnection c = null;
        AppLog.Request observation = startLog(scope, "update manifest", "GET", url, null);
        boolean finished = false;
        try {
            Response response = openFollowing(url, connectMs, Math.max(6000, connectMs), "identity", null,
                    observation, out, slot, cfOnly);
            c = response.connection;
            int code = response.code;
            if (code != 200) {
                finishLog(observation, code, "HTTP " + code, false, 0, false);
                finished = true;
                throw new IOException("HTTP " + code);
            }
            byte[] bytes;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
                    bos.write(buf, 0, n);
                    if (bos.size() > maxBytes) throw new IOException("清单超过大小上限");
                }
                bytes = bos.toByteArray();
            }
            finishLog(observation, code, "", true, bytes.length, bytes.length > maxBytes);
            finished = true;
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException failure) {
            if (!finished) failLog(observation, failure);
            throw failure;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * 对单个候选源做一次吞吐采样：Range 拉 256KB、6 秒预算，返回 KB/s（bytes/ms，十进制）。
     * 返回 -1 = 连不上 / 样本不足。
     * ⚠️ **不能因为"太快"判失败**：完整 256KB 在 50ms 内下完（>5MB/s）恰恰是最好成绩，
     * 早期写成 `ms < 50 就 -1` 会把最快的站剔掉、让较慢的站当冠军（与"按吞吐选最佳"相反）。
     * 时间太短只说明分母要兜底，不说明失败：分母取 max(实测, 1ms)。
     * 评分仍只返回数值；连接层只记固定别名和生命周期，不记录采样内容或站点地址。
     */
    static double probeOnce(String url) {
        return probeOnce(url, false);
    }

    static double probeOnce(String url, boolean cfOnly) {
        HttpURLConnection c = null;
        try {
            Response response = openFollowing(url, 5000, 6000, "identity", "bytes=0-" + (256 * 1024 - 1),
                    null, null, -1, cfOnly);
            c = response.connection;
            int code = response.code;
            if (code != 200 && code != 206) return -1;
            long t0 = System.nanoTime();
            long bytes = 0;
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[16 * 1024];
                while (bytes < 256 * 1024) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
                    int want = (int) Math.min(buf.length, 256 * 1024 - bytes);
                    int n = in.read(buf, 0, want);
                    if (n < 0) break;
                    bytes += n;
                    if ((System.nanoTime() - t0) / 1_000_000L >= 6000) break;
                }
            }
            // 纳秒精度算分母：50ms 以下用毫秒会丢精度，且 0ms 会除出 Infinity
            double ms = Math.max(1.0, (System.nanoTime() - t0) / 1_000_000.0);
            if (bytes < 64 * 1024) return -1;
            return bytes / ms;
        } catch (Exception e) {
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * 延迟探针：**只等响应头**，返回「从发起请求到拿到第一段响应」的毫秒数；-1 = 连不上。
     *
     * <p>为什么不复用 {@link #probeOnce}：那个要拉满 256KB 才算成绩，用来给下载排序是对的，
     * 但线路菜单要的是「哪条路最先回话」——让用户盯着列表等 6 秒才出第一个数字，
     * 比不测速还难受。这里拿到响应头就断开（只要一行 `Range: bytes=0-0` 的内容），
     * 首字节延迟最接近用户点下去以后要等的那个"手感"。
     *
     * <p>计时口径：从 `getResponseCode()` 之前开始，到响应头返回为止——**含 DNS + TLS + 首字节**，
     * 正是用户在意的端到端等待。已经建立好的系统级 HTTP 连接复用不了 `HttpURLConnection`，
     * 所以这里不额外做 warmup：多一次预热反而让数字失真（真实点击也是单次）。
     *
     * <p>与 {@code probeOnce} 一样只返回数值；连接层记录固定别名和生命周期，
     * 站点地址与 Range 内容不会进入应用日志。
     */
    static long latencyOnce(String url, boolean cfOnly) {
        HttpURLConnection c = null;
        try {
            long t0 = System.nanoTime();
            // Range 只要 1 字节：省流量，也能让不认识 Range 的 CDN 直接整包回但立刻被我们断开。
            Response response = openFollowing(url, 4000, 5000, "identity", "bytes=0-0",
                    null, null, -1, cfOnly);
            long ms = Math.max(1L, (System.nanoTime() - t0) / 1_000_000L);
            c = response.connection;
            int code = response.code;
            if (code != 200 && code != 206) return -1;
            return ms;
        } catch (Exception e) {
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---------------- 串行兜底（原有入口，快照链路仍按源循环调用 downloadOnce） ----------------

    /**
     * 取一段小文本。按静态顺序串行尝试，任何一条路通就返回，全失败才抛最后的异常。
     * 清单路径优先用 {@link #fetchTextRace}（并行竞速更及时）。
     */
    static String fetchText(String primary, String relPath, int maxBytes) throws IOException {
        return fetchText(primary, relPath, maxBytes, null);
    }

    static String fetchText(String primary, String relPath, int maxBytes, AppLog.Scope scope) throws IOException {
        IOException last = null;
        for (int i = 0; i < count(); i++) {
            try {
                String body = fetchTextOnce(base(i, primary) + relPath, maxBytes, connectTimeout(i), scope);
                if (i > 0) Log.i(TAG, "remote source fallback completed");
                return body;
            } catch (IOException e) {
                last = e;
                Log.w(TAG, "remote source text failed");
            }
        }
        throw last != null ? last : new IOException("取不到 " + relPath);
    }

    /** 下载到 out（会覆盖）。gzip 按魔数判断，不只看响应头。 */
    static void downloadOnce(String url, File out, int connectMs) throws IOException {
        downloadOnce(url, out, connectMs, null);
    }

    static void downloadOnce(String url, File out, int connectMs, AppLog.Scope scope) throws IOException {
        downloadOnce(url, out, connectMs, scope, false);
    }

    static void downloadOnce(String url, File out, int connectMs, AppLog.Scope scope, boolean cfOnly)
            throws IOException {
        HttpURLConnection c = null;
        AppLog.Request observation = startLog(scope, "artifact download", "GET", url, null);
        boolean finished = false;
        long bytes = 0;
        try {
            Response response = openFollowing(url, connectMs, Math.max(8000, connectMs * 2), "gzip", null,
                    observation, null, -1, cfOnly);
            c = response.connection;
            int code = response.code;
            if (code != 200) {
                finishLog(observation, code, "HTTP " + code, false, 0, false);
                finished = true;
                throw new IOException("HTTP " + code);
            }
            InputStream raw = new BufferedInputStream(c.getInputStream());
            java.io.PushbackInputStream pb = new java.io.PushbackInputStream(raw, 2);
            byte[] magic = new byte[2];
            int m = pb.read(magic);
            if (m > 0) pb.unread(magic, 0, m);
            boolean gz = m == 2 && (magic[0] & 0xff) == 0x1f && (magic[1] & 0xff) == 0x8b;
            InputStream in = gz ? new GZIPInputStream(pb) : pb;
            try (InputStream src = in; OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = src.read(buf)) > 0) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
                    os.write(buf, 0, n);
                    bytes += n;
                }
            }
            finishLog(observation, code, "", true, bytes, false);
            finished = true;
        } catch (IOException | RuntimeException failure) {
            if (!finished) failLog(observation, failure);
            throw failure;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
