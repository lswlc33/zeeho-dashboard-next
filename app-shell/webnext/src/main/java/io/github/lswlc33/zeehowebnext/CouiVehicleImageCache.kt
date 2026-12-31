package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.LinkedHashMap

/**
 * Shared remote/local decodes and hero framing. Returned bitmaps belong to this cache: callers
 * must not recycle them. Eviction only drops references because a visible page may still use one.
 */
internal object HomeVehicleImageCache {
    private const val MAX_IMAGE_BYTES = 3L * 1024 * 1024
    private const val MAX_LOCAL_BYTES = 8L * 1024 * 1024
    private const val MAX_DIMENSION = 8_192
    private const val MAX_PIXELS = 40_000_000L
    private const val MAX_LONG_EDGE = 1_280
    private const val MEMORY_BYTES = 24L * 1024 * 1024
    private const val MEMORY_ENTRIES = 128
    private const val FAILURE_COOLDOWN_MS = 1_500L
    internal const val AVATAR_MAX_AGE_MS = 15 * 60 * 1_000L

    private val memoryLock = Any()
    private val memory = LinkedHashMap<CacheKey, Cached>(16, 0.75f, true)
    private var memoryBytes = 0L
    private val flightLock = Any()
    private val flights = mutableMapOf<CacheKey, Flight>()
    private val failureLock = Any()
    private val failures = LinkedHashMap<String, Long>(16, 0.75f, true)

    fun peek(url: String, identity: String = url): Bitmap? = remembered(RemoteKey(identity))

    fun peekAvatar(url: String): Bitmap? = remembered(RemoteKey(url, avatar = true), AVATAR_MAX_AGE_MS)

    suspend fun loadAvatar(context: Context, raw: String): Bitmap? = loadRemoteImage(context, raw, raw, avatar = true)

    suspend fun load(context: Context, raw: String, identity: String = raw): Bitmap? =
        loadRemoteImage(context, raw, identity, avatar = false)

    private suspend fun loadRemoteImage(context: Context, raw: String, identity: String, avatar: Boolean): Bitmap? {
        if (raw.isBlank()) return null
        val key = RemoteKey(identity, avatar)
        val maxAge = if (avatar) AVATAR_MAX_AGE_MS else Long.MAX_VALUE
        remembered(key, maxAge)?.let { return it }
        return withContext(Dispatchers.IO) {
            withKey(key) {
                remembered(key, maxAge)?.let { return@withKey it }
                if (failureCooling(raw)) return@withKey null
                try {
                    // 通用磁盘 mtime 是 LRU 访问时间，不能当作头像内容年龄。
                    // 冷启动/头像内存过期才重新取图；仅由缓存所有者失效，不改共享缓存策略。
                    if (avatar && !CouiVehicleAssetCache.invalidate(
                            context.applicationContext, raw, CouiVehicleAssetCache.Kind.Image, null,
                        )) return@withKey null
                    currentCoroutineContext().ensureActive()
                    val bitmap = loadRemote(context.applicationContext, raw, identity)
                    currentCoroutineContext().ensureActive()
                    if (bitmap != null) {
                        remember(key, bitmap)
                        synchronized(failureLock) { failures.remove(raw) }
                    } else recordFailure(raw)
                    bitmap
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A transport/decoder exception arriving after cancellation is cancellation,
                    // not a failure. In particular it must not cool down the next page's request.
                    currentCoroutineContext().ensureActive()
                    recordFailure(raw)
                    null
                }
            }
        }
    }

    fun peekLocal(file: File): Bitmap? = LocalKey.of(file)?.let(::remembered)

    suspend fun local(file: File): Bitmap? = withContext(Dispatchers.IO) {
        val key = LocalKey.of(file) ?: return@withContext null
        withKey(key) {
            remembered(key)?.let { return@withKey it }
            val bitmap = decodeFile(file, MAX_LOCAL_BYTES)
            currentCoroutineContext().ensureActive()
            // An overwrite during decode must never publish under the previous file stamp.
            if (key != LocalKey.of(file)) return@withKey null
            bitmap?.also { remember(key, it) }
        }
    }

    fun peekHero(bitmap: Bitmap): Bitmap? {
        if (bitmap.isRecycled) return null
        if (!bitmap.hasAlpha()) return bitmap
        return remembered(HeroKey(bitmap))
    }

    /** Alpha scanning completes off the UI thread before the first framed image is displayed. */
    suspend fun hero(bitmap: Bitmap): Bitmap {
        if (bitmap.isRecycled || !bitmap.hasAlpha()) return bitmap
        val key = HeroKey(bitmap)
        remembered(key)?.let { return it }
        return withContext(Dispatchers.Default) {
            withKey(key) {
                remembered(key)?.let { return@withKey it }
                if (!key.valid()) return@withKey bitmap
                val trimmed = try {
                    trimHero(bitmap)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { bitmap }
                currentCoroutineContext().ensureActive()
                if (key.valid()) remember(key, trimmed)
                trimmed
            }
        }
    }

    private suspend fun loadRemote(context: Context, raw: String, identity: String): Bitmap? {
        // file() checks disk before downloading. No global image lock spans this synchronous IO.
        repeat(2) {
            currentCoroutineContext().ensureActive()
            val file = runInterruptible(Dispatchers.IO) {
                CouiVehicleAssetCache.file(context, raw, CouiVehicleAssetCache.Kind.Image, identity = identity)
            } ?: return null
            currentCoroutineContext().ensureActive()
            decodeFile(file, MAX_IMAGE_BYTES)?.let { return it }
            currentCoroutineContext().ensureActive()
            // Only the owning file cache may unlink a managed generation. Retry once after a
            // complete file is rejected by Android's decoder; never spin on a broken endpoint.
            if (!CouiVehicleAssetCache.invalidate(context, raw, CouiVehicleAssetCache.Kind.Image, file, identity)) return null
        }
        return null
    }

    private fun decodeFile(file: File, limit: Long): Bitmap? = try {
        if (!file.isFile || file.length() !in 1..limit) null else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (validDimensions(bounds.outWidth, bounds.outHeight)) {
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeFile(file.absolutePath, options) ?: decodeWebp(file)
            } else if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                // Some platform decoders do not even expose WebP bounds. ImageDecoder must
                // validate its own header before allocating pixels in this fallback as well.
                decodeWebp(file)
            } else null
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    private fun decodeWebp(file: File): Bitmap? {
        if (Build.VERSION.SDK_INT < 28) return null
        return try {
            android.graphics.ImageDecoder.decodeBitmap(
                android.graphics.ImageDecoder.createSource(file),
            ) { decoder, info, _ ->
                require(validDimensions(info.size.width, info.size.height))
                decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(sampleFor(info.size.width, info.size.height))
                decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    private fun validDimensions(width: Int, height: Int): Boolean =
        width in 1..MAX_DIMENSION && height in 1..MAX_DIMENSION && width.toLong() * height <= MAX_PIXELS

    private fun sampleFor(width: Int, height: Int): Int {
        var sample = 1
        // Round upward: an odd 2561px side decoded at sample=2 would still be 1281px.
        while ((maxOf(width, height) + sample - 1) / sample > MAX_LONG_EDGE) sample *= 2
        return sample
    }

    private suspend fun trimHero(bitmap: Bitmap): Bitmap {
        val readable = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return bitmap
        } else bitmap
        val width = readable.width
        val height = readable.height
        val row = IntArray(width)
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) {
            currentCoroutineContext().ensureActive()
            readable.getPixels(row, 0, width, 0, y, width, 1)
            for (x in row.indices) {
                if (row[x] ushr 24 < 24) continue
                left = minOf(left, x)
                right = maxOf(right, x)
                top = minOf(top, y)
                bottom = y
            }
        }
        if (right < left || bottom < top) return bitmap
        val rim = (maxOf(width, height) / 100).coerceAtLeast(1)
        left = (left - rim).coerceAtLeast(0)
        top = (top - rim).coerceAtLeast(0)
        right = (right + rim + 1).coerceAtMost(width)
        bottom = (bottom + rim + 1).coerceAtMost(height)
        if (left == 0 && top == 0 && right == width && bottom == height) return bitmap
        return Bitmap.createBitmap(readable, left, top, right - left, bottom - top)
    }

    private suspend fun <T> withKey(key: CacheKey, block: suspend () -> T): T {
        // This monitor only counts users. Each key's own Mutex covers decode/network/alpha work.
        val flight = synchronized(flightLock) {
            flights.getOrPut(key) { Flight() }.also { it.users++ }
        }
        try {
            return flight.mutex.withLock { block() }
        } finally {
            synchronized(flightLock) {
                flight.users--
                if (flight.users == 0 && flights[key] === flight) flights.remove(key)
            }
        }
    }

    private fun remembered(key: CacheKey, maxAgeMs: Long = Long.MAX_VALUE): Bitmap? = synchronized(memoryLock) {
        val entry = memory[key] ?: return@synchronized null
        if (entry.bitmap.isRecycled || key is HeroKey && !key.valid() ||
            SystemClock.elapsedRealtime() - entry.loadedAt >= maxAgeMs) {
            memory.remove(key)
            memoryBytes -= entry.bytes
            null
        } else entry.bitmap
    }

    private fun remember(key: CacheKey, bitmap: Bitmap) = synchronized(memoryLock) {
        if (bitmap.isRecycled || key is HeroKey && !key.valid()) return@synchronized
        // Hero keys strongly hold their source to avoid identity-hash collisions. Count both
        // source and cropped allocation, so tiny crops cannot keep unlimited large originals.
        val bytes = bitmapBytes(bitmap) + if (key is HeroKey && key.source !== bitmap) bitmapBytes(key.source) else 0L
        if (bytes > MEMORY_BYTES) return@synchronized
        memory.remove(key)?.let { memoryBytes -= it.bytes }
        memory[key] = Cached(bitmap, bytes, SystemClock.elapsedRealtime())
        memoryBytes += bytes
        val iterator = memory.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.bitmap.isRecycled || entry.key is HeroKey && !(entry.key as HeroKey).valid() ||
                memoryBytes > MEMORY_BYTES || memory.size > MEMORY_ENTRIES) {
                memoryBytes -= entry.value.bytes
                iterator.remove()
            }
        }
    }

    private fun bitmapBytes(bitmap: Bitmap): Long = maxOf(1L, bitmap.allocationByteCount.toLong())

    private fun failureCooling(raw: String): Boolean = synchronized(failureLock) {
        val at = failures[raw] ?: return@synchronized false
        val cooling = SystemClock.elapsedRealtime() - at < FAILURE_COOLDOWN_MS
        if (!cooling) failures.remove(raw)
        cooling
    }

    private fun recordFailure(raw: String) = synchronized(failureLock) {
        failures[raw] = SystemClock.elapsedRealtime()
        while (failures.size > 64) failures.remove(failures.entries.first().key)
    }

    private sealed interface CacheKey
    private data class RemoteKey(val url: String, val avatar: Boolean = false) : CacheKey
    private data class LocalKey(val path: String, val modified: Long, val size: Long) : CacheKey {
        companion object {
            fun of(file: File): LocalKey? = try {
                file.takeIf { it.isFile }?.let { LocalKey(it.absolutePath, it.lastModified(), it.length()) }
            } catch (_: Exception) { null }
        }
    }
    private class HeroKey(val source: Bitmap) : CacheKey {
        private val generation = source.generationId
        fun valid(): Boolean = !source.isRecycled && source.generationId == generation
        override fun equals(other: Any?): Boolean = other is HeroKey && source === other.source && generation == other.generation
        override fun hashCode(): Int = 31 * System.identityHashCode(source) + generation
    }
    private class Flight(val mutex: Mutex = Mutex(), var users: Int = 0)
    private data class Cached(val bitmap: Bitmap, val bytes: Long, val loadedAt: Long)
}
