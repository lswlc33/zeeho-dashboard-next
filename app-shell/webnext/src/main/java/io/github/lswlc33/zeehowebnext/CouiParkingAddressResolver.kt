package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only real provider replies are cached; no account, coordinate or address is logged or persisted. */
internal class CouiParkingAddressResolver(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private data class Entry(val address: String?, val at: Long)
    private val mutex = Mutex()
    private var owner: Any? = null
    private val cache = LinkedHashMap<Pair<Double, Double>, Entry>(20, 0.75f, true)

    suspend fun resolve(identity: Any, latitude: Double, longitude: Double, isCurrent: () -> Boolean,
        primary: suspend () -> String?, fallback: suspend () -> String?): String? {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (!isCurrent() || !latitude.isFinite() || !longitude.isFinite() ||
            latitude !in -85.05112878..85.05112878 || longitude !in -180.0..180.0 ||
            latitude == 0.0 && longitude == 0.0) return null
        return mutex.withLock {
            caller.ensureActive()
            if (!isCurrent()) return@withLock null
            if (owner != identity) { cache.clear(); owner = identity }
            val point = latitude to longitude
            val hit = cache[point]
            val ttl = if (hit?.address == null) 5 * 60_000L else 30 * 60_000L
            if (hit != null && nowMs() - hit.at in 0 until ttl) {
                caller.ensureActive()
                return@withLock hit.address.takeIf { isCurrent() }
            }
            suspend fun query(provider: suspend () -> String?): String? {
                caller.ensureActive()
                if (!isCurrent()) return null
                val result = try { provider() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                caller.ensureActive()
                return result?.trim()?.takeIf { it.isNotEmpty() }?.take(512)?.takeIf { isCurrent() }
            }
            // Platform fallback is reached only after a real failure/unavailable primary.
            val result = query(primary) ?: query(fallback)
            caller.ensureActive()
            if (!isCurrent()) return@withLock null
            cache[point] = Entry(result, nowMs())
            while (cache.size > 20) { val oldest = cache.entries.iterator(); oldest.next(); oldest.remove() }
            result
        }
    }
}
