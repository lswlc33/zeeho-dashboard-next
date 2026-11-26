package io.github.lswlc33.zeehowebnext

import kotlin.math.roundToInt

/** 极速回读和本地胎压编辑的纯策略；不读取账号存储，不访问车辆接口。 */
internal object CouiTireSpeedPolicy {
    /** 布尔值、缺失和坏数据不能经字符串转换伪装成真实的 0/1 km/h。 */
    fun currentSpeed(value: Any?): String? = when (value) {
        is String -> CouiVehicleSettingPolicy.customValue(value, speed = true)
        is Number -> value.toDouble().takeIf { it.isFinite() && it in 0.0..999.0 && it % 1.0 == 0.0 }
            ?.toInt()?.toString()
        else -> null
    }

    data class Band(val low: Double, val high: Double)
    val defaultBand = Band(1.9, 2.8)

    /** 与滑块的 0.1 bar 步长一致；归一后仍要求严格 low < high。 */
    fun band(low: Double, high: Double): Band? {
        if (!low.isFinite() || !high.isFinite() || low !in 1.5..3.0 || high !in 1.5..3.0) return null
        val result = Band((low * 10).roundToInt() / 10.0, (high * 10).roundToInt() / 10.0)
        return result.takeIf { it.low < it.high }
    }

    fun readBand(raw: String?): Band {
        val parts = raw?.split(',') ?: return defaultBand
        if (parts.size != 2) return defaultBand
        return band(parts[0].toDoubleOrNull() ?: return defaultBand,
            parts[1].toDoubleOrNull() ?: return defaultBand) ?: defaultBand
    }

    data class AccountIdentity(val id: String, val token: String, val userId: String) {
        fun valid(): Boolean = id.isNotBlank() && token.isNotBlank() && userId.isNotBlank()
    }
    data class EditIdentity(
        val accountEpoch: Long,
        val vehicleEpoch: Long,
        val account: AccountIdentity?,
        val owner: AccountIdentity?,
        val vin: String,
        val demo: Boolean,
        val shared: Boolean,
    )
    enum class SaveResult { Saved, Invalid, Stale, ReadOnly, Failed }

    fun editable(identity: EditIdentity): Boolean = !identity.demo && !identity.shared &&
        identity.vin.isNotBlank() && identity.account?.valid() == true && identity.owner?.valid() == true

    /** 调用方只在用户点击保存后调用；两轮校验通过才允许一次性持久化。 */
    fun saveBands(
        captured: EditIdentity,
        current: EditIdentity,
        front: Band,
        rear: Band,
        persist: (Band, Band) -> Boolean,
    ): SaveResult {
        if (captured != current) return SaveResult.Stale
        if (!editable(current)) return SaveResult.ReadOnly
        val validFront = band(front.low, front.high) ?: return SaveResult.Invalid
        val validRear = band(rear.low, rear.high) ?: return SaveResult.Invalid
        return try {
            if (persist(validFront, validRear)) SaveResult.Saved else SaveResult.Failed
        } catch (_: Exception) { SaveResult.Failed }
    }
}
