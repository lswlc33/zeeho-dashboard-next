package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState

/** Compatibility route: reuse the app-settings panel and finish its exit before popping the route. */
@Composable
internal fun AndroidSecondaryAppSettingsPage(
    repository: AppRepository,
    state: AppState,
    onBack: (() -> Unit)?,
    onOpen: (String) -> Unit,
    onUnsupported: ((String) -> Unit)? = null,
    onCopyToken: ((String) -> Unit)? = null,
    nativeEntries: @Composable (onOpen: (String) -> Unit) -> Unit = {},
) {
    var show by remember { mutableStateOf(true) }
    SharedCommonTopBarAppSettingsSheet(
        show = show,
        repository = repository,
        state = state,
        onDismiss = { show = false },
        onDismissFinished = { onBack?.invoke() },
        onOpen = onOpen,
        onUnsupported = onUnsupported,
        onCopyToken = onCopyToken,
        nativeEntries = nativeEntries,
    )
}
