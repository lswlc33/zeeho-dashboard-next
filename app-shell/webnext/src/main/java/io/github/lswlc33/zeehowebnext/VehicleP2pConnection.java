package io.github.lswlc33.zeehowebnext;

import io.github.lswlc33.zeehowebnext.CouiWallpaperManualRoute.WifiRouteCompatibility;
import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WpsInfo;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.Enumeration;
import java.util.function.BooleanSupplier;

import io.github.lswlc33.zeehowebnext.cast.CastProfile;

/** 只负责指定车辆的 P2P 连接；不持久化配对资料、不打开投屏端口、不猜默认路由。 */
public final class VehicleP2pConnection implements AutoCloseable {
    public static final long TIMEOUT_MS = 30000;
    public interface Listener {
        void onConnected(long generation, Connection connection);
        void onError(long generation, String code);
    }

    private final Context context;
    private final Handler main;
    private final Listener listener;
    private final WifiP2pManager manager;
    private WifiP2pManager.Channel channel;
    private BroadcastReceiver receiver;
    private volatile CastProfile profile;
    private volatile BooleanSupplier current;
    private volatile long generation;
    private long inspectionEpoch;
    private volatile boolean closed, verified;
    private volatile String verifiedHost, verifiedInterface;
    private boolean begun, delivered, connecting, pendingConnect, querying, discovering;
    private int discoveries;
    private String observedIp;
    private final Runnable timeout = () -> fail("timeout");
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!active()) { close(); return; }
            if (delivered) return;
            inspectGroup(false);
            if (discovering && !connecting) requestPeers();
            main.postDelayed(this, 1000);
        }
    };

    public VehicleP2pConnection(Context context, Handler main, Listener listener) {
        this(context, main, listener, (WifiP2pManager) context.getApplicationContext()
            .getSystemService(Context.WIFI_P2P_SERVICE));
    }

    /** 注入同一 API 的 mock manager；生产环境仍由 Android 管理 channel 和广播。 */
    public VehicleP2pConnection(Context context, Handler main, Listener listener, WifiP2pManager manager) {
        this.context = context.getApplicationContext(); this.main = main;
        this.listener = listener; this.manager = manager;
    }

    public static String permission(Context context) {
        return Build.VERSION.SDK_INT >= 33 ? "android.permission.NEARBY_WIFI_DEVICES"
            : Manifest.permission.ACCESS_FINE_LOCATION;
    }

    public static boolean hasPermission(Context context) {
        return context.checkSelfPermission(permission(context)) == PackageManager.PERMISSION_GRANTED;
    }

    /** 每实例只开始一次；调用方身份 guard 在每个异步边界检查，不在主线程等待网络。 */
    public void begin(CastProfile profile, String carIp, long generation, BooleanSupplier current) {
        if (android.os.Looper.myLooper() != main.getLooper()) {
            main.post(() -> begin(profile, carIp, generation, current)); return;
        }
        if (closed || begun) return;
        begun = true; this.profile = profile; this.generation = generation; this.current = current;
        observedIp = carIp == null ? "" : carIp;
        if (!active()) { close(); return; }
        if (!observedIp.isEmpty() && !"192.168.0.1".equals(observedIp)) { fail("address"); return; }
        if (profile == null || profile.p2pMac.isEmpty()) { fail("metadata"); return; }
        if (!hasPermission(context)) { fail("permission"); return; }
        if (manager == null || !context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) {
            fail("unsupported"); return;
        }
        try {
            channel = manager.initialize(context, main.getLooper(), () -> fail("channel"));
            if (channel == null) { fail("channel"); return; }
            receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context ignored, Intent intent) {
                    if (!active() || intent == null) return;
                    String action = intent.getAction();
                    if (WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION.equals(action)) {
                        if (intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, 0)
                            != WifiP2pManager.WIFI_P2P_STATE_ENABLED) fail("disabled");
                    } else if (WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION.equals(action)) requestPeers();
                    else if (WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(action)) {
                        // 广播本身不证明目标身份；重新向系统核对 owner 与 client 角色。
                        verified = false; inspectionEpoch++; querying = false; inspectGroup(false);
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
            filter.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);
            filter.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            else context.registerReceiver(receiver, filter, null, main);
            main.postDelayed(timeout, TIMEOUT_MS);
            main.postDelayed(poll, 1000);
            inspectGroup(true);
        } catch (SecurityException denied) { fail("permission"); }
        catch (RuntimeException unavailable) { fail("channel"); }
    }

    private boolean active() {
        if (closed || !begun) return false;
        BooleanSupplier guard = current;
        try { return guard != null && guard.getAsBoolean(); }
        catch (RuntimeException invalid) { return false; }
    }

    private void inspectGroup(boolean initial) {
        if (!active() || querying) return;
        querying = true;
        final long epoch = ++inspectionEpoch;
        try {
            manager.requestGroupInfo(channel, group -> {
                if (!active() || epoch != inspectionEpoch) return;
                if (group == null) {
                    querying = false;
                    verified = false;
                    if (delivered) { fail("disconnected"); return; }
                    if (initial || (!connecting && !discovering)) discover();
                    return;
                }
                WifiP2pDevice owner = group.getOwner();
                if (group.isGroupOwner() || owner == null
                    || !profile.p2pMac.equalsIgnoreCase(owner.deviceAddress)) {
                    // 不拆无关组，更不能打断正在用既有组投屏的其它会话。
                    fail("other_group"); return;
                }
                requestInfo(group, epoch);
            });
        } catch (SecurityException denied) { querying = false; fail("permission"); }
        catch (RuntimeException unavailable) { querying = false; fail("group"); }
    }

    private void requestInfo(WifiP2pGroup group, long epoch) {
        if (!active() || epoch != inspectionEpoch) return;
        try {
            manager.requestConnectionInfo(channel, info -> {
                if (!active() || epoch != inspectionEpoch) return;
                querying = false;
                if (info == null || !info.groupFormed) {
                    verified = false;
                    if (delivered) fail("disconnected");
                    return;
                }
                if (info.isGroupOwner || !(info.groupOwnerAddress instanceof Inet4Address)
                    || !info.groupOwnerAddress.isSiteLocalAddress()) { fail("role"); return; }
                String host = info.groupOwnerAddress.getHostAddress();
                // 可选观测地址只能确认系统 GO 地址，不能覆盖它或指向任意 LAN 主机。
                if (!observedIp.isEmpty() && !observedIp.equals(host)) { fail("address"); return; }
                verifiedHost = host; verifiedInterface = group.getInterface();
                verified = true; pendingConnect = false;
                if (delivered) return;
                Connection connection = new Connection(host, group.getInterface());
                try {
                    if (!connection.hasRoute()) return; // DHCP 尚未完成，定时器有限等待。
                } catch (IOException unavailable) { return; }
                delivered = true; main.removeCallbacks(timeout); main.removeCallbacks(poll);
                listener.onConnected(generation, connection);
            });
        } catch (SecurityException denied) { fail("permission"); }
        catch (RuntimeException unavailable) { fail("group"); }
    }

    private void discover() {
        if (!active() || connecting || discoveries >= 3) return;
        discoveries++;
        try {
            manager.discoverPeers(channel, new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() {
                    if (!active()) return;
                    discovering = true; requestPeers();
                }
                @Override public void onFailure(int reason) {
                    if (!active()) return;
                    if (reason == WifiP2pManager.BUSY && discoveries < 3)
                        main.postDelayed(() -> { if (active()) discover(); }, 2000);
                    else fail("discovery");
                }
            });
        } catch (SecurityException denied) { fail("permission"); }
        catch (RuntimeException unavailable) { fail("discovery"); }
    }

    private void requestPeers() {
        if (!active() || connecting || delivered) return;
        try {
            manager.requestPeers(channel, peers -> {
                if (!active() || connecting || delivered || peers == null) return;
                for (WifiP2pDevice peer : peers.getDeviceList()) {
                    if (peer != null && profile.p2pMac.equalsIgnoreCase(peer.deviceAddress)) {
                        connect(peer.deviceAddress); return;
                    }
                }
            });
        } catch (SecurityException denied) { fail("permission"); }
        catch (RuntimeException unavailable) { fail("peers"); }
    }

    private void connect(String mac) {
        if (!active() || connecting) return;
        connecting = true; pendingConnect = true;
        WifiP2pConfig config = new WifiP2pConfig(); config.deviceAddress = mac;
        config.wps.setup = WpsInfo.PBC; config.groupOwnerIntent = 0;
        try {
            manager.connect(channel, config, new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { if (active()) inspectGroup(false); }
                @Override public void onFailure(int reason) { if (active()) fail("connect"); }
            });
        } catch (SecurityException denied) { fail("permission"); }
        catch (RuntimeException unavailable) { fail("connect"); }
    }

    private void fail(String code) {
        if (android.os.Looper.myLooper() != main.getLooper()) { main.post(() -> fail(code)); return; }
        boolean notify = active(); long job = generation;
        close();
        if (notify) listener.onError(job, code);
    }

    @Override public void close() {
        // 立即作废 worker 的路由票据，再把 Android API 收尾交给主 Handler。
        closed = true; verified = false;
        if (android.os.Looper.myLooper() != main.getLooper()) { main.post(this::cleanup); return; }
        cleanup();
    }

    private void cleanup() {
        main.removeCallbacks(timeout); main.removeCallbacks(poll);
        if (receiver != null) {
            try { context.unregisterReceiver(receiver); } catch (RuntimeException ignored) { }
            receiver = null;
        }
        if (channel != null) {
            if (discovering) {
                try { manager.stopPeerDiscovery(channel, null); } catch (RuntimeException ignored) { }
                discovering = false;
            }
            // 只取消本实例还在协商的请求；已形成/复用的组保留，避免误拆 cast 共用连接。
            if (pendingConnect) {
                try { manager.cancelConnect(channel, null); } catch (RuntimeException ignored) { }
                pendingConnect = false;
            }
            if (Build.VERSION.SDK_INT >= 27) {
                try { channel.close(); } catch (RuntimeException ignored) { }
            }
            channel = null;
        }
        profile = null; current = null;
    }

    /** 短生命周期路由票据；Socket 未连接，调用方只能连接壁纸 10950，不提供默认出口。 */
    public final class Connection {
        public final String carIp, interfaceName;
        private Connection(String host, String iface) { carIp = host; interfaceName = iface; }

        private void check() throws IOException {
            if (!active() || !verified || !carIp.equals(verifiedHost)
                || !java.util.Objects.equals(interfaceName, verifiedInterface))
                throw new IOException("connection expired");
        }

        private boolean hasRoute() throws IOException {
            Socket test = newSocket(); test.close(); return true;
        }

        public Socket newSocket() throws IOException {
            try { return boundSocket(); }
            catch (RuntimeException unavailable) { throw new IOException("network unavailable"); }
        }

        private Socket boundSocket() throws IOException {
            check();
            InetAddress target = InetAddress.getByName(carIp);
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) throw new IOException("network unavailable");
            Network selected = null;
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                LinkProperties link = cm.getLinkProperties(network);
                if (caps == null || link == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue;
                boolean identity = interfaceName != null && interfaceName.equals(link.getInterfaceName());
                if (!identity && Build.VERSION.SDK_INT >= 29 && caps.getTransportInfo() instanceof WifiInfo) {
                    String ssid = ((WifiInfo) caps.getTransportInfo()).getSSID();
                    if (ssid != null && ssid.startsWith("\"") && ssid.endsWith("\""))
                        ssid = ssid.substring(1, ssid.length() - 1);
                    CastProfile selectedProfile = profile;
                    identity = selectedProfile != null && selectedProfile.ssid.equals(ssid);
                }
                if (!identity || !usable(link, target)) continue;
                if (selected != null) throw new IOException("ambiguous route");
                selected = network;
            }
            if (selected != null) { check(); return selected.getSocketFactory().createSocket(); }
            // 部分 ROM 不公布 P2P Network，只允许已由 owner MAC 验证的确切组接口。
            if (interfaceName == null || interfaceName.isEmpty()) throw new IOException("no group interface");
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) throw new IOException("vpn");
                LinkProperties link = cm.getLinkProperties(network);
                if (link == null) continue;
                for (LinkAddress a : link.getLinkAddresses()) if (contains(a.getAddress(), a.getPrefixLength(), target))
                    throw new IOException("competing network");
                for (RouteInfo r : link.getRoutes()) if (r.matches(target) && r.getDestination().getPrefixLength() >= 16)
                    throw new IOException("competing route");
            }
            InetAddress source = null;
            Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
            while (all != null && all.hasMoreElements()) {
                NetworkInterface nic = all.nextElement();
                if (!nic.isUp() || nic.isLoopback()) continue;
                for (java.net.InterfaceAddress a : nic.getInterfaceAddresses()) {
                    if (!contains(a.getAddress(), a.getNetworkPrefixLength(), target)) continue;
                    if (!interfaceName.equals(nic.getName())) throw new IOException("competing interface");
                    if (a.getNetworkPrefixLength() < 16 || a.getNetworkPrefixLength() > 30
                        || a.getAddress().equals(target)) continue;
                    if (source != null) throw new IOException("ambiguous source");
                    source = a.getAddress();
                }
            }
            if (source == null) throw new IOException("no verified source");
            check(); Socket socket = new Socket();
            try { socket.bind(new InetSocketAddress(source, 0)); check(); return socket; }
            catch (IOException invalid) { socket.close(); throw invalid; }
        }
    }

    private static boolean contains(InetAddress address, int prefix, InetAddress target) {
        return WifiRouteCompatibility.contains(address, prefix, target);
    }

    private static boolean usable(LinkProperties link, InetAddress target) {
        boolean subnet = false;
        for (LinkAddress a : link.getLinkAddresses()) if (WifiRouteCompatibility.localAddress(
            a.getAddress(), a.getPrefixLength(), target)) subnet = true;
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
        return subnet && routes.isSafe();
    }
}
