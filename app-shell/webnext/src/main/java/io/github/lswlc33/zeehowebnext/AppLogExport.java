package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** 固定 TXT 导出；现代系统用 Downloads 的待发布事务，旧系统只走用户确认的 SAF，不申请存储权限。 */
public final class AppLogExport {
    public static final int REQUEST_EXPORT = 0x4A10;
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static final AtomicLong LAST_NAME_AT = new AtomicLong();
    private static volatile Selection selection;
    private static final long SELECT_TIMEOUT_MS = 120_000L;

    private AppLogExport() { }

    private static final class Selection {
        final CompletableFuture<Uri> result = new CompletableFuture<>();
        volatile boolean launched;
    }

    /** LocalStorageJobs 的后台线程调用；只接受 Context，不给页面任何 filename/path 参数。 */
    public static String export(Context context) throws IOException {
        if (context == null) throw new IOException("export_unavailable");
        Selection pendingSelection = selection;
        if (pendingSelection != null && !pendingSelection.result.isDone()) throw new IOException("export_busy");
        if (!BUSY.compareAndSet(false, true)) throw new IOException("export_busy");
        try {
            Context appContext = context.getApplicationContext();
            Context app = appContext == null ? context : appContext;
            String text;
            try { text = AppLog.exportText(app); }
            catch (Exception failure) { throw new IOException("export_snapshot_failed"); }
            // exportText 在日志串行线程再做一次 whitelist/redaction；外部 provider 从未拿到原始正文。
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            String filename = filename();
            if (Build.VERSION.SDK_INT >= 29) return downloads(app, filename, bytes);
            if (!(context instanceof Activity)) throw new IOException("export_activity_required");
            return document((Activity) context, filename, bytes);
        } finally { BUSY.set(false); }
    }

    static String exportMeterSamples(Context context, String text) throws IOException {
        MeterSampleLog.validate(text);
        if (!BUSY.compareAndSet(false, true)) throw new IOException("export_busy");
        try {
            String name = "ae5i-samples-" + filename();
            byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
            if (Build.VERSION.SDK_INT >= 29) return downloads(context.getApplicationContext(), name, bytes);
            if (!(context instanceof Activity)) throw new IOException("export_activity_required");
            return document((Activity) context, name, bytes);
        } finally { BUSY.set(false); }
    }

    private static String filename() {
        long now = System.currentTimeMillis();
        long at = LAST_NAME_AT.updateAndGet(previous -> Math.max(now, previous + 1));
        return new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date(at)) + ".txt";
    }

    private static String downloads(Context app, String filename, byte[] bytes) throws IOException {
        ContentResolver resolver = app.getContentResolver();
        Uri uri = null; boolean published = false;
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/zeehodashboard/");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("export_create_failed");
            // close 的异常也是失败；必须先关闭成功，再解除 IS_PENDING，不能提前给页面成功回执。
            write(resolver, uri, bytes);
            ContentValues publish = new ContentValues(); publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(uri, publish, null, null) != 1) throw new IOException("export_publish_failed");
            published = true;
            return receipt(uri, filename, bytes.length, "mediaStore", Environment.DIRECTORY_DOWNLOADS + "/zeehodashboard/", false);
        } catch (Exception failure) {
            throw error(failure, "export_write_failed");
        } finally {
            if (!published && uri != null) {
                try { resolver.delete(uri, null, null); }
                catch (Exception ignored) { /* 仍带 IS_PENDING，不把未完成文件发布成成功产物。 */ }
            }
        }
    }

    private static String document(Activity activity, String filename, byte[] bytes) throws IOException {
        Selection pending = new Selection(); selection = pending;
        try {
            activity.runOnUiThread(() -> {
                try {
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/plain").putExtra(Intent.EXTRA_TITLE, filename);
                    // provider 可以忽略初始位置；旧系统的最终目录由用户选择，回执不能冒称固定 Downloads。
                    if (Build.VERSION.SDK_INT >= 26) intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                        Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2Fzeehodashboard"));
                    pending.launched = true;
                    activity.startActivityForResult(intent, REQUEST_EXPORT);
                } catch (Throwable failure) { pending.result.completeExceptionally(new IOException("export_picker_failed")); }
            });
            Uri uri;
            try { uri = pending.result.get(SELECT_TIMEOUT_MS, TimeUnit.MILLISECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("export_interrupted"); }
            catch (TimeoutException timeout) { throw new IOException("export_picker_timeout"); }
            catch (ExecutionException failure) { throw new IOException("export_picker_failed"); }
            if (uri == null) throw new IOException("export_cancelled");
            if (!"content".equalsIgnoreCase(uri.getScheme())) throw new IOException("export_invalid_destination");
            try {
                write(activity.getContentResolver(), uri, bytes);
                return receipt(uri, filename, bytes.length, "saf", selectedDirectory(uri), true);
            } catch (Exception failure) {
                // 用户新建的文档未写完；仅删除这次系统回调给出的目标，不接受网页提供的任意 URI。
                try { DocumentsContract.deleteDocument(activity.getContentResolver(), uri); }
                catch (Exception ignored) { }
                throw error(failure, "export_write_failed");
            }
        } finally { if (!pending.launched || pending.result.isDone()) { if (selection == pending) selection = null; } }
    }

    /** MainActivity 唯一接入点；只消费自己的 requestCode，取消也会结束 ticket。 */
    public static boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_EXPORT) return false;
        Selection pending = selection;
        if (pending != null) {
            pending.result.complete(resultCode == Activity.RESULT_OK && data != null ? data.getData() : null);
            if (!BUSY.get() && selection == pending) selection = null;
        }
        return true;
    }

    private static void write(ContentResolver resolver, Uri uri, byte[] bytes) throws IOException {
        OutputStream stream = resolver.openOutputStream(uri, "wt");
        if (stream == null) throw new IOException("export_open_failed");
        try (OutputStream out = stream) { out.write(bytes); out.flush(); }
    }

    private static String selectedDirectory(Uri uri) {
        try {
            String id = DocumentsContract.getDocumentId(uri); int slash = id.lastIndexOf('/');
            if (slash >= 0) return AppLog.sanitize(id.substring(0, slash));
        } catch (Exception ignored) { }
        return "用户选择的位置";
    }

    private static String receipt(Uri uri, String filename, int bytes, String destination, String directory, boolean userSelected) throws Exception {
        return new JSONObject().put("uri", uri.toString()).put("filename", filename).put("bytes", bytes)
            .put("mime", "text/plain").put("destination", destination).put("directory", directory)
            .put("path", userSelected ? "" : directory + filename).put("userSelected", userSelected).put("published", true).toString();
    }

    private static IOException error(Exception failure, String fallback) {
        String message = failure.getMessage();
        return new IOException(message != null && message.matches("export_[a-z_]{1,32}") ? message : fallback);
    }
}
