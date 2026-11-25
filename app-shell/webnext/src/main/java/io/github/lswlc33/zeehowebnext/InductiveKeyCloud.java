package io.github.lswlc33.zeehowebnext;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpRetryException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * 感应钥匙的原生云端白名单。Manager 在串行 IO 线程调用，网页不能传路径或读取响应物料。
 *
 * allowed 由 Manager 捕获操作票据、前台和车辆身份；修改接口调用前还必须完成本轮车主核验。
 * 不走 ApiClient.call/AppLog.Request：home 的 encryptInfo 含密钥，通用日志目前不能安全记录它。
 */
final class InductiveKeyCloud implements AutoCloseable {
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String NONCE_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    // 传输层只接收枚举，不存在可供调用者拼任意路径、URL、方法的入口。
    private enum Endpoint {
        HOME("home", "GET", "/v1.0/app/cfmotoserverapp/vehicleHomePageV2/", true),
        SETTINGS("settings", "GET", "/v1.0/app/cfmotoserverapp/vehicleSet/vehicleSetInfo/", true),
        SETTING("setting", "POST", "/v1.0/app/cfmotoserverapp/app/inductiveUnlock/airLock/setting", false),
        SAVE("save", "POST", "/v1.0/app/cfmotoserverapp/app/inductiveUnlock/airLock/save", false);

        final String label, method, path;
        final boolean vinSuffix;
        Endpoint(String label, String method, String path, boolean vinSuffix) {
            this.label = label; this.method = method; this.path = path; this.vinSuffix = vinSuffix;
        }
    }

    /** data 仅供原生 Manager/Codec 解析；不要序列化到网页、日志或错误文案。 */
    static final class Result {
        final int http;
        final String code;
        final boolean ok, auth;
        final Object data;
        final String reason;
        private String endpoint = "request";

        // 只输出本地阶段、固定原因和受限数字，不传播响应正文或认证材料。
        String diagnostic() {
            String why = ok ? "invalid_data" : auth ? "auth_rejected" : safeReason(reason);
            if (why == null || !why.matches("[a-z_]{1,40}")) why = "failure";
            String numeric = code != null && code.matches("-?[0-9]{1,10}") ? code.replace("-", "m") : "";
            return "cloud_" + endpoint + "_" + why + "_http_" + (http >= 100 && http <= 599 ? http : 0)
                + (numeric.isEmpty() ? "" : "_code_" + numeric);
        }

        private static String safeReason(String value) {
            if (value == null || !value.matches("[a-z_]{1,40}")) return "failure";
            return value;
        }

        private Result(int http, String code, boolean ok, boolean auth, Object data, String reason) {
            this.http = http; this.code = code; this.ok = ok; this.auth = auth;
            this.data = data; this.reason = reason;
        }
    }

    private static final class Exchange {
        final long startedNs = System.nanoTime();
        int http;
        long bytes;
        boolean attempted, truncated;
    }

    private static final class Failure extends Exception {
        final String reason;
        Failure(String reason) { super(reason); this.reason = reason; }
    }

    private final NativeStore.Session session;
    private final InductiveKeyJournal log;
    private final BooleanSupplier allowed;
    private volatile HttpURLConnection connection;
    private volatile boolean cancelled, closed;

    InductiveKeyCloud(NativeStore.Session session, InductiveKeyJournal log, BooleanSupplier allowed) {
        this.session = session; this.log = log; this.allowed = allowed;
    }

    Result home() { return request(Endpoint.HOME, null); }

    Result settings() { return request(Endpoint.SETTINGS, null); }

    Result setEnabled(boolean on) { return post(Endpoint.SETTING, "", on ? 1 : 0, ""); }

    /** ID 是 Manager 自己的稳定 ID；不裁剪、不改大小写，不接受 UI 提供的替代 ID。 */
    Result register(int generation, String uniqueIdentify) {
        if (generation != 2 && generation != 3) return reject(Endpoint.SAVE, "invalid_generation");
        if (!validIdentify(uniqueIdentify)) return reject(Endpoint.SAVE, "invalid_unique_identify");
        return post(Endpoint.SAVE, generation == 2 ? "2.0" : "3.0", 1, uniqueIdentify);
    }

    /** 主线程只置取消标志并断开当前连接；不等 IO、身份锁、日志或线程退出。取消后不复用本实例。 */
    void cancel() {
        cancelled = true;
        disconnect(connection);
    }

    @Override public void close() {
        closed = true;
        cancel();
    }

    private Result post(Endpoint endpoint, String type, int openStatus, String identify) {
        if (!validSession()) return reject(endpoint, "invalid_session");
        try {
            String body = new JSONObject().put("inductiveUnlockType", type)
                .put("openStatus", openStatus).put("uniqueIdentify", identify)
                .put("vinNo", session.vin).toString();
            if (body == null) return reject(endpoint, "request_build_failure");
            return request(endpoint, body);
        } catch (Exception ignored) {
            return reject(endpoint, "request_build_failure");
        }
    }

    private Result request(Endpoint endpoint, String body) {
        Exchange exchange = new Exchange();
        HttpURLConnection current = null;
        Result observed;
        try {
            requireAllowed(false);
            if (!validSession()) throw new Failure("invalid_session");
            long timestamp = System.currentTimeMillis();
            String nonce = nonce(timestamp);
            String param = "appId=" + ApiClient.APP_ID + "&nonce=" + nonce + "&timestamp=" + timestamp;
            // q 为空，签名与实际发送共用这一份原字符串；不能重序列化后再签名。
            String digest = ApiClient.sha1Hex((body == null ? "" : body) + param + ApiClient.APP_SECRET);
            if (!lowerHex(digest, 40)) throw new Failure("signing_failure");
            String sign = ApiClient.md5Hex(digest);
            if (!lowerHex(sign, 32)) throw new Failure("signing_failure");
            byte[] outgoing = body == null ? null : body.getBytes(StandardCharsets.UTF_8);
            URL url = new URL(ApiClient.BASE + endpoint.path + (endpoint.vinSuffix ? session.vin : ""));
            current = (HttpURLConnection) url.openConnection();
            current.setConnectTimeout(CONNECT_TIMEOUT_MS);
            current.setReadTimeout(READ_TIMEOUT_MS);
            current.setRequestMethod(endpoint.method);
            current.setInstanceFollowRedirects(false);
            current.setUseCaches(false);
            current.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
            current.setRequestProperty("Accept", "application/json");
            current.setRequestProperty("Accept-Language", "zh-CN");
            current.setRequestProperty("interfaceversion", "2");
            current.setRequestProperty("cfmoto-x-param", param);
            current.setRequestProperty("cfmoto-x-sign", sign);
            current.setRequestProperty("cfmoto-x-sign-type", "0");
            current.setRequestProperty("Authorization", "Bearer " + session.vehicleToken);
            // 不复用可能已失效的池化连接；POST 采用不可回放的固定长度流，禁止缓冲后自动重发。
            current.setRequestProperty("Connection", "close");
            if (outgoing != null) {
                current.setDoOutput(true);
                current.setFixedLengthStreamingMode(outgoing.length);
            }
            connection = current;
            requireAllowed(false);
            requestEvent(endpoint);
            // 日志也可能耗时；必须在真正触发网络之前再次核对，不把前一次核验当发送许可。
            requireAllowed(false);
            exchange.attempted = true;
            if (outgoing != null) {
                try (OutputStream out = current.getOutputStream()) {
                    requireAllowed(true);
                    out.write(outgoing);
                }
            }
            requireAllowed(exchange.attempted);
            exchange.http = current.getResponseCode();
            byte[] response = readLimited(current, exchange);
            observed = parse(response, exchange.http);
        } catch (Failure failure) {
            observed = failure(exchange.http, "", failure.reason);
        } catch (SocketTimeoutException ignored) {
            observed = failure(exchange.http, "", "timeout");
        } catch (HttpRetryException retry) {
            // 流式 POST 遇到鉴权/重定向时只报告 HTTP，不按异常要求再发一次。
            exchange.http = retry.responseCode();
            observed = failure(exchange.http, "", "http_failure");
        } catch (IOException ignored) {
            observed = failure(exchange.http, "", "transport_failure");
        } catch (Exception ignored) {
            observed = failure(exchange.http, "", "request_failure");
        } finally {
            if (connection == current) connection = null;
            disconnect(current);
        }
        // 即使云端执行成功，旧票据/旧车主/已离开前台的结果也不能被采纳或触发登录态变化。
        String blocked = blockedReason(exchange.attempted);
        boolean adopted = blocked.isEmpty();
        Result result = adopted ? observed : new Result(observed.http, observed.code, false, false, null, blocked);
        responseEvent(endpoint, result, exchange, adopted);
        // Journal 可能落盘；记录期间离开前台/切车/取消也必须丢弃，不能靠日志前的许可交回密钥。
        if (adopted) {
            String afterLogging = blockedReason(exchange.attempted);
            if (!afterLogging.isEmpty()) {
                result = new Result(observed.http, observed.code, false, false, null, afterLogging);
                responseEvent(endpoint, result, exchange, false);
            }
        }
        result.endpoint = endpoint.label;
        return result;
    }

    private byte[] readLimited(HttpURLConnection current, Exchange exchange) throws IOException, Failure {
        InputStream stream = exchange.http >= 400 ? current.getErrorStream() : current.getInputStream();
        if (stream == null) return new byte[0];
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            byte[] buffer = new byte[8192];
            while (true) {
                if (closed || cancelled || Thread.currentThread().isInterrupted()) {
                    throw new Failure(closed ? "closed" : "cancelled");
                }
                int remaining = MAX_RESPONSE_BYTES - out.size();
                // 达到上限后只探测一字节以区别刚好 256 KiB 与截断，绝不把溢出内容存进缓冲。
                int count = in.read(buffer, 0, Math.min(buffer.length, remaining + 1));
                if (count < 0) return out.toByteArray();
                if (count == 0) continue;
                exchange.bytes += count;
                if (count > remaining) {
                    exchange.truncated = true;
                    disconnect(current);
                    throw new Failure("response_too_large");
                }
                out.write(buffer, 0, count);
            }
        }
    }

    private static Result parse(byte[] response, int http) throws Failure {
        if (response.length == 0) return failure(http, "", successHttp(http) ? "empty_response" : "http_failure");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(response)).toString();
        } catch (CharacterCodingException ignored) {
            throw new Failure("invalid_utf8");
        }
        JSONObject json;
        try {
            // Android JSONObject 是宽松解析器；先校验标准语法、重复键、Unicode、层数和尾随内容。
            new JsonSyntax(text).check();
            json = new JSONObject(text);
        } catch (Exception ignored) {
            return failure(http, "", successHttp(http) ? "invalid_json" : "http_failure");
        }
        Object rawCode = json.opt("code");
        String code = safeCode(rawCode);
        boolean ok = successHttp(http) && "10000".equals(code);
        // 只看失败响应的 code/message，绝不能扫 data 或 raw 中的普通内容。
        boolean auth = http == 401 || (!ok && (authText(rawCode) || authText(json.opt("message"))));
        Object data = json.opt("data");
        if (!ok || data == JSONObject.NULL || (data instanceof String && ((String) data).isEmpty())) data = null;
        return new Result(http, code, ok, auth, data,
            !successHttp(http) ? "http_failure" : ok ? "ok" : "business_failure");
    }

    private Result reject(Endpoint endpoint, String reason) {
        String blocked = blockedReason(false);
        Result result = failure(0, "", blocked.isEmpty() ? reason : blocked);
        result.endpoint = endpoint.label;
        responseEvent(endpoint, result, new Exchange(), false);
        return result;
    }

    private void requireAllowed(boolean late) throws Failure {
        String reason = blockedReason(late);
        if (!reason.isEmpty()) throw new Failure(reason);
    }

    private String blockedReason(boolean late) {
        if (closed) return "closed";
        if (cancelled || Thread.currentThread().isInterrupted()) return "cancelled";
        boolean accepted = false;
        try { accepted = allowed != null && allowed.getAsBoolean(); }
        catch (RuntimeException ignored) { }
        // 闭包执行中也可能发生取消，不能让它刚读到的 true 复活旧操作。
        if (closed) return "closed";
        if (cancelled || Thread.currentThread().isInterrupted()) return "cancelled";
        return accepted ? "" : late ? "stale_result" : "not_allowed";
    }

    private boolean validSession() {
        if (session == null || session.vehicleAccountId == null || session.vehicleAccountId.isEmpty()
                || session.vehicleToken == null || session.vehicleToken.isEmpty()
                || session.vehicleToken.length() > 16384 || session.vin == null
                || session.vin.isEmpty() || session.vin.length() > 64) return false;
        // VIN 必须是单一安全路径段，原样放进 URL/body；拒绝斜杠、查询串、百分号等路径注入。
        for (int i = 0; i < session.vin.length(); i++) {
            char c = session.vin.charAt(i);
            if (!asciiAlnum(c) && c != '-' && c != '_') return false;
        }
        for (int i = 0; i < session.vehicleToken.length(); i++) {
            char c = session.vehicleToken.charAt(i);
            if (c < 32 || c == 127) return false;
        }
        return true;
    }

    private static boolean validIdentify(String value) { return lowerHex(value, 16); }

    private static boolean lowerHex(String value, int length) {
        if (value == null || value.length() != length) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!(c >= '0' && c <= '9') && !(c >= 'a' && c <= 'f')) return false;
        }
        return true;
    }

    private static boolean asciiAlnum(char c) {
        return c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z';
    }

    private static String nonce(long timestamp) {
        StringBuilder out = new StringBuilder(32).append(timestamp);
        for (int i = 0; i < 16; i++) out.append(NONCE_CHARS.charAt(RANDOM.nextInt(NONCE_CHARS.length())));
        return out.toString();
    }

    /** 服务端 code 也不可信；只返回有界数字业务码和已知鉴权码，不让它夹带密钥/长文进入日志。 */
    private static String safeCode(Object value) {
        if (!(value instanceof String) && !(value instanceof Number)) return "";
        String code = String.valueOf(value);
        int start = code.startsWith("-") ? 1 : 0;
        if (code.length() > start && code.length() - start <= 10) {
            boolean digits = true;
            for (int i = start; i < code.length(); i++) {
                if (code.charAt(i) < '0' || code.charAt(i) > '9') { digits = false; break; }
            }
            if (digits) return code;
        }
        if ("invalid_token".equalsIgnoreCase(code)) return "invalid_token";
        if ("invalidtoken".equalsIgnoreCase(code)) return "invalidtoken";
        return "";
    }

    private static boolean authText(Object value) {
        if (!(value instanceof String)) return false;
        String text = ((String) value).toLowerCase(Locale.ROOT);
        return text.contains("invalid_token") || text.contains("invalidtoken")
            || text.contains("\u767b\u5f55\u5df2\u8fc7\u671f") || text.contains("\u767b\u5f55\u5931\u6548")
            || text.contains("\u8bf7\u91cd\u65b0\u767b\u5f55") || text.contains("\u672a\u767b\u5f55")
            || text.contains("token\u8fc7\u671f") || text.contains("token\u5931\u6548");
    }

    private static boolean successHttp(int http) { return http >= 200 && http < 300; }

    private static Result failure(int http, String code, String reason) {
        return new Result(http, code, false, http == 401, null, reason);
    }

    private static void disconnect(HttpURLConnection current) {
        if (current != null) try { current.disconnect(); } catch (RuntimeException ignored) { }
    }

    private void requestEvent(Endpoint endpoint) {
        if (log == null) return;
        try { log.event("cloud_request", new JSONObject().put("endpoint", endpoint.label)); }
        catch (Throwable ignored) { }
    }

    private void responseEvent(Endpoint endpoint, Result result, Exchange exchange, boolean adopted) {
        if (log == null) return;
        try {
            log.event("cloud_response", new JSONObject().put("endpoint", endpoint.label)
                .put("http", result.http).put("code", result.code).put("ok", result.ok).put("auth", result.auth)
                .put("durationMs", Math.max(0L, (System.nanoTime() - exchange.startedNs) / 1000000L))
                .put("bytes", exchange.bytes).put("truncated", exchange.truncated).put("adopted", adopted)
                .put("cancelled", cancelled || closed || "cancelled".equals(result.reason)).put("reason", result.reason));
        } catch (Throwable ignored) { }
    }

    /** 只做标准 JSON 语法校验，最终数据结构仍由 Android JSONObject 只读解析。 */
    private static final class JsonSyntax {
        private static final int MAX_DEPTH = 32;
        private final String text;
        private int at;

        JsonSyntax(String text) { this.text = text; }

        void check() throws Failure {
            whitespace();
            object(0);
            whitespace();
            if (at != text.length()) throw invalid();
        }

        private void value(int depth) throws Failure {
            if (depth > MAX_DEPTH) throw invalid();
            whitespace();
            switch (peek()) {
                case '{': object(depth); break;
                case '[': array(depth); break;
                case '"': string(); break;
                case 't': literal("true"); break;
                case 'f': literal("false"); break;
                case 'n': literal("null"); break;
                default: number(); break;
            }
        }

        private void object(int depth) throws Failure {
            if (depth > MAX_DEPTH) throw invalid();
            expect('{');
            whitespace();
            Set<String> keys = new HashSet<>();
            if (take('}')) return;
            while (true) {
                whitespace();
                if (!keys.add(string())) throw invalid();
                whitespace();
                expect(':');
                value(depth + 1);
                whitespace();
                if (take('}')) return;
                expect(',');
            }
        }

        private void array(int depth) throws Failure {
            if (depth > MAX_DEPTH) throw invalid();
            expect('[');
            whitespace();
            if (take(']')) return;
            while (true) {
                value(depth + 1);
                whitespace();
                if (take(']')) return;
                expect(',');
            }
        }

        private String string() throws Failure {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (at < text.length()) {
                char c = text.charAt(at++);
                if (c == '"') {
                    String result = out.toString();
                    for (int i = 0; i < result.length(); i++) {
                        char part = result.charAt(i);
                        if (Character.isHighSurrogate(part)) {
                            if (++i >= result.length() || !Character.isLowSurrogate(result.charAt(i))) throw invalid();
                        } else if (Character.isLowSurrogate(part)) throw invalid();
                    }
                    return result;
                }
                if (c < 32) throw invalid();
                if (c != '\\') { out.append(c); continue; }
                if (at >= text.length()) throw invalid();
                char escape = text.charAt(at++);
                switch (escape) {
                    case '"': case '\\': case '/': out.append(escape); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u':
                        if (text.length() - at < 4) throw invalid();
                        int decoded = 0;
                        for (int i = 0; i < 4; i++) {
                            char hex = text.charAt(at++);
                            int digit = hex >= '0' && hex <= '9' ? hex - '0'
                                : hex >= 'a' && hex <= 'f' ? hex - 'a' + 10
                                : hex >= 'A' && hex <= 'F' ? hex - 'A' + 10 : -1;
                            if (digit < 0) throw invalid();
                            decoded = decoded * 16 + digit;
                        }
                        out.append((char) decoded);
                        break;
                    default: throw invalid();
                }
            }
            throw invalid();
        }

        private void number() throws Failure {
            take('-');
            if (!take('0')) {
                if (peek() < '1' || peek() > '9') throw invalid();
                digits();
            }
            if (take('.')) {
                if (!digit(peek())) throw invalid();
                digits();
            }
            if (take('e') || take('E')) {
                if (!take('+')) take('-');
                if (!digit(peek())) throw invalid();
                digits();
            }
        }

        private void digits() { while (digit(peek())) at++; }
        private static boolean digit(char c) { return c >= '0' && c <= '9'; }

        private void literal(String literal) throws Failure {
            if (!text.startsWith(literal, at)) throw invalid();
            at += literal.length();
        }

        private char peek() { return at < text.length() ? text.charAt(at) : (char) 0; }
        private boolean take(char c) { if (peek() != c) return false; at++; return true; }
        private void expect(char c) throws Failure { if (!take(c)) throw invalid(); }
        private static Failure invalid() { return new Failure("invalid_json"); }

        private void whitespace() {
            while (at < text.length() && (text.charAt(at) == ' ' || text.charAt(at) == '\n'
                || text.charAt(at) == '\r' || text.charAt(at) == '\t')) at++;
        }
    }
}
