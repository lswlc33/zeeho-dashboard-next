package io.github.lswlc33.zeehoshared

/** Pure Kotlin implementation of the ordinary iOS cast wire format. All integers are little-endian. */
object CastWire {
    const val PORT_DATA = 10920
    const val PORT_MEDIA = 10921
    const val PORT_CONTROL = 10922
    const val PORT_STATUS = 10930
    const val FALLBACK_GO_IP = "192.168.0.1"

    const val CONTROL_HEADER = 16
    const val CONTROL_MIN = 16
    const val CONTROL_MAX = 262144
    const val MSG_PING = 0x70000000
    const val MSG_PONG = 0x70000001
    const val MSG_ACK = 0x00010000
    const val MSG_ACK_REPLY = 0x00010001
    const val MSG_INFO_A = 0x000106D0
    const val MSG_INFO_A_REPLY = 0x000106D1
    const val MSG_INFO_B = 0x00020000
    const val MSG_INFO_B_REPLY = 0x00020001
    const val MSG_SESSION_STATE = 0x000204C0
    const val MSG_DISPLAY_CONFIG_ROTATED = 0x00020020
    const val MSG_DISPLAY_CONFIG = 0x00020030
    const val MSG_DISPLAY_RESET = 0x00020050
    const val MSG_DISPLAY_MASK = 0x000205A0
    const val MSG_MIRROR_CONTROL = 0x00020590
    const val MSG_CLIENT_INFO_REQUEST = 0x00010010
    const val MSG_CLIENT_INFO = 0x00010011
    const val MSG_SERIAL_CHECK = 0x000103E0
    const val MSG_SERIAL_ACK = 0x000103E1
    const val MSG_SERIAL_RESULT = 0x000201C0
    const val MSG_QUERY_SPEED = 0x00010690
    const val MSG_RUNNING_LOG = 0x00010780
    const val MSG_RUNNING_LOG_ACK = 0x00010781
    const val MSG_START_SIGNAL = 0x00030020
    const val MSG_UNSUPPORTED = 0x80000010.toInt()
    const val STATUS_PROBE_REQUEST = 0x70000010
    const val STATUS_PROBE_RESPONSE = 0x70000011
    const val STATUS_PROBE_CONNECT_TIMEOUT_MS = 4000
    const val STATUS_PROBE_READ_TIMEOUT_MS = 4000

    const val MEDIA_HEADER = 8
    const val MEDIA_BODY_MAX = 65535
    const val CMD_CONFIGURE = 16
    const val CMD_CONFIGURE_ACK = 17
    const val CMD_HEARTBEAT_A = 48
    const val CMD_HEARTBEAT_A_REPLY = 49
    const val CMD_HEARTBEAT_B = 64
    const val CMD_HEARTBEAT_B_REPLY = 65
    const val CMD_VIEW_CONFIG = 96
    const val CMD_VIEW_CONFIG_REPLY = 97
    const val CMD_START = 112
    const val CMD_START_ACK = 113
    const val CMD_PULL_FRAME = 114
    const val CAPTURE_CONFIG_MIN_BYTES = 30
    const val DEFAULT_BITRATE = 2097152
    const val CODEC_AVC = 2
    val HEARTBEAT_REPLY = byteArrayOf(0x8a.toByte(), 0x13, 0, 0, 1, 0, 0, 0)
    const val VIEW_CONFIG_REPLY_JSON = "{\"viewAreaConfig\":{\"state\":0},\"supportFunction\":0}"
    const val MAX_FRAME_BYTES = 32 * 1024 * 1024

    data class ControlFrame(val type: Int, val code: Int = 0, val body: ByteArray = byteArrayOf()) {
        constructor(type: Int, body: ByteArray) : this(type, 0, body)
        fun bodyText(): String = if (body.isEmpty()) "" else body.decodeToString()
        fun toBytes(): ByteArray = encodeControlFrame(this)
    }

    data class MediaFrame(val command: Int, val serial: Int, val body: ByteArray = byteArrayOf()) {
        init {
            require(command in 0..0xffff) { "Media command out of range: $command" }
            require(body.size <= MEDIA_BODY_MAX) { "Media body is too large: ${body.size}" }
        }
        fun bodyText(): String = if (body.isEmpty()) "" else body.decodeToString()
        fun toBytes(): ByteArray = encodeMediaFrame(this)
        companion object { fun emptyReply(command: Int, serial: Int) = MediaFrame(command, serial) }
    }

    data class FramePacket(val length: Int, val index: Int, val frame: ByteArray)

    class CaptureConfig(
        val width: Int, val height: Int, val fps: Int, val encoder: Int, val bitrate: Int, val extended: Boolean,
    ) {
        fun supportsEnhancedPerformance(): Boolean = encoder == CODEC_AVC && fps == 60 && bitrate == 3 * DEFAULT_BITRATE
        companion object {
            fun parse(body: ByteArray): CaptureConfig {
                require(body.size >= CAPTURE_CONFIG_MIN_BYTES) { "Capture configuration is too short." }
                val width = body.u16(0)
                val height = body.u16(2)
                require(width >= 16 && height >= 16) { "Invalid capture dimensions: ${width}x$height" }
                val rawEncoder = body.i32(8)
                return CaptureConfig(width, height, body.i32(4), if (rawEncoder == 0) CODEC_AVC else rawEncoder,
                    body.i32(20), body[29] != 0.toByte())
            }
            fun build(width: Int, height: Int, fps: Int, encoder: Int, bitrate: Int, extended: Boolean): ByteArray =
                ByteArray(CAPTURE_CONFIG_MIN_BYTES).also { out ->
                    out.putU16(0, width); out.putU16(2, height); out.putI32(4, fps); out.putI32(8, encoder)
                    out.putI32(20, bitrate); out[29] = if (extended) 1 else 0
                }
            fun encoderReply(codec: Int, width: Int, height: Int, extendedAck: Boolean): ByteArray =
                ByteArray(9).also { out ->
                    out.putI32(0, codec); out.putU16(4, width); out.putU16(6, height); out[8] = if (extendedAck) 1 else 0
                }
        }
    }

    /** Encodes type/length/(length xor type)/code followed by the body. */
    fun encodeControlFrame(frame: ControlFrame): ByteArray {
        val length = frame.body.size + CONTROL_HEADER
        require(length <= CONTROL_MAX) { "Control frame is too large." }
        return ByteArray(length).also { out ->
            out.putI32(0, frame.type); out.putI32(4, length); out.putI32(8, length xor frame.type); out.putI32(12, frame.code)
            frame.body.copyInto(out, CONTROL_HEADER)
        }
    }

    /** Parses the first frame in bytes; trailing bytes are left logically unread, as with the stream API. */
    fun decodeControlFrame(bytes: ByteArray): ControlFrame? {
        if (bytes.isEmpty()) return null
        require(bytes.size >= CONTROL_HEADER) { "Truncated frame header." }
        val type = bytes.i32(0)
        val length = bytes.i32(4)
        val checksum = bytes.i32(8)
        val code = bytes.i32(12)
        require(length in CONTROL_MIN..CONTROL_MAX) { "Invalid control frame length: $length" }
        require((length xor type) == checksum) { "Invalid control frame checksum." }
        require(bytes.size >= length) { "Truncated frame body." }
        return ControlFrame(type, code, bytes.copyOfRange(CONTROL_HEADER, length))
    }

    fun encodeMediaFrame(frame: MediaFrame): ByteArray = ByteArray(MEDIA_HEADER + frame.body.size).also { out ->
        out.putU16(0, frame.command); out.putU16(2, frame.body.size); out.putI32(4, frame.serial)
        frame.body.copyInto(out, MEDIA_HEADER)
    }

    fun decodeMediaFrame(bytes: ByteArray): MediaFrame? {
        if (bytes.isEmpty()) return null
        require(bytes.size >= MEDIA_HEADER) { "Truncated frame header." }
        val command = bytes.u16(0)
        val bodyLength = bytes.u16(2)
        val serial = bytes.i32(4)
        require(bodyLength <= MEDIA_BODY_MAX) { "Invalid media frame length: $bodyLength" }
        require(bytes.size >= MEDIA_HEADER + bodyLength) { "Truncated frame body." }
        return MediaFrame(command, serial, bytes.copyOfRange(MEDIA_HEADER, MEDIA_HEADER + bodyLength))
    }

    fun encodeFramePacket(frame: ByteArray?, index: Int, extended: Boolean): ByteArray {
        val payload = frame ?: byteArrayOf()
        val withIndex = extended && payload.isNotEmpty()
        val header = if (withIndex) 8 else 4
        val length = payload.size + if (withIndex) 4 else 0
        return ByteArray(header + payload.size).also { out ->
            out.putI32(0, length)
            if (withIndex) out.putI32(4, index)
            payload.copyInto(out, header)
        }
    }

    fun decodeFramePacket(bytes: ByteArray, extended: Boolean): FramePacket {
        require(bytes.size >= 4) { "Truncated frame packet." }
        val length = bytes.i32(0)
        require(length in 0..MAX_FRAME_BYTES) { "Invalid frame length: $length" }
        if (length == 0) return FramePacket(0, -1, byteArrayOf())
        if (!extended) {
            require(bytes.size >= 4 + length) { "Truncated frame body." }
            return FramePacket(length, -1, bytes.copyOfRange(4, 4 + length))
        }
        val frameLength = length - 4
        require(frameLength >= 0 && bytes.size >= 4 + length) { "Truncated frame body." }
        return FramePacket(length, bytes.i32(4), bytes.copyOfRange(8, 8 + frameLength))
    }

    private fun ByteArray.u16(offset: Int): Int = (this[offset].toInt() and 0xff) or ((this[offset + 1].toInt() and 0xff) shl 8)
    private fun ByteArray.i32(offset: Int): Int = (this[offset].toInt() and 0xff) or ((this[offset + 1].toInt() and 0xff) shl 8) or
        ((this[offset + 2].toInt() and 0xff) shl 16) or ((this[offset + 3].toInt() and 0xff) shl 24)
    private fun ByteArray.putU16(offset: Int, value: Int) { this[offset] = value.toByte(); this[offset + 1] = (value ushr 8).toByte() }
    private fun ByteArray.putI32(offset: Int, value: Int) {
        this[offset] = value.toByte(); this[offset + 1] = (value ushr 8).toByte()
        this[offset + 2] = (value ushr 16).toByte(); this[offset + 3] = (value ushr 24).toByte()
    }
}
