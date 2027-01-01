@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.lswlc33.zeehocoui.platform

import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import platform.Foundation.*
import platform.posix.*

internal data class IosMeterEndpoint(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val transport: String,
)

internal data class IosMeterTcpReply(
    val ok: Boolean,
    val text: String = "",
    val error: String = "",
)

internal class IosMeterOtaTransfer(
    val checkCurrent: () -> Unit,
    private val onProgress: suspend (Int) -> Unit,
) {
    var result = ""
    private var lastPercent = 0

    suspend fun progress(sent: Long, total: Long) {
        val percent = (sent * 100L / total).toInt()
        if (percent == lastPercent) return
        lastPercent = percent
        onProgress(percent)
    }
}

/**
 * iOS local-network P2P / Wi-Fi Direct equivalent client for Zeeho instruments.
 * Because iOS does not expose Android's WifiP2pManager API, this client connects over the
 * vehicle's local Wi-Fi hotspot / LAN (default 192.168.0.1 / 192.168.49.1) using non-blocking
 * POSIX TCP sockets compatible with MeterOtaWire (TCP 10950) and instrument control endpoints.
 */
internal object IosMeterNetworkClient {
    const val DEFAULT_OTA_PORT = 10950
    const val DEFAULT_PXC_PORT = 10930
    private val CANDIDATE_HOSTS = listOf("192.168.0.1", "192.168.49.1", "192.168.1.1")

    internal fun openConnectedSocketInternal(host: String, port: Int, timeoutMs: Int, ota: IosMeterOtaTransfer? = null): Int? =
        openConnectedSocket(host, port, timeoutMs, ota = ota)

    internal fun openWallpaperSocket(phone: String, transfer: IosMeterOtaTransfer): Int? =
        openConnectedSocket("192.168.0.1", 10950, 7_000, local = phone, ota = transfer)

    internal fun writeAllInternal(fd: Int, bytes: ByteArray, timeoutMs: Int, ota: IosMeterOtaTransfer? = null,
                                 startsTransfer: Boolean = false): Boolean =
        writeAll(fd, bytes, timeoutMs, ota, startsTransfer)

    internal fun closeInternal(fd: Int) { close(fd) }

    internal fun readExactInternal(fd: Int, count: Int, timeoutMs: Int, ota: IosMeterOtaTransfer): ByteArray? {
        if (count <= 0) return ByteArray(0)
        val out = ByteArray(count)
        var offset = 0
        val deadline = NSDate().timeIntervalSince1970 * 1000.0 + timeoutMs.coerceAtLeast(100)
        while (offset < count) {
            val remainingMs = (deadline - NSDate().timeIntervalSince1970 * 1000.0).toInt()
            if (remainingMs <= 0) return null
            val chunk = readAvailable(fd, remainingMs, count - offset, ota)
            if (chunk.isEmpty()) return null
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }

    internal fun readHttpBodyInternal(fd: Int, timeoutMs: Int, max: Int): String? {
        val buffer = StringBuilder()
        val deadline = NSDate().timeIntervalSince1970 * 1000.0 + timeoutMs.coerceAtLeast(200)
        while (NSDate().timeIntervalSince1970 * 1000.0 < deadline && buffer.length <= max + 1024) {
            val chunk = readAvailable(fd, 80, maxBytes = 512)
            if (chunk.isEmpty()) break
            buffer.append(chunk.decodeToString())
        }
        val text = buffer.toString()
        val marker = "\r\n\r\n"
        val end = text.indexOf(marker)
        if (end < 0 || !text.startsWith("HTTP/1.1 200 OK")) return null
        return text.substring(end + marker.length).take(max)
    }

    suspend fun discoverMeters(): List<IosMeterEndpoint> = withContext(Dispatchers.IO) {
        val found = mutableListOf<IosMeterEndpoint>()
        for (host in CANDIDATE_HOSTS) {
            if (probeTcpPort(host, DEFAULT_OTA_PORT, timeoutMs = 450)) {
                found.add(
                    IosMeterEndpoint(
                        id = "$host:$DEFAULT_OTA_PORT",
                        name = "Zeeho Meter ($host)",
                        host = host,
                        port = DEFAULT_OTA_PORT,
                        transport = "wifi_lan",
                    )
                )
            } else if (probeTcpPort(host, DEFAULT_PXC_PORT, timeoutMs = 350)) {
                found.add(
                    IosMeterEndpoint(
                        id = "$host:$DEFAULT_PXC_PORT",
                        name = "Zeeho Instrument ($host)",
                        host = host,
                        port = DEFAULT_PXC_PORT,
                        transport = "wifi_lan",
                    )
                )
            }
        }
        found
    }

    suspend fun exchangeText(
        host: String,
        port: Int = DEFAULT_OTA_PORT,
        command: String,
        timeoutMs: Int = 3_000,
    ): IosMeterTcpReply = withContext(Dispatchers.IO) {
        val fd = openConnectedSocket(host, port, timeoutMs)
            ?: return@withContext IosMeterTcpReply(ok = false, error = "CONNECT_FAILED")
        try {
            val payload = (if (command.endsWith("\n")) command else "$command\n").encodeToByteArray()
            if (!writeAll(fd, payload, timeoutMs)) {
                return@withContext IosMeterTcpReply(ok = false, error = "WRITE_FAILED")
            }
            val reply = readAvailable(fd, timeoutMs, maxBytes = 8192)
            IosMeterTcpReply(ok = true, text = reply.decodeToString().trim())
        } finally {
            close(fd)
        }
    }

    suspend fun sendBinary(
        host: String,
        port: Int = DEFAULT_OTA_PORT,
        headerLine: String?,
        data: ByteArray,
        timeoutMs: Int = 15_000,
        ota: IosMeterOtaTransfer? = null,
    ): IosMeterTcpReply = sendBinaryChunks(host, port, headerLine, data.size.toLong(), timeoutMs, ota) { offset, count ->
        data.copyOfRange(offset.toInt(), offset.toInt() + count)
    }

    suspend fun sendFirmware(
        host: String, port: Int, headerLine: String, file: FirmwareFile, ota: IosMeterOtaTransfer,
    ): IosMeterTcpReply = withContext(Dispatchers.IO) {
        val stream = fopen(file.path, "rb") ?: return@withContext IosMeterTcpReply(false, error = "FILE_READ_FAILED")
        try {
            sendBinaryChunks(host, port, headerLine, file.bytes, 15_000, ota) { _, count ->
                val bytes = ByteArray(count)
                val read = bytes.usePinned { fread(it.addressOf(0), 1uL, count.convert(), stream) }
                bytes.takeIf { read == count.toULong() }
            }
        } finally { fclose(stream) }
    }

    private suspend fun sendBinaryChunks(
        host: String, port: Int, headerLine: String?, total: Long, timeoutMs: Int,
        ota: IosMeterOtaTransfer?, read: (Long, Int) -> ByteArray?,
    ): IosMeterTcpReply = withContext(Dispatchers.IO) {
        val fd = openConnectedSocket(host, port, timeoutMs.coerceAtMost(5_000), ota = ota)
            ?: return@withContext IosMeterTcpReply(false, error = "CONNECT_FAILED")
        try {
            ensureActive()
            if (!headerLine.isNullOrBlank()) {
                val header = (if (headerLine.endsWith("\n")) headerLine else "$headerLine\n").encodeToByteArray()
                if (!writeAll(fd, header, 3_000, ota, startsTransfer = true)) return@withContext IosMeterTcpReply(false, error = "HEADER_WRITE_FAILED")
            }
            var offset = 0L
            while (offset < total) {
                ensureActive()
                val count = minOf(8192L, total - offset).toInt()
                val chunk = read(offset, count) ?: return@withContext IosMeterTcpReply(false, error = "FILE_READ_FAILED")
                if (!writeAll(fd, chunk, timeoutMs, ota)) return@withContext IosMeterTcpReply(false, error = "DATA_WRITE_FAILED")
                offset += count
                ota?.progress(offset, total)
            }
            val reply = readAvailable(fd, 3_000, maxBytes = 4096, ota = ota)
            // The offline OTA protocol has no verified transfer confirmation; raw bytes are not an ACK.
            if (ota != null) return@withContext IosMeterTcpReply(false, error = "OUTCOME_UNKNOWN")
            IosMeterTcpReply(ok = true, text = reply.decodeToString().trim())
        } finally {
            close(fd)
        }
    }

    suspend fun probeCastStatus(host: String, displayMode: String, timeoutMs: Int = 2_000): Boolean = withContext(Dispatchers.IO) {
        val fd = openConnectedSocket(host, DEFAULT_PXC_PORT, timeoutMs) ?: return@withContext false
        try {
            val requestedMode = if (displayMode == "fullscreen") "fullscreen" else "original"
            val body = ("{\"phoneType\":\"Android\",\"packageName\":\"io.github.lswlc33.zeehocoui\",\"displayMode\":\"" +
                requestedMode + "\"}").encodeToByteArray()
            val length = 16 + body.size
            val frame = ByteArray(length)
            putI32Le(frame, 0, 0x70000010)
            putI32Le(frame, 4, length)
            putI32Le(frame, 8, length xor 0x70000010)
            putI32Le(frame, 12, 0)
            body.copyInto(frame, 16)
            if (!writeAll(fd, frame, timeoutMs)) return@withContext false
            var received = readAvailable(fd, timeoutMs, maxBytes = 4096)
            if (received.size < 16) return@withContext false
            val declared = readI32Le(received, 4)
            while (received.size < declared && received.size < 65536) {
                val more = readAvailable(fd, timeoutMs, maxBytes = 4096)
                if (more.isEmpty()) break
                received += more
            }
            if (readI32Le(received, 0) != 0x70000011) return@withContext false
            val end = declared.coerceIn(16, received.size)
            val reply = received.copyOfRange(16, end).decodeToString()
            if (!Regex("\"status\"\\s*:\\s*true").containsMatchIn(reply)) return@withContext false
            val receiptMode = Regex("\"displayMode\"\\s*:\\s*\"([^\"]*)\"").find(reply)?.groupValues?.get(1)
            requestedMode == "fullscreen" && receiptMode == "fullscreen" ||
                requestedMode == "original" && (receiptMode == null || receiptMode == "original")
        } finally {
            close(fd)
        }
    }

    private fun putI32Le(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun readI32Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun probeTcpPort(host: String, port: Int, timeoutMs: Int): Boolean {
        val fd = openConnectedSocket(host, port, timeoutMs) ?: return false
        close(fd)
        return true
    }

    fun openMeterApps(host: String, phone: String, delegate: IosMeterAppsDelegate, validate: () -> Unit): MeterAppConnection {
        val fd = checkNotNull(openConnectedSocket(host, HKTP_PORT, 3_000, phone))
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        return object : MeterAppConnection {
            override fun readExactly(count: Int): ByteArray {
                val result = ByteArray(count)
                var offset = 0
                while (offset < count) {
                    validate()
                    check(started.elapsedNow().inWholeSeconds < 45)
                    val chunk = readAvailable(fd, 10_000, count - offset)
                    check(chunk.isNotEmpty())
                    chunk.copyInto(result, offset)
                    offset += chunk.size
                }
                return result
            }
            override fun write(frame: ByteArray) {
                validate()
                check(started.elapsedNow().inWholeSeconds < 45 && writeAll(fd, frame, 10_000))
            }
            override fun sign(seed: ByteArray, challenge: ByteArray): ByteArray =
                checkNotNull(delegate.sign(seed.iosData(), challenge.iosData())).iosBytes(64)
            override fun close() { platform.posix.close(fd) }
        }
    }

    private fun ready(fd: Int, events: Int, timeoutMs: Int, ota: IosMeterOtaTransfer?): Boolean = memScoped {
        val pfd = alloc<pollfd>()
        pfd.fd = fd
        pfd.events = events.convert()
        if (ota == null) return poll(pfd.ptr, 1u, timeoutMs) > 0
        // Keep the original deadline, but never wait the full VERIFY timeout after cancellation.
        val start = kotlin.time.TimeSource.Monotonic.markNow()
        var remaining = timeoutMs
        while (remaining > 0) {
            ota.checkCurrent()
            val rc = poll(pfd.ptr, 1u, minOf(remaining, 200))
            ota.checkCurrent()
            if (rc != 0) return rc > 0
            remaining = timeoutMs - start.elapsedNow().inWholeMilliseconds.toInt()
        }
        false
    }

    private fun openConnectedSocket(host: String, port: Int, timeoutMs: Int, local: String? = null,
                                    ota: IosMeterOtaTransfer? = null): Int? = memScoped {
        ota?.checkCurrent?.invoke()
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        if (fd < 0) return null
        val flags = fcntl(fd, F_GETFL, 0)
        val nonBlocking = flags >= 0 && fcntl(fd, F_SETFL, flags or O_NONBLOCK) == 0
        if (ota != null && !nonBlocking) {
            close(fd)
            return null
        }

        val addr = alloc<sockaddr_in>()
        memset(addr.ptr, 0, sizeOf<sockaddr_in>().convert())
        addr.sin_family = AF_INET.convert()
        if (local != null || ota != null) {
            val enabled = alloc<IntVar>().apply { value = 1 }
            if (setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, enabled.ptr, sizeOf<IntVar>().convert()) != 0) {
                close(fd)
                return null
            }
        }
        if (local != null) {
            addr.sin_addr.s_addr = checkNotNull(parseIpv4NetworkOrder(local))
            if (bind(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) != 0) {
                close(fd)
                return null
            }
        }
        addr.sin_port = htons(port.toUShort())
        val ipv4 = parseIpv4NetworkOrder(host)
        if (ipv4 == null) {
            close(fd)
            return null
        }
        addr.sin_addr.s_addr = ipv4

        val rc = connect(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert())
        if (rc == 0) return fd
        if (errno != EINPROGRESS) {
            close(fd)
            return null
        }

        val connected = try {
            ready(fd, POLLOUT, timeoutMs, ota)
        } catch (failure: Exception) {
            close(fd)
            throw failure
        }
        if (!connected) {
            close(fd)
            return null
        }
        val soErr = alloc<IntVar>()
        val errLen = alloc<socklen_tVar>()
        errLen.value = sizeOf<IntVar>().convert()
        if (getsockopt(fd, SOL_SOCKET, SO_ERROR, soErr.ptr, errLen.ptr) != 0 || soErr.value != 0) {
            close(fd)
            return null
        }
        fd
    }

    private fun writeAll(fd: Int, bytes: ByteArray, timeoutMs: Int, ota: IosMeterOtaTransfer? = null,
                         startsTransfer: Boolean = false): Boolean {
        var sent = 0
        bytes.usePinned { pinned ->
            while (sent < bytes.size) {
                if (!ready(fd, POLLOUT, timeoutMs, ota)) return false
                val n = send(fd, pinned.addressOf(sent), (bytes.size - sent).convert(), 0)
                if (n <= 0) return false
                if (startsTransfer && sent == 0) ota?.result = "outcome_unknown"
                sent += n.toInt()
            }
        }
        return true
    }

    private fun readAvailable(fd: Int, timeoutMs: Int, maxBytes: Int, ota: IosMeterOtaTransfer? = null): ByteArray {
        if (!ready(fd, POLLIN, timeoutMs, ota)) return ByteArray(0)
        val buf = ByteArray(maxBytes)
        val n = buf.usePinned { pinned ->
            recv(fd, pinned.addressOf(0), maxBytes.convert(), 0)
        }
        return if (n <= 0) ByteArray(0) else buf.copyOf(n.toInt())
    }

    private fun parseIpv4NetworkOrder(host: String): UInt? {
        val parts = host.trim().split('.')
        if (parts.size != 4) return null
        val octets = parts.map { it.toIntOrNull()?.takeIf { v -> v in 0..255 } ?: return null }
        return (octets[0] or (octets[1] shl 8) or (octets[2] shl 16) or (octets[3] shl 24)).toUInt()
    }

    private fun htons(v: UShort): UShort {
        val x = v.toInt()
        return (((x and 0xFF) shl 8) or ((x ushr 8) and 0xFF)).toUShort()
    }
}
