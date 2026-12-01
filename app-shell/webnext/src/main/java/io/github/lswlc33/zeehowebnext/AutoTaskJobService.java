package io.github.lswlc33.zeehowebnext;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 每日自动任务的执行载体。网络不可用时由 JobScheduler 等网络恢复再跑。 */
public final class AutoTaskJobService extends JobService {

    private static final String TAG = "ZeehoWebNext";
    /** 失败重试：20 分钟一次，最多 3 次；都失败才排到明天。 */
    private static final int MAX_TRIES = 3;
    private static final long RETRY_MS = 20 * 60_000L;
    private static volatile AutoTaskJobService activeService;

    private static final class Run {
        final JobParameters params;
        final long generation;
        // 定时时间是设备本地时钟；跨零点的旧轮次只能记开始日，不能认领收尾时的新一天。
        final String day;
        final String runId = java.util.UUID.randomUUID().toString();
        final java.util.concurrent.atomic.AtomicBoolean ended = new java.util.concurrent.atomic.AtomicBoolean();
        final AppLog.Scope logScope;
        /** 本轮要跑的账号（顺序执行，一个账号一条结果通知）。空 = 没有可跑对象。 */
        final java.util.List<AutoTaskRunner.Control> controls;
        volatile boolean stopped;
        boolean scheduleAfterStop;
        long scheduleDelay = -1L;
        volatile Thread worker;

        Run(Context context, JobParameters params, long generation, long startedAt, java.util.List<AutoTaskRunner.Control> controls) {
            this.params = params;
            this.generation = generation;
            this.day = AutoTaskScheduler.localDay(startedAt);
            this.controls = controls;
            AppLog.Scope scope = null;
            try { scope = AppLog.application(context, "auto-task-job").withRun(runId); }
            catch (RuntimeException ignored) { }
            logScope = scope;
        }

        boolean matches(JobParameters other) {
            // 同一 Job 的两次 Binder 回调不是同一个 Java 对象，namespace 也是身份的一部分。
            return params.getJobId() == other.getJobId() && (Build.VERSION.SDK_INT < 34
                || java.util.Objects.equals(params.getJobNamespace(), other.getJobNamespace()));
        }

        /** 还有账号属于当前配置且未被业务取消；决定 onStop 是否交还系统重试。 */
        boolean anyActive(Context c) {
            for (AutoTaskRunner.Control control : controls) if (control.active(c)) return true;
            return false;
        }

        void cancel() {
            for (AutoTaskRunner.Control control : controls) control.cancel();
            Thread thread = worker;
            if (thread != null) thread.interrupt();
        }
    }

    private volatile Run current;
    private volatile long generation;

    private void log(Run run, String phase, String level, String detail) {
        try { AppLog.event(run == null ? AppLog.application(this, "auto-task-job") : run.logScope,
            "task", "task batch", phase, level, detail); } catch (RuntimeException ignored) { }
    }

    private static void accountLog(AutoTaskRunner.Control control, String phase, String level, String detail) {
        try { AppLog.event(control.logScope, "task", "task account", phase, level, detail); }
        catch (RuntimeException ignored) { }
    }

    private void endLog(Run run, String phase, String detail) {
        if (run.ended.compareAndSet(false, true)) log(run, "end", "failed".equals(phase) ? "err" : "info", "outcome=" + phase + " " + detail);
    }

    private boolean owns(Run run) {
        return current == run && run.generation == generation && !run.stopped;
    }

    /** schedule 与 ensure 都不能覆盖正在运行的同 ID Job，时间/发帖参数 patch 留到完成后生效。 */
    static boolean isRunning() {
        AutoTaskJobService service = activeService;
        Run run = service == null ? null : service.current;
        return run != null && service.owns(run);
    }

    static void cancelActive() {
        synchronized (NativeStore.LOCK) {
            AutoTaskJobService service = activeService;
            if (service != null && service.current != null) {
                service.log(service.current, "cancel", "info", "business_cancelled");
                service.current.cancel();
            }
        }
    }

    /** 被业务取消的 run 尚在等 onStop 时，启用/切号后的调度请求不能被保留策略吞掉。 */
    static boolean deferSchedule(android.content.Context context, long delayMs) {
        synchronized (NativeStore.LOCK) {
            AutoTaskJobService service = activeService;
            Run run = service == null ? null : service.current;
            if (run == null || !service.owns(run)) return false;
            run.scheduleAfterStop = true;
            run.scheduleDelay = delayMs;
            if (!run.anyActive(context)) run.cancel();
            return true;
        }
    }

    /** deferSchedule 期间的挂起请求落地：显式带延迟走重试，否则常规排程（含补跑判定）。 */
    private void scheduleNext(long delayMs) {
        if (delayMs >= 0) AutoTaskScheduler.scheduleRetry(this, delayMs);
        else AutoTaskScheduler.schedule(this);
    }

    /**
     * 跑完所有账号后的收尾：结果提交、通知、归还系统槽位、排下一次。
     *
     * @param results 与 run.controls 一一对应的结果；null 元素 = 该账号在中途被取消/跳过
     */
    private void finish(Run run, List<AutoTaskRunner.Result> results) {
        synchronized (NativeStore.LOCK) {
            // 已 system onStop/被新 run 替代，旧线程绝不能 late finished 或重排新任务。
            if (!owns(run)) { endLog(run, "interrupted", "stopped_or_superseded"); return; }
            // 身份变化/业务取消只禁止结果提交，不是系统停止；仍必须归还已退出 worker 的槽。
            current = null;
            jobFinished(run.params, false);
            boolean anyValid = false, allOk = true;
            try {
                for (int i = 0; i < run.controls.size(); i++) {
                    AutoTaskRunner.Control control = run.controls.get(i);
                    AutoTaskRunner.Result result = results == null ? null : results.get(i);
                    // 每个账号独立判断：跑批途中 A 被删/换 token 不该影响 B 的结果。
                    boolean valid = result != null && control.active(this);
                    if (!valid) {
                        accountLog(control, "skipped", "warn", result == null ? "no_result" : "stale_account");
                        continue;
                    }
                    anyValid = true;
                    if (!result.ok) allOk = false;
                    NativeStore.setAutoResult(this, System.currentTimeMillis(), result.message);
                    Notify.autoTask(this, control.logScope, result.ok, result.message,
                        control.accountId(), control.account == null ? "" : control.account.label);
                    accountLog(control, "result", result.ok ? "ok" : "err", "batch_result");
                    Log.i(TAG, "auto task: ok=" + result.ok);
                }
            } catch (Exception e) {
                Log.w(TAG, "auto task result notification failed: " + e.getClass().getSimpleName());
            } finally {
                endLog(run, !anyValid ? "interrupted" : allOk ? "end" : "failed",
                    !anyValid ? "no_valid_results" : allOk ? "all_accounts_ok" : "account_failures");
                // 收尾只记本轮开始的设备本地日期（与 autoTime 同一面钟），不是收尾时新的一天。
                // 补跑判漏（missedToday）只认「今天有没有一轮跑到收尾」，不认成败：
                // 成功记；三次失败放弃记（沿用「放弃后排明天」的既有口径，强杀重开不再
                // 拉起注定失败的链）；零结果轮也记——不记的话，当天此后的显式
                // schedule/ensure（回前台/改设置）会判漏，再拉起一轮注定全跳过的补跑，
                // 空转到零点（2026-10-31 周审第 5 节）。零结果不会自动连环（收尾走
                // scheduleTomorrow 排明天），这里关掉的只是手动触发的空窗；当天后来才
                // 加回的账号与失败放弃同口径，等明天的常规任务。
                // 失败重试链当天还在追不记；进程中途被杀走不到这里，留给下次入口判漏补跑。
                if (anyValid && allOk) {
                    NativeStore.setAutoRunDay(this, run.day);
                }
                if (!anyValid) {
                    // 零结果轮也算「跑到收尾」：记账后当天不再被判漏补跑；排明天且不走
                    // 补跑判定（见 scheduleTomorrow）。
                    NativeStore.setAutoRunDay(this, run.day);
                    AutoTaskScheduler.scheduleTomorrow(this);
                } else if (allOk) {
                    NativeStore.setAutoTry(this, 0);
                    AutoTaskScheduler.schedule(this);
                } else {
                    int n = NativeStore.autoTry(this) + 1;
                    if (n < MAX_TRIES) {
                        NativeStore.setAutoTry(this, n);
                        AutoTaskScheduler.scheduleRetry(this, RETRY_MS);
                        log(run, "retry", "warn", "attempt=" + n + " delayMs=" + RETRY_MS);
                    } else {
                        NativeStore.setAutoTry(this, 0);
                        NativeStore.setAutoRunDay(this, run.day);
                        AutoTaskScheduler.schedule(this);
                        log(run, "exhausted", "err", "attempt=" + n);
                        Log.w(TAG, "auto task gave up for today after " + n + " tries");
                    }
                }
            }
        }
    }

    /**
     * 本轮跑哪些账号。
     *
     * 账号池里有参与账号 → **逐账号各跑一次**（一个账号一条通知）。缺 key/合法空池仍走
     * 老的当前会话回退；读取失败/损坏/未知版本不跑，当前账号明确 noSign 时也不补回。
     *
     * 当前会话若也是池子里的账号，只在池子里跑一次（不重复），并沿用当前会话的老记账槽位
     * ——见 {@link AutoTaskRunner.Control} 与 NativeStore.accountSlot 的说明。
     */
    private List<AutoTaskRunner.Control> controls() {
        List<AutoTaskRunner.Control> list = new ArrayList<>();
        AccountPool.Selection selection = AccountPool.selection(this);
        if (!selection.available) return list;
        List<AccountPool.Entry> pool = selection.participants;
        String currentId = NativeStore.currentAccountId(this);
        boolean allowCurrent = selection.allowsCurrent(currentId);
        Set<String> seen = new HashSet<>();
        for (AccountPool.Entry entry : pool) {
            if (!seen.add(entry.id)) continue;
            // 账号自己的自动范围：只签到 / 只做任务 / 都关。都关的账号本轮不跑，
            // 但也不替它改任何配置，下次用户打开开关照常参与。
            NativeStore.AutoTaskSettings scope = NativeStore.autoTaskSettings(this, entry.id);
            if (scope != null && !scope.active()) continue;
            list.add(new AutoTaskRunner.Control(this, entry));
        }
        if (!list.isEmpty()) {
            // 保留未收录当前会话的补齐；明确 noSign 的当前账号不能借此绕过排除。
            boolean covered = false;
            for (AccountPool.Entry entry : pool) if (entry.id.equals(currentId)) covered = true;
            if (allowCurrent && !covered && NativeStore.snapshot(this).signinReady()) list.add(new AutoTaskRunner.Control(this));
            Notify.cancelTasksExcept(this, seen);
            return list;
        }
        if (allowCurrent && NativeStore.snapshot(this).signinReady()) list.add(new AutoTaskRunner.Control(this));
        return list;
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        final Run run;
        synchronized (NativeStore.LOCK) {
            if (current != null) {
                endLog(current, "interrupted", "stopped_or_superseded");
                current.stopped = true;
                current.cancel();
                current = null;
            }
            activeService = this;
            if (!NativeStore.autoEnabled(this)) { log(null, "skipped", "info", "disabled"); return false; }
            long startedAt = System.currentTimeMillis();
            if (!AutoTaskScheduler.missedToday(this, startedAt)) {
                log(null, "skipped", "info", "no_due_run");
                new Handler(getMainLooper()).post(() -> AutoTaskScheduler.schedule(this));
                return false;
            }
            List<AutoTaskRunner.Control> controls = controls();
            if (controls.isEmpty()) { log(null, "skipped", "info", "no_accounts"); return false; }
            run = new Run(this, params, ++generation, startedAt, controls);
            log(run, "start", "info", "job=" + params.getJobId() + " accounts=" + controls.size());
            run.worker = new Thread(() -> {
                List<AutoTaskRunner.Result> results = new ArrayList<>(
                    java.util.Collections.nCopies(run.controls.size(), null));
                int index = 0;
                try {
                    for (AutoTaskRunner.Control control : run.controls) {
                        int resultIndex = index++;
                        if (run.stopped || Thread.currentThread().isInterrupted()) break;
                        if (!control.active(this)) { accountLog(control, "skipped", "warn", "inactive_account"); continue; }
                        accountLog(control, "start", "info", "batch=" + run.runId);
                        AutoTaskRunner.Result result;
                        String phase = "interrupted";
                        try {
                            result = AutoTaskRunner.run(this, control);
                            phase = result.ok ? "end" : "failed";
                            try { if (!control.active(this)) phase = "interrupted"; }
                            catch (RuntimeException ignored) { phase = "interrupted"; }
                        } catch (Exception e) {
                            phase = "failed";
                            result = new AutoTaskRunner.Result(false, getString(R.string.native_task_exception,
                                e.getClass().getSimpleName()));
                        } finally {
                            accountLog(control, "end", "failed".equals(phase) ? "err" : "info", "outcome=" + phase + " batch=" + run.runId);
                        }
                        results.set(resultIndex, result);
                        // 账号之间隔一下：连续登录多个账号太快容易被风控看在眼里。
                        if (run.controls.size() > 1 && !sleepQuietly(2_000L)) break;
                    }
                } finally {
                    finish(run, results);
                }
            }, "auto-task");
            // onStop 可能紧跟 onStart；runner 还没登记 worker 也要能立即被取消。
            for (AutoTaskRunner.Control control : controls) control.worker = run.worker;
            current = run;
        }
        run.worker.start();
        return true;
    }

    private static boolean sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        synchronized (NativeStore.LOCK) {
            Run run = current;
            if (run == null || !run.matches(params) || !owns(run)) return false;
            boolean retry = run.anyActive(this);
            log(run, "stop", "warn", "system_stop retry=" + retry);
            endLog(run, "interrupted", "system_stop");
            run.stopped = true;
            run.cancel();
            current = null;
            generation++;
            if (!retry && run.scheduleAfterStop && NativeStore.autoEnabled(this)
                && NativeStore.autoTaskRunnable(this)) {
                // 显式停后又启用/切号的请求属于当前配置，不让已停旧 run 的晚 finally 重排。
                scheduleNext(run.scheduleDelay);
            }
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
        super.onDestroy();
    }
}
