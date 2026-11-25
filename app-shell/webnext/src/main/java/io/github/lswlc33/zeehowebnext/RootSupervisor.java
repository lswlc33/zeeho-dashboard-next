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

/** 只监督现有后台服务；记录、身份和通知仍在原应用进程里执行。 */
final class RootSupervisor {
    static final int PROTOCOL = 1;
    static final long FRESH_MS = 90_000L;
    private static final ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "root-supervisor-check"); t.setDaemon(true); return t;
    });
    private static volatile boolean initialized, rootGranted, checking, monitorRunning, active;
    private static volatile long lastSeen, lastRecovery, nextProbe;
    private static final java.util.concurrent.atomic.AtomicBoolean CHECK_QUEUED = new java.util.concurrent.atomic.AtomicBoolean();
    private static volatile String reason = "not_granted", cachedPolicy = "";
    private static Context app;
    private static String instance;
    private static LocalServerSocket server;

    static synchronized void initialize(Context context) {
        if (initialized) return;
        initialized = true;
        app = context.getApplicationContext();
        instance = java.util.UUID.randomUUID().toString();
        Thread listener = new Thread(() -> {
            try {
                server = new LocalServerSocket(socketName(Process.myUid()));
                for (;;) {
                    try (LocalSocket socket = server.accept()) {
                        socket.setSoTimeout(2500);
                        // 本地 socket 名字公开；只接受真实 root 对端，不能用文件标记冒认运行中。
                        if (socket.getPeerCredentials().getUid() != 0) continue;
                        JSONObject hello = new JSONObject(readLine(socket.getInputStream()));
                        if (hello.optInt("protocol") != PROTOCOL || !app.getApplicationInfo().sourceDir.equals(hello.optString("apk"))) continue;
                        if (cachedPolicy.isEmpty()) continue;
                        JSONObject policy = new JSONObject(cachedPolicy);
                        long age = SystemClock.elapsedRealtime() - policy.optLong("elapsed", -1L);
                        if (age < 0 || age >= FRESH_MS) continue;
                        rootGranted = true;
                        monitorRunning = policy.optBoolean("monitorRunning");
                        active = policy.optBoolean("watch");
                        reason = policy.optString("reason");
                        writeLine(socket.getOutputStream(), policy.toString());
                        lastSeen = SystemClock.elapsedRealtime();
                        lastRecovery = hello.optLong("lastRecoveryAt", 0L);
                    } catch (Exception ignored) { }
                }
            } catch (IOException failure) { reason = "start_failed"; }
        }, "root-supervisor-link");
        listener.setDaemon(true); listener.start();
        IO.scheduleWithFixedDelay(() -> reconcile(false), 1, 30, TimeUnit.SECONDS);
    }

    static String socketName(int uid) { return "zeeho.supervisor.app." + uid; }
    static boolean enabled() { return app != null && app.getSharedPreferences("root_supervisor", 0).getBoolean("enabled", false); }

    static void check(Context context) {
        initialize(context);
        if (CHECK_QUEUED.compareAndSet(false, true)) IO.execute(() -> {
            try { reconcile(true); } finally { CHECK_QUEUED.set(false); }
        });
    }

    static void setEnabled(Context context, boolean enabled) {
        initialize(context);
        IO.execute(() -> {
            if (!app.getSharedPreferences("root_supervisor", 0).edit().putBoolean("enabled", enabled).commit()) {
                reason = "save_failed"; return;
            }
            reconcile(true);
        });
    }

    private static JSONObject policy() throws Exception {
        boolean bg = NativeStore.backgroundEnabled(app);
        boolean configured = NativeStore.monitorConfigured(app);
        boolean legacy = KeepaliveModule.detect(app).optBoolean("installed");
        boolean watching = enabled() && bg && configured && !legacy;
        return new JSONObject().put("protocol", PROTOCOL).put("instance", instance)
            .put("enabled", enabled()).put("watch", watching)
            .put("reason", !enabled() ? "disabled" : legacy ? "legacy_module" : !bg ? "background_disabled" : !configured ? "unconfigured" : "")
            .put("pid", Process.myPid()).put("monitorRunning", MonitorService.isRunning())
            .put("cooldownUntil", Math.max(MonitorService.supervisorRetryAt(), retryAt()))
            .put("elapsed", SystemClock.elapsedRealtime()).put("at", System.currentTimeMillis());
    }

    private static void reconcile(boolean requested) {
        try {
            JSONObject p = policy();
            monitorRunning = p.optBoolean("monitorRunning");
            active = p.optBoolean("watch");
            cachedPolicy = p.toString();
            savePolicy(p);
            if (!enabled()) { reason = "disabled"; return; }
            if (fresh()) return;
            long now = SystemClock.elapsedRealtime();
            if (requested && !fresh() && !checking && now >= nextProbe - 14 * 60_000L) nextProbe = 0;
            if (now < nextProbe || checking) return;
            checking = true;
            // 未授权不循环申请；su 的提示行为由管理器决定，退出码和 UID 都要核对。
            nextProbe = now + 15 * 60_000L;
            // -v 只读取版本，不申请授权；未知/会弹授权框的管理器不做实际 su 探测。
            String manager = run(new String[]{"su", "-v"}, 1500).toLowerCase(java.util.Locale.ROOT);
            if (!(manager.contains("kernelsu") || manager.contains("ksu") || manager.contains("apatch"))) {
                rootGranted = false; reason = "unsupported_manager"; return;
            }
            String granted;
            try { granted = run(new String[]{"su", "-c", "id -u"}, 4000).trim(); }
            catch (Exception denied) { rootGranted = false; reason = "not_granted"; return; }
            if (!granted.equals("0")) {
                rootGranted = false; reason = "not_granted"; return;
            }
            rootGranted = true;
            String apk = app.getApplicationInfo().sourceDir;
            String command = "CLASSPATH=" + quote(apk) + " /system/bin/toybox nohup /system/bin/app_process /system/bin --nice-name=zeeho_supervisor_"
                + Process.myUid() + " io.github.lswlc33.zeehowebnext.RootSupervisorDaemon "
                + quote(app.getPackageName()) + " " + Process.myUid() + " " + quote(apk) + " "
                + quote(controlFile().getAbsolutePath()) + " </dev/null >/dev/null 2>&1 &";
            reason = "start_failed";
            run(new String[]{"su", "-c", command}, 4000);
            // fork/命令退出不代表启动成功：必须等 root socket 握手再报告运行。
            long deadline = SystemClock.elapsedRealtime() + 5000;
            while (!fresh() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100);
            if (!fresh()) nextProbe = SystemClock.elapsedRealtime() + 60_000L;
        } catch (Exception failure) { reason = "start_failed"; }
        finally { checking = false; }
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

    private static boolean fresh() { long age = SystemClock.elapsedRealtime() - lastSeen; return lastSeen > 0 && age >= 0 && age < FRESH_MS; }
    static String status(Context context) {
        initialize(context);
        try {
            boolean running = fresh();
            return new JSONObject().put("supported", true).put("mode", "supervisor").put("enabled", enabled())
                .put("rootGranted", rootGranted).put("running", running).put("installed", running)
                .put("active", running && active && enabled()).put("monitorRunning", monitorRunning)
                .put("at", running ? System.currentTimeMillis() - (SystemClock.elapsedRealtime() - lastSeen) : 0)
                .put("lastRecoveryAt", lastRecovery).put("reason", reason)
                .put("state", !enabled() ? "disabled" : checking ? "checking" : running ? active ? "running" : "paused"
                    : rootGranted ? "failed" : "unavailable").toString();
        } catch (Exception ignored) { return "{}"; }
    }

    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != -1;) {
            if (c == '\n') return out.toString(StandardCharsets.UTF_8.name());
            if (out.size() >= 4096) throw new IOException("oversize"); out.write(c);
        }
        throw new EOFException();
    }
    static void writeLine(OutputStream out, String text) throws IOException { out.write((text + "\n").getBytes(StandardCharsets.UTF_8)); out.flush(); }
    static String quote(String text) { return "'" + text.replace("'", "'\\''") + "'"; }
    static String run(String[] command, long timeout) throws Exception {
        java.lang.Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] chunk = new byte[512]; int n;
                while ((n = in.read(chunk)) >= 0) if (bytes.size() < 4096) bytes.write(chunk, 0, Math.min(n, 4096 - bytes.size()));
            } catch (IOException ignored) { }
        }, "root-command-output"); reader.setDaemon(true); reader.start();
        try {
            if (!process.waitFor(timeout, TimeUnit.MILLISECONDS)) throw new IOException("timeout");
            reader.join(500);
            if (process.exitValue() != 0) throw new IOException("command_failed");
            return bytes.toString(StandardCharsets.UTF_8.name());
        } finally { process.destroy(); }
    }
}
