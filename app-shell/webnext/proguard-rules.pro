# R8 规则（2026-10-24 开启代码压缩时加的）
#
# 工程虽是纯 Java，仍有 JS 桥与小组件反射构造。
# 以下保留约束防止 R8 后入口静默失效，不能因语言类型就省掉。

# ---------------- 1. WebView 的 JS 接口（仅对存活类生效） ----------------
# 保留存活类上的 @JavascriptInterface 方法名；废弃的旧 Web 壳桥（ShellBridge / ZeehoCastBridge）
# 已不再整体保活，原生代码对其静态方法的调用由 R8 自动追踪保留。
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
# 投屏服务由 Manifest 按名字拉起（foregroundServiceType=mediaProjection），显式保留。
-keep class io.github.lswlc33.zeehowebnext.cast.CastService { *; }

# ---------------- 2. 四大组件与入口类 ----------------
# AndroidManifest 里实际声明的 Activity/Service/Provider/Receiver 已由 AGP 自动生成的
# aapt_rules.txt 精确保留，不再用通配符保活未声明的废弃 Activity 或三方库组件。
# AppWidgetProvider 走跨进程 RemoteViews 与反射实例化，显式保留全部成员。
-keep class io.github.lswlc33.zeehowebnext.CouiMainActivity { <init>(); }
-keep class * extends android.appwidget.AppWidgetProvider { *; }

# app_process 按固定类名进入 root 监督器，不能改名或摇掉 main。
-keep class io.github.lswlc33.zeehowebnext.RootSupervisorDaemon { public static void main(java.lang.String[]); }

# ---------------- 3. RemoteViews 用到的资源 id 与布局 ----------------
# RemoteViews 是跨进程（桌面进程）反序列化的：宿主按资源 id 找 View 并 setText。
# 这些 id 都被 -shrinkResources 当作"可能没用到"删掉过（历史上踩过：布局里有、代码里没直接引用）。
# 保留 widget_* 相关 drawable/layout，避免"某个档位的背景变透明"这种静默问题。
-keep class io.github.lswlc33.zeehowebnext.WidgetProviders { *; }
-keep class io.github.lswlc33.zeehowebnext.BaseWidget { *; }

# ---------------- 4. androidTest 反射读取的成员 ----------------
# 验证 APK 现在也开 R8：androidTest 用 getDeclaredField/Method 按**源码名字**取这些成员，
# 改名的表现是测试直接 NoSuchFieldException，而不是编译失败。
-keepclassmembers class io.github.lswlc33.zeehowebnext.CouiRepository {
    <fields>;
}
-keepclassmembers class io.github.lswlc33.zeehowebnext.BackgroundProtection {
    <fields>;
    <methods>;
}
# 隔离验证包通过 Intent 显式拉起这两个探针并读它们的公开字段/方法。
-keep class io.github.lswlc33.zeehowebnext.CouiUiProbeActivity { *; }
-keep class io.github.lswlc33.zeehowebnext.CouiMaterialProbeActivity { *; }
