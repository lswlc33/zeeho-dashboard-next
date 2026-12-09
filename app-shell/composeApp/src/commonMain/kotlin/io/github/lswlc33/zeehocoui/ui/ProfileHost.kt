package io.github.lswlc33.zeehocoui.profile

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import org.jetbrains.compose.resources.stringResource
import io.github.lswlc33.zeehocoui.ui.formatHomeLocalDateTime
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardPreviewNotice

/** Complete Android profile hierarchy for a host that only owns state and navigation. */
@Composable
public fun SharedProfileHost(
    state: AppState,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    overlays: @Composable () -> Unit = {},
    onStatClick: ((String) -> Unit)? = null,
    onAppSettings: () -> Unit = { onOpen("app_settings") },
    androidFeaturesAvailable: Boolean = true,
    iosDiagnosticsEnabled: Boolean = false,
    onOpenDiagnostics: (() -> Unit)? = null,
    avatar: @Composable (Modifier) -> Unit = { ProfileAvatarPlaceholder(it) },
    updateModel: ProfileUpdateModel = ProfileUpdateModel(),
    updateActions: ProfileUpdateActions = ProfileUpdateActions(),
) {
    // A local sheet belongs to this exact account/vehicle frame, never to a route.
    var socialKind by remember(state.currentAccountId, state.selectedVin, state.selectedVehicleAccountId,
        state.accountEpoch, state.vehicleEpoch) { mutableStateOf<String?>(null) }
    val account = state.account
    val label = account?.name?.takeIf { it.isNotBlank() }
        ?: account?.confirmedName?.takeIf { it.isNotBlank() }
        ?: account?.let { stringResource(Res.string.profile_shared_current_account) }.orEmpty()
    val previewTime = remember { kotlin.time.Clock.System.now().toEpochMilliseconds() }
    val preview = profileFirstRunPreview(
        state, stringResource(Res.string.profile_preview_user), stringResource(Res.string.profile_preview_signature),
        stringResource(Res.string.home_dashboard_preview_vehicle),
        formatHomeLocalDateTime(previewTime, "yyyy-MM"),
        formatHomeLocalDateTime(previewTime + 180L * 86_400_000L, "yyyy-MM-dd"),
        stringResource(Res.string.bsh_duration_hours_minutes, 7, 6),
    )
    SharedProfilePage(
        model = preview ?: profileModelFromResponses(
            state, label,
            credentialPresent = account?.token?.isNotBlank() == true,
            credentialPresentLabel = stringResource(Res.string.profile_truth_credential_present),
        ),
        notices = { if (preview != null) HomeDashboardPreviewNotice(stringResource(Res.string.home_dashboard_preview_notice)) },
        batteryValues = { if (preview != null) ProfileFirstRunBatteryPair() else ProfileUnknownBatteryPair() },
        onOpen = onOpen,
        onStatClick = onStatClick ?: { kind ->
            if (isProfileSocialKind(kind)) socialKind = kind else onOpen(kind)
        },
        onAppSettings = onAppSettings,
        androidFeaturesAvailable = androidFeaturesAvailable,
        iosDiagnosticsEnabled = iosDiagnosticsEnabled,
        onOpenDiagnostics = onOpenDiagnostics,
        modifier = modifier,
        refreshing = refreshing,
        onRefresh = onRefresh,
        bottomBar = bottomBar,
        actions = actions,
        overlays = {
            overlays()
            socialKind?.let { kind ->
                SharedProfileSocialSheet(state = state, kind = kind, onDismiss = { socialKind = null })
            }
        },
        avatar = avatar,
        updateModel = updateModel,
        updateActions = updateActions,
    )
}
