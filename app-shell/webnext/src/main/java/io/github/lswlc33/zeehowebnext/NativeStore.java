package io.github.lswlc33.zeehowebnext;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 原生侧持久化：网页同步下来的登录态/车辆摘要，以及通知、后台、自动任务、小组件的设置。
 *
 * 这里刻意不碰网页的 localStorage：WebView 的 localStorage 在页面进程里，原生后台服务读不到；
 * 网页每次刷新调用 ZeehoShell.syncSession/syncStatus 把需要后台用的少量字段推下来。
 */
final class NativeStore {

    private static final String SP = "webnext_native";
    // 身份核对与落盘共用锁，避免检查通过后恰好切号，旧响应仍写进新账号。
    static final Object LOCK = new Object();
    // 回执只读这份进程内不可变快照，不能为 poll 等业务锁/磁盘；身份提交期间只返回“未知”。
    private static volatile Session receiptSession;
    private static volatile boolean receiptChanging;
    private static final String K_EPOCH = "account_epoch";
    private static final String K_VEHICLE_EPOCH = "vehicle_epoch";
    private static final String K_STATUS_VIN = "status_vin";
    private static final String K_STATUS_EPOCH = "status_epoch";
    private static final String K_STATUS_NAME = "status_name";
    private static final String K_STATUS_VEHICLE_EPOCH = "status_vehicle_epoch";
    private static final String K_STATUS_ACCOUNT_ID = "status_account_id";
    private static final String K_STATUS_OWNER_ID = "status_owner_id";
    private static final String K_STATUS_OWNER_TOKEN = "status_owner_token";
    private static final String K_STATUS_OWNER_UID = "status_owner_uid";
    private static final String K_VEHICLE_AUTH_FAILED = "vehicle_auth_failed";
    private static final String K_VEHICLE_AUTH_AT = "vehicle_auth_failed_at";
    private static final String K_VEHICLE_AUTH_OWNER = "vehicle_auth_owner";
    private static final String K_VEHICLE_AUTH_TOKEN = "vehicle_auth_token";
    private static final String K_VEHICLE_AUTH_UID = "vehicle_auth_uid";
    private static final String K_VEHICLE_AUTH_CREDENTIAL = "vehicle_auth_credential";
    private static final String K_VEHICLE_AUTH_EPOCH = "vehicle_auth_epoch";
    private static final String K_VEHICLE_AUTH_FRAME = "vehicle_auth_frame";
    private static final String K_VEHICLE_AUTH_VIN = "vehicle_auth_vin";

    static final class Session {
        // token/uid 始终是「我的」账号；车辆接口只许使用合法列表中的车主凭据。
        final String accountId, token, uid, vin, name;
        final String vehicleAccountId, vehicleToken, vehicleUid;
        final long epoch, vehicleEpoch;
        Session(String accountId, String token, String uid, String vin, String name,
                String vehicleAccountId, String vehicleToken, String vehicleUid,
                long epoch, long vehicleEpoch) {
            this.accountId = accountId; this.token = token; this.uid = uid;
            this.vin = vin; this.name = name;
            this.vehicleAccountId = vehicleAccountId;
            this.vehicleToken = vehicleToken; this.vehicleUid = vehicleUid;
            this.epoch = epoch; this.vehicleEpoch = vehicleEpoch;
        }
        Session(String token, String uid, String vin, String name, long epoch, long vehicleEpoch) {
            this("single", token, uid, vin, name, "single", token, uid, epoch, vehicleEpoch);
        }
        boolean accountReady() { return signinReady() && !uid.isEmpty(); }
        boolean signinReady() { return !token.isEmpty(); }
        boolean vehicleReady() { return !vehicleToken.isEmpty() && !vin.isEmpty() && !vehicleAccountId.isEmpty(); }
    }

    private static final class VehicleRoute {
        final String vin, name, accountId, token, uid;
        VehicleRoute(String vin, String name, String accountId, String token, String uid) {
            this.vin = vin; this.name = name; this.accountId = accountId;
            this.token = token; this.uid = uid;
        }
        boolean sameIdentity(VehicleRoute o) {
            return o != null && vin.equals(o.vin) && accountId.equals(o.accountId)
                && token.equals(o.token) && uid.equals(o.uid);
        }
    }

    static Session snapshot(Context c) {
        synchronized (LOCK) {
            SharedPreferences p = sp(c);
            String a = p.getString(K_ACCOUNT_ID, "single");
            String t = p.getString(K_TOKEN, ""), u = p.getString(K_UID, "");
            if (!CouiAccountRetention.accountAllowed(c, a, t, u)) { t = ""; u = ""; }
            String owner = p.getString(K_VEHICLE_ACCOUNT_ID, a), ownerToken = p.getString(K_VEHICLE_TOKEN, t), ownerUid = p.getString(K_VEHICLE_UID, u);
            String v = p.getString(K_VIN, ""), n = p.getString(K_NAME, "");
            if (!CouiAccountRetention.vehicleAllowed(c, owner, ownerToken, ownerUid, v)) {
                ownerToken = ""; ownerUid = ""; v = ""; n = "";
            }
            Session current = new Session(a, t, u, v, n,
                owner, ownerToken, ownerUid, p.getLong(K_EPOCH, 1L), p.getLong(K_VEHICLE_EPOCH, 1L));
            // 普通强快照可发布；apply 的回调可能重入 snapshot，但不能提前解除身份切换的回执闸门。
            if (!receiptChanging) receiptSession = current;
            return current;
        }
    }

    /** 桥受理仅冻结已发布的不可变身份，不等待 prefs/业务锁；执行与回执仍须强校验。 */
    static Session receiptSnapshot() {
        if (receiptChanging) return null;
        Session current = receiptSession;
        return receiptChanging || current != receiptSession ? null : current;
    }

    /**
     * 仅供已完成回执判旧：1=仍匹配，-1=旧身份，0=尚无快照/身份正在提交。
     * 不读 prefs、不拿任何锁；双读 changing 与快照对象，读取中变代只能返回未知，不能交旧数据。
     * 连 token/UID 与两层 epoch 一起比，A -> B -> A 或同 token 换 stableId 也不能复活旧回执。
     * 不能替代执行/清空时的 sameAccount/sameVehicle 强校验。
     */
    static int receiptState(Session captured) {
        if (receiptChanging) return 0;
        Session current = receiptSession;
        if (current == null) return 0;
        boolean same = captured != null && captured.vehicleReady() && current.vehicleReady()
            && captured.epoch == current.epoch && captured.accountId.equals(current.accountId)
            && captured.token.equals(current.token) && captured.uid.equals(current.uid)
            && captured.vehicleEpoch == current.vehicleEpoch && captured.vin.equals(current.vin)
            && captured.vehicleAccountId.equals(current.vehicleAccountId)
            && captured.vehicleToken.equals(current.vehicleToken) && captured.vehicleUid.equals(current.vehicleUid);
        if (receiptChanging || current != receiptSession) return 0;
        return same ? 1 : -1;
    }

    /** 后台只读 privateprefs 的合法路由；没有记录绝不拿当前账号的 token 猜别人的车。 */
    static Session vehicleSession(Context c, String vin) {
        synchronized (LOCK) {
            Session current = snapshot(c);
            String target = safe(vin).isEmpty() ? current.vin : vin;
            if (target.isEmpty()) return null;
            SharedPreferences p = sp(c);
            if (!p.contains(K_VEHICLES)) {
                // 首次 V2 同步前兼容旧单账号；兼容范围只能是原先明确选中的那台车。
                return target.equals(current.vin) && current.vehicleReady() ? current : null;
            }
            VehicleRoute route = routes(p).get(target);
            if (route == null || !CouiAccountRetention.vehicleAllowed(c, route.accountId, route.token, route.uid, route.vin)) return null;
            return new Session(current.accountId, current.token, current.uid, route.vin,
                target.equals(current.vin) && !current.name.isEmpty() ? current.name : route.name,
                route.accountId, route.token, route.uid, current.epoch, current.vehicleEpoch);
        }
    }

    static List<Session> vehicleSessions(Context c) {
        synchronized (LOCK) {
            Session current = snapshot(c);
            List<Session> sessions = new ArrayList<>();
            SharedPreferences p = sp(c);
            if (!p.contains(K_VEHICLES)) {
                if (current.vehicleReady()) sessions.add(current);
                return sessions;
            }
            for (VehicleRoute route : routes(p).values()) {
                Session session = vehicleSession(c, route.vin);
                if (session != null && session.vehicleReady()) sessions.add(session);
            }
            return sessions;
        }
    }

    static String vehicleTokenFor(Context c, String vin) {
        Session s = vehicleSession(c, vin);
        return s != null && s.vehicleReady() ? s.vehicleToken : "";
    }

    static boolean signinReady(Context c) { return snapshot(c).signinReady(); }

    static boolean sameAccount(Context c, Session s) {
        synchronized (LOCK) {
            Session now = snapshot(c);
            return s != null && s.epoch == now.epoch && s.accountId.equals(now.accountId)
                && s.token.equals(now.token) && s.uid.equals(now.uid);
        }
    }

    static boolean sameVehicle(Context c, Session s) {
        synchronized (LOCK) {
            if (s == null || s.vehicleEpoch != snapshot(c).vehicleEpoch) return false;
            if (!sameAccount(c, s)) return false;
            Session active = snapshot(c);
            if (s.vin.isEmpty() && active.vin.isEmpty()) return true;
            if (s.vin.equals(active.vin) && s.vehicleToken.isEmpty() && active.vehicleToken.isEmpty()) return true;
            // route Session 的 vin 可以不是当前车；当前车切换仍通过捕获的 frame epoch 作废旧请求。
            Session now = vehicleSession(c, s.vin);
            return now != null && s.vin.equals(now.vin) && s.vehicleAccountId.equals(now.vehicleAccountId)
                && s.vehicleToken.equals(now.vehicleToken) && s.vehicleUid.equals(now.vehicleUid);
        }
    }

    static boolean withVehicle(Context c, Session s, Runnable write) {
        synchronized (LOCK) {
            if (!sameVehicle(c, s) || !s.vehicleReady()) return false;
            write.run();
            return true;
        }
    }

    private static Map<String, VehicleRoute> routes(SharedPreferences p) {
        try { return routes(new JSONArray(p.getString(K_VEHICLES, "[]"))); }
        catch (Exception corrupt) { return new LinkedHashMap<>(); }
    }

    private static Map<String, VehicleRoute> routes(JSONArray rows) {
        Map<String, VehicleRoute> out = new LinkedHashMap<>();
        java.util.Set<String> ambiguous = new java.util.HashSet<>();
        if (rows == null) return out;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject j = rows.optJSONObject(i);
            if (j == null) continue;
            String v = jsonString(j, "vin", ""), a = jsonString(j, "accountId", "");
            String t = jsonString(j, "token", "");
            if (v.isEmpty() || a.isEmpty() || t.isEmpty() || !v.equals(v.trim()) || ambiguous.contains(v)) continue;
            VehicleRoute route = new VehicleRoute(v, jsonString(j, "name", ""), a, t, jsonUid(j, "uid"));
            VehicleRoute previous = out.get(v);
            if (previous != null && !previous.sameIdentity(route)) {
                // 同 VIN 出现不同车主/凭据表示页面列表不自洽；不选「最后一个」悄悄控制错车。
                out.remove(v); ambiguous.add(v);
            } else out.put(v, route);
        }
        return out;
    }

    private static JSONArray routesJson(Map<String, VehicleRoute> routes) {
        JSONArray rows = new JSONArray();
        for (VehicleRoute r : routes.values()) {
            JSONObject j = new JSONObject();
            try { j.put("vin", r.vin).put("name", r.name).put("accountId", r.accountId)
                .put("token", r.token).put("uid", r.uid); }
            catch (Exception impossible) { throw new IllegalArgumentException(impossible); }
            rows.put(j);
        }
        return rows;
    }

    private static boolean sameRoutes(Map<String, VehicleRoute> a, Map<String, VehicleRoute> b) {
        if (a.size() != b.size()) return false;
        for (VehicleRoute route : a.values()) if (!route.sameIdentity(b.get(route.vin))) return false;
        return true;
    }

    private static String jsonString(JSONObject j, String key, String fallback) {
        Object value = j.opt(key);
        return value instanceof String ? (String) value : fallback;
    }

    private static String jsonUid(JSONObject j, String key) {
        Object value = j.opt(key);
        return value instanceof String || value instanceof Number ? String.valueOf(value) : "";
    }

    private static final String K_ACCOUNT_ID = "account_id";
    private static final String K_SESSION_V2 = "session_v2";
    private static final String K_VEHICLES = "vehicle_routes";
    private static final String K_VEHICLE_ACCOUNT_ID = "vehicle_account_id";
    private static final String K_VEHICLE_TOKEN = "vehicle_token";
    private static final String K_VEHICLE_UID = "vehicle_uid";
    private static final String K_TOKEN = "token";
    private static final String K_UID = "uid";
    private static final String K_VIN = "vin";
    private static final String K_NAME = "name";
    private static final String K_LAST_PAGE = "last_page_sync";
    private static final String K_LAST_POLL = "last_poll";
    private static final String K_AUTH_FAILED = "auth_failed";
    private static final String K_AUTH_AT = "auth_failed_at";

    private static final String K_SOC = "soc";
    private static final String K_CHARGE = "charge";       // 0 未充 / 1 充电中 / 2 已充满
    private static final String K_CHARGE_KNOWN = "charge_known"; // 接口是否真的报过充电状态
    private static final String K_POWER = "power";
    private static final String K_VOLTAGE = "voltage";
    private static final String K_VOLTAGE_TEXT = "voltage_text";
    private static final String K_CURRENT = "current";
    private static final String K_LOCK = "lock";
    private static final String K_SEAT = "seat";
    private static final String K_ONLINE = "online";
    private static final String K_ETA = "eta";
    private static final String K_FULL_MIN = "full_min";
    private static final String K_CHARGED = "charged";
    private static final String K_CHARGED_MIN = "charged_min";
    private static final String K_NOREAD = "no_read";
    private static final String K_MSG_TITLE = "msg_title";
    private static final String K_MSG_ID = "msg_id";
    private static final String K_MSG_TIME = "msg_time";
    private static final String K_UPDATED = "updated_at";
    private static final String K_BATTERY_AT = "battery_at";
    private static final String K_MSG_AT = "msg_at";
    private static final String K_VEHICLE_REQUEST_AT = "vehicle_request_at";
    private static final String K_BATTERY_REQUEST_AT = "battery_request_at";
    private static final String K_MSG_REQUEST_AT = "msg_request_at";
    // SharedPreferences 没有 double；新键保存 IEEE bits，旧键仍按 Number 读取避免 int/float 类型崩溃。
    private static final String K_VOLTAGE_BITS = "voltage_bits";
    private static final String K_CURRENT_BITS = "current_bits";

    /** 4x4 微件扩展（2026-10-20，Poller 的 10/20 分钟慢数据）：与上面的 K_SOC 等同一批，见 Status。 */
    private static final String K_TIRE_FRONT = "tire_front";
    private static final String K_TIRE_REAR = "tire_rear";
    private static final String K_TIRE_TEMP_F = "tire_temp_f";
    private static final String K_TIRE_TEMP_R = "tire_temp_r";
    private static final String K_TODAY_MILE = "today_mile";
    /** 累计总里程（米）。没有胎压传感器的车型用它顶替 4×4 的胎压格。 */
    private static final String K_TOTAL_MILE = "total_mile";
    /** 仪表续航（米）。hmiRidableMile 官方未校准，小组件里仅作可选展示项。 */
    private static final String K_RANGE_MILE = "range_mile";
    /** 电池接口直接上报的温度与 SOH；bits 键允许保留小数，缺值为 NaN。 */
    private static final String K_BATTERY_TEMP_BITS = "battery_temp_bits";
    private static final String K_BATTERY_TEMP = "battery_temp";
    private static final String K_SOH_BITS = "battery_soh_bits";
    private static final String K_SOH = "battery_soh";
    /** BMS 上报累计充电次数，0 是有效读数。 */
    private static final String K_CHARGE_COUNT = "battery_charge_count";
    /** 最近充电后衍生统计，来源于当前车辆的本机记录与新鲜页面快照。 */
    private static final String K_CHARGE_DAYS = "widget_charge_days";
    private static final String K_CHARGE_KM_BITS = "widget_charge_km_bits";
    private static final String K_CHARGE_USED_BITS = "widget_charge_used_bits";
    private static final String K_PER_10_BITS = "widget_per_10_bits";
    private static final String K_REMAINING_BITS = "widget_remaining_bits";
    private static final String K_PER_AH_BITS = "widget_per_ah_bits";
    private static final String K_LAST_RIDE_MILE = "last_ride_mile";
    private static final String K_MONTH_MILE = "month_mile";
    private static final String K_MONTH_DAYS = "month_days";
    private static final String K_MONTH_MIN = "month_min";
    private static final String K_MAX_SPEED_BITS = "max_speed_bits";
    private static final String K_AVG_SPEED_BITS = "avg_speed_bits";
    private static final String K_FANS = "account_fans";
    private static final String K_FOLLOWS = "account_follows";
    private static final String K_CARBON_BITS = "account_carbon_bits";
    private static final String K_POSTS = "account_posts";
    private static final String K_LAST_RIDE_MIN = "last_ride_min";
    private static final String K_INTEGRAL = "integral";

    private static final String K_SEEN_NOREAD = "seen_no_read";
    private static final String K_NOTIFIED_MSG = "notified_msg";
    private static final String K_FULL_NOTIFIED = "full_notified";
    private static final String K_STOP_NOTIFIED = "stop_notified";

    private static final String K_BG = "background";
    // 显示偏好独立于车况摘要：完整 VIN 作 JSON 键，不能因 hash 碰撞或清空车况而丢失。
    private static final String K_SEAT_HIDE_MODES_VINS = "seatHideModesVins";
    private static final String K_HIDE_SEAT_STATUS_VINS = "hideSeatStatusVins"; // 旧布尔表只作升级兼容。
    // ---- 小组件自定义（2026-10-20）----
    /** 小组件显示哪辆车的 VIN；空 = 跟随当前选中的车。 */
    private static final String K_W_VIN = "widget_vin";
    /** 小组件深浅主题：-1 跟随 provider、0 浅色、1 深色。 */
    private static final String K_W_DARK = "widget_dark";
    /** 是否显示车辆名。 */
    private static final String K_W_NAME = "widget_show_name";
    /** 是否显示「更新于」。 */
    private static final String K_W_TIME = "widget_show_time";
    /** 时间显示方式：0 相对（3 分钟前）、1 绝对（18:42）、2 不显示。 */
    private static final String K_W_TIME_MODE = "widget_time_mode";
    /** 点击小组件：0 打开面板、1 只刷新。 */
    private static final String K_W_TAP = "widget_tap";
    private static final String K_W_STUDIO = "widget_studio_";
    private static final String K_MSG_ON = "messages_on";
    private static final String K_CHARGE_ON = "charging_on";

    private static final String K_AUTO_ON = "auto_on";
    private static final String K_AUTO_TIME = "auto_time";
    private static final String K_AUTO_RANDOM_ENABLED = "auto_random_enabled";
    private static final String K_AUTO_RANDOM_RANGE_MINUTES = "auto_random_range_minutes";
    private static final String K_AUTO_RANDOM_SEED = "auto_random_seed";
    static final int AUTO_RANDOM_RANGE_SHORT = 15;
    static final int AUTO_RANDOM_RANGE_LONG = 30;
    private static final String K_AUTO_CONTENT = "auto_content";
    private static final String K_AUTO_DELETE = "auto_delete";
    private static final String K_AUTO_GAP = "auto_gap";
    /** 账号级自动范围：只签到 / 签到+积分任务。缺键时按历史行为视为两者都做。 */
    private static final String K_AUTO_SIGN = "auto_sign";
    private static final String K_AUTO_TASKS = "auto_tasks";
    private static final String K_AUTO_LAST_AT = "auto_last_at";
    private static final String K_AUTO_LAST_RESULT = "auto_last_result";
    private static final String K_AUTO_TRY = "auto_try";
    /**
     * 今天这轮自动任务**跑到收尾**的设备本地日期（yyyy-MM-dd，2026-10-31 新增）。
     *
     * 为什么需要：force-stop 会把 persisted Job 一起清掉、进程也可能中途被杀、设备可能整天关机，
     * 定时点一过当天就没有任何调度事件能再拉起任务。补跑判定靠它区分
     * 「今天跑到收尾了」和「今天设定时间已过但没跑到收尾」——后者才需要补跑。
     *
     * 为什么不用 autoLastAt：它只在跑完才有值，而且按时刻比较会误伤失败重试链
     * （20 分钟退避是正常链路）。只比日期不比时刻，跨天自动失效，无需清理。
     * 用设备本地时区：调度时刻 autoTime 就是按设备本地时间算的，两边必须同一面钟。
     */
    private static final String K_AUTO_RUN_DAY = "auto_run_day";
    /** 已提交的「每日任务」通知 id 清单（见 taskIds）：撤旧结果卡用。 */
    private static final String K_TASK_IDS = "auto_task_ids";
    /**
     * 「今天已经跑过发帖流水线了吗」（2026-10-22 新增）。
     *
     * 为什么需要：原来每次运行都会真发一条新动态。定时任务失败重试是 20 分钟一次、最多 3 次，
     * 所以一次网络抖动就能让当天**发 3 条**（每条都真删，但发布→删除之间若删除失败就留下了）。
     * 参考同类的 ZEEHO 助手实现：它用 lastPostDate 做每日闸门，当天发过就跳过整条流水线。
     *
     * 存 **yyyy-MM-dd**：只比日期不比时刻，跨天自动失效，不需要额外清理。
     * 闸门只管发帖及其后续的点赞/分享（同一条流水线，拆开做没有意义、只会多留一条动态）；
     * **签到不受影响**——签到每天本来就要跑。
     */
    private static final String K_AUTO_POST_DATE = "auto_post_date";

    // ---- 连签盲盒（2026-10-22）----
    /**
     * 抽到的盲盒奖品：名称 / 积分 / 类型 / 抽到日期 / 是否已庆祝。
     *
     * 为什么要落盘而不是只发个通知：后台自动任务抽奖时页面根本没开（进程随时会被杀），
     * 用户第二天打开 App 才该看到「恭喜中奖」。所以存下来，由页面启动时取走并弹窗。
     * celebrated 置位后不再弹；奖品本身仍在服务端「我的活动 → 中奖奖品」里。
     */
    private static final String K_PRIZE_NAME = "prize_name";
    private static final String K_PRIZE_INTEGRAL = "prize_integral";
    private static final String K_PRIZE_TYPE = "prize_type";
    private static final String K_PRIZE_DAY = "prize_day";
    private static final String K_PRIZE_CELEBRATED = "prize_celebrated";

    /** 可选车况提醒（默认全关，用户在任务面板里逐项打开）。 */
    private static final String K_ALERT_LOW = "alert_low";
    private static final String K_ALERT_OFFLINE = "alert_offline";
    private static final String K_ALERT_TIRE = "alert_tire";

    // ---- 通知分组开关（2026-10-21 用户要求：每类通知都能单独控制）----
    // 键名统一前缀 notify_，与上面三个历史键分开：那三个是"提醒"，语义上属于分组之一，
    // 读取时会把它们并进来（见 notifyGroup 的映射），老用户已设的值不会被重置。
    /**
     * 通知分组定义：id 是前端与桥协议里用的稳定名字，不能随手改（会丢用户设置）。
     * kind 只用于文档/前端分组，不影响存储。
     */
    static final String N_SERVICE = "service";       // 后台常驻（前台服务）通知
    static final String N_CHARGE_START = "charge_start";   // 开始充电
    static final String N_CHARGE_PROGRESS = "charge_progress"; // 充电中进度条
    static final String N_CHARGE_FULL = "charge_full";     // 已充满
    static final String N_CHARGE_STOP = "charge_stop";     // 充电中途停止
    static final String N_TASK = "task";             // 每日任务结果
    static final String N_MESSAGE = "message";       // 官方消息 / 未读提醒
    static final String N_AUTH = "auth";             // 登录态失效
    static final String N_CAPTURE = "capture";       // 登录态抓取（等待/成功/失败）
    static final String N_ACTION = "action";         // 快捷方式动作结果
    static final String N_LOW = "low";               // 低电量
    static final String N_OFFLINE = "offline";       // 车辆离线
    static final String N_TIRE = "tire";             // 胎压异常
    private static final String K_LOW_NOTIFIED = "low_notified";
    private static final String K_TIRE_NOTIFIED = "tire_notified";

    private static final String K_SECRET = "shortcut_secret";

    /** 方案 3：VPN 自动抓取（只存最近一次结果，页面取走后清掉）。 */
    private static final String K_CAPTURE_STATE = "capture_state";
    private static final String K_CAPTURE_TOKEN = "capture_token";
    private static final String K_CAPTURE_UID = "capture_uid";
    private static final String K_CAPTURE_ERROR = "capture_error";
    private static final String K_CAPTURE_AT = "capture_at";

    /** 车辆摘要。离散字段 -1 / 文本空串表示未知；连续电参未知用 NaN，负电流是合法样本。 */
    static final class Status {
        String vin = "";
        String vehicleName = "";
        int soc = -1;
        int charge = 0;
        boolean chargeKnown = false;
        int power = -1;
        double voltage = Double.NaN;
        double current = Double.NaN;
        int lock = -1;
        int seat = -1;
        int online = -1;
        int noRead = -1;
        int fullMin = -1;
        long fullMinAt; // accepted source timestamp; rendering must never restart the countdown
        int chargedMin = -1;
        String eta = "";
        String charged = "";
        String voltageText = "";
        String msgTitle = "";
        String msgId = "";
        String msgTime = "";
        // 三个数据域分别记成功采样与请求起点；失败/空补丁不能伪造其它域 freshness。
        long updatedAt = 0;
        long batteryAt = 0, msgAt = 0;
        long vehicleRequestAt = 0, batteryRequestAt = 0, msgRequestAt = 0;
        // 4x4 微件扩展（2026-10-20）：胎压/今日里程/上次骑行/积分。-1/空串 = 没拿到，界面整块收起。
        float tireFront = -1;
        float tireRear = -1;
        int tireTempFront = -1;
        int tireTempRear = -1;
        int todayMile = -1;          // 今日里程，米（接口给 km，带一位小数）
        int totalMile = -1;          // 累计总里程，米（homeRideInfo.totalRideMile）
        int rangeMile = -1;          // 仪表续航，米（battery_info.hmiRidableMile，官方未校准，仅展示）
        String homeRangeInputs = "", batteryRangeInputs = "";
        double batteryTemp = Double.NaN; // 电池温度 °C；接口 0 表示未上报
        double soh = Double.NaN;       // BMS SOH %；0/空表示未标定
        int chargeCount = -1;          // BMS 累计充电次数，0 是有效值
        int chargeDays = -1;           // 最近充电后完整天数
        double chargeKm = Double.NaN;   // 最近充电后的行驶里程 km
        double chargeUsed = Double.NaN; // 最近充电后消耗的电量百分点
        double per10 = Double.NaN;      // 最近充电后每 10% 实测行驶 km
        double remaining = Double.NaN;  // 放电历史估算的剩余续航 km
        double perAh = Double.NaN;      // 按用户手填整包 Ah 计算的 km/Ah
        int lastRideMile = -1;       // 上一次骑行里程，米
        int lastRideMin = -1;        // 上一次骑行时长，分钟
        int monthMile = -1;          // 本月骑行里程，米
        int monthDays = -1;          // 本月骑行天数
        int monthMin = -1;           // 本月骑行时长，分钟
        double maxSpeed = Double.NaN; // 最高速度，km/h
        double avgSpeed = Double.NaN; // 均速，km/h
        int integral = -1;           // 积分总数
        int fans = -1;               // 粉丝数
        int follows = -1;            // 关注数
        double carbon = Double.NaN;  // 碳贡献，kg
        int posts = -1;              // 发帖数

        Status copy() {
            Status s = new Status();
            s.vin = vin; s.vehicleName = vehicleName;
            s.soc = soc; s.charge = charge; s.power = power; s.voltage = voltage; s.current = current;
            s.chargeKnown = chargeKnown;
            s.lock = lock; s.seat = seat; s.online = online; s.noRead = noRead;
            s.fullMin = fullMin; s.fullMinAt = fullMinAt; s.chargedMin = chargedMin;
            s.eta = eta; s.charged = charged; s.voltageText = voltageText;
            s.msgTitle = msgTitle; s.msgId = msgId;
            s.msgTime = msgTime; s.updatedAt = updatedAt;
            s.batteryAt = batteryAt; s.msgAt = msgAt;
            s.vehicleRequestAt = vehicleRequestAt; s.batteryRequestAt = batteryRequestAt; s.msgRequestAt = msgRequestAt;
            s.tireFront = tireFront; s.tireRear = tireRear;
            s.tireTempFront = tireTempFront; s.tireTempRear = tireTempRear;
            s.todayMile = todayMile; s.totalMile = totalMile; s.rangeMile = rangeMile;
            s.homeRangeInputs = homeRangeInputs; s.batteryRangeInputs = batteryRangeInputs;
            s.batteryTemp = batteryTemp; s.soh = soh; s.chargeCount = chargeCount;
            s.chargeDays = chargeDays; s.chargeKm = chargeKm; s.chargeUsed = chargeUsed;
            s.per10 = per10; s.remaining = remaining; s.perAh = perAh;
            s.lastRideMile = lastRideMile; s.lastRideMin = lastRideMin;
            s.monthMile = monthMile; s.monthDays = monthDays; s.monthMin = monthMin;
            s.maxSpeed = maxSpeed; s.avgSpeed = avgSpeed;
            s.integral = integral; s.fans = fans; s.follows = follows;
            s.carbon = carbon; s.posts = posts;
            return s;
        }

        /** freshness/request 时间不算数据变化；NaN 未知值应与另一份未知值相等。 */
        boolean sameData(Status o) {
            return o != null
                && soc == o.soc && charge == o.charge && chargeKnown == o.chargeKnown
                && power == o.power && Double.compare(voltage, o.voltage) == 0
                && Double.compare(current, o.current) == 0 && lock == o.lock && seat == o.seat && online == o.online
                && noRead == o.noRead && fullMin == o.fullMin && fullMinAt == o.fullMinAt && chargedMin == o.chargedMin
                && eq(eta, o.eta) && eq(charged, o.charged) && eq(voltageText, o.voltageText)
                && eq(msgTitle, o.msgTitle) && eq(msgId, o.msgId) && eq(msgTime, o.msgTime)
                && Float.compare(tireFront, o.tireFront) == 0 && Float.compare(tireRear, o.tireRear) == 0
                && tireTempFront == o.tireTempFront && tireTempRear == o.tireTempRear
                && todayMile == o.todayMile && totalMile == o.totalMile && rangeMile == o.rangeMile
                && Double.compare(batteryTemp, o.batteryTemp) == 0 && Double.compare(soh, o.soh) == 0
                && chargeCount == o.chargeCount && chargeDays == o.chargeDays
                && Double.compare(chargeKm, o.chargeKm) == 0 && Double.compare(chargeUsed, o.chargeUsed) == 0
                && Double.compare(per10, o.per10) == 0 && Double.compare(remaining, o.remaining) == 0
                && Double.compare(perAh, o.perAh) == 0
                && lastRideMile == o.lastRideMile && lastRideMin == o.lastRideMin
                && monthMile == o.monthMile && monthDays == o.monthDays && monthMin == o.monthMin
                && Double.compare(maxSpeed, o.maxSpeed) == 0 && Double.compare(avgSpeed, o.avgSpeed) == 0
                && integral == o.integral && fans == o.fans && follows == o.follows
                && Double.compare(carbon, o.carbon) == 0 && posts == o.posts;
        }

        private static boolean eq(String a, String b) {
            return a == null ? b == null : a.equals(b);
        }

        void apply(JSONObject j) {
            if (j == null) return;
            long at = j.has("vehicleAt") ? j.optLong("vehicleAt", 0L) : j.optLong("at", 0L);
            if (at > 0) updatedAt = Math.max(updatedAt, at);
            if (j.has("batteryAt")) batteryAt = Math.max(batteryAt, j.optLong("batteryAt", 0L));
            if (j.has("msgAt")) msgAt = Math.max(msgAt, j.optLong("msgAt", 0L));
            if (j.has("vehicleRequestAt")) vehicleRequestAt = Math.max(vehicleRequestAt, j.optLong("vehicleRequestAt", 0L));
            if (j.has("batteryRequestAt")) batteryRequestAt = Math.max(batteryRequestAt, j.optLong("batteryRequestAt", 0L));
            if (j.has("msgRequestAt")) msgRequestAt = Math.max(msgRequestAt, j.optLong("msgRequestAt", 0L));
            if (j.has("soc")) soc = j.isNull("soc") ? -1 : j.optInt("soc", -1);
            if (j.has("charging")) {
                int state = j.isNull("charging") ? -1 : j.optInt("charging", -1);
                chargeKnown = state >= 0 && state <= 2;
                charge = chargeKnown ? state : 0;
            }
            if (j.has("power")) power = j.isNull("power") ? -1 : j.optInt("power", -1);
            if (j.has("voltage")) voltage = finite(j.optDouble("voltage", Double.NaN));
            if (j.has("voltageText")) voltageText = j.isNull("voltageText") ? "" : j.optString("voltageText", "");
            if (j.has("current")) current = finite(j.optDouble("current", Double.NaN));
            if (j.has("lock") && !j.isNull("lock")) lock = j.optInt("lock", lock);
            if (j.has("seat") && !j.isNull("seat")) seat = j.optInt("seat", seat);
            if (j.has("online") && !j.isNull("online")) online = j.optInt("online", online);
            if (j.has("noRead") && !j.isNull("noRead")) noRead = j.optInt("noRead", noRead);
            if (j.has("fullMin")) {
                fullMin = j.isNull("fullMin") ? -1 : j.optInt("fullMin", -1);
                fullMinAt = fullMin > 0 ? j.optLong("fullMinAt", at) : 0;
            }
            if (j.has("chargedMin")) chargedMin = j.isNull("chargedMin") ? -1 : j.optInt("chargedMin", -1);
            if (j.has("eta")) eta = j.isNull("eta") ? "" : j.optString("eta", "");
            if (j.has("charged")) charged = j.isNull("charged") ? "" : j.optString("charged", "");
            if (j.has("msgTitle")) msgTitle = j.optString("msgTitle", msgTitle);
            if (j.has("msgId")) msgId = j.optString("msgId", msgId);
            if (j.has("msgTime")) msgTime = j.optString("msgTime", msgTime);
            if (j.has("tireFront")) tireFront = (float) j.optDouble("tireFront", tireFront);
            if (j.has("tireRear")) tireRear = (float) j.optDouble("tireRear", tireRear);
            if (j.has("tireTempFront")) tireTempFront = j.optInt("tireTempFront", tireTempFront);
            if (j.has("tireTempRear")) tireTempRear = j.optInt("tireTempRear", tireTempRear);
            if (j.has("todayMile")) todayMile = j.optInt("todayMile", todayMile);
            if (j.has("totalMile")) totalMile = j.optInt("totalMile", totalMile);
            if (j.has("rangeMile")) rangeMile = j.isNull("rangeMile") ? -1 : j.optInt("rangeMile", rangeMile);
            if (j.has("homeRangeInputs")) homeRangeInputs = j.optString("homeRangeInputs", "");
            if (j.has("batteryRangeInputs")) batteryRangeInputs = j.optString("batteryRangeInputs", "");
            if (j.has("batteryTemp")) batteryTemp = j.isNull("batteryTemp") ? Double.NaN : finite(j.optDouble("batteryTemp", Double.NaN));
            if (j.has("soh")) soh = j.isNull("soh") ? Double.NaN : finite(j.optDouble("soh", Double.NaN));
            if (j.has("chargeCount")) chargeCount = j.isNull("chargeCount") ? -1 : j.optInt("chargeCount", chargeCount);
            if (j.has("chargeDays")) chargeDays = j.isNull("chargeDays") ? -1 : j.optInt("chargeDays", chargeDays);
            if (j.has("chargeKm")) chargeKm = j.isNull("chargeKm") ? Double.NaN : finite(j.optDouble("chargeKm", Double.NaN));
            if (j.has("chargeUsed")) chargeUsed = j.isNull("chargeUsed") ? Double.NaN : finite(j.optDouble("chargeUsed", Double.NaN));
            if (j.has("per10")) per10 = j.isNull("per10") ? Double.NaN : finite(j.optDouble("per10", Double.NaN));
            if (j.has("remaining")) remaining = j.isNull("remaining") ? Double.NaN : finite(j.optDouble("remaining", Double.NaN));
            if (j.has("perAh")) perAh = j.isNull("perAh") ? Double.NaN : finite(j.optDouble("perAh", Double.NaN));
            if (j.has("lastRideMile")) lastRideMile = j.optInt("lastRideMile", lastRideMile);
            if (j.has("lastRideMin")) lastRideMin = j.optInt("lastRideMin", lastRideMin);
            if (j.has("monthMile")) monthMile = j.isNull("monthMile") ? -1 : j.optInt("monthMile", monthMile);
            if (j.has("monthDays")) monthDays = j.isNull("monthDays") ? -1 : j.optInt("monthDays", monthDays);
            if (j.has("monthMin")) monthMin = j.isNull("monthMin") ? -1 : j.optInt("monthMin", monthMin);
            if (j.has("maxSpeed")) maxSpeed = j.isNull("maxSpeed") ? Double.NaN : finite(j.optDouble("maxSpeed", Double.NaN));
            if (j.has("avgSpeed")) avgSpeed = j.isNull("avgSpeed") ? Double.NaN : finite(j.optDouble("avgSpeed", Double.NaN));
            if (j.has("integral")) integral = j.optInt("integral", integral);
            if (j.has("fans")) fans = j.isNull("fans") ? -1 : j.optInt("fans", fans);
            if (j.has("follows")) follows = j.isNull("follows") ? -1 : j.optInt("follows", follows);
            if (j.has("carbon")) carbon = j.isNull("carbon") ? Double.NaN : finite(j.optDouble("carbon", Double.NaN));
            if (j.has("posts")) posts = j.isNull("posts") ? -1 : j.optInt("posts", posts);
        }
    }

    private NativeStore() {
    }

    private static double finite(double value) {
        return Double.isFinite(value) ? value : Double.NaN;
    }

    private static double readNumber(SharedPreferences p, String bitsKey, String oldKey) {
        Map<String, ?> values = p.getAll();
        Object bits = values.get(bitsKey);
        if (bits instanceof Long) return finite(Double.longBitsToDouble((Long) bits));
        Object old = values.get(oldKey);
        if (!(old instanceof Number)) return Double.NaN;
        double value = ((Number) old).doubleValue();
        return value == -1 ? Double.NaN : finite(value);
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    /** 日志身份在动作被接受时捕获；写日志失败不能参与凭据/登录闸门的判断。 */
    static AppLog.Scope journalScope(Context c, Session session, String source) {
        try {
            AppLog.Scope scope = AppLog.scope(c, session, source);
            if (session != null) {
                AccountPool.Entry account = AccountPool.find(c, session.accountId);
                if (account != null && !safe(account.label).isEmpty()) {
                    scope = AppLog.account(c, session.accountId, account.label, source);
                }
            }
            return scope;
        } catch (Throwable ignored) { return null; }
    }

    static AppLog.Scope accountScope(Context c, String id, String label, String source) {
        try {
            String frozenLabel = safe(label);
            if (frozenLabel.isEmpty()) {
                AccountPool.Entry account = AccountPool.find(c, safe(id));
                if (account != null) frozenLabel = account.label;
            }
            return AppLog.account(c, safe(id), frozenLabel, source);
        } catch (Throwable ignored) { return null; }
    }

    static AppLog.Scope ownerScope(Context c, Session session, String source) {
        return session == null ? journalScope(c, null, source)
            : accountScope(c, session.vehicleAccountId, "", source);
    }

    static AppLog.Scope vehicleScope(Context c, String vin, String source) {
        try { return ownerScope(c, vehicleSession(c, vin), source); }
        catch (Throwable ignored) { return null; }
    }

    static AppLog.Scope withRun(AppLog.Scope scope, String run) {
        try { return scope == null ? null : scope.withRun(run); }
        catch (Throwable ignored) { return null; }
    }

    static void journal(AppLog.Scope scope, String category, String title, String phase,
                        String level, String detail) {
        try { if (scope != null) AppLog.event(scope, category, title, phase, level, detail); }
        catch (Throwable ignored) { /* 诊断不能改变业务成功、失败或异常的走向。 */ }
    }

    private static void accepted(AppLog.Scope scope, String title, String detail) {
        journal(scope, "settings", title, "accepted", "ok", "已接受设置；" + detail);
    }

    /** 只给诊断一个不可逆别名；业务存储仍用原 VIN，不能把原始 VIN 拼进事件详情。 */
    static String journalVehicle(String vin) {
        if (safe(vin).isEmpty()) return "未选择车辆";
        try {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                .digest(vin.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder alias = new StringBuilder("vehicle-");
            for (int i = 0; i < 6; i++) alias.append(String.format(java.util.Locale.ROOT, "%02x", bytes[i] & 255));
            return alias.toString();
        } catch (Throwable ignored) { return "已选择车辆"; }
    }

    // 物理样本仍按真实来源账号 + UID + VIN 存储；展示在读取时解析当前合法源。
    // 不把共享车辆的源快照复制到查看者 scope，历史和账号消息继续各自独立。
    private static SharedPreferences vinSp(Context c, String vin) {
        Session route = vehicleSession(c, vin);
        String key = route == null ? "unavailable" : CouiAccountRetention.INSTANCE.scopeKey(route.vehicleAccountId, route.vehicleUid, vin);
        return scopeSp(c, key);
    }

    static SharedPreferences scopeSp(Context c, String key) {
        if (!key.matches("scope:[0-9a-f]{64}")) key = "unavailable";
        return c.getApplicationContext().getSharedPreferences("monitor_" + key.replace(':', '_'), Context.MODE_PRIVATE);
    }

    static Status statusFor(Context c, MonitorIdentity.VehicleTicket ticket) {
        final Status[] accepted = {new Status()};
        MonitorIdentity.commitVehicle(c, ticket, () -> {
            SharedPreferences prefs = scopeSp(c, ticket.vehicleKey);
            if (monitorStatusMatches(prefs, MonitorIdentity.session(ticket))
                && ticket.sampleSelection.equals(prefs.getString("monitor_selection", ""))
                && ticket.sampleMembership.equals(prefs.getString("monitor_membership", ""))) accepted[0] = readStatus(prefs);
        });
        return accepted[0];
    }
    static Status statusFor(Context c, MonitorIdentity.AccountTicket ticket) {
        final Status[] accepted = {new Status()};
        MonitorIdentity.commitIfAuthorized(c, ticket, () -> {
            SharedPreferences prefs = scopeSp(c, ticket.accountKey);
            if (monitorStatusMatches(prefs, MonitorIdentity.session(ticket))) accepted[0] = readStatus(prefs);
        });
        return accepted[0];
    }
    static void saveStatusFor(Context c, MonitorIdentity.VehicleTicket ticket, Status status) {
        MonitorIdentity.commitVehicle(c, ticket, () -> writeMonitorIdentity(writeStatus(scopeSp(c, ticket.vehicleKey).edit(), status), MonitorIdentity.session(ticket))
            .putString("monitor_selection", ticket.sampleSelection).putString("monitor_membership", ticket.sampleMembership).apply());
    }
    static void saveStatusFor(Context c, MonitorIdentity.AccountTicket ticket, Status status) {
        MonitorIdentity.commitIfAuthorized(c, ticket, () -> writeMonitorIdentity(writeStatus(scopeSp(c, ticket.accountKey).edit(), status), MonitorIdentity.session(ticket)).apply());
    }

    private static SharedPreferences.Editor writeMonitorIdentity(SharedPreferences.Editor e, Session s) {
        return e.remove(K_STATUS_EPOCH).remove(K_STATUS_VEHICLE_EPOCH).remove(K_STATUS_ACCOUNT_ID).remove(K_STATUS_OWNER_ID)
            .putString("monitor_owner", s.vehicleAccountId).putString("monitor_uid", CouiAccountRetention.INSTANCE.uidDigest(s.vehicleUid))
            .putString("monitor_credential", credentialProof(s.vehicleAccountId, s.vehicleToken, s.vehicleUid)).putString(K_STATUS_VIN, s.vin);
    }
    private static String credentialProof(String id, String token, String uid) {
        return CouiAccountRetention.INSTANCE.verified(new CouiAccount(id, token, uid, "", ""), java.util.Collections.emptyList()).getCredentialDigest();
    }
    private static boolean monitorStatusMatches(SharedPreferences p, Session s) {
        return s != null && s.vin.equals(p.getString(K_STATUS_VIN, ""))
            && s.vehicleAccountId.equals(p.getString("monitor_owner", ""))
            && CouiAccountRetention.INSTANCE.uidDigest(s.vehicleUid).equals(p.getString("monitor_uid", ""))
            && credentialProof(s.vehicleAccountId, s.vehicleToken, s.vehicleUid).equals(p.getString("monitor_credential", ""));
    }

    /** Remove every legacy snapshot credential copy, including VINs never revisited. Canonical prefs are excluded. */
    static void cleanLegacySnapshots(Context c) {
        java.io.File dir = new java.io.File(c.getApplicationInfo().dataDir, "shared_prefs");
        java.io.File[] files = dir.listFiles((d, name) -> name.matches("vin_-?[0-9]+[.]xml"));
        if (files == null) return;
        for (java.io.File file : files) {
            String name = file.getName().substring(0, file.getName().length() - 4);
            c.getSharedPreferences(name, Context.MODE_PRIVATE).edit().remove(K_STATUS_OWNER_TOKEN)
                .remove(K_STATUS_OWNER_UID).remove(K_VEHICLE_AUTH_TOKEN).remove(K_VEHICLE_AUTH_UID).commit();
        }
    }

    /**
     * 账号维度快照里的积分总数。
     *
     * 积分只随账号变化，与车辆无关；车辆 scope 是轮询按「这一包带了什么」写进去的，
     * 积分有独立请求间隔，大多数轮次根本没有这个字段，于是车辆快照里的 integral
     * 长期停在 -1，小组件那一格永远显示「—」。这里按账号 scope 兜底。
     */
    static int accountIntegral(Context c) {
        synchronized (LOCK) {
            Session viewer = snapshot(c);
            return viewer.accountReady() ? accountStatus(c, viewer).integral : -1;
        }
    }

    /** Pure credential-bound account read; called under LOCK, never from a monitor commit callback. */
    private static Status accountStatus(Context c, Session viewer) {
        Status account = localStatus(c);
        String key = CouiAccountRetention.INSTANCE.scopeKey(viewer.accountId, viewer.uid, "");
        Session identity = new Session(viewer.accountId, viewer.token, viewer.uid, "", "",
            viewer.accountId, viewer.token, viewer.uid, viewer.epoch, viewer.vehicleEpoch);
        SharedPreferences p = scopeSp(c, key);
        if (monitorStatusMatches(p, identity)) {
            Status monitor = readStatus(p);
            if (monitor.msgAt > account.msgAt && monitor.msgRequestAt >= account.msgRequestAt) copyMessages(account, monitor);
            if (monitor.integral >= 0) account.integral = monitor.integral;
            if (monitor.fans >= 0) account.fans = monitor.fans;
            if (monitor.follows >= 0) account.follows = monitor.follows;
            if (monitor.posts >= 0) account.posts = monitor.posts;
        }
        return account;
    }

    private static void copyMessages(Status to, Status from) {
        to.noRead = from.noRead; to.msgTitle = from.msgTitle; to.msgId = from.msgId; to.msgTime = from.msgTime;
        to.msgAt = from.msgAt; to.msgRequestAt = from.msgRequestAt;
    }

    private static void copyAccountStats(Status to, Status from) {
        to.integral = from.integral; to.fans = from.fans; to.follows = from.follows; to.posts = from.posts;
    }

    /** 按 VIN 存一份摘要（小组件用）。 */
    static void saveStatusFor(Context c, Session session, String vin, Status s) {
        updateStatusFor(c, session, vin, old -> s);
    }

    /** LOCK -> GATE keeps source read/merge/write atomic with monitor commits.
     * The updater is pure: it must not acquire LOCK, perform IO or publish side effects. */
    static void updateStatusFor(Context c, Session session, String vin, java.util.function.UnaryOperator<Status> update) {
        synchronized (LOCK) {
            if (safe(vin).isEmpty() || !sameVehicle(c, session)) return;
            Session route = vehicleSession(c, vin);
            if (route == null) return;
            MonitorIdentity.VehicleTicket source = sourceForRoute(c, route);
            if (source != null) {
                MonitorIdentity.commitVehicle(c, source, () -> {
                    if (!viewerAllowed(c, route)) return;
                    Status next = update.apply(statusFor(c, source));
                    if (next != null) saveStatusFor(c, source, next);
                });
            } else {
                Status next = update.apply(statusForSource(c, route));
                if (next != null) writeIdentity(writeStatus(vinSp(c, vin).edit(), next), route).apply();
            }
        }
    }

    private static SharedPreferences.Editor writeIdentity(SharedPreferences.Editor e, Session session) {
        return e.remove("monitor_owner").remove("monitor_uid").remove("monitor_credential")
            .remove("monitor_selection").remove("monitor_membership")
            .putString(K_STATUS_VIN, session.vin).putLong(K_STATUS_EPOCH, session.epoch)
            .putLong(K_STATUS_VEHICLE_EPOCH, session.vehicleEpoch).putString(K_STATUS_ACCOUNT_ID, session.accountId)
            .putString(K_STATUS_OWNER_ID, session.vehicleAccountId).remove(K_STATUS_OWNER_TOKEN).remove(K_STATUS_OWNER_UID)
            .putString("status_owner_uid_digest", CouiAccountRetention.INSTANCE.uidDigest(session.vehicleUid))
            .putString("status_credential_digest", CouiAccountRetention.INSTANCE.verified(new CouiAccount(session.vehicleAccountId, session.vehicleToken, session.vehicleUid, "", ""), java.util.Collections.emptyList()).getCredentialDigest());
    }

    private static boolean statusMatches(SharedPreferences p, Session session) {
        if (session == null || !session.vin.equals(p.getString(K_STATUS_VIN, ""))
            || session.epoch != p.getLong(K_STATUS_EPOCH, 0)) return false;
        if (!p.contains(K_STATUS_OWNER_ID)) return !spLegacyV2(p) && session.accountId.equals(session.vehicleAccountId);
        return session.accountId.equals(p.getString(K_STATUS_ACCOUNT_ID, ""))
            && session.vehicleAccountId.equals(p.getString(K_STATUS_OWNER_ID, ""))
            && CouiAccountRetention.INSTANCE.uidDigest(session.vehicleUid).equals(p.getString("status_owner_uid_digest", ""))
            && CouiAccountRetention.INSTANCE.verified(new CouiAccount(session.vehicleAccountId, session.vehicleToken, session.vehicleUid, "", ""), java.util.Collections.emptyList()).getCredentialDigest().equals(p.getString("status_credential_digest", ""));
    }

    private static boolean spLegacyV2(SharedPreferences p) { return p.getBoolean(K_SESSION_V2, false); }

    /** Current UI route convenience; fixed widgets pass their captured viewer route explicitly. */
    static Status statusFor(Context c, String vin) {
        synchronized (LOCK) {
            return safe(vin).isEmpty() ? null : statusFor(c, vehicleSession(c, vin));
        }
    }

    private static boolean viewerAllowed(Context c, Session viewer) {
        return viewer != null && viewer.signinReady() && viewer.vehicleReady()
            && CouiAccountRetention.accountAllowed(c, viewer.accountId, viewer.token, viewer.uid)
            && CouiAccountRetention.vehicleAllowed(c, viewer.vehicleAccountId, viewer.vehicleToken, viewer.vehicleUid, viewer.vin);
    }

    /** Data-only presentation. LOCK protects viewer epochs; GATE protects the selected source.
     * The gated callback does not call any NativeStore method that acquires LOCK. */
    static Status statusFor(Context c, Session viewer) {
        synchronized (LOCK) {
            if (!viewerAllowed(c, viewer) || !sameAccount(c, viewer)
                || viewer.vehicleEpoch != snapshot(c).vehicleEpoch) return null;
            Status account = viewer.accountReady() ? accountStatus(c, viewer) : new Status();
            Status own = statusForSource(c, viewer);
            final Status[] physical = {own};
            for (MonitorIdentity.VehicleTicket source : MonitorIdentity.pollingVehicles(c)) {
                if (!source.vin.equals(viewer.vin)) continue;
                physical[0] = null;
                MonitorIdentity.commitVehicle(c, source, () -> {
                    if (!viewerAllowed(c, viewer)) return;
                    physical[0] = statusFor(c, source);
                });
                break;
            }
            if (physical[0] == null || !viewerAllowed(c, viewer)) return null;
            Status shown = physical[0].copy();
            shown.vin = viewer.vin; shown.vehicleName = viewer.name;
            copyMessages(shown, account); copyAccountStats(shown, account);
            return shown;
        }
    }

    private static MonitorIdentity.VehicleTicket sourceForRoute(Context c, Session route) {
        String key = CouiAccountRetention.INSTANCE.scopeKey(route.vehicleAccountId, route.vehicleUid, route.vin);
        for (MonitorIdentity.VehicleTicket source : MonitorIdentity.pollingVehicles(c)) {
            if (key.equals(source.vehicleKey)) return source;
        }
        return null;
    }

    /** Raw owner storage for merge/write paths; never use display projection as persisted input. */
    static Status statusForSource(Context c, Session route) {
        synchronized (LOCK) {
            if (!viewerAllowed(c, route)) return null;
            MonitorIdentity.VehicleTicket source = sourceForRoute(c, route);
            if (source != null) {
                final Status[] accepted = {null};
                MonitorIdentity.commitVehicle(c, source, () -> {
                    if (viewerAllowed(c, route)) accepted[0] = statusFor(c, source);
                });
                return accepted[0];
            }
            String key = CouiAccountRetention.INSTANCE.scopeKey(route.vehicleAccountId, route.vehicleUid, route.vin);
            SharedPreferences p = scopeSp(c, key);
            if (statusMatches(p, route)) return readStatus(p);
            Session current = snapshot(c);
            if (!route.vin.equals(current.vin) || !sameVehicle(c, route)) return null;
            Status local = localStatus(c);
            return local.updatedAt > 0 || local.batteryAt > 0 ? local : null;
        }
    }

    static String vehicleName(Context c, String vin) {
        synchronized (LOCK) {
            Session session = snapshot(c);
            if (safe(vin).equals(session.vin)) return session.name;
            Status s = statusFor(c, vin);
            return s == null ? "" : s.vehicleName;
        }
    }

    static void clearStatusFor(Context c, String vin) {
        if (safe(vin).isEmpty()) return;
        vinSp(c, vin).edit().clear().apply();
    }

    static String token(Context c) {
        return snapshot(c).token;
    }

    static String uid(Context c) {
        return snapshot(c).uid;
    }

    static String vin(Context c) {
        return snapshot(c).vin;
    }

    static String name(Context c) {
        return snapshot(c).name;
    }

    static boolean isConfigured(Context c) {
        return snapshot(c).vehicleReady();
    }

    /** 监控可只服务固定车组件；必须有主账号，且目标来自当前车或真实桌面实例的合法路由。 */
    static boolean monitorConfigured(Context c) {
        synchronized (LOCK) {
            Session current = snapshot(c);
            // 只读车况不需要消息域 UID，只有 token 的账号同样能为固定车辆提供监控。
            if (!current.signinReady()) return false;
            if (!MonitorIdentity.accounts(c).isEmpty() || !MonitorIdentity.vehicles(c).isEmpty()) return true;
            if (current.vehicleReady() && sameVehicle(c, current)) return true;
            // 不读全局默认/孤立配置：没有桌面实例引用的路由不能单独拉起监控。
            for (int id : widgetIds(c)) {
                String target = widgetEffectiveVin(c, id);
                if (target.isEmpty()) continue;
                Session route = vehicleSession(c, target);
                if (route != null && route.vehicleReady()) return true;
            }
            return false;
        }
    }

    static long lastPageSync(Context c) {
        return sp(c).getLong(K_LAST_PAGE, 0L);
    }

    static void setLastPageSync(Context c) {
        sp(c).edit().putLong(K_LAST_PAGE, System.currentTimeMillis()).apply();
    }

    static long lastPoll(Context c) {
        return sp(c).getLong(K_LAST_POLL, 0L);
    }

    static void setLastPoll(Context c) {
        sp(c).edit().putLong(K_LAST_POLL, System.currentTimeMillis()).apply();
    }

    // ---- 4x4 微件扩展数据的上次拉取时刻（Poller 节流用；0 = 从没拉过，第一次就查） ----
    private static final String K_RIDE_AT = "ride_fetch_at";
    private static final String K_SCORE_AT = "score_fetch_at";
    private static final String K_TIRE_AT = "tire_fetch_at";

    static long rideFetchedAt(Context c) { return sp(c).getLong(K_RIDE_AT, 0L); }
    static void setRideFetchedAt(Context c, long at) { sp(c).edit().putLong(K_RIDE_AT, at).apply(); }
    static long scoreFetchedAt(Context c) { return sp(c).getLong(K_SCORE_AT, 0L); }
    static void setScoreFetchedAt(Context c, long at) { sp(c).edit().putLong(K_SCORE_AT, at).apply(); }
    static long tireFetchedAt(Context c) { return sp(c).getLong(K_TIRE_AT, 0L); }
    static void setTireFetchedAt(Context c, long at) { sp(c).edit().putLong(K_TIRE_AT, at).apply(); }

    static boolean authFailed(Context c) {
        return sp(c).getBoolean(K_AUTH_FAILED, false);
    }

    /** 上次判定鉴权失败的时刻：Poller 用它做冷却重试，不能像以前那样一到 true 就永久停摆。 */
    static long authFailedAt(Context c) {
        return sp(c).getLong(K_AUTH_AT, 0L);
    }

    static void setAuthFailed(Context c, boolean failed) {
        synchronized (LOCK) {
            boolean changed = authFailed(c) != failed;
            AppLog.Scope scope = journalScope(c, snapshot(c), "native-store");
            SharedPreferences.Editor e = sp(c).edit().putBoolean(K_AUTH_FAILED, failed);
            if (failed && !authFailed(c)) e.putLong(K_AUTH_AT, System.currentTimeMillis());
            else if (!failed) e.remove(K_AUTH_AT);
            e.apply();
            if (changed) journal(scope, "action", "账号登录状态", failed ? "invalid" : "recovered",
                failed ? "warn" : "ok", failed ? "检测到登录失效；已接受状态更新" : "登录状态恢复；已接受状态更新");
        }
    }

    static boolean vehicleAuthFailed(Context c) { return vehicleAuthFailed(c, snapshot(c)); }
    static long vehicleAuthFailedAt(Context c) { return vehicleAuthFailedAt(c, snapshot(c)); }
    static void setVehicleAuthFailed(Context c, boolean failed) { setVehicleAuthFailed(c, snapshot(c), failed); }

    private static boolean authMatches(SharedPreferences p, Session s) {
        return s.vin.equals(p.getString(K_VEHICLE_AUTH_VIN, ""))
            && s.vehicleAccountId.equals(p.getString(K_VEHICLE_AUTH_OWNER, ""))
            && credentialProof(s.vehicleAccountId, s.vehicleToken, s.vehicleUid).equals(p.getString(K_VEHICLE_AUTH_CREDENTIAL, ""));
    }

    static boolean vehicleAuthFailed(Context c, Session s) {
        synchronized (LOCK) {
            if (s == null || !sameVehicle(c, s)) return false;
            SharedPreferences p = vinSp(c, s.vin);
            return authMatches(p, s) && p.getBoolean(K_VEHICLE_AUTH_FAILED, false);
        }
    }

    static long vehicleAuthFailedAt(Context c, Session s) {
        synchronized (LOCK) {
            if (!vehicleAuthFailed(c, s)) return 0;
            return vinSp(c, s.vin).getLong(K_VEHICLE_AUTH_AT, 0L);
        }
    }

    static boolean setVehicleAuthFailed(Context c, Session s, boolean failed) {
        synchronized (LOCK) {
            if (s == null || !sameVehicle(c, s) || !s.vehicleReady()) return false;
            SharedPreferences p = vinSp(c, s.vin);
            boolean changed = vehicleAuthFailed(c, s) != failed;
            AppLog.Scope scope = ownerScope(c, s, "native-store");
            SharedPreferences.Editor e = p.edit();
            if (failed) {
                boolean was = authMatches(p, s) && p.getBoolean(K_VEHICLE_AUTH_FAILED, false);
                e.putString(K_VEHICLE_AUTH_VIN, s.vin).putString(K_VEHICLE_AUTH_OWNER, s.vehicleAccountId)
                    .putString(K_VEHICLE_AUTH_CREDENTIAL, credentialProof(s.vehicleAccountId, s.vehicleToken, s.vehicleUid))
                    .remove(K_VEHICLE_AUTH_TOKEN).remove(K_VEHICLE_AUTH_UID)
                    .putBoolean(K_VEHICLE_AUTH_FAILED, true);
                if (!was) e.putLong(K_VEHICLE_AUTH_AT, System.currentTimeMillis());
            } else {
                e.remove(K_VEHICLE_AUTH_FAILED).remove(K_VEHICLE_AUTH_AT)
                    .remove(K_VEHICLE_AUTH_VIN).remove(K_VEHICLE_AUTH_OWNER)
                    .remove(K_VEHICLE_AUTH_TOKEN).remove(K_VEHICLE_AUTH_UID).remove(K_VEHICLE_AUTH_CREDENTIAL);
            }
            e.apply();
            if (changed) journal(scope, "action", "车辆授权状态", failed ? "invalid" : "recovered",
                failed ? "warn" : "ok", journalVehicle(s.vin) + "；已接受状态更新");
            return true;
        }
    }

    /** 自动抓取状态：idle / vpn / waiting / success / error / denied。开始新一轮时清掉旧结果。 */
    static void setCaptureState(Context c, String state, String error) {
        SharedPreferences.Editor e = sp(c).edit()
            .putString(K_CAPTURE_STATE, safe(state))
            .putLong(K_CAPTURE_AT, System.currentTimeMillis());
        if (error == null || error.isEmpty()) e.remove(K_CAPTURE_ERROR);
        else e.putString(K_CAPTURE_ERROR, safe(error));
        if (!"success".equals(state)) {
            e.remove(K_CAPTURE_TOKEN).remove(K_CAPTURE_UID);
        }
        e.apply();
    }

    static void setCaptureSuccess(Context c, String token, String uid) {
        sp(c).edit()
            .putString(K_CAPTURE_STATE, "success")
            .putString(K_CAPTURE_TOKEN, safe(token))
            .putString(K_CAPTURE_UID, safe(uid))
            .putLong(K_CAPTURE_AT, System.currentTimeMillis())
            .remove(K_CAPTURE_ERROR)
            .apply();
    }

    static void clearCapture(Context c) {
        sp(c).edit()
            .remove(K_CAPTURE_STATE).remove(K_CAPTURE_TOKEN).remove(K_CAPTURE_UID)
            .remove(K_CAPTURE_ERROR).remove(K_CAPTURE_AT)
            .apply();
    }

    static String captureState(Context c) {
        return sp(c).getString(K_CAPTURE_STATE, "idle");
    }

    /** 给页面轮询的结果；token 只在本地桥里返回，通知/日志不碰它。 */
    static String captureJson(Context c) {
        SharedPreferences p = sp(c);
        JSONObject j = new JSONObject();
        try {
            j.put("state", p.getString(K_CAPTURE_STATE, "idle"));
            j.put("token", p.getString(K_CAPTURE_TOKEN, ""));
            j.put("uid", p.getString(K_CAPTURE_UID, ""));
            j.put("error", p.getString(K_CAPTURE_ERROR, ""));
            j.put("at", p.getLong(K_CAPTURE_AT, 0L));
        } catch (Exception ignored) {
        }
        return j.toString();
    }

    /** 旧桥只能声明当前账号自己的车；不能借旧签名给未列出的 VIN 猜车主凭据。 */
    static Session updateSession(Context c, String token, String uid, String vin, String name) {
        synchronized (LOCK) {
            Session old = snapshot(c);
            String t = safe(token), u = safe(uid), v = safe(vin), n = safe(name);
            Map<String, VehicleRoute> listed = new LinkedHashMap<>();
            if (!v.isEmpty() && !t.isEmpty()) listed.put(v, new VehicleRoute(v, n, old.accountId, t, u));
            return updateSessionLocked(c, old.accountId, t, u, v, n, listed, null, false);
        }
    }

    /** V2 原子同步「我的」账号、合法车辆车主路由与目标账号的三个任务参数。 */
    static Session updateSessionV2(Context c, JSONObject j) {
        return updateSessionV2(c, j, false);
    }

    /** KMP storage participant: return only after synchronous credential/epoch persistence and readback. */
    static Session updateSessionV2Durable(Context c, JSONObject j) {
        return updateSessionV2(c, j, true);
    }

    private static Session updateSessionV2(Context c, JSONObject j, boolean durable) {
        if (j == null) throw new IllegalArgumentException("session required");
        synchronized (LOCK) {
            String a = jsonString(j, "accountId", "single");
            if (a.isEmpty()) a = "single";
            String t = jsonString(j, "token", ""), u = jsonUid(j, "uid");
            String v = jsonString(j, "vin", ""), n = jsonString(j, "name", "");
            Map<String, VehicleRoute> listed = routes(j.optJSONArray("vehicles"));
            VehicleRoute selected = listed.get(v);
            if (selected != null && ((j.has("vehicleAccountId") && !selected.accountId.equals(jsonString(j, "vehicleAccountId", "")))
                || (j.has("vehicleToken") && !selected.token.equals(jsonString(j, "vehicleToken", "")))
                || (j.has("vehicleUid") && !selected.uid.equals(jsonUid(j, "vehicleUid"))))) {
                // 顶层与合法列表矛盾时关闭这条路由，而不是选择其中一个凭据冒险发车控。
                listed.remove(v);
            }
            return updateSessionLocked(c, a, t, u, v, n, listed, j.optJSONObject("task"), true, durable);
        }
    }

    private static Session updateSessionLocked(Context c, String a, String t, String u, String v, String n,
                                               Map<String, VehicleRoute> listed, JSONObject task, boolean v2) {
        return updateSessionLocked(c, a, t, u, v, n, listed, task, v2, false);
    }

    private static Session updateSessionLocked(Context c, String a, String t, String u, String v, String n,
                                               Map<String, VehicleRoute> listed, JSONObject task, boolean v2, boolean durable) {
        SharedPreferences p = sp(c);
        Session old = snapshot(c);
        // Canonical current membership is authoritative even when the bridge/prefs projection is stale.
        listed.values().removeIf(route -> !CouiAccountRetention.vehicleAllowed(c, route.accountId, route.token, route.uid, route.vin));
        if (!v.isEmpty() && !listed.containsKey(v)) { v = ""; n = ""; }
        AutoTaskSettings oldTask = autoTaskSettings(c, a);
        AppLog.Scope oldAccountScope = journalScope(c, old, "native-store");
        AppLog.Scope oldOwnerScope = ownerScope(c, old, "native-store");
        VehicleRoute selected = listed.get(v);
        String owner = selected == null ? "" : selected.accountId;
        String vehicleToken = selected == null ? "" : selected.token;
        String vehicleUid = selected == null ? "" : selected.uid;
        if (n.isEmpty() && selected != null) n = selected.name;
        boolean stableChanged = !old.accountId.equals(a);
        boolean accountChanged = stableChanged || !old.token.equals(t) || !old.uid.equals(u);
        Map<String, VehicleRoute> previous = routes(p);
        boolean vehicleChanged = accountChanged || !old.vin.equals(v)
            || !old.vehicleAccountId.equals(owner) || !old.vehicleToken.equals(vehicleToken)
            || !old.vehicleUid.equals(vehicleUid) || !sameRoutes(previous, listed);
        SharedPreferences.Editor e = p.edit();
        if (stableChanged) {
            saveAccountState(p, e, old.accountId);
            // 首次从单账号桥升级：明确是同一用户才继承旧日闸门，不能把 A 的策略/奖品送给 B。
            boolean sameLegacy = !p.getBoolean(K_SESSION_V2, false) && "single".equals(old.accountId)
                && ((!t.isEmpty() && old.token.equals(t) && (old.uid.isEmpty() || u.isEmpty() || old.uid.equals(u)))
                    || (!u.isEmpty() && old.uid.equals(u)));
            if (sameLegacy && !hasAccountState(p, a)) saveAccountState(p, e, a);
            else restoreAccountState(p, e, a);
        }
        patchTask(e, task);
        long epoch = old.epoch + (accountChanged ? 1 : 0);
        long vehicleEpoch = old.vehicleEpoch + (vehicleChanged ? 1 : 0);
        e.putString(K_ACCOUNT_ID, a).putString(K_TOKEN, t).putString(K_UID, u)
            .putString(K_VIN, v).putString(K_NAME, n).putString(K_VEHICLE_ACCOUNT_ID, owner)
            .putString(K_VEHICLE_TOKEN, vehicleToken).putString(K_VEHICLE_UID, vehicleUid)
            .putString(K_VEHICLES, routesJson(listed).toString())
            .putLong(K_EPOCH, epoch).putLong(K_VEHICLE_EPOCH, vehicleEpoch);
        if (v2) e.putBoolean(K_SESSION_V2, true);
        if (vehicleChanged) {
            clearVehicleStatus(e);
            e.remove(K_LAST_PAGE).remove(K_LAST_POLL).remove(K_RIDE_AT).remove(K_TIRE_AT);
        }
        if (accountChanged) {
            clearAccountStatus(e);
            e.remove(K_AUTH_FAILED).remove(K_AUTH_AT).remove(K_SCORE_AT);
            // 凭据变更只废弃在途任务；同 stableId 的每日闸门和用户策略必须保留。
            AutoTaskScheduler.cancel(c);
        }
        // 空的新车摘要也带目标身份，让同账号切车后消息域保持自己的值与 freshness。
        e.putString(K_STATUS_VIN, v).putLong(K_STATUS_EPOCH, epoch)
            .putLong(K_STATUS_VEHICLE_EPOCH, vehicleEpoch).putString(K_STATUS_ACCOUNT_ID, a)
            .putString(K_STATUS_OWNER_ID, owner).remove(K_STATUS_OWNER_TOKEN).remove(K_STATUS_OWNER_UID)
            .putString("status_owner_uid_digest", CouiAccountRetention.INSTANCE.uidDigest(vehicleUid))
            .putString("status_credential_digest", credentialProof(owner, vehicleToken, vehicleUid)).putString(K_STATUS_NAME, n);
        // 只有身份真正变化才封回执；同身份改设置/名字不该把完成态又变成 pending。
        boolean identityChanged = accountChanged || vehicleChanged;
        Session accepted = null;
        if (identityChanged || durable) receiptChanging = true;
        try {
            if (durable) {
                if (!e.commit()) throw new IllegalStateException("NATIVE_SESSION_COMMIT");
                if (!a.equals(p.getString(K_ACCOUNT_ID, "")) || !t.equals(p.getString(K_TOKEN, ""))
                        || !u.equals(p.getString(K_UID, "")) || !v.equals(p.getString(K_VIN, ""))
                        || !owner.equals(p.getString(K_VEHICLE_ACCOUNT_ID, ""))
                        || !vehicleToken.equals(p.getString(K_VEHICLE_TOKEN, ""))
                        || !vehicleUid.equals(p.getString(K_VEHICLE_UID, ""))
                        || epoch != p.getLong(K_EPOCH, -1L) || vehicleEpoch != p.getLong(K_VEHICLE_EPOCH, -1L)
                        || !sameRoutes(listed, routes(p))) throw new IllegalStateException("NATIVE_SESSION_READBACK");
            } else e.apply();
            accepted = snapshot(c);
            if (identityChanged || durable) receiptSession = accepted;
        } finally {
            if (identityChanged || durable) {
                // apply 或接受快照失败不能沿用旧数据；先清快照再解闸，后续强 snapshot 才能恢复确认。
                if (accepted == null) receiptSession = null;
                receiptChanging = false;
            }
        }
        AppLog.Scope scope = journalScope(c, accepted, "native-store");
        if (accountChanged) {
            if (!old.token.isEmpty() && (stableChanged || t.isEmpty())) {
                journal(oldAccountScope, "action", "账号会话", "ended", "info",
                    "已接受会话切换或退出；不代表服务端注销");
            }
            journal(scope, "action", "账号会话", "accepted", "ok",
                "已接受登录态；账号切换=" + stableChanged + "；凭据改变=" + !old.token.equals(t)
                    + "；tokenLength=" + t.length() + "；uidPresent=" + !u.isEmpty());
        }
        if (vehicleChanged || !old.name.equals(n)) {
            if (vehicleChanged && !old.vehicleAccountId.isEmpty()) journal(oldOwnerScope, "action",
                "车辆路由", "released", "info", "旧车辆路由已替换；" + journalVehicle(old.vin));
            journal(ownerScope(c, accepted, "native-store"), "action", "车辆路由", "accepted", "ok",
                "已接受车辆选择/车主路由；" + journalVehicle(v) + "；routes=" + listed.size()
                    + "；ownerChanged=" + !old.vehicleAccountId.equals(owner)
                    + "；credentialChanged=" + !old.vehicleToken.equals(vehicleToken)
                    + "；nameChanged=" + !old.name.equals(n));
        }
        taskAccepted(accountScope(c, a, "", "native-store"), oldTask, autoTaskSettings(c, a));
        if (accountChanged) Notify.cancelAll(c);
        else if (vehicleChanged) Notify.cancelVehicle(c);
        return accepted;
    }

    /** Drain both history queues before freezing; never wait while holding NativeStore.LOCK. */
    static <T> T retentionLocked(Context c, java.util.concurrent.Callable<T> operation) throws Exception {
        // beginRemoval has closed admissions. Wait for a previously admitted native sample, then release identity lock.
        synchronized (LOCK) { /* admission barrier only: no waiting or file I/O in this monitor */ }
        ChargeLog.retentionDrain(c);
        return BatteryHistory.retentionLocked(c, () -> ChargeLog.migrationLocked(() -> {
            BatteryHistory.retentionAssertIdle();
            return operation.call();
        }));
    }

    /** Synchronous credential erasure. The canonical snapshot already prevents every stale route from running. */
    static void revokeRemovedAccount(Context c, String id) {
        synchronized (LOCK) {
            SharedPreferences p = sp(c);
            SharedPreferences.Editor e = p.edit();
            boolean selected = id.equals(p.getString(K_ACCOUNT_ID, "single"));
            if (selected) {
                saveAccountState(p, e, id);
                e.putString(K_ACCOUNT_ID, "coui_empty").putString(K_TOKEN, "").putString(K_UID, "");
                clearAccountStatus(e);
            }
            Map<String, VehicleRoute> kept = routes(p);
            kept.values().removeIf(route -> id.equals(route.accountId));
            e.putString(K_VEHICLES, routesJson(kept).toString());
            if (selected || id.equals(p.getString(K_VEHICLE_ACCOUNT_ID, ""))) {
                e.putString(K_VIN, "").putString(K_NAME, "").putString(K_VEHICLE_ACCOUNT_ID, "")
                    .putString(K_VEHICLE_TOKEN, "").putString(K_VEHICLE_UID, "");
                clearVehicleStatus(e);
            }
            e.putLong(K_EPOCH, p.getLong(K_EPOCH, 1) + 1).putLong(K_VEHICLE_EPOCH, p.getLong(K_VEHICLE_EPOCH, 1) + 1);
            receiptSession = null;
            if (selected || id.equals(p.getString(K_STATUS_ACCOUNT_ID, "")) || id.equals(p.getString(K_STATUS_OWNER_ID, ""))) {
                clearVehicleStatus(e);
                e.remove(K_STATUS_OWNER_TOKEN).remove(K_STATUS_OWNER_UID).remove(K_STATUS_OWNER_ID).remove(K_STATUS_ACCOUNT_ID);
            }
            if (!e.commit()) throw new IllegalStateException("ACCOUNT_CREDENTIAL_REVOCATION_FAILED");
            AutoTaskScheduler.cancel(c);
            Notify.cancelAll(c);
        }
    }

    private static String accountKey(String accountId, String key) {
        // 长度分隔，不使用 hashCode：稳定 ID 的哈希碰撞不能把两人的每日记录混在一起。
        return "account_" + accountId.length() + ":" + accountId + ":" + key;
    }

    private static final String[] ACCOUNT_KEYS = {
        // 范围开关也属于账号策略：活动槽与存档槽切换必须和正文/间隔一起搬，不能串给下一号。
        K_AUTO_CONTENT, K_AUTO_DELETE, K_AUTO_GAP, K_AUTO_SIGN, K_AUTO_TASKS, K_AUTO_LAST_AT, K_AUTO_LAST_RESULT,
        K_AUTO_TRY, K_AUTO_POST_DATE, K_PRIZE_NAME, K_PRIZE_INTEGRAL, K_PRIZE_TYPE,
        K_PRIZE_DAY, K_PRIZE_CELEBRATED
    };

    private static boolean hasAccountState(SharedPreferences p, String id) {
        for (String key : ACCOUNT_KEYS) if (p.contains(accountKey(id, key))) return true;
        return false;
    }

    private static void saveAccountState(SharedPreferences p, SharedPreferences.Editor e, String id) {
        Map<String, ?> all = p.getAll();
        for (String key : ACCOUNT_KEYS) copyPreference(e, accountKey(id, key), all.get(key));
    }

    private static void restoreAccountState(SharedPreferences p, SharedPreferences.Editor e, String id) {
        Map<String, ?> all = p.getAll();
        for (String key : ACCOUNT_KEYS) copyPreference(e, key, all.get(accountKey(id, key)));
    }

    private static void copyPreference(SharedPreferences.Editor e, String key, Object value) {
        if (value instanceof String) e.putString(key, (String) value);
        else if (value instanceof Integer) e.putInt(key, (Integer) value);
        else if (value instanceof Long) e.putLong(key, (Long) value);
        else if (value instanceof Float) e.putFloat(key, (Float) value);
        else if (value instanceof Boolean) e.putBoolean(key, (Boolean) value);
        else e.remove(key);
    }

    private static void patchTask(SharedPreferences.Editor e, JSONObject task) {
        patchTask(e, task, K_AUTO_CONTENT, K_AUTO_DELETE, K_AUTO_GAP);
    }

    private static void patchTask(SharedPreferences.Editor e, JSONObject task,
                                  String contentKey, String deleteKey, String gapKey) {
        if (task == null) return;
        if (task.opt("postContent") instanceof String) e.putString(contentKey, normalizeAutoContent((String) task.opt("postContent")));
        if (task.opt("deleteAfterPost") instanceof Boolean) e.putBoolean(deleteKey, (Boolean) task.opt("deleteAfterPost"));
        if (task.opt("gapMs") instanceof Number) {
            double gap = ((Number) task.opt("gapMs")).doubleValue();
            if (Double.isFinite(gap)) e.putInt(gapKey, (int) Math.max(0, Math.min(60000, gap)));
        }
    }

    static void clearSession(Context c) {
        updateSession(c, "", "", "", "");
    }

    private static void clearVehicleStatus(SharedPreferences.Editor e) {
        e.remove(K_SOC).remove(K_CHARGE).remove(K_CHARGE_KNOWN).remove(K_POWER).remove(K_VOLTAGE).remove(K_CURRENT)
            .remove(K_VOLTAGE_BITS).remove(K_CURRENT_BITS)
            .remove(K_LOCK).remove(K_SEAT).remove(K_ONLINE)
            .remove(K_ETA).remove(K_FULL_MIN).remove(K_VOLTAGE_TEXT)
            .remove(K_CHARGED).remove(K_CHARGED_MIN).remove(K_UPDATED).remove(K_VEHICLE_REQUEST_AT)
            .remove(K_BATTERY_AT).remove(K_BATTERY_REQUEST_AT)
            .remove(K_FULL_NOTIFIED).remove(K_STOP_NOTIFIED).remove(K_LOW_NOTIFIED).remove(K_TIRE_NOTIFIED)
            .remove(K_TIRE_FRONT).remove(K_TIRE_REAR).remove(K_TIRE_TEMP_F).remove(K_TIRE_TEMP_R)
            .remove(K_TODAY_MILE).remove(K_TOTAL_MILE).remove(K_RANGE_MILE)
            .remove("range_home_inputs").remove("range_battery_inputs")
            .remove(K_BATTERY_TEMP_BITS).remove(K_BATTERY_TEMP).remove(K_SOH_BITS).remove(K_SOH).remove(K_CHARGE_COUNT)
            .remove(K_CHARGE_DAYS).remove(K_CHARGE_KM_BITS).remove(K_CHARGE_USED_BITS).remove(K_PER_10_BITS)
            .remove(K_REMAINING_BITS).remove(K_PER_AH_BITS)
            .remove(K_LAST_RIDE_MILE).remove(K_LAST_RIDE_MIN)
            .remove(K_MONTH_MILE).remove(K_MONTH_DAYS).remove(K_MONTH_MIN)
            .remove(K_MAX_SPEED_BITS).remove(K_AVG_SPEED_BITS);
    }

    private static void clearAccountStatus(SharedPreferences.Editor e) {
        e.remove(K_NOREAD).remove(K_MSG_TITLE).remove(K_MSG_ID).remove(K_MSG_TIME)
            .remove(K_MSG_AT).remove(K_MSG_REQUEST_AT).remove(K_SEEN_NOREAD).remove(K_NOTIFIED_MSG)
            .remove(K_INTEGRAL).remove(K_FANS).remove(K_FOLLOWS).remove(K_CARBON_BITS).remove(K_POSTS);
    }

    static Status status(Context c) {
        synchronized (LOCK) {
            Session viewer = snapshot(c);
            if (!viewer.signinReady()) return new Status();
            Status shown = statusFor(c, viewer);
            if (shown != null) return shown;
            Status account = viewer.accountReady() ? accountStatus(c, viewer) : new Status(), empty = new Status();
            copyMessages(empty, account); copyAccountStats(empty, account);
            return empty;
        }
    }

    /** Current page state only. Kept separate so projected source fields never enter another owner history. */
    static Status localStatus(Context c) {
        synchronized (LOCK) {
            SharedPreferences p = sp(c);
            return statusMatches(p, snapshot(c)) ? readStatus(p) : new Status();
        }
    }

    static void saveStatus(Context c, Session session, Status s) {
        synchronized (LOCK) {
            if (!sameAccount(c, session)) return;
            Session current = snapshot(c);
            if (!session.vin.equals(current.vin) || session.vehicleEpoch != current.vehicleEpoch) return;
            writeIdentity(writeStatus(sp(c).edit(), s), current).apply();
        }
    }

    /** 从任意一份 prefs 读摘要（主键那份 / 每车那份共用）。 */
    private static Status readStatus(SharedPreferences p) {
        Status s = new Status();
        s.vin = p.getString(K_STATUS_VIN, "");
        s.vehicleName = p.getString(K_STATUS_NAME, "");
        s.soc = p.getInt(K_SOC, -1);
        s.charge = p.getInt(K_CHARGE, 0);
        s.chargeKnown = p.getBoolean(K_CHARGE_KNOWN, false);
        s.power = p.getInt(K_POWER, -1);
        s.voltage = readNumber(p, K_VOLTAGE_BITS, K_VOLTAGE);
        s.current = readNumber(p, K_CURRENT_BITS, K_CURRENT);
        s.lock = p.getInt(K_LOCK, -1);
        s.seat = p.getInt(K_SEAT, -1);
        s.online = p.getInt(K_ONLINE, -1);
        s.noRead = p.getInt(K_NOREAD, -1);
        s.fullMin = p.getInt(K_FULL_MIN, -1);
        s.fullMinAt = p.getLong("fullMinAt", 0L);
        s.chargedMin = p.getInt(K_CHARGED_MIN, -1);
        s.eta = p.getString(K_ETA, "");
        s.charged = p.getString(K_CHARGED, "");
        s.voltageText = p.getString(K_VOLTAGE_TEXT, "");
        s.msgTitle = p.getString(K_MSG_TITLE, "");
        s.msgId = p.getString(K_MSG_ID, "");
        s.msgTime = p.getString(K_MSG_TIME, "");
        s.updatedAt = p.getLong(K_UPDATED, 0L);
        s.batteryAt = p.getLong(K_BATTERY_AT, 0L);
        s.msgAt = p.getLong(K_MSG_AT, 0L);
        s.vehicleRequestAt = p.getLong(K_VEHICLE_REQUEST_AT, 0L);
        s.batteryRequestAt = p.getLong(K_BATTERY_REQUEST_AT, 0L);
        s.msgRequestAt = p.getLong(K_MSG_REQUEST_AT, 0L);
        // 4x4 微件的扩展字段。**以前这两个方法都漏了它们**：
        // Poller 与页面把今日里程/上次骑行/积分/胎压解析进 Status 之后，只在内存里活了一轮，
        // 既没落盘也没读回——微件每次 bind 拿到的都是 -1，「最近骑行」永远 0.0。
        s.tireFront = p.getFloat(K_TIRE_FRONT, -1f);
        s.tireRear = p.getFloat(K_TIRE_REAR, -1f);
        s.tireTempFront = p.getInt(K_TIRE_TEMP_F, -1);
        s.tireTempRear = p.getInt(K_TIRE_TEMP_R, -1);
        s.todayMile = p.getInt(K_TODAY_MILE, -1);
        s.totalMile = p.getInt(K_TOTAL_MILE, -1);
        s.rangeMile = p.getInt(K_RANGE_MILE, -1);
        s.homeRangeInputs = p.getString("range_home_inputs", "");
        s.batteryRangeInputs = p.getString("range_battery_inputs", "");
        s.batteryTemp = readNumber(p, K_BATTERY_TEMP_BITS, K_BATTERY_TEMP);
        s.soh = readNumber(p, K_SOH_BITS, K_SOH);
        s.chargeCount = p.getInt(K_CHARGE_COUNT, -1);
        s.chargeDays = p.getInt(K_CHARGE_DAYS, -1);
        s.chargeKm = readNumber(p, K_CHARGE_KM_BITS, "widget_charge_km");
        s.chargeUsed = readNumber(p, K_CHARGE_USED_BITS, "widget_charge_used");
        s.per10 = readNumber(p, K_PER_10_BITS, "widget_per_10");
        s.remaining = readNumber(p, K_REMAINING_BITS, "widget_remaining");
        s.perAh = readNumber(p, K_PER_AH_BITS, "widget_per_ah");
        s.lastRideMile = p.getInt(K_LAST_RIDE_MILE, -1);
        s.lastRideMin = p.getInt(K_LAST_RIDE_MIN, -1);
        s.monthMile = p.getInt(K_MONTH_MILE, -1);
        s.monthDays = p.getInt(K_MONTH_DAYS, -1);
        s.monthMin = p.getInt(K_MONTH_MIN, -1);
        s.maxSpeed = readNumber(p, K_MAX_SPEED_BITS, "");
        s.avgSpeed = readNumber(p, K_AVG_SPEED_BITS, "");
        s.integral = p.getInt(K_INTEGRAL, -1);
        s.fans = p.getInt(K_FANS, -1);
        s.follows = p.getInt(K_FOLLOWS, -1);
        s.carbon = readNumber(p, K_CARBON_BITS, "");
        s.posts = p.getInt(K_POSTS, -1);
        return s;
    }

    /** 写进任意一份 prefs editor（主键那份 / 每车那份共用）。 */
    private static SharedPreferences.Editor writeStatus(SharedPreferences.Editor e, Status s) {
        return e
            .putString(K_STATUS_NAME, s.vehicleName)
            .putInt(K_SOC, s.soc).putInt(K_CHARGE, s.charge).putBoolean(K_CHARGE_KNOWN, s.chargeKnown)
            .putInt(K_POWER, s.power)
            .putLong(K_VOLTAGE_BITS, Double.doubleToLongBits(finite(s.voltage)))
            .putLong(K_CURRENT_BITS, Double.doubleToLongBits(finite(s.current)))
            .remove(K_VOLTAGE).remove(K_CURRENT)
            .putInt(K_LOCK, s.lock).putInt(K_SEAT, s.seat).putInt(K_ONLINE, s.online)
            .putInt(K_NOREAD, s.noRead).putInt(K_FULL_MIN, s.fullMin).putLong("fullMinAt", s.fullMinAt).putInt(K_CHARGED_MIN, s.chargedMin)
            .putString(K_ETA, s.eta).putString(K_CHARGED, s.charged).putString(K_VOLTAGE_TEXT, s.voltageText)
            .putString(K_MSG_TITLE, s.msgTitle).putString(K_MSG_ID, s.msgId)
            .putString(K_MSG_TIME, s.msgTime).putLong(K_UPDATED, s.updatedAt)
            .putLong(K_BATTERY_AT, s.batteryAt).putLong(K_MSG_AT, s.msgAt)
            .putLong(K_VEHICLE_REQUEST_AT, s.vehicleRequestAt)
            .putLong(K_BATTERY_REQUEST_AT, s.batteryRequestAt).putLong(K_MSG_REQUEST_AT, s.msgRequestAt)
            .putFloat(K_TIRE_FRONT, s.tireFront).putFloat(K_TIRE_REAR, s.tireRear)
            .putInt(K_TIRE_TEMP_F, s.tireTempFront).putInt(K_TIRE_TEMP_R, s.tireTempRear)
            .putInt(K_TODAY_MILE, s.todayMile).putInt(K_TOTAL_MILE, s.totalMile)
            .putInt(K_RANGE_MILE, s.rangeMile)
            .putString("range_home_inputs", s.homeRangeInputs).putString("range_battery_inputs", s.batteryRangeInputs)
            .putLong(K_BATTERY_TEMP_BITS, Double.doubleToLongBits(finite(s.batteryTemp)))
            .putLong(K_SOH_BITS, Double.doubleToLongBits(finite(s.soh))).putInt(K_CHARGE_COUNT, s.chargeCount)
            .putInt(K_CHARGE_DAYS, s.chargeDays)
            .putLong(K_CHARGE_KM_BITS, Double.doubleToLongBits(finite(s.chargeKm)))
            .putLong(K_CHARGE_USED_BITS, Double.doubleToLongBits(finite(s.chargeUsed)))
            .putLong(K_PER_10_BITS, Double.doubleToLongBits(finite(s.per10)))
            .putLong(K_REMAINING_BITS, Double.doubleToLongBits(finite(s.remaining)))
            .putLong(K_PER_AH_BITS, Double.doubleToLongBits(finite(s.perAh)))
            .remove(K_BATTERY_TEMP).remove(K_SOH)
            .putInt(K_LAST_RIDE_MILE, s.lastRideMile)
            .putInt(K_LAST_RIDE_MIN, s.lastRideMin)
            .putInt(K_MONTH_MILE, s.monthMile)
            .putInt(K_MONTH_DAYS, s.monthDays)
            .putInt(K_MONTH_MIN, s.monthMin)
            .putLong(K_MAX_SPEED_BITS, Double.doubleToLongBits(finite(s.maxSpeed)))
            .putLong(K_AVG_SPEED_BITS, Double.doubleToLongBits(finite(s.avgSpeed)))
            .putInt(K_INTEGRAL, s.integral)
            .putInt(K_FANS, s.fans)
            .putInt(K_FOLLOWS, s.follows)
            .putLong(K_CARBON_BITS, Double.doubleToLongBits(finite(s.carbon)))
            .putInt(K_POSTS, s.posts);
    }

    static int seenNoRead(Context c) {
        return sp(c).getInt(K_SEEN_NOREAD, -1);
    }

    static String notifiedMsgId(Context c) {
        return sp(c).getString(K_NOTIFIED_MSG, "");
    }

    static void setSeen(Context c, int noRead, String msgId) {
        String id = safe(msgId);
        // 页面每 30 秒同步一次，值通常一字没变；没变就不写（SharedPreferences 是整文件覆写）。
        SharedPreferences p = sp(c);
        if (p.getInt(K_SEEN_NOREAD, -1) == noRead && safe(p.getString(K_NOTIFIED_MSG, "")).equals(id)) {
            return;
        }
        p.edit().putInt(K_SEEN_NOREAD, noRead).putString(K_NOTIFIED_MSG, id).apply();
    }

    // ---------------- 逐条消息通知的持久记账（按稳定账号 + messageId） ----------------
    // 为什么要有它：通知用 tag 区分身份后，"同一条消息会不会被重复提醒"就不能再靠数字 id 覆写，
    // 必须有明确 tombstone。只有**成功提交**的消息才记；失败留着重试。A→B→A 切号也不该重发。
    private static final String K_MSG_SENT = "msg_sent_v1";

    /** 该账号下这条消息是否已经成功提交过通知。 */
    static boolean messageSent(Context c, String accountId, String mid) {
        String id = safe(mid);
        if (id.isEmpty()) return false;
        return sentMessageTags(c).contains(sentKey(accountId, id));
    }

    /** 记下"已成功提交"（同时保留 tag 供取消时按 tag 撤卡）。 */
    static void markMessageSent(Context c, String accountId, String mid) {
        String id = safe(mid);
        if (id.isEmpty()) return;
        String key = sentKey(accountId, id);
        SharedPreferences p = sp(c);
        String raw = p.getString(K_MSG_SENT, "");
        java.util.LinkedHashSet<String> kept = parseTags(raw);
        if (!kept.add(key)) return;
        while (kept.size() > MAX_SENT_MSGS) {
            java.util.Iterator<String> it = kept.iterator();
            it.next();
            it.remove();
        }
        p.edit().putString(K_MSG_SENT, joinTags(kept)).apply();
    }

    /** 已发过的消息键集合：形如 "<accountId>|<messageId>"，不随通知栏撤卡而清除。 */
    static java.util.Set<String> sentMessageTags(Context c) {
        return parseTags(sp(c).getString(K_MSG_SENT, ""));
    }

    /** 上限：只留最近这么多条，避免 SharedPreferences 无限增长（消息量不大，256 足够覆盖未读窗口）。 */
    private static final int MAX_SENT_MSGS = 256;

    private static String sentKey(String accountId, String mid) {
        return safe(accountId) + "|" + mid;
    }

    private static java.util.LinkedHashSet<String> parseTags(String raw) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String part : raw.split("\\n")) {
            String one = part.trim();
            if (!one.isEmpty()) out.add(one);
        }
        return out;
    }

    private static String joinTags(java.util.Set<String> tags) {
        StringBuilder sb = new StringBuilder();
        for (String tag : tags) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(tag);
        }
        return sb.toString();
    }

    static boolean fullNotified(Context c) {
        return sp(c).getBoolean(K_FULL_NOTIFIED, false);
    }

    static void setFullNotified(Context c, boolean on) {
        sp(c).edit().putBoolean(K_FULL_NOTIFIED, on).apply();
    }

    static boolean stopNotified(Context c) {
        return sp(c).getBoolean(K_STOP_NOTIFIED, false);
    }

    static void setStopNotified(Context c, boolean on) {
        sp(c).edit().putBoolean(K_STOP_NOTIFIED, on).apply();
    }

    /** 状态与坐垫入口分别隐藏，不改真实 seat 状态；未配置车辆默认仍展示。 */
    static String seatVisibilityFor(Context c, String vin) {
        synchronized (LOCK) {
            if (vin == null || vin.isEmpty()) return "off";
            String mode = seatHideModesVins(c).get(vin);
            return mode == null ? "off" : mode;
        }
    }

    static Runnable observeSeatVisibility(Context c, Runnable onChange) {
        SharedPreferences prefs = sp(c);
        SharedPreferences.OnSharedPreferenceChangeListener listener = (ignored, key) -> {
            if (key == null || K_SEAT_HIDE_MODES_VINS.equals(key) || K_HIDE_SEAT_STATUS_VINS.equals(key)) onChange.run();
        };
        prefs.registerOnSharedPreferenceChangeListener(listener);
        return () -> prefs.unregisterOnSharedPreferenceChangeListener(listener);
    }

    static boolean hideSeatStatusFor(Context c, String vin) {
        String mode = seatVisibilityFor(c, vin);
        return "status".equals(mode) || "all".equals(mode);
    }

    static boolean hideSeatCushionFor(Context c, String vin) {
        String mode = seatVisibilityFor(c, vin);
        return "cushion".equals(mode) || "all".equals(mode);
    }

    /** 原生设置只更新已确认车辆的一项；保留同一张表中的其它车辆偏好。 */
    static boolean setSeatVisibility(Context c, Session captured, String mode) {
        synchronized (LOCK) {
            if (receiptState(captured) != 1) return false;
            if (!"off".equals(mode) && !"status".equals(mode) && !"cushion".equals(mode) && !"all".equals(mode)) return false;
            java.util.Map<String, String> next = new java.util.TreeMap<>(seatHideModesVins(c));
            if ("off".equals(mode)) next.remove(captured.vin);
            else next.put(captured.vin, mode);
            return saveSeatHideModesVins(c, next, true);
        }
    }

    /** 新模式表严格收字符串；存在但脏的表不能用旧布尔表兜底而误改其它车辆。 */
    static boolean syncSeatHideModesVins(Context c, JSONObject values) {
        synchronized (LOCK) {
            return saveSeatHideModesVins(c, seatHideModesVins(values, false));
        }
    }

    /** 旧网页传完整布尔表：true 等同 all，false 等同 off；空表明确清除。 */
    static boolean syncHideSeatStatusVins(Context c, JSONObject values) {
        synchronized (LOCK) {
            return saveSeatHideModesVins(c, seatHideModesVins(values, true));
        }
    }

    private static boolean saveSeatHideModesVins(Context c, java.util.Map<String, String> next) {
        return saveSeatHideModesVins(c, next, false);
    }

    private static boolean saveSeatHideModesVins(Context c, java.util.Map<String, String> next, boolean durable) {
        if (next == null) return false;
        boolean changed = !next.equals(seatHideModesVins(c));
        // 即使效果相同，也把仅有旧表的安装迁成字符串表；有效空表要能阻止旧值复活。
        if (!durable && !changed && sp(c).contains(K_SEAT_HIDE_MODES_VINS)) return false;
        JSONObject saved = new JSONObject();
        try {
            for (java.util.Map.Entry<String, String> entry : next.entrySet()) {
                saved.put(entry.getKey(), entry.getValue());
            }
        } catch (Exception invalid) { return false; }
        AppLog.Scope scope = journalScope(c, snapshot(c), "native-store");
        SharedPreferences.Editor editor = sp(c).edit().putString(K_SEAT_HIDE_MODES_VINS, saved.toString());
        if (durable) {
            if (!editor.commit()) return false;
        } else editor.apply();
        if (changed) accepted(scope, "座桶状态显示", "隐藏车辆数=" + next.size());
        return durable || changed;
    }

    private static java.util.Map<String, String> seatHideModesVins(Context c) {
        try {
            java.util.Map<String, ?> all = sp(c).getAll();
            // 新键只按是否存在判断优先级，损坏也不能回退旧偏好。
            boolean legacy = !all.containsKey(K_SEAT_HIDE_MODES_VINS);
            Object saved = all.get(legacy ? K_HIDE_SEAT_STATUS_VINS : K_SEAT_HIDE_MODES_VINS);
            if (saved instanceof String) {
                java.util.Map<String, String> values = seatHideModesVins(new JSONObject((String) saved), legacy);
                if (values != null) return values;
            }
        } catch (Exception corrupt) { /* 损坏的显示偏好不能影响车况或控车。 */ }
        return java.util.Collections.emptyMap();
    }

    private static java.util.Map<String, String> seatHideModesVins(JSONObject values, boolean legacy) {
        if (values == null) return null;
        java.util.Map<String, String> modes = new java.util.TreeMap<>();
        for (java.util.Iterator<String> keys = values.keys(); keys.hasNext();) {
            String vin = keys.next();
            Object value = values.opt(vin);
            // VIN 不做 hash/trim 改写；一项格式不合法就拒绝整批，不能误清其它车辆的偏好。
            if (vin == null || vin.isEmpty() || !vin.equals(vin.trim())
                || "__proto__".equals(vin) || "prototype".equals(vin) || "constructor".equals(vin)) return null;
            String mode;
            if (legacy) {
                if (!(value instanceof Boolean)) return null;
                mode = Boolean.TRUE.equals(value) ? "all" : "off";
            } else {
                if (!(value instanceof String)) return null;
                mode = (String) value;
                if (!"off".equals(mode) && !"status".equals(mode)
                    && !"cushion".equals(mode) && !"all".equals(mode)) return null;
            }
            if (!"off".equals(mode)) modes.put(vin, mode);
        }
        return modes;
    }

    static boolean backgroundEnabled(Context c) {
        return sp(c).getBoolean(K_BG, true);
    }

    private static long backgroundGeneration;

    static long backgroundGeneration() {
        synchronized (LOCK) { return backgroundGeneration; }
    }

    static void setBackgroundEnabled(Context c, boolean on) {
        synchronized (LOCK) {
            // 与轮询最终写入/通知互斥；快速关开也不能让旧请求重新取得有效身份。
            boolean changed = backgroundEnabled(c) != on;
            AppLog.Scope scope = journalScope(c, snapshot(c), "native-store");
            if (changed) { backgroundGeneration++; MonitorIdentity.backgroundChanged(c, on); }
            sp(c).edit().putBoolean(K_BG, on).apply();
            if (changed) accepted(scope, "后台同步设置", "enabled=" + on);
        }
    }

    // ---------------- 小组件自定义（2026-10-20，按实例存储） ----------------
    //
    // 每个桌面小组件是**独立实例**（appWidgetId 区分）。以前这些配置是全局一份，
    // 于是「A 显示车 1、B 显示车 2」根本做不到 —— 改了谁都跟着变。
    // 现在按 id 存：key = widget_<字段>_<id>。没配过的字段回退到全局默认值，
    // 老版本留下的全局键依然能读到，不会因为升级配置全丢。

    private static String widgetKey(String field) {
        switch (field) {
            case "vin": return K_W_VIN;
            case "dark": return K_W_DARK;
            case "showName": return K_W_NAME;
            case "showTime": return K_W_TIME;
            case "timeMode": return K_W_TIME_MODE;
            case "tap": return K_W_TAP;
            case "mediumArt": case "largeArt": case "mediumControls": case "largeControls":
            case "statsHidden": case "accent": case "tripKm": case "reserveKm":
                return K_W_STUDIO + field;
            default: return "";
        }
    }

    private static Object widgetValue(SharedPreferences p, String field, int id, Object def) {
        String key = widgetKey(field);
        if (key.isEmpty()) return def;
        // 工作室新键从第一版起即为固定类型，避免预览反复复制整份车况偏好。
        if (key.startsWith(K_W_STUDIO)) {
            if (id > 0 && p.contains(key + "_" + id)) key += "_" + id;
            if (def instanceof Boolean) return p.getBoolean(key, (Boolean) def);
            if (def instanceof Integer) return p.getInt(key, (Integer) def);
            return p.getString(key, (String) def);
        }
        java.util.Map<String, ?> all = p.getAll();
        if (id > 0) {
            String instance = key + "_" + id;
            if (all.containsKey(instance)) return all.get(instance);
            // 兼容上一版把实例字段存成 camelCase/String 的配置，但新写入只用统一键和类型。
            String legacy = "widget_" + field + "_" + id;
            if (all.containsKey(legacy)) return all.get(legacy);
        }
        if (all.containsKey(key)) return all.get(key);
        return all.get("widget_" + field) == null ? def : all.get("widget_" + field);
    }

    private static String wGet(SharedPreferences p, String field, int id, String def) {
        return String.valueOf(widgetValue(p, field, id, def));
    }

    private static int wGetInt(SharedPreferences p, String field, int id, int def) {
        Object value = widgetValue(p, field, id, def);
        if (value instanceof Boolean) return (Boolean) value ? 1 : 0;
        if (value instanceof Number) return ((Number) value).intValue();
        return parseInt(String.valueOf(value), def);
    }

    private static boolean wGetBool(SharedPreferences p, String field, int id, boolean def) {
        Object value = widgetValue(p, field, id, def);
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number) return ((Number) value).intValue() != 0;
        String s = String.valueOf(value);
        if ("1".equals(s) || "true".equalsIgnoreCase(s)) return true;
        if ("0".equals(s) || "false".equalsIgnoreCase(s)) return false;
        return def;
    }

    static boolean widgetBound(Context c, int id) {
        if (id <= 0) return false;
        for (int bound : widgetIds(c)) if (bound == id) return true;
        return false;
    }

    /** 实例必须真的在桌面；拒绝旧弹层/伪造 id 写入已删除的控车绑定。 */
    static void setWidgetFor(Context c, int id, String field, String value) {
        synchronized (LOCK) {
            String key = widgetKey(field);
            if (key.isEmpty() || id < 0 || (id > 0 && !widgetBound(c, id))) return;
            if (id > 0) key += "_" + id;
            SharedPreferences p = sp(c);
            Object before;
            Object next;
            switch (field) {
                case "vin":
                    before = wGet(p, field, id, ""); next = safe(value);
                    break;
                case "accent":
                    before = wGet(p, field, id, "auto");
                    next = value;
                    break;
                case "mediumArt": case "largeArt": case "mediumControls": case "largeControls":
                    before = widgetToggle(c, id, field);
                    next = "1".equals(value);
                    break;
                case "showName": case "showTime": case "statsHidden":
                    before = wGetBool(p, field, id, !"statsHidden".equals(field));
                    next = "1".equals(value) || "true".equalsIgnoreCase(value);
                    break;
                default:
                    int fallback = "dark".equals(field) ? -1 : "reserveKm".equals(field) ? 10 : 0;
                    before = wGetInt(p, field, id, fallback); next = parseInt(value, fallback);
            }
            AppLog.Scope scope = journalScope(c, snapshot(c), "native-store");
            SharedPreferences.Editor e = p.edit();
            if (next instanceof String) e.putString(key, (String) next);
            else if (next instanceof Boolean) e.putBoolean(key, (Boolean) next);
            else e.putInt(key, (Integer) next);
            if ("vin".equals(field) && !before.equals(next)) MonitorIdentity.widgetConfigChanged(c, e::apply);
            else e.apply();
            if (!before.equals(next)) accepted(scope, "小组件设置", "widgetId=" + id + "；field=" + field
                + "；value=" + ("vin".equals(field) ? journalVehicle((String) next) : next));
        }
    }

    private static int parseInt(String v, int def) {
        try { return Integer.parseInt(String.valueOf(v).trim()); } catch (Exception e) { return def; }
    }

    /** 某实例指定的 VIN；空串 = 跟随当前车。 */
    static String widgetVin(Context c, int id) {
        return wGet(sp(c), "vin", id, "");
    }

    static void setWidgetVin(Context c, String vin) { setWidgetVin(c, 0, vin); }

    static void setWidgetVin(Context c, int id, String vin) {
        setWidgetFor(c, id, "vin", vin);
    }

    /** 某实例实际该读哪辆车：指定了就指定的，没指定就跟随当前车。 */
    static String widgetEffectiveVin(Context c, int id) {
        String w = widgetVin(c, id);
        return w.isEmpty() ? vin(c) : w;
    }

    /** 兼容旧调用（不区分实例）。 */
    static String widgetEffectiveVin(Context c) {
        return widgetEffectiveVin(c, 0);
    }

    /** -1 跟随系统、0 浅色、1 深色、2 半透明白、3 半透明黑；实例未覆盖时继承全局。 */
    static int widgetDark(Context c, int id) { return wGetInt(sp(c), "dark", id, -1); }
    static void setWidgetDark(Context c, int v) { setWidgetFor(c, 0, "dark", String.valueOf(v)); }

    static boolean widgetShowName(Context c, int id) { return wGetBool(sp(c), "showName", id, true); }
    static void setWidgetShowName(Context c, boolean on) { setWidgetFor(c, 0, "showName", on ? "1" : "0"); }

    static boolean widgetShowTime(Context c, int id) { return wGetBool(sp(c), "showTime", id, true); }
    static void setWidgetShowTime(Context c, boolean on) { setWidgetFor(c, 0, "showTime", on ? "1" : "0"); }

    /** 0 相对时间、1 绝对时间、2 不显示。 */
    static int widgetTimeMode(Context c, int id) { return wGetInt(sp(c), "timeMode", id, 0); }
    static void setWidgetTimeMode(Context c, int v) { setWidgetFor(c, 0, "timeMode", String.valueOf(v)); }

    /** 升级只读旧配置：实例覆盖优先于全局；同一层上独立开关优先于旧样式。 */
    static boolean widgetToggle(Context c, int id, String field) {
        SharedPreferences p = sp(c);
        String key = K_W_STUDIO + field;
        String suffix = "_" + id;
        if (id > 0 && p.contains(key + suffix)) return p.getBoolean(key + suffix, true);

        boolean large = field.startsWith("large");
        boolean art = field.endsWith("Art");
        String styleKey = K_W_STUDIO + (large ? "largeStyle" : "mediumStyle");
        String artKey = K_W_STUDIO + "showArt";
        boolean localStyle = id > 0 && p.contains(styleKey + suffix);
        boolean localArt = art && id > 0 && p.contains(artKey + suffix);
        if (!localStyle && !localArt && p.contains(key)) return p.getBoolean(key, true);

        String style = p.getString(localStyle ? styleKey + suffix : styleKey, "garage");
        if (!art) return "garage".equals(style) || "controls".equals(style);
        return p.getBoolean(localArt ? artKey + suffix : artKey, true)
            && ("garage".equals(style) || (large && "line".equals(style)));
    }
    static boolean widgetStatsHidden(Context c, int id) { return wGetBool(sp(c), "statsHidden", id, false); }
    static String widgetAccent(Context c, int id) { return wGet(sp(c), "accent", id, "auto"); }
    static int widgetTripKm(Context c, int id) { return wGetInt(sp(c), "tripKm", id, 0); }
    static int widgetReserveKm(Context c, int id) { return wGetInt(sp(c), "reserveKm", id, 10); }

    /** 只清配置覆盖；id=0 清全局，实例删除时也复用，绝不删除系统绑定。 */
    static void clearWidgetConfig(Context c, int id) {
        if (id < 0) return;
        synchronized (LOCK) {
            SharedPreferences p = sp(c);
            SharedPreferences.Editor e = p.edit();
            AppLog.Scope scope = journalScope(c, snapshot(c), "native-store");
            boolean changed = false;
            String suffix = id > 0 ? "_" + id : "";
            for (String f : new String[] { "vin", "dark", "showName", "showTime", "timeMode", "tap",
                    "mediumArt", "largeArt", "mediumControls", "largeControls",
                    "statsHidden", "accent", "tripKm", "reserveKm" }) {
                // 标准键和旧 camelCase 键必须一起移除，否则回读会重新捡起旧覆盖。
                changed |= p.contains(widgetKey(f) + suffix) || p.contains("widget_" + f + suffix);
                e.remove(widgetKey(f) + suffix).remove("widget_" + f + suffix);
            }
            for (String field : new String[] { "smallStyle", "mediumStyle", "largeStyle", "showArt" }) {
                changed |= p.contains(K_W_STUDIO + field + suffix) || p.contains("widget_" + field + suffix);
                e.remove(K_W_STUDIO + field + suffix).remove("widget_" + field + suffix);
            }
            for (String key : new String[] { K_W_STATS, K_W_STATS_4X2, K_W_STATS_2X2,
                    K_W_STATS_CHARGING, K_W_STATS_4X2_CHARGING, K_W_STATS_2X2_CHARGING }) {
                changed |= p.contains(key + suffix);
                e.remove(key + suffix);
            }
            MonitorIdentity.widgetConfigChanged(c, e::apply);
            if (changed) accepted(scope, "小组件恢复默认", "widgetId=" + id + "；仅移除本地配置覆盖");
        }
    }

    /** 桌面上所有小组件实例 id（设置界面按实例渲染用）。 */
    static int[] widgetIds(Context c) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            for (Class<? extends BaseWidget> cls : WidgetProviders.allClasses()) {
                int[] ids = m.getAppWidgetIds(new ComponentName(c, cls));
                if (ids == null) continue;
                for (int id : ids) if (!out.contains(id)) out.add(id);
            }
        } catch (Exception ignored) { }
        int[] arr = new int[out.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = out.get(i);
        return arr;
    }

    /** 当前所有小组件实例引用的 VIN（去重）—— Poller 要按这个集合轮询。 */
    static java.util.List<String> widgetVins(Context c) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String cur = vin(c);
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            for (Class<? extends BaseWidget> cls : WidgetProviders.allClasses()) {
                int[] ids = m.getAppWidgetIds(new ComponentName(c, cls));
                if (ids == null) continue;
                for (int id : ids) {
                    String v = widgetVin(c, id);
                    if (v.isEmpty()) v = cur;
                    if (!v.isEmpty() && !out.contains(v)) out.add(v);
                }
            }
        } catch (Exception ignored) { }
        if (out.isEmpty() && !cur.isEmpty()) out.add(cur);
        return out;
    }

    /** 各尺寸独立存储逗号分隔的指标 id；保留原有 4×4 和 4×2 的键名。 */
    private static final String K_W_STATS = "widget_stats_v1";

    /** 4×2 的两格单独存：4×4 存的是六格，混用同一个键会互相覆盖（长度都不同）。 */
    private static final String K_W_STATS_4X2 = "widget_stats_4x2_v1";
    private static final String K_W_STATS_2X2 = "widget_stats_2x2_v1";
    /** 充电状态的独立指标顺序。 */
    private static final String K_W_STATS_2X2_CHARGING = "widget_stats_2x2_charging_v1";
    private static final String K_W_STATS_CHARGING = "widget_stats_charging_v1";
    private static final String K_W_STATS_4X2_CHARGING = "widget_stats_4x2_charging_v1";

    private static String statsKey(String size, int id, boolean charging) {
        String base = switch (size) {
            case "2x2" -> charging ? K_W_STATS_2X2_CHARGING : K_W_STATS_2X2;
            case "4x2" -> charging ? K_W_STATS_4X2_CHARGING : K_W_STATS_4X2;
            case "4x4" -> charging ? K_W_STATS_CHARGING : K_W_STATS;
            default -> throw new IllegalArgumentException(size);
        };
        return id > 0 ? base + "_" + id : base;
    }

    static int statSlots(String size) {
        return switch (size) {
            case "2x2" -> WidgetStats.SLOTS_2X2;
            case "4x2" -> WidgetStats.SLOTS_4X2;
            case "4x4" -> WidgetStats.SLOTS;
            default -> 0;
        };
    }

    /** 4×4 六格（历史签名，等价于 widgetStats(c, id, "4x4", false)）。 */
    static java.util.List<String> widgetStats(Context c, int id) {
        return widgetStats(c, id, "4x4", false);
    }

    static java.util.List<String> widgetStats(Context c, int id, String size) {
        return widgetStats(c, id, size, false);
    }

    /**
     * 某个尺寸与状态（日常 / 充电）的指标顺序。
     *
     * 不按车图、车控或隐藏状态删减容量，恢复显示时应保留原有配置。
     */
    static java.util.List<String> widgetStats(Context c, int id, String size, boolean charging) {
        int slots = statSlots(size);
        java.util.List<String> out = new java.util.ArrayList<>();
        if (slots <= 0) return out;
        SharedPreferences p = sp(c);
        String raw = id > 0 ? p.getString(statsKey(size, id, charging), null) : null;
        if (raw == null) raw = p.getString(statsKey(size, 0, charging), null);
        if (raw != null) {
            for (String part : raw.split(",")) {
                String id2 = part.trim();
                if (!id2.isEmpty()) out.add(id2);
            }
        }
        java.util.List<String> resolved = new java.util.ArrayList<>();
        for (WidgetStats.Field field : WidgetStats.resolve(out, slots, charging)) resolved.add(field.id);
        return resolved;
    }

    /** 写入某实例的指标顺序；空列表 = 恢复默认（删键而不是存空串）。 */
    static boolean setWidgetStats(Context c, int id, java.util.List<String> ids) {
        return setWidgetStats(c, id, "4x4", false, ids);
    }

    static boolean setWidgetStats(Context c, int id, String size, java.util.List<String> ids) {
        return setWidgetStats(c, id, size, false, ids);
    }

    static boolean setWidgetStats(Context c, int id, String size, boolean charging, java.util.List<String> ids) {
        synchronized (LOCK) {
            if (id < 0 || (id > 0 && !widgetBound(c, id))) return false;
            int slots = statSlots(size);
            if (slots <= 0) return ids == null || ids.isEmpty();
            String key = statsKey(size, id, charging);
            if (ids != null && !ids.isEmpty()) {
                if (ids.size() != slots) return false;
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (String fieldId : ids) {
                    WidgetStats.Field field = WidgetStats.byId(fieldId);
                    if (field == null || field.retired || !seen.add(fieldId)) return false;
                }
            }
            SharedPreferences p = sp(c);
            String next = ids == null || ids.isEmpty() ? "" : String.join(",", ids);
            boolean changed = !p.getString(key, "").equals(next);
            AppLog.Scope scope = journalScope(c, snapshot(c), "native-store");
            SharedPreferences.Editor e = p.edit();
            if (next.isEmpty()) e.remove(key);
            else e.putString(key, next);
            boolean committed = e.commit();
            if (committed && changed) accepted(scope, "小组件指标顺序", "widgetId=" + id + "；size=" + size
                + "；charging=" + charging + "；fields=" + next + "；已确认本地提交");
            else if (!committed) journal(scope, "settings", "小组件指标顺序", "failed", "err",
                "widgetId=" + id + "；size=" + size + "；charging=" + charging + "；本地提交失败");
            return committed;
        }
    }

    /** 0 打开面板、1 只刷新。 */
    static int widgetTap(Context c, int id) { return wGetInt(sp(c), "tap", id, 0); }
    static void setWidgetTap(Context c, int v) { setWidgetFor(c, 0, "tap", String.valueOf(v)); }

    static boolean messagesEnabled(Context c) {
        return notifyOn(c, N_MESSAGE);
    }

    static boolean chargingEnabled(Context c) {
        return notifyOn(c, N_CHARGE_PROGRESS) || notifyOn(c, N_CHARGE_START)
            || notifyOn(c, N_CHARGE_FULL) || notifyOn(c, N_CHARGE_STOP);
    }

    static void setNotifications(Context c, boolean messages, boolean charging) {
        synchronized (LOCK) {
            SharedPreferences p = sp(c);
            boolean changed = p.getBoolean(K_MSG_ON, true) != messages || p.getBoolean(K_CHARGE_ON, true) != charging;
            AppLog.Scope scope = journalScope(c, snapshot(c), "native-store");
            p.edit().putBoolean(K_MSG_ON, messages).putBoolean(K_CHARGE_ON, charging).apply();
            if (changed) accepted(scope, "通知总设置", "messages=" + messages + "；charging=" + charging);
        }
    }

    /**
     * 某个通知分组是否开启。**默认值按"吵不吵"分**：纯状态/服务类默认开（关掉用户就看不到
     * 后台是否在跑），提醒类默认关（用户没主动要，不该打扰）。
     * 历史键（charging_on / messages_on / alert_*）优先：老用户设过的值继续生效。
     */
    static boolean notifyOn(Context c, String group) {
        if (group == null || group.isEmpty()) return true;
        SharedPreferences p = sp(c);
        String key = "notify_" + group;
        if (p.contains(key)) return p.getBoolean(key, true);
        // 没设过：从历史键推导默认，保证升级后行为不变
        switch (group) {
            case N_MESSAGE:
                return p.getBoolean(K_MSG_ON, true);
            case N_CHARGE_START:
            case N_CHARGE_PROGRESS:
            case N_CHARGE_FULL:
            case N_CHARGE_STOP:
                return p.getBoolean(K_CHARGE_ON, true);
            case N_LOW:
                return p.getBoolean(K_ALERT_LOW, false);
            case N_OFFLINE:
                return p.getBoolean(K_ALERT_OFFLINE, false);
            case N_TIRE:
                return p.getBoolean(K_ALERT_TIRE, false);
            default:
                return true;
        }
    }

    /** 全部分组 id（顺序就是界面上的顺序）：抓取/动作这类偶发通知排在提醒之后。 */
    static java.util.List<String> notifyGroupIds() {
        return java.util.Arrays.asList(
            N_SERVICE, N_MESSAGE, N_CHARGE_START, N_CHARGE_PROGRESS, N_CHARGE_FULL, N_CHARGE_STOP,
            N_TASK, N_LOW, N_OFFLINE, N_TIRE, N_AUTH, N_CAPTURE, N_ACTION);
    }

    static void setNotifyOn(Context c, String group, boolean on) {
        if (group == null || group.isEmpty()) return;
        synchronized (LOCK) {
            boolean changed = notifyOn(c, group) != on;
            AppLog.Scope scope = journalScope(c, snapshot(c), "native-store");
            sp(c).edit().putBoolean("notify_" + group, on).apply();
            if (changed) accepted(scope, "通知分组设置", "group=" + group + "；enabled=" + on);
        }
    }

    static boolean autoEnabled(Context c) {
        return sp(c).getBoolean(K_AUTO_ON, false);
    }

    static String autoTime(Context c) {
        String t = sp(c).getString(K_AUTO_TIME, "09:00");
        return validTime(t) ? t : "09:00";
    }

    static boolean autoRandomEnabled(Context c) {
        return sp(c).getBoolean(K_AUTO_RANDOM_ENABLED, false);
    }

    static int autoRandomRangeMinutes(Context c) {
        int range = sp(c).getInt(K_AUTO_RANDOM_RANGE_MINUTES, AUTO_RANDOM_RANGE_SHORT);
        return range == AUTO_RANDOM_RANGE_LONG ? range : AUTO_RANDOM_RANGE_SHORT;
    }

    static long autoRandomSeed(Context c) {
        return sp(c).getLong(K_AUTO_RANDOM_SEED, 0L);
    }

    /** 原始任务配置：空串代表执行时展开的日期默认，不能在保存/回读时固化某一天。 */
    static String autoContent(Context c) {
        return normalizeAutoContent(sp(c).getString(K_AUTO_CONTENT, ""));
    }

    static String normalizeAutoContent(String content) {
        String raw = safe(content);
        // 只迁移旧默认字面值；日期样例与任何其它非空自定义文案都原样保留。
        return "\u5f00\u5fc3\u7684\u4e00\u5929".equals(raw) ? "" : raw;
    }

    static boolean autoDelete(Context c) {
        return sp(c).getBoolean(K_AUTO_DELETE, true);
    }

    static int autoGap(Context c) {
        return Math.max(0, Math.min(60000, sp(c).getInt(K_AUTO_GAP, 2000)));
    }

    static final class AutoTaskSettings {
        final String content;
        final boolean delete;
        final int gap;
        /** 该账号参与哪一部分：签到与积分任务可分开关掉，两个都关等于这个账号不跑。 */
        final boolean sign;
        final boolean tasks;
        AutoTaskSettings(String content, boolean delete, int gap) {
            this(content, delete, gap, true, true);
        }
        AutoTaskSettings(String content, boolean delete, int gap, boolean sign, boolean tasks) {
            this.content = content; this.delete = delete; this.gap = gap;
            this.sign = sign; this.tasks = tasks;
        }
        boolean active() { return sign || tasks; }
    }

    static AutoTaskSettings autoTaskSettings(Context c, Session captured) {
        synchronized (LOCK) {
            if (!sameAccount(c, captured)) return null;
            return new AutoTaskSettings(autoContent(c), autoDelete(c), autoGap(c),
                sp(c).getBoolean(K_AUTO_SIGN, true), sp(c).getBoolean(K_AUTO_TASKS, true));
        }
    }

    /** 当前稳定账号 id（多账号下非 "single"；空库/老库是 "single"）。 */
    static String currentAccountId(Context c) {
        return sp(c).getString(K_ACCOUNT_ID, "single");
    }

    /**
     * 账号池里某条账号的槽位键：**当前账号**的值就在活动键上（切号时 save/restore 会搬），
     * 其它账号在切号时保存的那份 `account_<len>:<id>:<key>` 里。
     *
     * 后台逐账号跑时不能改当前会话的槽位——那是别的账号的每日记账，串了就会让 A 的发帖闸门
     * 挡住 B，或者把 A 的奖品挂到 B 头上（2026-10-25 多账号同类事故的教训）。
     */
    private static String accountSlot(SharedPreferences p, String accountId, String key) {
        String current = p.getString(K_ACCOUNT_ID, "single");
        return accountId == null || accountId.isEmpty() || accountId.equals(current)
            ? key : accountKey(accountId, key);
    }

    /** 指定账号的任务参数（后台跑非当前账号时用；页面没配过就是默认值）。 */
    static AutoTaskSettings autoTaskSettings(Context c, String accountId) {
        synchronized (LOCK) {
            SharedPreferences p = sp(c);
            String content = p.getString(accountSlot(p, accountId, K_AUTO_CONTENT), "");
            return new AutoTaskSettings(normalizeAutoContent(content),
                p.getBoolean(accountSlot(p, accountId, K_AUTO_DELETE), true),
                Math.max(0, Math.min(60000, p.getInt(accountSlot(p, accountId, K_AUTO_GAP), 2000))),
                p.getBoolean(accountSlot(p, accountId, K_AUTO_SIGN), true),
                p.getBoolean(accountSlot(p, accountId, K_AUTO_TASKS), true));
        }
    }

    private static void taskAccepted(AppLog.Scope scope, AutoTaskSettings old, AutoTaskSettings next) {
        if (old.content.equals(next.content) && old.delete == next.delete && old.gap == next.gap
            && old.sign == next.sign && old.tasks == next.tasks) return;
        accepted(scope, "账号任务设置", "postContentChanged=" + !old.content.equals(next.content)
            + "；postContentLength=" + next.content.length() + "；deleteAfterPost=" + next.delete
            + "；gapMs=" + next.gap + "；sign=" + next.sign + "；tasks=" + next.tasks);
    }

    /** 指定账号的自动范围（页面在账号标签页里读；缺键视为签到+任务）。 */
    static JSONObject autoScope(Context c, String accountId) {
        synchronized (LOCK) {
            SharedPreferences p = sp(c);
            JSONObject j = new JSONObject();
            try {
                j.put("accountId", accountId);
                j.put("sign", p.getBoolean(accountSlot(p, accountId, K_AUTO_SIGN), true));
                j.put("tasks", p.getBoolean(accountSlot(p, accountId, K_AUTO_TASKS), true));
            } catch (Exception ignored) { }
            return j;
        }
    }

    /** 只改某个账号的两个范围开关；其它键一律不采信（不能借这里改全局自动任务）。 */
    static boolean patchAutoScope(Context c, Session captured, AccountPool.Entry target, JSONObject patch) {
        synchronized (LOCK) {
            if (patch == null || target == null || !sameAccount(c, captured)
                || !target.id.equals(patch.opt("accountId"))) return false;
            AccountPool.Entry now = autoTaskTarget(c, patch.opt("accountId"));
            if (!target.sameCredential(now)) return false;
            SharedPreferences p = sp(c);
            AutoTaskSettings old = autoTaskSettings(c, target.id);
            AppLog.Scope scope = accountScope(c, target.id, target.label, "native-store");
            SharedPreferences.Editor e = p.edit();
            if (patch.opt("sign") instanceof Boolean) e.putBoolean(accountSlot(p, target.id, K_AUTO_SIGN), (Boolean) patch.opt("sign"));
            if (patch.opt("tasks") instanceof Boolean) e.putBoolean(accountSlot(p, target.id, K_AUTO_TASKS), (Boolean) patch.opt("tasks"));
            e.apply();
            taskAccepted(scope, old, autoTaskSettings(c, target.id));
            return true;
        }
    }

    /** 参数 patch 只能指向池中现存的合法稳定 id，不能用空/未知 id 回退到当前账号。 */
    static AccountPool.Entry autoTaskTarget(Context c, Object accountId) {
        if (!(accountId instanceof String)) return null;
        String id = (String) accountId;
        if (!id.matches("[A-Za-z0-9_-]{1,80}")) return null;
        return AccountPool.find(c, id);
    }

    /** 显式账号模式只改三键；排队期间切号、删号或目标换凭据后整份 patch 作废。 */
    static boolean patchAutoTaskParams(Context c, Session captured, AccountPool.Entry target, JSONObject task) {
        synchronized (LOCK) {
            if (task == null || target == null || !sameAccount(c, captured)
                || !target.id.equals(task.opt("accountId"))) return false;
            AccountPool.Entry now = autoTaskTarget(c, task.opt("accountId"));
            if (!target.sameCredential(now)) return false;
            SharedPreferences p = sp(c);
            AutoTaskSettings old = autoTaskSettings(c, target.id);
            AppLog.Scope scope = accountScope(c, target.id, target.label, "native-store");
            SharedPreferences.Editor e = p.edit();
            patchTask(e, task, accountSlot(p, target.id, K_AUTO_CONTENT),
                accountSlot(p, target.id, K_AUTO_DELETE), accountSlot(p, target.id, K_AUTO_GAP));
            e.apply();
            taskAccepted(scope, old, autoTaskSettings(c, target.id));
            return true;
        }
    }

    /** 指定账号今天是否已经跑过发帖流水线（账号池跑批用，不碰当前账号的记账）。 */
    static boolean autoPostedOn(Context c, String accountId, String day) {
        String saved = sp(c).getString(accountSlot(sp(c), accountId, K_AUTO_POST_DATE), "");
        return saved != null && !saved.isEmpty() && saved.equals(day);
    }

    static void setAutoPostDate(Context c, String accountId, String day) {
        String key = accountSlot(sp(c), accountId, K_AUTO_POST_DATE);
        sp(c).edit().putString(key, day == null ? "" : day).apply();
    }

    /** 账号池跑批的奖品记账：写进该账号自己的槽，切到它时 pendingPrize 照常读得到。 */
    static void setPrize(Context c, String accountId, String name, int integral, String type, String day) {
        SharedPreferences p = sp(c);
        p.edit()
            .putString(accountSlot(p, accountId, K_PRIZE_NAME), safe(name))
            .putInt(accountSlot(p, accountId, K_PRIZE_INTEGRAL), Math.max(-1, integral))
            .putString(accountSlot(p, accountId, K_PRIZE_TYPE), safe(type))
            .putString(accountSlot(p, accountId, K_PRIZE_DAY), safe(day))
            .putBoolean(accountSlot(p, accountId, K_PRIZE_CELEBRATED), false)
            .apply();
    }

    static String prizeType(Context c, String accountId) {
        SharedPreferences p = sp(c);
        return safe(p.getString(accountSlot(p, accountId, K_PRIZE_TYPE), ""));
    }

    static void setPrizeClaimed(Context c, String accountId, String day) {
        SharedPreferences p = sp(c);
        p.edit().putString(accountSlot(p, accountId, K_PRIZE_DAY), safe(day)).apply();
    }

    static boolean prizeOn(Context c, String accountId, String day) {
        SharedPreferences p = sp(c);
        String saved = safe(p.getString(accountSlot(p, accountId, K_PRIZE_DAY), ""));
        return !saved.isEmpty() && saved.equals(safe(day));
    }

    /** 后台每日任务是否还有可跑对象：当前会话能签到，或账号池里有参与账号。 */
    static boolean autoTaskRunnable(Context c) {
        return snapshot(c).signinReady() || !AccountPool.participants(c).isEmpty();
    }

    /** 参与后台每日任务的账号（页面账号池里有效、未被排除的），读不到就是空列表。 */
    static List<AccountPool.Entry> autoTaskPool(Context c) {
        List<AccountPool.Entry> entries = new ArrayList<>(AccountPool.participants(c));
        entries.removeIf(entry -> !CouiAccountRetention.accountAllowed(c, entry.id, entry.token, entry.uid));
        return entries;
    }

    /** 跑批期间核对某账号仍在池里、凭据没变；返回 null = 账号被删/换 token/退出参与。 */
    static AccountPool.Entry autoTaskPoolEntry(Context c, String accountId) {
        AccountPool.Entry entry = AccountPool.find(c, accountId);
        return entry != null && CouiAccountRetention.accountAllowed(c, entry.id, entry.token, entry.uid) ? entry : null;
    }

    /**
     * 已提交过的「每日任务」通知 id（逗号分隔）。撤掉旧结果卡要用它：
     * 账号被删/退出参与后，它那张旧通知不能一直挂在通知栏里。
     * 不用 NotificationManager.getActiveNotifications 查系统：那还要处理渠道/权限差异，
     * 而这份清单本来就是我们自己发过的，记一句比问系统更准、也更好测。
     */
    static String taskIds(Context c) {
        return sp(c).getString(K_TASK_IDS, "");
    }

    static void setTaskIds(Context c, String ids) {
        sp(c).edit().putString(K_TASK_IDS, ids == null ? "" : ids).apply();
    }

    static long autoLastAt(Context c) {        return sp(c).getLong(K_AUTO_LAST_AT, 0L);
    }

    static String autoLastResult(Context c) {
        return sp(c).getString(K_AUTO_LAST_RESULT, "");
    }

    static void setAuto(Context c, boolean on, String time, boolean randomEnabled, int randomRangeMinutes, String content,
                        boolean delete, int gap, String lastResult) {
        synchronized (LOCK) {
            AutoTaskSettings old = autoTaskSettings(c, snapshot(c).accountId);
            String savedTime = validTime(time) ? time : "09:00";
            int savedRange = randomRangeMinutes == AUTO_RANDOM_RANGE_LONG ? AUTO_RANDOM_RANGE_LONG : AUTO_RANDOM_RANGE_SHORT;
            boolean changed = autoEnabled(c) != on || !autoTime(c).equals(savedTime)
                || autoRandomEnabled(c) != randomEnabled || autoRandomRangeMinutes(c) != savedRange;
            AppLog.Scope scope = journalScope(c, snapshot(c), "native-store");
            if (autoEnabled(c) && !on) AutoTaskScheduler.cancel(c);
            SharedPreferences prefs = sp(c);
            SharedPreferences.Editor edit = prefs.edit()
                .putBoolean(K_AUTO_ON, on)
                .putString(K_AUTO_TIME, savedTime)
                .putBoolean(K_AUTO_RANDOM_ENABLED, randomEnabled)
                .putInt(K_AUTO_RANDOM_RANGE_MINUTES, savedRange)
                .putString(K_AUTO_CONTENT, normalizeAutoContent(content))
                .putBoolean(K_AUTO_DELETE, delete)
                .putInt(K_AUTO_GAP, Math.max(0, Math.min(60000, gap)))
                .putString(K_AUTO_LAST_RESULT, safe(lastResult));
            if (randomEnabled && !prefs.contains(K_AUTO_RANDOM_SEED)) {
                edit.putLong(K_AUTO_RANDOM_SEED, java.util.concurrent.ThreadLocalRandom.current().nextLong());
            }
            edit.apply();
            if (changed) accepted(scope, "自动任务计划", "enabled=" + on + "；time=" + savedTime
                + "；randomRangeMinutes=" + (randomEnabled ? savedRange : 0));
            taskAccepted(scope, old, autoTaskSettings(c, snapshot(c).accountId));
        }
    }

    static void setAutoResult(Context c, long at, String result) {
        sp(c).edit().putLong(K_AUTO_LAST_AT, at).putString(K_AUTO_LAST_RESULT, safe(result)).apply();
    }

    /** 当天自动任务的连续失败次数：失败按 20 分钟退避重试，最多 3 次再排到明天。 */
    static int autoTry(Context c) {
        return sp(c).getInt(K_AUTO_TRY, 0);
    }

    static void setAutoTry(Context c, int n) {
        sp(c).edit().putInt(K_AUTO_TRY, Math.max(0, n)).apply();
    }

    /**
     * 今天这轮自动任务是否已跑到收尾（设备本地日期，见 {@link #K_AUTO_RUN_DAY}）。
     * 是「跑到收尾」不是「跑成了」：失败重试还在当天的尝试链上，不算收尾；
     * 进程中途被杀走不到收尾，留不下记录，下次启动入口才会判漏跑并补上。
     */
    static boolean autoRanOn(Context c, String day) {
        String saved = sp(c).getString(K_AUTO_RUN_DAY, "");
        return day != null && !day.isEmpty() && day.equals(saved);
    }

    static void setAutoRunDay(Context c, String day) {
        sp(c).edit().putString(K_AUTO_RUN_DAY, day == null ? "" : day).apply();
    }

    /** 今天是否已经跑过发帖流水线（yyyy-MM-dd 相等即视为跑过）。 */
    static boolean autoPostedOn(Context c, String day) {
        String saved = sp(c).getString(K_AUTO_POST_DATE, "");
        return saved != null && !saved.isEmpty() && saved.equals(day);
    }

    /**
     * 记账：这次发帖流水线已经跑过（**无论成功与否都记**）。
     * 为什么失败也记：重试时再发一条等于"一次抖动发两条"，而点赞/分享的目标可以沿用上一条；
     * 失败的信息照常写在 autoLastResult 里给用户看，不必靠"再发一次"来弥补。
     */
    static void setAutoPostDate(Context c, String day) {
        sp(c).edit().putString(K_AUTO_POST_DATE, day == null ? "" : day).apply();
    }

    // ---------------- 连签盲盒（2026-10-22）----------------

    /** 存一条新抽到的奖品。清掉 celebrated：新奖品必须再庆祝一次。 */
    static void setPrize(Context c, String name, int integral, String type, String day) {
        sp(c).edit()
            .putString(K_PRIZE_NAME, safe(name))
            .putInt(K_PRIZE_INTEGRAL, Math.max(-1, integral))
            .putString(K_PRIZE_TYPE, safe(type))
            .putString(K_PRIZE_DAY, safe(day))
            .putBoolean(K_PRIZE_CELEBRATED, false)
            .apply();
    }

    /** 页面弹完庆祝后置位；之后启动不再重复弹。 */
    static void setPrizeCelebrated(Context c) {
        sp(c).edit().putBoolean(K_PRIZE_CELEBRATED, true).apply();
    }

    /** 没庆祝过的奖品 JSON；没有就返回 "{}"。 */
    static String pendingPrizeJson(Context c) {
        SharedPreferences p = sp(c);
        String name = safe(p.getString(K_PRIZE_NAME, ""));
        if (name.isEmpty() || p.getBoolean(K_PRIZE_CELEBRATED, false)) return "{}";
        JSONObject j = new JSONObject();
        try {
            j.put("name", name);
            int integral = p.getInt(K_PRIZE_INTEGRAL, -1);
            j.put("integral", integral >= 0 ? integral : JSONObject.NULL);
            j.put("type", safe(p.getString(K_PRIZE_TYPE, "")));
            j.put("day", safe(p.getString(K_PRIZE_DAY, "")));
        } catch (Exception ignored) {
        }
        return j.toString();
    }

    /** 今天是否已经抽过（避免同一天重复打写接口）。 */
    static boolean prizeOn(Context c, String day) {
        String saved = safe(sp(c).getString(K_PRIZE_DAY, ""));
        return !saved.isEmpty() && saved.equals(safe(day));
    }

    // ⚠️ 这三项**必须走 notifyOn**（2026-10-26 修）：界面上的「低电量/离线/胎压」开关在
    // 「消息通知设置」里，写的是 notify_low / notify_offline / notify_tire 这三个分组键，
    // 而这里原来只读老的 alert_low / alert_offline / alert_tire——用户在界面上打开，
    // Alerts 那边永远读到 false，等于开关是假的（三个提醒一个都不会响）。
    // notifyOn 内部对这三组正好把老键当默认值，所以升级前的设置照样生效，不需要迁移。
    static boolean alertLow(Context c) {
        return notifyOn(c, N_LOW);
    }

    static boolean alertOffline(Context c) {
        return notifyOn(c, N_OFFLINE);
    }

    static boolean alertTire(Context c) {
        return notifyOn(c, N_TIRE);
    }

    /** 一次写三类提醒（自动任务设置那份 JSON 带的）；写的就是通知分组键，单一来源。
     *  一次 apply 写完三键，别调三次 setNotifyOn（那是三次 SharedPreferences 提交）。 */
    static void setAlerts(Context c, boolean low, boolean offline, boolean tire) {
        synchronized (LOCK) {
            boolean changed = alertLow(c) != low || alertOffline(c) != offline || alertTire(c) != tire;
            AppLog.Scope scope = journalScope(c, snapshot(c), "native-store");
            sp(c).edit()
                .putBoolean("notify_" + N_LOW, low)
                .putBoolean("notify_" + N_OFFLINE, offline)
                .putBoolean("notify_" + N_TIRE, tire)
                .apply();
            if (changed) accepted(scope, "车辆提醒设置", "low=" + low + "；offline=" + offline + "；tire=" + tire);
        }
    }

    static boolean lowNotified(Context c) {
        return sp(c).getBoolean(K_LOW_NOTIFIED, false);
    }

    static void setLowNotified(Context c, boolean v) {
        sp(c).edit().putBoolean(K_LOW_NOTIFIED, v).apply();
    }

    static boolean tireNotified(Context c) {
        return sp(c).getBoolean(K_TIRE_NOTIFIED, false);
    }

    static void setTireNotified(Context c, boolean v) {
        sp(c).edit().putBoolean(K_TIRE_NOTIFIED, v).apply();
    }

    static String autoJson(Context c) {
        JSONObject j = new JSONObject();
        try {
            j.put("enabled", autoEnabled(c));
            j.put("time", autoTime(c));
            j.put("postContent", autoContent(c));
            j.put("deleteAfterPost", autoDelete(c));
            j.put("gapMs", autoGap(c));
            j.put("lastAt", autoLastAt(c));
            j.put("lastResult", autoLastResult(c));
            j.put("alertsLow", alertLow(c));
            j.put("alertsOffline", alertOffline(c));
            j.put("alertsTire", alertTire(c));
        } catch (Exception ignored) {
        }
        return j.toString();
    }

    static String shortcutSecret(Context c) {
        synchronized (LOCK) {
            return shortcutSecretLocked(c);
        }
    }

    private static String shortcutSecretLocked(Context c) {
        SharedPreferences p = sp(c);
        String s = p.getString(K_SECRET, "");
        if (s.length() >= 32) return s;
        byte[] b = new byte[20];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(40);
        for (byte x : b) sb.append(String.format("%02x", x));
        s = sb.toString();
        p.edit().putString(K_SECRET, s).apply();
        return s;
    }

    static boolean validTime(String t) {
        if (t == null) return false;
        String[] a = t.split(":");
        if (a.length != 2) return false;
        try {
            int h = Integer.parseInt(a[0]);
            int m = Integer.parseInt(a[1]);
            return h >= 0 && h < 24 && m >= 0 && m < 60;
        } catch (Exception e) {
            return false;
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
