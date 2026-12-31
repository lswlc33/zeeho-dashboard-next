package io.github.lswlc33.zeehocoui.data

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic values shaped like the fields consumed by the production Android dashboard. */
class AppVehicleRefreshTest {
    @Test fun homeRefreshLoadsTyresForTheSelectedVehicleWithTheRequiredSensorType() = runTest {
        val p = SyntheticPlatform()
        val wire = SyntheticTransport(p)
        var tyreReads = 0
        val initial = syntheticState(false)
        wire.handler = { request ->
            if (request.endpointId == "tire_monitor") {
                tyreReads++
                assertEquals(mapOf("sensorType" to "EXTERNAL", "vinNo" to initial.selectedVin), request.query)
                AppReply(ok = true, code = "10000", http = 200, receivedAt = p.now,
                    data = buildJsonObject { put("realTimeData", buildJsonArray { add(buildJsonObject {
                        put("sensorPosition", 1); put("tirePressure", 2.4)
                    }) }) })
            } else wire.reply(request)
        }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(initial)), p, wire)
        repo.load(); repo.refresh()
        assertEquals(1, tyreReads)
        assertTrue(repo.state.value.responses.getValue("tire_monitor").ok)
    }

    @Test fun batteryBmssocSuppliesMissingHomeSocWithoutInventingOtherReadings() = runTest {
        val p = SyntheticPlatform()
        val wire = SyntheticTransport(p)
        wire.handler = { request -> when (request.endpointId) {
            "vehicle_home" -> AppReply(ok=true,code="10000",http=200,receivedAt=p.now,
                data=buildJsonObject { put("bmssoc",JsonNull); put("chargeState","1") })
            "battery_info" -> AppReply(ok=true,code="10000",http=200,receivedAt=p.now,
                data=buildJsonObject { put("bmssoc","48"); put("chargeState","1") })
            else -> wire.reply(request)
        } }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire)
        repo.load(); repo.refresh()
        val status = assertNotNull(repo.state.value.status)
        assertEquals(48.0,status.soc)
        assertNull(status.voltage)
        assertNull(status.temperatureC)
        assertNull(status.mileageKm)
        val sample = repo.state.value.history.single()
        assertEquals(48.0,sample.soc)
        assertEquals(p.now,sample.timeMs)
        assertNull(sample.voltage)
        assertNull(sample.temperatureC)
    }

    @Test fun batteryBmssocFallbackPreservesHomeZeroAndRejectsInvalidBatterySoc() = runTest {
        val p = SyntheticPlatform()
        val wire = SyntheticTransport(p)
        var homeSoc: JsonElement = JsonPrimitive(0)
        var batterySoc: JsonElement = JsonPrimitive(48)
        wire.handler = { request -> when (request.endpointId) {
            "vehicle_home" -> AppReply(ok=true,code="10000",http=200,receivedAt=p.now,
                data=buildJsonObject { put("bmssoc",homeSoc) })
            "battery_info" -> AppReply(ok=true,code="10000",http=200,receivedAt=p.now,
                data=buildJsonObject { put("bmssoc",batterySoc) })
            else -> wire.reply(request)
        } }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire)
        repo.load(); repo.refresh()
        assertEquals(0.0,repo.state.value.status?.soc)
        homeSoc = JsonNull
        for (invalid in listOf(JsonPrimitive(-1),JsonPrimitive(101),JsonPrimitive("unknown"),JsonNull)) {
            batterySoc = invalid
            p.now += 1_000
            repo.refresh()
            assertNull(repo.state.value.status?.soc)
        }
        assertEquals(1,repo.state.value.history.size)
    }

    @Test fun productionHomeFieldsPopulateReadingsEvenWhenAnOptionalReadFails() = runTest {
        val p = SyntheticPlatform()
        val wire = SyntheticTransport(p)
        wire.handler = { request -> when (request.endpointId) {
            "vehicle_home" -> AppReply(ok=true,code="10000",http=200,receivedAt=p.now,
                data=buildJsonObject { put("bmssoc",64); put("totalRideMile",1234.5); put("batteryTemp",27) })
            "battery_info" -> AppReply(ok=true,code="10000",http=200,receivedAt=p.now,
                data=buildJsonObject { put("voltage",73.25) })
            "ota_records" -> AppReply(code="SERVER_REJECTED",http=200,receivedAt=p.now)
            else -> wire.reply(request)
        } }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire)
        repo.load(); repo.refresh()
        assertEquals(73.25,repo.state.value.status?.voltage)
        assertEquals(64.0,repo.state.value.status?.soc)
        assertEquals(1234.5,repo.state.value.status?.mileageKm)
        assertEquals(27.0,repo.state.value.status?.temperatureC)
        assertEquals(64.0,repo.state.value.history.single().soc)
        assertEquals(27.0,repo.state.value.history.single().temperatureC)
        assertEquals("SERVER_REJECTED",repo.state.value.error)
        assertTrue(repo.state.value.responses.getValue("vehicle_home").ok)
        assertFalse(repo.state.value.responses.getValue("ota_records").ok)
    }

    @Test fun lateAccountRepliesCannotRenewVehicleReadingsAndEachSourceKeepsItsOwnTime() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p)
        val homeAt=p.now-120_000;val batteryAt=p.now-30_000
        wire.handler={ request -> when(request.endpointId) {
            "vehicle_home" -> AppReply(ok=true,code="10000",http=200,receivedAt=homeAt,data=buildJsonObject {
                put("bmssoc",41);put("totalRideMile",900)
            })
            "battery_info" -> AppReply(ok=true,code="10000",http=200,receivedAt=batteryAt,data=buildJsonObject {
                put("voltage",72);put("soc",52)
            })
            "user_info" -> AppReply(ok=true,code="10000",http=200,receivedAt=p.now,data=buildJsonObject { put("unread",2) })
            else -> wire.reply(request)
        } }
        val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire)
        repo.load();repo.refresh()
        assertEquals(batteryAt,repo.state.value.updatedAt)
        assertEquals(2,repo.state.value.history.size)
        assertEquals(homeAt,repo.state.value.history.first().timeMs)
        assertEquals(41.0,repo.state.value.history.first().soc)
        assertNull(repo.state.value.history.first().voltage)
        assertEquals(batteryAt,repo.state.value.history.last().timeMs)
        assertEquals(52.0,repo.state.value.history.last().soc)
        assertEquals(72.0,repo.state.value.history.last().voltage)
    }

    @Test fun validHomeOnlyObservationIsSavedWhenBatteryEndpointFails() = runTest {
        val p=SyntheticPlatform();val wire=SyntheticTransport(p)
        wire.handler={ request -> when(request.endpointId) {
            "vehicle_home" -> AppReply(ok=true,code="10000",http=200,receivedAt=p.now,data=buildJsonObject {
                put("bmssoc",38);put("totalRideMile",321)
            })
            "battery_info" -> AppReply(code="SERVER_REJECTED",http=200,receivedAt=p.now)
            else -> wire.reply(request)
        } }
        val repo=AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire)
        repo.load();repo.refresh()
        assertEquals(1,repo.state.value.history.size)
        assertEquals(p.now,repo.state.value.history.single().timeMs)
        assertEquals(38.0,repo.state.value.history.single().soc)
        assertNull(repo.state.value.history.single().voltage)
    }

    @Test fun productionHomeFallbacksSupplyVoltageAndTreatZeroTemperatureAsUnreported() = runTest {
        val p = SyntheticPlatform()
        val wire = SyntheticTransport(p)
        wire.handler = { request -> when (request.endpointId) {
            "vehicle_home" -> AppReply(ok=true,code="10000",http=200,receivedAt=p.now,
                data=buildJsonObject { put("bmssoc",0); put("totalRideMile",0); put("bmsVoltage",72); put("temp",25) })
            "battery_info" -> AppReply(ok=true,code="10000",http=200,receivedAt=p.now,
                data=buildJsonObject { put("batteryTemp",0) })
            else -> wire.reply(request)
        } }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))),p,wire)
        repo.load(); repo.refresh()
        assertEquals(0.0,repo.state.value.status?.soc)
        assertEquals(0.0,repo.state.value.status?.mileageKm)
        assertEquals(72.0,repo.state.value.status?.voltage)
        assertEquals(25.0,repo.state.value.status?.temperatureC)
    }
}
