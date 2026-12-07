package io.github.lswlc33.zeehowebnext;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WpsInfo;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Wi-Fi Direct 连接仪表；组主地址即推送地址。 */
public final class MeterCarP2p implements AutoCloseable {
    public interface Listener {
        void onLine(String line);

        void onPeers(List<WifiP2pDevice> peers);

        void onGroup(WifiP2pInfo info, WifiP2pGroup group);
    }

    private final Context context;
    private final Handler main;
    private final Listener listener;
    private final WifiP2pManager manager;
    private final WifiP2pManager.Channel channel;
    private boolean closed;
    private boolean scanning;
    private boolean connecting;
    private String requestedPeer;
    private int groupRequest;
    private int rounds;
    private int discoveryFailures;
    private boolean peersRequestPending;
    private long scanGeneration;

    private final Runnable retry = this::discoverRound;
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (closed || !scanning) return;
            requestPeers();
            main.postDelayed(this, 2000);
        }
    };
    private final Runnable scanTimeout = this::onScanTimeout;
    private final Runnable connectTimeout = this::onConnectTimeout;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            if (closed) return;
            String a = intent.getAction();
            try {
                if (WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION.equals(a)) requestPeers();
                if (WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION.equals(a)) refreshGroup();
                if (WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION.equals(a)
                        && intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                        == WifiP2pManager.WIFI_P2P_STATE_DISABLED) {
                    stopScanning();
                    listener.onLine("p2p disabled");
                }
            } catch (SecurityException e) {
                stopDiscovery();
            }
        }
    };

    public MeterCarP2p(Context context, Handler main, Listener listener) {
        this.context = context;
        this.main = main;
        this.listener = listener;
        manager = (WifiP2pManager) context.getSystemService(Context.WIFI_P2P_SERVICE);
        if (manager == null) throw new IllegalStateException("no wifi p2p");
        channel = manager.initialize(context, main.getLooper(), () -> {
            if (!closed) {
                stopDiscovery();
                connecting = false;
            }
        });
        if (channel == null) throw new IllegalStateException("no p2p channel");
        IntentFilter f = new IntentFilter();
        f.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
        f.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);
        f.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
        else context.registerReceiver(receiver, f);
    }

    public boolean isConnecting() {
        return connecting;
    }

    public boolean isScanning() {
        return scanning;
    }

    public void scan() {
        if (closed || connecting || scanning) return;
        stopScanning();
        scanning = true;
        rounds = 0;
        discoveryFailures = 0;
        ++scanGeneration;
        main.postDelayed(scanTimeout, 40000);
        try {
            refreshGroup();
        } catch (SecurityException ignored) {
        }
        discoverRound();
    }

    public void stopScan() {
        stopDiscovery();
        listener.onLine("scan stopped");
    }

    public void stopConnect() {
        if (closed) return;
        connecting = false;
        requestedPeer = null;
        ++groupRequest;
        main.removeCallbacks(connectTimeout);
        try {
            manager.cancelConnect(channel, action());
        } catch (RuntimeException ignored) {
        }
        requestPeers();
    }

    public void connect(WifiP2pDevice device) {
        if (closed || connecting) return;
        if (device == null || device.deviceAddress == null) {
            listener.onLine("bad peer");
            return;
        }
        // 连接前不停系统发现：stop→connect 会抢跑被丢，connect 会自行停扫描。
        stopScanning();
        requestedPeer = device.deviceAddress;
        ++groupRequest;
        doConnect(device, 0);
    }

    private void doConnect(final WifiP2pDevice device, final int attempt) {
        if (closed) return;
        connecting = true;
        main.removeCallbacks(connectTimeout);
        main.postDelayed(connectTimeout, 45000);
        WifiP2pConfig config = new WifiP2pConfig();
        config.deviceAddress = device.deviceAddress;
        config.groupOwnerIntent = 0;
        config.wps.setup = WpsInfo.PBC;
        try {
            manager.connect(channel, config, new WifiP2pManager.ActionListener() {
                @Override
                public void onSuccess() {
                    if (!closed && device.deviceAddress.equals(requestedPeer)) {
                        listener.onLine("connect requested");
                        refreshGroup();
                    }
                }

                @Override
                public void onFailure(int reason) {
                    if (closed || !device.deviceAddress.equals(requestedPeer)) return;
                    connecting = false;
                    main.removeCallbacks(connectTimeout);
                    if (!closed) listener.onLine("connect fail: " + reasonName(reason));
                    if (!closed && attempt < 1
                            && (reason == WifiP2pManager.BUSY || reason == WifiP2pManager.ERROR)) {
                        main.postDelayed(() -> {
                            if (device.deviceAddress.equals(requestedPeer) && !connecting) doConnect(device, attempt + 1);
                        }, 2000);
                    } else if (!closed) {
                        requestPeers();
                    }
                }
            });
        } catch (SecurityException e) {
            connecting = false;
            main.removeCallbacks(connectTimeout);
        } catch (RuntimeException e) {
            connecting = false;
            main.removeCallbacks(connectTimeout);
            requestPeers();
        }
    }

    public void refreshGroup() {
        if (closed) return;
        int request = ++groupRequest;
        try {
            manager.requestConnectionInfo(channel, info -> {
                if (closed || request != groupRequest || info == null) return;
                try {
                    manager.requestGroupInfo(channel, group -> {
                        if (closed || request != groupRequest) return;
                        WifiP2pDevice owner = group == null ? null : group.getOwner();
                        boolean verified = info.groupFormed && !info.isGroupOwner
                            && info.groupOwnerAddress instanceof Inet4Address && owner != null
                            && group.getInterface() != null && !group.getInterface().isEmpty()
                            && (requestedPeer == null ? isCarName(owner.deviceName)
                                : requestedPeer.equalsIgnoreCase(owner.deviceAddress));
                        if (verified) {
                            connecting = false;
                            stopScanning();
                            main.removeCallbacks(connectTimeout);
                        }
                        listener.onGroup(info, verified ? group : null);
                        if (verified) requestPeers();
                    });
                } catch (SecurityException ignored) {
                }
            });
        } catch (SecurityException ignored) {
        }
    }

    public void disconnect() {
        if (closed) return;
        stopDiscovery();
        connecting = false;
        requestedPeer = null;
        ++groupRequest;
        main.removeCallbacks(connectTimeout);
        manager.cancelConnect(channel, action());
        manager.removeGroup(channel, action());
    }

    private void discoverRound() {
        if (closed || !scanning) return;
        ++rounds;
        final long generation = scanGeneration;
        try {
            manager.discoverPeers(channel, new WifiP2pManager.ActionListener() {
                @Override
                public void onSuccess() {
                    if (closed || !scanning || generation != scanGeneration) return;
                    requestPeers();
                    main.removeCallbacks(poll);
                    main.postDelayed(poll, 2000);
                }

                @Override
                public void onFailure(int reason) {
                    if (closed || !scanning || generation != scanGeneration) return;
                    listener.onLine("discover fail: " + reasonName(reason));
                    if ((reason == WifiP2pManager.BUSY || reason == WifiP2pManager.ERROR)
                            && ++discoveryFailures <= 3) {
                        main.postDelayed(retry, 2000);
                    } else {
                        stopScanning();
                    }
                }
            });
        } catch (SecurityException e) {
            stopScanning();
        }
    }

    private void requestPeers() {
        if (closed || peersRequestPending) return;
        peersRequestPending = true;
        try {
            manager.requestPeers(channel, devices -> {
                peersRequestPending = false;
                if (closed) return;
                List<WifiP2pDevice> peers = new ArrayList<>(devices.getDeviceList());
                peers.sort(Comparator.comparing((WifiP2pDevice d) -> !isCarName(d.deviceName))
                        .thenComparing(d -> d.deviceAddress == null ? "" : d.deviceAddress));
                listener.onPeers(peers);
            });
        } catch (SecurityException e) {
            peersRequestPending = false;
            stopScanning();
        }
    }

    public static boolean isCarName(String name) {
        return name != null && (name.toUpperCase(java.util.Locale.ROOT).contains("ZEEHO")
                || name.toUpperCase(java.util.Locale.ROOT).contains("CFMOTO"));
    }

    private void onScanTimeout() {
        if (closed || !scanning) return;
        stopDiscovery();
        listener.onLine("scan timeout");
        requestPeers();
    }

    private void onConnectTimeout() {
        if (!closed && connecting) {
            connecting = false;
            manager.cancelConnect(channel, action());
            listener.onLine("connect timeout");
            requestPeers();
        }
    }

    private void stopDiscovery() {
        stopScanning();
        if (!closed) {
            try {
                manager.stopPeerDiscovery(channel, null);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void stopScanning() {
        scanning = false;
        main.removeCallbacks(retry);
        main.removeCallbacks(poll);
        main.removeCallbacks(scanTimeout);
    }

    private WifiP2pManager.ActionListener action() {
        return new WifiP2pManager.ActionListener() {
            @Override
            public void onSuccess() {
            }

            @Override
            public void onFailure(int reason) {
                if (!closed) listener.onLine("p2p: " + reasonName(reason));
            }
        };
    }

    private static String reasonName(int reason) {
        switch (reason) {
            case WifiP2pManager.ERROR:
                return "error 0";
            case WifiP2pManager.P2P_UNSUPPORTED:
                return "unsupported 1";
            case WifiP2pManager.BUSY:
                return "busy 2";
            default:
                return "err " + reason;
        }
    }

    @Override
    public void close() {
        if (closed) return;
        stopDiscovery();
        if (connecting) {
            try {
                manager.cancelConnect(channel, null);
            } catch (RuntimeException ignored) {
            }
        }
        main.removeCallbacks(connectTimeout);
        closed = true;
        context.unregisterReceiver(receiver);
        // 离开页面保持已建组：不断 OTA 网络路径。
        if (Build.VERSION.SDK_INT >= 27) channel.close();
    }
}
