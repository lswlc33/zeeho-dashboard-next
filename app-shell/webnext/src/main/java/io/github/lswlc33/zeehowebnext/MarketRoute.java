package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.SystemClock;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** 纯 TCP 后台优选；只接管市场读取、无请求体的会话验证及预检，不改系统 DNS。 */
final class MarketRoute implements AutoCloseable {
    static final String HOST = "wallmarket-eo.wintsa123.top";
    private static final long TTL_MS = 30 * 60_000L, RETRY_MS = 60_000L;
    private static final int TIMEOUT_MS = 2500, MAX_IPS = 4;
    private static final Set<String> REQUEST_HEADERS = new HashSet<>(Arrays.asList(
        "accept", "origin", "x-market-token", "range", "if-none-match", "if-modified-since", "cache-control"));
    private static final String[] RESOLVERS = {
        "https://dns.alidns.com/resolve?name=" + HOST,
        "https://cloudflare-dns.com/dns-query?name=" + HOST
    };
    private final Context context;
    private final ConnectivityManager connectivity;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> thread(r, "market-route"));
    private final ExecutorService probes = Executors.newFixedThreadPool(3, r -> thread(r, "market-probe"));
    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { networkChanged(network); }
        @Override public void onLost(Network network) {
            synchronized (MarketRoute.this) {
                if (network.equals(currentNetwork)) networkChanged(null);
            }
        }
    };
    private SharedPreferences prefs;
    private volatile Selection selected;
    private Network currentNetwork;
    private long generation, lastAttempt;
    private String preference = "auto";
    private List<Score> scores = Collections.emptyList();
    private long measuredAt;
    private boolean started, registered, refreshing, closed;

    MarketRoute(Context context) {
        this.context = context.getApplicationContext();
        connectivity = this.context.getSystemService(ConnectivityManager.class);
    }

    private static Thread thread(Runnable r, String name) {
        Thread thread = new Thread(r, name); thread.setDaemon(true); return thread;
    }

    synchronized void start() {
        if (started || closed || connectivity == null) return;
        started = true;
        worker.execute(() -> {
            synchronized (MarketRoute.this) {
                if (closed) return;
                try {
                    prefs = context.getSharedPreferences("market_routes_" + HOST, Context.MODE_PRIVATE);
                    try { preference = prefs.getString("preference", "auto"); }
                    catch (ClassCastException invalidCache) { preference = "auto"; }
                    if (!"auto".equals(preference) && !"system".equals(preference) && publicAddress(preference) == null) preference = "auto";
                    try { connectivity.registerDefaultNetworkCallback(callback); registered = true; }
                    catch (RuntimeException unavailable) { Log.w("MarketRoute", "network monitor unavailable"); }
                    networkChanged(connectivity.getActiveNetwork());
                } catch (RuntimeException unavailable) { Log.w("MarketRoute", "route setup unavailable; keeping system resolution"); }
            }
        });
    }

    private synchronized void networkChanged(Network network) {
        if (closed || generation != 0 && java.util.Objects.equals(currentNetwork, network)) return;
        currentNetwork = network; selected = null; generation++; refreshing = false; lastAttempt = 0;
        scores = Collections.emptyList(); measuredAt = 0;
        event("网络变更", "changed", "info", "network=" + (network == null ? "offline" : network.getNetworkHandle()) + " preference=" + preference);
        if (network != null) {
            try {
                String ip = "auto".equals(preference) ? prefs.getString("last_ip", "") : preference;
                if (publicAddress(ip) != null)
                    selected = new Selection(network, generation, ip, SystemClock.elapsedRealtime() + TTL_MS);
            } catch (ClassCastException invalidCache) { prefs.edit().remove("last_ip").apply(); }
        }
        queueRefresh();
    }

    private synchronized boolean current(long version) { return !closed && generation == version; }

    private synchronized void queueRefresh() {
        queueRefresh(false);
    }

    private synchronized void queueRefresh(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (closed || currentNetwork == null || refreshing || !force && lastAttempt != 0 && now - lastAttempt < RETRY_MS) return;
        refreshing = true; lastAttempt = now;
        AppLog.Scope scope = AppLog.application(context, "wallpaper-market");
        event(scope, "测速开始", "start", "info", "manual=" + force + " preference=" + preference);
        Network network = currentNetwork; long version = generation;
        worker.execute(() -> {
            try { if (current(version)) refresh(network, version, scope); }
            catch (Exception unavailable) { event(scope, "测速异常", "failed", "warn", unavailable.getClass().getSimpleName()); }
            finally { synchronized (MarketRoute.this) { if (generation == version) refreshing = false; } }
        });
    }

    synchronized String info() {
        try {
            JSONArray candidates = new JSONArray();
            for (Score score : scores) candidates.put(new JSONObject().put("ip", score.ip)
                .put("latencyMs", score.nanos < 0 ? -1 : Math.max(1, score.nanos / 1_000_000)));
            return new JSONObject().put("ready", prefs != null && !closed).put("online", currentNetwork != null)
                .put("busy", refreshing).put("preference", preference).put("selectedIp", selected == null ? "" : selected.ip)
                .put("measuredAt", measuredAt).put("candidates", candidates).toString();
        } catch (Exception ignored) { return "{}"; }
    }

    synchronized boolean measure() {
        if (prefs == null || closed || currentNetwork == null) return false;
        queueRefresh(true);
        return true;
    }

    synchronized boolean select(String choice) {
        if (prefs == null || closed || choice == null) return false;
        Score chosen = null, best = null;
        for (Score score : scores) if (score.nanos >= 0) {
            if (choice.equals(score.ip)) chosen = score;
            if (best == null || score.nanos < best.nanos) best = score;
        }
        if (!"auto".equals(choice) && !"system".equals(choice) && chosen == null) return false;
        preference = choice;
        Score next = "auto".equals(choice) ? best : chosen;
        selected = next == null || currentNetwork == null ? null
            : new Selection(currentNetwork, generation, next.ip, SystemClock.elapsedRealtime() + TTL_MS);
        worker.execute(() -> { synchronized (MarketRoute.this) { prefs.edit().putString("preference", preference).apply(); } });
        event("线路切换", "accepted", "info", "preference=" + preference + " selected=" + (selected == null ? "system" : selected.ip));
        return true;
    }

    private void event(String title, String phase, String level, String detail) {
        event(AppLog.application(context, "wallpaper-market"), title, phase, level, detail);
    }

    private void event(AppLog.Scope scope, String title, String phase, String level, String detail) {
        AppLog.event(scope, "network", "壁纸市场" + title, phase, level, detail);
    }

    synchronized void webFailure(String urlText, String phase, int code) {
        try {
            URL url = new URL(urlText);
            if (HOST.equalsIgnoreCase(url.getHost())) event("WebView 请求失败", phase, "warn",
                "path=" + url.getPath() + " code=" + code + " preference=" + preference
                    + " selected=" + (selected == null ? "system" : selected.ip));
        } catch (Exception ignored) { }
    }

    private void refresh(Network network, long version, AppLog.Scope scope) throws Exception {
        List<Callable<List<String>>> lookups = new ArrayList<>();
        lookups.add(() -> lookup(scope, "system", () -> {
            List<String> addresses = new ArrayList<>();
            for (InetAddress address : network.getAllByName(HOST)) addresses.add(address.getHostAddress());
            return addresses;
        }));
        for (String resolver : RESOLVERS) for (String type : Arrays.asList("A", "AAAA"))
            lookups.add(() -> lookup(scope, new URL(resolver).getHost() + " " + type, () -> resolve(network, resolver + "&type=" + type)));
        Set<String> ips = new LinkedHashSet<>();
        synchronized (this) { if (publicAddress(preference) != null) ips.add(preference); }
        Selection previous = selected;
        if (previous != null && previous.version == version) ips.add(previous.ip);
        for (Future<List<String>> result : probes.invokeAll(lookups, 4, TimeUnit.SECONDS)) {
            try {
                int added = 0;
                for (String ip : result.get()) {
                    InetAddress address = publicAddress(ip);
                    if (address != null && ips.add(address.getHostAddress()) && ++added == MAX_IPS) break;
                }
            } catch (Exception unavailable) { /* 任一解析失败不影响其他候选。 */ }
        }
        if (!current(version)) return;
        List<Callable<Score>> checks = new ArrayList<>();
        List<String> ipv4 = new ArrayList<>(), ipv6 = new ArrayList<>();
        for (String ip : ips) (ip.contains(":") ? ipv6 : ipv4).add(ip);
        // 两种地址交替入池，避免系统 DNS 或缓存的 IPv4 挤掉全部 IPv6 候选。
        for (int i = 0; checks.size() < MAX_IPS && (i < ipv4.size() || i < ipv6.size()); i++) {
            if (i < ipv6.size()) { String ip = ipv6.get(i); checks.add(() -> measuredProbe(scope, network, ip)); }
            if (checks.size() < MAX_IPS && i < ipv4.size()) { String ip = ipv4.get(i); checks.add(() -> measuredProbe(scope, network, ip)); }
        }
        Score best = null;
        List<Score> measured = new ArrayList<>();
        for (Future<Score> result : probes.invokeAll(checks, 12, TimeUnit.SECONDS)) {
            try {
                Score score = result.get();
                if (score != null) {
                    measured.add(score);
                    if (score.nanos >= 0 && (best == null || score.nanos < best.nanos)) best = score;
                }
            } catch (Exception unavailable) { /* TCP 连接失败的地址不参与优选。 */ }
        }
        synchronized (this) {
            if (!current(version)) return;
            scores = measured; measuredAt = System.currentTimeMillis();
            if (!"auto".equals(preference)) {
                best = null;
                for (Score score : scores) if (score.ip.equals(preference) && score.nanos >= 0) best = score;
                selected = null;
            }
            if (best == null) {
                event(scope, "测速结束", "end", "warn", "candidates=" + scores.size() + " route=" + (selected == null ? "system" : "selected"));
                return;
            }
            selected = new Selection(network, version, best.ip, SystemClock.elapsedRealtime() + TTL_MS);
            prefs.edit().putString("last_ip", best.ip).apply();
            event(scope, "测速结束", "end", "ok", "latencyMs=" + best.nanos / 1_000_000 + " mode=" + ("auto".equals(preference) ? "auto" : "manual"));
        }
    }

    private List<String> lookup(AppLog.Scope scope, String source, Callable<List<String>> query) throws Exception {
        long start = SystemClock.elapsedRealtime();
        try {
            List<String> result = query.call();
            event(scope, "DNS 解析", "end", "info", "resolver=" + ("system".equals(source) ? "system" : "doh") + " durationMs=" + (SystemClock.elapsedRealtime() - start) + " answerCount=" + result.size());
            return result;
        } catch (Exception failure) {
            event(scope, "DNS 解析失败", "failed", "warn", "resolver=" + ("system".equals(source) ? "system" : "doh") + " error=dns_failure");
            throw failure;
        }
    }

    private Score measuredProbe(AppLog.Scope scope, Network network, String ip) {
        try {
            Score score = probe(network, ip);
            event(scope, "TCP 测速", "end", "info", "latencyMs=" + score.nanos / 1_000_000);
            return score;
        } catch (Exception failure) {
            event(scope, "TCP 测速失败", "failed", "warn", "error=tcp_failure");
            return new Score(ip, -1);
        }
    }

    private List<String> resolve(Network network, String resolver) throws Exception {
        AppLog.NetworkRequest observation = NetworkHttp.start("market_doh", "GET");
        observation.executing();
        HttpsURLConnection connection = null;
        try {
            connection = (HttpsURLConnection) network.openConnection(new URL(resolver), Proxy.NO_PROXY);
            configure(connection, TIMEOUT_MS);
            connection.setRequestProperty("Accept", "application/dns-json");
            observation.sent();
            int status = connection.getResponseCode();
            observation.headers(status);
            if (status != 200) throw new IOException("resolver status");
            JSONObject response = new JSONObject(read(connection.getInputStream(), 16384));
            if (response.optInt("Status", -1) != 0) throw new IOException("resolver answer");
            JSONArray answers = response.optJSONArray("Answer"); List<String> ips = new ArrayList<>();
            if (answers != null) for (int i = 0; i < answers.length() && ips.size() < MAX_IPS; i++) {
                JSONObject answer = answers.optJSONObject(i);
                if (answer != null && answer.optInt("type") == (resolver.endsWith("type=AAAA") ? 28 : 1)) ips.add(answer.optString("data"));
            }
            return ips;
        } catch (Exception failure) {
            networkFailure(observation, failure); throw failure;
        } finally {
            observation.complete("", false, true);
            if (connection != null) connection.disconnect();
        }
    }

    private Score probe(Network network, String ip) throws Exception {
        InetAddress address = publicAddress(ip);
        if (address == null) return null;
        long elapsed = 0;
        for (int sample = 0; sample < 2; sample++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            // 只建立 TCP 连接，不发送 TLS、HTTP 或业务数据，测速不会调用 Worker。
            try (Socket socket = network.getSocketFactory().createSocket()) {
                long start = System.nanoTime();
                socket.connect(new InetSocketAddress(address, 443), TIMEOUT_MS);
                elapsed += System.nanoTime() - start;
            }
        }
        return new Score(ip, elapsed / 2);
    }

    static boolean allowed(String method, URL url) {
        if (!"https".equals(url.getProtocol()) || !HOST.equalsIgnoreCase(url.getHost())
                || url.getUserInfo() != null || url.getPort() != -1 && url.getPort() != 443 || url.getRef() != null) return false;
        try {
            String query = url.toURI().getQuery();
            if (query != null && java.util.regex.Pattern.compile("(^|&)download(?:=|&|$)").matcher(query).find()) return false;
        } catch (Exception malformed) { return false; }
        // WebResourceRequest 不提供请求体；会话接口只读取 Authorization，其他写操作不接管。
        if ("/session".equals(url.getPath()))
            return ("POST".equals(method) || "OPTIONS".equals(method)) && url.getQuery() == null;
        if (!"GET".equals(method) && !"OPTIONS".equals(method)) return false;
        return url.getPath().matches("/(?:audio|config|me/favorites|wallpapers(?:/[a-f0-9]{64}(?:/(?:favorite|comments|[a-z-]+\\.(?:jpg|png|webp)))?)?)/?");
    }

    WebResourceResponse intercept(WebResourceRequest request) {
        if (request == null || request.isForMainFrame()) return null;
        HttpsURLConnection connection = null;
        Selection route = selected;
        AppLog.NetworkRequest observation = null;
        try {
            URL url = new URL(request.getUrl().toString());
            if (!allowed(request.getMethod(), url)) return null;
            synchronized (this) { if ("system".equals(preference)) return null; }
            if (route == null) { queueRefresh(); return null; }
            if (route.expires <= SystemClock.elapsedRealtime()) queueRefresh();
            if (route.ip.isEmpty() || !current(route.version)) return null;
            observation = NetworkHttp.start("market_route", request.getMethod());
            observation.executing();
            connection = open(route.network, url, route.ip, TIMEOUT_MS);
            connection.setReadTimeout(15000);
            connection.setRequestMethod(request.getMethod());
            boolean session = "POST".equals(request.getMethod()) && "/session".equals(url.getPath());
            boolean preflight = "OPTIONS".equals(request.getMethod());
            for (Map.Entry<String, String> header : request.getRequestHeaders().entrySet()) {
                String name = header.getKey().toLowerCase(Locale.ROOT), value = header.getValue();
                if (value != null && value.indexOf('\r') < 0 && value.indexOf('\n') < 0
                        && (REQUEST_HEADERS.contains(name) || session && "authorization".equals(name)
                            || preflight && ("access-control-request-method".equals(name) || "access-control-request-headers".equals(name))))
                    connection.setRequestProperty(name, value);
            }
            observation.sent();
            int status = connection.getResponseCode();
            observation.headers(status);
            if (status >= 300 && status < 400) return null;
            if (status >= 500) failed(route);
            if (!current(route.version)) { observation.cancelled(); return null; }
            Map<String, String> headers = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> header : connection.getHeaderFields().entrySet())
                if (header.getKey() != null && header.getValue() != null) headers.put(header.getKey(), String.join(", ", header.getValue()));
            InputStream body = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (body == null) body = new java.io.ByteArrayInputStream(new byte[0]);
            final HttpsURLConnection owner = connection;
            final AppLog.NetworkRequest requestLog = observation;
            InputStream stream = new FilterInputStream(body) {
                private boolean closed;
                @Override public int read() throws IOException {
                    try { int n = in.read(); if (n < 0) requestLog.complete("", false, true); return n; }
                    catch (IOException error) { streamFailed(error); throw error; }
                }
                @Override public int read(byte[] b, int off, int len) throws IOException {
                    try { int n = in.read(b, off, len); if (n < 0) requestLog.complete("", false, true); return n; }
                    catch (IOException error) { streamFailed(error); throw error; }
                }
                private void streamFailed(IOException error) {
                    networkFailure(requestLog, error);
                    failed(route);
                }
                @Override public void close() throws IOException {
                    if (closed) return;
                    closed = true;
                    try { super.close(); requestLog.complete("", false, true); }
                    catch (IOException error) { streamFailed(error); throw error; }
                    finally { owner.disconnect(); }
                }
            };
            String type = connection.getContentType();
            String mime = type == null ? "application/octet-stream" : type.split(";", 2)[0].trim();
            String reason = connection.getResponseMessage();
            WebResourceResponse response = new WebResourceResponse(mime, mime.equals("application/json") ? "UTF-8" : null,
                status, reason == null || reason.isEmpty() ? "Response" : reason, headers, stream);
            connection = null;
            return response;
        } catch (Exception unavailable) {
            if (observation != null) networkFailure(observation, unavailable);
            if (route != null) failed(route); return null;
        } finally {
            // 流交给 WebView 后由 close/EOF 结束；提前回退的路径在此收口。
            if (connection != null) {
                if (observation != null) observation.complete("", false, true);
                connection.disconnect();
            }
        }
    }

    private static void networkFailure(AppLog.NetworkRequest observation, Exception failure) {
        if (Thread.currentThread().isInterrupted()) observation.cancelled();
        else if (failure instanceof java.net.SocketTimeoutException) observation.timeout();
        else observation.failed("transport_error");
    }

    private synchronized void failed(Selection route) {
        if (selected != route || !current(route.version)) return;
        selected = null;
        event("线路失效", "fallback", "warn", "ip=" + route.ip + " fallback=system");
        worker.execute(() -> {
            if (current(route.version) && route.ip.equals(prefs.getString("last_ip", "")))
                prefs.edit().remove("last_ip").apply();
        });
        queueRefresh();
    }

    private static void configure(HttpsURLConnection connection, int timeout) {
        connection.setConnectTimeout(timeout); connection.setReadTimeout(timeout);
        connection.setInstanceFollowRedirects(false); connection.setUseCaches(false);
    }

    private static HttpsURLConnection open(Network network, URL original, String ip, int timeout) throws Exception {
        URL target = ip.isEmpty() ? original : new URL("https", ip, 443, original.getFile());
        HttpsURLConnection connection = (HttpsURLConnection) network.openConnection(target, Proxy.NO_PROXY);
        configure(connection, timeout);
        if (!ip.isEmpty()) {
            connection.setRequestProperty("Host", HOST);
            connection.setSSLSocketFactory(TlsHolder.FACTORY);
            connection.setHostnameVerifier(TlsHolder.VERIFIER);
        }
        return connection;
    }

    static InetAddress publicAddress(String ip) {
        if (ip == null || ip.isEmpty() || ip.contains("%") || !ip.matches("[0-9.]+|[0-9a-fA-F:]+")) return null;
        try {
            if (!ip.contains(":")) {
                String[] parts = ip.split("\\.", -1); if (parts.length != 4) return null;
                for (String part : parts) if (part.isEmpty() || part.length() > 3 || Integer.parseInt(part) > 255) return null;
            }
            InetAddress address = InetAddress.getByName(ip);
            if (address.getAddress().length == 16 && (address.getAddress()[0] & 0xfe) == 0xfc) return null;
            return address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress() ? null : address;
        } catch (Exception malformed) { return null; }
    }

    private static String read(InputStream stream, int limit) throws IOException {
        try (InputStream in = stream; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[2048]; int count;
            while ((count = in.read(buffer)) != -1) {
                if (bytes.size() + count > limit) throw new IOException("response too large");
                bytes.write(buffer, 0, count);
            }
            return bytes.toString(StandardCharsets.UTF_8.name());
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true; selected = null; generation++;
        if (registered) try { connectivity.unregisterNetworkCallback(callback); } catch (RuntimeException ignored) { }
        worker.shutdownNow(); probes.shutdownNow();
    }

    private static final class Selection {
        final Network network; final long version, expires; final String ip;
        Selection(Network network, long version, String ip, long expires) {
            this.network = network; this.version = version; this.ip = ip; this.expires = expires;
        }
    }

    private static final class Score {
        final String ip; final long nanos;
        Score(String ip, long nanos) { this.ip = ip; this.nanos = nanos; }
    }

    private static final class TlsHolder {
        static final SSLSocketFactory FACTORY = new MarketTls();
        static final javax.net.ssl.HostnameVerifier VERIFIER = (ignored, session) ->
            HttpsURLConnection.getDefaultHostnameVerifier().verify(HOST, session);
    }

    /** IP 只决定 TCP 目标；TLS 的 SNI、证书链和主机名验证始终使用市场域名。 */
    static final class MarketTls extends SSLSocketFactory {
        private final SSLSocketFactory delegate = (SSLSocketFactory) SSLSocketFactory.getDefault();
        private Socket secure(Socket raw, int port, boolean close) throws IOException {
            SSLSocket socket = (SSLSocket) delegate.createSocket(raw, HOST, port, close);
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setServerNames(Collections.singletonList(new SNIHostName(HOST)));
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            // 先完成握手，避免 HttpURLConnection 后续按 IP 配置 TLS 时覆盖原域名。
            try { socket.startHandshake(); return socket; }
            catch (IOException failure) { try { socket.close(); } catch (IOException ignored) { } throw failure; }
        }
        @Override public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }
        @Override public Socket createSocket(Socket socket, String host, int port, boolean close) throws IOException { return secure(socket, port, close); }
        @Override public Socket createSocket(String host, int port) throws IOException { return secure(new Socket(host, port), port, true); }
        @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException { return secure(new Socket(host, port, local, localPort), port, true); }
        @Override public Socket createSocket(InetAddress host, int port) throws IOException { return secure(new Socket(host, port), port, true); }
        @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) throws IOException { return secure(new Socket(host, port, local, localPort), port, true); }
    }
}
