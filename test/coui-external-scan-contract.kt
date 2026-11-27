package io.github.lswlc33.zeehowebnext

/** All identifiers are synthetic; exercises production scan/filter/order/VIN policies. */
fun main() {
    var assertions = 0
    fun expect(value: Boolean, reason: String) { assertions++; check(value) { reason } }
    expect(externalVehicleSlot(null) == null && externalVehicleSlot("  ") == null, "empty vehicle has no pairing slot")
    val first = externalVehicleSlot("SYNTHETIC-VIN-A")!!
    expect(first.length == 64 && first.all { it in '0'..'9' || it in 'a'..'f' }, "slot contains hash only")
    expect(first == externalVehicleSlot(" SYNTHETIC-VIN-A "), "same VIN reuses one slot")
    expect(first != externalVehicleSlot("SYNTHETIC-VIN-B"), "other VIN is isolated")
    expect(externalScanName(null, null) == null && externalScanName(" ", "	") == null, "unnamed advertisement filtered")
    expect(externalScanName(" ANT demo ", null) == "ANT demo", "advertised name trimmed")
    expect(externalScanName(null, " Android demo ") == "Android demo", "system device name fallback")
    expect(externalScanName("CJ01", null) == null && externalScanName("cj01-demo", null) == null, "vehicle key BLE excluded")
    fun scan(id: String, name: String, rssi: Int = -50) = ExternalScanDevice(id, name, rssi, seenAtMs = 10_000)
    val alpha = scan("synthetic-a", "Alpha", -99)
    val beta = scan("synthetic-b", "Beta", -20)
    val unnamed = scan("synthetic-empty", " ")
    expect(externalVisibleDevices(listOf(beta, unnamed, alpha), null).map { it.id } == listOf(alpha.id, beta.id), "single stable named row per device")
    expect(externalVisibleDevices(listOf(beta.copy(rssi = -99), alpha.copy(rssi = -10)), null).map { it.id } == listOf(alpha.id, beta.id), "RSSI changes do not reorder rows")
    expect(externalVisibleDevices(listOf(beta, alpha, alpha), beta.id).map { it.id } == listOf(beta.id, alpha.id), "remembered first and duplicate IDs collapsed")
    expect(externalVisibleDevices((1..100).map { scan("synthetic-" + it, "Device " + it) }, null).size == 40, "bounded visible list")
    expect(externalVisibleDevices(listOf(scan("synthetic-key", "CJ01-vehicle")), null).isEmpty(), "key filter cannot be bypassed at presentation")
    expect(ExternalScanPolicy.WINDOW_MS == 8_000L && ExternalScanPolicy.COOLDOWN_MS == 30_000L, "bounded low-duty scan policy")
    println("External scan/VIN production policy: " + assertions + " synthetic assertions passed")
}
