package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppReply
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

/** Official allUnRead is account-wide; keep unknown separate from zero. */
internal fun androidSystemAllUnread(reply: AppReply?): Int? {
    if (reply?.ok != true) return null
    val value = reply.data
    val count = when (value) {
        is JsonPrimitive -> value.intOrNull
        is JsonObject -> (value["noRead"] as? JsonPrimitive)?.intOrNull
            ?: (value["count"] as? JsonPrimitive)?.intOrNull
        else -> null
    }
    return count?.takeIf { it >= 0 }
}

internal fun androidSystemMessages(state: AppState, messageKind: Int? = null): AndroidSystemMessages {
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
            val extra = when (val value = raw["extra"]) {
                is JsonObject -> value
                is JsonPrimitive -> runCatching { Json.parseToJsonElement(value.content) as? JsonObject }.getOrNull()
                else -> null
            }
            val content = raw.text("content")
            val explicitTitle = raw.text("title", "msgTitle").ifBlank { extra?.text("title", "msgTitle").orEmpty() }
            val body = extra?.text("detail", "description", "body", "msgContent").orEmpty()
                .ifBlank { raw.text("detail", "description", "body", "msgContent") }
                .ifBlank { extra?.text("content").orEmpty() }
                .ifBlank {
                    // Vehicle alerts without a separate title reuse the list text in the detail dialog.
                    content.takeUnless { it == explicitTitle || messageKind == 3 && explicitTitle.isBlank() }.orEmpty()
                }
            val title = explicitTitle.ifBlank { content.ifBlank { body } }
            val image = extra?.text("addressThumbnail", "imageUrl").orEmpty()
                .ifBlank { raw.text("thumb", "imageUrl", "addressThumbnail") }
            val unread = raw["unread"] as? JsonPrimitive
            AndroidSystemMessage(
                id = raw.text("id", "messageId"),
                title = title,
                time = raw.text("messageTime", "messageTimeStr", "time", "createDate"),
                body = body,
                imageUrl = image.takeIf { it.startsWith("https://", ignoreCase = true) },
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
