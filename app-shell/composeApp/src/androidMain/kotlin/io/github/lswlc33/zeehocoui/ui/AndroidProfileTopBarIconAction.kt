package io.github.lswlc33.zeehocoui.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun rememberProfileTopBarIconClick(): () -> Unit {
    val context = LocalContext.current
    return remember(context) {
        {
            val launchIntent = context.packageManager
                .getLaunchIntentForPackage(PROFILE_TOP_BAR_ICON_PACKAGE)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val openedApp = launchIntent != null && runCatching {
                context.startActivity(launchIntent)
            }.isSuccess
            if (!openedApp) {
                val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(PROFILE_TOP_BAR_ICON_URL))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(webIntent) }
            }
        }
    }
}
