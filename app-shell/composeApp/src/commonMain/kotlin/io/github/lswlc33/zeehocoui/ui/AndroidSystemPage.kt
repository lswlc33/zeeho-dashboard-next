package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardListGroupScope
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Android screen trees, with in-memory drafts where the host has no Android backend.
 * Entry never reads device permissions, starts work, or invokes a navigation callback.
 * Native iOS system surfaces remain a separate route.
 */
public val androidSystemRoutes: Set<String> = setOf(
    "background", "notifications", "notification_history", "widgets", "logs", "cache",
    "automation", "recovery", "tasks", "capture",
)

@Composable
public fun AndroidSystemPage(
    route: String,
    state: AppState,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    require(route in androidSystemRoutes) { "Unsupported Android system route: $route" }
    when (route) {
        "background" -> AndroidBackgroundPage(state, onBack, modifier)
        "notifications" -> AndroidNotificationsPage(state, onBack, onOpen, modifier)
        "notification_history" -> AndroidNotificationHistoryPage(onBack, modifier)
        "widgets" -> AndroidSystemWidgetsPage(state, onBack, modifier)
        "logs", "cache", "automation" -> AndroidSystemUtilityPage(route, state, onBack, modifier)
        "recovery" -> AndroidSystemRecoveryPage(onBack, modifier)
        "tasks" -> AndroidSystemTasksPage(state, onBack, onOpen, modifier)
        "capture" -> AndroidSystemCapturePage(state, onBack, modifier)
    }
}

internal class AndroidSystemFeedback(
    val snackbar: SnackbarHostState,
    val unavailable: () -> Unit,
    val draft: () -> Unit,
)

@Composable
internal fun rememberAndroidSystemFeedback(): AndroidSystemFeedback {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(Res.string.asp_unavailable)
    val draft = stringResource(Res.string.asp_draft_only)
    return remember(snackbar, scope, unavailable, draft) {
        AndroidSystemFeedback(snackbar,
            { scope.launch { snackbar.showSnackbar(unavailable) }; Unit },
            { scope.launch { snackbar.showSnackbar(draft) }; Unit })
    }
}

@Composable
internal fun AndroidSystemCard(content: CardListGroupScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup(content = content)
    }
}

@Composable
private fun AndroidBackgroundPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    var background by remember(state.accountEpoch, state.vehicleEpoch) { mutableStateOf(false) }
    var overlay by remember { mutableStateOf(false) }
    var recentsHelp by remember { mutableStateOf(false) }
    var rootHelp by remember { mutableStateOf(false) }
    val unknown = stringResource(Res.string.asp_unknown)
    CouiPage(title = stringResource(Res.string.asp_cbs_background_title), modifier = modifier,
        onBack = onBack, snackbarHostState = feedback.snackbar, overlays = {
            CouiOverlayDialog(show = recentsHelp, title = stringResource(Res.string.asp_cbg_recents),
                summary = stringResource(Res.string.asp_cbg_recents_body), onDismissRequest = { recentsHelp = false }) {
                DialogButtonBar(negative = null, positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), onClick = { recentsHelp = false }))
            }
            CouiOverlayDialog(show = rootHelp, title = stringResource(Res.string.asp_crp_confirm),
                summary = stringResource(Res.string.asp_crp_confirm_body), onDismissRequest = { rootHelp = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel), onClick = { rootHelp = false }),
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), onClick = { rootHelp = false; feedback.unavailable() }),
                )
            }
        }) {
        item("background_main") {
            AndroidSystemCard {
                item { SwitchPreference(title = stringResource(Res.string.asp_cs_background_enabled), summary = stringResource(Res.string.asp_cs_background_hint),
                    checked = background, onCheckedChange = { background = it; feedback.draft() }) }
                item { BasicComponent(title = stringResource(Res.string.asp_cs_service_state), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_periodic_job), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_monitor_scope_title), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_monitor_queue_title), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_monitor_success_title), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_monitor_retry_title), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_cs_refresh), onClick = feedback.unavailable) }
            }
        }
        item("background_protection") {
            PreferenceCategory(title = stringResource(Res.string.asp_cbg_protection))
            AndroidSystemCard {
                item { SwitchPreference(title = stringResource(Res.string.asp_cbg_overlay), summary = stringResource(Res.string.asp_cbg_overlay_hint),
                    checked = overlay, onCheckedChange = { overlay = it; feedback.draft() }) }
                item { BasicComponent(title = stringResource(Res.string.asp_cbg_overlay_state), summary = unknown) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cbg_overlay_permission), onClick = feedback.unavailable) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cbg_tile_add), summary = stringResource(Res.string.asp_cbg_tile_hint), onClick = feedback.unavailable) }
            }
            PreferenceCategory(title = stringResource(Res.string.asp_cbg_root))
            AndroidSystemCard {
                item { BasicComponent(title = stringResource(Res.string.asp_crp_permission), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_crp_supervisor), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_crp_business), summary = unknown) }
                item { ArrowPreference(title = stringResource(Res.string.asp_crp_request), summary = stringResource(Res.string.asp_crp_automatic), onClick = { rootHelp = true }) }
            }
        }
        item("runtime_details") {
            PreferenceCategory(title = stringResource(Res.string.asp_cs_runtime_details))
            AndroidSystemCard {
                item { BasicComponent(title = stringResource(Res.string.asp_cbg_heartbeat), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_cs_last_poll), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_cs_updated_at), summary = unknown) }
                item { BasicComponent(title = stringResource(Res.string.asp_cs_widget_bound), summary = unknown) }
            }
        }
        item("system_settings") {
            PreferenceCategory(title = stringResource(Res.string.asp_cbg_system))
            AndroidSystemCard {
                item { ArrowPreference(title = stringResource(Res.string.asp_cs_battery_optimization), summary = unknown, onClick = feedback.unavailable) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cs_exact_alarm), summary = unknown, onClick = feedback.unavailable) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cbg_autostart), summary = stringResource(Res.string.asp_cbg_autostart_hint), onClick = feedback.unavailable) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cbg_recents), summary = stringResource(Res.string.asp_cbg_recents_hint), onClick = { recentsHelp = true }) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cs_system_settings), onClick = feedback.unavailable) }
            }
        }
    }
}

@Composable
private fun AndroidNotificationsPage(state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    var drafts by remember(state.accountEpoch) { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    CouiPage(title = stringResource(Res.string.asp_cbs_notifications_title), modifier = modifier,
        onBack = onBack, snackbarHostState = feedback.snackbar) {
        item("notification_permission") {
            PreferenceCategory(title = stringResource(Res.string.asp_cbs_notification_permission))
            AndroidSystemCard { item { ArrowPreference(title = stringResource(Res.string.asp_cs_permission),
                summary = stringResource(Res.string.asp_unknown), onClick = feedback.unavailable) } }
        }
        item("notification_history") {
            PreferenceCategory(title = stringResource(Res.string.asp_cs_notify_history))
            AndroidSystemCard { item { ArrowPreference(title = stringResource(Res.string.asp_cs_notify_history),
                summary = stringResource(Res.string.asp_cbs_notify_history_description), onClick = { onOpen("notification_history") }) } }
        }
        item("notification_groups") {
            PreferenceCategory(title = stringResource(Res.string.asp_cs_notification_groups))
            AndroidSystemCard {
                androidNotificationGroups.forEach { group -> item(key = group.id) {
                    SwitchPreference(title = stringResource(group.title), summary = stringResource(group.description),
                        checked = drafts[group.id] == true, onCheckedChange = { drafts = drafts + (group.id to it); feedback.draft() })
                } }
            }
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
private fun AndroidNotificationHistoryPage(onBack: () -> Unit, modifier: Modifier) {
    CouiPage(title = stringResource(Res.string.asp_cs_notify_history), modifier = modifier, onBack = onBack) {
        item("notification_history_empty") {
            AndroidSystemCard { item { BasicComponent(summary = stringResource(Res.string.asp_cs_notify_history_empty)) } }
        }
    }
}

@Composable
private fun AndroidSystemRecoveryPage(onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    CouiPage(title = stringResource(Res.string.asp_cm_title), modifier = modifier, onBack = onBack, snackbarHostState = feedback.snackbar) {
        item("migration_guide") {
            AndroidSystemCard {
                item { BasicComponent(title = stringResource(Res.string.asp_cm_prepare_title), summary = stringResource(Res.string.asp_cm_scope)) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cm_backup_pick), summary = stringResource(Res.string.asp_cm_backup_scope), onClick = feedback.unavailable) }
            }
        }
    }
}
