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
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import io.github.lswlc33.zeehocoui.platform.LocalProjectionHostPort
import io.github.lswlc33.zeehocoui.platform.ProjectionCapability
import io.github.lswlc33.zeehocoui.platform.startAmapOneTap
import io.github.lswlc33.zeehocoui.projection.AmapAccess
import io.github.lswlc33.zeehocoui.projection.ProjectionLinkHost
import io.github.lswlc33.zeehocoui.projection.ProjectionPhase
import io.github.lswlc33.zeehocoui.projection.amapProtocol
import io.github.lswlc33.zeehocoui.projection.protocolHosts
import io.github.lswlc33.zeehocoui.projection.isAmapProtocol
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionLogEntry
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import io.github.lswlc33.zeehocoui.projection.ProjectionStep
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.projection_action_failed
import io.github.lswlc33.zeehocoui.resources.projection_amap_access
import io.github.lswlc33.zeehocoui.resources.projection_amap_shizuku
import io.github.lswlc33.zeehocoui.resources.projection_amap_root
import io.github.lswlc33.zeehocoui.resources.projection_amap_start
import io.github.lswlc33.zeehocoui.resources.projection_amap_send
import io.github.lswlc33.zeehocoui.resources.projection_amap_link_lost
import io.github.lswlc33.zeehocoui.resources.projection_amap_output_failed
import io.github.lswlc33.zeehocoui.resources.projection_amap_disconnected
import io.github.lswlc33.zeehocoui.resources.projection_car_link_title
import io.github.lswlc33.zeehocoui.resources.projection_connection_category
import io.github.lswlc33.zeehocoui.resources.projection_copy_logs
import io.github.lswlc33.zeehocoui.resources.projection_hero_car_link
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
import io.github.lswlc33.zeehocoui.resources.projection_landscape_close
import io.github.lswlc33.zeehocoui.resources.projection_landscape_title
import io.github.lswlc33.zeehocoui.resources.projection_logs_copied
import io.github.lswlc33.zeehocoui.resources.projection_logs_empty
import io.github.lswlc33.zeehocoui.resources.projection_logs_title
import io.github.lswlc33.zeehocoui.resources.projection_mirror_title
import io.github.lswlc33.zeehocoui.resources.projection_one_tap
import io.github.lswlc33.zeehocoui.resources.projection_preview_empty
import io.github.lswlc33.zeehocoui.resources.projection_preview_open
import io.github.lswlc33.zeehocoui.resources.projection_preview_local
import io.github.lswlc33.zeehocoui.resources.projection_prepare_picker
import io.github.lswlc33.zeehocoui.resources.projection_output_picker
import io.github.lswlc33.zeehocoui.resources.projection_output_listening
import io.github.lswlc33.zeehocoui.resources.projection_output_pulled
import io.github.lswlc33.zeehocoui.resources.projection_output_sending
import io.github.lswlc33.zeehocoui.resources.projection_output_sent
import io.github.lswlc33.zeehocoui.resources.projection_output_stopped
import io.github.lswlc33.zeehocoui.resources.projection_output_wifi_missing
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
import io.github.lswlc33.zeehocoui.platform.PREVIEW_CORNER_RADIUS
import io.github.lswlc33.zeehocoui.resources.projection_logs_collapse
import io.github.lswlc33.zeehocoui.resources.projection_logs_expand
import io.github.lswlc33.zeehocoui.resources.proj_log_page_open
import io.github.lswlc33.zeehocoui.resources.proj_log_position_ready
import io.github.lswlc33.zeehocoui.resources.proj_log_position_missing
import io.github.lswlc33.zeehocoui.resources.proj_log_city_ready
import io.github.lswlc33.zeehocoui.resources.proj_log_city_failed
import io.github.lswlc33.zeehocoui.resources.proj_log_nearby_ready
import io.github.lswlc33.zeehocoui.resources.proj_log_nearby_failed
import io.github.lswlc33.zeehocoui.resources.proj_log_search_data
import io.github.lswlc33.zeehocoui.resources.proj_log_search_start
import io.github.lswlc33.zeehocoui.resources.proj_log_search_ready
import io.github.lswlc33.zeehocoui.resources.proj_log_search_failed
import io.github.lswlc33.zeehocoui.resources.proj_log_destination_selected
import io.github.lswlc33.zeehocoui.resources.proj_log_destination_cleared
import io.github.lswlc33.zeehocoui.resources.proj_nav_rerouting
import io.github.lswlc33.zeehocoui.resources.proj_nav_reroute_failed
import io.github.lswlc33.zeehocoui.resources.proj_log_route_start
import io.github.lswlc33.zeehocoui.resources.proj_log_route_mode
import io.github.lswlc33.zeehocoui.resources.proj_log_route_ready
import io.github.lswlc33.zeehocoui.resources.proj_log_route_failed
import io.github.lswlc33.zeehocoui.resources.proj_log_traffic_ready
import io.github.lswlc33.zeehocoui.resources.proj_log_traffic_failed
import io.github.lswlc33.zeehocoui.resources.proj_log_start_missing
import io.github.lswlc33.zeehocoui.resources.proj_log_start_blocked
import io.github.lswlc33.zeehocoui.resources.proj_log_start_requested
import io.github.lswlc33.zeehocoui.resources.proj_log_start_started
import io.github.lswlc33.zeehocoui.resources.proj_log_start_rejected
import io.github.lswlc33.zeehocoui.resources.proj_log_connect_requested
import io.github.lswlc33.zeehocoui.resources.proj_log_connect_ready
import io.github.lswlc33.zeehocoui.resources.proj_log_connect_failed
import io.github.lswlc33.zeehocoui.resources.proj_log_stop_requested
import io.github.lswlc33.zeehocoui.resources.proj_log_stop_stopped
import io.github.lswlc33.zeehocoui.resources.proj_log_stop_rejected
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbar
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbarItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ScreenMirroring
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.Copy
import io.github.suqi8.coui.kmp.icon.extended.Send
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** A stop must interrupt the pending start, including the wait for Wi-Fi or a preview. */
internal class ProjectionActions(private val scope: CoroutineScope) {
    private var startJob by mutableStateOf<Job?>(null)
    var stopping by mutableStateOf(false)
        private set
    val busy: Boolean get() = startJob != null || stopping

    fun start(block: suspend () -> Unit) {
        if (busy) return
        val job = scope.launch { block() }
        startJob = job
        job.invokeOnCompletion { startJob = null }
    }

    fun stop(block: suspend () -> Unit) {
        if (stopping) return
        stopping = true
        scope.launch {
            try {
                startJob?.cancelAndJoin()
                block()
            } finally {
                stopping = false
            }
        }
    }
}

@Composable
internal fun supportsAmapProjection(): Boolean {
    val capabilities = LocalAppHostCapabilities.current
    return capabilities.androidSystem && capabilities.androidProjection &&
        ProjectionCapability.CarLink in LocalProjectionHostPort.current.capabilities
}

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
    val stopFailed = stringResource(Res.string.proj_log_stop_rejected)
    var viewer by rememberSaveable(mode) { mutableStateOf(false) }
    val identity = state.historyIdentity()
    val actions = remember(mode, identity) { ProjectionActions(scope) }
    val actionRunning = actions.busy
    var actualPreviewFrame by remember(mode, identity) { mutableStateOf(false) }
    val requestId = "projection-${mode.name.lowercase()}"
    val pageSnapshot = snapshot.request?.takeIf { it.requestId == requestId && it.identity == identity }?.let { snapshot }
    val usePicker = mode == ProjectionMode.Mirror && media.usesSystemScreenCastPicker
    val iosOutput = usePicker || mode == ProjectionMode.CarLink && ProjectionCapability.CarPlay in host.capabilities
    val castMirror = usePicker && identity != null && (snapshot.request == null || pageSnapshot != null)
    val castPreviewReady = castMirror && mediaSnapshot.cast.text("previewReady") == "true"
    val castSessionActive = castMirror && mediaSnapshot.cast.text("sessionActive") == "true"
    val catalog = remember(mediaSnapshot, host) { host.catalog() }
    var settings by remember(mediaSnapshot, host) { mutableStateOf(host.settings()) }
    val supportsAmap = mode == ProjectionMode.CarLink && supportsAmapProjection()
    val autoLabel = stringResource(Res.string.projection_protocol_auto)
    val protocolHosts = remember(catalog, supportsAmap, autoLabel) { catalog.protocolHosts(supportsAmap, autoLabel) }
    val amapSession = pageSnapshot?.request?.amapProtocol
    val selectedProtocol = amapSession
        ?: settings.protocol.takeIf { value -> protocolHosts.any { it.id == value } }
        ?: protocolHosts.firstOrNull()?.id
        ?: "AUTO"
    val amap = selectedProtocol.isAmapProtocol
    val amapAllowed = supportsAmap && identity != null
    val amapPreview = amapAllowed && amapSession != null && pageSnapshot?.previewAvailable == true &&
        mediaSnapshot.carLife.text("amapProtocol") == amapSession && mediaSnapshot.carLife.text("carLifeRunning") == "true"
    val previewReady = if (usePicker) castPreviewReady else pageSnapshot?.previewAvailable == true
    val frameReady = if (iosOutput) previewReady else pageSnapshot?.firstFrame == true || actualPreviewFrame || amapPreview
    val failed = pageSnapshot?.phase == ProjectionPhase.Failed
    val nativeSource = identity != null && when (mode) {
        ProjectionMode.Mirror -> mediaSnapshot.carLife.text("localScreenRunning") == "true"
        ProjectionMode.CarLink -> mediaSnapshot.carLife.text("carLifeRunning") == "true" ||
            mediaSnapshot.carLife.text("amapProtocol").isNotEmpty()
        ProjectionMode.Navigation -> false
    }
    val stopAvailable = pageSnapshot?.active == true || amapSession != null || nativeSource
    val amapStart = amapAllowed && !amapPreview && (amapSession == null || failed)
    val amapOutput = amapPreview && (pageSnapshot?.phase == ProjectionPhase.SourceReady || failed)
    val request = remember(mode, identity, settings, selectedProtocol) {
        ProjectionRequest(
            mode = mode,
            content = when (mode) {
                ProjectionMode.Mirror -> ProjectionContent.FullScreenMirror
                ProjectionMode.CarLink -> ProjectionContent.LocalCarLink(selectedProtocol, settings.amapAccess)
                ProjectionMode.Navigation -> ProjectionContent.NavigationMap(settings.mapKind)
            },
            settings = settings.copy(protocol = selectedProtocol),
            identity = identity,
            requestId = requestId,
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

    LaunchedEffect(identity, mode, iosOutput) {
        if (identity == null) return@LaunchedEffect
        runCatching { media.project(identity, "status") }
        if (iosOutput) {
            while (true) {
                delay(500)
                runCatching { media.project(identity, "status") }
            }
        }
    }

    fun runAction(block: suspend () -> Boolean) {
        actions.start {
            val ok = block()
            if (!ok && !amap && !(iosOutput && host.snapshot.value.active)) {
                val message = host.snapshot.value.message
                scope.launch { snackbar.showSnackbar(if (iosOutput) actionFailed else message.ifBlank { actionFailed }) }
            }
        }
    }

    suspend fun prepareRequest(): Boolean {
        val current = host.snapshot.value
        if (current.active && current.request?.let { it.requestId != request.requestId || it.identity != identity } == true) return host.stop()
        return true
    }

    if (viewer && amap && !amapPreview) LaunchedEffect(Unit) { viewer = false }
    if (viewer && (!amap || amapPreview)) {
        if (amap) {
            val registerBack = LocalRideBackHandler.current
            DisposableEffect(registerBack) {
                registerBack { viewer = false }
                onDispose { registerBack(null) }
            }
        }
        DisposableEffect(historyHost) {
            historyHost?.setProjectionFullscreen(true, "landscape")
            onDispose { historyHost?.setProjectionFullscreen(false) }
        }
        Box(Modifier.fillMaxSize().background(COUITheme.colorScheme.background)) {
            if (frameReady || iosOutput && pageSnapshot?.sourceReady == true) {
                host.Preview(Modifier.fillMaxSize())
            }
            IconButton(
                onClick = { viewer = false },
                material = true,
                modifier = Modifier.align(Alignment.TopEnd).padding(16.dp),
            ) { Icon(COUIIcons.Close, stringResource(Res.string.projection_landscape_close)) }
        }
        return
    }

    fun stopProjection(leave: Boolean = false) {
        actions.stop {
            val current = host.snapshot.value.request
            val stopped = when {
                current?.requestId == requestId && current.identity == identity -> host.stop()
                nativeSource -> media.project(identity, "stop")
                else -> true
            }
            if (!stopped) scope.launch { snackbar.showSnackbar(stopFailed) }
            if (stopped && leave) onBack()
        }
    }

    CouiPage(
        title = title,
        onBack = { if (mode == ProjectionMode.Mirror && (stopAvailable || actionRunning)) stopProjection(leave = true) else onBack() },
        modifier = modifier,
        wide = isWideWindow(),
        snackbarHostState = snackbar,
        floatingToolbarScrim = true,
        floatingToolbar = {
            FloatingEditToolbar(visible = true, materialEffect = true, defaultWindowInsetsPadding = false) {
                    FloatingEditToolbarItem(
                        onClick = onOpenSettings,
                        icon = COUIIcons.Settings,
                        label = stringResource(Res.string.projection_settings),
                    )
                    if (!stopAvailable || amap && (amapStart || amapOutput)) {
                        FloatingEditToolbarItem(
                            onClick = {
                                runAction {
                                    if (!prepareRequest()) return@runAction false
                                    if (amap) host.startAmapOneTap(request) else host.start(request)
                                }
                            },
                            icon = COUIIcons.Send,
                            label = stringResource(if (usePicker) Res.string.projection_prepare_picker else Res.string.projection_one_tap),
                            enabled = host.capabilities.isNotEmpty() && !actionRunning && (!amap || amapAllowed),
                        )
                    }
                    if (stopAvailable) {
                        FloatingEditToolbarItem(
                            onClick = { stopProjection() },
                            icon = COUIIcons.Close,
                            label = stringResource(Res.string.projection_stop),
                            enabled = !actions.stopping && pageSnapshot?.phase != ProjectionPhase.Stopping,
                        )
                    }
                }
        },
        content = {
            item("projection-preview") {
                ProjectionPreviewCard(
                    localPreview = iosOutput || amap,
                    interactive = amap,
                    aspectRatio = if (!amap) 16f / 9f else {
                        val engine = mediaSnapshot.carLife
                        engine.text("amapAspectRatio").toFloatOrNull()?.takeIf {
                            engine.text("amapProtocol") == amapSession || engine.text("model") == settings.targetModel
                        } ?: (settings.targetWidth.toFloat() / settings.targetHeight)
                    },
                    previewAvailable = if (amap) amapPreview else previewReady || castSessionActive || castPreviewReady ||
                        iosOutput && pageSnapshot?.sourceReady == true,
                    frameReady = frameReady,
                    onOpenViewer = { if (frameReady) viewer = true },
                    preview = { modifier -> host.PreviewWithFrameState(modifier) { actualPreviewFrame = it } },
                )
            }
            item("projection-controls") {
                when (mode) {
                    ProjectionMode.Mirror -> MirrorControls(
                        host = host,
                        media = media,
                        pickerPrepared = pageSnapshot?.active == true,
                        actionRunning = actionRunning,
                        onRequestPermission = { runAction { if (prepareRequest()) host.requestScreenCapturePermission(request) else false } },
                        onStart = { runAction { if (prepareRequest()) host.start(request) else false } },
                    )
                    ProjectionMode.CarLink -> CarLinkControls(
                        host = host,
                        protocolHosts = protocolHosts,
                        selectedProtocol = selectedProtocol,
                        amapAccess = settings.amapAccess,
                        accessEnabled = !actionRunning && amapStart && !nativeSource,
                        onAccess = { access ->
                            settings = host.settings().copy(amapAccess = access)
                            host.saveSettings(settings)
                        },
                        onProtocol = { index ->
                            settings = host.settings().copy(protocol = protocolHosts[index].id)
                            host.saveSettings(settings)
                        },
                        protocolEnabled = !supportsAmap || !actionRunning && !stopAvailable,
                        sourceEnabled = !actionRunning && (!amap || amapStart),
                        outputEnabled = !actionRunning && (!amap || amapOutput),
                        onStartLocalSource = { runAction { if (prepareRequest()) host.startLocalSource(request) else false } },
                        onStart = { runAction { if (prepareRequest()) host.start(request) else false } },
                    )
                    ProjectionMode.Navigation -> Unit
                }
            }
            item("projection-logs") {
                ProjectionLogCard(
                    lines = pageSnapshot?.logs.orEmpty().map { it.format() },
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
    pickerPrepared: Boolean,
    actionRunning: Boolean,
    onRequestPermission: () -> Unit,
    onStart: () -> Unit,
) {
    // iOS grants screen capture through the system ReplayKit broadcast picker, which must be
    // embedded so the user can tap it; Android asks via the system consent dialog instead.
    if (media.usesSystemScreenCastPicker) {
        if (!pickerPrepared) {
            ProjectionStepCard(
                category = stringResource(Res.string.projection_step_permission),
                title = stringResource(Res.string.projection_prepare_picker),
                enabled = ProjectionCapability.ScreenCapture in host.capabilities && !actionRunning,
                onClick = onRequestPermission,
            )
            return
        }
        PreferenceCategory(title = stringResource(Res.string.projection_step_permission))
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            media.ScreenCastPicker(Modifier.fillMaxWidth().height(56.dp))
        }
        return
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
    protocolHosts: List<ProjectionLinkHost>,
    selectedProtocol: String,
    amapAccess: AmapAccess,
    accessEnabled: Boolean,
    onAccess: (AmapAccess) -> Unit,
    onProtocol: (Int) -> Unit,
    protocolEnabled: Boolean,
    sourceEnabled: Boolean,
    outputEnabled: Boolean,
    onStartLocalSource: () -> Unit,
    onStart: () -> Unit,
) {
    val amap = selectedProtocol.isAmapProtocol
    PreferenceCategory(title = stringResource(Res.string.projection_connection_category))
    RowsCard {
        item {
            if (protocolHosts.isEmpty()) {
                BasicComponent(title = stringResource(Res.string.projection_protocol_unavailable), enabled = false)
            } else CouiOverlayLifetime {
                OverlayDropdownPreference(
                    title = stringResource(Res.string.projection_protocol),
                    items = protocolHosts.map { it.title },
                    selectedIndex = protocolHosts.indexOfFirst { it.id == selectedProtocol }.coerceAtLeast(0),
                    enabled = protocolEnabled,
                    onSelectedIndexChange = onProtocol,
                )
            }
        }
        if (amap) item { AmapAccessPreference(amapAccess, accessEnabled, onAccess) }
    }
    ProjectionStepCard(
        category = stringResource(Res.string.projection_step_source),
        title = stringResource(if (amap) Res.string.projection_amap_start else Res.string.projection_start_source),
        enabled = ProjectionCapability.CarLink in host.capabilities && sourceEnabled,
        onClick = onStartLocalSource,
    )
    ProjectionStepCard(
        category = stringResource(Res.string.projection_step_output),
        title = stringResource(if (amap) Res.string.projection_amap_send else Res.string.projection_start_output),
        enabled = ProjectionCapability.CarLink in host.capabilities && outputEnabled,
        onClick = onStart,
    )
}

@Composable
internal fun AmapAccessPreference(access: AmapAccess, enabled: Boolean, onAccess: (AmapAccess) -> Unit) {
    CouiOverlayLifetime {
        OverlayDropdownPreference(
            title = stringResource(Res.string.projection_amap_access),
            items = listOf(stringResource(Res.string.projection_amap_shizuku), stringResource(Res.string.projection_amap_root)),
            selectedIndex = access.ordinal,
            enabled = enabled,
            onSelectedIndexChange = { onAccess(AmapAccess.entries[it]) },
        )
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
private fun ProjectionPreviewCard(
    localPreview: Boolean,
    interactive: Boolean,
    aspectRatio: Float,
    previewAvailable: Boolean,
    frameReady: Boolean,
    onOpenViewer: () -> Unit,
    preview: @Composable (Modifier) -> Unit,
) {
    PreferenceCategory(title = stringResource(if (localPreview) Res.string.projection_preview_local else Res.string.projection_preview_title))
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)
            .then(if (interactive) Modifier else Modifier.clickable(onClick = onOpenViewer)),
        cornerRadius = PREVIEW_CORNER_RADIUS,
    ) {
        // 占位与画面共用同一个圆角容器：未出帧时显示占位，出帧后在原位被画面替换，圆角不变。
        Box(
            Modifier.fillMaxWidth().aspectRatio(aspectRatio).clip(RoundedCornerShape(PREVIEW_CORNER_RADIUS))
                .background(COUITheme.colorScheme.labelPrimary.copy(alpha = 0.05f)),
            contentAlignment = Alignment.Center,
        ) {
            if (previewAvailable) preview(Modifier.fillMaxSize())
            // 画面到达前 Surface 还是黑的，用占位盖住，避免出现黑块。
            if (!previewAvailable || !frameReady) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(COUIIcons.ScreenMirroring, contentDescription = null, modifier = Modifier.size(36.dp), tint = COUITheme.colorScheme.labelTertiary)
                    Text(stringResource(Res.string.projection_preview_empty), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                }
            }
        }
    }
    if (interactive && previewAvailable) {
        RowsCard {
            item { BasicComponent(title = stringResource(Res.string.projection_preview_open), onClick = onOpenViewer) }
        }
    }
}

@Composable
internal fun ProjectionLogCard(lines: List<String>, onCopy: () -> Unit, modifier: Modifier = Modifier) {
    // 行格式 "yyyy-MM-dd HH:mm:ss.SSS 事件 · 结果"；默认只露出最近几条，避免把页面撑长。
    var expanded by rememberSaveable(lines.isEmpty()) { mutableStateOf(false) }
    val shown = if (expanded) lines.takeLast(12) else lines.takeLast(4)
    PreferenceCategory(title = stringResource(Res.string.projection_logs_title))
    RowsCard(modifier) {
        if (lines.isEmpty()) item { BasicComponent(title = stringResource(Res.string.projection_logs_empty)) }
        shown.forEach { line ->
            item {
                val time = line.take(23).takeIf { it.length == 23 && it[4] == '-' && it[13] == ':' }
                BasicComponent(
                    title = projectionLogText(line, time),
                    endActions = {
                        Text(time?.substring(5) ?: "", style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
                    },
                )
            }
        }
        if (lines.size > 4) item {
            BasicComponent(
                title = stringResource(if (expanded) Res.string.projection_logs_collapse else Res.string.projection_logs_expand, lines.size),
                onClick = { expanded = !expanded },
            )
        }
        item {
            BasicComponent(
                title = stringResource(Res.string.projection_copy_logs),
                onClick = onCopy,
                enabled = lines.isNotEmpty(),
                endActions = { Icon(COUIIcons.Copy, contentDescription = null, modifier = Modifier.size(20.dp), tint = COUITheme.colorScheme.labelSecondary) },
            )
        }
    }
}

/** 页面自己打的事件码翻成用户能读懂的文案；引擎原生日志本来就是整句，原样显示。 */
@Composable
private fun projectionLogText(line: String, time: String?): String {
    val body = if (time == null) line else line.drop(23).trim()
    val key = when (body) {
        "amap · disconnected" -> Res.string.projection_amap_disconnected
        "amap · link-lost" -> Res.string.projection_amap_link_lost
        "amap · output-failed" -> Res.string.projection_amap_output_failed
        "output · preparing" -> Res.string.projection_hero_preparing
        "output · picker" -> Res.string.projection_output_picker
        "output · source-starting" -> Res.string.projection_hero_source_starting
        "output · source-ready" -> Res.string.projection_hero_source_ready
        "output · listening" -> Res.string.projection_output_listening
        "output · pulled" -> Res.string.projection_output_pulled
        "output · sending" -> Res.string.projection_output_sending
        "output · sent" -> Res.string.projection_output_sent
        "output · stopped" -> Res.string.projection_output_stopped
        "output · failed" -> Res.string.projection_hero_failed
        "output · wifi-missing" -> Res.string.projection_output_wifi_missing
        "page-open · opened" -> Res.string.proj_log_page_open
        "device-position · ready" -> Res.string.proj_log_position_ready
        "device-position · missing" -> Res.string.proj_log_position_missing
        "city-result · ready" -> Res.string.proj_log_city_ready
        "city-result · failed" -> Res.string.proj_log_city_failed
        "nearby-result · ready" -> Res.string.proj_log_nearby_ready
        "nearby-result · failed" -> Res.string.proj_log_nearby_failed
        "search-blocked · data-missing" -> Res.string.proj_log_search_data
        "search-start · requested" -> Res.string.proj_log_search_start
        "search-result · ready" -> Res.string.proj_log_search_ready
        "search-result · failed" -> Res.string.proj_log_search_failed
        "destination · selected" -> Res.string.proj_log_destination_selected
        "destination · cleared" -> Res.string.proj_log_destination_cleared
        "reroute · requested" -> Res.string.proj_nav_rerouting
        "reroute · ready" -> Res.string.proj_log_route_ready
        "reroute · failed" -> Res.string.proj_nav_reroute_failed
        "route-start · requested" -> Res.string.proj_log_route_start
        "route-mode · fallback" -> Res.string.proj_log_route_mode
        "route-result · ready" -> Res.string.proj_log_route_ready
        "route-result · failed" -> Res.string.proj_log_route_failed
        "traffic-result · ready" -> Res.string.proj_log_traffic_ready
        "traffic-result · failed" -> Res.string.proj_log_traffic_failed
        "cast-start · route-missing" -> Res.string.proj_log_start_missing
        "cast-start · blocked" -> Res.string.proj_log_start_blocked
        "cast-start · requested" -> Res.string.proj_log_start_requested
        "cast-start · started" -> Res.string.proj_log_start_started
        "cast-start · rejected" -> Res.string.proj_log_start_rejected
        "cast-connect · requested" -> Res.string.proj_log_connect_requested
        "cast-connect · ready" -> Res.string.proj_log_connect_ready
        "cast-connect · failed" -> Res.string.proj_log_connect_failed
        "cast-stop · requested" -> Res.string.proj_log_stop_requested
        "cast-stop · stopped" -> Res.string.proj_log_stop_stopped
        "cast-stop · rejected" -> Res.string.proj_log_stop_rejected
        else -> return body
    }
    return stringResource(key)
}
