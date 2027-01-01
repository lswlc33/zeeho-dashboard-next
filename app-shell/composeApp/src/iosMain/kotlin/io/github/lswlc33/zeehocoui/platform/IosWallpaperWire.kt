package io.github.lswlc33.zeehocoui.platform

import kotlinx.serialization.json.*
import okio.Buffer

internal class IosWallpaperPackage(
    val name: String, val bytes: ByteArray, val md5: String, val slot: String, val display: String,
) {
    init {
        require(bytes.size in 1..WALLPAPER_LIMIT && md5.matches(Regex("[0-9a-f]{32}")))
        require(name.endsWith(".zip", true) && !name.startsWith('.') && name.none { it in "/:\\" || it.isISOControl() })
        require(name.encodeToByteArray(throwOnInvalidSequence = true).size <= 255)
        for (field in listOf(slot, display)) {
            require(field.isNotBlank() && field.none(Char::isISOControl))
            require(field.encodeToByteArray(throwOnInvalidSequence = true).size <= 4096)
        }
    }
}

// JsonObject keeps the last duplicate key. Reject ambiguous receipts before converting to a map.
private fun checkWallpaperReceipt(bytes: ByteArray) {
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    var depth = 0
    var keys = 0
    var i = 0
    val literal = Regex("true|false|null|-?(?:0|[1-9][0-9]*)(?:[.][0-9]+)?(?:[eE][+-]?[0-9]+)?")
    while (i < text.length) {
        when (text[i++]) {
            ' ', '\t', '\r', '\n', ',', ':' -> Unit
            '[', '{' -> require(++depth <= 32)
            ']', '}' -> require(--depth >= 0)
            '"' -> {
                val start = i - 1
                while (text[i] != '"') {
                    require(text[i] >= ' ')
                    if (text[i] == '\\') i++
                    i++
                }
                val end = ++i
                while (i < text.length && text[i] in " \t\n\r") i++
                if (depth == 1 && text.getOrNull(i) == ':' &&
                    Json.parseToJsonElement(text.substring(start, end)) == JsonPrimitive("code")) keys++
            }
            else -> {
                val start = i - 1
                while (i < text.length && text[i] !in " \t\r\n,]}") i++
                require(literal.matches(text.substring(start, i)))
            }
        }
    }
    require(keys == 1 && Json.parseToJsonElement(text).jsonObject["code"] == JsonPrimitive("1"))
}

/** WallpaperWire, not firmware OTA: VERIFY is an unsolicited ACK, with no reply from the phone. */
internal suspend fun IosWallpaperPackage.transferWallpaper(
    send: suspend (frame: ByteArray) -> Unit,
    readExact: (count: Int) -> ByteArray,
    progress: suspend (sent: Long, total: Long) -> Unit,
) {
    suspend fun frame(control: Int, property: Int, body: ByteArray, offset: Int = 0, count: Int = body.size) {
        send(Buffer().writeByte(1).writeByte(control).writeInt(property).writeInt(count)
            .write(body, offset, count).readByteArray())
    }
    fun ack(expected: Int) {
        val head = Buffer().write(readExact(10))
        require(head.readShort().toInt() == 0x0102 && head.readInt() == expected)
        val size = head.readInt()
        require(size in 1..65536)
        checkWallpaperReceipt(readExact(size))
    }
    frame(1, 0x10000043, buildJsonObject {
        put("fileName", name)
        put("fileSize", bytes.size)
        put("md5", md5)
        put("wallpaperNum", slot)
        put("displayWallpaperSet", display)
    }.toString().encodeToByteArray())
    ack(0x80000043.toInt())
    var offset = 0
    while (offset < bytes.size) {
        val count = minOf(65536, bytes.size - offset)
        frame(0, 0x10000044, bytes, offset, count)
        offset += count
        progress(offset.toLong(), bytes.size.toLong())
    }
    frame(1, 0x10000045, ByteArray(0))
    ack(0x80000045.toInt())
    ack(0x10000046)
}
