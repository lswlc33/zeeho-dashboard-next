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

/** 已确认的接口只有整类已读；阅读单条只覆盖该账号的本机显示。 */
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
internal fun couiVisibleMessageUnread(state: CouiState): Int {
    val (read) = rememberCouiMessageReads(state)
    val list = state.obj("msg_list")
    return vehicleUnreadCount(state.obj("msg_unread").optInt("noRead", list.optInt("noRead", -1)),
        list.optJSONArray("list")?.couiObjects().orEmpty(), read)
}
