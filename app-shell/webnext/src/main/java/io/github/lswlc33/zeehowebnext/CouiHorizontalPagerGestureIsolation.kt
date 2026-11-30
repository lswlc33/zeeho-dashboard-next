package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity

/**
 * Observe the whole card, including AndroidView descendants, without claiming any pointer change.
 * Attach after the card's outer padding so page gutters keep their ordinary horizontal paging.
 *
 * Hoist [onLockedChanged] to the pager owner and set userScrollEnabled = !locked there. Also attach
 * [horizontalPagerTouchLockBoundary] outside the pager's scrollable to guard its direct drag path
 * synchronously while the enabled-state recomposition is pending. This guards displacement; the
 * pager detector's enabled flag still updates on recomposition, so AndroidView dispatch needs
 * device verification. Do not key/remove this observer when the lock changes. The single callback belongs to this card; independent cards need their
 * own lock state (combined with OR by their pager owner).
 */
internal fun Modifier.lockHorizontalPagerWhileTouched(
    onLockedChanged: (Boolean) -> Unit,
): Modifier = this.then(HorizontalPagerTouchObserverElement(onLockedChanged))

/**
 * Must be on the HorizontalPager modifier or a wrapper OUTSIDE its scrollable, not on the card.
 * A card-only nestedScroll cannot intercept the pager's own pointer-driven drag. Reading the
 * hoisted lambda at dispatch time closes the DOWN-to-recomposition window for pager displacement.
 * Only nested scroll's horizontal distance/velocity is claimed; vertical page scrolling passes.
 */
internal fun Modifier.horizontalPagerTouchLockBoundary(
    isLocked: () -> Boolean,
): Modifier = composed {
    val latestIsLocked by rememberUpdatedState(isLocked)
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                Offset(pagerTouchLockHorizontalConsumption(latestIsLocked(), available.x), 0f)

            override suspend fun onPreFling(available: Velocity): Velocity =
                Velocity(pagerTouchLockHorizontalConsumption(latestIsLocked(), available.x), 0f)
        }
    }
    this.nestedScroll(connection)
}

private data class HorizontalPagerTouchObserverElement(
    val onLockedChanged: (Boolean) -> Unit,
) : ModifierNodeElement<HorizontalPagerTouchObserverNode>() {
    override fun create() = HorizontalPagerTouchObserverNode(onLockedChanged)

    override fun update(node: HorizontalPagerTouchObserverNode) {
        node.updateCallback(onLockedChanged)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "lockHorizontalPagerWhileTouched"
    }
}

private class HorizontalPagerTouchObserverNode(
    onLockedChanged: (Boolean) -> Unit,
) : Modifier.Node(), PointerInputModifierNode {
    private val session = CouiHorizontalPagerTouchSession(onLockedChanged)

    fun updateCallback(onLockedChanged: (Boolean) -> Unit) {
        session.onLockedChanged = onLockedChanged
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        when (pass) {
            PointerEventPass.Initial -> session.onInitialPointerFrame(pointerEvent.changes.count { it.pressed })
            PointerEventPass.Final -> session.onFinalPointerFrame()
            else -> Unit
        }
        // Observation only, even when AndroidView consumes in Main. No consume()/interop filter.
    }

    override fun onCancelPointerInput() {
        session.reset()
    }

    override fun onDetach() {
        session.reset()
    }
}
