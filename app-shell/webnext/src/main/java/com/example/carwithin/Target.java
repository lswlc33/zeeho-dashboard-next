package com.example.carwithin;

import java.util.Locale;

public record Target(String name, String mac) {
    public Target {
        name = name.trim(); mac = mac.trim().toLowerCase(Locale.ROOT);
        if (name.isEmpty() || !mac.matches("(?:[0-9a-f]{2}:){5}[0-9a-f]{2}"))
            throw new IllegalArgumentException("请输入完整设备名称和 MAC 地址");
    }
    /** The group prefix is not part of the instrument HUName. */
    public static Target pairedWifi(String ssid, String mac, Target saved) {
        String name = ssid.replaceFirst("^DIRECT-[A-Za-z0-9]{2}-?", "");
        if (DeviceCatalog.zeehoCandidate(name)) return new Target(name, mac);
        return saved != null && saved.mac.equalsIgnoreCase(mac) && DeviceCatalog.zeehoCandidate(saved.name) ? saved : null;
    }
    public boolean matches(String deviceName, String address) {
        return name.equals(deviceName) && mac.equalsIgnoreCase(address);
    }
    public boolean matchesOwner(String deviceName, String networkName, String address) {
        return mac.equalsIgnoreCase(address) && (name.equals(deviceName) || name.equals(networkName));
    }
}
