// Copyright 2026, compose-coui-ui contributors
// SPDX-License-Identifier: Apache-2.0
// App-local titleless/actionless rich-text adaptation; upstream revision is documented below.
package io.github.lswlc33.zeehowebnext

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.lerp
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TopTipsDefaults
import io.github.suqi8.coui.kmp.squircle.squircleSurface
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.roundToInt

// User-requested automotive indicator colors must remain green/blue/red regardless of theme accent.
// Paired shades keep names legible on the light/dark TopTips container; all other colors use COUI.
private val LAMP_GREEN_LIGHT = Color(0xFF187D36)
private val LAMP_GREEN_DARK = Color(0xFF69D98A)
private val LAMP_BLUE_LIGHT = Color(0xFF005FC7)
private val LAMP_BLUE_DARK = Color(0xFF79B8FF)
private val LAMP_RED_LIGHT = Color(0xFFC62828)
private val LAMP_RED_DARK = Color(0xFFFF8585)

@Composable
internal fun gaugeLightMessage(raw: Double?): AnnotatedString? {
    val indicators = CouiGaugePolicy.lightIndicators(raw)
    if (indicators.isEmpty()) return null
    val dark = COUITheme.colorScheme.isDark
    val labels = indicators.map { light ->
        val name = stringResource(when (light) {
            1 -> R.string.cg_light_left
            2 -> R.string.cg_light_right
            3 -> R.string.cg_light_hazard
            8 -> R.string.cg_light_low
            else -> R.string.cg_light_high
        })
        val color = when (light) {
            3 -> if (dark) LAMP_RED_DARK else LAMP_RED_LIGHT
            4 -> if (dark) LAMP_BLUE_DARK else LAMP_BLUE_LIGHT
            else -> if (dark) LAMP_GREEN_DARK else LAMP_GREEN_LIGHT
        }
        name to color
    }
    val separator = stringResource(R.string.cg_light_separator)
    val joined = labels.joinToString(separator) { it.first }
    val message = stringResource(R.string.cg_light_on, joined)
    return buildAnnotatedString {
        append(message)
        var start = message.indexOf(joined)
        if (start >= 0) labels.forEach { (name, color) ->
            // Names only: separators and the localized on-text inherit TopTips contentColor.
            addStyle(SpanStyle(color = color), start, start + name.length)
            start += name.length + separator.length
        }
    }
}

// 只保存上一次有效灯效，不参与快照状态，避免提示跟着逐帧回零反复收起/展开。
private class GaugeLightHold { var text: AnnotatedString? = null; var at: Long = 0L }

/** 灯效样本可能逐帧回零（转向灯闪烁、完整布局补 0）；保持 last-good 一段时间，让提示只在真正换灯时变化。 */
@Composable
internal fun rememberStableLightMessage(raw: Double?, now: Long, holdMs: Long = 2_000L): AnnotatedString? {
    val sampled = gaugeLightMessage(raw)
    val hold = remember { GaugeLightHold() }
    if (sampled != null) { hold.text = sampled; hold.at = now }
    else if (hold.text != null && now - hold.at > holdMs) hold.text = null
    return sampled ?: hold.text
}

/**
 * COUI 2.1.0 TopTips exposes only String text and no message slot. This narrow adaptation
 * retains its titleless/actionless layout, reveal and corner transitions for colored lamp names.
 * Source: suqi8/coui 550c1c51a18ca97eec7b706cdafb2a8fb6da4ff0, TopTips.kt (Apache-2.0).
 * Recheck against the library when upgrading COUI; connection/retry tips use the original widget.
 */
@Composable
internal fun GaugeLightTopTips(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
) {
    val easing = remember { CubicBezierEasing(0.33f, 0f, 0.67f, 1f) }
    val reveal = remember { Animatable(if (visible) 1f else 0f) }
    LaunchedEffect(visible) { reveal.animateTo(if (visible) 1f else 0f, tween(250, easing = easing)) }
    if (!visible && reveal.value == 0f) return
    val colors = TopTipsDefaults.topTipsColors()
    val style = TopTipsDefaults.textStyle()
    BoxWithConstraints(modifier, propagateMinConstraints = true) {
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val available = if (constraints.hasBoundedWidth) with(density) {
            (maxWidth - TopTipsDefaults.HorizontalPadding * 2).roundToPx().coerceAtLeast(0)
        } else Constraints.Infinity
        val singleLine = !constraints.hasBoundedWidth || measurer.measure(
            text = text, style = style, constraints = Constraints(maxWidth = available),
        ).lineCount == 1
        val cornerTarget = if (singleLine) 0f else 1f
        val corner = remember { Animatable(cornerTarget) }
        LaunchedEffect(cornerTarget) { corner.animateTo(cornerTarget, tween(300, easing = easing)) }
        val radius = lerp(TopTipsDefaults.SingleLineCornerRadius, TopTipsDefaults.CornerRadius, corner.value)
        val weight = TopTipsDefaults.SingleLineWeight + (TopTipsDefaults.Weight - TopTipsDefaults.SingleLineWeight) * corner.value
        Box {
            Box(Modifier.matchParentSize().gaugeLightRevealHeight { reveal.value }
                .squircleSurface(color = colors.containerColor, cornerRadius = radius, weight = weight))
            Box(Modifier.fillMaxWidth().graphicsLayer { alpha = reveal.value }.drawWithContent {
                clipRect(bottom = size.height * reveal.value) { this@drawWithContent.drawContent() }
            }.padding(horizontal = TopTipsDefaults.HorizontalPadding, vertical = TopTipsDefaults.VerticalPadding)) {
                Box(Modifier.fillMaxWidth().defaultMinSize(minHeight = TopTipsDefaults.TextMinHeight),
                    contentAlignment = Alignment.CenterStart) {
                    Text(text, color = colors.contentColor, style = style)
                }
            }
        }
    }
}

// TopTips outline reveal: preserve full layout height while remeasuring the rounded surface.
private fun Modifier.gaugeLightRevealHeight(progress: () -> Float): Modifier = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val revealed = (height * progress().coerceIn(0f, 1f)).roundToInt()
    val placeable = measurable.measure(Constraints.fixed(width, revealed))
    layout(width, height) { if (revealed > 0) placeable.place(0, 0) }
}
