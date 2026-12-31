package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import org.json.JSONObject

/** 功能意图、权限、窗口和 root 握手分别展示，防止一个开关冒充所有保护已生效。 */
@Composable
internal fun CouiBackgroundProtectionCards(
    overlay: BackgroundProtection.Snapshot,
    root: JSONObject,
    loaded: Boolean,
    busy: Boolean,
    onOverlay: (Boolean) -> Unit,
    onPermission: () -> Unit,
    onTile: () -> Unit,
    onRootRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val overlaySummary = when {
        overlay.state == "failed" -> R.string.cbg_overlay_failed
        !overlay.enabled -> R.string.cbg_overlay_off
        !overlay.granted -> R.string.cbg_overlay_waiting
        overlay.attached -> R.string.cbg_overlay_attached
        overlay.state == "background_off" -> R.string.cbg_overlay_paused
        overlay.state == "unconfigured" -> R.string.cbg_overlay_unconfigured
        overlay.state == "detached" -> R.string.cbg_overlay_detached
        else -> R.string.cbg_overlay_attaching
    }
    val rootGranted = root.optBoolean("rootGranted")
    val rootChecking = root.optString("state") == "checking"
    val rootConnected = root.optBoolean("running")
    val supervisorSummary = when {
        rootChecking -> R.string.crp_connecting
        rootConnected -> R.string.crp_connected
        !rootGranted -> R.string.crp_waiting_grant
        root.optString("reason") == "socket_failed" -> R.string.crp_socket_failed
        root.optString("reason") == "handshake_timeout" -> R.string.crp_handshake_timeout
        else -> R.string.crp_disconnected
    }
    val businessSummary = when {
        !rootConnected -> R.string.crp_business_waiting
        root.optString("reason") == "legacy_module" -> R.string.crp_business_legacy
        root.optString("reason") == "background_disabled" -> R.string.crp_business_off
        root.optString("reason") == "unconfigured" -> R.string.crp_business_unconfigured
        root.optBoolean("coolingDown") -> R.string.crp_business_cooldown
        root.optBoolean("monitorRunning") -> R.string.crp_business_running
        else -> R.string.crp_business_ready
    }
    Column(modifier) {
        PreferenceCategory(title = stringResource(R.string.cbg_protection))
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item { SwitchPreference(title = stringResource(R.string.cbg_overlay), summary = stringResource(R.string.cbg_overlay_hint), checked = overlay.enabled, enabled = loaded && !busy, onCheckedChange = onOverlay) }
                item { BasicComponent(title = stringResource(R.string.cbg_overlay_state), summary = if (loaded) stringResource(overlaySummary) else stringResource(R.string.cbg_loading)) }
                item { ArrowPreference(title = stringResource(R.string.cbg_overlay_permission), summary = stringResource(if (overlay.granted) R.string.cbg_granted else R.string.cbg_not_granted), enabled = loaded, onClick = onPermission) }
                item { ArrowPreference(title = stringResource(R.string.cbg_tile_add), summary = stringResource(R.string.cbg_tile_hint), onClick = onTile) }
            }
        }
        PreferenceCategory(title = stringResource(R.string.cbg_root))
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item { BasicComponent(title = stringResource(R.string.crp_permission), summary = stringResource(if (rootGranted) R.string.crp_granted else R.string.crp_not_granted)) }
                item { BasicComponent(title = stringResource(R.string.crp_supervisor), summary = if (loaded) stringResource(supervisorSummary) else stringResource(R.string.cbg_loading)) }
                item { BasicComponent(title = stringResource(R.string.crp_business), summary = if (loaded) stringResource(businessSummary) else stringResource(R.string.cbg_loading)) }
                item { ArrowPreference(title = stringResource(if (rootGranted) R.string.crp_retry else R.string.crp_request), summary = stringResource(R.string.crp_automatic), enabled = loaded && !busy && !rootChecking, onClick = onRootRequest) }
            }
        }
    }
}
