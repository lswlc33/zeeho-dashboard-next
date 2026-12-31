package io.github.lswlc33.zeehowebnext;

import io.github.lswlc33.zeehoshared.SharedBatteryReadingJvm;

/**
 * 共享电池规则的 Java 热路径：未知用 NaN，-1A 仍是有效放电值。
 * 直接传基础数值，不在历史采样与统计循环中反复分配 JSON。
 */
final class BatteryReading {
    static final long MAX_GAP_MS = SharedBatteryReadingJvm.MAX_GAP_MS;

    private BatteryReading() { }

    static double number(Object value) {
        return SharedBatteryReadingJvm.number(value);
    }

    static double voltage(Object value) {
        return SharedBatteryReadingJvm.voltage(value);
    }

    static double powerWatt(double voltage, double current, double declaredPower) {
        return SharedBatteryReadingJvm.powerWatt(voltage, current, declaredPower);
    }

    static double currentAmp(double voltage, double current, double declaredPower) {
        return SharedBatteryReadingJvm.currentAmp(voltage, current, declaredPower);
    }

    static boolean complete(int soc, double voltage, double current) {
        return SharedBatteryReadingJvm.complete(soc, voltage, current);
    }

    /** 只有两端真实、连续采样的区间才有时长；不能限幅制造缺测期间的积分。 */
    static long intervalMillis(long from, long to) {
        return SharedBatteryReadingJvm.intervalMillis(from, to);
    }

    static int chargeState(Object homeCode, Object batteryCode, String batteryText) {
        return SharedBatteryReadingJvm.chargeState(homeCode, batteryCode, batteryText);
    }
}
