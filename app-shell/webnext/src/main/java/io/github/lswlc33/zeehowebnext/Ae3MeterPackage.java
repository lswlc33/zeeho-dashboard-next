package io.github.lswlc33.zeehowebnext;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** T507 local OTA format observed in AE3 Pro SW.1.03.91. */
final class Ae3MeterPackage {
    private static final int MANIFEST_LIMIT = 16_384;
    private static final String MANIFEST = "mmi_upgrade_files.txt";
    private static final String SOC = "t507_cfmoto_5inch_rawnand_ubi-recovery-ubi.swu";
    private static final Map<String, String> FILES = Map.of(
        "SOC", SOC, "MCU", "mcu.s19", "4G", "firmware.bin", "BLE", "ble.img", "BLE2", "ble2.img");

    private Ae3MeterPackage() {}

    static boolean hasManifest(File file) throws IOException {
        try (ZipFile zip = new ZipFile(file)) {
            return zip.getEntry(MANIFEST) != null;
        }
    }

    static String verify(File file) throws Exception {
        if (file.length() <= 0 || file.length() > MeterOtaWire.MAX_FILE)
            throw new IOException("升级包大小超出限制");
        try (ZipFile zip = new ZipFile(file)) {
            Set<String> entries = new HashSet<>();
            for (Enumeration<? extends ZipEntry> it = zip.entries(); it.hasMoreElements();) {
                ZipEntry entry = it.nextElement();
                String name = entry.getName();
                if ((!name.equals(MANIFEST) && !FILES.containsValue(name)) || !entries.add(name))
                    throw new IOException("升级包包含无效或重复文件：" + name);
            }
            ZipEntry manifest = zip.getEntry(MANIFEST);
            if (manifest == null || manifest.getSize() <= 0 || manifest.getSize() > MANIFEST_LIMIT || !entries.contains(SOC))
                throw new IOException("缺少 T507 镜像或固件清单");
            JSONObject payload;
            CRC32 manifestCrc = new CRC32();
            try (InputStream input = zip.getInputStream(manifest)) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = input.read(buffer)) != -1;) {
                    if (bytes.size() + n > MANIFEST_LIMIT) throw new IOException("固件清单过大");
                    bytes.write(buffer, 0, n);
                    manifestCrc.update(buffer, 0, n);
                }
                if (bytes.size() != manifest.getSize() || manifestCrc.getValue() != manifest.getCrc())
                    throw new IOException("固件清单校验失败");
                payload = new JSONObject(bytes.toString("UTF-8"));
            }
            String version = payload.getString("version");
            if (!version.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) throw new IOException("固件版本无效");
            JSONArray files = payload.getJSONArray("files");
            entries.remove(MANIFEST);
            if (files.length() != entries.size()) throw new IOException("模块清单与包内容不一致");
            long totalSize = manifest.getSize();
            for (int i = 0; i < files.length(); i++) {
                JSONObject module = files.getJSONObject(i);
                String name = module.getString("fileName");
                if (!name.equals(FILES.get(module.getString("module"))) || !entries.remove(name))
                    throw new IOException("固件模块无效：" + name);
                ZipEntry entry = zip.getEntry(name);
                if (entry.getSize() <= 0 || entry.getSize() > MeterOtaWire.MAX_FILE - totalSize)
                    throw new IOException("模块大小超出限制：" + name);
                totalSize += entry.getSize();
                verifyEntry(zip, entry, module);
            }
            if (!entries.isEmpty()) throw new IOException("模块清单与包内容不一致");
            return version;
        }
    }

    private static void verifyEntry(ZipFile zip, ZipEntry entry, JSONObject module) throws Exception {
        long size = entry.getSize();
        Object declaredSize = module.get("fileSize");
        Object version = module.get("version");
        if (!(declaredSize instanceof Integer || declaredSize instanceof Long) ||
            ((Number) declaredSize).longValue() != size ||
            !(version instanceof Integer || version instanceof Long) ||
            ((Number) version).longValue() <= 0 || ((Number) version).longValue() > 0xffff_ffffL)
            throw new IOException("模块大小或版本无效：" + entry.getName());
        CRC32 crc = new CRC32();
        MessageDigest digest = MessageDigest.getInstance("MD5");
        byte[] buffer = new byte[65_536];
        long total = 0;
        try (InputStream input = new java.io.BufferedInputStream(zip.getInputStream(entry))) {
            if (entry.getName().equals(SOC)) {
                input.mark(125);
                byte[] header = new byte[125];
                new java.io.DataInputStream(input).readFully(header);
                String cpio = new String(header, StandardCharsets.US_ASCII);
                if ((!cpio.startsWith("070701") && !cpio.startsWith("070702")) ||
                    !cpio.startsWith("0000000F", 94) && !cpio.startsWith("0000000f", 94) ||
                    !cpio.startsWith("sw-description\0", 110))
                    throw new IOException("SOC 模块缺少 SWUpdate 清单");
                input.reset();
            }
            for (int n; (n = input.read(buffer)) != -1;) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("已取消固件校验");
                total += n;
                if (total > size) throw new IOException("模块大小不匹配：" + entry.getName());
                crc.update(buffer, 0, n);
                digest.update(buffer, 0, n);
            }
        }
        StringBuilder md5 = new StringBuilder();
        for (byte value : digest.digest()) md5.append(String.format(Locale.ROOT, "%02x", value & 255));
        if (total != size || crc.getValue() != entry.getCrc() ||
            !String.format(Locale.ROOT, "%08x", crc.getValue()).equalsIgnoreCase(module.getString("crc32")) ||
            !md5.toString().equalsIgnoreCase(module.getString("md5")))
            throw new IOException("模块 CRC32 或 MD5 不匹配：" + entry.getName());
    }
}
