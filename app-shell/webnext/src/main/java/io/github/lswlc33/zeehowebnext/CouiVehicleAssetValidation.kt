package io.github.lswlc33.zeehowebnext

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackReader
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.URI
import java.nio.charset.CodingErrorAction
import java.util.Locale

internal object VehicleAssetUrls {
    fun parse(raw: String): URI? = try {
        require(raw.length in 1..16_384 && raw.all { it.code in 33..126 })
        val uri = URI(raw)
        require(uri.scheme.equals("https", true) && uri.rawUserInfo == null && uri.rawFragment == null)
        require(uri.port == -1 || uri.port == 443)
        val host = uri.host?.removePrefix("[")?.removeSuffix("]") ?: error("asset_host")
        require(host.isNotEmpty() && !host.contains('%') && !host.endsWith('.'))
        val name = host.lowercase(Locale.ROOT)
        require(name != "localhost" && !name.endsWith(".localhost") && !name.endsWith(".local"))
        require(name.contains('.') || name.contains(':'))
        if (name.contains(':') || name.all { it.isDigit() || it == '.' }) require(isPublic(InetAddress.getByName(name)))
        else require(name.length <= 253 && name.split('.').all { label ->
            label.length in 1..63 && label.first().isLetterOrDigit() && label.last().isLetterOrDigit() &&
                label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
        })
        uri
    } catch (_: Exception) { null }

    fun isPublic(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val b = address.address.map { it.toInt() and 255 }
        if (b.size == 4) {
            val a = b[0]; val second = b[1]; val third = b[2]
            return !(a == 0 || a == 10 || a == 127 || a >= 224 ||
                a == 100 && second in 64..127 || a == 169 && second == 254 || a == 172 && second in 16..31 ||
                a == 192 && (second == 168 || second == 0 || second == 2) ||
                a == 198 && (second == 18 || second == 19 || second == 51 && third == 100) ||
                a == 203 && second == 0 && third == 113)
        }
        // Public global unicast only. Reject ULA, IPv4 translations, documentation and 6to4.
        return b.size == 16 && b[0] in 0x20..0x3f &&
            !(b[0] == 0x20 && b[1] == 0x01 && (b[2] <= 1 || b[2] == 0x0d && b[3] == 0xb8)) &&
            !(b[0] == 0x20 && b[1] == 0x02)
    }

    fun extension(raw: String): String = URI(raw).path.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)
}

internal object VehicleAssetFormats {
    private val images = mapOf("image/png" to setOf("png"), "image/jpeg" to setOf("jpg", "jpeg"),
        "image/webp" to setOf("webp"), "image/gif" to setOf("gif"))
    private val binary = setOf("application/octet-stream", "application/gltf-buffer")

    fun allowed(raw: String, kind: VehicleAssetKind, mime: String): Boolean {
        val ext = VehicleAssetUrls.extension(raw)
        return when (kind) {
            VehicleAssetKind.Image -> mime in images
            VehicleAssetKind.Model -> when (ext) {
                "glb" -> mime in setOf("model/gltf-binary", "application/octet-stream")
                // Static raw hosts can send .gltf as text/plain: strict asset JSON remains mandatory.
                "gltf" -> mime in setOf("model/gltf+json", "application/json", "text/plain", "application/octet-stream")
                else -> false
            }
            VehicleAssetKind.Resource -> when (ext) {
                "bin" -> mime in binary
                "ktx" -> mime in binary || mime == "image/ktx"
                "ktx2" -> mime in binary || mime == "image/ktx2"
                else -> images[mime]?.contains(ext) == true
            }
        }
    }

    fun valid(file: File, raw: String, kind: VehicleAssetKind, mime: String): Boolean = try {
        require(allowed(raw, kind, mime) && file.length() in 1..kind.limit)
        RandomAccessFile(file, "r").use { input ->
            val head = ByteArray(minOf(32L, input.length()).toInt()); input.readFully(head)
            when {
                mime in images -> image(input, head, mime)
                kind == VehicleAssetKind.Model && VehicleAssetUrls.extension(raw) == "glb" -> glb(file, input, head)
                kind == VehicleAssetKind.Model -> file.inputStream().use { StrictGltfJson(it).validate() }
                VehicleAssetUrls.extension(raw) == "ktx2" -> input.length() >= 80 && head.startsWith(byteArrayOf(-85,75,84,88,32,50,48,-69,13,10,26,10))
                VehicleAssetUrls.extension(raw) == "ktx" -> input.length() >= 64 && head.startsWith(byteArrayOf(-85,75,84,88,32,49,49,-69,13,10,26,10))
                else -> true // Opaque .bin: extension/MIME, framed HTTP, limit and persistent hash are its boundary.
            }
        }
    } catch (_: Exception) { false }

    private fun image(input: RandomAccessFile, head: ByteArray, mime: String): Boolean {
        val size = input.length()
        return when (mime) {
            "image/png" -> {
                if (size < 45 || !head.startsWith(byteArrayOf(-119,80,78,71,13,10,26,10)) ||
                    !head.sliceArray(8..15).contentEquals(byteArrayOf(0,0,0,13,73,72,68,82))) return false
                input.seek(16); if (input.readInt() <= 0 || input.readInt() <= 0) return false
                input.seek(size - 12); val tail = ByteArray(12); input.readFully(tail)
                tail.contentEquals(byteArrayOf(0,0,0,0,73,69,78,68,-82,66,96,-126))
            }
            "image/jpeg" -> {
                if (size < 5 || !head.startsWith(byteArrayOf(-1,-40,-1))) return false
                // Some official image gateways append a bounded trailer after the JPEG EOI.
                // Keep the SOI check and require an actual JPEG EOI marker in the payload.
                input.seek(2)
                var previous = -1
                var foundEoi = false
                while (input.filePointer < size) {
                    val value = input.readUnsignedByte()
                    if (previous == 0xff && value == 0xd9) { foundEoi = true; break }
                    previous = value
                }
                foundEoi
            }
            "image/webp" -> size >= 20 && head.startsWith("RIFF".toByteArray()) &&
                String(head,8,4,Charsets.US_ASCII) == "WEBP" && little(head,4) + 8 == size &&
                String(head,12,4,Charsets.US_ASCII) in setOf("VP8 ","VP8L","VP8X")
            "image/gif" -> {
                if (size < 14 || String(head,0,6,Charsets.US_ASCII) !in setOf("GIF87a","GIF89a")) return false
                input.seek(size - 1); input.readUnsignedByte() == 0x3b &&
                    ((head[6].toInt() and 255) or ((head[7].toInt() and 255) shl 8)) > 0 &&
                    ((head[8].toInt() and 255) or ((head[9].toInt() and 255) shl 8)) > 0
            }
            else -> false
        }
    }

    private fun glb(file: File, input: RandomAccessFile, head: ByteArray): Boolean {
        if (head.size < 20 || !head.startsWith("glTF".toByteArray()) || little(head,4) != 2L || little(head,8) != input.length()) return false
        var offset = 12L; var chunks = 0
        while (offset < input.length()) {
            if (input.length() - offset < 8 || chunks >= 2) return false
            input.seek(offset); val chunk = ByteArray(8); input.readFully(chunk)
            val length = little(chunk,0); val type = little(chunk,4)
            if (length == 0L || length % 4 != 0L || length > input.length() - offset - 8) return false
            if (chunks == 0) {
                if (type != 0x4e4f534aL) return false
                FileInputStream(file).use { source ->
                    source.channel.position(offset + 8)
                    if (!StrictGltfJson(LimitedInput(source, length)).validate()) return false
                }
            } else if (type != 0x004e4942L) return false
            chunks++; offset += 8 + length
        }
        return chunks >= 1 && offset == input.length()
    }

    private class LimitedInput(private val source: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else source.read().also { if (it >= 0) left-- }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
            if (left <= 0) -1 else source.read(bytes,offset,minOf(left,length.toLong()).toInt()).also { if (it > 0) left -= it }
    }
    private fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
    private fun little(bytes: ByteArray, offset: Int): Long = (0..3).fold(0L) { value, index -> value or ((bytes[offset + index].toLong() and 255) shl (index * 8)) }
}

/** Bounded-depth, streaming strict JSON. No complete 60 MiB model string/tree is allocated. */
private class StrictGltfJson(input: InputStream) {
    private val reader = PushbackReader(InputStreamReader(input, Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)), 1)
    private var nodes = 0
    private var version: String? = null
    private var minimum: String? = null
    fun validate(): Boolean = try {
        require(peek() == '{'.code); value(0, "")
        require(peek() == -1 && version == "2.0" && (minimum == null || minimum == "2.0")); true
    } catch (_: Exception) { false }

    private fun peek(): Int {
        var c: Int
        do { c = reader.read() } while (c == 32 || c == 9 || c == 10 || c == 13)
        if (c >= 0) reader.unread(c)
        return c
    }
    private fun value(depth: Int, path: String) {
        require(depth <= 64 && ++nodes <= 1_000_000)
        val c = peek()
        when (c) {
            '{'.code -> {
                reader.read(); val keys = mutableSetOf<String>()
                if (peek() == '}'.code) { reader.read(); return }
                while (true) {
                    require(peek() == '"'.code); val key = string(true)
                    require(keys.size < 16_384 && keys.add(key) && peek() == ':'.code); reader.read()
                    val child = if (path.isEmpty() && key == "asset") "asset"
                        else if (path == "asset" && key in setOf("version", "minVersion")) "asset.$key" else "_"
                    if (child == "asset") require(peek() == '{'.code)
                    if (child == "asset.version" || child == "asset.minVersion") {
                        require(peek() == '"'.code); val found = string(true)
                        if (child == "asset.version") version = found else minimum = found
                    } else value(depth + 1, child)
                    when (peek()) { ','.code -> reader.read(); '}'.code -> { reader.read(); return }; else -> error("asset_json") }
                }
            }
            '['.code -> {
                reader.read(); if (peek() == ']'.code) { reader.read(); return }
                while (true) {
                    value(depth + 1, "_")
                    when (peek()) { ','.code -> reader.read(); ']'.code -> { reader.read(); return }; else -> error("asset_json") }
                }
            }
            '"'.code -> string(false)
            't'.code -> literal("true")
            'f'.code -> literal("false")
            'n'.code -> literal("null")
            else -> {
                require(c == '-'.code || c in '0'.code..'9'.code)
                val number = StringBuilder()
                while (true) {
                    val n = reader.read()
                    if (n < 0) break
                    if (n.toChar() !in "0123456789.eE+-") { reader.unread(n); break }
                    require(number.length < 128); number.append(n.toChar())
                }
                require(Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?").matches(number))
            }
        }
    }
    private fun literal(word: String) { for (c in word) require(reader.read() == c.code) }
    private fun string(capture: Boolean): String {
        require(reader.read() == '"'.code); val result = StringBuilder()
        while (true) {
            var c = reader.read(); require(c >= 32)
            if (c == '"'.code) return result.toString()
            if (c == '\\'.code) {
                c = reader.read()
                if (c == 'u'.code) {
                    var unicode = 0
                    repeat(4) { val digit = reader.read().toChar().digitToIntOrNull(16) ?: error("asset_json_escape"); unicode = unicode * 16 + digit }
                    c = unicode
                } else c = when (c.toChar()) { '"' -> 34; '\\' -> 92; '/' -> 47; 'b' -> 8; 'f' -> 12; 'n' -> 10; 'r' -> 13; 't' -> 9; else -> error("asset_json_escape") }
            }
            if (capture) { require(result.length < 4096); result.append(c.toChar()) }
        }
    }
}
