package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.LocalProjectionHostPort
import io.github.lswlc33.zeehocoui.platform.ProjectionCapability
import io.github.lswlc33.zeehocoui.projection.ProjectionConnectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionMapKind
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.projection_connection_category
import io.github.lswlc33.zeehocoui.resources.projection_map_driving
import io.github.lswlc33.zeehocoui.resources.projection_map_electric
import io.github.lswlc33.zeehocoui.resources.projection_map_motorcycle
import io.github.lswlc33.zeehocoui.resources.projection_map_type
import io.github.lswlc33.zeehocoui.resources.projection_map_walking
import io.github.lswlc33.zeehocoui.resources.projection_protocol
import io.github.lswlc33.zeehocoui.resources.projection_protocol_auto
import io.github.lswlc33.zeehocoui.resources.projection_settings
import io.github.lswlc33.zeehocoui.resources.projection_settings_car_link
import io.github.lswlc33.zeehocoui.resources.projection_settings_mirror
import io.github.lswlc33.zeehocoui.resources.projection_settings_navigation
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ProjectionSettingsPage(
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val host = LocalProjectionHostPort.current
    val scope = rememberCoroutineScope()
    var settings by remember(host) { mutableStateOf(host.settings()) }
    val identity = state.account?.let { account ->
        state.vehicle?.let { vehicle ->
            AppFeatureIdentity(account.id, vehicle.ownerAccountId, vehicle.vin, state.accountEpoch, state.vehicleEpoch)
        }
    }
    CouiPage(title = stringResource(Res.string.projection_settings), onBack = onBack, modifier = modifier, wide = isWideWindow()) {
        item("connection") {
            PreferenceCategory(title = stringResource(Res.string.projection_connection_category))
            BasicComponent(
                title = stringResource(Res.string.projection_protocol),
                summary = settings.protocol.ifBlank { stringResource(Res.string.projection_protocol_auto) },
                onClick = {},
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            BasicComponent(
                title = "${settings.targetModel} · ${settings.targetWidth}×${settings.targetHeight}",
                summary = "${settings.connectionMode.name} · Wi-Fi 状态由系统确认",
                onClick = {},
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            if (ProjectionCapability.AutomaticP2p in host.capabilities) BasicComponent(
                title = "自动 P2P 连接", summary = "下次投放时自动验证车机网络",
                onClick = { settings = settings.copy(connectionMode = ProjectionConnectionMode.AutomaticP2p); host.saveSettings(settings) },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            if (ProjectionCapability.ManualWifi in host.capabilities) BasicComponent(
                title = "手动连接 Wi-Fi", summary = "投放前检查当前 Wi-Fi 是否为车机网络",
                onClick = { settings = settings.copy(connectionMode = ProjectionConnectionMode.ManualWifi); host.saveSettings(settings) },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            BasicComponent(
                title = "动态图投送测试", summary = "验证车机连接和横屏出画",
                enabled = identity != null && ProjectionCapability.CarLink in host.capabilities,
                onClick = {
                    val request = ProjectionRequest(ProjectionMode.CarLink, ProjectionContent.LocalCarLink(settings.protocol), settings, identity, "projection-settings-test")
                    scope.launch { host.runDynamicTest(request) }
                },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item("mirror") {
            PreferenceCategory(title = stringResource(Res.string.projection_settings_mirror))
            BasicComponent(
                title = "${settings.fps} FPS", summary = "${settings.quality} · 录屏授权在手机镜像页面申请",
                onClick = {}, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item("car-link") {
            PreferenceCategory(title = stringResource(Res.string.projection_settings_car_link))
            val protocols = host.availableCarLinkProtocols().ifEmpty { listOf("AUTO") }
            OverlayDropdownPreference(
                title = stringResource(Res.string.projection_protocol),
                items = protocols.map { if (it == "AUTO") stringResource(Res.string.projection_protocol_auto) else it },
                selectedIndex = protocols.indexOf(settings.protocol).coerceAtLeast(0),
                enabled = protocols.isNotEmpty(),
                onSelectedIndexChange = { settings = settings.copy(protocol = protocols[it]); host.saveSettings(settings) },
            )
        }
        item("navigation") {
            PreferenceCategory(title = stringResource(Res.string.projection_settings_navigation))
            val mapKinds = listOf(
                ProjectionMapKind.Motorcycle to stringResource(Res.string.projection_map_motorcycle),
                ProjectionMapKind.Walking to stringResource(Res.string.projection_map_walking),
                ProjectionMapKind.Driving to stringResource(Res.string.projection_map_driving),
                ProjectionMapKind.Electric to stringResource(Res.string.projection_map_electric),
            )
            SegmentButton(
                items = mapKinds.map { it.second },
                selectedIndex = mapKinds.indexOfFirst { it.first == settings.mapKind }.coerceAtLeast(0),
                onSelectedIndexChange = { settings = settings.copy(mapKind = mapKinds[it].first); host.saveSettings(settings) },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            BasicComponent(
                title = stringResource(Res.string.projection_map_type),
                summary = if (COUITheme.colorScheme.isDark) "深色地图 · 跟随主题" else "浅色地图 · 跟随主题",
                onClick = {}, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

@Composable
internal fun usesWsFirmware(state: AppState, repository: AppRepository? = LocalMediaRepository.current): Boolean {
    val key = vehicleModeKey(repository, state.selectedVin) ?: return false
    return key in LocalCouiThemePreferences.current.wsVehicles.split(',')
}
