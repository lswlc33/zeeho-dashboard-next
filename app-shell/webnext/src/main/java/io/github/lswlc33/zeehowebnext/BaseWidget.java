package io.github.lswlc33.zeehowebnext;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;

import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioLayout;
import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioPolicy;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 四个固定尺寸微件共用绘制；主题按实例配置，预览与桌面共享纯绘制路径。 */
abstract class BaseWidget extends AppWidgetProvider {

    static final String ACTION_REFRESH = "io.github.lswlc33.zeehowebnext.WIDGET_REFRESH";

    /**
     * 这个实例该用深色还是浅色。
     *
     * 以前是抽象的、由 8 个 provider 各自写死（黑版返回 true、白版 false）。
     * 现在只有 4 个 provider，深浅改由**设置**决定：widgetDark(id) 为 -1 时跟随系统。
     */
    static boolean darkFor(Context c, int id) {
        int pref = NativeStore.widgetDark(c, id);
        if (pref >= 0) return pref == 1 || pref == 3;
        return (c.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /** provider 的标称档：第一次绘制 / 旧桌面拿不到实际格子数时用。 */
    abstract WidgetTheme.Size nominal();

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        NativeStore.journal(NativeStore.journalScope(c, NativeStore.snapshot(c), "widget"), "background",
            "小组件系统更新", "local_update", "info", "provider=" + getClass().getSimpleName()
                + "；instances=" + (ids == null ? 0 : ids.length) + "；只读取本地快照，不发起网络");
        for (int id : ids) bind(c, m, id, darkFor(c, id), nominal());
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle newOptions) {
        NativeStore.journal(NativeStore.journalScope(c, NativeStore.snapshot(c), "widget"), "background",
            "小组件尺寸变化", "options_changed", "info", "widgetId=" + id + "；本地重绘");
        bind(c, m, id, darkFor(c, id), nominal());
    }

    @Override
    public void onDeleted(Context c, int[] ids) {
        NativeStore.journal(NativeStore.journalScope(c, NativeStore.snapshot(c), "widget"), "action",
            "移除小组件", "deleted", "info", "widgetIds=" + Arrays.toString(ids));
        // 小组件被删掉：把它的独立配置也清掉，否则这些键会一直留着（id 不复用，纯泄漏）。
        if (ids != null) {
            MonitorIdentity.widgetsDeleted(c, ids);
            for (int id : ids) NativeStore.clearWidgetConfig(c, id);
        }
        super.onDeleted(c, ids);
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        // WIDGET_REFRESH 已改由不导出的 WidgetRefreshReceiver 处理；这里不再接这个 action，
        // 否则第三方仍可显式发广播给 exported 的 widget receiver。
        super.onReceive(c, intent);
    }

    /** 按 provider 类把它的全部实例刷一遍（WidgetProviders 走这里）。 */
    static void updateProvider(Context c, AppWidgetManager m, Class<? extends BaseWidget> cls) {
        BaseWidget probe = newInstance(cls);
        if (probe == null) return;
        try {
            int[] ids = m.getAppWidgetIds(new ComponentName(c, cls));
            for (int id : ids) bind(c, m, id, darkFor(c, id), probe.nominal());
        } catch (Exception ignored) {
        }
    }

    static boolean anyBound(Context c, AppWidgetManager m, Class<? extends BaseWidget> cls) {
        try {
            int[] ids = m.getAppWidgetIds(new ComponentName(c, cls));
            return ids != null && ids.length > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static BaseWidget newInstance(Class<? extends BaseWidget> cls) {
        try {
            return cls.getDeclaredConstructor().newInstance();
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- 绘制 ----------------

    static void bind(Context c, AppWidgetManager m, int id, boolean dark, WidgetTheme.Size nominal) {
        // The vehicle API is the primary source for a finish time.  When it omits
        // that field, use the same recent battery-history estimator as the app.
        // Compute this outside NativeStore.LOCK: a cold widget process may ask
        // BatteryHistory to warm its in-memory ring asynchronously.
        int estimatedFullMin = estimateFullMinutes(c, id);
        synchronized (NativeStore.LOCK) {
            bindLocked(c, m, id, dark, nominal, estimatedFullMin);
        }
    }

    private static int estimateFullMinutes(Context c, int id) {
        try {
            String vin;
            NativeStore.Status s;
            synchronized (NativeStore.LOCK) {
                vin = NativeStore.widgetEffectiveVin(c, id);
                s = NativeStore.statusFor(c, vin);
                if (s == null && vin.equals(NativeStore.vin(c))) s = NativeStore.status(c);
            }
            if (s == null || !s.chargeKnown || s.charge != 1 || s.soc < 0 || s.soc >= 100) return -1;
            if (s.fullMin > 0 && s.fullMin <= 12 * 60) return -1;
            if (validEtaClock(s.eta)) return -1;
            return ChargeLog.estimateMinutes(c, vin, s.soc);
        } catch (Exception ignored) {
            return -1;
        }
    }

    private static void bindLocked(Context c, AppWidgetManager m, int id, boolean dark,
                                   WidgetTheme.Size nominal, int estimatedFullMin) {
        NativeStore.Session session = NativeStore.snapshot(c);
        // 每个小组件是独立实例：按 id 取它自己的配置与它所显示那台车的数据。
        final String myVin = NativeStore.widgetEffectiveVin(c, id);
        NativeStore.Status s = NativeStore.statusFor(c, myVin);
        // ⚠️ **只在「这台就是当前车」时才回退到主键那份**：
        // 以前无条件回退，导致「指定的车还没轮到轮询」时小组件会拿**当前车**的数字顶上去 ——
        // 用户以为看的是车 A 的电量，其实是车 B 的。错数字比空数字危险得多。
        // 现在：指定的车没有快照就是没有，下面按「无数据」如实画（电量显示 —）。
        if (s == null && myVin.equals(NativeStore.vin(c))) s = NativeStore.status(c);
        if (s == null) s = new NativeStore.Status();
        WidgetTheme.Size size = WidgetTheme.sizeOf(c, m, id, nominal);
        // -1 沿用调用者捕获的系统深浅；2/3 只扩充外观，布尔深浅链仍供布局与点击复用。
        Config config = configFor(c, id, size);
        if (estimatedFullMin > 0 && s.chargeKnown && s.charge == 1
            && (s.fullMin <= 0 || s.fullMin > 12 * 60) && !validEtaClock(s.eta)) {
            // Keep the estimate local to this render. The next accepted battery
            // sample recomputes it, while a vehicle-provided value always wins.
            s = s.copy();
            s.fullMin = estimatedFullMin;
            s.fullMinAt = config.now;
            s.eta = "";
        }
        if (config.darkPref >= 0) dark = config.darkPref == 1 || config.darkPref == 3;
        Bitmap car = config.layout(size).getArt() ? WidgetCar.load(c, myVin) : null;
        RemoteViews rv = WidgetTheme.forHost(c, m, id, size, config, dark, myVin, s, car, session);
        AppLog.Scope scope = NativeStore.vehicleScope(c, myVin, "widget");
        String detail = "widgetId=" + id + "；size=" + size + "；dark=" + dark
            + "；vehicle=" + NativeStore.journalVehicle(myVin) + "；snapshotAt=" + s.updatedAt;
        try {
            m.updateAppWidget(id, rv);
            // 2026-11-03 真机日志审计：同一份快照会被重复推送（桌面滚动/尺寸回调/多入口触发），
            // 之前每推一次写一条日志 —— 3.5 小时 552 条，158 个快照平均被重绘 3.5 次、
            // 最多 8 次，纯冗余占 70%。这里只在「这份快照第一次推给这个 widget」时记，
            // 重复推送仍然照常提交 RemoteViews（行为不变），只是不再写日志。
            if (markRedrawn(id, s.updatedAt)) {
                NativeStore.journal(scope, "background", "小组件本地重绘", "redrawn", "ok",
                    detail + "；已提交 RemoteViews，不代表真实接口刷新");
            }
        } catch (Exception failure) {
            NativeStore.journal(scope, "background", "小组件本地重绘", "redraw_failed", "err",
                detail + "；error=" + failure.getClass().getSimpleName());
        }
    }

    /**
     * 这份快照是不是**第一次**推给这个 widget。
     *
     * 只服务日志：重复推送照常生效，记了也没信息量。按 (id, updatedAt) 记最近一次，
     * 换了快照（updatedAt 变了）自然会再记一条——那时才是真的"画了新东西"。
     * 表本身有上限，widget 数量本来就是十来个。
     */
    private static final java.util.Map<String, Long> REDRAWN = new java.util.HashMap<>();

    private static boolean markRedrawn(int id, long snapshotAt) {
        synchronized (REDRAWN) {
            String key = id + "@" + snapshotAt;
            if (REDRAWN.containsKey(key)) return false;
            if (REDRAWN.size() >= 64) REDRAWN.clear();      // 无界风险为零，仍留一道闸
            REDRAWN.put(key, snapshotAt);
            return true;
        }
    }

    /** 绘制只消费捕获的值；读设置、加载缓存图、控车绑定和桌面发布均由调用者负责。 */
    static final class Config {
        final boolean showName, showTime, authFailed, hideSeatStatus, hideSeatCushion;
        final int darkPref, timeMode, tap;
        /** 透明主题按壁纸明暗自动反色的结果；实心主题恒为 false。 */
        final boolean lightText;
        final String name, accent;
        final boolean showArt, showControls, statsHidden;
        final int tripKm, reserveKm;
        final long now;

        // 旧调用者只有一个开关，沿用同时隐藏状态与入口的语义。
        Config(boolean showName, boolean showTime, boolean authFailed, boolean hideSeatStatus,
               int darkPref, int timeMode, int tap, String name, long now) {
            this(showName, showTime, authFailed, hideSeatStatus, hideSeatStatus,
                darkPref, timeMode, tap, false, name, now, true, true, false, "auto", 0, 10);
        }

        private Config(boolean showName, boolean showTime, boolean authFailed, boolean hideSeatStatus,
                       boolean hideSeatCushion, int darkPref, int timeMode, int tap, boolean lightText,
                       String name, long now, boolean showArt, boolean showControls, boolean statsHidden,
                       String accent, int tripKm, int reserveKm) {
            this.showName = showName; this.showTime = showTime; this.authFailed = authFailed;
            this.hideSeatStatus = hideSeatStatus; this.hideSeatCushion = hideSeatCushion;
            this.darkPref = darkPref; this.timeMode = timeMode; this.tap = tap;
            this.lightText = lightText;
            this.name = name; this.now = now;
            this.showArt = showArt; this.showControls = showControls; this.statsHidden = statsHidden;
            this.accent = accent; this.tripKm = tripKm; this.reserveKm = reserveKm;
        }

        WidgetStudioLayout layout(WidgetTheme.Size size) {
            return WidgetStudioPolicy.INSTANCE.layout(size.key, showArt, showControls, statsHidden);
        }

        Config withNameAndTime(String name, long now) {
            return new Config(showName, showTime, authFailed, hideSeatStatus, hideSeatCushion,
                darkPref, timeMode, tap, lightText, name, now, showArt, showControls, statsHidden,
                accent, tripKm, reserveKm);
        }

        boolean sameSettings(Config other) {
            return other != null && showName == other.showName && showTime == other.showTime
                && authFailed == other.authFailed && hideSeatStatus == other.hideSeatStatus
                && hideSeatCushion == other.hideSeatCushion
                && darkPref == other.darkPref && timeMode == other.timeMode
                && showArt == other.showArt && showControls == other.showControls && statsHidden == other.statsHidden
                && accent.equals(other.accent) && tripKm == other.tripKm && reserveKm == other.reserveKm
                && tap == other.tap && lightText == other.lightText && name.equals(other.name);
        }
    }

    /**
     * 透明主题的文字深浅（需读壁纸，所以必须带 Context）；实心主题返回 false 且不参与取色。
     */
    static boolean lightTextFor(Context c, int darkPref) {
        if (darkPref != 2 && darkPref != 3) return false;
        // darkPref 3 = 半透明黑卡，2 = 半透明白卡。
        return WidgetWallpaper.prefersLightText(c, darkPref == 2);
    }

    static Config configFor(Context c, int id, WidgetTheme.Size size) {
        final String myVin = NativeStore.widgetEffectiveVin(c, id);
        final int darkPref = NativeStore.widgetDark(c, id);
        String family = size == WidgetTheme.Size.W4x2 ? "medium" : size == WidgetTheme.Size.W4x4 ? "large" : "";
        return new Config(NativeStore.widgetShowName(c, id), NativeStore.widgetShowTime(c, id),
            NativeStore.authFailed(c), NativeStore.hideSeatStatusFor(c, myVin),
            NativeStore.hideSeatCushionFor(c, myVin), darkPref, NativeStore.widgetTimeMode(c, id),
            NativeStore.widgetTap(c, id), lightTextFor(c, darkPref), NativeStore.vehicleName(c, myVin),
            System.currentTimeMillis(), !family.isEmpty() && NativeStore.widgetToggle(c, id, family + "Art"),
            !family.isEmpty() && NativeStore.widgetToggle(c, id, family + "Controls"), NativeStore.widgetStatsHidden(c, id),
            NativeStore.widgetAccent(c, id), NativeStore.widgetTripKm(c, id), NativeStore.widgetReserveKm(c, id));
    }

    static RemoteViews draw(Context c, Config config, boolean dark, int id, String vin,
                            NativeStore.Status s, WidgetTheme.Size size, Bitmap car) {
        return draw(c, config, dark, id, vin, s, size, car, false);
    }

    /**
     * @param tight 4×4 在扁宿主上的紧凑版：收起统计第二行（stat3/4/5）。
     *              这是"按尺寸换布局"（官方 WL-4），不是把字缩小。
     */
    static RemoteViews draw(Context c, Config config, boolean dark, int id, String vin,
                            NativeStore.Status s, WidgetTheme.Size size, Bitmap car, boolean tight) {
        RemoteViews rv = new RemoteViews(c.getPackageName(), WidgetTheme.layoutFor(size, dark));
        WidgetStudioLayout layout = config.layout(size);
        T t = new T(c, dark, config, layout.getHeader(), s.chargeKnown && s.charge == 1);
        boolean hasData = s.soc >= 0 || s.chargeKnown || s.lock >= 0 || s.seat >= 0 || s.online >= 0;

        // 底色与控件底全部按主题重涂：布局 XML 里的 @color 引用只是预览兜底，
        // 那套资源跟随系统夜间模式，会把用户挑好的黑白主题劫持掉。
        applyRootColor(c, rv, t, size);

        String name = config.showName ? config.name : "";
        if (name.isEmpty() && config.showName) name = c.getString(R.string.widget_title);
        // 各档位的可选文字只按真实布局 ID 表绑定，标题隐藏不会收掉 XML 的永久头部占位。
        if (has(size, R.id.w_title)) {
            text(rv, size, R.id.w_title, name, t.text);
            rv.setViewVisibility(R.id.w_title, name.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (has(size, R.id.w_updated)) {
            String upd = "";
            if (hasData && config.showTime && config.timeMode != 2) {
                upd = updatedForMode(c, s, config.timeMode,
                    size == WidgetTheme.Size.S1 || size == WidgetTheme.Size.S2, config.now);
            }
            text(rv, size, R.id.w_updated, upd, t.muted);
            rv.setViewVisibility(R.id.w_updated, upd.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (has(size, R.id.w_refresh)) {
            text(rv, size, R.id.w_refresh, c.getString(R.string.widget_refresh), t.accent);
        }

        // ---- 电量（所有档位都有）----
        text(rv, size, R.id.w_soc, s.soc >= 0 ? String.valueOf(s.soc) : c.getString(R.string.widget_soc_unknown), t.text);
        if (s.soc >= 0) {
            rv.setViewVisibility(R.id.w_progress, View.VISIBLE);
            rv.setProgressBar(R.id.w_progress, 100, Math.max(0, Math.min(100, s.soc)), false);
        } else {
            rv.setViewVisibility(R.id.w_progress, View.GONE);
        }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            rv.setColorStateList(R.id.w_progress, "setProgressTintList",
                android.content.res.ColorStateList.valueOf(t.accent));
            rv.setColorStateList(R.id.w_progress, "setProgressBackgroundTintList",
                android.content.res.ColorStateList.valueOf(t.line));
            rv.setColorStateList(R.id.w_progress, "setBackgroundTintList",
                android.content.res.ColorStateList.valueOf(t.line));
        }
        if (has(size, R.id.w_unit)) text(rv, size, R.id.w_unit, "%", t.muted);

        // ---- 电压 ----
        // 电压的三种去处（2026-10-29 用户要求统一成"小尾巴"思路）：
        //  · 1×1 / 2×2：跟在百分比后面做小尾巴，只显示数字（不带"电压"前缀，横向空间宝贵）；
        //  · 4×2：并进电量列的状态行（「未充电 · 74.3 V」），这里不再单独占位；
        //  · 4×4：2026-12-02 起同样并进状态行（「充电中 · 电压 74.1 V」）。原先电压单独占一行，
        //    与状态行并排时两段字号/字重不同、基线对不齐（用户实机反馈），
        //    合成一个 TextView 后天然同基线，还省掉一行高度。
        String voltage = voltage(c, s);
        if (has(size, R.id.w_voltage)) {
            boolean inline = size == WidgetTheme.Size.W4x2 || size == WidgetTheme.Size.W4x4;
            boolean tail = size == WidgetTheme.Size.S1 || size == WidgetTheme.Size.S2;
            String shown = tail
                ? voltage.replace(c.getString(R.string.widget_voltage_prefix), "").trim()
                : voltage;
            text(rv, size, R.id.w_voltage, shown, t.muted);
            rv.setViewVisibility(R.id.w_voltage,
                shown.isEmpty() || inline ? View.GONE : View.VISIBLE);
        }

        // ---- 状态行 / 芯片 ----
        if (size != WidgetTheme.Size.S1) {
            if (has(size, R.id.w_charge)) {
                String st = config.authFailed ? c.getString(R.string.widget_auth_compact)
                    : state(c, s, hasData, false);
                // 4×2 电量栏只有三分之一宽：电压并进状态行（「未充电 · 74.3 V」），不另占一行。
                if (size == WidgetTheme.Size.W4x2 && !voltage.isEmpty()) {
                    st = st + " · " + voltage.replace(c.getString(R.string.widget_voltage_prefix), "");
                }
                // 4×4 保留「电压」前缀（整列宽度够，只有 4×2 才省那两个字）；
                // 电压缺失时不拼尾巴，避免留下孤立的「·」。
                if (size == WidgetTheme.Size.W4x4 && !voltage.isEmpty()) {
                    st = st + " · " + voltage;
                }
                text(rv, size, R.id.w_charge, st, stateColor(t, s, hasData));
            }
            if (has(size, R.id.w_lock)) {
                String lk = lock(c, s);
                text(rv, size, R.id.w_lock, lk, t.text);
                rv.setViewVisibility(R.id.w_lock, lk.isEmpty() ? View.GONE : View.VISIBLE);
            }
            if (has(size, R.id.w_seat)) {
                String st = config.hideSeatStatus ? "" : seat(c, s);
                text(rv, size, R.id.w_seat, st, t.text);
                rv.setViewVisibility(R.id.w_seat, st.isEmpty() ? View.GONE : View.VISIBLE);
            }
            if (has(size, R.id.w_online)) {
                int label = onlineLabel(s, hasData);
                text(rv, size, R.id.w_online, c.getString(label), t.muted);
                rv.setViewVisibility(R.id.w_online_dot,
                    label == R.string.widget_online ? View.VISIBLE : View.GONE);
            }
        }

        if (layout.getHeader()) {
            bindFocus(c, rv, t, size, config, layout, s, hasData);
            bindStats(c, rv, t, size, config, layout, s, hasData, id, tight);
        }
        if (has(size, R.id.w_car_box)) {
            rv.setViewVisibility(R.id.w_car_box, layout.getArt() ? View.VISIBLE : View.GONE);
            if (layout.getArt() && car != null) rv.setImageViewBitmap(R.id.w_car, car);
            // 主动清除桌面复用的旧车图，只有已开启车图时才展示占位图。
            if (car == null) rv.setImageViewResource(R.id.w_car, layout.getArt() ? R.drawable.widget_car_preview : 0);
        }
        if (has(size, R.id.w_btn_unlock)) {
            rv.setViewVisibility(R.id.w_controls, layout.getControls() ? View.VISIBLE : View.GONE);
        }
        if (layout.getControls() && has(size, R.id.w_btn_unlock)) {
            // 解锁是主按钮：浅色主题深底白字，深色主题浅底深字。其余三个是柔和底 + 正文色。
            text(rv, size, R.id.w_btn_unlock, c.getString(R.string.widget_action_unlock),
                t.translucent ? t.text : t.dark ? 0xFF222C34 : 0xFFFFFFFF);
            text(rv, size, R.id.w_btn_horn, c.getString(R.string.widget_action_horn), t.text);
            text(rv, size, R.id.w_btn_lock, c.getString(R.string.widget_action_lock), t.text);
            text(rv, size, R.id.w_btn_seat, config.hideSeatCushion ? ""
                : c.getString(R.string.widget_action_seat), t.text);
            // 预览也走 draw：入口独立于状态开关，不把只隐藏状态误当成不能开坐垫。
            rv.setViewVisibility(R.id.w_btn_seat, config.hideSeatCushion ? View.GONE : View.VISIBLE);
        }
        applyFontScaleCompensation(rv, size, t.fontScale);
        return rv;
    }

    /**
     * 抵消系统字体缩放：让最终落到屏幕上的字号等于设计标定值。
     *
     * 为什么在 draw() 末尾统一做一次、而不是散在 36 个 text() 调用点：
     * ① text() 只拿到颜色、拿不到 T，逐点改签名会污染所有调用；
     * ② 布局 XML 里的 `android:textSize` 也是 sp，同样会被系统放大——这些静态初值
     *    在 setTextViewText 之后仍然生效（视觉上最明显的就是没被重写的那些标签），
     *    所以必须对所有 id 统一覆盖一遍，不能只覆盖被赋值的。
     */
    private static void applyFontScaleCompensation(RemoteViews rv, WidgetTheme.Size size, float fontScale) {
        if (fontScale <= 0f || Math.abs(fontScale - 1f) < 0.01f) return;
        float inverse = 1f / fontScale;
        for (int viewId : IDS.get(size)) {
            int sp = textSp(size, viewId);
            // textSp 为 0 = 该 id 不是有字号的文本（容器/进度条/图片），跳过。
            if (sp > 0) rv.setFloat(viewId, "setTextSize", sp * inverse);
        }
    }

    /** 预览永远不进此路径；创建 PendingIntent 本身也会改系统中的身份绑定。 */
    static void bindClicks(Context c, RemoteViews rv, int id, String myVin,
                                   NativeStore.Session session, WidgetTheme.Size size, Config config) {
        if (has(size, R.id.w_refresh)) rv.setOnClickPendingIntent(R.id.w_refresh, refresh(c, id));
        if (has(size, R.id.w_btn_unlock)) {
            boolean enabled = config.layout(size).getControls();
            rv.setOnClickPendingIntent(R.id.w_btn_unlock, enabled ? action(c, "unlock", id, myVin, session) : null);
            rv.setOnClickPendingIntent(R.id.w_btn_lock, enabled ? action(c, "lock", id, myVin, session) : null);
            rv.setOnClickPendingIntent(R.id.w_btn_horn, enabled ? action(c, "horn", id, myVin, session) : null);
            rv.setOnClickPendingIntent(R.id.w_btn_seat, !enabled || config.hideSeatCushion ? null
                : action(c, "seat", id, myVin, session));
        }
        rv.setOnClickPendingIntent(R.id.w_root, config.tap == 1 ? refresh(c, id) : openApp(c));
    }

    /** 车图和续航共用一个位置；出发线只由用户的行程目标决定。 */
    private static void bindFocus(Context c, RemoteViews rv, T t, WidgetTheme.Size size, Config config,
                                  WidgetStudioLayout layout, NativeStore.Status s, boolean hasData) {
        boolean small = size == WidgetTheme.Size.S2;
        // 与 REMAINING 统计格同源。目标只用未舍入的实际值，不能拿一位小数的显示文本比较。
        boolean canonical = Double.isFinite(s.remaining) && s.remaining >= 0;
        double remaining = canonical ? s.remaining : s.rangeMile / 1000.0;
        boolean known = hasData && remaining >= 0;
        String range = known ? (canonical ? trim1(remaining) : km(s.rangeMile)) + " km" : "—";
        if (!layout.getArt()) {
            text(rv, size, R.id.w_range, small ? range : c.getString(R.string.widget_studio_range, range), t.accent);
        }
        rv.setViewVisibility(R.id.w_range, layout.getArt() ? View.GONE : View.VISIBLE);
        Integer target = WidgetStudioPolicy.INSTANCE.targetKm(config.tripKm, config.reserveKm);
        // 2×2 底部只读状态胶囊与出发线等高互换，保留单格统计。
        if (small) rv.setViewVisibility(R.id.w_controls, target == null ? View.VISIBLE : View.GONE);
        rv.setViewVisibility(R.id.w_goal, target == null ? View.GONE : View.VISIBLE);
        rv.setViewVisibility(R.id.w_goal_progress, target != null && known ? View.VISIBLE : View.GONE);
        if (target == null) return;

        // 向下取整再与往返 + 预留比较；不足 1 km 不得四舍五入成已达线。
        int delta = known ? (int) Math.floor(remaining) - target : 0;
        String difference = !known ? "—" : delta == 0 ? c.getString(R.string.widget_studio_reached)
            : (delta > 0 ? "+" : "−") + Math.abs(delta) + " km";
        String label = layout.getArt() ? c.getString(R.string.widget_studio_goal_range, range, target, difference)
            : c.getString(R.string.widget_studio_goal, target, difference);
        text(rv, size, R.id.w_goal, label, !known ? t.muted : delta < 0 ? t.warn : t.accent);
        if (known) {
            int meters = canonical ? (int) (remaining * 1000) : s.rangeMile;
            rv.setProgressBar(R.id.w_goal_progress, target * 1000, meters, false);
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                rv.setColorStateList(R.id.w_goal_progress, "setProgressTintList",
                    android.content.res.ColorStateList.valueOf(delta < 0 ? t.warn : t.accent));
                rv.setColorStateList(R.id.w_goal_progress, "setProgressBackgroundTintList",
                    android.content.res.ColorStateList.valueOf(t.line));
            }
        }
    }

    /** 小号单格、中号两列、大号两行三列共用同一份充电分流和指标投影。 */
    private static void bindStats(Context c, RemoteViews rv, T t, WidgetTheme.Size size, Config config,
                                  WidgetStudioLayout layout, NativeStore.Status s, boolean hasData, int id,
                                  boolean tight) {
        int slots = layout.getSlots();
        boolean large = size == WidgetTheme.Size.W4x4;
        rv.setViewVisibility(large ? R.id.w_stats : R.id.w_mid, slots > 0 ? View.VISIBLE : View.GONE);
        if (large) {
            // 扁宿主收起整行；重用 RemoteViews 切回完整版时也必须显式恢复。
            int secondRow = !tight && slots > layout.getColumns() ? View.VISIBLE : View.GONE;
            rv.setViewVisibility(R.id.w_stats_row2, secondRow);
            rv.setViewVisibility(R.id.w_stats_gap, secondRow);
            rv.setViewVisibility(R.id.w_after_stats_gap, slots > 0 ? View.VISIBLE : View.GONE);
        }
        if (slots == 0) return;
        boolean charging = s.chargeKnown && s.charge == 1;
        java.util.List<String> fields = NativeStore.widgetStats(c, id, size.key, charging);
        int visible = tight ? Math.min(slots, layout.getColumns()) : slots;
        for (int slot = 0; slot < visible; slot++) {
            int labelId = large ? STAT_LABEL_IDS[slot] : slot == 0 ? R.id.w_mid_today_label : R.id.w_mid_tire_label;
            int valueId = large ? STAT_VALUE_IDS[slot] : slot == 0 ? R.id.w_mid_today : R.id.w_mid_tire;
            WidgetStats.Field field = WidgetStats.byId(fields.get(slot));
            boolean hidden = config.hideSeatStatus && field == WidgetStats.SEAT;
            StatCell cell = hidden ? new StatCell("", "", "") : statCell(c, field, s, hasData, config.now);
            String label = hidden ? "" : cell.label.isEmpty() ? field.title(c) : cell.label;
            String value = large || cell.unit.isEmpty() ? cell.value : cell.value + " " + cell.unit;
            text(rv, size, labelId, label, t.muted);
            text(rv, size, valueId, value, t.text);
            if (large) text(rv, size, STAT_UNIT_IDS[slot], cell.unit, t.muted);
        }
    }

    /** 一格的内容：标签可被指标改写（如胎压缺失时改叫"总里程"），单位与可用性一起返回。 */
    private static final class StatCell {
        final String label, value, unit;
        StatCell(String label, String value, String unit) {
            this.label = label == null ? "" : label;
            this.value = value == null ? "" : value;
            this.unit = unit == null ? "" : unit;
        }
    }

    /**
     * 指标 → 显示内容。
     *
     * 统一在这里把"有没有数"的判据收拢：缺值一律显示 `—` 且单位留空，**绝不用 0 顶替**
     * （0 km 是有效数据，和"没有数据"含义完全不同）。
     */
    private static StatCell statCell(Context c, WidgetStats.Field f, NativeStore.Status s, boolean hasData, long now) {
        if (f == WidgetStats.TODAY) {
            boolean ok = hasData && s.todayMile >= 0;
            return new StatCell("", ok ? km(s.todayMile) : "—", ok ? "km" : "");
        }
        if (f == WidgetStats.LAST) {
            boolean ok = hasData && s.lastRideMile > 0;
            return new StatCell("", ok ? km(s.lastRideMile) : "—", ok ? "km" : "");
        }
        if (f == WidgetStats.DURATION) {
            boolean ok = hasData && s.lastRideMin > 0;
            return new StatCell("", ok ? String.valueOf(s.lastRideMin) : "—",
                ok ? c.getString(R.string.widget_minutes_unit) : "");
        }
        if (f == WidgetStats.TIRE_FRONT || f == WidgetStats.TIRE_REAR) {
            boolean front = f == WidgetStats.TIRE_FRONT;
            boolean ok = hasData && (front ? s.tireFront >= 0 : s.tireRear >= 0);
            double bar = front ? s.tireFront : s.tireRear;
            return new StatCell("", ok ? trim1(bar) : "—", ok ? "bar" : "");
        }
        if (f == WidgetStats.TIRE_PAIR) {
            String pair = hasData ? tirePair(s) : "";
            return new StatCell("", pair.isEmpty() ? "—" : pair, pair.isEmpty() ? "" : "bar");
        }
        if (f == WidgetStats.INTEGRAL) {
            // 积分是账号维度数据，车辆快照里经常没有（见 NativeStore.accountIntegral）；
            // 渲染时再兜一层，避免这一格因为车辆 scope 缺字段而永远显示「—」。
            int total = s.integral >= 0 ? s.integral : NativeStore.accountIntegral(c);
            boolean ok = hasData && total >= 0;
            return new StatCell("", ok ? String.valueOf(total) : "—",
                ok ? c.getString(R.string.widget_integral_unit) : "");
        }
        if (f == WidgetStats.TOTAL) {
            boolean ok = hasData && s.totalMile >= 0;
            return new StatCell("", ok ? km(s.totalMile) : "—", ok ? "km" : "");
        }
        if (f == WidgetStats.VOLTAGE) {
            boolean ok = Double.isFinite(s.voltage) && s.voltage > 0;
            if (ok) return new StatCell("", trim1(s.voltage), "V");
            String value = voltage(c, s).replace(c.getString(R.string.widget_voltage_prefix), "")
                .replaceFirst("(?i)\\s*V$", "").trim();
            return new StatCell("", value.isEmpty() ? "—" : value, value.isEmpty() ? "" : "V");
        }
        if (f == WidgetStats.POWER) {
            String p = power(c, s);
            if (p.isEmpty()) return new StatCell("", "—", "");
            // power() 已经带单位（W / kW），这里拆开单位只为排版一致。
            int space = p.lastIndexOf(' ');
            return space > 0 ? new StatCell("", p.substring(0, space), p.substring(space + 1))
                : new StatCell("", p, "");
        }
        if (f == WidgetStats.SOC) {
            boolean ok = hasData && s.soc >= 0;
            return new StatCell("", ok ? String.valueOf(s.soc) : "—", ok ? "%" : "");
        }
        if (f == WidgetStats.RANGE) {
            // 与电池设置的「续航来源」保持一致：优先使用 canonical s.remaining，缺失再回退仪表续航。
            if (hasData && Double.isFinite(s.remaining) && s.remaining >= 0) {
                return new StatCell("", trim1(s.remaining), "km");
            }
            boolean ok = hasData && s.rangeMile >= 0;
            return new StatCell("", ok ? km(s.rangeMile) : "—", ok ? "km" : "");
        }
        if (f == WidgetStats.BATTERY_TEMP) {
            boolean ok = Double.isFinite(s.batteryTemp) && s.batteryTemp != 0
                && s.batteryTemp >= -50 && s.batteryTemp <= 150;
            return new StatCell("", ok ? trim1(s.batteryTemp) : "—", ok ? "°C" : "");
        }
        if (f == WidgetStats.CHARGE_COUNT) {
            boolean ok = s.chargeCount >= 0;
            return new StatCell("", ok ? String.valueOf(s.chargeCount) : "—", "");
        }
        if (f == WidgetStats.CHARGE_DAYS) {
            boolean ok = s.chargeDays >= 0;
            return new StatCell("", ok ? String.valueOf(s.chargeDays) : "—", ok ? c.getString(R.string.widget_studio_days) : "");
        }
        if (f == WidgetStats.CHARGE_KM) {
            boolean ok = Double.isFinite(s.chargeKm) && s.chargeKm >= 0;
            return new StatCell("", ok ? trim1(s.chargeKm) : "—", ok ? "km" : "");
        }
        if (f == WidgetStats.CHARGE_USED) {
            boolean ok = Double.isFinite(s.chargeUsed) && s.chargeUsed >= 0 && s.chargeUsed <= 100;
            return new StatCell("", ok ? trim1(s.chargeUsed) : "—", ok ? "%" : "");
        }
        if (f == WidgetStats.PER_10) {
            boolean ok = Double.isFinite(s.per10) && s.per10 > 0;
            return new StatCell("", ok ? trim1(s.per10) : "—", ok ? "km" : "");
        }
        if (f == WidgetStats.REMAINING) {
            // 合并后的「剩余里程」：优先使用按电池设置「续航来源」计算出的 canonical s.remaining，缺失回退仪表续航。
            if (hasData && Double.isFinite(s.remaining) && s.remaining >= 0) {
                return new StatCell("", trim1(s.remaining), "km");
            }
            boolean ok = hasData && s.rangeMile >= 0;
            return new StatCell("", ok ? km(s.rangeMile) : "—", ok ? "km" : "");
        }
        if (f == WidgetStats.FULL_MIN) {
            boolean ok = hasData && s.chargeKnown && s.charge == 1 && s.fullMin > 0;
            return new StatCell("", ok ? String.valueOf(s.fullMin) : "—",
                ok ? c.getString(R.string.widget_minutes_unit) : "");
        }
        if (f == WidgetStats.MONTH_MILE) {
            boolean ok = hasData && s.monthMile >= 0;
            return new StatCell("", ok ? km(s.monthMile) : "—", ok ? "km" : "");
        }
        if (f == WidgetStats.MONTH_DAYS) {
            boolean ok = hasData && s.monthDays >= 0;
            return new StatCell("", ok ? String.valueOf(s.monthDays) : "—", ok ? c.getString(R.string.widget_studio_days) : "");
        }
        if (f == WidgetStats.MONTH_DURATION) {
            boolean ok = hasData && s.monthMin >= 0;
            return new StatCell("", ok ? String.valueOf(s.monthMin) : "—",
                ok ? c.getString(R.string.widget_minutes_unit) : "");
        }
        if (f == WidgetStats.MAX_SPEED) {
            boolean ok = hasData && Double.isFinite(s.maxSpeed) && s.maxSpeed >= 0;
            return new StatCell("", ok ? trim1(s.maxSpeed) : "—", ok ? "km/h" : "");
        }
        if (f == WidgetStats.AVG_SPEED) {
            boolean ok = hasData && Double.isFinite(s.avgSpeed) && s.avgSpeed >= 0;
            return new StatCell("", ok ? trim1(s.avgSpeed) : "—", ok ? "km/h" : "");
        }
        if (f == WidgetStats.TIRE_TEMP_PAIR) {
            boolean okF = hasData && s.tireTempFront >= 0 && s.tireFront >= 0;
            boolean okR = hasData && s.tireTempRear >= 0 && s.tireRear >= 0;
            if (!okF && !okR) return new StatCell("", "—", "");
            String pair = (okF ? String.valueOf(s.tireTempFront) : "—") + " / " + (okR ? String.valueOf(s.tireTempRear) : "—");
            return new StatCell("", pair, "°C");
        }
        if (f == WidgetStats.FANS) {
            boolean ok = hasData && s.fans >= 0;
            return new StatCell("", ok ? String.valueOf(s.fans) : "—", "");
        }
        if (f == WidgetStats.FOLLOWS) {
            boolean ok = hasData && s.follows >= 0;
            return new StatCell("", ok ? String.valueOf(s.follows) : "—", "");
        }
        if (f == WidgetStats.CARBON) {
            boolean ok = hasData && Double.isFinite(s.carbon) && s.carbon >= 0;
            return new StatCell("", ok ? trim1(s.carbon) : "—", ok ? "kg" : "");
        }
        if (f == WidgetStats.POSTS) {
            boolean ok = hasData && s.posts >= 0;
            return new StatCell("", ok ? String.valueOf(s.posts) : "—", "");
        }
        if (f == WidgetStats.PER_AH) {
            boolean ok = Double.isFinite(s.perAh) && s.perAh > 0;
            return new StatCell("", ok ? trim1(s.perAh) : "—", ok ? "km/Ah" : "");
        }
        // ---- 第二批（2026-10-31）：全部是 Status 里现成的值，不新增请求 ----
        if (f == WidgetStats.CURRENT) {
            double current = s.current * PanelStore.batteryDisplayScale(c, s.vin);
            boolean ok = hasData && Double.isFinite(current);
            return new StatCell("", ok ? String.format(java.util.Locale.CHINA, "%.1f", current) : "—",
                ok ? "A" : "");
        }
        if (f == WidgetStats.CHARGE_STATE) {
            // 复用与状态行同一套判据（只认车机明确报的充电状态）。
            boolean ok = hasData && s.chargeKnown;
            return new StatCell("", ok ? state(c, s, true, false) : "—", "");
        }
        if (f == WidgetStats.FULL_AT) {
            if (!s.chargeKnown || s.charge != 1) return new StatCell("", "—", "");
            String etaClock = etaClock(s.eta);
            if (!etaClock.isEmpty()) return new StatCell("", etaClock, "");
            int min = s.fullMin;
            long sampledAt = s.fullMinAt > 0 ? s.fullMinAt : s.updatedAt;
            if (min > 0 && min <= 12 * 60 && sampledAt > 0) {
                return new StatCell("", new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
                    .format(new java.util.Date(sampledAt + min * 60_000L)), "");
            }
            return new StatCell("", "—", "");
        }
        if (f == WidgetStats.CHARGED) {
            return new StatCell("", s.chargedMin >= 0 ? String.valueOf(s.chargedMin) : "—",
                s.chargedMin >= 0 ? c.getString(R.string.widget_minutes_unit) : "");
        }
        if (f == WidgetStats.LOCK) {
            boolean ok = hasData && s.lock >= 0;
            return new StatCell("", ok ? lock(c, s) : "—", "");
        }
        if (f == WidgetStats.SEAT) {
            boolean ok = hasData && s.seat >= 0;
            return new StatCell("", ok ? (s.seat == 1 ? c.getString(R.string.widget_seat_locked)
                : c.getString(R.string.widget_seat_unlocked)) : "—", "");
        }
        if (f == WidgetStats.UNREAD) {
            boolean ok = hasData && s.noRead >= 0;
            return new StatCell("", ok ? String.valueOf(s.noRead) : "—", ok ? c.getString(R.string.widget_unread_unit) : "");
        }
        if (f == WidgetStats.TIRE_TEMP_F || f == WidgetStats.TIRE_TEMP_R) {
            int v = f == WidgetStats.TIRE_TEMP_F ? s.tireTempFront : s.tireTempRear;
            boolean known = v >= 0 && (f == WidgetStats.TIRE_TEMP_F ? s.tireFront >= 0 : s.tireRear >= 0);
            return new StatCell("", known ? String.valueOf(v) : "—", known ? "°C" : "");
        }
        if (f == WidgetStats.UPDATED) {
            if (!hasData || s.updatedAt <= 0) return new StatCell("", "—", "");
            return new StatCell("", new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
                .format(new java.util.Date(s.updatedAt)), "");
        }
        if (f == WidgetStats.ONLINE) {
            return new StatCell("", c.getString(onlineLabel(s, hasData)), "");
        }
        return new StatCell("", "—", "");
    }

    /** 六个槽位的 id 表：与 res/layout/widget_4x4.xml 的 w_stat0..w_stat5 一一对应。 */
    private static final int[] STAT_LABEL_IDS = {
        R.id.w_stat0_label, R.id.w_stat1_label, R.id.w_stat2_label,
        R.id.w_stat3_label, R.id.w_stat4_label, R.id.w_stat5_label,
    };
    private static final int[] STAT_VALUE_IDS = {
        R.id.w_stat0, R.id.w_stat1, R.id.w_stat2, R.id.w_stat3, R.id.w_stat4, R.id.w_stat5,
    };
    /** 统计格标签 id（WidgetTheme 的间距/最小高度也要遍历，所以对外暴露一份）。 */
    static int[] statLabelIds() {
        return STAT_LABEL_IDS.clone();
    }

    /** 统计格单位 id（同上）。 */
    static int[] statUnitIds() {
        return STAT_UNIT_IDS.clone();
    }

    private static final int[] STAT_UNIT_IDS = {
        R.id.w_stat0_unit, R.id.w_stat1_unit, R.id.w_stat2_unit,
        R.id.w_stat3_unit, R.id.w_stat4_unit, R.id.w_stat5_unit,
    };

    // ---------------- 主题着色 ----------------

    /** 布局 XML 里的 @color 引用在绑定时不被 RemoteViews 直接替换，逐个 view 显式涂色。 */
    private static void applyRootColor(Context c, RemoteViews rv, T t, WidgetTheme.Size size) {
        rv.setInt(R.id.w_root, "setBackgroundResource", t.card);
        // 半透明卡片的小胶囊、刷新和普通按钮共用轻透明底，避免叠出大片实心面板。
        int pill = t.translucent ? t.surface
            : t.dark ? R.drawable.widget_pill_dark : R.drawable.widget_pill;
        if (has(size, R.id.w_lock)) rv.setInt(R.id.w_lock, "setBackgroundResource", pill);
        if (has(size, R.id.w_seat)) rv.setInt(R.id.w_seat, "setBackgroundResource", pill);
        // 刷新按钮用柔和底；四个车控里解锁是主按钮，其余是柔和底。
        if (has(size, R.id.w_refresh)) {
            rv.setInt(R.id.w_refresh, "setBackgroundResource",
                t.translucent ? t.surface : t.dark ? R.drawable.widget_btn_dark : R.drawable.widget_btn);
            rv.setTextColor(R.id.w_refresh, t.accent);
        }
        int soft = t.translucent ? t.surface
            : t.dark ? R.drawable.widget_btn_soft_dark : R.drawable.widget_btn_soft;
        int primary = t.dark ? R.drawable.widget_btn_primary_dark : R.drawable.widget_btn_primary;
        for (int btn : new int[]{R.id.w_btn_lock, R.id.w_btn_horn, R.id.w_btn_seat}) {
            if (has(size, btn)) {
                rv.setInt(btn, "setBackgroundResource", soft);
                rv.setTextColor(btn, t.text);
            }
        }
        if (has(size, R.id.w_btn_unlock)) {
            // 透明主题的主按钮不能再走实心亮底：25% 卡面上那块高对比实底会变成"最亮的白块"。
            // 改成和同排车控一致的轻描边底，只靠 1dp 描边 + 加粗文字表明这是主按钮。
            rv.setInt(R.id.w_btn_unlock, "setBackgroundResource", t.translucent ? t.surface : primary);
            // 主按钮底色深，浅色主题下文字要反白；深色主题主底是浅色，文字用深色。
            rv.setTextColor(R.id.w_btn_unlock,
                t.translucent ? t.text : t.dark ? 0xFF222C34 : 0xFFFFFFFF);
        }
        // 进度条底：浅色芯片在深色卡片上是一条刺眼的纯白粗条（加粗到 6dp 后尤其明显），
        // 这是 4×4 "深色模式看起来没生效"的直接原因之一。widget_chip_dark 一直存在但没人用。
        int track = t.translucent ? t.surface : t.dark ? R.drawable.widget_chip_dark : R.drawable.widget_chip;
        rv.setInt(R.id.w_progress, "setBackgroundResource", track);
        if (has(size, R.id.w_goal_progress)) rv.setInt(R.id.w_goal_progress, "setBackgroundResource", track);
        if (has(size, R.id.w_online_dot)) {
            // 圆点也要分深浅：旧的单个深绿色圆点在深色卡片上几乎看不见。
            rv.setInt(R.id.w_online_dot, "setBackgroundResource",
                t.translucent ? (t.dark ? R.drawable.widget_dot_translucent_dark
                    : R.drawable.widget_dot_translucent) : t.dark ? R.drawable.widget_dot_dark : R.drawable.widget_dot);
        }
    }

    /** 一次性把颜色对打包，bind 里少写重复代码。 */
    private static final class T {
        final boolean dark, translucent;
        final int card, surface;
        final int text;
        final int muted;
        final int accent;
        final int good;
        final int warn;
        final int line;
        /** 系统字体缩放系数（1.0 = 默认）。见 {@link #fontScaleOf} 与 text() 的用法。 */
        final float fontScale;

        T(Context c, boolean dark, Config config, boolean studio, boolean charging) {
            int darkPref = config.darkPref;
            // 预览只消费捕获的 darkPref；即使调用方布尔值不同也不能把透明黑画成浅色控件。
            this.translucent = !WidgetStudioPolicy.INSTANCE.customAccent(darkPref);
            this.dark = translucent ? darkPref == 3 : dark;
            card = translucent ? (this.dark ? R.drawable.widget_card_translucent_dark
                : R.drawable.widget_card_translucent) : this.dark ? R.drawable.widget_card_dark : R.drawable.widget_card;
            surface = this.dark ? R.drawable.widget_surface_translucent_dark : R.drawable.widget_surface_translucent;
            // 25% 不透明时卡面几乎等于壁纸色，文字必须按壁纸明暗自动换深浅；
            // 实心主题不走这里（lightText 只影响 darkPref==2/3 的取色分支）。
            boolean lightText = config.lightText;
            text = WidgetTheme.color(this.dark, darkPref, "text", lightText);
            muted = WidgetTheme.color(this.dark, darkPref, "muted", lightText);
            accent = studio && !translucent ? WidgetStudioPolicy.INSTANCE.accentArgb(this.dark, config.accent, charging)
                : WidgetTheme.color(this.dark, darkPref, "accent", lightText);
            good = WidgetTheme.color(this.dark, darkPref, "good", lightText);
            warn = WidgetTheme.color(this.dark, darkPref, "warn", lightText);
            line = WidgetTheme.color(this.dark, darkPref, "line", lightText);
            fontScale = fontScaleOf(c);
        }
    }

    /**
     * 系统「字体大小」设置。`setTextSize(float)` 走的是 **sp**，会再乘一次这个系数；
     * 我们的排版（固定行高 14/18/48dp、胶囊高度、`maxLines=1`）是按 1.0 标定的，
     * 用户把系统字体调到 1.3 之后文字会撑破行高被裁（官方 WT-4：content is cropped）。
     *
     * 处理方式：按 `1/fontScale` 反算，让**最终落到屏幕上的字号仍然等于设计值**。
     * 这是 widget 的常规做法——桌面组件是"标定过的版面"，不是可重排的正文，
     * 跟随系统字体放大只会把内容挤出容器。
     */
    static float fontScaleOf(Context c) {
        try {
            float scale = c.getResources().getConfiguration().fontScale;
            return Float.isFinite(scale) && scale > 0.1f ? scale : 1f;
        } catch (RuntimeException ignored) {
            return 1f;
        }
    }

    /**
     * 宿主适配**不再缩放字号**（2026-10-29）。
     *
     * 官方 widget 质量规范 WL-4 明写 "Don't scale text and icons linearly."：
     * 线性缩放字号的后果是同一个小部件在不同 ROM 上字号跳变（34sp 掉到 30sp），
     * 既不可读、又让"大小不统一"从字号上再暴露一次。
     * 现在字号由 {@link #textSp} 按档位固定（断点式），缩放只作用于间距与固定行高，
     * 见 {@code WidgetTheme.applyContentSizing}。
     */
    static void applyTextSizing(RemoteViews rv, WidgetTheme.Size size, float scale) {
        // 保留方法签名：离线回归与预览路径仍按"字号=名义值"校验，这个方法现在是恒等变换。
    }

    private static int textSp(WidgetTheme.Size size, int id) {
        if (id == R.id.w_soc) return socSp(size);
        if (id == R.id.w_title) return size == WidgetTheme.Size.S2 ? 9 : size == WidgetTheme.Size.W4x2 ? 10 : 11;
        if (id == R.id.w_unit) return size == WidgetTheme.Size.S1 ? 9 : size == WidgetTheme.Size.W4x2 ? 10 : 12;
        // 电压：四档统一 9~10sp。4×4 原来给 11sp，但它和"未充电"同属辅助行，
        // 10sp 与另一行更齐；1×1 是百分比后的小尾巴，9sp 刚好。
        if (id == R.id.w_voltage) {
            return size == WidgetTheme.Size.W4x4 ? 10 : size == WidgetTheme.Size.S2 ? 10 : 9;
        }
        // 4×4 的充电状态重做后是 10sp 辅助行（原来 11sp 与 40sp 百分比抢视觉）。
        if (id == R.id.w_charge) {
            return size == WidgetTheme.Size.S2 ? 11 : size == WidgetTheme.Size.W4x2 ? 9 : size == WidgetTheme.Size.W4x4 ? 10 : 11;
        }
        if (id == R.id.w_updated) return size == WidgetTheme.Size.W4x4 ? 9 : 8;
        if (id == R.id.w_refresh) return size == WidgetTheme.Size.W4x4 ? 10 : 8;
        if (id == R.id.w_lock || id == R.id.w_seat) {
            return size == WidgetTheme.Size.W4x2 ? 9 : 10;
        }
        if (id == R.id.w_online) return 10;
        if (id == R.id.w_range) return size == WidgetTheme.Size.S2 ? 11 : size == WidgetTheme.Size.W4x2 ? 13 : 21;
        if (id == R.id.w_goal) return size == WidgetTheme.Size.S2 ? 10 : 12;
        // 2×2 单格和 4×2 双列：标签小、数值大。
        if (id == R.id.w_mid_today_label || id == R.id.w_mid_tire_label) return 9;
        if (id == R.id.w_mid_today || id == R.id.w_mid_tire) return size == WidgetTheme.Size.S2 ? 11 : 13;
        // 4×4 六个通用统计槽位：数值 16sp、标签与单位 10sp（内容由用户配置决定，字号统一）。
        for (int v : STAT_VALUE_IDS) if (id == v) return 15;
        for (int l : STAT_LABEL_IDS) if (id == l) return 10;
        for (int u : STAT_UNIT_IDS) if (id == u) return 10;
        if (id == R.id.w_btn_unlock || id == R.id.w_btn_lock
                || id == R.id.w_btn_horn || id == R.id.w_btn_seat) {
            return size == WidgetTheme.Size.W4x4 ? 11 : 10;
        }
        return 0;
    }

    private static int socSp(WidgetTheme.Size s) {
        switch (s) {
            case S1: return 26;
            case S2: return 34;
            case W4x2: return 30;
            default: return 40;
        }
    }

    private static int stateColor(T t, NativeStore.Status s, boolean hasData) {
        if (!hasData) return t.muted;
        if (s.online == 0) return t.warn;
        if (s.chargeKnown && s.charge == 2) return t.good;
        if (s.chargeKnown && s.charge == 1) return t.accent;
        return t.muted;
    }

    /**
     * 「这个档位的布局里有没有这个 view」。
     *
     * RemoteViews 没有 view 存在性查询，所以以前写成 `viewId != 0`——那**永远为 true**，
     * 等于这段判断不存在：往 1×1 布局里 setText(w_title) / setVisibility(w_lock) 全都发给了
     * 一个不存在的 id，系统静默忽略。结果是"改布局删掉一个 id，代码一句不报，那部分就那么没了"，
     * 排查时完全看不出线索（注释还写着"缺的就当没有"，跟实现对不上）。
     *
     * 现在按布局档位真查：每档维护一份 id 集合（和 res/layout/widget_*.xml 对齐）。
     * 加/删布局里的 id 时**必须同步改这里**，否则这段判断又会退化成"永远 true/false"。
     */
    static boolean has(WidgetTheme.Size size, int viewId) {
        return viewId != 0 && IDS.get(size).contains(viewId);
    }

    /** 各档布局实际拥有的 id（与 res/layout/widget_1x1|2x2|4x2|4x4.xml 一一对应）。 */
    private static final Map<WidgetTheme.Size, Set<Integer>> IDS = new HashMap<>();

    static {
        Set<Integer> s1 = new HashSet<>(Arrays.asList(
                R.id.w_host, R.id.w_root, R.id.w_soc, R.id.w_unit, R.id.w_progress,
                R.id.w_voltage));
        Set<Integer> s2 = new HashSet<>(Arrays.asList(
                R.id.w_host, R.id.w_root, R.id.w_header, R.id.w_header_content, R.id.w_title,
                R.id.w_updated, R.id.w_hero, R.id.w_soc, R.id.w_unit, R.id.w_voltage,
                R.id.w_progress, R.id.w_charge_row, R.id.w_charge, R.id.w_controls,
                R.id.w_mid, R.id.w_mid_today_label, R.id.w_mid_today, R.id.w_lock, R.id.w_seat));
        Set<Integer> w42 = new HashSet<>(Arrays.asList(
                R.id.w_host, R.id.w_root, R.id.w_header, R.id.w_header_spacer, R.id.w_title,
                R.id.w_lock, R.id.w_seat, R.id.w_updated, R.id.w_refresh,
                R.id.w_hero, R.id.w_energy, R.id.w_soc, R.id.w_unit, R.id.w_voltage,
                R.id.w_charge, R.id.w_progress,
                R.id.w_mid, R.id.w_mid_today_label, R.id.w_mid_today,
                R.id.w_mid_tire_label, R.id.w_mid_tire,
                R.id.w_car_box, R.id.w_car,
                R.id.w_controls, R.id.w_btn_unlock, R.id.w_btn_lock, R.id.w_btn_horn, R.id.w_btn_seat));
        Set<Integer> w44 = new HashSet<>(Arrays.asList(
                R.id.w_host, R.id.w_root, R.id.w_header, R.id.w_status_row, R.id.w_title,
                R.id.w_updated, R.id.w_refresh,
                R.id.w_hero, R.id.w_energy, R.id.w_soc, R.id.w_unit, R.id.w_voltage,
                R.id.w_charge_row, R.id.w_charge, R.id.w_progress, R.id.w_car_box, R.id.w_car,
                R.id.w_lock, R.id.w_seat, R.id.w_online_dot, R.id.w_online,
                // 六格是通用槽位：加指标只改 WidgetStats，不再动这里。
                R.id.w_stats, R.id.w_stats_gap, R.id.w_stats_row2, R.id.w_after_stats_gap,
                R.id.w_stat0_label, R.id.w_stat0, R.id.w_stat0_unit,
                R.id.w_stat1_label, R.id.w_stat1, R.id.w_stat1_unit,
                R.id.w_stat2_label, R.id.w_stat2, R.id.w_stat2_unit,
                R.id.w_stat3_label, R.id.w_stat3, R.id.w_stat3_unit,
                R.id.w_stat4_label, R.id.w_stat4, R.id.w_stat4_unit,
                R.id.w_stat5_label, R.id.w_stat5, R.id.w_stat5_unit,
                R.id.w_controls, R.id.w_btn_unlock, R.id.w_btn_lock, R.id.w_btn_horn, R.id.w_btn_seat));
        for (Set<Integer> ids : Arrays.asList(s2, w42, w44)) {
            ids.addAll(Arrays.asList(R.id.w_goal, R.id.w_goal_progress, R.id.w_range));
        }
        IDS.put(WidgetTheme.Size.S1, s1);
        IDS.put(WidgetTheme.Size.S2, s2);
        IDS.put(WidgetTheme.Size.W4x2, w42);
        IDS.put(WidgetTheme.Size.W4x4, w44);
    }

    private static void text(RemoteViews rv, WidgetTheme.Size size, int id, String v, int color) {
        if (!has(size, id)) return;
        rv.setTextViewText(id, v == null ? "" : v);
        rv.setTextColor(id, color);
        // draw 与宿主适配共用字号来源，避免名义比例 1 的原生预览和选择器布局不一致。
        rv.setFloat(id, "setTextSize", textSp(size, id));
    }

    // ---------------- 文案组装 ----------------

    private static int onlineLabel(NativeStore.Status s, boolean hasData) {
        if (!hasData) return R.string.widget_state_unknown;
        if (s.online == 1) return R.string.widget_online;
        if (s.online == 0) return R.string.widget_offline;
        return R.string.widget_state_unknown;
    }

    private static String state(Context c, NativeStore.Status s, boolean hasData, boolean authFailed) {
        // 登录态失效时先说实话：否则微件会一直停在"未充电/已锁车"这种看起来正常的状态。
        if (authFailed) return c.getString(R.string.widget_auth_failed);
        if (!hasData) return c.getString(R.string.widget_no_data_compact);
        if (s.online == 0) return c.getString(R.string.widget_offline);
        if (s.chargeKnown) {
            // 「已充满」只认车机/服务端说的（StatusFeed 里 charge==2 来自 chargeStateStr 文案）。
            // 不再用 soc>=100 冒充：部分车型满电时就是"未充电"，硬画成已充满是替车机编状态。
            if (s.charge == 2) return c.getString(R.string.widget_full);
            if (s.charge == 1) return c.getString(R.string.widget_charging);
            return c.getString(R.string.widget_idle);
        }
        if (s.lock == 1) return c.getString(R.string.widget_locked);
        if (s.lock == 0) return c.getString(R.string.widget_unlocked);
        return c.getString(R.string.widget_state_unknown);
    }

    private static String voltage(Context c, NativeStore.Status s) {
        String v = s.voltageText == null ? "" : s.voltageText.trim();
        if (v.isEmpty() && s.voltage > 0) v = String.valueOf(s.voltage);
        if (v.isEmpty()) return "";
        // 车机偶尔会报 "0" / "0.0" / "--"：那不是电压，别显示成"电压 0 V"。
        String num = v.replaceAll("[^0-9.]", "");
        try {
            if (Double.parseDouble(num) <= 0) return "";
        } catch (Exception e) {
            return "";
        }
        return c.getString(R.string.widget_voltage, String.format(Locale.CHINA, "%.1f", Double.parseDouble(num)));
    }

    private static String lock(Context c, NativeStore.Status s) {
        if (s.lock == 1) return c.getString(R.string.widget_locked);
        if (s.lock == 0) return c.getString(R.string.widget_unlocked);
        return "";
    }

    /**
     * 未锁车/坐垫已锁这类胶囊状态。
     *
     * 「已锁车」「坐垫已锁」是名词短语；4×2 头部只有 14dp 高、9sp，
     * 放得下就正常显示，放不下（桌面给的卡片很小）就让 XML 的 ellipsize 收尾，
     * 不再强行缩字号——缩小后会低于可读下限。
     */
    private static String seat(Context c, NativeStore.Status s) {
        if (s.seat == 1) return c.getString(R.string.widget_seat_locked);
        if (s.seat == 0) return c.getString(R.string.widget_seat_unlocked);
        return "";
    }

    private static String tire(Context c, NativeStore.Status s) {
        if (s.tireFront < 0 && s.tireRear < 0) return "";
        String f = s.tireFront >= 0 ? trim1(s.tireFront) : "--";
        String r = s.tireRear >= 0 ? trim1(s.tireRear) : "--";
        return c.getString(R.string.widget_tire, f, r);
    }

    /** 「2.1 / 1.9」这种紧凑写法，单位由调用处的布局补，省掉每格重复的 bar。 */
    private static String tirePair(NativeStore.Status s) {
        if (s.tireFront < 0 && s.tireRear < 0) return "";
        String f = s.tireFront >= 0 ? trim1(s.tireFront) : "--";
        String r = s.tireRear >= 0 ? trim1(s.tireRear) : "--";
        return f + " / " + r;
    }

    private static String trim1(double v) {
        float r = Math.round(v * 10) / 10f;
        return (r == (long) r) ? String.valueOf((long) r) : String.valueOf(r);
    }

    static String km(int meters) {
        double v = meters / 1000.0;
        String one = String.format(Locale.CHINA, "%.1f", v);
        return one.endsWith(".0") ? one.substring(0, one.length() - 2) : one;
    }

    private static String minutes(Context c, int min) {
        if (min <= 0) return "";
        if (min < 60) return c.getString(R.string.widget_minutes, min);
        return c.getString(R.string.widget_minutes_h, min / 60, min % 60);
    }

    private static String power(Context c, NativeStore.Status s) {
        if (s.power <= 0) return "";
        long watts = (long) s.power * PanelStore.batteryDisplayScale(c, s.vin);
        if (watts >= 1000) return String.format(Locale.CHINA, "%.1f kW", watts / 1000.0);
        return watts + " W";
    }

    private static String time(Context c, NativeStore.Status s, long now) {
        String etaClock = etaClock(s.eta);
        if (!etaClock.isEmpty()) return c.getString(R.string.widget_eta, etaClock);
        int min = s.fullMin;
        long sampledAt = s.fullMinAt > 0 ? s.fullMinAt : s.updatedAt;
        if (min > 0 && min <= 12 * 60 && sampledAt > 0) {
            String clock = new SimpleDateFormat("HH:mm", Locale.CHINA)
                .format(new Date(sampledAt + min * 60_000L));
            return c.getString(R.string.widget_eta, clock);
        }
        if (s.charged != null && !s.charged.isEmpty()
            && !"-".equals(s.charged) && !"--".equals(s.charged)) {
            return c.getString(R.string.widget_charged, s.charged);
        }
        if (s.chargedMin > 0) {
            return c.getString(R.string.widget_charged, minutes(c, s.chargedMin));
        }
        return "";
    }

    private static boolean validEtaClock(String eta) {
        return !etaClock(eta).isEmpty();
    }

    private static String etaClock(String eta) {
        java.util.regex.Matcher clock = java.util.regex.Pattern
            .compile("(?:^|[^0-9])([0-2][0-9]:[0-5][0-9])(?:$|[^0-9])")
            .matcher(eta == null ? "" : eta);
        if (!clock.find()) return "";
        String value = clock.group(1);
        return Integer.parseInt(value.substring(0, 2)) < 24 ? value : "";
    }

    /** 1×1/2×2 只给短时间；大组件超过 30 分钟附带过期提示。 */
    private static String updatedForMode(Context c, NativeStore.Status s, int mode, boolean compact, long now) {
        if (s.updatedAt <= 0) return "";
        long age = now - s.updatedAt;
        if (age > 30 * 60_000L) {
            String stamp = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(s.updatedAt));
            return compact ? stamp : c.getString(R.string.widget_updated_stale, stamp);
        }
        if (mode == 1 || age < 0) {
            String stamp = new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date(s.updatedAt));
            return compact ? stamp : c.getString(R.string.widget_updated, stamp);
        }
        int minutes = (int) (age / 60_000L);
        if (minutes == 0) return c.getString(R.string.home_charge_just_now);
        return c.getResources().getQuantityString(R.plurals.home_charge_minutes_ago, minutes, minutes);
    }

    static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, CouiMainActivity.class)
            // 没有 SINGLE_TOP 时，standard 启动模式 + CLEAR_TOP 会把已有的 MainActivity 销毁重建，
            // 点一下微件就等于把 WebView 重新加载一遍（滚动位置/弹层全丢）。
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 200, i,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent refresh(Context c) {
        return refresh(c, 0);
    }

    private static PendingIntent refresh(Context c, int id) {
        Intent i = new Intent(c, WidgetRefreshReceiver.class).setAction(ACTION_REFRESH);
        if (id > 0) {
            // extras 不参与 PI 身份匹配；data 按实例隔离，点击时再读取它最新绑定的车。
            i.setData(new android.net.Uri.Builder().scheme("zeehowebnext").authority("widget")
                .appendPath(String.valueOf(id)).appendPath("refresh").build())
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        }
        return PendingIntent.getBroadcast(c, 400, i,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent action(Context c, String action, int id, String vin, NativeStore.Session session) {
        Intent i = new Intent(c, ActionActivity.class)
            // extras 不参与 PendingIntent 身份匹配；独立 data 防止最后一块微件覆盖其它车按钮。
            .setData(new android.net.Uri.Builder().scheme("zeehowebnext").authority("widget")
                .appendPath(String.valueOf(id)).appendPath(vin).appendPath(String.valueOf(session.epoch))
                .appendPath(String.valueOf(session.vehicleEpoch)).appendPath(action).build())
            .putExtra(ActionActivity.EXTRA_ACTION, action)
            .putExtra(ActionActivity.EXTRA_SECRET, NativeStore.shortcutSecret(c))
            .putExtra(ActionActivity.EXTRA_SOURCE, "widget")
            .putExtra(ActionActivity.EXTRA_WIDGET_ID, id)
            .putExtra(ActionActivity.EXTRA_VIN, vin)
            .putExtra(ActionActivity.EXTRA_EPOCH, session.epoch)
            .putExtra(ActionActivity.EXTRA_VEHICLE_EPOCH, session.vehicleEpoch)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(c, id, i,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
