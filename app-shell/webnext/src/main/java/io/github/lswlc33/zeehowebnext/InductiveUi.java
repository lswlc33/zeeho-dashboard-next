package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Map;

/** 感应测试页共用的纯系统 UI；用色阶分层，不把模块 App 的 Material 类带进轻量壳。 */
final class InductiveUi {
    final int page, surface, inset, text, muted, primary, onPrimary;
    final int primaryContainer, onPrimaryContainer, success, warning, danger;
    private final Activity activity;
    private final boolean dark;

    InductiveUi(Activity activity) {
        this.activity = activity;
        dark = dark(activity);
        // 只取本机主题快照；不等网页、字体或业务请求，也不在构造时写设置。
        Map<String, ?> palette = activity.getSharedPreferences("webnext", Context.MODE_PRIVATE).getAll();
        page = color(palette, "last_theme_page", color(palette, "last_surface_bg",
            color(palette, "last_theme_background", fallback(R.color.inductive_page_light, R.color.inductive_page_dark))));
        surface = color(palette, "last_theme_surface", fallback(R.color.inductive_surface_light, R.color.inductive_surface_dark));
        inset = color(palette, "last_theme_inset", fallback(R.color.inductive_inset_light, R.color.inductive_inset_dark));
        text = color(palette, "last_theme_text", fallback(R.color.inductive_text_light, R.color.inductive_text_dark));
        muted = color(palette, "last_theme_muted", fallback(R.color.inductive_muted_light, R.color.inductive_muted_dark));
        primary = color(palette, "last_theme_primary", fallback(R.color.inductive_primary_light, R.color.inductive_primary_dark));
        onPrimary = color(palette, "last_theme_onPrimary", fallback(R.color.inductive_on_primary_light, R.color.inductive_on_primary_dark));
        primaryContainer = color(palette, "last_theme_primaryContainer", fallback(R.color.inductive_primary_container_light, R.color.inductive_primary_container_dark));
        onPrimaryContainer = color(palette, "last_theme_onPrimaryContainer", fallback(R.color.inductive_on_primary_container_light, R.color.inductive_on_primary_container_dark));
        success = color(palette, "last_theme_success", fallback(R.color.inductive_success_light, R.color.inductive_success_dark));
        warning = color(palette, "last_theme_warning", fallback(R.color.inductive_warning_light, R.color.inductive_warning_dark));
        danger = color(palette, "last_theme_danger", fallback(R.color.inductive_danger_light, R.color.inductive_danger_dark));
    }

    /** 必须在 super.onCreate 前调用；手选模式与系统相反时，系统配对/导出确认框也要匹配。 */
    static void applyTheme(Activity activity) {
        activity.setTheme(dark(activity) ? R.style.InductiveThemeDark : R.style.InductiveThemeLight);
    }

    private static boolean dark(Activity activity) {
        boolean system = (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        SharedPreferences preferences = activity.getSharedPreferences("webnext", Context.MODE_PRIVATE);
        try { return preferences.getBoolean("last_dark", system); }
        catch (RuntimeException malformed) { return system; }
    }

    private int fallback(int light, int night) { return activity.getColor(dark ? night : light); }

    private static int color(Map<String, ?> palette, String key, int fallback) {
        Object value = palette.get(key);
        // 桥只保存不透明 ARGB；旧版或损坏的主题不能把页面变透明，漏出系统默认窗口。
        return value instanceof Integer && ((Integer) value >>> 24) == 255 ? (Integer) value : fallback;
    }

    int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }

    void window() {
        Window window = activity.getWindow();
        window.setStatusBarColor(page);
        window.setNavigationBarColor(page);
        if (Build.VERSION.SDK_INT >= 28) window.setNavigationBarDividerColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false);
        window.getDecorView().setSystemUiVisibility(dark ? 0
            : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    /** 未挂载的纵向容器；页面留白由调用方给，避免嵌套卡片重复吃掉横向空间。 */
    LinearLayout column() {
        LinearLayout value = new LinearLayout(activity);
        value.setOrientation(LinearLayout.VERTICAL);
        return value;
    }

    LinearLayout card(LinearLayout parent) {
        LinearLayout value = column();
        value.setPadding(dp(16), dp(14), dp(16), dp(14));
        value.setBackground(shape(surface, 18));
        flat(value);
        attach(parent, value, 12);
        return value;
    }

    TextView text(LinearLayout parent, CharSequence value, int sp, boolean secondary) {
        TextView view = label(value, sp, secondary);
        attach(parent, view, 8);
        return view;
    }

    /** 不挂载的文本：给 ScrollView 视口等自有布局用，样式与 {@link #text} 完全一致。 */
    TextView label(CharSequence value, int sp, boolean secondary) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(secondary ? muted : text);
        view.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        view.setLineSpacing(dp(2), 1);
        return view;
    }

    /** 卡片内部再降一层：滚动视口/输入框用 surface，与卡片同色但带圆角边界。 */
    void inputBackground(View view, int radius) {
        view.setBackground(shape(surface, radius));
    }

    TextView title(LinearLayout parent, CharSequence value, int sp, boolean secondary) {
        TextView view = text(parent, value, sp, secondary);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    Button button(LinearLayout parent, int stringId, boolean prominent) {
        Button value = new Button(activity);
        value.setText(stringId);
        value.setAllCaps(false);
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        value.setMinHeight(dp(48));
        value.setMinimumHeight(dp(48));
        value.setPadding(dp(20), dp(10), dp(20), dp(10));
        value.setGravity(Gravity.CENTER);
        int fill = prominent ? primary : inset;
        int foreground = prominent ? onPrimary : text;
        value.setBackground(states(fill, foreground, 24, true));
        value.setBackgroundTintList(null);
        value.setTextColor(textStates(foreground));
        flat(value);
        attach(parent, value, 8);
        return value;
    }

    /** 次级入口是有 48dp 热区的文字动作，不和导出/运行主按钮抢同一层权重。 */
    TextView action(LinearLayout parent, int stringId) {
        TextView value = text(parent, activity.getString(stringId), 14, false);
        value.setMinHeight(dp(48));
        value.setPadding(dp(12), dp(8), dp(12), dp(8));
        value.setGravity(Gravity.CENTER_VERTICAL);
        value.setClickable(true);
        value.setFocusable(true);
        value.setBackground(states(Color.TRANSPARENT, primary, 12, false));
        value.setTextColor(textStates(primary));
        flat(value);
        return value;
    }

    /** 子元素仍按单次挂载；等分宽度由调用方显式给 weight，不偷偷重写其布局。 */
    LinearLayout row(LinearLayout parent) {
        LinearLayout value = new LinearLayout(activity);
        value.setOrientation(LinearLayout.HORIZONTAL);
        value.setGravity(Gravity.CENTER_VERTICAL);
        attach(parent, value, 8);
        return value;
    }

    TextView tab(LinearLayout parent, int stringId, boolean selected, Runnable click) {
        TextView value = text(parent, activity.getString(stringId), 14, false);
        value.setMinHeight(dp(48));
        value.setPadding(dp(8), dp(8), dp(8), dp(8));
        value.setGravity(Gravity.CENTER);
        value.setClickable(true);
        value.setFocusable(true);
        value.setOnClickListener(view -> { if (click != null) click.run(); });
        tabSelected(value, selected);
        return value;
    }

    void tabSelected(TextView value, boolean selected) {
        value.setSelected(selected);
        value.setTextColor(selected ? primary : muted);
        value.setTypeface(Typeface.create(selected ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        if (selected) {
            LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{shape(Color.TRANSPARENT, 0), shape(primary, 3)});
            layers.setLayerHeight(1, dp(3));
            layers.setLayerGravity(1, Gravity.BOTTOM);
            layers.setLayerInset(1, dp(12), 0, dp(12), 0);
            value.setBackground(layers);
        } else value.setBackground(shape(Color.TRANSPARENT, 0));
        flat(value);
    }

    /** 只为测试/观察结果上色；颜色不提升为车端认证或解锁判据。 */
    void tone(TextView value, String outcome) {
        int color = muted;
        if ("passed".equals(outcome) || "completed".equals(outcome) || "observed".equals(outcome)) color = success;
        else if ("failed".equals(outcome) || "error".equals(outcome)) color = danger;
        else if ("cancelled".equals(outcome) || "skipped".equals(outcome) || "limited".equals(outcome) || "timeout".equals(outcome)) color = warning;
        else if ("running".equals(outcome) || "loading".equals(outcome)) color = primary;
        value.setTextColor(color);
    }

    private void attach(LinearLayout parent, View view, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(margin);
        parent.addView(view, params);
    }

    private GradientDrawable shape(int fill, int radius) {
        GradientDrawable value = new GradientDrawable();
        value.setColor(fill);
        value.setCornerRadius(dp(radius));
        return value;
    }

    private StateListDrawable states(int fill, int foreground, int radius, boolean filled) {
        StateListDrawable value = new StateListDrawable();
        value.addState(new int[]{-android.R.attr.state_enabled}, shape(filled ? mix(text, surface, .12f) : Color.TRANSPARENT, radius));
        value.addState(new int[]{android.R.attr.state_pressed}, shape(mix(foreground, filled ? fill : surface, .10f), radius));
        value.addState(new int[0], shape(fill, radius));
        return value;
    }

    private ColorStateList textStates(int foreground) {
        return new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[0]},
            new int[]{mix(text, surface, .38f), foreground});
    }

    private static int mix(int foreground, int background, float alpha) {
        int red = Math.round(Color.red(foreground) * alpha + Color.red(background) * (1 - alpha));
        int green = Math.round(Color.green(foreground) * alpha + Color.green(background) * (1 - alpha));
        int blue = Math.round(Color.blue(foreground) * alpha + Color.blue(background) * (1 - alpha));
        return Color.rgb(red, green, blue);
    }

    private static void flat(View value) {
        value.setElevation(0);
        value.setStateListAnimator(null);
        value.setOutlineProvider(null);
    }
}
