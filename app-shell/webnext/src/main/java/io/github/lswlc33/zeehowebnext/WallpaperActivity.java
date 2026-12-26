package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import android.content.pm.PackageManager;
import android.view.View;
import io.github.lswlc33.zeehowebnext.vehiclelink.CastProfile;
import io.github.lswlc33.zeehowebnext.vehiclelink.CastP2pLink;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.net.ssl.HttpsURLConnection;

/** 原始云端 ZIP 的本地传输页；不重打包、不把登录凭据交给下载端或局域网。 */
public final class WallpaperActivity extends Activity {
    private static final String ENTRY = "wallpaper_entry";
    private static final int PICK = 0x5D02;
    private static final String HOST = "oss-cfmoto-private.zeehoev.com";
    // 实抓详情的原包也来自这个官方 OSS 租户；不放开任意 aliyuncs.com 域名。
    private static final String USER_HOST = "zeeho-user.oss-cn-hangzhou.aliyuncs.com";
    private static final String CAR = "192.168.0.1";
    private static final long MAX = 16L * 1024 * 1024;
    /** 票据有效期：从 entryIntent 到 onCreate 必须在这段时间内消费，否则视为过期。 */
    static final long ENTRY_TTL_MS = 30000L;
    private static final Map<String, Handoff> ENTRIES = new HashMap<>();

    private static final class Handoff {
        final NativeStore.Session session;
        final Spec spec;
        final String wallpaperId;
        final WallpaperLocalPackage.Request local;
        final String mainPng, speedPng;
        final boolean manual;
        final long created = SystemClock.elapsedRealtime();
        Handoff(NativeStore.Session session, Spec spec, String wallpaperId, WallpaperLocalPackage.Request local,
                String mainPng, String speedPng, boolean manual) {
            this.session = session; this.spec = spec; this.wallpaperId = wallpaperId; this.local = local;
            this.mainPng = mainPng; this.speedPng = speedPng; this.manual = manual;
        }
    }

    static Intent entryIntent(Context context, NativeStore.Session session, Spec spec) {
        return entryIntent(context, session, spec, "");
    }

    static Intent entryIntent(Context context, NativeStore.Session session, Spec spec, String wallpaperId) {
        if (wallpaperId == null || !wallpaperId.isEmpty() && !wallpaperId.matches("[0-9]+")) throw new IllegalArgumentException("wallpaperId");
        return entryIntent(context, session, spec, wallpaperId, false);
    }

    static Intent entryIntent(Context context, NativeStore.Session session, Spec spec, String wallpaperId, boolean manual) {
        if (wallpaperId == null || !wallpaperId.isEmpty() && !wallpaperId.matches("[0-9]+")) throw new IllegalArgumentException("wallpaperId");
        return entry(context, new Handoff(session, spec, wallpaperId, null, "", "", manual));
    }

    static Intent localEntryIntent(Context context, NativeStore.Session session, WallpaperLocalPackage.Request request,
            String mainPng, String speedPng, boolean manual) {
        if (request == null || !WallpaperLocalPackage.boundedBoth(mainPng, speedPng)) throw new IllegalArgumentException("local images");
        return entry(context, new Handoff(session, request.spec, "", request, mainPng, speedPng, manual));
    }

    private static Intent entry(Context context, Handoff handoff) {
        if (context == null || handoff.session == null || handoff.spec == null) throw new IllegalArgumentException("entry");
        String key = UUID.randomUUID().toString();
        synchronized (ENTRIES) {
            ENTRIES.entrySet().removeIf(e -> SystemClock.elapsedRealtime() - e.getValue().created > ENTRY_TTL_MS);
            if (ENTRIES.size() >= 4) throw new IllegalStateException("entry busy");
            ENTRIES.put(key, handoff);
        }
        return new Intent(context, WallpaperActivity.class).putExtra(ENTRY, key);
    }

    static void discardEntry(Intent intent) {
        synchronized (ENTRIES) { ENTRIES.remove(intent.getStringExtra(ENTRY)); }
    }

    static final class Spec {
        final String url, fileName, md5, wallpaperNum, displayWallpaperSet, wifiAddress, carIp;
        final CastProfile profile;
        final boolean autoAvailable;
        final long fileSize;
        Spec(String url, String fileName, long fileSize, String md5, String num, String display) {
            this(url, fileName, fileSize, md5, num, display, "", "");
        }
        Spec(String url, String fileName, long fileSize, String md5, String num, String display,
                String wifiAddress, String carIp) {
            this.url = url; this.fileName = fileName; this.fileSize = fileSize; this.md5 = md5;
            wallpaperNum = num; displayWallpaperSet = display;
            this.wifiAddress = wifiAddress; this.carIp = carIp;
            CastProfile.Result parsed = CastProfile.parseForWallpaper(wifiAddress);
            profile = parsed.ok ? parsed.profile : null;
            autoAvailable = profile != null && !profile.p2pMac.isEmpty();
        }
        static Spec parse(String json) throws Exception {
            if (json == null || json.length() > 16384) throw new IOException("metadata");
            JSONObject o = new JSONObject(json);
            String url = optional(o, "url"), name = optional(o, "fileName"), hash = optional(o, "md5");
            String num = required(o, "wallpaperNum"), display = required(o, "displayWallpaperSet");
            if (url.length() > 8192 || (!url.isEmpty() && !allowedUrl(url))
                || (!name.isEmpty() && !safeName(name))
                || (!hash.isEmpty() && !hash.matches("[a-fA-F0-9]{32}"))) throw new IOException("metadata");
            long size = -1;
            if (o.has("fileSize") && !o.isNull("fileSize")) {
                Object value = o.get("fileSize");
                if (!(value instanceof Number)) throw new IOException("size");
                double exact = ((Number) value).doubleValue();
                size = ((Number) value).longValue();
                if (size <= 0 || size > MAX || exact != size) throw new IOException("size");
            }
            // 实抓原包 sign 与 MD5 相同；普通入口仍只接显式 md5，不把 sign 拼成下载鉴权。
            String pairing = optional(o, "wifiAddress"), carIp = optional(o, "carIp");
            if (pairing.length() > CastProfile.QR_MAX_CHARS
                || (!carIp.isEmpty() && !CAR.equals(carIp))) throw new IOException("connection metadata");
            return new Spec(url, name, size, hash.toLowerCase(Locale.ROOT), num, display, pairing, carIp);
        }
        private static String optional(JSONObject o, String key) throws Exception {
            if (!o.has(key) || o.isNull(key)) return "";
            Object value = o.get(key);
            if (!(value instanceof String)) throw new IOException("metadata");
            return (String) value;
        }
        private static String required(JSONObject o, String key) throws Exception {
            String value = optional(o, key);
            if (value.trim().isEmpty() || value.getBytes(StandardCharsets.UTF_8).length > 4096
                || value.codePoints().anyMatch(Character::isISOControl)) throw new IOException("metadata");
            return value;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Object resources = new Object();
    private volatile boolean destroyed, transferring, busy;
    private volatile long generation, deadline;
    private volatile Socket socket;
    private volatile InputStream activeInput;
    private volatile HttpsURLConnection download;
    private NativeStore.Session session;
    private Spec spec;
    private volatile File zip;
    private File ownedDirectory;
    private String computedMd5 = "";
    private TextView status, metadata;
    private Button fetch, pick, wifi, apply, manual;
    private String wallpaperId = "";
    private boolean manualMode;
    private ProgressBar progress;
    private AlertDialog confirmation;
    private long lastProgress;
    private VehicleP2pConnection p2p;
    private VehicleP2pConnection.Connection vehicleConnection;
    private boolean fallback, pipeline, permissionPending;
    private long permissionJob;
    private Runnable preparationTimeout;
    private static final int WIFI_PERMISSION = 0x5D03;
    private final Runnable identityWatch = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            if (session != null && NativeStore.receiptState(session) == -1) {
                cancel();
                if (confirmation != null) confirmation.dismiss();
                status.setText(R.string.wallpaper_stale);
                apply.setEnabled(false); fetch.setEnabled(false); pick.setEnabled(false);
            } else main.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        InductiveUi.applyTheme(this);
        super.onCreate(saved);
        InductiveUi ui = new InductiveUi(this); ui.window();
        LinearLayout page = ui.column();
        page.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20)); page.setBackgroundColor(ui.page);
        ScrollView scroll = new ScrollView(this); scroll.setFitsSystemWindows(true);
        scroll.setFillViewport(true); scroll.setBackgroundColor(ui.page); scroll.addView(page); setContentView(scroll);
        ui.title(page, getString(R.string.wallpaper_title), 22, false);
        ui.text(page, getString(R.string.wallpaper_instructions), 14, false);
        metadata = ui.text(page, getString(R.string.wallpaper_loading), 14, false);
        fetch = ui.button(page, R.string.wallpaper_download, false);
        pick = ui.button(page, R.string.wallpaper_pick, false);
        wifi = ui.button(page, R.string.wallpaper_wifi, false);
        manual = ui.button(page, R.string.cwp_manual_mode, false);
        apply = ui.button(page, R.string.wallpaper_apply, true);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100); page.addView(progress);
        status = ui.text(page, getString(R.string.wallpaper_loading), 14, true);
        ui.button(page, R.string.wallpaper_back, false).setOnClickListener(v -> onBackPressed());
        Handoff handoff;
        synchronized (ENTRIES) { handoff = ENTRIES.remove(getIntent().getStringExtra(ENTRY)); }
        if (handoff == null || SystemClock.elapsedRealtime() - handoff.created > ENTRY_TTL_MS) {
            status.setText(R.string.wallpaper_stale); fetch.setEnabled(false); pick.setEnabled(false);
            wifi.setEnabled(false); apply.setEnabled(false); return;
        }
        session = handoff.session; spec = handoff.spec; wallpaperId = handoff.wallpaperId;
        manualMode = handoff.manual || !spec.autoAvailable || CastP2pLink.isTargetWifiConnected(this, spec.profile);
        manual.setOnClickListener(v -> { if (!busy) { manualMode = true; fallback = true; status.setText(R.string.cwp_manual_hint); controls(); } });
        fetch.setOnClickListener(v -> prepare(null));
        pick.setOnClickListener(v -> selectFile());
        wifi.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
            catch (RuntimeException unavailable) { status.setText(R.string.wallpaper_wifi_failed); }
        });
        apply.setOnClickListener(v -> confirmApply());
        metadata.setText(getString(R.string.wallpaper_metadata, session.vin,
            spec.fileName.isEmpty() ? getString(R.string.wallpaper_not_provided) : spec.fileName,
            spec.fileSize < 0 ? getString(R.string.wallpaper_not_provided) : Long.toString(spec.fileSize),
            spec.md5.isEmpty() ? getString(R.string.wallpaper_not_provided) : spec.md5,
            spec.wallpaperNum, spec.displayWallpaperSet));
        fallback = manualMode || !allowedUrl(spec.url);
        status.setText(spec.profile == null ? R.string.wallpaper_pairing_unavailable
            : allowedUrl(spec.url) ? R.string.wallpaper_initial : R.string.wallpaper_url_unavailable);
        controls(); main.post(identityWatch);
        // 入口只冻结身份；强校验仍在后台进行，页面启动不阻塞 UI 的 NativeStore IO 锁。
        final long initial = generation;
        io.execute(() -> {
            try { check(initial); }
            catch (Exception stale) { show(initial, R.string.wallpaper_stale); }
        });
        if (handoff.local != null) prepareImages(handoff);
    }

    static boolean safeName(String name) {
        return name != null && !name.isEmpty() && name.getBytes(StandardCharsets.UTF_8).length <= 255
            && name.toLowerCase(Locale.ROOT).endsWith(".zip") && !name.contains("/") && !name.contains("\\")
            && !name.contains(":") && !name.startsWith(".") && !name.endsWith(" ")
            && !name.codePoints().anyMatch(Character::isISOControl);
    }

    static boolean allowedUrl(String value) {
        try {
            java.net.URI uri = new java.net.URI(value);
            return "https".equalsIgnoreCase(uri.getScheme())
                && (HOST.equalsIgnoreCase(uri.getHost()) || USER_HOST.equalsIgnoreCase(uri.getHost()))
                && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443)
                && uri.getRawFragment() == null && uri.getRawPath() != null && !uri.getRawPath().isEmpty();
        } catch (Exception invalid) { return false; }
    }

    private void controls() {
        if (manual != null) { manual.setVisibility(spec != null && spec.profile != null && !manualMode ? View.VISIBLE : View.GONE); manual.setEnabled(!busy); }
        fetch.setVisibility(fallback ? View.VISIBLE : View.GONE);
        pick.setVisibility(fallback ? View.VISIBLE : View.GONE);
        wifi.setVisibility(fallback ? View.VISIBLE : View.GONE);
        fetch.setEnabled(!busy && spec != null && allowedUrl(spec.url));
        pick.setEnabled(!busy && session != null); wifi.setEnabled(!busy);
        apply.setEnabled(!busy && spec != null && spec.profile != null
            && (zip != null || allowedUrl(spec.url)));
        if (busy) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void check(long job) throws IOException {
        if (destroyed || job != generation || Thread.currentThread().isInterrupted()
            || (deadline > 0 && SystemClock.elapsedRealtime() > deadline)) throw new IOException("cancelled");
        synchronized (NativeStore.LOCK) {
            if (session == null || !session.vehicleReady() || !NativeStore.sameAccount(this, session) || !NativeStore.sameVehicle(this, session)
                || !session.vin.equals(NativeStore.vin(this))) throw new IOException("stale");
        }
    }

    private void selectFile() {
        if (busy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try { startActivityForResult(intent, PICK); }
        catch (RuntimeException unavailable) { status.setText(R.string.wallpaper_pick_failed); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK && result == RESULT_OK && data != null && data.getData() != null && !busy) {
            Uri uri = data.getData();
            if (!"content".equals(uri.getScheme())) { status.setText(R.string.wallpaper_pick_failed); return; }
            prepare(uri);
        }
    }

    /** 详情常只给 url/sign；文件名取已验证地址的末段，不把完整路径落到缓存。 */
    static String downloadName(Spec spec) throws IOException {
        if (!spec.fileName.isEmpty()) return spec.fileName;
        if (!allowedUrl(spec.url)) throw new IOException("url");
        try {
            String path = new java.net.URI(spec.url).getPath();
            String name = path.substring(path.lastIndexOf('/') + 1);
            if (!safeName(name)) throw new IOException("name");
            return name;
        } catch (java.net.URISyntaxException invalid) { throw new IOException("url", invalid); }
    }

    private void prepare(Uri local) {
        if (busy || session == null) return;
        final boolean continueApply = pipeline;
        final long job = continueApply ? generation : ++generation;
        deadline = SystemClock.elapsedRealtime() + 120000;
        preparationTimeout = () -> { if (!destroyed && job == generation && busy) closeResources(); };
        main.postDelayed(preparationTimeout, 120000);
        // 新准备失败时不能留下指向旧文件/半写文件的「可应用」入口。
        File old = zip; zip = null; computedMd5 = "";
        if (old != null) old.delete();
        busy = true; controls(); progress.setIndeterminate(false); progress.setProgress(0);
        status.setText(R.string.wallpaper_preparing);
        io.execute(() -> {
            File candidate = null;
            try {
                check(job);
                String name = local == null ? downloadName(spec) : spec.fileName;
                if (name.isEmpty() && local != null) {
                    try (Cursor cursor = getContentResolver().query(local,
                            new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                        if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
                    }
                }
                if (!safeName(name)) throw new IOException("name");
                synchronized (resources) {
                    // 取消只拿短资源锁；这里不嵌套 NativeStore IO 锁，否则主线程关页也会被拖住。
                    if (destroyed || job != generation) throw new IOException("cancelled");
                    if (ownedDirectory == null) {
                        File directory = File.createTempFile("wallpaper-lan-", ".tmp", getCacheDir());
                        if (!directory.delete() || !directory.mkdir()) throw new IOException("cache");
                        ownedDirectory = directory;
                    }
                    candidate = new File(ownedDirectory, name);
                }
                if (local == null) downloadOriginal(candidate, job);
                else {
                    check(job);
                    InputStream input = getContentResolver().openInputStream(local);
                    if (input == null) throw new IOException("local");
                    registerInput(input, job);
                    try (InputStream in = input) { copy(in, candidate, job); }
                    finally { activeInput = null; }
                }
                check(job);
                String hash = validate(candidate, job);
                final File ready = candidate;
                main.post(() -> publishReady(job, ready, hash));
            } catch (Exception error) {
                if (candidate != null) candidate.delete();
                show(job, local == null ? R.string.wallpaper_download_failed : R.string.wallpaper_validation_failed);
            }
        });
    }

    /** 图片只经内存票据进入后台；先本机打包并验证，用户再确认连接和下发。 */
    private void prepareImages(Handoff handoff) {
        if (busy || session == null) return;
        final long job = ++generation;
        deadline = SystemClock.elapsedRealtime() + 120000;
        busy = true; controls(); progress.setIndeterminate(true); status.setText(R.string.cwp_packaging);
        preparationTimeout = () -> { if (!destroyed && job == generation && busy) { cancel(); controls(); status.setText(R.string.cwp_prepare_timeout); } };
        main.postDelayed(preparationTimeout, 120000);
        io.execute(() -> {
            File directory = null;
            try {
                check(job);
                synchronized (resources) {
                    if (destroyed || job != generation) throw new IOException("cancelled");
                    directory = File.createTempFile("wallpaper-images-", ".tmp", getCacheDir());
                    if (!directory.delete() || !directory.mkdir()) throw new IOException("cache");
                    ownedDirectory = directory;
                }
                Spec packed = WallpaperLocalPackage.build(directory, handoff.local, handoff.mainPng, handoff.speedPng, () -> check(job));
                check(job);
                final File ready = new File(directory, packed.fileName);
                main.post(() -> {
                    if (destroyed || job != generation) { ready.delete(); return; }
                    spec = packed;
                    publishReady(job, ready, packed.md5);
                });
            } catch (Exception failure) { show(job, R.string.wallpaper_validation_failed); }
        });
    }

    /** READY 与 VERIFIED 一样必须在 UI 发布点判旧，不能靠后台校验和延迟轮询之间的空窗。 */
    private void publishReady(long job, File ready, String hash) {
        if (destroyed || job != generation) return;
        if (preparationTimeout != null) main.removeCallbacks(preparationTimeout);
        if (NativeStore.receiptState(session) != 1) {
            ready.delete(); zip = null; busy = false; progress.setIndeterminate(false);
            status.setText(R.string.wallpaper_stale); controls();
            fetch.setEnabled(false); pick.setEnabled(false); apply.setEnabled(false);
            return;
        }
        zip = ready; computedMd5 = hash; busy = false; progress.setIndeterminate(false); progress.setProgress(100);
        metadata.setText(getString(R.string.wallpaper_ready_metadata,
            session.vin, ready.getName(), ready.length(), hash,
            spec.md5.isEmpty() ? getString(R.string.wallpaper_hash_computed) : getString(R.string.wallpaper_hash_matched),
            spec.wallpaperNum, spec.displayWallpaperSet));
        status.setText(R.string.wallpaper_ready); controls();
        if (pipeline) connectVehicle(job);
    }

    private void registerInput(InputStream input, long job) throws IOException {
        synchronized (resources) {
            if (destroyed || job != generation) { input.close(); throw new IOException("cancelled"); }
            activeInput = input;
        }
    }

    private void downloadOriginal(File target, long job) throws Exception {
        String url = spec.url;
        for (int redirects = 0; redirects <= 4; redirects++) {
            check(job);
            if (!allowedUrl(url)) throw new IOException("url");
            AppLog.NetworkRequest observation = NetworkHttp.start("wallpaper_original", "GET");
            observation.executing();
            HttpsURLConnection connection = null;
            try {
                // 保留 NO_PROXY 和原始 HTTPS 连接，日志只观察固定别名与阶段。
                connection = (HttpsURLConnection) new java.net.URL(url).openConnection(java.net.Proxy.NO_PROXY);
                synchronized (resources) {
                    if (destroyed || job != generation) throw new IOException("cancelled");
                    download = connection;
                }
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(10000); connection.setReadTimeout(15000);
                connection.setUseCaches(false); connection.setRequestMethod("GET");
                connection.setRequestProperty("Accept-Encoding", "identity");
                // 不附带面板 token、Authorization、Cookie 或自造签名；私有/过期 URL 明确失败。
                connection.setRequestProperty("Cookie", ""); connection.setRequestProperty("Authorization", "");
                observation.sent();
                int code = connection.getResponseCode();
                observation.headers(code);
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("redirect");
                    url = new java.net.URI(url).resolve(location).toString();
                    if (!allowedUrl(url)) throw new IOException("redirect");
                    continue;
                }
                if (code != 200) throw new IOException("http");
                String encoding = connection.getHeaderField("Content-Encoding");
                if (encoding != null && !encoding.equalsIgnoreCase("identity")) throw new IOException("encoding");
                long length = connection.getContentLengthLong();
                if (length > MAX || length == 0 || (spec.fileSize > 0 && length >= 0 && length != spec.fileSize))
                    throw new IOException("size");
                InputStream input = connection.getInputStream(); registerInput(input, job);
                try (InputStream in = input) { copy(in, target, job); }
                finally { activeInput = null; }
                return;
            } catch (java.net.SocketTimeoutException timeout) {
                observation.timeout(); throw timeout;
            } catch (Exception failure) {
                if (destroyed || job != generation || Thread.currentThread().isInterrupted()) observation.cancelled();
                else observation.failed("transport_error");
                throw failure;
            } finally {
                observation.complete("", false, true);
                if (connection != null) connection.disconnect();
                download = null;
            }
        }
        throw new IOException("redirects");
    }

    private void copy(InputStream input, File target, long job) throws Exception {
        byte[] buffer = new byte[32768]; long count = 0;
        long deadline = SystemClock.elapsedRealtime() + 120000;
        try (FileOutputStream output = new FileOutputStream(target)) {
            for (int n; (n = input.read(buffer)) != -1;) {
                check(job);
                if (SystemClock.elapsedRealtime() > deadline || n <= 0 || count + n > MAX
                    || (spec.fileSize > 0 && count + n > spec.fileSize)) throw new IOException("size/time");
                output.write(buffer, 0, n); count += n;
                report(job, R.string.wallpaper_download_progress, count, spec.fileSize);
            }
        }
        if (count == 0 || (spec.fileSize > 0 && count != spec.fileSize)) throw new IOException("size");
    }

    private String validate(File file, long job) throws Exception {
        return validate(file, spec, () -> check(job));
    }

    interface ValidationGuard { void check() throws IOException; }

    static String validate(File file, Spec spec, ValidationGuard guard) throws Exception {
        if (file.length() <= 0 || file.length() > MAX || (spec.fileSize > 0 && file.length() != spec.fileSize))
            throw new IOException("size");
        MessageDigest md5 = MessageDigest.getInstance("MD5");
        byte[] buffer = new byte[32768];
        try (InputStream input = new FileInputStream(file)) {
            for (int n; (n = input.read(buffer)) != -1;) { guard.check(); md5.update(buffer, 0, n); }
        }
        StringBuilder hash = new StringBuilder(32);
        for (byte b : md5.digest()) hash.append(String.format(Locale.ROOT, "%02x", b & 255));
        if (!spec.md5.isEmpty() && !spec.md5.equals(hash.toString())) throw new IOException("md5");
        validateRawZip(file, guard);
        Set<Integer> slots = new HashSet<>();
        // 真实原包有单槽 PNG、双槽 PNG/JPEG；只读容器，不解压落盘或解码像素。
        try (ZipFile archive = new ZipFile(file)) {
            Enumeration<? extends ZipEntry> entries = archive.entries(); long total = 0;
            while (entries.hasMoreElements()) {
                guard.check(); ZipEntry entry = entries.nextElement();
                int slot = imageSlot(entry.getName());
                if (slot == 0 || !slots.add(slot) || entry.isDirectory() || entry.getSize() <= 0
                    || entry.getSize() > MAX || entry.getCompressedSize() <= 0
                    || entry.getSize() > entry.getCompressedSize() * 200L) throw new IOException("zip");
                total += entry.getSize();
                if (total > MAX * 2) throw new IOException("zip");
                CRC32 crc = new CRC32();
                try (InputStream input = new java.util.zip.CheckedInputStream(archive.getInputStream(entry), crc)) {
                    if (entry.getName().endsWith(".png")) validatePng(input, entry.getSize(), guard);
                    else validateJpeg(input, entry.getSize(), guard);
                }
                if (crc.getValue() != entry.getCrc()) throw new IOException("image zip crc");
            }
        }
        if (slots.isEmpty() || slots.size() > 2) throw new IOException("zip");
        return hash.toString();
    }

    private static final class RawEntry {
        String name;
        int flags, method, version;
        long crc, compressed, size, offset;
    }

    private static int little16(java.io.RandomAccessFile file) throws IOException {
        return file.readUnsignedByte() | file.readUnsignedByte() << 8;
    }

    private static long little32(java.io.RandomAccessFile file) throws IOException {
        return (long)little16(file) | (long)little16(file) << 16;
    }

    private static int imageSlot(String name) {
        // 按槽位而非完整文件名去重，防止 1.png + 1.jpg 覆盖同一张车机图。
        if ("1.png".equals(name) || "1.jpg".equals(name) || "1.jpeg".equals(name)) return 1;
        if ("2.png".equals(name) || "2.jpg".equals(name) || "2.jpeg".equals(name)) return 2;
        return 0;
    }

    private static String zipName(java.io.RandomAccessFile file, int length) throws IOException {
        // 只允许已确认槽位的 ASCII 白名单；不接受 Unicode 替代名、路径或编码歧义。
        if (length != 5 && length != 6) throw new IOException("zip name");
        byte[] bytes = new byte[length]; file.readFully(bytes);
        String name = new String(bytes, StandardCharsets.US_ASCII);
        if (imageSlot(name) == 0) throw new IOException("zip name");
        return name;
    }

    private static void zipExtra(java.io.RandomAccessFile file, int length) throws IOException {
        long end = file.getFilePointer() + length;
        while (file.getFilePointer() < end) {
            if (end - file.getFilePointer() < 4) throw new IOException("zip extra");
            int type = little16(file), size = little16(file);
            if (type == 1 || type == 0x7075 || size > end - file.getFilePointer())
                throw new IOException("zip64/unicode extra");
            file.seek(file.getFilePointer() + size);
        }
    }

    /** ZipFile 只信中央目录；车端可能顺序解包，所以必须核对 LFH、数据描述符与所有字节区间。 */
    private void validateRawZip(File zip, long job) throws IOException {
        validateRawZip(zip, () -> check(job));
    }

    static void validateRawZip(File zip, ValidationGuard guard) throws IOException {
        try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(zip, "r")) {
            long length = file.length(), end = -1;
            if (length < 22 || length > MAX) throw new IOException("zip size");
            for (long at = length - 22; at >= Math.max(0, length - 65557); at--) {
                guard.check(); file.seek(at);
                if (little32(file) != 0x06054b50L) continue;
                file.seek(at + 20);
                if (at + 22 + little16(file) == length) { end = at; break; }
            }
            if (end < 0) throw new IOException("zip end");
            file.seek(end + 4);
            if (little16(file) != 0 || little16(file) != 0) throw new IOException("zip disks");
            int count = little16(file), totalCount = little16(file);
            if (count < 1 || count > 2 || totalCount != count) throw new IOException("zip entries");
            long directorySize = little32(file), directory = little32(file);
            if (directorySize < 46L * count || directory + directorySize != end || directory >= end)
                throw new IOException("zip directory range");
            RawEntry[] entries = new RawEntry[count]; Set<Integer> slots = new HashSet<>();
            file.seek(directory);
            for (int i = 0; i < entries.length; i++) {
                guard.check();
                if (end - file.getFilePointer() < 46 || little32(file) != 0x02014b50L)
                    throw new IOException("zip central header");
                little16(file); RawEntry entry = new RawEntry(); entries[i] = entry;
                entry.version = little16(file); entry.flags = little16(file); entry.method = little16(file);
                little32(file); entry.crc = little32(file); entry.compressed = little32(file); entry.size = little32(file);
                int nameLength = little16(file), extraLength = little16(file), commentLength = little16(file);
                if (little16(file) != 0) throw new IOException("zip disk");
                little16(file); long attributes = little32(file); entry.offset = little32(file);
                int mode = (int)(attributes >>> 16) & 0xf000;
                if ((attributes & 0x10) != 0 || (mode != 0 && mode != 0x8000)
                    || entry.version > 20 || (entry.flags & ~0x080e) != 0
                    || (entry.method != 0 && entry.method != 8) || (entry.method == 0 && (entry.flags & 6) != 0)
                    || entry.size <= 0 || entry.size > MAX || entry.compressed <= 0 || entry.compressed > MAX
                    || (entry.method == 0 && entry.size != entry.compressed)
                    || entry.size > entry.compressed * 200L
                    || nameLength + extraLength + commentLength > end - file.getFilePointer())
                    throw new IOException("zip central metadata");
                entry.name = zipName(file, nameLength);
                if (!slots.add(imageSlot(entry.name))) throw new IOException("zip duplicate slot");
                zipExtra(file, extraLength); file.seek(file.getFilePointer() + commentLength);
            }
            if (file.getFilePointer() != end) throw new IOException("zip central tail");
            java.util.Arrays.sort(entries, java.util.Comparator.comparingLong(e -> e.offset));
            long expectedOffset = 0;
            for (int i = 0; i < entries.length; i++) {
                guard.check(); RawEntry entry = entries[i];
                long next = i + 1 < entries.length ? entries[i + 1].offset : directory;
                if (entry.offset != expectedOffset || entry.offset < 0 || next > directory
                    || next - entry.offset < 30) throw new IOException("zip overlap/gap");
                file.seek(entry.offset);
                if (little32(file) != 0x04034b50L || little16(file) != entry.version
                    || little16(file) != entry.flags || little16(file) != entry.method)
                    throw new IOException("zip local header");
                little32(file); long crc = little32(file), compressed = little32(file), size = little32(file);
                int nameLength = little16(file), extraLength = little16(file);
                if (nameLength + extraLength > next - file.getFilePointer()) throw new IOException("zip local range");
                if (!entry.name.equals(zipName(file, nameLength))) throw new IOException("zip local name");
                zipExtra(file, extraLength);
                long dataEnd = file.getFilePointer() + entry.compressed;
                if (dataEnd > next) throw new IOException("zip data overlap");
                if ((entry.flags & 8) == 0) {
                    if (crc != entry.crc || compressed != entry.compressed || size != entry.size || dataEnd != next)
                        throw new IOException("zip local metadata");
                } else {
                    if ((crc != 0 && crc != entry.crc) || (compressed != 0 && compressed != entry.compressed)
                        || (size != 0 && size != entry.size) || (next - dataEnd != 12 && next - dataEnd != 16))
                        throw new IOException("zip descriptor range");
                    file.seek(dataEnd);
                    if (next - dataEnd == 16 && little32(file) != 0x08074b50L)
                        throw new IOException("zip descriptor signature");
                    if (little32(file) != entry.crc || little32(file) != entry.compressed || little32(file) != entry.size)
                        throw new IOException("zip descriptor metadata");
                }
                expectedOffset = next;
            }
        }
    }

    /** 标记流校验不解码 JPEG 像素；SOS 后只识别转义、重启与下一个标记，避免把熵数据当段长。 */
    static void validateJpeg(InputStream source, long size, ValidationGuard guard) throws IOException {
        if (size < 4 || size > MAX) throw new IOException("jpeg size");
        JpegInput input = new JpegInput(source, size, guard);
        if (input.read() != 255 || input.read() != 0xd8) throw new IOException("jpeg signature");
        int marker = -1, segments = 0, frameMarker = 0, restartInterval = 0;
        Set<Integer> components = new HashSet<>(), scanned = new HashSet<>();
        boolean scan = false;
        while (true) {
            guard.check();
            if (marker < 0) {
                if (input.read() != 255) throw new IOException("jpeg marker");
                do { marker = input.read(); } while (marker == 255);
            }
            if (marker == 0xd9) {
                if (!scan || !scanned.containsAll(components) || input.consumed != size || input.source.read() != -1)
                    throw new IOException("jpeg eoi/trailing");
                return;
            }
            if (++segments > 4096 || marker == 0 || marker == 0xd8 || marker == 1
                || marker >= 0xd0 && marker <= 0xd7) throw new IOException("jpeg marker order");
            int length = input.word() - 2;
            if (length < 0 || length > size - input.consumed) throw new IOException("jpeg segment range");
            if (marker == 0xc0 || marker == 0xc1 || marker == 0xc2) {
                if (frameMarker != 0 || length < 9) throw new IOException("jpeg sof");
                int precision = input.read(), height = input.word(), width = input.word(), count = input.read();
                if (precision != 8 || width == 0 || height == 0 || width > 8192 || height > 8192
                    || (long)width * height > 16777216 || count < 1 || count > 4 || length != 6 + 3 * count)
                    throw new IOException("jpeg dimensions/format");
                for (int i = 0; i < count; i++) {
                    int id = input.read(), sampling = input.read(), table = input.read();
                    if (!components.add(id) || (sampling >> 4) < 1 || (sampling >> 4) > 4
                        || (sampling & 15) < 1 || (sampling & 15) > 4 || table > 3) throw new IOException("jpeg components");
                }
                frameMarker = marker;
            } else if (marker == 0xda) {
                if (frameMarker == 0 || length < 6) throw new IOException("jpeg sos");
                int count = input.read(); Set<Integer> ids = new HashSet<>();
                if (count < 1 || count > components.size() || length != 4 + 2 * count) throw new IOException("jpeg scan components");
                for (int i = 0; i < count; i++) {
                    int id = input.read(), table = input.read();
                    if (!components.contains(id) || !ids.add(id) || (table >> 4) > 3 || (table & 15) > 3)
                        throw new IOException("jpeg scan tables");
                }
                int first = input.read(), last = input.read(), approximation = input.read();
                if (first > last || last > 63 || (approximation >> 4) > 13 || (approximation & 15) > 13
                    || (frameMarker != 0xc2 && (first != 0 || last != 63 || approximation != 0))
                    || (frameMarker == 0xc2 && (first == 0 ? last != 0 : count != 1))) throw new IOException("jpeg scan format");
                scanned.addAll(ids); scan = true;
                long entropy = 0; int restarts = 0;
                while (true) {
                    int value = input.read();
                    if (value != 255) { entropy++; continue; }
                    int fill = 0;
                    do { value = input.read(); if (++fill > 65536) throw new IOException("jpeg fill"); } while (value == 255);
                    if (value == 0) { if (fill != 1) throw new IOException("jpeg stuffing"); entropy++; continue; }
                    if (value >= 0xd0 && value <= 0xd7) {
                        if (restartInterval == 0 || entropy == 0 || value != 0xd0 + (restarts & 7)
                            || ++restarts > 65536) throw new IOException("jpeg restart");
                        entropy = 0; continue;
                    }
                    if (entropy == 0) throw new IOException("jpeg empty scan");
                    marker = value; break;
                }
                continue;
            } else if (marker == 0xdd) {
                if (length != 2) throw new IOException("jpeg dri");
                restartInterval = input.word();
            } else if (marker == 0xc4 || marker == 0xdb || marker == 0xfe || marker >= 0xe0 && marker <= 0xef) {
                if ((marker == 0xc4 || marker == 0xdb) && length == 0) throw new IOException("jpeg tables");
                for (int i = 0; i < length; i++) input.read();
            } else throw new IOException("jpeg unsupported marker");
            marker = -1;
        }
    }

    private static final class JpegInput {
        final InputStream source;
        final long size;
        final ValidationGuard guard;
        long consumed;
        JpegInput(InputStream source, long size, ValidationGuard guard) {
            this.source = new java.io.BufferedInputStream(source, 32768); this.size = size; this.guard = guard;
        }
        int read() throws IOException {
            if ((consumed & 32767) == 0) guard.check();
            if (consumed >= size) throw new IOException("jpeg truncated");
            int value = source.read();
            if (value < 0) throw new IOException("jpeg truncated");
            consumed++; return value;
        }
        int word() throws IOException { return read() << 8 | read(); }
    }

    /** 仅验证 PNG 容器结构，不创建 Bitmap、不解码像素；所有块必须完整、限量并通过 CRC。 */
    private void validatePng(InputStream source, long size, long job) throws IOException {
        validatePng(source, size, () -> check(job));
    }

    static void validatePng(InputStream source, long size, ValidationGuard guard) throws IOException {
        java.io.DataInputStream input = new java.io.DataInputStream(source);
        byte[] signature = new byte[8]; input.readFully(signature);
        byte[] png = {(byte)137, 80, 78, 71, 13, 10, 26, 10};
        if (!java.util.Arrays.equals(signature, png)) throw new IOException("png signature");
        long consumed = 8, idatBytes = 0; int chunks = 0, color = -1;
        boolean ihdr = false, palette = false, idat = false, endedIdat = false;
        byte[] buffer = new byte[32768];
        while (consumed < size) {
            guard.check();
            if (++chunks > 4096 || size - consumed < 12) throw new IOException("png chunk range");
            long bytes = Integer.toUnsignedLong(input.readInt()); byte[] type = new byte[4]; input.readFully(type);
            consumed += 12;
            if (bytes > MAX || bytes > size - consumed) throw new IOException("png chunk size");
            for (byte letter : type) if (!(letter >= 'A' && letter <= 'Z') && !(letter >= 'a' && letter <= 'z'))
                throw new IOException("png chunk type");
            if (type[2] < 'A' || type[2] > 'Z') throw new IOException("png reserved bit");
            String name = new String(type, StandardCharsets.US_ASCII);
            if (!ihdr && !"IHDR".equals(name)) throw new IOException("png first chunk");
            if (idat && !"IDAT".equals(name)) endedIdat = true;
            CRC32 crc = new CRC32(); crc.update(type);
            if ("IHDR".equals(name)) {
                if (ihdr || bytes != 13) throw new IOException("png ihdr");
                byte[] header = new byte[13]; input.readFully(header); crc.update(header);
                java.nio.ByteBuffer fields = java.nio.ByteBuffer.wrap(header);
                long width = Integer.toUnsignedLong(fields.getInt()), height = Integer.toUnsignedLong(fields.getInt());
                int depth = header[8] & 255; color = header[9] & 255;
                boolean depthAllowed = color == 0 ? depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16
                    : color == 3 ? depth == 1 || depth == 2 || depth == 4 || depth == 8
                    : (color == 2 || color == 4 || color == 6) && (depth == 8 || depth == 16);
                if (width == 0 || height == 0 || width > 8192 || height > 8192 || width * height > 16777216
                    || !depthAllowed || header[10] != 0 || header[11] != 0 || (header[12] != 0 && header[12] != 1))
                    throw new IOException("png dimensions/format");
                ihdr = true;
            } else {
                if ("PLTE".equals(name)) {
                    if (palette || idat || color == 0 || color == 4 || bytes == 0 || bytes > 768 || bytes % 3 != 0)
                        throw new IOException("png palette");
                    palette = true;
                } else if ("IDAT".equals(name)) {
                    if (endedIdat || (color == 3 && !palette)) throw new IOException("png idat order");
                    idat = true; idatBytes += bytes;
                } else if ("IEND".equals(name)) {
                    if (!idat || idatBytes == 0 || bytes != 0 || consumed != size) throw new IOException("png iend");
                } else if (type[0] >= 'A' && type[0] <= 'Z') throw new IOException("png unknown critical chunk");
                long left = bytes;
                while (left > 0) {
                    guard.check(); int count = (int)Math.min(left, buffer.length); input.readFully(buffer, 0, count);
                    crc.update(buffer, 0, count); left -= count;
                }
            }
            consumed += bytes;
            if (Integer.toUnsignedLong(input.readInt()) != crc.getValue()) throw new IOException("png chunk crc");
            if ("IEND".equals(name)) {
                if (input.read() != -1) throw new IOException("png trailing bytes");
                return;
            }
        }
        throw new IOException("png missing iend");
    }

    private void confirmApply() {
        if (busy || destroyed || spec == null || spec.profile == null || session == null || NativeStore.receiptState(session) != 1) return;
        final long confirmedGeneration = generation;
        confirmation = new AlertDialog.Builder(this).setTitle(R.string.wallpaper_confirm_title)
            .setMessage(getString(R.string.wallpaper_confirm, session.vin,
                zip != null ? zip.getName() : spec.fileName.isEmpty()
                    ? getString(R.string.wallpaper_not_provided) : spec.fileName,
                computedMd5.isEmpty() ? getString(R.string.wallpaper_hash_pending) : computedMd5))
            .setNegativeButton(R.string.wallpaper_cancel, null)
            .setPositiveButton(R.string.wallpaper_confirm_apply, (d, w) -> { if (generation == confirmedGeneration) startApply(); })
            .show();
    }

    private boolean currentJob(long job) {
        return !destroyed && generation == job && session != null
            && NativeStore.receiptState(session) == 1;
    }

    private void startApply() {
        if (busy || destroyed || spec == null || spec.profile == null || session == null || NativeStore.receiptState(session) != 1) return;
        final long job = ++generation;
        pipeline = true;
        if (!currentJob(job)) { show(job, R.string.wallpaper_stale); return; }
        // 在车机无互联网的网络建立前准备原包；仅本次明确确认会继续发送。
        if (zip == null) prepare(null);
        else connectVehicle(job);
    }

    private void connectVehicle(long job) {
        if (spec == null || spec.profile == null) { show(job, R.string.wallpaper_pairing_unavailable); return; }
        if (!currentJob(job)) { show(job, R.string.wallpaper_stale); return; }
        if (p2p != null) p2p.close();
        vehicleConnection = null;
        busy = true; controls(); progress.setIndeterminate(true);
        status.setText(R.string.wallpaper_connecting);
        deadline = 0;
        if (!transmissionPermission()) {
            permissionPending = true; permissionJob = job;
            status.setText(R.string.wallpaper_permission_waiting);
            try { requestPermissions(new String[]{manualMode ? android.Manifest.permission.ACCESS_FINE_LOCATION : VehicleP2pConnection.permission(this)}, WIFI_PERMISSION); }
            catch (RuntimeException unavailable) {
                permissionPending = false; show(job, R.string.wallpaper_permission_denied);
            }
            return;
        }
        if (manualMode) { transfer(job); return; }
        p2p = new VehicleP2pConnection(this, main, new VehicleP2pConnection.Listener() {
            @Override public void onConnected(long connectedJob, VehicleP2pConnection.Connection connection) {
                if (!currentJob(connectedJob)) { if (p2p != null) p2p.close(); return; }
                vehicleConnection = connection;
                transfer(connectedJob);
            }
            @Override public void onError(long failedJob, String code) {
                if (!currentJob(failedJob)) return;
                boolean unknown = transferring;
                cancel();
                show(generation, unknown ? R.string.wallpaper_result_unknown
                    : "permission".equals(code) ? R.string.wallpaper_permission_denied
                    : R.string.wallpaper_connect_failed);
            }
        });
        p2p.begin(spec.profile, spec.carIp, job, () -> currentJob(job));
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != WIFI_PERMISSION || !permissionPending) return;
        permissionPending = false;
        long job = permissionJob;
        if (!currentJob(job) || !pipeline) { cancel(); controls(); status.setText(R.string.wallpaper_stale); return; }
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED
            && transmissionPermission()) connectVehicle(job);
        else show(job, R.string.wallpaper_permission_denied);
    }

    private boolean transmissionPermission() {
        return manualMode ? checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            : VehicleP2pConnection.hasPermission(this);
    }

    private Socket wifiSocket(long job) throws Exception {
        check(job);
        VehicleP2pConnection.Connection route = vehicleConnection;
        if (!manualMode && route == null) throw new IOException("unverified connection");
        Socket connected = manualMode ? CouiWallpaperManualRoute.socket(this, spec.profile.ssid) : route.newSocket();
        synchronized (resources) {
            if (destroyed || job != generation) { connected.close(); throw new IOException("cancelled"); }
            socket = connected;
        }
        check(job); connected.connect(new InetSocketAddress(manualMode ? CAR : route.carIp, WallpaperWire.PORT), 7000);
        connected.setSoTimeout(15000); connected.setTcpNoDelay(true);
        return connected;
    }

    private void transfer(long job) {
        if (!currentJob(job) || zip == null || !manualMode && vehicleConnection == null) return;
        final File ready = zip;
        deadline = SystemClock.elapsedRealtime() + 120000;
        busy = true; transferring = true; controls(); progress.setIndeterminate(false); progress.setProgress(0);
        status.setText(R.string.wallpaper_connecting);
        // Socket 写阻塞也必须有总期限；关闭连接解除阻塞，不依赖 Future.interrupt 的平台实现。
        final Runnable timeout = () -> { if (!destroyed && job == generation && busy) closeResources(); };
        main.postDelayed(timeout, 120000);
        io.execute(() -> {
            boolean[] requestStarted = {false};
            int result = R.string.wallpaper_connect_failed;
            try {
                check(job); validate(ready, job);
                Socket connected = wifiSocket(job); check(job);
                // Wire 的哈希与 ACK 等待期间可能切换账号；每次真实写入前再校验，不能只信进度回调。
                java.io.OutputStream guarded = new java.io.FilterOutputStream(connected.getOutputStream()) {
                    @Override public void write(int value) throws IOException { check(job); out.write(value); }
                    @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                        check(job); out.write(bytes, offset, length);
                    }
                    @Override public void flush() throws IOException { check(job); out.flush(); }
                };
                WallpaperWire wire = new WallpaperWire(connected.getInputStream(), guarded);
                // INFO 的 write/flush 本身也可能只写了一部分后失败：连接后即保守标为结果未知。
                requestStarted[0] = true;
                wire.transfer(ready, spec.wallpaperNum, spec.displayWallpaperSet, (stage, sent, total) -> {
                    check(job);
                    if (stage == WallpaperWire.Stage.WAITING_INFO_ACK) requestStarted[0] = true;
                    int label;
                    switch (stage) {
                        case HASHING: label = R.string.wallpaper_preparing; break;
                        case SENDING: label = R.string.wallpaper_sending; break;
                        case VERIFIED: label = R.string.wallpaper_verifying; break;
                        default: label = R.string.wallpaper_verifying;
                    }
                    report(job, label, sent, total);
                });
                check(job); result = R.string.wallpaper_verified;
            } catch (Exception failure) {
                result = requestStarted[0] ? R.string.wallpaper_result_unknown : R.string.wallpaper_connect_failed;
            } finally {
                main.removeCallbacks(timeout); closeResources(job);
                if (job == generation) transferring = false;
            }
            show(job, result);
        });
    }

    private void report(long job, int label, long sent, long total) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastProgress < 100 && sent != total) return;
        lastProgress = now;
        main.post(() -> {
            if (destroyed || job != generation) return;
            progress.setIndeterminate(total <= 0);
            if (total > 0) progress.setProgress((int)Math.min(100, sent * 100 / total));
            status.setText(label == R.string.wallpaper_download_progress || label == R.string.wallpaper_sending
                ? getString(label, sent, total > 0 ? Long.toString(total) : getString(R.string.wallpaper_not_provided))
                : getString(label));
        });
    }

    private void show(long job, int label) {
        main.post(() -> {
            if (destroyed || job != generation) return;
            busy = false; pipeline = false; permissionPending = false; progress.setIndeterminate(false);
            if (preparationTimeout != null) main.removeCallbacks(preparationTimeout);
            if (p2p != null) { p2p.close(); p2p = null; }
            vehicleConnection = null;
            fallback = label != R.string.wallpaper_verified;
            // 完成回执在主线程再判旧；身份切换不能把旧车的 VERIFIED 显示成当前车成功。
            int visible = label;
            if (label == R.string.wallpaper_verified && NativeStore.receiptState(session) != 1)
                visible = R.string.wallpaper_stale;
            if (visible == R.string.wallpaper_verified) {
                Intent receipt = CouiWallpaperReceipt.verified(this, session, wallpaperId);
                if (receipt == null) visible = R.string.wallpaper_stale;
                else { setResult(RESULT_OK, receipt); finish(); return; }
            }
            status.setText(visible); controls();
            if (visible == R.string.wallpaper_stale) { fetch.setEnabled(false); pick.setEnabled(false); apply.setEnabled(false); }
        });
    }

    private void closeResources(long job) {
        synchronized (resources) { if (generation == job) closeResources(); }
    }

    private void closeResources() {
        synchronized (resources) {
            Socket old = socket; socket = null; if (old != null) try { old.close(); } catch (IOException ignored) { }
            InputStream input = activeInput; activeInput = null;
            if (input != null) try { input.close(); } catch (IOException ignored) { }
            HttpsURLConnection connection = download; download = null; if (connection != null) connection.disconnect();
        }
    }

    private void cancel() {
        ++generation; closeResources(); busy = false; transferring = false;
        pipeline = false; permissionPending = false; vehicleConnection = null;
        if (preparationTimeout != null) main.removeCallbacks(preparationTimeout);
        if (p2p != null) { p2p.close(); p2p = null; }
    }

    @Override protected void onStop() {
        super.onStop();
        if (confirmation != null) confirmation.dismiss();
        // 系统权限弹窗可暂离；除此之外自动管线不在不可见页面继续修改车辆。
        if (busy && !permissionPending) {
            boolean unknown = transferring;
            cancel(); fallback = true; controls();
            status.setText(unknown ? R.string.wallpaper_result_unknown : R.string.wallpaper_connect_failed);
        }
    }

    @Override public void onBackPressed() {
        if (!busy) { super.onBackPressed(); return; }
        new AlertDialog.Builder(this).setTitle(R.string.wallpaper_leave_title)
            .setMessage(R.string.wallpaper_leave_message).setNegativeButton(R.string.wallpaper_wait, null)
            .setPositiveButton(R.string.wallpaper_leave, (d, w) -> { cancel(); finish(); }).show();
    }

    @Override protected void onDestroy() {
        destroyed = true; cancel(); main.removeCallbacksAndMessages(null); io.shutdownNow();
        if (confirmation != null) confirmation.dismiss();
        // 只清理由本页创建的独立目录；延迟到 actor 结束，避免仍在写文件时提前删除。
        final File directory = ownedDirectory;
        if (directory != null) {
            Thread cleanup = new Thread(() -> {
                try { io.awaitTermination(20, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                File[] children = directory.listFiles();
                if (children != null) for (File child : children) if (child.isFile()) child.delete();
                directory.delete();
            }, "wallpaper-cleanup");
            cleanup.setDaemon(true); cleanup.start();
        }
        super.onDestroy();
    }
}
