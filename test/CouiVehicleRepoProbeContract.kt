package io.github.lswlc33.zeehowebnext

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler

/** Exercises production reachable() with synthetic responses; no network, account, or renderer. */
private data class ProbeReply(
    val bytes: ByteArray,
    val status: Int = 200,
    val length: Long = bytes.size.toLong(),
    val chunk: Int = Int.MAX_VALUE,
    val emptyFirstRead: Boolean = false,
    val failRead: Boolean = false,
)

private class ProbeStream(private val reply: ProbeReply) : InputStream() {
    var served = 0
        private set
    var closed = false
        private set
    private var empty = reply.emptyFirstRead

    override fun read(): Int {
        if (reply.failRead) throw IOException("synthetic read failure")
        if (served >= reply.bytes.size) return -1
        return reply.bytes[served++].toInt() and 0xff
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (reply.failRead) throw IOException("synthetic read failure")
        if (empty) { empty = false; return 0 }
        if (served >= reply.bytes.size) return -1
        val count = minOf(length, reply.chunk, reply.bytes.size - served)
        reply.bytes.copyInto(target, offset, served, served + count)
        served += count
        return count
    }

    override fun close() { closed = true }
}

private class ProbeConnection(url: URL, private val reply: ProbeReply) : HttpURLConnection(url) {
    val stream = ProbeStream(reply)
    var opened = false
        private set
    var disconnected = false
        private set
    override fun getResponseCode(): Int = reply.status
    override fun getContentLengthLong(): Long = reply.length
    override fun getInputStream(): InputStream { opened = true; return stream }
    override fun connect() = Unit
    override fun usingProxy(): Boolean = false
    override fun disconnect() { disconnected = true }
}

private fun bytes(vararg value: Int): ByteArray = ByteArray(value.size) { value[it].toByte() }

fun main() {
    val replies = mutableMapOf<String, ProbeReply>()
    var last: ProbeConnection? = null
    var checks = 0
    URL.setURLStreamHandlerFactory { protocol ->
        if (protocol != "coui-probe") null else object : URLStreamHandler() {
            override fun openConnection(url: URL): URLConnection =
                ProbeConnection(url, replies.getValue(url.path)).also { last = it }
        }
    }

    fun verify(label: String, reply: ProbeReply, channel3d: Boolean, expected: Boolean): ProbeConnection {
        val path = "/" + (++checks)
        replies[path] = reply
        val actual = CouiVehicleRepo.reachable("coui-probe://synthetic" + path, channel3d)
        val connection = checkNotNull(last)
        check(actual == expected) { label + ": expected " + expected + ", got " + actual }
        check(connection.disconnected) { label + ": connection leaked" }
        check(!connection.opened || connection.stream.closed) { label + ": input leaked" }
        check(connection.stream.served <= 12) { label + ": probe downloaded beyond its prefix" }
        replies.remove(path)
        return connection
    }

    // These are synthetic valid format prefixes, not full image-decoder fixtures.
    // Header acceptance deliberately does not claim a complete image or renderable model.
    val png = bytes(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + ByteArray(24)
    val jpeg = bytes(0xff, 0xd8, 0xff, 0xe0, 0, 16, 0x4a, 0x46, 0x49, 0x46, 0, 1) + ByteArray(20)
    val webp = bytes(0x52, 0x49, 0x46, 0x46, 24, 0, 0, 0, 0x57, 0x45, 0x42, 0x50) + ByteArray(20)
    val glb = bytes(0x67, 0x6c, 0x54, 0x46, 2, 0, 0, 0, 32, 0, 0, 0) + ByteArray(20)
    val assets = listOf("PNG" to png, "JPEG" to jpeg, "WebP" to webp, "GLB v2" to glb)

    for ((name, asset) in assets) {
        val model = name == "GLB v2"
        verify(name, ProbeReply(asset), model, true)
        verify(name + " 206", ProbeReply(asset, status = 206), model, true)
        verify(name + " wrong channel", ProbeReply(asset), !model, false)
        verify(name + " unknown length", ProbeReply(asset, length = -1), model, true)
        for (chunk in listOf(1, 2, 3, 7, 12)) {
            verify(name + " split " + chunk, ProbeReply(asset, chunk = chunk), model, true)
        }
        verify(name + " empty read", ProbeReply(asset, chunk = 2, emptyFirstRead = true), model, true)
        for (length in 0 until 12) {
            verify(name + " truncated " + length, ProbeReply(asset.copyOf(length)), model, false)
        }
        verify(name + " read exception", ProbeReply(asset, failRead = true), model, false)
    }

    fun corrupt(label: String, original: ByteArray, offsets: List<Int>, model: Boolean) {
        for (offset in offsets) {
            val altered = original.copyOf()
            altered[offset] = (altered[offset].toInt() xor 1).toByte()
            verify(label + " corrupt byte " + offset, ProbeReply(altered), model, false)
        }
    }
    corrupt("PNG", png, (0..7).toList(), false)
    corrupt("JPEG", jpeg, (0..2).toList(), false)
    corrupt("WebP", webp, listOf(0, 1, 2, 3, 8, 9, 10, 11), false)
    corrupt("GLB", glb, (0..7).toList(), true)
    // Repository presets have always used GLB; official .gltf URLs resolve outside reachable().
    verify("JSON glTF keeps existing repository boundary",
        ProbeReply("{\"asset\":{\"version\":\"2.0\"}}".toByteArray()), true, false)
    val version1 = glb.copyOf().also { it[4] = 1 }
    verify("GLB version 1", ProbeReply(version1), true, false)
    val oldWebpFalsePositive = ByteArray(32).also { it[0] = 0x52; it[8] = 0x57 }
    verify("R/W without RIFF/WEBP", ProbeReply(oldWebpFalsePositive), false, false)
    for (model in listOf(false, true)) {
        verify("HTML response", ProbeReply("<!doctype html><html>not an asset</html>".toByteArray()), model, false)
        verify("zero response", ProbeReply(ByteArray(32)), model, false)
        for (status in listOf(204, 404, 503)) {
            val rejected = verify("HTTP " + status, ProbeReply(if (model) glb else png, status = status), model, false)
            check(!rejected.opened) { "Rejected status must not read a body" }
        }
        val limit = (if (model) 20L else 8L) * 1024 * 1024
        val asset = if (model) glb else png
        verify("size at cap", ProbeReply(asset, length = limit), model, true)
        val oversized = verify("size above cap", ProbeReply(asset, length = limit + 1), model, false)
        check(!oversized.opened) { "Oversized response must not read a body" }
    }
    println("Vehicle repository probe: " + checks + " production reachable() cases passed.")
    println("Synthetic HTTP/stream boundaries only; no image decoding, WebView, device, or live vehicle validation.")
}
