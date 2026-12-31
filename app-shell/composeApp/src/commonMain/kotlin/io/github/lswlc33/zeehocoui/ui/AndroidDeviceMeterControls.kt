package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

internal data class AndroidDeviceMeterKeyDraft(val enabled: Boolean, val single: Int, val twice: Int, val hold: Int, val gapMs: Int, val holdMs: Int)
internal data class AndroidDeviceMeterSnapshot(
    val version: String? = null, val actualSpeed: Boolean? = null, val cardCount: Int? = null,
    val opacity: Int? = null, val audioVersion: String? = null, val key: AndroidDeviceMeterKeyDraft? = null,
)
internal data class AndroidDeviceMeterReview(val title: StringResource, val command: DeviceHostCommand, val summary: StringResource,
    val target: String? = null)

/**
 * 仪表固件版本按数字比较：只接受完整的 `WS.<数字>.<数字>`，与 Android 端 MeterDisplayWire.atLeast 同规则。
 * 缺失或非法版本一律按不支持处理，不抛异常；WS.2.33 之后的版本继承更低版本的能力。
 */
internal fun meterVersionAtLeast(version: String?, major: Int, minor: Int): Boolean {
    val match = version?.let { Regex("WS\\.([0-9]+)\\.([0-9]+)").matchEntire(it) } ?: return false
    val actualMajor = match.groupValues[1].toIntOrNull() ?: return false
    val actualMinor = match.groupValues[2].toIntOrNull() ?: return false
    return actualMajor > major || (actualMajor == major && actualMinor >= minor)
}

internal fun androidDeviceMeterReadout(raw: JsonObject): AndroidDeviceMeterSnapshot {
    fun int(key: String) = (raw[key] as? JsonPrimitive)?.intOrNull
    val key = raw["key"] as? JsonObject
    return AndroidDeviceMeterSnapshot(raw.text("version").takeIf(String::isNotBlank), (raw["actualSpeed"] as? JsonPrimitive)?.booleanOrNull,
        int("cardCount"), int("opacity"), raw.text("audioVersion").takeIf(String::isNotBlank), key?.let {
            fun number(name: String) = (it[name] as? JsonPrimitive)?.intOrNull
            val single = number("single"); val twice = number("twice"); val hold = number("hold"); val gap = number("gapMs"); val duration = number("holdMs")
            if (single == null || twice == null || hold == null || gap == null || duration == null) null else
                AndroidDeviceMeterKeyDraft(it["enabled"] == JsonPrimitive(true), single, twice, hold, gap, duration)
        })
}

/** Confirmation is hosted by the page overlay, never by a lazy item. */
@Composable
internal fun AndroidDeviceMeterReviewDialog(review: AndroidDeviceMeterReview?, feedback: DevicePageFeedback, dismiss: () -> Unit) {
    val host = deviceHostSnapshot()
    val valid = review != null && host.foreground && host.meter["busy"] != JsonPrimitive(true) &&
        review.command.params["revision"] == host.meter.text("revision")
    val confirm = when (review?.command?.action) {
        DeviceHostAction.MeterFlash, DeviceHostAction.MeterPhoneOta -> Res.string.ota_flash_start
        DeviceHostAction.MeterBluetoothPush -> Res.string.ota_spp_send
        else -> Res.string.device_parity_cap_confirm
    }
    CouiOverlayDialog(show = review != null, title = review?.let { stringResource(it.title) }.orEmpty(),
        summary = review?.let { if (it.target == null) stringResource(it.summary) else stringResource(it.summary, it.target) },
        onDismissRequest = dismiss) {
        DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { dismiss() },
            positive = DialogButtonBarAction(stringResource(confirm), enabled = valid, recommended = true) {
                val request = review; dismiss()
                if (request != null) feedback.host(request.command.action, request.command.params)
            })
    }
}

@Composable
internal fun AndroidDeviceMeterControls(onReview: (AndroidDeviceMeterReview) -> Unit, feedback: DevicePageFeedback, audioOnly: Boolean = false) {
    val host = deviceHostSnapshot()
    val raw = host.meter
    val snapshot = androidDeviceMeterReadout(raw)
    val busy = raw["busy"] == JsonPrimitive(true) || raw["connecting"] == JsonPrimitive(true) || !host.foreground
    var opacity by remember(snapshot.opacity) { mutableIntStateOf(snapshot.opacity ?: 0) }
    var slot by remember { mutableIntStateOf(1) }
    var key by remember(snapshot.key) { mutableStateOf(snapshot.key) }
    val ws = meterVersionAtLeast(snapshot.version, 0, 0)
    val cardReady = !busy && snapshot.cardCount != null && snapshot.opacity != null
    val audioReady = !busy && snapshot.audioVersion != null
    fun offer(title: StringResource, action: DeviceHostAction, parameters: Map<String, String>, summary: StringResource = Res.string.device_parity_ae5i_confirm_display) {
        if (busy) return
        onReview(AndroidDeviceMeterReview(title, DeviceHostCommand(action,
            parameters + mapOf("version" to snapshot.version.orEmpty(), "revision" to raw.text("revision"))), summary))
    }
    PreferenceCategory(title = stringResource(if (audioOnly) Res.string.device_parity_ae5i_audio_send else Res.string.device_parity_ae5i_instrument))
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup {
            item { BasicComponent(title = stringResource(if (audioOnly) Res.string.device_parity_cmota_ae3_audio_detect else Res.string.device_parity_ae5i_detect),
                summary = (if (audioOnly) snapshot.audioVersion ?: snapshot.version else snapshot.version) ?: stringResource(Res.string.device_parity_ae5i_connect), enabled = !busy,
                onClick = { feedback.host(DeviceHostAction.MeterDetect, emptyMap()) }) }
            if (!audioOnly) snapshot.actualSpeed?.let { actual -> item {
                val title = if (actual) Res.string.device_parity_ae5i_restore_speed else Res.string.device_parity_ae5i_actual_speed
                BasicComponent(title = stringResource(title), enabled = !busy && meterVersionAtLeast(snapshot.version, 1, 99),
                    onClick = { offer(title, DeviceHostAction.MeterActualSpeed, mapOf("enabled" to (!actual).toString())) })
            } }
            if (!audioOnly && ws) {
                item { val title = if (snapshot.cardCount == 1) Res.string.device_parity_ae5i_two_cards else Res.string.device_parity_ae5i_one_card
                    BasicComponent(title = stringResource(title), enabled = cardReady, onClick = { offer(title, DeviceHostAction.MeterCardCount, mapOf("count" to if (snapshot.cardCount == 1) "2" else "1")) }) }
                item { SliderPreference(title = stringResource(Res.string.device_parity_ae5i_opacity), enabled = cardReady, value = opacity.toFloat(),
                    valueRange = 0f..100f, valueText = if (snapshot.opacity != null) "$opacity%" else "", onValueChange = { opacity = it.roundToInt().coerceIn(0, 100) }) }
                item { BasicComponent(title = stringResource(Res.string.device_parity_ae5i_apply_opacity), enabled = cardReady && opacity != snapshot.opacity,
                    onClick = { offer(Res.string.device_parity_ae5i_apply_opacity, DeviceHostAction.MeterOpacity, mapOf("opacity" to opacity.toString())) }) }
            }
            if (ws || snapshot.audioVersion != null) {
                item { SliderPreference(title = stringResource(Res.string.device_parity_ae5i_slot), enabled = audioReady, value = slot.toFloat(), valueRange = 1f..5f,
                    valueText = "000$slot", onValueChange = { slot = it.roundToInt().coerceIn(1, 5) }) }
                item { BasicComponent(title = stringResource(Res.string.device_parity_ae5i_choose_audio), enabled = audioReady, summary = raw.text("audioName").takeIf(String::isNotBlank),
                    onClick = { feedback.host(DeviceHostAction.MeterPickAudio, emptyMap()) }) }
                if (snapshot.audioVersion != null && raw.text("audioId").isNotBlank()) item { BasicComponent(title = stringResource(Res.string.device_wiring_audio_send), enabled = audioReady,
                    onClick = { onReview(AndroidDeviceMeterReview(Res.string.device_wiring_audio_send, DeviceHostCommand(DeviceHostAction.MeterAudio,
                        mapOf("audioId" to raw.text("audioId"), "slot" to slot.toString(), "version" to snapshot.audioVersion, "revision" to raw.text("revision"))), Res.string.device_wiring_audio_confirm)) }) }
            }
        }
    }
    if (ws) PreferenceCategory(title = stringResource(Res.string.device_parity_meter_key_title))
    if (ws && key == null) Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup { item {
            BasicComponent(title = stringResource(Res.string.device_parity_meter_key_enable), enabled = false)
        } }
    }
    key?.let { draft ->
        val actions = listOf(Res.string.device_parity_meter_key_none, Res.string.device_parity_meter_key_group,
            Res.string.device_parity_meter_key_mute, Res.string.device_parity_meter_key_quieter,
            Res.string.device_parity_meter_key_speed, Res.string.device_parity_meter_key_hello,
            Res.string.device_parity_meter_key_unlock_seat).map { stringResource(it) }
        val advanced = meterVersionAtLeast(snapshot.version, 2, 4)
        fun choices(selected: Int, onSelect: (Int) -> Unit) = DropdownEntry(actions.mapIndexed { index, label ->
            DropdownItem(text = label, selected = index == selected, enabled = index < 4 || advanced,
                onClick = { onSelect(index) })
        })
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item { SwitchPreference(title = stringResource(Res.string.device_parity_meter_key_enable), enabled = !busy, checked = draft.enabled, onCheckedChange = { key = draft.copy(enabled = it) }) }
                item { CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(Res.string.device_parity_meter_key_single), enabled = !busy,
                    entry = choices(draft.single) { key = draft.copy(single = it) }) } }
                item { CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(Res.string.device_parity_meter_key_double), enabled = !busy,
                    entry = choices(draft.twice) { key = draft.copy(twice = it) }) } }
                item { CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(Res.string.device_parity_meter_key_long), enabled = !busy,
                    entry = choices(draft.hold) { key = draft.copy(hold = it) }) } }
                item { SliderPreference(title = stringResource(Res.string.device_parity_meter_key_gap), enabled = !busy, value = draft.gapMs.toFloat(), valueRange = 150f..700f,
                    valueText = draft.gapMs.toString() + " ms", onValueChange = { key = draft.copy(gapMs = it.roundToInt().coerceIn(150, 700)) }) }
                item { SliderPreference(title = stringResource(Res.string.device_parity_meter_key_hold), enabled = !busy, value = draft.holdMs.toFloat(), valueRange = 400f..4000f,
                    valueText = draft.holdMs.toString() + " ms", onValueChange = { key = draft.copy(holdMs = it.roundToInt().coerceIn(400, 4000)) }) }
                item { BasicComponent(title = stringResource(Res.string.device_parity_meter_key_save), enabled = !busy && draft != snapshot.key,
                    onClick = { offer(Res.string.device_parity_meter_key_save, DeviceHostAction.MeterKey, mapOf("enabled" to draft.enabled.toString(), "single" to draft.single.toString(),
                        "twice" to draft.twice.toString(), "hold" to draft.hold.toString(), "gapMs" to draft.gapMs.toString(), "holdMs" to draft.holdMs.toString()), Res.string.device_parity_meter_key_confirm) }) }
            }
        }
    }
}
