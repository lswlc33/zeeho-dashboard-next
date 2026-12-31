package io.github.lswlc33.zeehowebnext;

import org.json.JSONObject;

/** 高德身份由构建环境注入；未配置时明确返回不可用，不读取其他 App。 */
final class AmapIdentity {
    static final String PACKAGE = BuildConfig.AMAP_PACKAGE_NAME;
    static final String NINEBOT_PACKAGE = BuildConfig.NINEBOT_AMAP_PACKAGE_NAME;
    private static final int VERSION = 1;

    private AmapIdentity() {
    }

    /** 默认身份用于地址查询和 Java/JS 旧桥；几何源固定用 AMAP_*。 */
    static String read() {
        return read(CouiMapProvider.AMAP2);
    }

    /** 按地图源选择成套身份，返回既有 {ok,version,key,identity,error} 契约，不记录配置值。 */
    static String read(String provider) {
        JSONObject out = new JSONObject();
        try {
            boolean ninebot = CouiMapProvider.AMAP3.equals(provider);
            String key = ninebot ? BuildConfig.NINEBOT_AMAP_API_KEY : BuildConfig.AMAP_API_KEY;
            String identity = ninebot ? BuildConfig.NINEBOT_AMAP_APP_IDENTITY : BuildConfig.AMAP_APP_IDENTITY;
            String pkg = ninebot ? NINEBOT_PACKAGE : PACKAGE;
            boolean available = !key.isEmpty() && !identity.isEmpty() && !pkg.isEmpty();
            return out.put("ok", available).put("version", VERSION)
                    .put("key", available ? key : "").put("identity", available ? identity : "")
                    .put("error", available ? "" : "unavailable").toString();
        } catch (Throwable ignored) {
            return "";
        }
    }
}
