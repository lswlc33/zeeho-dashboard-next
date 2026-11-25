package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

/**
 * 更新来源列表：每行左侧是来源简称，**右侧居右显示测速读数**（2026-11-08）。
 *
 * <p>为什么不用 {@code setSingleChoiceItems}：那是框架单选列表，行内只有一段标题文本，
 * 挂不上"右侧毫秒数"这一列。用户要的是"一眼看出哪条快"，必须能在同一行放第二个字段，
 * 所以改用 {@link #setAdapter} 能接受的自定义行（见 UpdateChecker 的调用处）。
 *
 * <p>为什么自己搭 View：壳里没有 Material 组件库，也没有对应的 XML 布局；
 * 只用 {@code android.widget} 就能跟系统对话框的风格保持一致。**不设文字颜色**——
 * TextView 不指定颜色时跟随当前主题的 textColorPrimary，深浅色自动适配，
 * 不必为夜间模式另写一套资源。
 *
 * <p>读数三态：省略号（还没回来，不能用 0 表示——0 会被读成"极快"）、
 * 毫秒数、短横线（连不上/超时）。**读数只作展示，不参与任何选源判定**：
 * 用户点哪个就下哪个，不自动挑最快的（与既有口径一致）。
 */
final class UpdateSourceList extends BaseAdapter {

    /** 还没测出结果（探针在飞）。 */
    static final long PENDING = 0L;
    /** 连接失败 / 超时 / 没有可用响应。 */
    static final long FAILED = -1L;

    private final Context context;
    private final String[] names;
    private final String[] urls;
    private final boolean cfOnly;
    private final long[] latency;

    UpdateSourceList(Context context, String[] names, String[] urls, boolean cfOnly) {
        this.context = context;
        this.names = names.clone();
        this.urls = urls.clone();
        this.cfOnly = cfOnly;
        this.latency = new long[names.length];
        Arrays.fill(this.latency, PENDING);
    }

    /**
     * 对**所有**候选源同时发起延迟探针，结果逐条回填。
     *
     * <p>为什么并发而不是排队：用户要的是"结果最快出来"。串行最坏要等前一条超时才轮下一条
     * （N×5 秒），并发总耗时≈最慢那条。每条源一个短命 daemon 线程（最多 6 条），
     * 这里不用线程池：池的队列会让后来者排队，等于又变回串行。
     *
     * <p>{@code stillWanted} 由调用方给：窗口关掉、票据易主（用户抢先点了某个源去下载）之后
     * 回来的结果一律丢弃，不能往已 dismiss 的列表里刷。探针本身的连接靠自带超时收尾
     * （{@code latencyOnce} 最多 5 秒），不值得为它维护一条断连通道。
     */
    void start(Handler ui, BooleanSupplier stillWanted) {
        for (int i = 0; i < urls.length; i++) {
            final int index = i;
            final String url = urls[i];
            try {
                Thread thread = new Thread(() -> {
                    long millis;
                    try { millis = RemoteSources.latencyOnce(url, cfOnly); }
                    // 探针线程是 fire-and-forget：任何异常都折成"连不上"，
                    // 不能让某一行的读数永远停在省略号上（用户会以为还在测）。
                    catch (Exception unexpected) { millis = -1L; }
                    final long value = millis > 0 ? millis : FAILED;
                    ui.post(() -> {
                        if (stillWanted.getAsBoolean()) put(index, value);
                    });
                }, "zeeho-source-speed-" + index);
                thread.setDaemon(true);
                thread.start();
            } catch (RuntimeException startFailure) {
                // 线程起不来（极端资源不足）不能让这一行永远停在省略号上。
                put(index, FAILED);
            }
        }
    }

    /**
     * 记录一个测速结果。**只在主线程调用**：{@link #notifyDataSetChanged()}
     * 会直接摸当前挂在窗口上的 View 树。越界索引静默忽略——探针可能比列表活得久。
     */
    void put(int index, long millis) {
        if (index < 0 || index >= latency.length) return;
        if (latency[index] == millis) return;
        latency[index] = millis;
        notifyDataSetChanged();
    }

    @Override public int getCount() { return names.length; }
    @Override public Object getItem(int position) { return names[position]; }
    @Override public long getItemId(int position) { return position; }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        Row row = convertView instanceof Row ? (Row) convertView : new Row(context);
        row.bind(names[position], speedLabel(context, latency[position]));
        return row;
    }

    /** 单行：名称占满剩余宽度（weight=1），读数靠右定宽，长名字不会把数字挤走。 */
    private static final class Row extends LinearLayout {
        private final TextView name;
        private final TextView speed;

        Row(Context context) {
            super(context);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            // 与框架单选列表同一档点击区（48dp 起），左右留白照系统列表。
            int padH = dp(context, 24), padV = dp(context, 14);
            setPadding(padH, padV, padH, padV);
            setMinimumHeight(dp(context, 48));

            name = new TextView(context);
            name.setTextSize(16);          // 单参 setTextSize 按 sp 解释，与系统字体缩放假手
            name.setSingleLine(true);
            addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            speed = new TextView(context);
            speed.setTextSize(14);
            speed.setSingleLine(true);
            speed.setGravity(Gravity.END);
            // 留够"999 ms"的宽度：换值时右边界不左右跳。
            speed.setMinWidth(dp(context, 56));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.setMarginStart(dp(context, 12));
            addView(speed, params);
        }

        void bind(String label, String reading) {
            name.setText(label);
            speed.setText(reading);
        }
    }

    /** 读数文案：待测用省略号、失败用短横线，其余是"NNN ms"。 */
    static String speedLabel(Context context, long millis) {
        if (millis == FAILED) return context.getString(R.string.update_speed_failed);
        if (millis == PENDING) return context.getString(R.string.update_speed_pending);
        return context.getString(R.string.update_speed_value, millis);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
