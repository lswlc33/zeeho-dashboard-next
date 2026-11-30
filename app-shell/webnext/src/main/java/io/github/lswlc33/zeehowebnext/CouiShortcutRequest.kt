package io.github.lswlc33.zeehowebnext

/** Launcher metadata contains only these public commands, never a vehicle or account binding. */
internal object CouiShortcutCommands {
    const val PREFIX = "io.github.lswlc33.zeehocoui.shortcut."
    fun parse(action: String?): String? = action?.takeIf { it.startsWith(PREFIX) }
        ?.removePrefix(PREFIX)?.takeIf { it in setOf("find", "horn", "lock_control", "seat", "lock", "unlock") }
    /** Existing home semantics: headLock=true means locked; only explicit known values can toggle. */
    fun lockAction(vararg values: String?): String? {
        val known = values.mapNotNull { it?.lowercase(java.util.Locale.ROOT) }.filter { it in setOf("0", "1", "false", "true") }
        val states = known.map { it == "1" || it == "true" }.distinct()
        return if (states.size != 1) null else if (states.single()) "unlock" else "lock"
    }
    fun lockObservationFresh(observedAt: Long, now: Long): Boolean =
        observedAt > 0 && now >= observedAt && now - observedAt <= 60_000L
    fun control(command: String): String? = when (command) {
        "find" -> "horn"
        "horn" -> "loud"
        "lock", "unlock", "seat" -> command
        else -> null
    }
}

/** In-memory, one-use confirmation. Never saved in Bundle, preferences, or the launch Intent. */
internal class CouiShortcutRequest(val command: String) {
    @Volatile private var active = true
    private var consumed = false
    private var identity: List<String>? = null
    var onCancel: (() -> Unit)? = null
    @Synchronized fun bind(value: List<String>): Boolean {
        if (!active || consumed) return false
        val previous = identity
        if (previous != null && previous != value) { cancel(); return false }
        identity = value.toList()
        return true
    }
    @Synchronized fun confirm(action: String, current: List<String>): Boolean {
        val allowed = if (command == "lock_control") action == "lock" || action == "unlock"
            else CouiShortcutCommands.control(command) == action
        if (!allowed || consumed || !matches(current)) return false
        consumed = true
        return true
    }
    @Synchronized fun matches(current: List<String>): Boolean = active && identity != null && identity == current
    @Synchronized fun cancel() { active = false; onCancel?.invoke(); onCancel = null }
}
