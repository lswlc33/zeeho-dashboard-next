package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

/** Preview uses the production shared page with no editor, confirmation or write callbacks. */
@Composable
internal fun CouiReadOnlyVehicleSettings(
    state: CouiState,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onAddAccount: () -> Unit,
) {
    val context = LocalContext.current
    val text: (Int, List<Any>) -> String = { key, args ->
        context.getString(vehicleSettingsAndroidResource(key), *args.toTypedArray())
    }
    val configuration = LocalConfiguration.current
    val pageModel = remember(context, configuration) {
        io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPreview.resolve(text)
    }
    io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsPage(
        model = pageModel, text = text, onOffer = { _, _ -> }, onEdit = {}, onOpen = {},
        modifier = modifier, onBack = onBack, stateKey = state.previewMode, readOnly = true,
        groupHeader = { group, title, count, expanded, toggle ->
            GroupHeaderRow(title, count, expanded, groupIcon(group.android()), toggle)
        },
        pageHost = { rows, sharedOverlays, listState ->
            CouiPage(title = stringResource(R.string.cv_title), modifier = modifier, onBack = onBack,
                transparentBackground = onBack == null && LocalRootWallpaper.current,
                overlays = sharedOverlays,
                listState = listState,
                actions = { if (state.previewMode == CouiPreviewMode.FirstRun) CouiPreviewAccountAction(onAddAccount) }) {
                item("preview_notice") { CouiPreviewNotice(state.previewMode) }
                rows()
            }
        },
    )
}
