package io.github.lswlc33.zeehowebnext;

import android.content.pm.PackageInfo;
import android.webkit.WebView;

/** 下载页面前只查系统选中的提供程序，不创建 WebView，也不按 Android 版本猜内核能力。 */
final class WebViewCompatibility {
    // 2026-11-06 基线由 Chromium/WebView 111 降到 102。
    // 原来 111 是被 CSS color-mix 顶上去的；现在网页给 color-mix 配了 @supports not
    // 静态兜底（public/styles.css 末尾），缺它只会让外观变素。剩下的必需项里最高的
    // 是 HTMLElement.inert，Chromium 102 / Safari 15.5 / Firefox 112。
    // 网页侧 index.html 的 capable() 是权威判据，这里只是下载前的省钱预检。
    static final int MIN_MAJOR = 102;
    enum State { SUPPORTED, TOO_OLD, UNAVAILABLE, UNKNOWN }

    /**
     * 版本号不代表 Chromium 主版本的厂商内核。
     *
     * <p>荣耀的 com.hihonor.webview 自报 `1.0.1.308` 这类自家编号，按「第一段=主版本」
     * 解析会得到 1，等于把好内核判成太旧。2026-11-07 用户反馈的劝离截图就是这个原因，
     * 网页闸门连跑都没跑到。这家不按规矩写版本号，所以不判新旧、静默放行，交给网页闸门
     * 做实际能力检测——那才是权威判据，真旧也只是停在劝离页。
     *
     * <p>新增同类厂商就在这里加一行；能解析出 Chromium 主版本的 OEM 内核不要加进来。
     */
    private static final String[] NON_CHROMIUM_VERSIONED = { "com.hihonor.webview", "com.huawei.webview" };

    static final class Result {
        final State state;
        final String packageName;
        final String versionName;
        final int major;

        Result(State state, String packageName, String versionName, int major) {
            this.state = state;
            this.packageName = packageName;
            this.versionName = versionName;
            this.major = major;
        }

        boolean supported() { return state == State.SUPPORTED; }

        /**
         * 供劝离遮罩显示的环境摘要——用户截图反馈时能直接看出是设备旧还是我们误判。
         * 版本号缺失就写「未知」，不要把空串渲染成空白。
         */
        String describe() {
            String name = packageName == null || packageName.isEmpty() ? "系统未提供内核标识" : packageName;
            String version = versionName == null || versionName.isEmpty() ? "未知" : versionName;
            return name + " " + version;
        }
    }

    private WebViewCompatibility() { }

    static Result inspect() {
        try {
            // minSdk=26：公开 API 返回当前提供程序；OEM 包名也有效，不能只认 Google 的包。
            PackageInfo provider = WebView.getCurrentWebViewPackage();
            if (provider == null) return unavailable();
            return evaluate(provider.packageName, provider.versionName);
        } catch (RuntimeException | LinkageError unavailable) {
            return new Result(State.UNKNOWN, "", "", -1);
        }
    }

    static Result unavailable() { return new Result(State.UNAVAILABLE, "", "", -1); }

    static Result evaluate(String packageName, String versionName) {
        String name = packageName == null ? "" : packageName;
        String version = versionName == null ? "" : versionName;
        int major = major(version);
        State state = major < 0 ? State.UNKNOWN : major < MIN_MAJOR ? State.TOO_OLD : State.SUPPORTED;
        // 厂商自编号的长度不可信：先算成 UNKNOWN，下载前不拦、不提示，由网页闸门实测。
        if (hasUnusableVersion(name)) state = State.UNKNOWN;
        return new Result(state, name, version, major);
    }

    /** 这家内核的版本号不是 Chromium 主版本，任何数值比较都没有意义。 */
    static boolean hasUnusableVersion(String packageName) {
        if (packageName == null) return false;
        for (String known : NON_CHROMIUM_VERSIONED) {
            if (known.equals(packageName)) return true;
        }
        return false;
    }

    /**
     * UNKNOWN（版本号格式不认识，例如带 '-beta' 后缀的 OEM 内核）是否直接劝离。
     *
     * <p>2026-11-06 改为放行：以前 UNKNOWN 一律 fail closed，等于把"我们解析不了这个
     * 版本号"当成"设备太旧"，会误伤装了好内核但版本串带后缀的用户。现在交给网页闸门
     * 做**实际能力检测**——它本来就更准，且不认识时也只是停在劝离页。
     * TOO_OLD 仍然直接拦：那是确定解析出来低于基线，没必要白下 794KB。
     */
    static boolean blocksDownload(Result result) {
        // null 不该出现（inspect 永远返回非 null）；真拿到了按"拦"处理，宁可少下载也不白跑。
        return result == null || result.state == State.TOO_OLD || result.state == State.UNAVAILABLE;
    }

    static int major(String version) {
        // 不用 versionCode，也不从任意文本里捞数字；未知格式不能误判成已兼容或“太旧”。
        if (version == null || !version.matches("[0-9]+(?:\\.[0-9]+)*")) return -1;
        int dot = version.indexOf('.');
        try {
            int value = Integer.parseInt(dot < 0 ? version : version.substring(0, dot));
            return value > 0 ? value : -1;
        } catch (NumberFormatException unknown) {
            return -1;
        }
    }
}
