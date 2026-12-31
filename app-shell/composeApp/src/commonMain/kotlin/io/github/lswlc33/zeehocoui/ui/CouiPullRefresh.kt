package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.PullToRefresh
import io.github.suqi8.coui.kmp.basic.rememberPullToRefreshState
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

/** Gesture ownership is independent from business work; a timeout always releases the indicator. */
@Composable
internal fun rememberCouiPullRefresh(busy: Boolean, trigger: () -> Unit): Pair<Boolean, () -> Unit> {
    val currentBusy by rememberUpdatedState(busy)
    val currentTrigger by rememberUpdatedState(trigger)
    var pulling by remember { mutableStateOf(false) }
    var token by remember { mutableIntStateOf(0) }
    LaunchedEffect(token) {
        if (token == 0) return@LaunchedEffect
        pulling = true
        try {
            withFrameNanos { }; withFrameNanos { }
            withTimeoutOrNull(15_000L) {
                while (currentBusy) withFrameNanos { }
                currentTrigger()
                withFrameNanos { }; withFrameNanos { }
                while (currentBusy) withFrameNanos { }
            }
            withFrameNanos { }
        } finally { pulling = false }
    }
    return pulling to { token++ }
}

@Composable
internal fun CouiPullToRefresh(isRefreshing: Boolean, onRefresh: () -> Unit, indicatorPadding: PaddingValues, content: @Composable () -> Unit) {
    val quiet = COUITheme.colorScheme.labelSecondary
    PullToRefresh(
        isRefreshing = isRefreshing, onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(), contentPadding = indicatorPadding,
        pullToRefreshState = rememberPullToRefreshState(), color = quiet, circleSize = 15.dp,
        refreshTexts = listOf(stringResource(Res.string.ios_pull_down), stringResource(Res.string.ios_pull_release), stringResource(Res.string.ios_working), stringResource(Res.string.ios_pull_done)),
        refreshTextStyle = TextStyle(fontSize = 13.sp, color = quiet, fontFamily = COUITheme.fontFamily), content = content,
    )
}
