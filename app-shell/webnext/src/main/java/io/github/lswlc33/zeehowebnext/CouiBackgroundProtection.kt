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
    onRoot: (Boolean) -> Unit,
    onRootCheck: () -> Unit,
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
    val rootEnabled = root.optBoolean("enabled")
    val rootSummary = when {
        !rootEnabled -> R.string.cbg_disabled
        root.optString("state") == "checking" -> R.string.cbg_root_checking
        root.optBoolean("active") -> R.string.cbg_root_running
        root.optBoolean("running") -> R.string.cbg_root_paused
        root.optString("reason") == "unsupported_manager" -> R.string.cbg_root_unsupported
        root.optBoolean("rootGranted") -> R.string.cbg_root_failed
        else -> R.string.cbg_root_unavailable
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
                item { SwitchPreference(title = stringResource(R.string.cbg_root_switch), summary = stringResource(R.string.cbg_root_hint), checked = rootEnabled, enabled = loaded && !busy, onCheckedChange = onRoot) }
                item { BasicComponent(title = stringResource(R.string.cbg_root_state), summary = if (loaded) stringResource(rootSummary) else stringResource(R.string.cbg_loading)) }
                item { ArrowPreference(title = stringResource(R.string.cbg_root_check), enabled = loaded && rootEnabled, onClick = onRootCheck) }
            }
        }
    }
}
