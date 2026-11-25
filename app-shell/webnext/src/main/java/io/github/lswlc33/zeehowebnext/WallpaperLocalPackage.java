package io.github.lswlc33.zeehowebnext;

import org.json.JSONObject;

import java.io.*;
import java.util.Base64;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 实验包由本机编辑器的一张或两张 PNG 构成；不取 URL、不执行上传。 */
final class WallpaperLocalPackage {
    static final long MAX_IMAGE = 8L * 1024 * 1024;
    static final long MAX_IMAGES = WallpaperWire.MAX_FILE - 4096;
    static final int MAX_DATA_CHARS = (int)((MAX_IMAGE + 2) / 3 * 4 + 64);
    private static final String PREFIX = "data:image/png;base64,";

    static final class Request {
        final WallpaperActivity.Spec spec;
        final int mainWidth, mainHeight, speedWidth, speedHeight;
        Request(WallpaperActivity.Spec spec, int mainWidth, int mainHeight, int speedWidth, int speedHeight) {
            this.spec = spec; this.mainWidth = mainWidth; this.mainHeight = mainHeight;
            this.speedWidth = speedWidth; this.speedHeight = speedHeight;
        }
    }

    static Request parse(String json) throws Exception {
        WallpaperActivity.Spec spec = WallpaperActivity.Spec.parse(json);
        JSONObject o = new JSONObject(json);
        // 大文件与远端地址不能混入普通下载入口；本地长度和哈希只认实际生成的字节。
        if (!spec.url.isEmpty() || !WallpaperActivity.safeName(spec.fileName)
            || spec.fileSize != -1 || !spec.md5.isEmpty()
            || !spec.wallpaperNum.matches("(?:[1-9]|10)")
            || !"1".equals(spec.displayWallpaperSet)) throw new IOException("local metadata");
        int mw = dimension(o, "mainWidth"), mh = dimension(o, "mainHeight");
        int sw = dimension(o, "speedWidth"), sh = dimension(o, "speedHeight");
        // 缺槽必须明确为 0×0，不能留下看似有效的半个尺寸或把图片数量当选择编号。
        if ((mw == 0) != (mh == 0) || (sw == 0) != (sh == 0) || mw == 0 && sw == 0
            || (long)mw * mh > 16777216 || (long)sw * sh > 16777216) throw new IOException("pixels/slots");
        return new Request(spec, mw, mh, sw, sh);
    }

    private static int dimension(JSONObject o, String key) throws Exception {
        Object value = o.get(key);
        if (!(value instanceof Number)) throw new IOException("dimensions");
        double exact = ((Number)value).doubleValue();
        int n = ((Number)value).intValue();
        if (n < 0 || n > 8192 || exact != n) throw new IOException("dimensions");
        return n;
    }

    static boolean bounded(String value) {
        return value != null && value.length() > PREFIX.length() && value.length() <= MAX_DATA_CHARS
            && value.startsWith(PREFIX);
    }

    static boolean boundedBoth(String main, String speed) {
        // 桥线程只做 O(1) 预算闸门，完整 Base64 和 PNG 校验交给后台工作线程。
        return main != null && speed != null && (!main.isEmpty() || !speed.isEmpty())
            && (main.isEmpty() || bounded(main)) && (speed.isEmpty() || bounded(speed))
            && decodedSize(main) <= MAX_IMAGE && decodedSize(speed) <= MAX_IMAGE
            && decodedSize(main) + decodedSize(speed) <= MAX_IMAGES;
    }

    private static long decodedSize(String value) {
        if (value.isEmpty()) return 0;
        int length = value.length() - PREFIX.length();
        int padding = value.endsWith("==") ? 2 : value.endsWith("=") ? 1 : 0;
        return (long)length / 4 * 3 - padding;
    }

    static WallpaperActivity.Spec build(File directory, Request request, String mainPng, String speedPng,
            WallpaperActivity.ValidationGuard guard) throws Exception {
        File main = new File(directory, "main-source.png"), speed = new File(directory, "speed-source.png");
        File zip = new File(directory, request.spec.fileName);
        try {
            guard.check();
            if (!boundedBoth(mainPng, speedPng)
                || mainPng.isEmpty() != (request.mainWidth == 0 && request.mainHeight == 0)
                || speedPng.isEmpty() != (request.speedWidth == 0 && request.speedHeight == 0))
                throw new IOException("local slots");
            if (!mainPng.isEmpty()) decode(mainPng, main, request.mainWidth, request.mainHeight, guard);
            if (!speedPng.isEmpty()) decode(speedPng, speed, request.speedWidth, request.speedHeight, guard);
            if (main.length() + speed.length() > MAX_IMAGES) throw new IOException("local size");
            // PNG 本身已压缩；用 STORED 避免纯色图被 ZIP 再压后触发既有压缩比防护。
            try (FileOutputStream file = new FileOutputStream(zip); ZipOutputStream archive = new ZipOutputStream(file)) {
                if (!mainPng.isEmpty()) store(archive, "2.png", main, guard);
                if (!speedPng.isEmpty()) store(archive, "1.png", speed, guard);
                archive.finish(); file.getFD().sync();
            }
            guard.check();
            WallpaperActivity.Spec original = request.spec;
            WallpaperActivity.Spec candidate = new WallpaperActivity.Spec("", original.fileName, zip.length(), "",
                original.wallpaperNum, original.displayWallpaperSet, original.wifiAddress, original.carIp);
            String hash = WallpaperActivity.validate(zip, candidate, guard);
            guard.check();
            return new WallpaperActivity.Spec("", original.fileName, zip.length(), hash,
                original.wallpaperNum, original.displayWallpaperSet, original.wifiAddress, original.carIp);
        } catch (Exception failure) {
            zip.delete(); throw failure;
        } finally {
            main.delete(); speed.delete();
        }
    }

    private static void decode(String value, File target, int width, int height,
            WallpaperActivity.ValidationGuard guard) throws Exception {
        if (!bounded(value) || !value.startsWith(PREFIX)) throw new IOException("local image");
        int length = value.length() - PREFIX.length();
        if (length % 4 != 0) throw new IOException("base64");
        int padding = value.endsWith("==") ? 2 : value.endsWith("=") ? 1 : 0;
        long expected = (long)length / 4 * 3 - padding;
        if (expected <= 0 || expected > MAX_IMAGE) throw new IOException("local size");
        for (int i = PREFIX.length(); i < value.length(); i++) {
            if ((i & 32767) == 0) guard.check();
            char c = value.charAt(i);
            boolean alphabet = c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z'
                || c >= '0' && c <= '9' || c == '+' || c == '/';
            if (!alphabet && !(c == '=' && i >= value.length() - padding)) throw new IOException("base64");
        }
        // 在工作线程逐段读字符，避免桥线程复制完整 Base64 或一次分配解码后的大 byte[]。
        InputStream ascii = new InputStream() {
            int at = PREFIX.length();
            @Override public int read() throws IOException {
                if (at == value.length()) return -1;
                char c = value.charAt(at++);
                if (c > 127) throw new IOException("base64");
                return c;
            }
            @Override public int read(byte[] b, int off, int count) throws IOException {
                if (at == value.length()) return -1;
                guard.check(); int n = Math.min(count, value.length() - at);
                for (int i = 0; i < n; i++) {
                    char c = value.charAt(at++);
                    if (c > 127) throw new IOException("base64");
                    b[off + i] = (byte)c;
                }
                return n;
            }
        };
        try (InputStream input = Base64.getDecoder().wrap(ascii); FileOutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[32768]; long total = 0;
            for (int n; (n = input.read(buffer)) != -1;) {
                guard.check();
                if (n <= 0 || total + n > MAX_IMAGE) throw new IOException("local size");
                output.write(buffer, 0, n); total += n;
            }
            if (total == 0) throw new IOException("local size");
        }
        try (DataInputStream input = new DataInputStream(new FileInputStream(target))) {
            byte[] header = new byte[16]; input.readFully(header);
            if (input.readInt() != width || input.readInt() != height) throw new IOException("local dimensions");
        }
        try (InputStream input = new FileInputStream(target)) {
            WallpaperActivity.validatePng(input, target.length(), guard);
        }
    }

    private static void store(ZipOutputStream archive, String name, File source,
            WallpaperActivity.ValidationGuard guard) throws IOException {
        CRC32 crc = new CRC32(); byte[] buffer = new byte[32768];
        try (InputStream input = new CheckedInputStream(new FileInputStream(source), crc)) {
            while (input.read(buffer) != -1) guard.check();
        }
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED); entry.setSize(source.length()); entry.setCompressedSize(source.length());
        entry.setCrc(crc.getValue()); entry.setTime(946684800000L);
        archive.putNextEntry(entry);
        try (InputStream input = new FileInputStream(source)) {
            for (int n; (n = input.read(buffer)) != -1;) { guard.check(); archive.write(buffer, 0, n); }
        }
        archive.closeEntry(); guard.check();
    }
}
