package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 桌面微件用的车图缓存。
 *
 * 官方车图来自 vehicleHomePageV2；网页选中的立绘另存有限尺寸 PNG 投影，优先于官方缓存。
 * RemoteViews 只读 filesDir 缓存，不碰网络。自定义层按账号、车主与 VIN 隔离，撤销后回落官方图；
 * 官方图仍由 Poller 按 URL 更新，不能覆盖用户立绘。
 */
final class WidgetCar {

    private static final String TAG = "ZeehoWebNext";
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_H = 280;
    private static final int MAX_W = 420;
    /** 解码结果按「路径 + mtime + 长度」缓存：三套微件都绑定时，不必每次 bind 都重新解一张 420x280 的 PNG。 */
    private static Bitmap cached;
    private static String cachedKey = "";

    private WidgetCar() {
    }

    static Bitmap load(Context c, String vin) {
        synchronized (NativeStore.LOCK) {
            NativeStore.Session route = NativeStore.vehicleSession(c, vin);
            synchronized (WidgetCar.class) {
                Bitmap custom = route == null ? null : loadFile(customFile(c, route));
                return custom != null ? custom : loadFile(file(c, vin));
            }
        }
    }

    private static final int MAX_CUSTOM_TEXT = 700 * 1024;
    private static final Object CUSTOM_LOCK = new Object();
    private static final java.util.concurrent.ThreadPoolExecutor CUSTOM_IO = new java.util.concurrent.ThreadPoolExecutor(
        1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS, new java.util.concurrent.ArrayBlockingQueue<>(1),
        work -> { Thread thread = new Thread(work, "widget-car"); thread.setDaemon(true); return thread; },
        new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
    private static volatile CustomTask customTask;

    private static final class CustomTask {
        final String ticket = java.util.UUID.randomUUID().toString();
        final NativeStore.Session session;
        final java.util.function.BooleanSupplier guard;
        volatile String state = "pending";
        String payload;
        CustomTask(NativeStore.Session session, String payload, java.util.function.BooleanSupplier guard) {
            this.session = session; this.payload = payload; this.guard = guard;
        }
    }

    /** 桥线程只受理有限快照；解码、落盘和重绘全在单个后台队列中完成。 */
    static String beginCustom(Context c, String json, String navigationId, java.util.function.BooleanSupplier guard, Runnable changed) {
        final Context app = c.getApplicationContext();
        NativeStore.Session session = NativeStore.receiptSnapshot();
        if (session == null || !session.vehicleReady() || json == null || json.length() > MAX_CUSTOM_TEXT || !guard.getAsBoolean()) return "";
        CustomTask task = new CustomTask(session, json, guard);
        synchronized (CUSTOM_LOCK) {
            customTask = task;
            CUSTOM_IO.execute(() -> applyCustom(app, task, navigationId, changed));
        }
        return task.ticket;
    }

    private static void applyCustom(Context c, CustomTask task, String navigationId, Runnable changed) {
        String payload = task.payload; task.payload = null;
        if (customTask != task) return;
        NativeStore.Session session = task.session;
        try {
            JSONObject input = new JSONObject(payload);
            if (!session.vin.equals(input.optString("vin", ""))
                || !navigationId.equals(input.optString("navId", ""))
                || input.optLong("frame", -1) != session.vehicleEpoch
                || !(input.opt("dataUrl") instanceof String)) throw new IllegalArgumentException("invalid_image_scope");
            String data = input.getString("dataUrl");
            byte[] raw = null;
            if (!data.isEmpty()) {
                if (!data.startsWith("data:image/png;base64,")) throw new IllegalArgumentException("invalid_image_type");
                raw = android.util.Base64.decode(data.substring(22), android.util.Base64.NO_WRAP);
                if (raw.length == 0 || raw.length > 512 * 1024) throw new IllegalArgumentException("image_size_limit");
                BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > MAX_W || bounds.outHeight > MAX_H)
                    throw new IllegalArgumentException("image_dimensions");
                Bitmap bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.length, new BitmapFactory.Options());
                if (bitmap == null) throw new IllegalArgumentException("invalid_image");
                bitmap.recycle();
            }
            boolean updated = saveCustom(c, task, raw);
            if (updated && customTask == task) changed.run();
            task.state = customTask == task && task.guard.getAsBoolean() && NativeStore.sameVehicle(c, session) ? "ready" : "stale";
        } catch (Exception failure) { task.state = "failed"; }
    }

    static String pollCustom(String ticket) {
        CustomTask task = customTask;
        return task != null && task.ticket.equals(ticket) ? task.state : "stale";
    }

    private static boolean saveCustom(Context c, CustomTask task, byte[] raw) throws Exception {
        File target = customFile(c, task.session);
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        try {
            if (raw != null) try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(raw); out.getFD().sync();
            }
            synchronized (NativeStore.LOCK) {
                if (customTask != task || !task.guard.getAsBoolean() || !NativeStore.sameVehicle(c, task.session)) return false;
                if (raw == null) {
                    if (!target.exists()) return false;
                    if (!target.delete()) throw new java.io.IOException("image_clear_failed");
                } else {
                    java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                synchronized (WidgetCar.class) { cached = null; cachedKey = ""; }
                return true;
            }
        } finally { tmp.delete(); }
    }

    private static File customFile(Context c, NativeStore.Session session) {
        try {
            // 固定车小组件跟随车主路由，前台切换「我的」账号不能让其它车已同步的立绘消失。
            String scope = new org.json.JSONArray().put(session.vehicleAccountId).put(session.vehicleUid)
                .put(session.vin).toString();
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder();
            for (byte value : digest) key.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            return new File(c.getFilesDir(), "widget_car_custom_" + key + ".png");
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static Bitmap loadFile(File f) {
        if (!f.isFile() || f.length() == 0) return null;
        String key = f.getAbsolutePath() + "@" + f.lastModified() + "#" + f.length();
        if (cached != null && key.equals(cachedKey)) return cached;
        try {
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (b != null) {
                cached = b;
                cachedKey = key;
            }
            return b;
        } catch (Exception e) {
            Log.w(TAG, "widget car decode failed");
            return null;
        }
    }

    static void ensure(Context c, NativeStore.Session session, String vin, String url) {
        ensure(c, session, vin, url, () -> true);
    }

    static void ensure(Context c, NativeStore.Session session, String vin, String url,
                        java.util.function.BooleanSupplier guard) {
        if (!Poller.active(c, session, guard)) return;
        String u = url == null ? "" : url.trim();
        if (u.isEmpty()) return;
        File f = file(c, vin, session.epoch);
        File uf = urlFile(c, vin, session.epoch);
        String old = readText(uf);
        if (u.equals(old) && f.isFile() && f.length() > 0) return;
        final AppLog.Scope scope = ApiClient.accountScope(c, session, "widget-image",
            java.util.UUID.randomUUID().toString(), true);
        AppLog.Request observation = null;
        try { if (scope != null) { observation = AppLog.startMetadataRequest(scope, "vehicle_art", "GET", u); observation.executing(); } }
        catch (RuntimeException ignored) { }
        ensureObserved(c, session, vin, u, guard, f, uf, scope, observation);
    }

    private static void ensureObserved(Context c, NativeStore.Session session, String vin, String u,
            java.util.function.BooleanSupplier guard, File f, File uf, AppLog.Scope scope, AppLog.Request observation) {
        try {
            byte[] raw = download(u, observation);
            if (!Poller.active(c, session, guard)) {
                if (observation != null) try { observation.discard("stale_session"); } catch (RuntimeException ignored) { }
                return;
            }
            if (raw == null) return;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                imageEvent(scope, "failed", "invalid_image");
                return;
            }

            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= MAX_W
                && bounds.outHeight / (sample * 2) >= MAX_H) sample *= 2;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, opt);
            if (bmp == null) { imageEvent(scope, "failed", "decode_failed"); return; }

            float scale = Math.min(1f, Math.min((float) MAX_W / bmp.getWidth(),
                (float) MAX_H / bmp.getHeight()));
            if (scale < 1f) {
                Bitmap scaled = Bitmap.createScaledBitmap(bmp,
                    Math.max(1, Math.round(bmp.getWidth() * scale)),
                    Math.max(1, Math.round(bmp.getHeight() * scale)), true);
                if (scaled != bmp) bmp.recycle();
                bmp = scaled;
            }

            File tmp = new File(f.getAbsolutePath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    imageEvent(scope, "failed", "encode_failed"); return;
                }
                out.getFD().sync();
            } finally {
                bmp.recycle();
            }
            // 下载/解码不持身份锁，只有最终替换文件持锁；旧账号或旧车的图片不能污染新会话。
            synchronized (NativeStore.LOCK) {
                if (!Poller.active(c, session, guard)) {
                    if (observation != null) try { observation.discard("stale_session"); } catch (RuntimeException ignored) { }
                    tmp.delete(); return;
                }
                if (f.exists() && !f.delete()) { imageEvent(scope, "failed", "replace_failed"); return; }
                if (!tmp.renameTo(f)) { imageEvent(scope, "failed", "rename_failed"); tmp.delete(); return; }
                writeText(uf, u);
            }
            imageEvent(scope, "end", "cached bytes=" + f.length());
            Log.i(TAG, "widget car ready: " + f.length() + " bytes");
        } catch (Exception e) {
            imageEvent(scope, "failed", e.getClass().getSimpleName());
            Log.w(TAG, "widget car download failed");
        }
    }

    private static byte[] download(String spec, AppLog.Request observation) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = observation == null
                ? NetworkHttp.open(new URL(spec), "vehicle_art")
                : (HttpURLConnection) new URL(spec).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "ZeehoWebNext/1.3");
            conn.setRequestProperty("Accept", "image/*");
            if (observation != null) observation.sent();
            int code = conn.getResponseCode();
            if (observation != null) try { observation.headers(code); } catch (RuntimeException ignored) { }
            if (code < 200 || code >= 300) {
                finishImage(observation, code, "HTTP " + code, false, 0, false);
                return null;
            }
            int len = conn.getContentLength();
            if (len > MAX_BYTES) {
                finishImage(observation, code, "size_limit", false, 0, true);
                return null;
            }
            byte[] bytes;
            int total = 0;
            boolean truncated = false;
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(8192, len))) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_BYTES) { truncated = true; break; }
                    out.write(buf, 0, n);
                }
                bytes = out.toByteArray();
            }
            finishImage(observation, code, truncated ? "size_limit" : "", !truncated, total, truncated);
            return truncated ? null : bytes;
        } catch (Exception failure) {
            if (observation != null) try { observation.failed(failure); } catch (RuntimeException ignored) { }
            throw failure;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void finishImage(AppLog.Request request, int http, String message, boolean ok, long bytes, boolean truncated) {
        if (request == null) return;
        try { request.finish(http, "", message, ok, false, new JSONObject().put("bytes", bytes)
            .put("truncated", truncated).put("bodyOmitted", true)); } catch (Exception ignored) { }
    }

    private static void imageEvent(AppLog.Scope scope, String phase, String detail) {
        try { AppLog.event(scope, "background", "widget image", phase, "info", detail); }
        catch (RuntimeException ignored) { }
    }

    private static File file(Context c, String vin) {
        return file(c, vin, NativeStore.snapshot(c).epoch);
    }

    private static File file(Context c, String vin, long epoch) {
        return new File(c.getFilesDir(), "widget_car_" + epoch + "_" + key(vin) + ".png");
    }

    private static File urlFile(Context c, String vin, long epoch) {
        return new File(c.getFilesDir(), "widget_car_" + epoch + "_" + key(vin) + ".url");
    }

    private static String key(String vin) {
        return Integer.toHexString((vin == null ? "" : vin).hashCode());
    }

    private static String readText(File f) {
        try {
            if (!f.isFile()) return "";
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeText(File f, String s) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }
}
