package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidDeviceTirePage(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    var selectedRange by remember { mutableIntStateOf(0) }
    CouiPage(title = stringResource(Res.string.device_parity_tire_title), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, onRefresh = feedback.unavailable, actions = {
            IconButton(onClick = feedback.unavailable) { Icon(COUIIcons.Refresh, stringResource(Res.string.device_parity_ch_refresh)) }
        }) {
        if (state?.vehicle == null) item("read_status") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                BasicComponent(summary = stringResource(Res.string.device_parity_ch_need_vehicle))
            }
        }
        item("ranges") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_ch_range))
            ChipTabRow(tabs = listOf(stringResource(Res.string.device_parity_ch_range_day), stringResource(Res.string.device_parity_ch_range_week)),
                selectedTabIndex = selectedRange, onTabSelected = { selectedRange = it }, modifier = Modifier.padding(bottom = 16.dp))
        }
        item("tire_empty") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                BasicComponent(summary = stringResource(Res.string.device_parity_ch_no_samples))
            }
        }
    }
}
