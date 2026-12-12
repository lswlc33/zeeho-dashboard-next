package io.github.lswlc33.zeehowebnext

import kotlin.math.abs

private var assertions = 0
private fun ok(value: Boolean, label: String) { assertions++; check(value) { label } }
private fun near(actual: Double?, expected: Double, label: String) = ok(actual != null && abs(actual - expected) < 0.00001, label + ": " + actual)
private fun ByteArray.put16(at: Int, value: Int, be: Boolean = false) { this[at] = (if (be) value ushr 8 else value).toByte(); this[at + 1] = (if (be) value else value ushr 8).toByte() }
private fun ByteArray.put32(at: Int, value: Int, be: Boolean = false) { if (be) { put16(at, value ushr 16, true); put16(at + 2, value, true) } else { put16(at, value); put16(at + 2, value ushr 16) } }
private fun checksum(bytes: ByteArray, from: Int = 0, to: Int = bytes.size, polynomial: Int = 0xA001): Int {
    var value = 0xFFFF
    for (at in from until to) { value = value xor (bytes[at].toInt() and 255); repeat(8) { value = if (value and 1 != 0) (value ushr 1) xor polynomial else value ushr 1 } }
    return value and 0xFFFF
}
private fun modbus(payload: ByteArray, slave: Int = 1): ByteArray = ByteArray(payload.size + 5).also {
    it[0] = slave.toByte(); it[1] = 3; it[2] = payload.size.toByte(); payload.copyInto(it, 3)
    it.put16(it.size - 2, checksum(it, 0, it.size - 2))
}
private fun jbd(command: Int, payload: ByteArray, status: Int = 0): ByteArray = ByteArray(payload.size + 7).also {
    it[0] = 0xDD.toByte(); it[1] = command.toByte(); it[2] = status.toByte(); it[3] = payload.size.toByte(); payload.copyInto(it, 4)
    val sum = (2 until it.size - 3).sumOf { i -> it[i].toInt() and 255 }
    it.put16(it.size - 3, -sum and 0xFFFF, true); it[it.lastIndex] = 0x77
}
private fun jk(command: Int, body: ByteArray = ByteArray(300)): ByteArray = body.copyOf().also {
    byteArrayOf(0x55, 0xAA.toByte(), 0xEB.toByte(), 0x90.toByte()).copyInto(it); it[4] = command.toByte()
    it[it.lastIndex] = ((0 until it.lastIndex).sumOf { i -> it[i].toInt() and 255 } and 255).toByte()
}
private fun ant(payload: ByteArray): ByteArray = ByteArray(payload.size + 10).also {
    it[0] = 0x7E; it[1] = 0xA1.toByte(); it[2] = 0x11; it[5] = payload.size.toByte(); payload.copyInto(it, 6)
    it.put16(it.size - 4, checksum(it, 1, it.size - 4)); it[it.size - 2] = 0xAA.toByte(); it[it.lastIndex] = 0x55
}
private fun lanbao(payload: ByteArray, echo: Int = 1): ByteArray = ByteArray(payload.size + 19).also {
    it[0] = 0xFA.toByte(); it[1] = 0x50; it[4] = 0x15; it[13] = echo.toByte(); payload.copyInto(it, 16)
    it.put16(it.size - 3, checksum(it, 0, it.size - 3, 0xC328), true); it[it.lastIndex] = 0xE5.toByte()
}
private fun protocol(family: ExternalFamily, secret: String? = null) = ExternalDeviceProtocol.forFamily(family, secret)!!
private fun one(protocol: ExternalDeviceProtocol, frame: ByteArray): ExternalReading = protocol.onNotification(frame).single()
private fun fragmented(protocol: ExternalDeviceProtocol, frame: ByteArray): List<ExternalReading> = frame.flatMap { protocol.onNotification(byteArrayOf(it)) }
private fun corrupt(frame: ByteArray): ByteArray = frame.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x40).toByte() }

// All payloads below are synthetic protocol fixtures, never device captures.
private fun antExtension(kind: Int, index: Int, payload: ByteArray = byteArrayOf()): ByteArray = ByteArray(payload.size + 6).also {
    it[0] = kind.toByte(); it.put16(1, index); it[3] = payload.size.toByte(); payload.copyInto(it, 4)
    it.put16(it.size - 2, checksum(it, 0, it.size - 2))
}
private fun antExtended(payload: ByteArray, vararg extensions: ByteArray): ByteArray =
    extensions.fold(ant(payload).copyOf(payload.size + 8)) { frame, extension -> frame + extension } + byteArrayOf(0xAA.toByte(), 0x55)
private fun antLegacy(payload: ByteArray = ByteArray(134)): ByteArray = ByteArray(140).also {
    require(payload.size == 134)
    byteArrayOf(0xAA.toByte(), 0x55, 0xAA.toByte(), 0xFF.toByte()).copyInto(it)
    payload.copyInto(it, 4); it.put16(138, (4 until 138).sumOf { at -> it[at].toInt() and 255 } and 0xFFFF, true)
}
private fun antFramingContract(live: ByteArray) {
    val base = ant(live)
    fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    // Independently calculated from the native CRC/checksum rules; no APK/native execution claimed.
    val emptyGolden = hex("7EA1110000009CE5AA55")
    val extensionGolden = hex("7EA1110000009CE5FEEFBE007199FF3412007D5EAA55")
    ok(AntExternalFrameBuffer().feed(emptyGolden).single().bytes.contentEquals(emptyGolden), "ant fixed empty golden")
    for (split in 0..extensionGolden.size) {
        val raw = AntExternalFrameBuffer()
        val before = raw.feed(extensionGolden.copyOf(split))
        ok(before.size == if (split == extensionGolden.size) 1 else 0, "ant fixed extension golden waits $split")
        val parsed = (before + raw.feed(extensionGolden.copyOfRange(split, extensionGolden.size))).single()
        ok(parsed.bytes.contentEquals(extensionGolden) && parsed.index == 0x1234, "ant fixed extension golden index $split")
    }
    val legacyGolden = hex("AA55AAFF" + "FF".repeat(134) + "857A")
    ok(AntExternalFrameBuffer().feed(legacyGolden).single().isLegacy, "ant fixed legacy unsigned BE checksum golden")
    ok(AntExternalFrameBuffer().feed(legacyGolden.copyOf().also { it[it.lastIndex] = 0x7B }).isEmpty(), "ant fixed legacy bad checksum golden")
    ok(protocol(ExternalFamily.ANT).onNotification(emptyGolden + extensionGolden + legacyGolden).isEmpty(), "ant framing goldens cannot fabricate readings")
    val nestedExtension = antExtended(live, antExtension(0xFE, 0, base))
    val nestedExtensionParser = AntExternalFrameBuffer()
    ok(nestedExtensionParser.feed(nestedExtension.copyOf(nestedExtension.size - 1)).isEmpty(), "ant validated main frame owns incomplete extension payload")
    ok(nestedExtensionParser.feed(nestedExtension.takeLast(1).toByteArray()).single().hasExtensions, "ant nested extension completes once at outer tail")
    ok(protocol(ExternalFamily.ANT).onNotification(nestedExtension).isEmpty(), "ant extension payload cannot inject live samples")
    val nestedMain = ant(ByteArray(255).also { base.copyInto(it, 12) }).also {
        it[2] = 0x12; it.put16(3, 1); it.put16(it.size - 4, checksum(it, 1, it.size - 4))
    }
    val mainParser = AntExternalFrameBuffer()
    val mainFrames = nestedMain.flatMap { mainParser.feed(byteArrayOf(it)) }
    ok(mainFrames.size == 1 && mainFrames.single().bytes.contentEquals(nestedMain), "ant main payload owns embedded valid new frame")
    ok(protocol(ExternalFamily.ANT).onNotification(nestedMain).isEmpty(), "ant embedded main bytes cannot bypass opcode/address gates")
    val nestedBadMain = nestedMain.copyOf().also { it[it.size - 4] = (it[it.size - 4].toInt() xor 1).toByte() }
    val nestedBadExtension = nestedExtension.copyOf().also { it[it.size - 4] = (it[it.size - 4].toInt() xor 1).toByte() }
    val nestedBadLegacy = antLegacy(ByteArray(134).also { base.copyInto(it, 6) }).also { it[139] = (it[139].toInt() xor 1).toByte() }
    for (invalid in listOf(nestedBadMain, nestedBadExtension, nestedBadLegacy)) {
        val raw = AntExternalFrameBuffer()
        ok(raw.feed(invalid).isEmpty(), "ant invalid outer frame cannot expose embedded raw frame")
        ok(raw.feed(base).single().bytes.contentEquals(base), "ant recovers after discarding invalid outer frame")
        val p = protocol(ExternalFamily.ANT)
        ok(p.onNotification(invalid).isEmpty(), "ant invalid outer frame cannot inject telemetry")
        ok(p.onNotification(base).size == 1, "ant independent live frame recovers after bad outer frame")
    }
    val fe = antExtension(0xFE, 0x5678, byteArrayOf(1, 2))
    val ff = antExtension(0xFF, 0x1234, byteArrayOf(3))
    val extended = antExtended(live, ff, fe)
    val legacy = antLegacy(ByteArray(134) { (it * 7).toByte() })
    for ((label, frame) in listOf("base" to base, "extended" to extended, "legacy" to legacy)) {
        for (split in 0..frame.size) {
            val raw = AntExternalFrameBuffer()
            val before = raw.feed(frame.copyOfRange(0, split))
            ok(before.size == if (split == frame.size) 1 else 0, "ant $label waits through split $split")
            val frames = before + raw.feed(frame.copyOfRange(split, frame.size))
            ok(frames.size == 1 && frames.single().bytes.contentEquals(frame), "ant $label exact split $split")
        }
        val raw = AntExternalFrameBuffer()
        val frames = frame.flatMap { raw.feed(byteArrayOf(it)) }
        ok(frames.size == 1 && frames.single().bytes.contentEquals(frame), "ant $label bytewise")
        ok(raw.feed(byteArrayOf()).isEmpty(), "ant $label consumed exactly once")
    }
    for (split in 0..base.size) {
        val p = protocol(ExternalFamily.ANT)
        val first = p.onNotification(base.copyOfRange(0, split))
        ok(first.size == if (split == base.size) 1 else 0, "ant telemetry waits for full tail split $split")
        ok((first + p.onNotification(base.copyOfRange(split, base.size))).size == 1, "ant telemetry split $split")
    }
    val rawBase = AntExternalFrameBuffer().feed(base).single()
    ok(!rawBase.isLegacy && !rawBase.hasExtensions && rawBase.index == null, "ant base metadata")
    val rawExtended = AntExternalFrameBuffer().feed(extended).single()
    ok(!rawExtended.isLegacy && rawExtended.hasExtensions && rawExtended.index == 0x1234, "ant FE preserves preceding FF index")
    ok(AntExternalFrameBuffer().feed(antExtended(live, fe)).single().index == null, "ant FE does not create index")
    ok(AntExternalFrameBuffer().feed(antExtended(live, ff, antExtension(0xFF, 0xABCD))).single().index == 0xABCD, "ant last FF index wins")
    val rawLegacy = AntExternalFrameBuffer().feed(legacy).single()
    ok(rawLegacy.isLegacy && !rawLegacy.hasExtensions && rawLegacy.index == null, "ant legacy separate format")
    ok(protocol(ExternalFamily.ANT).onNotification(extended).isEmpty(), "ant extension semantics do not publish live values")
    ok(protocol(ExternalFamily.ANT).onNotification(legacy).isEmpty(), "ant legacy units remain unknown")
    val nested = antLegacy(ByteArray(134).also { base.copyInto(it, 6) })
    val nestedParser = AntExternalFrameBuffer()
    ok(nestedParser.feed(nested.copyOf(nested.size - 1)).isEmpty(), "ant legacy payload cannot emit nested new frame")
    ok(nestedParser.feed(nested.takeLast(1).toByteArray()).single().isLegacy, "ant nested bytes stay inside legacy")
    ok(protocol(ExternalFamily.ANT).onNotification(nested).isEmpty(), "ant embedded new frame cannot become telemetry")
    val badTail = base.copyOf().also { it[it.lastIndex] = 0x54 }
    val badMainCrc = base.copyOf().also { it[it.size - 4] = (it[it.size - 4].toInt() xor 1).toByte() }
    val badExtensionCrc = extended.copyOf().also { it[base.size - 2 + ff.size - 1] = (it[base.size - 2 + ff.size - 1].toInt() xor 1).toByte() }
    val badLegacySum = legacy.copyOf().also { it[138] = (it[138].toInt() xor 1).toByte() }
    val wrongLegacyHeader = legacy.copyOf().also { it[3] = 0xFE.toByte() }
    val invalidExtensionTag = extended.copyOf().also { it[base.size - 2] = 0xFD.toByte() }
    val oversized = antExtended(ByteArray(255), antExtension(0xFE, 0, ByteArray(244)))
    ok(oversized.size == 515, "ant synthetic frame exceeds native 512-byte bound")
    for ((label, invalid) in listOf("tail" to badTail, "main CRC" to badMainCrc, "extension CRC" to badExtensionCrc,
        "legacy sum" to badLegacySum, "legacy header" to wrongLegacyHeader, "extension tag" to invalidExtensionTag, "overflow" to oversized)) {
        val raw = AntExternalFrameBuffer()
        ok(raw.feed(invalid).isEmpty(), "ant rejects $label")
        ok(raw.feed(base).single().bytes.contentEquals(base), "ant recovers after $label")
        val p = protocol(ExternalFamily.ANT)
        ok(p.onNotification(invalid).isEmpty(), "ant invalid $label has no telemetry")
        near(p.onNotification(base).single().voltage, 66.0, "ant telemetry recovers after $label")
    }
    val maximum = antExtended(ByteArray(255), antExtension(0xFE, 0, ByteArray(241)))
    ok(maximum.size == 512 && AntExternalFrameBuffer().feed(maximum).single().bytes.contentEquals(maximum), "ant accepts exact native 512-byte bound")
    val noise = ByteArray(4096) { 0x13 }
    val combined = AntExternalFrameBuffer().feed(noise + legacy + extended + base + base)
    ok(combined.size == 4 && combined[0].isLegacy && combined[1].hasExtensions, "ant bounded noise and mixed merged frames")
    ok(protocol(ExternalFamily.ANT).onNotification(noise + legacy + extended + base + base).size == 2, "ant mixed frames publish only two live samples")
    for (frame in listOf(base, extended, legacy)) {
        val raw = AntExternalFrameBuffer()
        raw.feed(frame.copyOf(frame.size - 2)); raw.reset()
        ok(raw.feed(frame.takeLast(2).toByteArray()).isEmpty(), "ant raw reset drops partial frame")
        ok(raw.feed(base).size == 1, "ant raw reset recovers")
        val p = protocol(ExternalFamily.ANT)
        p.onNotification(frame.copyOf(frame.size - 2)); p.reset()
        ok(p.onNotification(frame.takeLast(2).toByteArray()).isEmpty(), "ant telemetry reset drops partial frame")
        ok(p.onNotification(base).size == 1, "ant telemetry reset recovers")
    }
    for (command in listOf(0x12, 0x01)) {
        val other = base.copyOf().also { it[2] = command.toByte(); it.put16(it.size - 4, checksum(it, 1, it.size - 4)) }
        ok(AntExternalFrameBuffer().feed(other).size == 1, "ant raw preserves non-realtime opcode")
        ok(protocol(ExternalFamily.ANT).onNotification(other).isEmpty(), "ant non-realtime opcode not metrics")
    }
    val indexed = base.copyOf().also { it.put16(3, 1); it.put16(it.size - 4, checksum(it, 1, it.size - 4)) }
    ok(protocol(ExternalFamily.ANT).onNotification(indexed).isEmpty(), "ant nonzero address not metrics")
}

fun main() {
    ok(ExternalDeviceIdentity.matchName("BlueBabe synthetic") == ExternalFamily.LANBAO, "blue meter")
    ok(ExternalDeviceIdentity.matchName("蓝宝电量计") == ExternalFamily.LANBAO, "lanbao zh name")
    ok(ExternalDeviceIdentity.matchName("Bluetooth Speaker") == ExternalFamily.UNKNOWN, "bluetooth not lanbao")
    ok(ExternalDeviceIdentity.matchName("Gotion synthetic") == ExternalFamily.GUOXUAN, "guoxuan name")
    ok(ExternalDeviceIdentity.matchName("国轩锂电") == ExternalFamily.GUOXUAN, "guoxuan zh name")
    ok(ExternalDeviceIdentity.matchName("EM2APP synthetic") == ExternalFamily.LUXING, "luxing")
    ok(ExternalDeviceIdentity.matchName("BT37") == ExternalFamily.YANYANG, "numeric BT")
    ok(ExternalDeviceIdentity.matchName("BT audio") == ExternalFamily.UNKNOWN, "generic BT")
    ok(ExternalDeviceIdentity.matchName("HBB123SOC100") == ExternalFamily.XIAOHA, "xiaoha valid synthetic")
    ok(ExternalDeviceIdentity.matchName("HBB123SOC101") == ExternalFamily.UNKNOWN, "invalid SOC")
    ok(ExternalDeviceIdentity.excludesController("CJ01 synthetic"), "controller excluded")
    ok(ExternalDeviceIdentity.matchName("CJ01 synthetic") == ExternalFamily.UNKNOWN, "controller not BMS")
    ok(ExternalDeviceIdentity.serviceHints(listOf("FFE0")).isEmpty(), "shared UUID not brand")
    ok(ExternalDeviceIdentity.serviceHints(listOf("FFE0"), listOf(0x0B65)) == setOf(ExternalFamily.JIKONG), "JK manufacturer hint")
    ok(ExternalDeviceIdentity.serviceHints(listOf("0000ff00-0000-1000-8000-00805f9b34fb")) == setOf(ExternalFamily.JBD), "full UUID hint")
    ok(ExternalDeviceIdentity.serviceHints(listOf("726E")) == setOf(ExternalFamily.GUOXUAN), "guoxuan 726E hint")
    ok(ExternalDeviceIdentity.gattProfiles(ExternalFamily.LANBAO).size >= 3, "lanbao multi-channel fallback")
    ok(ExternalDeviceIdentity.gattProfiles(ExternalFamily.GUOXUAN).first().discoverByProperties, "guoxuan 726E property discovery")
    ok(ExternalDeviceIdentity.gattProfiles(ExternalFamily.MINGTANG).single().discoverByProperties, "mingtang FA00 property discovery")
    for (family in ExternalFamily.entries) {
        ok((ExternalDeviceProtocol.forFamily(family) != null) == family.supportsConnection, "supported factory " + family)
        if (!family.supportsConnection) ok(ExternalDeviceIdentity.gattProfiles(family).isEmpty(), "unsupported no GATT")
        if (family.supportsConnection) {
            val p = protocol(family, "102938") // synthetic test-only match bytes, not a device credential.
            val queries = p.initialFrames() + (1..12).flatMap { p.nextPollFrames() }
            ok(queries.all { it.size <= 20 }, "default MTU request " + family)
            for (query in queries) when (family) {
                ExternalFamily.ANT -> ok(query.joinToString("") { "%02x".format(it.toInt() and 255) } == "7ea1010000f55862aa55", "ant exact read")
                ExternalFamily.LANBAO -> ok(query.size == 19 && query[4].toInt() == 0x15 && query[13].toInt() in 1..2, "lan readonly tables")
                ExternalFamily.LUXING, ExternalFamily.YANYANG -> ok(query.size == 8 && query[1].toInt() == 3 && checksum(query, 0, 6) == ((query[6].toInt() and 255) or ((query[7].toInt() and 255) shl 8)), "modbus readonly CRC")
                ExternalFamily.JBD, ExternalFamily.GUOXUAN -> ok(query.size == 7 && query[1] == 0xA5.toByte() && query[2].toInt() in 3..4, "jbd/guoxuan reads only")
                ExternalFamily.JIKONG -> ok(query.size == 20 && (query[4].toInt() and 255) in setOf(0x96, 0x97), "jk reads only")
                ExternalFamily.MINGTANG -> ok(query.decodeToString() == "stateread", "mingtang stateread only")
                ExternalFamily.YADI -> ok(query.size == 14 && query.decodeToString().startsWith("F403"), "yadi F403 hex read only")
                else -> error("Unsupported family issued packet")
            }
        }
    }
    val meter = protocol(ExternalFamily.LANBAO, "102938")
    ok(protocol(ExternalFamily.LANBAO).initialFrames().isEmpty(), "missing secret no initial")
    ok(protocol(ExternalFamily.LANBAO).nextPollFrames().isEmpty(), "missing secret does not send")
    ok(protocol(ExternalFamily.LANBAO, "invalid").nextPollFrames().isEmpty(), "invalid secret does not send")
    ok(protocol(ExternalFamily.LANBAO, "18:21:A3:3B:45:56").initialFrames().single().size == 19, "lanbao colon-separated hex secret")
    ok(meter.initialFrames().single().size == 19, "lanbao immediate initial frame")
    val lanQuery = meter.nextPollFrames().single()
    ok(lanQuery.size == 19 && checksum(lanQuery, 0, 16, 0xC328) == ((lanQuery[16].toInt() and 255) shl 8 or (lanQuery[17].toInt() and 255)), "lan request CRC")
    val table = ByteArray(111).also { it.put16(0, 6800, true); it.put32(2, 250, true); it[14] = 29; it.put32(19, 170, true); it.put16(86, 0, true) }
    val lan = lanbao(table, 2) // Echo table id intentionally differs: actual validated size determines table.
    val reading = fragmented(meter, lan).single()
    near(reading.voltage, 68.0, "lan voltage"); near(reading.current, -2.5, "lan current normalized"); near(reading.power, -170.0, "lan power normalized")
    near(reading.deltaVoltage, 0.0, "lan zero difference"); near(reading.temperature, 29.0, "lan temperature")
    ok(reading.chargeState == ExternalChargeState.CHARGING, "lan state")
    ok(meter.onNotification(corrupt(lan)).isEmpty(), "lan CRC reject")
    ok(meter.onNotification(lanbao(ByteArray(134))).isEmpty(), "lan info not fake live")
    ok(meter.onNotification(lanbao(ByteArray(111))).isEmpty(), "lan zero voltage rejected")
    ok(meter.onNotification(byteArrayOf(0xFA.toByte(), 0x50, 0, 0, 0x15) + lan + lan).size == 2, "lan noise concat recovery")
    meter.onNotification(lan.copyOfRange(0, 40)); meter.reset()
    ok(meter.onNotification(lan.copyOfRange(40, lan.size)).isEmpty(), "lan reset fragment")
    val lux = protocol(ExternalFamily.LUXING)
    val data = ByteArray(108).also {
        it[0] = 2; it[7] = 2; it[8] = 65; it[9] = 70
        it.put16(20, -200); it.put32(22, 64000); it.put32(26, -300)
        it.put16(30, 3200); it.put16(32, 3210); it.put16(92, 3210); it.put16(94, 3200)
    }
    val luxFrame = modbus(data)
    val luxReading = fragmented(lux, luxFrame).single()
    ok(luxReading.chargeState == ExternalChargeState.CHARGING, "lux negative current reports charging")
    near(luxReading.voltage, 64.0, "lux voltage"); near(luxReading.current, -3.0, "lux current"); near(luxReading.power, 200.0, "lux power")
    near(luxReading.deltaVoltage, 0.01, "lux delta"); near(luxReading.temperature, 30.0, "lux max temperature")
    val luxDischarging = one(lux, modbus(data.copyOf().also { it.put32(26, 300) }))
    near(luxDischarging.current, 3.0, "lux positive current"); ok(luxDischarging.chargeState == ExternalChargeState.DISCHARGING, "lux positive current reports discharging")
    val luxIdle = one(lux, modbus(data.copyOf().also { it.put32(26, 0) }))
    near(luxIdle.current, 0.0, "lux zero current"); ok(luxIdle.chargeState == ExternalChargeState.IDLE, "lux zero current remains idle")
    ok(lux.onNotification(corrupt(luxFrame)).isEmpty(), "lux CRC reject")
    ok(lux.onNotification(byteArrayOf(1, 3, 178.toByte()) + luxFrame + luxFrame).size == 2, "lux fake long prefix and merged frames")
    val exception = byteArrayOf(1, 0x83.toByte(), 2, 0, 0).also { it.put16(3, checksum(it, 0, 3)) }
    ok(lux.onNotification(exception).isEmpty(), "lux exception not data")
    val sentinel = data.copyOf().also { it.put32(22, -1); it.put32(26, Int.MAX_VALUE); it.put16(20, 0x7FFF); it[7] = 0; it.put16(92, 0xFFFF); it.put16(94, 0xFFFF) }
    val noValue = one(lux, modbus(sentinel))
    ok(noValue.voltage == null && noValue.current == null && noValue.power == null && noValue.temperature == null && noValue.chargeState == null, "lux missing not zero/idle")
    ok(lux.onNotification(modbus(ByteArray(90))).isEmpty(), "lux relay info not total voltage")
    val a = protocol(ExternalFamily.ANT)
    val live = ByteArray(104).also {
        it[1] = 2; it[2] = 1; it[3] = 2; it.put16(28, 3300); it.put16(30, 3301); it.put16(32, 28)
        it.put16(34, -40); it.put16(36, -40); it.put16(38, 6600); it.put16(40, -20); it.put32(62, -132); it.put16(82, 1)
    }
    val completeAntFrame = ant(live)
    val waitingAnt = protocol(ExternalFamily.ANT)
    ok(waitingAnt.onNotification(completeAntFrame.copyOf(completeAntFrame.size - 2)).isEmpty(), "ant waits for AA55 after CRC")
    ok(waitingAnt.onNotification(completeAntFrame.takeLast(2).toByteArray()).size == 1, "ant emits once after AA55")
    antFramingContract(live)
    val ar = fragmented(a, completeAntFrame).single()
    near(ar.voltage, 66.0, "ant voltage"); near(ar.current, -2.0, "ant signed current"); near(ar.power, -132.0, "ant signed power")
    near(ar.deltaVoltage, 0.001, "ant delta"); near(ar.temperature, 28.0, "ant sensor")
    ok(ar.chargeState == ExternalChargeState.CHARGING, "ant state code")
    ok(a.onNotification(corrupt(ant(live))).isEmpty(), "ant CRC reject")
    val falseLength = byteArrayOf(0x7E, 0xA1.toByte(), 0x11, 0, 0, 245.toByte()) + ant(live) + ant(live)
    ok(a.onNotification(falseLength).isEmpty(), "ant false length cannot turn declared payload into live frames")
    ok(a.onNotification(ByteArray(255 - falseLength.size)).isEmpty(), "ant false length is discarded at its bounded declaration")
    ok(a.onNotification(ant(live) + ant(live)).size == 2, "ant valid merged frames recover after bounded false length")
    ok(a.onNotification(ant(live.copyOf(25))).isEmpty(), "ant truncation reject")
    ok(a.onNotification(ant(live.also { it[1] = 5 })).single().chargeState == null, "ant fault not idle")
    val j = protocol(ExternalFamily.JBD)
    val basic = ByteArray(25).also { it.put16(0, 6400, true); it.put16(2, 100, true); it[21] = 2; it[22] = 1; it.put16(23, 2981, true) }
    val jr = fragmented(j, jbd(3, basic)).single()
    near(jr.current, -1.0, "jbd signed current"); near(jr.power, -64.0, "jbd calculated power"); near(jr.temperature, 25.0, "jbd kelvin")
    ok(jr.deltaVoltage == null, "jbd delta not known yet")
    val cellData = ByteArray(4).also { it.put16(0, 3200, true); it.put16(2, 3209, true) }
    val cellsOnly = one(j, jbd(4, cellData))
    near(cellsOnly.deltaVoltage, 0.009, "jbd cell delta")
    ok(cellsOnly.voltage == null && cellsOnly.current == null && cellsOnly.power == null && cellsOnly.temperature == null && cellsOnly.chargeState == null, "jbd cells patch cannot refresh cached live metrics")
    val noBasic = protocol(ExternalFamily.JBD)
    val cellOnlyAfterReset = one(noBasic, jbd(4, cellData))
    near(cellOnlyAfterReset.deltaVoltage, 0.009, "jbd cells useful without basic")
    ok(cellOnlyAfterReset.voltage == null && cellOnlyAfterReset.current == null && cellOnlyAfterReset.temperature == null, "jbd cells never fabricate live data")
    ok(j.onNotification(jbd(3, basic, 0x80)).isEmpty(), "jbd nonzero status")
    ok(j.onNotification(corrupt(jbd(3, basic))).isEmpty(), "jbd checksum reject")
    ok(j.onNotification(byteArrayOf(0xDD.toByte(), 3, 0, 240.toByte()) + jbd(3, basic) + jbd(3, basic)).size == 2, "jbd fake long prefix and merged frames")
    j.reset(); ok(one(j, jbd(4, cellData)).voltage == null, "jbd no stale basic across reset")
    val y = protocol(ExternalFamily.YANYANG)
    ok(y.onNotification(modbus(ByteArray(2), 4)).isEmpty(), "yy address not fake live")
    val summary = ByteArray(158).also { it[2] = 0x12; it[3] = 0x34; it[103] = 1; it[148] = 2; it.put32(124, 0x4D444253); it.put32(150, 65000); it.put32(154, 200) }
    val summaryReading = one(y, modbus(summary, 4))
    near(summaryReading.current, 2.0, "yy summary current")
    ok(summaryReading.deltaVoltage == null && summaryReading.temperature == null, "yy summary patch only live block fields")
    val status = ByteArray(160).also { it.put16(2, 3200); it.put16(4, 3210); it[66] = 65; it.put32(144, 1 shl 26) }
    val yr = fragmented(y, modbus(status, 4)).single()
    ok(yr.voltage == null && yr.current == null && yr.power == null, "yy status patch cannot refresh cached live metrics")
    near(yr.temperature, 25.0, "yy temp"); near(yr.deltaVoltage, 0.01, "yy delta")
    ok(yr.chargeState == ExternalChargeState.CHARGING, "yy state")
    val yyNextLive = one(y, modbus(summary, 4))
    near(yyNextLive.current, -2.0, "yy next measured current directed by confirmed state")
    near(yyNextLive.power, -130.0, "yy next measured power")
    ok(yyNextLive.temperature == null && yyNextLive.deltaVoltage == null, "yy live never refreshes status fields")
    ok(y.onNotification(modbus(summary, 5)).isEmpty(), "yy wrong slave")
    ok(y.onNotification(modbus(summary.copyOf().also { it.put32(124, 0) }, 4)).isEmpty(), "yy magic required")
    ok(y.onNotification(corrupt(modbus(status, 4))).isEmpty(), "yy CRC reject")
    val k = protocol(ExternalFamily.JIKONG)
    val info = ByteArray(300).also { "JK synthetic".encodeToByteArray().copyInto(it, 6); "V14.0".encodeToByteArray().copyInto(it, 30) }
    val klive = ByteArray(300).also { it.put16(6, 3200); it.put16(8, 3210); it.put32(70, 3); it.put32(150, 6410); it.put32(158, 2000); it[214] = 1; it.put16(144, 280) }
    ok(k.onNotification(jk(2, klive)).isEmpty(), "jk requires info")
    ok(k.onNotification(jk(3, info)).isEmpty(), "jk info not fake live")
    val kr = fragmented(k, jk(2, klive)).single()
    near(kr.voltage, 6.41, "jk voltage"); near(kr.current, -2.0, "jk current"); near(kr.power, -12.82, "jk power"); near(kr.temperature, 28.0, "jk temperature"); near(kr.deltaVoltage, 0.01, "jk delta")
    ok(k.onNotification(corrupt(jk(2, klive))).isEmpty(), "jk checksum reject")
    ok(k.onNotification(byteArrayOf(0x55, 0xAA.toByte(), 0xEB.toByte(), 0x90.toByte(), 2) + jk(2, klive) + jk(2, klive)).size == 2, "jk partial prefix and merged frames")
    k.reset(); k.onNotification(jk(3, info))
    val jk04 = ByteArray(300).also { it.put32(6, 3.2f.toRawBits()); it.put32(10, 3.21f.toRawBits()) }
    val balancer = one(k, jk(2, jk04))
    ok(balancer.current == null && balancer.power == null && balancer.temperature == null && balancer.chargeState == null, "jk04 absent fields stay unknown")
    near(balancer.voltage, 6.41, "jk04 sum")
    // 国轩兼容 JBD 只读
    val gx = protocol(ExternalFamily.GUOXUAN)
    near(one(gx, jbd(3, basic)).voltage, 64.0, "guoxuan jbd compat voltage")
    // 明唐 TLV 实时页（放电正、充电负）
    val mt = protocol(ExternalFamily.MINGTANG)
    fun mtTlv(tag: Int, value: ByteArray): ByteArray = byteArrayOf((tag ushr 8).toByte(), tag.toByte(), value.size.toByte()) + value
    val mtBody = mtTlv(10, byteArrayOf(0x19, 0x00)) + // 64.00 V
        mtTlv(13, byteArrayOf(0, 0, 0, 0)) +          // charge 0 mA
        mtTlv(15, byteArrayOf(0, 0, 0x07, 0xD0.toByte())) + // discharge 2000 mA -> +2.0 A
        mtTlv(4, byteArrayOf(0x0C, 0x80.toByte(), 0x0C, 0x8A.toByte())) + // 3.200V, 3.210V
        mtTlv(27, byteArrayOf(0x0A, 0xF0.toByte())) + // 28.00 C
        mtTlv(38, byteArrayOf(85))
    val mtSize = 6 + mtBody.size
    val mtFrame = byteArrayOf(0xE1.toByte(), 0x11, 0x00, 0x00, (mtSize ushr 8).toByte(), mtSize.toByte()) + mtBody + byteArrayOf(0x00)
    val mtReading = fragmented(mt, mtFrame).single()
    near(mtReading.voltage, 64.0, "mingtang voltage")
    near(mtReading.current, 2.0, "mingtang discharge current positive")
    near(mtReading.power, 128.0, "mingtang power")
    near(mtReading.deltaVoltage, 0.01, "mingtang delta")
    near(mtReading.temperature, 28.0, "mingtang temp")
    ok(mtReading.chargeState == ExternalChargeState.DISCHARGING, "mingtang discharge state")
    // 亚迪 F403 三块读取
    val yd = protocol(ExternalFamily.YADI)
    val ydPage = ByteArray(124).also {
        it.put16(20, 6450) // 64.50 V
        it[63] = 2
        it.put16(68, 3220); it.put16(70, 3230)
    }
    fun ydResp(slice: ByteArray): ByteArray {
        val raw = ByteArray(3 + slice.size + 2)
        raw[0] = 0xF4.toByte(); raw[1] = 3; raw[2] = slice.size.toByte()
        slice.copyInto(raw, 3)
        raw.put16(raw.size - 2, checksum(raw, 0, raw.size - 2))
        return raw.joinToString("") { "%02X".format(it.toInt() and 255) }.encodeToByteArray()
    }
    ok(yd.initialFrames().single().decodeToString().startsWith("F40310003C"), "yadi block 0")
    ok(yd.onNotification(ydResp(ydPage.copyOfRange(0, 60))).isEmpty(), "yadi waits block 1")
    ok(yd.nextPollFrames().single().decodeToString().startsWith("F403103C3B"), "yadi block 1")
    ok(yd.onNotification(ydResp(ydPage.copyOfRange(60, 119))).isEmpty(), "yadi waits block 2")
    ok(yd.nextPollFrames().single().decodeToString().startsWith("F403107705"), "yadi block 2")
    val ydReading = fragmented(yd, ydResp(ydPage.copyOfRange(119, 124))).single()
    near(ydReading.voltage, 64.5, "yadi voltage")
    near(ydReading.deltaVoltage, 0.01, "yadi delta")
    // 有效帧前的伪长帧/超长垃圾不应累积或永久卡死解析器。
    for (family in listOf(ExternalFamily.ANT, ExternalFamily.LUXING, ExternalFamily.JBD, ExternalFamily.GUOXUAN, ExternalFamily.JIKONG, ExternalFamily.MINGTANG, ExternalFamily.YADI)) protocol(family).onNotification(ByteArray(20000) { 0x7E })
    println("external protocol contract: " + assertions + " assertions passed (synthetic; no Bluetooth hardware)")
}
