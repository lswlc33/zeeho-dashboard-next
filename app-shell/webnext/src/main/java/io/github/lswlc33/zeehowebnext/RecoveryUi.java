package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

/** 框架控件实现平面 MD3 语义层级，不引入网页或额外 UI 依赖。 */
final class RecoveryUi {
    final Activity activity;
    final boolean dark;
    final int surface, container, dialogSurface, onSurface, muted, primary, onPrimary, primaryContainer,
        onPrimaryContainer, errorContainer, onErrorContainer;
    LinearLayout content, errorCard;
    private LinearLayout pageRoot, welcomeGroup;
    private ScrollView welcomeViewport;
    private View resourceFooter;
    private final ViewTreeObserver.OnGlobalLayoutListener welcomeLayout = this::positionWelcome;
    ScrollView backupBody, versionBody;
    TextView error, status, bytes, accounts, versions, engineHint;
    TextView appVersion, panelVersion, webView, minimum;
    RadioGroup softwareLine;
    RadioButton softwareOfficial, softwareCf;
    ProgressBar progress;
    Button initialize, cancel, enter, copy, paste, input, update, backupMenu, versionMenu;

    RecoveryUi(Activity activity) {
        this.activity = activity;
        dark = isDark(activity);
        surface = tone("neutral1", dark ? 1000 : 10, R.color.recovery_surface);
        container = tone("neutral1", dark ? 900 : 50, R.color.recovery_surface_container);
        // 弹窗使用 surfaceContainerHigh，与页面和输入框的 surface 分层。
        dialogSurface = Build.VERSION.SDK_INT >= 31
            ? tone("neutral1", dark ? 800 : 100, R.color.recovery_surface_container)
            : (dark ? 0xff2b2930 : 0xffece6f0);
        onSurface = tone("neutral1", dark ? 100 : 900, R.color.recovery_on_surface);
        muted = tone("neutral2", dark ? 200 : 700, R.color.recovery_on_surface_variant);
        primary = tone("accent1", dark ? 200 : 600, R.color.recovery_primary);
        onPrimary = tone("accent1", dark ? 800 : 0, R.color.recovery_on_primary);
        primaryContainer = tone("accent1", dark ? 700 : 100, R.color.recovery_primary_container);
        onPrimaryContainer = tone("accent1", dark ? 100 : 900, R.color.recovery_on_primary_container);
        // 系统调色板没有 error 槽位，保留 MD3 的独立错误语义色。
        errorContainer = activity.getColor(R.color.recovery_error_container);
        onErrorContainer = activity.getColor(R.color.recovery_on_error_container);
    }

    static boolean isDark(Activity a) {
        return (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
    }

    @android.annotation.SuppressLint("DiscouragedApi")
    private int tone(String palette, int suffix, int fallback) {
        if (Build.VERSION.SDK_INT >= 31) {
            int id = activity.getResources().getIdentifier("system_" + palette + "_" + suffix, "color", "android");
            if (id != 0) try { return activity.getColor(id); } catch (RuntimeException unavailable) { }
        }
        return activity.getColor(fallback);
    }

    void build() {
        Window window = activity.getWindow();
        window.setStatusBarColor(surface); window.setNavigationBarColor(surface);
        int flags = window.getDecorView().getSystemUiVisibility();
        flags = dark ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR : flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 26) flags = dark ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            : flags | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        window.getDecorView().setSystemUiVisibility(flags);
        LinearLayout root = column(); root.setBackgroundColor(surface);
        pageRoot = root;
        LinearLayout toolbar = new LinearLayout(activity);
        toolbar.setGravity(Gravity.CENTER_VERTICAL); toolbar.setPadding(dp(16), 0, dp(16), 0);
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));
        versionMenu = button(toolbar, R.string.recovery_version_title, false);
        View spacer = new View(activity);
        toolbar.addView(spacer, new LinearLayout.LayoutParams(0, 0, 1));
        backupMenu = button(toolbar, R.string.recovery_backup_title, false);
        toolbar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        for (Button action : new Button[] {versionMenu, backupMenu}) {
            action.setTextSize(14); styleButton(action, surface, primary);
            action.setMinWidth(dp(48)); action.setMinimumWidth(dp(48));
            action.setPadding(dp(12), dp(8), dp(12), dp(8));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.topMargin = dp(8); p.bottomMargin = dp(8);
            action.setLayoutParams(p);
        }
        ScrollView scroll = new ScrollView(activity);
        welcomeViewport = scroll;
        scroll.setFillViewport(true); scroll.setClipToPadding(false);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        content = column(); content.setPadding(dp(24), dp(8), dp(24), dp(16));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        // 系统栏和键盘统一避让整个布局，固定栏不覆盖可滚动内容。
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        // 以整个窗口的中心定位，底部资源栏只参与碰撞避让，不改变居中基准。
        content.setGravity(Gravity.TOP);
        LinearLayout welcome = column(); welcome.setGravity(Gravity.CENTER_HORIZONTAL);
        welcomeGroup = welcome;
        welcome.setPadding(0, dp(16), 0, dp(16));
        content.addView(welcome, new LinearLayout.LayoutParams(-1, -2));
        ImageView logo = new ImageView(activity); logo.setImageResource(R.mipmap.ic_launcher);
        logo.setContentDescription(activity.getString(R.string.app_name));
        LinearLayout.LayoutParams icon = new LinearLayout.LayoutParams(dp(80), dp(80));
        icon.gravity = Gravity.CENTER_HORIZONTAL; icon.bottomMargin = dp(20); welcome.addView(logo, icon);
        TextView title = text(R.string.recovery_title, 28, onSurface, true);
        title.setGravity(Gravity.CENTER); add(welcome, title);
        TextView subtitle = text(R.string.recovery_subtitle, 16, muted, false);
        subtitle.setGravity(Gravity.CENTER); add(welcome, subtitle);
        // 底栏自然包裹卡片和按钮；大字体时按可用空间限高并滚动，不挤掉欢迎区。
        ScrollView footerScroll = new ScrollView(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
                    heightSpec = MeasureSpec.makeMeasureSpec(Math.round(MeasureSpec.getSize(heightSpec) * 0.6f),
                        MeasureSpec.AT_MOST);
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        footerScroll.setClipToPadding(false);
        resourceFooter = footerScroll;
        root.addView(footerScroll, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout footer = column(); footer.setPadding(dp(24), 0, dp(24), dp(8));
        footerScroll.addView(footer, new ScrollView.LayoutParams(-1, -2));
        LinearLayout resources = card(footer, container);
        // 标题就是状态字段，Activity 更新时不会留下第二份状态文案。
        status = text(0, 20, onSurface, true);
        status.setText(activity.getString(R.string.recovery_status_title,
            activity.getString(R.string.recovery_status_pending)));
        add(resources, status);
        // 保留渲染字段，但错误信息属于初始化卡内部，不再单独抢占欢迎区。
        errorCard = column(); add(resources, errorCard);
        error = text(0, 16, onErrorContainer, false);
        errorCard.addView(error, new LinearLayout.LayoutParams(-1, -2));
        errorCard.setVisibility(View.GONE);
        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000); progress.setIndeterminate(true);
        progress.setProgressTintList(ColorStateList.valueOf(primary));
        progress.setIndeterminateTintList(ColorStateList.valueOf(primary));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(primaryContainer));
        progress.setVisibility(View.GONE);
        add(resources, progress); bytes = text(0, 14, muted, false); add(resources, bytes);
        initialize = button(resources, R.string.recovery_initialize, true);
        cancel = button(resources, R.string.recovery_cancel, false); cancel.setVisibility(View.GONE);
        enter = button(footer, R.string.recovery_enter, true); enter.setEnabled(false);
        // 弹窗内容只构造一次，按钮引用与 Activity 的监听保持不变，不挂到欢迎页。
        LinearLayout backup = column(); backup.setPadding(dp(24), dp(8), dp(24), dp(8));
        add(backup, text(R.string.recovery_backup_hint, 14, muted, false));
        accounts = text(R.string.recovery_account_loading, 16, onSurface, false); add(backup, accounts);
        copy = button(backup, R.string.recovery_copy, false);
        paste = button(backup, R.string.recovery_paste, false);
        input = button(backup, R.string.recovery_input, false);
        ((LinearLayout.LayoutParams) input.getLayoutParams()).bottomMargin = 0;
        backupBody = dialogBody(backup);
        LinearLayout version = column(); version.setPadding(dp(24), dp(8), dp(24), dp(8));
        // 旧字段仅兼容旧渲染代码，不再挂载，避免版本信息重复显示。
        versions = text(R.string.recovery_version_loading, 14, muted, false);
        appVersion = versionValue(version, R.string.recovery_app_version_label);
        panelVersion = versionValue(version, R.string.recovery_panel_version_label);
        webView = versionValue(version, R.string.recovery_webview_label);
        minimum = versionValue(version, R.string.recovery_minimum_label);
        engineHint = text(0, 14, muted, false); add(version, engineHint);
        engineHint.setVisibility(View.GONE);
        add(version, text(R.string.recovery_software_line_label, 14, muted, true));
        softwareLine = new RadioGroup(activity); softwareLine.setOrientation(LinearLayout.VERTICAL);
        softwareOfficial = softwareChoice(R.string.recovery_software_line_official);
        softwareCf = softwareChoice(R.string.recovery_software_line_cf);
        softwareLine.addView(softwareOfficial, new RadioGroup.LayoutParams(-1, -2));
        softwareLine.addView(softwareCf, new RadioGroup.LayoutParams(-1, -2));
        add(version, softwareLine);
        update = button(version, R.string.recovery_update, false);
        ((LinearLayout.LayoutParams) update.getLayoutParams()).bottomMargin = 0;
        versionBody = dialogBody(version);
        activity.setContentView(root);
        root.getViewTreeObserver().addOnGlobalLayoutListener(welcomeLayout);
        root.requestApplyInsets();
    }

    void destroy() {
        // 深色/方向重建时撤掉旧宿主布局监听，新页面按自己的尺寸与语义色重新建立。
        if (pageRoot != null && pageRoot.getViewTreeObserver().isAlive()) {
            pageRoot.getViewTreeObserver().removeOnGlobalLayoutListener(welcomeLayout);
        }
    }

    static int welcomeTop(int windowTop, int windowHeight, int regionTop, int regionBottom,
                          int welcomeHeight, int gap) {
        int centered = windowTop + (windowHeight - welcomeHeight) / 2;
        int lowest = regionBottom - gap - welcomeHeight;
        return Math.max(regionTop + gap, Math.min(centered, lowest));
    }

    private void positionWelcome() {
        if (welcomeGroup == null || welcomeGroup.getHeight() == 0 || pageRoot.getHeight() == 0) return;
        View window = activity.getWindow().getDecorView();
        int[] windowPosition = new int[2], viewportPosition = new int[2], footerPosition = new int[2];
        window.getLocationOnScreen(windowPosition);
        welcomeViewport.getLocationOnScreen(viewportPosition);
        resourceFooter.getLocationOnScreen(footerPosition);
        View first = welcomeGroup.getChildAt(0);
        View last = welcomeGroup.getChildAt(welcomeGroup.getChildCount() - 1);
        int visibleHeight = last.getBottom() - first.getTop();
        int top = welcomeTop(windowPosition[1], window.getHeight(),
            viewportPosition[1] + first.getTop(), footerPosition[1],
            visibleHeight, dp(8)) - first.getTop();
        LinearLayout.LayoutParams layout = (LinearLayout.LayoutParams) welcomeGroup.getLayoutParams();
        int margin = Math.max(0, top - viewportPosition[1] - content.getPaddingTop());
        if (layout.topMargin != margin) {
            layout.topMargin = margin;
            welcomeGroup.setLayoutParams(layout);
        }
    }

    private ScrollView dialogBody(LinearLayout body) {
        // AlertDialog 的 customPanel 可能分到剩余整屏；仍按内容包裹，只在超高时滚动。
        ScrollView scroll = new ScrollView(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int screenHeight = activity.getWindow().getDecorView().getHeight();
                if (screenHeight <= 0) screenHeight = getResources().getDisplayMetrics().heightPixels;
                int maxHeight = Math.round(screenHeight * 0.6f);
                if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
                    maxHeight = Math.min(maxHeight, MeasureSpec.getSize(heightSpec));
                }
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST));
            }
        };
        scroll.setFillViewport(false);
        scroll.setLayoutParams(new android.view.ViewGroup.LayoutParams(-1, -2));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        return scroll;
    }

    private TextView versionValue(LinearLayout parent, int label) {
        LinearLayout section = column(); add(parent, section);
        section.addView(text(label, 14, muted, true), new LinearLayout.LayoutParams(-1, -2));
        TextView value = text(R.string.recovery_version_loading, 16, onSurface, false);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = dp(4);
        section.addView(value, p);
        return value;
    }

    private RadioButton softwareChoice(int label) {
        // 只暴露控件和稳定的本次实例 ID，选中状态与更新线路由 Activity 接线。
        RadioButton choice = new RadioButton(activity);
        choice.setId(View.generateViewId()); choice.setText(label);
        choice.setTextSize(16); choice.setTextColor(onSurface);
        choice.setMinHeight(dp(48)); choice.setPadding(dp(8), dp(4), dp(8), dp(4));
        choice.setButtonTintList(new ColorStateList(
            new int[][] {new int[] {android.R.attr.state_checked}, new int[] {}},
            new int[] {primary, muted}));
        return choice;
    }

    LinearLayout column() {
        LinearLayout v = new LinearLayout(activity); v.setOrientation(LinearLayout.VERTICAL); return v;
    }

    LinearLayout card(LinearLayout parent, int color) {
        LinearLayout v = column(); v.setPadding(dp(20), dp(16), dp(20), dp(16));
        v.setBackground(shape(color, 24)); v.setElevation(0); add(parent, v); return v;
    }

    TextView text(int string, int size, int color, boolean heading) {
        TextView v = new TextView(activity); v.setTextSize(size); v.setTextColor(color);
        v.setTypeface(Typeface.create("sans-serif", heading ? Typeface.BOLD : Typeface.NORMAL));
        if (string != 0) v.setText(string);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        if (heading && Build.VERSION.SDK_INT >= 28) v.setAccessibilityHeading(true);
        return v;
    }

    Button button(LinearLayout parent, int string, boolean filled) {
        Button v = new Button(activity); v.setText(string); v.setAllCaps(false); v.setTextSize(16);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        v.setMinWidth(dp(48)); v.setMinimumWidth(dp(48));
        v.setMinHeight(dp(48)); v.setMinimumHeight(dp(48)); v.setPadding(dp(20), dp(12), dp(20), dp(12));
        styleButton(v, filled ? primary : primaryContainer, filled ? onPrimary : onPrimaryContainer);
        // 只有初始化/取消收窄；进入面板等其余按钮保留原有整行布局。
        boolean compact = string == R.string.recovery_initialize || string == R.string.recovery_cancel;
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(compact
            ? LinearLayout.LayoutParams.WRAP_CONTENT : LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        p.gravity = Gravity.LEFT; p.topMargin = dp(8); p.bottomMargin = dp(8);
        parent.addView(v, p); return v;
    }

    private void styleButton(Button button, int bg, int fg) {
        // 禁用态只用当前动态 onSurface 的透明度，不沿用主色，也不让主题 tint 染蓝。
        int[] disabled = new int[] {-android.R.attr.state_enabled};
        button.setTextColor(new ColorStateList(new int[][] {disabled, new int[] {}},
            new int[] {withAlpha(onSurface, 0.38f), fg}));
        StateListDrawable background = new StateListDrawable();
        background.addState(disabled, shape(withAlpha(onSurface, 0.12f), 28));
        background.addState(new int[] {}, new RippleDrawable(
            ColorStateList.valueOf(withAlpha(fg, 0.14f)), shape(bg, 28), null));
        button.setBackgroundTintList(null);
        button.setBackground(background);
        button.setElevation(0); button.setStateListAnimator(null);
    }

    private int withAlpha(int color, float opacity) {
        return (color & 0x00ffffff) | (Math.round(255 * opacity) << 24);
    }

    EditText secretInput() {
        EditText v = new EditText(activity);
        v.setTextSize(16); v.setTextColor(onSurface); v.setHintTextColor(muted);
        v.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        v.setGravity(Gravity.TOP); v.setMinLines(4); v.setMaxLines(8); v.setMinHeight(dp(96));
        v.setPadding(dp(16), dp(16), dp(16), dp(16)); v.setBackground(shape(surface, 16));
        v.setSaveEnabled(false); v.setSaveFromParentEnabled(false); v.setFreezesText(false);
        // 即使弹窗被框架恢复，也不让层级状态或个性化输入学习持久化备份凭据。
        v.setImeOptions(v.getImeOptions() | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        if (Build.VERSION.SDK_INT >= 26) v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        v.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        v.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(1024 * 1024)});
        return v;
    }

    void styleDialog(AlertDialog dialog) {
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(shape(dialogSurface, 28));
            dialog.getWindow().setElevation(0);
        }
        for (int which : new int[] {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL}) {
            Button button = dialog.getButton(which);
            if (button != null) { button.setAllCaps(false);
                button.setMinHeight(dp(48)); button.setMinimumHeight(dp(48));
                styleButton(button, dialogSurface, primary); }
        }
    }

    void add(LinearLayout parent, View child) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(8); p.bottomMargin = dp(8); parent.addView(child, p);
    }
    private GradientDrawable shape(int color, int radius) {
        GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d;
    }
    int dp(int value) { return Math.round(activity.getResources().getDisplayMetrics().density * value); }
}
