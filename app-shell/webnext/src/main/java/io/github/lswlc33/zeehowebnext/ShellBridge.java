package io.github.lswlc33.zeehowebnext;

import android.appwidget.AppWidgetManager;
import java.util.concurrent.atomic.AtomicInteger;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.os.Build;
import android.webkit.JavascriptInterface;

import org.json.JSONObject;

/**
 * 注入给网页的原生桥。
 *
 * 页面是我们自己的构建（线上快照与仓库产物同一份），桥只暴露这几件事：
 *   - 安全区/主题/版本（原有）；
 *   - 把登录态和车辆摘要推给原生，供通知/小组件/自动任务使用；
 *   - App 专属的自动任务与后台同步设置；
 *   - 请求通知权限、打开系统设置。
 *
 * 不提供任意文件、任意 Intent、任意 URL 能力；同步下来的 token 只写应用私有 SharedPreferences。
 */
final class ShellBridge {

    private final MainActivity activity;
    private final WidgetPreview widgetPreview;

    ShellBridge(MainActivity activity) {
        this.activity = activity;
        this.widgetPreview = new WidgetPreview(activity);
    }

    /** CSS px 的四边安全区（WebView 里 env(safe-area-inset-*) 不报系统栏高度）。 */
    @JavascriptInterface
    public String insets() {
        return activity.insetsJson();
    }

    /** 页面主题变深/变浅：原生同步状态栏、导航栏图标明暗。 */
    @JavascriptInterface
    public void setDark(boolean dark) {
        activity.postSetDark(dark);
    }

    /** Optional capability: ordinary browsers and older shells use the web palette. */
    @JavascriptInterface
    public String dynamicColors() {
        return DynamicColors.read(activity);
    }

    @JavascriptInterface
    public void setThemeColors(boolean dark, String background) {
        if (background != null && background.matches("#[0-9a-fA-F]{6}")) {
            activity.postThemeColors(dark, background);
        }
    }

    /** 仅当前主文档可同步有限语义颜色；旧壳继续使用原来的两参主题桥。 */
    @JavascriptInterface
    public void setInductiveTheme(String json) {
        activity.postInductiveTheme(json);
    }

    @JavascriptInterface
    public String appVersion() {
        return activity.appVersionName();
    }

    /**
     * 当前车辆地址（逆地理）需要的应用身份：只读已安装官方 App 的证书摘要、包名与地图 Key。
     * 返回 {ok,version,key,identity,error}；key/identity 只在页面内存里用于 scode，
     * 不进日志、不进 Store、不落盘。失败时 error 是稳定短码（not_installed/no_key/no_identity/unavailable）。
     */
    @JavascriptInterface
    public String amapIdentity() {
        return AmapIdentity.read();
    }

    /** 线路影响全部发布资源；逻辑 origin 和原生私有库始终保持不变。 */
    @JavascriptInterface
    public int panelLineVersion() { return 1; }

    @JavascriptInterface
    public String panelLineInfo() { return activity.panelLineController().info(); }

    @JavascriptInterface
    public String beginPanelLine(String json) { return activity.panelLineController().begin(json); }

    @JavascriptInterface
    public String pollPanelLine(String ticket) { return activity.panelLineController().poll(ticket); }

    @JavascriptInterface
    public boolean cancelPanelLine(String ticket) { return activity.panelLineController().cancel(ticket); }

    /** 只读内存状态或排队纯 TCP 测速；手选地址必须已由当前网络测通。 */
    @JavascriptInterface
    public String marketRouteControl(String navigationId, String action, String choice) {
        return activity.marketRouteControl(safe(navigationId), safe(action), safe(choice));
    }

    /** 旧页面能力查询保留为无副作用入口，新版不再执行发布者认证。 */
    @JavascriptInterface
    public int releaseTrustVersion() { return 0; }

    @JavascriptInterface
    public boolean resignedUpdateException() { return false; }

    @JavascriptInterface
    public void requestResignedUpdateException(boolean enabled) { }

    /** 手动检查 APK 更新；返回 JSON（不弹原生框），由页面展示结果。 */
    @JavascriptInterface
    public String checkAppUpdate() {
        return UpdateChecker.query(activity);
    }

    /**
     * 异步手动检查 APK 更新：起后台任务立即返回，页面用 {@link #pollAppUpdate()} 轮询取果。
     * 同步版（上面那个）会让 JS 主线程冻在网络超时上，新页面不再调用。
     */
    @JavascriptInterface
    public void beginAppUpdate() {
        UpdateChecker.beginQuery(activity);
    }

    /** 取一次异步 APK 检查的结果：{done, json?}。 */
    @JavascriptInterface
    public String pollAppUpdate() {
        return UpdateChecker.pollQuery();
    }

    /** 页面点了「下载软件」：走原生下载/校验/安装进度。 */
    @JavascriptInterface
    public void downloadAppUpdate() {
        UpdateChecker.downloadLatest(activity);
    }

    /** 手动检查页面版本；返回当前/远端 build，不下载。旧页面兜底用（同步网络，会冻 JS）。 */
    @JavascriptInterface
    public String checkPageUpdate() {
        return activity.checkPageUpdate();
    }

    /** 异步手动检查页面版本：起后台任务立即返回，页面用 {@link #pollPageUpdate()} 轮询取果。 */
    @JavascriptInterface
    public void beginPageUpdate() {
        activity.beginPageUpdate();
    }

    /** 取一次异步面板检查的结果：{done, json?}。 */
    @JavascriptInterface
    public String pollPageUpdate() {
        return activity.pollPageUpdate();
    }

    /**
     * 后台检查/下载的状态汇总（页面「数据与调试」的状态块与爱车页横条用）。
     *
     * 为什么要这个桥：后台静默检查在 MonitorService 里跑，结果只有 Log；用户不点进
     * 软件版本 / 面板版本就完全看不见「有没有更新」。把结果暴露给页面，用户一眼就知道。
     *
     * 返回：{app:{state,latestName,latestCode}, panel:{state,current,pending}}
     *   state: idle | checking | update | latest | ready（面板专用：已下好待重启）
     */
    @JavascriptInterface
    public String updateStatus() {
        return activity.updateStatusJson();
    }

    /** 页面点了爱车页那条「重启面板」横条：等同 restartPage，但只用于已有 pending 的场景。 */
    @JavascriptInterface
    public void applyPanelUpdate() {
        activity.postRestartPage();
    }

    /** 重启页面：有已下载快照就应用，否则先检查/下载再 reload。 */
    @JavascriptInterface
    public void restartPage() {
        activity.postRestartPage();
    }

    // ---- 电量历史异步取（2026-10-21）----
    // 同步桥 batteryHistory(range) 会让 JS 主线程停在调用行，直到原生解密+统计完（最长 31 天历史）。
    // 用户实测「点 24h/3d/7d/1 月要等 1 秒左右」就是这个同步调用。这里改成：
    //   beginBatteryHistory(range) → 立刻返回，后台线程算；
    //   pollBatteryHistory()       → 页面每 100ms 问一次，done=true 时带 json。
    // 结果按 range 缓存 60 秒（原生侧已有 REPORT_CACHE_MS，这里只是桥的调度）。
    private final java.util.concurrent.atomic.AtomicReference<String> battPending =
        new java.util.concurrent.atomic.AtomicReference<>("");
    private final java.util.concurrent.atomic.AtomicReference<String> battDone =
        new java.util.concurrent.atomic.AtomicReference<>("");
    private final java.util.concurrent.atomic.AtomicReference<String> battRangeReq =
        new java.util.concurrent.atomic.AtomicReference<>("");
    private final java.util.concurrent.ThreadPoolExecutor battIo =
        new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(2), work -> {
                Thread t = new Thread(work, "battery-history-report"); t.setDaemon(true); return t;
            }, new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    private volatile NativeStore.Session battActor;
    private volatile long battGeneration;
    private final java.util.concurrent.atomic.AtomicInteger battSerial =
        new java.util.concurrent.atomic.AtomicInteger(0);

    /** 开始异步取某个范围的电量历史；立刻返回，不阻塞 JS。 */
    @JavascriptInterface
    public void beginBatteryHistory(String range) {
        final String r = range == null ? "24h" : range;
        final int serial = battSerial.incrementAndGet();
        battRangeReq.set(r);
        battDone.set("");
        final NativeStore.Session actor = NativeStore.receiptSnapshot();
        final long generation = BatteryHistory.generation();
        battActor = actor; battGeneration = generation;
        if (actor == null) { battDone.set("{\"ok\":false,\"error\":\"stale_session\"}"); return; }
        try { battIo.execute(() -> {
            String json;
            try {
                json = BatteryHistory.report(activity, actor.vin, r);
                if (NativeStore.receiptState(actor) != 1 || generation != BatteryHistory.generation())
                    json = "{\"ok\":false,\"error\":\"stale_session\"}";
            } catch (Exception e) {
                json = "{\"ok\":false}";
            }
            if (serial == battSerial.get()) battDone.set(json);
        }); } catch (java.util.concurrent.RejectedExecutionException full) {
            battDone.set("{\"ok\":false,\"error\":\"history_busy\"}");
        }
    }

    /** 取异步结果：{"done":false} 或 {"done":true,"json":"..."}。 */
    @JavascriptInterface
    public String pollBatteryHistory() {
        String j = battDone.get();
        if (j == null || j.isEmpty()) return "{\"done\":false}";
        battDone.set("");
        if (NativeStore.receiptState(battActor) != 1 || battGeneration != BatteryHistory.generation())
            j = "{\"ok\":false,\"error\":\"stale_session\"}";
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("done", true);
            o.put("json", j);
        } catch (Exception ignored) {
            return "{\"done\":false}";
        }
        return o.toString();
    }

    /**
     * 通知分组开关（2026-10-21）：返回 {ok, groups:[{id,on}]}。
     * 页面「消息通知设置」子底栏据此画每一组的开关；id 与 NativeStore.N_* 常量一一对应。
     */
    @JavascriptInterface
    public String notifyGroups() {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String id : NativeStore.notifyGroupIds()) {
                org.json.JSONObject g = new org.json.JSONObject();
                g.put("id", id);
                g.put("on", NativeStore.notifyOn(activity, id));
                arr.put(g);
            }
            o.put("ok", true);
            o.put("groups", arr);
            o.put("allowed", Notify.allowed(activity));
        } catch (Exception ignored) {
            return "{\"ok\":false}";
        }
        return o.toString();
    }

    /** 写一组通知开关：value 为 "1"/"0"。关掉时顺手把该类已挂着的通知撤掉。 */
    @JavascriptInterface
    public void setNotifyGroup(String id, String value) {
        boolean on = "1".equals(value) || "true".equalsIgnoreCase(value);
        NativeStore.setNotifyOn(activity, id, on);
        if (!on) Notify.cancelGroup(activity, id);
        // 「后台常驻通知」这条是 startForeground 挂的：单靠 cancel 撤不掉（系统会立刻重新显示，
        // 因为前台服务必须带一条通知）。必须让服务自己退出/重进前台才真的生效——否则用户关了
        // 开关、通知还在，等于这个开关是假的（2026-10-26 复查）。
        if (NativeStore.N_SERVICE.equals(id)) MonitorService.refreshServiceNotificationNow(activity);
    }

    /**
     * App 专属电量历史。返回降采样后的 JSON（不会把整月原始记录塞进 JS）；
     * 浏览器没有这个桥，页面整块不渲染。range: 24h / 3d / 7d / 30d。
     */
    @JavascriptInterface
    public String batteryHistory(String range) {
        return BatteryHistory.report(activity, NativeStore.vin(activity), range);
    }

    /** 版本 1 要求网页身份载荷；旧无参桥不能被当作同一能力。 */
    @JavascriptInterface
    public int batteryOcvHistoryVersion() { return 1; }

    /** 电池 OCV 估算使用有界紧凑原始点，不复用时间桶降采样报告。 */
    @JavascriptInterface
    public String beginBatteryOcvHistory(String requestJSON) {
        return LocalStorageJobs.beginBatteryOcv(activity, requestJSON);
    }

    @JavascriptInterface
    public String pollBatteryOcvHistory(String ticket) {
        return LocalStorageJobs.poll("batteryOcv", ticket);
    }

    /** 旧页面兼容桥只返回当前已验证车主的当前段或最近结束段，不暴露全部车辆。 */
    @JavascriptInterface
    public String chargeLog() {
        try {
            NativeStore.Session captured = NativeStore.snapshot(activity);
            JSONObject history = new JSONObject(ChargeLog.historySnapshot(activity, captured));
            if (!history.optBoolean("ok", false) || !NativeStore.sameAccount(activity, captured)
                || !NativeStore.sameVehicle(activity, captured)) return "{\"ok\":false}";
            JSONObject segment = history.optJSONObject("current");
            org.json.JSONArray sessions = history.optJSONArray("sessions");
            if (segment == null && sessions != null && sessions.length() > 0) segment = sessions.optJSONObject(0);
            org.json.JSONArray points = segment == null ? null : segment.optJSONArray("pts");
            JSONObject vins = new JSONObject();
            vins.put(captured.vin, points == null ? new org.json.JSONArray() : points);
            return new JSONObject().put("ok", true).put("vins", vins).toString();
        } catch (Exception ignored) {
            return "{\"ok\":false}";
        }
    }

    /** 完整充电账本异步读取；请求冻结选车与车主身份，不在 JS 桥线程读历史文件。 */
    @JavascriptInterface
    public String beginChargeHistory(String json) {
        return LocalStorageJobs.beginChargeHistory(activity, "read", json);
    }

    @JavascriptInterface
    public String beginClearChargeHistory(String json) {
        return LocalStorageJobs.beginChargeHistory(activity, "clear", json);
    }

    @JavascriptInterface
    public String pollChargeHistory(String ticket) {
        return LocalStorageJobs.poll("chargeHistory", ticket);
    }

    /** 图片保存只接受有界的图片字节和文件名；不提供任意 URL 或路径下载。 */
    @JavascriptInterface
    public String imageExportInfo() {
        return ImageExport.info(activity);
    }

    @JavascriptInterface
    public String beginImageExport(String op, String json) {
        return LocalStorageJobs.beginImageExport(activity, op, json);
    }

    @JavascriptInterface
    public String pollImageExport(String ticket) {
        return LocalStorageJobs.poll("imageExport", ticket);
    }

    /**
     * 某个时间窗（毫秒）里的电量采样，给单次行程的速度曲线叠加电量线用。
     * 和 batteryHistory 的区别：那边按 24h/3d/7d/30d 分桶降采样，这边要"这段行程覆盖到的
     * 每一条原始采样"，否则一条 10 分钟的行程只剩一两个点，画不出曲线。
     * 浏览器没有这个桥，页面就不画叠线（只留速度曲线）。
     */
    @JavascriptInterface
    public String batterySpan(long from, long to) {
        return BatteryHistory.spanReport(activity, NativeStore.vin(activity), from, to);
    }

    @JavascriptInterface
    public String beginBatterySpan(long from, long to) {
        return LocalStorageJobs.beginBatterySpan(activity, from, to);
    }

    @JavascriptInterface
    public String pollBatterySpan(String ticket) {
        return LocalStorageJobs.poll("batterySpan", ticket);
    }

    /** 返回不透明 ticket；真正的 RemoteViews 渲染异步排到 UI 线程，不阻塞 JS 桥。 */
    @JavascriptInterface
    public String beginWidgetPreview(int id, String size) {
        return widgetPreview.begin(id, size);
    }

    /** done=false 时稍后再取；done=true/ok=true 带 PNG base64、像素尺寸和数据来源说明。 */
    @JavascriptInterface
    public String pollWidgetPreview(String ticket) {
        return widgetPreview.poll(ticket);
    }

    private void invalidateWidgetPreview() {
        widgetPreview.configurationChanged();
    }

    private long widgetPreviewRevision() {
        return widgetPreview.currentRevision();
    }

    /**
     * 小组件设置的读入口：返回 JSON，页面自己渲染成设置卡。
     *
     * 字段：vin（当前指定的 VIN，空=跟随）、dark（-1/0/1）、showName、showTime、
     *      timeMode（0 相对/1 绝对/2 不显示）、tap（0 打开面板/1 只刷新）、currentVin（页面当前车）。
     */
    /**
     * 取某个实例（appWidgetId）的设置；id=0 表示「全局默认 / 第一块」。
     *
     * ⚠️ **不要用重载**（2026-10-20 踩过）：`@JavascriptInterface` 对同名重载的支持不可靠，
     * 实测 JS 侧只能看到一个，调用另一个会抛「not a function」——表现就是整张卡片渲染不出来。
     * 现在每个签名一个独立名字：widgetSettingsFor(id) / widgetSettings()。
     */
    /** 无参别名（老页面兼容）。名字必须与带参那个不同，原因见下。 */
    @JavascriptInterface
    public String widgetSettings() {
        return widgetSettingsFor(0);
    }

    @JavascriptInterface
    public String widgetSettingsFor(int id) {
        JSONObject o = new JSONObject();
        try {
            synchronized (NativeStore.LOCK) {
                if (id < 0 || (id > 0 && !NativeStore.widgetBound(activity, id))) {
                    o.put("ok", false).put("id", id).put("error", "unbound_id");
                    return o.toString();
                }
                AppWidgetManager manager = AppWidgetManager.getInstance(activity);
                o = widgetSettingsSnapshot(id, manager);
                o.put("ok", true);
                o.put("currentVin", NativeStore.vin(activity));
                o.put("currentName", NativeStore.name(activity));
                org.json.JSONArray ids = new org.json.JSONArray();
                org.json.JSONArray instances = new org.json.JSONArray();
                for (int widgetId : NativeStore.widgetIds(activity)) {
                    JSONObject instance = widgetSettingsSnapshot(widgetId, manager);
                    // 枚举和读取之间桌面可能已移除组件；只回传仍绑定当前四 provider 的真实实例。
                    if (!instance.optBoolean("bound", false)) continue;
                    ids.put(widgetId);
                    instances.put(instance);
                }
                o.put("ids", ids);
                o.put("instances", instances);
                if (id == 0) o.put("bound", ids.length() > 0);
                o.put("extraLimit", Poller.MAX_EXTRA_VINS + 1);
                o.put("extraRoundRobin", true);
                o.put("usedVins", new org.json.JSONArray(NativeStore.widgetVins(activity)));
            }
        } catch (Exception e) {
            try { o.put("ok", false).put("error", e.getClass().getSimpleName()); } catch (Exception ignored) { }
        }
        return o.toString();
    }

    /** 编辑与预览共用只读快照：每个实例按自己的覆盖值和实际 VIN 读，绝不改登录态/发请求。 */
    private JSONObject widgetSettingsSnapshot(int id, AppWidgetManager manager) throws org.json.JSONException {
        return widgetSettingsSnapshot(id, manager, null);
    }

    /**
     * @param sizeOverride 为 null 时用实例真实尺寸（id=0 就是空）；4×2 / 4×4 的全局默认
     *                     由调用方显式指定，因为它们没有实例可问。
     */
    private JSONObject widgetSettingsSnapshot(int id, AppWidgetManager manager, String sizeOverride)
            throws org.json.JSONException {
        JSONObject o = new JSONObject();
        String effectiveVin = NativeStore.widgetEffectiveVin(activity, id);
        String name = NativeStore.vehicleName(activity, effectiveVin);
        AppWidgetProviderInfo info = id > 0 ? manager.getAppWidgetInfo(id) : null;
        String size = sizeOverride != null ? sizeOverride
            : (info == null ? "" : WidgetProviders.sizeForProvider(activity, info.provider));
        o.put("id", id);
        o.put("previewRevision", widgetPreviewRevision());
        o.put("vin", NativeStore.widgetVin(activity, id));
        o.put("effectiveVin", effectiveVin);
        o.put("name", name);
        o.put("vehicleName", name);
        o.put("size", size);
        o.put("provider", info == null || info.provider == null ? "" : info.provider.getClassName());
        o.put("label", info == null ? "" : info.loadLabel(activity.getPackageManager()));
        o.put("bound", !size.isEmpty());
        o.put("dark", NativeStore.widgetDark(activity, id));
        // 网页按能力显示新增主题；旧壳缺字段时继续只提供原有三档。
        o.put("supportedDarkModes", new org.json.JSONArray(java.util.Arrays.asList(-1, 0, 1, 2, 3)));
        o.put("showName", NativeStore.widgetShowName(activity, id));
        o.put("showTime", NativeStore.widgetShowTime(activity, id));
        o.put("timeMode", NativeStore.widgetTimeMode(activity, id));
        o.put("tap", NativeStore.widgetTap(activity, id));
        o.put("hideSeatStatus", NativeStore.hideSeatStatusFor(activity, effectiveVin));
        o.put("hideSeatCushion", NativeStore.hideSeatCushionFor(activity, effectiveVin));
        // 4×4 统计格的自定义：可选指标表 + 当前顺序 + 是否仍是默认排版。
        // 页面只认 id 与标题，取值/判空全在原生（避免两端口径漂移）。
        org.json.JSONArray fields = new org.json.JSONArray();
        for (WidgetStats.Field f : WidgetStats.ALL) {
            if (f.retired) continue;
            fields.put(new JSONObject().put("id", f.id).put("title", f.title(activity)));
        }
        o.put("statFields", fields);
        // 尺寸知道自己有几格：4×2 两格、4×4 六格、1×1 / 2×2 没有可配置位。
        // 页面只认 statSlots，不再硬编码"六格"。
        int slots = NativeStore.statSlots(size);
        o.put("statSlots", slots);
        java.util.List<String> stats = slots > 0
            ? NativeStore.widgetStats(activity, id, size) : new java.util.ArrayList<String>();
        o.put("stats", new org.json.JSONArray(stats));
        o.put("statsDefault", WidgetStats.isDefault(stats, slots));
        // 只按有效 VIN 取带账号 epoch 校验的快照；没有 B 的快照就未知，不能拿当前 A 顶上。
        NativeStore.Status s = NativeStore.statusFor(activity, effectiveVin);
        JSONObject status = new JSONObject();
        status.put("vin", effectiveVin);
        status.put("state", s == null ? "unknown" : "snapshot");
        status.put("updatedAt", s == null ? 0 : s.updatedAt);
        status.put("soc", s == null ? -1 : s.soc);
        status.put("charging", s == null || !s.chargeKnown ? -1 : s.charge);
        status.put("chargeKnown", s != null && s.chargeKnown);
        status.put("power", s == null ? -1 : s.power);
        status.put("voltage", s != null && Double.isFinite(s.voltage) ? s.voltage : JSONObject.NULL);
        status.put("voltageText", s == null ? "" : s.voltageText);
        status.put("lock", s == null ? -1 : s.lock);
        status.put("seat", s == null ? -1 : s.seat);
        status.put("online", s == null ? -1 : s.online);
        o.put("status", status);
        return o;
    }

    /** 恢复默认仅清配置，不是删除桌面组件；独立桥名避免 JavascriptInterface 重载失效。 */
    @JavascriptInterface
    public String resetWidgetSettings(int id) {
        JSONObject o = new JSONObject();
        try {
            synchronized (NativeStore.LOCK) {
                if (id < 0 || (id > 0 && !NativeStore.widgetBound(activity, id))) {
                    return o.put("ok", false).put("id", id).put("error", "unbound_id").toString();
                }
                NativeStore.clearWidgetConfig(activity, id);
                invalidateWidgetPreview();
            }
            activity.runOnUiThread(() -> WidgetProviders.updateAll(activity));
            o.put("ok", true).put("id", id).put("error", "");
        } catch (Exception e) {
            try { o.put("ok", false).put("error", e.getClass().getSimpleName()); } catch (Exception ignored) { }
        }
        return o.toString();
    }

    private volatile String widgetAddResult =
        "{\"ok\":false,\"supported\":false,\"queued\":false,\"requested\":false,\"state\":\"idle\"}";
    private final java.util.concurrent.atomic.AtomicLong widgetAddSequence =
        new java.util.concurrent.atomic.AtomicLong();

    /** 仅排 UI 请求，不等 UI/用户确认；requested 只有系统 API 真的接受请求后才为 true。 */
    @JavascriptInterface
    public String requestAddWidget(String size) {
        long sequence = widgetAddSequence.incrementAndGet();
        String requestedSize = safe(size);
        Class<? extends BaseWidget> provider = WidgetProviders.classForSize(requestedSize);
        if (provider == null) return recordWidgetAddResult(sequence,
            widgetAddJson(requestedSize, "", false, false, false, "error", "unknownsize"));
        String providerName = provider.getName();
        if (Build.VERSION.SDK_INT < 26) {
            return recordWidgetAddResult(sequence,
                widgetAddJson(requestedSize, providerName, false, false, false, "unsupported", "unsupported"));
        }
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(activity);
            if (!manager.isRequestPinAppWidgetSupported()) {
                return recordWidgetAddResult(sequence,
                    widgetAddJson(requestedSize, providerName, false, false, false, "unsupported", "unsupported"));
            }
            String queued = widgetAddJson(requestedSize, providerName, true, true, false, "queued", "");
            recordWidgetAddResult(sequence, queued);
            // JavaBridge 线程不能等待主线程：WebView 的 JS 正在等桥返回，双向等待会死锁。
            activity.runOnUiThread(() -> {
                String result;
                if (!AppState.foreground || activity.isFinishing() || activity.isDestroyed()) {
                    result = widgetAddJson(requestedSize, providerName, true, false, false, "error", "not_foreground");
                } else {
                    try {
                        boolean supported = manager.isRequestPinAppWidgetSupported();
                        boolean requested = supported && manager.requestPinAppWidget(
                            new ComponentName(activity, provider), null, null);
                        // true 仅表示请求已发往桌面，用户仍须在系统确认，不代表组件已添加。
                        result = widgetAddJson(requestedSize, providerName, supported, false, requested,
                            requested ? "requested" : supported ? "rejected" : "unsupported",
                            requested ? "" : supported ? "request_rejected" : "unsupported");
                    } catch (Exception e) {
                        result = widgetAddJson(requestedSize, providerName, true, false, false, "error", e.getClass().getSimpleName());
                    }
                }
                recordWidgetAddResult(sequence, result);
            });
            return queued;
        } catch (Exception e) {
            return recordWidgetAddResult(sequence,
                widgetAddJson(requestedSize, providerName, false, false, false, "error", e.getClass().getSimpleName()));
        }
    }

    private String recordWidgetAddResult(long sequence, String result) {
        if (widgetAddSequence.get() == sequence) widgetAddResult = result;
        return result;
    }

    /** 只读最近一次 UI 请求结果；不是后台创建入口，也不需要轮询车辆真实接口。 */
    @JavascriptInterface
    public String widgetAddStatus() {
        return widgetAddResult;
    }

    private static String widgetAddJson(String size, String provider, boolean supported,
                                        boolean queued, boolean requested, String state, String error) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", queued || requested).put("supported", supported).put("queued", queued)
                .put("requested", requested).put("state", state).put("size", size)
                .put("provider", provider).put("error", error);
        } catch (Exception ignored) { }
        return o.toString();
    }

    /**
     * 写入 4×4 统计格的指标顺序（逗号分隔的 WidgetStats id）。
     *
     * 为什么不复用 setWidgetSettingFor 的字符串通道：那个通道按"标量字段"设计，
     * 未知 key 一律拒绝；列表语义塞进去会让脏数据更难排查。
     * 返回值只表示"确实写进去了"，页面仍须回读确认（与本文件其它 void/boolean 写桥同一约定）。
     */
    @JavascriptInterface
    public boolean setWidgetStats(int id, String csv) {
        if (id < 0 || (id > 0 && !NativeStore.widgetBound(activity, id))) return false;
        java.util.List<String> ids = new java.util.ArrayList<>();
        if (csv != null) for (String part : csv.split(",")) {
            String v = part.trim();
            if (!v.isEmpty()) ids.add(v);
        }
        synchronized (NativeStore.LOCK) {
            if (!NativeStore.setWidgetStats(activity, id, ids)) return false;
            invalidateWidgetPreview();
        }
        activity.runOnUiThread(() -> {
            WidgetProviders.updateAll(activity);
        });
        return true;
    }

    /**
     * 按尺寸读写统计格配置（2026-10-29 加）：4×2 只有两格、4×4 有六格，
     * 全局默认（id=0）也要分尺寸存，所以读取必须带上尺寸。
     * 同样避开重载——每个签名一个独立方法名。
     *
     * 放在写区而不是快照区：这两个方法会写偏好、刷新桌面，widget-editor-native-smoke
     * 把快照段（widgetSettings() … resetWidgetSettings）当作纯只读路径来校验，混进去会报警。
     */
    @JavascriptInterface
    public String widgetSettingsForSize(int id, String size) {
        JSONObject o = new JSONObject();
        try {
            synchronized (NativeStore.LOCK) {
                String normalized = "4x2".equals(size) ? "4x2" : ("4x4".equals(size) ? "4x4" : "");
                if (normalized.isEmpty()) {
                    return o.put("ok", false).put("id", id).put("error", "bad_size").toString();
                }
                if (id < 0 || (id > 0 && !NativeStore.widgetBound(activity, id))) {
                    return o.put("ok", false).put("id", id).put("error", "unbound_id").toString();
                }
                AppWidgetManager manager = AppWidgetManager.getInstance(activity);
                if (id > 0) {
                    // 实例的真实尺寸必须与请求一致，否则页面会把 4×4 的六格写进 4×2 的键。
                    AppWidgetProviderInfo info = manager.getAppWidgetInfo(id);
                    String real = info == null ? "" : WidgetProviders.sizeForProvider(activity, info.provider);
                    if (!normalized.equals(real)) {
                        return o.put("ok", false).put("id", id).put("error", "size_mismatch").toString();
                    }
                }
                o = widgetSettingsSnapshot(id, manager, normalized);
                o.put("ok", true);
            }
        } catch (Exception e) {
            try { o.put("ok", false).put("error", e.getClass().getSimpleName()); } catch (Exception ignored) { }
        }
        return o.toString();
    }

    @JavascriptInterface
    public boolean setWidgetStatsForSize(int id, String size, String csv) {
        try {
            String normalized = "4x2".equals(size) ? "4x2" : ("4x4".equals(size) ? "4x4" : "");
            if (normalized.isEmpty()) return false;
            synchronized (NativeStore.LOCK) {
                if (id < 0 || (id > 0 && !NativeStore.widgetBound(activity, id))) return false;
                if (id > 0) {
                    AppWidgetProviderInfo info = AppWidgetManager.getInstance(activity).getAppWidgetInfo(id);
                    String real = info == null ? "" : WidgetProviders.sizeForProvider(activity, info.provider);
                    if (!normalized.equals(real)) return false;
                }
                java.util.List<String> ids = new java.util.ArrayList<>();
                if (csv != null) for (String part : csv.split(",")) {
                    String fieldId = part.trim();
                    if (!fieldId.isEmpty()) ids.add(fieldId);
                }
                if (!NativeStore.setWidgetStats(activity, id, normalized, ids)) return false;
                invalidateWidgetPreview();
            }
            activity.runOnUiThread(() -> WidgetProviders.updateAll(activity));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 写入小组件设置。key: vin / dark / showName / showTime / timeMode / tap。
     * 写完立刻刷新所有小组件，用户不用等下一轮轮询。
     */
    /** 写某个实例的设置；id=0 写全局默认。同样避开重载，见 widgetSettingsFor 的注释。 */
    /** 两参别名（老页面兼容）。 */
    @JavascriptInterface
    public void setWidgetSetting(String key, String value) {
        setWidgetSettingFor(0, key, value);
    }

    @JavascriptInterface
    public void setWidgetSettingFor(int id, String key, String value) {
        if (id < 0 || (id > 0 && !NativeStore.widgetBound(activity, id))) return;
        String k = safe(key);
        String v = safe(value);
        boolean vinChanged;
        switch (k) {
            case "vin": case "dark": case "showName": case "showTime": case "timeMode": case "tap":
                synchronized (NativeStore.LOCK) {
                    String before = NativeStore.widgetVin(activity, id);
                    NativeStore.setWidgetFor(activity, id, k, v);
                    vinChanged = "vin".equals(k) && !before.equals(NativeStore.widgetVin(activity, id));
                    invalidateWidgetPreview();
                }
                break;
            default: return;
        }
        activity.runOnUiThread(() -> WidgetProviders.updateAll(activity));
        if (vinChanged) {
            // JS bridge 只写配置；强制轮询交后台线程，复用 RUNNING/PENDING_FORCE 合并并发刷新。
            final android.content.Context app = activity.getApplicationContext();
            new Thread(() -> {
                try {
                    Poller.pollNow(app);
                } finally {
                    WidgetProviders.updateAll(app);
                    MonitorService.start(app);
                }
            }, "widget-vin-refresh").start();
        }
    }

    private static int parseInt(String v, int def) {
        try { return Integer.parseInt(v.trim()); } catch (Exception e) { return def; }
    }
    /**
     * 网页每次 load 后同步登录态。token/vin 任一为空都会让后台服务停下；
     * 换 token（重新登录）时 NativeStore 会清掉旧车的摘要和登录失效标记。
     */
    @JavascriptInterface
    public long syncSession(String token, String uid, String vin, String name) {
        String t = safe(token), u = safe(uid), v = safe(vin), n = safe(name);
        NativeStore.Session session = NativeStore.updateSession(activity, t, u, v, n);
        return applySession(session);
    }

    /** 当前账号供消息/任务，车辆所属账号供车况/车控；不能拿车主身份覆盖整套登录态。 */
    @JavascriptInterface
    public long syncSessionV2(String json) {
        try {
            NativeStore.Session session = NativeStore.updateSessionV2(activity, new JSONObject(json));
            return applySession(session);
        } catch (Exception malformed) {
            return 0L;
        }
    }

    /** 首屏一次提交会话与摘要；只有后台确认的真实 frame 才能授权后续历史/配对读取。 */
    @JavascriptInterface
    public String beginPageSync(String json) {
        return PageSyncJobs.begin(this, json);
    }

    @JavascriptInterface
    public String pollPageSync(String ticket) {
        return PageSyncJobs.poll(ticket);
    }

    void invalidatePageSync() {
        PageSyncJobs.cancel(this);
    }

    /** 只由 page-sync worker 调用；原会话、车主路由和摘要校验仍在同一身份临界区内。 */
    long commitPageSync(JSONObject json, JSONObject status, java.util.function.BooleanSupplier current) throws Exception {
        synchronized (NativeStore.LOCK) {
            if (!current.getAsBoolean()) return 0L;
            // 坏摘要不能先切账号再报错；尤其要按合法路由预判 NativeStore 实际会接受的车主。
            PageSyncJobs.validateStatus(json, status);
            if (!current.getAsBoolean()) return 0L;
            NativeStore.Session session = NativeStore.updateSessionV2(activity, json);
            // 新票据在等锁时就能取代旧请求；已经开始的原子会话提交不倒退，但旧回执不能再授权。
            if (!current.getAsBoolean() || session == null) return 0L;
            if (status != null) {
                if (!session.vin.equals(status.optString("vin", ""))
                    || (status.has("accountId") && !session.accountId.equals(status.optString("accountId", "")))
                    || (status.has("uid") && !session.uid.equals(String.valueOf(status.opt("uid"))))
                    || (status.has("vehicleAccountId") && (!(status.opt("vehicleAccountId") instanceof String)
                        || !session.vehicleAccountId.equals(status.optString("vehicleAccountId", ""))))) {
                    throw new java.io.IOException("invalid_status");
                }
                status.put("sessionId", session.vehicleEpoch);
                // 无 VIN 的已登录账号仍可同步消息域；车辆域由 StatusFeed 原守门独立拒绝。
                syncPageStatus(status, session);
            }
            if (!current.getAsBoolean()) return 0L;
            return applySession(session);
        }
    }

    /** commitPageSync 已持身份锁；偏好和摘要捕获同一会话，重绘交给 applySession 的后台队列。 */
    private void syncPageStatus(JSONObject status, NativeStore.Session session) {
        if ((status.has("seatHideModesVins") || status.has("hideSeatStatusVins")) && !session.vin.isEmpty()) {
            boolean changed = status.has("seatHideModesVins")
                ? NativeStore.syncSeatHideModesVins(activity, status.optJSONObject("seatHideModesVins"))
                : NativeStore.syncHideSeatStatusVins(activity, status.optJSONObject("hideSeatStatusVins"));
            if (changed) invalidateWidgetPreview();
        }
        // 不能 runOnUiThread(updateAll)：主线程会再次等电量历史/小组件的大锁，异步桥就白做了。
        StatusFeed.pageAsync(activity, status.toString());
    }

    /** 当前车辆立绘的展示投影；不提供图片选择入口，不写小组件实例配置。 */
    @JavascriptInterface
    public String syncWidgetCar(String json) {
        final android.content.Context app = activity.getApplicationContext();
        final WebCache.Navigation navigation = activity.panelLineNavigation();
        if (navigation == null) return "";
        final java.lang.ref.WeakReference<ShellBridge> owner = new java.lang.ref.WeakReference<>(this);
        return WidgetCar.beginCustom(app, json, navigation.id, () -> {
            ShellBridge bridge = owner.get();
            return bridge != null && bridge.activity.panelLineDocumentCurrent(navigation);
        }, () -> {
            ShellBridge bridge = owner.get();
            if (bridge != null) bridge.invalidateWidgetPreview();
            AppWidgetManager manager = AppWidgetManager.getInstance(app);
            for (Class<? extends BaseWidget> type : WidgetProviders.allClasses()) BaseWidget.updateProvider(app, manager, type);
        });
    }

    @JavascriptInterface
    public String pollWidgetCar(String ticket) { return WidgetCar.pollCustom(ticket); }

    /** 网页只在偏好事务成功后提示；桥线程不读盘、不等身份锁，快速连点合并到后台队列。 */
    @JavascriptInterface
    public void refreshBatteryDisplay() {
        final android.content.Context app = activity.getApplicationContext();
        final java.lang.ref.WeakReference<ShellBridge> owner = new java.lang.ref.WeakReference<>(this);
        BATTERY_DISPLAY_IO.execute(() -> {
            PanelStore.warmBatteryDisplay(app);
            ShellBridge bridge = owner.get();
            if (bridge != null) bridge.invalidateWidgetPreview();
            redrawBatteryDisplay(app);
        });
    }

    /** 原生设置保存成功后共用仅重绘路径，不触发任务、请求或权限申请。 */
    static void refreshNativeBatteryDisplay(android.content.Context context) {
        final android.content.Context app = context.getApplicationContext();
        BATTERY_DISPLAY_IO.execute(() -> {
            PanelStore.warmBatteryDisplay(app);
            redrawBatteryDisplay(app);
        });
    }

    private static void redrawBatteryDisplay(android.content.Context app) {
        Notify.refreshBatteryDisplay(app);
        // updateAll 顺带调任务调度器；显示偏好只重绘四个 provider，不触发任务或网络。
        android.appwidget.AppWidgetManager manager = android.appwidget.AppWidgetManager.getInstance(app);
        for (Class<? extends BaseWidget> type : WidgetProviders.allClasses()) {
            BaseWidget.updateProvider(app, manager, type);
        }
    }

    private static final MainActivity.LatestWork BATTERY_DISPLAY_IO = new MainActivity.LatestWork("battery-display");
    private static final MainActivity.LatestWork SESSION_IO = new MainActivity.LatestWork("shell-session");
    private static final MainActivity.LatestWork SEAT_CAPABILITY_IO = new MainActivity.LatestWork("seat-capability");
    private static final java.util.concurrent.atomic.AtomicLong sessionApplySequence =
        new java.util.concurrent.atomic.AtomicLong();

    private long applySession(NativeStore.Session session) {
        if (session == null) return 0L;
        activity.inductiveIdentityChanged();
        final long ticket = sessionApplySequence.incrementAndGet();
        final android.content.Context app = activity.getApplicationContext();
        final java.lang.ref.WeakReference<MainActivity> owner = new java.lang.ref.WeakReference<>(activity);
        // 正常同步负责后台兜底，不借入口 UI 队列跑 Job/快捷方式/整套 RemoteViews。
        // 只保留最新待办，身份核对和有副作用的应用仍互斥，旧账号不能在排队后复活。
        SESSION_IO.execute(() -> {
            if (ticket != sessionApplySequence.get()) return;
            synchronized (NativeStore.LOCK) {
                if (ticket != sessionApplySequence.get() || !NativeStore.sameVehicle(app, session)) return;
                // 自动任务按账号池逐个跑：当前会话没登录、但池子里还有参与账号时不能取消。
                if (NativeStore.autoTaskRunnable(app)) AutoTaskScheduler.ensure(app);
                else AutoTaskScheduler.cancel(app);
                // 监控/快捷方式按 monitorConfigured 判：当前账号无车但有固定车小组件路由时
                // 不能整段停掉（2966398 漏换处）。充电通知仍按 vehicleReady，固定车的
                // 充电通知不该在「当前账号无车」时误发。
                if (NativeStore.monitorConfigured(app)) {
                    MonitorScheduler.ensure(app);
                    MonitorService.start(app);
                    ShortcutHelper.ensure(app);
                } else {
                    MonitorScheduler.cancel(app);
                    MonitorService.stop(app);
                }
                if (!session.vehicleReady()) Notify.cancelAllCharge(app);
                WidgetProviders.updateAll(app);
            }
            MainActivity host = owner.get();
            if (host != null && session.vehicleReady() && ticket == sessionApplySequence.get()) {
                host.postSessionNotifications(() -> ticket == sessionApplySequence.get());
            }
        });
        return session.vehicleEpoch;
    }

    /** 网页每轮刷新后的车辆摘要（JSON）。原生只做展示/通知，不反向改页面。 */
    @JavascriptInterface
    public void syncStatus(String json) {
        boolean visibilityChanged = false;
        try {
            JSONObject status = new JSONObject(json);
            synchronized (NativeStore.LOCK) {
                NativeStore.Session session = NativeStore.snapshot(activity);
                // 显示偏好不依赖新采样，但旧页面仍不能用失效会话覆盖当前设置。
                if ((status.has("seatHideModesVins") || status.has("hideSeatStatusVins")) && !session.vin.isEmpty()
                    && session.vin.equals(status.optString("vin", ""))
                    && status.optLong("sessionId", -1L) == session.vehicleEpoch
                    && (!status.has("uid") || session.uid.equals(status.optString("uid", "")))
                    && (!status.has("accountId") || session.accountId.equals(status.optString("accountId", "")))
                    && (!status.has("vehicleAccountId")
                        || session.vehicleAccountId.equals(status.optString("vehicleAccountId", "")))) {
                    visibilityChanged = status.has("seatHideModesVins")
                        ? NativeStore.syncSeatHideModesVins(activity, status.optJSONObject("seatHideModesVins"))
                        : NativeStore.syncHideSeatStatusVins(activity, status.optJSONObject("hideSeatStatusVins"));
                    if (visibilityChanged) invalidateWidgetPreview();
                }
            }
        } catch (Exception ignored) { }
        if (visibilityChanged) {
            final android.content.Context app = activity.getApplicationContext();
            // 图标构建、桌面 binder 和整套小组件都在后台做；独立队列不挤掉会话调度待办。
            SEAT_CAPABILITY_IO.execute(() -> {
                ShortcutHelper.ensure(app);
                WidgetProviders.updateAll(app);
            });
        }
        StatusFeed.pageAsync(activity, json);
    }

    @JavascriptInterface
    public String autoTask() {
        return NativeStore.autoJson(activity);
    }

    /**
     * 后台自动任务抽到的、**还没庆祝**的盲盒奖品：{name, integral, type, day}，没有就是 {}。
     *
     * 页面在首屏之后调用一次，弹完调 prizeCelebrated()。
     * 为什么走原生而不是网页自己和 localStorage：自动任务跑在 JobService 里，
     * 那时 WebView 可能根本没起来（进程早被杀了），localStorage 里不会有这条记录。
     */
    @JavascriptInterface
    public String pendingPrize() {
        return NativeStore.pendingPrizeJson(activity);
    }

    /** 页面弹过庆祝了 → 以后的启动不再弹（奖品本身仍在服务端「我的活动」里）。 */
    @JavascriptInterface
    public void prizeCelebrated() {
        activity.postPrizeCelebrated();
    }

    @JavascriptInterface
    public int taskAccountParamsVersion() {
        return 1;
    }

    /** 某个账号的自动范围（sign/tasks）。参数专用，不碰全局自动开关。 */
    @JavascriptInterface
    public String autoTaskScope(String accountId) {
        return NativeStore.autoScope(activity, safe(accountId)).toString();
    }

    /** 只改某个账号的 sign/tasks；accountId 存在即参数专用模式。 */
    @JavascriptInterface
    public void setAutoTaskScope(String json) {
        activity.postSetAutoTaskScope(json);
    }

    @JavascriptInterface
    public void setAutoTask(String json) {
        try {
            JSONObject patch = new JSONObject(json);
            // JavaBridge 线程可及时停显式关闭，但缺 enabled 的时间/参数 patch 绝不能取消。
            if (!patch.has("accountId") && patch.has("enabled") && !patch.optBoolean("enabled", true)) AutoTaskScheduler.cancel(activity);
        } catch (Exception malformed) {
            return;
        }
        activity.postSetAutoTask(json);
    }

    @JavascriptInterface
    public boolean background() {
        return NativeStore.backgroundEnabled(activity);
    }

    @JavascriptInterface
    public void setBackground(boolean on) {
        activity.postSetBackground(on);
    }

    @JavascriptInterface
    public void requestNotifications() {
        activity.postRequestNotificationsRepair();
    }

    @JavascriptInterface
    public void openSettings(String kind) {
        activity.postOpenSettings(kind);
    }

    @JavascriptInterface
    public String inductiveCapabilities() {
        return InductiveProtocol.capabilities().toString();
    }

    @JavascriptInterface
    public boolean openRecovery(String navigationId) {
        return activity.postOpenRecovery(safe(navigationId));
    }

    @JavascriptInterface
    public void openMeterOta(String navigationId) {
        activity.postOpenMeterOta(safe(navigationId));
    }

    @JavascriptInterface
    public String beginWallpaperTransfer(String navId, String vin, long frame, String specJson) {
        return activity.beginWallpaperTransfer(safe(navId), safe(vin), frame, safe(specJson));
    }

    // 旧壳也有双图入口；网页必须按能力版本判断单槽支持，不能只看方法存在。
    @JavascriptInterface
    public String wallpaperLocalCapabilities() {
        return "{\"version\":2,\"singleImage\":true,\"displayWallpaperSet\":\"1\",\"numberMin\":1,\"numberMax\":10}";
    }

    @JavascriptInterface
    public String beginWallpaperTransferLocal(String navId, String vin, long frame, String specJson,
            String mainPng, String speedPng) {
        return activity.beginWallpaperTransferLocal(safe(navId), safe(vin), frame, safe(specJson), mainPng, speedPng);
    }

    @JavascriptInterface
    public String pollWallpaperTransfer(String navId, String ticket) {
        return activity.pollWallpaperTransfer(safe(navId), safe(ticket));
    }

    @JavascriptInterface
    public String wallpaperTransferAction(String navId, String ticket, String action) {
        return activity.wallpaperTransferAction(safe(navId), safe(ticket), safe(action));
    }

    @JavascriptInterface
    public void cancelWallpaperTransfer(String navId, String ticket) {
        activity.cancelWallpaperTransfer(safe(navId), safe(ticket));
    }

    @JavascriptInterface
    public void openWallpaperTransfer(String navigationId, String vin, long frameEpoch, String specJson) {
        activity.postOpenWallpaperTransfer(safe(navigationId), safe(vin), frameEpoch, safe(specJson));
    }

    /** AE4 仅允许原生固定表的两个索引；不暴露任意 BLE/HEX 写入能力。 */
    @JavascriptInterface
    public String beginAe4ControllerWrite(String navigationId, String vin, long frame, String bluetoothAddress, String requestJSON) {
        return activity.beginAe4ControllerWrite(safe(navigationId), safe(vin), frame, bluetoothAddress, requestJSON);
    }

    @JavascriptInterface
    public String pollAe4ControllerWrite(String navigationId, String ticket) {
        return activity.pollAe4ControllerWrite(safe(navigationId), safe(ticket));
    }

    @JavascriptInterface
    public String cancelAe4ControllerWrite(String navigationId, String ticket) {
        return activity.cancelAe4ControllerWrite(safe(navigationId), safe(ticket));
    }

    @JavascriptInterface
    public String beginInductiveSession(String navigationId, String vin, long frame, String mode) {
        return activity.beginInductiveSession(safe(navigationId), safe(vin), frame, safe(mode));
    }

    @JavascriptInterface
    public String pollInductiveSession(String navigationId, String ticket) {
        return activity.pollInductiveSession(safe(navigationId), safe(ticket));
    }

    @JavascriptInterface
    public String inductiveSessionAction(String navigationId, String ticket, String action) {
        return activity.inductiveSessionAction(safe(navigationId), safe(ticket), safe(action));
    }

    @JavascriptInterface
    public void cancelInductiveSession(String navigationId, String ticket) {
        activity.cancelInductiveSession(safe(navigationId), safe(ticket));
    }

    @JavascriptInterface
    public long nearbyForeground(String navId) {
        return activity.nearbyForeground(safe(navId));
    }

    /** 返回值只表示入队；只把本车广播的有效 RSSI 回给当前主文档。 */
    @JavascriptInterface
    public boolean beginNearbyVehicle(String navId, String vin, long frame, String mac, String name, int requestId) {
        return activity.beginNearbyVehicle(navId, vin, frame, mac, name, requestId);
    }

    @JavascriptInterface
    public void cancelNearbyVehicle(String navId, int requestId) {
        activity.cancelNearbyVehicle(navId, requestId);
    }

    /** 仅供页面显式授权操作；自动短扫不会申请权限。 */
    @JavascriptInterface
    public void requestNearbyPermission(String navId) {
        activity.requestNearbyPermission(navId);
    }

    /** 录制服务只持车辆原生身份；网页持观察票据，不提供原始 BLE 或文件路径能力。 */
    @JavascriptInterface
    public String beginRideRecording(String navigationId, String vin, long frame, boolean gpsEnabled) {
        return activity.beginRideRecording(safe(navigationId), safe(vin), frame, gpsEnabled);
    }

    @JavascriptInterface
    public String pollRideRecording(String navigationId, String ticket) {
        return activity.pollRideRecording(safe(navigationId), safe(ticket));
    }

    @JavascriptInterface
    public String rideRecordingAction(String navigationId, String ticket, String action) {
        return activity.rideRecordingAction(safe(navigationId), safe(ticket), safe(action));
    }

    /** 离开网页仅解绑观察，不停止后台服务；结束只能由明确的 stop 动作发起。 */
    @JavascriptInterface
    public void detachRideRecording(String navigationId, String ticket) {
        activity.detachRideRecording(safe(navigationId), safe(ticket));
    }

    /**
     * 孪生仪表要一直盯着，屏幕不能按系统超时熄灭（2026-11-11 用户要求）。
     *
     * 只切窗口的 FLAG_KEEP_SCREEN_ON，不申请 WAKE_LOCK、不持锁、不影响其它页面；
     * 页面只在全屏仪表可见时打开，收起/最小化/切后台自己撤销，原生在 pause/stop 再兜底清一次。
     */
    @JavascriptInterface
    public void setKeepScreenOn(boolean on) {
        activity.postKeepScreenOn(on);
    }

    /**
     * 孪生仪表的 GPS 速度：只在当前前台可信导航里采样，只读、不写车端。
     *
     * 方法与 {@link #beginInductiveSession} 同一身份门（导航 id + 车架代次 frame），
     * 参数只走 safe() 截断，不给任意 provider/opcode 能力。
     * 返回 {"ok":bool,"reason":""}；reason=permission_required / unavailable / stale_navigation / stale_session。
     */
    @JavascriptInterface
    public String beginGpsSpeed(String navigationId, long frame) {
        return activity.beginGpsSpeed(safe(navigationId), frame);
    }

    /** 读一次速度：{"ok":bool,"speedKph":double|null,"at":millis|null,"seq":long,"reason":""}。 */
    @JavascriptInterface
    public String pollGpsSpeed(String navigationId) {
        return activity.pollGpsSpeed(safe(navigationId));
    }

    /** 停采样，幂等；页面关闭/切页前必须调一次（原生也会在 pause/stop 自己撤）。 */
    @JavascriptInterface
    public void endGpsSpeed(String navigationId) {
        activity.endGpsSpeed(safe(navigationId));
    }

    @JavascriptInterface
    public void openInductive(String vin, long frame, String navigationId) {
        activity.postOpenInductive(safe(vin), frame, safe(navigationId));
    }

    /**
     * 打开网页调试台。**只做转发**：身份校验（已确认 frame、VIN、导航、账号）在
     * {@code A.getInductiveUiContext()} 那条网页侧的链路上已经完成，这里再交给 MainActivity
     * 复用同一套前置闸门，最后让网页打开自己的 MD3 调试台（不再是原生第 4 个 Tab）。
     */
    @JavascriptInterface
    public void openBtDebug(String vin, long frame, String navigationId) {
        activity.postOpenBtDebug(safe(vin), frame, safe(navigationId));
    }

    // ---- 网页调试台的桥（两端同名，网页侧 bt-debug.js 负责适配）----
    //
    // 为什么是平铺方法名、不嵌套成一个 btDebug 对象：@JavascriptInterface 只能挂对象方法，
    // 而网页 NativeShell.has() 在安卓分支是 `typeof target[method] === 'function'`，
    // 认不了 `btDebug.commands` 这种点号键。iOS 侧由 IOSVehicleTools 提供同名能力，
    // 网页模块把两端统一成同一组调用，所以这里的四个名字就是那组方法的安卓实现。

    /** 25 条命令表（含字段表单与预设）：纯静态协议常量，不含车辆、账号或物料。 */
    @JavascriptInterface
    public String btDebugCommands() {
        return BtDebugCommands.json();
    }

    /** 发一帧；payloadHex 与 fieldsJson 二选一（给了字段就按 proto schema 编码）。 */
    @JavascriptInterface
    public String btDebugSend(String navigationId, String ticket, String opcode, String payloadHex, String fieldsJson) {
        return activity.btDebugSend(safe(navigationId), safe(ticket), safe(opcode), safe(payloadHex), safe(fieldsJson));
    }

    /** 增量帧流：只回 afterSeq 之后的新帧。 */
    @JavascriptInterface
    public String btDebugFrames(String navigationId, String ticket, String afterSeq) {
        return activity.btDebugFrames(safe(navigationId), safe(ticket), safe(afterSeq));
    }

    /** 清空帧窗口（只清显示，不碰协议状态）。 */
    @JavascriptInterface
    public String btDebugClear(String navigationId, String ticket) {
        return activity.btDebugClear(safe(navigationId), safe(ticket));
    }

    /** 后台自检：开关、前台服务、15 分钟任务、通知权限、电池优化、上次同步时间、鉴权状态。 */
    @JavascriptInterface
    public String backgroundStatus() {
        return activity.backgroundStatusJson();
    }

    /** 一键修复后台：重排兜底任务并拉起前台服务。 */
    @JavascriptInterface
    public void restartBackground() {
        activity.postRestartBackground();
    }

    /** 无提权副作用的状态快照；实际检测放到后台队列。 */
    @JavascriptInterface
    public String rootSupervisorStatus() {
        return RootSupervisor.status(activity);
    }

    @JavascriptInterface
    public void checkRootSupervisor() {
        RootSupervisor.check(activity);
    }

    @JavascriptInterface
    public void setRootSupervisorEnabled(String enabled) {
        if ("1".equals(enabled) || "0".equals(enabled))
            RootSupervisor.setEnabled(activity, "1".equals(enabled));
    }

    /** root 增强模式：导出内嵌保活模块 zip 的展示文案。 */
    @JavascriptInterface
    public String keepaliveModuleInfo() {
        return activity.keepaliveModuleInfo();
    }

    /** root 增强模式：模块检测结果（installed/active/at）。 */
    @JavascriptInterface
    public String keepaliveStatus() {
        return activity.keepaliveStatusJson();
    }

    /** 把内嵌的保活模块 zip 保存到「下载/zeehodashboard/」；页面轮询 pollKeepaliveSave。 */
    @JavascriptInterface
    public String beginKeepaliveSave(String op) {
        return LocalStorageJobs.beginKeepaliveSave(activity, safe(op));
    }

    /** 轮询保活模块导出回执。 */
    @JavascriptInterface
    public String pollKeepaliveSave(String ticket) {
        return LocalStorageJobs.poll("keepalive", safe(ticket));
    }

    /**
     * 通知历史：本 App 主动发出的通知日志（最新在前，最多 300 条）。
     * **不含**极核自己的消息通知、前台服务那条常驻通知、以及充电进度更新（只要开始/结束）。
     */
    @JavascriptInterface
    public String notifyLog() {
        return NotifyLog.json(activity);
    }

    @JavascriptInterface
    public void clearNotifyLog() {
        LocalStorageJobs.beginAppLog(activity, "clear", "{}");
    }

    // ---------------- 方案 3：VPN 自动抓取 ----------------

    /** 请求 VPN 授权并启动自动抓取；页面轮询 captureStatus() 看进度。 */
    @JavascriptInterface
    public void startCapture() {
        activity.postStartCapture();
    }

    @JavascriptInterface
    public void stopCapture() {
        activity.postStopCapture();
    }

    /** 只打开官方极核 App（不开 VPN、不启动抓取），先停在「我的」页。 */
    @JavascriptInterface
    public void openOfficialApp() {
        activity.postOpenOfficialApp();
    }

    /** 开启 VPN 并跳官方极核 App。 */
    @JavascriptInterface
    public void launchOfficialApp() {
        activity.postLaunchOfficialApp();
    }

    /** {state, token, uid, error, at, installed}。 */
    @JavascriptInterface
    public String captureStatus() {
        return activity.captureJson();
    }

    /** 页面用掉/放弃抓取结果后清掉。 */
    @JavascriptInterface
    public void clearCapture() {
        activity.postClearCapture();
    }

    /** 方案三诊断日志（不含 token 原文）；页面在失败弹层里展示/复制。 */
    @JavascriptInterface
    public String captureDiag() {
        return activity.captureDiag();
    }

    @JavascriptInterface
    public void copyCaptureDiag() {
        activity.postCopyCaptureDiag();
    }

    @JavascriptInterface
    public void clearCaptureDiag() {
        activity.postClearCaptureDiag();
    }

    /** 旧页面无参桥保留；原生从实际 DOM 验证文档身份，不把旧回调当成新页面 ready。 */
    @JavascriptInterface
    public void pageReady() {
        activity.postHideSplash();
    }

    /** {navigationId,url,build}；navigationId 必须来自文档 URL 的 _shellNav，不能从当前原生状态借用。 */
    @JavascriptInterface
    public void pageReadyV2(String json) {
        activity.postPageReadyV2(json);
    }

    // ---------------- 面板私有空间 KV ----------------

    /** 原键 -> 字符串快照；null 表示存储不可用，页面不得用空账号池覆写。 */
    @JavascriptInterface
    public String storeAll() {
        return PanelStore.all(activity);
    }

    /** 新页面首屏只取非诊断键，旧 storeAll 仍返回完整库。 */
    @JavascriptInterface
    public String storeBootstrap() {
        return PanelStore.bootstrap(activity);
    }

    /** 当前原生进程会话；小 metadata 只读内存，不在 JS 桥上读磁盘。 */
    @JavascriptInterface
    public String appLogSession() {
        return AppLog.sessionJson(activity);
    }

    @JavascriptInterface
    public String beginAppLog(String op, String json) {
        return LocalStorageJobs.beginAppLog(activity, op, json);
    }

    @JavascriptInterface
    public String pollAppLog(String ticket) {
        return LocalStorageJobs.poll("appLog", ticket);
    }

    @JavascriptInterface
    public String beginDiagStore(String op, String json) {
        return LocalStorageJobs.beginDiag(activity, op, json);
    }

    @JavascriptInterface
    public String pollDiagStore(String ticket) {
        return LocalStorageJobs.poll("diag", ticket);
    }

    @JavascriptInterface
    public String beginCacheManagement(String op, String json) {
        return LocalStorageJobs.beginCache(activity, op, json);
    }

    @JavascriptInterface
    public String pollCacheManagement(String ticket) {
        return LocalStorageJobs.poll("cache", ticket);
    }

    /** 只有可靠持久化桥才开启迁移；旧壳不提供此能力，页面须保留旧源。 */
    @JavascriptInterface
    public int storeVersion() {
        return 2;
    }

    @JavascriptInterface
    public boolean storePut(String key, String value) {
        return PanelStore.put(activity, key, value);
    }

    @JavascriptInterface
    public boolean storeRemove(String key) {
        return PanelStore.remove(activity, key);
    }

    /** 新页面只排有界事务票据；持久化确认由 worker 完成，旧同步入口继续保留。 */
    @JavascriptInterface
    public String storeCommitBegin(String json) {
        return PanelStoreJobs.begin(activity, json);
    }

    @JavascriptInterface
    public String storeCommitPoll(String ticket) {
        return PanelStoreJobs.poll(ticket);
    }

    /** puts/removes 整批落盘成功才返回 true；失败不提交内存，也不删旧文件。 */
    @JavascriptInterface
    public boolean storeCommit(String json) {
        return PanelStore.commit(activity, json);
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
