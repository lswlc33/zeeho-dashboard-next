package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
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
    "automation", "recovery", "tasks", "capture",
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
            route == "recovery" -> AndroidSystemRecoveryPage(state, onBack, modifier)
            route !in host.capabilities -> CouiPage(title = stringResource(Res.string.sys_title), modifier = modifier, onBack = onBack) {
                item { AndroidSystemCard { item { BasicComponent(summary = stringResource(Res.string.sys_no_platform)) } } }
            }
            route == "background" -> AndroidBackgroundPage(state, onBack, modifier)
            route == "notifications" -> AndroidNotificationsPage(state, onBack, onOpen, modifier)
            route == "notification_history" -> AndroidNotificationHistoryPage(state, onBack, modifier)
            route == "widgets" -> AndroidSystemWidgetsPage(state, onBack, modifier)
            else -> AndroidSystemUtilityPage(route, state, onBack, modifier)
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
    var busy by mutableStateOf(false); private set
    var loaded by mutableStateOf(false); private set
    var readArgs by mutableStateOf(JsonObject(emptyMap())); private set
    private fun current() = port.repository?.state?.value?.let(identity::matches) != false
    private var readGeneration = 0L
    suspend fun load(args: JsonObject = readArgs) {
        val generation = ++readGeneration
        val next = port.read(section, identity, args)
        currentCoroutineContext().ensureActive()
        if (current() && generation == readGeneration) { data = next; readArgs = args; loaded = true }
    }
    fun refresh(args: JsonObject = readArgs) { scope.launch { protect { load(args) } } }
    fun run(action: String, args: JsonObject = JsonObject(emptyMap()), after: (JsonObject) -> Unit = {}) {
        if (busy || !current()) return
        busy = true
        readGeneration++
        scope.launch {
            try {
                currentCoroutineContext().ensureActive()
                val result = port.perform(action, identity, args)
                currentCoroutineContext().ensureActive()
                if (current()) {
                    after(result)
                    if (action == "logs.clear") readArgs = JsonObject(emptyMap())
                    load()
                    val partial = (result["failed"] as? JsonArray)?.isNotEmpty() == true
                    snackbar.showSnackbar(getString(if (partial) Res.string.sys_partial_clear else Res.string.sys_done))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (current()) snackbar.showSnackbar(getString(Res.string.sys_failed)) }
            finally { busy = false }
        }
    }
    suspend fun protect(action: suspend () -> Unit) {
        try { action() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) snackbar.showSnackbar(getString(Res.string.sys_failed)) }
    }
}

@Composable
internal fun rememberAndroidSystemSession(section: String, state: AppState, snackbar: SnackbarHostState): AndroidSystemSession {
    val port = LocalSystemHostPort.current
    val scope = rememberCoroutineScope()
    val identity = SystemHostIdentity.capture(state)
    val session = remember(port, identity, section, snackbar) { AndroidSystemSession(port, identity, section, scope, snackbar) }
    LaunchedEffect(session) { session.protect { session.load() } }
    // Only cached facts are polled. No permission requests or service starts occur here.
    LaunchedEffect(session, section) {
        if (section == "capture" || section == "background") while (true) {
            delay(if (section == "capture") 1_000 else 3_000)
            if (!session.busy) runCatching { session.load() }.onFailure { if (it is CancellationException) throw it }
        }
    }
    return session
}

internal fun JsonObject.systemText(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.systemFlag(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.systemLong(key: String): Long = (get(key) as? JsonPrimitive)?.longOrNull ?: 0L
internal fun JsonObject.systemObject(key: String): JsonObject = get(key) as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.systemRows(key: String): List<JsonObject> = (get(key) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
internal fun systemArgs(vararg entries: Pair<String, JsonElement>): JsonObject = JsonObject(mapOf(*entries))
@Composable internal fun systemFlagText(on: Boolean): String = stringResource(if (on) Res.string.sys_on else Res.string.sys_off)
@Composable internal fun systemTime(at: Long): String = if (at > 0) Instant.fromEpochMilliseconds(at).toString() else stringResource(Res.string.asp_unknown)

@Composable
internal fun AndroidSystemCard(content: CardListGroupScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup(content = content) }
}

@Composable
private fun AndroidBackgroundPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("background", state, feedback.snackbar)
    val data = session.data
    val root = data.systemObject("root")
    var confirmation by remember { mutableStateOf("") }
    var recentsHelp by remember { mutableStateOf(false) }
    val ready = session.loaded && !session.busy
    CouiPage(title = stringResource(Res.string.asp_cbs_background_title), modifier = modifier, onBack = onBack,
        snackbarHostState = feedback.snackbar, onRefresh = { session.refresh() }, overlays = {
            CouiOverlayDialog(show = recentsHelp, title = stringResource(Res.string.asp_cbg_recents),
                summary = stringResource(Res.string.asp_cbg_recents_body), onDismissRequest = { recentsHelp = false }) {
                DialogButtonBar(negative = null, positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm)) { recentsHelp = false })
            }
            CouiOverlayDialog(show = confirmation.isNotEmpty(), title = stringResource(if (confirmation == "root.request") Res.string.asp_crp_confirm else Res.string.sys_background_confirm),
                summary = stringResource(when (confirmation) { "root.request" -> Res.string.asp_crp_confirm_body; "overlay.set" -> Res.string.asp_cbg_overlay_hint; else -> Res.string.sys_background_body }),
                onDismissRequest = { confirmation = "" }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { confirmation = "" },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm)) {
                        val action = confirmation; confirmation = ""
                        session.run(action, systemArgs("enabled" to JsonPrimitive(true)))
                    })
            }
        }) {
        item("background_main") {
            AndroidSystemCard {
                item { SwitchPreference(title = stringResource(Res.string.asp_cs_background_enabled), summary = stringResource(Res.string.asp_cs_background_hint),
                    checked = data.systemFlag("background"), enabled = ready, onCheckedChange = { if (it) confirmation = "background.set" else session.run("background.set", systemArgs("enabled" to JsonPrimitive(false))) }) }
                item { BasicComponent(title = stringResource(Res.string.asp_cs_service_state), summary = stringResource(if (data.systemFlag("running")) Res.string.sys_active else Res.string.sys_inactive)) }
                item { BasicComponent(title = stringResource(Res.string.asp_periodic_job), summary = systemFlagText(data.systemFlag("scheduled"))) }
                item { BasicComponent(title = stringResource(Res.string.asp_monitor_scope_title), summary = stringResource(Res.string.sys_scope,
                    data.systemLong("currentVehicles").toInt(), data.systemLong("retainedAccounts").toInt(), data.systemLong("retainedVehicles").toInt())) }
                item { BasicComponent(title = stringResource(Res.string.asp_monitor_queue_title), summary = stringResource(Res.string.sys_queue,
                    data.systemLong("runningCount").toInt(), data.systemLong("queued").toInt(), data.systemLong("retrying").toInt(), data.systemLong("auth").toInt())) }
                item { BasicComponent(title = stringResource(Res.string.asp_monitor_success_title), summary = systemTime(data.systemLong("lastSuccess"))) }
                item { BasicComponent(title = stringResource(Res.string.asp_monitor_retry_title), summary = systemTime(data.systemLong("nextRetry"))) }
                item { BasicComponent(title = stringResource(Res.string.asp_cs_refresh), enabled = ready, onClick = { session.run("background.refresh") }) }
            }
        }
        item("background_protection") {
            PreferenceCategory(title = stringResource(Res.string.asp_cbg_protection))
            AndroidSystemCard {
                item { SwitchPreference(title = stringResource(Res.string.asp_cbg_overlay), summary = stringResource(Res.string.asp_cbg_overlay_hint),
                    checked = data.systemFlag("overlay"), enabled = ready, onCheckedChange = { if (it) confirmation = "overlay.set" else session.run("overlay.set", systemArgs("enabled" to JsonPrimitive(false))) }) }
                item { BasicComponent(title = stringResource(Res.string.asp_cbg_overlay_state), summary = systemFlagText(data.systemFlag("overlayAttached"))) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cbg_overlay_permission), summary = systemFlagText(data.systemFlag("overlayGranted")), onClick = { session.run("settings.overlay") }) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cbg_tile_add), summary = stringResource(Res.string.asp_cbg_tile_hint), onClick = { session.run("tile.add") }) }
            }
            PreferenceCategory(title = stringResource(Res.string.asp_cbg_root))
            AndroidSystemCard {
                item { BasicComponent(title = stringResource(Res.string.asp_crp_permission), summary = systemFlagText(root.systemFlag("rootGranted"))) }
                item { BasicComponent(title = stringResource(Res.string.asp_crp_supervisor), summary = systemFlagText(root.systemFlag("running"))) }
                item { BasicComponent(title = stringResource(Res.string.asp_crp_business), summary = systemFlagText(root.systemFlag("active"))) }
                item { ArrowPreference(title = stringResource(Res.string.asp_crp_request), summary = stringResource(Res.string.asp_crp_automatic), enabled = ready, onClick = { confirmation = "root.request" }) }
            }
        }
        item("runtime_details") {
            PreferenceCategory(title = stringResource(Res.string.asp_cs_runtime_details))
            AndroidSystemCard {
                item { BasicComponent(title = stringResource(Res.string.asp_cbg_heartbeat), summary = systemTime(data.systemLong("heartbeat"))) }
                item { BasicComponent(title = stringResource(Res.string.asp_cs_last_poll), summary = systemTime(data.systemLong("lastPoll"))) }
                item { BasicComponent(title = stringResource(Res.string.asp_cs_updated_at), summary = systemTime(data.systemLong("updatedAt"))) }
                item { BasicComponent(title = stringResource(Res.string.asp_cs_widget_bound), summary = systemFlagText(data.systemFlag("widgetBound"))) }
            }
        }
        item("system_settings") {
            PreferenceCategory(title = stringResource(Res.string.asp_cbg_system))
            AndroidSystemCard {
                item { ArrowPreference(title = stringResource(Res.string.asp_cs_battery_optimization), summary = systemFlagText(data.systemFlag("batteryIgnoring")), onClick = { session.run("settings.battery") }) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cs_exact_alarm), summary = systemFlagText(data.systemFlag("exactAlarm")), onClick = { session.run("settings.alarm") }) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cbg_autostart), summary = stringResource(Res.string.asp_cbg_autostart_hint), onClick = { session.run("settings.autostart") }) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cbg_recents), summary = stringResource(Res.string.asp_cbg_recents_hint), onClick = { recentsHelp = true }) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cs_system_settings), onClick = { session.run("settings.app") }) }
            }
        }
    }
}

@Composable
private fun AndroidNotificationsPage(state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("notifications", state, feedback.snackbar)
    CouiPage(title = stringResource(Res.string.asp_cbs_notifications_title), modifier = modifier, onBack = onBack,
        snackbarHostState = feedback.snackbar, onRefresh = { session.refresh() }) {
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
                SwitchPreference(title = stringResource(group.title), summary = stringResource(group.description),
                    checked = session.data.systemObject("groups").systemFlag(group.id), enabled = session.loaded && !session.busy,
                    onCheckedChange = { session.run("notification.set", systemArgs("group" to JsonPrimitive(group.id), "enabled" to JsonPrimitive(it))) })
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

@Composable
private fun AndroidNotificationHistoryPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("notification_history", state, feedback.snackbar)
    CouiPage(title = stringResource(Res.string.asp_cs_notify_history), modifier = modifier, onBack = onBack, snackbarHostState = feedback.snackbar, onRefresh = { session.refresh() }) {
        val rows = session.data.systemRows("rows")
        if (rows.isEmpty()) item { AndroidSystemCard { item { BasicComponent(summary = stringResource(Res.string.asp_cs_notify_history_empty)) } } }
        rows.forEachIndexed { index, row -> item("history_" + index) {
            AndroidSystemCard { item { BasicComponent(title = row.systemText("title"), summary = listOf(
                systemTime(row.systemLong("at")), row.systemText("kind"), row.systemText("text"), row.systemText("reason")
            ).filter(String::isNotBlank).joinToString("\n")) } }
        } }
    }
}

@Composable
private fun AndroidSystemRecoveryPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("recovery", state, feedback.snackbar)
    var preview by remember { mutableStateOf<JsonObject?>(null) }
    fun dismiss() { preview?.let { session.run("recovery.cancel", systemArgs("ticketId" to JsonPrimitive(it.systemText("ticketId")))) }; preview = null }
    CouiPage(title = stringResource(Res.string.asp_cm_title), modifier = modifier, onBack = onBack, snackbarHostState = feedback.snackbar,
        overlays = { preview?.let { plan ->
            val accountOnly = plan.systemFlag("accountOnly")
            val previewSummary = stringResource(Res.string.sys_panel_restore_preview,
                plan.systemLong("accounts").toInt(), plan.systemLong("samples").toInt(), plan.systemLong("charges").toInt(),
                plan.systemLong("settings").toInt(), plan.systemLong("rides").toInt(), plan.systemLong("images").toInt(),
                plan.systemLong("retained").toInt(), plan.systemLong("inductive").toInt()) + "\n" +
                stringResource(if (accountOnly) Res.string.sys_panel_restore_account_only else Res.string.sys_panel_restore_full)
            CouiOverlayDialog(show = true, title = stringResource(Res.string.sys_restore_confirm), summary = previewSummary,
                onDismissRequest = { dismiss() }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { dismiss() },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm)) {
                        preview = null; session.run("recovery.confirm", systemArgs("ticketId" to JsonPrimitive(plan.systemText("ticketId"))))
                    })
            }
        } }) {
        item("migration_guide") { AndroidSystemCard {
            item { BasicComponent(title = stringResource(Res.string.asp_cm_prepare_title), summary = stringResource(Res.string.asp_cm_scope)) }
            item { ArrowPreference(title = stringResource(Res.string.asp_cm_backup_pick), summary = stringResource(Res.string.asp_cm_backup_scope),
                enabled = "recovery" in session.port.capabilities && !session.busy,
                onClick = { session.run("recovery.pick") { preview = it.takeIf { row -> row.systemText("ticketId").isNotBlank() } } }) }
            if ("recovery" !in session.port.capabilities) item { BasicComponent(summary = stringResource(Res.string.sys_restore_unavailable)) }
        } }
    }
}
