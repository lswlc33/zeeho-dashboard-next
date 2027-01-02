package io.github.lswlc33.zeehocoui.surfaces

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.serialization.json.*
import io.ktor.http.Url

/** Scalar allowlist only. A newer unrelated reply cannot renew an older measurement. */
internal object SurfaceSnapshotSanitizer {
    private data class Source(val data: JsonObject, val time: Long)
    fun artUrl(s: AppState): String? {
        val home = s.responses["vehicle_home"]?.takeIf { it.ok }?.obj() ?: return null
        val candidate = sequenceOf("vehicleScalePicUrl", "scalePic", "vehiclePicUrl")
            .mapNotNull { (home[it] as? JsonPrimitive)?.contentOrNull?.trim() }
            .firstOrNull { it.startsWith("https://", ignoreCase = true) && it.length <= 2048 }
            ?: return null
        val host = runCatching { Url(candidate).host.lowercase() }.getOrNull() ?: return null
        if (!host.endsWith(".aliyuncs.com") && host != "aliyuncs.com" &&
            !host.endsWith(".zeehoev.com") && host != "zeehoev.com" &&
            !host.endsWith(".cfmoto.com") && host != "cfmoto.com") return null
        return candidate
    }

    fun vehicle(s: AppState, at: Long, now: Long = at): JsonObject = buildJsonObject {
        // 只有首页和电池推进 observedAt；并行返回的辅助指标可以晚于它，但不能越过核心有效期。
        fun source(id: String, latest: Long = at + 900_000 - 1): Source? = s.responses[id]?.takeIf {
            it.live && it.receivedAt in 946_684_800_000L..minOf(latest, now + 30_000) && now - it.receivedAt < 900_000
        }?.let { Source(it.obj(), it.receivedAt) }
        val home = source("vehicle_home", at); val battery = source("battery_info", at)
        val cell=battery?.let { root -> Source((root.data["batteryInfoList"] as? JsonArray)?.firstOrNull() as? JsonObject ?: root.data,root.time) }
        val ride=source("ride_home"); val settings=source("vehicle_set_info")
        fun number(src: Source?, vararg keys: String): Double? = keys.firstNotNullOfOrNull {
            (src?.data?.get(it) as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite)
        }
        fun bounded(src: Source?, min: Double, max: Double, vararg keys: String): Double? = number(src,*keys)?.takeIf { it in min..max }
        val statsTimes=mutableListOf<Long>()
        fun scalar(key: String, value: Double?, src: Source?, min: Double, max: Double) {
            if (value!=null && value.isFinite() && value in min..max && src!=null) {
                put(key,value);statsTimes+=src.time
            }
        }
        fun state(key: String, src: Source?, vararg aliases: String) {
            if (src == null) return
            number(src, *aliases)?.takeIf { it == 0.0 || it == 1.0 }?.let {
                put(key, it.toInt())
                statsTimes += src.time
            }
        }
        put("updatedAt",at)
        val name=home?.data?.text("vehicleType")?.takeIf { it.isNotBlank() } ?: s.vehicle?.name
        name?.takeIf { it.isNotBlank() && it.length<=40 && it.encodeToByteArray().size<=160 && it.none { c -> c.code<32 || c.code==127 } }?.let { put("name",it) }
        // Prefer the latest source for each field; ties preserve battery cell, pack, home priority.
        val measurements = listOfNotNull(cell, battery, home).sortedByDescending { it.time }
        measurements.firstNotNullOfOrNull { src ->
            bounded(src,0.0,100.0,"bmssoc","soc","SOC")?.let { it to src.time }
        }?.let { (soc, time) -> put("socPercent",soc); put("socUpdatedAt",time) }
        measurements.firstNotNullOfOrNull { src ->
            vehicleChargeState(src.data)?.let { it to src.time }
        }?.let { (code, time) -> put("charging",code == 1); put("chargingUpdatedAt",time) }
        bounded(home,0.0,100.0,"chargeProgressPercent","chargeProgress")?.let {
            put("chargeProgressPercent",it);put("chargeProgressUpdatedAt",home!!.time)
        }
        val voltage=bounded(cell,0.0,200.0,"voltage","batteryVoltage")
        val reportedCurrent=bounded(cell,-500.0,500.0,"current")
        val reportedPower=bounded(cell,-30000.0,30000.0,"power")
        scalar("voltage",voltage,cell,0.0,200.0)
        scalar("current",reportedCurrent,cell,-500.0,500.0)
        scalar("power",reportedPower,cell,-30000.0,30000.0)
        state("lockState",home,"headLockState","lockState","lockStatus")
        val seatSource=if (number(home,"seatLockState","seatState","seatStatus")!=null) home else settings
        state("seatState",seatSource,"seatLockState","seatState","seatStatus")
        state("online",home,"onlineStatus","online")
        scalar("todayMileKm",number(ride,"rideMileageDay","todayMileage","todayMile"),ride,0.0,10000.0)
        scalar("lastMileKm",number(ride,"lastRideMileage","lastMileage","lastMile"),ride,0.0,10000.0)
        scalar("lastRideMinutes",number(ride,"lastRidingTimeUnitMinute","lastRideMinutes"),ride,0.0,10000.0)
        scalar("totalMileKm",number(home,"totalRideMile","totalMileage","mileage"),home,0.0,2000000.0)
        scalar("rangeKm",number(home,"hmiRidableMile","remainingMileage","range","rangeKm"),home,0.0,2000.0)
        // 账号端点使用当前查看者会话，车辆端点使用属主会话。列表项的 unread 不是总数。
        if (s.account != null) {
            val integral = source("integral_total")
            scalar("integral", number(integral, "integralTotal", "totalIntegral", "integral"), integral, 0.0, 100000000.0)
            val messages = source("msg_unread")
            val user = source("user_info")
            val counts = listOfNotNull(messages, user).sortedByDescending { it.time }
            counts.firstNotNullOfOrNull { src ->
                val total = if (src === messages) number(src, "noRead") else number(src, "noRead", "unreadCount", "unread")
                total?.takeIf { it in 0.0..100000.0 && it % 1.0 == 0.0 }?.let { it.toInt() to src.time }
            }?.let { (count, time) -> put("unread", count); statsTimes += time }
        }
        val vehicle = s.vehicle
        fun JsonObject.matchesVehicle() = vehicle != null && text("vinNo", "vin").let { it.isBlank() || it == vehicle.vin }
        val monitor = source("tire_monitor")?.takeIf { it.data.matchesVehicle() }
        val rows = (monitor?.data?.get("realTimeData") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        fun wheel(position: Int, label: String, alias: String) {
            val sensor = monitor?.let { reading ->
                rows.firstOrNull { it.matchesVehicle() && it.number("sensorPosition") == position.toDouble() }
                    ?.let { Source(it, reading.time) }
            }
            val sources = listOfNotNull(sensor, home).sortedByDescending { it.time }
            val pressure = "tire${label}Bar"
            val temperature = "tire${label}Temp"
            sources.firstNotNullOfOrNull { src ->
                val bar = if (src === sensor) number(src, "tirePressure") else number(src, "${alias}TirePressure", pressure)
                bar?.takeIf { it > 0.0 && it <= 20.0 }?.let { it to src }
            }?.let { (bar, src) -> scalar(pressure, bar, src, 0.0, 20.0) }
            sources.firstNotNullOfOrNull { src ->
                val temp = if (src === sensor) number(src, "tireTemp") else number(src, "${alias}TireTemp", temperature)
                temp?.takeIf { it in -60.0..200.0 }?.let { it to src }
            }?.let { (temp, src) -> scalar(temperature, temp, src, -60.0, 200.0) }
        }
        wheel(1, "Front", "front")
        wheel(2, "Rear", "rear")
        statsTimes.minOrNull()?.let { put("statsUpdatedAt",it) }
        put("dualDisplay",false)
    }
}
