package io.github.lswlc33.zeehowebnext;

import org.json.JSONObject;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/** 周期字段按实捕解释；F3 只遵循定点静态声明并明确未实车校准，绝不由此发送请求。 */
final class InductiveKeyTelemetry {
    private static final int PERIOD_RESULT = 0xfd, DASH_RESULT = 0xf3;
    // 原值只校验 uint32 容器；当前缩放未标定，旧注释不能作为百分比范围或除数。
    private static final long MAX_UINT32 = 0xffffffffL;
    // BMS_Soc 原值 = 百分比 × 2（200→100%、190→95%）。100% 对应 200，故上界取 200；
    // 超出即判 out_of_range，不钳位成 100%（钳位会把坏数据伪装成满电）。
    private static final long MAX_SOC_RAW = 200;
    // F3 的安全上界不是车型额定值；静态单位声明仍需实车多点校准。
    private static final long MAX_DASH_SPEED_KPH = 300, MAX_DASH_POWER_W = 100000;
    // 用户确认 field2 以 1500 为零点；只减偏移，倍率与正负物理方向未证，不能输出 W 或回充判断。
    // MAX_DASH_POWER_W 沿用既有原值安全边界，名称不是对单位的确认。
    private static final long DASH_POWER_BASELINE_RAW = 1500;
    // 这些是输入合理性边界，不是车型额定值；不能把非法值夹到边界后当作真实读数。
    private static final long MAX_RANGE_RAW = 10000;
    private static final double MIN_VOLTAGE_V = 0, MAX_VOLTAGE_V = 200;
    private static final double MIN_TEMP_C = -50, MAX_TEMP_C = 150;

    private InductiveKeyTelemetry() { }

    static JSONObject decode(int command, byte[] payload) {
        JSONObject telemetry = new JSONObject(), fields = new JSONObject();
        put(fields, "command", command);
        put(fields, "payloadLength", payload == null ? 0 : payload.length);
        boolean dash = command == DASH_RESULT || command == (byte) DASH_RESULT;
        if (dash) {
            put(fields, "status", "static_schema_unverified");
            put(fields, "unitsVerified", false);
        } else if (command != PERIOD_RESULT) put(fields, "status", "unsupported_command");
        if (dash || command == PERIOD_RESULT) put(fields, "unsupported", unsupported(dash));
        JSONObject result = new JSONObject();
        put(result, "telemetry", telemetry);
        put(result, "fields", fields);
        if (payload == null || payload.length > InductiveKeyCodec.MAX_PAYLOAD) {
            put(fields, "error", "payload_size");
            return result;
        }
        Map<Integer, InductiveKeyCodec.Value> values;
        try {
            values = InductiveKeyCodec.protobuf(payload);
        } catch (IllegalArgumentException invalid) {
            // 不回传异常原文或坏包，避免未来 codec 的诊断附带认证物料/标识。
            put(fields, "error", "invalid_protobuf");
            return result;
        }
        for (Map.Entry<Integer, InductiveKeyCodec.Value> entry : values.entrySet()) {
            JSONObject meta = summary(entry.getValue());
            put(fields, "field" + entry.getKey(), meta);
            // 其他 command 可能是认证/登记响应，只有 wire 摘要，不能沿用遥测 schema。
            if (dash) dashMetric(entry.getKey(), values, telemetry, meta);
            else if (command == PERIOD_RESULT) metric(entry.getKey(), values, telemetry, meta);
        }
        // proto3 默认字段省略只在完整、无歧义的已知 DashResult 布局成立；不能把任何 F3 缺项都猜成 0。
        if (dash && completeDashLayout(values)) {
            for (int field : new int[]{1, 5, 6}) {
                if (values.containsKey(field)) continue;
                JSONObject meta = new JSONObject();
                put(meta, "present", false);
                put(meta, "reason", "proto3_default");
                // 保留默认值来源；灯光回零与 H 经济（modeRaw=0）必须覆盖上一帧状态。
                put(fields, "field" + field, meta);
                String key = field == 1 ? "speedKph" : field == 5 ? "modeRaw" : "lightRaw";
                put(telemetry, key, 0L);
            }
        }
        return result;
    }

    private static JSONObject unsupported(boolean dash) {
        JSONObject out = new JSONObject();
        // FD 的 socPercent 已由 BMS_Soc/2 得出；F3 的 soc(field4) 仍只有静态 schema，不能换算。
        if (dash) put(out, "socPercent", "unit_unverified");
        put(out, "currentA", "field_unverified");
        put(out, "powerW", dash ? "unit_unverified" : "field_unverified");
        put(out, "sohPercent", "field_unverified");
        put(out, "remainingKm", "unit_unverified");
        if (!dash) put(out, "speedKph", "field_unverified");
        return out;
    }

    private static JSONObject summary(InductiveKeyCodec.Value value) {
        JSONObject meta = new JSONObject();
        put(meta, "wire", value.wire);
        if (value.value instanceof byte[]) {
            // 实捕各代字段号并不相同；所有 bytes 都可能是 MAC JSON/密钥，绝不 UTF-8 解码。
            byte[] bytes = (byte[]) value.value;
            put(meta, "length", bytes.length);
            String digest = digest(bytes);
            put(meta, "digest", digest);
            put(meta, "summary", "wire" + value.wire + "/bytes:" + bytes.length + "/" + digest);
        } else if (value.value instanceof Long) {
            put(meta, "numeric", value.value);
        }
        return meta;
    }

    private static void metric(int field, Map<Integer, InductiveKeyCodec.Value> values,
            JSONObject telemetry, JSONObject meta) {
        switch (field) {
            case 1:
                unsigned(values, field, telemetry, meta, "headLockState", 2);
                break;
            case 2:
                // BMS_Soc 原值 = 百分比 × 2（用户 2026-11-05 确认：200→100%、190→95%）。
                // 仍保留 socRaw 原值：小数步进未排除——若固件以 0.5% 为步进，奇数原值应表示 .5。
                // 因此奇数照样给 raw/2 的半格数值，但标 half_step_unverified 让界面区分“整格已证/半格待证”。
                unsigned(values, field, telemetry, meta, "socRaw", MAX_SOC_RAW);
                if (telemetry.has("socRaw")) {
                    long raw = InductiveKeyCodec.number(values, field, -1);
                    if (raw < 0 || raw > MAX_SOC_RAW) put(meta, "reason", "out_of_range");
                    else {
                        put(telemetry, "socPercent", raw / 2.0);
                        if ((raw & 1) == 1) put(meta, "reason", "half_step_unverified");
                    }
                }
                break;
            case 4:
                // 已证实是 range，但没有可信 km/scale 对照；保留原数，不能发布 remainingKm。
                if (expected(values, field, 0, meta)) {
                    long raw = InductiveKeyCodec.number(values, field, -1);
                    put(meta, "reason", raw < 0 || raw > MAX_RANGE_RAW ? "out_of_range" : "unit_unverified");
                }
                break;
            case 5:
                floating(values, field, telemetry, meta, "voltageV", MIN_VOLTAGE_V, MAX_VOLTAGE_V);
                break;
            case 6:
                floating(values, field, telemetry, meta, "tempC", MIN_TEMP_C, MAX_TEMP_C);
                break;
            case 9:
                // FD field9 是两条胎压/胎温记录组成的伪 JSON，按前轮、后轮解析后逐项验值。
                tirePressure(values, telemetry, meta);
                break;
            default:
                // 包括旧 schema 的 SOE/SOH/Fire_Voltage；保留 wire/原数字，不猜测单位或用途。
                put(meta, "reason", "field_unverified");
                break;
        }
    }

    // DecoderData.DASH_INFO -> Meter.DashResult：六字段均 uint32；已证默认省略语义，不代表单位/精度已标定。
    private static void dashMetric(int field, Map<Integer, InductiveKeyCodec.Value> values,
            JSONObject telemetry, JSONObject meta) {
        String key;
        long max = MAX_UINT32;
        switch (field) {
            case 1: key = "speedKph"; max = MAX_DASH_SPEED_KPH; break;
            case 2: key = "powerRaw"; max = MAX_DASH_POWER_W; break;
            case 3: key = "odometerRaw"; break;
            case 4: key = "socRaw"; break;
            case 5: key = "modeRaw"; break;
            case 6: key = "lightRaw"; break;
            default: put(meta, "reason", "field_unverified"); return;
        }
        if (field == 1) put(meta, "present", true);
        unsigned(values, field, telemetry, meta, key, max);
        if (telemetry.has(key)) {
            put(meta, "reason", field == 1 ? "static_schema_unverified" : "unit_unverified");
            // raw 合法才派生带符号偏移；负值不能钳成 0，更不能解释为已验证的 W/回充。
            if (field == 2) put(telemetry, "powerDeltaRaw",
                InductiveKeyCodec.number(values, field, -1) - DASH_POWER_BASELINE_RAW);
        }
    }

    private static boolean completeDashLayout(Map<Integer, InductiveKeyCodec.Value> values) {
        // 字段 2/3/4 是已证完整 shape 的识别锚点；field 5 (modeRaw) 在 H 经济档为 0，proto3 会省略。
        for (int field = 2; field <= 4; field++) if (!values.containsKey(field)) return false;
        for (Map.Entry<Integer, InductiveKeyCodec.Value> entry : values.entrySet()) {
            int field = entry.getKey();
            // 未知扩展即退出默认规则，不为其他完整未知 F3 布局猜静止；已有单字段解码保持原约定。
            if (field < 1 || field > 6) return false;
            InductiveKeyCodec.Value value = entry.getValue();
            if (value.wire != 0 || !(value.value instanceof Long)) return false;
            long raw = (Long) value.value;
            long max = field == 1 ? MAX_DASH_SPEED_KPH : field == 2 ? MAX_DASH_POWER_W : MAX_UINT32;
            if (raw < 0 || raw > max) return false;
        }
        // 到这里已由 codec 校验整包（包括重复字段/截断），原值与每字段边界均合法；不要求 powerDelta 非负。
        return true;
    }

    private static boolean expected(Map<Integer, InductiveKeyCodec.Value> values,
            int field, int wire, JSONObject meta) {
        InductiveKeyCodec.Value value = values.get(field);
        if (value.wire == wire && value.value instanceof Long) return true;
        put(meta, "reason", "wrong_wire");
        return false;
    }

    private static boolean expectedBytes(Map<Integer, InductiveKeyCodec.Value> values,
            int field, JSONObject meta) {
        InductiveKeyCodec.Value value = values.get(field);
        if (value.wire == 2 && value.value instanceof byte[]) return true;
        put(meta, "reason", "wrong_wire");
        return false;
    }

    private static void unsigned(Map<Integer, InductiveKeyCodec.Value> values, int field,
            JSONObject telemetry, JSONObject meta, String key, long max) {
        if (!expected(values, field, 0, meta)) return;
        long raw = InductiveKeyCodec.number(values, field, -1);
        // uint64 大于 Long.MAX_VALUE 会表示成负 long，必须拒绝而非换符号/截断/钳制。
        if (raw < 0 || raw > max) {
            put(meta, "reason", "out_of_range");
            return;
        }
        put(telemetry, key, raw);
    }

    private static void floating(Map<Integer, InductiveKeyCodec.Value> values, int field,
            JSONObject telemetry, JSONObject meta, String key, double min, double max) {
        if (!expected(values, field, 5, meta)) return;
        double raw = InductiveKeyCodec.float32(values, field);
        // numeric 保留的是 finite 整数 bit pattern；拒绝 NaN/Inf 也不会丢掉原始 wire 元数据。
        if (!Double.isFinite(raw)) put(meta, "reason", "non_finite");
        else if (raw < min || raw > max) put(meta, "reason", "out_of_range");
        else put(telemetry, key, raw);
    }

    /**
     * FD field9 的受限伪 JSON：每个槽位都是「不透明传感器标识、胎压、胎温」。
     * 原始字段不是合法 JSON（温度没有键），但必须完整匹配两条记录：不能扫描所有数字，
     * 否则标识或高温会被误当成第二个胎压，也不能把缺失的后轮压缩到前轮位置。
     * 用户已确认两条记录按出现顺序为前轮、后轮；胎压单位仍保留未校准状态。
     *
     * 解析器手写，不使用 java.util.regex：这条含花括号的长模式在部分 Android libcore 上会在
     * static 初始化时抛 PatternSyntaxException（桌面 JDK 反而接受），进而变成
     * ExceptionInInitializerError；它不是 RuntimeException，会穿透 BLE 通知回调直接杀进程。
     * 语法与原来那条模式等价：整体匹配、空白只认 ASCII 的 \s、数字只认 ASCII 数字。
     */
    private static final class TireCursor {
        private final String text;
        private int at;

        TireCursor(String text) { this.text = text; }

        /** java 默认 \s = [ \t\n\x0B\f\r]；不用 Character.isWhitespace，避免放宽输入。 */
        private boolean space() {
            if (at >= text.length()) return false;
            char c = text.charAt(at);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r') { at++; return true; }
            return false;
        }

        private static boolean digit(char c) { return c >= '0' && c <= '9'; }

        private static boolean identifier(char c) {
            return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || digit(c)
                    || c == ':' || c == '.' || c == '_' || c == '-';
        }

        private void whitespace() { while (space()) { } }

        boolean atEnd() { whitespace(); return at == text.length(); }

        boolean symbol(char expected) {
            whitespace();
            if (at < text.length() && text.charAt(at) == expected) { at++; return true; }
            return false;
        }

        String identifier() {
            whitespace();
            if (at >= text.length() || text.charAt(at) != '"') return null;
            at++;
            int start = at;
            while (at < text.length() && identifier(text.charAt(at))) at++;
            if (at == start || at >= text.length() || text.charAt(at) != '"') return null;
            String value = text.substring(start, at);
            at++;
            return value;
        }

        /** [+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?；不匹配返回 null 且不消耗输入。 */
        String number() {
            whitespace();
            int start = at;
            if (at < text.length() && (text.charAt(at) == '+' || text.charAt(at) == '-')) at++;
            int integer = 0, fraction = 0;
            while (at < text.length() && digit(text.charAt(at))) { at++; integer++; }
            if (at < text.length() && text.charAt(at) == '.') {
                at++;
                while (at < text.length() && digit(text.charAt(at))) { at++; fraction++; }
            }
            if (integer == 0 && fraction == 0) { at = start; return null; }
            if (at < text.length() && (text.charAt(at) == 'e' || text.charAt(at) == 'E')) {
                int mark = at;
                at++;
                if (at < text.length() && (text.charAt(at) == '+' || text.charAt(at) == '-')) at++;
                int exponent = 0;
                while (at < text.length() && digit(text.charAt(at))) { at++; exponent++; }
                // 指数必须至少一位；否则退回，让后续分隔符判断把整条记录判为非形状。
                if (exponent == 0) at = mark;
            }
            return text.substring(start, at);
        }
    }

    /** 完整匹配「{ "id1": kpa1, temp1, "id2": kpa2, temp2 }」，返回 id1,kpa1,temp1,id2,kpa2,temp2。 */
    private static String[] tireRecord(String text) {
        TireCursor cursor = new TireCursor(text);
        String[] record = new String[6];
        if (!cursor.symbol('{')) return null;
        if ((record[0] = cursor.identifier()) == null) return null;
        if (!cursor.symbol(':')) return null;
        if ((record[1] = cursor.number()) == null) return null;
        if (!cursor.symbol(',')) return null;
        if ((record[2] = cursor.number()) == null) return null;
        if (!cursor.symbol(',')) return null;
        if ((record[3] = cursor.identifier()) == null) return null;
        if (!cursor.symbol(':')) return null;
        if ((record[4] = cursor.number()) == null) return null;
        if (!cursor.symbol(',')) return null;
        if ((record[5] = cursor.number()) == null) return null;
        if (!cursor.symbol('}')) return null;
        return cursor.atEnd() ? record : null;
    }

    private static void tirePressure(Map<Integer, InductiveKeyCodec.Value> values,
            JSONObject telemetry, JSONObject meta) {
        if (!expectedBytes(values, 9, meta)) return;
        byte[] raw = InductiveKeyCodec.bytes(values, 9);
        if (raw == null || raw.length == 0 || raw.length > 512) { put(meta, "reason", "unverified_shape"); return; }
        String text = new String(raw, java.nio.charset.StandardCharsets.US_ASCII);
        String[] record = tireRecord(text);
        if (record == null || record[0].equalsIgnoreCase(record[3])) {
            put(meta, "reason", "unverified_shape"); return;
        }
        double[] readings = new double[4];
        int[] groups = {1, 2, 4, 5};
        for (int i = 0; i < readings.length; i++) {
            try { readings[i] = Double.parseDouble(record[groups[i]]); }
            catch (NumberFormatException invalid) { put(meta, "reason", "unverified_shape"); return; }
            if (!Double.isFinite(readings[i])) { put(meta, "reason", "unverified_shape"); return; }
        }
        boolean outOfRange = false;
        if (readings[0] >= 100 && readings[0] <= 400) put(telemetry, "tireKpaA", readings[0]);
        else outOfRange = true;
        if (readings[1] >= -50 && readings[1] <= 150) put(telemetry, "tireTempCA", readings[1]);
        else outOfRange = true;
        if (readings[2] >= 100 && readings[2] <= 400) put(telemetry, "tireKpaB", readings[2]);
        else outOfRange = true;
        if (readings[3] >= -50 && readings[3] <= 150) put(telemetry, "tireTempCB", readings[3]);
        else outOfRange = true;
        put(meta, "reason", outOfRange ? "out_of_range" : "kpa_unit_unverified");
    }

    private static String digest(byte[] bytes) {
        try {
            return "sha256:" + InductiveKeyCodec.hex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            // 平台缺少摘要算法时也不能退回 hex 原文。
            return "unavailable";
        }
    }

    private static void put(JSONObject json, String key, Object value) {
        try {
            json.put(key, value);
        } catch (Exception impossible) {
            // 键固定、数值有限、无用户文本；Android 的 checked JSON 异常不带原值向外传播。
            throw new IllegalStateException("telemetry_json");
        }
    }
}
