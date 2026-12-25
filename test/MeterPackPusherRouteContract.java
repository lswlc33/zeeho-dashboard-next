package io.github.lswlc33.zeehowebnext;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

public final class MeterPackPusherRouteContract {
    public static void main(String[] args) throws Exception {
        InetAddress address = InetAddress.getByName("192.0.2.1");
        File file = new File(args[0], "synthetic.bin");
        Files.writeString(file.toPath(), "fixture");
        if (!MeterPackPusher.sizeFrame(123).equals("123\n")
                || !MeterPackPusher.sizeFrame(1500000).equals("1500000")) {
            throw new AssertionError("Only a three-digit size frame ends with a newline");
        }
        if (args.length == 2) {
            checkFlash(address, file, "disconnect", MeterPackPusher.Result.FLASH_DISCONNECTED);
            checkFlash(address, file, "reply", MeterPackPusher.Result.FLASH_REPLY);
            checkFlash(address, file, "route-change", MeterPackPusher.Result.FAILED);
            checkFlash(address, file, "drain-ack", MeterPackPusher.Result.FLASH_DISCONNECTED);
            checkFlash(address, file, "retry-reply", MeterPackPusher.Result.FLASH_REPLY);
            checkFlash(address, file, "retry-route-change", MeterPackPusher.Result.FAILED);
            checkFlash(address, file, "read-error", MeterPackPusher.Result.FLASH_DISCONNECTED);
            checkFlash(address, file, "timeout", MeterPackPusher.Result.FLASH_NO_REPLY);
            return;
        }
        if (MeterPackPusher.push(address, () -> { throw new AssertionError("Invalid package opened a socket"); },
                file, true, new MeterPackPusher.Callback() {
                    public void onLog(String line) { }
                    public void onProgress(long sent, long total) { }
                }) != MeterPackPusher.Result.FAILED) throw new AssertionError("Invalid package was accepted");
        Attempt refused = new Attempt(address, true);
        Attempt accepted = new Attempt(address, false);
        refused.expectedPort = accepted.expectedPort = 12345;
        List<String> diagnostics = new ArrayList<>();
        MeterPackPusher.Callback callback = new MeterPackPusher.Callback() {
            public void onLog(String line) { }
            public void onProgress(long sent, long total) { }
            public void onConnectAttempt(int attempt, InetAddress local, Exception error, long elapsedMs) {
                diagnostics.add(attempt + ":" + (error == null ? "ok" : error.getClass().getSimpleName()));
            }
            public void checkCurrent() throws IOException {
                if (accepted.connected) throw new IOException("Synthetic route changed");
            }
        };
        MeterPackPusher.Result pushed = MeterPackPusher.push(address, 12345, () -> refused.closed ? accepted : refused, file, false, callback);
        if (pushed != MeterPackPusher.Result.FAILED || !refused.closed || !accepted.connected || !accepted.closed || accepted.body.size() != 0) {
            throw new AssertionError("Retry must use the bound factory and recheck the selected route before sending");
        }
        if (!diagnostics.equals(List.of("1:ConnectException", "2:ok"))) {
            throw new AssertionError("Report each TCP attempt before transfer");
        }
        System.out.println("PASS OTA bound socket retry and route change before transfer");
    }

    private static void checkFlash(InetAddress address, File file, String mode, MeterPackPusher.Result expected) {
        Attempt socket = new Attempt(address, false);
        socket.input = new GatedInput(socket, mode, mode.endsWith("reply")
                ? "ERROR".getBytes(StandardCharsets.US_ASCII) : new byte[0]);
        List<String> events = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        MeterPackPusher.Result result = MeterPackPusher.push(address, () -> {
            if (socket.connected) throw new AssertionError("OTA must reuse the upload connection");
            return socket;
        }, file, true, new MeterPackPusher.Callback() {
            public void onLog(String line) {
                logs.add(line);
                if (line.startsWith("→ OTA")) events.add(line);
                if (line.contains("no reply (normal)")) throw new AssertionError("Silence is not an acknowledgment");
            }
            public void onProgress(long sent, long total) { if (sent == total) events.add("100%"); }
            public void onPhase(String phase) { events.add(phase); }
            public void checkCurrent() throws IOException {
                if (mode.equals("route-change") && events.contains("drain")) throw new IOException("Lost before trigger");
                if (mode.equals("retry-route-change") && events.contains("wait")) throw new IOException("Lost before retry");
            }
        });
        String body = "7GEMINI_PACK.BINfixture";
        boolean interrupted = mode.equals("route-change");
        int attempts = interrupted ? 0 : mode.equals("timeout") ? 3 : mode.equals("retry-reply") ? 2 : 1;
        List<String> sequence = new ArrayList<>(List.of("port_wait", "connect", "data", "drain"));
        if (!interrupted) sequence.addAll(List.of("trigger", "→ OTA", "wait", "100%"));
        for (int i = 2; i <= attempts; i++) sequence.add("→ OTA; attempt=" + i);
        if (!socket.closed || result != expected || !events.equals(sequence) ||
                !socket.body.toString(StandardCharsets.US_ASCII).equals(body + "OTA".repeat(attempts))) {
            throw new AssertionError(mode + ": " + result + " " + events + " " + socket.body);
        }
        List<String> expectedLog = new ArrayList<>(List.of("push begin; bytes=7; flash=true", "✓ pack check ok",
                "tcp connected; attempts=1", "size sent; bytes=7; waitMs=1000",
                "filename sent; name=GEMINI_PACK.BIN; waitMs=1000", "→ body done; sent=7; expected=7",
                "drain begin; minMs=3000; quietMs=2000; maxMs=25000"));
        if (interrupted) {
            expectedLog.add("trigger not sent; acks=0; received=0; disconnected=false; readError=ok");
            expectedLog.add("push failed; stage=drain; sent=7; error=IOException");
            if (logs.contains("trigger write begin; connection=upload")) throw new AssertionError("Stale route attempted trigger");
        } else {
            expectedLog.add("drain complete; acks=" + (mode.equals("drain-ack") ? 10 : 0)
                    + "; received=" + (mode.equals("drain-ack") ? 30 : 0));
            expectedLog.addAll(List.of("trigger write begin; connection=upload", "→ OTA", "trigger write complete; holdMs=2000"));
            for (int i = 2; i <= attempts; i++) {
                expectedLog.add("→ OTA; attempt=" + i);
                expectedLog.add("trigger write complete; holdMs=2000");
            }
            expectedLog.add(switch (mode) {
                case "timeout" -> "observation ended; received=0";
                case "retry-route-change" -> "push failed; stage=wait; sent=7; error=IOException";
                case "read-error" -> "read error=IOException; received=0";
                case "retry-reply" -> "observation ended; received=5";
                default -> "closed by meter; received=" + (mode.equals("reply") ? 5 : 0);
            });
        }
        if (!logs.stream().map(MeterPackPusherRouteContract::normalize).filter(expectedLog::contains).toList().equals(expectedLog))
            throw new AssertionError(mode + ": incomplete or out-of-order log " + logs);
        for (String secret : List.of("ERROR", "Lost before", address.getHostAddress(), "fixture", file.getPath())) {
            if (logs.toString().contains(secret)) throw new AssertionError("Raw data in offline log");
        }
        System.out.println("PASS offline OTA " + mode + " -> " + result + " " + events);
    }

    private static String normalize(String line) {
        if (line.startsWith("drain complete; ")) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("drain complete; acks=(\\d+); received=(\\d+); waitedMs=(\\d+)").matcher(line);
            if (!matcher.matches()) throw new AssertionError("Malformed drain log: " + line);
            if (Long.parseLong(matcher.group(3)) < 3000) {
                throw new AssertionError("Drain ended before the minimum wait: " + line);
            }
            return "drain complete; acks=" + matcher.group(1) + "; received=" + matcher.group(2);
        }
        return line;
    }

    /**
     * 模拟真实仪表：排空期间保持连接（或持续ACK），只有收到 "OTA" 之后才按模式回复 / 断开 / 持续超时。
     */
    private static final class GatedInput extends InputStream {
        private final Attempt socket;
        private final String mode;
        private final byte[] reply;
        private int position;
        private long ackStartNanos;
        private long nextAckNanos;
        private int acksEmitted;

        GatedInput(Attempt socket, String mode, byte[] reply) {
            this.socket = socket;
            this.mode = mode;
            this.reply = reply;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (mode.equals("timeout") || mode.equals("retry-route-change") ||
                    (mode.equals("retry-reply") && (socket.triggers < 2 || position > 0))) {
                try { Thread.sleep(200); } catch (InterruptedException e) { throw new IOException(e); }
                throw new SocketTimeoutException();
            }
            if (mode.equals("drain-ack")) {
                if (ackStartNanos == 0) {
                    ackStartNanos = System.nanoTime();
                    nextAckNanos = ackStartNanos;
                }
                while (true) {
                    if (socket.closed) throw new IOException("socket closed");
                    if (socket.triggers > 0) return -1;
                    if (acksEmitted < 10) {
                        if (System.nanoTime() >= nextAckNanos) {
                            acksEmitted++;
                            nextAckNanos += 500_000_000L;
                            b[off] = (byte) 0x82;
                            b[off + 1] = (byte) 0x86;
                            b[off + 2] = (byte) 0x96;
                            return 3;
                        }
                    }
                    try { Thread.sleep(20); } catch (InterruptedException e) { throw new IOException(e); }
                }
            }
            while (true) {
                if (socket.closed) throw new IOException("socket closed");
                if (socket.triggers > 0) break;
                try { Thread.sleep(20); } catch (InterruptedException e) { throw new IOException(e); }
            }
            if (mode.equals("read-error")) throw new IOException("Synthetic read error");
            if (position < reply.length) {
                int n = Math.min(len, reply.length - position);
                System.arraycopy(reply, position, b, off, n);
                position += n;
                return n;
            }
            return -1;
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : one[0] & 0xff;
        }
    }

    private static final class Attempt extends Socket {
        final InetAddress address;
        final boolean refuse;
        final TriggerAwareOutput body = new TriggerAwareOutput();
        volatile int triggers;
        long triggerAt;
        InputStream input = InputStream.nullInputStream();
        @Override public InputStream getInputStream() { return input; }
        int expectedPort = 10086;
        volatile boolean connected;
        volatile boolean closed;

        Attempt(InetAddress address, boolean refuse) {
            this.address = address;
            this.refuse = refuse;
        }

        @Override public void connect(SocketAddress target, int timeout) throws IOException {
            if (!new InetSocketAddress(address, expectedPort).equals(target)) throw new AssertionError("Wrong OTA endpoint");
            if (refuse) throw new ConnectException("Synthetic refusal");
            connected = true;
        }
        @Override public void setTcpNoDelay(boolean enabled) { }
        @Override public void setSoTimeout(int timeout) { }
        @Override public OutputStream getOutputStream() { return body; }
        @Override public void close() {
            if (triggers > 0 && System.nanoTime() - triggerAt < 1_990_000_000L)
                throw new AssertionError("Closed before the two-second hold");
            closed = true;
        }

        private final class TriggerAwareOutput extends ByteArrayOutputStream {
            @Override public synchronized void write(byte[] b, int off, int len) {
                super.write(b, off, len);
                checkTrigger();
            }

            @Override public synchronized void write(int b) {
                super.write(b);
                checkTrigger();
            }

            private void checkTrigger() {
                byte[] data = buf;
                int n = count;
                if (n >= 3 && data[n - 3] == 'O' && data[n - 2] == 'T' && data[n - 1] == 'A') {
                    if (triggers > 0 && System.nanoTime() - triggerAt < 1_990_000_000L)
                        throw new AssertionError("Repeated OTA before the two-second hold");
                    triggerAt = System.nanoTime();
                    triggers++;
                }
            }
        }
    }
}
