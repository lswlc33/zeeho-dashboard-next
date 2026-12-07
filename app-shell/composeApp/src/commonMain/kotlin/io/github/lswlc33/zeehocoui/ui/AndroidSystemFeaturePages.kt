package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.basic.Check
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Email
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

public val androidSystemFeatureRoutes: Set<String> = setOf("messages", "services")

/** Original Android secondary views. Composition only reads the caller's existing snapshot. */
@Composable
public fun AndroidSystemFeaturePage(
    id: String,
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    require(id in androidSystemFeatureRoutes) { "Unsupported Android system feature: $id" }
    key(state.currentAccountId, state.accountEpoch, state.selectedVin, state.vehicleEpoch) {
        when (id) {
            "messages" -> AndroidSystemMessagesPage(state, onBack, modifier)
            "services" -> AndroidSystemServicesPage(state, onBack, modifier)
        }
    }
}

@Composable
private fun AndroidSystemMessagesPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val inbox = androidSystemMessages(state)
    var confirmReadAll by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<AndroidSystemMessage?>(null) }
    val unknown = stringResource(Res.string.asp_message_unread_unknown)
    CouiPage(
        title = stringResource(Res.string.asp_cmi_title),
        subtitle = inbox.unreadCount?.let { stringResource(Res.string.asp_cmi_unread_total, it) } ?: unknown,
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = feedback.snackbar,
        actions = {
            IconButton(onClick = { confirmReadAll = true }) {
                Icon(COUIIcons.Basic.Check, stringResource(Res.string.asp_cms_read_all), Modifier.size(24.dp))
            }
            IconButton(onClick = feedback.unavailable) {
                Icon(COUIIcons.Refresh, stringResource(Res.string.asp_cms_refresh), Modifier.size(24.dp))
            }
        },
        overlays = {
            CouiOverlayDialog(
                show = confirmReadAll,
                title = stringResource(Res.string.asp_cms_read_all),
                summary = stringResource(Res.string.asp_cmi_read_all_confirm),
                onDismissRequest = { confirmReadAll = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { confirmReadAll = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), recommended = true) {
                        confirmReadAll = false
                        feedback.unavailable()
                    },
                )
            }
            detail?.let { message ->
                val title = message.title.ifBlank { stringResource(Res.string.asp_home_msg_untitled) }
                val imageNotice = if (message.imageUrl == null) "" else stringResource(Res.string.asp_message_image_unavailable)
                CouiOverlayDialog(
                    show = true,
                    title = title,
                    summary = listOf(message.body, imageNotice).filter(String::isNotBlank).joinToString("\n\n"),
                    onDismissRequest = { detail = null },
                ) {
                    DialogButtonBar(negative = null,
                        positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), recommended = true) { detail = null })
                }
            }
        },
    ) {
        item("message_section") { PreferenceCategory(title = stringResource(Res.string.asp_cmi_vehicle_section)) }
        if (inbox.rows.isEmpty()) {
            item("message_empty") {
                Text(stringResource(if (inbox.loaded) Res.string.asp_home_msg_empty else Res.string.asp_home_msg_not_loaded),
                    style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.fillMaxWidth().padding(16.dp))
            }
        } else {
            item("message_rows") {
                AndroidSystemCard {
                    inbox.rows.forEach { message ->
                        item {
                            val status = stringResource(if (message.unread) Res.string.asp_home_msg_unread_row else Res.string.asp_home_msg_read_row)
                            BasicComponent(
                                title = message.title.ifBlank { stringResource(Res.string.asp_home_msg_untitled) },
                                summary = listOf(status, message.time).filter(String::isNotBlank).joinToString(" · "),
                                startAction = { Icon(COUIIcons.Email, null, Modifier.size(24.dp),
                                    tint = if (message.unread) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary) },
                                startBadge = message.unread,
                                endIcon = { Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelTertiary) },
                                onClick = { detail = message },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AndroidSystemServicesPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val service = androidSystemService(state)
    val unknown = stringResource(Res.string.asp_unknown)
    val loaded = state.account != null && state.responses["service_recharge"]?.ok == true
    CouiPage(title = stringResource(Res.string.asp_cf_services), onBack = onBack, modifier = modifier) {
        item("services") {
            AndroidSystemCard {
                if (service == null) {
                    item { BasicComponent(summary = stringResource(if (loaded) Res.string.asp_sv_no_service else Res.string.asp_service_not_loaded)) }
                } else {
                    item { BasicComponent(title = stringResource(Res.string.asp_sv_vehicle), summary = service.vehicle.ifBlank { unknown }) }
                    item { BasicComponent(title = stringResource(Res.string.asp_sv_end_date), summary = service.endDate.ifBlank { unknown }) }
                    item { BasicComponent(title = stringResource(Res.string.asp_sv_days_left), summary = service.daysLeft.ifBlank { unknown }) }
                    item { BasicComponent(title = stringResource(Res.string.asp_sv_activate_date), summary = service.activateDate.ifBlank { unknown }) }
                    item { BasicComponent(title = stringResource(Res.string.asp_sv_raw_status), summary = service.rawStatus.ifBlank { unknown }) }
                    item { BasicComponent(summary = stringResource(Res.string.asp_sv_status_note)) }
                }
            }
        }
    }
}
