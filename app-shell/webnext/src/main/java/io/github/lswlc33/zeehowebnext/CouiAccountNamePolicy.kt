package io.github.lswlc33.zeehowebnext

import org.json.JSONObject

/** 仅解析当前凭据成功取得的档案；显示名保留明确备注，自动用户名随档案更新。 */
internal object CouiAccountNamePolicy {
    private val wrappers = listOf("userInfo", "data")
    private val identityKeys = listOf("uid", "userId", "userid", "id")
    private val nameKeys = listOf("nickName", "nickname", "userName", "username")

    fun username(reply: CouiReply, expectedUid: String): String {
        if (!reply.ok || reply.auth || expectedUid.isBlank()) return ""
        val root = reply.data as? JSONObject ?: return ""
        val profiles = ArrayList<JSONObject>()
        fun collect(value: JSONObject, depth: Int) {
            if (depth < 4) wrappers.forEach { key -> value.optJSONObject(key)?.let { collect(it, depth + 1) } }
            profiles += value
        }
        collect(root, 0)
        // 响应可不回传 UID；一旦明确回传，则所有已知档案层都必须与请求 UID 相符。
        if (profiles.any { profile -> identityKeys.any { key ->
            profile.has(key) && !profile.isNull(key) && CouiCredentials.normalizeUid(profile.opt(key)) != expectedUid
        } }) return ""
        return profiles.firstNotNullOfOrNull { profile ->
            nameKeys.firstNotNullOfOrNull { key -> clean(profile.opt(key) as? String).takeIf { it.isNotEmpty() } }
        }.orEmpty()
    }

    fun confirm(account: CouiAccount, username: String, explicitName: String = ""): CouiAccount {
        val confirmed = clean(username)
        val explicit = clean(explicitName)
        val name = when {
            explicit.isNotEmpty() -> explicit // 显式 name 参数沿用用户备注语义。
            confirmed.isEmpty() -> account.name
            account.name.isBlank() || account.name == account.confirmedName -> confirmed
            else -> account.name // 缺少来源的旧版非空名称按备注保留。
        }
        return account.copy(name = name, confirmedName = confirmed.ifEmpty { account.confirmedName })
    }

    // 名称是档案元数据；只有 id/token/UID 决定响应是否还属于捕获的账号。
    fun sameIdentity(left: CouiAccount?, right: CouiAccount?): Boolean =
        if (left == null || right == null) left == null && right == null
        else left.id == right.id && left.token == right.token && left.userid == right.userid

    private fun clean(value: String?): String = value?.trim()?.takeIf { text ->
        text.isNotEmpty() && !text.equals("null", ignoreCase = true) && text.none { it.code < 32 || it.code == 127 }
    }?.take(80).orEmpty()
}
