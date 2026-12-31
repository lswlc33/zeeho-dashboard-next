package io.github.lswlc33.zeehowebnext

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Android 8 没有 InputStream.readNBytes；先限制读取量，不能先 readBytes 再检查。 */
internal fun InputStream.takeBoundedBytes(limit: Int): ByteArray {
    val output = ByteArrayOutputStream(minOf(limit, 8192))
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
        if (count < 0) return output.toByteArray()
        require(output.size() + count <= limit) { "INPUT_TOO_LARGE" }
        output.write(buffer, 0, count)
    }
}
