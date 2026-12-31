package io.github.lswlc33.zeehowebnext;

import org.json.JSONArray;
import org.json.JSONObject;

/** 协议研究尚缺关键输入；系统配对成功也不能越过这个车辆注册/自动解锁闸门。 */
final class InductiveProtocol {
    private InductiveProtocol() { }

    static boolean verified(int generation) {
        // 没有已验证 driver，所有代际一律拒绝，不能用空实现冒充注册成功。
        return false;
    }

    static String unavailableReason(int generation) {
        return generation >= 1 && generation <= 3 ? "protocol_unverified" : "unsupported_generation";
    }

    static JSONObject capabilities() {
        try {
            return new JSONObject().put("protocolVersion", 1).put("protocolVerified", false)
                .put("automaticUnlock", false).put("vehicleRegistration", false)
                .put("generations", new JSONArray().put(1).put(2).put(3))
                .put("missing", new JSONArray().put("frame_crc").put("authentication_encoding")
                    .put("pairing_sequence").put("device_identity"));
        } catch (Exception impossible) {
            throw new IllegalStateException("inductive_json_error");
        }
    }
}
