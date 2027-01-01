package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.ExpandableGroupContent
import io.github.suqi8.coui.kmp.basic.ExpandableGroupHeader
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidNotificationHistoryPage(state: AppState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("notification_history", state, feedback.snackbar)
    val (pulling, pullRefresh) = rememberCouiPullRefresh(session.busy) { session.refresh() }
    var selectedFilter by rememberSaveable { mutableStateOf(0) }
    val projection = remember(session, session.loaded, session.data) {
        projectNotificationHistory(session.loaded, session.data)
    }
    val visible by remember(session, projection) {
        derivedStateOf { filterNotificationHistoryEntries(projection.entries, persistent = selectedFilter == 1) }
    }
    CouiPage(
        title = stringResource(Res.string.asp_cs_notify_history), modifier = modifier, onBack = onBack,
        snackbarHostState = feedback.snackbar, refreshing = pulling, onRefresh = pullRefresh,
    ) {
        item("history_filter") {
            SegmentButton(
                items = listOf(
                    stringResource(Res.string.nh_history_filter_normal),
                    stringResource(Res.string.nh_history_filter_persistent),
                ),
                selectedIndex = selectedFilter.coerceIn(0, 1),
                onSelectedIndexChange = { selectedFilter = it.coerceIn(0, 1) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }
        when (projection.state) {
            NotificationHistoryLoadState.Loading -> item("history_loading") {
                NotificationHistoryStateCard(stringResource(Res.string.nh_loading))
            }
            NotificationHistoryLoadState.Error -> item("history_error") {
                NotificationHistoryStateCard(stringResource(Res.string.nh_history_error))
            }
            NotificationHistoryLoadState.Unknown -> item("history_unknown") {
                NotificationHistoryStateCard(stringResource(Res.string.nh_history_unknown))
            }
            NotificationHistoryLoadState.Empty -> item("history_empty") {
                NotificationHistoryStateCard(stringResource(Res.string.asp_cs_notify_history_empty))
            }
            NotificationHistoryLoadState.Content -> {
                if (visible.isEmpty()) item("history_filtered_empty") {
                    NotificationHistoryStateCard(stringResource(Res.string.nh_history_filtered_empty))
                }
                visible.forEach { entry ->
                    item(key = "history_${entry.stableKey}") {
                        NotificationHistoryCard(entry, Modifier.animateItem(fadeOutSpec = null, placementSpec = null))
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationHistoryStateCard(message: String) {
    AndroidSystemCard { item { BasicComponent(summary = message) } }
}

/** One accessible COUI disclosure per event; its message remains selectable and wraps naturally. */
@Composable
private fun NotificationHistoryCard(entry: NotificationHistoryEntryProjection, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable(entry.stableKey) { mutableStateOf(false) }
    val title = entry.title.ifBlank { stringResource(Res.string.nh_no_title) }
    val time = entry.atMillis.takeIf { it > 0 }?.let {
        formatHomeLocalDateTime(it, "yyyy-MM-dd HH:mm:ss")
    } ?: stringResource(Res.string.asp_unknown)
    val headerSummary = listOf(
        stringResource(Res.string.nh_type, notificationHistoryKindLabel(entry.kind)),
        stringResource(Res.string.nh_time, time),
    ).joinToString(" · ")
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), animateHeight = false) {
        ExpandableGroupHeader(
            title = title,
            expanded = expanded,
            onExpandedChange = { expanded = it },
            summary = headerSummary,
        )
        ExpandableGroupContent(expanded = expanded) {
            if (expanded) SelectionContainer {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(Res.string.nh_history_update_count, entry.updateCount.toString()),
                        style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                    Text(
                        stringResource(when (entry.deliveryState) {
                            NotificationHistoryDeliveryState.Submitted -> Res.string.nh_submitted
                            NotificationHistoryDeliveryState.Failed -> Res.string.nh_failed
                            NotificationHistoryDeliveryState.Unknown -> Res.string.nh_status_unknown
                        }),
                        style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                    if (entry.mergedCount > 1) {
                        Text(
                            stringResource(Res.string.nh_legacy_count, entry.mergedCount.toString()),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                    if (entry.reason.isNotBlank()) {
                        Text(stringResource(Res.string.nh_history_additional_note),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        Text(entry.reason, style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelPrimary)
                    }
                    if (entry.legacyContentMissing) {
                        Text(stringResource(Res.string.nh_legacy_missing),
                            style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    }
                    val fields = notificationHistoryContentFields(entry)
                    if (fields.isEmpty() && !entry.legacyContentMissing) {
                        Text(stringResource(if (entry.contentCaptured) Res.string.nh_no_body else Res.string.nh_not_captured),
                            style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    }
                    fields.forEach { field ->
                        Text(stringResource(notificationHistoryFieldLabel(field.kind)),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        Text(field.value, style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun notificationHistoryKindLabel(kind: String): String = when (kind) {
    "service" -> stringResource(Res.string.asp_cs_notify_service)
    "message" -> stringResource(Res.string.asp_cs_notify_message)
    "charge_start" -> stringResource(Res.string.asp_cs_notify_charge_start)
    "charge_progress" -> stringResource(Res.string.asp_cs_notify_charge_progress)
    "charge_full" -> stringResource(Res.string.asp_cs_notify_charge_full)
    "charge_stop" -> stringResource(Res.string.asp_cs_notify_charge_stop)
    "task" -> stringResource(Res.string.asp_cs_notify_task)
    "low" -> stringResource(Res.string.asp_cs_notify_low)
    "offline" -> stringResource(Res.string.asp_cs_notify_offline)
    "tire" -> stringResource(Res.string.asp_cs_notify_tire)
    "auth" -> stringResource(Res.string.asp_cs_notify_auth)
    "capture" -> stringResource(Res.string.asp_cs_notify_capture)
    "action" -> stringResource(Res.string.asp_cs_notify_action)
    "ride" -> stringResource(Res.string.nh_history_kind_ride)
    "cast" -> stringResource(Res.string.nh_history_kind_cast)
    "carlife" -> stringResource(Res.string.nh_history_kind_carlife)
    else -> kind.ifBlank { stringResource(Res.string.nh_history_kind_unknown) }
}

private fun notificationHistoryFieldLabel(kind: NotificationHistoryContentKind): StringResource = when (kind) {
    NotificationHistoryContentKind.Text -> Res.string.nh_text
    NotificationHistoryContentKind.ExpandedTitle -> Res.string.nh_expanded_title
    NotificationHistoryContentKind.ExpandedText -> Res.string.nh_expanded
    NotificationHistoryContentKind.Summary -> Res.string.nh_summary
    NotificationHistoryContentKind.AdditionalText -> Res.string.nh_subtext
}

internal enum class NotificationHistoryLoadState { Loading, Error, Unknown, Empty, Content }
internal enum class NotificationHistoryDeliveryState { Submitted, Failed, Unknown }
internal enum class NotificationHistoryContentKind { Text, ExpandedTitle, ExpandedText, Summary, AdditionalText }

internal data class NotificationHistoryContentField(
    val kind: NotificationHistoryContentKind,
    val value: String,
)

internal data class NotificationHistoryEntryProjection(
    val stableKey: String,
    val kind: String,
    val atMillis: Long,
    val title: String,
    val updateCount: Long,
    val mergedCount: Long,
    val deliveryState: NotificationHistoryDeliveryState,
    val reason: String,
    val legacyContentMissing: Boolean,
    val contentCaptured: Boolean,
    val text: String,
    val expandedTitle: String,
    val expandedText: String,
    val summary: String,
    val additionalText: String,
)

internal data class NotificationHistoryProjection(
    val state: NotificationHistoryLoadState,
    val entries: List<NotificationHistoryEntryProjection> = emptyList(),
)

// These are the established state-card kinds in NotificationHistoryPolicy.replaceState.
private val persistentNotificationKinds = setOf("service", "ride", "charge_progress", "cast", "carlife")

internal fun notificationHistoryStableKey(eventId: String, index: Int): String =
    eventId.ifBlank { "notification-$index" }

internal fun notificationHistoryEntryProjection(row: JsonObject, index: Int): NotificationHistoryEntryProjection {
    val delivery = when ((row["ok"] as? JsonPrimitive)?.booleanOrNull) {
        true -> NotificationHistoryDeliveryState.Submitted
        false -> NotificationHistoryDeliveryState.Failed
        null -> NotificationHistoryDeliveryState.Unknown
    }
    return NotificationHistoryEntryProjection(
        stableKey = notificationHistoryStableKey(row.systemText("eventId"), index),
        kind = row.systemText("kind"),
        atMillis = row.systemLong("at"),
        title = row.systemText("title"),
        updateCount = row.systemLong("updates").takeIf { it > 0 } ?: 1L,
        mergedCount = row.systemLong("mergedCount"),
        deliveryState = delivery,
        reason = row.systemText("reason"),
        legacyContentMissing = row.systemFlag("legacyContentMissing"),
        contentCaptured = row.systemFlag("contentCaptured"),
        text = row.systemText("text"),
        expandedTitle = row.systemText("bigTitle"),
        expandedText = row.systemText("bigText"),
        summary = row.systemText("summary"),
        additionalText = row.systemText("subText"),
    )
}

internal fun notificationHistoryContentFields(entry: NotificationHistoryEntryProjection): List<NotificationHistoryContentField> =
    listOf(
        NotificationHistoryContentField(NotificationHistoryContentKind.Text, entry.text),
        NotificationHistoryContentField(NotificationHistoryContentKind.ExpandedTitle, entry.expandedTitle),
        NotificationHistoryContentField(NotificationHistoryContentKind.ExpandedText, entry.expandedText),
        NotificationHistoryContentField(NotificationHistoryContentKind.Summary, entry.summary),
        NotificationHistoryContentField(NotificationHistoryContentKind.AdditionalText, entry.additionalText),
    ).filter { it.value.isNotBlank() }.distinctBy { it.value }

internal fun notificationHistoryIsPersistent(entry: NotificationHistoryEntryProjection): Boolean =
    entry.kind.trim().lowercase() in persistentNotificationKinds

internal fun filterNotificationHistoryEntries(
    entries: List<NotificationHistoryEntryProjection>,
    persistent: Boolean,
): List<NotificationHistoryEntryProjection> =
    entries.filter { notificationHistoryIsPersistent(it) == persistent }

private fun JsonObject.hasNotificationHistoryError(): Boolean {
    val error = this["error"]
    val errorMarked = when (error) {
        null, JsonNull -> false
        is JsonPrimitive -> error.booleanOrNull ?: !error.contentOrNull.isNullOrBlank()
        else -> true
    }
    val status = systemText("status")
    return systemFlag("readError") || systemFlag("failed") || errorMarked ||
        status.equals("error", ignoreCase = true) || status.equals("failed", ignoreCase = true)
}

internal fun projectNotificationHistory(
    loaded: Boolean,
    data: JsonObject,
): NotificationHistoryProjection {
    if (data.hasNotificationHistoryError()) return NotificationHistoryProjection(NotificationHistoryLoadState.Error)
    if (!loaded) return NotificationHistoryProjection(NotificationHistoryLoadState.Loading)
    val rows = data["rows"] as? JsonArray ?: return NotificationHistoryProjection(NotificationHistoryLoadState.Unknown)
    if (rows.isEmpty()) return NotificationHistoryProjection(NotificationHistoryLoadState.Empty)
    val entries = rows.mapIndexedNotNull { index, row ->
        (row as? JsonObject)?.let { notificationHistoryEntryProjection(it, index) }
    }
    return if (entries.isEmpty()) NotificationHistoryProjection(NotificationHistoryLoadState.Unknown)
    else NotificationHistoryProjection(NotificationHistoryLoadState.Content, entries)
}
