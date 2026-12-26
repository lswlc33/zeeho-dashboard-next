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
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 应用日志的唯一账本。调用方只提交已脱敏的小快照；自己的串行线程负责加载、合并和原子落盘。
 * 不读取当前登录态、不联网，也不拿 NativeStore.LOCK；日志故障不能改变业务的返回值或异常。
 */
public final class AppLog {
    static final String SCHEMA = "zeeho.app-log.v1";
    static final long MAX_AGE_MS = 3 * 24 * 60 * 60_000L;
    static final int MAX_ENTRIES = 6000;
    static final int MAX_BYTES = 4 * 1024 * 1024;
    /** 单条上限：用户 2026-11-02 要求"过长的也不要切断"，于是放到与整本日志同量级，
     *  只留一道防爆闸（避免单条无限大把 4MiB 账本一口气挤空）。 */
    static final int MAX_ROW_BYTES = 1024 * 1024;
    /** 分页软上限必须**大于单条上限**：否则一条大记录永远塞不进任何一页，
     *  读端会卡在同一个 cursor 上反复失败。留 2 倍余量。 */
    static final int MAX_PAGE_BYTES = 2 * 1024 * 1024;
    /** 单次 append 最多 200 条 × 单条上限。 */
    static final int MAX_IMPORT_BYTES = 200 * 1024 * 1024;
    static final int MAX_QUEUE = 256;
    private static final int MAX_QUEUE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_CONTROLS = 16;
    private static final long COALESCE_NS = TimeUnit.MILLISECONDS.toNanos(350);
    private static final int MAX_INPUT = 128 * 1024;
    private static final int NATIVE_BODY_BYTES = 4096;
    private static final int STRUCTURED_RESPONSE_BYTES = 16 * 1024;
    /**
     * 显式详细模式：默认关，开启后最多 24 小时自动失效，只影响之后的新请求。
     * 只收少量头/正文，且仍走既有脱敏；不是把完整抓包写进账本。
     */
    static final String DETAIL_KEY = "zeeho.app-log.detail.v1";
    private static final long DETAIL_TTL_MS = 24 * 60 * 60_000L;
    private static final int DETAIL_HEADER_BYTES = 4096;
    private static final int DETAIL_BODY_BYTES = 8192;
    private static final int DETAIL_RESPONSE_BYTES = 32 * 1024;
    /** clip() 的截断标记；详细模式据此给页面一个「未显示完全」的明确提示。 */
    private static final String CLIP_MARKER = "[超出单条上限";
    private static final Set<String> PRIVATE_RESPONSE_FIELDS = Set.of("pwd", "sign", "otp", "smscode", "verificationcode");
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final String HIDDEN = "[token 已隐藏]";
    private static final Object INIT_LOCK = new Object();
    private static final AtomicLong EPOCH = new AtomicLong(UUID.randomUUID().getMostSignificantBits() & MAX_SAFE_INTEGER);
    private static volatile State state;
    private static final Set<String> CATEGORIES = Set.of("network", "task", "action", "settings", "background",
        "notification", "battery", "charge", "lifecycle");
    private static final Set<String> LEVELS = Set.of("info", "ok", "warn", "err");
    /**
     * 旧网页／通用日志脱敏口径（2026-11-02）：**只隐藏 token**。
     * 密码、验证码、签名、Cookie 一并放开——日志成为"能直接复现请求"的原始材料，TXT 导出同样带明文。
     * 安全边界因此落在这份日志本身不外传，而不是落在这里逐字段打码。
     * 与网页 diag.js 的 TOKEN_KEY 同口径。ApiClient 原生响应另有保留预算及更严格的凭据遮蔽。
     */
    private static final Pattern TOKEN_KEY = Pattern.compile("(?i)token");
    // 值部分**排除方括号**：否则已打码的 `[token 已隐藏]` 会被当成值再吃一次，
    // 留下 `…[token 已隐藏] 已隐藏]` 的尾巴（与网页 TOKEN_VALUE 同口径，保证重复打码幂等）。
    private static final Pattern TOKEN_PAIRS = Pattern.compile("(?i)([\"']?\\b(?:access[_-]?token|refresh[_-]?token"
        + "|id[_-]?token|token(?:info)?)[\"']?\\s*[:=]\\s*)(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^\\s<>&,;\\x5b\\x5d]+)");
    private static final String[] TOKEN_XML_NAMES = {"token", "tokeninfo", "accesstoken", "access_token", "access-token",
        "refreshtoken", "refresh_token", "refresh-token", "idtoken", "id_token", "id-token",
        "invalidtokenexception", "error_description"};
    // 异常消息中的 invalid_token 后一段也是服务端回显的 token；方括号仍须排除，保证幂等。
    private static final Pattern INVALID_TOKEN = Pattern.compile("(?i)\\b(invalid_token)\\s+[^\\s<>\\x5b\\x5d\"',;}]+");
    // 方括号用 \\x5b\\x5d 表示（不能写 \u005b：Java 在词法阶段就先展开，字符类会被它自己闭合）。
    private static final Pattern BEARER = Pattern.compile("(?i)\\b(Bearer|Basic)\\s+[^\\s<>\\x5b\\x5d\"',;]+");
    private static final Pattern QUERY = Pattern.compile("([?&#;])([^\\s=&#;\\x5b\\x5d]{1,100})=([^&#\\s\\x5b\\x5d]*)");
    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cntrl}&&[^\\r\\n\\t]]");
    private static final Pattern KEY_CHARS = Pattern.compile("[^a-z0-9]");
    private static final Pattern USER_INFO = Pattern.compile("(?i)([a-z][a-z0-9+.-]*://)[^\\s/?#@]+@");
    private static final Pattern JWT = Pattern.compile("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b");

    private AppLog() { }

    /** 只建立内存会话并启动线程；首屏和后台入口都不等磁盘。新进程与 clear 都换安全整数 epoch。 */
    public static void initialize(Context context) {
        if (context == null || state != null) return;
        try {
            synchronized (INIT_LOCK) {
                if (state != null) return;
                Context app = context.getApplicationContext();
                State created = new State(app == null ? context : app);
                state = created;
                Thread thread = new Thread(created::loop, "app-journal");
                thread.setDaemon(true);
                thread.start();
            }
        } catch (Throwable ignored) { /* 辅助日志不能阻断 Application 或任何业务入口。 */ }
    }

    private static State get(Context context) { initialize(context); return state; }

    /** 小桥只读内存；旧文件的 header 不得重置已经发给页面的 epoch。 */
    public static String sessionJson(Context context) {
        try {
            State s = get(context);
            return s == null ? "{}" : metadata(s, s.generation).toString();
        } catch (Throwable ignored) { return "{}"; }
    }

    public static Scope application(Context context, String source) {
        return new Scope(get(context), "", "", source, "");
    }

    /** Session 必须是调用方捕获的个人会话；车辆车主应显式调用 account，不能猜当前车主。 */
    public static Scope scope(Context context, NativeStore.Session session, String source) {
        String id = session == null ? "" : session.accountId;
        return new Scope(get(context), id, id, source, "");
    }

    /** 详细模式是否仍然有效；过期即关，不需要用户回来手动关。 */
    public static boolean detailEnabled(Context context) {
        try {
            // 0 == Context.MODE_PRIVATE；契约测试的 Android 桩没有该常量。
            return context.getSharedPreferences("coui-log-detail", 0)
                .getLong(DETAIL_KEY, 0L) > System.currentTimeMillis();
        } catch (Throwable ignored) { return false; }
    }

    public static long detailUntil(Context context) {
        try {
            return context.getSharedPreferences("coui-log-detail", 0).getLong(DETAIL_KEY, 0L);
        } catch (Throwable ignored) { return 0L; }
    }

    public static void setDetailEnabled(Context context, boolean enabled) {
        try {
            context.getSharedPreferences("coui-log-detail", 0).edit()
                .putLong(DETAIL_KEY, enabled ? System.currentTimeMillis() + DETAIL_TTL_MS : 0L).apply();
        } catch (Throwable ignored) { }
    }

    public static Scope account(Context context, String id, String label, String source) {
        return new Scope(get(context), label, id, source, "");
    }

    /** 仅供 legacy 日志 sink 判旧；不能拿日志代次去取消通知、车控或其他业务。 */
    public static boolean current(Scope scope) {
        State active = state;
        return scope != null && active != null && scope.owner == active
            && scope.generation == active.generation && scope.sessionId.equals(active.sessionId);
    }

    public static final class Scope {
        public final String account, accountId, source, runId, sessionId;
        public final long generation;
        private final State owner;

        private Scope(State s, String label, String id, String source, String run) {
            this(s, clean(label, 200), clean(id, 200), clean(source, 80), clean(run, 128),
                s == null ? "" : s.sessionId, s == null ? 0 : s.generation);
        }

        private Scope(State s, String label, String id, String source, String run, String session, long epoch) {
            owner = s; account = label; accountId = id; this.source = source; runId = run;
            sessionId = session; generation = epoch;
        }

        public Scope withRun(String run) {
            return new Scope(owner, account, accountId, source, clean(run, 128), sessionId, generation);
        }
    }

    /** Metadata-only network API. Raw URLs, payloads, headers and exception/server text never enter this boundary. */
    private static final Set<String> NETWORK_ALIASES = Set.of("vehicle_list", "integral_total", "user_info", "signin_info", "account_uid_like", "account_uid_favorite", "account_uid_activity", "auth_captcha", "auth_sms", "auth_login", "integral_tasks", "signin_count", "adjust_by_share", "post_mine", "post_square", "post_publish", "post_like", "post_share", "post_delete", "integral_detail", "mine_like", "mine_article", "mine_article_more", "post_detail", "mine_fans", "mine_follows", "msg_list", "msg_unread", "msg_read_all", "msg_del_all", "msg_channel_list", "msg_channel_unread", "msg_channel_read_all", "msg_channel_read", "msg_channel_delete", "msg_channel_del_all", "msg_all_unread", "vehicle_home", "battery_info", "tire_monitor", "tire_sensor_setting", "set_tire_sensor_setting", "tire_stats_24h", "tire_stats_7d", "vehicle_set_items", "vehicle_set_info", "ride_home", "ride_month", "ride_track", "analyse", "service_recharge", "ota_records", "nav_addresses", "wallpaper_page", "wallpaper_count", "wallpaper_detail", "wallpaper_vehicle", "wallpaper_use", "wallpaper_progress", "wallpaper_delete", "wallpaper_save", "theme_list", "ota_check_version", "ota_info", "ota_content", "ota_status", "ota_list", "ota_redpoint", "ota_upstatus", "car_share_list", "car_share_save", "car_share_cancel", "nfc_list", "nfc_rename", "nfc_write_status", "wallpaper_bt_report", "set_motoPlay", "set_property", "set_property2", "set_sound_size", "custom_audio_list", "custom_audio_add", "custom_audio_delete", "set_lowpower", "set_low_power_phone_remind", "charge_power_options", "set_charge_power", "car_horn", "car_ctrl_v2", "car_cmd", "net_unlock", "vcu_lock_status", "unknown", "api_legacy", "map_regeo", "map_regeo_httpdns", "map_tiles", "audio_market", "audio_market_hidden", "audio_upload", "vehicle_art", "vehicle_art_probe", "vehicle_catalog", "captcha_image", "wallpaper_market", "wallpaper_image", "wallpaper_upload", "wallpaper_original", "inductive_capabilities", "web_bridge", "remote_source", "market_doh", "market_route", "app_update", "web_cache", "notices", "widget_image", "wallpaper_publish", "firmware_check", "theme_shop_page", "theme_shop_banners", "theme_shop_detail", "theme_use", "theme_use_progress");
    /** 由接口路径派生的动态别名；只接受小写字母、数字、下划线，长度受限。 */
    private static final java.util.regex.Pattern LEGACY_ALIAS = java.util.regex.Pattern.compile("legacy_[a-z0-9_]{1,40}");
    private static String networkAlias(String value) {
        if (value == null) return "unknown";
        if (NETWORK_ALIASES.contains(value)) return value;
        return LEGACY_ALIAS.matcher(value).matches() ? value : "unknown";
    }
    public static String networkAccountAlias(String session, String id) {
        if (id == null || id.isEmpty()) return "";
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(((session == null ? "" : session) + ":" + id).getBytes(StandardCharsets.UTF_8));
            StringBuilder encoded = new StringBuilder("account-");
            for (int i = 0; i < 8; i++) encoded.append(String.format(Locale.ROOT, "%02x", digest[i] & 255));
            return encoded.toString();
        } catch (Exception ignored) { return "account-private"; }
    }
    private static Scope networkScope(Scope source) {
        if (source == null) source = application(null, "network");
        String account = networkAccountAlias(source.sessionId, source.accountId);
        return new Scope(source.owner, account, account, "network", "", source.sessionId, source.generation);
    }

    public static NetworkRequest startNetwork(Scope scope, String endpointAlias, String method) {
        return startNetwork(scope, endpointAlias, method, "");
    }

    /** path 只用于日志定位：去 host/query，长标识段遮蔽，不改变真实请求。 */
    public static NetworkRequest startNetwork(Scope scope, String endpointAlias, String method, String path) {
        return new NetworkRequest(networkScope(scope), networkAlias(endpointAlias), method, safePath(path));
    }
    /** Explicit actions are events, never synthetic HTTP requests or successful responses. */
    public static void networkAction(Scope scope, String action, String stage) {
        if (!"firmware_check".equals(action)) return;
        if (stage == null || !Set.of("clicked", "started", "skipped", "cancelled", "discarded", "unknown", "failed", "available", "current").contains(stage)) return;
        event(networkScope(scope), "network", "固件检查 firmware_check", stage,
            Set.of("failed", "unknown").contains(stage) ? "warn" : "info", "action=" + action + ";stage=" + stage);
    }
    /** Platform and local-protocol sessions never claim HTTP delivery or upgrade success. */
    public static void networkPlatform(Scope scope, String alias, String stage) {
        boolean meterPhoneOta = "meter_phone_ota".equals(alias);
        if (!meterPhoneOta && (alias == null || !Set.of("audio_market_preview", "audio_preview", "market_challenge", "model_webview").contains(alias))) return;
        if (stage == null || (!Set.of("start", "ready", "error", "stop").contains(stage)
                && !(meterPhoneOta && Set.of("install_requested", "cancelled", "outcome_unknown").contains(stage)))) return;
        event(networkScope(scope), "network", meterPhoneOta ? "本地 TCP 会话 meter_phone_ota" : "平台网络会话 " + alias, stage,
            Set.of("error", "outcome_unknown").contains(stage) ? "warn" : "info", "platform_session=" + alias + ";stage=" + stage);
    }
    public static final class NetworkRequest {
        private final Scope scope;
        private final String id = "n-" + UUID.randomUUID(), api, path;
        private String method;
        private final long at = System.currentTimeMillis(), elapsed = System.nanoTime();
        private long responseAt, durMs;
        private int http;
        private boolean finished, ioStarted;
        /** 详细模式只对新请求生效；过期后新请求自动退回元数据。 */
        private final boolean detail;
        private String headerText = "", requestText = "", responseText = "";
        private String phase = "queued", business = "pending", disposition = "pending", code = "", reason = "";
        private NetworkRequest(Scope scope, String api, String method, String path) {
            this.scope = scope; this.api = api; this.path = path == null ? "" : path;
            this.method = method != null && Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS").contains(method) ? method : "GET";
            this.detail = scope.owner != null && detailEnabled(scope.owner.context);
            publish();
        }

        /** 详细模式下的请求头/请求体；未开启时忽略调用，不改变元数据行。 */
        public synchronized void detailHeaders(java.util.Map<String, String> headers) {
            if (!detail || finished || headers == null || headers.isEmpty()) return;
            String text = headerLines(headers.entrySet().iterator(), 24);
            headerText = clean(text, DETAIL_HEADER_BYTES);
            publish();
        }

        public synchronized void detailBody(Object body) {
            if (!detail || body == null) return;
            requestText = bodyText(body, DETAIL_BODY_BYTES);
            publish();
        }

        public synchronized void detailResponse(Object response) {
            if (!detail || response == null) return;
            responseText = bodyText(response, DETAIL_RESPONSE_BYTES);
            publish();
        }
        public String id() { return id; }
        public synchronized void method(String value) {
            if (!finished && !ioStarted && value != null && Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS").contains(value)) { method = value; publish(); }
        }
        public synchronized void executing() { if (!finished) { phase = "executing"; publish(); } }
        /** The first blocking I/O was attempted; this does not claim delivery to the server. */
        public synchronized void sent() { if (!finished && !ioStarted) { ioStarted = true; phase = "io_started"; publish(); } }
        public synchronized void headers(int status) {
            if (!finished) { http = validHttp(status); ioStarted |= http != 0; phase = "headers"; publish(); }
        }
        public synchronized void complete(String businessCode, boolean ok, boolean unknown) {
            if (finished) return;
            code = businessCode != null && businessCode.matches("[0-9]{1,8}") ? businessCode : "";
            business = unknown ? "unknown" : ok ? "ok" : "failed";
            finish("complete", "");
        }
        public synchronized void failed(String fixedReason) {
            if (finished) return;
            String safe = fixedReason != null && Set.of("transport_error", "connect_timeout", "read_timeout", "dns_failure", "invalid_request").contains(fixedReason) ? fixedReason : "transport_error";
            business = "unknown"; finish("failed", safe);
        }
        public synchronized void cancelled() { if (!finished) { business = "unknown"; finish("cancelled", "cancelled"); } }
        public synchronized void timeout() { if (!finished) { business = "unknown"; finish("timeout", "timeout"); } }
        public synchronized void rejected() { if (!finished) { business = "unknown"; finish("rejected", "queue_full"); } }
        public synchronized void adopted() { if ("pending".equals(disposition)) { disposition = "adopted"; publish(); } }
        public synchronized void discarded() { if (!"discarded".equals(disposition)) { disposition = "discarded"; publish(); } }
        private void finish(String terminal, String fixedReason) {
            finished = true; phase = terminal; reason = fixedReason; responseAt = System.currentTimeMillis();
            durMs = Math.max(0, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - elapsed)); publish();
        }
        private void publish() {
            try {
                if (scope.owner == null) return;
                String level = "failed".equals(phase) || "failed".equals(business) ? "err" : Set.of("cancelled", "timeout", "rejected").contains(phase) || "discarded".equals(disposition) || "unknown".equals(business) ? "warn" : "ok".equals(business) ? "ok" : "info";
                String title = "ota_check_version".equals(api) ? "检查固件更新" : requestTitle(api, path);
                JSONObject meta = new JSONObject().put("metadataOnly", true).put("ioStarted", ioStarted)
                    .put("terminal", finished).put("reason", reason);
                JSONObject row = common(scope, id, at, responseAt, "request", "network", title, phase, level)
                    .put("api", api).put("method", method).put("url", path)
                    .put("reqBody", detail ? requestText : "").put("reqHeaders", detail ? headerText : "")
                    // 详细模式按实际正文写入（空就是空，由页面解释）；未开启时才写元数据标记。
                    .put("respBody", detail ? responseText : meta.toString())
                    .put("respTruncated", detail && responseText.contains(CLIP_MARKER))
                    .put("reqTruncated", detail && requestText.contains(CLIP_MARKER))
                    .put("detail", detail).put("status", http == 0 ? JSONObject.NULL : http)
                    .put("httpOk", http >= 200 && http < 300).put("code", code).put("message", reason)
                    .put("ok", "ok".equals(business)).put("already", false)
                    .put("transport", http != 0 ? "http" : !ioStarted ? "not_sent" : finished ? "failed" : "pending")
                    .put("business", business).put("disposition", disposition).put("durMs", durMs);
                scope.owner.offerNative(normalize(row, "native", scope.sessionId, scope.generation, false));
            } catch (Throwable ignored) { }
        }
    }

    public static Request startMetadataRequest(Scope scope, String alias, String method) {
        return startMetadataRequest(scope, alias, method, "");
    }

    /** 仅元数据；path 只用于让同类请求可区分，去 host/query 后入账。 */
    public static Request startMetadataRequest(Scope scope, String alias, String method, String path) {
        return new Request(scope, alias, method, path, null, true);
    }

    /** 带请求体的元数据请求：详细模式下正文才入账，否则和 4 参版本等价。 */
    public static Request startMetadataRequest(Scope scope, String alias, String method, String path, Object body) {
        return new Request(scope, alias, method, "", path, body, true);
    }

    public static Request startRequest(Scope scope, String api, String method, String url, Object body) {
        return new Request(scope, api, method, url, body);
    }

    /** 请求开始、HTTP 头、业务结果与是否采用是四件事；discard 不覆盖已经收到的 HTTP/业务事实。 */
    public static final class Request {
        private final Scope scope;
        private final String id = "n-" + UUID.randomUUID();
        private final long at = System.currentTimeMillis(), elapsed = System.nanoTime();
        private final String api, method, url, reqBody, path;
        private final NetworkRequest metadata;
        private int http;
        private long responseAt, durMs;
        private String reqHeaders = "", code = "", message = "", respBody = "", transport = "pending", business = "pending";
        private String disposition = "pending", phase = "dispatch", level = "info", discardReason = "";
        private boolean ok, already, finished;

        private Request(Scope s, String api, String method, String url, Object body) {
            this(s, api, method, url, body, false);
        }
        private Request(Scope s, String api, String method, String url, Object body, boolean metadataOnly) {
            this(s, api, method, url, "", body, metadataOnly);
        }
        private Request(Scope s, String api, String method, String url, String path, Object body, boolean metadataOnly) {
            scope = s; this.api = clean(api, 256); this.path = path == null ? "" : safePath(path);
            this.method = clean(method == null || method.isEmpty() ? "GET" : method.toUpperCase(Locale.ROOT), 24);
            metadata = metadataOnly ? startNetwork(s, api, this.method, this.path) : null;
            this.url = metadataOnly ? this.path : safeUrl(url); reqBody = metadataOnly ? "" : bodyText(body, NATIVE_BODY_BYTES);
            publish();
            if (metadata != null && body != null) metadata.detailBody(body);
        }

        public void executing() { if (metadata != null) metadata.executing(); }
        public void sent() { if (metadata != null) metadata.sent(); }

        /** 详细模式下补充头与正文；未开启时是空操作，调用方不必先判断开关。 */
        public void detail(java.util.Map<String, String> headers, Object body) {
            if (metadata != null) { metadata.detailHeaders(headers); metadata.detailBody(body); }
        }

        /** getResponseCode 后立刻记头；随后读流失败仍保留真实 status/httpOk。 */
        public synchronized void headers(int status) {
            try {
                if (finished) return;
                if (metadata != null) { metadata.headers(status); return; }
                http = validHttp(status); transport = http == 0 ? "pending" : "http";
                phase = "headers"; publish();
            } catch (Throwable ignored) { }
        }

        /**
         * 请求头快照：**名字保留、凭据类的值整段隐藏**。排查"签名头到底发没发"靠名字，
         * 值本来就该藏；这里不能整段丢给 clean()——`cfmoto-x-sign:` 里的 `sign` 会被
         * 通用键值规则连名字一起吃掉，名字没了等于这条记录白留。
         */
        public synchronized void requestHeaders(java.util.Map<String, String> headers) {
            try {
                // 详细模式开启时，元数据请求也保留头快照（仍只隐藏 Authorization 一类 token）。
                if (metadata != null) { metadata.detailHeaders(headers); return; }
                if (finished || headers == null || headers.isEmpty()) return;
                reqHeaders = headerLines(headers.entrySet().iterator(), 40);
                publish();
            } catch (Throwable ignored) { }
        }

        public synchronized void finish(int status, String code, String message, boolean ok, boolean already, Object response) {
            if (metadata != null) {
                metadata.detailResponse(response); metadata.headers(status); metadata.complete(code, ok || already, true); return;
            }
            finishResult(status, code, message, ok, already, () -> bodyText(response, NATIVE_BODY_BYTES));
        }

        synchronized void finishApiResponse(int status, String code, String message, boolean ok, boolean already,
                                            Object response, long bytes, boolean truncated, String credential) {
            try {
                if (finished) return;
                if (metadata != null) {
                    metadata.detailResponse(response);
                    metadata.headers(status); metadata.complete(code, ok || already, truncated || response == null); return;
                }
                finishResult(status, maskCredential(code, credential), maskCredential(message, credential), ok, already,
                    () -> nativeResponseText(response, bytes, truncated, credential));
            } catch (Throwable ignored) { }
        }

        private void finishResult(int status, String code, String message, boolean ok, boolean already,
                                  java.util.function.Supplier<String> response) {
            try {
                if (finished) return;
                finished = true;
                int received = validHttp(status); if (received != 0) http = received;
                this.code = clean(code, 128); this.message = clean(message, 1024); respBody = response.get();
                this.ok = ok; this.already = already;
                transport = http == 0 ? "unknown" : "http";
                business = already ? "already" : ok ? "ok" : "failed";
                if (!"discarded".equals(disposition)) disposition = "adopted";
                phase = "discarded".equals(disposition) ? "discarded" : "complete";
                level = "discarded".equals(disposition) ? "warn" : ok || already ? "ok" : "err";
                completeTime(); publish();
            } catch (Throwable ignored) { }
        }

        public synchronized void failed(Throwable failure) {
            try {
                if (finished) return;
                if (metadata != null) {
                    if (Thread.currentThread().isInterrupted()) metadata.cancelled();
                    else if (failure instanceof java.net.SocketTimeoutException) metadata.timeout();
                    else metadata.failed("transport_error");
                    return;
                }
                finished = true; ok = false; already = false; transport = "failed"; business = "unknown";
                message = clean(failure == null ? "request_failed" : failure.getClass().getSimpleName() + ": " + failure.getMessage(), 1024);
                if (!"discarded".equals(disposition)) disposition = "adopted";
                phase = "discarded".equals(disposition) ? "discarded" : "failed";
                level = "err"; completeTime(); publish();
            } catch (Throwable ignored) { }
        }

        public synchronized void discard(String reason) {
            try {
                if (metadata != null) { metadata.discarded(); return; }
                disposition = "discarded"; discardReason = clean(reason, 512); phase = "discarded"; level = "warn";
                publish();
            } catch (Throwable ignored) { }
        }

        private void completeTime() {
            responseAt = System.currentTimeMillis(); durMs = Math.max(0, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - elapsed));
        }

        private void publish() {
            try {
                if (metadata != null || scope == null || scope.owner == null) return;
                JSONObject row = common(scope, id, at, responseAt, "request", "network", requestTitle(api, url), phase, level)
                    .put("api", api).put("method", method).put("url", url).put("reqBody", reqBody).put("respBody", respBody)
                    .put("reqHeaders", reqHeaders)
                    .put("status", http == 0 ? JSONObject.NULL : http).put("httpOk", http >= 200 && http < 300)
                    .put("code", code).put("message", message).put("ok", ok).put("already", already)
                    .put("transport", transport).put("business", business).put("disposition", disposition).put("durMs", durMs);
                if (!discardReason.isEmpty()) row.put("discardReason", discardReason);
                scope.owner.offerNative(normalize(row, "native", scope.sessionId, scope.generation, false));
            } catch (Throwable ignored) { }
        }
    }

    /**
     * 请求头里只有 **token 类**的值隐藏（Authorization 的 Bearer 也是 token）。
     * 签名头（cfmoto-x-sign / cfmoto-x-param）现在完整保留——排查签名问题正需要看真值。
     * 用户 2026-11-02："除了 token 其他全都不要隐藏"。与网页 TOKEN_HEADER 同口径。
     */
    private static final Pattern TOKEN_HEADER = Pattern.compile("(?i)^(authorization|proxy-authorization)$");

    private static boolean secretHeader(String name) {
        String text = name == null ? "" : name.trim();
        return !text.isEmpty() && (TOKEN_HEADER.matcher(text).matches() || sensitive(text));
    }

    /** 请求头快照 → 一行一个 `名字: 值`，与网页 headersOf 同口径（顺序即发送顺序）。 */
    private static String headerLines(Iterator<Map.Entry<String, String>> entries, int limit) {
        StringBuilder out = new StringBuilder();
        while (entries.hasNext()) {
            Map.Entry<String, String> e = entries.next();
            String name = clean(e.getKey(), 4096).replace('\n', ' ').trim();
            if (name.isEmpty()) continue;
            String value = secretHeader(name) ? HIDDEN : clean(e.getValue(), MAX_INPUT);
            if (out.length() > 0) out.append('\n');
            out.append(name).append(": ").append(value);
        }
        return out.toString();
    }

    /** 同一条事件 60 秒内重复出现时并成一行，带 repeat 计数；网络、动作、充电与告警永不合并。 */
    private static final long REPEAT_WINDOW_MS = 60_000L;
    private static final Map<String, Repeat> REPEATS = new java.util.HashMap<>();

    private static final class Repeat {
        final JSONObject row;
        long lastAt;
        int count;
        Repeat(JSONObject row, long at) { this.row = row; this.lastAt = at; this.count = 1; }
    }

    private static boolean repeatable(String category, String level) {
        return !"network".equals(category) && !"action".equals(category) && !"charge".equals(category)
            && !"warn".equals(level) && !"err".equals(level);
    }

    public static void event(Scope scope, String category, String title, String phase, String level, String detail) {
        try {
            if (scope == null || scope.owner == null) return;
            long now = System.currentTimeMillis();
            String text = clean(detail, 4096);
            String key = System.identityHashCode(scope.owner) + "|" + scope.sessionId + "|" + category + "|" + title + "|" + phase + "|" + text;
            JSONObject row = common(scope, "n-" + UUID.randomUUID(), now, now, "event", category, title, phase, level).put("detail", text);
            if (repeatable(category, level)) {
                synchronized (REPEATS) {
                    Repeat seen = REPEATS.get(key);
                    if (seen != null && now - seen.lastAt <= REPEAT_WINDOW_MS) {
                        seen.lastAt = now; seen.count++;
                        row = new JSONObject(seen.row.toString()).put("repeat", seen.count).put("lastAt", now);
                    } else {
                        if (REPEATS.size() > 128) REPEATS.clear();
                        REPEATS.put(key, new Repeat(row, now));
                    }
                }
            }
            scope.owner.offerNative(normalize(row, "native", scope.sessionId, scope.generation, false));
        } catch (Throwable ignored) { }
    }

    /** 通用 Context 事件明确归全局，不在异步回调里偷取此刻的账号。 */
    public static void event(Context context, String category, String title, String phase, String level, String detail) {
        event(application(context, "application"), category, title, phase, level, detail);
    }

    /** 给仍需保留的 legacy sink/logcat 共用；只遮蔽 token，正文不截断（用户 2026-11-02 口径）。 */
    public static String sanitize(String text) { return clean(text, MAX_INPUT); }
    public static String safeText(String text) { return sanitize(text); }

    /** 账本的字段已经受单条上限约束；读回时二次清洗，但不套用 legacy 文本的更小上限。 */
    static String sanitizeJournalField(String text) { return clean(text, MAX_ROW_BYTES); }

    private static String clean(String value, int maxBytes) {
        try {
            if (value == null) return "";
            String text = CONTROLS.matcher(value).replaceAll(" ");
            text = scrubQueries(text);
            text = scrubXml(text);
            text = BEARER.matcher(text).replaceAll("$1 " + HIDDEN);
            Matcher tokenMatcher = TOKEN_PAIRS.matcher(text);
            StringBuffer scrubbed = new StringBuffer();
            while (tokenMatcher.find()) {
                String tokenValue = tokenMatcher.group(2);
                boolean quoted = tokenValue.length() >= 2 && (tokenValue.charAt(0) == '\"' || tokenValue.charAt(0) == '\'');
                String masked = tokenMatcher.group(1) + (quoted
                    ? tokenValue.charAt(0) + HIDDEN + tokenValue.charAt(tokenValue.length() - 1) : HIDDEN);
                tokenMatcher.appendReplacement(scrubbed, Matcher.quoteReplacement(masked));
            }
            tokenMatcher.appendTail(scrubbed);
            text = scrubbed.toString();
            text = INVALID_TOKEN.matcher(text).replaceAll("$1 " + HIDDEN);
            if (!StandardCharsets.UTF_8.newEncoder().canEncode(text)) return "[无效文本]";
            return clip(text, maxBytes);
        } catch (Throwable ignored) { return "[日志文本不可用]"; }
    }

    /**
     * 不能从每个 token 开标签重搜整段闭标签：未闭合的 `<token>x` 重复会把清洗拖成近二次。
     * 游标只前进；闭标签按固定类型弹栈，遮蔽区间按开标签顺序输出，总扫描/复制量 O(N)。
     * 未配对的开标签只遮到下一个 `<` 或末尾，不能吞掉后面的合法 code/password 等非 token 字段。
     * 异常 XML 的两种正文会回显 token，沿用同一道闸；token 标签属性也不带进干净结果。
     */
    private static String scrubXml(CharSequence text) {
        int length = text.length(), offset = 0;
        List<XmlMask> masks = new ArrayList<>(); XmlMask[] tops = new XmlMask[TOKEN_XML_NAMES.length];
        XmlMask pendingText = null;
        while (offset < length) {
            if (text.charAt(offset) != '<') { offset++; continue; }
            int start = offset++;
            if (pendingText != null) { pendingText.end = start; pendingText = null; }
            boolean closing = offset < length && text.charAt(offset) == '/';
            if (closing) offset++;
            int nameStart = offset, localStart = offset;
            while (offset < length && xmlNameChar(text.charAt(offset))) {
                if (text.charAt(offset) == ':') localStart = offset + 1;
                offset++;
            }
            int nameEnd = offset, type = xmlTokenType(text, localStart, nameEnd);
            char quote = 0; int last = nameEnd - 1;
            while (offset < length) {
                char ch = text.charAt(offset);
                // `<` 不能在合法属性里出现；遇到它立即重新识别，残缺标签不能引发重扫或吞后续字段。
                if (ch == '<' || (ch == '>' && quote == 0)) break;
                if (quote == 0 && (ch == '\'' || ch == '"')) quote = ch;
                else if (ch == quote) quote = 0;
                if (!Character.isWhitespace(ch)) last = offset;
                offset++;
            }
            boolean complete = offset < length && text.charAt(offset) == '>';
            if (complete) offset++;
            if (type < 0 || nameStart == nameEnd) continue;
            if (closing) {
                if (complete && tops[type] != null) {
                    XmlMask mask = tops[type]; tops[type] = mask.previous;
                    mask.end = offset; mask.closed = true;
                }
            } else {
                String name = text.subSequence(localStart, nameEnd).toString();
                XmlMask mask = new XmlMask(start, offset, name, tops[type]); masks.add(mask);
                boolean selfClosing = complete && last >= nameEnd && text.charAt(last) == '/';
                if (selfClosing) mask.closed = true;
                else {
                    tops[type] = mask;
                    if (complete) pendingText = mask;
                    // 没有 `>` 的残缺开标签已经扫到 next tag/末尾，原属性/正文仍不能漏出。
                }
            }
        }
        if (pendingText != null) pendingText.end = length;
        if (masks.isEmpty()) return text.toString();
        StringBuilder out = new StringBuilder(length); int copied = 0;
        for (XmlMask mask : masks) {
            if (mask.start < copied) { copied = Math.max(copied, mask.end); continue; }
            out.append(text, copied, mask.start).append('<').append(mask.name).append('>').append(HIDDEN);
            if (mask.closed) out.append("</").append(mask.name).append('>');
            copied = mask.end;
        }
        return out.append(text, copied, length).toString();
    }

    private static final class XmlMask {
        final int start;
        final String name;
        final XmlMask previous;
        int end;
        boolean closed;
        XmlMask(int start, int end, String name, XmlMask previous) {
            this.start = start; this.end = end; this.name = name; this.previous = previous;
        }
    }

    private static boolean xmlNameChar(char ch) {
        return ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' || ch >= '0' && ch <= '9'
            || ch == '_' || ch == '-' || ch == '.' || ch == ':';
    }

    private static int xmlTokenType(CharSequence text, int start, int end) {
        for (int type = 0; type < TOKEN_XML_NAMES.length; type++) {
            String name = TOKEN_XML_NAMES[type];
            if (end - start != name.length()) continue;
            int i = 0;
            while (i < name.length()) {
                char ch = text.charAt(start + i);
                if (ch >= 'A' && ch <= 'Z') ch = (char) (ch + ('a' - 'A'));
                if (ch != name.charAt(i)) break;
                i++;
            }
            if (i == name.length()) return type;
        }
        return -1;
    }

    /** 只有 token 算敏感（与网页 sensitive 同口径）。 */
    private static boolean sensitive(String key) {
        String k = key == null ? "" : KEY_CHARS.matcher(key.toLowerCase(Locale.ROOT)).replaceAll("");
        return k.contains("token");
    }

    private static String scrubQueries(String text) {
        Matcher matcher = QUERY.matcher(text); StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            String key;
            try { key = URLDecoder.decode(matcher.group(2), StandardCharsets.UTF_8.name()); }
            catch (Exception invalid) { key = matcher.group(2); }
            String value = matcher.group(3);
            // 值已被排空（上一轮打码留下的方括号块）就原样留着，否则会叠成连串掩码。
            String replacement = value.isEmpty() ? matcher.group(0)
                : matcher.group(1) + matcher.group(2) + "=" + (sensitive(key) ? HIDDEN : value);
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out); return out.toString();
    }

    /** 请求路径只用于日志定位：去 host / query / fragment，长标识段遮蔽，长度受限。 */
    static String safePath(String value) {
        if (value == null || value.isEmpty()) return "";
        String text = value.trim();
        try {
            java.net.URI uri = java.net.URI.create(text);
            if (uri.isAbsolute()) {
                String raw = uri.getRawPath();
                text = raw == null ? "" : raw;
            }
        } catch (Exception ignored) { /* 非法 URI 按原串处理，下面仍会去掉 query/fragment */ }
        int end = text.length();
        int query = text.indexOf('?'); if (query >= 0 && query < end) end = query;
        int fragment = text.indexOf('#'); if (fragment >= 0 && fragment < end) end = fragment;
        text = text.substring(0, end);
        if (text.isEmpty()) return "";
        if (!text.startsWith("/")) text = "/" + text;
        String[] segments = text.split("/", -1);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < segments.length && out.length() <= 256; i++) {
            if (i > 0) out.append('/');
            out.append(maskPathSegment(segments[i]));
        }
        String path = out.length() == 0 ? "/" : out.toString();
        return path.length() <= 256 ? path : path.substring(0, 255) + "…";
    }

    /** 路径里的标识段（数字 id、长十六进制、17 位 VIN、超长编码串）不落日志。 */
    private static String maskPathSegment(String segment) {
        if (segment == null || segment.isEmpty()) return "";
        if (segment.matches("[0-9]+")) return segment.length() >= 4 ? "{id}" : segment;
        if (segment.matches("[0-9a-fA-F]{16,}")) return "{id}";
        if (segment.matches("[A-Z0-9]{17}")) return "{vin}";
        if (segment.length() > 64) return "{len=" + segment.length() + "}";
        return segment;
    }

    /** 由真实 URL 派生可读的 legacy 别名，只留路径形状，用于区分统一入口下的不同接口。 */
    static String legacyAlias(String url) {
        String path = safePath(url).toLowerCase(Locale.ROOT);
        if (path.isEmpty()) return "legacy_api";
        StringBuilder name = new StringBuilder("legacy");
        for (String raw : path.split("/")) {
            String stem = raw;
            int dot = stem.indexOf('.'); if (dot > 0) stem = stem.substring(0, dot);
            if (stem.isEmpty() || stem.startsWith("{") || stem.matches("[0-9]+")) continue;
            String token = stem.replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
            if (token.isEmpty() || token.startsWith("legacy")) continue;
            if (name.length() + 1 + token.length() > 41) break;
            name.append('_').append(token);
        }
        String alias = name.toString();
        return alias.length() > 7 && LEGACY_ALIAS.matcher(alias).matches() ? alias : "legacy_api";
    }

    private static String safeUrl(String value) {
        // URL 也不截断：长查询串照样完整保留（用户 2026-11-02）。
        try {
            URI uri = new URI(value);
            String text = value;
            // OAuth fragment 也可能带 token；片段不参与接口定位，直接不记录。
            int fragment = text.indexOf('#'); if (fragment >= 0) text = text.substring(0, fragment);
            return clean(text, MAX_INPUT);
        } catch (Exception invalid) { return clean(value, MAX_INPUT); }
    }

    /** 只有超出上限（防爆闸）时才截断，并明确标注截断位置。 */
    private static String clip(String text, int bytes) {
        if (text.getBytes(StandardCharsets.UTF_8).length <= bytes) return text;
        String marker = "\n[超出单条上限，已截断，原长 " + text.length() + " 字符]";
        int remaining = bytes - marker.getBytes(StandardCharsets.UTF_8).length;
        if (remaining < 0) return "";
        int end = 0;
        while (end < text.length()) {
            int cp = text.codePointAt(end);
            int size = cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            if (remaining < size) break;
            remaining -= size;
            end += Character.charCount(cp);
        }
        return text.substring(0, end) + marker;
    }

    /** 只给 ApiClient 的已解析响应留有限正文；超限时保留可解析的元数据，不拼接破碎 JSON。 */
    static String nativeResponseText(Object response, long bytes, boolean truncated, String credential) {
        try {
            JSONObject summary = new JSONObject().put("bytes", bytes).put("truncated", truncated);
            if (!(response instanceof JSONObject)) return summary.put("response", JSONObject.NULL).put("bodyOmitted", true).toString();
            // 大响应不遍历正文；保留 HTTP/业务码/消息（已在同一条日志的独立字段中）。
            if (!truncated && bytes >= 0 && bytes <= STRUCTURED_RESPONSE_BYTES) {
                Object clean = redactNativeResponse(response, credential, 0);
                String complete = summary.put("bodyOmitted", false).put("response", clean).toString();
                if (complete.getBytes(StandardCharsets.UTF_8).length <= STRUCTURED_RESPONSE_BYTES) return complete;
            }
            return summary.put("response", JSONObject.NULL).put("bodyOmitted", true)
                .put("logBodyOmitted", true).toString();
        } catch (Exception ignored) { return "[正文无法序列化]"; }
    }

    private static String maskCredential(String text, String credential) {
        return text == null || credential == null || credential.isEmpty() ? text : text.replace(credential, HIDDEN);
    }

    private static Object redactNativeResponse(Object value, String credential, int depth) throws Exception {
        if (depth > 24) return "[正文嵌套过深，已停止展开]";
        if (value instanceof JSONObject) {
            JSONObject in = (JSONObject) value, out = new JSONObject();
            for (Iterator<String> keys = in.keys(); keys.hasNext();) {
                String key = keys.next();
                String name = KEY_CHARS.matcher(key.toLowerCase(Locale.ROOT)).replaceAll("");
                boolean privateField = sensitive(key) || name.contains("authorization") || name.contains("cookie")
                    || name.contains("password") || name.contains("secret") || name.contains("credential")
                    || name.contains("signature") || PRIVATE_RESPONSE_FIELDS.contains(name);
                String safeKey = clean(JWT.matcher(maskCredential(key, credential)).replaceAll(HIDDEN), 128);
                out.put(safeKey, privateField ? HIDDEN : redactNativeResponse(in.opt(key), credential, depth + 1));
            }
            return out;
        }
        if (value instanceof JSONArray) {
            JSONArray in = (JSONArray) value, out = new JSONArray();
            for (int i = 0; i < in.length(); i++) out.put(redactNativeResponse(in.opt(i), credential, depth + 1));
            return out;
        }
        if (value instanceof String) return clean(JWT.matcher(maskCredential((String) value, credential)).replaceAll(HIDDEN), STRUCTURED_RESPONSE_BYTES);
        return value == null ? JSONObject.NULL : value;
    }

    private static String bodyText(Object value, int cap) {
        try {
            if (value == null || value == JSONObject.NULL) return "";
            Object input = value;
            if (value instanceof String) {
                String text = (String) value;
                String trimmed = text.trim();
                if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                    try {
                        input = trimmed.startsWith("[") ? new JSONArray(trimmed) : new JSONObject(trimmed);
                    } catch (Exception invalid) { return bodyFallback(text, cap); }
                } else return bodyFallback(text, cap);
            }
            Object redacted = redact(input, 0, new int[]{200_000});
            // 字段和所有字符串已逐项处理；不能再对完整 JSON 做正则替换，把引号变成坏 JSON。
            return clip(String.valueOf(redacted), cap);
        } catch (Throwable ignored) { return "[正文无法序列化]"; }
    }

    private static String bodyFallback(String text, int cap) {
        // 先留足余量脱敏，再交给 clip 打截断标记；直接 clean(text, cap) 会静默砍掉尾巴，页面无从判断。
        return clip(clean(text, Math.max(cap * 4, 4096)), cap);
    }

    /**
     * 网页传来的请求头快照（`名字: 值` 多行）同样要过闸门：不能信任"网页已经洗干净了"。
     * 逐行拆开按名字判定，只把 token 类的值换掉，其余连值完整保留、不截断。
     */
    private static String headerText(Object value) {
        String raw = bodyText(value, MAX_ROW_BYTES);
        if (raw.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (String line : raw.split("\n", -1)) {
            String text = line.trim();
            if (text.isEmpty()) continue;
            int colon = text.indexOf(':');
            String name = colon > 0 ? text.substring(0, colon).trim() : text;
            String value2 = colon > 0 ? text.substring(colon + 1).trim() : "";
            String cleanName = clean(name, 4096).replace('\n', ' ').trim();
            if (cleanName.isEmpty()) continue;
            String cleanValue = secretHeader(cleanName) ? HIDDEN : clean(value2, MAX_INPUT);
            if (out.length() > 0) out.append('\n');
            out.append(cleanName).append(": ").append(cleanValue);
        }
        return out.toString();
    }

    /**
     * 正文只隐藏 token 字段，其余连值完整保留（含密码/验证码/签名），不再裁字段数、数组长度或层级。
     * budget[0] 仍保留，但它现在是**防爆闸**而不是"展示上限"：正常记录（几千节点）远碰不到它，
     * 只有合成出来的指数级嵌套对象才会被截断，避免把日志线程拖死或 OOM。
     */
    private static Object redact(Object value, int depth, int[] budget) throws Exception {
        if (--budget[0] < 0) return "[正文过大，已停止展开]";
        if (value == null || value == JSONObject.NULL) return JSONObject.NULL;
        if (depth > 32) return "[正文嵌套过深，已停止展开]";
        if (value instanceof JSONObject) {
            JSONObject out = new JSONObject(); Iterator<String> keys = ((JSONObject) value).keys();
            while (keys.hasNext()) {
                String key = keys.next();
                out.put(clean(key, 128), sensitive(key) ? HIDDEN : redact(((JSONObject) value).opt(key), depth + 1, budget));
            }
            return out;
        }
        if (value instanceof Map<?, ?>) {
            JSONObject out = new JSONObject();
            for (Map.Entry<?, ?> field : ((Map<?, ?>) value).entrySet()) {
                if (!(field.getKey() instanceof String)) continue;
                String key = (String) field.getKey();
                out.put(clean(key, 128), sensitive(key) ? HIDDEN : redact(field.getValue(), depth + 1, budget));
            }
            return out;
        }
        if (value instanceof JSONArray) {
            JSONArray out = new JSONArray(); JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) out.put(redact(array.opt(i), depth + 1, budget));
            return out;
        }
        if (value instanceof Iterable<?>) {
            JSONArray out = new JSONArray();
            for (Object item : (Iterable<?>) value) out.put(redact(item, depth + 1, budget));
            return out;
        }
        if (value instanceof Object[]) {
            JSONArray out = new JSONArray(); Object[] array = (Object[]) value;
            for (Object item : array) out.put(redact(item, depth + 1, budget));
            return out;
        }
        if (value instanceof String || value instanceof Character) return clean(String.valueOf(value), MAX_INPUT);
        if (value instanceof Boolean) return value;
        if (value instanceof Number) return Double.isFinite(((Number) value).doubleValue()) ? value : JSONObject.NULL;
        // 不调用任意对象的 toString，防止它返回凭据、抛异常或在日志线程外做额外业务。
        return "[非结构化正文]";
    }

    /** 固定端点别名 → 用户可读标题；未登记别名继续按路径关键词判断。 */
    private static String aliasTitle(String api) {
        switch (api == null ? "" : api) {
            case "vehicle_home": return "读取车辆状态";
            case "battery_info": return "读取电量状态";
            case "vehicle_set_info": return "读取车辆设置";
            case "vehicle_set_items": return "读取设置项";
            case "tire_monitor": return "读取胎压";
            case "ride_home": return "读取最近骑行";
            case "ride_month": return "读取月度骑行";
            case "ride_track": return "读取骑行轨迹";
            case "msg_list": return "读取消息";
            case "msg_unread": return "读取未读消息数";
            case "msg_read_all": return "全部消息标为已读";
            case "msg_del_all": return "清空消息";
            case "msg_channel_list": return "读取分类消息";
            case "msg_channel_unread": return "读取分类未读数";
            case "msg_channel_read_all": return "分类全部标为已读";
            case "msg_channel_read": return "单条标为已读";
            case "msg_channel_delete": return "删除单条消息";
            case "msg_channel_del_all": return "清空分类消息";
            case "msg_all_unread": return "读取全部未读数";
            case "service_recharge": return "读取智能服务";
            case "integral_total": return "读取积分总数";
            case "integral_tasks": return "读取积分任务";
            case "integral_detail": return "读取积分明细";
            case "user_info": return "读取账号信息";
            case "vehicle_list": return "读取车辆列表";
            case "analyse": return "读取用车分析";
            case "signin_info": return "读取签到状态";
            case "signin_count": return "读取签到次数";
            case "adjust_by_share": return "领取分享积分";
            case "post_mine": return "读取我的帖子";
            case "post_square": return "读取广场帖子";
            case "post_publish": return "发布帖子";
            case "post_like": return "提交点赞";
            case "post_share": return "分享帖子";
            case "post_delete": return "删除帖子";
            case "ota_check_version": return "检查固件更新";
            case "ota_info": return "读取固件信息";
            case "ota_status": return "读取升级状态";
            case "car_cmd": return "车控指令";
            case "car_horn": return "寻车指令";
            case "car_ctrl_v2": return "车控指令";
            case "net_unlock": return "云解锁指令";
            case "vcu_lock_status": return "读取锁车状态";
            case "wallpaper_page": return "读取壁纸列表";
            case "wallpaper_use": return "应用壁纸";
            case "map_regeo": return "逆地理编码";
            case "map_tiles": return "下载地图瓦片";
            case "notices": return "读取公告";
            case "app_update": return "检查应用更新";
            case "widget_image": return "下载小组件车图";
            case "vehicle_art": return "读取车型素材";
            case "vehicle_art_probe": return "探测车型素材";
            case "vehicle_catalog": return "读取车型目录";
            case "remote_source": return "下载远程资源";
            case "firmware_check": return "检查固件更新";
            case "inductive_capabilities": return "读取蓝牙钥匙能力";
            case "web_bridge": return "网页桥接请求";
            case "api_legacy": return "原生网络请求";
            default: return null;
        }
    }

    private static String requestTitle(String api, String url) {
        String name = api == null ? "" : api;
        String fixed = aliasTitle(name);
        if (fixed != null) return fixed;
        String path = (name + " " + (url == null ? "" : url)).toLowerCase(Locale.ROOT);
        if (path.contains("vehiclehomepage") || "home".equals(path.trim())) return "读取车辆状态";
        if (path.contains("vehiclesetinfo")) return "读取车辆设置";
        if (path.contains("batteryinfo")) return "读取电量状态";
        if (path.contains("homerideinfo")) return "读取最近骑行";
        if (path.contains("tire/monitoring")) return "读取胎压";
        if (path.contains("message/list")) return "读取消息";
        if (path.contains("signin/supplementprize") || name.equals("h5_signin_supplement")) return "补领连签盲盒";
        if (path.contains("signin/lottery") || name.equals("h5_signin_lottery")) return "领取连签盲盒";
        if (path.contains("signin/info") || name.equals("h5_signin_info")) return "读取签到状态";
        if (path.contains("signin/count")) return "读取签到次数";
        if (path.contains("/signin") || name.equals("h5_signin")) return "每日签到";
        if (path.contains("totalintegral")) return "读取积分总数";
        if (path.contains("getbyuserid")) return "读取任务积分";
        if (path.contains("minearticleinfo")) return "读取我的帖子";
        if (path.contains("qbtzinfonew")) return "读取广场帖子";
        if (path.contains("likefavoriteinfo")) return "提交点赞";
        if (path.contains("deletearticle")) return "删除任务帖子";
        if (path.contains("commonarticle")) return "发布任务帖子";
        if (path.contains("article/share")) return "分享帖子";
        if (path.contains("adjustbyshare")) return "领取分享积分";
        if (path.contains("network/unlock") || name.equals("net_unlock")) return "云解锁指令";
        if (path.contains("dbpoint/send") || name.equals("car_cmd")) return "车控指令";
        if (path.contains("vehicleinfo/control") || name.equals("car_horn")) return "寻车指令";
        if (path.contains("propertytwo") || name.startsWith("set_")) return "改车辆设置";
        if (path.contains("widget image")) return "下载小组件车图";
        if (path.contains("version.json")) return "检查应用更新";
        if (path.contains(".apk")) return "下载安装包";
        if (path.contains("index.html") || path.contains("remote text") || path.contains("remote download")) return "下载页面资源";
        if (name.matches(".*[\\u4e00-\\u9fff].*")) return clean(name, 512);
        return "原生网络请求";
    }

    private static int validHttp(int http) { return http >= 100 && http <= 599 ? http : 0; }

    private static JSONObject common(Scope scope, String id, long at, long responseAt, String kind, String category,
            String title, String phase, String level) throws Exception {
        return new JSONObject().put("id", id).put("at", at).put("responseAt", responseAt).put("kind", kind)
            .put("category", CATEGORIES.contains(category) ? category : "lifecycle").put("title", clean(title, 512))
            .put("phase", clean(phase, 80)).put("level", LEVELS.contains(level) ? level : "info")
            .put("account", scope.account).put("accountId", scope.accountId).put("source", scope.source)
            .put("producer", "native").put("sessionId", scope.sessionId).put("generation", scope.generation).put("runId", scope.runId);
    }

    private static JSONObject metadata(State s, long epoch) throws Exception {
        return new JSONObject().put("sessionId", s.sessionId).put("generation", epoch).put("at", s.startedAt).put("revision", s.revision);
    }

    private static final class Row {
        final String id, producer, json;
        final long at, generation, revision, updatedAt;
        /** 淘汰优先级：0=告警/错误(最后淘汰)，1=普通请求，2=普通事件，3=心跳类噪声。 */
        final int priority;
        /** 磁盘上这条记录的字节数（压缩后）。用于真实文件体积估算。 */
        final int bytes;
        /**
         * 逻辑体积（正文按**明文**算）。容量淘汰用它，不用 bytes——
         * 否则压缩会让 4MiB 的实际含义变成"明文 12-16MiB"，保留量凭空涨 3-4 倍，
         * 用户看到的记录数远多于设计预期（内存也一起涨）。压缩只省磁盘，不该改保留语义。
         */
        final int logicalBytes;
        /**
         * 只有日志层自己用的淘汰权重：数字越大越先被挤掉。
         *
         * 0 告警/错误 —— 永远最后丢；
         * 1 对账依据 —— 电池采样与监控心跳（「电池样本」「电池历史写入」「采样唤醒」、
         *   kind=monitor、标题含 monitor）。这些行数少、字节小，但只有它们能回答
         *   「那天为什么没有采样」。带运行号的原生离线 OTA 记录也保留在这一层；
         * 2 普通事件与网络请求 —— 网络行一天上千条，只用于排障；
         * 3 纯噪声 —— 小组件重绘、Inductive 心跳。
         *
         * 历史坑（2026-12-05 定位）：以前网络行是 1、采样行是 3，4MiB 逻辑预算一满，
         * 最先被挤掉的正是采样记录——用户导出的 591 条日志里 589 条是网络请求，
         * 「电池样本」一条不剩，等于把唯一的取证线索优先删掉了。
         */
        private static int rank(JSONObject row) {
            String level = row.optString("level"), kind = row.optString("kind"), text = row.optString("title");
            if ("warn".equals(level) || "err".equals(level)) return 0;
            if ("native".equals(row.optString("producer")) && "meter-pack-push".equals(row.optString("source"))
                && !row.optString("runId").isEmpty()) return 1;
            if ("monitor".equals(kind) || text.contains("monitor")
                || text.contains("电池样本") || text.contains("电池历史写入")
                || text.contains("采样唤醒")) return 1;
            if ("request".equals(kind)) return 2;
            return text.contains("小组件本地重绘") || text.contains("Inductive") ? 3 : 2;
        }
        Row(JSONObject row) {
            this(row, -1);
        }
        Row(JSONObject row, int logical) {
            id = row.optString("id"); producer = row.optString("producer"); at = row.optLong("at");
            generation = row.optLong("generation"); revision = row.optLong("revision"); updatedAt = row.optLong("updatedAt", at);
            priority = rank(row);

            json = row.toString(); bytes = json.getBytes(StandardCharsets.UTF_8).length;
            if (logical >= 0) { logicalBytes = logical; return; }
            // compressText 会写 `plainBytes` = 被压掉的明文字节数，加回来就是干净的逻辑体积。
            // 读旧文件（明文、无 Gz）时该字段不存在，逻辑体积就等于磁盘体积。
            logicalBytes = bytes + Math.max(0, row.optInt("plainBytes", 0));
        }
    }

    /** 默认不压缩：只有**落盘**那一步要真压，其余（读、校验、导出）都要明文。 */
    private static Row normalize(JSONObject input, String producer, String session, long generation, boolean strict) throws Exception {
        return normalize(input, producer, session, generation, strict, false);
    }

    /**
     * whitelist + 二次遮蔽；未知字段一律丢弃。请求头只走 `reqHeaders` 这一个清洗过的多行快照
     * （名字保留、凭据值整段隐藏），不接网页传来的原始 `headers` 对象——未知头不能借原生进口、
     * 旧文件或 TXT 导出绕过。
     *
     * compress：**只对落盘路径**为 true。进函数前先把 `xxxGz` 解回明文，出函数后按需再压回去，
     * 所以本函数对调用方永远是「明文进、明文出/压缩出」，其余逻辑不需要知道压缩存在。
     */
    private static Row normalize(JSONObject input, String producer, String session, long generation, boolean strict,
                                 boolean compress) throws Exception {
        // 磁盘上可能是压缩形态：先还原成明文字段，后面的白名单/脱敏/上限计算一律按明文来。
        expandText(input);
        String id = input.optString("id", "");
        if (!id.equals(clean(id, 200)) || !id.matches("[A-Za-z0-9_.:@+\\-]{1,200}")) throw new IOException("invalid_entry");
        Object atValue = input.opt("at");
        if (!(atValue instanceof Number) || !Double.isFinite(((Number) atValue).doubleValue()) || ((Number) atValue).longValue() <= 0)
            throw new IOException("invalid_entry");
        long at = ((Number) atValue).longValue();
        if (strict && at > System.currentTimeMillis() + 60_000L) throw new IOException("invalid_entry");
        String kind = input.optString("kind", "event");
        if (!"request".equals(kind) && !"event".equals(kind)) throw new IOException("invalid_entry");
        String category = input.optString("category", "request".equals(kind) ? "network" : "lifecycle");
        String level = input.optString("level", "info");
        if ("error".equals(level)) level = "err";
        JSONObject out = new JSONObject().put("id", id).put("at", at).put("responseAt", Math.max(0, input.optLong("responseAt", at)))
            .put("kind", kind).put("category", CATEGORIES.contains(category) ? category : "lifecycle")
            .put("title", clean(input.optString("title", ""), 512)).put("phase", clean(input.optString("phase", ""), 80))
            .put("level", LEVELS.contains(level) ? level : "info").put("account", clean(input.optString("account", ""), 200))
            .put("accountId", clean(input.optString("accountId", ""), 200)).put("source", clean(input.optString("source", ""), 80))
            .put("producer", producer).put("sessionId", clean(session, 80)).put("generation", generation)
            .put("runId", clean(input.optString("runId", ""), 128));
        if ("request".equals(kind)) {
            int http = validHttp(input.optInt("status", 0));
            boolean ok = input.optBoolean("ok", false), already = input.optBoolean("already", false);
            String transport = input.optString("transport", http == 0 ? "unknown" : "http");
            String business = input.optString("business", already ? "already" : input.has("ok") ? ok ? "ok" : "failed" : "unknown");
            String disposition = input.optString("disposition", input.optBoolean("stale", false) ? "discarded" : "adopted");
            out.put("method", clean(input.optString("method", "GET").toUpperCase(Locale.ROOT), 24))
                .put("api", clean(input.optString("api", ""), 256)).put("url", safeUrl(input.optString("url", "")))
                .put("reqBody", bodyText(input.opt("reqBody"), MAX_ROW_BYTES)).put("respBody", bodyText(input.opt("respBody"), MAX_ROW_BYTES))
                .put("reqHeaders", headerText(input.opt("reqHeaders")))
                .put("detail", input.optBoolean("detail"))
                .put("reqTruncated", input.optBoolean("reqTruncated"))
                .put("respTruncated", input.optBoolean("respTruncated"))
                .put("status", http == 0 ? JSONObject.NULL : http).put("httpOk", http >= 200 && http < 300)
                .put("code", clean(input.optString("code", ""), 128)).put("message", clean(input.optString("message", ""), 1024))
                .put("ok", ok).put("already", already)
                .put("transport", Set.of("pending", "http", "failed", "unknown", "not_sent").contains(transport) ? transport : "unknown")
                .put("business", Set.of("pending", "ok", "already", "failed", "unknown").contains(business) ? business : "unknown")
                .put("disposition", Set.of("pending", "adopted", "discarded").contains(disposition) ? disposition : "adopted")
                .put("durMs", Math.max(0, input.optLong("durMs", 0)));
            if (input.has("discardReason")) out.put("discardReason", clean(input.optString("discardReason"), 512));
            for (String field : new String[]{"n", "firstAt", "durSum", "durMax"})
                if (input.has(field)) out.put(field, Math.max(0, input.optLong(field)));
            for (String field : new String[]{"stale", "demo", "noncurrent", "stripped"})
                if (input.has(field)) out.put(field, input.optBoolean(field));
        } else {
            out.put("detail", clean(input.optString("detail", ""), MAX_ROW_BYTES));
            for (String field : new String[]{"repeat", "lastAt"})
                if (input.has(field)) out.put(field, Math.max(0, input.optLong(field)));
            if (input.has("extra")) out.put("extra", bodyText(input.opt("extra"), MAX_ROW_BYTES));
            if ("lifecycle".equals(category) && (Boolean.TRUE.equals(input.opt("divider"))
                || ("native".equals(producer) && ("APP 启动".equals(input.optString("title"))
                    || "日志重新开始".equals(input.optString("title")))))) out.put("divider", true);
        }
        for (String field : new String[]{"revision", "updatedAt"})
            if (input.has(field)) out.put(field, Math.max(0, Math.min(MAX_SAFE_INTEGER, input.optLong(field))));
        // 单条上限只作防爆闸（1MiB）。超了才按字段剪，并明确标注——正常记录不该走到这里。
        String[] large = {"reqBody", "respBody", "reqHeaders", "detail", "extra", "message", "url"};
        if (out.toString().getBytes(StandardCharsets.UTF_8).length > MAX_ROW_BYTES) {
            out.put("truncated", true);
            for (String field : large) if (out.has(field)) out.put(field, clip(out.optString(field), MAX_ROW_BYTES / 2));
        }
        if (out.toString().getBytes(StandardCharsets.UTF_8).length > MAX_ROW_BYTES) throw new IOException("entry_too_large");
        // 落盘前把大正文压成 `字段Gz`（见 TEXT_FIELDS）。只影响磁盘表示：
        // 读路径每次都走 normalize，进函数时先把 `Gz` 解回明文，所以内存/网页/导出看到的永远是明文。
        if (compress) compressText(out);
        return new Row(out);
    }

    /**
     * 要压的字段：只有**大块自由文本**。时间/状态/URL/账号这些短字段保持明文——
     * 它们占不了多少字节，压了反而让"打开文件也能看懂一眼"这个排查便利消失。
     * 压成 base64 存进同名 + `Gz` 的字段，原字段删掉（磁盘上不出现明文）。
     */
    private static final String[] TEXT_FIELDS = {"reqBody", "respBody", "reqHeaders", "detail", "extra"};
    /** 小于这个长度不值得压：deflate 头 + base64 膨胀约 30 字节，压了反而更大。 */
    private static final int COMPRESS_MIN = 200;

    private static void compressText(JSONObject out) {
        int saved = 0;
        for (String field : TEXT_FIELDS) {
            String text = out.optString(field, "");
            if (text.isEmpty()) continue;
            if (text.length() < COMPRESS_MIN) continue;
            try {
                int plainBytes = text.getBytes(StandardCharsets.UTF_8).length;
                byte[] packed = deflate(text.getBytes(StandardCharsets.UTF_8));
                int gzBytes = (packed.length + 2) / 3 * 4;
                // 只有真变小才换（base64 会膨胀 1/3，短文本压完可能更大）。
                if (gzBytes + 24 >= plainBytes) continue;
                out.remove(field);
                out.put(field + "Gz", java.util.Base64.getEncoder().encodeToString(packed));
                saved += plainBytes - gzBytes;
            } catch (Exception ignored) {
                // 压不动就留明文：压缩是优化，绝不能让一条记录的写入因为压缩失败而丢掉。
            }
        }
        // 记下"这条记录原本有多大"：容量淘汰按明文算，压缩不能变相放宽保留量。
        if (saved != 0) try { out.put("plainBytes", saved); } catch (Exception ignored) { }
    }

    /** 把磁盘上的 `xxxGz` 还原成明文 `xxx`；老明文记录原样放过（向后兼容，见 SCHEMA 迁移）。 */
    private static void expandText(JSONObject input) {
        for (String field : TEXT_FIELDS) {
            String gz = input.optString(field + "Gz", "");
            if (gz.isEmpty()) continue;
            try {
                byte[] pack = java.util.Base64.getDecoder().decode(gz);
                input.put(field, new String(inflate(pack), StandardCharsets.UTF_8));
                input.remove(field + "Gz");
            } catch (Exception broken) {
                // 解不开就当这条没压过：宁可在列表里显示一个空正文，也不能让整本日志读失败。
                input.remove(field + "Gz");
            }
        }
    }

    private static byte[] deflate(byte[] plain) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(64, plain.length / 2));
        Deflater d = new Deflater(Deflater.BEST_SPEED);
        try (DeflaterOutputStream out = new DeflaterOutputStream(bos, d)) { out.write(plain); }
        finally { d.end(); }
        return bos.toByteArray();
    }

    /** 解压带溢出闸：损坏/伪造的压缩串不能把日志线程撑爆。 */
    private static byte[] inflate(byte[] compressed) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(64, compressed.length * 3));
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(compressed))) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > MAX_ROW_BYTES) throw new IOException("inflate_overflow");
            }
        }
        return bos.toByteArray();
    }

    static void validateJson(String text, int maxBytes, boolean array) throws Exception {
        if (text == null || text.length() > maxBytes || !StandardCharsets.UTF_8.newEncoder().canEncode(text)
                || text.getBytes(StandardCharsets.UTF_8).length > maxBytes) throw new IOException("too_large");
        int depth = 0; boolean string = false, escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (string) {
                if (escaped) escaped = false;
                else if (ch == '\\') escaped = true;
                else if (ch == '"') string = false;
            } else if (ch == '"') string = true;
            else if (ch == '[' || ch == '{') { if (++depth > 24) throw new IOException("too_deep"); }
            else if (ch == ']' || ch == '}') depth--;
        }
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setLenient(false);
            if (array) reader.beginArray(); else reader.beginObject();
            while (reader.hasNext()) { if (!array) reader.nextName(); reader.skipValue(); }
            if (array) reader.endArray(); else reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("invalid_json");
        }
    }

    /** 旧 requests/KV 镜像只洗日志内容，不套 ledger whitelist、不截断结构；适配器负责自己的锁和原子重写。 */
    static String redactLegacyDiag(String text) throws Exception {
        final int cap = 2 * 1024 * 1024;
        try { validateJson(text, cap, true); }
        catch (Exception invalid) { throw new IOException("invalid_json"); }
        JSONArray input = new JSONArray(text), output = new JSONArray();
        if (input.length() > 4096) throw new IOException("too_many_entries");
        for (int i = 0; i < input.length(); i++) {
            JSONObject row = input.optJSONObject(i);
            if (row == null) throw new IOException("invalid_entry");
            output.put(redactLegacyValue(row, 0, new int[]{200_000}));
        }
        String safe = output.toString();
        if (safe.getBytes(StandardCharsets.UTF_8).length > cap) throw new IOException("too_large");
        return safe;
    }

    private static Object redactLegacyValue(Object value, int depth, int[] budget) throws Exception {
        if (--budget[0] < 0 || depth > 24) throw new IOException("too_deep");
        if (value == null || value == JSONObject.NULL) return JSONObject.NULL;
        if (value instanceof JSONObject) {
            JSONObject safe = new JSONObject(); Iterator<String> keys = ((JSONObject) value).keys();
            while (keys.hasNext()) {
                String key = keys.next();
                safe.put(key, sensitive(key) ? HIDDEN : redactLegacyValue(((JSONObject) value).opt(key), depth + 1, budget));
            }
            return safe;
        }
        if (value instanceof JSONArray) {
            JSONArray safe = new JSONArray(), array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) safe.put(redactLegacyValue(array.opt(i), depth + 1, budget));
            return safe;
        }
        if (value instanceof String) {
            String text = (String) value, trimmed = text.trim();
            // 旧镜像安全重写不能把正常大正文悄悄改成占位符；超出处理上限则整份保留并明确重试失败。
            if (text.length() > MAX_INPUT) throw new IOException("too_large");
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                try { validateJson(trimmed, 2 * 1024 * 1024, trimmed.startsWith("[")); }
                catch (Exception invalid) { return bodyFallback(text, 2 * 1024 * 1024); }
                Object body = trimmed.startsWith("[") ? new JSONArray(trimmed) : new JSONObject(trimmed);
                return redactLegacyValue(body, depth + 1, budget).toString();
            }
            return bodyFallback(text, 2 * 1024 * 1024);
        }
        return value;
    }

    static final class PreparedAppend {
        final long generation;
        final List<Row> rows;
        PreparedAppend(long generation, List<Row> rows) {
            this.generation = generation; this.rows = java.util.Collections.unmodifiableList(new ArrayList<>(rows));
        }
    }

    /** 在 bridge 排队之前就去掉凭据；queue closure 不得持有网页原始正文。 */
    static PreparedAppend prepareAppend(Context context, String text) throws Exception {
        // 已经严格校验并打码的明文才可入队；桥返回前不 Deflate，不能把压缩伪装成 async。
        // 解析/UTF-8 预算和清洗仍是 O(N)，但压缩只留给串行落盘线程的 upsert 收口。
        State s = get(context); if (s == null) throw new IOException("journal_unavailable");
        validateJson(text, MAX_IMPORT_BYTES, false);
        JSONObject input = new JSONObject(text); Object epoch = input.opt("generation");
        if (!(epoch instanceof Number) || !Double.isFinite(((Number) epoch).doubleValue())
            || ((Number) epoch).doubleValue() != ((Number) epoch).longValue()
            || ((Number) epoch).longValue() <= 0 || ((Number) epoch).longValue() > MAX_SAFE_INTEGER) throw new IOException("invalid_generation");
        long generation = ((Number) epoch).longValue(); JSONArray entries = input.optJSONArray("entries");
        if (entries == null || entries.length() > 200) throw new IOException("invalid_entries");
        List<Row> rows = new ArrayList<>(); Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject row = entries.optJSONObject(i); if (row == null) throw new IOException("invalid_entry");
            if (row.has("generation") && row.optLong("generation", -1) != generation) throw new IOException("generation_mismatch");
            // 新页面可以把只读 native 行混在缓存里，但不能导入或改写它们。
            if ("native".equals(row.optString("producer", ""))) continue;
            Row safe = normalize(row, "web", row.optString("sessionId", s.sessionId), generation, true);
            if (!ids.add(safe.id)) throw new IOException("duplicate_id");
            rows.add(safe);
        }
        return new PreparedAppend(generation, rows);
    }

    static String append(Context context, PreparedAppend append) throws Exception {
        State s = required(context);
        return s.submit(() -> s.importRows(append)).getResult();
    }

    static String readJson(Context context, String after, int limit) throws Exception {
        return readJson(context, after, limit, null);
    }

    static String readJson(Context context, String after, int limit, Long sinceRevision) throws Exception {
        State s = required(context); String cursor = after == null ? "" : after;
        if (!cursor.isEmpty() && !cursor.matches("[A-Za-z0-9_.:@+\\-]{1,200}")) throw new IOException("invalid_cursor");
        if (limit < 1 || limit > 200) throw new IOException("invalid_limit");
        if (sinceRevision != null && (sinceRevision < 0 || sinceRevision > MAX_SAFE_INTEGER)) throw new IOException("invalid_revision");
        return s.submit(() -> s.read(cursor, limit, sinceRevision)).getResult();
    }

    static final class ClearTicket {
        final long generation;
        final Job job;
        ClearTicket(long generation, Job job) { this.generation = generation; this.job = job; }
    }

    /** 只有 LocalStorageJobs 已接受 ticket 后才调用；在桥返回前换 epoch，不等 IO 队列执行 clear。 */
    static ClearTicket acceptClear(Context context) throws Exception {
        State s = required(context);
        synchronized (s.queueLock) {
            if (s.controls >= MAX_CONTROLS) throw new IOException("journal_busy");
            long generation = nextEpoch(); s.generation = generation; s.clearAccepted = true; s.pendingDrops = 0;
            Iterator<Job> pending = s.queue.iterator();
            while (pending.hasNext()) {
                Job job = pending.next();
                if (job.row != null) { pending.remove(); s.queuedRows--; s.queuedBytes -= job.row.bytes; }
            }
            long at = System.currentTimeMillis();
            Job job = new Job(() -> s.clear(generation, at));
            s.queue.addLast(job); s.controls++; s.queueLock.notifyAll();
            return new ClearTicket(generation, job);
        }
    }

    static String finishClear(ClearTicket ticket) throws Exception {
        if (ticket == null) throw new IOException("journal_unavailable");
        return ticket.job.getResult();
    }

    /** 同步确认仅供离线回归/后台工具；UI 必须用 begin/poll ticket，不能在主线程等盘。 */
    public static void flush(Context context) throws IOException {
        try { State s = required(context); s.submit(() -> { s.ensureAvailable(); s.prune(); s.persist(); return ""; }).getResult(); }
        catch (Exception failure) { throw ioError(failure); }
    }

    public static String clear(Context context) throws IOException {
        try { return finishClear(acceptClear(context)); }
        catch (Exception failure) { throw ioError(failure); }
    }

    static String exportText(Context context) throws Exception {
        State s = required(context);
        return s.submit(() -> s.text()).getResult();
    }

    static void visitStored(Context context, java.util.function.Consumer<File> visitor) {
        if (context != null) visitor.accept(new File(context.getFilesDir(), "app-log"));
    }

    private static State required(Context context) throws IOException {
        State s = get(context); if (s == null) throw new IOException("journal_unavailable"); return s;
    }

    private static long nextEpoch() {
        long next = EPOCH.incrementAndGet();
        if (next <= 0 || next > MAX_SAFE_INTEGER) { EPOCH.set(1); return EPOCH.incrementAndGet(); }
        return next;
    }

    private static IOException ioError(Exception failure) {
        String error = failure.getMessage();
        return new IOException(error != null && error.matches("[a-z_]{1,40}") ? error : "journal_failed");
    }

    private interface Work { String run() throws Exception; }

    private static final class Job {
        final Row row;
        final Work work;
        final CompletableFuture<String> result = new CompletableFuture<>();
        Job(Row row) { this.row = row; work = null; }
        Job(Work work) { row = null; this.work = work; }
        String getResult() throws Exception {
            try { return result.get(30, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("journal_interrupted"); }
            catch (TimeoutException timeout) { throw new IOException("journal_timeout"); }
            catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof Exception) throw (Exception) cause;
                throw new IOException("journal_failed");
            }
        }
    }

    private static final class State {
        final Context context;
        final String sessionId = UUID.randomUUID().toString();
        final long startedAt = System.currentTimeMillis();
        volatile long generation = nextEpoch();
        volatile boolean clearAccepted;
        final Object queueLock = new Object();
        final ArrayDeque<Job> queue = new ArrayDeque<>();
        int queuedRows, queuedBytes, controls;
        long pendingDrops, droppedQueue;
        final LinkedHashMap<String, Row> rows = new LinkedHashMap<>();
        final TreeSet<Row> chronological = new TreeSet<>(Comparator.comparingLong((Row row) -> row.at).thenComparing(row -> row.id));
        final TreeSet<Row> changes = new TreeSet<>(Comparator.comparingLong((Row row) -> row.revision).thenComparing(row -> row.id));
        volatile long revision;
        long prunedRevision;
        long bytes, prunedAge, prunedEntries, prunedBytes, writeFailures;
        boolean migrated, unavailable, dirty;
        long nativeFlushAt;
        File target;

        State(Context context) { this.context = context; }

        void offerNative(Row row) {
            synchronized (queueLock) {
                if (row.generation != generation) return;
                if (queuedRows >= MAX_QUEUE || queuedBytes + row.bytes > MAX_QUEUE_BYTES) {
                    pendingDrops++; droppedQueue++; queueLock.notifyAll(); return;
                }
                queue.addLast(new Job(row)); queuedRows++; queuedBytes += row.bytes; queueLock.notifyAll();
            }
        }

        Job submit(Work work) throws IOException {
            synchronized (queueLock) {
                if (controls >= MAX_CONTROLS) throw new IOException("journal_busy");
                Job job = new Job(work); controls++; queue.addLast(job); queueLock.notifyAll(); return job;
            }
        }

        void loop() {
            try { load(); } catch (Throwable failure) { unavailable = true; writeFailures++; }
            while (true) {
                Job first; List<Row> batch = new ArrayList<>(); long drops = 0;
                synchronized (queueLock) {
                    while (queue.isEmpty() && pendingDrops == 0) {
                        try {
                            if (dirty && !unavailable && nativeFlushAt > 0) {
                                long remaining = nativeFlushAt - System.nanoTime();
                                if (remaining <= 0) break;
                                TimeUnit.NANOSECONDS.timedWait(queueLock, remaining);
                            } else queueLock.wait();
                        } catch (InterruptedException ignored) { }
                    }
                    first = queue.pollFirst();
                    if (first == null || first.row != null) {
                        if (first != null) { batch.add(first.row); queuedRows--; queuedBytes -= first.row.bytes; }
                        while (batch.size() < 64 && !queue.isEmpty() && queue.peekFirst().row != null) {
                            Row row = queue.removeFirst().row; queuedRows--; queuedBytes -= row.bytes; batch.add(row);
                        }
                        drops = pendingDrops; pendingDrops = 0;
                    } else if (controls > 0) controls--;
                }
                if (first == null || first.row != null) {
                    try {
                        for (Row row : batch) if (row.generation == generation) upsert(row);
                        if (drops > 0) {
                            Scope scope = new Scope(this, "", "", "journal", ""); long now = System.currentTimeMillis();
                            upsert(normalize(common(scope, "n-" + UUID.randomUUID(), now, now, "event", "background",
                                "日志队列已满", "drop", "warn").put("detail", "已跳过 " + drops + " 条日志，业务照常运行。"),
                                "native", sessionId, scope.generation, false));
                        }
                        prune();
                        // start/headers/finish 常在同一瞬间产生；最多等 350ms 合并一次，control 会立即唤醒。
                        if (dirty && !unavailable) {
                            if (nativeFlushAt == 0) nativeFlushAt = System.nanoTime() + COALESCE_NS;
                            if (System.nanoTime() >= nativeFlushAt) persist();
                        }
                    } catch (Throwable failure) { writeFailures++; nativeFlushAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(2); }
                } else {
                    try { first.result.complete(first.work.run()); }
                    catch (Throwable failure) { first.result.completeExceptionally(failure); }
                }
            }
        }

        void upsert(Row row) throws Exception {
            JSONObject input = new JSONObject(row.json); input.remove("revision"); input.remove("updatedAt");
            Row old = rows.get(row.id);
            if (old != null) {
                JSONObject previous = new JSONObject(old.json); expandText(previous);
                previous.remove("revision"); previous.remove("updatedAt"); previous.remove("plainBytes");
                // expandText 把正文插回末尾，键序会变化；逐字段比较，不能用序列化键序触发重复压缩。
                boolean same = previous.length() == input.length(); Iterator<String> keys = input.keys();
                while (same && keys.hasNext()) {
                    String key = keys.next(); same = java.util.Objects.equals(previous.opt(key), input.opt(key));
                }
                if (same) return;
            }
            input.put("revision", ++revision).put("updatedAt", System.currentTimeMillis());
            // upsert 是落盘的唯一压缩收口：准备和导入只清洗明文，不能重复 Deflate 拖慢首屏/队列。
            // 这里保持 compress=true，否则会把磁盘压缩静默改回明文。
            row = normalize(input, row.producer, input.optString("sessionId"), row.generation, false, true);
            index(row);
        }

        void index(Row row) {
            Row old = rows.put(row.id, row);
            if (old != null) { chronological.remove(old); changes.remove(old); bytes -= old.logicalBytes + 1L; }
            chronological.add(row); changes.add(row); bytes += row.logicalBytes + 1L;
            revision = Math.max(revision, row.revision); dirty = true;
        }

        void remove(Row row) {
            rows.remove(row.id); chronological.remove(row); changes.remove(row); bytes -= row.logicalBytes + 1L;
            // 增量读必须知道旧页有删除；不另保存整份大正文的变更环。
            prunedRevision = ++revision; dirty = true;
        }

        void prune() {
            long cutoff = System.currentTimeMillis() - MAX_AGE_MS;
            while (!chronological.isEmpty() && chronological.first().at <= cutoff) { remove(chronological.first()); prunedAge++; }
            // 容量淘汰先丢心跳/普通事件，告警与错误最后丢：翻历史时最需要的是错误。
            while (rows.size() > MAX_ENTRIES) { Row victim = victim(); if (victim == null) break; remove(victim); prunedEntries++; }
            // 留 header/统计的固定余量，文件整体而非只正文不得超过 4MiB。
            while (bytes + 4096 > MAX_BYTES && rows.size() > 1) { Row victim = victim(); if (victim == null) break; remove(victim); prunedBytes++; }
        }

        private Row victim() {
            Row best = null, fallback = null;
            for (Row row : chronological) {
                if (best == null || row.priority > best.priority || (row.priority == best.priority && row.at < best.at)) best = row;
                if (row.priority > 0 && (fallback == null || fallback.priority < row.priority
                    || (fallback.priority == row.priority && row.at < fallback.at))) fallback = row;
            }
            return fallback != null ? fallback : best;
        }

        void ensureAvailable() throws IOException { if (unavailable) throw new IOException("journal_unavailable"); }

        String importRows(PreparedAppend append) throws Exception {
            ensureAvailable(); if (append.generation != generation) throw new IOException("generation_mismatch");
            LinkedHashMap<String, Row> before = new LinkedHashMap<>(rows);
            long age = prunedAge, entries = prunedEntries, size = prunedBytes, previousRevision = revision, previousPrunedRevision = prunedRevision;
            boolean wasDirty = dirty; int count = 0;
            try {
                for (Row row : append.rows) {
                    if (append.generation != generation) throw new IOException("generation_mismatch");
                    // PreparedAppend 只持有已校验/打码的明文 Row；不能先压再交 upsert 解压重压。
                    // 即使旧调用方给了压缩 Row，normalize 默认展开成明文；真正 Deflate 只在 upsert。
                    JSONObject input = new JSONObject(row.json);
                    Row safe = normalize(input, "web", input.optString("sessionId"), append.generation, true);
                    Row old = rows.get(safe.id);
                    if (old != null && ("native".equals(old.producer) || old.generation != append.generation)) continue;
                    if (old == null || !old.json.equals(safe.json)) { upsert(safe); count++; }
                }
                prune(); if (append.generation != generation) throw new IOException("generation_mismatch");
                if (dirty) persist();
                if (append.generation != generation) throw new IOException("generation_mismatch");
                return metadata(this, generation).put("count", count).toString();
            } catch (Exception failure) {
                rows.clear(); rows.putAll(before); chronological.clear(); chronological.addAll(before.values());
                changes.clear(); changes.addAll(before.values()); revision = previousRevision; prunedRevision = previousPrunedRevision;
                bytes = 0; for (Row row : before.values()) bytes += row.logicalBytes + 1L;
                prunedAge = age; prunedEntries = entries; prunedBytes = size; dirty = wasDirty;
                throw failure;
            }
        }

        String read(String after, int limit, Long sinceRevision) throws Exception {
            ensureAvailable(); prune(); if (dirty) persist();
            long oldest = changes.isEmpty() ? revision : changes.first().revision;
            if (sinceRevision != null && (sinceRevision < prunedRevision || sinceRevision > revision)) {
                return metadata(this, generation).put("entries", new JSONArray()).put("nextAfter", "")
                    .put("oldestRevision", oldest).put("resetRequired", true).put("prunedRevision", prunedRevision).put("stats", stats()).toString();
            }
            JSONArray page = new JSONArray(); boolean found = after.isEmpty(), more = false; String last = ""; int size = 2;
            Iterable<Row> ordered = sinceRevision == null ? chronological.descendingSet() : changes.descendingSet();
            for (Row row : ordered) {
                if (sinceRevision != null && row.revision <= sinceRevision) break;
                if (!found) { if (row.id.equals(after)) found = true; continue; }
                JSONObject input = new JSONObject(row.json);
                Row safe = normalize(input, row.producer, input.optString("sessionId"), row.generation, false);
                if (page.length() >= limit || size + safe.bytes + 1 > MAX_PAGE_BYTES) { more = true; break; }
                page.put(new JSONObject(safe.json)); size += safe.bytes + 1; last = safe.id;
            }
            if (!found) throw new IOException("cursor_expired");
            return metadata(this, generation).put("entries", page).put("nextAfter", more ? last : "")
                .put("oldestRevision", oldest).put("resetRequired", false).put("prunedRevision", prunedRevision).put("stats", stats()).toString();
        }

        JSONObject stats() throws Exception {
            int pending; long dropped;
            synchronized (queueLock) { pending = queuedRows; dropped = droppedQueue; }
            return new JSONObject().put("count", rows.size()).put("bytes", bytes).put("storedBytes", target == null ? 0 : target.length())
                .put("maxAgeMs", MAX_AGE_MS).put("retentionDays", 3).put("maxEntries", MAX_ENTRIES).put("maxBytes", MAX_BYTES)
                .put("maxEntryBytes", MAX_ROW_BYTES).put("pageBytes", MAX_PAGE_BYTES).put("queueCapacity", MAX_QUEUE)
                .put("pending", pending).put("droppedQueue", dropped).put("prunedAge", prunedAge)
                .put("prunedEntries", prunedEntries).put("prunedBytes", prunedBytes).put("writeFailures", writeFailures)
                .put("migrated", migrated).put("revision", revision).put("prunedRevision", prunedRevision);
        }

        String clear(long epoch, long at) throws Exception {
            if (epoch != generation) throw new IOException("generation_mismatch");
            rows.clear(); chronological.clear(); changes.clear(); bytes = 0; dirty = true; migrated = true; unavailable = false;
            prunedRevision = ++revision;
            Scope scope = new Scope(this, "", "", "application", "", sessionId, epoch);
            upsert(normalize(common(scope, "n-" + UUID.randomUUID(), at, at, "event", "lifecycle",
                "日志重新开始", "restart", "info").put("detail", "旧日志已清空。"), "native", sessionId, epoch, false));
            persist();
            // 不拿业务锁；旧来源清理失败必须有失败回执，中央墓碑仍阻止它们被重新迁移。
            clearLegacy(context);
            return metadata(this, generation).put("count", rows.size()).toString();
        }

        String text() throws Exception {
            ensureAvailable(); prune(); if (dirty) persist();
            StringBuilder out = new StringBuilder("极核面板应用日志\n");
            SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);
            out.append("导出时间：").append(date.format(new Date())).append("\n当前会话：").append(sessionId)
                .append("\n日志代次：").append(generation).append("\n记录数量：").append(rows.size())
                .append("\n保留上限：3 天 / 6000 条 / 4 MiB（不保证全量）\n\n");
            for (Row row : chronological) {
                JSONObject input = new JSONObject(row.json);
                Row safe = normalize(input, row.producer, input.optString("sessionId"), row.generation, false);
                JSONObject entry = new JSONObject(safe.json);
                if (entry.optBoolean("divider")) out.append("================ 会话分隔 ================\n");
                out.append('[').append(date.format(new Date(row.at))).append("] ").append(entry.optString("title"))
                    .append("  [").append(entry.optString("level")).append("]\n")
                    .append("账号：").append(entry.optString("account").isEmpty() ? "全局" : entry.optString("account"))
                    .append("  账号ID：").append(entry.optString("accountId"))
                    .append("\n分类：").append(entry.optString("category")).append("  阶段：").append(entry.optString("phase"))
                    .append("  来源：").append(entry.optString("source")).append(" / ").append(entry.optString("producer"))
                    .append("\n会话：").append(entry.optString("sessionId")).append("  代次：").append(entry.optLong("generation"))
                    .append("  运行号：").append(entry.optString("runId")).append("\n");
                if ("request".equals(entry.optString("kind"))) {
                    out.append("请求：").append(entry.optString("method")).append(' ').append(entry.optString("url"))
                        .append("\nHTTP：").append(entry.isNull("status") ? "未收到状态" : entry.optInt("status"))
                        .append("  HTTP成功：").append(entry.optBoolean("httpOk"))
                        .append("  传输：").append(entry.optString("transport"))
                        .append("\n业务：").append(entry.optString("business")).append("  业务码：").append(entry.optString("code"))
                        .append("  采用：").append(entry.optString("disposition"))
                        .append("  耗时：").append(entry.optLong("durMs")).append(" ms\n")
                        .append("响应时间：").append(entry.optLong("responseAt") > 0
                            ? date.format(new Date(entry.optLong("responseAt"))) : "等待结果").append("\n");
                    for (String field : new String[]{"reqHeaders", "message", "discardReason", "reqBody", "respBody"}) {
                        String value = entry.optString(field); if (value.isEmpty()) continue;
                        String label = "reqHeaders".equals(field) ? "请求头" : "reqBody".equals(field) ? "请求体" : "respBody".equals(field) ? "返回体"
                            : "discardReason".equals(field) ? "未采用原因" : "结果说明";
                        out.append(label).append("：\n").append(value).append("\n");
                    }
                } else {
                    if (!entry.optString("detail").isEmpty()) out.append("详情：\n").append(entry.optString("detail")).append("\n");
                    if (!entry.optString("extra").isEmpty()) out.append("补充：\n").append(entry.optString("extra")).append("\n");
                }
                // 保留完整脱敏字段作机器可读附件，但正文先给人读，不把 TXT 当纯 JSON dump。
                out.append("原始字段（已脱敏）：\n").append(safe.json).append("\n\n");
            }
            return out.toString();
        }

        void load() throws Exception {
            long initialEpoch = generation;
            boolean migratedNow = false;
            boolean cleanedLegacy = false;
            File files = context.getFilesDir(); if (files == null) throw new IOException("directory_unavailable");
            target = new File(new File(files, "app-log"), "journal.json");
            File temp = new File(target.getParentFile(), "journal.json.new");
            checkDirectory(target.getParentFile(), false); checkFile(target); checkFile(temp);
            if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                String text = readFile(target, MAX_BYTES); validateJson(text, MAX_BYTES, false);
                JSONObject stored = new JSONObject(text);
                if (!SCHEMA.equals(stored.optString("schema")) || stored.optJSONArray("entries") == null) throw new IOException("invalid_journal");
                if (!clearAccepted && initialEpoch == generation) {
                    JSONArray entries = stored.optJSONArray("entries");
                    if (entries.length() > MAX_ENTRIES) throw new IOException("invalid_journal");
                    for (int i = 0; i < entries.length(); i++) {
                        JSONObject input = entries.optJSONObject(i); if (input == null) throw new IOException("invalid_journal");
                        // 落盘形态已过白名单/脱敏/压缩，启动再 normalize 一遍是纯重复劳动：
                        // 4MiB/6000 条时这一圈含 token 正则 + UTF-8 计数，是热启动卡顿的主因。
                        // 只对「没有 revision 的旧记录」走完整清洗（它们可能还没脱敏），其余直接建 Row。
                        Row row = input.has("revision")
                            ? new Row(input)
                            : normalize(input, "native".equals(input.optString("producer")) ? "native" : "web",
                                input.optString("sessionId", "legacy"), input.optLong("generation", 0), false);
                        if (row.revision <= 0) { upsert(row); cleanedLegacy = true; } else index(row);
                    }
                    revision = Math.max(revision, Math.min(MAX_SAFE_INTEGER, Math.max(0, stored.optLong("revision"))));
                    prunedRevision = Math.min(revision, Math.max(0, stored.optLong("prunedRevision")));
                    migrated = stored.optBoolean("migrated", true);
                    prunedAge = stored.optLong("prunedAge"); prunedEntries = stored.optLong("prunedEntries"); prunedBytes = stored.optLong("prunedBytes");
                    synchronized (queueLock) { droppedQueue += Math.max(0, stored.optLong("droppedQueue")); }
                }
            } else if (Files.exists(temp.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                // 没有主文件的残件不当成空库覆写；显式 clear 才能解除损坏闸门。
                throw new IOException("journal_incomplete");
            } else if (!clearAccepted && initialEpoch == generation) { migrate(); migratedNow = true; }
            if (!migrated) migrated = true;
            // prune 只在真的淘汰了记录时才需要重写；正常启动一个字没变就绝不能重写整本 4MiB。
            // 旧实现无条件 dirty=true → persist()，等于每次热启动都重新序列化+Deflate+fsync 一遍，
            // 这是「划卡重开后卡几秒」的主因（app-journal 独占一核 100% 烧 1.8s+）。
            long beforeRows = rows.size(), beforeBytes = bytes;
            prune();
            boolean prunedNow = rows.size() != beforeRows || bytes != beforeBytes;
            // 旧记录清洗（revision<=0 走 upsert）也算变更：它们可能还没脱敏，必须落盘。
            boolean rewritten = prunedNow || migratedNow || cleanedLegacy;
            if (!clearAccepted && initialEpoch == generation) {
                if (rewritten) persist(); else dirty = false;
                try { LocalStorageJobs.redactLegacyDiag(context); }
                catch (Exception failure) {
                    event(application(context, "journal"), "lifecycle", "旧日志脱敏未完成", "failed", "warn",
                        "历史日志镜像未能重写，原件保留，下次启动会重试；已导出的文件不自动修改。");
                }
            }
        }

        void migrate() throws Exception {
            File legacy = new File(new File(context.getFilesDir(), "diagnostics"), "requests.json");
            String text = null;
            if (Files.exists(legacy.toPath(), LinkOption.NOFOLLOW_LINKS)) text = readFile(legacy, 2 * 1024 * 1024);
            else text = PanelStore.get(context, "zeeho.diag.v1");
            if (text != null) {
                validateJson(text, 2 * 1024 * 1024, true); JSONArray input = new JSONArray(text);
                if (input.length() > 4096) throw new IOException("too_many_entries");
                for (int i = 0; i < input.length(); i++) {
                    JSONObject row = input.optJSONObject(i); if (row == null) continue;
                    if (row.optString("id", "").isEmpty()) row.put("id", "legacy-web-" + hash(bodyText(row, MAX_ROW_BYTES)));
                    try { upsert(normalize(row, "web", row.optString("sessionId", "legacy"), row.optLong("generation", 0), true)); }
                    catch (IOException invalid) { /* 单条旧记录坏了不妨碍其余安全记录迁移。 */ }
                }
            }
            File notify = new File(new File(context.getFilesDir(), "notify"), "notify_log.json");
            if (Files.exists(notify.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                String old = readFile(notify, 2 * 1024 * 1024); validateJson(old, 2 * 1024 * 1024, true);
                JSONArray input = new JSONArray(old);
                for (int i = 0; i < Math.min(300, input.length()); i++) {
                    JSONObject row = input.optJSONObject(i); if (row == null || Boolean.TRUE.equals(row.opt("journalMirrored"))) continue;
                    long at = row.optLong("at", 0); if (at <= 0 || at >= startedAt) continue;
                    // 只迁移启动前的旧通知；本进程 Notify 已直接镜像，不能再次导入制造两条。
                    JSONObject safe = new JSONObject().put("id", "legacy-notify-" + hash(bodyText(row, MAX_ROW_BYTES)))
                        .put("at", at).put("responseAt", at).put("kind", "event").put("category", "notification")
                        .put("title", clean(row.optString("title"), 512)).put("phase", "legacy")
                        .put("level", row.optBoolean("ok") ? "ok" : "warn").put("source", "legacy-notify")
                        .put("detail", clean(row.optString("kind") + ": " + row.optString("text") + " " + row.optString("reason"), 4096));
                    upsert(normalize(safe, "native", "legacy", 0, false));
                }
            }
            migrated = true;
        }

        void persist() throws Exception {
            ensureAvailable(); checkDirectory(target.getParentFile(), true); checkFile(target);
            File temp = new File(target.getParentFile(), "journal.json.new"); checkFile(temp);
            JSONObject header = metadata(this, generation).put("schema", SCHEMA).put("migrated", migrated)
                .put("prunedAge", prunedAge).put("prunedEntries", prunedEntries).put("prunedBytes", prunedBytes).put("prunedRevision", prunedRevision);
            synchronized (queueLock) { header.put("droppedQueue", droppedQueue); }
            String prefix = header.toString(); StringBuilder text = new StringBuilder((int) Math.min(MAX_BYTES, bytes + 4096));
            text.append(prefix, 0, prefix.length() - 1).append(",\"entries\":["); boolean comma = false;
            for (Row row : chronological) { if (comma) text.append(','); text.append(row.json); comma = true; }
            text.append("]}"); byte[] output = text.toString().getBytes(StandardCharsets.UTF_8);
            if (output.length > MAX_BYTES) throw new IOException("journal_too_large");
            boolean started = false;
            try {
                try (FileOutputStream out = new FileOutputStream(temp)) { started = true; out.write(output); out.getFD().sync(); }
                Os.rename(temp.getPath(), target.getPath()); dirty = false; nativeFlushAt = 0;
            } catch (Exception failure) {
                writeFailures++;
                if (started) try { Files.deleteIfExists(temp.toPath()); } catch (Exception ignored) { }
                throw new IOException("journal_write_failed");
            }
        }
    }

    private static String hash(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        for (byte value : digest) out.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return out.toString();
    }

    private static void checkDirectory(File directory, boolean create) throws IOException {
        if (directory == null || Files.isSymbolicLink(directory.toPath())
            || (directory.getParentFile() != null && Files.isSymbolicLink(directory.getParentFile().toPath()))) throw new IOException("unsafe_path");
        if (!directory.exists() && !create) return;
        if (!directory.isDirectory() && !(create && directory.mkdirs())) throw new IOException("directory_unavailable");
    }

    private static void checkFile(File file) throws IOException {
        if (Files.isSymbolicLink(file.toPath()) || (file.exists() && !file.isFile())) throw new IOException("unsafe_path");
    }

    private static String readFile(File file, int cap) throws Exception {
        checkDirectory(file.getParentFile(), false); checkFile(file);
        try (InputStream in = Files.newInputStream(file.toPath())) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; int n;
            while ((n = in.read(buffer)) != -1) { if (out.size() + n > cap) throw new IOException("too_large"); out.write(buffer, 0, n); }
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(out.toByteArray())).toString();
        }
    }

    /** 固定适配器名单，不能接受页面路径；组件各自负责自己的锁/队列屏障，业务记录与下载文件不在名单。 */
    private static void clearLegacy(Context context) throws Exception {
        List<String> errors = new ArrayList<>();
        try { LocalStorageJobs.clearLegacyDiag(context); } catch (Exception failure) { errors.add("legacy_diag_clear_failed"); }
        try { NotifyLog.clearStored(context); } catch (Exception failure) { errors.add("notify_clear_failed"); }
        try { CaptureLog.clearAppLogDiagnostics(context); } catch (Exception failure) { errors.add("capture_clear_failed"); }
        try { InductiveDiagnostics.clearAppLogDiagnostics(context); } catch (Exception failure) { errors.add("inductive_clear_failed"); }
        if (!errors.isEmpty()) throw new IOException(errors.get(0));
    }
}
