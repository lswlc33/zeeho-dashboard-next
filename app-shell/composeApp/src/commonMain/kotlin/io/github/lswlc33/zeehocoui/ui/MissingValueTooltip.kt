package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.Tooltip
import io.github.suqi8.coui.kmp.basic.TooltipBox
import io.github.suqi8.coui.kmp.basic.TooltipMode
import io.github.suqi8.coui.kmp.basic.rememberTooltipState
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch

/** The placeholder and its information icon share a tap target. Known values use their normal renderer. */
@Composable
fun MissingValueTooltip(
    reason: String,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = COUITheme.textStyles.headlineS,
) {
    val state = rememberTooltipState()
    val scope = rememberCoroutineScope()
    TooltipBox(
        state = state,
        tooltip = { Tooltip(text = reason, mode = TooltipMode.Info) },
        modifier = modifier,
        dismissOnTouchOutside = true,
        enableUserInput = false,
    ) {
        Row(
            Modifier.clickable(role = Role.Button, onClickLabel = reason) {
                scope.launch { state.show() }
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("—", style = textStyle, maxLines = 1, softWrap = false)
            Icon(COUIIcons.Info, reason, Modifier.size(16.dp), tint = COUITheme.colorScheme.labelTertiary)
        }
    }
}
