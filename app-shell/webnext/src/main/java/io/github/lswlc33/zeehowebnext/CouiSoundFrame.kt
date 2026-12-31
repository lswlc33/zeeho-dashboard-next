package io.github.lswlc33.zeehowebnext

/**
 * 车辆音效下发的 Tbox 帧格式（从 2026-12-01 的 BLE 抓包逐字节反解，已用日志里的 sha256 验证）。
 *
 * 一次「把音效写入车机」= 一帧音频数据 + 分包写到 B555 服务下的 B356 特征 + 等 0x93 应答，
 * 再走 HTTP 的 propertyOne(commond=101) 把槽位绑定写进云端。
 *
 * 帧结构：
 *   AB CD | code(1) | rawLen 低字节 | rawLen 高字节 | body(rawLen 字节) | sum8 | CF
 * body = 00 00 | len 大端 2 字节 | audioNo(1 字节) | 音频字节
 *
 * 实测样本（audioNo=5、8140 字节 mp3）：
 *   ab cd 13 d1 1f 00 00 1f cc 05 ... 20 cf
 * rawLen = 0xd11f = 8145 = 5 + 8140；sum8 = 0x20 = body 各字节与 code/len 的累加低 8 位（跳过 magic）。
 *
 * 这是纯计算：不碰 Android、不碰网络，可直接在离线契约测试里跑。
 */
internal object CouiSoundFrame {
    /** 下发音频文件。 */
    const val CODE_SEND_SOUND: Int = 0x13
    /** 车机对 CODE_SEND_SOUND 的应答（0x13 | 0x80）。 */
    const val CODE_SEND_SOUND_ACK: Int = 0x93
    const val MAGIC_FIRST: Int = 0xAB
    const val MAGIC_SECOND: Int = 0xCD
    /** 帧尾固定结束符；不是校验位。 */
    const val TERMINATOR: Int = 0xCF
    /** 帧头（magic + code + rawLen）= 5 字节。 */
    const val HEADER_SIZE: Int = 5
    /** 校验从 code 字节开始算，magic 两个字节不参与。 */
    const val CHECKSUM_START: Int = 2
    /** body 里音效数据的固定前缀：2 字节保留 + 2 字节载荷长度 + 1 字节 audioNo。 */
    const val BODY_PREFIX_SIZE: Int = 5
    /** 车的 BLE 单包长度（抓包里前 40 包都是 200 字节，末包收尾）。 */
    const val CHUNK_SIZE: Int = 200
    /** 抓包里 41 包的实测间隔，取中位数做节奏；只影响观感，不影响正确性。 */
    const val CHUNK_INTERVAL_MS: Long = 90L
    const val MAX_PAYLOAD: Int = 0xFFFF - BODY_PREFIX_SIZE
    const val MAX_AUDIO_NO: Int = 0xFF

    /** 组帧。audioNo 是服务端 audioList 里那条音效的 audioNo，不是 id。 */
    fun build(audioNo: Int, payload: ByteArray): ByteArray {
        require(audioNo in 0..MAX_AUDIO_NO) { "audioNo" }
        require(payload.isNotEmpty()) { "payload empty" }
        require(payload.size <= MAX_PAYLOAD) { "payload too large" }
        val bodySize = BODY_PREFIX_SIZE + payload.size
        val frame = ByteArray(HEADER_SIZE + bodySize + 2)
        frame[0] = MAGIC_FIRST.toByte()
        frame[1] = MAGIC_SECOND.toByte()
        frame[2] = CODE_SEND_SOUND.toByte()
        frame[3] = (bodySize and 0xFF).toByte()
        frame[4] = ((bodySize shr 8) and 0xFF).toByte()
        frame[5] = 0
        frame[6] = 0
        frame[7] = ((payload.size shr 8) and 0xFF).toByte()
        frame[8] = (payload.size and 0xFF).toByte()
        frame[9] = audioNo.toByte()
        payload.copyInto(frame, HEADER_SIZE + BODY_PREFIX_SIZE)
        frame[frame.size - 2] = checksum(frame, CHECKSUM_START, HEADER_SIZE + bodySize).toByte()
        frame[frame.size - 1] = TERMINATOR.toByte()
        return frame
    }

    /**
     * 校验字节：从 code 开始、到 body 结束为止的累加和低 8 位。
     * 跳过 magic 两个字节，也不包含校验字节自身和结束符。
     */
    fun checksum(bytes: ByteArray, from: Int, until: Int): Int {
        var sum = 0
        for (index in from until until) sum = (sum + (bytes[index].toInt() and 0xFF)) and 0xFF
        return sum
    }

    /** 按 200 字节顺序切片；不做包序号，抓包里就是整帧顺序切开。 */
    fun chunks(frame: ByteArray, size: Int = CHUNK_SIZE): List<ByteArray> {
        require(size > 0) { "chunk size" }
        if (frame.isEmpty()) return emptyList()
        val result = ArrayList<ByteArray>((frame.size + size - 1) / size)
        var offset = 0
        while (offset < frame.size) {
            val end = minOf(offset + size, frame.size)
            result += frame.copyOfRange(offset, end)
            offset = end
        }
        return result
    }

    /**
     * 这个通知是不是一次结构完整的「音效已收到」应答。
     * 抓包里的应答是 8 字节：ab cd 93 01 00 00 94 cf（body 只有 1 字节结果码）。
     */
    fun isSendSoundAck(bytes: ByteArray): Boolean {
        if (bytes.size < HEADER_SIZE + 2) return false
        if ((bytes[0].toInt() and 0xFF) != MAGIC_FIRST || (bytes[1].toInt() and 0xFF) != MAGIC_SECOND) return false
        if ((bytes[2].toInt() and 0xFF) != CODE_SEND_SOUND_ACK) return false
        if ((bytes[bytes.size - 1].toInt() and 0xFF) != TERMINATOR) return false
        val rawLen = ((bytes[4].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
        if (HEADER_SIZE + rawLen + 2 != bytes.size) return false
        return checksum(bytes, CHECKSUM_START, HEADER_SIZE + rawLen) == (bytes[bytes.size - 2].toInt() and 0xFF)
    }

    /** 应答里的结果码（body 首字节）；结构不合法时返回 -1。抓包里的成功样本是 0x00。 */
    fun ackResult(bytes: ByteArray): Int {
        if (!isSendSoundAck(bytes)) return -1
        val rawLen = ((bytes[4].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
        return if (rawLen >= 1) bytes[HEADER_SIZE].toInt() and 0xFF else -1
    }
}
