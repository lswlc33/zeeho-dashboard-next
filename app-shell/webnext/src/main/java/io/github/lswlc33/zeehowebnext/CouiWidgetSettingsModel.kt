package io.github.lswlc33.zeehowebnext

/** Read-back values, not optimistic UI values. Instance values already include global fallback. */
internal data class CouiWidgetSettings(
    val id: Int,
    val size: String,
    val vin: String,
    val vehicle: String,
    val showName: Boolean,
    val showTime: Boolean,
    val dark: Int,
    val timeMode: Int,
    val tap: Int,
    val stats4x4: List<String>,
    val stats4x2: List<String>,
) {
    fun stats(size: String): List<String> = when (size) {
        "4x4" -> stats4x4
        "4x2" -> stats4x2
        else -> emptyList()
    }

    fun sameOptions(other: CouiWidgetSettings): Boolean =
        vin == other.vin && showName == other.showName && showTime == other.showTime &&
            dark == other.dark && timeMode == other.timeMode && tap == other.tap &&
            stats4x4 == other.stats4x4 && stats4x2 == other.stats4x2
}

/** Epochs distinguish A → B → A from the first visit to A. Empty-account local editing is valid. */
internal data class CouiWidgetSettingsOwner(val accountId: String, val vin: String, val accountEpoch: Long, val vehicleEpoch: Long)

internal val couiWidgetSizes = listOf("1x1", "2x2", "4x2", "4x4")

/** Existing instances keep their provider size; only the global preview has a selectable size. */
internal fun couiWidgetEditingSize(widget: CouiWidgetSettings, defaultSize: String): String? =
    (if (widget.id == 0) defaultSize else widget.size).takeIf { it in couiWidgetSizes }

/** A metric already in another slot swaps places; malformed/stale slot requests are rejected. */
internal fun couiWidgetChooseStat(ids: List<String>, size: String, slot: Int, field: String): List<String>? {
    val count = when (size) { "4x2" -> 2; "4x4" -> 6; else -> return null }
    if (ids.size != count || ids.distinct().size != count || slot !in ids.indices || field.isBlank()) return null
    val next = ids.toMutableList()
    val used = next.indexOf(field)
    if (used == slot) return ids
    if (used >= 0) next[used] = next[slot]
    next[slot] = field
    return next
}
