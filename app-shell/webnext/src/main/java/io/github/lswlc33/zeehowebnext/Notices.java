package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 公告弹窗（远端 {@code app/notices.json} 的 {@code notice} 字段）。
 *
 * 为什么和更新弹窗分开：
 *  · 更新弹窗说的是"有新版本"，必须和 APK 清单（`app/version.json`）绑；
 *  · 公告是**随时可能改的运营内容**，不该逼着发版。所以单独读一份
 *    `app/notices.json`，改了内容就地生效，版本号不用动。
 *
 * 每条公告有唯一 id，**换了 id 就是新公告**，用户点过"本条不再提示"只对当前 id 生效。
 * 记账在本机 SharedPreferences（不上传、不依赖账号）：{@code notice_seen_id}。
 *
 * <p><b>原来的「首次引导 / guide」已经没有了</b>（2026-11-04）：它讲的是「这软件免费、别付费」
 * 这类一次性提示，与「关于崩溃信息」内容重合、用户要点两次。现在两条合并成本地
 * 「软件须知」（见 {@link StartupNotice}，文案在 {@code R.string.startup_notice_text}），
 * 由壳自己弹、且**早于资源下载**。远端即使还留着 {@code guide} 字段也**一律忽略**——
 * 那份数据现在没人读，留着只是为了老版本壳不炸。
 */
final class Notices {

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final String TAG = "ZeehoWebNext";
    private static final String URL_PRIMARY =
        "https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/app/notices.json";
    private static final String URL_FALLBACK =
        "https://cdn.jsdelivr.net/gh/lswlc33/zeeho-3d-models@main/app/notices.json";

    private static final String SP = "webnext_native";
    private static final String K_NOTICE_SEEN = "notice_seen_id";

    /** 拉取超时：这是启动链路上的锦上添花，不能拖慢首页。 */
    private static final int CONNECT_TIMEOUT = 6000;
    private static final int READ_TIMEOUT = 6000;

    /** 已解析、待弹出的公告；页面 ready 之后才允许真正 show。 */
    private static volatile JSONObject pendingNotice;
    private static DialogCoordinator.Ticket dialogTicket;
    /** 每条已提交线路只成功拉一次；失败释放闸门，切线不清公告已读。 */
    private static volatile boolean fetched;
    private static FetchRequest inFlight;
    private static String stateLine, pendingLine;
    private static long stateEpoch, generation, pendingEpoch, pendingGeneration;
    private static Runnable composeListener;

    static synchronized void setComposeListener(Runnable listener) { composeListener = listener; }

    static synchronized JSONObject composeNotice(Context context) {
        ensureLine(context);
        JSONObject notice = pendingNotice;
        if (notice == null || !current(context, pendingLine, pendingEpoch, pendingGeneration)
                || noticeSeen(context, notice) || text(notice, "text").isEmpty()) return null;
        return notice;
    }

    static synchronized void dismissComposeNotice(Context context, JSONObject notice, boolean dontRemind) {
        if (notice != composeNotice(context)) return;
        if (dontRemind) markNoticeSeen(context, text(notice, "id"));
    }

    private static final class FetchRequest {
        final Context app;
        final String line;
        final long epoch, generation;

        FetchRequest(Context app, String line, long epoch, long generation) {
            this.app = app; this.line = line; this.epoch = epoch; this.generation = generation;
        }
    }

    /** 提交/回滚线路后立即调用；只清内存，不联网，也不把同一公告变成未读。 */
    static synchronized void lineChanged(Context c) {
        clearLineState(WebCache.panelLine(c), RemoteSources.lineEpoch());
    }

    private static void clearLineState(String line, long epoch) {
        generation++;
        stateLine = line; stateEpoch = epoch;
        fetched = false;
        // 旧线程可以收尾，但不能占新线路的闸门；回调还要按请求身份核对。
        inFlight = null;
        clearPending();
    }

    private static void clearPending() {
        pendingNotice = null; pendingLine = null;
        pendingEpoch = 0; pendingGeneration = 0;
    }

    private static void ensureLine(Context c) {
        String line = WebCache.panelLine(c);
        long epoch = RemoteSources.lineEpoch();
        if (!line.equals(stateLine) || epoch != stateEpoch) clearLineState(line, epoch);
    }

    private static boolean current(Context app, String line, long epoch, long expectedGeneration) {
        return expectedGeneration == generation && epoch == RemoteSources.lineEpoch()
            && line != null && line.equals(WebCache.panelLine(app));
    }

    private Notices() {
    }

    static void markPageReady(Activity activity) {
        DialogCoordinator.markPageReady(activity);
        flush(activity);
    }

    /** 兼容旧调用点；唤醒由同一个 UI 队列合并，公告和更新不再各自抢窗口。 */
    static void flush(Activity activity) { DialogCoordinator.wake(); }

    /** 只由仲裁器调用；busy/无 ready/窗口失败都不消费 pending。 */
    static synchronized void flushPending(Activity activity) {
        if (!DialogCoordinator.available(activity) || UpdateChecker.dialogShowing()) return;
        JSONObject notice = pendingNotice;
        if (notice == null) return;
        // ready 前可能已经提交另一条线路；旧 pending 不能趁新页面唤醒时弹出。
        if (!current(activity, pendingLine, pendingEpoch, pendingGeneration)
            || noticeSeen(activity, notice) || text(notice, "text").isEmpty()) clearPending();
        else if (showNotice(activity, notice) && pendingNotice == notice) clearPending();
    }

    /**
     * 拉一次公告清单；失败静默（这是锦上添花，不该在界面上报错）。
     *
     * 需要 Activity 而不仅是 Context：拉取在后台线程完成，弹窗只能在 UI 线程建，
     * 收尾要走 {@code runOnUiThread}。Activity 为空（没有可承载弹窗的界面）时直接不拉，
     * 免得白跑一次网络请求又无处可弹。
     */
    static synchronized void fetchAsync(Activity activity) {
        if (activity == null) return;
        // 在启动线程前冻结应用上下文、线路和代次，不让 worker 再读成新线路。
        final Context app = activity.getApplicationContext();
        ensureLine(app);
        if (fetched || inFlight != null) return;
        final FetchRequest request = new FetchRequest(app, stateLine, stateEpoch, generation);
        inFlight = request;
        final AppLog.Scope scope = RemoteSources.logScope(app, "notices");
        new Thread(() -> {
            RemoteSources.event(scope, "background", "notices", "start", "info", "fetch");
            String outcome = "end";
            try {
                JSONObject root = new JSONObject(fetch(request.line, scope, request));
                // 后台成功还不算落地：排队期间也可能切线，UI 回调必须再验一次。
                UI.post(() -> completeFetched(request, activity, root));
            } catch (Exception e) {
                failFetched(request);
                outcome = "failed";
                Log.w(TAG, "notices fetch failed");
            } finally {
                RemoteSources.event(scope, "background", "notices", "end", "failed".equals(outcome) ? "err" : "info", "outcome=" + outcome);
            }
        }, "notices-fetch").start();
    }

    private static synchronized void failFetched(FetchRequest request) {
        // 迟到的失败不能释放新请求的闸门，更不能把新线路的成功标志清掉。
        if (inFlight != request) return;
        inFlight = null;
        if (current(request.app, request.line, request.epoch, request.generation)) fetched = false;
    }

    private static synchronized void completeFetched(FetchRequest request, Activity activity, JSONObject root) {
        if (inFlight != request) return;
        inFlight = null;
        if (!current(request.app, request.line, request.epoch, request.generation)) return;
        fetched = true;
        applyFetched(request.app, activity, root, request.line, request.epoch, request.generation);
    }

    /**
     * 把拉到的清单落成待弹内容，并**立刻补一次 flush**。
     *
     * 为什么要在这里补（2026-10-30 修的）：拉取是异步的，而 flush 只在"页面 ready"
     * 和"回到前台"两个时机被调。冷启动的时序是
     *   acceptPageReady → fetchAsync（起线程，立刻返回）→ flush（pending 还是空，白跑）
     *   → 几百毫秒后线程才拿到 JSON（以前到这里就结束了）
     * 于是公告/引导一直躺在 pending 里，只能等用户切后台再回来（或去极核 App 抓 token 回来）
     * 触发的那次 onResume 才弹出来 —— 表现就是"进 App 不弹、登录后才弹"。
     *
     * 抽成独立方法是为了能离线测这条"数据到达即弹"的路径（不联网、不起线程）。
     */
    static synchronized void applyFetched(Context app, Activity activity, JSONObject root) {
        ensureLine(app);
        applyFetched(app, activity, root, stateLine, stateEpoch, generation);
    }

    private static void applyFetched(Context app, Activity activity, JSONObject root,
                                     String line, long epoch, long sourceGeneration) {
        // 返回数据始终属于发起请求那一线路；校验后切线也不能给旧内容重新贴上新身份。
        if (!current(app, line, epoch, sourceGeneration)) return;
        // 只认 notice；guide 字段已废弃（合并进本地「软件须知」，见 StartupNotice），
        // 远端即使还在下发也一律忽略。
        JSONObject notice = root == null ? null : root.optJSONObject("notice");
        if (notice != null && !noticeSeen(app, notice)) {
            pendingNotice = notice; pendingLine = line;
            pendingEpoch = epoch; pendingGeneration = sourceGeneration;
        }
        if (pendingNotice == null) return;
        if (composeListener != null) composeListener.run();
        Log.i(TAG, "notices pending: notice=true");
        flush(activity);
    }

    // ---------------- 弹窗 ----------------

    private static boolean showNotice(Activity activity, JSONObject notice) {
        String title = text(notice, "title");
        String body = text(notice, "text");
        if (body.isEmpty()) return false;
        if (title.isEmpty()) title = activity.getString(R.string.notice_title);
        String date = text(notice, "date");
        String id = text(notice, "id");
        CharSequence shownTitle = date.isEmpty() ? title : title + " · " + date;
        return showContent(activity, notice, shownTitle, body, () -> {
            if (!id.isEmpty()) markNoticeSeen(activity, id);
        });
    }

    private static boolean showContent(Activity activity, JSONObject content,
                                       CharSequence title, String body, Runnable confirm) {
        final String line = pendingLine;
        final long epoch = pendingEpoch, shownGeneration = pendingGeneration;
        DialogCoordinator.Ticket ticket = DialogCoordinator.acquire(activity, "notice", interrupted -> {
            synchronized (Notices.class) {
                if (dialogTicket != interrupted) return;
                dialogTicket = null;
                // 同线重载仍欠用户一次展示；切线后不得把旧窗口内容塞进新 pending。
                if (pendingNotice == null && current(activity, line, epoch, shownGeneration)) {
                    pendingNotice = content; pendingLine = line;
                    pendingEpoch = epoch; pendingGeneration = shownGeneration;
                }
            }
        });
        if (ticket == null) return false;
        dialogTicket = ticket;
        try {
            // 公告可关（点外面/返回 = 本条看过但没点按钮，下次还是这条 id 会再弹一次）。
            AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(title).setMessage(body).setCancelable(true)
                .setPositiveButton(R.string.notice_dismiss, (d, which) -> {
                    if (DialogCoordinator.owns(ticket) && dialogTicket == ticket) confirm.run();
                    // 只在真正 dismiss 时释放，快速连点不能让下一框叠在还未关闭的旧窗口上。
                })
                .create();
            dialog.setOnDismissListener(d -> {
                if (dialogTicket != ticket || !DialogCoordinator.owns(ticket)) return;
                dialogTicket = null;
                DialogCoordinator.release(ticket);
            });
            DialogCoordinator.attach(ticket, dialog);
            dialog.show();
            return true;
        } catch (RuntimeException unavailable) {
            if (dialogTicket == ticket) dialogTicket = null;
            DialogCoordinator.failed(ticket);
            Log.w(TAG, "notice dialog unavailable");
            return false;
        }
    }

    // ---------------- 记账 ----------------

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    private static boolean noticeSeen(Context c, JSONObject notice) {
        String id = text(notice, "id");
        if (id.isEmpty()) return false;   // 没 id 的公告无法去重，每次都弹（运维应补 id）
        return id.equals(sp(c).getString(K_NOTICE_SEEN, ""));
    }

    static void markNoticeSeen(Context c, String id) {
        if (id == null || id.trim().isEmpty()) return;
        sp(c).edit().putString(K_NOTICE_SEEN, id.trim()).apply();
    }

    /** 测试与"重新显示"入口用：清掉公告记账。 */
    static void resetAll(Context c) {
        sp(c).edit().remove(K_NOTICE_SEEN).apply();
    }

    private static String text(JSONObject j, String key) {
        Object v = j == null ? null : j.opt(key);
        return v instanceof String ? ((String) v).trim() : "";
    }

    // ---------------- 拉取 ----------------

    /** 保留公告原来的 raw → jsDelivr 顺序；CF 只补在末尾，不套用产物竞速表。 */
    private static String fetch() throws Exception { return fetch(null); }

    private static String fetch(AppLog.Scope scope) throws Exception { return fetch("github", scope); }

    private static String fetch(String line, AppLog.Scope scope) throws Exception {
        return fetch(line, scope, null);
    }

    private static synchronized boolean current(FetchRequest request) {
        return inFlight == request && current(request.app, request.line, request.epoch, request.generation);
    }

    /** 自动跳转会绕过 CF 单线路边界；逐跳校验并收连接，沿用源策略的五跳上限。 */
    private static RemoteSources.Response openNoticeConnection(String url, boolean cfOnly,
            AppLog.Request observation, FetchRequest request) throws Exception {
        java.util.Set<String> visited = new java.util.HashSet<>();
        String target = url;
        for (int hops = 0; ; hops++) {
            if (request != null && !current(request)) throw new IllegalStateException("stale notices request");
            if (!visited.add(target)) throw new IllegalStateException("notice redirect loop");
            HttpURLConnection connection = observation == null
                    ? NetworkHttp.open(new URL(target), "notices")
                    : (HttpURLConnection) new URL(target).openConnection();
            boolean keep = false;
            try {
                connection.setConnectTimeout(CONNECT_TIMEOUT);
                connection.setReadTimeout(READ_TIMEOUT);
                connection.setRequestProperty("Accept", "application/json");
                connection.setInstanceFollowRedirects(false);
                if (observation != null) observation.sent();
                int code = connection.getResponseCode();
                // 公告沿用同一个响应观测，正文失败仍保留这一跳的真实 HTTP 状态。
                RemoteSources.logHeaders(observation, code);
                if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) {
                    keep = true;
                    return new RemoteSources.Response(connection, code);
                }
                if (hops >= 5) throw new IllegalStateException("too many notice redirects");
                target = RemoteSources.redirectTarget(target, connection.getHeaderField("Location"), cfOnly);
            } finally {
                if (!keep) connection.disconnect();
            }
        }
    }

    private static String fetch(String line, AppLog.Scope scope, FetchRequest request) throws Exception {
        String cf = RemoteSources.sourceUrl("cf", 0, WebCache.LOGICAL_ORIGIN, "app/notices.json");
        // CF 是用户显式选择的线路：失败就静默重试，绝不偷偷读另一站的公告。
        String[] urls = "cf".equals(line) ? new String[] { cf }
            : new String[] { URL_PRIMARY, URL_FALLBACK, cf };
        Exception last = null;
        for (String url : urls) {
            // 换线后旧请求只收尾，不再发后续兜底，避免与新线抢带宽。
            if (request != null && !current(request)) throw new IllegalStateException("stale notices request");
            HttpURLConnection conn = null;
            AppLog.Request observation = RemoteSources.startLog(scope, "notices manifest", "GET", url, null);
            boolean finished = false;
            try {
                RemoteSources.Response response = openNoticeConnection(url, "cf".equals(line), observation, request);
                conn = response.connection;
                int code = response.code;
                if (code != 200) {
                    RemoteSources.finishLog(observation, code, "HTTP " + code, false, 0, false);
                    finished = true;
                    throw new IllegalStateException("HTTP " + code);
                }
                String text;
                int bytes;
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    // 公告清单是几百字节的东西；上限只是防止对端返回奇怪的巨物。
                    while ((n = in.read(buf)) > 0) {
                        if (out.size() + n > 64 * 1024) throw new IllegalStateException("too large");
                        out.write(buf, 0, n);
                    }
                    bytes = out.size();
                    text = out.toString(StandardCharsets.UTF_8.name());
                }
                RemoteSources.finishLog(observation, code, "", true, bytes, false);
                finished = true;
                return text;
            } catch (Exception e) {
                if (!finished) RemoteSources.failLog(observation, e);
                last = e;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw last == null ? new IllegalStateException("no source") : last;
    }
}
