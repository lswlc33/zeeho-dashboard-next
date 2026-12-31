package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebView;

import java.util.Locale;

/**
 * 壳的导航策略：页面只允许停在面板根路径。
 *
 * 外部网页一律拦下（用户要求“跳到别的网页要跳回来”）；高德那类 intent:// / 地图 scheme
 * 是用户主动点的导航，交给系统 App 处理，失败再用 intent 自带的 browser_fallback_url 开浏览器。
 */
final class UrlPolicy {

    private UrlPolicy() {
    }

    /**
     * 是否是"面板自己的页面"。
     *
     * <p>2026-11-06：判定改成「任一已知面板站点 + 该站点根下的合法页面」，不再只认启动时那一个 host。
     * 原因：两个域名之间会互相 301（启用新域名时旧域名变跳转器，关掉时旧域名直接服务），
     * 只认同一个 host 会把跳转后的页面当外链拦掉，表现为白屏而不是失败提示。
     *
     * <p>放开的只有 host 维度；路径仍限定在根、index.html、vehicle-info.html。
     */
    static boolean isAllowedPage(String url, String baseUrl) {
        if (url == null) return false;
        try {
            Uri u = Uri.parse(url);
            if (!"https".equalsIgnoreCase(u.getScheme())) return false;
            // 面板站点自己：路径按该站点的 basePath 校验。
            if (PanelSites.isAllowedPage(u)) return true;
            // 已知正式站点不能掉进调试兼容分支绕过端口/编码路径检查。
            if (PanelSites.find(u.getHost()) != null) return false;
            // 向后兼容：baseUrl 可能是调试用的自定义地址（--debug base url），
            // 它不在 PanelSites 里，仍按"同 scheme/host/port + 该 base 下的合法页面"判定。
            // 正式版 baseUrl 一定命中上面那条，这里只是不让调试入口失效。
            Uri b = Uri.parse(baseUrl);
            if (!eq(u.getScheme(), b.getScheme())) return false;
            if (!eq(u.getHost(), b.getHost())) return false;
            if (port(u) != port(b)) return false;
            String bp = b.getPath() == null ? "/" : b.getPath();
            if (!bp.endsWith("/")) bp += "/";
            String p = u.getPath() == null ? "/" : u.getPath();
            return p.equals(bp)
                || p.equals(bp + "index.html")
                // 投屏资料页：车辆设置页的「投屏」入口会带 ?auto=1&vin=... 进来。
                // 它是壳自己的功能页，不能像外链一样被拦掉。
                || p.equals(bp + "vehicle-info.html")
                || p.equals(bp.substring(0, bp.length() - 1));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * shouldOverrideUrlLoading 的返回语义：true = 已消费，WebView 不要导航。
     */
    static boolean handleNavigation(Activity activity, WebView webView, String url, String baseUrl) {
        if (url == null) return true;
        if (url.startsWith("about:") || url.startsWith("data:")) return false;
        if (isAllowedPage(url, baseUrl)) return false;

        String scheme;
        try {
            scheme = Uri.parse(url).getScheme();
        } catch (Exception e) {
            return true;
        }
        if (scheme == null) return true;
        scheme = scheme.toLowerCase(Locale.US);
        switch (scheme) {
            case "intent":
                launchIntentUri(activity, url);
                return true;
            case "androidamap":
            case "iosamap":
            case "geo":
            case "mailto":
            case "tel":
                startExternal(activity, Uri.parse(url));
                return true;
            default:
                // http(s) 外链、javascript: 以及其它未知 scheme：留在面板
                return true;
        }
    }

    private static void launchIntentUri(Activity activity, String url) {
        try {
            Intent intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
            // 只放行"可浏览"的外部 intent：剥掉 component/selector，防止页面里被注入的
            // intent://#Intent;component=...;end 直接拉起任意导出组件（含带任意 data 的 VIEW）。
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            intent.setComponent(null);
            intent.setSelector(null);
            try {
                activity.startActivity(intent);
                return;
            } catch (ActivityNotFoundException e) {
                // 高德没装：intent 里带了 S.browser_fallback_url，用系统浏览器打开网页版
                String fallback = intent.getStringExtra("browser_fallback_url");
                if (fallback != null && !fallback.isEmpty()) {
                    startExternal(activity, Uri.parse(fallback));
                }
            }
        } catch (Exception ignored) {
            // 坏 intent 直接吞掉，页面保持不动
        }
    }

    private static void startExternal(Activity activity, Uri uri) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, uri);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        } catch (Exception ignored) {
            // 没有对应 App：保持页面不动
        }
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equalsIgnoreCase(b);
    }

    private static int port(Uri u) {
        if (u.getPort() >= 0) return u.getPort();
        return "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
    }
}
