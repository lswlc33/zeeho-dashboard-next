package io.github.lswlc33.zeehocoui.surfaces

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.serialization.json.*
import kotlin.test.*

class SurfaceSnapshotSanitizerTest {
    private val now=1_800_000_000_000L
    private fun reply(json: String, age: Long=0)=AppReply(ok=true,data=Json.parseToJsonElement(json),receivedAt=now-age)
    private fun snapshot(responses: Map<String,AppReply>,status: AppVehicleStatus=AppVehicleStatus(now))=
        SurfaceSnapshotSanitizer.vehicle(syntheticState().copy(responses=responses,status=status),now,now)
    @Test fun realNativeFieldAliasesAndReportedElectricalReadingsArePreserved() {
        val v=snapshot(mapOf(
            "vehicle_home" to reply("""{"bmssoc":40,"chargeState":1,"vehicleType":"Synthetic model","lockState":1,"seatLockState":0,"onlineStatus":1,"totalRideMile":123.5,"hmiRidableMile":88}"""),
            "battery_info" to reply("""{"batteryInfoList":[{"bmssoc":61,"chargeState":0,"voltage":72,"current":1,"power":144}]}"""),
            "ride_home" to reply("""{"rideMileageDay":3,"lastRideMileage":4,"lastRidingTimeUnitMinute":5}""")))
        assertEquals(61.0,v.getValue("socPercent").jsonPrimitive.double)
        assertFalse(v.getValue("charging").jsonPrimitive.boolean)
        assertEquals("Synthetic model",v.getValue("name").jsonPrimitive.content)
        assertEquals(1.0,v.getValue("current").jsonPrimitive.double)
        assertEquals(144.0,v.getValue("power").jsonPrimitive.double)
        assertEquals(123.5,v.getValue("totalMileKm").jsonPrimitive.double)
        assertEquals(88.0,v.getValue("rangeKm").jsonPrimitive.double)
        assertEquals(3.0,v.getValue("todayMileKm").jsonPrimitive.double)
        assertEquals(4.0,v.getValue("lastMileKm").jsonPrimitive.double)
        assertEquals(5.0,v.getValue("lastRideMinutes").jsonPrimitive.double)
        assertEquals(0,v.getValue("seatState").jsonPrimitive.int)
    }
    @Test fun measurementsKeepSourceTimesAndStatisticsUseOldestContributingSource() {
        val v=snapshot(mapOf(
            "vehicle_home" to reply("""{"bmssoc":20,"totalRideMile":3}""",60_000),
            "battery_info" to reply("""{"bmssoc":62,"chargeState":1,"voltage":72}""",1_000),
            "ride_home" to reply("""{"rideMileageDay":4}""",120_000),
            "user_info" to reply("""{"unread":1}""")))
        assertEquals(now-1_000,v.getValue("socUpdatedAt").jsonPrimitive.long)
        assertEquals(now-1_000,v.getValue("chargingUpdatedAt").jsonPrimitive.long)
        assertEquals(now-120_000,v.getValue("statsUpdatedAt").jsonPrimitive.long)
    }
    @Test fun stateOnlySnapshotsUseTheReportingSourceAndKeepMissingStatesUnknown() {
        for ((endpoint, key) in listOf("vehicle_home" to "lockState", "vehicle_set_info" to "seatState", "vehicle_home" to "online")) {
            val v = snapshot(mapOf(endpoint to reply("""{"$key":0}""", 42_000)))
            assertEquals(0, v.getValue(key).jsonPrimitive.int)
            assertEquals(now - 42_000, v.getValue("statsUpdatedAt").jsonPrimitive.long)
            if (key != "online") assertFalse("online" in v)
        }
    }
    @Test fun mixedStateAndMeasurementTimesUseTheOldestValidContribution() {
        val v = snapshot(mapOf(
            "vehicle_home" to reply("""{"onlineStatus":1}""", 90_000),
            "vehicle_set_info" to reply("""{"seatLockState":0}""", 240_000),
            "battery_info" to reply("""{"voltage":72}""", 1_000),
        ))
        assertEquals(now - 240_000, v.getValue("statsUpdatedAt").jsonPrimitive.long)
        assertEquals(1, v.getValue("online").jsonPrimitive.int)
        assertEquals(0, v.getValue("seatState").jsonPrimitive.int)
    }
    @Test fun invalidStatesDoNotCreateAStatisticsTimestamp() {
        val v = snapshot(mapOf("vehicle_home" to reply("""{"lockState":2,"seatState":-1,"onlineStatus":9}""")))
        assertFalse("online" in v)
        assertFalse("statsUpdatedAt" in v)
    }
    @Test fun unrelatedFreshReplyCannotRenewExpiredBatteryOrCachedStatus() {
        val v=snapshot(mapOf("battery_info" to reply("""{"bmssoc":90,"voltage":72}""",900_000),
            "user_info" to reply("""{"unread":2}""")),AppVehicleStatus(now,soc=99.0,voltage=80.0))
        assertFalse(v.containsKey("socPercent"));assertFalse(v.containsKey("socUpdatedAt"));assertFalse(v.containsKey("voltage"))
        assertEquals(2,v.getValue("unread").jsonPrimitive.int)
    }
    @Test fun scalarAllowlistDoesNotExportLocationTokensOrRawIdentity() {
        val v=snapshot(mapOf("vehicle_home" to reply("""{"bmssoc":60,"address":"SYNTHETIC_PRIVATE","latitude":1,"longitude":2,"token":"SYNTHETIC_PRIVATE","vin":"SYNTHETIC_PRIVATE","userid":"SYNTHETIC_PRIVATE"}""")))
        for (key in listOf("address","latitude","longitude","token","vin","userid","raw")) assertFalse(v.containsKey(key))
        assertFalse(v.toString().contains("SYNTHETIC_PRIVATE"))
    }
    @Test fun outOfRangeUnknownAndFutureReadingsStayUnknown() {
        val v=snapshot(mapOf("vehicle_home" to reply("""{"bmssoc":101,"chargeState":9,"hmiRidableMile":-1}"""),
            "battery_info" to reply("""{"bmssoc":40,"voltage":72}""",-31_000)))
        assertFalse(v.containsKey("socPercent"));assertFalse(v.containsKey("charging"));assertFalse(v.containsKey("rangeKm"));assertFalse(v.containsKey("voltage"))
    }
    @Test fun fullIsExplicitlyNotChargingAndUnknownLabelsStayUnknown() {
        for (value in listOf("2", "已充满", "充电完成", "Fully Charged")) {
            val v=snapshot(mapOf("vehicle_home" to reply("""{"chargeText":"$value"}""", 2_000)))
            assertFalse(v.getValue("charging").jsonPrimitive.boolean)
            assertEquals(now-2_000,v.getValue("chargingUpdatedAt").jsonPrimitive.long)
        }
        for (data in listOf("""{}""", """{"chargeState":1.5}""", """{"chargeStateDesc":"unknown"}""",
            """{"chargeText":"充电状态未知"}""", """{"chargeStatusText":"discharging"}""")) {
            val v=snapshot(mapOf("vehicle_home" to reply(data)))
            assertFalse("charging" in v); assertFalse("chargingUpdatedAt" in v)
        }
    }
    @Test fun newerHomeBeatsOlderChargingCellWithoutBorrowingItsTimestamp() {
        val v=snapshot(mapOf(
            "vehicle_home" to reply("""{"bmssoc":100,"chargeState":2}""", 1_000),
            "battery_info" to reply("""{"batteryInfoList":[{"bmssoc":93,"chargeCode":1}]}""", 10_000)))
        assertFalse(v.getValue("charging").jsonPrimitive.boolean)
        assertEquals(now-1_000,v.getValue("chargingUpdatedAt").jsonPrimitive.long)
        assertEquals(100.0,v.getValue("socPercent").jsonPrimitive.double)
        assertEquals(now-1_000,v.getValue("socUpdatedAt").jsonPrimitive.long)
    }
    @Test fun missingCellAndHomeFieldsKeepThePackClockAndRetainedRepliesCannotOverrideIt() {
        val battery=reply("""{"chargeCode":1,"batteryInfoList":[{"soc":60}]}""", 10_000)
        for (home in listOf(reply("""{"online":1}"""), reply("""{"charging":false}""").copy(retained=true,stale=true))) {
            val v=snapshot(mapOf("vehicle_home" to home, "battery_info" to battery))
            assertTrue(v.getValue("charging").jsonPrimitive.boolean)
            assertEquals(now-10_000,v.getValue("chargingUpdatedAt").jsonPrimitive.long)
        }
        val v=snapshot(mapOf("vehicle_home" to reply("""{"chargeStatusText":"未充电"}""")))
        assertFalse(v.getValue("charging").jsonPrimitive.boolean)
    }
    @Test fun validZeroIsDataAndNotUnknown() {
        val v=snapshot(mapOf("battery_info" to reply("""{"bmssoc":0,"chargeState":0,"voltage":0,"current":0,"power":0}""")))
        assertEquals(0.0,v.getValue("socPercent").jsonPrimitive.double)
        assertEquals(0.0,v.getValue("voltage").jsonPrimitive.double)
        assertFalse(v.getValue("charging").jsonPrimitive.boolean)
    }
    @Test fun laterStatisticsDoNotAdvanceCoreMeasurements() {
        val coreAt = now - 45_000
        val state = syntheticState().copy(responses = mapOf(
            "vehicle_home" to reply("""{"bmssoc":61}""", 45_000),
            "integral_total" to reply("""{"integralTotal":42}""", 1_000),
            "tire_monitor" to reply("""{"realTimeData":[{"sensorPosition":1,"tirePressure":2.1}]}""", 2_000),
        ))
        val value = SurfaceSnapshotSanitizer.vehicle(state, coreAt, now)
        assertEquals(42.0, value.getValue("integral").jsonPrimitive.double)
        assertEquals(2.1, value.getValue("tireFrontBar").jsonPrimitive.double)
        assertEquals(coreAt, value.getValue("socUpdatedAt").jsonPrimitive.long)
        assertEquals(coreAt, value.getValue("updatedAt").jsonPrimitive.long)
        assertEquals(now - 2_000, value.getValue("statsUpdatedAt").jsonPrimitive.long)
    }
    @Test fun viewerAccountCountersAreTotalsNotListFlags() {
        val state = syntheticState().copy(selectedVehicleAccountId = syntheticB.id, responses = mapOf(
            "integral_total" to reply("""{"integralTotal":"42","integral":4}""", 2_000),
            "msg_unread" to reply("""{"noRead":0,"messageVOList":[{"unread":1}]}""", 1_000),
        ))
        val v = SurfaceSnapshotSanitizer.vehicle(state, now)
        assertEquals(42.0, v.getValue("integral").jsonPrimitive.double)
        assertEquals(0, v.getValue("unread").jsonPrimitive.int)
        assertEquals(now - 2_000, v.getValue("statsUpdatedAt").jsonPrimitive.long)
        val loggedOut = SurfaceSnapshotSanitizer.vehicle(state.copy(currentAccountId = ""), now)
        assertFalse("integral" in loggedOut || "unread" in loggedOut)
        val invalid = snapshot(mapOf("msg_unread" to reply("""{"noRead":1.5,"unread":1}"""),
            "integral_total" to reply("""{"integralTotal":-1}""")))
        assertFalse("statsUpdatedAt" in invalid)
    }
    @Test fun monitoringPreservesWheelPositionUnitsAndOldestValidTime() {
        val v = snapshot(mapOf(
            "vehicle_home" to reply("""{"frontTirePressure":1.8,"rearTirePressure":2.3}""", 4_000),
            "tire_monitor" to reply("""{"realTimeData":[
                {"sensorPosition":2,"tirePressure":230,"tireTemp":0},
                {"sensorPosition":1,"tirePressure":"2.1","tireTemp":21},
                {"sensorPosition":3,"tirePressure":1.7}]}""", 1_000),
        ))
        assertEquals(2.1, v.getValue("tireFrontBar").jsonPrimitive.double)
        assertEquals(2.3, v.getValue("tireRearBar").jsonPrimitive.double)
        assertEquals(21.0, v.getValue("tireFrontTemp").jsonPrimitive.double)
        assertEquals(0.0, v.getValue("tireRearTemp").jsonPrimitive.double)
        assertEquals(now - 4_000, v.getValue("statsUpdatedAt").jsonPrimitive.long)
    }
    @Test fun rejectsForeignExpiredAndUnidentifiedWheels() {
        for (reading in listOf(
            reply("""{"vinNo":"other","realTimeData":[{"sensorPosition":1,"tirePressure":2.1}]}"""),
            reply("""{"realTimeData":[{"vin":"other","sensorPosition":1,"tirePressure":2.1}]}"""),
            reply("""{"realTimeData":[{"sensorPosition":1,"tirePressure":2.1}]}""", 900_000),
            reply("""{"realTimeData":[{"sensorPosition":3,"tirePressure":2.1}]}"""),
        )) assertFalse("statsUpdatedAt" in snapshot(mapOf("tire_monitor" to reading)))
    }
}
