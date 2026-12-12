package io.github.lswlc33.zeehocoui.profile

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.lswlc33.zeehocoui.platform.LocalProfileHostPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.profileSocialReplyIsUsable
import io.github.lswlc33.zeehocoui.resources.*
import org.jetbrains.compose.resources.stringResource
import io.github.lswlc33.zeehocoui.ui.formatHomeLocalDateTime
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardPreviewNotice
import androidx.compose.ui.graphics.ImageBitmap

/** Optional native image acquisition; shared social UI owns identity and presentation. */
public interface ProfileSocialAvatarHost {
    suspend fun loadProfileSocialAvatar(url: String): ImageBitmap?
}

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
    avatar: (@Composable (Modifier) -> Unit)? = null,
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
    val port = LocalProfileHostPort.current
    val repository = port.repository
    val focused = LocalWindowInfo.current.isWindowFocused
    val localDate = formatHomeLocalDateTime(kotlin.time.Clock.System.now().toEpochMilliseconds(), "yyyy-MM-dd")
    val identity = state.profileIdentity()
    val month = localDate.take(7)
    var profileRefreshGeneration by remember(repository, identity) { mutableIntStateOf(0) }
    var profileRefreshing by remember(repository, identity) { mutableStateOf(false) }
    var socialPageRequest by remember(repository, identity, socialKind) { mutableStateOf(ProfileSocialPageRequest(1)) }
    var socialRequestGeneration by remember(repository, identity, socialKind) { mutableIntStateOf(0) }
    var socialRequestLoading by remember(repository, identity, socialKind) { mutableStateOf(false) }
    var socialRequestFailed by remember(repository, identity, socialKind) { mutableStateOf(false) }
    var socialRequestFailedPage by remember(repository, identity, socialKind) { mutableStateOf<Int?>(null) }
    var socialRequestFailedCursor by remember(repository, identity, socialKind) { mutableStateOf("") }
    var socialRequestAuthRequired by remember(repository, identity, socialKind) { mutableStateOf(false) }
    var socialSheetActive by remember(identity, socialKind) { mutableStateOf(true) }
    val currentFocus = rememberUpdatedState(focused)
    // Focus gates request start, while identity/month/generation own retained profile data.
    LaunchedEffect(repository, identity, month, profileRefreshGeneration) {
        snapshotFlow { currentFocus.value }.distinctUntilChanged().collectLatest { activeFocus ->
            if (!activeFocus || preview != null || account == null || repository?.featureIdentityCurrent(identity) != true) return@collectLatest
            profileRefreshing = true
            try { repository.refreshProfile(month) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Individual unavailable readings stay unknown and can be retried. */ }
            finally { profileRefreshing = false }
        }
    }
    // Focus gates request start, while identity/sheet/generation own social request state.
    LaunchedEffect(repository, identity, socialKind, socialRequestGeneration, socialSheetActive) {
        snapshotFlow { currentFocus.value }.distinctUntilChanged().collectLatest { activeFocus ->
            val kind = socialKind ?: return@collectLatest
            if (!activeFocus || !socialSheetActive || kind !in setOf("posts", "fans", "follows") || preview != null || account == null) return@collectLatest
            val activeRepository = repository ?: return@collectLatest
            if (!profileSocialRequestAllowed(activeFocus, socialSheetActive, activeRepository.featureIdentityCurrent(identity))) return@collectLatest
            val generation = socialRequestGeneration
            val request = socialPageRequest
            socialRequestLoading = true
            try {
                val reply = activeRepository.refreshProfileSocial(kind, request.page, request.cursor)
                if (generation == socialRequestGeneration && activeRepository.featureIdentityCurrent(identity)) {
                    val succeeded = profileSocialReplyIsUsable(kind, reply, account.userid)
                    socialRequestFailed = !succeeded
                    socialRequestFailedPage = if (succeeded) null else request.page
                    socialRequestFailedCursor = if (succeeded) "" else request.cursor
                    socialRequestAuthRequired = reply.auth
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == socialRequestGeneration && activeRepository.featureIdentityCurrent(identity)) {
                    socialRequestFailed = true
                    socialRequestFailedPage = request.page
                    socialRequestFailedCursor = request.cursor
                    socialRequestAuthRequired = false
                }
            } finally {
                if (generation == socialRequestGeneration && activeRepository.featureIdentityCurrent(identity)) {
                    socialRequestLoading = false
                }
            }
        }
    }
    val requestSocialPage: (Int, String) -> Unit = { page, cursor ->
        if (!socialRequestLoading && account != null && preview == null &&
            profileSocialRequestAllowed(focused, socialSheetActive, repository?.featureIdentityCurrent(identity) == true)) {
            socialPageRequest = ProfileSocialPageRequest(page, cursor)
            socialRequestFailed = false
            socialRequestFailedPage = null
            socialRequestFailedCursor = ""
            socialRequestAuthRequired = false
            socialRequestLoading = true
            socialRequestGeneration++
        }
    }
    val model = preview ?: profileModelFromResponses(
        state, label, credentialPresent = account?.token?.isNotBlank() == true,
        credentialPresentLabel = stringResource(Res.string.profile_truth_credential_present), localDate = localDate,
    )
    val updates = rememberProfileUpdates(port, identity, focused)
    SharedProfilePage(
        model = if (preview != null) model else model.copy(background = rememberProfileBackgroundModel(state)),
        notices = { if (preview != null) HomeDashboardPreviewNotice(stringResource(Res.string.home_dashboard_preview_notice)) },
        batteryValues = {
            if (preview != null) ProfileFirstRunBatteryPair()
            else io.github.lswlc33.zeehocoui.battery.BatteryHealthValues(
                io.github.lswlc33.zeehocoui.ui.rememberBatteryHealthAnalysis(repository, state),
            )
        },
        onOpen = onOpen,
        onStatClick = onStatClick ?: { kind ->
            if (isProfileSocialKind(kind)) socialKind = kind else onOpen(kind)
        },
        onAppSettings = onAppSettings,
        androidFeaturesAvailable = androidFeaturesAvailable,
        iosDiagnosticsEnabled = iosDiagnosticsEnabled,
        onOpenDiagnostics = onOpenDiagnostics,
        modifier = modifier,
        refreshing = refreshing || profileRefreshing,
        onRefresh = if (onRefresh != null || repository != null) {
            { profileRefreshGeneration++; onRefresh?.invoke() }
        } else null,
        bottomBar = bottomBar,
        actions = actions,
        overlays = {
            overlays()
            socialKind?.let { kind ->
                val canRequestSocial = repository != null && account != null && preview == null &&
                    profileSocialRequestAllowed(focused, socialSheetActive, repository.featureIdentityCurrent(identity))
                SharedProfileSocialSheet(
                    state = state,
                    kind = kind,
                    onDismiss = { socialKind = null },
                    onDismissStarted = {
                        socialSheetActive = false
                        socialRequestLoading = false
                        socialRequestGeneration++
                    },
                    loading = socialRequestLoading,
                    loadingPage = socialPageRequest.page,
                    requestFailed = socialRequestFailed,
                    failedPage = socialRequestFailedPage,
                    failedCursor = socialRequestFailedCursor,
                    requestAuthRequired = socialRequestAuthRequired,
                    onRetry = if (canRequestSocial && kind in setOf("posts", "fans", "follows")) {
                        { requestSocialPage(1, "") }
                    } else null,
                    onLoadMore = if (canRequestSocial) { page, cursor -> requestSocialPage(page, cursor) } else null,
                )
            }
        },
        avatar = avatar ?: { avatarModifier -> ProfileRemoteAvatar(identity, account != null, model.user?.avatarUrl.orEmpty(), avatarModifier) },
        updateModel = if (port.updatesAvailable) updates.model else updateModel,
        updateActions = if (port.updatesAvailable) updates.actions else updateActions,
    )
}
