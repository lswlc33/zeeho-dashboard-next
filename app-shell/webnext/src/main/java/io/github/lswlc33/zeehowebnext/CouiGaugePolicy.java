package io.github.lswlc33.zeehowebnext;

import org.json.JSONObject;

/** 展示策略只接收已解码的真实样本；连接/回执/样本是三个不同事实。 */
final class CouiGaugePolicy {
    static final long FRESH_MS = 5_000L;
    private static final long TIRE_FRESH_MS = 15_000L;
    private CouiGaugePolicy() { }

    /**
     * BLE1 驾驶模式原码（单字节位域：原始值 = 模式基数 + 驻车状态；显示序号仅用于本地文案，绝不回写车辆）：
     * - 高 4 位 (raw >>> 4)：0=经济(0)、1=运动(16)、2=街道(32)、3=助力(48)
     * - 低 2 位 (raw & 0x03)：0=H 坡道驻车(+0)、2=P 驻车(+2)、3=正常行车(+3)；1 暂未在实车采到
     * - 特例：部分车型街道行车码为 15 (0x0F)
     */
    static int gearCode(Object raw) {
        if (!(raw instanceof Number)) return -1;
        double value = ((Number) raw).doubleValue();
        if (!Double.isFinite(value) || value != Math.rint(value) || value < 0 || value > 0xFF) return -1;
        int code = (int) value;
        if (code == 15) return 2;
        if ((code & 0x0C) != 0) return -1;
        int mode = code >>> 4;
        int state = code & 0x03;
        if (mode > 3) return -1;
        if (state == 0) return 5; // H 坡道驻车：0 / 16 / 32 / 48
        if (state == 2) return 4; // P 驻车：2 / 18 / 34 / 50
        if (state == 3) {         // 正常行车：3(经济) / 19(运动) / 35(街道) / 51(助力)
            switch (mode) {
                case 0: return 1;
                case 1: return 3;
                case 2: return 2;
                case 3: return 0;
                default: return -1;
            }
        }
        return -1;
    }

    /** 灯光位按转向、近光、远光排序；左右同时亮合并为双闪，未知位不作开启声明。 */
    static int[] lightIndicators(Object raw) {
        if (!(raw instanceof Number)) return new int[0];
        double number = ((Number) raw).doubleValue();
        if (!Double.isFinite(number) || number != Math.rint(number) || number < 1 || number > 15) return new int[0];
        int mask = (int) number, turn = mask & 3;
        int[] lights = new int[(turn != 0 ? 1 : 0) + ((mask & 8) != 0 ? 1 : 0) + ((mask & 4) != 0 ? 1 : 0)];
        int index = 0;
        if (turn != 0) lights[index++] = turn;
        if ((mask & 8) != 0) lights[index++] = 8;
        if ((mask & 4) != 0) lights[index] = 4;
        return lights;
    }

    /** GPS 仅替换达到阈值的有效车辆车速；无效或过期定位立即回退车辆读数。 */
    static Double gpsSpeed(boolean enabled, Double vehicleKph, Double gpsMps, long sampleElapsedMs, long nowElapsedMs) {
        if (!enabled || vehicleKph == null || !Double.isFinite(vehicleKph) || vehicleKph < 45 || vehicleKph > 300
            || gpsMps == null || !Double.isFinite(gpsMps) || gpsMps < 0 || gpsMps * 3.6 > 300
            || sampleElapsedMs <= 0 || nowElapsedMs < sampleElapsedMs || nowElapsedMs - sampleElapsedMs > FRESH_MS) return null;
        return gpsMps * 3.6;
    }

    static boolean linked(JSONObject value) {
        return value != null && value.optBoolean("connected") && value.optBoolean("authenticated")
            && value.optBoolean("authorizationFresh");
    }

    /** FD 和 F3 各按字段时间判旧，绝不让新电量帧复活旧车速。 */
    static Double metric(JSONObject value, String key, long now) {
        if (!linked(value)) return null;
        boolean dash = key.equals("speedKph") || key.equals("powerDeltaRaw")
            || key.equals("modeRaw") || key.equals("odometerRaw") || key.equals("lightRaw");
        if (!value.optBoolean(dash ? "dashRunning" : "telemetryRunning")) return null;
        JSONObject values = value.optJSONObject("telemetry"), times = value.optJSONObject("telemetryTimes");
        if (values == null || times == null) return null;
        Object sample = values.opt(key), timestamp = times.opt(key);
        if (!(sample instanceof Number) || !(timestamp instanceof Number)) return null;
        double number = ((Number) sample).doubleValue();
        long at = ((Number) timestamp).longValue();
        long freshness = key.startsWith("tire") ? TIRE_FRESH_MS : FRESH_MS;
        if (!Double.isFinite(number) || at <= 0 || now < at || now - at > freshness) return null;
        switch (key) {
            case "speedKph": return number >= 0 && number <= 300 ? number : null;
            case "socPercent": return number >= 0 && number <= 100 ? number : null;
            case "voltageV": return number >= 0 && number <= 200 ? number : null;
            case "tempC": return number >= -50 && number <= 150 ? number : null;
            // Field9 的两条记录已按出现顺序确认是前轮/后轮；单位仍是原始 kPa 值。
            case "tireKpaA": case "tireKpaB": return number >= 100 && number <= 400 ? number : null;
            case "tireTempCA": case "tireTempCB": return number >= -50 && number <= 150 ? number : null;
            // 保留偏移原数；显示层按用户设置公式换算，不在协议层宣称已校准单位。
            case "powerDeltaRaw": return number >= -1500 && number <= 98500 ? number : null;
            case "lightRaw": case "modeRaw": case "odometerRaw": return number >= 0 && number <= 0xffffffffL && number == Math.rint(number) ? number : null;
            default: return null;
        }
    }

    static String status(JSONObject value, long now) {
        if (value == null) return "idle";
        String state = value.optString("state");
        if (state.equals("stale_session")) return "stale_session";
        if (value.optBoolean("busy")) return state;
        if (!linked(value)) return state.equals("error") ? "error" : "disconnected";
        if (metric(value, "speedKph", now) != null) return "live";
        if (value.optBoolean("dashSeen")) return "expired";
        if (value.optBoolean("dashConfirmed")) return "awaiting_sample";
        if (value.optBoolean("dashRunning")) return "unconfirmed";
        return "connected";
    }
}
