package io.github.lswlc33.zeehowebnext;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.List;

public final class MeterPackProfileContract {

    private static int checks;

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final long MIB = 1024L * 1024L;
    private static final long BELOW_MIN = 80L * MIB - 1;
    private static final long AT_MIN = 80L * MIB;
    private static final long UPPER_MAX = 143L * MIB;

    private static boolean verify(String script) throws Exception {
        var path = Files.createTempFile("meter-blocks", ".bin");
        try (var file = new RandomAccessFile(path.toFile(), "rw")) {
            file.writeBytes(script);
            file.seek(0x400);
            file.writeBytes("abc");
            var result = new MeterPackVerify.Check("script");
            MeterPackVerify.checkScriptMd5s(file, 0, script.length(), List.of(
                    new MeterPackVerify.Partition(0, 2, false),
                    new MeterPackVerify.Partition(2, 1, true)), result);
            return result.ok;
        } finally {
            Files.delete(path);
        }
    }

    public static void main(String[] args) throws Exception {
        String first = "isp_image_header_offset + 0x0\nfatload $isp_if $isp_dev $isp_ram_addr $isp_update_file_name 0x1 $isp_update_file_offset\n";
        String second = first.replace("+ 0x0", "+ 0x1");
        String mcu = first.replace("+ 0x0", "+ 0x2").replace("$isp_ram_addr ", "$isp_ram_addr2 ");
        String hash = "md5sum $isp_ram_addr 0x1 md5sum_value\nif test \"$md5sum_value\" = ";
        String a = hash + "0cc175b9c0f1b6a831c399e269772661\n";
        String b = hash + "92eb5ffee6ae2fec3ad71c777531578f\n";
        String valid = first + second + a + b + mcu;
        check(verify(valid), "可按分区拆成多个分块");
        check(verify(first.replace("0x1", "0x2") + hash.replace("0x1", "0x2") +
                "187ef4436122d1cc2f40dc2b92f0eba0\n" + mcu), "同一分区可整块校验");
        check(!verify(first + a + mcu), "拒绝不完整覆盖");
        check(!verify(first + first + a + a + mcu), "拒绝重叠分块");
        check(!verify(first + second + a + mcu), "拒绝缺少摘要");
        check(!verify(first + second + b + a + mcu), "拒绝摘要错位");
        check(!verify(first.replace("0x1", "0x3") + a + mcu), "拒绝跨分区读取");
        check(!verify(valid + a), "拒绝多余摘要");
        check(!verify(valid + first), "拒绝多余读取");
        check(!verify(first + second + a + b), "拒绝遗漏 MCU 读取");

        // 实测过的 AE4/AE5 整包（不同版本编译结果）都落在同一区间内。
        check(MeterPackVerify.profileForSize(128094208L) != null, "SW.1.01.15 实测包应放行");
        check(MeterPackVerify.profileForSize(128094208L + 4096L) != null, "同平台更大整包应放行");
        check(MeterPackVerify.profileForSize(120L * MIB) != null, "同平台 120 MiB 整包应放行");
        check(MeterPackVerify.profileForSize(AT_MIN) != null, "下界 80 MiB 应放行");
        check(MeterPackVerify.profileForSize(UPPER_MAX) != null, "上界 143 MiB 应放行");
        check(MeterPackVerify.profileForSize(MeterPackVerify.AE7_10061_SIZE) != null, "AE7 10061 包应命中区间");
        check(MeterPackVerify.profileForSize(MeterPackVerify.AE7_10048_SIZE) != null, "AE7 10048 包应命中区间");

        // 过小或过大：截断、拼接、半包或其它平台的包一律拒绝。
        check(MeterPackVerify.profileForSize(BELOW_MIN) == null, "80 MiB 以下必须拒绝");
        check(MeterPackVerify.profileForSize(64L * MIB) == null, "64 MiB 必须拒绝");
        check(MeterPackVerify.profileForSize(0L) == null, "空包必须拒绝");
        check(MeterPackVerify.profileForSize(UPPER_MAX + 1L) == null, "超过上界必须拒绝");

        // 区间互不重叠，按顺序匹配即可给出唯一档案。
        int covered = 0;
        for (long size : new long[] {AT_MIN, 100L * MIB, 128094208L, 134L * MIB, 136L * MIB, 140L * MIB}) {
            MeterPackVerify.PackProfile profile = MeterPackVerify.profileForSize(size);
            check(profile != null, "区间内字节数必须命中：" + size);
            check(profile.covers(size), "档案必须覆盖该字节数：" + size);
            covered++;
        }
        check(covered == 6, "区间样例应全部命中");

        System.out.println("MeterPackProfileContract passed: " + checks + " checks");
    }
}
