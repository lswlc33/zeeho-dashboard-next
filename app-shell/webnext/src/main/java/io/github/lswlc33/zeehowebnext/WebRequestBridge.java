package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.webkit.JavascriptInterface;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * 官方 API 与公开素材共用的原生请求桥，不受 WebView 的 CORS 限制。
 *
 * HTTP(S) 素材不按域名设限，但只接受无请求体 GET。只有 HTTPS 默认端口的
 * tapi/h5.zeehoev.com 才能收到白名单鉴权/签名头，并使用原有 GET/POST/PUT/DELETE。
 * 这只约束桥透传的头，不能阻止页面把敏感数据自行放入 URL；仍依赖可信页面。
 * 默认原样返回 3xx；followRedirects:true 仅用于无体 GET，有限逐跳处理且跨源剥凭据。
 *
 * @JavascriptInterface 跑在 WebView 的 JavaBridge 线程，同步入口只处理内存数据与短锁，
 * 不做网络 IO、不等待网络线程结果。挂载由 MainActivity 负责，本类可独立构造与测试。
 */
final class WebRequestBridge {

    /** 这是凭据目的地，不是公开素材的域名白名单。 */
    private static final String ALLOWED_HOST_TAPI = "tapi.zeehoev.com";
    private static final String ALLOWED_HOST_H5 = "h5.zeehoev.com";

    /** 单条请求体解码后的上限。 */
    private static final int MAX_BODY_BYTES = 8 * 1024 * 1024;
    /** URL 长度上限（契约 1.1）。 */
    private static final int MAX_URL_CHARS = 4096;
    /** 请求头条数上限（契约 1.1）。 */
    private static final int MAX_HEADER_ENTRIES = 32;
    /** 与 vehicle-style 的 LIMIT_3D 对齐；超过仍返回字节前缀并置 truncated:true。 */
    private static final int MAX_RESPONSE_BYTES = 20 * 1024 * 1024;
    /** 只读请求最多跟随五次跳转，写请求不重放。 */
    private static final int MAX_REDIRECTS = 5;
    /** 完成结果在入队/轮询时清理过期项（契约 1.2）。 */
    private static final long RESULT_TTL_MS = 120_000L;
    /** 完成队列条数上限，满时丢最旧（契约 1.2）。 */
    private static final int MAX_RESULTS = 64;
    /**
     * 按序列化 JSON 的 UTF-16 字节数保守计费，兼容 JSON 对 Base64 斜杠的转义。
     * 预算容得下一份 20MiB 的最坏转义结果；网络缓冲、编码和轮询仍另占瞬时内存。
     */
    private static final long MAX_QUEUED_RESULT_BYTES = 128L * 1024 * 1024;

    /**
     * 网络 IO 专用四线程池；只限制执行并发，不限制累计完成结果。
     * 字段用 Executor，离线测试可注入捕获式或同步 executor；daemon 不拦进程退出。
     */
    private final Executor pool;

    /** 完成队列：head 最旧，条数/字节预算超限时丢最旧；JSON 已预序列化。 */
    private final ArrayDeque<Result> done = new ArrayDeque<>();
    private long doneBytes;
    /** 在途请求计数：入队但还没落定的数量，与 done 一起用于过载拒绝。 */
    private int inFlight;
    private final Object lock = new Object();

    /** 构造传 Context（或 Activity 均可）。目前不落盘、不读偏好，只拒绝 null 防上游静默传错。 */
    WebRequestBridge(Context context) {
        this(context, null);
    }

    /**
     * 次构造器只给离线单测用：传捕获式 Executor，让「受理 → 落定 → 轮询」在测试线程里
     * 确定性发生，不必真等线程池调度；生产一律走单参构造（override 传 null 走默认池）。
     */
    WebRequestBridge(Context context, Executor executorOverride) {
        if (context == null) throw new IllegalArgumentException("context required");
        pool = executorOverride != null ? executorOverride
            : Executors.newFixedThreadPool(4, WebRequestBridge::workerThread);
    }

    private static Thread workerThread(Runnable r) {
        Thread thread = new Thread(r, "web-request-txn");
        thread.setDaemon(true);
        return thread;
    }

    // ---------------- 1.1 发起 ----------------

    /**
     * 解析 JSON → 协议/方法/上限校验 → 入队，同步返回 "true" / "false"。
     * 参数非法或过载时也写入 err:"rejected"，不做网络 IO。
     */
    @JavascriptInterface
    public String beginRequest(String json) {
        String id = "";
        try {
            JSONObject req = new JSONObject(json == null ? "" : json);
            id = req.optString("id", "");
            String urlText = req.optString("url", "");
            if (id.isEmpty()) return reject(id, "missing_id");
            if (urlText.isEmpty() || urlText.length() > MAX_URL_CHARS) return reject(id, "bad_url");
            URL url;
            try {
                url = new URL(urlText);
            } catch (Exception malformed) {
                return reject(id, "bad_url");
            }
            String scheme = url.getProtocol() == null ? "" : url.getProtocol().toLowerCase(Locale.ROOT);
            if (!"https".equals(scheme) && !"http".equals(scheme)) return reject(id, "scheme_not_allowed");
            if (!httpUrlAllowed(url)) return reject(id, "bad_url");
            // 域名只决定能否透传凭据和写请求；公开素材不做 host 白名单。
            final boolean credentialSource = credentialSource(url);
            String method = req.optString("method", "GET").trim().toUpperCase(Locale.ROOT);
            if (!methodAllowed(method)) return reject(id, "method_not_allowed");
            if (!credentialSource && !"GET".equals(method)) return reject(id, "method_not_allowed");
            JSONObject headersIn = req.optJSONObject("headers");
            if (headersIn != null && headersIn.length() > MAX_HEADER_ENTRIES) {
                return reject(id, "too_many_headers");
            }
            Map<String, String> headers = new LinkedHashMap<>();
            if (headersIn != null) {
                Iterator<String> keys = headersIn.keys();
                while (keys.hasNext()) {
                    String name = keys.next();
                    if (name == null) continue;
                    String value = headersIn.optString(name, "");
                    String lower = name.toLowerCase(Locale.ROOT);
                    // 其余头静默丢弃（契约 1.3）：不在 message 里逐条点名，避免向不可信网页回显探测结果。
                    // 名字或值带 CR/LF 的一律丢：防把任意头拼进请求（header 注入）。
                    if (name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0
                        || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) continue;
                    if (!headerAllowed(lower) || value.isEmpty()) continue;
                    // 只在完整 HTTPS 凭据源匹配时透传，HTTP/异端口也按公开素材处理。
                    if (!credentialSource && CREDENTIAL_HEADERS.contains(lower)) continue;
                    headers.put(lower, value);
                }
            }
            String bodyB64 = req.optString("bodyB64", "");
            byte[] body = null;
            // JSON null 与缺省同样按无请求体处理；字面量 "null" 字符串（JS 侧序列化失误）也一并挡掉。
            if (!bodyB64.isEmpty() && !"null".equals(bodyB64)) {
                // 外域 GET 不能带体：HttpURLConnection 的 doOutput 可能把 GET 改成 POST。
                if (!credentialSource) return reject(id, "body_not_allowed");
                if (bodyB64.length() > ((MAX_BODY_BYTES + 2) / 3) * 4) {
                    return reject(id, "body_too_large");
                }
                try {
                    body = Base64.getDecoder().decode(bodyB64);
                } catch (IllegalArgumentException badBase64) {
                    return reject(id, "bad_body_base64");
                }
                if (body.length > MAX_BODY_BYTES) return reject(id, "body_too_large");
            }
            int timeoutMs = req.optInt("timeoutMs", 12_000);
            if (timeoutMs <= 0) timeoutMs = 12_000;
            if (timeoutMs > 60_000) timeoutMs = 60_000;
            final String requestId = id;
            final String requestUrl = urlText;
            final String requestMethod = method;
            final Map<String, String> requestHeaders = headers;
            final byte[] requestBody = body;
            final int requestTimeout = timeoutMs;
            final boolean followRedirects = req.optBoolean("followRedirects", false)
                && "GET".equals(method) && body == null;
            synchronized (lock) {
                pruneLocked();
                // 过载拒绝（契约 1.1）：在途 + 已完成达到容量 2 倍不再受理。
                if (inFlight + done.size() >= MAX_RESULTS * 2) return reject(requestId, "overloaded");
                inFlight++;
            }
            try {
                pool.execute(() -> perform(requestId, requestUrl, requestMethod,
                    requestHeaders, requestBody, requestTimeout, followRedirects));
            } catch (Exception poolGone) {
                synchronized (lock) { inFlight--; }
                return reject(requestId, "io");
            }
            return "true";
        } catch (Exception badPayload) {
            // 解析本身失败（伪 JSON/非对象）：同样给一条确定性 rejected，不能让 JS 超时兜底。
            return reject(id, "bad_json");
        }
    }

    /** 受理即拒绝：写一条 err:"rejected" 结果并返回 "false"——两件事都必须做（契约 1.1）。 */
    private String reject(String id, String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id == null ? "" : id);
            o.put("http", 0);
            o.put("bodyB64", JSONObject.NULL);
            o.put("at", System.currentTimeMillis());
            o.put("truncated", false);
            o.put("err", "rejected");
            o.put("message", message);
        } catch (Exception ignored) { }
        synchronized (lock) {
            pushLocked(new Result(o.toString()));
        }
        return "false";
    }

    private static boolean methodAllowed(String upper) {
        return "GET".equals(upper) || "POST".equals(upper) || "PUT".equals(upper) || "DELETE".equals(upper);
    }

    /** HTTP(S) 任意 host 可用；URL 内嵌用户名/密码不作为公开素材入口。 */
    private static boolean httpUrlAllowed(URL url) {
        String scheme = url.getProtocol();
        int port = url.getPort();
        if ((!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
            || url.getHost() == null || url.getHost().isEmpty() || url.getUserInfo() != null
            || port < -1 || port == 0 || port > 65535
            || url.toExternalForm().length() > MAX_URL_CHARS) return false;
        try {
            url.toURI(); // 排除控制字符、反斜杠等解析歧义；正常转义路径不受影响。
            return true;
        } catch (Exception malformed) {
            return false;
        }
    }

    /** 凭据源须是完整 HTTPS 默认端口，不能只比 host。 */
    private static boolean credentialSource(URL url) {
        if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getUserInfo() != null
            || (url.getPort() != -1 && url.getPort() != 443)) return false;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        if (!ALLOWED_HOST_TAPI.equals(host) && !ALLOWED_HOST_H5.equals(host)) return false;
        // 拒绝 :-1、空端口等解析歧义，只认标准 authority；资源 GET 仍不受 host 限制。
        String authority = url.getAuthority();
        return host.equalsIgnoreCase(authority) || (host + ":443").equalsIgnoreCase(authority);
    }

    private static int effectivePort(URL url) {
        return url.getPort() != -1 ? url.getPort()
            : ("https".equalsIgnoreCase(url.getProtocol()) ? 443 : 80);
    }

    private static boolean sameOrigin(URL left, URL right) {
        return left.getProtocol().equalsIgnoreCase(right.getProtocol())
            && left.getHost().equalsIgnoreCase(right.getHost())
            && effectivePort(left) == effectivePort(right);
    }

    private static boolean redirectStatus(int http) {
        return http == 301 || http == 302 || http == 303 || http == 307 || http == 308;
    }

    /** 只返回可重发的绝对 HTTP(S) Location，兼容镜像相对跳转，不回传任意 scheme。 */
    private static String redirectLocation(URL url, String raw) {
        if (raw == null || raw.length() > MAX_URL_CHARS) return "";
        String location = raw.trim();
        if (location.isEmpty() || raw.indexOf('\r') >= 0 || raw.indexOf('\n') >= 0) return "";
        try {
            URL next = new URL(url, location);
            return httpUrlAllowed(next) ? next.toExternalForm() : "";
        } catch (Exception malformed) {
            return "";
        }
    }

    /** 仅约束桥透传的鉴权/签名头；跨源跳转后也不恢复这些头。 */
    private static final java.util.Set<String> CREDENTIAL_HEADERS = new java.util.HashSet<>(
        java.util.Arrays.asList("authorization", "cfmoto-x-sign", "cfmoto-x-sign-type",
            "cfmoto-x-param", "cfmoto-sign", "cfmoto-sign-type"));

    /**
     * 头白名单（契约 1.3）：只透传签名/鉴权/内容协商这几个名字；键统一小写比较。
     *
     * 名字必须与页面真正发的头逐字一致：页面的签名头是 `cfmoto-x-sign` /
     * `cfmoto-x-sign-type`（见 public/js/sign.js 的 buildHeaders、以及 ApiClient 里同一组常量）。
     * 2026-11-01 这里的两个 case 漏了 `x`，写成 `cfmoto-sign` / `cfmoto-sign-type`——
     * 于是 `cfmoto-x-param` 能过（名字对得上），**签名却整条被丢**，网关按"没带签名"回
     * `{"code":"30124","message":"permit error"}`。表现就是"部分请求坏了"：凡是走
     * native 代发通道的请求全挂，直接 fetch 的那条路照常好。
     */
    private static boolean headerAllowed(String lower) {
        switch (lower) {
            case "cfmoto-x-param":
            case "cfmoto-x-sign":
            case "cfmoto-x-sign-type":
            // 兼容旧名字：WebRequestBridge 上线时若已有 JS 发这两个（改名前的产物被缓存），
            // 一并放行，避免又造出"壳与页面版本错配就整条不签名"的坑。
            case "cfmoto-sign":
            case "cfmoto-sign-type":
            case "authorization":
            case "content-type":
            case "accept":
                return true;
            default:
                return false;
        }
    }

    // ---------------- 1.2 拉取 ----------------

    /**
     * 取走全部已落定结果：JSON 数组字符串，没有结果时 "[]"。
     * 幂等消费——取走即删，同 id 不重复出现；单次最多 MAX_RESULTS 条。
     */
    @JavascriptInterface
    public String pollRequests() {
        StringBuilder out = new StringBuilder("[");
        try {
            ArrayDeque<Result> ready;
            synchronized (lock) {
                pruneLocked();
                ready = new ArrayDeque<>(done);
                done.clear();
                doneBytes = 0;
            }
            // 大 Base64 的拼接放在锁外，不挡网络线程落定或下一条请求入队。
            boolean first = true;
            for (Result result : ready) {
                if (first) first = false; else out.append(',');
                out.append(result.json);
            }
        } catch (Exception ignored) {
            return "[]";
        }
        return out.append(']').toString();
    }

    /** 条数与字节预算共享一把锁，超限沿用丢最旧策略。 */
    private void pushLocked(Result result) {
        pruneLocked();
        if (result.bytes > MAX_QUEUED_RESULT_BYTES) return;
        while (done.size() >= MAX_RESULTS || doneBytes > MAX_QUEUED_RESULT_BYTES - result.bytes) {
            removeFirstLocked();
        }
        done.addLast(result);
        doneBytes += result.bytes;
    }

    private void removeFirstLocked() {
        Result result = done.pollFirst();
        if (result != null) doneBytes -= result.bytes;
    }

    /** 队列按入队时刻有序，过期清理也要释放字节账。 */
    private void pruneLocked() {
        long cutoff = System.currentTimeMillis() - RESULT_TTL_MS;
        while (!done.isEmpty() && done.peekFirst().at < cutoff) removeFirstLocked();
    }

    // ---------------- 线程池侧：真正的网络 IO ----------------

    /**
     * 在线程池线程里跑。任何异常都归一成一条结果（契约 1.2：传输失败 = http:0 + err），
     * 绝不让异常逃出 Runnable——逃出去只会打一行日志，JS 侧照样干等到自己的超时。
     */
    private void perform(String id, String urlText, String method,
                         Map<String, String> headers, byte[] body, int timeoutMs, boolean followRedirects) {
        HttpURLConnection c = null;
        try {
            URL url = new URL(urlText);
            int redirects = 0;
            long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
            while (true) {
                int hopTimeout = timeoutMs;
                if (followRedirects) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) throw new java.net.SocketTimeoutException("redirect timeout");
                    hopTimeout = (int) Math.max(1L, remaining / 1_000_000L);
                }
                c = (HttpURLConnection) url.openConnection();
                c.setConnectTimeout(Math.min(hopTimeout, 15_000));
                c.setReadTimeout(hopTimeout);
                c.setRequestMethod(method);
                // 手动逐跳处理；默认 API 不跟跳，不能重放写请求或让敏感头跨源。
                c.setInstanceFollowRedirects(false);
                for (Map.Entry<String, String> h : headers.entrySet()) {
                    c.setRequestProperty(h.getKey(), h.getValue());
                }
                if (body != null) {
                    c.setDoOutput(true);
                    try (OutputStream os = c.getOutputStream()) {
                        os.write(body);
                    }
                }
                int http = c.getResponseCode();
                String location = redirectStatus(http) ? redirectLocation(url, c.getHeaderField("Location")) : "";
                if (followRedirects && !location.isEmpty() && redirects < MAX_REDIRECTS) {
                    URL next = new URL(location);
                    // 离开同源或可信凭据源就永久剥掉；跳回极核也不能重新带上旧凭据。
                    if (!sameOrigin(url, next) || !credentialSource(next)) {
                        headers.entrySet().removeIf(h -> CREDENTIAL_HEADERS.contains(h.getKey()));
                    }
                    c.disconnect();
                    c = null;
                    url = next;
                    redirects++;
                    continue;
                }
                InputStream in = http >= 400 ? c.getErrorStream() : c.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                boolean truncated = false;
                if (in != null) {
                    try (InputStream is = in) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) > 0) {
                            if (bos.size() + n > MAX_RESPONSE_BYTES) {
                                bos.write(buf, 0, MAX_RESPONSE_BYTES - bos.size());
                                truncated = true;
                                break;
                            }
                            bos.write(buf, 0, n);
                        }
                    }
                }
                // 全程按原始字节编码，GLB/图片不经过 UTF-8 解码。
                complete(id, http, truncated, Base64.getEncoder().encodeToString(bos.toByteArray()), "", "",
                    location, redirects == 0 ? "" : url.toExternalForm());
                break;
            }
        } catch (java.net.SocketTimeoutException timeout) {
            complete(id, 0, false, "", "timeout", safeMessage(timeout), "", "");
        } catch (Exception io) {
            complete(id, 0, false, "", "io", safeMessage(io), "", "");
        } finally {
            if (c != null) c.disconnect();
            synchronized (lock) { inFlight--; }
        }
    }

    /**
     * 错误 message 不回显完整异常文本（可能带内部 URL/路径），只保留安全字符子集；
     * 超长截 200，够 JS 弹提示用。
     */
    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        if (message == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < message.length() && sb.length() < 200; i++) {
            char ch = message.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
                || ch == ' ' || ch == '_' || ch == '.' || ch == '-') sb.append(ch);
        }
        return sb.toString().trim();
    }

    /** 结果落定（成功或传输失败都走这里）：err 非空时 http 必为 0、bodyB64 必为 null（契约 1.2）。 */
    private void complete(String id, int http, boolean truncated, String bodyB64, String err, String message,
                          String location, String finalUrl) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id == null ? "" : id);
            o.put("http", err.isEmpty() ? http : 0);
            o.put("bodyB64", err.isEmpty() ? bodyB64 : JSONObject.NULL);
            o.put("at", System.currentTimeMillis());
            o.put("truncated", truncated);
            if (!location.isEmpty()) o.put("location", location);
            if (!finalUrl.isEmpty()) o.put("finalUrl", finalUrl);
            if (!err.isEmpty()) {
                o.put("err", err);
                o.put("message", message == null ? "" : message);
            }
        } catch (Exception ignored) { }
        Result result = new Result(o.toString());
        synchronized (lock) {
            // at 按真实入队顺序写，避免并行序列化把 TTL 队列排乱。
            result.at = System.currentTimeMillis();
            pushLocked(result);
        }
    }

    /** 预序列化 JSON 与保守字节计费；不在入队锁内做大字符串序列化。 */
    private static final class Result {
        long at;
        final String json;
        final long bytes;
        Result(String json) {
            this.json = json;
            this.bytes = 2L * json.length();
            this.at = System.currentTimeMillis();
        }
    }
}
