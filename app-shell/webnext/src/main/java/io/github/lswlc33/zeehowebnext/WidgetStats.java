package io.github.lswlc33.zeehowebnext;

import android.content.Context;

import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioPolicy;

import java.util.ArrayList;
import java.util.List;

/**
 * Android 指标 id → 原生标签与渲染字段。持久化 id 不改名；已退役项保留用于识别旧配置。
 * 跨端工作室统一决定 Android 默认顺序、兼容映射、过滤与补位。
 */
final class WidgetStats {

    /** 6 格就是 4×4 统计区的容量：三列 × 两行。 */
    static final int SLOTS = 6;

    /** 4×2 中间列只有两行，所以能配两个位置（2026-10-29 用户要求 4×2 也能自定义）。 */
    static final int SLOTS_4X2 = 2;
    static final int SLOTS_2X2 = 1;

    /** 一个可放进统计格的指标。 */
    static final class Field {
        /** 持久化 id（写进用户配置，不可改名）。 */
        final String id;
        /** 标签文案资源（`%s` 由 title() 填充）。 */
        final int labelRes;
        /** 是否已下线：配置里出现也跳过（占位不算数）。 */
        final boolean retired;

        Field(String id, int labelRes) {
            this(id, labelRes, false);
        }

        Field(String id, int labelRes, boolean retired) {
            this.id = id;
            this.labelRes = labelRes;
            this.retired = retired;
        }

        String title(Context c) {
            return c.getString(labelRes);
        }
    }

    /**
     * Android 原生指标表（含已退役项）。
     *
     * 取舍标准：只用 Status 里**已经算好**的字段，不新增网络请求——小组件每轮都可能重绘，
     * 为了一格新指标去多打一个接口不划算。想加需要新接口的指标，先在 Poller 里补字段。
     */
    static final List<Field> ALL = new ArrayList<>();

    // ---- 六个默认格（顺序照旧，升级用户看到的排版不变）----
    static final Field TODAY = add("today", R.string.widget_today_ride);
    static final Field LAST = add("last", R.string.widget_last_ride);
    static final Field DURATION = add("duration", R.string.widget_duration_label);
    static final Field TIRE_FRONT = add("tireFront", R.string.widget_front_tire_label);
    static final Field TIRE_REAR = add("tireRear", R.string.widget_rear_tire_label);
    // 前后胎压合成一格（「2.4 / 1.9」）。4×2 中间列原来就是这种合并写法，
    // 抽象成指标之后 4×2 的默认配置才有对应的 id 可以存，4×4 也能选它省一格。
    static final Field TIRE_PAIR = add("tirePair", R.string.widget_tire_today);
    static final Field INTEGRAL = add("integral", R.string.widget_integral);
    // ---- 额外可选（都是 Status 里现成的值）----
    static final Field TOTAL = add("total", R.string.widget_total_mile_label);
    static final Field VOLTAGE = add("voltage", R.string.widget_voltage_label);
    static final Field POWER = add("power", R.string.widget_power_label);
    static final Field SOC = add("soc", R.string.widget_soc_label);
    static final Field ONLINE = add("online", R.string.widget_online, true);
    // ---- 第二批可选（2026-10-31 用户："可选的数据太少了"）----
    // 全部来自 Status 已算好的字段，不新增网络请求。
    static final Field CURRENT = add("current", R.string.widget_current_label);
    static final Field CHARGE_STATE = add("chargeState", R.string.widget_charge_state_label);
    static final Field FULL_AT = add("fullAt", R.string.widget_full_at_label);
    static final Field CHARGED = add("charged", R.string.widget_charged_label);
    static final Field LOCK = add("lock", R.string.widget_lock_label, true);
    static final Field SEAT = add("seat", R.string.widget_seat_label, true);
    static final Field UNREAD = add("unread", R.string.widget_unread_label, true);
    static final Field TIRE_TEMP_F = add("tireTempFront", R.string.widget_tire_temp_front_label);
    static final Field TIRE_TEMP_R = add("tireTempRear", R.string.widget_tire_temp_rear_label);
    static final Field UPDATED = add("updated", R.string.widget_updated_label, true);
    // ---- 第三批：仪表续航与预估剩余合并为「剩余里程」（remaining，遵循电池设置中的续航来源）。
    static final Field RANGE = add("range", R.string.widget_range_label, true);
    static final Field BATTERY_TEMP = add("batteryTemp", R.string.widget_battery_temp_label);
    static final Field SOH = add("soh", R.string.widget_battery_soh_label, true);
    static final Field CHARGE_COUNT = add("chargeCount", R.string.widget_charge_count_label);
    static final Field CHARGE_DAYS = add("chargeDays", R.string.widget_charge_days_label);
    static final Field CHARGE_KM = add("chargeKm", R.string.widget_charge_km_label);
    static final Field CHARGE_USED = add("chargeUsed", R.string.widget_charge_used_label);
    static final Field PER_10 = add("per10", R.string.widget_per_10_label);
    static final Field REMAINING = add("remaining", R.string.widget_remaining_label);
    static final Field PER_AH = add("perAh", R.string.widget_per_ah_label);
    // ---- 第四批（2026-12-13）：双状态（日常/充电）与新增骑行/胎温/账号指标 ----
    static final Field FULL_MIN = add("fullMin", R.string.widget_full_min_label);
    static final Field MONTH_MILE = add("monthMile", R.string.widget_month_mile_label);
    static final Field MONTH_DAYS = add("monthDays", R.string.widget_month_days_label);
    static final Field MONTH_DURATION = add("monthDuration", R.string.widget_month_duration_label);
    static final Field MAX_SPEED = add("maxSpeed", R.string.widget_max_speed_label);
    static final Field AVG_SPEED = add("avgSpeed", R.string.widget_avg_speed_label);
    static final Field TIRE_TEMP_PAIR = add("tireTempPair", R.string.widget_tire_temp_pair_label);
    static final Field FANS = add("fans", R.string.widget_fans_label);
    static final Field FOLLOWS = add("follows", R.string.widget_follows_label);
    static final Field CARBON = add("carbon", R.string.widget_carbon_label);
    static final Field POSTS = add("posts", R.string.widget_posts_label);

    private static Field add(String id, int labelRes) {
        Field f = new Field(id, labelRes);
        ALL.add(f);
        return f;
    }

    /** retired 版本：字段保留在 ALL 里（老配置兼容跳过），但不再出现在可选列表。 */
    private static Field add(String id, int labelRes, boolean retired) {
        Field f = new Field(id, labelRes, retired);
        ALL.add(f);
        return f;
    }

    private WidgetStats() {
    }

    /** 默认读取 4×4 的六格。 */
    static List<String> defaults() {
        return defaults(SLOTS);
    }

    /** 某容量的日常指标。 */
    static List<String> defaults(int slots) {
        return defaults(slots, false);
    }

    /** 按尺寸与状态（日常 / 充电）返回默认指标顺序。 */
    static List<String> defaults(int slots, boolean charging) {
        return WidgetStudioPolicy.INSTANCE.androidDefaults(slots, charging);
    }

    static Field byId(String id) {
        for (Field f : ALL) if (f.id.equals(id)) return f;
        return null;
    }

    /**
     * 把用户配置规整成**恰好 slots 个**可绘制指标。
     *
     * 规则：
     *  · 兼容映射：旧配置中的 "range" 自动映射为合并后的 "remaining"；
     *  · 未知 id / 已下线 id 直接丢弃（配置跨版本降级不报错）；
     *  · 重复 id 只保留第一次出现（同一个数字印两遍没意义）；
     *  · 不足 slots 个时用对应状态的默认顺序补齐。
     */
    static List<Field> resolve(List<String> configured) {
        return resolve(configured, SLOTS, false);
    }

    static List<Field> resolve(List<String> configured, int slots) {
        return resolve(configured, slots, false);
    }

    static List<Field> resolve(List<String> configured, int slots, boolean charging) {
        int want = slots > 0 ? slots : SLOTS;
        List<Field> out = new ArrayList<>(want);
        for (String id : WidgetStudioPolicy.INSTANCE.androidFields(configured, want, charging)) {
            out.add(byId(id));
        }
        return out;
    }

    /** 配置是否等价于默认顺序（界面用来说明"当前是默认排版"）。 */
    static boolean isDefault(List<String> configured) {
        return isDefault(configured, SLOTS, false);
    }

    static boolean isDefault(List<String> configured, int slots) {
        return isDefault(configured, slots, false);
    }

    static boolean isDefault(List<String> configured, int slots, boolean charging) {
        if (configured == null) return true;
        List<String> want = defaults(slots > 0 ? slots : SLOTS, charging);
        if (configured.size() != want.size()) return false;
        for (int i = 0; i < want.size(); i++) if (!want.get(i).equals(configured.get(i))) return false;
        return true;
    }
}
