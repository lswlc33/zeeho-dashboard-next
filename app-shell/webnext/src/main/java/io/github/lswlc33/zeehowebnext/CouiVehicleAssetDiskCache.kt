package io.github.lswlc33.zeehowebnext

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal enum class VehicleAssetKind(val limit: Long) {
    Image(3L * 1024 * 1024), Model(60L * 1024 * 1024), Resource(60L * 1024 * 1024)
}

internal class VehicleAssetResponse(val mime: String, val length: Long?, val input: InputStream,
    private val closeTransport: () -> Unit = {},
) : Closeable {
    override fun close() { try { input.close() } finally { closeTransport() } }
}

/**
 * Pure disk core; transport injection never changes the facade's production URL/DNS/TLS policy.
 * State is shared across instances for one canonical directory. The state monitor only guards maps;
 * network, validation and IO run outside it. Maintenance serializes directory accounting / renames,
 * never network or full-file hashing. Reservations bound complete files + concurrent temporary data.
 */
internal class VehicleAssetDiskCache(
    directory: File,
    private val fetch: (String) -> VehicleAssetResponse,
    private val budget: Long = 256L * 1024 * 1024,
    private val clock: () -> Long = System::currentTimeMillis,
    private val deliveryGraceMillis: Long = 120_000L,
) {
    private val root = directory.canonicalFile
    private val state = states.getOrPut(root.path) { State() }

    fun file(rawUrl: String, kind: VehicleAssetKind, identity: String = rawUrl): File? = access(rawUrl, kind, true, identity)
    fun cached(rawUrl: String, kind: VehicleAssetKind): File? = access(rawUrl, kind, false, rawUrl)

    /** Explicit decoder rejection; never delete a newer in-flight generation or an unrelated path. */
    fun invalidate(rawUrl: String, kind: VehicleAssetKind, expectedFile: File?, identity: String = rawUrl): Boolean {
        if (VehicleAssetUrls.parse(rawUrl) == null) return false
        val key = sha256(identity.toByteArray(Charsets.UTF_8))
        val target = File(root, "$key.asset")
        if (expectedFile != null && expectedFile.canonicalFile != target) return false
        val flight = Flight(true)
        synchronized(state) {
            if (state.flights.containsKey(key)) return false
            state.flights[key] = flight
        }
        return try {
            val meta = readMetadata(File(root, "$key.meta"))
            if (meta != null && !VehicleAssetFormats.allowed(rawUrl, kind, meta.mime)) false
            else {
                val removed = !target.exists() || target.delete()
                File(root, "$key.meta").delete()
                removed
            }
        } finally {
            synchronized(state) { state.flights.remove(key, flight); state.pins.remove(key) }
            flight.done.complete(false)
        }
    }

    private fun access(raw: String, kind: VehicleAssetKind, download: Boolean, identity: String): File? {
        if (VehicleAssetUrls.parse(raw) == null) return null
        val key = sha256(identity.toByteArray(Charsets.UTF_8))
        val mine = Flight(false)
        val previous = synchronized(state) {
            state.flights[key] ?: run { state.flights[key] = mine; null }
        }
        if (previous != null) {
            if (!download) return null
            return try {
                if (previous.done.get(120, TimeUnit.SECONDS) || previous.maintenance) access(raw, kind, download, identity) else null
            } catch (_: InterruptedException) { Thread.currentThread().interrupt(); null }
            catch (_: Exception) { null }
        }
        var result: File? = null
        try {
            val data = File(root, "$key.asset")
            val meta = File(root, "$key.meta")
            val stored = readMetadata(meta)
            if (stored != null && valid(data, stored, raw, kind)) result = data
            else {
                // Wrong-kind lookups do not erase a valid asset belonging to another kind.
                val usable = stored != null && VehicleAssetKind.entries.any { it != kind && valid(data, stored, raw, it) }
                if (!usable) { data.delete(); meta.delete() }
                if (download && !usable) result = download(raw, key, kind)
            }
            if (result != null) {
                val now = clock()
                synchronized(state) { state.pins[key] = now + deliveryGraceMillis }
                result.setLastModified(now)
            }
        } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        catch (_: Exception) { /* No URLs, payloads or exception messages in logs. */ }
        finally {
            synchronized(state) { state.flights.remove(key, mine) }
            mine.done.complete(result != null)
        }
        return result
    }

    private fun download(raw: String, key: String, kind: VehicleAssetKind): File? {
        val reserve = kind.limit + METADATA_ALLOWANCE
        if (!reserve(key, reserve)) return null
        val nonce = UUID.randomUUID().toString()
        val temp = File(root, "$key.part-$nonce")
        val tempMeta = File(root, "$key.meta-part-$nonce")
        try {
            val deadline = System.nanoTime() + 120_000_000_000L
            val metadata = fetch(raw).use { response ->
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                require(System.nanoTime() < deadline)
                val mime = response.mime.substringBefore(';').trim().lowercase(Locale.ROOT)
                require(VehicleAssetFormats.allowed(raw, kind, mime))
                require(response.length == null || response.length in 1..kind.limit)
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                FileOutputStream(temp).use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        require(System.nanoTime() < deadline)
                        val count = response.input.read(buffer)
                        if (count < 0) break
                        require(count > 0)
                        total += count
                        require(total <= kind.limit && (response.length == null || total <= response.length))
                        digest.update(buffer, 0, count); sink.write(buffer, 0, count)
                    }
                    require(total > 0 && (response.length == null || total == response.length))
                    sink.fd.sync()
                }
                require(VehicleAssetFormats.valid(temp, raw, kind, mime))
                Metadata(mime, total, digest.digest().hex())
            }
            FileOutputStream(tempMeta).use { sink ->
                sink.write(("1\n" + metadata.mime + "\n" + metadata.size + "\n" + metadata.hash + "\n").toByteArray(Charsets.US_ASCII))
                sink.fd.sync()
            }
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            require(System.nanoTime() < deadline)
            return state.maintenance.withLock {
                val data = File(root, "$key.asset"); val meta = File(root, "$key.meta")
                // Metadata is the commit marker: a crash between these moves is never a trusted hit.
                Files.move(temp.toPath(), data.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                try { Files.move(tempMeta.toPath(), meta.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
                catch (failure: Exception) { data.delete(); meta.delete(); throw failure }
                data
            }
        } finally {
            temp.delete(); tempMeta.delete()
            state.maintenance.withLock { state.reserved -= reserve }
        }
    }

    private fun valid(file: File, metadata: Metadata, raw: String, kind: VehicleAssetKind): Boolean = try {
        file.isFile && metadata.size in 1..kind.limit && file.length() == metadata.size &&
            VehicleAssetFormats.allowed(raw, kind, metadata.mime) && file.inputStream().use { input ->
                val digest = MessageDigest.getInstance("SHA-256"); val bytes = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val count = input.read(bytes)
                    if (count < 0) break
                    total += count; require(total <= metadata.size); digest.update(bytes, 0, count)
                }
                total == metadata.size && digest.digest().hex() == metadata.hash
            } && VehicleAssetFormats.valid(file, raw, kind, metadata.mime)
    } catch (cancelled: InterruptedException) { throw cancelled }
    catch (_: Exception) { false }

    private fun readMetadata(file: File): Metadata? = try {
        require(file.isFile && file.length() in 1..METADATA_ALLOWANCE)
        val lines = file.readLines(Charsets.US_ASCII)
        require(lines.size == 4 && lines[0] == "1")
        require(Regex("[a-z0-9.+-]+/[a-z0-9.+-]+").matches(lines[1]) && Regex("[0-9a-f]{64}").matches(lines[3]))
        Metadata(lines[1], lines[2].toLong(), lines[3])
    } catch (_: Exception) { null }

    /** Refuse a new fetch if all possible LRU victims are in use or recently delivered. */
    private fun reserve(key: String, bytes: Long): Boolean = state.maintenance.withLock {
        if (bytes > budget || (!root.isDirectory && !root.mkdirs())) return false
        val files = root.listFiles()?.toList() ?: return false
        if (files.size > 16_384) return false
        var used = state.reserved
        val groups = files.filter { ENTRY.matches(it.name) }.groupBy { it.name.take(64) }
        for (file in files) {
            if (ENTRY.matches(file.name)) { used += file.length(); continue }
            if (TEMP.matches(file.name)) {
                val active = synchronized(state) { state.flights.containsKey(file.name.take(64)) }
                // Active temp bytes already belong to a reservation.
                // reserve runs before this flight creates its temp: same-key temps are crash leftovers.
                if ((!active || file.name.startsWith("$key.")) && !file.delete()) used += file.length()
            } else used += file.length()
        }
        val now = clock()
        synchronized(state) { state.pins.entries.removeAll { it.value <= now } }
        for ((candidate, entries) in groups.entries.sortedBy { group -> group.value.firstOrNull { it.extension == "asset" }?.lastModified() ?: 0L }) {
            if (used + bytes <= budget) break
            if (candidate == key) continue
            val eviction = Flight(true)
            val acquired = synchronized(state) {
                if (state.flights.containsKey(candidate) || (state.pins[candidate] ?: 0L) > now ||
                    entries.any { it.extension == "asset" && now - it.lastModified() < deliveryGraceMillis }) false
                else { state.flights[candidate] = eviction; true }
            }
            if (!acquired) continue
            try { for (entry in entries) { val size = entry.length(); if (entry.delete()) used -= size } }
            finally {
                synchronized(state) { state.flights.remove(candidate, eviction) }
                eviction.done.complete(false)
            }
        }
        if (used + bytes > budget) false else { state.reserved += bytes; true }
    }

    private data class Metadata(val mime: String, val size: Long, val hash: String)
    private class Flight(val maintenance: Boolean) { val done = CompletableFuture<Boolean>() }
    private class State {
        val flights = mutableMapOf<String, Flight>(); val pins = mutableMapOf<String, Long>()
        val maintenance = ReentrantLock(); var reserved = 0L
    }
    companion object {
        private const val METADATA_ALLOWANCE = 1024L
        private val ENTRY = Regex("[0-9a-f]{64}\\.(asset|meta)")
        private val TEMP = Regex("[0-9a-f]{64}\\.(part-|meta-part-)[0-9a-f-]{36}")
        private val states = ConcurrentHashMap<String, State>()
        internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
