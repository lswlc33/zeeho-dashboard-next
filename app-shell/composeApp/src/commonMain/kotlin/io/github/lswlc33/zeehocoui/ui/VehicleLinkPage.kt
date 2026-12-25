package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.AppHostPlatform
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.carplay_title
import io.github.lswlc33.zeehocoui.resources.media_cl_title
import org.jetbrains.compose.resources.stringResource

/** Single vehicle link entry: Android reuses the CarWith/CarLife transport page; iOS uses CarPlay. */
@Composable
internal fun VehicleLinkPage(
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenSettings: () -> Unit,
) {
    when (LocalAppHostCapabilities.current.platform) {
        AppHostPlatform.Ios -> CarPlayEntryPage(state, onBack, modifier, onOpenSettings, false)
        AppHostPlatform.Android -> AndroidMediaCarLifePage(state, onBack, modifier, onOpenSettings)
        AppHostPlatform.Other -> if (LocalAppHostCapabilities.current.carPlay) CarPlayEntryPage(state, onBack, modifier, onOpenSettings, false) else AndroidMediaCarLifePage(state, onBack, modifier, onOpenSettings)
    }
}
