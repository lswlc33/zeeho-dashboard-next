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
    /** 仪表回执里的固件版本号，例如 WS.2.33；次版本允许超过两位（WS.2.100），不被固定宽度卡住。 */
    private static final Pattern VERSION_PATTERN = Pattern.compile("WS\\.([0-9]+)\\.([0-9]+)");
    /** 单条回执的缓冲上限，只用于限制内存；真正的帧校验仍是「读完一条回执后连接结束」。 */
    private static final int MAX_REPLY_LENGTH = 128;

    /**
     * 解析仪表固件版本为 {主版本, 次版本}。只接受完整的 {@code WS.<数字>.<数字>}；
     * null、空串、"2.33"、"WS.2"、超出 int 的数字等一律返回 null，绝不抛出异常。
     */
    private static int[] parseVersion(String version) {
        if (version == null) return null;
        var matcher = VERSION_PATTERN.matcher(version);
        if (!matcher.matches()) return null;
        try {
            return new int[] { Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)) };
        } catch (NumberFormatException overflow) {
            return null;
        }
    }

    /** 仪表版本是否不低于 major.minor；无法解析的版本按不支持处理。 */
    static boolean atLeast(String version, int major, int minor) {
        int[] parsed = parseVersion(version);
        if (parsed == null) return false;
        return parsed[0] > major || (parsed[0] == major && parsed[1] >= minor);
    }

    /** 速度卡自 WS.2.00 起可用，WS.2.33 及以后版本同样可用。 */
    static boolean supportsCards(String version) { return atLeast(version, 2, 0); }

    /** 自定义键（动作码 0–3）自 WS.2.03 起可用。 */
    static boolean supportsKey(String version) { return atLeast(version, 2, 3); }

    /** 解速／限速表显等动作码 4/5/6 自 WS.2.04 起可用，WS.2.05–WS.2.33 继承。 */
    static boolean supportsSpeedGesture(String version) { return atLeast(version, 2, 4); }

    /** 离线音效自 WS.2.02 起可用。 */
    static boolean supportsAudio(String version) { return atLeast(version, 2, 2); }

    static boolean supportsModel(String model) {
        return "AE5I".equals(model) || model != null && model.matches("AE3(?:PRO|I(?:PRO)?)?");
    }

    static boolean isAe3Model(String model) {
        return model != null && model.matches("AE3(?:PRO|I(?:PRO)?)?");
    }

    static boolean supportsSpeed(String version) { return atLeast(version, 1, 99); }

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
        String reply = exchangeLine(socket, "ZHKEY1" + (requested == null ? "?" : requested.command()));
        if (!reply.startsWith(prefix) || !reply.endsWith("\n"))
            throw new IOException("仪表自定义键回执无效");
        String value = reply.substring(prefix.length(), reply.length() - 1);
        if (!value.matches(pattern)) throw new IOException("仪表自定义键回执无效");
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

    /** 原车按键回执不绑固定版本：AE5I WS.2.04 / WS.2.33 / WS.2.100 都合法。 */
    private static final Pattern OEM_KEY_REPLY = Pattern.compile("AE5I WS\\.[0-9]+\\.[0-9]+ KEY OEM\\n");

    static void exchangeOemKey(Socket socket) throws IOException {
        if (!OEM_KEY_REPLY.matcher(exchangeLine(socket, "ZHKEY1O")).matches())
            throw new IOException("仪表未确认切回原车按键");
    }

    /**
     * 发送一条命令，读取一条以 \n 结束的回执。回执长度按内容判定，不再按版本号宽度预设，
     * 因此 WS.2.100 这类更长的版本号不会被截断；读完回执仍要求连接结束，保持原有帧校验强度。
     */
    private static String exchangeLine(Socket socket, String command) throws IOException {
        socket.setSoTimeout(2500);
        byte[] ascii = (command + '\n').getBytes(StandardCharsets.US_ASCII);
        byte[] request = new byte[ascii.length + 2];
        request[0] = (byte) 0xac;
        request[1] = (byte) 0xed;
        System.arraycopy(ascii, 0, request, 2, ascii.length);
        socket.getOutputStream().write(request);
        InputStream input = socket.getInputStream();
        byte[] reply = new byte[MAX_REPLY_LENGTH];
        int length = 0;
        while (true) {
            int value = input.read();
            if (value < 0 || value > 127) throw new IOException("仪表回执不完整");
            if (value == '\n') break;
            if (length == reply.length) throw new IOException("仪表回执长度无效");
            reply[length++] = (byte) value;
        }
        reply[length++] = (byte) '\n';
        if (input.read() != -1) throw new IOException("仪表回执长度无效");
        return new String(reply, 0, length, StandardCharsets.US_ASCII);
    }

    static Speed exchange(Socket socket, Boolean requested) throws IOException {
        return exchange(socket, "AE5I", requested);
    }

    static Speed exchange(Socket socket, String model, Boolean requested) throws IOException {
        if (!supportsModel(model)) throw new IOException("Unsupported instrument model");
        char action = requested == null ? '?' : requested ? '1' : '0';
        var match = Pattern.compile(Pattern.quote(model) + " (WS\\.[0-9]+\\.[0-9]+) ([01])\\n")
            .matcher(exchangeLine(socket, "ZHSPD1" + action));
        if (!match.matches()) throw new IOException("仪表车型或装机版本不匹配");
        String version = match.group(1);
        if (parseVersion(version) == null)
            throw new IOException("仪表车型或装机版本不匹配");
        boolean actual = "1".equals(match.group(2));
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
        String reply = exchangeLine(socket, "ZHCAR1" + requested.command());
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
        var match = replyPattern.matcher(http(socket, audioHost(model), "battery/" + operation, new byte[0], 1800, true, 512));
        if (!match.matches() || !validBattery(match.group(2)) || requested != null && !requested.equals(match.group(2))) {
            throw new IOException("Unrecognized battery reply");
        }
        return new Battery(match.group(1), match.group(2));
    }

    private static String audio(Socket socket, String operation, byte[] body) throws IOException {
        return audio(socket, "192.168.0.1", operation, body);
    }

    private static String audio(Socket socket, String host, String operation, byte[] body) throws IOException {
        return http(socket, host, "audio/" + operation, body, 12_000, false, 512);
    }

    static String carplayLog(Socket socket) throws IOException {
        String body = http(socket, audioHost("AE5I"), "carplay/log/read", new byte[0], 12_000, true, 22_000);
        if (!body.matches("AE5I WS\\.2\\.[0-9]{2} CARPLAY LOG1\n"
            + "(?:[0-9]{1,19} [a-z_]+\\.[a-z_]+(?: [A-Za-z0-9_.:=+-]+)*\n){1,128}END\n")) {
            throw new IOException("Invalid CarPlay diagnostics reply");
        }
        return body;
    }

    private static String http(Socket socket, String host, String path, byte[] body, int timeoutMs, boolean limitTotalRead, int maxReply) throws IOException {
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
            if (reply.size() + read > maxReply) throw new IOException("Instrument reply too large");
            reply.write(buffer, 0, read);
        }
        String value = new String(reply.toByteArray(), StandardCharsets.US_ASCII);
        int end = value.indexOf("\r\n\r\n");
        if (end < 0 || !value.startsWith("HTTP/1.1 200 OK\r\n")) throw new IOException("Invalid instrument HTTP reply");
        return value.substring(end + 4);
    }
}
