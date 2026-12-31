package io.github.lswlc33.zeehoshared

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class CastWireGoldenTest {
    @Test fun controlGoldenAndValidation() {
        val expected = byteArrayOf(0x10, 0, 0, 0, 0x17, 0, 0, 0, 0x07, 0, 0, 0, 0x78, 0x56, 0x34, 0x12, 0x7b, 0x22, 0x78, 0x22, 0x3a, 0x31, 0x7d)
        val frame = CastWire.ControlFrame(0x10, 0x12345678, "{\"x\":1}".encodeToByteArray())
        assertContentEquals(expected, frame.toBytes())
        val decoded = CastWire.decodeControlFrame(expected + byteArrayOf(99))!!
        assertEquals(0x10, decoded.type); assertEquals(0x12345678, decoded.code); assertEquals("{\"x\":1}", decoded.bodyText())
        val empty = CastWire.ControlFrame(CastWire.MSG_UNSUPPORTED, Int.MIN_VALUE).toBytes()
        assertEquals(CastWire.CONTROL_MIN, empty.size)
        assertEquals(CastWire.MSG_UNSUPPORTED, CastWire.decodeControlFrame(empty)!!.type)
        assertEquals(Int.MIN_VALUE, CastWire.decodeControlFrame(empty)!!.code)
        assertNull(CastWire.decodeControlFrame(byteArrayOf()))
        assertFailsWith<IllegalArgumentException> { CastWire.decodeControlFrame(expected.copyOf(15)) }
        assertFailsWith<IllegalArgumentException> { CastWire.decodeControlFrame(expected.copyOf().also { it[4] = 15 }) }
        assertFailsWith<IllegalArgumentException> { CastWire.decodeControlFrame(expected.copyOf().also { it[8] = 0 }) }
        assertFailsWith<IllegalArgumentException> { CastWire.decodeControlFrame(expected.copyOf(expected.size - 1)) }
        val maximum = CastWire.encodeControlFrame(CastWire.ControlFrame(1, ByteArray(CastWire.CONTROL_MAX - CastWire.CONTROL_HEADER)))
        assertEquals(CastWire.CONTROL_MAX, maximum.size)
        assertEquals(CastWire.CONTROL_MAX - CastWire.CONTROL_HEADER, CastWire.decodeControlFrame(maximum)!!.body.size)
        assertFailsWith<IllegalArgumentException> { CastWire.encodeControlFrame(CastWire.ControlFrame(1, ByteArray(CastWire.CONTROL_MAX - CastWire.CONTROL_HEADER + 1))) }
    }

    @Test fun mediaGoldenAndBoundaries() {
        val expected = byteArrayOf(0x11, 0, 9, 0, 0x21, 0x43, 0x65, 0x87.toByte(), 2, 0, 0, 0, 0x20, 3, 0xe0.toByte(), 1, 1)
        val frame = CastWire.MediaFrame(CastWire.CMD_CONFIGURE_ACK, 0x87654321.toInt(), byteArrayOf(2, 0, 0, 0, 0x20, 3, 0xe0.toByte(), 1, 1))
        assertContentEquals(expected, frame.toBytes())
        val decoded = CastWire.decodeMediaFrame(expected + byteArrayOf(99))!!
        assertEquals(CastWire.CMD_CONFIGURE_ACK, decoded.command); assertEquals(0x87654321.toInt(), decoded.serial); assertContentEquals(frame.body, decoded.body)
        assertEquals(0, CastWire.decodeMediaFrame(CastWire.MediaFrame(0, 0).toBytes())!!.command)
        assertEquals(0xffff, CastWire.decodeMediaFrame(CastWire.MediaFrame(0xffff, Int.MAX_VALUE).toBytes())!!.command)
        val maxBody = ByteArray(CastWire.MEDIA_BODY_MAX) { (it and 0xff).toByte() }
        val maxFrame = CastWire.MediaFrame(CastWire.CMD_CONFIGURE, 0x87654321.toInt(), maxBody).toBytes()
        assertEquals(CastWire.MEDIA_HEADER + CastWire.MEDIA_BODY_MAX, maxFrame.size)
        assertContentEquals(maxBody, CastWire.decodeMediaFrame(maxFrame)!!.body)
        assertNull(CastWire.decodeMediaFrame(byteArrayOf()))
        assertFailsWith<IllegalArgumentException> { CastWire.MediaFrame(0x10000, 0) }
        assertFailsWith<IllegalArgumentException> { CastWire.MediaFrame(1, 0, ByteArray(65536)) }
        assertFailsWith<IllegalArgumentException> { CastWire.decodeMediaFrame(ByteArray(7)) }
        assertFailsWith<IllegalArgumentException> { CastWire.decodeMediaFrame(byteArrayOf(1, 0, 1, 0, 0, 0, 0, 0)) }
    }

    @Test fun framePacketGoldenAndEmptySemantics() {
        val idr = byteArrayOf(0, 0, 0, 1, 0x65, 42)
        assertContentEquals(byteArrayOf(6, 0, 0, 0, 0, 0, 0, 1, 0x65, 42), CastWire.encodeFramePacket(idr, 9, false))
        assertContentEquals(byteArrayOf(10, 0, 0, 0, 9, 0, 0, 0, 0, 0, 0, 1, 0x65, 42), CastWire.encodeFramePacket(idr, 9, true))
        assertContentEquals(byteArrayOf(0, 0, 0, 0), CastWire.encodeFramePacket(null, 9, true))
        assertEquals(9, CastWire.decodeFramePacket(CastWire.encodeFramePacket(idr, 9, true), true).index)
        assertEquals(9, CastWire.decodeFramePacket(CastWire.encodeFramePacket(idr, 9, true) + byteArrayOf(99), true).index)
        val plain = CastWire.decodeFramePacket(CastWire.encodeFramePacket(idr, 9, false) + byteArrayOf(99), false)
        assertEquals(-1, plain.index); assertContentEquals(idr, plain.frame)
        assertEquals(-1, CastWire.decodeFramePacket(byteArrayOf(0, 0, 0, 0), true).index)
        assertEquals(-1, CastWire.decodeFramePacket(byteArrayOf(0, 0, 0, 0, 9, 0, 0, 0), true).index)
        assertEquals(9, CastWire.decodeFramePacket(byteArrayOf(4, 0, 0, 0, 9, 0, 0, 0), true).index)
        assertFailsWith<IllegalArgumentException> { CastWire.decodeFramePacket(byteArrayOf(1, 0, 0, 0, 0), true) }
        assertFailsWith<IllegalArgumentException> { CastWire.decodeFramePacket(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x7f), false) }
        assertFailsWith<IllegalArgumentException> { CastWire.decodeFramePacket(byteArrayOf(1, 0, 0, 2), false) }
    }

    @Test fun captureConfigOffsetsAndEncoderReply() {
        val body = ByteArray(30).also { it[0] = 0x20; it[1] = 3; it[2] = 0xe0.toByte(); it[3] = 1; it[4] = 30; it[22] = 0x20; it[29] = 1 }
        val config = CastWire.CaptureConfig.parse(body)
        assertEquals(800, config.width); assertEquals(480, config.height); assertEquals(30, config.fps)
        assertEquals(2, config.encoder); assertEquals(2097152, config.bitrate); assertEquals(true, config.extended)
        assertContentEquals(body, CastWire.CaptureConfig.build(800, 480, 30, 0, 2097152, true))
        assertContentEquals(byteArrayOf(2, 0, 0, 0, 0x20, 3, 0xe0.toByte(), 1, 1), CastWire.CaptureConfig.encoderReply(2, 800, 480, true))
        assertFailsWith<IllegalArgumentException> { CastWire.CaptureConfig.parse(ByteArray(29)) }
        assertFailsWith<IllegalArgumentException> { CastWire.CaptureConfig.parse(CastWire.CaptureConfig.build(15, 480, 30, 2, 1, false)) }
        assertFailsWith<IllegalArgumentException> { CastWire.CaptureConfig.parse(CastWire.CaptureConfig.build(800, 15, 30, 2, 1, false)) }
        val boundary = CastWire.CaptureConfig.parse(CastWire.CaptureConfig.build(65535, 16, 60, 2, 3 * CastWire.DEFAULT_BITRATE, false).also { it[29] = 2 })
        assertEquals(65535, boundary.width); assertEquals(16, boundary.height); assertEquals(true, boundary.extended)
        assertEquals(true, CastWire.CaptureConfig.parse(CastWire.CaptureConfig.build(16, 65535, 30, 2, 1, false)
            .also { it[29] = 0xff.toByte() }).extended)
        assertEquals(65535, CastWire.CaptureConfig.parse(CastWire.CaptureConfig.build(16, 65535, 30, 2, 1, false) + byteArrayOf(7)).height)
    }
}
