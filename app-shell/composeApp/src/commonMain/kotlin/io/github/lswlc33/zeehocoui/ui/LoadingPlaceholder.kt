package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.CircularProgressIndicator

/**
 * The spinner stands in for the content it loads, never beside it: while a page loads, its rows are
 * not composed at all, so the spinner cannot push already visible content down.
 */
@Composable
internal fun LoadingPlaceholder(modifier: Modifier = Modifier, height: Dp = 120.dp) {
    Box(modifier.fillMaxWidth().height(height), contentAlignment = Alignment.Center) {
        val visible by produceState(false) {
            delay(150L)
            value = true
        }
        if (visible) CircularProgressIndicator()
    }
}
