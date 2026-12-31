package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 多频道消息中心：车辆频道复用既有账号域收件箱，其它服务端频道各自持有一份分页与未读证据。
 * 私聊没有融云 SDK 时只暴露能力缺口，不生成任何会话或消息占位数据。
 */
internal class CouiMessageChannelsController(
    private val scope: CoroutineScope,
    private val identity: List<Any>,
    private val currentIdentity: () -> List<Any>,
    private val request: suspend (String, Map<String, String>, () -> Boolean) -> CouiReply,
    val vehicle: CouiMessageInboxController,
    initialTotal: CouiReply? = null,
) {
    var selected by mutableStateOf(CouiMessageChannel.default)
        private set
    var totalUnread by mutableStateOf(initialTotal?.allUnreadCount())
        private set
    var totalRefreshing by mutableStateOf(false)
        private set
    private var disposed = false
    private var totalStarted = false
    private val channels = mutableMapOf<CouiMessageChannel, CouiMessageInboxController>()

    val available: Boolean
        get() = !disposed && currentIdentity() == identity &&
            identity.getOrNull(1)?.toString()?.isNotBlank() == true && identity.lastOrNull() != true

    fun controller(channel: CouiMessageChannel): CouiMessageInboxController? = when {
        channel == CouiMessageChannel.VEHICLE -> vehicle
        channel.chat -> null
        else -> channels.getOrPut(channel) {
            CouiMessageInboxController(
                scope, identity, currentIdentity, request, { emptySet() }, {}, null, channel,
            )
        }
    }

    fun select(channel: CouiMessageChannel) {
        if (channel == selected) return
        selected = channel
    }

    fun refreshTotal() {
        if (!available || totalRefreshing) return
        totalRefreshing = true
        scope.launch {
            try {
                val reply = request("msg_all_unread", emptyMap()) { available }
                if (available) reply.allUnreadCount()?.let { totalUnread = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 未读数失败保持上一次已确认值或未确认，不伪造成零。
            } finally {
                if (available) totalRefreshing = false
            }
        }
    }

    fun reconcileTotal() {
        if (available && !totalStarted) {
            totalStarted = true
            refreshTotal()
        }
    }

    fun dispose() {
        disposed = true
        channels.values.forEach(CouiMessageInboxController::dispose)
    }
}

internal val LocalCouiMessageChannels = staticCompositionLocalOf<CouiMessageChannelsController?> { null }

@Composable
internal fun rememberCouiMessageChannels(
    repository: CouiRepository,
    state: CouiState,
    inbox: CouiMessageInboxController,
): CouiMessageChannelsController {
    val scope = rememberCoroutineScope()
    val identity = state.messageInboxIdentity()
    val controller = remember(repository, identity, inbox) {
        CouiMessageChannelsController(
            scope, identity, { repository.state.value.messageInboxIdentity() },
            { id, values, current -> repository.call(id, values, isCurrent = current) },
            inbox, state.responses["msg_all_unread"],
        )
    }
    LaunchedEffect(controller) { controller.reconcileTotal() }
    DisposableEffect(controller) { onDispose { controller.dispose() } }
    return controller
}
