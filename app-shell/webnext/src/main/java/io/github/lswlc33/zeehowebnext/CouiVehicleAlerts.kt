package io.github.lswlc33.zeehowebnext

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.json.JSONObject

internal object CouiVehicleAlerts {
    private val batteryRemoval = Regex("电池.*(?:拔出|移除|取出|断开)")
    private val numericTime = Regex("[0-9]{1,16}(?:\\.[0-9]{1,3})?")
    private val wallTime = Regex("""(\d{4})[-.](\d{1,2})[-.](\d{1,2})[ T](\d{1,2}):(\d{2})(?::(\d{2})(?:\.(\d{1,3}))?)?(Z|[+-]\d{2}:?\d{2})?""")

    fun fromMessages(reply: CouiReply, vins: Set<String>, now: Long): Map<String, Long> {
        if (!reply.ok || vins.isEmpty()) return emptyMap()
        val root = reply.obj()
        val messages = (root.optJSONArray("messageVOList") ?: root.optJSONArray("list"))?.couiObjects().orEmpty()
        return buildMap {
            for (row in messages) {
                val extra = row.jsonObject("extra") ?: JSONObject()
                val title = row.couiText("content", "title", fallback = "")
                val detail = extra.couiText("detail", fallback = row.couiText("detail", fallback = ""))
                if (!batteryRemoval.containsMatchIn("$title $detail")) continue
                val carVin = extra.jsonObject("carInfo")?.couiText("vinNo", fallback = "").orEmpty()
                val vin = row.couiText("vinNo", fallback = extra.couiText("vinNo", fallback = carVin))
                if (vin !in vins) continue
                val time = extra.couiText("eventTime", fallback = row.couiText("messageTime", "time", fallback = ""))
                val at = deviceTime(time, now) ?: continue
                if (at > (get(vin) ?: 0L)) put(vin, at)
            }
        }
    }

    fun latestBatteryReport(home: JSONObject, vin: String, now: Long): Long? {
        if (vin.isBlank() || home.optString("vinNo") != vin) return null
        return home.optJSONArray("iotProperties")?.couiObjects()?.mapNotNull { row ->
            if (row.optString("identify") != "BMSSOC") return@mapNotNull null
            val soc = row.couiText("value", fallback = "").toDoubleOrNull() ?: return@mapNotNull null
            if (soc !in 0.0..100.0) return@mapNotNull null
            deviceTime(row.couiText("time", fallback = ""), now)
        }?.maxOrNull()
    }

    private fun deviceTime(raw: String, now: Long): Long? {
        val value = raw.trim()
        val millis = if (numericTime.matches(value)) {
            val number = value.toBigDecimal()
            val time = if (number < 100_000_000_000L.toBigDecimal()) number.movePointRight(3) else number
            runCatching { time.longValueExact() }.getOrNull()
        } else {
            val match = wallTime.matchEntire(value) ?: return null
            val (_, year, month, day, hour) = match.groupValues
            val (minute, second, fraction, zone) = match.groupValues.drop(5)
            runCatching {
                val local = LocalDateTime.of(year.toInt(), month.toInt(), day.toInt(), hour.toInt(), minute.toInt(),
                    second.toIntOrNull() ?: 0, fraction.padEnd(3, '0').toInt() * 1_000_000)
                val offset = if (zone.isNotEmpty()) ZoneOffset.of(zone).takeIf { kotlin.math.abs(it.totalSeconds) <= 14 * 3_600 }
                    else ZoneId.systemDefault().rules.getValidOffsets(local).firstOrNull()
                offset?.let { local.toInstant(it).toEpochMilli() }
            }.getOrNull()
        }
        return millis?.takeIf { it in 1..now }
    }

    private fun JSONObject.jsonObject(key: String): JSONObject? = optJSONObject(key)
        ?: runCatching { JSONObject(optString(key)) }.getOrNull()
}
