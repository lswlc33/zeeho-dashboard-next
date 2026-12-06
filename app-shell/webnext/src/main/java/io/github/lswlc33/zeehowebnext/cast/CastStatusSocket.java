package io.github.lswlc33.zeehowebnext.cast;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;

public final class CastStatusSocket {
    private CastStatusSocket() { }

    @FunctionalInterface
    public interface BoundSocket {
        Socket create() throws IOException;
    }

    @FunctionalInterface
    public interface Attempt {
        void finished(int port, Socket socket, Exception error, long elapsedMs);
    }

    public static Socket connect(String host, int timeout, boolean zeeho, BoundSocket bound, Attempt attempt) throws IOException {
        int first = CastWire.PORT_STATUS;
        // EasyConn firmware tries ten consecutive ports if the default bind fails.
        int last = zeeho ? first + 9 : first;
        for (int port = first; ; port++) {
            long start = System.nanoTime();
            Socket socket = null;
            Exception failure = null;
            try {
                socket = bound.create();
                socket.connect(new InetSocketAddress(host, port), timeout);
                return socket;
            } catch (IOException | RuntimeException error) {
                failure = error;
                if (socket != null) {
                    try { socket.close(); } catch (IOException closeError) { error.addSuppressed(closeError); }
                }
                if (socket == null || !(error instanceof ConnectException) || port == last) throw error;
            } finally {
                attempt.finished(port, socket, failure, (System.nanoTime() - start) / 1_000_000L);
            }
        }
    }
}
