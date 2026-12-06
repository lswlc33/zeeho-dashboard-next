package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

internal data class AndroidDeviceMeterKeyDraft(val enabled: Boolean, val single: Int, val twice: Int, val hold: Int, val gapMs: Int, val holdMs: Int)
/** Null means the instrument has not provided the corresponding capability/settings. */
internal data class AndroidDeviceMeterSnapshot(
    val version: String? = null, val actualSpeed: Boolean? = null, val cardCount: Int? = null,
    val opacity: Int? = null, val audioVersion: String? = null, val key: AndroidDeviceMeterKeyDraft? = null,
)

@Composable
internal fun AndroidDeviceMeterControls(onUnavailable: () -> Unit, audioOnly: Boolean = false, snapshot: AndroidDeviceMeterSnapshot = AndroidDeviceMeterSnapshot()) {
    var opacity by remember(snapshot) { mutableIntStateOf(snapshot.opacity ?: 0) }
    var slot by remember(snapshot) { mutableIntStateOf(1) }
    var key by remember(snapshot) { mutableStateOf(snapshot.key) }
    var pending by remember(snapshot) { mutableStateOf<StringResource?>(null) }
    PreferenceCategory(title = stringResource(if (audioOnly) Res.string.device_parity_ae5i_audio_send else Res.string.device_parity_ae5i_instrument))
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        CardListGroup {
            item { BasicComponent(title = stringResource(if (audioOnly) Res.string.device_parity_cmota_ae3_audio_detect else Res.string.device_parity_ae5i_detect),
                summary = (if (audioOnly) snapshot.audioVersion ?: snapshot.version else snapshot.version) ?: stringResource(Res.string.device_parity_ae5i_connect),
                onClick = onUnavailable) }
            if (!audioOnly) snapshot.actualSpeed?.let { actual -> item {
                val title = if (actual) Res.string.device_parity_ae5i_restore_speed else Res.string.device_parity_ae5i_actual_speed
                BasicComponent(title = stringResource(title), onClick = { pending = title })
            } }
            if (!audioOnly && snapshot.cardCount != null && snapshot.opacity != null) {
                item { val title = if (snapshot.cardCount == 1) Res.string.device_parity_ae5i_two_cards else Res.string.device_parity_ae5i_one_card
                    BasicComponent(title = stringResource(title), onClick = { pending = title }) }
                item { SliderPreference(title = stringResource(Res.string.device_parity_ae5i_opacity), value = opacity.toFloat(),
                    valueRange = 0f..100f, valueText = "$opacity%", onValueChange = { opacity = it.roundToInt().coerceIn(0, 100) }) }
                item { BasicComponent(title = stringResource(Res.string.device_parity_ae5i_apply_opacity), enabled = opacity != snapshot.opacity,
                    onClick = { pending = Res.string.device_parity_ae5i_apply_opacity }) }
            }
            if (snapshot.audioVersion != null) {
                item { SliderPreference(title = stringResource(Res.string.device_parity_ae5i_slot), value = slot.toFloat(), valueRange = 1f..5f,
                    valueText = "000$slot", onValueChange = { slot = it.roundToInt().coerceIn(1, 5) }) }
                item { BasicComponent(title = stringResource(Res.string.device_parity_ae5i_choose_audio), onClick = onUnavailable) }
            }
        }
    }
    if (!audioOnly) key?.let { draft ->
        val actions = buildList {
            addAll(listOf(Res.string.device_parity_meter_key_none, Res.string.device_parity_meter_key_group, Res.string.device_parity_meter_key_mute, Res.string.device_parity_meter_key_quieter))
            if (snapshot.version == "WS.2.04") addAll(listOf(Res.string.device_parity_meter_key_speed, Res.string.device_parity_meter_key_hello, Res.string.device_parity_meter_key_unlock_seat))
        }.map { stringResource(it) }
        PreferenceCategory(title = stringResource(Res.string.device_parity_meter_key_title))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup {
                item { SwitchPreference(title = stringResource(Res.string.device_parity_meter_key_enable), checked = draft.enabled, onCheckedChange = { key = draft.copy(enabled = it) }) }
                item { CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(Res.string.device_parity_meter_key_single), items = actions,
                    selectedIndex = draft.single.coerceIn(actions.indices), onSelectedIndexChange = { key = draft.copy(single = it) }) } }
                item { CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(Res.string.device_parity_meter_key_double), items = actions,
                    selectedIndex = draft.twice.coerceIn(actions.indices), onSelectedIndexChange = { key = draft.copy(twice = it) }) } }
                item { CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(Res.string.device_parity_meter_key_long), items = actions,
                    selectedIndex = draft.hold.coerceIn(actions.indices), onSelectedIndexChange = { key = draft.copy(hold = it) }) } }
                item { SliderPreference(title = stringResource(Res.string.device_parity_meter_key_gap), value = draft.gapMs.toFloat(), valueRange = 150f..700f,
                    valueText = draft.gapMs.toString() + " ms", onValueChange = { key = draft.copy(gapMs = it.roundToInt().coerceIn(150, 700)) }) }
                item { SliderPreference(title = stringResource(Res.string.device_parity_meter_key_hold), value = draft.holdMs.toFloat(), valueRange = 400f..4000f,
                    valueText = draft.holdMs.toString() + " ms", onValueChange = { key = draft.copy(holdMs = it.roundToInt().coerceIn(400, 4000)) }) }
                item { BasicComponent(title = stringResource(Res.string.device_parity_meter_key_save), enabled = draft != snapshot.key,
                    onClick = { pending = Res.string.device_parity_meter_key_save }) }
            }
        }
    }
    CouiOverlayDialog(show = pending != null, title = pending?.let { stringResource(it) }.orEmpty(),
        summary = stringResource(if (pending == Res.string.device_parity_meter_key_save) Res.string.device_parity_meter_key_confirm else Res.string.device_parity_ae5i_confirm_display),
        onDismissRequest = { pending = null }) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { pending = null },
            positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_confirm), recommended = true) { pending = null; onUnavailable() })
    }
}
