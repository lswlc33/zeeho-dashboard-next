package io.github.lswlc33.zeehowebnext;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/**
 * 4×4 小组件底部六个统计格的**指标常量表**。
 *
 * 为什么要这张表：六个格子原来在布局里是硬编码的（w_today / w_last / w_duration /
 * w_front / w_rear / w_integral），每格三个 TextView（标签、数值、单位）写死各自的 id
 * 和文案。想换一格显示什么就得改布局 + 改 binder + 改测试三处，而且没法让用户自己排。
 *
 * 现在把"格子里能显示什么"抽象成数据：每个指标有稳定 id、标题、单位、取值方式、可用性判据。
 * binder 按用户配置的顺序逐格取指标填进去，布局里只剩六个通用槽位（slot0..slot5，
 * 每槽 label/value/unit 三个 id）。加一个新指标 = 往 ALL 里加一条，三处都不用改。
 *
 * **id 是持久化契约**：用户配置里存的是这些字符串，不能改名（改名等于用户的配置失效，
 * 会静默回落成默认顺序）。要下线某个指标就保留 id、把它从 ALL 里标记为 retired，
 * 让配置里出现它时被跳过。
 */
final class WidgetStats {

    /** 6 格就是 4×4 统计区的容量：三列 × 两行。 */
    static final int SLOTS = 6;

    /** 4×2 中间列只有两行，所以能配两个位置（2026-10-29 用户要求 4×2 也能自定义）。 */
    static final int SLOTS_4X2 = 2;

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
     * 全部可选指标（顺序就是设置面板里的默认展示顺序，也是 DEFAULT 的来源）。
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

    /** 默认顺序 = 六个默认格，与 0.9x 时代的硬编码排版逐格一致。 */
    static List<String> defaults() {
        return defaults(SLOTS);
    }

    /**
     * 某容量的默认顺序。
     *
     * 4×4（6 格）默认就是最初那六项，老用户升级后排版不变。
     * 4×2（2 格）默认沿用 2026-10 之前硬编码的两行：今日骑行 + 胎压（无胎压车型自动让位总里程），
     * 所以升级到我这一版，桌面上的 4×2 看起来还是原来那两块数据。
     */
    static List<String> defaults(int slots) {
        return defaults(slots, false);
    }

    /** 按尺寸与状态（日常 / 充电）返回默认指标顺序。 */
    static List<String> defaults(int slots, boolean charging) {
        List<String> out = new ArrayList<>();
        if (charging) {
            if (slots == SLOTS_4X2) {
                out.add(POWER.id);
                out.add(FULL_MIN.id);
                return out;
            }
            out.add(POWER.id);
            out.add(CURRENT.id);
            out.add(BATTERY_TEMP.id);
            out.add(CHARGED.id);
            out.add(FULL_AT.id);
            out.add(FULL_MIN.id);
            return out;
        }
        if (slots == SLOTS_4X2) {
            out.add(MONTH_MILE.id);
            out.add(MONTH_DURATION.id);
            return out;
        }
        out.add(INTEGRAL.id);
        out.add(TOTAL.id);
        out.add(LAST.id);
        out.add(MONTH_MILE.id);
        out.add(MONTH_DAYS.id);
        out.add(MONTH_DURATION.id);
        return out;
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
        List<Field> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        if (configured != null) for (String rawId : configured) {
            String id = "range".equals(rawId) ? REMAINING.id : rawId;
            Field f = byId(id);
            if (f == null || f.retired || !seen.add(f.id)) continue;
            out.add(f);
            if (out.size() == want) return out;
        }
        for (String id : defaults(want, charging)) {
            if (out.size() == want) break;
            Field f = byId(id);
            if (f == null || f.retired || !seen.add(f.id)) continue;
            out.add(f);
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
