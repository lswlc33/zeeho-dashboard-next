package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidMediaAudioPage(state: AppState, repository: AppRepository, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val isCurrent = {
        val latest = repository.state.value
        latest.accountEpoch == state.accountEpoch && latest.vehicleEpoch == state.vehicleEpoch &&
            latest.currentAccountId == state.currentAccountId && latest.selectedVehicleAccountId == state.selectedVehicleAccountId &&
            latest.selectedVin == state.selectedVin
    }
    var uploadOpen by remember { mutableStateOf(false) }
    var audioName by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf<StringResource?>(null) }
    val rows = androidMediaAudioRows(state)
    val actions = androidMediaAudioActions(state)
    CouiPage(title = stringResource(Res.string.media_cm_audio_title), modifier = modifier, onBack = onBack,
        actions = { IconButton(onClick = {
            scope.launch { if (!repository.loadCustomAudio(isCurrent = isCurrent).ok) reason = Res.string.media_cloud_unavailable }
        }) {
            Icon(COUIIcons.Refresh, stringResource(Res.string.media_cm_refresh))
        } },
        overlays = { AndroidMediaUnavailableDialog(reason) { reason = null } },
    ) {
        item("market") { AndroidMediaCard { item { ArrowPreference(
            title = stringResource(Res.string.media_am_title), summary = stringResource(Res.string.media_am_entry_hint),
            onClick = { onOpen("audio_market") },
        ) } } }
        item("instrument") { AndroidMediaCard { item { ArrowPreference(
            title = stringResource(Res.string.media_cm_sound_apply), onClick = { onOpen("sound_apply/0/0") },
        ) } } }
        if (state.vehicle == null) item("status") { AndroidMediaCard { item { BasicComponent(summary = stringResource(Res.string.media_cm_need_vehicle)) } } }
        item("upload_toggle") {
            PreferenceCategory(title = stringResource(Res.string.media_cm_upload))
            TextButton(text = stringResource(if (uploadOpen) Res.string.media_cm_upload_collapse else Res.string.media_cm_upload_expand),
                onClick = { uploadOpen = !uploadOpen }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp))
        }
        if (uploadOpen) {
            item("upload") { AndroidMediaCard {
                item { BasicComponent(summary = stringResource(Res.string.media_cm_upload_hint)) }
                item { ArrowPreference(title = stringResource(Res.string.media_cm_choose_audio), onClick = { reason = Res.string.media_file_unavailable }) }
                item { InputPreference(value = audioName, onValueChange = { audioName = it.take(30) },
                    title = stringResource(Res.string.media_cm_audio_name), hint = stringResource(Res.string.media_cm_audio_name_hint)) }
                item { BasicComponent(summary = stringResource(Res.string.media_sa_edit_limits)) }
            } }
            item("upload_once") { AndroidMediaNote(stringResource(Res.string.media_cm_upload_once_hint)) }
            item("upload_send") { AndroidMediaAction(stringResource(Res.string.media_cm_upload_send), { reason = Res.string.media_audio_unavailable }) }
        }
        if (actions.isNotEmpty()) item("vehicle_actions") {
            PreferenceCategory(title = stringResource(Res.string.media_cm_vehicle_actions))
            AndroidMediaCard {
                actions.forEach { action -> item(key = action.text("code")) {
                    val code = action.text("code")
                    val options = rows.filter { it.text("id", "audioId") != "0" }
                    val unavailable = stringResource(Res.string.media_cm_unavailable)
                    val unnamed = stringResource(Res.string.media_cm_unnamed)
                    CouiOverlayLifetime { OverlayDropdownPreference(
                        title = action.text("name").ifBlank { stringResource(Res.string.media_cm_vehicle_actions) },
                        entry = DropdownEntry(title = action.text("audioName").ifBlank { unavailable },
                            items = options.map { audio -> DropdownItem(
                                text = audio.text("showName", "audioName", "name").ifBlank { unnamed },
                                selected = audio.text("id", "audioId") == action.text("audioId"),
                                onClick = { onOpen("sound_apply/" + audio.text("id", "audioId") + "/" + code) },
                            ) }), enabled = options.isNotEmpty(),
                    ) }
                } }
            }
        }
        item("audio_list") { PreferenceCategory(title = stringResource(Res.string.media_cm_audio_list))
            if (rows.none { it.text("id", "audioId") != "0" }) AndroidMediaCard { item { BasicComponent(summary = stringResource(Res.string.media_cm_audio_empty)) } }
        }
        rows.filter { it.text("id", "audioId") != "0" }.forEach { audio -> item("audio:" + audio.text("id", "audioId")) {
            AndroidMediaCard { item { BasicComponent(title = audio.text("showName", "audioName", "name").ifBlank { stringResource(Res.string.media_cm_unnamed) },
                endActions = { Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    IconButton(onClick = { reason = Res.string.media_audio_unavailable }) { Icon(COUIIcons.Play, stringResource(Res.string.media_cm_preview)) }
                    IconButton(onClick = {
                        scope.launch { if (!repository.deleteCustomAudio(audio.text("id", "audioId"), isCurrent).ok) reason = Res.string.media_cloud_unavailable }
                    }) { Icon(COUIIcons.Delete, stringResource(Res.string.media_cm_delete)) }
                } }) } }
        } }
    }
}

@Composable
internal fun AndroidMediaAudioMarketPage(onBack: () -> Unit, modifier: Modifier) {
    var reason by remember { mutableStateOf<StringResource?>(null) }
    CouiPage(title = stringResource(Res.string.media_am_title), modifier = modifier, onBack = onBack,
        actions = { IconButton(onClick = { reason = Res.string.media_market_unavailable }) {
            Icon(COUIIcons.Refresh, stringResource(Res.string.media_cm_refresh))
        } }, overlays = { AndroidMediaUnavailableDialog(reason) { reason = null } },
    ) {
        item("status") { Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(Res.string.media_am_unavailable_hint), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(text = stringResource(Res.string.media_am_prev), onClick = { reason = Res.string.media_market_unavailable }, enabled = false, modifier = Modifier.weight(1f), minWidth = 0.dp)
                    Text(stringResource(Res.string.media_am_page, 1), style = COUITheme.textStyles.bodyM)
                    TextButton(text = stringResource(Res.string.media_am_next), onClick = { reason = Res.string.media_market_unavailable }, enabled = false, modifier = Modifier.weight(1f), minWidth = 0.dp)
                }
            }
        } }
        item("empty") { AndroidMediaCard { item { BasicComponent(title = stringResource(Res.string.media_am_unavailable),
            summary = stringResource(Res.string.media_am_retry_hint), onClick = { reason = Res.string.media_market_unavailable }) } } }
    }
}

@Composable
internal fun AndroidMediaSoundApplyPage(route: String, state: AppState, onBack: () -> Unit, modifier: Modifier) {
    var reason by remember { mutableStateOf<StringResource?>(null) }
    val parts = route.split('/')
    val audioId = parts.getOrNull(1).orEmpty()
    val local = audioId == "0" || audioId.isBlank() || audioId == "local"
    val selected = androidMediaAudioRows(state).firstOrNull { it.text("id", "audioId") == audioId }
    CouiPage(title = stringResource(Res.string.media_cs_title), modifier = modifier, onBack = onBack,
        actions = { IconButton(onClick = { reason = Res.string.media_cloud_unavailable }) { Icon(COUIIcons.Refresh, stringResource(Res.string.media_cm_refresh)) } },
        overlays = { AndroidMediaUnavailableDialog(reason) { reason = null } },
    ) {
        item(if (local) "local_prepare" else "download_prepare") {
            PreferenceCategory(title = stringResource(if (local) Res.string.media_sa_local_prepare else Res.string.media_sa_download_prepare))
            AndroidMediaCard {
                item { BasicComponent(title = selected?.text("showName", "audioName", "name").orEmpty().ifBlank { stringResource(Res.string.media_sa_no_audio) },
                    summary = stringResource(if (local) Res.string.media_sa_edit_limits else Res.string.media_sa_prepare_hint)) }
            }
            if (local) AndroidMediaAction(stringResource(Res.string.media_sa_choose_audio), { reason = Res.string.media_file_unavailable })
            AndroidMediaAction(stringResource(if (local) Res.string.media_sa_prepare_local else Res.string.media_sa_prepare_download), { reason = Res.string.media_audio_unavailable })
        }
        item("connection") {
            PreferenceCategory(title = stringResource(Res.string.media_cs_connection))
            AndroidMediaCard { item { BasicComponent(title = state.vehicle?.name ?: stringResource(Res.string.media_cs_vehicle), summary = stringResource(Res.string.media_cs_idle)) } }
            AndroidMediaAction(stringResource(Res.string.media_cs_scan), { reason = Res.string.media_transport_unavailable })
        }
        item("write") {
            PreferenceCategory(title = stringResource(Res.string.media_cs_write_title))
            AndroidMediaCard {
                item { CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(Res.string.media_cs_slots), items = emptyList(), selectedIndex = 0,
                    onSelectedIndexChange = {}, enabled = false) } }
                item { BasicComponent(summary = stringResource(Res.string.media_cs_empty_slots)) }
                item { BasicComponent(title = selected?.text("showName", "audioName", "name").orEmpty().ifBlank { stringResource(Res.string.media_sa_no_audio) }, summary = stringResource(Res.string.media_cs_write_note)) }
            }
            AndroidMediaAction(stringResource(Res.string.media_cs_write), { reason = Res.string.media_transport_unavailable })
        }
    }
}
