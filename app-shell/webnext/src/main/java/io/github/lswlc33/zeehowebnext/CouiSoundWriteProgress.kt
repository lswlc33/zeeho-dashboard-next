package io.github.lswlc33.zeehowebnext

/** Actor-owned write/notification ordering; an ACK never completes unwritten packets. */
internal class CouiSoundWriteProgress(private val total: Int) {
    init { require(total > 0) }
    private var submitted = 0
    private var completed = 0
    private var acknowledgement: Int? = null

    fun submit() {
        check(submitted == completed && submitted < total)
        submitted++
    }

    fun written() {
        check(submitted == completed + 1)
        completed++
    }

    fun acknowledge(result: Int) {
        // Only a notification while/after the final write can belong to this transfer.
        if (submitted == total && acknowledgement == null) acknowledgement = result
    }

    fun result(): Int? = acknowledgement?.takeIf { completed == total }
}
