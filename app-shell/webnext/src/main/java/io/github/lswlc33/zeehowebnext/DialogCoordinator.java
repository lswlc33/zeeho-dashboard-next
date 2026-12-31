package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;

/** 公告、引导与更新共用一个 UI 槽；待弹内容仍由各自 owner 保留，不以 busy 当已消费。 */
final class DialogCoordinator {
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> host = new WeakReference<>(null);
    private static Application application;
    private static boolean resumed, pageReady, wakeQueued, nativeHost;
    private static long sequence;
    private static Ticket active;

    interface Interrupted { void run(Ticket ticket); }

    static final class Ticket {
        final long id;
        final String kind;
        final Interrupted interrupted;
        private WeakReference<AlertDialog> dialog = new WeakReference<>(null);

        Ticket(String kind, Interrupted interrupted) {
            this.id = ++sequence;
            this.kind = kind;
            this.interrupted = interrupted;
        }
    }

    private DialogCoordinator() { }

    private static final Runnable WAKE = () -> {
        wakeQueued = false;
        Activity activity = host.get();
        if (!alive(activity)) return;
        // 「软件须知」排**最先**，而且它不等 pageReady（2026-11-04 用户要求：必须在下载资源之前弹）：
        // 它是资源下载的启动闸门，所以这里先单独给它一次机会，
        // 之后才走常规流程（含 pageReady 与下载闸）。它自己占槽时不重复弹。
        if (!(activity instanceof CouiMainActivity)) StartupNotice.flushNotice(activity);
        if (nativeHost) { UpdateChecker.flushPendingDialog(activity); return; } // 不消费公告或伪造 ready。
        if (!available(activity) || UpdateChecker.downloadInProgress()) return;
        // 更新只优先于尚未展示的内容；已经展示的公告绝不会被晚到的更新抢占。
        UpdateChecker.flushPendingDialog(activity);
        if (available(activity)) Notices.flushPending(activity);
    };

    /** 只由主面板创建时绑定；其它原生 Activity 的生命周期不会偷换主文档的 ready 身份。 */
    /** 原生恢复共享窗口槽，但永远不为公告提供 pageReady。须在 onCreate 绑定。 */
    static void bindNative(Activity activity) { bindHost(activity, true); }

    static void bind(Activity activity) { bindHost(activity, false); }

    private static void bindHost(Activity activity, boolean nativeMode) {
        if (!alive(activity)) return;
        if (host.get() == activity) return;
        abandon();
        host = new WeakReference<>(activity);
        nativeHost = nativeMode;
        resumed = false;
        pageReady = false;
        Application app = activity.getApplication();
        if (application == app) return;
        application = app;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) {
                if (host.get() != a) return;
                resumed = true;
                // super.onResume 的同步回调开启新一轮；release/pageReady 不算新生命周期。
                if (!(a instanceof CouiMainActivity)) StartupNotice.onHostResumed(a);
                wake();
            }
            @Override public void onActivityPaused(Activity a) {
                if (host.get() == a) resumed = false;
            }
            @Override public void onActivityDestroyed(Activity a) {
                if (host.get() != a) return;
                resumed = false;
                pageReady = false;
                abandon();
                host.clear();
            }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
        });
    }

    /** 真正重载/离开主文档时收回旧 ready；hash 与其它 Activity 不调用此入口。 */
    static void pageStarted(Activity activity) {
        if (host.get() != activity) return;
        pageReady = false;
        abandon();
    }

    static void markPageReady(Activity activity) {
        if (!alive(activity)) return;
        if (host.get() == null) bind(activity);
        if (host.get() != activity || nativeHost) return;
        pageReady = true;
        wake();
    }

    static void wake() {
        // 异步 fetch、两个 ready 与双重 dismiss 同帧到达时，队列至多放一个唤醒。
        if (wakeQueued) return;
        wakeQueued = true;
        if (!UI.post(WAKE)) wakeQueued = false;
    }

    static boolean available(Activity activity) {
        return activity != null && host.get() == activity && resumed && pageReady && alive(activity) && active == null;
    }

    /**
     * 「软件须知」用的宽松入口（2026-11-04）：那条须知要在页面 ready **之前**弹，
     * 所以不能复用 {@link #available}（它含 pageReady）。这里只判身份与前台，
     * 占槽仍走 {@link #acquire}，因此不会叠框。
     */
    static boolean showingHost(Activity activity) {
        return activity != null && host.get() == activity;
    }

    static boolean isResumed() { return resumed; }

    /** 槽位是否被占（谁占的不管）：须知据此让位给正在展示的公告/更新。 */
    static boolean busy() { return active != null; }

    static boolean showing(String kind) { return active != null && active.kind.equals(kind); }

    static Ticket acquire(Activity activity, String kind, Interrupted interrupted) {
        if (!available(activity)) return null;
        active = new Ticket(kind, interrupted);
        return active;
    }

    /**
     * 不要求 pageReady 的占槽（2026-11-04，只给「软件须知」用）。
     *
     * <p>为什么要单独开一个入口：须知必须在**资源下载之前**弹，而那时页面还没 ready；
     * 但只放宽 {@code available()} 又会让公告/更新也提前弹（它们依赖页面内容，提前弹会是
     * 一个空框）。所以把闸门拆开：这个入口只判身份/前台/窗口，把 pageReady 留给常规路径。
     * 槽仍然是同一把，因此两条路径不可能同时弹两个窗。
     */
    static Ticket acquireWithoutPage(Activity activity, String kind, Interrupted interrupted) {
        if (!showingHost(activity) || !resumed || !alive(activity) || active != null) return null;
        active = new Ticket(kind, interrupted);
        return active;
    }

    /**
     * 二级窗口原子接棒：旧 dismiss 先失去所有权，槽位中途不为空，也不唤醒公告。
     * 调用方须在同一 UI 调用链 attach/show 新窗口；失败用 failed，结束用 release。
     * 宿主已换/暂停/销毁时返回 null，旧票据不变；销毁仅通知新 owner 回收待办。
     */
    static Ticket transfer(Activity activity, Ticket parent, String kind, Interrupted interrupted) {
        if (!showingHost(activity) || !resumed || !alive(activity) || !owns(parent)) return null;
        Ticket child = new Ticket(kind, interrupted);
        active = child;
        AlertDialog previous = parent.dialog.get();
        parent.dialog.clear();
        if (previous != null) try { previous.dismiss(); } catch (RuntimeException ignored) { }
        return child;
    }

    static boolean owns(Ticket ticket) { return ticket != null && active == ticket; }

    static void attach(Ticket ticket, AlertDialog dialog) {
        if (owns(ticket)) ticket.dialog = new WeakReference<>(dialog);
    }

    static void release(Ticket ticket) {
        if (!owns(ticket)) return;
        active = null;
        wake();
    }

    static void failed(Ticket ticket) {
        // show 失败保留 pending，但不在同一帧反复重试坏窗口；下次 ready/resume/新数据再唤醒。
        if (owns(ticket)) active = null;
    }

    private static void abandon() {
        Ticket ticket = active;
        if (ticket == null) return;
        active = null;
        // 先撤 token 再恢复内容、关闭旧窗口；旧 dismiss 不能解锁随后创建的新窗口。
        ticket.interrupted.run(ticket);
        AlertDialog dialog = ticket.dialog.get();
        if (dialog != null) try { dialog.dismiss(); } catch (RuntimeException ignored) { }
    }

    private static boolean alive(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }
}
