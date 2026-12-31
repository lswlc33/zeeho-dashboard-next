package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import platform.Foundation.NSURL
import platform.UIKit.UIApplication

@Composable
internal actual fun rememberProfileTopBarIconClick(): () -> Unit {
    val uriHandler = LocalUriHandler.current
    return remember(uriHandler) {
        {
            val appURL = NSURL(string = PROFILE_TOP_BAR_ICON_IOS_SCHEME)
            if (appURL == null) uriHandler.openUri(PROFILE_TOP_BAR_ICON_URL)
            else UIApplication.sharedApplication.openURL(appURL, options = emptyMap<Any?, Any?>()) { opened ->
                if (!opened) uriHandler.openUri(PROFILE_TOP_BAR_ICON_URL)
            }
        }
    }
}
