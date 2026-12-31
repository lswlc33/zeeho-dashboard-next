package io.github.lswlc33.zeehowebnext

/** Synthetic identities only. Executes the exact production qualification/reset/discovery policy. */
fun main() {
    var assertions = 0
    fun expect(value: Boolean, reason: String) { assertions++; check(value) { reason } }
    val saved = ExternalRememberedDevice("synthetic://external/one", "Old synthetic name", ExternalFamily.ANT)
    val scan = ExternalScanDevice(saved.id, "ANT synthetic current name", -55, seenAtMs = 10_000)
    val connected = saved.copy(name = scan.name)
    val empty = ExternalDevicesState(permissionGranted = true, bluetoothEnabled = true)
    expect(empty.telemetryDevice == null, "fresh install stays hidden")
    expect(empty.copy(remembered = saved).telemetryDevice == null, "remembered device stays hidden")
    expect(empty.copy(devices = listOf(scan)).telemetryDevice == null, "scan alone stays hidden")
    val attempt = empty.copy(remembered = saved, activeDevice = saved, discoveredDevice = scan)
    for (phase in ExternalConnectionState.entries) {
        expect(attempt.copy(connection = phase).telemetryDevice == null, "selection/phase cannot manufacture GATT success: " + phase)
    }
    val linked = attempt.copy(activeDevice = connected, connectedDevice = connected)
    for (phase in ExternalConnectionState.entries) {
        val visible = linked.copy(connection = phase).telemetryDevice != null
        expect(visible == (phase == ExternalConnectionState.WAITING_DATA || phase == ExternalConnectionState.CONNECTED),
            "only usable connected session appears: " + phase)
    }
    val waiting = linked.copy(connection = ExternalConnectionState.WAITING_DATA)
    expect(waiting.telemetryDevice?.name == scan.name, "title is discovered connected name, not saved name")
    expect(waiting.reading == ExternalReading() && waiting.telemetryDevice != null, "unknown samples show placeholders after success")
    expect(waiting.copy(discoveredDevice = null).telemetryDevice == null, "saved connection without discovery hidden")
    expect(waiting.copy(discoveredDevice = scan.copy(id = "synthetic://external/other")).telemetryDevice == null, "other device scan rejected")
    expect(waiting.copy(activeDevice = saved.copy(id = "synthetic://external/other")).telemetryDevice == null, "other active device rejected")
    expect(waiting.copy(vehicleAvailable = false).telemetryDevice == null, "vehicle loss hides even real old connection proof")
    expect(waiting.copy(permissionGranted = false).telemetryDevice == null, "permission loss hidden")
    expect(waiting.copy(bluetoothEnabled = false).telemetryDevice == null, "Bluetooth off hidden")
    expect(waiting.copy(bluetoothSupported = false).telemetryDevice == null, "unsupported Bluetooth hidden")
    val stale = waiting.copy(connection = ExternalConnectionState.CONNECTED, stale = true, reading = ExternalReading())
    expect(stale.telemetryDevice != null, "connected stale metrics do not invent disconnect")
    val oldData = waiting.copy(reading = ExternalReading(voltage = 72.0), lastDataAtMs = 123, stale = true)
    val cleared = oldData.withoutConnection()
    expect(cleared.telemetryDevice == null && cleared.activeDevice == null && cleared.connectedDevice == null && cleared.discoveredDevice == null,
        "disconnect/failure/background invalidates all connection evidence")
    expect(cleared.reading == ExternalReading() && cleared.lastDataAtMs == 0L && !cleared.stale, "disconnect clears all old samples")
    expect(cleared.remembered == saved, "remembered preference preserved without connection evidence")
    expect(cleared.copy(connection = ExternalConnectionState.RECONNECTING).telemetryDevice == null, "reconnect cannot reuse old success")
    expect(externalFreshDiscovery(null, saved.id, 20_000) == null, "saved address cannot be a discovery")
    expect(externalFreshDiscovery(scan, saved.id, 40_000) == scan, "recent scan usable through 30 seconds")
    expect(externalFreshDiscovery(scan, saved.id, 40_001) == null, "expired scan rejected")
    expect(externalFreshDiscovery(scan, saved.id, 9_999) == null, "future scan rejected")
    expect(externalFreshDiscovery(scan.copy(seenAtMs = 0), saved.id, 20_000) == null, "default synthetic selection not a scan")
    expect(externalFreshDiscovery(scan, "synthetic://external/other", 20_000) == null, "different scan rejected")
    println("External connection production policy: " + assertions + " synthetic assertions passed")
}
