package io.github.lswlc33.zeehowebnext

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.round

/** 云端胎压契约：缺失配置保持未知，不借用本地配色阈值或默认值。 */
internal object CouiTirePressurePolicy {
    data class Band(val low: Double, val high: Double)
    data class Sensor(val id: String, val position: Int)
    data class Setting(val sensor: Sensor, val band: Band, val minimum: Double, val maximum: Double)

    /** ID 全程保持原字符串，避免 Long/Double 转换丢失精度或改变身份。 */
    fun sensorId(value: Any?): String? = (value as? String)?.takeIf { it.matches(Regex("[0-9]{1,128}")) }

    /** 必须有完整且唯一的前后轮；数组顺序不表示轮位。 */
    fun sensors(data: Any?, vin: String): List<Sensor> {
        val objectData = data as? JSONObject ?: return emptyList()
        if (vin.isBlank() || objectData.opt("vinNo") != vin) return emptyList()
        val rows = objectData.optJSONArray("realTimeData") ?: return emptyList()
        if (rows.length() != 2) return emptyList()
        val result = ArrayList<Sensor>(2)
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: return emptyList()
            val id = sensorId(row.opt("sensorId")) ?: return emptyList()
            val position = position(row.opt("sensorPosition")) ?: return emptyList()
            result += Sensor(id, position)
        }
        if (result.map { it.id }.toSet().size != 2 || result.map { it.position }.toSet() != setOf(1, 2)) return emptyList()
        return result.sortedBy { it.position }
    }

    fun setting(data: Any?, expected: Sensor, vin: String): Setting? {
        val row = data as? JSONObject ?: return null
        if (vin.isBlank() || row.opt("vinNo") != vin || sensorId(row.opt("sensorId")) != expected.id ||
            position(row.opt("sensorPosition")) != expected.position || expected.position !in 1..2) return null
        val optional = row.optJSONArray("safePressOptionalRange") ?: return null
        if (optional.length() != 2) return null
        val minimum = number(optional.opt(0)) ?: return null
        val maximum = number(optional.opt(1)) ?: return null
        if (!validRange(minimum, maximum)) return null
        val low = number(row.opt("safePressureMin")) ?: return null
        val high = number(row.opt("safePressureMax")) ?: return null
        val result = Setting(expected, Band(low, high), minimum, maximum)
        val normalized = band(result, low, high) ?: return null
        return result.copy(band = normalized)
    }

    /** 只容忍滑块浮点误差；不把任意小数、交叉或越界值静默改成可写值。 */
    fun band(setting: Setting, low: Double, high: Double): Band? {
        if (!validRange(setting.minimum, setting.maximum)) return null
        val normalizedLow = tenth(low) ?: return null
        val normalizedHigh = tenth(high) ?: return null
        return Band(normalizedLow, normalizedHigh).takeIf {
            it.low >= setting.minimum && it.high <= setting.maximum && it.low < it.high
        }
    }

    /** POST 抓包为三个字符串字段；不添加 VIN，也不接受数字型 ID 或隐式数字转换。 */
    fun writeBody(setting: Setting, input: JSONObject): JSONObject? {
        if (input.length() != 3 || sensorId(input.opt("sensorId")) != setting.sensor.id) return null
        fun pressure(key: String): Double? {
            val raw = input.opt(key) as? String ?: return null
            if (!raw.matches(Regex("(?:0|[1-9][0-9]*)\\.[0-9]"))) return null
            return raw.toDoubleOrNull()?.takeIf { it.isFinite() }
        }
        val low = pressure("safePressureMin") ?: return null
        val high = pressure("safePressureMax") ?: return null
        val valid = band(setting, low, high) ?: return null
        return JSONObject().put("safePressureMax", valid.high.toString())
            .put("safePressureMin", valid.low.toString()).put("sensorId", setting.sensor.id)
    }

    private fun position(value: Any?): Int? = (value as? Number)?.toDouble()
        ?.takeIf { it == 1.0 || it == 2.0 }?.toInt()
    private fun number(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }
    private fun validRange(minimum: Double, maximum: Double): Boolean = minimum > 0.0 && minimum < maximum &&
        tenth(minimum) == minimum && tenth(maximum) == maximum
    private fun tenth(value: Double): Double? {
        if (!value.isFinite()) return null
        val normalized = round(value * 10.0) / 10.0
        return normalized.takeIf { it.isFinite() && abs(it - value) <= 0.000001 }
    }
}
