package io.github.lswlc33.zeehowebnext

import androidx.compose.ui.Modifier
import androidx.compose.ui.elements
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.TestNestedScrollElement
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.runBlocking

/** Synthetic offline pointer dispatch: real production node/policy, small Compose API boundaries. */
fun main() = runBlocking {
    var assertions = 0
    fun expect(value: Boolean, message: String) { check(value) { message }; assertions++ }
    val transitions = mutableListOf<Boolean>()
    var locked = false
    val modifier = Modifier.lockHorizontalPagerWhileTouched { locked = it; transitions += it }
    @Suppress("UNCHECKED_CAST")
    val element = modifier.elements().single() as ModifierNodeElement<Modifier.Node>
    val node = element.create()
    val observer = node as PointerInputModifierNode
    val bounds = IntSize(360, 320)
    fun initial(vararg changes: PointerInputChange): PointerEvent {
        val event = PointerEvent(changes.toList())
        val consumed = changes.map { it.consumed }
        observer.onPointerEvent(event, PointerEventPass.Initial, bounds)
        expect(changes.map { it.consumed } == consumed, "Initial must not consume WebView/click events")
        return event
    }
    fun finish(event: PointerEvent) {
        val consumed = event.changes.map { it.consumed }
        observer.onPointerEvent(event, PointerEventPass.Main, bounds)
        observer.onPointerEvent(event, PointerEventPass.Final, bounds)
        expect(event.changes.map { it.consumed } == consumed, "Main/Final must preserve child event ownership")
    }
    val boundary = Modifier.horizontalPagerTouchLockBoundary { locked }
        .elements().filterIsInstance<TestNestedScrollElement>().single().connection
    fun scroll(x: Float, y: Float) = boundary.onPreScroll(Offset(x, y), NestedScrollSource.UserInput)
    expect(scroll(42f, 13f) == Offset.Zero, "Outside card must retain horizontal paging")
    val down = initial(PointerInputChange(1, true))
    expect(locked, "DOWN must synchronously lock before child Main or recomposition")
    expect(scroll(42f, 13f) == Offset(42f, 0f), "Pager direct drag must be stopped without swallowing vertical scroll")
    expect(boundary.onPreFling(Velocity(-700f, 400f)) == Velocity(-700f, 0f), "Fling boundary must keep vertical velocity")
    finish(down)
    // Horizontal, vertical, diagonal, reversal and movement outside bounds all keep the same lease.
    for ((x, y) in listOf(80f to 0f, 0f to 110f, -90f to -120f, 500f to 700f)) {
        val move = initial(PointerInputChange(1, true, x = x, y = y))
        expect(locked, "Direction or leaving card must not release a DOWN-started lease")
        expect(scroll(x, y).y == 0f, "No vertical nested-scroll consumption")
        finish(move)
    }
    // A consumed AndroidView event remains visible to the Initial observer and is never rewritten.
    finish(initial(PointerInputChange(1, true, consumed = true), PointerInputChange(2, true)))
    expect(locked, "Second pointer must not transfer ownership")
    finish(initial(PointerInputChange(1, false), PointerInputChange(2, true)))
    expect(locked, "Lifting original pointer must keep lock until the last pointer lifts")
    val up = initial(PointerInputChange(2, false))
    expect(locked, "Last UP must reach child Main while lock remains held")
    finish(up)
    expect(!locked, "Last UP Final must release")
    expect(transitions == listOf(true, false), "Exactly one lock/release pair per complete stream")
    expect(scroll(-42f, 13f) == Offset.Zero, "Outside-card paging recovers after UP")
    // Two short tap streams remain intact for the child's double-tap recognizer.
    repeat(2) { finish(initial(PointerInputChange(3, true))); finish(initial(PointerInputChange(3, false))) }
    expect(transitions.takeLast(4) == listOf(true, false, true, false), "Double-tap must retain both complete streams")
    finish(initial(PointerInputChange(4, true)))
    observer.onCancelPointerInput()
    observer.onCancelPointerInput()
    expect(!locked && transitions.takeLast(2) == listOf(true, false), "CANCEL is idempotent and restores pager")
    finish(initial(PointerInputChange(5, true)))
    val previousTransitions = transitions.size
    node.onDetach()
    node.onDetach()
    expect(!locked && transitions.size == previousTransitions + 1, "Disposal releases exactly once")
    // Recomposition updates callbacks without resetting a stream or emitting a false release.
    val updates = mutableListOf<Boolean>()
    val second = Modifier.lockHorizontalPagerWhileTouched { locked = it; updates += it }
    @Suppress("UNCHECKED_CAST")
    val nextElement = second.elements().single() as ModifierNodeElement<Modifier.Node>
    finish(initial(PointerInputChange(6, true)))
    nextElement.update(node)
    expect(locked, "Callback update must not end active touch")
    finish(initial(PointerInputChange(6, false)))
    expect(updates == listOf(false) && !locked, "Release must use latest hoisted callback")
    // The standalone state machine also resets an UP pending Final on cancellation.
    val policyTransitions = mutableListOf<Boolean>()
    val policy = CouiHorizontalPagerTouchSession { policyTransitions += it }
    policy.onInitialPointerFrame(2); policy.onInitialPointerFrame(0); policy.reset(); policy.onFinalPointerFrame()
    expect(policyTransitions == listOf(true, false) && !policy.locked, "Cancel between Initial/Final cannot leave stale lock")
    expect(pagerTouchLockHorizontalConsumption(false, -13f) == 0f, "Unlocked horizontal component must pass")
    println("PASS " + assertions + " hero pager gesture assertions: full pointer lifetime, AndroidView ownership, multipointer, cancel/dispose, x-only scroll/fling")
}
