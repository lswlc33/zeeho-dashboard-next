package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import org.jetbrains.compose.resources.stringResource

/** Native Apple destinations remain reachable beside the shared Android settings. */
@Composable
internal fun SharedNativeSettingsEntries(
    widgetsAvailable: Boolean,
    carPlayAvailable: Boolean,
    onOpen: (String) -> Unit,
) {
    if (widgetsAvailable || carPlayAvailable) RowsCard {
        if (widgetsAvailable) item { ArrowPreference(
            title = stringResource(Res.string.widget_title),
            summary = stringResource(Res.string.widget_summary),
            onClick = { onOpen("system_surfaces") },
        ) }
        if (carPlayAvailable) item { ArrowPreference(
            title = stringResource(Res.string.ios_carplay),
            onClick = { onOpen("carplay") },
        ) }
    }
}
