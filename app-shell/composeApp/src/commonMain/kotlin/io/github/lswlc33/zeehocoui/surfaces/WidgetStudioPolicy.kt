package io.github.lswlc33.zeehocoui.surfaces

public data class WidgetStudioLayout(
    val slots: Int, val columns: Int, val art: Boolean, val controls: Boolean, val header: Boolean = true,
)

public data class WidgetStudioCapabilities(
    val android: Boolean, val mini: Boolean, val variants: Boolean,
    val interactions: Boolean, val live: Boolean, val art: Boolean, val goal: Boolean,
)

/** Size determines capacity. Neither optional element changes the statistics grid. */
public object WidgetStudioPolicy {
    private val miniature = WidgetStudioLayout(0, 1, false, false, header = false)
    private val small = WidgetStudioLayout(1, 1, false, true)
    private val medium = WidgetStudioLayout(2, 2, true, true)
    private val large = WidgetStudioLayout(6, 3, true, true)

    public fun layout(size: String, showArt: Boolean, showControls: Boolean, statsHidden: Boolean): WidgetStudioLayout {
        val base = when (size) {
            "1x1" -> return miniature
            "small", "2x2" -> small
            "medium", "4x2" -> medium
            "large", "4x4" -> large
            else -> error("Unknown widget size: $size")
        }
        return base.copy(
            slots = if (statsHidden) 0 else base.slots,
            art = base.art && showArt, controls = base.controls && size != "2x2" && showControls,
        )
    }

    public fun capabilities(android: Boolean, size: String, iosMajor: Int, iosMinor: Int): WidgetStudioCapabilities {
        val mini = size == "1x1"
        return WidgetStudioCapabilities(
            android = android, mini = mini, variants = !mini,
            interactions = !mini && (if (android) size != "2x2" && size != "small" else iosMajor >= 17),
            live = !android && (iosMajor > 16 || iosMajor == 16 && iosMinor >= 1),
            art = !mini && size != "small" && size != "2x2", goal = !mini,
        )
    }

    public fun targetKm(tripKm: Int, reserveKm: Int): Int? = if (tripKm == 0) null else tripKm + reserveKm

    /** Translucent cards use wallpaper contrast instead of a fixed accent. */
    public fun customAccent(darkMode: Int): Boolean = darkMode != 2 && darkMode != 3

    public fun accentArgb(dark: Boolean, accent: String, charging: Boolean): Int = when {
        accent == "amber" -> if (dark) 0xFFFFCF89 else 0xFF875307
        accent == "blue" -> if (dark) 0xFF8AB9FF else 0xFF174F9A
        accent == "auto" && charging -> if (dark) 0xFFC2FC74 else 0xFF336B08
        else -> if (dark) 0xFF8DFFFB else 0xFF006F64
    }.toInt()

    // Android persists remaining; the editor and WidgetKit speak range. Never rewrite old keys on read.
    public fun canonicalField(field: String): String = if (field == "remaining") "range" else field
    public fun nativeField(field: String): String = if (field == "range") "remaining" else field

    private val androidIds = setOf(
        "today", "last", "duration", "tireFront", "tireRear", "tirePair",
        "integral", "total", "voltage", "power", "soc", "current",
        "chargeState", "fullAt", "charged", "tireTempFront", "tireTempRear", "batteryTemp",
        "chargeCount", "chargeDays", "chargeKm", "chargeUsed", "per10", "remaining",
        "perAh", "fullMin", "monthMile", "monthDays", "monthDuration", "maxSpeed",
        "avgSpeed", "tireTempPair", "fans", "follows", "carbon", "posts",
    )
    private val appleIds = setOf(
        "today", "last", "duration", "total", "soc", "range",
        "voltage", "current", "power", "chargeState", "fullAt", "charged",
        "tireFront", "tireRear", "tirePair", "tireTempFront", "tireTempRear", "integral",
        "unread",
    )

    internal fun selectable(field: String, android: Boolean): Boolean = when {
        android -> nativeField(field) in androidIds
        field == "fullAt" || field == "charged" -> false
        else -> field in appleIds
    }

    public fun androidDefaults(slots: Int, charging: Boolean): List<String> = when (slots) {
        1 -> listOf(if (charging) "fullMin" else "total")
        2 -> if (charging) listOf("power", "fullMin") else listOf("monthMile", "monthDuration")
        else -> if (charging) listOf("power", "current", "batteryTemp", "charged", "fullAt", "fullMin")
            else listOf("integral", "total", "last", "monthMile", "monthDays", "monthDuration")
    }

    /** Android callers receive storage IDs; the editor always receives canonical IDs. */
    public fun androidFields(configured: List<String>?, slots: Int, charging: Boolean): List<String> =
        project(configured.orEmpty().map(::nativeField), androidIds, androidDefaults(slots, charging), slots)

    internal fun fields(configured: List<String>, slots: Int, charging: Boolean, android: Boolean): List<String> {
        if (slots == 0) return emptyList()
        if (android) return androidFields(configured, slots, charging).map(::canonicalField)
        val defaults = when (slots) {
            1 -> listOf("total")
            2 -> listOf("total", "tirePair")
            else -> listOf("total", "tireFront", "tireRear", "voltage", "integral", "range")
        }
        return project(configured, appleIds, defaults, slots)
    }

    private fun project(ids: List<String>, allowed: Set<String>, defaults: List<String>, slots: Int): List<String> =
        (ids + defaults).asSequence().filter { it in allowed }.distinct().take(slots).toList()
}
