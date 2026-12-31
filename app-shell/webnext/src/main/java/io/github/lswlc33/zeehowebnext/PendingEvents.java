package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * 只保留已发生的一次性事件，不把当前状态变成通知历史队列。
 * 未获系统许可时可有限补交；成功、过期或用户关闭分组后都留本次事件的墓碑，
 * 直到状态反转才允许下一次事件。同步 commit 使被杀进程不会丢掉待补交/已提交标记。
 */
final class PendingEvents {
    static final String START = "charge_start";
    static final String STOP = "charge_stop";
    static final String OFFLINE = "offline";
    static final String AUTH = "auth";
    static final String VEHICLE_AUTH = "vehicle_auth";
    static final String TIRE_FRONT = "tire_front";
    static final String TIRE_REAR = "tire_rear";
    private static final String SP = "webnext_pending_events_v1";
    private static final long DAY_MS = 24 * 60 * 60_000L;
    private static final int MAX = 32;

    private PendingEvents() { }

    // A separate canonical path; current(Session,...) remains the strict UI contract.
    // Capacity is per target and bounded by these seven state kinds, never by a global car count.
    static final String FULL = "charge_full", LOW = "low";
    static final String[] MONITOR_KINDS = {START, STOP, FULL, LOW, OFFLINE, TIRE_FRONT, TIRE_REAR};
    static String monitorGroup(String kind) {
        if (FULL.equals(kind)) return NativeStore.N_CHARGE_FULL;
        if (LOW.equals(kind)) return NativeStore.N_LOW;
        return group(kind);
    }
    static boolean current(Context c, MonitorIdentity.VehicleTicket ticket) {
        return ticket != null && "monitor".equals(ticket.accountTicket.origin)
            && MonitorIdentity.authorized(c, ticket, "notification");
    }
    private static String version(MonitorIdentity.VehicleTicket t) {
        return t.accountTicket.credentialVersion + ":" + t.accountTicket.grantVersion + ":" + t.membershipVersion;
    }
    private static boolean chargeKind(String kind) { return START.equals(kind) || STOP.equals(kind) || FULL.equals(kind); }
    private static SharedPreferences chargePrefs(Context c, MonitorIdentity.VehicleTicket t) {
        return c.getSharedPreferences("monitor_charge_" + Notify.digest(t.vin), Context.MODE_PRIVATE);
    }
    /** Presentation phase belongs to one continuous set of authorised monitor sources. */
    static int chargePhase(Context c, MonitorIdentity.VehicleTicket t, int charge, long at, int fallback) {
        String authority = MonitorIdentity.notificationVersion(c, t);
        if (authority.isEmpty() || at <= 0) return Integer.MIN_VALUE;
        SharedPreferences p = chargePrefs(c, t);
        boolean continuing = authority.equals(p.getString("authority", ""));
        if (continuing && at < p.getLong("at", 0)) return Integer.MIN_VALUE;
        int before = continuing ? (int) p.getLong("charge", fallback) : fallback;
        String event = continuing ? p.getString("event", "") : "";
        if (event.isEmpty() || before != charge) event = java.util.UUID.randomUUID().toString();
        p.edit().putString("authority", authority).putString("event", event)
            .putLong("charge", charge).putLong("at", at).apply();
        return before;
    }
    private static String chargeVersion(Context c, MonitorIdentity.VehicleTicket t) {
        SharedPreferences p = chargePrefs(c, t);
        String authority = MonitorIdentity.notificationVersion(c, t);
        return !authority.isEmpty() && authority.equals(p.getString("authority", "")) ? p.getString("event", "") : "";
    }
    private static String monitorKey(String kind) { return "mn_event_" + kind; }
    private static SharedPreferences groupPrefs(Context c) {
        return c.getSharedPreferences("monitor_notification_groups", Context.MODE_PRIVATE);
    }
    static long monitorGroupVersion(Context c, String group) { return groupPrefs(c).getLong(group, 0); }
    static void invalidateMonitorGroup(Context c, String group) {
        groupPrefs(c).edit().putLong(group, monitorGroupVersion(c, group) + 1).apply();
    }
    static void forget(Context c, MonitorIdentity.VehicleTicket t, String kind) {
        MonitorIdentity.commitIfAuthorized(c, t, () -> NativeStore.scopeSp(c, t.vehicleKey)
            .edit().remove(monitorKey(kind)).apply());
    }
    static void raise(Context c, MonitorIdentity.VehicleTicket t, String kind, long at, JSONObject data) {
        if (!java.util.Arrays.asList(MONITOR_KINDS).contains(kind) || at <= 0) return;
        MonitorIdentity.commitIfAuthorized(c, t, () -> {
            if (!"monitor".equals(t.accountTicket.origin)) return;
            SharedPreferences p = NativeStore.scopeSp(c, t.vehicleKey);
            String key = monitorKey(kind);
            String chargeVersion = chargeKind(kind) ? chargeVersion(c, t) : "";
            JSONObject previous = read(p, key);
            // A new physical transition can return to an account whose old event is tombstoned.
            // Re-observing the same transition must keep the original TTL and disposition.
            if (previous != null && (!chargeKind(kind) || chargeVersion.equals(previous.optString("chargeVersion")))) return;
            try {
                long ttl = START.equals(kind) ? 120_000L : STOP.equals(kind) ? 6 * 60 * 60_000L : DAY_MS;
                JSONObject row = new JSONObject().put("kind", kind).put("version", version(t))
                    .put("at", at).put("until", Math.min(at, System.currentTimeMillis()) + ttl)
                    .put("groupVersion", monitorGroupVersion(c, monitorGroup(kind))).put("chargeVersion", chargeVersion)
                    .put("state", NativeStore.notifyOn(c, monitorGroup(kind))
                        && !MonitorIdentity.isForegroundVehicle(t) ? "pending" : "suppressed")
                    .put("data", data);
                p.edit().putString(key, row.toString()).apply();
            } catch (Exception ignored) { }
        });
    }
    static JSONObject data(Context c, MonitorIdentity.VehicleTicket t, String kind) {
        JSONObject row = read(NativeStore.scopeSp(c, t.vehicleKey), monitorKey(kind));
        return row == null ? null : row.optJSONObject("data");
    }
    static boolean attempt(Context c, MonitorIdentity.VehicleTicket t, String kind, BooleanSupplier submit) {
        final boolean[] sent = {false};
        MonitorIdentity.commitIfAuthorized(c, t, () -> {
            if (!"monitor".equals(t.accountTicket.origin)) return;
            SharedPreferences p = NativeStore.scopeSp(c, t.vehicleKey);
            String key = monitorKey(kind);
            JSONObject row = read(p, key);
            if (row == null || !"pending".equals(row.optString("state"))) return;
            try {
                long now = System.currentTimeMillis();
                String state = !version(t).equals(row.optString("version"))
                    || chargeKind(kind) && !chargeVersion(c, t).equals(row.optString("chargeVersion")) ? "revoked"
                    : now >= row.optLong("until", 0) || now < row.optLong("at", 0) ? "expired"
                    : !NativeStore.notifyOn(c, monitorGroup(kind)) || MonitorIdentity.isForegroundVehicle(t)
                        || row.optLong("groupVersion", -1) != monitorGroupVersion(c, monitorGroup(kind)) ? "suppressed" : "pending";
                if ("pending".equals(state)) {
                    if (now < row.optLong("retryAfter", 0)) return;
                    sent[0] = submit.getAsBoolean();
                    if (!sent[0]) {
                        row.put("retryAfter", now + (START.equals(kind) ? 60_000L : 15 * 60_000L));
                        p.edit().putString(key, row.toString()).apply();
                        return;
                    }
                    state = "submitted";
                }
                row.put("state", state).remove("data");
                p.edit().putString(key, row.toString()).apply();
            } catch (Exception ignored) { }
        });
        return sent[0];
    }
    static void revokeMonitor(Context c, String scope, String onlyGroup) {
        SharedPreferences p = NativeStore.scopeSp(c, scope);
        SharedPreferences.Editor edit = p.edit();
        for (String kind : MONITOR_KINDS) {
            if (onlyGroup != null && !onlyGroup.equals(monitorGroup(kind))) continue;
            JSONObject row = read(p, monitorKey(kind));
            if (row == null || !"pending".equals(row.optString("state"))) continue;
            try { row.put("state", "suppressed").remove("data"); edit.putString(monitorKey(kind), row.toString()); }
            catch (Exception ignored) { }
        }
        edit.apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    static String group(String kind) {
        if (START.equals(kind)) return NativeStore.N_CHARGE_START;
        if (FULL.equals(kind)) return NativeStore.N_CHARGE_FULL;
        if (LOW.equals(kind)) return NativeStore.N_LOW;
        if ("charge_progress".equals(kind)) return NativeStore.N_CHARGE_PROGRESS;
        if (STOP.equals(kind)) return NativeStore.N_CHARGE_STOP;
        if (OFFLINE.equals(kind)) return NativeStore.N_OFFLINE;
        if (AUTH.equals(kind) || VEHICLE_AUTH.equals(kind)) return NativeStore.N_AUTH;
        return NativeStore.N_TIRE;
    }

    static boolean vehicle(String kind) {
        return !AUTH.equals(kind);
    }

    /** stable account 优先，不能用易轮换的 token 冒充新事件身份；摘要不保存原始凭据。 */
    static String identity(NativeStore.Session session, boolean vehicle) {
        if (session == null) return "";
        String account = vehicle ? session.vehicleAccountId : session.accountId;
        String uid = vehicle ? session.vehicleUid : session.uid;
        String token = vehicle ? session.vehicleToken : session.token;
        String stable = account != null && !account.isEmpty() ? "id:" + account
            : uid != null && !uid.isEmpty() ? "uid:" + uid : "token:" + token;
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(
                ((vehicle ? "owner:" : "account:") + stable
                    + (vehicle ? "\nvin:" + session.vin : "")).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : bytes) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return (vehicle ? "v:" : "a:") + hex;
        } catch (Exception impossible) {
            return ""; // 身份无法建立时宁可不补交，不能降成共享键。
        }
    }

    static boolean current(Context c, NativeStore.Session session, boolean vehicle) {
        if (session == null) return false;
        if (!vehicle) return session.signinReady() && NativeStore.sameAccount(c, session);
        NativeStore.Session now = NativeStore.snapshot(c);
        // extra VIN 的路由也能通过 withVehicle，但绝不能借此发当前车通知。
        return session.vehicleReady() && NativeStore.sameVehicle(c, session)
            && session.vin.equals(now.vin)
            && identity(session, true).equals(identity(now, true));
    }

    private static String key(NativeStore.Session session, String kind) {
        String scope = identity(session, vehicle(kind));
        return scope.isEmpty() ? "" : scope + ":" + kind;
    }

    private static JSONObject read(SharedPreferences p, String key) {
        try {
            String text = p.getString(key, "");
            return text.isEmpty() ? null : new JSONObject(text);
        } catch (Exception corrupt) {
            return null;
        }
    }

    /** 不存凭据/原 VIN；每个事件保留创建时的账号显示名，冷启动补交也不串到当前账号。 */
    private static AppLog.Scope scope(Context c, NativeStore.Session session, String kind, JSONObject row) {
        try {
            AppLog.Scope scope = row != null && row.has("journalAccountId")
                ? AppLog.account(c, row.optString("journalAccountId"), row.optString("journalAccount"), "pending-events")
                : vehicle(kind) ? NativeStore.ownerScope(c, session, "pending-events")
                    : NativeStore.journalScope(c, session, "pending-events");
            return NativeStore.withRun(scope, row == null ? "" : row.optString("journalRun"));
        } catch (Throwable ignored) { return null; }
    }

    private static void log(Context c, NativeStore.Session session, String kind, JSONObject row,
                            String phase, String reason) {
        NotifyLog.trace(scope(c, session, kind, row), kind, "待补交通知", phase,
            "failed".equals(phase) ? "err" : "warn", "reason=" + reason);
    }

    /** 创建于真实跃迁/鉴权失败；重复失败只更新展示数据，不延长原事件的期限。 */
    static void raise(Context c, NativeStore.Session session, String kind, long at, JSONObject data) {
        synchronized (NativeStore.LOCK) {
            if (!current(c, session, vehicle(kind)) || at <= 0) {
                log(c, session, kind, null, "stale", "会话已失效或事件时间不可用");
                return;
            }
            String key = key(session, kind);
            if (key.isEmpty()) { log(c, session, kind, null, "failed", "无法建立事件身份"); return; }
            SharedPreferences p = prefs(c);
            JSONObject row = read(p, key);
            long now = System.currentTimeMillis();
            try {
                if (row == null) {
                    // 理论上当前身份至多七条；上限是坏数据/旧版本的最后兜底，不刷出无界队列。
                    if (p.getAll().size() >= MAX) { log(c, session, kind, null, "suppressed", "待补交队列已达上限"); return; }
                    // 开始提醒只容忍短暂投递失败，不能在长时间充电后补发历史开始。
                    long ttl = START.equals(kind) ? 2 * 60_000L : STOP.equals(kind) ? 6 * 60 * 60_000L : DAY_MS;
                    row = new JSONObject().put("kind", kind).put("vehicle", vehicle(kind))
                        .put("at", at).put("until", Math.min(at, now) + ttl)
                        .put("checkedAt", at).put("state", NativeStore.notifyOn(c, group(kind))
                            ? "pending" : "suppressed");
                    AppLog.Scope captured = scope(c, session, kind, null);
                    if (captured != null) row.put("journalAccountId", captured.accountId).put("journalAccount", captured.account);
                    row.put("journalRun", "pending-" + java.util.UUID.randomUUID());
                    if ("suppressed".equals(row.optString("state"))) log(c, session, kind, row, "suppressed", "通知分组已关闭");
                } else if (!"pending".equals(row.optString("state"))) {
                    return;
                } else if (now >= row.optLong("until", 0)) {
                    row.put("state", "expired").remove("data");
                    p.edit().putString(key, row.toString()).commit();
                    log(c, session, kind, row, "expired", "超过补交期限");
                    return;
                }
                if (!NativeStore.notifyOn(c, group(kind))) {
                    row.put("state", "suppressed").remove("data");
                } else if (data != null && at >= row.optLong("checkedAt", 0)) {
                    row.put("checkedAt", at).put("data", data);
                }
                p.edit().putString(key, row.toString()).commit();
            } catch (Exception ignored) { }
        }
    }

    /** 缺测不是状态反转；本身份已有开始待办/墓碑就仍属于同一场充电。 */
    static boolean hasStartCycle(Context c, NativeStore.Session session) {
        synchronized (NativeStore.LOCK) {
            return current(c, session, true) && prefs(c).contains(key(session, START));
        }
    }

    static JSONObject data(Context c, NativeStore.Session session, String kind) {
        synchronized (NativeStore.LOCK) {
            JSONObject row = read(prefs(c), key(session, kind));
            return row == null ? null : row.optJSONObject("data");
        }
    }

    /** 只消费可用渠道成功提交的事件；没有异常不等于送达，发送方仍须做系统渠道检查。 */
    static boolean attempt(Context c, NativeStore.Session session, String kind, BooleanSupplier submit) {
        synchronized (NativeStore.LOCK) {
            if (!current(c, session, vehicle(kind))) {
                log(c, session, kind, null, "stale", "会话或车辆路由已失效");
                return false;
            }
            String key = key(session, kind);
            SharedPreferences p = prefs(c);
            JSONObject row = read(p, key);
            if (row == null || !"pending".equals(row.optString("state"))) return false;
            AppLog.Scope captured = scope(c, session, kind, row);
            try {
                if (System.currentTimeMillis() >= row.optLong("until", 0)) {
                    row.put("state", "expired").remove("data");
                    p.edit().putString(key, row.toString()).commit();
                    log(c, session, kind, row, "expired", "超过补交期限");
                    return false;
                }
                if (!NativeStore.notifyOn(c, group(kind))) {
                    row.put("state", "suppressed").remove("data");
                    p.edit().putString(key, row.toString()).commit();
                    log(c, session, kind, row, "suppressed", "通知分组已关闭");
                    return false;
                }
                if (!NativeStore.backgroundEnabled(c) || AppState.foreground) {
                    String reason = AppState.foreground ? "前台已展示" : "后台同步已关闭";
                    // 只压缩同一原因的重复观察；墓碑与待补交内容保持原业务语义。
                    if (!reason.equals(row.optString("journalDeferred"))) {
                        row.put("journalDeferred", reason);
                        p.edit().putString(key, row.toString()).commit();
                        log(c, session, kind, row, "deferred", reason);
                    }
                    return false;
                }
                final boolean[] submitted = {false};
                Notify.withScope(captured, () -> submitted[0] = submit.getAsBoolean());
                if (!submitted[0]) return false; // Notify 已记录系统结果，这里不能再镜像第二份。
                row.put("state", "submitted").remove("data");
                if (!p.edit().putString(key, row.toString()).commit()) log(c, session, kind, row, "failed", "通知已提交系统，但去重记账失败");
                return true;
            } catch (RuntimeException failure) {
                log(c, session, kind, row, "failed", "补交执行异常：" + failure.getClass().getSimpleName());
                return false;
            } catch (Exception failure) {
                log(c, session, kind, row, "failed", "补交状态更新失败：" + failure.getClass().getSimpleName());
                return false;
            }
        }
    }

    /** 状态恢复后删除本次墓碑，下一次明确跃迁才可新建。 */
    static void forget(Context c, NativeStore.Session session, String kind) {
        synchronized (NativeStore.LOCK) {
            if (!current(c, session, vehicle(kind))) return;
            prefs(c).edit().remove(key(session, kind)).commit();
        }
    }

    /** 前台已看到或显式关闭分组：清掉补交内容，但不能开启开关就重放历史。 */
    static void suppress(Context c, NativeStore.Session session, String kind) {
        synchronized (NativeStore.LOCK) {
            SharedPreferences p = prefs(c);
            String key = key(session, kind);
            JSONObject row = read(p, key);
            if (row == null) return;
            try {
                boolean changed = !"suppressed".equals(row.optString("state"));
                row.put("state", "suppressed").remove("data");
                p.edit().putString(key, row.toString()).commit();
                if (changed) log(c, session, kind, row, "suppressed", "前台已展示或用户关闭提醒");
            } catch (Exception ignored) { }
        }
    }

    static void clearGroup(Context c, String group) {
        synchronized (NativeStore.LOCK) {
            SharedPreferences p = prefs(c);
            SharedPreferences.Editor edit = p.edit();
            for (Map.Entry<String, ?> entry : p.getAll().entrySet()) {
                JSONObject row = read(p, entry.getKey());
                if (row == null || !group.equals(group(row.optString("kind")))) continue;
                try {
                    boolean changed = !"suppressed".equals(row.optString("state"));
                    row.put("state", "suppressed").remove("data");
                    edit.putString(entry.getKey(), row.toString());
                    if (changed) log(c, null, row.optString("kind"), row, "suppressed", "用户关闭通知分组");
                } catch (Exception ignored) { }
            }
            edit.commit();
        }
    }

    static void clearCharge(Context c) {
        removeMatching(c, false, true);
    }

    static void clearVehicle(Context c) {
        removeMatching(c, true, false);
    }

    private static void removeMatching(Context c, boolean allVehicle, boolean charge) {
        synchronized (NativeStore.LOCK) {
            SharedPreferences p = prefs(c);
            SharedPreferences.Editor edit = p.edit();
            for (String key : p.getAll().keySet()) {
                JSONObject row = read(p, key);
                if (row != null && ((allVehicle && row.optBoolean("vehicle", false))
                    || (charge && (START.equals(row.optString("kind")) || STOP.equals(row.optString("kind")))))) {
                    if ("pending".equals(row.optString("state"))) log(c, null, row.optString("kind"), row,
                        "cancelled", "充电状态反转或车辆身份更换");
                    edit.remove(key);
                }
            }
            edit.commit();
        }
    }

    static void clearAll(Context c) {
        synchronized (NativeStore.LOCK) {
            prefs(c).edit().clear().commit();
        }
    }
}
