package io.github.lswlc33.zeehowebnext

import org.json.JSONObject

/** 只展示当前账号成功取得的本人档案，与账号命名策略共用字段和身份判定。 */
internal object CouiProfilePolicy {
    fun parse(reply: CouiReply?, expectedUid: String): JSONObject {
        val verifiedReply = reply ?: return JSONObject()
        val layers = ownLayers(verifiedReply, expectedUid) ?: return JSONObject()
        // 外层先填，内层本人档案覆盖；不把包装对象本身当作字符串显示。
        val profile = JSONObject()
        layers.asReversed().forEach { value ->
            value.keys().forEach { key ->
                val field = value.opt(key)
                when (field) {
                    is String -> cleanText(field)?.let { profile.put(key, it) }
                    is Number -> if (key !in listOf("avatar", "signature", "nickName", "nickname", "userName", "username")) {
                        profile.put(key, field)
                    }
                }
            }
        }
        CouiAccountNamePolicy.username(reply, expectedUid).takeIf { it.isNotEmpty() }
            ?.let { profile.put("nickName", it) }
        return profile
    }

    /** Reads the account-owned avatar field without treating a profile record id as the account UID. */
    fun avatarUrl(reply: CouiReply?, expectedUid: String): String {
        val layers = ownLayers(reply, expectedUid) ?: return ""
        return layers.asReversed().asSequence()
            .mapNotNull { value -> cleanText(value.opt("avatar") as? String) }
            .firstOrNull().orEmpty()
    }

    private fun ownLayers(reply: CouiReply?, expectedUid: String): List<JSONObject>? {
        if (reply?.ok != true || reply.auth || expectedUid.isBlank()) return null
        val root = reply.data as? JSONObject ?: return null
        val layers = ArrayList<JSONObject>()
        fun collect(value: JSONObject, depth: Int) {
            if (depth < 4) listOf("userInfo", "data").forEach { key ->
                value.optJSONObject(key)?.let { collect(it, depth + 1) }
            }
            layers += value
        }
        collect(root, 0)
        if (layers.any { value -> listOf("uid", "userId", "userid").any { key ->
            value.has(key) && !value.isNull(key) && CouiCredentials.normalizeUid(value.opt(key)) != expectedUid
        } }) return null
        return layers
    }

    private fun cleanText(value: String?): String? = value?.trim()?.takeIf { text ->
        text.isNotEmpty() && !text.equals("null", true) && text.none { it.code < 32 || it.code == 127 }
    }
}
