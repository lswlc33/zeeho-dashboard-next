package io.github.lswlc33.zeehowebnext;

import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.*;

/** AE5I Gemini framing, independently implemented from yin-john/AE5I-OTA-Tool's documented protocol. */
final class MeterOtaWire implements AutoCloseable {
    static final int VERSION = 0x10000001, LOG = 0x10000002, START = 0x10000003,
        PREPARE = 0x10000004, PROGRESS = 0x10000005, VERIFY = 0x10000006, END = 0x10000007;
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
            for (int n; (n = input.read(buffer)) != -1;) digest.update(buffer, 0, n);
        }
        StringBuilder text = new StringBuilder();
        for (byte b : digest.digest()) text.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return text.toString();
    }

    static void copyFirmware(InputStream input, File target) throws IOException {
        try (OutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[65536]; long size = 0;
            for (int n; (n = input.read(buffer)) != -1;) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("文件读取已取消");
                size += n;
                if (size > MAX_FILE) throw new IOException("固件超过 512 MiB 限制");
                output.write(buffer, 0, n);
            }
            if (size == 0) throw new IOException("固件文件为空");
        } catch (IOException error) {
            target.delete(); throw error;
        }
    }

    String version() throws IOException {
        send(VERSION, new byte[0]);
        String version = new String(receive(VERSION, 5000), StandardCharsets.UTF_8).trim();
        if (version.isEmpty()) throw new IOException("仪表未返回版本，已停止推送");
        return version;
    }

    String push(File file, byte[] startPayload, Progress progress) throws IOException {
        long total = file.length();
        if (total <= 0 || total > MAX_FILE) throw new IOException("固件大小无效");
        // 必须在 send(START) **之前**置位：写入过程可能先成功写出 10 字节头（含声明的
        // body 长度）、再在 body 中途失败，这时仪表已经看到一个 START 命令，只是内容不全。
        // 这种半包到底算不算"开始升级"取决于仪表固件，我们无法证明，只能按未知处理——
        // 宁可让用户多检查一次仪表，也不能报"未开始、可安全重试"。
        started = true;
        send(START, startPayload);
        receive(PREPARE, 15000);
        try (InputStream firmware = new FileInputStream(file)) {
            byte[] buffer = new byte[4096]; long sent = 0;
            for (int n; (n = firmware.read(buffer)) != -1;) {
                byte[] chunk = n == buffer.length ? buffer : java.util.Arrays.copyOf(buffer, n);
                send(PROGRESS, chunk); sent += n; progress.sent(sent, total);
            }
            if (sent != total) throw new IOException("固件大小发生变化");
        }
        send(END, new byte[0]);
        byte[] response = receive(VERIFY, 60000);
        // shortcut: 上游未定义校验结果结构，取得真机协议样本前只展示响应，不宣布升级成功。
        if (response.length == 0) return "（空响应）";
        String text = new String(response, StandardCharsets.UTF_8);
        if (!text.contains("\uFFFD") && text.codePoints().allMatch(c -> c >= 32 || c == 10 || c == 13 || c == 9))
            return text.substring(0, Math.min(text.length(), 2048));
        StringBuilder hex = new StringBuilder("HEX: ");
        for (int i = 0; i < Math.min(response.length, 256); i++)
            hex.append(String.format(java.util.Locale.ROOT, "%02x", response[i] & 255));
        return hex.toString();
    }

    void send(int command, byte[] body) throws IOException {
        if (closed) throw new IOException("连接已关闭");
        ScheduledFuture<?> timeout = timeout(20000);
        try {
            out.writeShort(0); out.writeInt(command); out.writeInt(body.length);
            out.write(body); out.flush();
        } finally { timeout.cancel(false); }
    }

    byte[] receive(int expected, int timeoutMs) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        ScheduledFuture<?> timeout = timeout(timeoutMs);
        try {
            while (!closed && System.nanoTime() < deadline) {
                socket.setSoTimeout((int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
                if (in.readUnsignedShort() != 0) throw new IOException("仪表响应消息头错误");
                int command = in.readInt(), length = in.readInt();
                if (length < 0 || length > 65536) throw new IOException("仪表响应长度无效");
                byte[] body = new byte[length]; in.readFully(body);
                if (command == expected) return body;
                if (command != LOG) throw new IOException("仪表响应顺序异常，已停止推送");
            }
            throw new IOException("等待仪表响应超时");
        } finally { timeout.cancel(false); }
    }

    private synchronized ScheduledFuture<?> timeout(long millis) throws IOException {
        if (closed) throw new IOException("连接已关闭");
        return watchdog.schedule(this::close, millis, TimeUnit.MILLISECONDS);
    }

    @Override public synchronized void close() {
        closed = true;
        try { socket.close(); } catch (IOException ignored) { }
        watchdog.shutdownNow();
    }
}
