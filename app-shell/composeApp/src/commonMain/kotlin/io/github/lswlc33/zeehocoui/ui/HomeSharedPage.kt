package io.github.lswlc33.zeehocoui.ui.home

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.ui.CouiPage
import io.github.lswlc33.zeehocoui.ui.CouiTopBarStyle
import io.github.lswlc33.zeehocoui.ui.LocalMediaRootWallpaper
import io.github.suqi8.coui.kmp.basic.SnackbarHostState

/** Platform chrome is injected so Android retains wallpaper recording and overlay lifetimes. */
class HomePageChrome(
    val title: String,
    val modifier: Modifier,
    val subtitle: String,
    val onBack: (() -> Unit)?,
    val topBarStyle: CouiTopBarStyle,
    val wide: Boolean,
    val transparentBackground: Boolean,
    val actions: @Composable RowScope.() -> Unit,
    val topBarBottomContent: @Composable () -> Unit,
    val snackbarHostState: SnackbarHostState?,
    val bottomBar: @Composable () -> Unit,
    val listState: LazyListState,
    val refreshing: Boolean,
    val onRefresh: (() -> Unit)?,
    val overlays: @Composable () -> Unit,
    val topBarContainer: @Composable (@Composable () -> Unit) -> Unit,
)

/**
 * One production home page entry for both hosts. All lazy slots remain in the same list;
 * overlays stay beside that list and the platform owns refresh/confirmation lifecycles.
 */
@Composable
fun HomeSharedPage(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    topBarStyle: CouiTopBarStyle = CouiTopBarStyle.Small,
    wide: Boolean = false,
    transparentBackground: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    topBarBottomContent: @Composable () -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    bottomBar: @Composable () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    overlays: @Composable () -> Unit = {},
    topBarContainer: @Composable (@Composable () -> Unit) -> Unit = { it() },
    backdrop: @Composable (@Composable () -> Unit) -> Unit = { it() },
    platformPage: (@Composable (HomePageChrome, LazyListScope.() -> Unit) -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val chrome = HomePageChrome(title, modifier, subtitle, onBack, topBarStyle, wide, transparentBackground,
        actions, topBarBottomContent, snackbarHostState, bottomBar, listState, refreshing, onRefresh, overlays, topBarContainer)
    backdrop {
        if (platformPage != null) platformPage(chrome, content)
        else CouiPage(title = title, modifier = modifier, subtitle = subtitle, onBack = onBack,
            topBarStyle = topBarStyle, wide = wide, actions = actions, topBarBottomContent = topBarBottomContent,
            snackbarHostState = snackbarHostState, bottomBar = bottomBar, listState = listState,
            refreshing = refreshing, onRefresh = onRefresh, overlays = overlays,
            topBarContainer = topBarContainer,
            transparentBackground = transparentBackground || LocalMediaRootWallpaper.current, content = content)
    }
}
