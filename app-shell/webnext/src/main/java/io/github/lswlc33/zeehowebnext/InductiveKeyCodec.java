package io.github.lswlc33.zeehowebnext;

import io.github.lswlc33.zeehoshared.SharedByteProtocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 已捕获的 BLE1 小控制帧。共享 byte[] 纯函数，Android 边界不冒认全部代际协议。 */
final class InductiveKeyCodec {
    static final int AUTH = 90, CHALLENGE = 91, RESPONSE = 92, AUTH_RESULT = 93;
    static final int BIND = 119, BROADCAST = 120, PERIOD = 124, PAIR_QUERY = 127;
    // openVirtual：孪生仪表开关，静态为 TboxControlCode.openVirtual=114（byte），载荷 HandlerStatus。
    // 本批 75 帧实捕与 131 条导出里都没有它，wire 级别仍未实捕，故 payload 只能按静态 schema 构造。
    static final int VIRTUAL = 114;
    static final int PERIOD_RESULT = 0xfd;

    // 以下 15 个来自 TboxControlCode 的静态常量（见 dashboard/docs/蓝牙协议总表.md §5）。
    // 原有 3 个（AUTH/BIND/...）已经有实测帧，这批一个都还没在空口抓到：
    // 常量只是让调试台能按名字引用同一个数字，不代表这些命令的载荷/应答已验证。
    static final int OPERATE_4G = 10, OPERATE_4G_COMPLEX = 12, SEND_SOUND_FILE = 19;
    // 24/25 是车→App 的 RSSI 上报，不是请求：写进常量只是为了给收到的帧起名。
    static final int RSSI_RESULT = 24, MMI_RSSI_RESULT = 25;
    static final int THEME = 101, LOCK = 103, PREFERENCE = 104, DISPLAY_UNITS = 105;
    static final int FIND_CAR = 106, LIGHT = 107, KEEP_AUTH = 108, CHARGE_OPT = 113;
    static final int CHANGE_MODE = 118;
    // 126 NFC_WRITE 同为车→App 上报，没有对应 message（§6.2 缺 ②）。
    static final int NFC_WRITE = 126;

    // 车→App 方向的行码。90/92 的应答走 91/93（独立 opcode），其余控制族满足 ctrl|0x80。
    // DASH_RESULT 与 Manager/Telemetry 里的同名私有常量是同一个 0xF3，这里只做调试台共用的一份。
    static final int DASH_RESULT = 0xf3;
    // 0xF2：官方收包侧按 Meter.DefaultResult{result:bool} 解析（DecoderData.HandlerStatus=-14），
    // 是 114 openVirtual 的回执；官方 APK 日志文本仍沿用 HandlerStatus 这个叫法。
    static final int DEFAULT_RESULT = 0xf2;
    // 118 changeMode 的 RIDE_MODE 类目码。2026-11-13 实机确认它是 0.6 Hz **周期流**而不是一次性应答
    // （13 条 / 20.3 s / 周期 1.666 s，与 FD 同频不同相），所以单独给它一个常量：
    // 既能让调试台给入站帧起名字，也不必让 118 继续用 expectAck 建模。
    static final int RIDE_MODE = 0xf6;
    static final int BIND_ACK = 0xf7, BROADCAST_ACK = 0xf8, PERIOD_ACK = 0xfc, PAIR_QUERY_ACK = 0xff;
    // 校验和按官方 TBoxCrcFrame 计算：control + 长度低字节 + 长度高字节 + payload 逐字节累加（无 seq）。
    // 实捕帧长度均小于 256；仍只支持这批小控制帧，MAX_PAYLOAD 保持 240。
    static final int MAX_PAYLOAD = SharedByteProtocol.MAX_PAYLOAD;
    private InductiveKeyCodec() { }

    static final class Frame {
        final int command;
        final byte[] payload;
        final int checksum;
        Frame(int command, byte[] payload, int checksum) {
            this.command = command;
            this.payload = payload.clone();
            this.checksum = checksum;
        }
    }

    static int checksum(int command, byte[] payload) {
        return SharedByteProtocol.checksumBytes(command, payload);
    }

    static byte[] frame(int command, byte[] payload) {
        return SharedByteProtocol.encodeFrame(command, payload);
    }

    /** 通知不是包边界：支持分片、粘包、垃圾前缀与损坏后重同步，缓存严格有界。 */
    static final class Stream {
        private byte[] pending = new byte[0];
        long rejected, skipped;
        List<Frame> feed(byte[] bytes) {
            List<Frame> result = new ArrayList<>();
            if (bytes == null || bytes.length == 0) return result;
            if (bytes.length > 2048 || pending.length + bytes.length > 2048) {
                pending = new byte[0]; rejected++; return result;
            }
            byte[] joined = Arrays.copyOf(pending, pending.length + bytes.length);
            System.arraycopy(bytes, 0, joined, pending.length, bytes.length);
            int at = 0;
            while (joined.length - at >= 2) {
                if ((joined[at] & 255) != 0xab || (joined[at + 1] & 255) != 0xcd) { at++; skipped++; continue; }
                if (joined.length - at < 5) break;
                int length = (joined[at + 3] & 255) | ((joined[at + 4] & 255) << 8);
                if (length > MAX_PAYLOAD) { at++; rejected++; continue; }
                int total = length + 7;
                if (joined.length - at < total) break;
                int command = joined[at + 2] & 255;
                byte[] payload = Arrays.copyOfRange(joined, at + 5, at + 5 + length);
                int check = joined[at + total - 2] & 255;
                if ((joined[at + total - 1] & 255) != 0xcf || checksum(command, payload) != check) {
                    at++; rejected++; continue;
                }
                result.add(new Frame(command, payload, check));
                at += total;
            }
            pending = Arrays.copyOfRange(joined, at, joined.length);
            return result;
        }
        void clear() { Arrays.fill(pending, (byte) 0); pending = new byte[0]; }
        int buffered() { return pending.length; }
    }

    static byte[] hex(String value, int maxBytes) {
        return SharedByteProtocol.hex(value, maxBytes);
    }

    static String hex(byte[] value) {
        return SharedByteProtocol.hex(value);
    }

    static byte[] bytesField(int field, byte[] value) {
        return SharedByteProtocol.bytesField(field, value);
    }

    static byte[] intField(int field, int value) {
        return SharedByteProtocol.intField(field, value);
    }

    static byte[] join(byte[] a, byte[] b) {
        return SharedByteProtocol.join(a, b);
    }

    static final class Value {
        final int wire;
        final Object value;
        Value(int wire, Object value) { this.wire = wire; this.value = value; }
    }

    /** 不依赖旧 proto 生成类；保留 wire type，未知字段只在上层输出长度摘要。 */
    static Map<Integer, Value> protobuf(byte[] payload) {
        if (payload == null || payload.length > MAX_PAYLOAD) throw invalid("protobuf_size");
        Map<Integer, Value> result = new LinkedHashMap<>();
        int[] at = {0};
        while (at[0] < payload.length) {
            long tag = readVarint(payload, at);
            int field = (int) (tag >>> 3), wire = (int) (tag & 7);
            if (tag < 0 || tag > Integer.MAX_VALUE || field < 1 || result.size() >= 64) throw invalid("protobuf_tag");
            Object value;
            if (wire == 0) value = readVarint(payload, at);
            else if (wire == 1 || wire == 5) {
                int length = wire == 1 ? 8 : 4;
                need(payload, at[0], length);
                ByteBuffer buffer = ByteBuffer.wrap(payload, at[0], length).order(ByteOrder.LITTLE_ENDIAN);
                // 不先猜是 int 还是 float：保留 bit pattern，在有 schema 的字段处再解释。
                value = wire == 1 ? buffer.getLong() : (long) buffer.getInt() & 0xffffffffL;
                at[0] += length;
            } else if (wire == 2) {
                long length = readVarint(payload, at);
                if (length < 0 || length > MAX_PAYLOAD) throw invalid("protobuf_size");
                need(payload, at[0], (int) length);
                value = Arrays.copyOfRange(payload, at[0], at[0] + (int) length);
                at[0] += (int) length;
            } else throw invalid("protobuf_wire");
            // 控制响应中重复 singular 字段是歧义，不凭最后一个值授权后续写入。
            if (result.put(field, new Value(wire, value)) != null) throw invalid("protobuf_duplicate");
        }
        return result;
    }

    private static long readVarint(byte[] bytes, int[] at) {
        long value = 0;
        for (int n = 0; n < 10; n++) {
            need(bytes, at[0], 1); int b = bytes[at[0]++] & 255;
            if (n == 9 && (b & 254) != 0) throw invalid("protobuf_varint");
            value |= (long) (b & 127) << (n * 7);
            if ((b & 128) == 0) return value;
        }
        throw invalid("protobuf_varint");
    }

    private static void need(byte[] bytes, int at, int count) {
        if (count < 0 || at < 0 || at > bytes.length - count) throw invalid("protobuf_truncated");
    }

    static long number(Map<Integer, Value> values, int field, long missing) {
        Value v = values.get(field);
        return v != null && v.wire == 0 && v.value instanceof Long ? (Long) v.value : missing;
    }

    static byte[] bytes(Map<Integer, Value> values, int field) {
        Value v = values.get(field);
        return v != null && v.wire == 2 ? ((byte[]) v.value).clone() : null;
    }

    static double float32(Map<Integer, Value> values, int field) {
        Value v = values.get(field);
        return v != null && v.wire == 5 ? Float.intBitsToFloat(((Long) v.value).intValue()) : Double.NaN;
    }

    static String utf8(byte[] bytes) {
        return SharedByteProtocol.utf8(bytes);
    }

    /** 保留旧 Java 异常契约；AES、UTF-8 校验与 protobuf 应答只由共享库计算。 */
    static byte[] challenge(String cipherHex, String keyText) throws GeneralSecurityException {
        return SharedByteProtocol.challenge(cipherHex, keyText);
    }

    private static IllegalArgumentException invalid(String reason) { return new IllegalArgumentException(reason); }
}
