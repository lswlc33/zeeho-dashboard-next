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
    expect(CouiRoutePolicy.open(listOf("", "wallpapers"), "wallpaper_experimental") == listOf("", "wallpapers", "wallpaper_experimental"))
    expect(CouiRoutePolicy.open(listOf("", "wallpaper_experimental"), "accounts") == listOf("", "wallpaper_experimental", "accounts"))
    expect(CouiRoutePolicy.back(listOf("", "wallpapers", "wallpaper_experimental", "accounts")) == listOf("", "wallpapers", "wallpaper_experimental"))
    expect(CouiRoutePolicy.back(listOf("", "wallpaper_experimental")) == listOf(""))
    val date = "2026-11-01"
    val tripKey = "trip/1:2"
    val day = CouiRoutePolicy.rideDay(date)
    val trip = CouiRoutePolicy.rideTrip(date, tripKey)
    expect(CouiRoutePolicy.rideDayArgs(day) == date)
    expect(CouiRoutePolicy.rideTripArgs(trip) == (date to tripKey))
    expect(CouiRoutePolicy.rideTripArgs(day) == null)
    expect(CouiRoutePolicy.rideDayArgs(trip) == null)
    val monthStack = listOf("", "ride")
    val dayStack = CouiRoutePolicy.open(monthStack, day)
    val tripStack = CouiRoutePolicy.open(dayStack, trip)
    expect(tripStack == listOf("", "ride", day, trip))
    expect(CouiRoutePolicy.back(tripStack) == dayStack)
    expect(CouiRoutePolicy.back(dayStack) == monthStack)
    expect(CouiRoutePolicy.open(tripStack, trip) == tripStack)
    println("PASS $checks production home layout/navigation assertions")
}
