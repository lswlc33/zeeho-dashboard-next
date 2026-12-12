package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Public remote vehicle art only. Call on IO / WebView background threads.
 * Every hit hashes and validates the complete file before returning it. Open/read the returned
 * File promptly: this File-only API cannot express a lifetime lease. LRU protects each delivery
 * for two minutes; an already-open Android file descriptor survives later unlinking. A consumer
 * retaining a path longer than that must call cached/file again before opening it.
 */
internal object CouiVehicleAssetCache {
    enum class Kind { Image, Model, Resource }

    private val stores = ConcurrentHashMap<String, VehicleAssetDiskCache>()

    private val downloads = ThreadPoolExecutor(4, 4, 30L, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(32),
        { work -> Thread(work, "vehicle-asset-download").apply { isDaemon = true } })
        .apply { allowCoreThreadTimeOut(true) }

    fun file(context: Context, rawUrl: String, kind: Kind, timeoutMillis: Long = 120_000L, identity: String = rawUrl): File? =
        withDeadline(timeoutMillis) { store(context).file(rawUrl, VehicleAssetKind.valueOf(kind.name), identity) }

    /** Includes queue time, DNS, headers and body. At most four fetches run at once. */
    internal fun withDeadline(timeoutMillis: Long, work: () -> File?): File? {
        if (timeoutMillis <= 0 || Thread.currentThread().isInterrupted) return null
        val future = FutureTask<File?> { work() }
        try { downloads.execute(future) } catch (_: RejectedExecutionException) { return null }
        return try { future.get(timeoutMillis, TimeUnit.MILLISECONDS) }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); null }
        catch (_: Exception) { null }
        finally { if (!future.isDone && future.cancel(true)) downloads.remove(future) }
    }

    /** Disk only; does not resolve DNS or download. Invalid entries are removed. */
    fun cached(context: Context, rawUrl: String, kind: Kind): File? = safely {
        store(context).cached(rawUrl, VehicleAssetKind.valueOf(kind.name))
    }

    /** Managed decoder rejection. Does not delete an in-flight generation. */
    fun invalidate(context: Context, rawUrl: String, kind: Kind, expectedFile: File? = null, identity: String = rawUrl): Boolean = try {
        store(context).invalidate(rawUrl, VehicleAssetKind.valueOf(kind.name), expectedFile, identity)
    } catch (_: Exception) { false }

    /** Persist already-downloaded preset GLB bytes so the 3D viewer loads immediately without re-downloading. */
    fun storePreset(context: Context, rawUrl: String, bytes: ByteArray): Boolean = try {
        if (rawUrl.isBlank() || bytes.size < 12) false
        else if (bytes[0] != 0x67.toByte() || bytes[1] != 0x6c.toByte() || bytes[2] != 0x54.toByte() || bytes[3] != 0x46.toByte()) false
        else {
            val dir = presetDir(context)
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, presetKey(rawUrl) + ".glb")
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            prunePresets(dir, maxFiles = 12)
            true
        }
    } catch (_: Exception) { false }

    /** Fast local hit for a previously downloaded preset GLB. */
    fun cachedPreset(context: Context, rawUrl: String): File? = safely {
        if (rawUrl.isBlank()) return@safely null
        val file = File(presetDir(context), presetKey(rawUrl) + ".glb")
        if (!file.isFile || file.length() < 12L) return@safely null
        val header = ByteArray(4)
        file.inputStream().use { if (it.read(header) != 4) return@safely null }
        if (header[0] != 0x67.toByte() || header[1] != 0x6c.toByte() || header[2] != 0x54.toByte() || header[3] != 0x46.toByte()) {
            file.delete(); return@safely null
        }
        file.setLastModified(System.currentTimeMillis())
        file
    }

    private fun presetDir(context: Context): File = File(context.applicationContext.filesDir, "vehicle-preset-cache")

    private fun presetKey(rawUrl: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(rawUrl.trim().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun prunePresets(dir: File, maxFiles: Int) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".glb") } ?: return
        if (files.size <= maxFiles) return
        files.sortedByDescending { it.lastModified() }.drop(maxFiles).forEach { runCatching { it.delete() } }
    }

    private fun store(context: Context): VehicleAssetDiskCache {
        val directory = File(context.filesDir, "vehicle-art-cache").canonicalFile
        return stores.getOrPut(directory.path) { VehicleAssetDiskCache(directory, VehicleAssetHttps::open) }
    }

    private inline fun safely(block: () -> File?): File? = try { block() } catch (_: Exception) { null }
}

/**
 * A small, deliberately strict HTTP/1.1 reader. Direct sockets avoid process-wide CookieHandler,
 * Authenticator and proxy credentials. DNS is resolved once; ALL answers must be public, and the
 * actual TCP connection uses that checked InetAddress. Normal platform trust, hostname checking
 * and SNI remain enabled. No redirects, cookies, authorization, URL logs or account headers.
 */
private object VehicleAssetHttps {
    fun open(rawUrl: String): VehicleAssetResponse {
        val target = VehicleAssetUrls.parse(rawUrl) ?: error("asset_url")
        val hostname = target.host.removePrefix("[").removeSuffix("]")
        val journal = NetworkHttp.start("vehicle_asset_cache", "GET")
        var socket: Socket? = null
        try {
            journal.executing()
            val addresses = InetAddress.getAllByName(hostname)
            require(addresses.isNotEmpty() && addresses.all(VehicleAssetUrls::isPublic)) { "asset_dns" }
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            // Mobile networks can advertise an unreachable IPv6 answer first. Prefer IPv4
            // while retaining the public-address check for every answer.
            val address = addresses.sortedBy { if (it.address.size == 4) 0 else 1 }.first()
            val tcp = Socket()
            socket = tcp
            tcp.connect(InetSocketAddress(address, 443), 7_000)
            tcp.soTimeout = 7_000
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(tcp, hostname, 443, true) as SSLSocket
            socket = tls
            tls.soTimeout = 7_000
            val parameters = tls.sslParameters
            parameters.endpointIdentificationAlgorithm = "HTTPS"
            if (!hostname.contains(':') && !hostname.all { it.isDigit() || it == '.' }) {
                parameters.serverNames = listOf(SNIHostName(hostname))
            }
            tls.sslParameters = parameters
            tls.startHandshake()
            val host = if (hostname.contains(':')) "[$hostname]" else hostname
            val requestTarget = target.rawPath.ifEmpty { "/" } + (target.rawQuery?.let { "?$it" } ?: "")
            journal.sent()
            val request = "GET $requestTarget HTTP/1.1\r\nHost: $host\r\nAccept: */*\r\nAccept-Encoding: identity\r\nConnection: close\r\n\r\n"
            tls.outputStream.write(request.toByteArray(Charsets.US_ASCII))
            tls.outputStream.flush()
            val input = BufferedInputStream(tls.inputStream, 32 * 1024)
            val headers = VehicleAssetHttpHeaders.read(input)
            journal.headers(headers.status)
            require(headers.status == 200) { "asset_status" } // Includes every 3xx: never followed.
            val body = VehicleAssetHttpBody(input, headers.length, headers.chunked)
            val owned = tls
            return VehicleAssetResponse(headers.mime, headers.length, body) {
                try { owned.close() } finally {
                    if (body.complete) journal.complete("", false, true) else journal.failed("asset_body")
                }
            }
        } catch (failure: Exception) {
            runCatching { socket?.close() }
            if (Thread.currentThread().isInterrupted) journal.cancelled() else journal.failed("asset_transport")
            throw failure
        }
    }
}

/** Internal framing seam is tested offline; it cannot replace the production URL/DNS/TLS checks. */
internal data class VehicleAssetHttpHeaders(val status: Int, val mime: String, val length: Long?, val chunked: Boolean) {
    companion object {
        fun read(input: InputStream): VehicleAssetHttpHeaders {
            val statusLine = line(input)
            require(Regex("HTTP/1\\.[01] [0-9]{3}(?: .*|)").matches(statusLine)) { "asset_http" }
            val status = statusLine.substring(9, 12).toInt()
            val fields = mutableMapOf<String, String>()
            var total = statusLine.length
            while (true) {
                val row = line(input)
                total += row.length + 2
                require(total <= 32 * 1024 && fields.size <= 100) { "asset_headers" }
                if (row.isEmpty()) break
                val colon = row.indexOf(':')
                require(colon > 0) { "asset_header" }
                val name = row.substring(0, colon).lowercase(Locale.ROOT)
                require(name.isNotEmpty() && name.all { it.isLetterOrDigit() || it in "!#$%&'*+-.^_|~" }) { "asset_header" }
                val value = row.substring(colon + 1).trim()
                require(value.all { it == '\t' || it.code in 32..126 }) { "asset_header" }
                // Reject ambiguous framing, MIME and encoding; irrelevant repeated headers are ignored.
                if (name in setOf("content-length", "transfer-encoding", "content-type", "content-encoding")) {
                    require(fields.put(name, value) == null) { "asset_duplicate_header" }
                } else if (name !in fields) fields[name] = value
            }
            val lengthText = fields["content-length"]
            val length = lengthText?.let {
                require(it.isNotEmpty() && it.all(Char::isDigit)) { "asset_length" }
                it.toLong().also { value -> require(value > 0 && value <= VehicleAssetKind.Model.limit) { "asset_length" } }
            }
            val transfer = fields["transfer-encoding"]?.lowercase(Locale.ROOT)
            require(transfer == null || transfer == "chunked") { "asset_transfer" }
            require(transfer == null || length == null) { "asset_framing" }
            require(length != null || transfer == "chunked") { "asset_unframed" }
            require(fields["content-encoding"]?.lowercase(Locale.ROOT).let { it == null || it == "identity" }) { "asset_encoding" }
            val mime = fields["content-type"]?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            require(mime.isNotEmpty() && mime.length <= 128) { "asset_mime" }
            return VehicleAssetHttpHeaders(status, mime, length, transfer == "chunked")
        }

        internal fun line(input: InputStream): String {
            val result = StringBuilder()
            while (result.length <= 8192) {
                val next = input.read()
                require(next >= 0) { "asset_truncated_header" }
                if (next == 13) { require(input.read() == 10) { "asset_crlf" }; return result.toString() }
                require(next == 9 || next in 32..126) { "asset_header_char" }
                result.append(next.toChar())
            }
            error("asset_header_limit")
        }
    }
}

internal class VehicleAssetHttpBody(
    private val input: InputStream,
    length: Long?,
    private val chunked: Boolean,
) : InputStream() {
    private var remaining = length ?: 0L
    private var needChunk = chunked
    private var needCrlf = false
    var complete = false
        private set

    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 255
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
        if (length == 0) return 0
        if (complete) return -1
        if (chunked && remaining == 0L && needChunk) {
            if (needCrlf) require(input.read() == 13 && input.read() == 10) { "asset_chunk_crlf" }
            val line = VehicleAssetHttpHeaders.line(input)
            val size = line.substringBefore(';')
            require(size.length in 1..8 && size.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) { "asset_chunk" }
            remaining = size.toLong(16)
            require(remaining <= VehicleAssetKind.Model.limit) { "asset_chunk_limit" }
            if (remaining == 0L) {
                var trailerBytes = 0
                while (true) {
                    val trailer = VehicleAssetHttpHeaders.line(input)
                    trailerBytes += trailer.length + 2
                    require(trailerBytes <= 8192) { "asset_trailer" }
                    if (trailer.isEmpty()) break
                    require(trailer.indexOf(':') > 0 && !trailer.startsWith(' ') && !trailer.startsWith('\t')) { "asset_trailer" }
                }
                complete = true
                return -1
            }
            needCrlf = true
        }
        if (!chunked && remaining == 0L) { complete = true; return -1 }
        val read = input.read(bytes, offset, minOf(length.toLong(), remaining).toInt())
        require(read > 0) { "asset_truncated_body" }
        remaining -= read
        return read
    }
}
