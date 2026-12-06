package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidMediaCastPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    var manualMode by remember { mutableStateOf(false) }
    var tier by remember { mutableStateOf(0) }
    var reason by remember { mutableStateOf<StringResource?>(null) }
    CouiPage(title = stringResource(Res.string.media_cm_cast_title), modifier = modifier, onBack = onBack,
        overlays = { AndroidMediaUnavailableDialog(reason) { reason = null } },
    ) {
        item("wifi") {
            PreferenceCategory(title = stringResource(Res.string.media_cmc_step_wifi))
            SegmentButton(items = listOf(stringResource(Res.string.media_cmc_wifi_auto), stringResource(Res.string.media_cmc_wifi_manual)),
                selectedIndex = if (manualMode) 1 else 0, onSelectedIndexChange = { manualMode = it == 1 },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp))
            if (!manualMode) AndroidMediaAction(stringResource(Res.string.media_cmc_wifi_connect_now), { reason = Res.string.media_cast_unavailable })
            else {
                AndroidMediaCard { item { BasicComponent(summary = stringResource(if (state.vehicle == null) Res.string.media_cmc_vehicle_required else Res.string.media_cmc_profile_unavailable)) } }
                AndroidMediaAction(stringResource(Res.string.media_cmc_wifi_settings), { reason = Res.string.media_cast_unavailable })
            }
        }
        item("start") {
            PreferenceCategory(title = stringResource(Res.string.media_cmc_step_cast))
            SegmentButton(items = listOf(stringResource(Res.string.media_cm_quality_auto), stringResource(Res.string.media_cm_quality_compatibility),
                stringResource(Res.string.media_cm_quality_performance), stringResource(Res.string.media_cm_quality_safe)),
                selectedIndex = tier, onSelectedIndexChange = { tier = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
            AndroidMediaCard { item { BasicComponent(summary = stringResource(Res.string.media_cmc_start_hint)) } }
            AndroidMediaAction(stringResource(Res.string.media_cm_start), { reason = Res.string.media_cast_unavailable })
        }
        item("diagnostics") {
            PreferenceCategory(title = stringResource(Res.string.media_cmc_log_title))
            AndroidMediaCard { item { BasicComponent(summary = stringResource(Res.string.media_cmc_log_empty)) } }
        }
    }
}

@Composable
internal fun AndroidMediaCarLifePage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    var reason by remember { mutableStateOf<StringResource?>(null) }
    var left by remember { mutableStateOf(0f) }
    var right by remember { mutableStateOf(0f) }
    var top by remember { mutableStateOf(0f) }
    var bottom by remember { mutableStateOf(0f) }
    val previewColor = COUITheme.colorScheme.primary
    CouiPage(title = stringResource(Res.string.media_cl_title), modifier = modifier, onBack = onBack,
        overlays = { AndroidMediaUnavailableDialog(reason) { reason = null } },
    ) {
        item("connection") {
            PreferenceCategory(title = stringResource(Res.string.media_cl_instrument))
            AndroidMediaCard {
                item { BasicComponent(title = state.vehicle?.name ?: stringResource(Res.string.media_cs_vehicle), summary = stringResource(Res.string.media_connection_unknown)) }
                item { BasicComponent(title = stringResource(Res.string.media_cl_connect), onClick = { reason = Res.string.media_transport_unavailable }) }
            }
        }
        item("source") { AndroidMediaCard {
            item { BasicComponent(title = stringResource(Res.string.media_cl_start_source), onClick = { reason = Res.string.media_transport_unavailable }) }
            item { BasicComponent(title = stringResource(Res.string.media_cl_send_output), onClick = { reason = Res.string.media_transport_unavailable }) }
            item { BasicComponent(title = stringResource(Res.string.media_cl_test_pattern), onClick = { reason = Res.string.media_transport_unavailable }) }
        } }
        item("display-area") {
            PreferenceCategory(title = stringResource(Res.string.media_cl_display))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Canvas(Modifier.fillMaxWidth().padding(16.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))
                    .background(COUITheme.colorScheme.backgroundWithCard)) {
                    drawRect(previewColor, Offset(size.width * left, size.height * top),
                        Size(size.width * (1f - left - right), size.height * (1f - top - bottom)))
                }
                CardListGroup {
                    item { SliderPreference(title = stringResource(Res.string.media_cl_left), value = left,
                        valueRange = 0f..0.4f, onValueChange = { left = it }) }
                    item { SliderPreference(title = stringResource(Res.string.media_cl_right), value = right,
                        valueRange = 0f..0.4f, onValueChange = { right = it }) }
                    item { SliderPreference(title = stringResource(Res.string.media_cl_top), value = top,
                        valueRange = 0f..0.4f, onValueChange = { top = it }) }
                    item { SliderPreference(title = stringResource(Res.string.media_cl_bottom), value = bottom,
                        valueRange = 0f..0.4f, onValueChange = { bottom = it }) }
                    item { BasicComponent(title = stringResource(Res.string.media_cl_reset), onClick = { left = 0f; right = 0f; top = 0f; bottom = 0f }) }
                }
            }
            AndroidMediaNote(stringResource(Res.string.media_draft_note))
        }
    }
}
