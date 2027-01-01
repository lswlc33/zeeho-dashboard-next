package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import io.github.lswlc33.zeehocoui.platform.LocalProjectionHostPort
import io.github.lswlc33.zeehocoui.platform.ProjectionCapability
import io.github.lswlc33.zeehocoui.projection.ProjectionCatalog
import io.github.lswlc33.zeehocoui.projection.ProjectionConnectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionMapKind
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionPhase
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import io.github.lswlc33.zeehocoui.projection.ProjectionWifiState
import io.github.lswlc33.zeehocoui.projection.isAmapProtocol
import io.github.lswlc33.zeehocoui.projection.protocolHosts
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.proj_log_stop_rejected
import io.github.lswlc33.zeehocoui.resources.proj_log_stop_stopped
import io.github.lswlc33.zeehocoui.resources.projection_stop
import io.github.lswlc33.zeehocoui.resources.projection_connection_category
import io.github.lswlc33.zeehocoui.resources.projection_hero_failed
import io.github.lswlc33.zeehocoui.resources.projection_hero_preparing
import io.github.lswlc33.zeehocoui.resources.projection_logs_copied
import io.github.lswlc33.zeehocoui.resources.projection_map_driving
import io.github.lswlc33.zeehocoui.resources.projection_map_electric
import io.github.lswlc33.zeehocoui.resources.projection_map_motorcycle
import io.github.lswlc33.zeehocoui.resources.projection_map_type
import io.github.lswlc33.zeehocoui.resources.projection_map_walking
import io.github.lswlc33.zeehocoui.resources.projection_protocol
import io.github.lswlc33.zeehocoui.resources.projection_protocol_auto
import io.github.lswlc33.zeehocoui.resources.projection_protocol_unavailable
import io.github.lswlc33.zeehocoui.resources.projection_settings
import io.github.lswlc33.zeehocoui.resources.projection_settings_auto_p2p
import io.github.lswlc33.zeehocoui.resources.projection_settings_car_link
import io.github.lswlc33.zeehocoui.resources.projection_settings_check_wifi
import io.github.lswlc33.zeehocoui.resources.projection_settings_connect_mode
import io.github.lswlc33.zeehocoui.resources.projection_settings_connect_now
import io.github.lswlc33.zeehocoui.resources.projection_settings_connection_state
import io.github.lswlc33.zeehocoui.resources.projection_settings_display_full
import io.github.lswlc33.zeehocoui.resources.projection_settings_display_mode
import io.github.lswlc33.zeehocoui.resources.projection_settings_display_original
import io.github.lswlc33.zeehocoui.resources.projection_settings_dynamic_failed
import io.github.lswlc33.zeehocoui.resources.projection_settings_dynamic_running
import io.github.lswlc33.zeehocoui.resources.projection_settings_dynamic_test
import io.github.lswlc33.zeehocoui.resources.projection_settings_dynamic_test_summary
import io.github.lswlc33.zeehocoui.resources.projection_settings_fps
import io.github.lswlc33.zeehocoui.resources.projection_settings_fps_value
import io.github.lswlc33.zeehocoui.resources.projection_settings_hotspot_on
import io.github.lswlc33.zeehocoui.resources.projection_settings_ios_no_p2p
import io.github.lswlc33.zeehocoui.resources.projection_settings_manual_wifi
import io.github.lswlc33.zeehocoui.resources.projection_settings_mirror
import io.github.lswlc33.zeehocoui.resources.projection_settings_nav_follow_theme
import io.github.lswlc33.zeehocoui.resources.projection_settings_nav_follow_theme_summary
import io.github.lswlc33.zeehocoui.resources.projection_settings_nav_map_kind
import io.github.lswlc33.zeehocoui.resources.projection_settings_nav_resolution
import io.github.lswlc33.zeehocoui.resources.projection_settings_nav_resolution_summary
import io.github.lswlc33.zeehocoui.resources.projection_settings_navigation
import io.github.lswlc33.zeehocoui.resources.projection_settings_protocol_auto_host
import io.github.lswlc33.zeehocoui.resources.projection_settings_protocol_host
import io.github.lswlc33.zeehocoui.resources.projection_settings_quality
import io.github.lswlc33.zeehocoui.resources.projection_settings_quality_auto
import io.github.lswlc33.zeehocoui.resources.projection_settings_quality_compatibility
import io.github.lswlc33.zeehocoui.resources.projection_settings_quality_performance
import io.github.lswlc33.zeehocoui.resources.projection_settings_quality_safe
import io.github.lswlc33.zeehocoui.resources.projection_settings_remember
import io.github.lswlc33.zeehocoui.resources.projection_settings_remember_summary
import io.github.lswlc33.zeehocoui.resources.projection_settings_vehicle_target
import io.github.lswlc33.zeehocoui.resources.projection_settings_vehicle_target_summary
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_copied
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_copy
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_direct_unsupported
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_name
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_not_vehicle
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_off
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_on
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_password
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_permission
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_settings
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_unknown
import io.github.lswlc33.zeehocoui.resources.projection_settings_wifi_vehicle
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * The standalone projection settings page: COUI preference groups only, no cards of its
 * own and no floating action bar. Every row is wired to the projection host.
 */
@Composable
internal fun ProjectionSettingsPage(
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val host = LocalProjectionHostPort.current
    val media = LocalMediaHostPort.current
    val mediaSnapshot by media.snapshot.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val identity = state.historyIdentity()
    val catalog = remember(mediaSnapshot, host) { host.catalog() }
    val capabilities = host.capabilities
    var settings by remember(host) { mutableStateOf(host.settings()) }
    var wifi by remember(mediaSnapshot, host) { mutableStateOf(catalog.wifi) }
    val copiedText = stringResource(Res.string.projection_settings_wifi_copied)
    val dynamicFailed = stringResource(Res.string.projection_settings_dynamic_failed)
    val stopFailed = stringResource(Res.string.proj_log_stop_rejected)
    val stopDone = stringResource(Res.string.proj_log_stop_stopped)
    val snapshot by host.snapshot.collectAsState()
    val testActions = remember(identity) { ProjectionActions(scope) }
    val testId = "projection-settings-test"
    val testSession = snapshot.request?.let { it.requestId == testId && it.identity == identity } == true
    val testing = testSession && snapshot.active || mediaSnapshot.carLife.text("testPattern") == "true" &&
        snapshot.request == null && mediaSnapshot.carLife.text("outputRunning") == "true" &&
        mediaSnapshot.carLife.text("connected") == "true"
    val canStartTest = !snapshot.active && mediaSnapshot.carLife.text("navigationRunning") != "true"

    fun toggleDynamicTest() {
        if (identity == null) return
        if (testing) {
            testActions.stop {
                val stopped = if (testSession) host.stop() else media.project(identity, "stop")
                scope.launch { snackbar.showSnackbar(if (stopped) stopDone else stopFailed) }
            }
            return
        }
        testActions.start {
            val testProtocol = settings.protocol.takeUnless { it.isAmapProtocol } ?: "AUTO"
            val request = ProjectionRequest(
                mode = ProjectionMode.CarLink,
                content = ProjectionContent.LocalCarLink(testProtocol),
                settings = settings.copy(protocol = testProtocol),
                identity = identity,
                requestId = testId,
            )
            // A pending first frame is not a failed command. Show live progress in the row.
            if (!host.runDynamicTest(request) && host.snapshot.value.request !== request) {
                scope.launch { snackbar.showSnackbar(dynamicFailed) }
            }
        }
    }

    LaunchedEffect(identity, host) {
        if (identity != null) runCatching { media.project(identity, "status") }
        wifi = host.catalog().wifi
    }

    fun update(next: ProjectionSettings) {
        settings = next
        host.saveSettings(next)
    }

    fun copy(value: String) {
        if (value.isBlank()) return
        scope.launch {
            if (media.copyText(value)) snackbar.showSnackbar(copiedText)
        }
    }

    CouiPage(
        title = stringResource(Res.string.projection_settings),
        onBack = onBack,
        modifier = modifier,
        wide = isWideWindow(),
        snackbarHostState = snackbar,
    ) {
        item("connection") {
            PreferenceCategory(title = stringResource(Res.string.projection_connection_category))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        val instruments = catalog.instruments
                        if (instruments.isNotEmpty()) {
                            val index = instruments.indexOfFirst { it.id == settings.targetModel }.coerceAtLeast(0)
                            OverlayDropdownPreference(
                                title = stringResource(Res.string.projection_settings_vehicle_target),
                                summary = stringResource(Res.string.projection_settings_vehicle_target_summary),
                                items = instruments.map { it.title },
                                selectedIndex = index,
                                onSelectedIndexChange = { selected ->
                                    val chosen = instruments.getOrNull(selected) ?: return@OverlayDropdownPreference
                                    update(
                                        settings.copy(
                                            targetModel = chosen.id,
                                            targetWidth = chosen.width,
                                            targetHeight = chosen.height,
                                            fps = chosen.fps.takeIf { it > 0 } ?: settings.fps,
                                        ),
                                    )
                                },
                            )
                        } else {
                            BasicComponent(
                                title = stringResource(Res.string.projection_settings_vehicle_target),
                                summary = stringResource(Res.string.projection_settings_wifi_unknown),
                                enabled = false,
                            )
                        }
                    }
                    item {
                        BasicComponent(
                            title = stringResource(Res.string.projection_settings_wifi_name),
                            summary = wifi.ssid.ifBlank { stringResource(Res.string.projection_settings_wifi_unknown) },
                            enabled = wifi.ssid.isNotBlank(),
                            onClick = { copy(wifi.ssid) },
                        )
                    }
                    item {
                        BasicComponent(
                            title = stringResource(Res.string.projection_settings_wifi_password),
                            summary = if (wifi.password.isNotBlank()) wifi.password else stringResource(Res.string.projection_settings_wifi_unknown),
                            enabled = wifi.password.isNotBlank(),
                            onClick = { copy(wifi.password) },
                        )
                    }
                    item {
                        BasicComponent(
                            title = stringResource(Res.string.projection_settings_connection_state),
                            summary = wifiSummary(wifi, capabilities),
                            enabled = false,
                        )
                    }
                    if (ProjectionCapability.AutomaticP2p in capabilities) {
                        item {
                            OverlayDropdownPreference(
                                title = stringResource(Res.string.projection_settings_connect_mode),
                                items = listOf(
                                    stringResource(Res.string.projection_settings_auto_p2p),
                                    stringResource(Res.string.projection_settings_manual_wifi),
                                ),
                                selectedIndex = if (settings.connectionMode == ProjectionConnectionMode.ManualWifi) 1 else 0,
                                onSelectedIndexChange = { selected ->
                                    update(
                                        settings.copy(
                                            connectionMode = if (selected == 1) {
                                                ProjectionConnectionMode.ManualWifi
                                            } else {
                                                ProjectionConnectionMode.AutomaticP2p
                                            },
                                        ),
                                    )
                                },
                            )
                        }
                    } else {
                        item {
                            BasicComponent(
                                title = stringResource(Res.string.projection_settings_connect_mode),
                                summary = stringResource(Res.string.projection_settings_ios_no_p2p),
                                enabled = false,
                            )
                        }
                    }
                    item {
                        SwitchPreference(
                            title = stringResource(Res.string.projection_settings_remember),
                            summary = stringResource(Res.string.projection_settings_remember_summary),
                            checked = settings.rememberConnection,
                            onCheckedChange = { update(settings.copy(rememberConnection = it)) },
                        )
                    }
                    item {
                        BasicComponent(
                            title = stringResource(Res.string.projection_settings_connect_now),
                            summary = wifiSummary(wifi, capabilities),
                            enabled = identity != null && capabilities.isNotEmpty(),
                            onClick = {
                                if (identity != null) scope.launch {
                                    media.connectProjection(identity, manual = settings.connectionMode == ProjectionConnectionMode.ManualWifi)
                                    wifi = host.catalog().wifi
                                }
                            },
                        )
                    }
                    item {
                        BasicComponent(
                            title = stringResource(Res.string.projection_settings_check_wifi),
                            enabled = identity != null && capabilities.isNotEmpty(),
                            onClick = {
                                if (identity != null) scope.launch {
                                    media.project(identity, "status")
                                    wifi = host.catalog().wifi
                                }
                            },
                        )
                    }
                    if (ProjectionCapability.ManualWifi in capabilities) {
                        item {
                            BasicComponent(
                                title = stringResource(Res.string.projection_settings_wifi_settings),
                                enabled = identity != null,
                                onClick = { if (identity != null) scope.launch { media.openProjectionWifiSettings() } },
                            )
                        }
                    }
                    if (ProjectionCapability.DynamicTest in capabilities) {
                        item {
                            BasicComponent(
                                title = stringResource(if (testing) Res.string.projection_stop else Res.string.projection_settings_dynamic_test),
                                summary = stringResource(
                                    when {
                                        testSession && snapshot.phase == ProjectionPhase.Failed -> Res.string.projection_hero_failed
                                        testSession && snapshot.phase == ProjectionPhase.Streaming && snapshot.firstFrame ->
                                            Res.string.projection_settings_dynamic_running
                                        testing -> Res.string.projection_hero_preparing
                                        else -> Res.string.projection_settings_dynamic_test_summary
                                    },
                                ),
                                enabled = identity != null && !testActions.stopping && (testing || canStartTest),
                                onClick = ::toggleDynamicTest,
                            )
                        }
                    }
                }
            }
        }
        item("mirror") {
            PreferenceCategory(title = stringResource(Res.string.projection_settings_mirror))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.projection_settings_fps),
                            items = listOf(30, 60).map { stringResource(Res.string.projection_settings_fps_value, it) },
                            selectedIndex = if (settings.fps >= 60) 1 else 0,
                            onSelectedIndexChange = { index -> update(settings.copy(fps = if (index == 1) 60 else 30)) },
                        )
                    }
                    item {
                        val qualities = listOf("auto", "compatibility", "performance", "safe")
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.projection_settings_quality),
                            items = listOf(
                                stringResource(Res.string.projection_settings_quality_auto),
                                stringResource(Res.string.projection_settings_quality_compatibility),
                                stringResource(Res.string.projection_settings_quality_performance),
                                stringResource(Res.string.projection_settings_quality_safe),
                            ),
                            selectedIndex = qualities.indexOf(settings.quality).coerceAtLeast(0),
                            onSelectedIndexChange = { index -> update(settings.copy(quality = qualities.getOrElse(index) { "auto" })) },
                        )
                    }
                    item {
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.projection_settings_display_mode),
                            items = listOf(
                                stringResource(Res.string.projection_settings_display_original),
                                stringResource(Res.string.projection_settings_display_full),
                            ),
                            selectedIndex = if (settings.displayMode == "fullscreen") 1 else 0,
                            onSelectedIndexChange = { index ->
                                update(settings.copy(displayMode = if (index == 1) "fullscreen" else "original"))
                            },
                        )
                    }
                }
            }
        }
        item("car-link") {
            val hosts = catalog.protocolHosts(supportsAmapProjection(), stringResource(Res.string.projection_protocol_auto))
            val editable = mediaSnapshot.carLife.text("amapProtocol").isEmpty()
            PreferenceCategory(title = stringResource(Res.string.projection_settings_car_link))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        if (hosts.isEmpty()) {
                            BasicComponent(
                                title = stringResource(Res.string.projection_protocol),
                                summary = stringResource(Res.string.projection_protocol_unavailable),
                                enabled = false,
                            )
                        } else {
                            val index = hosts.indexOfFirst { it.id == settings.protocol }.coerceAtLeast(0)
                            OverlayDropdownPreference(
                                title = stringResource(Res.string.projection_settings_protocol_host),
                                enabled = editable,
                                items = hosts.map { it.title },
                                selectedIndex = index,
                                onSelectedIndexChange = { selected ->
                                    val chosen = hosts.getOrNull(selected) ?: return@OverlayDropdownPreference
                                    update(settings.copy(protocol = chosen.id))
                                },
                            )
                        }
                    }
                    if (settings.protocol.isAmapProtocol && hosts.any { it.id == settings.protocol }) {
                        item {
                            AmapAccessPreference(settings.amapAccess, editable) { update(settings.copy(amapAccess = it)) }
                        }
                    }
                }
            }
        }
        item("navigation") {
            PreferenceCategory(title = stringResource(Res.string.projection_settings_navigation))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        val kinds = listOf(
                            ProjectionMapKind.Motorcycle to stringResource(Res.string.projection_map_motorcycle),
                            ProjectionMapKind.Walking to stringResource(Res.string.projection_map_walking),
                            ProjectionMapKind.Driving to stringResource(Res.string.projection_map_driving),
                            ProjectionMapKind.Electric to stringResource(Res.string.projection_map_electric),
                        )
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.projection_settings_nav_map_kind),
                            items = kinds.map { it.second },
                            selectedIndex = kinds.indexOfFirst { it.first == settings.mapKind }.coerceAtLeast(0),
                            onSelectedIndexChange = { index -> update(settings.copy(mapKind = kinds.getOrElse(index) { kinds[2] }.first)) },
                        )
                    }
                    item {
                        SwitchPreference(
                            title = stringResource(Res.string.projection_settings_nav_follow_theme),
                            summary = stringResource(Res.string.projection_settings_nav_follow_theme_summary),
                            checked = settings.followTheme,
                            onCheckedChange = { update(settings.copy(followTheme = it)) },
                        )
                    }
                    item {
                        BasicComponent(
                            title = stringResource(Res.string.projection_settings_nav_resolution),
                            summary = stringResource(Res.string.projection_settings_nav_resolution_summary, settings.targetWidth, settings.targetHeight),
                            enabled = false,
                        )
                    }
                }
            }
        }
    }
}

/** One-line Wi-Fi status: the first real cause, never a generic "not connected". */
@Composable
private fun wifiSummary(wifi: ProjectionWifiState, capabilities: Set<ProjectionCapability>): String = when {
    wifi.environmentError == "wifi_disabled" || !wifi.wifiEnabled && ProjectionCapability.AutomaticP2p in capabilities ->
        stringResource(Res.string.projection_settings_wifi_off)
    wifi.environmentError == "hotspot_active" || wifi.hotspotActive ->
        stringResource(Res.string.projection_settings_hotspot_on)
    wifi.environmentError == "wifi_permission_denied" || !wifi.permissionGranted ->
        stringResource(Res.string.projection_settings_wifi_permission)
    wifi.environmentError == "wifi_direct_unsupported" || !wifi.directSupported && ProjectionCapability.AutomaticP2p in capabilities ->
        stringResource(Res.string.projection_settings_wifi_direct_unsupported)
    wifi.vehicleConnected -> stringResource(Res.string.projection_settings_wifi_vehicle)
    wifi.credentialsAvailable -> stringResource(Res.string.projection_settings_wifi_not_vehicle)
    else -> stringResource(Res.string.projection_settings_wifi_unknown)
}

@Composable
internal fun usesWsFirmware(state: AppState, repository: AppRepository? = LocalMediaRepository.current): Boolean {
    val key = vehicleModeKey(repository, state.selectedVin) ?: return false
    return key in LocalCouiThemePreferences.current.wsVehicles.split(',')
}
