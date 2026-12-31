package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort
import io.github.lswlc33.zeehocoui.platform.SystemHostIdentity
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The page reads facts only; every permission, service and ROOT action remains a user action. */
@Composable
internal fun BackgroundProtectionPage(
    state: AppState,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val feedback = rememberAndroidSystemFeedback()
    val port = LocalSystemHostPort.current
    val identity = SystemHostIdentity.capture(state)
    val scope = rememberCoroutineScope()
    val session = remember(port, identity, scope, feedback.snackbar) {
        AndroidSystemSession(port, identity, "background", scope, feedback.snackbar)
    }

    val focused = LocalWindowInfo.current.isWindowFocused
    var readFailed by remember(session) { mutableStateOf(false) }
    var reading by remember(session) { mutableStateOf(false) }
    // Reuses the session identity/generation checks and post-action readback, without the shared
    // unconditional poll. Losing focus or leaving this page cancels this read-only loop.
    LaunchedEffect(session, focused) {
        if (!focused) return@LaunchedEffect
        reading = true
        try { session.load(); readFailed = false }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { readFailed = true }
        finally { reading = false }
        while (isActive) {
            delay(3_000)
            if (!session.busy && !reading) {
                try { session.load(); readFailed = false }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { readFailed = true }
            }
        }
    }
    val data = session.data
    val facts = remember(data) { backgroundProtectionFacts(data) }
    var confirmation by remember(session) { mutableStateOf("") }
    var recentsHelp by remember(session) { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    val ready = session.loaded && !session.busy && !readFailed
    val canOpen = session.loaded && !session.busy
    val checkStatus: () -> Unit = {
        if (!session.busy && !reading && focused) scope.launch {
            reading = true
            try { session.load(); readFailed = false }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { readFailed = true }
            finally { reading = false }
        }
        Unit
    }
    val (pulling, pullRefresh) = rememberCouiPullRefresh(reading || session.busy) { checkStatus() }
    CouiPage(
        title = stringResource(Res.string.bg_feedback_title),
        modifier = modifier,
        onBack = onBack,
        snackbarHostState = feedback.snackbar,
        refreshing = pulling,
        onRefresh = pullRefresh,
        overlays = {
            CouiOverlayDialog(
                show = recentsHelp,
                title = stringResource(Res.string.bg_feedback_recents),
                summary = stringResource(Res.string.asp_cbg_recents_body),
                onDismissRequest = { recentsHelp = false },
            ) {
                DialogButtonBar(negative = null, positive = DialogButtonBarAction(
                    stringResource(Res.string.asp_cs_confirm),
                ) { recentsHelp = false })
            }
            CouiOverlayDialog(
                show = confirmation.isNotEmpty(),
                title = stringResource(when (confirmation) {
                    "root.request" -> Res.string.asp_crp_confirm
                    "overlay.set" -> Res.string.bg_feedback_overlay
                    else -> Res.string.bg_feedback_restart_confirm
                }),
                summary = stringResource(when (confirmation) {
                    "root.request" -> Res.string.asp_crp_confirm_body
                    "overlay.set" -> Res.string.asp_cbg_overlay_hint
                    else -> Res.string.bg_feedback_restart_body
                }),
                onDismissRequest = { confirmation = "" },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { confirmation = "" },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm)) {
                        val action = confirmation
                        confirmation = ""
                        if (action.isNotEmpty() && ready) session.run(action, systemArgs("enabled" to JsonPrimitive(true)))
                    },
                )
            }
        },
    ) {
        item("background_current") {
            key(identity) {
            PreferenceCategory(title = stringResource(Res.string.bg_feedback_current))
            AndroidSystemCard {
                if (!session.loaded) item {
                    BasicComponent(
                        title = stringResource(when {
                            readFailed -> Res.string.bg_feedback_read_failed
                            reading -> Res.string.feedback_system_status_reading
                            else -> Res.string.feedback_system_status_waiting_focus
                        }),
                        summary = if (readFailed) stringResource(Res.string.bg_feedback_read_failed_detail,
                            systemTime(facts.observedAt ?: 0)) else null,
                        endActions = { if (reading) CircularProgressIndicator(size = 24.dp) },
                    )
                } else {
                    item { BasicComponent(title = stringResource(backgroundSyncTitle(facts.syncState)), summary = backgroundSyncDetail(facts)) }
                    if (readFailed) item {
                        BasicComponent(title = stringResource(Res.string.bg_feedback_read_failed),
                            summary = stringResource(Res.string.bg_feedback_read_failed_detail, systemTime(facts.observedAt ?: 0)))
                    }
                    item {
                        BackgroundFactRow(
                            Res.string.bg_feedback_last_success,
                            backgroundElapsed(facts.lastSuccess, facts.observedAt),
                            Res.string.bg_feedback_last_success_purpose,
                        )
                    }
                }
                item("background_accounts") { DashboardCardVisibility(session.loaded && facts.needsAccount, animateInitial = true) { active ->
                    BackgroundCheckRow(
                        Res.string.bg_feedback_accounts,
                        if ((facts.authenticationRequired ?: 0) > 0) stringResource(Res.string.bg_feedback_auth_required, facts.authenticationRequired!!.toInt())
                        else stringResource(Res.string.bg_feedback_needs_account),
                        Res.string.bg_feedback_accounts_purpose, Res.string.bg_feedback_open_accounts, canOpen && active,
                    ) { if (active) onOpen("account_management") }
                } }
                item("background_retry") { DashboardCardVisibility(session.loaded && (facts.retrying ?: 0) > 0, animateInitial = true) { active ->
                    BackgroundCheckRow(
                        Res.string.bg_feedback_retry,
                        stringResource(Res.string.bg_feedback_retry_count, facts.retrying!!.toInt()),
                        Res.string.bg_feedback_retry_purpose, Res.string.bg_feedback_check, canOpen && active,
                        { if (active) checkStatus() },
                    )
                } }
                item { BasicComponent(title = stringResource(Res.string.bg_feedback_check), enabled = !reading && !session.busy, onClick = checkStatus) }
            }
            }
        }
        item("background_daily") {
            key(identity) { DashboardCardVisibility(session.loaded, animateInitial = true) { active ->
                Column {
            PreferenceCategory(title = stringResource(Res.string.bg_feedback_daily))
            Box(Modifier) { AndroidSystemCard {
                item {
                    SwitchPreference(
                        title = backgroundTitle(Res.string.bg_feedback_sync_switch,
                            backgroundBoolean(facts.enabled, Res.string.bg_feedback_enabled, Res.string.bg_feedback_disabled)),
                        summary = stringResource(Res.string.bg_feedback_sync_purpose),
                        checked = facts.enabled == true,
                        enabled = ready && active && facts.enabled != null,
                        onCheckedChange = { enabled ->
                            if (active && enabled) confirmation = "background.set"
                            else if (active) session.run("background.set", systemArgs("enabled" to JsonPrimitive(false)))
                        },
                    )
                }
                item("daily_plan") { DashboardCardVisibility(facts.enabled != null || facts.scheduled != null || facts.scheduledReadError) { active ->
                    BackgroundFactRow(Res.string.bg_feedback_plan,
                        if (facts.scheduledReadError) stringResource(Res.string.feedback_system_status_schedule_read_error)
                        else backgroundBoolean(facts.scheduled, Res.string.bg_feedback_scheduled, Res.string.bg_feedback_not_scheduled),
                        Res.string.bg_feedback_plan_purpose)
                } }
                item("daily_restart") { DashboardCardVisibility(facts.canRetryService) { active ->
                    BasicComponent(title = stringResource(Res.string.bg_feedback_restart),
                        summary = stringResource(Res.string.bg_feedback_restart_purpose), enabled = ready && active,
                        onClick = { if (active) confirmation = "background.set" })
                } }
                item("daily_stop") { DashboardCardVisibility(facts.syncState == BackgroundSyncState.DisabledServiceRunning) { active ->
                    BasicComponent(title = stringResource(Res.string.bg_feedback_stop),
                        summary = stringResource(Res.string.bg_feedback_stop_purpose), enabled = ready && active,
                        onClick = { if (active) session.run("background.set", systemArgs("enabled" to JsonPrimitive(false))) })
                } }
            }
                }
            }
        } } }
        item("background_system") {
            key(identity) { DashboardCardVisibility(session.loaded, animateInitial = true) { active ->
                Column {
            PreferenceCategory(title = stringResource(Res.string.bg_feedback_system))
            Box(Modifier) { AndroidSystemCard {
                item {
                    BackgroundCheckRow(
                        Res.string.bg_feedback_battery,
                        backgroundBoolean(facts.batteryIgnoring, Res.string.bg_feedback_allowed, Res.string.bg_feedback_battery_restricted),
                        Res.string.bg_feedback_battery_purpose,
                        Res.string.bg_feedback_open_battery,
                        canOpen && active,
                    ) { if (active) session.run("settings.battery") }
                }
                item {
                    val status = when {
                        facts.notificationsAllowed == false -> Res.string.bg_feedback_notification_blocked
                        facts.serviceNotificationsAllowed == false -> Res.string.bg_feedback_channel_blocked
                        facts.notificationsAllowed == true && facts.serviceNotificationsAllowed == true -> Res.string.bg_feedback_allowed
                        else -> Res.string.bg_feedback_unknown
                    }
                    BackgroundCheckRow(
                        Res.string.bg_feedback_notifications,
                        stringResource(status),
                        Res.string.bg_feedback_notifications_purpose,
                        Res.string.bg_feedback_open_notifications,
                        canOpen && active,
                    ) { if (active) session.run("settings.notifications") }
                }
                item {
                    val status = backgroundOverlayState(facts)
                    val overlayAction = when {
                        facts.overlayEnabled == false -> "enable"
                        facts.overlayEnabled == true && facts.overlayGranted == false -> "permission"
                        facts.overlayEnabled == null -> "permission"
                        else -> "refresh"
                    }
                    BackgroundCheckRow(
                        Res.string.bg_feedback_overlay,
                        status,
                        Res.string.bg_feedback_overlay_purpose,
                        when (overlayAction) {
                            "enable" -> Res.string.bg_feedback_enable_overlay
                            "permission" -> Res.string.bg_feedback_open_overlay
                            else -> Res.string.bg_feedback_check
                        },
                        canOpen && active,
                    ) {
                        if (active) when (overlayAction) {
                            "enable" -> confirmation = "overlay.set"
                            "permission" -> session.run("settings.overlay")
                            else -> session.run("background.refresh")
                        }
                    }
                }
                item {
                    BackgroundCheckRow(
                        Res.string.bg_feedback_system_help,
                        stringResource(Res.string.bg_feedback_not_verified),
                        Res.string.bg_feedback_system_help_purpose,
                        Res.string.bg_feedback_open_autostart,
                        canOpen && active,
                    ) { if (active) session.run("settings.autostart") }
                }
                item {
                    BackgroundCheckRow(
                        Res.string.bg_feedback_recents,
                        stringResource(Res.string.bg_feedback_not_verified),
                        Res.string.bg_feedback_recents_purpose,
                        Res.string.bg_feedback_recents_action,
                        canOpen && active,
                    ) { if (active) recentsHelp = true }
                }
            }
                }
            }
        } } }
        item("background_advanced") {
            key(identity) { DashboardCardVisibility(session.loaded) { active ->
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), animateHeight = false) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = backgroundTitle(Res.string.bg_feedback_root, backgroundRootSummary(facts.rootSummary)),
                            summary = stringResource(if (advanced) Res.string.bg_feedback_collapse else Res.string.bg_feedback_expand),
                            onClick = { if (active) advanced = !advanced },
                        )
                    }
                }
                ExpandableGroupContent(expanded = advanced) {
                    if (advanced) Column(Modifier.dashboardCardHeight()) {
                        CardListGroup {
                            if (facts.rootReadError) item {
                                BasicComponent(title = stringResource(Res.string.feedback_system_status_root_read_error),
                                    summary = stringResource(Res.string.feedback_system_status_root_read_error_detail))
                            } else {
                                item {
                                    BackgroundCheckRow(Res.string.bg_feedback_root_permission,
                                        backgroundBoolean(facts.rootGranted, Res.string.bg_feedback_allowed, Res.string.bg_feedback_root_not_granted),
                                        Res.string.bg_feedback_root_permission_purpose, Res.string.bg_feedback_root_request, ready && active,
                                    ) { if (active) confirmation = "root.request" }
                                }
                                item {
                                    BackgroundFactRow(Res.string.bg_feedback_supervisor,
                                        backgroundBoolean(facts.supervisorConnected, Res.string.bg_feedback_connected, Res.string.bg_feedback_not_connected),
                                        Res.string.bg_feedback_supervisor_purpose)
                                }
                                item { BackgroundFactRow(Res.string.bg_feedback_watch, backgroundWatchState(facts), Res.string.bg_feedback_watch_purpose) }
                            }
                            item {
                                BackgroundFactRow(Res.string.bg_feedback_heartbeat,
                                    backgroundElapsed(facts.heartbeat, facts.observedAt), Res.string.bg_feedback_heartbeat_purpose)
                            }
                            item { BasicComponent(title = stringResource(Res.string.bg_feedback_check), enabled = ready && active, onClick = { if (active) checkStatus() }) }
                        }
                    }
                }
            }
        } } }
    }
}

@Composable
private fun BackgroundFactRow(title: StringResource, status: String, purpose: StringResource) {
    BasicComponent(title = backgroundTitle(title, status), summary = stringResource(purpose))
}

@Composable
private fun BackgroundCheckRow(
    title: StringResource,
    status: String,
    purpose: StringResource,
    action: StringResource?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    if (action == null) {
        BasicComponent(title = backgroundTitle(title, status), summary = stringResource(purpose))
        return
    }
    BasicComponent(
        title = backgroundTitle(title, status),
        summary = stringResource(Res.string.bg_feedback_purpose_action, stringResource(purpose), stringResource(action)),
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun backgroundTitle(title: StringResource, status: String): String =
    stringResource(Res.string.bg_feedback_title_state, stringResource(title), status)

@Composable
private fun backgroundBoolean(value: Boolean?, yes: StringResource, no: StringResource): String =
    stringResource(when (value) { true -> yes; false -> no; null -> Res.string.bg_feedback_unknown })

private fun backgroundSyncTitle(state: BackgroundSyncState): StringResource = when (state) {
    BackgroundSyncState.Unknown -> Res.string.bg_feedback_unknown
    BackgroundSyncState.Disabled -> Res.string.bg_feedback_off
    BackgroundSyncState.DisabledServiceRunning -> Res.string.bg_feedback_off_running
    BackgroundSyncState.NeedsAccount -> Res.string.bg_feedback_needs_account
    BackgroundSyncState.EnabledServiceRunning -> Res.string.bg_feedback_on_running
    BackgroundSyncState.EnabledServiceStopped -> Res.string.bg_feedback_on_stopped
}

@Composable
private fun backgroundSyncDetail(facts: BackgroundProtectionFacts): String = stringResource(when (facts.syncState) {
    BackgroundSyncState.Disabled -> Res.string.bg_feedback_off_detail
    BackgroundSyncState.DisabledServiceRunning -> Res.string.bg_feedback_off_running_detail
    BackgroundSyncState.NeedsAccount -> Res.string.bg_feedback_needs_account_detail
    BackgroundSyncState.EnabledServiceRunning -> when (facts.foreground) {
        true -> Res.string.bg_feedback_service_foreground
        false -> Res.string.bg_feedback_service_background
        null -> Res.string.bg_feedback_service_unknown
    }
    BackgroundSyncState.EnabledServiceStopped -> Res.string.bg_feedback_on_stopped_detail
    BackgroundSyncState.Unknown -> Res.string.bg_feedback_unknown
})

@Composable
private fun backgroundOverlayState(facts: BackgroundProtectionFacts): String = stringResource(when {
    facts.overlayEnabled == null -> Res.string.bg_feedback_unknown
    facts.overlayEnabled == false -> Res.string.bg_feedback_overlay_off
    facts.enabled == false -> Res.string.bg_feedback_overlay_paused
    facts.overlayGranted == false -> Res.string.bg_feedback_overlay_wait_permission
    facts.configured == false -> Res.string.bg_feedback_overlay_unconfigured
    facts.overlayState == "failed" -> Res.string.bg_feedback_overlay_failed
    facts.overlayAttached == true -> Res.string.bg_feedback_overlay_attached
    facts.overlayAttached == false -> Res.string.bg_feedback_overlay_detached
    else -> Res.string.bg_feedback_unknown
})

@Composable
private fun backgroundRootSummary(state: BackgroundRootState): String = stringResource(when (state) {
    BackgroundRootState.Unknown -> Res.string.bg_feedback_unknown
    BackgroundRootState.ReadError -> Res.string.feedback_system_status_root_read_error
    BackgroundRootState.Checking -> Res.string.bg_feedback_root_checking
    BackgroundRootState.NotGranted -> Res.string.bg_feedback_root_not_granted
    BackgroundRootState.Disconnected -> Res.string.bg_feedback_root_disconnected
    BackgroundRootState.CoolingDown -> Res.string.bg_feedback_root_cooldown
    BackgroundRootState.Watching -> Res.string.bg_feedback_root_watching
    BackgroundRootState.Paused -> Res.string.bg_feedback_root_paused
})

@Composable
private fun backgroundWatchState(facts: BackgroundProtectionFacts): String = stringResource(when {
    facts.rootReadError -> Res.string.feedback_system_status_root_read_error
    facts.rootCoolingDown == true -> Res.string.bg_feedback_watch_cooldown
    facts.rootWatching == true -> Res.string.bg_feedback_watch_active
    facts.rootReason == "background_disabled" -> Res.string.bg_feedback_watch_background_off
    facts.rootReason == "unconfigured" -> Res.string.bg_feedback_watch_unconfigured
    facts.rootReason == "legacy_module" -> Res.string.bg_feedback_watch_legacy
    facts.rootState == "failed" -> Res.string.bg_feedback_watch_failed
    facts.rootWatching == false -> Res.string.bg_feedback_watch_paused
    else -> Res.string.bg_feedback_unknown
})

@Composable
private fun backgroundElapsed(at: Long?, observedAt: Long?): String {
    if (at == null) return stringResource(Res.string.bg_feedback_unknown)
    if (at == 0L) return stringResource(Res.string.bg_feedback_none_recorded)
    if (observedAt == null || observedAt < at) return stringResource(Res.string.bg_feedback_time_unverified)
    val minutes = (observedAt - at) / 60_000
    return when {
        minutes < 1 -> stringResource(Res.string.bg_feedback_just_now)
        minutes < 60 -> stringResource(Res.string.bg_feedback_minutes_ago, minutes.toInt())
        minutes < 1_440 -> stringResource(Res.string.bg_feedback_hours_ago, (minutes / 60).toInt())
        else -> stringResource(Res.string.bg_feedback_days_ago, (minutes / 1_440).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}
