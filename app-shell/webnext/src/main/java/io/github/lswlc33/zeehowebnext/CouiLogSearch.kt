package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

/** 原生 journal 的有界全文扫描。泛型边界使契约测试直接执行生产分页、取消和去重逻辑。 */
internal object CouiLogSearch {
    const val MAX_ROWS = 6000
    const val PAGE_SIZE = 200
    data class Page<T>(val rows: List<T>, val next: String, val generation: Long, val scanned: Int = rows.size)
    data class Progress<T>(val matches: List<T>, val scanned: Int, val generation: Long, val complete: Boolean, val limited: Boolean)
    class Invalidated : IllegalStateException("journal_changed")

    suspend fun <T> scan(
        query: String,
        read: suspend (after: String, limit: Int) -> Page<T>,
        id: (T) -> String,
        text: (T) -> String,
        current: () -> Boolean,
        publish: suspend (Progress<T>) -> Unit,
        // 默认整串包含；字段语法由调用方传入，保持 scan 对行类型无感。
        accept: ((String, T) -> Boolean)? = null,
    ) {
        val needle = query.trim()
        if (needle.isEmpty()) return
        var after = ""
        var generation: Long? = null
        var scanned = 0
        val cursors = hashSetOf<String>()
        val matchedIds = hashSetOf<String>()
        val found = arrayListOf<T>()
        while (scanned < MAX_ROWS) {
            currentCoroutineContext().ensureActive()
            if (!current()) return
            val limit = minOf(PAGE_SIZE, MAX_ROWS - scanned)
            val page = read(after, limit)
            currentCoroutineContext().ensureActive()
            if (!current()) return
            if (generation != null && generation != page.generation) throw Invalidated()
            if (page.generation < 0 || page.scanned !in 0..limit || page.rows.size > page.scanned) throw Invalidated()
            generation = page.generation
            // 原生续页必须推进；坏游标/空页不能变成无限循环。
            if (page.next.isNotEmpty() && (page.scanned == 0 || page.next == after || !cursors.add(page.next))) throw Invalidated()
            for (row in page.rows) {
                currentCoroutineContext().ensureActive()
                if (!current()) return
                val hit = accept?.invoke(needle, row) ?: text(row).contains(needle, ignoreCase = true)
                if (hit && matchedIds.add(id(row))) found += row
            }
            scanned += page.scanned
            val complete = page.next.isEmpty() || scanned == MAX_ROWS
            if (!current()) return
            publish(Progress(found.toList(), scanned, page.generation, complete, scanned == MAX_ROWS && page.next.isNotEmpty()))
            if (complete) return
            after = page.next
            // 每页让出执行权，使新查询/离页能取消，也让 Compose 先显示当前匹配。
            yield()
        }
    }
}
