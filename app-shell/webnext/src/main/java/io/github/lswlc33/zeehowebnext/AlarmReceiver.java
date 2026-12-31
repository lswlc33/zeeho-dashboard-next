package io.github.lswlc33.zeehowebnext;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 定时/唤醒广播的统一入口。
 *
 * 这里**只负责"现在该检查一遍待办"，不直接跑签到**——真正的执行一律交给
 * {@link AutoTaskScheduler#ensure}（它会按"当日是否已跑完"裁决要不要补跑，
 * 并把活派给已有的 {@link AutoTaskJobService}）。这样做的好处：
 *  · 唤醒通道可以有很多个（闹钟/开机/网络/充电/小组件/时间变更），
 *    但"要不要跑"的判据只有一份，不会因为加通道而重复执行或重复记账；
 *  · 每个通道进来都是 O(1) 的记账读 + 一次 Job 排程，进程被拉起后很快退出，
 *    不会因为"顺手跑一把网络请求"被系统判成耗电异常。
 *
 * ## 加这条通道的理由（2026-11-15）
 *
 * 用户反馈后台任务"不一定按预期执行"。调查后确认根因是**只有 JobScheduler 一条路**，
 * 而它在 Doze 期间完全不跑。所以补上两条官方保证会投递的通道：
 *  · {@link #ACTION_AUTO_ALARM}：来自 {@link AlarmScheduler} 的 setAlarmClock（穿 Doze）；
 *  · {@link #ACTION_WIDGET_TICK}：来自桌面小组件（用户桌面本身就是最活跃的唤醒源）。
 *
 * 另外顺带处理几条**进程被杀也能到达**的白名单广播（时间跳变、时区变化、开机、
 * 覆盖安装），全部只做"重排/补跑判定"，幂等。
 */
public final class AlarmReceiver extends BroadcastReceiver {

    private static final String TAG = "ZeehoWebNext";

    /** 每日自动任务的闹钟（来自 AlarmScheduler）。 */
    static final String ACTION_AUTO_ALARM = "io.github.lswlc33.zeehowebnext.AUTO_ALARM";

    /**
     * 桌面小组件顺带唤醒。
     *
     * 注意：**不加到任何导出的 intent-filter 里**，只由我们自己的 PendingIntent /
     * WidgetProviders 内部发出。小组件的 APPWIDGET_UPDATE 是系统投递的，但那个
     * receiver 必须 exported，不适合承载"拉起重任务"的副作用（第三方可伪造）。
     */
    static final String ACTION_WIDGET_TICK = "io.github.lswlc33.zeehowebnext.WIDGET_TICK";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if (action == null || action.isEmpty()) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;

        try {
            switch (action) {
                case ACTION_AUTO_ALARM:
                    onAutoAlarm(app);
                    break;
                case ACTION_WIDGET_TICK:
                    onWidgetTick(app);
                    break;
                // 采样补采唤醒（来自 MonitorAlarm 的 setExactAndAllowWhileIdle），
                // 到点只踢一轮轮询，不在广播里直接打网络。
                case MonitorAlarm.ACTION_MONITOR_TICK:
                    onMonitorTick(app);
                    break;
                case Intent.ACTION_BOOT_COMPLETED:
                case Intent.ACTION_LOCKED_BOOT_COMPLETED:
                case Intent.ACTION_MY_PACKAGE_REPLACED:
                    onWake(app, "system_" + action.substring(action.lastIndexOf('.') + 1));
                    break;
                case Intent.ACTION_TIME_CHANGED:
                case Intent.ACTION_TIMEZONE_CHANGED:
                    // 用户手动改时间/换时区：原来的绝对时刻已经无意义，按新时区重排。
                    onWake(app, "time_changed");
                    break;
                case Intent.ACTION_DATE_CHANGED:
                    // 跨日：让"今天该不该补跑"在新的一天立刻被重新裁决一次。
                    onWake(app, "date_changed");
                    break;
                case Intent.ACTION_MY_PACKAGE_SUSPENDED:
                    // 进入 suspended 状态时所有闹钟会被系统清掉；恢复时（下一条）重排。
                    break;
                case Intent.ACTION_MY_PACKAGE_UNSUSPENDED:
                    onWake(app, "unsuspended");
                    break;
                default:
                    break;
            }
        } catch (Exception e) {
            // 广播里绝不能抛：系统会计一次 crash 并可能冷冻应用。
            Log.w(TAG, "alarm receiver failed action=" + action, e);
        }
    }

    /** 闹钟到点：按统一计划续排闹钟并检查 Job。 */
    private static void onAutoAlarm(Context c) {
        journal(c, "闹钟触发", "fired", "info", "channel=alarmClock");
        onWake(c, "alarm");
    }

    /**
     * 小组件刷新顺带唤醒：只在"确实有后台任务要跑"时排程，不做无谓的网络。
     *
     * **包内静态**，因为 {@link WidgetProviders#updateAll} 会直接调它：把判定放在这里而不是
     * 让小组件层依赖 AutoTaskScheduler/NativeStore 的细节，好处是离线回归里那些类被替换成桩时
     * 小组件绘制链仍然干净（历史上有两次构建就是因为这类跨类引用被测试桩带崩的）。
     */
    static void widgetTick(Context c) {
        if (c == null) return;
        Context app = c.getApplicationContext();
        if (app == null) app = c;
        try {
            if (!NativeStore.autoEnabled(app) || !NativeStore.autoTaskRunnable(app)) return;
            // 当天已跑完就直接返回：绝大多数调用只读一次 SharedPreferences，代价可忽略。
            if (NativeStore.autoRanOn(app, AutoTaskScheduler.localDay(System.currentTimeMillis()))) return;
            AutoTaskScheduler.ensure(app);
        } catch (RuntimeException ignored) {
            // 小组件绘制绝不能因为调度问题失败。
        }
    }

    /** 小组件刷新顺带唤醒：只在"确实有后台任务要跑"时排程，不做无谓的网络。 */
    private static void onWidgetTick(Context c) {
        if (!NativeStore.autoEnabled(c) || !NativeStore.autoTaskRunnable(c)) return;
        // 手机一天会刷很多次小组件，这里必须廉价：只判记账，命中才排程。
        // schedule() 内部还有一次 deferSchedule 与 missedToday 判定，重复调用安全。
        AutoTaskScheduler.ensure(c);
        journal(c, "小组件唤醒", "checked", "info", "channel=widget");
    }

    /**
     * 采样唤醒：只踢一轮监控轮询（服务没在跑就把它拉起来）。
     *
     * 不在这里顺手做 {@link AutoTaskScheduler#ensure} 或刷小组件：这条通道一天会被叫醒
     * 几百次（充电 150 秒 / 开机 60 秒），任何额外副作用都会把"补一条采样"变成一次
     * 任务裁决 + 一次列表重绘，得不偿失。
     */
    private static void onMonitorTick(Context c) {
        journalMonitor(c, "采样唤醒", "fired", "info", "channel=exactAlarm");
        try {
            MonitorService.tickNow(c);
        } catch (RuntimeException e) {
            // 广播里不能抛：抛出去系统记一次 crash，还可能把应用冷冻。
            Log.w(TAG, "monitor tick failed", e);
        }
    }

    /** 唤醒后恢复调度，并刷新监控和小组件。 */
    private static void onWake(Context c, String reason) {
        AutoTaskScheduler.ensure(c);
        try {
            MonitorScheduler.ensure(c);
        } catch (RuntimeException ignored) {
        }
        try {
            WidgetProviders.updateAll(c);
        } catch (RuntimeException ignored) {
        }
        journal(c, "唤醒", "woke", "info", "reason=" + reason);
    }

    /** 采样链的账本用 monitor 类：它的保留优先级高于网络行，见 AppLog.Row.rank。 */
    private static void journalMonitor(Context c, String title, String phase, String level, String detail) {
        try {
            AppLog.event(AppLog.application(c, "alarm-receiver"), "monitor", title, phase, level, detail);
        } catch (RuntimeException ignored) {
        }
    }

    private static void journal(Context c, String title, String phase, String level, String detail) {
        try {
            AppLog.event(AppLog.application(c, "alarm-receiver"), "task", title, phase, level, detail);
        } catch (RuntimeException ignored) {
        }
    }
}
