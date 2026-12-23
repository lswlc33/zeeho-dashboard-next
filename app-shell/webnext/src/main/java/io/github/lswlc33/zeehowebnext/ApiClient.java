package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * 原生后台用的极核云接口客户端。
 *
 * 网页版的后台任务（通知/小组件/自动任务/快捷方式）不能依赖 WebView 是否活着，所以这里把
 * 需要的少量接口和签名算法搬到了 Java。算法与 public/js/sign.js 完全一致：
 *   app 域：sign = md5(sha1(query + body? + "appId=..&nonce=..&timestamp=.." + SECRET))
 *   h5 域 ：sign = md5(sha1(body + param + H5_SECRET))，nonce 是 UUID
 *
 * 只实现通知/车控/任务用到的接口，不复制网页的整套接口表。密钥与网页版同源，均来自公开页面里的
 * 客户端常量；token 只存在应用私有 SharedPreferences 里。
 */
final class ApiClient {

    static final String APP_ID = "S7qPWPU1";
    static final String APP_SECRET = "c5e0da7f4da28df805694ec3dd1fc6792e9df99d";
    static final String BASE = "https://tapi.zeehoev.com";
    static final String H5 = "https://h5.zeehoev.com";
    static final String H5_APP_ID = "AiTXmBrm";
    static final String H5_SECRET = "70c2c7458ab88ca9504ad0521f170075bc91f2f7";
    static final String H5_SIGNIN_URL = H5 + "/cfmotoservermine/H5/signin";
    /**
     * 连签盲盒（2026-10-22；2026-11-01 更正为 GET）。路径来自**官方 h5 包**反混淆后的明文，
     * 不是第三方逆向文档——它写的是无 /H5/ 段的 /cfmotoservermine/signin/lottery。
     *
     * 官方 2.94.35 签到 chunk 的 api 表原文：
     *   lottery         = (p) => api.get('/cfmotoservermine/H5/signin/lottery',        {params: p})
     *   supplementPrize = (p) => api.get('/cfmotoservermine/H5/signin/supplementPrize',{params: p})
     *   signin          = (body, p) => api.post('/cfmotoservermine/H5/signin', body, {params: p})
     * 即**盲盒两条是 GET + query**，签到才是 POST。原来当 POST 发，路由不认，领取必然失败。
     * 凭据与签到同一套（H5_APP_ID / H5_SECRET），所以和 signin() 一样自己发、不走 call()。
     */
    static final String H5_LOTTERY_URL = H5 + "/cfmotoservermine/H5/signin/lottery";
    static final String H5_SUPPLEMENT_URL = H5 + "/cfmotoservermine/H5/signin/supplementPrize";

    /** 云解锁 AES 密钥（ASCII 32 字节，来自 dex AESEncryptUtil.<clinit>）。 */
    private static final String CAR_AES_KEY = "9dbc2cbf2ec327699301b495010316ec";

    private static final String CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final Pattern CHARGED = Pattern.compile("^(?:(\\d+)\\s*h)?\\s*(\\d+)\\s*min$", Pattern.CASE_INSENSITIVE);

    static final class Result {
        int http;
        String code = "";
        String message = "";
        Object data;
        String raw = "";
        boolean ok;
        boolean auth;
        /** 业务明确说已处理，不等于本次 code=10000 获奖。 */
        boolean already;
        // 请求 VIN 随本次结果走；能力列表不带 VIN 时也不能借全局当前车兜底。
        String requestVin = "";
        // 旁路观察随结果走，旧身份/旧采样被丢弃时仍能保留原请求归属，不参与业务判断。
        AppLog.Request observation;
        Object diagnosticResponse;
        long responseBytes;
        boolean responseTruncated;

        void discard(String reason) {
            if (observation != null) {
                try { observation.discard(reason); } catch (RuntimeException ignored) { }
            }
        }

        boolean hasData() {
            return data instanceof JSONObject || data instanceof JSONArray;
        }
    }

    private final String token;
    private final AppLog.Scope logScope;
    private volatile AppLog.Request lastObservation;

    ApiClient(String token) {
        this(token, null);
    }

    ApiClient(String token, AppLog.Scope scope) {
        this.token = token == null ? "" : token.trim();
        this.logScope = scope;
    }

    AppLog.Request lastObservation() { return lastObservation; }

    void discardLast(String reason) {
        AppLog.Request request = lastObservation;
        if (request != null) {
            try { request.discard(reason); } catch (RuntimeException ignored) { }
        }
    }

    // 只记录捕获的账号，不在响应到达时读取全局账号；日志故障不能阻断真实请求。
    static AppLog.Scope accountScope(Context c, NativeStore.Session session, String source,
                                     String runId, boolean vehicle) {
        try {
            String id = vehicle ? session.vehicleAccountId : session.accountId;
            return AppLog.account(c, id, "", source).withRun(runId);
        } catch (RuntimeException ignored) { return null; }
    }

    static AppLog.Scope applicationScope(Context c, String source, String runId) {
        try { return AppLog.application(c, source).withRun(runId); }
        catch (RuntimeException ignored) { return null; }
    }

    private AppLog.Request startObservation(String api, String method, String url, Object body) {
        AppLog.Request request = null;
        try {
            String alias = "H5 signin info".equals(api) ? "signin_info" : "H5 signin".equals(api) ? "signin_count" : AppLog.legacyAlias(url);
            request = AppLog.startMetadataRequest(logScope, alias, method, url, body);
            request.executing();
        }
        catch (RuntimeException ignored) { }
        lastObservation = request;
        return request;
    }

    private void finishObservation(AppLog.Request request, Result result) {
        result.observation = request;
        if (request == null) return;
        try {
            request.finishApiResponse(result.http, result.code, result.message, result.ok, result.already,
                result.diagnosticResponse, result.responseBytes, result.responseTruncated, token);
        } catch (Exception ignored) { }
    }

    private static void failObservation(AppLog.Request request, Throwable failure) {
        if (request != null) {
            try { request.failed(failure); } catch (RuntimeException ignored) { }
        }
    }

    // ---------------- 业务接口 ----------------

    // 只保留当前已确认身份的原生首页三字段；不采纳网页摘要，也不读感应钥匙 Vault。
    // 单槽、进程内、30秒 TTL；不是网页 vehicle_home/Status，其他 VIN 或代次不复用，不额外落盘。
    private static final long VEHICLE_HOME_CACHE_MS = 30_000;
    private static volatile VehicleHomeSnapshot vehicleHomeCache;

    static final class VehicleHomeSnapshot {
        final NativeStore.Session session;
        final long fetchedAt;
        final String vin, model, bluetoothAddress;
        VehicleHomeSnapshot(NativeStore.Session session, String vin, String model, String bluetoothAddress) {
            this.session = session; this.vin = vin; this.model = model; this.bluetoothAddress = bluetoothAddress;
            fetchedAt = android.os.SystemClock.elapsedRealtime();
        }
    }

    static VehicleHomeSnapshot cachedVehicleHome(NativeStore.Session captured) {
        if (captured == null || NativeStore.receiptState(captured) != 1) return null;
        VehicleHomeSnapshot home = vehicleHomeCache;
        long age = home == null ? -1 : android.os.SystemClock.elapsedRealtime() - home.fetchedAt;
        return home != null && age >= 0 && age < VEHICLE_HOME_CACHE_MS
            && NativeStore.receiptState(captured) == 1 && NativeStore.receiptState(home.session) == 1
            && captured.vin.equals(home.vin) ? home : null;
    }

    static VehicleHomeSnapshot confirmedVehicleHome(NativeStore.Session captured, Result result) {
        if (captured == null || NativeStore.receiptState(captured) != 1 || result == null
                || !result.ok || result.auth || result.responseTruncated || !captured.vin.equals(result.requestVin)
                || !(result.data instanceof JSONObject)) return null;
        JSONObject home = (JSONObject) result.data;
        // 必须有响应 VIN；请求 VIN 不能替缺失或矛盾的响应身份作证。
        if (!captured.vin.equals(home.opt("vinNo"))
                || home.has("vin") && !captured.vin.equals(home.opt("vin"))) return null;
        Object model = home.opt("vehicleType"), mac = home.opt("bluetoothAddress");
        if (!(model instanceof String) || !(mac instanceof String)
                || ((String) model).isEmpty() || ((String) model).length() > 128 || ((String) mac).length() > 32) return null;
        return new VehicleHomeSnapshot(captured, captured.vin, (String) model, (String) mac);
    }

    Result vehicleHome(String vin) {
        NativeStore.Session captured = NativeStore.receiptSnapshot();
        if (captured == null || vin == null || !vin.equals(captured.vin) || !token.equals(captured.vehicleToken)) captured = null;
        Result r = call("GET", "/v1.0/app/cfmotoserverapp/vehicleHomePageV2/" + vin, null, null);
        r.requestVin = vin;
        VehicleHomeSnapshot home = confirmedVehicleHome(captured, r);
        if (home != null) vehicleHomeCache = home;
        return r;
    }

    Result vehicleSetItems(String vin) {
        Map<String, String> q = new TreeMap<>();
        q.put("homepageInvoke", "1");
        q.put("vinNo", vin);
        Result r = call("GET", "/v1.0/app/cfmotoserverapp/vehicleSet/items", q, null);
        r.requestVin = vin;
        return r;
    }

    Result vehicleSettings(String vin) {
        return call("GET", "/v1.0/app/cfmotoserverapp/vehicleSet/vehicleSetInfo/" + vin, null, null);
    }

    Result batteryInfo(String vin) {
        return call("GET", "/v1.0/app/cfmotoserverapp/batteryInfo/" + vin, null, null);
    }

    /** 最近骑行（homeRideInfo）：今日里程 + 上一次骑行里程/时长。4x4 微件用。 */
    Result rideHome(String vin) {
        Map<String, String> q = new TreeMap<>();
        q.put("vinNo", vin);
        return call("GET", "/v1.0/app/cfmotoserverapp/homeRideInfo", q, null);
    }

    /** 月度逐日骑行记录（myRideInfo）：后台用它补齐本月骑行天数。 */
    Result rideMonth(String vin, String month) {
        Map<String, String> q = new TreeMap<>();
        q.put("month", month.replace('-', '.'));
        q.put("vinNo", vin);
        return call("GET", "/v1.0/app/cfmotoserverapp/myRideInfo", q, null);
    }

    /** 积分总数（totalIntegral）。4x4 微件用；失败不影响其它数据。 */
    Result integralTotal(String uid) {
        Map<String, String> q = new TreeMap<>();
        q.put("userId", uid);
        return call("GET", "/v1.0/mine/cfmotoservermine/integral/totalIntegral", q, null);
    }

    /** 账号资料（setting/other/{uid}）：后台补齐粉丝/关注/发帖数。 */
    Result userInfo(String uid) {
        if (uid == null || uid.trim().isEmpty()) return new Result();
        try {
            String encoded = java.net.URLEncoder.encode(uid.trim(), "UTF-8").replace("+", "%20");
            return call("GET", "/v1.0/mine/cfmotoservermine/setting/other/" + encoded, null, null);
        } catch (Exception e) {
            return new Result();
        }
    }

    /** 兼容旧入口；生产调用者自行逐步守卫，并复用同轮首页，不能在这里绕过取消检查。 */
    Result tireMonitor(String vin) {
        if (vin == null || vin.isEmpty()) return new Result();
        Result home = vehicleHome(vin);
        if (!home.ok || home.auth) return home;
        if (obj(home) == null) return new Result();
        Result items = vehicleSetItems(vin);
        if (!items.ok || items.auth) return items;
        return tireMonitor(vin, home, items);
    }

    /** 先确定唯一传感器类型再发送，空数据/失败不试另一种类型。 */
    Result tireMonitor(String vin, Result home, Result items) {
        String sensorType = tireSensorType(home, items, vin);
        if (sensorType == null) return new Result();
        Map<String, String> q = new TreeMap<>();
        q.put("sensorType", sensorType);
        q.put("vinNo", vin);
        Result r = call("GET", "/v1.0/app/cfmotoserverapp/app/vehicle/tire/monitoring", q, null);
        r.requestVin = vin;
        return r;
    }

    /** 能力表优先：首页 false 已与内置能力冲突，只有成功列表才允许严格布尔兜底。 */
    static String tireSensorType(Result home, Result items, String vin) {
        if (vin == null || vin.isEmpty() || !vin.equals(vin.trim())
            || home == null || !home.ok || home.auth || items == null || !items.ok || items.auth
            || !vin.equals(items.requestVin)) return null;
        JSONObject h = obj(home);
        JSONArray list = arr(items);
        // 首页必须明示同 VIN；缺字段不借请求参数补证，能力表再核本次请求的 VIN。
        if (h == null || list == null || !vin.equals(h.opt("vinNo"))
            || !sameTireVin(h, home.requestVin, vin)) return null;
        boolean internal = false, external = false;
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null) return null;
            Object code = item.opt("functionCode");
            if (!(code instanceof String) || ((String) code).trim().isEmpty()
                || !sameTireVin(item, items.requestVin, vin)) return null;
            // isSupport 是能力，不是开关 value；"false"/数字/对象均不能当成支持。
            if (!Boolean.TRUE.equals(item.opt("isSupport"))) continue;
            if ("TIRE_MONITORING_INTERNAL".equals(code)) internal = true;
            else if ("TIRE_MONITORING".equals(code)) external = true;
        }
        if (internal) return "INTERNAL";
        if (external) return "EXTERNAL";
        Object builtIn = h.opt("builtInTirePressure");
        if (!(builtIn instanceof Boolean)) return null;
        return (Boolean) builtIn ? "INTERNAL" : "EXTERNAL";
    }

    private static boolean sameTireVin(JSONObject data, String requestVin, String vin) {
        boolean identified = vin.equals(requestVin);
        if (requestVin != null && !requestVin.isEmpty() && !identified) return false;
        for (String key : new String[] { "vin", "vinNo" }) {
            if (!data.has(key)) continue;
            Object value = data.opt(key);
            if (!(value instanceof String) || !vin.equals(value)) return false;
            identified = true;
        }
        return identified;
    }

    Result msgList(String uid, int pageSize) {
        return msgList(uid, pageSize, 1);
    }

    /** 分页版：逐条通知要多页拉全，不能只取第一页就当"全部未读"。page 从 1 开始。 */
    Result msgList(String uid, int pageSize, int page) {
        Map<String, String> q = new TreeMap<>();
        q.put("messageKind", "3");
        q.put("page", String.valueOf(Math.max(1, page)));
        q.put("pageSize", String.valueOf(Math.max(1, Math.min(20, pageSize))));
        q.put("userId", uid);
        return call("GET", "/v1.0/mine/cfmotoservermine/app/Message/list_v2", q, null);
    }

    Result signinCount() {
        return call("GET", "/v1.0/mine/cfmotoservermine/signin/count", null, null);
    }

    /** H5 签到明细；prizes 含义未确认（2026-10-31 起不再当待领数量），自动任务不再读它。 */
    Result signinInfo(String month) {
        return h5Get(H5 + "/cfmotoservermine/H5/signin/info", month);
    }

    Result signinInfoCompat(String month) {
        return h5Get(H5 + "/cfmotoservermine/signin/info", month);
    }

    private Result h5Get(String url, String month) {
        String q = "month=" + month + "&server_name=SMART";
        String param = "appId=" + H5_APP_ID + "&nonce=" + UUID.randomUUID()
            + "&timestamp=" + System.currentTimeMillis();
        // GET 没有 body；不能沿用 h5Post 的 {} 入签，否则读取也会被 WAF 拒绝。
        String sign = md5Hex(sha1Hex(q + param + H5_SECRET));
        HttpURLConnection c = null;
        AppLog.Request observation = startObservation("H5 signin info", "GET", url + "?" + q, null);
        try {
            c = (HttpURLConnection) new URL(url + "?" + q).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestMethod("GET");
            headers(c, token, param, sign, observation);
            Result r = read(c, observation);
            finishObservation(observation, r);
            return r;
        } catch (Exception e) {
            failObservation(observation, e);
            Result r = new Result();
            r.observation = observation;
            r.message = e.getClass().getSimpleName();
            return r;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    Result integralTasks(String uid) {
        Map<String, String> q = new TreeMap<>();
        q.put("userId", uid);
        return call("GET", "/v1.0/mine/cfmotoservermine/integral/getByUserId", q, null);
    }

    Result postMine(String uid) {
        Map<String, String> q = new TreeMap<>();
        q.put("userId", uid);
        return call("GET", "/v1.0/social/cfmotoserversocial/community/mineArticleInfo", q, null);
    }

    /** 官方广场最新帖：参数已只读核验，不能改走 mine 或临时发布取 ID。 */
    Result postSquare() {
        Map<String, String> q = new TreeMap<>();
        q.put("postModule", "1");
        q.put("slidingType", "0");
        q.put("page", "1");
        q.put("pageSize", "20");
        return call("GET", "/v1.0/social/cfmotoserversocial/community/qbTzInfoNewV2", q, null);
    }

    Result publish(String content) {
        JSONObject body = new JSONObject();
        try {
            JSONObject sub = new JSONObject();
            sub.put("topicList", new JSONArray());
            body.put("postSubInfo", sub);
            body.put("topicid", "");
            body.put("postcontent", content);
        } catch (Exception ignored) {
        }
        return call("POST", "/v1.0/social/cfmotoserversocial/commonArticle", null, body.toString());
    }

    Result like(String postId) {
        JSONObject body = new JSONObject();
        try {
            body.put("postId", postId);
            body.put("kindFlag", "0");
        } catch (Exception ignored) {
        }
        return call("POST", "/v1.0/social/cfmotoserversocial/socialCommu/likeFavoriteInfo", null, body.toString());
    }

    Result share(String postId) {
        return call("PUT", "/v1.0/social/cfmotoserversocial/article/share/" + postId, null, null);
    }

    Result adjustShare() {
        return call("GET", "/v1.0/mine/cfmotoservermine/integral/adjustByShare", null, null);
    }

    Result deletePost(String postId) {
        Map<String, String> q = new TreeMap<>();
        q.put("articleId", postId);
        q.put("postType", "1");
        return call("DELETE", "/v1.0/social/cfmotoserversocial/commonArticle/deleteArticle", q, null);
    }

    /** 寻车鸣笛：App 实际连发两条（dbpoint + vehicleInfo/control）。 */
    Result horn(String vin) {
        Result a = dbpoint(vin, "LOUDLY_SEARCH_CAR", "LOW");
        Result b = call("PUT", "/v1.0/app/cfmotoserverapp/vehicleInfo/control/" + vin, null, null);
        return a.ok ? a : b;
    }

    /** 整车开关：dbpoint ON_AND_OFF + 云解锁 AES secret。 */
    Result lock(String vin, boolean unlock) {
        Result a = dbpoint(vin, "ON_AND_OFF", unlock ? "ON" : "OFF");
        Result b = netUnlock(vin, unlock ? 1 : 0);
        if (!a.ok) return a;
        return b;
    }

    Result openSeat(String vin) {
        JSONObject body = new JSONObject();
        try {
            body.put("commond", "28");
            body.put("commondParam", "1");
            body.put("relatedFunctions", JSONObject.NULL);
            body.put("vcu", vin);
            body.put("version", "v2");
        } catch (Exception ignored) {
        }
        return call("PUT", "/v1.0/app/cfmotoserverapp/vehicleSet/propertyTwo/one", null, body.toString());
    }

    Result dbpoint(String vin, String functionCode, String type) {
        JSONObject param = new JSONObject();
        try {
            param.put("vinNo", vin);
            param.put("functionCode", functionCode);
            if (type != null && !type.isEmpty()) param.put("type", type);
        } catch (Exception ignored) {
        }
        JSONObject body = new JSONObject();
        try {
            body.put("eventId", 11631);
            body.put("param", param.toString());
            body.put("uuid", "");
            body.put("zeehoParamTypeBO", JSONObject.NULL);
        } catch (Exception ignored) {
        }
        return call("POST", "/v1.0/app/cfmotoserverapp/dbpoint/send", null, body.toString());
    }

    /**
     * 云解锁。**body 必须是 secret + vinNo + lockFlag 三件套**。
     *
     * 2026-10-20 实测（真 token 打线上）：只发 `{secret}` → `40004 vinNo不能为空`；
     * 补上 vinNo → `40004 lockFlag不能为空`；三个都带 → `10000 操作成功`。
     * 页面侧（app.js 的 sendSteps）一直是按三件套发的，所以网页版开锁正常；
     * 这里以前只发了 secret，于是"小组件/快捷方式开锁"永远回一句
     * 「操作失败：vinNo不能为空」——用户看到的就是"VIN 缺失"。
     * 官方 App 的抓包里只有 secret，是因为它另带一组客户端标识头、走的是另一条服务端分支，
     * 我们不带那组头（带了会被 WAF 430 拦掉，见 README），就必须自己把两个字段补上。
     */
    Result netUnlock(String vin, int lockFlag) {
        JSONObject body = new JSONObject();
        try {
            body.put("secret", unlockSecret(vin, lockFlag));
            body.put("vinNo", vin);
            body.put("lockFlag", lockFlag);
        } catch (Exception e) {
            Result r = new Result();
            r.message = "云解锁加密失败";
            return r;
        }
        return call("POST", "/v1.0/app/cfmotoserverapp/vehicleSet/network/unlock", null, body.toString());
    }

    /** 签到（h5 域，body 必须入签；与模块 doH5SignIn / tasks.js 同一套配方）。 */
    Result signin() {
        String body = "{}";
        long ts = System.currentTimeMillis();
        String nonce = UUID.randomUUID().toString();
        String param = "appId=" + H5_APP_ID + "&nonce=" + nonce + "&timestamp=" + ts;
        String sign = md5Hex(sha1Hex(body + param + H5_SECRET));
        HttpURLConnection c = null;
        AppLog.Request observation = startObservation("H5 signin", "POST", H5_SIGNIN_URL, body);
        try {
            c = (HttpURLConnection) new URL(H5_SIGNIN_URL).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            headers(c, token, param, sign, observation);
            c.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            if (observation != null) observation.sent();
            try (OutputStream os = c.getOutputStream()) {
                os.write(out);
            }
            Result r = read(c, observation);
            if (!r.ok && !r.auth && !isWafReject(r) && r.http >= 200 && r.http < 300) {
                String m = (r.message + " " + r.raw).toLowerCase();
                if (m.contains("已签") || m.contains("repeatedly") || m.contains("repeatedly_operation")) {
                    r.already = true;
                }
            }
            finishObservation(observation, r);
            return r;
        } catch (Exception e) {
            failObservation(observation, e);
            Result r = new Result();
            r.observation = observation;
            r.message = "签到请求失败：" + e.getMessage();
            return r;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * 抽盲盒。成功时 data 里有 prizesName（回退 prizeName）与 integral（回退 score）。
     * 失败文案含「已领 / 已抽 / 重复」→ r.ok 置 true，调用方不再重试。
     *
     * ⚠️ **30121 不算"已抽"**（2026-10-22 复查修的）：它是 WAF 的 permit error，
     * 语义是"签名/请求头不合规"，见开发笔记「签到不能走 app 域」与 sign.js 的 APP_INFO 注释。
     * 原来把 30121 也塞进 already，签名一不合规就被当成功：不报错、不重试、永远抽不到。
     *
     * ⚠️ **抽奖是 GET + query 参数，不是 POST**（2026-11-01 解混淆官方 2.94.35 签到 chunk 定案）：
     * 官方 api 表原文是 {@code lottery = (p) => api.get('/cfmotoservermine/H5/signin/lottery', {params: p})}，
     * 而签到本身才是 {@code api.post('/cfmotoservermine/H5/signin', body, {params})}。
     * 原来按 POST + body 发，服务端按 GET 注册的路由收不到，领取必然失败。
     */
    Result signinLottery() {
        return h5BoxGet(H5_LOTTERY_URL, "boxType=0&version=v2");
    }

    /** 补领上一次的盲盒奖品（官方就是抽奖失败后的兜底路径）。同样是 GET + query。 */
    Result supplementPrize(String yyyyMMdd) {
        return h5BoxGet(H5_SUPPLEMENT_URL, "supplementDate=" + (yyyyMMdd == null ? "" : yyyyMMdd));
    }

    /**
     * h5 域的盲盒 GET：参数走 query，**query 参与签名**，nonce 用带连字符的 UUID。
     *
     * 签名口径 {@code md5(sha1(query + param + secret))}：GET 无 body，body 段是空串
     * （同 {@link #h5Get}；官方前端 GET 也不拼 body）。不能复用 h5Post，那是 POST + {} 入签。
     */
    private Result h5BoxGet(String url, String query) {
        long ts = System.currentTimeMillis();
        String nonce = UUID.randomUUID().toString();
        String param = "appId=" + H5_APP_ID + "&nonce=" + nonce + "&timestamp=" + ts;
        String q = query == null ? "" : query;
        String sign = md5Hex(sha1Hex(q + param + H5_SECRET));
        String full = url + (q.isEmpty() ? "" : "?" + q);
        HttpURLConnection c = null;
        AppLog.Request observation = startObservation(url.equals(H5_LOTTERY_URL)
            ? "H5 lottery" : "H5 supplement prize", "GET", full, null);
        try {
            c = (HttpURLConnection) new URL(full).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestMethod("GET");
            headers(c, token, param, sign, observation);
            Result r = read(c, observation);
            // WAF 拒签（code 30121 / HTTP 430）**绝不能**被当成幂等成功：
            // 它说明签名或请求头不合规，必须原样上报失败，否则功能会整条静默失效。
            if (!r.ok && !r.auth && !isWafReject(r) && r.http >= 200 && r.http < 300) {
                String m = (r.message == null ? "" : r.message).toLowerCase();
                if (m.contains("已领") || m.contains("已抽") || m.contains("重复")
                    || m.contains("repeatedly")) {
                    r.already = true;
                }
            }
            finishObservation(observation, r);
            return r;
        } catch (Exception e) {
            failObservation(observation, e);
            Result r = new Result();
            r.observation = observation;
            r.message = "盲盒请求失败：" + e.getMessage();
            return r;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * WAF 拒签：code 30121（permit error）或 HTTP 430。
     *
     * 与"今天已经领过"是完全不同的两件事：前者是签名/请求头不合规（可修），
     * 后者是业务幂等（正常）。混在一起会让签名错误变成"静默成功"。
     */
    static boolean isWafReject(Result r) {
        if (r == null) return false;
        if (r.http == 430) return true;
        return "30121".equals(r.code == null ? "" : r.code.trim());
    }

    /** 只取奖品名（抽奖与补领的响应结构一致）。没有就是空串。 */
    static String prizeName(Result r) {
        JSONObject o = obj(r);
        if (o == null) return "";
        String name = text(o, "prizesName");
        if (name.isEmpty()) name = text(o, "prizeName");
        String trimmed = name.trim();
        return trimmed.length() > 60 ? trimmed.substring(0, 60) : trimmed;
    }

    /** 计数/积分必须是合法非负整数；缺失或坏值不冒充 0。 */
    static int nonNegativeInt(JSONObject o, String field) {
        Object value = o == null ? null : o.opt(field);
        if (!(value instanceof Number) && !(value instanceof String)) return -1;
        try {
            double n = Double.parseDouble(String.valueOf(value).trim());
            return Double.isFinite(n) && n >= 0 && n <= Integer.MAX_VALUE && n == Math.rint(n)
                ? (int) n : -1;
        } catch (RuntimeException ignored) { return -1; }
    }

    /** 奖品积分：integral 回退 score。没有就是未知（-1），不是零积分。 */
    static int prizeIntegral(Result r) {
        JSONObject o = obj(r);
        int v = nonNegativeInt(o, "integral");
        return v >= 0 ? v : nonNegativeInt(o, "score");
    }

    /** 官方弹窗按 type 决定提货方式：2 = 实物（要填收货地址）。 */
    static String prizeType(Result r) {
        JSONObject o = obj(r);
        return o == null ? "" : text(o, "type");
    }

    // ---------------- 签名 / HTTP ----------------

    private Result call(String method, String path, Map<String, String> params, String body) {
        String q = query(params);
        String url = BASE + path + (q.isEmpty() ? "" : "?" + q);
        long ts = System.currentTimeMillis();
        String nonce = ts + rand(16);
        String param = "appId=" + APP_ID + "&nonce=" + nonce + "&timestamp=" + ts;
        String sign = md5Hex(sha1Hex(q + (body == null ? "" : body) + param + APP_SECRET));
        HttpURLConnection c = null;
        AppLog.Request observation = startObservation("app API", method, url, body);
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestMethod(method);
            c.setInstanceFollowRedirects(true);
            headers(c, token, param, sign, observation);
            if (body != null) {
                c.setDoOutput(true);
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                if (observation != null) observation.sent();
                try (OutputStream os = c.getOutputStream()) {
                    os.write(out);
                }
            }
            Result r = read(c, observation);
            finishObservation(observation, r);
            return r;
        } catch (Exception e) {
            failObservation(observation, e);
            Result r = new Result();
            r.observation = observation;
            r.message = "请求失败：" + e.getMessage();
            return r;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static void headers(HttpURLConnection c, String token, String param, String sign) {
        headers(c, token, param, sign, null);
    }

    /** 头先落成一份快照再逐条发送：诊断记的是**实际发出去的那组**，不是事后另拼一份。 */
    private static void headers(HttpURLConnection c, String token, String param, String sign, AppLog.Request observation) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json;charset=UTF-8");
        h.put("Accept-Language", "zh-CN");
        h.put("interfaceversion", "2");
        h.put("cfmoto-x-param", param);
        h.put("cfmoto-x-sign", sign);
        h.put("cfmoto-x-sign-type", "0");
        if (token != null && !token.isEmpty()) h.put("Authorization", "Bearer " + token);
        for (Map.Entry<String, String> e : h.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        if (observation != null) try { observation.requestHeaders(h); } catch (RuntimeException ignored) { }
    }

    private static Result read(HttpURLConnection c) throws Exception {
        return read(c, null);
    }

    private static Result read(HttpURLConnection c, AppLog.Request observation) throws Exception {
        if (observation != null) observation.sent();
        int http = c.getResponseCode();
        if (observation != null) try { observation.headers(http); } catch (RuntimeException ignored) { }
        InputStream in = http >= 400 ? c.getErrorStream() : c.getInputStream();
        String text = "";
        long bytes = 0;
        boolean truncated = false;
        if (in != null) {
            try (InputStream is = in) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > 512 * 1024) { truncated = true; break; }
                }
                bytes = bos.size();
                text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        Result r = new Result();
        r.http = http;
        r.raw = text;
        r.responseBytes = bytes;
        r.responseTruncated = truncated;
        JSONObject j = null;
        try {
            j = new JSONObject(text);
        } catch (Exception ignored) {
        }
        if (j != null) {
            r.diagnosticResponse = j;
            r.code = j.optString("code", "");
            r.message = j.optString("message", "");
            Object data = j.opt("data");
            r.data = data == JSONObject.NULL ? null : data;
            r.ok = http >= 200 && http < 300 && "10000".equals(r.code);
        } else {
            r.message = http >= 200 && http < 300 ? "响应不是 JSON" : "HTTP " + http;
        }
        // 鉴权失败只认两种情况：HTTP 401，或**失败响应**里的明确文案。
        // 以前这里把 raw 正文（含 data 里的消息标题/内容）一起做子串匹配，而且成功响应也算——
        // 一条正文写着"您的账号在别处登录，请重新登录"的普通消息，就能把后台轮询永久锁死。
        r.auth = http == 401 || (!r.ok && isAuthText(r.code + " " + r.message));
        return r;
    }

    private static boolean isAuthText(String s) {
        String t = s == null ? "" : s.toLowerCase();
        return t.contains("invalid_token") || t.contains("invalidtoken")
            || t.contains("登录已过期") || t.contains("登录失效") || t.contains("请重新登录")
            || t.contains("未登录") || t.contains("token过期") || t.contains("token失效");
    }

    private static String query(Map<String, String> params) {
        if (params == null || params.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(params).entrySet()) {
            String v = e.getValue();
            if (v == null || v.isEmpty()) continue;
            if (sb.length() > 0) sb.append('&');
            sb.append(e.getKey()).append('=').append(v);
        }
        return sb.toString();
    }

    private static String rand(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(CHARS.charAt((int) (Math.random() * CHARS.length())));
        }
        return sb.toString();
    }

    static String md5Hex(String s) {
        return hex("MD5", s);
    }

    static String sha1Hex(String s) {
        return hex("SHA-1", s);
    }

    private static String hex(String alg, String s) {
        try {
            MessageDigest md = MessageDigest.getInstance(alg);
            byte[] b = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(b.length * 2);
            for (byte x : b) sb.append(String.format("%02x", x & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    static String unlockSecret(String vin, int lockFlag) throws Exception {
        String plain = "{\"lockFlag\":" + lockFlag + ",\"vinNo\":\"" + vin + "\"}";
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(CAR_AES_KEY.getBytes(StandardCharsets.US_ASCII), "AES"));
        return Base64.encodeToString(c.doFinal(plain.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    // ---------------- 解析小工具 ----------------

    static JSONObject obj(Result r) {
        return r != null && r.data instanceof JSONObject ? (JSONObject) r.data : null;
    }

    static JSONArray arr(Result r) {
        return r != null && r.data instanceof JSONArray ? (JSONArray) r.data : null;
    }

    static boolean on(Object v) {
        if (v == null || v == JSONObject.NULL) return false;
        String s = String.valueOf(v).trim();
        return "1".equals(s) || "true".equalsIgnoreCase(s) || "online".equalsIgnoreCase(s);
    }

    static String text(JSONObject o, String key) {
        if (o == null) return "";
        Object v = o.opt(key);
        return v == null || v == JSONObject.NULL ? "" : String.valueOf(v);
    }

    static int intOr(JSONObject o, String key, int def) {
        if (o == null || !o.has(key) || o.isNull(key)) return def;
        try {
            return (int) Math.round(o.optDouble(key, def));
        } catch (Exception e) {
            return def;
        }
    }

    static int chargedMinutes(String s) {
        if (s == null) return -1;
        Matcher m = CHARGED.matcher(s.trim());
        if (!m.matches()) return -1;
        int h = m.group(1) == null ? 0 : Integer.parseInt(m.group(1));
        int min = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
        return h * 60 + min;
    }

    static int fullMinutes(JSONObject d) {
        if (d == null) return -1;
        double v = d.optDouble("fullChargeTime", -1);
        if (v > 0) return (int) Math.round(v);
        double sec = d.optDouble("fullChargeTimeSecond", -1);
        if (sec > 0) return (int) Math.round(sec / 60.0);
        return -1;
    }

    /** 广场可能包含置顶项，按真实服务端时间选最新，不把列表首项当最新帖。 */
    static String squarePostId(Result r) {
        JSONArray rows = r != null && r.ok ? arr(r) : null;
        if (rows == null) return "";
        String newest = "";
        long newestAt = -1;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) return "";
            String id = SocialPosts.safeId(row.opt("tuuid"));
            long at = SocialPosts.epoch(stringField(row, "createDate"));
            if (at < 0) at = SocialPosts.epoch(stringField(row, "publishDate"));
            if (id.isEmpty() || at < 0) return "";
            // 广场最新列表已实证新倒序；同秒并发保留服务端首项（不是删帖候选判定）。
            if (at > newestAt) { newestAt = at; newest = id; }
        }
        return newest;
    }

    /** 已核验 mine 字段只认 tuuid/userid/tcontent/createDate，未知结构不向删帖判定兜底。 */
    static java.util.List<SocialPosts.Post> socialPosts(Result r) {
        if (r == null || !r.ok || !(r.data instanceof JSONArray)) return null;
        JSONArray array = (JSONArray) r.data;
        java.util.List<SocialPosts.Post> posts = new java.util.ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject row = array.optJSONObject(i);
            if (row == null) return null;
            String id = SocialPosts.safeId(row.opt("tuuid"));
            posts.add(new SocialPosts.Post(id, stringField(row, "userid"),
                stringField(row, "tcontent"), stringField(row, "createDate")));
        }
        return posts;
    }

    private static String stringField(JSONObject row, String field) {
        Object value = row.opt(field);
        return value instanceof String ? (String) value : null;
    }

    static String firstPostId(Result r) {
        JSONArray a = arr(r);
        if (a == null || a.length() == 0) return "";
        JSONObject o = a.optJSONObject(0);
        if (o == null) return "";
        String id = text(o, "tuuid");
        if (id.isEmpty()) id = text(o, "id");
        if (id.isEmpty()) id = text(o, "articleId");
        return id;
    }

    static boolean isAuth(Result r) {
        return r != null && r.auth;
    }

    static String message(Result r) {
        if (r == null) return "未知错误";
        if (r.message != null && !r.message.isEmpty()) return r.message;
        if (r.code != null && !r.code.isEmpty()) return "业务码 " + r.code;
        return "请求失败";
    }

    /** 给自动任务用的动作映射（与 tasks.js 的 ACTION 表一致）。 */
    static String actionFor(String code) {
        if ("1023".equals(code)) return "post";
        if ("1026".equals(code)) return "like";
        if ("1024".equals(code)) return "share";
        return "";
    }
}
