package io.github.lswlc33.zeehowebnext;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.util.TypedValue;
import android.widget.RemoteViews;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** 四个固定尺寸 provider 共用的尺寸与主题；常规桌面保持比例，vivo 原生桌面填满宿主。 */
final class WidgetTheme {

    /** 微件主题：黑（深底浅字）/ 白（浅底深字）。 */
    enum Mode { DARK, LIGHT }

    /** 布局档位。 */
    enum Size { S1, S2, W4x2, W4x4 }

    private WidgetTheme() {
    }

    /** 桥只接受真实四档；不可把任意网页输入变成自定义布局或任意像素画布。 */
    static Size previewSize(String size) {
        if (size == null) return null;
        switch (size) {
            case "1x1": return Size.S1;
            case "2x2": return Size.S2;
            case "4x2": return Size.W4x2;
            case "4x4": return Size.W4x4;
            default: return null;
        }
    }

    /**
     * **设计画布**宽（不是 provider 的 minWidth）。
     *
     * provider 的 minWidth 是"最小占位提示"（2×2 报 125dp，见官方 App 口径），
     * 而排版画布按设计稿走 140dp：两者本来就不是一个东西，
     * 混用会让 2×2 的内容按 125 排版、却被塞进 140 的盒子里（多出 15dp 空白）。
     */
    static int widthDp(Size size) {
        switch (size) {
            case S1: return 68;
            case S2: return 140;
            default: return 280;
        }
    }

    /**
     * 4×2 的**最大宽高比 4 : 2.5**（宽 ÷ 高 = 1.6）。
     *
     * 为什么要有上限（用户 2026-11-03）：`resizeMode="none"` 只代表"我们不提供拖拽改档"，
     * 部分桌面仍会把"2 行"报成很高的宿主；卡片四边贴齐以后就被拉成 4:3 甚至更瘦，
     * 内容只占上面一截、下面一大片空白，看起来像"盘面很空"。所以宽了可以跟着长高，
     * 高到 4:2.5 就封顶，多出来的高度留在透明宿主里（w_root 的 layout_gravity=center 居中）。
     * 4×4 不受此限：它本来就是正方形档位。
     */
    static final float W4X2_MAX_ASPECT = 4f / 2.5f;

    /**
     * 设计画布高（不是 provider 的 minHeight）。
     *
     * 4×2 = **175dp**（= 280 × 2.5/4）：按"最大宽高比 4:2.5"定的画布，和 {@link #W4X2_MAX_ASPECT} 同源。
     * 历史：140dp 时内容挤在上半截；220dp（官方 2 格换算值）时贴合 4:3 的宿主、被拉得又高又空。
     * 现在改 175dp —— 宽 280dp 的卡片最多这么高，内容正好铺满，多出来的行高由宿主透明承担。
     * 2×2 用 118×2−16 = 220 太矮（它要方），仍按 140dp：这一档的特殊之处在 cardDp 里保持正方的处理。
     */
    static int heightDp(Size size) {
        switch (size) {
            case S1: return 68;
            case S2: return 140;
            case W4x4: return 280;
            default: return 175;
        }
    }

    /** 布局固定为 provider 档位；宽高只用于卡片比例，不能拿来猜格子数。 */
    static Size sizeOf(Context c, AppWidgetManager m, int id, Size fallback) {
        return fallback;
    }

    static int[] cardDp(Size size, float width, float height) {
        return fitDp(size, width, height, false);
    }

    /**
     * 卡片实际占用的 dp。
     *
     * `fillHost=true`（API 31+ 的常规路径）时：
     *  · 1×1 / 4×4 → **直接等于宿主矩形**：官方 WL-1.1（Tier 1）要求矩形组件四边都贴齐格子，
     *    设计指南更是明写 "Add custom padding" 是 Don't、"container stretches edge-to-edge at all sizes" 是 Do。
     *  · 4×2 → 宽度贴齐，高度**封顶在 4:2.5**（见 {@link #W4X2_MAX_ASPECT}）：部分桌面把两行报得很高，
     *    贴齐会被拉成 4:3 那样又高又空。超过上限的部分留在透明宿主里，卡片垂直居中。
     *  · 2×2 → **取正方形的内接框**并居中（用户要求：2×2 尽量保持正方形）。理由见下方注释。
     *
     * `fillHost=false`（API 30 及以下，拿不到成对尺寸）时仍按比例内接，行为和以前一致。
     */
    static int[] fitDp(Size size, float width, float height, boolean fillHost) {
        // 方形档位（1×1 / 2×2）：桌面给的一格常常不是正方（K90 竖屏 2×2 实测 140×158，
        // 1×1 也常见 68×82 这种）。直接铺满会变成竖长条，圆角胶囊和大号百分比在竖长条里
        // 上下空旷、横向又贴边。取短边做方并居中，四周余量由透明宿主承担。
        // **这是刻意不"四边贴齐"的两个档位**：方形是它们的设计前提（用户 2026-10-29 明确要求）。
        if (isSquare(size)) {
            int side = Math.max(1, (int) Math.floor(Math.min(width, height)));
            return new int[]{side, side};
        }
        if (fillHost) {
            // 矩形档位：官方 WL-1.1 "所有矩形组件必须四边贴齐格子"。
            float w = Math.max(1, (float) Math.floor(width));
            float h = Math.max(1, (float) Math.floor(height));
            if (size == Size.W4x2) {
                // 4×2 高度上限（用户 2026-11-03）：宽:高 不得超过 4:2.5，超出的高度留给透明宿主。
                // 只封顶、不垫高：宿主本来就比 w/1.6 矮时 min() 自然保留宿主高度。
                h = Math.min(h, (float) Math.floor(w / W4X2_MAX_ASPECT));
            }
            return new int[]{(int) w, (int) h};
        }
        // 设计画布是"按官方格子公式算出来的真实比例"（4×2 已从 280×140 改成 280×220），
        // 所以这里不该再按 2:1 硬内接——那会把 220 高的画布压回 140，等于白改。
        // 内接只用来保证卡片不超出宿主：等比缩放画布本身。
        // **用 floor 而不是 round**：round 可能比宿主多出 1dp 被裁掉（曾把右/下边缘切掉）。
        float cw = widthDp(size), ch = heightDp(size);
        float k = Math.min(width / cw, height / ch);
        return new int[]{Math.max(1, (int) Math.floor(cw * k)), Math.max(1, (int) Math.floor(ch * k))};
    }

    /** 正方形档位：1×1 与 2×2。它们的卡片边长取宿主短边，居中摆放。 */
    static boolean isSquare(Size size) {
        return size == Size.S1 || size == Size.S2;
    }

    /**
     * 是否让卡片填满宿主。
     *
     * **API 31+ 一律填满**（2026-10-29 按官方 App 口径改）：官方小组件的根布局宽度就是
     * match_parent，桌面给多大就长多大，所以它在哪个 ROM 上都是同一个大小。
     *
     * 我们原来只在 vivo 原生桌面填满，其余桌面把固定比例的卡片**等比内接**进宿主矩形——
     * 而各桌面报的格子尺寸本来就不一样（格子间距、是否含留白、是否报成对尺寸都不同），
     * 内接后要么左右留透明边、要么上下留，于是同一款小组件在不同 ROM 上忽大忽小。
     * 用户实测只有澎湃 OS 与橘子 OS 正常，正是因为它们给出的矩形刚好贴合 2:1 / 1:1。
     *
     * API 30 及以下没有成对尺寸（{@code OPTION_APPWIDGET_SIZES}），只能拿到范围端点，
     * 填满会拿到不可信的边长，所以仍保留等比内接。
     */
    static boolean fillsHost(Context c) {
        return Build.VERSION.SDK_INT >= 31;
    }

    static void fitCard(RemoteViews rv, Size size, float width, float height) {
        fitCard(rv, size, width, height, 1f);
    }

    /** padding 的 API 接收 px；密度由调用者捕获，比例计算与绘制仍不读系统或设置。 */
    static void fitCard(RemoteViews rv, Size size, float width, float height, float density) {
        fitCard(rv, size, width, height, density, false);
    }

    static void fitCard(RemoteViews rv, Size size, float width, float height, float density, boolean fillHost) {
        // setViewLayoutWidth/Height 是 API 31 才有的 RemoteViews 方法，低版本调用等于空操作
        // 甚至抛错；API 30 及以下没有成对尺寸可选，卡片就按 XML 的 minWidth/minHeight 画
        // （系统会用它们决定所占格子，视觉上仍是"填满"），行为与升级前一致。
        if (Build.VERSION.SDK_INT < 31) return;
        int[] bounds = fitDp(size, width, height, fillHost);
        // 方形档位（1×1 / 2×2）在 fillHost 下也写死方边长：w_root 的 layout_gravity=center
        // 负责把它摆在透明宿主中间。矩形档位才用 MATCH_PARENT 真正铺满。
        boolean square = isSquare(size);
        // 4×2 有高度上限（4:2.5）：宿主比上限高时不能再 MATCH_PARENT —— 那等于放弃封顶。
        // 这时按 fitDp 算出的上限写死宽高，居中由 w_root 的 layout_gravity=center 承担。
        boolean capped = size == Size.W4x2
            && height > 0 && Math.floor(height) > bounds[1];
        if (fillHost && !square && !capped) {
            // MATCH_PARENT 是布局常量，必须按 PX 原样传入；按 dp 换算会变成 -3 等无效负数。
            rv.setViewLayoutWidth(R.id.w_root, -1, TypedValue.COMPLEX_UNIT_PX);
            rv.setViewLayoutHeight(R.id.w_root, -1, TypedValue.COMPLEX_UNIT_PX);
        } else {
            rv.setViewLayoutWidth(R.id.w_root, bounds[0], TypedValue.COMPLEX_UNIT_DIP);
            rv.setViewLayoutHeight(R.id.w_root, bounds[1], TypedValue.COMPLEX_UNIT_DIP);
        }
        applyContentSizing(rv, size, contentScale(size, bounds[0], bounds[1]), density);
        // 紧凑版必须在 applyContentSizing **之后**设：那里对完整版写的是 wrap_content，
        // 顺序反过来会被它覆盖（BaseWidget.draw 里那份同理）。
        //
        // 紧凑版同样用 wrap_content：第二行已经被隐藏，只剩一行的自然高
        // （Roboto 约 33dp、中文字体约 37dp）由内容自己决定，
        // 写死 36dp 会让中文字体再裁一次（正是 2026-11-15 那个 bug 的同型问题）。
        if (size == Size.W4x4 && height > 0 && height < W4X4_MIN_HEIGHT) {
            rv.setViewLayoutHeight(R.id.w_stats, -2, TypedValue.COMPLEX_UNIT_PX);  // -2 = WRAP_CONTENT
        }
    }

    /**
     * 内容缩放（**只影响间距与固定行高，不再线性缩放字号**）。
     *
     * 官方 WL-4 明写："Don't scale text and icons linearly." 我们以前对所有字号乘 scale，
     * 结果是同一个小部件在不同 ROM 上字号跳变（34sp 掉到 30sp），既不可读也不一致。
     * 现在字号由 {@link BaseWidget#textSp} 按档位固定给出（断点式），这里只按"卡片比设计画布
     * 大/小多少"微调内边距与固定行高，让留白跟着卡片走，而不去动字。
     *
     * 上限收到 1.25：卡片再大也只是多留白 + hero 长大，不把整块内容撑成巨型。
     */
    static float contentScale(Size size, float cardWidth, float cardHeight) {
        float byWidth = cardWidth / (float) widthDp(size);
        float byHeight = cardHeight / (float) heightDp(size);
        // 2×2 是方的、设计画布也是方的：取较小者即可（宽高任一不足都不该让内容溢出）。
        float scale = Math.min(byWidth, byHeight);
        return Math.max(.9f, Math.min(1.25f, scale));
    }

    /**
     * 文字字号**不**随 scale 缩放；固定行高**也不缩放**。
     *
     * 2026-10-29 用户反馈："底部的 4 个按键随着小组件变大，居然逐个变高了"。
     * 根因就是这里原来把行高乘了 scale：卡片变大 → 48dp 的车控行被撑到 60dp，
     * 四个按钮平铺在 `match_parent` 里，于是一起变高，看起来像被拉长。
     * 官方 WL-4 要的是"放大 = 多显示内容"，不是把已有控件等比撑大；行高属于
     * **设计标定值**（48dp 触控、14dp 头部），必须恒定，多余空间留给 hero。
     */
    /**
     * 卡片内边距（四边相同）。
     *
     * 取值依据两条，缺一条都会难看：
     *  ① **要能被 24dp 圆角让开**：圆角在 y=p 处的内边界是 `R - sqrt(R^2 - (R-p)^2)`。
     *     p=6 时边界在 8.13dp，首行文字会被圆角切到；p>=8 才进入安全区。
     *     旧值 1x1=6 / 4x2=8 / 其余 10，就是 1x1 与 4x2 看着"贴着圆角"的原因。
     *  ② **不能把内容挤出去**：1x1 画布只有 68dp，内容（26sp 百分比 + 进度条 + 电压）
     *     约 51dp，所以它的上限就是 8dp；再大就要压字号了。
     *
     * 于是：1x1=8（安全区下限兼上限）、4x2=12、2x2 与 4x4=14。
     * 大档位多给一点，是因为它们的圆角在视觉上占的比例更小，留白可以更从容。
     */
    /**
     * 4×4 内容需要的最小高度（dp）：头部两行 40 + hero 88 + stats 74 + 车控 50 + 边距 6。
     * 低于这个值就必须进**紧凑模式**，否则内部会重叠
     * （实测：vivo 272×272、280×260 这类偏扁宿主会让电压被进度条压住）。
     */
    static final int W4X4_MIN_HEIGHT = 280;

    /**
     * 宿主高度够不够放完整版 4×4。
     *
     * 判据取自 {@code OPTION_APPWIDGET_MIN/MAX_HEIGHT}（真实宿主尺寸），不是名义画布——
     * 各 ROM 给的格子高度本来就不同（K90 竖屏 312、vivo 272、AOSP 常见 260~300）。
     * 官方 WL-4 要的就是"按尺寸换布局"，不是把所有内容等比压小。
     */
    static boolean w4x4Tight(Context c, AppWidgetManager manager, int id) {
        if (manager == null || id <= 0) return false;
        try {
            Bundle o = manager.getAppWidgetOptions(id);
            if (o == null) return false;
            int portrait = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
            int landscape = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
            boolean land = c.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
            int h = land ? landscape : portrait;
            if (h <= 0) {
                // 老桌面只报 min/max 另一侧：取两者较大值当上限，保守按"可能偏扁"处理。
                h = Math.max(o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0),
                    o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0));
            }
            return h > 0 && h < W4X4_MIN_HEIGHT;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static int padFor(Size size) {
        switch (size) {
            case S1: return 8;
            case W4x2: return 12;
            default: return 14;
        }
    }

    private static void applyContentSizing(RemoteViews rv, Size size, float scale, float density) {
        if (Build.VERSION.SDK_INT < 31) return;
        // ⚠️ 这里的 padding 是**卡片内部**留白（w_root 就是那张带圆角背景的卡片），
        // 不是官方 Don't 里说的"把卡片缩进格子留透明边"——那件事由 fitDp 负责（四边贴齐宿主）。
        // 但**不再乘 scale**：以前 padding 随卡片缩放，同一款小部件在不同 ROM 上内边距比例都不一样，
        // 文字贴边/离边的观感随之漂移。现在固定为设计值，只让 hero 与外层矩形承担尺寸变化。
        padding(rv, size, R.id.w_root, padFor(size), 0, 1f, density, true);
        // 头部：4×4 是 18dp（标题独占一行，胶囊另起一行）；其余档位 14/18。
        height(rv, size, R.id.w_header, size == Size.S2 ? 14 : 18, 1f);
        // 车控按钮行：官方 WL-4.2 要求 48×48dp 触控。4×2 原来 32dp 不达标，提到 48。
        // **2×2 的 w_controls 装的是状态胶囊（不可点）**，不是车控按钮，不适用该条；
        // 它按 24dp 保持紧凑——2×2 画布只有 140dp 见方，撑到 44 会把 34sp 的百分比挤没。
        // 4×2 的车控行 38dp：官方 WL-4.2 建议 48dp，但 4×2 画布只有 220dp 高，
        // 48dp 会明显吃掉 hero（用户 2026-10-29 反馈"底部四个按钮太高"）。38dp 仍远高于
        // 旧值 32dp 与 2×2 的 24dp 胶囊，指按得准。
        height(rv, size, R.id.w_controls, size == Size.S2 ? 24 : size == Size.W4x2 ? 38 : 48, 1f);
        height(rv, size, R.id.w_charge_row, size == Size.S2 ? 16 : 0, 1f);
        // 4×4 重做后（2026-10-29 第二次）：头部拆两行（标题 / 胶囊·在线），
        // w_status_row 只存在于 4×4、18dp；hero 弹性、controls 48 定高。
        height(rv, size, R.id.w_status_row, 18, 1f);
        // ⚠️ **w_stats 不再写死高度**（2026-11-15 用户反馈「底部 3×2 下排文字下半截被切掉」）。
        // 单列两行的自然高度取决于字体行高：Roboto(lh≈1.2) 68dp、中文字体(lh≈1.45) 76.5dp。
        // 原来固定 72dp + minHeight 72 → 中文字体下超 4.5dp，纵向 LinearLayout 直接裁掉
        // **第三行所在的最后一条**（左下/下中/右下）的下半截。
        // 这里改成 wrap_content（XML 里 layout_height=wrap_content + minHeight=72dp 保住设计下限），
        // 让内容自己撑开；多出来的几 dp 由上面的 hero 弹性块让出，卡片总高不变。
        // **只对完整版生效**：紧凑版（tight）另行处理，见 fitCard 与 BaseWidget.draw。
        if (size == Size.W4x4) {
            rv.setViewLayoutHeight(R.id.w_stats, -2, TypedValue.COMPLEX_UNIT_PX);  // -2 = WRAP_CONTENT
        }
        for (int label : BaseWidget.statLabelIds()) {
            // 标签单行就够；不给 24dp 假高度，免得把三列两行挤出去。
            // 14dp 是**下限**不是上限：stats 已经是 wrap_content，字体行高更高时容器跟着长。
            if (BaseWidget.has(size, label)) rv.setInt(label, "setMinHeight", pixels(14, density));
        }
        // 电量横条加粗（用户 2026-10-29："要加圆加粗"）：四个档位统一 6dp。
        // 1×1 原来只有 3dp：它 68dp 见方本来就挤，但加粗后视觉上才和另外三档一致，
        // 而且省下的纵向空间来自"电压并入百分比那一行"（见 res/layout/widget_1x1.xml）。
        int progress = size == Size.W4x4 ? 4 : 6;
        height(rv, size, R.id.w_progress, progress, 1f);
        // ProgressBar 由明确的 layoutHeight 测量；不能反射未标注 RemotableViewMethod 的 maxHeight。
        if (BaseWidget.has(size, R.id.w_refresh)) {
            // 刷新按钮同样要够点：4×2 行高提到 18dp 后按钮跟着变宽到 40dp。
            rv.setViewLayoutWidth(R.id.w_refresh, size == Size.W4x2 ? 40 : 38, TypedValue.COMPLEX_UNIT_DIP);
        }
        padding(rv, size, R.id.w_refresh, 2, 0, 1f, density, false);
        for (int button : new int[]{R.id.w_btn_unlock, R.id.w_btn_lock, R.id.w_btn_horn, R.id.w_btn_seat}) {
            padding(rv, size, button, 2, 0, 1f, density, false);
        }
        for (int chip : new int[]{R.id.w_lock, R.id.w_seat}) {
            // 胶囊左右必须留出内边距：写成 0 时文字会贴着圆角画出去，看起来像没包住文字。
            padding(rv, size, chip, 6, 0, 1f, density, false);
        }

        margin(rv, size, R.id.w_updated, RemoteViews.MARGIN_START, 4, 1f);
        margin(rv, size, R.id.w_refresh, RemoteViews.MARGIN_START, 6, 1f);
        margin(rv, size, R.id.w_unit, RemoteViews.MARGIN_START, size == Size.S1 ? 1 : 2, 1f);
        margin(rv, size, R.id.w_unit, RemoteViews.MARGIN_BOTTOM, size == Size.S1 ? 3 : size == Size.W4x4 ? 5 : 4, 1f);
        margin(rv, size, R.id.w_voltage, RemoteViews.MARGIN_TOP, size == Size.S1 ? 3 : 0, 1f);
        margin(rv, size, R.id.w_voltage, RemoteViews.MARGIN_START, size == Size.W4x2 ? 6 : 0, 1f);
        margin(rv, size, R.id.w_progress, RemoteViews.MARGIN_TOP, size == Size.W4x4 ? 4 : size == Size.W4x2 ? 2 : 3, 1f);
        // 4×4 重做后用 2dp；hero 是弹性块，这里只管间距。
        margin(rv, size, R.id.w_hero, RemoteViews.MARGIN_TOP, size == Size.W4x4 ? 2 : 0, 1f);
        margin(rv, size, R.id.w_car_box, RemoteViews.MARGIN_START, size == Size.W4x2 ? 6 : 8, 1f);
        margin(rv, size, R.id.w_charge, RemoteViews.MARGIN_TOP, size == Size.W4x4 ? 2 : 0, 1f);
        margin(rv, size, R.id.w_seat, RemoteViews.MARGIN_START, size == Size.W4x2 ? 4 : 4, 1f);
        margin(rv, size, R.id.w_mid, RemoteViews.MARGIN_START, 4, 1f);
        margin(rv, size, R.id.w_mid_tire_label, RemoteViews.MARGIN_TOP, 4, 1f);
        margin(rv, size, R.id.w_stats, RemoteViews.MARGIN_TOP, size == Size.W4x4 ? 2 : 6, 1f);
        // 4×4 车控行上边距 2dp（2026-11-15 修正）：这里原来是 **6dp**，而布局 XML 的账
        // 按 2dp 算（`280 = 14×2 + (18+2) + (18+2) + (86+2) + (74+2) + 48`），
        // 于是 280dp 宿主上总需求 256dp 而可用只有 252dp —— 整张卡自底向上溢出 4dp，
        // 被裁的正是最底部的统计行。2dp 与 XML 注释、与 stats 的上边距一致。
        margin(rv, size, R.id.w_controls, RemoteViews.MARGIN_TOP, size == Size.W4x4 ? 2 : size == Size.S2 ? 4 : 4, 1f);
        for (int button : new int[]{R.id.w_btn_lock, R.id.w_btn_horn, R.id.w_btn_seat}) {
            margin(rv, size, button, RemoteViews.MARGIN_START, 4, 1f);
        }
        for (int unit : BaseWidget.statUnitIds()) {
            margin(rv, size, unit, RemoteViews.MARGIN_START, 2, 1f);
            margin(rv, size, unit, RemoteViews.MARGIN_BOTTOM, 1, 1f);
        }
        // 4×4 的两行统计现在是两个独立的行容器（w_stats / w_stats_row2），
        // 行间间距由布局里的等权弹性占位负责（2026-12-02：用户要求"两行数据的间隔"
        // 与"数据到按钮的间隔"一样宽，固定 4dp 做不到，改由 weight 摊平）。
        // 这里显式清零，避免旧值叠加在弹性间距之上。
        for (int slot = 3; slot < WidgetStats.SLOTS; slot++) {
            margin(rv, size, BaseWidget.statLabelIds()[slot], RemoteViews.MARGIN_TOP, 0, 1f);
        }
    }

    private static void height(RemoteViews rv, Size size, int id, float dp, float scale) {
        if (Build.VERSION.SDK_INT < 31) return;
        if (BaseWidget.has(size, id)) rv.setViewLayoutHeight(id, dp * scale, TypedValue.COMPLEX_UNIT_DIP);
    }

    private static void margin(RemoteViews rv, Size size, int id, int side, float dp, float scale) {
        if (Build.VERSION.SDK_INT < 31) return;
        if (BaseWidget.has(size, id)) rv.setViewLayoutMargin(id, side, dp * scale, TypedValue.COMPLEX_UNIT_DIP);
    }

    private static int pixels(float dp, float density) {
        return Math.max(0, Math.round(dp * density));
    }

    private static void padding(RemoteViews rv, Size size, int id, float horizontal, float vertical,
                                float scale, float density, boolean allSides) {
        if (!BaseWidget.has(size, id)) return;
        int x = pixels(horizontal * scale, density);
        int y = allSides ? x : pixels(vertical * scale, density);
        rv.setViewPadding(id, x, y, x, y);
    }

    /** 捕获宿主选项，预览失效核验与实际绘制使用同一组有效配对；不持有可变 Bundle。 */
    static final class HostBounds {
        final float width, height, density;
        final int orientation, minWidth, maxWidth, minHeight, maxHeight;
        final ArrayList<SizeF> pairs;
        final boolean fillHost;

        HostBounds(Size size, Bundle options, int orientation, float density) {
            this(size, options, orientation, density, false);
        }

        HostBounds(Size size, Bundle options, int orientation, float density, boolean fillHost) {
            this.orientation = orientation;
            this.density = density;
            minWidth = options == null ? 0 : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
            maxWidth = options == null ? 0 : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0);
            minHeight = options == null ? 0 : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
            maxHeight = options == null ? 0 : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
            pairs = availablePairs(options);
            boolean landscape = orientation == Configuration.ORIENTATION_LANDSCAPE;
            float targetWidth = landscape ? maxWidth : minWidth;
            float targetHeight = landscape ? minHeight : maxHeight;
            boolean hasTarget = validBounds(targetWidth, targetHeight);
            SizeF best = null;
            double bestScore = Double.NEGATIVE_INFINITY;
            for (SizeF pair : pairs) {
                // 宿主配对比范围端点可信；有方向目标就选最近配对，无目标才取最大面积。
                double score = hasTarget
                    ? -Math.pow((pair.getWidth() - targetWidth) / targetWidth, 2)
                        - Math.pow((pair.getHeight() - targetHeight) / targetHeight, 2)
                    : pair.getWidth() * (double) pair.getHeight();
                if (score > bestScore) { best = pair; bestScore = score; }
            }
            width = best != null ? best.getWidth() : hasTarget ? targetWidth : widthDp(size);
            height = best != null ? best.getHeight() : hasTarget ? targetHeight : heightDp(size);
            this.fillHost = fillHost && (best != null || hasTarget);
        }

        boolean same(HostBounds other) {
            return other != null && width == other.width && height == other.height
                && density == other.density && orientation == other.orientation
                && fillHost == other.fillHost
                && minWidth == other.minWidth && maxWidth == other.maxWidth
                && minHeight == other.minHeight && maxHeight == other.maxHeight
                && pairs.equals(other.pairs);
        }
    }

    static HostBounds previewBounds(Context c, int id, Size size) {
        Bundle options = id > 0 ? AppWidgetManager.getInstance(c).getAppWidgetOptions(id) : null;
        return new HostBounds(size, options, c.getResources().getConfiguration().orientation,
            c.getResources().getDisplayMetrics().density, fillsHost(c));
    }

    private static ArrayList<SizeF> availablePairs(Bundle options) {
        ArrayList<SizeF> result = new ArrayList<>();
        if (Build.VERSION.SDK_INT < 31 || options == null) return result;
        ArrayList<SizeF> reported = options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
        if (reported != null) for (SizeF pair : reported) {
            if (pair == null || !validBounds(pair.getWidth(), pair.getHeight()) || result.contains(pair)) continue;
            result.add(pair);
            if (result.size() == 16) break;
        }
        return result;
    }

    /** 现代桌面提供成对的实际宽高；每个方向独立画卡片，避免混用横竖屏范围端点。 */
    static RemoteViews forHost(Context c, AppWidgetManager manager, int id, Size size,
                               BaseWidget.Config config, boolean dark, String vin,
                               NativeStore.Status status, android.graphics.Bitmap car,
                               NativeStore.Session session) {
        Bundle options = manager == null ? null : manager.getAppWidgetOptions(id);
        HostBounds host = new HostBounds(size, options, c.getResources().getConfiguration().orientation,
            c.getResources().getDisplayMetrics().density, fillsHost(c));
        if (Build.VERSION.SDK_INT >= 31 && options != null) {
            Map<SizeF, RemoteViews> variants = new LinkedHashMap<>();
            for (SizeF available : availablePairs(options)) {
                variants.put(available, hostView(c, id, size, config, dark, vin, status, car,
                    session, available.getWidth(), available.getHeight(), host.fillHost));
            }
            // 老桌面在新系统上仍可能只报四个范围端点：竖屏用最小宽/最大高，横屏反过来。
            // 不能把竖屏卡片复用于横屏，否则旋转后仍保留较大的高度，被较矮的宿主裁切。
            if (variants.isEmpty()) {
                int minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
                int maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
                int maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0);
                int minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
                if (validBounds(minWidth, maxHeight) && validBounds(maxWidth, minHeight)) {
                    SizeF portrait = new SizeF(minWidth, maxHeight);
                    SizeF landscape = new SizeF(maxWidth, minHeight);
                    variants.put(portrait, hostView(c, id, size, config, dark, vin, status, car,
                        session, minWidth, maxHeight, host.fillHost));
                    if (!portrait.equals(landscape)) {
                        variants.put(landscape, hostView(c, id, size, config, dark, vin, status, car,
                            session, maxWidth, minHeight, host.fillHost));
                    }
                }
            }
            if (!variants.isEmpty()) return new RemoteViews(variants);
        }
        float width = widthDp(size), height = heightDp(size);
        if (options != null) {
            int w = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
            int h = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
            if (validBounds(w, h)) { width = w; height = h; }
        }
        return hostView(c, id, size, config, dark, vin, status, car, session, width, height, host.fillHost);
    }

    private static boolean validBounds(float width, float height) {
        return Float.isFinite(width) && Float.isFinite(height)
            && width > 0 && height > 0 && width <= 2048 && height <= 2048;
    }

    private static RemoteViews hostView(Context c, int id, Size size, BaseWidget.Config config,
                                         boolean dark, String vin, NativeStore.Status status,
                                         android.graphics.Bitmap car, NativeStore.Session session,
                                         float width, float height, boolean fillHost) {
        // 4×4 扁平宿主（< 258dp）走紧凑版：收起电压行与统计第二行，
        // 否则内部会重叠（官方 WL-4：按尺寸换布局，而不是把内容等比压小）。
        boolean tight = size == Size.W4x4 && height > 0 && height < W4X4_MIN_HEIGHT;
        RemoteViews rv = BaseWidget.draw(c, config, dark, id, vin, status, size, car, tight);
        fitCard(rv, size, width, height, c.getResources().getDisplayMetrics().density, fillHost);
        BaseWidget.bindClicks(c, rv, id, vin, session, size, config);
        return rv;
    }

    /** 档位 → RemoteViews 布局（黑白共用同一份布局文件，颜色在 bind 里按主题涂）。 */
    static int layoutFor(Size s, boolean dark) {
        switch (s) {
            case S1:   return R.layout.widget_1x1;
            case W4x2: return R.layout.widget_4x2;
            case W4x4: return R.layout.widget_4x4;
            default:   return R.layout.widget_2x2;
        }
    }


    /**
     * 半透明卡片只有 25% 不透明（2026-11-16 用户要求 25），卡面颜色基本由壁纸决定，
     * 因此文字不能固定绑在某一种底色上：同一张白卡压在深色壁纸上约合成 #404040（要浅字），
     * 压在浅色壁纸上几乎全白（要深字）。这里按壁纸主色算出合成底色，再取黑/白里对比更高的那个。
     *
     * 彩色语义色不再保留彩度：它们只是"状态提示"，在低透明度底上必须优先可读，
     * 于是统一收敛到近黑/近白，靠字号与位置区分层级；只有实心主题继续用彩色。
     * 读不到壁纸时（API 26、动态壁纸、ROM 拒绝）按用户所选底色同侧兜底。
     */
    static int color(boolean dark, int darkPref, String role, boolean lightText) {
        if (darkPref != 2 && darkPref != 3) return color(dark, role);
        boolean veilWhite = darkPref == 2;
        switch (role) {
            case "bg":      return veilWhite ? 0x40FFFFFF : 0x40000000;
            // 25% 不透明时，卡面亮度横跨 118~255（白卡）或 0~137（黑卡），
            // 临界灰上纯黑/纯白也只有 4.61:1 —— 任何彩色都会掉到 4.5 以下。
            // 所以文字与语义色统一取纯黑/纯白，靠位置、字号和文字本身表达状态。
            case "text":
            case "muted":
            case "accent":
            case "good":
            case "warn":    return lightText ? 0xFFFFFFFF : 0xFF000000;
            // 小控件靠描边区分边界，底色只叠很轻的一层，不挡住壁纸。
            case "chipBg":
            case "line":    return lightText ? 0x2EFFFFFF : 0x2E000000;
            default:        return lightText ? 0xFFFFFFFF : 0xFF000000;
        }
    }

    /** 实心主题固定配色，不引用会跟随系统夜间模式的 values/colors.xml。 */
    static int color(boolean dark, String role) {
        switch (role) {
            case "bg":      return dark ? 0xFF101318 : 0xFFF7F9FD;
            case "text":    return dark ? 0xFFF5F6F8 : 0xFF131720;
            case "muted":   return dark ? 0xFF9AA0A6 : 0xFF5F6B7A;
            case "chipBg":  return dark ? 0xFF1B2028 : 0xFFFFFFFF;
            case "line":    return dark ? 0xFF262C36 : 0xFFE2E8F2;
            case "accent":  return dark ? 0xFF7FB0FF : 0xFF2F6FE0;
            case "good":    return dark ? 0xFF8CE99A : 0xFF0E8A5F;
            case "warn":    return dark ? 0xFFFFB4A2 : 0xFFC2410C;
            default:        return dark ? 0xFFF5F6F8 : 0xFF131720;
        }
    }
}
