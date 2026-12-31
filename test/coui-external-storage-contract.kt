package io.github.lswlc33.zeehowebnext

/** Synthetic MACs and VINs only. Production Store runs against an in-memory Android preferences boundary. */
fun main() {
    var assertions = 0
    fun expect(value: Boolean, message: String) { assertions++; check(value) { message } }
    val context = android.content.Context()
    val prefs = context.getSharedPreferences("coui_external_device_v1", 0)
    prefs.edit().putString("id", "02:00:00:00:00:99").putString("secret", "synthetic-legacy-cipher").commit()
    val a = ExternalDeviceStore(context, externalVehicleSlot("SYNTHETIC-VIN-A"))
    val b = ExternalDeviceStore(context, externalVehicleSlot("SYNTHETIC-VIN-B"))
    val empty = ExternalDeviceStore(context, null)
    expect(a.read() == null && b.read() == null, "unscoped legacy cannot be assigned to either vehicle")
    val first = ExternalRememberedDevice("02:00:00:00:01:01", "Synthetic A", ExternalFamily.ANT)
    val second = ExternalRememberedDevice("02:00:00:00:02:02", "Synthetic B", ExternalFamily.ANT)
    a.save(first, null)
    b.save(second, null)
    expect(a.read() == first && b.read() == second, "VIN preferences isolated")
    expect(ExternalDeviceStore(context, externalVehicleSlot("SYNTHETIC-VIN-A")).read() == first, "same VIN restores its only pairing")
    a.save(second, null)
    expect(a.read() == second && b.read() == second, "new pairing replaces single current VIN slot")
    expect(a.clear() && a.read() == null && b.read() == second, "forget leaves other VIN intact")
    expect(prefs.getString("id", null) == "02:00:00:00:00:99" && prefs.getString("secret", null) == "synthetic-legacy-cipher", "legacy global data retained")
    expect(empty.read() == null && !empty.clear() && empty.secret(second.id) == null, "no VIN cannot read clear or decrypt")
    expect(runCatching { empty.save(first, null) }.isFailure, "no VIN cannot persist a device")
    android.content.Context.failWrites = true
    expect(!b.clear() && b.read() == second, "failed commit retains old pairing")
    expect(runCatching { b.save(first, null) }.isFailure && b.read() == second, "failed save failclosed")
    android.content.Context.failWrites = false
    expect(b.clear() && b.read() == null, "successful forget completes")
    println("External production VIN Store: " + assertions + " synthetic assertions passed (memory preferences, no Keystore/hardware)")
}
