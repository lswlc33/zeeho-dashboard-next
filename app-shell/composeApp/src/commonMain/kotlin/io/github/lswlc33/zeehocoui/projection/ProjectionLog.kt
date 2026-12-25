package io.github.lswlc33.zeehocoui.projection

import io.github.lswlc33.zeehocoui.ui.formatHomeLocalDateTime

/** A short, copyable diagnostic event. It never keeps raw credentials or vehicle identifiers. */
public class ProjectionLogEntry(
    public val atEpochMillis: Long,
    rawEvent: String,
) {
    public val event: String = sanitizeProjectionLog(rawEvent)

    public fun format(): String =
        formatHomeLocalDateTime(atEpochMillis, "yyyy-MM-dd HH:mm:ss.SSS") + " " + event

    override fun toString(): String = format()

    override fun equals(other: Any?): Boolean =
        other is ProjectionLogEntry && atEpochMillis == other.atEpochMillis && event == other.event

    override fun hashCode(): Int = 31 * atEpochMillis.hashCode() + event.hashCode()
}

private val projectionSensitiveKey = Regex(
    "(?i)(password|passwd|pass|psk|token|secret|vin|ssid|coordinate|latitude|longitude)\\s*[:=]\\s*[^,;\\s]+",
)
private val projectionCoordinate = Regex("(?<![A-Za-z])[-+]?\\d{1,3}\\.\\d{3,}(?:[,/ ]+[-+]?\\d{1,3}\\.\\d{3,})?")

internal fun sanitizeProjectionLog(raw: String): String {
    val normalized = raw.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(240)
    return projectionCoordinate.replace(
        projectionSensitiveKey.replace(normalized) { match ->
            match.value.substringBefore(':').substringBefore('=').trim() + "=<redacted>"
        },
        "<redacted>",
    ).ifBlank { "事件" }
}
