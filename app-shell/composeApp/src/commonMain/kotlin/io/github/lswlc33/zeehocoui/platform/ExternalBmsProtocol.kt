/*
 * Protocol layouts and portions adapted from 麻衣BMS (ant_bms_open).
 * MIT License — Copyright (c) 2026 lswlc33
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package io.github.lswlc33.zeehocoui.platform

import kotlin.math.abs

public enum class ExternalBmsChargeState { CHARGING, DISCHARGING, IDLE }

public data class ExternalBmsReading(
    val voltage: Double? = null,
    val current: Double? = null,
    val power: Double? = null,
    val deltaVoltage: Double? = null,
    val temperature: Double? = null,
    val chargeState: ExternalBmsChargeState? = null,
)

public data class ExternalBmsGattProfile(
    val serviceUuid: String,
    val writeUuid: String = "",
    val notifyUuid: String = "",
    val discoverByProperties: Boolean = false,
)

/** 纯 KMP 外设名称与 GATT 通道识别（与 Android ExternalDeviceIdentity 同源）。 */
public object ExternalBmsIdentity {
    private val prefixes = listOf(
        "ANT" to DeviceExternalFamily.ANT,
        "YYBMS" to DeviceExternalFamily.YANYANG, "YY-" to DeviceExternalFamily.YANYANG, "彦阳" to DeviceExternalFamily.YANYANG,
        "JBD" to DeviceExternalFamily.JBD, "SP" to DeviceExternalFamily.JBD, "DB" to DeviceExternalFamily.JBD, "嘉佰达" to DeviceExternalFamily.JBD,
        "XIAOXIANG" to DeviceExternalFamily.JBD, "DP04S" to DeviceExternalFamily.JBD, "GJ-" to DeviceExternalFamily.JBD,
        "国轩" to DeviceExternalFamily.GUOXUAN, "GOTION" to DeviceExternalFamily.GUOXUAN, "GUOXUAN" to DeviceExternalFamily.GUOXUAN,
        "JK-" to DeviceExternalFamily.JIKONG, "JK_" to DeviceExternalFamily.JIKONG, "极空" to DeviceExternalFamily.JIKONG,
        "亚迪智电" to DeviceExternalFamily.YADI, "明唐" to DeviceExternalFamily.MINGTANG, "MINGTANG" to DeviceExternalFamily.MINGTANG,
        "星恒星蓝" to DeviceExternalFamily.XINGHENG, "星恒" to DeviceExternalFamily.XINGHENG, "XINGHENG" to DeviceExternalFamily.XINGHENG,
        "智霸锂电" to DeviceExternalFamily.ZHIBA, "智霸" to DeviceExternalFamily.ZHIBA, "闪充智行" to DeviceExternalFamily.SHANCHONG,
        "小哈锂电" to DeviceExternalFamily.XIAOHA, "小哈智电" to DeviceExternalFamily.XIAOHA,
        "BLUEBABE" to DeviceExternalFamily.LANBAO, "BLUE" to DeviceExternalFamily.LANBAO, "LB" to DeviceExternalFamily.LANBAO, "蓝宝" to DeviceExternalFamily.LANBAO,
        "EM2APP" to DeviceExternalFamily.LUXING,
    ).sortedByDescending { it.first.length }

    public fun excludesController(name: String?): Boolean = normalized(name).startsWith("CJ01")

    public fun matchName(name: String?): DeviceExternalFamily {
        val value = normalized(name)
        if (value.isEmpty() || excludesController(value)) return DeviceExternalFamily.UNKNOWN
        if (Regex("FD[0-9A-F]{6,}").matches(value)) return DeviceExternalFamily.YADI
        val soc = Regex("HBB[0-9]+SOC([0-9]{3})").matchEntire(value)?.groupValues?.get(1)?.toIntOrNull()
        if (soc != null && soc in 0..100) return DeviceExternalFamily.XIAOHA
        if (Regex("BT[0-9]+").matches(value)) return DeviceExternalFamily.YANYANG
        if (Regex("AP2[0-9]S.*").matches(value)) return DeviceExternalFamily.JBD
        if (value.startsWith("BLUETOOTH")) return DeviceExternalFamily.UNKNOWN
        return prefixes.firstOrNull { value.startsWith(it.first) }?.second ?: DeviceExternalFamily.UNKNOWN
    }

    public fun serviceHints(serviceUuids: List<String>, manufacturerIds: List<Int> = emptyList()): Set<DeviceExternalFamily> {
        val services = serviceUuids.map { normalizeUuid(it) }.toSet()
        return buildSet {
            if (normalizeUuid("FF00") in services) add(DeviceExternalFamily.JBD)
            if (normalizeUuid("726E") in services) add(DeviceExternalFamily.GUOXUAN)
            if (normalizeUuid("FEE9") in services) add(DeviceExternalFamily.YANYANG)
            if (normalizeUuid("FA00") in services) add(DeviceExternalFamily.MINGTANG)
            if (normalizeUuid("FFE0") in services && manufacturerIds.any { it == 0x0B65 || it == 0x4B4A }) add(DeviceExternalFamily.JIKONG)
        }
    }

    public fun gattProfiles(family: DeviceExternalFamily): List<ExternalBmsGattProfile> = when (family) {
        DeviceExternalFamily.ANT, DeviceExternalFamily.JIKONG -> listOf(profile("FFE0", "FFE1", "FFE1"))
        DeviceExternalFamily.LANBAO -> listOf(
            profile("FFE0", "FFE2", "FFE1"),
            profile("FFE0", "FFE1", "FFE1"),
            propertyProfile("FFE0"),
        )
        DeviceExternalFamily.LUXING -> listOf(
            profile("FFE0", "FFE2", "FFE1"),
            profile("FFE0", "FFE1", "FFE1"),
        )
        DeviceExternalFamily.JBD -> listOf(profile("FF00", "FF02", "FF01"), profile("FFE0", "FFE1", "FFE1"))
        DeviceExternalFamily.GUOXUAN -> listOf(
            propertyProfile("726E"),
            profile("FF00", "FF02", "FF01"),
            profile("FFE0", "FFE1", "FFE1"),
        )
        DeviceExternalFamily.YADI -> listOf(
            profile("6E400001-B5A3-F393-E0A9-E50E24DCCA9E", "6E400002-B5A3-F393-E0A9-E50E24DCCA9E", "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"),
        )
        DeviceExternalFamily.MINGTANG -> listOf(propertyProfile("FA00"))
        DeviceExternalFamily.YANYANG -> listOf(
            profile("FFE0", "FFE2", "FFE1"),
            profile("FEE9", "D44BC439-ABFD-45A2-B575-925416129600", "FEE1"),
            profile("FEE9", "8EC90001-F315-4F60-9FB8-838830DAEA50", "8EC90002-F315-4F60-9FB8-838830DAEA50"),
            profile("FFE0", "FFE1", "FFE1"),
        )
        else -> emptyList()
    }

    public fun normalizeUuid(value: String): String = normalized(value).let {
        when (it.length) {
            4 -> "0000" + it + "-0000-1000-8000-00805F9B34FB"
            8 -> it + "-0000-1000-8000-00805F9B34FB"
            else -> it
        }
    }

    private fun normalized(value: String?): String = value?.trim()?.uppercase().orEmpty()
    private fun profile(service: String, write: String, notify: String) = ExternalBmsGattProfile(normalizeUuid(service), normalizeUuid(write), normalizeUuid(notify))
    private fun propertyProfile(service: String) = ExternalBmsGattProfile(normalizeUuid(service), discoverByProperties = true)
}

/** 只包含读取命令。每次换连接须创建新实例或 reset；调用由独立 BLE 会话串行化。 */
public interface ExternalBmsProtocol {
    fun initialFrames(): List<ByteArray>
    fun nextPollFrames(): List<ByteArray>
    fun onNotification(bytes: ByteArray): List<ExternalBmsReading>
    fun reset()

    companion object {
        fun forFamily(family: DeviceExternalFamily, secret: String? = null): ExternalBmsProtocol? = when (family) {
            DeviceExternalFamily.ANT -> AntBmsProtocol()
            DeviceExternalFamily.YANYANG -> YanYangBmsProtocol()
            DeviceExternalFamily.JBD, DeviceExternalFamily.GUOXUAN -> JbdBmsProtocol()
            DeviceExternalFamily.JIKONG -> JikongBmsProtocol()
            DeviceExternalFamily.YADI -> YadiBmsProtocol()
            DeviceExternalFamily.MINGTANG -> MingtangBmsProtocol()
            DeviceExternalFamily.LANBAO -> LanBaoBmsProtocol(secret)
            DeviceExternalFamily.LUXING -> LuXingBmsProtocol()
            else -> null
        }
    }
}

/** 固定容量逐字节解帧；默认滑动重同步，可按协议隔离声明长度内的载荷与坏帧。 */
private class BmsFrameBuffer(
    capacity: Int,
    private val length: (ByteArray, Int, Int) -> Int,
    private val valid: (ByteArray, Int, Int) -> Boolean,
    private val resyncIncomplete: (ByteArray, Int) -> Boolean = { _, _ -> true },
    private val discardInvalidFrame: Boolean = false,
) {
    private val buffer = ByteArray(capacity)
    private var count = 0
    fun reset() { count = 0 }
    fun feed(bytes: ByteArray): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        for (byte in bytes) {
            if (count == buffer.size) discard(1)
            buffer[count++] = byte
            while (count > 0) {
                val size = length(buffer, 0, count)
                if (size < 0 || size > buffer.size) { discard(1); continue }
                if (size == 0 || count < size) {
                    if (!resyncIncomplete(buffer, count)) break
                    val next = (1 until count).firstOrNull { offset ->
                        val available = count - offset
                        val candidate = length(buffer, offset, available)
                        candidate > 0 && candidate <= available && valid(buffer, offset, candidate)
                    }
                    if (next != null) { discard(next); continue }
                    break
                }
                if (!valid(buffer, 0, size)) { discard(if (discardInvalidFrame) size else 1); continue }
                out += buffer.copyOfRange(0, size)
                discard(size)
            }
        }
        return out
    }
    private fun discard(size: Int) { buffer.copyInto(buffer, 0, size, count); count -= size }
}

private fun ByteArray.u8(at: Int): Int = this[at].toInt() and 255
private fun ByteArray.le16(at: Int): Int = u8(at) or (u8(at + 1) shl 8)
private fun ByteArray.be16(at: Int): Int = (u8(at) shl 8) or u8(at + 1)
private fun ByteArray.le32(at: Int): Int = le16(at) or (le16(at + 2) shl 16)
private fun ByteArray.be32(at: Int): Int = (be16(at) shl 16) or be16(at + 2)
private fun ByteArray.ule32(at: Int): Long = le32(at).toLong() and 0xFFFFFFFFL
private fun crc(bytes: ByteArray, from: Int, to: Int, polynomial: Int = 0xA001): Int {
    var result = 0xFFFF
    for (index in from until to) {
        result = result xor bytes.u8(index)
        repeat(8) { result = if (result and 1 != 0) (result ushr 1) xor polynomial else result ushr 1 }
    }
    return result and 0xFFFF
}
private fun modbusRead(slave: Int, register: Int, count: Int): ByteArray = byteArrayOf(
    slave.toByte(), 3, (register ushr 8).toByte(), register.toByte(), (count ushr 8).toByte(), count.toByte(), 0, 0,
).also { val checksum = crc(it, 0, 6); it[6] = checksum.toByte(); it[7] = (checksum ushr 8).toByte() }
private fun state(current: Double?, deadband: Double): ExternalBmsChargeState? = current?.let {
    when { it < -deadband -> ExternalBmsChargeState.CHARGING; it > deadband -> ExternalBmsChargeState.DISCHARGING; else -> ExternalBmsChargeState.IDLE }
}
private fun delta(cells: List<Double>): Double? = if (cells.size >= 2) cells.maxOrNull()!! - cells.minOrNull()!! else null
private fun maxTemperature(temperatures: List<Double>): Double? = temperatures.maxOrNull()
private fun modbusBuffer(lengths: Set<Int>, acceptsSlave: (Int) -> Boolean) = BmsFrameBuffer(260,
    length = { b, at, n ->
        when {
            !acceptsSlave(b.u8(at)) -> -1
            n < 2 -> 0
            b.u8(at + 1) == 0x83 -> 5
            b.u8(at + 1) != 3 -> -1
            n < 3 -> 0
            b.u8(at + 2) !in lengths -> -1
            else -> b.u8(at + 2) + 5
        }
    }, valid = { b, at, n -> crc(b, at, at + n - 2) == b.le16(at + n - 2) })

private class LanBaoBmsProtocol(secret: String?) : ExternalBmsProtocol {
    private val matching = secret?.trim()?.replace(" ", "")?.replace(":", "")?.replace("-", "")?.let { value ->
        when {
            value.length == 6 && value.all { it in '0'..'9' } -> ByteArray(6) { (value[it] - '0').toByte() }
            value.length == 12 && value.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' } ->
                ByteArray(6) { value.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
            else -> null
        }
    }
    private var poll = 0
    private val buffer = BmsFrameBuffer(153,
        length = { b, at, n ->
            when {
                b.u8(at) != 0xFA -> -1
                n < 2 -> 0
                b.u8(at + 1) != 0x50 -> -1
                n < 5 -> 0
                b.u8(at + 4) != 0x15 -> -1
                n < 130 -> 0
                else -> {
                    val preferred = if (b.u8(at + 13) == 2) 153 else 130
                    val fallback = if (preferred == 130) 153 else 130
                    when {
                        n >= preferred && validFrame(b, at, preferred) -> preferred
                        n >= fallback && validFrame(b, at, fallback) -> fallback
                        n >= 153 -> -1
                        else -> 0
                    }
                }
            }
        }, valid = { b, at, n -> validFrame(b, at, n) })
    override fun initialFrames(): List<ByteArray> = if (matching == null) emptyList() else listOf(readTable(1))
    override fun nextPollFrames(): List<ByteArray> {
        if (matching == null) return emptyList()
        poll++
        return listOf(readTable(if (poll % 5 == 0) 2 else 1))
    }
    override fun reset() { buffer.reset(); poll = 0 }
    override fun onNotification(bytes: ByteArray): List<ExternalBmsReading> {
        if (matching == null) return emptyList()
        return buffer.feed(bytes).mapNotNull { frame ->
            // 表2是设备资料；不能用其中中继保护板身份或标称值覆盖实测主数据。
            if (frame.size != 130) return@mapNotNull null
            val data = frame.copyOfRange(16, 127)
            val voltage = data.be16(0) / 100.0
            val soc = data.be16(6) / 10
            if (voltage <= 0.0 || voltage > 650.0 || soc > 100) return@mapNotNull null
            val current = -data.be32(2) / 100.0
            ExternalBmsReading(voltage, current, -data.be32(19).toDouble(),
                data.be16(86) / 1000.0, data[14].toDouble(), state(current, 0.3))
        }
    }
    private fun readTable(table: Int): ByteArray = ByteArray(19).also { frame ->
        byteArrayOf(0xFA.toByte(), 0x50, 0x28, 0xA0.toByte(), 0x15, 0, 9).copyInto(frame)
        matching!!.copyInto(frame, 7)
        frame[13] = table.toByte(); frame[14] = 0; frame[15] = (if (table == 1) 111 else 134).toByte()
        val checksum = crc(frame, 0, 16, 0xC328)
        frame[16] = (checksum ushr 8).toByte(); frame[17] = checksum.toByte(); frame[18] = 0xE5.toByte()
    }
    private fun validFrame(b: ByteArray, at: Int, n: Int): Boolean = b.u8(at + n - 1) == 0xE5 &&
        crc(b, at, at + n - 3, 0xC328) == b.be16(at + n - 3)
}

private class LuXingBmsProtocol : ExternalBmsProtocol {
    private var poll = 0
    private val buffer = modbusBuffer(setOf(178, 108, 90, 96)) { it == 1 }
    override fun initialFrames(): List<ByteArray> = listOf(modbusRead(1, 4000, 89))
    override fun nextPollFrames(): List<ByteArray> {
        poll++
        return listOf(when (poll % 10) {
            8 -> modbusRead(1, 4200, 45)
            9 -> modbusRead(1, 4152, 48)
            0 -> modbusRead(1, 4000, 89)
            else -> modbusRead(1, 4092, 54)
        })
    }
    override fun reset() { buffer.reset(); poll = 0 }
    override fun onNotification(bytes: ByteArray): List<ExternalBmsReading> = buffer.feed(bytes).mapNotNull { frame ->
        if (frame.u8(1) != 3 || frame.u8(2) != 108) return@mapNotNull null
        val data = frame.copyOfRange(3, 111)
        val voltage = data.ule32(22).takeUnless { it == 0xFFFFFFFFL }?.div(1000.0)
        val current = data.le32(26).takeUnless { it == 0x7FFFFFFF }?.let { it.toDouble() / 100.0 }
        val power = data.le16(20).takeUnless { it == 0x7FFF }?.toShort()?.toDouble()?.let { -it }
        val cells = List(minOf(data.u8(0), 30)) { data.le16(30 + it * 2) }.filter { it != 0xFFFF }.map { it / 1000.0 }
        val high = data.le16(92).takeUnless { it == 0xFFFF }?.div(1000.0)
        val low = data.le16(94).takeUnless { it == 0xFFFF }?.div(1000.0)
        val difference = if (high != null && low != null && high >= low) high - low else delta(cells)
        val temperatures = buildList {
            if (data.u8(2) > 0 && data[3].toInt() != 0) add(data[3].toDouble() - 40)
            if (data.u8(4) > 0 && data[5].toInt() != 0) add(data[5].toDouble() - 40)
            repeat(minOf(data.u8(7), 8)) { if (data[8 + it].toInt() != 0) add(data[8 + it].toDouble() - 40) }
        }
        ExternalBmsReading(voltage, current, power, difference, maxTemperature(temperatures), state(current, 0.3))
    }
}

/** Motexa ANT framing only: legacy fields and indexed/extended response semantics remain unverified. */
internal data class AntExternalFrame(val bytes: ByteArray, val isLegacy: Boolean, val hasExtensions: Boolean, val index: Int?)

internal class AntExternalFrameBuffer {
    private val legacyHeader = byteArrayOf(0xAA.toByte(), 0x55, 0xAA.toByte(), 0xFF.toByte())
    private val buffer = BmsFrameBuffer(512,
        length = ::frameLength, valid = ::validFrame,
        // Await the declared frame before resync; payload bytes cannot bypass opcode/address gates.
        // A false length can delay recovery until the bounded frame length or a session reset.
        resyncIncomplete = { _, _ -> false }, discardInvalidFrame = true)

    fun reset() = buffer.reset()
    fun feed(bytes: ByteArray): List<AntExternalFrame> = buffer.feed(bytes).map { frame ->
        val legacy = isLegacy(frame, 0, frame.size)
        var index: Int? = null
        var cursor = if (legacy) frame.size else 8 + frame.u8(5)
        val extended = !legacy && cursor + 2 < frame.size
        while (!legacy && cursor + 2 < frame.size) {
            if (frame.u8(cursor) == 0xFF) index = frame.le16(cursor + 1)
            cursor += 6 + frame.u8(cursor + 3)
        }
        AntExternalFrame(frame, legacy, extended, index)
    }

    private fun isLegacy(b: ByteArray, at: Int, n: Int): Boolean =
        n >= 4 && legacyHeader.indices.all { b[at + it] == legacyHeader[it] }

    private fun frameLength(b: ByteArray, at: Int, n: Int): Int {
        if (b.u8(at) == 0xAA) {
            if ((0 until minOf(n, 4)).any { b[at + it] != legacyHeader[it] }) return -1
            return if (n < 4) 0 else 140
        }
        if (b.u8(at) != 0x7E || (n >= 2 && b.u8(at + 1) != 0xA1)) return -1
        if (n < 6) return 0
        var cursor = 8 + b.u8(at + 5)
        while (cursor + 2 <= 512) {
            if (n < cursor + 2) return 0
            when (b.u8(at + cursor)) {
                0xFE, 0xFF -> {
                    if (cursor + 8 > 512) return 512
                    if (n < cursor + 4) return 0
                    val extensionCrc = cursor + 4 + b.u8(at + cursor + 3)
                    if (extensionCrc >= 509) return 512
                    cursor = extensionCrc + 2
                }
                else -> return cursor + 2 // Include a malformed tail in the rejected frame.
            }
        }
        return 512
    }

    private fun validFrame(b: ByteArray, at: Int, n: Int): Boolean {
        if (isLegacy(b, at, n)) return n == 140 &&
            ((at + 4 until at + 138).sumOf { b.u8(it) } and 0xFFFF) == b.be16(at + 138)
        val mainCrc = 6 + b.u8(at + 5)
        if (n < mainCrc + 4 || crc(b, at + 1, at + mainCrc) != b.le16(at + mainCrc)) return false
        var cursor = mainCrc + 2
        while (cursor + 2 <= n) {
            if (cursor + 2 == n) return b.u8(at + cursor) == 0xAA && b.u8(at + cursor + 1) == 0x55
            if (b.u8(at + cursor) !in setOf(0xFE, 0xFF) || cursor + 4 > n) return false
            val extensionCrc = cursor + 4 + b.u8(at + cursor + 3)
            if (extensionCrc >= 509 || extensionCrc + 4 > n) return false
            if (crc(b, at + cursor, at + extensionCrc) != b.le16(at + extensionCrc)) return false
            cursor = extensionCrc + 2
        }
        return false
    }
}

private class AntBmsProtocol : ExternalBmsProtocol {
    private val buffer = AntExternalFrameBuffer()
    override fun initialFrames(): List<ByteArray> = listOf(query())
    override fun nextPollFrames(): List<ByteArray> = listOf(query())
    override fun reset() = buffer.reset()
    override fun onNotification(bytes: ByteArray): List<ExternalBmsReading> = buffer.feed(bytes).mapNotNull { parsed ->
        // Legacy units and production handling of FE/FF/indexed responses need independent evidence.
        if (parsed.isLegacy || parsed.hasExtensions) return@mapNotNull null
        val frame = parsed.bytes
        if (frame.u8(2) != 0x11 || frame.le16(3) != 0) return@mapNotNull null
        val data = frame.copyOfRange(6, 6 + frame.u8(5))
        if (data.size < 28) return@mapNotNull null
        val sensors = data.u8(2); val cells = data.u8(3)
        val offset = 28 + 2 * cells + 2 * sensors
        if (cells !in 1..64 || sensors > 32 || data.size < offset + 70) return@mapNotNull null
        val temperatures = List(sensors) { data.le16(28 + 2 * cells + 2 * it).toShort().toDouble() }
            .plus(data.le16(offset).toShort().toDouble()).plus(data.le16(offset + 2).toShort().toDouble()).filter { it != -40.0 }
        val charge = when (data.u8(1)) {
            1, 3 -> ExternalBmsChargeState.IDLE
            2 -> ExternalBmsChargeState.CHARGING
            4 -> ExternalBmsChargeState.DISCHARGING
            else -> null
        }
        ExternalBmsReading(data.le16(offset + 4) / 100.0, data.le16(offset + 6).toShort() / 10.0,
            data.le32(offset + 28).toDouble(), data.le16(offset + 48) / 1000.0, maxTemperature(temperatures), charge)
    }
    private fun query(): ByteArray = byteArrayOf(0x7E, 0xA1.toByte(), 1, 0, 0, 0xF5.toByte(), 0x58, 0x62, 0xAA.toByte(), 0x55)
}

private class JbdBmsProtocol : ExternalBmsProtocol {
    private var cellsNext = false
    private val buffer = BmsFrameBuffer(264,
        length = { b, at, n -> when {
            b.u8(at) != 0xDD -> -1
            n < 2 -> 0
            b.u8(at + 1) !in setOf(3, 4) -> -1
            n < 4 -> 0
            else -> b.u8(at + 3) + 7
        } }, valid = { b, at, n ->
            b.u8(at + n - 1) == 0x77 && ((0x10000 - (at + 2 until at + n - 3).sumOf { b.u8(it) }) and 0xFFFF) == b.be16(at + n - 3)
        })
    override fun initialFrames(): List<ByteArray> { cellsNext = true; return listOf(query(3)) }
    override fun nextPollFrames(): List<ByteArray> = listOf(query(if (cellsNext) 4 else 3)).also { cellsNext = !cellsNext }
    override fun reset() { buffer.reset(); cellsNext = false }
    override fun onNotification(bytes: ByteArray): List<ExternalBmsReading> = buffer.feed(bytes).mapNotNull { frame ->
        if (frame.u8(2) != 0) return@mapNotNull null
        val data = frame.copyOfRange(4, frame.size - 3)
        when (frame.u8(1)) {
            3 -> {
                if (data.size < 23 || data.u8(21) !in 1..32 || data.u8(22) > 16 || data.size < 23 + 2 * data.u8(22)) return@mapNotNull null
                val voltage = data.be16(0) / 100.0
                val current = -data.be16(2).toShort().toDouble() * (if (data.u8(20) and 0x80 != 0) 0.1 else 0.01)
                val temperatures = List(data.u8(22)) { data.be16(23 + it * 2) }.filter { it != 0 && it != 0xFFFF }.map { (it - 2731) / 10.0 }
                ExternalBmsReading(voltage = voltage, current = current, power = voltage * current, temperature = maxTemperature(temperatures), chargeState = state(current, 0.01))
            }
            4 -> {
                if (data.size !in 2..64 || data.size % 2 != 0) return@mapNotNull null
                val difference = delta(List(data.size / 2) { data.be16(it * 2) }.filter { it != 0 && it != 0xFFFF }.map { it / 1000.0 })
                difference?.let { ExternalBmsReading(deltaVoltage = it) }
            }
            else -> null
        }
    }
    private fun query(command: Int): ByteArray = byteArrayOf(0xDD.toByte(), 0xA5.toByte(), command.toByte(), 0,
        0xFF.toByte(), (0x100 - command).toByte(), 0x77)
}

/** 彦阳只接有魔数佐证的 B 代；旧 A/C 不套用偏移，地址使用只读 FC03 广播发现。 */
private class YanYangBmsProtocol : ExternalBmsProtocol {
    private var slave = 1
    private var discovering = true
    private var haveSummary = false
    private var requestStatus = false
    private var cells = 0
    private var batterySensors = 0
    private var mosSensors = 0
    private var balanceSensors = 0
    private var thermal = false
    private var voltage: Double? = null
    private var rawCurrent: Double? = null
    private var runState: Int? = null
    private var difference: Double? = null
    private var temperature: Double? = null
    private val buffer = modbusBuffer(setOf(2, 158, 160)) { if (discovering) it in 1..247 else it == slave }
    override fun initialFrames(): List<ByteArray> = listOf(modbusRead(1, 1, 79))
    override fun nextPollFrames(): List<ByteArray> {
        if (discovering) return listOf(modbusRead(0, 0, 1))
        val status = haveSummary && requestStatus
        requestStatus = !status
        return listOf(if (status) modbusRead(slave, 80, 80) else modbusRead(slave, 1, 79))
    }
    override fun reset() {
        buffer.reset(); slave = 1; discovering = true; haveSummary = false; requestStatus = false
        cells = 0; batterySensors = 0; mosSensors = 0; balanceSensors = 0; thermal = false
        voltage = null; rawCurrent = null; runState = null; difference = null; temperature = null
    }
    override fun onNotification(bytes: ByteArray): List<ExternalBmsReading> = buffer.feed(bytes).mapNotNull { frame ->
        if (frame.u8(1) != 3) return@mapNotNull null
        val data = frame.copyOfRange(3, frame.size - 2)
        when (data.size) {
            2 -> { if (discovering) { slave = frame.u8(0); discovering = false }; return@mapNotNull null }
            158 -> {
                if (frame.u8(0) != slave || data.ule32(124) != 0x4D444253L || data.u8(148) !in 1..25 || data.u8(103) > 8 || data.u8(104) > 1 || data.u8(105) > 1) return@mapNotNull null
                cells = data.u8(148); batterySensors = data.u8(103); mosSensors = data.u8(104); balanceSensors = data.u8(105)
                thermal = data.be16(2) !in setOf(0x0001, 0x5948, 0x0008, 0x0009, 0x000A, 0x010A)
                voltage = data.le32(150) / 1000.0; rawCurrent = data.le32(154) / 100.0; discovering = false; haveSummary = true; requestStatus = true
            }
            160 -> {
                if (!haveSummary || discovering) return@mapNotNull null
                runState = ((data.ule32(144) ushr 26) and 3).toInt()
                difference = delta(List(cells) { data.le16(2 + it * 2) }.filter { it !in setOf(0, 20, 35, 36) && it <= 5000 }.map { it / 1000.0 })
                temperature = if (!thermal) null else maxTemperature(buildList {
                    fun addSensor(at: Int) { val raw = data.u8(at); if (raw != 0 && raw != 166) add((raw - 40).toDouble()) }
                    if (mosSensors > 0) addSensor(64)
                    if (balanceSensors > 0) addSensor(65)
                    repeat(batterySensors) { addSensor(66 + it) }
                })
            }
            else -> return@mapNotNull null
        }
        val current = rawCurrent?.let { when (runState) { 1 -> -abs(it); 2 -> abs(it); else -> it } }
        if (data.size == 158) ExternalBmsReading(voltage = voltage, current = current, power = voltage?.let { v -> current?.let { v * it } }, chargeState = state(current, 0.01))
        else ExternalBmsReading(deltaVoltage = difference, temperature = temperature, chargeState =
            when (runState) { 1 -> ExternalBmsChargeState.CHARGING; 2 -> ExternalBmsChargeState.DISCHARGING; 0 -> ExternalBmsChargeState.IDLE; else -> null })
    }
}

private class JikongBmsProtocol : ExternalBmsProtocol {
    private var version: Int? = null
    private var layout = 0 // 0待验证，2整数JK02，4浮点JK04。
    private var jk04Cells: Int? = null
    private val buffer = BmsFrameBuffer(600,
        length = { b, at, n ->
            val response = intArrayOf(0x55, 0xAA, 0xEB, 0x90)
            val command = intArrayOf(0xAA, 0x55, 0x90, 0xEB)
            val count = minOf(n, 4)
            when {
                (0 until count).all { b.u8(at + it) == response[it] } -> if (n < 4) 0 else 300
                (0 until count).all { b.u8(at + it) == command[it] } -> if (n < 4) 0 else 20
                else -> -1
            }
        }, valid = { b, at, n -> ((at until at + n - 1).sumOf { b.u8(it) } and 255) == b.u8(at + n - 1) })
    override fun initialFrames(): List<ByteArray> = listOf(query(0x97))
    override fun nextPollFrames(): List<ByteArray> = listOf(query(if (version == null) 0x97 else 0x96))
    override fun reset() { buffer.reset(); version = null; layout = 0; jk04Cells = null }
    override fun onNotification(bytes: ByteArray): List<ExternalBmsReading> = buffer.feed(bytes).mapNotNull { data ->
        if (data.size != 300) return@mapNotNull null
        when (data.u8(4)) {
            3 -> {
                val software = ascii(data, 30, 8)
                val major = software.removePrefix("V").removePrefix("v").substringBefore('.').toIntOrNull()
                if (major != null && major in 1..99 && ascii(data, 6, 16).startsWith("JK", ignoreCase = true)) version = major
                null
            }
            1 -> {
                if (version != null && float(data, 6) == 1.0 && data.u8(34) in 1..24 && data.le16(35) == 0 && data.u8(37) == 0) jk04Cells = data.u8(34)
                null
            }
            2 -> decode(data)
            else -> null
        }
    }
    private fun decode(data: ByteArray): ExternalBmsReading? {
        val major = version ?: return null
        val offset = if (major < 11) -32 else 0
        val floats = List(24) { float(data, 6 + it * 4) }
        val floatLayout = floats.count { it in 0.5..6.0 } >= 2 && floats.all { it == 0.0 || it in 0.5..6.0 }
        val enabled = data.ule32(70 + offset / 2)
        val enabledSlots = (0 until if (major < 11) 24 else 32).filter { enabled and (1L shl it) != 0L }
        val integerLayout = enabledSlots.isNotEmpty() && enabledSlots.all { data.le16(6 + it * 2) in 500..6000 }
        if (layout == 0) layout = when { floatLayout && !integerLayout -> 4; integerLayout && !floatLayout -> 2; else -> return null }
        if (layout == 4) {
            val count = jk04Cells ?: (floats.indexOfLast { it in 0.5..6.0 } + 1)
            if (count !in 2..24 || floats.take(count).any { it !in 0.5..6.0 } || data.u8(220) !in 0..2) return null
            val cells = floats.take(count)
            // JK04未提供总电流/功率/温度/充放电态；均衡状态不能冒充充放电态。
            return ExternalBmsReading(voltage = cells.sum(), deltaVoltage = delta(cells))
        }
        if (!integerLayout) return null
        val voltage = data.ule32(150 + offset) / 1000.0
        val current = -data.le32(158 + offset).toDouble() / 1000.0
        if (voltage <= 0 || voltage > 200) return null
        val cells = (0 until if (major < 11) 24 else 32).filter { enabled and (1L shl it) != 0L }
            .map { data.le16(6 + it * 2) }.filter { it in 1..5000 }.map { it / 1000.0 }
        val mask = data.u8(214 + offset)
        val slots = if (major < 11) listOf(130, 132, 134) else listOf(144, 162, 164, 254) + if (major >= 14) listOf(256, 258) else emptyList()
        val temperatures = slots.mapIndexedNotNull { index, at -> data.le16(at).toShort().toInt().takeIf { mask and (1 shl index) != 0 && it != -2000 }?.div(10.0) }
        return ExternalBmsReading(voltage, current, voltage * current, delta(cells), maxTemperature(temperatures), state(current, 0.05))
    }
    private fun query(command: Int): ByteArray = ByteArray(20).also {
        byteArrayOf(0xAA.toByte(), 0x55, 0x90.toByte(), 0xEB.toByte()).copyInto(it); it[4] = command.toByte()
        it[19] = ((0 until 19).sumOf { index -> it.u8(index) } and 255).toByte()
    }
    private fun float(data: ByteArray, at: Int): Double = Float.fromBits(data.le32(at)).toDouble()
    private fun ascii(data: ByteArray, at: Int, count: Int): String = data.copyOfRange(at, at + count).takeWhile { it != 0.toByte() }
        .filter { it.toInt() in 32..126 }.toByteArray().decodeToString().trim()
}

/** 同步自 maibms MingtangProtocol：FA00 上发送 stateread，解析 0xE1 0x11 0x00 TLV 实时页。 */
private class MingtangBmsProtocol : ExternalBmsProtocol {
    private val buffer = ByteArray(4096)
    private var buffered = 0

    override fun initialFrames(): List<ByteArray> = listOf(READ.copyOf())
    override fun nextPollFrames(): List<ByteArray> = listOf(READ.copyOf())
    override fun reset() { buffered = 0 }

    override fun onNotification(bytes: ByteArray): List<ExternalBmsReading> {
        val readings = mutableListOf<ExternalBmsReading>()
        var offset = 0
        while (offset < bytes.size) {
            val count = minOf(bytes.size - offset, buffer.size - buffered)
            bytes.copyInto(buffer, buffered, offset, offset + count)
            buffered += count
            offset += count
            drain(readings)
        }
        return readings
    }

    private fun drain(readings: MutableList<ExternalBmsReading>) {
        var start = 0
        while (start < buffered) {
            val kind = buffer.u8(start)
            if (kind != LIVE && kind != 0xE2 && kind !in 0xF1..0xF3) { start++; continue }
            val available = buffered - start
            if ((available >= 2 && buffer.u8(start + 1) != 0x11) || (available >= 3 && buffer.u8(start + 2) != 0x00)) {
                start++; continue
            }
            if (available < HEADER_SIZE) break
            val size = buffer.be16(start + 4) + 1
            if (size !in (HEADER_SIZE + 1)..buffer.size) { start++; continue }
            val firstTlv = start + HEADER_SIZE
            val tail = start + size - 1
            if (kind == LIVE && !tlvsCanFit(firstTlv, tail)) { start++; continue }
            if (available < size) break
            if (kind == LIVE) decodeLive(firstTlv, tail)?.let(readings::add)
            start += size
        }
        if (start != 0) {
            buffer.copyInto(buffer, 0, start, buffered)
            buffered -= start
        }
    }

    private fun tlvsCanFit(firstTlv: Int, tail: Int): Boolean {
        var offset = firstTlv
        while (offset < tail) {
            if (tail - offset < 3) return false
            if (buffered - offset < 3) return true
            offset += 3 + buffer.u8(offset + 2)
        }
        return offset == tail
    }

    private fun decodeLive(firstTlv: Int, tail: Int): ExternalBmsReading? {
        var voltage: Double? = null
        var chargeMa: Int? = null
        var dischargeMa: Int? = null
        var totalCap: Double? = null
        var remainCap: Double? = null
        var soc: Int? = null
        var cells: List<Double>? = null
        val temperatures = mutableListOf<Double>()
        val seen = BooleanArray(TAG_SOC + 1)
        var offset = firstTlv
        while (offset < tail) {
            val tag = buffer.be16(offset)
            val length = buffer.u8(offset + 2)
            val value = offset + 3
            liveFieldLengthMatches(tag, length)?.let { matches ->
                if (!matches || seen[tag]) return null
                seen[tag] = true
            }
            when (tag) {
                3 -> {
                    val count = if (length == 1) buffer.u8(value) else buffer.be16(value)
                    if (count !in 1..MAX_CELLS) return null
                }
                4 -> cells = buildList {
                    for (index in 0 until length / 2) {
                        when (val mv = buffer.be16(value + index * 2)) {
                            0, 0xFFFF -> Unit
                            in 1..MAX_CELL_MV -> add(mv / 1000.0)
                            else -> return null
                        }
                    }
                }
                5, 6, 7 -> {
                    val mv = buffer.be16(value)
                    if (mv > MAX_CELL_MV && mv != 0xFFFF) return null
                }
                10 -> {
                    val raw = buffer.be16(value)
                    if (raw !in 1..(MAX_CELLS * MAX_CELL_MV / 10)) return null
                    voltage = raw / 100.0
                }
                13, 15 -> {
                    val ma = buffer.be32(value)
                    if (ma !in -MAX_CURRENT_MA..MAX_CURRENT_MA) return null
                    if (tag == 13) chargeMa = ma else dischargeMa = ma
                }
                24 -> if (buffer.u8(value) !in 0..1) return null
                in 27..31 -> when (val raw = buffer.be16(value).toShort().toInt()) {
                    -27300, 30000 -> Unit
                    in -10000..20000 -> temperatures += raw / 100.0
                    else -> return null
                }
                36, 37 -> {
                    val mah = buffer.be32(value)
                    if (mah !in 0..MAX_CAPACITY_MAH || (tag == 36 && mah == 0)) return null
                    if (tag == 36) totalCap = mah / 1000.0 else remainCap = mah / 1000.0
                }
                TAG_SOC -> soc = buffer.u8(value).takeIf { it <= 100 } ?: return null
            }
            offset = value + length
        }
        val v = voltage ?: return null
        if (soc == null) return null
        if (chargeMa == null && dischargeMa == null && totalCap == null && remainCap == null &&
            temperatures.isEmpty() && cells.isNullOrEmpty()) return null
        // 几何面板统一放电为正、充电为负。
        val current = if (chargeMa != null && dischargeMa != null) (dischargeMa.toLong() - chargeMa) / 1000.0 else null
        return ExternalBmsReading(
            voltage = v,
            current = current,
            power = current?.let { v * it },
            deltaVoltage = cells?.let(::delta),
            temperature = maxTemperature(temperatures),
            chargeState = state(current, 0.01),
        )
    }

    private fun liveFieldLengthMatches(tag: Int, length: Int): Boolean? = when (tag) {
        3 -> length == 1 || length == 2
        4 -> length in 2..(MAX_CELLS * 2) && length % 2 == 0
        5, 6, 7, 10, 26, in 27..31 -> length == 2
        13, 15, 25, 36, 37 -> length == 4
        17, 19, 21, 24, TAG_SOC -> length == 1
        else -> null
    }

    companion object {
        private const val HEADER_SIZE = 6
        private const val LIVE = 0xE1
        private const val TAG_SOC = 38
        private const val MAX_CELLS = 32
        private const val MAX_CELL_MV = 6000
        private const val MAX_CURRENT_MA = 10_000_000
        private const val MAX_CAPACITY_MAH = 10_000_000
        private val READ = "stateread".encodeToByteArray()
    }
}

/** 同步自 maibms YadiProtocol：Nordic UART 上的 F403 ASCII Hex 只读三块协议，整页校验通过后发布读数。 */
private class YadiBmsProtocol : ExternalBmsProtocol {
    private data class Block(val offset: Int, val count: Int) {
        val address: Int get() = PAGE_ADDRESS + offset
    }

    private val page = ByteArray(PAGE_SIZE)
    private val nibbles = ByteArray((RESPONSE_HEADER_SIZE + 0xFF + CRC_SIZE) * 2)
    private var buffered = 0
    private var blockIndex = 0
    private var awaitingBlock = false

    override fun initialFrames(): List<ByteArray> = listOf(requestCurrent())
    override fun nextPollFrames(): List<ByteArray> = listOf(requestCurrent())
    override fun reset() {
        buffered = 0
        blockIndex = 0
        awaitingBlock = false
        page.fill(0)
    }

    private fun requestCurrent(): ByteArray {
        val block = BLOCKS[blockIndex]
        awaitingBlock = true
        return readFrame(block.address, block.count)
    }

    override fun onNotification(bytes: ByteArray): List<ExternalBmsReading> {
        if (!awaitingBlock) return emptyList()
        val block = BLOCKS[blockIndex]
        for (byte in bytes) {
            val digit = hexDigit(byte)
            if (digit < 0) { buffered = 0; continue }
            if (buffered < HEADER.size && digit != HEADER[buffered]) {
                buffered = 0
                if (digit != HEADER[0]) continue
            }
            nibbles[buffered++] = digit.toByte()
            if (buffered < RESPONSE_HEADER_SIZE * 2) continue
            val count = decodedByte(HEADER.size)
            val crcOffset = RESPONSE_HEADER_SIZE + count
            val frameSize = crcOffset + CRC_SIZE
            if (buffered < frameSize * 2) continue
            val frame = ByteArray(frameSize) { decodedByte(it * 2).toByte() }
            buffered = 0
            if (crc(frame, 0, crcOffset) != frame.le16(crcOffset)) {
                reset()
                return emptyList()
            }
            if (count != block.count) {
                if (BLOCKS.any { it.count == count }) continue
                reset()
                return emptyList()
            }
            frame.copyInto(page, block.offset, RESPONSE_HEADER_SIZE, crcOffset)
            awaitingBlock = false
            blockIndex++
            if (blockIndex < BLOCKS.size) return emptyList()
            return finishPage()
        }
        return emptyList()
    }

    private fun finishPage(): List<ExternalBmsReading> {
        val cellCount = page.u8(63)
        val voltageCv = page.le16(20)
        if (cellCount !in 1..MAX_CELLS || voltageCv !in 1..MAX_PACK_CENTIVOLTS) {
            reset()
            return emptyList()
        }
        val cells = List(cellCount) { index -> page.le16(68 + index * 2) }
            .filter { it in 1..MAX_CELL_MILLIVOLTS }
            .map { it / 1000.0 }
        blockIndex = 0
        return listOf(ExternalBmsReading(voltage = voltageCv / 100.0, deltaVoltage = delta(cells)))
    }

    private fun decodedByte(index: Int): Int = (nibbles[index].toInt() shl 4) or nibbles[index + 1].toInt()

    companion object {
        private const val PAGE_ADDRESS = 0x1000
        private const val PAGE_SIZE = 124
        private const val REQUEST_BODY_SIZE = 5
        private const val RESPONSE_HEADER_SIZE = 3
        private const val CRC_SIZE = 2
        private const val MAX_CELLS = 24
        private const val MAX_PACK_CENTIVOLTS = 20_000
        private const val MAX_CELL_MILLIVOLTS = 6_000
        private const val HEX_DIGITS = "0123456789ABCDEF"
        private val HEADER = intArrayOf(0xF, 4, 0, 3)
        private val BLOCKS = listOf(Block(0, 60), Block(60, 59), Block(119, 5))

        private fun readFrame(address: Int, count: Int): ByteArray {
            val frame = byteArrayOf(0xF4.toByte(), 3, (address ushr 8).toByte(), address.toByte(), count.toByte(), 0, 0)
            val checksum = crc(frame, 0, REQUEST_BODY_SIZE)
            frame[REQUEST_BODY_SIZE] = checksum.toByte()
            frame[REQUEST_BODY_SIZE + 1] = (checksum ushr 8).toByte()
            return buildString(frame.size * 2) {
                for (b in frame) {
                    val v = b.toInt() and 0xFF
                    append(HEX_DIGITS[v ushr 4])
                    append(HEX_DIGITS[v and 0xF])
                }
            }.encodeToByteArray()
        }

        private fun hexDigit(byte: Byte): Int = when (val ascii = byte.toInt()) {
            in '0'.code..'9'.code -> ascii - '0'.code
            in 'A'.code..'F'.code -> ascii - 'A'.code + 10
            in 'a'.code..'f'.code -> ascii - 'a'.code + 10
            else -> -1
        }
    }
}
