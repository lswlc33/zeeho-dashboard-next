package io.github.lswlc33.zeehowebnext.cast;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.LinkedHashSet;
import java.util.Iterator;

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

    public static boolean isAnnouncementPort(int port) {
        return port >= CastWire.PORT_STATUS && port <= CastWire.PORT_STATUS + 9;
    }

    public static Socket connect(String host, int timeout, boolean zeeho, int advertisedPort,
                                 BoundSocket bound, Attempt attempt) throws IOException {
        int first = CastWire.PORT_STATUS;
        LinkedHashSet<Integer> ports = new LinkedHashSet<>();
        if (zeeho && isAnnouncementPort(advertisedPort)) ports.add(advertisedPort);
        // EasyConn firmware tries ten consecutive ports if the default bind fails.
        for (int port = first; port <= (zeeho ? first + 9 : first); port++) ports.add(port);
        for (Iterator<Integer> remaining = ports.iterator(); remaining.hasNext();) {
            int port = remaining.next();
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
                if (socket == null || !(error instanceof ConnectException) || !remaining.hasNext()) throw error;
            } finally {
                attempt.finished(port, socket, failure, (System.nanoTime() - start) / 1_000_000L);
            }
        }
        throw new AssertionError("no announcement port");
    }
}
