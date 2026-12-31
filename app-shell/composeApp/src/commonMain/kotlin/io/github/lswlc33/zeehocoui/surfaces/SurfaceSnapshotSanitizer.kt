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
        fun source(id: String): Source? = s.responses[id]?.takeIf {
            it.ok && it.receivedAt in 946_684_800_000L..minOf(at,now+30_000) && now-it.receivedAt<900_000
        }?.let { Source(it.obj(),it.receivedAt) }
        val home=source("vehicle_home"); val battery=source("battery_info")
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
        val batterySoc=bounded(cell,0.0,100.0,"bmssoc","soc","SOC")
        val homeSoc=bounded(home,0.0,100.0,"bmssoc","soc","SOC")
        val soc=batterySoc ?: homeSoc; val socSource=if (batterySoc!=null) cell else home
        if (soc!=null && socSource!=null) { put("socPercent",soc);put("socUpdatedAt",socSource.time) }
        fun charging(src: Source?): Boolean? = (src?.data?.get("charging") as? JsonPrimitive)?.booleanOrNull
            ?: number(src,"chargeState","chargeStatus","chargingStatus")?.let { if (it==1.0) true else if (it==0.0) false else null }
        val batteryCharging=charging(cell);val charging=batteryCharging ?: charging(home)
        val chargeSource=if (batteryCharging!=null) cell else home
        if (charging!=null && chargeSource!=null) { put("charging",charging);put("chargingUpdatedAt",chargeSource.time) }
        bounded(home,0.0,100.0,"chargeProgressPercent","chargeProgress")?.let {
            put("chargeProgressPercent",it);put("chargeProgressUpdatedAt",home!!.time)
        }
        val voltage=bounded(cell,0.0,200.0,"voltage","batteryVoltage")
        val reportedCurrent=bounded(cell,-500.0,500.0,"current")
        val reportedPower=bounded(cell,-30000.0,30000.0,"power")
        scalar("voltage",voltage,cell,0.0,200.0)
        scalar("current",reportedCurrent,cell,-500.0,500.0)
        scalar("power",reportedPower,cell,-30000.0,30000.0)
        state("lockState",home,"lockState","lockStatus")
        val seatSource=if (number(home,"seatLockState","seatState","seatStatus")!=null) home else settings
        state("seatState",seatSource,"seatLockState","seatState","seatStatus")
        state("online",home,"onlineStatus","online")
        scalar("todayMileKm",number(ride,"rideMileageDay","todayMileage","todayMile"),ride,0.0,10000.0)
        scalar("lastMileKm",number(ride,"lastRideMileage","lastMileage","lastMile"),ride,0.0,10000.0)
        scalar("lastRideMinutes",number(ride,"lastRidingTimeUnitMinute","lastRideMinutes"),ride,0.0,10000.0)
        scalar("totalMileKm",number(home,"totalRideMile","totalMileage","mileage"),home,0.0,2000000.0)
        scalar("rangeKm",number(home,"hmiRidableMile","remainingMileage","range","rangeKm"),home,0.0,2000.0)
        val integral=source("integral_total");val user=source("user_info")
        scalar("integral",number(integral,"totalIntegral","integral"),integral,0.0,100000000.0)
        number(user,"unread","unreadCount")?.takeIf { it in 0.0..100000.0 && it%1.0==0.0 }?.let { put("unread",it.toInt());statsTimes+=user!!.time }
        scalar("tireFrontBar",number(home,"frontTirePressure","tireFrontBar"),home,0.0,20.0)
        scalar("tireRearBar",number(home,"rearTirePressure","tireRearBar"),home,0.0,20.0)
        scalar("tireFrontTemp",number(home,"frontTireTemp","tireFrontTemp"),home,-60.0,200.0)
        scalar("tireRearTemp",number(home,"rearTireTemp","tireRearTemp"),home,-60.0,200.0)
        statsTimes.minOrNull()?.let { put("statsUpdatedAt",it) }
        put("dualDisplay",false)
    }
}
