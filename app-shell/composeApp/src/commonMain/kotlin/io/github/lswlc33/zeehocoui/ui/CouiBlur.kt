package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.blur.Backdrop
import io.github.suqi8.coui.kmp.blur.BlurColors
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.MaterialBlendMode
import io.github.suqi8.coui.kmp.blur.MaterialBlurStyle
import io.github.suqi8.coui.kmp.blur.ProgressiveBlur
import io.github.suqi8.coui.kmp.blur.TopAppBarGlowDefaults
import io.github.suqi8.coui.kmp.blur.ViewBlurStyle
import io.github.suqi8.coui.kmp.blur.couiMaterialBlur
import io.github.suqi8.coui.kmp.blur.couiViewBlur
import io.github.suqi8.coui.kmp.blur.isRuntimeShaderSupported
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.blur.progressiveTextureBlur
import io.github.suqi8.coui.kmp.blur.rememberLayerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.effect.LocalPopupMaterialBlur
import io.github.suqi8.coui.kmp.effect.MaterialBackdropProvider
import io.github.suqi8.coui.kmp.effect.MaterialBackdropSpec
import io.github.suqi8.coui.kmp.effect.MaterialBlurBlendMode
import io.github.suqi8.coui.kmp.effect.MaterialBlurProvider
import io.github.suqi8.coui.kmp.effect.MaterialBlurSpec
import io.github.suqi8.coui.kmp.theme.COUITheme

/** Whether the COUI 17 material blur is used at all (wire it to a user setting). */
val LocalCouiBlurEnabled = staticCompositionLocalOf { true }

/** The backdrop sampling the current page, provided by [CouiPageScaffold] for overlays. */
val LocalPageBackdrop = staticCompositionLocalOf<Backdrop?> { null }

internal val PureProgressiveBlurColors = BlurColors()
internal val BottomProgressiveBlur = ProgressiveBlur(angle = 270f, startFraction = 0f, endFraction = 1f, curve = 3f)

/** Draws an underlay backdrop (wallpaper/artwork) beneath a transparent foreground layer backdrop. */
private class CompositeBackdrop(
    private val underlay: Backdrop,
    private val foreground: Backdrop,
) : Backdrop {
    override val isCoordinatesDependent: Boolean
        get() = underlay.isCoordinatesDependent || foreground.isCoordinatesDependent

    override val offsetResidualX: Float
        get() = foreground.offsetResidualX

    override val offsetResidualY: Float
        get() = foreground.offsetResidualY

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        downscaleFactor: Int,
    ) {
        with(underlay) { drawBackdrop(density, coordinates, layerBlock, downscaleFactor) }
        with(foreground) { drawBackdrop(density, coordinates, layerBlock, downscaleFactor) }
    }
}

/** Returns a single-pass backdrop recording content over [backgroundColor], or null when blur is off. */
@Composable
fun rememberPageBackdrop(
    backgroundColor: Color = COUITheme.colorScheme.backgroundWithCard,
): LayerBackdrop? {
    if (!LocalCouiBlurEnabled.current || !isRuntimeShaderSupported()) return null
    return rememberLayerBackdrop(backgroundColor = backgroundColor)
}

/** Pair of the layer recorded on page content and the backdrop sampled by chrome/overlays. */
@Immutable
internal class PageBackdropPair(
    val capture: LayerBackdrop,
    val sample: Backdrop,
)

/**
 * Records page content once without re-recording the wallpaper underlay into the page layer.
 * When [underlay] is present, [PageBackdropPair.capture] stays transparent and [PageBackdropPair.sample]
 * composites [underlay] directly beneath [PageBackdropPair.capture] in the consumer's coordinates.
 */
@Composable
internal fun rememberPageBackdropPair(underlay: Backdrop?): PageBackdropPair? {
    val capture = rememberPageBackdrop(
        backgroundColor = if (underlay != null) Color.Transparent else COUITheme.colorScheme.backgroundWithCard,
    ) ?: return null
    val sample = remember(underlay, capture) {
        if (underlay != null) CompositeBackdrop(underlay, capture) else capture
    }
    return remember(capture, sample) { PageBackdropPair(capture, sample) }
}

/**
 * Records page content separately from floating navigation and provides the page backdrop to that sibling.
 */
@Composable
internal fun CouiNavigationMaterialHost(
    navigationBar: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val backdrops = rememberPageBackdropPair(LocalMediaWallpaperBackdrop.current)
    val sampleBackdrop = backdrops?.sample
    val material = rememberMaterialBackdropProvider(sampleBackdrop)
    val popup = rememberPopupMaterialBlur(sampleBackdrop)
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()
            .then(if (backdrops != null) Modifier.layerBackdrop(backdrops.capture) else Modifier)) {
            CompositionLocalProvider(LocalMaterialBackdrop provides null) { content() }
        }
        CompositionLocalProvider(
            LocalPageBackdrop provides sampleBackdrop,
            LocalMaterialBackdrop provides material,
            LocalPopupMaterialBlur provides popup,
        ) {
            if (sampleBackdrop != null && LocalCouiBlurEnabled.current && isRuntimeShaderSupported()) {
                val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(112.dp + navBottom)
                        .progressiveTextureBlur(
                            backdrop = sampleBackdrop,
                            shape = RectangleShape,
                            blurRadius = TopAppBarGlowDefaults.BlurRadiusPx / LocalDensity.current.density,
                            gradient = BottomProgressiveBlur,
                            noiseCoefficient = 0f,
                            colors = PureProgressiveBlurColors,
                        ),
                )
            }
            Box(Modifier.fillMaxSize(), content = navigationBar)
        }
    }
}

/**
 * Bridges a backdrop to coui-ui's `LocalMaterialBackdrop` (buttons, floating bars, FAB, toolbar).
 * The backdrop must record what is behind those elements, never the elements themselves.
 */
@Composable
fun rememberMaterialBackdropProvider(backdrop: Backdrop?): MaterialBackdropProvider? {
    val active = LocalCouiBlurEnabled.current && backdrop != null && isRuntimeShaderSupported()
    return remember(backdrop, active) {
        if (active && backdrop != null) {
            MaterialBackdropProvider { spec, shape ->
                Modifier.couiViewBlur(backdrop = backdrop, style = spec.toViewBlurStyle(), shape = shape)
            }
        } else {
            null
        }
    }
}

/** Bridges a backdrop to coui-ui's `LocalPopupMaterialBlur` (dropdowns, list popups, context menus). */
@Composable
fun rememberPopupMaterialBlur(backdrop: Backdrop?): MaterialBlurProvider? {
    val active = LocalCouiBlurEnabled.current && backdrop != null && isRuntimeShaderSupported()
    return remember(backdrop, active) {
        if (active && backdrop != null) {
            MaterialBlurProvider { spec, shape ->
                Modifier.couiMaterialBlur(backdrop = backdrop, style = spec.toMaterialBlurStyle(), shape = shape)
            }
        } else {
            null
        }
    }
}

/**
 * The COUI 17 blurred panel of a dialog or bottom sheet: pass [backgroundModifier] and
 * [backgroundColor] to the component's `backgroundModifier` / `backgroundColor`.
 */
@Immutable
class PanelBlur(val backgroundModifier: Modifier, val backgroundColor: Color)

/**
 * Returns the panel blur for the page behind, or null (keep the opaque surface).
 *
 * @param style e.g. `MaterialBlurDefaults::dialog` or `MaterialBlurDefaults::bottomSheet`.
 */
@Composable
fun panelBlur(style: (isDark: Boolean) -> MaterialBlurStyle): PanelBlur? {
    val backdrop = LocalPageBackdrop.current
    if (!LocalCouiBlurEnabled.current || backdrop == null || !isRuntimeShaderSupported()) return null
    return PanelBlur(
        backgroundModifier = Modifier.couiMaterialBlur(
            backdrop = backdrop,
            style = style(COUITheme.colorScheme.isDark),
        ),
        backgroundColor = Color.Transparent,
    )
}

private fun MaterialBackdropSpec.toViewBlurStyle(): ViewBlurStyle = ViewBlurStyle(
    blurRadiusPx = blurRadiusPx,
    layer1 = layer1,
    mode1 = mode1,
    layer2 = layer2,
    mode2 = mode2,
)

private fun MaterialBlurSpec.toMaterialBlurStyle(): MaterialBlurStyle = MaterialBlurStyle(
    blurRadiusPx = blurRadiusPx,
    mixColor = mixColor,
    blendColor = blendColor,
    blendMode = when (blendMode) {
        MaterialBlurBlendMode.Overlay -> MaterialBlendMode.Overlay
        MaterialBlurBlendMode.ColorDodge -> MaterialBlendMode.ColorDodge
        MaterialBlurBlendMode.GlowOverlay -> MaterialBlendMode.GlowOverlay
        MaterialBlurBlendMode.GlowColorDodge -> MaterialBlendMode.GlowColorDodge
    },
)
