package io.github.lswlc33.zeehowebnext

fun main() {
    var assertions = 0
    fun expect(value: Boolean) { check(value); assertions++ }
    expect(CouiHomeInteractionPolicy.metric(null) == "voltage")
    expect(CouiHomeInteractionPolicy.metric("unknown") == "voltage")
    var metric = "voltage"
    repeat(12) { index ->
        metric = CouiHomeInteractionPolicy.nextMetric(metric)
        expect(metric == listOf("range", "hidden", "voltage")[index % 3])
    }
    fun taps(times: List<Long>): List<Boolean> {
        var state = CouiVersionTapState()
        return times.map { at -> CouiHomeInteractionPolicy.versionTap(state, at).let { state = it.first; it.second } }
    }
    expect(taps(listOf(100L, 200L, 300L)) == listOf(false, false, true))
    expect(taps(listOf(0L, 2500L, 5000L)) == listOf(false, false, true))
    expect(taps(listOf(0L, 2501L, 2600L)) == listOf(false, false, false))
    expect(taps(listOf(5000L, 5100L, 100L, 200L, 300L)) == listOf(false, false, false, false, true))
    expect(taps((0L..5L).map { it * 100L }) == listOf(false, false, true, false, false, true))
    println("PASS $assertions home interaction assertions: persisted metric cycle and three-tap time boundaries")
}
