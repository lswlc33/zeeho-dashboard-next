package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.MediaCapability
import io.github.lswlc33.zeehocoui.platform.UnifiedProjectionTarget
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.vp_cast_settings
import io.github.lswlc33.zeehocoui.resources.media_cl_connect
import io.github.lswlc33.zeehocoui.resources.media_cl_disconnect
import io.github.lswlc33.zeehocoui.resources.media_cl_bottom
import io.github.lswlc33.zeehocoui.resources.media_cl_area_size
import io.github.lswlc33.zeehocoui.resources.media_cl_left
import io.github.lswlc33.zeehocoui.resources.media_cl_right
import io.github.lswlc33.zeehocoui.resources.media_cl_top
import io.github.lswlc33.zeehocoui.resources.vp_connection
import io.github.lswlc33.zeehocoui.resources.vp_connection_failed
import io.github.lswlc33.zeehocoui.resources.vp_display_mode
import io.github.lswlc33.zeehocoui.resources.vp_display_mode_full
import io.github.lswlc33.zeehocoui.resources.vp_display_mode_original
import io.github.lswlc33.zeehocoui.resources.vp_fps
import io.github.lswlc33.zeehocoui.resources.vp_fps_30
import io.github.lswlc33.zeehocoui.resources.vp_fps_60
import io.github.lswlc33.zeehocoui.resources.vp_nav_resolution
import io.github.lswlc33.zeehocoui.resources.vp_nav_resolution_hint
import io.github.lswlc33.zeehocoui.resources.vp_password
import io.github.lswlc33.zeehocoui.resources.vp_project_now
import io.github.lswlc33.zeehocoui.resources.vp_quality
import io.github.lswlc33.zeehocoui.resources.vp_quality_auto
import io.github.lswlc33.zeehocoui.resources.vp_quality_compatibility
import io.github.lswlc33.zeehocoui.resources.vp_quality_performance
import io.github.lswlc33.zeehocoui.resources.vp_quality_safe
import io.github.lswlc33.zeehocoui.resources.vp_resolution_apply
import io.github.lswlc33.zeehocoui.resources.vp_resolution_invalid
import io.github.lswlc33.zeehocoui.resources.vp_screen_cast
import io.github.lswlc33.zeehocoui.resources.vp_settings_description
import io.github.lswlc33.zeehocoui.resources.vp_ssid
import io.github.lswlc33.zeehocoui.resources.vp_status_loading
import io.github.lswlc33.zeehocoui.resources.vp_vehicle_link
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.icon.extended.ScreenMirroring
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.compose.resources.stringResource

/** Shared setup surface for screen cast, CarLife and navigation projection. */
@Composable
internal fun VehicleProjectionSettingsPage(
    repository: AppRepository,
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = rememberAndroidMediaSession(repository)
    val snapshot by session.host.snapshot.collectAsState()
    val historyHost = LocalHistoryHostPort.current
    val identity = state.historyIdentity()
    val screenAvailable = MediaCapability.ScreenCast in session.host.capabilities
    val carLifeAvailable = MediaCapability.CarLife in session.host.capabilities
    val carLifeStatus = snapshot.carLife
    val carLifeConnected = carLifeStatus.text("connected") == "true"
    val carLifeConnecting = carLifeStatus.text("connecting") == "true"
    val carLifeWidth = carLifeStatus.text("outputWidth").toIntOrNull() ?: 0
    val carLifeHeight = carLifeStatus.text("outputHeight").toIntOrNull() ?: 0
    val savedCarLifeArea = MediaCarLifeArea.from(carLifeStatus)
    var carLifeArea by remember(identity, savedCarLifeArea) { mutableStateOf(savedCarLifeArea) }
    var modeIndex by rememberSaveable(identity) {
        mutableIntStateOf(if (session.host.castSettings()["displayMode"] == "fullscreen") 1 else 0)
    }
    var fpsIndex by rememberSaveable(identity) {
        mutableIntStateOf(if (session.host.castSettings()["fps"] == "30") 0 else 1)
    }
    var qualityIndex by rememberSaveable(identity) {
        mutableIntStateOf(projectionQualityIndex(session.host.castSettings()["quality"]))
    }
    var widthDraft by remember(identity, historyHost) {
        val saved = historyHost?.projectionNavigationPreferences()
        mutableStateOf(saved?.width?.toString() ?: "1280")
    }
    var heightDraft by remember(identity, historyHost) {
        val saved = historyHost?.projectionNavigationPreferences()
        mutableStateOf(saved?.height?.toString() ?: "720")
    }
    var resolutionError by remember(identity) { mutableStateOf(false) }
    val modeLabels = listOf(stringResource(Res.string.vp_display_mode_original), stringResource(Res.string.vp_display_mode_full))
    val fpsLabels = listOf(stringResource(Res.string.vp_fps_30), stringResource(Res.string.vp_fps_60))
    val qualityLabels = listOf(
        stringResource(Res.string.vp_quality_auto),
        stringResource(Res.string.vp_quality_compatibility),
        stringResource(Res.string.vp_quality_performance),
        stringResource(Res.string.vp_quality_safe),
    )

    LaunchedEffect(session, identity, screenAvailable, carLifeAvailable) {
        if (identity == null) return@LaunchedEffect
        session.launch("projection-settings-status") {
            if (screenAvailable) {
                val home = read("vehicle_home").data as? JsonObject ?: JsonObject(emptyMap())
                host.unifiedProjection(identity, UnifiedProjectionTarget.Screen, "status", home)
            }
            if (carLifeAvailable) host.unifiedProjection(identity, UnifiedProjectionTarget.CarLife, "status")
        }
    }

    fun saveCastSettings() {
        session.host.saveCastSettings(
            mapOf(
                "displayMode" to if (modeIndex == 1) "fullscreen" else "original",
                "fps" to if (fpsIndex == 0) "30" else "60",
                "quality" to listOf("auto", "compatibility", "performance", "safe").getOrElse(qualityIndex) { "auto" },
            ),
        )
        if (identity != null && carLifeAvailable) {
            session.launch("projection-settings-fps") {
                host.unifiedProjection(identity, UnifiedProjectionTarget.CarLife, "fps", mediaJson("fps" to if (fpsIndex == 0) 30 else 60))
            }
        }
    }

    fun saveCarLifeArea() {
        if (identity == null || !carLifeAvailable || carLifeWidth <= 0 || carLifeHeight <= 0 || !carLifeArea.validFor(carLifeWidth, carLifeHeight)) return
        session.launch("projection-settings-area") {
            host.unifiedProjection(identity, UnifiedProjectionTarget.CarLife, "area", carLifeArea.json())
        }
    }

    fun applyResolution() {
        val width = widthDraft.toIntOrNull() ?: run { resolutionError = true; return }
        val height = heightDraft.toIntOrNull() ?: run { resolutionError = true; return }
        if (width !in 320..3840 || height !in 240..2160) {
            resolutionError = true
            return
        }
        val previous = historyHost?.projectionNavigationPreferences() ?: ProjectionNavigationPreferences()
        historyHost?.saveProjectionNavigationPreferences(previous.copy(width = width!!, height = height!!))
        resolutionError = false
    }

    fun connect(target: UnifiedProjectionTarget) {
        if (identity == null || session.busy) return
        session.launch("projection-settings-connect") {
            val ok = when (target) {
                UnifiedProjectionTarget.Screen -> {
                    val home = read("vehicle_home").data as? JsonObject ?: JsonObject(emptyMap())
                    host.unifiedProjection(identity, target, "connect", home)
                }
                UnifiedProjectionTarget.CarLife -> host.unifiedProjection(identity, target, "scan")
                UnifiedProjectionTarget.Navigation -> host.unifiedProjection(identity, target, "connect")
            }
            if (!ok) feedback(Res.string.vp_connection_failed)
        }
    }

    CouiPage(
        title = stringResource(Res.string.vp_cast_settings),
        modifier = modifier,
        onBack = onBack,
        wide = isWideWindow(),
        snackbarHostState = session.snackbar,
        overlays = { AndroidMediaSessionOverlays(session) },
        floatingToolbar = {
            FloatingEditToolbar(visible = true, materialEffect = true) {
                FloatingEditToolbarItem(
                    onClick = onBack,
                    icon = io.github.suqi8.coui.kmp.icon.COUIIcons.Back,
                    label = stringResource(Res.string.vp_cast_settings),
                )
                FloatingEditToolbarItem(
                    onClick = { connect(UnifiedProjectionTarget.Screen) },
                    icon = io.github.suqi8.coui.kmp.icon.COUIIcons.ScreenMirroring,
                    label = stringResource(Res.string.vp_project_now),
                    enabled = screenAvailable && !session.busy,
                )
            }
        },
    ) {
        item("projection_settings_intro") {
            ProjectionSettingsSection(stringResource(Res.string.vp_connection)) {
                Text(stringResource(Res.string.vp_settings_description), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                Text(
                    if (session.busy) stringResource(Res.string.vp_status_loading) else
                        snapshot.cast.text("phase").ifBlank { snapshot.carLife.text("connection").ifBlank { stringResource(Res.string.vp_status_loading) } },
                    style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelSecondary,
                )
            }
        }
        item("projection_settings_wifi") {
            ProjectionSettingsSection(stringResource(Res.string.vp_vehicle_link)) {
                ProjectionSettingsValue(stringResource(Res.string.vp_ssid), snapshot.cast.text("ssid")) { value ->
                    session.launch("copy-vehicle-ssid") { host.copyText(value) }
                }
                ProjectionSettingsValue(stringResource(Res.string.vp_password), snapshot.cast.text("password")) { value ->
                    session.launch("copy-vehicle-password") { host.copyText(value) }
                }
                BasicComponent(
                    title = stringResource(Res.string.vp_screen_cast),
                    summary = snapshot.cast.text("phase").ifBlank { stringResource(Res.string.vp_status_loading) },
                    enabled = screenAvailable && !session.busy,
                    onClick = { connect(UnifiedProjectionTarget.Screen) },
                )
                BasicComponent(
                    title = stringResource(if (carLifeConnected || carLifeConnecting) Res.string.media_cl_disconnect else Res.string.media_cl_connect),
                    summary = carLifeStatus.text("connection").ifBlank { stringResource(Res.string.vp_status_loading) },
                    enabled = carLifeAvailable && !session.busy,
                    onClick = {
                        if (identity != null) session.launch("projection-settings-carlife") {
                            val action = if (carLifeConnected || carLifeConnecting) "disconnect" else "scan"
                            if (!host.unifiedProjection(identity, UnifiedProjectionTarget.CarLife, action)) feedback(Res.string.vp_connection_failed)
                        }
                    },
                )
                if (!carLifeConnected && !carLifeConnecting) androidMediaRows(carLifeStatus["peers"]).forEach { peer ->
                    BasicComponent(
                        title = peer.text("name"),
                        summary = peer.text("address"),
                        enabled = carLifeAvailable && !session.busy,
                        onClick = {
                            if (identity != null) session.launch("projection-settings-carlife-peer") {
                                if (!host.unifiedProjection(identity, UnifiedProjectionTarget.CarLife, "connect", mediaJson("address" to peer.text("address")))) feedback(Res.string.vp_connection_failed)
                            }
                        },
                    )
                }
                if (carLifeWidth > 0 && carLifeHeight > 0 && carLifeStatus.text("outputRunning") != "true") {
                    BasicComponent(title = stringResource(Res.string.vp_display_mode), summary = stringResource(Res.string.media_cl_area_size,
                        carLifeWidth - carLifeArea.left - carLifeArea.right, carLifeHeight - carLifeArea.top - carLifeArea.bottom))
                    val marginLimit = { remaining: Int -> (remaining - MediaCarLifeArea.MIN_SIZE).coerceAtLeast(0) }
                    SliderPreference(title = stringResource(Res.string.media_cl_left), value = carLifeArea.left.toFloat(),
                        valueRange = 0f..marginLimit(carLifeWidth - carLifeArea.right).coerceAtLeast(1).toFloat(),
                        valueText = carLifeArea.left.toString(), onValueChange = { carLifeArea = carLifeArea.copy(left = it.toInt()) }, onValueChangeFinished = ::saveCarLifeArea)
                    SliderPreference(title = stringResource(Res.string.media_cl_right), value = carLifeArea.right.toFloat(),
                        valueRange = 0f..marginLimit(carLifeWidth - carLifeArea.left).coerceAtLeast(1).toFloat(),
                        valueText = carLifeArea.right.toString(), onValueChange = { carLifeArea = carLifeArea.copy(right = it.toInt()) }, onValueChangeFinished = ::saveCarLifeArea)
                    SliderPreference(title = stringResource(Res.string.media_cl_top), value = carLifeArea.top.toFloat(),
                        valueRange = 0f..marginLimit(carLifeHeight - carLifeArea.bottom).coerceAtLeast(1).toFloat(),
                        valueText = carLifeArea.top.toString(), onValueChange = { carLifeArea = carLifeArea.copy(top = it.toInt()) }, onValueChangeFinished = ::saveCarLifeArea)
                    SliderPreference(title = stringResource(Res.string.media_cl_bottom), value = carLifeArea.bottom.toFloat(),
                        valueRange = 0f..marginLimit(carLifeHeight - carLifeArea.top).coerceAtLeast(1).toFloat(),
                        valueText = carLifeArea.bottom.toString(), onValueChange = { carLifeArea = carLifeArea.copy(bottom = it.toInt()) }, onValueChangeFinished = ::saveCarLifeArea)
                }
            }
        }
        item("projection_settings_cast") {
            ProjectionSettingsSection(stringResource(Res.string.vp_screen_cast)) {
                Text(stringResource(Res.string.vp_display_mode), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                SegmentButton(items = modeLabels, selectedIndex = modeIndex, onSelectedIndexChange = { modeIndex = it; saveCastSettings() }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(Res.string.vp_fps), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                SegmentButton(items = fpsLabels, selectedIndex = fpsIndex, onSelectedIndexChange = { fpsIndex = it; saveCastSettings() }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(Res.string.vp_quality), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                SegmentButton(items = qualityLabels, selectedIndex = qualityIndex, onSelectedIndexChange = { qualityIndex = it; saveCastSettings() }, modifier = Modifier.fillMaxWidth())
            }
        }
        item("projection_settings_resolution") {
            ProjectionSettingsSection(stringResource(Res.string.vp_nav_resolution)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InputPreference(value = widthDraft, onValueChange = { widthDraft = it.filter(Char::isDigit).take(4); resolutionError = false }, title = stringResource(Res.string.vp_nav_resolution) + " · W", hint = "1280")
                    InputPreference(value = heightDraft, onValueChange = { heightDraft = it.filter(Char::isDigit).take(4); resolutionError = false }, title = stringResource(Res.string.vp_nav_resolution) + " · H", hint = "720")
                    Text(stringResource(Res.string.vp_nav_resolution_hint), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                    if (resolutionError) Text(stringResource(Res.string.vp_resolution_invalid), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.error)
                    BasicComponent(title = stringResource(Res.string.vp_resolution_apply), enabled = historyHost != null, onClick = ::applyResolution)
                }
            }
        }
    }
}

@Composable
private fun ProjectionSettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = COUITheme.textStyles.headlineXS)
            content()
        }
    }
}

@Composable
private fun ProjectionSettingsValue(label: String, value: String, onCopy: (String) -> Unit) {
    BasicComponent(
        title = label,
        summary = value.ifBlank { stringResource(Res.string.vp_status_loading) },
        enabled = value.isNotBlank(),
        onClick = { onCopy(value) },
    )
}

private fun projectionQualityIndex(value: String?): Int = when (value) {
    "compatibility" -> 1
    "performance" -> 2
    else -> 0
}
