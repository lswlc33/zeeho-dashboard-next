# R8 规则（2026-10-24 开启代码压缩时加的）
#
# 工程虽是纯 Java，仍有 JS 桥与小组件反射构造。
# 以下保留约束防止 R8 后入口静默失效，不能因语言类型就省掉。

# ---------------- 1. WebView 的 JS 接口必须保留名字 ----------------
# @JavascriptInterface 标注的方法会被 WebView 按**方法名字符串**调用（页面里 `ZeehoShell.xxx()`）。
# R8 改名后，页面调用会变成 undefined，而且不报错——典型的静默失效。
# （AGP 的默认规则已含 @JavascriptInterface 保留，这里显式再写一遍，别依赖默认规则。）
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class io.github.lswlc33.zeehowebnext.ShellBridge { *; }
# 投屏桥同理：页面调 window.ZeehoCast.<方法>()，方法名被摇掉就是"点了没反应"。
-keep class io.github.lswlc33.zeehowebnext.cast.ZeehoCastBridge { *; }
# 投屏服务由 Manifest 按名字拉起（foregroundServiceType=mediaProjection）；上面的
# "-keep class * extends android.app.Service" 已经覆盖，这里显式写一遍防以后规则被精简。
-keep class io.github.lswlc33.zeehowebnext.cast.CastService { *; }

# ---------------- 2. 四大组件与入口类 ----------------
# AndroidManifest 里声明的类（Activity/Service/Provider/Receiver）由系统按名字实例化，
# R8 会保留它们，但 AppWidgetProvider 的子类是通过 <receiver android:name> 反射实例化的，
# 且 RemoteViews 走跨进程，保险起见全部保留。
-keep class * extends android.app.Activity
-keep class * extends android.app.Service
-keep class * extends android.content.BroadcastReceiver
-keep class * extends android.content.ContentProvider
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
