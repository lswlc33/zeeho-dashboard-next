package io.github.lswlc33.zeehowebnext

/** Synthetic values only; executes production size, reset-comparison, swap and identity policies. */
fun main() {
    var checks = 0
    fun verify(value: Boolean, message: String) { check(value) { message }; checks++ }
    val defaults = CouiWidgetSettings(0, "", "", "", -1, 0, listOf("total"),
        listOf("soc", "range", "speed", "odo", "voltage", "current"), listOf("soc", "range"))
    for (size in couiWidgetSizes) {
        verify(couiWidgetEditingSize(defaults, size) == size, "Global preview accepts $size")
        verify(couiWidgetEditingSize(defaults.copy(id = 101, size = size), "4x4") == size, "Provider size wins for $size")
    }
    verify(couiWidgetEditingSize(defaults, "unknown") == null, "Unknown preview size is rejected")
    verify(couiWidgetEditingSize(defaults.copy(id = 101, size = ""), "4x4") == null, "Unknown provider is not silently 4x4")
    verify(defaults.stats("1x1").isEmpty() && defaults.stats("2x2").size == 1, "Only the mini provider has no slots")
    verify(defaults.stats("4x4").size == 6 && defaults.stats("4x2").size == 2, "Size-specific layouts remain separate")
    verify(couiWidgetChooseStat(defaults.stats2x2, "2x2", 0, "soc") == listOf("soc"), "Small metric replaces one slot")
    val six = defaults.stats4x4
    verify(couiWidgetChooseStat(six, "4x4", 0, "range") == listOf("range", "soc", "speed", "odo", "voltage", "current"), "Duplicate metric swaps slots")
    verify(couiWidgetChooseStat(six, "4x4", 2, "temperature") == listOf("soc", "range", "temperature", "odo", "voltage", "current"), "Unused metric replaces one slot")
    verify(couiWidgetChooseStat(six, "4x4", 0, "soc") == six, "Choosing current metric preserves values")
    verify(couiWidgetChooseStat(defaults.stats4x2, "4x2", 0, "range") == listOf("range", "soc"), "Two-slot layout swaps independently")
    verify(six == defaults.stats4x4 && defaults.stats4x2 == listOf("soc", "range"), "Slot policy does not mutate snapshots")
    for ((ids, size) in listOf(six to "4x2", listOf("soc", "soc") to "4x2", six to "2x2", emptyList<String>() to "4x4"))
        verify(couiWidgetChooseStat(ids, size, 0, "range") == null, "Malformed size/list is rejected")
    for (slot in listOf(-1, 6)) verify(couiWidgetChooseStat(six, "4x4", slot, "range") == null, "Stale slot is rejected")
    verify(couiWidgetChooseStat(six, "4x4", 0, " ") == null, "Empty metric is rejected")
    val global = defaults.copy(vin = "SYNTHETIC-VEHICLE", dark = 3, tap = 1, stats4x2 = listOf("speed", "range"))
    val inherited = global.copy(id = 101, size = "4x2", vehicle = "Synthetic display name")
    verify(inherited.sameOptions(global), "Instance reset compares effective global values, ignoring id/provider/name")
    verify(!inherited.sameOptions(defaults), "Customized globals are not built-in defaults")
    val changes = listOf(global.copy(vin = ""), global.copy(dark = -1),
        global.copy(tap = 0), global.copy(stats2x2 = listOf("soc")),
        global.copy(stats4x4 = six.reversed()), global.copy(stats4x2 = global.stats4x2.reversed()))
    for (changed in changes) verify(!inherited.sameOptions(changed), "Every persisted option participates in readback/reset checks")
    val owner = CouiWidgetSettingsOwner("SYNTHETIC-ACCOUNT", "SYNTHETIC-VEHICLE", 7, 11)
    verify(owner == owner.copy(), "Same owner can receive its result")
    for (changed in listOf(owner.copy(accountId = "OTHER"), owner.copy(vin = "OTHER"), owner.copy(accountEpoch = 8), owner.copy(vehicleEpoch = 12)))
        verify(owner != changed, "Owner or epoch switch rejects stale result, including A to B to A")
    verify(CouiWidgetSettingsOwner("", "", 0, 0) == CouiWidgetSettingsOwner("", "", 0, 0), "Signed-out local widget editing is supported")
    println("Widget settings production policy contract: $checks checks passed")
}
