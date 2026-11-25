package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.app.NotificationManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 仅 debug 包：手动触发充电进度通知，用来验证 Android 16 实况通知（Live Updates）能否真正提升。
 *
 * 走的是生产同一条链路（{@link Notify#chargeProgress}），只是车况由 intent 参数伪造，
 * 不读登录态、不发网络请求、不写 NativeStore 业务数据。debug 包的权限与渠道独立，
 * 不能用它替代正式包的系统提升验收。
 *
 * 启动调试页（auto=true 会在授权后投递；包名有 .debug 后缀，Java 类名没有）：
 * <pre>
 * adb shell am start -n io.github.lswlc33.zeehowebnext.debug/io.github.lswlc33.zeehowebnext.NotifyProbeActivity \
 *   --ei soc 61 --ei power 480 --ei charge 1 --ez auto true
 * adb shell dumpsys notification --noredact | grep -i promoted
 * </pre>
 */
public final class NotifyProbeActivity extends Activity {

    private static final String TAG = "NotifyProbe";
    private static final int REQUEST_NOTIFICATIONS = 1;
    private TextView text;
    private NativeStore.Status pendingStatus;
    private String lastAction = "";

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Notify.ensureChannels(this);

        int soc = getIntent().getIntExtra("soc", 61);
        int power = getIntent().getIntExtra("power", 480);
        int charge = getIntent().getIntExtra("charge", 1);
        boolean autoPost = getIntent().getBooleanExtra("auto", false);

        text = new TextView(this);
        text.setTextColor(Color.WHITE);
        text.setTextSize(11);
        text.setPadding(dp(16), dp(16), dp(16), dp(16));

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xFF101014);
        page.addView(text, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button post = new Button(this);
        post.setText("发一条充电进度通知");
        post.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // 每次点都换电量：命中 Progress.seen 去重时会误判成"内容没变"，看起来像没反应。
                int tick = (int) ((System.currentTimeMillis() / 1000L) % 40);
                postProgress(fake(40 + tick, power, 1));
            }
        });
        page.addView(post, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button cancel = new Button(this);
        cancel.setText("取消充电进度通知");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                pendingStatus = null;
                Notify.cancelChargeProgress(NotifyProbeActivity.this);
                showInfo("chargeProgress() 已取消");
            }
        });
        page.addView(cancel, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
        showInfo("");
        // 先搭好页面再弹系统授权；auto 只在授权通过后投递，避免首次启动看起来没反应。
        if (autoPost) postProgress(fake(soc, power, charge));
        else if (!notificationPermissionGranted()) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (text != null) showInfo(lastAction);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_NOTIFICATIONS) return;
        NativeStore.Status pending = pendingStatus;
        pendingStatus = null;
        if (notificationPermissionGranted() && pending != null) postProgress(pending);
        else showInfo("POST_NOTIFICATIONS=" + (notificationPermissionGranted() ? "granted" : "denied"));
    }

    private boolean notificationPermissionGranted() {
        return Build.VERSION.SDK_INT < 33
            || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void postProgress(NativeStore.Status s) {
        if (!notificationPermissionGranted()) {
            pendingStatus = s;
            showInfo("POST_NOTIFICATIONS=等待授权");
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
            return;
        }
        // chargeProgress 返回 void：投递成功与否要看 dumpsys 或应用日志，不看返回值。
        Notify.chargeProgress(this, s);
        showInfo("chargeProgress() 已调用（soc=" + s.soc + "）");
    }

    private void showInfo(String action) {
        lastAction = action;
        StringBuilder out = new StringBuilder();
        out.append("sdk=").append(Build.VERSION.SDK_INT)
            .append(" full=").append(Build.VERSION.SDK_INT >= 36 ? Api36.fullVersion() : "n/a (<36)").append('\n');
        NotificationManager nm = getSystemService(NotificationManager.class);
        out.append("canPostPromotedNotifications=")
            .append(nm == null ? "no-nm" : Build.VERSION.SDK_INT >= 36
                ? Api36.canPostPromotedNotifications(nm) : "n/a (<36)").append('\n');
        out.append("notificationsEnabled=")
            .append(nm == null ? "?" : String.valueOf(nm.areNotificationsEnabled())).append('\n');
        out.append("charging channel=").append(nm == null ? "?"
            : String.valueOf(nm.getNotificationChannel(Notify.CH_CHARGE))).append('\n');
        if (!action.isEmpty()) out.append(action).append('\n');
        text.setText(out.toString());
        Log.i(TAG, out.toString().replace('\n', ' '));
    }

    // 新字段和方法都只在 API 36+ 加载，旧系统还能打开调试页、检查普通通知。
    @android.annotation.TargetApi(36)
    private static final class Api36 {
        static String fullVersion() { return String.valueOf(Build.VERSION.SDK_INT_FULL); }
        static String canPostPromotedNotifications(NotificationManager nm) {
            try {
                return String.valueOf(nm.canPostPromotedNotifications());
            } catch (RuntimeException | LinkageError e) {
                // OEM 裁剪或查询失败也要留在页面里，不能让调试工具先崩掉。
                return "error: " + e.getClass().getSimpleName();
            }
        }
    }

    /** 够 chargeProgress 用的最小 Status：电量/充电态/功率/剩余时间，其余保持未知。 */
    private NativeStore.Status fake(int soc, int power, int charge) {
        NativeStore.Status s = new NativeStore.Status();
        s.vin = "PROBEVIN";
        s.vehicleName = "实况通知测试";
        s.soc = soc;
        s.charge = charge;
        s.chargeKnown = true;
        s.power = power;
        s.fullMin = 46;
        s.updatedAt = System.currentTimeMillis();
        return s;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
