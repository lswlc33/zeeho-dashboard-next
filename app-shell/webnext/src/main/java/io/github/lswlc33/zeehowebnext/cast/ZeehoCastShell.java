package io.github.lswlc33.zeehowebnext.cast;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.webkit.WebView;

import java.util.ArrayList;
import java.util.List;

/**
 * 壳工程唯一需要接触的投屏入口：把「挂桥 / 权限 / 录屏结果 / 释放」收敛成几个静态方法，
 * {@code MainActivity} 里每处最多一行。
 *
 * <p>用法（{@code MainActivity} 里的实际接入见下方注释）：
 * <pre>
 * private ZeehoCastBridge zeehoCast;
 *
 * onCreate:         zeehoCast = ZeehoCastShell.install(this, webView);
 *                   ZeehoCastShell.requestPermissions(this);   // 首次进页面就申请，别等到点“开始投屏”
 * onActivityResult: if (ZeehoCastShell.forwardActivityResult(zeehoCast, requestCode, resultCode, data)) return;
 * onDestroy:        ZeehoCastShell.release(zeehoCast); zeehoCast = null;
 * </pre>
 *
 * <p>为什么要有这层：{@link ZeehoCastBridge} 的方法都是页面契约（返回 JSON 字符串），
 * 而壳要处理的是 Android 生命周期（权限、resultCode、WebView 销毁）。两者混在 MainActivity 里
 * 很容易漏 {@code onActivityResult}（漏了的表现是“授权弹窗点允许了但 start 一直报
 * projection_permission_required”，很难查）。
 *
 * <p>权限口径（跟 Motexa 2.7.0 一致，见 cast/README.md）：
 * <ul>
 *   <li>Android 13+（API 33）：{@code NEARBY_WIFI_DEVICES} —— Wi-Fi Direct 扫描/连接在 33 起
 *       不再用位置权限，用「附近的 Wi-Fi 设备」；{@code POST_NOTIFICATIONS} 是前台服务通知要用的；</li>
 *   <li>Android 12 及以下：{@code ACCESS_FINE_LOCATION} —— Wi-Fi Direct 在旧系统上被归到位置权限里，
 *       没它 {@code discoverPeers} 直接返回失败。</li>
 * </ul>
 * {@code FOREGROUND_SERVICE_MEDIA_PROJECTION} 是**普通权限**，写在 Manifest 里即可，不用运行时申请。
 */
public final class ZeehoCastShell {

    private ZeehoCastShell() {
    }

    /** 权限申请码；{@code onRequestPermissionsResult} 不需要处理，桥每次启动会自己复查。 */
    public static final int REQUEST_CAST_PERMISSIONS = 0x5C02;

    /**
     * 挂桥：内部 {@code addJavascriptInterface(bridge, "ZeehoCast")}。
     *
     * <p>返回值必须由壳用字段强引用住（WebView 侧不保证强引用），否则可能被 GC，
     * 页面调用 {@code window.ZeehoCast} 时报 "object has no method"。
     */
    public static ZeehoCastBridge install(Activity activity, WebView webView) {
        return ZeehoCastBridge.attach(activity, webView);
    }

    /** 完整同源包含有效端口，默认 https:443/http:80 与显式端口等价。 */
    public static boolean sameOrigin(android.net.Uri left, android.net.Uri right) {
        if (left == null || right == null || left.getScheme() == null || right.getScheme() == null
                || left.getHost() == null || right.getHost() == null) return false;
        // 下载线路不改变 WebView 的逻辑 origin；两个已知站点也仍然是跨源。
        return left.getScheme().equalsIgnoreCase(right.getScheme())
                && left.getHost().equalsIgnoreCase(right.getHost())
                && effectivePort(left) == effectivePort(right);
    }

    private static int effectivePort(android.net.Uri uri) {
        if (uri.getPort() >= 0) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443
                : "http".equalsIgnoreCase(uri.getScheme()) ? 80 : -1;
    }

    /** 投屏目标 SSID 要求精确位置；Android 12+ 必须同时申请粗略位置。通知可拒绝。 */
    public static String[] castPermissions() {
        List<String> permissions = new ArrayList<String>();
        permissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT >= 31) permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33) permissions.add("android.permission.NEARBY_WIFI_DEVICES");
        return permissions.toArray(new String[0]);
    }

    /**
     * 一次性申请用的完整权限列表：投屏必需项 + 前台服务通知（可拒绝）。
     *
     * <p>申请时把通知一起要了（少弹一次窗），但判定能不能投屏要看
     * {@link #castPermissions()} / {@link #hasPermissions(Activity)}，不要用这个数组。
     */
    public static String[] requiredPermissions() {
        List<String> permissions = new ArrayList<String>();
        for (String permission : castPermissions()) {
            permissions.add(permission);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        return permissions.toArray(new String[0]);
    }

    /** 是否已经拿到投屏必需权限（缺权限时桥会返回 {@code wifi_permission_denied}）。 */
    public static boolean hasPermissions(Activity activity) {
        if (activity == null) {
            return false;
        }
        for (String permission : castPermissions()) {
            if (activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    /**
     * 申请投屏权限：只申请缺的那些；已全部授权时什么都不做。
     *
     * <p>建议在 WebView 建好后立刻调用一次：Wi-Fi Direct 扫描、前台服务通知都要这些权限，
     * 等到用户点“开始投屏”再弹窗，会让第一次投屏必失败一轮。
     */
    public static void requestPermissions(Activity activity) {
        if (activity == null) return;
        String[] missing = missingPermissions(activity);
        if (missing.length > 0) activity.requestPermissions(missing, REQUEST_CAST_PERMISSIONS);
    }

    /** 原生 COUI 和旧壳共用同一申请列表；升级精确定位时，即使粗略已授权也要成对请求。 */
    public static String[] missingPermissions(Context context) {
        if (context == null) return new String[0];
        List<String> missing = new ArrayList<String>();
        for (String permission : requiredPermissions()) {
            if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missing.add(permission);
        }
        if (Build.VERSION.SDK_INT >= 31 && missing.contains(Manifest.permission.ACCESS_FINE_LOCATION)
                && !missing.contains(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            missing.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        return missing.toArray(new String[0]);
    }

    /**
     * 转发 {@code onActivityResult}。返回 true 表示这次结果是投屏录屏授权，已经被消费，
     * 壳不要再往 super 传。
     */
    public static boolean forwardActivityResult(ZeehoCastBridge bridge, int requestCode, int resultCode, Intent data) {
        return bridge != null && bridge.onProjectionResult(requestCode, resultCode, data);
    }

    /**
     * 转发 {@code onRequestPermissionsResult}：拿到（或没拿到）权限后通知页面刷新按钮可用性。
     * 返回 true 表示这次回调属于投屏，壳不用再处理。
     */
    public static boolean forwardPermissionResult(ZeehoCastBridge bridge, int requestCode) {
        if (bridge == null || requestCode != REQUEST_CAST_PERMISSIONS) {
            return false;
        }
        bridge.notifyPermissions();
        return true;
    }

    /** Activity 销毁时调用：解绑事件监听（不会停掉正在跑的投屏服务）。 */
    public static void release(ZeehoCastBridge bridge) {
        if (bridge != null) {
            bridge.release();
        }
    }
}
