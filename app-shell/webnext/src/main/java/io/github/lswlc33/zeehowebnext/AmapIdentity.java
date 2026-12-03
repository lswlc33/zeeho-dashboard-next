package io.github.lswlc33.zeehowebnext;

import org.json.JSONObject;

/** 高德身份由构建环境注入；未配置时明确返回不可用，不读取其他 App。 */
final class AmapIdentity {
    static final String PACKAGE = BuildConfig.AMAP_PACKAGE_NAME;
    private static final int VERSION = 1;

    private AmapIdentity() {
    }

    /** 返回既有 {ok,version,key,identity,error} 契约，不记录配置值。 */
    static String read() {
        JSONObject out = new JSONObject();
        try {
            String key = BuildConfig.AMAP_API_KEY;
            String identity = BuildConfig.AMAP_APP_IDENTITY;
            boolean available = !key.isEmpty() && !identity.isEmpty() && !PACKAGE.isEmpty();
            return out.put("ok", available).put("version", VERSION)
                    .put("key", available ? key : "").put("identity", available ? identity : "")
                    .put("error", available ? "" : "unavailable").toString();
        } catch (Throwable ignored) {
            return "";
        }
    }
}
