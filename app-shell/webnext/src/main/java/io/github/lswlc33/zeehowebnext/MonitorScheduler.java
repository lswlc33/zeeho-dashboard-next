package io.github.lswlc33.zeehowebnext;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

/** 后台轮询的周期任务（15 分钟）。前台服务负责实时 60 秒；这里是杀掉/重启后的兜底。 */
final class MonitorScheduler {

    private static final int JOB = 2101;
    private static final String TAG = "ZeehoWebNext";

    private MonitorScheduler() {
    }

    private static void event(Context c, String phase, String level, String detail) {
        try { AppLog.event(AppLog.application(c, "monitor-scheduler"), "background", "monitor schedule", phase, level, detail); }
        catch (RuntimeException ignored) { }
    }

    static void ensure(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        // 2966398 把「无车也监控固定车组件」的新判据只换到了 MonitorService/Poller 侧，
        // 这里漏换会导致 ensure 在「当前账号无车但固定车实例在」时把已排上的兜底 Job 摘掉，
        // 变成「服务活着、兜底没了」，服务被回收后监控彻底停摆——必须用 monitorConfigured 同一口径。
        if (!NativeStore.backgroundEnabled(c) || !NativeStore.monitorConfigured(c)) {
            Log.d(TAG, "monitor ensure disabled bg=" + NativeStore.backgroundEnabled(c)
                + " configured=" + NativeStore.monitorConfigured(c));
            cancel(c);
            return;
        }
        // ensure 保留已有周期 Job，但先中断上一登录态/VIN/后台代次的请求。
        MonitorJobService.cancelStale(c);
        if (js.getPendingJob(JOB) != null) {
            Log.d(TAG, "monitor ensure pending");
            return;
        }
        JobInfo job = new JobInfo.Builder(JOB, new ComponentName(c, MonitorJobService.class))
            .setPeriodic(15 * 60 * 1000L)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build();
        try {
            int r = js.schedule(job);
            event(c, "scheduled", r == JobScheduler.RESULT_SUCCESS ? "ok" : "err", "job=" + JOB + " result=" + r);
            Log.i(TAG, "monitor schedule result=" + r);
        } catch (Exception e) {
            event(c, "failed", "err", e.getClass().getSimpleName());
            Log.w(TAG, "monitor schedule failed", e);
        }
    }

    static void cancel(Context c) {
        MonitorJobService.cancelActive();
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js != null) js.cancel(JOB);
        event(c, "cancelled", "info", "job=" + JOB);
    }

    /** 后台自检用：15 分钟兜底任务是否真的排上了。 */
    static boolean isScheduled(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        try {
            return js != null && js.getPendingJob(JOB) != null;
        } catch (Exception e) {
            return false;
        }
    }
}
