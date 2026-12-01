package io.github.lswlc33.zeehowebnext

import java.util.concurrent.atomic.AtomicLong

/** A paused or replaced confirmation stays invalid after the page resumes. */
internal class CouiSoundOperation {
    private val epoch = AtomicLong()
    fun capture(): Long = epoch.get()
    fun invalidate() { epoch.incrementAndGet() }
    fun isCurrent(ticket: Long, foreground: Boolean): Boolean = foreground && epoch.get() == ticket
}
