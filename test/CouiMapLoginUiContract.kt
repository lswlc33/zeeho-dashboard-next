package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehowebnext.MapBasemapAvailability.Available
import io.github.lswlc33.zeehowebnext.MapBasemapAvailability.Pending
import io.github.lswlc33.zeehowebnext.MapBasemapAvailability.Unavailable

private fun captcha() {
    val attempt = CouiCaptchaAdjustment(10_000, 200, 610)
    check(attempt.startTime == 10_000L && !attempt.canSubmit)
    check(attempt.finish(210) == null)
    check(!attempt.move(-10, 215))
    check(attempt.move(8, 240) && attempt.move(9, 250) && attempt.move(900, 300))
    check(!attempt.move(611, 310) && attempt.canSubmit)
    check(attempt.finish(350) == listOf(
        CouiCaptchaAdjustment.Sample("down", 0, 0),
        CouiCaptchaAdjustment.Sample("move", 8, 40),
        CouiCaptchaAdjustment.Sample("move", 9, 50),
        CouiCaptchaAdjustment.Sample("move", 610, 100),
        CouiCaptchaAdjustment.Sample("up", 610, 150),
    ))
    check(!attempt.canSubmit && !attempt.move(600, 360) && attempt.finish(370) == null)

    val longAttempt = CouiCaptchaAdjustment(10_000, 200, 610)
    repeat(4094) { check(longAttempt.move(it % 2 + 1, 210L + it)) }
    check(!longAttempt.move(4, 5_000))
    check(longAttempt.finish(5_100)?.size == 4096)
    println("PASS captcha input: explicit start, real deltas/timing, bounds, one-shot submit, track limit")
}

private fun map() {
    check(mapBasemapAvailability(0, 0, 0, false, false) == Pending)
    check(mapBasemapAvailability(4, 0, 3, false, false) == Pending)
    check(mapBasemapAvailability(4, 0, 4, false, true) == Pending)
    check(mapBasemapAvailability(4, 0, 4, false, false) == Unavailable)
    check(mapBasemapAvailability(4, 0, 0, false, false) == Pending)
    check(mapBasemapAvailability(4, 1, 0, false, false) == Available)
    check(mapBasemapAvailability(4, 0, 4, true, false) == Available)
    check(CouiMapProvider.normalize("tianditu") == CouiMapProvider.AMAP)
    check(CouiMapProvider.normalize(CouiMapProvider.AMAP2) == CouiMapProvider.AMAP2)
    check(CouiMapProvider.normalize(CouiMapProvider.AMAP3) == CouiMapProvider.AMAP3)
    check(CouiMapProvider.usesStaticMap(CouiMapProvider.AMAP3))
    check(!CouiMapProvider.usesStaticMap(CouiMapProvider.AMAP))
    check(CouiMapProvider.normalize(null) == CouiMapProvider.AMAP)
    println("PASS basemap state: pending, full outage, retry, fallback, legacy provider")
}

fun main() {
    captcha()
    map()
}
