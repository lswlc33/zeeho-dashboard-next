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

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** BLE1 的有界传输层。系统 bond、有效帧与 GATT 写回执都不等于车辆认证或自动解锁。 */
@SuppressWarnings("deprecation")
final class InductiveKeyBleClient implements AutoCloseable {
    interface Listener {
        void state(String state, int bond, Integer rssi);
        void ready();
        default void pairingRequested() { }
        void frame(InductiveKeyCodec.Frame frame);
        void failed(String reason);
    }

    private static final UUID SERVICE = UUID.fromString("0000B354-D6D8-C7EC-BDF0-EAB1BFC6BCBC");
    private static final UUID WRITE = UUID.fromString("0000B356-D6D8-C7EC-BDF0-EAB1BFC6BCBC");
    private static final UUID NOTIFY = UUID.fromString("0000B357-D6D8-C7EC-BDF0-EAB1BFC6BCBC");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB");
    private static final UUID HID = UUID.fromString("00001812-0000-1000-8000-00805F9B34FB");
    private static final long CONNECT_MS = 15_000, DISCOVER_MS = 10_000, MTU_MS = 3_000;
    private static final long IO_MS = 6_000, RSSI_MS = 5_000, RSSI_INTERVAL_MS = 2_000;
    private static final long BOND_MS = 30_000, GUARD_MS = 1_000;
    private static final int QUEUE_LIMIT = 16, NOTIFY_LIMIT = 2048, NOTIFY_QUEUE_LIMIT = 16, DEFAULT_MTU = 23;

    private final Context context;
    private final Handler actor;
    private final BooleanSupplier active;
    private final InductiveKeyJournal journal;
    private final Listener listener;
    // 可变状态只由 actor 持有；Bluetooth 回调只复制入站值、投递不可变参数。
    private long generation;
    private Run current;
    private boolean closed;

    private enum Kind { CONNECT, DISCOVER, MTU, CCCD, WRITE, RSSI }

    private static final class Done {
        Consumer<Boolean> consumer;
        boolean fired;
        Done(Consumer<Boolean> consumer) { this.consumer = consumer; }
    }

    private static final class Send {
        final int command;
        final byte[] encoded;
        final Done done;
        final long queuedAt;
        int offset, chunkSize, chunkIndex, chunkCount;
        Send(int command, byte[] encoded, Done done) {
            this.command = command;
            this.encoded = encoded;
            this.done = done;
            queuedAt = SystemClock.elapsedRealtime();
        }
    }

    private static final class Pending {
        final Kind kind;
        final long epoch, startedAt;
        final Send send;
        Runnable timeout;
        byte[] value;
        int bytes;
        Pending(Kind kind, long epoch, Send send) {
            this.kind = kind;
            this.epoch = epoch;
            this.send = send;
            startedAt = SystemClock.elapsedRealtime();
        }
    }

    private static final class Run {
        final long generation;
        final long startedAt = SystemClock.elapsedRealtime();
        final ArrayDeque<Send> queue = new ArrayDeque<>();
        final ArrayList<Done> bondWaiters = new ArrayList<>();
        final ArrayList<byte[]> notifications = new ArrayList<>();
        final InductiveKeyCodec.Stream stream = new InductiveKeyCodec.Stream();
        String address;
        BluetoothAdapter adapter;
        BluetoothDevice device;
        BluetoothGatt gatt;
        BluetoothGattCharacteristic write, notify;
        BluetoothGattDescriptor cccd;
        BroadcastReceiver receiver;
        boolean registered, released, linked, ready, hid, notificationEnabled, pumpScheduled;
        boolean pairing, bondingObserved;
        int bond = BluetoothDevice.BOND_NONE, mtu = DEFAULT_MTU;
        Integer rssi;
        String state = "connecting";
        long epoch, bondEpoch, bondStartedAt, lastRssiAt = -1;
        Pending pending;
        Runnable bondTimeout;
        Run(long generation, String address) { this.generation = generation; this.address = address; }
    }

    InductiveKeyBleClient(Context c, Handler actor, BooleanSupplier active,
            InductiveKeyJournal journal, Listener listener) {
        Context app = Objects.requireNonNull(c).getApplicationContext();
        context = app == null ? c : app;
        this.actor = Objects.requireNonNull(actor);
        this.active = Objects.requireNonNull(active);
        this.journal = journal;
        this.listener = Objects.requireNonNull(listener);
    }

    void connect(String address, int role) {
        requireActor();
        if (closed) return;
        // 先作废旧轮并清零，再允许新轮；完成回调若重入 connect，外层不能覆盖它。
        long ticket = end(current, null, false);
        if (closed || generation != ticket || !isActive()) return;
        String exact = address == null ? "" : address.trim().toUpperCase(Locale.ROOT);
        Run run = new Run(ticket, exact);
        current = run;
        if (role != 1) { fail(run, role == 2 ? "unsupported_ble2" : "unsupported_role"); return; }
        if (!BluetoothAdapter.checkBluetoothAddress(exact)) { fail(run, "invalid_address"); return; }
        try {
            if (!permissions()) { fail(run, "permission_denied"); return; }
            BluetoothManager manager = context.getSystemService(BluetoothManager.class);
            run.adapter = manager == null ? null : manager.getAdapter();
            if (!environment(run)) return;
            run.device = run.adapter.getRemoteDevice(exact);
            run.bond = run.device.getBondState();
            event(run, "ble_bond", "operation", "getBondState", "phase", "observed", "status", 0);
            if (!environment(run)) return;
            register(run);
            if (!environment(run)) return;
            begin(run, Kind.CONNECT, CONNECT_MS, null);
            guard(run);
            publish(run, "connecting");
            if (!environment(run)) return;
            // 定向 LE，不扫描、不启用蓝牙，不用 autoConnect 复活失效的车主会话。
            // API26 起指定回调 Handler，避免另一线程持有 run 状态或待清零的通知副本。
            run.gatt = run.device.connectGatt(context, false, callbacks(run), BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, actor);
            event(run, "ble_operation", "operation", "connectGatt", "phase", "accepted",
                "status", run.gatt == null ? -1 : 0);
            if (run.gatt == null) fail(run, "gatt_error");
            else environment(run);
        } catch (SecurityException denied) { fail(run, "permission_denied"); }
        catch (RuntimeException unavailable) { fail(run, "gatt_error"); }
    }

    void send(int command, byte[] payload, Consumer<Boolean> complete) {
        requireActor();
        Done done = new Done(complete);
        Run run = current;
        if (!allowed(command)) { reject(run, done, "send", "unsupported_command", command); return; }
        if (payload == null || payload.length > InductiveKeyCodec.MAX_PAYLOAD) {
            reject(run, done, "send", "invalid_payload", command); return;
        }
        if (run == null || !environment(run) || !run.linked || !run.ready) {
            reject(run, done, "send", "not_connected", command); return;
        }
        // 限额含当前正在发送的帧；拒绝第 17 帧不能偷偷覆盖/重发旧的配对写。
        if (run.queue.size() >= QUEUE_LIMIT) { reject(run, done, "send", "queue_full", command); return; }
        byte[] copy = payload.clone(), encoded;
        try { encoded = InductiveKeyCodec.frame(command, copy); }
        catch (IllegalArgumentException invalid) {
            reject(run, done, "send", "invalid_payload", command); return;
        } finally { Arrays.fill(copy, (byte) 0); }
        if (!environment(run)) {
            Arrays.fill(encoded, (byte) 0); finishDone(run, done, false); return;
        }
        Send send = new Send(command, encoded, done);
        run.queue.addLast(send);
        queueEvent(run, "queued", command, encoded.length);
        pumpLater(run);
    }

    void pair(Consumer<Boolean> complete) {
        requireActor();
        Done done = new Done(complete);
        Run run = current;
        if (run == null || !environment(run) || !run.linked || !run.ready || run.device == null) {
            reject(run, done, "pair", "not_connected", -1); return;
        }
        boolean ownedByRun = false;
        try {
            run.bond = run.device.getBondState();
            if (run.bond == BluetoothDevice.BOND_BONDED) {
                event(run, "ble_bond", "operation", "pair", "phase", "observed", "status", 0);
                if (run.pairing) {
                    if (run.bondWaiters.size() >= QUEUE_LIMIT) {
                        reject(run, done, "pair", "queue_full", -1); return;
                    }
                    run.bondWaiters.add(done);
                    bonded(run);
                } else {
                    publish(run, run.state);
                    finishDone(run, done, environment(run));
                }
                return;
            }
            if (run.pairing) {
                if (run.bondWaiters.size() >= QUEUE_LIMIT) {
                    reject(run, done, "pair", "queue_full", -1); return;
                }
                run.bondWaiters.add(done);
                event(run, "ble_bond", "operation", "pair", "phase", "waiting", "count", run.bondWaiters.size());
                return; // 不延长 30 秒窗口，也不再调用 createBond。
            }
            if (run.pending != null || !run.queue.isEmpty()) {
                reject(run, done, "pair", "operation_busy", -1); return;
            }
            if (run.bondWaiters.size() >= QUEUE_LIMIT) {
                reject(run, done, "pair", "queue_full", -1); return;
            }
            run.bondWaiters.add(done);
            ownedByRun = true;
            if (run.bond != BluetoothDevice.BOND_NONE && run.bond != BluetoothDevice.BOND_BONDING) {
                fail(run, "bond_failed"); return;
            }
            run.pairing = true;
            run.bondingObserved = run.bond == BluetoothDevice.BOND_BONDING;
            run.bondStartedAt = SystemClock.elapsedRealtime();
            long epoch = ++run.bondEpoch;
            run.bondTimeout = () -> {
                if (!owns(run) || !run.pairing || run.bondEpoch != epoch) {
                    stale(run, "pair", "operation_stale"); return;
                }
                if (!environment(run)) return;
                try {
                    run.bond = run.device.getBondState();
                    if (run.bond == BluetoothDevice.BOND_BONDED) bonded(run);
                    else fail(run, "bond_timeout");
                } catch (SecurityException denied) { fail(run, "permission_denied"); }
                catch (RuntimeException failed) { fail(run, "bond_failed"); }
            };
            later(run, run.bondTimeout, BOND_MS);
            if (run.bondingObserved) {
                event(run, "ble_bond", "operation", "pair", "phase", "waiting", "status", 0);
                publish(run, run.state);
                return;
            }
            if (!environment(run)) return;
            boolean accepted = run.device.createBond();
            run.bond = run.device.getBondState();
            event(run, "ble_bond", "operation", "createBond", "phase", "accepted", "status", accepted ? 0 : -1);
            // false 且未进入 BOND_BONDING 必须拒绝，不能把“调用过”当配对成功。
            if (!accepted && run.bond != BluetoothDevice.BOND_BONDING) { fail(run, "bond_failed"); return; }
            callListener(run, "pair", listener::pairingRequested);
            if (!owns(run)) return;
            if (run.bond == BluetoothDevice.BOND_BONDED) bonded(run);
            else {
                run.bondingObserved = run.bond == BluetoothDevice.BOND_BONDING;
                publish(run, run.state);
            }
        } catch (SecurityException denied) {
            fail(run, "permission_denied");
            if (!ownedByRun) finishDone(run, done, false);
        } catch (RuntimeException failed) {
            fail(run, "bond_failed");
            if (!ownedByRun) finishDone(run, done, false);
        }
    }

    void readRssi() {
        requireActor();
        Run run = current;
        if (run == null || !environment(run) || !run.linked || !run.ready) return;
        // 一个 GATT 操作槽：RSSI 不插队到 MTU、CCCD、任何写块或系统配对中。
        if (run.pending != null || !run.queue.isEmpty() || run.pairing) return;
        long now = SystemClock.elapsedRealtime();
        if (run.lastRssiAt >= 0 && now - run.lastRssiAt < RSSI_INTERVAL_MS) return;
        try {
            Pending op = begin(run, Kind.RSSI, RSSI_MS, null);
            if (!environment(run)) return;
            run.lastRssiAt = now;
            boolean accepted = run.gatt.readRemoteRssi();
            event(run, "ble_operation", "operation", "readRemoteRssi", "phase", "accepted", "status", accepted ? 0 : -1);
            if (!accepted) {
                clear(run, op);
                run.rssi = null;
                event(run, "ble_operation", "operation", "readRemoteRssi", "phase", "rejected", "reason", "rssi_failed");
                publish(run, run.state);
                pumpLater(run);
            }
        } catch (SecurityException denied) { fail(run, "permission_denied"); }
        catch (RuntimeException failed) { fail(run, "gatt_error"); }
    }

    boolean connected() { requireActor(); return current != null && owns(current) && current.linked && current.ready; }
    int bondState() { requireActor(); return current == null ? BluetoothDevice.BOND_NONE : current.bond; }
    int mtu() { requireActor(); return current == null ? DEFAULT_MTU : current.mtu; }
    // 只报告发现标准服务的事实；不是 HID 广播、设备身份、认证或物理解锁证据。
    boolean hidService() { requireActor(); return current != null && owns(current) && current.hid; }

    @Override public void close() {
        requireActor();
        if (closed) return;
        closed = true;
        end(current, null, true); // 同步作废 generation、释放，不排队等待下一次 tick。
    }

    private BluetoothGattCallback callbacks(Run run) {
        return new BluetoothGattCallback() {
            @Override public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
                post(run, gatt, "connection", () -> {
                    event(run, "ble_callback", "operation", "connection", "phase", "received", "status", status,
                        "newState", newState, "durationMs", elapsed(run.pending != null && run.pending.kind == Kind.CONNECT
                            ? run.pending.startedAt : run.startedAt));
                    if (status != BluetoothGatt.GATT_SUCCESS) { fail(run, "gatt_error"); return; }
                    if (newState == BluetoothProfile.STATE_DISCONNECTED) { fail(run, "gatt_error"); return; }
                    if (newState != BluetoothProfile.STATE_CONNECTED) return;
                    Pending op = expected(run, Kind.CONNECT, "connection");
                    if (op == null || run.linked) return;
                    clear(run, op);
                    run.linked = true;
                    publish(run, "initializing");
                    if (!environment(run)) return;
                    discover(run);
                });
            }

            @Override public void onServicesDiscovered(BluetoothGatt gatt, int status) {
                postOperation(run, gatt, Kind.DISCOVER, "discoverServices", () -> services(run, status));
            }

            @Override public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
                postOperation(run, gatt, Kind.MTU, "requestMtu", () -> {
                    Pending op = expected(run, Kind.MTU, "requestMtu");
                    if (op == null) return;
                    clear(run, op);
                    // Android 14+ 可以实际协商为 517；使用回调值，不把请求 247 当实际 MTU。
                    run.mtu = status == BluetoothGatt.GATT_SUCCESS && mtu >= DEFAULT_MTU && mtu <= 517 ? mtu : DEFAULT_MTU;
                    event(run, "ble_operation", "operation", "requestMtu", "phase", "completed", "status", status,
                        "durationMs", elapsed(op.startedAt), "reason", run.mtu == DEFAULT_MTU ? "mtu_fallback" : "mtu_negotiated");
                    stageLater(run, () -> subscribe(run));
                });
            }

            @Override public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
                postOperation(run, gatt, Kind.CCCD, "writeDescriptor", () -> {
                    Pending op = expected(run, Kind.CCCD, "writeDescriptor");
                    if (op == null) return;
                    if (descriptor != run.cccd || !CCCD.equals(descriptor.getUuid())) {
                        stale(run, "writeDescriptor", "characteristic_mismatch"); return;
                    }
                    event(run, "ble_operation", "operation", "writeDescriptor", "phase", "completed", "status", status,
                        "bytes", op.bytes, "durationMs", elapsed(op.startedAt));
                    if (status != BluetoothGatt.GATT_SUCCESS) { fail(run, "notify_failed"); return; }
                    clear(run, op);
                    if (run.ready) { stale(run, "ready", "duplicate_callback"); return; }
                    run.ready = true;
                    publish(run, "connected");
                    if (!environment(run)) return;
                    callListener(run, "ready", listener::ready);
                    pumpLater(run);
                });
            }

            @Override public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
                postOperation(run, gatt, Kind.WRITE, "writeCharacteristic", () -> written(run, characteristic, status));
            }

            @Override public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
                requireActor();
                if (!accept(run, gatt, "notification")) return;
                // 旧签名的值会被栈复用，必须在回调线程复制，不能在 actor 上晚读 getValue。
                try {
                    if (characteristic == null || !NOTIFY.equals(characteristic.getUuid())) return;
                    notification(run, gatt, characteristic, characteristic.getValue(), null);
                } catch (SecurityException denied) { notification(run, gatt, characteristic, null, "permission_denied"); }
                catch (RuntimeException failed) { notification(run, gatt, characteristic, null, "gatt_error"); }
            }

            @Override public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, byte[] value) {
                notification(run, gatt, characteristic, value, null);
            }

            @Override public void onReadRemoteRssi(BluetoothGatt gatt, int rssi, int status) {
                postOperation(run, gatt, Kind.RSSI, "readRemoteRssi", () -> {
                    Pending op = expected(run, Kind.RSSI, "readRemoteRssi");
                    if (op == null) return;
                    clear(run, op);
                    run.rssi = status == BluetoothGatt.GATT_SUCCESS ? rssi : null;
                    event(run, "ble_operation", "operation", "readRemoteRssi", "phase", "completed", "status", status,
                        "durationMs", elapsed(op.startedAt));
                    publish(run, run.state);
                    pumpLater(run);
                });
            }

            @Override public void onServiceChanged(BluetoothGatt gatt) {
                // 服务变化不能自动重建、重认证或重复配对写；把真实断流交给 Manager。
                post(run, gatt, "serviceChanged", () -> fail(run, "gatt_error"));
            }
        };
    }

    private void discover(Run run) {
        if (!environment(run)) return;
        begin(run, Kind.DISCOVER, DISCOVER_MS, null);
        if (!environment(run)) return;
        boolean accepted = run.gatt.discoverServices();
        event(run, "ble_operation", "operation", "discoverServices", "phase", "accepted", "status", accepted ? 0 : -1);
        if (!accepted) fail(run, "gatt_error");
    }

    private void services(Run run, int status) {
        Pending op = expected(run, Kind.DISCOVER, "discoverServices");
        if (op == null) return;
        event(run, "ble_operation", "operation", "discoverServices", "phase", "completed", "status", status,
            "durationMs", elapsed(op.startedAt));
        if (status != BluetoothGatt.GATT_SUCCESS) { fail(run, "gatt_error"); return; }
        clear(run, op);
        BluetoothGattService service = run.gatt.getService(SERVICE);
        if (service == null || !SERVICE.equals(service.getUuid())) { fail(run, "missing_service"); return; }
        run.write = service.getCharacteristic(WRITE);
        run.notify = service.getCharacteristic(NOTIFY);
        if (run.write == null || run.notify == null || !WRITE.equals(run.write.getUuid()) || !NOTIFY.equals(run.notify.getUuid())) {
            fail(run, "missing_characteristic"); return;
        }
        if ((run.write.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) == 0) {
            fail(run, "missing_characteristic"); return;
        }
        if ((run.notify.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0) {
            fail(run, "notify_failed"); return;
        }
        run.cccd = run.notify.getDescriptor(CCCD);
        if (run.cccd == null || !CCCD.equals(run.cccd.getUuid())) { fail(run, "notify_failed"); return; }
        run.hid = run.gatt.getService(HID) != null;
        event(run, "ble_services", "operation", "discoverServices", "phase", "hid_service", "status", run.hid ? 1 : 0);
        stageLater(run, () -> requestMtu(run));
    }

    private void requestMtu(Run run) {
        if (!environment(run)) return;
        Pending op = begin(run, Kind.MTU, MTU_MS, null);
        try {
            if (!environment(run)) return;
            boolean accepted = run.gatt.requestMtu(247);
            event(run, "ble_operation", "operation", "requestMtu", "phase", "accepted", "status", accepted ? 0 : -1);
            if (!accepted) mtuFallback(run, op);
        } catch (SecurityException denied) { fail(run, "permission_denied"); }
        catch (RuntimeException failed) { mtuFallback(run, op); }
    }

    private void mtuFallback(Run run, Pending op) {
        if (!owns(run) || run.pending != op) return;
        clear(run, op);
        run.mtu = DEFAULT_MTU;
        event(run, "ble_operation", "operation", "requestMtu", "phase", "fallback", "reason", "mtu_fallback",
            "durationMs", elapsed(op.startedAt));
        stageLater(run, () -> subscribe(run));
    }

    private void subscribe(Run run) {
        if (!environment(run) || run.ready) return;
        Pending op = begin(run, Kind.CCCD, IO_MS, null);
        try {
            if (!environment(run)) return;
            boolean enabled = run.gatt.setCharacteristicNotification(run.notify, true);
            event(run, "ble_operation", "operation", "setCharacteristicNotification", "phase", "accepted", "status", enabled ? 0 : -1);
            if (!enabled) { fail(run, "notify_failed"); return; }
            run.notificationEnabled = true;
            op.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE.clone();
            op.bytes = op.value.length;
            if (!environment(run)) return;
            int status;
            if (Build.VERSION.SDK_INT >= 33) {
                status = run.gatt.writeDescriptor(run.cccd, op.value);
            } else {
                if (!run.cccd.setValue(op.value)) { fail(run, "notify_failed"); return; }
                if (!environment(run)) return;
                status = run.gatt.writeDescriptor(run.cccd) ? 0 : -1;
            }
            event(run, "ble_operation", "operation", "writeDescriptor", "phase", "accepted", "bytes", op.bytes, "status", status);
            if (status != 0) fail(run, "notify_failed");
            // accepted 只表示入栈；onDescriptorWrite(status=0) 才发布 ready。
        } catch (SecurityException denied) { fail(run, "permission_denied"); }
        catch (RuntimeException failed) { fail(run, "notify_failed"); }
    }

    private void pumpLater(Run run) {
        if (!owns(run) || run.pumpScheduled) return;
        run.pumpScheduled = true;
        later(run, () -> {
            run.pumpScheduled = false;
            if (!environment(run)) return;
            try { pump(run); }
            catch (SecurityException denied) { fail(run, "permission_denied"); }
            catch (RuntimeException failed) { fail(run, "write_failed"); }
        }, 0);
    }

    private void pump(Run run) {
        if (!run.ready || !run.linked || run.pending != null || run.pairing || run.queue.isEmpty()) return;
        Send send = run.queue.peekFirst();
        if (send.chunkSize == 0) {
            send.chunkSize = run.mtu - 3;
            send.chunkCount = (send.encoded.length + send.chunkSize - 1) / send.chunkSize;
        }
        int length = Math.min(send.chunkSize, send.encoded.length - send.offset);
        Pending op = begin(run, Kind.WRITE, IO_MS, send);
        op.bytes = length;
        op.value = Arrays.copyOfRange(send.encoded, send.offset, send.offset + length);
        if (!environment(run)) return;
        int status;
        if (Build.VERSION.SDK_INT >= 33) {
            status = run.gatt.writeCharacteristic(run.write, op.value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        } else {
            run.write.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            if (!run.write.setValue(op.value)) { fail(run, "write_failed"); return; }
            if (!environment(run)) return;
            status = run.gatt.writeCharacteristic(run.write) ? 0 : -1;
        }
        event(run, "ble_write", "operation", "writeCharacteristic", "phase", "accepted", "ctrl", send.command,
            "bytes", length, "chunk", send.chunkIndex + 1, "count", send.chunkCount, "status", status);
        queueEvent(run, "writing", send.command, send.encoded.length);
        if (status != 0) fail(run, "write_failed");
    }

    private void written(Run run, BluetoothGattCharacteristic characteristic, int status) {
        Pending op = expected(run, Kind.WRITE, "writeCharacteristic");
        if (op == null) return;
        if (characteristic != run.write || !WRITE.equals(characteristic.getUuid())) {
            stale(run, "writeCharacteristic", "characteristic_mismatch"); return;
        }
        Send send = op.send;
        event(run, "ble_write", "operation", "writeCharacteristic", "phase", "completed", "ctrl", send.command,
            "bytes", op.bytes, "chunk", send.chunkIndex + 1, "count", send.chunkCount, "status", status,
            "durationMs", elapsed(op.startedAt));
        if (status != BluetoothGatt.GATT_SUCCESS) { fail(run, "write_failed"); return; }
        send.offset += op.bytes;
        send.chunkIndex++;
        clear(run, op);
        if (send.offset == send.encoded.length) {
            if (run.queue.peekFirst() != send) { fail(run, "gatt_error"); return; }
            run.queue.removeFirst();
            event(run, "ble_write", "operation", "send", "phase", "completed", "ctrl", send.command,
                "bytes", send.encoded.length, "status", 0, "count", send.chunkCount, "durationMs", elapsed(send.queuedAt));
            Arrays.fill(send.encoded, (byte) 0);
            queueEvent(run, "completed", send.command, send.encoded.length);
            finishDone(run, send.done, environment(run));
        }
        // 让已排队的重复回执先经过空操作槽；下一块/帧不在回调栈中同步入栈。
        pumpLater(run);
    }

    private void notification(Run run, BluetoothGatt source, BluetoothGattCharacteristic characteristic, byte[] value, String error) {
        requireActor();
        if (!accept(run, source, "notification")) return;
        try {
            if (characteristic == null || !NOTIFY.equals(characteristic.getUuid())) return;
        } catch (SecurityException denied) { fail(run, "permission_denied"); return; }
        catch (RuntimeException failed) { fail(run, "gatt_error"); return; }
        if (!run.ready) { stale(run, "notification", "not_ready"); return; }
        if (error != null) { fail(run, error); return; }
        int length = value == null ? 0 : value.length;
        if (length > NOTIFY_LIMIT || run.notifications.size() >= NOTIFY_QUEUE_LIMIT) {
            run.stream.clear();
            run.stream.rejected++;
            event(run, "ble_stream", "operation", "notification", "phase", "rejected", "bytes", length,
                "count", 1, "reason", length > NOTIFY_LIMIT ? "notification_too_large" : "notification_queue_full");
            return;
        }
        if (length == 0) return;
        byte[] copy = value.clone();
        run.notifications.add(copy);
        boolean accepted = actor.postAtTime(() -> {
            run.notifications.remove(copy);
            try {
                if (!accept(run, source, "notification")) return;
                receive(run, copy);
            } catch (SecurityException denied) { fail(run, "permission_denied"); }
            catch (RuntimeException failed) { fail(run, "gatt_error"); }
            // 静态初始化失败抛的是 Error（ExceptionInInitializerError/LinkageError），
            // 不是 RuntimeException；不接住就会杀死这条通知线程并让整个进程崩溃。
            catch (LinkageError failed) { listenerError(run, "notification"); fail(run, "gatt_error"); }
            finally { Arrays.fill(copy, (byte) 0); }
        }, run, SystemClock.uptimeMillis());
        if (!accepted) {
            run.notifications.remove(copy);
            Arrays.fill(copy, (byte) 0);
        }
    }

    private void receive(Run run, byte[] value) {
        if (value == null || value.length == 0) return;
        long skipped = run.stream.skipped, rejected = run.stream.rejected;
        List<InductiveKeyCodec.Frame> frames = run.stream.feed(value);
        try {
            if (run.stream.skipped != skipped)
                event(run, "ble_stream", "operation", "notification", "phase", "skipped", "count", run.stream.skipped - skipped);
            if (run.stream.rejected != rejected)
                event(run, "ble_stream", "operation", "notification", "phase", "rejected", "count", run.stream.rejected - rejected);
            for (int n = 0; n < frames.size(); n++) {
                InductiveKeyCodec.Frame frame = frames.get(n);
                if (!environment(run) || !run.ready) continue;
                // 只记长度/控制码，挑战和 119 body 不记内容、摘要或 checksum。
                event(run, "ble_notify", "operation", "notification", "phase", "frame", "ctrl", frame.command,
                    "bytes", frame.payload.length, "status", 0);
                try {
                    listener.frame(frame);
                    frames.set(n, null); // 成功交付后 Frame 的所有权归 Manager。
                } catch (RuntimeException failed) { listenerError(run, "frame"); }
                // 同理：解码器类初始化失败属于 Error，只捕 RuntimeException 会漏掉。
                catch (LinkageError failed) { listenerError(run, "frame"); }
            }
        } finally {
            for (InductiveKeyCodec.Frame frame : frames) if (frame != null) Arrays.fill(frame.payload, (byte) 0);
        }
    }

    private Pending begin(Run run, Kind kind, long timeoutMs, Send send) {
        if (run.pending != null) throw new IllegalStateException("gatt_operation_busy");
        Pending op = new Pending(kind, ++run.epoch, send);
        run.pending = op;
        op.timeout = () -> {
            if (!owns(run) || run.pending != op || run.epoch != op.epoch) {
                stale(run, operation(kind), "operation_stale"); return;
            }
            if (!environment(run)) return;
            event(run, "ble_operation", "operation", operation(kind), "phase", "timeout",
                "durationMs", elapsed(op.startedAt), "ctrl", send == null ? -1 : send.command,
                "bytes", op.bytes, "chunk", send == null ? 0 : send.chunkIndex + 1,
                "count", send == null ? 0 : send.chunkCount);
            if (kind == Kind.MTU) mtuFallback(run, op);
            else fail(run, kind == Kind.CONNECT ? "connect_timeout" : kind == Kind.DISCOVER ? "discover_timeout"
                : kind == Kind.WRITE ? "write_timeout" : kind == Kind.CCCD ? "notify_failed" : "rssi_timeout");
        };
        later(run, op.timeout, timeoutMs);
        return op;
    }

    private Pending expected(Run run, Kind kind, String operation) {
        Pending op = run.pending;
        if (op == null || op.kind != kind || op.epoch != run.epoch) {
            stale(run, operation, "operation_stale"); return null;
        }
        return op;
    }

    private void clear(Run run, Pending op) {
        if (run.pending != op) return;
        if (op.timeout != null) actor.removeCallbacks(op.timeout);
        op.timeout = null;
        if (op.value != null) { Arrays.fill(op.value, (byte) 0); op.value = null; }
        run.pending = null;
        run.epoch++;
    }

    private void stageLater(Run run, Runnable action) {
        long epoch = run.epoch;
        later(run, () -> {
            if (!owns(run) || run.epoch != epoch) { stale(run, "initialize", "operation_stale"); return; }
            if (!environment(run)) return;
            try { action.run(); }
            catch (SecurityException denied) { fail(run, "permission_denied"); }
            catch (RuntimeException failed) { fail(run, "gatt_error"); }
        }, 0);
    }

    private void register(Run run) {
        run.receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                if (intent == null) return;
                String action = intent.getAction();
                if (!BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action) && !BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) return;
                Intent copy = new Intent(intent);
                actor.postAtTime(() -> {
                    if (!owns(run)) { stale(run, "broadcast", "generation_stale"); return; }
                    if (!environment(run)) return;
                    try { broadcast(run, copy); }
                    catch (SecurityException denied) { fail(run, "permission_denied"); }
                    catch (RuntimeException failed) { fail(run, "gatt_error"); }
                }, run, SystemClock.uptimeMillis());
            }
        };
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        // 两个 action 是 protected broadcast；蓝牙栈可使用非 system UID，必须 EXPORTED。
        if (!environment(run)) return;
        if (Build.VERSION.SDK_INT >= 33)
            context.registerReceiver(run.receiver, filter, null, actor, Context.RECEIVER_EXPORTED);
        else context.registerReceiver(run.receiver, filter, null, actor);
        run.registered = true;
        event(run, "ble_operation", "operation", "registerReceiver", "phase", "completed", "status", 0);
    }

    private void broadcast(Run run, Intent intent) {
        if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) {
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
            if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF)
                fail(run, "bluetooth_disabled");
            return;
        }
        BluetoothDevice source = Build.VERSION.SDK_INT >= 33
            ? intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class)
            : intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        if (source == null || run.address == null || !run.address.equals(source.getAddress())) return;
        int announced = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1);
        int observed = run.device.getBondState();
        if (announced != observed || (observed != BluetoothDevice.BOND_NONE
                && observed != BluetoothDevice.BOND_BONDING && observed != BluetoothDevice.BOND_BONDED)) return;
        int previous = run.bond;
        run.bond = observed;
        event(run, "ble_bond", "operation", "bondStateChanged", "phase", "observed", "status", 0,
            "previous", previous, "durationMs", run.bondStartedAt > 0 ? elapsed(run.bondStartedAt) : 0);
        if (run.pairing && observed == BluetoothDevice.BOND_BONDED) { bonded(run); return; }
        if (run.pairing && observed == BluetoothDevice.BOND_BONDING) run.bondingObserved = true;
        if (run.pairing && observed == BluetoothDevice.BOND_NONE && (run.bondingObserved
                || intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1) == BluetoothDevice.BOND_BONDING)) {
            fail(run, "bond_failed"); return;
        }
        publish(run, run.state);
    }

    private void bonded(Run run) {
        if (!run.pairing || !environment(run)) return;
        if (run.bondTimeout != null) actor.removeCallbacks(run.bondTimeout);
        run.bondTimeout = null;
        run.pairing = false;
        run.bondingObserved = false;
        run.bondEpoch++;
        ArrayList<Done> waiters = new ArrayList<>(run.bondWaiters);
        run.bondWaiters.clear();
        event(run, "ble_bond", "operation", "pair", "phase", "completed", "status", 0, "durationMs", elapsed(run.bondStartedAt));
        publish(run, run.state);
        for (Done done : waiters) finishDone(run, done, environment(run));
        pumpLater(run);
    }

    private void guard(Run run) {
        later(run, () -> { if (environment(run)) guard(run); }, GUARD_MS);
    }

    private void postOperation(Run run, BluetoothGatt source, Kind kind, String operation, Runnable action) {
        requireActor();
        // connectGatt 指定 actor，故可在回调到达时冻结操作 epoch，而非晚到时误认下一块。
        Pending observed = run.pending;
        post(run, source, operation, () -> {
            if (observed == null || observed.kind != kind || run.pending != observed || run.epoch != observed.epoch) {
                stale(run, operation, "operation_stale"); return;
            }
            action.run();
        });
    }

    private void post(Run run, BluetoothGatt source, String operation, Runnable action) {
        requireActor();
        actor.postAtTime(() -> {
            if (!accept(run, source, operation)) return;
            try { action.run(); }
            catch (SecurityException denied) { fail(run, "permission_denied"); }
            catch (RuntimeException failed) { fail(run, "gatt_error"); }
        }, run, SystemClock.uptimeMillis());
    }

    private boolean accept(Run run, BluetoothGatt source, String operation) {
        if (!owns(run) || source == null || source != run.gatt) {
            stale(run, operation, owns(run) ? "gatt_stale" : "generation_stale");
            return false; // 旧回调只记录；绝不按 source 去 close，不能误关新 GATT。
        }
        return environment(run);
    }

    private boolean permissions() {
        if (Build.VERSION.SDK_INT >= 31)
            return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
            && context.checkSelfPermission(Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean environment(Run run) {
        if (!owns(run)) return false;
        if (!isActive()) { end(run, null, false); return false; }
        try {
            if (!permissions()) { fail(run, "permission_denied"); return false; }
            if (run.adapter == null) { fail(run, "bluetooth_unavailable"); return false; }
            if (!run.adapter.isEnabled()) { fail(run, "bluetooth_disabled"); return false; }
            // 蓝牙 getter 本身也可能跨 Binder；回到副作用调用点前再核对车主/前台与权限。
            if (!owns(run)) return false;
            if (!permissions()) { fail(run, "permission_denied"); return false; }
            if (!isActive()) { end(run, null, false); return false; }
            return true;
        } catch (SecurityException denied) { fail(run, "permission_denied"); }
        catch (RuntimeException failed) { fail(run, "gatt_error"); }
        return false;
    }

    private boolean isActive() {
        try { return active.getAsBoolean(); }
        catch (RuntimeException failed) { return false; }
    }

    private boolean owns(Run run) { return run != null && !closed && current == run && generation == run.generation && !run.released; }

    private void publish(Run run, String state) {
        if (!environment(run)) return;
        run.state = state;
        event(run, "ble_state", "operation", "state", "phase", state);
        callListener(run, "state", () -> listener.state(state, run.bond, run.rssi));
    }

    private void callListener(Run run, String operation, Runnable action) {
        if (!environment(run)) return;
        try { action.run(); }
        catch (RuntimeException failed) { listenerError(run, operation); }
    }

    private void fail(Run run, String reason) { if (owns(run)) end(run, reason, true); }

    private long end(Run run, String reason, boolean publish) {
        if (run != null && current != run) return generation;
        current = null;
        long endedAt = ++generation;
        List<Done> completions = run == null ? new ArrayList<>() : release(run);
        if (run != null) {
            event(run, reason == null ? "ble_cancel" : "ble_failure", "operation", "close", "phase", "cancelled",
                "reason", reason == null ? "cancelled" : reason, "status", reason == null ? 0 : -1,
                "durationMs", elapsed(reason != null && reason.startsWith("bond_") && run.bondStartedAt > 0
                    ? run.bondStartedAt : run.startedAt));
            if (publish && isActive() && generation == endedAt && current == null) {
                try { listener.state("cancelled", run.bond, run.rssi); }
                catch (RuntimeException failed) { listenerError(run, "state"); }
                if (reason != null && isActive() && generation == endedAt && current == null) {
                    try { listener.failed(reason); }
                    catch (RuntimeException failed) { listenerError(run, "failed"); }
                }
            }
        }
        // 作废后仍必须每个 consumer 恰好一次 false；它们不能让已释放旧轮恢复。
        for (Done done : completions) finishDone(run, done, false);
        return endedAt;
    }

    private List<Done> release(Run run) {
        ArrayList<Done> completions = new ArrayList<>();
        if (run.released) return completions;
        run.released = true;
        run.linked = false;
        run.ready = false;
        run.state = "cancelled";
        run.epoch++;
        run.bondEpoch++;
        actor.removeCallbacksAndMessages(run); // 只清本轮 token，不能清共享 actor 的其他任务。
        if (run.pending != null) {
            if (run.pending.value != null) Arrays.fill(run.pending.value, (byte) 0);
            run.pending.timeout = null;
            run.pending.value = null;
            run.pending = null;
        }
        while (!run.queue.isEmpty()) {
            Send send = run.queue.removeFirst();
            Arrays.fill(send.encoded, (byte) 0);
            completions.add(send.done);
        }
        completions.addAll(run.bondWaiters);
        run.bondWaiters.clear();
        run.pairing = false;
        run.bondingObserved = false;
        run.bondTimeout = null;
        run.pumpScheduled = false;
        for (byte[] bytes : run.notifications) Arrays.fill(bytes, (byte) 0);
        run.notifications.clear();
        run.stream.clear();
        if (run.registered) {
            run.registered = false;
            try { context.unregisterReceiver(run.receiver); }
            catch (RuntimeException ignored) { event(run, "ble_release", "operation", "unregisterReceiver", "phase", "rejected", "status", -1); }
        }
        run.receiver = null;
        BluetoothGatt gatt = run.gatt;
        run.gatt = null;
        if (gatt != null) {
            try {
                // 仍有授权才取消本地通知订阅；不另发 CCCD 写，不取消或删除系统 bond。
                if (run.notificationEnabled && isActive() && permissions()) gatt.setCharacteristicNotification(run.notify, false);
            } catch (RuntimeException ignored) { event(run, "ble_release", "operation", "unsubscribe", "phase", "rejected", "status", -1); }
            closeGatt(run, gatt);
        }
        run.notificationEnabled = false;
        run.write = null;
        run.notify = null;
        run.cccd = null;
        run.device = null;
        run.adapter = null;
        run.address = null;
        return completions;
    }

    private void closeGatt(Run run, BluetoothGatt gatt) {
        // active 每次都检查。disconnect/close 是作废后的强制资源清理：失活/撤权也必须各自尝试。
        // 它们不是新业务操作，不能因 active=false 留住旧连接，更不能调用任何取消系统 bond 的接口。
        boolean authorized = isActive();
        try {
            gatt.disconnect();
            event(run, "ble_release", "operation", "disconnect", "phase", "completed", "status", 0,
                "reason", authorized ? "cleanup_active" : "cleanup_inactive");
        } catch (SecurityException denied) { event(run, "ble_release", "operation", "disconnect", "phase", "rejected", "reason", "permission_denied"); }
        catch (RuntimeException ignored) { event(run, "ble_release", "operation", "disconnect", "phase", "rejected", "reason", "gatt_error"); }
        authorized = isActive();
        try {
            gatt.close();
            event(run, "ble_release", "operation", "close", "phase", "completed", "status", 0,
                "reason", authorized ? "cleanup_active" : "cleanup_inactive");
        } catch (SecurityException denied) { event(run, "ble_release", "operation", "close", "phase", "rejected", "reason", "permission_denied"); }
        catch (RuntimeException ignored) { event(run, "ble_release", "operation", "close", "phase", "rejected", "reason", "gatt_error"); }
    }

    private void finishDone(Run run, Done done, boolean success) {
        if (done.fired) return;
        done.fired = true;
        Consumer<Boolean> consumer = done.consumer;
        done.consumer = null;
        if (consumer == null) return;
        try { consumer.accept(success); }
        catch (RuntimeException failed) { listenerError(run, "complete"); }
    }

    private void reject(Run run, Done done, String operation, String reason, int command) {
        event(run, "ble_rejected", "operation", operation, "phase", "rejected", "reason", reason, "ctrl", command);
        finishDone(run, done, false);
    }

    private void listenerError(Run run, String operation) {
        event(run, "ble_listener_error", "operation", operation, "phase", "exception", "reason", "listener_exception");
    }

    private void queueEvent(Run run, String phase, int command, int bytes) {
        // 约定 count 在 queue 事件表示队列深度，write 事件表示总块数；不添加隐私/任意字段。
        event(run, "ble_queue", "operation", "queue", "phase", phase, "ctrl", command, "bytes", bytes, "count", run.queue.size());
    }

    private void stale(Run run, String operation, String reason) {
        event(run, "ble_stale", "operation", operation, "phase", "stale", "reason", reason);
    }

    private void event(Run run, String type, Object... fields) {
        if (journal == null) return;
        try {
            JSONObject details = new JSONObject().put("generation", run == null ? generation : run.generation)
                .put("bondState", run == null ? BluetoothDevice.BOND_NONE : run.bond)
                .put("mtu", run == null ? DEFAULT_MTU : run.mtu);
            for (int n = 0; n + 1 < fields.length; n += 2) {
                String key = (String) fields[n];
                if (fieldAllowed(key)) details.put(key, fields[n + 1]);
            }
            journal.event(type, details);
        } catch (Exception ignored) { /* 日志失败不能改变车辆操作，也不回显异常消息里的 MAC/物料。 */ }
    }

    private static boolean fieldAllowed(String key) {
        return switch (key) {
            case "operation", "phase", "ctrl", "bytes", "status", "bondState", "mtu", "chunk", "count",
                "generation", "durationMs", "newState", "previous", "reason" -> true;
            default -> false;
        };
    }

    /**
     * 出向白名单。必须与 {@link InductiveKeyManager} 真正会发的指令一一对应：
     * 少写一个不会报错，只会在运行时被 {@code reject(..., "unsupported_command")} 静默拦掉。
     * <p>2026-11-06 实车日志就踩了这个坑——Manager 已经发 114，白名单没放行，
     * 仪表数据链路在蓝牙层就失败了（还被误报成 {@code operation_not_ready}）。
     * <p>仍然不包含 lock_control(103) 等任何实际车控指令——除非调试台显式打开下面的开关。
     */
    private static boolean allowed(int command) {
        // 调试台是用户明确授权的调试能力：他要求能对任意 ctrl 发原始帧，白名单在这一层没有
        // 中间地带（放行一半反而更难解释"这个码为什么发不出去"）。因此这里不是"放开安全边界"，
        // 而是把判断权交给那条唯一会置位的路径，见 setDebugAllowAll。
        if (DEBUG_ALLOW_ALL) return true;
        return command == InductiveKeyCodec.AUTH || command == InductiveKeyCodec.RESPONSE
            || command == InductiveKeyCodec.BIND || command == InductiveKeyCodec.BROADCAST
            || command == InductiveKeyCodec.PERIOD || command == InductiveKeyCodec.PAIR_QUERY
            || command == InductiveKeyCodec.VIRTUAL;
    }

    /**
     * 调试台全放行开关。默认关闭，只在调试台 Activity 存活期间打开，退出必须复位。
     *
     * <p>为什么必须是 static volatile 而不是实例字段：白名单跑在 {@link #allowed} 这个纯静态判断里，
     * 而 {@code send()} 在 actor 线程执行、开关在 UI 线程写，跨线程必须可见；static 是因为
     * 调试台可能换过好几轮 BLE 会话（每轮一个新 client），开关只应有一份，不能随会话重建失忆。
     *
     * <p>风险自担边界：打开后 {@link BtDebugCommands} 里 DANGER 级的 103/113/10/12/19 都能发出去。
     * 这些帧会真动车（锁车、改充电电流、远程车控、写车机音效），所以复位不能靠 GC 或超时兜底——
     * 由调试台 {@code onStop} 无条件调用 {@code setDebugAllowAll(false)}，并同时断开 BLE。
     */
    private static volatile boolean DEBUG_ALLOW_ALL;

    /** 只给调试台调用；传 false 是必须做的收尾，不是可选项。 */
    static void setDebugAllowAll(boolean value) { DEBUG_ALLOW_ALL = value; }

    /** 调试台退出自检/日志用：当前是否处于全放行状态。 */
    static boolean debugAllowAll() { return DEBUG_ALLOW_ALL; }

    private static String operation(Kind kind) {
        return switch (kind) {
            case CONNECT -> "connectGatt";
            case DISCOVER -> "discoverServices";
            case MTU -> "requestMtu";
            case CCCD -> "writeDescriptor";
            case WRITE -> "writeCharacteristic";
            case RSSI -> "readRemoteRssi";
        };
    }

    private static long elapsed(long startedAt) { return Math.max(0, SystemClock.elapsedRealtime() - startedAt); }
    private void later(Run run, Runnable action, long delay) { actor.postAtTime(action, run, SystemClock.uptimeMillis() + delay); }
    private void requireActor() {
        if (Thread.currentThread() != actor.getLooper().getThread()) throw new IllegalStateException("actor_thread_required");
    }
}
