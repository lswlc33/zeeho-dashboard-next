package io.github.lswlc33.zeehowebnext

/** 极速回读和设置编辑身份的纯策略；不读取账号存储，不访问车辆接口。 */
internal object CouiTireSpeedPolicy {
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

    /**
     * 坐垫感知显隐是本机显示偏好，不写车机也不改车辆状态，因此共享车辆同样可以修改：
     * 只要求非演示数据、车辆和两侧账号身份齐全；写入仍由 NativeStore 的会话回执校验兜底。
     */
    fun seatVisibilityEditable(identity: EditIdentity): Boolean = !identity.demo &&
        identity.vin.isNotBlank() && identity.account?.valid() == true && identity.owner?.valid() == true


}
