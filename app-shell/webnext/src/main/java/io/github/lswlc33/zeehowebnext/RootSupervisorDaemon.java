package io.github.lswlc33.zeehowebnext;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** app_process 的 root 入口；只引用最小协议，不能初始化 App 执行器和业务仓库。 */
public final class RootSupervisorDaemon {
    private RootSupervisorDaemon() { }

    public static void main(String[] args) {
        if (Process.myUid() != 0 || args.length != 4) return;
        String pkg = args[0], apk = args[2];
        try {
            int uid = Integer.parseInt(args[1]);
            if (!RootSupervisorProtocol.validIdentity(pkg, uid) || !new File(apk).isFile()) {
                System.err.println("root_supervisor: invalid_identity_or_apk"); return;
            }
            File control = new File(args[3]);
            if (!control.getCanonicalPath().equals(new File(RootSupervisorProtocol.controlPath(pkg, uid)).getCanonicalPath())
                || Os.lstat(control.getParent()).st_uid != uid) {
                System.err.println("root_supervisor: invalid_control_path"); return;
            }
            try { Os.setsid(); } catch (Exception ignored) { }
            try (FileOutputStream lockFile = new FileOutputStream(new File(control.getParentFile(), "root-supervisor.lock"), true);
                 java.nio.channels.FileLock lock = lockFile.getChannel().tryLock()) {
                if (lock == null) { System.err.println("root_supervisor: already_started"); return; }
                protectSelf();
                supervise(pkg, uid, new File(apk), control);
            }
        } catch (Exception failure) {
            System.err.println("root_supervisor: startup_failed");
            failure.printStackTrace(System.err);
        }
    }

    /** 从 main 校验身份并持锁后调用；独立测试直接执行同一循环，只替换 Android 边界。 */
    static void supervise(String pkg, int uid, File apk, File control) throws Exception {
        long lastRecovery = 0, nextRecovery = SystemClock.elapsedRealtime() + 60_000L;
        long delay = 60_000L;
        boolean loggedUnavailable = false;
        while (apk.isFile() && control.getParentFile().isDirectory()) {
            // 水位必须在读取之前取得，不能在处理完成后才记下新版本而漏掉变化。
            long modifiedBefore = control.lastModified(), sizeBefore = control.length();
            JSONObject observed = readPolicy(control, uid, pkg, apk.getPath());
            if (observed == null || !observed.optBoolean("enabled")) return;
            JSONObject policy = observed;
            boolean linked = false;
            try (LocalSocket socket = new LocalSocket()) {
                socket.connect(new LocalSocketAddress(RootSupervisorProtocol.socketName(uid)));
                socket.setSoTimeout(3000);
                int peerUid = socket.getPeerCredentials().getUid();
                if (peerUid != uid) throw new IOException("peer_uid");
                RootSupervisorProtocol.writeLine(socket.getOutputStream(), new JSONObject()
                    .put("protocol", RootSupervisorProtocol.VERSION).put("package", pkg).put("uid", uid)
                    .put("instance", policy.optString("instance")).put("apk", apk.getPath())
                    .put("authorizationEpoch", policy.optLong("authorizationEpoch", -1L))
                    .put("lastRecoveryAt", lastRecovery).toString());
                JSONObject received = new JSONObject(RootSupervisorProtocol.readLine(socket.getInputStream()));
                if (!RootSupervisorProtocol.reply(received, policy, peerUid, SystemClock.elapsedRealtime()))
                    throw new IOException("stale_or_invalid_policy");
                if (!received.optBoolean("enabled")) return;
                RootSupervisorProtocol.writeLine(socket.getOutputStream(), new JSONObject()
                    .put("protocol", RootSupervisorProtocol.VERSION).put("ack", received.optString("challenge")).toString());
                policy = received;
                linked = true;
            } catch (Exception unavailable) {
                if (!loggedUnavailable) {
                    System.err.println("root_supervisor: link " + unavailable.getClass().getSimpleName());
                    loggedUnavailable = true;
                }
            }
            // 握手等待期间可能刚撤权、换 APK 或写入新策略，恢复服务前再读一次。
            int latest = policyState(apk, control, uid, pkg, observed, modifiedBefore, sizeBefore);
            if (latest == STOP) return;
            if (latest == CHANGED) continue;
            long now = SystemClock.elapsedRealtime();
            if (policy.optBoolean("watch") && now >= nextRecovery
                && (!linked || !policy.optBoolean("monitorRunning"))
                && now >= policy.optLong("cooldownUntil", 0L)) {
                // root 直接调用系统服务；MonitorService 仍复核后台开关、身份及配额。
                try {
                    String result = RootSupervisorProtocol.run(new String[]{"/system/bin/am", "start-foreground-service", "--user",
                        String.valueOf(uid / 100000), "-n", pkg + "/io.github.lswlc33.zeehowebnext.MonitorService"}, 8000);
                    if (!result.contains("Error:") && !result.contains("Exception")) lastRecovery = System.currentTimeMillis();
                    else System.err.println("root_supervisor: service_start_rejected");
                } catch (Exception failure) { System.err.println("root_supervisor: service_start_failed"); }
                nextRecovery = now + delay;
                delay = Math.min(15 * 60_000L, delay * 2);
            } else if (linked && policy.optBoolean("monitorRunning")) {
                delay = 60_000L;
                nextRecovery = now + 60_000L;
            }
            if (!awaitPolicy(apk, control, uid, pkg, observed, modifiedBefore, sizeBefore)) return;
        }
    }

    static final int STOP = 0, UNCHANGED = 1, CHANGED = 2;
    static int policyState(File apk, File control, int uid, String pkg, JSONObject observed,
                           long modifiedBefore, long sizeBefore) {
        if (!apk.isFile()) return STOP;
        JSONObject current = readPolicy(control, uid, pkg, apk.getPath());
        if (current == null || !current.optBoolean("enabled")) return STOP;
        // revision 还覆盖同毫秒、相同长度的原子替换，不能只依赖 lastModified。
        return control.lastModified() != modifiedBefore || control.length() != sizeBefore
            || !current.optString("revision").equals(observed.optString("revision"))
            || !current.optString("instance").equals(observed.optString("instance")) ? CHANGED : UNCHANGED;
    }
    static boolean awaitPolicy(File apk, File control, int uid, String pkg, JSONObject observed,
                               long modifiedBefore, long sizeBefore) throws InterruptedException {
        for (int i = 0; i < 30; i++) {
            int state = policyState(apk, control, uid, pkg, observed, modifiedBefore, sizeBefore);
            if (state == STOP) return false;
            if (state == CHANGED) return true;
            // 每秒复核 APK、策略身份、拒绝位与租约；不会持锁睡满 30 秒才响应升级。
            Thread.sleep(1000L);
        }
        return true;
    }

    static JSONObject readPolicy(File file, int uid, String pkg, String apk) {
        try {
            for (int attempt = 0; attempt < 3; attempt++) {
                long modifiedBefore = file.lastModified(), sizeBefore = file.length();
                if (Os.lstat(file.getPath()).st_uid != uid || sizeBefore > 4096) return null;
                byte[] bytes = new byte[4097]; int total = 0, count;
                try (InputStream in = new FileInputStream(file)) {
                    while (total < bytes.length && (count = in.read(bytes, total, bytes.length - total)) > 0) total += count;
                }
                if (total > 4096) return null;
                if (file.lastModified() != modifiedBefore || file.length() != sizeBefore) continue;
                JSONObject value = new JSONObject(new String(bytes, 0, total, StandardCharsets.UTF_8));
                return RootSupervisorProtocol.identity(value, pkg, uid, apk)
                    && RootSupervisorProtocol.validLease(value, SystemClock.elapsedRealtime())
                    && !value.optString("revision").isEmpty() ? value : null;
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static void protectSelf() {
        try (FileOutputStream out = new FileOutputStream("/proc/self/oom_score_adj")) {
            out.write("-1000".getBytes(StandardCharsets.US_ASCII));
        } catch (Exception ignored) { }
        for (String dir : new String[]{"/sys/fs/cgroup", "/acct", "/dev/memcg"}) {
            try (FileOutputStream out = new FileOutputStream(dir + "/cgroup.procs")) {
                out.write(String.valueOf(Process.myPid()).getBytes(StandardCharsets.US_ASCII)); break;
            } catch (Exception ignored) { }
        }
    }
}
