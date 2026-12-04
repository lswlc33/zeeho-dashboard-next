package io.github.lswlc33.zeehowebnext;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class MeterDisplayWire {
    static boolean supportsCards(String version) {
        return "WS.2.00".equals(version) || "WS.2.01".equals(version) || "WS.2.02".equals(version) || supportsKey(version);
    }
    static boolean supportsKey(String version) {
        return "WS.2.03".equals(version) || supportsSpeedGesture(version);
    }

    static boolean supportsSpeedGesture(String version) { return "WS.2.04".equals(version); }

    static boolean supportsModel(String model) {
        return "AE5I".equals(model) || model != null && model.matches("AE3(?:PRO|I(?:PRO)?)?");
    }

    static boolean isAe3Model(String model) {
        return model != null && model.matches("AE3(?:PRO|I(?:PRO)?)?");
    }

    private static final String LEGACY_VERSION = "WS.1.99";

    record Speed(String version, boolean actual) { }
    record Card(int opacity, int count) { }

    record CardRequest(char action, int value) {
        CardRequest {
            if (!(action == '?' && value == 0 || action == 'O' && value >= 0 && value <= 100
                || action == 'C' && (value == 1 || value == 2))) {
                throw new IllegalArgumentException("无效的速度卡设置");
            }
        }

        String command() {
            return action == '?' ? "?---" : String.format(Locale.ROOT, "%c%03d", action, value);
        }
    }

    record KeySettings(boolean enabled, int single, int twice, int hold, int gapMs, int holdMs) {
        KeySettings {
            if (single < 0 || single > 6 || twice < 0 || twice > 6 || hold < 0 || hold > 6
                || gapMs < 150 || gapMs > 700 || holdMs < 400 || holdMs > 4000)
                throw new IllegalArgumentException("无效的自定义键设置");
        }

        String command() {
            return String.format(Locale.ROOT, "%d%d%d%d%04d%04d", enabled ? 1 : 0,
                single, twice, hold, gapMs, holdMs);
        }
    }

    static KeySettings exchangeKey(Socket socket, String version, KeySettings requested) throws IOException {
        return exchangeKey(socket, "AE5I", version, requested);
    }

    static KeySettings exchangeKey(Socket socket, String model, String version, KeySettings requested) throws IOException {
        if (!supportsModel(model)) throw new IOException("Unsupported instrument model");
        if (!supportsKey(version)) throw new IOException("仪表版本不支持自定义键");
        String pattern = supportsSpeedGesture(version) ? "[01][0-6]{3}[0-9]{8}" : "[01][0-3]{3}[0-9]{8}";
        if (requested != null && !requested.command().matches(pattern))
            throw new IOException("仪表版本不支持所选动作");
        String prefix = model + " " + version + " KEY ";
        String reply = exchange(socket, "ZHKEY1" + (requested == null ? "?" : requested.command()), prefix.length() + 13);
        String value = reply.substring(prefix.length(), reply.length() - 1);
        if (!reply.startsWith(prefix) || !reply.endsWith("\n") || !value.matches(pattern))
            throw new IOException("仪表自定义键回执无效");
        try {
            KeySettings stored = new KeySettings(value.charAt(0) == '1', value.charAt(1) - '0',
                value.charAt(2) - '0', value.charAt(3) - '0',
                Integer.parseInt(value.substring(4, 8)), Integer.parseInt(value.substring(8)));
            if (requested != null && !requested.equals(stored)) throw new IOException("仪表未确认自定义键设置");
            return stored;
        } catch (IllegalArgumentException e) {
            throw new IOException("仪表自定义键回执无效", e);
        }
    }

    static void exchangeOemKey(Socket socket) throws IOException {
        String reply = exchange(socket, "ZHKEY1O", 21);
        if (!reply.matches("AE5I WS\\.2\\.04 KEY OEM\\n")) throw new IOException("仪表未确认切回原车按键");
    }

    private static String exchange(Socket socket, String command, int responseLength) throws IOException {
        socket.setSoTimeout(2500);
        byte[] ascii = (command + '\n').getBytes(StandardCharsets.US_ASCII);
        byte[] request = new byte[ascii.length + 2];
        request[0] = (byte) 0xac;
        request[1] = (byte) 0xed;
        System.arraycopy(ascii, 0, request, 2, ascii.length);
        socket.getOutputStream().write(request);
        InputStream input = socket.getInputStream();
        byte[] reply = new byte[responseLength];
        for (int index = 0; index < reply.length; index++) {
            int value = input.read();
            if (value < 0 || value > 127) throw new IOException("仪表回执不完整");
            reply[index] = (byte) value;
        }
        if (input.read() != -1) throw new IOException("仪表回执长度无效");
        return new String(reply, StandardCharsets.US_ASCII);
    }

    static Speed exchange(Socket socket, Boolean requested) throws IOException {
        return exchange(socket, "AE5I", requested);
    }

    static Speed exchange(Socket socket, String model, Boolean requested) throws IOException {
        if (!supportsModel(model)) throw new IOException("Unsupported instrument model");
        char action = requested == null ? '?' : requested ? '1' : '0';
        String reply = exchange(socket, "ZHSPD1" + action, (model + " WS.2.00 0\n").length());
        if (!reply.matches(Pattern.quote(model) + " WS\\.\\d+\\.\\d+ [01]\\n"))
            throw new IOException("仪表车型或装机版本不匹配");
        String version = reply.substring(model.length() + 1, model.length() + 8);
        if (!supportsCards(version) && !LEGACY_VERSION.equals(version))
            throw new IOException("仪表车型或装机版本不匹配");
        boolean actual = reply.equals(model + " " + version + " 1\n");
        if (requested != null && actual != requested) throw new IOException("仪表未确认新的表显状态");
        return new Speed(version, actual);
    }

    static Card exchangeCard(Socket socket, String version, CardRequest requested) throws IOException {
        return exchangeCard(socket, "AE5I", version, requested);
    }

    static Card exchangeCard(Socket socket, String model, String version, CardRequest requested) throws IOException {
        if (!supportsModel(model)) throw new IOException("Unsupported instrument model");
        if (!supportsCards(version)) throw new IOException("仪表版本不支持速度卡设置");
        String prefix = model + " " + version + " CARD ";
        String reply = exchange(socket, "ZHCAR1" + requested.command(), prefix.length() + 6);
        if (!reply.startsWith(prefix) || !reply.substring(prefix.length()).matches("[0-9]{3} [12]\\n"))
            throw new IOException("仪表速度卡回执无效");
        int opacity = Integer.parseInt(reply.substring(prefix.length(), prefix.length() + 3));
        int count = reply.charAt(prefix.length() + 4) - '0';
        if (opacity > 100 || requested.action == 'O' && opacity != requested.value
            || requested.action == 'C' && count != requested.value) {
            throw new IOException("仪表未确认新的速度卡设置");
        }
        return new Card(opacity, count);
    }

    static final int AUDIO_LIMIT = 200_000;
    static final String AUDIO_VERSION = "WS.2.02";

    static String audioHost(String model) {
        return isAe3Model(model) ? "192.168.49.1" : "192.168.0.1";
    }

    static boolean audioReady(Socket socket, String version) throws IOException {
        return audio(socket, "read", new byte[0]).equals("AE5I " + version + " AUDIO READY\n");
    }

    static String probeAudio(Socket socket, String model) throws IOException {
        if (!supportsModel(model)) throw new IOException("Unsupported instrument model");
        var reply = Pattern.compile(Pattern.quote(model) + " ([A-Za-z0-9][A-Za-z0-9._+-]{0,31}) AUDIO READY\n")
            .matcher(audio(socket, audioHost(model), "read", new byte[0]));
        if (!reply.matches()) throw new IOException("Instrument audio unavailable");
        return reply.group(1);
    }

    static boolean sendAudio(Socket socket, String version, int slot, byte[] body) throws IOException {
        return sendAudio(socket, "AE5I", version, slot, body);
    }

    static boolean sendAudio(Socket socket, String model, String version, int slot, byte[] body) throws IOException {
        if (!supportsModel(model)) throw new IOException("Unsupported instrument model");
        if (slot < 1 || slot > 5 || body.length < 4 || body.length > AUDIO_LIMIT)
            throw new IllegalArgumentException("Invalid audio slot or size");
        String prefix = model + " " + version + " AUDIO ";
        String response = audio(socket, audioHost(model), Integer.toString(slot), body);
        if (response.equals(prefix + "QUEUED " + slot + "\n")) return true;
        if (response.equals(prefix + "REJECTED\n")) return false;
        throw new IOException("Unrecognized audio reply");
    }

    static final String OEM_BATTERY = "00000";
    private static final Pattern BATTERY_REPLY = Pattern.compile("AE5I (WS\\.[0-9]+\\.[0-9]+) BATTERY ([0-9]{5})\n");

    record Battery(String version, String encoded) {
        boolean oem() { return encoded.equals(OEM_BATTERY); }
        int volts() { return Integer.parseInt(encoded.substring(0, 2)); }
        int ampHours() { return Integer.parseInt(encoded.substring(2)); }
    }

    static String batterySetting(int volts, int ampHours) {
        if ((volts != 48 && volts != 60 && volts != 72) || ampHours < 1 || ampHours > 999) {
            throw new IllegalArgumentException("Invalid battery voltage or capacity");
        }
        return String.format(Locale.ROOT, "%02d%03d", volts, ampHours);
    }

    private static boolean validBattery(String encoded) {
        return OEM_BATTERY.equals(encoded) || encoded.matches("(48|60|72)[0-9]{3}") && !encoded.endsWith("000");
    }

    static Battery exchangeBattery(Socket socket, String requested) throws IOException {
        return exchangeBattery(socket, "AE5I", requested);
    }

    static Battery exchangeBattery(Socket socket, String model, String requested) throws IOException {
        if (!supportsModel(model)) throw new IOException("Unsupported instrument model");
        if (requested != null && !validBattery(requested)) throw new IllegalArgumentException("Invalid battery setting");
        String operation = requested == null ? "read" : requested;
        Pattern replyPattern = "AE5I".equals(model) ? BATTERY_REPLY
            : Pattern.compile(Pattern.quote(model) + " (WS\\.[0-9]+\\.[0-9]+) BATTERY ([0-9]{5})\n");
        var match = replyPattern.matcher(http(socket, audioHost(model), "battery/" + operation, new byte[0], 1800, true));
        if (!match.matches() || !validBattery(match.group(2)) || requested != null && !requested.equals(match.group(2))) {
            throw new IOException("Unrecognized battery reply");
        }
        return new Battery(match.group(1), match.group(2));
    }

    private static String audio(Socket socket, String operation, byte[] body) throws IOException {
        return audio(socket, "192.168.0.1", operation, body);
    }

    private static String audio(Socket socket, String host, String operation, byte[] body) throws IOException {
        return http(socket, host, "audio/" + operation, body, 12_000, false);
    }

    private static String http(Socket socket, String path, byte[] body, int timeoutMs, boolean limitTotalRead) throws IOException {
        return http(socket, "192.168.0.1", path, body, timeoutMs, limitTotalRead);
    }

    private static String http(Socket socket, String host, String path, byte[] body, int timeoutMs, boolean limitTotalRead) throws IOException {
        socket.setSoTimeout(timeoutMs);
        byte[] headers = ("POST /zeehomb-display/" + path + " HTTP/1.1\r\n"
            + "Host: " + host + ":10086\r\nOrigin: https://lswlc33.github.io\r\n"
            + "X-Zeehomb-Meter: 1\r\nConnection: close\r\nContent-Length: " + body.length + "\r\n\r\n")
            .getBytes(StandardCharsets.US_ASCII);
        socket.getOutputStream().write(headers);
        if (body.length > 0) socket.getOutputStream().write(body);
        InputStream input = socket.getInputStream();
        ByteArrayOutputStream reply = new ByteArrayOutputStream();
        byte[] buffer = new byte[256];
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (true) {
            if (limitTotalRead) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new IOException("Instrument reply timed out");
                socket.setSoTimeout((int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
            }
            int read = input.read(buffer);
            if (read == -1) break;
            if (reply.size() + read > 512) throw new IOException("Instrument reply too large");
            reply.write(buffer, 0, read);
        }
        String value = new String(reply.toByteArray(), StandardCharsets.US_ASCII);
        int end = value.indexOf("\r\n\r\n");
        if (end < 0 || !value.startsWith("HTTP/1.1 200 OK\r\n")) throw new IOException("Invalid instrument HTTP reply");
        return value.substring(end + 4);
    }
}
