package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 旧桌面快捷方式只转入 COUI 确认；小组件保留原有绑定执行链路。
 *
 * 旧 Launcher 不发车控；小组件仍校验本机 secret、车辆绑定及会话代次。
 */
public final class ActionActivity extends Activity {

    static final String EXTRA_ACTION = "shell_action";
    static final String EXTRA_SECRET = "shell_secret";
    static final String EXTRA_SOURCE = "shell_source";
    static final String EXTRA_WIDGET_ID = "shell_widget_id";
    static final String EXTRA_VIN = "shell_vin";
    static final String EXTRA_EPOCH = "shell_epoch";
    static final String EXTRA_VEHICLE_EPOCH = "shell_vehicle_epoch";
    private NativeStore.Session session;
    private String targetVin;
    private AppLog.Scope logScope;
    private volatile ApiClient actionApi;

    private void log(String phase, String level, String detail) {
        try { AppLog.event(logScope, "action", "vehicle action", phase, level, detail); }
        catch (RuntimeException ignored) { }
    }

    private boolean validTarget() {
        Intent i = getIntent();
        if (session == null || !NativeStore.sameVehicle(this, session) || !session.vehicleReady()) return false;
        if (i.getLongExtra(EXTRA_EPOCH, -1) != session.epoch
            || i.getLongExtra(EXTRA_VEHICLE_EPOCH, -1) != session.vehicleEpoch) return false;
        String source = i.getStringExtra(EXTRA_SOURCE);
        if ("current".equals(source)) return session.vin.equals(targetVin)
            && targetVin.equals(NativeStore.snapshot(this).vin);
        int id = i.getIntExtra(EXTRA_WIDGET_ID, 0);
        return "widget".equals(source) && NativeStore.widgetBound(this, id)
            && !targetVin.isEmpty() && targetVin.equals(NativeStore.widgetEffectiveVin(this, id));
    }

    private boolean validActionTarget(String action) {
        synchronized (NativeStore.LOCK) {
            // 桌面可能还持有旧 PendingIntent / 固定快捷方式，必须按它绑定的车再过能力闸门。
            return allowedAction(action) && validTarget()
                && (!"seat".equals(action) || !NativeStore.hideSeatCushionFor(this, targetVin));
        }
    }

    private static boolean allowedAction(String a) {
        return "unlock".equals(a) || "lock".equals(a) || "horn".equals(a) || "seat".equals(a);
    }

    private TextView message;
    private ProgressBar progress;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            String action = getIntent().getStringExtra(EXTRA_ACTION);
            if ("current".equals(getIntent().getStringExtra(EXTRA_SOURCE))) {
                // Rebuild a command-only Intent; never forward old credentials or vehicle bindings.
                startActivity(CouiLauncherShortcuts.forwardLegacy(this, action));
                finish();
                return;
            }
            String secret = getIntent().getStringExtra(EXTRA_SECRET);
            synchronized (NativeStore.LOCK) {
                targetVin = getIntent().getStringExtra(EXTRA_VIN);
                session = targetVin == null ? null : NativeStore.vehicleSession(this, targetVin);
                // 无 source 的旧 Intent 宁可失效，不猜测用户原本要控制哪台车。
                if (!allowedAction(action) || secret == null || targetVin == null
                    || !java.security.MessageDigest.isEqual(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        NativeStore.shortcutSecret(this).getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    || !validActionTarget(action)) {
                    reject();
                    return;
                }
            }
            logScope = ApiClient.accountScope(this, session,
                "widget".equals(getIntent().getStringExtra(EXTRA_SOURCE)) ? "widget-action" : "shortcut-action",
                java.util.UUID.randomUUID().toString(), true);
            setContentView(buildView(actionLabel(action)));
            new Thread(() -> {
                String phase = "interrupted";
                log("start", "info", action);
                try {
                    if (!validActionTarget(action)) { runOnUiThread(this::reject); return; }
                    ApiClient.Result r = run(action);
                    phase = "end";
                    runOnUiThread(() -> {
                        synchronized (NativeStore.LOCK) {
                            if (!validActionTarget(action)) {
                                if (r != null) r.discard("stale_action_target");
                                if (actionApi != null) actionApi.discardLast("stale_action_target");
                                reject(); return;
                            }
                            showResult(r);
                        }
                    });
                } catch (RuntimeException failure) {
                    phase = "failed";
                    throw failure;
                } finally {
                    log("end", "failed".equals(phase) ? "err" : "info", "outcome=" + phase + " " + action);
                }
            }, "shortcut-action").start();
        } catch (RuntimeException malformedIntent) {
            reject();
        }
    }

    private void reject() {
        log("rejected", "warn", "binding_expired");
        Toast.makeText(this, R.string.action_binding_expired, Toast.LENGTH_LONG).show();
        openMain();
        finish();
    }

    private View buildView(String label) {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.TRANSPARENT);
        int pad = dp(24);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        int p = dp(22);
        card.setPadding(p, p, p, p);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF0141218);
        bg.setCornerRadius(dp(24));
        card.setBackground(bg);

        TextView title = new TextView(this);
        title.setText(label);
        title.setTextColor(0xFFE6E0E9);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        card.addView(title, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progress = new ProgressBar(this);
        progress.setIndeterminate(true);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(28), dp(28));
        pp.topMargin = dp(12);
        card.addView(progress, pp);

        message = new TextView(this);
        message.setText(R.string.action_sending);
        message.setTextColor(0xFFCAC4D0);
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        message.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.topMargin = dp(10);
        card.addView(message, mp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        root.addView(card, lp);
        return root;
    }

    private void showResult(ApiClient.Result r) {
        boolean ok = r != null && r.ok;
        if (progress != null) progress.setVisibility(View.GONE);
        if (message != null) {
            message.setText(ok ? getString(R.string.action_sent)
                : getString(R.string.action_failed, ApiClient.message(r)));
            message.setTextColor(ok ? 0xFF8CE99A : 0xFFFF8A80);
        }
        Toast.makeText(this, message != null ? message.getText() : getString(R.string.action_failed, ""),
            Toast.LENGTH_SHORT).show();
        log("result", ok ? "ok" : "err", ok ? "accepted" : "business_failed");
        Notify.action(this, logScope, ok, message != null ? message.getText().toString() : "");
        if (r != null && r.auth) {
            NativeStore.setVehicleAuthFailed(this, session, true);
            Notify.auth(this, session, true);
        }
        // 1.1 秒后自动关：这期间用户可能已经按返回/切走（isFinishing / isDestroyed），
        // 直接 finish() 会打在已经结束的 Activity 上（不崩，但会在日志里留一条
        // "Activity has leaked ... / Finishing" 之类的噪音，而且真机上有极低概率
        // 触发 WindowLeaked 警告）。这里先确认还活着。
        if (message != null) {
            message.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()) finish();
            }, 1100);
        }
    }

    private ApiClient.Result run(String action) {
        // 工作线程排队期间开关或车辆可能改变；发请求前重新检查，不凭创建 Intent 时的偏好。
        if (!validActionTarget(action)) return null;
        ApiClient api = new ApiClient(session.vehicleToken, logScope);
        actionApi = api;
        String vin = targetVin;
        String a = action == null ? "" : action;
        if ("unlock".equals(a)) return api.lock(vin, true);
        if ("lock".equals(a)) return api.lock(vin, false);
        if ("horn".equals(a)) return api.horn(vin);
        if ("seat".equals(a)) return api.openSeat(vin);
        ApiClient.Result r = new ApiClient.Result();
        r.message = getString(R.string.action_unknown);
        return r;
    }

    private String actionLabel(String action) {
        if ("unlock".equals(action)) return getString(R.string.shortcut_unlock);
        if ("lock".equals(action)) return getString(R.string.shortcut_lock);
        if ("horn".equals(action)) return getString(R.string.shortcut_horn);
        if ("seat".equals(action)) return getString(R.string.shortcut_seat);
        return getString(R.string.app_name);
    }

    private void openMain() {
        startActivity(new Intent(this, CouiMainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
