package io.github.lswlc33.zeehowebnext

/** Pointer lifetime only: direction and movement do not transfer ownership to the pager. */
internal class CouiHorizontalPagerTouchSession(
    var onLockedChanged: (Boolean) -> Unit,
) {
    var locked: Boolean = false
        private set
    private var releaseAfterFinal = false

    fun onInitialPointerFrame(pressedPointerCount: Int) {
        require(pressedPointerCount >= 0)
        releaseAfterFinal = pressedPointerCount == 0
        if (pressedPointerCount > 0) setLocked(true)
    }

    // The last UP must reach children while the parent is still locked.
    fun onFinalPointerFrame() {
        if (releaseAfterFinal) reset()
    }

    // Both platform CANCEL and modifier detachment finish this owner's lease.
    fun reset() {
        releaseAfterFinal = false
        setLocked(false)
    }

    private fun setLocked(value: Boolean) {
        if (locked == value) return
        locked = value
        onLockedChanged(value)
    }
}

/** Used for drag distance and fling velocity alike; the vertical component is never claimed. */
internal fun pagerTouchLockHorizontalConsumption(locked: Boolean, availableX: Float): Float =
    if (locked) availableX else 0f
