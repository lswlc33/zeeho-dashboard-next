package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Process;
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** 只监督现有后台服务；root 授权即启用，服务业务仍由原应用条件控制。 */
final class RootSupervisor {
    static final int PROTOCOL = RootSupervisorProtocol.VERSION;
    static final long FRESH_MS = RootSupervisorProtocol.FRESH_MS;
    private static final ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "root-supervisor-check"); t.setDaemon(true); return t;
    });
    private static final CountDownLatch SERVER_READY = new CountDownLatch(1);
    private static final java.util.concurrent.atomic.AtomicBoolean CHECK_QUEUED = new java.util.concurrent.atomic.AtomicBoolean();
    private static final Object AUTH = new Object();
    private static volatile boolean initialized, rootGranted, checking;
    // 拒绝跨进程保留；握手只能证明 root 对端存在，不能清除管理器刚拒绝的结果。
    private static boolean authorizationDenied, authorizationVerifying;
    private static long authorizationEpoch, authorizationVerifiedAt;
    private static volatile long lastSeen, lastRecovery, nextProbe;
    private static volatile String reason = "not_granted", cachedPolicy = "";
    private static RootSupervisorProtocol.Commands commands = RootSupervisorProtocol::run;
    private static Context app;
    private static String instance;
    private static volatile LocalServerSocket server;

    static synchronized void initialize(Context context) {
        if (initialized) return;
        app = context.getApplicationContext();
        instance = java.util.UUID.randomUUID().toString();
        synchronized (AUTH) {
            authorizationDenied = app.getSharedPreferences("root_supervisor", 0).getBoolean("authorizationDenied", false);
        }
        initialized = true;
        Thread listener = new Thread(() -> {
            try {
                server = new LocalServerSocket(socketName(Process.myUid()));
                SERVER_READY.countDown();
                for (;;) {
                    try (LocalSocket socket = server.accept()) {
                        socket.setSoTimeout(3000);
                        int peerUid = socket.getPeerCredentials().getUid();
                        if (peerUid != 0) continue;
                        JSONObject hello = new JSONObject(readLine(socket.getInputStream()));
                        JSONObject p = policy();
                        if (!RootSupervisorProtocol.hello(hello, p, peerUid)) continue;
                        synchronized (AUTH) {
                            if (authorizationVerifying || p.optLong("authorizationEpoch", -1L) != authorizationEpoch) continue;
                            if (p.optBoolean("enabled") && !RootSupervisorProtocol.sameAuthorization(hello, p)) continue;
                        }
                        p.put("challenge", java.util.UUID.randomUUID().toString());
                        writeLine(socket.getOutputStream(), p.toString());
                        // disabled 回复用于通知既有 daemon 退出，不接受它再回 ACK 解除拒绝。
                        if (!p.optBoolean("enabled")) continue;
                        if (!RootSupervisorProtocol.acknowledged(new JSONObject(readLine(socket.getInputStream())), p)) continue;
                        synchronized (AUTH) {
                            if (authorizationDenied || authorizationVerifying || p.optLong("authorizationEpoch", -1L) != authorizationEpoch) continue;
                            cachedPolicy = p.toString();
                            rootGranted = true;
                            lastSeen = SystemClock.elapsedRealtime();
                            lastRecovery = hello.optLong("lastRecoveryAt", 0L);
                            reason = "";
                            // 不刷新 authorizationVerifiedAt：心跳不能无限延长 su 授权复核。
                            rememberGrant(true);
                        }
                    } catch (Exception failure) { android.util.Log.w("RootSupervisor", "handshake_failed", failure); }
                }
            } catch (IOException failure) {
                reason = "socket_failed";
                android.util.Log.w("RootSupervisor", reason, failure);
            } finally { SERVER_READY.countDown(); }
        }, "root-supervisor-link");
        listener.setDaemon(true); listener.start();
        IO.scheduleWithFixedDelay(() -> reconcile(false), 1, 30, TimeUnit.SECONDS);
    }

    static String socketName(int uid) { return RootSupervisorProtocol.socketName(uid); }
    static boolean enabled() { return rootGranted; }

    /** 生命周期不首次申请 su；Magisk 仅在本 APP 曾实测成功后复核，撤销/过期仍可能由管理器询问。 */
    static void check(Context context) { enqueue(context, false); }
    /** 用户主动重验必须执行 su；既有新鲜连接也不能跳过。 */
    static void request(Context context) { enqueue(context, true); }
    private static void enqueue(Context context, boolean requested) {
        initialize(context);
        if (requested) {
            IO.execute(() -> reconcile(true));
        } else if (CHECK_QUEUED.compareAndSet(false, true)) {
            IO.execute(() -> { try { reconcile(false); } finally { CHECK_QUEUED.set(false); } });
        }
    }
    /** 保留旧桥接入口；授权事实没有单独的关闭开关。撤销权限应在 root 管理器完成。 */
    static void setEnabled(Context context, boolean value) { if (value) request(context); else check(context); }

    private static void rememberGrant(boolean value) {
        // 仅记录本 App 曾实测成功，不能替代当前管理器授权；调用者必须持有 AUTH。
        app.getSharedPreferences("root_supervisor", 0).edit().putBoolean("enabled", value)
            .putBoolean("confirmedGrant", value).apply();
    }
    private static JSONObject policy() throws Exception {
        boolean bg = NativeStore.backgroundEnabled(app);
        boolean configured = NativeStore.monitorConfigured(app);
        boolean legacy = KeepaliveModule.detect(app).optBoolean("installed");
        boolean allowed;
        long epoch;
        synchronized (AUTH) { allowed = !authorizationDenied; epoch = authorizationEpoch; }
        long now = SystemClock.elapsedRealtime();
        return new JSONObject().put("protocol", PROTOCOL).put("instance", instance)
            .put("package", app.getPackageName()).put("uid", Process.myUid()).put("apk", app.getApplicationInfo().sourceDir)
            .put("authorizationEpoch", epoch).put("revision", java.util.UUID.randomUUID().toString())
            // 未被拒绝的新 App 进程允许已有 daemon 重新握手；拒绝后只有新的 su 成功能解除。
            .put("enabled", allowed).put("watch", allowed && bg && configured && !legacy)
            .put("reason", !allowed ? "not_granted" : legacy ? "legacy_module" : !bg ? "background_disabled" : !configured ? "unconfigured" : "")
            .put("pid", Process.myPid()).put("monitorRunning", MonitorService.isRunning())
            .put("cooldownUntil", Math.max(MonitorService.supervisorRetryAt(), retryAt()))
            .put("elapsed", now).put("expiresAt", now + RootSupervisorProtocol.POLICY_LEASE_MS).put("at", System.currentTimeMillis());
    }
    private static void publishPolicy() throws Exception {
        JSONObject p = policy();
        cachedPolicy = p.toString();
        savePolicy(p);
    }
    private static void rejectAuthorization() throws Exception {
        synchronized (AUTH) {
            authorizationDenied = true;
            authorizationVerifying = false;
            authorizationEpoch++;
            authorizationVerifiedAt = 0;
            rootGranted = false;
            lastSeen = 0;
            reason = "not_granted";
            // 同步落盘，进程重启也不能被旧 root hello 冲掉拒绝结果。
            boolean saved = app.getSharedPreferences("root_supervisor", 0).edit().putBoolean("enabled", false)
                .putBoolean("confirmedGrant", false).putBoolean("authorizationDenied", true).commit();
            if (!saved) android.util.Log.w("RootSupervisor", "denial_persistence_failed", new IOException("preferences"));
        }
        publishPolicy();
    }

    private static void reconcile(boolean requested) {
        try {
            publishPolicy();
            long now = SystemClock.elapsedRealtime();
            synchronized (AUTH) {
                if (!requested && fresh() && RootSupervisorProtocol.authorizationFresh(now, authorizationVerifiedAt)) { reason = ""; return; }
                if (!requested && authorizationDenied) return;
            }
            if (checking || (!requested && now < nextProbe)) return;
            checking = true;
            nextProbe = now + RootSupervisorProtocol.AUTH_FRESH_MS;
            String manager = "";
            try { manager = commands.run(new String[]{"su", "-v"}, 1500); }
            catch (Exception missing) {
                if (!requested) { if (!fresh()) { rootGranted = false; reason = "not_granted"; } return; }
            }
            boolean confirmedBefore = app.getSharedPreferences("root_supervisor", 0).getBoolean("confirmedGrant", false);
            if (!requested && !RootSupervisorProtocol.automaticProbe(manager, confirmedBefore)) {
                if (!fresh()) { rootGranted = false; reason = "needs_request"; }
                return;
            }
            synchronized (AUTH) { authorizationVerifying = true; authorizationEpoch++; }
            String granted;
            try { granted = commands.run(new String[]{"su", "-c", "id -u"}, requested ? 60_000L : 4000L).trim(); }
            catch (Exception denied) { rejectAuthorization(); return; }
            if (!"0".equals(granted)) { rejectAuthorization(); return; }
            synchronized (AUTH) {
                authorizationDenied = false;
                authorizationVerifying = false;
                authorizationVerifiedAt = SystemClock.elapsedRealtime();
                rootGranted = true;
                app.getSharedPreferences("root_supervisor", 0).edit().putBoolean("authorizationDenied", false).commit();
                rememberGrant(true);
            }
            // su 等待期间后台条件可能变化；成功后刷新代次和租约，拒绝策略也只在此解除。
            publishPolicy();
            if (fresh()) { reason = ""; return; }
            if (!SERVER_READY.await(1500, TimeUnit.MILLISECONDS) || server == null) { reason = "socket_failed"; return; }
            String apk = app.getApplicationInfo().sourceDir;
            File log = new File(app.getNoBackupFilesDir(), "root-supervisor-start.log");
            try (FileOutputStream out = new FileOutputStream(log)) { out.getFD().sync(); }
            String command = RootSupervisorProtocol.launch(app.getPackageName(), Process.myUid(), apk,
                controlFile().getAbsolutePath(), log.getAbsolutePath());
            reason = "start_failed";
            // 升级旧 daemon 或被拒绝的 daemon 可能仍短暂持锁；在同一握手窗口内重试启动。
            long deadline = SystemClock.elapsedRealtime() + 7000, nextLaunch = 0;
            while (!fresh() && SystemClock.elapsedRealtime() < deadline) {
                long tick = SystemClock.elapsedRealtime();
                if (tick >= nextLaunch) {
                    try { commands.run(new String[]{"su", "-c", command}, 4000); }
                    catch (Exception deniedDuringLaunch) { rejectAuthorization(); return; }
                    nextLaunch = tick + 2000;
                }
                if (!fresh()) Thread.sleep(100);
            }
            if (!fresh()) reason = "handshake_timeout";
        } catch (Exception failure) {
            synchronized (AUTH) { if (!authorizationDenied) reason = "start_failed"; }
            android.util.Log.w("RootSupervisor", reason, failure);
        } finally {
            synchronized (AUTH) { authorizationVerifying = false; }
            checking = false;
        }
    }

    private static File controlFile() { return new File(app.getNoBackupFilesDir(), "root-supervisor.json"); }
    private static void savePolicy(JSONObject p) throws Exception {
        File target = controlFile();
        File temp = File.createTempFile("supervisor-", ".tmp", target.getParentFile());
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(p.toString().getBytes(StandardCharsets.UTF_8)); out.getFD().sync();
            }
            android.system.Os.rename(temp.getPath(), target.getPath());
        } finally { temp.delete(); }
    }

    static long retryAt() {
        if (app == null) return 0;
        android.content.SharedPreferences p = app.getSharedPreferences("root_supervisor", 0);
        int boot = android.provider.Settings.Global.getInt(app.getContentResolver(), "boot_count", -1);
        return boot >= 0 && p.getInt("cooldownBoot", -2) == boot ? p.getLong("cooldownUntil", 0) : 0;
    }
    static void coolingDown(Context context, long until) {
        initialize(context);
        IO.execute(() -> {
            int boot = android.provider.Settings.Global.getInt(app.getContentResolver(), "boot_count", -1);
            app.getSharedPreferences("root_supervisor", 0).edit().putInt("cooldownBoot", boot).putLong("cooldownUntil", until).commit();
            reconcile(false);
        });
    }
    private static boolean fresh() { return lastSeen > 0 && RootSupervisorProtocol.fresh(SystemClock.elapsedRealtime(), lastSeen); }
    static String status(Context context) {
        initialize(context);
        try {
            boolean running = fresh();
            JSONObject p = cachedPolicy.isEmpty() ? new JSONObject() : new JSONObject(cachedPolicy);
            boolean active = running && rootGranted && p.optBoolean("watch");
            return new JSONObject().put("supported", true).put("mode", "supervisor").put("enabled", rootGranted)
                .put("rootGranted", rootGranted).put("running", running).put("installed", running)
                .put("active", active).put("monitorRunning", MonitorService.isRunning())
                .put("coolingDown", SystemClock.elapsedRealtime() < Math.max(MonitorService.supervisorRetryAt(), retryAt()))
                .put("at", running ? System.currentTimeMillis() - (SystemClock.elapsedRealtime() - lastSeen) : 0)
                .put("lastRecoveryAt", lastRecovery).put("reason", running ? p.optString("reason") : reason)
                .put("state", checking ? "checking" : running ? active ? "running" : "paused"
                    : rootGranted ? "failed" : "unavailable").toString();
        } catch (Exception ignored) { return "{}"; }
    }
    static String readLine(InputStream in) throws IOException { return RootSupervisorProtocol.readLine(in); }
    static void writeLine(OutputStream out, String text) throws IOException { RootSupervisorProtocol.writeLine(out, text); }
    static String quote(String text) { return RootSupervisorProtocol.quote(text); }
    static String run(String[] command, long timeout) throws Exception { return RootSupervisorProtocol.run(command, timeout); }
}
