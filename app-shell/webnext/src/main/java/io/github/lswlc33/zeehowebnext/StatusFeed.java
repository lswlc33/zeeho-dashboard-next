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
    private static final long MESSAGE_FRESH_MS = 24 * 60 * 60_000L;
    private static long lastWidgetAt;
    private static final String[] VEHICLE_FIELDS = {
        "lock", "seat", "online", "eta", "charged", "chargedMin", "tireFront", "tireRear",
        "tireTempFront", "tireTempRear", "todayMile", "totalMile", "lastRideMile", "lastRideMin", "homeRangeInputs"
    };
    private static final String[] READING_FIELDS = {
        "soc", "charging", "power", "voltage", "current", "voltageText", "fullMin"
    };
    // 仪表续航、电池温度/SOH、充电次数及页面同口径的充后统计只随新鲜 battery_info 接受。
    private static final String[] BATTERY_FIELDS = {
        "rangeMile", "batteryTemp", "soh", "chargeCount", "chargeDays", "chargeKm", "chargeUsed", "per10", "remaining", "perAh", "batteryRangeInputs"
    };
    private static final String[] MESSAGE_FIELDS = { "noRead", "msgTitle", "msgId", "msgTime", "integral" };

    private StatusFeed() { }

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
        synchronized (NativeStore.LOCK) {
            applyLocked(c, j, session, foreground, manual, vehicleScope, accountScope);
        }
    }

    private static final class Merge {
        final JSONObject json = new JSONObject();
        boolean vehicle, battery, message;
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
        if (m.battery) fields(m.json, j, BATTERY_FIELDS);
        if (m.message) fields(m.json, j, MESSAGE_FIELDS);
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

    private static void applyLocked(Context c, JSONObject j, NativeStore.Session session,
                                    boolean foreground, boolean manual, AppLog.Scope vehicleScope, AppLog.Scope accountScope) {
        if (j == null || session == null) return;
        boolean vehicle = PendingEvents.current(c, session, true);
        boolean account = PendingEvents.current(c, session, false);
        if (!vehicle && !account) return;
        try {
            NativeStore.Status old = NativeStore.status(c);
            Merge m = merge(j, old, vehicle, account);
            if (!m.vehicle && !m.battery && !m.message) return;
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
            if (m.vehicle || m.battery) {
                NativeStore.Status vehicleStatus = s.copy();
                vehicleStatus.noRead = -1;
                vehicleStatus.msgTitle = ""; vehicleStatus.msgId = ""; vehicleStatus.msgTime = "";
                vehicleStatus.msgAt = 0; vehicleStatus.msgRequestAt = 0;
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
                JSONObject accepted = new JSONObject(j.toString());
                accepted.put("vehicleAt", m.vehicle ? m.vehicleAt : 0).put("batteryAt", m.batteryAt)
                    .put("sample", acceptedSample);
                BatteryHistory.record(c, session.vin, s, accepted, vehicleScope);
            }
            if (m.message) Notify.withScope(accountScope, () -> messages(c, s, foreground));
            // msg-only 不能把旧充电/离线态重新解释成一次新事件，更不能用缓存 V/I 添历史。
            if (!m.vehicle && !m.battery) return;
            if (m.json.has("charging") && freshVehicle(s)) chargeTransition(vehicleScope, session, s, old);
            boolean chargeUpdate = m.json.has("charging") && !m.json.isNull("charging")
                && s.chargeKnown && freshVehicle(s);
            if (chargeUpdate) Notify.withScope(vehicleScope, () -> charging(c, session, s, old, foreground, vehicleScope));
            // 完整段从同一份已重验的真实电池记录建立；未知状态不能结束或续写一段。
            if (acceptedCharge >= 0) {
                ChargeLog.recordHistory(c, session, sampleValid ? acceptedSample : null,
                    m.vehicle && j.has("chargedMin") ? j.optInt("chargedMin", -1) : -1,
                    acceptedCharge, m.batteryAt, vehicleScope);
            } else if (m.vehicle && m.batteryAt <= 0 && m.json.has("charging") && !m.json.isNull("charging")) {
                // 真实 home-only 停止可以封段，但不能拿它的缓存 V/I 伪造电池点。
                int state = m.json.optInt("charging", -1);
                if (state == 0 || state == 2) ChargeLog.recordHistory(c, session, null, -1, state, m.vehicleAt, vehicleScope);
            }
            // 2026-11-03 合并后不再需要「估算样本追加」：这条电池样本已经由上面的
            // BatteryHistory.record 写进统一采样表，充电曲线的点直接从同一批采样读。
            // 旧实现这里还会再 fsync 一次 charge_log.json，是纯重复 IO。
            // 前台也要复位低电量标志，但提醒本身仍留给后台。
            Notify.withScope(vehicleScope, () -> Alerts.checkStatus(c, s, old, foreground, m.json.has("online")));
            if (!foreground && NativeStore.backgroundEnabled(c) && freshVehicle(s)) {
                Notify.retryVehicleEvents(c, session, s);
            }
            MonitorService.refreshServiceReadingNow();
        } catch (Exception e) {
            Log.w(TAG, "apply status failed: " + e.getClass().getSimpleName());
        }
    }

    private static void messages(Context c, NativeStore.Status s, boolean foreground) {
        if (s.noRead < 0) return;
        if (foreground) {
            NativeStore.setSeen(c, s.noRead, s.msgId);
            Notify.cancelMessage(c);
        } else if (!NativeStore.backgroundEnabled(c) || !NativeStore.messagesEnabled(c)) {
            Notify.cancelMessage(c);
        } else if (s.noRead == 0) {
            Notify.cancelMessage(c);
            NativeStore.setSeen(c, 0, s.msgId);
        } else if (fresh(s.msgAt, MESSAGE_FRESH_MS)) {
            int seen = NativeStore.seenNoRead(c);
            String notified = NativeStore.notifiedMsgId(c);
            if (s.noRead > seen || (!s.msgId.isEmpty() && !s.msgId.equals(notified))) {
                // 逐条通知（2026-11-01 用户要求：每条单独发，**绝不合并**，要带官方时间）。
                // ⚠️ 这里在 NativeStore.LOCK 内被调用，所以**不能**发网络请求：拉列表会持锁十几秒，
                // 切号/后台开关/主线程的状态读取都会被卡住（P1）。改成：锁内只做"该去提醒了"的判定，
                // 锁外异步拉列表；逐条派发与成功记账各自回到身份锁内重验账号会话。
                //
                // 失败也不降级成合并通知——用户明确禁止合并。失败就保留重试机会：
                // 不推进 seenNoRead，靠下轮轮询/对账再试；tombstone 让已发过的消息不会重发。
                final NativeStore.Session session = NativeStore.snapshot(c);
                final Context app = c.getApplicationContext();
                final int expectNoRead = s.noRead;
                final String expectMsgId = s.msgId;
                if (!session.accountReady()) return;   // 账号态不完整：等下一轮，别拿别人的 token 去拉
                IO.execute(() -> {
                    boolean ok = false;
                    try {
                        ok = MessageNotifier.notifyUnread(app, session);
                    } catch (Exception e) {
                        Log.w(TAG, "per-message notify failed: " + e.getClass().getSimpleName());
                    }
                    if (!ok) return;   // 有失败：不推进水位，下一轮重试（已发的靠 tombstone 去重）
                    // 消息只归账号；代次/凭据校验与水位提交必须和切号共用同一把锁。
                    synchronized (NativeStore.LOCK) {
                        if (NativeStore.sameAccount(app, session)) {
                            NativeStore.setSeen(app, expectNoRead, expectMsgId);
                        }
                    }
                });
            }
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

    private static void charging(Context c, NativeStore.Session session, NativeStore.Status s,
                                  NativeStore.Status old, boolean foreground, AppLog.Scope scope) {
        // unknown → 1 可能只是同一场充电恢复采样，不能借此清墓碑、续 TTL 或重新提醒。
        boolean started = s.charge == 1 && (old.chargeKnown ? old.charge != 1
            : !PendingEvents.hasStartCycle(c, session));
        boolean stopped = s.charge == 0 && old.chargeKnown && old.charge == 1;
        if (s.charge != 0) PendingEvents.forget(c, session, PendingEvents.STOP);
        if (s.charge != 1) PendingEvents.forget(c, session, PendingEvents.START);
        if (started) {
            Notify.cancelAllCharge(c);
            NativeStore.setFullNotified(c, false);
            NativeStore.setStopNotified(c, false);
            ChargeLog.startSession(c, session.vin, scope);
        } else if (s.charge == 2 && (!old.chargeKnown || old.charge != 2)) {
            NativeStore.setFullNotified(c, false);
            NativeStore.setStopNotified(c, false);
        }
        if (started) Notify.pendingStart(c, session, s, foreground || !NativeStore.backgroundEnabled(c));
        if (stopped && !NativeStore.fullNotified(c) && !NativeStore.stopNotified(c)) {
            Notify.pendingStop(c, session, s, foreground || !NativeStore.backgroundEnabled(c));
        }
        if (foreground || !NativeStore.backgroundEnabled(c)) {
            PendingEvents.suppress(c, session, PendingEvents.START);
            Notify.cancelChargeProgress(c);
            if (s.charge == 0) { PendingEvents.suppress(c, session, PendingEvents.STOP); NativeStore.setFullNotified(c, false); }
            return;
        }
        if (!NativeStore.chargingEnabled(c)) { Notify.cancelChargeProgress(c); return; }
        if (s.charge == 2) {
            Notify.cancelChargeProgress(c);
            Notify.cancelChargeStop(c);
            if (!NativeStore.fullNotified(c) && Notify.chargeFull(c, s)) NativeStore.setFullNotified(c, true);
        } else if (s.charge == 1) {
            NativeStore.setFullNotified(c, false);
            Notify.chargeProgress(c, s);
        } else {
            Notify.cancelChargeProgress(c);
            NativeStore.setFullNotified(c, false);
        }
    }

    /** Home 不发网络；后台开关与真实车辆时钟必须同时满足，消息沿当前帐号的独立时钟。 */
    static void reconcileBackground(Context c) {
        synchronized (NativeStore.LOCK) {
            if (!NativeStore.backgroundEnabled(c) || AppState.foreground) {
                NativeStore.Session current = NativeStore.snapshot(c);
                PendingEvents.suppress(c, current, PendingEvents.START);
                Notify.cancelChargeProgress(c);
                return;
            }
            NativeStore.Session session = NativeStore.snapshot(c);
            NativeStore.Status s = NativeStore.status(c);
            if (PendingEvents.current(c, session, false)) messages(c, s, false);
            if (!PendingEvents.current(c, session, true) || !freshVehicle(s) || !s.chargeKnown) {
                Notify.cancelChargeProgress(c);
                return;
            }
            if (NativeStore.chargingEnabled(c) && s.charge == 1) {
                Notify.chargeProgress(c, s);
            } else {
                Notify.cancelChargeProgress(c);
                if (NativeStore.chargingEnabled(c) && s.charge == 2
                    && !NativeStore.fullNotified(c) && Notify.chargeFull(c, s)) {
                    NativeStore.setFullNotified(c, true);
                }
            }
            Notify.retryVehicleEvents(c, session, s);
            WidgetProviders.updateAll(c);
        }
    }
}
