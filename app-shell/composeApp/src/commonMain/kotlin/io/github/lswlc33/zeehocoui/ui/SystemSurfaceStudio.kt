package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfaceDesign
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

@Composable
internal fun SystemSurfaceStudio(
    design: SystemSurfaceDesign, enabled: Boolean, busy: Boolean,
    showName: Boolean, showTime: Boolean, compactLeading: String, compactTrailing: String, chargingStatsActive: Boolean,
    displayedStats: List<String>, displayedMediumStats: List<String>,
    onDesignChange: (SystemSurfaceDesign) -> Unit, onCompactLeadingChange: (String) -> Unit, onCompactTrailingChange: (String) -> Unit,
    onSlotClick: (Boolean, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = enabled && !busy
    var tripDraft by remember(design.tripKm) { mutableIntStateOf(design.tripKm) }
    var reserveDraft by remember(design.reserveKm) { mutableIntStateOf(design.reserveKm) }
    val previewDesign = design.copy(tripKm = tripDraft, reserveKm = reserveDraft)
    Column(modifier) {
        StudioPreviews(previewDesign, showName, showTime, chargingStatsActive, displayedStats, displayedMediumStats, onSlotClick)
        PreferenceCategory(title = stringResource(Res.string.widget_studio_section_layout))
        RowsCard {
            item { StudioStyleRow(stringResource(Res.string.widget_studio_small_style), design.smallStyle, active) { onDesignChange(design.copy(smallStyle = it)) } }
            item { StudioStyleRow(stringResource(Res.string.widget_studio_medium_style), design.mediumStyle, active) { onDesignChange(design.copy(mediumStyle = it)) } }
            item { StudioStyleRow(stringResource(Res.string.widget_studio_large_style), design.largeStyle, active) { onDesignChange(design.copy(largeStyle = it)) } }
            item { StudioAccentRow(design.accent, active) { onDesignChange(design.copy(accent = it)) } }
            item { SwitchPreference(title = stringResource(Res.string.widget_studio_show_art), checked = design.showArt, enabled = active, onCheckedChange = { onDesignChange(design.copy(showArt = it)) }) }
        }
        PreferenceCategory(title = stringResource(Res.string.widget_studio_section_trip))
        RowsCard {
            item { SliderPreference(title = stringResource(Res.string.widget_studio_trip), value = tripDraft.toFloat(), valueRange = 0f..200f, enabled = active, onValueChange = { tripDraft = it.roundToInt() }, onValueChangeFinished = { onDesignChange(design.copy(tripKm = tripDraft)) }) }
            item { SliderPreference(title = stringResource(Res.string.widget_studio_reserve), value = reserveDraft.toFloat(), valueRange = 0f..50f, enabled = active, onValueChange = { reserveDraft = it.roundToInt() }, onValueChangeFinished = { onDesignChange(design.copy(reserveKm = reserveDraft)) }) }
            item { BasicComponent(title = stringResource(Res.string.widget_studio_target), endActions = { Text(design.targetKm?.let { stringResource(Res.string.widget_studio_target_value, it) } ?: stringResource(Res.string.widget_studio_target_none), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelTertiary) }) }
        }
        PreferenceCategory(title = stringResource(Res.string.widget_studio_section_activity))
        RowsCard {
            item { SwitchPreference(title = stringResource(Res.string.widget_studio_gauge_activity), checked = design.liveGauge, enabled = active, onCheckedChange = { onDesignChange(design.copy(liveGauge = it)) }) }
        }
        PreferenceCategory(title = stringResource(Res.string.widget_studio_section_privacy))
        RowsCard {
            item { SwitchPreference(title = stringResource(Res.string.widget_studio_lock_privacy), checked = design.lockPrivacy, enabled = active, onCheckedChange = { onDesignChange(design.copy(lockPrivacy = it)) }) }
            item { SwitchPreference(title = stringResource(Res.string.widget_studio_smart_compact), checked = design.autoCompact, enabled = active, onCheckedChange = { onDesignChange(design.copy(autoCompact = it)) }) }
            if (!design.autoCompact) {
                item { StudioCompactRow(stringResource(Res.string.widget_compact_leading), compactLeading, active, onCompactLeadingChange) }
                item { StudioCompactRow(stringResource(Res.string.widget_compact_trailing), compactTrailing, active, onCompactTrailingChange) }
            }
            item { SwitchPreference(title = stringResource(Res.string.widget_studio_receipt), checked = design.showReceipt, enabled = active, onCheckedChange = { onDesignChange(design.copy(showReceipt = it)) }) }
        }
        Text(stringResource(Res.string.widget_slot_hint), Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
private fun StudioPreviews(design: SystemSurfaceDesign, showName: Boolean, showTime: Boolean, charging: Boolean, stats: List<String>, mediumStats: List<String>, onSlotClick: (Boolean, Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Text(stringResource(Res.string.widget_studio_preview), style = COUITheme.textStyles.headlineS, color = COUITheme.colorScheme.labelPrimary)
        Spacer(Modifier.height(8.dp))
        StudioPreviewCard(stringResource(Res.string.widget_studio_small), design.smallStyle, design, showName, showTime, charging, listOf(stats.firstOrNull() ?: "soc"), null)
        StudioPreviewCard(stringResource(Res.string.widget_studio_medium), design.mediumStyle, design, showName, showTime, charging, mediumStats.take(2), { onSlotClick(true, it) })
        StudioPreviewCard(stringResource(Res.string.widget_studio_large), design.largeStyle, design, showName, showTime, charging, stats.take(6), { onSlotClick(false, it) })
    }
}

@Composable
private fun StudioPreviewCard(label: String, style: String, design: SystemSurfaceDesign, showName: Boolean, showTime: Boolean, charging: Boolean, stats: List<String>, onSlotClick: ((Int) -> Unit)?) {
    val surface = when (style) {
        "digital" -> COUITheme.colorScheme.container8
        "controls" -> COUITheme.colorScheme.secondaryContainer
        "line" -> COUITheme.colorScheme.backgroundWithCard
        else -> COUITheme.colorScheme.surfaceContainerHighest
    }
    val accent = when (design.accent) {
        "mint" -> androidx.compose.ui.graphics.Color(0xFF006F64)
        "amber" -> androidx.compose.ui.graphics.Color(0xFF875307)
        "blue" -> androidx.compose.ui.graphics.Color(0xFF174F9A)
        else -> androidx.compose.ui.graphics.Color(if (charging) 0xFF336B08 else 0xFF006F64)
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(20.dp)).background(surface).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelPrimary, modifier = Modifier.weight(1f))
            Text(style, style = COUITheme.textStyles.bodyXS, color = accent)
        }
        if (showName) Text(stringResource(Res.string.widget_studio_sample_vehicle), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (charging) "63%" else "72%", style = COUITheme.textStyles.headlineM, color = accent)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (charging) stringResource(Res.string.widget_studio_sample_charging) else stringResource(Res.string.widget_studio_sample_ready), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelPrimary)
                Text(if (design.tripKm > 0) stringResource(Res.string.widget_studio_sample_range, design.tripKm + design.reserveKm) else stringResource(Res.string.widget_studio_sample_range_unknown), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
            }
        }
        if (stats.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            stats.forEachIndexed { index, field -> StudioStatSlot(studioStatLabel(field), Modifier.weight(1f), accent, onSlotClick?.let { callback -> { callback(index) } }) }
        }
        if (showTime) Text(stringResource(Res.string.widget_studio_sample_updated), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun StudioStatSlot(value: String, modifier: Modifier, accent: androidx.compose.ui.graphics.Color, onClick: (() -> Unit)?) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.14f)).then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)), contentAlignment = Alignment.Center) {
        Text(value, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp))
    }
}

@Composable
private fun StudioStyleRow(title: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    StudioDropdown(title, listOf("garage", "line", "digital", "controls"), listOf(stringResource(Res.string.widget_studio_style_garage), stringResource(Res.string.widget_studio_style_line), stringResource(Res.string.widget_studio_style_digital), stringResource(Res.string.widget_studio_style_controls)), value, enabled, onChange)
}
@Composable
private fun StudioAccentRow(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    StudioDropdown(stringResource(Res.string.widget_studio_accent), listOf("auto", "mint", "blue", "amber"), listOf(stringResource(Res.string.widget_studio_accent_auto), stringResource(Res.string.widget_studio_accent_mint), stringResource(Res.string.widget_studio_accent_blue), stringResource(Res.string.widget_studio_accent_amber)), value, enabled, onChange)
}
@Composable
private fun StudioCompactRow(title: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    val values = listOf("soc", "range", "voltage", "current", "power", "today", "last", "duration", "total", "tireFront", "tireRear", "tireTempFront", "tireTempRear", "integral", "unread")
    StudioDropdown(title, values, studioCompactLabels(), value, enabled, onChange)
}
@Composable
private fun StudioDropdown(title: String, values: List<String>, labels: List<String>, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    CouiOverlayLifetime { OverlayDropdownPreference(title = title, items = labels, selectedIndex = values.indexOf(value).coerceAtLeast(0), enabled = enabled, onSelectedIndexChange = { values.getOrNull(it)?.let(onChange) }) }
}
private fun studioStatLabelRes(field: String) = when (field) {
    "today" -> Res.string.widget_stat_today
    "last" -> Res.string.widget_stat_last
    "duration" -> Res.string.widget_stat_duration
    "total" -> Res.string.widget_stat_total
    "soc" -> Res.string.widget_stat_soc
    "range" -> Res.string.widget_stat_range
    "voltage" -> Res.string.widget_stat_voltage
    "current" -> Res.string.widget_stat_current
    "power" -> Res.string.widget_stat_power
    "chargeState" -> Res.string.widget_stat_charge_state
    "fullAt" -> Res.string.widget_stat_full_at
    "charged" -> Res.string.widget_stat_charged
    "tireFront" -> Res.string.widget_stat_tire_front
    "tireRear" -> Res.string.widget_stat_tire_rear
    "tirePair" -> Res.string.widget_stat_tire_pair
    "tireTempFront" -> Res.string.widget_stat_tire_temp_front
    "tireTempRear" -> Res.string.widget_stat_tire_temp_rear
    "integral" -> Res.string.widget_stat_integral
    else -> Res.string.widget_stat_unread
}

@Composable
private fun studioStatLabel(field: String): String = stringResource(studioStatLabelRes(field))

@Composable
private fun studioCompactLabels(): List<String> = listOf(
    stringResource(Res.string.widget_stat_soc), stringResource(Res.string.widget_stat_range),
    stringResource(Res.string.widget_stat_voltage), stringResource(Res.string.widget_stat_current),
    stringResource(Res.string.widget_stat_power), stringResource(Res.string.widget_stat_today),
    stringResource(Res.string.widget_stat_last), stringResource(Res.string.widget_stat_duration),
    stringResource(Res.string.widget_stat_total), stringResource(Res.string.widget_stat_tire_front),
    stringResource(Res.string.widget_stat_tire_rear), stringResource(Res.string.widget_stat_tire_temp_front),
    stringResource(Res.string.widget_stat_tire_temp_rear), stringResource(Res.string.widget_stat_integral),
    stringResource(Res.string.widget_stat_unread),
)
