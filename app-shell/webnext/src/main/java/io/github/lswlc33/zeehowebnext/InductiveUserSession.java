package io.github.lswlc33.zeehowebnext;

import android.Manifest;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;

/** 正式HTML页的单一前台actor。桥只读不可变投影，身份/Keystore/GATT都不在桥或主线程运行。 */
final class InductiveUserSession implements AutoCloseable {
    private static final String[] METRICS = {"speedKph", "socPercent", "voltageV", "tempC", "powerDeltaRaw"};
    final String ticket = UUID.randomUUID().toString();
    final WallpaperTransferJobs.FrozenNavigation navigation;
    final String vin, mode;
    final long frame;
    private final Context app;
    private final WeakReference<MainActivity> owner;
    private HandlerThread thread;
    private Handler actor;
    private final Object lock = new Object();
    private volatile boolean closed, busy = true, dispatchPending, initializationFailed, resourcesReleased;
    /** 租约归还的幂等闸门：见 {@link #releaseActor()} 的注释。 */
    private final Object releaseLock = new Object();
    private boolean released;
    private volatile NativeStore.Session session;
    private volatile InductiveKeyManager manager;
    private volatile String projection;
    /** 调试模式：最近一条发送的结局（网页轮询读取），以及白名单是否已打开。 */
    private volatile JSONObject latestDebugResult;
    private boolean debugOpened;
    /**
     * 用户点开调试台就发了 debug_open，但那时 manager 还在初始化。
     * 记下意图，等 initialize() 建好 manager 后补开，避免把首次点击吞掉。
     */
    private boolean pendingDebugOpen;
    private volatile HttpsURLConnection capabilityConnection;
    private volatile JSONObject latest = new JSONObject();
    private String chain = "initial", stage = "initializing";
    private volatile long authorizedUntil;
    private boolean initial = true;
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (closed) return;
            if (!current()) { close(); return; }
            if (manager != null) manager.checkSession();
            actor.postDelayed(this, 1000);
        }
    };

    static boolean transportBusy() { return InductiveKeyManager.userTransportBusy(); }
    static boolean acquire() { return InductiveKeyManager.reserveUserTransport(); }
    InductiveUserSession(MainActivity host, WallpaperTransferJobs.FrozenNavigation navigation,
            String vin, long frame, String mode) {
        this.navigation = navigation; this.vin = vin; this.frame = frame; this.mode = mode;
        owner = new WeakReference<>(host); app = host.getApplicationContext();
        projection = result(true, ticket, "initializing", "").toString();
        startActor();
    }

    private void startActor() {
        thread = new HandlerThread("inductive-user-session");
        thread.start(); actor = new Handler(thread.getLooper()); actor.post(this::initialize);
    }

    private void initialize() {
        try {
            NativeStore.Session selected;
            synchronized (NativeStore.LOCK) {
                selected = NativeStore.vehicleSession(app, vin);
                if (selected == null || !selected.vehicleReady() || selected.vehicleEpoch != frame
                    || !vin.equals(selected.vin) || !vin.equals(NativeStore.vin(app))) {
                    reject("stale_session"); return;
                }
            }
            session = selected;
            if (!current()) { reject("stale_session"); return; }
            manager = new InductiveKeyManager(app, selected, actor, this::changed);
            if (closed) { manager.setForeground(false); manager.close(); return; }
            // 调试模式：readOnly 必须为 false，否则 debugSend 会被 Manager 的只读闸门挡住；
            // 白名单也要在这里先打开——网页紧接着发的 debug_open 可能早于 refresh 完成，
            // 那时若白名单还没开，第一批发送会被 debug_disabled 拒掉。
            boolean debug = "debug".equals(mode);
            manager.configureUserEntry(!debug && "twin".equals(mode), debug ? null : this::capabilities);
            if (debug) {
                InductiveKeyBleClient.setDebugAllowAll(true);
                debugOpened = true;
                // 用户可能在 manager 就绪前就点了「连接」（那时 action 只记了意图），这里补跑一次。
                if (pendingDebugOpen) { pendingDebugOpen = false; }
            }
            manager.refresh(); actor.postDelayed(watch, 1000);
        } catch (RuntimeException unavailable) { reject("initialization_failed"); }
    }

    private boolean current() {
        MainActivity host = owner.get();
        return !closed && host != null && host.wallpaperNavigationCurrent(navigation)
            && (session == null || NativeStore.receiptState(session) == 1);
    }

    String poll(String nav, String heldTicket) {
        if (initializationFailed && holder(nav, heldTicket) && navigationCurrent()) return projection;
        if (!owns(nav, heldTicket)) return result(false, heldTicket, "stale_session", "stale_ticket").toString();
        if (!current()) { close(); return result(false, ticket, "stale_session", "stale_session").toString(); }
        if (authorizedUntil > 0 && SystemClock.elapsedRealtime() >= authorizedUntil) {
            try {
                return new JSONObject(projection).put("state", "error").put("stage", "error")
                    .put("reason", "refresh_required").put("authenticated", false).put("connected", false)
                    .put("paired", false).put("pairAvailable", false).put("busy", false)
                    .put("canReadVehicle", false).put("canConnect", false)
                    .put("telemetry", new JSONObject()).put("telemetryTimes", new JSONObject()).toString();
            } catch (Exception invalid) { return result(false, ticket, "error", "refresh_required").toString(); }
        }
        return projection;
    }

    String action(String nav, String heldTicket, String action) {
        if (initializationFailed && holder(nav, heldTicket) && ("retry".equals(action) || "refresh".equals(action))) {
            synchronized (lock) {
                if (!navigationCurrent()) return accepted(ticket, false, "stale_navigation", false);
                if (!resourcesReleased || InductiveKeyManager.transportBusy() || !acquire()) return accepted(ticket, false, "busy", true);
                closed = false; initializationFailed = false; resourcesReleased = false;
                // released 是 releaseActor 的幂等闸门，不重置的话复活后的第一次退役会被
                // "if (released) return" 短路——租约和 actor 都不退役，第二次失败就永久悬空。
                synchronized (releaseLock) { released = false; }
                session = null; manager = null; latest = new JSONObject(); authorizedUntil = 0;
                initial = true; chain = "initial"; stage = "initializing"; busy = true; dispatchPending = false;
                projection = result(true, ticket, "initializing", "").toString(); startActor();
            }
            return accepted(ticket, true, "", true);
        }
        if (!owns(nav, heldTicket) || !current()) return accepted(heldTicket, false, "stale_session", false);
        if (!Arrays.asList("refresh", "connect", "pair", "cancel", "disconnect", "retry", "start", "permission", "settings",
                "debug_open", "debug_clear").contains(action))
            return accepted(ticket, false, "invalid_action", busy);
        if ("pair".equals(action) && !"pair2".equals(mode)) return accepted(ticket, false, "read_only", busy);
        if ("debug_open".equals(action) && !"debug".equals(mode)) return accepted(ticket, false, "invalid_action", busy);
        if ("cancel".equals(action) || "disconnect".equals(action)) {
            close(); return accepted(ticket, true, "", false);
        }
        // 清帧只是窗口状态的本地操作，不该因为 busy/授权过期而被拒：用户点「清空」时要立刻见效。
        if ("debug_clear".equals(action)) {
            actor.post(() -> { if (!closed && manager != null) manager.debugClear(); });
            return accepted(ticket, true, "", busy);
        }
        // debug_open 要能容忍"会话刚建好、manager 还在初始化"：它是调试台的第一个动作，
        // 用户点开调试台就立刻发了它。真到这个阶段还没 manager，就把意图记下来，
        // 等 initialize() 建好 manager 后补开（见 pendingDebugOpen），不要回 busy 让界面卡住。
        if ("debug_open".equals(action)) {
            synchronized (lock) {
                if (closed) return accepted(ticket, false, "stale_session", false);
                if (manager == null || busy) { pendingDebugOpen = true; return accepted(ticket, true, "", true); }
                busy = true; dispatchPending = true;
            }
            actor.post(() -> execute("debug_open"));
            return accepted(ticket, true, "", true);
        }
        synchronized (lock) {
            if (closed) return accepted(ticket, false, "stale_session", false);
            if (busy || manager == null) return accepted(ticket, false, "busy", true);
            // debug_open 只负责打开全放行白名单，它不写车；其余动作在调试模式下同样要过授权新鲜度。
            if (!"refresh".equals(action) && !"retry".equals(action)
                && !"permission".equals(action) && !"settings".equals(action) && !"debug_open".equals(action)) {
                if ("pair2".equals(mode) && !latest.optBoolean("supported2"))
                    return accepted(ticket, false, "unsupported_2", false);
                if (!latest.optBoolean("authorizationFresh") || SystemClock.elapsedRealtime() >= authorizedUntil)
                    return accepted(ticket, false, "refresh_required", false);
            }
            if ("pair".equals(action) && latest.optInt("bond1") == 12 && latest.optBoolean("connected"))
                return accepted(ticket, false, "already_paired", false);
            busy = true; dispatchPending = true;
        }
        if ("permission".equals(action) || "settings".equals(action)) {
            MainActivity host = owner.get();
            if (host != null) host.postInductiveSystemAction(this, action);
            else systemResult(false);
        } else actor.post(() -> execute(action));
        return accepted(ticket, true, "", true);
    }

    private boolean holder(String nav, String heldTicket) { return navigation.id.equals(nav) && ticket.equals(heldTicket); }
    private boolean navigationCurrent() {
        MainActivity host = owner.get(); return host != null && host.wallpaperForeground(navigation);
    }
    boolean owns(String nav, String heldTicket) {
        return (!closed || initializationFailed) && holder(nav, heldTicket);
    }
    boolean isClosed() { return closed; }
    void identityChanged() {
        NativeStore.Session captured = session;
        if (captured != null && NativeStore.receiptState(captured) != 1) close();
    }
    void systemResult(boolean ok) {
        actor.post(() -> {
            if (!current()) return;
            busy = false; dispatchPending = false; chain = "";
            if (!ok) { latest = InductiveKeyManager.json("state", "error", "reason", "permission_denied"); project(latest); return; }
            // 授权结果只恢复只读初始化；绝不续跑先前pair/开关/登记。
            if (manager != null) {
                authorizedUntil = 0; initial = true; chain = "initial"; stage = "refresh";
                busy = true; manager.refresh();
            } else project(latest);
        });
    }

    private void execute(String action) {
        if (!current() || manager == null) { close(); return; }
        dispatchPending = false; chain = action;
        if ("refresh".equals(action) || "retry".equals(action)) {
            authorizedUntil = 0; initial = true; chain = "initial"; stage = "refresh"; manager.refresh();
        } else if ("debug_open".equals(action)) {
            // 调试模式只放行蓝牙白名单并确保已认证连接；这里不直接订阅——已连上则投影即可，
            // 未连上走 connect，连接完成的订阅统一由 changed() 的 connect 分支 startRead() 负责。
            // DANGER 命令的车速闸门仍由 Manager 判（需要 F3 周期帧的 speedKph）。
            chain = "";
            if (!(latest.optBoolean("connected") && latest.optBoolean("authenticated"))) {
                chain = "connect"; stage = "connect"; busy = true; manager.connect(1); return;
            }
            busy = false; project(latest);
        } else if ("pair".equals(action)) {
            stage = "pair";
            if (!Boolean.TRUE.equals(latest.opt("cloudEnabled"))) { chain = "enable_pair"; manager.setEnabled(true); }
            else manager.pair(2);
        } else if (latest.optBoolean("connected") && latest.optBoolean("authenticated")) {
            if ("twin".equals(mode) || "start".equals(action)) startRead();
            else { chain = ""; busy = false; project(latest); }
        } else { chain = "connect"; stage = "connect"; manager.connect(1); }
    }

    private void changed(JSONObject value) {
        if (!current()) { close(); return; }
        latest = value;
        busy = value.optBoolean("busy") || dispatchPending;
        if (!busy && "ready".equals(value.optString("state"))) {
            if (initial) {
                initial = false; authorizedUntil = SystemClock.elapsedRealtime() + 5 * 60_000L;
                // 调试模式：只要求能连（BLE1 材料就绪），不要求 2.0 能力表支持；
                // 周期上报/仪表数据的订阅在连接完成后统一走 startRead()。
                boolean canOpen = "debug".equals(mode) ? value.optBoolean("canConnect")
                    : "twin".equals(mode) ? value.optBoolean("canReadVehicle") : value.optBoolean("supported2");
                if (canOpen && permissions() && bluetoothEnabled()) {
                    chain = "connect"; stage = "connect"; busy = true;
                    // 自动连接前先投影已确认能力，避免连接忙时仍对外保留initializing空能力。
                    project(value); manager.connect(1); return;
                }
                chain = "";
            } else if ("enable_pair".equals(chain)) {
                chain = "pair"; busy = true; manager.pair(2); return;
            } else if ("connect".equals(chain)) {
                chain = "";
                // twin 模式照旧订阅周期上报。debug 模式也要 startRead：调试台的帧流显示
                // 和 debugSpeedGuard 的车速闸门都依赖 FD 周期帧（speedKph 只随 F3/Dash 来，
                // 不订阅的话 DANGER 命令永远 vehicle_speed_unknown）。这不是放宽闸门，
                // 恰恰是让闸门能拿到真实数据；调试模式不拉 2.0 能力表的行为保持不变。
                startRead();
            } else if ("period".equals(chain)) {
                chain = "dash"; stage = "dash"; busy = true; manager.startDash(); return;
            } else if ("dash".equals(chain) || "pair".equals(chain)) chain = "";
        } else if (!busy && "error".equals(value.optString("state"))) { chain = ""; initial = false; }
        project(value);
    }

    private void startRead() {
        if (!latest.optBoolean("telemetryRunning")) {
            chain = "period"; stage = "telemetry"; busy = true; manager.startTelemetry();
        } else if (!latest.optBoolean("dashRunning")) {
            chain = "dash"; stage = "dash"; busy = true; manager.startDash();
        } else { chain = ""; busy = false; project(latest); }
    }

    /**
     * 调试台发送一条帧。**只有 debug 模式**、已认证、且页面持有当前票据时可用。
     *
     * <p>这里的每一道闸门都和原生调试 Tab 一致，不因为搬进网页就放宽：
     * 白名单由 {@link InductiveKeyBleClient#setDebugAllowAll(boolean)} 在会话初始化时打开、车速闸门与 payload 内容闸在 Manager 里、
     * 目标进程通过 {@code BtDebugCommands.find(opcode)} 拒绝表外的 opcode。
     * 因此网页只能发这张表里的 25 条，不能借此通道打任意字节。
     *
     * @return 立即回执（受理/拒绝）；真正的 ACK 结果通过 {@link #poll} 里的 debug 快照回来。
     */
    String debugSend(String nav, String heldTicket, int opcode, String payloadHex, String fieldsJson) {
        if (!owns(nav, heldTicket) || !current()) return accepted(heldTicket, false, "stale_session", false);
        if (!"debug".equals(mode)) return accepted(ticket, false, "invalid_action", busy);
        BtDebugCommands.Command command = BtDebugCommands.find(opcode);
        if (command == null || !command.sendable) return accepted(ticket, false, "unknown_opcode", busy);
        byte[] payload;
        try { payload = debugPayload(command, payloadHex, fieldsJson); }
        catch (IllegalArgumentException invalid) {
            return InductiveKeyManager.json("ok", false, "accepted", false, "ticket", ticket,
                "reason", invalid.getMessage() == null ? "payload_invalid" : invalid.getMessage(),
                "busy", busy).toString();
        }
        synchronized (lock) {
            if (closed) { java.util.Arrays.fill(payload, (byte) 0); return accepted(ticket, false, "stale_session", false); }
            if (busy || manager == null) { java.util.Arrays.fill(payload, (byte) 0); return accepted(ticket, false, "busy", true); }
            if (!latest.optBoolean("authorizationFresh") || SystemClock.elapsedRealtime() >= authorizedUntil) {
                java.util.Arrays.fill(payload, (byte) 0); return accepted(ticket, false, "refresh_required", false);
            }
            if (!latest.optBoolean("debugAllowed")) {
                java.util.Arrays.fill(payload, (byte) 0); return accepted(ticket, false, "debug_disabled", false);
            }
            busy = true; dispatchPending = true;
        }
        debugSendSeq.incrementAndGet();
        final String sentReason = "";
        actor.post(() -> {
            if (closed || manager == null) { java.util.Arrays.fill(payload, (byte) 0); return; }
            busy = true;
            manager.debugSend(command.opcode, payload, command.expectAck, command.defaultTimeout, frame -> {
                // Manager 已在 actor 上复位 busy；这里只把"这条帧的结局"记到当前投影，
                // 网页下一次 poll 就能看到（不等应答的命令也会回调 null，靠 reason 区分）。
                final boolean acked = frame != null;
                actor.post(() -> {
                    if (closed) return;
                    busy = false; dispatchPending = false;
                    latestDebugResult = InductiveKeyManager.json("opcode", command.opcode, "acked", acked,
                        "reason", acked ? "" : latest.optString("reason", ""), "at", System.currentTimeMillis(),
                        "seq", debugSendSeq.get());
                    project(latest);
                });
            });
        });
        return InductiveKeyManager.json("ok", true, "accepted", true, "ticket", ticket,
            "reason", sentReason, "busy", true).toString();
    }

    /**
     * 载荷二选一：网页给字段值就用表里的 schema 编码（与原生同一份 encode），
     * 否则按原始十六进制。两者都过 {@link BtDebugCommands.Command#checkPayload} 的内容闸。
     */
    private static byte[] debugPayload(BtDebugCommands.Command command, String payloadHex, String fieldsJson) {
        byte[] payload;
        if (fieldsJson != null && !fieldsJson.isEmpty()) {
            org.json.JSONArray values;
            try { values = new org.json.JSONArray(fieldsJson); }
            catch (org.json.JSONException invalid) { throw new IllegalArgumentException("fields_invalid"); }
            if (values.length() != command.fields.size()) throw new IllegalArgumentException("fields_count");
            String[] list = new String[values.length()];
            for (int i = 0; i < list.length; i++) list[i] = values.optString(i, "");
            payload = BtDebugCommands.encode(command.fields, list);
        } else {
            String clean = payloadHex == null ? "" : payloadHex.replace(" ", "").replace("\n", "").trim();
            if (clean.isEmpty()) payload = new byte[0];
            else {
                try { payload = InductiveKeyCodec.hex(clean, InductiveKeyCodec.MAX_PAYLOAD); }
                catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("hex_invalid"); }
            }
        }
        String rejected = command.checkPayload(payload);
        if (rejected != null) throw new IllegalArgumentException(rejected);
        return payload;
    }

    private void project(JSONObject raw) {
        boolean paired = raw.optBoolean("connected") && raw.optInt("bond1") == 12;
        String state = raw.optString("state", "initializing"), reason = raw.optString("reason", "");
        if (paired && !busy && "pair2".equals(mode) && "ready".equals(state)) state = "paired";
        if (!permissions() && "ready".equals(state)) reason = "permission_required";
        else if (!bluetoothEnabled() && "ready".equals(state)) reason = "bluetooth_disabled";
        JSONObject metrics = new JSONObject(), times = new JSONObject();
        JSONObject source = raw.optJSONObject("telemetry"), stamps = raw.optJSONObject("telemetryTimes");
        try {
            for (String key : METRICS) {
                Object value = source == null ? null : source.opt(key);
                if (value instanceof Number && Double.isFinite(((Number)value).doubleValue())) {
                    metrics.put(key, value);
                    Object at = stamps == null ? null : stamps.opt(key);
                    if (at instanceof Number) times.put(key, at);
                }
            }
            Object value = source == null ? null : source.opt("modeRaw");
            Object at = stamps == null ? null : stamps.opt("modeRaw");
            if (value instanceof Number && at instanceof Number) {
                double number = ((Number)value).doubleValue(), sampledAt = ((Number)at).doubleValue();
                if (Double.isFinite(number) && number >= 0 && number <= 0xffffffffL
                        && number == Math.rint(number) && Double.isFinite(sampledAt)
                        && sampledAt > 0 && sampledAt == Math.rint(sampledAt)) {
                    metrics.put("modeRaw", value); times.put("modeRaw", at);
                    int gear = CouiGaugePolicy.gearCode(value);
                    metrics.put("gearCode", gear >= 0 ? gear : JSONObject.NULL);
                    times.put("gearCode", at);
                }
            }
        } catch (Exception ignored) { }
        String query = raw.optString("queryState");
        boolean verified = raw.optBoolean("registrationVerified");
        JSONArray steps = new JSONArray()
            .put(InductiveKeyManager.json("id", "bond", "done", paired))
            .put(InductiveKeyManager.json("id", "bind", "done", raw.optBoolean("bindAcknowledged")))
            .put(InductiveKeyManager.json("id", "cloud", "done", raw.optBoolean("cloudRegistered")))
            .put(InductiveKeyManager.json("id", "query", "done", verified));
        synchronized (lock) {
            projection = InductiveKeyManager.json("ok", true, "ticket", ticket, "state", state,
                "reason", reason, "busy", busy, "supported2", raw.opt("supported2"),
                "canReadVehicle", raw.optBoolean("canReadVehicle"), "canConnect", raw.optBoolean("canConnect"),
                "vehicleName", raw.optString("vehicleName"), "paired", paired,
                "connected", raw.optBoolean("connected"), "authenticated", raw.optBoolean("authenticated"),
                "stage", busy ? raw.optString("state", stage) : state, "steps", steps,
                "queryPending", "pending".equals(query) || "unconfirmed".equals(query),
                "telemetry", metrics, "telemetryTimes", times, "permissionGranted", permissions(),
                "bluetoothEnabled", bluetoothEnabled(), "finished", verified,
                "incomplete", !verified, "pairAvailable", "pair2".equals(mode) && raw.optBoolean("supported2")
                    && raw.optBoolean("authorizationFresh") && raw.optBoolean("materialReady")
                    && raw.optBoolean("ble1Present") && !paired && !busy,
                // 调试台需要的三项：白名单状态、连接/认证、以及最近一条发送的结局。
                // 帧流本身不在这里复制——debugFrames 可能 200 条，每秒 4 次深拷贝会压 actor；
                // 网页按需调 btDebug.frames 单独取增量。
                "debugMode", "debug".equals(mode), "debugAllowed", debugOpened,
                "debugResult", latestDebugResult == null ? JSONObject.NULL : latestDebugResult,
                "debugResultSeq", debugSendSeq.get()).toString();
        }
    }

    /** 每次受理一次发送就 +1：网页靠它判断"这条新结局是不是我发的那条"，不用比对时间戳。 */
    private final java.util.concurrent.atomic.AtomicLong debugSendSeq = new java.util.concurrent.atomic.AtomicLong();

    private boolean permissions() {
        return Build.VERSION.SDK_INT < 31 || app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }
    private boolean bluetoothEnabled() {
        try { BluetoothManager service = app.getSystemService(BluetoothManager.class);
            return service != null && service.getAdapter() != null && service.getAdapter().isEnabled(); }
        catch (RuntimeException denied) { return false; }
    }

    /** 唯一额外只读端点。只取能力表，不把网页参数用作路径、物料或身份来源。 */
    private JSONArray capabilities(NativeStore.Session captured) {
        HttpsURLConnection connection = null;
        try {
            if (!current() || !NativeStore.sameVehicle(app, captured)) return null;
            long now = System.currentTimeMillis();
            String nonce = UUID.randomUUID().toString().replace("-", "");
            String param = "appId=" + ApiClient.APP_ID + "&nonce=" + nonce + "&timestamp=" + now;
            String query = "homepageInvoke=1&vinNo=" + captured.vin;
            String sign = ApiClient.md5Hex(ApiClient.sha1Hex(query + param + ApiClient.APP_SECRET));
            connection = (HttpsURLConnection) new java.net.URL(ApiClient.BASE
                + "/v1.0/app/cfmotoserverapp/vehicleSet/items?" + query).openConnection();
            connection.setConnectTimeout(8000); connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(false); connection.setUseCaches(false);
            connection.setRequestProperty("Authorization", "Bearer " + captured.vehicleToken);
            connection.setRequestProperty("cfmoto-x-param", param);
            connection.setRequestProperty("cfmoto-x-sign", sign);
            connection.setRequestProperty("cfmoto-x-sign-type", "0");
            connection.setRequestProperty("interfaceversion", "2");
            capabilityConnection = connection;
            if (!current() || !NativeStore.sameVehicle(app, captured)) return null;
            if (connection.getResponseCode() != 200) return null;
            java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[4096]; int count;
                while ((count = input.read(buffer)) >= 0) {
                    if (!current() || body.size() + count > 256 * 1024) return null;
                    body.write(buffer, 0, count);
                }
            }
            JSONObject result = new JSONObject(body.toString(java.nio.charset.StandardCharsets.UTF_8.name()));
            return current() && "10000".equals(result.optString("code")) ? result.optJSONArray("data") : null;
        } catch (Exception unavailable) { return null; }
        finally { capabilityConnection = null; if (connection != null) connection.disconnect(); }
    }

    private void reject(String reason) {
        synchronized (lock) {
            closed = true; initializationFailed = true; busy = false; dispatchPending = false;
            projection = result(false, ticket, "error", reason).toString();
            if (manager != null) manager.setForeground(false);
        }
        // 初始化失败也必须退役actor/租约；保留非敏感错误票据供展示和显式retry。
        releaseActor();
    }

    /**
     * 退役 actor、关白名单、归还全局租约。
     *
     * <p>**幂等且不依赖 actor 存活**：租约（{@code USER_LEASE}）是进程级静态标志，只要漏还一次，
     * 之后所有 {@code beginInductiveSession} 都会一直返回 busy（只有重启 App 才恢复）。
     * 所以归还动作必须放在 {@code synchronized} + {@code released} 标记里自己做，
     * 不能像以前那样只由 {@code actor.post(...)} 那条路径承担——actor 已经 quitSafely 时
     * 那次 post 会被直接丢弃，租约就永远悬着了（"无法建立调试会话"的真实来源之一）。
     */
    private void releaseActor() {
        synchronized (releaseLock) {
            if (released) return;
            released = true;
        }
        try {
            HttpsURLConnection connection = capabilityConnection;
            if (connection != null) connection.disconnect();
            // 白名单必须先关：它只允许在调试会话存活期间打开，任何退出路径都不能漏。
            if (debugOpened) { debugOpened = false; InductiveKeyBleClient.setDebugAllowAll(false); }
            if (manager != null) manager.close();
        } catch (RuntimeException ignored) {
            // 拆链路本身失败不阻断租约归还：租约漏还的代价（整台设备再也进不去调试台）远大于这里。
        } finally {
            try { actor.removeCallbacksAndMessages(null); thread.quitSafely(); } catch (RuntimeException ignored) { }
            InductiveKeyManager.releaseUserTransport(); resourcesReleased = true;
        }
    }

    /**
     * 取调试帧流（增量）。网页每 250-500ms 拉一次，只拿 {@code afterSeq} 之后的新帧，
     * 不把 200 条历史反复拷进快照通道。
     *
     * <p>只读投影：脱敏口径由 {@link InductiveKeyManager} 决定（90/91/92/119/127 只记长度），
     * 这里不加工也不还原任何字节。
     */
    String debugFrames(String nav, String heldTicket, long afterSeq) {
        if (!owns(nav, heldTicket) || !current()) return "{\"ok\":false,\"reason\":\"stale_session\"}";
        if (!"debug".equals(mode)) return "{\"ok\":false,\"reason\":\"invalid_action\"}";
        InductiveKeyManager current = manager;
        if (current == null) return "{\"ok\":false,\"reason\":\"not_ready\"}";
        final String[] out = new String[1];
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        actor.post(() -> {
            try { out[0] = current.debugFramesJson(afterSeq); }
            catch (RuntimeException unavailable) { out[0] = "{\"ok\":false,\"reason\":\"frames_unavailable\"}"; }
            finally { done.countDown(); }
        });
        try {
            // 这个读接口有界等待：actor 正忙于 BLE 写时最多等 300ms，超时就让网页下一轮再拉，
            // 不把 JS 桥线程卡住（它会连带卡住 WebView 的其它调用）。
            if (!done.await(300, java.util.concurrent.TimeUnit.MILLISECONDS))
                return "{\"ok\":false,\"reason\":\"busy\"}";
            return out[0] == null ? "{\"ok\":false,\"reason\":\"frames_unavailable\"}" : out[0];
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "{\"ok\":false,\"reason\":\"interrupted\"}";
        }
    }
    static JSONObject result(boolean ok, String ticket, String state, String reason) {
        return InductiveKeyManager.json("ok", ok, "ticket", ticket, "state", state, "reason", reason,
            "busy", false, "supported2", null, "canReadVehicle", false, "canConnect", false,
            "telemetry", new JSONObject(), "telemetryTimes", new JSONObject());
    }
    static String accepted(String ticket, boolean yes, String reason, boolean busy) {
        return InductiveKeyManager.json("ok", yes, "accepted", yes, "ticket", ticket, "reason", reason, "busy", busy).toString();
    }

    /**
     * 即刻撤权；actor只close当前GATT，撤权以后绝不补发124/114关闭命令。
     *
     * <p>重复 close 也要走到 {@link #releaseActor()}：它自身幂等（{@code released} 标记），
     * 而"第一次 close 时 actor 已经退出、post 被丢弃"正是租约悬空、"无法建立调试会话"
     * 持续出现的来源。这里先试 actor 正常退出，再在调用线程兜一次，保证租约一定归还。
     */
    @Override public void close() {
        synchronized (lock) {
            boolean already = closed;
            closed = true; initializationFailed = false; busy = false;
            if (manager != null) manager.setForeground(false);
            if (!already) projection = result(false, ticket, "cancelled", "session_closed").toString();
        }
        try { actor.post(this::releaseActor); }
        catch (RuntimeException dead) { releaseActor(); }
    }
}
