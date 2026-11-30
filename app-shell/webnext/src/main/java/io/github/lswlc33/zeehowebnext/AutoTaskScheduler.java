package io.github.lswlc33.zeehowebnext;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.SplittableRandom;

/**
 * 每天指定时间跑一次自动任务。
 *
 * ## 双通道（2026-11-15 起）
 *
 * **主通道 = AlarmManager.setAlarmClock**（{@link AlarmScheduler}），
 * **副通道 = 一次性 persisted Job**（本类原有的逻辑）。
 *
 * 为什么加主通道：JobScheduler 的 `setMinimumLatency` 官方语义是"延迟之后**不确定**
 * 何时执行"，而且 **Doze 期间 JobScheduler 完全不运行**。每日签到的常态场景就是
 * 夜间休眠——那恰好是最容易漏的时刻。`setAlarmClock` 是唯一官方承诺"Doze 内照常
 * 触发、且不会被推迟"的调度（见 {@link AlarmScheduler} 的类注释与出处）。
 *
 * 两条通道共用同一计划时刻：开启随机后，用持久化种子与设备本地日期为当天选一次时间，
 * 在当天可用的范围内取值，确保跨零点附近仍按本地日期记账。
 * 闹钟先到就先跑，Job 兜"闹钟被清掉/权限被撤"。
 * 谁先跑完都会写 {@link NativeStore#K_AUTO_RUN_DAY} 记账，后到的发现当天已完成就
 * 自己退出；执行线本身（签到先查服务端状态、任务按完成标记跳过）也是幂等的，
 * 所以双通道不会重复记账、不会重复签到。
 *
 * 补跑（2026-10-31）：force-stop 会把 persisted Job 与闹钟一起清掉、进程可能在 Job
 * 开跑后被杀（走不到收尾记账）、设备也可能整天没开机——这些都会让当天的定时点白白
 * 过去。所以 schedule/ensure 在排程前先判一次「今天的设定时刻已过、但当天没跑到收尾」
 * （{@link #missedToday}，记账见 {@link NativeStore#K_AUTO_RUN_DAY}），成立就排一个
 * 立刻的补跑 Job 而不是明天的常规任务。执行线本身幂等（签到先查服务端状态、发帖有
 * 当日闸门、任务按服务端完成标记跳过），补跑不会重复记账，只把当天没做的补上。
 */
final class AutoTaskScheduler {

    private static final int JOB = 2102;
    private static final String TAG = "ZeehoWebNext";
    private static final long MINUTE_MS = 60_000L;
    /** 补跑 Job 的延迟：走正常调度入口即可，不留 0 延迟的特殊路径。 */
    private static final long CATCH_UP_DELAY_MS = 1000L;

    private AutoTaskScheduler() {
    }

    private static void event(Context c, String phase, String level, String detail) {
        try { AppLog.event(AppLog.application(c, "auto-task-scheduler"), "task", "task schedule", phase, level, detail); }
        catch (RuntimeException ignored) { }
    }

    static void ensure(Context c) {
        scheduleInternal(c, true, true);
    }

    static void schedule(Context c) {
        scheduleInternal(c, true, false);
    }

    /**
     * 收尾发现本轮没有任何有效结果（账号全被跳过/取消）时用：永远排下一次常规任务，
     * 不参与补跑判定。零结果往往伴随异常状态，若也判漏补跑，「零结果 → 1 秒补跑 →
     * 又零结果」会在当天空转；旧的「排明天」语义在这里更稳。
     */
    static void scheduleTomorrow(Context c) {
        scheduleInternal(c, false, false);
    }

    private static void scheduleInternal(Context c, boolean catchUpAllowed, boolean keepPendingJob) {
        synchronized (NativeStore.LOCK) {
            if (!NativeStore.autoEnabled(c) || !NativeStore.autoTaskRunnable(c)) {
                cancel(c);
                return;
            }
            long now = System.currentTimeMillis();
            ZonedDateTime local = localTimeAt(now);
            LocalDate day = local.toLocalDate();
            long todayAt = dailyAt(c, day, local.getZone());
            boolean ranToday = NativeStore.autoRanOn(c, day.toString());
            long nextAt = !ranToday && todayAt > now ? todayAt : dailyAt(c, day.plusDays(1), local.getZone());

            // 修改设置时顺延到在途 Job 收尾；闹钟仍独立续排，以恢复被系统清掉的闹钟。
            boolean deferred = AutoTaskJobService.deferSchedule(c, -1L);
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            boolean enqueue = !deferred && js != null && (!keepPendingJob || js.getPendingJob(JOB) == null);
            boolean catchUp = enqueue && catchUpAllowed && !ranToday && todayAt <= now;
            // 补跑 Job 先尝试，闹钟稍后再检查一次；常规调度的两条通道共用 nextAt。
            AlarmScheduler.scheduleAuto(c, catchUp ? now + CATCH_UP_DELAY_MS + 30_000L : nextAt);
            if (deferred) event(c, "deferred", "info", "active_run");
            if (!enqueue) return;

            long delay = catchUp ? CATCH_UP_DELAY_MS : Math.max(0L, nextAt - System.currentTimeMillis());
            if (catchUp) {
                event(c, "catch_up", "info", "missed_today");
                Log.i(TAG, "auto catch-up for missed run today");
            }
            JobInfo job = new JobInfo.Builder(JOB, new ComponentName(c, AutoTaskJobService.class))
                .setMinimumLatency(delay)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build();
            try {
                int r = js.schedule(job);
                event(c, "scheduled", r == JobScheduler.RESULT_SUCCESS ? "ok" : "err", "delayMs=" + delay + " result=" + r);
                Log.i(TAG, "auto schedule delay=" + delay + " result=" + r);
            } catch (Exception e) {
                event(c, "failed", "err", e.getClass().getSimpleName());
                Log.w(TAG, "auto schedule failed delay=" + delay, e);
            }
        }
    }

    static void cancel(Context c) {
        AutoTaskRunner.cancelAll();
        AutoTaskJobService.cancelActive();
        AlarmScheduler.cancelAuto(c);
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js != null) js.cancel(JOB);
        event(c, "cancelled", "info", "job=" + JOB);
    }

    /**
     * 失败后的短延迟重试（默认 20 分钟）。不能直接排到明天：断网/服务端抖动一次
     * 就会丢掉当天签到；也不能让系统的 onStopJob 重试和这里的 schedule 互相 cancel。
     * 重试链不需要补跑判定——它本来就在当天追着跑；整条链被杀才靠下次 ensure 判漏。
     */
    static void scheduleRetry(Context c, long delayMs) {
        synchronized (NativeStore.LOCK) {
            if (!NativeStore.autoEnabled(c) || !NativeStore.autoTaskRunnable(c)) {
                cancel(c);
                return;
            }
            if (AutoTaskJobService.deferSchedule(c, delayMs)) { event(c, "deferred", "info", "retry_delayMs=" + delayMs); return; }
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            JobInfo job = new JobInfo.Builder(JOB, new ComponentName(c, AutoTaskJobService.class))
                .setMinimumLatency(Math.max(60_000L, delayMs))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build();
            try {
                int r = js.schedule(job);
                event(c, "retry", r == JobScheduler.RESULT_SUCCESS ? "ok" : "err", "delayMs=" + delayMs + " result=" + r);
                Log.i(TAG, "auto retry in " + (delayMs / 60_000L) + " min, result=" + r);
            } catch (Exception e) {
                event(c, "failed", "err", e.getClass().getSimpleName());
                Log.w(TAG, "auto retry schedule failed", e);
            }
        }
    }

    /**
     * 今天的计划时刻已过、而当天没有任何一轮跑到收尾记账：允许执行。
     * 调用方已检查启用状态；「跑到收尾」见
     * {@code AutoTaskJobService.finish}——中途被杀留不下记账，正是要补的情形。
     */
    static boolean missedToday(Context c, long now) {
        ZonedDateTime local = localTimeAt(now);
        LocalDate day = local.toLocalDate();
        return !NativeStore.autoRanOn(c, day.toString()) && dailyAt(c, day, local.getZone()) <= now;
    }

    /** 设备本地 yyyy-MM-dd：autoTime 按设备本地时刻排程，补跑记账必须同一面钟。 */
    static String localDay(long at) {
        return localTimeAt(at).toLocalDate().toString();
    }

    private static ZonedDateTime localTimeAt(long at) {
        return Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault());
    }

    private static long dailyAt(Context c, LocalDate day, ZoneId zone) {
        int range = NativeStore.autoRandomEnabled(c) ? NativeStore.autoRandomRangeMinutes(c) : 0;
        return dailyAt(NativeStore.autoTime(c), range, range == 0 ? 0L : NativeStore.autoRandomSeed(c), day, zone);
    }

    static long dailyAt(String time, int rangeMinutes, long seed, LocalDate day, ZoneId zone) {
        String[] parts = time.split(":");
        long center = day.atTime(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]))
            .atZone(zone).withLaterOffsetAtOverlap().toInstant().toEpochMilli();
        if (rangeMinutes == 0) return center;

        long start = day.atStartOfDay(zone).toInstant().toEpochMilli();
        long end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        int firstOffset = (int) Math.max(-rangeMinutes, (start - center) / MINUTE_MS);
        int lastOffset = (int) Math.min(rangeMinutes, Math.floorDiv(end - 1 - center, MINUTE_MS));
        if (firstOffset > lastOffset) return center;
        int offset = new SplittableRandom(seed ^ day.toEpochDay()).nextInt(firstOffset, lastOffset + 1);
        return center + offset * MINUTE_MS;
    }
}
