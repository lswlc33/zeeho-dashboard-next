package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardColors
import io.github.suqi8.coui.kmp.basic.CardDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics

internal fun Modifier.dashboardCardHeight(): Modifier = animateContentSize(
    animationSpec = tween(200, easing = FastOutSlowInEasing),
    alignment = Alignment.TopStart,
)

/** Keep the slot in the list. Its margin belongs to the content and collapses with it. */
@Composable
internal fun DashboardCardVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    animateInitial: Boolean = false,
    content: @Composable (active: Boolean) -> Unit,
) {
    val visibility = remember(animateInitial) { MutableTransitionState(visible && !animateInitial) }
    visibility.targetState = visible
    AnimatedVisibility(
        visibleState = visibility,
        modifier = if (visible) modifier else modifier.clearAndSetSemantics { },
        enter = expandVertically(tween(220, easing = FastOutSlowInEasing), expandFrom = Alignment.Top) +
            fadeIn(tween(160, easing = LinearOutSlowInEasing)),
        exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Top) +
            fadeOut(tween(160)),
    ) {
        // Keep geometry only when a revoked or absent payload must leave immediately.
        val measured = remember { SlotSize() }
        val input = if (visible) Modifier else Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
        Column(input.layout { measurable, constraints ->
            val child = measurable.measure(constraints)
            if (visible) measured.height = child.height
            layout(child.width, measured.height) { child.placeRelative(0, 0) }
        }) { content(visible) }
    }
}

private class SlotSize(var height: Int = 0)

/** Measure inside the COUI surface so the background, corners and hit bounds resize together. */
@Composable
internal fun DashboardCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = CardDefaults.CornerRadius,
    insideMargin: PaddingValues = CardDefaults.InsideMargin,
    colors: CardColors = CardDefaults.defaultColors(),
    onClick: (() -> Unit)? = null,
    animateHeight: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val body: @Composable ColumnScope.() -> Unit = if (animateHeight) {
        { Column(Modifier.dashboardCardHeight(), content = content) }
    } else content

    if (onClick == null) {
        Card(modifier, cornerRadius, insideMargin, colors, content = body)
        return
    }
    Card(modifier, cornerRadius, insideMargin, colors, onClick = onClick, content = body)
}
