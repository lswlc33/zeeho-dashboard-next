package io.github.lswlc33.zeehowebnext;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;

/** 统一刷新四个「车辆状态」微件；数据每次变化（网页同步/后台轮询）都会走这里。 */
final class WidgetProviders {

    // 4 个尺寸各一个 provider，深浅由设置决定，不再拆成不同 provider。
    private static final Class<? extends BaseWidget>[] ALL = new Class[]{
        Widget1x1.class, Widget2x2.class, Widget4x2.class, Widget4x4.class,
    };

    /** 4 个 provider 的类列表（NativeStore 枚举实例时用）。 */
    static Class<? extends BaseWidget>[] allClasses() {
        return ALL;
    }

    /** 只允许当前四种尺寸；未知输入不能退回某个默认 provider。 */
    static Class<? extends BaseWidget> classForSize(String size) {
        if (size == null) return null;
        switch (size) {
            case "1x1": return Widget1x1.class;
            case "2x2": return Widget2x2.class;
            case "4x2": return Widget4x2.class;
            case "4x4": return Widget4x4.class;
            default: return null;
        }
    }

    /** 从系统真实绑定的 provider 取尺寸，不用实例顺序或最小宽高猜。 */
    static String sizeForProvider(Context c, ComponentName provider) {
        if (provider == null) return "";
        for (String size : new String[] { "1x1", "2x2", "4x2", "4x4" }) {
            if (new ComponentName(c, classForSize(size)).equals(provider)) return size;
        }
        return "";
    }

    private WidgetProviders() {
    }

    static void updateAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (Class<? extends BaseWidget> cls : ALL) BaseWidget.updateProvider(c, m, cls);
        // 每个真实实例的 RemoteViews 结果由 bind 记录；不能把批次入口又算一次 HTTP 刷新。
        // 但**顺带看一眼待办**很划算：桌面刷小组件远比 Job 唤醒频繁，是免费的唤醒源。
        // 判定与调度都收在 AlarmReceiver.widgetTick 里（只读一次 SharedPreferences，
        // 当天已完成就直接返回），小组件层不直接依赖调度器实现。
        AlarmReceiver.widgetTick(c);
        // 有没有小组件决定「后台常驻通知」该不该在：挂件时这条通知按原版直接取消。
        // 增删实例后没人通知 MonitorService，原来只能等下一轮 tick（静置最长 5 分钟）才切换，
        // 用户就会看到「已经挂了小组件，常驻通知还赖着」。
        MonitorService.refreshServiceNotificationNow(c);
    }

    /** 桌面上是否还挂着本应用的任意微件。挂件存在时不再推持续性的充电进度通知。 */
    static boolean anyBound(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (Class<? extends BaseWidget> cls : ALL) {
            if (BaseWidget.anyBound(c, m, cls)) return true;
        }
        return false;
    }
}
