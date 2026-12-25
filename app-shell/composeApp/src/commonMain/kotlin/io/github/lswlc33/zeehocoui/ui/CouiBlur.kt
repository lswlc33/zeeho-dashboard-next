package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.blur.Backdrop
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.MaterialBlendMode
import io.github.suqi8.coui.kmp.blur.MaterialBlurStyle
import io.github.suqi8.coui.kmp.blur.ProgressiveBlur
import io.github.suqi8.coui.kmp.blur.ViewBlurStyle
import io.github.suqi8.coui.kmp.blur.couiMaterialBlur
import io.github.suqi8.coui.kmp.blur.couiViewBlur
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.effect.LocalPopupMaterialBlur
import io.github.suqi8.coui.kmp.blur.isRuntimeShaderSupported
import io.github.suqi8.coui.kmp.blur.rememberLayerBackdrop
import io.github.suqi8.coui.kmp.blur.progressiveTextureBlur
import io.github.suqi8.coui.kmp.effect.MaterialBackdropProvider
import io.github.suqi8.coui.kmp.effect.MaterialBackdropSpec
import io.github.suqi8.coui.kmp.effect.MaterialBlurBlendMode
import io.github.suqi8.coui.kmp.effect.MaterialBlurProvider
import io.github.suqi8.coui.kmp.effect.MaterialBlurSpec
import io.github.suqi8.coui.kmp.theme.COUITheme

/** Whether the COUI 17 material blur is used at all (wire it to a user setting). */
val LocalCouiBlurEnabled = staticCompositionLocalOf { true }

/**
 * The backdrop recording the current page, provided by [CouiPageScaffold] so dialogs, sheets and
 * menus opened from the page can blur it.
 */
val LocalPageBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/** Returns a backdrop recording a page over the window background, or null when the blur is off. */
@Composable
fun rememberPageBackdrop(
    underlay: Backdrop? = null,
    coordinates: () -> LayoutCoordinates? = { null },
): LayerBackdrop? {
    if (!LocalCouiBlurEnabled.current || !isRuntimeShaderSupported()) return null
    val background = COUITheme.colorScheme.backgroundWithCard
    return rememberLayerBackdrop {
        drawRect(background)
        if (underlay != null) {
            with(underlay) { drawBackdrop(this@rememberLayerBackdrop, coordinates()) }
        }
        drawContent()
    }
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
    var pageCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val underlay = LocalMediaWallpaperBackdrop.current
    val backdrop = rememberPageBackdrop(underlay) { pageCoordinates }
    val material = rememberMaterialBackdropProvider(backdrop)
    val popup = rememberPopupMaterialBlur(backdrop)
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { pageCoordinates = it }
            .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)) {
            CompositionLocalProvider(LocalMaterialBackdrop provides null) { content() }
        }
        CompositionLocalProvider(
            LocalPageBackdrop provides backdrop,
            LocalMaterialBackdrop provides material,
            LocalPopupMaterialBlur provides popup,
        ) {
            // The wallpaper underlay is already sampled by the page material. A
            // second progressive texture layer at the bottom has no complete
            // coordinate coverage while the list scrolls and can expose a bright
            // band. Keep the gradient for the regular opaque page surface.
            if (backdrop != null && !LocalMediaRootWallpaper.current && LocalCouiBlurEnabled.current && isRuntimeShaderSupported()) {
                Box(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).fillMaxWidth().height(144.dp).progressiveTextureBlur(backdrop = backdrop, shape = RectangleShape, blurRadius = 30f / LocalDensity.current.density, gradient = ProgressiveBlur.Bottom))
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
