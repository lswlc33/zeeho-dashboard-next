package io.github.lswlc33.zeehowebnext;

import java.io.File;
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

    private static final int STEP_GAP_MS = 200;

    private static final int FILE_DRAIN_WAIT_MS = 3000;

    private static final int FILENAME_GAP_MS = 2000;

    private static final int OBSERVE_WAIT_MS = 15000;

    private static final int PORT_WAIT_MS = 30000;

    private static final int PORT_RETRY_MS = 500;

    private static final int PORT_CONNECT_TIMEOUT_MS = 1000;

    private static final int CHUNK = 1024 * 1024;

    private MeterPackPusher() {
    }

    public interface Callback {
        void onLog(String line);

        void onProgress(long sent, long total);

        /** port_wait / connect / data / wait；页面据此刷新状态文案。 */
        default void onPhase(String phase) {
        }

        default void onConnectAttempt(int attempt, InetAddress local, Exception error, long elapsedMs) {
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

    public static boolean push(InetAddress host, BoundSocket bound, File pack, boolean triggerFlash, Callback cb) {
        Socket s = null;
        try {
            long total = pack.length();
            if ((triggerFlash || total == MeterPackVerify.AE7_10061_SIZE) && !recheckPack(pack, cb)) {
                return false;
            }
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
                    attempt.connect(new InetSocketAddress(host, PORT), PORT_CONNECT_TIMEOUT_MS);
                    s = attempt;
                } catch (IOException | RuntimeException error) {
                    failure = error;
                    if (attempt == null) throw error;
                    local = attempt.getLocalAddress();
                    try { attempt.close(); } catch (Exception ignored) { }
                    if (!(error instanceof IOException)) throw error;
                    if (System.nanoTime() >= deadline) {
                        SocketTimeoutException timeout = new SocketTimeoutException(
                            host.getHostAddress() + ":" + PORT + " · " + error.getClass().getSimpleName() + ": " + error.getMessage());
                        timeout.initCause(error);
                        throw timeout;
                    }
                } finally {
                    cb.onConnectAttempt(attemptNumber, s == null ? local : s.getLocalAddress(), failure,
                            (System.nanoTime() - startedAt) / 1_000_000L);
                }
                if (s == null) Thread.sleep(PORT_RETRY_MS);
            }
            cb.onPhase("connect");
            s.setTcpNoDelay(true);
            s.setSoTimeout(15000);
            cb.onLog("← " + host.getHostAddress() + ":" + PORT);
            cb.onLog("→ GEMINI_PACK.BIN " + total + " B" + (triggerFlash ? " +OTA" : ""));

            OutputStream os = s.getOutputStream();

            checkCurrent(cb);
            os.write(String.valueOf(total).getBytes(StandardCharsets.ISO_8859_1));
            os.flush();
            cb.onLog("→ " + total);
            Thread.sleep(STEP_GAP_MS);

            checkCurrent(cb);
            os.write(REMOTE_NAME.getBytes(StandardCharsets.ISO_8859_1));
            os.flush();
            cb.onLog("→ " + REMOTE_NAME);

            Thread.sleep(FILENAME_GAP_MS);

            cb.onPhase("data");
            long sent = 0;
            byte[] buf = new byte[CHUNK];
            try (InputStream in = new java.io.FileInputStream(pack)) {
                int n;
                long lastLog = 0;
                while ((n = in.read(buf)) > 0) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    os.write(buf, 0, n);
                    sent += n;
                    if (cb != null) {
                        cb.onProgress(sent, total);
                        long now = System.currentTimeMillis();
                        if (now - lastLog > 2000) {
                            lastLog = now;
                            cb.onLog("→ " + sent + "/" + total + " (" + (sent * 100 / Math.max(1, total)) + "%)");
                        }
                    }
                }
            }
            os.flush();
            cb.onLog("→ body done " + sent + " B");
            if (sent != total) {
                cb.onLog("✖ size mismatch");
                return false;
            }

            cb.onLog("…drain " + FILE_DRAIN_WAIT_MS + "ms");
            Thread.sleep(FILE_DRAIN_WAIT_MS);

            if (triggerFlash) {
                checkCurrent(cb);
                os.write("OTA".getBytes(StandardCharsets.ISO_8859_1));
                os.flush();
                cb.onLog("→ OTA");

                cb.onPhase("wait");
                handleFlashAck(s, cb);
            } else {
                cb.onLog("→ done (no flash trigger)");
            }
            return true;
        } catch (Exception e) {
            cb.onFailure(e);
            cb.onLog("✖ push: " + e);
            return false;
        } finally {
            try {
                if (s != null) s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void checkCurrent(Callback cb) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        cb.checkCurrent();
    }

    private static void handleFlashAck(Socket s, Callback cb) {
        long deadline = System.currentTimeMillis() + OBSERVE_WAIT_MS;
        byte[] buf = new byte[65536];
        boolean gotAnything = false;
        cb.onLog("wait " + OBSERVE_WAIT_MS / 1000 + "s");
        try {
            s.setSoTimeout(500);
            InputStream in = s.getInputStream();
            while (System.currentTimeMillis() < deadline) {
                if (s.isClosed() || s.isInputShutdown()) {
                    cb.onLog("closed");
                    break;
                }
                int n;
                try {
                    n = in.read(buf);
                } catch (SocketTimeoutException e) {
                    continue;
                } catch (Exception e) {
                    break;
                }
                if (n < 0) {
                    cb.onLog("closed by meter");
                    break;
                }
                gotAnything = true;
                StringBuilder sb = new StringBuilder("[");
                for (int i = 0; i < n && i < 256; i++) {
                    byte b = buf[i];
                    sb.append(b >= 0x20 && b < 0x7E ? (char) b : '.');
                }
                cb.onLog(sb.append(']').toString());
            }
        } catch (Exception e) {
            cb.onLog("observe error: " + e);
        }
        if (!gotAnything) {
            cb.onLog("no reply (normal)");
        }
    }

    private static String pretty(byte[] p) {
        if (p == null || p.length == 0) {
            return "";
        }
        if (p[0] == '{') {
            return new String(p, StandardCharsets.ISO_8859_1);
        }
        StringBuilder sb = new StringBuilder("[");
        for (byte b : p) {
            if (b >= 0x20 && b < 0x7E) {
                sb.append((char) b);
            } else {
                sb.append('.');
            }
        }
        sb.append("]");
        return sb.toString();
    }

    private static boolean recheckPack(File pack, Callback cb) {
        cb.onLog("recheck inner pack");
        try {
            MeterPackVerify.Result r = MeterPackVerify.verifyPack(pack, line -> cb.onLog("    " + line));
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
            cb.onLog("✖ verify error: " + t);
            return false;
        }
    }

}
