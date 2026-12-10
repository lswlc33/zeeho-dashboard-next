package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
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
    if (widgetsAvailable || carPlayAvailable) Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 10.dp)) {
        CardListGroup {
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
}
