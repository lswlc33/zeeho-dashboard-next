package io.github.lswlc33.zeehowebnext;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 开机/覆盖安装/时间变更后恢复周期任务与自动任务。
 *
 * 为什么这几条要处理（2026-11-15 扩）：
 *  · **BOOT_COMPLETED**：重启后 JobScheduler 会自己恢复 persisted job，但
 *    **AlarmManager 的闹钟不会跨重启保留**（必须重排）。
 *  · **MY_PACKAGE_REPLACED**：覆盖安装后闹钟同样会被清，必须重排。
 *  · **TIME_SET / TIMEZONE_CHANGED**：用户改时间或换时区后，原来那个"绝对毫秒时刻"
 *    已经对应错误的本地时间，必须按新时区重算。
 *  · **DATE_CHANGED**：跨日时让"今天要不要补跑"立刻被重新裁决一次。
 *
 * 这几条都在系统的隐式广播例外清单里，进程被杀后仍能到达（restricted 状态除外，
 * 那是用户主动限制，任何方案都进不来）。Android 12+ 对 BOOT_COMPLETED /
 * MY_PACKAGE_REPLACED 有"后台启动前台服务"豁免，但只在**广播处理窗口内**有效，
 * 所以前台服务必须在这里同步发起（见 {@link MonitorService#startFromBroadcast}），
 * 不能丢给后台线程。监控服务已改用 specialUse（不再是 dataSync），Android 15 对
 * "开机拉起 dataSync"的限制因此不适用；仍被 OEM 省电策略拒绝时如实记录，不谎报已恢复。
 *
 * **不声明 LOCKED_BOOT_COMPLETED**（2026-11-23）：没有 directBootAware 时系统根本不投递；
 * 而本接收器的全部恢复动作都要读加密存储里的凭据，解锁前也做不了。声明了只会制造
 * "看起来支持直接启动"的假象，所以 manifest 里只保留 BOOT_COMPLETED。
 */
public final class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "ZeehoWebNext";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
            && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
            && !Intent.ACTION_TIME_CHANGED.equals(action)
            && !Intent.ACTION_TIMEZONE_CHANGED.equals(action)
            && !Intent.ACTION_DATE_CHANGED.equals(action)
            && !AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED.equals(action)) {
            return;
        }
        Context app = context.getApplicationContext();
        if (app == null) app = context;

        // 同步阶段只做"必须在广播窗口内完成"的调度动作；都不打网络、不读大文件。
        boolean bootOrReplace = Intent.ACTION_BOOT_COMPLETED.equals(action)
            || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        try {
            MonitorScheduler.ensure(app);
            // 手动改时间或时区后，闹钟和 Job 的延迟都需要重新计算。
            if (Intent.ACTION_TIME_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
                AutoTaskScheduler.schedule(app);
            } else {
                AutoTaskScheduler.ensure(app);
            }
            // 只有 BOOT_COMPLETED / MY_PACKAGE_REPLACED 享有"后台启动前台服务"豁免；
            // 时间/时区/日期广播没有豁免，对它调 startForegroundService 只会被判后台启动拒绝。
            if (bootOrReplace) MonitorService.startFromBroadcast(app, Intent.ACTION_BOOT_COMPLETED.equals(action));
        } catch (Exception e) {
            Log.w(TAG, "boot restore failed action=" + action, e);
        }

        // 微件重绘要逐实例读快照、解码车图并推 RemoteViews，别占着广播主线程（10 秒 ANR 红线）；
        // goAsync 延长接收器生命周期，线程结束必须显式 finish，否则系统会一直等这条广播。
        final Context work = app;
        final PendingResult pending;
        try {
            pending = goAsync();
        } catch (RuntimeException unavailable) {
            // 拿不到异步票据（例如同步广播）时宁可跳过重绘，也不在广播线程里做重活。
            Log.w(TAG, "boot goAsync unavailable", unavailable);
            return;
        }
        new Thread(() -> {
            try {
                // 开机/覆盖安装后先用本地摘要把桌面微件重画一遍，别等下一轮轮询。
                WidgetProviders.updateAll(work);
            } catch (Exception e) {
                Log.w(TAG, "boot widget refresh failed", e);
            } finally {
                try { pending.finish(); } catch (RuntimeException ignored) { }
            }
        }, "boot-widget-refresh").start();
    }
}
