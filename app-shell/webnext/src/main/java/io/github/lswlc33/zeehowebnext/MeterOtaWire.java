package io.github.lswlc33.zeehowebnext;

import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.*;

/** AE5I Gemini phone-service OTA, as implemented by SW.1.01.15 on TCP 10950. */
final class MeterOtaWire implements AutoCloseable {
    static final int PORT = 10950;
    private static final int VERSION = 0x10000011, VERSION_ACK = 0x80000011;
    private static final int START = 0x10000001, START_ACK = 0x80000001;
    private static final int PREPARE = 0x10000002, PREPARE_ACK = 0x80000002;
    private static final int DATA = 0x10000005, END = 0x10000003, END_ACK = 0x80000003;
    private static final int VERIFY = 0x10000004, VERIFY_ACK = 0x80000004;
    private static final byte[] EMPTY = new byte[0];
    static final long MAX_FILE = 512L * 1024 * 1024;
    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
    private volatile boolean closed;
    boolean started;
    interface Progress { void sent(long sent, long total) throws IOException; }

    MeterOtaWire(Socket socket) throws IOException {
        this.socket = socket;
        in = new DataInputStream(socket.getInputStream());
        out = new DataOutputStream(socket.getOutputStream());
    }

    static String md5(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("MD5");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = input.read(buffer)) != -1;) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("固件校验已取消");
                digest.update(buffer, 0, n);
            }
        }
        StringBuilder text = new StringBuilder();
        for (byte b : digest.digest()) text.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return text.toString();
    }

    static String packageVersion(File file) throws IOException {
        byte[] header = new byte[0x80];
        try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
            input.readFully(header);
        }
        String magic = new String(header, 0, 6, StandardCharsets.US_ASCII);
        int end = 0x40;
        while (end < header.length && header[end] != 0) end++;
        String version = new String(header, 0x40, end - 0x40, StandardCharsets.US_ASCII);
        if (!magic.equals("GEMINI") || !version.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IOException("无法读取 GEMINI 固件包头版本");
        }
        return version;
    }

    String version() throws IOException {
        send(1, VERSION, EMPTY);
        JSONObject reply = accepted(VERSION_ACK, 5000, "读取版本");
        Object value = reply.opt("versionCode");
        if (!(value instanceof String version) || version.trim().isEmpty() || version.length() > 2048
                || version.codePoints().anyMatch(Character::isISOControl)) {
            throw new IOException("仪表未返回有效版本，已停止推送");
        }
        return version;
    }

    void push(File file, String fileName, String version, String md5, String vehicleType, Progress progress) throws IOException, JSONException, InterruptedException {
        long total = file.length();
        if (total <= 0 || total > MAX_FILE) throw new IOException("固件大小无效");
        byte[] metadata = new JSONObject().put("fileName", fileName).put("version", version)
            .put("md5", md5).put("fileSize", total).put("vehicleType", vehicleType)
            .toString().getBytes(StandardCharsets.UTF_8);
        started = true;
        send(1, START, metadata);
        accepted(START_ACK, 15000, "启动升级");
        send(1, PREPARE, EMPTY);
        accepted(PREPARE_ACK, 15000, "准备接收");
        try (InputStream firmware = new FileInputStream(file)) {
            byte[] buffer = new byte[4096]; long sent = 0;
            for (int n; (n = firmware.read(buffer)) != -1;) {
                if (sent + n > total) throw new IOException("固件大小发生变化");
                byte[] chunk = n == buffer.length ? buffer : java.util.Arrays.copyOf(buffer, n);
                send(0, DATA, chunk); sent += n; progress.sent(sent, total);
            }
            if (sent != total) throw new IOException("固件大小发生变化");
        }
        send(1, END, EMPTY);
        accepted(END_ACK, 15000, "结束传输");
        accepted(VERIFY, 60000, "车端校验");
        send(2, VERIFY_ACK, EMPTY);
        // 固件每秒检查一次确认标记，断开 TCP 会清除标记并停止定时器。
        Thread.sleep(2500);
    }

    private void send(int control, int command, byte[] body) throws IOException {
        if (closed) throw new IOException("连接已关闭");
        ScheduledFuture<?> timer = timeout(20000);
        try {
            out.writeByte(1); out.writeByte(control); out.writeInt(command); out.writeInt(body.length);
            out.write(body); out.flush();
        } finally { timer.cancel(false); }
    }

    private JSONObject accepted(int expected, int timeoutMs, String stage) throws IOException {
        ScheduledFuture<?> timer = timeout(timeoutMs);
        try {
            socket.setSoTimeout(timeoutMs);
            if (in.readUnsignedShort() != 0x0102 || in.readInt() != expected) {
                throw new IOException(stage + "的仪表消息头或顺序异常");
            }
            int length = in.readInt();
            if (length <= 0 || length > 65536) throw new IOException("仪表响应长度无效");
            byte[] body = new byte[length]; in.readFully(body);
            JSONObject reply = new JSONObject(new String(body, StandardCharsets.UTF_8));
            Object code = reply.opt("code");
            if (!"1".equals(code)) {
                String detail = code instanceof String value && value.matches("[0-9]{1,8}") ? "（状态码 " + value + "）" : "";
                throw new IOException(stage + "未通过" + detail);
            }
            return reply;
        } catch (JSONException error) {
            throw new IOException(stage + "的仪表响应格式异常", error);
        } finally { timer.cancel(false); }
    }

    private synchronized ScheduledFuture<?> timeout(long millis) throws IOException {
        if (closed) throw new IOException("连接已关闭");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("操作已取消");
        return watchdog.schedule(this::close, millis, TimeUnit.MILLISECONDS);
    }

    @Override public synchronized void close() {
        closed = true;
        try { socket.close(); } catch (IOException ignored) { }
        watchdog.shutdownNow();
    }
}
