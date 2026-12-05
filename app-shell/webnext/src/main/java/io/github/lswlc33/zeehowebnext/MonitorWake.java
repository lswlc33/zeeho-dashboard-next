package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.os.PowerManager;
import android.util.Log;

/**
 * 轮询期间的短时唤醒锁（PARTIAL_WAKE_LOCK）。
 *
 * ## 为什么需要它（2026-12-05 用户报"骑行窗口没有采样"）
 *
 * 采样是后台轮询的副产品：服务每 30 秒问一次接口，{@link BatteryHistory} 再按
 * 充电/开机/静置三档决定收不收。服务在跑不等于轮询在跑——CPU 进入 suspend 之后
 * 已经 postDelayed 的那一轮会被一直推到下一次系统唤醒，实测因此出现
 * 30~240 分钟零样本的空洞（12-04 15:00 前后、12-05 凌晨都是这种形状）。
 *
 * 所以只在**车真在动的时候**（整车开机/充电）持一把带租约的唤醒锁：那正是需要
 * 60~150 秒一条采样、也最不能让 CPU 睡过去的窗口。静置时立刻放掉，不改变
 * 「停车省电」的既有取舍。
 *
 * ## 边界
 *
 * · 每次 tick 重新 acquire 一次 90 秒租约，是"续租"而不是嵌套计数
 *   （{@code setReferenceCounted(false)}：否则 30 秒一次的 acquire 会越攒越多，
 *   漏 release 就再也放不掉）。
 * · PowerManager 拿不到（离线回归桩）、机型限制或令牌被撤，一律静默降级：
 *   拿不到锁只是回到"可能被冻结"的旧状态，不能让轮询链自己崩掉。
 * · 这把锁只在服务活着时有意义；服务停了必须 {@link #release()}，否则会变成
 *   实打实的后台耗电（用户能感知的那种）。
 */
final class MonitorWake {

    private static final String TAG = "ZeehoWebNext";
    /** 锁的 tag：dumpsys power 里能直接看出是我们。 */
    private static final String LOCK_TAG = "zeeho:monitor-poll";
    /** 一次租约时长；tick 每 30 秒续一次，留三倍冗余吸收单轮抖动。 */
    private static final long LEASE_MS = 90_000L;

    private static PowerManager.WakeLock lock;
    /** 本进程里拿不到 PowerManager 时置位，避免每 30 秒重复尝试与刷日志。 */
    private static boolean unavailable;

    private MonitorWake() {
    }

    /** 车在骑/在充电时续租一把唤醒锁；重复调用是续租，不会叠加计数。 */
    static synchronized void hold(Context context) {
        if (context == null || unavailable) return;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            if (lock == null) {
                PowerManager manager = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                if (manager == null) { unavailable = true; return; }
                lock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, LOCK_TAG);
                lock.setReferenceCounted(false);
            }
            lock.acquire(LEASE_MS);
        } catch (Throwable failure) {
            // 没有唤醒锁只是回到旧行为（可能被冻结），绝不能影响轮询本身。
            lock = null;
            unavailable = true;
            Log.w(TAG, "monitor wake lock unavailable", failure);
        }
    }

    /** 静置或服务停止时立刻放掉；下次 hold 会重新取令牌。 */
    static synchronized void release() {
        PowerManager.WakeLock held = lock;
        lock = null;
        unavailable = false;
        if (held == null) return;
        try {
            if (held.isHeld()) held.release();
        } catch (Throwable ignored) {
        }
    }

    /** 只用于诊断：当前是否真的持有。 */
    static synchronized boolean held() {
        PowerManager.WakeLock current = lock;
        try {
            return current != null && current.isHeld();
        } catch (Throwable broken) {
            return false;
        }
    }
}