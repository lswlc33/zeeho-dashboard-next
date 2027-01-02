package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.surfaces.SurfaceSnapshotSanitizer
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfaceDesign
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesState
import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioLayout
import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioPolicy
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.time.Clock

private val controlLabels = mapOf(
    "" to Res.string.widget_studio_read_only,
    "horn" to Res.string.widget_studio_horn,
    "seat" to Res.string.widget_studio_seat,
    "loud" to Res.string.widget_studio_loud,
)

@Composable
internal fun SystemSurfaceStudio(
    state: SystemSurfacesState, app: AppState, size: WidgetStatSize, exampleCharging: Boolean?,
    onSizeChange: (WidgetStatSize) -> Unit, onExampleChange: (Boolean?) -> Unit,
    edit: ((SystemSurfacesState) -> SystemSurfacesState) -> Unit, onSlotClick: (WidgetStatSlot) -> Unit,
    modifier: Modifier = Modifier,
    androidSize: String? = null,
    nativePreview: (@Composable () -> Unit)? = null,
    platformOptions: (@Composable () -> Unit)? = null,
    metricLabel: (@Composable (String) -> String)? = null,
) {
    val family = androidSize ?: size.family
    val capabilities = LocalAppHostCapabilities.current.widgetStudio(family, state.iosMajor, state.iosMinor)
    val active = state.canEditPresentation
    val design = state.design
    val layout = size.layout(design, hidden = false)
    val current = if (!capabilities.android && active) studioCurrentPreview(app, state.controlActions,
        exampleCharging == null && layout.art) else null
    val sample = exampleCharging != null || current == null
    val charging = exampleCharging ?: (current?.charging == true)
    val fields = if (capabilities.mini) emptyList() else state.widgetStats(size, charging)
    val slotClick = if (active) onSlotClick else null
    var tripDraft by remember(design.tripKm) { mutableIntStateOf(design.tripKm) }
    var reserveDraft by remember(design.reserveKm) { mutableIntStateOf(design.reserveKm) }
    val previewDesign = design.copy(tripKm = tripDraft, reserveKm = reserveDraft)
    fun changeDesign(change: (SystemSurfaceDesign) -> SystemSurfaceDesign) {
        edit { current -> current.copy(design = change(current.design)) }
    }

    Column(modifier) {
        if (!capabilities.android && state.iosMajor == 15 && state.iosMinor < 4) {
            StudioHint(stringResource(Res.string.widget_studio_unsupported))
            return@Column
        }
        if (!capabilities.android) {
            SegmentButton(
                items = WidgetStatSize.entries.map { stringResource(it.label) },
                selectedIndex = size.ordinal, onSelectedIndexChange = { onSizeChange(WidgetStatSize.entries[it]) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }
        if (capabilities.art || capabilities.interactions || !capabilities.android) RowsCard {
            if (capabilities.art) item {
                SwitchPreference(title = stringResource(Res.string.widget_studio_show_art), checked = layout.art,
                    enabled = active, onCheckedChange = { value ->
                        changeDesign { if (size == WidgetStatSize.Medium) it.copy(mediumArt = value)
                            else it.copy(largeArt = value) }
                    })
            }
            if (capabilities.interactions) item {
                SwitchPreference(title = stringResource(Res.string.widget_studio_show_controls), checked = layout.controls,
                    enabled = active, onCheckedChange = { value ->
                        changeDesign { when (size) {
                            WidgetStatSize.Small -> it.copy(smallControls = value)
                            WidgetStatSize.Medium -> it.copy(mediumControls = value)
                            WidgetStatSize.Large -> it.copy(largeControls = value)
                        } }
                    })
            }
            if (!capabilities.android && capabilities.interactions && size == WidgetStatSize.Small && layout.controls) item {
                StudioDropdown(stringResource(Res.string.widget_studio_small_action), controlLabels.keys.toList(),
                    controlLabels.values.map { stringResource(it) }, design.smallAction, active) { action ->
                    changeDesign { it.copy(smallAction = action) }
                }
                StudioHint(stringResource(Res.string.widget_studio_action_hint))
            }
            if (!capabilities.android) item {
                SwitchPreference(title = stringResource(Res.string.widget_studio_use_sample), checked = sample,
                    enabled = current != null, onCheckedChange = { onExampleChange(if (it) charging else null) })
            }
        }
        if (capabilities.variants) {
            val daily = stringResource(Res.string.widget_stats_mode_default)
            val plugged = stringResource(Res.string.widget_stats_mode_charging)
            SegmentButton(
                items = listOf(daily, plugged), selectedIndex = if (charging) 1 else 0,
                onSelectedIndexChange = { onExampleChange(it == 1) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
            if (capabilities.android) StudioHint(stringResource(Res.string.widget_stats_mode_hint))
            else StudioHint(stringResource(Res.string.widget_studio_groups, if (charging) plugged else daily,
                when (current?.charging) {
                    null -> stringResource(Res.string.widget_studio_group_unknown)
                    true -> plugged
                    false -> daily
                }))
        }
        if (capabilities.android) {
            nativePreview?.invoke()
            if (fields.isNotEmpty()) {
                PreferenceCategory(title = stringResource(size.title))
                StudioStatGrid(size, charging, layout, fields, COUITheme.colorScheme.primary, slotClick,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp), metricLabel = metricLabel)
            }
        } else {
            StudioHint(stringResource(when {
                current == null -> Res.string.widget_studio_no_current
                sample -> Res.string.widget_studio_preview
                else -> Res.string.widget_studio_current
            }))
            StudioPreviewCard(
                state = state.copy(design = previewDesign), size = size, chargingGroup = charging,
                preview = if (current == null || sample) studioSample(charging) else current,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp).align(Alignment.CenterHorizontally),
                onSlotClick = slotClick,
            )
            StudioSaveStatus(state, size)
        }
        if (fields.isNotEmpty() && active) {
            StudioHint(stringResource(if (fields.size == 1) Res.string.widget_studio_edit_single else Res.string.widget_studio_edit_grid))
            if (!capabilities.android && fields.any { !WidgetStudioPolicy.selectable(it, android = false) }) {
                StudioHint(stringResource(Res.string.widget_studio_legacy))
            }
            if (!capabilities.android && charging) {
                val inherits = when (size) {
                    WidgetStatSize.Small -> design.smallChargingStat.isEmpty()
                    WidgetStatSize.Medium -> state.mediumChargingStats.isEmpty()
                    WidgetStatSize.Large -> state.chargingStats.isEmpty()
                }
                if (inherits) StudioHint(stringResource(Res.string.widget_studio_inherits))
            }
        }
        PreferenceCategory(title = stringResource(if (capabilities.android) Res.string.widget_section_appearance
            else Res.string.widget_studio_section_layout))
        RowsCard {
            item {
                val themes = listOf(Res.string.widget_theme_system, Res.string.widget_theme_light, Res.string.widget_theme_dark) +
                    if (capabilities.android) listOf(Res.string.asp_cws_theme_white, Res.string.asp_cws_theme_black) else emptyList()
                StudioDropdown(stringResource(Res.string.asp_cs_widget_theme), themes.indices.map { (it - 1).toString() },
                    themes.map { stringResource(it) }, state.darkMode.toString(), active) { value ->
                    edit { it.copy(darkMode = value.toInt()) }
                }
            }
            if (!capabilities.mini && WidgetStudioPolicy.customAccent(state.darkMode)) item {
                StudioAccentRow(design.accent, active) { value -> changeDesign { it.copy(accent = value) } }
            }
            if (!capabilities.mini) item {
                SwitchPreference(title = stringResource(Res.string.widget_show_name), checked = state.showName,
                    enabled = active, onCheckedChange = { value -> edit { it.copy(showName = value) } })
            }
            if (!capabilities.mini) item {
                SwitchPreference(title = stringResource(Res.string.widget_show_time), checked = state.showTime,
                    enabled = active, onCheckedChange = { value -> edit { it.copy(showTime = value) } })
            }
            if (!capabilities.mini) item {
                SwitchPreference(title = stringResource(Res.string.widget_show_statistics), checked = !state.statsHidden,
                    enabled = active, onCheckedChange = { value -> edit { it.copy(statsHidden = !value) } })
            }
        }
        if (!capabilities.mini && !WidgetStudioPolicy.customAccent(state.darkMode)) {
            StudioHint(stringResource(Res.string.widget_studio_wallpaper_ink))
        }
        if (!capabilities.android) StudioHint(stringResource(Res.string.widget_slot_hint))
        if (capabilities.goal) {
            PreferenceCategory(title = stringResource(Res.string.widget_studio_section_trip))
            RowsCard {
                item {
                    SliderPreference(title = stringResource(Res.string.widget_studio_trip), value = tripDraft.toFloat(),
                        valueRange = 0f..200f, enabled = active, onValueChange = { tripDraft = it.roundToInt() },
                        onValueChangeFinished = {
                            val value = tripDraft
                            changeDesign { it.copy(tripKm = value) }
                        })
                }
                item {
                    SliderPreference(title = stringResource(Res.string.widget_studio_reserve), value = reserveDraft.toFloat(),
                        valueRange = 0f..100f, enabled = active, onValueChange = { reserveDraft = it.roundToInt() },
                        onValueChangeFinished = {
                            val value = reserveDraft
                            changeDesign { it.copy(reserveKm = value) }
                        })
                }
                item {
                    BasicComponent(title = stringResource(Res.string.widget_studio_target), endActions = {
                        Text(previewDesign.targetKm?.let { stringResource(Res.string.widget_studio_target_value, it) }
                            ?: stringResource(Res.string.widget_studio_target_none), style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary)
                    })
                }
            }
        }
        platformOptions?.invoke()
        if (!capabilities.android && state.iosMajor >= 16) {
            PreferenceCategory(title = stringResource(Res.string.widget_studio_section_privacy))
            RowsCard {
                item {
                    SwitchPreference(title = stringResource(Res.string.widget_studio_lock_privacy), checked = design.lockPrivacy,
                        enabled = active, onCheckedChange = { value -> changeDesign { it.copy(lockPrivacy = value) } })
                }
            }
        }
        if (capabilities.live) {
            PreferenceCategory(title = stringResource(Res.string.widget_studio_section_activity))
            RowsCard {
                item {
                    SwitchPreference(title = stringResource(Res.string.widget_studio_gauge_activity), checked = design.liveGauge,
                        enabled = active, onCheckedChange = { value -> changeDesign { it.copy(liveGauge = value) } })
                }
                item {
                    SwitchPreference(title = stringResource(Res.string.widget_studio_smart_compact), checked = design.autoCompact,
                        enabled = active, onCheckedChange = { value -> changeDesign { it.copy(autoCompact = value) } })
                }
                if (!design.autoCompact) {
                    item {
                        StudioCompactRow(stringResource(Res.string.widget_compact_leading), state.compactLeading, active) { value ->
                            edit { it.copy(compactLeading = value) }
                        }
                    }
                    item {
                        StudioCompactRow(stringResource(Res.string.widget_compact_trailing), state.compactTrailing, active) { value ->
                            edit { it.copy(compactTrailing = value) }
                        }
                    }
                }
                item {
                    SwitchPreference(title = stringResource(Res.string.widget_studio_receipt), checked = design.showReceipt,
                        enabled = active, onCheckedChange = { value -> changeDesign { it.copy(showReceipt = value) } })
                }
            }
            StudioHint(stringResource(Res.string.widget_compact_hint))
        }
    }
}

@Composable
private fun StudioHint(value: String, error: Boolean = false) {
    Text(value, Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
        style = COUITheme.textStyles.bodyS, color = if (error) COUITheme.colorScheme.error else COUITheme.colorScheme.labelSecondary)
}

@Composable
private fun StudioSaveStatus(state: SystemSurfacesState, size: WidgetStatSize) {
    val message = when (state.presentationStatus) {
        "saving" -> Res.string.widget_studio_saving
        "local" -> Res.string.widget_studio_local
        "shared" -> Res.string.widget_studio_shared
        "requested" -> Res.string.widget_studio_requested
        "generated" -> if (size.family in state.generatedFamilies) Res.string.widget_studio_generated
            else Res.string.widget_studio_requested
        "unknown" -> Res.string.widget_studio_unknown
        "failed" -> Res.string.widget_studio_failed
        "privacyPending" -> Res.string.widget_studio_privacy_pending
        "conflict" -> Res.string.widget_studio_conflict
        else -> if (!state.canEditPresentation) Res.string.widget_studio_no_identity else return
    }
    StudioHint(stringResource(message), state.presentationStatus in setOf("unknown", "failed", "privacyPending", "conflict"))
}

internal class StudioPreviewData(
    val vehicle: JsonObject, val time: String, val actions: List<String>,
    val art: ImageBitmap? = null, val sampleArt: Boolean = false,
) {
    val charging = vehicle["charging"]?.jsonPrimitive?.booleanOrNull
    fun number(key: String) = vehicle[key]?.jsonPrimitive?.doubleOrNull
}

internal fun SystemSurfacesState.previewActions(size: WidgetStatSize, available: List<String>): List<String> {
    val capabilities = WidgetStudioPolicy.capabilities(androidWidget, size.family, iosMajor, iosMinor)
    val layout = size.layout(design, statsHidden)
    if (androidWidget || !capabilities.interactions || !layout.controls) return emptyList()
    if (size == WidgetStatSize.Small) {
        return listOfNotNull(design.smallAction.takeIf { it.isNotEmpty() && it in available })
    }
    return controlLabels.keys.filter { it.isNotEmpty() && it in available }
}

@Composable
private fun studioCurrentPreview(app: AppState, actions: Set<String>, showArt: Boolean): StudioPreviewData? {
    val status = app.status ?: return null
    val at = status.observedAt
    if (status.stale || app.account == null || app.vehicle == null) return null
    var now by remember(at, app.responses) { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    if (at !in 946_684_800_000L..(now + 30_000) || now - at >= 900_000) return null
    val data = remember(at, app.responses, app.vehicle, now) { SurfaceSnapshotSanitizer.vehicle(app, at, now) }
    if (data.keys.none { it in studioMeasurements }) return null
    LaunchedEffect(data, at) {
        val oldest = listOf("socUpdatedAt", "chargingUpdatedAt", "chargeProgressUpdatedAt", "statsUpdatedAt", "updatedAt")
            .mapNotNull { data[it]?.jsonPrimitive?.longOrNull }.minOrNull() ?: at
        delay(oldest + 900_000 - now)
        now = Clock.System.now().toEpochMilliseconds()
    }
    val artUrl = if (showArt) remember(app.responses["vehicle_home"]) { SurfaceSnapshotSanitizer.artUrl(app) } else null
    val image = artUrl?.let { studioArtwork(it) }
    val sourceTime = data.widgetPreviewSourceTime()?.let { formatHomeLocalDateTime(it, "HH:mm") } ?: "—"
    return StudioPreviewData(data, sourceTime, actions.toList(), image)
}

// Match SystemActivityPolicy.widgetSourceAt: a later statistics update cannot renew battery readings.
internal fun JsonObject.widgetPreviewSourceTime(): Long? {
    val core = listOfNotNull(
        get("socUpdatedAt")?.jsonPrimitive?.longOrNull,
        get("chargingUpdatedAt")?.jsonPrimitive?.longOrNull,
        if (get("charging")?.jsonPrimitive?.booleanOrNull == true) get("chargeProgressUpdatedAt")?.jsonPrimitive?.longOrNull else null,
    )
    if (core.isNotEmpty() || containsKey("chargeProgressPercent")) return core.maxOrNull()
    return get("statsUpdatedAt")?.jsonPrimitive?.longOrNull
}

private val studioMeasurements = setOf("socPercent", "rangeKm", "charging", "chargeProgressPercent",
    "voltage", "current", "power", "totalMileKm")

@Composable
private fun studioArtwork(url: String): ImageBitmap? {
    val media = LocalMediaHostPort.current
    var image by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(url, media) {
        val client = media.createResourceClient() ?: return@LaunchedEffect
        try {
            val cloud = AndroidMediaPublicCloud(client) { isActive }
            val verified = cloud.authorize(url) ?: return@LaunchedEffect
            val bytes = cloud.asset(verified, 4 * 1024 * 1024)
            val decoded = media.decodeImage(bytes)
            ensureActive()
            image = decoded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            image = null
        } finally {
            client.close()
        }
    }
    return image
}

@Composable
private fun studioSample(charging: Boolean): StudioPreviewData {
    val sampleName = stringResource(Res.string.widget_studio_sample_vehicle)
    return remember(charging, sampleName) {
        val readings = buildJsonObject {
            put("name", sampleName)
            put("socPercent", if (charging) 60 else 80)
            put("rangeKm", if (charging) 36 else 52)
            put("charging", charging)
            put("online", 1); put("lockState", 1); put("seatState", 1)
            put("todayMileKm", 6); put("lastMileKm", 4); put("lastRideMinutes", 12)
            put("totalMileKm", 1024); put("voltage", 73)
            put("tireFrontBar", 2.2); put("tireRearBar", 2.3)
            put("tireFrontTemp", 25); put("tireRearTemp", 26)
            put("integral", 150); put("unread", 3)
            if (charging) { put("current", 3); put("power", 219) }
        }
        StudioPreviewData(readings, "10:30", listOf("horn", "seat", "loud"), sampleArt = true)
    }
}

@Composable
private fun StudioArtwork(preview: StudioPreviewData, modifier: Modifier) {
    if (preview.art != null) Image(preview.art, null, modifier)
    else Image(painterResource(Res.drawable.home_vehicle_preview), null, modifier)
}

private fun decimal(value: Double): String {
    val tenths = round(value * 10).toInt()
    val sign = if (tenths < 0) "−" else ""
    return "$sign${abs(tenths) / 10}.${abs(tenths) % 10}"
}

@Composable
private fun StudioPreviewData.chargeLabel() = stringResource(when (charging) {
    true -> Res.string.widget_studio_charging
    false -> Res.string.widget_studio_not_charging
    null -> Res.string.home_shared_unknown
})

@Composable
private fun StudioPreviewData.value(field: String): String {
    fun unit(key: String, suffix: String, fractional: Boolean = false) = number(key)?.let {
        (if (fractional) decimal(it) else round(it).toInt().toString()) + suffix
    } ?: "—"
    return when (field) {
        "today" -> unit("todayMileKm", " km", true)
        "last" -> unit("lastMileKm", " km", true)
        "duration" -> unit("lastRideMinutes", " " + stringResource(Res.string.widget_studio_min))
        "total" -> unit("totalMileKm", " km", true)
        "soc" -> unit("socPercent", "%")
        "range" -> unit("rangeKm", " km", true)
        "voltage" -> unit("voltage", " V", true)
        "current" -> unit("current", " A", true)
        "power" -> number("power")?.let {
            if (abs(it) >= 1000) decimal(it / 1000) + " kW" else round(it).toInt().toString() + " W"
        } ?: "—"
        "chargeState" -> if (charging == null) "—" else chargeLabel()
        "tireFront" -> unit("tireFrontBar", " bar", true)
        "tireRear" -> unit("tireRearBar", " bar", true)
        "tirePair" -> if (number("tireFrontBar") == null && number("tireRearBar") == null) "—"
            else unit("tireFrontBar", "", true) + " / " + unit("tireRearBar", "", true) + " bar"
        "tireTempFront" -> unit("tireFrontTemp", " °C")
        "tireTempRear" -> unit("tireRearTemp", " °C")
        "integral" -> unit("integral", " " + stringResource(Res.string.widget_studio_pts))
        "unread" -> unit("unread", " " + stringResource(Res.string.widget_studio_msgs))
        else -> "—"
    }
}

@Composable
internal fun StudioPreviewCard(
    state: SystemSurfacesState, size: WidgetStatSize, chargingGroup: Boolean, preview: StudioPreviewData,
    modifier: Modifier = Modifier, onSlotClick: ((WidgetStatSlot) -> Unit)? = null,
) {
    val mode = when (state.darkMode) {
        0 -> ColorSchemeMode.Light
        1 -> ColorSchemeMode.Dark
        else -> ColorSchemeMode.System
    }
    COUITheme(controller = remember(mode) { ThemeController(mode) }) {
        val small = size == WidgetStatSize.Small
        val large = size == WidgetStatSize.Large
        val layout = size.layout(state.design, state.statsHidden)
        val interactions = WidgetStudioPolicy.capabilities(state.androidWidget, size.family, state.iosMajor, state.iosMinor).interactions
        val dark = COUITheme.colorScheme.isDark
        val accent = Color(WidgetStudioPolicy.accentArgb(dark, state.design.accent, preview.charging == true))
        val label = COUITheme.colorScheme.labelPrimary
        val muted = COUITheme.colorScheme.labelSecondary
        val tiny = COUITheme.textStyles.bodyXS
        val target = state.design.targetKm
        val range = preview.number("rangeKm")
        val distance = range?.let { "${round(it).toInt()} km" } ?: stringResource(Res.string.widget_studio_range_missing)
        val difference = if (target != null && range != null) range.toInt() - target else null
        val delta = when {
            difference == null -> "—"
            difference == 0 -> stringResource(Res.string.widget_studio_met)
            difference < 0 -> "−${abs(difference)} km"
            else -> "+$difference km"
        }
        val fields = state.widgetStats(size, chargingGroup)
        val actions = state.previewActions(size, preview.actions)
        val refresh = stringResource(Res.string.widget_studio_refresh)
        val medium = size == WidgetStatSize.Medium
        val smallControl = small && actions.isNotEmpty()
        val online = preview.number("online")
        val status = if (!large && online == 0.0) stringResource(Res.string.widget_studio_offline) else preview.chargeLabel()
        val artwork = layout.art && (preview.art != null || preview.sampleArt)
        val summary = medium && (fields.isNotEmpty() || actions.isNotEmpty() || artwork)
        val lock = preview.number("lockState")?.let {
            stringResource(if (it == 1.0) Res.string.widget_studio_locked else Res.string.widget_studio_unlocked)
        }
        val seat = preview.number("seatState")?.let {
            stringResource(if (it == 1.0) Res.string.widget_studio_seat_locked else Res.string.widget_studio_seat_unlocked)
        }
        val locks = listOfNotNull(lock, seat).joinToString(" · ")
        val name = preview.vehicle["name"]?.jsonPrimitive?.content ?: stringResource(Res.string.ios_vehicles)
        val hero = if (large) COUITheme.textStyles.headlineM else COUITheme.textStyles.headlineS
        Column(
            modifier.widthIn(max = if (small) 214.dp else 390.dp).fillMaxWidth()
                .heightIn(min = when (size) {
                    WidgetStatSize.Small -> 194.dp
                    WidgetStatSize.Medium -> 174.dp
                    WidgetStatSize.Large -> 328.dp
                }).clip(RoundedCornerShape(22.dp)).background(Color(if (dark) 0xFF0C1C20 else 0xFFF6FCFA))
                .padding(12.dp), verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            if (summary || state.showName || (!small && state.showTime) || interactions) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Column(Modifier.weight(1f)) {
                        if (state.showName) Text(name, style = COUITheme.textStyles.bodyS, color = label,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (smallControl && state.showTime) Text(preview.time, style = tiny, color = muted)
                        if (summary) {
                            Text(status, style = tiny, color = muted)
                            if (locks.isNotEmpty()) Text(locks, style = tiny, color = muted)
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        if (summary) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(preview.value("soc"), style = hero, color = accent)
                                Text(distance, style = COUITheme.textStyles.bodyM, color = label)
                            }
                        }
                        if (!small && state.showTime) Text(preview.time, style = tiny, color = muted)
                    }
                    if (interactions) Text("↻", style = COUITheme.textStyles.headlineS, color = accent,
                        modifier = Modifier.semantics { contentDescription = refresh })
                }
            }
            if (!summary) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f)) {
                    if (large) Text(stringResource(Res.string.widget_stat_soc), style = tiny, color = muted)
                    Text(preview.value("soc"), style = hero, color = accent)
                }
                if (artwork && large) StudioArtwork(preview, Modifier.size(width = 82.dp, height = 62.dp))
                Column(Modifier.weight(1.2f), horizontalAlignment = Alignment.End) {
                    if (large) Text(stringResource(Res.string.widget_studio_range), style = tiny, color = muted)
                    Text(distance, style = if (small) COUITheme.textStyles.bodyM else hero, color = label)
                    if (small && target != null) Text(delta, style = tiny, color = accent)
                }
            }
            val showChargeBar = when (size) {
                WidgetStatSize.Small -> !smallControl && target == null
                WidgetStatSize.Medium -> target == null && (actions.isEmpty() || fields.isEmpty())
                WidgetStatSize.Large -> true
            }
            if (showChargeBar) preview.number("socPercent")?.let {
                LinearProgressIndicator(Modifier.fillMaxWidth(), progress = it.toFloat() / 100f, height = 4.dp)
            }
            if (large) {
                val connection = stringResource(when (online) {
                    1.0 -> Res.string.widget_studio_online
                    0.0 -> Res.string.widget_studio_offline
                    else -> Res.string.home_shared_unknown
                })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(status, Modifier.weight(1f), style = tiny, color = muted)
                    if (locks.isNotEmpty()) Text(locks, Modifier.weight(1.6f), style = tiny, color = muted)
                    Text(connection, style = tiny, color = muted)
                }
            }
            if (smallControl || (medium && !summary)) Text(status, style = tiny, color = muted)
            if (target != null && !small) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(Res.string.widget_studio_goal_value, target), style = tiny, color = label)
                    Text(delta, style = tiny, color = accent)
                }
                if (range != null) LinearProgressIndicator(Modifier.fillMaxWidth(),
                    progress = (range / target).toFloat().coerceIn(0f, 1f), height = 4.dp)
            }
            if (medium && fields.isEmpty() && artwork) StudioArtwork(preview, Modifier.fillMaxWidth().height(62.dp))
            if (fields.isNotEmpty()) {
                StudioStatGrid(size, chargingGroup, layout.copy(art = artwork), fields, accent, onSlotClick, preview = preview)
            }
            if (actions.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    actions.forEach { action ->
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(accent.copy(alpha = 0.13f))
                            .padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(controlLabels.getValue(action)), style = COUITheme.textStyles.bodyS, color = accent)
                        }
                    }
                }
            }
            if (small && !smallControl) {
                if (locks.isNotEmpty()) Text(locks, style = tiny, color = muted)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(status, modifier = Modifier.weight(1f), style = tiny, color = muted)
                    if (state.showTime) Text(preview.time, style = tiny, color = muted)
                }
            }
        }
    }
}

@Composable
internal fun StudioStatGrid(
    size: WidgetStatSize, charging: Boolean, layout: WidgetStudioLayout, fields: List<String>,
    accent: Color, onSlotClick: ((WidgetStatSlot) -> Unit)?, modifier: Modifier = Modifier,
    preview: StudioPreviewData? = null, metricLabel: (@Composable (String) -> String)? = null,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        fields.chunked(layout.columns).forEachIndexed { row, group ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                group.forEachIndexed { column, field ->
                    val slot = WidgetStatSlot(size, charging, row * layout.columns + column)
                    val metric = metricLabel?.invoke(field) ?: stringResource(studioStatLabelRes(field))
                    val name = if (preview == null) stringResource(Res.string.widget_slot, slot.index + 1) else metric
                    StudioStatSlot(slot, name, preview?.value(field) ?: metric, accent, Modifier.weight(1f), onSlotClick)
                }
                if (size == WidgetStatSize.Medium && layout.art && preview != null) {
                    StudioArtwork(preview, Modifier.size(width = 62.dp, height = 44.dp))
                }
            }
        }
    }
}

@Composable
private fun StudioStatSlot(
    slot: WidgetStatSlot, name: String, value: String, accent: Color, modifier: Modifier,
    onClick: ((WidgetStatSlot) -> Unit)?,
) {
    val haptic = rememberCouiHaptic()
    val area = modifier.clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.08f))
        .semantics(mergeDescendants = true) {}
        .then(if (onClick == null) Modifier else Modifier.clickable(onClickLabel = slot.description()) {
            haptic(CouiHapticEffect.Switch)
            onClick(slot)
        }).heightIn(min = 44.dp).padding(4.dp)
    val muted = COUITheme.colorScheme.labelSecondary
    val label = COUITheme.colorScheme.labelPrimary
    if (slot.size == WidgetStatSize.Small) {
        Row(area, verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), style = COUITheme.textStyles.bodyXS, color = muted)
            Text(value, style = COUITheme.textStyles.bodyS, color = label)
        }
        return
    }
    Column(area, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, style = COUITheme.textStyles.bodyXS, color = muted)
        Text(value, style = COUITheme.textStyles.bodyS, color = label)
    }
}

@Composable
private fun StudioAccentRow(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    StudioDropdown(stringResource(Res.string.widget_studio_accent), listOf("auto", "mint", "blue", "amber"), listOf(stringResource(Res.string.widget_studio_accent_auto), stringResource(Res.string.widget_studio_accent_mint), stringResource(Res.string.widget_studio_accent_blue), stringResource(Res.string.widget_studio_accent_amber)), value, enabled, onChange)
}
@Composable
private fun StudioCompactRow(title: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    val values = listOf("soc", "range", "voltage", "current", "power", "today", "last", "duration", "total", "tireFront", "tireRear", "tireTempFront", "tireTempRear", "integral", "unread")
    StudioDropdown(title, values, values.map { stringResource(studioStatLabelRes(it)) }, value, enabled, onChange)
}
@Composable
private fun StudioDropdown(title: String, values: List<String>, labels: List<String>, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    CouiOverlayLifetime { OverlayDropdownPreference(title = title, items = labels, selectedIndex = values.indexOf(value).coerceAtLeast(0), enabled = enabled, onSelectedIndexChange = { values.getOrNull(it)?.let(onChange) }) }
}
