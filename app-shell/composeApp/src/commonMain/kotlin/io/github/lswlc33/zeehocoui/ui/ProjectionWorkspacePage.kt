package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import io.github.lswlc33.zeehocoui.platform.LocalProjectionHostPort
import io.github.lswlc33.zeehocoui.platform.ProjectionCapability
import io.github.lswlc33.zeehocoui.projection.ProjectionCatalog
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionLogEntry
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionPhase
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import io.github.lswlc33.zeehocoui.projection.ProjectionStep
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.projection_action_failed
import io.github.lswlc33.zeehocoui.resources.projection_car_link_title
import io.github.lswlc33.zeehocoui.resources.projection_connection_category
import io.github.lswlc33.zeehocoui.resources.projection_copy_logs
import io.github.lswlc33.zeehocoui.resources.projection_hero_car_link
import io.github.lswlc33.zeehocoui.resources.projection_hero_connecting
import io.github.lswlc33.zeehocoui.resources.projection_hero_failed
import io.github.lswlc33.zeehocoui.resources.projection_hero_idle
import io.github.lswlc33.zeehocoui.resources.projection_hero_mirror
import io.github.lswlc33.zeehocoui.resources.projection_hero_navigation
import io.github.lswlc33.zeehocoui.resources.projection_navigation_title
import io.github.lswlc33.zeehocoui.resources.projection_hero_permission
import io.github.lswlc33.zeehocoui.resources.projection_hero_preparing
import io.github.lswlc33.zeehocoui.resources.projection_hero_source_ready
import io.github.lswlc33.zeehocoui.resources.projection_hero_source_starting
import io.github.lswlc33.zeehocoui.resources.projection_hero_stopping
import io.github.lswlc33.zeehocoui.resources.projection_hero_streaming
import io.github.lswlc33.zeehocoui.resources.projection_hero_waiting_frame
import io.github.lswlc33.zeehocoui.resources.projection_landscape_close
import io.github.lswlc33.zeehocoui.resources.projection_landscape_title
import io.github.lswlc33.zeehocoui.resources.projection_logs_copied
import io.github.lswlc33.zeehocoui.resources.projection_logs_empty
import io.github.lswlc33.zeehocoui.resources.projection_logs_title
import io.github.lswlc33.zeehocoui.resources.projection_mirror_title
import io.github.lswlc33.zeehocoui.resources.projection_one_tap
import io.github.lswlc33.zeehocoui.resources.projection_preview_empty
import io.github.lswlc33.zeehocoui.resources.projection_preview_open
import io.github.lswlc33.zeehocoui.resources.projection_preview_title
import io.github.lswlc33.zeehocoui.resources.projection_protocol
import io.github.lswlc33.zeehocoui.resources.projection_protocol_auto
import io.github.lswlc33.zeehocoui.resources.projection_protocol_unavailable
import io.github.lswlc33.zeehocoui.resources.projection_request_permission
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
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.Copy
import io.github.suqi8.coui.kmp.icon.extended.Send
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * Unified projection workspace for the whole-phone mirror and the local car link.
 * The navigation workspace is [ProjectionNavigationPage], which owns the map preview.
 */
@Composable
internal fun ProjectionWorkspacePage(
    mode: ProjectionMode,
    state: AppState,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val host = LocalProjectionHostPort.current
    val media = LocalMediaHostPort.current
    val mediaSnapshot by media.snapshot.collectAsState()
    val snapshot by host.snapshot.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val historyHost = LocalHistoryHostPort.current
    val copiedText = stringResource(Res.string.projection_logs_copied)
    val actionFailed = stringResource(Res.string.projection_action_failed)
    var actionRunning by remember { mutableStateOf(false) }
    var viewer by rememberSaveable(mode) { mutableStateOf(false) }
    var protocolIndex by rememberSaveable(mode) { mutableStateOf(-1) }
    val identity = state.historyIdentity()
    val catalog = remember(mediaSnapshot, host) { host.catalog() }
    val settings = remember(mediaSnapshot, host) { host.settings() }
    val protocolHosts = remember(catalog) {
        catalog.linkHosts.filter { it.installed }.ifEmpty { catalog.linkHosts }
    }
    val selectedProtocol = protocolIndex
        .takeIf { it in protocolHosts.indices }
        ?.let { protocolHosts[it].id }
        ?: settings.protocol.takeIf { value -> protocolHosts.any { it.id == value } }
        ?: protocolHosts.firstOrNull()?.id
        ?: "AUTO"
    val request = remember(mode, identity, settings, selectedProtocol) {
        ProjectionRequest(
            mode = mode,
            content = when (mode) {
                ProjectionMode.Mirror -> ProjectionContent.FullScreenMirror
                ProjectionMode.CarLink -> ProjectionContent.LocalCarLink(selectedProtocol)
                ProjectionMode.Navigation -> ProjectionContent.NavigationMap(settings.mapKind)
            },
            settings = settings.copy(protocol = selectedProtocol),
            identity = identity,
            requestId = "projection-${mode.name.lowercase()}",
        )
    }
    val title = stringResource(
        when (mode) {
            ProjectionMode.Mirror -> Res.string.projection_mirror_title
            ProjectionMode.CarLink -> Res.string.projection_car_link_title
            // Navigation has its own workspace page; this page is never reached for it.
            ProjectionMode.Navigation -> Res.string.projection_navigation_title
        },
    )

    LaunchedEffect(identity) {
        if (identity != null) runCatching { media.project(identity, "status") }
    }

    fun runAction(block: suspend () -> Boolean) {
        if (actionRunning) return
        actionRunning = true
        scope.launch {
            val ok = try {
                block()
            } finally {
                actionRunning = false
            }
            if (!ok) {
                val message = host.snapshot.value.message
                snackbar.showSnackbar(message.ifBlank { actionFailed })
            }
        }
    }

    suspend fun prepareRequest(): Boolean {
        val current = host.snapshot.value
        if (current.active && current.request?.requestId != request.requestId) return host.stop()
        return true
    }

    if (viewer) {
        DisposableEffect(historyHost) {
            historyHost?.setProjectionFullscreen(true, "landscape")
            onDispose { historyHost?.setProjectionFullscreen(false) }
        }
        Box(Modifier.fillMaxSize().background(COUITheme.colorScheme.background)) {
            host.Preview(Modifier.fillMaxSize())
            IconButton(
                onClick = { viewer = false },
                material = true,
                modifier = Modifier.align(Alignment.TopEnd).padding(16.dp),
            ) { Icon(COUIIcons.Close, stringResource(Res.string.projection_landscape_close)) }
        }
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
                            runAction {
                                if (host.snapshot.value.active) host.stop()
                                else if (prepareRequest()) host.start(request)
                                else false
                            }
                        },
                        icon = COUIIcons.Send,
                        label = stringResource(if (snapshot.active) Res.string.projection_stop else Res.string.projection_one_tap),
                        enabled = host.capabilities.isNotEmpty() && !actionRunning,
                    )
                }
            }
        },
        content = {
            item("projection-hero") {
                ProjectionHeroCard(mode, snapshot.phase, snapshot.message, snapshot.completedSteps)
            }
            item("projection-preview") {
                ProjectionPreviewCard(
                    mode = mode,
                    previewAvailable = snapshot.previewAvailable,
                    onOpenViewer = { viewer = true },
                    preview = { modifier -> host.Preview(modifier) },
                )
            }
            item("projection-controls") {
                when (mode) {
                    ProjectionMode.Mirror -> MirrorControls(
                        host = host,
                        media = media,
                        actionRunning = actionRunning,
                        onRequestPermission = { runAction { if (prepareRequest()) host.requestScreenCapturePermission(request) else false } },
                        onStart = { runAction { if (prepareRequest()) host.start(request) else false } },
                    )
                    ProjectionMode.CarLink -> CarLinkControls(
                        host = host,
                        catalog = catalog,
                        protocolHosts = protocolHosts,
                        selectedProtocol = selectedProtocol,
                        onProtocol = { index ->
                            protocolIndex = index
                            val next = protocolHosts.getOrNull(index)?.id ?: return@CarLinkControls
                            host.saveSettings(host.settings().copy(protocol = next))
                        },
                        actionRunning = actionRunning,
                        onStartLocalSource = { runAction { if (prepareRequest()) host.startLocalSource(request) else false } },
                        onStart = { runAction { if (prepareRequest()) host.start(request) else false } },
                    )
                    ProjectionMode.Navigation -> Unit
                }
            }
            item("projection-logs") {
                ProjectionLogCard(
                    lines = snapshot.logs.map { it.format() },
                    onCopy = {
                        scope.launch {
                            if (host.copyLogsToClipboard()) snackbar.showSnackbar(copiedText)
                        }
                    },
                )
            }
            item("projection-tail") { Spacer(Modifier.height(96.dp)) }
        },
    )
}

@Composable
private fun MirrorControls(
    host: io.github.lswlc33.zeehocoui.platform.ProjectionHostPort,
    media: io.github.lswlc33.zeehocoui.platform.MediaHostPort,
    actionRunning: Boolean,
    onRequestPermission: () -> Unit,
    onStart: () -> Unit,
) {
    // iOS grants screen capture through the system ReplayKit broadcast picker, which must be
    // embedded so the user can tap it; Android asks via the system consent dialog instead.
    if (media.usesSystemScreenCastPicker) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            media.ScreenCastPicker(Modifier.fillMaxWidth().height(56.dp))
        }
    }
    ProjectionStepCard(
        category = stringResource(Res.string.projection_step_permission),
        title = stringResource(Res.string.projection_request_permission),
        enabled = ProjectionCapability.ScreenCapture in host.capabilities && !actionRunning,
        onClick = onRequestPermission,
    )
    ProjectionStepCard(
        category = stringResource(Res.string.projection_step_output),
        title = stringResource(Res.string.projection_start_output),
        enabled = ProjectionCapability.ScreenCapture in host.capabilities && !actionRunning,
        onClick = onStart,
    )
}

@Composable
private fun CarLinkControls(
    host: io.github.lswlc33.zeehocoui.platform.ProjectionHostPort,
    catalog: ProjectionCatalog,
    protocolHosts: List<io.github.lswlc33.zeehocoui.projection.ProjectionLinkHost>,
    selectedProtocol: String,
    onProtocol: (Int) -> Unit,
    actionRunning: Boolean,
    onStartLocalSource: () -> Unit,
    onStart: () -> Unit,
) {
    PreferenceCategory(title = stringResource(Res.string.projection_connection_category))
    if (protocolHosts.isEmpty()) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            CardListGroup { item { BasicComponent(title = stringResource(Res.string.projection_protocol_unavailable), enabled = false) } }
        }
    } else {
        val labels = protocolHosts.map { it.title }
        val index = protocolHosts.indexOfFirst { it.id == selectedProtocol }.coerceAtLeast(0)
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            CardListGroup {
                item {
                    OverlayDropdownPreference(
                        title = stringResource(Res.string.projection_protocol),
                        items = labels,
                        selectedIndex = index,
                        onSelectedIndexChange = onProtocol,
                    )
                }
            }
        }
    }
    ProjectionStepCard(
        category = stringResource(Res.string.projection_step_source),
        title = stringResource(Res.string.projection_start_source),
        enabled = ProjectionCapability.CarLink in host.capabilities && !actionRunning,
        onClick = onStartLocalSource,
    )
    ProjectionStepCard(
        category = stringResource(Res.string.projection_step_output),
        title = stringResource(Res.string.projection_start_output),
        enabled = ProjectionCapability.CarLink in host.capabilities && !actionRunning,
        onClick = onStart,
    )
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
private fun ProjectionPreviewCard(
    mode: ProjectionMode,
    previewAvailable: Boolean,
    onOpenViewer: () -> Unit,
    preview: @Composable (Modifier) -> Unit,
) {
    PreferenceCategory(title = stringResource(Res.string.projection_preview_title))
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).clickable(onClick = onOpenViewer),
        cornerRadius = 22.dp,
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(22.dp)).background(COUITheme.colorScheme.backgroundWithCard),
            contentAlignment = Alignment.Center,
        ) {
            if (previewAvailable) {
                preview(Modifier.fillMaxSize())
            } else {
                Text(
                    stringResource(
                        when (mode) {
                            ProjectionMode.Mirror -> Res.string.projection_preview_empty
                            ProjectionMode.CarLink -> Res.string.projection_preview_empty
                            ProjectionMode.Navigation -> Res.string.projection_preview_empty
                        },
                    ),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary,
                )
            }
        }
    }
}

@Composable
internal fun ProjectionLogCard(lines: List<String>, onCopy: () -> Unit, modifier: Modifier = Modifier) {
    PreferenceCategory(title = stringResource(Res.string.projection_logs_title))
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), cornerRadius = 18.dp) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.projection_logs_title), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                IconButton(onClick = onCopy, enabled = lines.isNotEmpty(), modifier = Modifier.size(32.dp)) {
                    Icon(COUIIcons.Copy, stringResource(Res.string.projection_copy_logs))
                }
            }
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(COUITheme.colorScheme.labelTertiary.copy(alpha = .08f)).padding(11.dp)) {
                if (lines.isEmpty()) Text(stringResource(Res.string.projection_logs_empty), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
                else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    lines.takeLast(20).forEach { line ->
                        Text(line, style = COUITheme.textStyles.bodyXS.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp), color = COUITheme.colorScheme.labelPrimary.copy(alpha = .88f))
                    }
                }
            }
        }
    }
}
