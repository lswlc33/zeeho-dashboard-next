package io.github.lswlc33.zeehowebnext.vehiclelink;

import android.content.Context;
import android.net.Network;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;

import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

public final class EasyConnDiscovery {
    private static final String TYPE = "_EasyConn._tcp";

    private EasyConnDiscovery() { }

    @SuppressWarnings("deprecation")
    public static int findPort(Context context, Network network, String host, BooleanSupplier active) {
        // Older Android cannot restrict DNS-SD discovery to the selected Network.
        if (Build.VERSION.SDK_INT < 33 || network == null || !active.getAsBoolean()) return 0;
        NsdManager nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) return 0;

        CountDownLatch finished = new CountDownLatch(1);
        AtomicBoolean open = new AtomicBoolean(true);
        AtomicBoolean resolving = new AtomicBoolean();
        AtomicInteger port = new AtomicInteger();
        class Resolver implements NsdManager.ResolveListener {
            private final ArrayDeque<NsdServiceInfo> pending = new ArrayDeque<>();

            synchronized void found(NsdServiceInfo service) {
                if (!open.get() || !network.equals(service.getNetwork()) || pending.size() >= 8) return;
                pending.addLast(service);
                next();
            }

            private void next() {
                while (open.get() && port.get() == 0 && !resolving.get() && !pending.isEmpty()) {
                    NsdServiceInfo service = pending.removeFirst();
                    try {
                        resolving.set(true);
                        nsd.resolveService(service, Runnable::run, this);
                        if (!open.get() && Build.VERSION.SDK_INT >= 34) stopResolution(nsd, this);
                    } catch (RuntimeException error) {
                        resolving.set(false);
                    }
                }
            }

            @Override public synchronized void onResolveFailed(NsdServiceInfo service, int code) {
                resolving.set(false);
                next();
            }

            @Override public synchronized void onServiceResolved(NsdServiceInfo service) {
                resolving.set(false);
                if (open.get() && network.equals(service.getNetwork()) && CastStatusSocket.isAnnouncementPort(service.getPort())) {
                    boolean matches = Build.VERSION.SDK_INT >= 34
                            ? service.getHostAddresses().stream().map(InetAddress::getHostAddress).anyMatch(host::equals)
                            : service.getHost() != null && host.equals(service.getHost().getHostAddress());
                    if (matches) {
                        port.compareAndSet(0, service.getPort());
                        finished.countDown();
                    }
                }
                next();
            }
        }
        Resolver resolve = new Resolver();
        NsdManager.DiscoveryListener discovery = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { finished.countDown(); }
            @Override public void onStartDiscoveryFailed(String type, int code) { finished.countDown(); }
            @Override public void onStopDiscoveryFailed(String type, int code) { }
            @Override public void onServiceLost(NsdServiceInfo service) { }
            @Override public void onServiceFound(NsdServiceInfo service) { resolve.found(service); }
        };

        boolean started = false;
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, network, Runnable::run, discovery);
            started = true;
            for (int i = 0; i < 8 && active.getAsBoolean(); i++) {
                if (finished.await(100, TimeUnit.MILLISECONDS)) break;
            }
            return active.getAsBoolean() ? port.get() : 0;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return 0;
        } catch (RuntimeException unavailable) {
            return 0;
        } finally {
            open.set(false);
            if (started) {
                try { nsd.stopServiceDiscovery(discovery); } catch (RuntimeException ignored) { }
            }
            if (Build.VERSION.SDK_INT >= 34 && resolving.get()) stopResolution(nsd, resolve);
        }
    }

    @android.annotation.TargetApi(34)
    private static void stopResolution(NsdManager nsd, NsdManager.ResolveListener listener) {
        try { nsd.stopServiceResolution(listener); } catch (RuntimeException ignored) { }
    }
}
