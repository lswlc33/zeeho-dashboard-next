package io.github.lswlc33.zeehowebnext;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** app_process 的 root 入口。只发恢复信号，不加载账号、车辆或记录仓库。 */
public final class RootSupervisorDaemon {
    private RootSupervisorDaemon() { }

    public static void main(String[] args) {
        if (Process.myUid() != 0 || args.length != 4) return;
        String pkg = args[0], apk = args[2];
        if (!pkg.equals("io.github.lswlc33.zeehowebnext") && !pkg.equals("io.github.lswlc33.zeehowebnext.debug")) return;
        try {
            int uid = Integer.parseInt(args[1]);
            if (uid < 10000 || !new File(apk).isFile()) return;
            File control = new File(args[3]);
            String expected = "/data/user/" + uid / 100000 + "/" + pkg + "/no_backup/root-supervisor.json";
            if (!control.getCanonicalPath().equals(new File(expected).getCanonicalPath())) return;
            try { Os.setsid(); } catch (Exception ignored) { }
            // 私有目录中的文件锁不允许其它普通 App 抢占公开 socket 名称阻止启动。
            try (FileOutputStream lockFile = new FileOutputStream(new File(control.getParentFile(), "root-supervisor.lock"), true);
                 java.nio.channels.FileLock lock = lockFile.getChannel().tryLock()) {
                if (lock == null) return;
                protectSelf();
                long lastRecovery = 0, nextRecovery = SystemClock.elapsedRealtime() + 60_000L;
                long delay = 60_000L;
                while (new File(apk).isFile() && control.getParentFile().isDirectory()) {
                    JSONObject policy = readPolicy(control, uid);
                    if (policy == null || !policy.optBoolean("enabled")) return;
                    boolean linked = false;
                    try (LocalSocket socket = new LocalSocket()) {
                        socket.connect(new LocalSocketAddress(RootSupervisor.socketName(uid)));
                        socket.setSoTimeout(3000);
                        if (socket.getPeerCredentials().getUid() != uid) return;
                        RootSupervisor.writeLine(socket.getOutputStream(), new JSONObject().put("protocol", RootSupervisor.PROTOCOL)
                            .put("apk", apk).put("lastRecoveryAt", lastRecovery).toString());
                        JSONObject received = new JSONObject(RootSupervisor.readLine(socket.getInputStream()));
                        if (received.optInt("protocol") != RootSupervisor.PROTOCOL) return;
                        long policyAge = SystemClock.elapsedRealtime() - received.optLong("elapsed", -1L);
                        if (policyAge < 0 || policyAge > RootSupervisor.FRESH_MS) throw new IOException("stale_policy");
                        policy = received;
                        linked = true;
                        if (!policy.optBoolean("enabled")) return;
                    } catch (Exception unavailable) { }
                    long now = SystemClock.elapsedRealtime();
                    if (policy.optBoolean("watch") && now >= nextRecovery
                        && (!linked || !policy.optBoolean("monitorRunning"))
                        && now >= policy.optLong("cooldownUntil", 0L)) {
                        // 由 root 直接调用系统服务启动接口；普通广播不会把 root 的启动资格传给 App。
                        // 服务自己的 onStartCommand/readAndStart 仍复核后台开关、身份和配额。
                        try {
                            RootSupervisor.run(new String[]{"/system/bin/am", "start-foreground-service", "--user", String.valueOf(uid / 100000),
                                "-n", pkg + "/io.github.lswlc33.zeehowebnext.MonitorService"}, 8000);
                            lastRecovery = System.currentTimeMillis();
                        } catch (Exception ignored) { }
                        nextRecovery = now + delay;
                        delay = Math.min(15 * 60_000L, delay * 2);
                    } else if (linked && policy.optBoolean("monitorRunning")) {
                        delay = 60_000L;
                        nextRecovery = now + 60_000L;
                    }
                    // 这里只看进程/服务链路；网络失败和无新采样均不触发重启。
                    Thread.sleep(30_000L);
                }
            }
        } catch (Exception ignored) { }
    }

    private static JSONObject readPolicy(File file, int uid) {
        try {
            if (Os.lstat(file.getPath()).st_uid != uid || file.length() > 4096) return null;
            try (InputStream in = new FileInputStream(file)) {
                byte[] bytes = new byte[4097]; int total = 0, count;
                while (total < bytes.length && (count = in.read(bytes, total, bytes.length - total)) > 0) total += count;
                if (total > 4096) return null;
                JSONObject value = new JSONObject(new String(bytes, 0, total, StandardCharsets.UTF_8));
                return value.optInt("protocol") == RootSupervisor.PROTOCOL ? value : null;
            }
        } catch (Exception ignored) { return null; }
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
