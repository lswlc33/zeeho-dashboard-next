package io.github.lswlc33.zeehowebnext;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

// 调用入口由 UI 的同一个 Handler 线程串行执行；这里只观察链路，不实现车辆协议。
final class InductiveGatt implements AutoCloseable {
    interface Listener {
        void update(String state, int bondState, Integer rssi, List<String> services, String error);
    }

    interface RadioListener {
        void sample(long generation, int role, int rssi, int status);
    }

    private static final UUID BLE1 = UUID.fromString("0000B354-D6D8-C7EC-BDF0-EAB1BFC6BCBC");
    private static final UUID BLE2 = UUID.fromString("0000B555-D6D8-C7EC-BDF0-EAB1BFC6BCBC");
    private static final long CONNECT_TIMEOUT_MS = 15_000;
    private static final long PAIR_TIMEOUT_MS = 30_000;
    private static final long GUARD_INTERVAL_MS = 1_000;
    private static final long RSSI_TIMEOUT_MS = 5_000;

    private final Context context;
    private final Handler handler;
    private final BooleanSupplier active;
    private final Listener listener;
    private final InductiveDiagnostics.Trace diagnostics;
    private RadioListener radioListener;
    private long generation;
    private Run current;
    private boolean closed;

    private static final class Run {
        final long generation;
        final String address;
        final int role;
        BluetoothAdapter adapter;
        BluetoothDevice device;
        BluetoothGatt gatt;
        BroadcastReceiver receiver;
        boolean registered;
        boolean released;
        boolean connected;
        boolean discovering;
        boolean supported;
        boolean pairing;
        boolean rssiPending;
        int bondState = BluetoothDevice.BOND_NONE;
        Integer rssi;
        List<String> services = Collections.emptyList();
        String state = "connecting_protocol_pending";
        String error;
        Runnable connectTimeout;
        Runnable pairTimeout;
        Runnable rssiTimeout;
        Runnable guard;

        Run(long generation, String address, int role) {
            this.generation = generation;
            this.address = address;
            this.role = role;
        }
    }

    InductiveGatt(Context c, Handler handler, BooleanSupplier active, Listener listener) {
        this(c, handler, active, listener, null);
    }

    InductiveGatt(Context c, Handler handler, BooleanSupplier active, Listener listener,
            InductiveDiagnostics.Trace diagnostics) {
        Context app = Objects.requireNonNull(c).getApplicationContext();
        this.context = app == null ? c : app;
        this.handler = Objects.requireNonNull(handler);
        this.active = Objects.requireNonNull(active);
        this.listener = Objects.requireNonNull(listener);
        this.diagnostics = diagnostics;
    }

    void setRadioListener(RadioListener listener) {
        radioListener = listener;
    }

    void readRssi() {
        Run run = current;
        if (run == null || !run.connected || !run.supported || run.gatt == null || !live(run, run.gatt)) return;
        if (!environment(run) || run.rssiPending) return;
        try {
            run.rssiPending = true;
            run.rssiTimeout = () -> {
                if (live(run, run.gatt) && run.rssiPending) {
                    log(run, "gatt_timeout", "operation", "readRemoteRssi", "timeoutMs", RSSI_TIMEOUT_MS);
                    finish(run, "error", "rssi_timeout");
                }
            };
            later(run, run.rssiTimeout, RSSI_TIMEOUT_MS);
            boolean accepted = run.gatt.readRemoteRssi();
            log(run, "gatt_call_result", "operation", "readRemoteRssi", "accepted", accepted);
            if (!accepted) {
                clearRssiStage(run);
                finish(run, "error", "rssi_read_failed");
            }
        } catch (SecurityException denied) {
            finish(run, "error", "bluetooth_permission_denied");
        } catch (RuntimeException failed) {
            finish(run, "error", "bluetooth_operation_failed");
        }
    }

    private void log(Run run, String kind, Object... fields) {
        if (diagnostics == null) return;
        Object[] scoped = new Object[fields.length + 4];
        scoped[0] = "role"; scoped[1] = run == null ? 0 : run.role;
        scoped[2] = "generation"; scoped[3] = run == null ? generation : run.generation;
        System.arraycopy(fields, 0, scoped, 4, fields.length);
        diagnostics.event(kind, scoped);
    }

    // role 1 / 2 只选择已知服务 UUID，不代表 MAC 身份、密钥或认证结果。
    static boolean supportedService(UUID uuid, int role) {
        return role == 1 ? BLE1.equals(uuid) : role == 2 && BLE2.equals(uuid);
    }

    void connect(String mac, int role) {
        cancel();
        if (closed || !isActive()) return;
        String address = mac == null ? "" : mac.trim().toUpperCase(Locale.ROOT);
        Run run = new Run(generation, address, role);
        current = run;
        log(run, "gatt_connect_request", "operation", "connectGatt", "autoConnect", false,
            "transportLe", true, "timeoutMs", CONNECT_TIMEOUT_MS, "permission", permissions());
        if (role != 1 && role != 2) {
            finish(run, "error", "unsupported_role");
            return;
        }
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            finish(run, "error", "invalid_bluetooth_address");
            return;
        }
        try {
            if (!permissions()) {
                finish(run, "error", "bluetooth_permission_denied");
                return;
            }
            BluetoothManager manager = context.getSystemService(BluetoothManager.class);
            run.adapter = manager == null ? null : manager.getAdapter();
            if (!environment(run)) return;
            run.device = run.adapter.getRemoteDevice(address);
            run.bondState = run.device.getBondState();
            log(run, "bond_observed", "bondState", run.bondState, "source", "before");
            register(run);
            run.connectTimeout = () -> {
                log(run, "gatt_timeout", "operation", "connectGatt", "timeoutMs", CONNECT_TIMEOUT_MS);
                if (live(run, run.gatt) && environment(run))
                    finish(run, "error", "gatt_connection_timeout");
            };
            run.guard = () -> {
                if (live(run, run.gatt) && environment(run))
                    later(run, run.guard, GUARD_INTERVAL_MS);
            };
            later(run, run.connectTimeout, CONNECT_TIMEOUT_MS);
            later(run, run.guard, GUARD_INTERVAL_MS);
            publish(run, "connecting_protocol_pending", null);
            if (!live(run, null) || !environment(run)) return;
            // 不扫描、不自动启用蓝牙，也不使用 autoConnect 去维持已失效的会话。
            run.gatt = run.device.connectGatt(context, false, callback(run), BluetoothDevice.TRANSPORT_LE);
            log(run, "gatt_call_result", "operation", "connectGatt", "available", run.gatt != null);
            if (run.gatt == null) finish(run, "error", "gatt_connection_unavailable");
        } catch (SecurityException e) {
            log(run, "gatt_exception", "operation", "connectGatt", "type", "SecurityException");
            finish(run, "error", "bluetooth_permission_denied");
        } catch (RuntimeException e) {
            log(run, "gatt_exception", "operation", "connectGatt", "type", "RuntimeException");
            // 异常消息可能包含地址；只向上层暴露稳定错误码。
            finish(run, "error", "bluetooth_connection_failed");
        }
    }

    void pair() {
        Run run = current;
        if (run == null || run.device == null || run.gatt == null || !live(run, run.gatt)
                || !run.connected || !run.supported) {
            log(run, "bond_ignored", "reason", "no_connection");
            return;
        }
        try {
            if (!environment(run)) return;
            run.bondState = run.device.getBondState();
            log(run, "bond_observed", "bondState", run.bondState, "source", "before");
            if (run.bondState == BluetoothDevice.BOND_BONDED) {
                clearPairStage(run);
                publish(run, "system_bonded_protocol_pending", null);
                return;
            }
            // 重复点击不能重复发起配对，也不能无限延长这一次的 30 秒期限。
            if (run.pairing) {
                log(run, "bond_ignored", "reason", "superseded", "bondState", run.bondState);
                return;
            }
            run.pairing = true;
            run.pairTimeout = () -> {
                log(run, "bond_timeout", "timeoutMs", PAIR_TIMEOUT_MS);
                if (!live(run, run.gatt) || !environment(run)) return;
                try {
                    run.bondState = run.device.getBondState();
                    clearPairStage(run);
                    publish(run, run.bondState == BluetoothDevice.BOND_BONDED
                            ? "system_bonded_protocol_pending" : "system_pairing_timeout_protocol_pending",
                            run.bondState == BluetoothDevice.BOND_BONDED ? null : "system_pairing_timeout");
                } catch (SecurityException e) {
                    finish(run, "error", "bluetooth_permission_denied");
                }
            };
            later(run, run.pairTimeout, PAIR_TIMEOUT_MS);
            boolean existing = run.bondState == BluetoothDevice.BOND_BONDING;
            log(run, existing ? "bond_observed" : "bond_request", "operation", "createBond",
                "bondState", run.bondState, "timeoutMs", PAIR_TIMEOUT_MS);
            boolean accepted = existing || run.device.createBond();
            run.bondState = run.device.getBondState();
            log(run, "bond_call_result", "operation", "createBond", "accepted", accepted, "bondState", run.bondState);
            if (run.bondState == BluetoothDevice.BOND_BONDED) {
                clearPairStage(run);
                publish(run, "system_bonded_protocol_pending", null);
            } else if (!accepted && run.bondState != BluetoothDevice.BOND_BONDING) {
                clearPairStage(run);
                publish(run, "system_pairing_failed_protocol_pending", "system_pairing_rejected");
            } else {
                publish(run, run.bondState == BluetoothDevice.BOND_BONDING
                        ? "system_bonding_protocol_pending" : "system_pairing_requested_protocol_pending", null);
            }
        } catch (SecurityException e) {
            log(run, "gatt_exception", "operation", "createBond", "type", "SecurityException");
            finish(run, "error", "bluetooth_permission_denied");
        } catch (RuntimeException e) {
            log(run, "gatt_exception", "operation", "createBond", "type", "RuntimeException");
            clearPairStage(run);
            publish(run, "system_pairing_failed_protocol_pending", "system_pairing_failed");
        }
    }

    void cancel() {
        Run run = current;
        current = null;
        generation++;
        if (run != null) {
            log(run, "gatt_cancel", "transportState", run.state, "error", run.error == null ? "" : run.error);
            release(run);
        }
    }

    @Override public void close() {
        closed = true;
        cancel();
    }

    private BluetoothGattCallback callback(Run run) {
        return new BluetoothGattCallback() {
            @Override public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
                log(run, "gatt_callback_connection", "operation", "onConnectionStateChange", "status", status, "state", newState);
                post(run, gatt, () -> {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        finish(run, "error", "gatt_connection_failed");
                    } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                        if (run.discovering || run.supported) return;
                        run.connected = true;
                        run.discovering = true;
                        publish(run, "discovering_services_protocol_pending", null);
                        if (live(run, gatt) && environment(run)) {
                            // 撤权可能发生在检查之后；实际调用点与 post() 使用同一兜底路径。
                            try {
                                boolean accepted = gatt.discoverServices();
                                log(run, "gatt_call_result", "operation", "discoverServices", "accepted", accepted);
                                if (!accepted) finish(run, "error", "service_discovery_failed");
                            } catch (SecurityException denied) {
                                log(run, "gatt_exception", "type", "SecurityException");
                                finish(run, "error", "bluetooth_permission_denied");
                            }
                        }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        finish(run, "disconnected_protocol_pending", "gatt_disconnected");
                    }
                });
            }

            @Override public void onServicesDiscovered(BluetoothGatt gatt, int status) {
                log(run, "gatt_callback_services", "operation", "onServicesDiscovered", "status", status);
                post(run, gatt, () -> {
                    if (!run.connected || !run.discovering) return;
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        finish(run, "error", "service_discovery_failed");
                        return;
                    }
                    List<String> found = new ArrayList<>();
                    boolean match = false;
                    List<BluetoothGattService> services = gatt.getServices();
                    observeServices(run, services);
                    if (services != null && services.size() > 64) {
                        finish(run, "unsupported_service", "protocol_service_limit");
                        return;
                    }
                    if (services != null) for (BluetoothGattService service : services) {
                        if (service == null || service.getUuid() == null) continue;
                        UUID uuid = service.getUuid();
                        found.add(uuid.toString());
                        match |= supportedService(uuid, run.role);
                    }
                    run.services = Collections.unmodifiableList(found);
                    if (!match) {
                        finish(run, "unsupported_service", "protocol_service_missing");
                        return;
                    }
                    run.discovering = false;
                    run.supported = true;
                    handler.removeCallbacks(run.connectTimeout);
                    // 此状态始终是 protocol pending：服务与系统 bond 都不是车辆认证/注册。
                    publish(run, "connected_unverified", null);
                    if (live(run, gatt) && environment(run)) readRssi();
                });
            }

            @Override public void onReadRemoteRssi(BluetoothGatt gatt, int rssi, int status) {
                log(run, "gatt_callback_rssi", "operation", "onReadRemoteRssi", "rssi", rssi, "status", status);
                post(run, gatt, () -> {
                    if (!run.supported || !run.rssiPending) return;
                    clearRssiStage(run);
                    run.rssi = status == BluetoothGatt.GATT_SUCCESS ? rssi : null;
                    if (radioListener != null) radioListener.sample(run.generation, run.role, rssi, status);
                    publish(run, run.state, status == BluetoothGatt.GATT_SUCCESS ? null : "rssi_read_failed");
                });
            }

            @Override public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
                log(run, "gatt_callback_mtu", "operation", "onMtuChanged", "mtu", mtu, "status", status);
                // MTU 回调也过存活闸门；未知帧格式不能据此猜分包或发包。
                post(run, gatt, () -> { });
            }

            @Override public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
                observeCallback(run, gatt, "onCharacteristicChanged", characteristic == null ? null : characteristic.getUuid(), -1, -1);
            }

            @Override public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, byte[] value) {
                observeCallback(run, gatt, "onCharacteristicChanged", characteristic == null ? null : characteristic.getUuid(), -1, value == null ? -1 : value.length);
            }

            @Override public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
                observeCallback(run, gatt, "onCharacteristicRead", characteristic == null ? null : characteristic.getUuid(), status, -1);
            }

            @Override public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, byte[] value, int status) {
                observeCallback(run, gatt, "onCharacteristicRead", characteristic == null ? null : characteristic.getUuid(), status, value == null ? -1 : value.length);
            }

            @Override public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
                observeCallback(run, gatt, "onCharacteristicWrite", characteristic == null ? null : characteristic.getUuid(), status, -1);
            }

            @Override public void onDescriptorRead(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
                observeCallback(run, gatt, "onDescriptorRead", descriptor == null ? null : descriptor.getUuid(), status, -1);
            }

            @Override public void onDescriptorRead(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status, byte[] value) {
                observeCallback(run, gatt, "onDescriptorRead", descriptor == null ? null : descriptor.getUuid(), status, value == null ? -1 : value.length);
            }

            @Override public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
                observeCallback(run, gatt, "onDescriptorWrite", descriptor == null ? null : descriptor.getUuid(), status, -1);
            }

            @Override public void onServiceChanged(BluetoothGatt gatt) {
                observeCallback(run, gatt, "onServiceChanged", null, -1, -1);
            }
        };
    }

    private void observeCallback(Run run, BluetoothGatt gatt, String operation, UUID uuid, int status, int bytes) {
        log(run, "gatt_callback_io", "operation", operation, "status", status, "bytes", bytes,
            "uuid", uuid == null ? "00000000-0000-0000-0000-000000000000" : uuid.toString());
        post(run, gatt, () -> { });
    }

    private void observeServices(Run run, List<BluetoothGattService> services) {
        if (diagnostics == null) return;
        JSONArray rows = new JSONArray();
        boolean truncated = false;
        int characteristicCount = 0, descriptorCount = 0;
        try {
            int count = services == null ? 0 : services.size();
            for (int i = 0; i < Math.min(count, 64); i++) {
                BluetoothGattService service = services.get(i);
                if (service == null || service.getUuid() == null) continue;
                JSONObject row = new JSONObject().put("uuid", service.getUuid().toString())
                    .put("type", service.getType() == BluetoothGattService.SERVICE_TYPE_PRIMARY ? "primary" : "secondary")
                    .put("instanceId", service.getInstanceId());
                JSONArray characteristics = new JSONArray();
                List<BluetoothGattCharacteristic> chars = service.getCharacteristics();
                for (int j = 0; chars != null && j < chars.size(); j++) {
                    if (j >= 32 || characteristicCount >= 256) { truncated = true; break; }
                    BluetoothGattCharacteristic characteristic = chars.get(j);
                    if (characteristic == null || characteristic.getUuid() == null) continue;
                    characteristicCount++;
                    int properties = characteristic.getProperties();
                    JSONObject entry = new JSONObject().put("uuid", characteristic.getUuid().toString())
                        .put("instanceId", characteristic.getInstanceId()).put("properties", properties)
                        .put("permissions", characteristic.getPermissions()).put("writeType", characteristic.getWriteType())
                        .put("readable", (properties & BluetoothGattCharacteristic.PROPERTY_READ) != 0)
                        .put("writable", (properties & (BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0)
                        .put("notifiable", (properties & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0)
                        .put("indicatable", (properties & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0);
                    JSONArray descriptors = new JSONArray();
                    List<BluetoothGattDescriptor> values = characteristic.getDescriptors();
                    for (int k = 0; values != null && k < values.size(); k++) {
                        if (k >= 16 || descriptorCount >= 256) { truncated = true; break; }
                        BluetoothGattDescriptor descriptor = values.get(k);
                        if (descriptor == null || descriptor.getUuid() == null) continue;
                        descriptorCount++;
                        descriptors.put(new JSONObject().put("uuid", descriptor.getUuid().toString()).put("permissions", descriptor.getPermissions()));
                    }
                    characteristics.put(entry.put("descriptors", descriptors));
                }
                rows.put(row.put("characteristics", characteristics));
            }
            truncated |= count > 64;
            log(run, "gatt_structure", "serviceCount", count, "characteristicCount", characteristicCount,
                "descriptorCount", descriptorCount, "services", rows, "truncated", truncated);
        } catch (Exception unavailable) {
            log(run, "gatt_structure", "services", rows, "truncated", true, "reason", "unexpected_failure");
        }
    }

    private void register(Run run) {
        run.receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                if (intent == null) return;
                Intent copy = new Intent(intent);
                post(run, null, () -> {
                    String action = copy.getAction();
                    if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                        int state = copy.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                        log(run, "adapter_broadcast", "operation", "adapterStateChanged", "state", state);
                        if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF)
                            finish(run, "error", "bluetooth_disabled");
                        return;
                    }
                    if (!BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)) return;
                    BluetoothDevice device = Build.VERSION.SDK_INT >= 33
                            ? copy.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class)
                            : copy.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    // 先精确匹配设备，再校验本次角色；广播不能把其他设备/旧会话带入当前状态。
                    if (device == null || !run.address.equals(device.getAddress())) return;
                    if (current == null || current.role != run.role || (run.role != 1 && run.role != 2)) return;
                    int announced = copy.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1);
                    // 广播到达时权限可能已变；保持原有终止状态和清理路径。
                    try {
                        run.bondState = run.device.getBondState();
                    } catch (SecurityException denied) {
                        log(run, "gatt_exception", "type", "SecurityException");
                        finish(run, "error", "bluetooth_permission_denied");
                        return;
                    }
                    log(run, "bond_broadcast", "operation", "bondStateChanged", "state", announced,
                        "bondState", run.bondState, "accepted", announced == run.bondState);
                    if (announced != run.bondState) return;
                    if (run.bondState == BluetoothDevice.BOND_BONDED) {
                        clearPairStage(run);
                        publish(run, "system_bonded_protocol_pending", null);
                    } else if (run.bondState == BluetoothDevice.BOND_BONDING) {
                        publish(run, "system_bonding_protocol_pending", null);
                    } else if (run.bondState == BluetoothDevice.BOND_NONE) {
                        boolean failed = run.pairing;
                        clearPairStage(run);
                        publish(run, run.supported ? "connected_unverified" : run.connected
                                ? "discovering_services_protocol_pending" : "connecting_protocol_pending",
                                failed ? "system_pairing_not_bonded" : null);
                    }
                });
            }
        };
        // 两个 action 都是框架的 protected broadcast；蓝牙栈不一定使用 system UID，不能 NOT_EXPORTED。
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33)
            context.registerReceiver(run.receiver, filter, null, handler, Context.RECEIVER_EXPORTED);
        else context.registerReceiver(run.receiver, filter, null, handler);
        run.registered = true;
        log(run, "receiver_state", "operation", "registerReceiver", "accepted", true);
    }

    private boolean permissions() {
        if (Build.VERSION.SDK_INT >= 31)
            return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean environment(Run run) {
        try {
            if (!permissions()) finish(run, "error", "bluetooth_permission_denied");
            else if (run.adapter == null) finish(run, "error", "bluetooth_unavailable");
            else if (!run.adapter.isEnabled()) finish(run, "error", "bluetooth_disabled");
            else return true;
        } catch (SecurityException e) {
            finish(run, "error", "bluetooth_permission_denied");
        }
        return false;
    }

    private boolean isActive() {
        try { return active.getAsBoolean(); }
        catch (RuntimeException e) { return false; }
    }

    private boolean owns(Run run) {
        return !closed && current == run && generation == run.generation;
    }

    private boolean live(Run run, BluetoothGatt source) {
        if (!owns(run) || (source != null && source != run.gatt)) {
            log(run, "gatt_callback_dropped", "stale", true, "reason", owns(run) ? "instance_mismatch" : "callback_stale");
            // 只释放回调携带的旧实例；即便错误回调带入新实例，也不能关闭当前新连接。
            // 仍用 run 记角色：这次释放挂在哪个回调上，就属于哪个 run 的账。
            if (source != null && (current == null || current.gatt != source)
                    && !(run.gatt == source && run.released)) closeGatt(run, source);
            return false;
        }
        if (!isActive()) {
            log(run, "gatt_callback_dropped", "stale", true, "reason", "owner_not_verified");
            cancel();
            return false;
        }
        return true;
    }

    private void post(Run run, BluetoothGatt source, Runnable action) {
        handler.postAtTime(() -> {
            if (!live(run, source) || !environment(run)) return;
            log(run, "gatt_callback_accepted", "accepted", true);
            try { action.run(); }
            catch (SecurityException e) {
                log(run, "gatt_exception", "type", "SecurityException");
                finish(run, "error", "bluetooth_permission_denied");
            }
            catch (RuntimeException e) {
                log(run, "gatt_exception", "type", "RuntimeException");
                finish(run, "error", "bluetooth_operation_failed");
            }
        }, run, SystemClock.uptimeMillis());
    }

    private void later(Run run, Runnable action, long delay) {
        handler.postAtTime(action, run, SystemClock.uptimeMillis() + delay);
    }

    private void publish(Run run, String state, String error) {
        if (!live(run, run.gatt)) return;
        run.state = state;
        run.error = error;
        log(run, "gatt_state", "transportState", state, "bondState", run.bondState, "error", error == null ? "" : error);
        listener.update(state, run.bondState, run.rssi, run.services, error);
    }

    private void finish(Run run, String state, String error) {
        if (!owns(run)) return;
        log(run, "gatt_end", "transportState", state, "error", error == null ? "" : error, "bondState", run.bondState);
        cancel();
        if (!closed && isActive()) listener.update(state, run.bondState, run.rssi, run.services, error);
    }

    private void clearRssiStage(Run run) {
        run.rssiPending = false;
        if (run.rssiTimeout != null) handler.removeCallbacks(run.rssiTimeout);
        run.rssiTimeout = null;
    }

    private void clearPairStage(Run run) {
        run.pairing = false;
        if (run.pairTimeout != null) handler.removeCallbacks(run.pairTimeout);
        run.pairTimeout = null;
    }

    private void release(Run run) {
        // 共享的是 UI Handler，不能 removeCallbacksAndMessages(null) 清掉别人的任务。
        handler.removeCallbacksAndMessages(run);
        clearPairStage(run);
        clearRssiStage(run);
        if (run.registered) {
            run.registered = false;
            try {
                context.unregisterReceiver(run.receiver);
                log(run, "receiver_state", "operation", "unregisterReceiver", "accepted", true);
            } catch (RuntimeException ignored) {
                log(run, "receiver_state", "operation", "unregisterReceiver", "accepted", false);
            }
        }
        if (run.gatt != null && !run.released) {
            run.released = true;
            closeGatt(run, run.gatt);
        }
        // 不撤销/删除系统 bond；取消的是本类会话，不是用户或其他 App 的配对关系。
    }

    // 必须带 run 记日志：传 null 会让这组事件落成 role=0/generation=当前值，同轮其它事件是 role 1/gen N，按角色过滤时会显得孤立。
    private void closeGatt(Run run, BluetoothGatt gatt) {
        try {
            gatt.disconnect();
            log(run, "gatt_release", "operation", "disconnect", "accepted", true);
        } catch (SecurityException denied) {
            // disconnect 被撤权拒绝也要继续尝试 close，不能漏掉后续清理。
            log(run, "gatt_release", "operation", "disconnect", "accepted", false);
        } catch (RuntimeException ignored) {
            log(run, "gatt_release", "operation", "disconnect", "accepted", false);
        }
        try {
            gatt.close();
            log(run, "gatt_release", "operation", "close", "accepted", true);
        } catch (SecurityException denied) {
            log(run, "gatt_release", "operation", "close", "accepted", false);
        } catch (RuntimeException ignored) {
            log(run, "gatt_release", "operation", "close", "accepted", false);
        }
    }
}
