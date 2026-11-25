package io.github.lswlc33.zeehowebnext;

import android.net.Uri;

/** 面板站点白名单；这里只判断导航归属，不代表两个域名同源或可互借原生权限。 */
public final class PanelSites {

    private PanelSites() {
    }

    /**
     * 面板认可的 host（小写）。路径部分各自带前缀，见 {@link #paths()}。
     *
     * <p>注意 GitHub Pages 是「一个域名承载多个项目」的形态：面板的根其实是
     * {@code /zeeho-3d-models/}，不是 {@code /}。而独立域名是把面板挂在根上的。
     * 所以两个站点的 basePath 不同，必须分别记录。
     */
    private static final Site[] SITES = {
            new Site("lswlc33.github.io", "/zeeho-3d-models/"),
            new Site("zhb.xn--fiqz59cpva341l.top", "/"),
    };

    /** 一个面板站点：host + 路径前缀。 */
    static final class Site {
        final String host;
        /** 永远以 "/" 结尾。 */
        final String basePath;

        Site(String host, String basePath) {
            this.host = host;
            this.basePath = basePath.endsWith("/") ? basePath : basePath + "/";
        }
    }

    public static Site[] sites() {
        return SITES.clone();
    }

    /**
     * 按 host 找站点。找不到返回 null（= 不是面板的域名）。
     *
     * <p>只比 host，不比 path：调用方拿到的 Site 里带着该站点自己的 basePath，
     * 后续再做路径判断。这样 {@code github.io} 下别的项目不会被误认。
     */
    public static Site find(String host) {
        if (host == null) return null;
        String h = host.toLowerCase(java.util.Locale.ROOT);
        for (Site site : SITES) {
            if (site.host.equals(h)) return site;
        }
        return null;
    }

    /**
     * 这个 URL 是否指向**任意一个**面板站点（host 命中 + scheme 是 https + 路径在该站点根下）。
     *
     * <p>用于"跳转目标是不是自己人"的判断：旧域名 301 到新域名、或新域名 301 回旧域名，
     * 都应该被当成站内跳转放行。
     */
    public static boolean isPanelUrl(Uri u) {
        if (u == null) return false;
        if (!"https".equalsIgnoreCase(u.getScheme()) || (u.getPort() != -1 && u.getPort() != 443)) return false;
        // 解码路径可能把 %2f/../ 伪装成合法页面；权限入口只认原样、无用户信息的 URL。
        try {
            java.net.URI raw = new java.net.URI(u.toString());
            if (raw.getRawUserInfo() != null || !java.util.Objects.equals(raw.getPath(), raw.getRawPath())) return false;
        } catch (java.net.URISyntaxException invalid) { return false; }
        String path = u.getPath() == null ? "/" : u.getPath();
        for (String part : path.split("/", -1)) if (".".equals(part) || "..".equals(part)) return false;
        Site site = find(u.getHost());
        if (site == null) return false;
        String p = u.getPath() == null ? "/" : u.getPath();
        return p.startsWith(site.basePath) || p.equals(site.basePath.substring(0, site.basePath.length() - 1));
    }

    /** 该站点自己"可以停留的页面"路径集合（根、index.html、vehicle-info.html）。 */
    public static boolean isAllowedPage(Uri u) {
        if (!isPanelUrl(u)) return false;
        Site site = find(u.getHost());
        String p = u.getPath() == null ? "/" : u.getPath();
        String bp = site.basePath;
        return p.equals(bp)
                || p.equals(bp + "index.html")
                || p.equals(bp + "vehicle-info.html")
                || p.equals(bp.substring(0, bp.length() - 1));
    }
}
