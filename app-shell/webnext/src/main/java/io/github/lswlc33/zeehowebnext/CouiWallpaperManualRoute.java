package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.IpPrefix;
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
            for (LinkAddress address : link.getLinkAddresses()) if (address.getAddress() instanceof Inet4Address
                && address.getPrefixLength() >= 16 && address.getPrefixLength() <= 30
                && new IpPrefix(address.getAddress(), address.getPrefixLength()).contains(target)
                && !address.getAddress().equals(target)) local = true;
            int longest = -1; boolean safe = false;
            for (RouteInfo route : link.getRoutes()) {
                if (!route.matches(target)) continue;
                int prefix = route.getDestination().getPrefixLength();
                boolean direct = route.getType() == RouteInfo.RTN_UNICAST
                    && (target.equals(route.getGateway()) || !route.hasGateway() && prefix >= 16);
                if (prefix > longest) { longest = prefix; safe = direct; }
                else if (prefix == longest) safe &= direct;
            }
            boolean matches = wifi && expectedSsid.equals(name) && local && safe;
            if (matches) {
                if (selected != null) throw new IOException("ambiguous wifi");
                selected = network;
            } else {
                for (LinkAddress address : link.getLinkAddresses()) if (new IpPrefix(address.getAddress(), address.getPrefixLength()).contains(target))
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
}
