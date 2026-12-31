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

    private static byte[] httpRequest(String path, byte[] body) {
        return httpRequest(path, body, "192.168.0.1");
    }

    private static byte[] httpRequest(String path, byte[] body, String host) {
        byte[] headers = bytes("POST /zeehomb-display/" + path + " HTTP/1.1\r\n"
            + "Host: " + host + ":10086\r\nOrigin: https://lswlc33.github.io\r\nX-Zeehomb-Meter: 1\r\n"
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
        check(exchange(bytes("\u00ac\u00edZHSPD1?\n"), "AE3PRO WS.2.03 0\n",
            s -> MeterDisplayWire.exchange(s, "AE3PRO", null)).version().equals("WS.2.03"), "AE3 Pro display identity");
        check(exchange(bytes("\u00ac\u00edZHCAR1O045\n"), "AE5I WS.2.02 CARD 045 1\n",
            s -> MeterDisplayWire.exchangeCard(s, "WS.2.02", new MeterDisplayWire.CardRequest('O', 45))).opacity() == 45, "Speed card opacity");
        String http = "HTTP/1.1 200 OK\r\n\r\n";
        byte[] carplayRequest = bytes("POST /zeehomb-display/carplay/log/read HTTP/1.1\r\n"
            + "Host: 192.168.0.1:10086\r\nOrigin: https://lswlc33.github.io\r\nX-Zeehomb-Meter: 1\r\n"
            + "Connection: close\r\nContent-Length: 0\r\n\r\n");
        String carplay = "AE5I WS.2.28 CARPLAY LOG1\n84 receiver.executable_missing\n88 menu.waiting\nEND\n";
        check(exchange(carplayRequest, http + carplay, MeterDisplayWire::carplayLog).equals(carplay), "CarPlay diagnostic snapshot");
        String combined = "AE5I WS.2.29 CARPLAY LOG1\n1234 menu.waiting\n1235 receiver.mfi_sign_ok rc=0\nEND\n";
        check(exchange(carplayRequest, http + combined, MeterDisplayWire::carplayLog).equals(combined), "Combined CarPlay diagnostics");
        StringBuilder retained = new StringBuilder("AE5I WS.2.29 CARPLAY LOG1\n");
        for (int index = 0; index < 128; index++) retained.append(index).append(" receiver.mfi_sign_ok rc=0\n");
        retained.append("END\n");
        check(exchange(carplayRequest, http + retained, MeterDisplayWire::carplayLog).equals(retained.toString()), "Combined retention limit");
        try {
            exchange(carplayRequest, http + carplay.substring(0, carplay.length() - 4), MeterDisplayWire::carplayLog);
            throw new AssertionError("Incomplete diagnostic snapshot accepted");
        } catch (IOException expected) { }
        String audio = "AE5I WS.2.02 AUDIO ";
        check(exchange(httpRequest("audio/read", new byte[0]), http + audio + "READY\n", s -> MeterDisplayWire.audioReady(s, "WS.2.02")), "Audio capability");
        check(!exchange(httpRequest("audio/read", new byte[0]), http + "AE5I WS.2.01 AUDIO READY\n", s -> MeterDisplayWire.audioReady(s, "WS.2.02")), "Ignore old version for audio");
        byte[] mp3 = bytes("ID3\u0004");
        check(exchange(httpRequest("audio/3", mp3), http + audio + "QUEUED 3\n", s -> MeterDisplayWire.sendAudio(s, "WS.2.02", 3, mp3)), "Matching audio slot");
        check(!exchange(httpRequest("audio/3", mp3), http + audio + "REJECTED\n", s -> MeterDisplayWire.sendAudio(s, "WS.2.02", 3, mp3)), "Queue rejection");
        try {
            exchange(httpRequest("audio/3", mp3), http + audio + "QUEUED 4\n", s -> MeterDisplayWire.sendAudio(s, "WS.2.02", 3, mp3));
            throw new AssertionError("Mismatched audio slot accepted");
        } catch (IOException expected) { }
        check(exchange(httpRequest("audio/read", new byte[0]), http + "AE5I WS.2.03 AUDIO READY\n",
            s -> MeterDisplayWire.audioReady(s, "WS.2.03")), "Audio retained on gesture firmware");
        for (String model : new String[]{"AE3", "AE3PRO", "AE3I", "AE3IPRO"})
            check(MeterDisplayWire.audioHost(model).equals("192.168.49.1"), "AE3 audio host " + model);
        check(MeterDisplayWire.audioHost("AE5I").equals("192.168.0.1"), "AE5i audio host");
        byte[] probe = httpRequest("audio/read", new byte[0], "192.168.49.1");
        String ae3 = "AE3PRO WS.1.00 AUDIO ";
        check(exchange(probe, http + ae3 + "READY\n", s -> MeterDisplayWire.probeAudio(s, "AE3PRO"))
            .equals("WS.1.00"), "AE3 Pro audio capability");
        check(exchange(httpRequest("audio/3", mp3, "192.168.49.1"), http + ae3 + "QUEUED 3\n",
            s -> MeterDisplayWire.sendAudio(s, "AE3PRO", "WS.1.00", 3, mp3)), "AE3 Pro matching audio slot");
        try {
            exchange(probe, http + ae3 + "READY\n", s -> MeterDisplayWire.probeAudio(s, "AE3I"));
            throw new AssertionError("Wrong model accepted");
        } catch (IOException expected) { }
        var keys = new MeterDisplayWire.KeySettings(true, 1, 2, 3, 350, 800);
        check(exchange(bytes("\u00ac\u00edZHKEY1?\n"), "AE3I WS.2.03 KEY 112303500800\n",
            s -> MeterDisplayWire.exchangeKey(s, "AE3I", "WS.2.03", null)).equals(keys), "AE3i custom key detection");
        try {
            exchange(bytes("\u00ac\u00edZHKEY1?\n"), "AE3I WS.2.03 KEY 112303500800\n",
                s -> MeterDisplayWire.exchangeKey(s, "AE3PRO", "WS.2.03", null));
            throw new AssertionError("Wrong key model accepted");
        } catch (IOException expected) { }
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
        // 2026-12-10：能力门控从等值匹配改成按版本号大小比较，WS.2.33 及以后继承 WS.2.00/2.03/2.04 的能力。
        for (String newer : new String[] {"WS.2.33", "WS.2.34", "WS.2.100"}) {
            check(MeterDisplayWire.supportsCards(newer), newer + " supports speed cards");
            check(MeterDisplayWire.supportsKey(newer), newer + " supports custom keys");
            check(MeterDisplayWire.supportsSpeedGesture(newer), newer + " supports speed display gestures");
            check(MeterDisplayWire.supportsAudio(newer), newer + " supports offline audio");
        }
        for (String introduced : new String[] {"WS.2.00", "WS.2.01", "WS.2.02", "WS.2.03", "WS.2.04", "WS.2.05", "WS.2.32"}) {
            check(MeterDisplayWire.supportsCards(introduced), introduced + " keeps speed cards");
            check(MeterDisplayWire.supportsAudio(introduced) == MeterDisplayWire.atLeast(introduced, 2, 2), introduced + " audio threshold");
            check(MeterDisplayWire.supportsKey(introduced) == MeterDisplayWire.atLeast(introduced, 2, 3), introduced + " key threshold");
            check(MeterDisplayWire.supportsSpeedGesture(introduced) == MeterDisplayWire.atLeast(introduced, 2, 4), introduced + " gesture threshold");
        }
        check(MeterDisplayWire.supportsCards("WS.2.99"), "Late minor version keeps speed cards");
        check(MeterDisplayWire.supportsKey("WS.2.03") && !MeterDisplayWire.supportsSpeedGesture("WS.2.03"),
            "WS.2.03 has custom keys without speed display gestures");
        check(!MeterDisplayWire.supportsKey("WS.2.02") && !MeterDisplayWire.supportsSpeedGesture("WS.2.02") && MeterDisplayWire.supportsAudio("WS.2.02"),
            "WS.2.02 has offline audio only");
        check(!MeterDisplayWire.supportsCards("WS.1.99") && !MeterDisplayWire.supportsKey("WS.1.99")
            && !MeterDisplayWire.supportsSpeedGesture("WS.1.99") && !MeterDisplayWire.supportsAudio("WS.1.99"),
            "Legacy version keeps its separate display allowance");
        check(MeterDisplayWire.atLeast("WS.3.00", 2, 100) && !MeterDisplayWire.atLeast("WS.2.99", 2, 100),
            "Major version dominates the minor version");
        check(MeterDisplayWire.atLeast(MeterDisplayWire.AUDIO_VERSION, 2, 2), "Offline audio introduction version");
        for (String invalid : new String[] {null, "", "WS.2", "2.33", "WS.2.", "WS.x.yy", "ws.2.33", " WS.2.33", "WS.2.33 ", "WS.2.33\n",
            "AE5I WS.2.33", "WS.99999999999999999999.1"}) {
            String label = "Version must stay unsupported and silent: " + invalid;
            check(!MeterDisplayWire.atLeast(invalid, 2, 0), label);
            check(!MeterDisplayWire.atLeast(invalid, 0, 0), label);
            check(!MeterDisplayWire.supportsCards(invalid) && !MeterDisplayWire.supportsKey(invalid)
                && !MeterDisplayWire.supportsSpeedGesture(invalid) && !MeterDisplayWire.supportsAudio(invalid), label);
        }
        check(exchange(bytes("\u00ac\u00edZHSPD1?\n"), "AE5I WS.1.98 0\n",
            s -> MeterDisplayWire.exchange(s, null)).version().equals("WS.1.98"), "Identify WS independently of feature support");
        check(!MeterDisplayWire.supportsSpeed("WS.1.98") && MeterDisplayWire.supportsSpeed("WS.1.99"),
            "Speed control version floor");
        check(exchange(bytes("\u00ac\u00edZHSPD1?\n"), "AE5I WS.2.33 0\n",
            s -> MeterDisplayWire.exchange(s, null)).version().equals("WS.2.33"), "WS.2.33 display detected");
        check(exchange(bytes("\u00ac\u00edZHSPD11\n"), "AE5I WS.2.100 1\n",
            s -> MeterDisplayWire.exchange(s, true)).actual(), "Three-digit minor version detected");
        check(exchange(bytes("\u00ac\u00edZHCAR1O045\n"), "AE5I WS.2.33 CARD 045 1\n",
            s -> MeterDisplayWire.exchangeCard(s, "WS.2.33", new MeterDisplayWire.CardRequest('O', 45))).opacity() == 45,
            "WS.2.33 speed card");
        var newerGestures = new MeterDisplayWire.KeySettings(true, 4, 5, 6, 350, 800);
        check(exchange(bytes("\u00ac\u00edZHKEY1145603500800\n"), "AE5I WS.2.33 KEY 145603500800\n",
            s -> MeterDisplayWire.exchangeKey(s, "WS.2.33", newerGestures)).equals(newerGestures), "WS.2.33 gesture actions 4-6");
        var wideMinorGestures = new MeterDisplayWire.KeySettings(true, 5, 6, 4, 350, 800);
        check(exchange(bytes("\u00ac\u00edZHKEY1156403500800\n"), "AE5I WS.2.100 KEY 156403500800\n",
            s -> MeterDisplayWire.exchangeKey(s, "WS.2.100", wideMinorGestures)).equals(wideMinorGestures),
            "WS.2.100 gesture actions");
        check(exchange(bytes("\u00ac\u00edZHKEY1O\n"), "AE5I WS.2.33 KEY OEM\n", s -> {
            MeterDisplayWire.exchangeOemKey(s); return true;
        }), "Return button ownership to OEM on WS.2.33");
        check(exchange(bytes("\u00ac\u00edZHKEY1O\n"), "AE5I WS.2.100 KEY OEM\n", s -> {
            MeterDisplayWire.exchangeOemKey(s); return true;
        }), "Return button ownership to OEM on WS.2.100");
        try {
            exchange(bytes("\u00ac\u00edZHKEY1O\n"), "AE5I WS.2.33 KEY 112303500800\n", s -> {
                MeterDisplayWire.exchangeOemKey(s); return true;
            });
            throw new AssertionError("Stored key reply accepted as OEM confirmation");
        } catch (IOException expected) { }
        try {
            exchange(bytes("\u00ac\u00edZHSPD1?\n"), "AE3 WS.2.33 0\n", s -> MeterDisplayWire.exchange(s, "AE5I", null));
            throw new AssertionError("Wrong display model accepted on WS.2.33");
        } catch (IOException expected) { }
        String battery = "AE5I WS.2.08 BATTERY ";
        byte[] readBattery = httpRequest("battery/read", new byte[0]);
        String setting = MeterDisplayWire.batterySetting(72, 120);
        check(setting.equals("72120") && MeterDisplayWire.batterySetting(48, 1).equals("48001")
            && MeterDisplayWire.batterySetting(60, 999).equals("60999"), "Encode nominal voltage and capacity");
        check(exchange(readBattery, http + battery + "00000\n", s -> MeterDisplayWire.exchangeBattery(s, null)).oem(), "Battery capability and OEM read");
        String ae3Battery = "AE3PRO WS.1.00 BATTERY ";
        check(exchange(httpRequest("battery/read", new byte[0], "192.168.49.1"), http + ae3Battery + "00000\n",
            s -> MeterDisplayWire.exchangeBattery(s, "AE3PRO", null)).oem(), "AE3 Pro battery read and address");
        try {
            exchange(httpRequest("battery/read", new byte[0], "192.168.49.1"), http + ae3Battery + "00000\n",
                s -> MeterDisplayWire.exchangeBattery(s, "AE3I", null));
            throw new AssertionError("Wrong battery model accepted");
        } catch (IOException expected) { }
        var savedBattery = exchange(httpRequest("battery/" + setting, new byte[0]), http + battery + "72120\n",
            s -> MeterDisplayWire.exchangeBattery(s, setting));
        check(savedBattery.version().equals("WS.2.08") && savedBattery.volts() == 72 && savedBattery.ampHours() == 120,
            "Matching 72 V / 120 Ah report");
        check(exchange(httpRequest("battery/00000", new byte[0]), http + battery + "00000\n",
            s -> MeterDisplayWire.exchangeBattery(s, MeterDisplayWire.OEM_BATTERY)).oem(), "Restore factory estimate");
        for (String bad : new String[] {"AE5I WS.2.07 0\n", battery + "84001\n", battery + "72000\n", battery + "72120"}) {
            try {
                exchange(readBattery, http + bad, s -> MeterDisplayWire.exchangeBattery(s, null));
                throw new AssertionError("Unsupported or invalid battery report accepted");
            } catch (IOException expected) { }
        }
        try {
            exchange(httpRequest("battery/72120", new byte[0]), http + battery + "72119\n",
                s -> MeterDisplayWire.exchangeBattery(s, setting));
            throw new AssertionError("Mismatched capacity accepted");
        } catch (IOException expected) { }
        System.out.println("AE5i instrument wire checks passed");
    }
}
