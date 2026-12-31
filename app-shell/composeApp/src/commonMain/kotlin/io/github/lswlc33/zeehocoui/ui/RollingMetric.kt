package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import io.github.suqi8.coui.kmp.basic.RollingNumber
import io.github.suqi8.coui.kmp.basic.Text

internal val LocalResultAnimationsReady = compositionLocalOf { true }
internal val LocalHomeProgressiveReveal = compositionLocalOf { false }

/** Mount only with an available Home result; its first drawn frame starts transparent. */
@Composable
internal fun Modifier.homeResultReveal(): Modifier {
    if (!LocalHomeProgressiveReveal.current) return this
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(alpha) { alpha.animateTo(1f, tween(240, easing = FastOutSlowInEasing)) }
    return graphicsLayer { this.alpha = alpha.value }
}

private fun String.hasMetricNumber() = any { it in '0'..'9' }

private val metricParts = Regex("[0-9]+|[^0-9]+")

/** Keep signs, separators, precision and units from the page formatter. COUI rolls integers only. */
@Composable
internal fun RollingMetric(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    rollOnesDigit: Boolean = true,
    textAlign: TextAlign? = null,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    val progressive = LocalHomeProgressiveReveal.current
    val ready = LocalResultAnimationsReady.current
    AnimatedContent(
        targetState = text,
        contentKey = { it.hasMetricNumber() },
        transitionSpec = {
            if (progressive || !ready || !targetState.hasMetricNumber()) return@AnimatedContent EnterTransition.None togetherWith ExitTransition.None
            (fadeIn(tween(360)) + slideInVertically(tween(360)) { it / 2 }) togetherWith fadeOut(tween(220))
        },
        label = "metric-known-transition",
    ) { current ->
        if (!current.hasMetricNumber()) {
            Text(current, modifier, style = style, color = color, textAlign = textAlign, maxLines = 1, softWrap = false, overflow = overflow)
            return@AnimatedContent
        }
    val alignment = when (textAlign ?: style.textAlign) {
        TextAlign.Center -> Alignment.CenterHorizontally
        TextAlign.End, TextAlign.Right -> Alignment.End
        else -> Alignment.Start
    }
    val parts = remember(current) { metricParts.findAll(current).map { it.value }.toList() }
    Row(
        modifier.homeResultReveal().clearAndSetSemantics { this.text = AnnotatedString(current) }
            .wrapContentWidth(alignment)
            .layout { measurable, constraints ->
                // Fit the whole reading in narrow tiles; clipping a digit would change its meaning.
                val reading = measurable.measure(constraints.copy(maxWidth = Constraints.Infinity))
                val width = minOf(reading.width, constraints.maxWidth)
                layout(width, reading.height) {
                    if (width == reading.width) {
                        reading.place(0, 0)
                        return@layout
                    }
                    reading.placeWithLayer(0, 0) {
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        scaleX = width.toFloat() / reading.width
                        scaleY = scaleX
                    }
                }
            }
            .drawWithContent {
                // Contain vertical rolls without cutting off the sides of italic HUD glyphs.
                clipRect(left = -size.height, right = size.width + size.height) { this@drawWithContent.drawContent() }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        parts.forEachIndexed { index, part ->
            val number = part.toIntOrNull()
            val instantFraction = !rollOnesDigit && index > 0 && parts[index - 1] == "."
            if (!ready || number == null || instantFraction) {
                Text(part, style = style, color = color, maxLines = 1, softWrap = false)
                return@forEachIndexed
            }
            // COUI 2.3 rolls the whole number on a length change, even with instant ones.
            key(index, if (rollOnesDigit) 0 else part.length) {
                RollingNumber(value = number, rollOnesDigit = rollOnesDigit, minDigits = part.length, style = style, color = color)
            }
        }
    }
    }
}
