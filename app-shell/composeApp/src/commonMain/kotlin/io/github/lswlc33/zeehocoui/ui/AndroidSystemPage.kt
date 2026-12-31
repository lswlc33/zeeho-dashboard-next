package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

public val androidSystemRoutes: Set<String> = setOf(
    "background", "notifications", "notification_history", "widgets", "logs", "cache",
    "automation", "tasks", "capture",
)

/** One screen tree; the host supplies services and capability facts, never another UI. */
@Composable
public fun AndroidSystemPage(route: String, state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    require(route in androidSystemRoutes)
    val host = LocalSystemHostPort.current
    key(state.currentAccountId, state.accountEpoch, state.selectedVin, state.vehicleEpoch) {
        when {
            route == "tasks" -> AndroidSystemTasksPage(state, onBack, onOpen, modifier)
            route == "capture" && ("capture" in host.capabilities || "capture_manual" in host.capabilities) -> AndroidSystemCapturePage(state, onBack, modifier)
            route !in host.capabilities -> CouiPage(title = stringResource(Res.string.sys_title), modifier = modifier, onBack = onBack) {
                item { AndroidSystemCard { item { BasicComponent(summary = stringResource(Res.string.sys_no_platform)) } } }
            }
            route == "background" -> BackgroundProtectionPage(state, onBack, onOpen, modifier)
            route == "notifications" -> AndroidNotificationsPage(state, onBack, onOpen, modifier)
            route == "notification_history" -> AndroidNotificationHistoryPage(state, onBack, modifier)
            route == "widgets" -> AndroidSystemWidgetsPage(state, onBack, modifier)
            else -> AndroidSystemUtilityPage(route, state, onBack, modifier, onOpen)
        }
    }
}

internal class AndroidSystemFeedback(val snackbar: SnackbarHostState, val unavailable: () -> Unit)
@Composable
internal fun rememberAndroidSystemFeedback(): AndroidSystemFeedback {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    return remember(snackbar, scope) { AndroidSystemFeedback(snackbar, { scope.launch { snackbar.showSnackbar(getString(Res.string.sys_no_platform)) }; Unit }) }
}

@Stable
internal class AndroidSystemSession(
    val port: SystemHostPort,
    val identity: SystemHostIdentity,
    private val section: String,
    private val scope: CoroutineScope,
    val snackbar: SnackbarHostState,
) {
    var data by mutableStateOf(JsonObject(emptyMap())); private set
    private var commandBusy by mutableStateOf(false)
    private val operationBusy = mutableStateMapOf<String, Boolean>()
    private var activeReads by mutableStateOf(0)
    val refreshing: Boolean get() = commandBusy || activeReads > 0
    val busy: Boolean get() = commandBusy || activeReads > 0
    var initialReadFinished by mutableStateOf(false); private set
    fun isBusy(operationKey: String): Boolean = operationBusy[operationKey] == true
    var loaded by mutableStateOf(false); private set
    var readArgs by mutableStateOf(JsonObject(emptyMap())); private set
    private fun current() = port.repository?.state?.value?.let(identity::matches) != false
    private var readGeneration = 0L
    private var requestedArgs = readArgs
    suspend fun load(args: JsonObject = readArgs, operationKey: String? = null) {
        if (operationKey == null) activeReads++
        try {
            val generation = ++readGeneration
            val next = port.read(section, identity, args)
            currentCoroutineContext().ensureActive()
            if (current() && generation == readGeneration) { data = next; readArgs = args; loaded = true }
        } finally {
            if (operationKey == null) {
                activeReads--
                initialReadFinished = true
            }
        }
    }
    fun refresh(args: JsonObject = readArgs) {
        requestedArgs = args
        scope.launch(start = CoroutineStart.UNDISPATCHED) { protect { load(args) } }
    }
    fun run(action: String, args: JsonObject = JsonObject(emptyMap()), operationKey: String? = null, after: (JsonObject) -> Unit = {}) {
        if (!current()) return
        if (operationKey == null) {
            if (busy) return
            commandBusy = true
        } else {
            if (isBusy(operationKey)) return
            operationBusy[operationKey] = true
        }
        readGeneration++
        scope.launch {
            var message: StringResource? = null
            try {
                currentCoroutineContext().ensureActive()
                val result = port.perform(action, identity, args)
                currentCoroutineContext().ensureActive()
                if (current()) {
                    after(result)
                    if (action == "logs.clear") requestedArgs = JsonObject(requestedArgs - "after")
                    if (!action.startsWith("settings.")) {
                        if (operationKey == null) load(requestedArgs) else load(readArgs, operationKey)
                        val partial = (result["failed"] as? JsonArray)?.isNotEmpty() == true
                        message = if (partial) Res.string.sys_partial_clear else Res.string.sys_done
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (current()) message = Res.string.sys_failed }
            finally {
                if (operationKey == null) commandBusy = false else operationBusy.remove(operationKey)
            }
            message?.let { if (current()) snackbar.showSnackbar(getString(it)) }
        }
    }
    fun run(action: String, args: JsonObject, after: (JsonObject) -> Unit) {
        run(action, args, operationKey = null, after = after)
    }
    suspend fun protect(action: suspend () -> Unit) {
        try { action() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) scope.launch { snackbar.showSnackbar(getString(Res.string.sys_failed)) } }
    }
}

@Composable
internal fun rememberAndroidSystemSession(section: String, state: AppState, snackbar: SnackbarHostState): AndroidSystemSession {
    val port = LocalSystemHostPort.current
    val scope = rememberCoroutineScope()
    val identity = SystemHostIdentity.capture(state)
    val session = remember(port, identity, section, snackbar) {
        AndroidSystemSession(port, identity, section, scope, snackbar)
    }
    LaunchedEffect(session) { session.protect { session.load() } }
    // Only cached facts are polled. No permission requests or service starts occur here.
    LaunchedEffect(session, section) {
        if (section == "capture" || section == "background") while (true) {
            delay(if (section == "capture") 1_000 else 3_000)
            if (!session.busy) runCatching { session.load(operationKey = "poll") }.onFailure { if (it is CancellationException) throw it }
        }
    }
    return session
}

@Composable
internal fun SystemInitialRead(session: AndroidSystemSession, retry: () -> Unit) {
    if (!session.initialReadFinished || session.refreshing) LoadingPlaceholder(height = 240.dp)
    else AndroidSystemAction(Res.string.asp_cu_refresh, retry)
}

internal fun JsonObject.systemText(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.systemFlag(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.systemLong(key: String): Long = (get(key) as? JsonPrimitive)?.longOrNull ?: 0L
internal fun JsonObject.systemObject(key: String): JsonObject = get(key) as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.systemRows(key: String): List<JsonObject> = (get(key) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
internal fun systemArgs(vararg entries: Pair<String, JsonElement>): JsonObject = JsonObject(mapOf(*entries))
@Composable internal fun systemFlagText(on: Boolean): String = stringResource(if (on) Res.string.sys_on else Res.string.sys_off)
@Composable internal fun systemTime(at: Long): String = if (at > 0) formatHomeLocalDateTime(at, "yyyy-MM-dd HH:mm:ss") else stringResource(Res.string.asp_unknown)

@Composable
internal fun AndroidSystemCard(content: CardListGroupScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup(content = content) }
}

@Composable
private fun AndroidNotificationsPage(state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("notifications", state, feedback.snackbar)
    val (pulling, pullRefresh) = rememberCouiPullRefresh(session.busy) { session.refresh() }
    CouiPage(title = stringResource(Res.string.asp_cbs_notifications_title), modifier = modifier, onBack = onBack,
        snackbarHostState = feedback.snackbar, refreshing = pulling, onRefresh = pullRefresh) {
        item("notification_permission") {
            PreferenceCategory(title = stringResource(Res.string.asp_cbs_notification_permission))
            AndroidSystemCard { item { ArrowPreference(title = stringResource(Res.string.asp_cs_permission),
                summary = stringResource(if (session.data.systemFlag("allowed")) Res.string.sys_allowed else Res.string.sys_denied), onClick = { session.run("settings.notifications") }) } }
        }
        item("notification_history") {
            PreferenceCategory(title = stringResource(Res.string.asp_cs_notify_history))
            AndroidSystemCard { item { ArrowPreference(title = stringResource(Res.string.asp_cs_notify_history),
                summary = stringResource(Res.string.asp_cbs_notify_history_description), onClick = { onOpen("notification_history") }) } }
        }
        item("notification_groups") {
            PreferenceCategory(title = stringResource(Res.string.asp_cs_notification_groups))
            AndroidSystemCard { androidNotificationGroups.forEach { group -> item(key = group.id) {
                SwitchLoadingPreference(checked = session.data.systemObject("groups").systemFlag(group.id),
                    onCheckedChange = { session.run("notification.set", systemArgs("group" to JsonPrimitive(group.id), "enabled" to JsonPrimitive(it)), operationKey = group.id) },
                    title = stringResource(group.title), modifier = Modifier, enabled = session.loaded && !session.isBusy(group.id),
                    summary = stringResource(group.description), isLoading = session.isBusy(group.id))
            } } }
        }
    }
}

private data class AndroidNotificationGroup(val id: String, val title: StringResource, val description: StringResource)
private val androidNotificationGroups = listOf(
    AndroidNotificationGroup("service", Res.string.asp_cs_notify_service, Res.string.asp_cs_notify_service_desc),
    AndroidNotificationGroup("message", Res.string.asp_cs_notify_message, Res.string.asp_cs_notify_message_desc),
    AndroidNotificationGroup("charge_start", Res.string.asp_cs_notify_charge_start, Res.string.asp_cs_notify_charge_start_desc),
    AndroidNotificationGroup("charge_progress", Res.string.asp_cs_notify_charge_progress, Res.string.asp_cs_notify_charge_progress_desc),
    AndroidNotificationGroup("charge_full", Res.string.asp_cs_notify_charge_full, Res.string.asp_cs_notify_charge_full_desc),
    AndroidNotificationGroup("charge_stop", Res.string.asp_cs_notify_charge_stop, Res.string.asp_cs_notify_charge_stop_desc),
    AndroidNotificationGroup("task", Res.string.asp_cs_notify_task, Res.string.asp_cs_notify_task_desc),
    AndroidNotificationGroup("low", Res.string.asp_cs_notify_low, Res.string.asp_cs_notify_low_desc),
    AndroidNotificationGroup("offline", Res.string.asp_cs_notify_offline, Res.string.asp_cs_notify_offline_desc),
    AndroidNotificationGroup("tire", Res.string.asp_cs_notify_tire, Res.string.asp_cs_notify_tire_desc),
    AndroidNotificationGroup("auth", Res.string.asp_cs_notify_auth, Res.string.asp_cs_notify_auth_desc),
    AndroidNotificationGroup("capture", Res.string.asp_cs_notify_capture, Res.string.asp_cs_notify_capture_desc),
    AndroidNotificationGroup("action", Res.string.asp_cs_notify_action, Res.string.asp_cs_notify_action_desc),
)

