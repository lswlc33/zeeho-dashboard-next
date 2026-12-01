package io.github.lswlc33.zeehowebnext

fun main() {
    var checks = 0
    fun expect(label: String, actual: Any?, expected: Any?) {
        checks++
        check(actual == expected) { "$label: expected <$expected>, got <$actual>" }
    }
    // Synthetic URLs/IDs; fixtures preserve the captured per-slot number mapping.
    val startup = CouiSoundResource("0", "Default", "https://example.invalid/start.mp3", 9, 1)
    val shutdown = CouiSoundResource("0", "Default", "https://example.invalid/stop.mp3", 10, 2)
    val alarm = CouiSoundResource("0", "Default", "https://example.invalid/alarm.mp3", 11, 3)
    val owned = CouiSoundResource("123456", "Custom", "https://example.invalid/custom.mp3", 5)
    val rows = listOf(startup, shutdown, alarm, owned)
    for (slot in 1..4) {
        val selected = CouiSoundResource.select(rows, "0", slot)
        expect("default number in slot $slot", selected?.audioNo, mapOf(1 to 9, 2 to 10, 3 to 11)[slot])
        expect("owned sound usable in slot $slot", CouiSoundResource.select(rows, owned.id, slot), owned)
        if (selected != null) {
            expect("slot retained $slot", selected.defaultSlot, slot)
            val frame = CouiSoundFrame.build(selected.audioNo, byteArrayOf(1, 2, 3))
            expect("actual BLE file number $slot", frame[9].toInt() and 255, selected.audioNo)
        }
    }
    // Changing from a prepared alarm default must never reuse it for startup or Hello.
    expect("alarm cannot serve startup", alarm.appliesTo(1), false)
    expect("alarm cannot serve Hello", alarm.appliesTo(4), false)
    expect("startup cannot serve shutdown", startup.appliesTo(2), false)
    expect("failed/empty slot query cannot use other defaults", CouiSoundResource.select(listOf(alarm), "0", 1), null)
    expect("Hello has no captured default", CouiSoundResource.select(listOf(owned), "0", 4), null)
    expect("default without source slot rejected", CouiSoundResource.select(listOf(alarm.copy(defaultSlot = null)), "0", 3), null)
    expect("duplicate defaults rejected", CouiSoundResource.select(listOf(alarm, alarm.copy(audioNo = 12)), "0", 3), null)
    expect("no arbitrary owned fallback", CouiSoundResource.select(rows, "999999", 1), null)
    expect("no resource without ID", CouiSoundResource.select(rows, null, 1), null)
    for (invalid in listOf(0, 5, -1)) expect("invalid slot $invalid", owned.appliesTo(invalid), false)
    expect("resource identity includes URL", alarm == alarm.copy(url = "https://example.invalid/changed.mp3"), false)
    expect("resource identity includes slot", alarm == alarm.copy(defaultSlot = 1), false)
    println("PASS $checks per-slot sound resource and frame assertions (offline)")
}
