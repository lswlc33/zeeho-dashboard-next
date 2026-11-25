package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Root 保活模块（Zeeho Dashboard Alive）的内嵌资源与安装检测。
 *
 * <p>该模块由面板「后台状态检查 → root 增强模式」导出到手机「下载/zeehodashboard/」，
 * 用户自行在 KernelSU / Magisk 管理器安装。本类只负责：
 * <ul>
 *   <li>把内嵌 zip 复制到下载目录；旧系统由用户选择本地 SAF 文档，不申请额外权限；</li>
 *   <li>检测模块是否在运行，供面板把「运行中」改判成「root 增强中」。</li>
 * </ul>
 *
 * <p>检测走**双通道、都不需要额外权限**：
 * <ol>
 *   <li>本应用自己的外部私有目录 {@code getExternalFilesDir(null)/zeeho_alive.json}
 *       —— 看门狗每次心跳写一份（带 at 时间戳），本进程可直接读自己的外部目录；</li>
 *   <li>系统属性 {@code zeeho.alive.active}（反射 SystemProperties，best-effort 兜底）。</li>
 * </ol>
 * 关键点：判定按**新鲜度**，不看「文件在不在」。模块被异常删除后由仍存活进程续写的旧标记，
 * 会在 {@link #FRESH_MS} 之后自然过期而判为未安装，不会长期误报。
 */
final class KeepaliveModule {

    private static final String TAG = "ZeehoWebNext";
    static final String ASSET = "zeeho_dashboard_alive.zip";
    static final String MARKER = "zeeho_alive.json";
    static final String DISPLAY_NAME = "zeeho_dashboard_alive.zip";
    static final String SUB_DIR = "zeehodashboard";

    /** 看门狗心跳 5 分钟一次；给两倍冗余，超过即视为已停止（模块被删/停用/重启后未恢复）。 */
    private static final long FRESH_MS = 10 * 60 * 1000L;

    private KeepaliveModule() { }

    /** 面板「root 增强模式」用于展示的文案与版本。 */
    static String info(Context context) {
        try {
            return new JSONObject()
                .put("asset", ASSET)
                .put("displayName", DISPLAY_NAME)
                .put("directory", Environment.DIRECTORY_DOWNLOADS + "/" + SUB_DIR + "/")
                .put("packageName", context.getPackageName())
                .put("selectionTimeoutMs", Build.VERSION.SDK_INT < 29 ? KeepaliveExport.SELECT_TIMEOUT_MS : 0L)
                .put("pollWaitBudgetMs", Build.VERSION.SDK_INT < 29 ? KeepaliveExport.POLL_WAIT_BUDGET_MS : 15_000L)
                .toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /**
     * 检测结果：installed（装了且仍在心跳）/ active（装了且门控放行）/ at（最近心跳毫秒）/ ver。
     *
     * <p>判定只认**心跳新鲜度**：模块被正常卸载时 uninstall.sh 会删标记、看门狗也会写 active=0；
     * 被异常删除（目录没了但进程还活着）时旧标记会再被续写几轮，但一旦进程死掉就停更，
     * 超过 {@link #FRESH_MS} 自然过期 → 判为未安装。所以「装没装」这个结论不会永久粘住。
     */
    static JSONObject detect(Context context) {
        JSONObject out = new JSONObject();
        boolean installed = false, active = false;
        long at = 0;
        String ver = "";
        try {
            File marker = markerFile(context);
            if (marker != null && marker.isFile()) {
                String text = readAll(marker);
                JSONObject j = new JSONObject(text);
                at = j.optLong("at", 0L) * 1000L;                 // 看门狗写的是 epoch 秒
                long age = System.currentTimeMillis() - at;
                if (at > 0 && age >= 0 && age < FRESH_MS) {
                    installed = true;
                    active = j.optInt("active", 0) == 1;
                    ver = j.optString("vn", "");
                    if (ver.isEmpty()) ver = j.optString("ver", "");
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "keepalive marker read failed", e);
        }
        if (!installed && "io.github.lswlc33.zeehowebnext".equals(context.getPackageName())) {
            // 文件通道不可用时用属性兜底（部分 ROM 上属性对普通应用不可见，失败即未装）。
            //
            // ⚠️ **属性通道同样要验新鲜度**（2026-11-04 审查）：watchdog 每 5 分钟写一次
            // `zeeho.alive.at`，文件标记过期就说明它已经停了。以前这里只看 active="1"、
            // 把 at 解析出来却不判年龄，反而**覆盖掉**文件分支刚得出的"过期"结论——
            // watchdog 被系统杀掉、属性还留着 1 时，面板会一直显示"root 增强中"，
            // 而实际上保活早就没在跑（用户以为有保活、后台却被杀，是最坏的误导）。
            String prop = systemProperty("zeeho.alive.active");
            long propAt = 0;
            String propAtText = systemProperty("zeeho.alive.at");
            if (propAtText != null) {
                try { propAt = Long.parseLong(propAtText.trim()) * 1000L; } catch (NumberFormatException ignored) { }
            }
            long propAge = System.currentTimeMillis() - propAt;
            if (prop != null && "1".equals(prop.trim()) && propAt > 0 && propAge >= 0 && propAge < FRESH_MS) {
                installed = true;
                at = propAt;
                active = true;
            }
        }
        try {
            out.put("installed", installed).put("active", active).put("at", at).put("ver", ver);
            // 包名不一致时的如实诊断：内嵌模块脚本里的 PKG 是写死的（io.github.lswlc33.zeehowebnext），
            // 而本工程的 applicationId 是 io.github.lswlc33.zeehocoui。两边不一致时看门狗
            // 既不会给本应用打豁免、也不会拉起 MonitorService，标记文件也写到另一个包目录，
            // 于是这里永远判"未安装"。**不伪造运行状态**，把原因交给界面解释。
            String pkg = context.getPackageName();
            out.put("packageName", pkg)
                .put("pkgSupported", "io.github.lswlc33.zeehowebnext".equals(pkg)
                    || "io.github.lswlc33.zeehowebnext.debug".equals(pkg));
        } catch (Exception ignored) { }
        return out;
    }

    /**
     * 把内嵌 zip 写到「下载/zeehodashboard/」。现代系统走 MediaStore 待发布事务（免权限）；
     * 旧系统（26–28）让用户通过 SAF 选择本地文档，不索要广泛存储权限。
     */
    static String save(Context context) throws IOException {
        byte[] bytes;
        try (InputStream in = context.getAssets().open(ASSET)) {
            bytes = readAll(in);
        } catch (Exception e) {
            throw new IOException("keepalive_asset_missing");
        }
        if (bytes.length == 0) throw new IOException("keepalive_asset_empty");
        if (Build.VERSION.SDK_INT >= 29) return downloads(context, bytes);
        if (!(context instanceof Activity)) throw new IOException("keepalive_activity_required");
        return KeepaliveExport.save((Activity) context, bytes);
    }

    private static String downloads(Context app, byte[] bytes) throws IOException {
        ContentResolver resolver = app.getContentResolver();
        Uri uri = null; boolean published = false;
        // 先删掉上一次导出的同名条目：MediaStore 遇到重名会自动改名成「xxx (1).zip」，
        // 用户重复点导出就会堆一串副本，管理器里也分不清该装哪个。删的只可能是本应用自己写的。
        try {
            resolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                MediaStore.MediaColumns.DISPLAY_NAME + "=?" + " AND " + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                new String[] { DISPLAY_NAME, Environment.DIRECTORY_DOWNLOADS + "/" + SUB_DIR + "/" });
        } catch (Exception ignored) { }
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, DISPLAY_NAME);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + SUB_DIR + "/");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("keepalive_create_failed");
            try (OutputStream os = resolver.openOutputStream(uri)) {
                if (os == null) throw new IOException("keepalive_open_failed");
                os.write(bytes);
            }
            ContentValues publish = new ContentValues();
            publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(uri, publish, null, null) != 1) throw new IOException("keepalive_publish_failed");
            published = true;
            return receipt(uri, bytes.length, "mediaStore");
        } catch (Exception e) {
            throw new IOException(e.getMessage() != null && e.getMessage().startsWith("keepalive_")
                ? e.getMessage() : "keepalive_write_failed");
        } finally {
            if (!published && uri != null) {
                try { resolver.delete(uri, null, null); } catch (Exception ignored) { }
            }
        }
    }

    private static String receipt(Uri uri, int bytes, String destination) throws IOException {
        try {
            return new JSONObject().put("ok", true).put("filename", DISPLAY_NAME)
                .put("bytes", bytes).put("directory", Environment.DIRECTORY_DOWNLOADS + "/" + SUB_DIR + "/")
                .put("destination", destination).put("uri", uri.toString()).toString();
        } catch (Exception e) {
            throw new IOException("keepalive_receipt_failed");
        }
    }

    private static File markerFile(Context context) {
        File dir = context.getExternalFilesDir(null);
        return dir == null ? null : new File(dir, MARKER);
    }

    private static String systemProperty(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object value = sp.getMethod("get", String.class).invoke(null, key);
            return value == null ? null : value.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static String readAll(File file) throws IOException {
        try (InputStream in = new java.io.FileInputStream(file)) {
            return new String(readAll(in), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = in.read(chunk)) > 0) buffer.write(chunk, 0, n);
        return buffer.toByteArray();
    }
}