package io.github.lswlc33.zeehowebnext;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** AE4 单次原始写入。与感应钥匙协议分离，不认证、不配对、不订阅，也不重发。 */
@SuppressWarnings("deprecation")
final class Ae4ControllerWrite implements AutoCloseable {
    private static final UUID SERVICE = UUID.fromString("0000B354-D6D8-C7EC-BDF0-EAB1BFC6BCBC");
    private static final UUID WRITE = UUID.fromString("0000B356-D6D8-C7EC-BDF0-EAB1BFC6BCBC");
    private static final String BASE_HEX = "6AA5007057457776656E";
    private static final String[] VOLTAGE = {"01", "02", "03"};
    private static final String[] CURRENT = {"01", "02", "03", "04", "05", "06", "07", "08", "0F"};
    private static final long INITIALIZE_MS = 5_000, CONNECT_MS = 15_000, DISCOVER_MS = 10_000;
    // UI 初始化 ≤5s、首页核验 ≤26s；总任务 ≤61s。actor 每250ms判超时，GET 在 IO 独立自然退出。
    private static final long WRITE_MS = 6_000, VERIFY_MS = 26_000, TOTAL_MS = 61_000, GUARD_MS = 250;
    // 单次 GET 尚未退出时拒绝新核验，超时/取消不能堆积后台网络或复活迟到写入。
    private static final Object HOME_IO_LOCK = new Object();
    private static boolean homeReadBusy;

    final String ticket = UUID.randomUUID().toString();
    final WallpaperTransferJobs.FrozenNavigation navigation;
    private final Context app;
    private final WeakReference<MainActivity> owner;
    private final NativeStore.Session session;
    private final String address;
    private final byte[] command;
    private final HandlerThread thread;
    private final Handler actor;
    private final Object finishLock = new Object();
    private final long deadline = SystemClock.elapsedRealtime() + TOTAL_MS;
    private volatile boolean revoked, terminal, released;
    private volatile String cancelReason = "cancelled";
    private volatile String projection;
    // 以下仅由专属 actor 持有；API26 起 connectGatt 明确指定同一回调 Handler。
    private BluetoothAdapter adapter;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic write;
    private String state = "initializing";
    private long phaseDeadline = SystemClock.elapsedRealtime() + INITIALIZE_MS;
    private boolean started, vehicleVerified;
    private ExecutorService homeIo;
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (terminal) return;
            if (!lightGuard()) return;
            try {
                if (adapter != null && !adapter.isEnabled()) { finish(false, "error", "bluetooth_disabled"); return; }
            } catch (SecurityException denied) { finish(false, "error", "permission_required"); return; }
            catch (RuntimeException unavailable) { finish(false, "error", "bluetooth_unavailable"); return; }
            actor.postDelayed(this, GUARD_MS);
        }
    };

    /** 页面不能提供 HEX：仅解析两个数值索引，所有 13 个字节都来自原生静态表。 */
    static byte[] command(String json) {
        if (json == null || json.length() > 128) return null;
        try {
            JSONTokener input = new JSONTokener(json);
            Object value = input.nextValue();
            if (!(value instanceof JSONObject) || input.nextClean() != 0) return null;
            JSONObject request = (JSONObject) value;
            if (request.length() != 2 || !request.has("voltageIndex") || !request.has("currentIndex")) return null;
            int voltage = index(request.opt("voltageIndex"), VOLTAGE.length);
            int current = index(request.opt("currentIndex"), CURRENT.length);
            if (voltage < 0 || current < 0) return null;
            String hex = BASE_HEX + VOLTAGE[voltage] + CURRENT[current] + "39";
            byte[] bytes = new byte[13];
            for (int i = 0; i < bytes.length; i++)
                bytes[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            return bytes;
        } catch (Exception invalid) { return null; }
    }

    private static int index(Object value, int limit) {
        if (!(value instanceof Number)) return -1;
        double number = ((Number) value).doubleValue();
        return Double.isFinite(number) && number >= 0 && number < limit && number == Math.floor(number)
            ? (int) number : -1;
    }

    static String address(String raw) {
        return raw != null && raw.matches("[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}")
            ? raw.toUpperCase(Locale.ROOT) : "";
    }

    static String result(boolean ok, String ticket, String state, String reason) {
        try {
            return new JSONObject().put("ok", ok).put("ticket", ticket == null ? "" : ticket)
                .put("state", state).put("reason", reason).put("acknowledgement", "gatt_only")
                .put("vehicleActionConfirmed", false).toString();
        } catch (Exception impossible) {
            return "{\"ok\":false,\"ticket\":\"\",\"state\":\"error\",\"reason\":\"unavailable\",\"acknowledgement\":\"gatt_only\",\"vehicleActionConfirmed\":false}";
        }
    }

    Ae4ControllerWrite(MainActivity host, WallpaperTransferJobs.FrozenNavigation navigation,
            NativeStore.Session session, String address, byte[] command) {
        this.navigation = navigation; this.session = session; this.address = address;
        this.command = command.clone(); app = host.getApplicationContext(); owner = new WeakReference<>(host);
        projection = result(true, ticket, state, "");
        thread = new HandlerThread("ae4-controller-write");
        thread.start();
        actor = new Handler(thread.getLooper());
        actor.postDelayed(() -> { if (!started) finish(false, "error", "initializing_timeout"); }, INITIALIZE_MS);
    }

    // MainActivity 先在 UI 线程核验实际 WebView 文档 URL，再由 actor/IO 核验车辆，最后连接。
    void start() {
        actor.post(() -> {
            if (started || terminal) return;
            started = true;
            actor.post(watch);
            verifyVehicle();
        });
    }

    boolean isReleased() { return released; }
    void identityChanged() { if (NativeStore.receiptState(session) != 1) close("stale_session"); }
    private boolean holder(String navId, String heldTicket) {
        return navigation.id.equals(navId) && ticket.equals(heldTicket);
    }

    String poll(String navId, String heldTicket) {
        if (!holder(navId, heldTicket)) return result(false, "", "stale_session", "stale_ticket");
        MainActivity host = owner.get();
        if (host == null || !host.ae4ControllerDocumentCurrent(navigation)) {
            close("stale_navigation"); return result(false, ticket, "stale_session", "stale_navigation");
        }
        if (NativeStore.receiptState(session) != 1) {
            close("stale_session"); return result(false, ticket, "stale_session", "stale_session");
        }
        return revoked && !terminal ? result(false, ticket, "cancelled", cancelReason) : projection;
    }

    String cancel(String navId, String heldTicket) {
        if (!holder(navId, heldTicket)) return result(false, "", "stale_session", "stale_ticket");
        MainActivity host = owner.get();
        if (host == null || !host.ae4ControllerDocumentCurrent(navigation)) {
            close("stale_navigation"); return result(false, ticket, "stale_session", "stale_navigation");
        }
        if (NativeStore.receiptState(session) != 1) {
            close("stale_session"); return result(false, ticket, "stale_session", "stale_session");
        }
        close("cancelled");
        return terminal ? projection : result(false, ticket, "cancelled", "cancelled");
    }

    @Override public void close() { close("cancelled"); }
    void close(String reason) {
        synchronized (finishLock) {
            if (terminal || revoked) return;
            cancelReason = reason; revoked = true;
        }
        actor.post(() -> finish(false, "cancelled", cancelReason));
    }

    private boolean lightGuard() {
        if (terminal) return false;
        if (revoked) { finish(false, "cancelled", cancelReason); return false; }
        MainActivity host = owner.get();
        if (host == null || !host.ae4ControllerDocumentCurrent(navigation)) {
            finish(false, "stale_session", "stale_navigation"); return false;
        }
        if (NativeStore.receiptState(session) != 1) {
            finish(false, "stale_session", "stale_session"); return false;
        }
        try {
            if (!permission()) { finish(false, "error", "permission_required"); return false; }
        } catch (RuntimeException unavailable) { finish(false, "error", "permission_required"); return false; }
        long now = SystemClock.elapsedRealtime();
        if (now >= deadline || now >= phaseDeadline) {
            finish(false, "error", state + "_timeout"); return false;
        }
        return true;
    }

    /** 每个 GATT 阶段都同时核验发布回执与当前合法车辆路由；桥线程不读 prefs/业务锁。 */
    private boolean guard() {
        if (!lightGuard()) return false;
        NativeStore.Session receipt = NativeStore.receiptSnapshot();
        NativeStore.Session selected = NativeStore.vehicleSession(app, session.vin);
        if (!sameSession(session, receipt) || !sameSession(session, selected)) {
            finish(false, "stale_session", "stale_session"); return false;
        }
        // 路由 getter 可等待身份锁：出来后再次核验，期间取消/导航/A->B->A 都不能续写。
        if (!lightGuard()) return false;
        if (InductiveKeyManager.transportBusy()) { finish(false, "error", "transport_busy"); return false; }
        if (adapter != null && !adapter.isEnabled()) { finish(false, "error", "bluetooth_disabled"); return false; }
        return lightGuard();
    }

    private static boolean sameSession(NativeStore.Session captured, NativeStore.Session current) {
        return current != null && current.vehicleReady() && captured.vehicleReady()
            && captured.epoch == current.epoch && captured.vehicleEpoch == current.vehicleEpoch
            && captured.accountId.equals(current.accountId) && captured.token.equals(current.token)
            && captured.uid.equals(current.uid) && captured.vin.equals(current.vin)
            && captured.vehicleAccountId.equals(current.vehicleAccountId)
            && captured.vehicleToken.equals(current.vehicleToken) && captured.vehicleUid.equals(current.vehicleUid);
    }

    private boolean permission() {
        return Build.VERSION.SDK_INT < 31
            || app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private void phase(String next, long timeout) {
        state = next; phaseDeadline = SystemClock.elapsedRealtime() + timeout;
        // 首页核验复用网页已接受的 initializing 回执；内部阶段仍独立计时。
        projection = result(true, ticket, "verifying".equals(state) ? "initializing" : state, "");
    }

    private void verifyVehicle() {
        try {
            if (!guard()) return;
            ApiClient.VehicleHomeSnapshot cached = ApiClient.cachedVehicleHome(session);
            if (cached != null) { acceptVehicle(cached); return; }
            synchronized (HOME_IO_LOCK) {
                if (homeReadBusy) { finish(false, "error", "vehicle_verify_busy"); return; }
                homeReadBusy = true;
            }
            phase("verifying", VERIFY_MS);
            try {
                homeIo = Executors.newSingleThreadExecutor();
                homeIo.execute(() -> {
                    ApiClient.VehicleHomeSnapshot confirmed = null;
                    try {
                        if (!revoked && !terminal && NativeStore.receiptState(session) == 1) {
                            ApiClient api = new ApiClient(session.vehicleToken,
                                ApiClient.accountScope(app, session, "ae4-controller", ticket, true));
                            confirmed = ApiClient.confirmedVehicleHome(session, api.vehicleHome(session.vin));
                        }
                    } catch (RuntimeException unavailable) { /* 未核实的首页绝不允许连接。 */ }
                    finally { synchronized (HOME_IO_LOCK) { homeReadBusy = false; } }
                    final ApiClient.VehicleHomeSnapshot home = confirmed;
                    actor.post(() -> acceptVehicle(home));
                });
            } catch (RuntimeException unavailable) {
                synchronized (HOME_IO_LOCK) { homeReadBusy = false; }
                finish(false, "error", "vehicle_verify_failed");
            }
        } catch (RuntimeException unavailable) { finish(false, "error", "vehicle_verify_failed"); }
    }

    private void acceptVehicle(ApiClient.VehicleHomeSnapshot home) {
        try {
            if (!guard()) return;
            if (home == null || !sameSession(session, home.session) || !session.vin.equals(home.vin)) {
                finish(false, "error", "vehicle_verify_failed"); return;
            }
            // 仅忽略大小写/空白，保留 +；不以 AE4 前缀或去掉 + 的别名放行。
            String model = home.model.toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
            if (!"AE4MAX2+".equals(model) && !"AE4SE+".equals(model)) {
                finish(false, "error", "unsupported_model"); return;
            }
            String nativeAddress = address(home.bluetoothAddress);
            if (nativeAddress.isEmpty() || !address.equals(nativeAddress)) {
                finish(false, "error", "vehicle_address_mismatch"); return;
            }
            vehicleVerified = true;
            connect();
        } catch (RuntimeException unavailable) { finish(false, "error", "vehicle_verify_failed"); }
    }

    private void connect() {
        try {
            if (!vehicleVerified) { finish(false, "error", "vehicle_verify_failed"); return; }
            if (!guard()) return;
            BluetoothManager manager = app.getSystemService(BluetoothManager.class);
            adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null) { finish(false, "error", "bluetooth_unavailable"); return; }
            if (!guard()) return;
            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (!guard()) return;
            phase("connecting", CONNECT_MS);
            if (!guard()) return;
            // 当前车况提供的固定 MAC；不扫描、不自动启用、不读 bond、更不发系统配对请求。
            gatt = device.connectGatt(app, false, callbacks, BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, actor);
            if (gatt == null) finish(false, "error", "connect_failed");
            else guard();
        } catch (SecurityException denied) { finish(false, "error", "permission_required"); }
        catch (RuntimeException unavailable) { finish(false, "error", "connect_failed"); }
    }

    private final BluetoothGattCallback callbacks = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt callbackGatt, int status, int newState) {
            if (terminal || callbackGatt != gatt) return;
            try {
                if (!guard()) return;
                if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    finish(false, "error", "connect_failed"); return;
                }
                if (newState != BluetoothProfile.STATE_CONNECTED || !"connecting".equals(state)) return;
                phase("discovering", DISCOVER_MS);
                if (!guard()) return;
                if (!gatt.discoverServices()) finish(false, "error", "discover_failed");
            } catch (SecurityException denied) { finish(false, "error", "permission_required"); }
            catch (RuntimeException unavailable) { finish(false, "error", "discover_failed"); }
        }

        @Override public void onServicesDiscovered(BluetoothGatt callbackGatt, int status) {
            if (terminal || callbackGatt != gatt || !"discovering".equals(state)) return;
            try {
                if (!guard()) return;
                if (status != BluetoothGatt.GATT_SUCCESS) { finish(false, "error", "discover_failed"); return; }
                BluetoothGattService service = gatt.getService(SERVICE);
                write = service == null ? null : service.getCharacteristic(WRITE);
                if (write == null || (write.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) == 0) {
                    finish(false, "error", "write_unavailable"); return;
                }
                if (!guard()) return;
                phase("writing", WRITE_MS);
                if (!guard()) return;
                int accepted;
                if (Build.VERSION.SDK_INT >= 33) {
                    // 13 bytes 小于默认 ATT 有效载荷，不协商 MTU、不分片、不套 AB-CD 帧。
                    accepted = gatt.writeCharacteristic(write, command.clone(), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                } else {
                    write.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                    if (!write.setValue(command.clone())) { finish(false, "error", "write_failed"); return; }
                    if (!guard()) return;
                    accepted = gatt.writeCharacteristic(write) ? 0 : -1;
                }
                if (accepted != 0) finish(false, "error", "write_failed");
                else guard(); // 入栈不是成功；只等待这一次 B356 的 GATT 写回执。
            } catch (SecurityException denied) { finish(false, "error", "permission_required"); }
            catch (RuntimeException unavailable) { finish(false, "error", "write_failed"); }
        }

        @Override public void onCharacteristicWrite(BluetoothGatt callbackGatt, BluetoothGattCharacteristic characteristic, int status) {
            if (terminal || callbackGatt != gatt || characteristic != write || !"writing".equals(state)) return;
            try {
                if (!guard()) return;
                finish(status == BluetoothGatt.GATT_SUCCESS, status == BluetoothGatt.GATT_SUCCESS ? "done" : "error",
                    status == BluetoothGatt.GATT_SUCCESS ? "" : "write_failed");
            } catch (SecurityException denied) { finish(false, "error", "permission_required"); }
            catch (RuntimeException unavailable) { finish(false, "error", "write_failed"); }
        }
    };

    private void finish(boolean ok, String finalState, String reason) {
        synchronized (finishLock) {
            if (terminal) return;
            if (revoked) { ok = false; finalState = "cancelled"; reason = cancelReason; }
            terminal = true; revoked = true;
            projection = result(ok, ticket, finalState, reason);
        }
        actor.removeCallbacksAndMessages(null); // 专属 actor；没有其它会话的工作可被误删。
        if (homeIo != null) homeIo.shutdown(); // 不把 HttpURLConnection 中断误当退出；实际退出才释放 HOME_IO_LOCK。
        BluetoothGatt ended = gatt; gatt = null; write = null;
        try {
            if (ended != null) {
                try { ended.disconnect(); } catch (RuntimeException ignored) { }
                try { ended.close(); } catch (RuntimeException ignored) { }
            }
        } finally {
            Arrays.fill(command, (byte) 0);
            try { InductiveKeyManager.releaseUserTransport(); }
            finally { released = true; thread.quitSafely(); }
        }
    }
}
