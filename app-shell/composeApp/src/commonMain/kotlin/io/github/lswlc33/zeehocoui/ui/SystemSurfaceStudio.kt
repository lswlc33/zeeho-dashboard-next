package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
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
import kotlin.time.Clock

private val controlLabels = mapOf(
    "" to Res.string.widget_studio_read_only,
    "horn" to Res.string.widget_studio_horn,
    "seat" to Res.string.widget_studio_seat,
    "loud" to Res.string.widget_studio_loud,
)

internal data class WidgetEditTarget(val dimension: String, val instanceId: Int? = null, val added: Boolean = instanceId != null)

@Composable
internal fun WidgetTargetPicker(
    selected: WidgetEditTarget, installed: List<WidgetEditTarget>?, enabled: Boolean, onSelect: (WidgetEditTarget) -> Unit,
) {
    val android = LocalAppHostCapabilities.current.androidSystem
    val defaults = buildList {
        if (android) add(WidgetEditTarget("1x1"))
        WidgetStatSize.entries.forEach { add(WidgetEditTarget(it.dimension)) }
    }
    @Composable
    fun choice(target: WidgetEditTarget): DropdownItem {
        val dimension = target.dimension.replace('x', '×')
        val label = when {
            target.instanceId != null -> stringResource(Res.string.sys_widget_instance, dimension, target.instanceId)
            target.added -> stringResource(Res.string.widget_studio_shared_size, dimension)
            else -> dimension
        }
        return DropdownItem(text = label, selected = selected == target, onClick = { onSelect(target) })
    }
    RowsCard {
        item {
            val added = installed?.map { choice(it) }.orEmpty().ifEmpty {
                listOf(DropdownItem(text = stringResource(if (installed == null) Res.string.widget_studio_added_unknown
                    else Res.string.widget_studio_added_empty), enabled = false, onClick = {}))
            }
            CouiOverlayLifetime {
                OverlayDropdownPreference(title = stringResource(Res.string.asp_cws_target), enabled = enabled,
                    entries = listOf(
                        DropdownEntry(title = stringResource(Res.string.asp_cws_global), items = defaults.map { choice(it) }),
                        DropdownEntry(title = stringResource(Res.string.widget_studio_added), items = added),
                    ))
            }
        }
    }
}

@Composable
internal fun StudioPreviewFrame(content: @Composable ColumnScope.() -> Unit) {
    DashboardCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun StudioPreviewCaption(source: String, charging: Boolean?) {
    Text(when (charging) {
        null -> source
        true -> stringResource(Res.string.asp_cws_preview_charging, source)
        false -> stringResource(Res.string.asp_cws_preview_daily, source)
    }, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
}

@Composable
internal fun SystemSurfaceStudio(
    state: SystemSurfacesState, app: AppState, size: WidgetStatSize, charging: Boolean,
    onChargingChange: (Boolean) -> Unit,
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
    val layout = size.layout(design)
    val fields = if (capabilities.mini) emptyList() else state.widgetStats(size, charging)
    val slotClick = if (active) onSlotClick else null
    fun changeDesign(change: (SystemSurfaceDesign) -> SystemSurfaceDesign) {
        edit { current -> current.copy(design = change(current.design)) }
    }

    Column(modifier) {
        if (!capabilities.android && state.iosMajor == 15 && state.iosMinor < 4) {
            StudioHint(stringResource(Res.string.widget_studio_unsupported))
            return@Column
        }
        if (capabilities.variants) {
            SegmentButton(
                items = listOf(stringResource(Res.string.widget_stats_mode_default), stringResource(Res.string.widget_stats_mode_charging)),
                selectedIndex = if (charging) 1 else 0,
                onSelectedIndexChange = { onChargingChange(it == 1) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }
        if (capabilities.android) {
            nativePreview?.invoke()
        } else {
            val current = if (active) studioCurrentPreview(app, state.controlActions, layout.art)
                ?.takeIf { (it.charging == true) == charging } else null
            StudioPreviewFrame {
                StudioPreviewCard(
                    state = state, size = size, chargingGroup = charging,
                    preview = current ?: studioSample(charging), onSlotClick = slotClick,
                )
                StudioPreviewCaption(if (current == null) stringResource(Res.string.sys_panel_preview_sample)
                    else stringResource(Res.string.widget_studio_current), charging)
            }
            StudioSaveStatus(state, size)
        }
        if (capabilities.art || capabilities.interactions) {
            PreferenceCategory(title = stringResource(Res.string.widget_studio_content))
            RowsCard {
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
                }
            }
        }
        if (fields.isNotEmpty()) {
            PreferenceCategory(title = stringResource(size.title))
            StudioStatGrid(size, charging, layout, fields, COUITheme.colorScheme.primary, slotClick,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp), metricLabel = metricLabel)
        }
        PreferenceCategory(title = stringResource(Res.string.widget_section_appearance))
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
        }
        platformOptions?.invoke()
        if (!capabilities.android && state.iosMajor >= 16) {
            PreferenceCategory(title = stringResource(Res.string.widget_studio_section_privacy))
            RowsCard {
                item {
                    SurfaceLockPrivacy(state) { value -> changeDesign { it.copy(lockPrivacy = value) } }
                }
            }
        }
    }
}

@Composable
internal fun SurfaceLockPrivacy(state: SystemSurfacesState, onChange: (Boolean) -> Unit) {
    SwitchPreference(title = stringResource(Res.string.widget_studio_lock_privacy), checked = state.design.lockPrivacy,
        summary = if (state.supportsStudioActivity) stringResource(Res.string.widget_lock_shared) else null,
        enabled = state.canEditPresentation, onCheckedChange = onChange)
}

@Composable
private fun StudioHint(value: String, error: Boolean = false) {
    Text(value, Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
        style = COUITheme.textStyles.bodyS, color = if (error) COUITheme.colorScheme.error else COUITheme.colorScheme.labelSecondary)
}

@Composable
internal fun StudioSaveStatus(state: SystemSurfacesState, size: WidgetStatSize? = null) {
    if (size == null && state.presentationStatus in setOf("shared", "requested", "generated")) return
    val message = when (state.presentationStatus) {
        "saving" -> Res.string.widget_studio_saving
        "local" -> Res.string.widget_studio_local
        "shared" -> Res.string.widget_studio_shared
        "requested" -> Res.string.widget_studio_requested
        "generated" -> if (size?.family in state.generatedFamilies) Res.string.widget_studio_generated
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
    val layout = size.layout(design)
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
    val age = data.widgetPreviewSourceTime()?.let { now - it }
    val sourceTime = when {
        age == null || age < 0 -> ""
        age < 60_000 -> stringResource(Res.string.bg_feedback_just_now)
        else -> stringResource(Res.string.bg_feedback_minutes_ago, (age / 60_000).toInt())
    }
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
        StudioPreviewData(readings, "", listOf("horn", "seat", "loud"), sampleArt = true)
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
private fun StudioPreviewData.value(field: String, medium: Boolean = false): String {
    fun unit(key: String, suffix: String, fractional: Boolean = false) = number(key)?.let {
        (if (fractional) decimal(it) else round(it).toInt().toString()) + suffix
    } ?: "—"
    return when (field) {
        "today" -> unit("todayMileKm", " km", true)
        "last" -> unit("lastMileKm", " km", true)
        "duration" -> number("lastRideMinutes")?.let {
            val minutes = round(it).toInt()
            when {
                !medium || minutes < 60 -> "$minutes ${stringResource(Res.string.widget_studio_min)}"
                minutes % 60 == 0 -> stringResource(Res.string.widget_studio_hours, minutes / 60)
                else -> stringResource(Res.string.widget_studio_hours_minutes, minutes / 60, minutes % 60)
            }
        } ?: "—"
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
private fun MediumReading(value: String, color: Color, battery: Boolean = false) {
    val styled = buildAnnotatedString {
        append(value)
        if (value.any { it.isDigit() }) value.forEachIndexed { index, char ->
            if (char.isLetter() || char == '%' || char == '°') {
                addStyle(SpanStyle(fontSize = 0.62.em, fontWeight = FontWeight.Medium), index, index + 1)
            }
        }
    }
    BasicText(styled, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        style = COUITheme.textStyles.bodyM.copy(color = color, fontWeight = FontWeight.SemiBold,
            lineHeight = TextUnit.Unspecified),
        autoSize = TextAutoSize.StepBased(minFontSize = if (battery) 22.sp else 10.sp,
            maxFontSize = if (battery) 32.sp else 18.sp, stepSize = 1.sp))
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
        val layout = size.layout(state.design)
        val interactions = WidgetStudioPolicy.capabilities(state.androidWidget, size.family, state.iosMajor, state.iosMinor).interactions
        val dark = COUITheme.colorScheme.isDark
        val accent = Color(WidgetStudioPolicy.accentArgb(dark, state.design.accent, preview.charging == true))
        // Match the native widget palette rather than the app theme behind the preview.
        val label = Color(if (dark) 0xFFF5F6F8 else 0xFF131720)
        val muted = Color(if (dark) 0xFF9AA0A6 else 0xFF5F6B7A)
        val tiny = COUITheme.textStyles.bodyXS
        val fields = state.widgetStats(size, chargingGroup)
        val actions = state.previewActions(size, preview.actions)
        val refresh = stringResource(Res.string.widget_studio_refresh)
        val medium = size == WidgetStatSize.Medium
        val online = preview.number("online")
        val status = if (!large && online == 0.0) stringResource(Res.string.widget_studio_offline) else preview.chargeLabel()
        val artwork = layout.art && (preview.art != null || preview.sampleArt)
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
            modifier.widthIn(max = if (small) 170.dp else 320.dp).fillMaxWidth()
                .heightIn(min = when (size) {
                    WidgetStatSize.Small -> 170.dp
                    WidgetStatSize.Medium -> 174.dp
                    WidgetStatSize.Large -> 320.dp
                }).clip(RoundedCornerShape(22.dp)).background(Color(if (dark) 0xFF101318 else 0xFFF7F9FD))
                .padding(12.dp), verticalArrangement = if (medium) Arrangement.SpaceBetween else Arrangement.SpaceEvenly,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (medium) {
                    Column(Modifier.weight(1f)) {
                        Text(name, style = COUITheme.textStyles.bodyS.copy(fontSize = 13.sp, lineHeight = 17.sp,
                            fontWeight = FontWeight.SemiBold), color = label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (locks.isNotEmpty()) Text(locks, style = tiny.copy(fontSize = 10.sp, lineHeight = 14.sp),
                            color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else Text(name, Modifier.weight(1f), style = COUITheme.textStyles.bodyS, color = label,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (preview.time.isNotEmpty()) Text(preview.time, style = tiny, color = muted, maxLines = 1)
                if (interactions) Text("↻", style = COUITheme.textStyles.headlineS, color = accent,
                    modifier = Modifier.semantics { contentDescription = refresh })
            }
            if (large) {
                val connection = stringResource(when (online) {
                    1.0 -> Res.string.widget_studio_online
                    0.0 -> Res.string.widget_studio_offline
                    else -> Res.string.home_shared_unknown
                })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(locks, Modifier.weight(1f), style = tiny, color = muted)
                    Text(connection, style = tiny, color = muted)
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = if (medium && actions.isEmpty()) 116.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (medium) {
                            Column(Modifier.weight(1.12f)) {
                                MediumReading(preview.value("soc"), label, battery = true)
                                val details = if (preview.number("voltage") == null) status else "$status · ${preview.value("voltage")}"
                                BasicText(details, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = tiny.copy(color = muted, lineHeight = TextUnit.Unspecified),
                                    autoSize = TextAutoSize.StepBased(8.sp, 11.sp, 1.sp))
                            }
                            StudioStatGrid(size, chargingGroup, layout, fields, accent, onSlotClick,
                                modifier = Modifier.weight(2f), preview = preview)
                        } else {
                            Text(preview.value("soc"), style = hero, color = label)
                            if (large) {
                                Spacer(Modifier.weight(1f))
                                Text(status, style = tiny, color = muted)
                            }
                        }
                    }
                    preview.number("socPercent")?.let {
                        if (medium) {
                            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                                .background(label.copy(alpha = 0.11f))) {
                                Box(Modifier.fillMaxWidth(it.toFloat() / 100f).fillMaxHeight()
                                    .background(accent, RoundedCornerShape(3.dp)))
                            }
                        } else LinearProgressIndicator(Modifier.fillMaxWidth(), progress = it.toFloat() / 100f, height = 4.dp)
                    }
                }
                if (artwork) StudioArtwork(preview, Modifier.size(if (medium) 54.dp else 92.dp))
            }
            if (small) {
                val distance = preview.number("rangeKm")?.let { "${round(it).toInt()} km" }
                    ?: stringResource(Res.string.widget_studio_range_missing)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(status, Modifier.weight(1f), style = tiny, color = muted)
                    Text(distance, style = COUITheme.textStyles.bodyS, color = label)
                }
            }
            if (!medium) StudioStatGrid(size, chargingGroup, layout, fields, accent, onSlotClick, preview = preview)
            if (small && locks.isNotEmpty()) Text(locks, style = tiny, color = muted)
            if (actions.isNotEmpty()) {
                val button = if (medium) label.copy(alpha = 0.12f) else accent.copy(alpha = 0.13f)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    actions.forEach { action ->
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(button)
                            .padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(controlLabels.getValue(action)), style = COUITheme.textStyles.bodyS,
                                color = if (medium) label else accent)
                        }
                    }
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
                    StudioStatSlot(slot, name, preview?.value(field, size == WidgetStatSize.Medium) ?: metric,
                        accent, Modifier.weight(1f), onSlotClick, mediumPreview = preview != null && size == WidgetStatSize.Medium)
                }
            }
        }
    }
}

@Composable
private fun StudioStatSlot(
    slot: WidgetStatSlot, name: String, value: String, accent: Color, modifier: Modifier,
    onClick: ((WidgetStatSlot) -> Unit)?, mediumPreview: Boolean,
) {
    val haptic = rememberCouiHaptic()
    val area = modifier.clip(RoundedCornerShape(10.dp)).background(if (mediumPreview) Color.Transparent else accent.copy(alpha = 0.08f))
        .semantics(mergeDescendants = true) {}
        .then(if (onClick == null) Modifier else Modifier.clickable(onClickLabel = slot.description()) {
            haptic(CouiHapticEffect.Switch)
            onClick(slot)
        }).heightIn(min = 44.dp).padding(if (mediumPreview) 0.dp else 4.dp)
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
        if (mediumPreview) {
            Text(name, style = COUITheme.textStyles.bodyXS.copy(fontSize = 10.sp, lineHeight = 15.sp),
                color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            MediumReading(value, label)
            return@Column
        }
        Text(name, style = COUITheme.textStyles.bodyXS, color = muted)
        Text(value, style = COUITheme.textStyles.bodyS, color = label)
    }
}

@Composable
private fun StudioAccentRow(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    StudioDropdown(stringResource(Res.string.widget_studio_accent), listOf("auto", "mint", "blue", "amber"), listOf(stringResource(Res.string.widget_studio_accent_auto), stringResource(Res.string.widget_studio_accent_mint), stringResource(Res.string.widget_studio_accent_blue), stringResource(Res.string.widget_studio_accent_amber)), value, enabled, onChange)
}
@Composable
internal fun StudioDropdown(title: String, values: List<String>, labels: List<String>, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    CouiOverlayLifetime { OverlayDropdownPreference(title = title, items = labels, selectedIndex = values.indexOf(value).coerceAtLeast(0), enabled = enabled, onSelectedIndexChange = { values.getOrNull(it)?.let(onChange) }) }
}
