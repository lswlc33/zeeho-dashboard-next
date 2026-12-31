package io.github.lswlc33.zeehowebnext;

import org.json.JSONObject;

/**
 * 应用级线路设置：只换后续下载使用的源，不搬账号库、不改变 WebView 的逻辑 origin。
 *
 * 为什么切换是瞬时的（2026-11-07 用户要求）：线路只决定**下一次**面板更新与 APK 更新从哪下载，
 * 当前快照和正在显示的页面都不受影响，所以这里只写一个偏好键就结束，不再预下载整套资源、
 * 也不再重载主文档。历史实现要先下 version.json + index.html + mock.json 再原子替换快照才敢提交，
 * 而两条线路发布的是同一份 build（实测 CF 与 GitHub 的 version.json 完全一致），国内镜像上重下
 * 3MB 首页动辄几十秒到一分钟，纯属白等。
 *
 * poll/cancel 仍按原协议保留：网页端按 ABI 探测这些方法，老壳也还在用同一套轮询。新实现没有
 * 后台事务，所以 begin 永远同步返回 done，poll/cancel 不会再拿到有效票据。
 */
final class PanelLine {
    private final MainActivity activity;

    PanelLine(MainActivity activity) { this.activity = activity; }

    String info() {
        JSONObject info = new JSONObject();
        try {
            WebCache cache = activity.panelLineCache();
            WebCache.Snapshot snapshot = cache == null ? null : cache.active();
            // busy 恒为 false：切换不再产生后台事务；字段保留只为网页按原格式解析。
            // chosen：用户是否显式选过线路。网页只在首次（没选过）弹一次选择页，
            // 之后每次手动检查直接用已保存的线路，不再反复打断。
            info.put("version", 1).put("line", WebCache.panelLine(activity))
                .put("logicalOrigin", WebCache.LOGICAL_ORIGIN).put("busy", false)
                .put("chosen", WebCache.panelLineChosen(activity))
                .put("actualSource", snapshot == null ? "" : snapshot.actualSource);
        } catch (Exception ignored) { }
        return info.toString();
    }

    synchronized String begin(String json) {
        if (json == null || json.length() > 2048) return failure("bad_request");
        String line, id;
        try {
            JSONObject request = new JSONObject(json);
            if (!(request.opt("line") instanceof String) || !(request.opt("navigationId") instanceof String)) return failure("bad_request");
            line = request.optString("line", ""); id = request.optString("navigationId", "");
        } catch (Exception invalid) { return failure("bad_request"); }
        if (!("github".equals(line) || "cf".equals(line))) return failure("bad_line");
        WebCache.Navigation navigation = activity.panelLineNavigation();
        WebCache cache = activity.panelLineCache();
        String previous = WebCache.panelLine(activity);
        // 导航身份仍要校验：过期文档不能替用户改线路（页面重开后旧界面还在轮询）。
        if (cache == null || navigation == null || !navigation.id.equals(id)
            || !activity.panelLineDocumentCurrent(navigation)) return failure("stale_navigation");
        // 选中当前线路也要写偏好键：否则默认值（github）永远不落盘，
        // 网页会一直认为「还没选过」，每次检查都再弹一次选择页。
        String error = cache.switchLine(line);
        if (!error.isEmpty()) return failure(error);
        // 线路换了，上一线路的更新检查/公告结果全部作废；必须在主线程收尾。
        if (!line.equals(previous)) activity.postPanelLine(activity::refreshReleaseLine);
        return ok();
    }

    String poll(String ticket) { return failure("unknown_ticket"); }

    boolean cancel(String ticket) { return false; }

    /** 没有进行中的事务，离开页面无需撤销任何东西。 */
    synchronized void leaving() { }

    /** 不再重载主文档，也就没有"新文档 ready 才算成功"这一步。 */
    synchronized void ready(WebCache.Navigation navigation) { }

    synchronized boolean failed(WebCache.Navigation navigation) { return false; }

    /** 没有可保留的回退事务：原生重试按钮直接走通用重载，不占这一条。 */
    synchronized boolean retryRollbackCaptured() { return false; }

    private static String ok() {
        try {
            return new JSONObject().put("ticket", "").put("done", true).put("ok", true)
                .put("error", "").put("phase", "done").toString();
        } catch (Exception ignored) { return "{\"ticket\":\"\",\"done\":true,\"ok\":true,\"error\":\"\"}"; }
    }

    private static String failure(String error) {
        try { return new JSONObject().put("ticket", "").put("done", true).put("ok", false).put("error", error).toString(); }
        catch (Exception ignored) { return "{\"ticket\":\"\",\"done\":true,\"ok\":false,\"error\":\"bad_request\"}"; }
    }
}
