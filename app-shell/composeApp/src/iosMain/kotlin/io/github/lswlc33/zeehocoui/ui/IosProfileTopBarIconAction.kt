package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler

@Composable
internal actual fun rememberProfileTopBarIconClick(): () -> Unit {
    val uriHandler = LocalUriHandler.current
    return remember(uriHandler) {
        { runCatching { uriHandler.openUri(PROFILE_TOP_BAR_ICON_URL) } }
    }
}
