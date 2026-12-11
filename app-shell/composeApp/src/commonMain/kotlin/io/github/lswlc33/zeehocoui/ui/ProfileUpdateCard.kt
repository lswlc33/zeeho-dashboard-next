package io.github.lswlc33.zeehocoui.profile

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.CouiOverlayDialog
import io.github.lswlc33.zeehocoui.ui.LocalCouiAppFeedback
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.MarkWithDividerPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

internal class ProfileUpdateOverlayState {
    var choosing by mutableStateOf(false)
    var unavailable by mutableStateOf(false)
}

@Composable
private fun profileUpdateSourceLabel(source: ProfileUpdateSource): String = stringResource(when (source) {
    ProfileUpdateSource.CLOUDFLARE -> Res.string.profile_update_cuu_route_cloudflare
    ProfileUpdateSource.GITHUB_FILE -> Res.string.profile_update_cuu_route_github_file
    ProfileUpdateSource.GITHUB_PAGE -> Res.string.profile_update_cuu_route_github_page
    ProfileUpdateSource.GHFAST -> Res.string.profile_update_cuu_route_ghfast
    ProfileUpdateSource.GHPROXY -> Res.string.profile_update_cuu_route_ghproxy
    ProfileUpdateSource.JSDELIVR -> Res.string.profile_update_cuu_route_jsdelivr
})

/** Android's update card, with its query/download side effects supplied by the platform. */
@Composable
internal fun ProfileUpdateCard(
    model: ProfileUpdateModel,
    actions: ProfileUpdateActions,
    readOnly: Boolean,
    overlays: ProfileUpdateOverlayState,
    cardSurface: @Composable (Modifier, @Composable () -> Unit) -> Unit,
) {
    val downloading = model.phase == ProfileUpdatePhase.DOWNLOADING
    val inlineFallback = LocalCouiAppFeedback.current == null
    val available = model.phase == ProfileUpdatePhase.AVAILABLE && !readOnly && actions.download != null
    fun invoke(action: (() -> Unit)?) { if (action != null) action() else overlays.unavailable = true }
    Column {
        PreferenceCategory(title = stringResource(Res.string.profile_update_cuu_title))
        cardSurface(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item { BasicComponent(title = stringResource(Res.string.profile_update_cuu_current),
                    endActions = { ProfileTrailingValue(model.currentVersion.ifBlank { "—" }) }) }
                if (model.ciChannel) item { BasicComponent(
                    title = stringResource(Res.string.profile_update_cuu_source),
                    summary = stringResource(Res.string.profile_update_ci_source),
                ) } else item { ArrowPreference(
                    title = stringResource(Res.string.profile_update_cuu_source),
                    endActions = { ProfileTrailingValue(model.source?.let { profileUpdateSourceLabel(it) } ?: "—") },
                    enabled = !readOnly && !model.busy && actions.selectSource != null,
                    onClick = { overlays.choosing = true },
                ) }
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // 可用版本是后续动作的依据；纯检查反馈只在缺少根宿主时保留。
                        val status = when {
                            model.phase == ProfileUpdatePhase.AVAILABLE -> stringResource(Res.string.profile_update_cuu_available, model.availableVersion)
                            inlineFallback && model.phase == ProfileUpdatePhase.LATEST -> stringResource(Res.string.profile_update_cuu_latest)
                            inlineFallback && model.phase == ProfileUpdatePhase.FAILED -> stringResource(Res.string.profile_update_cuu_failed)
                            else -> null
                        }
                        if (status != null) Text(status, style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary)
                        // AVAILABLE 的附注包含测试包只读更新说明，属于持续提示。
                        if (model.error.isNotBlank() && (model.phase == ProfileUpdatePhase.AVAILABLE ||
                                inlineFallback && model.phase != ProfileUpdatePhase.FAILED)) {
                            Text(model.error, style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.error)
                        }
                        if (downloading) {
                            val progress = model.progressFraction
                            CircularProgressIndicator(size = 24.dp)
                            if (progress != null) Text(stringResource(Res.string.profile_update_cuu_download_percent,
                                (progress * 100).toInt()), style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                            Button(onClick = { invoke(actions.cancel) }, modifier = Modifier.fillMaxWidth(),
                                enabled = !readOnly, colors = ButtonDefaults.buttonColorsPrimary()) {
                                Text(stringResource(Res.string.profile_update_cuu_cancel_download))
                            }
                        } else LoadingButton(
                            text = stringResource(if (available && model.ciChannel) Res.string.profile_update_ci_open
                                else if (available) Res.string.profile_update_cuu_download else Res.string.profile_update_cuu_check),
                            onClick = { invoke(if (available) actions.download else actions.check) },
                            modifier = Modifier.fillMaxWidth(),
                            isLoading = model.phase == ProfileUpdatePhase.CHECKING,
                            loadingText = stringResource(Res.string.profile_update_cuu_checking),
                            enabled = !model.busy,
                            colors = ButtonDefaults.textButtonColorsPrimary(), materialBackdrop = false,
                        )
                        if (model.releaseNotes != null) {
                            Text(stringResource(Res.string.profile_update_cuu_notes), style = COUITheme.textStyles.bodyM,
                                color = COUITheme.colorScheme.labelPrimary)
                            Text(model.releaseNotes.ifBlank { stringResource(Res.string.profile_update_cuu_no_notes) },
                                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        }
                    }
                }
            }
        }
    }
}

/** These overlays stay in the page overlay slot, outside the lazy card's lifetime. */
@Composable
internal fun ProfileUpdateOverlays(
    model: ProfileUpdateModel,
    actions: ProfileUpdateActions,
    readOnly: Boolean,
    state: ProfileUpdateOverlayState,
) {
    LaunchedEffect(readOnly, model.busy, model.ciChannel) { if (readOnly || model.busy || model.ciChannel) state.choosing = false }
    CouiOverlayDialog(show = state.choosing && !readOnly && !model.busy && !model.ciChannel,
        title = stringResource(Res.string.profile_update_cuu_source),
        onDismissRequest = { state.choosing = false },
        customContent = {
            CardListGroup {
                ProfileUpdateSource.entries.forEach { source ->
                    item { MarkWithDividerPreference(
                        title = profileUpdateSourceLabel(source), checked = model.source == source,
                        onCheckedChange = {
                            state.choosing = false
                            if (actions.selectSource != null) actions.selectSource.invoke(source)
                            else state.unavailable = true
                        },
                        onClick = {
                            state.choosing = false
                            if (actions.selectSource != null) actions.selectSource.invoke(source)
                            else state.unavailable = true
                        },
                    ) }
                }
            }
        },
    ) { DialogButtonBar(negative = null,
        positive = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { state.choosing = false }) }
    CouiOverlayDialog(show = state.unavailable,
        title = stringResource(Res.string.profile_update_cuu_title),
        summary = stringResource(Res.string.profile_update_unavailable),
        onDismissRequest = { state.unavailable = false },
    ) { DialogButtonBar(negative = null,
        positive = DialogButtonBarAction(stringResource(Res.string.ios_confirm)) { state.unavailable = false }) }
}
