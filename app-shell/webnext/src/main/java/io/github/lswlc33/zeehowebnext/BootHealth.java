package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.SharedPreferences;

/** 只记录主文档是否到达匹配的 ready；欢迎页和资源下载不冒充网页启动。 */
final class BootHealth {
    private static final String PREFS = "native_boot_health";
    private BootHealth() { }
    static String reason(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String failure = prefs.getString("reason", "");
        // 没到 ready 也可能是用户退出或系统回收，不能据此把下一次启动强制拦在恢复页。
        return failure == null ? "" : failure;
    }
    static boolean hasEntered(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("entered", false);
    }
    static boolean needsWelcome(Context context, long installedAt) {
        return installedAt <= 0 || context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("welcome_install_time", 0) != installedAt;
    }
    static void welcomeShown(Context context, long installedAt) {
        if (installedAt > 0) context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("welcome_install_time", installedAt).apply();
    }
    static void started(Context context, String navigationId) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("navigation", navigationId).putBoolean("pending", true).remove("reason").apply();
    }
    static void ready(Context context, String navigationId) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (navigationId.equals(prefs.getString("navigation", ""))) {
            prefs.edit().putBoolean("pending", false).putBoolean("entered", true).remove("reason").apply();
        }
    }
    static void failed(Context context, String reason) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("pending", false).putString("reason", reason).apply();
    }
}
