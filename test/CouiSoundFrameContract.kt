package io.github.lswlc33.zeehowebnext

/**
 * 离线契约：CouiSoundFrame 必须能逐字节复现 2026-12-01 抓包里的音效帧结构。
 *
 * 断言用的都是抓包里的真实字节（不是推算值）：
 * - 音频帧头 ab cd 13 d1 1f 00 00 1f cc 05（audioNo=5、载荷 8140 字节时唯一确定）
 * - 应答帧 ab cd 93 01 00 00 94 cf（整帧 8 字节，成功结果码 0x00）
 * - 41 包分片：40×200 + 152 = 8152
 */
fun main() {
    // 1) 帧头必须与抓包逐字节一致：帧头只由 code/rawLen/载荷长度/audioNo 决定。
    val payload = ByteArray(8140) { (it * 31 + 7).toByte() }
    val frame = CouiSoundFrame.build(5, payload)
    check(frame.size == 8152) { "frame size ${frame.size}" }
    val header = frame.copyOfRange(0, 10).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    check(header == "abcd13d11f00001fcc05") { "header $header" }
    println("PASS captured header reproduced: $header")

    // 2) 帧长关系：rawLen = 5（body 前缀）+ 载荷。
    val rawLen = (frame[3].toInt() and 0xFF) or ((frame[4].toInt() and 0xFF) shl 8)
    check(rawLen == 8145) { "rawLen $rawLen" }
    check(frame.size == 5 + rawLen + 2) { "frame length vs rawLen" }

    // 3) 载荷原样落在 body 前缀之后。
    check(frame.copyOfRange(10, 8150).contentEquals(payload)) { "payload copy" }

    // 4) 校验与结束符：sum8(跳过 magic、到 body 结束)，末字节 0xCF。
    check((frame[8151].toInt() and 0xFF) == 0xCF) { "terminator" }
    check((frame[8150].toInt() and 0xFF) == CouiSoundFrame.checksum(frame, CouiSoundFrame.CHECKSUM_START, 8150)) { "checksum" }

    // 5) 分片：40 包 200 字节 + 末包 152 字节，顺序切开、无额外包头。
    val chunks = CouiSoundFrame.chunks(frame)
    check(chunks.size == 41) { "chunks ${chunks.size}" }
    chunks.forEachIndexed { index, chunk ->
        val expected = if (index < 40) 200 else 152
        check(chunk.size == expected) { "chunk $index size ${chunk.size}" }
    }
    val rejoined = chunks.fold(java.io.ByteArrayOutputStream()) { out, chunk -> out.write(chunk); out }.toByteArray()
    check(rejoined.contentEquals(frame)) { "chunks must rejoin to the exact frame" }
    println("PASS chunking: ${chunks.size} packets, last=${chunks.last().size}")

    // 6) 应答帧：抓包里的真实 8 字节必须被识别为成功，且结果码 0x00。
    val ack = byteArrayOf(0xab.toByte(), 0xcd.toByte(), 0x93.toByte(), 0x01, 0x00, 0x00, 0x94.toByte(), 0xcf.toByte())
    check(CouiSoundFrame.isSendSoundAck(ack)) { "captured ack rejected" }
    check(CouiSoundFrame.ackResult(ack) == 0) { "ack result ${CouiSoundFrame.ackResult(ack)}" }
    println("PASS captured ack accepted, result=0")

    // 7) 结束符/校验错一个字节就不能算成功 —— 不能把噪声通知当成功。
    val badTerminator = ack.clone(); badTerminator[7] = 0x00
    check(!CouiSoundFrame.isSendSoundAck(badTerminator)) { "terminator not enforced" }
    val badChecksum = ack.clone(); badChecksum[6] = 0x95.toByte()
    check(!CouiSoundFrame.isSendSoundAck(badChecksum)) { "checksum not enforced" }
    check(!CouiSoundFrame.isSendSoundAck(ByteArray(0))) { "empty accepted" }
    check(!CouiSoundFrame.isSendSoundAck(frame.copyOfRange(0, 8))) { "audio frame accepted as ack" }

    // 8) 边界：audioNo 超范围、载荷超长、空载荷都必须在构造前被拒。
    check(runCatching { CouiSoundFrame.build(256, payload) }.isFailure) { "audioNo 256 accepted" }
    check(runCatching { CouiSoundFrame.build(0, ByteArray(0)) }.isFailure) { "empty payload accepted" }
    check(runCatching { CouiSoundFrame.build(0, ByteArray(0xFFFF)) }.isFailure) { "oversized payload accepted" }
    println("PASS bounds enforced")
}
