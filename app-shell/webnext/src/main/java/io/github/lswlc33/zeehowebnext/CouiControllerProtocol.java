package io.github.lswlc33.zeehowebnext;

import java.util.Locale;
import java.util.UUID;

/** Fixed controller presets only; no arbitrary HEX, key protocol, or invented nitro toggle. */
final class CouiControllerProtocol {
    static final UUID SERVICE = UUID.fromString("0000b354-d6d8-c7ec-bdf0-eab1bfc6bcbc");
    static final UUID WRITE = UUID.fromString("0000b356-d6d8-c7ec-bdf0-eab1bfc6bcbc");
    static final int VOLTAGE_COUNT = 3, CURRENT_COUNT = 9;
    private static final byte[] BASE = {0x6a, (byte) 0xa5, 0x00, 0x70, 0x57, 0x45, 0x77, 0x76, 0x65, 0x6e};
    private static final int[] CURRENT = {1, 2, 3, 4, 5, 6, 7, 8, 15};

    private CouiControllerProtocol() { }

    /** 0..2 = 48/60/72 V; 0..8 = 50..120 A / factory current. Fresh 13-byte value. */
    static byte[] command(int voltageIndex, int currentIndex) {
        if (voltageIndex < 0 || voltageIndex >= VOLTAGE_COUNT
                || currentIndex < 0 || currentIndex >= CURRENT_COUNT) return null;
        byte[] result = new byte[13];
        System.arraycopy(BASE, 0, result, 0, BASE.length);
        result[10] = (byte) (voltageIndex + 1);
        result[11] = (byte) CURRENT[currentIndex];
        result[12] = 0x39;
        return result;
    }

    static String address(String value) {
        if (value == null) return "";
        String normalized = value.trim().replace('-', ':');
        return normalized.matches("[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}")
            ? normalized.toUpperCase(Locale.ROOT) : "";
    }

    enum DeviceKind { UNSUPPORTED, K1, CFMOTO, K2 }

    /** Name eligibility only; never proof of ownership, firmware, or a successful vehicle action. */
    static DeviceKind nameKind(String value) {
        if (value == null) return DeviceKind.UNSUPPORTED;
        StringBuilder compact = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (!Character.isWhitespace(ch) && !Character.isSpaceChar(ch)) compact.append(ch);
        }
        String name = compact.toString().toUpperCase(Locale.ROOT);
        if (modelName(name, "K2") || name.startsWith("ZEEHOK2")) return DeviceKind.K2;
        if (modelName(name, "K1") || modelName(name, "ZEEHOK1")) return DeviceKind.K1;
        return name.startsWith("CFMOTO") ? DeviceKind.CFMOTO : DeviceKind.UNSUPPORTED;
    }

    private static boolean modelName(String name, String model) {
        return name.equals(model) || name.startsWith(model + "-") || name.startsWith(model + "_");
    }

    /** Both sources are checked: explicit K2 always vetoes an otherwise allowed name. */
    static DeviceKind deviceKind(String broadcastName, String cachedName) {
        DeviceKind broadcast = nameKind(broadcastName), cached = nameKind(cachedName);
        if (broadcast == DeviceKind.K2 || cached == DeviceKind.K2) return DeviceKind.K2;
        if (broadcast == DeviceKind.K1 || cached == DeviceKind.K1) return DeviceKind.K1;
        if (broadcast == DeviceKind.CFMOTO || cached == DeviceKind.CFMOTO) return DeviceKind.CFMOTO;
        return DeviceKind.UNSUPPORTED;
    }

    static boolean candidateName(String value) {
        DeviceKind kind = nameKind(value);
        return kind == DeviceKind.K1 || kind == DeviceKind.CFMOTO;
    }

    static UUID uuid(String value) {
        if (value == null || !value.matches("[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}")) return null;
        try { return UUID.fromString(value); }
        catch (IllegalArgumentException invalid) { return null; }
    }
}
