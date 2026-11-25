package io.github.lswlc33.zeehowebnext;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.io.StringReader;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** 只保存用户明确提交的有界图片；没有 URL、任意路径、网络或广泛存储权限入口。 */
public final class ImageExport {
    public static final int VERSION = 1;
    public static final int REQUEST_EXPORT = 0x4A11;
    private static final int LAST_REQUEST_EXPORT = 0x4AFF;
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    public static final int MAX_WIDTH = 4096;
    public static final int MAX_HEIGHT = 4096;
    public static final long MAX_PIXELS = 16L * 1024 * 1024;
    public static final int MAX_JSON_CHARS = ((MAX_BYTES + 2) / 3) * 4 + 4096;
    private static final long SELECT_TIMEOUT_MS = 120_000L;
    private static final long RECEIPT_TTL_MS = 120_000L;
    private static final int RECEIPT_LIMIT = 8;
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static final Object LOCK = new Object();
    private static final Map<String, Receipt> RECEIPTS = new LinkedHashMap<>();
    private static int nextRequestCode = REQUEST_EXPORT;
    private static volatile Selection selection;

    private ImageExport() { }

    private static final class Selection {
        final Activity activity;
        final int requestCode;
        final CompletableFuture<Uri> result = new CompletableFuture<>();
        Selection(Activity activity, int requestCode) {
            this.activity = activity; this.requestCode = requestCode;
        }
    }

    private static final class Receipt {
        final String identity, json;
        final long at = System.currentTimeMillis();
        Receipt(String identity, String json) { this.identity = identity; this.json = json; }
    }

    static final class Image {
        String requestId, vin, filename, mime, base64;
        int version, width, height, byteLength;
        byte[] bytes;
    }

    /** 新壳返回资源文案和固定协议上限；旧网页/旧壳不靠猜测调用保存。 */
    public static String info(Context context) {
        try {
            JSONObject labels = new JSONObject()
                .put("save", context.getString(R.string.image_export_save))
                .put("saving", context.getString(R.string.image_export_saving))
                .put("saved", context.getString(R.string.image_export_saved))
                .put("cancelled", context.getString(R.string.image_export_cancelled))
                .put("failed", context.getString(R.string.image_export_failed))
                .put("invalid", context.getString(R.string.image_export_invalid))
                .put("stale", context.getString(R.string.image_export_stale))
                .put("busy", context.getString(R.string.image_export_busy))
                .put("unknown", context.getString(R.string.image_export_unknown))
                .put("check", context.getString(R.string.image_export_check))
                .put("upgrade", context.getString(R.string.image_export_upgrade))
                .put("localOnly", context.getString(R.string.image_export_local_only));
            return new JSONObject().put("version", VERSION).put("maxBytes", MAX_BYTES)
                .put("maxWidth", MAX_WIDTH).put("maxHeight", MAX_HEIGHT).put("maxPixels", MAX_PIXELS)
                .put("labels", labels).toString();
        } catch (Exception ignored) { return "{}"; }
    }

    /** LocalStorageJobs 的独立有界 worker 调用；captured 必须在接受桥请求时冻结。 */
    static String save(Context context, String json, NativeStore.Session captured) throws IOException {
        if (context == null) throw new IOException("image_export_unavailable");
        Context application = context.getApplicationContext();
        Context app = application == null ? context : application;
        Image image = parse(json);
        String identity = identity(image);
        synchronized (LOCK) {
            pruneReceipts();
            Receipt prior = RECEIPTS.get(image.requestId);
            if (prior != null) {
                if (!prior.identity.equals(identity)) throw new IOException("image_export_request_conflict");
                return prior.json; // 同一次点击重复入队不能生成第二个文件，也不把已保存改报取消。
            }
            if (!BUSY.compareAndSet(false, true)) throw new IOException("image_export_busy");
        }
        try {
            // 解码校验和排队期间可能切车；只在真正 dispatch 前核对一次，之后保存冻结字节。
            synchronized (NativeStore.LOCK) {
                if (captured == null || !image.vin.equals(captured.vin) || !NativeStore.sameVehicle(app, captured))
                    throw new IOException("image_export_stale");
            }
            String result;
            if (Build.VERSION.SDK_INT >= 29) result = downloads(app, image);
            else if (context instanceof Activity) result = document((Activity) context, app, image, captured);
            else throw new IOException("image_export_activity_required");
            synchronized (LOCK) {
                RECEIPTS.put(image.requestId, new Receipt(identity, result));
                pruneReceipts();
            }
            return result;
        } finally {
            image.bytes = null; image.base64 = null;
            BUSY.set(false);
        }
    }

    /** 严格流式读取固定 primitive 字段，先拒绝嵌套/重复字段，不让 JSONObject 递归解大载荷。 */
    static Image parse(String json) throws IOException {
        if (json == null || json.length() == 0 || json.length() > MAX_JSON_CHARS)
            throw new IOException("image_export_too_large");
        Image image = new Image(); Set<String> seen = new HashSet<>();
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.setLenient(false);
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                if (!seen.add(key)) throw new IOException("image_export_invalid_payload");
                switch (key) {
                    case "v": image.version = integer(reader); break;
                    case "requestId": image.requestId = text(reader); break;
                    case "vin": image.vin = text(reader); break;
                    case "filename": image.filename = text(reader); break;
                    case "mime": image.mime = text(reader); break;
                    case "width": image.width = integer(reader); break;
                    case "height": image.height = integer(reader); break;
                    case "byteLength": image.byteLength = integer(reader); break;
                    case "dataBase64": image.base64 = text(reader); break;
                    default: throw new IOException("image_export_invalid_payload");
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT || seen.size() != 9 || image.version != VERSION)
                throw new IOException("image_export_invalid_payload");
        } catch (IOException failure) { throw safeError(failure, "image_export_invalid_payload"); }
        catch (RuntimeException failure) { throw new IOException("image_export_invalid_payload"); }
        if (image.requestId == null || !image.requestId.matches("[A-Za-z0-9_-]{1,96}")
            || image.vin == null || !image.vin.matches("[A-Za-z0-9_-]{1,64}"))
            throw new IOException("image_export_invalid_payload");
        if (!("image/jpeg".equals(image.mime) || "image/png".equals(image.mime)))
            throw new IOException("image_export_invalid_mime");
        if (image.width < 1 || image.width > MAX_WIDTH || image.height < 1 || image.height > MAX_HEIGHT
            || (long) image.width * image.height > MAX_PIXELS)
            throw new IOException("image_export_invalid_dimensions");
        image.filename = filename(image.filename, image.mime);
        image.bytes = decode(image.base64, image.byteLength);
        image.base64 = null;
        checkImage(image);
        return image;
    }

    private static String text(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.STRING) throw new IOException("image_export_invalid_payload");
        return reader.nextString();
    }

    private static int integer(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.NUMBER) throw new IOException("image_export_invalid_payload");
        String number = reader.nextString();
        if (!number.matches("[0-9]{1,10}")) throw new IOException("image_export_invalid_payload");
        try { return Integer.parseInt(number); }
        catch (NumberFormatException failure) { throw new IOException("image_export_invalid_payload"); }
    }

    static String filename(String input, String mime) throws IOException {
        if (input == null || input.length() == 0 || input.length() > 128
            || input.indexOf('/') >= 0 || input.indexOf('\\') >= 0 || input.indexOf(':') >= 0
            || input.chars().anyMatch(ch -> ch < 32 || ch == 127))
            throw new IOException("image_export_invalid_filename");
        String name = input.replaceFirst("(?i)\\.(?:jpe?g|png)$", "")
            .replaceAll("[^\\p{L}\\p{N}_ .-]", "_")
            .replaceAll("^[ .]+|[ .]+$", "");
        if (name.isEmpty()) throw new IOException("image_export_invalid_filename");
        if (name.length() > 80) name = name.substring(0, 80);
        return name + ("image/png".equals(mime) ? ".png" : ".jpg");
    }

    /** 标准有 padding 的 Base64；不接 data URL、空白、URL-safe 或非零尾部填充位。 */
    private static byte[] decode(String text, int expected) throws IOException {
        if (expected < 1 || expected > MAX_BYTES || text == null || text.length() < 4
            || text.length() > ((MAX_BYTES + 2) / 3) * 4 || text.length() % 4 != 0)
            throw new IOException("image_export_too_large");
        int padding = text.endsWith("==") ? 2 : text.endsWith("=") ? 1 : 0;
        int dataLength = text.length() - padding;
        for (int i = 0; i < dataLength; i++) if (base64Value(text.charAt(i)) < 0)
            throw new IOException("image_export_invalid_base64");
        if (padding == 2 && (base64Value(text.charAt(dataLength - 1)) & 15) != 0
            || padding == 1 && (base64Value(text.charAt(dataLength - 1)) & 3) != 0)
            throw new IOException("image_export_invalid_base64");
        if (text.length() / 4 * 3 - padding != expected) throw new IOException("image_export_invalid_size");
        try {
            byte[] bytes = Base64.getDecoder().decode(text);
            if (bytes.length != expected) throw new IOException("image_export_invalid_size");
            return bytes;
        } catch (IllegalArgumentException failure) { throw new IOException("image_export_invalid_base64"); }
    }

    private static int base64Value(char ch) {
        if (ch >= 'A' && ch <= 'Z') return ch - 'A';
        if (ch >= 'a' && ch <= 'z') return ch - 'a' + 26;
        if (ch >= '0' && ch <= '9') return ch - '0' + 52;
        return ch == '+' ? 62 : ch == '/' ? 63 : -1;
    }

    private static void checkImage(Image image) throws IOException {
        byte[] bytes = image.bytes;
        if ("image/jpeg".equals(image.mime)) {
            if (bytes.length < 4 || (bytes[0] & 255) != 255 || (bytes[1] & 255) != 216
                || (bytes[bytes.length - 2] & 255) != 255 || (bytes[bytes.length - 1] & 255) != 217)
                throw new IOException("image_export_invalid_image");
        } else {
            byte[] signature = new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10};
            byte[] ending = new byte[]{0, 0, 0, 0, 73, 69, 78, 68, (byte) 174, 66, 96, (byte) 130};
            if (bytes.length < signature.length + ending.length) throw new IOException("image_export_invalid_image");
            for (int i = 0; i < signature.length; i++) if (bytes[i] != signature[i])
                throw new IOException("image_export_invalid_image");
            for (int i = 0; i < ending.length; i++) if (bytes[bytes.length - ending.length + i] != ending[i])
                throw new IOException("image_export_invalid_image");
        }
        // 只读真实图片 bounds；任何文件都不能让 worker 解出一整张恶意巨大位图。
        BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
        try { BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds); }
        catch (RuntimeException failure) { throw new IOException("image_export_invalid_image"); }
        if (!image.mime.equals(bounds.outMimeType)) throw new IOException("image_export_invalid_mime");
        if (bounds.outWidth != image.width || bounds.outHeight != image.height
            || bounds.outWidth < 1 || bounds.outWidth > MAX_WIDTH || bounds.outHeight < 1 || bounds.outHeight > MAX_HEIGHT
            || (long) bounds.outWidth * bounds.outHeight > MAX_PIXELS)
            throw new IOException("image_export_invalid_dimensions");
    }

    private static String identity(Image image) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(image.bytes);
            return image.vin + "|" + image.filename + "|" + image.mime + "|" + image.width + "x" + image.height
                + "|" + Base64.getEncoder().encodeToString(digest);
        } catch (Exception failure) { throw new IOException("image_export_invalid_image"); }
    }

    private static void pruneReceipts() {
        long cutoff = System.currentTimeMillis() - RECEIPT_TTL_MS;
        Iterator<Receipt> values = RECEIPTS.values().iterator();
        while (values.hasNext()) if (values.next().at < cutoff) values.remove();
        while (RECEIPTS.size() > RECEIPT_LIMIT) RECEIPTS.remove(RECEIPTS.keySet().iterator().next());
    }

    private static String downloads(Context app, Image image) throws IOException {
        ContentResolver resolver = app.getContentResolver();
        Uri uri = null; boolean published = false;
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, image.filename);
            values.put(MediaStore.MediaColumns.MIME_TYPE, image.mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/zeehodashboard/");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("image_export_create_failed");
            write(resolver, uri, image.bytes);
            // 输出流 close 成功才发布；失败只清本次 insert 的半成品，不修改任何已存文件。
            ContentValues publish = new ContentValues(); publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(uri, publish, null, null) != 1) throw new IOException("image_export_publish_failed");
            published = true;
            return receipt(app, image, "mediaStore", Environment.DIRECTORY_DOWNLOADS + "/zeehodashboard/", false);
        } catch (Exception failure) { throw safeError(failure, "image_export_write_failed"); }
        finally {
            if (!published && uri != null) {
                try { resolver.delete(uri, null, null); }
                catch (Exception ignored) { /* 未能清掉的条目仍处于 IS_PENDING，不能报已保存。 */ }
            }
        }
    }

    private static String document(Activity activity, Context app, Image image, NativeStore.Session captured) throws IOException {
        final Selection pending;
        synchronized (LOCK) {
            // 旧 result 没有 ticket：每个系统选择使用新 requestCode，迟到结果绝不能落到新图片。
            if (nextRequestCode > LAST_REQUEST_EXPORT) throw new IOException("image_export_picker_unavailable");
            pending = new Selection(activity, nextRequestCode++); selection = pending;
        }
        try {
            activity.runOnUiThread(() -> {
                try {
                    if (pending.result.isDone()) return;
                    if (activity.isFinishing() || activity.isDestroyed()) throw new IOException("image_export_activity_required");
                    synchronized (NativeStore.LOCK) {
                        if (!NativeStore.sameVehicle(app, captured)) throw new IOException("image_export_stale");
                    }
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(image.mime).putExtra(Intent.EXTRA_TITLE, image.filename).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                        .putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                            Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2Fzeehodashboard"));
                    activity.startActivityForResult(intent, pending.requestCode);
                } catch (Exception failure) { pending.result.completeExceptionally(safeError(failure, "image_export_picker_failed")); }
            });
            Uri uri;
            try { uri = pending.result.get(SELECT_TIMEOUT_MS, TimeUnit.MILLISECONDS); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt(); throw new IOException("image_export_interrupted");
            } catch (TimeoutException timeout) { throw new IOException("image_export_picker_timeout"); }
            catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                throw cause instanceof IOException ? (IOException) cause : new IOException("image_export_picker_failed");
            }
            if (uri == null) throw new IOException("image_export_cancelled");
            if (!localDocument(app, uri)) throw new IOException("image_export_invalid_destination");
            // 用户已确认目标：只写这次冻结的字节，不因网页切层/换账号把成功谎报取消。
            try {
                write(app.getContentResolver(), uri, image.bytes);
                return receipt(app, image, "saf", app.getString(R.string.image_export_selected_directory), true);
            } catch (Exception failure) {
                try { DocumentsContract.deleteDocument(app.getContentResolver(), uri); }
                catch (Exception ignored) { }
                throw safeError(failure, "image_export_write_failed");
            }
        } finally {
            pending.result.completeExceptionally(new IOException("image_export_picker_timeout"));
            synchronized (LOCK) { if (selection == pending) selection = null; }
        }
    }

    private static boolean localDocument(Context context, Uri uri) {
        try {
            if (!"content".equals(uri.getScheme()) || !DocumentsContract.isDocumentUri(context, uri)) return false;
            String authority = uri.getAuthority();
            return "com.android.externalstorage.documents".equals(authority)
                || "com.android.providers.downloads.documents".equals(authority);
        } catch (RuntimeException ignored) { return false; }
    }

    /** 只消费图片选择器保留区；旧码只被吞掉，不会误授权新保存。 */
    public static boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode < REQUEST_EXPORT || requestCode > LAST_REQUEST_EXPORT) return false;
        Selection pending = selection;
        if (pending != null && requestCode == pending.requestCode)
            pending.result.complete(resultCode == Activity.RESULT_OK && data != null ? data.getData() : null);
        return true;
    }

    /** Activity 销毁只结算尚待用户选择的 SAF；现代存储/已确认目标的写入继续如实回执。 */
    public static void onActivityDestroyed(Activity activity) {
        Selection pending = selection;
        if (pending != null && pending.activity == activity && !pending.result.isDone())
            pending.result.completeExceptionally(new IOException("image_export_activity_required"));
    }

    private static void write(ContentResolver resolver, Uri uri, byte[] bytes) throws IOException {
        OutputStream stream = resolver.openOutputStream(uri, "wt");
        if (stream == null) throw new IOException("image_export_open_failed");
        try (OutputStream out = stream) { out.write(bytes); out.flush(); }
    }

    private static String receipt(Context app, Image image, String destination, String directory, boolean userSelected) throws Exception {
        return new JSONObject().put("requestId", image.requestId).put("filename", image.filename)
            .put("bytes", image.bytes.length).put("width", image.width).put("height", image.height).put("mime", image.mime)
            .put("destination", destination).put("directory", directory).put("path", userSelected ? "" : directory + image.filename)
            .put("userSelected", userSelected).put("published", true)
            .put("message", app.getString(userSelected ? R.string.image_export_saved_selected : R.string.image_export_saved)).toString();
    }

    private static IOException safeError(Exception failure, String fallback) {
        String message = failure.getMessage();
        return new IOException(message != null && message.matches("image_export_[a-z_]{1,32}") ? message : fallback);
    }
}
