package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme

/** COUI 行尾只放简短的值；允许长版本号或 VIN 软换行，不截断内容。 */
@Composable
internal fun CouiTrailingValue(value: String) {
    val width = (LocalConfiguration.current.screenWidthDp.coerceAtLeast(240) * 0.45f).coerceAtMost(240f)
    Text(value, Modifier.widthIn(max = width.dp), color = COUITheme.colorScheme.labelSecondary,
        style = COUITheme.textStyles.bodyS, textAlign = TextAlign.End)
}
