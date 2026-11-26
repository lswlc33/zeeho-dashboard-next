package io.github.lswlc33.zeehowebnext;

import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** App 与 app_process 共用的最小协议；不依赖应用初始化、账号或业务仓库。 */
final class RootSupervisorProtocol {
    static final int VERSION = 3;
    static final long FRESH_MS = 90_000L;
    static final long AUTH_FRESH_MS = 60_000L;
    static final long POLICY_LEASE_MS = 15 * 60_000L;
    static final String PACKAGE = BuildConfig.APPLICATION_ID;
    static final String ENTRY = "io.github.lswlc33.zeehowebnext.RootSupervisorDaemon";
    interface Commands { String run(String[] command, long timeout) throws Exception; }
    private RootSupervisorProtocol() { }

    static boolean validIdentity(String pkg, int uid) {
        int appId = uid % 100000;
        return PACKAGE.equals(pkg) && uid >= 10000 && appId >= 10000 && appId < 20000;
    }
    static String socketName(int uid) { return "zeeho.coui.supervisor.app." + uid; }
    static String controlPath(String pkg, int uid) {
        return "/data/user/" + uid / 100000 + "/" + pkg + "/no_backup/root-supervisor.json";
    }
    static boolean silentManager(String version) {
        String v = version.toLowerCase(Locale.ROOT);
        // 仅白名单管理器会对未授权 UID 直接拒绝；未知管理器只能由用户主动请求。
        return !v.contains("magisk") && (v.contains("kernelsu") || v.matches(".*(?:^|[^a-z])ksu(?:[^a-z]|$).*") || v.contains("apatch"));
    }
    static boolean automaticProbe(String version, boolean confirmedBefore) {
        return silentManager(version) || (confirmedBefore && version.toLowerCase(Locale.ROOT).contains("magisksu"));
    }
    static boolean fresh(long now, long then) { return then >= 0 && now >= then && now - then < FRESH_MS; }
    static boolean authorizationFresh(long now, long verifiedAt) {
        return verifiedAt > 0 && now >= verifiedAt && now - verifiedAt < AUTH_FRESH_MS;
    }
    static boolean validLease(JSONObject value, long now) {
        long created = value.optLong("elapsed", -1L), expires = value.optLong("expiresAt", -1L);
        return created >= 0 && expires > created && expires - created <= POLICY_LEASE_MS
            && now >= created && now < expires;
    }
    static boolean identity(JSONObject value, String pkg, int uid, String apk) {
        return validIdentity(pkg, uid) && value.optInt("protocol") == VERSION
            && value.optInt("uid", -1) == uid && pkg.equals(value.optString("package"))
            && apk.equals(value.optString("apk")) && !value.optString("instance").isEmpty();
    }
    static boolean hello(JSONObject value, JSONObject policy, int peerUid) {
        return peerUid == 0 && identity(value, policy.optString("package"), policy.optInt("uid", -1), policy.optString("apk"))
            && policy.optString("instance").equals(value.optString("instance"));
    }
    static boolean sameAuthorization(JSONObject value, JSONObject policy) {
        long epoch = policy.optLong("authorizationEpoch", -1L);
        return epoch >= 0 && epoch == value.optLong("authorizationEpoch", -2L);
    }
    static boolean reply(JSONObject value, JSONObject policy, int peerUid, long now) {
        return peerUid == policy.optInt("uid", -1)
            && identity(value, policy.optString("package"), peerUid, policy.optString("apk"))
            && policy.optString("instance").equals(value.optString("instance"))
            && fresh(now, value.optLong("elapsed", -1)) && validLease(value, now)
            && (!value.optBoolean("enabled") || sameAuthorization(value, policy))
            && !value.optString("challenge").isEmpty();
    }
    static boolean acknowledged(JSONObject ack, JSONObject policy) {
        return ack.optInt("protocol") == VERSION && !policy.optString("challenge").isEmpty()
            && policy.optString("challenge").equals(ack.optString("ack"));
    }
    static String launch(String pkg, int uid, String apk, String control, String log) {
        if (!validIdentity(pkg, uid)) throw new IllegalArgumentException("identity");
        // 不依赖各 ROM 的 toybox 是否编入 nohup；忽略 HUP 后由 daemon 自行 setsid。
        return "trap '' HUP; CLASSPATH=" + quote(apk) + " /system/bin/app_process /system/bin --nice-name=zeeho_coui_supervisor_"
            + uid + " " + ENTRY + " " + quote(pkg) + " " + uid + " " + quote(apk) + " " + quote(control)
            + " </dev/null >" + quote(log) + " 2>&1 &";
    }
    static String quote(String text) { return "'" + text.replace("'", "'\\''") + "'"; }
    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != -1;) {
            if (c == '\n') return out.toString(StandardCharsets.UTF_8.name());
            if (out.size() >= 4096) throw new IOException("oversize");
            out.write(c);
        }
        throw new EOFException();
    }
    static void writeLine(OutputStream out, String text) throws IOException {
        out.write((text + "\n").getBytes(StandardCharsets.UTF_8)); out.flush();
    }
    static String run(String[] command, long timeout) throws Exception {
        java.lang.Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] chunk = new byte[512]; int n;
                while ((n = in.read(chunk)) >= 0) synchronized (bytes) {
                    if (bytes.size() < 4096) bytes.write(chunk, 0, Math.min(n, 4096 - bytes.size()));
                }
            } catch (IOException ignored) { }
        }, "root-command-output");
        reader.setDaemon(true); reader.start();
        try {
            if (!process.waitFor(timeout, TimeUnit.MILLISECONDS)) throw new IOException("timeout");
            reader.join(500);
            if (process.exitValue() != 0) throw new IOException("command_failed");
            synchronized (bytes) { return bytes.toString(StandardCharsets.UTF_8.name()); }
        } finally {
            process.destroy();
            if (process.isAlive()) process.destroyForcibly();
            try { process.getInputStream().close(); } catch (IOException ignored) { }
        }
    }
}
