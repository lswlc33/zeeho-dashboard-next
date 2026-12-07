package io.github.lswlc33.zeehoshared

import kotlinx.serialization.json.*

/** Structured health output state. REFERENCE may carry a rated-capacity ratio; it never implies full-energy readiness. */
enum class BatteryHealthClassification { REFERENCE, ESTIMATE, NO_DATA }

/** Analysis output, not live BMS SOC/SOH. Raw results retain all existing confidence/repair evidence. */
data class BatteryAnalysis(
    val history: JsonObject = JsonObject(emptyMap()),
    val summaries: Map<String, JsonObject> = emptyMap(),
    val displaySummaries: Map<String, JsonObject> = emptyMap(),
    val capacity: JsonObject? = null,
    val health: JsonObject? = null,
    val ocv: JsonObject? = null,
    val nominal: JsonObject = JsonObject(emptyMap()),
    val scale: Int = 1,
    val limited: Boolean = false,
    val sessions: List<BatteryChargeSession> = emptyList(),
) {
    val capacityAh: Double? get() = capacity?.batteryNumber("ah")?.takeIf { it > 0.0 }
    /** Structured health state; legacy JSON reason/percent fields remain untouched. */
    val healthClassification: BatteryHealthClassification
        get() = when (health?.batteryText("classification")) {
            "reference" -> BatteryHealthClassification.REFERENCE
            "estimate" -> BatteryHealthClassification.ESTIMATE
            else -> when (health?.batteryText("reason")) {
                "estimate", "range" -> BatteryHealthClassification.ESTIMATE
                "reference", "no-spec" -> BatteryHealthClassification.REFERENCE
                else -> BatteryHealthClassification.NO_DATA
            }
        }
    val healthPercent: Double? get() = health?.takeIf { row ->
        val classification = row.batteryText("classification")
        classification == "estimate" || classification == "reference"
            || (classification.isBlank() && row.batteryText("reason") in setOf("estimate", "reference", "range"))
    }?.batteryNumber("percent")?.coerceIn(0.0, 100.0)
    val series: Int get() = nominal.batteryNumber("series")?.toInt()?.takeIf { it in 1..40 } ?: 0
    val historySummary: JsonObject? get() = history["summary"] as? JsonObject
    val ocvCurve: List<BatteryOcvPoint> get() = (ocv?.get("curve") as? JsonArray).orEmpty().mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        val voltage = row.batteryNumber("fitV") ?: row.batteryNumber("v") ?: return@mapNotNull null
        val soc = row.batteryNumber("soc")?.takeIf { it in 0.0..100.0 } ?: return@mapNotNull null
        BatteryOcvPoint(soc, voltage)
    }

    /** No interpolation or zero fallback: absent measurements remain null and explicit gaps survive. */
    fun historyPoints(key: String, bucketed: Boolean = true): List<BatteryHistoryPoint> {
        var previousBucket: Double? = null
        var skipped = false
        return (history["points"] as? JsonArray).orEmpty().take(10_000).mapNotNull { element ->
            val row = element as? JsonObject
            val time = row?.batteryNumber("t")?.toLong()?.takeIf { it > 0L }
            if (row == null || time == null) { skipped = true; return@mapNotNull null }
            val bucket = row.batteryNumber("b")
            val gap = skipped || row.batteryBoolean("gap") || row.batteryBoolean("healthGap") ||
                bucketed && bucket != null && previousBucket != null && bucket > previousBucket + 1.0
            val measured = row.batteryNumber(key)?.takeUnless { key == "soc" && it !in 0.0..100.0 }
            val value = measured?.let { if (key == "a" || key == "w") it * scale else it }
            skipped = false
            if (bucket != null) previousBucket = bucket
            BatteryHistoryPoint(time, value, gap)
        }
    }

    companion object {
        /** A report-only host may omit analysis results; this never estimates capacity from SOC/server SOH. */
        fun fromJson(value: JsonObject): BatteryAnalysis {
            fun objects(key: String): Map<String, JsonObject> = (value[key] as? JsonObject).orEmpty()
                .mapNotNull { (id, result) -> (result as? JsonObject)?.let { id to it } }.toMap()
            return BatteryAnalysis(
                history = value["history"] as? JsonObject ?: value.takeIf { "points" in it } ?: JsonObject(emptyMap()),
                summaries = objects("summaries"), displaySummaries = objects("displaySummaries"),
                capacity = value["capacity"] as? JsonObject, health = value["health"] as? JsonObject,
                ocv = value["ocv"] as? JsonObject, nominal = value["nominal"] as? JsonObject ?: JsonObject(emptyMap()),
                scale = if (value.batteryNumber("scale") == 2.0) 2 else 1,
                limited = value.batteryBoolean("limited"),
                sessions = (value["sessions"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { row ->
                    BatteryChargeSession(
                        id = row.batteryText("id"), fromMs = row.batteryNumber("fromMs")?.toLong() ?: 0L,
                        toMs = row.batteryNumber("toMs")?.toLong() ?: 0L, ended = row.batteryBoolean("ended"),
                        socStart = row.batteryNumber("socStart")?.takeIf { it in 0.0..100.0 },
                        socEnd = row.batteryNumber("socEnd")?.takeIf { it in 0.0..100.0 },
                        minutes = row.batteryNumber("minutes"), hidden = row.batteryBoolean("hidden"),
                        truncated = row.batteryBoolean("truncated"), raw = row,
                    )
                },
            )
        }
        fun fromJson(text: String): BatteryAnalysis = fromJson(Json.parseToJsonElement(text) as JsonObject)
    }
}

data class BatteryHistoryPoint(val timeMs: Long, val value: Double?, val gapBefore: Boolean = false)
data class BatteryOcvPoint(val soc: Double, val voltage: Double)
data class BatteryChargeSession(
    val id: String,
    val fromMs: Long,
    val toMs: Long,
    val ended: Boolean,
    val socStart: Double? = null,
    val socEnd: Double? = null,
    val minutes: Double? = null,
    val hidden: Boolean = false,
    val truncated: Boolean = false,
    val raw: JsonObject = JsonObject(emptyMap()),
)

/** Accept the same numeric strings as the original pure JS algorithms, but never blank/null/non-finite. */
fun JsonObject.batteryNumber(key: String): Double? = (get(key) as? JsonPrimitive)?.takeUnless { it is JsonNull }
    ?.content?.takeIf { it.isNotBlank() }?.toDoubleOrNull()?.takeIf { it.isFinite() }
fun JsonObject.batteryText(key: String): String = (get(key) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()
fun JsonObject.batteryBoolean(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
