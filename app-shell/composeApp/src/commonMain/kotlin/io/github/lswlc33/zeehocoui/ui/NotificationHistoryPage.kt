package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidNotificationHistoryPage(state: AppState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("notification_history", state, feedback.snackbar)
    CouiPage(
        title = stringResource(Res.string.asp_cs_notify_history), modifier = modifier, onBack = onBack,
        snackbarHostState = feedback.snackbar, onRefresh = { session.refresh() },
    ) {
        val rows = session.data.systemRows("rows")
        if (rows.isEmpty()) item("history_empty") {
            AndroidSystemCard { item { BasicComponent(summary = stringResource(
                if (session.loaded) Res.string.asp_cs_notify_history_empty else Res.string.nh_loading,
            )) } }
        }
        rows.forEachIndexed { index, row ->
            item("history_" + row.systemText("eventId").ifBlank { index.toString() }) {
                NotificationHistoryCard(row)
            }
        }
    }
}

/** A notification is a document, not a two-line preference summary: retain selectable, wrapping text. */
@Composable
private fun NotificationHistoryCard(row: JsonObject, modifier: Modifier = Modifier) {
    val title = row.systemText("title").ifBlank { stringResource(Res.string.nh_no_title) }
    val fields = listOf(
        Res.string.nh_text to row.systemText("text"),
        Res.string.nh_expanded_title to row.systemText("bigTitle"),
        Res.string.nh_expanded to row.systemText("bigText"),
        Res.string.nh_summary to row.systemText("summary"),
        Res.string.nh_subtext to row.systemText("subText"),
    ).filter { it.second.isNotBlank() }.distinctBy { it.second }
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        SelectionContainer {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = COUITheme.textStyles.headlineXS, color = COUITheme.colorScheme.labelPrimary)
                Text(
                    listOfNotNull(
                        row.systemLong("at").takeIf { it > 0 }?.let { formatHomeLocalDateTime(it, "yyyy-MM-dd HH:mm:ss") },
                        stringResource(when {
                            "ok" !in row -> Res.string.nh_status_unknown
                            row.systemFlag("ok") -> Res.string.nh_submitted
                            else -> Res.string.nh_failed
                        }),
                        row.systemText("reason").takeIf(String::isNotBlank),
                        row.systemLong("updates").takeIf { it > 1 }?.let {
                            stringResource(Res.string.nh_updates_compact, it.toString())
                        },
                        row.systemLong("mergedCount").takeIf { it > 1 }?.let { stringResource(Res.string.nh_legacy_count, it.toString()) },
                    ).joinToString(" · "),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                )
                if (row.systemFlag("legacyContentMissing")) {
                    Text(stringResource(Res.string.nh_legacy_missing), style = COUITheme.textStyles.bodyM,
                        color = COUITheme.colorScheme.labelSecondary)
                }
                if (fields.isEmpty() && !row.systemFlag("legacyContentMissing")) {
                    Text(stringResource(if (row.systemFlag("contentCaptured")) Res.string.nh_no_body else Res.string.nh_not_captured),
                        style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                }
                fields.forEach { (label, content) ->
                    if (fields.size > 1) Text(stringResource(label), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    Text(content, style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelPrimary)
                }
            }
        }
    }
}
