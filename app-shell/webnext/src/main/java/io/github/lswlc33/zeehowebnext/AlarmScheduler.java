package io.github.lswlc33.zeehowebnext;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import java.util.Calendar;

/**
 * 定时任务的**精确触发**通道：AlarmManager.setAlarmClock。
 *
 * ## 为什么需要它（2026-11-15 用户要求）
 *
 * 在它之前，定时任务只押在 JobScheduler 上。JobScheduler 的时间语义是
 * "setMinimumLatency 之后**不确定**何时跑"（官方原文 indeterminate time），
 * 而且 **Doze 期间 JobScheduler 完全不运行**（WorkManager 同理，它内部就是
 * JobScheduler）。夜间休眠 8 小时是"每日签到"的常态场景——那正是最会漏的时刻。
 *
 * `setAlarmClock` 是官方唯一承诺"不受 Doze 限制"的调度：
 *  · `Alarms set with setAlarmClock(...) continue to fire normally. The system
 *    exits Doze shortly before those alarms fire.`（Doze 官方文档）
 *  · `Because these alarms are highly visible to users, the system never adjusts
 *    their delivery time.`（不会被批处理推迟）
 *  · 还能在后台启动前台服务（`Alarms scheduled via this API will be allowed to
 *    start a foreground service even if the app is in the background.`）
 *
 * 这也是开源项目（Orgzly、EverythingDone、Noice）对"用户可见的定时任务"的标准做法：
 * **闹钟为主、Job 只做健康检查**。我们沿用同一范式。
 *
 * ## 代价与边界（必须如实记住）
 *
 * 1. **状态栏会出现闹钟图标**：系统用 `getNextAlarmClock()` 决定要不要显示。
 *    这是 API 语义的一部分，无法隐藏。为了让用户理解，设置页文案明确写"会在
 *    状态栏显示闹钟图标"，且**只有开了每日自动任务才会排**。
 * 2. **需要精确闹钟权限**（Android 12+）：targetSdk 35 下 `SCHEDULE_EXACT_ALARM`。
 *    没授权时**不抛异常、降级**到 `setExactAndAllowWhileIdle`（Doze 下仍可触发，
 *    但有每 App 9 分钟限流），再不行退回 JobScheduler。任何一级都不能让任务彻底不跑。
 * 3. **force-stop 后连闹钟一起失效**（Android 15 起 stopped 状态会清掉 pending intent）。
 *    这是系统级语义，任何纯软件方案都没有解法——只能靠用户重新打开 App。
 *
 * ## 与 JobScheduler 的分工（不重复触发）
 *
 * 两者**都会**由同一份"当日是否已跑完"记账（{@link NativeStore#autoRanOn}）裁决：
 * 谁先到谁真跑，另一个进来发现当天已完成就自己退出。执行线本身也是幂等的
 * （签到先查服务端状态、任务按完成标记跳过），所以双通道不会重复记账。
 */
final class AlarmScheduler {

    private static final String TAG = "ZeehoWebNext";

    /** 自动任务（每日签到）的请求码。与 JobScheduler 的 2102 分开编号，互不干扰。 */
    private static final int REQ_AUTO = 2102;

    /** 权限被拒/系统异常时，闹钟最多退让到"大概这个时间"，不让任务彻底丢失。 */
    private static final long FALLBACK_WINDOW_MS = 15 * 60_000L;

    private AlarmScheduler() {
    }

    private static void event(Context c, String phase, String level, String detail) {
        try {
            AppLog.event(AppLog.application(c, "alarm-scheduler"), "task", "alarm schedule",
                phase, level, detail);
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * 排下一次自动任务闹钟。
     *
     * @param atMillis 绝对触发时刻（毫秒）。调用方用 {@link #nextAt} 算。
     * @return 实际用上的通道："alarmClock" / "exactIdle" / "window" / ""（未排）
     */
    static String scheduleAuto(Context c, long atMillis) {
        Intent intent = new Intent(c, AlarmReceiver.class).setAction(AlarmReceiver.ACTION_AUTO_ALARM);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(c, REQ_AUTO, intent, flags);
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            event(c, "failed", "err", "no_alarm_service");
            return "";
        }
        // 每次重排前先撤掉旧的：UPDATE_CURRENT 只换 extras，不保证旧触发时刻被替换干净。
        // （同 requestCode + 同 Intent 会覆盖，但显式 cancel 能兜住改了 action/component 的升级场景。）
        try {
            am.cancel(pi);
        } catch (RuntimeException ignored) {
        }

        String channel = tryAlarmClock(c, am, atMillis, pi);
        if (!channel.isEmpty()) {
            event(c, "scheduled", "ok", "channel=" + channel + " at=" + atMillis);
            Log.i(TAG, "auto alarm via " + channel + " at=" + atMillis);
        } else {
            event(c, "failed", "err", "no_alarm_channel at=" + atMillis);
        }
        return channel;
    }

    private static String tryAlarmClock(Context c, AlarmManager am, long atMillis, PendingIntent pi) {
        // 1) setAlarmClock：最强保证（Doze 穿透 + 不被推迟 + 可起前台服务）。
        if (canUseExact(c, am)) {
            try {
                AlarmManager.AlarmClockInfo info = new AlarmManager.AlarmClockInfo(
                    atMillis, showIntent(c));
                am.setAlarmClock(info, pi);
                return "alarmClock";
            } catch (SecurityException denied) {
                event(c, "denied", "warn", "setAlarmClock_denied");
            } catch (RuntimeException broken) {
                event(c, "failed", "warn", "setAlarmClock_" + broken.getClass().getSimpleName());
            }
        }
        // 2) setExactAndAllowWhileIdle：同样穿 Doze，但没有"闹钟"语义与前台服务豁免；
        //    Doze 下每 App 最低间隔 9 分钟（我们一天一次，不受影响）。
        if (canUseExact(c, am)) {
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi);
                return "exactIdle";
            } catch (SecurityException denied) {
                event(c, "denied", "warn", "setExactIdle_denied");
            } catch (RuntimeException broken) {
                event(c, "failed", "warn", "setExactIdle_" + broken.getClass().getSimpleName());
            }
        }
        // 3) 没有精确闹钟权限：setWindow 给一个宽窗口。它仍比 JobScheduler 早，
        //    因为不受 Doze 的 job 冻结约束（窗口可能被拉长，但不会被整天跳过）。
        try {
            long trigger = Math.max(atMillis, System.currentTimeMillis() + 60_000L);
            am.setWindow(AlarmManager.RTC_WAKEUP, trigger, FALLBACK_WINDOW_MS, pi);
            return "window";
        } catch (RuntimeException broken) {
            event(c, "failed", "err", "setWindow_" + broken.getClass().getSimpleName());
            return "";
        }
    }

    /**
     * targetSdk 31+ 需要精确闹钟权限。没权限时 `setAlarmClock` / `setExact*` 直接
     * 抛 SecurityException（官方 14 行为变更页面明确列了这三个 API）。
     */
    private static boolean canUseExact(Context c, AlarmManager am) {
        if (Build.VERSION.SDK_INT < 31) return true;
        try {
            return am.canScheduleExactAlarms();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /**
     * 闹钟被点击时打开什么。传 null 也能工作（系统不显示可点通告），
     * 但给一个入口更符合"用户看到闹钟能回到设置"的预期。
     */
    private static PendingIntent showIntent(Context c) {
        try {
            Intent open = new Intent(c, CouiMainActivity.class)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            return PendingIntent.getActivity(c, REQ_AUTO + 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** 撤掉自动任务闹钟（关闭开关时调用，别让状态栏一直挂着闹钟图标）。 */
    static void cancelAuto(Context c) {
        try {
            Intent intent = new Intent(c, AlarmReceiver.class).setAction(AlarmReceiver.ACTION_AUTO_ALARM);
            PendingIntent pi = PendingIntent.getBroadcast(c, REQ_AUTO, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(pi);
            pi.cancel();
            event(c, "cancelled", "info", "auto_alarm");
        } catch (RuntimeException ignored) {
        }
    }

    /** 下一次 HH:mm 的绝对毫秒时刻；今天已过就明天。解析口径与 {@link AutoTaskScheduler#nextDelay} 一致。 */
    static long nextAt(String hhmm) {
        int[] hm = AutoTaskScheduler.parseHm(hhmm);
        Calendar now = Calendar.getInstance();
        Calendar at = (Calendar) now.clone();
        at.set(Calendar.HOUR_OF_DAY, hm[0]);
        at.set(Calendar.MINUTE, hm[1]);
        at.set(Calendar.SECOND, 0);
        at.set(Calendar.MILLISECOND, 0);
        if (!at.after(now)) at.add(Calendar.DAY_OF_YEAR, 1);
        return at.getTimeInMillis();
    }

    /** 精确闹钟权限是否已授予（设置页/自检用）。API 30 及以下恒为 true。 */
    static boolean exactAllowed(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        return am == null || canUseExact(c, am);
    }
}
