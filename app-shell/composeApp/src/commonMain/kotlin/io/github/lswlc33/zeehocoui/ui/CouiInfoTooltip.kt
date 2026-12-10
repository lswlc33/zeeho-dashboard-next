package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Static help only. Current values, errors and action confirmations remain in the page. */
@Composable
internal fun CouiInfoTooltip(title: String, help: String, modifier: Modifier = Modifier) {
    val state = rememberTooltipState()
    val scope = rememberCoroutineScope()
    val description = stringResource(Res.string.explanations_tooltip_info, title)
    TooltipBox(
        state = state,
        tooltip = { Tooltip(text = help, mode = TooltipMode.Info) },
        modifier = modifier,
        dismissOnTouchOutside = true,
        enableUserInput = true,
    ) {
        IconButton(onClick = { scope.launch { state.show() } },
            modifier = Modifier.semantics { contentDescription = description }) {
            Icon(COUIIcons.Info, null, Modifier.size(20.dp), tint = COUITheme.colorScheme.labelSecondary)
        }
    }
}
