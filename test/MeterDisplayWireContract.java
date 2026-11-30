package io.github.lswlc33.zeehowebnext;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class MeterDisplayWireContract {
    private interface Exchange<T> { T run(Socket socket) throws IOException; }

    private static <T> T exchange(byte[] request, String response, Exchange<T> operation) throws Exception {
        InetAddress address = InetAddress.getLoopbackAddress();
        try (ServerSocket server = new ServerSocket(0, 1, address)) {
            server.setSoTimeout(3000);
            FutureTask<Void> peer = new FutureTask<>(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(3000);
                    check(Arrays.equals(request, socket.getInputStream().readNBytes(request.length)), "Request bytes");
                    for (byte value : bytes(response)) socket.getOutputStream().write(value);
                }
                return null;
            });
            new Thread(peer).start();
            try (Socket client = new Socket(address, server.getLocalPort())) {
                return operation.run(client);
            } finally {
                peer.get(5, TimeUnit.SECONDS);
            }
        }
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] audioRequest(String slot, byte[] body) {
        byte[] headers = bytes("POST /zeehomb-display/audio/" + slot + " HTTP/1.1\r\n"
            + "Host: 192.168.0.1:10086\r\nOrigin: https://lswlc33.github.io\r\nX-Zeehomb-Meter: 1\r\n"
            + "Connection: close\r\nContent-Length: " + body.length + "\r\n\r\n");
        byte[] request = Arrays.copyOf(headers, headers.length + body.length);
        System.arraycopy(body, 0, request, headers.length, body.length);
        return request;
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }

    public static void main(String[] args) throws Exception {
        check(exchange(bytes("\u00ac\u00edZHSPD1?\n"), "AE5I WS.1.99 0\n", s -> MeterDisplayWire.exchange(s, null)).version().equals("WS.1.99"), "Legacy display");
        check(exchange(bytes("\u00ac\u00edZHSPD11\n"), "AE5I WS.2.02 1\n", s -> MeterDisplayWire.exchange(s, true)).actual(), "Actual speed acknowledgement");
        check(exchange(bytes("\u00ac\u00edZHCAR1O045\n"), "AE5I WS.2.02 CARD 045 1\n",
            s -> MeterDisplayWire.exchangeCard(s, "WS.2.02", new MeterDisplayWire.CardRequest('O', 45))).opacity() == 45, "Speed card opacity");
        String http = "HTTP/1.1 200 OK\r\n\r\n";
        String audio = "AE5I WS.2.02 AUDIO ";
        check(exchange(audioRequest("read", new byte[0]), http + audio + "READY\n", s -> MeterDisplayWire.audioReady(s, "WS.2.02")), "Audio capability");
        check(!exchange(audioRequest("read", new byte[0]), http + "AE5I WS.2.01 AUDIO READY\n", s -> MeterDisplayWire.audioReady(s, "WS.2.02")), "Ignore old version for audio");
        byte[] mp3 = bytes("ID3\u0004");
        check(exchange(audioRequest("3", mp3), http + audio + "QUEUED 3\n", s -> MeterDisplayWire.sendAudio(s, "WS.2.02", 3, mp3)), "Matching audio slot");
        check(!exchange(audioRequest("3", mp3), http + audio + "REJECTED\n", s -> MeterDisplayWire.sendAudio(s, "WS.2.02", 3, mp3)), "Queue rejection");
        try {
            exchange(audioRequest("3", mp3), http + audio + "QUEUED 4\n", s -> MeterDisplayWire.sendAudio(s, "WS.2.02", 3, mp3));
            throw new AssertionError("Mismatched audio slot accepted");
        } catch (IOException expected) { }
        check(exchange(audioRequest("read", new byte[0]), http + "AE5I WS.2.03 AUDIO READY\n",
            s -> MeterDisplayWire.audioReady(s, "WS.2.03")), "Audio retained on gesture firmware");
        var keys = new MeterDisplayWire.KeySettings(true, 1, 2, 3, 350, 800);
        check(exchange(bytes("\u00ac\u00edZHKEY1?\n"), "AE5I WS.2.03 KEY 112303500800\n",
            s -> MeterDisplayWire.exchangeKey(s, "WS.2.03", null)).equals(keys), "Custom key detection");
        check(exchange(bytes("\u00ac\u00edZHKEY1112303500800\n"), "AE5I WS.2.03 KEY 112303500800\n",
            s -> MeterDisplayWire.exchangeKey(s, "WS.2.03", keys)).equals(keys), "Custom key save");
        try {
            exchange(bytes("\u00ac\u00edZHKEY1112303500800\n"), "AE5I WS.2.03 KEY 112303510800\n",
                s -> MeterDisplayWire.exchangeKey(s, "WS.2.03", keys));
            throw new AssertionError("Different settings accepted");
        } catch (IOException expected) { }
        var displayKeys = new MeterDisplayWire.KeySettings(true, 4, 4, 4, 350, 800);
        check(exchange(bytes("\u00ac\u00edZHKEY1144403500800\n"), "AE5I WS.2.04 KEY 144403500800\n",
            s -> MeterDisplayWire.exchangeKey(s, "WS.2.04", displayKeys)).equals(displayKeys), "Speed display gesture save");
        var customActions = new MeterDisplayWire.KeySettings(true, 5, 6, 5, 350, 800);
        check(exchange(bytes("\u00ac\u00edZHKEY1156503500800\n"), "AE5I WS.2.04 KEY 156503500800\n",
            s -> MeterDisplayWire.exchangeKey(s, "WS.2.04", customActions)).equals(customActions), "Hello and seat unlock gestures");
        check(exchange(bytes("\u00ac\u00edZHKEY1O\n"), "AE5I WS.2.04 KEY OEM\n", s -> {
            MeterDisplayWire.exchangeOemKey(s); return true;
        }), "Return button ownership to OEM");
        try {
            exchange(bytes("\u00ac\u00edZHKEY1?\n"), "AE5I WS.2.03 KEY 144403500800\n",
                s -> MeterDisplayWire.exchangeKey(s, "WS.2.03", null));
            throw new AssertionError("Speed gesture accepted on WS.2.03");
        } catch (IOException expected) { }
        System.out.println("AE5i instrument wire checks passed");
    }
}
