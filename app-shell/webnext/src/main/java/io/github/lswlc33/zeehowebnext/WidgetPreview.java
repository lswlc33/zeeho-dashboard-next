package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;

/** 同一份 RemoteViews 离屏渲染；只读设置和缓存，不持有任何桌面发布或控车能力。 */
final class WidgetPreview implements Application.ActivityLifecycleCallbacks, AutoCloseable {
    private static final int MAX_PX = 800;
    private static final String SAMPLE_VIN = "PREVIEW-SAMPLE-VIN";
    private static final long SAMPLE_AT = 1792483200000L;
    private final Activity activity;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable drawPending = this::renderLatest;
    private long sequence, configurationRevision;
    private boolean closed;
    // 一个待绘制请求、一个结果；连续调桥时不把 Bitmap/base64 或 UI Runnable 堆成队列。
    private Request current;
    private String result;
    // 网页拿到 PNG 后只轮询设置；宿主观察快照不能随过期请求一起丢掉。
    private int observedHostId;
    private WidgetTheme.Size observedHostSize;
    private WidgetTheme.HostBounds observedHost;

    WidgetPreview(Activity activity) {
        this.activity = activity;
        activity.getApplication().registerActivityLifecycleCallbacks(this);
    }

    private final class Request {
        final String ticket, actualVin, configuredVin, renderVin, source, caption;
        final int id;
        final long configurationRevision;
        final boolean previewOnly = true;
        final boolean dark;
        final WidgetTheme.Size size;
        final NativeStore.Session session;
        final NativeStore.Status status;
        final BaseWidget.Config config;
        final WidgetTheme.HostBounds host;
        final boolean previewCharging;
        final java.util.List<String> stats;

        Request(String ticket, int id, WidgetTheme.Size size, NativeStore.Session session,
                String actualVin, String configuredVin, boolean dark, BaseWidget.Config config,
                NativeStore.Status status, String source, String caption, long configurationRevision,
                WidgetTheme.HostBounds host, boolean previewCharging) {
            this.ticket = ticket; this.id = id; this.size = size; this.session = session;
            this.configurationRevision = configurationRevision;
            this.host = host;
            this.previewCharging = previewCharging;
            this.stats = new java.util.ArrayList<>(NativeStore.widgetStats(activity, id, sizeKey(size), previewCharging));
            this.actualVin = actualVin; this.configuredVin = configuredVin; this.dark = dark;
            this.config = config; this.status = status; this.source = source; this.caption = caption;
            this.renderVin = "sample".equals(source) ? SAMPLE_VIN : actualVin;
        }
    }

    String begin(int id, String requestedSize) {
        return begin(id, requestedSize, null);
    }

    String begin(int id, String requestedSize, Boolean previewCharging) {
        synchronized (NativeStore.LOCK) {
            synchronized (this) {
                String ticket = "widget-preview-" + (++sequence);
                ui.removeCallbacks(drawPending);
                current = null;
                result = null;
                WidgetTheme.Size size = WidgetTheme.previewSize(requestedSize);
                if (unavailable()) {
                    result = error(ticket, "activity_destroyed");
                    return ticket;
                }
                if (size == null || id < 0 || (id > 0 && !NativeStore.widgetBound(activity, id))) {
                    result = error(ticket, size == null ? "unknownsize" : "unbound");
                    return ticket;
                }
                if (id > 0 && !requestedSize.equals(boundSize(id))) {
                    result = error(ticket, "size_changed");
                    return ticket;
                }
                NativeStore.Session session = NativeStore.snapshot(activity);
                String vin = NativeStore.widgetEffectiveVin(activity, id);
                BaseWidget.Config config = BaseWidget.configFor(activity, id);
                // 禁止回退到主车摘要；statusFor 本身会核验账号 epoch 和 VIN。
                NativeStore.Status status = NativeStore.statusFor(activity, vin);
                boolean sample = status == null;
                NativeStore.Status renderStatus = sample ? sampleStatus(activity) : status.copy();
                boolean effectiveCharging = previewCharging != null
                    ? previewCharging
                    : (renderStatus.chargeKnown && renderStatus.charge == 1);
                if (previewCharging != null) {
                    renderStatus.chargeKnown = true;
                    renderStatus.charge = previewCharging ? 1 : 0;
                }
                current = new Request(ticket, id, size, session, vin,
                    NativeStore.widgetVin(activity, id), BaseWidget.darkFor(activity, id), config,
                    renderStatus, sample ? "sample" : "snapshot",
                    activity.getString(sample ? R.string.widget_preview_sample_caption
                        : R.string.widget_preview_snapshot_caption), configurationRevision,
                    WidgetTheme.previewBounds(activity, id, size), effectiveCharging);
                observedHostId = id;
                observedHostSize = size;
                observedHost = current.host;
                result = pending(ticket);
                // JS 桥在 WebView 工作线程上：只排队，绝不同步等待主线程。
                ui.post(drawPending);
                return ticket;
            }
        }
    }

    String poll(String ticket) {
        synchronized (NativeStore.LOCK) {
            synchronized (this) {
                if (unavailable()) {
                    drop();
                    return error(ticket, "activity_destroyed");
                }
                String latest = "widget-preview-" + sequence;
                if (ticket == null || !ticket.equals(latest)) return error(ticket, "superseded");
                if (current != null && !valid(current)) {
                    current = null;
                    result = error(ticket, "stale");
                    ui.removeCallbacks(drawPending);
                }
                return result == null ? error(ticket, "missing") : result;
            }
        }
    }

    long currentRevision() {
        // 设置读取已持有 NativeStore.LOCK；与 begin/poll/render 同序，不能先持有 this 再取外锁。
        synchronized (NativeStore.LOCK) {
            synchronized (this) {
                if (!unavailable() && observedHost != null) {
                    WidgetTheme.HostBounds latest = WidgetTheme.previewBounds(activity, observedHostId, observedHostSize);
                    if (!observedHost.same(latest)) {
                        // 先更新观察值，连续设置读取只递增一次；A→B→A 仍得到两个不同版本。
                        observedHost = latest;
                        configurationChanged();
                    }
                }
                return configurationRevision;
            }
        }
    }

    /** 桥写配置时使请求失效；即便用户快速 A→B→A，也不能重新捡回 A 的旧图。 */
    synchronized void configurationChanged() {
        configurationRevision++;
        if (current != null) {
            result = error(current.ticket, "stale");
            current = null;
        }
        ui.removeCallbacks(drawPending);
    }

    private boolean unavailable() {
        return closed || activity.isFinishing() || activity.isDestroyed();
    }

    /** 在排队、发布和 poll 三处核验；账号/当前车/绑定/配置变化后旧图绝不交给新页面。 */
    private boolean valid(Request r) {
        return !unavailable() && current == r && r.previewOnly
            && r.configurationRevision == configurationRevision
            && NativeStore.sameVehicle(activity, r.session)
            && (r.id == 0 || NativeStore.widgetBound(activity, r.id))
            && r.actualVin.equals(NativeStore.widgetEffectiveVin(activity, r.id))
            && r.configuredVin.equals(NativeStore.widgetVin(activity, r.id))
            && (r.id == 0 || sizeKey(r.size).equals(boundSize(r.id)))
            && r.stats.equals(NativeStore.widgetStats(activity, r.id, sizeKey(r.size), r.previewCharging))
            && r.dark == BaseWidget.darkFor(activity, r.id)
            && r.config.sameSettings(BaseWidget.configFor(activity, r.id))
            && r.host.same(WidgetTheme.previewBounds(activity, r.id, r.size));
    }

    private String boundSize(int id) {
        android.appwidget.AppWidgetProviderInfo info = android.appwidget.AppWidgetManager.getInstance(activity).getAppWidgetInfo(id);
        return WidgetProviders.sizeForProvider(activity, info == null ? null : info.provider);
    }

    private static String sizeKey(WidgetTheme.Size size) {
        switch (size) {
            case S1: return "1x1";
            case S2: return "2x2";
            case W4x2: return "4x2";
            default: return "4x4";
        }
    }

    private void renderLatest() {
        long started;
        synchronized (this) { started = sequence; }
        try {
            renderLatestChecked();
        } catch (Exception | OutOfMemoryError e) {
            // 资源加载/RemoteViews 构造也会失败，不能在 UI Runnable 外抛导致整个壳崩溃。
            synchronized (this) {
                if (sequence == started && current != null) {
                    result = error(current.ticket, "render_failed");
                    current = null;
                }
            }
        }
    }

    private void renderLatestChecked() {
        Request request;
        RemoteViews remote;
        synchronized (NativeStore.LOCK) {
            synchronized (this) {
                request = current;
                if (request == null) return;
                if (!valid(request)) {
                    current = null;
                    result = error(request.ticket, "stale");
                    return;
                }
                BaseWidget.Config config = request.config;
                if ("sample".equals(request.source)) {
                    config = new BaseWidget.Config(config.showName, config.showTime, config.authFailed,
                        config.hideSeatStatus, config.hideSeatCushion, config.darkPref, config.timeMode, config.tap,
                        config.lightText, activity.getString(R.string.widget_preview_sample_name), SAMPLE_AT);
                }
                // 车图也只是现有缓存。缺图与桌面同样隐藏；绝不触发 ensure/下载。
                Bitmap car = request.size == WidgetTheme.Size.W4x2 || request.size == WidgetTheme.Size.W4x4
                    ? WidgetCar.load(activity, request.renderVin) : null;
                boolean tight = Build.VERSION.SDK_INT >= 31 && request.size == WidgetTheme.Size.W4x4
                    && request.host.height > 0 && request.host.height < WidgetTheme.W4X4_MIN_HEIGHT;
                remote = BaseWidget.draw(activity, config, request.dark, request.id, request.renderVin,
                    request.status, request.size, car, tight);
            }
        }
        String rendered;
        try {
            rendered = render(request, remote);
        } catch (Exception | OutOfMemoryError e) {
            rendered = error(request.ticket, "render_failed");
        }
        synchronized (NativeStore.LOCK) {
            synchronized (this) {
                // 较新的 begin 已替换请求时，旧 Canvas 结果直接丢弃。
                if (current != request) return;
                if (!valid(request)) {
                    current = null;
                    result = error(request.ticket, "stale");
                } else result = rendered;
            }
        }
    }

    private String render(Request r, RemoteViews remote) throws Exception {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("UI thread required");
        float density = r.host.density;
        int nominalWidth = Math.max(1, Math.round(WidgetTheme.widthDp(r.size) * density));
        int nominalHeight = Math.max(1, Math.round(WidgetTheme.heightDp(r.size) * density));
        WidgetTheme.fitCard(remote, r.size, r.host.width, r.host.height, density, r.host.fillHost);
        int[] fitted = Build.VERSION.SDK_INT >= 31
            ? WidgetTheme.fitDp(r.size, r.host.width, r.host.height, r.host.fillHost)
            : new int[]{WidgetTheme.widthDp(r.size), WidgetTheme.heightDp(r.size)};
        View view = remote.apply(activity, null);
        // 独立实例按捕获的实际宿主适配，默认预览仍是名义尺寸；旧 API 保留 XML 固定画布。
        int measuredWidth = Math.max(1, Math.round(fitted[0] * density));
        int measuredHeight = Math.max(1, Math.round(fitted[1] * density));
        int widthSpec = View.MeasureSpec.makeMeasureSpec(measuredWidth, View.MeasureSpec.EXACTLY);
        int desiredHeight = measuredHeight;
        if (measuredWidth > 4096 || measuredHeight > 4096) {
            throw new IllegalStateException("invalid measured widget size");
        }
        view.measure(widthSpec, View.MeasureSpec.makeMeasureSpec(measuredHeight, View.MeasureSpec.EXACTLY));
        if (view.getMeasuredWidth() != measuredWidth || view.getMeasuredHeight() != measuredHeight) {
            throw new IllegalStateException("widget measurement changed");
        }
        view.layout(0, 0, measuredWidth, measuredHeight);
        // 离屏绘制仍需分发 pre-draw，让控件完成布局后的绘制准备。
        view.getViewTreeObserver().dispatchOnPreDraw();
        // fitCard 已按同一宿主比例调整内容；此处只等比限制 PNG 像素，绝不靠增高隐藏裁切。
        float scale = Math.min(1f, MAX_PX / (float) Math.max(measuredWidth, measuredHeight));
        int width = Math.max(1, Math.round(measuredWidth * scale));
        int height = Math.max(1, Math.round(measuredHeight * scale));
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            Canvas canvas = new Canvas(bitmap);
            canvas.scale(width / (float) measuredWidth, height / (float) measuredHeight);
            view.draw(canvas);
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)) throw new IllegalStateException("PNG failed");
            return new JSONObject().put("ticket", r.ticket).put("done", true).put("ok", true)
                .put("previewOnly", true).put("base64", Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP))
                .put("width", width).put("height", height).put("source", r.source)
                .put("widgetId", r.id).put("size", sizeKey(r.size))
                .put("nominalWidth", nominalWidth).put("nominalHeight", nominalHeight)
                .put("measuredWidth", measuredWidth).put("measuredHeight", measuredHeight)
                .put("nominalWidthDp", WidgetTheme.widthDp(r.size)).put("nominalHeightDp", WidgetTheme.heightDp(r.size))
                .put("hostWidthDp", r.host.width).put("hostHeightDp", r.host.height)
                .put("hostWidth", Math.max(1, Math.round(r.host.width * density)))
                .put("hostHeight", Math.max(1, Math.round(r.host.height * density)))
                .put("fittedWidthDp", fitted[0]).put("fittedHeightDp", fitted[1])
                .put("hostOrientation", r.host.orientation)
                .put("desiredHeight", desiredHeight).put("contentExpanded", false)
                .put("updatedAt", r.status.updatedAt).put("caption", r.caption).toString();
        } finally {
            bitmap.recycle();
        }
    }

    static NativeStore.Status sampleStatus(android.content.Context c) {
        NativeStore.Status s = new NativeStore.Status();
        s.vin = SAMPLE_VIN; s.vehicleName = c.getString(R.string.widget_preview_sample_name);
        s.soc = 68; s.charge = 1; s.chargeKnown = true; s.power = 1200;
        s.voltage = 72; s.voltageText = "72.0"; s.current = 16;
        s.lock = 1; s.seat = 1; s.online = 1; s.noRead = 0;
        s.fullMin = 90; s.chargedMin = 30; s.eta = c.getString(R.string.widget_preview_sample_eta);
        s.charged = "00:30"; s.updatedAt = SAMPLE_AT;
        s.tireFront = 2.4f; s.tireRear = 2.6f; s.tireTempFront = 25; s.tireTempRear = 26;
        s.todayMile = 12600; s.totalMile = 3420500; s.lastRideMile = 8300; s.lastRideMin = 18;
        s.monthMile = 186500; s.monthDays = 14; s.monthMin = 320; s.maxSpeed = 52; s.avgSpeed = 31.4;
        s.batteryTemp = 28.5; s.remaining = 64.2; s.integral = 1280;
        s.fans = 12; s.follows = 28; s.carbon = 42.6; s.posts = 5;
        return s;
    }

    private static String pending(String ticket) {
        try {
            return new JSONObject().put("ticket", ticket).put("done", false).put("ok", false)
                .put("previewOnly", true).toString();
        } catch (Exception e) { return "{\"done\":true,\"ok\":false}"; }
    }

    private static String error(String ticket, String error) {
        try {
            return new JSONObject().put("ticket", ticket == null ? "" : ticket).put("done", true)
                .put("ok", false).put("previewOnly", true).put("error", error).toString();
        } catch (Exception e) { return "{\"done\":true,\"ok\":false}"; }
    }

    private void drop() {
        ui.removeCallbacks(drawPending);
        current = null;
        result = null;
    }

    @Override public void onActivityDestroyed(Activity a) {
        if (a == activity) close();
    }

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            drop();
        }
        activity.getApplication().unregisterActivityLifecycleCallbacks(this);
    }
    @Override public void onActivityCreated(Activity a, Bundle b) { }
    @Override public void onActivityStarted(Activity a) { }
    @Override public void onActivityResumed(Activity a) { }
    @Override public void onActivityPaused(Activity a) { }
    @Override public void onActivityStopped(Activity a) { }
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
}
