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
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Foreground, user-operated controller transport, separate from the inductive key protocol.
 * identityCurrent must be a thread-safe current UI/lifecycle AND eligibility guard: it must
 * reject demo/shared vehicles, expired accounts, and account/owner/vehicle epoch changes.
 * NativeStore cannot represent demo/shared UI state; its receipt and strong identity checks
 * are additional gates, not substitutes for that supplier. Every send invocation must follow
 * a fresh explicit UI confirmation. Callbacks only report state; they never initiate a write.
 * Listener calls run on this session's actor. No permission, enable, bond, or retry UI is opened.
 */
@SuppressWarnings("deprecation")
final class CouiControllerSession implements AutoCloseable {
    private static final long SCAN_MS = 12_000, CONNECT_MS = 15_000, DISCOVER_MS = 10_000;
    private static final long WRITE_MS = 6_000, GUARD_MS = 250;
    private static final int MAX_DEVICES = 64;
    private final Context app;
    private final NativeStore.Session frame;
    private final BooleanSupplier identityCurrent;
    private final Consumer<JSONObject> listener;
    private final HandlerThread thread = new HandlerThread("coui-controller");
    private final Handler actor;
    private final AppLog.Scope journal;
    private long logSequence, phaseAt = SystemClock.elapsedRealtime();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean sendPending = new AtomicBoolean();
    // close and the final GATT handoff share one admission point; cleanup stays on the actor.
    private final Object authority = new Object();
    private final Map<String, Device> devices = new LinkedHashMap<>();
    // A rename or rescan cannot erase an explicit K2 sighting during this session.
    private final Set<String> excludedAddresses = new HashSet<>();
    private static final Comparator<Device> DEVICE_ORDER = Comparator
        .comparingInt((Device value) -> value.kind == CouiControllerProtocol.DeviceKind.K1 ? 0 : 1)
        .thenComparing(Comparator.comparingInt((Device value) -> value.rssi).reversed())
        .thenComparing(value -> value.address);
    private final List<Choice> choices = new ArrayList<>();
    // All fields below, all scanner calls, and all GATT access belong to actor.
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private ScanCallback scanCallback;
    private BluetoothGatt gatt;
    private Choice selected;
    private boolean leased, sent, scannedK1, automatic;
    private Device preferred;
    private String state = "idle", reason = "", address = "", name = "";
    private long phaseDeadline = Long.MAX_VALUE;

    CouiControllerSession(Context context, NativeStore.Session session,
            BooleanSupplier identityCurrent, Consumer<JSONObject> listener) {
        if (context == null || identityCurrent == null || listener == null) throw new IllegalArgumentException("controller_arguments");
        app = context.getApplicationContext(); frame = session;
        this.identityCurrent = identityCurrent; this.listener = listener;
        AppLog.Scope scope = null;
        try { scope = AppLog.application(app, "controller-ble").withRun(UUID.randomUUID().toString()); }
        catch (RuntimeException ignored) { }
        journal = scope;
        thread.start(); actor = new Handler(thread.getLooper());
        actor.post(() -> { if (identity()) { publish(); actor.postDelayed(watch, GUARD_MS); } });
    }

    void scan() { if (!closed.get()) actor.post(() -> beginScan(false)); }
    /** Full-window discovery and connection only; sending still requires explicit confirmation. */
    void connectAutomatically() { if (!closed.get()) actor.post(() -> beginScan(true)); }
    void connect(String address) { if (!closed.get()) actor.post(() -> beginConnect(address, false)); }
    void select(String serviceUuid, String characteristicUuid) {
        if (!closed.get()) actor.post(() -> choose(serviceUuid, characteristicUuid));
    }
    /** Caller confirms this exact pair of indices for this current identity and selected target. */
    void send(int voltageIndex, int currentIndex) {
        if (closed.get() || !sendPending.compareAndSet(false, true)) return;
        if (!actor.post(() -> beginSend(voltageIndex, currentIndex))) sendPending.set(false);
    }

    private boolean current() {
        try { return !closed.get() && frame != null && frame.accountReady() && frame.vehicleReady()
            && identityCurrent.getAsBoolean() && !closed.get() && NativeStore.receiptState(frame) == 1; }
        catch (RuntimeException unavailable) { return false; }
    }

    private boolean identity() {
        if (closed.get()) return false;
        if (!current()) { retire("stale_session"); return false; }
        try {
            boolean same = NativeStore.sameVehicle(app, frame);
            boolean expired = NativeStore.authFailed(app) || NativeStore.vehicleAuthFailed(app, frame);
            // Strong getters may wait on the store lock; re-read revocation and both epochs.
            if (!current() || !same) { retire("stale_session"); return false; }
            if (expired) { retire("auth_expired"); return false; }
            return true;
        } catch (RuntimeException unavailable) { retire("identity_unavailable"); return false; }
    }

    private boolean connectPermission() {
        return Build.VERSION.SDK_INT < 31
            || app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }
    private boolean scanPermission() {
        return Build.VERSION.SDK_INT >= 31
            ? connectPermission() && app.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            : app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean environment(boolean scanning) {
        if (!identity()) return false;
        try {
            if (!connectPermission() || scanning && !scanPermission()) { fail("permission_required"); return false; }
            BluetoothManager manager = app.getSystemService(BluetoothManager.class);
            adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null) { fail("bluetooth_unavailable"); return false; }
            if (!adapter.isEnabled()) { fail("bluetooth_disabled"); return false; }
            return identity();
        } catch (SecurityException denied) { fail("permission_required"); return false; }
        catch (RuntimeException unavailable) { fail("bluetooth_unavailable"); return false; }
    }

    private boolean reserve() {
        if (!leased) {
            if (!InductiveKeyManager.reserveUserTransport()) { fail("transport_busy"); return false; }
            leased = true;
        }
        if (InductiveKeyManager.transportBusy()) { fail("transport_busy"); return false; }
        return identity();
    }

    private boolean busy() { return state.equals("connecting") || state.equals("discovering") || state.equals("writing"); }
    private void busyResult() { reason = "operation_busy"; publish(); }
    private void phase(String next, String why, long timeout) {
        long now = SystemClock.elapsedRealtime();
        log("state", "operation", "state", "phase", next, "reason", why,
            "durationMs", Math.max(0, now - phaseAt), "timeoutMs", timeout);
        state = next; reason = why; phaseAt = now;
        phaseDeadline = timeout == 0 ? Long.MAX_VALUE : now + timeout;
        publish();
    }

    private void beginScan(boolean automatically) {
        if (!identity()) return;
        // Repeated automatic requests cannot shorten or continually restart a scan window.
        if (busy() || automatically && state.equals("scanning")) { busyResult(); return; }
        if (!stopScan()) { fail("scan_stop_failed"); return; }
        disconnect(); choices.clear(); selected = null; address = ""; name = ""; sent = false;
        devices.clear(); scannedK1 = false; preferred = null; automatic = automatically;
        if (!environment(true) || !reserve()) return;
        try {
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) { fail("scan_unavailable"); return; }
            ScanCallback next = new ScanCallback() {
                @Override public void onScanResult(int type, ScanResult result) {
                    actor.post(() -> scanResult(this, result));
                }
                @Override public void onBatchScanResults(List<ScanResult> results) {
                    if (results == null) return;
                    for (ScanResult result : results) actor.post(() -> scanResult(this, result));
                }
                @Override public void onScanFailed(int errorCode) {
                    actor.post(() -> { if (scanCallback == this && !closed.get()) {
                        log("scan", "phase", "completed", "status", errorCode); fail("scan_failed");
                    } });
                }
            };
            scanCallback = next;
            phase("scanning", "", SCAN_MS);
            if (!identity()) return;
            scanner.startScan(next);
            log("scan", "phase", "accepted", "status", 0);
        } catch (SecurityException denied) { fail("permission_required"); }
        catch (RuntimeException unavailable) { fail("scan_failed"); }
    }

    private void scanResult(ScanCallback source, ScanResult result) {
        if (closed.get() || source != scanCallback || !state.equals("scanning")) return;
        if (!active(true) || result == null) return;
        try {
            BluetoothDevice device = result.getDevice();
            if (device == null) return;
            String cachedName = device.getName();
            String broadcastName = result.getScanRecord() == null ? null : result.getScanRecord().getDeviceName();
            String mac = CouiControllerProtocol.address(device.getAddress());
            if (mac.isEmpty()) return;
            CouiControllerProtocol.DeviceKind kind = CouiControllerProtocol.deviceKind(broadcastName, cachedName);
            if (kind == CouiControllerProtocol.DeviceKind.K2) {
                excludedAddresses.add(mac);
                if (devices.remove(mac) != null) publish();
                return;
            }
            if (excludedAddresses.contains(mac) || kind == CouiControllerProtocol.DeviceKind.UNSUPPORTED) return;
            if (kind == CouiControllerProtocol.DeviceKind.K1) scannedK1 = true;
            String deviceName = CouiControllerProtocol.nameKind(broadcastName) == kind ? broadcastName : cachedName;
            devices.put(mac, new Device(deviceName, mac, result.getRssi(), kind));
            // Keep the best bounded candidates, so a legacy flood cannot hide a later K1.
            if (devices.size() > MAX_DEVICES) {
                List<Device> ranked = rankedDevices();
                devices.remove(ranked.get(ranked.size() - 1).address);
            }
            // Provisional list only. Target selection waits for the full scan; nothing connects.
            publish();
        } catch (SecurityException denied) { fail("permission_required"); }
        catch (RuntimeException unavailable) { fail("scan_failed"); }
    }

    private void beginConnect(String raw, boolean automatically) {
        if (!identity()) return;
        if (busy()) { busyResult(); return; }
        // A scan must finish its entire window before any connection can be confirmed.
        if (state.equals("scanning")) {
            if (active(true)) busyResult();
            return;
        }
        if (!stopScan()) { fail("scan_stop_failed"); return; }
        disconnect(); choices.clear(); selected = null; sent = false; automatic = automatically;
        address = CouiControllerProtocol.address(raw); name = "";
        if (address.isEmpty()) { fail("invalid_address"); return; }
        if (!environment(false) || !reserve()) return;
        try {
            BluetoothDevice device = adapter.getRemoteDevice(address);
            String cachedName = device.getName();
            Device scanned = devices.get(address);
            String scannedName = scanned == null ? null : scanned.name;
            CouiControllerProtocol.DeviceKind kind = CouiControllerProtocol.deviceKind(scannedName, cachedName);
            if (kind == CouiControllerProtocol.DeviceKind.K2) {
                excludedAddresses.add(address); devices.remove(address);
                if (preferred != null && preferred.address.equals(address)) preferred = null;
            }
            if (excludedAddresses.contains(address) || kind == CouiControllerProtocol.DeviceKind.K2
                    || kind == CouiControllerProtocol.DeviceKind.UNSUPPORTED) { fail("unsupported_device"); return; }
            if (kind == CouiControllerProtocol.DeviceKind.CFMOTO && scannedK1) { fail("prefer_k1"); return; }
            name = label(CouiControllerProtocol.nameKind(scannedName) == kind ? scannedName : cachedName);
            phase("connecting", "", CONNECT_MS);
            if (!active(false)) return;
            gatt = device.connectGatt(app, false, callbacks, BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, actor);
            log("connect", "operation", "connectGatt", "phase", "accepted", "status", gatt == null ? -1 : 0);
            if (gatt == null) { fail("connect_failed"); return; }
            active(false);
        } catch (SecurityException denied) { fail("permission_required"); }
        catch (RuntimeException unavailable) { fail("connect_failed"); }
    }

    private final BluetoothGattCallback callbacks = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt value, int status, int next) {
            actor.post(() -> connection(value, status, next));
        }
        @Override public void onServicesDiscovered(BluetoothGatt value, int status) {
            actor.post(() -> discovered(value, status));
        }
        @Override public void onCharacteristicWrite(BluetoothGatt value, BluetoothGattCharacteristic characteristic, int status) {
            actor.post(() -> written(value, characteristic, status));
        }
    };

    private void connection(BluetoothGatt value, int status, int next) {
        if (closed.get() || value != gatt) return;
        log("connection", "operation", "connection", "phase", "received", "status", status,
            "newState", next, "durationMs", Math.max(0, SystemClock.elapsedRealtime() - phaseAt));
        if (!active(false)) return;
        if (status != BluetoothGatt.GATT_SUCCESS || next == BluetoothProfile.STATE_DISCONNECTED) { fail("disconnected"); return; }
        if (next != BluetoothProfile.STATE_CONNECTED || !state.equals("connecting")) return;
        try {
            phase("discovering", "", DISCOVER_MS);
            if (!active(false)) return;
            boolean accepted = value.discoverServices();
            log("services", "operation", "discoverServices", "phase", "accepted", "status", accepted ? 0 : -1);
            if (!accepted) fail("discover_failed");
        } catch (SecurityException denied) { fail("permission_required"); }
        catch (RuntimeException unavailable) { fail("discover_failed"); }
    }

    private void discovered(BluetoothGatt value, int status) {
        if (closed.get() || value != gatt || !state.equals("discovering")) return;
        log("services", "operation", "discoverServices", "phase", "completed", "status", status,
            "durationMs", Math.max(0, SystemClock.elapsedRealtime() - phaseAt));
        if (!active(false)) return;
        if (status != BluetoothGatt.GATT_SUCCESS) { fail("discover_failed"); return; }
        try {
            choices.clear(); selected = null;
            for (BluetoothGattService service : value.getServices()) {
                for (BluetoothGattCharacteristic characteristic : service.getCharacteristics()) {
                    int properties = characteristic.getProperties();
                    if ((properties & (BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0)
                        choices.add(new Choice(service.getUuid(), characteristic));
                }
            }
            log("services", "phase", "observed", "serviceCount", value.getServices().size(),
                "characteristicCount", choices.size());
            if (choices.isEmpty()) { fail(automatic ? "unsupported_characteristic" : "write_unavailable"); return; }
            Choice known = null;
            int matches = 0;
            for (Choice choice : choices) {
                if (choice.service.equals(CouiControllerProtocol.SERVICE) && choice.uuid.equals(CouiControllerProtocol.WRITE)) {
                    known = choice; matches++;
                }
            }
            if (matches == 1) selected = known;
            // Automatic discovery only accepts the uniquely verified B354/B356 endpoint.
            if (automatic && selected == null) { fail("unsupported_characteristic"); return; }
            // Legacy explicit connections retain their manual selection contract.
            phase("ready", selected == null ? "selection_required" : "", 0);
        } catch (SecurityException denied) { fail("permission_required"); }
        catch (RuntimeException unavailable) { fail("discover_failed"); }
    }

    private void choose(String service, String characteristic) {
        if (!identity()) return;
        if (!state.equals("ready") && !state.equals("done")) { busyResult(); return; }
        if (!active(false)) return;
        UUID serviceId = CouiControllerProtocol.uuid(service), characteristicId = CouiControllerProtocol.uuid(characteristic);
        selected = null;
        int matches = 0;
        for (Choice choice : choices) {
            if (choice.service.equals(serviceId) && choice.uuid.equals(characteristicId)) { selected = choice; matches++; }
        }
        if (matches != 1) selected = null;
        phase("ready", selected == null ? "selection_unavailable" : "", 0);
    }

    private void beginSend(int voltageIndex, int currentIndex) {
        if (!identity()) { sendPending.set(false); return; }
        if (!state.equals("ready") && !state.equals("done")) {
            sendPending.set(false); reason = "not_ready"; publish(); return;
        }
        byte[] command = CouiControllerProtocol.command(voltageIndex, currentIndex);
        if (command == null || selected == null) {
            sendPending.set(false); reason = command == null ? "invalid_preset" : "selection_required"; publish(); return;
        }
        if (!active(false)) return;
        sent = false;
        phase("writing", "", WRITE_MS);
        try {
            if (!active(false)) return;
            final Choice target = selected;
            final BluetoothGatt transport = gatt;
            // Store identity is stable across final admission and the short platform handoff.
            boolean owned = NativeStore.withVehicle(app, frame, () -> {
                if (!active(false)) return;
                synchronized (authority) {
                    if (!current() || SystemClock.elapsedRealtime() >= phaseDeadline) return;
                    int accepted;
                    if (Build.VERSION.SDK_INT >= 33) {
                        accepted = transport.writeCharacteristic(target.characteristic, command.clone(), target.mode);
                    } else {
                        target.characteristic.setWriteType(target.mode);
                        if (!target.characteristic.setValue(command.clone())) { fail("write_failed"); return; }
                        if (!current() || SystemClock.elapsedRealtime() >= phaseDeadline) return;
                        accepted = transport.writeCharacteristic(target.characteristic) ? 0 : -1;
                    }
                    log("write", "operation", "writeCharacteristic", "phase", "accepted", "status", accepted,
                        "bytes", command.length, "writeType", target.mode);
                    if (accepted == 0) sent = true;
                    else fail("write_failed");
                }
            });
            if (!owned) { retire("stale_session"); return; }
            if (closed.get()) return;
            if (!current()) { retire("stale_session"); return; }
            if (state.equals("writing")) {
                if (!sent) { fail("write_not_sent"); return; }
                publish(); // accepted by Android only; wait for this GATT write receipt.
            }
        } catch (SecurityException denied) { fail("permission_required"); }
        catch (RuntimeException unavailable) { fail("write_failed"); }
    }

    private void written(BluetoothGatt value, BluetoothGattCharacteristic characteristic, int status) {
        if (closed.get() || value != gatt || selected == null || characteristic != selected.characteristic
                || !state.equals("writing") || !sent) return;
        log("write", "operation", "writeCharacteristic", "phase", "completed", "status", status,
            "durationMs", Math.max(0, SystemClock.elapsedRealtime() - phaseAt));
        if (!active(false)) return;
        sendPending.set(false);
        if (status != BluetoothGatt.GATT_SUCCESS) { fail("write_failed"); return; }
        // No vehicle readback exists for this protocol. GATT success is not vehicle success.
        phase("done", "gatt_only", 0);
    }

    private boolean active(boolean scanning) {
        if (!identity()) return false;
        try {
            if (!connectPermission() || scanning && !scanPermission()) { fail("permission_required"); return false; }
            if (adapter == null || !adapter.isEnabled()) { fail("bluetooth_disabled"); return false; }
            if (!leased || InductiveKeyManager.transportBusy()) { fail("transport_busy"); return false; }
            if (SystemClock.elapsedRealtime() >= phaseDeadline) { expire(); return false; }
            return current();
        } catch (SecurityException denied) { fail("permission_required"); return false; }
        catch (RuntimeException unavailable) { fail("bluetooth_unavailable"); return false; }
    }

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (!identity()) return;
            if (leased) active(state.equals("scanning"));
            if (!closed.get()) actor.postDelayed(this, GUARD_MS);
        }
    };

    private void expire() {
        if (state.equals("scanning")) {
            if (!stopScan()) { fail("scan_stop_failed"); return; }
            // Select only after the complete 12-second window and a successful scanner stop.
            List<Device> ranked = rankedDevices();
            preferred = ranked.isEmpty() || scannedK1 && ranked.get(0).kind != CouiControllerProtocol.DeviceKind.K1
                ? null : ranked.get(0);
            if (!automatic) { release(); phase("idle", "scan_complete", 0); return; }
            if (preferred == null) { fail("no_devices"); return; }
            // Keep the lease across the handoff; beginConnect rechecks identity and eligibility.
            phase("idle", "scan_complete", 0);
            beginConnect(preferred.address, true);
        } else fail(state + "_timeout");
    }

    private boolean stopScan() {
        BluetoothLeScanner held = scanner;
        ScanCallback callback = scanCallback;
        scanner = null; scanCallback = null;
        if (held == null || callback == null) return true;
        try { held.stopScan(callback); return true; }
        catch (RuntimeException unavailable) { return false; }
    }
    private void disconnect() {
        BluetoothGatt held = gatt; gatt = null;
        if (held != null) {
            try { held.disconnect(); log("disconnect", "operation", "disconnect", "phase", "accepted", "status", 0); }
            catch (RuntimeException ignored) { log("disconnect", "phase", "rejected", "status", -1); }
            try { held.close(); log("close", "operation", "close", "phase", "completed", "status", 0); }
            catch (RuntimeException ignored) { log("close", "phase", "rejected", "status", -1); }
        }
    }
    private void release() {
        if (leased) { leased = false; InductiveKeyManager.releaseUserTransport(); }
    }
    private void fail(String why) {
        if (closed.get()) return;
        stopScan(); disconnect(); release(); sendPending.set(false); automatic = false;
        phase("error", why, 0);
    }
    private void retire(String why) {
        if (closed.get()) return;
        state = "error"; reason = why; publish(); close();
    }

    @Override public void close() {
        synchronized (authority) {
            if (!closed.compareAndSet(false, true)) return;
        }
        actor.post(() -> {
            try { actor.removeCallbacks(watch); stopScan(); disconnect(); }
            finally { release(); selected = null; choices.clear(); sendPending.set(false); thread.quitSafely(); }
        });
    }

    /** Do not pass address/name/UUID/indices/command bytes or Throwable text to this boundary. */
    private void log(String event, Object... values) {
        try {
            JSONObject raw = new JSONObject();
            for (int i = 0; i + 1 < values.length; i += 2) raw.put((String) values[i], values[i + 1]);
            JSONObject metadata = BleLogMetadata.project(raw).put("seq", ++logSequence).put("retryCount", 0);
            AppLog.event(journal, "background", "Controller BLE", event,
                BleLogMetadata.level(event, metadata), metadata.toString());
        } catch (Exception ignored) { }
    }

    private void publish() {
        if (closed.get()) return;
        try {
            JSONArray found = new JSONArray(), writable = new JSONArray();
            for (Device device : rankedDevices()) found.put(new JSONObject().put("name", device.name)
                .put("address", device.address).put("rssi", device.rssi));
            for (Choice choice : choices) writable.put(new JSONObject().put("service", choice.service.toString())
                .put("uuid", choice.uuid.toString()).put("write", choice.write).put("noResponse", choice.noResponse));
            JSONObject value = new JSONObject().put("state", state).put("reason", reason)
                .put("devices", found).put("characteristics", writable).put("address", address).put("name", name)
                .put("preferredAddress", preferred == null ? "" : preferred.address)
                .put("preferredName", preferred == null ? "" : preferred.name)
                .put("service", selected == null ? "" : selected.service.toString())
                .put("characteristic", selected == null ? "" : selected.uuid.toString())
                .put("writeMode", selected == null ? "" : selected.noResponse ? "no_response" : "default")
                .put("sent", sent).put("vehicleActionConfirmed", false);
            if (!closed.get()) listener.accept(value);
        } catch (Exception unavailable) { close(); }
    }

    private List<Device> rankedDevices() {
        List<Device> ranked = new ArrayList<>(devices.values());
        ranked.sort(DEVICE_ORDER);
        return ranked;
    }

    private static String label(String raw) { return raw == null ? "" : raw.substring(0, Math.min(raw.length(), 128)); }
    private static final class Device {
        final String name, address;
        final int rssi;
        final CouiControllerProtocol.DeviceKind kind;
        Device(String name, String address, int rssi, CouiControllerProtocol.DeviceKind kind) {
            this.name = label(name); this.address = address; this.rssi = rssi; this.kind = kind;
        }
    }
    private static final class Choice {
        final UUID service, uuid;
        final BluetoothGattCharacteristic characteristic;
        final boolean write, noResponse;
        final int mode;
        Choice(UUID service, BluetoothGattCharacteristic characteristic) {
            this.service = service; this.characteristic = characteristic; uuid = characteristic.getUuid();
            int properties = characteristic.getProperties();
            write = (properties & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0;
            noResponse = (properties & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0;
            mode = noResponse ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
        }
    }
}
