package io.github.lswlc33.zeehowebnext

internal class CouiMapTileQueue<Request>(private val parallelism: Int) {
    private var owner: Any? = null
    private val pending = LinkedHashSet<Request>()
    private val active = HashSet<Request>()

    init { require(parallelism > 0) }

    @Synchronized
    fun replace(viewport: Any, requests: List<Request>): List<Request> {
        owner = viewport
        pending.clear()
        requests.filterTo(pending) { it !in active }
        return claim()
    }

    @Synchronized
    fun complete(request: Request): List<Request> {
        if (!active.remove(request)) return emptyList()
        return claim()
    }

    @Synchronized
    fun clear(viewport: Any) {
        if (owner !== viewport) return
        owner = null
        pending.clear()
    }

    private fun claim(): List<Request> = buildList {
        val waiting = pending.iterator()
        while (active.size < parallelism && waiting.hasNext()) {
            val request = waiting.next()
            waiting.remove()
            active.add(request)
            add(request)
        }
    }
}
