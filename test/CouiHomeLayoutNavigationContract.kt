package io.github.lswlc33.zeehowebnext

fun main() {
    var checks = 0
    fun expect(ok: Boolean) { check(ok); checks++ }
    for (scale in listOf(1f, 1.15f, 1.3f, 1.6f, 2f, 3f, Float.NaN)) {
        val plain = CouiHomeLayoutPolicy.hero(false, scale)
        val tires = CouiHomeLayoutPolicy.hero(true, scale)
        expect(plain.tireReserve == 0f)
        expect(tires.tireReserve >= 38f)
        expect(plain.readoutHeight == tires.readoutHeight)
        expect(tires.stageHeight > plain.stageHeight)
        expect(tires.stageHeight.isFinite())
    }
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
