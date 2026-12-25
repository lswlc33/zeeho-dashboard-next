package io.github.lswlc33.zeehocoui.platform

import kotlinx.serialization.json.*
import platform.Foundation.NSLock
import platform.Foundation.NSUserDefaults

/** Only fixed event names and bounded counters enter this store. */
internal object IosAppLog {
    private const val key = "zeehocoui.app-log.v1"
    private const val replayKey = "zeehocoui.screen-cast.log.v1"
    private val defaults = NSUserDefaults.standardUserDefaults
    private val lock = NSLock()
    private val session = IosAppPlatform().randomId()

    fun event(source: String, title: String, detail: String, failed: Boolean = false) {
        lock.lock()
        try {
            val row = row(source, title, detail, now(), IosAppPlatform().randomId(), session, failed)
            val rows = (localRows() + row).takeLast(200)
            defaults.setObject(JsonArray(rows).toString(), forKey = key)
        } finally { lock.unlock() }
    }

    private fun categoryOf(source: String): String = when (source) {
        "carplay", "screen-cast" -> "background"
        "meter-pack-push" -> "network"
        else -> "lifecycle"
    }

    fun read(group: NSUserDefaults?): List<JsonObject> {
        val clearedAt = defaults.doubleForKey("$key.clearedAt")
        val replay = decode(group?.stringForKey(replayKey)).takeLast(100).mapNotNull { entry ->
            val event = entry.field("event")
            val at = entry.field("at").toLongOrNull()?.takeIf { it > clearedAt } ?: return@mapNotNull null
            if (event !in replayEvents) return@mapNotNull null
            val count = entry.field("count").toIntOrNull()?.takeIf { it >= 0 }
            row("screen-cast", "投屏", if (count == null) event else "$event count=$count",
                at, "replay-$at-$event", session, event.endsWith("failed"))
        }
        return (localRows() + replay).sortedByDescending { it.field("at").toLongOrNull() ?: 0L }
    }

    fun clear() {
        lock.lock()
        try {
            defaults.setDouble(now().toDouble(), forKey = "$key.clearedAt")
            defaults.removeObjectForKey(key)
        } finally { lock.unlock() }
    }

    fun page(group: NSUserDefaults?, query: String): JsonObject = buildJsonObject {
        val terms = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        put("rows", JsonArray(read(group).filter { entry ->
            terms.all { term ->
                if (term.startsWith("source:", ignoreCase = true))
                    entry.field("source").contains(term.substringAfter(':'), ignoreCase = true)
                else listOf("title", "source", "detail").any { entry.field(it).contains(term, ignoreCase = true) }
            }
        }))
        put("session", session)
    }

    fun export(group: NSUserDefaults?): String = read(group).asReversed().joinToString("\n") { entry ->
        listOf(entry.field("at"), entry.field("level"), entry.field("source"), entry.field("title"), entry.field("detail"))
            .joinToString("\t")
    }

    private fun row(source: String, title: String, detail: String, at: Long, id: String, session: String, failed: Boolean) = buildJsonObject {
        put("id", id)
        put("at", at)
        put("sessionId", session)
        put("kind", "event")
        put("category", categoryOf(source))
        put("source", source)
        put("title", title)
        put("detail", detail)
        put("level", if (failed) "err" else "info")
    }

    private fun now() = IosAppPlatform().nowMillis()
    private fun localRows() = decode(defaults.stringForKey(key))
    private fun decode(value: String?) = value
        ?.let { runCatching { Json.parseToJsonElement(it) as? JsonArray }.getOrNull() }
        .orEmpty().mapNotNull { it as? JsonObject }
    private fun JsonObject.field(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private val replayEvents = setOf("starting", "active", "paused", "stopped", "failed",
        "control-connected", "media-connected", "data-connected", "encoder-ready",
        "first-frame", "first-frame-sent", "connection-failed", "protocol-failed")
}
