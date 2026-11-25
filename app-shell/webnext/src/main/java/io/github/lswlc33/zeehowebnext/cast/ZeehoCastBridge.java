package io.github.lswlc33.zeehowebnext.cast;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import io.github.lswlc33.zeehowebnext.AppLog;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * JavaScript 桥：{@code window.ZeehoCast}。
 *
 * <p>契约（页面侧 {@code sdk/vehicle-cast.js} 的 {@code createCastClient} 直接按这套方法名调用）：
 * <pre>
 *   available()            → {"ok":true,"available":bool,"version":1,"reason":""}
 *   getStatus()            → {"ok":true,"phase":"...","reason":"",...}
 *   getDiagnostics(limit)  → {"ok":true,"items":[...],"count":n}   （limit 传字符串也接受）
 *   pair(profileJson)      → {"ok":true,"profile":{打码}} | {"ok":false,"error":"qr_*"}
 *   start(optionsJson)     → {"ok":true,"phase":"provisioning"} | {"ok":false,"error":"..."}
 *   stop()                 → {"ok":true,"phase":"stopping"}
 *   requestProjection()    → {"ok":true,"requested":true}
 * </pre>
 *
 * <p>事件：{@code window.__zeehoCastEvent('<json>')}，payload 形如
 * {@code {"type":"status","status":{...}}} / {@code {"type":"error","error":"..."}}。
 * JSON 字符串用 {@link JSONObject#quote(String)} 转义后再注入 JS，避免手写转义漏字符。
 *
 * <p>所有方法**只返回 JSON 字符串、绝不抛异常**：WebView 里一个未捕获的 Java 异常会直接
 * 变成页面上的 {@code Error: Java bridge method threw}，页面的状态机会被卡死。
 */
public final class ZeehoCastBridge {

    private static final String TAG = "ZeehoCastBridge";

    /** 注入到 WebView 的全局对象名。 */
    public static final String JS_NAME = "ZeehoCast";
    /** 页面注册的事件入口（与 sdk/vehicle-cast.js 的 CAST_EVENT_SINK 一致）。 */
    public static final String EVENT_SINK = "__zeehoCastEvent";
    /** 桥版本：方法集合变化时递增，页面可用它判断兼容性。 */
    public static final int VERSION = 1;
    /** 屏幕录制授权的 requestCode（壳在 onActivityResult 里转给 {@link #onProjectionResult}）。 */
    public static final int REQUEST_PROJECTION = 0x5C01;

    /** 上次配对的车机（含口令，一次性凭证，仅应用私有存储）。 */
    public static final String PREFS_NAME = "zeeho_cast";
    public static final String KEY_LAST_PROFILE = "last_profile";
    /** getDiagnostics 的默认条数（与 JS 侧默认 50 对齐）。 */
    public static final int DEFAULT_DIAGNOSTIC_LIMIT = 50;

    private final Activity activity;
    private final WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean trustedDocument;
    private volatile boolean released;
    private boolean projectionPending;
    private boolean projectionWanted;
    private AppLog.Scope projectionScope;
    private long projectionDiagnosticEpoch;

    private AppLog.Scope scope(String run) {
        try { return AppLog.application(appContext(), "cast").withRun(run); }
        catch (Throwable ignored) { return null; }
    }

    private void journal(AppLog.Scope scope, String category, String title, String phase, String level, String detail) {
        try { if (scope != null) AppLog.event(scope, category, title, phase, level, detail); }
        catch (Throwable ignored) { }
    }

    private void action(String title, String phase, String level, String detail) {
        journal(scope(""), "action", title, phase, level, detail);
    }

    private static String safeText(String text) {
        try { return AppLog.sanitize(text == null ? "" : text); }
        catch (Throwable ignored) { return "[诊断文本不可用]"; }
    }
    private final CastService.EventListener sink;

    /**
     * @param activity 用于 {@code startActivityForResult} 申请屏幕录制；可为 null（只读场景）
     * @param webView  事件回调用；可为 null（不推事件）
     */
    public ZeehoCastBridge(Activity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
        this.sink = new CastService.EventListener() {
            @Override
            public void onCastEvent(JSONObject event) {
                emit(event == null ? null : event.toString());
            }
        };
        CastService.setEventListener(sink);
    }

    /**
     * 一步完成注入：{@code ZeehoCastBridge.attach(this, webView)}。
     *
     * <p>返回值请保存在 Activity 字段里，否则可能被 GC（WebView 只持有弱引用之外的
     * JavaBridge 引用，保险起见留一个强引用）。
     */
    public static ZeehoCastBridge attach(Activity activity, WebView webView) {
        ZeehoCastBridge bridge = new ZeehoCastBridge(activity, webView);
        if (webView != null) {
            webView.addJavascriptInterface(bridge, JS_NAME);
        }
        return bridge;
    }

    /** 页面卸载时解除事件监听，避免持有已销毁的 WebView。 */
    public void release() {
        released = true;
        trustedDocument = false;
        projectionWanted = false;
        CastService.clearEventListener(sink);
    }

    /** 只由壳的主文档生命周期更新，不能由网页自行宣称可信。 */
    public void setDocumentTrusted(boolean trusted) {
        trustedDocument = trusted && !released;
        if (!trustedDocument) projectionWanted = false;
    }

    private <T> T onMain(java.util.concurrent.Callable<T> action, T fallback) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try { return action.call(); } catch (Exception error) { return fallback; }
        }
        java.util.concurrent.FutureTask<T> task = new java.util.concurrent.FutureTask<T>(action);
        mainHandler.post(task);
        try { return task.get(5, java.util.concurrent.TimeUnit.SECONDS); }
        catch (Exception error) { task.cancel(false); return fallback; }
    }

    /* ================= @JavascriptInterface 方法 ================= */

    /** 当前环境能不能投屏（Wi-Fi Direct 可用，或已连接 Wi-Fi 车机）。 */
    @JavascriptInterface
    public String available() {
        try {
            Context context = appContext();
            boolean wifiDirect = context != null && CastP2pLink.hasWifiDirect(context);
            boolean wifiConnected = context != null
                    && CastP2pLink.connectedWifiRoute(context, null) != null;
            boolean available = wifiDirect || wifiConnected;
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("available", available);
            out.put("version", VERSION);
            out.put("apiLevel", Build.VERSION.SDK_INT);
            // 完整环境预检（权限/Wi-Fi 开关/热点）：页面打开投屏页时先展示真实原因，
            // 不用等用户点"开始投屏"才撞第一个错。null = 环境就绪。
            out.put("environmentError", context == null
                    ? CastErrors.WIFI_DIRECT_UNSUPPORTED : CastP2pLink.environmentError(context));
            out.put("reason", available ? "" : CastErrors.WIFI_DIRECT_UNSUPPORTED);
            return out.toString();
        } catch (Throwable error) {
            return error(CastErrors.INTERNAL_ERROR, error);
        }
    }

    /** 会话状态快照（页面每次打开/定时刷新都会调）。 */
    @JavascriptInterface
    public String getStatus() {
        try {
            return onMain(() -> {
                if (!trustedDocument || released) return error(CastErrors.SECURITY_ERROR, null);
                JSONObject status = CastService.statusSnapshot();
                JSONObject saved = loadLastProfile();
                JSONObject masked = null;
                if (saved != null) {
                    try { masked = CastProfile.fromJson(saved).toMaskedJson(); } catch (Exception ignored) { }
                }
                status.put("savedProfile", masked == null ? JSONObject.NULL : masked);
                status.put("wifiConnected", CastP2pLink.connectedWifiRoute(appContext(), null) != null);
                status.put("projectionPending", projectionPending && projectionWanted);
                // 环境预检随状态一起给：页面能实时反映"权限被关了/Wi-Fi 关了/热点开着"，
                // 会话进行中不再预检（environmentError 保持 null，别打断进行中的会话）。
                Context env = appContext();
                status.put("environmentError", env == null || CastService.isSessionActive()
                        ? JSONObject.NULL : CastP2pLink.environmentError(env));
                return status.toString();
            }, error(CastErrors.BRIDGE_TIMEOUT, null));
        } catch (Throwable error) {
            return error(CastErrors.INTERNAL_ERROR, error);
        }
    }

    /** 最近诊断（含打码）；{@code limit} 允许字符串（JS 侧就是这么传的）。 */
    @JavascriptInterface
    public String getDiagnostics(String limit) {
        try {
            // 只读也要求可信文档：WebView 逛到站外页面时，JS 一样能调这个对象，
            // 不该把本机投屏内部事件（路径/编码器名/连接阶段）交给非面板页面。
            if (!trustedDocument || released) return error(CastErrors.SECURITY_ERROR, null);
            int max = parseLimit(limit);
            JSONArray items = CastService.diagnostics(max);
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("items", items);
            out.put("count", items.length());
            return out.toString();
        } catch (Throwable error) {
            return error(CastErrors.INTERNAL_ERROR, error);
        }
    }

    /**
     * 校验并记住二维码 profile。
     *
     * <p>入参两种都接受：页面解析后的 profile JSON，或者二维码原文（便于贴文本调试）。
     */
    @JavascriptInterface
    public String pair(String profileJson) {
        try {
            int length = profileJson == null ? 0 : profileJson.length();
            action("投屏配对", "requested", "info", "materialLength=" + length + "；不记录二维码或口令");
            String raw = profileJson == null ? "" : profileJson.trim();
            if (raw.length() == 0) {
                return rejected(CastErrors.QR_INPUT_INVALID, null);
            }
            CastProfile parsed;
            if (raw.charAt(0) == '{') {
                // 页面传对象：profile JSON 已经校验过一遍，这里再做一次“原生侧自己的校验”
                try {
                    parsed = CastProfile.fromJson(new JSONObject(raw));
                } catch (Exception invalid) {
                    return rejected(CastErrors.QR_INVALID, invalid);
                }
            } else {
                CastProfile.Result result = CastProfile.parse(raw);
                if (!result.ok || result.profile == null) {
                    return rejected(result.firstError(), null);
                }
                parsed = result.profile;
            }
            boolean persisted = onMain(() -> {
                if (!trustedDocument || released) return false;
                if (CastService.isSessionActive()) return false;
                return persistProfile(parsed);
            }, false);
            if (!persisted) {
                // 服务端拒绝可能是“页面失信/已释放”，也可能是“已有会话”。以前一律报
                // security_error，用户看到“系统拒绝该操作”，完全对不上真实原因。
                if (CastService.isSessionActive()) return error(CastErrors.SESSION_ACTIVE, null);
                return error(CastErrors.SECURITY_ERROR, null);
            }
            action("投屏配对", "accepted", "ok", "已接受已验证的配对材料；不代表车端连接成功");
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("profile", parsed.toMaskedJson());
            return out.toString();
        } catch (Throwable error) {
            return error(CastErrors.INTERNAL_ERROR, error);
        }
    }

    /**
     * 开始投屏。
     *
     * <p>顺序是硬的：先 {@code requestProjection()} 拿到授权，再 {@code start()}。
     * 和 Motexa 一样，没有屏幕录制授权就不起传输（CAST.md §9 的 waiting-projection）。
     */
    @JavascriptInterface
    public String start(String optionsJson) {
        action("开始投屏", "requested", "info", "optionsLength=" + (optionsJson == null ? 0 : optionsJson.length()));
        try {
            Context context = appContext();
            if (context == null) {
                return error(CastErrors.NATIVE_BRIDGE_MISSING, null);
            }
            JSONObject options;
            try {
                options = optionsJson == null || optionsJson.trim().length() == 0
                        ? new JSONObject() : new JSONObject(optionsJson);
            } catch (Exception badJson) {
                return error(CastErrors.BRIDGE_BAD_JSON, badJson);
            }

            String captureSource = options.optString("captureSource", "screen");
            if (!"screen".equals(captureSource)) {
                return rejected(CastErrors.CAPTURE_SOURCE_UNSUPPORTED, null);
            }
            String frameFormat = options.optString("frameFormat", "traditional");
            if (!"traditional".equals(frameFormat) && !"extended".equals(frameFormat)) {
                return rejected(CastErrors.UNSUPPORTED_FRAME_FORMAT, null);
            }
            String tier = options.optString("tier", "");
            if (CastTiers.isKnownTier(tier)) {
                options.put("tier", tier);
            } else {
                // 不传 tier：让服务用“这台车学到的档位”兜底（CAST.md §8.1）
                options.remove("tier");
            }

            JSONObject profileJson = options.optJSONObject("profile");
            if (profileJson == null) {
                // 页面上“重连上次车机”可以直接不带 profile，这里回落到上次配对的
                profileJson = loadLastProfile();
            }
            CastProfile profile = null;
            try {
                if (profileJson != null) profile = CastProfile.fromJson(profileJson);
            } catch (Exception invalid) {
                return rejected(CastErrors.QR_INVALID, invalid);
            }
            if (profile == null && CastP2pLink.connectedWifiRoute(context, null) == null) {
                return rejectedWithDetail(CastErrors.VEHICLE_STATUS_UNAVAILABLE, "connect vehicle Wi-Fi or pair first");
            }

            if (CastService.isSessionActive()) {
                return error(CastErrors.SESSION_ACTIVE, null);
            }
            if (!CastService.isProjectionReady()) {
                return rejected(CastErrors.PROJECTION_PERMISSION_REQUIRED, null);
            }

            options.put("captureSource", captureSource);
            options.put("frameFormat", frameFormat);
            if (profile != null) options.put("profile", profile.toJson());
            if (!onMain(() -> trustedDocument && !released && !CastService.isSessionActive()
                    && CastService.startSession(context, options.toString()), false)) {
                return error(CastService.isSessionActive() ? CastErrors.SESSION_ACTIVE
                        : CastErrors.SECURITY_ERROR, null);
            }
            return CastService.statusSnapshot().toString();
        } catch (Throwable error) {
            return error(CastErrors.INTERNAL_ERROR, error);
        }
    }

    /** 停止会话（幂等；服务没在跑也返回 ok）。 */
    @JavascriptInterface
    public String stop() {
        action("停止投屏", "requested", "info", "用户请求停止现有会话");
        try {
            return onMain(() -> {
                projectionWanted = false;
                Context context = appContext();
                if (context == null || !CastService.stopSession(context)) return error(CastErrors.INTERNAL_ERROR, null);
                JSONObject out = CastService.statusSnapshot();
                out.put("ok", true);
                out.put("accepted", true);
                return out.toString();
            }, error(CastErrors.BRIDGE_TIMEOUT, null));
        } catch (Throwable error) {
            return error(CastErrors.INTERNAL_ERROR, error);
        }
    }

    /** 触发系统“屏幕录制”授权弹窗；结果要壳在 onActivityResult 里转给本桥。 */
    @JavascriptInterface
    public String requestProjection() {
        try {
            return onMain(() -> {
                if (!trustedDocument || released || activity == null) return error(CastErrors.SECURITY_ERROR, null);
                if (projectionPending || CastService.isSessionActive()) return error(CastErrors.SESSION_ACTIVE, null);
                MediaProjectionManager manager = (MediaProjectionManager) activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                if (manager == null) return error(CastErrors.PROJECTION_UNAVAILABLE, null);
                projectionScope = scope("cast-consent-" + java.util.UUID.randomUUID());
                projectionDiagnosticEpoch = CastService.appLogDiagnosticsEpoch();
                journal(projectionScope, "action", "投屏录屏授权", "requested", "info", "requestCode=" + REQUEST_PROJECTION);
                projectionPending = true;
                projectionWanted = true;
                try { activity.startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_PROJECTION); }
                catch (RuntimeException error) { projectionPending = false; projectionWanted = false; return error(CastErrors.PROJECTION_UNAVAILABLE, error); }
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("requested", true);
                out.put("requestCode", REQUEST_PROJECTION);
                return out.toString();
            }, error(CastErrors.BRIDGE_TIMEOUT, null));
        } catch (Throwable error) {
            return error(CastErrors.PROJECTION_UNAVAILABLE, error);
        }
    }

    /* ================= 壳侧回调 ================= */

    /**
     * 屏幕录制授权结果（壳的 {@code onActivityResult} 里调用）。
     *
     * @return true 表示这个 requestCode 是投屏的，已消费
     */
    public boolean onProjectionResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_PROJECTION) {
            return false;
        }
        boolean wanted = projectionPending && projectionWanted && trustedDocument && !released;
        projectionPending = false;
        projectionWanted = false;
        Context context = appContext();
        if (context == null || !wanted) {
            if (projectionDiagnosticEpoch == CastService.appLogDiagnosticsEpoch()) journal(projectionScope,
                "action", "投屏录屏授权", "stale", "warn", "已取消、页面失信或释放；不启动投屏");
            return true;
        }
        CastService.record(projectionScope, projectionDiagnosticEpoch, "projection-result",
            json("resultCode", resultCode, "hasData", data != null));
        if (projectionDiagnosticEpoch == CastService.appLogDiagnosticsEpoch()) {
            journal(projectionScope, "action", "投屏录屏授权", resultCode == Activity.RESULT_OK && data != null ? "accepted" : "cancelled",
                resultCode == Activity.RESULT_OK && data != null ? "ok" : "warn", "resultCode=" + resultCode + "；hasData=" + (data != null));
        }
        // 成功/取消/交付失败都结束挂起态；Service 后续就绪事件不一定带桥字段。
        emit("{\"type\":\"status\",\"status\":{\"projectionPending\":false}}");
        if (resultCode != Activity.RESULT_OK || data == null) {
            emit("{\"type\":\"error\",\"error\":\"projection_permission_required\"}");
            return true; // 用户取消不启动 FGS，也不自动再次申请。
        }
        if (!CastService.deliverProjectionResult(context, resultCode, data)) {
            emit("{\"type\":\"error\",\"error\":\"security_error\"}");
        }
        return true;
    }

    /* ================= 内部 ================= */

    private Context appContext() {
        if (activity != null) {
            return activity.getApplicationContext();
        }
        if (webView != null) {
            return webView.getContext().getApplicationContext();
        }
        return null;
    }

    private SharedPreferences prefs() {
        Context context = appContext();
        if (context == null) {
            return null;
        }
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /**
     * 记住最近一次配对。
     *
     * <p>存的是**明文**（含 Wi-Fi 口令），因为重连必须用到；它落在应用私有目录
     * （{@code MODE_PRIVATE}），不会出现在诊断/日志里（诊断一律走打码）。
     * 页面“忘记车机”时应调用 {@link #forgetProfile()}。
     */
    private boolean persistProfile(CastProfile profile) {
        SharedPreferences preferences = prefs();
        if (preferences == null) return false;
        String next = profile.toJson().toString();
        boolean changed = !next.equals(preferences.getString(KEY_LAST_PROFILE, ""));
        // 本方法经 onMain 跑在主线程：commit() 的同步落盘会触发 StrictMode 违规并阻塞
        // UI，改用 apply()（内存即写、落盘异步）。apply 没有失败返回值，材料没变不记
        // 流水（与原 committed && !changed 不记一致）；万一异步落盘失败，代价只是下次
        // 重连时没有保存的配对材料，重新扫码即可，不值得为它阻塞主线程。
        preferences.edit().putString(KEY_LAST_PROFILE, next).apply();
        if (changed) journal(scope(""), "settings", "投屏配对材料",
            "accepted", "ok",
            "materialChanged=" + changed + "；materialLength=" + next.length() + "；不记录材料内容");
        return true;
    }

    private JSONObject loadLastProfile() {
        SharedPreferences preferences = prefs();
        if (preferences == null) {
            return null;
        }
        String raw = preferences.getString(KEY_LAST_PROFILE, null);
        if (raw == null || raw.length() == 0) {
            return null;
        }
        try {
            return new JSONObject(raw);
        } catch (Exception error) {
            return null;
        }
    }

    /**
     * 主动忘记：原生删除落盘配对材料并要求停止。
     *
     * <p>删除走 apply()（主线程不做同步落盘）：进程内立即生效；异步刷盘失败不会同步
     * 报错——代价只是重启后旧材料可能还在，重新进页面再删即可，不为此回假失败或阻塞 UI。
     */
    @JavascriptInterface
    public String forgetProfile() {
        try {
            return onMain(() -> {
                if (!trustedDocument || released) return error(CastErrors.SECURITY_ERROR, null);
                projectionWanted = false;
                CastService.stopSession(appContext());
                SharedPreferences preferences = prefs();
                if (preferences == null) return error(CastErrors.INTERNAL_ERROR, null);
                // 同 persistProfile：主线程不用同步 commit() 落盘。删除异步完成，进程
                // 若在落盘前被杀最多残留一次已要求删除的旧材料，重新进入页面再删即可。
                preferences.edit().remove(KEY_LAST_PROFILE).apply();
                action("忘记投屏配对", "accepted", "ok", "已移除本地配对材料；已请求停止会话");
                JSONObject out = CastService.statusSnapshot();
                out.put("savedProfile", JSONObject.NULL);
                out.put("accepted", true);
                return out.toString();
            }, error(CastErrors.BRIDGE_TIMEOUT, null));
        } catch (Throwable error) { return error(CastErrors.INTERNAL_ERROR, error); }
    }

    /**
     * 静态入口：只清掉落盘的最近一次配对材料，不碰会话、不做文档信任校验。
     *
     * <p>和实例方法 {@link #forgetProfile()} 的区别：那个是给可信网页调的，会顺带要求停止
     * 会话；这个给壳里的原生投屏页用（{@code CouiCastActivity}），只做一件事——把私有
     * prefs {@code zeeho_cast} 里的 {@code last_profile} 删掉。
     *
     * <p>返回值是**删后回读**的结论（当前确实没有配对材料），不是“删除前曾经存过材料”。
     * 这样界面只有在真的清干净时才显示“已清除”，失败不谎报成功。
     *
     * <p>与 {@link #persistProfile} 一样用 {@link SharedPreferences.Editor#apply()}：调用方
     * 可能在主线程，删除在内存里立即生效，异步落盘失败最多让旧材料多留一次，重新再删即可。
     * 材料内容（含口令）绝不进日志，这里只记“有没有”和结果。
     */
    public static boolean forgetProfile(Context context) {
        if (context == null) {
            return false;
        }
        Context app = context.getApplicationContext();
        try {
            SharedPreferences preferences = (app == null ? context : app)
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            boolean had = preferences.contains(KEY_LAST_PROFILE);
            preferences.edit().remove(KEY_LAST_PROFILE).apply();
            boolean cleared = !preferences.contains(KEY_LAST_PROFILE);
            if (!cleared) {
                Log.w(TAG, "forgetProfile(Context): profile still persisted after remove");
            } else if (had) {
                Log.i(TAG, "forgetProfile(Context): last profile removed");
            }
            return cleared;
        } catch (RuntimeException error) {
            Log.w(TAG, "forgetProfile(Context): " + error);
            return false;
        }
    }

    private static int parseLimit(String limit) {
        if (limit == null || limit.length() == 0) {
            return DEFAULT_DIAGNOSTIC_LIMIT;
        }
        try {
            int value = Integer.parseInt(limit.trim());
            return value <= 0 ? DEFAULT_DIAGNOSTIC_LIMIT : value;
        } catch (NumberFormatException error) {
            return DEFAULT_DIAGNOSTIC_LIMIT;
        }
    }

    /**
     * 权限申请回来后通知页面刷新（壳在 {@code onRequestPermissionsResult} 里调）。
     *
     * <p>不推这一步的话，用户第一次进页面点了“允许”，按钮状态要等下一次 2 秒轮询才更新——
     * 体验上就是“我明明允许了怎么还是灰的”。
     */
    public void notifyPermissions() {
        JSONObject out = new JSONObject();
        try {
            Context context = appContext();
            boolean granted = true;
            if (context != null) {
                // 与 ZeehoCastShell.hasPermissions 同一口径：只认投屏真正需要的权限。
                // 不要把 POST_NOTIFICATIONS 算进来——用户关掉通知后投屏照样能跑，
                // 报 granted=false 会让页面一直显示“缺少权限”。
                for (String permission : ZeehoCastShell.castPermissions()) {
                    if (context.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        granted = false;
                        break;
                    }
                }
            }
            action("投屏权限结果", "checked", granted ? "ok" : "warn", "granted=" + granted);
            out.put("ok", true);
            out.put("granted", granted);
            out.put("phase", CastService.statusSnapshot().optString("phase", "idle"));
        } catch (Throwable error) {
            out = null;
        }
        emit(out == null ? null : out.toString());
    }

    /** 把事件推给页面；WebView 已销毁时静默忽略。 */
    private void emit(final String json) {
        if (json == null) {
            return;
        }
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                WebView view = webView;
                if (view == null || released || !trustedDocument) {
                    return;
                }
                String script = "window." + EVENT_SINK + " && window." + EVENT_SINK + "("
                        + JSONObject.quote(json) + ");";
                try {
                    view.evaluateJavascript(script, null);
                } catch (RuntimeException error) {
                    Log.w(TAG, "evaluateJavascript failed: " + error);
                }
            }
        });
    }

    /** 字符串细节目重载（壳/服务里大量“no activity”这类原因，不需要造异常）。 */
    private static String errorWithDetail(String code, String detail) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", false);
            out.put("error", code == null ? CastErrors.INTERNAL_ERROR : code);
            out.put("message", CastErrors.text(code));
            if (detail != null) {
                out.put("detail", safeText(detail));
            }
        } catch (Exception ignored) {
        }
        return out.toString();
    }

    private String rejected(String code, Throwable detail) {
        action("投屏操作未接受", "failed", "warn", "code=" + safeText(code)
            + "；error=" + (detail == null ? "" : detail.getClass().getSimpleName()));
        return error(code, detail);
    }

    private String rejectedWithDetail(String code, String detail) {
        action("投屏操作未接受", "failed", "warn", "code=" + safeText(code) + "；detail=" + safeText(detail));
        return errorWithDetail(code, detail);
    }

    private static String error(String code, Throwable detail) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", false);
            out.put("error", code == null ? CastErrors.INTERNAL_ERROR : code);
            out.put("message", CastErrors.text(code));
            if (detail != null) {
                out.put("detail", safeText(detail.getClass().getSimpleName() + ": " + detail.getMessage()));
            }
        } catch (Exception ignored) {
        }
        return out.toString();
    }

    private static JSONObject json(String key, Object value, String key2, Object value2) {
        JSONObject out = new JSONObject();
        try {
            out.put(key, value);
            out.put(key2, value2);
        } catch (Exception ignored) {
        }
        return out;
    }
}
