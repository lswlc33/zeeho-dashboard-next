package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Vehicle messages belong to the signed-in account, independently of the selected vehicle. */
internal fun CouiState.messageInboxIdentity(): List<Any> = listOf(
    currentAccountId, account?.userid.orEmpty(), account?.token.orEmpty(), accountEpoch, demo,
)

internal enum class CouiMessageInboxIssue { NONE, LOAD_FAILED, REPEATED_PAGE }
internal enum class CouiMessageReadAllResult { NONE, VERIFIED, FAILED, UNCONFIRMED }

internal val LocalCouiMessageInbox = staticCompositionLocalOf<CouiMessageInboxController?> { null }

/** Provide once in Dashboard so badges and every sheet share retained page/read evidence. */
@Composable
internal fun rememberCouiMessageInbox(repository: CouiRepository, state: CouiState): CouiMessageInboxController {
    val scope = rememberCoroutineScope()
    val identity = state.messageInboxIdentity()
    val (read, mark) = rememberCouiMessageReads(state)
    val readNow = rememberUpdatedState(read)
    val markNow = rememberUpdatedState(mark)
    val controller = remember(repository, identity) {
        CouiMessageInboxController(scope, identity, { repository.state.value.messageInboxIdentity() },
            { id, values, current -> repository.call(id, values, isCurrent = current) },
            { readNow.value }, { markNow.value(it) }, state.responses["msg_unread"])
    }
    LaunchedEffect(controller, state.responses["msg_unread"]) {
        state.responses["msg_unread"]?.let(controller::acceptUnread)
        controller.reconcileUnread()
    }
    LaunchedEffect(controller, read) { controller.reconcileUnread() }
    DisposableEffect(controller) { onDispose { controller.dispose() } }
    return controller
}

internal class CouiMessageInboxController(
    private val scope: CoroutineScope,
    private val identity: List<Any>,
    private val currentIdentity: () -> List<Any>,
    private val request: suspend (String, Map<String, String>, () -> Boolean) -> CouiReply,
    private val readIds: () -> Set<String>,
    private val markRead: (String) -> Unit,
    initialUnread: CouiReply? = null,
    private val channel: CouiMessageChannel = CouiMessageChannel.VEHICLE,
) {
    private val kind = channel.kind
    private val listId = if (channel == CouiMessageChannel.VEHICLE) "msg_list" else "msg_channel_list"
    private val unreadId = if (channel == CouiMessageChannel.VEHICLE) "msg_unread" else "msg_channel_unread"
    private val readAllId = if (channel == CouiMessageChannel.VEHICLE) "msg_read_all" else "msg_channel_read_all"
    private fun channelArgs(extra: Map<String, String> = emptyMap()): Map<String, String> =
        if (kind == null) extra else extra + ("messageKind" to kind.toString())
    private val pages = CouiMessagePages()
    private val serial = Mutex()
    private var disposed = false
    private var serverUnread by mutableStateOf(initialUnread?.messageUnreadCount() ?: -1)
    private var evidenceComplete by mutableStateOf(false)
    private var reconciliationStarted = false
    var rows by mutableStateOf<List<JSONObject>>(emptyList())
        private set
    var loaded by mutableStateOf(false)
        private set
    var hasMore by mutableStateOf(true)
        private set
    var loading by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var markingRead by mutableStateOf(false)
        private set
    var deleting by mutableStateOf(false)
        private set
    var writeResult by mutableStateOf(CouiMessageWriteResult.NONE)
        private set
    var issue by mutableStateOf(CouiMessageInboxIssue.NONE)
        private set
    var readAllResult by mutableStateOf(CouiMessageReadAllResult.NONE)
        private set
    val unreadCount: Int? get() = confirmedVehicleUnreadCount(serverUnread, rows, readIds(), evidenceComplete)
    val available: Boolean get() = !disposed && currentIdentity() == identity && identity.getOrNull(1)?.toString()?.isNotBlank() == true && identity.lastOrNull() != true
    val localReadIds: Set<String> get() = readIds()
    private fun current(generation: Long) = available && pages.generation == generation

    fun acceptUnread(reply: CouiReply) {
        if (available) reply.messageUnreadCount()?.let { serverUnread = it }
    }

    /** Read-only startup reconciliation; a failure needs an explicit retry, never an effect loop. */
    fun reconcileUnread() {
        if (available && !loading && !markingRead && !deleting && !reconciliationStarted && unreadCount == null) {
            reconciliationStarted = true
            refresh()
        }
    }

    fun markOne(id: String) {
        if (available && rows.any { it.vehicleMessageId() == id }) markRead(id)
    }

    fun dispose() { disposed = true; pages.reset() }

    fun refresh() {
        if (!available || markingRead || deleting) return
        val generation = pages.reset()
        refreshing = true
        loading = true
        issue = CouiMessageInboxIssue.NONE
        readAllResult = CouiMessageReadAllResult.NONE
        scope.launch {
            try {
                val completed = withTimeoutOrNull(15_000) {
                    serial.withLock {
                        if (!current(generation)) return@withLock
                        loadPage(generation)
                        if (current(generation)) {
                            val unread = request(unreadId, channelArgs()) { current(generation) }
                            if (current(generation)) {
                                acceptUnread(unread)
                                if (unread.messageUnreadCount() == null) issue = CouiMessageInboxIssue.LOAD_FAILED
                            }
                        }
                        // Only observed unread rows intersect the local ledger. Historical IDs need a
                        // terminal page; a repeated page or failed request is never terminal evidence.
                        while (current(generation) && unreadCount == null && loaded && hasMore &&
                            issue == CouiMessageInboxIssue.NONE && readIds().isNotEmpty()) {
                            if (!loadPage(generation)) break
                        }
                    }
                    true
                }
                if (completed == null && current(generation)) issue = CouiMessageInboxIssue.LOAD_FAILED
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) { if (current(generation)) issue = CouiMessageInboxIssue.LOAD_FAILED
            } finally {
                if (current(generation)) { refreshing = false; loading = false }
            }
        }
    }

    fun loadMore() {
        if (!available || loading || markingRead || deleting || !loaded || !hasMore || issue != CouiMessageInboxIssue.NONE) return
        val generation = pages.generation
        loading = true
        scope.launch {
            try {
                val complete = withTimeoutOrNull(15_000) {
                    serial.withLock { if (current(generation)) loadPage(generation) }
                    true
                }
                if (complete == null && current(generation)) issue = CouiMessageInboxIssue.LOAD_FAILED
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) { if (current(generation)) issue = CouiMessageInboxIssue.LOAD_FAILED
            } finally { if (current(generation)) loading = false }
        }
    }

    private suspend fun loadPage(generation: Long): Boolean {
        val ticket = pages.begin(generation) ?: return false
        try {
            val reply = request(listId, channelArgs(mapOf("page" to ticket.page.toString(), "pageSize" to pages.pageSize.toString()))) { current(generation) }
            if (!current(generation)) return false
            val page = parseCouiMessagePage(reply, ticket.page, pages.pageSize)
            if (page == null) { issue = CouiMessageInboxIssue.LOAD_FAILED; return false }
            if (!pages.accept(ticket, page)) return false
            rows = pages.rows
            loaded = pages.loaded
            hasMore = pages.hasMore
            evidenceComplete = !pages.hasMore && !pages.repeatedPage
            if (serverUnread < 0) reply.messageUnreadCount()?.let { serverUnread = it }
            issue = if (pages.repeatedPage) CouiMessageInboxIssue.REPEATED_PAGE else CouiMessageInboxIssue.NONE
            return true
        } finally { pages.fail(ticket) }
    }

    /** Called only after the user confirms; no local success is fabricated from a write receipt. */
    suspend fun markAllRead(): Boolean {
        if (!available || markingRead || deleting) return false
        val generation = pages.reset() // invalidate any older refresh/page before waiting for its request
        markingRead = true
        loading = false
        refreshing = false
        readAllResult = CouiMessageReadAllResult.NONE
        try {
            val result = withTimeoutOrNull(30_000) {
                serial.withLock {
                    if (!current(generation)) return@withLock false
                    val sent = request(readAllId, channelArgs()) { current(generation) }
                    if (!current(generation)) return@withLock false
                    if (!sent.ok) { readAllResult = CouiMessageReadAllResult.FAILED; return@withLock false }
                    val unread = request(unreadId, channelArgs()) { current(generation) }
                    if (!current(generation)) return@withLock false
                    acceptUnread(unread)
                    val reloaded = loadPage(generation)
                    if (!current(generation)) return@withLock false
                    val verified = unread.messageUnreadCount() == 0 && reloaded
                    readAllResult = if (verified) CouiMessageReadAllResult.VERIFIED else CouiMessageReadAllResult.UNCONFIRMED
                    verified
                }
            }
            if (result == null && current(generation)) readAllResult = CouiMessageReadAllResult.UNCONFIRMED
            return result == true
        } catch (cancelled: CancellationException) {
            if (current(generation)) readAllResult = CouiMessageReadAllResult.UNCONFIRMED
            throw cancelled
        } catch (_: Exception) {
            if (current(generation)) readAllResult = CouiMessageReadAllResult.UNCONFIRMED
            return false
        } finally { if (current(generation)) markingRead = false }
    }

    /** Explicit user-confirmed single-message server write; reload and unread readback are the evidence. */
    suspend fun markOneServer(id: String): Boolean =
        if (validMessageId(id)) confirmWrite("msg_channel_read", mapOf("messageId" to id)) else false

    /** Explicit user-confirmed delete of one message in this channel. */
    suspend fun deleteOne(id: String): Boolean =
        if (validMessageId(id)) confirmWrite("msg_channel_delete", mapOf("messageId" to id)) else false

    private fun validMessageId(id: String): Boolean = id.isNotBlank() && id.length <= 256 && id.none { it.code < 32 }

    /** Explicit user-confirmed clear-all for this channel. */
    suspend fun deleteAll(): Boolean = confirmWrite(
        if (channel == CouiMessageChannel.VEHICLE) "msg_del_all" else "msg_channel_del_all", emptyMap())

    private suspend fun confirmWrite(endpoint: String, extra: Map<String, String>): Boolean {
        if (!available || markingRead || deleting) return false
        val generation = pages.reset()
        deleting = true
        loading = false
        refreshing = false
        writeResult = CouiMessageWriteResult.NONE
        try {
            val before = serverUnread
            val result = withTimeoutOrNull(30_000) {
                serial.withLock {
                    if (!current(generation)) return@withLock false
                    val sent = request(endpoint, channelArgs(extra)) { current(generation) }
                    if (!current(generation)) return@withLock false
                    if (!sent.ok) { writeResult = CouiMessageWriteResult.FAILED; return@withLock false }
                    val unread = request(unreadId, channelArgs()) { current(generation) }
                    if (!current(generation)) return@withLock false
                    acceptUnread(unread)
                    val reloaded = loadPage(generation)
                    if (!current(generation)) return@withLock false
                    val remaining = unread.messageUnreadCount()
                    val verified = remaining != null && reloaded && (before < 0 || remaining <= before)
                    writeResult = if (verified) CouiMessageWriteResult.VERIFIED else CouiMessageWriteResult.UNCONFIRMED
                    verified
                }
            }
            if (result == null && current(generation)) writeResult = CouiMessageWriteResult.UNCONFIRMED
            return result == true
        } catch (cancelled: CancellationException) {
            if (current(generation)) writeResult = CouiMessageWriteResult.UNCONFIRMED
            throw cancelled
        } catch (_: Exception) {
            if (current(generation)) writeResult = CouiMessageWriteResult.UNCONFIRMED
            return false
        } finally { if (current(generation)) deleting = false }
    }
}
