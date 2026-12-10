package io.github.lswlc33.zeehowebnext;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class MeterPackVerify {

    private static final String MAGIC = "GEMINI";
    private static final int MD5SUM_VAL_OFF = 0x00EA;
    private static final int TABLE_START = 0xC80;
    private static final int ENTRY_SIZE = 0x80;
    private static final int NAME_LEN = 16;
    private static final int ENTRY_MD5_OFF = 0x20;
    private static final int ENTRY_OFF_OFF = 0x44;
    private static final int ENTRY_LEN_OFF = 0x48;

    private static final int IMAGE_SKIP = 0x400;
    private static final int UIMAGE_SIZE_OFF = 0x0C;
    private static final int UIMAGE_HCRC_OFF = 0x04;
    private static final int UIMAGE_DCRC_OFF = 0x18;
    private static final int UIMAGE_NAME_OFF = 0x20;
    private static final int UIMAGE_NAME_LEN = 32;
    private static final String SCRIPT_NAME = "main update script";
    private static final String EMPTY_MD5 = "d41d8cd98f00b204e9800998ecf8427e";

    /**
     * 已确认的整包档案。2026-12-10 起**不再按唯一字节数放行**：AE4 与 AE5 同一平台、
     * 逻辑一致，不同版本或不同人编译出的包体大小会有差异，只要落在区间内即可；
     * 真正的完整性由分区表 / 脚本 / payload 结构检查判定，超出全部区间即视为截断或拼接。
     */
    public static final class PackProfile {

        /** 区间下界（含）。 */
        public final long minBytes;

        /** 区间上界（含）。 */
        public final long maxBytes;

        public final int partitions;

        public final int md5Points;

        public final String label;

        PackProfile(long minBytes, long maxBytes, int partitions, int md5Points, String label) {
            this.minBytes = minBytes;
            this.maxBytes = maxBytes;
            this.partitions = partitions;
            this.md5Points = md5Points;
            this.label = label;
        }

        /** 包体字节数是否落在此档案区间内。 */
        public boolean covers(long size) {
            return size >= minBytes && size <= maxBytes;
        }

        public String range() {
            return minBytes + "–" + maxBytes + " B";
        }
    }

    /** 实测过的整包字节数，保留给回归引用与人工比对（不再作为放行条件）。 */
    static final long AE5I_PACK_SIZE = 128094208L;
    static final long AE7_10061_SIZE = 126369792L; // 126369792 落在宽档内，靠 payload 结构判定
    static final long AE7_10048_SIZE = 132042752L;

    /** 平台下界：低于 80 MiB 视为截断/拼接或半包，直接拒绝。 */
    static final long MIN_PACK_BYTES = 80L * 1024 * 1024;

    /**
     * 档案按顺序匹配，区间互不重叠：AE4/AE5 平台在最宽档内（AE7 用同一族整包但 md5 校验点不同，
     * 由上界更大的一档覆盖），结构不符时后续检查会给出具体哪一项不行。
     */
    private static final PackProfile[] KNOWN_PACK_PROFILES = {
            new PackProfile(MIN_PACK_BYTES, 135L * 1024 * 1024, 19, 74,
                    "AE4/AE5 平台整车包（AE5i SW.1.00.56 / 1.01.15 档，≥80 MiB）"),
            new PackProfile(135L * 1024 * 1024 + 1L, 143L * 1024 * 1024, 19, 75,
                    "AE7 整车包（SW.1.00.48 原厂实测档）"),
    };

    /** 命中任一档案区间即表示尺寸合理；字节数不再要求与某次实测完全相等。 */
    public static PackProfile profileForSize(long size) {
        for (PackProfile p : KNOWN_PACK_PROFILES) {
            if (p.covers(size)) {
                return p;
            }
        }
        return null;
    }

    /** 尺寸判定失败时的说明：列平台区间与下界，不再罗列唯一字节数。 */
    private static String knownProfileRanges() {
        StringBuilder sb = new StringBuilder();
        for (PackProfile p : KNOWN_PACK_PROFILES) {
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(p.label).append(" ").append(p.range());
        }
        return sb.toString();
    }

    private static final int SQUASHFS_EXPORTABLE = 0x0100;
    private static final int SQUASHFS_NO_XATTRS = 0x0400;
    private static final int SQUASHFS_UNCOMPRESSED_IDS = 0x1000;

    private MeterPackVerify() {
    }

    public static final class Check {
        public final String name;
        public boolean ok;
        public String detail = "";

        Check(String name) {
            this.name = name;
        }

        public String line() {
            return (ok ? "  ✅ " : "  ❌ ") + name + (detail.isEmpty() ? "" : "  " + detail);
        }
    }

    public static final class Result {
        public String packMd5 = "";
        public long packSize;

        public String profileLabel = "";

        public String packVersion = "";

        public int targetSw = -1;
        public final List<Check> checks = new ArrayList<>();

        public final List<String> notes = new ArrayList<>();

        public boolean allOk() {
            for (Check c : checks) {
                if (!c.ok) {
                    return false;
                }
            }
            return !checks.isEmpty();
        }

        public int failedCount() {
            int n = 0;
            for (Check c : checks) {
                if (!c.ok) {
                    n++;
                }
            }
            return n;
        }

        public boolean willHalfBrick() {
            return !allOk();
        }

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("内层 GEMINI_PACK.BIN  ").append(packSize).append(" 字节\n");
            if (!profileLabel.isEmpty()) {
                sb.append("结构档案  ").append(profileLabel).append('\n');
            }
            if (!packVersion.isEmpty()) {
                sb.append("包内版本  ").append(packVersion).append('\n');
            }
            sb.append("内层 MD5  ").append(packMd5).append('\n');
            for (Check c : checks) {
                sb.append(c.line()).append('\n');
            }
            if (allOk()) {
                sb.append("\n✔ ").append(checks.size())
                        .append(" 项离线检查全过");
            } else {
                sb.append("\n✖ ").append(failedCount()).append(" 项检查不通过，禁止推送");
            }
            for (String n : notes) {
                sb.append('\n').append(n);
            }
            return sb.toString();
        }
    }

    public static boolean isRawPack(File f) {
        if (f == null || !f.isFile() || f.length() < 0x400) {
            return false;
        }
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            byte[] head = new byte[MAGIC.length()];
            raf.readFully(head);
            return MAGIC.equals(new String(head, java.nio.charset.StandardCharsets.ISO_8859_1));
        } catch (Exception e) {
            return false;
        }
    }

    public static Result verifyAny(File f, Progress progress) throws Exception {
        if (isRawPack(f)) {
            return verifyPack(f, progress);
        }
        return verifyZip(f, progress);
    }

    public static Result verifyZip(File zip, Progress progress) throws Exception {
        Result r = new Result();
        File pack = extractPack(zip);
        try {
            return verifyPack(pack, progress);
        } finally {
            if (pack != null) {

                pack.delete();
            }
        }
    }

    public interface Progress {
        void onStage(String line);
    }

    public static File extractInnerPack(File zipOrBin) throws Exception {
        if (isRawPack(zipOrBin)) {
            return zipOrBin;
        }
        return extractPack(zipOrBin);
    }

    private static File extractPack(File zip) throws Exception {
        ZipFile zf = new ZipFile(zip);
        try {
            ZipEntry pack = null;
            int fileEntries = 0;
            java.util.Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) {
                    continue;
                }
                fileEntries++;

                if (!"GEMINI_PACK.BIN".equals(e.getName())) {
                    throw new IllegalArgumentException("zip 含有非 GEMINI_PACK.BIN 文件：" + e.getName());
                }
                if (pack != null) {
                    throw new IllegalArgumentException("zip 含有重复的 GEMINI_PACK.BIN 条目");
                }
                if (e.getSize() < 0) {
                    throw new IllegalArgumentException("GEMINI_PACK.BIN 未提供有效的解压大小");
                }
                pack = e;
            }
            if (pack == null) {
                throw new IllegalArgumentException("zip 里没有 GEMINI_PACK.BIN —— 这不是整车升级包");
            }
            if (fileEntries != 1) {
                throw new IllegalArgumentException("zip 必须只有一个文件条目，实际 " + fileEntries + " 个");
            }
            if (profileForSize(pack.getSize()) == null) {
                throw new IllegalArgumentException("内层 GEMINI_PACK.BIN 是 " + pack.getSize()
                        + " 字节，超出已确认的整包区间（" + knownProfileRanges() + "）—— "
                        + (pack.getSize() < MIN_PACK_BYTES
                                ? "低于 " + (MIN_PACK_BYTES / (1024 * 1024)) + " MiB，包被截断或拼接；"
                                : "高于已确认上界，可能是别的平台或未被确认的新版本；")
                        + "确认合法后请在 KNOWN_PACK_PROFILES 补区间");
            }
            File out = File.createTempFile("ota_pack_", ".bin");
            InputStream in = zf.getInputStream(pack);
            java.io.OutputStream os = new java.io.FileOutputStream(out);
            try {
                byte[] buf = new byte[1 << 20];
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                }
            } finally {
                closeQuietly(os);
                closeQuietly(in);
            }
            return out;
        } finally {
            try {
                zf.close();
            } catch (Exception ignored) {
            }
        }
    }

    public static Result verifyPack(File pack, Progress progress) throws Exception {
        Result r = new Result();
        r.packSize = pack.length();

        PackProfile profile = profileForSize(r.packSize);
        if (profile == null) {
            throw new IllegalArgumentException("内层 GEMINI_PACK.BIN 是 " + r.packSize
                    + " 字节，超出已确认的整包区间（" + knownProfileRanges() + "）—— "
                    + (r.packSize < MIN_PACK_BYTES
                            ? "低于 " + (MIN_PACK_BYTES / (1024 * 1024)) + " MiB，包被截断或拼接；"
                            : "高于已确认上界，可能是别的平台或未被确认的新版本；")
                    + "确认合法后请在 KNOWN_PACK_PROFILES 补区间");
        }
        r.profileLabel = profile.label;
        java.io.RandomAccessFile f = new java.io.RandomAccessFile(pack, "r");
        try {

            byte[] head = new byte[0x400];
            f.seek(0);
            f.readFully(head);
            String magic = new String(head, 0, 6, java.nio.charset.StandardCharsets.ISO_8859_1);
            if (!MAGIC.equals(magic)) {
                throw new IllegalArgumentException("开头不是 GEMINI 魔数（读到「" + magic
                        + "」），这不是 GEMINI_PACK.BIN");
            }
            if (progress != null) {
                progress.onStage("verify: md5");
            }
            r.packMd5 = md5OfRange(f, 0, r.packSize);

            if (progress != null) {
                progress.onStage("verify: 1");
            }
            Check c1 = new Check("MD5SUM");
            String storedSum = ascii(head, MD5SUM_VAL_OFF, 32);
            r.checks.add(c1);
            if (progress != null) {
                progress.onStage("verify: 1");
            }
            String wantSum = md5OfRange(f, IMAGE_SKIP, r.packSize - IMAGE_SKIP);
            c1.ok = wantSum.equals(storedSum);
            c1.detail = c1.ok ? "OK " + storedSum : "存 " + storedSum + "  应为 " + wantSum;

            if (progress != null) {
                progress.onStage("verify: 2");
            }
            Check c2 = new Check("uImage CRC");
            r.checks.add(c2);
            int[] script = findMainScript(f, r.packSize);
            if (script == null) {
                c2.ok = false;
                c2.detail = "✖ 找不到 main update script uImage";
            } else {
                int hoff = script[0];
                int doff = script[1];
                int size = script[2];
                byte[] hdr = new byte[64];
                f.seek(hoff);
                f.readFully(hdr);
                long storedDcrc = be32(hdr, UIMAGE_DCRC_OFF);
                long calcDcrc = crc32OfRange(f, doff, size);
                long storedHcrc = be32(hdr, UIMAGE_HCRC_OFF);
                byte[] h0 = hdr.clone();
                java.util.Arrays.fill(h0, UIMAGE_HCRC_OFF, UIMAGE_HCRC_OFF + 4, (byte) 0);
                long calcHcrc = crc32(h0, 0, 64);
                boolean dOk = storedDcrc == calcDcrc;
                boolean hOk = storedHcrc == calcHcrc;
                c2.ok = dOk && hOk;
                c2.detail = String.format("dataCRC %08x/%08x%s headerCRC %08x/%08x%s",
                        storedDcrc, calcDcrc, dOk ? "✔" : " ✘", storedHcrc, calcHcrc, hOk ? "✔" : " ✘");
                if (!dOk) {
                    r.notes.add("★ dataCRC 不符 ⇒ U-Boot 会**拒执行 main 脚本**："
                            + "init 脚本照跑把分区擦了，main 不执行 ⇒ 只擦不写");
                }
            }

            if (progress != null) {
                progress.onStage("verify: 3");
            }
            Check c3 = new Check("分区表 MD5");
            r.checks.add(c3);
            TableResult t3 = checkPartitionTable(f, r.packSize);

            boolean countOk = t3.total == profile.partitions;
            boolean rangeOk = t3.oob == 0;
            c3.ok = t3.bad == 0 && countOk && rangeOk;
            StringBuilder d3 = new StringBuilder();
            d3.append(t3.bad == 0 ? "已识别 " + t3.total + " 项，MD5 全对"
                    : t3.bad + " / " + t3.total + " 项 MD5 不符");
            if (!countOk) {
                d3.append("；★ 识别数应为 ").append(profile.partitions)
                        .append("，实际 ").append(t3.total)
                        .append(" —— 包结构与档案（").append(profile.label)
                        .append("）不符，不能按本规则判定");
            }
            if (!rangeOk) {
                d3.append("；").append(t3.oob).append(" 项区间越界");
            }
            c3.detail = d3.toString();

            if (progress != null) {
                progress.onStage("verify: 4");
            }
            Check c4 = new Check("脚本 MD5");
            r.checks.add(c4);
            if (script == null) {
                c4.ok = false;
                c4.detail = "跳过（找不到脚本）";
            } else {
                ScriptResult t4 = checkScriptMd5s(f, script[1], script[2]);
                boolean c4count = t4.total == profile.md5Points;
                c4.ok = t4.bad == 0 && t4.oob == 0 && c4count;
                StringBuilder d4 = new StringBuilder();
                d4.append(t4.bad == 0 ? "已识别 " + t4.total + " 项，全对"
                        : t4.bad + " / " + t4.total + " 项不符");
                if (t4.oob > 0) {
                    d4.append("；").append(t4.oob).append(" 项区间越界");
                }
                if (!c4count) {
                    d4.append("；★ 校验点应为 ").append(profile.md5Points)
                            .append("，实际 ").append(t4.total)
                            .append(" —— 脚本结构可能已变，配对关系需重新分析");
                }
                if (t4.fatloads > t4.total) {
                    d4.append("；fatload ").append(t4.fatloads)
                            .append(" 个但只配对到 ").append(t4.total).append(" 个校验点");
                }
                c4.detail = d4.toString();
            }

            checkPayloads(r, f, progress);

            readPackVersion(r, f);
        } finally {
            try {
                f.close();
            } catch (Exception ignored) {
            }
        }
        return r;
    }

    private static void checkPayloads(Result r, java.io.RandomAccessFile f, Progress progress) {

        if (progress != null) {
            progress.onStage("verify: 5/6");
        }
        Check c5 = new Check("SPAPP 结构");
        r.checks.add(c5);
        try {
            long off = findPartitionOffset(f, "spapp.");
            if (off < 0) {
                c5.ok = false;
                c5.detail = "分区表里找不到 spapp.";
            } else {
                f.seek(IMAGE_SKIP + off);
                byte[] sb = new byte[96];
                f.readFully(sb);

                int magic = (int) le32(sb, 0);
                int inodes = (int) le32(sb, 4);
                int mkfsTime = (int) le32(sb, 8);
                int blockSize = (int) le32(sb, 12);
                int fragCount = (int) le32(sb, 16);
                int comp = le16(sb, 0x14);
                int blockLog = le16(sb, 0x16);
                int flags = le16(sb, 0x18);
                int idCount = le16(sb, 0x1A);
                int vmaj = le16(sb, 0x1C);
                int vmin = le16(sb, 0x1E);

                boolean magicOk = magic == 0x73717368;
                boolean verOk = vmaj == 4 && vmin == 0;
                boolean compOk = comp == 3;

                boolean nfsOff = (flags & SQUASHFS_EXPORTABLE) == 0;
                boolean noXattr = (flags & SQUASHFS_NO_XATTRS) != 0;
                StringBuilder d = new StringBuilder();
                d.append(magicOk ? "magic✔ " : String.format("magic✘%08x ", magic));
                d.append(verOk ? "4.0✔ " : String.format("版本 %d.%d✘ ", vmaj, vmin));
                d.append(compOk ? "LZO✔" : String.format("压缩码 %d✘(期望 3)", comp));
                d.append(" block=").append(blockSize).append("/log").append(blockLog);
                d.append(" inode=").append(inodes).append(" id=").append(idCount);
                d.append(" flags=").append(String.format("0x%04x", flags));
                d.append(nfsOff ? " NFS关✔" : " ★NFS开");
                d.append(noXattr ? " 无xattr✔" : " ★有xattr");
                d.append(" mkfs=").append(mkfsTime).append(" frag=").append(fragCount);
                c5.detail = d.toString();
                c5.ok = magicOk && verOk && compOk && nfsOff && noXattr;
                if (!c5.ok) {
                    r.notes.add("★ SPAPP superblock 与原厂不符（"
                            + (magicOk ? "" : "magic; ")
                            + (verOk ? "" : "版本; ")
                            + (compOk ? "" : "压缩格式; ")
                            + (nfsOff ? "" : "NFS导出位; ")
                            + (noXattr ? "" : "xattr; ")
                            + "）⇒ 刷完 Android 可能挂载失败 / 可执行文件失 +x");
                }
            }
        } catch (Exception e) {
            c5.ok = false;
            c5.detail = "读取失败：" + e;
        }

        Check c6 = new Check("GD32 结构");
        r.checks.add(c6);
        try {
            long off = findPartitionOffset(f, "GD32_APP");
            if (off < 0) {
                c6.ok = false;
                c6.detail = "分区表里找不到 GD32_APP";
                return;
            }
            long len = findPartitionLen(f, "GD32_APP");
            f.seek(IMAGE_SKIP + off);
            byte[] buf = new byte[(int) len];
            f.readFully(buf);
            SRecord sr = verifySRecords(buf);
            StringBuilder d = new StringBuilder();
            d.append("S0=").append(sr.s0).append(" S3=").append(sr.s3)
                    .append(" S7=").append(sr.s7).append(" 共 ").append(sr.total);
            if (sr.bad > 0) {
                d.append("；").append(sr.bad).append(" 条校验和/长度不符");
            }
            if (sr.dataBytes > 0) {
                d.append("；覆盖 ").append(sr.dataBytes).append(" 字节数据");
            }
            c6.detail = d.toString();
            c6.ok = sr.bad == 0 && sr.s0 == 1 && sr.s7 == 1 && sr.s3 > 0;
            for (String nt : sr.notes) {
                r.notes.add("GD32：" + nt);
            }
            if (!c6.ok) {
                r.notes.add("★ GD32_APP S-record 结构异常 ⇒ 仪表 MCU 编程会拿到垃圾数据");
            }
        } catch (Exception e) {
            c6.ok = false;
            c6.detail = "读取失败：" + e;
        }
    }

    private static void readPackVersion(Result r, java.io.RandomAccessFile f) {
        try {
            long off = findPartitionOffset(f, "version_info");
            if (off < 0) {
                return;
            }
            f.seek(IMAGE_SKIP + off);
            byte[] buf = new byte[512];
            f.readFully(buf);
            String s = new String(buf, java.nio.charset.StandardCharsets.ISO_8859_1);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("CustomerVersion=\"([^\"]+)\"").matcher(s);
            if (m.find()) {
                r.packVersion = m.group(1);
                r.targetSw = parseTargetSw(r.packVersion);
            }
        } catch (Exception ignored) {

        }
    }

    private static int parseTargetSw(String v) {
        if (v == null) {
            return -1;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^SW\\.[0-9]+\\.[0-9]+\\.([0-9]+)").matcher(v);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    private static long findPartitionOffset(java.io.RandomAccessFile f, String name)
            throws Exception {
        for (int i = 0; ; i++) {
            int base = TABLE_START + i * ENTRY_SIZE;
            byte[] ent = new byte[ENTRY_SIZE];
            try {
                f.seek(base);
                f.readFully(ent);
            } catch (Exception e) {
                return -1;
            }
            int z = 0;
            while (z < NAME_LEN && ent[z] != 0) {
                z++;
            }
            if (z == 0) {
                return -1;
            }
            String n = new String(ent, 0, z, java.nio.charset.StandardCharsets.ISO_8859_1);
            if (name.equals(n)) {
                return le32(ent, ENTRY_OFF_OFF);
            }
        }
    }

    private static long findPartitionLen(java.io.RandomAccessFile f, String name) throws Exception {
        for (int i = 0; ; i++) {
            int base = TABLE_START + i * ENTRY_SIZE;
            byte[] ent = new byte[ENTRY_SIZE];
            try {
                f.seek(base);
                f.readFully(ent);
            } catch (Exception e) {
                return 0;
            }
            int z = 0;
            while (z < NAME_LEN && ent[z] != 0) {
                z++;
            }
            if (z == 0) {
                return 0;
            }
            String n = new String(ent, 0, z, java.nio.charset.StandardCharsets.ISO_8859_1);
            if (name.equals(n)) {
                return le32(ent, ENTRY_LEN_OFF);
            }
        }
    }

    private static final class SRecord {
        int s0, s3, s7;
        int total;
        int bad;

        long dataBytes;

        final List<String> notes = new ArrayList<>();

        void addNote(String s) {
            if (notes.size() < 4) {
                notes.add(s);
            }
        }
    }

    private static SRecord verifySRecords(byte[] data) {
        SRecord r = new SRecord();
        int i = 0;
        int n = data.length;
        while (i < n) {

            while (i < n && (data[i] == '\r' || data[i] == '\n' || data[i] == ' '
                    || data[i] == '\t')) {
                i++;
            }
            if (i >= n) {
                break;
            }
            if (data[i] == 0) {

                int j = i;
                while (j < n && data[j] == 0) {
                    j++;
                }
                if (j >= n) {
                    break;
                }
                r.total++;
                r.bad++;
                r.addNote("S7 结束行之后出现非 NUL 数据（偏移 " + i + "）");
                i = j;
                continue;
            }
            if (data[i] != 'S') {
                r.total++;
                r.bad++;
                while (i < n && data[i] != '\n') {
                    i++;
                }
                continue;
            }
            int lineEnd = i;
            while (lineEnd < n && data[lineEnd] != '\n' && data[lineEnd] != '\r') {
                lineEnd++;
            }
            int type = (i + 1 < n) ? hexVal(data[i + 1]) : -1;

            int count = (i + 3 < n) ? ((hexVal(data[i + 2]) << 4) | hexVal(data[i + 3])) : -1;

            if (type < 0 || count < 1 || (lineEnd - i) != 4 + count * 2) {
                r.total++;
                r.bad++;
                i = lineEnd;
                continue;
            }

            int sum = 0;
            boolean parseOk = true;
            for (int k = 0; k < count + 1; k++) {
                int pos = i + 2 + k * 2;
                if (pos + 1 >= n) {
                    parseOk = false;
                    break;
                }
                int hi = hexVal(data[pos]);
                int lo = hexVal(data[pos + 1]);
                if (hi < 0 || lo < 0) {
                    parseOk = false;
                    break;
                }
                sum += (hi << 4) | lo;
            }
            if (!parseOk || (sum & 0xFF) != 0xFF) {
                r.bad++;
            }
            r.total++;
            if (type == 0) {
                r.s0++;
            } else if (type == 3) {
                r.s3++;

                if (count >= 5) {
                    r.dataBytes += (count - 5);
                }
            } else if (type == 7) {
                r.s7++;
            }
            i = lineEnd;
        }
        return r;
    }

    private static int hexVal(byte c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    private static final class TableResult {
        int total;
        int bad;
        int oob;
    }

    private static TableResult checkPartitionTable(java.io.RandomAccessFile f, long packSize)
            throws Exception {
        TableResult r = new TableResult();
        for (int i = 0; ; i++) {
            int base = TABLE_START + i * ENTRY_SIZE;
            if (base + ENTRY_SIZE > packSize) {
                break;
            }
            byte[] ent = new byte[ENTRY_SIZE];
            f.seek(base);
            f.readFully(ent);
            int z = 0;
            while (z < NAME_LEN && ent[z] != 0) {
                z++;
            }
            if (z == 0) {
                break;
            }
            String name = new String(ent, 0, z, java.nio.charset.StandardCharsets.ISO_8859_1);
            String stored = ascii(ent, ENTRY_MD5_OFF, 32);
            long off = le32(ent, ENTRY_OFF_OFF);
            long len = le32(ent, ENTRY_LEN_OFF);
            r.total++;
            if (len == 0) {

                if (!EMPTY_MD5.equals(stored)) {
                    r.bad++;
                }
                continue;
            }
            long s = off + IMAGE_SKIP;
            if (off < 0 || len < 0 || s + len > packSize) {
                r.oob++;
                continue;
            }
            if (!md5OfRange(f, s, len).equals(stored)) {
                r.bad++;
            }
        }
        return r;
    }

    private static final class ScriptResult {
        int total;
        int bad;
        int oob;
        int fatloads;
    }

    private static ScriptResult checkScriptMd5s(java.io.RandomAccessFile f, int doff, int size)
            throws Exception {
        ScriptResult r = new ScriptResult();
        byte[] script = new byte[size];
        f.seek(doff);
        f.readFully(script);
        String s = new String(script, java.nio.charset.StandardCharsets.ISO_8859_1);

        java.util.regex.Matcher mo = java.util.regex.Pattern
                .compile("isp_image_header_offset \\+ (0x[0-9A-Fa-f]+)").matcher(s);
        List<int[]> writes = new ArrayList<>();
        while (mo.find()) {
            writes.add(new int[]{mo.start(), (int) Long.parseLong(mo.group(1).substring(2), 16)});
        }
        java.util.regex.Matcher ms = java.util.regex.Pattern
                .compile("fatload \\$isp_if \\$isp_dev \\$isp_ram_addr "
                        + "\\$isp_update_file_name (0x[0-9A-Fa-f]+)").matcher(s);
        List<int[]> sizes = new ArrayList<>();
        while (ms.find()) {
            sizes.add(new int[]{ms.start(), (int) Long.parseLong(ms.group(1).substring(2), 16)});
        }
        java.util.regex.Matcher mm = java.util.regex.Pattern
                .compile("if test \"\\$md5sum_value\" = ([0-9a-f]{32})").matcher(s);
        List<String> md5vals = new ArrayList<>();
        while (mm.find()) {
            md5vals.add(mm.group(1));
        }
        r.fatloads = sizes.size();
        if (md5vals.isEmpty() || sizes.isEmpty()) {
            return r;
        }

        int total = Math.min(md5vals.size(), sizes.size());
        r.total = total;
        for (int i = 0; i < total; i++) {
            int of = i < writes.size() ? writes.get(i)[1] : sizes.get(i)[1];
            int sz = sizes.get(i)[1];
            long start = IMAGE_SKIP + of;
            if (start < 0 || start + sz > f.length()) {
                r.oob++;
                continue;
            }
            if (!md5OfRange(f, start, sz).equals(md5vals.get(i))) {
                r.bad++;
            }
        }
        return r;
    }

    private static int[] findMainScript(java.io.RandomAccessFile f, long packSize)
            throws Exception {
        byte[] marker = new byte[] {0x27, 0x05, 0x19, 0x56};
        int window = 1 << 20;
        long pos = 0;
        while (pos < packSize) {
            f.seek(pos);
            int want = (int) Math.min(window, packSize - pos);
            if (want <= 0) {
                break;
            }
            byte[] buf = new byte[want];
            f.readFully(buf);
            for (int i = 0; i + 64 <= want; i++) {
                if (buf[i] != marker[0] || buf[i + 1] != marker[1]
                        || buf[i + 2] != marker[2] || buf[i + 3] != marker[3]) {
                    continue;
                }
                String name = ascii(buf, i + UIMAGE_NAME_OFF, UIMAGE_NAME_LEN).trim();
                if (!SCRIPT_NAME.equals(name)) {
                    continue;
                }
                long size = be32(buf, i + UIMAGE_SIZE_OFF);
                long dataOff = pos + i + 64;
                if (size <= 0 || dataOff + size > packSize) {
                    continue;
                }
                return new int[]{(int) (pos + i), (int) dataOff, (int) size};
            }
            pos += Math.max(1, want - 64);
        }
        return null;
    }

    private static String md5OfRange(java.io.RandomAccessFile f, long off, long len)
            throws Exception {
        return digestOfRange(f, off, len, "MD5");
    }

    private static String digestOfRange(java.io.RandomAccessFile f, long off, long len,
                                        String algorithm) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance(algorithm);
        f.seek(off);
        byte[] buf = new byte[1 << 20];
        long left = len;
        while (left > 0) {
            int n = (int) Math.min(buf.length, left);
            f.readFully(buf, 0, n);
            md.update(buf, 0, n);
            left -= n;
        }
        return hex(md.digest());
    }

    private static long crc32OfRange(java.io.RandomAccessFile f, long off, long len)
            throws Exception {
        CRC32 crc = new CRC32();
        f.seek(off);
        byte[] buf = new byte[1 << 20];
        long left = len;
        while (left > 0) {
            int n = (int) Math.min(buf.length, left);
            f.readFully(buf, 0, n);
            crc.update(buf, 0, n);
            left -= n;
        }
        return crc.getValue();
    }

    private static long crc32(byte[] b, int off, int len) {
        CRC32 crc = new CRC32();
        crc.update(b, off, len);
        return crc.getValue();
    }

    private static long be32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private static long le32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    private static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static String ascii(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) {
            end++;
        }
        return new String(b, off, end - off, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xF, 16));
            sb.append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    public static String quickInnerMd5(File zip) {
        try {
            ZipFile zf = new ZipFile(zip);
            try {
                java.util.Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    if (!e.isDirectory()
                            && e.getName().toUpperCase().endsWith("GEMINI_PACK.BIN")) {
                        InputStream in = zf.getInputStream(e);
                        try {
                            java.security.MessageDigest md =
                                    java.security.MessageDigest.getInstance("MD5");
                            byte[] buf = new byte[1 << 20];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                md.update(buf, 0, n);
                            }
                            return hex(md.digest());
                        } finally {
                            closeQuietly(in);
                        }
                    }
                }
            } finally {
                closeQuietly(zf);
            }
        } catch (Exception e) {
            return "md5fail:" + e;
        }
        return "no-pack";
    }
}
