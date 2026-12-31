package io.github.lswlc33.zeehowebnext

import org.json.JSONObject

internal enum class CouiMessageWriteResult { NONE, VERIFIED, FAILED, UNCONFIRMED }

/**
 * 官方 list_v2 的 messageKind：1=系统、2=互动、3=车辆、4=交易（MessageListReq 常量）。
 * 私聊来自融云 SDK，不属于 list_v2，也不在 allUnRead 内，因此 kind 为空。
 * 用户要求：车辆消息排第一位且默认选中。
 */
internal enum class CouiMessageChannel(val kind: Int?, val labelRes: Int) {
    VEHICLE(3, R.string.cmc_channel_vehicle),
    SYSTEM(1, R.string.cmc_channel_system),
    INTERACT(2, R.string.cmc_channel_interact),
    DEAL(4, R.string.cmc_channel_deal),
    CHAT(null, R.string.cmc_channel_chat),
    ;

    val chat: Boolean get() = this == CHAT
    val serverBacked: Boolean get() = kind != null

    companion object {
        val ordered: List<CouiMessageChannel> = values().toList()
        val default: CouiMessageChannel = VEHICLE
    }
}

internal fun CouiReply.allUnreadCount(): Int? {
    if (!ok) return null
    fun parse(value: Any?): Int? = when (value) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull()
        is JSONObject -> value.opt("noRead")?.let(::parse)
        else -> null
    }
    return parse(data)?.takeIf { it >= 0 }
}

internal fun JSONObject.messageExtra(): JSONObject =
    optJSONObject("extra") ?: runCatching { JSONObject(optString("extra")) }.getOrDefault(JSONObject())

internal fun JSONObject.messageDisplayTitle(): String =
    couiText("title", "msgTitle", "content", fallback = "")

internal fun JSONObject.messageDisplayBody(): String {
    val title = messageDisplayTitle()
    val body = messageExtra().couiText("detail", "content", "messageInfo", "comment", "topicContent", fallback = "")
        .ifBlank { couiText("detail", "content", "msgContent", "body", fallback = "") }
    return body.takeUnless { it.isBlank() || it == title }.orEmpty()
}

