package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** 感应钥匙前台会话。云开关、系统 bond、认证、登记分别记账，不自动开锁。 */
final class InductiveKeyManager implements AutoCloseable {
    interface Listener { void changed(JSONObject value); }
    interface ReadSampleListener { void sample(JSONObject values, JSONObject times, String source); }
    /** 只读录制的实时链路票据；不复用有节流的界面 connected 缓存。 */
    static final class ReadLink {
        final long generation;
        final boolean connected;
        final long atNanos = SystemClock.elapsedRealtimeNanos();
        final long at = atNanos / 1_000_000L;
        ReadLink(long generation, boolean connected) { this.generation = generation; this.connected = connected; }
    }
    private volatile ReadLink readLink = new ReadLink(0, false);
    private volatile long readAuthorizedUntil;
    private Object readLinkLock = new Object();
    private java.util.function.Consumer<ReadLink> readLinkListener;
    void configureReadLink(Object lock, java.util.function.Consumer<ReadLink> listener) {
        if (!serviceReadOnly || lock == null || listener == null) throw new IllegalStateException("read_only_scope_required");
        readLinkLock = lock; readLinkListener = listener;
    }
    ReadLink readLink() { return readLink; }
    boolean readLinkCurrent(ReadLink expected) {
        long now = SystemClock.elapsedRealtime();
        return expected != null && expected == readLink && expected.connected && now >= authorizedAt
            && now < readAuthorizedUntil && !closed && scopeActive() && NativeStore.receiptState(session) == 1;
    }
    boolean admitReadLink(ReadLink expected, java.util.function.BooleanSupplier admission) {
        synchronized (readLinkLock) { return readLinkCurrent(expected) && admission.getAsBoolean(); }
    }
    private void updateReadLink(boolean connected, boolean retire) {
        ReadLink next;
        synchronized (readLinkLock) {
            if (!retire && readLink.connected == connected) return;
            next = new ReadLink(readLink.generation + 1, connected); readLink = next;
        }
        // 投影和 gap 入队均在最终受理小锁外；退役先变代，旧 GPS 不能抢在回调前落盘。
        if (readLinkListener != null) readLinkListener.accept(next);
    }
    private ReadSampleListener readSampleListener;
    void setReadSampleListener(ReadSampleListener listener) {
        if (!userEntry || !readOnly) throw new IllegalStateException("read_only_scope_required");
        readSampleListener = listener;
    }
    static final boolean SUPPORTED_BLE2 = false;
    private static final java.util.Map<Context, java.lang.ref.WeakReference<InductiveKeyManager>> TRANSPORT_OWNERS = new java.util.WeakHashMap<>();
    private static final java.util.concurrent.atomic.AtomicBoolean USER_LEASE = new java.util.concurrent.atomic.AtomicBoolean();
    static boolean transportBusy() {
        synchronized (TRANSPORT_OWNERS) {
            TRANSPORT_OWNERS.values().removeIf(value -> value.get() == null);
            return !TRANSPORT_OWNERS.isEmpty();
        }
    }
    private boolean acquireTransport() {
        synchronized (TRANSPORT_OWNERS) {
            java.lang.ref.WeakReference<InductiveKeyManager> held = TRANSPORT_OWNERS.get(context);
            if (held != null && held.get() != null) return false;
            TRANSPORT_OWNERS.put(context, new java.lang.ref.WeakReference<>(this)); return true;
        }
    }
    private void releaseTransport() {
        synchronized (TRANSPORT_OWNERS) {
            java.lang.ref.WeakReference<InductiveKeyManager> held = TRANSPORT_OWNERS.get(context);
            if (held != null && held.get() == this) TRANSPORT_OWNERS.remove(context);
        }
    }
    static boolean reserveUserTransport() { return USER_LEASE.compareAndSet(false, true); }
    static boolean userTransportBusy() { return USER_LEASE.get(); }
    static void releaseUserTransport() { USER_LEASE.set(false); }
    private static final int DASH_RESULT = 0xf3;
    // 114 openVirtual 的回执：官方收包侧按 Meter.DefaultResult{result:bool} 解析
    // （DecoderData.HandlerStatus=-14，按无符号字节即 0xf2；APK 日志文本仍写 HandlerStatus）。
    private static final int DEFAULT_RESULT = 0xf2;
    private final Context context;
    private final NativeStore.Session session;
    private final Handler actor;
    private final Listener listener;
    private final InductiveKeyJournal log;
    private final AtomicLong operation = new AtomicLong();
    private final ThreadPoolExecutor io = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(4), task -> { Thread t = new Thread(task, "inductive-key-io"); t.setDaemon(true); return t; });
    private volatile boolean foreground = true, closed;
    // 服务只读授权独立于 Activity 前台；只有本轮前台通知、身份回执仍有效时才可用。
    private volatile java.util.function.BooleanSupplier serviceReadScope;
    private volatile boolean serviceReadOnly;
    private final AtomicLong renewal = new AtomicLong();
    private volatile InductiveKeyCloud renewalCloud;
    private volatile boolean renewing;
    private String renewReason = "";
    private long lastRenewAttempt;
    private static final long AUTH_WINDOW_MS = 5 * 60_000L, RENEW_AFTER_MS = 4 * 60_000L;
    // 维护性复查（每秒 checkSession、每帧授权、续期回执）只认“持续失权”：单次瞬时抖动只丢帧并等下一轮，
    // 不终结整条订阅。否则一次身份读取抖动或续期窗口边界就会让仪表永久停机。
    private static final long VERIFY_GRACE_MS = 3_000L;
    private volatile long unverifiedAt;
    private volatile InductiveKeyCloud cloud;
    private InductiveKeyBleClient ble;
    private volatile InductiveVehicle vehicle;
    private JSONObject home = new JSONObject(), settings = new JSONObject();
    private String identity = "", state = "idle", reason = "";
    private int generation = -1, role = 1, bond1 = -1, bond2 = -1;
    private Boolean enabled, registered;
    private volatile long authorizedAt;
    private long telemetryAt;
    // 认证实际耗时（毫秒）：从发出 90 到收到 93 result=0。0 表示本轮没测到（未认证/换连接会清零）。
    // 调试台导出要拿它填头部的「认证完成」，否则那一栏永远是"未知"——而"认证慢还是协议慢"
    // 正是链路灯里的第一分叉。用 elapsedRealtime 而不是墙钟，避免改系统时间后出现负值。
    private long authMs;
    private long authStartedAt;
    // 最后一条 F3 的本地时刻；0 表示本轮从未收到，界面据此区分“开关成功”和“真的在推”。
    private long dashSeenAt;
    private volatile boolean ready;
    private boolean busy, authenticated, cloudRegistered, registrationVerified, telemetryRunning;
    // 只记合法空 F7 已接受本轮119；不等于车端可查询，更不等于近身开锁成功。
    private boolean bindAcknowledged, queryPartOfPair;
    private enum QueryState { NOT_QUERIED, PENDING, CONFIRMED, NOT_REGISTERED, SYNC_FAILED, UNCONFIRMED }
    private QueryState queryState = QueryState.NOT_QUERIED;
    private long queryTicket = -1;
    private boolean pairingMode, pairRequestOnly, pairRequestStarted;
    private Integer rssi;
    private JSONObject telemetry = new JSONObject(), fields = new JSONObject(), telemetryTimes = new JSONObject();
    private boolean transportReadyHandled, authenticationStarted, existingUserBond, bondedByPairOperation;
    private boolean staticTelemetrySeen;
    // 仪表数据（openVirtual/114）是独立会话：可单独开关，且必须能单独收回。
    // requested 在发出 114 时就置位（还没等到回执），因为车真的开始推 F3 本身就是开关生效的证据；
    // running 只用来区分“已确认”和“未确认但可能在推”，界面不把未确认说成成功。
    private boolean dashRequested, dashConfirmed;
    // 只保存一次用户关闭意图及其会话票据；不跨取消/切号重放，也不自动补发。
    private long dashStopTicket = -1;
    // F2 没有已验证的请求关联字段。退役开启等待后，不能拿迟到开启 ACK 确认关闭。
    private boolean dashAckUnowned;
    private Consumer<Boolean> authenticatedAction;
    private Consumer<InductiveKeyCodec.Frame> response;
    private InductiveKeyCodec.Frame earlyResponse;
    private boolean responseWritten;
    private long responseSequence, responseStartedAt;
    private int expectedCommand = -1, responseCommand = -1;
    private Runnable responseTimeout;
    // 调试台的原始帧窗口：只给人工排查用，不参与任何车控判断，也不落盘。
    private static final int DEBUG_FRAME_LIMIT = 200;
    private final ArrayDeque<JSONObject> debugFrames = new ArrayDeque<>();
    private long debugSeq;
    // 当前在等应答的调试帧条目与起始时刻；null 表示车上没有本调试台发出的待回执帧。
    // 用它把 rtt 归到正确的那条 tx，并保证超时/取消后界面不会永远停在"等应答"。
    private JSONObject debugPendingTx;
    private long debugPendingAt;
    // 收帧那一刻算好的 rtt；request() 的 consumer 回调里读它，避免把"等写完成"的时间算进往返。
    private long debugResponseRtt = -1;
    // 被 200 条窗口挤掉的帧数；只报数量，不保留内容。
    private long debugDropped;
    // snapshot 投影缓存：只有调试窗口内容真的变化时才重建（见 debugFrameSnapshot）。
    private JSONArray debugSnapshotCache;
    private boolean debugSnapshotDirty = true;
    // F3(DashResult) 约 6 Hz；5 秒没有新样本说明车已经不在推，旧车速不能代表现在。
    private static final long DEBUG_SPEED_MAX_AGE_MS = 5_000L;
    // 与界面侧同口径：允许 3 秒的时钟抖动，再往后就是"来自未来"的坏样本，按过期处理。
    // 少了这一条，把系统时间往回调就能让 now - sampledAt 变负、旧车速永远"新鲜"。
    private static final long DEBUG_SPEED_FUTURE_TOLERANCE_MS = 3_000L;
    // 与需求一致：> 3 km/h 视为"车在动"。不取 0 是为了容忍停车时的采样噪声。
    private static final double DEBUG_SPEED_LIMIT_KPH = 3;
    private long lastPublish;
    private Runnable scheduledPublish;
    private boolean userEntry, readOnly, supported2, capabilityResolved;
    private java.util.function.Function<NativeStore.Session, JSONArray> capabilityReader;

    /** 正式配对只开放2.0 BLE1；只读仪表按本人车辆/材料/BLE1授权，连手机标识也不创建。旧诊断保持兼容。 */
    void configureUserEntry(boolean readOnly, java.util.function.Function<NativeStore.Session, JSONArray> reader) {
        userEntry = true; this.readOnly = serviceReadOnly || readOnly; capabilityReader = reader;
    }

    InductiveKeyManager(Context c, NativeStore.Session session, Handler actor, Listener listener) {
        context = c.getApplicationContext(); this.session = session; this.actor = actor; this.listener = listener;
        log = InductiveKeyJournal.begin(context, session);
        event("session_start", json("testBuild", true, "automaticUnlockVerified", false));
    }

    /** 只给持有前台通知的录制服务；不能用此闸门授权登记、开关或手机标识创建。 */
    void configureServiceReadOnly(java.util.function.BooleanSupplier guard) {
        if (!userEntry || !readOnly || guard == null || serviceReadOnly) throw new IllegalStateException("read_only_scope_required");
        foreground = false; serviceReadOnly = true; serviceReadScope = guard;
    }

    private boolean scopeActive() {
        java.util.function.BooleanSupplier guard = serviceReadScope;
        if (guard == null) return !serviceReadOnly && foreground;
        try { return userEntry && readOnly && guard.getAsBoolean() && NativeStore.receiptState(session) == 1; }
        catch (RuntimeException revoked) { return false; }
    }

    /** 生命周期即时撤权，关闭 GATT 仍交给其 actor；不能重放已经取消的写操作。 */
    void setForeground(boolean value) {
        foreground = value;
        if (!value) {
            updateReadLink(false, true);
            serviceReadScope = null; operation.incrementAndGet(); renewal.incrementAndGet();
            InductiveKeyCloud pending = renewalCloud;
            if (pending != null) pending.cancel();
        }
    }

    private boolean active() {
        if (closed || !scopeActive() || session == null || !session.vehicleReady()) return false;
        long before = operation.get();
        boolean same = NativeStore.sameVehicle(context, session);
        // sameVehicle 可能等待身份锁；等待期间生命周期已撤权，返回后必须再读即时闸门。
        return same && !closed && scopeActive() && before == operation.get();
    }

    private boolean current(long ticket) {
        return operation.get() == ticket && active() && operation.get() == ticket && !closed && scopeActive();
    }

    private long nextOperation(long observed) {
        if (closed || !scopeActive() || !operation.compareAndSet(observed, observed + 1)) return -1;
        return observed + 1;
    }
    private boolean authorized() {
        long before = operation.get();
        long age = SystemClock.elapsedRealtime() - authorizedAt;
        boolean accepted = active() && ready && vehicle != null && vehicle.ownerVerified
            && age >= 0 && age < AUTH_WINDOW_MS && !NativeStore.vehicleAuthFailed(context, session);
        return accepted && !closed && scopeActive() && before == operation.get();
    }

    void refresh() {
        long observed = operation.get();
        if (!active()) { fail("stale_session"); return; }
        long ticket = nextOperation(observed);
        if (ticket < 0) { stale("refresh"); return; }
        resetTransport(); clearRegistrationFacts();
        ready = false; capabilityResolved = false; busy = true; state = "refreshing"; reason = "";
        event("refresh_start", json("operationId", ticket)); publish();
        submit(ticket, () -> {
            InductiveKeyCloud requests = new InductiveKeyCloud(session, log, () -> current(ticket));
            cloud = requests;
            try {
                InductiveKeyCloud.Result first = requests.home();
                if (!first.ok || !(first.data instanceof JSONObject)) { resultFailure(ticket, first); return; }
                InductiveKeyCloud.Result second = requests.settings();
                if (!second.ok || !(second.data instanceof JSONObject)) { resultFailure(ticket, second); return; }
                JSONObject fetchedHome = (JSONObject) first.data, fetchedSettings = (JSONObject) second.data;
                InductiveVehicle fetched = InductiveVehicle.parse(fetchedHome, fetchedSettings, session.vin,
                    session.vehicleAccountId, session.vehicleUid, System.currentTimeMillis());
                // 不持有身份锁做 Keystore 或 fsync；旧凭据/车辆在投递前再次检查，不能据缓存授权。
                final boolean capability = !userEntry || InductiveVehicle.supports2(fetchedHome, fetchedSettings,
                    capabilityReader == null || InductiveVehicle.supports2(fetchedHome, fetchedSettings, null)
                        ? null : capabilityReader.apply(session));
                if (!current(ticket)) return;
                String loadedIdentity = "";
                try { if (!readOnly && capability) loadedIdentity = InductiveKeyIdentity.getOrCreate(context); }
                catch (Exception unavailable) {
                    // 手机标识只影响登记，不能因损坏标识阻止用户关闭车辆级感应开关。
                    event("identity_unavailable", json("reason", "identity_storage_failed", "operationId", ticket));
                }
                final String ownIdentity = loadedIdentity;
                if (!current(ticket)) return;
                actor.post(() -> {
                    if (!current(ticket)) { stale("refresh"); return; }
                    home = copy(fetchedHome); settings = copy(fetchedSettings); vehicle = fetched; identity = ownIdentity;
                    generation = fetched.generation; enabled = cloudSwitch(home, settings); supported2 = capability; capabilityResolved = true;
                    // 2.0只约束配对，不可把有合法BLE1材料的本人车只读入口挡掉。
                    ready = !userEntry || (readOnly
                        ? fetched.ownerVerified && materialReady() && !fetched.ble1.isEmpty() : capability);
                    authorizedAt = SystemClock.elapsedRealtime(); readAuthorizedUntil = authorizedAt + AUTH_WINDOW_MS; busy = false;
                    if (fetched.ownerVerified) NativeStore.setVehicleAuthFailed(context, session, false);
                    registered = null; registrationVerified = false; cloudRegistered = false;
                    state = fetched.ownerVerified && ready ? "ready" : "error";
                    reason = !fetched.ownerVerified ? "owner_not_verified" : !ready
                        ? readOnly ? !materialReady() ? "material_encoding" : "missing_bluetooth_address" : "unsupported_2" : "";
                    event("refresh_result", json("ownerVerified", fetched.ownerVerified, "generation", generation,
                        "cloudEnabled", enabled, "materialReady", materialReady(), "idAvailable", !identity.isEmpty()));
                    publish();
                });
            } catch (Exception error) {
                actor.post(() -> { if (current(ticket)) fail(error instanceof IllegalArgumentException
                    ? "invalid_vehicle_data" : "identity_storage_failed"); });
            } finally { requests.close(); if (cloud == requests) cloud = null; }
        });
    }

    /** 续只读凭据不改变 operation：GATT 的 active 闭包捕获着连接票据，变代会静默拒收后续通知。 */
    void renewReadOnly() {
        if (!userEntry || !readOnly || renewing || busy) return;
        if (!authorized()) { renewReason = authorizationFailure(); publish(); return; }
        long now = SystemClock.elapsedRealtime();
        if (now - authorizedAt < RENEW_AFTER_MS || (lastRenewAttempt > 0 && now - lastRenewAttempt < 15_000L)) return;
        final long ticket = operation.get(), renewId = renewal.incrementAndGet();
        final InductiveVehicle previous = vehicle;
        lastRenewAttempt = now; renewing = true; renewReason = ""; publish();
        try { io.execute(() -> {
            InductiveKeyCloud requests = new InductiveKeyCloud(session, log, () -> currentRenewal(ticket, renewId));
            renewalCloud = requests;
            try {
                if (!currentRenewal(ticket, renewId)) return;
                InductiveKeyCloud.Result first = requests.home();
                if (!first.ok || !(first.data instanceof JSONObject)) { renewalFailure(ticket, renewId, first.auth, first.diagnostic()); return; }
                if (!currentRenewal(ticket, renewId)) return;
                InductiveKeyCloud.Result second = requests.settings();
                if (!second.ok || !(second.data instanceof JSONObject)) { renewalFailure(ticket, renewId, second.auth, second.diagnostic()); return; }
                if (!currentRenewal(ticket, renewId)) return;
                InductiveVehicle fetched = InductiveVehicle.parse((JSONObject) first.data, (JSONObject) second.data,
                    session.vin, session.vehicleAccountId, session.vehicleUid, System.currentTimeMillis());
                boolean same = sameReadMaterial(previous, fetched);
                actor.post(() -> {
                    if (!currentRenewal(ticket, renewId)) return;
                    renewing = false;
                    if (!same) { renewReason = "renew_material_changed"; publish(); return; }
                    // 响应跨越五分钟或身份撤权时不能复活旧认证；只延长仍属于同一只读链路的授权。
                    if (!authorized()) { renewReason = authorizationFailure(); publish(); return; }
                    authorizedAt = SystemClock.elapsedRealtime(); readAuthorizedUntil = authorizedAt + AUTH_WINDOW_MS; renewReason = ""; publish();
                });
            } catch (Exception invalid) { renewalFailure(ticket, renewId, false,
                invalid instanceof IllegalArgumentException ? "renew_material_changed" : "renew_failed"); }
            finally {
                requests.close(); if (renewalCloud == requests) renewalCloud = null;
                actor.post(() -> { if (renewal.get() == renewId) renewing = false; });
            }
        }); } catch (RuntimeException full) {
            renewing = false; renewReason = "renew_queue_full"; publish();
        }
    }

    private boolean currentRenewal(long ticket, long renewId) {
        return renewal.get() == renewId && current(ticket) && authorized() && renewal.get() == renewId;
    }
    private void renewalFailure(long ticket, long renewId, boolean auth, String failure) {
        actor.post(() -> {
            if (renewal.get() != renewId || !current(ticket)) return;
            renewing = false;
            if (auth) {
                ready = false; NativeStore.setVehicleAuthFailed(context, session, true); fail(failure);
            } else if (!authorized()) { renewReason = authorizationFailure(); publish(); }
            else { renewReason = failure; publish(); }
        });
    }
    private static boolean sameReadMaterial(InductiveVehicle before, InductiveVehicle after) {
        if (before == null || after == null || !before.ownerVerified || !after.ownerVerified
            || !before.vin.equals(after.vin) || !before.ownerId.equals(after.ownerId)
            || !before.ownerUid.equals(after.ownerUid) || !before.ble1.equals(after.ble1)
            || !before.ble2.equals(after.ble2) || !after.materialAvailable || after.ble1.isEmpty()) return false;
        JSONObject a = before.storageJson().optJSONObject("material"), b = after.storageJson().optJSONObject("material");
        if (a == null || b == null) return false;
        for (String key : new String[]{"key", "iv", "encryptValue"})
            if (!a.optString(key, "").equals(b.optString(key, ""))) return false;
        return true;
    }
    private String authorizationFailure() {
        return NativeStore.vehicleAuthFailed(context, session) ? "cloud_auth_expired" : "refresh_required";
    }

    void setEnabled(boolean value) {
        if (readOnly) { fail("read_only"); return; }
        if (busy) return;
        long observed = operation.get();
        if (!authorized()) { fail("refresh_required"); return; }
        // 车辆级开关，不是删除手机钥匙；绝不主动移除系统 bond。
        long ticket = nextOperation(observed);
        if (ticket < 0) { stale("switch"); return; }
        resetTransport(); busy = true;
        state = value ? "enabling" : "disabling"; reason = "";
        event("switch_requested", json("operationId", ticket, "enabled", value)); publish();
        submit(ticket, () -> {
            InductiveKeyCloud requests = new InductiveKeyCloud(session, log, () -> current(ticket) && authorized());
            cloud = requests;
            try {
                InductiveKeyCloud.Result reply = requests.setEnabled(value);
                if (!reply.ok) { resultFailure(ticket, reply); return; }
                // 写成功后回读开关，不用自己刚提交的值填服务器状态。
                InductiveKeyCloud.Result read = requests.settings();
                actor.post(() -> {
                    if (!current(ticket)) { stale("switch"); return; }
                    busy = false; registered = null; registrationVerified = false; queryState = QueryState.NOT_QUERIED;
                    if (read.auth) { ready = false; NativeStore.setVehicleAuthFailed(context, session, true); }
                    if (!read.ok || !(read.data instanceof JSONObject)) {
                        enabled = null; state = "error"; reason = "switch_unconfirmed";
                    } else {
                        JSONObject checked = (JSONObject) read.data;
                        try {
                            InductiveVehicle checkedOwner = InductiveVehicle.parse(home, checked, session.vin,
                                session.vehicleAccountId, session.vehicleUid, System.currentTimeMillis());
                            if (!checkedOwner.ownerVerified) { ready = false; fail("owner_not_verified"); return; }
                            vehicle = checkedOwner; generation = checkedOwner.generation;
                        } catch (IllegalArgumentException invalid) {
                            ready = false; fail("invalid_vehicle_data"); return;
                        }
                        settings = copy(checked); enabled = cloudSwitch(new JSONObject(), settings);
                        state = enabled != null && enabled == value ? "ready" : "error";
                        reason = state.equals("ready") ? "" : "switch_unconfirmed";
                    }
                    event("switch_result", json("desired", value, "cloudEnabled", enabled, "reason", reason)); publish();
                });
            } finally { requests.close(); if (cloud == requests) cloud = null; }
        });
    }

    void connect(int wantedRole) {
        if (busy) return;
        long observed = operation.get();
        if (wantedRole != 1) { fail("unsupported_ble2"); return; }
        if (!authorized() || !materialReady()) { fail("refresh_required"); return; }
        if (vehicle.ble1.isEmpty()) { fail("missing_bluetooth_address"); return; }
        long ticket = nextOperation(observed);
        if (ticket < 0) { stale("connect"); return; }
        resetTransport();
        registered = null; registrationVerified = false; queryState = QueryState.NOT_QUERIED;
        beginConnection(ticket, ok -> {
            if (!current(ticket)) return;
            busy = false; state = ok ? "ready" : "error"; publish();
        });
    }

    private void beginConnection(long ticket, Consumer<Boolean> action) {
        if ((!userEntry && USER_LEASE.get()) || !acquireTransport()) {
            fail("transport_busy"); return;
        }
        busy = true; state = "connecting"; reason = ""; role = 1; authenticated = false;
        authenticatedAction = action;
        ble = new InductiveKeyBleClient(context, actor, () -> current(ticket) && authorized(), log,
            new InductiveKeyBleClient.Listener() {
                @Override public void state(String value, int bond, Integer strength) {
                    if (!current(ticket)) return;
                    bond1 = bond; rssi = strength;
                    if ("cancelled".equals(value) || "disconnected".equals(value)) {
                        updateReadLink(false, true); authenticated = false; telemetryRunning = false; dashOff(); dashSeenAt = 0;
                    }
                    if (!authenticated) state = value;
                    publish();
                }
                @Override public void pairingRequested() {
                    if (current(ticket)) markPairRequestStarted(ticket);
                }
                @Override public void ready() {
                    if (!current(ticket)) return;
                    if (transportReadyHandled) { event("duplicate_ready", json("operationId", ticket)); return; }
                    transportReadyHandled = true;
                    // 正式页重连时先观察指定设备原有bond；只认证/展示，不把重连升级为登记。
                    bond1 = ble.bondState(); existingUserBond = userEntry && bond1 == 12;
                    // 已声明为 HID 的车辆按官方可读路径先完成系统 bond，再走认证。
                    // 标准1812服务“存在”不是当前广播证明，故只用独立的云配置判据。
                    if (pairingMode && cloudHid() && !existingUserBond) {
                        state = "bonding"; publish();
                        java.util.concurrent.atomic.AtomicBoolean completed = new java.util.concurrent.atomic.AtomicBoolean();
                        ble.pair(bonded -> {
                            if (!current(ticket) || !completed.compareAndSet(false, true)) return;
                            if (!bonded || ble.bondState() != 12) { fail("bond_failed"); return; }
                            bond1 = ble.bondState(); bondedByPairOperation = true;
                            event("system_bond", json("bondState", bond1, "operationId", ticket));
                            beginAuthentication(ticket);
                        });
                    } else beginAuthentication(ticket);
                }
                @Override public void frame(InductiveKeyCodec.Frame frame) {
                    if (!current(ticket)) return;
                    // 调试窗口要在下面的 finally 清零 payload 之前抄走字节；放 try 之外是为了
                    // 连被 early-return 丢掉的帧（如无主 F2）也能在窗口里看到原样。
                    debugObserve(frame);
                    try {
                        if (frame.command == DEFAULT_RESULT && dashAckUnowned) {
                            event("unexpected_frame", json("ctrl", frame.command, "reason", "ack_unowned"));
                            return;
                        }
                        if (response != null && frame.command == expectedCommand) {
                            if (!responseWritten) {
                                if (earlyResponse == null) earlyResponse = new InductiveKeyCodec.Frame(
                                    frame.command, frame.payload, frame.checksum);
                                else event("duplicate_response", json("ctrl", frame.command));
                            } else deliverResponse(frame);
                            return;
                        }
                        // FD 由 124 触发，F3 由 114 触发：两个开关各自只认自己的数据类型。
                        // 以前 F3 必须搭 telemetryRunning，导致只开仪表数据时 F3 被当成意外帧丢掉。
                        // 用 dashRequested 而不是 dashConfirmed 判断：114 尚未实捕，车端可能不回 ACK
                        // 却已经在推 F3，此时收到的数据本身就是最硬的证据，不能因为缺回执就丢弃。
                        boolean periodFrame = frame.command == InductiveKeyCodec.PERIOD_RESULT && telemetryRunning;
                        boolean dashFrame = frame.command == DASH_RESULT && dashRequested;
                        if (authenticated && (periodFrame || dashFrame)) {
                            // 单帧授权复查失败只丢这一帧：续期窗口边界上 authorized() 会短暂为假，
                            // 之前直接 fail 会让仪表在收到灯效数据后几秒内永久断开。持续失权交给 checkSession 收敛。
                            if (!authorized()) { lapsedPersistently("refresh_required"); return; }
                            verifiedNow();
                            JSONObject decoded = InductiveKeyTelemetry.decode(frame.command, frame.payload);
                            JSONObject metrics = decoded.optJSONObject("telemetry"), raw = decoded.optJSONObject("fields");
                            if (raw == null || raw.has("error") || metrics == null || metrics.length() == 0) {
                                event("telemetry_invalid", json("ctrl", frame.command,
                                    "reason", raw == null ? "invalid_schema" : raw.optString("error", "no_verified_fields"),
                                    "fields", raw)); return;
                            }
                            // 每个字段有自己的时间，不让新电压回报把旧车速变成“实时”。
                            long sampledAt = System.currentTimeMillis();
                            JSONObject merged = copy(telemetry);
                            java.util.Iterator<String> keys = metrics.keys();
                            try {
                                while (keys.hasNext()) {
                                    String key = keys.next(); merged.put(key, metrics.opt(key)); telemetryTimes.put(key, sampledAt);
                                }
                            } catch (Exception invalid) { event("telemetry_invalid", json("reason", "invalid_schema")); return; }
                            telemetry = merged; fields = copy(raw); telemetryAt = sampledAt;
                            if (frame.command == DASH_RESULT) { staticTelemetrySeen = true; dashSeenAt = sampledAt; }
                            if (staticTelemetrySeen) {
                                try { fields.put("unitsVerified", false).put("status", "static_schema_unverified"); }
                                catch (Exception ignored) { }
                            }
                            event("telemetry", json("ctrl", frame.command, "bytes", frame.payload.length,
                                "checksum", frame.checksum, "fields", fields, "telemetry", metrics));
                            if (readSampleListener != null && current(ticket) && authorized() && ble != null && ble.connected()) {
                                updateReadLink(true, false);
                                JSONObject sampledTimes = new JSONObject();
                                java.util.Iterator<String> sampledKeys = metrics.keys();
                                try { while (sampledKeys.hasNext()) sampledTimes.put(sampledKeys.next(), sampledAt); }
                                catch (Exception ignored) { }
                                try { readSampleListener.sample(copy(metrics), sampledTimes, periodFrame ? "ble_period" : "ble_dash"); }
                                catch (RuntimeException failed) { event("listener_failed", json("reason", "sample_unavailable")); }
                            }
                            publish(); return;
                        }
                        event("unexpected_frame", json("ctrl", frame.command, "bytes", frame.payload.length,
                            "waiting", expectedCommand, "authenticated", authenticated));
                    } catch (IllegalArgumentException invalid) { fail("response_invalid"); }
                    finally { Arrays.fill(frame.payload, (byte) 0); }
                }
                @Override public void failed(String failure) { if (current(ticket)) fail(failure); }
            });
        event("connect_start", json("operationId", ticket, "role", role));
        ble.connect(vehicle.ble1, 1); publish();
    }

    private void beginAuthentication(long ticket) {
        if (!current(ticket)) return;
        if (authenticationStarted) { event("duplicate_auth_start", json("operationId", ticket)); return; }
        authenticationStarted = true;
        state = "authenticating";
        authStartedAt = SystemClock.elapsedRealtime();
        byte[] materialBytes;
        try { materialBytes = InductiveKeyCodec.hex(material().optString("encryptValue"), 128); }
        catch (IllegalArgumentException bad) { fail("material_encoding"); return; }
        if (materialBytes.length != 64) {
            Arrays.fill(materialBytes, (byte) 0); fail("material_encoding"); return;
        }
        byte[] body = InductiveKeyCodec.bytesField(1, materialBytes); Arrays.fill(materialBytes, (byte) 0);
        event("auth_start", json("operationId", ticket, "bytes", body.length));
        request(ticket, InductiveKeyCodec.AUTH, body, InductiveKeyCodec.CHALLENGE, 10_000L, challenge -> {
            byte[] encrypted = InductiveKeyCodec.bytes(InductiveKeyCodec.protobuf(challenge.payload), 1);
            if (encrypted == null) { fail("challenge_invalid"); return; }
            byte[] reply;
            try { reply = InductiveKeyCodec.challenge(InductiveKeyCodec.utf8(encrypted), material().optString("key")); }
            catch (Exception invalid) { fail("challenge_invalid"); return; }
            finally { Arrays.fill(encrypted, (byte) 0); }
            request(ticket, InductiveKeyCodec.RESPONSE, reply, InductiveKeyCodec.AUTH_RESULT, 10_000L, result -> {
                Map<Integer, InductiveKeyCodec.Value> values = InductiveKeyCodec.protobuf(result.payload);
                // 不拿缺省 result=0 授权注册：本批认证成功的真帧明确带 08 00。
                long authStatus = InductiveKeyCodec.number(values, 1, -1);
                if (authStatus != 0) {
                    event("auth_result", json("accepted", false, "result", authStatus, "operationId", ticket,
                        "durationMs", Math.max(0, SystemClock.elapsedRealtime() - authStartedAt)));
                    fail("ble_auth_rejected_status_" + (authStatus < 0 ? "unknown" : authStatus)); return;
                }
                authenticated = true; state = "ready";
                // 90→93 的实测往返。只在成功路径记：失败时那段时间是"失败前耗时"，混进同一个字段
                // 会让人以为认证成功过。
                if (authStartedAt > 0) authMs = Math.max(0, SystemClock.elapsedRealtime() - authStartedAt);
                authStartedAt = 0;
                updateReadLink(ble != null && ble.connected() && authorized(), false);
                event("auth_result", json("accepted", true, "result", authStatus, "durationMs", authMs, "operationId", ticket));
                Consumer<Boolean> completed = authenticatedAction; authenticatedAction = null;
                if (completed != null) completed.accept(true);
                publish();
            });
        });
        publish();
    }

    /** 用户显式发起配对，逐步记实证；任何一步超时都保留已完成步骤，不补发写指令。 */
    void pair(int wantedGeneration) { pair(wantedGeneration, false); }

    /** 仅发起；保留所有安全闸门，不自动查询或声明车辆登记/开锁验证成功。 */
    void requestPairOnly(int wantedGeneration) {
        pairRequestStarted = false;
        pair(wantedGeneration, true);
    }

    private void markPairRequestStarted(long ticket) {
        if (!pairRequestOnly || !current(ticket) || pairRequestStarted) return;
        pairRequestStarted = true;
        event("pair_request_started", json("operationId", ticket, "phase", "requested", "accepted", true));
        publish();
    }

    private void pair(int wantedGeneration, boolean requestOnly) {
        if (readOnly || (userEntry && !supported2)) { fail(readOnly ? "read_only" : "unsupported_2"); return; }
        if (busy) return;
        long observed = operation.get();
        if (wantedGeneration != 2) { fail("unsupported_ble2"); return; }
        if (!authorized() || !materialReady() || identity.isEmpty()) { fail("refresh_required"); return; }
        if (!Boolean.TRUE.equals(enabled)) { fail("enable_first"); return; }
        long ticket = nextOperation(observed);
        if (ticket < 0) { stale("pair"); return; }
        resetTransport(); clearRegistrationFacts(); pairingMode = true; pairRequestOnly = requestOnly;
        event("pair_start", json("operationId", ticket, "generation", 2));
        beginConnection(ticket, ok -> {
            if (!ok || !current(ticket)) return;
            // 119前再守一次：原有bond不重复bind/save；本轮刚完成HID bond仍走原配对顺序。
            if (userEntry && (existingUserBond || (ble.bondState() == 12 && !bondedByPairOperation))) {
                bond1 = ble.bondState(); pairingMode = false; busy = false; state = "ready"; reason = "";
                event("existing_bond_connected", json("operationId", ticket, "systemBonded", bond1 == 12));
                publish(); return;
            }
            state = "registering";
            byte[] own = InductiveKeyCodec.hex(identity, 8);
            byte[] body = InductiveKeyCodec.bytesField(1, own); Arrays.fill(own, (byte) 0);
            request(ticket, InductiveKeyCodec.BIND, body, 0xf7, 8_000L, ack -> {
                if (ack.payload.length != 0) { fail("bind_ack_invalid"); return; }
                // f7 是指令已接收，不是device_id可查询或近身开锁证据。
                bindAcknowledged = true;
                event("bind_ack", json("operationId", ticket, "accepted", true));
                afterBind(ticket);
            });
        });
    }

    /** 云配置已 HID 时不重复写120；普通广播迁移只接受明确HID业务回执。 */
    private void afterBind(long ticket) {
        if (cloudHid()) { registerCloud(ticket); return; }
        state = "broadcast_setting"; publish();
        request(ticket, InductiveKeyCodec.BROADCAST, InductiveKeyCodec.intField(1, 2), 0xf8,
            6_000L, hid -> {
                // 静态状态机 data=1 是 HID 成功、17是失败；空f8或0不能当作HID成功。
                long status;
                if (hid.payload.length == 1) status = hid.payload[0] & 255;
                else status = InductiveKeyCodec.number(InductiveKeyCodec.protobuf(hid.payload), 1, -1);
                if (status != 1) { fail("broadcast_rejected"); return; }
                event("broadcast_ack", json("result", status, "operationId", ticket));
                state = "bonding"; publish();
                java.util.concurrent.atomic.AtomicBoolean completed = new java.util.concurrent.atomic.AtomicBoolean();
                ble.pair(bonded -> {
                    if (!current(ticket) || !completed.compareAndSet(false, true)) return;
                    if (!bonded || ble.bondState() != 12) { fail("bond_failed"); return; }
                    bond1 = ble.bondState();
                    event("system_bond", json("bondState", bond1, "operationId", ticket));
                    registerCloud(ticket);
                });
            });
    }

    private boolean cloudHid() { return "1".equals(home.optString("broadcastType", "")); }

    private void registerCloud(long ticket) {
        state = "registering_cloud"; publish();
        submit(ticket, () -> {
            InductiveKeyCloud requests = new InductiveKeyCloud(session, log, () -> current(ticket) && authorized());
            cloud = requests;
            try {
                InductiveKeyCloud.Result saved = requests.register(2, identity);
                actor.post(() -> {
                    if (!current(ticket)) { stale("save"); return; }
                    if (!saved.ok) {
                        if (saved.auth) { ready = false; NativeStore.setVehicleAuthFailed(context, session, true); }
                        fail(saved.reason); return;
                    }
                    cloudRegistered = true;
                    event("cloud_registered", json("operationId", ticket, "generation", 2));
                    if (pairRequestOnly) {
                        // 系统/写入/云端受理均不等于车辆查询核验；保留未知状态。
                        pairingMode = false; busy = false; state = "ready"; reason = "";
                        event("pair_request_complete", json("operationId", ticket, "phase", "requested"));
                        publish();
                    } else query(ticket, true);
                });
            } finally { requests.close(); if (cloud == requests) cloud = null; }
        });
    }

    void queryPairStatus() {
        if (readOnly) { fail("read_only"); return; }
        if (busy) return;
        if (identity.isEmpty()) { fail("identity_storage_failed"); return; }
        if (!authorized() || !authenticated || ble == null || !ble.connected()) { fail("connect_first"); return; }
        busy = true; query(operation.get(), false);
    }

    private void query(long ticket, boolean partOfPair) {
        if (!current(ticket)) return;
        // 新查询不能沿用上次true；写入成功/云登记/系统bond都不能代替当前FF核验。
        registered = null; registrationVerified = false;
        queryState = QueryState.PENDING; queryPartOfPair = partOfPair; queryTicket = ticket;
        state = "querying"; reason = "";
        byte[] own = InductiveKeyCodec.hex(identity, 8);
        byte[] payload = InductiveKeyCodec.join(InductiveKeyCodec.intField(1, role), InductiveKeyCodec.bytesField(2, own));
        Arrays.fill(own, (byte) 0);
        event("query_start", queryFacts(ticket, "", partOfPair));
        publish();
        request(ticket, InductiveKeyCodec.PAIR_QUERY, payload, 0xff, 6_000L, frame -> {
            Map<Integer, InductiveKeyCodec.Value> values = InductiveKeyCodec.protobuf(frame.payload);
            long returnedRole = InductiveKeyCodec.number(values, 1, -1);
            long result = InductiveKeyCodec.number(values, 2, -1);
            // PairStatusResult.result 是 proto3 默认为0；仅在有正确 ble_type 的非空合法消息中接受省略。
            if (returnedRole == role && !values.containsKey(2)) result = 0;
            if (returnedRole != role || result < 0 || result > 2) { fail("pair_status_invalid"); return; }
            registered = result == 0; registrationVerified = result == 0; pairingMode = false;
            queryState = result == 0 ? QueryState.CONFIRMED : result == 1 ? QueryState.NOT_REGISTERED : QueryState.SYNC_FAILED;
            busy = false; state = result == 0 ? "ready" : "error";
            reason = result == 0 ? "" : result == 1 ? "vehicle_not_registered" : "pair_sync_failed";
            event("pair_query_result", json("operationId", ticket, "role", role, "result", result,
                "cloudRegistered", cloudRegistered, "systemBonded", bond1 == 12, "partOfPair", partOfPair));
            publish();
        });
    }

    private JSONObject queryFacts(long ticket, String failure, boolean partOfPair) {
        // 诊断只给角色与标识字节数，绝不记录手机标识/认证材料的原文或十六进制。
        return json("operationId", ticket, "reason", failure, "role", role, "partOfPair", partOfPair,
            "bindAcknowledged", bindAcknowledged, "cloudRegistered", cloudRegistered,
            "systemBonded", bond1 == 12, "identityLength", identity.length() / 2);
    }

    void startTelemetry() {
        if (busy || telemetryRunning) return;
        if (!authorized() || !authenticated || ble == null || !ble.connected()) { fail("connect_first"); return; }
        long ticket = operation.get(); busy = true; state = "subscribing";
        request(ticket, InductiveKeyCodec.PERIOD, InductiveKeyCodec.intField(1, 1), 0xfc, 6_000L, ack -> {
            if (ack.payload.length != 0) { fail("subscription_ack_invalid"); return; }
            telemetryRunning = true; busy = false; state = "ready";
            event("telemetry_started", json("operationId", ticket)); publish();
        });
        publish();
    }

    void stopTelemetry() {
        if (!telemetryRunning || busy) return;
        if (!authenticated || ble == null || !ble.connected()) { telemetryRunning = false; publish(); return; }
        long ticket = operation.get(); busy = true;
        // proto3 bool/uint=0 的编码是空消息，实捕官方发送7c零长度关闭周期上报。
        request(ticket, InductiveKeyCodec.PERIOD, new byte[0], 0xfc, 6_000L, ack -> {
            if (ack.payload.length != 0) {
                long result = InductiveKeyCodec.number(InductiveKeyCodec.protobuf(ack.payload), 1, -1);
                if (result != 0 && result != 16) { fail("subscription_ack_invalid"); return; }
            }
            telemetryRunning = false; busy = false; state = "ready";
            event("telemetry_stopped", json("operationId", ticket)); publish();
        });
    }

    void readRssi() { if (ble != null && ble.connected() && authorized()) ble.readRssi(); }

    /**
     * 调试台的受控发送入口。唯一一条能发任意 ctrl 的路径，所有越权点都收在这里，
     * 上层 Activity 只负责收集参数和展示 {@link #snapshot()} 里的 debugFrames。
     *
     * <p>必须从 actor 线程调用：{@code busy}/{@code response}/{@code telemetry} 都只由 actor 持有，
     * 跨线程进来会和单飞槽竞争（与其它 public 入口的隐含约定一致，这里显式检查一次）。
     *
     * <p>应答约定：{@code onResult} 只在车端回了 {@code expectAck} 时带真实帧回调；
     * {@code expectAck=0} 时以 {@code null} 表示"写完成、不等应答"。闸门拦截与写失败走 {@code fail()}，
     * 不回调——失败原因在 snapshot 的 {@code reason} 里，避免把"没发出去"伪装成"发出去没回"。
     *
     * @param expectAck 期望应答 ctrl，0 表示不占用单飞应答槽（只等 GATT 写完成）
     * @param timeout   等应答毫秒；&lt;=0 用 6 秒，超过 60 秒按 60 秒截断，防止调试台挂住连接不放手
     */
    public void debugSend(int command, byte[] payload, int expectAck, long timeout,
            Consumer<InductiveKeyCodec.Frame> onResult) {
        if (Thread.currentThread() != actor.getLooper().getThread())
            throw new IllegalStateException("actor_thread_required");
        if (closed) return;
        // 参数越界属于调用方编程错误，用码值异常直接抛，不拿 fail() 拆掉已经认证好的链路。
        if (command < 0 || command > 255) throw new IllegalArgumentException("debug_command");
        if (expectAck < 0 || expectAck > 255) throw new IllegalArgumentException("debug_expect_ack");
        if (payload != null && payload.length > InductiveKeyCodec.MAX_PAYLOAD)
            throw new IllegalArgumentException("debug_payload");
        byte[] body = payload == null ? new byte[0] : payload.clone();
        if (!InductiveKeyBleClient.debugAllowAll()) {
            // 没有全放行开关时，ble.allowed() 会静默把非白名单命令拒掉并回调 sent=false，
            // 上游只能看到笼统的 write_failed。这里先报清楚原因。
            // 不走 fail()：这是一次被拒绝的尝试，不该顺手拆掉用户已经认证好的链路。
            Arrays.fill(body, (byte) 0);
            event("debug_rejected", json("ctrl", command, "reason", "debug_disabled"));
            // 界面在 dispatch 之前已经写了「已请求发送」，这里必须回调一次，
            // 否则用户会一直看到"已请求发送"而实际什么都没发出去。
            deliverDebugRejected(onResult);
            return;
        }
        if (readOnly) {
            // 只读会话（孪生/录制服务）不允许写。configureUserEntry 已把 serviceReadOnly 并进
            // readOnly，这里判一个字段就够，不用再单独看 serviceReadScope。
            Arrays.fill(body, (byte) 0); deliverDebugRejected(onResult); fail("read_only"); return;
        }
        if (busy || response != null) {
            // 按钮连点/上一条还没回执是正常竞态，不是链路故障：只记事件后返回。
            // 用 fail() 会把刚认证好的连接整条退役，代价与"手快了点两下"完全不相称。
            Arrays.fill(body, (byte) 0);
            event("debug_rejected", json("ctrl", command, "reason", "busy"));
            deliverDebugRejected(onResult);
            return;
        }
        // 与 query()/startTelemetry() 同一口径：认证前发控制帧只会落到黑洞（车端不认）。
        // 90/92 这类认证族命令允许在已认证会话里重放，但车端会回新的 91/92，调试台只是旁观，
        // 重放的握手结果不会写回 authenticated 状态——别把它当成"重新登录"。
        if (!authorized() || !authenticated) {
            Arrays.fill(body, (byte) 0); deliverDebugRejected(onResult); fail("connect_first"); return;
        }
        if (ble == null || !ble.connected()) {
            Arrays.fill(body, (byte) 0); deliverDebugRejected(onResult); fail("connect_first"); return;
        }
        long ticket = operation.get();
        if (!current(ticket)) {
            Arrays.fill(body, (byte) 0); deliverDebugRejected(onResult); fail("stale_session"); return;
        }
        String blocked = debugSpeedGuard(command);
        if (blocked != null) {
            // 危险命令的车速闸门。fail() 会连链路一起退役，这是有意的：车在动时宁可重连，
            // 也不能让 lock/charge 这类帧带着任何"下次再试"的状态留在队列或单飞槽里。
            Arrays.fill(body, (byte) 0); deliverDebugRejected(onResult); fail(blocked); return;
        }
        String invalid = debugPayloadGuard(command, body);
        if (invalid != null) {
            // payload 内容闸门（目前是 113 的档位与 119 的 8 字节形状）。
            // 与车速闸门不同，这里拒掉的是"这条帧本身不合理"，链路完全正常，
            // 所以只记事件、不 fail()：用户改一下 hex 就能重发，不该被迫重连。
            Arrays.fill(body, (byte) 0);
            event("debug_rejected", json("ctrl", command, "reason", invalid, "bytes", body.length));
            deliverDebugRejected(onResult);
            return;
        }

        if (expectAck == 0) {
            // 不等应答：不进单飞槽，只受 BLE 写队列（16 帧上限）约束。
            // 先记 tx 再发：ble.send 在参数/连接不合法时会同步回调 sent=false，
            // 那时已经 fail 拆了链路，事后再补记录会留下一条"凭空出现"的发送。
            JSONObject tx = debugEntry("tx", command, body, -1);
            debugPush(tx);
            final int length = body.length;
            // 置 busy 防重入；但写完成回调里必须复位，否则后面所有入口都会以为会话还忙。
            busy = true;
            ble.send(command, body, sent -> {
                if (!current(ticket)) { busy = false; return; }
                busy = false;
                event("debug_sent", json("operationId", ticket, "ctrl", command, "bytes", length, "sent", sent));
                if (!sent) { debugMark(tx, "write_failed"); fail("write_failed"); return; }
                debugMark(tx, "sent");
                publish();
                if (onResult == null) return;
                try { onResult.accept(null); }
                catch (RuntimeException failed) { event("listener_failed", json("reason", "debug_callback")); }
            });
            Arrays.fill(body, (byte) 0);
            publish();
            return;
        }

        long wait = timeout > 0 ? Math.min(timeout, 60_000L) : 6_000L;
        JSONObject tx = debugEntry("tx", command, body, -1);
        debugResponseRtt = -1;
        // 必须置 busy：其它入口（周期上报/仪表数据/配对查询）只认 busy，不认 response，
        // 不置位的话它们会走进 request() 撞上已占用的单飞槽，把刚认证好的链路整条拆掉。
        busy = true;
        // 先入窗口再发：request() 内部的 ble.send 可能同步回调 sent=false 并直接 fail()，
        // 那时候我们还没拿到"是否受理"的结论，事后再补记就会漏掉这条失败。
        debugPush(tx);
        request(ticket, command, body, expectAck, wait, frame -> {
            // 到这里说明车端真的回了 expectAck；rtt 在收帧那一刻算好（不含等待写完成的时间）。
            long rtt = debugResponseRtt;
            busy = false;
            event("debug_result", json("operationId", ticket, "ctrl", command, "ack", frame.command,
                "bytes", frame.payload.length, "rttMs", rtt));
            publish();
            if (onResult == null) return;
            try { onResult.accept(frame); }
            catch (RuntimeException failed) { event("listener_failed", json("reason", "debug_callback")); }
        });
        if (response != null) {
            debugPendingTx = tx;
            debugPendingAt = SystemClock.elapsedRealtime();
        } else {
            // 没占住单飞槽：request() 在自己入口就 fail() 了。原因在 snapshot 的 reason 里，
            // 这里只标"没发出去"——不去猜是哪一条，避免把上一轮的旧 reason 贴到这一帧上。
            debugMark(tx, "rejected");
        }
        Arrays.fill(body, (byte) 0);
        publish();
    }

    /**
     * payload 内容闸门。委托给 {@link BtDebugCommands.Command#checkPayload}，约束与依据都写在那张表里，
     * 这里不重复一份规则（两处各写一份必然漂移）。
     *
     * <p>为什么必须有这一层：车速闸门只能证明"车没在动"，证明不了"payload 合理"。
     * 113 充电设置恰好在车必然静止（正在充电）时最危险，速度闸门在那时恒放行——
     * 只有内容级检查才能覆盖这个场景。表里没有规则的命令返回 null，不假装校验过。
     */
    private String debugPayloadGuard(int command, byte[] payload) {
        BtDebugCommands.Command spec = BtDebugCommands.find(command);
        return spec == null ? null : spec.checkPayload(payload);
    }

    /**
     * DANGER 命令的车速闸门。返回 null 表示放行，否则返回要写进 reason 的码值。
     *
     * <p>为什么"不知道车速"也不放行：103(锁车)/113(充电电流)/10·12(远程车控)/19(写车机音效)
     * 一旦在骑行中生效后果不可撤销，而整个协议里只有 F3(DashResult) 带 speedKph
     * （周期上报 FD 的 speedKph 已知是未验证字段）。所以默认拒绝，直到用户先开仪表数据拿到新鲜速度。
     */
    private String debugSpeedGuard(int command) {
        BtDebugCommands.Command spec = BtDebugCommands.find(command);
        if (spec == null || spec.risk != BtDebugCommands.Risk.DANGER) return null;
        Object raw = telemetry.opt("speedKph");
        if (!(raw instanceof Number)) return "vehicle_speed_unknown";
        long sampledAt = telemetryTimes.optLong("speedKph", telemetryAt);
        long now = System.currentTimeMillis();
        // 未来时间戳单独判：把系统时间往回调之后 now - sampledAt 会变成负数，只判 > MAX_AGE
        // 就永远不会触发，上一轮会话留下的旧车速会被当成新鲜样本。界面侧早就有这条未来检查
        // （COUI 感应解锁页的 +3000 容差），Manager 是声明的安全边界，不能比界面更松。
        if (sampledAt <= 0 || sampledAt > now + DEBUG_SPEED_FUTURE_TOLERANCE_MS
                || now - sampledAt > DEBUG_SPEED_MAX_AGE_MS)
            return "vehicle_speed_stale";
        double speed = ((Number) raw).doubleValue();
        // NaN/负数都是坏样本；不能因为比较结果为 false 就当成停车。
        if (!(speed >= 0)) return "vehicle_speed_unknown";
        return speed > DEBUG_SPEED_LIMIT_KPH ? "vehicle_moving" : null;
    }

    /**
     * 调试发送被闸门拒绝时的统一回调。
     *
     * <p>界面在 dispatch 之前就已经把「已请求发送」写进消息行了（那是为了让用户立刻看到反馈），
     * 所以每一个"提前 return"的分支都必须回调一次 null，界面才能把它改写成真实原因。
     * 少了这一步，用户看到的是"已请求发送"，而实际帧根本没出去——比不提示更糟。
     */
    private static void deliverDebugRejected(Consumer<InductiveKeyCodec.Frame> onResult) {
        if (onResult == null) return;
        try { onResult.accept(null); }
        catch (RuntimeException ignored) { }
    }

    /** 认证物料与手机标识一律不进调试缓冲：它们和"能否开锁"直接相关，界面/导出都不该看到原文。 */
    private static boolean debugRedacted(int ctrl) {
        return ctrl == InductiveKeyCodec.AUTH || ctrl == InductiveKeyCodec.CHALLENGE
            || ctrl == InductiveKeyCodec.RESPONSE || ctrl == InductiveKeyCodec.AUTH_RESULT
            || ctrl == InductiveKeyCodec.BIND || ctrl == InductiveKeyCodec.PAIR_QUERY;
    }

    /**
     * 调试缓冲的一条记录。
     *
     * <p>{@code crcOk} 恒为 true，不是没校验：入站帧只有在 {@code InductiveKeyCodec.Stream} 里
     * checksum 命中的才会被交出来（坏帧在那一层就被计数丢弃了），出站帧的 checksum 由
     * {@link InductiveKeyCodec#frame} 现算。字段保留是因为窗口一旦接上下层原始通知（分片/重同步
     * 诊断），坏帧也会进来，那时它才有 false 的可能。
     */
    private JSONObject debugEntry(String dir, int ctrl, byte[] payload, long rttMs) {
        JSONObject entry = new JSONObject();
        boolean redacted = debugRedacted(ctrl);
        // 落盘日志必须在源头喂：这里还拿着原始字节与真实长度，而界面快照里的脱敏帧只剩一个长度。
        // 界面用的 debugRedacted 口径比 BtDebugLog 的 secretCtrl 更宽（含 119/127 的手机标识），
        // 所以脱敏帧走 redacted() 只记长度，绝不能把 device_id 原文交给内容启发式去赌。
        String name = BtDebugCommands.name(ctrl);
        if (redacted) {
            BtDebugLog.redacted(dir, ctrl, name, payload == null ? 0 : payload.length, rttMs);
        } else if ("tx".equals(dir)) {
            int crc = -1;
            try { crc = InductiveKeyCodec.checksum(ctrl, payload); }
            catch (IllegalArgumentException invalid) { /* 超长帧没有可比的校验和，日志按 BAD 记。 */ }
            BtDebugLog.tx(ctrl, name, payload, crc);
        } else BtDebugLog.rx(ctrl, name, payload, true, rttMs);
        try {
            // seq 由 debugPush 统一分配：被闸门挡下、根本没进窗口的帧不该占用序号。
            entry.put("dir", dir).put("ctrl", ctrl)
                .put("name", BtDebugCommands.name(ctrl))
                .put("payloadHex", redacted || payload == null ? "" : InductiveKeyCodec.hex(payload))
                .put("bytes", payload == null ? 0 : payload.length).put("redacted", redacted)
                .put("crcOk", true).put("rttMs", rttMs).put("at", System.currentTimeMillis());
        } catch (Exception impossible) { return null; }
        return entry;
    }

    private void debugPush(JSONObject entry) {
        if (entry == null || !InductiveKeyBleClient.debugAllowAll()) return;
        try { entry.put("seq", ++debugSeq); }
        catch (Exception impossible) { return; }
        debugFrames.addLast(entry);
        debugSnapshotDirty = true;
        // 定长窗口：挤掉最旧的一条并计数，界面用 dropped 区分"没有帧"和"帧被窗口吃掉"。
        while (debugFrames.size() > DEBUG_FRAME_LIMIT) { debugFrames.removeFirst(); debugDropped++; }
    }

    /**
     * 记录一条入站帧。必须在 {@code frame()} 最前面调用：payload 在回调 finally 里会被清零，
     * 放到后面记就只剩空字节。
     */
    private void debugObserve(InductiveKeyCodec.Frame frame) {
        if (!InductiveKeyBleClient.debugAllowAll()) return;
        long rtt = -1;
        JSONObject tx = debugPendingTx;
        if (tx != null && frame.command == expectedCommand) {
            rtt = Math.max(0, SystemClock.elapsedRealtime() - debugPendingAt);
            debugResponseRtt = rtt;
            debugMark(tx, "acked");
            try { tx.put("rttMs", rtt).put("ack", frame.command); }
            catch (Exception ignored) { /* 已入窗口，注释失败不影响帧本身。 */ }
            debugPendingTx = null;
        }
        debugRecord("rx", frame.command, frame.payload, rtt);
    }

    /** 给窗口里的某条帧补一个结局（acked/sent/timeout/...），界面据此区分四种失败。 */
    private void debugMark(JSONObject entry, String outcome) {
        if (entry == null) return;
        try { entry.put("outcome", outcome); } catch (Exception ignored) { }
        debugSnapshotDirty = true;
    }

    /**
     * 请求失败/超时/取消时把在等的那条 tx 标成未回执，避免界面永远停在"等应答"。
     *
     * <p>没有待回执 tx 时必须原样返回、<b>不能</b>清 {@code debugResponseRtt}：
     * {@code deliverResponse()} 先 {@code clearResponse()} 再调 consumer，成功路径上 tx 已经在
     * {@link #debugObserve} 里摘掉了，这里若顺手把 rtt 归零，回调读到的就永远是 -1。
     */
    private void debugClosePending(String outcome) {
        JSONObject tx = debugPendingTx;
        if (tx == null) return;
        debugPendingTx = null;
        debugResponseRtt = -1;
        debugMark(tx, outcome == null ? "failed" : outcome);
    }

    /** 调试台退出时连窗口一起清：下一轮进来从空表开始，不会看到上一轮的旧帧。 */
    void debugClear() {
        debugFrames.clear();
        debugDropped = 0;
        debugSeq = 0;
        debugPendingTx = null;
        debugPendingAt = 0;
        debugResponseRtt = -1;
        debugSnapshotDirty = true;
    }

    private void debugRecord(String dir, int ctrl, byte[] payload, long rttMs) {
        if (!InductiveKeyBleClient.debugAllowAll()) return;
        debugPush(debugEntry(dir, ctrl, payload, rttMs));
    }

    /**
     * 网页调试台按需拉取的增量帧流（actor 线程调用）。
     *
     * <p>为什么单独给一个入口、而不是复用 snapshot 里的 debugFrames：快照每 250ms 推一次，
     * 把 200 条历史帧一起复制会持续压在 actor 上；网页只需要"上次之后的新帧"，
     * 所以这里按 seq 过滤，并且只在窗口里真的有过变动时才回非空。
     *
     * <p>只读投影：脱敏（90/91/92/119/127）已经在 {@link #debugEntry} 里做完了，
     * 这里只复制已有的字段，不新增原始字节。
     */
    String debugFramesJson(long afterSeq) {
        JSONArray out = new JSONArray();
        boolean connected = ble != null && ble.connected();
        int debugMtu = 0;
        try { if (connected) debugMtu = ble.mtu(); } catch (RuntimeException offActor) { debugMtu = 0; }
        long remaining = connected ? Math.max(0,
            AUTH_WINDOW_MS - (SystemClock.elapsedRealtime() - authorizedAt)) : 0;
        if (!InductiveKeyBleClient.debugAllowAll()) {
            return json("ok", true, "frames", out, "cursor", 0L, "dropped", debugDropped,
                "allowAll", false, "authRemainingMs", 0L, "mtu", 0).toString();
        }
        long latest = 0;
        for (JSONObject entry : debugFrames) {
            long seq = entry.optLong("seq", 0);
            latest = Math.max(latest, seq);
            if (seq > afterSeq) out.put(copy(entry));
        }
        return json("ok", true, "frames", out, "cursor", latest, "dropped", debugDropped,
            "allowAll", true, "authRemainingMs", remaining, "mtu", debugMtu,
            "connected", connected, "authenticated", connected && authenticated).toString();
    }

    private JSONArray debugFrameSnapshot() {
        // 调试开关关着时返回空数组：正常用户的 snapshot 每 250 ms 推一次，
        // 不能为了一个没人看的窗口把 200 条十六进制反复复制进 UI 通道。
        JSONArray out = new JSONArray();
        if (!InductiveKeyBleClient.debugAllowAll()) { debugSnapshotCache = null; return out; }
        // 窗口没变就复用上一次的投影：这段代码跑在 actor 线程上，而同一个线程还要驱动
        // BLE 写队列。F3 约 6 Hz 时若每次都深拷贝 200 条 JSONObject，等于每秒几百次
        // 序列化+解析压在这条线程上，纯粹是本功能自己引入的抖动。
        // 脏标记由 debugPush/debugMark/debugClear 维护，只有真的动了才重建。
        if (debugSnapshotCache != null && !debugSnapshotDirty) return debugSnapshotCache;
        for (JSONObject entry : debugFrames) out.put(copy(entry));
        debugSnapshotCache = out;
        debugSnapshotDirty = false;
        return out;
    }

    /**
     * 开启仪表数据（孪生仪表 openVirtual）。这条链路让车开始推 F3 DashResult：车速/功率/里程/SOC。
     * 载荷按静态 schema HandlerStatus{control_on=1, deviceType=0(手机虚拟仪表)} 构造；
     * deviceType=0 是 proto3 默认值，按惯例省略，所以实发字节是 {@code 08 01}。
     * <p>与周期上报(PERIOD)是两个独立开关，互不代替：PERIOD 给电量/电压/温度，114 给车速/功率。
     * <p>这一帧从未实捕，所以回执是<b>软的</b>：收不到 ACK 只把状态标成“未确认”，
     * 不拆链路（否则用户要为一次试探重新认证）；收到 F3 本身就是开关生效的硬证据。
     */
    void startDash() {
        if (busy || dashRequested) return;
        if (!authorized() || !authenticated || ble == null || !ble.connected()) { fail("connect_first"); return; }
        long ticket = operation.get(); busy = true; state = "dash_starting";
        byte[] payload;
        try {
            // 只发 control_on=1；deviceType 保持 proto3 默认(0=手机虚拟仪表)而被省略。
            payload = InductiveKeyCodec.intField(1, 1);
        } catch (IllegalArgumentException invalid) { busy = false; state = "ready"; fail("dash_payload_invalid"); return; }
        // 先置位：车可能不回 ACK 就开始推 F3，那些帧不能因为“还没确认”被丢掉。
        dashRequested = true; dashConfirmed = false;
        request(ticket, InductiveKeyCodec.VIRTUAL, payload, DEFAULT_RESULT, 6_000L, ack -> {
            if (!dashAckOk(ack)) { dashUnconfirmed(InductiveKeyCodec.VIRTUAL, "ack_invalid"); return; }
            dashConfirmed = true; busy = false; state = "ready";
            event("dash_started", json("operationId", ticket, "ctrl", InductiveKeyCodec.VIRTUAL,
                "ackBytes", ack.payload.length));
            publish();
        }, true);
        publish();
    }

    /** 用户关闭立即停止本地采样；传输尚忙时只保留一个意图，等安全边界发送一次。 */
    void stopDash() {
        if (!dashRequested) return;
        dashOff(); dashStopTicket = operation.get();
        // 即使开启曾收到 ACK，也无法区分它的重复/迟到帧与新的关闭 ACK。
        // 本连接后续 F2 只做诊断；不猜未验证字段来宣布关闭成功。
        dashAckUnowned = true;
        event("dash_stop_requested", json("operationId", dashStopTicket, "busy", busy));
        drainDashStop(); publish();
    }

    private void drainDashStop() {
        long ticket = dashStopTicket;
        if (ticket < 0) return;
        if (!current(ticket) || !authorized() || !authenticated || ble == null || !ble.connected()) {
            dashStopTicket = -1; return;
        }
        if (response != null) {
            // 不能越过 GATT 完成回调发送关闭；也不能抢占其它查询的回执槽。
            if (responseCommand != InductiveKeyCodec.VIRTUAL || !responseWritten) return;
            clearResponse(); busy = false;
        }
        if (busy) return;
        dashStopTicket = -1; busy = true; state = "dash_stopping";
        byte[] payload;
        try { payload = InductiveKeyCodec.intField(1, 0); }
        catch (IllegalArgumentException invalid) { busy = false; state = "ready"; publish(); return; }
        request(ticket, InductiveKeyCodec.VIRTUAL, payload, DEFAULT_RESULT, 6_000L, ack -> {
            // 防御性兜底：当前协议不能把 F2 归属到关闭请求，正常由入口闸门拒收。
            dashUnconfirmed(InductiveKeyCodec.VIRTUAL, "ack_unowned");
        }, true);
    }

    /** 样本时间保留作历史事实；待发送的关闭意图由独立票据管理。 */
    private void dashOff() { dashRequested = false; dashConfirmed = false; }

    /** 未回执不等于未开启；只有明确写失败才撤销已请求的采样与待发关闭。 */
    private void dashUnconfirmed(int command, String failure) {
        if (response != null || responseTimeout != null) clearResponse();
        busy = false; state = "ready"; dashConfirmed = false;
        if ("write_failed".equals(failure)) { dashOff(); dashStopTicket = -1; }
        dashAckUnowned = true;
        event("dash_unconfirmed", json("operationId", operation.get(), "ctrl", command, "reason", failure));
        drainDashStop(); publish();
    }

    /** 空 ACK 或 DefaultResult 里明确的 result 才算应答；不把任意字节当成功。 */
    private static boolean dashAckOk(InductiveKeyCodec.Frame ack) {
        if (ack.payload.length == 0) return true;
        Map<Integer, InductiveKeyCodec.Value> values;
        try { values = InductiveKeyCodec.protobuf(ack.payload); }
        catch (IllegalArgumentException invalid) { return false; }
        // DefaultResult.result 是 bool(field1)；proto 字段号与 HandlerStatus.control_on 相同，只接受 0/1，其他值说明不是该消息。
        long control = InductiveKeyCodec.number(values, 1, -1);
        return control == 0 || control == 1;
    }

    void disconnect() { cancel(); }

    void cancel() {
        operation.incrementAndGet(); resetTransport(); busy = false;
        // 显式取消退出旧查询提示，但不抹掉已接受的bind/cloud步骤；失败断链仍保留unconfirmed。
        queryState = QueryState.NOT_QUERIED; queryTicket = -1; queryPartOfPair = false;
        state = "cancelled"; reason = "";
        event("operation_cancelled", json("operationId", operation.get())); publish();
    }

    void checkSession() {
        if (!active()) { lapsedPersistently("stale_session"); return; }
        if (NativeStore.vehicleAuthFailed(context, session)) { verifiedNow(); fail("cloud_auth_expired"); return; }
        if (ble != null && !authorized()) { lapsedPersistently("refresh_required"); return; }
        verifiedNow();
        publish();
    }

    /** 记录失权起点；只有持续超过宽限才终结，返回 true 表示已经上报失败。 */
    private boolean lapsedPersistently(String failure) {
        long now = SystemClock.elapsedRealtime();
        if (unverifiedAt == 0L) { unverifiedAt = now; return false; }
        if (now - unverifiedAt < VERIFY_GRACE_MS) return false;
        unverifiedAt = 0L;
        fail(failure);
        return true;
    }

    private void verifiedNow() { unverifiedAt = 0L; }

    private void request(long ticket, int command, byte[] payload, int expected, long timeout,
            Consumer<InductiveKeyCodec.Frame> next) {
        request(ticket, command, payload, expected, timeout, next, false);
    }

    /**
     * @param softTimeout 超时只清掉本轮等待、不再拆链路。专给 114 用：openVirtual 从未实捕，
     *                    车端可能根本不回 DefaultResult，若按硬超时 {@code fail()} 处理会把
     *                    已经认证好的连接一起打断，用户要重连才能再试，代价与证据强度不相称。
     */
    private void request(long ticket, int command, byte[] payload, int expected, long timeout,
            Consumer<InductiveKeyCodec.Frame> next, boolean softTimeout) {
        if (serviceReadScope != null && command != InductiveKeyCodec.AUTH && command != InductiveKeyCodec.RESPONSE
                && command != InductiveKeyCodec.PERIOD && command != InductiveKeyCodec.VIRTUAL) {
            Arrays.fill(payload, (byte) 0); fail("read_only"); return;
        }
        if (!current(ticket) || !authorized() || ble == null || !ble.connected() || response != null) {
            Arrays.fill(payload, (byte) 0); fail("operation_not_ready"); return;
        }
        boolean closingDash = softTimeout && !dashRequested;
        expectedCommand = expected; responseCommand = command; response = next; responseWritten = false;
        long requestSequence = ++responseSequence;
        final long requestStartedAt = SystemClock.elapsedRealtime();
        responseStartedAt = requestStartedAt;
        responseTimeout = () -> {
            if (!current(ticket) || response == null || requestSequence != responseSequence) return;
            event("response_timeout", json("operationId", ticket, "sent", command, "expected", expected,
                "soft", softTimeout, "durationMs", Math.max(0, SystemClock.elapsedRealtime() - requestStartedAt),
                "timeoutMs", timeout, "retryCount", 0));
            if (softTimeout) {
                // 写入未结束不能退役 consumer 再发关闭，否则迟到 write_failed 会被吞掉。
                if (!responseWritten) { fail("write_timeout"); return; }
                dashUnconfirmed(command, "response_timeout"); return;
            }
            if (userEntry && command == InductiveKeyCodec.PAIR_QUERY && responseWritten) {
                clearResponse(); registered = null; registrationVerified = false;
                queryState = QueryState.UNCONFIRMED; pairingMode = false; busy = false;
                state = "ready"; reason = "query_unconfirmed";
                event("query_unconfirmed", queryFacts(ticket, reason, queryPartOfPair)); publish(); return;
            }
            // 先给窗口里的调试帧标 timeout 再 fail：clearResponse() 会把它笼统改写成 cancelled，
            // 而"超时没回"和"被人取消"对排查是两件事。
            debugMark(debugPendingTx, "timeout");
            debugPendingTx = null;
            debugResponseRtt = -1;
            fail("response_timeout");
        };
        // 114 的六秒只计车辆回执；写入本身另给有界等待，成功后再开始软期限。
        actor.postDelayed(responseTimeout, softTimeout ? 10_000L : timeout);
        event("protocol_request", json("operationId", ticket, "ctrl", command, "bytes", payload.length,
            "expected", expected, "timeoutMs", timeout, "retryCount", 0));
        ble.send(command, payload, sent -> {
            if (!current(ticket) || requestSequence != responseSequence || responseWritten) return;
            if (!sent) {
                // 写都没写出去（含被蓝牙层白名单拒绝）必须如实报 write_failed，
                // 不能用“未回执”糊过去——那是两种完全不同的故障。
                if (softTimeout && command == InductiveKeyCodec.VIRTUAL) { dashUnconfirmed(command, "write_failed"); return; }
                fail("write_failed"); return;
            }
            responseWritten = true;
            event("protocol_write", json("operationId", ticket, "ctrl", command, "accepted", true,
                "durationMs", Math.max(0, SystemClock.elapsedRealtime() - requestStartedAt)));
            if (command == InductiveKeyCodec.BIND) markPairRequestStarted(ticket);
            if (closingDash) {
                clearResponse(); busy = false; state = "ready";
                event("dash_stop_unconfirmed", json("operationId", ticket, "reason", "ack_unowned"));
                publish(); return;
            }
            if (softTimeout) {
                actor.removeCallbacks(responseTimeout);
                actor.postDelayed(responseTimeout, timeout);
                if (dashStopTicket >= 0) { drainDashStop(); publish(); return; }
            }
            if (earlyResponse != null) {
                InductiveKeyCodec.Frame buffered = earlyResponse; earlyResponse = null;
                try { deliverResponse(buffered); }
                catch (IllegalArgumentException invalid) { fail("response_invalid"); }
                finally { Arrays.fill(buffered.payload, (byte) 0); }
            }
        });
        Arrays.fill(payload, (byte) 0);
    }

    private void deliverResponse(InductiveKeyCodec.Frame frame) {
        Consumer<InductiveKeyCodec.Frame> handler = response;
        if (handler == null) return;
        int command = responseCommand;
        event("protocol_response", json("operationId", operation.get(), "ctrl", command, "ack", frame.command,
            "bytes", frame.payload.length, "durationMs", Math.max(0, SystemClock.elapsedRealtime() - responseStartedAt)));
        clearResponse();
        // consumer解析期间仍保留本条命令，格式错误也能归属到127；后继request自建新槽。
        responseCommand = command;
        try { handler.accept(frame); }
        catch (IllegalArgumentException invalid) { fail("response_invalid"); }
        finally { if (response == null) responseCommand = -1; }
        drainDashStop();
    }

    private void clearResponse() {
        if (responseTimeout != null) actor.removeCallbacks(responseTimeout);
        if (earlyResponse != null) Arrays.fill(earlyResponse.payload, (byte) 0);
        earlyResponse = null; responseWritten = false; responseSequence++;
        responseTimeout = null; response = null; expectedCommand = -1; responseCommand = -1;
        // 取消/断开/超时都会走到这里；还在等回执的调试帧必须补个结局，否则窗口里那条 tx
        // 永远显示"等应答"，看起来像调试台卡死。已 ack 的 tx 在 debugObserve 里就摘掉了。
        debugClosePending("cancelled");
    }

    private void clearRegistrationFacts() {
        bindAcknowledged = false; cloudRegistered = false; registered = null; registrationVerified = false;
        pairRequestStarted = false;
        queryState = QueryState.NOT_QUERIED; queryPartOfPair = false;
    }

    private void resetTransport() {
        updateReadLink(false, true);
        // 用户取消/生命周期退役不是查询超时；已有登记步骤回执仍作为历史事实供显示。
        if (queryState == QueryState.PENDING) queryState = QueryState.NOT_QUERIED;
        queryTicket = -1;
        renewal.incrementAndGet(); renewing = false; renewReason = "";
        if (renewalCloud != null) { renewalCloud.cancel(); renewalCloud = null; }
        clearResponse(); authenticatedAction = null;
        if (cloud != null) { cloud.cancel(); cloud = null; }
        if (ble != null) { InductiveKeyBleClient old = ble; ble = null; old.close(); }
        releaseTransport();
        transportReadyHandled = false; authenticationStarted = false; existingUserBond = false; bondedByPairOperation = false;
        authenticated = false; telemetryRunning = false; pairingMode = false; pairRequestOnly = false; rssi = null;
        // 认证耗时属于"这一条链路"的度量：断连/失败后清零，否则下一轮会带着旧值上报，
        // 看起来像新连接也花了那么多时间。
        authMs = 0; authStartedAt = 0;
        // 断开/失败后 114 一定不再推送，本地必须同步归零，否则界面会显示仍在收仪表数据。
        // dashSeenAt 也要清：新连接继承上一轮的“已收到”会让用户误以为本次也在推。
        dashOff(); dashSeenAt = 0; dashStopTicket = -1; dashAckUnowned = false;
    }

    private void fail(String failure) {
        if (closed) return;
        reason = failure == null || failure.isEmpty() ? "operation_failed" : failure;
        if (responseCommand == InductiveKeyCodec.PAIR_QUERY && queryState == QueryState.PENDING && current(queryTicket)) {
            registered = null; registrationVerified = false; queryState = QueryState.UNCONFIRMED;
            event("query_unconfirmed", queryFacts(operation.get(), reason, queryPartOfPair));
        }
        event("operation_failed", json("operationId", operation.get(), "reason", reason, "state", state));
        operation.incrementAndGet(); resetTransport(); busy = false; state = "error"; publish();
    }

    private void resultFailure(long ticket, InductiveKeyCloud.Result reply) {
        actor.post(() -> { if (current(ticket)) {
            if (reply.auth) { ready = false; NativeStore.setVehicleAuthFailed(context, session, true); }
            fail(reply.diagnostic());
        } });
    }

    private void submit(long ticket, Runnable task) {
        try { io.execute(() -> { if (!current(ticket)) return; try { task.run(); }
            catch (Exception failed) { actor.post(() -> { if (current(ticket)) fail("operation_failed"); }); } }); }
        catch (RuntimeException busyQueue) { if (current(ticket)) fail("queue_full"); }
    }

    private JSONObject material() { return vehicle == null ? new JSONObject() : vehicle.storageJson().optJSONObject("material"); }
    private boolean materialReady() {
        try {
            JSONObject value = material();
            if (value == null || !value.optString("encryptValue").matches("[0-9a-fA-F]{128}")) return false;
            int length = value.optString("key").getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            return length == 16 || length == 24 || length == 32;
        } catch (Exception invalid) { return false; }
    }

    private boolean matchesVin(JSONObject value) {
        for (String field : new String[]{"vin", "vinNo"}) if (value.has(field) && !value.isNull(field)
            && !session.vin.equals(value.opt(field))) return false;
        return true;
    }

    /** 设置接口是本轮回读的开关来源；不拿首页能力旗标覆盖开关的0。 */
    private static Boolean cloudSwitch(JSONObject home, JSONObject settings) {
        for (String field : new String[]{"inductiveUnlocking2", "inductiveUnlocking"}) {
            Boolean flag = flag(settings.opt(field)); if (flag != null) return flag;
        }
        return null;
    }
    private static Boolean flag(Object value) {
        if (Boolean.TRUE.equals(value) || "1".equals(value) || "true".equals(value)) return true;
        if (Boolean.FALSE.equals(value) || "0".equals(value) || "false".equals(value)) return false;
        if (value instanceof Number) {
            double n = ((Number) value).doubleValue(); return n == 0 ? false : n == 1 ? true : null;
        }
        return null;
    }

    JSONObject snapshot() {
        boolean can = authorized();
        boolean connected = can && ble != null && ble.connected();
        boolean canReadVehicle = can && materialReady() && !vehicle.ble1.isEmpty();
        // MTU 只由 BLE client 在 actor 上持有；snapshot 的调用方本来就在 actor，仍包一层防御，
        // 因为将来若有人从别处读快照，抛异常会连带把界面刷新打断，而 MTU 只是展示字段。
        int mtu = 0;
        try { if (ble != null) mtu = ble.mtu(); } catch (RuntimeException offActor) { mtu = 0; }
        long authRemaining = can ? Math.max(0, AUTH_WINDOW_MS - (SystemClock.elapsedRealtime() - authorizedAt)) : 0;
        return json("state", active() ? state : "stale_session", "reason", reason, "busy", busy, "ready", ready,
            "ownerVerified", vehicle != null && vehicle.ownerVerified, "authorizationFresh", can,
            "cloudEnabled", enabled, "generation", generation, "supported2", capabilityResolved ? supported2 : null,
            "vehicleName", vehicle == null ? "" : vehicle.name,
            "currentVersion", generation > 0 ? generation + ".0" : generation == 0 ? "off" : "unknown",
            "supportedBle2", false, "role", role, "connected", connected,
            "authenticated", connected && authenticated, "bond1", bond1, "bond2", bond2, "vehicleRegistered", registered,
            "cloudRegistered", cloudRegistered, "registrationVerified", can && registrationVerified,
            "bindAcknowledged", bindAcknowledged, "pairRequestStarted", pairRequestStarted, "queryState", queryState.name().toLowerCase(java.util.Locale.ROOT),
            "automaticUnlockVerified", false, "telemetryRunning", connected && telemetryRunning, "telemetryAt", telemetryAt,
            // 仪表数据开关与实际有没有收到 F3 分开报：开关成功不代表车真的在推。
            // running=开关已发；confirmed=车给了回执；seen=本轮真的收到过 F3。
            "dashRunning", connected && dashRequested, "dashConfirmed", connected && dashConfirmed,
            "dashSeen", connected && dashSeenAt > 0, "dashAt", dashSeenAt,
            "rssi", rssi, "authMs", authMs, "telemetry", copy(telemetry), "telemetryTimes", copy(telemetryTimes), "fields", copy(fields), "events", log.recent(),
            "operationId", operation.get(), "renewing", renewing, "renewReason", renewReason,
            // 调试窗口只在开关打开时非空，正常会话不付这份复制成本。
            "debugAllowAll", InductiveKeyBleClient.debugAllowAll(),
            "debugFrames", debugFrameSnapshot(), "debugDropped", debugDropped,
            // MTU 与认证窗口剩余毫秒给调试台的连接卡；mtu=0 表示未连接或还没协商。
            "mtu", mtu, "authRemainingMs", authRemaining,
            "testBuild", true, "materialReady", materialReady(),
            "ble1Present", vehicle != null && !vehicle.ble1.isEmpty(), "ble2Present", vehicle != null && !vehicle.ble2.isEmpty(),
            "canReadVehicle", canReadVehicle, "canToggle", can && !readOnly, "canConnect", canReadVehicle,
            "canPair", !readOnly && (!userEntry || supported2) && canReadVehicle && !identity.isEmpty() && Boolean.TRUE.equals(enabled));
    }

    private void publish() {
        if (closed) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastPublish < 250 && scheduledPublish == null) {
            scheduledPublish = () -> { scheduledPublish = null; publishNow(); };
            actor.postDelayed(scheduledPublish, 250 - (now - lastPublish));
            return;
        }
        if (scheduledPublish != null) return;
        publishNow();
    }
    private void publishNow() {
        if (closed) return;
        lastPublish = SystemClock.elapsedRealtime();
        try { listener.changed(snapshot()); }
        catch (RuntimeException failed) { event("listener_failed", json("reason", "ui_unavailable")); }
    }
    private void stale(String action) { event("stale_result", json("operation", action, "operationId", operation.get())); }
    /** 只记录固定生命周期元数据，不携带账号、车辆、凭据或协议正文。 */
    void gaugeSessionEvent(String stage, String cause, int retries, long durationMs) {
        if (userEntry && readOnly) event("gauge_session", json("stage", stage, "reason", cause,
            "retryCount", retries, "durationMs", durationMs));
    }
    private void event(String kind, JSONObject value) { try { log.event(kind, value); } catch (RuntimeException ignored) { } }
    private static JSONObject copy(JSONObject value) {
        try { return new JSONObject(value.toString()); } catch (Exception invalid) { return new JSONObject(); }
    }
    static JSONObject json(Object... entries) {
        JSONObject out = new JSONObject();
        try { for (int n = 0; n + 1 < entries.length; n += 2) out.put((String) entries[n],
            entries[n + 1] == null ? JSONObject.NULL : entries[n + 1]); }
        catch (Exception ignored) { }
        return out;
    }

    @Override public void close() {
        if (closed) return;
        foreground = false; serviceReadScope = null; operation.incrementAndGet(); closed = true;
        readSampleListener = null;
        resetTransport(); readLinkListener = null;
        if (scheduledPublish != null) actor.removeCallbacks(scheduledPublish);
        io.shutdownNow(); event("session_end", json("operationId", operation.get()));
    }
}
