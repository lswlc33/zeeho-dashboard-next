package io.github.lswlc33.zeehowebnext;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/** 壁纸 TCP 协议；调用方连接外部端口、设置超时，并通过关闭 socket 取消。 */
public final class WallpaperWire {
    public static final int PORT = 10950;
    public static final int VERSION = 1, HEADER_BYTES = 10;
    public static final int CONTROL_SLICE = 0, CONTROL_REQUEST = 1, CONTROL_ACK = 2;
    public static final int INFO = 0x10000043, INFO_ACK = 0x80000043,
        SLICE = 0x10000044, COMPLETE = 0x10000045, COMPLETE_ACK = 0x80000045,
        VERIFY = 0x10000046;
    public static final int MAX_FRAME_PAYLOAD = 65536, MAX_NAME_BYTES = 255,
        MAX_METADATA_BYTES = 4096;
    public static final long MAX_FILE = 16L * 1024 * 1024;

    public enum Stage {
        HASHING, WAITING_INFO_ACK, SENDING, WAITING_COMPLETE_ACK,
        WAITING_VERIFICATION, VERIFIED
    }

    /** sent 仅指已写入并 flush 的本地文件字节，不能代表车辆已保存；VERIFIED 才是远端确认。 */
    public interface Progress {
        void update(Stage stage, long sent, long total) throws IOException;
    }

    private final DataInputStream in;
    private final DataOutputStream out;
    private boolean used;

    /** 不拥有两个流的生命周期；失败后调用方应关闭连接，不能复用失去帧边界的会话。 */
    public WallpaperWire(InputStream input, OutputStream output) {
        in = new DataInputStream(Objects.requireNonNull(input, "input"));
        out = new DataOutputStream(Objects.requireNonNull(output, "output"));
    }

    /** 同步、单次传输；元数据必须显式提供，返回意味着三个 code 字符串 "1" 全部收到。 */
    public synchronized void transfer(File zip, String wallpaperNum, String displayWallpaperSet,
                                      Progress progress) throws IOException {
        if (used) throw new IOException("Wallpaper session already used");
        if (zip == null || !zip.isFile() || !zip.canRead()) throw new IOException("Unreadable wallpaper file");
        String name = zip.getName();
        validateText(name, MAX_NAME_BYTES, "fileName");
        if (name.equals(".") || name.equals("..") || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0)
            throw new IOException("Invalid fileName");
        validateText(wallpaperNum, MAX_METADATA_BYTES, "wallpaperNum");
        validateText(displayWallpaperSet, MAX_METADATA_BYTES, "displayWallpaperSet");
        long total = zip.length();
        if (total <= 0 || total > MAX_FILE) throw new IOException("Wallpaper file size outside 1..16 MiB");
        used = true;
        notify(progress, Stage.HASHING, 0, total);
        MessageDigest digest = md5();
        byte[] buffer = new byte[MAX_FRAME_PAYLOAD];
        // 同一个文件句柄先哈希再回卷，避免重新打开路径时误读被替换的文件。
        try (FileInputStream file = new FileInputStream(zip)) {
            readFile(file, buffer, total, digest, null);
            String hash = hex(digest.digest());
            byte[] metadata = utf8("{\"fileName\":" + quote(name) + ",\"fileSize\":" + total
                + ",\"md5\":" + quote(hash) + ",\"wallpaperNum\":" + quote(wallpaperNum)
                + ",\"displayWallpaperSet\":" + quote(displayWallpaperSet) + "}");
            if (metadata.length > MAX_FRAME_PAYLOAD) throw new IOException("Wallpaper metadata too large");
            send(CONTROL_REQUEST, INFO, metadata, metadata.length);
            notify(progress, Stage.WAITING_INFO_ACK, 0, total);
            ack(INFO_ACK);
            file.getChannel().position(0);
            digest.reset();
            readFile(file, buffer, total, digest, progress == null ? (s, n, t) -> { } : progress);
            // 长度相同的原地改写也必须失败；不能把另一组字节当作 INFO 中声明的文件。
            if (!hash.equals(hex(digest.digest()))) throw new IOException("Wallpaper file changed during transfer");
        }
        send(CONTROL_REQUEST, COMPLETE, new byte[0], 0);
        notify(progress, Stage.WAITING_COMPLETE_ACK, total, total);
        ack(COMPLETE_ACK);
        notify(progress, Stage.WAITING_VERIFICATION, total, total);
        // VERIFY 是车辆主动发送的独立消息，不发 PREPARE、不改写 propertyId、不发送虚构确认。
        ack(VERIFY);
        notify(progress, Stage.VERIFIED, total, total);
    }

    private void readFile(InputStream file, byte[] buffer, long total, MessageDigest digest,
                          Progress progress) throws IOException {
        long count = 0;
        while (count < total) {
            int size = (int) Math.min(buffer.length, total - count);
            int offset = 0;
            while (offset < size) {
                int n = file.read(buffer, offset, size - offset);
                if (n < 0) throw new IOException("Wallpaper file truncated");
                if (n == 0) throw new IOException("Wallpaper file read made no progress");
                offset += n;
            }
            digest.update(buffer, 0, size);
            if (progress != null) send(CONTROL_SLICE, SLICE, buffer, size);
            count += size;
            if (progress != null) notify(progress, Stage.SENDING, count, total);
        }
        if (file.read() != -1) throw new IOException("Wallpaper file grew during transfer");
    }

    private void send(int control, int property, byte[] body, int length) throws IOException {
        if (length < 0 || length > MAX_FRAME_PAYLOAD) throw new IOException("Invalid outgoing frame length");
        out.writeByte(VERSION);
        out.writeByte(control);
        out.writeInt(property);
        out.writeInt(length);
        out.write(body, 0, length);
        out.flush();
    }

    private void ack(int expected) throws IOException {
        int version = in.readUnsignedByte(), control = in.readUnsignedByte();
        int property = in.readInt(), length = in.readInt();
        if (version != VERSION || control != CONTROL_ACK || property != expected)
            throw new IOException("Unexpected wallpaper ACK header");
        if (length <= 0 || length > MAX_FRAME_PAYLOAD) throw new IOException("Invalid wallpaper ACK length");
        byte[] body = new byte[length];
        in.readFully(body);
        String json;
        try {
            json = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString();
        } catch (CharacterCodingException error) {
            throw new IOException("Invalid wallpaper ACK UTF-8", error);
        }
        if (!"1".equals(new AckJson(json).code())) throw new IOException("Wallpaper ACK code is not string 1");
    }

    private static void notify(Progress listener, Stage stage, long sent, long total) throws IOException {
        if (listener != null) listener.update(stage, sent, total);
    }

    private static void validateText(String value, int maxBytes, String label) throws IOException {
        if (value == null || value.trim().isEmpty() || value.codePoints().anyMatch(Character::isISOControl))
            throw new IOException("Invalid " + label);
        if (utf8(value).length > maxBytes) throw new IOException(label + " too long");
    }

    private static byte[] utf8(String value) throws IOException {
        try {
            ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value));
            byte[] result = new byte[bytes.remaining()];
            bytes.get(result);
            return result;
        } catch (CharacterCodingException error) {
            throw new IOException("Invalid UTF-16 input", error);
        }
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static MessageDigest md5() throws IOException {
        try { return MessageDigest.getInstance("MD5"); }
        catch (NoSuchAlgorithmException error) { throw new IOException("MD5 unavailable", error); }
    }

    private static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray(), text = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            text[2 * i] = digits[(bytes[i] & 255) >>> 4];
            text[2 * i + 1] = digits[bytes[i] & 15];
        }
        return new String(text);
    }

    // Android JSONTokener 接受单引号等非 JSON 输入；线上确认须严格解析，且限制嵌套避免栈耗尽。
    // 只保留顶层 code，不构建对象树；其他合法字段可跳过，code 缺失/重复/非字符串都失败。
    private static final class AckJson {
        private final String text;
        private int at;
        AckJson(String text) { this.text = text; }

        String code() throws IOException {
            space(); require('{'); space();
            String code = null;
            boolean seen = false;
            if (!take('}')) {
                do {
                    space(); String key = string(); space(); require(':'); space();
                    if (key.equals("code")) {
                        if (seen || peek() != '"') throw bad();
                        seen = true; code = string();
                    } else value(1);
                    space();
                    if (take('}')) break;
                    require(',');
                } while (true);
            }
            space();
            if (at != text.length() || !seen) throw bad();
            return code;
        }

        private void value(int depth) throws IOException {
            if (depth > 32) throw bad();
            space(); char c = peek();
            if (c == '"') { string(); return; }
            if (c == '{' || c == '[') {
                at++; space(); char end = c == '{' ? '}' : ']';
                if (take(end)) return;
                do {
                    if (c == '{') { space(); string(); space(); require(':'); }
                    value(depth + 1); space();
                    if (take(end)) return;
                    require(',');
                } while (true);
            }
            for (String literal : new String[]{"true", "false", "null"}) {
                if (text.startsWith(literal, at)) { at += literal.length(); return; }
            }
            int start = at;
            take('-');
            if (!take('0')) { if (peek() < '1' || peek() > '9') throw bad(); digits(); }
            if (take('.')) { int before = at; digits(); if (at == before) throw bad(); }
            if (take('e') || take('E')) {
                if (!take('+')) take('-');
                int before = at; digits(); if (at == before) throw bad();
            }
            if (at == start) throw bad();
        }

        private String string() throws IOException {
            require('"'); StringBuilder result = new StringBuilder();
            while (at < text.length()) {
                char c = text.charAt(at++);
                if (c == '"') { utf8(result.toString()); return result.toString(); }
                if (c < 32) throw bad();
                if (c == '\\') {
                    if (at == text.length()) throw bad();
                    c = text.charAt(at++);
                    switch (c) {
                        case '"': case '\\': case '/': break;
                        case 'b': c = '\b'; break;
                        case 'f': c = '\f'; break;
                        case 'n': c = '\n'; break;
                        case 'r': c = '\r'; break;
                        case 't': c = '\t'; break;
                        case 'u':
                            int n = 0;
                            for (int i = 0; i < 4; i++) {
                                if (at == text.length()) throw bad();
                                char digit = text.charAt(at++);
                                int h = digit >= '0' && digit <= '9' ? digit - '0'
                                    : digit >= 'a' && digit <= 'f' ? digit - 'a' + 10
                                    : digit >= 'A' && digit <= 'F' ? digit - 'A' + 10 : -1;
                                if (h < 0) throw bad();
                                n = (n << 4) | h;
                            }
                            c = (char) n; break;
                        default: throw bad();
                    }
                }
                result.append(c);
            }
            throw bad();
        }

        private void digits() { while (peek() >= '0' && peek() <= '9') at++; }
        private char peek() { return at < text.length() ? text.charAt(at) : '\0'; }
        private boolean take(char c) { if (peek() != c || at == text.length()) return false; at++; return true; }
        private void require(char c) throws IOException { if (!take(c)) throw bad(); }
        private void space() { while (peek() == ' ' || peek() == '\t' || peek() == '\n' || peek() == '\r') at++; }
        private IOException bad() { return new IOException("Malformed wallpaper ACK JSON"); }
    }
}
