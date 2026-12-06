package io.github.lswlc33.zeehowebnext;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

public final class MeterPackPusherRouteContract {
    public static void main(String[] args) throws Exception {
        InetAddress address = InetAddress.getByName("192.0.2.1");
        File file = new File(args[0], "synthetic.bin");
        Files.writeString(file.toPath(), "fixture");
        Attempt refused = new Attempt(address, true);
        Attempt accepted = new Attempt(address, false);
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
        boolean pushed = MeterPackPusher.push(address, () -> refused.closed ? accepted : refused, file, false, callback);
        if (pushed || !refused.closed || !accepted.connected || !accepted.closed || accepted.body.size() != 0) {
            throw new AssertionError("Retry must use the bound factory and recheck the selected route before sending");
        }
        if (!diagnostics.equals(List.of("1:ConnectException", "2:ok"))) {
            throw new AssertionError("Report each TCP attempt before transfer");
        }
        System.out.println("PASS OTA bound socket retry and route change before transfer");
    }

    private static final class Attempt extends Socket {
        final InetAddress address;
        final boolean refuse;
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        boolean connected;
        boolean closed;

        Attempt(InetAddress address, boolean refuse) {
            this.address = address;
            this.refuse = refuse;
        }

        @Override public void connect(SocketAddress target, int timeout) throws IOException {
            if (!new InetSocketAddress(address, 10086).equals(target)) throw new AssertionError("Wrong OTA endpoint");
            if (refuse) throw new ConnectException("Synthetic refusal");
            connected = true;
        }
        @Override public void setTcpNoDelay(boolean enabled) { }
        @Override public void setSoTimeout(int timeout) { }
        @Override public ByteArrayOutputStream getOutputStream() { return body; }
        @Override public void close() { closed = true; }
    }
}
