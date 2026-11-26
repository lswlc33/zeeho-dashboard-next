package io.github.lswlc33.zeehowebnext

/** 仅计算短扫所需权限；Android 12+ 的适配器状态访问也需要 CONNECT。 */
internal fun couiNearbyMissingPermissions(sdk: Int, granted: (String) -> Boolean): List<String> {
    val prefix = "android.permission."
    val required = when {
        sdk >= 31 -> listOf(prefix + "BLUETOOTH_SCAN", prefix + "BLUETOOTH_CONNECT")
        sdk >= 29 -> listOf(prefix + "ACCESS_FINE_LOCATION")
        granted(prefix + "ACCESS_FINE_LOCATION") -> emptyList()
        else -> listOf(prefix + "ACCESS_COARSE_LOCATION")
    }
    return required.filterNot(granted)
}

/** 空账号、缺凭据、无属主或演示车辆均不能触发权限和扫描。 */
internal fun couiNearbyRealVehicle(state: CouiState): Boolean {
    val account = state.account ?: return false
    val vehicle = state.vehicle ?: return false
    val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return false
    return !state.demo && state.selectedVin.isNotBlank() && vehicle.vin == state.selectedVin &&
        listOf(account.id, account.token, account.userid, owner.id, owner.token, owner.userid).all { it.isNotBlank() }
}

/** 同一页面的扫描租约；暂停/卸载后即使恢复了相同身份，旧回执也不能复活。 */
internal class CouiNearbyLease {
    internal class Ticket {
        var active: Boolean = true
            private set
        fun close() { active = false }
    }
    private var current: Ticket? = null
    fun invalidate() { current?.close(); current = null }
    fun open(): Ticket { invalidate(); return Ticket().also { current = it } }
}
