package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 离线验收实际 RemoteViews；不写登录态、不刷新车辆，也不创建车控 PendingIntent。 */
public final class WidgetLayoutCheckActivity extends Activity {
    private int failures;
    private int checks;
    private final StringBuilder report = new StringBuilder();

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        spacingLine("RUN id=" + getIntent().getStringExtra("runId"));
        boolean dark = getIntent().getBooleanExtra("dark", true);
        float scale = getIntent().getFloatExtra("hostScale", 1f);
        String scenario = getIntent().getStringExtra("scenario");
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(69, 82, 101));
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        page.setPadding(dp(12), dp(20), dp(12), dp(20));
        scroll.addView(page);
        setContentView(scroll);
        if (getIntent().getBooleanExtra("spacing", false)) {
            run4x4Spacing(page);
            return;
        }
        if (getIntent().getBooleanExtra("matrix", false)) runMatrix();
        if (getIntent().getBooleanExtra("hostMatrix", false)) runHostMatrix();
        if (getIntent().getBooleanExtra("publishSamples", false)) publishSamples();
        if (getIntent().getBooleanExtra("exportPreviews", false)) exportPreviews();
        Bitmap car = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.widget_car_preview);
        for (WidgetTheme.Size size : WidgetTheme.Size.values()) {
            String selected = getIntent().getStringExtra("size");
            if (selected != null && !selected.equals(size.name())) continue;
            NativeStore.Status status = status(scenario);
            BaseWidget.Config config = config(status, dark, "auth".equals(scenario));
            int w = Math.round(WidgetTheme.widthDp(size) * scale);
            int h = Math.round(WidgetTheme.heightDp(size) * scale);
            boolean fillHost = "vivo".equals(scenario);
            if (fillHost) { w = Math.round(w * 1.1f); h = Math.round(h * .8f); }
            if ("hyperos".equals(scenario)) h = Math.round(h * 1.15f);
            String tag = size.name() + "/" + scale + "/" + scenario;
            View view = render(size, status, config, dark, car, w, h, fillHost);
            inspectCard(view, tag);
            if (fillHost) {
                Bitmap exported = snapshot(view);
                writePng(exported, "vivo_" + size.name() + ".png");
                exported.recycle();
            }
            TextView label = new TextView(this);
            label.setText(tag);
            label.setTextColor(Color.WHITE);
            page.addView(label);
            Bitmap bitmap = snapshot(view);
            ImageView image = new ImageView(this);
            image.setImageBitmap(bitmap);
            image.setAdjustViewBounds(true);
            int maxWidth = getResources().getDisplayMetrics().widthPixels - dp(24);
            int shownWidth = Math.min(view.getMeasuredWidth(), maxWidth);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(shownWidth,
                Math.round(shownWidth * view.getMeasuredHeight() / (float) view.getMeasuredWidth()));
            params.bottomMargin = dp(16);
            page.addView(image, params);
        }
        if (car != null) car.recycle();
        finishReport(false);
        if (getIntent().getBooleanExtra("dumpText", false)) dumpTexts();
    }

    /** spacing=true 是独立离线入口；widthDp/heightDp 为宿主外框，hostView=false 对照 Activity.apply。 */
    private void run4x4Spacing(LinearLayout page) {
        int width = getIntent().getIntExtra("widthDp", WidgetTheme.widthDp(WidgetTheme.Size.W4x4));
        int height = getIntent().getIntExtra("heightDp", WidgetTheme.heightDp(WidgetTheme.Size.W4x4));
        boolean dark = getIntent().getBooleanExtra("dark", true), tight = getIntent().getBooleanExtra("tight", false);
        boolean hostView = getIntent().getBooleanExtra("hostView", true);
        boolean hostMinHeight = getIntent().getBooleanExtra("hostMinHeight", false);
        boolean reapply = getIntent().getBooleanExtra("reapply", false);
        String tag = "spacing/" + width + "x" + height + "/dark=" + dark + "/tight=" + tight
            + "/hostView=" + hostView + "/hostMinHeight=" + hostMinHeight + "/reapply=" + reapply;
        Bitmap car = null;
        try {
            if (width <= 0 || height <= 0) throw new IllegalArgumentException("widthDp/heightDp must be positive");
            car = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.widget_car_preview);
            NativeStore.Status s = status(getIntent().getStringExtra("scenario"));
            BaseWidget.Config config = config(s, dark, false);
            android.widget.RemoteViews rv = BaseWidget.draw(this, config, dark, 0, "OFFLINE", s,
                WidgetTheme.Size.W4x4, car, tight);
            WidgetTheme.fitCard(rv, WidgetTheme.Size.W4x4, width, height,
                getResources().getDisplayMetrics().density, getIntent().getBooleanExtra("fillHost", false));
            int hostTheme = hostMinHeight
                ? getResources().getIdentifier("WidgetSpacingHostTheme", "style", getPackageName()) : 0;
            if (hostMinHeight && hostTheme == 0) throw new IllegalStateException("WidgetSpacingHostTheme unavailable");
            android.content.Context context = hostMinHeight
                ? new android.view.ContextThemeWrapper(this, hostTheme) : this;
            View view;
            if (hostView) {
                android.content.ComponentName provider = new android.content.ComponentName(this, Widget4x4.class);
                android.appwidget.AppWidgetProviderInfo info = null;
                for (android.appwidget.AppWidgetProviderInfo candidate :
                        android.appwidget.AppWidgetManager.getInstance(this).getInstalledProviders()) {
                    if (provider.equals(candidate.provider)) { info = candidate; break; }
                }
                if (info == null) throw new IllegalStateException("Installed 4x4 provider unavailable: " + provider);
                android.appwidget.AppWidgetHostView host = new android.appwidget.AppWidgetHostView(context);
                host.setAppWidget(android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID, info);
                // 新 Host 未设置 executor；主线程同步 apply，不注册/绑定实例、不发送 provider 广播。
                host.updateAppWidget(rv);
                spacingLine("HOST provider=" + info.provider + " context=" + context.getClass().getName());
                view = host;
            } else {
                view = rv.apply(context, null);
            }
            layoutSpacing(view, width, height);
            if (reapply) {
                if (view instanceof android.appwidget.AppWidgetHostView) {
                    ((android.appwidget.AppWidgetHostView) view).updateAppWidget(rv);
                } else rv.reapply(context, view);
                layoutSpacing(view, width, height);
            }
            View card = view.findViewById(R.id.w_root);
            if (card == null) throw new IllegalStateException("RemoteViews failed to inflate w_root");
            android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
            spacingLine("SPACING " + tag + " density=" + metrics.density + " densityDpi=" + metrics.densityDpi
                + " fontScale=" + getResources().getConfiguration().fontScale
                + " locale=" + getResources().getConfiguration().getLocales().toLanguageTags()
                + " hostBounds=" + java.util.Arrays.toString(rawBounds(view, view))
                + " hostPadding=" + view.getPaddingLeft() + "," + view.getPaddingTop() + ","
                + view.getPaddingRight() + "," + view.getPaddingBottom()
                + " cardBounds=" + java.util.Arrays.toString(rawBounds(card, view)));
            // 在会暂时清空 TextView 的像素检查之前保存原始渲染。
            Bitmap bitmap = snapshot(view);
            writePng(bitmap, "widget-spacing.png");
            inspect4x4Spacing(view, tag);
            TextView caption = new TextView(this);
            caption.setText(tag); caption.setTextColor(Color.WHITE); page.addView(caption);
            ImageView image = new ImageView(this);
            image.setImageBitmap(bitmap); image.setAdjustViewBounds(true);
            int shownWidth = Math.min(view.getWidth(), getResources().getDisplayMetrics().widthPixels - dp(24));
            page.addView(image, new LinearLayout.LayoutParams(shownWidth,
                Math.round(shownWidth * view.getHeight() / (float) view.getWidth())));
        } catch (RuntimeException e) {
            fail(tag, e.toString());
            Log.e("WidgetLayoutCheck", "Spacing render failed", e);
        } finally {
            if (car != null) car.recycle();
            finishReport(true);
        }
    }

    private void layoutSpacing(View view, int width, int height) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            throw new IllegalStateException("Spacing render must run on the main thread");
        }
        // 同步 update/apply 返回后再 measure/layout；不依赖窗口 traversal 或延时猜测。
        view.measure(View.MeasureSpec.makeMeasureSpec(dp(width), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(height), View.MeasureSpec.EXACTLY));
        view.layout(0, 0, dp(width), dp(height));
        view.getViewTreeObserver().dispatchOnPreDraw();
    }

    private void inspect4x4Spacing(View view, String tag) {
        int[] labels = {R.id.w_stat0_label, R.id.w_stat1_label, R.id.w_stat2_label,
            R.id.w_stat3_label, R.id.w_stat4_label, R.id.w_stat5_label};
        int[] values = {R.id.w_stat0, R.id.w_stat1, R.id.w_stat2, R.id.w_stat3, R.id.w_stat4, R.id.w_stat5};
        int[] units = {R.id.w_stat0_unit, R.id.w_stat1_unit, R.id.w_stat2_unit,
            R.id.w_stat3_unit, R.id.w_stat4_unit, R.id.w_stat5_unit};
        for (int slot = 0; slot < labels.length; slot++) {
            TextView label = view.findViewById(labels[slot]), value = view.findViewById(values[slot]);
            TextView unit = view.findViewById(units[slot]);
            checks++;
            if (label == null || value == null || unit == null || !(value.getParent() instanceof ViewGroup)) {
                fail(tag, "slot=" + slot + " missing label/value/unit/row"); continue;
            }
            ViewGroup row = (ViewGroup) value.getParent();
            // inkBounds 会短暂重排文字；所有计算均使用测量前保存的原始坐标。
            int[] lb = rawBounds(label, view), rb = rawBounds(row, view), vb = rawBounds(value, view);
            String geometry = "SLOT " + tag + " slot=" + slot
                + " labelBounds=" + java.util.Arrays.toString(lb) + " rowBounds=" + java.util.Arrays.toString(rb)
                + " valueBounds=" + java.util.Arrays.toString(vb)
                + " unitBounds=" + java.util.Arrays.toString(rawBounds(unit, view))
                + " rowHeight=" + row.getHeight() + " valueTop=" + value.getTop()
                + " rowMinimumHeight=" + row.getMinimumHeight()
                + " rowPadding=" + row.getPaddingTop() + "," + row.getPaddingBottom()
                + " baselineAligned=" + (row instanceof LinearLayout && ((LinearLayout) row).isBaselineAligned())
                + textGeometry("label", label) + textGeometry("value", value) + textGeometry("unit", unit);
            if (label.getVisibility() != View.VISIBLE || value.getVisibility() != View.VISIBLE
                    || row.getVisibility() != View.VISIBLE) {
                spacingLine(geometry + " skipped=hidden inkGapPx=NA"); continue;
            }
            int gap = rb[1] - lb[3], tallest = 0;
            for (int i = 0; i < row.getChildCount(); i++) {
                View child = row.getChildAt(i);
                if (child.getVisibility() == View.GONE) continue;
                int outerHeight = child.getHeight();
                if (child.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) child.getLayoutParams();
                    outerHeight += lp.topMargin + lp.bottomMargin;
                }
                tallest = Math.max(tallest, outerHeight);
            }
            int slack = row.getHeight() - row.getPaddingTop() - row.getPaddingBottom() - tallest;
            int[] li = inkBounds(label), vi = inkBounds(value);
            Integer inkGap = li == null || vi == null ? null : vb[1] + vi[1] - (lb[1] + li[3] + 1);
            spacingLine(geometry + " labelRowGapPx=" + gap + " rowSlackPx=" + slack
                + " rowValueSlackPx=" + (row.getHeight() - value.getHeight())
                + " labelInk=" + java.util.Arrays.toString(li) + " valueInk=" + java.util.Arrays.toString(vi)
                + " inkGapPx=" + inkGap + " inkGapDp="
                + (inkGap == null ? "NA" : inkGap / getResources().getDisplayMetrics().density));
            if (!java.util.Arrays.equals(lb, rawBounds(label, view))
                    || !java.util.Arrays.equals(vb, rawBounds(value, view))) {
                fail(tag, "slot=" + slot + " inkBounds changed raw bounds");
            }
            if (Math.abs(gap) > 1) fail(tag, "slot=" + slot + " labelRowGapPx=" + gap);
            if (slack > dp(2)) fail(tag, "slot=" + slot + " rowSlackPx=" + slack);
            if (label.length() > 0 && li == null) fail(tag, "slot=" + slot + " missing label ink");
            if (value.length() > 0 && vi == null) fail(tag, "slot=" + slot + " missing value ink");
            if (inkGap != null && inkGap > dp(8)) fail(tag, "slot=" + slot + " inkGapPx=" + inkGap);
        }
    }

    private String textGeometry(String prefix, TextView text) {
        android.text.Layout layout = text.getLayout();
        return " " + prefix + "Height=" + text.getHeight() + " " + prefix + "LayoutHeight="
            + (layout == null ? -1 : layout.getHeight()) + " " + prefix + "MinHeight=" + text.getMinHeight()
            + " " + prefix + "MinimumHeight=" + text.getMinimumHeight()
            + " " + prefix + "Padding=" + text.getPaddingTop() + "," + text.getPaddingBottom()
            + " " + prefix + "CompoundPadding=" + text.getCompoundPaddingTop() + "," + text.getCompoundPaddingBottom()
            + " " + prefix + "LineHeight=" + text.getLineHeight() + " " + prefix + "TextSizePx=" + text.getTextSize()
            + " " + prefix + "Visibility=" + text.getVisibility();
    }

    private int[] rawBounds(View child, View root) {
        android.graphics.Rect bounds = new android.graphics.Rect(0, 0, child.getWidth(), child.getHeight());
        if (child != root) ((ViewGroup) root).offsetDescendantRectToMyCoords(child, bounds);
        return new int[]{bounds.left, bounds.top, bounds.right, bounds.bottom};
    }

    private void spacingLine(String line) {
        Log.i("WidgetLayoutCheck", line);
        report.append(line).append('\n');
    }

    private void finishReport(boolean spacing) {
        spacingLine("SUMMARY checks=" + checks + " failures=" + failures);
        String[] names = spacing ? new String[]{"widget-layout-report.txt", "widget-spacing-report.txt"}
            : new String[]{"widget-layout-report.txt"};
        for (String name : names) {
            try (java.io.Writer writer = new java.io.OutputStreamWriter(
                    openFileOutput(name, MODE_PRIVATE), java.nio.charset.StandardCharsets.UTF_8)) {
                writer.write(report.toString());
            } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        }
    }

    private NativeStore.Status status(String scenario) {
        NativeStore.Status s = WidgetPreview.sampleStatus(this);
        s.soc = 55; s.charge = 0; s.power = 0; s.voltage = 74; s.voltageText = "74.3";
        s.todayMile = 39900; s.lastRideMile = 16700; s.lastRideMin = 36; s.integral = 2426;
        if ("charging".equals(scenario) || "full".equals(scenario)) {
            s.charge = 1; s.soc = "full".equals(scenario) ? 100 : 55; s.power = 1520;
        }
        return "unknown".equals(scenario) ? new NativeStore.Status() : s;
    }

    private BaseWidget.Config config(NativeStore.Status s, boolean dark, boolean auth) {
        return new BaseWidget.Config(auth, getIntent().getBooleanExtra("hideSeatStatus", false),
            dark ? 1 : 0, 0,
            "华为智选：极核电自", s.updatedAt);
    }

    private View render(WidgetTheme.Size size, NativeStore.Status status, BaseWidget.Config config,
                        boolean dark, Bitmap car, int width, int height) {
        return render(size, status, config, dark, car, width, height, false);
    }

    private View render(WidgetTheme.Size size, NativeStore.Status status, BaseWidget.Config config,
                        boolean dark, Bitmap car, int width, int height, boolean fillHost) {
        android.widget.RemoteViews rv = BaseWidget.draw(this, config, dark, 0, "OFFLINE", status, size, car);
        WidgetTheme.fitCard(rv, size, width, height, getResources().getDisplayMetrics().density, fillHost);
        View view = rv.apply(this, null);
        view.measure(View.MeasureSpec.makeMeasureSpec(dp(width), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(height), View.MeasureSpec.EXACTLY));
        view.layout(0, 0, dp(width), dp(height));
        view.getViewTreeObserver().dispatchOnPreDraw();
        return view;
    }

    private void runHostMatrix() {
        Bitmap car = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.widget_car_preview);
        for (WidgetTheme.Size size : WidgetTheme.Size.values()) {
            if (size == WidgetTheme.Size.W4x2) {
                for (boolean dark : new boolean[]{false, true}) {
                    NativeStore.Status s = status("full");
                    s.fullMin = 349;
                    inspectCard(render(size, s, config(s, dark, false), dark, car, 280, 125, true),
                        "medium/280x125/" + dark);
                }
            }
            for (float[] ratio : new float[][]{{1.1f,.8f},{.8f,1.1f},{1f,1f},{1.4f,1.2f}}) {
                int w = Math.round(WidgetTheme.widthDp(size) * ratio[0]);
                int h = Math.round(WidgetTheme.heightDp(size) * ratio[1]);
                for (boolean dark : new boolean[]{false,true}) {
                    NativeStore.Status s = status("idle");
                    String tag = "vivo/" + size + "/" + w + "x" + h + "/" + dark;
                    View view = render(size, s, config(s, dark, false),
                        dark, car, w, h, true);
                    View card = view.findViewById(R.id.w_root);
                    int expectedHeight = size == WidgetTheme.Size.W4x2
                        ? dp(WidgetTheme.fitDp(size, w, h, true)[1]) : view.getHeight();
                    if (card.getWidth() != view.getWidth() || card.getHeight() != expectedHeight) {
                        fail(tag, "card does not fill host");
                    }
                    inspectCard(view, tag);
                }
            }
        }
        car.recycle();
        Log.i("WidgetLayoutCheck", "HOST_MATRIX checks=" + checks + " failures=" + failures);
    }

    /** 仅 debug：在新包名的真实桌面实例发布离线样例；不绑定任何车辆操作。 */
    private void publishSamples() {
        android.appwidget.AppWidgetManager manager = android.appwidget.AppWidgetManager.getInstance(this);
        Bitmap car = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.widget_car_preview);
        for (Class<? extends BaseWidget> provider : WidgetProviders.allClasses()) {
            String name = WidgetProviders.sizeForProvider(this, new android.content.ComponentName(this, provider));
            WidgetTheme.Size size = WidgetTheme.previewSize(name);
            for (int id : manager.getAppWidgetIds(new android.content.ComponentName(this, provider))) {
                Bundle options = manager.getAppWidgetOptions(id);
                for (String key : options.keySet()) {
                    report.append("HOST id=").append(id).append(' ').append(name).append(' ')
                        .append(key).append('=').append(options.get(key)).append('\n');
                }
                WidgetTheme.HostBounds host = WidgetTheme.previewBounds(this, id, size);
                NativeStore.Status s = status("idle");
                android.widget.RemoteViews rv = BaseWidget.draw(this, config(s, true, false), true,
                    id, "OFFLINE", s, size, car);
                WidgetTheme.fitCard(rv, size, host.width, host.height, host.density, host.fillHost);
                manager.updateAppWidget(id, rv);
                Log.i("WidgetLayoutCheck", "HOST_RENDER " + name + " " + host.width + "x" + host.height + " fill=" + host.fillHost);
                report.append("HOST_RENDER ").append(name).append(' ').append(host.width).append('x')
                    .append(host.height).append(" fill=").append(host.fillHost).append('\n');
            }
        }
        car.recycle();
    }

    private void runMatrix() {
        Bitmap car = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.widget_car_preview);
        for (WidgetTheme.Size size : WidgetTheme.Size.values()) {
            for (float scale : new float[]{.75f, 1f, 1.25f, 1.4f, 1.6f}) {
                for (boolean dark : new boolean[]{false, true}) {
                    for (String scenario : new String[]{"idle", "charging", "full", "unknown", "auth"}) {
                        NativeStore.Status s = status(scenario);
                        String tag = size + "/" + scale + "/" + dark + "/" + scenario;
                        View view = render(size, s, config(s, dark, "auth".equals(scenario)),
                            dark, car, Math.round(WidgetTheme.widthDp(size) * scale),
                            Math.round(WidgetTheme.heightDp(size) * scale));
                        inspectCard(view, tag);
                    }
                }
            }
        }
        if (car != null) car.recycle();
        Log.i("WidgetLayoutCheck", "MATRIX checks=" + checks + " failures=" + failures);
        if (getIntent().getBooleanExtra("dumpText", false)) dumpTexts();
    }

    /** 排查用：把每个布局里真实 TextView 的文字与字号打出来（含按钮）。 */
    private void dumpTexts() {
        Bitmap car = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.widget_car_preview);
        for (WidgetTheme.Size size : WidgetTheme.Size.values()) {
            NativeStore.Status s = status("idle");
            View view = render(size, s, config(s, false, false), false, car,
                WidgetTheme.widthDp(size), WidgetTheme.heightDp(size));
            dump(view, size.name());
        }
        // 单按钮隔离：判断是「文字没画」还是「被别的东西盖住」。
        NativeStore.Status s = status("idle");
        View card = render(WidgetTheme.Size.W4x2, s, config(s, false, false), false, car,
            WidgetTheme.widthDp(WidgetTheme.Size.W4x2), WidgetTheme.heightDp(WidgetTheme.Size.W4x2));
        View controls = card.findViewById(R.id.w_controls);
        Bitmap only = Bitmap.createBitmap(controls.getWidth(), controls.getHeight(), Bitmap.Config.ARGB_8888);
        controls.draw(new Canvas(only));
        java.io.File out = new java.io.File(getFilesDir(), "controls_only.png");
        try (java.io.FileOutputStream stream = new java.io.FileOutputStream(out)) {
            only.compress(Bitmap.CompressFormat.PNG, 100, stream);
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        finally { only.recycle(); }
        Log.i("WidgetLayoutCheck", "controls png " + controls.getWidth() + "x" + controls.getHeight());

        // 隔离 2：同一个按钮去掉背景再画一次，区分「背景盖住字」还是「字本身没画」。
        View unlock = card.findViewById(R.id.w_btn_unlock);
        android.graphics.drawable.Drawable bg = ((TextView) unlock).getBackground();
        if (unlock instanceof TextView) ((TextView) unlock).setBackground(null);
        Bitmap noBg = Bitmap.createBitmap(unlock.getWidth(), unlock.getHeight(), Bitmap.Config.ARGB_8888);
        unlock.draw(new Canvas(noBg));
        writePng(noBg, "unlock_nobg.png");
        noBg.recycle();
        if (unlock instanceof TextView) ((TextView) unlock).setBackground(bg);
        Log.i("WidgetLayoutCheck", "unlock nobg " + unlock.getWidth() + "x" + unlock.getHeight()
            + " bg=" + bg + " text='" + (unlock instanceof TextView ? ((TextView) unlock).getText() : "") + "'");

        // 隔离 3：强制红字再画一次；出现红色说明字能画，问题在颜色/主题；仍是空说明字形没进绘制。
        if (unlock instanceof TextView) {
            TextView t = (TextView) unlock;
            android.text.Layout l = t.getLayout();
            Log.i("WidgetLayoutCheck", "unlock layout baseline=" + (l == null ? -1 : l.getLineBaseline(0))
                + " top=" + (l == null ? -1 : l.getLineTop(0)) + " height=" + (l == null ? -1 : l.getHeight())
                + " w=" + t.getWidth() + " h=" + t.getHeight()
                + " padding=" + t.getPaddingLeft() + "," + t.getPaddingTop());
            t.setTextColor(0xFFFF0000);
            Bitmap red = Bitmap.createBitmap(t.getWidth(), t.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas rc = new Canvas(red);
            t.draw(rc);
            // 同一张画布上直接用 Paint 画字：能出现说明画布/位图链路正常，问题在 TextView。
            android.graphics.Paint probe = new android.graphics.Paint();
            probe.setAntiAlias(true);
            probe.setColor(0xFF00FF00);
            probe.setTextSize(24);
            rc.drawText("probe", 4, 40, probe);
            writePng(red, "unlock_red.png");
            red.recycle();
            Log.i("WidgetLayoutCheck", "unlock alpha=" + t.getAlpha() + " vis=" + t.getVisibility()
                + " paintColor=" + Integer.toHexString(t.getPaint().getColor())
                + " textSizePx=" + t.getTextSize() + " transformed=" + t.getPaint().isAntiAlias());

            // 隔离 4：绕过 TextView，直接让 Layout 画同一段字。
            android.text.Layout layout = t.getLayout();
            Bitmap viaLayout = Bitmap.createBitmap(t.getWidth(), t.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas lc = new Canvas(viaLayout);
            if (layout != null) layout.draw(lc);
            writePng(viaLayout, "unlock_layout.png");
            viaLayout.recycle();

            // 隔离 5：重新 setText 触发一次重排版后再画，判断是否只是排版缓存没刷新。
            Bitmap viaReset = Bitmap.createBitmap(t.getWidth(), t.getHeight(), Bitmap.Config.ARGB_8888);
            t.setText(t.getText());
            t.measure(View.MeasureSpec.makeMeasureSpec(t.getWidth(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(t.getHeight(), View.MeasureSpec.EXACTLY));
            t.layout(0, 0, t.getWidth(), t.getHeight());
            t.draw(new Canvas(viaReset));
            writePng(viaReset, "unlock_reset.png");
            viaReset.recycle();

            // 隔离 6：全新 TextView，同样参数；判断是控件实例被 RemoteViews 动作破坏，还是绘制本身的问题。
            TextView fresh = new TextView(this);
            fresh.setText("解锁");
            fresh.setTextSize(20);
            fresh.setTextColor(0xFFFF0000);
            fresh.setGravity(Gravity.CENTER);
            fresh.setBackground(bg);
            fresh.measure(View.MeasureSpec.makeMeasureSpec(t.getWidth(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(t.getHeight(), View.MeasureSpec.EXACTLY));
            fresh.layout(0, 0, t.getWidth(), t.getHeight());
            Bitmap freshBmp = Bitmap.createBitmap(t.getWidth(), t.getHeight(), Bitmap.Config.ARGB_8888);
            fresh.draw(new Canvas(freshBmp));
            writePng(freshBmp, "unlock_fresh.png");
            freshBmp.recycle();
            android.text.Layout fl = fresh.getLayout();
            Log.i("WidgetLayoutCheck", "fresh lines=" + (fl == null ? -1 : fl.getLineCount())
                + " width=" + (fl == null ? -1 : fl.getLineWidth(0))
                + " paintColor=" + Integer.toHexString(fresh.getPaint().getColor())
                + " layoutPaintColor=" + (fl == null ? -1 : fl.getPaint().getColor()));

            // 隔离 7：把被 inflate 的按钮平移到画布中央再画，抓"字画到视图外"的情况。
            Bitmap shifted = Bitmap.createBitmap(t.getWidth() * 2, t.getHeight() * 2, Bitmap.Config.ARGB_8888);
            Canvas sc = new Canvas(shifted);
            sc.translate(t.getWidth() / 2f, t.getHeight() / 2f);
            t.draw(sc);
            writePng(shifted, "unlock_shifted.png");
            shifted.recycle();
            Log.i("WidgetLayoutCheck", "inflated scroll=" + t.getScrollX() + "," + t.getScrollY()
                + " compoundPad=" + t.getCompoundPaddingLeft() + "," + t.getCompoundPaddingTop()
                + " gravity=" + t.getGravity()
                + " textSizePx=" + t.getTextSize() + " freshTextSizePx=" + fresh.getTextSize()
                + " lineLeft=" + (layout == null ? -1 : layout.getLineLeft(0))
                + " lineRight=" + (layout == null ? -1 : layout.getLineRight(0))
                + " lineBaseline=" + (layout == null ? -1 : layout.getLineBaseline(0)));
        }
        if (car != null) car.recycle();
    }

    private void writePng(Bitmap bitmap, String name) {
        try (java.io.FileOutputStream stream = new java.io.FileOutputStream(new java.io.File(getFilesDir(), name))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    private void dump(View view, String tag) {
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            android.text.Layout layout = text.getLayout();
            Log.i("WidgetLayoutCheck", "text " + tag + " " + id(view) + " size=" + text.getTextSize()
                + " color=" + Integer.toHexString(text.getCurrentTextColor())
                + " vis=" + text.getVisibility()
                + " box=" + text.getLeft() + "," + text.getTop() + "," + text.getRight() + "," + text.getBottom()
                + " lines=" + (layout == null ? -1 : layout.getLineCount())
                + " paintSize=" + text.getPaint().getTextSize()
                + " paintAlpha=" + text.getPaint().getAlpha()
                + " measure=" + text.getPaint().measureText(String.valueOf(text.getText()))
                + " lineWidth=" + (layout != null && layout.getLineCount() > 0 ? layout.getLineWidth(0) : -1)
                + " '" + text.getText() + "'");
        }
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            dump(((ViewGroup) view).getChildAt(i), tag);
        }
    }

    private void inspectCard(View view, String tag) {
        checks++;
        View card = view.findViewById(R.id.w_root);
        View controls = view.findViewById(R.id.w_controls);
        if (controls != null && controls.getVisibility() == View.VISIBLE) {
            int gap = card.getHeight() - controls.getBottom();
            if (Math.abs(gap - card.getPaddingBottom()) > 1) fail(tag, "bottomGap=" + gap + " padding=" + card.getPaddingBottom());
        }
        View refresh = view.findViewById(R.id.w_refresh);
        if (refresh != null) {
            ViewGroup header = (ViewGroup) refresh.getParent();
            if (Math.abs(header.getWidth() - refresh.getRight()) > 1) fail(tag, "refresh not right-aligned");
        }
        View hero = view.findViewById(R.id.w_hero);
        if (hero != null && hero.getHeight() <= 0) fail(tag, "empty hero");
        View subtitle = view.findViewById(R.id.w_subtitle);
        if (subtitle != null) {
            if (!(refresh instanceof ImageView) || ((ImageView) refresh).getDrawable() == null
                    || !getString(R.string.widget_refresh).contentEquals(refresh.getContentDescription())) {
                fail(tag, "missing refresh icon or description");
            }
            if (subtitle.getVisibility() == View.VISIBLE && (subtitle.getBackground() != null
                    || rawBounds(subtitle, card)[1] < rawBounds(view.findViewById(R.id.w_title), card)[3])) {
                fail(tag, "state is not a plain subtitle");
            }
            int[] soc = rawBounds(view.findViewById(R.id.w_soc), card);
            int[] charge = rawBounds(view.findViewById(R.id.w_charge), card);
            if (charge[0] != soc[0] || charge[1] < soc[3]) fail(tag, "charge not below battery");
            View progress = view.findViewById(R.id.w_progress);
            if (progress.getVisibility() == View.VISIBLE) {
                int[] bar = rawBounds(progress, card);
                int gap = bar[1] - charge[3];
                if (gap < 0 || gap > dp(4) + 1) fail(tag, "data-to-bar gap=" + gap);
                if (controls.getVisibility() == View.VISIBLE && controls.getTop() - bar[3] <= gap) {
                    fail(tag, "bar too close to controls");
                }
                if (view.findViewById(R.id.w_car_box).getVisibility() == View.GONE
                        && progress.getWidth() != hero.getWidth()) fail(tag, "bar not full width");
            }
        }
        // 胶囊：文字必须真正被包住——既要有墨迹，且墨迹左右各留出内边距，不能贴边溢出。
        for (int id : new int[]{R.id.w_lock, R.id.w_seat}) {
            View pill = view.findViewById(id);
            if (pill == null || pill.getVisibility() != View.VISIBLE) continue;
            int[] ink = inkBounds(pill);
            if (ink == null) { fail(tag, "no pill ink id=" + id(pill)); continue; }
            int pad = dp(2);
            if (ink[0] < pad || ink[2] > pill.getWidth() - pad) {
                fail(tag, "pill text not inset id=" + id(pill)
                    + " ink=" + ink[0] + ".." + ink[2] + " width=" + pill.getWidth());
            }
        }
        // 像素级：按钮/胶囊里的文字必须真的被画出来（只查边界会漏掉「字排到视图外」这类静默失败）。
        for (int id : new int[]{R.id.w_btn_unlock, R.id.w_btn_lock, R.id.w_btn_horn, R.id.w_btn_seat}) {
            View button = view.findViewById(id);
            if (button == null || button.getVisibility() != View.VISIBLE) continue;
            if (!drawsInk(button)) fail(tag, "no text ink id=" + id(button));
        }
        inspect(view, card, tag);
    }

    /**
     * 离屏画两次（有字 / 无字）取差集，得到真实字形像素的包围盒 [left, top, right, bottom]。
     * 直接拿「和角落颜色不同」当墨迹会把胶囊外轮廓算进去，看不出文字有没有贴边。
     */
    private int[] inkBounds(View view) {
        int w = view.getWidth(), h = view.getHeight();
        if (w <= 0 || h <= 0) return null;
        if (!(view instanceof TextView)) return null;
        TextView text = (TextView) view;
        CharSequence original = text.getText();
        int originalLeft = text.getLeft(), originalTop = text.getTop();
        int originalRight = text.getRight(), originalBottom = text.getBottom();
        int originalMeasuredWidth = text.getMeasuredWidth(), originalMeasuredHeight = text.getMeasuredHeight();
        int originalScrollX = text.getScrollX(), originalScrollY = text.getScrollY();
        Bitmap withText = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Bitmap withoutText = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            text.draw(new Canvas(withText));
            text.setText("");
            text.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            text.layout(0, 0, w, h);
            text.draw(new Canvas(withoutText));
            int left = w, top = h, right = -1, bottom = -1;
            for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) {
                if (withText.getPixel(x, y) != withoutText.getPixel(x, y)) {
                    if (x < left) left = x;
                    if (x > right) right = x;
                    if (y < top) top = y;
                    if (y > bottom) bottom = y;
                }
            }
            return right < 0 ? null : new int[]{left, top, right, bottom};
        } finally {
            text.setText(original);
            text.measure(View.MeasureSpec.makeMeasureSpec(originalMeasuredWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(originalMeasuredHeight, View.MeasureSpec.EXACTLY));
            text.layout(originalLeft, originalTop, originalRight, originalBottom);
            text.scrollTo(originalScrollX, originalScrollY);
            withText.recycle();
            withoutText.recycle();
        }
    }

    /** 在按钮范围内离屏画一次，看是否有和背景不同的像素；字号排到视图外时这里会是 0。 */
    private boolean drawsInk(View view) {
        int w = view.getWidth(), h = view.getHeight();
        if (w <= 0 || h <= 0) return false;
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            view.draw(new Canvas(bitmap));
            int first = bitmap.getPixel(1, 1);
            for (int x = 0; x < w; x += 2) for (int y = 0; y < h; y += 2) {
                if (bitmap.getPixel(x, y) != first) return true;
            }
            return false;
        } finally {
            bitmap.recycle();
        }
    }

    private void inspect(View view, View card, String tag) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view.getId() == R.id.w_progress && (view.getWidth() == 0 || view.getHeight() == 0)) fail(tag, "empty progress");
        if (view != card && view.getId() != R.id.w_host && view.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) view.getParent();
            if (parent.getClipChildren() && (view.getLeft() < 0 || view.getTop() < 0
                || view.getRight() > parent.getWidth() + 1 || view.getBottom() > parent.getHeight() + 1)) {
                fail(tag, "ancestor clip id=" + id(view));
            }
        }
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            android.text.Layout layout = text.getLayout();
            if (layout != null && text.length() > 0) {
                for (int i = 0; i < layout.getLineCount(); i++) {
                    if (layout.getEllipsisCount(i) > 0 && text.getId() != R.id.w_title) fail(tag, "ellipsis=" + text.getText());
                }
                int available = text.getHeight() - text.getCompoundPaddingTop() - text.getCompoundPaddingBottom();
                if (layout.getHeight() > available + 1) fail(tag, "text height=" + text.getText() + " needs=" + layout.getHeight() + " available=" + available);
            }
        }
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            inspect(((ViewGroup) view).getChildAt(i), card, tag);
        }
    }

    private String id(View view) {
        try { return getResources().getResourceEntryName(view.getId()); }
        catch (Exception ignored) { return String.valueOf(view.getId()); }
    }

    private void fail(String tag, String message) {
        failures++; Log.e("WidgetLayoutCheck", tag + " " + message);
        report.append("FAIL ").append(tag).append(' ').append(message).append('\n');
    }

    private Bitmap snapshot(View view) {
        Bitmap bitmap = Bitmap.createBitmap(view.getMeasuredWidth(), view.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        return bitmap;
    }

    private void exportPreviews() {
        NativeStore.Status s = WidgetPreview.sampleStatus(this);
        Bitmap car = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.widget_car_preview);
        for (boolean dark : new boolean[]{false, true}) for (WidgetTheme.Size size : WidgetTheme.Size.values()) {
            BaseWidget.Config config = new BaseWidget.Config(false, false, dark ? 1 : 0, 0,
                getString(R.string.widget_preview_title), s.updatedAt);
            View view = render(size, s, config, dark, car, WidgetTheme.widthDp(size), WidgetTheme.heightDp(size));
            Bitmap bitmap = snapshot(view);
            String shape = size == WidgetTheme.Size.S1 ? "1x1" : size == WidgetTheme.Size.S2 ? "2x2"
                : size == WidgetTheme.Size.W4x2 ? "4x2" : "4x4";
            String filename = "widget_preview_" + shape + (dark ? "_dark" : "_light") + ".png";
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(getFilesDir(), filename))) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
                Log.i("WidgetLayoutCheck", "export=" + filename);
            } catch (java.io.IOException e) { throw new IllegalStateException(e); }
            finally { bitmap.recycle(); }
        }
        if (car != null) car.recycle();
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
}
