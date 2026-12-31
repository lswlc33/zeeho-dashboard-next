package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** API 26–28 固定保活资产的本地 SAF 导出；与图片/日志选择器的请求区间隔离。 */
public final class KeepaliveExport {
    public static final int REQUEST_EXPORT = 0x4B10;
    private static final int LAST_REQUEST_EXPORT = 0x4BFF;
    public static final long SELECT_TIMEOUT_MS = 120_000L;
    /** 轮询必须覆盖选择期；这是最低等待预算，不是 provider 写入的硬超时。 */
    public static final long POLL_WAIT_BUDGET_MS = SELECT_TIMEOUT_MS + 5_000L;
    private static final Object LOCK = new Object();
    private static int nextRequestCode = REQUEST_EXPORT;
    private static volatile Selection selection;

    private KeepaliveExport() { }

    private static final class Selection {
        final Activity activity;
        final int code;
        final CompletableFuture<Uri> result = new CompletableFuture<>();
        Selection(Activity activity, int code) { this.activity = activity; this.code = code; }
    }

    /** 仅 KeepaliveModule 的 worker 调用：固定资产已冻结，绝不接网页路径或字节。 */
    static String save(Activity activity, byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0 || bytes.length > 1024 * 1024)
            throw new IOException("keepalive_asset_invalid");
        final Selection pending;
        synchronized (LOCK) {
            if (selection != null) throw new IOException("keepalive_export_busy");
            if (nextRequestCode > LAST_REQUEST_EXPORT) throw new IOException("keepalive_picker_unavailable");
            pending = new Selection(activity, nextRequestCode++);
            selection = pending;
        }
        Context application = activity.getApplicationContext();
        Context app = application == null ? activity : application;
        try {
            activity.runOnUiThread(() -> {
                try {
                    if (pending.result.isDone()) return;
                    if (activity.isFinishing() || activity.isDestroyed()) throw new IOException("keepalive_activity_required");
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/zip").putExtra(Intent.EXTRA_TITLE, KeepaliveModule.DISPLAY_NAME)
                        .putExtra(Intent.EXTRA_LOCAL_ONLY, true).putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                            Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2Fzeehodashboard"));
                    activity.startActivityForResult(intent, pending.code);
                } catch (Exception failure) { pending.result.completeExceptionally(safeError(failure, "keepalive_picker_failed")); }
            });
            Uri uri;
            try { uri = pending.result.get(SELECT_TIMEOUT_MS, TimeUnit.MILLISECONDS); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt(); throw new IOException("keepalive_interrupted");
            } catch (TimeoutException timeout) { throw new IOException("keepalive_picker_timeout"); }
            catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                throw cause instanceof IOException ? (IOException) cause : new IOException("keepalive_picker_failed");
            }
            if (uri == null) throw new IOException("keepalive_cancelled");
            if (!localDocument(app, uri)) throw new IOException("keepalive_invalid_destination");
            try {
                OutputStream stream = app.getContentResolver().openOutputStream(uri, "wt");
                if (stream == null) throw new IOException("keepalive_open_failed");
                try (OutputStream out = stream) { out.write(bytes); out.flush(); }
                // 用户可能改名/改目录：不能用默认 Downloads 路径冒充实际保存结果。
                return new JSONObject().put("ok", true).put("filename", KeepaliveModule.DISPLAY_NAME)
                    .put("bytes", bytes.length).put("destination", "saf").put("uri", uri.toString())
                    .put("directory", app.getString(R.string.keepalive_selected_directory))
                    .put("userSelected", true).put("published", true).toString();
            } catch (Exception failure) {
                try { DocumentsContract.deleteDocument(app.getContentResolver(), uri); } catch (Exception ignored) { }
                throw safeError(failure, "keepalive_write_failed");
            }
        } finally {
            pending.result.completeExceptionally(new IOException("keepalive_picker_timeout"));
            synchronized (LOCK) { if (selection == pending) selection = null; }
        }
    }

    private static boolean localDocument(Context app, Uri uri) {
        try {
            return "content".equals(uri.getScheme()) && DocumentsContract.isDocumentUri(app, uri)
                && ("com.android.externalstorage.documents".equals(uri.getAuthority())
                    || "com.android.providers.downloads.documents".equals(uri.getAuthority()));
        } catch (RuntimeException ignored) { return false; }
    }

    /** 吞掉保留区内的旧结果，但旧请求码永远不能授权新导出。 */
    public static boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode < REQUEST_EXPORT || requestCode > LAST_REQUEST_EXPORT) return false;
        Selection pending = selection;
        if (pending != null && pending.code == requestCode)
            pending.result.complete(resultCode == Activity.RESULT_OK && data != null ? data.getData() : null);
        return true;
    }

    /** 只结束尚待选择的请求；已确认目标的写入继续如实回执。 */
    public static void onActivityDestroyed(Activity activity) {
        Selection pending = selection;
        if (pending != null && pending.activity == activity && !pending.result.isDone())
            pending.result.completeExceptionally(new IOException("keepalive_activity_required"));
    }

    private static IOException safeError(Exception failure, String fallback) {
        String text = failure.getMessage();
        return new IOException(text != null && text.matches("keepalive_[a-z_]{1,40}") ? text : fallback);
    }
}
