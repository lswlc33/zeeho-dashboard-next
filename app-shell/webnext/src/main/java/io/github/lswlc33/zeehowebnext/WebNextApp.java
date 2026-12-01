package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

/** 进程级初始化：应用会话日志、通知渠道、动态快捷方式、后台任务兜底与 WebView 缓存上限。 */
public final class WebNextApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        // 会话先于所有 service/job/通知初始化；日志入口只建内存，不在主线程读写文件。
        AppLog.initialize(this);
        AppLog.event(AppLog.application(this, "application"), "lifecycle", "APP 启动", "start", "info", "应用进程已启动。");
        installJournalLifecycle();
        RootSupervisor.initialize(this);
        // 必须在任何 WebView 创建之前发起；只在超过 32MB 时删，且一周最多扫一次。
        WebViewCache.trimAsync(this);
        Notify.ensureChannels(this);
        // 快捷方式与两个 Job 的兜底排程都不是首帧需要的，别占 Application.onCreate 的主线程；
        // 它们在后台线程跑，和 WebView/页面 JS 争一点 CPU 也比阻塞启动强。
        // 移动磁盘放在 app-init 线程里，不去挤 Application.onCreate 主线程。
        new Thread(() -> {
            // 显示倍率只读 canonical 持久偏好；先在 worker 预热，绘制持身份锁时不再碰磁盘。
            PanelStore.warmBatteryDisplay(this);
            // 删除旧车辆快照中冗余的原始凭据；后台关闭时也执行。
            NativeStore.cleanLegacySnapshots(this);
            // 壁纸临时包只服务单次任务；上次进程被杀时没人收尾，换进程后先清掉。
            WallpaperTransferJobs.sweepStaleLocal(this, null);
            UpdateChecker.prepareTrust(this);
            ShortcutHelper.ensure(this);
            MonitorScheduler.ensure(this);
            AutoTaskScheduler.ensure(this);
            // 进程刚起来时先把微件按本地摘要刷新一次，避免页面还没同步时桌面停在旧数据。
            WidgetProviders.updateAll(this);
        }, "app-init").start();
    }

    private void installJournalLifecycle() {
        try {
            registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
                private int started;
                private void mark(Activity activity, String phase) {
                    AppLog.event(AppLog.application(WebNextApp.this, "activity"), "lifecycle", "页面生命周期", phase,
                        "info", activity.getClass().getSimpleName());
                }
                @Override public void onActivityCreated(Activity a, Bundle state) { mark(a, "created"); }
                @Override public void onActivityStarted(Activity a) {
                    mark(a, "started");
                    if (started++ == 0) AppLog.event(AppLog.application(WebNextApp.this, "application"),
                        "lifecycle", "应用进入前台", "foreground", "info", "");
                }
                @Override public void onActivityResumed(Activity a) {
                    mark(a, "resumed");
                    RootSupervisor.check(WebNextApp.this);
                }
                @Override public void onActivityPaused(Activity a) { mark(a, "paused"); }
                @Override public void onActivityStopped(Activity a) {
                    mark(a, "stopped");
                    if (started > 0 && --started == 0) AppLog.event(AppLog.application(WebNextApp.this, "application"),
                        "lifecycle", "应用进入后台", "background", "info", "");
                }
                @Override public void onActivitySaveInstanceState(Activity a, Bundle state) { }
                @Override public void onActivityDestroyed(Activity a) { mark(a, "destroyed"); }
            });
        } catch (Throwable ignored) { /* 不修改 AppState；日志回调失败不得影响原来的通知前台判据。 */ }
    }
}
