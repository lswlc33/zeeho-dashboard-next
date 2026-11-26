package io.github.lswlc33.zeehowebnext

fun main() {
    var checks = 0
    fun expect(ok: Boolean) { check(ok); checks++ }
    for (scale in listOf(1f, 1.15f, 1.3f, 1.6f, 2f, 3f, Float.NaN)) {
        val plain = CouiHomeLayoutPolicy.hero(false, scale)
        val tires = CouiHomeLayoutPolicy.hero(true, scale)
        expect(plain.tireReserve == 0f)
        expect(tires.tireReserve >= 22f)
        expect(plain.readoutHeight == tires.readoutHeight)
        expect(plain.artHeight == tires.artHeight)
        expect(plain.artHeight > plain.readoutHeight)
        expect(tires.stageHeight > plain.stageHeight)
        expect(tires.stageHeight.isFinite())
        val expectedScale = if (scale.isNaN()) 1f else scale.coerceIn(1f, 2f)
        expect(plain.stageHeight <= 132f + (expectedScale - 1f) * 90f)
        expect(tires.stageHeight < 132f + (expectedScale - 1f) * 90f + 38f * expectedScale)
        for (cardWidth in listOf(140f, 158f, 183.5f, 210f)) {
            val ratio = CouiHomeLayoutPolicy.duoHeight(cardWidth, scale) / cardWidth
            expect(ratio in 1.03f..1.17f)
            if (expectedScale == 1f) expect(ratio in 1.03f..1.05f)
        }
    }
    for (cardWidth in listOf(332f, 360f, 384f, 430f, 480f)) {
        val contentWidth = cardWidth - 32f
        val plannedArtworkRatio = CouiHomeLayoutPolicy.heroArtWidthFraction(contentWidth, 1f) * contentWidth / cardWidth
        expect(plannedArtworkRatio in 0.57f..0.60f)
        expect(CouiHomeLayoutPolicy.heroArtWidthFraction(contentWidth, 2f) < CouiHomeLayoutPolicy.heroArtWidthFraction(contentWidth, 1f))
    }
    expect(CouiHomeLayoutPolicy.heroArtWidthFraction(256f, 1f) < CouiHomeLayoutPolicy.heroArtWidthFraction(300f, 1f))
    expect(CouiHomeLayoutPolicy.hero(true, 1f).stageHeight == 154f)
    expect(CouiHomeLayoutPolicy.batteryTone(69.0, false) == CouiHomeLayoutPolicy.BatteryTone.Normal)
    expect(CouiHomeLayoutPolicy.batteryTone(30.0, false) == CouiHomeLayoutPolicy.BatteryTone.Normal)
    expect(CouiHomeLayoutPolicy.batteryTone(29.9, false) == CouiHomeLayoutPolicy.BatteryTone.Low)
    expect(CouiHomeLayoutPolicy.batteryTone(20.0, false) == CouiHomeLayoutPolicy.BatteryTone.Low)
    expect(CouiHomeLayoutPolicy.batteryTone(19.9, false) == CouiHomeLayoutPolicy.BatteryTone.Critical)
    expect(CouiHomeLayoutPolicy.batteryTone(10.0, true) == CouiHomeLayoutPolicy.BatteryTone.Charging)
    expect(CouiHomeLayoutPolicy.batteryTone(null, false) == CouiHomeLayoutPolicy.BatteryTone.Unknown)
    expect(CouiHomeLayoutPolicy.batteryTone(null, true) == CouiHomeLayoutPolicy.BatteryTone.Unknown)
    expect(CouiHomeLayoutPolicy.batteryTone(Double.NaN, false) == CouiHomeLayoutPolicy.BatteryTone.Unknown)
    expect(CouiHomeLayoutPolicy.batteryTone(101.0, false) == CouiHomeLayoutPolicy.BatteryTone.Unknown)
    for (hasLocalSessions in listOf(false, true)) {
        for (charging in listOf(false, true)) {
            expect(CouiHomeLayoutPolicy.showBatteryInfo(false, hasLocalSessions, charging) == (hasLocalSessions || charging))
            expect(!CouiHomeLayoutPolicy.showBatteryInfo(true, hasLocalSessions, charging))
        }
    }
    var stack = listOf("")
    for (route in listOf("tasks", "automation", "logs")) stack = CouiRoutePolicy.open(stack, route)
    expect(stack == listOf("", "tasks", "automation", "logs"))
    stack = CouiRoutePolicy.back(stack); expect(stack.last() == "automation")
    stack = CouiRoutePolicy.back(stack); expect(stack.last() == "tasks")
    stack = CouiRoutePolicy.back(stack); expect(stack == listOf(""))
    expect(CouiRoutePolicy.back(stack) == stack)
    expect(CouiRoutePolicy.open(listOf("", "tasks"), "tasks") == listOf("", "tasks"))
    expect(CouiRoutePolicy.open(listOf("", "tasks", "automation"), "tasks") == listOf("", "tasks"))
    expect(CouiRoutePolicy.open(listOf("", "accounts", "capture"), "") == listOf(""))
    expect(CouiRoutePolicy.open(emptyList(), "battery") == listOf("", "battery"))
    expect(CouiRoutePolicy.back(emptyList()) == listOf(""))
    println("PASS $checks production home layout/navigation assertions")
}
