package io.github.lswlc33.zeehowebnext;

import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/** 仅对隔离测试包执行真实 WindowManager 验证，不导入账号、不发送车辆请求、不申请 root。 */
public final class BackgroundProtectionInstrumentation extends Instrumentation {
    private int checks;
    private void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        Context context = getTargetContext();
        try {
            if (!context.getPackageName().endsWith(".backgroundprobe")) throw new IllegalStateException("仅允许隔离测试包");
            check(!BackgroundProtection.enabled(context), "默认不得开启悬浮窗");
            check(!context.getSharedPreferences("root_supervisor", 0).getBoolean("enabled", false), "默认不得开启 root");
            check(android.provider.Settings.canDrawOverlays(context), "请先在测试环境授予悬浮窗权限");
            // 显式验证无账号时不会挂载；随后只注入窗口资格，不写入合成 token 或发起业务。
            runOnMainSync(() -> BackgroundProtection.setEnabled(context, true));
            Thread.sleep(1200); waitForIdleSync();
            check(!BackgroundProtection.snapshot(context).attached, "未配置账号时不得挂载");
            Field revisions = BackgroundProtection.class.getDeclaredField("REVISION"); revisions.setAccessible(true);
            AtomicLong generation = (AtomicLong) revisions.get(null);
            Method apply = BackgroundProtection.class.getDeclaredMethod("apply", long.class, boolean.class, int.class); apply.setAccessible(true);
            Field leaseField = BackgroundProtection.class.getDeclaredField("lease"); leaseField.setAccessible(true);
            final long ticket = generation.incrementAndGet();
            runOnMainSync(() -> {
                try { apply.invoke(null, ticket, true, 0); } catch (Exception error) { throw new RuntimeException(error); }
            });
            Thread.sleep(300); waitForIdleSync();
            check(BackgroundProtection.snapshot(context).attached, "实际窗口应成功挂载");
            BackgroundWindowLease<?> lease = (BackgroundWindowLease<?>) leaseField.get(null);
            View first = (View) lease.current();
            WindowManager.LayoutParams params = (WindowManager.LayoutParams) first.getLayoutParams();
            check(params.width == 1 && params.height == 1 && params.alpha == 0f, "真实窗口必须为透明 1 像素");
            check((params.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0 &&
                (params.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0, "真实窗口不得拦截触摸或焦点");
            runOnMainSync(() -> {
                BackgroundProtection.initialize(context);
                try { apply.invoke(null, ticket, true, 0); apply.invoke(null, ticket - 1, false, 0); }
                catch (Exception error) { throw new RuntimeException(error); }
            });
            check(lease.current() == first && lease.windows().size() == 1, "重复初始化和过期释放不得改变窗口");
            runOnMainSync(() -> BackgroundProtection.setEnabled(context, false));
            Thread.sleep(300); waitForIdleSync();
            check(!first.isAttachedToWindow() && !BackgroundProtection.snapshot(context).attached, "关闭必须实际移除窗口");
            runOnMainSync(() -> {
                try { apply.invoke(null, ticket, true, 0); } catch (Exception error) { throw new RuntimeException(error); }
            });
            check(lease.windows().isEmpty(), "关闭后迟到重试不得重新挂载");
            NativeStore.setBackgroundEnabled(context, false);
            BackgroundProtection.refresh(context);
            Thread.sleep(300); waitForIdleSync();
            check(!NativeStore.backgroundEnabled(context) && lease.windows().isEmpty(), "主动关闭同步后保持关闭");
            result.putString("stream", "PASS BackgroundProtection Android: " + checks + " checks; fixture=window-only; no account/root/network; sync=off for tile check");
            finish(0, result);
        } catch (Throwable error) {
            result.putString("stream", "FAIL " + error);
            finish(1, result);
        } finally {
            runOnMainSync(() -> BackgroundProtection.setEnabled(context, false));
        }
    }
}
