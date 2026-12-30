package io.github.lswlc33.zeehowebnext.vehiclelink;

import io.github.lswlc33.zeehowebnext.InstrumentSocketDiagnostics;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkInfo;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.WpsInfo;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pDeviceList;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Wi-Fi Direct 组网 + 三个监听端口 + 10930 状态探测。
 *
 * <p>协议：{@code docs/CAST.md} §3 / §4，流程对齐反编译 {@code r1}（{@code l0/r1/d1} 组网、
 * {@code k1} 监听、{@code n2} 状态探测、{@code G0} 来源校验）。
 *
 * <p>角色是**固定的**：车机是 GO，手机是 client。因此手机必须
 * {@code groupOwnerIntent = 0} 让车机当组主，并且监听在手机侧等车机连回来。
 *
 * <p>三个坑（真机上一定会踩）：
 * <ol>
 *   <li>探测 10930 时必须**把 socket 绑到 P2P 网络**，否则 4G/家用 Wi-Fi 的路由会让
 *       P2P 网络未注册时，按实际 P2P 接口与子网前缀绑定本地地址；</li>
 *   <li>三个 ServerSocket 只接受来源 IP == GO 地址的连接，其它一律关掉（r1.G0）；</li>
 *   <li>connect 成功后 <b>不能</b>立刻认为组已形成，要等
 *       {@code WIFI_P2P_CONNECTION_CHANGED} + {@code requestConnectionInfo} 拿到 groupFormed。</li>
 * </ol>
 */
public final class CastP2pLink {

    private String displayMode = "original";

    public void setDisplayMode(String mode) {
        if (!"original".equals(mode) && !"fullscreen".equals(mode))
            throw new IllegalArgumentException("invalid display mode");
        displayMode = mode;
    }

    static boolean acceptsDisplayMode(String requested, String reply) {
        try {
            JSONObject json = new JSONObject(reply);
            return json.optBoolean("status", false) && ("fullscreen".equals(requested)
                    ? "fullscreen".equals(json.optString("displayMode"))
                    : "original".equals(requested) && (!json.has("displayMode")
                        || "original".equals(json.optString("displayMode"))));
        } catch (Exception error) {
            return false;
        }
    }

    private static final String TAG = "ZeehoCastP2p";
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    /** 组网总超时。〔未验证〕Motexa 内部用 20 s 的重试定时器；这里给 30 s，避免弱机型误判。 */
    public static final long P2P_TIMEOUT_MS = 30000L;
    public static final String PHASE_WIFI_READY = "wifi-ready";
    /** accept 超时：只是为了让线程能定期检查会话是否还活着。 */
    public static final int ACCEPT_TIMEOUT_MS = 1000;
    /** 10922 控制通道：不设读超时，靠对端关闭/会话结束收尾。 */
    public static final int SO_TIMEOUT_CONTROL = 0;
    /** 10921 媒体通道：15 s 没任何帧就认为车机静默（r1.k1 对非 10920 端口的选择）。 */
    public static final int SO_TIMEOUT_MEDIA = 15000;
    /** 10920 推流**前**：15 s（车机可能还在等 112）。 */
    public static final int SO_TIMEOUT_DATA_BEFORE_CAST = 15000;
    /** 10920 推流开始**后**：2 s，否则车机卡顿时会把拉帧线程挂死（CAST.md §3.1）。 */
    public static final int SO_TIMEOUT_DATA_CASTING = 2000;

    /** Android 13 起读取 P2P 扫描结果需要它（字符串字面量，避免 compileSdk < 33 编不过）。 */
    public static final String PERMISSION_NEARBY_WIFI_DEVICES = "android.permission.NEARBY_WIFI_DEVICES";

    /** 状态探测请求体（CAST.md §4）。 */
    public static final String PROBE_BODY_TEMPLATE = "{\"phoneType\":\"Android\",\"packageName\":\"%s\"}";

    /** 组网/监听事件回调。全部在自己的线程上调用，调用方负责切主线程。 */
    public interface Callback {
        /** 阶段变化（provisioning / handshaking / ready）。 */
        void onPhase(String phase, String reason);

        /** 失败（错误码见 CastErrors）。 */
        void onError(String code, String detail);

        /** 状态探测通过（车机在线）。 */
        void onProbed(String goAddress, long elapsedMs);

        /** 三个端口已就绪，可以等车机连进来了。 */
        void onListenersReady();

        /** 一个通过 GO 来源校验、已设好 TCP_NODELAY/SO_TIMEOUT 的连接。 */
        void onSocket(int port, Socket socket);

        /** 诊断日志。 */
        void onLog(String event, JSONObject payload);
    }

    private final Context context;
    private final Callback callback;
    private final AtomicLong sessionSerial;
    private final AtomicBoolean stopped = new AtomicBoolean(true);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private WifiP2pManager manager;
    private WifiP2pManager.Channel channel;
    private BroadcastReceiver receiver;
    private CastProfile profile;
    private boolean networkOnly;
    private boolean existingOnly;
    private boolean connectRequested;
    private boolean targetGroupConfirmed;
    private boolean keepGroup;
    private volatile String goAddress;
    private volatile String goInterface;
    private volatile Network connectedWifiNetwork;

    private final List<ServerSocket> serverSockets = new ArrayList<ServerSocket>();
    private final List<Thread> threads = new ArrayList<Thread>();
    private final List<Socket> acceptedSockets = new ArrayList<Socket>();

    private volatile long sessionId;
    private volatile long diagnosticStartedAt = System.nanoTime();
    private final Object lifecycleLock = new Object();
    private final AtomicLong listenerSerial = new AtomicLong();
    private final AtomicLong connectionInfoSerial = new AtomicLong();
    private long probeSerial;
    private boolean probeRunning;
    private boolean listenersOpen;
    private boolean protocolAccepted;
    private int connectedPorts;
    private boolean streaming;
    private final List<PendingSocket> pendingSockets = new ArrayList<PendingSocket>();

    private static final class PendingSocket {
        final int port;
        final Socket socket;

        PendingSocket(int port, Socket socket) {
            this.port = port;
            this.socket = socket;
        }
    }

    private volatile Socket probeSocket;
    private Runnable timeoutTask;

    public CastP2pLink(Context context, Callback callback, AtomicLong sessionSerial) {
        this.context = context.getApplicationContext();
        this.callback = callback;
        this.sessionSerial = sessionSerial;
    }

    /* ================= 环境检查（CAST.md §3 步骤 1） ================= */

    /** 机型是否支持 Wi-Fi Direct。 */
    public static boolean hasWifiDirect(Context context) {
        PackageManager pm = context.getPackageManager();
        return pm != null && pm.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT);
    }

    public static final class WifiRoute {
        public final Network network;
        public final String iface;
        public final Inet4Address local;
        public final Inet4Address remote;
        final String gateway;

        WifiRoute(Network network, String iface, Inet4Address local, Inet4Address remote) {
            this.network = network;
            this.iface = iface;
            this.local = local;
            this.remote = remote;
            this.gateway = remote.getHostAddress();
        }
    }

    /** 没有互联网的车机 Wi-Fi 也可用；名称不能代替后续 10930 协议验证。 */
    static WifiRoute connectedWifiRoute(Context context, CastProfile target) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return null;
            int wifiAddress = 0;
            if (target != null) {
                if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                        != PackageManager.PERMISSION_GRANTED) return null;
                // 同步 getNetworkCapabilities 会移除 SSID；附近设备权限也不能读取位置敏感字段。
                WifiManager manager = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                WifiInfo wifi = manager == null ? null : manager.getConnectionInfo();
                String ssid = wifi == null ? "" : wifi.getSSID();
                if (WifiManager.UNKNOWN_SSID.equals(ssid)) return null;
                if (ssid != null && ssid.length() >= 2 && ssid.startsWith("\"") && ssid.endsWith("\"")) {
                    ssid = ssid.substring(1, ssid.length() - 1);
                }
                // 已选择接收端时不能悄悄投给另一辆车；定位关闭导致的未知 SSID 也不放行。
                if (!target.ssid.equals(ssid)) return null;
                wifiAddress = wifi.getIpAddress();
                if (wifiAddress == 0) return null;
            }
            WifiRoute match = null;
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                LinkProperties properties = cm.getLinkProperties(network);
                if (properties == null) continue;
                Inet4Address local = target == null ? null : wifiAddress(properties, wifiAddress);
                if (target != null && local == null) continue;
                for (RouteInfo route : properties.getRoutes()) {
                    InetAddress gateway = route.getGateway();
                    if (route.isDefaultRoute() && gateway instanceof Inet4Address && gateway.isSiteLocalAddress()) {
                        WifiRoute candidate = new WifiRoute(network, properties.getInterfaceName(), local, (Inet4Address) gateway);
                        if (target == null) return candidate;
                        // 当前主 Wi-Fi 的 SSID 不能套到另一个同时连接的 Wi-Fi Network 上。
                        if (match != null) return null;
                        match = candidate;
                        break;
                    }
                }
            }
            return match;
        } catch (RuntimeException ignored) {
            // 权限或网络正切换时不可假报已连接，仍保留配对组网入口。
        }
        return null;
    }

    public static WifiRoute targetWifiRoute(Context context, CastProfile target) {
        return target == null ? null : connectedWifiRoute(context, target);
    }

    public static boolean isTargetWifiConnected(Context context, CastProfile target) {
        return targetWifiRoute(context, target) != null;
    }

    /**
     * Reports that the phone is already on a validated vehicle Wi-Fi route. This is deliberately
     * target agnostic: callers may use it only to choose the first connection strategy, while the
     * protocol handshake still has to validate the actual target before any data is sent.
     */
    public static boolean hasConnectedVehicleWifi(Context context) {
        return connectedWifiRoute(context, null) != null;
    }

    /** 验证 WifiNetworkSpecifier 回调的应用专用 Network；不能依赖默认 WifiInfo。 */
    public static boolean isTargetWifiConnected(Context context, CastProfile target, Network network) {
        if (target == null || network == null) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false;
            if (Build.VERSION.SDK_INT >= 31 && caps.getTransportInfo() instanceof WifiInfo) {
                String ssid = ((WifiInfo) caps.getTransportInfo()).getSSID();
                if (ssid != null && ssid.length() >= 2 && ssid.startsWith("\"") && ssid.endsWith("\""))
                    ssid = ssid.substring(1, ssid.length() - 1);
                if (!target.ssid.equals(ssid)) return false;
            }
            LinkProperties properties = cm.getLinkProperties(network);
            if (properties == null || !hasDefaultSiteLocalRoute(properties)) return false;
            for (LinkAddress address : properties.getLinkAddresses())
                if (address.getAddress() instanceof Inet4Address) return true;
        } catch (RuntimeException ignored) {
            // 网络正在切换时不可假报已连接。
        }
        return false;
    }

    private static boolean hasDefaultSiteLocalRoute(LinkProperties properties) {
        for (RouteInfo route : properties.getRoutes()) {
            InetAddress gateway = route.getGateway();
            if (route.isDefaultRoute() && gateway instanceof Inet4Address && gateway.isSiteLocalAddress()) return true;
        }
        return false;
    }

    /** WifiInfo 的 IPv4 是小端整数；只接受与该 Network 本地地址完全相同的路由。 */
    private static Inet4Address wifiAddress(LinkProperties properties, int address) {
        for (LinkAddress local : properties.getLinkAddresses()) {
            if (!(local.getAddress() instanceof Inet4Address)) continue;
            byte[] bytes = local.getAddress().getAddress();
            int localAddress = (bytes[0] & 0xff) | ((bytes[1] & 0xff) << 8)
                    | ((bytes[2] & 0xff) << 16) | ((bytes[3] & 0xff) << 24);
            if (localAddress == address) return (Inet4Address) local.getAddress();
        }
        return null;
    }

    /** 仅在确有 Wi-Fi 路由时解释隐藏 SSID；不能把名称不匹配伪装成定位问题。 */
    private static boolean locationBlocksSavedSsid(Context context) {
        try {
            LocationManager location = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            if (location == null) return false;
            boolean enabled = Build.VERSION.SDK_INT >= 28 ? location.isLocationEnabled()
                    : location.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || location.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
            if (enabled) return false;
            WifiManager manager = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo wifi = manager == null ? null : manager.getConnectionInfo();
            if (wifi == null) return false;
            String ssid = wifi.getSSID();
            return ssid == null || ssid.length() == 0 || WifiManager.UNKNOWN_SSID.equals(ssid);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /**
     * 检查前置条件。
     *
     * @return null 表示可以开始；否则是 CastErrors 里的错误码
     */
    public String checkEnvironment() {
        if (!hasWifiDirect(context)) {
            return CastErrors.WIFI_DIRECT_UNSUPPORTED;
        }
        if (!hasPermission()) {
            return CastErrors.WIFI_PERMISSION_DENIED;
        }
        WifiManager wifiManager = (WifiManager) context.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        if (wifiManager == null || !wifiManager.isWifiEnabled()) {
            return CastErrors.WIFI_DISABLED;
        }
        if (isHotspotEnabled(wifiManager)) {
            // 热点开着时 P2P 组网会抢同一个射频，必须先关（CAST.md §3）
            return CastErrors.HOTSPOT_ACTIVE;
        }
        return null;
    }

    /**
     * 无实例的环境预检（桥的 {@code getStatus} 用）：与 {@link #checkEnvironment()} 同一套
     * 判定，但不需要先建 P2pLink。已连车机 Wi-Fi 时跳过热点检查——那条 Wi-Fi 就是
     * P2P 组好的网络，不是"热点抢射频"（否则重连场景会误报 hotspot_active）。
     */
    public static String environmentError(Context appContext) {
        if (appContext == null) {
            return null;
        }
        WifiManager wifiManager = (WifiManager) appContext.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        boolean wifiOn = wifiManager != null && wifiManager.isWifiEnabled();
        if (wifiOn && connectedWifiRoute(appContext, null) != null) {
            return null;   // 已连车机 Wi-Fi：权限/热点检查留给会话内部，避免误报
        }
        if (!hasWifiDirect(appContext)) {
            return CastErrors.WIFI_DIRECT_UNSUPPORTED;
        }
        if (Build.VERSION.SDK_INT >= 33 /* TIRAMISU */) {
            if (appContext.checkSelfPermission(PERMISSION_NEARBY_WIFI_DEVICES)
                    != PackageManager.PERMISSION_GRANTED) {
                return CastErrors.WIFI_PERMISSION_DENIED;
            }
        } else if (appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return CastErrors.WIFI_PERMISSION_DENIED;
        }
        if (!wifiOn) {
            return CastErrors.WIFI_DISABLED;
        }
        if (isHotspotEnabled(wifiManager)) {
            return CastErrors.HOTSPOT_ACTIVE;
        }
        return null;
    }

    /** P2P 组网权限；读取已保存 SSID 还需单独检查精确定位权限。 */
    public boolean hasPermission() {
        if (Build.VERSION.SDK_INT >= 33 /* TIRAMISU */) {
            return context.checkSelfPermission(PERMISSION_NEARBY_WIFI_DEVICES)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 热点检测：公开 API 至今没有查询热点的接口，只能反射 {@code getWifiApState}。
     *
     * <p>〔未验证〕不同 ROM 上反射可能失败/返回不同值；失败时按“没开热点”处理，
     * 宁可让组网自己去撞错，也不要在某些机型上永远起不来。
     */
    private static boolean isHotspotEnabled(WifiManager wifiManager) {
        if (wifiManager == null) {
            return false;
        }
        try {
            Object state = wifiManager.getClass().getMethod("getWifiApState").invoke(wifiManager);
            if (state instanceof Integer) {
                int value = (Integer) state;
                // 13 = WIFI_AP_STATE_ENABLED（部分 ROM 用 12 表示 enabling）
                return value == 13;
            }
        } catch (Exception ignored) {
            // 反射失败：当作没开
        }
        return false;
    }

    /* ================= 组网主流程 ================= */

    /** 开始组网（幂等：重复调用直接返回）。 */
    public void start(CastProfile target, long sessionId) {
        start(target, sessionId, false, false);
    }

    public void connectWifi(CastProfile target, long sessionId) {
        start(target, sessionId, true, false);
    }

    void startOnConnectedWifi(CastProfile target, long sessionId) {
        start(target, sessionId, false, true);
    }

    private void start(CastProfile target, long sessionId, boolean networkOnly, boolean existingOnly) {
        if (!stopped.compareAndSet(true, false)) {
            return;
        }
        diagnosticStartedAt = System.nanoTime();
        this.networkOnly = networkOnly;
        this.existingOnly = existingOnly;
        this.connectRequested = false;
        this.targetGroupConfirmed = false;
        this.keepGroup = false;
        this.profile = target;
        this.sessionId = sessionId;
        this.goAddress = null;
        this.goInterface = null;
        this.connectedWifiNetwork = null;
        if (target != null && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            callback.onError(CastErrors.WIFI_PERMISSION_DENIED, "saved SSID requires precise location permission");
            stop();
            return;
        }
        WifiRoute wifi = target == null && (networkOnly || existingOnly) ? null : connectedWifiRoute(context, target);
        if (!networkOnly && !existingOnly && target != null && wifi == null && connectedWifiRoute(context, null) != null
                && locationBlocksSavedSsid(context)) {
            callback.onError(CastErrors.SSID_UNKNOWN, "enable location services to read saved SSID");
            stop();
            return;
        }
        String envError = wifi == null ? checkEnvironment() : null;
        if (envError != null) {
            callback.onError(envError, "precondition failed");
            stop();
            return;
        }
        callback.onPhase("provisioning", "");
        try {
            if (wifi != null) {
                connectedWifiNetwork = wifi.network;
                goAddress = wifi.gateway;
                if (networkOnly) {
                    callback.onPhase(PHASE_WIFI_READY, "");
                    return;
                }
                scheduleTimeout();
                probe(wifi.gateway);
                return;
            }
            if (target == null) {
                callback.onError(CastErrors.VEHICLE_STATUS_UNAVAILABLE, "connect vehicle Wi-Fi or pair first");
                stop();
                return;
            }
            manager = (WifiP2pManager) context.getSystemService(Context.WIFI_P2P_SERVICE);
            if (manager == null) {
                callback.onError(CastErrors.WIFI_DIRECT_UNSUPPORTED, "no WifiP2pManager");
                stop();
                return;
            }
            channel = manager.initialize(context, Looper.getMainLooper(),
                    new WifiP2pManager.ChannelListener() {
                        @Override
                        public void onChannelDisconnected() {
                            if (!stopped.get()) {
                                callback.onError(CastErrors.WIFI_DIRECT_DISABLED, "channel disconnected");
                                stop();
                            }
                        }
                    });
            if (channel == null) {
                callback.onError(CastErrors.WIFI_DIRECT_DISABLED, "no P2P channel");
                stop();
                return;
            }
            registerReceiver();
            scheduleTimeout();
            final long initialRequest = connectionInfoSerial.incrementAndGet();
            manager.requestGroupInfo(channel, group -> {
                if (!isActive() || connectionInfoSerial.get() != initialRequest) return;
                try {
                    // 已由系统/车机建好的目标连接直接复用，不能先断开再要求重新连接。
                    if (matchesTargetGroup(group)) {
                        targetGroupConfirmed = true;
                        log("p2p-group-reused", null);
                        requestConnectionInfo();
                        return;
                    }
                    if (existingOnly || (networkOnly && group != null)) {
                        callback.onError(CastErrors.VEHICLE_STATUS_UNAVAILABLE, "target P2P group not connected");
                        stop();
                        return;
                    }
                    if (networkOnly) {
                        discover();
                        return;
                    }
                    // 非目标车机的残留组仍须清掉，否则 discoverPeers 可能一直 BUSY。
                    manager.removeGroup(channel, new WifiP2pManager.ActionListener() {
                        @Override
                        public void onSuccess() { discover(); }

                        @Override
                        public void onFailure(int reason) { discover(); }
                    });
                } catch (SecurityException error) {
                    callback.onError(CastErrors.WIFI_PERMISSION_DENIED, "prepare p2p group");
                    stop();
                } catch (RuntimeException error) {
                    callback.onError(CastErrors.P2P_CONNECT_FAILED, "prepare p2p group");
                    stop();
                }
            });
        } catch (SecurityException error) {
            callback.onError(CastErrors.SECURITY_ERROR, "p2p init: " + error);
            stop();
        } catch (RuntimeException error) {
            callback.onError(CastErrors.P2P_CONNECT_FAILED, "p2p init: " + error);
            stop();
        }
    }

    private boolean matchesTargetGroup(android.net.wifi.p2p.WifiP2pGroup group) {
        WifiP2pDevice owner = group == null ? null : group.getOwner();
        return group != null && !group.isGroupOwner() && owner != null && profile != null
                && profile.p2pMac.equalsIgnoreCase(owner.deviceAddress);
    }

    private void discover() {
        if (!isActive()) {
            return;
        }
        try {
            manager.discoverPeers(channel, new WifiP2pManager.ActionListener() {
                @Override
                public void onSuccess() {
                    log("p2p-discovery-started", null);
                    if (networkOnly) requestPeers();
                }

                @Override
                public void onFailure(int reason) {
                    // 正在扫描时也会失败：不当致命错误，等 PEERS_CHANGED
                    log("p2p-discovery-failed", payload("reason", reason));
                }
            });
        } catch (SecurityException error) {
            callback.onError(CastErrors.WIFI_PERMISSION_DENIED, "discoverPeers: " + error);
        } catch (RuntimeException error) {
            callback.onError(CastErrors.P2P_CONNECT_FAILED, "discoverPeers: " + error);
        }
    }

    /** 在扫描结果里找二维码里的 MAC（比 deviceName 可靠，车机名字会变）。 */
    private void onPeersAvailable(WifiP2pDeviceList peers) {
        if (!isActive() || peers == null || profile == null || existingOnly
                || connectRequested || targetGroupConfirmed) {
            return;
        }
        WifiP2pDevice target = null;
        for (WifiP2pDevice device : peers.getDeviceList()) {
            if (device == null || device.deviceAddress == null) {
                continue;
            }
            if (profile.p2pMac.equalsIgnoreCase(device.deviceAddress)) {
                target = device;
                break;
            }
        }
        JSONObject payload = payload("peerCount", peers.getDeviceList().size());
        put(payload, "targetFound", target != null);
        log("p2p-peer-list", payload);
        if (target == null) {
            // 继续等下一轮 PEERS_CHANGED；超时会报 p2p_timeout
            return;
        }
        connect(target.deviceAddress);
    }

    private void connect(String deviceAddress) {
        connectRequested = true;
        try {
            WifiP2pConfig config = new WifiP2pConfig();
            config.deviceAddress = deviceAddress;
            // PBC：二维码里的口令是组建立之后 Wi-Fi 层用的，这里不需要 PIN
            config.wps.setup = WpsInfo.PBC;
            // 0 = 尽量不当 GO：车机必须是组主，否则 192.168.0.1 这套约定就不成立
            config.groupOwnerIntent = 0;
            log("p2p-connect-requested", payload("deviceAddress",
                    CastProfile.maskP2pMac(deviceAddress)));
            manager.connect(channel, config, new WifiP2pManager.ActionListener() {
                @Override
                public void onSuccess() {
                    log("p2p-connect-accepted", null);
                }

                @Override
                public void onFailure(int reason) {
                    callback.onError(CastErrors.P2P_CONNECT_FAILED, "connect reason=" + reason);
                    stop();
                }
            });
        } catch (SecurityException error) {
            callback.onError(CastErrors.WIFI_PERMISSION_DENIED, "connect: " + error);
            stop();
        } catch (RuntimeException error) {
            callback.onError(CastErrors.P2P_CONNECT_FAILED, "connect: " + error);
            stop();
        }
    }

    /** 组形成后先验证目标组主和真实 IPv4，再做 10930 探测。 */
    private void requestConnectionInfo() {
        if (!isActive()) {
            return;
        }
        final long request = connectionInfoSerial.incrementAndGet();
        try {
            manager.requestConnectionInfo(channel, new WifiP2pManager.ConnectionInfoListener() {
                @Override
                public void onConnectionInfoAvailable(WifiP2pInfo info) {
                    if (!isActive() || connectionInfoSerial.get() != request) return;
                    if (info == null || !info.groupFormed) {
                        log("p2p-group-not-formed", null);
                        if (targetGroupConfirmed && goAddress != null) reportTargetGroupLost();
                        return;
                    }
                    if (info.isGroupOwner) {
                        callback.onError(CastErrors.P2P_CONNECT_FAILED, "phone became group owner");
                        stop();
                        return;
                    }
                    // 只接受系统实际给出的单播 IPv4，不能猜测默认地址。
                    InetAddress address = info.groupOwnerAddress;
                    if (!(address instanceof Inet4Address) || address.isLoopbackAddress()
                            || (address.getAddress()[0] & 0xff) == 0
                            || (address.getAddress()[0] & 0xff) >= 224) {
                        if (targetGroupConfirmed && goAddress != null) reportTargetGroupLost();
                        return;
                    }
                    final String host = address.getHostAddress();
                    log("p2p-group-formed", payload("groupOwnerAddress", host));
                    try {
                        manager.requestGroupInfo(channel, group -> {
                            if (!isActive() || connectionInfoSerial.get() != request) return;
                            if (!matchesTargetGroup(group)) {
                                if (targetGroupConfirmed && goAddress != null) reportTargetGroupLost();
                                return;
                            }
                            targetGroupConfirmed = true;
                            boolean firstReady = goAddress == null;
                            String iface = group.getInterface();
                            if (!firstReady && (!host.equals(goAddress) || !java.util.Objects.equals(goInterface, iface))) {
                                reportTargetGroupLost();
                                return;
                            }
                            goInterface = iface;
                            goAddress = host;
                            if (networkOnly) {
                                cancelTimeout();
                                if (firstReady) callback.onPhase(PHASE_WIFI_READY, "");
                            } else if (firstReady) {
                                probe(host);
                            }
                        });
                    } catch (SecurityException error) {
                        callback.onError(CastErrors.WIFI_PERMISSION_DENIED, "requestGroupInfo: " + error);
                        stop();
                    } catch (RuntimeException error) {
                        callback.onError(CastErrors.P2P_CONNECT_FAILED, "requestGroupInfo: " + error);
                        stop();
                    }
                }
            });
        } catch (SecurityException error) {
            callback.onError(CastErrors.WIFI_PERMISSION_DENIED, "requestConnectionInfo: " + error);
        } catch (RuntimeException error) {
            callback.onError(CastErrors.P2P_CONNECT_FAILED, "requestConnectionInfo: " + error);
        }
    }

    private void reportTargetGroupLost() {
        // 当前组已不可验证，收尾时不能删掉系统刚切到的其它组。
        targetGroupConfirmed = false;
        connectRequested = false;
        keepGroup = true;
        callback.onError(CastErrors.VEHICLE_DISCONNECTED, "target P2P group lost");
        stop();
    }

    /* ================= 10930 状态探测（CAST.md §4） ================= */

    private void probe(final String host) {
        final long generation;
        synchronized (lifecycleLock) {
            if (!isActive() || probeRunning || listenersOpen) return;
            probeRunning = true;
            generation = ++probeSerial;
        }
        // 状态请求会触发仪表立即回连，必须先备好全部端口；协议确认前不交付连接。
        openListeners(host);
        if (!isProbeActive(generation)) return;
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                long startedAt = System.currentTimeMillis();
                Socket socket = null;
                try {
                    InetAddress target = InetAddress.getByName(host);
                    Network route = statusNetwork(target);
                    boolean zeeho = profile != null;
                    int advertisedPort = zeeho ? EasyConnDiscovery.findPort(context, route, host,
                            () -> isProbeActive(generation)) : 0;
                    if (zeeho && isProbeActive(generation)) log("status-discovery", payload("port", advertisedPort));
                    socket = CastStatusSocket.connect(host, PxcWire.STATUS_PROBE_CONNECT_TIMEOUT_MS, zeeho, advertisedPort, () -> {
                        synchronized (lifecycleLock) {
                            if (!isProbeActive(generation)) throw new IOException("probe stopped");
                            probeSocket = newSocketBoundTo(target, route);
                            return probeSocket;
                        }
                    }, (port, attempt, error, elapsedMs) -> {
                        JSONObject detail = payload("port", port);
                        put(detail, "targetIpv4", host);
                        if (attempt != null) put(detail, "localIpv4", attempt.getLocalAddress().getHostAddress());
                        put(detail, "mode", connectedWifiNetwork != null ? "wifi" : "p2p");
                        put(detail, "error", InstrumentSocketDiagnostics.errorCode(error));
                        put(detail, "elapsedMs", elapsedMs);
                        if (isProbeActive(generation)) log("status-connect", detail);
                    });
                    socket.setSoTimeout(PxcWire.STATUS_PROBE_READ_TIMEOUT_MS);
                    String legacyBody = String.format(PROBE_BODY_TEMPLATE, context.getPackageName());
                    String body = legacyBody.substring(0, legacyBody.length() - 1)
                            + ",\"displayMode\":\"" + displayMode + "\"}";
                    OutputStream output = socket.getOutputStream();
                    PxcWire.writeFrame(output, new PxcWire.ControlFrame(
                            PxcWire.STATUS_PROBE_REQUEST, body.getBytes(UTF_8)).toBytes());
                    log("status-request-sent", payload("port", socket.getPort()));
                    PxcWire.ControlFrame reply = PxcWire.ControlFrame.read(socket.getInputStream());
                    boolean accepted = reply != null
                            && reply.type == PxcWire.STATUS_PROBE_RESPONSE
                            && acceptsDisplayMode(displayMode, reply.bodyText());
                    long elapsed = System.currentTimeMillis() - startedAt;
                    synchronized (lifecycleLock) {
                        if (!isProbeActive(generation)) return;
                        if (!accepted) {
                            log("status-probe-rejected", payload("code", reply == null ? -1 : reply.type));
                            probeFailed(generation, CastErrors.VEHICLE_STATUS_REJECTED,
                                    "probe reply type=" + (reply == null ? "null" : reply.type));
                            return;
                        }
                        JSONObject payload = payload("host", host);
                        put(payload, "elapsedMs", elapsed);
                        put(payload, "port", socket.getPort());
                        log("status-probe", payload);
                        callback.onPhase("handshaking", "");
                        callback.onProbed(host, elapsed);
                        if (!isProbeActive(generation)) return;
                        protocolAccepted = true;
                        callback.onPhase("ready", "");
                        if (!isProbeActive(generation)) return;
                        callback.onListenersReady();
                        if (!isProbeActive(generation)) return;
                        List<PendingSocket> waiting = new ArrayList<PendingSocket>(pendingSockets);
                        pendingSockets.clear();
                        for (PendingSocket pending : waiting) {
                            if (!isProbeActive(generation)) break;
                            deliverSocket(pending.port, pending.socket);
                        }
                    }
                } catch (SocketTimeoutException error) {
                    if (socket != null && isProbeActive(generation)) log("status-reply-failed", payload("error", "ETIMEDOUT"));
                    probeFailed(generation, CastErrors.VEHICLE_STATUS_UNAVAILABLE, "probe timeout");
                } catch (IOException error) {
                    if (socket != null && isProbeActive(generation))
                        log("status-reply-failed", payload("error", InstrumentSocketDiagnostics.errorCode(error)));
                    probeFailed(generation, CastErrors.VEHICLE_STATUS_UNAVAILABLE,
                            "probe: " + error.getClass().getSimpleName());
                } catch (SecurityException error) {
                    probeFailed(generation, CastErrors.SECURITY_ERROR, "probe security rejected");
                } catch (RuntimeException error) {
                    probeFailed(generation, CastErrors.VEHICLE_STATUS_UNAVAILABLE, "probe network unavailable");
                } finally {
                    closeQuietly(socket);
                    synchronized (lifecycleLock) {
                        if (probeSerial == generation) {
                            probeSocket = null;
                            probeRunning = false;
                        }
                    }
                }
            }
        }, "zeeho-cast-probe");
        worker.setDaemon(true);
        addThread(worker);
        worker.start();
    }

    private boolean isProbeActive(long generation) {
        return isActive() && probeSerial == generation;
    }

    private void probeFailed(long generation, String code, String detail) {
        synchronized (lifecycleLock) {
            if (!isProbeActive(generation)) return;
            callback.onError(code, detail);
            stop();
        }
    }

    private static boolean statusTrue(String body) {
        try {
            return new JSONObject(body).optBoolean("status", false);
        } catch (Exception error) {
            return false;
        }
    }

    /**
     * 建一个出口匹配目标直连子网的 socket，不假设车机网段一定是 /24。
     * 找不到系统 Network 时按真实 P2P 接口地址绑定，避免误走默认网络。
     */
    private Network statusNetwork(InetAddress target) throws IOException {
        Network wifi = connectedWifiNetwork;
        if (wifi != null) {
            log("status-route", payload("mode", "wifi"));
            return wifi;
        }
        String iface = goInterface;
        if (iface == null || iface.isEmpty()) throw new IOException("no P2P group interface");
        try {
            ConnectivityManager connectivityManager = (ConnectivityManager)
                    context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (connectivityManager != null) {
                Network[] networks = connectivityManager.getAllNetworks();
                for (int i = 0; i < networks.length; i++) {
                    Network network = networks[i];
                    NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(network);
                    if (capabilities == null || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                            || !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
                    LinkProperties properties = connectivityManager.getLinkProperties(network);
                    if (properties == null || !iface.equals(properties.getInterfaceName())) continue;
                    for (LinkAddress address : properties.getLinkAddresses()) {
                        if (sameSubnet(address.getAddress(), target, address.getPrefixLength())) {
                            JSONObject detail = payload("mode", "p2p-network");
                            put(detail, "localIpv4", address.getAddress().getHostAddress());
                            log("status-route", detail);
                            return network;
                        }
                    }
                }
            }
        } catch (RuntimeException error) {
            throw new IOException("P2P route unavailable", error);
        }
        return null;
    }

    private Socket newSocketBoundTo(InetAddress target, Network route) throws IOException {
        if (route != null) return route.getSocketFactory().createSocket();
        String iface = goInterface;
        if (iface == null || iface.isEmpty()) throw new IOException("no P2P group interface");
        try {
            // 部分 ROM 不把 P2P 注册成 ConnectivityManager.Network，只暴露 p2p 接口。
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface network = interfaces.nextElement();
                if (!network.isUp() || network.isLoopback() || !iface.equals(network.getName())) continue;
                for (InterfaceAddress address : network.getInterfaceAddresses()) {
                    if (!sameSubnet(address.getAddress(), target, address.getNetworkPrefixLength())) continue;
                    Socket socket = new Socket();
                    try {
                        socket.bind(new InetSocketAddress(address.getAddress(), 0));
                        JSONObject detail = payload("mode", "p2p-interface");
                        put(detail, "localIpv4", address.getAddress().getHostAddress());
                        log("status-route", detail);
                        return socket;
                    } catch (IOException error) {
                        closeQuietly(socket);
                        throw error;
                    }
                }
            }
        } catch (RuntimeException error) {
            throw new IOException("P2P route unavailable", error);
        }
        throw new IOException("no matching P2P route");
    }

    /** 使用接口真实 IPv4 前缀比较，排除默认路由与自身地址。 */
    static boolean sameSubnet(InetAddress left, InetAddress right, int prefixLength) {
        if (!(left instanceof Inet4Address) || !(right instanceof Inet4Address)
                || prefixLength < 1 || prefixLength > 30 || left.equals(right)) return false;
        byte[] a = left.getAddress();
        byte[] b = right.getAddress();
        for (int i = 0; i < 4; i++) {
            int bits = Math.max(0, Math.min(8, prefixLength - i * 8));
            int mask = bits == 0 ? 0 : 0xff << (8 - bits);
            if ((a[i] & mask) != (b[i] & mask)) return false;
        }
        return true;
    }

    /* ================= 三个监听端口（CAST.md §3 步骤 4） ================= */

    private void openListeners(String expectedHost) {
        synchronized (lifecycleLock) {
            if (!isActive() || listenersOpen) return;
            listenersOpen = true;
            protocolAccepted = false;
            connectedPorts = 0;
            streaming = false;
            final long generation = listenerSerial.incrementAndGet();
            int[] ports = new int[]{PxcWire.PORT_DATA, PxcWire.PORT_MEDIA, PxcWire.PORT_CONTROL};
            for (int i = 0; i < ports.length; i++) {
                final int port = ports[i];
                if (!isActive() || listenerSerial.get() != generation) return;
                ServerSocket serverSocket = null;
                try {
                    serverSocket = new ServerSocket();
                    serverSocket.setReuseAddress(true);
                    // 绑 0.0.0.0：P2P 接口地址因机型而异，绑具体地址会漏
                    serverSocket.bind(new InetSocketAddress(port));
                    serverSocket.setSoTimeout(ACCEPT_TIMEOUT_MS);
                } catch (IOException error) {
                    closeQuietly(serverSocket);
                    JSONObject detail = payload("port", port);
                    put(detail, "error", InstrumentSocketDiagnostics.errorCode(error));
                    log("listener-bind-failed", detail);
                    callback.onError(CastErrors.LISTENER_PORT_UNAVAILABLE, "bind " + port + ": " + error);
                    stop();
                    return;
                } catch (SecurityException error) {
                    closeQuietly(serverSocket);
                    callback.onError(CastErrors.SECURITY_ERROR, "bind " + port + ": " + error);
                    stop();
                    return;
                }
                serverSockets.add(serverSocket);
                log("listener-ready", payload("port", port));
            }
            // 全部端口绑定成功后再启动 accept，任一失败由 stop 统一回收。
            for (int i = 0; i < ports.length; i++) {
                Thread acceptThread = new Thread(new AcceptLoop(serverSockets.get(i), ports[i], expectedHost, generation),
                        "zeeho-cast-accept-" + ports[i]);
                acceptThread.setDaemon(true);
                addThread(acceptThread);
                acceptThread.start();
            }
        }
    }

    /** 每个端口的 accept 循环。 */
    private final class AcceptLoop implements Runnable {
        private final ServerSocket serverSocket;
        private final int port;
        private final String expectedHost;

        private final long generation;

        AcceptLoop(ServerSocket serverSocket, int port, String expectedHost, long generation) {
            this.generation = generation;
            this.serverSocket = serverSocket;
            this.port = port;
            this.expectedHost = expectedHost;
        }

        private boolean current() {
            return isActive() && listenerSerial.get() == generation;
        }

        @Override
        public void run() {
            while (current()) {
                Socket socket;
                try {
                    socket = serverSocket.accept();
                } catch (SocketTimeoutException timeout) {
                    continue;
                } catch (IOException error) {
                    if (current() && !serverSocket.isClosed()) {
                        callback.onError(CastErrors.LISTENER_PORT_UNAVAILABLE,
                                "accept " + port + ": " + error.getClass().getSimpleName());
                    }
                    return;
                } catch (SecurityException error) {
                    if (current()) callback.onError(CastErrors.SECURITY_ERROR, "accept " + port + ": " + error);
                    return;
                }
                if (!current()) {
                    closeQuietly(socket);
                    return;
                }
                boolean fromGroupOwner = isFromGroupOwner(socket, expectedHost);
                JSONObject payload = payload("port", port);
                put(payload, "socketExpected", fromGroupOwner);
                put(payload, "socketAccepted", fromGroupOwner);
                if (!fromGroupOwner) {
                    // 同组设备也可能来连：只认 GO 地址（r1.G0）
                    log("socket-rejected", payload);
                    closeQuietly(socket);
                    continue;
                }
                log("socket-accepted", payload);
                try {
                    socket.setTcpNoDelay(true);
                    socket.setSoTimeout(soTimeoutFor(port));
                } catch (IOException error) {
                    closeQuietly(socket);
                    continue;
                }
                synchronized (lifecycleLock) {
                    if (!current()) {
                        closeQuietly(socket);
                        return;
                    }
                    synchronized (acceptedSockets) { acceptedSockets.add(socket); }
                    if (protocolAccepted) deliverSocket(port, socket);
                    else {
                        // 10922 允许并发双控制通道；其余端口仅保留最新连接，协议应答前不处理请求。
                        if (port != PxcWire.PORT_CONTROL) {
                            for (int i = pendingSockets.size() - 1; i >= 0; i--) {
                                if (pendingSockets.get(i).port == port) {
                                    closeQuietly(pendingSockets.remove(i).socket);
                                }
                            }
                        }
                        pendingSockets.add(new PendingSocket(port, socket));
                    }
                }
            }
        }
    }

    private void deliverSocket(int port, Socket socket) {
        connectedPorts |= port == PxcWire.PORT_DATA ? 1 : port == PxcWire.PORT_MEDIA ? 2 : 4;
        if (connectedPorts == 7 && streaming) cancelTimeout();
        callback.onSocket(port, socket);
    }

    /** 首个真实视频包发送后才结束握手期限，不以端口已连接冒充开始投屏。 */
    void markStreaming() {
        synchronized (lifecycleLock) {
            if (!isActive() || !protocolAccepted) return;
            streaming = true;
            if (connectedPorts == 7) cancelTimeout();
        }
    }

    /** 各端口 accept 时的读超时（CAST.md §3.1；10920 在收到 113 后会切到 2 s）。 */
    public static int soTimeoutFor(int port) {
        if (port == PxcWire.PORT_CONTROL) {
            return SO_TIMEOUT_CONTROL;
        }
        if (port == PxcWire.PORT_DATA) {
            return SO_TIMEOUT_DATA_BEFORE_CAST;
        }
        return SO_TIMEOUT_MEDIA;
    }

    /** 来源校验：只接受 GO 地址；GO 地址未知时一律拒绝（r1.G0 的语义）。 */
    private boolean isFromGroupOwner(Socket socket, String expectedHost) {
        InetAddress remote = socket == null ? null : socket.getInetAddress();
        String host = expectedHost != null ? expectedHost : goAddress;
        if (remote == null || host == null || host.length() == 0) {
            return false;
        }
        return host.equals(remote.getHostAddress());
    }

    /* ================= 广播与收尾 ================= */

    private void registerReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
        filter.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
        filter.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);
        filter.addAction(WifiP2pManager.WIFI_P2P_DISCOVERY_CHANGED_ACTION);
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                handleBroadcast(intent);
            }
        };
        if (Build.VERSION.SDK_INT >= 33 /* TIRAMISU */) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
    }

    private void handleBroadcast(Intent intent) {
        if (intent == null || intent.getAction() == null || !isActive()) {
            return;
        }
        String action = intent.getAction();
        if (WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION.equals(action)) {
            int state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE,
                    WifiP2pManager.WIFI_P2P_STATE_DISABLED);
            boolean enabled = state == WifiP2pManager.WIFI_P2P_STATE_ENABLED;
            log("p2p-state-changed", payload("wifiDirectEnabled", enabled));
            if (!enabled) {
                callback.onError(CastErrors.WIFI_DIRECT_DISABLED, "state disabled");
                stop();
            }
            return;
        }
        if (WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(action)) {
            NetworkInfo networkInfo = intent.getParcelableExtra(WifiP2pManager.EXTRA_NETWORK_INFO);
            boolean connected = networkInfo != null && networkInfo.isConnected();
            log("p2p-connection-changed", payload("connected", connected));
            if (connected || networkInfo == null) {
                requestConnectionInfo();
            } else {
                connectionInfoSerial.incrementAndGet();
                if (targetGroupConfirmed && goAddress != null) reportTargetGroupLost();
            }
            return;
        }
        if (WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION.equals(action)) {
            requestPeers();
            return;
        }
        if (WifiP2pManager.WIFI_P2P_DISCOVERY_CHANGED_ACTION.equals(action)) {
            int discoveryState = intent.getIntExtra(WifiP2pManager.EXTRA_DISCOVERY_STATE,
                    WifiP2pManager.WIFI_P2P_DISCOVERY_STOPPED);
            log("p2p-discovery-changed", payload("discoveryActive",
                    discoveryState == WifiP2pManager.WIFI_P2P_DISCOVERY_STARTED));
        }
    }

    private void requestPeers() {
        if (!isActive()) {
            return;
        }
        try {
            manager.requestPeers(channel, new WifiP2pManager.PeerListListener() {
                @Override
                public void onPeersAvailable(WifiP2pDeviceList peers) {
                    CastP2pLink.this.onPeersAvailable(peers);
                }
            });
        } catch (SecurityException error) {
            callback.onError(CastErrors.WIFI_PERMISSION_DENIED, "requestPeers: " + error);
        } catch (RuntimeException error) {
            log("p2p-request-peers-failed", payload("message", String.valueOf(error)));
        }
    }

    private void scheduleTimeout() {
        cancelTimeout();
        timeoutTask = new Runnable() {
            @Override
            public void run() {
                if (isActive()) {
                    callback.onError(goAddress == null ? CastErrors.P2P_TIMEOUT : CastErrors.VEHICLE_STATUS_UNAVAILABLE,
                            goAddress == null ? "no group within " + P2P_TIMEOUT_MS + "ms"
                                    : "vehicle channels incomplete within " + P2P_TIMEOUT_MS + "ms");
                    stop();
                }
            }
        };
        mainHandler.postDelayed(timeoutTask, P2P_TIMEOUT_MS);
    }

    private void cancelTimeout() {
        if (timeoutTask != null) {
            mainHandler.removeCallbacks(timeoutTask);
            timeoutTask = null;
        }
    }

    /** 会话是否还是当前这一轮。 */
    private boolean isActive() {
        return !stopped.get() && sessionSerial.get() == sessionId;
    }

    /* ================= 重连/降档用的局部收尾 ================= */

    /** 只关监听 socket，保留 P2P 组（降档重试时用：组还在，只需重新开监听）。 */
    public void closeListeners() {
        synchronized (lifecycleLock) {
            // 先使旧 accept/probe 失效，再主动 close。主动换代不能报端口故障。
            listenerSerial.incrementAndGet();
            probeSerial++;
            probeRunning = false;
            closeQuietly(probeSocket);
            probeSocket = null;
            listenersOpen = false;
            protocolAccepted = false;
            connectedPorts = 0;
            streaming = false;
            for (PendingSocket pending : pendingSockets) closeQuietly(pending.socket);
            pendingSockets.clear();
            for (ServerSocket socket : serverSockets) closeQuietly(socket);
            serverSockets.clear();
        }
    }

    /** 只关已接受的连接，保留监听与组。 */
    public void closeAcceptedSockets() {
        synchronized (acceptedSockets) {
            for (int i = 0; i < acceptedSockets.size(); i++) {
                closeQuietly(acceptedSockets.get(i));
            }
            acceptedSockets.clear();
        }
    }

    /**
     * 组还在的情况下重做一次探测并重开监听（r1.Q1 的重试路径）。
     *
     * @return false 表示当前没有可用的 GO 地址，调用方应走完整重启
     */
    public boolean reprobe() {
        if (!isActive()) return false;
        String host = goAddress;
        if (host == null || host.length() == 0) {
            return false;
        }
        closeListeners();
        scheduleTimeout();
        probe(host);
        return true;
    }

    /**
     * 全量收尾（幂等）。
     *
     * <p>关 socket 的顺序：先关监听（不再接新连接），再关已接的连接，最后拆 P2P 组。
     * 任何一步失败都继续往下走——收尾阶段抛异常只会把上层的重试逻辑带偏。
     */
    public void stop() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        connectionInfoSerial.incrementAndGet();
        cancelTimeout();
        synchronized (lifecycleLock) {
            // 先使旧 accept/probe 失效，再主动 close。主动换代不能报端口故障。
            listenerSerial.incrementAndGet();
            probeSerial++;
            probeRunning = false;
            closeQuietly(probeSocket);
            probeSocket = null;
            listenersOpen = false;
            protocolAccepted = false;
            connectedPorts = 0;
            streaming = false;
            for (PendingSocket pending : pendingSockets) closeQuietly(pending.socket);
            pendingSockets.clear();
            for (ServerSocket socket : serverSockets) closeQuietly(socket);
            serverSockets.clear();
        }
        synchronized (acceptedSockets) {
            for (int i = 0; i < acceptedSockets.size(); i++) {
                closeQuietly(acceptedSockets.get(i));
            }
            acceptedSockets.clear();
        }
        if (receiver != null) {
            try {
                context.unregisterReceiver(receiver);
            } catch (IllegalArgumentException ignored) {
                // 没注册成功过
            } catch (RuntimeException ignored) {
            }
            receiver = null;
        }
        if (!keepGroup && manager != null && channel != null
                && (!networkOnly && !existingOnly || targetGroupConfirmed)) {
            try {
                manager.removeGroup(channel, new WifiP2pManager.ActionListener() {
                    @Override
                    public void onSuccess() {
                    }

                    @Override
                    public void onFailure(int reason) {
                    }
                });
            } catch (SecurityException ignored) {
            } catch (RuntimeException ignored) {
            }
        } else if (networkOnly && connectRequested && !keepGroup && manager != null && channel != null) {
            try {
                manager.cancelConnect(channel, null);
            } catch (RuntimeException ignored) {
            }
        }
        channel = null;
        manager = null;
        connectedWifiNetwork = null;
        goAddress = null;
        goInterface = null;
        profile = null;
    }

    public String getGoAddress() {
        return goAddress;
    }

    /** 服务接手目标组时，预连接端只释放监听。 */
    public void detachConnectedWifi() {
        keepGroup = true;
        stop();
    }

    public boolean isRunning() {
        return isActive();
    }

    public boolean isTargetP2pConnected() {
        return isActive() && targetGroupConfirmed && goAddress != null;
    }

    private void addThread(Thread thread) {
        synchronized (threads) {
            threads.add(thread);
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(ServerSocket socket) {
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private void log(String event, JSONObject payload) {
        try {
            JSONObject details = payload == null ? new JSONObject() : payload;
            if (!details.has("elapsedMs")) put(details, "elapsedMs", Math.max(0, (System.nanoTime() - diagnosticStartedAt) / 1000000));
            put(details, "transport", connectedWifiNetwork == null ? "wifi_direct_tcp" : "lan_tcp");
            callback.onLog(event, details);
        } catch (RuntimeException error) {
            Log.w(TAG, "callback threw: " + error);
        }
    }

    private static JSONObject payload(String key, Object value) {
        JSONObject json = new JSONObject();
        put(json, key, value);
        return json;
    }

    private static void put(JSONObject json, String key, Object value) {
        try {
            json.put(key, value);
        } catch (Exception ignored) {
        }
    }
}
