package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic dashboard and BLE observations. No account, hardware or permission access. */
class ExternalHomeTest {
    private val identity = AppFeatureIdentity("fixture-active", "fixture-owner", "fixture-vin", 4, 9)
    private val active = AppAccount(identity.accountId, "fixture-a", "fixture-a-user")
    private val owner = AppAccount(identity.ownerAccountId, "fixture-b", "fixture-b-user")
    private val vehicle = AppVehicle(identity.vin, "Synthetic", owner.id)
    private val home = AppReply(ok = true, data = buildJsonObject { put("bmssoc", 0) })
    private val loaded = AppState(
        accounts = listOf(active, owner), accountsLoaded = true, currentAccountId = active.id,
        vehicles = listOf(vehicle), selectedVin = vehicle.vin, selectedVehicleAccountId = owner.id,
        accountEpoch = 4, vehicleEpoch = 9, updatedAt = 12, responses = mapOf("vehicle_home" to home),
        status = AppVehicleStatus(12, soc = 0.0),
    )

    @Test fun realDashboardDataIsRequiredEvenWhenTheTimestampAdvances() {
        assertTrue(loaded.externalHomeReady(identity)) // Empty battery is a real reading.
        assertTrue(loaded.copy(responses = mapOf("vehicle_home" to home.copy(
            data = buildJsonObject { put("headLock", false) }))).externalHomeReady(identity))
        assertTrue(loaded.copy(responses = mapOf("battery_info" to home.copy(
            data = buildJsonObject { put("voltage", 60.2) }))).externalHomeReady(identity))
        listOf(AppState(), loaded.copy(accountsLoaded = false), loaded.copy(busy = true),
            loaded.copy(vehicleListRefreshing = true), loaded.copy(updatedAt = 0),
            loaded.copy(responses = emptyMap()), loaded.copy(responses = mapOf("user_info" to home)),
            loaded.copy(status = null), loaded.copy(status = loaded.status?.copy(stale = true)),
        ).forEach { assertFalse(it.externalHomeReady(identity)) }
        listOf(home.copy(ok = false), home.copy(auth = true), home.copy(stale = true), home.copy(retained = true),
            home.copy(data = JsonNull), home.copy(data = buildJsonObject { }),
            home.copy(data = buildJsonObject { put("unrelated", 1) }),
            home.copy(data = buildJsonObject { put("soc", 0) }),
            home.copy(data = buildJsonObject { put("bmssoc", 105) }),
        ).forEach { assertFalse(loaded.copy(responses = mapOf("vehicle_home" to it)).externalHomeReady(identity)) }
    }

    @Test fun onlyTheCurrentHealthyMembershipCanArmReconnect() {
        listOf(identity.copy(accountId = "other"), identity.copy(ownerAccountId = "other"),
            identity.copy(vin = "other"), identity.copy(accountEpoch = 5), identity.copy(vehicleEpoch = 11),
        ).forEach { assertFalse(loaded.externalHomeReady(it)) }
        listOf(loaded.copy(accounts = emptyList()), loaded.copy(accounts = listOf(active)),
            loaded.copy(accounts = listOf(active.copy(token = ""), owner)),
            loaded.copy(accounts = listOf(active, owner.copy(userid = ""))),
            loaded.copy(failedAccountIds = setOf(owner.id)), loaded.copy(failedAccountIds = setOf(active.id)),
            loaded.copy(vehicles = listOf(vehicle.copy(retained = true))),
            loaded.copy(vehicles = listOf(vehicle.copy(stale = true))),
        ).forEach { assertFalse(it.externalHomeReady(identity)) }
        assertTrue(loaded.copy(failedAccountIds = setOf("other")).externalHomeReady(identity))
    }

    @Test fun onlyRealConnectionsForTheRememberedAccessoryShowTheCard() {
        val device = DeviceExternalDevice("fixture-device", "Synthetic", DeviceExternalFamily.JBD)
        val waiting = DeviceExternalSnapshot(
            remembered = device, telemetryDevice = device, connected = true, connection = "WAITING_DATA",
            vehicleAvailable = true, permissionGranted = true, bluetoothEnabled = true, bluetoothSupported = true,
        )
        assertTrue(waiting.hasHomeTelemetry)
        assertNull(waiting.voltage)
        assertTrue(waiting.copy(connection = "CONNECTED", current = 0.0).hasHomeTelemetry)
        listOf(waiting.copy(remembered = null), waiting.copy(telemetryDevice = null),
            waiting.copy(telemetryDevice = device.copy(id = "other")), waiting.copy(connected = false),
            waiting.copy(vehicleAvailable = false), waiting.copy(permissionGranted = false),
            waiting.copy(bluetoothEnabled = false), waiting.copy(bluetoothSupported = false),
            waiting.copy(connection = "DISCONNECTED", voltage = 61.5), waiting.copy(connection = "RECONNECTING"),
            waiting.copy(connection = "SUBSCRIBING"),
        ).forEach { assertFalse(it.hasHomeTelemetry) }
    }
}
