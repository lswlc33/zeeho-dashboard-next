package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * 首次启动的「软件须知」：一条一次性的本地提示，同时是**资源下载前的启动闸门**。
 *
 * <p>它讲什么：本软件完全免费，请勿付费购买、不要从网盘等风险渠道获取；
 * 让人关注、走网盘/转存下载的都是骗子，并请关注抖音作者 @奶龙。
 * 文案在 {@code R.string.startup_notice_*}，不读远端——远端 {@code notices.json} 的
 * {@code guide} 早已废弃（{@link Notices} 里也一律忽略）。
 *
 * <p><b>为什么确认按钮要冷却 5 秒</b>（2026-11-09 用户要求）：这段提示的价值全在
 * 「别买、别从网盘拿」上，进来就秒点掉等于没看。所以先禁用按钮并倒数，倒数结束才可点；
 * 冷却未走完时的点击（无障碍服务、测试直调、连点）一律按无效处理——只在 UI 层禁用
 * 不足以保证语义，守卫必须留在点击回调里。
 *
 * <p><b>为什么它不等 pageReady</b>：用户要求这条须知在**下载资源之前**就出现，而
 * {@code DialogCoordinator.markPageReady} 只在页面首帧提交后才置位——那会儿面板资源早下完了。
 * 所以本类走 {@link #flushNotice} 自己的可用性判断（只要宿主 Activity 在前台、未销毁、
 * 槽位空着就弹），不经过 {@code available()}。这不是绕过仲裁：占槽仍然走
 * {@code DialogCoordinator.acquireWithoutPage}，后面公告/更新照旧排队，不会叠框。
 *
 * <p><b>为什么不做开关</b>（用户 2026-11-04 定）：只留一次性的告知弹窗；
 * 用户点「我知道了，不再提示」即记账，之后永不再弹。真要再看到只能清数据。
 *
 * <p><b>历史</b>：本类前身是 {@code CrashReport}（2026-11-04 接入腾讯 Bugly 时写的，
 * 弹窗与崩溃上报的合规闸门共用一份状态）。2026-11-08 移除 Bugly 后，上报与 SDK 初始化
 * 全部删除，只留下这条免费提示与启动闸门，类名也一并改成与实际职责一致的
 * {@code StartupNotice}。
 */
final class StartupNotice {

    private static final String TAG = "ZeehoWebNext";

    /** 告知弹窗的记账键：置 true 后永不再弹。 */
    private static final String SP = "webnext";
    private static final String K_NOTICE_SEEN = "startup_notice_seen";
    /** 旧版（崩溃上报时期）的记账键。读它做一次继承，免得老用户升上来又被弹一遍。 */
    private static final String K_NOTICE_SEEN_LEGACY = "crash_notice_seen";

    private StartupNotice() { }

    /** 用户是否已经看过这条提示（看过即不再弹）。 */
    static boolean seen(Context context) {
        if (context == null) return false;
        try {
            SharedPreferences sp = sp(context);
            if (sp.getBoolean(K_NOTICE_SEEN, false)) return true;
            // 老用户读过旧键也算读过，不因为改键名再打扰一次。
            return sp.getBoolean(K_NOTICE_SEEN_LEGACY, false);
        } catch (RuntimeException e) {
            // prefs 读失败时保守当「没看过」，宁可多弹一次也不把提示吞掉。
            return false;
        }
    }

    /**
     * 这台设备还需不需要先看「软件须知」：即启动时要不要**挡住资源下载**先弹它。
     * 只有「没看过」才需要（点掉过一次就永不再问）。
     */
    static boolean needsNotice(Context context) {
        return !seen(context);
    }

    // ---------------- 启动闸门 ----------------

    /**
     * 「须知没点掉之前先别下载资源」的续跑回调（由 MainActivity 在 onCreate 里注册）。
     * 须知无论是点掉确认还是被返回键关掉，都会触发它一次——**不能只在确认时触发**，
     * 否则用户连按返回就永远停在启动页。
     */
    private static Runnable resolvedCallback;
    private static java.lang.ref.WeakReference<Activity> resolvedHost = new java.lang.ref.WeakReference<>(null);

    static void onResolved(Activity activity, Runnable callback) {
        // 新宿主注册前撤掉旧 continuation；旧窗口回调不能放行新宿主的启动闸门。
        resolvedCallback = callback;
        resolvedHost = new java.lang.ref.WeakReference<>(activity);
    }

    static void clearResolved(Activity activity) {
        if (resolvedHost.get() != activity) return;
        resolvedCallback = null;
        resolvedHost.clear();
    }

    private static void fireResolved(Activity activity) {
        if (resolvedHost.get() != activity) return;
        Runnable callback = resolvedCallback;
        clearResolved(activity);
        if (callback != null) {
            try { callback.run(); } catch (RuntimeException e) { Log.w(TAG, "notice resolved hook failed", e); }
        }
    }

    /** 窗口不可用的有界兜底也结束本轮，避免放行下载后被旧 wake 重新挡住。 */
    static void resolveWithoutNotice(Activity activity) {
        if (activity == null || resolvedHost.get() != activity || noticeShown(activity)) return;
        // 尚未获得窗口槽也要结束本宿主的等待，但不能修改另一宿主的须知状态。
        if (noticeHost.get() == activity) {
            noticePending = false;
            noticeFetched = true;
        }
        fireResolved(activity);
    }

    /**
     * 用户点掉提示弹窗：记账，之后不再弹。
     *
     * <p>只在按钮回调里调用；按返回关掉不算看过（{@link #needsNotice} 仍为 true，
     * 下次明确 resume 还会再提示）。
     */
    static void acknowledge(Context context) {
        if (context == null) return;
        try {
            sp(context).edit().putBoolean(K_NOTICE_SEEN, true).apply();
        } catch (RuntimeException e) {
            Log.w(TAG, "notice bookkeeping failed", e);
        }
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    // ---------------- 首次告知弹窗 ----------------

    private static volatile boolean noticePending;
    private static DialogCoordinator.Ticket noticeTicket;
    /**
     * 同一轮里已经建过窗（防同一帧重复 show）。**必须与宿主 Activity 绑定**：
     * 以前是进程级布尔，宿主销毁后仍为 true，导致"用户没看过就退出/换页 → 下次进来
     * 须知永久不再弹"（2026-11-04 测试暴露）。
     */
    private static boolean noticeFetched;
    private static java.lang.ref.WeakReference<Activity> noticeHost = new java.lang.ref.WeakReference<>(null);

    // ---------------- 确认按钮的 5 秒冷却 ----------------

    /** 冷却时长：进来就秒点掉等于没看（2026-11-09 用户要求）。 */
    private static final long CONFIRM_COOLDOWN_MS = 5000L;
    private static final long CONFIRM_TICK_MS = 1000L;
    private static final int CONFIRM_COOLDOWN_TICKS = (int) (CONFIRM_COOLDOWN_MS / CONFIRM_TICK_MS);

    private static final android.os.Handler CONFIRM_TIMER =
        new android.os.Handler(android.os.Looper.getMainLooper());

    /**
     * 冷却已走完、允许确认的窗口 ticket；**认 ticket 不认布尔**：
     * 旧窗口的倒计时不能解禁重建后的新窗口，否则用户换页回来又能秒点。
     */
    private static DialogCoordinator.Ticket confirmReady;

    /**
     * 由 {@link MainActivity#onResume} 调用：看过了就直接放行，没看过则先排隐私提示。
     *
     * <p><b>这里曾经有个漏洞</b>（2026-11-04 真机验收发现）：早期版本是
     * {@code if (agreed) return;} 直接把看过的用户打发走了，结果**闸门永远没人放行**。
     * 所以「已看过」分支必须显式 {@link #fireResolved}，不能直接 return。
     */
    static void maybeShowNotice(Activity activity) {
        // 先判当前宿主再换引用：迟到的旧 onResume 不能覆盖新 Activity 的须知状态。
        if (activity == null || !DialogCoordinator.showingHost(activity)) return;
        if (seen(activity)) {
            // 已看过：只需放行闸门。
            noticePending = false;
            fireResolved(activity);
            return;
        }
        prepareNoticeHost(activity);
        // 本轮取消/兜底只在明确的下一 resume 重试，普通唤醒绝不复活同一个窗。
        if (!noticeFetched) noticePending = true;
        flushNotice(activity);
    }

    private static void prepareNoticeHost(Activity activity) {
        Activity previous = noticeHost.get();
        if (previous == activity) return;
        if (previous != null) clearResolved(previous);
        noticeHost = new java.lang.ref.WeakReference<>(activity);
        noticeFetched = false;
        noticePending = false;
    }

    /** super.onResume 的同步生命周期回调开启新轮次，Handler 唤醒仍在整条调用链之后。 */
    static void onHostResumed(Activity activity) {
        if (!DialogCoordinator.showingHost(activity)) return;
        prepareNoticeHost(activity);
        if (seen(activity)) return;
        if (noticeTicket == null) noticeFetched = false;
        noticePending = true;
    }

    /** 由 {@link DialogCoordinator} 的唤醒回调统一调用（和公告同一个时机）。 */
    static void flushNotice(Activity activity) {
        if (!noticePending || !usable(activity)) return;
        if (seen(activity)) { noticePending = false; return; }
        // 只能消费已经准备好的当前宿主，不能让旧 wake 偷换新 Activity 的状态。
        if (noticeHost.get() != activity) return;
        if (noticeFetched) { noticePending = false; return; }

        // 占槽用**不等 pageReady** 的入口：这条须知要早于资源下载，见 usable() 的注释。
        DialogCoordinator.Ticket ticket = DialogCoordinator.acquireWithoutPage(activity, "startup",
            interrupted -> {
                if (noticeTicket != interrupted) return;
                noticeTicket = null;
                // 打断本轮不是确认；先结束旧宿主 continuation，下一明确 resume 再提示。
                noticePending = false;
                noticeFetched = true;
                fireResolved(activity);
            });
        if (ticket == null) return;
        noticeTicket = ticket;
        confirmReady = null; // 新窗口一律重新走满冷却，不复用上一轮的解禁状态
        noticeFetched = true;
        noticeHost = new java.lang.ref.WeakReference<>(activity);
        try {
            android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(activity)
                .setTitle(R.string.startup_notice_title)
                .setMessage(R.string.startup_notice_text)
                .setCancelable(true)
                .setPositiveButton(R.string.startup_notice_ok, (d, which) -> {
                    // 只有明确确认才算看过；取消只结束本轮，不由释放槽位立刻重弹。
                    // 冷却没走完的点击一律无效：无障碍服务与测试直调都能绕过"禁用"，
                    // 语义守卫必须在这里再判一次（见类注释）。
                    if (confirmReady != ticket) return;
                    if (DialogCoordinator.owns(ticket) && noticeTicket == ticket) {
                        noticePending = false;
                        acknowledge(activity);
                    }
                })
                .create();
            dialog.setOnDismissListener(d -> {
                stopConfirmCooldown(ticket);
                if (noticeTicket != ticket || !DialogCoordinator.owns(ticket)) return;
                noticeTicket = null;
                // 先记本轮结束再 release：WAKE 不得在本次启动替换刚取消的窗口。
                noticePending = false;
                noticeFetched = true;
                fireResolved(activity);
                DialogCoordinator.release(ticket);
            });
            DialogCoordinator.attach(ticket, dialog);
            // 先落冷却态（禁用 + 带秒数），再 show：反过来的话第一帧会闪一下默认文案。
            applyConfirmState(ticket, dialog, CONFIRM_COOLDOWN_TICKS);
            dialog.show();
            scheduleConfirmTick(ticket, dialog, CONFIRM_COOLDOWN_TICKS);
        } catch (RuntimeException unavailable) {
            if (noticeTicket == ticket) noticeTicket = null;
            stopConfirmCooldown(ticket);
            noticeFetched = true;
            noticePending = false;
            DialogCoordinator.failed(ticket);
            fireResolved(activity);
            Log.w(TAG, "startup notice dialog unavailable", unavailable);
        }
    }

    /**
     * 让确认按钮先禁用、每秒刷新倒计时，走完才解禁（2026-11-09 用户要求「5 秒计时后可点」）。
     *
     * <p>倒计时期间用户仍可按返回关掉：按返回是"这轮不看了"，本来就不记账、下次还会弹，
     * 拦它只会让不想看的用户被迫等 5 秒。
     */
    private static void scheduleConfirmTick(DialogCoordinator.Ticket ticket, android.app.AlertDialog dialog,
                                            int remaining) {
        if (remaining <= 0) return;
        CONFIRM_TIMER.postDelayed(() -> {
            // 窗口已关/已换：本轮作废，不再改动别的宿主。
            if (noticeTicket != ticket) return;
            applyConfirmState(ticket, dialog, remaining - 1);
            scheduleConfirmTick(ticket, dialog, remaining - 1);
        }, CONFIRM_TICK_MS);
    }

    /** 把「剩余 N 秒」落到按钮上；N<=0 即解禁。这是**唯一**改 confirmReady 的地方。 */
    private static void applyConfirmState(DialogCoordinator.Ticket ticket, android.app.AlertDialog dialog,
                                          int remaining) {
        boolean ready = remaining <= 0;
        confirmReady = ready ? ticket : null;
        // 拿不到按钮只是少了倒计时的视觉反馈，**不能**因此跳过冷却：
        // 语义守卫始终由 confirmReady 承担，按钮状态只是给它加个可见的禁用态。
        android.widget.Button button = confirmButton(dialog);
        if (button == null) return;
        button.setEnabled(ready);
        button.setText(ready
            ? dialog.getContext().getString(R.string.startup_notice_ok)
            : dialog.getContext().getString(R.string.startup_notice_ok_wait, remaining));
    }

    private static android.widget.Button confirmButton(android.app.AlertDialog dialog) {
        if (dialog == null) return null;
        try {
            return dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        } catch (RuntimeException notAttached) {
            return null;
        }
    }

    /** 关窗/失败时清掉解禁标记：重建的窗口必须重新走满冷却。 */
    private static void stopConfirmCooldown(DialogCoordinator.Ticket ticket) {
        if (confirmReady == ticket) confirmReady = null;
    }

    /**
     * 「软件须知」自己的可用性判断：**不要求 pageReady**。
     *
     * <p>用户要求这条须知在下载资源之前就出现，而 pageReady 要等页面首帧提交——那时资源
     * （index.html 与可选资产）早就下完了（见 MainActivity 的 startInitialization）。
     * 所以这里放宽到：宿主 Activity 就是当前主面板、在前台、没销毁、弹窗槽空着。
     * 暂停/销毁时不弹（那时的窗口会跟着一起没），槽被公告/更新占着时也让位。
     */
    private static boolean usable(Activity activity) {
        return activity != null
            && DialogCoordinator.showingHost(activity)
            && DialogCoordinator.isResumed()
            && !activity.isFinishing() && !activity.isDestroyed()
            && !DialogCoordinator.busy();
    }

    /** 须知窗口当前是否真的显示着（启动闸门靠它区分"用户在读"和"根本弹不出来"）。 */
    static boolean noticeShown(Activity activity) {
        return noticeHost.get() == activity && noticeTicket != null && DialogCoordinator.owns(noticeTicket)
            && DialogCoordinator.showingHost(activity) && DialogCoordinator.showing("startup");
    }
}
