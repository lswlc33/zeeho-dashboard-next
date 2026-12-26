package io.github.lswlc33.zeehowebnext;

import io.github.lswlc33.zeehowebnext.CouiWallpaperManualRoute.WifiRouteCompatibility;
import io.github.lswlc33.zeehowebnext.vehiclelink.CastP2pLink;
import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.*;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.*;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.lang.ref.WeakReference;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;

/** 网页与 COUI 共用单张票据的身份、文件、路由和有限原生动作。 */
final class WallpaperTransferJobs implements AutoCloseable {
    interface NativeHost {
        boolean current();
        boolean foreground();
        boolean allowAuto();
        void requestPermission(boolean manual, java.util.function.Consumer<Boolean> callback);
        boolean openWifiSettings();
    }
    static final class FrozenNavigation {
        final WebCache.Navigation navigation;
        final String id;
        FrozenNavigation(WebCache.Navigation navigation) {
            this.navigation = navigation; id = navigation.id;
        }
    }

    private static final long MAX = WallpaperWire.MAX_FILE;
    private static final String CAR = "192.168.0.1";
    private final Context app;
    private final WeakReference<MainActivity> owner;
    private final NativeHost nativeHost;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(2), r -> {
            Thread t = new Thread(r, "wallpaper-headless"); t.setDaemon(true); return t;
        }, new ThreadPoolExecutor.AbortPolicy());
    private final Object lock = new Object();
    private volatile Job active;
    private volatile boolean closed;
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            Job j = active;
            if (closed || j == null || j.cancelled) return;
            if (!current(j)) { cancelJob(j); return; }
            refresh(j);
            main.postDelayed(this, 1000);
        }
    };

    private static final class Job {
        final String ticket = UUID.randomUUID().toString();
        final FrozenNavigation navigation;
        final String vin;
        final long frame;
        volatile NativeStore.Session session;
        volatile WallpaperActivity.Spec spec;
        boolean local;
        volatile boolean connectionRequested;
        volatile boolean manualRequested;
        volatile boolean transferTerminal;
        volatile boolean preparationConfirmed;
        volatile boolean cancelled, busy = true, connecting, connected, packageReady, refreshPending;
        volatile String operationName = "", status = "initializing", stage = "initializing", mode = "", error = "", wifiSsid = "";
        volatile int downloadProgress, sendProgress;
        volatile long deadline, lastRefresh, routeVerifiedAt;
        volatile Route route;
        volatile Operation operation;
        long generation;
        volatile File directory, zip;
        AppLog.Scope logScope;
        final ArrayDeque<JSONObject> logs = new ArrayDeque<>();
        Job(FrozenNavigation n, String vin, long frame) { navigation = n; this.vin = vin; this.frame = frame; }
    }

    /** 每次动作拥有独立代次和 IO；旧回调不能借重试的新 deadline 复活。 */
    private static final class Operation {
        final long generation, deadline;
        final long startedAt = SystemClock.elapsedRealtime();
        volatile long bytes, fileBytes;
        volatile int httpStatus, redirects;
        volatile String diagnosticError = "";
        volatile boolean valid = true, requestWritten;
        volatile Socket socket;
        volatile InputStream input;
        volatile HttpsURLConnection download;
        volatile VehicleP2pConnection p2p;
        volatile WifiP2pManager.Channel inspection;
        Operation(long generation, long deadline) { this.generation = generation; this.deadline = deadline; }
    }

    WallpaperTransferJobs(MainActivity owner) {
        this.owner = new WeakReference<>(owner); app = owner.getApplicationContext(); nativeHost = null;
    }

    WallpaperTransferJobs(Context context, NativeHost host) {
        owner = new WeakReference<>(null); app = context.getApplicationContext(); nativeHost = Objects.requireNonNull(host);
    }

    String begin(FrozenNavigation n, String vin, long frame, String json) {
        if ((n == null) != (nativeHost != null) || vin == null || vin.isEmpty() || vin.length() > 128 || frame <= 0
            || json == null || json.length() > 16384 || closed) return "";
        final Job j;
        synchronized (lock) {
            if (active != null) return ""; // 页面显式取消后才允许新票据，队列不能无界增长。
            j = new Job(n, vin, frame); active = j;
            j.operation = new Operation(++j.generation, SystemClock.elapsedRealtime() + 15000);
        }
        final Operation op = j.operation;
        log(j, op, "initializing", "info");
        if (!enqueue(() -> initialize(j, op, json))) { cancelJob(j); return ""; }
        main.post(watch);
        return j.ticket;
    }

    String beginLocal(FrozenNavigation n, String vin, long frame, String json, String mainPng, String speedPng) {
        if ((n == null) != (nativeHost != null) || vin == null || vin.isEmpty() || vin.length() > 128 || frame <= 0
            || json == null || json.length() > 16384 || closed
            || !WallpaperLocalPackage.boundedBoth(mainPng, speedPng)) return "";
        final Job j;
        synchronized (lock) {
            if (active != null) return "";
            j = new Job(n, vin, frame); j.local = true; j.operationName = "prepare"; active = j;
            j.operation = new Operation(++j.generation, SystemClock.elapsedRealtime() + 120000);
        }
        Operation op = j.operation;
        log(j, op, "prepare", "info");
        if (!enqueue(() -> initializeLocal(j, op, json, mainPng, speedPng))) { cancelJob(j); return ""; }
        main.post(watch);
        main.postDelayed(() -> {
            if (owns(j, op) && j.busy && SystemClock.elapsedRealtime() >= op.deadline) fail(j, op, "timeout");
        }, 120000);
        return j.ticket;
    }

    private void initializeLocal(Job j, Operation op, String json, String mainPng, String speedPng) {
        File directory = null; boolean published = false;
        try {
            j.deadline = op.deadline;
            WallpaperLocalPackage.Request request = WallpaperLocalPackage.parse(json);
            if (request.spec.profile == null) throw new IOException("metadata");
            NativeStore.Session session;
            synchronized (NativeStore.LOCK) {
                session = NativeStore.vehicleSession(app, j.vin);
                if (session == null || !session.vehicleReady() || session.vehicleEpoch != j.frame
                    || !j.vin.equals(session.vin) || !j.vin.equals(NativeStore.vin(app))) throw new IOException("stale");
            }
            synchronized (lock) { if (!owns(j, op)) return; j.session = session; j.spec = request.spec; j.local = true; }
            guard(j, op);
            // 上个进程若被系统杀掉，缓存目录没人收尾；在后台线程先清扫，桥线程不碰 IO。
            sweepStaleLocal(app, null);
            directory = File.createTempFile("wallpaper-local-", ".tmp", app.getCacheDir());
            if (!directory.delete() || !directory.mkdir()) throw new IOException("cache");
            synchronized (lock) {
                if (!current(j, op)) return;
                j.directory = directory; j.stage = "prepare"; j.status = "running";
            }
            WallpaperActivity.Spec prepared = WallpaperLocalPackage.build(directory, request, mainPng, speedPng,
                () -> guard(j, op));
            guard(j, op);
            synchronized (lock) {
                if (!current(j, op) || NativeStore.receiptState(j.session) != 1) return;
                j.spec = prepared; j.zip = new File(directory, prepared.fileName);
                j.packageReady = true; j.downloadProgress = 100; published = true;
            }
            finish(j, op, "prepared");
        } catch (Exception failure) { op.diagnosticError = diagnosticFailure(failure); fail(j, op, j.session == null ? "initialization_failed" : "preparation_failed"); }
        finally { if (!published) deleteDirectory(directory); }
    }

    private void initialize(Job j, Operation op, String json) {
        try {
            j.deadline = op.deadline;
            WallpaperActivity.Spec spec = WallpaperActivity.Spec.parse(json);
            if (spec.profile == null) throw new IOException("metadata");
            NativeStore.Session session;
            synchronized (NativeStore.LOCK) {
                session = NativeStore.vehicleSession(app, j.vin);
                if (session == null || !session.vehicleReady() || session.vehicleEpoch != j.frame
                    || !j.vin.equals(session.vin) || !j.vin.equals(NativeStore.vin(app))) throw new IOException("stale");
            }
            synchronized (lock) { if (!owns(j, op)) return; j.session = session; j.spec = spec; } guard(j, op);
            synchronized (lock) {
                if (!current(j, op)) return;
                j.busy = false; j.deadline = 0; j.status = "ready"; j.stage = "ready";
                log(j, op, "ready", "info"); op.valid = false;
            }
        } catch (Exception failure) { op.diagnosticError = diagnosticFailure(failure); fail(j, op, j.session == null ? "initialization_failed" : "stale_session"); }
    }

    String poll(String navId, String ticket) {
        Job j = find(navId, ticket);
        if (j == null) return snapshot(null, ticket);
        if (!current(j) || (j.session != null && NativeStore.receiptState(j.session) != 1)) {
            j.connected = false; j.route = null;
            cancelJob(j);
            return snapshot(j, ticket);
        }
        refresh(j); // 只排后台刷新，桥线程不读文件、不等待系统/网络。
        return snapshot(j, ticket);
    }

    /** COUI 可先连接；准备包时保留同一身份、同一车机的票据和连接方式。 */
    String prepareNative(String ticket, String json, String mainPng, String speedPng) {
        Job j = find(null, ticket);
        if (nativeHost == null || j == null || !foreground(j) || !current(j))
            return accepted(ticket, false, "stale_navigation");
        final boolean local = mainPng != null || speedPng != null;
        if (json == null || json.length() > 16384 || (local && !WallpaperLocalPackage.boundedBoth(mainPng, speedPng)))
            return accepted(ticket, false, local ? "preparation_failed" : "download_failed");
        final Operation op;
        synchronized (lock) {
            if (!current(j) || j.session == null || j.spec == null || NativeStore.receiptState(j.session) != 1)
                return accepted(ticket, false, "stale_session");
            if (j.busy || j.packageReady || j.transferTerminal)
                return accepted(ticket, false, "busy_or_initializing");
            if (j.operation != null) j.operation.valid = false;
            op = new Operation(++j.generation, SystemClock.elapsedRealtime() + 120000);
            j.operation = op; j.operationName = local ? "prepare" : "download";
            j.busy = true; j.error = ""; j.status = "running"; j.stage = j.operationName; j.deadline = op.deadline;
        }
        log(j, op, j.operationName, "info");
        if (!enqueue(() -> {
            try {
                guard(j, op);
                WallpaperActivity.Spec spec = local ? WallpaperLocalPackage.parse(json).spec : WallpaperActivity.Spec.parse(json);
                if (spec.profile == null || !j.spec.wifiAddress.equals(spec.wifiAddress) || !j.spec.carIp.equals(spec.carIp)) {
                    fail(j, op, "target_changed"); return;
                }
                if (local) initializeLocal(j, op, json, mainPng, speedPng);
                else {
                    synchronized (lock) { if (!current(j, op)) return; j.spec = spec; }
                    download(j, op);
                }
            } catch (Exception failure) { op.diagnosticError = diagnosticFailure(failure); fail(j, op, local ? "preparation_failed" : "download_failed"); }
            finally { closeIo(op); }
        })) fail(j, op, "worker_busy");
        main.postDelayed(() -> {
            if (owns(j, op) && j.busy && SystemClock.elapsedRealtime() >= op.deadline) fail(j, op, "timeout");
        }, Math.max(1, op.deadline - SystemClock.elapsedRealtime()));
        return accepted(ticket, true, "");
    }

    String action(String navId, String ticket, String action) {
        return action(navId, ticket, action, false);
    }

    String action(String navId, String ticket, String action, boolean manualApply) {
        Job j = find(navId, ticket);
        if (j == null || !foreground(j) || !current(j))
            return accepted(ticket, false, "stale_navigation");
        if (!Arrays.asList("connect", "check", "wifi-settings", "download", "apply", "confirm-preparation").contains(action))
            return accepted(ticket, false, "invalid_action");
        if ("confirm-preparation".equals(action)) {
            synchronized (lock) {
                if (!j.local || j.busy || !j.packageReady || j.session == null
                    || NativeStore.receiptState(j.session) != 1) return accepted(ticket, false, "package_not_ready");
                j.preparationConfirmed = true;
            }
            return accepted(ticket, true, "");
        }
        final Operation op;
        final boolean nativeApply = nativeHost != null && "apply".equals(action);
        final boolean verifyManual = nativeApply && (manualApply || !autoAvailable(j));
        synchronized (lock) {
            if ("connect".equals(action) && j.spec != null && !autoAvailable(j))
                return accepted(ticket, false, "auto_unavailable");
            if (j.busy || j.session == null || j.spec == null || NativeStore.receiptState(j.session) != 1)
                return accepted(ticket, false, "busy_or_initializing");
            if (j.local && "download".equals(action)) return accepted(ticket, false, "download_unavailable");
            if (j.local && !j.preparationConfirmed && (nativeHost == null || "apply".equals(action)))
                return accepted(ticket, false, "preparation_not_confirmed");
            if (nativeHost != null && j.transferTerminal) return accepted(ticket, false, "result_locked");
            if ("apply".equals(action) && !j.packageReady)
                return accepted(ticket, false, "package_not_ready");
            if ("apply".equals(action) && !nativeApply && !freshRoute(j))
                return accepted(ticket, false, "not_connected");
            if ("download".equals(action) && !WallpaperActivity.allowedUrl(j.spec.url))
                return accepted(ticket, false, "download_unavailable");
            if (j.operation != null) j.operation.valid = false;
            op = new Operation(++j.generation, SystemClock.elapsedRealtime() + ("connect".equals(action) ? 35000 : 120000));
            j.operation = op; j.operationName = action;
            j.busy = true; j.error = ""; j.status = "running";
            j.stage = "download".equals(action) || "apply".equals(action) ? action : "connect";
            j.deadline = op.deadline;
            if ("connect".equals(action) || "check".equals(action)) {
                j.connectionRequested = true;
                j.manualRequested = "check".equals(action);
                if (nativeHost != null) { j.connected = false; j.route = null; j.mode = ""; }
            }
            if (nativeApply) {
                j.connectionRequested = true; j.manualRequested = verifyManual;
                j.connected = false; j.route = null; j.mode = "";
            }
            if ("connect".equals(action)) j.connecting = true;
        }
        log(j, op, action, "info");
        if ("connect".equals(action) || "check".equals(action)) {
            main.post(() -> {
                MainActivity h = owner.get();
                if (!foreground(j) || !current(j, op) || (nativeHost == null && h == null)) { fail(j, op, "stale_navigation"); return; }
                java.util.function.Consumer<Boolean> permissionResult = granted -> {
                    if (!current(j, op)) return;
                    if (!granted) { fail(j, op, "permission_denied"); return; }
                    if (!enqueue(() -> {
                        try {
                            guard(j, op);
                            if ("check".equals(action)) { inspect(j, op); finish(j, op, "ready"); }
                            else startConnect(j, op);
                        } catch (Exception failure) { op.diagnosticError = diagnosticFailure(failure); fail(j, op, "connection_failed"); }
                    })) fail(j, op, "worker_busy");
                };
                if (nativeHost != null) nativeHost.requestPermission("check".equals(action), permissionResult);
                else h.requestWallpaperPermission(j.navigation, j.ticket, "check".equals(action), permissionResult);
            });
        } else if ("wifi-settings".equals(action)) {
            // 系统页不传配对资料；pause 不取消票据，resume 只检查既有连接。
            main.post(() -> {
                MainActivity h = owner.get();
                if (!current(j, op) || !(nativeHost != null ? nativeHost.openWifiSettings() : h != null && h.openWallpaperWifiSettings(j.navigation))) fail(j, op, "wifi_settings_failed");
                else finish(j, op, "ready");
            });
        } else if (verifyManual) {
            main.post(() -> {
                if (!current(j, op) || !foreground(j)) { fail(j, op, "stale_navigation"); return; }
                nativeHost.requestPermission(true, granted -> {
                    if (!current(j, op)) return;
                    if (granted) queueTransfer(j, op, action);
                    else fail(j, op, "permission_denied");
                });
            });
        } else queueTransfer(j, op, action);
        final long deadline = op.deadline;
        main.postDelayed(() -> {
            if (owns(j, op) && j.busy && j.deadline == deadline && SystemClock.elapsedRealtime() >= deadline) {
                fail(j, op, op.requestWritten ? "result_unknown" : "timeout");
            }
        }, Math.max(1, deadline - SystemClock.elapsedRealtime()));
        return accepted(ticket, true, "");
    }

    private void queueTransfer(Job j, Operation op, String action) {
        if (!enqueue(() -> {
            try {
                guard(j, op);
                if ("download".equals(action)) download(j, op);
                else apply(j, op);
            } catch (Exception failure) {
                op.diagnosticError = diagnosticFailure(failure);
                fail(j, op, op.requestWritten ? "result_unknown" : "apply".equals(action) ? "transfer_failed" : "download_failed");
            } finally { closeIo(op); }
        })) fail(j, op, "worker_busy");
    }

    void cancel(String navId, String ticket) { Job j = find(navId, ticket); if (j != null) cancelJob(j); }
    void resumed() { Job j = active; if (j != null) { j.connected = false; j.route = null; refresh(j); } }

    private Job find(String navId, String ticket) {
        Job j = active;
        return j != null && !j.cancelled && (j.navigation == null ? navId == null : j.navigation.id.equals(navId))
            && j.ticket.equals(ticket) ? j : null;
    }

    private boolean foreground(Job j) {
        MainActivity h = owner.get();
        return nativeHost != null ? nativeHost.foreground() : h != null && h.wallpaperForeground(j.navigation);
    }

    private boolean autoAvailable(Job j) {
        return j.spec != null && j.spec.autoAvailable
            && (nativeHost == null || nativeHost.allowAuto())
            && !CastP2pLink.isTargetWifiConnected(app, j.spec.profile);
    }

    private boolean current(Job j) {
        MainActivity h = owner.get();
        return !closed && !j.cancelled && active == j && (nativeHost != null ? nativeHost.current()
            : h != null && h.wallpaperNavigationCurrent(j.navigation));
    }

    private boolean owns(Job j, Operation op) {
        return current(j) && op != null && j.operation == op && op.valid;
    }

    private boolean current(Job j, Operation op) {
        return owns(j, op) && (op.deadline == 0 || SystemClock.elapsedRealtime() < op.deadline);
    }

    private void guard(Job j, Operation op) throws IOException {
        if (!current(j, op) || Thread.currentThread().isInterrupted()
            || (op.deadline > 0 && SystemClock.elapsedRealtime() >= op.deadline)) throw new IOException("cancelled");
        synchronized (NativeStore.LOCK) {
            if (j.session == null || !j.session.vehicleReady() || j.frame != j.session.vehicleEpoch
                || !NativeStore.sameVehicle(app, j.session) || !j.vin.equals(NativeStore.vin(app))) throw new IOException("stale");
        }
        if (!current(j, op) || NativeStore.receiptState(j.session) != 1) throw new IOException("stale");
    }

    private boolean enqueue(Runnable r) {
        try { worker.execute(r); return true; } catch (RejectedExecutionException full) { return false; }
    }

    private void refresh(Job j) {
        final Operation op;
        synchronized (lock) {
            if (!current(j) || j.session == null || j.busy || j.refreshPending || (j.local && !j.preparationConfirmed)
                || (nativeHost != null && !j.connectionRequested)
                || SystemClock.elapsedRealtime() - j.lastRefresh < 700) return;
            if (j.operation != null) j.operation.valid = false;
            op = new Operation(++j.generation, SystemClock.elapsedRealtime() + 5000);
            j.operation = op; j.refreshPending = true;
        }
        if (!enqueue(() -> {
            try { guard(j, op); inspect(j, op); }
            catch (Exception disconnected) {
                synchronized (lock) { if (owns(j, op)) { j.connected = false; j.route = null; j.mode = ""; j.wifiSsid = ""; } }
            } finally {
                synchronized (lock) {
                    if (j.operation == op) { op.valid = false; j.lastRefresh = SystemClock.elapsedRealtime(); }
                    j.refreshPending = false;
                }
                cleanup(op);
            }
        })) { synchronized (lock) { op.valid = false; j.refreshPending = false; } }
    }

    private boolean freshRoute(Job j) {
        return j.connected && j.route != null && SystemClock.elapsedRealtime() - j.routeVerifiedAt <= 3500;
    }

    private void startConnect(Job j, Operation op) throws Exception {
        if (!autoAvailable(j)) { fail(j, op, "auto_unavailable"); return; }
        inspect(j, op);
        if (j.connected) { finish(j, op, "ready"); return; }
        main.post(() -> {
            if (!current(j, op)) return;
            if (op.p2p != null) op.p2p.close();
            op.p2p = new VehicleP2pConnection(app, main, new VehicleP2pConnection.Listener() {
                @Override public void onConnected(long generation, VehicleP2pConnection.Connection connection) {
                    if (!current(j, op) || generation != op.generation || !j.busy || !j.connecting) return;
                    if (!enqueue(() -> {
                        try { guard(j, op); inspect(j, op); if (!j.connected) throw new IOException("route"); finish(j, op, "ready"); }
                        catch (Exception failure) { op.diagnosticError = diagnosticFailure(failure); fail(j, op, "connection_failed"); }
                    })) fail(j, op, "worker_busy");
                }
                @Override public void onError(long generation, String code) {
                    synchronized (lock) {
                        if (!current(j, op) || generation != op.generation) return;
                        j.connected = false; j.route = null; j.mode = ""; j.wifiSsid = "";
                    }
                    fail(j, op, "permission".equals(code) ? "permission_denied" : "connection_failed");
                }
            });
            op.p2p.begin(j.spec.profile, j.spec.carIp, op.generation,
                () -> current(j, op) && NativeStore.receiptState(j.session) == 1);
        });
    }

    /** 由系统组 owner MAC + client 角色证明 P2P 身份，不要求 DIRECT SSID 可见或相等。 */
    private WifiP2pGroup verifiedGroup(Job j, Operation op) throws Exception {
        // 无 MAC 无法证明组 owner 身份，直接保留精确 SSID 的手动 Network 路由。
        if (!autoAvailable(j)) return null;
        if (!VehicleP2pConnection.hasPermission(app)) return null;
        WifiP2pManager manager = (WifiP2pManager) app.getSystemService(Context.WIFI_P2P_SERVICE);
        if (manager == null) return null;
        CompletableFuture<WifiP2pGroup> answer = new CompletableFuture<>();
        main.post(() -> {
            if (!current(j, op)) { answer.complete(null); return; }
            try {
                if (op.inspection == null) op.inspection = manager.initialize(app, main.getLooper(), () -> {
                    synchronized (lock) {
                        if (current(j, op)) { j.connected = false; j.route = null; j.wifiSsid = ""; }
                        op.inspection = null;
                    }
                });
                if (op.inspection == null) { answer.complete(null); return; }
                manager.requestGroupInfo(op.inspection, group -> {
                    if (!current(j, op) || group == null || group.isGroupOwner() || group.getOwner() == null
                        || !j.spec.profile.p2pMac.equalsIgnoreCase(group.getOwner().deviceAddress)) {
                        answer.complete(null); return;
                    }
                    manager.requestConnectionInfo(op.inspection, info -> {
                        if (!current(j, op) || info == null || !info.groupFormed || info.isGroupOwner
                            || info.groupOwnerAddress == null || !CAR.equals(info.groupOwnerAddress.getHostAddress()))
                            answer.complete(null);
                        else answer.complete(group);
                    });
                });
            } catch (RuntimeException unavailable) { answer.complete(null); }
        });
        return answer.get(2500, TimeUnit.MILLISECONDS);
    }

    private void inspect(Job j, Operation op) throws Exception {
        guard(j, op);
        // 系统查询期间保留上次有期限的快照，完成后原子发布；不能每次轮询先清空，
        // 否则用户看到按钮抖动，或点击恰好落在查询中途被误判为未连接。
        WifiP2pGroup group = nativeHost != null && j.manualRequested ? null : verifiedGroup(j, op);
        guard(j, op);
        Route route = group == null ? wifiRoute(j, op) : p2pRoute(group.getInterface());
        if (route == null && group != null) route = wifiRoute(j, op);
        guard(j, op);
        synchronized (lock) {
            if (!current(j, op)) return;
            j.route = route; j.mode = route == null ? "" : route.mode;
            j.wifiSsid = route == null ? "" : route.ssid;
            j.routeVerifiedAt = SystemClock.elapsedRealtime(); j.connected = route != null;
            if (nativeHost != null && j.busy && ("check".equals(j.operationName) || "connect".equals(j.operationName)))
                log(j, op, route == null ? "route_missing" : "route_verified", route == null ? "info" : "success");
        }
    }

    private ConnectivityManager connectivity() throws IOException {
        ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) throw new IOException("network"); return cm;
    }

    private static boolean nonVpn(NetworkCapabilities caps) {
        return caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
    }

    private static String ssid(WifiInfo info) {
        String s = info == null ? "" : info.getSSID();
        if (s == null || "<unknown ssid>".equalsIgnoreCase(s)) return "";
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
        return s.length() > 200 || s.codePoints().anyMatch(Character::isISOControl) ? "" : s;
    }

    private Route wifiRoute(Job j, Operation op) throws Exception {
        ConnectivityManager cm = connectivity();
        WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
        WifiInfo current = wm == null ? null : wm.getConnectionInfo();
        String visible = ssid(current);
        Route selected = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n); LinkProperties link = cm.getLinkProperties(n);
            if (!nonVpn(c) || !c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || link == null) continue;
            String name = Build.VERSION.SDK_INT >= 29 && c.getTransportInfo() instanceof WifiInfo
                ? ssid((WifiInfo)c.getTransportInfo()) : "";
            if (name.isEmpty() && current != null && j.spec.profile.ssid.equals(visible)) {
                // ROM 隐去 transportInfo 时，当前 WifiInfo 的 IPv4 必须属于同一 Network。
                int ip = current.getIpAddress();
                for (LinkAddress a : link.getLinkAddresses()) {
                    byte[] b = a.getAddress().getAddress();
                    if (b.length == 4 && ip != 0 && ip == ((b[0]&255) | (b[1]&255)<<8 | (b[2]&255)<<16 | (b[3]&255)<<24))
                        name = visible;
                }
            }
            if (!j.spec.profile.ssid.equals(name) || name.isEmpty() || !usable(link)) continue;
            if (selected != null) throw new IOException("ambiguous");
            selected = new Route(n, null, link.getInterfaceName(), "wifi", name);
        }
        return selected;
    }

    private Route p2pRoute(String iface) throws Exception {
        if (iface == null || iface.isEmpty()) return null;
        ConnectivityManager cm = connectivity(); Route selected = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n); LinkProperties link = cm.getLinkProperties(n);
            if (!nonVpn(c) || !c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || link == null
                || !iface.equals(link.getInterfaceName()) || !usable(link)) continue;
            if (selected != null) throw new IOException("ambiguous");
            selected = new Route(n, null, iface, "p2p");
        }
        if (selected != null) return selected;
        InetAddress target = InetAddress.getByName(CAR), source = null;
        // 不公布 P2P Network 的 ROM 只能绑定刚验证的组接口；任何竞争路由/VPN 都拒绝。
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null;
            LinkProperties link = cm.getLinkProperties(n); if (link == null) continue;
            for (LinkAddress a : link.getLinkAddresses()) if (contains(a.getAddress(), a.getPrefixLength(), target)) return null;
            for (RouteInfo r : link.getRoutes()) if (r.matches(target) && r.getDestination().getPrefixLength() >= 16) return null;
        }
        Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
        while (all != null && all.hasMoreElements()) {
            NetworkInterface nic = all.nextElement(); if (!nic.isUp() || nic.isLoopback()) continue;
            for (InterfaceAddress a : nic.getInterfaceAddresses()) {
                if (!contains(a.getAddress(), a.getNetworkPrefixLength(), target)) continue;
                if (!iface.equals(nic.getName())) return null;
                if (a.getNetworkPrefixLength() < 16 || a.getNetworkPrefixLength() > 30 || a.getAddress().equals(target)) continue;
                if (source != null) return null; source = a.getAddress();
            }
        }
        return source == null ? null : new Route(null, source, iface, "p2p");
    }

    private static boolean contains(InetAddress a, int prefix, InetAddress target) {
        return WifiRouteCompatibility.contains(a, prefix, target);
    }

    private static boolean usable(LinkProperties link) throws Exception {
        InetAddress target = InetAddress.getByName(CAR); boolean subnet = false;
        for (LinkAddress a : link.getLinkAddresses()) if (WifiRouteCompatibility.localAddress(
            a.getAddress(), a.getPrefixLength(), target)) subnet = true;
        WifiRouteCompatibility.RouteSelection routes = new WifiRouteCompatibility.RouteSelection();
        for (RouteInfo r : link.getRoutes()) {
            if (!r.matches(target)) continue;
            int p = r.getDestination().getPrefixLength();
            boolean unicast = Build.VERSION.SDK_INT >= 33
                ? r.getType() == RouteInfo.RTN_UNICAST
                : WifiRouteCompatibility.legacyUnicast(r.toString(), r.getDestination().getAddress(),
                    p, r.getGateway(), r.getInterface());
            routes.include(p, WifiRouteCompatibility.safeRoute(target, p, r.getGateway(), unicast));
        }
        return subnet && routes.isSafe();
    }

    private static final class Route {
        final Network network;
        final InetAddress source;
        final String iface, mode, ssid;
        Route(Network n, InetAddress source, String iface, String mode) { this(n, source, iface, mode, ""); }
        Route(Network n, InetAddress source, String iface, String mode, String ssid) {
            network = n; this.source = source; this.iface = iface; this.mode = mode; this.ssid = ssid;
        }
        boolean same(Route other) {
            return other != null && Objects.equals(network, other.network) && Objects.equals(source, other.source)
                && Objects.equals(iface, other.iface) && mode.equals(other.mode);
        }
        Socket socket() throws IOException {
            if (network != null) return network.getSocketFactory().createSocket();
            Socket s = new Socket();
            try { s.bind(new InetSocketAddress(source, 0)); return s; }
            catch (IOException e) { s.close(); throw e; }
        }
    }

    private Network internet(Job j, Operation op) throws Exception {
        ConnectivityManager cm = connectivity(); Network selected = null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n); LinkProperties link = cm.getLinkProperties(n);
            if (!nonVpn(c) || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) || link == null
                || (j.route != null && (n.equals(j.route.network) || Objects.equals(link.getInterfaceName(), j.route.iface)))) continue;
            // 明确优先蜂窝；绝不让无网车机 WiFi 或进程默认/VPN 接管 OSS 出口。
            if (selected == null || c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) selected = n;
        }
        if (selected == null) throw new IOException("internet_unavailable"); return selected;
    }

    private void download(Job j, Operation op) throws Exception {
        // 原包下载只依赖身份和互联网，不能先检查车机连接或触发 P2P 权限。
        guard(j, op);
        Network network;
        try { network = internet(j, op); } catch (Exception unavailable) { fail(j, op, "internet_unavailable"); return; }
        File previous;
        synchronized (lock) {
            if (!current(j, op)) return;
            j.packageReady = false; j.downloadProgress = 0;
            previous = j.directory; j.directory = null; j.zip = null;
        }
        deleteDirectory(previous);
        File directory = File.createTempFile("wallpaper-job-", ".tmp", app.getCacheDir());
        if (!directory.delete() || !directory.mkdir()) throw new IOException("cache");
        synchronized (lock) { if (!current(j, op)) { directory.delete(); return; } j.directory = directory; }
        File candidate = new File(directory, WallpaperActivity.downloadName(j.spec));
        boolean published = false;
        try {
            String url = j.spec.url;
            for (int redirects = 0; redirects <= 4; redirects++) {
                guard(j, op);
                if (!WallpaperActivity.allowedUrl(url)) throw new IOException("url");
                NetworkCapabilities c = connectivity().getNetworkCapabilities(network);
                if (!nonVpn(c) || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) throw new IOException("internet_lost");
                HttpsURLConnection connection = (HttpsURLConnection) network.openConnection(new URL(url), java.net.Proxy.NO_PROXY);
                synchronized (lock) { if (!current(j, op)) { connection.disconnect(); return; } op.download = connection; }
                connection.setInstanceFollowRedirects(false); connection.setConnectTimeout(10000);
                connection.setReadTimeout(15000); connection.setUseCaches(false); connection.setRequestMethod("GET");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("Cookie", ""); connection.setRequestProperty("Authorization", "");
                try {
                    int code = connection.getResponseCode();
                    op.httpStatus = code; op.redirects = redirects;
                    log(j, op, "http_response", "info");
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        String location = connection.getHeaderField("Location"); if (location == null) throw new IOException("redirect");
                        url = new URI(url).resolve(location).toString();
                        if (!WallpaperActivity.allowedUrl(url)) throw new IOException("redirect"); continue;
                    }
                    if (code != 200) throw new IOException("http");
                    String encoding = connection.getHeaderField("Content-Encoding");
                    if (encoding != null && !"identity".equalsIgnoreCase(encoding)) throw new IOException("encoding");
                    long expected = connection.getContentLengthLong();
                    op.fileBytes = j.spec.fileSize > 0 ? j.spec.fileSize : Math.max(0, expected);
                    if (expected > MAX || expected == 0 || (j.spec.fileSize > 0 && expected >= 0 && expected != j.spec.fileSize))
                        throw new IOException("size");
                    try (InputStream in = connection.getInputStream(); FileOutputStream out = new FileOutputStream(candidate)) {
                        synchronized (lock) { if (!current(j, op)) return; op.input = in; }
                        byte[] buffer = new byte[32768]; long count = 0;
                        for (int n; (n = in.read(buffer)) != -1;) {
                            guard(j, op); if (n <= 0 || count + n > MAX || (j.spec.fileSize > 0 && count + n > j.spec.fileSize))
                                throw new IOException("size");
                            out.write(buffer, 0, n); count += n; op.bytes = count;
                            long total = j.spec.fileSize > 0 ? j.spec.fileSize : expected;
                            synchronized (lock) {
                                if (!current(j, op)) throw new IOException("cancelled");
                                j.downloadProgress = total > 0 ? (int)Math.min(99, count * 100 / total) : 0;
                            }
                        }
                        if (count == 0 || (expected > 0 && count != expected)) throw new IOException("size");
                    } finally { op.input = null; }
                    WallpaperActivity.validate(candidate, j.spec, () -> guard(j, op));
                    guard(j, op);
                    synchronized (lock) {
                        if (!current(j, op) || NativeStore.receiptState(j.session) != 1) return;
                        j.zip = candidate; j.packageReady = true; j.downloadProgress = 100; published = true;
                    }
                    finish(j, op, "downloaded"); return;
                } finally { connection.disconnect(); op.download = null; }
            }
            throw new IOException("redirects");
        } finally { if (!published) deleteDirectory(directory); }
    }

    private void apply(Job j, Operation op) throws Exception {
        synchronized (lock) { if (!current(j, op)) return; j.sendProgress = 0; }
        File file = j.zip;
        if (!j.packageReady || file == null) throw new IOException("package");
        op.fileBytes = file.length();
        WallpaperActivity.validate(file, j.spec, () -> guard(j, op));
        inspect(j, op);
        if (!j.connected) { fail(j, op, "not_connected"); return; }
        log(j, op, "route_verified", "success");
        final Route route = j.route;
        Socket socket = route.socket();
        synchronized (lock) { if (!current(j, op)) { socket.close(); return; } op.socket = socket; }
        guard(j, op); socket.connect(new InetSocketAddress(CAR, WallpaperWire.PORT), 7000);
        socket.setSoTimeout(15000); socket.setTcpNoDelay(true);
        log(j, op, "socket_connected", "success");
        inspect(j, op); if (!route.same(j.route)) throw new IOException("route_changed");
        OutputStream guarded = new FilterOutputStream(socket.getOutputStream()) {
            private void beforeWrite() throws IOException {
                guard(j, op);
                // ACK 等待/路由切换后重新核对系统组；每个实际 write 同时重验网络路由与完整身份。
                try {
                    if (SystemClock.elapsedRealtime() - j.routeVerifiedAt > 700) inspect(j, op);
                    if (!route.same(j.route) || !freshRoute(j)) throw new IOException("route_lost");
                    Route live = "wifi".equals(route.mode) ? wifiRoute(j, op) : p2pRoute(route.iface);
                    if (!route.same(live)) throw new IOException("route_lost");
                } catch (Exception invalid) {
                    synchronized (lock) { if (current(j, op)) { j.connected = false; j.route = null; j.wifiSsid = ""; } }
                    throw new IOException("route_lost");
                }
                guard(j, op); op.requestWritten = true;
            }
            @Override public void write(int b) throws IOException { beforeWrite(); out.write(b); }
            @Override public void write(byte[] b, int o, int n) throws IOException { beforeWrite(); out.write(b, o, n); }
            @Override public void flush() throws IOException { beforeWrite(); out.flush(); }
        };
        new WallpaperWire(socket.getInputStream(), guarded).transfer(file, j.spec.wallpaperNum, j.spec.displayWallpaperSet,
            (stage, sent, total) -> {
                guard(j, op);
                synchronized (lock) {
                    if (!current(j, op)) throw new IOException("cancelled");
                    op.bytes = sent; op.fileBytes = total;
                    j.sendProgress = total > 0 ? (int)(sent * 100 / total) : 0;
                    if (stage != WallpaperWire.Stage.SENDING) log(j, op, stage.name().toLowerCase(Locale.ROOT), "info");
                }
            });
        guard(j, op); finish(j, op, "done"); // 只有原协议的 INFO/COMPLETE/VERIFY 三个真实 ACK 后到这里。
    }

    private void finish(Job j, Operation op, String status) {
        synchronized (lock) {
            if (!current(j, op) || NativeStore.receiptState(j.session) != 1) return;
            j.busy = false; j.connecting = false; j.deadline = 0; j.status = status; j.stage = status;
            if ("done".equals(status)) j.transferTerminal = true;
            log(j, op, status, "info"); op.valid = false;
        }
        cleanup(op);
    }

    private void fail(Job j, Operation op, String error) {
        synchronized (lock) {
            if (!owns(j, op)) return;
            j.busy = false; j.connecting = false; j.status = "error"; j.stage = "error"; j.error = error;
            if ("result_unknown".equals(error)) j.transferTerminal = true;
            log(j, op, error, "error"); op.valid = false;
            // 先作废代次再清 IO；重试只接触自己的资源，旧 worker 永远不能发布。
        }
        cleanup(op);
    }

    private void log(Job j, Operation op, String text, String level) {
        // 只接收内部固定标签，不写异常、URL、配对文本、SSID 或身份凭据。
        synchronized (lock) {
            if (!owns(j, op)) return;
            try {
                if (j.logs.size() >= 80) j.logs.removeFirst();
                j.logs.addLast(new JSONObject().put("at", System.currentTimeMillis())
                    .put("text", text.substring(0, Math.min(200, text.length()))).put("level", level));
                if (j.logScope == null) j.logScope = AppLog.application(app, "wallpaper-lan").withRun(j.ticket);
                String transport = "download".equals(j.operationName) ? "https"
                    : "apply".equals(j.operationName) ? ("p2p".equals(j.mode) ? "wifi_direct_tcp" : "lan_tcp")
                    : "prepare".equals(j.operationName) ? "local" : "wifi_direct";
                JSONObject detail = new JSONObject().put("transport", transport)
                    .put("elapsedMs", Math.max(0, SystemClock.elapsedRealtime() - op.startedAt))
                    .put("bytes", op.bytes).put("fileBytes", op.fileBytes).put("attempt", op.generation)
                    .put("httpStatus", op.httpStatus).put("redirects", op.redirects).put("retries", 0)
                    .put("requestWritten", op.requestWritten)
                    .put("timeout", "timeout".equals(text) || "timeout".equals(op.diagnosticError)
                        || SystemClock.elapsedRealtime() >= op.deadline)
                    .put("error", op.diagnosticError);
                AppLog.event(j.logScope, "network", "壁纸传输", text,
                    "error".equals(level) ? "err" : "success".equals(level) ? "ok" : "info", detail.toString());
            } catch (Exception ignored) { }
        }
    }

    private static String diagnosticFailure(Exception failure) {
        if (failure instanceof java.net.SocketTimeoutException) return "timeout";
        if (failure instanceof java.net.ConnectException) return "connect_failed";
        if (failure instanceof javax.net.ssl.SSLException) return "tls_failed";
        if (failure instanceof java.net.UnknownHostException) return "dns_failed";
        if (failure instanceof java.io.EOFException) return "unexpected_eof";
        if (failure instanceof java.net.SocketException) return "socket_failed";
        return failure instanceof IOException ? "io_failed" : "internal_failed";
    }

    private String snapshot(Job j, String ticket) {
        synchronized (lock) {
            try {
                boolean valid = j != null && current(j) && (j.session == null || NativeStore.receiptState(j.session) == 1);
                boolean connected = valid && freshRoute(j);
                JSONArray logs = new JSONArray(); if (j != null) for (JSONObject line : j.logs) logs.put(line);
                return new JSONObject().put("ticket", j == null ? "" : j.ticket)
                    .put("operation", j == null ? "" : j.operationName)
                    .put("status", j == null ? "rejected" : j.status).put("stage", j == null ? "rejected" : j.stage)
                    .put("connecting", valid && j.connecting).put("connected", connected)
                    // 初始化尚未拿到资料时能力未知，不能让页面把 false 永久记成仅手动。
                    .put("autoAvailable", !valid ? false : j.spec == null ? JSONObject.NULL : autoAvailable(j))
                    .put("connectionMode", connected ? j.mode : "").put("wifiSsid", valid ? j.wifiSsid : "")
                    .put("local", j != null && j.local).put("preparationConfirmed", valid && j.preparationConfirmed)
                    .put("packageReady", valid && j.packageReady).put("downloadProgress", j == null ? 0 : j.downloadProgress)
                    .put("fileName", valid && j.spec != null ? j.spec.fileName : "")
                    .put("fileSize", valid && j.packageReady && j.spec != null ? j.spec.fileSize : 0)
                    .put("md5", valid && j.packageReady && j.spec != null ? j.spec.md5 : "")
                    .put("sendProgress", j == null ? 0 : j.sendProgress).put("busy", valid && j.busy)
                    .put("canApply", connected && j.packageReady && !j.busy && (!j.local || j.preparationConfirmed)
                        && (nativeHost == null || !j.transferTerminal))
                    .put("error", j == null ? "invalid_ticket" : j.error).put("logs", logs).toString();
            } catch (Exception impossible) { return "{}"; }
        }
    }

    private static String accepted(String ticket, boolean accepted, String error) {
        try { return new JSONObject().put("ticket", ticket == null ? "" : ticket).put("accepted", accepted).put("error", error).toString(); }
        catch (Exception impossible) { return "{\"ticket\":\"\",\"accepted\":false,\"error\":\"encoding_failed\"}"; }
    }

    private void closeIo(Operation op) {
        if (op == null) return;
        Socket s; InputStream in; HttpsURLConnection download;
        synchronized (lock) { s = op.socket; op.socket = null; in = op.input; op.input = null; download = op.download; op.download = null; }
        if (s != null) try { s.close(); } catch (IOException ignored) { }
        if (download != null) download.disconnect();
        if (in != null) try { in.close(); } catch (IOException ignored) { }
    }

    private void cleanup(Operation op) {
        if (op == null) return;
        // 超时必须能打断串行 worker 的阻塞 IO；独立清理线程不碰下一代资源。
        Thread cleanup = new Thread(() -> {
            closeIo(op);
            VehicleP2pConnection p2p = op.p2p; if (p2p != null) p2p.close();
            main.post(() -> {
                WifiP2pManager.Channel channel = op.inspection; op.inspection = null;
                if (channel != null && Build.VERSION.SDK_INT >= 27) channel.close();
            });
        }, "wallpaper-cleanup");
        cleanup.setDaemon(true); cleanup.start();
    }

    private void cancelJob(Job j) {
        final Operation op;
        synchronized (lock) {
            if (j.cancelled) return;
            if (j.operation != null && j.operation.valid) log(j, j.operation, "cancelled", "info");
            j.cancelled = true; j.connected = false; j.route = null; j.packageReady = false; j.wifiSsid = "";
            op = j.operation; if (op != null) op.valid = false;
            if (active == j) active = null;
        }
        main.removeCallbacks(watch);
        cleanup(op);
        // 文件必须在旧 worker 退出之后删除，不与它的写入竞争；worker 可能已满或已关闭，
        // 不能让这条唯一清理路径被 AbortPolicy 丢掉，否则离开页面后包会一直占着缓存。
        File directory = j.directory;
        j.directory = null; j.zip = null;
        if (!enqueue(() -> deleteDirectory(directory))) deleteInBackground(directory);
    }

    private static void deleteDirectory(File dir) {
        if (dir == null) return;
        File[] files = dir.listFiles(); if (files != null) for (File file : files) file.delete(); dir.delete();
    }

    /** 队列拒绝时的兜底：独立线程删除，避免桥线程做 IO，也不让清理依赖 worker 存活。 */
    private static void deleteInBackground(File dir) {
        if (dir == null) return;
        Thread cleanup = new Thread(() -> deleteDirectory(dir), "wallpaper-cache-cleanup");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    /**
     * 清掉本模块遗留的临时包目录。只处理自己前缀的目录，不碰 WebView、update 等其它缓存；
     * skip 用于保留当前任务正在写入的目录。
     */
    static void sweepStaleLocal(Context context, File skip) {
        File cache = context.getCacheDir();
        File[] dirs = cache == null ? null : cache.listFiles();
        if (dirs == null) return;
        List<File> stale = new ArrayList<>();
        for (File dir : dirs) {
            String name = dir.getName();
            // 三个前缀都是本模块壁纸任务自建的临时目录（含旧原生控件页 wallpaper-lan-），
            // 只扫它们；WebView、update 等其它缓存一律不碰。
            if (!(name.startsWith("wallpaper-local-") || name.startsWith("wallpaper-job-")
                || name.startsWith("wallpaper-lan-"))) continue;
            if (skip != null && dir.getAbsolutePath().equals(skip.getAbsolutePath())) continue;
            stale.add(dir);
        }
        if (stale.isEmpty()) return;
        Thread cleanup = new Thread(() -> {
            for (File dir : stale) deleteDirectory(dir);
        }, "wallpaper-cache-sweep");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    @Override public void close() {
        Job j = active; if (j != null) cancelJob(j);
        closed = true; main.removeCallbacksAndMessages(null); worker.shutdown(); owner.clear();
        // 离开页面时再兜底扫一次，清掉之前进程崩溃或队列拒绝留下的本地包。
        sweepStaleLocal(app, null);
    }
}
