package io.github.lswlc33.zeehowebnext

import java.net.HttpURLConnection
import java.util.concurrent.CancellationException

/** One feature visit. Closing is permanent; later visits must allocate a fresh scope. */
internal class CouiFeatureRequestScope(
    private val isCurrent: () -> Boolean = { true },
) : AutoCloseable {
    private val lock = Any()
    private var closed = false
    private val connections = LinkedHashSet<HttpURLConnection>()
    private val children = LinkedHashSet<CouiFeatureRequestScope>()
    private var detached: (() -> Unit)? = null

    val isActive: Boolean get() = synchronized(lock) { !closed } && isCurrent()

    fun child(isCurrent: () -> Boolean = { true }): CouiFeatureRequestScope {
        val child = CouiFeatureRequestScope { this.isActive && isCurrent() }
        val accepted = synchronized(lock) {
            if (closed) false else {
                child.detached = { synchronized(lock) { children.remove(child) }; Unit }
                children.add(child)
                true
            }
        }
        if (!accepted) child.close()
        return child
    }

    fun checkCurrent() {
        if (!isActive || Thread.currentThread().isInterrupted) {
            throw CancellationException("FEATURE_PAGE_INACTIVE")
        }
    }

    fun attach(connection: HttpURLConnection) {
        val accepted = synchronized(lock) {
            if (closed || !isCurrent() || Thread.currentThread().isInterrupted) false
            else { connections.add(connection); true }
        }
        if (!accepted) {
            runCatching { connection.disconnect() }
            throw CancellationException("FEATURE_PAGE_INACTIVE")
        }
        // A close/identity change may race registration. Never proceed with that connection.
        try { checkCurrent() }
        catch (cancelled: CancellationException) { release(connection); throw cancelled }
    }

    fun release(connection: HttpURLConnection) {
        val owned = synchronized(lock) { connections.remove(connection) }
        if (owned) runCatching { connection.disconnect() }
    }

    override fun close() {
        val pending = synchronized(lock) {
            if (closed) return
            closed = true
            (connections.toList() to children.toList()).also { connections.clear(); children.clear() }
        }
        pending.first.forEach { runCatching { it.disconnect() } }
        pending.second.forEach { it.close() }
        detached?.invoke()
        detached = null
    }
}
