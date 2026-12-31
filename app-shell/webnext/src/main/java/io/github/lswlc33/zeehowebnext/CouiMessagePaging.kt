package io.github.lswlc33.zeehowebnext

import org.json.JSONObject

internal fun CouiReply.messageUnreadCount(): Int? {
    if (!ok) return null
    val value = (data as? JSONObject)?.opt("noRead") ?: return null
    return value.toString().toIntOrNull()?.takeIf { it >= 0 }
}

internal data class CouiMessagePage(val rows: List<JSONObject>, val rawCount: Int, val fingerprint: String, val terminal: Boolean)

internal fun parseCouiMessagePage(reply: CouiReply, page: Int, pageSize: Int): CouiMessagePage? {
    if (!reply.ok) return null
    val data = reply.data as? JSONObject ?: return null
    val raw = data.optJSONArray("messageVOList") ?: data.optJSONArray("list") ?: return null
    val normalized = normalizeCouiMessageReply(reply).obj().optJSONArray("list") ?: return null
    // noRead is an unread count, never a total-row count.
    val pages = listOf("totalPages", "pages", "pageCount").firstNotNullOfOrNull { key ->
        data.opt(key)?.toString()?.toIntOrNull()?.takeIf { it >= 0 }
    }
    val total = listOf("total", "totalCount", "totalElements").firstNotNullOfOrNull { key ->
        data.opt(key)?.toString()?.toLongOrNull()?.takeIf { it >= 0 }
    }
    val observedEnd = (page.toLong() - 1) * pageSize + raw.length()
    val pageEnd = page.toLong() * pageSize
    // Ignore contradictory totals (for example total=6 with a full 20-row first page).
    val explicitEnd = data.opt("hasNext") == false || data.opt("hasMore") == false ||
        pages != null && pages > 0 && page == pages || total != null && total >= observedEnd && total <= pageEnd
    return CouiMessagePage(normalized.couiObjects(), raw.length(), raw.toString(), raw.length() < pageSize || explicitEnd)
}

/** One request lease per generation; failed/stale requests never advance the page. */
internal class CouiMessagePages(val pageSize: Int = 20) {
    data class Ticket(val generation: Long, val page: Int)
    var generation = 0L
        private set
    var nextPage = 1
        private set
    var rows: List<JSONObject> = emptyList()
        private set
    var loaded = false
        private set
    var hasMore = true
        private set
    var repeatedPage = false
        private set
    private var pending: Ticket? = null
    private val fingerprints = mutableSetOf<String>()

    fun reset(): Long {
        generation++
        nextPage = 1
        loaded = false
        hasMore = true
        repeatedPage = false
        pending = null
        fingerprints.clear()
        // Retain confirmed rows while a refresh is pending or fails.
        return generation
    }

    fun begin(expected: Long = generation): Ticket? {
        if (expected != generation || pending != null || !hasMore) return null
        return Ticket(generation, nextPage).also { pending = it }
    }

    fun fail(ticket: Ticket) { if (pending == ticket) pending = null }

    fun accept(ticket: Ticket, page: CouiMessagePage): Boolean {
        if (pending != ticket || ticket.generation != generation || ticket.page != nextPage) return false
        pending = null
        val merged = linkedMapOf<String, JSONObject>()
        fun key(row: JSONObject) = row.vehicleMessageId().takeIf { it.isNotBlank() }?.let { "id:$it" } ?: "row:$row"
        if (ticket.page > 1) rows.forEach { merged[key(it)] = it }
        val before = merged.size
        page.rows.forEach { merged[key(it)] = it }
        repeatedPage = ticket.page > 1 && (page.fingerprint in fingerprints || merged.size == before && page.rawCount > 0)
        fingerprints += page.fingerprint
        rows = merged.values.toList()
        loaded = true
        hasMore = !page.terminal && !repeatedPage
        nextPage = ticket.page + 1
        return true
    }
}
