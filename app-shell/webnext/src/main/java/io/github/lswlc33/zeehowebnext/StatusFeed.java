package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 网页与轮询的统一落盘入口。车辆、电量、当前帐号消息分别验身份与采样时钟。 */
final class StatusFeed {
    private static final String TAG = "ZeehoWebNext";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final long WIDGET_IDLE_REFRESH_MS = 15 * 60_000L;
    private static final long VEHICLE_FRESH_MS = 30 * 60_000L;
    private static long lastWidgetAt;
    private static final String[] VEHICLE_FIELDS = {
        "lock", "seat", "online", "eta", "charged", "chargedMin", "tireFront", "tireRear",
        "tireTempFront", "tireTempRear", "todayMile", "totalMile", "lastRideMile", "lastRideMin", "homeRangeInputs"
    };
    private static final String[] READING_FIELDS = {
        "soc", "charging", "power", "voltage", "current", "voltageText", "fullMin", "fullMinAt"
    };
    // 仪表续航、电池温度/SOH、充电次数及页面同口径的充后统计只随新鲜 battery_info 接受。
    private static final String[] BATTERY_FIELDS = {
        "rangeMile", "batteryTemp", "soh", "chargeCount", "chargeDays", "chargeKm", "chargeUsed", "per10", "remaining", "perAh", "batteryRangeInputs"
    };
    private static final String[] MESSAGE_FIELDS = { "noRead", "msgTitle", "msgId", "msgTime" };
    // 积分是账号级慢变量，由 Poller 单独请求后塞进包里（Poller 的 integralTotal）。它以前挂在
    // MESSAGE_FIELDS 下，就跟着消息域的时钟走：用户没有未读消息时 msgAt 恒为 0，整个消息域
    // 不成立，积分被一起丢掉，小组件里永远是「—」。让它自成一域，不跟任何别的时钟。
    private static final String[] SCORE_FIELDS = { "integral" };

    private StatusFeed() { }

    /** Installed by scoped notifications. Callbacks run under MonitorIdentity's short commit gate.
     * No callback may acquire NativeStore.LOCK, do network or encrypted file IO. */
    interface MonitorSink {
        void vehicle(Context c, MonitorIdentity.VehicleTicket ticket, NativeStore.Status status,
                     NativeStore.Status old, JSONObject accepted, AppLog.Scope scope);
        void account(Context c, MonitorIdentity.AccountTicket ticket, NativeStore.Status status,
                     JSONObject accepted, AppLog.Scope scope);
    }
    private static volatile MonitorSink monitorSink;
    static void setMonitorSink(MonitorSink sink) { monitorSink = sink; }

    static void apply(Context c, JSONObject j, MonitorIdentity.VehicleTicket ticket, AppLog.Scope scope) {
        HistoryClear.prepareCharge(c);
        NativeStore.Session ui = NativeStore.snapshot(c);
        final NativeStore.Status[] projection = {null};
        MonitorIdentity.commitIfAuthorized(c, ticket, () -> {
            try {
                NativeStore.Status old = NativeStore.statusFor(c, ticket);
                Merge m = merge(j, old, true, false);
                boolean tire = acceptMonitorTire(c, ticket, j.optJSONObject("tireSample"), m.json);
                if (!m.vehicle && !m.battery && !tire && !m.score) return;
                JSONObject sample = j.optJSONObject("sample");
                int charge = sampleCharge(sample, m);
                if (m.battery && sample != null) m.json.put("charging", charge >= 0 ? charge : JSONObject.NULL);
                NativeStore.Status s = old.copy(); s.apply(m.json); setClocks(s, old, m);
                s.vin = ticket.vin; s.vehicleName = ticket.name;
                JSONObject accepted = new JSONObject(m.json.toString());
                JSONObject point = sample == null ? null : new JSONObject(sample.toString());
                if (point != null) {
                    point.put("charging", charge);
                    if (!m.vehicle || "battery".equals(point.optString("chargeSource", ""))) point.put("vehicleAt", 0);
                }
                accepted.put("sample", point);
                if (s.integral < 0) s.integral = NativeStore.accountIntegral(c);
                NativeStore.saveStatusFor(c, ticket, s);
                if (m.battery) {
                    if (validSample(point, m.batteryAt)) BatteryHistory.record(c, ticket, s, accepted, scope);
                }
                if (charge >= 0) ChargeLog.recordHistory(c, ticket, point, -1, charge, m.batteryAt, chargeRequestAt(point, m), scope);
                else if (m.vehicle && m.batteryAt <= 0 && m.json.has("charging") && !m.json.isNull("charging")) {
                    int homeCharge = m.json.optInt("charging", -1);
                    if (homeCharge == 0 || homeCharge == 2) ChargeLog.recordHistory(c, ticket, null, -1, homeCharge, m.vehicleAt, m.vehicleRequestAt, scope);
                }
                MonitorSink sink = monitorSink;
                if (sink != null) sink.vehicle(c, ticket, s, old, accepted, scope);
                projection[0] = s;
            } catch (Exception failure) { Log.w(TAG, "monitor vehicle merge failed: " + failure.getClass().getSimpleName()); }
        });
        // UI projection has its own strict route/epoch gate, outside the background commit gate.
        if (projection[0] != null) {
            // PanelStore serialization/fsync stays outside both identity locks; final rename revalidates ticket.
            CouiBatteryTelemetryStore.record(c, ticket, j);
            NativeStore.Session owner = MonitorIdentity.session(ticket);
            if (ui.vin.equals(ticket.vin) && ui.vehicleAccountId.equals(owner.vehicleAccountId)
                && ui.vehicleToken.equals(owner.vehicleToken) && ui.vehicleUid.equals(owner.vehicleUid)) {
                synchronized (NativeStore.LOCK) {
                    if (NativeStore.receiptState(ui) == 1 && NativeStore.sameVehicle(c, ui)) {
                        MonitorIdentity.commitIfAuthorized(c, ticket, () -> {
                            NativeStore.Status shown = NativeStore.status(c);
                            NativeStore.Status next = projection[0].copy();
                            next.noRead = shown.noRead; next.msgTitle = shown.msgTitle; next.msgId = shown.msgId;
                            next.msgTime = shown.msgTime; next.msgAt = shown.msgAt; next.msgRequestAt = shown.msgRequestAt;
                            if (next.updatedAt >= shown.updatedAt && next.batteryAt >= shown.batteryAt) {
                                NativeStore.saveStatus(c, ui, next);
                            }
                        });
                    }
                }
            }
            WidgetProviders.updateAll(c);
        }
    }

    static void apply(Context c, JSONObject j, MonitorIdentity.AccountTicket ticket, AppLog.Scope scope) {
        MonitorIdentity.commitIfAuthorized(c, ticket, () -> {
            try {
                NativeStore.Status old = NativeStore.statusFor(c, ticket);
                Merge m = merge(j, old, false, true);
                if (!m.message && !m.score) return;
                NativeStore.Status s = old.copy(); s.apply(m.json); setClocks(s, old, m);
                NativeStore.saveStatusFor(c, ticket, s);
                MonitorSink sink = monitorSink;
                if (sink != null) sink.account(c, ticket, s, j, scope);
            } catch (Exception failure) { Log.w(TAG, "monitor message merge failed: " + failure.getClass().getSimpleName()); }
        });
    }

    private static boolean acceptMonitorTire(Context c, MonitorIdentity.VehicleTicket ticket,
                                             JSONObject sample, JSONObject accepted) throws Exception {
        if (sample == null) return false;
        long at = sample.optLong("at", 0), requested = sample.optLong("requestAt", 0);
        if (requested <= 0 || requested > at || !fresh(at, VEHICLE_FRESH_MS)) return false;
        android.content.SharedPreferences p = NativeStore.scopeSp(c, ticket.vehicleKey);
        android.content.SharedPreferences.Editor ack = p.edit();
        boolean any = false;
        for (String side : new String[] {"Front", "Rear"}) {
            String key = "tireAcceptedAt" + side;
            long old = p.getLong(key, 0);
            if (at <= old || requested < old) continue;
            String[] fields = {"tire" + side, "tireTemp" + side, "tireWarning" + side};
            if (!any(sample, fields)) continue;
            fields(accepted, sample, fields);
            accepted.put("tireAt" + side, at);
            ack.putLong(key, at);
            any = true;
        }
        if (any) ack.apply();
        return any;
    }

    /** 只供桥的后台 worker 等待前面的网页样本；不能持身份锁或在本 IO 线程等待自己。 */
    static void awaitPageSync() throws Exception {
        if (Thread.holdsLock(NativeStore.LOCK)) throw new IllegalStateException("status_barrier_under_lock");
        IO.submit(() -> { }).get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** extra VIN 只更新它的车辆快照，不发通知、不记采样，也不修改当前帐号消息。 */
    static void applyFor(Context c, JSONObject j, NativeStore.Session session, String vin) {
        applyFor(c, j, session, vin, NativeStore.ownerScope(c, session, "status-feed"));
    }

    static void applyFor(Context c, JSONObject j, NativeStore.Session session, String vin, AppLog.Scope scope) {
        NativeStore.withVehicle(c, session, () -> {
            if (vin == null || vin.isEmpty() || !vin.equals(session.vin)) return;
            try {
                NativeStore.Status old = NativeStore.statusFor(c, vin);
                if (old == null) old = new NativeStore.Status();
                Merge merge = merge(j, old, true, false);
                if (!merge.vehicle && !merge.battery) return;
                NativeStore.Status s = old.copy();
                s.apply(merge.json);
                setClocks(s, old, merge);
                s.vin = vin;
                s.vehicleName = j.optString("vehicleName", NativeStore.vehicleName(c, vin));
                NativeStore.saveStatusFor(c, session, vin, s);
                WidgetProviders.updateAll(c);
            } catch (Exception e) {
                Log.w(TAG, "applyFor failed: " + e.getClass().getSimpleName());
            }
        });
    }

    /** 桥线程抓住会话再排队；旧包不能出队后被重新解释为新帐号/新车。 */
    static void pageAsync(Context c, String json) {
        final Context app = c.getApplicationContext();
        final NativeStore.Session session = NativeStore.snapshot(app);
        final AppLog.Scope vehicleScope = NativeStore.ownerScope(app, session, "status-feed-page");
        final AppLog.Scope accountScope = NativeStore.journalScope(app, session, "status-feed-page");
        try {
            final JSONObject j = new JSONObject(json);
            HistoryClear.prepareCharge(app);
            if (!session.vin.equals(j.optString("vin", ""))
                || j.optLong("sessionId", -1L) != session.vehicleEpoch
                || (j.has("uid") && !session.uid.equals(j.optString("uid", "")))
                || (j.has("accountId") && !session.accountId.equals(j.optString("accountId", "")))
                || (j.has("vehicleAccountId")
                    && !session.vehicleAccountId.equals(j.optString("vehicleAccountId", "")))) return;
            IO.execute(() -> {
                synchronized (NativeStore.LOCK) {
                    if (!NativeStore.sameAccount(app, session) || !NativeStore.sameVehicle(app, session)) return;
                    NativeStore.setLastPageSync(app);
                    applyLocked(app, j, session, AppState.foreground, false, vehicleScope, accountScope);
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "syncStatus parse failed: " + e.getClass().getSimpleName());
        }
    }

    static void apply(Context c, JSONObject j, NativeStore.Session session, boolean foreground, boolean manual) {
        apply(c, j, session, foreground, manual, NativeStore.ownerScope(c, session, "status-feed"),
            NativeStore.journalScope(c, session, "status-feed"));
    }

    static void apply(Context c, JSONObject j, NativeStore.Session session, boolean foreground, boolean manual,
                      AppLog.Scope vehicleScope, AppLog.Scope accountScope) {
        HistoryClear.prepareCharge(c);
        synchronized (NativeStore.LOCK) {
            applyLocked(c, j, session, foreground, manual, vehicleScope, accountScope);
        }
    }

    private static final class Merge {
        final JSONObject json = new JSONObject();
        boolean vehicle, battery, message, score;
        long vehicleAt, batteryAt, msgAt, vehicleRequestAt, batteryRequestAt, msgRequestAt;
    }

    private static boolean modern(JSONObject j) {
        return j.has("vehicleAt") || j.has("batteryAt") || j.has("msgAt");
    }

    /** 老桥只带 at 时兼容；新字段为空/0 就是没拿到该域，绝不能用现在时间补造采样。 */
    private static long clock(JSONObject j, String domain) {
        return modern(j) ? j.optLong(domain, 0L) : j.optLong("at", 0L);
    }

    private static boolean newer(long at, long requestAt, long oldAt, long oldRequestAt) {
        return at > 0 && at > oldAt && at <= System.currentTimeMillis() + 60_000L
            && (requestAt <= 0 || requestAt >= Math.max(oldAt, oldRequestAt));
    }

    private static boolean any(JSONObject j, String[] fields) {
        for (String field : fields) if (j.has(field)) return true;
        return false;
    }

    private static void fields(JSONObject to, JSONObject from, String[] fields) throws Exception {
        for (String field : fields) if (from.has(field)) to.put(field, from.opt(field));
    }

    /** 一个迟到域只丢自己的字段，不能让同时到达的消息或电量也一起丢掉。 */
    private static Merge merge(JSONObject j, NativeStore.Status old, boolean vehicle, boolean account) throws Exception {
        Merge m = new Merge();
        m.vehicleAt = clock(j, "vehicleAt");
        m.batteryAt = clock(j, "batteryAt");
        m.msgAt = clock(j, "msgAt");
        m.vehicleRequestAt = j.optLong("vehicleRequestAt", 0L);
        m.batteryRequestAt = j.optLong("batteryRequestAt", 0L);
        m.msgRequestAt = j.optLong("msgRequestAt", 0L);
        m.vehicle = vehicle && (any(j, VEHICLE_FIELDS) || any(j, READING_FIELDS))
            && newer(m.vehicleAt, m.vehicleRequestAt, old.updatedAt, old.vehicleRequestAt);
        m.battery = vehicle && (any(j, READING_FIELDS) || any(j, BATTERY_FIELDS))
            && newer(m.batteryAt, m.batteryRequestAt, old.batteryAt, old.batteryRequestAt);
        m.message = account && any(j, MESSAGE_FIELDS)
            && newer(m.msgAt, m.msgRequestAt, old.msgAt, old.msgRequestAt);
        if (m.vehicle) fields(m.json, j, VEHICLE_FIELDS);
        // 两域共有字段在新协议里优先来自 battery；它迟到时不允许被新的 home 时钟洗白。
        if (m.battery || (m.vehicle && m.batteryAt <= 0)) fields(m.json, j, READING_FIELDS);
        // Remaining minutes carry their own source clock; a fresh unrelated domain cannot renew them.
        if (j.has("fullMinSource")) {
            String source = j.optString("fullMinSource", "");
            long at = j.optLong("fullMinAt", 0);
            boolean accepted = "vehicle".equals(source) && m.vehicle && at == m.vehicleAt
                || "battery".equals(source) && m.battery && at == m.batteryAt;
            m.json.remove("fullMin"); m.json.remove("fullMinAt");
            if (accepted) m.json.put("fullMin", j.opt("fullMin")).put("fullMinAt", at);
        }
        if (m.battery) fields(m.json, j, BATTERY_FIELDS);
        if (m.message) fields(m.json, j, MESSAGE_FIELDS);
        // 积分不受 vehicle/battery/msg 任何一个时钟约束：迟到响应的新鲜度已经由 Poller 在
        // TimedResult.object() 里按自己的 scoreFetchedAt 丢弃过，这里只认「这一包带了积分」。
        m.score = any(j, SCORE_FIELDS);
        if (m.score) fields(m.json, j, SCORE_FIELDS);
        if (m.vehicle) m.json.put("at", m.vehicleAt).put("vehicleAt", m.vehicleAt)
            .put("vehicleRequestAt", m.vehicleRequestAt);
        if (m.battery) m.json.put("batteryAt", m.batteryAt).put("batteryRequestAt", m.batteryRequestAt);
        if (m.message) m.json.put("msgAt", m.msgAt).put("msgRequestAt", m.msgRequestAt);
        return m;
    }

    private static void setClocks(NativeStore.Status s, NativeStore.Status old, Merge m) {
        s.updatedAt = m.vehicle ? m.vehicleAt : old.updatedAt;
        s.vehicleRequestAt = m.vehicle ? Math.max(old.vehicleRequestAt, m.vehicleRequestAt) : old.vehicleRequestAt;
        s.batteryAt = m.battery ? m.batteryAt : old.batteryAt;
        s.batteryRequestAt = m.battery ? Math.max(old.batteryRequestAt, m.batteryRequestAt) : old.batteryRequestAt;
        s.msgAt = m.message ? m.msgAt : old.msgAt;
        s.msgRequestAt = m.message ? Math.max(old.msgRequestAt, m.msgRequestAt) : old.msgRequestAt;
    }

    static boolean freshVehicle(NativeStore.Status s) {
        return fresh(s.updatedAt, VEHICLE_FRESH_MS);
    }

    private static boolean fresh(long at, long maxAge) {
        long now = System.currentTimeMillis();
        return at > 0 && at <= now + 60_000L && now - at <= maxAge;
    }

    private static boolean validSample(JSONObject sample, long at) {
        if (sample == null || at <= 0 || sample.optLong("batteryAt", 0) != at) return false;
        double soc = sample.optDouble("soc", Double.NaN);
        double voltage = sample.optDouble("voltage", Double.NaN);
        double current = sample.optDouble("current", Double.NaN);
        return Double.isFinite(soc) && soc >= 0 && soc <= 100
            && Double.isFinite(voltage) && voltage > 0 && Double.isFinite(current);
    }

    /** 来源和时钟分开校验：电池自己的 chargeState 不借 home；home 兜底必须是本轮已接受域。 */
    private static int sampleCharge(JSONObject sample, Merge m) {
        if (sample == null || !m.battery || sample.optLong("batteryAt", 0) != m.batteryAt) return -1;
        String source = sample.optString("chargeSource", "");
        boolean ownBattery = "battery".equals(source);
        boolean ownVehicle = m.vehicle && sample.optLong("vehicleAt", 0) == m.vehicleAt
            && Math.abs(m.vehicleAt - m.batteryAt) <= 90_000L;
        if (!ownBattery && !(ownVehicle && (source.isEmpty() || "vehicle".equals(source)))) return -1;
        int state = sample.optInt("charging", -1);
        if (state < 0 || state > 2) return -1;
        if (!source.isEmpty()) {
            Object raw = sample.opt("chargeCode");
            if (!(raw instanceof String) || ((String) raw).trim().isEmpty()) return -1;
            // chargeCode 是真实原始码，boolean/未知值不得通过 charging=1 给自己洗白。
            boolean charging = "1".equals(((String) raw).trim());
            if (charging != (state == 1)) return -1;
        }
        return state;
    }

    private static long chargeRequestAt(JSONObject sample, Merge m) {
        return "battery".equals(sample.optString("chargeSource", "")) ? m.batteryRequestAt : m.vehicleRequestAt;
    }

    private static void applyLocked(Context c, JSONObject j, NativeStore.Session session,
                                    boolean foreground, boolean manual, AppLog.Scope vehicleScope, AppLog.Scope accountScope) {
        if (j == null || session == null) return;
        boolean vehicle = PendingEvents.current(c, session, true);
        boolean account = PendingEvents.current(c, session, false);
        if (!vehicle && !account) return;
        try {
            NativeStore.Status old = NativeStore.status(c);
            Merge m = merge(j, old, vehicle, account);
            if (!m.vehicle && !m.battery && !m.message && !m.score) return;
            JSONObject sample = j.optJSONObject("sample");
            int acceptedCharge = sampleCharge(sample, m);
            if (m.battery && sample != null) {
                m.json.put("charging", acceptedCharge >= 0 ? acceptedCharge : JSONObject.NULL);
            }
            NativeStore.Status s = old.copy();
            s.apply(m.json);
            setClocks(s, old, m);
            if (vehicle) { s.vin = session.vin; s.vehicleName = session.name; }
            // 时钟也是落盘数据：只节流 RemoteViews，不能节流时钟导致进程重启接受旧包。
            NativeStore.saveStatus(c, session, s);
            // 积分只在这一包到达时才有，和车况/电池一样要能单独把车辆快照刷出去，
            // 否则小组件读的车辆 scope 永远拿不到积分。
            if (m.vehicle || m.battery || m.score) {
                NativeStore.Status vehicleStatus = s.copy();
                vehicleStatus.noRead = -1;
                vehicleStatus.msgTitle = ""; vehicleStatus.msgId = ""; vehicleStatus.msgTime = "";
                vehicleStatus.msgAt = 0; vehicleStatus.msgRequestAt = 0;
                // 积分随账号走，这一包没带时用账号快照里的值补齐，否则车辆快照永远是 -1。
                if (vehicleStatus.integral < 0) vehicleStatus.integral = NativeStore.accountIntegral(c);
                NativeStore.saveStatusFor(c, session, session.vin, vehicleStatus);
                long now = System.currentTimeMillis();
                if (!s.sameData(old) || now - lastWidgetAt > WIDGET_IDLE_REFRESH_MS || manual) {
                    WidgetProviders.updateAll(c);
                    lastWidgetAt = now;
                }
            }
            boolean sampleValid = m.battery && validSample(sample, m.batteryAt);
            JSONObject acceptedSample = sample == null ? null : new JSONObject(sample.toString());
            if (acceptedSample != null) {
                acceptedSample.put("charging", acceptedCharge);
                if (!m.vehicle || "battery".equals(acceptedSample.optString("chargeSource", ""))) {
                    acceptedSample.put("vehicleAt", 0);
                }
            }
            if (sampleValid) {
                JSONObject accepted = new JSONObject(m.json.toString());
                accepted.put("vehicleAt", m.vehicle ? m.vehicleAt : 0).put("batteryAt", m.batteryAt)
                    .put("sample", acceptedSample);
                BatteryHistory.record(c, session.vin, s, accepted, vehicleScope);
            }
            // UI projection is data-only. Business notification identity, retries and cancellation
            // belong exclusively to the canonical MonitorSink, even after an Activity onStop.
            // msg-only 不能把旧充电/离线态重新解释成一次新事件，更不能用缓存 V/I 添历史。
            if (!m.vehicle && !m.battery) return;
            if (m.json.has("charging") && freshVehicle(s)) chargeTransition(vehicleScope, session, s, old);
            // 完整段从同一份已重验的真实电池记录建立；未知状态不能结束或续写一段。
            if (acceptedCharge >= 0) {
                ChargeLog.recordHistory(c, session, sampleValid ? acceptedSample : null,
                    m.vehicle && j.has("chargedMin") ? j.optInt("chargedMin", -1) : -1,
                    acceptedCharge, m.batteryAt, chargeRequestAt(sample, m), vehicleScope);
            } else if (m.vehicle && m.batteryAt <= 0 && m.json.has("charging") && !m.json.isNull("charging")) {
                // 真实 home-only 停止可以封段，但不能拿它的缓存 V/I 伪造电池点。
                int state = m.json.optInt("charging", -1);
                if (state == 0 || state == 2) ChargeLog.recordHistory(c, session, null, -1, state, m.vehicleAt, m.vehicleRequestAt, vehicleScope);
            }
            // 2026-11-03 合并后不再需要「估算样本追加」：这条电池样本已经由上面的
            // BatteryHistory.record 写进统一采样表，充电曲线的点直接从同一批采样读。
            // 旧实现这里还会再 fsync 一次 charge_log.json，是纯重复 IO。
            MonitorService.refreshServiceReadingNow();
        } catch (Exception e) {
            Log.w(TAG, "apply status failed: " + e.getClass().getSimpleName());
        }
    }

    /** 只在新车况接受后记录状态跃迁；报告重建与后台缓存对账不能再造一次充电事件。 */
    private static void chargeTransition(AppLog.Scope scope, NativeStore.Session session, NativeStore.Status s,
                                         NativeStore.Status old) {
        int before = old.chargeKnown ? old.charge : -1;
        int next = s.chargeKnown ? s.charge : -1;
        // 观察断档只影响日志的事实口径，不能改变原通知、去重或充电拟合的业务判断。
        boolean gap = before != -1 && s.updatedAt > old.updatedAt
            && (old.updatedAt <= 0 || s.updatedAt - old.updatedAt > BatteryReading.MAX_GAP_MS);
        if (gap) {
            NativeStore.journal(scope, "charge", "充电状态缺测区间", "gap", "warn",
                NativeStore.journalVehicle(session.vin) + "；previousAt=" + old.updatedAt + "；sampleAt=" + s.updatedAt
                    + "；gapMs=" + Math.max(0, s.updatedAt - old.updatedAt) + "；期间的开始/停止时间未知");
            before = -1;
        }
        if (before == next) return;
        String title, phase;
        if (next == -1) { title = "充电状态缺测"; phase = "unknown"; }
        else if (before == -1) { title = "检测到充电状态"; phase = "detected"; }
        else if (next == 1) { title = "开始充电"; phase = "started"; }
        else if (next == 2) { title = "检测到已充满"; phase = "full"; }
        else if (before == 1) { title = "充电停止"; phase = "stopped"; }
        else { title = "充电状态变化"; phase = "changed"; }
        NativeStore.journal(scope, "charge", title, phase,
            next == -1 ? "warn" : "info", NativeStore.journalVehicle(session.vin)
                + "；from=" + before + "；to=" + next + "；sampleAt=" + s.updatedAt
                + (before == -1 ? "；此前状态未知，不能确定实际开始/停止时间" : ""));
    }

    /** Settings may refresh the projection; canonical polling alone owns business cards. */
    static void reconcileBackground(Context c) {
        WidgetProviders.updateAll(c);
    }
}
