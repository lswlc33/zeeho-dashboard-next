package io.github.lswlc33.zeehowebnext;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 所有原生通知的唯一入口。充电进度通知沿用同一个 ID 更新（setOnlyAlertOnce），
 * 前台服务的常驻通知单独一条低优先级通知，不抢充电/消息的注意力。
 */
final class Notify {

    static final int ID_SERVICE = 1000;
    static final int ID_MSG = 1001;
    static final int ID_CHARGE = 1002;
    static final int ID_START = 1003;
    static final int ID_FULL = 1004;
    static final int ID_TASK = 1005;
    static final int ID_ACTION = 1006;
    static final int ID_AUTH = 1007;
    static final int ID_STOP = 1008;
    static final int ID_LOW = 1009;
    static final int ID_OFFLINE = 1010;
    static final int ID_TIRE = 1011;
    static final int ID_CAPTURE_WAIT = 1012;
    static final int ID_CAPTURE_DONE = 1013;
    static final int ID_VEHICLE_AUTH = 1014;
    static final int ID_TIRE_REAR = 1015;
    static final int ID_BLINDBOX = 1016;
    // 录制与后台同步、充电各用独立 ID；结束录制不能撤掉充电卡。
    static final int ID_RIDE = 1017;
    /**
     * 多账号每日任务通知的 id 区间 [BASE, BASE+SPAN)：单账号仍用 ID_TASK。
     * 取 1100 起、64 个槽位——账号池上限 20，哈希碰撞概率极低；真撞了也只是两条结果合成一条
     * （仍带账号名），不会影响记账与去重（那些按稳定账号 id 存）。
     */
    static final int TASK_ID_BASE = 1100;
    static final int TASK_ID_SPAN = 64;

    static final String CH_SERVICE = "service";
    static final String CH_RIDE = "ride_v1";
    private static final String EXTRA_RIDE_ID = "ride_recording_id";
    static final String CH_MSG = "messages";
    static final String CH_CHARGE = "charging";
    // 重要事件渠道升级为 v2（HIGH）：Android 渠道重要性创建后不可改，必须换 ID 才能让老用户生效。
    static final String CH_CHARGE_EVENT = "charge_events_v2";
    static final String CH_TASK = "tasks_v2";
    static final String CH_ACTION = "actions";
    static final String CH_ALERTS = "alerts_v2";
    static final String CH_CAPTURE_WAIT = "capture_wait";
    static final String CH_CAPTURE_DONE = "capture_done_v2";

    private static final ThreadLocal<AppLog.Scope> DISPATCH_SCOPE = new ThreadLocal<>();
    private static final ThreadLocal<String> BUSINESS_RESULT = new ThreadLocal<>();
    private static final java.util.Map<Integer, AppLog.Scope> SUBMITTED_SCOPES = new java.util.concurrent.ConcurrentHashMap<>();

    private Notify() {
    }

    /** 仅附加诊断上下文，不改变调用方异常、返回值或通知去重闸门。 */
    static void withScope(AppLog.Scope scope, Runnable action) {
        AppLog.Scope previous = DISPATCH_SCOPE.get();
        DISPATCH_SCOPE.set(scope);
        try { action.run(); }
        finally { if (previous == null) DISPATCH_SCOPE.remove(); else DISPATCH_SCOPE.set(previous); }
    }

    private static void withOutcome(String outcome, Runnable action) {
        String previous = BUSINESS_RESULT.get();
        BUSINESS_RESULT.set(outcome);
        try { action.run(); }
        finally { if (previous == null) BUSINESS_RESULT.remove(); else BUSINESS_RESULT.set(previous); }
    }

    private static AppLog.Scope dispatchScope(Context c, String kind) {
        AppLog.Scope captured = DISPATCH_SCOPE.get();
        if (captured != null) return captured;
        try {
            NativeStore.Session session = NativeStore.snapshot(c);
            return kind.startsWith("charge") || "low".equals(kind) || "offline".equals(kind) || "tire".equals(kind)
                ? NativeStore.ownerScope(c, session, "notification")
                : NativeStore.journalScope(c, session, "notification");
        } catch (Throwable ignored) { return null; }
    }

    static void ensureChannels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        channel(nm, CH_SERVICE, c.getString(R.string.channel_service),
            c.getString(R.string.channel_service_desc), NotificationManager.IMPORTANCE_MIN, false);
        channel(nm, CH_RIDE, c.getString(R.string.ride_channel),
            c.getString(R.string.ride_channel_desc), NotificationManager.IMPORTANCE_LOW, false);
        channel(nm, CH_MSG, c.getString(R.string.channel_messages),
            c.getString(R.string.channel_messages_desc), NotificationManager.IMPORTANCE_DEFAULT, true);
        channel(nm, CH_CHARGE, c.getString(R.string.channel_charging),
            c.getString(R.string.channel_charging_desc), NotificationManager.IMPORTANCE_LOW, true);
        channel(nm, CH_CHARGE_EVENT, c.getString(R.string.channel_charge_events),
            c.getString(R.string.channel_charge_events_desc), NotificationManager.IMPORTANCE_HIGH, true);
        channel(nm, CH_TASK, c.getString(R.string.channel_tasks),
            c.getString(R.string.channel_tasks_desc), NotificationManager.IMPORTANCE_HIGH, true);
        channel(nm, CH_ACTION, c.getString(R.string.channel_actions),
            c.getString(R.string.channel_actions_desc), NotificationManager.IMPORTANCE_LOW, false);
        channel(nm, CH_ALERTS, c.getString(R.string.channel_alerts),
            c.getString(R.string.channel_alerts_desc), NotificationManager.IMPORTANCE_HIGH, true);
        channel(nm, CH_CAPTURE_WAIT, c.getString(R.string.channel_capture_wait),
            c.getString(R.string.channel_capture_wait_desc), NotificationManager.IMPORTANCE_LOW, false);
        channel(nm, CH_CAPTURE_DONE, c.getString(R.string.channel_capture_done),
            c.getString(R.string.channel_capture_done_desc), NotificationManager.IMPORTANCE_HIGH, true);
        // 旧渠道（DEFAULT，没有横幅）已经不再使用；删掉，避免设置里留下两个同名开关。
        delete(nm, "charge_events");
        delete(nm, "tasks");
        delete(nm, "alerts");
        delete(nm, "capture_done");
    }

    private static void delete(NotificationManager nm, String id) {
        try { nm.deleteNotificationChannel(id); } catch (Exception ignored) { }
    }

    private static void channel(NotificationManager nm, String id, String name, String desc,
                                int importance, boolean sound) {
        NotificationChannel ch = new NotificationChannel(id, name, importance);
        ch.setDescription(desc);
        if (!sound) ch.setSound(null, null);
        if (CH_RIDE.equals(id)) ch.enableVibration(false);
        ch.setShowBadge(importance >= NotificationManager.IMPORTANCE_DEFAULT);
        if (sound || importance >= NotificationManager.IMPORTANCE_HIGH
            || CH_MSG.equals(id) || CH_CHARGE.equals(id)) {
            ch.enableVibration(true);
        }
        nm.createNotificationChannel(ch);
    }

    static boolean allowed(Context c) {
        if (Build.VERSION.SDK_INT >= 33
            && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.areNotificationsEnabled();
    }

    /** 全局许可不代表某个渠道可用；业务去重必须以渠道检查后的系统提交结果为准。 */
    static boolean allowed(Context c, String channelId) {
        return blockedReason(c, channelId) == null;
    }

    private static String blockedReason(Context c, String channelId) {
        try {
            if (Build.VERSION.SDK_INT >= 33
                && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                return "系统通知权限未开启";
            }
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm == null) return "系统通知服务不可用";
            if (!nm.areNotificationsEnabled()) return "系统里关闭了本应用的通知";
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel = nm.getNotificationChannel(channelId);
                if (channel == null) return "系统通知渠道不可用";
                if (channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                    return "系统里关闭了这个通知渠道";
                }
                if (Build.VERSION.SDK_INT >= 28 && channel.getGroup() != null) {
                    NotificationChannelGroup group = nm.getNotificationChannelGroup(channel.getGroup());
                    if (group != null && group.isBlocked()) return "系统里关闭了这个通知渠道分组";
                }
            }
            return null;
        } catch (RuntimeException failure) {
            return "通知许可检查失败：" + failure.getClass().getSimpleName();
        }
    }

    /**
     * 启动时先提交不读取车况的占位通知，后台读取完成后原位更新同一个 ID。
     */
    static Notification service(Context c) {
        return serviceBuilder(c).build();
    }

    private static Notification.Builder serviceBuilder(Context c) {
        return base(c, CH_SERVICE, R.string.monitor_running, R.string.monitor_running_text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPriority(Notification.PRIORITY_MIN)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setShowWhen(false);
    }

    static boolean updateServiceReading(Context c, CouiMonitorNotification.Content reading) {
        if (!allowed(c, CH_SERVICE)) return false;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return false;
        nm.notify(ID_SERVICE, serviceBuilder(c)
            .setContentTitle(reading.getTitle()).setContentText(reading.getText()).build());
        return true;
    }

    /**
     * startForeground 必须有通知，即使 POST_NOTIFICATIONS 未授予也不能返回空。
     * 构建只绑定本轮 UUID，不记“已投递”；可见更新的去重只在系统接受后记账。
     */
    static Notification rideNotification(Context c, JSONObject projection, String recordingId) {
        String id = rideId(recordingId);
        synchronized (RideProgress.LOCK) {
            // 构建仍必须返回有效 FGS 通知；迟到的旧构建不能重新绑定已结束 UUID 或抹掉结束闸门。
            if (!id.isEmpty() && !RideProgress.endedIds.contains(id) && !id.equals(RideProgress.recordingId)) {
                RideProgress.recordingId = id;
                RideProgress.signature = null;
            }
            ensureRideChannel(c);
            return buildRide(c, new RideView(c, projection), id);
        }
    }

    /** 只更新可见卡片；权限或渠道关闭、系统提交失败都不停止录制，也不消费签名。 */
    static boolean updateRide(Context c, JSONObject projection, String recordingId) {
        String id = rideId(recordingId);
        if (id.isEmpty()) return false;
        synchronized (RideProgress.LOCK) {
            // 与撤通知共锁：即使调用方已通过 project 检查，取消后的迟到更新也不能复活卡片。
            if (RideProgress.endedIds.contains(id)) return false;
            // 新录制的启动通知已绑定身份后，迟到的旧快照不能覆盖同一个通知 ID。
            if (RideProgress.recordingId != null && !id.equals(RideProgress.recordingId)) return false;
            if (projection != null && projection.opt("recordingId") instanceof String
                && !id.equals(rideId(projection.optString("recordingId")))) return false;
            long now = android.os.SystemClock.elapsedRealtime();
            if (RideProgress.signature != null && now - RideProgress.submittedAt < 1_000L) return false;
            RideView view = new RideView(c, projection);
            String signature = id + " | " + view.signature;
            if (signature.equals(RideProgress.signature) && now - RideProgress.submittedAt < 4_000L) return false;
            ensureRideChannel(c);
            Notification notification = buildRide(c, view, id);
            // 只记录白名单状态文案；不要把数值、UUID、投影原文或位置送进通用日志。
            if (!notifyLogged(c, ID_RIDE, notification, "ride", c.getString(R.string.ride_title),
                c.getString(view.stateRes), null)) return false;
            RideProgress.recordingId = id;
            RideProgress.signature = signature;
            RideProgress.submittedAt = now;
            return true;
        }
    }

    /** 撤掉本轮录制卡并失效备忘，不影响充电、后台同步或其它录制文件。 */
    static void cancelRide(Context c) {
        synchronized (RideProgress.LOCK) {
            if (RideProgress.recordingId != null) {
                RideProgress.endedIds.add(RideProgress.recordingId);
                // 只留最近八轮，避免进程长期录制累积；新 UUID 的启动不会清掉旧轮 tombstone。
                while (RideProgress.endedIds.size() > 8)
                    RideProgress.endedIds.remove(RideProgress.endedIds.iterator().next());
            }
            RideProgress.recordingId = null;
            RideProgress.signature = null;
            RideProgress.submittedAt = 0;
            Progress.forget(ID_RIDE);
            try { cancel(c, ID_RIDE); } catch (RuntimeException ignored) { }
        }
    }

    /** 结束请求可能迟于新录制启动；只撤掉仍由同一个 UUID 持有的卡片与备忘。 */
    static void cancelRideFor(Context c, String recordingId) {
        String id = rideId(recordingId);
        if (id.isEmpty()) return;
        synchronized (RideProgress.LOCK) {
            if (RideProgress.recordingId == null) {
                // 冷进程没有内存身份，只认系统现存的无 tag 录制卡上同一个 UUID，不碰未知/新卡。
                try {
                    NotificationManager nm = c.getSystemService(NotificationManager.class);
                    boolean matched = false;
                    if (nm != null) for (android.service.notification.StatusBarNotification active : nm.getActiveNotifications()) {
                        Notification notification = active.getNotification();
                        if (active.getId() == ID_RIDE && active.getTag() == null && notification != null
                                && notification.extras != null
                                && id.equals(rideId(notification.extras.getString(EXTRA_RIDE_ID)))) {
                            matched = true; break;
                        }
                    }
                    if (!matched) return;
                    RideProgress.recordingId = id;
                } catch (RuntimeException unavailable) { return; }
            }
            if (!id.equals(RideProgress.recordingId)) return;
            cancelRide(c);
        }
    }

    private static final class RideProgress {
        static final Object LOCK = new Object();
        static final java.util.LinkedHashSet<String> endedIds = new java.util.LinkedHashSet<>();
        static String recordingId, signature;
        static long submittedAt;
    }

    private static void ensureRideChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CH_RIDE) == null) {
                channel(nm, CH_RIDE, c.getString(R.string.ride_channel),
                    c.getString(R.string.ride_channel_desc), NotificationManager.IMPORTANCE_LOW, false);
            }
        } catch (RuntimeException ignored) {
            // 系统渠道查询失败仍提供有效的前台服务通知，不借此结束录制。
        }
    }

    private static Notification buildRide(Context c, RideView view, String id) {
        Notification.Builder b = rideBuilder(c, view, id);
        if (Build.VERSION.SDK_INT >= 36) {
            if (LiveUpdate.promoteRide(c, b, view.criticalText)) {
                try { return b.build(); } catch (Throwable ignored) { }
            }
            // OEM 能力调用可能只完成一半；重新搭普通通知，不能遗留半写入的提升属性。
            b = rideBuilder(c, view, id);
        }
        return b.build();
    }

    private static Notification.Builder rideBuilder(Context c, RideView view, String id) {
        PendingIntent open = openRide(c, id);
        // 只附录制 UUID，供冷进程安全撤卡；不放 session/VIN/位置或其它用户数据。
        android.os.Bundle extras = new android.os.Bundle();
        if (!id.isEmpty()) extras.putString(EXTRA_RIDE_ID, id);
        Notification.Builder b = base(c, CH_RIDE, R.string.ride_title, 0)
            .addExtras(extras)
            .setContentText(view.content)
            .setStyle(new Notification.BigTextStyle().bigText(view.expanded))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(Notification.PRIORITY_LOW)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(false);
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_notify),
            c.getString(R.string.ride_action_open), open).build());
        if (!id.isEmpty() && !view.terminal) {
            Intent stop = new Intent(c, RideService.class).setAction(RideService.ACTION_STOP)
                .setData(android.net.Uri.parse("zeehowebnext://ride/" + id))
                .putExtra(RideService.EXTRA_RECORDING_ID, id);
            PendingIntent end = PendingIntent.getService(c, rideRequestCode(id, true), stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_notify),
                c.getString(R.string.ride_action_end), end).build());
        }
        return b;
    }

    private static PendingIntent openRide(Context c, String id) {
        Intent intent = new Intent(c, CouiMainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .setData(android.net.Uri.parse("zeehowebnext://ride/" + id))
            .putExtra("from_recovery", true)
            .putExtra("open_ride_recording", id);
        return PendingIntent.getActivity(c, rideRequestCode(id, false), intent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static int rideRequestCode(String id, boolean stop) {
        // UUID 放进 data 参与 PendingIntent 身份比较；哈希即使碰撞也不会改写旧卡的 stop UUID。
        return (stop ? 0x30000000 : 0x20000000) | (id.hashCode() & 0x0fffffff);
    }

    private static String rideId(String value) {
        if (value == null) return "";
        try {
            String id = value.trim();
            String canonical = java.util.UUID.fromString(id).toString();
            return canonical.equalsIgnoreCase(id) ? canonical : "";
        } catch (RuntimeException ignored) { return ""; }
    }

    /** 只读服务给出的不可变快照，指标与 GPS 各自过新鲜度闸门，不用接收时刻续命。 */
    private static final class RideView {
        final int stateRes;
        final boolean terminal;
        final String content, expanded, signature, criticalText;

        RideView(Context c, JSONObject projection) {
            JSONObject p = projection == null ? new JSONObject() : projection;
            boolean connected = p.optBoolean("connected", false);
            String state = p.optString("recordState", p.optString("state", "waiting"));
            switch (state) {
                case "recording": stateRes = connected ? R.string.ride_state_recording : R.string.ride_state_gap; break;
                case "gap": stateRes = R.string.ride_state_gap; break;
                case "ending": stateRes = R.string.ride_state_ending; break;
                case "completed": stateRes = R.string.ride_state_saved; break;
                case "interrupted": stateRes = R.string.ride_state_interrupted; break;
                case "save_failed": case "error": stateRes = R.string.ride_state_error; break;
                default: state = "waiting"; stateRes = R.string.ride_state_waiting; break;
            }
            // 保存失败/错误仍可能持有活会话，保留匹配 UUID 的结束入口；只有确实结束才省略。
            terminal = "completed".equals(state) || "interrupted".equals(state);
            JSONObject telemetry = p.optJSONObject("telemetry");
            JSONObject times = p.optJSONObject("times");
            if (times == null) times = p.optJSONObject("telemetryTimes");
            long now = System.currentTimeMillis();
            Double carSpeed = connected ? rideMetric(telemetry, times, "speedKph", now, 0, 400) : null;
            Double soc = connected ? rideMetric(telemetry, times, "socPercent", now, 0, 100) : null;
            Double mode = connected ? rideMetric(telemetry, times, "modeRaw", now, 0, 0xffffffffL) : null;
            Double gear = connected ? rideMetric(telemetry, times, "gearCode", now, 0, 3) : null;
            int gearCode = telemetry != null && telemetry.has("modeRaw") ? CouiGaugePolicy.gearCode(mode)
                : gear != null && gear == Math.rint(gear) ? gear.intValue() : -1;
            JSONObject gps = p.optJSONObject("gps");
            Double gpsSpeed = gps == null ? null : rideNumber(gps.opt("speedKph"), 0, 400);
            boolean gpsFresh = gps != null && gps.optBoolean("enabled", false)
                && "fresh".equals(gps.optString("state")) && gpsSpeed != null
                && rideLong(gps.opt("seq")) > 0 && rideFresh(gps.opt("at"), now);
            boolean useGps = gpsFresh && (!p.optBoolean("gpsOver50", false)
                || carSpeed != null && carSpeed > 45);
            Double speed = useGps ? gpsSpeed : carSpeed;
            String source = useGps ? "gps" : speed == null ? "unknown" : "car";
            String unknown = c.getString(R.string.ride_value_unknown);
            String speedValue = speed == null ? unknown
                : c.getString(R.string.inductive_key_unit_speed, Long.toString(Math.round(speed)));
            String socValue = soc == null ? unknown
                : c.getString(R.string.inductive_key_unit_percent, Long.toString(Math.round(soc)));
            int gearRes;
            switch (gearCode) {
                case 0: gearRes = R.string.ride_gear_assist; break;
                case 1: gearRes = R.string.ride_gear_eco; break;
                case 2: gearRes = R.string.ride_gear_street; break;
                case 3: gearRes = R.string.ride_gear_sport; break;
                default: gearRes = R.string.ride_gear_unknown; break;
            }
            long elapsedMs = rideLong(p.opt("elapsedMs"));
            String elapsed = String.format(Locale.ROOT, "%02d:%02d:%02d", elapsedMs / 3_600_000L,
                elapsedMs / 60_000L % 60, elapsedMs / 1_000L % 60);
            content = c.getString(R.string.ride_notification_content,
                c.getString(useGps ? R.string.ride_gps_speed : R.string.ride_speed, speedValue), c.getString(stateRes));
            expanded = c.getString(R.string.ride_notification_expanded, content,
                c.getString(R.string.ride_soc, socValue), c.getString(R.string.ride_gear, c.getString(gearRes)),
                c.getString(R.string.ride_elapsed, elapsed));
            signature = state + " | connected=" + connected + " | " + source + " | " + speedValue
                + " | " + socValue + " | gear=" + gearCode + " | elapsed=" + elapsedMs / 4_000L;
            criticalText = speed != null ? Math.round(speed) + "km/h" : soc != null ? Math.round(soc) + "%" : "";
        }
    }

    private static Double rideMetric(JSONObject telemetry, JSONObject times, String key,
                                     long now, double min, double max) {
        if (telemetry == null || times == null || !rideFresh(times.opt(key), now)) return null;
        return rideNumber(telemetry.opt(key), min, max);
    }

    private static Double rideNumber(Object value, double min, double max) {
        if (!(value instanceof Number)) return null;
        double number = ((Number) value).doubleValue();
        return Double.isFinite(number) && number >= min && number <= max ? number : null;
    }

    private static long rideLong(Object value) {
        if (!(value instanceof Number) || !Double.isFinite(((Number) value).doubleValue())) return 0;
        long number = ((Number) value).longValue();
        return number >= 0 ? number : 0;
    }

    private static boolean rideFresh(Object at, long now) {
        long time = rideLong(at);
        return time > 0 && time <= now && now - time < 10_000L;
    }

    static boolean message(Context c, NativeStore.Status s) {
        String title = s.msgTitle == null || s.msgTitle.isEmpty()
            ? c.getString(R.string.notify_message_title) : s.msgTitle;
        String text = c.getString(R.string.notify_message_text, s.noRead, title);
        String skip = s.noRead <= 0 ? "没有未读消息"
            : !NativeStore.notifyOn(c, NativeStore.N_MESSAGE) ? "设置里关闭了「官方消息」通知" : null;
        if (skip != null) return notifyLogged(c, ID_MSG, null, "message", title, text, skip);
        Notification.Builder b = base(c, CH_MSG, R.string.notify_message_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setNumber(s.noRead)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(false)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setWhen(s.msgAt > 0 ? s.msgAt : System.currentTimeMillis());
        return notifyLogged(c, ID_MSG, b.build(), "message", title, text, null);
    }

    /**
     * 逐条消息通知（2026-11-01 用户要求：每条单独发，不得合并成"3条信息"；官方时间要可见）。
     *
     * 通知身份：用**通知 tag + 固定 id**，而不是从哈希算一个数字 id。
     * 历史坑：数字槽位只有 64 个，且区间与盲盒通知（1200 起）重叠——两条不同消息会互相覆写、
     * 消息与盲盒也会互相顶掉，等于把用户明确禁止的"合并"换个方式做了一遍。tag 用完整
     * messageId（系统按 tag+id 区分），所以不同消息永不碰撞，同一条消息重发即覆盖。
     *
     * 时间：when 用**官方 messageTime**（有就设），setShowWhen(true) 让用户看到官方发出时间；
     * 解析不到官方时间时不拿接收时钟冒充，只显示正文里的官方时间串（或什么都不显示）。
     */
    static final int MSG_ID = 1200;

    /** 逐条消息的通知 tag（同一条消息重发即覆盖同一条通知）。 */
    static String messageTag(String mid) {
        return "msg:" + (mid == null ? "" : mid);
    }

    static boolean messageOne(Context c, String mid, String content, String officialTime, long officialWhen) {
        String title = content == null || content.isEmpty()
            ? c.getString(R.string.notify_message_title) : content;
        String text = officialTime == null || officialTime.isEmpty()
            ? c.getString(R.string.notify_message_title)
            : c.getString(R.string.notify_message_one_text, officialTime);
        String skip = !NativeStore.notifyOn(c, NativeStore.N_MESSAGE) ? "设置里关闭了「官方消息」通知" : null;
        if (skip != null) return notifyLogged(c, messageTag(mid), MSG_ID, null, "message", title, text, skip);
        Notification.Builder b = base(c, CH_MSG, R.string.notify_message_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(false)
            .setCategory(Notification.CATEGORY_MESSAGE);
        // 解析出官方时间时才把系统时间戳打开（并绑到官方时刻），
        // 解析不到就不要拿接收时钟冒充——那正是本方法注释里承诺的语义。
        if (officialWhen > 0) b.setWhen(officialWhen).setShowWhen(true);
        else b.setShowWhen(false);
        return notifyLogged(c, messageTag(mid), MSG_ID, b.build(), "message", title, text, null);
    }

    /**
     * 逐条模式启用后旧合并通知（ID_MSG）必须撤掉；同时把已发出去的逐条卡一并清掉
     * （未读变 0、关分组、回前台都要走这里，否则逐条卡会永久挂在通知栏）。
     */
    static void cancelMessage(Context c) {
        cancel(c, ID_MSG);
        java.util.Set<String> keys = NativeStore.sentMessageTags(c);
        for (String key : keys) {
            int separator = key.indexOf('|');
            if (separator < 0) continue;
            String tag = messageTag(key.substring(separator + 1));
            try { NotificationManagerCompatCancelTag(c, tag, MSG_ID); } catch (RuntimeException ignored) { }
        }
        // 撤卡只影响通知栏；已推送记录必须保留，否则下一条新消息会把历史消息一起重发。
    }

    /** 只撤系统通知，不碰本地 tombstone（重发保护用）。 */
    private static void NotificationManagerCompatCancelTag(Context c, String tag, int id) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager)
                c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(tag, id);
        } catch (RuntimeException ignored) { }
    }

    /** 这条消息是否已经成功提交过（按稳定账号 + messageId，跨进程）。 */
    static boolean messageAlreadySent(Context c, String accountId, String mid) {
        return NativeStore.messageSent(c, accountId, mid);
    }

    /** 记下"已成功提交"：既做重发保护，也用来在取消时按 tag 撤掉所有逐条卡。 */
    static void markMessageSent(Context c, String accountId, String mid) {
        NativeStore.markMessageSent(c, accountId, mid);
    }

    static boolean chargeStart(Context c, NativeStore.Status s) {
        String text = s.soc >= 0
            ? c.getString(R.string.notify_charge_start_text, s.soc)
            : c.getString(R.string.notify_charge_start_text_unknown);
        String skip = !allowed(c) ? "系统通知权限未开启"
            : !NativeStore.notifyOn(c, NativeStore.N_CHARGE_START) ? "设置里关闭了「开始充电」通知" : null;
        if (skip != null) { notifyLogged(c, ID_START, null, "charge_start",
            c.getString(R.string.notify_charge_start_title), text, skip); return false; }
        Notification.Builder b = base(c, CH_CHARGE, R.string.notify_charge_start_title, 0)
            .setContentTitle(c.getString(R.string.notify_charge_start_title))
            .setContentText(text)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000L)
            .setOnlyAlertOnce(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPriority(Notification.PRIORITY_HIGH);
        return notifyLogged(c, ID_START, b.build(), "charge_start",
            c.getString(R.string.notify_charge_start_title), text, null);
    }

    static void chargeProgress(Context c, NativeStore.Status s) {
        synchronized (NativeStore.LOCK) { chargeProgressLocked(c, s); }
    }

    /** 显示偏好刷新只更新进度卡；守住正常后台/身份/时钟闸门，不重放开始、停止或已满事件。 */
    static void refreshBatteryDisplay(Context c) {
        synchronized (NativeStore.LOCK) {
            NativeStore.Session session = NativeStore.snapshot(c);
            NativeStore.Status s = NativeStore.status(c);
            if (!NativeStore.backgroundEnabled(c) || AppState.foreground
                || !PendingEvents.current(c, session, true) || !session.vin.equals(s.vin)
                || !StatusFeed.freshVehicle(s) || !s.chargeKnown || s.charge != 1
                || !NativeStore.chargingEnabled(c) || !NativeStore.notifyOn(c, NativeStore.N_CHARGE_PROGRESS)) {
                cancelChargeProgress(c);
                return;
            }
            chargeProgressLocked(c, s);
        }
    }

    private static void chargeProgressLocked(Context c, NativeStore.Status s) {
        String title = s.soc >= 0 ? c.getString(R.string.notify_charge_title, s.soc)
            : c.getString(R.string.notify_charge_title_unknown);
        String skip = s.charge != 1 ? "本次没有明确的充电状态"
            : !NativeStore.notifyOn(c, NativeStore.N_CHARGE_PROGRESS) ? "设置里关闭了「充电进度」通知" : null;
        if (skip != null) { notifyLogged(c, ID_CHARGE, null, "charge_progress", title, "", skip); return; }
        // 只换显示值；Status/采样/时间估算继续消费车机原始值，long 防止翻倍溢出。
        String power = powerText((long) s.power * PanelStore.batteryDisplayScale(c, s.vin));
        String time = timeText(c, s);
        String text;
        if (!power.isEmpty() && !time.isEmpty()) text = power + " · " + time;
        else if (!power.isEmpty()) text = power;
        else if (!time.isEmpty()) text = time;
        else text = c.getString(R.string.notify_charge_unknown);

        Notification.Builder b = base(c, CH_CHARGE, R.string.notify_charge_title_unknown, 0)
            .setContentTitle(s.soc >= 0
                ? c.getString(R.string.notify_charge_title, s.soc)
                : c.getString(R.string.notify_charge_title_unknown))
            .setContentText(text)
            .setSubText(s.vehicleName)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setWhen(s.updatedAt > 0 ? s.updatedAt : System.currentTimeMillis());
        if (s.soc >= 0 && s.soc <= 100) {
            b.setProgress(100, s.soc, false);
        }
        // Android 16+ 实况通知（Live Updates）：拿到资格就把这条升级成「提升常驻」，
        // 状态栏多一个电量胶囊、通知栏顶部展开不可折叠。拿不到资格（旧系统 / 用户关了实况 /
        // OEM 裁剪）就保持上面那条普通进度条——**同一条通知，不是两条**。
        boolean promoted = LiveUpdate.promote(c, b, s);
        // 2026-11-03 日志审计：充电进度是**同一条常驻通知反复覆盖**，每次轮询都记
        // attempt + submitted 两条。真机 30 分钟里 "充电中 · 53%" 记了 14 条、"57%" 10 条，
        // 而内容（电量/功率/剩余时间）根本没变——纯噪声。
        // 现在内容跟上次完全一样就不重投也不记日志；电量/功率/时间任一变化才照常刷新。
        // 分隔符用不可打印字符会写坏源码（真机上成了裸 NUL 字节，javac 直接报错），改用稳定的字符串。
        // 同内容但资格/展示模式变化也必须重新提交；车辆显示名同样是可见内容。
        final String signature = title + " | " + text + " | " + s.vehicleName + " | promoted=" + promoted;
        // ⚠️ **先投递、成功才记账**（2026-11-04 审查）：
        // 以前 memoize() 在投递之前就把签名写进 SEEN，一旦这次被系统拦下（通知权限关了、
        // 渠道被用户关闭）或 nm.notify 临时抛异常，签名已经被消费——恢复正常后同样的电量/功率/ETA
        // 会被当成"内容没变"永久跳过，充电卡一直不出现，只能等电量涨一格才刷新出来。
        // 探针实证：权限恢复后同内容重投 0 次、SOC 变了才 1 次。
        if (Progress.seen(ID_CHARGE, signature)) return;
        if (!notifyLogged(c, ID_CHARGE, b.build(), "charge_progress", title, text, null)) return;
        Progress.remember(ID_CHARGE, signature);
    }

    /**
     * 进度类常驻通知上次真正投出去的内容，只服务"内容没变就别重投"。
     *
     * 放在独立嵌套类里（而不是直接写成本类字段）：这个类的用法就是"一处写一处读"，
     * 单独封起来更容易看清它只是备忘、不参与业务判定。
     * 取消通知时必须 forget()——否则下次充电同样的电量会被当成"没变"而不显示。
     *
     * 顺带命中一条官方要求：实况通知"用户手动收掉后不许再重投"。内容签名不变就不重投，
     * 正好让被收掉的卡不会因为下一轮同电量的轮询又弹回来。这是巧合但刻意保留。
     */
    private static final class Progress {
        private static final java.util.Map<Integer, String> SEEN = new java.util.concurrent.ConcurrentHashMap<>();
        /** true = 和上次**成功投出去**的内容一样，可以跳过；false = 内容变了或没有记录。 */
        static boolean seen(int id, String signature) {
            return signature.equals(SEEN.get(id));
        }
        /** 只有系统真的接受了这次提交才调用；失败绝不能消费签名，否则恢复后不会再重试。 */
        static void remember(int id, String signature) { SEEN.put(id, signature); }
        static void forget(int id) { SEEN.remove(id); }
        static void clear() { SEEN.clear(); }
    }

    /**
     * Android 16（API 36）实况通知 / 提升常驻（Live Updates）。
     *
     * **API 36 的类与方法只准出现在这个嵌套类里**：主类、其它方法都不直接引用
     * `Notification.ProgressStyle` 或 `canPostPromotedNotifications()`。这样在 API 26~35
     * 的老系统上，方法表里根本不会出现这些符号，不存在 ART 校验/类加载失败的风险
     * （同一份 dex 要在 minSdk 26 的设备上跑）。
     *
     * 官方资格清单（缺一条系统就静默不提升，不报错）：
     * style 必须是 Standard/BigText/Call/ProgressStyle/Metric 之一、清单声明
     * POST_PROMOTED_NOTIFICATIONS、setRequestPromotedOngoing(true)、必须 setOngoing、
     * 必须有 contentTitle、不得有 RemoteViews、不得是分组摘要、不得 setColorized(true)、
     * 渠道不得 IMPORTANCE_MIN。我们的 CH_CHARGE 是 IMPORTANCE_LOW，满足。
     *
     * 返回 true 只代表"已经按实况去申请了"，**不代表系统一定提升**——是否真的提升由
     * 系统决定（FLAG_PROMOTED_ONGOING 才说明成功），所以调用方不需要拿它做分支。
     */
    private static final class LiveUpdate {
        static boolean promoteRide(Context c, Notification.Builder b, String criticalText) {
            if (Build.VERSION.SDK_INT < 36) return false;
            try {
                NotificationManager nm = c.getSystemService(NotificationManager.class);
                if (nm == null || !nm.canPostPromotedNotifications()) return false;
                b.setRequestPromotedOngoing(true);
                if (criticalText != null && !criticalText.isEmpty() && criticalText.length() <= 7) {
                    b.setShortCriticalText(criticalText);
                }
                // BigText 是合法实况样式；录制没有终点进度，不伪造 ProgressStyle、ETA 或路线。
                return true;
            } catch (Throwable ignored) {
                return false; // 只放弃提升申请，由外层重新构建普通前台服务通知。
            }
        }

        static boolean promote(Context c, Notification.Builder b, NativeStore.Status s) {
            if (Build.VERSION.SDK_INT < 36) return false;
            try {
                NotificationManager nm = c.getSystemService(NotificationManager.class);
                // 用户可能在「设置 → 通知 → 实况通知」里关掉本 App；关了就老实回落普通进度条。
                if (nm == null || !nm.canPostPromotedNotifications()) return false;
                boolean known = s.soc >= 0 && s.soc <= 100;
                b.setRequestPromotedOngoing(true);
                // 胶囊上限 96dp、建议不超过 7 个字符："61%" 够用；电量未知就不写，让系统只显示图标。
                if (known) b.setShortCriticalText(s.soc + "%");
                b.setStyle(new Notification.ProgressStyle()
                    .setStyledByProgress(true)
                    .setProgress(known ? s.soc : 0)
                    .setProgressIndeterminate(!known));
                return true;
            } catch (Throwable ignored) {
                // setRequestPromotedOngoing 在部分文档里标为 36.1（Android 16 QPR1）；OEM 也可能裁剪。
                // 任何异常都当"没有实况资格"，退回普通进度条，绝不让通知整体失败。
                return false;
            }
        }
    }

    static boolean chargeFull(Context c, NativeStore.Status s) {
        String text = s.soc >= 0
            ? c.getString(R.string.notify_charge_full_text, s.soc)
            : c.getString(R.string.notify_charge_full_text_unknown);
        String title = c.getString(R.string.notify_charge_full_title);
        String skip = !allowed(c) ? "系统通知权限未开启"
            : !NativeStore.notifyOn(c, NativeStore.N_CHARGE_FULL) ? "设置里关闭了「已充满」通知" : null;
        if (skip != null) { notifyLogged(c, ID_FULL, null, "charge_full", title, text, skip); return false; }
        Notification.Builder b = base(c, CH_CHARGE_EVENT, R.string.notify_charge_full_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPriority(Notification.PRIORITY_HIGH)
            .setOnlyAlertOnce(false);
        return notifyLogged(c, ID_FULL, b.build(), "charge_full", title, text, null);
    }

    /** 充电中途结束（未充满）：和「已充满」分开一条通知，避免用户以为已经充满。 */
    static boolean chargeStopped(Context c, NativeStore.Status s) {
        String text = s.soc >= 0
            ? c.getString(R.string.notify_charge_stop_text, s.soc)
            : c.getString(R.string.notify_charge_stop_text_unknown);
        String title = c.getString(R.string.notify_charge_stop_title);
        String skip = !allowed(c) ? "系统通知权限未开启"
            : !NativeStore.notifyOn(c, NativeStore.N_CHARGE_STOP) ? "设置里关闭了「充电结束」通知" : null;
        if (skip != null) { notifyLogged(c, ID_STOP, null, "charge_stop", title, text, skip); return false; }
        Notification.Builder b = base(c, CH_CHARGE_EVENT, R.string.notify_charge_stop_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPriority(Notification.PRIORITY_HIGH)
            .setOnlyAlertOnce(false);
        return notifyLogged(c, ID_STOP, b.build(), "charge_stop", title, text, null);
    }

    /** 低电量（默认关闭，用户自己开）：同一次放电只提醒一次，充电或回到 25% 以上后复位。 */
    static boolean lowBattery(Context c, NativeStore.Status s) {
        String title = c.getString(R.string.notify_low_title);
        String text = s.soc >= 0 ? c.getString(R.string.notify_low_text, s.soc) : "";
        String skip = !allowed(c) ? "系统通知权限未开启"
            : s.soc < 0 ? "这次轮询没有电量的数"
            : !NativeStore.notifyOn(c, NativeStore.N_LOW) ? "设置里关闭了「低电量提醒」" : null;
        if (skip != null) { notifyLogged(c, ID_LOW, null, "low", title, text, skip); return false; }
        Notification.Builder b = base(c, CH_ALERTS, R.string.notify_low_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPriority(Notification.PRIORITY_HIGH);
        return notifyLogged(c, ID_LOW, b.build(), "low", title, text, null);
    }

    /** 在线 → 离线的那一次跃迁（默认关闭）。 */
    static boolean offline(Context c, NativeStore.Status s) {
        String title = c.getString(R.string.notify_offline_title);
        String text = c.getString(R.string.notify_offline_text,
            s.vehicleName.isEmpty() ? c.getString(R.string.app_name) : s.vehicleName);
        String skip = !allowed(c) ? "系统通知权限未开启"
            : !NativeStore.notifyOn(c, NativeStore.N_OFFLINE) ? "设置里关闭了「离线提醒」" : null;
        if (skip != null) { notifyLogged(c, ID_OFFLINE, null, "offline", title, text, skip); return false; }
        Notification.Builder b = base(c, CH_ALERTS, R.string.notify_offline_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPriority(Notification.PRIORITY_HIGH);
        return notifyLogged(c, ID_OFFLINE, b.build(), "offline", title, text, null);
    }

    /** 胎压异常（默认关闭，15 分钟兜底任务里检查）。 */
    static boolean tire(Context c, String pos, double bar, int warn) {
        String value = Double.isFinite(bar) && bar >= 0 ? String.format(Locale.CHINA, "%.1f", bar) : "\u2014";
        String title = c.getString(R.string.notify_tire_title);
        String text = c.getString(R.string.notify_tire_text, pos, value,
            c.getString(warn > 0 ? R.string.tire_reason_warn : R.string.tire_reason_low));
        String skip = !allowed(c) ? "系统通知权限未开启"
            : !NativeStore.notifyOn(c, NativeStore.N_TIRE) ? "设置里关闭了「胎压提醒」" : null;
        if (skip != null) { notifyLogged(c, ID_TIRE, null, "tire", title, text, skip); return false; }
        Notification.Builder b = base(c, CH_ALERTS, R.string.notify_tire_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPriority(Notification.PRIORITY_HIGH);
        return notifyLogged(c, ID_TIRE, b.build(), "tire", title, text, null);
    }

    /** 自动抓取的常驻“等待中”通知（前台服务用，不响铃）。 */
    static Notification captureWaiting(Context c) {
        Notification.Builder b = base(c, CH_CAPTURE_WAIT, R.string.capture_wait_title, 0)
            .setContentTitle(c.getString(R.string.capture_wait_title))
            .setContentText(c.getString(R.string.capture_wait_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(Notification.PRIORITY_MIN)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setShowWhen(false);
        // 页面打不开/卡住时，用户仍能从通知栏一键停 VPN，恢复网络。
        Intent stop = new Intent(c, AutoCaptureService.class).setAction(AutoCaptureService.ACTION_STOP);
        PendingIntent sp = PendingIntent.getService(c, 501, stop,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        b.addAction(new Notification.Action.Builder(
            Icon.createWithResource(c, R.drawable.ic_notify),
            c.getString(R.string.capture_cancel), sp).build());
        return b.build();
    }

    static void captureSuccess(Context c, String uid) {
        withOutcome("ok", () -> captureSuccessCaptured(c, uid));
    }

    private static void captureSuccessCaptured(Context c, String uid) {
        String masked = uid == null ? "" : uid.trim();
        if (masked.length() > 10) masked = masked.substring(0, 8) + "…";
        String text = masked.isEmpty()
            ? c.getString(R.string.capture_success_text_unknown)
            : c.getString(R.string.capture_success_text, masked);
        String title = c.getString(R.string.capture_success_title);
        String skip = !allowed(c) ? "系统通知权限未开启"
            : !NativeStore.notifyOn(c, NativeStore.N_CAPTURE) ? "设置里关闭了「抓取结果」通知" : null;
        if (skip != null) { notifyLogged(c, ID_CAPTURE_DONE, null, "capture", title, text, skip); return; }
        Notification.Builder b = base(c, CH_CAPTURE_DONE, R.string.capture_success_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setPriority(Notification.PRIORITY_HIGH)
            .setVisibility(Notification.VISIBILITY_PRIVATE);
        notifyLogged(c, ID_CAPTURE_DONE, b.build(), "capture", title, text, null);
    }

    /** 抓取转人工：错误页已显示带 token 的 URL，提示用户复制。 */
    static void captureManual(Context c) {
        String title = "请复制签到页地址";
        String text = "极核显示「网页无法打开」后，长按复制错误页里的网址，回到面板粘贴。";
        String skip = !allowed(c) ? "系统通知权限未开启"
            : !NativeStore.notifyOn(c, NativeStore.N_CAPTURE) ? "设置里关闭了「抓取结果」通知" : null;
        if (skip != null) { notifyLogged(c, ID_CAPTURE_DONE, null, "capture", title, text, skip); return; }
        Notification.Builder b = base(c, CH_CAPTURE_DONE, R.string.capture_success_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PRIVATE);
        notifyLogged(c, ID_CAPTURE_DONE, b.build(), "capture", title, text, null);
    }

    static void captureFailed(Context c, String message) {
        withOutcome("failed", () -> captureFailedCaptured(c, message));
    }

    private static void captureFailedCaptured(Context c, String message) {
        String text = message == null || message.isEmpty()
            ? c.getString(R.string.capture_failed_text) : message;
        String title = c.getString(R.string.capture_failed_title);
        String skip = !allowed(c) ? "系统通知权限未开启"
            : !NativeStore.notifyOn(c, NativeStore.N_CAPTURE) ? "设置里关闭了「抓取结果」通知" : null;
        if (skip != null) { notifyLogged(c, ID_CAPTURE_DONE, null, "capture", title, text, skip); return; }
        Notification.Builder b = base(c, CH_CAPTURE_DONE, R.string.capture_failed_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setCategory(Notification.CATEGORY_ERROR)
            .setPriority(Notification.PRIORITY_HIGH);
        notifyLogged(c, ID_CAPTURE_DONE, b.build(), "capture", title, text, null);
    }

    static void cancelChargeProgress(Context c) {
        cancel(c, ID_CHARGE);
        cancel(c, ID_START);
    }

    static void cancelChargeStop(Context c) {
        cancel(c, ID_STOP);
    }

    static void cancelAllCharge(Context c) {
        cancel(c, ID_CHARGE);
        cancel(c, ID_START);
        cancel(c, ID_FULL);
        cancel(c, ID_STOP);
        PendingEvents.clearCharge(c);
    }

    static void cancelVehicle(Context c) {
        cancelAllCharge(c);
        cancel(c, ID_OFFLINE);
        cancel(c, ID_LOW);
        cancel(c, ID_TIRE);
        cancel(c, ID_TIRE_REAR);
        cancel(c, ID_VEHICLE_AUTH);
        PendingEvents.clearVehicle(c);
    }

    static void auth(Context c) { auth(c, NativeStore.snapshot(c), false); }

    static void auth(Context c, NativeStore.Session session, boolean vehicle) {
        if (!PendingEvents.current(c, session, vehicle)) return;
        String kind = vehicle ? PendingEvents.VEHICLE_AUTH : PendingEvents.AUTH;
        long at = vehicle ? NativeStore.vehicleAuthFailedAt(c, session) : NativeStore.authFailedAt(c);
        PendingEvents.raise(c, session, kind, at > 0 ? at : System.currentTimeMillis(), null);
        PendingEvents.attempt(c, session, kind, () -> submitAuth(c, session, vehicle));
    }

    private static boolean submitAuth(Context c, NativeStore.Session session, boolean vehicle) {
        String title = c.getString(R.string.notify_auth_title);
        String text = c.getString(R.string.notify_auth_text);
        if (vehicle && !session.name.isEmpty()) { title = session.name + " · " + title; text = session.name + " · " + text; }
        int id = vehicle ? ID_VEHICLE_AUTH : ID_AUTH;
        String skip = !NativeStore.notifyOn(c, NativeStore.N_AUTH) ? "设置里关闭了「登录失效」通知" : null;
        Notification n = base(c, CH_MSG, R.string.notify_auth_title, 0)
            .setContentTitle(title).setContentText(text).setAutoCancel(true)
            .setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_ERROR).build();
        AppLog.Scope captured = DISPATCH_SCOPE.get();
        AppLog.Scope scope = captured != null ? captured : vehicle ? NativeStore.ownerScope(c, session, "notification")
            : NativeStore.journalScope(c, session, "notification");
        return notifyLogged(c, scope, id, n, "auth", title, text, skip, "authorization_expired");
    }

    static void authRecovered(Context c, NativeStore.Session session, boolean vehicle) {
        if (!PendingEvents.current(c, session, vehicle)) return;
        PendingEvents.forget(c, session, vehicle ? PendingEvents.VEHICLE_AUTH : PendingEvents.AUTH);
        cancel(c, vehicle ? ID_VEHICLE_AUTH : ID_AUTH);
    }

    /** 只从已接受的真实开始轮次建待办；缓存对账只能领取，不能再造开始事件。 */
    static void pendingStart(Context c, NativeStore.Session session, NativeStore.Status s, boolean suppress) {
        // 电池域可能比 home 新：以本轮最新接受的采样时钟为短 TTL 起点，不借现在时间续期。
        PendingEvents.raise(c, session, PendingEvents.START, Math.max(s.updatedAt, s.batteryAt), null);
        if (suppress) PendingEvents.suppress(c, session, PendingEvents.START);
        else PendingEvents.attempt(c, session, PendingEvents.START, () -> chargeStart(c, s));
    }

    static void pendingStop(Context c, NativeStore.Session session, NativeStore.Status s, boolean suppress) {
        try {
            PendingEvents.raise(c, session, PendingEvents.STOP, s.updatedAt,
                new JSONObject().put("soc", s.soc).put("name", s.vehicleName));
            if (suppress) PendingEvents.suppress(c, session, PendingEvents.STOP);
            else submitStop(c, session, s);
        } catch (Exception ignored) { }
    }

    private static void submitStop(Context c, NativeStore.Session session, NativeStore.Status s) {
        if (PendingEvents.attempt(c, session, PendingEvents.STOP, () -> chargeStopped(c, s))) {
            NativeStore.setStopNotified(c, true);
        }
    }

    static void pendingOffline(Context c, NativeStore.Session session, NativeStore.Status s, boolean suppress) {
        try {
            PendingEvents.raise(c, session, PendingEvents.OFFLINE, s.updatedAt,
                new JSONObject().put("name", s.vehicleName));
            if (suppress) PendingEvents.suppress(c, session, PendingEvents.OFFLINE);
            else PendingEvents.attempt(c, session, PendingEvents.OFFLINE, () -> offline(c, s));
        } catch (Exception ignored) { }
    }

    static void pendingTire(Context c, NativeStore.Session session, int position, double bar, int warn, long at) {
        String kind = position == 1 ? PendingEvents.TIRE_FRONT : PendingEvents.TIRE_REAR;
        try {
            JSONObject data = new JSONObject().put("position", position).put("warn", warn);
            data.put("bar", Double.isFinite(bar) && bar >= 0 ? bar : JSONObject.NULL);
            PendingEvents.raise(c, session, kind, at, data);
            PendingEvents.attempt(c, session, kind, () -> tire(c, position, bar, warn));
        } catch (Exception ignored) { }
    }

    private static boolean tire(Context c, int position, double bar, int warn) {
        String pos = c.getString(position == 1 ? R.string.tire_front : R.string.tire_rear);
        String value = Double.isFinite(bar) && bar >= 0 ? String.format(Locale.CHINA, "%.1f", bar) : "\u2014";
        String title = c.getString(R.string.notify_tire_title);
        String text = c.getString(R.string.notify_tire_text, pos, value,
            c.getString(warn > 0 ? R.string.tire_reason_warn : R.string.tire_reason_low));
        Notification n = base(c, CH_ALERTS, R.string.notify_tire_title, 0)
            .setContentTitle(title).setContentText(text).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPriority(Notification.PRIORITY_HIGH).build();
        return notifyLogged(c, position == 1 ? ID_TIRE : ID_TIRE_REAR, n, "tire", title, text,
            NativeStore.notifyOn(c, NativeStore.N_TIRE) ? null : "设置里关闭了「胎压提醒」");
    }

    static void retryVehicleEvents(Context c, NativeStore.Session session, NativeStore.Status s) {
        if (!PendingEvents.current(c, session, true) || !StatusFeed.freshVehicle(s)) return;
        if (s.chargeKnown && s.charge == 1) {
            PendingEvents.attempt(c, session, PendingEvents.START, () -> chargeStart(c, s));
        } else if (s.chargeKnown) PendingEvents.forget(c, session, PendingEvents.START);
        if (s.chargeKnown && s.charge == 0) submitStop(c, session, s);
        else if (s.chargeKnown) PendingEvents.forget(c, session, PendingEvents.STOP);
        if (s.online == 0) PendingEvents.attempt(c, session, PendingEvents.OFFLINE, () -> offline(c, s));
        else if (s.online == 1) PendingEvents.forget(c, session, PendingEvents.OFFLINE);
        if (NativeStore.vehicleAuthFailed(c, session)) auth(c, session, true);
        else authRecovered(c, session, true);
        if (NativeStore.authFailed(c)) auth(c, session, false);
        else authRecovered(c, session, false);
    }

    static void autoTask(Context c, boolean ok, String result) {
        autoTask(c, ok, result, "", "");
    }

    /**
     * 每日任务结果通知。**一个账号一条**（多账号时），标题前面带账号名，
     * 用户一眼能看出哪个账号成功、哪个账号失败。
     *
     * 通知 id 按账号稳定 id 散开（见 {@link #taskId}）：同一个账号每次原地更新它自己那条，
     * 账号之间互不覆盖；单账号（没有稳定 id）仍用历史上的 {@link #ID_TASK}，
     * 升级前后看到的是同一条，不会突然多出一条。同一账号换 token 也还是同一条。
     */
    static void autoTask(Context c, boolean ok, String result, String accountId, String label) {
        AppLog.Scope scope = accountId == null || accountId.isEmpty() ? dispatchScope(c, "task")
            : NativeStore.accountScope(c, accountId, label, "notification");
        autoTask(c, scope, ok, result, accountId, label);
    }

    static void autoTask(Context c, AppLog.Scope scope, boolean ok, String result, String accountId, String label) {
        withScope(scope, () -> withOutcome(ok ? "ok" : "failed", () -> autoTaskCaptured(c, ok, result, accountId, label)));
    }

    private static void autoTaskCaptured(Context c, boolean ok, String result, String accountId, String label) {
        int id = taskId(accountId);
        String title = c.getString(ok ? R.string.notify_task_ok_title : R.string.notify_task_fail_title);
        if (label != null && !label.isEmpty()) title = label + " · " + title;
        String text = result == null ? "" : result;
        String skip = !allowed(c) ? "系统通知权限未开启"
            : !NativeStore.notifyOn(c, NativeStore.N_TASK) ? "设置里关闭了「每日任务」通知" : null;
        if (skip != null) { notifyLogged(c, id, null, "task", title, text, skip); return; }
        Notification.Builder b = base(c, CH_TASK,
            ok ? R.string.notify_task_ok_title : R.string.notify_task_fail_title, 0)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setPriority(Notification.PRIORITY_HIGH);
        boolean sent = notifyLogged(c, id, b.build(), "task", title, text, null);
        // 记账只在自己这条真的提交成功时写：被渠道拒绝时下次还能重试，不留幽灵 id。
        if (sent) {
            java.util.Set<Integer> ids = activeTaskIds(c);
            if (ids.add(id)) NativeStore.setTaskIds(c, joinIds(ids));
        }
    }

    /**
     * 账号 → 通知 id。空 id（老单账号路径 / 不是账号池跑的）用历史的 {@link #ID_TASK}。
     * 其余按稳定字符串哈希散到 {@link #TASK_ID_BASE} 之后的区间：只要求"同一账号每次都一样、
     * 不同账号基本不撞"，不参与任何业务判断（真正记账仍按稳定账号 id 存）。
     */
    static int taskId(String accountId) {
        if (accountId == null || accountId.isEmpty()) return ID_TASK;
        int hash = accountId.hashCode() & 0x7fffffff;
        return TASK_ID_BASE + (hash % TASK_ID_SPAN);
    }

    static int blindboxId(String accountId) {
        return accountId == null || accountId.isEmpty() ? ID_BLINDBOX
            : 1200 + ((accountId.hashCode() & 0x7fffffff) % TASK_ID_SPAN);
    }

    static void blindbox(Context c, AutoTaskRunner.Control control, boolean success,
                         boolean already, String name, int integral) {
        synchronized (NativeStore.LOCK) {
            if (!control.active(c)) return;
            int id = blindboxId(control.accountId());
            int titleRes = success ? R.string.notify_blindbox_ok
                : already ? R.string.notify_blindbox_already : R.string.notify_blindbox_failed;
            String title = c.getString(titleRes);
            String label = control.account == null ? "" : control.account.label;
            if (!label.isEmpty()) title = label + " \u00b7 " + title;
            String text = already ? c.getString(R.string.notify_blindbox_already_text)
                : !success ? c.getString(R.string.native_blindbox_failed)
                : "2".equals(NativeStore.prizeType(c, control.accountId()))
                    ? c.getString(R.string.notify_blindbox_physical, name)
                : integral >= 0 ? c.getString(R.string.notify_blindbox_points, integral)
                    : c.getString(R.string.notify_blindbox_unknown, name);
            String skip = !allowed(c) || !NativeStore.notifyOn(c, NativeStore.N_TASK)
                ? c.getString(R.string.notify_blindbox_blocked) : null;
            Notification notification = skip == null ? base(c, CH_TASK, titleRes, 0)
                .setContentTitle(title).setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS).setPriority(Notification.PRIORITY_HIGH).build() : null;
            AppLog.Scope scope = control.logScope;
            if (notifyLogged(c, scope, id, notification, "task", title, text, skip,
                success ? "ok" : already ? "already" : "failed")) {
                java.util.Set<Integer> ids = activeTaskIds(c);
                if (ids.add(id)) NativeStore.setTaskIds(c, joinIds(ids));
            }
        }
    }

    /** 本应用当前挂着的「每日任务」通知 id（含历史的单账号那条）。 */
    private static java.util.Set<Integer> activeTaskIds(Context c) {
        java.util.Set<Integer> ids = new java.util.HashSet<>();
        String saved = NativeStore.taskIds(c);
        if (!saved.isEmpty()) for (String part : saved.split(",")) {
            try { ids.add(Integer.parseInt(part.trim())); } catch (RuntimeException ignored) { }
        }
        return ids;
    }

    /** 撤掉某条之后同步记账（避免下次撤不到、留下无人认领的旧卡片）。 */
    private static void cancelTracked(Context c, int id) {
        cancel(c, id);
        java.util.Set<Integer> ids = activeTaskIds(c);
        if (ids.remove(id)) NativeStore.setTaskIds(c, joinIds(ids));
    }

    private static String joinIds(java.util.Set<Integer> ids) {
        StringBuilder out = new StringBuilder();
        for (int id : ids) { if (out.length() > 0) out.append(','); out.append(id); }
        return out.toString();
    }

    /** 只撤「每日任务」这一类（不能 cancelAll：那会把充电进度/消息一起干掉）。 */
    static void cancelTasks(Context c) {
        cancelTracked(c, ID_TASK);
        for (int id : activeTaskIds(c)) cancel(c, id);
        NativeStore.setTaskIds(c, "");
    }

    /** 账号池跑批前清掉不在本轮名单里的旧结果卡；留下的账号跑完会原地更新。 */
    static void cancelTasksExcept(Context c, java.util.Set<String> keepAccountIds) {
        java.util.Set<Integer> keep = new java.util.HashSet<>();
        keep.add(ID_TASK);
        keep.add(ID_BLINDBOX);
        if (keepAccountIds != null) for (String id : keepAccountIds) {
            keep.add(taskId(id));
            keep.add(blindboxId(id));
        }
        java.util.Set<Integer> tracked = activeTaskIds(c);
        java.util.Set<Integer> remain = new java.util.HashSet<>();
        for (int id : tracked) {
            if (keep.contains(id)) remain.add(id);
            else cancel(c, id);
        }
        if (!remain.equals(tracked)) NativeStore.setTaskIds(c, joinIds(remain));
    }

    static void action(Context c, boolean ok, String text) {
        action(c, dispatchScope(c, "action"), ok, text);
    }

    static void action(Context c, AppLog.Scope scope, boolean ok, String text) {
        withScope(scope, () -> withOutcome(ok ? "ok" : "failed", () -> actionCaptured(c, text)));
    }

    private static void actionCaptured(Context c, String text) {
        String title = c.getString(R.string.app_name);
        String body = text == null ? "" : text;
        String skip = !allowed(c) ? "系统通知权限未开启"
            : !NativeStore.notifyOn(c, NativeStore.N_ACTION) ? "设置里关闭了「车控结果」通知" : null;
        if (skip != null) { notifyLogged(c, ID_ACTION, null, "action", title, body, skip); return; }
        Notification.Builder b = base(c, CH_ACTION, R.string.app_name, 0)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true);
        notifyLogged(c, ID_ACTION, b.build(), "action", title, body, null);
    }

    /** 后台常驻通知开关（被 startForeground 调用时要先问）。 */
    static boolean serviceOn(Context c) {
        return NativeStore.notifyOn(c, NativeStore.N_SERVICE);
    }

    /** 关掉某一组时把已经挂在通知栏的同类通知撤掉（不然关了还看见，等于没关）。 */
    static void cancelGroup(Context c, String group) {
        PendingEvents.clearGroup(c, group == null ? "" : group);
        switch (group == null ? "" : group) {
            case NativeStore.N_SERVICE:
                cancel(c, ID_SERVICE);
                // 「后台状态」这条是 startForeground 挂的：只 cancel 撤不掉，系统会立刻把
                // 前台服务的通知重新显示出来。必须让服务自己退出前台态才真的生效
                // （2026-11-23 核查：COUI 设置页直接写 NativeStore 不经过旧 WebView 桥，
                //  原来只有 ShellBridge 会补这一步，原生页面关开关等于无效）。
                MonitorService.refreshServiceNotificationNow(c);
                break;
            case NativeStore.N_MESSAGE: cancelMessage(c); break;
            case NativeStore.N_CHARGE_START: cancel(c, ID_START); break;
            case NativeStore.N_CHARGE_PROGRESS: cancel(c, ID_CHARGE); break;
            case NativeStore.N_CHARGE_FULL: cancel(c, ID_FULL); break;
            case NativeStore.N_CHARGE_STOP: cancel(c, ID_STOP); break;
            case NativeStore.N_TASK: cancelTasks(c); break;
            case NativeStore.N_LOW: cancel(c, ID_LOW); break;
            case NativeStore.N_OFFLINE: cancel(c, ID_OFFLINE); break;
            case NativeStore.N_TIRE: cancel(c, ID_TIRE); cancel(c, ID_TIRE_REAR); break;
            case NativeStore.N_AUTH: cancel(c, ID_AUTH); cancel(c, ID_VEHICLE_AUTH); break;
            case NativeStore.N_CAPTURE: cancel(c, ID_CAPTURE_WAIT); cancel(c, ID_CAPTURE_DONE); break;
            case NativeStore.N_ACTION: cancel(c, ID_ACTION); break;
            default: break;
        }
    }

    static void cancelService(Context c) {
        cancel(c, ID_SERVICE);
    }

    static void cancelAll(Context c) {
        synchronized (NativeStore.LOCK) { cancelAllLocked(c); }
    }

    private static void cancelAllLocked(Context c) {
        // 和单条 cancel 一致，撤卡前无条件失效签名，投递与撤销不能交错留下幽灵备忘。
        Progress.clear();
        PendingEvents.clearAll(c);
        AppLog.Scope scope = dispatchScope(c, "all");
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) { NotifyLog.trace(scope, "all", "撤销全部通知", "cancel_failed", "warn", "系统通知服务不可用"); return; }
        // 前台服务的常驻通知不能在这里撤：撤掉后系统会立刻按 startForeground 重新显示，
        // 等于白白抖一下；真正要它消失得让服务退出前台（MonitorService 自己会做）。
        final boolean keepService = MonitorService.isForeground();
        try {
            // 通用后台/账号清理不能拆掉录制的前台通知；身份失效由 RideService 校验并显式 cancelRide。
            for (android.service.notification.StatusBarNotification active : nm.getActiveNotifications()) {
                if (active.getId() == ID_RIDE) continue;
                if (keepService && active.getId() == ID_SERVICE && active.getTag() == null) continue;
                if (active.getTag() == null) nm.cancel(active.getId());
                else nm.cancel(active.getTag(), active.getId());
            }
        }
        catch (RuntimeException failure) {
            NotifyLog.trace(scope, "all", "撤销全部通知", "cancel_failed", "err", failure.getClass().getSimpleName());
            throw failure;
        }
        for (java.util.Map.Entry<Integer, AppLog.Scope> entry : SUBMITTED_SCOPES.entrySet()) {
            if (entry.getKey() == ID_RIDE) continue;
            NotifyLog.trace(entry.getValue(), kindFor(entry.getKey()), "撤销通知", "cancelled", "info",
                "notificationId=" + entry.getKey() + "；cancelAll；已提交系统撤销");
            if (keepService && entry.getKey() == ID_SERVICE) continue;
            SUBMITTED_SCOPES.remove(entry.getKey(), entry.getValue());
        }
        NotifyLog.trace(scope, "all", "撤销全部通知", "cancelled", "info", "已提交系统撤销");
    }

    // ---------------- 文案 ----------------

    private static String powerText(long w) {
        if (w <= 0) return "";
        if (w >= 1000) return String.format(Locale.CHINA, "功率 %.1f kW", w / 1000.0);
        return String.format(Locale.CHINA, "功率 %d W", w);
    }

    private static String timeText(Context c, NativeStore.Status s) {
        if (s.eta != null && !s.eta.isEmpty()) return s.eta;
        int min = s.fullMin;
        if (min <= 0) min = ChargeLog.estimateMinutes(c, s.vin, s.soc);
        if (min > 0 && min <= 12 * 60) {
            String clock = new SimpleDateFormat("HH:mm", Locale.CHINA)
                .format(new Date(System.currentTimeMillis() + min * 60_000L));
            return "预计 " + clock + " 充满";
        }
        if (s.charged != null && !s.charged.isEmpty()) {
            return "已充 " + s.charged;
        }
        if (s.chargedMin > 0) {
            int h = s.chargedMin / 60;
            int m = s.chargedMin % 60;
            return "已充 " + (h > 0 ? h + " 小时 " : "") + m + " 分";
        }
        return "";
    }

    private static Notification.Builder base(Context c, String channel, int titleRes, int textRes) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(c, channel)
            : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_notify)
            .setColor(0xFF2F7BF6)
            .setContentTitle(c.getString(titleRes))
            .setContentIntent(openApp(c));
        if (textRes != 0) b.setContentText(c.getString(textRes));
        return b;
    }

    private static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, CouiMainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, 0, i,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static String channelFor(int id) {
        if (id == ID_SERVICE) return CH_SERVICE;
        if (id == ID_RIDE) return CH_RIDE;
        if (id == ID_MSG || id == ID_AUTH || id == ID_VEHICLE_AUTH) return CH_MSG;
        if (id == ID_CHARGE || id == ID_START) return CH_CHARGE;
        if (id == ID_FULL || id == ID_STOP) return CH_CHARGE_EVENT;
        if (id == ID_ACTION) return CH_ACTION;
        if (id == ID_LOW || id == ID_OFFLINE || id == ID_TIRE || id == ID_TIRE_REAR) return CH_ALERTS;
        if (id == ID_CAPTURE_WAIT) return CH_CAPTURE_WAIT;
        if (id == ID_CAPTURE_DONE) return CH_CAPTURE_DONE;
        return CH_TASK;
    }

    private static String kindFor(int id) {
        switch (id) {
            case ID_SERVICE: return "service";
            case ID_RIDE: return "ride";
            case ID_MSG: return "message";
            case ID_CHARGE: return "charge_progress";
            case ID_START: return "charge_start";
            case ID_FULL: return "charge_full";
            case ID_STOP: return "charge_stop";
            case ID_LOW: return "low";
            case ID_OFFLINE: return "offline";
            case ID_TIRE: case ID_TIRE_REAR: return "tire";
            case ID_AUTH: case ID_VEHICLE_AUTH: return "auth";
            case ID_CAPTURE_WAIT: case ID_CAPTURE_DONE: return "capture";
            case ID_ACTION: return "action";
            default: return "task";
        }
    }

    /** 每次真实尝试有独立结果；只宣称已提交系统，不宣称送达或业务成功。 */
    private static boolean notifyLogged(Context c, int id, Notification n,
                                        String kind, String title, String text, String skipReason) {
        return notifyLogged(c, dispatchScope(c, kind), id, n, kind, title, text, skipReason, BUSINESS_RESULT.get());
    }

    /** 带通知 tag 的重载：逐条消息用 tag 区分身份（不同消息永不碰撞，同一条重发即覆盖）。 */
    private static boolean notifyLogged(Context c, String tag, int id, Notification n,
                                        String kind, String title, String text, String skipReason) {
        return notifyLogged(c, dispatchScope(c, kind), tag, id, n, kind, title, text, skipReason, BUSINESS_RESULT.get());
    }

    private static boolean notifyLogged(Context c, AppLog.Scope scope, int id, Notification n,
                                        String kind, String title, String text, String skipReason, String outcome) {
        return notifyLogged(c, scope, null, id, n, kind, title, text, skipReason, outcome);
    }

    private static boolean notifyLogged(Context c, AppLog.Scope scope, String tag, int id, Notification n,
                                        String kind, String title, String text, String skipReason, String outcome) {
        String channel = n == null ? channelFor(id) : n.getChannelId();
        String metadata = "notificationId=" + id + (tag == null ? "" : "；tag=" + tag) + "；channel=" + channel
            + "；businessResult=" + (outcome == null ? "unspecified" : outcome);
        NotifyLog.trace(scope, kind, title, "attempt", "info", metadata);
        if (skipReason == null && n != null) skipReason = blockedReason(c, channel);
        if (skipReason == null && n == null) skipReason = "通知内容未构建";
        if (skipReason != null) {
            String phase = skipReason.startsWith("系统") || skipReason.startsWith("通知许可") ? "blocked" : "suppressed";
            NotifyLog.record(c, scope, kind, title, text, false, skipReason, phase, "warn", metadata);
            return false;
        }
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) {
            NotifyLog.record(c, scope, kind, title, text, false, "系统通知服务不可用", "blocked", "warn", metadata);
            return false;
        }
        try {
            if (tag == null) nm.notify(id, n); else nm.notify(tag, id, n);
        } catch (RuntimeException failure) {
            NotifyLog.record(c, scope, kind, title, text, false,
                "系统提交失败：" + failure.getClass().getSimpleName(), "failed", "err", metadata);
            return false;
        }
        try { if (scope != null) SUBMITTED_SCOPES.put(id, scope); } catch (Throwable ignored) { }
        NotifyLog.record(c, scope, kind, title, text, true, "", "submitted", "ok", metadata);
        return true;
    }

    /** startForeground 的结果由真正调用它的服务提供，构建 Notification 不能冒充已经显示。 */
    static void foregroundResult(Context c, AppLog.Scope scope, int id, boolean submitted, String reason) {
        String kind = kindFor(id), title = c.getString(id == ID_SERVICE
            ? R.string.cn_history_monitor : R.string.cn_history_capture);
        NotifyLog.trace(scope, kind, title, "attempt", "info", "notificationId=" + id + "；channel=" + channelFor(id));
        try { if (submitted && scope != null) SUBMITTED_SCOPES.put(id, scope); } catch (Throwable ignored) { }
        NotifyLog.record(c, scope, kind, title, "", submitted, reason,
            submitted ? "submitted" : "failed", submitted ? "ok" : "err", "notificationId=" + id + "；channel=" + channelFor(id));
    }

    private static void cancel(Context c, int id) {
        synchronized (NativeStore.LOCK) { cancelLocked(c, id); }
    }

    private static void cancelLocked(Context c, int id) {
        // 签名必须无条件清掉：下面可能因为「从没提交过」提前 return，
        // 但内容签名只要还在，下次真的充电时同样的电量就会被当成"没变"而不显示。
        Progress.forget(id);
        AppLog.Scope scope = SUBMITTED_SCOPES.get(id);
        // 2026-11-03 真机日志审计：这个 id 本轮**根本没提交过**就别记日志。
        // 以前每次 cancelAllCharge/cancelVehicle 都无条件 cancel 四个 id 各写一条，
        // 而轮询每轮都会走一遍 —— 3.5 小时刷了 343 条"撤销通知"，其中 82% 间隔不到 5 秒，
        // 全是撤销一个本来就不存在的通知（真机只有 1 次充电却有 74 条 charge_progress 撤销）。
        //
        // ⚠️ **但系统撤销不能跟着跳过**（2026-11-04 审查）：SUBMITTED_SCOPES 只是本进程的
        // 日志归属备忘，进程被系统回收后它就是空的，而通知还挂在系统里。以前"scope == null 就 return"
        // 让切换账号/关分组时旧卡永远撤不掉；任务清理随后还会删掉持久通知 ID，那批卡再无人认领。
        // nm.cancel() 对不存在的通知本来就是无操作，所以这里只跳过日志，不跳过撤消。
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        String detail = "notificationId=" + id + "；channel=" + channelFor(id);
        if (nm == null) {
            if (scope != null) NotifyLog.trace(scope, kindFor(id), "撤销通知", "cancel_failed", "warn", detail + "；系统通知服务不可用");
            return;
        }
        try {
            nm.cancel(id);
        } catch (RuntimeException failure) {
            if (scope != null) NotifyLog.trace(scope, kindFor(id), "撤销通知", "cancel_failed", "err", detail + "；" + failure.getClass().getSimpleName());
            throw failure; // 只补诊断，不改变原来取消失败的异常语义。
        }
        SUBMITTED_SCOPES.remove(id);
        // 这次没有可归属的日志 scope（典型是跨进程重建后）：撤销已经完成，不再写一条
        // 没处归属的日志——这正是当初加提前 return 想省掉的噪声。
        if (scope != null) {
            NotifyLog.trace(scope, kindFor(id), "撤销通知", "cancelled", "info", detail + "；已向系统提交撤销，不代表之前已送达");
        }
    }

    /** 给「后台设置」按钮用：直接跳到本应用的通知/电池设置。 */
    static Intent appSettingsIntent(Context c) {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        i.setData(android.net.Uri.parse("package:" + c.getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }
}
