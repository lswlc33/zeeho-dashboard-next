package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.platform.MediaHomeAppearance
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferences
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.blur.couiMaterialBlur
import io.github.suqi8.coui.kmp.blur.isRuntimeShaderSupported
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.theme.COUITheme

public val LocalMediaRootWallpaper = staticCompositionLocalOf { false }
public val LocalMediaHomeSurface = staticCompositionLocalOf { MediaHomeAppearance() }
internal val LocalMediaWallpaperBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }
internal val LocalCouiThemePreferences = staticCompositionLocalOf { CouiThemePreferences() }
internal val LocalCouiThemePreferencesUpdater = staticCompositionLocalOf<(CouiThemePreferences) -> Unit> { {} }
private val LocalMediaArtworkSurface = staticCompositionLocalOf { false }

private const val MEDIA_ARTWORK_GAP_GRACE_MS = 5_000L
private const val MEDIA_ARTWORK_ROTATION_SCALE = 1.6f
private const val MEDIA_ARTWORK_SURFACE_ALPHA = 0.32f

/** Records only the stationary image. Controls sample this sibling, never their own content. */
@Composable
fun MediaHomeWallpaperHost(
    appearance: MediaHomeAppearance,
    image: ImageBitmap?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val parentArtworkActive = LocalMediaArtworkSurface.current
    val active = appearance.enabled && image != null && !parentArtworkActive
    val backdrop = if (active) rememberPageBackdrop() else null
    CompositionLocalProvider(
        LocalMediaRootWallpaper provides (active || parentArtworkActive),
        LocalMediaHomeSurface provides if (active) appearance else LocalMediaHomeSurface.current,
        LocalMediaWallpaperBackdrop provides if (parentArtworkActive) LocalMediaWallpaperBackdrop.current else backdrop,
    ) {
        Box(modifier.fillMaxSize()) {
            if (active) Box(Modifier.matchParentSize()
                .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                .background(COUITheme.colorScheme.backgroundWithCard)) {
                Image(requireNotNull(image), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            content()
        }
    }
}

@Composable
internal fun CurrentMediaArtworkBackgroundHost(
    enabled: Boolean,
    artwork: ImageBitmap?,
    playing: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val parentRootWallpaper = LocalMediaRootWallpaper.current
    val parentSurface = LocalMediaHomeSurface.current
    val parentBackdrop = LocalMediaWallpaperBackdrop.current
    val target = artwork.takeIf { enabled }
    var displayedArtwork by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(enabled, target) {
        if (!enabled) {
            displayedArtwork = null
            return@LaunchedEffect
        }
        if (target != null) {
            if (displayedArtwork !== target) displayedArtwork = target
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(MEDIA_ARTWORK_GAP_GRACE_MS)
        displayedArtwork = null
    }
    val active = displayedArtwork != null
    var rotation by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active, playing) {
        if (!active || !playing) return@LaunchedEffect
        var previous = 0L
        while (true) {
            withFrameNanos { now ->
                if (previous != 0L) rotation = (rotation + (now - previous) / 1_000_000_000f * 12f) % 360f
                previous = now
            }
        }
    }
    val rootWallpaper = if (active) true else parentRootWallpaper
    val surface = if (active) MediaHomeAppearance(enabled = true, alpha = MEDIA_ARTWORK_SURFACE_ALPHA) else parentSurface
    val artworkBackdrop = if (active) rememberPageBackdrop() else null
    CompositionLocalProvider(
        LocalMediaRootWallpaper provides rootWallpaper,
        LocalMediaHomeSurface provides surface,
        LocalMediaWallpaperBackdrop provides if (active) artworkBackdrop else parentBackdrop,
        LocalMediaArtworkSurface provides active,
    ) {
        Box(modifier.fillMaxSize()) {
            if (active) {
                // Record only the artwork for the top bar backdrop. The readability scrim is a
                // sibling layer so it darkens the page without turning the top-bar blur black.
                Box(Modifier.matchParentSize()) {
                    Box(Modifier.matchParentSize()
                        .then(if (artworkBackdrop != null) Modifier.layerBackdrop(artworkBackdrop) else Modifier)
                        .background(COUITheme.colorScheme.backgroundWithCard)) {
                        displayedArtwork?.let { image ->
                            val artworkModifier = Modifier.matchParentSize().graphicsLayer {
                                scaleX = MEDIA_ARTWORK_ROTATION_SCALE
                                scaleY = MEDIA_ARTWORK_ROTATION_SCALE
                            }.blur(42.dp)
                            Image(
                                bitmap = image,
                                contentDescription = null,
                                modifier = artworkModifier,
                                contentScale = ContentScale.Crop,
                            )
                            Image(
                                bitmap = image,
                                contentDescription = null,
                                modifier = artworkModifier.graphicsLayer { rotationZ = rotation },
                                contentScale = ContentScale.Crop,
                            )
                        }
                    }
                    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)))
                }
            }
            content()
        }
    }
}

@Composable
public fun Modifier.mediaHomeSurfaceBackground(
    shape: Shape,
    defaultColor: Color = CardDefaults.defaultColors().color,
    surfaceAlpha: Float? = null,
): Modifier {
    if (!LocalMediaRootWallpaper.current) return clip(shape).background(defaultColor, shape)
    val config = LocalMediaHomeSurface.current
    val backdrop = LocalMediaWallpaperBackdrop.current
    val canBlur = LocalCouiBlurEnabled.current && backdrop != null && isRuntimeShaderSupported()
    val alpha = surfaceAlpha?.coerceIn(0f, 1f)
        ?: if (config.blur && !canBlur) 1f else config.alpha.coerceIn(0f, 1f)
    val material = if (config.blur && canBlur) Modifier.couiMaterialBlur(
        backdrop = requireNotNull(backdrop),
        style = MaterialBlurDefaults.dialog(COUITheme.colorScheme.isDark).copy(
            mixColor = Color.Transparent, blendColor = Color.Transparent),
    ) else Modifier
    // Resolve translucent dark-theme tints before replacing their opacity.
    val surface = if (LocalMediaArtworkSurface.current) {
        if (COUITheme.colorScheme.isDark) Color.Black else Color.White
    } else if (surfaceAlpha != null) defaultColor else defaultColor.compositeOver(COUITheme.colorScheme.backgroundWithCard)
    return clip(shape).then(material).background(surface.copy(alpha = alpha), shape)
}

@Composable
internal fun MediaHomeSurfaceCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = CardDefaults.CornerRadius,
    insideMargin: PaddingValues = CardDefaults.InsideMargin,
    content: @Composable () -> Unit,
) {
    val active = LocalMediaRootWallpaper.current
    val defaults = CardDefaults.defaultColors()
    val surface = if (active) modifier.mediaHomeSurfaceBackground(RoundedCornerShape(cornerRadius)) else modifier
    Card(modifier = surface, cornerRadius = cornerRadius, insideMargin = insideMargin,
        colors = if (active) defaults.copy(color = Color.Transparent) else defaults) { content() }
}
