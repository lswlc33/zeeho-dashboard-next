package io.github.lswlc33.zeehowebnext

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject

internal fun JSONObject.vehicleMessageId(): String = couiText("id", "messageId", fallback = "")

internal fun vehicleUnreadCount(serverCount: Int, rows: List<JSONObject>, readIds: Set<String>): Int =
    if (serverCount < 0) rows.count { it.vehicleMessageUnread() && it.vehicleMessageId() !in readIds }
    else (serverCount - rows.asSequence().filter { it.vehicleMessageUnread() }
        .map { it.vehicleMessageId() }.distinct().count { it in readIds }).coerceAtLeast(0)

/** A cold inbox cannot classify historical read IDs until their rows or a real terminal page arrive. */
internal fun confirmedVehicleUnreadCount(
    serverCount: Int, rows: List<JSONObject>, readIds: Set<String>, complete: Boolean,
): Int? {
    if (serverCount < 0) return null
    val remaining = vehicleUnreadCount(serverCount, rows, readIds)
    if (remaining == 0 || readIds.isEmpty() || complete) return remaining
    val observed = rows.mapTo(hashSetOf()) { it.vehicleMessageId() }
    return remaining.takeIf { readIds.all { it in observed } }
}

/** A partial source is not a confirmed total, including a wallpaper inbox still loading. */
internal fun messageUnreadTotal(vehicle: Int?, wallpaper: Int?): Int? =
    if (vehicle == null || wallpaper == null || vehicle < 0 || wallpaper < 0) null
    else (vehicle.toLong() + wallpaper).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

/** 账号与车辆分开捕获；切走再切回也不能接收旧面板的请求或关闭回调。 */
internal fun CouiState.messageReadIdentity(): List<Any> = listOf(
    currentAccountId, account?.token.orEmpty(), account?.userid.orEmpty(), accountEpoch,
    selectedVin, vehicle?.ownerAccountId.orEmpty(), vehicleEpoch, demo,
)

/** 只登记本次打开后成功加载的记录，不调用会覆盖未加载消息的整类已读接口。 */
internal class CouiMessageReadSession(private val identity: List<Any>) {
    private val loadedIds = linkedSetOf<String>()
    var closed: Boolean = false
        private set

    fun accept(reply: CouiReply, current: List<Any>): Boolean {
        if (closed || current != identity || !reply.ok) return false
        val rows = (reply.data as? JSONObject)?.optJSONArray("list")?.couiObjects() ?: return false
        acceptRows(rows, current)
        return true
    }

    fun acceptRows(rows: List<JSONObject>, current: List<Any>) {
        if (!closed && current == identity) loadedIds += rows.map { it.vehicleMessageId() }.filter { it.isNotBlank() && it.length <= 256 }
    }

    fun markAll(current: List<Any>, markRead: (String) -> Unit) {
        if (!closed && current == identity) loadedIds.forEach(markRead)
    }

    fun markOne(id: String, current: List<Any>, markRead: (String) -> Unit) {
        if (!closed && current == identity && id in loadedIds) markRead(id)
    }

    fun close(current: List<Any>, markRead: (String) -> Unit) {
        if (closed) return
        markAll(current, markRead)
        closed = true
    }
}

/** 已确认的接口只有整类已读；阅读消息只覆盖该账号的本机持久显示。 */
@Composable
internal fun rememberCouiMessageReads(state: CouiState): Pair<Set<String>, (String) -> Unit> {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("coui_message_reads", 0) }
    val key = state.account?.userid?.takeIf { it.isNotBlank() && !state.demo }
    fun stored(): Set<String> = key?.let { prefs.getStringSet(it, emptySet())?.toSet() }.orEmpty()
    var ids by remember(prefs, key, state.accountEpoch, state.demo) { mutableStateOf(stored()) }
    DisposableEffect(prefs, key, state.accountEpoch) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == key) ids = stored()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        ids = stored()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return ids to { id ->
        if (id.isNotBlank() && id.length <= 256 && id !in ids) {
            val next = (stored() + ids + id).toList().takeLast(1024).toSet()
            ids = next
            key?.let { prefs.edit().putStringSet(it, next).apply() }
        }
    }
}

@Composable
internal fun couiVisibleMessageUnread(
    state: CouiState, inbox: CouiMessageInboxController? = LocalCouiMessageInbox.current,
): Int? {
    val vehicle = if (inbox != null) {
        if (inbox.available) inbox.unreadCount else 0
    } else if (state.account == null || state.demo) 0 else {
        val (read) = rememberCouiMessageReads(state)
        val list = state.obj("msg_list")
        confirmedVehicleUnreadCount(
            state.responses["msg_unread"]?.messageUnreadCount()
                ?: state.responses["msg_list"]?.messageUnreadCount() ?: -1,
            list.optJSONArray("list")?.couiObjects().orEmpty(), read, complete = false,
        )
    }
    val market = LocalCouiMarketInbox.current
    val wallpaper = if (market == null || !market.available) 0 else market.unreadCount.takeIf { market.loaded }
    return messageUnreadTotal(vehicle, wallpaper)
}
