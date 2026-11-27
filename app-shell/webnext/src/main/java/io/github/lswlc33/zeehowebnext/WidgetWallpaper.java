package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.os.Build;

/**
 * 只读系统壁纸主色，用来在低不透明度卡片上决定文字该取深色还是浅色。
 *
 * 为什么需要：半透明卡片只有 25% 不透明时，卡面颜色基本由壁纸决定 ——
 * 白卡压在深色壁纸上大约合成到 #404040（必须浅字），压在浅色壁纸上几乎全白（必须深字）。
 * 只按用户选的白/黑底色猜，总有一种壁纸会出现"白底白字"。
 *
 * 只用反射拿 WallpaperManager/WallpaperColors：这是纯只读的辅助信息，
 * 版本差异、动态壁纸、ROM 拒绝都必须降级到"读不到"，不能因为多一个编译期符号
 * 让离线边界回归和低版本设备一起失败。全部计算只用 java.*。
 */
final class WidgetWallpaper {

    /** 与半透明卡片一致的叠色不透明度。 */
    static final float VEIL_ALPHA = 0.25f;

    private static volatile int wallpaperColor;
    private static volatile boolean hasColor;
    private static volatile int cachedWallpaperId = Integer.MIN_VALUE;
    private static volatile long readAt;
    private static volatile long retryAt;
    private static final long TTL_MS = 5 * 60_000L;
    private static final long RETRY_MS = 60_000L;

    private WidgetWallpaper() {}

    /** Settings returned from the system wallpaper picker: do not keep the old five-minute color. */
    static synchronized void invalidate() {
        readAt = 0;
        retryAt = 0;
        hasColor = false;
        cachedWallpaperId = Integer.MIN_VALUE;
    }

    /**
     * 卡片上该用浅色文字吗。
     *
     * @param veilWhite true = 半透明白卡（往白色方向叠），false = 半透明黑卡
     */
    static boolean prefersLightText(Context c, boolean veilWhite) {
        int wall = primaryColor(c);
        if (!hasColor) {
            // 读不到就按用户选择的底色同侧假设：白卡预期浅壁纸、黑卡预期深壁纸。
            return !veilWhite;
        }
        int card = composite(veilWhite ? 0xFFFFFFFF : 0xFF000000, wall, VEIL_ALPHA);
        // 黑字白字哪个对比高就用哪个，避免在中等亮度上凭阈值猜错。
        return contrast(0xFFFFFFFF, card) >= contrast(0xFF000000, card);
    }

    /** 壁纸主色；读取失败返回 0 且 hasColor=false。 */
    private static int primaryColor(Context c) {
        long now = System.currentTimeMillis();
        if (hasColor && now - readAt < TTL_MS) return wallpaperColor;
        if (now < retryAt) return hasColor ? wallpaperColor : 0;
        try {
            Integer value = Build.VERSION.SDK_INT >= 27 ? readWallpaperColor(c) : null;
            if (value == null) {
                retryAt = now + RETRY_MS;
                return hasColor ? wallpaperColor : 0;
            }
            wallpaperColor = value;
            hasColor = true;
            readAt = now;
            return wallpaperColor;
        } catch (Throwable ignored) {
            // 动态壁纸、权限、服务异常一律当作"读不到"，只降级、不中断绘制。
            retryAt = now + RETRY_MS;
        }
        return hasColor ? wallpaperColor : 0;
    }

    /** 反射读 WallpaperColors.getPrimaryColor()；任何一层缺失都返回 null。 */
    private static Integer readWallpaperColor(Context c) {
        try {
            Class<?> managerClass = Class.forName("android.app.WallpaperManager");
            Object manager = managerClass.getMethod("getInstance", Context.class).invoke(null, c);
            if (manager == null) return null;
            int flagSystem = managerClass.getField("FLAG_SYSTEM").getInt(null);
            try {
                Object id = managerClass.getMethod("getWallpaperId", int.class).invoke(manager, flagSystem);
                if (id instanceof Integer && hasColor && (Integer) id == cachedWallpaperId
                        && nowCached()) return wallpaperColor;
                if (id instanceof Integer) cachedWallpaperId = (Integer) id;
            } catch (Throwable ignored) {
                // 个别 ROM 不实现 getWallpaperId，继续读颜色。
            }
            Object colors = managerClass.getMethod("getWallpaperColors", int.class)
                .invoke(manager, flagSystem);
            if (colors == null) return null;
            Object primary = colors.getClass().getMethod("getPrimaryColor").invoke(colors);
            if (primary == null) return null;
            Object argb = primary.getClass().getMethod("toArgb").invoke(primary);
            return argb instanceof Integer ? (Integer) argb : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean nowCached() {
        return System.currentTimeMillis() - readAt < TTL_MS;
    }

    /** 在 sRGB 空间按 alpha 合成前景色，与 drawable 的实际叠加口径一致。 */
    static int composite(int veil, int under, float alpha) {
        int a = Math.round(alpha * 255);
        int r = (red(veil) * a + red(under) * (255 - a)) / 255;
        int g = (green(veil) * a + green(under) * (255 - a)) / 255;
        int b = (blue(veil) * a + blue(under) * (255 - a)) / 255;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** WCAG 相对亮度（0..1）。 */
    static double luminance(int color) {
        return 0.2126 * linear(red(color)) + 0.7152 * linear(green(color)) + 0.0722 * linear(blue(color));
    }

    static double contrast(int fg, int bg) {
        double x = luminance(fg), y = luminance(bg);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    private static int red(int c) { return (c >> 16) & 0xFF; }
    private static int green(int c) { return (c >> 8) & 0xFF; }
    private static int blue(int c) { return c & 0xFF; }

    private static double linear(int channel) {
        double v = channel / 255.0;
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }
}
