package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import kotlinx.serialization.json.*

/** Projections keep the live server unread state; a local dialog never fabricates a receipt. */
internal data class AndroidSystemMessage(
    val id: String, val title: String, val time: String, val body: String,
    val imageUrl: String?, val unread: Boolean,
)

internal data class AndroidSystemMessages(
    val loaded: Boolean = false,
    val rows: List<AndroidSystemMessage> = emptyList(),
    val unreadCount: Int? = null,
)

internal fun androidSystemMessages(state: AppState): AndroidSystemMessages {
    if (state.account == null) return AndroidSystemMessages()
    val reply = state.responses["msg_list"]?.takeIf { it.ok }
    val data = reply?.data as? JsonObject
    val nativeRows = data?.get("messageVOList") as? JsonArray
    val rows = nativeRows ?: data?.get("list") as? JsonArray
    val unreadData = state.responses["msg_unread"]?.takeIf { it.ok }?.data as? JsonObject
    fun count(value: JsonObject?): Int? = (value?.get("noRead") as? JsonPrimitive)
        ?.contentOrNull?.toIntOrNull()?.takeIf { it >= 0 }
    return AndroidSystemMessages(
        loaded = rows != null,
        rows = rows.orEmpty().mapNotNull { it as? JsonObject }.map { raw ->
            val row = if (nativeRows == null) raw else {
                val extra = when (val value = raw["extra"]) {
                    is JsonObject -> value
                    is JsonPrimitive -> runCatching { Json.parseToJsonElement(value.content) as? JsonObject }.getOrNull()
                    else -> null
                }
                buildJsonObject {
                    raw.forEach { (key, value) -> put(key, value) }
                    put("id", raw.text("id", "messageId"))
                    put("title", raw.text("content"))
                    put("time", raw.text("messageTime", "messageTimeStr"))
                    put("detail", extra?.text("detail").orEmpty())
                    put("thumb", extra?.text("addressThumbnail", "imageUrl").orEmpty()
                        .ifBlank { raw.text("imageUrl", "addressThumbnail") })
                }
            }
            val title = row.text("title", "msgTitle")
            val unread = row["unread"] as? JsonPrimitive
            AndroidSystemMessage(
                id = row.text("id", "messageId"),
                title = title,
                time = row.text("time", "createDate"),
                body = row.text("detail", "content", "msgContent", "body").takeUnless { it == title }.orEmpty(),
                imageUrl = row.text("thumb", "imageUrl", "addressThumbnail").takeIf { state.mapVisible && it.startsWith("https://", ignoreCase = true) },
                // The native protocol uses 0 for unread, but normalized replies use JSON booleans.
                unread = if (unread != null && !unread.isString && unread.booleanOrNull != null)
                    unread.booleanOrNull == true else unread?.contentOrNull == "0",
            )
        },
        unreadCount = count(unreadData) ?: count(data),
    )
}

internal data class AndroidSystemService(
    val vehicle: String, val endDate: String, val daysLeft: String,
    val activateDate: String, val rawStatus: String,
)

/** Same selected-VIN/first-row selection as CouiDetails; raw status never becomes a boolean. */
internal fun androidSystemService(state: AppState): AndroidSystemService? {
    if (state.account == null) return null
    val data = state.responses["service_recharge"]?.takeIf { it.ok }?.data as? JsonObject ?: return null
    val rows = (data["serviceRechargeVehicleList"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val current = rows.firstOrNull { it.text("vinNo") == state.selectedVin } ?: rows.firstOrNull() ?: return null
    return AndroidSystemService(
        vehicle = current.text("vehicleName").ifBlank { state.vehicle?.name.orEmpty() },
        endDate = current.text("rechargeEndDate"),
        daysLeft = current.text("lastUseDate"),
        activateDate = current.text("activationDate"),
        rawStatus = current.text("serviceRechargeStatus"),
    )
}
