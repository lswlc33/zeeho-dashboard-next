package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.platform.LocalProfileHostPort
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateModel
import io.github.lswlc33.zeehocoui.profile.ProfileUpdatePhase
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** 首页顶部静默更新提示：正式版直接应用内下载并唤醒安装，CI 预发布版跳转浏览器。 */
internal class HomeStartupUpdateState {
    var model by mutableStateOf<ProfileUpdateModel?>(null)
    var dismissedVersion by mutableStateOf("")
    var checked by mutableStateOf(false)
    var downloadError by mutableStateOf("")
}

@Composable
internal fun rememberHomeStartupUpdate(focused: Boolean): HomeStartupUpdateState {
    val port = LocalProfileHostPort.current
    val state = remember(port) { HomeStartupUpdateState() }
    var dismissed by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(dismissed) { state.dismissedVersion = dismissed }
    LaunchedEffect(state.dismissedVersion) { if (state.dismissedVersion != dismissed) dismissed = state.dismissedVersion }
    LaunchedEffect(port, focused) {
        if (!focused || !port.updatesAvailable) return@LaunchedEffect
        try {
            val current = port.updateStatus()
            if (current.phase == ProfileUpdatePhase.DOWNLOADING || current.phase == ProfileUpdatePhase.AVAILABLE) {
                state.model = current
                state.checked = true
            } else if (!state.checked) {
                state.checked = true
                val checked = port.checkUpdate()
                if (checked.phase == ProfileUpdatePhase.AVAILABLE || checked.phase == ProfileUpdatePhase.DOWNLOADING) {
                    state.model = checked
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 首页静默检查失败不打扰用户。
        }
    }
    LaunchedEffect(port, state.model?.phase, focused) {
        if (!focused || !port.inAppDownloadSupported || state.model?.phase != ProfileUpdatePhase.DOWNLOADING) return@LaunchedEffect
        while (isActive) {
            val p = port.updateDownloadProgress()
            val err = port.consumeUpdateDownloadError()
            if (err.isNotBlank()) {
                state.downloadError = err
                state.model = state.model?.copy(phase = ProfileUpdatePhase.AVAILABLE, downloadProgress = null)
                break
            }
            if (p < -1f) {
                state.model = state.model?.copy(phase = ProfileUpdatePhase.AVAILABLE, downloadProgress = null)
                break
            }
            state.model = state.model?.copy(
                phase = ProfileUpdatePhase.DOWNLOADING,
                downloadProgress = if (p >= 0f) p else null,
            )
            delay(200)
        }
    }
    return state
}

@Composable
internal fun HomeStartupUpdateBanner(
    state: HomeStartupUpdateState,
    onDismiss: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val port = LocalProfileHostPort.current
    val scope = rememberCoroutineScope()
    val model = state.model ?: return
    val actionable = (model.ciChannel && model.releasePage.isNotBlank()) ||
        (!model.ciChannel && model.canDownload && port.inAppDownloadSupported)
    if (!actionable) return
    val downloading = model.phase == ProfileUpdatePhase.DOWNLOADING
    val error = state.downloadError
    if (!downloading && error.isBlank() &&
        (model.phase != ProfileUpdatePhase.AVAILABLE || model.availableVersion == state.dismissedVersion)) return

    val container = modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
    val startAction: () -> Unit = {
        scope.launch {
            state.downloadError = ""
            if (model.ciChannel) {
                val opened = try { port.openUpdateRelease() } catch (_: Exception) { false }
                if (!opened) state.downloadError = ""
            } else {
                val started = try { port.startUpdateDownload() } catch (_: Exception) { false }
                val err = port.consumeUpdateDownloadError()
                if (started) {
                    val p = port.updateDownloadProgress()
                    state.model = model.copy(
                        phase = ProfileUpdatePhase.DOWNLOADING,
                        downloadProgress = if (p >= 0f) p else null,
                    )
                } else {
                    state.downloadError = err.ifBlank { "START_FAILED" }
                }
            }
        }
    }

    if (downloading || error.isNotBlank()) {
        val errorText = if (error == "START_FAILED") stringResource(Res.string.profile_update_download_failed) else error
        Card(container) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (model.availableVersion.isNotBlank()) stringResource(Res.string.profile_update_cuu_available, model.availableVersion)
                    else stringResource(Res.string.profile_update_home_available),
                    style = COUITheme.textStyles.bodyM,
                    color = COUITheme.colorScheme.labelPrimary,
                )
                if (errorText.isNotBlank()) {
                    Text(errorText, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.error)
                }
                if (downloading) {
                    val progress = model.progressFraction
                    CircularProgressIndicator(size = 24.dp)
                    if (progress != null) {
                        Text(
                            stringResource(Res.string.profile_update_cuu_download_percent, (progress * 100).toInt()),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                    Button(
                        onClick = {
                            port.cancelUpdateDownload()
                            state.model = model.copy(phase = ProfileUpdatePhase.AVAILABLE, downloadProgress = null)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        materialBackdrop = false,
                    ) { Text(stringResource(Res.string.profile_update_cuu_cancel_download)) }
                } else {
                    Button(
                        onClick = startAction,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        materialBackdrop = false,
                    ) { Text(stringResource(Res.string.profile_update_cuu_download)) }
                    Button(
                        onClick = {
                            state.downloadError = ""
                            onDismiss(model.availableVersion)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(),
                        materialBackdrop = false,
                    ) { Text(stringResource(Res.string.ios_cancel)) }
                }
                if (!model.releaseNotes.isNullOrBlank()) {
                    Text(stringResource(Res.string.profile_update_cuu_notes), style = COUITheme.textStyles.bodyM,
                        color = COUITheme.colorScheme.labelPrimary)
                    Text(model.releaseNotes, style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary)
                }
            }
        }
    } else {
        TopTips(
            text = if (model.availableVersion.isNotBlank())
                stringResource(Res.string.profile_update_cuu_available, model.availableVersion)
            else stringResource(Res.string.profile_update_home_available),
            modifier = container,
            actionText = stringResource(Res.string.profile_update_home_action),
            onAction = startAction,
            onClose = { onDismiss(model.availableVersion) },
        )
    }
}
