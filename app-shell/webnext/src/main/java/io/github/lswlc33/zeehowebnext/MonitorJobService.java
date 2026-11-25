package io.github.lswlc33.zeehowebnext;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Build;
import android.util.Log;

/** 15 分钟周期兜底轮询：不需要前台服务，Android 重启后 JobScheduler 会保留。 */
public final class MonitorJobService extends JobService {

    private static final String TAG = "ZeehoWebNext";
    private static volatile MonitorJobService activeService;

    private static final class Run {
        final JobParameters params;
        final long generation;
        final NativeStore.Session session;
        final long backgroundGeneration;
        final String runId = java.util.UUID.randomUUID().toString();
        final java.util.concurrent.atomic.AtomicBoolean ended = new java.util.concurrent.atomic.AtomicBoolean();
        final AppLog.Scope logScope;
        volatile boolean cancelled;
        volatile boolean stopped;
        volatile Thread worker;

        Run(android.content.Context context, JobParameters params, long generation, NativeStore.Session session, long backgroundGeneration) {
            this.params = params;
            this.generation = generation;
            this.session = session;
            this.backgroundGeneration = backgroundGeneration;
            AppLog.Scope scope = null;
            try { scope = AppLog.account(context, session.accountId, "", "monitor-job").withRun(runId); }
            catch (RuntimeException ignored) { }
            logScope = scope;
        }

        boolean matches(JobParameters other) {
            // Binder 会分别反序列化 start/stop 参数，不能比较 Java 引用。
            return params.getJobId() == other.getJobId() && (Build.VERSION.SDK_INT < 34
                || java.util.Objects.equals(params.getJobNamespace(), other.getJobNamespace()));
        }

        void cancel() {
            cancelled = true;
            Thread thread = worker;
            if (thread != null) thread.interrupt();
        }
    }

    private volatile Run current;
    private volatile long generation;

    private void log(Run run, String phase, String level, String detail) {
        try { AppLog.event(run == null ? AppLog.application(this, "monitor-job") : run.logScope,
            "background", "monitor job", phase, level, detail); } catch (RuntimeException ignored) { }
    }

    private void endLog(Run run, String phase, String detail) {
        if (run.ended.compareAndSet(false, true)) log(run, "end", "failed".equals(phase) ? "err" : "info", "outcome=" + phase + " " + detail);
    }

    private boolean owns(Run run) {
        return current == run && run.generation == generation && !run.stopped;
    }

    private boolean active(Run run) {
        return owns(run) && !run.cancelled && !Thread.currentThread().isInterrupted()
            && NativeStore.backgroundEnabled(this)
            && run.backgroundGeneration == NativeStore.backgroundGeneration()
            && NativeStore.sameVehicle(this, run.session);
    }

    /** 配置变更先中断旧请求；真正收到 system onStop 前，worker 仍须归还 Job 槽。 */
    static void cancelActive() {
        synchronized (NativeStore.LOCK) {
            MonitorJobService service = activeService;
            if (service != null && service.current != null) service.current.cancel();
        }
    }

    static void cancelStale(android.content.Context context) {
        synchronized (NativeStore.LOCK) {
            MonitorJobService service = activeService;
            if (service == null || service.current == null) return;
            Run run = service.current;
            if (!NativeStore.backgroundEnabled(context)
                || run.backgroundGeneration != NativeStore.backgroundGeneration()
                || !NativeStore.sameVehicle(context, run.session)) run.cancel();
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        final Run run;
        synchronized (NativeStore.LOCK) {
            if (current != null) {
                // 系统重复投递同一条 Job 时，旧 worker 的 owns(run) 已为 false，它会自己收尾；
                // 这里只做"停掉旧活"，**不能**替它调 jobFinished——同一个 jobId 会因此被提前
                // 标记完成，新一轮的收尾就变成空操作，周期任务会被系统提前重排。
                endLog(current, "interrupted", "stopped_or_superseded");
                current.stopped = true;
                current.cancel();
                current = null;
            }
            activeService = this;
            if (!NativeStore.backgroundEnabled(this) || !NativeStore.monitorConfigured(this)) {
                // 这里同步返回 false，JobScheduler 即视为这条 Job 已完成，不能再调 jobFinished
                //（那是"异步完成"才需要归还的语义）。
                log(null, "skipped", "info", "disabled_or_unconfigured");
                return false;
            }
            run = new Run(this, params, ++generation, NativeStore.snapshot(this), NativeStore.backgroundGeneration());
            log(run, "start", "info", "job=" + params.getJobId());
            run.worker = new Thread(() -> {
                String phase = "interrupted";
                try {
                    if (active(run)) Poller.poll(this, () -> active(run), "monitor-job");
                    if (active(run)) Alerts.checkTire(this, () -> active(run), "monitor-job-tire");
                    if (active(run)) phase = "end";
                } catch (Exception e) {
                    phase = "failed";
                    if (active(run)) Log.w(TAG, "monitor job poll failed", e);
                } finally {
                    endLog(run, phase, "worker_finished");
                    // 兜底 Job 结束后进程可能立刻回收，不能等第八次采样或其它组件来刷尾块。
                    BatteryHistory.flush(this);
                    synchronized (NativeStore.LOCK) {
                        // VIN/token 变了或业务取消只禁止写入，不能让已退出的 worker 永久占着 Job。
                        if (owns(run)) {
                            current = null;
                            jobFinished(run.params, false);
                        }
                    }
                }
            }, "monitor-job");
            current = run;
        }
        run.worker.start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        synchronized (NativeStore.LOCK) {
            Run run = current;
            if (run == null || !run.matches(params) || !owns(run)) return false;
            boolean retry = !run.cancelled && NativeStore.backgroundEnabled(this) && NativeStore.monitorConfigured(this);
            log(run, "stop", "warn", "system_stop retry=" + retry);
            endLog(run, "interrupted", "system_stop");
            run.stopped = true;
            run.cancel();
            current = null;
            generation++;
            return retry;
        }
    }

    @Override
    public void onDestroy() {
        synchronized (NativeStore.LOCK) {
            if (current != null) {
                endLog(current, "interrupted", "stopped_or_superseded");
                current.stopped = true;
                current.cancel();
                current = null;
            }
            generation++;
            if (activeService == this) activeService = null;
        }
        BatteryHistory.flush(this);
        super.onDestroy();
    }
}
