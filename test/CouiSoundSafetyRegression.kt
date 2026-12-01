package io.github.lswlc33.zeehowebnext

fun main() {
    var assertions = 0
    fun expect(ok: Boolean) { assertions++; check(ok) }
    val early = CouiSoundWriteProgress(3)
    early.acknowledge(0)
    expect(early.result() == null)
    early.submit(); early.acknowledge(0); early.written()
    expect(early.result() == null)
    early.submit(); early.acknowledge(0); early.written()
    expect(early.result() == null)
    early.submit(); early.written()
    expect(early.result() == null) // early ACK was discarded, not saved for later
    early.acknowledge(0)
    expect(early.result() == 0)
    val ordered = CouiSoundWriteProgress(2)
    ordered.submit(); ordered.written(); ordered.submit()
    ordered.acknowledge(0) // vehicle notify may arrive before final Android callback
    expect(ordered.result() == null)
    ordered.written(); expect(ordered.result() == 0)
    val failed = CouiSoundWriteProgress(1)
    failed.submit(); failed.acknowledge(2)
    expect(failed.result() == null) // a failed write never gets written()
    failed.written(); expect(failed.result() == 2)
    expect(runCatching { failed.written() }.isFailure)
    val operation = CouiSoundOperation()
    val original = operation.capture()
    expect(operation.isCurrent(original, true))
    expect(!operation.isCurrent(original, false))
    operation.invalidate() // pause/dispose closes confirmation permanently
    expect(!operation.isCurrent(original, true))
    val next = operation.capture()
    expect(operation.isCurrent(next, true))
    operation.invalidate()
    expect(!operation.isCurrent(next, true))
    println("PASS $assertions sound ACK ordering and lifecycle invalidation assertions")
}
