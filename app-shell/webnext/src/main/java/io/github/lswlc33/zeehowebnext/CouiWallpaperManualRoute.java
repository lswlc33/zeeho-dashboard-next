package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.Socket;

/** 固定车机地址、精确 SSID 和本地子网均匹配后才创建绑定 Wi-Fi 的 Socket。 */
final class CouiWallpaperManualRoute {
    private CouiWallpaperManualRoute() { }
    static Socket socket(Context context, String expectedSsid) throws IOException {
        if (expectedSsid == null || expectedSsid.isEmpty()) throw new IOException("ssid missing");
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (cm == null || wm == null) throw new IOException("network unavailable");
        InetAddress target = InetAddress.getByName("192.168.0.1");
        Network selected = null;
        WifiInfo current = wm.getConnectionInfo();
        for (Network network : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            LinkProperties link = cm.getLinkProperties(network);
            if (caps == null || link == null) continue;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) throw new IOException("vpn");
            boolean wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
            String name = Build.VERSION.SDK_INT >= 29 && caps.getTransportInfo() instanceof WifiInfo
                ? ssid((WifiInfo)caps.getTransportInfo()) : "";
            if (wifi && name.isEmpty() && expectedSsid.equals(ssid(current)) && current != null) {
                int ip = current.getIpAddress();
                for (LinkAddress address : link.getLinkAddresses()) {
                    byte[] b = address.getAddress().getAddress();
                    if (b.length == 4 && ip != 0 && ip == ((b[0]&255) | (b[1]&255)<<8 | (b[2]&255)<<16 | (b[3]&255)<<24)) name = ssid(current);
                }
            }
            boolean local = false;
            for (LinkAddress address : link.getLinkAddresses()) if (WifiRouteCompatibility.localAddress(
                address.getAddress(), address.getPrefixLength(), target)) local = true;
            WifiRouteCompatibility.RouteSelection routes = new WifiRouteCompatibility.RouteSelection();
            for (RouteInfo route : link.getRoutes()) {
                if (!route.matches(target)) continue;
                int prefix = route.getDestination().getPrefixLength();
                boolean unicast = Build.VERSION.SDK_INT >= 33
                    ? route.getType() == RouteInfo.RTN_UNICAST
                    : WifiRouteCompatibility.legacyUnicast(route.toString(), route.getDestination().getAddress(),
                        prefix, route.getGateway(), route.getInterface());
                routes.include(prefix, WifiRouteCompatibility.safeRoute(target, prefix, route.getGateway(), unicast));
            }
            boolean matches = wifi && expectedSsid.equals(name) && local && routes.isSafe();
            if (matches) {
                if (selected != null) throw new IOException("ambiguous wifi");
                selected = network;
            } else {
                for (LinkAddress address : link.getLinkAddresses()) if (WifiRouteCompatibility.contains(address.getAddress(), address.getPrefixLength(), target))
                    throw new IOException("competing network");
                for (RouteInfo route : link.getRoutes()) if (route.matches(target) && route.getDestination().getPrefixLength() >= 16)
                    throw new IOException("competing route");
            }
        }
        if (selected == null) throw new IOException("ssid or local route unverified");
        // SocketFactory 固定在上面核验的 Network，绝不使用默认移动网络/代理出口。
        return selected.getSocketFactory().createSocket();
    }
    private static String ssid(WifiInfo info) {
        String value = info == null ? "" : info.getSSID();
        if (value == null || "<unknown ssid>".equalsIgnoreCase(value)) return "";
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) value = value.substring(1, value.length() - 1);
        return value;
    }

    /** 三个车机 Wi-Fi 路径共用的纯 Java 判定；不依赖高版本 Android API。 */
    static final class WifiRouteCompatibility {
        private WifiRouteCompatibility() { }

        /** 允许 /0、/31、/32 参与竞争网络检查；可连接的本地地址另限 /16 到 /30。 */
        static boolean contains(InetAddress address, int prefix, InetAddress target) {
            if (!(address instanceof Inet4Address) || !(target instanceof Inet4Address)
                || prefix < 0 || prefix > 32) return false;
            byte[] source = address.getAddress(), destination = target.getAddress();
            for (int i = 0; i < source.length; i++) {
                int bits = Math.max(0, Math.min(8, prefix - i * 8));
                int mask = bits == 0 ? 0 : (0xff << (8 - bits)) & 0xff;
                if ((source[i] & mask) != (destination[i] & mask)) return false;
            }
            return true;
        }

        static boolean localAddress(InetAddress address, int prefix, InetAddress target) {
            return prefix >= 16 && prefix <= 30 && contains(address, prefix, target)
                && !address.equals(target);
        }

        /**
         * API 26–32 没有公开 getType，不能把 getRoutes() 的每项直接视为 unicast。
         * 已核实 AOSP android-8/9/10 的 RouteInfo.toString() 以精确的
         * "目的/前缀 -> 网关 接口" 表示 unicast；android-11/12 另附 " mtu N"。
         * unreachable、throw、unknown type 均有独立标记。只接受与公开字段完全相符
         * 的已知格式，ROM 改写格式时拒绝；不反射隐藏 API，也不猜 Parcelable 布局。
         * 源码：frameworks/base/core/java/android/net/RouteInfo.java（8–11），
         * packages/modules/Connectivity/framework/src/android/net/RouteInfo.java（12）。
         */
        static boolean legacyUnicast(String description, InetAddress destination, int prefix,
            InetAddress gateway, String iface) {
            if (description == null || !(destination instanceof Inet4Address)
                || !(gateway instanceof Inet4Address) || prefix < 0 || prefix > 32) return false;
            String expected = destination.getHostAddress() + "/" + prefix + " -> "
                + gateway.getHostAddress() + (iface == null ? "" : " " + iface);
            if (description.equals(expected)) return true;
            String withMtu = expected + " mtu ";
            if (!description.startsWith(withMtu)) return false;
            String mtu = description.substring(withMtu.length());
            // AOSP 输出十进制 int；未知尾缀、溢出和非规范数字不能作为类型证明。
            try {
                int value = Integer.parseInt(mtu);
                return value >= 0 && Integer.toString(value).equals(mtu);
            } catch (NumberFormatException invalid) { return false; }
        }

        static boolean safeRoute(InetAddress target, int prefix, InetAddress gateway, boolean unicast) {
            return unicast && target instanceof Inet4Address && gateway instanceof Inet4Address
                && prefix >= 0 && prefix <= 32
                && (target.equals(gateway) || (gateway.isAnyLocalAddress() && prefix >= 16));
        }

        /** 最长前缀优先；同长度只要存在一条不安全路由即拒绝，与遍历顺序无关。 */
        static final class RouteSelection {
            private int longest = -1;
            private boolean safe;
            void include(int prefix, boolean routeSafe) {
                if (prefix > longest) { longest = prefix; safe = routeSafe; }
                else if (prefix == longest) safe &= routeSafe;
            }
            boolean isSafe() { return longest >= 0 && safe; }
        }
    }
}
