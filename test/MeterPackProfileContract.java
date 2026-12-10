package io.github.lswlc33.zeehowebnext;

// 合成字节数验证 MeterPackVerify 的平台区间判定：不构造真实整包、不读取用户文件。
// 运行：node test/coui-meter-pack-profile-contract.mjs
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

    public static void main(String[] args) {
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

        System.out.println("MeterPackProfileContract passed: " + checks + " size/band checks (no real pack needed)");
    }
}
