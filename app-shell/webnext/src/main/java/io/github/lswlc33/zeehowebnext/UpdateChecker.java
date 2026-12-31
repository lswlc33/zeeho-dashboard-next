package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import io.github.lswlc33.zeehocoui.updates.CiReleaseCandidate;
import io.github.lswlc33.zeehocoui.updates.CiReleasePolicy;
import io.github.lswlc33.zeehocoui.updates.CiUpdatePlatform;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.widget.Button;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Repository manifests keep their routes; CI prereleases use the fixed Android release feed. */
public final class UpdateChecker {
    private static final String TAG = "ZeehoWebNext";
    private static final String PROD_ROOT = "https://lswlc33.github.io/zeeho-3d-models/";
    private static final String CF_ROOT = "https://zhb.xn--fiqz59cpva341l.top/";
    static final String MANIFEST_REL = "app/version3.json";
    static final String APK_REL = "app/zhbnext.apk";
    private static final String MIME_APK = "application/vnd.android.package-archive";
    private static final int MAX_MANIFEST = 64 * 1024;
    private static final int MAX_CI_PAGE = 2 * 1024 * 1024, MAX_CI_PAGES = 10, CI_PAGE_SIZE = 100;
    private static final String OFFICIAL_PACKAGE = "io.github.lswlc33.zeehocoui", CI_SOURCE = "ci";
    static final long MAX_APK_BYTES = 30L * 1024 * 1024;
    private static final long CHECK_TTL_MS = 30 * 60_000L;
    private static final long BG_CHECK_INTERVAL_MS = 30 * 60_000L;
    private static final String SP = "webnext", K_BG_CHECK_AT = "update_bg_check_at";
    private static final Object STATE_LOCK = new Object();
    private static final Object SOFTWARE_LINE_LOCK = new Object();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final AtomicInteger downloadGeneration = new AtomicInteger();
    private static volatile RequestToken automatic, manual;
    private static volatile DownloadToken activeDownload, pendingInstall;
    private static volatile boolean downloading;
    private static volatile Metadata latestMetadata;
    private static volatile long checkedAt;
    private static volatile String lastState = "idle", lastKnownName = "", manualResult = "";
    private static volatile long lastKnownCode;
    private static int manualState;
    private static volatile File pendingApk;
    private static PendingDialog pendingRemote;
    private static PendingError pendingError;
    private static DialogCoordinator.Ticket dialogTicket;
    private static AlertDialog dialogWindow;
    private static ProgressDialog downloadWindow;
    private static Activity nativeManualHost;
    private static Metadata nativeRemote;
    private static PendingError nativeError;

    private UpdateChecker() { }

    /** 软件与网页使用同一个产物线路键；这不是账号 API 的 transport。 */
    static boolean isCiChannel() { return "ci".equals(BuildConfig.UPDATE_CHANNEL); }
    public static String softwareLine(Context context) { return isCiChannel() ? CI_SOURCE : WebCache.panelLine(context); }

    /** Both native update surfaces use the same validated APK route; the manifest line stays independent. */
    static String preferredApkSource(Context context) {
        if (isCiChannel()) return CI_SOURCE;
        String source = context.getApplicationContext().getSharedPreferences("coui_update", Context.MODE_PRIVATE)
            .getString("apk_source", "cf");
        return RemoteSources.apkSourceIndex(source) >= 0 ? source : "cf";
    }

    static boolean setPreferredApkSource(Context context, String sourceId) {
        if (isCiChannel()) return false;
        if (RemoteSources.apkSourceIndex(sourceId) < 0) return false;
        context.getApplicationContext().getSharedPreferences("coui_update", Context.MODE_PRIVATE)
            .edit().putString("apk_source", sourceId).apply();
        return true;
    }

    /**
     * 必须由宿主 worker 调用；返回 true 才可刷新线路选择。只接受稳定 id，不接受 URL。
     * 不持有 STATE_LOCK 做磁盘提交，避免 UI 检查/弹窗被偏好落盘堵住。
     * 这里只改共享选择和更新票据，不触碰网页快照、导航或账号资源。
     */
    public static boolean setSoftwareLine(Activity activity, String line) {
        if (isCiChannel() || activity == null || Looper.myLooper() == Looper.getMainLooper()
                || !("github".equals(line) || "cf".equals(line))) return false;
        Context app = activity.getApplicationContext();
        synchronized (SOFTWARE_LINE_LOCK) {
            SharedPreferences sp = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
            String previous = softwareLine(app);
            if (line.equals(previous)) return true;
            if (!sp.edit().putString(WebCache.K_PANEL_LINE, line).commit()) {
                // commit 失败也可能先改进程内值，恢复原选择，不能给 UI 假成功。
                sp.edit().putString(WebCache.K_PANEL_LINE, previous).apply();
                return false;
            }
            RemoteSources.lineChanged();
            lineChanged(app);
            return true;
        }
    }

    /** 只含版本与捕获的线路身份；旧清单里的 GitHub url 不参与地址选择。 */
    static final class Metadata {
        final long code, epoch;
        final String name, notes, line;
        final CiReleaseCandidate ci;
        String sha256 = "";
        long bytes;
        Metadata(long code, String name, String notes, String line, long epoch) {
            this(code, name, notes, line, epoch, null);
        }
        private Metadata(long code, String name, String notes, String line, long epoch, CiReleaseCandidate ci) {
            this.code = code; this.name = name; this.notes = notes; this.line = line; this.epoch = epoch; this.ci = ci;
        }
        static Metadata parse(String body, String line, long epoch) throws Exception {
            return parse(body, line, epoch, BuildConfig.APPLICATION_ID, false);
        }
        private static Metadata parse(String body, String line, long epoch, String expectedPackage, boolean requirePackage) throws Exception {
            JSONObject json = new JSONObject(body);
            Object value = json.opt("versionCode");
            String text = String.valueOf(value);
            if (!text.matches("[1-9][0-9]*")) throw new IOException("invalid versionCode");
            long code = Long.parseLong(text);
            if (code > 2_100_000_000L) throw new IOException("versionCode too large");
            Object name = json.opt("versionName");
            if (!(name instanceof String) || ((String) name).trim().isEmpty() || ((String) name).length() > 128)
                throw new IOException("invalid versionName");
            Object notes = json.opt("notes");
            if (notes != null && notes != JSONObject.NULL && !(notes instanceof String)) throw new IOException("invalid notes");
            if ((requirePackage || json.has("packageName")) && !expectedPackage.equals(json.optString("packageName")))
                throw new IOException("wrong update package");
            Metadata result = new Metadata(code, (String) name, notes instanceof String ? (String) notes : "", line, epoch);
            if (json.has("sha256")) {
                Object hash = json.opt("sha256");
                if (!(hash instanceof String) || !((String) hash).matches("[0-9a-f]{64}")) throw new IOException("invalid sha256");
                result.sha256 = (String) hash;
            }
            if (json.has("size")) {
                String size = String.valueOf(json.opt("size"));
                if (!size.matches("[1-9][0-9]*")) throw new IOException("invalid APK size");
                result.bytes = Long.parseLong(size);
                if (result.bytes > MAX_APK_BYTES) throw new IOException("APK size exceeds limit");
            }
            return result;
        }
        boolean current(Context c) { return epoch == RemoteSources.lineEpoch() && line.equals(softwareLine(c)); }
    }

    private static class RequestToken {
        final Context context;
        final Activity host;
        final String line;
        final long epoch;
        final AtomicBoolean cancelled = new AtomicBoolean();
        final HttpURLConnection[] manifestConnections = new HttpURLConnection[1];
        volatile Thread thread;
        volatile HttpURLConnection connection;
        RequestToken(Context c) {
            context = c.getApplicationContext(); host = c instanceof Activity ? (Activity) c : null;
            line = softwareLine(c); epoch = RemoteSources.lineEpoch();
        }
        boolean current() {
            return !cancelled.get() && epoch == RemoteSources.lineEpoch() && line.equals(softwareLine(context));
        }
        void check() throws IOException { if (!current() || Thread.currentThread().isInterrupted()) throw new IOException("cancelled"); }
        synchronized void bind(HttpURLConnection c) throws IOException {
            connection = c; if (!current()) { c.disconnect(); throw new IOException("cancelled"); }
        }
        void cancel() {
            cancelled.set(true);
            HttpURLConnection c = connection; if (c != null) c.disconnect();
            Thread t = thread; if (t != null) t.interrupt();
            synchronized (manifestConnections) {
                for (HttpURLConnection manifest : manifestConnections) if (manifest != null) manifest.disconnect();
            }
        }
    }
    private static final class DownloadToken extends RequestToken {
        final int generation;
        final Metadata metadata;
        final String sourceId, url;
        final File apk;
        volatile Uri installUri;
        volatile boolean handedOff;
        volatile long progressBytes, totalBytes;
        DownloadToken(Activity host, Metadata metadata, String sourceId, String url) {
            super(host); this.metadata = metadata; this.sourceId = sourceId; this.url = url;
            generation = downloadGeneration.incrementAndGet();
            apk = new File(new File(host.getCacheDir(), "update"), "v" + metadata.code + "-" + UUID.randomUUID() + ".apk");
        }
        @Override boolean current() { return super.current() && generation == downloadGeneration.get() && metadata.current(context); }
        boolean cancelled() { return !current() || Thread.currentThread().isInterrupted(); }
    }

    // 旧网页桥可继续调用；不读取旧认证偏好，也不再提供认证例外弹窗。
    static void prepareTrust(Context c) { }
    static boolean resignedExceptionEnabled(Context c) { return false; }
    static void requestResignedException(Activity host, boolean enabled) { }
    static void maybeProbe(Context c) { }
    static void abortProbe() { }
    static boolean dialogShowing() { return dialogTicket != null && DialogCoordinator.owns(dialogTicket); }
    static boolean downloadInProgress() { return downloading; }

    /** PanelLine.ready 提交新线路后调用；旧回调只能结束自己的工作，不能填入新线路槽位。 */
    static void lineChanged(Context c) {
        final AlertDialog oldDialog;
        final ProgressDialog oldDownload;
        final DialogCoordinator.Ticket oldTicket;
        synchronized (STATE_LOCK) {
            // 全局 epoch 已由 WebCache 提交/回滚推进；这里只作废更新自己的票据。
            if (automatic != null) automatic.cancel();
            if (manual != null) manual.cancel();
            if (activeDownload != null) activeDownload.cancel();
            if (pendingInstall != null) pendingInstall.cancel();
            automatic = null; manual = null; activeDownload = null; pendingInstall = null;
            downloadGeneration.incrementAndGet(); downloading = false; pendingApk = null;
            checkedAt = 0; latestMetadata = null; lastKnownCode = 0; lastKnownName = ""; lastState = "idle";
            nativeManualHost = null; nativeRemote = null; nativeError = null;
            manualState = 0; manualResult = ""; pendingRemote = null; pendingError = null;
            oldDialog = dialogWindow; oldDownload = downloadWindow; oldTicket = dialogTicket;
            dialogTicket = null; dialogWindow = null; downloadWindow = null;
            c.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().remove(K_BG_CHECK_AT)
                .remove(K_BG_CHECK_AT + "_github").remove(K_BG_CHECK_AT + "_cf")
                .remove("update_mirror_pick").remove("update_mirror_probe_at").remove("update_download_pick").apply();
        }
        UI.post(() -> {
            if (oldDialog != null) try { oldDialog.dismiss(); } catch (RuntimeException ignored) { }
            if (oldDownload != null) try { oldDownload.dismiss(); } catch (RuntimeException ignored) { }
            DialogCoordinator.release(oldTicket); DialogCoordinator.wake();
        });
    }
    static void onHostDestroyed(Activity host) {
        synchronized (STATE_LOCK) {
            if (nativeManualHost == host) { nativeManualHost = null; nativeRemote = null; nativeError = null; }
            if (manual != null && manual.host == host) { manual.cancel(); manual = null; manualState = 0; manualResult = ""; }
            if (activeDownload != null && activeDownload.host == host) activeDownload.cancel();
            if (pendingInstall != null && pendingInstall.host == host && !pendingInstall.handedOff) {
                pendingInstall.cancel(); pendingInstall = null; pendingApk = null;
            }
        }
    }
    private static String root(String line) { return "cf".equals(line) ? CF_ROOT : PROD_ROOT; }
    static boolean manifestValid(String body) {
        try { Metadata.parse(body, "github", 0); return true; } catch (Exception invalid) { return false; }
    }
    private static Metadata fetchMetadata(RequestToken token, String override) throws Exception {
        token.check();
        if (isCiChannel()) return fetchCiMetadata(token);
        if (override != null && !RemoteSources.manifestOverrideAllowed(token.line, override)) throw new IOException("invalid manifest source");
        String body = override == null
            ? RemoteSources.fetchTextRace(token.line, root(token.line), MANIFEST_REL, MAX_MANIFEST, UpdateChecker::manifestValid, token.manifestConnections)
            : RemoteSources.fetchTextOnce(override, MAX_MANIFEST, 15000, null, token.manifestConnections, 0, "cf".equals(token.line));
        token.check(); return Metadata.parse(body, token.line, token.epoch);
    }
    /** Fixed API, bounded pages, no mirror fallback and no redirects for release metadata. */
    private static Metadata fetchCiMetadata(RequestToken token) throws Exception {
        CiReleaseCandidate best = null;
        for (int page = 1; page <= MAX_CI_PAGES; page++) {
            token.check();
            String body = fetchCiPage(token, page);
            CiReleaseCandidate candidate = CiReleasePolicy.INSTANCE.select(body, CiUpdatePlatform.ANDROID);
            // A malformed envelope fails the entire check, including any earlier candidate.
            int count = new JSONArray(body).length();
            if (count > CI_PAGE_SIZE) throw new IOException("invalid CI page size");
            if (candidate != null && (best == null || CiReleasePolicy.INSTANCE.isNewer(candidate,
                    best.getVersionCode(), best.getRunId(), best.getRunAttempt()))) best = candidate;
            if (count < CI_PAGE_SIZE) break;
        }
        token.check();
        if (best == null) return new Metadata(currentVersionCode(token.context), versionName(token.context), "", token.line, token.epoch);
        if (best.getVersionCode() <= 0 || best.getVersionCode() > 2_100_000_000L || best.getSizeBytes() <= 0
                || best.getSizeBytes() > MAX_APK_BYTES || !best.getSha256().matches("[0-9a-f]{64}"))
            throw new IOException("invalid CI APK metadata");
        Metadata metadata = new Metadata(best.getVersionCode(), best.getVersionName(), best.getNotes(), token.line, token.epoch, best);
        metadata.sha256 = best.getSha256(); metadata.bytes = best.getSizeBytes();
        return metadata;
    }
    private static String fetchCiPage(RequestToken token, int page) throws Exception {
        token.check();
        HttpURLConnection connection = NetworkHttp.open(new URL(CiReleasePolicy.API_URL + "?per_page=" + CI_PAGE_SIZE + "&page=" + page), "app_update");
        try {
            token.bind(connection);
            connection.setConnectTimeout(15000); connection.setReadTimeout(15000); connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            connection.setRequestProperty("User-Agent", "ZeehoWebNext/" + BuildConfig.VERSION_NAME);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Cache-Control", "no-cache");
            token.check();
            if (connection.getResponseCode() != 200) throw new IOException("CI release HTTP failure");
            if (connection.getContentLengthLong() > MAX_CI_PAGE) throw new IOException("CI page too large");
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[8192];
                while (true) {
                    token.check(); int count = input.read(buffer); token.check();
                    if (count < 0) break;
                    if (output.size() + count > MAX_CI_PAGE) throw new IOException("CI page too large");
                    output.write(buffer, 0, count);
                }
            }
            token.check();
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(output.toByteArray())).toString();
        } finally { connection.disconnect(); }
    }
    private static boolean newer(Metadata metadata, Context context) {
        if (isCiChannel()) return metadata.ci != null && CiReleasePolicy.INSTANCE.isNewer(metadata.ci,
            currentVersionCode(context), BuildConfig.CI_RUN_ID, BuildConfig.CI_RUN_ATTEMPT);
        return metadata.code > currentVersionCode(context);
    }
    private static int compare(Metadata a, Metadata b) {
        int order = Long.compare(a.code, b.code);
        if (order != 0 || a.ci == null || b.ci == null) return order;
        order = Long.compare(a.ci.getRunId(), b.ci.getRunId());
        return order != 0 ? order : Integer.compare(a.ci.getRunAttempt(), b.ci.getRunAttempt());
    }
    static String releasePage(Metadata metadata) { return metadata == null || metadata.ci == null ? "" : metadata.ci.getReleaseUrl(); }
    private static boolean fresh() {
        Metadata m = latestMetadata;
        return m != null && m.epoch == RemoteSources.lineEpoch() && checkedAt > 0 && System.currentTimeMillis() - checkedAt < CHECK_TTL_MS;
    }
    static void check(Activity activity) {
        synchronized (STATE_LOCK) {
            if (fresh() || automatic != null) return;
            RequestToken token = new RequestToken(activity); automatic = token; lastState = "checking";
            runCheck(token, null);
        }
    }
    private static void runCheck(RequestToken token, String override) {
        token.thread = new Thread(() -> {
            AppLog.Scope scope = RemoteSources.logScope(token.context, "app-update-check");
            String outcome = "end";
            try {
                cleanupCache(token.context);
                Metadata metadata = fetchMetadata(token, override);
                synchronized (STATE_LOCK) {
                    if (automatic != token || !token.current()) return;
                    publish(metadata, token.context);
                    if (newer(metadata, token.context)) {
                        pendingRemote = new PendingDialog(metadata); UI.post(DialogCoordinator::wake);
                    }
                }
            } catch (Exception failure) {
                outcome = "failed";
                synchronized (STATE_LOCK) {
                    if (automatic == token && token.current()) { lastState = "idle"; Log.w(TAG, "update check failed"); }
                }
            } finally {
                RemoteSources.event(scope, "background", "app update check", "end", "failed".equals(outcome) ? "err" : "info", "outcome=" + outcome);
                synchronized (STATE_LOCK) { if (automatic == token) automatic = null; }
            }
        }, "zeeho-update-check"); token.thread.start();
    }
    private static void publish(Metadata metadata, Context c) {
        latestMetadata = metadata; checkedAt = System.currentTimeMillis();
        lastKnownCode = metadata.code; lastKnownName = metadata.name;
        lastState = newer(metadata, c) ? "update" : "latest";
    }
    static void backgroundTick(Context c) {
        if (AppState.foreground) return;
        synchronized (STATE_LOCK) {
            if (downloading || fresh() || automatic != null) return;
            RequestToken token = new RequestToken(c);
            SharedPreferences sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
            String key = K_BG_CHECK_AT + "_" + token.line;
            long now = System.currentTimeMillis();
            if (now - sp.getLong(key, 0) < BG_CHECK_INTERVAL_MS) return;
            if (!token.current()) return;
            sp.edit().putLong(key, now).apply();
            automatic = token; lastState = "checking"; runCheck(token, null);
        }
    }
    private static String query(Activity activity, RequestToken token) {
        JSONObject out = new JSONObject();
        try {
            Metadata metadata = fetchMetadata(token, null);
            synchronized (STATE_LOCK) {
                token.check();
                if (manual != token) throw new IOException("cancelled");
                publish(metadata, activity);
                out.put("ok", true).put("currentCode", currentVersionCode(activity)).put("currentName", versionName(activity))
                    .put("latestCode", metadata.code).put("latestName", metadata.name).put("notes", metadata.notes)
                    .put("hasUpdate", newer(metadata, activity)).put("line", metadata.line).put("epoch", metadata.epoch);
            }
        } catch (Exception failure) {
            try { out.put("ok", false).put("error", token.current() ? activity.getString(R.string.update_check_failed) : activity.getString(R.string.update_line_changed)); }
            catch (Exception ignored) { }
        }
        return out.toString();
    }
    /** 旧同步桥仍可读普通清单，但同样绑定入口捕获的线路。 */
    static String query(Activity activity) {
        RequestToken token = new RequestToken(activity);
        synchronized (STATE_LOCK) {
            if (manual != null) manual.cancel(); manual = token; manualState = 1; manualResult = "";
        }
        token.thread = Thread.currentThread();
        String result = query(activity, token);
        synchronized (STATE_LOCK) { if (manual == token) { manual = null; manualState = 0; } }
        return result;
    }
    /** COUI 卡片查询绑定原生宿主，后续下载和安装也不依赖已移除的网页 ready。 */
    static String queryNativeCard(Activity activity) {
        synchronized (STATE_LOCK) { nativeManualHost = activity; }
        return query(activity);
    }

    /**
     * Shared Profile reads the official manifest even from the isolated .test application.
     * Require the production package explicitly. Never publish installable metadata, reserve a
     * download ticket, enqueue a dialog, or hand a URL/APK to the shared UI from this entry.
     */
    private enum ProfileQueryReason {
        QUERY_CF, QUERY_GITHUB, QUERY_CI, MANIFEST_ACCEPTED, MANIFEST_REJECTED, QUERY_OK,
        CANCELLED, LINE_CHANGED, TLS_FAILURE, DNS_FAILURE, TIMEOUT, TRANSPORT_FAILURE,
        JSON_FAILURE, INTERNAL_FAILURE
    }

    private static void profileQueryDiagnostic(ProfileQueryReason reason) {
        if (BuildConfig.DEBUG) Log.w("COUI_UPDATE_PROFILE", reason.name());
    }

    private static ProfileQueryReason profileQueryFailure(Exception failure, RequestToken token, boolean rejected) {
        if (token.cancelled.get() || Thread.currentThread().isInterrupted()) return ProfileQueryReason.CANCELLED;
        if (!token.current()) return ProfileQueryReason.LINE_CHANGED;
        if (rejected) return ProfileQueryReason.MANIFEST_REJECTED;
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 5; depth++, cause = cause.getCause()) {
            if (cause instanceof javax.net.ssl.SSLException || cause instanceof java.security.cert.CertificateException)
                return ProfileQueryReason.TLS_FAILURE;
            if (cause instanceof java.net.UnknownHostException) return ProfileQueryReason.DNS_FAILURE;
            if (cause instanceof java.net.SocketTimeoutException) return ProfileQueryReason.TIMEOUT;
            if (cause instanceof org.json.JSONException) return ProfileQueryReason.JSON_FAILURE;
        }
        return failure instanceof IOException ? ProfileQueryReason.TRANSPORT_FAILURE : ProfileQueryReason.INTERNAL_FAILURE;
    }

    static String queryProfileCard(Activity activity) {
        final String officialPackage = "io.github.lswlc33.zeehocoui";
        RequestToken token = new RequestToken(activity);
        token.thread = Thread.currentThread();
        JSONObject out = new JSONObject();
        AtomicBoolean rejected = new AtomicBoolean();
        profileQueryDiagnostic(isCiChannel() ? ProfileQueryReason.QUERY_CI
            : "cf".equals(token.line) ? ProfileQueryReason.QUERY_CF : ProfileQueryReason.QUERY_GITHUB);
        try {
            token.check();
            final Metadata metadata;
            if (isCiChannel()) metadata = fetchCiMetadata(token);
            else {
                String body = RemoteSources.fetchTextRace(token.line, root(token.line), MANIFEST_REL, MAX_MANIFEST,
                    value -> {
                        try { Metadata.parse(value, token.line, token.epoch, officialPackage, true); return true; }
                        catch (Exception invalid) {
                            rejected.set(true);
                            profileQueryDiagnostic(ProfileQueryReason.MANIFEST_REJECTED);
                            return false;
                        }
                    }, token.manifestConnections);
                profileQueryDiagnostic(ProfileQueryReason.MANIFEST_ACCEPTED);
                token.check();
                metadata = Metadata.parse(body, token.line, token.epoch, officialPackage, true);
            }
            token.check();
            boolean samePackage = officialPackage.equals(activity.getPackageName());
            if (!isCiChannel() && samePackage) {
                synchronized (STATE_LOCK) {
                    profileCardMetadata = metadata;
                }
            }
            out.put("ok", true).put("currentCode", currentVersionCode(activity)).put("currentName", versionName(activity))
                .put("latestCode", metadata.code).put("latestName", metadata.name).put("notes", metadata.notes)
                .put("hasUpdate", newer(metadata, activity)).put("line", metadata.line).put("epoch", metadata.epoch)
                .put("packageName", officialPackage).put("samePackage", samePackage)
                .put("ciChannel", isCiChannel()).put("releasePage", releasePage(metadata));
            profileQueryDiagnostic(ProfileQueryReason.QUERY_OK);
        } catch (Exception failure) {
            ProfileQueryReason reason = profileQueryFailure(failure, token, rejected.get());
            profileQueryDiagnostic(reason);
            try { out.put("ok", false).put("reason", reason.name()); } catch (Exception ignored) { }
        }
        return out.toString();
    }

    /** 首页静默检测不抢手动查询的票据，也不进入原生更新弹窗队列。 */
    static Metadata queryStartupTip(Context context) {
        final RequestToken token;
        synchronized (SOFTWARE_LINE_LOCK) { token = new RequestToken(context.getApplicationContext()); }
        try {
            Metadata metadata = fetchMetadata(token, null);
            token.check();
            return newer(metadata, token.context) ? metadata : null;
        } catch (Exception unavailable) {
            return null;
        }
    }

    private static volatile Metadata profileCardMetadata;

    static Metadata composeLatest(Activity activity) {
        Metadata metadata = latestMetadata;
        return composeUpdateAvailable(activity, metadata) ? metadata : null;
    }

    static Metadata composeProfileCandidate(Activity activity) {
        if (isCiChannel() || activity == null || !OFFICIAL_PACKAGE.equals(activity.getPackageName())) return null;
        Metadata candidate = profileCardMetadata;
        if (composeUpdateAvailable(activity, candidate)) return candidate;
        return composeLatest(activity);
    }

    static boolean composeUpdateAvailable(Activity activity, Metadata metadata) {
        return metadata != null && alive(activity) && metadata.current(activity) && newer(metadata, activity)
            && (!isCiChannel() || OFFICIAL_PACKAGE.equals(activity.getPackageName()));
    }

    static boolean hasUpdateSource(Metadata metadata, String sourceId) {
        return isCiChannel() ? metadata != null && metadata.ci != null && CI_SOURCE.equals(sourceId)
            : RemoteSources.apkSourceIndex(sourceId) >= 0;
    }

    static void composeSelectSource(Activity activity, Metadata metadata, String sourceId, boolean copy) {
        if (!composeUpdateAvailable(activity, metadata) || downloading) return;
        if (!hasUpdateSource(metadata, sourceId)) return;
        String url = isCiChannel() ? metadata.ci.getAssetUrl()
            : RemoteSources.apkSourceUrl(metadata.line, sourceId, root(metadata.line), APK_REL);
        if (copy) copyDownloadLink(activity, url);
        else download(activity, metadata, sourceId, url, null);
    }

    static int composeStartCardDownload(Activity activity, Metadata metadata, String sourceId) {
        synchronized (STATE_LOCK) {
            if (downloading) return 0;
            composeSelectSource(activity, metadata, sourceId, false);
            return composeDownloadGeneration(activity);
        }
    }

    // -2 未下载；-1 未知总长度或正在准备。只投影当前宿主的票据。
    static float composeDownloadProgress(Activity activity) {
        DownloadToken token = activeDownload;
        if (token == null || token.host != activity || !token.current()) return -2f;
        long total = token.totalBytes;
        return total > 0 ? Math.min(1f, (float) token.progressBytes / total) : -1f;
    }

    static void composeCancelDownload(Activity activity) {
        DownloadToken token = activeDownload;
        if (token != null && token.host == activity) token.cancel();
    }

    static int composeDownloadGeneration(Activity activity) {
        synchronized (STATE_LOCK) {
            DownloadToken token = activeDownload;
            return token != null && token.host == activity ? token.generation : 0;
        }
    }

    static PendingError composeDownloadFailure(Activity activity) {
        synchronized (STATE_LOCK) {
            if (nativeManualHost != activity || nativeError == null) return null;
            PendingError failure = nativeError;
            nativeError = null;
            return failure.metadata.current(activity) &&
                (failure.generation == 0 || failure.generation == downloadGeneration.get()) ? failure : null;
        }
    }

    static String composeDownloadError(Activity activity) {
        PendingError failure = composeDownloadFailure(activity);
        return failure == null ? "" : failure.error;
    }

    /** 原生手动检查复用普通 query，异步结果只属于发起窗口，不放开公告/pageReady。 */
    public static void checkNative(Activity activity) {
        if (!alive(activity)) return;
        final RequestToken token = new RequestToken(activity);
        synchronized (STATE_LOCK) {
            if (downloading) return;
            if (manual != null) manual.cancel();
            manual = token; manualState = 1; manualResult = "";
            nativeManualHost = activity; nativeRemote = null; nativeError = null;
        }
        token.thread = new Thread(() -> {
            String result = query(activity, token);
            UI.post(() -> {
                synchronized (STATE_LOCK) {
                    if (manual != token || !token.current() || nativeManualHost != activity || !alive(activity)) return;
                    manual = null; manualState = 0;
                    try {
                        JSONObject json = new JSONObject(result);
                        if (!json.optBoolean("ok")) { toast(activity, activity.getString(R.string.update_check_failed)); return; }
                        if (!json.optBoolean("hasUpdate")) { toast(activity, activity.getString(R.string.update_no_update)); return; }
                        nativeRemote = latestMetadata;
                    } catch (Exception invalid) { toast(activity, activity.getString(R.string.update_check_failed)); return; }
                }
                DialogCoordinator.wake();
            });
        }, "zeeho-native-update-query");
        token.thread.start();
    }
    static void flushNativeDialog(Activity activity) {
        if (nativeManualHost != activity || !alive(activity) || downloading) return;
        PendingError error = nativeError;
        if (error != null) {
            if (activity instanceof CouiMainActivity) return;
            if (!error.metadata.current(activity)) nativeError = null;
            else if (showError(activity, error)) nativeError = null;
            return;
        }
        Metadata metadata = nativeRemote;
        // COUI 的自动入口只由爱车顶部提示承接，后台结果不能在其他标签弹窗。
        PendingDialog background = metadata == null && !(activity instanceof CouiMainActivity) ? pendingRemote : null;
        if (metadata == null && background != null) metadata = background.metadata;
        if (metadata == null) return;
        if (!metadata.current(activity) || !newer(metadata, activity)) {
            if (nativeRemote == metadata) nativeRemote = null;
            if (background != null && pendingRemote == background) pendingRemote = null;
            return;
        }
        // 后台结果仍留在原槽，只有原生窗口成功显示才消费；忙碌/暂停/建窗失败不会丢失。
        if (showDialog(activity, metadata)) {
            if (nativeRemote == metadata) nativeRemote = null;
            PendingDialog pending = pendingRemote;
            if (pending != null && pending.metadata.epoch == metadata.epoch && pending.metadata.line.equals(metadata.line)
                    && compare(pending.metadata, metadata) <= 0 && pendingRemote == pending) pendingRemote = null;
        }
    }
    private static DialogCoordinator.Ticket acquireUpdate(Activity activity, String kind, DialogCoordinator.Interrupted interrupted) {
        return nativeManualHost == activity ? DialogCoordinator.acquireWithoutPage(activity, kind, interrupted)
            : DialogCoordinator.acquire(activity, kind, interrupted);
    }

    static void beginQuery(Activity activity) {
        synchronized (STATE_LOCK) {
            if (manualState == 1) return;
            RequestToken token = new RequestToken(activity); manual = token; manualState = 1; manualResult = "";
            token.thread = new Thread(() -> {
                String result = query(activity, token);
                synchronized (STATE_LOCK) {
                    if (manual != token || !token.current()) return;
                    manualResult = result; manualState = 2;
                }
            }, "zeeho-manual-query"); token.thread.start();
        }
    }
    static String pollQuery() {
        synchronized (STATE_LOCK) {
            JSONObject out = new JSONObject();
            try {
                boolean done = manualState == 2 && manual != null && manual.current();
                out.put("done", done);
                if (done) { out.put("json", manualResult); manual = null; manualState = 0; manualResult = ""; }
            } catch (Exception ignored) { }
            return out.toString();
        }
    }
    /** 兼容网页入口与恢复页一致：先看更新说明，再明确选择来源与操作。 */
    static void downloadLatest(Activity activity) {
        final Metadata metadata = latestMetadata;
        activity.runOnUiThread(() -> {
            if (metadata == null || !metadata.current(activity)) { beginQuery(activity); toast(activity, activity.getString(R.string.update_check_first)); return; }
            if (!newer(metadata, activity)) { toast(activity, activity.getString(R.string.update_no_update)); return; }
            showDialog(activity, metadata);
        });
    }
    static String sourcesJson(Context c) {
        RequestToken token = new RequestToken(c); JSONArray items = new JSONArray();
        try {
            if (isCiChannel()) return new JSONObject().put("line", token.line).put("epoch", token.epoch).put("sources", items).toString();
            for (int i = 0; i < RemoteSources.apkSourceCount(); i++) items.put(new JSONObject()
                .put("id", RemoteSources.apkSourceId(i)).put("name", RemoteSources.apkSourceName(i)));
            return new JSONObject().put("line", token.line).put("epoch", token.epoch).put("sources", items).toString();
        } catch (Exception ignored) { return "{}"; }
    }
    private static int sourceIndex(String line, String id) {
        for (int i = 0; i < RemoteSources.count(line); i++) if (RemoteSources.sourceId(line, i).equals(id)) return i;
        return -1;
    }
    static void markPageReady(Activity activity) { DialogCoordinator.markPageReady(activity); }
    static final class PendingDialog {
        final Metadata metadata;
        PendingDialog(Metadata metadata) { this.metadata = metadata; }
    }
    static final class PendingError {
        final Metadata metadata;
        final String error;
        final int generation;
        PendingError(Metadata metadata, String error) { this(metadata, error, 0); }
        PendingError(Metadata metadata, String error, int generation) {
            this.metadata = metadata; this.error = error; this.generation = generation;
        }
    }
    /** 保留旧调用形状；地址参数不可信，下载始终按捕获线路和 sourceId 拼出。 */
    static void queueDialog(Context c, String name, long code, String url, String notes) {
        if (isCiChannel()) return;
        synchronized (STATE_LOCK) {
            Metadata metadata = new Metadata(code, name, notes, WebCache.panelLine(c), RemoteSources.lineEpoch());
            pendingRemote = new PendingDialog(metadata);
        }
        DialogCoordinator.wake();
    }
    static void flushPendingDialog(Activity activity) {
        // COUI 没有网页 ready，只认当前绑定的原生窗口；公告仍保留原来的网页门禁。
        if (activity instanceof CouiMainActivity && alive(activity) && DialogCoordinator.showingHost(activity)) {
            synchronized (STATE_LOCK) { nativeManualHost = activity; }
        }
        if (nativeManualHost == activity) { flushNativeDialog(activity); return; }
        if (!DialogCoordinator.available(activity) || downloading) return;
        PendingError error = pendingError;
        if (error != null) {
            if (!error.metadata.current(activity)) { if (pendingError == error) pendingError = null; }
            else if (showError(activity, error) && pendingError == error) pendingError = null;
            return;
        }
        PendingDialog pending = pendingRemote;
        if (pending == null) return;
        if (!pending.metadata.current(activity) || !newer(pending.metadata, activity)) { if (pendingRemote == pending) pendingRemote = null; return; }
        if (showDialog(activity, pending.metadata) && pendingRemote == pending) pendingRemote = null;
    }
    private static boolean showDialog(Activity activity, Metadata metadata) {
        if (!composeUpdateAvailable(activity, metadata) || downloading) return false;
        PendingDialog content = new PendingDialog(metadata);
        final boolean nativeFlow = nativeManualHost == activity;
        DialogCoordinator.Ticket ticket = acquireUpdate(activity, "update", interrupted -> {
            if (dialogTicket != interrupted) return;
            dialogTicket = null; dialogWindow = null;
            if (metadata.current(activity)) {
                if (nativeFlow) { if (nativeManualHost == activity && alive(activity)) nativeRemote = metadata; }
                else if (pendingRemote == null) pendingRemote = content;
            }
        });
        if (ticket == null) return false;
        dialogTicket = ticket;
        try {
            String message = activity.getString(R.string.update_message, versionName(activity) + " (" + currentVersionCode(activity) + ")",
                metadata.name + " (" + metadata.code + ")", metadata.notes.isEmpty() ? activity.getString(R.string.update_no_notes) : metadata.notes);
            AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.update_title, metadata.name)).setMessage(message)
                .setPositiveButton(R.string.update_action_download, (d, which) -> {
                    if (((AlertDialog) d).isShowing()) showSourcePicker(activity, metadata, ticket);
                })
                .setNegativeButton(android.R.string.cancel, null).create();
            attachWindow(ticket, dialog); dialog.show();
            emphasizeDownloadAction(dialog);
            return true;
        } catch (RuntimeException unavailable) { failedWindow(ticket); return false; }
    }
    /** 下载与复制共用单选窗口；点行只选择，执行时仍校验当前窗口和线路。 */
    private static void showSourcePicker(Activity activity, Metadata metadata, DialogCoordinator.Ticket parent) {
        if (!composeUpdateAvailable(activity, metadata) || downloading) return;
        if (isCiChannel()) { download(activity, metadata, CI_SOURCE, metadata.ci.getAssetUrl(), parent); return; }
        DialogCoordinator.Interrupted interrupted = ticket -> { if (dialogTicket == ticket) { dialogTicket = null; dialogWindow = null; } };
        DialogCoordinator.Ticket child = DialogCoordinator.transfer(activity, parent, "update-source", interrupted);
        if (child == null) return;
        dialogTicket = child;
        try {
            int n = RemoteSources.apkSourceCount();
            String[] names = new String[n];
            for (int i = 0; i < n; i++) names[i] = RemoteSources.apkSourceName(i);
            int[] selection = {-1};
            DialogInterface.OnClickListener act = (d, which) -> {
                if (selection[0] < 0 || !canUseSourcePicker(activity, metadata, child, (AlertDialog) d)) return;
                int index = selection[0];
                String id = RemoteSources.apkSourceId(index);
                String url = RemoteSources.apkSourceUrl(metadata.line, id, root(metadata.line), APK_REL);
                if (which == DialogInterface.BUTTON_NEGATIVE) {
                    // 系统的 onDismiss 是异步回调；先消费票据，避免排队的旧点击重复复制。
                    DialogCoordinator.release(child);
                    d.dismiss();
                    copyDownloadLink(activity, url);
                } else {
                    download(activity, metadata, id, url, child);
                }
            };
            AlertDialog picker = new AlertDialog.Builder(activity).setTitle(R.string.update_copy_link_pick)
                .setSingleChoiceItems(names, -1, (d, which) -> {
                    if (!canUseSourcePicker(activity, metadata, child, (AlertDialog) d) || which < 0 || which >= n) return;
                    selection[0] = which;
                    setSourceActionsEnabled((AlertDialog) d, true);
                })
                .setNegativeButton(R.string.update_action_copy, act)
                .setPositiveButton(R.string.update_action_download, act).create();
            attachWindow(child, picker); picker.show();
            setSourceActionsEnabled(picker, false);
            emphasizeDownloadAction(picker);
        } catch (RuntimeException unavailable) { failedWindow(child); }
    }

    private static boolean canUseSourcePicker(Activity activity, Metadata metadata, DialogCoordinator.Ticket ticket, AlertDialog picker) {
        return picker.isShowing() && DialogCoordinator.owns(ticket) && DialogCoordinator.isResumed()
            && !downloading && composeUpdateAvailable(activity, metadata);
    }

    private static void setSourceActionsEnabled(AlertDialog dialog, boolean enabled) {
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setEnabled(enabled);
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(enabled);
    }

    /** 恢复页使用系统弹窗，在主题原有的强调色上加粗主操作。 */
    private static void emphasizeDownloadAction(AlertDialog dialog) {
        Button button = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        button.setTypeface(button.getTypeface(), Typeface.BOLD);
    }
    private static void attachWindow(DialogCoordinator.Ticket ticket, AlertDialog dialog) {
        dialogWindow = dialog;
        dialog.setOnDismissListener(d -> {
            if (dialogTicket == ticket) { dialogTicket = null; dialogWindow = null; }
            DialogCoordinator.release(ticket);
        });
        DialogCoordinator.attach(ticket, dialog);
    }
    private static void failedWindow(DialogCoordinator.Ticket ticket) {
        if (dialogTicket == ticket) { dialogTicket = null; dialogWindow = null; }
        DialogCoordinator.failed(ticket);
    }
    private static void copyDownloadLink(Activity activity, String link) {
        try {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) throw new IllegalStateException("clipboard unavailable");
            cm.setPrimaryClip(ClipData.newPlainText("ZeehoWebNext APK", link)); toast(activity, activity.getString(R.string.update_link_copied));
        } catch (RuntimeException failure) { toast(activity, activity.getString(R.string.update_link_copy_failed)); }
    }
    private static boolean showError(Activity activity, PendingError error) {
        if (!error.metadata.current(activity)) return false;
        final boolean nativeFlow = nativeManualHost == activity;
        DialogCoordinator.Ticket ticket = acquireUpdate(activity, "update-error", interrupted -> {
            if (dialogTicket == interrupted) {
                dialogTicket = null; dialogWindow = null;
                if (error.metadata.current(activity)) {
                    if (nativeFlow) { if (nativeManualHost == activity && alive(activity)) nativeError = error; }
                    else if (pendingError == null) pendingError = error;
                }
            }
        });
        if (ticket == null) return false;
        dialogTicket = ticket;
        try {
            AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.update_failed).setMessage(error.error)
                .setPositiveButton(isCiChannel() ? R.string.update_action_download : R.string.update_reselect_source, (d, which) -> {
                    if (((AlertDialog) d).isShowing()) showSourcePicker(activity, error.metadata, ticket);
                }).setNegativeButton(android.R.string.cancel, null).create();
            attachWindow(ticket, dialog); dialog.show(); return true;
        } catch (RuntimeException unavailable) { failedWindow(ticket); return false; }
    }
    private static void download(Activity activity, Metadata metadata, String sourceId, String url, DialogCoordinator.Ticket parent) {
        final DownloadToken token;
        synchronized (STATE_LOCK) {
            if (downloading || !composeUpdateAvailable(activity, metadata) || !hasUpdateSource(metadata, sourceId)) return;
            if (isCiChannel() && !metadata.ci.getAssetUrl().equals(url)) return;
            if (pendingInstall != null && !pendingInstall.handedOff) pendingInstall.cancel();
            pendingApk = null; pendingInstall = null;
            token = new DownloadToken(activity, metadata, sourceId, url); activeDownload = token; downloading = true;
            if (activity instanceof CouiMainActivity) nativeManualHost = activity;
        }
        if (activity instanceof CouiMainActivity) { runDownload(activity, token, null); return; }
        ProgressDialog pd = new ProgressDialog(activity); pd.setTitle(R.string.update_downloading);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL); pd.setIndeterminate(true); pd.setCancelable(true);
        pd.setOnCancelListener(d -> token.cancel());
        DialogCoordinator.Interrupted interrupted = ticket -> { token.cancel(); if (dialogTicket == ticket) { dialogTicket = null; dialogWindow = null; } };
        DialogCoordinator.Ticket ticket = parent == null ? acquireUpdate(activity, "update-download", interrupted)
            : DialogCoordinator.transfer(activity, parent, "update-download", interrupted);
        if (ticket == null) { token.cancel(); synchronized (STATE_LOCK) { if (activeDownload == token) { activeDownload = null; downloading = false; } } return; }
        dialogTicket = ticket; downloadWindow = pd;
        try { attachWindow(ticket, pd); pd.show(); }
        catch (RuntimeException unavailable) {
            token.cancel(); failedWindow(ticket);
            synchronized (STATE_LOCK) { if (activeDownload == token) { activeDownload = null; downloading = false; downloadWindow = null; } }
            DialogCoordinator.wake(); return;
        }
        runDownload(activity, token, pd);
    }

    private static void runDownload(Activity activity, DownloadToken token, ProgressDialog pd) {
        Metadata metadata = token.metadata;
        token.thread = new Thread(() -> {
            File part = new File(token.apk.getPath() + ".part"); String error = null;
            AppLog.Scope scope = RemoteSources.logScope(activity, "app-update-download");
            try {
                token.check(); File directory = UpdateProvider.prepareDirectory(activity); cleanupCache(activity);
                // 下载文件使用 CREATE_NEW，不支持从上次中断的残片续传；先清掉残片再走缓存或来源回退。
                part.delete();
                File[] cached = directory.listFiles((dir, name) -> name.startsWith("v" + metadata.code + "-") && name.endsWith(".apk"));
                if (cached != null) for (File candidate : cached) {
                    token.check();
                    try {
                        Uri pin = UpdateProvider.pin(activity, candidate, metadata);
                        UpdateProvider.validatePinned(activity, candidate, pin);
                        if (verify(activity, candidate, metadata) != null) continue;
                        java.nio.file.Files.copy(candidate.toPath(), part.toPath());
                        break;
                    } catch (IOException invalid) { part.delete(); }
                }
                if (!part.exists()) {
                    int preferred = RemoteSources.apkSourceIndex(token.sourceId);
                    if (metadata.ci == null && preferred >= 0) {
                        boolean downloaded = false;
                        for (int offset = 0; offset < RemoteSources.apkSourceCount(); offset++) {
                            token.check();
                            int index = (preferred + offset) % RemoteSources.apkSourceCount();
                            String sourceId = RemoteSources.apkSourceId(index);
                            try {
                                if (token instanceof DownloadToken) {
                                    token.progressBytes = 0;
                                    token.totalBytes = 0;
                                }
                                String sourceUrl = RemoteSources.apkSourceUrl(metadata.line, sourceId, root(metadata.line), APK_REL);
                                downloadBytes(activity, sourceUrl, part, token, pd, scope, sourceId);
                                token.check();
                                String rejected = verify(activity, part, metadata);
                                if (rejected != null) throw new IOException(rejected);
                                downloaded = true;
                                break;
                            } catch (Exception failedSource) {
                                part.delete();
                                if (token.cancelled() || Thread.currentThread().isInterrupted()) throw failedSource;
                            }
                        }
                        if (!downloaded) throw new IOException("All APK sources failed");
                    } else {
                        downloadBytes(activity, token.url, part, token, pd, scope, token.sourceId);
                    }
                }
                token.check(); String rejected = verify(activity, part, metadata);
                if (rejected != null) throw new IOException(rejected);
                token.check();
                if (token.apk.exists() || !part.renameTo(token.apk)) throw new IOException("APK save failed");
                token.installUri = UpdateProvider.pin(activity, token.apk, metadata); token.check();
            } catch (Exception failure) {
                part.delete(); if (!token.handedOff) token.apk.delete();
                if (!token.cancelled()) { Log.w(TAG, "all update sources failed"); error = activity.getString(R.string.update_source_failed); }
            }
            final String result = error;
            UI.post(() -> {
                if (pd != null) try { pd.dismiss(); } catch (RuntimeException ignored) { }
                synchronized (STATE_LOCK) {
                    if (activeDownload != token) return;
                    activeDownload = null; downloading = false; downloadWindow = null;
                    if (token.cancelled()) { part.delete(); if (!token.handedOff) token.apk.delete(); DialogCoordinator.wake(); return; }
                    if (result != null) {
                        PendingError failure = new PendingError(metadata, result, token.generation);
                        if (nativeManualHost == activity) nativeError = failure; else pendingError = failure;
                    }
                    else if (alive(activity)) { pendingInstall = token; install(activity, token.apk); }
                }
                DialogCoordinator.wake();
            });
        }, "zeeho-update-download"); token.thread.start();
    }
    // 保留日志边界的六参测试入口；真实更新只接受已捕获的单源 DownloadToken。
    private static void downloadBytes(Activity activity, String url, File part, boolean[] legacy, ProgressDialog pd, AppLog.Scope scope) throws Exception {
        RequestToken token = new RequestToken(activity); if (legacy[0]) token.cancel();
        downloadBytes(activity, url, part, token, pd, scope);
    }
    private static void downloadBytes(Activity activity, String url, File part, RequestToken token, ProgressDialog pd, AppLog.Scope scope) throws Exception {
        String sourceId = token instanceof DownloadToken ? ((DownloadToken) token).sourceId : token.line;
        downloadBytes(activity, url, part, token, pd, scope, sourceId);
    }
    private static void downloadBytes(Activity activity, String url, File part, RequestToken token, ProgressDialog pd, AppLog.Scope scope, String sourceId) throws Exception {
        AppLog.Request observation = RemoteSources.startLog(scope, "APK download", "GET", url, null);
        HttpURLConnection connection = null; int status = 0; boolean finished = false;
        try {
            String target = url;
            for (int redirects = 0; ; redirects++) {
                connection = observation == null
                    ? NetworkHttp.open(new URL(target), "app_update")
                    : (HttpURLConnection) new URL(target).openConnection();
                // 六参旧日志夹具在收到响应头后才观察预取消；真实票据必须在发请求前拦住。
                if (token instanceof DownloadToken || token.current()) token.bind(connection);
                connection.setConnectTimeout(15000); connection.setReadTimeout(30000); connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", "ZeehoWebNext/" + versionName(activity));
                connection.setRequestProperty("Cache-Control", "no-cache"); connection.setRequestProperty("Accept-Encoding", "identity");
                if (observation != null) observation.sent();
                status = connection.getResponseCode(); RemoteSources.logHeaders(observation, status);
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    if (redirects >= 5) throw new IOException("too many redirects");
                    // Redirect policy follows the selected APK source, not the metadata line.
                    boolean cfOnly = token instanceof DownloadToken
                        ? "cf".equals(sourceId)
                        : "cf".equals(token.line);
                    target = token instanceof DownloadToken && ((DownloadToken) token).metadata.ci != null
                        ? ciRedirectTarget(target, connection.getHeaderField("Location"))
                        : RemoteSources.redirectTarget(target, connection.getHeaderField("Location"), cfOnly);
                    connection.disconnect(); token.check(); continue;
                }
                break;
            }
            if (status != 200) {
                RemoteSources.finishLog(observation, status, "HTTP " + status, false, 0, false); finished = true;
                throw new IOException("HTTP " + status);
            }
            long total = connection.getContentLengthLong();
            if (total > MAX_APK_BYTES) throw new IOException("APK too large");
            if (token instanceof DownloadToken) ((DownloadToken) token).totalBytes = total;
            if (pd != null && total > 0) activity.runOnUiThread(() -> { if (token.current()) { pd.setIndeterminate(false); pd.setMax((int) (total / 1024)); } });
            long done = 0, lastUi = 0;
            try (InputStream in = connection.getInputStream(); java.nio.channels.FileChannel out = java.nio.channels.FileChannel.open(part.toPath(),
                    java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[16384]; int n;
                while (true) {
                    token.check(); n = in.read(buffer); token.check(); if (n < 0) break; if (n == 0) continue;
                    if (done + n > MAX_APK_BYTES) throw new IOException("APK too large");
                    java.nio.ByteBuffer chunk = java.nio.ByteBuffer.wrap(buffer, 0, n);
                    while (chunk.hasRemaining()) { token.check(); out.write(chunk); }
                    done += n;
                    if (token instanceof DownloadToken) ((DownloadToken) token).progressBytes = done;
                    long now = System.currentTimeMillis();
                    if (now - lastUi > 120) {
                        lastUi = now; final long bytes = done;
                        if (pd != null) activity.runOnUiThread(() -> { if (token.current()) { if (total > 0) pd.setProgress((int) (bytes / 1024)); else pd.setMessage(activity.getString(R.string.update_download_size, bytes / 1024 / 1024)); } });
                    }
                }
                token.check(); out.force(true);
            }
            if (done == 0 || (total >= 0 && done != total)) throw new IOException("APK length mismatch");
            token.check(); RemoteSources.finishLog(observation, status, "", true, done, false); finished = true;
        } catch (Exception failure) {
            if (!finished) {
                if (!token.current() && observation != null) try { observation.discard("user_cancelled"); } catch (RuntimeException ignored) { }
                RemoteSources.failLog(observation, failure);
            }
            throw failure;
        } finally { if (connection != null) connection.disconnect(); }
    }
    /** GitHub may redirect the selected release asset to its signed asset CDN, never old mirrors. */
    static String ciRedirectTarget(String current, String location) throws IOException {
        try {
            java.net.URI from = new java.net.URI(current);
            if (location == null || location.isEmpty() || !ciAssetHost(from)) throw new IOException("invalid CI redirect");
            java.net.URI target = from.resolve(new java.net.URI(location));
            if (!ciAssetHost(target)) throw new IOException("invalid CI redirect");
            return target.toString();
        } catch (java.net.URISyntaxException invalid) { throw new IOException("invalid CI redirect", invalid); }
    }
    private static boolean ciAssetHost(java.net.URI uri) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || (uri.getPort() != -1 && uri.getPort() != 443)
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null) return false;
        String host = uri.getHost(), path = uri.getRawPath();
        if (host == null || path == null || path.indexOf('%') >= 0 || path.indexOf('\\') >= 0) return false;
        for (String part : path.split("/", -1)) if (".".equals(part) || "..".equals(part)) return false;
        if ("github.com".equalsIgnoreCase(host)) return path.startsWith("/lswlc33/zeeho-dashboard-next/releases/download/");
        return ("release-assets.githubusercontent.com".equalsIgnoreCase(host) || "objects.githubusercontent.com".equalsIgnoreCase(host))
            && (path.startsWith("/github-production-release-asset/") || path.startsWith("/github-production-release-asset-"));
    }
    private static String verify(Activity activity, File apk, Metadata metadata) {
        try {
            if (metadata.bytes > 0 && apk.length() != metadata.bytes) return activity.getString(R.string.update_verify_failed);
            if (!metadata.sha256.isEmpty()) {
                java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
                try (java.io.FileInputStream in = new java.io.FileInputStream(apk)) {
                    byte[] buffer = new byte[32 * 1024];
                    for (int count; (count = in.read(buffer)) >= 0;) digest.update(buffer, 0, count);
                }
                StringBuilder hash = new StringBuilder();
                for (byte value : digest.digest()) hash.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
                if (!metadata.sha256.contentEquals(hash)) return activity.getString(R.string.update_verify_failed);
            }
            int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
            PackageInfo info = activity.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), flags);
            if (info == null || !activity.getPackageName().equals(info.packageName) || versionCode(info) != metadata.code
                || !metadata.name.equals(info.versionName) || !newer(metadata, activity)
                || !sameSigners(activity.getPackageManager().getPackageInfo(activity.getPackageName(), flags), info))
                return activity.getString(R.string.update_verify_failed);
            return null;
        } catch (Exception failure) { return activity.getString(R.string.update_verify_failed); }
    }
    private static boolean sameSigners(PackageInfo installed, PackageInfo archive) {
        Signature[] expected = Build.VERSION.SDK_INT >= 28
            ? installed.signingInfo == null ? null : installed.signingInfo.getApkContentsSigners() : installed.signatures;
        Signature[] actual = Build.VERSION.SDK_INT >= 28
            ? archive.signingInfo == null ? null : archive.signingInfo.getApkContentsSigners() : archive.signatures;
        if (expected == null || actual == null || expected.length == 0 || expected.length != actual.length) return false;
        java.util.Set<Signature> expectedSet = new java.util.HashSet<>(java.util.Arrays.asList(expected));
        java.util.Set<Signature> actualSet = new java.util.HashSet<>(java.util.Arrays.asList(actual));
        return expectedSet.size() == expected.length && expectedSet.equals(actualSet);
    }
    private static void cleanupCache(Context c) {
        DownloadToken download = activeDownload, install = pendingInstall;
        UpdateProvider.cleanup(c, download == null ? null : download.apk, pendingApk,
            install == null || install.cancelled() || install.handedOff ? null : install.apk);
    }
    static void onResume(Activity activity) {
        File apk = pendingApk; if (apk != null && canInstall(activity)) install(activity, apk);
    }
    private static void install(Activity activity, File apk) {
        final DownloadToken token = pendingInstall;
        if (token == null || !token.apk.equals(apk) || token.installUri == null || !token.current()) return;
        new Thread(() -> {
            try {
                token.check(); UpdateProvider.validatePinned(activity, token.apk, token.installUri);
                String error = verify(activity, token.apk, token.metadata); if (error != null) throw new IOException(error);
                token.check(); activity.runOnUiThread(() -> {
                    synchronized (STATE_LOCK) {
                        if (pendingInstall != token || !token.current() || !alive(activity)) return;
                        installVerified(activity, token);
                    }
                });
            } catch (Exception failure) {
                synchronized (STATE_LOCK) {
                    if (pendingInstall != token) return;
                    pendingInstall = null; pendingApk = null;
                    if (token.current()) {
                        PendingError error = new PendingError(token.metadata, activity.getString(R.string.update_verify_failed), token.generation);
                        if (nativeManualHost == activity) nativeError = error; else pendingError = error;
                        UI.post(DialogCoordinator::wake);
                    }
                }
            }
        }, "zeeho-install-verify").start();
    }
    private static void installVerified(Activity activity, DownloadToken token) {
        if (pendingInstall != token || !token.current()) return;
        if (!canInstall(activity)) {
            pendingApk = token.apk; toast(activity, activity.getString(R.string.update_allow_install));
            try { activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.getPackageName()))); }
            catch (Exception failure) { toast(activity, activity.getString(R.string.update_install_failed)); }
            return;
        }
        try {
            Uri uri = token.installUri;
            Intent intent = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, MIME_APK).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.setClipData(ClipData.newRawUri("", uri));
            if (pendingInstall != token || !token.current()) return;
            UpdateProvider.retainHandoff(activity, token.apk); activity.startActivity(intent); token.handedOff = true; pendingApk = null;
        } catch (Exception failure) { toast(activity, activity.getString(R.string.update_install_failed)); }
    }
    static String statusJson(Activity activity) {
        JSONObject out = new JSONObject();
        synchronized (STATE_LOCK) {
            try { out.put("state", lastState).put("latestName", lastKnownName).put("latestCode", lastKnownCode)
                .put("currentCode", currentVersionCode(activity)).put("currentName", versionName(activity)); }
            catch (Exception ignored) { }
        }
        return out.toString();
    }
    private static boolean canInstall(Activity activity) { return Build.VERSION.SDK_INT < 26 || activity.getPackageManager().canRequestPackageInstalls(); }
    private static boolean alive(Activity activity) { return !activity.isFinishing() && !activity.isDestroyed(); }
    private static long versionCode(PackageInfo info) { return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode; }
    private static long currentVersionCode(Context c) {
        try { return versionCode(c.getPackageManager().getPackageInfo(c.getPackageName(), 0)); } catch (Exception unavailable) { return 0; }
    }
    private static String versionName(Context c) {
        try { String name = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; return name == null ? "0" : name; }
        catch (Exception unavailable) { return "0"; }
    }
    private static void toast(Activity activity, String text) { activity.runOnUiThread(() -> Toast.makeText(activity, text, Toast.LENGTH_LONG).show()); }
}
