package io.github.lswlc33.zeehowebnext;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.json.JSONObject;

/**
 * 高德逆地理所需的固定身份（编译期内嵌，运行时不读任何外部 App）。
 *
 * <p>为什么内嵌而不是运行时读：官方 Key 是 Android 平台 Key，绑定的是「证书 SHA-1 + 包名」，
 * 服务端校验的是这两个常量拼出的 scode；它们不随设备变化。运行时去查 PackageManager 既要求
 * 官方 App 已安装、又会被包可见性拦住，还要额外申请读取签名的权限。这里一次性固化。
 *
 * <p>风险与维护：官方换证书或换 Key 后必须同步更新常量，否则服务端返回 10008。
 * 值属于应用标识，不含用户凭据；但仍不打印、不写日志、不落盘。
 */
final class AmapIdentity {

    /** 官方极核 App 的包名（scode 身份的后半段）。 */
    static final String PACKAGE = "com.cfmoto";

    /** Base64 仅避免明文直接出现；是可逆编码，不提供保密性。与 iOS 壳保持同一身份。 */
    private static final String KEY_BASE64 = "NjhmZmU1ZmUwNDQxMzcwMjRmMGM4ODIzMDE5MTJkMTc=";
    private static final String IDENTITY_BASE64 = "QTk6RTc6NkM6MkM6MEY6N0Q6RDE6MjA6OEI6NDQ6NjQ6QzQ6QTc6QkE6Q0M6MDE6MEM6OEQ6MTA6Nzc6Y29tLmNmbW90bw==";

    private static final int VERSION = 1;

    private AmapIdentity() {
    }

    /**
     * 返回 {ok,version,key,identity,error}。身份是编译期常量，不存在读取失败分支；
     * 保留 JSON 形态是为了让网页沿用同一份解析（将来若换回动态读取也不必改网页）。
     */
    static String read() {
        JSONObject out = new JSONObject();
        try {
            String key = new String(Base64.getDecoder().decode(KEY_BASE64), StandardCharsets.UTF_8);
            String identity = new String(Base64.getDecoder().decode(IDENTITY_BASE64), StandardCharsets.UTF_8);
            return out.put("ok", true).put("version", VERSION)
                    .put("key", key).put("identity", identity).put("error", "").toString();
        } catch (Throwable t) {
            // JSONObject.put 在正常输入下不会失败；兜底也只回稳定短码，不带异常原文。
            try {
                return out.put("ok", false).put("version", VERSION)
                        .put("key", "").put("identity", "").put("error", "unavailable").toString();
            } catch (Throwable ignore) {
                return "";
            }
        }
    }
}
