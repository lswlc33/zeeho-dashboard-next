package io.github.lswlc33.zeehowebnext;

import io.github.lswlc33.zeehowebnext.CouiWallpaperManualRoute.WifiRouteCompatibility;
import android.content.Context;
import android.net.*;
import android.net.wifi.*;
import android.os.Build;
import java.io.IOException;
import java.math.BigInteger;
import java.net.*;
import java.util.Random;

/** 执行生产 helper 与生产手动路由，桩只模拟 Android 网络快照。 */
public final class WifiRouteCompatibilityContract {
    private static int checks;
    private static final InetAddress TARGET = ip("192.168.0.1");
    private static final InetAddress ANY = ip("0.0.0.0");
    private static final String SSID = "vehicle-wifi";
    private static InetAddress ip(String value) {
        try { return InetAddress.getByName(value); }
        catch (Exception error) { throw new AssertionError(error); }
    }
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static boolean oracle(InetAddress left, InetAddress right, int prefix) {
        return new BigInteger(1, left.getAddress()).shiftRight(32 - prefix)
            .equals(new BigInteger(1, right.getAddress()).shiftRight(32 - prefix));
    }
    private static void prefixes() throws Exception {
        String[] samples = {"0.0.0.0", "255.255.255.255", "128.129.130.131", "192.168.0.2", "1.2.3.4"};
        for (String sample : samples) {
            InetAddress source = ip(sample);
            for (int prefix = 0; prefix <= 32; prefix++) {
                check(WifiRouteCompatibility.contains(source, prefix, source), "自身前缀 " + prefix);
                for (int bit = 0; bit < 32; bit++) {
                    byte[] changed = source.getAddress();
                    changed[bit / 8] ^= 1 << (7 - bit % 8);
                    InetAddress other = InetAddress.getByAddress(changed);
                    check(WifiRouteCompatibility.contains(source, prefix, other) == oracle(source, other, prefix),
                        "逐位跨前缀 " + sample + "/" + prefix + " bit=" + bit);
                }
            }
        }
        Random random = new Random(260033);
        for (int count = 0; count < 1000; count++) {
            byte[] a = new byte[4], b = new byte[4]; random.nextBytes(a); random.nextBytes(b);
            InetAddress source = InetAddress.getByAddress(a), other = InetAddress.getByAddress(b);
            for (int prefix = 0; prefix <= 32; prefix++)
                check(WifiRouteCompatibility.contains(source, prefix, other) == oracle(source, other, prefix), "随机跨前缀");
        }
        for (int prefix : new int[] {-100, -1, 33, 100})
            check(!WifiRouteCompatibility.contains(TARGET, prefix, TARGET), "非法前缀");
        check(!WifiRouteCompatibility.contains(null, 24, TARGET), "空来源");
        check(!WifiRouteCompatibility.contains(TARGET, 24, null), "空目标");
        check(!WifiRouteCompatibility.contains(ip("::1"), 0, TARGET), "IPv6 来源");
        check(!WifiRouteCompatibility.contains(TARGET, 0, ip("::1")), "IPv6 目标");
        for (int prefix = 0; prefix <= 32; prefix++) {
            check(WifiRouteCompatibility.localAddress(ip("192.168.0.2"), prefix, TARGET)
                == (prefix >= 16 && prefix <= 30), "本地范围 /" + prefix);
            check(!WifiRouteCompatibility.localAddress(TARGET, prefix, TARGET), "自身地址不可连接");
        }
    }
    private static void routes() {
        InetAddress destination = ip("192.168.0.0"), other = ip("192.168.0.254");
        String expected = "192.168.0.0/24 -> 0.0.0.0 wlan0";
        for (String suffix : new String[] {"", " mtu 0", " mtu 1500", " mtu 2147483647"})
            check(WifiRouteCompatibility.legacyUnicast(expected + suffix, destination, 24, ANY, "wlan0"), "AOSP unicast");
        for (String description : new String[] {null, "", "192.168.0.0/24 unreachable", "192.168.0.0/24 throw",
            "192.168.0.0/24 unreachable mtu 1500", "192.168.0.0/24 throw mtu 1500", expected + " unknown type 10",
            expected + " unknown type 10 mtu 1500", expected + " mtu ", expected + " mtu -1", expected + " mtu +1500",
            expected + " mtu 01500", expected + " mtu 2147483648", expected + " mtu 1500 throw", expected + " ",
            "OEM " + expected, expected.replace("0.0.0.0", "192.168.0.254")})
            check(!WifiRouteCompatibility.legacyUnicast(description, destination, 24, ANY, "wlan0"), "拒绝非 unicast 或未知格式");
        check(!WifiRouteCompatibility.legacyUnicast(expected, destination, 25, ANY, "wlan0"), "前缀需精确");
        check(!WifiRouteCompatibility.legacyUnicast(expected, destination, 24, ANY, "p2p0"), "接口需精确");
        check(!WifiRouteCompatibility.legacyUnicast(expected, destination, 24, null, "wlan0"), "未知网关拒绝");
        check(WifiRouteCompatibility.legacyUnicast("192.168.0.0/24 -> 0.0.0.0", destination, 24, ANY, null), "AOSP 空接口");
        for (int prefix = 0; prefix <= 32; prefix++) {
            check(WifiRouteCompatibility.safeRoute(TARGET, prefix, ANY, true) == (prefix >= 16), "直连路由范围");
            check(WifiRouteCompatibility.safeRoute(TARGET, prefix, TARGET, true), "确切车机网关");
            check(!WifiRouteCompatibility.safeRoute(TARGET, prefix, other, true), "其他网关拒绝");
            check(!WifiRouteCompatibility.safeRoute(TARGET, prefix, ANY, false), "非 unicast 拒绝");
        }
        check(!WifiRouteCompatibility.safeRoute(TARGET, 24, null, true), "空网关拒绝");
        check(!WifiRouteCompatibility.safeRoute(TARGET, 24, ip("::"), true), "跨地址族拒绝");
        check(!WifiRouteCompatibility.safeRoute(TARGET, -1, ANY, true), "非法路由前缀");
        check(!WifiRouteCompatibility.safeRoute(TARGET, 33, ANY, true), "超长路由前缀");
        check(!new WifiRouteCompatibility.RouteSelection().isSafe(), "没有匹配路由");
        for (int a : new int[] {0, 15, 16, 24, 30, 31, 32}) {
            for (int b : new int[] {0, 15, 16, 24, 30, 31, 32}) {
                for (boolean goodA : new boolean[] {false, true}) {
                    for (boolean goodB : new boolean[] {false, true}) {
                        WifiRouteCompatibility.RouteSelection forward = new WifiRouteCompatibility.RouteSelection();
                        WifiRouteCompatibility.RouteSelection backward = new WifiRouteCompatibility.RouteSelection();
                        forward.include(a, goodA); forward.include(b, goodB);
                        backward.include(b, goodB); backward.include(a, goodA);
                        boolean wanted = a > b ? goodA : b > a ? goodB : goodA && goodB;
                        check(forward.isSafe() == wanted && backward.isSafe() == wanted, "最长前缀/同前缀冲突/排列无关");
                    }
                }
            }
        }
    }
    private static RouteInfo route(String prefix, String gateway, int type) {
        return new RouteInfo(prefix, gateway, "wlan0", type);
    }
    private static LinkProperties link(String source, int prefix, RouteInfo... routes) {
        return new LinkProperties(source, prefix, routes);
    }
    private static Network wifi(LinkProperties link, String ssid) {
        return new Network(new NetworkCapabilities(true, false, true, new WifiInfo(ssid, "192.168.0.2")), link);
    }
    private static void socket(boolean allowed, String expectedSsid, Network... networks) throws Exception {
        Context context = new Context(new ConnectivityManager(networks), new WifiManager(new WifiInfo(SSID, "192.168.0.2")));
        int before = Network.createdSockets;
        try (Socket ignored = CouiWallpaperManualRoute.socket(context, expectedSsid)) {
            check(allowed, "不安全路由被接受 API=" + Build.VERSION.SDK_INT);
        } catch (IOException rejected) {
            check(!allowed, "安全路由被拒绝 API=" + Build.VERSION.SDK_INT + ": " + rejected);
        }
        check(Network.createdSockets == before + (allowed ? 1 : 0), "必须核验后才创建 Socket");
    }
    private static void manualRoutes() throws Exception {
        for (int sdk = 26; sdk <= 37; sdk++) {
            Build.VERSION.SDK_INT = sdk;
            RouteInfo direct = route("192.168.0.0/24", "0.0.0.0", 1);
            socket(true, SSID, wifi(link("192.168.0.2", 24, direct), SSID));
            for (int prefix = 16; prefix <= 30; prefix++)
                socket(true, SSID, wifi(link("192.168.0.2", prefix, direct), SSID));
            socket(true, SSID, wifi(link("192.168.0.2", 24, route("0.0.0.0/0", "192.168.0.1", 1)), SSID));
            socket(false, "wrong-ssid", wifi(link("192.168.0.2", 24, direct), SSID));
            socket(false, null, wifi(link("192.168.0.2", 24, direct), SSID));
            socket(false, SSID, wifi(link("192.168.0.1", 24, direct), SSID));
            socket(false, SSID, wifi(link("192.168.0.2", 31, direct), SSID));
            socket(false, SSID, wifi(link("192.168.0.2", 15, direct), SSID));
            socket(false, SSID, wifi(link("192.168.0.2", 24), SSID));
            socket(false, SSID, wifi(link("192.168.0.2", 24, route("0.0.0.0/0", "192.168.0.254", 1)), SSID));
            socket(false, SSID, wifi(link("192.168.0.2", 24, route("192.168.0.0/15", "0.0.0.0", 1)), SSID));
            for (int type : new int[] {7, 9, 10}) {
                socket(false, SSID, wifi(link("192.168.0.2", 24, route("192.168.0.0/24", "0.0.0.0", type)), SSID));
                socket(false, SSID, wifi(link("192.168.0.2", 24, direct, route("192.168.0.1/32", "0.0.0.0", type)), SSID));
                socket(false, SSID, wifi(link("192.168.0.2", 24, direct, route("192.168.0.0/24", "0.0.0.0", type)), SSID));
                socket(false, SSID, wifi(link("192.168.0.2", 24, route("192.168.0.0/24", "0.0.0.0", type), direct), SSID));
            }
            socket(true, SSID, wifi(link("192.168.0.2", 24, route("0.0.0.0/0", "192.168.0.254", 1), direct), SSID));
            socket(false, SSID, wifi(link("192.168.0.2", 24, direct, route("192.168.0.1/32", "192.168.0.254", 1)), SSID));
            Network verified = wifi(link("192.168.0.2", 24, direct), SSID);
            Network vpn = new Network(new NetworkCapabilities(false, true, false, null), link("10.0.0.2", 24));
            socket(false, SSID, verified, vpn);
            socket(false, SSID, vpn, verified);
            socket(false, SSID, verified, wifi(link("192.168.0.2", 24, direct), SSID));
            Network competitor = new Network(new NetworkCapabilities(false, false, true, null), link("192.168.0.3", 32));
            socket(true, SSID, verified, competitor); // /32 不含目标，不误判竞争。
            competitor = new Network(new NetworkCapabilities(false, false, true, null), link("192.168.0.1", 32));
            socket(false, SSID, verified, competitor);
            competitor = new Network(new NetworkCapabilities(false, false, true, null), link("10.0.0.2", 24, route("192.168.0.1/32", "0.0.0.0", 1)));
            socket(false, SSID, competitor, verified);
            RouteInfo oem = route("192.168.0.0/24", "0.0.0.0", 1); oem.description = "OEM-unrecognized";
            socket(sdk >= 33, SSID, wifi(link("192.168.0.2", 24, oem), SSID));
        }
        check(RouteInfo.modernTypeCalls > 0, "API33 以上实际读取类型");
    }
    public static void main(String[] args) throws Exception {
        prefixes(); routes(); manualRoutes();
        System.out.println("Wi-Fi 路由兼容回归通过：" + checks + " 项；前缀 /0–/32，API26–37 桩，生产 helper 与手动路由。");
    }
}
