package io.github.lswlc33.zeehowebnext;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.security.MessageDigest;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.regex.Pattern;

/** 只读安装票据绑定版本化文件与本地字节身份；本地 hash 不代表发布者认证。 */
public final class UpdateProvider extends ContentProvider {
    static final String AUTHORITY_SUFFIX = ".update";
    private static final Pattern VERSION_FILE = Pattern.compile("v[1-9][0-9]*-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.apk");
    private static final Object CACHE_LOCK = new Object();
    private static final long HANDOFF_WINDOW_MS = 24 * 60 * 60_000L;
    private static final long MAX_CACHE_AGE_MS = 7 * HANDOFF_WINDOW_MS;
    private static final int KEEP_OLD_PACKAGES = 3;
    private static final long MAX_APK_BYTES = 30L * 1024 * 1024;

    static File prepareDirectory(Context c) throws IOException {
        File cache = c.getCacheDir(), dir = new File(cache, "update");
        if (Files.isSymbolicLink(cache.toPath()) || Files.isSymbolicLink(dir.toPath())) throw new IOException("update_path_rejected");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("update_directory_failed");
        if (!dir.getCanonicalFile().getParentFile().equals(cache.getCanonicalFile())) throw new IOException("update_path_rejected");
        return dir;
    }
    private static boolean safeRegular(File dir, File file) throws IOException {
        return !Files.isSymbolicLink(dir.toPath()) && !Files.isSymbolicLink(dir.getParentFile().toPath())
            && file.getCanonicalFile().getParentFile().equals(dir.getCanonicalFile())
            && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }
    /** 移交保留时间落在版本化文件本身；无需签名旁证，进程重建后 URI 仍绑定同一份字节。 */
    static void retainHandoff(Context context, File file) throws IOException {
        synchronized (CACHE_LOCK) {
            File dir = prepareDirectory(context);
            if (!VERSION_FILE.matcher(file.getName()).matches() || !safeRegular(dir, file)
                || !file.setLastModified(System.currentTimeMillis())) throw new IOException("update_handoff_retention_failed");
        }
    }
    /** 只回收自有命名的平面文件；不跟随目录或 symlink，也不清理当前票据与新移交文件。 */
    static void cleanup(Context context, File... protectedFiles) {
        synchronized (CACHE_LOCK) {
            File dir = new File(context.getCacheDir(), "update");
            if (Files.isSymbolicLink(context.getCacheDir().toPath()) || Files.isSymbolicLink(dir.toPath())) return;
            File[] files = dir.listFiles(); if (files == null) return;
            long now = System.currentTimeMillis();
            java.util.Map<String, File> packages = new java.util.HashMap<>();
            for (File file : files) {
                String name = file.getName();
                if (name.endsWith(".part")) name = name.substring(0, name.length() - 5);
                if (VERSION_FILE.matcher(name).matches() || "zeehowebnext.apk".equals(name)) packages.put(name, new File(dir, name));
            }
            java.util.List<File> expired = new java.util.ArrayList<>();
            java.util.Map<File, Long> touched = new java.util.HashMap<>();
            for (File apk : packages.values()) {
                try {
                    boolean keep = false;
                    for (File protectedFile : protectedFiles) if (protectedFile != null && protectedFile.getAbsoluteFile().equals(apk.getAbsoluteFile())) keep = true;
                    long latest = 0; boolean safe = true;
                    for (File member : new File[] { apk, new File(apk.getPath() + ".part") }) {
                        if (Files.isSymbolicLink(member.toPath())) { safe = false; break; }
                        if (member.exists()) {
                            if (!safeRegular(dir, member)) { safe = false; break; }
                            latest = Math.max(latest, member.lastModified());
                        }
                    }
                    if (!safe || keep || now - latest < HANDOFF_WINDOW_MS) continue;
                    touched.put(apk, latest); expired.add(apk);
                } catch (IOException ignored) { /* 无法确认身份时宁可保留。 */ }
            }
            expired.sort((a, b) -> Long.compare(touched.get(b), touched.get(a)));
            for (int i = 0; i < expired.size(); i++) {
                File apk = expired.get(i);
                if (i < KEEP_OLD_PACKAGES && now - touched.get(apk) < MAX_CACHE_AGE_MS) continue;
                try {
                    for (File member : new File[] { apk, new File(apk.getPath() + ".part") }) {
                        if (member.exists() && !member.setWritable(true, true)) throw new IOException("update_gc_readonly");
                    }
                    Files.deleteIfExists(apk.toPath()); Files.deleteIfExists(new File(apk.getPath() + ".part").toPath());
                } catch (IOException ignored) { /* 下次回收重试；不递归删除。 */ }
            }
        }
    }
    static File apkFile(Context context) { return new File(new File(context.getCacheDir(), "update"), "zeehowebnext.apk"); }
    static Uri uriFor(Context context) { throw new IllegalStateException("legacy update URI disabled"); }

    /** URI = content://<package>.update/<vCODE-UUID.apk>/<size>/<local-sha256>，不保存签名旁证。 */
    static Uri pin(Context context, File file, UpdateChecker.Metadata metadata) throws IOException {
        synchronized (CACHE_LOCK) {
            File dir = prepareDirectory(context);
            if (!VERSION_FILE.matcher(file.getName()).matches() || !file.getName().startsWith("v" + metadata.code + "-")
                || !safeRegular(dir, file)) throw new IOException("update_pin_path_rejected");
            long size = file.length(); if (size <= 0 || size > MAX_APK_BYTES) throw new IOException("update_pin_size_rejected");
            String digest;
            try (FileInputStream in = new FileInputStream(file)) { digest = digest(in, size); }
            if (!file.setReadOnly()) throw new IOException("update_pin_readonly_failed");
            return new Uri.Builder().scheme("content").authority(context.getPackageName() + AUTHORITY_SUFFIX)
                .appendPath(file.getName()).appendPath(Long.toString(size)).appendPath(digest).build();
        }
    }
    private static final class Pin {
        final File file;
        final long size;
        final String hash;
        Pin(File file, long size, String hash) { this.file = file; this.size = size; this.hash = hash; }
    }
    private static Pin resolve(Context context, Uri uri) throws IOException {
        if (context == null || uri == null || !"content".equals(uri.getScheme())
            || !(context.getPackageName() + AUTHORITY_SUFFIX).equals(uri.getAuthority())
            || uri.getQuery() != null || uri.getFragment() != null) throw new IOException("update_uri_rejected");
        String path = uri.getPath(); String[] pieces = path == null ? new String[0] : path.split("/", -1);
        if (pieces.length != 4 || !pieces[0].isEmpty() || !VERSION_FILE.matcher(pieces[1]).matches()
            || !pieces[2].matches("[1-9][0-9]*") || !pieces[3].matches("[0-9a-f]{64}")) throw new IOException("update_uri_rejected");
        long size;
        try { size = Long.parseLong(pieces[2]); } catch (NumberFormatException invalid) { throw new IOException("update_uri_rejected"); }
        if (size > MAX_APK_BYTES) throw new IOException("update_uri_rejected");
        File dir = prepareDirectory(context), file = new File(dir, pieces[1]);
        if (!safeRegular(dir, file)) throw new IOException("update_uri_rejected");
        return new Pin(file, size, pieces[3]);
    }
    private File fileFor(Uri uri) throws IOException { return resolve(getContext(), uri).file; }
    static void validatePinned(Context context, File file, Uri uri) throws IOException {
        Pin pin = resolve(context, uri);
        if (!pin.file.getAbsoluteFile().equals(file.getAbsoluteFile())) throw new IOException("update_pin_path_rejected");
        try (FileInputStream in = new FileInputStream(pin.file)) {
            if (!pin.hash.equals(digest(in, pin.size))) throw new IOException("update_pin_hash_rejected");
        }
    }
    private static String digest(FileInputStream in, long size) throws IOException {
        try {
            if (in.getChannel().size() != size) throw new IOException("update_pin_size_rejected");
            MessageDigest digest = MessageDigest.getInstance("SHA-256"); byte[] buffer = new byte[16384]; long bytes = 0; int n;
            while ((n = in.read(buffer)) != -1) {
                bytes += n; if (bytes > size) throw new IOException("update_pin_size_rejected"); digest.update(buffer, 0, n);
            }
            if (bytes != size) throw new IOException("update_pin_size_rejected");
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException unavailable) { throw new IOException(unavailable); }
    }
    @Override public boolean onCreate() { return true; }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        ParcelFileDescriptor descriptor = null;
        try {
            if (!"r".equals(mode)) throw new IOException("readonly update URI required");
            Pin pin = resolve(getContext(), uri); retainHandoff(getContext(), pin.file);
            descriptor = ParcelFileDescriptor.open(pin.file, ParcelFileDescriptor.MODE_READ_ONLY);
            // 验实际打开的 FD；即使 path 被替换也不能把 B 当成已验的 A 交给安装器。
            try (FileInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(descriptor.getFileDescriptor()))) {
                if (!pin.hash.equals(digest(in, pin.size))) throw new IOException("update_pin_hash_rejected");
                in.getChannel().position(0);
            }
            return descriptor;
        } catch (Exception rejected) {
            if (descriptor != null) try { descriptor.close(); } catch (IOException ignored) { }
            throw new FileNotFoundException("pinned update rejected");
        }
    }
    @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sortOrder) {
        try {
            Pin pin = resolve(getContext(), uri); retainHandoff(getContext(), pin.file);
            String[] columns = projection != null ? projection : new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE };
            MatrixCursor cursor = new MatrixCursor(columns, 1); Object[] row = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) row[i] = "zeehowebnext.apk";
                else if (OpenableColumns.SIZE.equals(columns[i])) row[i] = pin.size;
            }
            cursor.addRow(row); return cursor;
        } catch (IOException rejected) { return null; }
    }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
