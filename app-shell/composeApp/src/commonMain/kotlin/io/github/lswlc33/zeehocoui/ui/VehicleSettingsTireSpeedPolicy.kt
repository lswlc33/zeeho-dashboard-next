package io.github.lswlc33.zeehocoui.vehicle.settings

/** 极速回读和设置编辑身份的纯策略；不读取账号存储，不访问车辆接口。 */
object CouiTireSpeedPolicy {
    /** 布尔值、缺失和坏数据不能经字符串转换伪装成真实的 0/1 km/h。 */
    fun currentSpeed(value: Any?): String? = when (value) {
        is String -> CouiVehicleSettingPolicy.customValue(value, speed = true)
        is Number -> value.toDouble().takeIf { it.isFinite() && it in 0.0..999.0 && it % 1.0 == 0.0 }
            ?.toInt()?.toString()
        else -> null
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
    fun editable(identity: EditIdentity): Boolean = !identity.demo && !identity.shared &&
        identity.vin.isNotBlank() && identity.account?.valid() == true && identity.owner?.valid() == true


}
