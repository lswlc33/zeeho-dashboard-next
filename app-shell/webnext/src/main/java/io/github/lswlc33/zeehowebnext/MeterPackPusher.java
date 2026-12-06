package io.github.lswlc33.zeehowebnext;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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
    }

    public static boolean push(String host, File pack, boolean triggerFlash, Callback cb) {
        Socket s = null;
        try {
            long total = pack.length();
            if ((triggerFlash || total == MeterPackVerify.AE7_10061_SIZE) && !recheckPack(pack, cb)) {
                return false;
            }
            cb.onPhase("port_wait");
            long deadline = System.nanoTime() + PORT_WAIT_MS * 1_000_000L;
            while (s == null) {
                Socket attempt = new Socket();
                try {
                    attempt.connect(new InetSocketAddress(host, PORT), PORT_CONNECT_TIMEOUT_MS);
                    s = attempt;
                } catch (IOException error) {
                    try { attempt.close(); } catch (Exception ignored) { }
                    if (System.nanoTime() >= deadline) {
                        throw new SocketTimeoutException("Instrument port 10086 did not start. Confirm OTA Update mode and the DOWN then SET/Enter sequence.");
                    }
                    Thread.sleep(PORT_RETRY_MS);
                }
            }
            cb.onPhase("connect");
            s.setTcpNoDelay(true);
            s.setSoTimeout(15000);
            cb.onLog("← " + host + ":" + PORT);
            cb.onLog("→ GEMINI_PACK.BIN " + total + " B" + (triggerFlash ? " +OTA" : ""));

            OutputStream os = s.getOutputStream();

            os.write(String.valueOf(total).getBytes(StandardCharsets.ISO_8859_1));
            os.flush();
            cb.onLog("→ " + total);
            Thread.sleep(STEP_GAP_MS);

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
            cb.onLog("✖ push: " + e);
            return false;
        } finally {
            try {
                if (s != null) s.close();
            } catch (Exception ignored) {
            }
        }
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

    public static File normalizeName(File src, File dir) throws Exception {
        if (dir != null && !dir.exists()) {

            dir.mkdirs();
        }
        File dst = new File(dir, REMOTE_NAME);
        try (InputStream in = new java.io.FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] b = new byte[CHUNK];
            int n;
            while ((n = in.read(b)) > 0) {
                out.write(b, 0, n);
            }
        }
        return dst;
    }
}
