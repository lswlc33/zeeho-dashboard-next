package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.ui.home.HomeOriginalVehicleArtwork
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.preference.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidMediaWallpaperPage(state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier) {
    var tab by remember { mutableStateOf(0) }
    var editorOpen by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf<StringResource?>(null) }
    AndroidMediaFloatingPage(title = stringResource(if (editorOpen) Res.string.media_cw_new else Res.string.media_cw_title), modifier = modifier,
        onBack = { if (editorOpen) editorOpen = false else onBack() },
        actions = {
            IconButton(onClick = { reason = Res.string.media_cloud_unavailable }) { Icon(COUIIcons.Refresh, stringResource(Res.string.media_cw_refresh)) }
            IconButton(onClick = { onOpen("wallpaper_experimental") }) { Icon(COUIIcons.UploadCloud, stringResource(Res.string.media_cw_exp_entry)) }
        },
        topBarBottomContent = { if (!editorOpen) TabRowWithContour(
            tabs = listOf(stringResource(Res.string.media_cw_tab_mine), stringResource(Res.string.media_cw_tab_market)),
            selectedTabIndex = tab, onTabSelected = { tab = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 10.dp)) },
        floatingToolbar = { if (!editorOpen) Box(Modifier.navigationBarsPadding()) {
            FloatingEditToolbar(visible = true, materialEffect = true) {
                FloatingEditToolbarItem(onClick = { reason = Res.string.media_cloud_unavailable }, icon = COUIIcons.Reset,
                    label = stringResource(Res.string.media_cw_restore_default))
                FloatingEditToolbarItem(onClick = { editorOpen = true }, icon = COUIIcons.Add,
                    label = stringResource(Res.string.media_cw_new))
            }
        } }, overlays = { AndroidMediaUnavailableDialog(reason) { reason = null } },
    ) {
        if (editorOpen) {
            item("name") { AndroidMediaCard { item { InputPreference(title = stringResource(Res.string.media_cw_name), value = name, onValueChange = { name = it.take(30) }) } } }
            item("canvas") { AndroidMediaNote(stringResource(Res.string.media_cw_area_hint)) }
            item("main") { AndroidMediaWallpaperLayer(Res.string.media_cw_main_area, Res.string.media_cw_pick_main) { reason = Res.string.media_file_unavailable } }
            item("speed") { AndroidMediaWallpaperLayer(Res.string.media_cw_speed_area, Res.string.media_cw_pick_speed) { reason = Res.string.media_file_unavailable } }
            item("preview") { AndroidMediaCard { item { BasicComponent(title = stringResource(Res.string.media_cw_preview_title), summary = stringResource(Res.string.media_cw_preview_empty)) } } }
            item("upload") { AndroidMediaAction(stringResource(Res.string.media_cw_upload_send), { reason = Res.string.media_cloud_unavailable }) }
            item("draft") { AndroidMediaNote(stringResource(Res.string.media_draft_note)) }
        } else {
            if (state.vehicle == null) item("missing") { AndroidMediaCard { item { BasicComponent(summary = stringResource(Res.string.media_cw_no_vehicle)) } } }
            item("grid_head") { AndroidMediaNote(stringResource(Res.string.media_cw_count, 0)) }
            item("empty") { AndroidMediaCard { item { BasicComponent(title = stringResource(if (tab == 0) Res.string.media_cw_empty else Res.string.media_mk_empty_shared),
                summary = stringResource(Res.string.media_no_verified_records), onClick = { reason = if (tab == 0) Res.string.media_cloud_unavailable else Res.string.media_market_unavailable }) } } }
        }
    }
}

@Composable
internal fun AndroidMediaWallpaperLayer(title: StringResource, @Suppress("UNUSED_PARAMETER") choose: StringResource, onChoose: () -> Unit) {
    AndroidMediaCard { item { ArrowPreference(title = stringResource(title), summary = stringResource(Res.string.media_cwp_choose_crop), onClick = onChoose) } }
}

@Composable
internal fun AndroidMediaWallpaperExperimentalPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    var reason by remember { mutableStateOf<StringResource?>(null) }
    var manual by remember { mutableStateOf(false) }
    val canvas = androidMediaExperimentalWallpaperCanvas(state)
    CouiPage(title = stringResource(Res.string.media_cw_exp_title), modifier = modifier, onBack = onBack,
        actions = { IconButton(onClick = { reason = Res.string.media_cloud_unavailable }) { Icon(COUIIcons.Refresh, stringResource(Res.string.media_cw_exp_refresh)) } },
        overlays = { AndroidMediaUnavailableDialog(reason) { reason = null } },
    ) {
        item("canvas") { AndroidMediaCard {
            item { BasicComponent(title = stringResource(Res.string.media_cwp_canvas),
                summary = canvas?.let { it.width.toString() + " × " + it.height } ?: stringResource(Res.string.media_cwp_experimental_canvas_unknown)) }
            item { ArrowPreference(title = stringResource(Res.string.media_cw_exp_refresh), onClick = { reason = Res.string.media_cloud_unavailable }) }
        } }
        item("main") { AndroidMediaWallpaperLayer(Res.string.media_cw_main_area, Res.string.media_cw_pick_main) { reason = Res.string.media_file_unavailable } }
        item("speed") { AndroidMediaWallpaperLayer(Res.string.media_cw_speed_area, Res.string.media_cw_pick_speed) { reason = Res.string.media_file_unavailable } }
        item("align_speed") { AndroidMediaCard {
            item { ArrowPreference(title = stringResource(Res.string.media_cwp_align_speed), summary = stringResource(Res.string.media_cwp_align_speed_hint),
                onClick = { reason = Res.string.media_file_unavailable }) }
        } }
        item("package") {
            PreferenceCategory(title = stringResource(Res.string.media_cwt_step_prepare))
            AndroidMediaCard { item { AndroidMediaWallpaperAction(Res.string.media_cwt_build) { reason = Res.string.media_file_unavailable } } }
        }
        item("vehicle_connection") {
            PreferenceCategory(title = stringResource(Res.string.media_cwt_step_connect))
            AndroidMediaCard {
                item { SegmentButton(items = listOf(stringResource(Res.string.media_cwt_auto), stringResource(Res.string.media_cwt_manual)),
                    selectedIndex = if (manual) 1 else 0, onSelectedIndexChange = { manual = it == 1 },
                    modifier = Modifier.fillMaxWidth().padding(16.dp)) }
                if (manual) {
                    item { BasicComponent(title = stringResource(Res.string.media_cwt_ssid), summary = stringResource(Res.string.media_cwt_target_unavailable),
                        endActions = { IconButton(onClick = {}, enabled = false, material = false, minWidth = 48.dp, minHeight = 48.dp) {
                            Icon(COUIIcons.Copy, stringResource(Res.string.media_cwt_copy_ssid), Modifier.size(18.dp))
                        } }) }
                    item { BasicComponent(title = stringResource(Res.string.media_cwt_password), summary = stringResource(Res.string.media_cwt_target_unavailable),
                        endActions = { IconButton(onClick = {}, enabled = false, material = false, minWidth = 48.dp, minHeight = 48.dp) {
                            Icon(COUIIcons.Copy, stringResource(Res.string.media_cwt_copy_password), Modifier.size(18.dp))
                        } }) }
                    item { AndroidMediaWallpaperAction(Res.string.media_cwt_wifi_settings) { reason = Res.string.media_transport_unavailable } }
                } else item { AndroidMediaWallpaperAction(Res.string.media_cwt_connect_now) { reason = Res.string.media_transport_unavailable } }
            }
        }
        item("send") {
            PreferenceCategory(title = stringResource(Res.string.media_cwt_step_send))
            AndroidMediaCard { item { AndroidMediaWallpaperAction(Res.string.media_cwt_send) { reason = Res.string.media_transport_unavailable } } }
        }
        item("transfer_log") { AndroidMediaCard {
            item { BasicComponent(title = stringResource(Res.string.media_cwt_log), summary = stringResource(Res.string.media_cwt_log_empty)) }
        } }
    }
}

@Composable
internal fun AndroidMediaHomeWallpaperPage(onBack: () -> Unit, modifier: Modifier) {
    var enabled by remember { mutableStateOf(true) }
    var alpha by remember { mutableStateOf(0.85f) }
    var blur by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf<StringResource?>(null) }
    CouiPage(title = stringResource(Res.string.media_app_custom_wallpaper_title), modifier = modifier, onBack = onBack,
        overlays = { AndroidMediaUnavailableDialog(reason) { reason = null } },
    ) {
        item("home_wallpaper_controls") { AndroidMediaCard {
            item { SwitchPreference(title = stringResource(Res.string.media_home_wallpaper_enabled), summary = stringResource(Res.string.media_home_wallpaper_enabled_summary),
                checked = enabled, onCheckedChange = { enabled = it }) }
            item { ArrowPreference(title = stringResource(Res.string.media_home_wallpaper_choose), summary = stringResource(Res.string.media_home_wallpaper_no_image),
                enabled = enabled, onClick = { reason = Res.string.media_file_unavailable }) }
            item { SliderPreference(title = stringResource(Res.string.media_home_wallpaper_alpha), value = alpha, enabled = enabled, valueRange = 0f..1f, onValueChange = { alpha = it }) }
            item { SwitchPreference(title = stringResource(Res.string.media_home_wallpaper_blur), summary = stringResource(Res.string.media_home_wallpaper_blur_summary),
                enabled = enabled, checked = blur, onCheckedChange = { blur = it }) }
        } }
        item("draft") { AndroidMediaNote(stringResource(Res.string.media_draft_note)) }
    }
}

@Composable
internal fun AndroidMediaVehicleModelPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val home = androidMediaVehicleHome(state)
    val officialPic = androidMediaOfficialPic(home)
    val modelRaw = home.text("vehiclePic3dUrl").trim()
    val officialModel = modelRaw.takeIf { androidMediaUsableArtwork(it, model = true) }.orEmpty()
    var channel by remember { mutableStateOf(if (officialModel.isNotBlank()) 1 else 0) }
    var source by remember { mutableStateOf(0) }
    var reason by remember { mutableStateOf<StringResource?>(null) }
    CouiPage(title = stringResource(Res.string.media_vm_title), subtitle = stringResource(Res.string.media_vm_subtitle), modifier = modifier, onBack = onBack,
        overlays = { AndroidMediaUnavailableDialog(reason) { reason = null } },
    ) {
        if (state.vehicle == null) item("no_vehicle") { AndroidMediaCard { item { BasicComponent(title = stringResource(Res.string.media_vm_no_vehicle), summary = stringResource(Res.string.media_vm_no_vehicle_hint)) } } }
        item("official") {
            PreferenceCategory(title = stringResource(Res.string.media_vm_official))
            AndroidMediaCard {
                item { BasicComponent(title = stringResource(Res.string.media_vm_official_type), summary = androidMediaOfficialType(home).ifBlank { stringResource(Res.string.media_vm_type_unknown) }) }
                item { BasicComponent(title = stringResource(Res.string.media_vm_style_pic),
                    summary = stringResource(if (officialPic.isNotBlank()) Res.string.media_vm_support else Res.string.media_vm_missing)) }
                item { BasicComponent(title = stringResource(Res.string.media_vm_style_3d), summary = stringResource(when {
                    officialModel.isNotBlank() -> Res.string.media_vm_support
                    modelRaw.isNotBlank() -> Res.string.media_vm_missing_bad_url
                    else -> Res.string.media_vm_missing
                })) }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(text = stringResource(Res.string.media_vm_copy_info), onClick = { reason = Res.string.media_store_unavailable }, modifier = Modifier.weight(1f), minWidth = 0.dp)
                TextButton(text = stringResource(Res.string.media_vm_feedback), onClick = { reason = Res.string.media_store_unavailable }, modifier = Modifier.weight(1f), minWidth = 0.dp)
            }
        }
        item("channel") {
            PreferenceCategory(title = stringResource(Res.string.media_vm_style_title))
            TabRowWithContour(tabs = listOf(stringResource(Res.string.media_vm_style_pic), stringResource(Res.string.media_vm_style_3d)),
                selectedTabIndex = channel, onTabSelected = { channel = it; source = 0 }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
        }
        item("kind") {
            PreferenceCategory(title = stringResource(Res.string.media_vm_source_title))
            TabRowWithContour(tabs = listOf(stringResource(Res.string.media_vm_source_official), stringResource(Res.string.media_vm_source_repo), stringResource(Res.string.media_vm_source_custom)),
                selectedTabIndex = source, onTabSelected = { source = it }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
        }
        item("current") { AndroidMediaCard { item { BasicComponent(title = stringResource(Res.string.media_vm_repo_current), summary = stringResource(Res.string.media_draft_note)) } } }
        item("preview") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Box(Modifier.fillMaxWidth().height(180.dp)) {
                    HomeOriginalVehicleArtwork(contentDescription = stringResource(Res.string.media_model_preview))
                }
                BasicComponent(summary = stringResource(if (channel == 1) Res.string.media_model_platform else Res.string.media_model_preview))
            }
        }
        if (source == 1) item("repo") {
            PreferenceCategory(title = stringResource(Res.string.media_vm_repo_title))
            AndroidMediaCard { item { BasicComponent(title = stringResource(Res.string.media_vm_repo_unavailable), onClick = { reason = Res.string.media_cloud_unavailable }) } }
        }
        if (source == 2) item("custom") {
            PreferenceCategory(title = stringResource(Res.string.media_vm_custom_title))
            AndroidMediaCard { item { ArrowPreference(title = stringResource(Res.string.media_vm_custom_pick), summary = stringResource(Res.string.media_vm_custom_none), onClick = { reason = Res.string.media_file_unavailable }) } }
            AndroidMediaNote(stringResource(if (channel == 1) Res.string.media_vm_custom_hint_3d else Res.string.media_vm_custom_hint_pic))
        }
        item("note") { AndroidMediaNote(stringResource(Res.string.media_vm_note)) }
    }
}

@Composable
private fun AndroidMediaWallpaperAction(label: StringResource, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        minHeight = 44.dp, colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) {
        Text(stringResource(label))
    }
}

