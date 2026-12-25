package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.platform.LocalProjectionHostPort
import io.github.lswlc33.zeehocoui.platform.ProjectionCapability
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionLogEntry
import io.github.lswlc33.zeehocoui.projection.ProjectionMapKind
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionPhase
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import io.github.lswlc33.zeehocoui.projection.ProjectionStep
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.projection_car_link_title
import io.github.lswlc33.zeehocoui.resources.projection_connection_category
import io.github.lswlc33.zeehocoui.resources.projection_copy_logs
import io.github.lswlc33.zeehocoui.resources.projection_cruise
import io.github.lswlc33.zeehocoui.resources.projection_destination
import io.github.lswlc33.zeehocoui.resources.projection_destination_hint
import io.github.lswlc33.zeehocoui.resources.projection_destination_search
import io.github.lswlc33.zeehocoui.resources.projection_hero_car_link
import io.github.lswlc33.zeehocoui.resources.projection_hero_connecting
import io.github.lswlc33.zeehocoui.resources.projection_hero_failed
import io.github.lswlc33.zeehocoui.resources.projection_hero_idle
import io.github.lswlc33.zeehocoui.resources.projection_hero_mirror
import io.github.lswlc33.zeehocoui.resources.projection_hero_navigation
import io.github.lswlc33.zeehocoui.resources.projection_hero_permission
import io.github.lswlc33.zeehocoui.resources.projection_hero_preparing
import io.github.lswlc33.zeehocoui.resources.projection_hero_source_ready
import io.github.lswlc33.zeehocoui.resources.projection_hero_source_starting
import io.github.lswlc33.zeehocoui.resources.projection_hero_stopping
import io.github.lswlc33.zeehocoui.resources.projection_hero_streaming
import io.github.lswlc33.zeehocoui.resources.projection_hero_waiting_frame
import io.github.lswlc33.zeehocoui.resources.projection_landscape_close
import io.github.lswlc33.zeehocoui.resources.projection_landscape_recenter
import io.github.lswlc33.zeehocoui.resources.projection_landscape_title
import io.github.lswlc33.zeehocoui.resources.projection_landscape_zoom_in
import io.github.lswlc33.zeehocoui.resources.projection_landscape_zoom_out
import io.github.lswlc33.zeehocoui.resources.projection_logs_copied
import io.github.lswlc33.zeehocoui.resources.projection_logs_empty
import io.github.lswlc33.zeehocoui.resources.projection_logs_title
import io.github.lswlc33.zeehocoui.resources.projection_map_driving
import io.github.lswlc33.zeehocoui.resources.projection_map_electric
import io.github.lswlc33.zeehocoui.resources.projection_map_motorcycle
import io.github.lswlc33.zeehocoui.resources.projection_map_next_turn
import io.github.lswlc33.zeehocoui.resources.projection_map_remaining
import io.github.lswlc33.zeehocoui.resources.projection_map_speed
import io.github.lswlc33.zeehocoui.resources.projection_map_type
import io.github.lswlc33.zeehocoui.resources.projection_map_walking
import io.github.lswlc33.zeehocoui.resources.projection_mirror_title
import io.github.lswlc33.zeehocoui.resources.projection_navigation_title
import io.github.lswlc33.zeehocoui.resources.projection_navigation_mode
import io.github.lswlc33.zeehocoui.resources.projection_one_tap
import io.github.lswlc33.zeehocoui.resources.projection_preview_empty
import io.github.lswlc33.zeehocoui.resources.projection_preview_open
import io.github.lswlc33.zeehocoui.resources.projection_preview_title
import io.github.lswlc33.zeehocoui.resources.projection_protocol
import io.github.lswlc33.zeehocoui.resources.projection_protocol_auto
import io.github.lswlc33.zeehocoui.resources.projection_protocol_unavailable
import io.github.lswlc33.zeehocoui.resources.projection_request_permission
import io.github.lswlc33.zeehocoui.resources.projection_route_pending
import io.github.lswlc33.zeehocoui.resources.projection_route_ready
import io.github.lswlc33.zeehocoui.resources.projection_settings
import io.github.lswlc33.zeehocoui.resources.projection_start_output
import io.github.lswlc33.zeehocoui.resources.projection_start_source
import io.github.lswlc33.zeehocoui.resources.projection_step_output
import io.github.lswlc33.zeehocoui.resources.projection_step_permission
import io.github.lswlc33.zeehocoui.resources.projection_step_source
import io.github.lswlc33.zeehocoui.resources.projection_stop
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbar
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbarItem
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBarScrim
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.Send
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ProjectionWorkspacePage(
    mode: ProjectionMode,
    state: AppState,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val host = LocalProjectionHostPort.current
    val snapshot by host.snapshot.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbar = remember { io.github.suqi8.coui.kmp.basic.SnackbarHostState() }
    val copiedText = stringResource(Res.string.projection_logs_copied)
    var viewer by rememberSaveable(mode) { mutableStateOf(false) }
    var navigationTab by rememberSaveable(mode) { mutableIntStateOf(0) }
    var destination by rememberSaveable(mode) { mutableStateOf("") }
    var routeReady by rememberSaveable(mode) { mutableStateOf(false) }
    var mapKindIndex by rememberSaveable(mode) { mutableIntStateOf(2) }
    val mapKind = listOf(ProjectionMapKind.Motorcycle, ProjectionMapKind.Walking, ProjectionMapKind.Driving, ProjectionMapKind.Electric)
        .getOrElse(mapKindIndex) { ProjectionMapKind.Driving }
    val identity = state.account?.let { account ->
        state.vehicle?.let { vehicle ->
            AppFeatureIdentity(account.id, vehicle.ownerAccountId, vehicle.vin, state.accountEpoch, state.vehicleEpoch)
        }
    }
    val title = stringResource(
        when (mode) {
            ProjectionMode.Mirror -> Res.string.projection_mirror_title
            ProjectionMode.CarLink -> Res.string.projection_car_link_title
            ProjectionMode.Navigation -> Res.string.projection_navigation_title
        },
    )
    val request = remember(mode, navigationTab, destination, routeReady, mapKind, host.settings()) {
        val settings = host.settings().copy(mapKind = mapKind, protocol = host.settings().protocol)
        val content = when (mode) {
            ProjectionMode.Mirror -> ProjectionContent.FullScreenMirror
            ProjectionMode.CarLink -> ProjectionContent.LocalCarLink(settings.protocol)
            ProjectionMode.Navigation -> ProjectionContent.NavigationMap(
                mapKind = mapKind,
                destinationQuery = destination,
                routeReady = routeReady,
                cruise = navigationTab == 1,
            )
        }
        ProjectionRequest(
            mode = mode,
            content = content,
            settings = settings,
            identity = identity,
            requestId = "projection-${mode.name.lowercase()}-${if (navigationTab == 1) "cruise" else "route"}",
        )
    }
    if (viewer) {
        ProjectionLandscapeViewer(
            request = request,
            onClose = { viewer = false },
            modifier = modifier,
        )
        return
    }
    CouiPage(
        title = title,
        onBack = onBack,
        modifier = modifier,
        wide = isWideWindow(),
        snackbarHostState = snackbar,
        actions = {
            IconButton(onClick = onOpenSettings) {
                Icon(COUIIcons.Settings, stringResource(Res.string.projection_settings))
            }
        },
        floatingToolbar = {
            Box(Modifier.navigationBarsPadding()) {
                FloatingNavigationBarScrim(Modifier.align(Alignment.BottomCenter))
                FloatingEditToolbar(visible = true, materialEffect = true) {
                    FloatingEditToolbarItem(
                        onClick = onOpenSettings,
                        icon = COUIIcons.Settings,
                        label = stringResource(Res.string.projection_settings),
                    )
                    FloatingEditToolbarItem(
                        onClick = {
                            scope.launch {
                                if (snapshot.active) host.stop() else host.start(request)
                            }
                        },
                        icon = COUIIcons.Send,
                        label = stringResource(if (snapshot.active) Res.string.projection_stop else Res.string.projection_one_tap),
                        enabled = host.capabilities.isNotEmpty(),
                    )
                }
            }
        },
        content = {
            item("projection-hero") {
                ProjectionHeroCard(mode, snapshot.phase, snapshot.message, snapshot.completedSteps)
            }
            item("projection-preview") {
                ProjectionPreview(
                    host = host,
                    snapshotPreviewAvailable = snapshot.previewAvailable,
                    onOpenViewer = { viewer = true },
                )
            }
            item("projection-controls") {
                ProjectionControls(
                    mode = mode,
                    request = request,
                    host = host,
                    navigationTab = navigationTab,
                    onNavigationTab = { navigationTab = it },
                    destination = destination,
                    onDestination = { destination = it; routeReady = false },
                    routeReady = routeReady,
                    onRouteReady = { routeReady = true },
                    mapKindIndex = mapKindIndex,
                    onMapKind = { mapKindIndex = it },
                )
            }
            item("projection-logs") {
                ProjectionLogCard(
                    logs = snapshot.logs,
                    onCopy = {
                        scope.launch {
                            if (host.copyLogsToClipboard()) {
                                snackbar.showSnackbar(copiedText)
                            }
                        }
                    },
                )
            }
        },
    )
}

@Composable
private fun ProjectionControls(
    mode: ProjectionMode,
    request: ProjectionRequest,
    host: io.github.lswlc33.zeehocoui.platform.ProjectionHostPort,
    navigationTab: Int,
    onNavigationTab: (Int) -> Unit,
    destination: String,
    onDestination: (String) -> Unit,
    routeReady: Boolean,
    onRouteReady: () -> Unit,
    mapKindIndex: Int,
    onMapKind: (Int) -> Unit,
) {
    when (mode) {
        ProjectionMode.Mirror -> {
            ProjectionStepCard(
                category = stringResource(Res.string.projection_step_permission),
                title = stringResource(Res.string.projection_request_permission),
                enabled = ProjectionCapability.ScreenCapture in host.capabilities,
                onClick = { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch { host.requestScreenCapturePermission(request) } },
            )
            ProjectionStepCard(
                category = stringResource(Res.string.projection_step_output),
                title = stringResource(Res.string.projection_start_output),
                enabled = ProjectionCapability.ScreenCapture in host.capabilities,
                onClick = { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch { host.start(request) } },
            )
        }
        ProjectionMode.CarLink -> {
            PreferenceCategory(title = stringResource(Res.string.projection_connection_category))
            val protocols = host.availableCarLinkProtocols().ifEmpty { listOf("AUTO") }
            val selected = protocols.indexOf(host.settings().protocol).coerceAtLeast(0)
            SegmentButton(
                items = protocols.map { if (it == "AUTO") stringResource(Res.string.projection_protocol_auto) else it },
                selectedIndex = selected,
                onSelectedIndexChange = { host.saveSettings(host.settings().copy(protocol = protocols[it])) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
            ProjectionStepCard(
                category = stringResource(Res.string.projection_step_source),
                title = stringResource(Res.string.projection_start_source),
                enabled = ProjectionCapability.CarLink in host.capabilities,
                onClick = { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch { host.start(request) } },
            )
        }
        ProjectionMode.Navigation -> {
            PreferenceCategory(title = stringResource(Res.string.projection_navigation_mode))
            SegmentButton(
                items = listOf(stringResource(Res.string.projection_destination), stringResource(Res.string.projection_cruise)),
                selectedIndex = navigationTab,
                onSelectedIndexChange = onNavigationTab,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
            if (navigationTab == 0) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(Res.string.projection_destination_search), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelPrimary)
                        InputPreference(
                            value = destination,
                            onValueChange = onDestination,
                            title = stringResource(Res.string.projection_destination_search),
                            hint = stringResource(Res.string.projection_destination_hint),
                            maxCount = 120,
                        )
                        if (routeReady) {
                            Text(stringResource(Res.string.projection_route_ready), color = COUITheme.colorScheme.primary, style = COUITheme.textStyles.bodyS)
                        } else {
                            BasicComponent(
                                title = stringResource(Res.string.projection_destination_search),
                                summary = stringResource(Res.string.projection_route_pending),
                                enabled = destination.isNotBlank(),
                                onClick = onRouteReady,
                            )
                        }
                    }
                }
            }
            PreferenceCategory(title = stringResource(Res.string.projection_map_type))
            SegmentButton(
                items = listOf(
                    stringResource(Res.string.projection_map_motorcycle),
                    stringResource(Res.string.projection_map_walking),
                    stringResource(Res.string.projection_map_driving),
                    stringResource(Res.string.projection_map_electric),
                ),
                selectedIndex = mapKindIndex,
                onSelectedIndexChange = onMapKind,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }
    }
}

@Composable
private fun ProjectionStepCard(category: String, title: String, enabled: Boolean, onClick: () -> Unit) {
    PreferenceCategory(title = category)
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        CardListGroup { item { BasicComponent(title = title, enabled = enabled, onClick = onClick) } }
    }
}

@Composable
private fun ProjectionHeroCard(
    mode: ProjectionMode,
    phase: ProjectionPhase,
    message: String,
    completed: Set<ProjectionStep>,
) {
    val title = stringResource(
        when (mode) {
            ProjectionMode.Mirror -> Res.string.projection_hero_mirror
            ProjectionMode.CarLink -> Res.string.projection_hero_car_link
            ProjectionMode.Navigation -> Res.string.projection_hero_navigation
        },
    )
    val status = when (phase) {
        ProjectionPhase.Idle -> stringResource(Res.string.projection_hero_idle)
        ProjectionPhase.Preparing -> stringResource(Res.string.projection_hero_preparing)
        ProjectionPhase.AwaitingPermission -> stringResource(Res.string.projection_hero_permission)
        ProjectionPhase.Connecting, ProjectionPhase.Handshaking -> stringResource(Res.string.projection_hero_connecting)
        ProjectionPhase.SourceStarting -> stringResource(Res.string.projection_hero_source_starting)
        ProjectionPhase.SourceReady -> stringResource(Res.string.projection_hero_source_ready)
        ProjectionPhase.WaitingFirstFrame -> stringResource(Res.string.projection_hero_waiting_frame)
        ProjectionPhase.Streaming -> stringResource(Res.string.projection_hero_streaming)
        ProjectionPhase.Stopping -> stringResource(Res.string.projection_hero_stopping)
        ProjectionPhase.Failed -> stringResource(Res.string.projection_hero_failed)
    }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), cornerRadius = 24.dp) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(48.dp).clip(CircleShape).background(COUITheme.colorScheme.primary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                    Text(if (mode == ProjectionMode.Navigation) "⌁" else "↗", color = COUITheme.colorScheme.primary, fontSize = 25.sp)
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = COUITheme.textStyles.bodyL.copy(fontWeight = FontWeight.SemiBold), color = COUITheme.colorScheme.labelPrimary)
                    Text(status, style = COUITheme.textStyles.bodyS, color = if (phase == ProjectionPhase.Failed) COUITheme.colorScheme.error else COUITheme.colorScheme.labelSecondary)
                }
            }
            if (message.isNotBlank()) Text(message, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val steps = if (mode == ProjectionMode.Mirror) listOf(ProjectionStep.Permission, ProjectionStep.VehicleOutput) else listOf(ProjectionStep.LocalSource, ProjectionStep.VehicleOutput)
                steps.forEachIndexed { index, step ->
                    if (index > 0) Spacer(Modifier.width(4.dp))
                    ProjectionStepPill(step, step in completed)
                }
            }
        }
    }
}

@Composable
private fun RowScope.ProjectionStepPill(step: ProjectionStep, done: Boolean) {
    val label = when (step) {
        ProjectionStep.Permission -> stringResource(Res.string.projection_step_permission)
        ProjectionStep.LocalSource -> stringResource(Res.string.projection_step_source)
        ProjectionStep.VehicleOutput -> stringResource(Res.string.projection_step_output)
    }
    Row(
        Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (done) COUITheme.colorScheme.primary.copy(alpha = 0.14f) else COUITheme.colorScheme.labelTertiary.copy(alpha = 0.08f)).padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (done) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary))
        Text(label, style = COUITheme.textStyles.bodyXS, color = if (done) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary, maxLines = 1)
    }
}

@Composable
private fun ProjectionPreview(
    host: io.github.lswlc33.zeehocoui.platform.ProjectionHostPort,
    snapshotPreviewAvailable: Boolean,
    onOpenViewer: () -> Unit,
) {
    PreferenceCategory(title = stringResource(Res.string.projection_preview_title))
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).clickable(onClick = onOpenViewer),
        cornerRadius = 22.dp,
    ) {
        Box(
            Modifier.fillMaxWidth().padding(12.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)).background(COUITheme.colorScheme.backgroundWithCard),
            contentAlignment = Alignment.Center,
        ) {
            if (snapshotPreviewAvailable) host.Preview(Modifier.fillMaxSize()) else ProjectionMapPreview(Modifier.fillMaxSize())
            Text(
                stringResource(Res.string.projection_preview_open),
                Modifier.align(Alignment.BottomCenter).padding(10.dp).clip(RoundedCornerShape(14.dp)).background(COUITheme.colorScheme.backgroundWithCard.copy(alpha = 0.82f)).padding(horizontal = 12.dp, vertical = 7.dp),
                style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelSecondary,
            )
        }
    }
}

@Composable
private fun ProjectionMapPreview(modifier: Modifier = Modifier) {
    val dark = COUITheme.colorScheme.isDark
    val road = COUITheme.colorScheme.primary.copy(alpha = 0.82f)
    val minor = COUITheme.colorScheme.labelTertiary.copy(alpha = 0.18f)
    val marker = COUITheme.colorScheme.primary
    Box(modifier.background(if (dark) COUITheme.colorScheme.background else COUITheme.colorScheme.backgroundWithCard)) {
        Canvas(Modifier.fillMaxSize()) {
            repeat(8) { index ->
                val y = size.height * (index + 1) / 9f
                drawLine(minor, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y - size.height * .12f), strokeWidth = 2f)
            }
            val path = Path().apply {
                moveTo(size.width * .08f, size.height * .82f)
                cubicTo(size.width * .28f, size.height * .65f, size.width * .36f, size.height * .32f, size.width * .88f, size.height * .18f)
            }
            drawPath(path, road, style = Stroke(width = 7f, cap = StrokeCap.Round))
            drawCircle(marker, 9f, androidx.compose.ui.geometry.Offset(size.width * .36f, size.height * .54f))
        }
        Column(Modifier.align(Alignment.TopStart).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(Res.string.projection_map_next_turn), Modifier.clip(RoundedCornerShape(10.dp)).background(COUITheme.colorScheme.backgroundWithCard.copy(alpha = .92f)).padding(8.dp), color = COUITheme.colorScheme.labelPrimary, style = COUITheme.textStyles.bodyXS)
            Text(stringResource(Res.string.projection_map_remaining), Modifier.clip(RoundedCornerShape(10.dp)).background(COUITheme.colorScheme.backgroundWithCard.copy(alpha = .92f)).padding(8.dp), color = COUITheme.colorScheme.labelSecondary, style = COUITheme.textStyles.bodyXS)
        }
        Column(Modifier.align(Alignment.TopEnd).padding(10.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(Res.string.projection_map_speed), Modifier.clip(RoundedCornerShape(10.dp)).background(COUITheme.colorScheme.backgroundWithCard.copy(alpha = .92f)).padding(8.dp), color = COUITheme.colorScheme.labelPrimary, style = COUITheme.textStyles.bodyXS)
            Text("N  ·  320°", Modifier.clip(RoundedCornerShape(10.dp)).background(COUITheme.colorScheme.backgroundWithCard.copy(alpha = .92f)).padding(8.dp), color = COUITheme.colorScheme.labelSecondary, style = COUITheme.textStyles.bodyXS)
        }
    }
}

@Composable
private fun ProjectionLogCard(logs: List<ProjectionLogEntry>, onCopy: () -> Unit) {
    PreferenceCategory(title = stringResource(Res.string.projection_logs_title))
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), cornerRadius = 18.dp) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.projection_logs_title), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                BasicComponent(title = stringResource(Res.string.projection_copy_logs), onClick = onCopy)
            }
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(COUITheme.colorScheme.labelTertiary.copy(alpha = .08f)).padding(11.dp)) {
                if (logs.isEmpty()) Text(stringResource(Res.string.projection_logs_empty), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
                else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    logs.takeLast(20).forEach { log ->
                        Text(log.format(), style = COUITheme.textStyles.bodyXS.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp), color = COUITheme.colorScheme.labelPrimary.copy(alpha = .88f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectionLandscapeViewer(
    request: ProjectionRequest,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val host = LocalProjectionHostPort.current
    LaunchedEffect(request.requestId) { host.enterLandscapeViewer() }
    CouiPage(
        title = stringResource(Res.string.projection_landscape_title),
        onBack = {
            host.exitLandscapeViewer()
            onClose()
        },
        modifier = modifier,
        actions = {
            IconButton(onClick = {
                host.exitLandscapeViewer()
                onClose()
            }) { Icon(COUIIcons.Close, stringResource(Res.string.projection_landscape_close)) }
        },
        content = {
            item("landscape-map") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp), cornerRadius = 18.dp) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp))) {
                        host.LandscapeViewer(Modifier.fillMaxSize())
                        ProjectionMapPreview(Modifier.fillMaxSize())
                        Row(Modifier.align(Alignment.BottomEnd).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IconButton(onClick = {}, material = true) { Text("−", fontSize = 24.sp) }
                            IconButton(onClick = {}, material = true) { Text("+", fontSize = 24.sp) }
                            IconButton(onClick = {}, material = true) { Text("◎", fontSize = 21.sp) }
                        }
                    }
                }
            }
        },
    )
}
