package io.github.lswlc33.zeehowebnext;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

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
 * 两条通道**同时排、互不依赖**：闹钟先到就先跑，Job 兜"闹钟被清掉/权限被撤"。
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
    /** 补跑 Job 的延迟：走正常调度入口即可，不留 0 延迟的特殊路径。 */
    private static final long CATCH_UP_DELAY_MS = 1000L;

    private AutoTaskScheduler() {
    }

    private static void event(Context c, String phase, String level, String detail) {
        try { AppLog.event(AppLog.application(c, "auto-task-scheduler"), "task", "task schedule", phase, level, detail); }
        catch (RuntimeException ignored) { }
    }

    static void ensure(Context c) {
        synchronized (NativeStore.LOCK) {
            if (!NativeStore.autoEnabled(c) || !NativeStore.autoTaskRunnable(c)) {
                cancel(c);
                return;
            }
            if (AutoTaskJobService.deferSchedule(c, -1L)) { event(c, "deferred", "info", "active_run"); return; }
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            boolean pending = js.getPendingJob(JOB) != null;
            Log.d(TAG, "auto ensure enabled pending=" + pending);
            if (!pending) scheduleInternal(c, true);
            else {
                // Job 已在队列里：**不动 Job**，但闹钟仍要重排一次。
                // 理由：闹钟被 force-stop / 精确闹钟权限撤销 / 时区变更清掉时，Job 的
                // pending 判据完全看不出来（它是另一套调度器）。重排只读一次 SharedPreferences
                // 加一次 setAlarmClock，成本极低，却能把最可靠的那条链修回来。
                AlarmScheduler.scheduleAuto(c, AlarmScheduler.nextAt(NativeStore.autoTime(c)));
            }
        }
    }

    static void schedule(Context c) {
        scheduleInternal(c, true);
    }

    /**
     * 收尾发现本轮没有任何有效结果（账号全被跳过/取消）时用：永远排下一次常规任务，
     * 不参与补跑判定。零结果往往伴随异常状态，若也判漏补跑，「零结果 → 1 秒补跑 →
     * 又零结果」会在当天空转；旧的「排明天」语义在这里更稳。
     */
    static void scheduleTomorrow(Context c) {
        scheduleInternal(c, false);
    }

    private static void scheduleInternal(Context c, boolean catchUpAllowed) {
        synchronized (NativeStore.LOCK) {
            if (!NativeStore.autoEnabled(c) || !NativeStore.autoTaskRunnable(c)) {
                cancel(c);
                return;
            }
            // 修改时间/参数不是停止工作；同 ID schedule 也会停止正在运行的 Job。
            if (AutoTaskJobService.deferSchedule(c, -1L)) { event(c, "deferred", "info", "active_run"); return; }
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            long delay = nextDelay(NativeStore.autoTime(c));
            boolean catchUp = catchUpAllowed && missedToday(c, System.currentTimeMillis());
            if (catchUp) {
                delay = CATCH_UP_DELAY_MS;
                event(c, "catch_up", "info", "missed_today");
                Log.i(TAG, "auto catch-up for missed run today");
            }
            // 闹钟通道与 Job 通道在**同一个判据**下排：补跑时闹钟也立刻响，常规时排到下一个 HH:mm。
            // 补跑场景下 Job 的 1 秒延迟会先到，闹钟随后是"再来一次"的保险；
            // 两者都由 autoRanOn 记账裁决，先到的跑完后者自动退出。
            AlarmScheduler.scheduleAuto(c, catchUp
                ? System.currentTimeMillis() + CATCH_UP_DELAY_MS + 30_000L
                : AlarmScheduler.nextAt(NativeStore.autoTime(c)));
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
     * 今天设定时刻已过、而当天没有任何一轮跑到收尾记账：需要一次立刻的补跑。
     * 调用方（schedule）已保证开关与可跑对象检查通过；「跑到收尾」见
     * {@code AutoTaskJobService.finish}——中途被杀留不下记账，正是要补的情形。
     */
    static boolean missedToday(Context c, long now) {
        return !NativeStore.autoRanOn(c, localDay(now)) && timePassedToday(NativeStore.autoTime(c), now);
    }

    /** 设备本地 yyyy-MM-dd：autoTime 按设备本地时刻排程，补跑记账必须同一面钟。 */
    static String localDay(long at) {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(at));
    }

    /** 今天的 hh:mm 是否已到点（整点整分即算过）；解析失败按 09:00，与 {@link #nextDelay} 一致。 */
    static boolean timePassedToday(String hhmm, long now) {
        int[] hm = parseHm(hhmm);
        Calendar at = Calendar.getInstance();
        at.setTimeInMillis(now);
        at.set(Calendar.HOUR_OF_DAY, hm[0]);
        at.set(Calendar.MINUTE, hm[1]);
        at.set(Calendar.SECOND, 0);
        at.set(Calendar.MILLISECOND, 0);
        return at.getTimeInMillis() <= now;
    }

    /** "HH:mm" → {h, m}；解析失败按 09:00。包内可见：{@link AlarmScheduler#nextAt} 复用同一口径。 */
    static int[] parseHm(String hhmm) {
        int h = 9, m = 0;
        try {
            String[] a = hhmm.split(":");
            h = Integer.parseInt(a[0]);
            m = Integer.parseInt(a[1]);
        } catch (Exception ignored) {
        }
        return new int[] {Math.max(0, Math.min(23, h)), Math.max(0, Math.min(59, m))};
    }

    /** 下一次 HH:mm 的毫秒延迟；今天已过就排到明天。 */
    static long nextDelay(String hhmm) {
        int[] hm = parseHm(hhmm);
        Calendar now = Calendar.getInstance();
        Calendar at = (Calendar) now.clone();
        at.set(Calendar.HOUR_OF_DAY, hm[0]);
        at.set(Calendar.MINUTE, hm[1]);
        at.set(Calendar.SECOND, 0);
        at.set(Calendar.MILLISECOND, 0);
        if (!at.after(now)) at.add(Calendar.DAY_OF_YEAR, 1);
        return Math.max(1000L, at.getTimeInMillis() - now.getTimeInMillis());
    }
}
