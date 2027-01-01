package io.github.lswlc33.zeehocoui.platform

import okio.Buffer
import okio.GzipSource
import okio.buffer

internal const val WALLPAPER_LIMIT = 16 * 1024 * 1024

private val crcTable = IntArray(256) { index ->
    var n = index
    repeat(8) { n = (n ushr 1) xor if (n and 1 == 0) 0 else 0xedb88320.toInt() }
    n
}

private fun ByteArray.crc32(start: Int = 0, end: Int = size): Int {
    var crc = -1
    for (i in start until end) crc = (crc ushr 8) xor crcTable[(crc xor this[i].toInt()) and 255]
    return crc.inv()
}

/** WallpaperLocalPackage: keep already-compressed PNGs STORED. The main area is slot 2. */
internal fun iosWallpaperZip(main: ByteArray?, speed: ByteArray?): ByteArray {
    val files = listOfNotNull(main?.let { "2.png" to it }, speed?.let { "1.png" to it })
    require(files.isNotEmpty() && files.all { it.second.size in 1..8 * 1024 * 1024 })
    require(files.sumOf { it.second.size } <= WALLPAPER_LIMIT - 4096)
    val local = Buffer()
    val central = Buffer()
    for ((name, bytes) in files) {
        val offset = local.size.toInt()
        val header = Buffer().writeShortLe(20).writeShortLe(0).writeShortLe(0)
            .writeShortLe(0).writeShortLe(0x2821).writeIntLe(bytes.crc32())
            .writeIntLe(bytes.size).writeIntLe(bytes.size).writeShortLe(name.length).writeShortLe(0).readByteArray()
        local.writeIntLe(0x04034b50).write(header).writeUtf8(name).write(bytes)
        central.writeIntLe(0x02014b50).writeShortLe(20).write(header).writeShortLe(0)
            .writeShortLe(0).writeShortLe(0).writeIntLe(0).writeIntLe(offset).writeUtf8(name)
    }
    val start = local.size.toInt()
    val length = central.size.toInt()
    local.writeAll(central)
    return local.writeIntLe(0x06054b50).writeIntLe(0).writeShortLe(files.size).writeShortLe(files.size)
        .writeIntLe(length).writeIntLe(start).writeShortLe(0).readByteArray()
}

private fun ByteArray.u16(i: Int) = (this[i].toInt() and 255) or ((this[i + 1].toInt() and 255) shl 8)
private fun ByteArray.i32(i: Int) = u16(i) or (u16(i + 2) shl 16)

private fun ByteArray.checkExtra(start: Int, length: Int) {
    var pos = start
    while (pos < start + length) {
        require(pos + 4 <= start + length && u16(pos) !in setOf(1, 0x7075, 0x6375))
        pos += 4 + u16(pos + 2)
    }
    require(pos == start + length)
}

private fun ByteArray.checkPng() {
    require(size >= 45 && i32(0) == 0x474e5089 && i32(4) == 0x0a1a0a0d)
    var pos = 8
    var data = false
    var chunks = 0
    var endedData = false
    while (pos <= size - 12) {
        require(++chunks <= 4096)
        val length = Buffer().write(this, pos, 4).readInt()
        require(length in 0..(size - pos - 12))
        val end = pos + 8 + length
        val type = decodeToString(pos + 4, pos + 8)
        require((type == "IHDR") == (pos == 8) && (pos != 8 || length == 13))
        require(crc32(pos + 4, end) == Buffer().write(this, end, 4).readInt())
        require(type.length == 4 && type.all { it in 'A'..'Z' || it in 'a'..'z' } && type[2] in 'A'..'Z')
        require(type[0] in 'a'..'z' || type in setOf("IHDR", "PLTE", "IDAT", "IEND"))
        if (data && type != "IDAT") endedData = true
        if (type == "IDAT") {
            require(!endedData)
            if (length > 0) data = true
        }
        pos = end + 4
        if (type == "IEND") { require(data && length == 0 && pos == size); return }
    }
    error("Incomplete PNG")
}

/** Inspect both directories; never extract server-supplied paths or inflate beyond the declared limit. */
internal fun ByteArray.checkIosWallpaperZip(image: (String, ByteArray) -> Unit) {
    require(size in 22..WALLPAPER_LIMIT)
    val end = (size - 22 downTo maxOf(0, size - 65557)).first {
        i32(it) == 0x06054b50 && it + 22 + u16(it + 20) == size
    }
    val count = u16(end + 8)
    val start = i32(end + 16)
    require(i32(end + 4) == 0 && count in 1..2 && u16(end + 10) == count)
    require(start in 0..end && i32(end + 12) == end - start)
    var cursor = start
    val slots = mutableSetOf<Char>()
    val entries = List(count) {
        val at = cursor
        require(at <= end - 46 && i32(at) == 0x02014b50 && u16(at + 34) == 0)
        val attributes = i32(at + 38)
        require(attributes and 16 == 0 && attributes ushr 28 in setOf(0, 8))
        val n = u16(at + 28)
        val extra = u16(at + 30)
        cursor += 46 + n + extra + u16(at + 32)
        require(cursor <= end && n in 5..6)
        checkExtra(at + 46 + n, extra)
        val name = decodeToString(at + 46, at + 46 + n)
        require(Regex("[12][.](png|jpg|jpeg)").matches(name) && slots.add(name.first()))
        at to name
    }.sortedBy { i32(it.first + 42) }
    require(cursor == end && i32(entries.first().first + 42) == 0)
    entries.forEachIndexed { index, (at, name) ->
        val local = i32(at + 42)
        val next = entries.getOrNull(index + 1)?.let { i32(it.first + 42) } ?: start
        require(local in 0..start && next in (local + 30)..start && i32(local) == 0x04034b50)
        val flags = u16(at + 8)
        val method = u16(at + 10)
        val crc = i32(at + 16)
        val compressed = i32(at + 20)
        val length = i32(at + 24)
        require(u16(at + 6) <= 20 && flags and 0x080e.inv() == 0 && method in setOf(0, 8))
        require(compressed in 1..WALLPAPER_LIMIT && length in 1..WALLPAPER_LIMIT && length <= compressed * 200L)
        require(method != 0 || (length == compressed && flags and 6 == 0))
        require(i32(local + 4) == i32(at + 6) && u16(local + 8) == method && u16(local + 26) == name.length)
        val extra = u16(local + 28)
        val from = local + 30 + name.length + extra
        val until = from + compressed
        require(until <= next && decodeToString(local + 30, from - extra) == name)
        checkExtra(from - extra, extra)
        if (flags and 8 == 0) {
            require(until == next && i32(local + 14) == crc && i32(local + 18) == compressed && i32(local + 22) == length)
        } else {
            require(i32(local + 14) in setOf(0, crc) && i32(local + 18) in setOf(0, compressed) &&
                i32(local + 22) in setOf(0, length))
            require(next - until == 12 || (next - until == 16 && i32(until) == 0x08074b50))
            require(i32(next - 12) == crc && i32(next - 8) == compressed && i32(next - 4) == length)
        }
        val bytes = if (method == 0) {
            copyOfRange(from, until).also { require(it.crc32() == crc) }
        } else {
            // ZIP and gzip use raw DEFLATE. Supply the ZIP CRC and ISIZE to Okio's checked decoder.
            val stream = Buffer().writeIntLe(0x00088b1f).writeInt(0).writeShort(0)
                .write(this, from, compressed).writeIntLe(crc).writeIntLe(length)
            val source = GzipSource(stream).buffer()
            try { source.readByteArray(length.toLong()).also { require(source.exhausted()) } }
            finally { source.close() }
        }
        if (name.endsWith(".png")) bytes.checkPng()
        else require(bytes.size >= 4 && bytes.u16(0) == 0xd8ff && bytes.u16(bytes.size - 2) == 0xd9ff)
        image(name, bytes)
    }
}
