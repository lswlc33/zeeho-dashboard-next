package io.github.lswlc33.zeehowebnext;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

public final class MeterPackPusher {

    public static final int PORT = 10086;

    public static final String REMOTE_NAME = "GEMINI_PACK.BIN";

    // 大小和文件名没有分隔帧，仪表分别读取两次。
    private static final int HEADER_GAP_MS = 1000;

    /**
     * 排空落盘：至少等待 3 秒，并且连续 2 秒未再收到仪表回包（ACK / 任何数据）才允许触发；
     * 超过 25 秒仍有回包则放弃触发，避免在仪表尚未落盘完成时误发 OTA。
     */
    private static final int DRAIN_MIN_MS = 3000;

    private static final int DRAIN_QUIET_MS = 2000;

    private static final int DRAIN_MAX_MS = 25000;

    private static final int DRAIN_POLL_MS = 50;

    private static final int OBSERVE_WAIT_MS = 2000;

    private static final int MAX_TRIGGER_ATTEMPTS = 3;

    private static final int READ_TIMEOUT_MS = 500;

    private static final int PORT_WAIT_MS = 30000;

    private static final int PORT_RETRY_MS = 500;

    private static final int PORT_CONNECT_TIMEOUT_MS = 8000;

    private static final int CHUNK = 256 * 1024;

    /** 仪表回执 ACK 的固定三字节序列。 */
    private static final byte ACK_1 = (byte) 0x82;

    private static final byte ACK_2 = (byte) 0x86;

    private static final byte ACK_3 = (byte) 0x96;

    private MeterPackPusher() {
    }

    // 离线通道没有已核实的安装成功回执，只报告本地发送和实际观察到的响应。
    public enum Result { FAILED, PACK_SENT, FLASH_NO_REPLY, FLASH_DISCONNECTED, FLASH_REPLY }

    public interface Callback {
        void onLog(String line);

        void onProgress(long sent, long total);

        default void onProgressLog(String line) { onLog(line); }

        /** port_wait / connect / data / drain / trigger / wait；页面据此刷新状态文案。 */
        default void onPhase(String phase) {
        }

        default void onConnectAttempt(int attempt, InetAddress local, Exception error, long elapsedMs) {
        }

        default void onSocketClosed(Socket socket) {
        }

        default void onFailure(Exception error) {
        }

        default void checkCurrent() throws IOException {
        }
    }

    @FunctionalInterface
    public interface BoundSocket {
        Socket create() throws IOException;
    }

    /** 大小帧：参考实现对恰好 3 位的大小追加换行符（旧固件兼容）。 */
    static String sizeFrame(long total) {
        String size = Long.toString(total);
        return size.length() == 3 ? size + "\n" : size;
    }

    public static Result push(InetAddress host, BoundSocket bound, File pack, boolean triggerFlash, Callback cb) {
        return push(host, PORT, bound, pack, triggerFlash, cb);
    }

    public static Result push(InetAddress host, int port, BoundSocket bound, File pack, boolean triggerFlash, Callback cb) {
        if (port < 1 || port > 65535) return Result.FAILED;
        Socket s = null;
        Receiver receiver = null;
        Thread reader = null;
        String stage = "verify";
        long sent = 0;
        try {
            long total = pack.length();
            cb.onLog("push begin; bytes=" + total + "; flash=" + triggerFlash);
            if ((triggerFlash || total == MeterPackVerify.AE7_10061_SIZE) && !recheckPack(pack, cb)) {
                return Result.FAILED;
            }
            stage = "connect";
            cb.onPhase("port_wait");
            long deadline = System.nanoTime() + PORT_WAIT_MS * 1_000_000L;
            int attemptNumber = 0;
            while (s == null) {
                checkCurrent(cb);
                attemptNumber++;
                long startedAt = System.nanoTime();
                Socket attempt = null;
                InetAddress local = null;
                Exception failure = null;
                try {
                    attempt = bound.create();
                    attempt.connect(new InetSocketAddress(host, port), PORT_CONNECT_TIMEOUT_MS);
                    s = attempt;
                } catch (IOException | RuntimeException error) {
                    failure = error;
                    if (attempt == null) throw error;
                    local = attempt.getLocalAddress();
                    try { attempt.close(); } catch (Exception ignored) { }
                    cb.onSocketClosed(attempt);
                    if (!(error instanceof IOException)) throw error;
                    if (System.nanoTime() >= deadline) {
                        SocketTimeoutException timeout = new SocketTimeoutException(
                            host.getHostAddress() + ":" + port + " · " + error.getClass().getSimpleName() + ": " + error.getMessage());
                        timeout.initCause(error);
                        throw timeout;
                    }
                } finally {
                    cb.onConnectAttempt(attemptNumber, s == null ? local : s.getLocalAddress(), failure,
                            (System.nanoTime() - startedAt) / 1_000_000L);
                }
                if (s == null) Thread.sleep(PORT_RETRY_MS);
            }
            cb.onLog("tcp connected; attempts=" + attemptNumber);
            cb.onPhase("connect");
            s.setTcpNoDelay(true);
            s.setSoTimeout(READ_TIMEOUT_MS);
            OutputStream os = s.getOutputStream();

            // 对齐参考实现：连接建立后立即持续读取仪表回包，发送正文不再停止读取。
            receiver = new Receiver(s.getInputStream());
            reader = new Thread(receiver, "meter-ota-rx");
            reader.setDaemon(true);
            reader.start();

            stage = "size";
            checkCurrent(cb);
            os.write(sizeFrame(total).getBytes(StandardCharsets.US_ASCII));
            os.flush();
            cb.onLog("size sent; bytes=" + total + "; waitMs=" + HEADER_GAP_MS);
            Thread.sleep(HEADER_GAP_MS);

            stage = "filename";
            checkCurrent(cb);
            os.write(REMOTE_NAME.getBytes(StandardCharsets.US_ASCII));
            os.flush();
            cb.onLog("filename sent; name=" + REMOTE_NAME + "; waitMs=" + HEADER_GAP_MS);
            Thread.sleep(HEADER_GAP_MS);

            stage = "data";
            cb.onPhase("data");
            byte[] buf = new byte[CHUNK];
            try (InputStream in = new FileInputStream(pack)) {
                int n;
                long lastLog = 0;
                while ((n = in.read(buf)) > 0) {
                    checkCurrent(cb);
                    if (sent + n > total) throw new IOException("pack grew during transfer");
                    receiver.throwIfBroken();
                    os.write(buf, 0, n);
                    sent += n;
                    if (sent < total || !triggerFlash) cb.onProgress(sent, total);
                    long now = System.currentTimeMillis();
                    if (sent < total && now - lastLog > 2000) {
                        lastLog = now;
                        cb.onProgressLog("→ " + sent + "/" + total + " (" + (sent * 100 / Math.max(1, total)) + "%)");
                    }
                }
            }
            os.flush();
            cb.onLog("→ body done; sent=" + sent + "; expected=" + total);
            if (sent != total) {
                cb.onLog("✖ size mismatch");
                return Result.FAILED;
            }

            stage = "drain";
            cb.onPhase("drain");
            awaitDrain(receiver, cb);

            if (!triggerFlash) {
                cb.onLog("→ done (no flash trigger)");
                return Result.PACK_SENT;
            }
            stage = "pre_trigger_check";
            checkCurrent(cb);
            receiver.throwIfBroken();
            stage = "trigger";
            cb.onPhase("trigger");
            cb.onLog("trigger write begin; connection=upload");
            long beforeTrigger = receiver.receivedBytes();
            byte[] trigger = "OTA".getBytes(StandardCharsets.US_ASCII);
            for (int attempt = 1; attempt <= MAX_TRIGGER_ATTEMPTS; attempt++) {
                if (attempt > 1) {
                    // 复核路由期间也可能收到迟到回包，只有原连接一直静默才补发。
                    if (!receiver.silentSince(beforeTrigger)) break;
                    checkCurrent(cb);
                    if (!receiver.silentSince(beforeTrigger)) break;
                }
                os.write(trigger);
                os.flush();
                cb.onLog(attempt == 1 ? "→ OTA" : "→ OTA; attempt=" + attempt);
                if (attempt == 1) {
                    stage = "wait";
                    cb.onPhase("wait");
                    cb.onProgress(sent, total);
                }
                cb.onLog("trigger write complete; holdMs=" + OBSERVE_WAIT_MS);
                pause(OBSERVE_WAIT_MS);
            }
            return flashObservation(receiver, cb, beforeTrigger);
        } catch (Exception e) {
            cb.onFailure(e);
            if (receiver != null && (stage.equals("drain") || stage.equals("pre_trigger_check"))) {
                cb.onLog("trigger not sent; acks=" + receiver.ackCount() + "; received=" + receiver.receivedBytes()
                        + "; disconnected=" + receiver.disconnected() + "; readError=" + InstrumentSocketDiagnostics.errorCode(receiver.error()));
            }
            cb.onLog("push failed; stage=" + stage + "; sent=" + sent + "; error=" + InstrumentSocketDiagnostics.errorCode(e));
            return Result.FAILED;
        } finally {
            if (receiver != null) receiver.stop();
            try {
                if (s != null) s.close();
            } catch (Exception ignored) {
            }
            if (s != null) cb.onSocketClosed(s);
            if (reader != null) {
                try {
                    reader.join(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static void checkCurrent(Callback cb) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        cb.checkCurrent();
    }

    private static void pause(long ms) throws InterruptedIOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            InterruptedIOException failure = new InterruptedIOException();
            failure.initCause(e);
            throw failure;
        }
    }

    /**
     * 参考实现 _awaitDrain：轮询会话状态，直到已等待至少 3 秒且连续 2 秒无回包；
     * 期间连接断开 / 出错 / 持续回包超过 25 秒都抛异常，让调用方放弃发送 OTA。
     */
    private static void awaitDrain(Receiver receiver, Callback cb) throws IOException {
        long startedAt = System.nanoTime();
        cb.onLog("drain begin; minMs=" + DRAIN_MIN_MS + "; quietMs=" + DRAIN_QUIET_MS + "; maxMs=" + DRAIN_MAX_MS);
        while (true) {
            checkCurrent(cb);
            receiver.throwIfBroken();
            long now = System.nanoTime();
            long elapsedMs = (now - startedAt) / 1_000_000L;
            if (elapsedMs >= DRAIN_MAX_MS) {
                cb.onLog("drain abort; reason=quiet_timeout; waitedMs=" + elapsedMs);
                throw new IOException("meter kept replying during drain; abort before OTA");
            }
            long last = receiver.lastReceiveNanos();
            long quietMs = last == 0 ? elapsedMs : (now - last) / 1_000_000L;
            if (elapsedMs >= DRAIN_MIN_MS && quietMs >= DRAIN_QUIET_MS) {
                cb.onLog("drain complete; acks=" + receiver.ackCount() + "; received=" + receiver.receivedBytes()
                        + "; waitedMs=" + elapsedMs);
                return;
            }
            pause(DRAIN_POLL_MS);
        }
    }

    private static Result flashObservation(Receiver receiver, Callback cb, long base) {
        IOException error = receiver.error();
        boolean disconnected = receiver.disconnected();
        long received = receiver.receivedBytes() - base;
        if (error != null) {
            cb.onLog("read error=" + InstrumentSocketDiagnostics.errorCode(error) + "; received=" + received);
        } else if (disconnected) {
            cb.onLog("closed by meter; received=" + received);
        } else {
            cb.onLog("observation ended; received=" + received);
        }
        if (received > 0) return Result.FLASH_REPLY;
        return disconnected || error != null ? Result.FLASH_DISCONNECTED : Result.FLASH_NO_REPLY;
    }

    private static boolean recheckPack(File pack, Callback cb) {
        cb.onLog("recheck inner pack");
        try {
            MeterPackVerify.Result r = MeterPackVerify.verifyPack(pack, line -> { });
            if (r == null) {
                cb.onLog("✖ no verify result, cancel");
                return false;
            }
            if (!r.allOk()) {
                cb.onLog("✖ pack check failed, cancel");
                return false;
            }
            cb.onLog("✓ pack check ok");
            return true;
        } catch (Throwable t) {
            cb.onLog("verify error=" + t.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 后台读取仪表回包（对应参考实现 _KeyOtaSocketSession 的 listen/onData/onError/onDone）：
     * 记录最近回包时间、累计字节数、ACK 次数和断线/异常状态，供排空等待与触发后观察使用。
     */
    private static final class Receiver implements Runnable {
        private final InputStream in;
        private final Object lock = new Object();
        private final byte[] buf = new byte[8192];
        private final byte[] tail = new byte[2];
        private int tailLength;
        private long lastReceiveNanos;
        private long receivedBytes;
        private long ackCount;
        private volatile boolean disconnected;
        private volatile IOException error;
        private volatile boolean stopped;

        Receiver(InputStream in) {
            this.in = in;
        }

        @Override
        public void run() {
            try {
                while (!stopped) {
                    int n;
                    try {
                        n = in.read(buf);
                    } catch (SocketTimeoutException e) {
                        continue;
                    } catch (IOException e) {
                        if (!stopped) {
                            error = e;
                            disconnected = true;
                        }
                        return;
                    }
                    if (n < 0) {
                        disconnected = true;
                        return;
                    }
                    if (n == 0) continue;
                    append(n);
                }
            } catch (RuntimeException e) {
                if (!stopped) {
                    error = new IOException(e.toString());
                    disconnected = true;
                }
            }
        }

        private void append(int n) {
            synchronized (lock) {
                lastReceiveNanos = System.nanoTime();
                receivedBytes += n;
                ackCount += countAcks(buf, n);
            }
        }

        /** 跨包统计 ASCII ACK 和 0x82 0x86 0x96 序列；保留末尾两字节用于下一个分片。 */
        private long countAcks(byte[] data, int n) {
            byte[] scan = new byte[tailLength + n];
            System.arraycopy(tail, 0, scan, 0, tailLength);
            System.arraycopy(data, 0, scan, tailLength, n);
            long count = 0;
            int i = 0;
            while (i + 3 <= scan.length) {
                if ((scan[i] == ACK_1 && scan[i + 1] == ACK_2 && scan[i + 2] == ACK_3)
                        || (scan[i] == 'A' && scan[i + 1] == 'C' && scan[i + 2] == 'K')) {
                    count++;
                    i += 3;
                } else {
                    i++;
                }
            }
            int keep = Math.min(2, scan.length - i);
            if (keep > 0) {
                System.arraycopy(scan, scan.length - keep, tail, 0, keep);
            }
            tailLength = keep;
            return count;
        }

        void stop() {
            stopped = true;
        }

        void throwIfBroken() throws IOException {
            IOException failure = error;
            if (failure != null) {
                IOException wrapped = new IOException("meter connection error: " + failure.getClass().getSimpleName());
                wrapped.initCause(failure);
                throw wrapped;
            }
            if (disconnected) throw new IOException("meter closed OTA connection");
        }

        boolean disconnected() {
            return disconnected;
        }

        boolean silentSince(long base) {
            return !disconnected && error == null && receivedBytes() == base;
        }

        IOException error() {
            return error;
        }

        long lastReceiveNanos() {
            synchronized (lock) {
                return lastReceiveNanos;
            }
        }

        long receivedBytes() {
            synchronized (lock) {
                return receivedBytes;
            }
        }

        long ackCount() {
            synchronized (lock) {
                return ackCount;
            }
        }
    }

}
