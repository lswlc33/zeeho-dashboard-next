package io.github.lswlc33.zeehowebnext;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/**
 * 采样唤醒闹钟：按**采样档位**给下一轮轮询定一个系统保证会到的时刻。
 *
 * ## 为什么需要它（2026-12-05 用户报"骑行窗口没有采样"）
 *
 * 轮询原来只有 main.postDelayed 一条链：进程一旦被冻结/回收，那条链就断了，
 * 15 分钟的 JobScheduler 兜底在 Doze 下根本不跑（官方语义，不是配置问题）。
 * 于是"车在骑、电量在掉、就是没有采样点"——12-04 的四个大洞全是这个形状。
 *
 * 这里用 {@link AlarmManager#setExactAndAllowWhileIdle}（未授予精确闹钟权限时
 * 退到 setAndAllowWhileIdle）在**采样间隔**上排一次唤醒：系统进 Doze 也会为它
 * 短暂退出休眠，广播（{@link AlarmReceiver}）只负责把轮询踢一轮，不直接打网络。
 *
 * ## 为什么不用 setAlarmClock
 *
 * setAlarmClock 会常驻状态栏闹钟图标，只适合"用户可见的每日任务"；
 * 采样的间隔是分钟级，一直挂着图标既不礼貌也没必要——Doze 每 App 至少 9 分钟
 * 一次的限流对 150~300 秒的档位是可接受的降级（真静置时我们本来也只要 5 分钟一条）。
 */
final class MonitorAlarm {

    private static final String TAG = "ZeehoWebNext";

    /**
     * 采样唤醒广播的 action。定义在排程侧：{@link AlarmReceiver} 的 switch 直接引这个常量，
     * 两边不会写歪。
     *
     * 为什么需要它：采样靠 {@link MonitorService} 里的 `postDelayed` 链，一旦进程被
     * 冻结/回收，这条链就断了，而 15 分钟的兜底 Job 在 Doze 下不跑——12-04 骑行窗口
     * 出现 28/36/68/83 分钟零样本、12-05 夜间连续 239 分钟零样本都是这个形状。
     */
    static final String ACTION_MONITOR_TICK = "io.github.lswlc33.zeehowebnext.MONITOR_TICK";

    /**
     * 接收器用类名指定，不用 `AlarmReceiver.class`：离线回归只编译
     * MonitorService / MonitorAlarm / MonitorWake 与应用内桩，类字面量会把整个接收器
     * （连带 AutoTaskScheduler、WidgetProviders）拖进编译集。显式组件广播两种写法等价。
     */
    private static final String RECEIVER = "io.github.lswlc33.zeehowebnext.AlarmReceiver";

    /** 采样唤醒的请求码，与 2101（Job）/2102（每日任务闹钟）分开编号。 */
    private static final int REQ_MONITOR = 2103;
    /** 再密的档位也不超过 10 分钟一次唤醒；静置档本身就是 5 分钟。 */
    private static final long MAX_DELAY_MS = 10 * 60_000L;

    private MonitorAlarm() {
    }

    private static void event(Context c, String phase, String level, String detail) {
        try {
            AppLog.event(AppLog.application(c, "monitor-alarm"), "background", "monitor alarm",
                phase, level, detail);
        } catch (RuntimeException ignored) {
        }
    }

    private static PendingIntent intent(Context c) {
        Intent intent = new Intent(ACTION_MONITOR_TICK).setClassName(c, RECEIVER);
        return PendingIntent.getBroadcast(c, REQ_MONITOR, intent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * 排下一次采样唤醒。
     *
     * @param delayMs 距现在的毫秒数（调用方给采样档位：充电 150s / 开机 60s / 静置 5min）
     */
    static void scheduleNext(Context c, long delayMs) {
        if (c == null) return;
        long delay = Math.max(30_000L, Math.min(delayMs, MAX_DELAY_MS));
        long at = System.currentTimeMillis() + delay;
        try {
            AlarmManager manager = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (manager == null) { event(c, "failed", "err", "no_alarm_service"); return; }
            PendingIntent pending = intent(c);
            // 重排前先撤旧的：同 requestCode 会覆盖，但显式 cancel 能兜住改过 action 的升级场景。
            try { manager.cancel(pending); } catch (RuntimeException ignored) { }
            String channel;
            if (canScheduleExact(manager)) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
                channel = "exactIdle";
            } else {
                // 没有精确闹钟权限时不抛异常：Doze 里每 App 至少 9 分钟一次，静置档恰好够用。
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending);
                channel = "idle";
            }
            event(c, "scheduled", "info", "channel=" + channel + " at=" + at + " delayMs=" + delay);
        } catch (SecurityException denied) {
            event(c, "denied", "warn", "security");
            Log.w(TAG, "schedule monitor alarm denied", denied);
        } catch (RuntimeException broken) {
            event(c, "failed", "err", broken.getClass().getSimpleName());
            Log.w(TAG, "schedule monitor alarm failed", broken);
        }
    }

    /** 服务主动停下（用户关开关 / 前台超时）时撤销，避免留下"醒来又起不来"的空闹钟。 */
    static void cancel(Context c) {
        if (c == null) return;
        try {
            AlarmManager manager = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (manager == null) return;
            manager.cancel(intent(c));
        } catch (RuntimeException ignored) {
        }
    }

    private static boolean canScheduleExact(AlarmManager manager) {
        if (Build.VERSION.SDK_INT < 31) return true;
        try {
            return manager.canScheduleExactAlarms();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
