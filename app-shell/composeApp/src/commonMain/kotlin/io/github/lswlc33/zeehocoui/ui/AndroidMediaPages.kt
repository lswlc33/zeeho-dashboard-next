package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Original Android media content trees, with platform work offered only after an explicit tap.
 * Drafts are scoped to the current account/vehicle and never masquerade as persisted preferences. */
@Composable
fun AndroidMediaPage(
    route: String,
    state: AppState,
    repository: AppRepository,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    CompositionLocalProvider(LocalMediaRepository provides repository) {
    key(route, state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin, state.accountEpoch, state.vehicleEpoch) {
        when (route.substringBefore('/')) {
            "audio" -> AndroidMediaAudioPage(state, repository, onBack, onOpen, modifier)
            "audio_market" -> AndroidMediaAudioMarketPage(onBack, modifier)
            "sound_apply" -> AndroidMediaSoundApplyPage(route, state, onBack, modifier)
            "cast" -> AndroidMediaCastPage(state, onBack, modifier, onOpenSettings = { onOpen("vehicle_link/settings") })
            "carlife" -> AndroidMediaCarLifePage(state, onBack, modifier, onOpenSettings = { onOpen("vehicle_link/settings") })
            "wallpapers" -> AndroidMediaWallpaperPage(state, onBack, onOpen, modifier)
            "wallpaper_new" -> AndroidMediaWallpaperNewPage(state, onBack, onOpen, modifier)
            "wallpaper_detail" -> AndroidMediaWallpaperDetailPage(route.substringAfter('/'), state, onBack, onOpen, modifier)
            "wallpaper_apply" -> AndroidMediaWallpaperApplyPage(route.substringAfter('/'), state, onBack, modifier)
            "wallpaper_market_detail" -> AndroidMediaWallpaperMarketDetailPage(route.substringAfter('/'), state, onBack, modifier)
            "wallpaper_experimental" -> AndroidMediaWallpaperExperimentalPage(state, onBack, modifier)
            "themes" -> AndroidMediaThemePage(state, onBack, onOpen, modifier)
            "theme_detail" -> AndroidMediaThemeDetailPage(route.substringAfter('/').substringBefore('/'),
                route.split('/').getOrNull(2).orEmpty(), state, onBack, modifier)
            "home_wallpaper" -> AndroidMediaHomeWallpaperPage(onBack, modifier)
            "vehicle_model" -> AndroidMediaVehicleModelPage(state, onBack, onOpen, modifier)
            "vehicle_model_paint" -> AndroidMediaVehicleModelPaintPage(state, onBack, modifier)
            "mall" -> AndroidMediaMallPage(route, state, onBack, onOpen, modifier)
        }
    }
    }
}

internal val AndroidMediaRoutes = setOf(
    "audio", "audio_market", "sound_apply", "cast", "carlife", "wallpapers",
    "wallpaper_new", "wallpaper_detail", "wallpaper_apply", "wallpaper_market_detail",
    "wallpaper_experimental", "home_wallpaper", "vehicle_model", "vehicle_model_paint", "mall",
    "themes", "theme_detail",
)

@Composable
internal fun AndroidMediaCard(content: CardListGroupScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup(content = content)
    }
}

@Composable
internal fun AndroidMediaNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
}

@Composable
internal fun AndroidMediaAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false) {
    LoadingButton(text = text, onClick = onClick, isLoading = loading, enabled = enabled,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
}

@Composable
internal fun AndroidMediaUnavailableDialog(reason: StringResource?, onDismiss: () -> Unit) {
    CouiOverlayDialog(show = reason != null, title = stringResource(Res.string.media_action_unavailable),
        summary = reason?.let { stringResource(it) }, onDismissRequest = onDismiss) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(Res.string.media_cm_cancel)) { onDismiss() },
            positive = DialogButtonBarAction(stringResource(Res.string.media_cm_confirm), recommended = true) { onDismiss() },
        )
    }
}

/** A media list with the original floating action capsule, outside the recorded page content. */
@Composable
internal fun AndroidMediaFloatingPage(
    title: String,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    topBarBottomContent: @Composable () -> Unit = {},
    floatingToolbar: @Composable () -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    overlays: @Composable () -> Unit = {},
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    CouiPageScaffold(title = title, modifier = modifier, onBack = onBack, wide = isWideWindow(),
        actions = actions, topBarBottomContent = topBarBottomContent, floatingToolbar = floatingToolbar,
        snackbarHostState = snackbarHostState,
    ) { page ->
        Box(Modifier.fillMaxSize()) {
            androidx.compose.foundation.lazy.LazyColumn(
                modifier = Modifier.couiPageScroll(page), contentPadding = page.contentPadding,
                flingBehavior = io.github.suqi8.coui.kmp.utils.rememberCOUIFlingBehavior(),
            ) {
                content()
                item("media_toolbar_tail") { Spacer(Modifier.height(88.dp)) }
            }
            overlays()
        }
    }
}

