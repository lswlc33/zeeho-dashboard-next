package io.github.lswlc33.zeehocoui.profile

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.CouiOverlayDialog
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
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
    val uriHandler = LocalUriHandler.current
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
                    summary = stringResource(if (model.stableChannel) Res.string.profile_update_stable_source
                        else Res.string.profile_update_ci_source),
                ) } else item { ArrowPreference(
                    title = stringResource(Res.string.profile_update_cuu_source),
                    endActions = { ProfileTrailingValue(model.source?.let { profileUpdateSourceLabel(it) } ?: "—") },
                    enabled = !readOnly && !model.busy && actions.selectSource != null,
                    onClick = { overlays.choosing = true },
                ) }
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { uriHandler.openUri("https://zhb.xn--fiqz59cpva341l.top/") },
                            modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(), materialBackdrop = false) {
                            Text(stringResource(Res.string.profile_update_official_site))
                        }
                        Button(onClick = { uriHandler.openUri("https://github.com/lswlc33/zeeho-dashboard-next") },
                            modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(), materialBackdrop = false) {
                            Text(stringResource(Res.string.profile_update_source_repository))
                        }
                    }
                }
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val status = when {
                            model.phase == ProfileUpdatePhase.AVAILABLE -> stringResource(Res.string.profile_update_cuu_available, model.availableVersion)
                            model.phase == ProfileUpdatePhase.FAILED -> stringResource(Res.string.profile_update_cuu_failed)
                            else -> null
                        }
                        if (status != null) Text(status, style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary)
                        if (model.error.isNotBlank() && model.phase != ProfileUpdatePhase.FAILED) {
                            Text(model.error, style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.error)
                        }
                        if (downloading) {
                            val progress = model.progressFraction
                            val label = progress?.let {
                                stringResource(Res.string.profile_update_cuu_download_percent, (it * 100).toInt())
                            } ?: stringResource(Res.string.profile_update_cuu_downloading)
                            InstallLoadProgress(
                                text = label, onClick = {}, state = InstallLoadState.Loading, progress = progress ?: 0f,
                                style = InstallLoadStyle.Large,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clearAndSetSemantics {
                                    contentDescription = label
                                    progressBarRangeInfo = progress?.let { ProgressBarRangeInfo(it, 0f..1f) }
                                        ?: ProgressBarRangeInfo.Indeterminate
                                },
                            )
                            Button(onClick = { invoke(actions.cancel) }, modifier = Modifier.fillMaxWidth(),
                                enabled = !readOnly, colors = ButtonDefaults.buttonColors(), materialBackdrop = false) {
                                Text(stringResource(Res.string.profile_update_cuu_cancel_download))
                            }
                        } else LoadingButton(
                            text = stringResource(
                                if (available && model.ciChannel) {
                                    if (model.stableChannel) Res.string.profile_update_stable_open
                                    else Res.string.profile_update_ci_open
                                } else if (available) Res.string.profile_update_cuu_download
                                else if (model.phase == ProfileUpdatePhase.LATEST) Res.string.profile_update_cuu_latest
                                else Res.string.profile_update_cuu_check),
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
            Column(Modifier.fillMaxWidth()) {
                ProfileUpdateSource.entries.forEachIndexed { idx, source ->
                    val select = {
                        state.choosing = false
                        if (actions.selectSource != null) actions.selectSource.invoke(source)
                        else state.unavailable = true
                    }
                    BasicComponent(
                        title = profileUpdateSourceLabel(source),
                        endActions = {
                            RadioButton(selected = model.source == source, onClick = select)
                        },
                        onClick = select,
                    )
                    if (idx < ProfileUpdateSource.entries.lastIndex) {
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    }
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
